package top.saymzx.easycontrol.app.entity;

import java.util.Objects;

public class Device {
  public static final int TYPE_NETWORK = 1;
  public static final int TYPE_LINK = 2;
  public final String uuid;
  public final int type;
  public String name;
  public String address = "";
  public String startApp = "";
  // 自定义虚拟屏 PPI（density），0=使用被控端默认
  public int ppi = 0;
  public int adbPort = 5555;
  // true 表示通过 Android 11+ 原生「无线调试」随机 TLS 端口连接（ADB over TLS，配对码授权）；false 为传统 5555 明文 TCP
  public boolean adbTls = false;
  // 优先使用本机键盘（默认 false=弹远端键盘；true=弹本机软键盘，文字自动同步到远端输入框）
  public boolean useLocalKeyboard = false;
  public int serverPort = 25166;
  public boolean listenClip=true;
  public boolean isAudio = false;
  // 画面最大边长（控制清晰度）：0 = 跟随分辨率（scrcpy max_size=0，不缩放）
  public int maxSize = 0;
  // 已废弃：旧版“码流最大宽度”字段（仅保留数据库/备份兼容，读取时合并进 maxSize 并清零）
  public int streamMaxWidth = 0;
  public int maxFps = 60;
  public int maxVideoBit = 8;
  // 旧布尔开关仅作数据库/备份兼容保留；新代码统一用 videoCodec（"h264"/"h265"/"av1"），空串表示按 useH265 迁移或默认 h264
  public boolean useH265 = false;
  public String videoCodec = "";

  public String getVideoCodec() {
    return normalizeVideoCodec();
  }

  public String normalizeVideoCodec() {
    if (!"h264".equals(videoCodec) && !"h265".equals(videoCodec) && !"av1".equals(videoCodec)) {
      videoCodec = useH265 ? "h265" : "h264";
    }
    useH265 = "h265".equals(videoCodec);
    return videoCodec;
  }

  public void setVideoCodec(String codec) {
    if (!"h264".equals(codec) && !"h265".equals(codec) && !"av1".equals(codec)) codec = "h264";
    this.videoCodec = codec;
    this.useH265 = "h265".equals(codec);
  }
  // 解码模式：0=硬解优先(默认) 1=软解优先 2=只硬解 3=只软解
  public static final int DECODE_HW_FIRST = 0;
  public static final int DECODE_SW_FIRST = 1;
  public static final int DECODE_HW_ONLY = 2;
  public static final int DECODE_SW_ONLY = 3;
  public int videoDecodeMode = DECODE_HW_FIRST;
  public boolean connectOnStart = false;
  public boolean customResolutionOnConnect = false;
  public boolean wakeOnConnect = true;
  public boolean lightOffOnConnect = false;
  public boolean showNavBarOnConnect = true;
  public boolean changeToFullOnConnect = true; // 新建设备默认勾选「默认全屏启动」（旧设备读取数据库原值覆盖）
  public boolean followSystemRotation = true; // 全屏投屏界面是否跟随系统方向自动旋转；关闭后锁定当前方向
  public boolean keepWakeOnRunning = true;
  public boolean changeResolutionOnRunning = false;
  // 拖拽自适应：仅扩展屏/单应用生效。开启后虚拟屏分辨率=本机真实分辨率，小窗拖动时实时改虚拟屏分辨率
  public boolean dragResize = false;
  public boolean smallToMiniOnRunning = false;
  public boolean fullToMiniOnRunning = true;
  public boolean miniTimeoutOnRunning = false;
  // 【旧字段，仅用于数据库升级迁移，UI 与运行时不再使用】
  public boolean lockOnClose = false;
  public boolean screenOffOnClose = false;
  public boolean lightOnClose = false;
  // 自动重连
  public boolean reconnectOnClose = false;
  // ===== 连接后 ADB 操作（非工具，独立 ADB 连接执行）=====
  // 亮屏/熄屏互斥（背光层），锁屏/解锁互斥（keyguard 层）
  public boolean wakeOnConnectAdb = false;   // 连接后亮屏
  public boolean sleepOnConnectAdb = false;  // 连接后熄屏
  public boolean lockOnConnectAdb = false;   // 连接后锁屏
  public boolean unlockOnConnectAdb = false; // 连接后解锁
  public int connectOpDelay = 2;             // 连接后操作延迟（秒）
  // ===== 断开后 ADB 操作（非工具，独立 ADB 连接执行）=====
  public boolean wakeOnCloseAdb = false;     // 断开后亮屏
  public boolean sleepOnCloseAdb = false;    // 断开后熄屏
  public boolean lockOnCloseAdb = false;     // 断开后锁屏
  public boolean unlockOnCloseAdb = false;   // 断开后解锁
  // 断开时操作延迟（秒）：断开后等待 server cleanUp 完成再判断屏幕状态，默认 2 秒
  public int closeDelay = 2;
  // 单应用后台驻留时长（分钟）：默认 15；0=关闭驻留（退出即不保留），-1=一直保留（不过期）
  public int appResidentMinutes = 15;
  // 单应用最多同时驻留的虚拟屏数量：默认 3，超出时淘汰最久未投屏的；0=不限数量
  public int appResidentMaxCount = 3;
  // 桌面投屏多任务切换应用时过渡封面的遮挡与本地放大动画时长（毫秒）：越大动画越慢，用于等待扩展屏内部切换动画结束
  public int taskSwitchAnimMs = 1200;
  // 桌面扩展屏空闲回收时间（分钟）：屏上无用户 App 且未被投屏时空闲满该时长才释放扩展屏；0=永不自动回收
  public int launcherVdIdleMinutes = 15;
  // 宽高都留空时默认不生效；宽高都填写后自动生效（0 表示该参数为空）
  public int customResolutionWidth = 0;
  public int customResolutionHeight = 0;
  public int smallX = 200;
  public int smallY = 200;
  public int smallLength = 800;
  public int smallXLan = 200;
  public int smallYLan = 200;
  public int smallLengthLan = 800;
  public int miniX = 0;
  public int miniY = 200;
  // 设备列表排序序号（拖动排序后持久化）
  public int sortOrder = 0;

