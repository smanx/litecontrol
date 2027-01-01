package top.saymzx.easycontrol.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import top.saymzx.easycontrol.app.ui.LcActivity;
import top.saymzx.easycontrol.app.ui.UiCardGroup;
import top.saymzx.easycontrol.app.ui.UiSections;
import top.saymzx.easycontrol.app.ui.UiTheme;
import top.saymzx.easycontrol.app.ui.UiTopBar;

/**
 * 权限与后台保活检测页：
 * - 列出 App 在 Manifest 申请的全部权限，区分已授权、未授权、特殊设置权限（悬浮窗/安装应用）与按需授权（USB）。
 * - 重点检测：电池优化白名单（PowerManager.isIgnoringBatteryOptimizations 精确判定）与国产 ROM 自启动/后台限制
 *   （识别 ROM 厂商，提供自启动设置直达与分厂商防杀核对指引；OEM 状态无公开查询接口时如实标「需确认」）。
 * - 每次 onResume（从系统设置页返回）及运行时权限回调后自动刷新状态并保持滚动位置。
 */
public class PermissionsActivity extends LcActivity {
  private static final int REQ_RUNTIME_MULTI = 7102;

  private LinearLayout body;
  private ScrollView scroll;

  private static final int ST_ON = 0;       // 已开启（绿）
  private static final int ST_OFF = 1;      // 未开启（红/橙）
  private static final int ST_CHECK = 2;    // 需确认/按需/安装期说明（琥珀/灰）

