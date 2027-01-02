package top.saymzx.easycontrol.app.client;

import java.nio.ByteBuffer;
import java.util.Objects;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.client.tools.ClientPlayer;
import top.saymzx.easycontrol.app.client.tools.ClientStream;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.ui.UiProgressDialog;

public class Client {
  // 多实例下 UI 线程（列表标识 isCasting/onBind）与后台线程（连接回调/close）会并发访问，
  // 用 ConcurrentHashMap 避免遍历时 ConcurrentModificationException 导致闪退。
  private static final java.util.concurrent.ConcurrentHashMap<String, Client> allClient = new java.util.concurrent.ConcurrentHashMap<>();
  // 自动重连冷却：避免后台被 ROM 反复切断时疯狂重连
  private static final java.util.concurrent.ConcurrentHashMap<String, Long> lastReconnectTime = new java.util.concurrent.ConcurrentHashMap<>();
  private static final long RECONNECT_COOLDOWN_MS = 10000;
  // 断线重连前记录的视图状态（1=悬浮图标 2=悬浮窗 3=全屏），重连成功后按此恢复
  private static final java.util.concurrent.ConcurrentHashMap<String, Integer> reconnectViewMode = new java.util.concurrent.ConcurrentHashMap<>();
  private volatile boolean isClosed = false;
  // launcherHosted 会话常驻监听（按被控 originUuid 登记）：支持断线自动重连后把新控制器回调给宿主 Activity
  private static final java.util.concurrent.ConcurrentHashMap<String, MyInterface.MyFunctionBoolean> launcherCallbacks =
    new java.util.concurrent.ConcurrentHashMap<>();

  public static void registerLauncherCallback(String originUuid, MyInterface.MyFunctionBoolean cb) {
    if (originUuid != null && cb != null) launcherCallbacks.put(originUuid, cb);
  }

  public static void unregisterLauncherCallback(String originUuid) {
    if (originUuid != null) launcherCallbacks.remove(originUuid);
  }

  public static String findLauncherSessionUuid(String originUuid) {
    if (originUuid == null) return null;
    for (Client c : allClient.values()) {
      if (c != null && !c.isClosed && c.device != null && c.device.launcherHosted
          && originUuid.equals(c.device.getOriginUuid())) return c.device.uuid;
    }
    return null;
  }

  /** 按目标扩展屏 displayId 精确查找本机正在使用它的桌面投屏会话。 */
  public static String findLauncherSessionUuidForDisplay(String originUuid, int displayId) {
    if (originUuid == null || displayId <= 0) return null;
    for (Client c : allClient.values()) {
      if (c == null || c.isClosed || c.device == null || !c.device.launcherHosted) continue;
      if (!originUuid.equals(c.device.getOriginUuid())) continue;
      int vdId = -1;
      try { if (c.clientController != null) vdId = c.clientController.getTargetImeDisplayId(); } catch (Exception ignored) {}
      if (vdId <= 0 && c.clientStream != null && c.clientStream.getScrcpyStream() != null) {
        try { vdId = c.clientStream.getScrcpyStream().residentVdDisplayId; } catch (Exception ignored) {}
      }
      if (vdId == displayId) return c.device.uuid;
    }
    return null;
  }

  /** 关闭本机正在使用指定扩展屏的所有活跃会话（不触发自动重连）。 */
  public static void closeLocalSessionsForDisplay(String originUuid, int displayId) {
    if (originUuid == null || displayId <= 0) return;
    for (String su : getActiveInstanceUuids()) {
      Device d = getDevice(su);
      if (d == null || !originUuid.equals(d.getOriginUuid())) continue;
      ClientController cc = getClientController(su);
      int vdId = -1;
      try { if (cc != null) vdId = cc.getTargetImeDisplayId(); } catch (Exception ignored) {}
      if (vdId <= 0) {
        Client c = allClient.get(su);
        if (c != null && c.clientStream != null && c.clientStream.getScrcpyStream() != null) {
          try { vdId = c.clientStream.getScrcpyStream().residentVdDisplayId; } catch (Exception ignored) {}
        }
      }
      if (vdId == displayId) sendAction(su, "close", null, 0);
    }
  }

  /** 指定设备（原始设备 uuid）上是否已有同一包名的应用投屏会话在运行（控制台画布/后台/其它投屏）。 */
  public static boolean isAppRunningOnDevice(String originDeviceUuid, String pkg) {
    if (originDeviceUuid == null || pkg == null || pkg.isEmpty()) return false;
    for (Client c : allClient.values()) {
      if (c == null || c.isClosed || c.device == null) continue;
      if (originDeviceUuid.equals(c.device.getOriginUuid()) && pkg.equals(c.device.startApp)) {
        return true;
      }
    }
    return false;
  }

  // 组件
  private top.saymzx.easycontrol.app.client.tools.TaskSwitchDaemon taskSwitchDaemon;

  // 桌面投屏常驻秒切守护器：惰性创建并预热，避免切应用时临时建连启动 JVM 卡顿 2 秒
  public synchronized top.saymzx.easycontrol.app.client.tools.TaskSwitchDaemon getTaskSwitchDaemon() {
    if (taskSwitchDaemon == null) taskSwitchDaemon = new top.saymzx.easycontrol.app.client.tools.TaskSwitchDaemon(device);
    taskSwitchDaemon.start();
    return taskSwitchDaemon;
  }

  public static void prewarmTaskSwitchDaemon(String sessionUuid) {
    if (sessionUuid == null) return;
    Client cl = allClient.get(sessionUuid);
    if (cl != null && !cl.isClosed && cl.device != null && cl.device.launcherHosted) {
      cl.getTaskSwitchDaemon().start();
    }
  }
  private ClientStream clientStream = null;
  private ClientController clientController = null;
  private ClientPlayer clientPlayer = null;
  private Device device;
  // 连接结果回调（成功 true / 失败 false），供投屏方式选择界面决定何时关闭
  private MyInterface.MyFunctionBoolean connectCallback = null;
  // 当前投屏方式与 APP（用于无缝切换判断）
  private int currentCastMode = top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
  private String currentApp = "";

