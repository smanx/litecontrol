import android.graphics.ImageFormat;
import android.graphics.RectF;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 轻量虚拟屏守护进程（由 app_process 以 shell 身份独立启动，不随单次 scrcpy 会话退出而销毁）。
 *
 * 核心边界：释放/回收虚拟屏与结束 App 进程彻底解耦。
 * - 空闲超时到期只调用 VirtualDisplay.release() 收回扩展屏（flags 不含 DESTROY_CONTENT_ON_REMOVAL，
 *   系统会把屏上任务退回主屏 display 0 继续运行），绝不执行 am force-stop / forceStopPackage。
 * - 进程被 SIGTERM 优雅停止时的 shutdown hook 同样只释放虚拟屏、清理状态文件，不杀目标应用。
 *
 * 参数（与 VdHolderManager 保持一致）：
 *   args[0]=虚拟屏名称(lc:<pkg>) args[1]=宽 args[2]=高 args[3]=dpi args[4]=state文件路径
 *   args[5]=空闲超时毫秒(可选，<=0 永不自动超时) args[6]=绑定包名(可选，默认从 lc: 名称解析)
 */
public final class LiteVdHolder {
  private static final String TAG = "LiteVdHolder";
  private static String sStateFile;
  private static File sActiveFile;
  private static File sCfgFile;
  private static int sDisplayId;
  private static volatile long sIdleTimeoutMs;
  private static ImageReader sImageReader;
  private static volatile long sLastActiveElapsed;
  private static volatile long sLastTouchElapsed;
  private static String sTargetPkg;
  private static VirtualDisplay sVd;
  private static String sName;
  private static volatile int sW, sH, sDpi;

  public static void main(String[] args) throws Exception {
    prepareMainLooper();
    applyWorkarounds();

    String name = args[0];
    int w = Integer.parseInt(args[1]);
    int h = Integer.parseInt(args[2]);
    int dpi = Integer.parseInt(args[3]);
    sName = name;
    sW = w;
    sH = h;
    sDpi = dpi;
    sStateFile = args[4];
    sIdleTimeoutMs = args.length > 5 ? Long.parseLong(args[5]) : -1L;
    if (args.length > 6) {
      sTargetPkg = args[6];
    } else {
      sTargetPkg = name.startsWith("lc:") ? name.substring(3) : name;
    }

    sCfgFile = new File(sStateFile + ".cfg");
    sActiveFile = new File(sStateFile + ".active");

    sImageReader = ImageReader.newInstance(w, h, 1, ImageFormat.RGB_565);
    Handler mainHandler = new Handler(Looper.getMainLooper());
    sImageReader.setOnImageAvailableListener(reader -> {
      try {
        Image img = reader.acquireLatestImage();
        if (img != null) img.close();
      } catch (Exception ignored) {}
    }, mainHandler);

    sVd = createNewVirtualDisplay(name, w, h, dpi, sImageReader.getSurface(), buildFlags());
    sDisplayId = sVd.getDisplay().getDisplayId();

    writeState();

    gcGestureRegion();
    touchActive();
    sLastActiveElapsed = SystemClock.elapsedRealtime();
    Log.i(TAG, "created vd name=" + name + " id=" + sDisplayId + " idleTimeoutMs=" + sIdleTimeoutMs);

    Runtime.getRuntime().addShutdownHook(new Thread(LiteVdHolder::cleanupVdAndFiles));

    // 原地尺寸/DPI 调整请求：读取 /data/local/tmp/lc_vd_resize_<displayId>.req（内容 "w h dpi"）
    // 并调用 VirtualDisplay.resize，不销毁虚拟屏、不把任务退回主屏，尺寸精确等于请求值（不走 wm size 的缩放层）。
    final Handler resizeHandler = new Handler(Looper.getMainLooper());
    final File resizeFile = new File("/data/local/tmp/lc_vd_resize_" + sDisplayId + ".req");
    resizeHandler.postDelayed(new Runnable() {
      @Override
      public void run() {
        try {
          if (resizeFile.exists()) {
            BufferedReader br = new BufferedReader(new FileReader(resizeFile));
            String line = br.readLine();
            br.close();
            resizeFile.delete();
            if (line != null) {
              String[] p = line.trim().split("\\s+");
              if (p.length >= 3) {
                int rw = Integer.parseInt(p[0]);
                int rh = Integer.parseInt(p[1]);
                int rdpi = Integer.parseInt(p[2]);
                if (rw > 0 && rh > 0 && rdpi > 0 && (rw != sW || rh != sH || rdpi != sDpi)) {
                  sVd.resize(rw, rh, rdpi);
                  sW = rw;
                  sH = rh;
                  sDpi = rdpi;
                  writeState();
                  Log.i(TAG, "resized vd in place: " + rw + "x" + rh + "/" + rdpi);
                }
              }
            }
          }
        } catch (Exception e) {
          Log.w(TAG, "resize request failed: " + e);
        }
        resizeHandler.postDelayed(this, 250L);
      }
    }, 250L);

    Handler handler = new Handler(Looper.getMainLooper());
    handler.postDelayed(new Runnable() {
      @Override
      public void run() {
        try {
          gcGestureRegion();
          sIdleTimeoutMs = readCfgTimeout(sIdleTimeoutMs);
          long now = SystemClock.elapsedRealtime();
          if (isMirroredByScrcpy() || hasUserAppOnDisplay()) {
            // 正在被 scrcpy 镜像，或扩展屏上有用户 App 在运行（与是否连接投屏无关）：持续刷新活跃时间
            sLastActiveElapsed = now;
            if (now - sLastTouchElapsed >= 10000L) touchActive();
          } else if (sIdleTimeoutMs > 0 && now - sLastActiveElapsed >= sIdleTimeoutMs) {
            // 空闲超时：只释放扩展屏，不杀 App（屏上任务由系统退回主屏继续运行）
            Log.i(TAG, "idle timeout reached, releasing vd only (app kept alive): " + sTargetPkg);
            cleanupVdAndFiles();
            handler.removeCallbacks(this);
            System.exit(0);
            return;
          }
        } catch (Exception ignored) {
        }
        handler.postDelayed(this, 10000L);
      }
    }, 10000L);

    Looper.loop();
  }

