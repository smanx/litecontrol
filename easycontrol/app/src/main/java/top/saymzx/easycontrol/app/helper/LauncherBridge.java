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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.buffer.BufferStream;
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
  // 每台设备各自一条常驻 helper 守护（按 originUuid 隔离），不再用全局静态 pushedJarPath（多设备时会误判已推送）
  private static final java.util.concurrent.ConcurrentHashMap<String, HelperDaemon> HELPER_DAEMONS =
    new java.util.concurrent.ConcurrentHashMap<>();
  private static final long HELPER_IDLE_TTL_MS = 120_000L;
  private static final java.util.concurrent.ScheduledExecutorService HELPER_REAPER =
    java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
      Thread t = new Thread(r, "lc-helper-reaper");
      t.setDaemon(true);
      return t;
    });
  static {
    HELPER_REAPER.scheduleAtFixedRate(() -> {
      long now = System.currentTimeMillis();
      try {
        for (Map.Entry<String, HelperDaemon> e : HELPER_DAEMONS.entrySet()) {
          if (e.getValue().closeIfIdle(now, HELPER_IDLE_TTL_MS)) HELPER_DAEMONS.remove(e.getKey(), e.getValue());
        }
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }, 60L, 60L, java.util.concurrent.TimeUnit.SECONDS);
  }
  private static byte[] helperJarBytes;
  private static int helperJarSize = -1;

  public static final class AppItem {
    public String pkg;
    public String name;
    public String ver;
    public AppItem(String pkg, String name, String ver) { this.pkg = pkg; this.name = name; this.ver = ver; }
  }

  public static final class TaskItem {
    public int taskId;
    public String pkg;
    public String activityClass = "";
    public String label = "";
    public TaskItem(int taskId, String pkg) { this(taskId, pkg, "", ""); }
    public TaskItem(int taskId, String pkg, String activityClass, String label) {
      this.taskId = taskId; this.pkg = pkg;
      this.activityClass = activityClass != null ? activityClass : "";
      this.label = label != null ? label : "";
    }
  }

  public interface AppsCallback { void onResult(List<AppItem> apps); }
  public interface IconsCallback { void onResult(Map<String, Bitmap> icons); }
  public interface TasksCallback { void onResult(List<TaskItem> tasks); }

  private LauncherBridge() {}

  private static final java.util.concurrent.ConcurrentHashMap<String, List<AppItem>> APPS_MEM =
    new java.util.concurrent.ConcurrentHashMap<>();
  // 图标内存缓存限容（LRU）：应用很多时避免 Bitmap 常驻导致内存持续增长
  private static final int ICON_MEM_MAX_KB = 12 * 1024;
  private static final android.util.LruCache<String, Bitmap> ICONS_MEM =
    new android.util.LruCache<String, Bitmap>(ICON_MEM_MAX_KB) {
      @Override protected int sizeOf(String key, Bitmap value) {
        return Math.max(1, value.getByteCount() / 1024);
      }
    };

  private static final java.util.concurrent.ConcurrentHashMap<String, Integer> SDK_MEM =
    new java.util.concurrent.ConcurrentHashMap<>();
  private static final java.util.concurrent.ConcurrentHashMap<String, Object> SDK_QUERY_LOCKS =
    new java.util.concurrent.ConcurrentHashMap<>();
  // 有界后台工作池（6 线程、守护线程）：替代散落在各处无上限的 new Thread(...)，防止多设备/多桌面并发时线程膨胀
  private static final java.util.concurrent.ExecutorService BRIDGE_EXECUTOR =
    java.util.concurrent.Executors.newFixedThreadPool(6, new java.util.concurrent.ThreadFactory() {
      private int seq = 0;
      @Override public synchronized Thread newThread(Runnable r) {
        Thread t = new Thread(r, "lc-bridge-worker-" + (++seq));
        t.setDaemon(true);
        return t;
      }
    });

  private static void runBg(String name, Runnable task) {
    BRIDGE_EXECUTOR.execute(task);
  }

  public interface SdkCallback { void onResult(int sdk); }

  public static Integer getCachedRemoteSdk(Device device) {
    if (device == null) return null;
    return SDK_MEM.get(device.getOriginUuid());
  }

  public static void queryRemoteSdk(Device device, SdkCallback cb) {
    if (device == null) { if (cb != null) cb.onResult(-1); return; }
    Integer hit = SDK_MEM.get(device.getOriginUuid());
    if (hit != null) { if (cb != null) AppData.uiHandler.post(() -> cb.onResult(hit)); return; }
    final String key = device.getOriginUuid();
    runBg("lc-query-remote-sdk", () -> {
      // 按设备单飞（per-key 锁 + 锁内二次查缓存）：并发查询同一设备 SDK 只建一次 ADB，不同设备互不阻塞
      Object kLock = SDK_QUERY_LOCKS.computeIfAbsent(key, k -> new Object());
      int sdk = -1;
      synchronized (kLock) {
        Integer cached = SDK_MEM.get(key);
        if (cached != null) {
          final int res = cached;
          AppData.uiHandler.post(() -> { if (cb != null) cb.onResult(res); });
          return;
        }
        Adb adb = null;
        try {
          adb = openFreshAdb(device);
          String s = adb.runAdbCmd("getprop ro.build.version.sdk");
          if (s != null) sdk = Integer.parseInt(s.trim());
        } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
          if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
        if (sdk > 0) SDK_MEM.put(key, sdk);
      }
      final int res = sdk;
      AppData.uiHandler.post(() -> { if (cb != null) cb.onResult(res); });
    });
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
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
    if (b != null) { ICONS_MEM.put(key, b); ICON_DISK_MISS.remove(key); return b; }
    ICON_DISK_MISS.add(key);
    return null;
  }

  private static void clearIconMissForOrigin(String originUuid) {
    if (originUuid == null) return;
    String prefix = originUuid + "|";
    for (java.util.Iterator<String> it = ICON_DISK_MISS.iterator(); it.hasNext(); ) {
      if (it.next().startsWith(prefix)) it.remove();
    }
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
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
      clearIconMissForOrigin(originUuid);
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
      runBg("lc-applist-parse", () -> {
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
      });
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
        runBg("lc-applist-cache-read", () -> {
          final List<AppItem> cached = parseSavedApps(savedRaw);
          AppData.uiHandler.post(() -> {
            if (!cached.isEmpty()) {
              cb.onResult(new ArrayList<>(cached));
              if (silentCb != null) refreshAppsFresh(device, silentCb);
            } else runSingleFreshLoad(device, cacheKey, cb);
          });
        });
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
    runBg("lc-applist-baseline", () -> {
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
    });
  }

  /** 计算当前版本应用集合对应的缓存目录：应用安装/卸载/版本变化时哈希变化自动失效旧图标。 */
  public static File iconCacheDir(Context ctx, Device device, List<AppItem> apps) {
    StringBuilder sb = new StringBuilder();
    for (AppItem a : apps) sb.append(a.pkg).append(':').append(a.ver).append(';');
    File base = ctx.getDir("remote_app_icons", Context.MODE_PRIVATE);
    File devDir = new File(base, "d_" + Integer.toHexString(device.getOriginUuid().hashCode()));
    return new File(devDir, "v_" + Integer.toHexString(sb.toString().hashCode()));
  }

  private static void deleteRecursive(File f) {
    if (f == null) return;
    File[] children = f.listFiles();
    if (children != null) for (File c : children) deleteRecursive(c);
    f.delete();
  }

  // 同设备目录下只保留当前版本对应的图标目录，清理历史版本遗留目录，避免磁盘持续膨胀
  private static void cleanupOldIconDirs(File currentDir) {
    try {
      File parent = currentDir.getParentFile();
      if (parent == null) return;
      File[] siblings = parent.listFiles();
      if (siblings == null) return;
      for (File f : siblings) {
        if (f.isDirectory() && !f.getName().equals(currentDir.getName())) deleteRecursive(f);
      }
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  public static void fetchIcons(Device device, List<String> pkgs, File cacheDir, IconsCallback cb) {
    runBg("lc-launcher-icons", () -> {
      Map<String, Bitmap> map = new HashMap<>();
      try {
        cacheDir.mkdirs();
        cleanupOldIconDirs(cacheDir);
        List<String> missing = new ArrayList<>();
        String memPrefix = device.getOriginUuid() + "|";
        for (String pkg : pkgs) {
          Bitmap memBmp = ICONS_MEM.get(memPrefix + pkg);
          if (memBmp != null && !memBmp.isRecycled()) { map.put(pkg, memBmp); continue; }
          File f = new File(cacheDir, pkg + ".png");
          if (f.exists() && f.length() > 0) {
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b != null) {
              map.put(pkg, b);
              ICONS_MEM.put(memPrefix + pkg, b);
              ICON_DISK_MISS.remove(memPrefix + pkg);
            } else missing.add(pkg);
          } else {
            ICON_DISK_MISS.add(memPrefix + pkg);
            missing.add(pkg);
          }
        }
        if (!missing.isEmpty()) {
          // 只导出缺失包（服务端按包过滤），不再为几个缺失图标导出全量图标
          List<String> lines = requestIcons(device, 96, missing);
          Set<String> want = new HashSet<>(missing);
          for (String raw : lines) {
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
                try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(png); }
                map.put(parts[1], bmp);
                ICONS_MEM.put(memPrefix + parts[1], bmp);
                ICON_DISK_MISS.remove(memPrefix + parts[1]);
              }
            } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          }
        }
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      final Map<String, Bitmap> result = map;
      AppData.uiHandler.post(() -> cb.onResult(result));
    });
  }

  /** 按含真实版本号的列表计算缓存目录批量获取真实应用图标（缓存命中零 ADB，缺失才批量拉取；回调在主线程）。 */
  public static void fetchIconsForItems(Device device, List<AppItem> items, IconsCallback cb) {
    if (device == null || cb == null) return;
    if (items == null || items.isEmpty()) { AppData.uiHandler.post(() -> cb.onResult(new HashMap<>())); return; }
    File cacheDir = iconCacheDir(AppData.applicationContext, device, items);
    java.util.LinkedHashSet<String> pkgs = new java.util.LinkedHashSet<>();
    for (AppItem a : items) if (a != null && a.pkg != null) pkgs.add(a.pkg);
    fetchIcons(device, new ArrayList<>(pkgs), cacheDir, cb);
  }

  private static final java.util.regex.Pattern NEW_DISPLAY_PATTERN =
    java.util.regex.Pattern.compile("New display:.*\\(id=(\\d+)\\)");
  public interface VdIdCallback { void onResult(int displayId); }

  /** 解析本会话新建的虚拟屏 displayId：取 scrcpy 日志中最后一条（最新）New display 行，避免误认领历史残留旧虚拟屏。 */
  public static void resolveNewestSessionVd(Device device, VdIdCallback cb) {
    runBg("lc-resolve-own-vd", () -> {
      int found = -1;
      try {
        Adb adb = openFreshAdb(device);
        try {
          String log = adb.runAdbCmd("logcat -d -v time -t 400 -s scrcpy");
          if (log != null) {
            java.util.regex.Matcher m = NEW_DISPLAY_PATTERN.matcher(log);
            while (m.find()) {
              try { found = Integer.parseInt(m.group(1)); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
            }
          }
        } finally {
          try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      final int res = found;
      AppData.uiHandler.post(() -> cb.onResult(res));
    });
  }

  public static void listVdTasks(Device device, int displayId, TasksCallback cb) {
    runBg("lc-launcher-tasks", () -> {
      List<TaskItem> list = new ArrayList<>();
      try {
        for (String raw : requestTasks(device, displayId)) {
          String line = raw.trim();
          if (!line.startsWith("TASK|")) continue;
          String[] parts = line.split("\\|");
          if (parts.length < 3) continue;
          int id = Integer.parseInt(parts[1].trim());
          String pkg = parts[2].trim();
          if (id > 0 && !pkg.isEmpty()) {
            String actCls = parts.length >= 4 ? parts[3].trim() : "";
            String lbl = parts.length >= 5 ? parts[4].trim() : "";
            list.add(new TaskItem(id, pkg, actCls, lbl));
          }
        }
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      final List<TaskItem> result = list;
      top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "listTasks vd=" + displayId + " count=" + result.size());
      AppData.uiHandler.post(() -> cb.onResult(result));
    });
  }

  /** 同步拉取所有非 0 扩展屏上的应用包名（与多任务 listVdTasks 共用同一服务端解析器，结果完全一致）。 */
  public static java.util.Map<Integer, List<String>> listAllVdTasksSync(Device device) {
    java.util.Map<Integer, List<String>> map = new java.util.HashMap<>();
    if (device == null) return map;
    try {
      for (String raw : requestTasksAll(device)) {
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
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return map;
  }

  public static final class VdTask {
    public final int displayId, taskId;
    public final String pkg;
    public VdTask(int displayId, int taskId, String pkg) {
      this.displayId = displayId; this.taskId = taskId; this.pkg = pkg;
    }
  }

  /** 同步拉取所有非 0 扩展屏上的真实应用任务（保留 taskId，含 [dispId, taskId, pkg]），已排除桌面/systemui。 */
  public static List<VdTask> listAllVdTaskListSync(Device device) {
    List<VdTask> list = new ArrayList<>();
    if (device == null) return list;
    try {
      for (String raw : requestTasksAll(device)) {
        String line = raw.trim();
        if (!line.startsWith("TASK|")) continue;
        String[] parts = line.split("\\|");
        if (parts.length < 4) continue;
        try {
          int disp = Integer.parseInt(parts[1].trim());
          int tid = Integer.parseInt(parts[2].trim());
          String pkg = parts[3].trim();
          if (disp > 0 && tid > 0 && !pkg.isEmpty()) list.add(new VdTask(disp, tid, pkg));
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return list;
  }

  /** 把指定任务 rootTask 显式移到主屏 display 0 并提前台显示（保留应用进程与任务状态），一次性 helper 调用完成。 */
  public static void moveTasksToMainDisplaySync(Device device, List<Integer> taskIds) throws Exception {
    if (device == null || taskIds == null || taskIds.isEmpty()) return;
    StringBuilder ids = new StringBuilder();
    for (Integer id : taskIds) {
      if (id == null || id <= 0) continue;
      if (ids.length() > 0) ids.append(' ');
      ids.append(id);
    }
    if (ids.length() == 0) return;
    List<String> out = runOneShot(device, "move_main", ids.toString());
    top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "moveTasksToMainDisplay count=" + taskIds.size() + " res=" + out);
  }

  /** tokens 元素格式 taskId:pkg（taskId=-1 时 helper 直接按包名 force-stop）。 */
  public static void removeTasks(Device device, List<String> tokens, Runnable onDone) {
    if (tokens == null || tokens.isEmpty()) {
      if (onDone != null) onDone.run();
      return;
    }
    runBg("lc-launcher-rm-tasks", () -> {
      try {
        StringBuilder args = new StringBuilder();
        for (String t : tokens) {
          if (t == null || !t.matches("-?\\d+:[a-zA-Z0-9._]+")) continue;
          if (args.length() > 0) args.append(' ');
          args.append(t);
        }
        if (args.length() > 0) {
          List<String> res = requestRemove(device, args.toString());
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "remove tokens=" + args.length() + " result=" + res.size());
        }
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      if (onDone != null) AppData.uiHandler.post(onDone);
    });
  }

  private static Adb openFreshAdb(Device device) throws Exception {
    return AdbTools.newAdb(device, AdbTools.CAST_ADB_MAX_DATA, AdbTools.CAST_TCP_BUFFER);
  }

  // ===== 远端 helper 调用（常驻 daemon 优先，失败回退单次命令） =====

  private static String helperJarPath() {
    return "/data/local/tmp/lc_launcher_helper_" + BuildConfig.VERSION_CODE + ".jar";
  }

  private static synchronized byte[] helperJarBytes() throws Exception {
    if (helperJarBytes == null) {
      try (java.io.InputStream in = AppData.applicationContext.getResources().openRawResource(R.raw.easycontrol_server);
           ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        helperJarBytes = bos.toByteArray();
        helperJarSize = helperJarBytes.length;
      }
    }
    return helperJarBytes;
  }

  // 远端 jar 存在且大小一致则直接复用，避免每次连接重复推送整包（按远端 stat 校验，不依赖进程内静态标记）
  // 供 scrcpy 启动器使用：路径带内容哈希，避免同版本号覆盖安装时误复用设备上旧 jar
  public static String ensureScrcpyLauncherOn(Adb adb) throws Exception {
    byte[] bytes = helperJarBytes();
    String path = "/data/local/tmp/lc_scrcpy_launcher_" + BuildConfig.VERSION_CODE + "_"
      + Integer.toHexString(java.util.Arrays.hashCode(bytes)) + ".jar";
    String rs = adb.runAdbCmd("stat -c %s " + path + " 2>/dev/null");
    if (rs != null && rs.trim().equals(String.valueOf(bytes.length))) return path;
    String tmp = path + ".tmp";
    adb.runAdbCmd("rm -f " + tmp);
    adb.pushFile(new java.io.ByteArrayInputStream(bytes), tmp, null);
    adb.runAdbCmd("mv -f " + tmp + " " + path);
    return path;
  }

  private static String ensureHelperJarOn(Adb adb) throws Exception {
    String path = helperJarPath();
    helperJarBytes();
    String rs = adb.runAdbCmd("stat -c %s " + path + " 2>/dev/null");
    if (rs != null && rs.trim().equals(String.valueOf(helperJarSize))) return path;
    String tmp = path + ".tmp";
    adb.runAdbCmd("rm -f " + tmp);
    adb.pushFile(new ByteArrayInputStream(helperJarBytes()), tmp, null);
    adb.runAdbCmd("mv -f " + tmp + " " + path);
    return path;
  }

  private static List<String> requestIcons(Device device, int size, List<String> pkgs) throws Exception {
    StringBuilder csv = new StringBuilder();
    for (String p : pkgs) { if (csv.length() > 0) csv.append(','); csv.append(p); }
    String args = String.valueOf(size) + (csv.length() > 0 ? " " + csv : "");
    try {
      return helperRequest(device, "icons " + args, 25000L);
    } catch (Exception e) {
      return runOneShot(device, "icons", args);
    }
  }

  private static List<String> requestTasks(Device device, int displayId) throws Exception {
    String args = String.valueOf(displayId);
    try {
      return helperRequest(device, "tasks " + args, 8000L);
    } catch (Exception e) {
      return runOneShot(device, "tasks", args);
    }
  }

  private static List<String> requestTasksAll(Device device) throws Exception {
    try {
      return helperRequest(device, "tasks_all", 8000L);
    } catch (Exception e) {
      return runOneShot(device, "tasks_all", "");
    }
  }

  private static List<String> requestRemove(Device device, String tokens) throws Exception {
    try {
      return helperRequest(device, "remove " + tokens, 8000L);
    } catch (Exception e) {
      return runOneShot(device, "remove", tokens);
    }
  }

  private static List<String> helperRequest(Device device, String cmd, long timeoutMs) throws Exception {
    String key = device.getOriginUuid();
    while (true) {
      HelperDaemon d = HELPER_DAEMONS.get(key);
      if (d == null) {
        d = new HelperDaemon(device);
        HelperDaemon prev = HELPER_DAEMONS.putIfAbsent(key, d);
        if (prev != null) d = prev;
      }
      try {
        return d.request(cmd, timeoutMs);
      } catch (DaemonRetiredException e) {
        // 刚好被空闲回收：剔除旧实例后重建
        HELPER_DAEMONS.remove(key, d);
      }
    }
  }

  private static final class DaemonRetiredException extends Exception {
  }

  // 兜底：daemon 不可用时仍用单条复合 shell 命令完成一次调用（冷启 JVM 一次，不再 4 次 shell 往返）
  private static List<String> runOneShot(Device device, String mode, String extraArgs) throws Exception {
    Adb adb = openFreshAdb(device);
    try {
      String jar = ensureHelperJarOn(adb);
      String resFile = "/data/local/tmp/lc_res_" + System.nanoTime() + ".txt";
      String argline = mode + " " + resFile + (extraArgs == null || extraArgs.isEmpty() ? "" : " " + extraArgs);
      String cmd = "rm -f " + resFile + "; app_process -Djava.class.path=" + jar + " / " + HELPER_CLASS
        + " " + argline + " >/dev/null 2>&1; cat " + resFile + " 2>/dev/null; rm -f " + resFile;
      String out = adb.runAdbCmdUtf8(cmd);
      List<String> lines = new ArrayList<>();
      if (out != null) {
        for (String raw : out.split("\\r?\\n")) {
          String s = raw.trim();
          if (!s.isEmpty()) lines.add(s);
        }
      }
      return lines;
    } finally {
      try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  // 每设备一条常驻 helper daemon：单次 app_process 启动后复用 JVM 与上下文，经 stdin/stdout 收发指令，
  // 消除每次冷启动 JVM 的 1 秒级开销；请求与响应在锁内串行，断线自动重连并重试一次。
  private static final class HelperDaemon {
    private static final int MAX_PENDING_BYTES = 512 * 1024;
    private final Device device;
    private final Object lock = new Object();
    private Adb adb;
    private BufferStream shell;
    private byte[] pendingBuf = new byte[4096];
    private int pendingLen = 0;
    private volatile long lastUsedAt = System.currentTimeMillis();
    private boolean retired = false;
    private final byte[] readBuf = new byte[8192];

    HelperDaemon(Device device) { this.device = device; }

    List<String> request(String cmd, long timeoutMs) throws Exception {
      synchronized (lock) {
        if (retired) throw new DaemonRetiredException();
        lastUsedAt = System.currentTimeMillis();
        try {
          try {
            ensureStarted();
            return exchange(cmd, timeoutMs);
          } catch (Exception first) {
            closeQuietly();
            ensureStarted();
            return exchange(cmd, timeoutMs);
          }
        } finally {
          lastUsedAt = System.currentTimeMillis();
        }
      }
    }

    // 空闲回收：只在没有请求占用时关闭连接，避免常驻 ADB 连接与远端 JVM 永久存活
    boolean closeIfIdle(long now, long ttlMs) {
      synchronized (lock) {
        if (retired) return true;
        if (now - lastUsedAt < ttlMs) return false;
        retired = true;
        closeQuietly();
        return true;
      }
    }

    private void ensureStarted() throws Exception {
      if (shell != null && !shell.isClosed() && adb != null && !adb.isClosed()) return;
      closeQuietly();
      Adb a = openFreshAdb(device);
      try {
        String jar = ensureHelperJarOn(a);
        String cmd = "CLASSPATH=" + jar + " exec app_process / " + HELPER_CLASS + " daemon";
        BufferStream sh = a.execShell(cmd);
        String hello = readLineFrom(sh, 12000L);
        if (!"READY".equals(hello)) throw new Exception("launcher helper daemon not ready: " + hello);
        adb = a;
        shell = sh;
      } catch (Exception e) {
        try { a.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        throw e;
      }
    }

    private List<String> exchange(String cmd, long timeoutMs) throws Exception {
      pendingLen = 0;
      shell.write(ByteBuffer.wrap((cmd + "\n").getBytes(StandardCharsets.UTF_8)));
      List<String> lines = new ArrayList<>();
      long deadline = System.currentTimeMillis() + timeoutMs;
      while (true) {
        String line = readLineFrom(shell, deadline - System.currentTimeMillis());
        if (line == null) throw new Exception("launcher helper timeout");
        if ("#END".equals(line)) break;
        if (line.startsWith("ERR|")) throw new Exception(line.substring(4));
        lines.add(line);
      }
      return lines;
    }

    private void appendPending(byte[] src, int len) throws Exception {
      if (pendingLen + len > MAX_PENDING_BYTES) throw new Exception("launcher helper line too long");
      int need = pendingLen + len;
      if (need > pendingBuf.length) {
        int cap = pendingBuf.length;
        while (cap < need) cap = Math.min(MAX_PENDING_BYTES, cap * 2);
        if (cap < need) cap = need;
        pendingBuf = java.util.Arrays.copyOf(pendingBuf, cap);
      }
      System.arraycopy(src, 0, pendingBuf, pendingLen, len);
      pendingLen = need;
    }

    // 直接从内部数组按行切分，避免每轮 toByteArray() 全量复制；保留跨次调用的半行数据
    private String readLineFrom(BufferStream sh, long timeoutMs) throws Exception {
      long deadline = System.currentTimeMillis() + timeoutMs;
      while (true) {
        for (int i = 0; i < pendingLen; i++) {
          if (pendingBuf[i] == '\n') {
            String line = new String(pendingBuf, 0, i, StandardCharsets.UTF_8).trim();
            int rest = pendingLen - i - 1;
            if (rest > 0) System.arraycopy(pendingBuf, i + 1, pendingBuf, 0, rest);
            pendingLen = rest;
            return line;
          }
        }
        if (System.currentTimeMillis() >= deadline) return null;
        if (sh.isClosed()) throw new Exception("launcher helper stream closed");
        int avail = sh.getSize();
        if (avail > 0) {
          int n = Math.min(avail, readBuf.length);
          sh.readInto(readBuf, 0, n);
          appendPending(readBuf, n);
        } else {
          Thread.sleep(2L);
        }
      }
    }

    private void closeQuietly() {
      BufferStream s = shell; Adb a = adb;
      shell = null; adb = null;
      if (s != null) try { s.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      if (a != null) try { a.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      pendingLen = 0;
    }
  }
}