  // ===== 投屏方式选择（运行时字段，不写数据库）=====
  // 镜像 / 空扩展屏(虚拟屏无应用) / 单应用(虚拟屏+指定应用)
  public int castMode = CastMode.MIRROR;
  // 临时投屏配置：由投屏方式选择临时 clone 出来，close 时不写回设备默认配置
  public boolean ephemeral = false;
  // 由 RemoteLauncherActivity 内嵌全屏容器托管：不自动创建小窗/全屏窗口、不弹默认连接 loading、不弹悬浮窗权限引导
  public boolean launcherHosted = false;
  // 控制台平铺宿主：由 ConsoleActivity 把本会话 SurfaceView 挂进指定窗格，不走小窗/全屏自动切换
  public transient boolean consoleHosted = false;
  // 瞬时运行标记（不入库）：配置未开启全屏启动时，桌面投屏会话连接成功后直接进 SmallView 小窗而非全屏 Activity
  public transient boolean launcherOpenInSmall = false;
  // 独立桌面投屏的 holder 虚拟屏标识（transient 不写库）：为空走 LAUNCHER_VD_KEY 共享桌面屏；
  // 点设备卡「桌面投屏」按钮新建的实例各自持有唯一 key，在新建的独立虚拟屏上运行，互不冲突
  public transient String launcherVdKey = null;
  // 强制接管已有驻留扩展屏（>0 表示直接镜像该 displayId，不校验/不重建 holder、不修改其尺寸/DPI）
  public transient int takeoverVdDisplayId = -1;
  // 设备身份 id：同一设备可有多个投屏实例，每个实例 uuid 不同，但 originUuid 相同（不写数据库）
  public String originUuid = null;

