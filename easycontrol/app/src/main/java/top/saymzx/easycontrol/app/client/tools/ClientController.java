package top.saymzx.easycontrol.app.client.tools;

import static android.content.ClipDescription.MIMETYPE_TEXT_PLAIN;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.provider.Settings;
import android.util.Pair;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;

import androidx.annotation.NonNull;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.view.FullActivity;
import top.saymzx.easycontrol.app.client.view.SmallView;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.scrcpy.VideoStats;
import top.saymzx.easycontrol.app.scrcpy.RemoteStats;
import top.saymzx.easycontrol.app.client.view.PerfHud;
import top.saymzx.easycontrol.app.client.view.ScreenFreezeHint;
import top.saymzx.easycontrol.app.helper.PerfHudItems;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;

public class ClientController implements SurfaceHolder.Callback {
  private final Device device;
  // 导航条显示状态：全屏/小窗切换时共享同一份运行时状态，避免被连接配置重置
  private boolean navBarShown = true;
  private final ClientStream clientStream;
  private final MyInterface.MyFunction handle;
  // 视频渲染使用 SurfaceView 直出 SurfaceFlinger：
  // 实测（解码入队时间戳与 SurfaceFlinger --latency 对齐）SurfaceView 从解码入队到实际送显
  // 稳定约 65ms；TextureView 仅到 updateTexImage 就要 ~75ms，再叠加 HWUI 绘制与呈现 ~20ms，
  // 端到端反而多出约 25~30ms，并且 SurfaceView 不经过 UI 线程 vsync 重绘，抗 UI 抖动更好。
  private final SurfaceView surfaceView = new SurfaceView(AppData.applicationContext);
  private Surface currentSurface;
  private volatile ClientPlayer clientPlayer;
  private volatile boolean playerStarting = false;
  // 投屏性能信息（FPS/速率/分辨率），由全屏/小窗的 HUD 订阅显示
  // FPS 统计用独立锁，避免解码输出回调阻塞在 ClientController 监视器上（视图切换等同步方法持锁较重）
  private final Object fpsLock = new Object();
  private long fpsFrameCount = 0;
  private long fpsLastTime = 0;
  private volatile int lastFps = 0;
  private volatile double lastMbps = 0;
  private java.lang.ref.WeakReference<PerfHud> perfHudRef;
  // 后台低频任务统一调度（剪贴板轮询/电源状态/远端性能采集共用一条后台线程，避免每会话起多条轮询线程）
  private long lastClipboardAt = 0L;
  private long lastPowerWatchAt = 0L;
  private long lastRemoteCollectAt = 0L;
  // 本会话独立的视频统计（由 ScrcpyPlayer 注入；多实例互不串扰）
  private volatile VideoStats videoStats;
  private final VideoStats emptyVideoStats = new VideoStats();
  public void setVideoStats(VideoStats stats) { this.videoStats = stats; updatePerfText(); }

  // ===== 熄屏可控（面板保持熄灭 + 系统不落入 Doze）& 黄/红状态小圆点提示 =====
  private ScreenOffControlManager screenOffControl;
  private volatile boolean panelOffHold = false;
  private volatile long lastRenderedFrameAtMs = 0L;
  private volatile boolean everRenderedFrame = false;
  // 红点判定：连续两次独立查询都确认 mWakefulness 非 Awake（查询失败/为 Awake 立即清零计数，杜绝误报）
  private volatile int nonAwakeConfirmCount = 0;
  private ScreenFreezeHint freezeHint;
  private android.view.ViewGroup freezeHintRoot;
  private final Runnable freezeCheckRunnable = new Runnable() {
    @Override public void run() {
      if (closed) return;
      if (freezeHint != null) refreshFreezeHint();
      AppData.uiHandler.postDelayed(this, 1000L);
    }
  };

  // 网络传输速率（Mbps），由 ScrcpyPlayer 每秒更新
  public void setBitrate(double mbps) {
    lastMbps = mbps;
    updatePerfText();
  }

  /** 实时解码输出帧率（每秒统计一次，不依赖 HUD 是否开启）。 */
  public int getLiveFps() { return lastFps; }

  /** 实时视频流码率 Mbps（每秒统计一次，不依赖 HUD 是否开启）。 */
  public double getLiveBitrateMbps() { return lastMbps; }

  // HUD 注册进来接收性能信息
  public void registerPerfHud(PerfHud hud) {
    perfHudRef = new java.lang.ref.WeakReference<>(hud);
    updatePerfText();
  }

  public void unregisterPerfHud(PerfHud hud) {
    if (perfHudRef != null && perfHudRef.get() == hud) perfHudRef = null;
  }

  private SmallView smallView;
  private FullActivity fullView;
  // 远端启动器全屏宿主（launcherHosted 会话专用）：切到小窗/Mini 时只隐藏 Activity 保留会话
  private volatile top.saymzx.easycontrol.app.client.view.RemoteLauncherActivity launcherFullView;

  public void setLauncherFullView(top.saymzx.easycontrol.app.client.view.RemoteLauncherActivity view) {
    this.launcherFullView = view;
  }

  public void clearLauncherFullView(top.saymzx.easycontrol.app.client.view.RemoteLauncherActivity view) {
    if (this.launcherFullView == view) this.launcherFullView = null;
  }
  // 当前视图状态：1=悬浮图标(Mini) 2=悬浮窗(Small) 3=全屏(Full)，供断线重连后恢复原状态
  public volatile int viewMode = 0;
  // 远端启动器会话的当前页面状态（0=桌面 1=APP 2=多任务）：全屏 Activity 与小窗 SmallView 共用同一份状态
  public volatile int launcherUiState = 0;
  public volatile String launcherCurrentPkg = "";

  private Pair<Integer, Integer> videoSize;
  private Pair<Integer, Integer> maxSize;
  private Pair<Integer, Integer> surfaceSize;
  // 小窗拖拽时的自由宽高（直接指定 textureView 尺寸，绕开按比例 contain 缩放，保证跟手）
  private Pair<Integer, Integer> smallWindowSize;
  // 控制台平铺窗格固定像素尺寸（非空时 SurfaceView 尺寸不再按 maxSize 重算）
  private Pair<Integer, Integer> consolePaneSize;
  // 拖动分隔棒/等待远端新分辨率帧期间：强制按窗格尺寸铺满拉伸，不使用等比留边；
  // 收到远端新画面（videoAspect 变化）后清除该标记，恢复正常适配。
  private boolean consoleStretch = false;

  public interface VideoSizeListener {
    void onVideoSizeChanged(int width, int height);
  }
  private volatile VideoSizeListener videoSizeListener;

  public void setVideoSizeListener(VideoSizeListener listener) {
    this.videoSizeListener = listener;
  }

  private void notifyVideoSizeChanged(int width, int height) {
    if (width <= 0 || height <= 0) return;
    final VideoSizeListener listener = videoSizeListener;
    if (listener == null) return;
    AppData.uiHandler.post(() -> {
      VideoSizeListener current = videoSizeListener;
      if (current != null) current.onVideoSizeChanged(width, height);
    });
  }

  // 执行线程：触控/控制动作需要低延迟，提升到显示级优先级
  private final HandlerThread mainThread = new HandlerThread("easycontrol_client_main", Process.THREAD_PRIORITY_URGENT_DISPLAY);
  private Handler mainHandler;
  // 触控专用高优先级发送线程：与菜单/心跳等控制动作隔离，保证触控包按序且不排队
  private final HandlerThread touchThread = new HandlerThread("easycontrol_touch", Process.THREAD_PRIORITY_URGENT_DISPLAY);
  private Handler touchHandler;
  // 剪贴板/电源/远端性能等低频后台任务共用一个后台 HandlerThread，避免每会话起多条轮询线程
  private final HandlerThread bgThread = new HandlerThread("easycontrol_bg", Process.THREAD_PRIORITY_BACKGROUND);
  private Handler bgHandler;
  private volatile boolean closed = false;

  public ClientController(Device device, ClientStream clientStream, MyInterface.MyFunction handle) {
    this.device = device;
    this.navBarShown = true; // 悬浮导航胶囊默认常驻显示，不再由「打开导航栏显示」开关控制
    this.clientStream = clientStream;
    this.handle = handle;
    mainThread.start();
    mainHandler = new Handler(mainThread.getLooper());
    touchThread.start();
    touchHandler = new Handler(touchThread.getLooper());
    bgThread.start();
    bgHandler = new Handler(bgThread.getLooper());
    surfaceView.getHolder().addCallback(this);
    setTouchListener();
    // 启动子服务
    mainHandler.post(this::otherService);
    bgHandler.postDelayed(bgTick, 2000L);
    // 启动远端性能采集（低频、按需）
    RemoteStats.reset();
    lastRenderedFrameAtMs = System.currentTimeMillis();
    startScreenOffControlIfNeeded();
    AppData.uiHandler.postDelayed(freezeCheckRunnable, 1500L);
  }

