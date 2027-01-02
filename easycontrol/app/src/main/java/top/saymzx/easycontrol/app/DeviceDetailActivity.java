package top.saymzx.easycontrol.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Intent;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.databinding.ActivityDeviceDetailBinding;
import top.saymzx.easycontrol.app.databinding.UiActionRowBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.MyBroadcastReceiver;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.ChoicePicker;
import top.saymzx.easycontrol.app.ui.LanScanner;
import top.saymzx.easycontrol.app.ui.SettingChoiceRow;
import top.saymzx.easycontrol.app.ui.SettingInputRow;
import top.saymzx.easycontrol.app.ui.SettingSwitchRow;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiCardGroup;
import top.saymzx.easycontrol.app.ui.UiMenuRows;
import top.saymzx.easycontrol.app.ui.UiProgressDialog;
import top.saymzx.easycontrol.app.ui.UiSections;
import top.saymzx.easycontrol.app.ui.UiSegmentedControl;
import top.saymzx.easycontrol.app.ui.UiTheme;
import top.saymzx.easycontrol.app.ui.UiTopBar;

/**
 * 设备参数配置 / APP 独立配置页（P2 重设计）：
 * 分段 Tab（基础与行为 / 投屏与画质 / 电源操作）+ 白底圆角分组卡片 + 底部抽屉单选 + 固定底部保存按钮。
 * 文本输入在点击保存时统一读取校验；开关与选择项实时写入内存 device，Tab 切换只改 visibility 不丢未保存输入。
 */
public class DeviceDetailActivity extends top.saymzx.easycontrol.app.ui.LcActivity {
  private ActivityDeviceDetailBinding b;
  private boolean isNew;
  private Device device;

  private final List<View> pages = new ArrayList<>();
  private UiSegmentedControl segmentControl;
  private UiTopBar topBar;
  private LinearLayout detailRail;
  private final List<TextView> detailRailTabs = new ArrayList<>();
  private LinearLayout detailBodyRow;
  private android.widget.FrameLayout detailStage;
  private LinearLayout detailHeaderWrap;
  private boolean detailHeaderListenerBound = false;
  private int currentTab = 0;

  private SettingInputRow nameInput, addressInput, portInput;
  private TextView adbKbDetailText;
  private boolean adbKbRowInstalling = false;
  private SettingInputRow widthInput, heightInput, ppiInput;
  private SettingInputRow connectDelayInput, closeDelayInput, taskSwitchAnimInput;
  private String savedSnapshot = "";
  private boolean lastDirtyUiState = false;
  private final android.os.Handler dirtyHandler = new android.os.Handler(android.os.Looper.getMainLooper());
  private final Runnable dirtyCheckRunnable = new Runnable() {
    @Override public void run() {
      updateSaveStatusUi();
      dirtyHandler.postDelayed(this, 450L);
    }
  };

  @Override
  protected void onPause() {
    dirtyHandler.removeCallbacks(dirtyCheckRunnable);
    super.onPause();
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);
    b = ActivityDeviceDetailBinding.inflate(getLayoutInflater());
    setContentView(b.getRoot());
    // 阻止首个输入框自动抢焦点由 KeyboardAvoidHelper 统一设置 SOFT_INPUT_STATE_ALWAYS_HIDDEN | SOFT_INPUT_ADJUST_RESIZE
    // （此处若单独 setSoftInputMode 只传 state 会把 ADJUST 位清零成 UNSPECIFIED，导致键盘顶起逻辑失效）
    b.getRoot().setFocusable(true);
    b.getRoot().setFocusableInTouchMode(true);
    b.getRoot().requestFocus();

    String uuid = getIntent().getStringExtra("uuid");
    isNew = uuid == null;
    if (isNew) {
      device = new Device(UUID.randomUUID().toString(), Device.TYPE_NETWORK);
    } else {
      device = AppData.dbHelper.getByUUID(uuid);
      if (device == null) { finish(); return; }
    }

