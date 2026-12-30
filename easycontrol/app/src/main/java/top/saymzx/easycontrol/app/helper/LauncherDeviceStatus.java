package top.saymzx.easycontrol.app.helper;

import android.content.Context;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/**
 * 桌面投屏主页顶部目标设备状态（WiFi/流量、电量充电、亮屏熄屏、可用存储）。
 * 单条设备本地过滤 shell 一次取齐，独立 ADB 通道后台线程拉取，带内存缓存秒显。
 */
public final class LauncherDeviceStatus {
  public static final class Status {
    public int netType; // 0=WiFi 1=移动流量 2=以太网/其它 3=未联网
    public String netDetail; // 如 4G / 5G / SSID 简述
    public int batteryPct = -1;
    public boolean charging;
    public boolean fullOnPlug;
    public boolean awake;
    public String freeStorageText = "";
  }

  public interface Callback { void onStatus(Status s); }

  private static final Map<String, Status> CACHE = new ConcurrentHashMap<>();
  private static final Map<String, Long> INFLIGHT_AT = new ConcurrentHashMap<>();
  private static final long INFLIGHT_STALE_MS = 15000L;

  private LauncherDeviceStatus() {}

  public static Status getCached(String originUuid) {
    return originUuid != null ? CACHE.get(originUuid) : null;
  }