  private static synchronized void writeState() {
    try {
      String state = Process.myPid() + " " + sDisplayId + " " + sW + " " + sH + " " + sDpi + " " + sName + "\n";
      FileOutputStream fos = new FileOutputStream(sStateFile);
      try {
        fos.write(state.getBytes(StandardCharsets.UTF_8));
      } finally {
        fos.close();
      }
    } catch (Exception e) {
      Log.w(TAG, "writeState failed: " + e);
    }
  }

  /** 仅释放虚拟屏并删除 state/active/cfg 文件，绝不 force-stop 目标应用。 */
  private static void cleanupVdAndFiles() {
    try { gcGestureRegion(); } catch (Throwable ignored) {}
    try { if (sVd != null) sVd.release(); } catch (Exception ignored) {}
    try { if (sStateFile != null) new File(sStateFile).delete(); } catch (Exception ignored) {}
    try { if (sActiveFile != null) sActiveFile.delete(); } catch (Exception ignored) {}
    try { if (sCfgFile != null) sCfgFile.delete(); } catch (Exception ignored) {}
  }

  // 与历史版本完全一致的 Display flags（不含 DESTROY_CONTENT_ON_REMOVAL 0x100）：
  // API < 33: 0xcb；API 33: 0x3ccb；API >= 34: 0xfccb
  private static int buildFlags() {
    if (Build.VERSION.SDK_INT >= 34) return 0xfccb;
    if (Build.VERSION.SDK_INT >= 33) return 0x3ccb;
    return 0xcb;
  }

  private static void touchActive() {
    try {
      if (sActiveFile == null) return;
      if (!sActiveFile.exists()) sActiveFile.createNewFile();
      sActiveFile.setLastModified(System.currentTimeMillis());
      sLastTouchElapsed = SystemClock.elapsedRealtime();
    } catch (Exception ignored) {
    }
  }

  private static long readCfgTimeout(long fallback) {
    try {
      if (sCfgFile != null && sCfgFile.exists()) {
        BufferedReader br = new BufferedReader(new FileReader(sCfgFile));
        String line = br.readLine();
        br.close();
        if (line != null && !line.trim().isEmpty()) return Long.parseLong(line.trim());
      }
    } catch (Exception ignored) {
    }
    return fallback;
  }

