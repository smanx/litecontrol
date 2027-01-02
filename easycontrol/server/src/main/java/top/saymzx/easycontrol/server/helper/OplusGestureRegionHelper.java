package top.saymzx.easycontrol.server.helper;

import android.graphics.RectF;
import android.os.Bundle;
import android.os.Process;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ColorOS/Oplus 虚拟屏边缘触摸修复。
 *
 * ColorOS 的 SystemUI（SwipeUpGestureManager）通过 IOplusWindowManager.updateInvalidRegion("gesture", ...)
 * 注册了一块「无效区域」（主屏左右各 72px、底部手势条区域）；libinputflingerextimpl.so 在
 * InputDispatcher 拦截事件时只按事件 x/y 判断、完全不区分 displayId，导致任何虚拟屏（1080x1920 等）
 * 上落入主屏坐标无效区域的左/右边缘触摸被直接丢弃。
 *
 * 本类在镜像/控制非主屏（display_id>0 或 new_display）的 scrcpy 会话期间临时删除该 "gesture" 区域并在
 * 会话结束时恢复原始区域；通过 /data/local/tmp/lc_gesture_region 下的标记文件支持同机多会话引用计数，
 * 进程异常退出后由 LiteVdHolder 的周期性 gc 清理残留标记并恢复区域。
 */
public final class OplusGestureRegionHelper {
  private static final String TAG = "Easycontrol_gesture_region";
  private static final File BASE = new File("/data/local/tmp/lc_gesture_region");
  private static final File LOCK = new File(BASE, "lock");
  private static final File ORIG = new File(BASE, "orig.txt");
  private static final String REGION_KEY = "gesture";
  private static final Pattern RECTF_PATTERN = Pattern.compile("RectF\\(([^)]+)\\)");

  private OplusGestureRegionHelper() {}

