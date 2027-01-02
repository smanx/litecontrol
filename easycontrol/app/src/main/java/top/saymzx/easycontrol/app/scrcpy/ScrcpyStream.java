package top.saymzx.easycontrol.app.scrcpy;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.buffer.BufferStream;
import top.saymzx.easycontrol.app.client.decode.DecodecTools;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * scrcpy 串流连接层：推送并启动 scrcpy-server v5.0.1，连接 video/audio/control 三个 localabstract socket。
 * 使用 scid=-1 简化模式（socket 名固定 "scrcpy"），tunnel_forward=true（server 端 LocalServerSocket accept）。
 */
public class ScrcpyStream {
  private static final String SERVER_VERSION = "5.0.1";
  private static final String SERVER_NAME = "scrcpy_server";
  // 通过 easycontrol_server.jar 里的轻量启动器拉起 scrcpy-server，完整参数走设备端临时文件，
  // 避免 app_process 命令行超过 255 字节触发部分三星机型 ACodec 栈保护崩溃
  private static final String LAUNCHER_CLASS = "top.saymzx.easycontrol.server.ScrcpyLauncher";
  // 内置 server jar 字节缓存：设备端仅首次推送持久包，后续连接本地 cp 运行副本即可
  private static volatile byte[] serverJarCache = null;
  // 每个实例唯一 scid：同一被控端多实例需不同 socket 名，避免冲突
  private final int scid;
  private final String socketName;

  private Adb adb;
  private boolean ownAdb; // adb 是否为本实例独占（独立 newAdb），close 时才可安全关闭
  // 控制通道走独立 ADB 连接：与 video/audio 的大流量物理隔离，降低操控延迟
  private Adb controlAdb;
  // 音频单独走独立 ADB 连接：避免大流量视频帧挤占同一 handleIn/TCP，降低音频抖动
  private Adb audioAdb;
  private BufferStream serverShell;
  // 握手/启动阶段标记与传输方式：失败写入日志便于区分 server 未启动、直连失败还是握手半途 EOF
  public volatile String connectStage = "init";
  public volatile String transportUsed = "adb-tunnel";
  private volatile Thread serverLogThread;
  public volatile ByteStream videoStream;
  public volatile ByteStream audioStream;
  public volatile ByteStream controlStream;
  // 直连 TCP 模式：WiFi/网络设备绕过 adbd 与 ADB 协议封装，降低视频延迟和抖动；
  // USB 连接仍走 localabstract ADB 隧道。
  private final boolean useDirect;
  private static final int DIRECT_PORT_BASE = 20000;
  private static final int DIRECT_PORT_SPAN = 12000; // 端口落在 20000..31999，避开系统临时端口区间
  private static final int VIDEO_DIRECT_RECV_BUFFER = 64 * 1024;
  private static final int AUDIO_DIRECT_RECV_BUFFER = 8 * 1024;
  private static final int CONTROL_DIRECT_RECV_BUFFER = 4 * 1024;
  // 记住直连 TCP 失败的设备（模拟器/NAT/端口转发等）：首次失败后下次直接走 ADB 隧道，
  // 避免每次连接都白等 800~1800ms 的直连超时；直连成功则清除记录
  private static final java.util.Set<String> DIRECT_FAILED_DEVICES =
    java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
  // 非 final：旋转导致 session meta 尺寸变化时同步更新，保证触摸坐标换算用实际画面尺寸
  public volatile int videoWidth;
  public volatile int videoHeight;
  public final int videoCodecId;
  public final int audioCodecId;
  // 解码模式（0=硬解优先 1=软解优先 2=只硬解 3=只软解），传给 ScrcpyVideoDecoder 选择解码器候选
  public final int videoDecodeMode;
  // 实际下发给服务端的视频编码格式（本机不支持所选编码时可能已回退为 h264）
  public String effectiveVideoCodec = "h264";
  // 本次服务端启动时刻（目标本地时间 MM-DD HH:MM:SS），供失败时过滤目标 logcat 只看本次启动后的报错
  public volatile String serverLaunchStamp = "";
  // 本次会话使用的远端键盘显示策略：hide / local / default（供面板切换键盘时判断是否需要重连流）
  public volatile String imePolicyUsed = "default";
  public volatile int remoteSdk = -1;
  // 本次会话使用的「驻留虚拟屏」displayId（单应用防重启模式；>0 表示非 new_display，而是 display_id 镜像已有驻留屏）
  public volatile int residentVdDisplayId = -1;

  public top.saymzx.easycontrol.app.adb.Adb getAdb() { return adb; }

  public volatile boolean isClosed = false;
  public final String startAppPackage;
  // 连接前被控端物理屏是否处于点亮状态（mWakefulness=Awake）。
  // 用于“连接时关闭背光”：本来已熄屏且要求息屏时，不再预唤醒/不再点亮，并避免服务端 cleanUp 反向点亮。
  public final boolean initialScreenOn;
  // 镜像模式：捕获的是被控端真实主屏(ScreenCapture)，不支持 TYPE_RESIZE_DISPLAY 运行时改分辨率。
  // server 的 resizeDisplay() 会把 ScreenCapture 强转成 NewDisplayCapture，镜像模式下强转失败直接崩溃。
  private final boolean isMirror;

  public ScrcpyStream(Device device, boolean withAudio) throws Exception {
    this(device, withAudio, null, -1);
  }

