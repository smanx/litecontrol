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
    public float batteryPowerW = -1f; // 电池侧功率幅值（瓦），<=0 表示未获取到或为 0（界面隐藏不显示 0）
    public int cpuUsagePct = -1; // 目标设备 CPU 总占用率（0~100），-1 表示未获取到（界面隐藏不显示）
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
    fetch(device, null, cb);
  }

  /** reuseAdb：可传入会话已有 ADB 连接做轻量查询（不新建连接、也不由本方法关闭）。 */
  public static void fetch(Device device, Adb reuseAdb, Callback cb) {
    if (device == null || cb == null) return;
    final String key = device.getOriginUuid();
    final long stamp = System.currentTimeMillis();
    Long prev = INFLIGHT_AT.get(key);
    if (prev != null && stamp - prev < INFLIGHT_STALE_MS) return; // 15s 内已有请求在跑则跳过，过期旧请求视为挂死自动放行新请求
    INFLIGHT_AT.put(key, stamp);
    new Thread(() -> {
      Status st = null;
      Adb adb = null;
      boolean ownAdb = false;
      try {
        if (reuseAdb != null && !reuseAdb.isClosed()) {
          adb = reuseAdb;
        } else {
          adb = AdbTools.newAdb(device);
          ownAdb = true;
        }
        // 用轻量的 dumpsys display（主屏 Display State）替代昂贵的 SurfaceFlinger dump：
        // ColorOS 熄背光后 mWakefulness 可能仍 Awake，Display State=ON/OFF 同样可靠且开销小得多
        String cmd = "echo __B__; dumpsys battery | grep -E 'level:|scale:|status:|voltage:|AC powered:|USB powered:|Wireless powered:|Battery current'; "
          + "echo __I__; service call batteryproperties 1 i32 2 2>/dev/null; cat /sys/class/power_supply/battery/current_now 2>/dev/null; "
          + "echo __I3__; service call batteryproperties 3 i32 2 2>/dev/null; "
          + "echo __P__; dumpsys power | grep -m 1 'mWakefulness='; "
          + "echo __D__; dumpsys display | grep -m 1 'Display State='; "
          + "echo __S__; dumpsys SurfaceFlinger | grep -m 1 -E 'powerMode='; "
          + "echo __C__; top -n 1 2>/dev/null | grep -m1 -E '%cpu|CPU:'";
        String out = adb.runAdbCmd(cmd);
        if (out != null) {
          st = parse(out);
        }
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
        if (ownAdb && adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      if (Long.valueOf(stamp).equals(INFLIGHT_AT.get(key))) INFLIGHT_AT.remove(key);
      if (st != null) CACHE.put(key, st);
      final Status res = st;
      if (res != null) top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "device status fetched ok battery=" + res.batteryPct + " awake=" + res.awake + " pw=" + res.batteryPowerW + " cpu=" + res.cpuUsagePct);
      AppData.uiHandler.post(() -> { if (res != null) cb.onStatus(res); });
    }, "lc-dev-status").start();
  }

  static Status parse(String out) {
    Status s = new Status();
    String bPart = section(out, "__B__", "__I__");
    String iPart = section(out, "__I__", "__I3__");
    String i3Part = section(out, "__I3__", "__P__");
    String pPart = section(out, "__P__", "__D__");
    String dPart = section(out, "__D__", "__S__");
    String sPart = section(out, "__S__", "__C__");
    String cPart = section(out, "__C__", null);

    // 电池
    Integer level = null, scale = null, voltageMv = null, oplusCurrentMa = null;
    boolean ac = false, usb = false, wl = false;
    int status = -1;
    for (String raw : bPart.split("\\r?\\n")) {
      String line = raw.trim();
      if (line.startsWith("level:")) level = parseIntAfter(line);
      else if (line.startsWith("scale:")) scale = parseIntAfter(line);
      else if (line.startsWith("status:")) status = parseIntAfter(line);
      else if (line.startsWith("voltage:")) voltageMv = parseIntAfter(line);
      else if (line.startsWith("Battery current")) {
        java.util.regex.Matcher m = Pattern.compile("(-?\\d+)\\s*$").matcher(line);
        if (m.find()) {
          try {
            int ma = Integer.parseInt(m.group(1));
            if (Math.abs(ma) <= 20000) oplusCurrentMa = ma;
          } catch (NumberFormatException ignored) { }
        }
      }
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

    // 电池充放电功率 = 电压(V) × 电流(A)。电流优先走系统 binder BatteryPropertiesRegistrar（绕过 ColorOS 等对 sysfs 的权限限制），
    // 不支持时回退 sysfs current_now / OPLUS Battery current。功率方向由充电状态判定，取电流绝对值避免厂商正负号约定差异。
    Long rawCurrent = parseCurrentNowRaw(iPart);
    if (rawCurrent == null || rawCurrent == 0L) {
      // 部分 EMUI 8/9（如荣耀 Note8、nova2s）交易码 1 返回 NULL/0，交易码 3 可返回 mA 电流
      Long tx3Current = parseCurrentNowRaw(i3Part);
      if (tx3Current != null && tx3Current != 0L) rawCurrent = tx3Current;
    }
    Long currentUa = null;
    if (rawCurrent != null) currentUa = normalizeCurrentUa(rawCurrent, oplusCurrentMa);
    else if (oplusCurrentMa != null) currentUa = oplusCurrentMa * 1000L;
    if (currentUa != null) {
      int vmv = (voltageMv != null && voltageMv >= 2400 && voltageMv <= 10500) ? voltageMv : 3850; // 异常电压值用锂电标称 3.85V 兜底
      double w = Math.abs(currentUa) * (double) vmv / 1e9;
      if (w >= 0.05 && w < 300) s.batteryPowerW = (float) w; // 只有非零且不为微小噪声的有效读数才显示
    }

    // 物理背光亮灭：熄背光走 SurfaceControl.setDisplayPowerMode 时 EMUI 的 mWakefulness/Display State 仍为 Awake/ON，
    // 真实面板开关只在 SurfaceFlinger powerMode（EMUI 为 2/0，ColorOS 为 On/Off）里体现，需一并纳入判断。
    boolean baseAwake;
    if (dPart.contains("Display State=") && (dPart.contains("Display State=ON") || dPart.contains("Display State=OFF"))) {
      baseAwake = dPart.contains("Display State=ON");
    } else {
      baseAwake = pPart.contains("mWakefulness=Awake");
    }
    Boolean panelOn = parseSfPanelPower(sPart);
    s.awake = panelOn != null ? (panelOn && baseAwake) : baseAwake;
    s.cpuUsagePct = parseCpuUsagePct(cPart);
    return s;
  }

  /** 解析 SurfaceFlinger 的 powerMode 字段：2/On 为亮，0/Off 为灭，未匹配返回 null。 */
  static Boolean parseSfPanelPower(String sPart) {
    if (sPart == null) return null;
    Matcher m = Pattern.compile("powerMode=(\\w+)").matcher(sPart);
    if (!m.find()) return null;
    String v = m.group(1);
    if ("2".equals(v) || "On".equalsIgnoreCase(v)) return Boolean.TRUE;
    if ("0".equals(v) || "Off".equalsIgnoreCase(v)) return Boolean.FALSE;
    return null;
  }

  /** 解析 top -n 1 的汇总行：新 toybox 输出「800%cpu ... 589%idle」，旧版输出「CPU: ... 80% idle」。 */
  static int parseCpuUsagePct(String cPart) {
    if (cPart == null || cPart.trim().isEmpty()) return -1;
    for (String raw : cPart.split("\\r?\\n")) {
      String line = raw.trim();
      if (line.isEmpty()) continue;
      Matcher m = Pattern.compile("(\\d+)%cpu.*?(\\d+(?:\\.\\d+)?)%idle").matcher(line);
      if (m.find()) {
        try {
          double total = Double.parseDouble(m.group(1));
          double idle = Double.parseDouble(m.group(2));
          if (total > 0 && idle >= 0 && idle <= total) {
            return (int) Math.max(0, Math.min(100, Math.round((total - idle) * 100.0 / total)));
          }
        } catch (NumberFormatException ignored) { }
      }
      if (line.startsWith("CPU:")) {
        Matcher m2 = Pattern.compile("(\\d+(?:\\.\\d+)?)%\\s*idle").matcher(line);
        if (m2.find()) {
          try {
            double idle = Double.parseDouble(m2.group(1));
            if (idle >= 0 && idle <= 100) return (int) Math.round(100.0 - idle);
          } catch (NumberFormatException ignored) { }
        }
      }
    }
    return -1;
  }

  /**
   * 解析 __I__ 段电流（µA）：
   * 1) service call batteryproperties 1 i32 2（getProperty(BATTERY_PROPERTY_CURRENT_NOW)）返回的 Parcel hex；
   * 2) 段内直接 cat /sys/class/power_supply/battery/current_now 输出的纯整数行。
   * 系统服务不支持该属性时返回 Long.MIN_VALUE，视为无效并回退。
   */
  /**
   * 归一化 binder / sysfs 原始电流为 µA：
   * 部分内核 fuel gauge（如 ColorOS 的 current_now）sysfs 单位是 mA，Health HAL 原样透传导致返回 133、173 这类 mA 值；
   * 标准内核返回 µA（几十万级）。有 OPLUS Battery current(mA) 时按数量级接近程度判别，否则非零原值 <20000 判定为 mA。
   */
  static long normalizeCurrentUa(long raw, Integer oplusMa) {
    long absRaw = Math.abs(raw);
    if (absRaw == 0) return 0L;
    if (oplusMa != null && oplusMa != 0) {
      double om = Math.abs(oplusMa);
      double logDiffIfMa = Math.abs(Math.log(absRaw / om));
      double logDiffIfUa = Math.abs(Math.log((absRaw / 1000.0) / om));
      return logDiffIfMa <= logDiffIfUa ? raw * 1000L : raw;
    }
    return absRaw < 20000L ? raw * 1000L : raw;
  }

  static Long parseCurrentNowRaw(String iPart) {
    if (iPart == null || iPart.trim().isEmpty()) return null;
    java.util.List<Integer> words = new java.util.ArrayList<>();
    for (String raw : iPart.split("\\r?\\n")) {
      String line = raw.trim();
      if (line.startsWith("0x")) {
        int colon = line.indexOf(':');
        if (colon < 0) continue;
        String rest = line.substring(colon + 1);
        int q = rest.indexOf('\'');
        if (q >= 0) rest = rest.substring(0, q); // 去掉 service call 右侧 ASCII 预览列
        for (String tok : rest.trim().split("\\s+")) {
          if (tok.matches("[0-9a-fA-F]{8}")) words.add((int) Long.parseLong(tok, 16));
        }
      }
    }
    // 实测 Android 13 service call 返回固定 20 字节 Parcel：word0=异常码(0)，mLong 固定在 word3(低32位)、word4(高32位)
    // （已用 Charge counter 858000µAh 在 word3、CAPACITY 100 在 word3 交叉验证；不要按第一个 1 标记搜索，word1 也可能为 1）
    if (words.size() >= 5 && words.get(0) == 0) {
      long v = (words.get(3) & 0xffffffffL) | ((long) words.get(4) << 32);
      if (v != Long.MIN_VALUE && Math.abs(v) <= 50000000L) return v; // 不支持时 Long.MIN_VALUE，超范围亦视为无效
    } else if (words.size() == 4 && words.get(0) == 0 && words.get(1) == 1) {
      long v = (words.get(2) & 0xffffffffL) | ((long) words.get(3) << 32);
      if (v != Long.MIN_VALUE && Math.abs(v) <= 50000000L) return v;
    }
    for (String raw : iPart.split("\\r?\\n")) {
      String line = raw.trim();
      if (line.matches("-?\\d+")) {
        try {
          long v = Long.parseLong(line);
          if (Math.abs(v) <= 50000000L) return v;
        } catch (NumberFormatException ignored) { }
      }
    }
    return null;
  }

  private static String section(String all, String from, String to) {
    int a = all.indexOf(from);
    if (a < 0) return "";
    a += from.length();
    int b = to != null ? all.indexOf(to, a) : -1;
    return b >= 0 ? all.substring(a, b) : all.substring(a);
  }

  private static final Pattern INT_PATTERN = Pattern.compile("-?\\d+");

  private static int parseIntAfter(String line) {
    try {
      Matcher m = INT_PATTERN.matcher(line.substring(line.indexOf(':') + 1));
      return m.find() ? Integer.parseInt(m.group()) : -1;
    } catch (Exception e) {
      return -1;
    }
  }

  public static String batteryLabel(Context ctx, Status s) {
    String base = s.batteryPct < 0 ? "" : (s.fullOnPlug
      ? ctx.getString(R.string.ui_dev_st_full_fmt, s.batteryPct)
      : (s.charging ? ctx.getString(R.string.ui_dev_st_charge_fmt, s.batteryPct) : ctx.getString(R.string.ui_dev_st_bat_fmt, s.batteryPct)));
    if (s.batteryPowerW > 0f) {
      String num = s.batteryPowerW < 100f ? String.format(java.util.Locale.US, "%.1f", s.batteryPowerW) : String.format(java.util.Locale.US, "%.0f", s.batteryPowerW);
      String pw = ctx.getString((s.charging || s.fullOnPlug) ? R.string.ui_dev_st_power_charge_fmt : R.string.ui_dev_st_power_dis_fmt, num);
      return base.isEmpty() ? pw : base + "，" + pw;
    }
    return base;
  }
}
