package top.saymzx.easycontrol.app.helper;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import java.io.File;
import java.io.FileOutputStream;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/**
 * 远端启动器（一块扩展屏承载多 APP）桥接层：
 * - 加载被控可启动桌面应用列表（过滤无桌面入口的 overlay/框架占位包）。
 * - 批量拉取远端真实图标 PNG 并在本地按版本哈希缓存；首字图标在拉取前占位秒开。
 * - 查询指定虚拟屏上的存活任务、按 taskId 移除任务（供最近任务卡片展示与管理）。
 */
public final class LauncherBridge {
  private static final String HELPER_CLASS = "top.saymzx.easycontrol.server.helper.LauncherHostHelper";
  private static String pushedJarPath = null;

  public static final class AppItem {
    public String pkg;
    public String name;
    public String ver;
    public AppItem(String pkg, String name, String ver) { this.pkg = pkg; this.name = name; this.ver = ver; }
  }

  public static final class TaskItem {
    public int taskId;
    public String pkg;
    public TaskItem(int taskId, String pkg) { this.taskId = taskId; this.pkg = pkg; }
  }

  public interface AppsCallback { void onResult(List<AppItem> apps); }
  public interface IconsCallback { void onResult(Map<String, Bitmap> icons); }
  public interface TasksCallback { void onResult(List<TaskItem> tasks); }

  private LauncherBridge() {}

  private static final java.util.concurrent.ConcurrentHashMap<String, List<AppItem>> APPS_MEM =
    new java.util.concurrent.ConcurrentHashMap<>();
  private static final java.util.concurrent.ConcurrentHashMap<String, Bitmap> ICONS_MEM =
    new java.util.concurrent.ConcurrentHashMap<>();

  private static final java.util.concurrent.ConcurrentHashMap<String, Integer> SDK_MEM =
    new java.util.concurrent.ConcurrentHashMap<>();
  public interface SdkCallback { void onResult(int sdk); }

  public static Integer getCachedRemoteSdk(Device device) {
    if (device == null) return null;
    return SDK_MEM.get(device.getOriginUuid());
  }

