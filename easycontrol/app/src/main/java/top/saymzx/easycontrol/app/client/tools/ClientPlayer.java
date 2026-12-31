package top.saymzx.easycontrol.app.client.tools;

import android.view.Surface;

import java.nio.ByteBuffer;

import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.scrcpy.ScrcpyPlayer;

/**
 * scrcpy 播放器适配层：用 ScrcpyPlayer 替代旧的解码流程，保持对外的 close 接口。
 */
public class ClientPlayer {
  private volatile boolean isClose = false;
  private ScrcpyPlayer scrcpyPlayer;
  private final String instanceUuid;
  private top.saymzx.easycontrol.app.entity.Device device;
  private final String launchStamp;
  // 本实例解析并认领到的虚拟屏 displayId（多实例各自独立，互不串屏）
  private volatile String virtualDisplayId = null;
  // 进程内虚拟屏认领表：vdId -> 认领它的实例 uuid，确保多个虚拟屏并发时不会被两个实例同时认领
  private static final java.util.concurrent.ConcurrentHashMap<String, String> VIRTUAL_DISPLAY_OWNERS =
      new java.util.concurrent.ConcurrentHashMap<>();

  public ClientPlayer(String uuid, ClientStream clientStream) {
    this.instanceUuid = uuid;
    this.launchStamp = clientStream != null && clientStream.getScrcpyStream() != null
        ? clientStream.getScrcpyStream().serverLaunchStamp : "";
    if (clientStream == null || clientStream.getScrcpyStream() == null) {
      scrcpyPlayer = null;
      return;
    }
    ClientController controller = Client.getClientController(uuid);
    if (controller == null) {
      scrcpyPlayer = null;
      return;
    }
    this.device = controller.getDevice();
    try {
      // 注入视频尺寸：驱动触摸坐标换算与画面缩放（scrcpy 方案无 updateVideoSize 消息）
      controller.setScrcpyVideoSize(clientStream.getScrcpyStream().videoWidth, clientStream.getScrcpyStream().videoHeight);
      // 虚拟屏(new_display，单应用/空扩展屏)：START_APP 必须在 ScrcpyPlayer 构造的 readFrame 之前发出，
      // 否则构造卡在等第一帧、START_APP 永远发不出去，虚拟屏就是「空的扩展屏」。
      // 注意：虚拟屏模式绝不能发 SET_DISPLAY_POWER(true)，scrcpy 该指令在 Android10+ 会把
      // 物理主屏 SurfaceControl powerMode 强制置为 On（绕过 PowerManager），熄屏时会出现
      // “有背光但黑屏”的异常状态且断开后不恢复；物理屏唤醒由 ScrcpyStream 用 KEYCODE_WAKEUP 正规完成。
      top.saymzx.easycontrol.app.scrcpy.ScrcpyStream stream = clientStream.getScrcpyStream();
      boolean isMirror = controller.getDevice().castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
      if (!isMirror) {
        String pkg = stream.startAppPackage;
        if (pkg != null && !pkg.isEmpty()) {
          stream.writeControl(top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.startApp(pkg));
          // 驻留虚拟屏模式下 displayId 已知，游戏一直在这块固定分辨率的屏上（通常直接命中任务已在目标屏并立即返回）；
          // 非驻留回退模式下则从日志解析本次会话新建虚拟屏 ID，把退回主屏的存活任务整体拉回。
          if (stream.residentVdDisplayId > 0) {
            this.virtualDisplayId = String.valueOf(stream.residentVdDisplayId);
          }
          restorePackageTaskToVirtualDisplay(pkg);
        }
      }
      if (stream.residentVdDisplayId > 0 && this.virtualDisplayId == null) {
        this.virtualDisplayId = String.valueOf(stream.residentVdDisplayId);
      }
      Surface surface = controller.getCurrentSurface();
      if (surface == null || !surface.isValid()) throw new Exception("surface not ready");
      // 连接时关闭背光（scrcpy 工具参数，两种投屏方式都生效）：
      // - 屏幕原本亮着：连接建立、视频就绪后用 SET_DISPLAY_POWER(false) 关背光（并注册 cleanUp 断开恢复亮屏）；
      // - 屏幕原本已熄灭：连接前已跳过预唤醒，这里不再发任何电源指令，保持全程熄灭且断开后不被 cleanUp 点亮；
      // - 未开启关闭背光：不处理。
      boolean turnScreenOff = controller.getDevice().lightOffOnConnect && stream.initialScreenOn;
      scrcpyPlayer = new ScrcpyPlayer(stream, surface, controller.getDevice().isAudio, uuid,
        turnScreenOff);
      controller.setClientPlayer(this);
      // 单应用 START_APP 已在上面、readFrame 之前发出（避免构造阻塞导致应用无法启动）。
    } catch (Exception e) {
      // 初始化视频首帧阶段目标编码器报错：弹「目标不支持当前编码格式」明确对话框，并静默关闭会话抑制通用断开提示
      String codecErr = clientStream.checkTargetCodecError();
      if (codecErr != null) {
        String reqCodec = clientStream.getScrcpyStream() != null
          ? clientStream.getScrcpyStream().effectiveVideoCodec : "h264";
        StreamCodecErrorHelper.showCodecUnsupportedDialog(null, reqCodec);
        top.saymzx.easycontrol.app.client.Client.markCodecFailureAndClose(uuid);
        scrcpyPlayer = null;
        return;
      }
      PublicTools.logToast("player", "scrcpy: " + e.getMessage(), false);
      scrcpyPlayer = null;
    }
  }