    drawTopBarAndTabs();
    drawPages();
    b.saveButton.setText(R.string.device_button);
    UiButtons.applyStyle(b.saveButton, UiButtons.PRIMARY);
    b.saveButton.setTextSize(15f);
    b.saveButton.setElevation(UiTheme.dp(this, 10f));
    b.saveStatusText.setVisibility(View.GONE);
    b.saveButton.setOnClickListener(v -> saveConfig());
    applyResponsiveLayout();
    // 键盘弹出时自动避让：兼顾悬浮顶栏（topBar+分段 Tab）与底部悬浮「保存」按钮，避免输入框被二者或键盘盖住
    top.saymzx.easycontrol.app.ui.KeyboardAvoidHelper.attach(this, detailHeaderWrap, b.saveButton);
    savedSnapshot = snapshotNow();
    updateSaveStatusUi();
  }

  // 横屏：左侧纵向分类导航，右侧配置内容区；底部只保留居中悬浮的「保存」按钮；
  // 竖屏为顶部横向分段 Tab + 底部居中悬浮「保存」按钮；全程保留 EditText 实例不丢未保存输入
  private void applyResponsiveLayout() {
    if (b == null) return;
    LinearLayout root = (LinearLayout) b.getRoot();
    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    if (topBar != null) topBar.setCompact(land);
    int hPad = UiTheme.dp(this, 12f);
    int bottomSpace = UiTheme.dp(this, 88f); // 给底部居中悬浮保存按钮留出空间

    detach(b.saveBarFrame);
    b.saveStatusText.setVisibility(View.GONE);
    detach(b.saveButton);

    if (land) {
      detach(b.segmentContainer);
      detach(b.pagesContainer);

      if (detailBodyRow == null) {
        detailBodyRow = new LinearLayout(this);
        detailBodyRow.setOrientation(LinearLayout.HORIZONTAL);
      } else {
        detailBodyRow.removeAllViews();
      }
      if (detailRail == null) {
        detailRail = new LinearLayout(this);
        detailRail.setOrientation(LinearLayout.VERTICAL);
      } else {
        detailRail.removeAllViews();
      }
      detailRail.setBackground(UiTheme.round(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 14f)));
      detailRail.setPadding(UiTheme.dp(this, 8f), UiTheme.dp(this, 10f),
        UiTheme.dp(this, 8f), UiTheme.dp(this, 10f));
      detailRailTabs.clear();
      String[] labels = {
        getString(R.string.ui_tab_basic), getString(R.string.ui_tab_media), getString(R.string.ui_tab_power)
      };
      for (int i = 0; i < labels.length; i++) {
        final int idx = i;
        TextView tv = new TextView(this);
        tv.setText(labels[i]);
        tv.setTextSize(14f);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setPadding(UiTheme.dp(this, 12f), 0, UiTheme.dp(this, 8f), 0);
        tv.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(this, 44f));
        lp.bottomMargin = UiTheme.dp(this, 4f);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
          selectTab(idx);
          refreshDetailRailSelection();
        });
        detailRailTabs.add(tv);
        detailRail.addView(tv);
      }

      LinearLayout.LayoutParams railLp = new LinearLayout.LayoutParams(
        UiTheme.dp(this, 182f), ViewGroup.LayoutParams.MATCH_PARENT);
      railLp.setMarginStart(UiTheme.dp(this, 10f));
      railLp.rightMargin = UiTheme.dp(this, 6f);
      railLp.topMargin = UiTheme.dp(this, 4f);
      railLp.bottomMargin = UiTheme.dp(this, 10f);
      if (detailRail.getParent() instanceof ViewGroup) {
        ((ViewGroup) detailRail.getParent()).removeView(detailRail);
      }
      detailBodyRow.addView(detailRail, railLp);

      // 顶栏半透明悬浮在最上层；左侧分类栏固定在顶栏下方，右侧配置列表铺到屏幕顶边可穿透顶栏滚动
      b.pagesContainer.setPadding(0, 0, UiTheme.dp(this, 10f), 0);
      prepareDetailStage(root, true);
      detailStage.addView(detailBodyRow, 0, new android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      android.widget.FrameLayout.LayoutParams pagesLp = new android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
      pagesLp.leftMargin = UiTheme.dp(this, 198f); // 与左栏右缘 10+182+6=198dp 对齐
      detailStage.addView(b.pagesContainer, pagesLp);
      detailHeaderWrap.bringToFront();

      for (View p : pages) {
        if (p instanceof ScrollView && ((ScrollView) p).getChildCount() > 0) {
          android.view.View child = ((ScrollView) p).getChildAt(0);
          if (child instanceof LinearLayout) {
            top.saymzx.easycontrol.app.ui.UiScreen.applyScrollChildWidth((ScrollView) p, (LinearLayout) child,
              ViewGroup.LayoutParams.MATCH_PARENT);
            child.setPadding(hPad, UiTheme.dp(this, 4f), hPad, bottomSpace);
          }
          top.saymzx.easycontrol.app.ui.UiScreen.applyInputRowsOrientation((ViewGroup) p, true);
        }
      }
      selectTab(currentTab);
      refreshDetailRailSelection();
    } else {
      if (detailRail != null) {
        detailRail.removeAllViews();
      }
      detach(b.pagesContainer);
      detach(detailBodyRow);
      detach(b.segmentContainer);

      b.pagesContainer.setPadding(0, 0, 0, 0);
      prepareDetailStage(root, false);
      detailStage.addView(b.pagesContainer, 0, new android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      detailHeaderWrap.bringToFront();
      for (View p : pages) {
        if (p instanceof ScrollView && ((ScrollView) p).getChildCount() > 0) {
          android.view.View child = ((ScrollView) p).getChildAt(0);
          if (child instanceof LinearLayout) {
            top.saymzx.easycontrol.app.ui.UiScreen.applyScrollChildWidth((ScrollView) p, (LinearLayout) child,
              ViewGroup.LayoutParams.MATCH_PARENT);
            child.setPadding(UiTheme.dp(this, 16f), UiTheme.dp(this, 6f), UiTheme.dp(this, 16f), bottomSpace);
          }
          top.saymzx.easycontrol.app.ui.UiScreen.applyInputRowsOrientation((ViewGroup) p, false);
        }
      }
      selectTab(currentTab);
    }
    attachFloatingSaveButton();
    applyDetailOverlayPadding();
  }

  // 底部居中悬浮「保存」胶囊按钮：脱离通栏直接浮在列表上方，带阴影
  private void attachFloatingSaveButton() {
    detach(b.saveButton);
    android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
      UiTheme.dp(this, 144f), UiTheme.dp(this, 50f), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    lp.bottomMargin = UiTheme.dp(this, 20f);
    detailStage.addView(b.saveButton, lp);
    b.saveButton.bringToFront();
  }

  // 列表穿透顶栏与状态栏：右侧配置列表铺到屏幕顶边，顶栏（竖屏含分段 Tab）半透明悬浮在最上层
  private void prepareDetailStage(LinearLayout root, boolean land) {
    root.setTag(R.id.ui_tag_edge_top, Boolean.TRUE);
    root.setPadding(root.getPaddingLeft(), 0, root.getPaddingRight(), root.getPaddingBottom());
    if (detailStage == null) detailStage = new android.widget.FrameLayout(this);
    detach(detailStage);
    detailStage.removeAllViews();
    detach(b.pagesContainer);
    if (detailHeaderWrap == null) {
      detailHeaderWrap = new LinearLayout(this);
      detailHeaderWrap.setOrientation(LinearLayout.VERTICAL);
    }
    detailHeaderWrap.removeAllViews();
    detailHeaderWrap.setPadding(0, UiTheme.statusBarHeight(this), 0, 0);
    detailHeaderWrap.setBackground(UiTheme.headerScrim(this));
    detach(b.topBarContainer);
    detach(b.segmentContainer);
    detailHeaderWrap.addView(b.topBarContainer, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    if (!land) {
      b.segmentContainer.setVisibility(View.VISIBLE);
      detailHeaderWrap.addView(b.segmentContainer, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    root.removeAllViews();
    root.addView(detailStage, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    detailStage.addView(detailHeaderWrap, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

    if (!detailHeaderListenerBound) {
      detailHeaderListenerBound = true;
      detailHeaderWrap.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
        if (bottom - top != oldBottom - oldTop) applyDetailOverlayPadding();
      });
    }
  }

  private void applyDetailOverlayPadding() {
    if (detailHeaderWrap == null || b == null) return;
    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    int measuredH = detailHeaderWrap.getHeight();
    int sbH = UiTheme.statusBarHeight(this);
    int minHeader = sbH + (topBar != null && topBar.getMinimumHeight() > 0
      ? topBar.getMinimumHeight() : UiTheme.dp(this, land ? 46f : 58f))
      + (!land ? UiTheme.dp(this, 52f) : 0);
    int headerH = measuredH > sbH ? measuredH : minHeader;
    for (View p : pages) {
      if (p instanceof android.widget.ScrollView) {
        ((android.widget.ScrollView) p).setClipToPadding(false);
        p.setPadding(p.getPaddingLeft(), headerH, p.getPaddingRight(), p.getPaddingBottom());
      }
    }
    if (land && detailBodyRow != null) {
      // 左侧分类栏与底部保存按钮固定在顶栏下方不动（clipToPadding=true 不伸入顶栏区）
      detailBodyRow.setPadding(detailBodyRow.getPaddingLeft(), headerH,
        detailBodyRow.getPaddingRight(), detailBodyRow.getPaddingBottom());
    }
  }

  private void refreshDetailRailSelection() {
    for (int i = 0; i < detailRailTabs.size(); i++) {
      TextView tv = detailRailTabs.get(i);
      boolean sel = i == currentTab;
      if (sel) {
        tv.setBackground(UiTheme.round(UiTheme.surface(this), UiTheme.dp(this, 10f)));
        tv.setTextColor(UiTheme.primary(this));
        tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
      } else {
        tv.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
        tv.setTextColor(UiTheme.textSecondary(this));
        tv.setTypeface(android.graphics.Typeface.DEFAULT);
      }
    }
  }

  private static void detach(android.view.View v) {
    if (v != null && v.getParent() instanceof ViewGroup) {
      ((ViewGroup) v.getParent()).removeView(v);
    }
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    applyResponsiveLayout();
  }

  @Override
  protected void onResume() {
    super.onResume();
    ViewTools.recreateIfLocaleChanged(this);
    dirtyHandler.removeCallbacks(dirtyCheckRunnable);
    dirtyHandler.postDelayed(dirtyCheckRunnable, 300L);
    if (adbKbDetailText != null) refreshAdbKbRowStatus();
  }

  private String snapshotNow() {
    StringBuilder sb = new StringBuilder();
    sb.append(device.maxFps).append('|').append(device.maxVideoBit).append('|').append(device.maxSize)
      .append('|').append(device.getVideoCodec()).append('|').append(device.videoDecodeMode)
      .append('|').append(device.isAudio).append('|').append(device.listenClip)
      .append('|').append(device.wakeOnConnect).append('|').append(device.lightOffOnConnect)
      .append('|').append(device.showNavBarOnConnect).append('|').append(device.changeToFullOnConnect)
      .append('|').append(device.followSystemRotation)
      .append('|').append(device.keepWakeOnRunning).append('|').append(device.dragResize)
      .append('|').append(device.smallToMiniOnRunning).append('|').append(device.fullToMiniOnRunning)
      .append('|').append(device.miniTimeoutOnRunning).append('|').append(device.connectOnStart)
      .append('|').append(device.adbTls).append('|').append(device.useLocalKeyboard)
      .append('|').append(device.wakeOnConnectAdb).append('|').append(device.sleepOnConnectAdb)
      .append('|').append(device.lockOnConnectAdb).append('|').append(device.unlockOnConnectAdb)
      .append('|').append(device.wakeOnCloseAdb).append('|').append(device.sleepOnCloseAdb)
      .append('|').append(device.lockOnCloseAdb).append('|').append(device.unlockOnCloseAdb)
      .append('|').append(device.reconnectOnClose)
      .append('|').append(device.launcherVdIdleMinutes);
    for (SettingInputRow r : new SettingInputRow[]{widthInput, heightInput, ppiInput, connectDelayInput, closeDelayInput, taskSwitchAnimInput, nameInput, addressInput, portInput}) {
      sb.append('|').append(r != null ? r.getText().trim() : "");
    }
    return sb.toString();
  }

  private void updateSaveStatusUi() {
    if (b == null || device == null || b.saveStatusText == null) return;
    boolean dirty = !snapshotNow().equals(savedSnapshot);
    if (dirty != lastDirtyUiState || b.saveStatusText.getTag() == null) {
      lastDirtyUiState = dirty;
      b.saveStatusText.setTag(Boolean.TRUE);
      b.saveStatusText.setText(dirty ? R.string.ui_unsaved_changes : R.string.ui_saved_synced);
      b.saveStatusText.setTextColor(dirty ? UiTheme.warning(this) : UiTheme.success(this));
      // 顶部 Tab 同步未保存小圆点提示
      if (segmentControl != null) {
        String base0 = getString(R.string.ui_tab_basic), base1 = getString(R.string.ui_tab_media), base2 = getString(R.string.ui_tab_power);
        segmentControl.setSegments(new String[]{base0 + (dirty ? " •" : ""), base1, base2});
        segmentControl.setSelectedSilent(currentTab);
      }
      refreshDetailRailDirtyDot(dirty);
    }
  }

  private void refreshDetailRailDirtyDot(boolean dirty) {
    String[] bases = {getString(R.string.ui_tab_basic), getString(R.string.ui_tab_media), getString(R.string.ui_tab_power)};
    for (int i = 0; i < detailRailTabs.size() && i < bases.length; i++) {
      detailRailTabs.get(i).setText(bases[i] + (dirty && i == currentTab ? "  •" : ""));
    }
  }

  private void restoreDefaults() {
    applyConfig(device, new Device(device.uuid, device.type));
    drawPages();
    applyResponsiveLayout();
    // 恢复默认尚未写库，保留原 savedSnapshot 以显示「有未保存修改」，由用户点保存才落库
    lastDirtyUiState = true;
    updateSaveStatusUi();
    Toast.makeText(this, R.string.ui_defaults_toast, Toast.LENGTH_SHORT).show();
  }

  private void drawTopBarAndTabs() {
    topBar = new UiTopBar(this);
    topBar.setBackVisible(true);
    topBar.setOnBackClickListener(v -> finish());
    topBar.setTitle(getString(R.string.ui_detail_title));
    topBar.setSubtitle((isNew ? getString(R.string.ui_cfg_title_new) : device.name) + " · " + getString(R.string.ui_detail_sub_suffix));
    if (!isNew) {
      topBar.addTextAction(getString(R.string.ui_restore_default), false, v -> restoreDefaults());
    }
    b.topBarContainer.addView(topBar);

    segmentControl = new UiSegmentedControl(this);
    segmentControl.setSegments(new String[]{
      getString(R.string.ui_tab_basic),
      getString(R.string.ui_tab_media),
      getString(R.string.ui_tab_power)
    });
    segmentControl.setOnSelectedListener(this::selectTab);
    b.segmentContainer.addView(segmentControl, new ViewGroup.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
  }

  private LinearLayout newPage() {
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(false);
    scroll.setClipToPadding(false);
    LinearLayout content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    int hPad = UiTheme.dp(this, 16f);
    content.setPadding(hPad, UiTheme.dp(this, 6f), hPad, UiTheme.dp(this, 24f));
    scroll.addView(content, new ScrollView.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    b.pagesContainer.addView(scroll, new ViewGroup.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    pages.add(scroll);
    return content;
  }

  private void selectTab(int index) {
    currentTab = index;
    for (int i = 0; i < pages.size(); i++) {
      pages.get(i).setVisibility(i == index ? View.VISIBLE : View.GONE);
    }
    segmentControl.setSelectedSilent(index);
  }

  private void drawPages() {
    pages.clear();
    b.pagesContainer.removeAllViews();
    buildBasicTab(newPage());
    buildMediaTab(newPage());
    buildPowerTab(newPage());
    selectTab(0);
  }

  // ===== Tab 0：基础与行为 =====
  private void buildBasicTab(LinearLayout page) {
    {
      UiCardGroup identity = addSection(page, getString(R.string.ui_cfg_identity), R.drawable.ui_ic_settings);
      nameInput = new SettingInputRow(this)
        .setTitle(getString(R.string.device_name))
        .setHint(getString(R.string.device_name_hint))
        .setText(isNew && device.uuid.equals(device.name) ? "" : device.name);
      if (isNew) nameInput.setHelper(getString(R.string.ui_name_default_hint));
      identity.addRow(nameInput);

      if (!device.isLinkDevice()) {
        addressInput = new SettingInputRow(this)
          .setTitle(getString(R.string.device_address))
          .setHint(getString(R.string.device_address_hint))
          .setText(device.address)
          .setAction(getString(R.string.ui_cfg_scan_action), v -> scanAddress());
        identity.addRow(addressInput);

        portInput = new SettingInputRow(this)
          .setTitle(getString(R.string.device_adb_port))
          .numeric(false)
          .setHint("5555")
          .setText(String.valueOf(device.adbPort));
        identity.addRow(portInput);
        addSwitch(identity, R.string.device_adb_tls, R.string.device_adb_tls_detail,
          device.adbTls, v -> device.adbTls = v);
      } else {
        addNote(identity, getString(R.string.ui_cfg_usb_link_hint));
      }

      addSwitch(identity, R.string.device_local_keyboard, R.string.device_local_keyboard_detail,
        device.useLocalKeyboard, v -> device.useLocalKeyboard = v);
      addAdbKeyboardRow(identity);
      addUuidRow(identity);
    }

    UiCardGroup runtime = addSection(page, getString(R.string.ui_cfg_runtime_section), R.drawable.ui_ic_mirror);
    addSwitch(runtime, R.string.device_change_to_full_on_connect, R.string.device_change_to_full_on_connect_detail,
      device.changeToFullOnConnect, v -> device.changeToFullOnConnect = v);
    addSwitch(runtime, R.string.device_follow_system_rotation, R.string.device_follow_system_rotation_detail,
      device.followSystemRotation, v -> device.followSystemRotation = v);
    addSwitch(runtime, R.string.device_keep_wake_on_running, R.string.device_keep_wake_on_running_detail,
      device.keepWakeOnRunning, v -> device.keepWakeOnRunning = v);
    addSwitch(runtime, R.string.device_listen_clip_on_running, R.string.device_listen_clip_on_running_detail,
      device.listenClip, v -> device.listenClip = v);
    addSwitch(runtime, R.string.device_small_to_mini_on_running, R.string.device_small_to_mini_on_running_detail,
      device.smallToMiniOnRunning, v -> device.smallToMiniOnRunning = v);
    // 「全屏挂起为 Mini 栏」开关已随全屏切后台自动挂起功能一并移除，保留字段兼容数据库/配置导入导出
    addSwitch(runtime, R.string.device_mini_timeout_on_running, R.string.device_mini_timeout_on_running_detail,
      device.miniTimeoutOnRunning, v -> device.miniTimeoutOnRunning = v);
    addSwitch(runtime, R.string.device_connect_on_start, R.string.device_connect_on_start_detail,
      device.connectOnStart, v -> device.connectOnStart = v);
    taskSwitchAnimInput = new SettingInputRow(this)
      .setTitle(getString(R.string.device_task_switch_anim))
      .numeric(true)
      .setHint("1.2")
      .setSuffix(getString(R.string.ui_cfg_delay_sec))
      .setHelper(getString(R.string.device_task_switch_anim_hint))
      .setText(formatSwitchAnimSec(device.taskSwitchAnimMs));
    runtime.addRow(taskSwitchAnimInput);
  }

  // ===== Tab 1：投屏与画质 =====
  private void buildMediaTab(LinearLayout page) {
    UiCardGroup codec = addSection(page, getString(R.string.ui_cfg_video_codec), R.drawable.ui_ic_chart);

    // 最大大小（含跟随分辨率，自动合并预检持久化的非列表值）
    final List<Integer> sizeValues = new ArrayList<>();
    sizeValues.add(0);
    for (int v : new int[]{2560, 1920, 1600, 1280, 1024, 800}) sizeValues.add(v);
    if (device.maxSize > 0 && !sizeValues.contains(device.maxSize)) {
      sizeValues.add(device.maxSize);
      Collections.sort(sizeValues, (a, c) -> a == 0 ? -1 : (c == 0 ? 1 : Integer.compare(c, a)));
    }
    final String followStr = getString(R.string.device_max_size_follow);
    final String[] sizeLabels = new String[sizeValues.size()];
    int sizeIdx = 0;
    for (int i = 0; i < sizeValues.size(); i++) {
      sizeLabels[i] = sizeValues.get(i) == 0 ? followStr : String.valueOf(sizeValues.get(i));
      if (sizeValues.get(i).equals(device.maxSize)) sizeIdx = i;
    }
    final int[] finalSizeIdx = {sizeIdx};
    SettingChoiceRow maxSizeRow = new SettingChoiceRow(this)
      .setTitle(getString(R.string.device_max_size))
      .setDetail(getString(R.string.device_max_size_detail))
      .setValue(sizeLabels[sizeIdx]);
    maxSizeRow.setOnClickListener(v -> ChoicePicker.show(this, false, getString(R.string.device_max_size),
      sizeLabels, finalSizeIdx[0], index -> {
        device.maxSize = sizeValues.get(index);
        finalSizeIdx[0] = index;
        maxSizeRow.setValue(sizeLabels[index]);
      }));
    codec.addRow(maxSizeRow);

    // 最大帧率（常用档位 Chips + 精细下拉）
    final List<Integer> fpsValues = withCurrent(new int[]{90, 60, 40, 30, 20, 10}, device.maxFps, true);
    final String[] fpsLabels = new String[fpsValues.size()];
    for (int i = 0; i < fpsValues.size(); i++) fpsLabels[i] = fpsValues.get(i) + " " + getString(R.string.ui_fps_suffix);
    final int[] fpsIdx = {Math.max(0, fpsValues.indexOf(device.maxFps))};
    final SettingChoiceRow maxFpsRow = new SettingChoiceRow(this)
      .setTitle(getString(R.string.device_max_fps))
      .setDetail(getString(R.string.device_max_fps_detail))
      .setValue(fpsLabels[fpsIdx[0]]);
    final TextView[] fpsChipViews = addPresetChips(codec, getString(R.string.ui_preset_fps), new int[]{90, 60, 40, 30}, device.maxFps, val -> {
      device.maxFps = val;
      int i = fpsValues.indexOf(val);
      if (i >= 0) { fpsIdx[0] = i; maxFpsRow.setValue(fpsLabels[i]); }
    });
    maxFpsRow.setOnClickListener(v -> ChoicePicker.show(this, false, getString(R.string.device_max_fps),
      fpsLabels, fpsIdx[0], index -> {
        device.maxFps = fpsValues.get(index);
        fpsIdx[0] = index;
        maxFpsRow.setValue(fpsLabels[index]);
        highlightPresetChips(fpsChipViews, new int[]{90, 60, 40, 30}, device.maxFps);
      }));
    codec.addRow(maxFpsRow);

    // 最大码率（常用档位 Chips + 精细下拉）
    final List<Integer> bitValues = withCurrent(new int[]{50, 40, 30, 24, 20, 16, 12, 10, 8, 6, 4, 2, 1}, device.maxVideoBit, true);
    final String[] bitLabels = new String[bitValues.size()];
    for (int i = 0; i < bitValues.size(); i++) bitLabels[i] = bitValues.get(i) + " " + getString(R.string.ui_bitrate_suffix);
    final int[] bitIdx = {Math.max(0, bitValues.indexOf(device.maxVideoBit))};
    final SettingChoiceRow maxBitRow = new SettingChoiceRow(this)
      .setTitle(getString(R.string.device_max_video_bit))
      .setDetail(getString(R.string.device_max_video_bit_detail))
      .setValue(bitLabels[bitIdx[0]]);
    final TextView[] bitChipViews = addPresetChips(codec, getString(R.string.ui_preset_bitrate), new int[]{50, 30, 20, 12, 8}, device.maxVideoBit, val -> {
      device.maxVideoBit = val;
      int i = bitValues.indexOf(val);
      if (i >= 0) { bitIdx[0] = i; maxBitRow.setValue(bitLabels[i]); }
    });
    maxBitRow.setOnClickListener(v -> ChoicePicker.show(this, false, getString(R.string.device_max_video_bit),
      bitLabels, bitIdx[0], index -> {
        device.maxVideoBit = bitValues.get(index);
        bitIdx[0] = index;
        maxBitRow.setValue(bitLabels[index]);
        highlightPresetChips(bitChipViews, new int[]{50, 30, 20, 12, 8}, device.maxVideoBit);
      }));
    codec.addRow(maxBitRow);

    // 编码格式：原型三张选择卡（H.264 高兼容 / H.265 低码率 / AV1 高压缩）
    LinearLayout codecBlock = new LinearLayout(this);
    codecBlock.setOrientation(LinearLayout.VERTICAL);
    TextView codecSubLabel = sectionSubLabel(getString(R.string.device_video_codec));
    codecBlock.addView(codecSubLabel);
    final String[] codecValues = {"h264", "h265", "av1"};
    final String[] codecLabels = {"H.264", "H.265", "AV1"};
    final String[] codecSubs = {getString(R.string.ui_codec_h264_sub), getString(R.string.ui_codec_h265_sub), getString(R.string.ui_codec_av1_sub)};
    final LinearLayout codecCardsRow = new LinearLayout(this);
    codecCardsRow.setOrientation(LinearLayout.HORIZONTAL);
    codecCardsRow.setPadding(UiTheme.dp(this, 14f), UiTheme.dp(this, 2f), UiTheme.dp(this, 14f), UiTheme.dp(this, 8f));
    final LinearLayout[] codecCards = new LinearLayout[3];
    final TextView[] codecTitleTvs = new TextView[3];
    final TextView[] codecSubTvs = new TextView[3];
    for (int i = 0; i < 3; i++) {
      final int idx = i;
      LinearLayout c = new LinearLayout(this);
      c.setOrientation(LinearLayout.VERTICAL);
      c.setGravity(Gravity.CENTER);
      int cp = UiTheme.dp(this, 8f);
      c.setPadding(cp, UiTheme.dp(this, 11f), cp, UiTheme.dp(this, 11f));
      LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      if (i > 0) clp.setMarginStart(UiTheme.dp(this, 8f));
      c.setLayoutParams(clp);
      TextView t = new TextView(this);
      t.setText(codecLabels[i]); t.setTextSize(14f); t.setGravity(Gravity.CENTER);
      t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
      TextView s = new TextView(this);
      s.setText(codecSubs[i]); s.setTextSize(11f); s.setGravity(Gravity.CENTER);
      LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      slp.topMargin = UiTheme.dp(this, 3f);
      s.setLayoutParams(slp);
      c.addView(t); c.addView(s);
      c.setOnClickListener(v -> {
        device.setVideoCodec(codecValues[idx]);
        styleCodecCards(codecCards, codecTitleTvs, codecSubTvs, idx);
      });
      codecCards[i] = c; codecTitleTvs[i] = t; codecSubTvs[i] = s;
      codecCardsRow.addView(c);
    }
    styleCodecCards(codecCards, codecTitleTvs, codecSubTvs, Math.max(0, java.util.Arrays.asList(codecValues).indexOf(device.getVideoCodec())));
    codecBlock.addView(codecCardsRow);
    codec.addRow(codecBlock);

    // 解码模式：Chips 单选（2×2 排布）
    LinearLayout decodeBlock = new LinearLayout(this);
    decodeBlock.setOrientation(LinearLayout.VERTICAL);
    decodeBlock.addView(sectionSubLabel(getString(R.string.device_decode_mode)));
    final String[] decodeModes = {
      getString(R.string.device_decode_hw_first),
      getString(R.string.device_decode_sw_first),
      getString(R.string.device_decode_hw_only),
      getString(R.string.device_decode_sw_only)
    };
    final LinearLayout chipsWrap = new LinearLayout(this);
    chipsWrap.setOrientation(LinearLayout.VERTICAL);
    chipsWrap.setPadding(UiTheme.dp(this, 14f), 0, UiTheme.dp(this, 14f), UiTheme.dp(this, 8f));
    final TextView[] modeChips = new TextView[4];
    for (int r = 0; r < 2; r++) {
      LinearLayout rowL = new LinearLayout(this);
      rowL.setOrientation(LinearLayout.HORIZONTAL);
      if (r > 0) {
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = UiTheme.dp(this, 8f);
        rowL.setLayoutParams(rlp);
      }
      for (int c = 0; c < 2; c++) {
        final int idx = r * 2 + c;
        TextView chip = new TextView(this);
        chip.setText(decodeModes[idx]);
        chip.setTextSize(13f);
        chip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiTheme.dp(this, 42f), 1f);
        if (c == 1) lp.setMarginStart(UiTheme.dp(this, 8f));
        chip.setLayoutParams(lp);
        chip.setOnClickListener(v -> {
          device.videoDecodeMode = idx;
          styleChipRow(modeChips, idx);
        });
        modeChips[idx] = chip;
        rowL.addView(chip);
      }
      chipsWrap.addView(rowL);
    }
    styleChipRow(modeChips, Math.max(0, Math.min(3, device.videoDecodeMode)));
    decodeBlock.addView(chipsWrap);
    codec.addRow(decodeBlock);
    addSwitch(codec, R.string.device_is_audio, R.string.device_is_audio_detail,
      device.isAudio, v -> device.isAudio = v);

    UiCardGroup boot = addSection(page, getString(R.string.ui_cfg_connect_boot), R.drawable.ui_ic_link);
    addSwitch(boot, R.string.device_wake_on_connect, R.string.device_wake_on_connect_detail,
      device.wakeOnConnect, v -> device.wakeOnConnect = v);
    addSwitch(boot, R.string.device_light_off_on_connect, R.string.device_light_off_on_connect_detail,
      device.lightOffOnConnect, v -> device.lightOffOnConnect = v);
    addSwitch(boot, R.string.device_drag_resize, R.string.device_drag_resize_detail,
      device.dragResize, v -> device.dragResize = v);

    UiCardGroup customRes = addSection(page, getString(R.string.ui_cfg_custom_res), R.drawable.ui_ic_mirror);
    addNote(customRes, getString(R.string.device_resolution_scope));
    DisplayMetrics dm = PublicTools.getScreenSize();
    widthInput = new SettingInputRow(this)
      .setTitle(getString(R.string.ui_cfg_res_width))
      .numeric(false)
      .setHint("1920")
      .setSuffix(getString(R.string.ui_cfg_px_unit))
      .setText(device.customResolutionWidth > 0 ? String.valueOf(device.customResolutionWidth) : "");
    customRes.addRow(widthInput);
    heightInput = new SettingInputRow(this)
      .setTitle(getString(R.string.ui_cfg_res_height))
      .numeric(false)
      .setHint("1080")
      .setSuffix(getString(R.string.ui_cfg_px_unit))
      .setText(device.customResolutionHeight > 0 ? String.valueOf(device.customResolutionHeight) : "");
    customRes.addRow(heightInput);
    ppiInput = new SettingInputRow(this)
      .setTitle(getString(R.string.ui_cfg_ppi_label))
      .numeric(false)
      .setHint(String.valueOf(dm.densityDpi))
      .setHelper(getString(R.string.device_ppi_hint, dm.densityDpi))
      .setText(device.ppi > 0 ? String.valueOf(device.ppi) : "");
    customRes.addRow(ppiInput);

    // 「填入本机分辨率/PPI」与「清空」紧跟在 PPI 行正下方（作用于宽/高/PPI 三行，与原型顺序一致）
    LinearLayout btnRow = new LinearLayout(this);
    btnRow.setOrientation(LinearLayout.HORIZONTAL);
    btnRow.setGravity(Gravity.CENTER_VERTICAL);
    btnRow.setPadding(UiTheme.dp(this, 16f), UiTheme.dp(this, 8f),
      UiTheme.dp(this, 16f), UiTheme.dp(this, 10f));
    TextView fillBtn = UiButtons.create(this, getString(R.string.ui_cfg_fill_local), UiButtons.SOFT, v -> {
      widthInput.setText(String.valueOf(dm.widthPixels));
      heightInput.setText(String.valueOf(dm.heightPixels));
      ppiInput.setText(String.valueOf(dm.densityDpi));
    });
    LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(0, UiTheme.dp(this, 38f), 3f);
    fLp.setMarginEnd(UiTheme.dp(this, 10f));
    fillBtn.setLayoutParams(fLp);
    TextView clearBtn = UiButtons.create(this, getString(R.string.ui_cfg_clear), UiButtons.SECONDARY, v -> {
      widthInput.setText("");
      heightInput.setText("");
      ppiInput.setText("");
    });
    clearBtn.setLayoutParams(new LinearLayout.LayoutParams(0, UiTheme.dp(this, 38f), 2f));
    btnRow.addView(fillBtn);
    btnRow.addView(clearBtn);
    customRes.addRow(btnRow);

    // 桌面扩展屏空闲回收时间：保存后立即动态写入被控端现有桌面驻留屏 .cfg，holder 10 秒内热生效
    final int[] idleChoices = {15, 30, 60, 120, 0};
    final String[] idleLabels = new String[idleChoices.length];
    idleLabels[0] = getString(R.string.ui_cfg_vd_idle_15m);
    for (int i = 1; i < idleChoices.length - 1; i++) {
      idleLabels[i] = getString(R.string.ui_cfg_vd_idle_min_fmt, idleChoices[i]);
    }
    idleLabels[idleChoices.length - 1] = getString(R.string.ui_cfg_vd_idle_never);
    int idleIdx = -1;
    for (int i = 0; i < idleChoices.length; i++) if (idleChoices[i] == device.launcherVdIdleMinutes) idleIdx = i;
    final String initialIdleLabel = idleIdx >= 0 ? idleLabels[idleIdx]
      : (device.launcherVdIdleMinutes <= 0 ? getString(R.string.ui_cfg_vd_idle_never)
        : getString(R.string.ui_cfg_vd_idle_min_fmt, device.launcherVdIdleMinutes));
    final int[] selIdle = {Math.max(0, idleIdx)};
    SettingChoiceRow idleRow = new SettingChoiceRow(this)
      .setTitle(getString(R.string.ui_cfg_vd_idle_timeout))
      .setDetail(getString(R.string.ui_cfg_vd_idle_timeout_detail))
      .setValue(initialIdleLabel);
    idleRow.setOnClickListener(v -> ChoicePicker.show(this, false, getString(R.string.ui_cfg_vd_idle_timeout),
      idleLabels, selIdle[0], index -> {
        selIdle[0] = index;
        device.launcherVdIdleMinutes = idleChoices[index];
        idleRow.setValue(idleLabels[index]);
      }));
    customRes.addRow(idleRow);

  }

  // ===== Tab 2：电源操作（ADB，互斥动作收敛为单行选项 + 点击弹框单选） =====
  private void buildPowerTab(LinearLayout page) {
    TextView callout = new TextView(this);
    callout.setText(R.string.ui_power_radio_callout);
    callout.setTextSize(12.5f);
    callout.setLineSpacing(2f, 1.2f);
    callout.setTextColor(UiTheme.primaryText(this));
    int cpH = UiTheme.dp(this, 14f);
    callout.setPadding(cpH, UiTheme.dp(this, 12f), cpH, UiTheme.dp(this, 12f));
    callout.setBackground(UiTheme.round(UiTheme.primarySoft(this), UiTheme.dp(this, 14f)));
    LinearLayout.LayoutParams calLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    calLp.setMargins(UiTheme.dp(this, 4f), UiTheme.dp(this, 4f), UiTheme.dp(this, 4f), UiTheme.dp(this, 10f));
    callout.setLayoutParams(calLp);
    page.addView(callout);

    // 连接后操作
    UiCardGroup conn = addSection(page, getString(R.string.ui_cfg_conn_adb), R.drawable.ui_ic_sun);
    String[] blTitles = {getString(R.string.ui_radio_none), getString(R.string.ui_radio_wake), getString(R.string.ui_radio_sleep)};
    String[] blSubs = {getString(R.string.ui_radio_none_sub), getString(R.string.ui_radio_wake_sub), getString(R.string.ui_radio_sleep_sub)};
    int cbSel = device.wakeOnConnectAdb ? 1 : (device.sleepOnConnectAdb ? 2 : 0);
    addPowerChoiceRow(conn, getString(R.string.ui_opt_connect_backlight), blTitles, blSubs, cbSel, idx -> {
      device.wakeOnConnectAdb = idx == 1;
      device.sleepOnConnectAdb = idx == 2;
    });

    String[] lkTitles = {getString(R.string.ui_radio_none), getString(R.string.ui_radio_lock), getString(R.string.ui_radio_unlock)};
    String[] lkSubs = {getString(R.string.ui_radio_none_sub), getString(R.string.ui_radio_lock_sub), getString(R.string.ui_radio_unlock_sub)};
    int clSel = device.lockOnConnectAdb ? 1 : (device.unlockOnConnectAdb ? 2 : 0);
    addPowerChoiceRow(conn, getString(R.string.ui_opt_connect_lock), lkTitles, lkSubs, clSel, idx -> {
      device.lockOnConnectAdb = idx == 1;
      device.unlockOnConnectAdb = idx == 2;
    });

    connectDelayInput = new SettingInputRow(this)
      .setTitle(getString(R.string.device_connect_op_delay))
      .numeric(false)
      .setHint("2")
      .setSuffix(getString(R.string.ui_cfg_delay_sec))
      .setHelper(getString(R.string.device_connect_op_delay_hint))
      .setText(String.valueOf(device.connectOpDelay));
    conn.addRow(connectDelayInput);

    // 断开时操作
    UiCardGroup close = addSection(page, getString(R.string.ui_cfg_close_adb), R.drawable.ui_ic_sun);
    int dbSel = device.wakeOnCloseAdb ? 1 : (device.sleepOnCloseAdb ? 2 : 0);
    addPowerChoiceRow(close, getString(R.string.ui_opt_close_backlight), blTitles, blSubs, dbSel, idx -> {
      device.wakeOnCloseAdb = idx == 1;
      device.sleepOnCloseAdb = idx == 2;
    });

    int dlSel = device.lockOnCloseAdb ? 1 : (device.unlockOnCloseAdb ? 2 : 0);
    addPowerChoiceRow(close, getString(R.string.ui_opt_close_lock), lkTitles, lkSubs, dlSel, idx -> {
      device.lockOnCloseAdb = idx == 1;
      device.unlockOnCloseAdb = idx == 2;
    });

    closeDelayInput = new SettingInputRow(this)
      .setTitle(getString(R.string.device_close_delay))
      .numeric(false)
      .setHint("2")
      .setSuffix(getString(R.string.ui_cfg_delay_sec))
      .setHelper(getString(R.string.device_close_delay_hint))
      .setText(String.valueOf(device.closeDelay));
    close.addRow(closeDelayInput);
    addSwitch(close, R.string.device_reconnect_on_close, R.string.device_reconnect_on_close_detail,
      device.reconnectOnClose, v -> device.reconnectOnClose = v);
  }

  private TextView sectionSubLabel(String text) {
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextSize(13f);
    tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    tv.setTextColor(UiTheme.textSecondary(this));
    tv.setPadding(UiTheme.dp(this, 16f), UiTheme.dp(this, 10f), UiTheme.dp(this, 16f), UiTheme.dp(this, 4f));
    return tv;
  }

  private void addPowerChoiceRow(UiCardGroup card, String title, String[] titles, String[] subs,
                                 int initialIndex, MyInterface.MyFunctionInt onPick) {
    final int[] sel = {initialIndex};
    SettingChoiceRow row = new SettingChoiceRow(this)
      .setTitle(title)
      .setDetail(subs[sel[0]])
      .setValue(titles[sel[0]]);
    row.setOnClickListener(v -> ChoicePicker.show(this, false, title, titles, sel[0], index -> {
      sel[0] = index;
      onPick.run(index);
      row.setValue(titles[index]).setDetail(subs[index]);
    }));
    card.addRow(row);
  }

  private TextView[] addPresetChips(UiCardGroup card, String label, int[] values, int current, MyInterface.MyFunctionInt onPick) {
    LinearLayout block = new LinearLayout(this);
    block.setOrientation(LinearLayout.VERTICAL);
    block.addView(sectionSubLabel(label));
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setPadding(UiTheme.dp(this, 14f), 0, UiTheme.dp(this, 14f), UiTheme.dp(this, 6f));
    TextView[] chips = new TextView[values.length];
    for (int i = 0; i < values.length; i++) {
      final int val = values[i];
      TextView chip = new TextView(this);
      chip.setText(String.valueOf(val));
      chip.setTextSize(13f);
      chip.setGravity(Gravity.CENTER);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiTheme.dp(this, 40f), 1f);
      if (i > 0) lp.setMarginStart(UiTheme.dp(this, 7f));
      chip.setLayoutParams(lp);
      chip.setOnClickListener(v -> {
        onPick.run(val);
        highlightPresetChips(chips, values, val);
      });
      chips[i] = chip;
      row.addView(chip);
    }
    highlightPresetChips(chips, values, current);
    block.addView(row);
    card.addRow(block);
    return chips;
  }

  private void highlightPresetChips(TextView[] chips, int[] values, int current) {
    int selIdx = -1;
    for (int i = 0; i < values.length; i++) if (values[i] == current) { selIdx = i; break; }
    styleChipRow(chips, selIdx);
  }

  private void styleChipRow(TextView[] chips, int selIdx) {
    for (int i = 0; i < chips.length; i++) {
      if (chips[i] == null) continue;
      boolean sel = i == selIdx;
      chips[i].setTypeface(sel ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
      if (sel) {
        chips[i].setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(this), UiTheme.dp(this, 12f),
          UiTheme.primaryBorder(this), UiTheme.strokePx(this, 1f), UiTheme.color(this, R.color.ui_ripple)));
        chips[i].setTextColor(UiTheme.primaryText(this));
      } else {
        chips[i].setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 12f),
          UiTheme.color(this, R.color.ui_ripple_neutral)));
        chips[i].setTextColor(UiTheme.textSecondary(this));
      }
    }
  }

  private void styleCodecCards(LinearLayout[] cards, TextView[] titles, TextView[] subs, int selIdx) {
    for (int i = 0; i < cards.length; i++) {
      boolean sel = i == selIdx;
      if (sel) {
        cards[i].setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(this), UiTheme.dp(this, 13f),
          UiTheme.primaryText(this), UiTheme.strokePx(this, 1.4f), UiTheme.color(this, R.color.ui_ripple)));
      } else {
        cards[i].setBackground(UiTheme.rippleStroke(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 13f),
          UiTheme.divider(this), UiTheme.strokePx(this, 1f), UiTheme.color(this, R.color.ui_ripple_neutral)));
      }
      titles[i].setTextColor(sel ? UiTheme.primaryText(this) : UiTheme.text(this));
      subs[i].setTextColor(UiTheme.textSecondary(this));
    }
  }

  // ===== 构建工具方法 =====
  private UiCardGroup addSection(LinearLayout page, String title, int iconRes) {
    UiCardGroup card = new UiCardGroup(this);
    UiSections.addSection(page, card, iconRes, title);
    return card;
  }

  private void addNote(LinearLayout parent, String text) {
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextSize(12f);
    tv.setLineSpacing(0f, 1.25f);
    tv.setTextColor(UiTheme.textSecondary(this));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    if (parent instanceof UiCardGroup) {
      int h = UiTheme.dp(this, 16f);
      tv.setPadding(h, UiTheme.dp(this, 12f), h, UiTheme.dp(this, 4f));
      lp.topMargin = 0;
    } else {
      lp.setMargins(UiTheme.dp(this, 4f), UiTheme.dp(this, 6f), UiTheme.dp(this, 4f), 0);
    }
    tv.setLayoutParams(lp);
    parent.addView(tv);
  }

  private SettingSwitchRow addSwitch(UiCardGroup card, int titleRes, int detailRes,
                                     boolean initial, MyInterface.MyFunctionBoolean listener) {
    SettingSwitchRow row = new SettingSwitchRow(this)
      .setTitle(getString(titleRes))
      .setDetail(detailRes != 0 ? getString(detailRes) : null)
      .init(initial, listener);
    card.addRow(row);
    return row;
  }

  private void addAdbKeyboardRow(UiCardGroup card) {
    UiActionRowBinding bRow = UiActionRowBinding.inflate(getLayoutInflater(), card, false);
    bRow.getRoot().setBackground(UiTheme.ripple(UiTheme.surface(this), UiTheme.dp(this, 12f),
      UiTheme.color(this, R.color.ui_ripple_neutral)));
    bRow.iconBox.setVisibility(View.GONE);
    bRow.check.setVisibility(View.GONE);
    bRow.trailingSwitch.setVisibility(View.GONE);
    bRow.arrow.setVisibility(View.VISIBLE);
    bRow.title.setText(R.string.ui_adbkb_row_title);
    bRow.title.setTextColor(UiTheme.text(this));
    bRow.detail.setVisibility(View.VISIBLE);
    bRow.detail.setText(R.string.ui_adbkb_checking);
    bRow.detail.setTextColor(UiTheme.textSecondary(this));
    adbKbDetailText = bRow.detail;
    bRow.getRoot().setOnClickListener(v -> {
      if (adbKbRowInstalling) {
        Toast.makeText(this, R.string.ui_adbkb_installing, Toast.LENGTH_SHORT).show();
        return;
      }
      // 先实时确认是否已安装；已安装则仅刷新状态并提示，未安装则走一键安装
      top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.checkAdbKeyboardInstalledAsync(device, true, installed -> {
        if (isFinishing() || isDestroyed()) return;
        if (installed) {
          refreshAdbKbRowStatus();
          Toast.makeText(this, R.string.ui_adbkb_toast_installed_already, Toast.LENGTH_SHORT).show();
          return;
        }
        adbKbRowInstalling = true;
        if (adbKbDetailText != null) adbKbDetailText.setText(R.string.ui_adbkb_installing);
        Toast.makeText(this, R.string.ui_adbkb_installing, Toast.LENGTH_SHORT).show();
        top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.installAdbKeyboardAsync(device, null, (ok, detail) -> {
          adbKbRowInstalling = false;
          if (isFinishing() || isDestroyed()) return;
          refreshAdbKbRowStatus();
          if (ok) {
            Toast.makeText(this, R.string.ui_adbkb_install_ok, Toast.LENGTH_SHORT).show();
          } else {
            String msg = getString(R.string.ui_adbkb_install_fail);
            if (detail != null && !detail.isEmpty()) msg = msg + "\n" + detail;
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
          }
        });
      });
    });
    card.addRow(bRow.getRoot());
    refreshAdbKbRowStatus();
  }

  private void refreshAdbKbRowStatus() {
    if (adbKbDetailText == null || device == null) return;
    top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.checkAdbKeyboardInstalledAsync(device, true, installed -> {
      if (isFinishing() || isDestroyed() || adbKbDetailText == null || adbKbRowInstalling) return;
      adbKbDetailText.setText(installed ? R.string.ui_adbkb_status_installed : R.string.ui_adbkb_status_missing);
    });
  }

  private void addUuidRow(UiCardGroup card) {
    UiActionRowBinding bRow = UiActionRowBinding.inflate(getLayoutInflater(), card, false);
    bRow.getRoot().setBackground(UiTheme.ripple(UiTheme.surface(this), UiTheme.dp(this, 12f),
      UiTheme.color(this, R.color.ui_ripple_neutral)));
    bRow.iconBox.setVisibility(View.GONE);
    bRow.check.setVisibility(View.GONE);
    bRow.trailingSwitch.setVisibility(View.GONE);
    bRow.arrow.setVisibility(View.GONE);
    bRow.title.setText(R.string.ui_cfg_uuid_label);
    bRow.title.setTextColor(UiTheme.text(this));
    bRow.detail.setVisibility(View.VISIBLE);
    bRow.detail.setText(device.uuid);
    bRow.detail.setTextColor(UiTheme.textSecondary(this));
    bRow.getRoot().setOnClickListener(v -> {
      AppData.clipBoard.setPrimaryClip(ClipData.newPlainText(ClipDescription.MIMETYPE_TEXT_PLAIN, device.uuid));
      Toast.makeText(this, R.string.toast_copy, Toast.LENGTH_SHORT).show();
    });
    card.addRow(bRow.getRoot());
  }

  private List<Integer> withCurrent(int[] base, int current, boolean desc) {
    List<Integer> list = new ArrayList<>();
    for (int v : base) list.add(v);
    if (!list.contains(current)) {
      list.add(current);
      if (desc) Collections.sort(list, (a, c) -> Integer.compare(c, a));
    }
    return list;
  }

  private static void applyConfig(Device d, Device cfg) {
    d.maxFps = cfg.maxFps; d.maxVideoBit = cfg.maxVideoBit; d.maxSize = cfg.maxSize;
    d.setVideoCodec(cfg.getVideoCodec()); d.ppi = cfg.ppi;
    d.videoDecodeMode = cfg.videoDecodeMode;
    d.customResolutionOnConnect = cfg.customResolutionOnConnect;
    d.customResolutionWidth = cfg.customResolutionWidth; d.customResolutionHeight = cfg.customResolutionHeight;
    d.isAudio = cfg.isAudio; d.listenClip = cfg.listenClip;
    d.wakeOnConnect = cfg.wakeOnConnect; d.lightOffOnConnect = cfg.lightOffOnConnect;
    d.showNavBarOnConnect = cfg.showNavBarOnConnect; d.changeToFullOnConnect = cfg.changeToFullOnConnect;
    d.followSystemRotation = cfg.followSystemRotation;
    d.keepWakeOnRunning = cfg.keepWakeOnRunning; d.changeResolutionOnRunning = cfg.changeResolutionOnRunning;
    d.dragResize = cfg.dragResize;
    d.smallToMiniOnRunning = cfg.smallToMiniOnRunning; d.fullToMiniOnRunning = cfg.fullToMiniOnRunning;
    d.miniTimeoutOnRunning = cfg.miniTimeoutOnRunning;
    d.wakeOnConnectAdb = cfg.wakeOnConnectAdb; d.sleepOnConnectAdb = cfg.sleepOnConnectAdb;
    d.lockOnConnectAdb = cfg.lockOnConnectAdb; d.unlockOnConnectAdb = cfg.unlockOnConnectAdb;
    d.connectOpDelay = cfg.connectOpDelay;
    d.wakeOnCloseAdb = cfg.wakeOnCloseAdb; d.sleepOnCloseAdb = cfg.sleepOnCloseAdb;
    d.lockOnCloseAdb = cfg.lockOnCloseAdb; d.unlockOnCloseAdb = cfg.unlockOnCloseAdb;
    d.reconnectOnClose = cfg.reconnectOnClose;
    d.closeDelay = cfg.closeDelay;
    d.taskSwitchAnimMs = cfg.taskSwitchAnimMs;
    d.launcherVdIdleMinutes = cfg.launcherVdIdleMinutes;
  }

  // ===== 局域网扫描（使用线程安全的 LanScanner + 底部抽屉结果） =====
  private void scanAddress() {
    UiProgressDialog progress = new UiProgressDialog(this, getString(R.string.ui_scanning))
      .setIndeterminate(getString(R.string.ui_scan_lan_hint));
    progress.show();
    LanScanner.scan(hosts -> {
      progress.dismiss();
      if (isFinishing() || isDestroyed()) return;
      showScanResults(hosts);
    });
  }

  private void showScanResults(List<LanScanner.Host> hosts) {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.device_scan_device_list))
      .setSubtitle(getString(R.string.ui_scan_result_subtitle));
    LinearLayout box = UiMenuRows.container(this);
    if (hosts.isEmpty()) {
      TextView empty = new TextView(this);
      empty.setText(getString(R.string.ui_scan_empty));
      empty.setTextColor(UiTheme.textSecondary(this));
      empty.setTextSize(14f);
      int p = UiTheme.dp(this, 20f);
      empty.setPadding(p, UiTheme.dp(this, 24f), p, UiTheme.dp(this, 24f));
      box.addView(empty);
    } else {
      for (LanScanner.Host h : hosts) {
        UiMenuRows.addAction(box, R.drawable.ui_ic_wifi, true, h.ip,
          h.self ? getString(R.string.ui_lan_device_local) : null, false, false, () -> {
            if (addressInput != null) {
              addressInput.setText(h.ip);
              addressInput.setError(null);
            }
            sheet.dismiss();
          });
      }
    }
    sheet.setScrollContent(box, 400f);
    sheet.addButton(getString(R.string.ui_scan_again), UiBottomSheetDialog.BUTTON_PRIMARY,
      dialog -> { scanAddress(); return true; });
    sheet.addButton(getString(R.string.ui_close), UiBottomSheetDialog.BUTTON_SECONDARY,
      (UiBottomSheetDialog.ButtonHandler) null);
    sheet.show();
  }

  // ===== 保存 =====
  private void hideKeyboard() {
    View focus = getCurrentFocus();
    if (focus != null) {
      InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
      if (imm != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
      focus.clearFocus();
    }
  }

  private void failOn(int tab, SettingInputRow row, String errorMsg) {
    row.setError(errorMsg);
    selectTab(tab);
    Toast.makeText(this, R.string.toast_config, Toast.LENGTH_SHORT).show();
  }

  private void saveConfig() {
    hideKeyboard();
    String name = nameInput.getText().trim();
    if (name.isEmpty() && isNew && addressInput != null) name = addressInput.getText().trim();
    if (name.isEmpty() || "----".equals(name)) {
      failOn(0, nameInput, getString(R.string.ui_err_name_required));
      return;
    }
    if (!device.isLinkDevice() && addressInput != null) {
      String address = addressInput.getText().trim();
      if (address.isEmpty()) {
        failOn(0, addressInput, getString(R.string.ui_address_error));
        return;
      }
      String portStr = portInput.getText().trim();
      int port;
      try { port = Integer.parseInt(portStr); } catch (Exception e) { port = -1; }
      if (port < 1 || port > 65535) {
        failOn(0, portInput, getString(R.string.ui_port_error));
        return;
      }
      device.address = address;
      device.adbPort = port;
    } else {
      device.address = device.uuid;
    }
    device.name = name;

    // PPI：空=0（跟随本机 PPI），非法或负数给行内错误提示
    String ppiStr = ppiInput.getText().trim();
    int ppi = 0;
    if (!ppiStr.isEmpty()) {
      try { ppi = Integer.parseInt(ppiStr); } catch (Exception e) { ppi = -1; }
      if (ppi < 0) {
        failOn(1, ppiInput, getString(R.string.toast_config));
        return;
      }
    }

    // 自定义分辨率：宽和高必须同时填写或同时留空
    String wStr = widthInput.getText().trim();
    String hStr = heightInput.getText().trim();
    int w = parsePositive(wStr), h = parsePositive(hStr);
    if (w < 0) { failOn(1, widthInput, getString(R.string.toast_config)); return; }
    if (h < 0) { failOn(1, heightInput, getString(R.string.toast_config)); return; }
    if ((w > 0 && h == 0) || (w == 0 && h > 0)) {
      failOn(1, w == 0 ? widthInput : heightInput, getString(R.string.ui_cfg_res_both_error));
      return;
    }

    device.ppi = ppi;
    device.customResolutionWidth = w;
    device.customResolutionHeight = h;
    device.customResolutionOnConnect = w > 0 && h > 0;
    device.connectOpDelay = parseDelay(connectDelayInput.getText().trim());
    device.closeDelay = parseDelay(closeDelayInput.getText().trim());
    int switchAnimMs = parseSwitchAnimMs(taskSwitchAnimInput.getText().trim());
    if (switchAnimMs < 0) {
      failOn(0, taskSwitchAnimInput, getString(R.string.ui_err_task_switch_anim));
      return;
    }
    device.taskSwitchAnimMs = switchAnimMs;

    if (isNew) {
      AppData.dbHelper.insert(device);
    } else {
      Device before = AppData.dbHelper.getByUUID(device.uuid);
      int oldIdleMinutes = before != null ? before.launcherVdIdleMinutes : 15;
      AppData.dbHelper.update(device);
      if (oldIdleMinutes != device.launcherVdIdleMinutes) {
        long idleMs = device.launcherVdIdleMinutes <= 0 ? 0L : device.launcherVdIdleMinutes * 60L * 1000L;
        top.saymzx.easycontrol.app.scrcpy.VdHolderManager.updateLauncherIdleTimeoutAsync(device, idleMs);
      }
    }
    for (int i = 0; i < AdbTools.devicesList.size(); i++) {
      if (AdbTools.devicesList.get(i).uuid.equals(device.uuid)) {
        AdbTools.devicesList.set(i, device);
        break;
      }
    }
    Intent updateIntent = new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST);
    updateIntent.setPackage(getPackageName());
    sendBroadcast(updateIntent);
    Toast.makeText(this, R.string.toast_success, Toast.LENGTH_SHORT).show();
    finish();
  }

  /** 返回 >=0 数值（空串为 0），非数字返回 -1。 */
  private int parsePositive(String s) {
    if (s == null || s.trim().isEmpty()) return 0;
    try {
      int v = Integer.parseInt(s.trim());
      return v >= 0 ? v : -1;
    } catch (Exception e) { return -1; }
  }

  private int parseDelay(String s) {
    try {
      int d = (s == null || s.isEmpty()) ? 2 : Integer.parseInt(s);
      return (d >= 0 && d <= 60) ? d : 2;
    } catch (Exception e) { return 2; }
  }

  private int parseSwitchAnimMs(String s) {
    if (s == null || s.trim().isEmpty()) return 1200;
    try {
      double sec = Double.parseDouble(s.trim());
      int ms = (int) Math.round(sec * 1000.0);
      return (ms >= 100 && ms <= 10000) ? ms : -1;
    } catch (Exception e) { return -1; }
  }

  private static String formatSwitchAnimSec(int ms) {
    if (ms <= 0) ms = 1200;
    return String.format(java.util.Locale.US, "%.1f", ms / 1000f);
  }
}