  public static void fetch(Device device, Callback cb) {
    if (device == null || cb == null) return;
    final String key = device.getOriginUuid();
    final long stamp = System.currentTimeMillis();
    Long prev = INFLIGHT_AT.get(key);
    if (prev != null && stamp - prev < INFLIGHT_STALE_MS) return; // 15s 内已有请求在跑则跳过，过期旧请求视为挂死自动放行新请求
    INFLIGHT_AT.put(key, stamp);
    new Thread(() -> {
      Status st = null;
      Adb adb = null;
      try {
        adb = AdbTools.newAdb(device);
        String cmd = "echo __N__; dumpsys connectivity | grep -m 1 'NetworkAgentInfo{'; getprop gsm.network.type; "
          + "echo __B__; dumpsys battery | tail -n 14; "
          + "echo __P__; dumpsys power | grep -m 1 'mWakefulness='; "
          + "echo __D__; df -k /data | tail -n 1";
        String out = adb.runAdbCmd(cmd);
        if (out != null) {
          st = parse(out);
        }
      } catch (Throwable ignored) {
      } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) {}
      }
      if (Long.valueOf(stamp).equals(INFLIGHT_AT.get(key))) INFLIGHT_AT.remove(key);
      if (st != null) CACHE.put(key, st);
      final Status res = st;
      if (res != null) android.util.Log.i("Easycontrol_launcher", "device status fetched ok battery=" + res.batteryPct + " awake=" + res.awake);
      AppData.uiHandler.post(() -> { if (res != null) cb.onStatus(res); });
    }, "lc-dev-status").start();
  }

  private static Status parse(String out) {
    Status s = new Status();
    String nPart = section(out, "__N__", "__B__");
    String bPart = section(out, "__B__", "__P__");
    String pPart = section(out, "__P__", "__D__");
    String dPart = section(out, "__D__", null);

    // 网络：首条默认 NetworkAgentInfo 的 ni{...} 或 Transports 判断
    s.netType = 3;
    String gsm = "";
    for (String raw : nPart.split("\\r?\\n")) {
      String line = raw.trim();
      if (line.startsWith("NetworkAgentInfo{")) {
        String low = line;
        if (low.contains("ni{WIFI ") || low.contains("Transports: WIFI")) {
          s.netType = 0;
        } else if (low.contains("ni{MOBILE") || low.contains("Transports: CELLULAR")) {
          s.netType = 1;
        } else if (low.contains("ni{ETHERNET") || low.contains("Transports: ETHERNET")) {
          s.netType = 2;
        } else if (low.contains("DISCONNECTED")) {
          s.netType = 3;
        } else {
          s.netType = 0; // 其它已连接默认网络
        }
      } else if (gsm.isEmpty() && line.matches("[A-Z0-9_,\\-]+") && !line.contains(" ")) {
        gsm = line; // getprop gsm.network.type 输出如 LTE,LTE / NR_SA,LTE
      }
    }
    if (s.netType == 1) {
      String g = gsm.toUpperCase(Locale.ROOT);
      if (g.contains("NR") || g.contains("5G")) s.netDetail = "5G";
      else if (g.contains("LTE")) s.netDetail = "4G";
      else if (g.contains("WCDMA") || g.contains("UMTS") || g.contains("HSPA")) s.netDetail = "3G";
      else s.netDetail = "";
    } else s.netDetail = "";

    // 电池
    Integer level = null, scale = null;
    boolean ac = false, usb = false, wl = false;
    int status = -1;
    for (String raw : bPart.split("\\r?\\n")) {
      String line = raw.trim();
      if (line.startsWith("level:")) level = parseIntAfter(line);
      else if (line.startsWith("scale:")) scale = parseIntAfter(line);
      else if (line.startsWith("status:")) status = parseIntAfter(line);
      else if (line.startsWith("AC powered:")) ac = line.contains("true");
      else if (line.startsWith("USB powered:")) usb = line.contains("true");
      else if (line.startsWith("Wireless powered:")) wl = line.contains("true");
    }
    if (level != null) {
      int sc = (scale != null && scale > 0) ? scale : 100;
      s.batteryPct = Math.max(0, Math.min(100, Math.round(level * 100f / sc)));
    }
    boolean plugged = ac || usb || wl || status == 2;
    s.fullOnPlug = plugged && s.batteryPct >= 100;
    s.charging = status == 2 || (plugged && s.batteryPct >= 0 && s.batteryPct < 100);

    s.awake = pPart.contains("mWakefulness=Awake");

    // 存储：df 输出找到带 % 的列，前一列即 Available KB
    String lastLine = "";
    for (String raw : dPart.split("\\r?\\n")) if (!raw.trim().isEmpty()) lastLine = raw.trim();
    String[] cols = lastLine.split("\\s+");
    for (int i = 1; i < cols.length; i++) {
      if (cols[i].contains("%")) {
        try {
          long availKb = Long.parseLong(cols[i - 1]);
          if (availKb >= 1048576L) s.freeStorageText = String.format(Locale.ROOT, "%.0f GB", availKb / 1048576f);
          else s.freeStorageText = Math.max(1, Math.round(availKb / 1024f)) + " MB";
        } catch (Exception ignored) {}
        break;
      }
    }
    return s;
  }

  private static String section(String all, String from, String to) {
    int a = all.indexOf(from);
    if (a < 0) return "";
    a += from.length();
    int b = to != null ? all.indexOf(to, a) : -1;
    return b >= 0 ? all.substring(a, b) : all.substring(a);
  }

  private static int parseIntAfter(String line) {
    try {
      Matcher m = Pattern.compile("-?\\d+").matcher(line.substring(line.indexOf(':') + 1));
      return m.find() ? Integer.parseInt(m.group()) : -1;
    } catch (Exception e) {
      return -1;
    }
  }

  public static String networkLabel(Context ctx, Status s) {
    if (s.netType == 0) return ctx.getString(R.string.ui_dev_st_wifi);
    if (s.netType == 1) {
      return s.netDetail != null && !s.netDetail.isEmpty()
        ? ctx.getString(R.string.ui_dev_st_mobile_fmt, s.netDetail)
        : ctx.getString(R.string.ui_dev_st_data_only);
    }
    return ctx.getString(R.string.ui_dev_st_offline);
  }

  public static String batteryLabel(Context ctx, Status s) {
    if (s.batteryPct < 0) return "";
    if (s.fullOnPlug) return ctx.getString(R.string.ui_dev_st_full_fmt, s.batteryPct);
    if (s.charging) return ctx.getString(R.string.ui_dev_st_charge_fmt, s.batteryPct);
    return ctx.getString(R.string.ui_dev_st_bat_fmt, s.batteryPct);
  }
}