  // 后台异步查找本会话认领的虚拟屏 displayId，并把目标包位于主屏(display 0)的存活任务整体迁移到新虚拟屏
  // （am display move-stack 不重建 Activity，保留原游戏/应用实例）。
  // 多实例隔离规则：
  //   1) 每个虚拟屏只能被一个实例认领（VIRTUAL_DISPLAY_OWNERS），并用毫秒级启动时间戳过滤日志；
  //   2) 只迁移当前在主屏(display 0)的任务——若任务已经在其它非 0 虚拟屏上，说明正被另一个投屏会话使用，绝不抢占。
  // 使用独立新建的临时 ADB 连接执行查询与移动命令，不占用/干扰串流主 ADB 连接，结束或退出时在 finally 中关闭。
  public void restorePackageTaskToVirtualDisplay(final String pkg) {
    if (pkg == null || pkg.isEmpty() || device == null) return;
    Thread t = new Thread(() -> {
      top.saymzx.easycontrol.app.adb.Adb adb = null;
      try {
        adb = AdbTools.newAdb(device, AdbTools.CAST_ADB_MAX_DATA, AdbTools.CAST_TCP_BUFFER);
        // 前 19 位为 MM-DD HH:MM:SS.mmm（与 logcat -v time 精度对齐）
        String minStamp = (launchStamp != null && launchStamp.length() >= 19) ? launchStamp.substring(0, 19) : "";
        for (int i = 0; i < 30; i++) {
          if (isClose) return;
          // 首轮稍等，避开 ScrcpyStream 启动与 holder 管理 ADB 建连高峰，降低并发连接洪峰
          Thread.sleep(i == 0 ? (virtualDisplayId != null ? 800 : 1500) : 500);
          // 1. 解析并认领本会话虚拟屏 id（认领一次即缓存）
          String vdId = this.virtualDisplayId;
          if (vdId == null) {
            String logcat = adb.runAdbCmd("logcat -d -v time -t 200 -s scrcpy");
            if (logcat != null) {
              java.util.regex.Pattern p = java.util.regex.Pattern.compile("New display:.*\\(id=(\\d+)\\)");
              String candidate = null;
              for (String raw : logcat.split("\n")) {
                String ln = raw.trim();
                if (ln.length() < 19 || ln.charAt(14) != '.') continue;
                if (!minStamp.isEmpty() && ln.substring(0, 19).compareTo(minStamp) < 0) continue;
                java.util.regex.Matcher m = p.matcher(ln);
                if (m.find()) {
                  String id = m.group(1);
                  String owner = VIRTUAL_DISPLAY_OWNERS.get(id);
                  // 跳过已被其它实例认领的虚拟屏；同实例则复用
                  if (owner == null || owner.equals(instanceUuid)) candidate = id;
                }
              }
              if (candidate != null) {
                String prev = VIRTUAL_DISPLAY_OWNERS.putIfAbsent(candidate, instanceUuid);
                if (prev == null || prev.equals(instanceUuid)) {
                  vdId = candidate;
                  this.virtualDisplayId = candidate;
                  top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "claimed vd display id=" + vdId + " for instance=" + instanceUuid);
                }
              }
            }
          }
          if (vdId == null) continue;

          // 2. 找目标包已存在的任务 taskId 及其所在 Display
          String acts = adb.runAdbCmd("dumpsys activity activities");
          if (acts == null) continue;
          String taskId = null;
          String taskCurDisplay = null;
          String curDisplay = "?";
          for (String raw : acts.split("\n")) {
            java.util.regex.Matcher dm = java.util.regex.Pattern.compile("Display #(\\d+)").matcher(raw);
            if (dm.find()) curDisplay = dm.group(1);
            if (taskCurDisplay == null && raw.contains(pkg) && raw.contains("ActivityRecord{")) {
              taskCurDisplay = curDisplay;
            }
            if (taskId == null && raw.contains(pkg)) {
              java.util.regex.Matcher m1 = java.util.regex.Pattern.compile("Task\\{[^\\n]*?#(\\d+)").matcher(raw);
              if (m1.find()) taskId = m1.group(1);
              if (taskId == null) {
                java.util.regex.Matcher m2 = java.util.regex.Pattern.compile("TaskRecord\\{[^\\n]*?#(\\d+)").matcher(raw);
                if (m2.find()) taskId = m2.group(1);
              }
            }
          }
          if (taskId == null) continue;

          if (vdId.equals(taskCurDisplay)) {
            top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "single-app task on vd ok: taskId=" + taskId + " vd=" + vdId);
            return;
          }

          if (!"0".equals(taskCurDisplay)) {
            // 任务已经在其它非主屏显示器上：可能正被另一个活跃投屏会话使用，不抢占，交由服务端 START_APP 处理
            top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "skip move task on other display: pkg=" + pkg + " curDisplay=" + taskCurDisplay + " ownVd=" + vdId);
            return;
          }

          adb.runAdbCmd("am display move-stack " + taskId + " " + vdId);
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "move-stack exec: pkg=" + pkg + " taskId=" + taskId + " from=0 -> vd=" + vdId);
        }
      } catch (Exception e) {
        top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_stream", "reuse task restore stopped: " + e.getMessage());
      } finally {
        if (adb != null) {
          try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
      }
    }, "single-app-task-restore");
    t.setDaemon(true);
    t.start();
  }

  // 无缝切换 APP：在已有 scrcpy 控制通道上发送 START_APP（不重建数据流）
  public void sendControl(ByteBuffer data) {
    if (scrcpyPlayer != null) scrcpyPlayer.sendControl(data);
  }

  public void updateSurface(Surface surface) {
    if (scrcpyPlayer != null) scrcpyPlayer.setSurface(surface);
  }

  public void onSurfaceDestroyed() {
    if (scrcpyPlayer != null) scrcpyPlayer.onSurfaceDestroyed();
  }

  public String getVirtualDisplayId() {
    return virtualDisplayId;
  }

  public void close() {
    if (isClose) return;
    isClose = true;
    if (virtualDisplayId != null) {
      VIRTUAL_DISPLAY_OWNERS.remove(virtualDisplayId, instanceUuid);
    }
    if (scrcpyPlayer != null) scrcpyPlayer.close();
  }
}
