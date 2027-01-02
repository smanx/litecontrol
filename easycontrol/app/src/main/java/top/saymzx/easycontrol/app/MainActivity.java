package top.saymzx.easycontrol.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.console.ConsoleActivity;
import top.saymzx.easycontrol.app.databinding.ItemActiveSessionBinding;
import top.saymzx.easycontrol.app.databinding.ActivityMainBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.DeviceListAdapter;
import top.saymzx.easycontrol.app.helper.MyBroadcastReceiver;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.LanScanner;
import top.saymzx.easycontrol.app.ui.MaxHeightScrollView;
import top.saymzx.easycontrol.app.ui.SettingInputRow;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiMenuRows;
import top.saymzx.easycontrol.app.ui.UiSegmentedControl;
import top.saymzx.easycontrol.app.ui.UiTheme;
import top.saymzx.easycontrol.app.ui.UiTopBar;

public class MainActivity extends top.saymzx.easycontrol.app.ui.LcActivity {

  private ActivityMainBinding binding;
  public DeviceListAdapter deviceListAdapter;
  private final MyBroadcastReceiver myBroadcastReceiver = new MyBroadcastReceiver();
  private LinearLayout homeHeaderRow;
  private top.saymzx.easycontrol.app.ui.BrandLinkDrawable brandLinkDrawable;
  private View consoleEntryBtn;
  private TextView sumPillTotal, sumPillOnline, sumPillCast;
  private LinearLayout headerTitleCol;
  private int lastPillTotal = -1, lastPillOnline = -1, lastPillCast = -1;
  private Boolean lastPillCompact = null;
  private boolean sortMode = false;
  private boolean resumed = false;
  private int filterMode = DeviceListAdapter.FILTER_ALL;

  private final Runnable sessionPollRunnable = new Runnable() {
    @Override
    public void run() {
      if (!resumed) return;
      refreshHeaderSummary();
      refreshActiveSessions();
      AppData.uiHandler.postDelayed(this, 1000);
    }
  };