  // maxSizeOverride：由 Client 层连接前预检自动降低后的有效 max_size；
  // scid：实例唯一 id（-1 表示传统单实例 socket 名 "scrcpy"）
  public ScrcpyStream(Device device, boolean withAudio, Integer maxSizeOverride, int scid) throws Exception {
    this.scid = scid;
    this.videoDecodeMode = device.videoDecodeMode;
    this.isMirror = device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
    this.useDirect = !device.isLinkDevice();
    // 直连 TCP 模式：video/audio/control 走独立 TCP 连接，不再需要额外 ADB 连接分流
    // scrcpy 规则：scid<=0 → "scrcpy"；否则 socket 名为 "scrcpy_%08x"（8 位十六进制）
    this.socketName = scid <= 0 ? "scrcpy" : String.format(java.util.Locale.ROOT, "scrcpy_%08x", scid);
    try {
    // 每个投屏实例使用独立 ADB 连接（不进共享缓存）：多实例时关闭其中一个不能影响其他实例。
    // 若用 connectADB 的共享连接，关一个实例的 serverShell/stream 会让其他实例的流一并被判定断开。
    Adb tmpAdb = null;
    try {
      tmpAdb = AdbTools.newAdb(device, AdbTools.CAST_ADB_MAX_DATA, AdbTools.CAST_TCP_BUFFER);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    ownAdb = tmpAdb != null;
    adb = tmpAdb == null ? AdbTools.connectADB(device) : tmpAdb;
    // 控制通道独立连接：失败则回退到实例 adb，保证功能可用（只是没有分离收益）
    // 直连 TCP 模式下无需额外 ADB 连接
    Adb tmpControl = null;
    if (!useDirect) {
      try {
        tmpControl = AdbTools.newAdb(device, AdbTools.CAST_ADB_MAX_DATA, AdbTools.CAST_TCP_BUFFER);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    controlAdb = tmpControl == null ? adb : tmpControl;
    // 音频也走独立 ADB 连接（失败回退共享 adb；未启用音频时不额外建连接）
    Adb tmpAudio = null;
    if (!useDirect && withAudio) {
      try {
        tmpAudio = AdbTools.newAdb(device, AdbTools.CAST_ADB_MAX_DATA, AdbTools.CAST_TCP_BUFFER);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    audioAdb = tmpAudio == null ? adb : tmpAudio;

    // 1. 缓存 server jar：设备端只保留一份持久包 + 每会话运行副本。
    //    scrcpy server 退出时 cleanUp 会删除 CLASSPATH 指向的 jar 文件；若直接拿共享缓存当 CLASSPATH，
    //    会话结束缓存就被删掉（下次又得重推），也可能和其他会话/客户端互相删除。
    //    因此：持久包只推一次，每次连接在本机设备端 cp 出运行副本（毫秒级，免去 700KB+ 重传）。
    String packPath = "/data/local/tmp/easycontrol_" + SERVER_NAME + "_" + SERVER_VERSION + ".jar";
    String remotePath = "/data/local/tmp/easycontrol_scrcpy_run_"
      + (scid <= 0 ? "1" : Integer.toHexString(scid)) + ".jar";
    byte[] serverJarBytes = getServerJarBytes();
    boolean prepared = false;
    try {
      String r = adb.runAdbCmd("P=" + packPath + "; R=" + remotePath
        + "; if [ -f \"$P\" ] && [ \"$(stat -c %s \"$P\" 2>/dev/null)\" = \"" + serverJarBytes.length + "\" ]"
        + " && cp -f \"$P\" \"$R\" 2>/dev/null; then echo READY; else echo MISSING; fi");
      prepared = r != null && r.contains("READY");
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (!prepared) {
      adb.pushFile(new ByteArrayInputStream(serverJarBytes), packPath, null);
      String cpRes = "";
      try {
        cpRes = adb.runAdbCmd("cp -f " + packPath + " " + remotePath + " 2>/dev/null && echo READY");
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      // 设备不支持 cp/stat 等 shell 命令时兜底：直接推送运行副本
      if (cpRes == null || !cpRes.contains("READY")) {
        adb.pushFile(new ByteArrayInputStream(serverJarBytes), remotePath, null);
      }
    }

    // 2. 计算 max_size（编码视频长边上限）。
    //    镜像与桌面/扩展屏投屏统一受「最大大小」maxSize 约束：max_size 只缩放编码输出画面，
    //    驻留虚拟屏（display_id 镜像）自身的分辨率与 PPI 保持不变。
    //    maxSize == 0 表示“跟随分辨率”：直接传 max_size=0 给 scrcpy（不缩放，视频尺寸等于捕获分辨率）。
    String singleApp = device.startApp == null ? "" : device.startApp;
    boolean hasCustomResolution = device.customResolutionOnConnect
      && device.customResolutionWidth > 0 && device.customResolutionHeight > 0;
    int maxSize = device.maxSize;
    // 目标分辨率超过本机解码上限时，Client 层预检已按解码器最大边长等比降低，
    // 并通过 maxSizeOverride 传入有效 max_size（自动降分辨率，仅简单提示，不再弹框）。
    if (maxSizeOverride != null) maxSize = maxSizeOverride;
    // 拖拽自适应：视频尺寸须等于虚拟屏尺寸（1:1），max_size 必须为 0，否则 resize 后画面被 clamp
    if (device.dragResize && !isMirror) maxSize = 0;

    // 3. 启动 server（后台，不等待结束）
    startAppPackage = singleApp;
    // 直连 TCP 端口：由 scid 稳定映射到非临时端口段，多个实例一般不会冲突
    int directIndex = scid % DIRECT_PORT_SPAN;
    if (directIndex < 0) directIndex += DIRECT_PORT_SPAN;
    int directPort = useDirect ? DIRECT_PORT_BASE + directIndex : 0;
    // 连接前查询被控端当前是否真的亮屏：
    // 仅凭 mWakefulness=Awake 不够（scrcpy 关背光后可能是 Awake + SurfaceFlinger powerMode=Off），
    // 同时读取主屏 powerMode；部分机型没有该行时回退到 Wakefulness 判断。
    boolean screenOnBefore = true;
    String remoteSdkValue = null;
    try {
      // 合并 屏幕状态 + 远端 SDK + 启动时间戳 为一次 shell 往返（原先 3 次串行，直接拉长首屏时间）
      String info = adb.runAdbCmd(
        "echo \"SDK=$(getprop ro.build.version.sdk)\"; "
          + "echo \"DATE=$(date '+%m-%d %H:%M:%S.%N')\"; "
          + "echo \"PWR=$(dumpsys power | grep -m1 mWakefulness=)\"; "
          + "echo \"SF=$(dumpsys SurfaceFlinger | grep -A4 'internal, primary' | grep -m1 powerMode)\"");
      if (info != null) {
        boolean pwrAwake = false;
        boolean hasSf = false;
        boolean sfAwake = false;
        for (String raw : info.split("\n")) {
          String line = raw.trim();
          if (line.startsWith("SDK=")) remoteSdkValue = line.substring(4).trim();
          else if (line.startsWith("DATE=")) {
            String st = line.substring(5).trim();
            if (!st.isEmpty()) serverLaunchStamp = st;
          } else if (line.startsWith("PWR=")) {
            pwrAwake = line.contains("mWakefulness=Awake");
          } else if (line.startsWith("SF=")) {
            if (line.contains("powerMode=")) {
              hasSf = true;
              sfAwake = line.contains("powerMode=On");
            }
          }
        }
        screenOnBefore = hasSf ? (pwrAwake && sfAwake) : pwrAwake;
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    initialScreenOn = screenOnBefore;
    boolean targetOff = device.lightOffOnConnect;
    boolean alreadyOffKeepOff = targetOff && !initialScreenOn;
    // 连接前预唤醒：
    // - 正常“连接时自动唤醒”：用 KEYCODE_WAKEUP 正规唤醒（镜像/虚拟屏都一样）。
    // - 设置“连接时关闭背光”且屏幕本来已熄灭：绝不预唤醒，保持熄灭。
    if (device.wakeOnConnect && !alreadyOffKeepOff) {
      try {
        adb.runAdbCmd("input keyevent KEYCODE_WAKEUP");
        Thread.sleep(300);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    // 编码格式按配置真正下发给服务端（h264/h265/av1）；主控无对应解码能力时提示并回退 H.264 保证能出图
    String requestedCodec = device.getVideoCodec();
    String effectiveCodec = requestedCodec;
    if (!DecodecTools.isSupportCodec(requestedCodec, device.videoDecodeMode)) {
      effectiveCodec = "h264";
      final String unsupportedLabel = "av1".equals(requestedCodec) ? "AV1" : ("h265".equals(requestedCodec) ? "H.265" : "H.264");
      AppData.uiHandler.post(() -> android.widget.Toast.makeText(AppData.applicationContext,
        AppData.applicationContext.getString(R.string.toast_codec_fallback_h264, unsupportedLabel),
        android.widget.Toast.LENGTH_LONG).show());
    }
    this.effectiveVideoCodec = effectiveCodec;
    top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "video_codec requested=" + requestedCodec + " effective=" + effectiveCodec);

    connectStage = "prepare-server-cmd";
    StringBuilder cmd = new StringBuilder();
    // 这里只拼接传给 scrcpy-server 的参数（稍后写入设备端 .opt 文件），不再放进 app_process 命令行
    cmd.append(SERVER_VERSION).append(" ")
       .append("scid=").append(scid <= 0 ? "-1" : String.format(java.util.Locale.ROOT, "%08x", scid)).append(" ")
       .append("tunnel_forward=true ");
    if (useDirect) {
      cmd.append("direct_tcp_port=").append(directPort).append(" ");
    }
    cmd.append("video=true ")
       .append("audio=").append(withAudio).append(" ")
       .append("control=true ")
       .append("max_size=").append(maxSize).append(" ")
       .append("video_bit_rate=").append(device.maxVideoBit * 1000000L).append(" ")
       // 编码帧率提示：
       // 开启“连接时关闭背光”后物理屏被强制熄灭，SurfaceFlinger 送显/合成帧率会落到 60Hz。
       // 此时若仍把 max-fps-to-encoder 设为 60，高通编码器节流会因帧间隔抖动过度丢帧
       // （实测 720x1600 H265 下掉到 ~49fps，解码排队 46ms→54ms 且出现 90ms 抖动尖峰）。
       // 设为 0 让编码器跟随面板实际节奏出帧，可恢复 60fps 与低延迟；选择 90 或其他限帧值时保持不变。
       .append("max_fps=").append(device.lightOffOnConnect && device.maxFps == 60 ? 0 : device.maxFps).append(" ")
       // 视频编码格式：按配置的"使用H265"决定，设备不支持 H265 硬解时回退 H264 避免花屏。
        .append("video_codec=").append(effectiveCodec).append(" ")
       // raw PCM：绕过 AAC 编解码算法延迟（AAC-LC 通常 1024~2048 samples ≈ 21~43ms）
       .append("audio_codec=raw ")
       // 关键帧策略：2 秒自然 IDR 间隔（供极端滞后跳关键帧追赶时快速命中），
       // 静态屏 50ms 重复上一帧保持低延迟刷新；不再配置 intra-refresh 避免周期切片码率扰动。
       .append("video_codec_options=i-frame-interval=2,repeat-previous-frame-after:long=50000 ")
       .append("clipboard_autosync=false ")
       // cleanup=true：scrcpy 自带 cleanUp 在退出时执行电源/设置恢复
       .append("cleanup=true ")
       // 断开时熄屏/锁屏：任一开启则 power_off_on_close=true，让 server cleanUp 主动熄屏，避免 restoreDisplayPower 把屏幕点亮。
       // 关键：cleanUp 里 powerOffScreen 分支优先于 restoreDisplayPower（连接时关背光注册的恢复亮屏），
       // 否则单应用投屏断连时 cleanUp 会把屏幕点亮，导致“断开后息屏”失效。
       // screenOffOnClose 不用 server 的 POWER toggle（背光已关但系统 Awake 时会误点亮导致交替），
       // 改由 Client.close 用条件式命令确定性熄屏；lockOnClose 仍交给 server cleanUp 锁屏。
       // power_off_on_close=true：让 server cleanUp 退出时不点亮屏幕，避免 restoreDisplayPower
       // （连接时关背光注册的恢复亮屏）在断连瞬间点亮，与随后执行的断开后 ADB 熄屏/锁屏操作冲突。
       // 仅当断开后配置了熄屏/锁屏时开启；真正的电源动作由 Client.runPowerActions 用独立 ADB 执行。
       // 只跟锁屏绑定（恢复 v2.1.24）：server cleanUp 的 powerOffScreen 会触发系统 Dozing、
       // 关掉虚拟屏，导致下次单应用投屏白屏。熄屏由 Client 的独立 ADB 命令执行，不交给 server。
       .append("power_off_on_close=").append(device.lockOnCloseAdb).append(" ")
        // 连接时唤醒：勾了自动唤醒就让 server 启动时注入 POWER 键，真正唤醒被控端退出 Doze/锁屏。
        // 否则被控端停留在断开时的锁屏状态，Android 会丢弃注入的触摸导致卡死（必须手动按电源键）。
        // 即使同时勾了关背光也要先唤醒：server powerOn 后有 500ms 延时避免与随后的关屏竞态。
        // 单应用投屏 displayId=NONE 时 server 本就不会点亮，传 true 无副作用。
        // power_on 让 server 启动时注入 POWER 键(toggle)。镜像模式主屏常 Dozing, toggle 可唤醒;
        // 虚拟屏模式(空扩展屏/单应用)下若被控端已 Awake(如刚 wakeup), toggle 反而熄灭主屏并触发系统
        // Dozing、虚拟屏被关、投屏白屏。虚拟屏改由 ClientPlayer 发 SET_DISPLAY_POWER(true) 确定性点亮。
        // power_on：仅镜像且需要唤醒时注入电源键；设置“连接时关闭背光”时不再让服务端自行唤醒
        .append("power_on=").append(device.wakeOnConnect && isMirror && !targetOff).append(" ")
        // 镜像 + 连接时关闭背光 + 连接前已熄屏：服务端先唤醒 PowerManager 保证镜像实时出帧，
        // 再把物理屏 powerMode 关掉（不经过正常亮屏等待），避免“先点亮再熄屏”的明显闪烁
        .append("screen_off_on_start=").append(isMirror && targetOff && !initialScreenOn).append(" ")
       // 官方 keep-active：server 内部每 4 秒调用 PowerManager.userActivity() 刷新唤醒计时器，
       // 保持被控端 Awake 使注入的触摸不被丢弃（部分 ROM 如 ColorOS 会在约 9 秒就自动休眠，
       // 导致"投屏静置后触控失效但返回键可用"）。该方案不改系统设置、不点亮屏幕面板，
       // 完全符合"息屏/亮屏状态不变"。替代之前 APP 侧手动周期性发 WAKEUP 的方案。
       .append("keep_active=true ")
       .append("send_device_meta=true ")
       .append("send_frame_meta=true ")
       .append("send_dummy_byte=false ");
    String launcherExtraArg = "";
    if (!isMirror) {
      android.util.DisplayMetrics localDm = top.saymzx.easycontrol.app.helper.PublicTools.getScreenSize();
      int dpi = device.ppi > 0 ? device.ppi : localDm.densityDpi;
      // 自定义宽高为空/不完整时，桌面投屏（launcherHosted）虚拟屏回退使用本机分辨率（PPI 上方已回退本机 PPI）
      boolean customSize = device.customResolutionOnConnect
        && device.customResolutionWidth > 0 && device.customResolutionHeight > 0;
      int localFallbackW = (!customSize && device.launcherHosted) ? localDm.widthPixels : 0;
      int localFallbackH = (!customSize && device.launcherHosted) ? localDm.heightPixels : 0;
      boolean residentOk = false;
      // 强制接管已有驻留扩展屏：直接镜像原 displayId，不走 ensureResidentDisplay，
      // 绝不调用 VirtualDisplay.resize / wm size / wm density，也绝不重建 holder 或虚拟屏，保证屏上应用不重启不刷新。
      if (device.takeoverVdDisplayId > 0) {
        int vdId = device.takeoverVdDisplayId;
        launcherExtraArg = "display_id=" + vdId;
        residentVdDisplayId = vdId;
        residentOk = true;
        top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream",
          "takeover resident vd: display_id=" + vdId + " key=" + device.launcherVdKey + " (keep existing size/dpi)");
      }
      // 控制台画布（consoleHosted）：每窗格一块独立驻留扩展屏（按包名 key，空闲不超时），scrcpy 仅 display_id 镜像。
      // 退出控制台/断开连接只结束本次镜像，扩展屏与屏上 APP 原样留在后台；下次进入优先复用并原地调整尺寸/DPI。
      if (!residentOk && device.consoleHosted) {
        try {
          int rw = customSize ? device.customResolutionWidth : localDm.widthPixels;
          int rh = customSize ? device.customResolutionHeight : localDm.heightPixels;
          String holderKey = (device.startApp != null && !device.startApp.isEmpty())
            ? device.startApp : ("__console_vd__" + Integer.toHexString(device.uuid != null ? device.uuid.hashCode() : 0));
          int vdId = top.saymzx.easycontrol.app.scrcpy.VdHolderManager.ensureResidentDisplay(
            device, holderKey, rw, rh, dpi, packPath, 0L, 0, true);
          // display_id 作为启动器命令行附加参数传给 server（与桌面投屏一致，同时供虚拟屏管理从 ps 识别）
          launcherExtraArg = "display_id=" + vdId;
          residentVdDisplayId = vdId;
          residentOk = true;
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "console resident mode: key=" + holderKey + " display_id=" + vdId);
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          throw ie;
        } catch (Exception e) {
          top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_stream", "console resident vd failed, fallback to new_display: " + e, e);
        }
      }
      // 桌面投屏（launcherHosted）：走独立 holder 驻留虚拟屏，关闭投屏仅断开 scrcpy 镜像不销毁虚拟屏，
      // 屏上的设置/应用继续留在该虚拟屏内运行；holder 按设备配置的空闲超时回收（仅未被投屏且屏上无用户 App 时计时，0=不超时）。
      if (!residentOk && device.launcherHosted && !device.dragResize) {
        try {
          int rw = customSize ? device.customResolutionWidth : localFallbackW;
          int rh = customSize ? device.customResolutionHeight : localFallbackH;
          long idleMs = device.launcherVdIdleMinutes <= 0 ? 0L : device.launcherVdIdleMinutes * 60L * 1000L;
          String holderKey = (device.launcherVdKey != null && !device.launcherVdKey.isEmpty())
            ? device.launcherVdKey : top.saymzx.easycontrol.app.scrcpy.VdHolderManager.LAUNCHER_VD_KEY;
          int vdId = top.saymzx.easycontrol.app.scrcpy.VdHolderManager.ensureResidentDisplay(
            device, holderKey, rw, rh, dpi, packPath, idleMs, 0, true);
          // display_id 同时作为启动器命令行附加参数传给 server，供虚拟屏管理界面从 ps 识别当前被镜像的显示
          launcherExtraArg = "display_id=" + vdId;
          residentVdDisplayId = vdId;
          residentOk = true;
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "launcher resident mode: key=" + holderKey + " display_id=" + vdId + " idleTimeoutMs=" + idleMs);
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          throw ie;
        } catch (Exception e) {
          top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_stream", "launcher resident vd failed, fallback to new_display: " + e, e);
        }
      }
      if (!residentOk) {
        // 回退/空扩展屏方案：关闭 vd_destroy_content（默认 true 会在释放虚拟屏时销毁任务），断开时任务保留退回主屏
        cmd.append("vd_destroy_content=false ");
        StringBuilder nd = new StringBuilder("new_display=");
        if (device.dragResize) {
          if (device.consoleHosted && customSize) {
            nd.append(device.customResolutionWidth).append('x').append(device.customResolutionHeight);
          } else {
            nd.append(localDm.widthPixels).append('x').append(localDm.heightPixels);
          }
          cmd.append("flex_display=true ");
        } else if (customSize) {
          nd.append(device.customResolutionWidth).append('x').append(device.customResolutionHeight);
        } else if (localFallbackW > 0 && localFallbackH > 0) {
          nd.append(localFallbackW).append('x').append(localFallbackH);
        }
        if (dpi > 0) nd.append('/').append(dpi);
        cmd.append(nd).append(" ");
      }
      // 不锁定捕获方向：让应用按自身方向显示（竖屏应用竖着显示、横屏应用横着显示），实现自适应。
    }
    // 远端键盘显示策略（scrcpy display_ime_policy）：
    // - 本机键盘模式且被控 Android 12+（API 31）：hide，让远端键盘完全不弹（只收文本/按键注入，绝不双键盘）；
    // - 本机键盘模式但被控 Android 10/11，或非镜像默认远端键盘：local，让键盘在当前 display 本地显示（单应用虚拟屏可见）；
    // - 镜像默认远端键盘：不传，保持原生默认行为。Android <10 不支持策略则不传。
    try {
      int sdk = remoteSdkValue != null && !remoteSdkValue.isEmpty()
        ? Integer.parseInt(remoteSdkValue)
        : Integer.parseInt(adb.runAdbCmd("getprop ro.build.version.sdk").trim());
      this.remoteSdk = sdk;
      // 非镜像（单应用/扩展屏）的 display_ime_policy 恒为 local（0）：保证远端键盘稳定画在当前虚拟屏里，
      // 本机键盘模式下的远端键盘压制改由无界面 ADB Keyboard 承担，避免 ColorOS 上切 hide 后 getDisplayImePolicy 恒为 0 导致策略残留错乱。
      // 这样切换本机/远端键盘策略值不变，无需重连流，秒切生效。
      if (!isMirror && sdk >= 29) {
        cmd.append("display_ime_policy=local ");
        imePolicyUsed = "local";
      } else if (device.useLocalKeyboard && sdk >= 31) {
        cmd.append("display_ime_policy=hide ");
        imePolicyUsed = "hide";
      } else if (device.useLocalKeyboard && sdk >= 29) {
        cmd.append("display_ime_policy=local ");
        imePolicyUsed = "local";
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    // 用持续 shell 写入启动（保持 shell 连接打开，server 才能存活），这是本项目验证过的方式。
    // 完整参数写入设备端 .opt 临时文件，app_process 命令行只保留启动器类名 + 参数文件路径 + display_id，
    // 避免三星 ACodec 读取 /proc/<pid>/cmdline 时因超过 255 字节触发栈保护崩溃。
    connectStage = "start-server-shell";
    String launcherJar = top.saymzx.easycontrol.app.helper.LauncherBridge.ensureScrcpyLauncherOn(adb);
    serverShell = adb.getShell();
    startServerShellLogger(serverShell);
    String optPath = remotePath + ".opt";
    // 虚拟屏流附带发起方元数据：供目标设备记录并在「扩展屏管理」区分本机/其他 APP/其他手机
    String metaShellLine = "";
    if (residentVdDisplayId > 0) {
      try {
        String metaToken = Long.toHexString((System.nanoTime() ^ ((long) scid << 17)) & 0xffffffffL);
        String content = "client_id=" + urlEncode(top.saymzx.easycontrol.app.scrcpy.VdHolderManager.getControllerClientId()) + "\n"
          + "app_pkg=" + urlEncode(AppData.applicationContext.getPackageName()) + "\n"
          + "device_name=" + urlEncode(top.saymzx.easycontrol.app.scrcpy.VdHolderManager.getControllerDeviceName()) + "\n";
        metaShellLine = "printf '%s' '" + escapeSingleQuotes(content) + "' > '/data/local/tmp/lc_meta_" + metaToken + "'\n";
        cmd.append("lcmeta=").append(metaToken).append(" ");
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    String optContent = cmd.toString().trim();
    String optLine = "printf '%s' '" + escapeSingleQuotes(optContent) + "' > '" + optPath + "'\n";
    String launchLine = "CLASSPATH='" + remotePath + ":" + launcherJar + "' app_process / " + LAUNCHER_CLASS
      + " '" + optPath + "'" + (launcherExtraArg.isEmpty() ? "" : " " + launcherExtraArg) + "\n";
    String argvProbe = "app_process\0/\0" + LAUNCHER_CLASS + "\0" + optPath + "\0" + launcherExtraArg;
    // 毫秒级启动时间戳已在前面合并命令里随 SDK/屏幕状态一次取回，直接使用即可
    serverShell.write(ByteBuffer.wrap((optLine + metaShellLine + launchLine).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    top.saymzx.easycontrol.app.helper.LogManager.i("Easycontrol_stream",
      "server launched device=" + device.address + " mode=" + (isMirror ? "mirror" : "virtual")
        + " socket=" + socketName + " directPort=" + directPort + " maxSize=" + maxSize
        + " audio=" + withAudio + " useDirect=" + useDirect
        + " argvBytes=" + argvProbe.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
        + " optionsBytes=" + optContent.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);

    // 4. 等待 server 起来并接受三个连接（server 接受顺序：video, audio, control）
    // 直连 TCP：主控端直接连接被控端 IP 的 directPort，绕开 adbd/ADB 协议中转；
    // 若直连不可达（模拟器 NAT、端口转发环境等），自动回退到 localabstract ADB 隧道。
    // 服务端同时监听两种入口，按连接先后接受，因此混合/回退都能工作。
    connectStage = "connect-video";
    String directKey = device.address + ":" + device.adbPort;
    if (useDirect && !DIRECT_FAILED_DEVICES.contains(directKey)) {
      String host = top.saymzx.easycontrol.app.helper.PublicTools.getIp(device.address);
      ByteStream v = null;
      ByteStream a = null;
      ByteStream c = null;
      try {
        v = connectDirectWithRetry(host, directPort, VIDEO_DIRECT_RECV_BUFFER, 1800);
      } catch (Exception e) {
        top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "direct tcp unavailable, fallback to adb tunnel: " + e.getMessage());
      }
      if (v == null) {
        DIRECT_FAILED_DEVICES.add(directKey);
        v = connectWithRetry(VIDEO_HIGH_WATER);
        a = withAudio ? connectWithRetry(AUDIO_HIGH_WATER, audioAdb) : null;
        c = connectWithRetry(0, controlAdb);
      } else {
        DIRECT_FAILED_DEVICES.remove(directKey);
        transportUsed = "direct-tcp";
        connectStage = "connect-audio";
        if (withAudio) {
          try {
            a = connectDirectWithRetry(host, directPort, AUDIO_DIRECT_RECV_BUFFER, 800);
          } catch (Exception e) {
            a = connectWithRetry(AUDIO_HIGH_WATER, audioAdb);
          }
        }
        try {
          connectStage = "connect-control";
          c = connectDirectWithRetry(host, directPort, CONTROL_DIRECT_RECV_BUFFER, 800);
        } catch (Exception e) {
          c = connectWithRetry(0, controlAdb);
        }
      }
      videoStream = v;
      audioStream = a;
      controlStream = c;
    } else {
      videoStream = connectWithRetry(VIDEO_HIGH_WATER);
      audioStream = withAudio ? connectWithRetry(AUDIO_HIGH_WATER, audioAdb) : null;
      // control 走独立 ADB 连接，与 video/audio 物理隔离
      controlStream = connectWithRetry(0, controlAdb);
    }
    // 5. 读设备元信息：64 字节设备名（UTF-8，0 填充）
    connectStage = "handshake-device-meta";
    byte[] deviceName = videoStream.readByteArray(64).array();

    // 6. 读视频流头：4 字节 codec id
    connectStage = "handshake-codec-header";
    ByteBuffer codecHeader = readIntBytes(videoStream, 4);
    videoCodecId = codecHeader.getInt();

    // 7. 读视频 session meta：8 字节 flags+? —— 实际是 [int flags][int width][int height]
    connectStage = "handshake-session-meta";
    ByteBuffer sessionMeta = readIntBytes(videoStream, 12);
    sessionMeta.getInt(); // flags
    videoWidth = sessionMeta.getInt();
    videoHeight = sessionMeta.getInt();

    // 8. 读音频流头（若启用）
    connectStage = "handshake-audio-header";
    if (withAudio) {
      ByteBuffer audioHeader = readIntBytes(audioStream, 4);
      audioCodecId = audioHeader.getInt();
    } else {
      audioCodecId = 0;
    }
    connectStage = "connected";
    // 握手完成，清除直连 socket 的握手读超时，正常串流阶段阻塞读由 TCP 背压控制
    if (videoStream instanceof SocketByteStream) ((SocketByteStream) videoStream).setReadTimeout(0);
    if (audioStream instanceof SocketByteStream) ((SocketByteStream) audioStream).setReadTimeout(0);
    if (controlStream instanceof SocketByteStream) ((SocketByteStream) controlStream).setReadTimeout(0);
    } catch (Exception e) {
      top.saymzx.easycontrol.app.helper.AppLog.e("Easycontrol_stream",
        "ScrcpyStream init failed stage=" + connectStage + " transport=" + transportUsed + ": " + e, e);
      // 构造中途失败（超时/中断/握手失败）时清理已经建立的连接与流，避免句柄和线程泄漏
      close();
      throw e;
    }
  }

  // 持续消费 serverShell 的 stdout/stderr：既把服务端崩溃栈留在应用日志里，又避免 PTY 缓冲积压卡死服务端
  private void startServerShellLogger(BufferStream shell) {
    Thread t = new Thread(() -> {
      byte[] buf = new byte[4096];
      StringBuilder pending = new StringBuilder();
      try {
        while (!isClosed && !shell.isClosed() && !Thread.currentThread().isInterrupted()) {
          int avail = shell.getSize();
          if (avail <= 0) {
            Thread.sleep(60L);
            continue;
          }
          int n = Math.min(avail, buf.length);
          shell.readInto(buf, 0, n);
          String chunk = new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8)
            .replaceAll("\\u001B\\[[;?0-9]*[a-zA-Z]", "");
          synchronized (pending) {
            pending.append(chunk);
            if (pending.length() > 8000) {
              String s = pending.substring(0, 4000);
              pending.delete(0, 4000);
              emitServerLine(s);
            }
            flushPendingServerLines(pending, false);
          }
        }
      } catch (Throwable ignored) {
      } finally {
        synchronized (pending) {
          flushPendingServerLines(pending, true);
        }
      }
    }, "scrcpy-server-log-reader");
    t.setDaemon(true);
    serverLogThread = t;
    t.start();
  }

  private static void flushPendingServerLines(StringBuilder pending, boolean flushAll) {
    int lastNl = pending.lastIndexOf("\n");
    if (lastNl < 0) {
      if (flushAll && pending.length() > 0) {
        String s = pending.toString().trim();
        pending.setLength(0);
        emitServerLine(s);
      }
      return;
    }
    String part = pending.substring(0, lastNl);
    pending.delete(0, lastNl + 1);
    for (String line : part.split("\n")) emitServerLine(line);
  }

  private static String escapeSingleQuotes(String s) {
    return s == null ? "" : s.replace("'", "'\\''");
  }

  private static String urlEncode(String s) {
    try {
      return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
    } catch (Exception e) {
      return "";
    }
  }

  private static void emitServerLine(String raw) {
    String s = raw == null ? "" : raw.replace('\r', ' ').trim();
    if (s.isEmpty()) return;
    // 过滤交互 shell 的命令回显与提示符噪音（包括新的参数文件写入行与启动器命令行）
    if (s.contains("CLASSPATH=") && s.contains("app_process")) return;
    if (s.contains("app_process") && s.contains(LAUNCHER_CLASS)) return;
    if (s.contains("printf") && s.contains(".jar.opt")) return;
    if (s.matches(".*[#$] *$")) return;
    top.saymzx.easycontrol.app.helper.LogManager.i("scrcpy-server", s.length() > 600 ? s.substring(0, 600) : s);
  }

  // 视频流接收侧背压水位：读取线程阻塞在解码时，超过该字节数即挂起 ADB OKAY，
  // 让服务端编码/发送阻塞（由系统丢帧）。参照 1.5.7 的直接 TCP 背压，不再用大缓冲兜底，
  // 避免客户端或 ADB 通道内积压数百毫秒的旧帧造成高延迟。
  // 注意：TCP socket 缓冲仍保持 2MB（CAST_TCP_BUFFER），避免老机型触发零窗口停顿；
  // 这里的水位只控制 ADB OKAY 应用层背压，两者互不冲突。
  private static final long VIDEO_HIGH_WATER = 24 * 1024L;
  private static final long AUDIO_HIGH_WATER = 12 * 1024L;

  private BufferStream connectWithRetry() throws Exception {
    return connectWithRetry(0, adb);
  }

  private BufferStream connectWithRetry(long highWater) throws Exception {
    return connectWithRetry(highWater, adb);
  }

  private BufferStream connectWithRetry(long highWater, Adb useAdb) throws Exception {
    Exception last = null;
    for (int i = 0; i < 80; i++) {
      if (Thread.currentThread().isInterrupted()) throw new InterruptedException("connect scrcpy server interrupted");
      try {
        BufferStream stream = useAdb.localSocketForward(socketName, highWater);
        if (stream != null && !stream.isClosed()) return stream;
      } catch (InterruptedException ie) {
        throw ie;
      } catch (Exception e) {
        last = e;
      }
      Thread.sleep(80);
    }
    throw new Exception("connect scrcpy server failed", last);
  }

  private ByteStream connectDirectWithRetry(String host, int port, int receiveBufferSize, long deadlineMs) throws Exception {
    long deadline = System.currentTimeMillis() + deadlineMs;
    Exception last = null;
    while (System.currentTimeMillis() < deadline) {
      try {
        ByteStream stream = new SocketByteStream(host, port, receiveBufferSize, 350);
        if (!stream.isClosed()) return stream;
      } catch (java.net.SocketTimeoutException e) {
        // 连接超时通常说明该地址/端口被 NAT/防火墙丢弃（无法直达），立即回退避免白等
        throw e;
      } catch (Exception e) {
        last = e;
      }
      Thread.sleep(60);
    }
    throw new Exception("connect scrcpy direct tcp failed: " + host + ":" + port, last);
  }

  // 读取内置 server jar（缓存到进程内，避免每次连接重复读 assets/分配）
  private static byte[] getServerJarBytes() throws Exception {
    byte[] cached = serverJarCache;
    if (cached != null) return cached;
    synchronized (ScrcpyStream.class) {
      if (serverJarCache != null) return serverJarCache;
      try (InputStream is = AppData.applicationContext.getResources().openRawResource(R.raw.scrcpy_server);
           ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        serverJarCache = bos.toByteArray();
        return serverJarCache;
      }
    }
  }

  private ByteBuffer readIntBytes(ByteStream stream, int size) throws Exception {
    return stream.readByteArray(size);
  }

  // 视频尺寸变化时更新，供触摸坐标换算使用（ClientStream.writeToMain）
  public void updateVideoSize(int width, int height) {
    if (width > 0 && height > 0) {
      videoWidth = width;
      videoHeight = height;
    }
  }

  // 控制通道写侧是否已排空（调用方可据此安全复用刚写入的缓冲区）
  public boolean isControlDrained() {
    ByteStream cs = controlStream;
    return cs == null || cs.isSinkEmpty();
  }

  public void writeControl(ByteBuffer data) throws Exception {
    if (controlStream == null || isClosed) return;
    // 镜像模式安全护栏：TYPE_RESIZE_DISPLAY(21) 仅对虚拟屏(NewDisplayCapture)有效。
    // 镜像模式捕获真实主屏(ScreenCapture)，server 收到 resize 会强转失败并崩溃(server 端无法在此控制)，
    // 因此在控制出口直接拦截，杜绝镜像模式因分辨率变更导致 server 崩溃、投屏秒断。
    if (isMirror && data != null && data.hasArray() && data.array().length > 0
      && (data.array()[data.arrayOffset() + data.position()] & 0xFF) == ScrcpyProtocol.TYPE_RESIZE_DISPLAY) {
      return;
    }
    controlStream.write(data);
  }

  public void close() {
    if (isClosed) return;
    isClosed = true;
    if (videoStream != null) videoStream.close();
    if (audioStream != null) audioStream.close();
    if (controlStream != null) controlStream.close();
    if (serverShell != null) serverShell.close();
    // 独立的控制连接用完后关闭（共享的 adb 由缓存统一管理，不在这里关）
    // 实例独立 ADB 连接，关闭实例时一并释放，避免泄漏（共享缓存连接由 AdbTools 统一管理，不在这里关）
    if (controlAdb != null && controlAdb != adb) controlAdb.close();
    if (audioAdb != null && audioAdb != adb) audioAdb.close();
    if (ownAdb && adb != null) adb.close();
  }
}