  public Client(Device device) {
    this(device, null);
  }

  // 带连接结果回调：连接成功/失败时通知调用方
  public Client(Device device, Integer maxSizeOverride, MyInterface.MyFunctionBoolean callback) {
    this(device, maxSizeOverride, callback, null);
  }

  // loadingHost：loading 依附的 Activity（从投屏选择界面发起时传该界面，避免 loading 被盖住）
  public Client(Device device, Integer maxSizeOverride, MyInterface.MyFunctionBoolean callback, android.app.Activity loadingHost) {
    this(device, maxSizeOverride, callback, loadingHost, null);
  }

  // 带外部 loading 的构造：预检阶段已显示 loading，连接阶段复用同一个，避免闪断
  public Client(Device device, Integer maxSizeOverride, MyInterface.MyFunctionBoolean callback, android.app.Activity loadingHost,
                UiProgressDialog reusedLoading) {
    this.connectCallback = callback;
    doConnect(device, maxSizeOverride, loadingHost, reusedLoading);
  }

  // maxSizeOverride：连接前预检后自动降低的有效 max_size（null=按 device 原配置）
  public Client(Device device, Integer maxSizeOverride) {
    doConnect(device, maxSizeOverride, null, null);
  }

  private void doConnect(Device device, Integer maxSizeOverride, android.app.Activity loadingHost,
                         UiProgressDialog reusedLoading) {
    // 允许同一设备多个实例：不再按 uuid 阻断
    this.device = device;
    android.app.Activity host = loadingHost != null ? loadingHost : AppData.mainActivity;
    UiProgressDialog loading = (device.launcherHosted || device.consoleHosted) ? null
      : (reusedLoading != null ? reusedLoading : createConnectLoading(host, device));
    if (loading != null && !loading.isShowing()) loading.show();
    // 连接
    clientStream = new ClientStream(device, bool -> {
      if (bool) {
        // 记录当前投屏方式与 APP
        currentCastMode = device.castMode;
        currentApp = device.startApp == null ? "" : device.startApp;
        // 通知调用方连接成功（launcherHosted 模式在控制器就绪后再统一回调）
        if (!device.launcherHosted && !device.consoleHosted && connectCallback != null) connectCallback.run(true);
        // 投屏保活：提升进程优先级，防止后台期间 ADB socket 被系统重置导致断连
        KeepAliveService.acquire(AppData.applicationContext);
        allClient.put(device.uuid, this);
        // 投屏连接建立：刷新设备列表，立即显示投屏中流动边框
        notifyDeviceListUpdated();
        // 控制器、播放器
        clientController = new ClientController(device, clientStream, () -> clientPlayer = new ClientPlayer(device.uuid, clientStream));
        // holder 驻留屏走 display_id= 镜像，scrcpy 不会为其设置 display_ime_policy（默认 FALLBACK=1 键盘跑主屏）；
        // 提前把本会话目标虚拟屏设为 LOCAL(0)，远端键盘模式下点输入框才能在本屏弹出键盘。
        if (device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR) {
          top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.ensureVdLocalImePolicy(device, clientController);
        }
        // 临时设备
        boolean isTempDevice = device.isTempDevice();
        // 启动界面：launcherHosted 由 RemoteLauncherActivity 自行挂载 SurfaceView；重连时优先恢复断线前视图状态
        if (device.launcherHosted) {
          if (device.launcherOpenInSmall) {
            // 连接成功：优先把视频与控制器原地挂到点击瞬间就弹出的预显示列表小窗里；若无预显示窗才走普通 changeToSmall
            device.launcherOpenInSmall = false;
            prewarmTaskSwitchDaemon(device.uuid);
            AppData.uiHandler.post(() -> {
              boolean handled = top.saymzx.easycontrol.app.client.view.SmallView.handleBootstrapConnected(device.uuid, clientController);
              if (!handled) clientController.handleAction("changeToSmall", null, 0);
            });
          } else {
            MyInterface.MyFunctionBoolean lcb = connectCallback != null ? connectCallback : launcherCallbacks.get(device.getOriginUuid());
            AppData.uiHandler.post(() -> { if (lcb != null) lcb.run(true); });
          }
        } else if (device.consoleHosted) {
          // 控制台托管：控制器就绪后回调，由 ConsoleActivity 把 SurfaceView 挂进窗格
          clientController.viewMode = 4;
          MyInterface.MyFunctionBoolean ccb = connectCallback;
          AppData.uiHandler.post(() -> { if (ccb != null) ccb.run(true); });
        } else {
          Integer savedMode = reconnectViewMode.remove(device.uuid);
          if (savedMode != null && savedMode == 1) clientController.handleAction("changeToMini", null, 0);
          else if (savedMode != null && savedMode == 3) clientController.handleAction("changeToFull", null, 0);
          else if (savedMode != null) clientController.handleAction("changeToSmall", null, 0);
          else clientController.handleAction(device.changeToFullOnConnect ? "changeToFull" : "changeToSmall", null, 0);
        }
        // 自定义分辨率已在 ScrcpyStream 启动参数 new_display=WxH 中生效；
        // 不要连接后再发 TYPE_RESIZE_DISPLAY：非 flex_display 虚拟屏会被 server 以
        // "Cannot resize a non-flex display" 抛异常并直接断开连接。
        // “连接时唤醒”与“连接时关闭背光”语义冲突：若选了关背光，就跳过唤醒，
        // 否则会先亮屏再黑屏（唤醒默认开启）。关屏延迟也去掉，连接后直接熄屏。
        // 连接时唤醒：关背光（turnScreenOff）已由 ScrcpyPlayer 在视频流就绪后用 scrcpy 原生
        // SET_DISPLAY_POWER 处理并靠 cleanup 恢复；这里只在不需要关屏时执行唤醒，
        // 避免“先亮屏再黑屏”。
        // 连接时唤醒：镜像模式由 ScrcpyStream 启动前 KEYCODE_WAKEUP + server power_on 后，这里的
        // buttonWake(SET_DISPLAY_POWER true) 用于补齐唤醒；虚拟屏模式物理屏已在 ScrcpyStream 用
        // KEYCODE_WAKEUP 正规唤醒，不能再发 SET_DISPLAY_POWER，否则会把物理主屏强制点亮成异常背光态。
        if (!isTempDevice && device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR
            && device.wakeOnConnect && !device.lightOffOnConnect) clientController.handleAction("buttonWake", null, 0);
        // 连接后 ADB 电源操作（非工具，独立 ADB 连接，带延迟）：亮屏/熄屏/锁屏/解锁
        runPowerActions(device, true);
      }
      if (!bool) {
        if (clientStream != null && clientStream.lastCodecError != null) {
          // 被控端不支持当前编码格式：弹明确提示框，不再叠加扩展屏/通用报错提示
          top.saymzx.easycontrol.app.client.tools.StreamCodecErrorHelper.showCodecUnsupportedDialog(
            host, clientStream.lastCodecError);
        } else if (device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR && !device.launcherHosted && !device.consoleHosted) {
          // 非镜像（扩展屏/单应用）失败提示：可能与系统虚拟屏限制、权限或连接异常有关，不绑定特定安卓版本
          AppData.uiHandler.post(() -> android.widget.Toast.makeText(
            AppData.applicationContext, R.string.toast_virtual_display_fail, android.widget.Toast.LENGTH_LONG).show());
        }
        if (device.launcherHosted) {
          if (device.launcherOpenInSmall) {
            // 小窗连接失败：已弹出的预显示列表小窗原地保留成纯 APP 列表（点 APP 再弹框）；若用户早已关窗则静默不弹新页
            device.launcherOpenInSmall = false;
            AppData.uiHandler.post(() -> {
              boolean handled = top.saymzx.easycontrol.app.client.view.SmallView.handleBootstrapConnectFailed(device.uuid);
              if (!handled) {
                try {
                  android.content.Intent it = new android.content.Intent(AppData.applicationContext,
                    top.saymzx.easycontrol.app.client.view.RemoteLauncherActivity.class);
                  it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                  it.putExtra("uuid", device.getOriginUuid());
                  it.putExtra("launcherListOnly", true);
                  it.putExtra("launcherVdFailed", true);
                  AppData.applicationContext.startActivity(it);
                } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
              }
            });
          } else {
            MyInterface.MyFunctionBoolean lcb = connectCallback != null ? connectCallback : launcherCallbacks.get(device.getOriginUuid());
            AppData.uiHandler.post(() -> { if (lcb != null) lcb.run(false); });
          }
        } else if (connectCallback != null) connectCallback.run(false);
      }
      if (loading != null) loading.dismiss();
    }, maxSizeOverride);
  }