  /** 扫描 /proc/<pid>/cmdline，判断是否有 scrcpy.Server 正在以 display_id=<本屏id> 镜像本屏。 */
  private static boolean isMirroredByScrcpy() {
    try {
      File proc = new File("/proc");
      File[] entries = proc.listFiles();
      if (entries == null) return false;
      String arg = "display_id=" + sDisplayId;
      for (File dir : entries) {
        String pid = dir.getName();
        if (pid.isEmpty() || !isDigits(pid)) continue;
        try {
          FileInputStream in = new FileInputStream(new File(dir, "cmdline"));
          byte[] buf = new byte[2048];
          int n = in.read(buf);
          in.close();
          if (n <= 0) continue;
          String cmdline = new String(buf, 0, n, StandardCharsets.UTF_8);
          // 本项目通过 ScrcpyLauncher 同进程反射调 Server.main，cmdline 主类名是 ScrcpyLauncher 而非 scrcpy.Server
          if (!cmdline.contains("com.genymobile.scrcpy.Server") && !cmdline.contains("ScrcpyLauncher")) continue;
          for (String token : cmdline.split("\u0000")) {
            if (arg.equals(token.trim())) return true;
          }
        } catch (Exception ignored) {
        }
      }
    } catch (Exception ignored) {
    }
    return false;
  }

  private static volatile String sHomePkg;

  /** 扩展屏上是否存在用户 App 任务：排除桌面 Launcher（type=home / 默认 HOME 包）与 SystemUI。 */
  private static boolean hasUserAppOnDisplay() {
    String homePkg = resolveHomePkg();
    java.io.BufferedReader br = null;
    java.lang.Process p = null;
    try {
      p = Runtime.getRuntime().exec(new String[]{"dumpsys", "activity", "activities"});
      br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
      java.util.regex.Pattern dispP = java.util.regex.Pattern.compile("^\\s*Display #(\\d+)\\b");
      java.util.regex.Pattern taskP = java.util.regex.Pattern.compile("^\\s*\\* Task\\{");
      java.util.regex.Pattern idP = java.util.regex.Pattern.compile("#(\\d+)\\b");
      java.util.regex.Pattern actP = java.util.regex.Pattern.compile("ActivityRecord\\{[^}]*?\\su\\d+\\s+([a-zA-Z][a-zA-Z0-9_.]*)/");
      java.util.regex.Pattern actTidP = java.util.regex.Pattern.compile("\\bt(\\d+)\\}");
      int curDisp = -1, pendingTid = -1;
      boolean skipTask = false;
      String line;
      while ((line = br.readLine()) != null) {
        String trim = line.trim();
        if (trim.startsWith("ActivityTaskSupervisor state:") || trim.startsWith("Resumed activities in task display areas")
            || trim.startsWith("Task display areas") || line.startsWith("ACTIVITY MANAGER ")) {
          curDisp = -1; pendingTid = -1;
        }
        java.util.regex.Matcher dm = dispP.matcher(line);
        if (dm.find()) { curDisp = Integer.parseInt(dm.group(1)); pendingTid = -1; continue; }
        if (curDisp != sDisplayId) continue;
        if (taskP.matcher(line).find()) {
          skipTask = line.contains("type=home");
          pendingTid = -1;
          java.util.regex.Matcher im = idP.matcher(line);
          if (im.find()) { try { pendingTid = Integer.parseInt(im.group(1)); } catch (Exception ignored) {} }
          continue;
        }
        if (pendingTid <= 0 || skipTask) continue;
        java.util.regex.Matcher am = actP.matcher(line);
        if (am.find()) {
          java.util.regex.Matcher tm = actTidP.matcher(line);
          if (tm.find() && Integer.parseInt(tm.group(1)) != pendingTid) continue;
          String pkg = am.group(1);
          if (!pkg.isEmpty() && !"com.android.systemui".equals(pkg) && !pkg.equals(homePkg)) return true;
          skipTask = true;
        }
      }
    } catch (Throwable ignored) {
    } finally {
      if (br != null) try { br.close(); } catch (Exception ignored) {}
      if (p != null) { try { p.destroy(); } catch (Exception ignored) {} }
    }
    return false;
  }