  // 统一后台慢速任务节拍（1s 心跳，按各自周期触发）：替代原先 clipboard/powerWatch/remoteStats 三条独立线程
  private final Runnable bgTick = new Runnable() {
    @Override public void run() {
      if (closed) return;
      long now = System.currentTimeMillis();
      if (device.listenClip && now - lastClipboardAt >= 2000L) {
        lastClipboardAt = now;
        try { checkClipBoard(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      if (viewMode == 2 || viewMode == 3) {
        if (now - lastPowerWatchAt >= 3000L) {
          lastPowerWatchAt = now;
          String s = queryWakefulnessForDot();
          if (s != null && s.contains("mWakefulness=")) {
            if (s.contains("mWakefulness=Awake")) nonAwakeConfirmCount = 0;
            else nonAwakeConfirmCount++;
          } else {
            // ADB 查询失败不算证据，直接清零避免把查询超时的几秒误累计成休眠时长
            nonAwakeConfirmCount = 0;
          }
        }
      } else {
        nonAwakeConfirmCount = 0;
      }
      if (now - lastRemoteCollectAt >= 3000L) {
        lastRemoteCollectAt = now;
        try { collectRemoteIfNeeded(); } catch (Exception ignored) {
          // 断开或命令失败时静默，下一轮重试；连接断开由 otherService 负责重连
        }
      }
      bgHandler.postDelayed(this, 1000L);
    }
  };

  private String queryWakefulnessForDot() {
    try {
      if (clientStream == null) return null;
      return clientStream.runShell("dumpsys power | grep -m1 mWakefulness=");
    } catch (Exception e) {
      return null;
    }
  }

  /**
   * 熄屏可控保持：
   * - 连接时配置了「连接时关闭背光」或被控物理面板在连接前本来就是熄的：进入 off 模式，保持物理面板 powerMode=Off（不亮屏），
   *   同时由设备端 helper 周期对 display 0 刷 userActivity 防止系统掉 Doze，息屏下触控持续有效。
   * - 其它情况进入 awake 模式（只刷 userActivity 防 Doze、不改面板亮灭）；非镜像（虚拟屏）会话必开，解决服务端 keep_active
   *   只刷虚拟屏 displayId 导致主屏超时 Doze、触控被系统丢弃的问题。
   */
  private void startScreenOffControlIfNeeded() {
    boolean initialPanelOff = device.lightOffOnConnect;
    try {
      if (!initialPanelOff && clientStream != null && clientStream.getScrcpyStream() != null) {
        initialPanelOff = !clientStream.getScrcpyStream().initialScreenOn;
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    panelOffHold = initialPanelOff;
    boolean isMirror = device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
    if (device.consoleHosted) return; // 控制台多窗场景不逐会话起熄屏 helper，避免多进程开销
    if (!initialPanelOff && isMirror) return; // 主屏镜像时服务端 keep_active 本就刷 display 0
    try {
      screenOffControl = new ScreenOffControlManager(device, initialPanelOff ? "off" : "awake");
      screenOffControl.start();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  public void handleAction(String action, ByteBuffer byteBuffer, int delay) {
    if (delay == 0) mainHandler.post(() -> handleAction(action, byteBuffer));
    else mainHandler.postDelayed(() -> handleAction(action, byteBuffer), delay);
  }

  private void handleAction(String action, ByteBuffer byteBuffer) {
    try {
      switch (action) {
        case "changeToSmall":
          changeToSmall();
          break;
        case "changeToFull":
          changeToFull();
          break;
        case "changeToMini":
          changeToMini(byteBuffer);
          break;
        case "buttonPower":
          clientStream.writeToMain(ControlPacket.createPowerKeyEvent());
          break;
        case "buttonWake":
          panelOffHold = false;
          if (screenOffControl == null) {
            screenOffControl = new ScreenOffControlManager(device, "awake");
            screenOffControl.start();
          } else {
            screenOffControl.setPanelOff(false);
          }
          clientStream.writeToMain(ControlPacket.createPowerEvent(1));
          break;
        case "buttonLock":
          clientStream.writeToMain(ControlPacket.createPowerEvent(0));
          break;
        case "buttonLight":
          panelOffHold = false;
          if (screenOffControl == null) {
            screenOffControl = new ScreenOffControlManager(device, "awake");
            screenOffControl.start();
          } else {
            screenOffControl.setPanelOff(false);
          }
          clientStream.writeToMain(ControlPacket.createLightEvent(Display.STATE_ON));
          break;
        case "buttonLightOff":
          panelOffHold = true;
          if (screenOffControl == null) {
            screenOffControl = new ScreenOffControlManager(device, "off");
            screenOffControl.start();
          } else {
            screenOffControl.setPanelOff(true);
          }
          clientStream.writeToMain(ControlPacket.createLightEvent(Display.STATE_UNKNOWN));
          break;
        case "buttonBack":
          clientStream.writeToMain(ControlPacket.createKeyEvent(4, 0));
          break;
        case "buttonHome":
          clientStream.writeToMain(ControlPacket.createKeyEvent(3, 0));
          break;
        case "buttonSwitch":
          clientStream.writeToMain(ControlPacket.createKeyEvent(187, 0));
          break;
        case "buttonRotate":
          clientStream.writeToMain(ControlPacket.createRotateEvent());
          break;
        case "keepAlive":
          clientStream.writeToMain(ControlPacket.createKeepAlive());
          break;
        case "checkSizeAndSite":
          checkSizeAndSite();
          break;
        case "checkClipBoard":
          checkClipBoard();
          break;
        case "updateSite":
          updateSite(byteBuffer);
          break;
        default:
          if (byteBuffer == null) break;
        case "writeScrcpyControl":
          if (byteBuffer != null) clientStream.writeScrcpyControl(byteBuffer);
          break;
        case "writeByteBuffer":
          // 空载荷直接跳过，避免 writeToMain 内 rewind() 抛 NPE 被误判为连接断开
          if (byteBuffer != null) clientStream.writeToMain(byteBuffer);
          break;
        case "updateMaxSize":
          updateMaxSize(byteBuffer);
          break;
        case "setSmallWindowSize":
          setSmallWindowSize(byteBuffer);
          break;
        case "updateVideoSize":
          updateVideoSize(byteBuffer);
          break;
        case "runShell":
          runShell(byteBuffer);
          break;
        case "setClipBoard":
          setClipBoard(byteBuffer);
          break;
      }
    } catch (Exception ignored) {
      byte[] err = ("controller" + AppData.applicationContext.getString(R.string.toast_stream_closed) + action).getBytes(StandardCharsets.UTF_8);
      Client.sendAction(device.uuid, "close", ByteBuffer.wrap(err), 0);
    }
  }

  private void otherService() {
    // 检测 ADB 连接是否被系统切断（国产 ROM 后台会强制重置后台 app 的 socket）。
    // control 流被关说明整条 ADB 连接已断，触发自动重连；此检测不受网络限制影响（纯本地状态）。
    if (clientStream != null && clientStream.isConnectionLost()) {
      Client.requestReconnect(device.uuid);
      return; // 不再排下一轮心跳，重连会重建 controller
    }
    handleAction("keepAlive", null, 0);
    handleAction("checkSizeAndSite", null, 0);
    mainHandler.postDelayed(this::otherService, 2000);
  }

  public boolean isNavBarShown() {
    return navBarShown;
  }

  public void setNavBarShown(boolean shown) {
    this.navBarShown = shown;
  }

  public void setFullView(FullActivity fullView) {
    this.fullView = fullView;
  }

  public SurfaceView getTextureView() {
    return surfaceView;
  }

  public Surface getCurrentSurface() {
    return currentSurface;
  }

  public void setClientPlayer(ClientPlayer player) {
    clientPlayer = player;
  }

  public void onVideoFrameRendered() {
    // 每渲染一帧统计一次 FPS（由解码输出回调驱动，替代 TextureView 回调）。
    // 不与方法级 synchronized 共用监视器：解码输出回调只做极轻量的计数，不能被 UI 视图切换卡住。
    everRenderedFrame = true;
    lastRenderedFrameAtMs = System.currentTimeMillis();
    boolean postUpdate = false;
    synchronized (fpsLock) {
      fpsFrameCount++;
      long now = System.currentTimeMillis();
      if (fpsLastTime == 0) fpsLastTime = now;
      long elapsed = now - fpsLastTime;
      if (elapsed >= 1000) {
        lastFps = (int) (fpsFrameCount * 1000 / elapsed);
        fpsFrameCount = 0;
        fpsLastTime = now;
        postUpdate = true;
      }
    }
    if (postUpdate) AppData.uiHandler.post(() -> {
      updatePerfText();
      refreshFreezeHint();
    });
  }

  public Device getDevice() {
    return device;
  }

  /** 复用本会话已有 ADB 连接做轻量状态查询，避免每次轮询新建 TCP 连接/握手。 */
  public top.saymzx.easycontrol.app.adb.Adb getSessionAdb() {
    try {
      if (clientStream != null) return clientStream.getAdb();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return null;
  }

  // 本机键盘输入文本同步：英文/数字/符号走 injectText 按键注入；中文/表情走剪贴板自动粘贴（允许覆盖被控剪贴板）
  public void sendLocalInputText(String text) {
    if (text == null || text.isEmpty()) return;
    boolean ascii = true;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c < 32 || c > 126) { ascii = false; break; }
    }
    if (ascii) handleAction("writeScrcpyControl", top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.injectText(text), 0);
    else handleAction("writeScrcpyControl", top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.setClipboard(text, true), 0);
  }

  public void sendLocalInputKey(int keyCode, int meta) {
    handleAction("writeByteBuffer", ControlPacket.createKeyEvent(keyCode, meta), 0);
  }

  public String getImePolicyUsed() {
    if (clientStream != null && clientStream.getScrcpyStream() != null) {
      return clientStream.getScrcpyStream().imePolicyUsed;
    }
    return "default";
  }

  public String getTargetImePolicyForMode(boolean localKb) {
    int sdk = (clientStream != null && clientStream.getScrcpyStream() != null) ? clientStream.getScrcpyStream().remoteSdk : 30;
    if (sdk < 29) return "default";
    // 非镜像策略恒为 local（与 ScrcpyStream 启动参数一致），切换键盘无需因策略变化重连
    if (device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR) return "local";
    if (localKb && sdk >= 31) return "hide";
    if (localKb) return "local";
    return "default";
  }

  // scrcpy 方案：连接成功后注入视频尺寸，驱动触摸坐标换算与画面缩放
  public void setScrcpyVideoSize(int width, int height) {
    if (width <= 0 || height <= 0) return;
    this.videoSize = new Pair<>(width, height);
    // 只在容器尚未提供可用尺寸时兜底；不能用视频原始尺寸覆盖 FullActivity/SmallView 传入的容器尺寸，
    // 否则全屏/小窗会按视频原生分辨率显示（画面缩在中间，无法铺满）。
    if (this.surfaceSize == null) this.surfaceSize = new Pair<>(width, height);
    if (this.maxSize == null) this.maxSize = new Pair<>(width, height);
    updatePerfText();
    AppData.uiHandler.post(this::reCalculateTextureViewSize);
    notifyVideoSizeChanged(width, height);
  }

  // decoder 真实输出尺寸校正：只更新视频比例，不覆盖全屏/小窗容器已设置的 maxSize，
  // 保证按容器可用空间 contain 缩放（长边完整显示，不裁切）。
  private volatile int consolePendingVideoW = 0, consolePendingVideoH = 0;
  private int consoleDensitySeq = 0;
  private final Runnable clearConsoleStretchFallback = () -> {
    if (consolePendingVideoW == 0) return;
    consolePendingVideoW = 0;
    consolePendingVideoH = 0;
    consoleStretch = false;
    reCalculateTextureViewSize();
  };

  /** 控制台窗格远端尺寸/DPI 同步：先拉伸当前画面铺满新窗格，再改驻留屏尺寸/DPI（或回退 flex 分辨率下发）。 */
  public void consoleResizeRemote(int w, int h, int dpi, int paneW, int paneH) {
    if (w <= 0 || h <= 0 || closed) return;
    consolePendingVideoW = w;
    consolePendingVideoH = h;
    setConsoleStretchSize(paneW, paneH);
    final int seq = ++consoleDensitySeq;
    int residentVd = getResidentVdDisplayId();
    if (residentVd > 0) {
      scheduleConsoleResidentSize(residentVd, w, h, dpi, seq, 0);
    } else {
      handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent(w, h), 0);
      scheduleConsoleDensity(dpi, seq, 0);
    }
    AppData.uiHandler.removeCallbacks(clearConsoleStretchFallback);
    AppData.uiHandler.postDelayed(clearConsoleStretchFallback, 2600L);
  }

  public int getResidentVdDisplayId() {
    try {
      if (clientStream != null && clientStream.getScrcpyStream() != null) {
        int id = clientStream.getScrcpyStream().residentVdDisplayId;
        if (id > 0) return id;
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return -1;
  }

  private void scheduleConsoleResidentSize(int vdId, int w, int h, int dpi, int seq, int attempt) {
    if (bgHandler == null) return;
    bgHandler.postDelayed(() -> {
      if (closed || seq != consoleDensitySeq) return;
      try {
        // 该虚拟屏若曾被 wm size/density 设置过 override，会覆盖 holders 原地 resize 的尺寸/密度，
        // 表现为画布缩放不生效或点开 APP 分辨率不对；先清掉 override，让 VirtualDisplay.resize 的新基准尺寸/密度真正生效。
        try {
          if (clientStream != null) {
            clientStream.runShell("wm size reset -d " + vdId);
            clientStream.runShell("wm density reset -d " + vdId);
          }
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        top.saymzx.easycontrol.app.scrcpy.VdHolderManager.writeResizeRequest(clientStream.getAdb(), vdId, w, h, dpi);
      } catch (Exception e) {
        top.saymzx.easycontrol.app.helper.AppLog.ignored(e);
        if (attempt < 5 && !closed && seq == consoleDensitySeq) {
          scheduleConsoleResidentSize(vdId, w, h, dpi, seq, attempt + 1);
        }
      }
    }, attempt == 0 ? 60L : 450L);
  }

  private void scheduleConsoleDensity(int dpi, int seq, int attempt) {
    if (dpi <= 0 || bgHandler == null) return;
    bgHandler.postDelayed(() -> {
      if (closed || seq != consoleDensitySeq || dpi <= 0) return;
      int dispId = getTargetImeDisplayId();
      if (dispId <= 0) {
        if (attempt < 14) scheduleConsoleDensity(dpi, seq, attempt + 1);
        return;
      }
      try {
        clientStream.runShell("wm density " + dpi + " -d " + dispId);
      } catch (Exception e) {
        top.saymzx.easycontrol.app.helper.AppLog.ignored(e);
      }
    }, attempt == 0 ? 220L : 500L);
  }

  public void updateVideoAspect(int width, int height) {
    if (width <= 0 || height <= 0) return;
    if (consolePendingVideoW > 0) {
      if (Math.abs(width - consolePendingVideoW) <= 16 && Math.abs(height - consolePendingVideoH) <= 16) {
        consolePendingVideoW = 0;
        consolePendingVideoH = 0;
        AppData.uiHandler.removeCallbacks(clearConsoleStretchFallback);
        this.videoSize = new Pair<>(width, height);
        // 远端新分辨率画面已经到达：恢复按视频比例适配（匹配则铺满）
        if (consoleStretch) consoleStretch = false;
        updatePerfText();
        AppData.uiHandler.post(this::reCalculateTextureViewSize);
      }
      return;
    }
    if (videoSize != null && videoSize.first == width && videoSize.second == height) return;
    this.videoSize = new Pair<>(width, height);
    // 远端新分辨率画面已经到达：恢复按视频比例适配（匹配则铺满，应用锁定方向则等比居中）
    if (consoleStretch) consoleStretch = false;
    if (surfaceSize == null) this.surfaceSize = new Pair<>(width, height);
    updatePerfText();
    AppData.uiHandler.post(this::reCalculateTextureViewSize);
    notifyVideoSizeChanged(width, height);
  }

  /** 当前视频画面尺寸（即被控设备按方向缩放后的宽高），用于小窗宽度适配。 */
  public Pair<Integer, Integer> getVideoSize() {
    return videoSize;
  }

  // ===== 首页「正在投屏」卡片：编码分辨率 vs 目标屏分辨率 =====
  private volatile int targetDisplayW = 0, targetDisplayH = 0;
  private volatile long targetDisplayQueryAtMs = 0L;
  private final java.util.concurrent.atomic.AtomicBoolean targetDisplayQuerying =
    new java.util.concurrent.atomic.AtomicBoolean(false);

  /** 视频编码分辨率（scrcpy 服务端编码器 session meta 的宽高，随编码重置实时更新）。 */
  public Pair<Integer, Integer> getEncodedVideoSize() {
    try {
      if (clientStream != null && clientStream.getScrcpyStream() != null) {
        top.saymzx.easycontrol.app.scrcpy.ScrcpyStream ss = clientStream.getScrcpyStream();
        if (ss.videoWidth > 0 && ss.videoHeight > 0) return new Pair<>(ss.videoWidth, ss.videoHeight);
      }
    } catch (Exception ignored) {}
    return getVideoSize();
  }

  /** 目标设备显示分辨率（缓存值，按当前屏幕方向，含后台定期刷新；未查询到时返回 null）。 */
  public Pair<Integer, Integer> getTargetDisplaySize() {
    if (targetDisplayW > 0 && targetDisplayH > 0
        && System.currentTimeMillis() - targetDisplayQueryAtMs > 3000L) {
      refreshTargetDisplaySizeAsync(null);
    } else if (targetDisplayW <= 0 && System.currentTimeMillis() - targetDisplayQueryAtMs > 1500L) {
      refreshTargetDisplaySizeAsync(null);
    }
    return targetDisplayW > 0 && targetDisplayH > 0 ? new Pair<>(targetDisplayW, targetDisplayH) : null;
  }

  /** 后台读取目标 Display 当前方向宽高（dumpsys window displays 中对应屏的 cur=WxH），完成后回调主线程。 */
  public void refreshTargetDisplaySizeAsync(Runnable onDoneUi) {
    if (closed || clientStream == null) {
      if (onDoneUi != null) AppData.uiHandler.post(onDoneUi);
      return;
    }
    if (!targetDisplayQuerying.compareAndSet(false, true)) {
      if (onDoneUi != null) AppData.uiHandler.postDelayed(onDoneUi, 450L);
      return;
    }
    targetDisplayQueryAtMs = System.currentTimeMillis();
    new Thread(() -> {
      try {
        int dispId = getTargetImeDisplayId();
        if (dispId >= 0) {
          String out = clientStream.runShell("dumpsys window displays");
          int[] wh = parseDisplayCurSize(out, dispId);
          if (wh[0] <= 0 || wh[1] <= 0) {
            wh = parseWmSizeForDisplay(clientStream.runShell("wm size -d " + dispId));
          }
          if (wh[0] > 0 && wh[1] > 0) {
            targetDisplayW = wh[0];
            targetDisplayH = wh[1];
          }
        }
      } catch (Exception ignored) {
        top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored);
      } finally {
        targetDisplayQuerying.set(false);
        if (onDoneUi != null) AppData.uiHandler.post(onDoneUi);
      }
    }, "lc-target-res-query").start();
  }

  private static int[] parseDisplayCurSize(String dump, int dispId) {
    int[] none = new int[]{0, 0};
    if (dump == null || dispId < 0) return none;
    String key = "mDisplayId=";
    String[] lines = dump.split("\n");
    for (int i = 0; i < lines.length; i++) {
      int idIdx = lines[i].indexOf(key);
      if (idIdx < 0) continue;
      int afterId = parseLeadingInt(lines[i], idIdx + key.length());
      if (afterId != dispId) continue;
      for (int j = i + 1; j < Math.min(lines.length, i + 20); j++) {
        String l = lines[j];
        if (l.contains("mDisplayId=")) break;
        int curIdx = l.indexOf("cur=");
        if (curIdx < 0) continue;
        int w = parseLeadingInt(l, curIdx + 4);
        int xIdx = l.indexOf('x', curIdx + 4);
        int h = xIdx > 0 ? parseLeadingInt(l, xIdx + 1) : 0;
        if (w > 0 && h > 0) return new int[]{w, h};
      }
    }
    return none;
  }

  private static int parseLeadingInt(String s, int from) {
    int i = from;
    while (i < s.length() && s.charAt(i) == ' ') i++;
    int start = i;
    while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
    if (i == start) return -1;
    try { return Integer.parseInt(s.substring(start, i)); } catch (Exception e) { return -1; }
  }

  private static int[] parseWmSizeForDisplay(String out) {
    if (out == null) return new int[]{0, 0};
    int idx = out.indexOf("size:");
    if (idx < 0) return new int[]{0, 0};
    int w = parseLeadingInt(out, idx + 5);
    int xIdx = out.indexOf('x', idx + 5);
    int h = xIdx > 0 ? parseLeadingInt(out, xIdx + 1) : 0;
    return new int[]{w, h};
  }

  /** 控制端自动旋转后让被控端跟随切换横竖方向：仅当远端画面方向与目标方向不一致时发送一次旋转指令，避免重复翻转。 */
  public void rotateRemoteToOrientation(boolean targetLandscape) {
    if (closed || clientStream == null) return;
    Pair<Integer, Integer> vs = getVideoSize();
    if (vs == null || vs.first == null || vs.second == null || vs.first <= 0 || vs.second <= 0) return;
    if ((vs.first > vs.second) == targetLandscape) return;
    handleAction("buttonRotate", null, 0);
  }

  /** 控制台平铺模式：把本会话 SurfaceView 限制在指定窗格像素尺寸内，并同步触摸归一化尺寸。
   *  若远端画面因应用锁定方向等原因与窗格比例不一致，按比例等比缩放居中显示，避免画面被拉伸变形。 */
  public void setConsolePaneSize(int width, int height) {
    if (width <= 0 || height <= 0) return;
    consolePaneSize = new Pair<>(width, height);
    surfaceSize = resolveConsoleDisplaySize();
    AppData.uiHandler.post(this::reCalculateTextureViewSize);
  }

  /** 拖动中使用：表面视图立即按窗格尺寸铺满拉伸（不保持比例），不改变远端分辨率。 */
  public void setConsoleStretchSize(int width, int height) {
    if (width <= 0 || height <= 0) return;
    consolePaneSize = new Pair<>(width, height);
    consoleStretch = true;
    surfaceSize = consolePaneSize;
    AppData.uiHandler.post(this::reCalculateTextureViewSize);
  }

  private Pair<Integer, Integer> resolveConsoleDisplaySize() {
    if (consolePaneSize == null) return null;
    int pw = consolePaneSize.first, ph = consolePaneSize.second;
    // 控制台窗格始终 100% 铺满整个窗格，不留黑边；分辨率同步后画面比例自然与窗格一致
    return new Pair<>(pw, ph);
  }

  private volatile String liveDecoderCodec = "";
  private volatile boolean liveHwDecoder = true;
  private volatile boolean liveDecoderMetaSet = false;

  public void setDecoderMeta(String codecLabel, boolean hw) {
    this.liveDecoderCodec = codecLabel == null ? "" : codecLabel;
    this.liveHwDecoder = hw;
    this.liveDecoderMetaSet = true;
  }

  /** 实际编码格式展示标签（H.264 / H.265 / AV1），解码器未就绪前回退配置编码。 */
  public String getLiveCodecDisplayLabel() {
    String raw = liveDecoderCodec;
    if (raw.isEmpty() && device != null) {
      String cfg = device.getVideoCodec();
      raw = "h265".equals(cfg) ? "H265" : ("av1".equals(cfg) ? "AV1" : "H264");
    }
    if ("H265".equalsIgnoreCase(raw) || "h265".equals(raw)) return "H.265";
    if ("AV1".equalsIgnoreCase(raw)) return "AV1";
    return "H.264";
  }

  public boolean isLiveHardwareDecoder() { return liveHwDecoder; }
  public long getLastRenderedFrameAtMs() { return lastRenderedFrameAtMs; }

  private synchronized void changeToFull() {
    if (device.launcherHosted) {
      // 恢复全屏前先抓当前小窗画面作过渡封面，遮挡跨窗口移交 Surface 时的短暂黑屏
      viewMode = 3;
      top.saymzx.easycontrol.app.client.view.RemoteLauncherActivity.captureTransitionSnapshot(getTextureView(), 150L, () ->
        AppData.uiHandler.post(() -> {
          hideOverlaysOnly();
          try {
            Intent intent = new Intent(AppData.applicationContext, top.saymzx.easycontrol.app.client.view.RemoteLauncherActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            intent.putExtra("uuid", device.getOriginUuid());
            intent.putExtra("restoreOverlay", true);
            int vdId = getTargetImeDisplayId();
            if (vdId > 0) intent.putExtra("reuseVdDisplayId", vdId);
            AppData.applicationContext.startActivity(intent);
          } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }));
      return;
    }
    viewMode = 3;
    // 必须在 uiHandler 里先移除小窗悬浮窗、再启动 FullActivity。
    // 若 startActivity 先于悬浮窗 removeView 执行，带 FLAG_NOT_FOCUSABLE 的悬浮窗会短暂盖在
    // 全屏 Activity 之上，导致 InputDispatcher 认为"有 focused application 但无 focused window"，
    // 按音量键(系统级按键)时等待焦点窗口超时 8 秒触发 ANR。
    hide();
    AppData.uiHandler.post(() -> {
      if (AppData.mainActivity != null && !AppData.mainActivity.isFinishing()) {
        Intent intent = new Intent(AppData.mainActivity, FullActivity.class);
        intent.putExtra("uuid", device.uuid);
        AppData.mainActivity.startActivity(intent);
      } else {
        Intent intent = new Intent(AppData.applicationContext, FullActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra("uuid", device.uuid);
        AppData.applicationContext.startActivity(intent);
      }
    });
  }

  public void attachExistingSmallView(SmallView sv) {
    this.smallView = sv;
    this.viewMode = 2;
  }

  private synchronized void changeToSmall() {
    // 先检查悬浮窗权限：无权限时不 hide() 销毁当前画面、不重建闪屏，直接弹 Soft UI 权限引导抽屉
    if (noFloatPermission()) {
      promptFloatPermission();
      return;
    }
    viewMode = 2;
    hide();
    if (smallView == null) smallView = new SmallView(device.uuid);
    AppData.uiHandler.post(smallView::show);
    updateSite(null);
  }

  private synchronized void changeToMini(ByteBuffer byteBuffer) {
    // 最小化不再显示任何桌面悬浮按钮，也不靠边吸附：
    // 仅隐藏全部投屏视图、保留后台会话，统一由主页「正在投屏」卡片管理（返回画面 / 关闭）
    viewMode = 1;
    hide();
  }

  /**
   * 缺悬浮窗权限时的小窗/最小化统一流程：
   * - 当前没有存活的全屏视图（如默认小窗启动/重连）：先落全屏播放保证视频管线（Surface）正常启动；
   * - 已经在全屏中：保持当前 FullActivity 不动（不 hide、不重建、不闪屏）；
   * - 在恢复态 Activity 上弹权限引导抽屉，授权后自动执行目标切换（changeToSmall）。
   */
  private void promptFloatPermission() {
    if (top.saymzx.easycontrol.app.ui.FloatPermissionHelper.isPromptOrAwaiting()) return;
    boolean hasAliveFull = fullView != null && !fullView.isFinishing() && !fullView.isDestroyed();
    if (!hasAliveFull) {
      changeToFull();
    }
    final String scene = !hasAliveFull ? "launch" : "switch";
    final Runnable[] pollShow = new Runnable[1];
    final int[] attempts = {0};
    pollShow[0] = new Runnable() {
      @Override public void run() {
        if (top.saymzx.easycontrol.app.ui.FloatPermissionHelper.isPromptOrAwaiting()) return;
        android.app.Activity act = top.saymzx.easycontrol.app.ui.LcActivity.getCurrentResumedActivity();
        if (act != null && (fullView == null || fullView.isFinishing() || act == fullView || attempts[0] >= 6)) {
          top.saymzx.easycontrol.app.ui.FloatPermissionHelper.showIfNeeded(act, scene, () ->
            handleAction("changeToSmall", null, 0));
          return;
        }
        if (++attempts[0] < 14) AppData.uiHandler.postDelayed(pollShow[0], 350L);
      }
    };
    AppData.uiHandler.postDelayed(pollShow[0], 450L);
  }

  // 检查悬浮窗权限
  private boolean noFloatPermission() {
    // 检查悬浮窗权限，防止某些设备如鸿蒙不兼容
    try {
      return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(AppData.applicationContext);
    } catch (Exception ignored) {
      return false;
    }
  }

  private void hideOverlaysOnly() {
    AppData.uiHandler.post(this::detachFreezeHintInternal);
    if (smallView != null) AppData.uiHandler.post(smallView::hide);
  }

  private synchronized void hide() {
    AppData.uiHandler.post(this::detachFreezeHintInternal);
    if (fullView != null) AppData.uiHandler.post(fullView::hide);
    fullView = null;
    if (launcherFullView != null) {
      final top.saymzx.easycontrol.app.client.view.RemoteLauncherActivity lfv = launcherFullView;
      launcherFullView = null;
      AppData.uiHandler.post(lfv::hideForOverlaySwitch);
    }
    if (smallView != null) AppData.uiHandler.post(smallView::hide);
  }

  public int getRemoteSdk() {
    if (clientStream != null && clientStream.getScrcpyStream() != null) {
      return clientStream.getScrcpyStream().remoteSdk;
    }
    return 30;
  }

  // 当前会话用于远端键盘显示策略（display_ime_policy）的目标 displayId：
  // 主屏镜像返回 0；单应用/扩展屏优先返回驻留虚拟屏 residentVdDisplayId，其次返回 ClientPlayer 已认领的虚拟屏 ID；
  // 非镜像但虚拟屏 ID 尚未解析完成时返回 -1（调用方可稍后重试）。
  public int getTargetImeDisplayId() {
    if (device == null || device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR) return 0;
    try {
      if (clientStream != null && clientStream.getScrcpyStream() != null) {
        int res = clientStream.getScrcpyStream().residentVdDisplayId;
        if (res > 0) return res;
      }
      ClientPlayer cp = clientPlayer;
      if (cp != null && cp.getVirtualDisplayId() != null) {
        return Integer.parseInt(cp.getVirtualDisplayId());
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return -1;
  }

  public void close() {
    closed = true;
    if (screenOffControl != null) screenOffControl.stop();
    AppData.uiHandler.removeCallbacks(freezeCheckRunnable);
    AppData.uiHandler.post(this::detachFreezeHintInternal);
    // 关闭投屏时恢复远端键盘策略/输入法，避免被控端后续本地操作键盘不弹
    try { KeyboardImeHelper.restoreMirror(device, this); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    KeyboardImeHelper.onControllerClosed(device, this);
    hide();
    bgThread.quitSafely();
    touchThread.quitSafely();
    mainThread.quitSafely();
    if (perfHudRef != null) perfHudRef.clear();
    currentSurface = null;
  }

  private static final int minLength = PublicTools.dp2px(200f);

  private void updateMaxSize(ByteBuffer byteBuffer) {
    applySmallMaxSizeSync(byteBuffer.getInt(), byteBuffer.getInt());
  }

  /** 设置小窗目标 maxSize 并按视频比例重算 SurfaceView 宽高：主线程调用同步生效，后台线程调用投递到主线程（SurfaceView 操作必须在 UI 线程）。 */
  public void applySmallMaxSizeSync(int rawWidth, int rawHeight) {
    this.maxSize = new Pair<>(Math.max(rawWidth, minLength), Math.max(rawHeight, minLength));
    this.smallWindowSize = null;
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
      reCalculateTextureViewSize();
    } else {
      AppData.uiHandler.post(this::reCalculateTextureViewSize);
    }
  }

  // 小窗拖拽：按视频比例强制等比设置画面尺寸，保证比例永不被拖乱。
  // 注意：本方法运行在后台 HandlerThread，操作 View 必须切回主线程，否则会抛
  // CalledFromWrongThreadException 并被误判为“连接断开”。
  // 强制规则：只取传入宽度作为缩放依据，高度一律按 videoSize 比例换算；
  // 最小尺寸下限取固定短边 minSmallShortEdgeDp（96dp，约为顶栏两枚按钮+边距的最小舒适宽度），不再锁死为初始小窗宽度。
  private static final float minSmallShortEdgeDp = 96f;

  // 小窗画面允许的最大宽高（像素）：保证含 20dp 外边距的窗口根宽高都严格小于物理屏幕可用范围，
  // 避免 SurfaceView 底层 surface 超出屏幕/父窗口后被 WindowManager/SurfaceFlinger 强裁、卡死放大或比例变形。
  public static Pair<Integer, Integer> getSmallWindowMaxPictureSize() {
    android.util.DisplayMetrics dm = PublicTools.getScreenSize();
    int statusBarH = PublicTools.dp2px(24f);
    try {
      int rid = AppData.applicationContext.getResources().getIdentifier("status_bar_height", "dimen", "android");
      if (rid > 0) statusBarH = AppData.applicationContext.getResources().getDimensionPixelSize(rid);
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    int maxW = dm.widthPixels - PublicTools.dp2px(56f); // 左右各留足外边距与屏幕呼吸空间
    int maxH = dm.heightPixels - statusBarH - PublicTools.dp2px(72f);
    return new Pair<>(Math.max(PublicTools.dp2px(160f), maxW), Math.max(PublicTools.dp2px(220f), maxH));
  }

  private int[] computeClampedSmallPicSize(int width, int height) {
    final int minEdge = PublicTools.dp2px(minSmallShortEdgeDp);
    // 拖拽自适应：宽高独立（不等比），直接用传入的宽高（虚拟屏分辨率会同步跟随），下限 96dp
    boolean dragResize = device.dragResize && device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
    Pair<Integer, Integer> maxPic = getSmallWindowMaxPictureSize();
    if (dragResize) {
      int finalWidth = Math.min(Math.max(width, minEdge), maxPic.first);
      int finalHeight = Math.min(Math.max(height > 0 ? height : width, minEdge), maxPic.second);
      return new int[]{finalWidth, finalHeight};
    } else if (videoSize != null && videoSize.first > 0 && videoSize.second > 0) {
      float ratio = (float) videoSize.first / videoSize.second;
      // 短边不小于 minEdge，同时宽高都不超过屏幕可容纳最大画面（超出时严格按原比例收敛宽度）
      int minW = ratio >= 1f ? Math.round(minEdge / ratio) : minEdge;
      int maxW = Math.min(maxPic.first, Math.round(maxPic.second * ratio));
      maxW = Math.max(minW, maxW);
      int w = Math.min(Math.max(width, minW), maxW);
      return new int[]{w, Math.round(w / ratio)};
    } else {
      int finalWidth = Math.max(width, 1);
      int finalHeight = Math.max(height > 0 ? height : finalWidth, 1);
      return new int[]{finalWidth, finalHeight};
    }
  }

  /** 主线程同步设置小窗画面宽高（四角缩放拖动时调用，保证尺寸变化与窗口位置补偿在同一帧生效）。 */
  public int[] applySmallWindowSizeSync(int width, int height) {
    int[] size = computeClampedSmallPicSize(width, height);
    smallWindowSize = new Pair<>(size[0], size[1]);
    surfaceSize = smallWindowSize;
    ViewGroup.LayoutParams layoutParams = surfaceView.getLayoutParams();
    layoutParams.width = size[0];
    layoutParams.height = size[1];
    surfaceView.setLayoutParams(layoutParams);
    return size;
  }

  private void setSmallWindowSize(ByteBuffer byteBuffer) {
    int width = byteBuffer.getInt();
    int height = byteBuffer.getInt();
    final int[] size = computeClampedSmallPicSize(width, height);
    AppData.uiHandler.post(() -> applySmallWindowSizeSync(size[0], size[1]));
  }

  private void updateVideoSize(ByteBuffer byteBuffer) {
    int width = byteBuffer.getInt();
    int height = byteBuffer.getInt();
    if (width <= 100 || height <= 100) return;
    this.videoSize = new Pair<>(width, height);
    updateSite(null);
    AppData.uiHandler.post(this::reCalculateTextureViewSize);
  }

  private void updateSite(ByteBuffer byteBuffer) {
    if (smallView == null || videoSize == null || !smallView.isShow()) return;
    int x;
    int y;
    boolean isAuto = byteBuffer == null;
    if (videoSize.first < videoSize.second) {
      x = isAuto ? device.smallX : byteBuffer.getInt();
      y = isAuto ? device.smallY : byteBuffer.getInt();
      device.smallX = x;
      device.smallY = y;
    } else {
      x = isAuto ? device.smallXLan : byteBuffer.getInt();
      y = isAuto ? device.smallYLan : byteBuffer.getInt();
      device.smallXLan = x;
      device.smallYLan = y;
    }
    AppData.uiHandler.post(() -> smallView.updateView(x, y));
  }

  // 重新计算TextureView大小
  private int fixedSurfaceW = -1;
  private int fixedSurfaceH = -1;

  // 固定底层 Surface 缓冲尺寸为视频原始尺寸：解码器 1:1 直出不走每帧软件缩放，由 SurfaceFlinger 硬件层缩放到 View 布局大小
  private void applySurfaceFixedSize() {
    if (videoSize == null || videoSize.first <= 0 || videoSize.second <= 0) return;
    int w = videoSize.first, h = videoSize.second;
    if (w == fixedSurfaceW && h == fixedSurfaceH) return;
    fixedSurfaceW = w;
    fixedSurfaceH = h;
    try {
      surfaceView.getHolder().setFixedSize(w, h);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  private void reCalculateTextureViewSize() {
    if (consolePaneSize != null) {
      applySurfaceFixedSize();
      Pair<Integer, Integer> display = resolveConsoleDisplaySize();
      if (display == null) return;
      ViewGroup.LayoutParams lp = surfaceView.getLayoutParams();
      if (lp == null) {
        lp = new android.widget.FrameLayout.LayoutParams(display.first, display.second, android.view.Gravity.CENTER);
      }
      lp.width = display.first;
      lp.height = display.second;
      surfaceView.setLayoutParams(lp);
      surfaceSize = display;
      return;
    }
    if (maxSize == null || videoSize == null) return;
    applySurfaceFixedSize();
    // 小窗自由拖拽期间，尺寸由 smallWindowSize 直接指定，不参与按比例缩放
    if (smallWindowSize != null && smallView != null && smallView.isShow()) return;
    Pair<Integer, Integer> maxSize = this.maxSize;
    if (smallView != null && smallView.isShow()) {
      if (videoSize.first < videoSize.second) maxSize = new Pair<>(this.maxSize.first, this.maxSize.first);
      else maxSize = new Pair<>(this.maxSize.second, this.maxSize.second);
    }
    // 根据原画面大小videoSize计算在maxSize空间内的最大缩放大小
    int tmp1 = videoSize.second * maxSize.first / videoSize.first;
    // 横向最大不会超出
    if (maxSize.second > tmp1) surfaceSize = new Pair<>(maxSize.first, tmp1);
      // 竖向最大不会超出
    else surfaceSize = new Pair<>(videoSize.first * maxSize.second / videoSize.second, maxSize.second);
    // 更新大小
    ViewGroup.LayoutParams layoutParams = surfaceView.getLayoutParams();
    layoutParams.width = surfaceSize.first;
    layoutParams.height = surfaceSize.second;
    surfaceView.setLayoutParams(layoutParams);
  }

  // 检查画面是否超出
  private void checkSizeAndSite() {
    // 碎碎念，感谢 波瑠卡 的关爱，今天一家四口一起去医院进年货去了，每人提了一袋子(´；ω；`)
    if (smallView != null) AppData.uiHandler.post(smallView::checkSizeAndSite);
  }

  // 设置视频区域触摸监听
  @SuppressLint("ClickableViewAccessibility")
  private void setTouchListener() {
    surfaceView.setOnTouchListener((view, event) -> {
      if (surfaceSize == null) return true;
      int action = event.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
        createTouchPacket(event, MotionEvent.ACTION_DOWN, event.getActionIndex());
      } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) createTouchPacket(event, MotionEvent.ACTION_UP, event.getActionIndex());
      else if (action == MotionEvent.ACTION_CANCEL) {
        // 触摸被系统/父视图取消（如边缘手势拦截）：为所有仍按下的指针补发 UP，避免被控端残留按下状态
        for (int i = 0; i < event.getPointerCount(); i++) createTouchPacket(event, MotionEvent.ACTION_UP, i);
      } else for (int i = 0; i < event.getPointerCount(); i++) createTouchPacket(event, MotionEvent.ACTION_MOVE, i);
      return true;
    });
  }

  // 从覆盖层（全屏左上角的三点按钮）透传一次点击到被控端。
  // 用屏幕绝对坐标并夹到 [0,1]，避开覆盖层 view 的 padding/rotation 造成的坐标偏差；
  // 这样点击三点所在区域就等价于点击被控端画面的同一位置（如左上角的返回）。
  public void forwardClick(float rawX, float rawY) {
    if (surfaceSize == null || surfaceView.getWidth() <= 0 || surfaceView.getHeight() <= 0) return;
    int[] loc = new int[2];
    surfaceView.getLocationOnScreen(loc);
    float x = (rawX - loc[0]) / surfaceView.getWidth();
    float y = (rawY - loc[1]) / surfaceView.getHeight();
    x = Math.max(0f, Math.min(1f, x));
    y = Math.max(0f, Math.min(1f, y));
    sendTouch(MotionEvent.ACTION_DOWN, 0, x, y);
    sendTouch(MotionEvent.ACTION_UP, 0, x, y);
  }

  private final int[] pointerList = new int[20];

  // 触控包缓冲区池：控制通道写侧已排空时可安全回收复用，避免高频拖动每个事件分配 ByteBuffer
  private final java.util.ArrayDeque<ByteBuffer> touchPacketPool = new java.util.ArrayDeque<>();
  private static final int TOUCH_PACKET_SIZE = 1 + 1 + 8 + 4 + 4 + 2 + 2 + 2 + 4 + 4;
  private static final int TOUCH_POOL_MAX = 8;

  private ByteBuffer acquireTouchPacket() {
    synchronized (touchPacketPool) {
      ByteBuffer b = touchPacketPool.poll();
      if (b != null) return b;
    }
    return ByteBuffer.allocate(TOUCH_PACKET_SIZE);
  }

  private void releaseTouchPacket(ByteBuffer b) {
    if (b == null) return;
    synchronized (touchPacketPool) {
      if (touchPacketPool.size() < TOUCH_POOL_MAX) touchPacketPool.offer(b);
    }
  }

  private void sendTouch(int action, long pointerId, float nx, float ny) {
    if (clientStream == null || closed) return;
    final ByteBuffer packet = clientStream.encodeTouchInto(acquireTouchPacket(), action, pointerId, nx, ny);
    if (packet == null) return;
    touchHandler.post(() -> {
      if (closed) { releaseTouchPacket(packet); return; }
      try {
        clientStream.writeScrcpyControl(packet);
        // 仅当写侧已排空（底层已消费该缓冲）才回收；ADB 模式排队中则交给 GC，避免污染待发数据
        if (clientStream.isControlDrained()) releaseTouchPacket(packet);
      } catch (Exception e) {
        byte[] err = ("controller" + AppData.applicationContext.getString(R.string.toast_stream_closed) + "touch").getBytes(StandardCharsets.UTF_8);
        Client.sendAction(device.uuid, "close", ByteBuffer.wrap(err), 0);
      }
    });
  }

  public void attachFreezeHint(android.view.ViewGroup root) {
    if (root == null) return;
    AppData.uiHandler.post(() -> {
      if (closed) return;
      if (freezeHint != null && freezeHint.getParent() == root) {
        lastRenderedFrameAtMs = System.currentTimeMillis();
        refreshFreezeHint();
        return;
      }
      detachFreezeHintInternal();
      freezeHintRoot = root;
      lastRenderedFrameAtMs = System.currentTimeMillis();
      freezeHint = new ScreenFreezeHint(root.getContext(), surfaceView);
      root.addView(freezeHint);
      refreshFreezeHint();
    });
  }

  public void detachFreezeHint(android.view.ViewGroup root) {
    AppData.uiHandler.post(() -> {
      if (freezeHintRoot == null || root == freezeHintRoot) detachFreezeHintInternal();
    });
  }

  private void detachFreezeHintInternal() {
    if (freezeHint != null) {
      try {
        if (freezeHint.getParent() instanceof android.view.ViewGroup)
          ((android.view.ViewGroup) freezeHint.getParent()).removeView(freezeHint);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      freezeHint = null;
    }
    freezeHintRoot = null;
  }

  private void refreshFreezeHint() {
    if (freezeHint == null || closed) return;
    boolean videoViewVisible = viewMode == 2 || viewMode == 3;
    // 红点：连续 >=2 次有效查询确认非 Awake（约 4 秒持续 Doze，期间触控/按键注入会被 InputDispatcher 丢弃）
    boolean uncontrollable = videoViewVisible && nonAwakeConfirmCount >= 2;
    // 黄点：画面帧停滞但未被确认为失控（画面未更新不一定代表控制失效）
    boolean stalled = videoViewVisible && everRenderedFrame
      && (System.currentTimeMillis() - lastRenderedFrameAtMs > 3500L);
    freezeHint.showDot(uncontrollable, !uncontrollable && stalled);
    if (uncontrollable || stalled) freezeHint.updatePosition();
  }

  private void createTouchPacket(MotionEvent event, int action, int i) {
    int x = (int) event.getX(i);
    int y = (int) event.getY(i);
    int p = event.getPointerId(i);
    if (action == MotionEvent.ACTION_MOVE) {
      // 减少发送极小抖动（阈值从 4px 降到 2px，降低慢速拖动迟滞）
      int flipX = pointerList[p] - x;
      int flipY = pointerList[10 + p] - y;
      if (flipX > -2 && flipX < 2 && flipY > -2 && flipY < 2) return;
    }
    pointerList[p] = x;
    pointerList[10 + p] = y;
    sendTouch(action, p, (float) x / surfaceSize.first, (float) y / surfaceSize.second);
  }

  // 剪切板
  private volatile String nowClipboardText = "";

  private void checkClipBoard() {
    if (!device.listenClip) return;
    ClipData clipBoard = AppData.clipBoard.getPrimaryClip();
    if (clipBoard != null && clipBoard.getItemCount() > 0) {
      String newClipBoardText = String.valueOf(clipBoard.getItemAt(0).getText());
      if (!Objects.equals(nowClipboardText, newClipBoardText)) {
        nowClipboardText = newClipBoardText;
        handleAction("writeByteBuffer", ControlPacket.createClipboardEvent(nowClipboardText), 0);
      }
    }
  }

  private void setClipBoard(ByteBuffer byteBuffer) {
    nowClipboardText = new String(byteBuffer.array());
    AppData.clipBoard.setPrimaryClip(ClipData.newPlainText(MIMETYPE_TEXT_PLAIN, nowClipboardText));
  }

  private void runShell(ByteBuffer byteBuffer) throws Exception {
    String cmd = new String(byteBuffer.array());
    clientStream.runShell(cmd);
  }

  private void ensurePlayerInit() {
    if (closed) return;
    Surface s = currentSurface;
    if (s == null || !s.isValid()) return;
    if (clientPlayer != null) {
      clientPlayer.updateSurface(s);
      return;
    }
    if (playerStarting) return;
    playerStarting = true;
    // handle.run() 会创建 ClientPlayer/ScrcpyPlayer，可能阻塞读第一帧，不能放主线程
    new Thread(() -> {
      try {
        handle.run();
      } finally {
        playerStarting = false;
      }
    }, "easycontrol-player-init").start();
  }

  @Override
  public void surfaceCreated(@NonNull SurfaceHolder holder) {
    if (closed) return;
    applySurfaceFixedSize();
    currentSurface = holder.getSurface();
    ensurePlayerInit();
  }

  @Override
  public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
    if (closed) return;
    Surface s = holder.getSurface();
    if (s != null && s.isValid()) {
      currentSurface = s;
      if (clientPlayer != null) clientPlayer.updateSurface(s);
    }
  }

  @Override
  public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
    currentSurface = null;
    ClientPlayer cp = clientPlayer;
    if (cp != null) cp.onSurfaceDestroyed();
  }

  private static final java.util.regex.Pattern WIFI_RSSI_PATTERN = java.util.regex.Pattern.compile("RSSI: (-?\\d+)");
  private static final java.util.regex.Pattern PING_TIME_PATTERN = java.util.regex.Pattern.compile("time=([0-9.]+) ms");

  // 远端性能采集：把所有勾选项合并成一条复合 shell 命令一次往返（替代原先最多 5 条独立 runShell 各拉一个 sh 进程）
  private void collectRemoteIfNeeded() throws Exception {
    if (!AppData.setting.getPerfHudEnabled()) return;
    if (clientStream == null || clientStream.isConnectionLost()) return;
    String sel = AppData.setting.getPerfHudItems();
    if (sel == null || sel.isEmpty()) return;
    boolean needCpu = PerfHudItems.has(sel, "cpu");
    boolean needMem = PerfHudItems.has(sel, "mem");
    boolean needBat = PerfHudItems.has(sel, "battery") || PerfHudItems.has(sel, "temp") || PerfHudItems.has(sel, "charging");
    boolean needWifi = PerfHudItems.has(sel, "wifi");
    String pingIp = null;
    if (PerfHudItems.has(sel, "ping")) {
      // 仅在勾选“网络延迟”且 HUD 启用时测；用主控 IP 在被控端 ping
      java.util.ArrayList<String> ips = PublicTools.getLocalIp().first;
      if (ips != null && !ips.isEmpty()) pingIp = ips.get(0);
    }
    if (!needCpu && !needMem && !needBat && !needWifi && pingIp == null) return;
    StringBuilder cmd = new StringBuilder();
    if (needCpu) cmd.append("echo __CPU__; dumpsys cpuinfo | grep -m1 'Load:'; ");
    if (needMem) cmd.append("echo __MEM__; cat /proc/meminfo | grep -E 'MemTotal|MemAvailable'; ");
    if (needBat) cmd.append("echo __BAT__; dumpsys battery | grep -E 'level:|temperature:|status:|AC powered:|USB powered:'; ");
    if (needWifi) cmd.append("echo __WIFI__; dumpsys wifi | grep -m1 'RSSI:'; ");
    if (pingIp != null) cmd.append("echo __PING__; ping -c 1 -W 1 ").append(pingIp).append("; ");
    String out = safeShell(cmd.toString());
    if (out == null) return;

    int level = -1;
    float temp = -1f;
    StringBuilder charge = new StringBuilder();
    long memTotal = -1, memAvail = -1;
    int section = 0;
    for (String raw : out.split("\n")) {
      String s = raw.trim();
      if (s.equals("__CPU__")) { section = 1; continue; }
      if (s.equals("__MEM__")) { section = 2; continue; }
      if (s.equals("__BAT__")) { section = 3; continue; }
      if (s.equals("__WIFI__")) { section = 4; continue; }
      if (s.equals("__PING__")) { section = 5; continue; }
      if (s.isEmpty()) continue;
      switch (section) {
        case 1:
          if (s.startsWith("Load:")) RemoteStats.setCpuLoad(s.substring(5).trim());
          break;
        case 2: {
          String[] parts = s.split("\\s+");
          if (parts.length >= 2) {
            try {
              if (parts[0].startsWith("MemTotal:")) memTotal = Long.parseLong(parts[1]);
              else if (parts[0].startsWith("MemAvailable:")) memAvail = Long.parseLong(parts[1]);
            } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          }
          break;
        }
        case 3:
          if (s.startsWith("level:")) {
            try { level = Integer.parseInt(s.substring(6).trim()); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          } else if (s.startsWith("temperature:")) {
            try { temp = Integer.parseInt(s.substring(12).trim()) / 10f; } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          } else if (s.startsWith("AC powered: true")) charge.append("AC ");
          else if (s.startsWith("USB powered: true")) charge.append("USB ");
          else if (s.startsWith("status:")) {
            try {
              int st = Integer.parseInt(s.substring(7).trim());
              if (st == 2) charge.append("放电");
              else if (st == 5) charge.append("满电");
            } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          }
          break;
        case 4: {
          java.util.regex.Matcher m = WIFI_RSSI_PATTERN.matcher(s);
          if (m.find()) {
            try { RemoteStats.setWifiRssi(Integer.parseInt(m.group(1))); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          }
          break;
        }
        case 5: {
          java.util.regex.Matcher m = PING_TIME_PATTERN.matcher(s);
          if (m.find()) {
            try { RemoteStats.setPingMs(Math.round(Double.parseDouble(m.group(1)))); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          }
          break;
        }
        default:
          break;
      }
    }
    if (needMem && memTotal > 0) {
      String mem = (memAvail >= 0 ? (memAvail / 1024) + "M/" : "") + (memTotal / 1024) + "M";
      RemoteStats.setMemory(mem);
    }
    if (needBat) RemoteStats.setBattery(level, temp, charge.toString().trim());
    AppData.uiHandler.post(this::updatePerfText);
  }

  // shell 命令失败不抛出，返回 null
  private String safeShell(String cmd) {
    try {
      return clientStream.runShell(cmd);
    } catch (Exception e) {
      return null;
    }
  }

  private static String perfStr(int resId) {
    return AppData.applicationContext.getString(resId);
  }

  // 每项一行，标签与数值用 \t 分隔（兼容英文含空格标签）；showTitle=false 时只输出数值
  private static void appendHudItem(StringBuilder sb, boolean[] firstFlag, String label, CharSequence value, boolean showTitle) {
    if (!firstFlag[0]) sb.append('\n');
    firstFlag[0] = false;
    if (showTitle) sb.append(label).append('\t');
    sb.append(value);
  }

  // 按用户勾选组装性能信息文本，推送给已注册的 HUD（每项一行，多语言标签）
  private void updatePerfText() {
    PerfHud hud = perfHudRef == null ? null : perfHudRef.get();
    if (hud == null) return;
    VideoStats vs = videoStats != null ? videoStats : emptyVideoStats;
    String sel = AppData.setting.getPerfHudItems();
    boolean showTitle = AppData.setting.getPerfHudShowTitle();
    StringBuilder sb = new StringBuilder();
    boolean[] first = {true};
    if (PerfHudItems.has(sel, "fps")) appendHudItem(sb, first, "FPS", String.valueOf(lastFps), showTitle);
    if (PerfHudItems.has(sel, "bitrate")) {
      appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_bitrate),
        String.format(java.util.Locale.US, "%.2f", lastMbps) + "Mbps", showTitle);
    }
    if (PerfHudItems.has(sel, "resolution") && videoSize != null) {
      appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_resolution),
        videoSize.first + "x" + videoSize.second, showTitle);
    }
    if (PerfHudItems.has(sel, "codec")) {
      appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_format), vs.getCodec(), showTitle);
    }
    if (PerfHudItems.has(sel, "hwdec")) {
      appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_hwdec),
        vs.isHardware() ? perfStr(R.string.ui_hud_hw) : perfStr(R.string.ui_hud_sw), showTitle);
    }
    if (PerfHudItems.has(sel, "decode")) {
      appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_decode), vs.getDecodeLatencyMs() + "ms", showTitle);
    }
    if (PerfHudItems.has(sel, "dropped")) {
      appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_dropped), String.valueOf(vs.getDroppedFrames()), showTitle);
    }
    if (PerfHudItems.has(sel, "errors")) {
      appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_errors), String.valueOf(vs.getDecodeErrors()), showTitle);
    }
    if (PerfHudItems.has(sel, "name")) {
      String name = vs.getCodecName();
      if (name != null && !name.isEmpty()) {
        if (name.length() > 32) name = name.substring(name.length() - 32);
        appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_decoder), name, showTitle);
      }
    }
    // ===== 远端性能（按需采集，3 秒刷新）=====
    if (PerfHudItems.has(sel, "cpu")) {
      String v = RemoteStats.getCpuLoad();
      if (!v.isEmpty()) appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_cpu), v, showTitle);
    }
    if (PerfHudItems.has(sel, "mem")) {
      String v = RemoteStats.getMemory();
      if (!v.isEmpty()) appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_mem), v, showTitle);
    }
    if (PerfHudItems.has(sel, "battery")) {
      int lv = RemoteStats.getBatteryLevel();
      if (lv >= 0) appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_battery), lv + "%", showTitle);
    }
    if (PerfHudItems.has(sel, "temp")) {
      float t = RemoteStats.getTemperature();
      if (t >= 0) appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_temp),
        String.format(java.util.Locale.US, "%.1f", t) + "℃", showTitle);
    }
    if (PerfHudItems.has(sel, "charging")) {
      String v = RemoteStats.getCharging();
      if (!v.isEmpty()) appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_charge), v, showTitle);
    }
    if (PerfHudItems.has(sel, "wifi")) {
      int r = RemoteStats.getWifiRssi();
      if (r != Integer.MIN_VALUE) appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_wifi), r + "dBm", showTitle);
    }
    if (PerfHudItems.has(sel, "ping")) {
      long p = RemoteStats.getPingMs();
      if (p >= 0) appendHudItem(sb, first, perfStr(R.string.ui_hud_lbl_ping), p + "ms", showTitle);
    }
    final String text = sb.toString();
    // 已在主线程时直接更新，避免每秒一次重复 post 到消息队列
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) hud.updateText(text);
    else AppData.uiHandler.post(() -> hud.updateText(text));
  }

}