  public static boolean isSupported() {
    try {
      Class.forName("android.view.OplusWindowManager");
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  /** 会话启动：记录当前 gesture 无效区域并删除；同进程 PID 作为引用计数标记。 */
  public static void acquireForCurrentProcess() {
    if (!isSupported()) return;
    if (!acquireLock()) return;
    try {
      if (!BASE.exists()) BASE.mkdirs();
      cleanupStaleMarkers();
      File marker = markerFile(Process.myPid());
      try { marker.createNewFile(); } catch (Throwable ignored) {}
      List<RectF> cur = readCurrentGestureRegion();
      if (cur == null) return;
      if (!ORIG.exists()) {
        if (!cur.isEmpty()) {
          writeOrig(cur);
          callUpdateInvalidRegion(new ArrayList<RectF>(), true);
        }
      } else {
        if (!cur.isEmpty()) callUpdateInvalidRegion(new ArrayList<RectF>(), true);
      }
    } catch (Throwable ignored) {
    } finally {
      releaseLock();
    }
  }

  /** 会话守护线程周期调用：若 SystemUI 重新写回 gesture 无效区域则再次删除。 */
  public static void ensureClearedForCurrentProcess() {
    if (!isSupported() || !BASE.exists()) return;
    if (!acquireLock()) return;
    try {
      File marker = markerFile(Process.myPid());
      if (!marker.exists()) return;
      cleanupStaleMarkers();
      List<RectF> cur = readCurrentGestureRegion();
      if (cur == null) return;
      if (!ORIG.exists()) {
        if (!cur.isEmpty()) {
          writeOrig(cur);
          callUpdateInvalidRegion(new ArrayList<RectF>(), true);
        }
      } else if (!cur.isEmpty()) {
        callUpdateInvalidRegion(new ArrayList<RectF>(), true);
      }
    } catch (Throwable ignored) {
    } finally {
      releaseLock();
    }
  }

  /** 会话结束：移除自身标记；若已无存活会话则把 gesture 区域恢复为会话前快照。 */
  public static void releaseForCurrentProcess() {
    if (!isSupported() || !BASE.exists()) return;
    if (!acquireLock()) return;
    try {
      markerFile(Process.myPid()).delete();
      cleanupStaleMarkers();
      if (!hasLiveMarkers() && ORIG.exists()) {
        if (restoreOrigIfStillCleared()) ORIG.delete();
      }
    } catch (Throwable ignored) {
    } finally {
      releaseLock();
    }
    cleanupEmptyDirIfPossible();
  }

  /** 由 LiteVdHolder 周期调用：清理已退出会话的残留标记，无人使用时恢复原始 gesture 区域。 */
  public static void gc() {
    if (!isSupported() || !BASE.exists()) return;
    if (!acquireLock()) return;
    try {
      cleanupStaleMarkers();
      if (!hasLiveMarkers() && ORIG.exists()) {
        if (restoreOrigIfStillCleared()) ORIG.delete();
      }
    } catch (Throwable ignored) {
    } finally {
      releaseLock();
    }
    cleanupEmptyDirIfPossible();
  }

  private static boolean restoreOrigIfStillCleared() {
    List<RectF> cur = readCurrentGestureRegion();
    if (cur == null) return false; // 读取失败则保留快照，待下次 gc 重试
    // 当前仍是空的才恢复快照；若 SystemUI 已重新写入新区域，保留系统自己的结果，避免旧快照覆盖新配置
    if (!cur.isEmpty()) return true;
    List<RectF> orig = readOrig();
    if (orig == null || orig.isEmpty()) return true;
    return callUpdateInvalidRegion(orig, false);
  }

  private static File markerFile(int pid) {
    return new File(BASE, "sess_" + pid);
  }

  private static boolean hasLiveMarkers() {
    File[] fs = BASE.listFiles();
    if (fs == null) return false;
    for (File f : fs) {
      if (f.getName().startsWith("sess_")) return true;
    }
    return false;
  }

  private static void cleanupStaleMarkers() {
    File[] fs = BASE.listFiles();
    if (fs == null) return;
    for (File f : fs) {
      String name = f.getName();
      if (!name.startsWith("sess_")) continue;
      int pid;
      try {
        pid = Integer.parseInt(name.substring(5));
      } catch (Throwable t) {
        f.delete();
        continue;
      }
      if (pid == Process.myPid()) continue;
      if (!isScrcpyLauncherAlive(pid)) f.delete();
    }
  }

  private static boolean isScrcpyLauncherAlive(int pid) {
    try {
      File proc = new File("/proc/" + pid);
      if (!proc.exists()) return false;
      FileInputStream in = new FileInputStream(new File(proc, "cmdline"));
      byte[] buf = new byte[1024];
      int n;
      try {
        n = in.read(buf);
      } finally {
        in.close();
      }
      if (n <= 0) return false;
      String cmdline = new String(buf, 0, n, StandardCharsets.UTF_8);
      return cmdline.contains("ScrcpyLauncher");
    } catch (Throwable ignored) {
      return false;
    }
  }

  private static void writeOrig(List<RectF> rects) {
    try {
      OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(ORIG), StandardCharsets.UTF_8);
      try {
        for (RectF r : rects) {
          w.write(r.left + " " + r.top + " " + r.right + " " + r.bottom + "\n");
        }
      } finally {
        w.close();
      }
    } catch (Throwable ignored) {
    }
  }

  private static List<RectF> readOrig() {
    List<RectF> out = new ArrayList<>();
    try {
      BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(ORIG), StandardCharsets.UTF_8));
      try {
        String line;
        while ((line = br.readLine()) != null) {
          String[] p = line.trim().split("\\s+");
          if (p.length < 4) continue;
          out.add(new RectF(Float.parseFloat(p[0]), Float.parseFloat(p[1]),
            Float.parseFloat(p[2]), Float.parseFloat(p[3])));
        }
      } finally {
        br.close();
      }
      return out;
    } catch (Throwable ignored) {
      return null;
    }
  }

  /** 读 dumpsys input 里的 "gesture" 无效区域：返回空列表表示已删除/空，null 表示无法读取。 */
  private static List<RectF> readCurrentGestureRegion() {
    java.lang.Process p = null;
    BufferedReader br = null;
    try {
      p = new ProcessBuilder("dumpsys", "input").redirectErrorStream(true).start();
      br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
      String line;
      List<RectF> result = null;
      while ((line = br.readLine()) != null) {
        if (result != null) continue; // 读完全部输出再关闭，避免 dumpsys 管道 Broken pipe 告警
        if (!line.contains("InvalidRegion") || !line.contains("regionKey='" + REGION_KEY)) continue;
        List<RectF> out = new ArrayList<>();
        if (line.contains("isDelete='true") || line.contains("region='[]")) {
          result = out;
          continue;
        }
        Matcher m = RECTF_PATTERN.matcher(line);
        while (m.find()) {
          String[] p4 = m.group(1).split(",");
          if (p4.length < 4) continue;
          try {
            out.add(new RectF(Float.parseFloat(p4[0].trim()), Float.parseFloat(p4[1].trim()),
              Float.parseFloat(p4[2].trim()), Float.parseFloat(p4[3].trim())));
          } catch (Throwable ignored) {
          }
        }
        result = out;
      }
      return result;
    } catch (Throwable ignored) {
      return null;
    } finally {
      if (br != null) try { br.close(); } catch (Throwable ignored) {}
      if (p != null) try { p.waitFor(); } catch (Throwable ignored) {}
      if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
    }
  }

  private static boolean callUpdateInvalidRegion(List<RectF> rects, boolean isDelete) {
    try {
      Class<?> cls = Class.forName("android.view.OplusWindowManager");
      Method getInstance = cls.getMethod("getInstance");
      Object inst = getInstance.invoke(null);
      Method m = cls.getMethod("updateInvalidRegion", String.class, List.class, boolean.class, boolean.class, Bundle.class);
      Object r = m.invoke(inst, REGION_KEY, rects, false, isDelete, (Bundle) null);
      return Boolean.TRUE.equals(r);
    } catch (Throwable t) {
      System.err.println(TAG + ": updateInvalidRegion failed: " + t);
      return false;
    }
  }

  private static boolean acquireLock() {
    try {
      if (!BASE.exists()) BASE.mkdirs();
    } catch (Throwable ignored) {}
    long deadline = System.currentTimeMillis() + 3000L;
    while (true) {
      if (LOCK.mkdir()) {
        try {
          FileOutputStream fos = new FileOutputStream(new File(LOCK, "pid"));
          try {
            fos.write(String.valueOf(Process.myPid()).getBytes(StandardCharsets.UTF_8));
          } finally {
            fos.close();
          }
        } catch (Throwable ignored) {}
        return true;
      }
      // 清理崩溃残留的锁：持有者进程已死，或锁目录创建后长时间未写入有效 pid
      try {
        File pf = new File(LOCK, "pid");
        String s = "";
        if (pf.exists()) {
          BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(pf), StandardCharsets.UTF_8));
          try { s = r.readLine(); } finally { r.close(); }
        }
        int pid = -1;
        try { pid = Integer.parseInt(s.trim()); } catch (Throwable ignored) {}
        boolean stale = pid > 0 ? !isLockHolderAlive(pid)
          : (LOCK.lastModified() > 0 && System.currentTimeMillis() - LOCK.lastModified() > 3000L);
        if (stale) {
          pf.delete();
          LOCK.delete();
          continue;
        }
      } catch (Throwable ignored) {}
      if (System.currentTimeMillis() > deadline) return false;
      try { Thread.sleep(25L); } catch (InterruptedException e) { return false; }
    }
  }

  private static boolean isLockHolderAlive(int pid) {
    try {
      File proc = new File("/proc/" + pid);
      if (!proc.exists()) return false;
      FileInputStream in = new FileInputStream(new File(proc, "cmdline"));
      byte[] buf = new byte[1024];
      int n;
      try {
        n = in.read(buf);
      } finally {
        in.close();
      }
      if (n <= 0) return false;
      String cmdline = new String(buf, 0, n, StandardCharsets.UTF_8);
      return cmdline.contains("ScrcpyLauncher") || cmdline.contains("LiteVdHolder");
    } catch (Throwable ignored) {
      return false;
    }
  }

  private static void releaseLock() {
    try { new File(LOCK, "pid").delete(); } catch (Throwable ignored) {}
    try { LOCK.delete(); } catch (Throwable ignored) {}
  }

  private static void cleanupEmptyDirIfPossible() {
    try {
      File[] fs = BASE.listFiles();
      if (fs != null && fs.length == 0 && !LOCK.exists()) BASE.delete();
    } catch (Throwable ignored) {}
  }
}