  private static String resolveHomePkg() {
    if (sHomePkg != null) return sHomePkg;
    String home = "com.android.launcher";
    java.lang.Process p = null;
    try {
      p = Runtime.getRuntime().exec(new String[]{"cmd", "package", "resolve-activity", "--brief",
        "-c", "android.intent.category.HOME", "-a", "android.intent.action.MAIN"});
      java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
      String line, last = null;
      while ((line = br.readLine()) != null) { if (!line.trim().isEmpty()) last = line.trim(); }
      br.close();
      p.waitFor();
      if (last != null) {
        int slash = last.indexOf('/');
        String pkg = (slash > 0 ? last.substring(0, slash) : last).trim();
        if (pkg.matches("[a-zA-Z0-9._]+")) home = pkg;
      }
    } catch (Throwable ignored) {
    } finally {
      if (p != null) try { p.destroy(); } catch (Exception ignored) {}
    }
    sHomePkg = home;
    return home;
  }

  private static boolean isDigits(String s) {
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c < '0' || c > '9') return false;
    }
    return true;
  }

  private static void prepareMainLooper() throws Exception {
    Looper.prepare();
    synchronized (Looper.class) {
      Field f = Looper.class.getDeclaredField("sMainLooper");
      f.setAccessible(true);
      f.set(null, Looper.myLooper());
    }
  }

  // 运行时 classpath 为 vd_holder.jar + scrcpy server jar（见 VdHolderManager），通过反射调用，编译期零依赖
  private static void applyWorkarounds() {
    try {
      Class<?> wc = Class.forName("com.genymobile.scrcpy.Workarounds");
      Method m = wc.getMethod("apply");
      m.invoke(null);
    } catch (Exception e) {
      Log.w(TAG, "Workarounds.apply reflection failed", e);
    }
  }

  // 清理 ColorOS 虚拟屏边缘触摸修复残留（scrcpy 会话进程异常退出后恢复 gesture 无效区域）
  private static final File GESTURE_REGION_DIR = new File("/data/local/tmp/lc_gesture_region");

  private static void gcGestureRegion() {
    File base = GESTURE_REGION_DIR;
    if (!base.exists()) return;
    try { Class.forName("android.view.OplusWindowManager"); } catch (Throwable t) { return; }
    File lock = new File(base, "lock");
    if (!acquireGestureRegionLock(base, lock)) return;
    try {
      File orig = new File(base, "orig.txt");
      File[] fs = base.listFiles();
      if (fs != null) for (File f : fs) {
        String n = f.getName();
        if (!n.startsWith("sess_")) continue;
        int pid;
        try { pid = Integer.parseInt(n.substring(5)); } catch (Throwable t) { f.delete(); continue; }
        if (pid == Process.myPid()) continue;
        if (!isGestureSessionAlive(pid)) f.delete();
      }
      boolean live = false;
      fs = base.listFiles();
      if (fs != null) for (File f : fs) if (f.getName().startsWith("sess_")) { live = true; break; }
      if (!live && orig.exists()) {
        boolean handled = false;
        if (isGestureRegionCleared()) {
          List<RectF> rects = readGestureOrig(orig);
          if (rects != null && !rects.isEmpty()) handled = updateGestureRegion(rects, false);
        } else {
          handled = true;
        }
        if (handled) orig.delete();
      }
    } catch (Throwable ignored) {
    } finally {
      try { new File(lock, "pid").delete(); } catch (Throwable ignored) {}
      try { lock.delete(); } catch (Throwable ignored) {}
    }
    try { File[] fs = base.listFiles(); if (fs != null && fs.length == 0) base.delete(); } catch (Throwable ignored) {}
  }

  private static boolean acquireGestureRegionLock(File base, File lock) {
    long deadline = System.currentTimeMillis() + 5000L;
    while (true) {
      if (lock.mkdir()) {
        try {
          FileOutputStream fos = new FileOutputStream(new File(lock, "pid"));
          try { fos.write(String.valueOf(Process.myPid()).getBytes(StandardCharsets.UTF_8)); } finally { fos.close(); }
        } catch (Throwable ignored) {}
        return true;
      }
      try {
        File pf = new File(lock, "pid");
        String s = "";
        if (pf.exists()) {
          BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(pf), StandardCharsets.UTF_8));
          try { s = r.readLine(); } finally { r.close(); }
        }
        int pid = -1;
        try { pid = Integer.parseInt(s.trim()); } catch (Throwable ignored) {}
        boolean stale = pid > 0 ? !isLockOwnerAlive(pid)
          : (lock.lastModified() > 0 && System.currentTimeMillis() - lock.lastModified() > 1500L);
        if (stale) {
          pf.delete();
          lock.delete();
          continue;
        }
      } catch (Throwable ignored) {}
      if (System.currentTimeMillis() > deadline) return false;
      try { Thread.sleep(25L); } catch (InterruptedException e) { return false; }
    }
  }

  private static String readProcCmdline(int pid) {
    try {
      File proc = new File("/proc/" + pid);
      if (!proc.exists()) return null;
      FileInputStream in = new FileInputStream(new File(proc, "cmdline"));
      byte[] buf = new byte[1024];
      int n;
      try { n = in.read(buf); } finally { in.close(); }
      return n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : null;
    } catch (Throwable ignored) {
      return null;
    }
  }

  private static boolean isGestureSessionAlive(int pid) {
    String cmd = readProcCmdline(pid);
    return cmd != null && cmd.contains("ScrcpyLauncher");
  }

  private static boolean isLockOwnerAlive(int pid) {
    String cmd = readProcCmdline(pid);
    return cmd != null && (cmd.contains("ScrcpyLauncher") || cmd.contains("LiteVdHolder"));
  }

  private static List<RectF> readGestureOrig(File orig) {
    List<RectF> out = new ArrayList<>();
    try {
      BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(orig), StandardCharsets.UTF_8));
      try {
        String line;
        while ((line = br.readLine()) != null) {
          String[] p = line.trim().split("\\s+");
          if (p.length < 4) continue;
          out.add(new RectF(Float.parseFloat(p[0]), Float.parseFloat(p[1]), Float.parseFloat(p[2]), Float.parseFloat(p[3])));
        }
      } finally { br.close(); }
      return out;
    } catch (Throwable ignored) {
      return null;
    }
  }

  private static boolean isGestureRegionCleared() {
    java.lang.Process p = null;
    BufferedReader br = null;
    try {
      p = new ProcessBuilder("dumpsys", "input").redirectErrorStream(true).start();
      br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
      String line;
      boolean found = false, cleared = false;
      while ((line = br.readLine()) != null) {
        if (found) continue; // 读完输出再关闭，避免 dumpsys 管道 Broken pipe
        if (!line.contains("InvalidRegion") || !line.contains("regionKey='gesture")) continue;
        found = true;
        cleared = line.contains("isDelete='true") || line.contains("region='[]");
      }
      return cleared;
    } catch (Throwable ignored) {
    } finally {
      if (br != null) try { br.close(); } catch (Throwable ignored) {}
      if (p != null) try { p.waitFor(); } catch (Throwable ignored) {}
      if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
    }
    return false;
  }

  private static boolean updateGestureRegion(List<RectF> rects, boolean isDelete) {
    try {
      Class<?> cls = Class.forName("android.view.OplusWindowManager");
      Object inst = cls.getMethod("getInstance").invoke(null);
      Method m = cls.getMethod("updateInvalidRegion", String.class, List.class, boolean.class, boolean.class, Bundle.class);
      Object r = m.invoke(inst, "gesture", rects, false, isDelete, null);
      return Boolean.TRUE.equals(r);
    } catch (Throwable ignored) {
      return false;
    }
  }

  @SuppressWarnings("unchecked")
  private static VirtualDisplay createNewVirtualDisplay(String name, int w, int h, int dpi, Surface surface, int flags) throws Exception {
    Class<?> smc = Class.forName("com.genymobile.scrcpy.wrappers.ServiceManager");
    Object displayManagerWrapper = smc.getMethod("getDisplayManager").invoke(null);
    Method m = displayManagerWrapper.getClass().getMethod(
      "createNewVirtualDisplay", String.class, int.class, int.class, int.class, Surface.class, int.class);
    return (VirtualDisplay) m.invoke(displayManagerWrapper, name, w, h, dpi, surface, flags);
  }

  private LiteVdHolder() {}
}