  public static void startDevice(Device device) {
    startDevice(device, null);
  }

  // 带连接结果回调的启动入口
  public static void startDevice(Device device, MyInterface.MyFunctionBoolean callback) {
    startDevice(device, callback, null);
  }

  // 带 loading 宿主的启动入口：host 为发起投屏的 Activity，保证 loading 可见
  public static void startDevice(Device device, MyInterface.MyFunctionBoolean callback, android.app.Activity host) {
    startDevice(device, callback, host, false);
  }

  // 每次调用都新建一个独立投屏实例；同一设备可同时存在多个实例，互不覆盖。
  // forceRebuild 参数保留兼容（配置冲突弹框“使用新配置”走这里），但语义已变为“新建实例”。
  public static void startDevice(Device device, MyInterface.MyFunctionBoolean callback, android.app.Activity host, boolean forceRebuild) {
    if (device == null) return;
    // 连接前预检目标分辨率：超过本机解码能力时自动等比降低到解码器上限并给出简单提示。
    // 自定义分辨率/PPI 配置只对空扩展屏、单应用投屏生效，镜像投屏忽略该配置。
    preCheckResolution(device, callback, host);
  }

  // 连接被系统切断后自动重连（带冷却），不弹误导的"连接断开"错误。
  // 由 ClientController.otherService 检测到 control 流关闭时调用。
  // 切换本机/远端键盘导致远端键盘显示策略（display_ime_policy）变化时，保留当前视图模式静默重连视频流使新策略生效
  public static void restartForKeyboardSwitch(Device device, int viewMode) {
    Client client = allClient.get(device.uuid);
    if (client == null || client.isClosed) return;
    reconnectViewMode.put(device.uuid, viewMode);
    client.close(null);
    startDevice(device);
  }