  public Device(String uuid, int type) {
    this.uuid = uuid;
    this.type = type;
    this.name = uuid;
    // 新建对象默认填入本机分辨率与 PPI（不再留空）；从数据库读取的旧记录随后会被 cursor 中的实际值覆盖
    try {
      android.util.DisplayMetrics dm = top.saymzx.easycontrol.app.helper.PublicTools.getScreenSize();
      if (dm == null || dm.widthPixels <= 0) dm = top.saymzx.easycontrol.app.entity.AppData.applicationContext.getResources().getDisplayMetrics();
      if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
        this.customResolutionWidth = dm.widthPixels;
        this.customResolutionHeight = dm.heightPixels;
        if (dm.densityDpi > 0) this.ppi = dm.densityDpi;
      }
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  // 设备身份 id：clone 出来的实例返回原始设备 uuid，否则返回自身 uuid
  public String getOriginUuid() {
    return originUuid == null ? uuid : originUuid;
  }

  public boolean isNetworkDevice() {
    return type == TYPE_NETWORK;
  }

  public boolean isLinkDevice() {
    return type == TYPE_LINK;
  }

  public boolean isTempDevice() {
    return Objects.equals(name, "----");
  }

  public Device clone(String uuid) {
    Device newDevice = new Device(uuid, type);
    newDevice.name = name;
    newDevice.address = address;
    newDevice.startApp = startApp;
    newDevice.ppi = ppi;
    newDevice.adbPort = adbPort;
    newDevice.adbTls = adbTls;
    newDevice.useLocalKeyboard = useLocalKeyboard;
    newDevice.serverPort = serverPort;
    newDevice.listenClip = listenClip;
    newDevice.isAudio = isAudio;
    newDevice.maxSize = maxSize;
    newDevice.streamMaxWidth = streamMaxWidth;
    newDevice.maxFps = maxFps;
    newDevice.maxVideoBit = maxVideoBit;
    newDevice.useH265 = useH265;
    newDevice.videoCodec = videoCodec;
    newDevice.videoDecodeMode = videoDecodeMode;
    newDevice.connectOnStart = connectOnStart;
    newDevice.customResolutionOnConnect = customResolutionOnConnect;
    newDevice.wakeOnConnect = wakeOnConnect;
    newDevice.lightOffOnConnect = lightOffOnConnect;
    newDevice.showNavBarOnConnect = showNavBarOnConnect;
    newDevice.changeToFullOnConnect = changeToFullOnConnect;
    newDevice.followSystemRotation = followSystemRotation;
    newDevice.keepWakeOnRunning = keepWakeOnRunning;
    newDevice.changeResolutionOnRunning = changeResolutionOnRunning;
    newDevice.dragResize = dragResize;
    newDevice.smallToMiniOnRunning = smallToMiniOnRunning;
    newDevice.fullToMiniOnRunning = fullToMiniOnRunning;
    newDevice.miniTimeoutOnRunning = miniTimeoutOnRunning;
    newDevice.lockOnClose = lockOnClose;
    newDevice.screenOffOnClose = screenOffOnClose;
    newDevice.lightOnClose = lightOnClose;
    newDevice.reconnectOnClose = reconnectOnClose;
    newDevice.wakeOnConnectAdb = wakeOnConnectAdb;
    newDevice.sleepOnConnectAdb = sleepOnConnectAdb;
    newDevice.lockOnConnectAdb = lockOnConnectAdb;
    newDevice.unlockOnConnectAdb = unlockOnConnectAdb;
    newDevice.connectOpDelay = connectOpDelay;
    newDevice.wakeOnCloseAdb = wakeOnCloseAdb;
    newDevice.sleepOnCloseAdb = sleepOnCloseAdb;
    newDevice.lockOnCloseAdb = lockOnCloseAdb;
    newDevice.unlockOnCloseAdb = unlockOnCloseAdb;
    newDevice.closeDelay = closeDelay;
    newDevice.appResidentMinutes = appResidentMinutes;
    newDevice.appResidentMaxCount = appResidentMaxCount;
    newDevice.taskSwitchAnimMs = taskSwitchAnimMs;
    newDevice.launcherVdIdleMinutes = launcherVdIdleMinutes;

    newDevice.customResolutionWidth = customResolutionWidth;
    newDevice.customResolutionHeight = customResolutionHeight;
    newDevice.smallX = smallX;
    newDevice.smallY = smallY;
    newDevice.smallLength = smallLength;
    newDevice.smallXLan = smallXLan;
    newDevice.smallYLan = smallYLan;
    newDevice.smallLengthLan = smallLengthLan;
    newDevice.miniX = miniX;
    newDevice.miniY = miniY;
    newDevice.sortOrder = sortOrder;
    newDevice.castMode = castMode;
    newDevice.ephemeral = ephemeral;
    newDevice.launcherHosted = launcherHosted;
    newDevice.launcherVdKey = launcherVdKey;
    newDevice.takeoverVdDisplayId = takeoverVdDisplayId;
    newDevice.originUuid = getOriginUuid();
    return newDevice;
  }
}
