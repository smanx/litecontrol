package top.saymzx.easycontrol.app.client.view;

import android.app.Activity;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 桌面启动器「目标设备完整信息」底部弹窗控制器：
 * 从 RemoteLauncherActivity 抽取，自包含弹窗生命周期、UI 构建、单条 ADB 批量拉取与结果解析。
 */
final class LauncherDeviceInfoDialog {
  private final Activity activity;
  private final Device device;
  private UiBottomSheetDialog dialog;
  private final Map<String, TextView> valViews = new HashMap<>();
  private LinearLayout loadingRow;
  private TextView loadingText;
  private volatile boolean loading = false;
  private volatile int loadGeneration = 0;

  LauncherDeviceInfoDialog(Activity activity, Device device) {
    this.activity = activity;
    this.device = device;
  }

  private boolean isClosed() {
    return activity == null || activity.isFinishing()
      || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed());
  }

  public void dismiss() {
    loadGeneration++; // 作废在途回调，避免污染下次打开的新弹窗
    loading = false;
    UiBottomSheetDialog d = dialog;
    dialog = null;
    valViews.clear();
    loadingRow = null;
    loadingText = null;
    if (d != null) d.dismissImmediately();
  }

  // ===== 目标设备完整信息弹窗：点击状态图标打开，单条 ADB 命令批量拉取所有只读信息 =====
  public void show() {
    if (isClosed()) return;
    if (dialog != null && dialog.isShowing()) return;
    valViews.clear();
    top.saymzx.easycontrol.app.ui.UiBottomSheetDialog sheet =
      new top.saymzx.easycontrol.app.ui.UiBottomSheetDialog(activity, false)
        .setTitle(device != null ? device.name : activity.getString(R.string.ui_dinfo_title))
        .setSubtitle(activity.getString(R.string.ui_dinfo_title))
        .setCloseVisible(true);

    android.widget.ImageView refreshIv = new android.widget.ImageView(activity);
    refreshIv.setImageResource(R.drawable.ui_ic_refresh);
    refreshIv.setColorFilter(UiTheme.textSecondary(activity));
    refreshIv.setPadding(UiTheme.dp(activity, 8f), UiTheme.dp(activity, 8f), UiTheme.dp(activity, 8f), UiTheme.dp(activity, 8f));
    refreshIv.setBackground(UiTheme.rippleBorderless(UiTheme.color(activity, R.color.ui_ripple_neutral)));
    refreshIv.setContentDescription(activity.getString(R.string.ui_dinfo_refresh));
    refreshIv.setOnClickListener(v -> loadDeviceFullInfo());
    sheet.addHeaderAction(refreshIv);

    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);

    loadingRow = new LinearLayout(activity);
    loadingRow.setOrientation(LinearLayout.HORIZONTAL);
    loadingRow.setGravity(Gravity.CENTER_VERTICAL);
    loadingRow.setPadding(UiTheme.dp(activity, 4f), UiTheme.dp(activity, 2f), UiTheme.dp(activity, 4f), UiTheme.dp(activity, 8f));
    android.widget.ProgressBar pb = new android.widget.ProgressBar(activity);
    pb.setIndeterminate(true);
    pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(UiTheme.primary(activity)));
    LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(UiTheme.dp(activity, 18f), UiTheme.dp(activity, 18f));
    pbLp.setMarginEnd(UiTheme.dp(activity, 8f));
    loadingRow.addView(pb, pbLp);
    loadingText = new TextView(activity);
    loadingText.setTextSize(12f);
    loadingText.setTextColor(UiTheme.textSecondary(activity));
    loadingText.setText(R.string.ui_dinfo_loading);
    loadingRow.addView(loadingText);
    root.addView(loadingRow);

    // 先用当前已知状态/缓存预填电池/网络/屏幕，加载完成后补全所有详情
    top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.Status cached =
      top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device != null ? device.getOriginUuid() : null);

    LinearLayout sysCard = addInfoCard(root, activity.getString(R.string.ui_dinfo_sec_sys));
    addInfoRow(sysCard, "brand", activity.getString(R.string.ui_dinfo_l_brand));
    addInfoRow(sysCard, "code", activity.getString(R.string.ui_dinfo_l_code));
    addInfoRow(sysCard, "android", activity.getString(R.string.ui_dinfo_l_android));
    addInfoRow(sysCard, "patch", activity.getString(R.string.ui_dinfo_l_patch));
    addInfoRow(sysCard, "build", activity.getString(R.string.ui_dinfo_l_build));
    addInfoRow(sysCard, "cpu", activity.getString(R.string.ui_dinfo_l_cpu));
    addInfoRow(sysCard, "uptime", activity.getString(R.string.ui_dinfo_l_uptime));

    LinearLayout scrCard = addInfoCard(root, activity.getString(R.string.ui_dinfo_sec_screen));
    addInfoRow(scrCard, "scrstate", activity.getString(R.string.ui_dinfo_l_scrstate));
    addInfoRow(scrCard, "res", activity.getString(R.string.ui_dinfo_l_res));
    addInfoRow(scrCard, "dpi", activity.getString(R.string.ui_dinfo_l_dpi));
    addInfoRow(scrCard, "inch", activity.getString(R.string.ui_dinfo_l_inch));

    LinearLayout batCard = addInfoCard(root, activity.getString(R.string.ui_dinfo_sec_bat));
    addInfoRow(batCard, "batlevel", activity.getString(R.string.ui_dinfo_l_batlevel));
    addInfoRow(batCard, "batsrc", activity.getString(R.string.ui_dinfo_l_batsrc));
    addInfoRow(batCard, "bathealth", activity.getString(R.string.ui_dinfo_l_bathealth));
    addInfoRow(batCard, "batvt", activity.getString(R.string.ui_dinfo_l_batvt));
    addInfoRow(batCard, "battech", activity.getString(R.string.ui_dinfo_l_battech));
    if (cached != null) {
      setInfoVal("batlevel", activity.getString(R.string.ui_dinfo_l_batlevel), cached.batteryPct + "%" + (cached.charging ? " · " + activity.getString(R.string.ui_dinfo_v_charging) : (cached.fullOnPlug ? " · " + activity.getString(R.string.ui_dinfo_v_full) : "")));
      setInfoVal("scrstate", activity.getString(R.string.ui_dinfo_l_scrstate), activity.getString(cached.awake ? R.string.ui_dev_st_awake : R.string.ui_dev_st_asleep));
    }

    LinearLayout netCard = addInfoCard(root, activity.getString(R.string.ui_dinfo_sec_net));
    addInfoRow(netCard, "nettype", activity.getString(R.string.ui_dinfo_l_nettype));
    addInfoRow(netCard, "wifiinfo", activity.getString(R.string.ui_dinfo_l_wifiinfo));
    addInfoRow(netCard, "gsm", activity.getString(R.string.ui_dinfo_l_gsm));
    addInfoRow(netCard, "ipv4", activity.getString(R.string.ui_dinfo_l_ipv4));
    addInfoRow(netCard, "ipv6", activity.getString(R.string.ui_dinfo_l_ipv6));

    LinearLayout memCard = addInfoCard(root, activity.getString(R.string.ui_dinfo_sec_mem));
    addInfoRow(memCard, "ram", activity.getString(R.string.ui_dinfo_l_ram));
    addInfoRow(memCard, "storage", activity.getString(R.string.ui_dinfo_l_storage));
    top.saymzx.easycontrol.app.helper.LauncherMemStats.Snapshot ms = device != null
      ? top.saymzx.easycontrol.app.helper.LauncherMemStats.getCached(device.getOriginUuid()) : null;
    if (ms != null) {
      setInfoVal("ram", activity.getString(R.string.ui_dinfo_l_ram),
        String.format(java.util.Locale.ROOT, "%.1f / %.1f GB（可用 %.1f GB）",
          ms.usedKb / 1048576f, ms.totalKb / 1048576f, Math.max(0f, (ms.totalKb - ms.usedKb) / 1048576f)));
    }

    sheet.setScrollContent(root, 520f);
    sheet.setOnDismissListener(d -> {
      dialog = null;
      valViews.clear();
    });
    dialog = sheet;
    sheet.show();
    loadDeviceFullInfo();
  }

  private LinearLayout addInfoCard(LinearLayout parent, String title) {
    LinearLayout card = new LinearLayout(activity);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(UiTheme.dp(activity, 12f), UiTheme.dp(activity, 8f), UiTheme.dp(activity, 12f), UiTheme.dp(activity, 8f));
    card.setBackground(UiTheme.roundStroke(UiTheme.surface(activity), UiTheme.dp(activity, 14f),
      UiTheme.divider(activity), UiTheme.strokePx(activity, 1f)));
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    clp.setMargins(0, UiTheme.dp(activity, 4f), 0, UiTheme.dp(activity, 6f));
    parent.addView(card, clp);
    TextView t = new TextView(activity);
    t.setText(title);
    t.setTextSize(12f);
    t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    t.setTextColor(UiTheme.primaryText(activity));
    t.setPadding(0, 0, 0, UiTheme.dp(activity, 4f));
    card.addView(t);
    return card;
  }

  private void addInfoRow(LinearLayout card, String key, String label) {
    LinearLayout row = new LinearLayout(activity);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.TOP);
    row.setPadding(0, UiTheme.dp(activity, 4f), 0, UiTheme.dp(activity, 4f));
    TextView l = new TextView(activity);
    l.setText(label);
    l.setTextSize(12f);
    l.setTextColor(UiTheme.textSecondary(activity));
    l.setSingleLine(true);
    LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(UiTheme.dp(activity, 96f), ViewGroup.LayoutParams.WRAP_CONTENT);
    row.addView(l, llp);
    TextView v = new TextView(activity);
    v.setText("…");
    v.setTextSize(12f);
    v.setTextColor(UiTheme.text(activity));
    v.setGravity(Gravity.RIGHT);
    v.setLineSpacing(0f, 1.15f);
    row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    card.addView(row);
    valViews.put(key, v);
  }

  private void setInfoVal(String key, String label, String value) {
    TextView tv = valViews.get(key);
    if (tv != null) tv.setText(value == null || value.isEmpty() ? "—" : value);
  }

  private void loadDeviceFullInfo() {
    if (device == null || loading || isClosed()) return;
    loading = true;
    final int gen = ++loadGeneration;
    if (loadingRow != null) loadingRow.setVisibility(View.VISIBLE);
    if (loadingText != null) {
      loadingText.setText(R.string.ui_dinfo_loading);
      loadingText.setTextColor(UiTheme.textSecondary(activity));
    }
    final Device dev = device;
    new Thread(() -> {
      top.saymzx.easycontrol.app.adb.Adb adb = null;
      String out = null;
      try {
        adb = top.saymzx.easycontrol.app.client.tools.AdbTools.newAdb(dev);
        String cmd = "echo __GP__; getprop; "
          + "echo __BAT__; dumpsys battery; "
          + "echo __NET__; dumpsys wifi | grep -m 1 'mWifiInfo'; dumpsys connectivity | grep -m 1 'NetworkAgentInfo{'; "
          + "ip -o -4 addr show 2>/dev/null; ip -o -6 addr show scope global 2>/dev/null; "
          + "echo __SCR__; wm size; wm density; dumpsys power | grep -m 1 'mWakefulness='; dumpsys display | grep -m 1 'mBaseDisplayInfo'; "
          + "echo __MEM__; cat /proc/meminfo | head -n 4; df -k /data | tail -n 1; cat /proc/uptime";
        out = adb.runAdbCmd(cmd);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      final String data = out;
      activity.runOnUiThread(() -> {
        if (gen != loadGeneration) return;
        loading = false;
        if (dialog == null || !dialog.isShowing() || isClosed()) return;
        if (data == null || data.trim().isEmpty()) {
          if (loadingText != null) {
            loadingText.setText(R.string.ui_dinfo_fail);
            loadingText.setTextColor(UiTheme.color(activity, R.color.ui_error));
          }
          return;
        }
        populateDeviceInfo(data);
        if (loadingRow != null) loadingRow.setVisibility(View.GONE);
      });
    }, "lc-full-dev-info").start();
  }

  private static String propOrEmpty(java.util.Map<String, String> props, String key, String def) {
    String v = props.get(key);
    return v != null ? v : def;
  }

  private void populateDeviceInfo(String out) {
    java.util.Map<String, String> props = new java.util.HashMap<>();
    for (String l : LauncherTextUtils.secText(out, "__GP__", "__BAT__").split("\\r?\\n")) {
      java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\[([^\\]]+)\\]: \\[(.*)\\]").matcher(l.trim());
      if (m.find()) props.put(m.group(1), m.group(2));
    }
    String brandS = propOrEmpty(props, "ro.product.brand", ""), modelS = propOrEmpty(props, "ro.product.model", ""), manu = propOrEmpty(props, "ro.product.manufacturer", "");
    String brandModel = (brandS + " " + modelS).trim();
    if (!manu.isEmpty() && !brandS.equalsIgnoreCase(manu)) brandModel += "（" + manu + "）";
    setInfoVal("brand", "", brandModel);
    setInfoVal("code", "", propOrEmpty(props, "ro.product.device", ""));
    String sdkS = propOrEmpty(props, "ro.build.version.sdk", "");
    setInfoVal("android", "", "Android " + propOrEmpty(props, "ro.build.version.release", "") + (sdkS.isEmpty() ? "" : "（API " + sdkS + "）"));
    setInfoVal("patch", "", propOrEmpty(props, "ro.build.version.security_patch", ""));
    String bid = propOrEmpty(props, "ro.build.display.id", propOrEmpty(props, "ro.build.version.incremental", ""));
    setInfoVal("build", "", bid);
    String plat = propOrEmpty(props, "ro.board.platform", "");
    if (plat.isEmpty()) plat = propOrEmpty(props, "ro.hardware.chipname", "");
    setInfoVal("cpu", "", propOrEmpty(props, "ro.product.cpu.abi", "") + (plat.isEmpty() ? "" : " · " + plat));

    // 电池
    String bPart = LauncherTextUtils.secText(out, "__BAT__", "__NET__");
    int level = -1, scale = 100, status = -1, health = -1, voltage = -1, temp = -1;
    boolean ac = false, usb = false, wl = false;
    String tech = "";
    for (String l : bPart.split("\\r?\\n")) {
      String s = l.trim();
      if (s.startsWith("level:")) level = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("scale:")) { int v = LauncherTextUtils.firstInt(s); if (v > 0) scale = v; }
      else if (s.startsWith("status:")) status = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("health:")) health = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("voltage:")) voltage = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("temperature:")) temp = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("AC powered:")) ac = s.contains("true");
      else if (s.startsWith("USB powered:")) usb = s.contains("true");
      else if (s.startsWith("Wireless powered:")) wl = s.contains("true");
      else if (s.startsWith("technology:")) tech = s.substring(11).trim();
    }
    if (level >= 0) {
      int pct = Math.max(0, Math.min(100, Math.round(level * 100f / scale)));
      String st = status == 5 ? activity.getString(R.string.ui_dinfo_v_full) : (status == 2 ? activity.getString(R.string.ui_dinfo_v_charging) : "");
      setInfoVal("batlevel", "", pct + "%" + (st.isEmpty() ? "" : "（" + st + "）"));
      java.util.List<String> src = new ArrayList<>();
      if (ac) src.add(activity.getString(R.string.ui_dinfo_v_ac));
      if (usb) src.add(activity.getString(R.string.ui_dinfo_v_usb));
      if (wl) src.add(activity.getString(R.string.ui_dinfo_v_wireless));
      setInfoVal("batsrc", "", src.isEmpty() ? activity.getString(R.string.ui_dinfo_v_unplugged) : android.text.TextUtils.join(" + ", src));
    }
    String healthS = "—";
    if (health == 2) healthS = activity.getString(R.string.ui_dinfo_v_good);
    else if (health == 3) healthS = activity.getString(R.string.ui_dinfo_v_overheat);
    else if (health == 4 || health == 5) healthS = activity.getString(R.string.ui_dinfo_v_damage);
    setInfoVal("bathealth", "", healthS);
    String vt = (voltage > 0 ? String.format(java.util.Locale.ROOT, "%.2f V", voltage / 1000f) : "") +
      (temp > 0 ? (voltage > 0 ? " · " : "") + String.format(java.util.Locale.ROOT, "%.1f ℃", temp / 10f) : "");
    setInfoVal("batvt", "", vt);
    setInfoVal("battech", "", tech);

    // 屏幕
    String sPart = LauncherTextUtils.secText(out, "__SCR__", "__MEM__");
    String wake = "";
    int physW = 0, physH = 0, physDpi = 0, overW = 0, overH = 0, overDpi = 0;
    String baseInfo = "";
    for (String l : sPart.split("\\r?\\n")) {
      String s = l.trim();
      if (s.contains("mWakefulness=")) {
        int idx = s.indexOf("mWakefulness=");
        String w = s.substring(idx + "mWakefulness=".length());
        int sp = w.indexOf(' ');
        wake = sp > 0 ? w.substring(0, sp) : w;
      } else if (s.startsWith("Physical size:") || s.startsWith("Override size:")) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\s*x\\s*(\\d+)").matcher(s);
        if (m.find()) {
          int w = Integer.parseInt(m.group(1)), h = Integer.parseInt(m.group(2));
          if (s.startsWith("Override")) { overW = w; overH = h; } else { physW = w; physH = h; }
        }
      } else if (s.startsWith("Physical density:") || s.startsWith("Override density:")) {
        int d = LauncherTextUtils.firstInt(s);
        if (s.startsWith("Override")) overDpi = d; else physDpi = d;
      } else if (s.contains("mBaseDisplayInfo=") && baseInfo.isEmpty()) {
        baseInfo = s;
      }
    }
    boolean awake = "Awake".equalsIgnoreCase(wake);
    top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.Status cs =
      top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device != null ? device.getOriginUuid() : null);
    if (wake.isEmpty() && cs != null) awake = cs.awake;
    setInfoVal("scrstate", "", wake.isEmpty() ? activity.getString(awake ? R.string.ui_dev_st_awake : R.string.ui_dev_st_asleep)
      : (awake ? activity.getString(R.string.ui_dev_st_awake) : activity.getString(R.string.ui_dev_st_asleep) + "（" + wake + "）"));
    int rw = overW > 0 ? overW : physW, rh = overH > 0 ? overH : physH;
    setInfoVal("res", "", rw > 0 ? rw + " × " + rh : "");
    int rd = overDpi > 0 ? overDpi : physDpi;
    setInfoVal("dpi", "", rd > 0 ? rd + " dpi" : "");
    if (physW > 0 && physH > 0 && physDpi > 0) {
      double inch = Math.sqrt(physW * (double) physW + physH * (double) physH) / physDpi;
      setInfoVal("inch", "", String.format(java.util.Locale.ROOT, "%.2f", inch) + (activity.getString(R.string.ui_dinfo_l_inch).contains("Size") ? " in" : " 英寸"));
    }

    // 网络
    String nPart = LauncherTextUtils.secText(out, "__NET__", "__SCR__");
    String agentLine = "", wifiLine = "", gsm = "";
    java.util.List<String> ipv4 = new ArrayList<>(), ipv6 = new ArrayList<>();
    for (String l : nPart.split("\\r?\\n")) {
      String s = l.trim();
      if (s.startsWith("mWifiInfo")) { wifiLine = s; continue; }
      if (s.startsWith("NetworkAgentInfo{")) { agentLine = s; continue; }
      if (s.contains(" inet ")) {
        String iface = "";
        java.util.regex.Matcher im = java.util.regex.Pattern.compile("\\d+:\\s+(\\S+)").matcher(s);
        if (im.find()) iface = im.group(1);
        if ("lo".equals(iface)) continue;
        java.util.regex.Matcher am = java.util.regex.Pattern.compile("inet\\s+(\\S+)").matcher(s);
        if (am.find()) ipv4.add(iface + ": " + am.group(1));
      } else if (s.contains(" inet6 ") && !s.contains(" fe80::")) {
        String iface = "";
        java.util.regex.Matcher im = java.util.regex.Pattern.compile("\\d+:\\s+(\\S+)").matcher(s);
        if (im.find()) iface = im.group(1);
        if ("lo".equals(iface)) continue;
        java.util.regex.Matcher am = java.util.regex.Pattern.compile("inet6\\s+([^\\s/]+)(/\\d+)?").matcher(s);
        if (am.find()) ipv6.add(iface + ": " + am.group(1));
      } else if (s.matches("[A-Z0-9_,\\-]+") && !s.contains(" ")) {
        gsm = s;
      }
    }
    String netKind = activity.getString(R.string.ui_dinfo_l_nettype);
    if (!agentLine.isEmpty()) {
      if (agentLine.contains("WIFI")) netKind = "WiFi";
      else if (agentLine.contains("MOBILE") || agentLine.contains("CELLULAR")) {
        netKind = (gsm.contains("NR") || gsm.contains("5G")) ? "移动数据 5G" : (gsm.contains("LTE") ? "移动数据 4G" : "移动数据");
      } else if (agentLine.contains("ETHERNET")) netKind = "以太网";
    }
    setInfoVal("nettype", "", netKind);
    String wifiDetail = wifiLine;
    if (!wifiLine.isEmpty()) {
      String ssid = "", rssi = "", speed = "";
      java.util.regex.Matcher sm = java.util.regex.Pattern.compile("SSID:\\s*\"?([^,\"]+)\"?").matcher(wifiLine);
      if (sm.find()) ssid = sm.group(1);
      java.util.regex.Matcher rm = java.util.regex.Pattern.compile("RSSI:\\s*(-?\\d+)").matcher(wifiLine);
      if (rm.find()) rssi = rm.group(1) + " dBm";
      java.util.regex.Matcher lm = java.util.regex.Pattern.compile("Link speed:\\s*(\\d+\\s*Mbps)").matcher(wifiLine);
      if (lm.find()) speed = lm.group(1);
      java.util.List<String> parts = new ArrayList<>();
      if (!ssid.isEmpty() && !"<unknown ssid>".equals(ssid)) parts.add(ssid);
      if (!rssi.isEmpty()) parts.add(rssi);
      if (!speed.isEmpty()) parts.add(speed);
      if (!parts.isEmpty()) wifiDetail = android.text.TextUtils.join(" · ", parts);
      else if (wifiLine.length() > 90) wifiDetail = wifiLine.substring(0, 90) + "…";
    }
    setInfoVal("wifiinfo", "", wifiDetail);
    setInfoVal("gsm", "", gsm);
    setInfoVal("ipv4", "", android.text.TextUtils.join("\n", ipv4));
    setInfoVal("ipv6", "", android.text.TextUtils.join("\n", ipv6));

    // 内存与存储
    String mPart = LauncherTextUtils.secText(out, "__MEM__", null);
    long ramTotal = 0, ramAvail = 0, diskTotal = 0, diskUsed = 0, diskAvail = 0;
    double upSec = -1;
    for (String l : mPart.split("\\r?\\n")) {
      String s = l.trim();
      if (s.startsWith("MemTotal:")) ramTotal = kbNum(s);
      else if (s.startsWith("MemAvailable:")) ramAvail = kbNum(s);
      else if (s.startsWith("/dev/") || s.startsWith("/mnt/") || s.contains("/data")) {
        String[] cols = s.split("\\s+");
        if (cols.length >= 4 && cols[1].matches("\\d+")) {
          diskTotal = Long.parseLong(cols[1]);
          diskUsed = Long.parseLong(cols[2]);
          diskAvail = Long.parseLong(cols[3]);
        }
      } else if (upSec < 0 && s.matches("[\\d.]+\\s+[\\d.]+")) {
        upSec = Double.parseDouble(s.split("\\s+")[0]);
      }
    }
    if (ramTotal > 0) {
      long used = Math.max(0, ramTotal - ramAvail);
      setInfoVal("ram", "", String.format(java.util.Locale.ROOT, "已用 %s / 共 %s（可用 %s）",
        LauncherTextUtils.fmtGbFromKb(used), LauncherTextUtils.fmtGbFromKb(ramTotal), LauncherTextUtils.fmtGbFromKb(ramAvail)));
    }
    if (diskTotal > 0) {
      setInfoVal("storage", "", String.format(java.util.Locale.ROOT, "已用 %s / 共 %s（可用 %s）",
        LauncherTextUtils.fmtGbFromKb(diskUsed), LauncherTextUtils.fmtGbFromKb(diskTotal), LauncherTextUtils.fmtGbFromKb(diskAvail)));
    }
    if (upSec >= 0) {
      long mins = (long) (upSec / 60);
      long d = mins / 1440, h = (mins % 1440) / 60, m = mins % 60;
      setInfoVal("uptime", "", d > 0 ? activity.getString(R.string.ui_dinfo_v_dayhour, (int) d, (int) h, (int) m)
        : (h > 0 ? activity.getString(R.string.ui_dinfo_v_hourmin, (int) h, (int) m) : activity.getString(R.string.ui_dinfo_v_min, (int) m)));
    }
  }

  private static long kbNum(String s) {
    try {
      java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+").matcher(s);
      return m.find() ? Long.parseLong(m.group()) : 0L;
    } catch (Exception e) { return 0L; }
  }
}