  public static void requestReconnect(String uuid) {
    Long last = lastReconnectTime.get(uuid);
    long now = System.currentTimeMillis();
    if (last != null && now - last < RECONNECT_COOLDOWN_MS) return;
    lastReconnectTime.put(uuid, now);
    Client client = allClient.get(uuid);
    if (client == null || client.isClosed) return;
    final Device device = client.device;
    // 是否重连只看配置 reconnectOnClose，与充电状态无关：
    // 有配置 → 记录断线前视图状态后重连；无配置 → 关闭连接并弹“连接断开”提示
    final int savedViewMode = client.clientController != null ? client.clientController.viewMode : 0;
    AppData.uiHandler.post(() -> {
      if (device.reconnectOnClose) {
        reconnectViewMode.put(uuid, savedViewMode); // 暂存视图状态，重连成功后恢复
        client.close(null);                         // 静默关闭（不弹断开提示）
        startDevice(device);
      } else {
        // 不重连：弹提示并彻底关闭
        java.nio.ByteBuffer msg = java.nio.ByteBuffer.wrap(
          AppData.applicationContext.getString(R.string.toast_stream_closed).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        client.close(msg);
      }
    });
  }

  // 连接前预检目标分辨率是否超过本机解码能力：
  // 超过则按解码器最大边长等比降低（只降不升，保持原比例），弹一条简单提示后自动以降低后的分辨率连接。
  private static void preCheckResolution(Device device, MyInterface.MyFunctionBoolean callback, android.app.Activity host) {
    boolean isMirror = device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
    // 拖拽自适应要求虚拟屏与视频 1:1（max_size=0），不参与自动降分辨率
    if (!isMirror && device.dragResize) {
      new Client(device, null, callback, host);
      return;
    }
    // 自定义分辨率/PPI 配置只对空扩展屏、单应用投屏生效；镜像投屏忽略该配置
    final boolean hasCustomResolution = !isMirror && device.customResolutionOnConnect
      && device.customResolutionWidth > 0 && device.customResolutionHeight > 0;
    // 点击投屏瞬间就显示 loading（预检需要读取被控端分辨率）
    final android.app.Activity dialogHost = host != null ? host : AppData.mainActivity;
    final UiProgressDialog[] earlyLoading = new UiProgressDialog[]{null};
    if (!device.launcherHosted && !device.consoleHosted) {
      AppData.uiHandler.post(() -> {
        try {
          earlyLoading[0] = createConnectLoading(dialogHost, device);
          if (earlyLoading[0] != null) earlyLoading[0].show();
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      });
    }
    new Thread(() -> {
      // 等 loading 真正 show 出来再开始预检，避免预检太快导致 loading 晚于连接
      try { Thread.sleep(80); } catch (InterruptedException ignored) {}
      Integer effectiveMaxSize = null;
      try {
        int decoderMax = top.saymzx.easycontrol.app.client.decode.DecodecTools.getVideoDecoderMaxDimension(device.getVideoCodec(), device.videoDecodeMode);
        int targetW = 0, targetH = 0;
        if (hasCustomResolution) {
          // 扩展屏/单应用自定义分辨率：由虚拟屏 new_display 尺寸决定
          targetW = device.customResolutionWidth;
          targetH = device.customResolutionHeight;
        } else if (device.launcherHosted) {
          // 桌面投屏未配置自定义宽高：虚拟屏使用本机分辨率
          android.util.DisplayMetrics localDm = top.saymzx.easycontrol.app.helper.PublicTools.getScreenSize();
          targetW = localDm.widthPixels;
          targetH = localDm.heightPixels;
        } else {
          // 镜像 / 未配置自定义分辨率的虚拟屏：读被控端主屏真实宽高
          // （wm size 输出如 "Physical size: 1080x2400" / "Override size: ..."）
          int[] remote = new int[]{0, 0};
          try {
            top.saymzx.easycontrol.app.adb.Adb adb = AdbTools.connectADB(device);
            remote = parseWmSize(adb.runAdbCmd("wm size"));
          } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          targetW = remote[0];
          targetH = remote[1];
          // 配置了“最大大小”时先按长边等比缩放，再与解码能力比较
          if (targetW > 0 && targetH > 0 && device.maxSize > 0) {
            int remoteLong = Math.max(targetW, targetH);
            if (remoteLong > device.maxSize) {
              double scale = (double) device.maxSize / remoteLong;
              targetW = Math.max(2, (int) Math.round(targetW * scale));
              targetH = Math.max(2, (int) Math.round(targetH * scale));
            }
          }
        }
        int targetLong = Math.max(targetW, targetH);
        // 最大大小（max_size）统一限制编码画面长边（与 ScrcpyStream 的 max_size 计算保持一致，拖拽自适应除外）
        int streamCap = (!isMirror && device.dragResize) ? 0 : device.maxSize;
        int streamLong = streamCap > 0 ? Math.min(streamCap, targetLong) : targetLong;
        if (decoderMax > 0 && streamLong > decoderMax) {
          // 超过本机解码能力：按编码画面比例与最大边长等比降低
          int baseW = targetW, baseH = targetH;
          if (streamCap > 0 && targetLong > streamCap) {
            double sc = (double) streamCap / targetLong;
            baseW = Math.max(2, (int) Math.round(targetW * sc));
            baseH = Math.max(2, (int) Math.round(targetH * sc));
          }
          int[] reduced = scaleResolution(baseW, baseH, decoderMax);
          effectiveMaxSize = Math.max(reduced[0], reduced[1]);
          final int shownMax = effectiveMaxSize;
          AppData.uiHandler.post(() -> {
            try {
              android.widget.Toast.makeText(AppData.applicationContext,
                AppData.applicationContext.getString(R.string.reduce_toast, shownMax),
                android.widget.Toast.LENGTH_LONG).show();
            } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          });
        }
      } catch (Exception ignored) {
        // 预检失败：不干预，按原配置连接
      }
      final Integer finalMax = effectiveMaxSize;
      AppData.uiHandler.post(() -> new Client(device, finalMax, callback, host, earlyLoading[0]));
    }, "easycontrol-precheck").start();
  }

  // 统一使用新版 UiProgressDialog 连接加载框；后台自启动或宿主 Activity 不可见时不弹窗直接连接
  private static UiProgressDialog createConnectLoading(android.app.Activity host, Device device) {
    if (host == null || host.isFinishing() || host.isDestroyed()) return null;
    try {
      return new UiProgressDialog(host, host.getString(R.string.ui_connect_loading_title))
        .setIndeterminate(host.getString(R.string.ui_connect_loading_msg, device.name));
    } catch (Exception e) {
      return null;
    }
  }

  // 按长边上限等比缩小分辨率，并向下对齐到偶数（编码器要求宽高为偶数）
  private static int[] scaleResolution(int width, int height, int maxLong) {
    int longSide = Math.max(width, height);
    if (longSide <= maxLong || longSide <= 0) return new int[]{width, height};
    double scale = (double) maxLong / longSide;
    int w = Math.max(2, (int) Math.floor(width * scale / 2.0) * 2);
    int h = Math.max(2, (int) Math.floor(height * scale / 2.0) * 2);
    return new int[]{w, h};
  }

  // 从 "wm size" 输出解析真实宽高：优先 Override size，其次 Physical size
  private static int[] parseWmSize(String output) {
    if (output == null) return new int[]{0, 0};
    java.util.regex.Matcher m = java.util.regex.Pattern
      .compile("Override size:\\s*(\\d+)\\s*x\\s*(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(output);
    if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
    m = java.util.regex.Pattern
      .compile("Physical size:\\s*(\\d+)\\s*x\\s*(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(output);
    if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
    m = java.util.regex.Pattern.compile("(\\d+)\\s*x\\s*(\\d+)").matcher(output);
    if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
    return new int[]{0, 0};
  }

  // 通知设备列表刷新“投屏中”标识（连接建立/关闭时调用）
  private static void notifyDeviceListUpdated() {
    AppData.uiHandler.post(() -> {
      android.content.Intent intent = new android.content.Intent(
        top.saymzx.easycontrol.app.helper.MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST);
      intent.setPackage(AppData.applicationContext.getPackageName());
      AppData.applicationContext.sendBroadcast(intent);
    });
  }

  // 按设备身份找任意一个活跃实例（多实例时取第一个）
  private static Client findByOriginUuid(String uuid) {
    for (Client c : allClient.values()) {
      if (!c.isClosed && c.device != null && uuid.equals(c.device.getOriginUuid())) return c;
    }
    return null;
  }

  // 设备是否正在投屏（列表标识用）：按设备身份判断，多实例任一活跃即算投屏中
  public static boolean isCasting(String uuid) {
    return findByOriginUuid(uuid) != null;
  }

  // 返回当前活跃投屏实例 uuid 列表快照，供首页“正在投屏”会话卡片使用
  public static java.util.List<String> getActiveInstanceUuids() {
    return new java.util.ArrayList<>(allClient.keySet());
  }

  public static int getCastMode(String uuid) {
    Client client = allClient.get(uuid);
    return client == null ? -1 : client.currentCastMode;
  }

  public static String getCurrentApp(String uuid) {
    Client client = allClient.get(uuid);
    return client == null ? null : client.currentApp;
  }

  private final java.util.concurrent.atomic.AtomicLong switchSeq = new java.util.concurrent.atomic.AtomicLong(0L);

  // 无缝切换扩展屏上的 APP：仅发 TYPE_START_APP，不重建数据流
  public static boolean switchApp(String uuid, String pkg) {
    return switchApp(uuid, pkg, null);
  }

  // onDoneUi：切换结果回调（在 UI 线程执行，参数 true 表示目标应用已确认处于目标屏栈顶；被更新一次切换取代的旧请求不回调）
  public static boolean switchApp(String uuid, String pkg, MyInterface.MyFunctionBoolean onDoneUi) {
    Client client = allClient.get(uuid);
    if (client == null || client.clientController == null || client.isClosed) {
      postSwitchDone(null, 0L, onDoneUi, false);
      return false;
    }
    client.currentApp = pkg == null ? "" : pkg;
    final long seq = client.switchSeq.incrementAndGet();
    if (client.clientPlayer == null && (client.device == null || !client.device.launcherHosted)) {
      postSwitchDone(client, seq, onDoneUi, false);
      return false;
    }
    if (client.currentApp.isEmpty()) {
      // 空扩展屏：Android 的 HOME 键只会回到主屏、无法作用于虚拟屏；
      // 改为在被控端查默认桌面包名，用 START_APP 在虚拟屏上打开空桌面（会 force-stop 当前 APP），数据流不断
      new Thread(() -> {
        try {
          String out = client.clientStream.runShell(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -n 1 | cut -d/ -f1");
          if (out != null && !out.trim().isEmpty())
            client.clientPlayer.sendControl(
              top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.startApp(out.trim()));
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }, "switch-empty-display").start();
      postSwitchDone(client, seq, onDoneUi, true);
      return true;
    }
    // 桌面投屏（launcherHosted）：优先对同一块虚拟屏上的后台存活任务调用 moveTaskToFront 整体提前台，
    // 不杀进程、不重建 Activity（保留原界面与滚动状态）；确认无存活任务时才用 START_APP 冷启动。
    if (client.device != null && client.device.launcherHosted) {
      final String targetPkg = client.currentApp;
      if (client.clientController != null) client.clientController.launcherCurrentPkg = targetPkg;
      final top.saymzx.easycontrol.app.client.tools.ClientController cc = client.clientController;
      int vdId = -1;
      try { vdId = cc != null ? cc.getTargetImeDisplayId() : -1; } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      if (vdId <= 0 && client.clientStream != null && client.clientStream.getScrcpyStream() != null) {
        try { vdId = client.clientStream.getScrcpyStream().residentVdDisplayId; } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      final int finalVdId = vdId;
      top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "launcher switchApp pkg=" + targetPkg + " targetVd=" + finalVdId);
      client.getTaskSwitchDaemon().request(targetPkg, finalVdId, moved -> {
        if (client.isClosed) return;
        if (moved) {
          // moveTaskToFront 已执行（守护内已等过一轮栈顶确认），后台再短轮询确认一次后回调，避免占用 UI 线程
          new Thread(() -> {
            boolean topOk = finalVdId > 0 ? waitDaemonTop(client, targetPkg, finalVdId, 900L) : true;
            postSwitchDone(client, seq, onDoneUi, topOk);
          }, "lc-launcher-confirm-top").start();
        } else {
          new Thread(() -> {
            try {
              // 直接经控制通道发 START_APP（不等首帧 clientPlayer，破除空虚拟屏无首帧导致的切换死等）
              if (client.clientStream != null) {
                client.clientStream.writeScrcpyControl(top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.startApp(targetPkg));
              }
              if (finalVdId > 0) {
                new Thread(() -> ensurePackageTaskOnVd(client, targetPkg, finalVdId), "lc-launcher-ensure-vd").start();
              }
              boolean topOk = waitDaemonTop(client, targetPkg, finalVdId, 5000L);
              postSwitchDone(client, seq, onDoneUi, topOk);
            } catch (Exception e) {
              top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_launcher", "launcher START_APP failed: " + e);
              postSwitchDone(client, seq, onDoneUi, false);
            }
          }, "lc-launcher-start-on-vd").start();
        }
      });
      return true;
    }
    // 直接在已有 scrcpy 控制通道发送 START_APP（与首次启动 APP 同一路径），数据流不断
    client.clientPlayer.sendControl(
      top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.startApp(client.currentApp));
    // 若目标 APP 之前因断开保活退回主屏（display 0）且有存活任务，把它拉回本会话自己的虚拟屏（不抢其它虚拟屏上的任务）
    if (client.currentCastMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR) {
      client.clientPlayer.restorePackageTaskToVirtualDisplay(client.currentApp);
    }
    postSwitchDone(client, seq, onDoneUi, true);
    return true;
  }

  private static void postSwitchDone(Client client, long seq, MyInterface.MyFunctionBoolean cb, boolean ok) {
    if (cb == null) return;
    AppData.uiHandler.post(() -> {
      if (client != null && client.switchSeq.get() != seq) return; // 已被后续切换取代，忽略过期回调
      cb.run(ok);
    });
  }

  // 后台线程通过常驻 TaskSwitchDaemon 的 Q 指令轮询确认栈顶包名（单次查询 ~10-30ms，不新建 ADB）
  private static boolean waitDaemonTop(Client client, String pkg, int vdId, long timeoutMs) {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < deadline && !client.isClosed) {
      final java.util.concurrent.atomic.AtomicBoolean matched = new java.util.concurrent.atomic.AtomicBoolean(false);
      final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
      client.getTaskSwitchDaemon().queryTop(pkg, vdId, ok -> { matched.set(ok); latch.countDown(); });
      try { latch.await(350L, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (InterruptedException e) { return false; }
      if (matched.get()) return true;
      try { Thread.sleep(200L); } catch (InterruptedException e) { return false; }
    }
    return false;
  }

  // 若任务被 START_APP 启到了主屏或其它位置，用 am display move-stack 整体迁入目标驻留虚拟屏（保留实例不重启）
  private static final java.util.regex.Pattern VD_DISPLAY_PATTERN = java.util.regex.Pattern.compile("Display #(\\d+)");
  private static final java.util.regex.Pattern VD_TASK_PATTERN = java.util.regex.Pattern.compile("t(\\d+)");

  private static void ensurePackageTaskOnVd(Client client, String pkg, int vdId) {
    top.saymzx.easycontrol.app.adb.Adb adb = null;
    try {
      adb = top.saymzx.easycontrol.app.client.tools.AdbTools.newAdb(client.device);
      for (int i = 0; i < 24; i++) {
        if (client.isClosed) return;
        Thread.sleep(i == 0 ? 700L : 500L);
        String acts = adb.runAdbCmd("dumpsys activity activities");
        if (acts == null) continue;
        String curDisp = "?";
        String taskIdOnVd = null, taskIdOnMain = null;
        for (String raw : acts.split("\n")) {
          java.util.regex.Matcher dm = VD_DISPLAY_PATTERN.matcher(raw);
          if (dm.find()) { curDisp = dm.group(1); continue; }
          if (raw.contains("Hist") && raw.contains(pkg + "/")) {
            java.util.regex.Matcher tm = VD_TASK_PATTERN.matcher(raw);
            if (tm.find()) {
              if (String.valueOf(vdId).equals(curDisp)) { taskIdOnVd = tm.group(1); break; }
              if ("0".equals(curDisp) && taskIdOnMain == null) taskIdOnMain = tm.group(1);
            }
          }
        }
        if (taskIdOnVd != null) {
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "launcher task already on vd: pkg=" + pkg + " taskId=" + taskIdOnVd + " vd=" + vdId);
          return;
        }
        if (taskIdOnMain != null) {
          String out = adb.runAdbCmd("am display move-stack " + taskIdOnMain + " " + vdId);
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "move-stack pkg=" + pkg + " taskId=" + taskIdOnMain + " from=0 -> vd=" + vdId + " out=" + out);
          return;
        }
        // 前几轮都没找到任务时检测被控是否处于屏幕固定/锁定任务模式（会抛 Attempted Lock Task Mode violation 拦截新屏启动）
        if (i == 3 || i == 11) {
          String lt = adb.runAdbCmd("dumpsys activity | grep -m 1 mLockTaskModeState");
          if (lt != null && lt.contains("mLockTaskModeState=") && !lt.contains("mLockTaskModeState=NONE")) {
            top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_launcher", "app launch on vd blocked by lock task/pinning: " + lt.trim());
            top.saymzx.easycontrol.app.entity.AppData.uiHandler.post(() -> {
              if (!client.isClosed) {
                android.widget.Toast.makeText(top.saymzx.easycontrol.app.entity.AppData.applicationContext,
                  "被控当前处于「屏幕固定」模式，系统拦截了应用进入虚拟屏。请退出屏幕固定后再打开 APP（主屏镜像不受影响）",
                  android.widget.Toast.LENGTH_LONG).show();
              }
            });
            return;
          }
        }
      }
      top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_launcher", "ensurePackageTaskOnVd task not found after retries: pkg=" + pkg + " vd=" + vdId);
    } catch (Exception e) {
      top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_launcher", "ensurePackageTaskOnVd err: " + e);
    } finally {
      if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  // 远端启动器专用：launcherHosted 只需控制通道 ScrcpyStream 就绪即可发切换（不等首帧 clientPlayer）；其它模式仍等 clientPlayer
  public static void switchAppWhenReady(String uuid, String pkg, long maxWaitMs, Runnable onSentUi) {
    switchAppWhenReady(uuid, pkg, maxWaitMs, onSentUi, null);
  }

  // onDoneUi：远端栈顶确认已切到目标应用（或超时/失败回 false）时在 UI 线程回调，供切换封面决定揭开时机
  public static void switchAppWhenReady(String uuid, String pkg, long maxWaitMs, Runnable onSentUi,
                                        MyInterface.MyFunctionBoolean onDoneUi) {
    if (uuid == null || pkg == null) {
      if (onDoneUi != null) AppData.uiHandler.post(() -> onDoneUi.run(false));
      return;
    }
    new Thread(() -> {
      long deadline = System.currentTimeMillis() + maxWaitMs;
      while (System.currentTimeMillis() < deadline) {
        Client client = allClient.get(uuid);
        if (client != null && client.isClosed) {
          if (onDoneUi != null) AppData.uiHandler.post(() -> onDoneUi.run(false));
          return;
        }
        boolean streamCtlReady = client != null && client.device != null && client.device.launcherHosted
          && client.clientStream != null && client.clientStream.getScrcpyStream() != null;
        if (client != null && (client.clientPlayer != null || streamCtlReady)) {
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "switchAppWhenReady -> do switchApp pkg=" + pkg);
          switchApp(uuid, pkg, onDoneUi);
          if (onSentUi != null) AppData.uiHandler.post(onSentUi);
          return;
        }
        try { Thread.sleep(250L); } catch (InterruptedException e) { return; }
      }
      top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_launcher", "switchAppWhenReady TIMEOUT waiting clientPlayer pkg=" + pkg);
      if (onDoneUi != null) AppData.uiHandler.post(() -> onDoneUi.run(false));
    }, "lc-launcher-switch-ready").start();
  }

  // 按多任务卡片的 taskId 精确切换任务：直接 moveTaskToFront(taskId)，绝不因同包已有前台任务而误判成功
  public static void switchTaskWhenReady(String uuid, int taskId, String pkg, long maxWaitMs,
                                         MyInterface.MyFunctionBoolean onDoneUi) {
    if (uuid == null || taskId <= 0) {
      switchAppWhenReady(uuid, pkg, maxWaitMs, null, onDoneUi);
      return;
    }
    final String fPkg = pkg != null ? pkg : "";
    new Thread(() -> {
      long deadline = System.currentTimeMillis() + maxWaitMs;
      while (System.currentTimeMillis() < deadline) {
        Client client = allClient.get(uuid);
        if (client != null && client.isClosed) {
          if (onDoneUi != null) AppData.uiHandler.post(() -> onDoneUi.run(false));
          return;
        }
        boolean streamCtlReady = client != null && client.device != null && client.device.launcherHosted
          && client.clientStream != null && client.clientStream.getScrcpyStream() != null;
        if (client != null && (client.clientPlayer != null || streamCtlReady)) {
          switchTaskToFront(client, uuid, taskId, fPkg, onDoneUi);
          return;
        }
        try { Thread.sleep(250L); } catch (InterruptedException e) { return; }
      }
      if (onDoneUi != null) AppData.uiHandler.post(() -> onDoneUi.run(false));
    }, "lc-launcher-switch-task").start();
  }

  private static void switchTaskToFront(Client client, String uuid, int taskId, String pkg,
                                        MyInterface.MyFunctionBoolean onDoneUi) {
    if (client == null || client.clientController == null || client.isClosed) {
      postSwitchDone(client, 0L, onDoneUi, false);
      return;
    }
    client.currentApp = pkg;
    final long seq = client.switchSeq.incrementAndGet();
    final top.saymzx.easycontrol.app.client.tools.ClientController cc = client.clientController;
    int vdId = -1;
    try { vdId = cc.getTargetImeDisplayId(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (vdId <= 0 && client.clientStream != null && client.clientStream.getScrcpyStream() != null) {
      try { vdId = client.clientStream.getScrcpyStream().residentVdDisplayId; } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    final int finalVdId = vdId;
    client.getTaskSwitchDaemon().requestTask(taskId, finalVdId, moved -> {
      if (client.isClosed) return;
      if (moved) {
        new Thread(() -> {
          boolean topOk = finalVdId > 0 ? waitDaemonTaskTop(client, taskId, finalVdId, 900L) : true;
          postSwitchDone(client, seq, onDoneUi, topOk);
        }, "lc-launcher-confirm-task").start();
      } else {
        // 指定 taskId 已不在虚拟屏上（被系统回收）：退回包名切换兜底
        switchApp(uuid, pkg, onDoneUi);
      }
    });
  }

  private static boolean waitDaemonTaskTop(Client client, int taskId, int vdId, long timeoutMs) {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < deadline && !client.isClosed) {
      final java.util.concurrent.atomic.AtomicBoolean matched = new java.util.concurrent.atomic.AtomicBoolean(false);
      final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
      client.getTaskSwitchDaemon().queryTopTask(taskId, vdId, ok -> { matched.set(ok); latch.countDown(); });
      try { latch.await(350L, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (InterruptedException e) { return false; }
      if (matched.get()) return true;
      try { Thread.sleep(200L); } catch (InterruptedException e) { return false; }
    }
    return false;
  }

  public static Device getDevice(String uuid) {
    Client client = allClient.get(uuid);
    if (client == null) return null;
    return client.device;
  }

  public static ClientController getClientController(String uuid) {
    Client client = allClient.get(uuid);
    if (client == null) return null;
    return client.clientController;
  }

  // 判定目标编码不支持时静默关闭会话（不弹「连接断开」、不触发自动重连；close(null) 内部不做任何 Toast）
  public static void markCodecFailureAndClose(String uuid) {
    Client client = allClient.get(uuid);
    if (client == null || client.isClosed) return;
    new Thread(() -> client.close(null), "easycontrol-codec-close").start();
  }

  public static void sendAction(String uuid, String action, ByteBuffer byteBuffer, int delay) {
    if (action == null || uuid == null) return;
    if (action.equals("start")) {
      for (Device device : AdbTools.devicesList) if (Objects.equals(device.uuid, uuid)) startDevice(device);
    } else {
      Client client = allClient.get(uuid);
      if (client == null) return;
      if (action.equals("close")) {
        // 关闭包含解码器/Socket 释放等耗时操作，放到后台线程执行，避免阻塞 UI 线程卡顿
        new Thread(() -> client.close(byteBuffer), "easycontrol-close").start();
      } else {
        if (client.clientController == null) return;
        client.clientController.handleAction(action, byteBuffer, delay);
      }
    }
  }

  /**
   * 连接后/断开后的 ADB 电源操作（非工具，走独立 ADB 连接）。
   * 亮屏/熄屏管背光层（KEYCODE_WAKEUP=224 / KEYCODE_SLEEP=223，均幂等）；
   * 锁屏/解锁均用 POWER 键 toggle + 状态判定：按主屏背光(Display State)判断锁定/解锁态——
   * 亮屏(ON)=解锁态、熄屏(OFF)=锁定态；锁屏仅亮屏时按 POWER 熄灭、解锁仅熄屏时按 POWER 点亮，
   * 已是目标态则跳过，避免反复翻转。（部分 ROM 如 ColorOS 的 POWER 只切背光、mWakefulness 恒为 Awake，
   * 故用 Display State 判定更可靠。）两组互斥各自二选一，可各执行一个；带延迟等待状态稳定。
   */
  public static void runPowerActions(Device device, boolean onConnect) {
    if (device == null || device.isTempDevice()) return;
    boolean wake, sleep, lock, unlock;
    int delaySec;
    if (onConnect) {
      wake = device.wakeOnConnectAdb; sleep = device.sleepOnConnectAdb;
      lock = device.lockOnConnectAdb; unlock = device.unlockOnConnectAdb;
      delaySec = device.connectOpDelay;
    } else {
      wake = device.wakeOnCloseAdb; sleep = device.sleepOnCloseAdb;
      lock = device.lockOnCloseAdb; unlock = device.unlockOnCloseAdb;
      delaySec = device.closeDelay;
    }
    if (!wake && !sleep && !lock && !unlock) return;
    if (delaySec < 0 || delaySec > 60) delaySec = 2;
    StringBuilder cmd = new StringBuilder("sleep ").append(delaySec).append("; ");
    // 背光层：亮屏 / 熄屏（互斥，二选一）
    if (wake) cmd.append("input keyevent 224; ");       // KEYCODE_WAKEUP
    else if (sleep) cmd.append("input keyevent 223; "); // KEYCODE_SLEEP
    // 锁屏 / 解锁（互斥，二选一）：均用 POWER 键 toggle，带状态判定避免反复翻转。
    // 用主屏背光状态判断：亮屏(ON)=解锁态、熄屏(OFF)=锁定态（部分 ROM 的 mWakefulness 恒为 Awake，不可靠）。
    // - 锁屏：仅当背光仍亮(ON，解锁态)时才按 POWER 熄灭锁定；已熄屏(OFF)则跳过
    // - 解锁：仅当背光已灭(OFF，锁定态)时才按 POWER 点亮解锁；已亮(ON)则跳过
    final String displayState = "dumpsys display | grep -m1 'Display State='";
    if (lock) cmd.append(displayState).append(" | grep -q 'ON' && input keyevent 26; ");
    else if (unlock) cmd.append(displayState).append(" | grep -q 'OFF' && input keyevent 26; ");
    AdbTools.runOnceCmd(device, cmd.toString(), ignored -> { });
  }

  private void close(ByteBuffer byteBuffer) {
    if (isClosed) return;
    isClosed = true;
    // 投屏保活：减少引用，最后一个连接断开时停止前台服务、释放锁
    KeepAliveService.release(AppData.applicationContext);
    // 临时设备
    boolean isTempDevice = device.isTempDevice();
    // 更新数据库：ephemeral 是投屏方式选择临时 clone 的配置，不写回设备默认配置
    if (!isTempDevice && !device.ephemeral) AppData.dbHelper.update(device);
    allClient.remove(device.uuid);
    // 投屏连接关闭：刷新设备列表，立即移除投屏中流动边框（无需跳转页面/onResume）
    notifyDeviceListUpdated();
    // 断开后 ADB 电源操作：用独立 ADB 连接执行，不走即将关闭的 scrcpy control 通道。
    runPowerActions(device, false);
    // 连接时关闭背光且连接前屏幕本来熄灭：若未配置断开后 ADB 电源操作，
    // 断开时将系统恢复到 Asleep（避免镜像/虚拟屏保活后停留在 Awake 且背光关闭的状态）
    if (device.lightOffOnConnect && clientStream != null && clientStream.getScrcpyStream() != null
        && !clientStream.getScrcpyStream().initialScreenOn
        && !device.wakeOnCloseAdb && !device.sleepOnCloseAdb
        && !device.lockOnCloseAdb && !device.unlockOnCloseAdb) {
      AdbTools.runOnceCmd(device, "input keyevent 223", ignored -> { });
    }
    // 关闭组件：先通知控制器移除界面（hide 通过 uiHandler 异步执行），再在后台释放解码器/流
    if (taskSwitchDaemon != null) taskSwitchDaemon.stop();
    if (clientController != null) clientController.close();
    if (clientPlayer != null) clientPlayer.close();
    if (clientStream != null) clientStream.close();
    // 如果设置了自动重连
    if (byteBuffer != null) {
      PublicTools.logToast("Client", new String(byteBuffer.array()), true);
      if (device.reconnectOnClose) startDevice(device);
    }
  }

}