  @SuppressLint("SourceLockedOrientationActivity")
  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    // 部分机型（如 EMUI）从系统桌面再次点应用图标时，会向已有任务栈再压入一个 MainActivity 实例，
    // 把镜像投屏/桌面投屏/控制台顶掉、直接跳回主页。结束这个重复启动实例，恢复离开前的页面。
    if (!isTaskRoot()) {
      Intent launchIntent = getIntent();
      if (launchIntent != null && Intent.ACTION_MAIN.equals(launchIntent.getAction())
        && launchIntent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
        finish();
        return;
      }
    }
    AppData.init(this);
    ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);
    binding = ActivityMainBinding.inflate(getLayoutInflater());
    setContentView(binding.getRoot());

    // 顶部栏（原型 Soft UI 首页头部）：大号「轻控」+ 在线/投屏摘要 + 主题/设置描边按钮 + 主色「添加设备」胶囊
    homeHeaderRow = buildHomeHeader();
    binding.topBarContainer.addView(homeHeaderRow);
    setupEdgeToEdgeHeader();

    deviceListAdapter = new DeviceListAdapter(this);
    binding.devicesList.setAdapter(deviceListAdapter);
    // 设备列表高度 wrap_content 跟随整页 main_scroll 一起滚动，自身不再形成局部滚动小框（横屏有会话卡时尤其关键）
    binding.devicesList.setNestedScrollingEnabled(false);
    deviceListAdapter.attachToRecyclerView(binding.devicesList);
    deviceListAdapter.setOnDataChangedListener(this::refreshAll);
    deviceListAdapter.setFilterMode(DeviceListAdapter.FILTER_ALL);
    myBroadcastReceiver.setDeviceListAdapter(deviceListAdapter);
    myBroadcastReceiver.register(this);
    myBroadcastReceiver.resetUSB();

    // 空态按钮与排序按钮
    UiButtons.applyStyle(binding.emptyScanButton, UiButtons.SOFT);
    UiButtons.applyStyle(binding.emptyAddButton, UiButtons.PRIMARY);
    binding.emptyIcon.setColorFilter(UiTheme.textSecondary(this));
    binding.emptyScanButton.setOnClickListener(v -> showQuickAddSheet("", true));
    binding.emptyAddButton.setOnClickListener(v -> showQuickAddSheet("", false));
    binding.sortActionButton.setOnClickListener(v -> toggleSortMode());
    UiButtons.applyPressFeedback(binding.sortActionButton, 0.88f);

    refreshAll();
    applyResponsiveLayout();

    // 启动时自动检测新版本：可在设置关闭；同一目标新版本只自动弹一次窗
    AppData.uiHandler.postDelayed(() -> {
      if (isFinishing() || isDestroyed()) return;
      top.saymzx.easycontrol.app.helper.UpdateHelper.checkOnAppStart(this);
    }, 1800L);

    // 自启动设备（保留原功能）
    AppData.uiHandler.postDelayed(() -> {
      if (isFinishing() || isDestroyed()) return;
      for (Device device : new ArrayList<>(AdbTools.devicesList)) {
        if (device.connectOnStart) Client.startDevice(device);
      }
    }, 2000);
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (ViewTools.recreateIfLocaleChanged(this)) return;
    resumed = true;
    if (brandLinkDrawable != null) brandLinkDrawable.setHostResumed(true);
    // 返回首页时退出排序模式并刷新设备/会话卡片；同步已授权 USB 设备（替代原系统拉起方式，确保去掉清单广播后 USB 自动识别正常）
    setSortMode(false);
    myBroadcastReceiver.updateUSB();
    deviceListAdapter.update();
    refreshAll();
    // 自愈上次主控异常强杀时残留在被控上的无界面 ADB Keyboard（不影响正在进行本机键盘投屏的设备）
    top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.healStrayAdbImeAsync();
    AppData.uiHandler.removeCallbacks(sessionPollRunnable);
    AppData.uiHandler.postDelayed(sessionPollRunnable, 2000);
  }

  @Override
  protected void onPause() {
    resumed = false;
    if (brandLinkDrawable != null) brandLinkDrawable.setHostResumed(false);
    AppData.uiHandler.removeCallbacks(sessionPollRunnable);
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    resumed = false;
    if (activeSectionAnim != null) {
      activeSectionAnim.cancel();
      activeSectionAnim = null;
    }
    AppData.uiHandler.removeCallbacks(sessionPollRunnable);
    AppData.clearMainActivity(this);
    myBroadcastReceiver.onUsbListChangedListener = null;
    try { myBroadcastReceiver.unRegister(this); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    super.onDestroy();
  }

  private void toggleSortMode() {
    setSortMode(!sortMode);
  }

  private void setSortMode(boolean enabled) {
    sortMode = enabled;
    filterMode = DeviceListAdapter.FILTER_ALL;
    if (deviceListAdapter != null) deviceListAdapter.setFilterMode(DeviceListAdapter.FILTER_ALL);
    if (deviceListAdapter != null) deviceListAdapter.setSortMode(enabled);
    binding.sortActionButton.setContentDescription(getString(enabled ? R.string.ui_sort_confirm : R.string.ui_sort));
    binding.sortActionButton.setImageResource(enabled ? R.drawable.ui_ic_check : R.drawable.ui_ic_sort);
    // 确认态保持与排序态一致的透明无边框图标样式：仅把紫色排序图标换成同色对勾，不刷实心色块、不抢占视觉
    binding.sortActionButton.setColorFilter(UiTheme.primaryText(this));
    binding.sortActionButton.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    binding.sortHintText.setVisibility(enabled ? View.VISIBLE : View.GONE);
    renderFilterChips();
  }

  private void refreshAll() {
    renderFilterChips();
    refreshHeaderSummary();
    refreshActiveSessions();
    refreshEmptyState();
  }

  private LinearLayout buildHomeHeader() {
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    int pH = UiTheme.dp(this, 16f);
    // 顶部栏固定为改动前的 70dp 高度，不随图标尺寸变化
    row.setPadding(pH, UiTheme.dp(this, 4f), UiTheme.dp(this, 10f), UiTheme.dp(this, 2f));
    row.setLayoutParams(new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(this, 70f)));

    LinearLayout titleCol = new LinearLayout(this);
    titleCol.setOrientation(LinearLayout.VERTICAL);

    // 品牌区：与应用图标一致的「双手机叠放」线条徽标 + 双色字标（轻 / 控、Lite / Control 分色）
    LinearLayout brandRow = new LinearLayout(this);
    brandRow.setOrientation(LinearLayout.HORIZONTAL);
    brandRow.setGravity(Gravity.CENTER_VERTICAL);

    android.widget.ImageView logoIv = new android.widget.ImageView(this);
    brandLinkDrawable = new top.saymzx.easycontrol.app.ui.BrandLinkDrawable(this);
    logoIv.setImageDrawable(brandLinkDrawable);
    logoIv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
      @Override public void onViewAttachedToWindow(View v) { brandLinkDrawable.setViewAttached(true); }
      @Override public void onViewDetachedFromWindow(View v) { brandLinkDrawable.setViewAttached(false); }
    });
    logoIv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
    // 软件图层渲染：绕开部分 GPU（如荣耀麒麟 Mali 系）硬件描边抗锯齿瑕疵导致的边缘毛刺，按 View 像素 1:1 输出
    logoIv.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
    LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(UiTheme.dp(this, 38f), UiTheme.dp(this, 38f));
    logoLp.setMarginEnd(UiTheme.dp(this, 8f));
    brandRow.addView(logoIv, logoLp);

    TextView title = new TextView(this);
    String brandName = getString(R.string.app_name_simple);
    android.text.SpannableString brandText = new android.text.SpannableString(brandName);
    int splitAt = brandName.indexOf("Control");
    if (splitAt <= 0) splitAt = brandName.length() > 1 ? brandName.length() - 1 : 0;
    brandText.setSpan(new android.text.style.ForegroundColorSpan(UiTheme.text(this)), 0, splitAt, 0);
    brandText.setSpan(new android.text.style.ForegroundColorSpan(UiTheme.primary(this)), splitAt, brandName.length(), 0);
    brandText.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, brandName.length(), 0);
    title.setText(brandText);
    title.setTextSize(brandName.length() > 4 ? 22f : 23f);
    title.setLetterSpacing(brandName.length() > 4 ? 0.01f : 0.03f);
    title.setIncludeFontPadding(false);
    title.setSingleLine(true);
    brandRow.addView(title, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    titleCol.addView(brandRow);

    LinearLayout subRow = new LinearLayout(this);
    subRow.setOrientation(LinearLayout.HORIZONTAL);
    subRow.setGravity(Gravity.CENTER_VERTICAL);
    subRow.setPadding(0, UiTheme.dp(this, 2f), 0, 0);
    sumPillTotal = makeStatPill(6f);
    sumPillOnline = makeStatPill(6f);
    sumPillCast = makeStatPill(0f);
    subRow.addView(sumPillTotal);
    subRow.addView(sumPillOnline);
    subRow.addView(sumPillCast);
    titleCol.addView(subRow);
    headerTitleCol = titleCol;
    // 标题列宽度变化（横竖屏切换、分屏/窄屏宽度变化）时按实测可用宽度切换完整标签/纯数字模式
    titleCol.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
      if (right - left != oldRight - oldLeft) applySummaryPills(false);
    });
    subRow.post(() -> applySummaryPills(true));
    row.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    int pad = UiTheme.dp(this, 12f); // 44dp 容器配 12dp 内边距 -> 内图标 20dp，两枚按钮完全一致
    // 主页右上角不再放主题切换（主题请到设置内修改）；按钮顺序从左到右为「添加设备」->「设置」（最右）
    // 「添加设备」按钮（紫色实心圆角方块 44dp，只显示「+」图标）
    // 控制台入口：全屏平铺多窗（分割树 + 拖动改分辨率 + 画布保存）
    android.widget.ImageView consoleBtn = new android.widget.ImageView(this);
    consoleBtn.setImageResource(R.drawable.ui_ic_console);
    consoleBtn.setColorFilter(UiTheme.primary(this));
    consoleBtn.setPadding(pad, pad, pad, pad);
    consoleBtn.setContentDescription(getString(R.string.console_entry));
    LinearLayout.LayoutParams conLp = new LinearLayout.LayoutParams(UiTheme.dp(this, 44f), UiTheme.dp(this, 44f));
    conLp.setMarginEnd(UiTheme.dp(this, 8f));
    consoleBtn.setLayoutParams(conLp);
    consoleBtn.setBackground(UiTheme.rippleStroke(UiTheme.surface(this), UiTheme.dp(this, 16f),
      UiTheme.glassBorder(this), UiTheme.strokePx(this, 1f), UiTheme.color(this, R.color.ui_ripple_neutral)));
    consoleBtn.setOnClickListener(v -> startActivity(new Intent(this, ConsoleActivity.class)));
    consoleEntryBtn = consoleBtn;
    consoleEntryBtn.setVisibility(hasSavedDevices() ? View.VISIBLE : View.GONE);
    row.addView(consoleBtn);

    LinearLayout addBtn = new LinearLayout(this);
    addBtn.setOrientation(LinearLayout.HORIZONTAL);
    addBtn.setGravity(Gravity.CENTER);
    addBtn.setPadding(0, 0, 0, 0);
    addBtn.setContentDescription(getString(R.string.ui_add_device));
    LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(UiTheme.dp(this, 44f), UiTheme.dp(this, 44f));
    alp.setMarginEnd(UiTheme.dp(this, 8f));
    addBtn.setLayoutParams(alp);
    addBtn.setBackground(UiTheme.ripple(UiTheme.primary(this), UiTheme.dp(this, 13f), UiTheme.color(this, R.color.ui_primary_pressed)));
    android.widget.ImageView plusIv = new android.widget.ImageView(this);
    plusIv.setImageResource(R.drawable.ui_ic_add);
    plusIv.setColorFilter(UiTheme.color(this, R.color.ui_on_primary));
    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(UiTheme.dp(this, 20f), UiTheme.dp(this, 20f));
    plusIv.setLayoutParams(plp);
    addBtn.addView(plusIv);
    addBtn.setOnClickListener(v -> showQuickAddSheet("", false));
    row.addView(addBtn);

    // 设置按钮（最右侧，描边圆角方块同样 44dp，与添加按钮等大）
    android.widget.ImageView settingsBtn = new android.widget.ImageView(this);
    settingsBtn.setImageResource(R.drawable.ui_ic_settings);
    settingsBtn.setColorFilter(UiTheme.text(this));
    settingsBtn.setPadding(pad, pad, pad, pad);
    settingsBtn.setContentDescription(getString(R.string.set_title));
    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(UiTheme.dp(this, 44f), UiTheme.dp(this, 44f));
    settingsBtn.setLayoutParams(slp);
    settingsBtn.setBackground(UiTheme.rippleStroke(UiTheme.surface(this), UiTheme.dp(this, 16f),
      UiTheme.glassBorder(this), UiTheme.strokePx(this, 1f), UiTheme.color(this, R.color.ui_ripple_neutral)));
    settingsBtn.setOnClickListener(v -> startActivity(new Intent(this, SetActivity.class)));
    row.addView(settingsBtn);
    return row;
  }

  // 筛选 Chips 行已隐藏：保留空实现并确保容器 GONE，数量汇总到标题下方精简副标题
  private void renderFilterChips() {
    if (binding == null || binding.filterChipsContainer == null) return;
    binding.filterChipsContainer.removeAllViews();
    binding.filterChipsContainer.setVisibility(View.GONE);
  }

  private TextView makeStatPill(float marginEndDp) {
    TextView tv = new TextView(this);
    tv.setTextSize(11f);
    tv.setGravity(Gravity.CENTER);
    tv.setSingleLine(true);
    tv.setIncludeFontPadding(false);
    int padH = UiTheme.dp(this, 9f), padV = UiTheme.dp(this, 4f);
    tv.setPadding(padH, padV, padH, padV);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMarginEnd(UiTheme.dp(this, marginEndDp));
    tv.setLayoutParams(lp);
    return tv;
  }

  private void bindStatPill(TextView tv, String label, int count, int bgColor, int labelColor, int numColor, int strokeColor) {
    String numStr = String.valueOf(count);
    String full = label + " " + numStr;
    android.text.SpannableString sp = new android.text.SpannableString(full);
    int numStart = label.length() + 1;
    sp.setSpan(new android.text.style.ForegroundColorSpan(labelColor), 0, label.length(), 0);
    sp.setSpan(new android.text.style.ForegroundColorSpan(numColor), numStart, full.length(), 0);
    sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), numStart, full.length(), 0);
    sp.setSpan(new android.text.style.AbsoluteSizeSpan(12, true), numStart, full.length(), 0);
    tv.setPadding(UiTheme.dp(this, 9f), UiTheme.dp(this, 4f), UiTheme.dp(this, 9f), UiTheme.dp(this, 4f));
    tv.setText(sp);
    tv.setContentDescription(full);
    if (android.os.Build.VERSION.SDK_INT >= 26) tv.setTooltipText(full);
    tv.setBackground(UiTheme.roundStroke(bgColor, UiTheme.dp(this, 8f), strokeColor, UiTheme.strokePx(this, 1f)));
  }

  // 紧凑退化模式：三枚同色系加粗彩色数字（全部深灰、在线绿、投屏靛蓝），无胶囊外框与内边距，宽度极小永不裁切
  private void bindCompactNumberSummary(int total, int online, int casting) {
    String t = String.valueOf(total), o = String.valueOf(online), c = String.valueOf(casting);
    String full = t + " · " + o + " · " + c;
    android.text.SpannableString sp = new android.text.SpannableString(full);
    int p1 = t.length();
    int p2 = p1 + 3;
    int p3 = p2 + o.length();
    int colTotal = UiTheme.text(this), colOnline = UiTheme.success(this), colCast = UiTheme.primaryText(this);
    int colSep = UiTheme.textTertiary(this);
    sp.setSpan(new android.text.style.ForegroundColorSpan(colTotal), 0, p1, 0);
    sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, p1, 0);
    sp.setSpan(new android.text.style.ForegroundColorSpan(colSep), p1, p2, 0);
    sp.setSpan(new android.text.style.ForegroundColorSpan(colOnline), p2, p3, 0);
    sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), p2, p3, 0);
    sp.setSpan(new android.text.style.ForegroundColorSpan(colSep), p3, p3 + 3, 0);
    sp.setSpan(new android.text.style.ForegroundColorSpan(colCast), p3 + 3, full.length(), 0);
    sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), p3 + 3, full.length(), 0);
    sp.setSpan(new android.text.style.AbsoluteSizeSpan(12, true), 0, p1, 0);
    sp.setSpan(new android.text.style.AbsoluteSizeSpan(12, true), p2, p3, 0);
    sp.setSpan(new android.text.style.AbsoluteSizeSpan(12, true), p3 + 3, full.length(), 0);
    sumPillTotal.setPadding(0, UiTheme.dp(this, 3f), 0, UiTheme.dp(this, 3f));
    sumPillTotal.setBackgroundColor(android.graphics.Color.TRANSPARENT);
    sumPillTotal.setText(sp);
    String desc = getString(R.string.ui_filter_all) + " " + t + ", " + getString(R.string.ui_filter_online) + " " + o + ", " + getString(R.string.ui_short_cast) + " " + c;
    sumPillTotal.setContentDescription(desc);
    if (android.os.Build.VERSION.SDK_INT >= 26) sumPillTotal.setTooltipText(desc);
    sumPillTotal.setVisibility(View.VISIBLE);
    sumPillOnline.setVisibility(View.GONE);
    sumPillCast.setVisibility(View.GONE);
  }

  // 按标题列实际可用宽度判断能否完整放下三枚「标签+数字」胶囊：放不下则只显示数量数字，避免文字被挤断
  private void applySummaryPills(boolean force) {
    if (sumPillTotal == null || deviceListAdapter == null) return;
    int totalCount = deviceListAdapter.getCountForFilter(DeviceListAdapter.FILTER_ALL);
    int onlineCount = deviceListAdapter.getCountForFilter(DeviceListAdapter.FILTER_ONLINE);
    int castingCount = deviceListAdapter.getCountForFilter(DeviceListAdapter.FILTER_CASTING);

    android.text.TextPaint pl = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    pl.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 11f, getResources().getDisplayMetrics()));
    android.text.TextPaint pn = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    pn.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, getResources().getDisplayMetrics()));
    pn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);

    String[] labels = { getString(R.string.ui_filter_all), getString(R.string.ui_filter_online), getString(R.string.ui_short_cast) };
    int[] counts = { totalCount, onlineCount, castingCount };
    float neededFullPx = 0;
    for (int i = 0; i < 3; i++) {
      neededFullPx += pl.measureText(labels[i]) + pl.measureText(" ") + pn.measureText(String.valueOf(counts[i]))
        + UiTheme.dp(this, 18f);
    }
    neededFullPx += UiTheme.dp(this, 6f * 2) + getResources().getDisplayMetrics().density * 8f;

    int availPx = headerTitleCol != null ? headerTitleCol.getWidth() : 0;
    boolean compact = availPx > 0 && neededFullPx > availPx;
    if (!force && lastPillCompact != null && lastPillCompact == compact
        && lastPillTotal == totalCount && lastPillOnline == onlineCount && lastPillCast == castingCount) {
      return;
    }
    lastPillCompact = compact;
    lastPillTotal = totalCount;
    lastPillOnline = onlineCount;
    lastPillCast = castingCount;

    if (compact) {
      bindCompactNumberSummary(totalCount, onlineCount, castingCount);
    } else {
      sumPillOnline.setVisibility(View.VISIBLE);
      sumPillCast.setVisibility(View.VISIBLE);
      int okColor = UiTheme.success(this);
      int okBorder = android.graphics.Color.argb(52, android.graphics.Color.red(okColor), android.graphics.Color.green(okColor), android.graphics.Color.blue(okColor));
      bindStatPill(sumPillTotal, labels[0], totalCount,
        UiTheme.surfaceSubtle(this), UiTheme.textSecondary(this), UiTheme.text(this), UiTheme.divider(this));
      bindStatPill(sumPillOnline, labels[1], onlineCount,
        UiTheme.successSoft(this), okColor, okColor, okBorder);
      bindStatPill(sumPillCast, labels[2], castingCount,
        UiTheme.primarySoft(this), UiTheme.primaryText(this), UiTheme.primaryText(this), UiTheme.primaryBorder(this));
    }
    deviceListAdapter.refreshReachability(false);
  }

  private void refreshHeaderSummary() {
    applySummaryPills(false);
    if (consoleEntryBtn != null) {
      consoleEntryBtn.setVisibility(hasSavedDevices() ? View.VISIBLE : View.GONE);
    }
  }

  /** 主页「控制台」入口仅在「我的设备」非空时显示（以数据库已保存设备为准，含未插线的 USB 设备配置）。 */
  private boolean hasSavedDevices() {
    return AppData.dbHelper != null && !AppData.dbHelper.getAll().isEmpty();
  }

  private void refreshEmptyState() {
    // 筛选模式（如「投屏中」为 0）下同样给出空态提示，避免下方一片留白
    boolean empty = AdbTools.devicesList.isEmpty()
      || (deviceListAdapter != null && deviceListAdapter.getItemCount() == 0);
    binding.emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
    binding.devicesList.setVisibility(empty ? View.GONE : View.VISIBLE);
  }

  private LinearLayout activeCardsRow = null;
  private final java.util.Map<String, ItemActiveSessionBinding> activeCardBindings = new java.util.HashMap<>();
  private final java.util.Map<String, String> lastActiveIconSig = new java.util.HashMap<>();
  private String activeCardsKey = "";
  private boolean activeCardsLand = false;
  private boolean activeTotalRateStyled = false;
  private android.animation.ValueAnimator activeSectionAnim = null;
  private boolean activeSectionAnimatingIn = false;
  private boolean activeSectionExpandedState = false;

  private void refreshActiveSessions() {
    List<String> ids = Client.getActiveInstanceUuids();
    if (brandLinkDrawable != null) brandLinkDrawable.setAnimating(!ids.isEmpty());
    if (ids.isEmpty()) {
      if (activeSectionExpandedState) {
        activeSectionExpandedState = false;
        startActiveSectionAnim(false);
      } else if (activeSectionAnim == null && binding.activeSection.getVisibility() != View.GONE) {
        // 非运行态下兜底直接归位（如初始状态）
        clearActiveSectionContent();
        android.view.ViewGroup.LayoutParams lp0 = binding.activeSection.getLayoutParams();
        lp0.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        binding.activeSection.setLayoutParams(lp0);
        binding.activeSection.setAlpha(1f);
        binding.activeSection.setTranslationY(0f);
        binding.activeSection.setVisibility(View.GONE);
      }
      return;
    }

    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    String key = android.text.TextUtils.join(",", ids);
    boolean needExpand = !activeSectionExpandedState;
    activeSectionExpandedState = true;

    // 标题与实时码率原地更新：固定文案与背景只在变化/首次时设置，避免每秒重复分配 Drawable
    String titleText = getString(R.string.ui_active_sessions);
    if (!titleText.contentEquals(binding.activeSectionTitle.getText())) binding.activeSectionTitle.setText(titleText);
    String metaText = getString(R.string.ui_active_sessions_meta_fmt, ids.size());
    if (!metaText.contentEquals(binding.activeSectionMeta.getText())) binding.activeSectionMeta.setText(metaText);
    double totalMbps = 0.0;
    for (String id : ids) {
      top.saymzx.easycontrol.app.client.tools.ClientController cc = Client.getClientController(id);
      if (cc != null) totalMbps += Math.max(0.0, cc.getLiveBitrateMbps());
    }
    String rateText = getString(R.string.ui_total_bitrate_fmt,
      String.format(java.util.Locale.US, "%.1f Mbps", totalMbps));
    if (!rateText.contentEquals(binding.activeTotalRate.getText())) binding.activeTotalRate.setText(rateText);
    if (!activeTotalRateStyled) {
      activeTotalRateStyled = true;
      binding.activeTotalRate.setTextColor(UiTheme.primaryText(this));
      binding.activeTotalRate.setBackground(UiTheme.round(UiTheme.primarySoft(this), UiTheme.dp(this, 9f)));
    }

    // 会话集合或横竖屏变化才重建卡片结构（收起动画播放中若未结束仍复用已有卡片）
    boolean rebuild = activeCardsRow == null || !key.equals(activeCardsKey)
      || land != activeCardsLand || binding.activeSessionsContainer.getChildCount() == 0;
    if (rebuild) rebuildActiveSessionCards(ids, land, key);

    for (String instanceUuid : ids) {
      ItemActiveSessionBinding sb = activeCardBindings.get(instanceUuid);
      if (sb != null) bindActiveCardVisuals(sb, instanceUuid);
    }

    if (needExpand || (activeSectionAnim != null && !activeSectionAnimatingIn)) {
      startActiveSectionAnim(true);
    } else if (activeSectionAnim == null) {
      android.view.ViewGroup.LayoutParams lp = binding.activeSection.getLayoutParams();
      if (lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        binding.activeSection.setLayoutParams(lp);
      }
      binding.activeSection.setVisibility(View.VISIBLE);
      binding.activeSection.setAlpha(1f);
      binding.activeSection.setTranslationY(0f);
    }
  }

  private void rebuildActiveSessionCards(List<String> ids, boolean land, String key) {
    binding.activeSessionsContainer.removeAllViews();
    activeCardBindings.clear();
    lastActiveCardState.clear();
    LinearLayout list = new LinearLayout(this);
    list.setOrientation(LinearLayout.HORIZONTAL);
    android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
    hsv.setHorizontalScrollBarEnabled(false);
    hsv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
    hsv.setClipToPadding(false);
    int rowPad = UiTheme.dp(this, 16f);
    hsv.setPadding(rowPad, 0, rowPad, 0);
    hsv.addView(list, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    activeCardsRow = list;

    for (int i = 0; i < ids.size(); i++) {
      final String instanceUuid = ids.get(i);
      ItemActiveSessionBinding sb = ItemActiveSessionBinding.inflate(getLayoutInflater(), list, false);
      // 宽度完全按内容自适应（WRAP_CONTENT），不固定宽度，避免中间出现空白
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      // 原型 .lc-session-row gap:10px：每张卡之间固定 10dp 左右间距（最后一张也留右间距便于滑出余量）
      lp.rightMargin = UiTheme.dp(this, 10f);
      sb.getRoot().setLayoutParams(lp);

      // 整张卡片本身即「返回画面」入口：点卡片任意位置直接切回全屏，无需单独的放大图标按钮
      sb.getRoot().setOnClickListener(v -> Client.sendAction(instanceUuid, "changeToFull", null, 0));
      sb.chipResolution.setOnClickListener(v -> showSessionResolutionDialog(instanceUuid));
      sb.sessionClose.setOnClickListener(v -> {
        Client.sendAction(instanceUuid, "close", null, 0);
        AppData.uiHandler.postDelayed(this::refreshAll, 600);
      });
      activeCardBindings.put(instanceUuid, sb);
      list.addView(sb.getRoot());
    }
    binding.activeSessionsContainer.addView(hsv);
    activeCardsKey = key;
    activeCardsLand = land;
  }

  private void clearActiveSectionContent() {
    binding.activeSessionsContainer.removeAllViews();
    activeCardsRow = null;
    activeCardBindings.clear();
    lastActiveCardState.clear();
    activeCardsKey = "";
  }

  /** 平滑展开/收起「正在投屏」区块：动画每帧调整高度并推动下方设备列表平滑位移，收起结束后才销毁内容。 */
  private void startActiveSectionAnim(final boolean expand) {
    if (activeSectionAnim != null) {
      activeSectionAnim.cancel();
      activeSectionAnim = null;
    }
    final android.view.View sec = binding.activeSection;
    android.view.ViewGroup.LayoutParams rawLp = sec.getLayoutParams();
    final android.view.ViewGroup.LayoutParams lp = rawLp;

    int prevLaidOutH = sec.getVisibility() == View.VISIBLE ? sec.getHeight() : 0;
    // 同一帧内先以 WRAP_CONTENT 测量目标高度，再立即设回起始高度，不会产生一帧全高闪烁
    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
    sec.setVisibility(View.VISIBLE);
    int parentW = binding.mainScroll.getWidth() > 0 ? binding.mainScroll.getWidth()
      : getResources().getDisplayMetrics().widthPixels;
    sec.measure(
      View.MeasureSpec.makeMeasureSpec(parentW, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    final int targetH = Math.max(sec.getMeasuredHeight(), UiTheme.dp(this, 60f));

    // 首页尚未完成布局或后台恢复阶段直接落定，避免冷启动过度动画
    if (!resumed && expand || parentW <= 0 || targetH <= 0) {
      activeSectionAnimatingIn = expand;
      lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
      sec.setLayoutParams(lp);
      sec.setAlpha(1f);
      sec.setTranslationY(0f);
      if (!expand) {
        sec.setVisibility(View.GONE);
        clearActiveSectionContent();
      } else {
        sec.setVisibility(View.VISIBLE);
      }
      return;
    }

    final int startH = expand ? Math.max(0, Math.min(prevLaidOutH, targetH))
      : (prevLaidOutH > 0 ? prevLaidOutH : targetH);
    final int endH = expand ? targetH : 0;
    final float startAlpha = startH == 0 && expand ? 0f : Math.max(0f, Math.min(1f, sec.getAlpha()));
    final float endAlpha = expand ? 1f : 0f;
    final float startTransY = expand && startH == 0 ? -UiTheme.dp(this, 6f) : sec.getTranslationY();
    final float endTransY = expand ? 0f : -UiTheme.dp(this, 4f);
    activeSectionAnimatingIn = expand;

    lp.height = startH;
    sec.setLayoutParams(lp);
    sec.setAlpha(startAlpha);
    sec.setTranslationY(startTransY);
    sec.setVisibility(View.VISIBLE);

    final android.animation.ValueAnimator anim = android.animation.ValueAnimator.ofFloat(0f, 1f);
    activeSectionAnim = anim;
    anim.setDuration(expand ? 280L : 240L);
    anim.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
    anim.addUpdateListener(av -> {
      float f = (float) av.getAnimatedValue();
      int h = Math.round(startH + (endH - startH) * f);
      lp.height = h;
      sec.setLayoutParams(lp);
      sec.setAlpha(startAlpha + (endAlpha - startAlpha) * f);
      sec.setTranslationY(startTransY + (endTransY - startTransY) * f);
    });
    anim.addListener(new android.animation.AnimatorListenerAdapter() {
      private boolean cancelled = false;
      @Override public void onAnimationCancel(android.animation.Animator animation) {
        cancelled = true;
      }
      @Override public void onAnimationEnd(android.animation.Animator animation) {
        if (activeSectionAnim == anim) activeSectionAnim = null;
        if (cancelled || isFinishing() || isDestroyed()) return;
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        sec.setLayoutParams(lp);
        sec.setAlpha(1f);
        sec.setTranslationY(0f);
        if (expand) {
          sec.setVisibility(View.VISIBLE);
        } else {
          sec.setVisibility(View.GONE);
          clearActiveSectionContent();
        }
      }
    });
    anim.start();
  }

  // 每秒轮询时多数视觉状态并未变化：按状态签名跳过重复的 setText/setBackground（避免每秒无谓重建 drawable）
  private final java.util.HashMap<String, String> lastActiveCardState = new java.util.HashMap<>();

  private void bindActiveCardVisuals(ItemActiveSessionBinding sb, String instanceUuid) {
    Device inst = Client.getDevice(instanceUuid);
    String name = inst != null ? inst.name : getString(R.string.ui_mode_unknown);
    int mode = Client.getCastMode(instanceUuid);
    boolean isMirror = mode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
    String modeShort = inst != null && inst.launcherHosted ? getString(R.string.ui_quick_desktop_cast)
      : isMirror ? getString(R.string.ui_quick_mirror)
      : mode == top.saymzx.easycontrol.app.entity.CastMode.EXTEND ? getString(R.string.ui_quick_extend)
      : getString(R.string.cast_app);
    String currentApp = Client.getCurrentApp(instanceUuid);
    String appLabel = resolveAppLabel(currentApp);

    // 实时码率、实际分辨率、编码格式与软硬解标记：均来自该会话自己的 ClientController（多实例互不串数据）
    top.saymzx.easycontrol.app.client.tools.ClientController cc = Client.getClientController(instanceUuid);
    double mbps = cc != null ? cc.getLiveBitrateMbps() : 0.0;
    String brText = String.format(java.util.Locale.US, "%.1f", mbps) + " Mbps";

    android.util.Pair<Integer, Integer> encVs = cc != null ? cc.getEncodedVideoSize() : null;
    android.util.Pair<Integer, Integer> tgtVs = cc != null ? cc.getTargetDisplaySize() : null;
    String chipRes = (encVs != null && encVs.first != null && encVs.first > 0 && encVs.second != null && encVs.second > 0)
      ? (encVs.first + "×" + encVs.second) : "…";
    boolean resKnown = tgtVs != null && tgtVs.first > 0 && tgtVs.second > 0 && encVs != null && encVs.first > 0 && encVs.second > 0;
    boolean resSame = resKnown && tgtVs.first.equals(encVs.first) && tgtVs.second.equals(encVs.second);
    String chipCodecSig = cc != null ? cc.getLiveCodecDisplayLabel()
      : (inst != null && "h265".equals(inst.getVideoCodec()) ? "H.265" : "H.264");
    boolean chipHwSig = cc == null || cc.isLiveHardwareDecoder();
    boolean launcherSessionSig = inst != null && inst.launcherHosted;
    int uiStateSig = cc != null ? cc.launcherUiState : -1;
    String fgPkgSig = (cc != null && cc.launcherCurrentPkg != null) ? cc.launcherCurrentPkg : String.valueOf(Client.getCurrentApp(instanceUuid));
    // 真实应用图标是异步加载的：图标是否就绪也纳入状态签名，图标到位后下一次轮询会刷新卡片
    boolean iconReadySig = false;
    if (launcherSessionSig && cc != null
        && uiStateSig == top.saymzx.easycontrol.app.client.view.LauncherSmallPanels.S_APP && inst != null) {
      iconReadySig = top.saymzx.easycontrol.app.helper.LauncherBridge.getCachedIconSync(inst, fgPkgSig) != null;
    }
    String stateKey = name + "|" + mode + "|" + modeShort + "|" + appLabel + "|" + brText + "|" + chipRes + "|" + resKnown + "|" + resSame + "|" + chipCodecSig
      + "|" + chipHwSig + "|" + launcherSessionSig + "|" + uiStateSig + "|" + fgPkgSig + "|" + iconReadySig;
    if (stateKey.equals(lastActiveCardState.get(instanceUuid))) return;
    lastActiveCardState.put(instanceUuid, stateKey);

    sb.sessionTitle.setText(!isMirror && mode != top.saymzx.easycontrol.app.entity.CastMode.EXTEND
      && appLabel != null && !appLabel.isEmpty() ? appLabel : name);
    sb.sessionMode.setText(modeShort);
    sb.sessionMode.setTextColor(UiTheme.textSecondary(this));

    sb.chipResolution.setText(chipRes);
    sb.chipResolution.setTypeface(android.graphics.Typeface.MONOSPACE);
    if (resKnown && resSame) {
      sb.chipResolution.setTextColor(UiTheme.success(this));
      sb.chipResolution.setBackground(UiTheme.round(UiTheme.successSoft(this), UiTheme.dp(this, 7f)));
    } else if (resKnown) {
      sb.chipResolution.setTextColor(UiTheme.warning(this));
      sb.chipResolution.setBackground(UiTheme.round(UiTheme.warningSoft(this), UiTheme.dp(this, 7f)));
    } else {
      sb.chipResolution.setTextColor(UiTheme.text(this));
      sb.chipResolution.setBackground(UiTheme.round(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 7f)));
    }

    String codecLabel = cc != null ? cc.getLiveCodecDisplayLabel()
      : (inst != null && "h265".equals(inst.getVideoCodec()) ? "H.265" : "H.264");
    sb.chipCodec.setText(codecLabel);
    sb.chipCodec.setTextColor(UiTheme.primaryText(this));
    sb.chipCodec.setBackground(UiTheme.round(UiTheme.primarySoft(this), UiTheme.dp(this, 7f)));

    boolean hwDec = cc == null || cc.isLiveHardwareDecoder();
    sb.chipHw.setText(hwDec ? R.string.ui_hud_hw : R.string.ui_hud_sw);
    sb.chipHw.setTextColor(UiTheme.textSecondary(this));
    sb.chipHw.setBackground(UiTheme.round(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 7f)));

    sb.sessionRate.setText(getString(R.string.ui_session_rate_fmt, brText));
    sb.sessionRate.setTextSize(11.5f);
    sb.sessionRate.setTextColor(UiTheme.primaryText(this));
    // 卡片图标规则：
    // - 镜像投屏：显示器图标 ui_ic_mirror；
    // - 桌面投屏（launcherHosted）：默认桌面扩展图标 ui_ic_extend；
    // - 桌面投屏前台正在某具体 APP 内（launcherUiState == S_APP）：显示该远端 App 的真实缓存图标，回到桌面主页即恢复默认图标。
    boolean isLauncherSession = inst != null && inst.launcherHosted;
    boolean desktopInApp = false;
    android.graphics.Bitmap cardAppBmp = null;
    if (isLauncherSession && cc != null
        && cc.launcherUiState == top.saymzx.easycontrol.app.client.view.LauncherSmallPanels.S_APP) {
      String fgPkg = (cc.launcherCurrentPkg != null && !cc.launcherCurrentPkg.isEmpty())
        ? cc.launcherCurrentPkg : currentApp;
      cardAppBmp = top.saymzx.easycontrol.app.helper.LauncherBridge.getCachedIconSync(inst, fgPkg);
      desktopInApp = cardAppBmp != null && !cardAppBmp.isRecycled();
      if (!desktopInApp) cardAppBmp = null;
      String sig = instanceUuid + "|launcher|" + cc.launcherUiState + "|" + fgPkg + "|icon=" + desktopInApp;
      if (!sig.equals(lastActiveIconSig.get(instanceUuid))) {
        lastActiveIconSig.put(instanceUuid, sig);
        if (top.saymzx.easycontrol.app.BuildConfig.ENABLE_DEBUG_FEATURE)
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_active_card", "icon state " + sig);
      }
    } else {
      String sig = instanceUuid + "|" + (isLauncherSession ? "launcher_home" : (isMirror ? "mirror" : "other")) + "|ui=" + (cc != null ? cc.launcherUiState : -1);
      if (!sig.equals(lastActiveIconSig.get(instanceUuid))) {
        lastActiveIconSig.put(instanceUuid, sig);
        if (top.saymzx.easycontrol.app.BuildConfig.ENABLE_DEBUG_FEATURE)
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_active_card", "icon state " + sig);
      }
    }
    boolean showRealAppIcon = desktopInApp;
    android.view.ViewGroup.LayoutParams iconLp = sb.sessionIcon.getLayoutParams();
    if (showRealAppIcon) {
      sb.sessionLiveTag.setVisibility(View.GONE);
      if (iconLp != null) {
        iconLp.width = UiTheme.dp(this, 30f); iconLp.height = UiTheme.dp(this, 30f);
        sb.sessionIcon.setLayoutParams(iconLp);
      }
      sb.sessionIcon.setImageBitmap(cardAppBmp);
      sb.sessionIcon.clearColorFilter();
      android.graphics.drawable.GradientDrawable appThumbBg = new android.graphics.drawable.GradientDrawable();
      appThumbBg.setColor(UiTheme.surfaceSubtle(this));
      appThumbBg.setCornerRadius(UiTheme.dp(this, 12f));
      sb.sessionIconBox.setBackground(appThumbBg);
    } else {
      sb.sessionLiveTag.setVisibility(View.GONE);
      if (iconLp != null) {
        iconLp.width = UiTheme.dp(this, 22f); iconLp.height = UiTheme.dp(this, 22f);
        sb.sessionIcon.setLayoutParams(iconLp);
      }
      // Soft UI 图标底：浅蓝柔光圆角底 + 细描边 + 主题蓝线性图标，与设备卡片图标同语言
      sb.sessionIconBox.setBackground(UiTheme.roundStroke(UiTheme.primarySoft(this), UiTheme.dp(this, 12f),
        UiTheme.primaryBorder(this), UiTheme.strokePx(this, 1f)));
      int fallbackIcon = isMirror ? R.drawable.ui_ic_session_mirror
        : (isLauncherSession || mode == top.saymzx.easycontrol.app.entity.CastMode.EXTEND)
          ? R.drawable.ui_ic_small_win : R.drawable.ui_ic_session_apps;
      sb.sessionIcon.setImageResource(fallbackIcon);
      sb.sessionIcon.setColorFilter(UiTheme.primary(this));
    }
    sb.getRoot().setBackground(UiTheme.cardRipple(this,
      isMirror ? UiTheme.primaryBorder(this) : UiTheme.divider(this), UiTheme.strokePx(this, 1f)));
    // 右上角关闭按钮：次要色小图标 + 无边涟漪，弱化视觉噪音不抢主操作
    sb.sessionClose.setColorFilter(UiTheme.textSecondary(this));
    sb.sessionClose.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    UiButtons.applyPressFeedback(sb.sessionClose, 0.92f);
  }

  // 点击正在投屏卡片的分辨率胶囊：弹框展示目标分辨率与编码分辨率（后台实时拉取一次目标屏尺寸）
  private void showSessionResolutionDialog(String instanceUuid) {
    top.saymzx.easycontrol.app.client.tools.ClientController cc = Client.getClientController(instanceUuid);
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.ui_session_res_dialog_title))
      .setCloseVisible(true);

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = UiTheme.dp(this, 16f);
    root.setPadding(pad, UiTheme.dp(this, 4f), pad, UiTheme.dp(this, 8f));

    // 目标分辨率卡片
    LinearLayout targetBox = new LinearLayout(this);
    targetBox.setOrientation(LinearLayout.VERTICAL);
    int boxPad = UiTheme.dp(this, 14f);
    targetBox.setPadding(boxPad, UiTheme.dp(this, 12f), boxPad, UiTheme.dp(this, 12f));
    targetBox.setBackground(UiTheme.round(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 12f)));
    TextView targetLabel = new TextView(this);
    targetLabel.setText(R.string.ui_session_res_target);
    targetLabel.setTextSize(13f);
    targetLabel.setTextColor(UiTheme.textSecondary(this));
    TextView targetVal = new TextView(this);
    targetVal.setTypeface(android.graphics.Typeface.MONOSPACE);
    targetVal.setTextSize(22f);
    targetVal.setTextColor(UiTheme.text(this));
    targetVal.setPadding(0, UiTheme.dp(this, 4f), 0, 0);
    TextView targetHint = new TextView(this);
    targetHint.setText(R.string.ui_session_res_target_hint);
    targetHint.setTextSize(11.5f);
    targetHint.setTextColor(UiTheme.textSecondary(this));
    targetHint.setPadding(0, UiTheme.dp(this, 4f), 0, 0);
    targetBox.addView(targetLabel);
    targetBox.addView(targetVal);
    targetBox.addView(targetHint);
    root.addView(targetBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    // 编码分辨率卡片
    LinearLayout encBox = new LinearLayout(this);
    encBox.setOrientation(LinearLayout.VERTICAL);
    encBox.setPadding(boxPad, UiTheme.dp(this, 12f), boxPad, UiTheme.dp(this, 12f));
    encBox.setBackground(UiTheme.round(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 12f)));
    TextView encLabel = new TextView(this);
    encLabel.setText(R.string.ui_session_res_encoded);
    encLabel.setTextSize(13f);
    encLabel.setTextColor(UiTheme.textSecondary(this));
    TextView encVal = new TextView(this);
    encVal.setTypeface(android.graphics.Typeface.MONOSPACE);
    encVal.setTextSize(22f);
    encVal.setTextColor(UiTheme.text(this));
    encVal.setPadding(0, UiTheme.dp(this, 4f), 0, 0);
    TextView encHint = new TextView(this);
    encHint.setText(R.string.ui_session_res_encoded_hint);
    encHint.setTextSize(11.5f);
    encHint.setTextColor(UiTheme.textSecondary(this));
    encHint.setPadding(0, UiTheme.dp(this, 4f), 0, 0);
    encBox.addView(encLabel);
    encBox.addView(encVal);
    encBox.addView(encHint);
    LinearLayout.LayoutParams encLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    encLp.topMargin = UiTheme.dp(this, 10f);
    root.addView(encBox, encLp);

    TextView statusTv = new TextView(this);
    statusTv.setTextSize(12.5f);
    statusTv.setGravity(Gravity.CENTER);
    statusTv.setPadding(pad, UiTheme.dp(this, 10f), pad, UiTheme.dp(this, 2f));
    root.addView(statusTv);

    final Runnable[] refreshRef = new Runnable[1];
    refreshRef[0] = () -> {
      top.saymzx.easycontrol.app.client.tools.ClientController c = Client.getClientController(instanceUuid);
      android.util.Pair<Integer, Integer> tv = c != null ? c.getTargetDisplaySize() : null;
      android.util.Pair<Integer, Integer> ev = c != null ? c.getEncodedVideoSize() : null;
      String loading = getString(R.string.ui_session_res_loading);
      targetVal.setText(tv != null && tv.first > 0 ? (tv.first + " × " + tv.second) : loading);
      encVal.setText(ev != null && ev.first > 0 ? (ev.first + " × " + ev.second) : loading);
      boolean known = tv != null && tv.first > 0 && ev != null && ev.first > 0;
      if (!known) {
        statusTv.setText(loading);
        statusTv.setTextColor(UiTheme.textSecondary(this));
      } else {
        boolean same = tv.first.equals(ev.first) && tv.second.equals(ev.second);
        statusTv.setText(same ? R.string.ui_session_res_same : R.string.ui_session_res_diff);
        statusTv.setTextColor(same ? UiTheme.success(this) : UiTheme.warning(this));
        targetVal.setTextColor(same ? UiTheme.success(this) : UiTheme.warning(this));
        encVal.setTextColor(same ? UiTheme.success(this) : UiTheme.warning(this));
      }
    };

    sheet.setContentView(root);
    sheet.addButton(getString(android.R.string.ok), UiBottomSheetDialog.BUTTON_PRIMARY, (Runnable) null);
    final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    final Runnable pollOnce = () -> { if (sheet.isShowing()) refreshRef[0].run(); };
    sheet.setOnDismissListener(d -> {
      handler.removeCallbacks(pollOnce);
    });
    refreshRef[0].run();
    sheet.show();
    if (cc != null) cc.refreshTargetDisplaySizeAsync(refreshRef[0]);
    // 前两次稍密集刷新，之后每 2 秒刷新一次，旋转屏幕或调整虚拟屏分辨率时弹框也能同步
    handler.postDelayed(pollOnce, 500L);
    handler.postDelayed(pollOnce, 1300L);
    handler.postDelayed(new Runnable() {
      @Override public void run() {
        if (!sheet.isShowing()) return;
        refreshRef[0].run();
        handler.postDelayed(this, 2000L);
      }
    }, 3300L);
  }

  // 列表穿透顶栏与状态栏：mainScroll 铺满整个屏幕（含状态栏与顶栏下方），顶栏悬浮在最上层
  private android.widget.FrameLayout mainHeaderStage;

  private void setupEdgeToEdgeHeader() {
    LinearLayout root = binding.getRoot();
    root.setTag(R.id.ui_tag_edge_top, Boolean.TRUE);
    root.setPadding(root.getPaddingLeft(), 0, root.getPaddingRight(), root.getPaddingBottom());

    mainHeaderStage = new android.widget.FrameLayout(this);
    root.removeAllViews();
    root.addView(mainHeaderStage, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    mainHeaderStage.addView(binding.mainScroll, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    android.widget.FrameLayout.LayoutParams headerLp = new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    headerLp.gravity = Gravity.TOP;
    mainHeaderStage.addView(binding.topBarContainer, headerLp);

    binding.topBarContainer.setBackground(UiTheme.headerScrim(this));
    // 空白区域不拦截触摸：顶栏下方空白处也能直接上下滑动列表
    binding.mainScroll.setClipToPadding(false);
    updateMainHeaderInsets();
    binding.topBarContainer.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
      if (bottom - top != oldBottom - oldTop) updateMainHeaderInsets();
    });
  }

  private void updateMainHeaderInsets() {
    if (binding == null) return;
    int sbH = UiTheme.statusBarHeight(this);
    int padL = UiTheme.dp(this, 8f), padR = UiTheme.dp(this, 6f);
    binding.topBarContainer.setPadding(padL, sbH, padR, 0);
    binding.topBarContainer.setBackground(UiTheme.headerScrim(this));
    int measuredH = binding.topBarContainer.getHeight();
    int headerH = measuredH > sbH ? measuredH : (sbH + (homeHeaderRow != null ? homeHeaderRow.getLayoutParams().height : UiTheme.dp(this, 70f)));
    if (headerH < sbH) headerH = sbH + UiTheme.dp(this, 70f);
    binding.mainScroll.setPadding(binding.mainScroll.getPaddingLeft(), headerH,
      binding.mainScroll.getPaddingRight(), binding.mainScroll.getPaddingBottom());
  }

  private void applyResponsiveLayout() {
    if (binding == null) return;
    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    if (homeHeaderRow != null) {
      android.view.ViewGroup.LayoutParams lp = homeHeaderRow.getLayoutParams();
      if (lp != null) { lp.height = UiTheme.dp(this, 70f); homeHeaderRow.setLayoutParams(lp); }
    }
    updateMainHeaderInsets();
    if (deviceListAdapter != null) deviceListAdapter.applyGridLayout(binding.devicesList);
    refreshActiveSessions();
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    applyResponsiveLayout();
  }

  // 把单应用包名解析为主控本机可读的应用名（带缓存），让「正在投屏」列表一眼区分多个单应用会话
  private final java.util.Map<String, String> appLabelCache = new java.util.HashMap<>();

  private String resolveAppLabel(String pkg) {
    if (pkg == null || pkg.isEmpty()) return "";
    String cached = appLabelCache.get(pkg);
    if (cached != null) return cached;
    String label = pkg;
    try {
      android.content.pm.ApplicationInfo info = getPackageManager().getApplicationInfo(pkg, 0);
      CharSequence cs = getPackageManager().getApplicationLabel(info);
      if (cs != null && cs.length() > 0) label = cs.toString();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    appLabelCache.put(pkg, label);
    return label;
  }

  // ===== 快速添加设备底部抽屉（无线 ADB / 本机 USB + 局域网扫描） =====

  private void showQuickAddSheet(String prefillAddress, boolean autoStartScan) {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.ui_add_device))
      .setSubtitle(getString(R.string.ui_add_sheet_subtitle))
      .setCloseVisible(true);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);

    // 原型顺序：0=端口直连（传统 TCP 5555） 1=无线调试（原生 TLS 配对码） 2=本机 USB
    UiSegmentedControl segments = new UiSegmentedControl(this)
      .setSegments(new String[]{getString(R.string.ui_add_tab_wifi), getString(R.string.ui_add_tab_pair), getString(R.string.ui_add_tab_usb)});
    LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    segLp.bottomMargin = UiTheme.dp(this, 14f);
    segments.setLayoutParams(segLp);
    root.addView(segments);

    // ===== 无线容器 =====
    LinearLayout wifiBox = new LinearLayout(this);
    wifiBox.setOrientation(LinearLayout.VERTICAL);
    wifiBox.setVisibility(View.VISIBLE);
    SettingInputRow nameInput = new SettingInputRow(this).setTitle(getString(R.string.ui_name_optional));
    nameInput.setHint(getString(R.string.ui_name_default_hint));
    SettingInputRow addressInput = new SettingInputRow(this).setTitle(getString(R.string.ui_address_required))
      .setText(prefillAddress).setHint(getString(R.string.ui_address_hint));
    addressInput.inputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    SettingInputRow portInput = new SettingInputRow(this).setTitle(getString(R.string.ui_port_label))
      .setText("5555").numeric(false);

    TextView tip = new TextView(this);
    tip.setText(R.string.ui_quick_add_tip);
    tip.setTextSize(12f);
    tip.setTextColor(UiTheme.textSecondary(this));
    tip.setLineSpacing(2f, 1f);
    LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    tipLp.bottomMargin = UiTheme.dp(this, 8f);
    tip.setLayoutParams(tipLp);
    wifiBox.addView(tip);

    wifiBox.addView(nameInput);
    wifiBox.addView(addressInput);
    wifiBox.addView(portInput);

    // 扫描行：扫描按钮 + 进度圈 + 状态文案
    LinearLayout scanBar = new LinearLayout(this);
    scanBar.setOrientation(LinearLayout.HORIZONTAL);
    scanBar.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams scanBarLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    scanBarLp.topMargin = UiTheme.dp(this, 8f);
    scanBar.setLayoutParams(scanBarLp);
    TextView scanBtn = UiButtons.create(this, getString(R.string.ui_scan_lan), UiButtons.SECONDARY, null);
    scanBtn.setLayoutParams(new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 38f)));
    scanBar.addView(scanBtn);
    ProgressBar progress = new ProgressBar(this);
    LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(
      UiTheme.dp(this, 24f), UiTheme.dp(this, 24f));
    progLp.setMarginStart(UiTheme.dp(this, 12f));
    progress.setLayoutParams(progLp);
    progress.setIndeterminate(true);
    progress.setVisibility(View.GONE);
    scanBar.addView(progress);
    TextView scanStatus = new TextView(this);
    scanStatus.setTextSize(12f);
    scanStatus.setTextColor(UiTheme.textSecondary(this));
    LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    stLp.setMarginStart(UiTheme.dp(this, 10f));
    scanStatus.setLayoutParams(stLp);
    scanBar.addView(scanStatus);
    wifiBox.addView(scanBar);

    LinearLayout scanResults = new LinearLayout(this);
    scanResults.setOrientation(LinearLayout.VERTICAL);
    wifiBox.addView(scanResults);

    // ===== 配对码容器（Android 11+ 原生无线调试随机 TLS 端口） =====
    final boolean pairSupported = top.saymzx.easycontrol.app.adb.AdbWirelessPair.isSystemSupported();
    final boolean selfPairSupported = android.os.Build.VERSION.SDK_INT >= 30 && pairSupported;
    LinearLayout pairBox = new LinearLayout(this);
    pairBox.setOrientation(LinearLayout.VERTICAL);
    pairBox.setVisibility(View.GONE);

    // 配对目标：0=局域网设备（原配对表单） 1=这台手机（本机，跳设置页内配对）
    UiSegmentedControl pairTargetSeg = new UiSegmentedControl(this)
      .setSegments(new String[]{getString(R.string.self_pair_target_lan), getString(R.string.self_pair_target_self)});
    LinearLayout.LayoutParams targetSegLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    targetSegLp.bottomMargin = UiTheme.dp(this, 12f);
    pairBox.addView(pairTargetSeg, targetSegLp);

    // 支持时展示的表单容器；不支持时整体隐藏，避免用户填完后才被告知不支持
    LinearLayout pairFormBox = new LinearLayout(this);
    pairFormBox.setOrientation(LinearLayout.VERTICAL);
    pairFormBox.setVisibility(pairSupported ? View.VISIBLE : View.GONE);

    // 「这台手机（本机）」引导卡片：说明设置页内配对流程与悬浮窗权限状态
    LinearLayout selfPairBox = new LinearLayout(this);
    selfPairBox.setOrientation(LinearLayout.VERTICAL);
    selfPairBox.setVisibility(View.GONE);

    LinearLayout selfCard = new LinearLayout(this);
    selfCard.setOrientation(LinearLayout.VERTICAL);
    selfCard.setPadding(UiTheme.dp(this, 14f), UiTheme.dp(this, 13f), UiTheme.dp(this, 14f), UiTheme.dp(this, 13f));
    selfCard.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 14f),
      UiTheme.divider(this), UiTheme.strokePx(this, 1f)));
    TextView selfTitle = new TextView(this);
    selfTitle.setText(R.string.self_pair_card_title);
    selfTitle.setTextSize(15f);
    selfTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    selfTitle.setTextColor(UiTheme.text(this));
    selfCard.addView(selfTitle);
    TextView selfSub = new TextView(this);
    selfSub.setText(R.string.self_pair_card_sub);
    selfSub.setTextSize(12f);
    selfSub.setTextColor(UiTheme.primaryText(this));
    LinearLayout.LayoutParams selfSubLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    selfSubLp.topMargin = UiTheme.dp(this, 3f);
    selfCard.addView(selfSub, selfSubLp);

    int[] stepRes = {R.string.self_pair_step_a, R.string.self_pair_step_b, R.string.self_pair_step_c};
    for (int sRes : stepRes) {
      TextView stepTv = new TextView(this);
      stepTv.setText(sRes);
      stepTv.setTextSize(12.5f);
      stepTv.setTextColor(UiTheme.textSecondary(this));
      stepTv.setLineSpacing(2f, 1.12f);
      LinearLayout.LayoutParams stepLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      stepLp.topMargin = UiTheme.dp(this, 9f);
      selfCard.addView(stepTv, stepLp);
    }

    LinearLayout permRow = new LinearLayout(this);
    permRow.setOrientation(LinearLayout.HORIZONTAL);
    permRow.setGravity(Gravity.CENTER_VERTICAL);
    permRow.setPadding(UiTheme.dp(this, 12f), UiTheme.dp(this, 10f), UiTheme.dp(this, 12f), UiTheme.dp(this, 10f));
    permRow.setBackground(UiTheme.round(UiTheme.surface(this), UiTheme.dp(this, 11f)));
    LinearLayout.LayoutParams permRowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    permRowLp.topMargin = UiTheme.dp(this, 12f);
    permRow.setLayoutParams(permRowLp);
    TextView permLabel = new TextView(this);
    permLabel.setText(R.string.self_pair_perm_label);
    permLabel.setTextSize(12f);
    permLabel.setTextColor(UiTheme.text(this));
    permRow.addView(permLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    TextView permState = new TextView(this);
    permState.setTextSize(12f);
    permState.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    permRow.addView(permState);
    Runnable refreshPermRow = () -> {
      boolean ok = top.saymzx.easycontrol.app.ui.FloatPermissionHelper.hasFloatPermission(this);
      permState.setText(ok ? R.string.self_pair_perm_ok : R.string.self_pair_perm_go);
      permState.setTextColor(ok ? UiTheme.success(this) : UiTheme.warning(this));
    };
    refreshPermRow.run();
    permRow.setOnClickListener(v -> {
      if (!top.saymzx.easycontrol.app.ui.FloatPermissionHelper.hasFloatPermission(this)) {
        top.saymzx.easycontrol.app.ui.FloatPermissionHelper.showIfNeeded(this, "pair", refreshPermRow::run);
      }
    });
    selfCard.addView(permRow, permRowLp);

    if (!selfPairSupported) {
      TextView unsTv = new TextView(this);
      unsTv.setText(R.string.self_pair_unsupported_ver);
      unsTv.setTextSize(12.5f);
      unsTv.setTextColor(UiTheme.error(this));
      LinearLayout.LayoutParams unsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      unsLp.topMargin = UiTheme.dp(this, 10f);
      selfCard.addView(unsTv, unsLp);
    }
    selfPairBox.addView(selfCard);
    selfPairBox.post(refreshPermRow);

    // 原型：信息提示条（蓝色 Soft 底）
    TextView pairCallout = new TextView(this);
    pairCallout.setText(R.string.ui_pair_info_callout);
    pairCallout.setTextSize(12.5f);
    pairCallout.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    pairCallout.setTextColor(UiTheme.primaryText(this));
    int cPadH = UiTheme.dp(this, 12f);
    pairCallout.setPadding(cPadH, UiTheme.dp(this, 10f), cPadH, UiTheme.dp(this, 10f));
    pairCallout.setBackground(UiTheme.round(UiTheme.primarySoft(this), UiTheme.dp(this, 12f)));
    LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    pcLp.bottomMargin = UiTheme.dp(this, 12f);
    pairCallout.setLayoutParams(pcLp);
    pairFormBox.addView(pairCallout);

    TextView pairTip = new TextView(this);
    pairTip.setText(R.string.ui_pair_tip);
    pairTip.setTextSize(12f);
    pairTip.setTextColor(UiTheme.textSecondary(this));
    pairTip.setLineSpacing(2f, 1f);
    LinearLayout.LayoutParams pairTipLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    pairTipLp.bottomMargin = UiTheme.dp(this, 8f);
    pairTip.setLayoutParams(pairTipLp);
    pairFormBox.addView(pairTip);

    SettingInputRow pairNameInput = new SettingInputRow(this).setTitle(getString(R.string.ui_name_optional))
      .setHint(getString(R.string.ui_name_default_hint));
    SettingInputRow pairTargetInput = new SettingInputRow(this).setTitle(getString(R.string.ui_pair_target_title))
      .setHint(getString(R.string.ui_pair_target_hint));
    pairTargetInput.inputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    SettingInputRow pairCodeInput = new SettingInputRow(this).setTitle(getString(R.string.ui_pair_code_title))
      .setHint(getString(R.string.ui_pair_code_hint)).numeric(false).setMonospace(true);
    // 配对码右侧「粘贴」小按钮：从剪贴板提取 4~8 位数字填入
    TextView pasteBtn = UiButtons.create(this, getString(R.string.ui_paste), UiButtons.SOFT, null);
    pasteBtn.setTextSize(12f);
    pasteBtn.setPadding(UiTheme.dp(this, 10f), 0, UiTheme.dp(this, 10f), 0);
    LinearLayout.LayoutParams pasteLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 34f));
    pasteBtn.setLayoutParams(pasteLp);
    pasteBtn.setOnClickListener(v -> {
      try {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        CharSequence clip = (cm != null && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0)
          ? cm.getPrimaryClip().getItemAt(0).coerceToText(this) : null;
        String code = null;
        if (clip != null) {
          java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b(\\d{4,8})\\b").matcher(clip.toString());
          if (m.find()) code = m.group(1);
        }
        if (code != null) {
          pairCodeInput.setText(code);
          pairCodeInput.setError(null);
          Toast.makeText(this, R.string.ui_pair_paste_done, Toast.LENGTH_SHORT).show();
        } else {
          Toast.makeText(this, R.string.ui_pair_paste_empty, Toast.LENGTH_SHORT).show();
        }
      } catch (Exception e) {
        Toast.makeText(this, R.string.ui_pair_paste_empty, Toast.LENGTH_SHORT).show();
      }
    });
    pairCodeInput.addRightWidget(pasteBtn);
    // 连接端口默认由后台自动发现，普通用户无需填写；收进默认收起的高级选项中用于极端网络兜底
    SettingInputRow pairConnPortInput = new SettingInputRow(this).setTitle(getString(R.string.ui_pair_conn_port_title))
      .setHint(getString(R.string.ui_pair_manual_port_hint)).numeric(false);
    pairConnPortInput.setVisibility(View.GONE);

    // 折叠栏：浅灰圆角整行可点 + 右侧箭头（收起朝右，展开朝下旋转）
    LinearLayout manualToggleBar = new LinearLayout(this);
    manualToggleBar.setOrientation(LinearLayout.HORIZONTAL);
    manualToggleBar.setGravity(Gravity.CENTER_VERTICAL);
    int barPadH = UiTheme.dp(this, 12f);
    int barPadV = UiTheme.dp(this, 11f);
    manualToggleBar.setPadding(barPadH, barPadV, barPadH, barPadV);
    manualToggleBar.setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 10f),
      UiTheme.color(this, R.color.ui_ripple_neutral)));
    LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    barLp.topMargin = UiTheme.dp(this, 4f);
    barLp.bottomMargin = UiTheme.dp(this, 6f);
    manualToggleBar.setLayoutParams(barLp);

    TextView manualLabel = new TextView(this);
    manualLabel.setText(R.string.ui_pair_manual_port_toggle);
    manualLabel.setTextSize(13f);
    manualLabel.setTextColor(UiTheme.text(this));
    manualLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    manualToggleBar.addView(manualLabel);

    android.widget.ImageView manualArrow = new android.widget.ImageView(this);
    manualArrow.setImageResource(R.drawable.ui_ic_chevron_right);
    manualArrow.setColorFilter(UiTheme.textSecondary(this));
    LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(
      UiTheme.dp(this, 18f), UiTheme.dp(this, 18f));
    manualArrow.setLayoutParams(arrowLp);
    manualToggleBar.addView(manualArrow);

    manualToggleBar.setOnClickListener(v -> {
      boolean show = pairConnPortInput.getVisibility() != View.VISIBLE;
      pairConnPortInput.setVisibility(show ? View.VISIBLE : View.GONE);
      manualArrow.animate().rotation(show ? 90f : 0f).setDuration(150).start();
      if (!show) pairConnPortInput.setText("");
      else {
        // 展开后内容变高，自动把新出现的输入框滚入可视区域，避免藏在底部按钮上方视野外
        pairConnPortInput.postDelayed(() -> {
          android.view.ViewParent parent = pairBox.getParent();
          while (parent != null && !(parent instanceof android.widget.ScrollView)) parent = parent.getParent();
          if (parent instanceof android.widget.ScrollView) {
            android.widget.ScrollView sv = (android.widget.ScrollView) parent;
            android.graphics.Rect rect = new android.graphics.Rect();
            pairConnPortInput.getDrawingRect(rect);
            rect.bottom += UiTheme.dp(this, 52f);
            sv.requestChildRectangleOnScreen(pairConnPortInput, rect, false);
          }
        }, 180);
      }
    });
    pairFormBox.addView(pairNameInput);
    pairFormBox.addView(pairTargetInput);
    pairFormBox.addView(pairCodeInput);

    // mDNS 自动发现卡片（原型：圆角浅灰卡片 + 说明 + 右侧「自动搜索」按钮）
    LinearLayout mdnsCard = new LinearLayout(this);
    mdnsCard.setOrientation(LinearLayout.HORIZONTAL);
    mdnsCard.setGravity(Gravity.CENTER_VERTICAL);
    mdnsCard.setPadding(UiTheme.dp(this, 13f), UiTheme.dp(this, 11f), UiTheme.dp(this, 12f), UiTheme.dp(this, 11f));
    mdnsCard.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 13f),
      UiTheme.divider(this), UiTheme.strokePx(this, 1f)));
    LinearLayout.LayoutParams mCardLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    mCardLp.setMargins(0, UiTheme.dp(this, 4f), 0, UiTheme.dp(this, 10f));
    mdnsCard.setLayoutParams(mCardLp);
    LinearLayout mdnsTextCol = new LinearLayout(this);
    mdnsTextCol.setOrientation(LinearLayout.VERTICAL);
    TextView mdnsTitle = new TextView(this);
    mdnsTitle.setText(R.string.ui_mdns_title);
    mdnsTitle.setTextSize(13.5f);
    mdnsTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    mdnsTitle.setTextColor(UiTheme.text(this));
    mdnsTextCol.addView(mdnsTitle);
    TextView mdnsSub = new TextView(this);
    mdnsSub.setText(R.string.ui_mdns_sub);
    mdnsSub.setTextSize(11.5f);
    mdnsSub.setTextColor(UiTheme.textSecondary(this));
    mdnsSub.setPadding(0, UiTheme.dp(this, 3f), 0, 0);
    mdnsTextCol.addView(mdnsSub);
    mdnsCard.addView(mdnsTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    final top.saymzx.easycontrol.app.adb.AdbMdns[] autoMdnsRef = new top.saymzx.easycontrol.app.adb.AdbMdns[1];
    TextView mdnsBtn = UiButtons.create(this, getString(R.string.ui_mdns_search), UiButtons.SOFT, null);
    mdnsBtn.setTextSize(12f);
    mdnsBtn.setPadding(UiTheme.dp(this, 11f), 0, UiTheme.dp(this, 11f), 0);
    mdnsBtn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 38f)));
    mdnsBtn.setOnClickListener(v -> {
      if (autoMdnsRef[0] != null) { autoMdnsRef[0].stop(); autoMdnsRef[0] = null; }
      mdnsSub.setText(R.string.ui_scanning);
      top.saymzx.easycontrol.app.adb.AdbMdns m = new top.saymzx.easycontrol.app.adb.AdbMdns(
        AppData.applicationContext, 6000, new top.saymzx.easycontrol.app.adb.AdbMdns.Callback() {
        @Override public void onFound(String connectIp, Integer connectPort, String pairIp, Integer pairPort) {
          AppData.uiHandler.post(() -> {
            if (!sheet.isShowing()) return;
            String ip = pairIp != null ? pairIp : connectIp;
            Integer port = pairPort != null ? pairPort : connectPort;
            if (ip != null && port != null && pairIp != null) {
              pairTargetInput.setText(ip + ":" + port);
              pairTargetInput.setError(null);
              mdnsSub.setText(getString(R.string.ui_mdns_found_fmt, ip, port));
            }
          });
        }
        @Override public void onDone(boolean foundAny) {
          AppData.uiHandler.post(() -> {
            if (!sheet.isShowing()) return;
            autoMdnsRef[0] = null;
            mdnsBtn.setText(R.string.ui_mdns_search);
            if (!foundAny || pairTargetInput.getText().trim().isEmpty()) {
              mdnsSub.setText(R.string.ui_mdns_auto_not_found);
              Toast.makeText(MainActivity.this, R.string.ui_mdns_auto_not_found, Toast.LENGTH_SHORT).show();
            }
          });
        }
      });
      autoMdnsRef[0] = m;
      mdnsBtn.setText(R.string.loading_text);
      m.start();
    });
    mdnsCard.addView(mdnsBtn);
    pairFormBox.addView(mdnsCard);

    pairFormBox.addView(manualToggleBar);
    pairFormBox.addView(pairConnPortInput);

    LinearLayout pairStatusBar = new LinearLayout(this);
    pairStatusBar.setOrientation(LinearLayout.HORIZONTAL);
    pairStatusBar.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams pairStatusLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    pairStatusLp.topMargin = UiTheme.dp(this, 8f);
    pairStatusBar.setLayoutParams(pairStatusLp);
    ProgressBar pairProgress = new ProgressBar(this);
    LinearLayout.LayoutParams pairProgLp = new LinearLayout.LayoutParams(
      UiTheme.dp(this, 22f), UiTheme.dp(this, 22f));
    pairProgLp.setMarginEnd(UiTheme.dp(this, 10f));
    pairProgress.setLayoutParams(pairProgLp);
    pairProgress.setIndeterminate(true);
    pairProgress.setVisibility(View.GONE);
    pairStatusBar.addView(pairProgress);
    TextView pairStatus = new TextView(this);
    pairStatus.setTextSize(12f);
    pairStatus.setTextColor(UiTheme.textSecondary(this));
    pairStatus.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    pairStatusBar.addView(pairStatus);
    pairFormBox.addView(pairStatusBar);
    pairBox.addView(pairFormBox);
    pairBox.addView(selfPairBox);

    // 不支持配对码时的提示卡片：说明原因并引导使用端口直连或 USB 连接
    LinearLayout pairUnsupportedBox = new LinearLayout(this);
    pairUnsupportedBox.setOrientation(LinearLayout.VERTICAL);
    int uPad = UiTheme.dp(this, 16f);
    pairUnsupportedBox.setPadding(uPad, uPad, uPad, uPad);
    pairUnsupportedBox.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 12f),
      UiTheme.divider(this), UiTheme.strokePx(this, 0.5f)));
    pairUnsupportedBox.setVisibility(pairSupported ? View.GONE : View.VISIBLE);

    TextView unTitle = new TextView(this);
    unTitle.setText(R.string.ui_pair_unsupported_title);
    unTitle.setTextSize(16f);
    unTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    unTitle.setTextColor(UiTheme.text(this));
    pairUnsupportedBox.addView(unTitle);

    TextView unMsg = new TextView(this);
    unMsg.setText(R.string.ui_pair_unsupported_msg);
    unMsg.setTextSize(13f);
    unMsg.setTextColor(UiTheme.textSecondary(this));
    unMsg.setLineSpacing(3f, 1.1f);
    LinearLayout.LayoutParams unMsgLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    unMsgLp.topMargin = UiTheme.dp(this, 10f);
    unMsg.setLayoutParams(unMsgLp);
    pairUnsupportedBox.addView(unMsg);
    pairBox.addView(pairUnsupportedBox);

    final top.saymzx.easycontrol.app.adb.AdbMdns[] mdnsRef = new top.saymzx.easycontrol.app.adb.AdbMdns[1];

    // ===== USB 容器 =====
    LinearLayout usbBox = new LinearLayout(this);
    usbBox.setOrientation(LinearLayout.VERTICAL);
    usbBox.setVisibility(View.GONE);
    TextView usbHint = new TextView(this);
    usbHint.setText(R.string.ui_usb_hint);
    usbHint.setTextSize(13f);
    usbHint.setTextColor(UiTheme.textSecondary(this));
    usbBox.addView(usbHint);
    LinearLayout usbList = new LinearLayout(this);
    usbList.setOrientation(LinearLayout.VERTICAL);
    LinearLayout.LayoutParams usbListLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    usbListLp.topMargin = UiTheme.dp(this, 10f);
    usbList.setLayoutParams(usbListLp);
    usbBox.addView(usbList);

    Runnable refreshUsbList = () -> {
      usbList.removeAllViews();
      int shown = 0;
      if (AppData.usbManager != null) {
        for (UsbDevice usbDevice : AppData.usbManager.getDeviceList().values()) {
          if (usbDevice == null) continue;
          final UsbDevice finalUsb = usbDevice;
          String serial = null;
          try { if (AppData.usbManager.hasPermission(usbDevice)) serial = usbDevice.getSerialNumber(); }
          catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          if (serial == null || serial.isEmpty()) serial = "USB-" + usbDevice.getDeviceId();
          final String devSerial = serial;
          String label = usbDevice.getProductName() == null || usbDevice.getProductName().isEmpty()
            ? devSerial : usbDevice.getProductName().toString();
          boolean authorized = AppData.usbManager.hasPermission(usbDevice);
          shown++;
          UiMenuRows.addAction(usbList, R.drawable.ui_ic_link, false, label, devSerial,
            false, false, () -> {
              if (!authorized) {
                try {
                  // 点未授权项主动弹出系统 USB 权限框；授权结果广播由 MyBroadcastReceiver 接收并自动入库刷新
                  Intent pi = new Intent("top.saymzx.easycontrol.app.USB_PERMISSION");
                  pi.setPackage(getPackageName());
                  android.app.PendingIntent pending = android.app.PendingIntent.getBroadcast(this, 1, pi,
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S ? android.app.PendingIntent.FLAG_MUTABLE : 0);
                  AppData.usbManager.requestPermission(finalUsb, pending);
                  Toast.makeText(this, "请在弹出的系统窗口中允许轻控访问此 USB 设备", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                  Toast.makeText(this, R.string.ui_usb_authorize_first, Toast.LENGTH_SHORT).show();
                }
                return;
              }
              addUsbDevice(finalUsb, devSerial, label);
              sheet.dismiss();
            });

          // 行右侧紧凑小图标按钮：开启端口直连（Wi-Fi 图标；点击弹确认说明框，不影响行本身的 USB 添加点击）
          android.view.View rowView = usbList.getChildAt(usbList.getChildCount() - 1);
          if (rowView instanceof LinearLayout) {
            android.widget.ImageButton btn5555 = new android.widget.ImageButton(this);
            btn5555.setImageResource(R.drawable.ui_ic_wifi);
            btn5555.setColorFilter(UiTheme.primary(this));
            btn5555.setContentDescription(getString(R.string.ui_action_open_tcpip5555));
            btn5555.setPadding(UiTheme.dp(this, 7f), UiTheme.dp(this, 7f), UiTheme.dp(this, 7f), UiTheme.dp(this, 7f));
            btn5555.setBackground(UiTheme.ripple(UiTheme.primarySoft(this), UiTheme.dp(this, 9f),
              UiTheme.color(this, R.color.ui_ripple_neutral)));
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
              UiTheme.dp(this, 34f), UiTheme.dp(this, 34f));
            iconLp.setMarginStart(UiTheme.dp(this, 6f));
            btn5555.setLayoutParams(iconLp);
            btn5555.setOnClickListener(v -> {
              if (!AppData.usbManager.hasPermission(finalUsb)) {
                Toast.makeText(this, "请先点击列表项允许 USB 访问权限后再开启端口直连", Toast.LENGTH_LONG).show();
                return;
              }
              // 确保开启通道可直接使用当前已授权的 USB 设备
              AdbTools.usbDevicesList.put(devSerial, finalUsb);
              UiBottomSheetDialog confirm = new UiBottomSheetDialog(this, false)
                .setTitle(getString(R.string.ui_usb_5555_confirm_title))
                .setSubtitle(getString(R.string.ui_usb_5555_confirm_msg));
              confirm.addButton(getString(android.R.string.cancel), UiBottomSheetDialog.BUTTON_SECONDARY, (Runnable) null);
              confirm.addButton(getString(R.string.ui_usb_5555_confirm_ok), UiBottomSheetDialog.BUTTON_PRIMARY, () -> {
                top.saymzx.easycontrol.app.ui.UiProgressDialog loading = new top.saymzx.easycontrol.app.ui.UiProgressDialog(this, getString(R.string.ui_action_open_tcpip5555));
                loading.setIndeterminate(getString(R.string.ui_5555_progress)).show();
                Device usbDev = new Device(devSerial, Device.TYPE_LINK);
                usbDev.address = devSerial;
                AdbTools.enableTcpip5555(usbDev, ip -> {
                  loading.dismiss();
                  if (ip == null) {
                    Toast.makeText(this, R.string.ui_5555_fail, Toast.LENGTH_SHORT).show();
                    return;
                  }
                  Device target = null;
                  for (Device d : AppData.dbHelper.getAll()) {
                    if (d.isNetworkDevice() && !d.adbTls && ip.equals(d.address) && d.adbPort == 5555) { target = d; break; }
                  }
                  if (target == null) {
                    target = new Device(UUID.randomUUID().toString(), Device.TYPE_NETWORK);
                    target.name = label.isEmpty() ? ip : label;
                    target.address = ip;
                    target.adbPort = 5555;
                    target.adbTls = false;
                    AppData.dbHelper.insert(target);
                  }
                  updateDeviceListAfterUsb5555(sheet);
                  Toast.makeText(this, getString(R.string.ui_5555_ok_added, ip), Toast.LENGTH_LONG).show();
                });
              });
              confirm.show();
            });
            ((LinearLayout) rowView).addView(btn5555);
          }
        }
      }
      if (shown == 0) {
        TextView empty = new TextView(this);
        empty.setText(R.string.ui_usb_empty);
        empty.setTextColor(UiTheme.textSecondary(this));
        empty.setTextSize(14f);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, UiTheme.dp(this, 22f), 0, UiTheme.dp(this, 22f));
        usbList.addView(empty);
      }
    };

    // 抽屉打开期间，USB 插入或权限状态变化时实时刷新「本机 USB」列表（无需关闭重开）
    myBroadcastReceiver.onUsbListChangedListener = () -> {
      if (sheet.isShowing() && segments.getSelectedIndex() == 2) refreshUsbList.run();
    };
    sheet.setOnDismissListener(d -> myBroadcastReceiver.onUsbListChangedListener = null);

    root.addView(wifiBox);
    root.addView(pairBox);
    root.addView(usbBox);
    sheet.setScrollContent(root, 455f);

    // 固定底部按钮：0=端口直连 1=无线调试配对 2=USB
    TextView btnDone = sheet.addButtonView(getString(R.string.ui_direct_btn_submit), UiBottomSheetDialog.BUTTON_PRIMARY,
      dialog -> {
        if (segments.getSelectedIndex() == 1) {
          if (pairTargetSeg.getSelectedIndex() == 1) {
            if (!selfPairSupported) {
              Toast.makeText(this, R.string.self_pair_unsupported_ver, Toast.LENGTH_LONG).show();
              return false;
            }
            Runnable startJump = () -> {
              top.saymzx.easycontrol.app.client.SelfPairAssistService.start(this);
              top.saymzx.easycontrol.app.client.SelfPairAssistService.openWirelessSettings(this);
            };
            if (top.saymzx.easycontrol.app.ui.FloatPermissionHelper.hasFloatPermission(this)) {
              startJump.run();
            } else {
              top.saymzx.easycontrol.app.ui.FloatPermissionHelper.showIfNeeded(this, "pair", startJump);
            }
            return true; // 关闭添加抽屉并跳到系统页
          }
          if (!pairSupported) {
            segments.select(0, true); // 引导一键切到端口直连，不关闭弹窗
            return false;
          }
          startPairAndAdd(sheet, pairNameInput, pairTargetInput, pairCodeInput, pairConnPortInput, pairProgress, pairStatus);
          return false; // 后台完成后由回调关闭
        }
        Device d = buildValidatedNetworkDevice(nameInput, addressInput, portInput);
        if (d == null) return false;
        saveNewDevice(d);
        Toast.makeText(this, R.string.ui_device_added, Toast.LENGTH_SHORT).show();
        return true;
      });
    TextView btnSaveConfig = sheet.addButtonView(getString(R.string.ui_save_and_config), UiBottomSheetDialog.BUTTON_SECONDARY,
      dialog -> {
        Device d = buildValidatedNetworkDevice(nameInput, addressInput, portInput);
        if (d == null) return false;
        saveNewDevice(d);
        Intent intent = new Intent(this, DeviceDetailActivity.class);
        intent.putExtra("uuid", d.uuid);
        startActivity(intent);
        return true;
      });
    TextView btnCloseUsb = sheet.addButtonView(getString(R.string.ui_close), UiBottomSheetDialog.BUTTON_SECONDARY, (UiBottomSheetDialog.ButtonHandler) null);
    btnCloseUsb.setVisibility(View.GONE);

    Runnable refreshPairTargetUi = () -> {
      boolean selfTarget = pairTargetSeg.getSelectedIndex() == 1;
      pairTargetSeg.setVisibility(pairSupported ? View.VISIBLE : View.GONE);
      pairFormBox.setVisibility(!selfTarget && pairSupported ? View.VISIBLE : View.GONE);
      selfPairBox.setVisibility(selfTarget ? View.VISIBLE : View.GONE);
      pairUnsupportedBox.setVisibility(!selfTarget && !pairSupported ? View.VISIBLE : View.GONE);
      btnDone.setText(selfTarget ? getString(R.string.self_pair_go_system)
        : (pairSupported ? getString(R.string.ui_pair_btn_submit) : getString(R.string.ui_pair_switch_direct)));
      refreshPermRow.run();
    };
    pairTargetSeg.setOnSelectedListener(index -> refreshPairTargetUi.run());

    segments.setOnSelectedListener(index -> {
      boolean isWifi = index == 0;
      boolean isPair = index == 1;
      pairBox.setVisibility(isPair ? View.VISIBLE : View.GONE);
      wifiBox.setVisibility(isWifi ? View.VISIBLE : View.GONE);
      usbBox.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
      btnDone.setVisibility(isPair || isWifi ? View.VISIBLE : View.GONE);
      refreshPairTargetUi.run();
      btnSaveConfig.setVisibility(isWifi ? View.VISIBLE : View.GONE);
      btnCloseUsb.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
      if (index == 2) refreshUsbList.run();
      if (!isPair && mdnsRef[0] != null) mdnsRef[0].stop();
      if (!isPair) mdnsRef[0] = null;
      if (!isPair && autoMdnsRef[0] != null) { autoMdnsRef[0].stop(); autoMdnsRef[0] = null; mdnsBtn.setText(R.string.ui_mdns_search); }
    });

    // 默认打开原型首屏「端口直连」（外部预填/自动扫描同样落端口直连）
    segments.select(0, true);

    // 扫描逻辑：点击按钮或外部入口自动触发
    scanBtn.setOnClickListener(v -> runLanScan(scanResults, progress, scanStatus, addressInput, sheet));
    if (autoStartScan) runLanScan(scanResults, progress, scanStatus, addressInput, sheet);

    sheet.show();
  }

  private void runLanScan(LinearLayout resultsBox, ProgressBar progress, TextView status,
                          SettingInputRow addressInput, UiBottomSheetDialog sheetToCheck) {
    resultsBox.removeAllViews();
    progress.setVisibility(View.VISIBLE);
    status.setText(R.string.ui_scanning);
    LanScanner.scan(hosts -> {
      if (sheetToCheck != null && !sheetToCheck.isShowing()) return;
      progress.setVisibility(View.GONE);
      if (hosts.isEmpty()) {
        status.setText(R.string.ui_scan_empty);
        return;
      }
      status.setText(getString(R.string.ui_scan_found, hosts.size()));
      for (LanScanner.Host h : hosts) {
        String label = h.ip + (h.self ? " (" + getString(R.string.ui_lan_device_local) + ")" : "");
        UiMenuRows.addAction(resultsBox, R.drawable.ui_ic_wifi, false, label, null, false, true, () -> {
          addressInput.setText(h.ip);
          addressInput.setError(null);
          status.setText(getString(R.string.ui_address_filled, h.ip));
        });
      }
    });
  }

  private Device buildValidatedNetworkDevice(SettingInputRow nameInput, SettingInputRow addressInput,
                                             SettingInputRow portInput) {
    String raw = addressInput.getText().trim();
    int port;
    try { port = Integer.parseInt(portInput.getText().trim()); }
    catch (Exception e) { port = -1; }

    // 支持用户直接输入 IP:端口（仅单冒号时拆分，避免破坏 IPv6）
    int firstColon = raw.indexOf(':');
    if (firstColon > 0 && firstColon == raw.lastIndexOf(':')) {
      String maybePort = raw.substring(firstColon + 1).trim();
      try {
        int p = Integer.parseInt(maybePort);
        if (p > 0 && p <= 65535) {
          raw = raw.substring(0, firstColon).trim();
          port = p;
          portInput.setText(String.valueOf(port));
        }
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }

    if (raw.isEmpty() || raw.contains(" ")) {
      addressInput.setError(getString(R.string.ui_address_error));
      return null;
    }
    addressInput.setError(null);
    if (port < 1 || port > 65535) {
      portInput.setError(getString(R.string.ui_port_error));
      return null;
    }
    portInput.setError(null);
    Device d = new Device(UUID.randomUUID().toString(), Device.TYPE_NETWORK);
    String name = nameInput.getText().trim();
    d.name = name.isEmpty() ? raw : name;
    d.address = raw;
    d.adbPort = port;
    return d;
  }

  private volatile boolean pairInProgress = false;

  private void startPairAndAdd(UiBottomSheetDialog sheet, SettingInputRow pairNameInput, SettingInputRow pairTargetInput,
                               SettingInputRow pairCodeInput,
                               SettingInputRow pairConnPortInput, ProgressBar pairProgress, TextView pairStatus) {
    if (pairInProgress) return;
    if (!top.saymzx.easycontrol.app.adb.AdbWirelessPair.isSystemSupported()) {
      Toast.makeText(this, R.string.ui_pairing_unsupported, Toast.LENGTH_LONG).show();
      return;
    }
    String targetRaw = pairTargetInput.getText().trim();
    String host = null;
    int pairPort = -1;
    // 支持 "IP:端口" 或 "IP 端口"
    String[] parts = targetRaw.contains(":") ? targetRaw.split(":", 2) : targetRaw.split("\\s+", 2);
    if (parts.length == 2) {
      host = parts[0].trim();
      try { pairPort = Integer.parseInt(parts[1].trim()); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    if (host == null || host.isEmpty() || pairPort < 1 || pairPort > 65535) {
      pairTargetInput.setError(getString(R.string.ui_err_pair_target));
      return;
    }
    pairTargetInput.setError(null);

    String code = pairCodeInput.getText().trim();
    if (!code.matches("\\d{4,8}")) {
      pairCodeInput.setError(getString(R.string.ui_err_pair_code));
      return;
    }
    pairCodeInput.setError(null);

    // 连接端口选填：留空时配对后由后台自动搜索并实测认领；仅在手动展开高级选项填写时优先使用
    int manualPort = -1;
    String manualPortStr = pairConnPortInput.getText().trim();
    if (!manualPortStr.isEmpty()) {
      try { manualPort = Integer.parseInt(manualPortStr); } catch (Exception e) { manualPort = -1; }
      if (manualPort < 1 || manualPort > 65535) {
        pairConnPortInput.setError(getString(R.string.ui_port_error));
        return;
      }
    }
    pairConnPortInput.setError(null);

    pairInProgress = true;
    pairProgress.setVisibility(View.VISIBLE);
    pairStatus.setTextColor(UiTheme.textSecondary(this));
    pairStatus.setText(R.string.ui_pairing_running);
    final String fHost = host;
    final String fCustomName = pairNameInput.getText().trim();
    final int fPairPort = pairPort;
    final int fManualPort = manualPort;

    new Thread(() -> {
      String err = null;
      try {
        top.saymzx.easycontrol.app.adb.AdbWirelessPair.pair(fHost, fPairPort, code, AppData.keyPair, 12000);
      } catch (Exception e) {
        err = e.getMessage() != null ? e.getMessage() : e.toString();
      }
      if (err == null) {
        AppData.uiHandler.post(() -> pairStatus.setText(R.string.ui_pair_status_find_port));
        // 持续收集局域网 mDNS 广播的无线调试连接端口；优先收集与配对 IP 一致的服务
        final java.util.Set<Integer> priorityPorts = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
        final java.util.Set<Integer> otherPorts = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
        if (fManualPort > 0) priorityPorts.add(fManualPort);

        top.saymzx.easycontrol.app.adb.AdbMdns mdns = new top.saymzx.easycontrol.app.adb.AdbMdns(
          AppData.applicationContext, 28000, new top.saymzx.easycontrol.app.adb.AdbMdns.Callback() {
          @Override public void onFound(String connectIp, Integer connectPort, String pairIp, Integer pairPort) {
            if (connectPort == null || connectPort == fPairPort) return; // 排除配对端口
            if (connectPort.equals(fManualPort)) return;
            if (fHost.equals(connectIp)) priorityPorts.add(connectPort);
            else otherPorts.add(connectPort);
          }
          @Override public void onDone(boolean foundAny) {}
        });
        try {
          mdns.start();
          int verifiedPort = -1;
          long deadline = System.currentTimeMillis() + 25000L;
          java.util.Set<Integer> triedPorts = new java.util.HashSet<>();
          java.util.concurrent.ExecutorService scanPool = java.util.concurrent.Executors.newFixedThreadPool(64, r -> {
            Thread t = new Thread(r, "AdbTlsPortProbe");
            t.setDaemon(true);
            return t;
          });
          int scanCursor = 32768; // Android adbd 随机端口取自内核临时端口区间 32768~60999
          try {
            while (System.currentTimeMillis() < deadline && verifiedPort < 0) {
              ArrayList<Integer> toTry = new ArrayList<>();
              synchronized (priorityPorts) {
                for (Integer p : priorityPorts) if (!triedPorts.contains(p) || p == fManualPort) toTry.add(p);
              }
              synchronized (otherPorts) {
                for (Integer p : otherPorts) if (!triedPorts.contains(p)) toTry.add(p);
              }
              // 双保险兜底：mDNS 暂未给出可试端口时，对该 IP 并发探测 TCP 开放端口（局域网未开放端口毫秒级 RST 返回）
              if (toTry.isEmpty()) {
                ArrayList<Integer> openPorts = tcpProbeOpenPorts(scanPool, fHost, scanCursor, 300);
                scanCursor += 300;
                if (scanCursor > 60999) scanCursor = 32768;
                for (Integer op : openPorts) if (!triedPorts.contains(op)) toTry.add(op);
              }
              for (int p : toTry) {
                triedPorts.add(p);
                Device probeDev = new Device("probe-" + UUID.randomUUID(), Device.TYPE_NETWORK);
                probeDev.address = fHost; // 始终向配对成功的目标 IP 实测，杜绝连到局域网其它设备
                probeDev.adbPort = p;
                probeDev.adbTls = true;
                top.saymzx.easycontrol.app.adb.Adb adb = null;
                try {
                  adb = AdbTools.newAdb(probeDev, 0, 2 * 1024 * 1024, 2500);
                  adb.runAdbCmd("echo ok");
                  verifiedPort = p;
                } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
                  if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
                }
                if (verifiedPort > 0) break;
              }
              if (verifiedPort < 0) {
                try { Thread.sleep(300); } catch (InterruptedException ignored) {}
                if (fManualPort > 0) triedPorts.remove(fManualPort); // 手填端口持续重试
              }
            }
          } finally {
            scanPool.shutdownNow();
          }

          if (verifiedPort <= 0) {
            if (fManualPort > 0) {
              err = getString(R.string.ui_pairing_failed, "手动指定的端口无法建立 TLS 连接，请确认是无线调试主页面的端口");
            } else {
              err = getString(R.string.ui_pair_err_find_port);
            }
          } else {
            Device saved = null;
            for (Device d : AppData.dbHelper.getAll()) {
              if (d.isNetworkDevice() && d.adbTls && fHost.equals(d.address)) { saved = d; break; }
            }
            if (saved == null) {
              saved = new Device(UUID.randomUUID().toString(), Device.TYPE_NETWORK);
              saved.name = fCustomName.isEmpty() ? fHost : fCustomName;
              saved.address = fHost;
              saved.adbPort = verifiedPort;
              saved.adbTls = true;
              AppData.dbHelper.insert(saved);
            } else {
              if (!fCustomName.isEmpty()) saved.name = fCustomName;
              saved.adbPort = verifiedPort;
              AppData.dbHelper.update(saved);
            }
          }
        } finally {
          mdns.stop();
        }
      }
      final String fErr = err;
      AppData.uiHandler.post(() -> {
        pairInProgress = false;
        if (fErr == null) {
          sendInternalDeviceListBroadcast();
          if (deviceListAdapter != null) deviceListAdapter.update();
          Toast.makeText(MainActivity.this, R.string.ui_device_added, Toast.LENGTH_SHORT).show();
          sheet.dismiss();
        } else {
          pairProgress.setVisibility(View.GONE);
          pairStatus.setTextColor(UiTheme.error(this));
          pairStatus.setText(getString(R.string.ui_pairing_failed, fErr));
        }
      });
    }, "AdbPairWorker").start();
  }

  // 并发探测 host 从 startPort 起 count 个端口里处于 TCP LISTEN 状态的开放端口（仅做 connect 握手即关闭，不读不写数据）
  private static ArrayList<Integer> tcpProbeOpenPorts(java.util.concurrent.ExecutorService pool, String host, int startPort, int count) {
    ArrayList<Integer> open = new ArrayList<>();
    java.util.concurrent.ExecutorCompletionService<Integer> ecs = new java.util.concurrent.ExecutorCompletionService<>(pool);
    int submitted = 0;
    for (int i = 0; i < count; i++) {
      int port = startPort + i;
      if (port > 65535) break;
      ecs.submit(() -> {
        java.net.Socket s = new java.net.Socket();
        try {
          s.connect(new java.net.InetSocketAddress(host, port), 180);
          return port;
        } catch (Exception e) {
          return -1;
        } finally {
          try { s.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
      });
      submitted++;
    }
    long waitDeadline = System.currentTimeMillis() + 600;
    for (int i = 0; i < submitted; i++) {
      long remain = waitDeadline - System.currentTimeMillis();
      if (remain <= 0) break;
      try {
        java.util.concurrent.Future<Integer> f = ecs.poll(remain, java.util.concurrent.TimeUnit.MILLISECONDS);
        if (f == null) break;
        Integer r = f.get();
        if (r != null && r > 0) open.add(r);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    return open;
  }

  private void sendInternalDeviceListBroadcast() {
    Intent intent = new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST);
    intent.setPackage(getPackageName());
    sendBroadcast(intent);
  }

  private void updateDeviceListAfterUsb5555(UiBottomSheetDialog sheet) {
    sendInternalDeviceListBroadcast();
    if (deviceListAdapter != null) deviceListAdapter.update();
    sheet.dismiss(); // 开启成功关闭抽屉回到首页，方便立即看到新增的端口直连卡片
  }

  private void saveNewDevice(Device d) {
    AppData.dbHelper.insert(d);
    sendInternalDeviceListBroadcast();
    if (deviceListAdapter != null) deviceListAdapter.update();
  }

  private void addUsbDevice(UsbDevice usbDevice, String serial, String label) {
    Device existing = AppData.dbHelper.getByUUID(serial);
    if (existing == null) {
      Device d = new Device(serial, Device.TYPE_LINK);
      d.address = serial;
      d.name = label;
      AppData.dbHelper.insert(d);
    }
    AdbTools.usbDevicesList.put(serial, usbDevice);
    sendInternalDeviceListBroadcast();
    if (deviceListAdapter != null) deviceListAdapter.update();
    Toast.makeText(this, R.string.ui_device_added, Toast.LENGTH_SHORT).show();
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (deviceListAdapter != null) deviceListAdapter.handleActivityResult(requestCode, resultCode, data);
  }
}