  private static final class RowModel {
    String permName;     // Manifest 权限名（保活特殊项用自定义标记）
    String title;
    String sub;
    String badge;
    int st;
    Runnable action;
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    top.saymzx.easycontrol.app.helper.ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);
    buildUi();
  }

  @Override
  protected void onResume() {
    super.onResume();
    // 从电池优化设置、悬浮窗设置或自启动管理返回后自动刷新检测结果
    buildUi();
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    buildUi();
  }

  @Override
  public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    buildUi();
  }

  private void buildUi() {
    int prevScroll = scroll != null ? scroll.getScrollY() : 0;

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(UiTheme.bg(this));
    root.setTag(R.id.ui_tag_edge_top, Boolean.TRUE);
    setContentView(root);

    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    UiTopBar topBar = new UiTopBar(this);
    topBar.setBackVisible(true);
    topBar.setOnBackClickListener(v -> finish());
    topBar.setTitle(getString(R.string.ui_perm_page_title));
    topBar.setSubtitle(getString(R.string.ui_perm_page_sub));
    android.widget.ImageView refreshBtn = topBar.addAction(R.drawable.ui_ic_refresh, null, v -> buildUi());
    refreshBtn.setPadding(UiTheme.dp(this, 9f), UiTheme.dp(this, 9f), UiTheme.dp(this, 9f), UiTheme.dp(this, 9f));
    if (land) topBar.setCompact(true);

    android.widget.FrameLayout stage = new android.widget.FrameLayout(this);
    root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    int sbH = UiTheme.statusBarHeight(this);
    android.widget.FrameLayout headerWrap = new android.widget.FrameLayout(this);
    headerWrap.setPadding(0, sbH, 0, 0);
    headerWrap.setBackground(UiTheme.headerScrim(this));
    headerWrap.addView(topBar, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    stage.addView(headerWrap, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

    scroll = new ScrollView(this);
    scroll.setClipToPadding(false);
    int headerH = sbH + Math.max(topBar.getMinimumHeight(), UiTheme.dp(this, land ? 46f : 58f));
    scroll.setPadding(0, headerH, 0, 0);
    body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(UiTheme.dp(this, 16f), UiTheme.dp(this, 6f), UiTheme.dp(this, 16f), UiTheme.dp(this, 28f));
    scroll.addView(body, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    stage.addView(scroll, 0, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    headerWrap.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
      int h = bottom - top;
      if (h > 0 && scroll != null && scroll.getPaddingTop() != h) {
        scroll.setPadding(scroll.getPaddingLeft(), h, scroll.getPaddingRight(), scroll.getPaddingBottom());
      }
    });

    // ===== 组装模型 =====
    String romLabel = detectRomLabel();
    int romKind = detectRomKind(); // 1=MIUI,2=ColorOS,3=vivo,4=EMUI,0=其他

    boolean battOk = isIgnoringBatteryOpt();
    boolean overlayOk = canDrawOverlays();

    RowModel battRow = new RowModel();
    battRow.permName = "__battery_whitelist__";
    battRow.title = getString(R.string.ui_perm_batt_title);
    battRow.sub = getString(battOk ? R.string.ui_perm_batt_sub_on : R.string.ui_perm_batt_sub_off);
    battRow.st = battOk ? ST_ON : ST_OFF;
    battRow.badge = getString(battOk ? R.string.ui_perm_status_on : R.string.ui_perm_status_off);
    battRow.action = this::openBatteryWhitelistSettings;

    RowModel oemRow = new RowModel();
    oemRow.permName = "__oem_autostart__";
    oemRow.title = getString(R.string.ui_perm_oem_title);
    oemRow.sub = getString(R.string.ui_perm_rom_label, romLabel) + "\n" + getString(R.string.ui_perm_oem_sub);
    oemRow.st = ST_CHECK;
    oemRow.badge = getString(R.string.ui_perm_status_manual);
    oemRow.action = this::openAutostartSettings;

    // Manifest 申请的全部权限
    List<RowModel> manifestRows = new ArrayList<>();
    String[] requested = getDeclaredPermissions();
    if (requested != null) {
      for (String p : requested) {
        manifestRows.add(buildManifestRow(p));
      }
    }

    // 统计计数（避免悬浮窗兼容别名重复统计）：悬浮窗别名与 SYSTEM_ALERT_WINDOW 状态一致但都如实显示
    int onCnt = battOk ? 1 : 0, offCnt = battOk ? 0 : 1, checkCnt = 1; // checkCnt 初始含 OEM 自启动需确认
    final List<RowModel> offRows = new ArrayList<>();
    for (RowModel r : manifestRows) {
      if (r.st == ST_ON) onCnt++;
      else if (r.st == ST_OFF) offCnt++;
      else checkCnt++;
      if (r.st == ST_OFF) offRows.add(r);
    }
    if (!battOk) offRows.add(0, battRow);

    // ===== 1. 顶部汇总横幅卡 =====
    LinearLayout banner = new LinearLayout(this);
    banner.setOrientation(LinearLayout.VERTICAL);
    banner.setPadding(UiTheme.dp(this, 16f), UiTheme.dp(this, 14f), UiTheme.dp(this, 16f), UiTheme.dp(this, 14f));
    boolean allKeyOk = battOk && offRows.isEmpty();
    int bannerBg = allKeyOk ? UiTheme.successSoft(this) : UiTheme.warningSoft(this);
    banner.setBackground(UiTheme.roundStroke(bannerBg, UiTheme.dp(this, 16f),
      allKeyOk ? Color.TRANSPARENT : UiTheme.warning(this), UiTheme.strokePx(this, allKeyOk ? 0f : 0.8f)));

    TextView bannerTitle = new TextView(this);
    bannerTitle.setText(allKeyOk ? R.string.ui_perm_summary_ok : R.string.ui_perm_summary_warn);
    bannerTitle.setTextSize(15f);
    bannerTitle.setTypeface(Typeface.DEFAULT_BOLD);
    bannerTitle.setTextColor(allKeyOk ? UiTheme.success(this) : UiTheme.warning(this));
    banner.addView(bannerTitle);

    TextView bannerSub = new TextView(this);
    bannerSub.setText(getString(R.string.ui_perm_summary_detail, onCnt, offCnt, checkCnt));
    bannerSub.setTextSize(12f);
    bannerSub.setTextColor(UiTheme.text(this));
    LinearLayout.LayoutParams bsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    bsLp.topMargin = UiTheme.dp(this, 6f);
    bannerSub.setLayoutParams(bsLp);
    banner.addView(bannerSub);
    LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    bannerLp.bottomMargin = UiTheme.dp(this, 6f);
    banner.setLayoutParams(bannerLp);
    body.addView(banner);

    // ===== 2. 未开启/未授权项集中展示（方便一眼看哪些没申请成功） =====
    if (!offRows.isEmpty()) {
      UiCardGroup missingCard = new UiCardGroup(this);
      for (RowModel r : offRows) missingCard.addRow(buildRowView(r, true));
      UiSections.addSection(body, missingCard, R.drawable.ui_ic_info, getString(R.string.ui_perm_sec_missing, offRows.size()));
    }

    // ===== 3. 后台投屏保活关键项（电池白名单 + 国产 ROM 自启动与后台限制 + 厂商指引） =====
    UiCardGroup keepCard = new UiCardGroup(this);
    keepCard.addRow(buildRowView(battRow, true));
    keepCard.addRow(buildRowView(oemRow, true));

    LinearLayout oemBtns = new LinearLayout(this);
    oemBtns.setOrientation(LinearLayout.HORIZONTAL);
    oemBtns.setPadding(UiTheme.dp(this, 14f), UiTheme.dp(this, 6f), UiTheme.dp(this, 14f), UiTheme.dp(this, 10f));
    oemBtns.addView(makeActionBtn(getString(R.string.ui_perm_btn_autostart), true, v -> openAutostartSettings()),
      new LinearLayout.LayoutParams(0, UiTheme.dp(this, 44f), 1f));
    LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, UiTheme.dp(this, 44f), 1f);
    b2.setMarginStart(UiTheme.dp(this, 8f));
    oemBtns.addView(makeActionBtn(getString(R.string.ui_perm_btn_detail), false, v -> openAppDetailsSettings()), b2);
    keepCard.addRow(oemBtns);

    // 厂商防杀步骤指引文本块
    LinearLayout guideBox = new LinearLayout(this);
    guideBox.setOrientation(LinearLayout.VERTICAL);
    guideBox.setPadding(UiTheme.dp(this, 14f), UiTheme.dp(this, 10f), UiTheme.dp(this, 14f), UiTheme.dp(this, 12f));
    TextView guideTitle = new TextView(this);
    guideTitle.setText(getString(R.string.ui_perm_oem_guide_title, romLabel));
    guideTitle.setTextSize(12.5f);
    guideTitle.setTypeface(Typeface.DEFAULT_BOLD);
    guideTitle.setTextColor(UiTheme.primaryText(this));
    guideBox.addView(guideTitle);
    TextView guideBody = new TextView(this);
    guideBody.setText(getGuideTextRes(romKind));
    guideBody.setTextSize(12f);
    guideBody.setTextColor(UiTheme.textSecondary(this));
    guideBody.setLineSpacing(0, 1.2f);
    LinearLayout.LayoutParams gbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    gbLp.topMargin = UiTheme.dp(this, 6f);
    guideBody.setLayoutParams(gbLp);
    guideBox.addView(guideBody);
    keepCard.addRow(guideBox);

    UiSections.addSection(body, keepCard, R.drawable.ui_ic_sun, getString(R.string.ui_perm_sec_keepalive));

    // ===== 4. 全部 Manifest 申请权限明细 =====
    UiCardGroup allCard = new UiCardGroup(this);
    for (RowModel r : manifestRows) allCard.addRow(buildRowView(r, false));
    UiSections.UiSectionHeader allHeader = UiSections.addSection(body, allCard,
      R.drawable.ui_ic_info, getString(R.string.ui_perm_sec_all, manifestRows.size()));

    // 若有未授权的运行时权限，在明细组右上角提供「一键申请运行权限」
    final List<String> missingRuntime = collectMissingRuntimePermissions(manifestRows);
    if (!missingRuntime.isEmpty()) {
      allHeader.setAction(getString(R.string.ui_perm_btn_request_all), v -> requestRuntimePermissions(missingRuntime));
    }

    scroll.post(() -> scroll.scrollTo(0, prevScroll));
  }

  private String[] getDeclaredPermissions() {
    try {
      PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_PERMISSIONS);
      return pi != null ? pi.requestedPermissions : null;
    } catch (Exception e) {
      return new String[0];
    }
  }

  private RowModel buildManifestRow(String p) {
    RowModel m = new RowModel();
    m.permName = p;
    m.title = friendlyPermName(p);
    m.sub = p;
    boolean en = isEnLocale();

    if ("android.permission.SYSTEM_ALERT_WINDOW".equals(p) || "android.permission.SYSTEM_OVERLAY_WINDOW".equals(p)) {
      boolean ok = canDrawOverlays();
      m.st = ok ? ST_ON : ST_OFF;
      m.badge = getString(ok ? R.string.ui_perm_status_on : R.string.ui_perm_status_off);
      m.action = this::openOverlaySettings;
      if ("android.permission.SYSTEM_OVERLAY_WINDOW".equals(p)) {
        m.title = en ? "Overlay (compat alias)" : "悬浮窗（兼容声明）";
      }
      return m;
    }
    if ("android.permission.REQUEST_INSTALL_PACKAGES".equals(p)) {
      boolean ok = canInstallPackages();
      m.st = ok ? ST_ON : ST_OFF;
      m.badge = getString(ok ? R.string.ui_perm_status_on : R.string.ui_perm_status_off);
      m.action = this::openInstallPackagesSettings;
      return m;
    }
    if ("android.permission.USB_PERMISSION".equals(p)) {
      m.st = ST_CHECK;
      m.badge = getString(R.string.ui_perm_status_ondemand);
      m.sub = (en ? "Granted via system prompt when USB device attached" : "插入 USB 设备时由系统弹窗单独授权") + "\n" + p;
      m.action = this::openAppDetailsSettings;
      return m;
    }

    boolean dangerous = isDangerousPermission(p);
    boolean granted = checkSelfPermissionCompat(p) == PackageManager.PERMISSION_GRANTED;
    if (granted) {
      m.st = ST_ON;
      m.badge = getString(dangerous ? R.string.ui_perm_status_on : R.string.ui_perm_status_install);
      m.action = null; // 已授权的安装期权限点击跳到应用详情页供查看
      m.action = this::openAppDetailsSettings;
    } else {
      m.st = ST_OFF;
      m.badge = getString(R.string.ui_perm_status_off);
      m.action = () -> {
        if (dangerous) requestRuntimePermissions(java.util.Collections.singletonList(p));
        else openAppDetailsSettings();
      };
    }
    return m;
  }

  private boolean isDangerousPermission(String p) {
    try {
      PermissionInfo pi = getPackageManager().getPermissionInfo(p, 0);
      return (pi.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE) == PermissionInfo.PROTECTION_DANGEROUS;
    } catch (Exception e) {
      return p != null && (p.startsWith("android.permission.READ_") || p.startsWith("android.permission.WRITE_") || p.startsWith("android.permission.ACCESS_FINE"));
    }
  }

  private int checkSelfPermissionCompat(String p) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) return checkSelfPermission(p);
    try { return getPackageManager().checkPermission(p, getPackageName()); } catch (Exception e) { return PackageManager.PERMISSION_GRANTED; }
  }

  private List<String> collectMissingRuntimePermissions(List<RowModel> rows) {
    List<String> out = new ArrayList<>();
    for (RowModel r : rows) {
      if (r.permName != null && r.permName.startsWith("android.permission.") && r.st == ST_OFF
          && isDangerousPermission(r.permName) && !"android.permission.SYSTEM_ALERT_WINDOW".equals(r.permName)) {
        out.add(r.permName);
      }
    }
    return out;
  }

  private void requestRuntimePermissions(List<String> perms) {
    if (perms == null || perms.isEmpty()) return;
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) requestPermissions(perms.toArray(new String[0]), REQ_RUNTIME_MULTI);
      else buildUi();
    } catch (Exception e) {
      openAppDetailsSettings();
    }
  }

  // 自定义 Soft UI 状态行：标题+副标题 + 右侧状态徽章 + 操作按钮
  private View buildRowView(RowModel r, boolean showBtn) {
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(UiTheme.dp(this, 14f), UiTheme.dp(this, 11f), UiTheme.dp(this, 12f), UiTheme.dp(this, 11f));

    LinearLayout col = new LinearLayout(this);
    col.setOrientation(LinearLayout.VERTICAL);
    TextView t = new TextView(this);
    t.setText(r.title);
    t.setTextSize(14f);
    t.setTypeface(Typeface.DEFAULT_BOLD);
    t.setTextColor(UiTheme.text(this));
    col.addView(t);

    TextView s = new TextView(this);
    s.setText(r.sub);
    s.setTextSize(10.5f);
    s.setTextColor(UiTheme.textSecondary(this));
    s.setMaxLines(4);
    s.setEllipsize(TextUtils.TruncateAt.END);
    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    sLp.topMargin = UiTheme.dp(this, 3f);
    s.setLayoutParams(sLp);
    col.addView(s);
    LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    colLp.setMarginEnd(UiTheme.dp(this, 8f));
    row.addView(col, colLp);

    TextView badge = new TextView(this);
    badge.setText(r.badge);
    badge.setTextSize(10.5f);
    badge.setTypeface(Typeface.DEFAULT_BOLD);
    badge.setGravity(Gravity.CENTER);
    int bPadH = UiTheme.dp(this, 7f), bPadV = UiTheme.dp(this, 3f);
    badge.setPadding(bPadH, bPadV, bPadH, bPadV);
    int bgColor, fgColor;
    if (r.st == ST_ON) { bgColor = UiTheme.successSoft(this); fgColor = UiTheme.success(this); }
    else if (r.st == ST_OFF) { bgColor = UiTheme.errorSoft(this); fgColor = UiTheme.error(this); }
    else { bgColor = UiTheme.warningSoft(this); fgColor = UiTheme.warning(this); }
    badge.setTextColor(fgColor);
    badge.setBackground(UiTheme.round(bgColor, UiTheme.dp(this, 7f)));
    row.addView(badge);

    if (showBtn && r.st != ST_ON && r.action != null) {
      TextView btn = makeActionBtn(getString(R.string.ui_perm_btn_go), true, v -> r.action.run());
      LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 34f));
      btnLp.setMarginStart(UiTheme.dp(this, 8f));
      btn.setLayoutParams(btnLp);
      btn.setPadding(UiTheme.dp(this, 10f), 0, UiTheme.dp(this, 10f), 0);
      row.addView(btn);
    } else if (r.action != null) {
      row.setBackground(UiTheme.ripple(android.graphics.Color.TRANSPARENT, UiTheme.dp(this, 6f), UiTheme.color(this, R.color.ui_ripple_neutral)));
      row.setOnClickListener(v -> r.action.run());
    }
    return row;
  }

  private TextView makeActionBtn(String text, boolean primaryStyle, View.OnClickListener listener) {
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextSize(12.5f);
    tv.setTypeface(Typeface.DEFAULT_BOLD);
    tv.setGravity(Gravity.CENTER);
    if (primaryStyle) {
      tv.setTextColor(UiTheme.primaryText(this));
      tv.setBackground(UiTheme.ripple(UiTheme.primarySoft(this), UiTheme.dp(this, 10f), UiTheme.color(this, R.color.ui_ripple_neutral)));
    } else {
      tv.setTextColor(UiTheme.text(this));
      tv.setBackground(UiTheme.rippleStroke(UiTheme.surface(this), UiTheme.dp(this, 10f),
        UiTheme.divider(this), UiTheme.strokePx(this, 1f), UiTheme.color(this, R.color.ui_ripple_neutral)));
    }
    tv.setOnClickListener(listener);
    return tv;
  }

  private boolean isEnLocale() {
    try { return "en".equals(top.saymzx.easycontrol.app.entity.AppData.setting.getLocale()); } catch (Exception e) { return false; }
  }

  private String friendlyPermName(String p) {
    boolean en = isEnLocale();
    if (p == null) return "";
    switch (p) {
      case "android.permission.INTERNET": return en ? "Network access (INTERNET)" : "网络访问";
      case "android.permission.ACCESS_NETWORK_STATE": return en ? "View network state" : "查看网络连接状态";
      case "android.permission.ACCESS_WIFI_STATE": return en ? "View Wi-Fi state" : "查看 WLAN 状态";
      case "android.permission.CHANGE_WIFI_MULTICAST_STATE": return en ? "Wi-Fi multicast / mDNS discovery" : "Wi-Fi 组播（mDNS 设备发现）";
      case "android.permission.SYSTEM_ALERT_WINDOW": return en ? "Draw over other apps" : "悬浮窗（在其他应用上层显示）";
      case "android.permission.REQUEST_INSTALL_PACKAGES": return en ? "Install unknown apps" : "安装未知应用（安装 APK）";
      case "android.permission.FOREGROUND_SERVICE": return en ? "Run foreground service" : "前台服务（投屏保活）";
      case "android.permission.FOREGROUND_SERVICE_DATA_SYNC": return en ? "Data-sync foreground service" : "数据同步前台服务";
      case "android.permission.WAKE_LOCK": return en ? "Prevent CPU sleep (wake lock)" : "唤醒锁（防止休眠断连）";
      case "android.permission.USB_PERMISSION": return en ? "USB device access" : "USB 设备访问";
      case "android.permission.READ_EXTERNAL_STORAGE": return en ? "Read external storage" : "读取外部存储";
      case "android.permission.POST_NOTIFICATIONS": return en ? "Post notifications" : "发送通知";
      case "android.permission.RECORD_AUDIO": return en ? "Microphone / audio capture" : "麦克风录音";
      case "android.permission.ACCESS_FINE_LOCATION": return en ? "Precise location (Wi-Fi scan)" : "精确位置（网络搜索）";
      case "android.permission.BLUETOOTH_CONNECT": return en ? "Bluetooth connection" : "蓝牙连接";
      default:
        String shortName = p.contains(".") ? p.substring(p.lastIndexOf('.') + 1) : p;
        return en ? shortName.replace('_', ' ') : shortName + "（系统权限）";
    }
  }

  // ===== 系统状态精确判定 =====
  private boolean isIgnoringBatteryOpt() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
    try {
      PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
      return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    } catch (Exception e) {
      return false;
    }
  }

  private boolean canDrawOverlays() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
    try { return Settings.canDrawOverlays(this); } catch (Exception e) { return false; }
  }

  private boolean canInstallPackages() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
    try { return getPackageManager().canRequestPackageInstalls(); } catch (Exception e) { return false; }
  }

  // ===== 系统设置跳转（带多级兜底） =====
  private void safeStart(Intent intent, Intent fallback) {
    try {
      if (intent != null && (intent.resolveActivity(getPackageManager()) != null || intent.getComponent() != null)) {
        try { startActivity(intent); return; } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try {
      if (fallback != null) startActivity(fallback);
    } catch (Exception e) {
      Toast.makeText(this, "未找到系统对应设置页，请手动前往应用管理设置", Toast.LENGTH_SHORT).show();
    }
  }

  private void openBatteryWhitelistSettings() {
    Uri pkgUri = Uri.parse("package:" + getPackageName());
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      Intent direct = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri);
      Intent list = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
      safeStart(direct, list);
    } else {
      openAppDetailsSettings();
    }
  }

  private void openOverlaySettings() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      Intent it = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
      safeStart(it, appDetailsIntent());
    } else openAppDetailsSettings();
  }

  private void openInstallPackagesSettings() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Intent it = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
      safeStart(it, appDetailsIntent());
    } else openAppDetailsSettings();
  }

  private Intent appDetailsIntent() {
    return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
  }

  private void openAppDetailsSettings() {
    safeStart(appDetailsIntent(), new Intent(Settings.ACTION_SETTINGS));
  }

  /** 各国产 ROM 自启动/后台启动管理页常见入口（按 ROM 优先级依次尝试，全部未命中兜底应用详情页） */
  private void openAutostartSettings() {
    int kind = detectRomKind();
    List<ComponentName> comps = new ArrayList<>();
    if (kind == 1) { // 小米/红米
      comps.add(new ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"));
    } else if (kind == 2) { // OPPO/一加/realme
      comps.add(new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"));
      comps.add(new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"));
      comps.add(new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startupapp.StartupAppListActivity"));
      comps.add(new ComponentName("com.oplus.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"));
      comps.add(new ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"));
    } else if (kind == 3) { // vivo/iQOO
      comps.add(new ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"));
      comps.add(new ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"));
      comps.add(new ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"));
    } else if (kind == 4) { // 华为/荣耀
      comps.add(new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"));
      comps.add(new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"));
      comps.add(new ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"));
    } else {
      // 三星及通用尝试项
      comps.add(new ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"));
    }

    PackageManager pm = getPackageManager();
    for (ComponentName cn : comps) {
      try {
        Intent it = new Intent();
        it.setComponent(cn);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (pm.resolveActivity(it, 0) != null) {
          startActivity(it);
          return;
        }
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    // 兜底：若 OEM 页面被隐藏但可直接 Component 启动再试一次，否则应用详情/电池白名单设置
    for (ComponentName cn : comps) {
      try {
        Intent it = new Intent();
        it.setComponent(cn);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(it);
        return;
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    openAppDetailsSettings();
  }

  // ===== ROM 识别与防杀指引 =====
  private int detectRomKind() {
    String brand = (Build.BRAND + " " + Build.MANUFACTURER).toLowerCase(java.util.Locale.US);
    if (!readProp("ro.miui.ui.version.name").isEmpty()) return 1;
    if (brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco")) return 1;
    if (brand.contains("oppo") || brand.contains("realme") || brand.contains("oneplus")) return 2;
    if (brand.contains("vivo") || brand.contains("iqoo")) return 3;
    if (brand.contains("huawei") || brand.contains("honor")) return 4;
    if (brand.contains("samsung")) return 5;
    return 0;
  }

  private String detectRomLabel() {
    boolean en = isEnLocale();
    int k = detectRomKind();
    String brand = Build.BRAND != null && !Build.BRAND.isEmpty() ? Build.BRAND : Build.MANUFACTURER;
    String ver = "";
    switch (k) {
      case 1: ver = readProp("ro.miui.ui.version.name"); return ("HyperOS".equalsIgnoreCase(readProp("ro.mi.os.version.name")) ? "Xiaomi HyperOS" : "MIUI") + (ver.isEmpty() ? "" : " " + ver);
      case 2: ver = readProp("ro.build.version.opporom"); return "ColorOS" + (ver.isEmpty() ? "" : " " + ver);
      case 3: ver = readProp("ro.vivo.os.version"); return "OriginOS / FuntouchOS" + (ver.isEmpty() ? "" : " " + ver);
      case 4: ver = readProp("ro.build.version.emui"); return "EMUI / HarmonyOS" + (ver.isEmpty() ? "" : " " + ver);
      case 5: return "Samsung One UI";
      default: return (brand != null ? brand : "") + " (" + (en ? "Standard" : "通用") + " Android)";
    }
  }

  private String readProp(String key) {
    try {
      Class<?> sp = Class.forName("android.os.SystemProperties");
      java.lang.reflect.Method m = sp.getMethod("get", String.class);
      Object val = m.invoke(null, key);
      return val instanceof String ? (String) val : "";
    } catch (Exception e) {
      return "";
    }
  }

  private String getGuideTextRes(int romKind) {
    switch (romKind) {
      case 1: return getString(R.string.ui_perm_guide_miui);
      case 2: return getString(R.string.ui_perm_guide_coloros);
      case 3: return getString(R.string.ui_perm_guide_vivo);
      case 4: return getString(R.string.ui_perm_guide_emui);
      default: return getString(R.string.ui_perm_guide_generic);
    }
  }
}
