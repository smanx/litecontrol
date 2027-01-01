package top.saymzx.easycontrol.app.client.tools;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.buffer.BufferStream;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/**
 * 「熄屏可控」会话级管理器：
 * - 使用独立临时 ADB 连接推送 easycontrol_server jar 并以持续 shell（exec app_process）运行 ScreenOffControlHelper。
 * - off 模式：保持物理面板 powerMode=Off（熄屏）+ 对 display 0 刷 userActivity 防 Doze，触控在息屏下可用。
 * - awake 模式：只刷 userActivity 防 Doze、不动面板（用户点「亮背光/唤醒」时切换）。
 * - 生命周期：断开投屏 close() 关闭 shell 流后，helper 收到 stdin EOF 立即退出（adbd 同时回收 shell 子进程），绝不残留。
 */
public final class ScreenOffControlManager {
  private final Device device;
  private final Object lock = new Object();
  private volatile boolean stopped = false;
  private volatile String mode;
  private volatile Adb adb;
  private volatile BufferStream shell;
  private volatile String jarPath;
  private final java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean(false);
  private volatile Thread hbThread;

  public ScreenOffControlManager(Device device, String initialMode) {
    this.device = device;
    this.mode = initialMode != null ? initialMode : "awake";
  }

  public String getMode() {
    return mode;
  }

  public void start() {
    if (!started.compareAndSet(false, true)) return; // 防重复 start 叠加多个心跳线程
    Thread t = new Thread(this::runInternal, "lc-screenoff-start");
    t.setDaemon(true);
    t.start();
    // 每 3 秒向 helper stdin 写一次心跳：主控被强杀或异常断连而管道未 EOF 时，helper 也能在 20s 内自退出释放唤醒锁
    Thread hb = new Thread(() -> {
      try {
        while (!stopped) {
          Thread.sleep(3000L);
          synchronized (lock) {
            if (stopped) break;
            if (shell != null && !shell.isClosed()) {
              try { shell.write(ByteBuffer.wrap("ping\n".getBytes(StandardCharsets.UTF_8))); }
              catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
            }
          }
        }
      } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }, "lc-screenoff-hb");
    hb.setDaemon(true);
    hbThread = hb;
    hb.start();
  }

  private void failAndStop(BufferStream s, Adb a) {
    stopped = true;
    if (hbThread != null) hbThread.interrupt();
    closeQuietly(s, a);
  }

  private void runInternal() {
    Adb localAdb = null;
    BufferStream localShell = null;
    try {
      Adb a = null;
      for (int i = 0; i < 3 && !stopped; i++) {
        try {
          a = AdbTools.newAdb(device, AdbTools.CAST_ADB_MAX_DATA, AdbTools.CAST_TCP_BUFFER);
          break;
        } catch (Exception e) {
          try { Thread.sleep(500L); } catch (InterruptedException ignored) { break; }
        }
      }
      if (a == null || stopped) { failAndStop(null, a); return; }
      localAdb = a;
      final String path = "/data/local/tmp/lc_keepoff_helper_" + BuildConfig.VERSION_CODE + ".jar";
      String tmpPath = path + "." + (System.currentTimeMillis() % 1000000) + ".tmp";
      a.runAdbCmd("rm -f " + tmpPath);
      a.pushFile(AppData.applicationContext.getResources().openRawResource(R.raw.easycontrol_server), tmpPath, null);
      // 原子 mv 到固定版本路径：正在运行的旧实例继续持有原 inode 不受影响，也不会在 /data/local/tmp 堆积会话临时文件
      a.runAdbCmd("mv -f " + tmpPath + " " + path);
      if (stopped) {
        failAndStop(localShell, a);
        return;
      }
      // 非交互 shell 流（无 PTY 提示符/回显）：stdin 命令直达 app_process，断连关闭 socket 时可靠 EOF 退出
      String initialMode = mode;
      String cmd = "CLASSPATH=" + path + " exec app_process / top.saymzx.easycontrol.server.helper.ScreenOffControlHelper "
        + initialMode;
      BufferStream sh = a.execShell(cmd);
      localShell = sh;
      synchronized (lock) {
        if (stopped) {
          failAndStop(localShell, localAdb);
          return;
        }
        adb = localAdb;
        shell = localShell;
        jarPath = path;
        // 若推 jar/建流期间用户已切换过模式（如点开启背光切 awake），建流后补发一次最新 mode
        if (!mode.equals(initialMode)) {
          sh.write(ByteBuffer.wrap((mode + "\n").getBytes(StandardCharsets.UTF_8)));
        }
      }
      top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_keepoff", "started mode=" + mode + " for " + device.address);
    } catch (Exception e) {
      top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_keepoff", "start failed: " + e);
      failAndStop(localShell, localAdb);
    }
  }

  public void setPanelOff(boolean panelOff) {
    setMode(panelOff ? "off" : "awake");
  }

  /** 无投屏会话时通过独立 ADB 执行一次性 shell 命令（如电源键 input keyevent 26）。 */
  public static void runShellOnce(Device device, String shellCmd) {
    if (device == null || shellCmd == null) return;
    final Device dev = device;
    new Thread(() -> {
      Adb adb = null;
      try {
        adb = AdbTools.newAdb(dev);
        adb.runAdbCmd(shellCmd);
      } catch (Throwable t) {
        top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_keepoff", "standalone shell failed: " + t);
      } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) { }
      }
    }, "lc-standalone-shell").start();
  }

  public void setMode(String newMode) {
    if (newMode == null) return;
    mode = newMode;
    // 不跳过重发的 awake：外部电源键/超时休眠可能已改变面板状态，重复点「开启背光」必须再次下发点亮指令
    synchronized (lock) {
      try {
        if (shell != null && !stopped) {
          shell.write(ByteBuffer.wrap((newMode + "\n").getBytes(StandardCharsets.UTF_8)));
        }
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  public void stop() {
    stopped = true;
    if (hbThread != null) hbThread.interrupt();
    synchronized (lock) {
      closeQuietly(shell, adb);
      shell = null;
      adb = null;
    }
  }

  private static void closeQuietly(BufferStream s, Adb a) {
    if (s != null) {
      try { s.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    if (a != null) {
      try { a.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }
}
