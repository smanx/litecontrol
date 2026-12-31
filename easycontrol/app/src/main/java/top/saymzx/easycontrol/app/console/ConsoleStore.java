package top.saymzx.easycontrol.app.console;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 画布预设持久化：SharedPreferences JSON，只存结构/比例/应用与设备绑定，不存临时 uid 或像素坐标。 */
public final class ConsoleStore {
  private static final String PREF = "lc_console_presets_v1";
  private static final String KEY = "presets";
  private static final String LAST_CANVAS_KEY = "last_exit_canvas";
  private static final String LAST_CANVAS_SCALE_KEY = "last_exit_scale";
  public static final int DEFAULT_SCALE_PCT = 100;

  private ConsoleStore() {}

  public static final class Preset {
    public String id;
    public String name;
    public long updatedAt;
    public ConsoleNode tree;
    public int scalePct = DEFAULT_SCALE_PCT;
  }

  private static SharedPreferences sp(Context c) {
    return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
  }

  public static List<Preset> list(Context c) {
    List<Preset> out = new ArrayList<>();
    try {
      JSONArray arr = new JSONArray(sp(c).getString(KEY, "[]"));
      for (int i = 0; i < arr.length(); i++) {
        JSONObject o = arr.optJSONObject(i);
        if (o == null) continue;
        Preset p = new Preset();
        p.id = o.optString("id", "");
        p.name = o.optString("name", "");
        p.updatedAt = o.optLong("updatedAt", 0L);
        p.scalePct = o.optInt("scalePct", DEFAULT_SCALE_PCT);
        JSONObject t = o.optJSONObject("tree");
        p.tree = t != null ? treeFromJson(t) : null;
        if (p.tree != null && !p.id.isEmpty()) out.add(p);
      }
    } catch (Throwable ignored) {
      top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored);
    }
    return out;
  }

  public static void saveAll(Context c, List<Preset> list) {
    JSONArray arr = new JSONArray();
    for (Preset p : list) {
      try {
        JSONObject o = new JSONObject();
        o.put("id", p.id);
        o.put("name", p.name);
        o.put("updatedAt", p.updatedAt);
        o.put("scalePct", p.scalePct);
        o.put("tree", treeToJson(p.tree));
        arr.put(o);
      } catch (Throwable ignored) {
        top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored);
      }
    }
    sp(c).edit().putString(KEY, arr.toString()).apply();
  }

  public static Preset find(Context c, String id) {
    if (id == null) return null;
    for (Preset p : list(c)) if (id.equals(p.id)) return p;
    return null;
  }

  /** id 非空且存在则覆盖更新；否则新建（同名自动追加序号）。返回最终保存的预设。 */
  public static Preset upsert(Context c, String id, String name, ConsoleNode tree, int scalePct) {
    List<Preset> list = list(c);
    Preset target = null;
    if (id != null) {
      for (Preset p : list) {
        if (id.equals(p.id)) {
          target = p;
          break;
        }
      }
    }
    long now = System.currentTimeMillis();
    if (target == null) {
      String unique = name;
      int k = 1;
      while (hasName(list, unique)) unique = name + " " + (++k);
      target = new Preset();
      target.id = "p-" + now;
      target.name = unique;
      target.updatedAt = now;
      target.tree = tree;
      target.scalePct = scalePct;
      list.add(0, target);
    } else {
      list.remove(target);
      target.name = name;
      target.updatedAt = now;
      target.tree = tree;
      target.scalePct = scalePct;
      list.add(0, target);
    }
    saveAll(c, list);
    return target;
  }

  private static boolean hasName(List<Preset> list, String name) {
    for (Preset p : list) if (name.equals(p.name)) return true;
    return false;
  }

  public static void rename(Context c, String id, String name) {
    List<Preset> list = list(c);
    for (Preset p : list) {
      if (id.equals(p.id)) {
        p.name = name;
        p.updatedAt = System.currentTimeMillis();
        break;
      }
    }
    saveAll(c, list);
  }

  public static void remove(Context c, String id) {
    List<Preset> list = list(c);
    for (int i = list.size() - 1; i >= 0; i--) {
      if (id.equals(list.get(i).id)) list.remove(i);
    }
    saveAll(c, list);
  }

  /** 深拷贝画布树结构（不含运行时 uid/sessionUuid/分辨率状态）。 */
  public static ConsoleNode copyTree(ConsoleNode n) {
    if (n == null) return null;
    try {
      return treeFromJson(treeToJson(n));
    } catch (Throwable ignored) {
      return null;
    }
  }

  /** 保存“上次退出工作画布”的布局与显示缩放比例，供下次进入控制台自动重建。 */
  public static void saveLastCanvas(Context c, ConsoleNode tree, int scalePct) {
    if (tree == null) {
      clearLastCanvas(c);
      return;
    }
    try {
      sp(c).edit()
        .putString(LAST_CANVAS_KEY, treeToJson(tree).toString())
        .putInt(LAST_CANVAS_SCALE_KEY, scalePct)
        .apply();
    } catch (Throwable ignored) {
      top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored);
    }
  }

  public static ConsoleNode loadLastCanvas(Context c) {
    try {
      String raw = sp(c).getString(LAST_CANVAS_KEY, null);
      if (raw == null || raw.isEmpty()) return null;
      return treeFromJson(new JSONObject(raw));
    } catch (Throwable ignored) {
      return null;
    }
  }

  public static int loadLastCanvasScale(Context c) {
    try {
      return sp(c).getInt(LAST_CANVAS_SCALE_KEY, DEFAULT_SCALE_PCT);
    } catch (Throwable ignored) {
      return DEFAULT_SCALE_PCT;
    }
  }

  public static void clearLastCanvas(Context c) {
    try {
      sp(c).edit().remove(LAST_CANVAS_KEY).remove(LAST_CANVAS_SCALE_KEY).apply();
    } catch (Throwable ignored) { }
  }

  public static JSONObject treeToJson(ConsoleNode n) throws org.json.JSONException {
    JSONObject o = new JSONObject();
    if (n == null) return o;
    if (n.isLeaf()) {
      o.put("t", "l");
      o.put("pkg", n.pkg == null ? "" : n.pkg);
      o.put("name", n.appName == null ? "" : n.appName);
      o.put("du", n.deviceUuid == null ? "" : n.deviceUuid);
      o.put("dn", n.deviceName == null ? "" : n.deviceName);
    } else {
      o.put("t", "s");
      o.put("dir", n.dir);
      o.put("r", (double) n.ratio);
      o.put("a", treeToJson(n.a));
      o.put("b", treeToJson(n.b));
    }
    return o;
  }

  public static ConsoleNode treeFromJson(JSONObject o) {
    if (o == null) return null;
    String t = o.optString("t", "");
    if ("l".equals(t)) {
      ConsoleNode n = new ConsoleNode();
      n.type = ConsoleNode.TYPE_LEAF;
      n.pkg = o.optString("pkg", "");
      n.appName = o.optString("name", n.pkg);
      n.deviceUuid = o.optString("du", "");
      n.deviceName = o.optString("dn", "");
      return n;
    }
    if ("s".equals(t)) {
      ConsoleNode n = new ConsoleNode();
      n.type = ConsoleNode.TYPE_SPLIT;
      n.dir = o.optInt("dir", 0);
      n.ratio = (float) o.optDouble("r", 0.5);
      n.a = treeFromJson(o.optJSONObject("a"));
      n.b = treeFromJson(o.optJSONObject("b"));
      if (n.a == null || n.b == null) return null;
      return n;
    }
    return null;
  }

  public static void collectLeaves(ConsoleNode n, List<ConsoleNode> out) {
    if (n == null) return;
    if (n.isLeaf()) {
      out.add(n);
      return;
    }
    collectLeaves(n.a, out);
    collectLeaves(n.b, out);
  }

  public static int countLeaves(ConsoleNode n) {
    List<ConsoleNode> tmp = new ArrayList<>();
    collectLeaves(n, tmp);
    return tmp.size();
  }
}
