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
 * 桌面投屏主页顶部目标设备状态（电量充电、物理亮屏熄屏）；不轮询 WiFi/网络状态。
 * 单条设备本地过滤 shell 一次取齐，独立 ADB 通道后台线程拉取，带内存缓存秒显。
 */
public final class LauncherDeviceStatus {
  public static final class Status {
    public int netType = -1; // 状态轮询不再获取网络（-1=未知），完整信息弹框按需单独查询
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
        String cmd = "echo __B__; dumpsys battery | tail -n 14; "
          + "echo __P__; dumpsys power | grep -m 1 'mWakefulness='; "
          + "echo __S__; dumpsys SurfaceFlinger | grep -A4 'internal, primary' | grep -m 1 powerMode";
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
    String bPart = section(out, "__B__", "__P__");
    String pPart = section(out, "__P__", "__S__");
    String sPart = section(out, "__S__", null);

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

    // 物理背光亮灭以 SurfaceFlinger 主屏 powerMode 为准（ColorOS 熄背光后 mWakefulness 可能仍 Awake）
    s.awake = sPart.contains("powerMode=") ? sPart.contains("powerMode=On") : pPart.contains("mWakefulness=Awake");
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
