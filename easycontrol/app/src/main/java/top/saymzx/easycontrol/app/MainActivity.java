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

public class MainActivity extends Activity {

  private ActivityMainBinding binding;
  public DeviceListAdapter deviceListAdapter;
  private final MyBroadcastReceiver myBroadcastReceiver = new MyBroadcastReceiver();
  private UiTopBar topBar;
  private boolean sortMode = false;
  private boolean resumed = false;

  private final Runnable sessionPollRunnable = new Runnable() {
    @Override
    public void run() {
      if (!resumed) return;
      refreshHeaderSummary();
      refreshActiveSessions();
      AppData.uiHandler.postDelayed(this, 2000);
    }
  };

  @SuppressLint("SourceLockedOrientationActivity")
  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    AppData.init(this);
    ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);
    binding = ActivityMainBinding.inflate(getLayoutInflater());
    setContentView(binding.getRoot());

    // 顶部栏：摘要副标题 + 添加(+)/设置图标按钮（不单独放自动扫描入口，手动添加抽屉内可点“扫描”按需扫描）
    topBar = new UiTopBar(this);
    topBar.setBackVisible(false);
    topBar.setTitle(getString(R.string.app_name_simple));
    topBar.addAction(R.drawable.ui_ic_add, getString(R.string.ui_add_device), v -> showQuickAddSheet("", false));
    topBar.addAction(R.drawable.ui_ic_settings, getString(R.string.set_title), v ->
      startActivity(new Intent(this, SetActivity.class)));
    binding.topBarContainer.addView(topBar);

    deviceListAdapter = new DeviceListAdapter(this);
    binding.devicesList.setAdapter(deviceListAdapter);
    deviceListAdapter.attachToRecyclerView(binding.devicesList);
    deviceListAdapter.setOnDataChangedListener(this::refreshAll);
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

    refreshAll();
    applyResponsiveLayout();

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
    AppData.uiHandler.removeCallbacks(sessionPollRunnable);
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    resumed = false;
    AppData.uiHandler.removeCallbacks(sessionPollRunnable);
    try { myBroadcastReceiver.unRegister(this); } catch (Exception ignored) {}
    super.onDestroy();
  }

  private void toggleSortMode() {
    setSortMode(!sortMode);
  }

  private void setSortMode(boolean enabled) {
    sortMode = enabled;
    if (deviceListAdapter != null) deviceListAdapter.setSortMode(enabled);
    binding.sortActionButton.setText(enabled ? R.string.ui_sort_done : R.string.ui_sort);
    binding.sortHintText.setVisibility(enabled ? View.VISIBLE : View.GONE);
  }

  private void refreshAll() {
    refreshHeaderSummary();
    refreshActiveSessions();
    refreshEmptyState();
  }

  private void refreshHeaderSummary() {
    int total = AdbTools.devicesList.size();
    int castingCount = Client.getActiveInstanceUuids().size();
    topBar.setSubtitle(castingCount > 0 ? getResources().getQuantityString(R.plurals.ui_summary_casting, total, total, castingCount)
      : getResources().getQuantityString(R.plurals.ui_summary_devices, total, total));
  }

  private void refreshEmptyState() {
    boolean empty = AdbTools.devicesList.isEmpty();
    binding.emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
    binding.devicesList.setVisibility(empty ? View.GONE : View.VISIBLE);
  }

  private void refreshActiveSessions() {
    List<String> ids = Client.getActiveInstanceUuids();
    binding.activeSessionsContainer.removeAllViews();
    if (ids.isEmpty()) {
      binding.activeSection.setVisibility(View.GONE);
      return;
    }
    binding.activeSection.setVisibility(View.VISIBLE);
    binding.activeSectionTitle.setText(getString(R.string.ui_active_sessions, ids.size()));

    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    LinearLayout list = new LinearLayout(this);
    list.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
    android.view.View outerContainer;
    if (land) {
      // 横屏：会话卡片横向一排可左右滑动，只占一行高度，不再纵向挤压下方设备列表
      android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
      hsv.setHorizontalScrollBarEnabled(false);
      hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
      hsv.addView(list, new android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      outerContainer = hsv;
    } else {
      MaxHeightScrollView scroll = new MaxHeightScrollView(this);
      scroll.setMaxHeightPx(UiTheme.dp(this, 190f));
      scroll.addView(list, new android.widget.ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      outerContainer = scroll;
    }

    int cardWidthPx = Math.min(UiTheme.dp(this, 285f),
      (int) (getResources().getDisplayMetrics().widthPixels * (land ? 0.56f : 1f)));

    for (int i = 0; i < ids.size(); i++) {
      final String instanceUuid = ids.get(i);
      Device inst = Client.getDevice(instanceUuid);
      String name = inst != null ? inst.name : getString(R.string.ui_mode_unknown);
      int mode = Client.getCastMode(instanceUuid);
      String modeLabel = mode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR ? getString(R.string.cast_mirror)
        : mode == top.saymzx.easycontrol.app.entity.CastMode.EXTEND ? getString(R.string.cast_extend)
        : getString(R.string.cast_app);
      String currentApp = Client.getCurrentApp(instanceUuid);
      String appLabel = resolveAppLabel(currentApp);
      String detail = (appLabel != null && !appLabel.isEmpty()) ? modeLabel + " · " + appLabel : modeLabel;

      ItemActiveSessionBinding sb = ItemActiveSessionBinding.inflate(getLayoutInflater(), list, false);
      sb.sessionTitle.setText(name);
      sb.sessionSubtitle.setText(detail);
      sb.sessionIconBox.setBackground(UiTheme.round(UiTheme.primarySoft(this), UiTheme.dp(this, 11f)));
      sb.sessionIcon.setColorFilter(UiTheme.primary(this));
      sb.getRoot().setBackground(UiTheme.cardRipple(this, UiTheme.primary(this), UiTheme.strokePx(this, 1f)));
      sb.sessionOpen.setText(R.string.ui_session_open);
      UiButtons.applyStyle(sb.sessionOpen, UiButtons.SOFT);
      sb.sessionClose.setColorFilter(UiTheme.textSecondary(this));
      sb.sessionClose.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
      sb.sessionOpen.setOnClickListener(v -> {
        Client.sendAction(instanceUuid, "changeToFull", null, 0);
      });
      sb.getRoot().setOnClickListener(v -> Client.sendAction(instanceUuid, "changeToFull", null, 0));
      sb.sessionClose.setOnClickListener(v -> {
        Client.sendAction(instanceUuid, "close", null, 0);
        AppData.uiHandler.postDelayed(this::refreshAll, 600);
      });
      LinearLayout.LayoutParams lp = land
        ? new LinearLayout.LayoutParams(cardWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      if (i < ids.size() - 1) {
        if (land) lp.rightMargin = UiTheme.dp(this, 8f);
        else lp.bottomMargin = UiTheme.dp(this, 8f);
      }
      sb.getRoot().setLayoutParams(lp);
      list.addView(sb.getRoot());
    }
    binding.activeSessionsContainer.addView(outerContainer);
  }

  private void applyResponsiveLayout() {
    if (binding == null) return;
    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    if (topBar != null) topBar.setCompact(land);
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
    } catch (Exception ignored) {
    }
    appLabelCache.put(pkg, label);
    return label;
  }

  // ===== 快速添加设备底部抽屉（无线 ADB / 本机 USB + 局域网扫描） =====

  private void showQuickAddSheet(String prefillAddress, boolean autoStartScan) {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false).setTitle(getString(R.string.ui_add_device));
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);

    // 顺序：0=无线调试（原生 TLS 配对码随机端口） 1=端口直连（传统 TCP 5555） 2=本机 USB
    UiSegmentedControl segments = new UiSegmentedControl(this)
      .setSegments(new String[]{getString(R.string.ui_add_tab_pair), getString(R.string.ui_add_tab_wifi), getString(R.string.ui_add_tab_usb)});
    LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    segLp.bottomMargin = UiTheme.dp(this, 12f);
    segments.setLayoutParams(segLp);
    root.addView(segments);

    // ===== 无线容器 =====
    LinearLayout wifiBox = new LinearLayout(this);
    wifiBox.setOrientation(LinearLayout.VERTICAL);
    wifiBox.setVisibility(View.GONE);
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
    LinearLayout pairBox = new LinearLayout(this);
    pairBox.setOrientation(LinearLayout.VERTICAL);
    pairBox.setVisibility(View.VISIBLE);

    // 支持时展示的表单容器；不支持时整体隐藏，避免用户填完后才被告知不支持
    LinearLayout pairFormBox = new LinearLayout(this);
    pairFormBox.setOrientation(LinearLayout.VERTICAL);
    pairFormBox.setVisibility(pairSupported ? View.VISIBLE : View.GONE);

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
      .setHint(getString(R.string.ui_pair_code_hint)).numeric(false);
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
          catch (Exception ignored) {}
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

    root.addView(wifiBox);
    root.addView(pairBox);
    root.addView(usbBox);
    sheet.setScrollContent(root, 455f);

    // 固定底部按钮：端口直连页显示两个添加按钮，无线调试页显示配对并添加，USB 页显示关闭按钮，键盘弹出时也保持可见
    TextView btnDone = sheet.addButtonView(getString(R.string.ui_pair_and_add), UiBottomSheetDialog.BUTTON_PRIMARY,
      dialog -> {
        if (segments.getSelectedIndex() == 0) {
          if (!pairSupported) {
            segments.select(1, true); // 引导一键切到端口直连，不关闭弹窗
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

    segments.setOnSelectedListener(index -> {
      boolean isPair = index == 0;
      boolean isWifi = index == 1;
      pairBox.setVisibility(isPair ? View.VISIBLE : View.GONE);
      wifiBox.setVisibility(isWifi ? View.VISIBLE : View.GONE);
      usbBox.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
      btnDone.setVisibility(isPair || isWifi ? View.VISIBLE : View.GONE);
      btnDone.setText(isPair ? (pairSupported ? R.string.ui_pair_and_add : R.string.ui_pair_switch_direct) : R.string.ui_add_and_done);
      btnSaveConfig.setVisibility(isWifi ? View.VISIBLE : View.GONE);
      btnCloseUsb.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
      if (index == 2) refreshUsbList.run();
      if (!isPair && mdnsRef[0] != null) mdnsRef[0].stop();
      if (!isPair) mdnsRef[0] = null;
    });

    // 默认打开「无线调试」；若主控低于 Android 10 不支持配对码、或外部带预填地址/自动扫描，则默认落到「端口直连」
    segments.select(!pairSupported || autoStartScan || (prefillAddress != null && !prefillAddress.isEmpty()) ? 1 : 0, true);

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
      } catch (Exception ignored) {}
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
      try { pairPort = Integer.parseInt(parts[1].trim()); } catch (Exception ignored) {}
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
          java.util.concurrent.ExecutorService scanPool = java.util.concurrent.Executors.newFixedThreadPool(128, r -> {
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
                } catch (Exception ignored) {
                } finally {
                  if (adb != null) try { adb.close(); } catch (Exception ignored) {}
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
          sendBroadcast(new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST));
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
          try { s.close(); } catch (Exception ignored) {}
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
      } catch (Exception ignored) {}
    }
    return open;
  }

  private void updateDeviceListAfterUsb5555(UiBottomSheetDialog sheet) {
    sendBroadcast(new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST));
    if (deviceListAdapter != null) deviceListAdapter.update();
    sheet.dismiss(); // 开启成功关闭抽屉回到首页，方便立即看到新增的端口直连卡片
  }

  private void saveNewDevice(Device d) {
    AppData.dbHelper.insert(d);
    sendBroadcast(new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST));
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
    sendBroadcast(new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST));
    if (deviceListAdapter != null) deviceListAdapter.update();
    Toast.makeText(this, R.string.ui_device_added, Toast.LENGTH_SHORT).show();
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (deviceListAdapter != null) deviceListAdapter.handleActivityResult(requestCode, resultCode, data);
  }
}