  public static void queryRemoteSdk(Device device, SdkCallback cb) {
    if (device == null) { if (cb != null) cb.onResult(-1); return; }
    Integer hit = SDK_MEM.get(device.getOriginUuid());
    if (hit != null) { if (cb != null) AppData.uiHandler.post(() -> cb.onResult(hit)); return; }
    new Thread(() -> {
      int sdk = -1;
      Adb adb = null;
      try {
        adb = openFreshAdb(device);
        String s = adb.runAdbCmd("getprop ro.build.version.sdk");
        if (s != null) sdk = Integer.parseInt(s.trim());
      } catch (Throwable ignored) {
      } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) {}
      }
      if (sdk > 0) SDK_MEM.put(device.getOriginUuid(), sdk);
      final int res = sdk;
      AppData.uiHandler.post(() -> { if (cb != null) cb.onResult(res); });
    }, "lc-query-remote-sdk").start();
  }

  // 本地持久化的「包名 -> 应用名」映射：进入启动器列表尚未拉完前，收藏分区可先按真实中文名秒显示
  private static android.content.SharedPreferences namePrefs() {
    return AppData.applicationContext.getSharedPreferences("lc_launcher_app_names", Context.MODE_PRIVATE);
  }

  private static void saveAppNames(String originUuid, List<AppItem> apps) {
    try {
      org.json.JSONObject obj = new org.json.JSONObject();
      for (AppItem a : apps) if (a != null && a.pkg != null && a.name != null) obj.put(a.pkg, a.name);
      namePrefs().edit().putString("names_" + originUuid, obj.toString()).apply();
    } catch (Throwable ignored) {}
  }

  public static Map<String, String> getCachedAppNames(Device device) {
    Map<String, String> out = new HashMap<>();
    if (device == null) return out;
    String raw = namePrefs().getString("names_" + device.getOriginUuid(), "");
    try {
      if (raw != null && !raw.isEmpty()) {
        org.json.JSONObject obj = new org.json.JSONObject(raw);
        java.util.Iterator<String> it = obj.keys();
        while (it.hasNext()) {
          String k = it.next();
          out.put(k, obj.optString(k, k));
        }
      }
    } catch (Throwable ignored) {}
    List<AppItem> mem = APPS_MEM.get(device.getOriginUuid());
    if (mem != null) for (AppItem a : mem) if (a != null && a.pkg != null && a.name != null) out.put(a.pkg, a.name);
    return out;
  }

  public static List<AppItem> getCachedApps(String originUuid) {
    List<AppItem> l = originUuid != null ? APPS_MEM.get(originUuid) : null;
    return l != null && !l.isEmpty() ? new ArrayList<>(l) : null;
  }

  public static void loadLauncherApps(Device device, AppsCallback cb) {
    loadLauncherApps(device, false, cb);
  }

  public static void loadLauncherApps(Device device, boolean forceRefresh, AppsCallback cb) {
    String cacheKey = device.getOriginUuid();
    if (!forceRefresh) {
      List<AppItem> hit = APPS_MEM.get(cacheKey);
      if (hit != null && !hit.isEmpty()) {
        final List<AppItem> copy = new ArrayList<>(hit);
        AppData.uiHandler.post(() -> cb.onResult(copy)); // 命中内存缓存直接秒回，不再走 ADB 重载
        return;
      }
    }
    AdbTools.getAppList(device, output -> {
      List<AppItem> list = new ArrayList<>();
      if (output != null) {
        Set<String> seen = new HashSet<>();
        for (String raw : output.split("\\r?\\n")) {
          String t = raw.trim();
          if (!t.startsWith("APP|")) continue;
          String[] parts = t.split("\\|", -1);
          if (parts.length < 2) continue;
          String pkg = parts[1].trim();
          if (pkg.isEmpty() || seen.contains(pkg)) continue;
          // 第 6 段为是否含桌面 LAUNCHER 入口（1/0）；老格式无第 6 段时兜底包含
          if (parts.length >= 6 && !"1".equals(parts[5].trim())) continue;
          seen.add(pkg);
          String name = parts.length >= 3 && !parts[2].trim().isEmpty() ? parts[2].trim() : pkg;
          String ver = parts.length >= 4 ? parts[3].trim() : "";
          list.add(new AppItem(pkg, name, ver));
        }
      }
      final Collator collator = Collator.getInstance(new Locale("zh", "CN"));
      Collections.sort(list, (a, b) -> {
        int c = collator.compare(a.name, b.name);
        return c != 0 ? c : a.pkg.compareToIgnoreCase(b.pkg);
      });
      if (!list.isEmpty()) { APPS_MEM.put(cacheKey, new ArrayList<>(list)); saveAppNames(cacheKey, list); }
      cb.onResult(list);
    });
  }

  /** 计算当前版本应用集合对应的缓存目录：应用安装/卸载/版本变化时哈希变化自动失效旧图标。 */
  public static File iconCacheDir(Context ctx, Device device, List<AppItem> apps) {
    StringBuilder sb = new StringBuilder();
    for (AppItem a : apps) sb.append(a.pkg).append(':').append(a.ver).append(';');
    File base = ctx.getDir("remote_app_icons", Context.MODE_PRIVATE);
    return new File(base, Integer.toHexString((device.getOriginUuid() + "|" + sb).hashCode()));
  }

  public static void fetchIcons(Device device, List<String> pkgs, File cacheDir, IconsCallback cb) {
    new Thread(() -> {
      Map<String, Bitmap> map = new HashMap<>();
      try {
        cacheDir.mkdirs();
        List<String> missing = new ArrayList<>();
        String memPrefix = device.getOriginUuid() + "|";
        for (String pkg : pkgs) {
          Bitmap memBmp = ICONS_MEM.get(memPrefix + pkg);
          if (memBmp != null && !memBmp.isRecycled()) { map.put(pkg, memBmp); continue; }
          File f = new File(cacheDir, pkg + ".png");
          if (f.exists() && f.length() > 0) {
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b != null) { map.put(pkg, b); ICONS_MEM.put(memPrefix + pkg, b); }
          } else missing.add(pkg);
        }
        if (!missing.isEmpty()) {
          Adb adb = openFreshAdb(device);
          try {
            ensureHelperJar(adb);
            String resFile = "/data/local/tmp/lc_icons_res_" + System.currentTimeMillis() + ".txt";
            adb.runAdbCmd("rm -f " + resFile);
            adb.runAdbCmd("app_process -Djava.class.path=" + pushedJarPath + " / " + HELPER_CLASS
              + " icons " + resFile + " 96");
            String out = adb.runAdbCmdUtf8("cat " + resFile + " 2>/dev/null");
            adb.runAdbCmd("rm -f " + resFile);
            if (out != null) {
              Set<String> want = new HashSet<>(pkgs);
              for (String raw : out.split("\\r?\\n")) {
                String line = raw.trim();
                if (!line.startsWith("ICON|")) continue;
                String[] parts = line.split("\\|", 3);
                if (parts.length < 3 || !want.contains(parts[1])) continue;
                try {
                  byte[] png = Base64.decode(parts[2], Base64.DEFAULT);
                  if (png.length == 0) continue;
                  Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
                  if (bmp != null) {
                    File f = new File(cacheDir, parts[1] + ".png");
                    FileOutputStream fos = new FileOutputStream(f);
                    fos.write(png);
                    fos.close();
                    map.put(parts[1], bmp);
                    ICONS_MEM.put(memPrefix + parts[1], bmp);
                  }
                } catch (Throwable ignored) {}
              }
            }
          } finally {
            try { adb.close(); } catch (Exception ignored) {}
          }
        }
      } catch (Throwable ignored) {}
      final Map<String, Bitmap> result = map;
      AppData.uiHandler.post(() -> cb.onResult(result));
    }, "lc-launcher-icons").start();
  }

  public interface VdIdCallback { void onResult(int displayId); }

  /** 解析本会话新建的虚拟屏 displayId：取 scrcpy 日志中最后一条（最新）New display 行，避免误认领历史残留旧虚拟屏。 */
  public static void resolveNewestSessionVd(Device device, VdIdCallback cb) {
    new Thread(() -> {
      int found = -1;
      try {
        Adb adb = openFreshAdb(device);
        try {
          String log = adb.runAdbCmd("logcat -d -v time -t 400 -s scrcpy");
          if (log != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("New display:.*\\(id=(\\d+)\\)").matcher(log);
            while (m.find()) {
              try { found = Integer.parseInt(m.group(1)); } catch (Exception ignored) {}
            }
          }
        } finally {
          try { adb.close(); } catch (Exception ignored) {}
        }
      } catch (Throwable ignored) {}
      final int res = found;
      AppData.uiHandler.post(() -> cb.onResult(res));
    }, "lc-resolve-own-vd").start();
  }

  /** 当 ClientPlayer 尚未认领 VD id 时兜底：解析 dumpsys 中同时包含多个候选近期应用的非 0 Display。 */
  public static void findLauncherVdDisplay(Device device, List<String> candidatePkgs, VdIdCallback cb) {
    new Thread(() -> {
      int found = -1;
      try {
        Adb adb = openFreshAdb(device);
        try {
          String out = adb.runAdbCmd("dumpsys activity activities");
          Map<Integer, Set<String>> dispHits = new HashMap<>();
          int cur = -1;
          for (String raw : out.split("\\r?\\n")) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("Display #(\\d+)").matcher(raw);
            if (m.find()) { cur = Integer.parseInt(m.group(1)); continue; }
            if (cur <= 0 || !raw.contains("ActivityRecord{")) continue;
            for (String p : candidatePkgs) {
              if (p != null && raw.contains(" " + p + "/")) {
                dispHits.computeIfAbsent(cur, k -> new HashSet<>()).add(p);
              }
            }
          }
          int best = -1;
          for (Map.Entry<Integer, Set<String>> e : dispHits.entrySet()) {
            if (best < 0 || e.getValue().size() > dispHits.get(best).size()) best = e.getKey();
          }
          found = best;
        } finally {
          try { adb.close(); } catch (Exception ignored) {}
        }
      } catch (Throwable ignored) {}
      final int res = found;
      AppData.uiHandler.post(() -> cb.onResult(res));
    }, "lc-find-launcher-vd").start();
  }

  public static void listVdTasks(Device device, int displayId, TasksCallback cb) {
    new Thread(() -> {
      List<TaskItem> list = new ArrayList<>();
      try {
        Adb adb = openFreshAdb(device);
        try {
          ensureHelperJar(adb);
          String resFile = "/data/local/tmp/lc_tasks_res_" + System.currentTimeMillis() + ".txt";
          adb.runAdbCmd("rm -f " + resFile);
          adb.runAdbCmd("app_process -Djava.class.path=" + pushedJarPath + " / " + HELPER_CLASS
            + " tasks " + resFile + " " + displayId);
          String out = adb.runAdbCmdUtf8("cat " + resFile + " 2>/dev/null");
          adb.runAdbCmd("rm -f " + resFile);
          if (out != null) {
            for (String raw : out.split("\\r?\\n")) {
              String line = raw.trim();
              if (!line.startsWith("TASK|")) continue;
              String[] parts = line.split("\\|");
              if (parts.length < 3) continue;
              int id = Integer.parseInt(parts[1].trim());
              String pkg = parts[2].trim();
              if (id > 0 && !pkg.isEmpty()) list.add(new TaskItem(id, pkg));
            }
          }
        } finally {
          try { adb.close(); } catch (Exception ignored) {}
        }
      } catch (Throwable ignored) {}
      final List<TaskItem> result = list;
      android.util.Log.i("Easycontrol_launcher", "listTasks count=" + result.size());
      AppData.uiHandler.post(() -> cb.onResult(result));
    }, "lc-launcher-tasks").start();
  }

  /** tokens 元素格式 taskId:pkg（taskId=-1 时 helper 直接按包名 force-stop）。 */
  public static void removeTasks(Device device, List<String> tokens, Runnable onDone) {
    if (tokens == null || tokens.isEmpty()) {
      if (onDone != null) onDone.run();
      return;
    }
    new Thread(() -> {
      try {
        Adb adb = openFreshAdb(device);
        try {
          ensureHelperJar(adb);
          StringBuilder args = new StringBuilder();
          for (String t : tokens) {
            if (t == null || !t.matches("-?\\d+:[a-zA-Z0-9._]+")) continue;
            args.append(' ').append(t);
          }
          if (args.length() > 0) {
            String resFile = "/data/local/tmp/lc_rm_res_" + System.currentTimeMillis() + ".txt";
            adb.runAdbCmd("rm -f " + resFile);
            adb.runAdbCmd("app_process -Djava.class.path=" + pushedJarPath + " / " + HELPER_CLASS
              + " remove " + resFile + args);
            String rout = adb.runAdbCmdUtf8("cat " + resFile + " 2>/dev/null");
            android.util.Log.i("Easycontrol_launcher", "remove tokens=" + args.length() + " result=" + rout.replace('\n', ' ').replace('\r', ' '));
            adb.runAdbCmd("rm -f " + resFile);
          }
        } finally {
          try { adb.close(); } catch (Exception ignored) {}
        }
      } catch (Throwable ignored) {
      }
      if (onDone != null) AppData.uiHandler.post(onDone);
    }, "lc-launcher-rm-tasks").start();
  }

  private static Adb openFreshAdb(Device device) throws Exception {
    return AdbTools.newAdb(device, AdbTools.CAST_ADB_MAX_DATA, AdbTools.CAST_TCP_BUFFER);
  }

  private static synchronized void ensureHelperJar(Adb adb) throws Exception {
    if (pushedJarPath != null) return;
    String path = "/data/local/tmp/lc_launcher_helper_" + BuildConfig.VERSION_CODE + ".jar";
    String tmp = path + ".tmp";
    adb.runAdbCmd("rm -f " + tmp + " " + path);
    adb.pushFile(AppData.applicationContext.getResources().openRawResource(R.raw.easycontrol_server), tmp, null);
    adb.runAdbCmd("mv -f " + tmp + " " + path);
    pushedJarPath = path;
  }
}
