package top.saymzx.easycontrol.app.helper;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/**
 * 投屏方式选择相关的按设备隔离存储：APP 收藏、最近运行、APP 独立配置。
 * - 收藏/最近/配置均以设备 uuid 为维度隔离。
 * - APP 配置复用 DbHelper 的 Device<->JSON 序列化，存完整设备配置。
 */
public final class AppStore {
  private static final String PREF = "app_store";
  private static SharedPreferences sp() {
    return AppData.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE);
  }

  // ===== 收藏 =====
  public static Set<String> getFavorites(String uuid) {
    LinkedHashSet<String> set = new LinkedHashSet<>();
    try {
      String s = sp().getString("fav_" + uuid, "");
      JSONArray arr = new JSONArray(s);
      for (int i = 0; i < arr.length(); i++) set.add(arr.getString(i));
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return set;
  }

  public static void setFavorites(String uuid, Set<String> pkgs) {
    JSONArray arr = new JSONArray();
    for (String p : pkgs) arr.put(p);
    sp().edit().putString("fav_" + uuid, arr.toString()).apply();
  }

  public static void toggleFavorite(String uuid, String pkg) {
    Set<String> set = getFavorites(uuid);
    if (!set.add(pkg)) set.remove(pkg);
    setFavorites(uuid, set);
  }

  /** 设备列表备份导入时批量写入各设备收藏：overwrite=true 先清空全部设备收藏；否则仅覆盖传入设备的收藏。 */
  public static void applyImportedFavorites(java.util.Map<String, Set<String>> favorites, boolean overwrite) {
    SharedPreferences sp = sp();
    SharedPreferences.Editor ed = sp.edit();
    if (overwrite) {
      for (String key : sp.getAll().keySet()) {
        if (key != null && key.startsWith("fav_")) ed.remove(key);
      }
    }
    if (favorites != null) {
      for (java.util.Map.Entry<String, Set<String>> en : favorites.entrySet()) {
        String uuid = en.getKey();
        if (uuid == null || uuid.isEmpty()) continue;
        JSONArray arr = new JSONArray();
        Set<String> pkgs = en.getValue();
        if (pkgs != null) for (String p : pkgs) if (p != null && !p.isEmpty()) arr.put(p);
        ed.putString("fav_" + uuid, arr.toString());
      }
    }
    ed.apply();
  }

  // ===== 最近运行（按时间倒序，最多 20 条）=====
  public static final class RecentApp {
    public final String pkg;
    public final String name;
    public final long ts;
    public RecentApp(String pkg, String name, long ts) {
      this.pkg = pkg; this.name = name; this.ts = ts;
    }
  }

  public static List<RecentApp> getRecents(String uuid) {
    List<RecentApp> list = new ArrayList<>();
    try {
      JSONArray arr = new JSONArray(sp().getString("recent_" + uuid, "[]"));
      for (int i = 0; i < arr.length(); i++) {
        JSONObject o = arr.getJSONObject(i);
        list.add(new RecentApp(o.optString("pkg", ""), o.optString("name", ""), o.optLong("ts", 0)));
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return list;
  }

  public static void addRecent(String uuid, String pkg, String name) {
    List<RecentApp> list = getRecents(uuid);
    java.util.Iterator<RecentApp> it = list.iterator();
    while (it.hasNext()) if (it.next().pkg.equals(pkg)) it.remove(); // 去重，旧的移到最前
    list.add(0, new RecentApp(pkg, name, System.currentTimeMillis()));
    if (list.size() > 20) list = list.subList(0, 20);
    JSONArray arr = new JSONArray();
    for (RecentApp r : list) {
      JSONObject o = new JSONObject();
      try {
        o.put("pkg", r.pkg); o.put("name", r.name); o.put("ts", r.ts);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      arr.put(o);
    }
    sp().edit().putString("recent_" + uuid, arr.toString()).apply();
  }

  // ===== APP 独立配置（完整 Device 配置）=====
  private static String cfgKey(String uuid, String pkg) {
    return "cfg_" + uuid + "|" + pkg;
  }

  public static boolean hasConfig(String uuid, String pkg) {
    return sp().contains(cfgKey(uuid, pkg));
  }

  public static void saveConfig(String uuid, String pkg, Device device) {
    try {
      sp().edit().putString(cfgKey(uuid, pkg), DbHelper.deviceToJson(device).toString()).apply();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  // 把 APP 独立配置覆盖到目标设备（投屏相关的连接参数），供投屏入口统一复用
  public static void applyConfig(Device target, Device cfg) {
    if (cfg == null) return;
    target.maxFps = cfg.maxFps;
    target.maxVideoBit = cfg.maxVideoBit;
    target.maxSize = cfg.maxSize;
    target.setVideoCodec(cfg.getVideoCodec());
    target.videoDecodeMode = cfg.videoDecodeMode;
    target.ppi = cfg.ppi;
    target.customResolutionOnConnect = cfg.customResolutionOnConnect;
    target.customResolutionWidth = cfg.customResolutionWidth;
    target.customResolutionHeight = cfg.customResolutionHeight;
    target.isAudio = cfg.isAudio;
    target.listenClip = cfg.listenClip;
    target.wakeOnConnect = cfg.wakeOnConnect;
    target.lightOffOnConnect = cfg.lightOffOnConnect;
    target.showNavBarOnConnect = cfg.showNavBarOnConnect;
    target.changeToFullOnConnect = cfg.changeToFullOnConnect;
    target.followSystemRotation = cfg.followSystemRotation;
    target.keepWakeOnRunning = cfg.keepWakeOnRunning;
    target.changeResolutionOnRunning = cfg.changeResolutionOnRunning;
    target.dragResize = cfg.dragResize;
    target.smallToMiniOnRunning = cfg.smallToMiniOnRunning;
    target.fullToMiniOnRunning = cfg.fullToMiniOnRunning;
    target.miniTimeoutOnRunning = cfg.miniTimeoutOnRunning;
    target.lockOnClose = cfg.lockOnClose;
    target.screenOffOnClose = cfg.screenOffOnClose;
    target.lightOnClose = cfg.lightOnClose;
    target.reconnectOnClose = cfg.reconnectOnClose;
    target.wakeOnConnectAdb = cfg.wakeOnConnectAdb;
    target.sleepOnConnectAdb = cfg.sleepOnConnectAdb;
    target.lockOnConnectAdb = cfg.lockOnConnectAdb;
    target.unlockOnConnectAdb = cfg.unlockOnConnectAdb;
    target.connectOpDelay = cfg.connectOpDelay;
    target.wakeOnCloseAdb = cfg.wakeOnCloseAdb;
    target.sleepOnCloseAdb = cfg.sleepOnCloseAdb;
    target.lockOnCloseAdb = cfg.lockOnCloseAdb;
    target.unlockOnCloseAdb = cfg.unlockOnCloseAdb;
    target.closeDelay = cfg.closeDelay;
    target.launcherVdIdleMinutes = cfg.launcherVdIdleMinutes;
  }

  private AppStore() {}
}
