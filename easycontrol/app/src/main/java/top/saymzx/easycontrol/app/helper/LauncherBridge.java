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

  private static final java.util.Set<String> ICON_DISK_MISS =
    java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

  /** 同步读取已缓存的远端应用图标（先内存 ICONS_MEM，未命中再尝试本地磁盘缓存一次；不在后台发起 ADB 拉取）。 */
  public static Bitmap getCachedIconSync(Device device, String pkg) {
    if (device == null || pkg == null || pkg.isEmpty() || AppData.applicationContext == null) return null;
    String key = device.getOriginUuid() + "|" + pkg;
    Bitmap m = ICONS_MEM.get(key);
    if (m != null && !m.isRecycled()) return m;
    if (ICON_DISK_MISS.contains(key)) return null;
    List<AppItem> apps = APPS_MEM.get(device.getOriginUuid());
    if (apps == null || apps.isEmpty()) apps = parseSavedApps(appListPrefs().getString("list_" + device.getOriginUuid(), ""));
    if (apps.isEmpty()) { ICON_DISK_MISS.add(key); return null; }
    File dir = iconCacheDir(AppData.applicationContext, device, apps);
    File f = new File(dir, pkg + ".png");
    if (!f.exists() || f.length() <= 0) { ICON_DISK_MISS.add(key); return null; }
    Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
    if (b != null) { ICONS_MEM.put(key, b); return b; }
    ICON_DISK_MISS.add(key);
    return null;
  }

  public static List<AppItem> getCachedApps(String originUuid) {
    List<AppItem> l = originUuid != null ? APPS_MEM.get(originUuid) : null;
    return l != null && !l.isEmpty() ? new ArrayList<>(l) : null;
  }

  public static void loadLauncherApps(Device device, AppsCallback cb) {
    loadLauncherApps(device, false, cb);
  }

  private static android.content.SharedPreferences appListPrefs() {
    return AppData.applicationContext.getSharedPreferences("lc_launcher_apps", Context.MODE_PRIVATE);
  }

  public interface FreshAppsCallback { void onResult(List<AppItem> apps, boolean changed); }

  private static final Object REFRESH_LOCK = new Object();
  private static final Map<String, List<FreshAppsCallback>> INFLIGHT_CB = new HashMap<>();

  public static boolean hasAnyCachedApps(String originUuid) {
    if (originUuid == null) return false;
    List<AppItem> mem = APPS_MEM.get(originUuid);
    if (mem != null && !mem.isEmpty()) return true;
    try { return appListPrefs().contains("list_" + originUuid); } catch (Throwable e) { return false; }
  }

  private static List<AppItem> parseSavedApps(String raw) {
    List<AppItem> out = new ArrayList<>();
    if (raw == null || raw.isEmpty()) return out;
    try {
      org.json.JSONArray arr = new org.json.JSONArray(raw);
      for (int i = 0; i < arr.length(); i++) {
        org.json.JSONObject o = arr.optJSONObject(i);
        if (o == null) continue;
        String pkg = o.optString("p", "").trim();
        if (pkg.isEmpty()) continue;
        String nm = o.optString("n", pkg);
        String ver = o.optString("v", "");
        out.add(new AppItem(pkg, nm.isEmpty() ? pkg : nm, ver));
      }
    } catch (Throwable ignored) {}
    return out;
  }

  private static void saveAppListCache(String originUuid, List<AppItem> list) {
    try {
      org.json.JSONArray arr = new org.json.JSONArray();
      for (AppItem a : list) {
        org.json.JSONObject o = new org.json.JSONObject();
        o.put("p", a.pkg);
        o.put("n", a.name == null ? a.pkg : a.name);
        o.put("v", a.ver == null ? "" : a.ver);
        arr.put(o);
      }
      appListPrefs().edit().putString("list_" + originUuid, arr.toString()).apply();
    } catch (Throwable ignored) {}
  }

  private static List<AppItem> parseAndSortFresh(String output) {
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
    return list;
  }

  private static boolean sameAppList(List<AppItem> a, List<AppItem> b) {
    if (a == null || b == null || a.size() != b.size()) return false;
    for (int i = 0; i < a.size(); i++) {
      AppItem x = a.get(i), y = b.get(i);
      if (!x.pkg.equals(y.pkg) || !java.util.Objects.equals(x.name, y.name) || !java.util.Objects.equals(x.ver, y.ver)) return false;
    }
    return true;
  }

  // 在工作线程完成 fresh 解析/拼音排序后，把结果回主线程；统一在此更新缓存并分发回调
  private static void fetchFreshAdb(String key, Device device, FreshAppsCallback resultCb) {
    AdbTools.getAppList(device, output -> {
      new Thread(() -> {
        final List<AppItem> fresh = parseAndSortFresh(output);
        final boolean ok = !fresh.isEmpty();
        AppData.uiHandler.post(() -> {
          List<AppItem> deliver = fresh;
          if (ok) {
            APPS_MEM.put(key, new ArrayList<>(fresh));
            saveAppListCache(key, fresh);
            saveAppNames(key, fresh);
          }
          if (resultCb != null) resultCb.onResult(deliver, ok);
        });
      }, "lc-applist-parse").start();
    });
  }

  public static void loadLauncherApps(Device device, boolean forceRefresh, AppsCallback cb) {
    loadLauncherApps(device, forceRefresh, cb, null);
  }

  // silentCb 非空时：若首返来自本地缓存，随后自动静默走一次 ADB 新鲜拉取并按 changed 回调通知
  public static void loadLauncherApps(Device device, boolean forceRefresh, AppsCallback cb, FreshAppsCallback silentCb) {
    String cacheKey = device.getOriginUuid();
    if (!forceRefresh) {
      List<AppItem> hit = APPS_MEM.get(cacheKey);
      if (hit != null && !hit.isEmpty()) {
        final List<AppItem> copy = new ArrayList<>(hit);
        AppData.uiHandler.post(() -> {
          cb.onResult(copy);
          if (silentCb != null) refreshAppsFresh(device, silentCb);
        });
        return;
      }
      final String savedRaw = appListPrefs().getString("list_" + cacheKey, "");
      if (savedRaw != null && !savedRaw.isEmpty()) {
        new Thread(() -> {
          final List<AppItem> cached = parseSavedApps(savedRaw);
          AppData.uiHandler.post(() -> {
            if (!cached.isEmpty()) {
              cb.onResult(new ArrayList<>(cached));
              if (silentCb != null) refreshAppsFresh(device, silentCb);
            } else runSingleFreshLoad(device, cacheKey, cb);
          });
        }, "lc-applist-cache-read").start();
        return;
      }
    }
    runSingleFreshLoad(device, cacheKey, cb);
  }

  private static void runSingleFreshLoad(Device device, String cacheKey, AppsCallback cb) {
    // 无本地缓存时这次本身就走 ADB 新鲜拉取，直接复用 refreshAppsFresh 的去重通道，避免重复请求
    refreshAppsFresh(device, (apps, changed) -> cb.onResult(apps));
  }

  public static void refreshAppsFresh(Device device, FreshAppsCallback cb) {
    String key = device.getOriginUuid();
    synchronized (REFRESH_LOCK) {
      List<FreshAppsCallback> list = INFLIGHT_CB.get(key);
      if (list != null) {
        if (cb != null) list.add(cb);
        return;
      }
      List<FreshAppsCallback> nl = new ArrayList<>();
      if (cb != null) nl.add(cb);
      INFLIGHT_CB.put(key, nl);
    }
    // 基线快照解析放后台线程，避免阻塞主线程 JSON 解析
    new Thread(() -> {
      List<AppItem> baseline;
      List<AppItem> mem = APPS_MEM.get(key);
      if (mem != null && !mem.isEmpty()) baseline = new ArrayList<>(mem);
      else {
        List<AppItem> s = parseSavedApps(appListPrefs().getString("list_" + key, ""));
        baseline = s.isEmpty() ? null : s;
      }
      final List<AppItem> base = baseline;
      AppData.uiHandler.post(() -> {
        fetchFreshAdb(key, device, (fresh, ok) -> {
          List<FreshAppsCallback> cbs;
          synchronized (REFRESH_LOCK) {
            cbs = INFLIGHT_CB.remove(key);
            if (cbs == null) cbs = new ArrayList<>();
          }
          List<AppItem> out = ok ? fresh : (base != null ? base : new ArrayList<AppItem>());
          boolean changed = ok && !sameAppList(base, out);
          for (FreshAppsCallback c : cbs) if (c != null) c.onResult(new ArrayList<>(out), changed);
        });
      });
    }, "lc-applist-baseline").start();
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

  /** 按含真实版本号的列表计算缓存目录批量获取真实应用图标（缓存命中零 ADB，缺失才批量拉取；回调在主线程）。 */
  public static void fetchIconsForItems(Device device, List<AppItem> items, IconsCallback cb) {
    if (device == null || cb == null) return;
    if (items == null || items.isEmpty()) { AppData.uiHandler.post(() -> cb.onResult(new HashMap<>())); return; }
    File cacheDir = iconCacheDir(AppData.applicationContext, device, items);
    List<String> pkgs = new ArrayList<>();
    for (AppItem a : items) if (a != null && a.pkg != null && !pkgs.contains(a.pkg)) pkgs.add(a.pkg);
    fetchIcons(device, pkgs, cacheDir, cb);
  }

  private static final Map<String, Long> LAST_ICON_PREFETCH_MS = new java.util.concurrent.ConcurrentHashMap<>();

  /** 缺真实图标时后台限频（60s/设备+包）批量预取进 ICONS_MEM 与本地缓存，供主页「正在投屏」卡片等无感刷新。 */
  public static void prefetchMissingIcon(Device device, String pkg) {
    if (device == null || pkg == null || pkg.isEmpty() || AppData.applicationContext == null) return;
    String memKey = device.getOriginUuid() + "|" + pkg;
    Bitmap have = ICONS_MEM.get(memKey);
    if (have != null && !have.isRecycled()) return;
    long now = System.currentTimeMillis();
    synchronized (LAST_ICON_PREFETCH_MS) {
      Long last = LAST_ICON_PREFETCH_MS.get(memKey);
      if (last != null && now - last < 60000L) return;
      LAST_ICON_PREFETCH_MS.put(memKey, now);
    }
    List<AppItem> all = APPS_MEM.get(device.getOriginUuid());
    if (all == null || all.isEmpty()) all = parseSavedApps(appListPrefs().getString("list_" + device.getOriginUuid(), ""));
    List<String> pkgs = new ArrayList<>();
    for (AppItem a : all) if (a != null && a.pkg != null && !pkgs.contains(a.pkg)) pkgs.add(a.pkg);
    if (!pkgs.contains(pkg)) pkgs.add(pkg);
    File cacheDir = all != null && !all.isEmpty()
      ? iconCacheDir(AppData.applicationContext, device, all)
      : new File(AppData.applicationContext.getDir("remote_app_icons", android.content.Context.MODE_PRIVATE), "misc_" + Integer.toHexString(device.getOriginUuid().hashCode()));
    fetchIcons(device, pkgs, cacheDir, icons -> { });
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
      android.util.Log.i("Easycontrol_launcher", "listTasks vd=" + displayId + " count=" + result.size());
      AppData.uiHandler.post(() -> cb.onResult(result));
    }, "lc-launcher-tasks").start();
  }

  /** 同步拉取所有非 0 扩展屏上的应用包名（与多任务 listVdTasks 共用同一服务端解析器，结果完全一致）。 */
  public static java.util.Map<Integer, List<String>> listAllVdTasksSync(Device device) {
    java.util.Map<Integer, List<String>> map = new java.util.HashMap<>();
    if (device == null) return map;
    try {
      Adb adb = openFreshAdb(device);
      try {
        ensureHelperJar(adb);
        String resFile = "/data/local/tmp/lc_tasks_all_" + System.currentTimeMillis() + ".txt";
        adb.runAdbCmd("rm -f " + resFile);
        adb.runAdbCmd("app_process -Djava.class.path=" + pushedJarPath + " / " + HELPER_CLASS + " tasks_all " + resFile);
        String out = adb.runAdbCmdUtf8("cat " + resFile + " 2>/dev/null");
        adb.runAdbCmd("rm -f " + resFile);
        if (out != null) {
          for (String raw : out.split("\\r?\\n")) {
            String line = raw.trim();
            if (!line.startsWith("TASK|")) continue;
            String[] parts = line.split("\\|");
            if (parts.length < 4) continue;
            int disp = Integer.parseInt(parts[1].trim());
            String pkg = parts[3].trim();
            if (disp <= 0 || pkg.isEmpty()) continue;
            List<String> lst = map.get(disp);
            if (lst == null) { lst = new ArrayList<>(); map.put(disp, lst); }
            if (!lst.contains(pkg)) lst.add(pkg);
          }
        }
      } finally {
        try { adb.close(); } catch (Exception ignored) {}
      }
    } catch (Throwable ignored) {}
    return map;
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
