package top.saymzx.easycontrol.app.client.tools;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.buffer.BufferStream;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/**
 * 桌面投屏会话级「任务秒切」守护器：
 * - 每个会话只建一次独立 ADB 连接并常驻启动一次 LauncherHostHelper(switch_daemon)（复用同一 Binder proxy 与 Method 缓存）；
 * - 每次切后台任务直接往持续 shell 写一行指令、读一行回执（几十毫秒级），不再每次新建 ADB 和冷启 JVM；
 * - stop()/会话断开时关闭 shell 触发 helper stdin EOF 退出，不残留远端进程。
 */
public final class TaskSwitchDaemon {
  public interface SwitchCallback { void onResult(boolean moved); }

  private static final class Req {
    final String pkg; final int dispId; final SwitchCallback cb; final long enqueueAt;
    Req(String p, int d, SwitchCallback c) { pkg = p; dispId = d; cb = c; enqueueAt = System.currentTimeMillis(); }
  }

  private final Device device;
  private final LinkedBlockingQueue<Req> queue = new LinkedBlockingQueue<>();
  private final Object lock = new Object();
  private volatile boolean stopped = false;
  private volatile boolean workerRunning = false;
  private volatile BufferStream shell;
  private volatile Adb adb;

  public TaskSwitchDaemon(Device device) { this.device = device; }

  public void start() { ensureWorker(); }

  private void ensureWorker() {
    synchronized (lock) {
      if (stopped || workerRunning) return;
      workerRunning = true;
      Thread t = new Thread(this::runWorker, "lc-task-switch-daemon");
      t.setDaemon(true);
      t.start();
    }
  }

  public void request(String pkg, int dispId, SwitchCallback cb) {
    if (pkg == null || pkg.isEmpty()) { postResult(cb, false); return; }
    if (stopped) { postResult(cb, false); return; }
    ensureWorker();
    queue.offer(new Req(pkg, dispId, cb));
  }

  private static void postResult(SwitchCallback cb, boolean ok) {
    if (cb == null) return;
    AppData.uiHandler.post(() -> cb.onResult(ok));
  }

  private void runWorker() {
    int failRounds = 0;
    while (!stopped && failRounds < 3) {
      try {
        connectAndServe();
        if (!stopped) failRounds++;
      } catch (Throwable t) {
        android.util.Log.w("Easycontrol_launcher", "task switch daemon round error: " + t.getMessage());
        failRounds++;
      }
      closeShellQuietly();
      if (stopped || failRounds >= 3) break;
      // 断线重连前先把队列里滞留的请求立即回 false 走 START_APP 兜底，绝不让用户干等
      drainQueueFalse();
      try { Thread.sleep(600L); } catch (InterruptedException e) { break; }
    }
    failRounds = Math.max(failRounds, 3);
    drainQueueFalse();
    synchronized (lock) { workerRunning = false; }
  }

  // 进程内缓存 server 字节与远端路径，避免每次连接都读 raw 资源并重推整包
  private static byte[] serverBytesCache;
  private static int serverBytesSize = -1;

  private static synchronized byte[] serverBytes() throws Exception {
    if (serverBytesCache == null) {
      java.io.InputStream in = AppData.applicationContext.getResources().openRawResource(R.raw.easycontrol_server);
      java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
      byte[] buf = new byte[8192];
      int n;
      while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
      in.close();
      serverBytesCache = bos.toByteArray();
      serverBytesSize = serverBytesCache.length;
    }
    return serverBytesCache;
  }

  private void connectAndServe() throws Exception {
    Adb a = AdbTools.newAdb(device, AdbTools.CAST_ADB_MAX_DATA, AdbTools.CAST_TCP_BUFFER);
    BufferStream sh = null;
    try {
      if (stopped) { try { a.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } return; }
      String path = "/data/local/tmp/lc_task_switch_" + BuildConfig.VERSION_CODE + ".jar";
      serverBytes();
      String rs = a.runAdbCmd("stat -c %s " + path + " 2>/dev/null");
      if (rs == null || !rs.trim().equals(String.valueOf(serverBytesSize))) {
        String tmp = path + "." + (System.currentTimeMillis() % 1000000) + ".tmp";
        a.runAdbCmd("rm -f " + tmp);
        a.pushFile(new java.io.ByteArrayInputStream(serverBytesCache), tmp, null);
        a.runAdbCmd("mv -f " + tmp + " " + path);
      }
      if (stopped) { try { a.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } return; }

      String cmd = "CLASSPATH=" + path + " exec app_process / top.saymzx.easycontrol.server.helper.LauncherHostHelper switch_daemon";
      sh = a.execShell(cmd); // 非交互 shell 流：无提示符无回显，stdout 即 Java 进程输出
      synchronized (lock) { adb = a; shell = sh; }

      String hello = readLine(sh, 10000L);
      if (!"READY".equals(hello)) throw new Exception("daemon not ready: " + hello);
      android.util.Log.i("Easycontrol_launcher", "task switch daemon READY for session device=" + device.address);

      while (!stopped) {
        if (sh.isClosed()) throw new Exception("shell closed");
        Req r = queue.poll(2, TimeUnit.SECONDS);
        if (r == null) continue;
        long t0 = System.currentTimeMillis();
        String line = r.pkg + " " + r.dispId + "\n";
        sh.write(ByteBuffer.wrap(line.getBytes(StandardCharsets.UTF_8)));
        String resp = readLine(sh, 1500L); // 非交互流纯输出，正常 10~50ms 内返回 OK / NO
        long rtt = System.currentTimeMillis() - t0;
        boolean ok = "OK".equals(resp);
        android.util.Log.i("Easycontrol_launcher", "fast task switch " + r.pkg + " vd=" + r.dispId + " -> " + resp + " rtt=" + rtt + "ms");
        postResult(r.cb, ok);
      }
    } finally {
      if (sh != null) { try { sh.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
      try { a.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      synchronized (lock) { if (shell == sh) { shell = null; adb = null; } }
    }
  }

  private static String readLine(BufferStream sh, long timeoutMs) throws Exception {
    long deadline = System.currentTimeMillis() + timeoutMs;
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    while (System.currentTimeMillis() < deadline) {
      if (sh.isClosed()) throw new Exception("stream closed");
      while (sh.getSize() > 0) {
        byte b = sh.readByte();
        if (b == '\n') {
          String s = new String(buf.toByteArray(), StandardCharsets.UTF_8).trim();
          return s;
        }
        if (b != '\r') buf.write(b);
        if (buf.size() > 256) throw new Exception("line too long");
      }
      Thread.sleep(3L);
    }
    throw new Exception("read timeout");
  }

  private void drainQueueFalse() {
    Req r;
    while ((r = queue.poll()) != null) postResult(r.cb, false);
  }

  public void stop() {
    stopped = true;
    synchronized (lock) { closeShellQuietly(); }
    drainQueueFalse();
  }

  private void closeShellQuietly() {
    BufferStream s = shell; Adb a = adb;
    shell = null; adb = null;
    if (s != null) { try { s.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
    if (a != null) { try { a.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
  }
}
