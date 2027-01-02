package top.saymzx.easycontrol.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import top.saymzx.easycontrol.app.databinding.ActivitySetBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.helper.CacheManager;
import top.saymzx.easycontrol.app.helper.LocalApkInstaller;
import top.saymzx.easycontrol.app.helper.MyBroadcastReceiver;
import top.saymzx.easycontrol.app.helper.PerfHudItems;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.ChoicePicker;
import top.saymzx.easycontrol.app.ui.MaxHeightScrollView;
import top.saymzx.easycontrol.app.ui.SettingChoiceRow;
import top.saymzx.easycontrol.app.ui.SettingInputRow;
import top.saymzx.easycontrol.app.ui.SettingSwitchRow;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiCardGroup;
import top.saymzx.easycontrol.app.ui.UiMenuRows;
import top.saymzx.easycontrol.app.ui.UiProgressDialog;
import top.saymzx.easycontrol.app.ui.UiSections;
import top.saymzx.easycontrol.app.ui.UiTheme;
import top.saymzx.easycontrol.app.ui.UiTopBar;

public class SetActivity extends top.saymzx.easycontrol.app.ui.LcActivity {
  private static final int REQUEST_IMPORT_FILE = 1;
  private static final int REQUEST_EXPORT_FILE = 2;

  private ActivitySetBinding b;
  private UiTopBar topBar;
  private android.view.View settingsScrollView;
  private android.widget.FrameLayout settingsStage;
  private boolean settingsHeaderListenerBound = false;
  private LinearLayout settingsRail;
  private LinearLayout settingsBodyRow;
  private final java.util.List<TextView> settingsRailItems = new java.util.ArrayList<>();
  private final java.util.List<java.util.List<android.view.View>> settingsGroups = new java.util.ArrayList<>();
  private int settingsCategory = 0;
  private String pendingExportJson = null;
  private UiBottomSheetDialog cacheSheet = null;
  private java.io.File pendingInstallLocalFile = null;

  private SettingSwitchRow hudMasterRow;
  private SettingSwitchRow hudShowTitleRow;
  private SettingChoiceRow hudStyleRow;
  private SettingChoiceRow hudItemsRow;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);
    b = ActivitySetBinding.inflate(getLayoutInflater());
    setContentView(b.getRoot());
    if (savedInstanceState != null) {
      String pendingPath = savedInstanceState.getString("pending_install_local_file");
      if (pendingPath != null) pendingInstallLocalFile = new java.io.File(pendingPath);
    }

    topBar = new UiTopBar(this);
    topBar.setBackVisible(true);
    topBar.setTitle(getString(R.string.set_title));
    topBar.setSubtitle(getString(R.string.ui_settings_toolbox_sub));
    topBar.setOnBackClickListener(v -> finish());
    b.topBarContainer.addView(topBar);

    drawUi();
    applyResponsiveLayout();
    // 键盘弹出时自动避让：输入框滚到键盘与悬浮顶栏之间（兼容 EMUI 下 resize 不生效的情况）
    top.saymzx.easycontrol.app.ui.KeyboardAvoidHelper.attach(this, b.topBarContainer, null);
  }

  // 列表穿透顶栏与状态栏：右侧列表（及横屏左侧分类栏）铺到屏幕顶边，顶栏半透明悬浮在最上层
  private void prepareSettingsStage(LinearLayout root) {
    root.setTag(top.saymzx.easycontrol.app.R.id.ui_tag_edge_top, Boolean.TRUE);
    root.setPadding(root.getPaddingLeft(), 0, root.getPaddingRight(), root.getPaddingBottom());
    if (settingsStage == null) settingsStage = new android.widget.FrameLayout(this);
    settingsStage.removeAllViews();
    root.removeAllViews();
    root.addView(settingsStage, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    b.topBarContainer.setBackground(UiTheme.headerScrim(this));
    if (!settingsHeaderListenerBound) {
      settingsHeaderListenerBound = true;
      b.topBarContainer.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
        if (bottom - top != oldBottom - oldTop) applySettingsOverlayPadding();
      });
    }
    updateSettingsTopBarPadding();
  }

  private void attachSettingsHeader() {
    if (b.topBarContainer.getParent() instanceof ViewGroup) {
      ((ViewGroup) b.topBarContainer.getParent()).removeView(b.topBarContainer);
    }
    android.widget.FrameLayout.LayoutParams headerLp = new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
    settingsStage.addView(b.topBarContainer, headerLp);
    b.topBarContainer.bringToFront();
  }

  private void updateSettingsTopBarPadding() {
    int sbH = UiTheme.statusBarHeight(this);
    b.topBarContainer.setPadding(b.topBarContainer.getPaddingLeft(), sbH,
      b.topBarContainer.getPaddingRight(), b.topBarContainer.getPaddingBottom());
  }

  private void applySettingsOverlayPadding() {
    if (settingsScrollView == null || b == null) return;
    int sbH = UiTheme.statusBarHeight(this);
    int measuredH = b.topBarContainer.getHeight();
    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    int headerH = measuredH > sbH ? measuredH
      : sbH + (topBar != null && topBar.getMinimumHeight() > 0 ? topBar.getMinimumHeight() : UiTheme.dp(this, land ? 46f : 58f));
    if (settingsScrollView instanceof ViewGroup) ((ViewGroup) settingsScrollView).setClipToPadding(false);
    settingsScrollView.setPadding(settingsScrollView.getPaddingLeft(), headerH,
      settingsScrollView.getPaddingRight(), settingsScrollView.getPaddingBottom());
    if (land && settingsBodyRow != null) {
      settingsBodyRow.setClipToPadding(false);
      settingsBodyRow.setPadding(0, headerH, 0, 0);
    }
  }
  // 横屏：左侧自动提取各分组标题作为纵向分类菜单，点击切换右侧只显示当前分类卡片（干净聚焦不用长滚）；
  // 竖屏恢复全部展开的连续列表。设置项 View 实例不动，开关与输入状态不丢。
  private void applyResponsiveLayout() {
    if (b == null) return;
    LinearLayout root = (LinearLayout) b.getRoot();
    // ScrollView 引用必须在横竖分支判断之前初始化，否则竖屏首次进入时字段为 null 会把原容器摘空导致白屏
    if (settingsScrollView == null && b.settingsContainer.getParent() instanceof android.view.View) {
      settingsScrollView = (android.view.View) b.settingsContainer.getParent();
    }
    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    if (topBar != null) topBar.setCompact(land);

    // 收集 settingsContainer 里的 [分组标题, 分组卡片] 配对
    settingsGroups.clear();
    for (int i = 0; i < b.settingsContainer.getChildCount(); i++) {
      android.view.View child = b.settingsContainer.getChildAt(i);
      if (child instanceof top.saymzx.easycontrol.app.ui.UiSections.UiSectionHeader
          && i + 1 < b.settingsContainer.getChildCount()) {
        java.util.List<android.view.View> pair = new java.util.ArrayList<>();
        pair.add(child);
        pair.add(b.settingsContainer.getChildAt(i + 1));
        settingsGroups.add(pair);
        i++; // 跳过紧随其后的卡片
      } else {
        java.util.List<android.view.View> single = new java.util.ArrayList<>();
        single.add(child);
        settingsGroups.add(single);
      }
    }

    if (land && !settingsGroups.isEmpty()) {
      if (settingsCategory < 0 || settingsCategory >= settingsGroups.size()) settingsCategory = 0;

      if (settingsBodyRow == null) {
        settingsBodyRow = new LinearLayout(this);
        settingsBodyRow.setOrientation(LinearLayout.HORIZONTAL);
      } else {
        settingsBodyRow.removeAllViews();
      }
      if (settingsRail == null) {
        settingsRail = new LinearLayout(this);
        settingsRail.setOrientation(LinearLayout.VERTICAL);
      } else {
        settingsRail.removeAllViews();
      }
      settingsRail.setBackground(UiTheme.round(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 14f)));
      settingsRail.setPadding(UiTheme.dp(this, 8f), UiTheme.dp(this, 10f),
        UiTheme.dp(this, 8f), UiTheme.dp(this, 10f));
      settingsRailItems.clear();

      for (int i = 0; i < settingsGroups.size(); i++) {
        java.util.List<android.view.View> pair = settingsGroups.get(i);
        CharSequence title = "设置";
        if (!pair.isEmpty() && pair.get(0) instanceof top.saymzx.easycontrol.app.ui.UiSections.UiSectionHeader) {
          title = ((top.saymzx.easycontrol.app.ui.UiSections.UiSectionHeader) pair.get(0)).getTitleText();
        }
        final int idx = i;
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(13.5f);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setPadding(UiTheme.dp(this, 12f), 0, UiTheme.dp(this, 8f), 0);
        tv.setMaxLines(2);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.height = UiTheme.dp(this, 46f);
        lp.bottomMargin = UiTheme.dp(this, 4f);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
          settingsCategory = idx;
          applyResponsiveLayout();
          if (settingsScrollView instanceof android.widget.ScrollView) {
            ((android.widget.ScrollView) settingsScrollView).scrollTo(0, 0);
          }
        });
        settingsRailItems.add(tv);
        settingsRail.addView(tv);
      }
      // 导航栏过长时在横屏高度有限情况下可上下滚动；先摘除 settingsRail 旧 parent 再挂载到新滚动容器
      if (settingsRail.getParent() instanceof ViewGroup) {
        ((ViewGroup) settingsRail.getParent()).removeView(settingsRail);
      }
      settingsBodyRow.removeAllViews();
      android.widget.ScrollView railScroll = new android.widget.ScrollView(this);
      railScroll.setVerticalScrollBarEnabled(false);
      railScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
      railScroll.addView(settingsRail, new android.widget.ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      LinearLayout.LayoutParams railOuterLp = new LinearLayout.LayoutParams(
        UiTheme.dp(this, 176f), ViewGroup.LayoutParams.MATCH_PARENT);
      railOuterLp.setMarginStart(UiTheme.dp(this, 10f));
      railOuterLp.rightMargin = UiTheme.dp(this, 6f);
      railOuterLp.topMargin = UiTheme.dp(this, 4f);
      railOuterLp.bottomMargin = UiTheme.dp(this, 10f);
      settingsBodyRow.addView(railScroll, railOuterLp);

      prepareSettingsStage(root);
      // 左侧分类栏固定在顶栏下方（settingsBodyRow 顶部留出 headerH 内边距）；
      // 右侧设置列表直接铺满屏幕顶边（leftMargin 对齐分类栏右侧 10+176+6=192dp），滚动内容可穿到顶栏与状态栏下
      settingsStage.addView(settingsBodyRow, new android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      if (settingsScrollView != null) {
        if (settingsScrollView.getParent() instanceof ViewGroup) {
          ((ViewGroup) settingsScrollView.getParent()).removeView(settingsScrollView);
        }
        android.widget.FrameLayout.LayoutParams svLp = new android.widget.FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        svLp.leftMargin = UiTheme.dp(this, 192f);
        settingsStage.addView(settingsScrollView, svLp);
      }
      attachSettingsHeader();

      for (int i = 0; i < settingsGroups.size(); i++) {
        boolean show = i == settingsCategory;
        for (android.view.View v : settingsGroups.get(i)) v.setVisibility(show ? View.VISIBLE : View.GONE);
      }
      b.settingsContainer.setPadding(UiTheme.dp(this, 14f), UiTheme.dp(this, 4f),
        UiTheme.dp(this, 14f), UiTheme.dp(this, 16f));
      top.saymzx.easycontrol.app.ui.UiScreen.applyInputRowsOrientation(b.settingsContainer, true);
      refreshSettingsRailSelection();
    } else {
      if (settingsRail != null) settingsRail.removeAllViews();
      settingsBodyRow = null;
      settingsRail = null;
      if (settingsScrollView != null && settingsScrollView.getParent() instanceof ViewGroup) {
        ((ViewGroup) settingsScrollView.getParent()).removeView(settingsScrollView);
      }
      prepareSettingsStage(root);
      if (settingsScrollView != null) {
        settingsScrollView.setVisibility(View.VISIBLE);
        settingsStage.addView(settingsScrollView, new android.widget.FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      }
      attachSettingsHeader();
      for (java.util.List<android.view.View> group : settingsGroups) {
        for (android.view.View v : group) v.setVisibility(View.VISIBLE);
      }
      b.settingsContainer.setPadding(UiTheme.dp(this, 16f), 0, UiTheme.dp(this, 16f), UiTheme.dp(this, 32f));
      top.saymzx.easycontrol.app.ui.UiScreen.applyInputRowsOrientation(b.settingsContainer, false);
    }
    applySettingsOverlayPadding();
  }

  private void refreshSettingsRailSelection() {
    for (int i = 0; i < settingsRailItems.size(); i++) {
      TextView tv = settingsRailItems.get(i);
      boolean sel = i == settingsCategory;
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

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    applyResponsiveLayout();
  }

  @Override
  protected void onResume() {
    super.onResume();
    ViewTools.recreateIfLocaleChanged(this);
    if (hudPreviewContent != null) refreshHudPreview();
    // 从「外观与主题」二级页返回时同步外观行右侧当前模式文本
    if (appearanceRow != null) appearanceRow.setValue(
      top.saymzx.easycontrol.app.ui.ThemeHelper.modeLabel(this, AppData.setting.getThemeMode()));
    if (logEntryRow != null) {
      new Thread(() -> {
        final String sizeText = top.saymzx.easycontrol.app.helper.LogManager.formatSize(
          top.saymzx.easycontrol.app.helper.LogManager.getSizeBytes());
        runOnUiThread(() -> {
          if (!isFinishing() && !isDestroyed() && logEntryRow != null) logEntryRow.setValue(sizeText);
        });
      }, "log-size-peek").start();
    }
  }

  private SettingChoiceRow appearanceRow;
  private SettingChoiceRow logEntryRow;
  private TextView hudPreviewLabel;
  private LinearLayout hudPreviewContent;

  private void drawUi() {
    LinearLayout container = b.settingsContainer;
    container.removeAllViews();

    // ===== 1. 外观（原型全局设置首组） =====
    UiCardGroup appearanceCard = new UiCardGroup(this);
    appearanceRow = choiceRow(getString(R.string.ui_appearance_title), getString(R.string.ui_appearance_row_sub),
      top.saymzx.easycontrol.app.ui.ThemeHelper.modeLabel(this, AppData.setting.getThemeMode()),
      v -> startActivity(new Intent(this, AppearanceActivity.class)));
    appearanceCard.addRow(appearanceRow);
    UiSections.addSection(container, appearanceCard, R.drawable.ui_ic_settings, getString(R.string.ui_section_global_appearance));

    // ===== 2. 音画与体验（音画开关 + 语言） =====
    UiCardGroup avCard = new UiCardGroup(this);
    avCard.addRow(new SettingSwitchRow(this)
      .setTitle(getString(R.string.set_av_sync))
      .setDetail(getString(R.string.set_av_sync_detail))
      .init(AppData.setting.getAvSyncEnabled(), val -> AppData.setting.setAvSyncEnabled(val)));
    boolean isZh = !"en".equals(AppData.setting.getLocale());
    SettingChoiceRow langRow = new SettingChoiceRow(this)
      .setTitle(getString(R.string.set_other_locale))
      .setValue(isZh ? getString(R.string.ui_language_value_zh) : getString(R.string.ui_language_value_en));
    langRow.setOnClickListener(v -> ChoicePicker.show(this, false, getString(R.string.set_other_locale),
      new String[]{getString(R.string.ui_language_zh), getString(R.string.ui_language_en)}, isZh ? 0 : 1, true,
      index -> {
        AppData.setting.setLocale(index == 0 ? "zh" : "en");
        ViewTools.setLocale(this);
        recreate();
      }));
    avCard.addRow(langRow);
    UiSections.addSection(container, avCard, R.drawable.ui_ic_volume, getString(R.string.ui_section_av_experience));

    // ===== 3. 性能信息 HUD（内嵌实时预览） =====
    UiCardGroup hud = new UiCardGroup(this);
    hudMasterRow = new SettingSwitchRow(this)
      .setTitle(getString(R.string.set_perf_hud))
      .setDetail(getString(R.string.set_perf_hud_detail))
      .init(AppData.setting.getPerfHudEnabled(), val -> {
        AppData.setting.setPerfHudEnabled(val);
        updateHudRowsEnabled();
        refreshHudPreview();
      });
    hud.addRow(hudMasterRow);

    hudShowTitleRow = new SettingSwitchRow(this)
      .setTitle(getString(R.string.set_perf_hud_show_title))
      .setDetail(getString(R.string.set_perf_hud_show_title_detail))
      .init(AppData.setting.getPerfHudShowTitle(), val -> {
        AppData.setting.setPerfHudShowTitle(val);
        refreshHudPreview();
      });
    hud.addRow(hudShowTitleRow);

    String[] hudStyles = {getString(R.string.set_perf_hud_vertical), getString(R.string.set_perf_hud_horizontal)};
    hudStyleRow = new SettingChoiceRow(this)
      .setTitle(getString(R.string.set_perf_hud_style))
      .setValue(AppData.setting.getPerfHudVertical() ? hudStyles[0] : hudStyles[1]);
    hudStyleRow.setOnClickListener(v -> ChoicePicker.show(this, false, getString(R.string.set_perf_hud_style),
      hudStyles, AppData.setting.getPerfHudVertical() ? 0 : 1,
      index -> {
        AppData.setting.setPerfHudVertical(index == 0);
        hudStyleRow.setValue(index == 0 ? hudStyles[0] : hudStyles[1]);
        refreshHudPreview();
      }));
    hud.addRow(hudStyleRow);

    hudItemsRow = new SettingChoiceRow(this)
      .setTitle(getString(R.string.set_perf_hud_items))
      .setValue("");
    hudItemsRow.setOnClickListener(v -> showHudItemsSheet());
    hud.addRow(hudItemsRow);

    // HUD 实时预览深色卡（原型预览区）
    LinearLayout previewWrap = new LinearLayout(this);
    previewWrap.setOrientation(LinearLayout.VERTICAL);
    previewWrap.setPadding(UiTheme.dp(this, 14f), UiTheme.dp(this, 10f), UiTheme.dp(this, 14f), UiTheme.dp(this, 14f));
    LinearLayout darkBox = new LinearLayout(this);
    darkBox.setOrientation(LinearLayout.VERTICAL);
    int bp = UiTheme.dp(this, 12f);
    darkBox.setPadding(bp, bp, bp, bp);
    darkBox.setBackground(UiTheme.round(0xFF141A26, UiTheme.dp(this, 14f)));
    LinearLayout labelRow = new LinearLayout(this);
    labelRow.setOrientation(LinearLayout.HORIZONTAL);
    labelRow.setGravity(Gravity.CENTER_VERTICAL);
    android.view.View pdot = new android.view.View(this);
    LinearLayout.LayoutParams pdl = new LinearLayout.LayoutParams(UiTheme.dp(this, 7f), UiTheme.dp(this, 7f));
    pdl.setMarginEnd(UiTheme.dp(this, 7f));
    pdot.setLayoutParams(pdl);
    pdot.setBackground(UiTheme.circle(0xFF34D399));
    labelRow.addView(pdot);
    hudPreviewLabel = new TextView(this);
    hudPreviewLabel.setText(R.string.ui_hud_preview_label);
    hudPreviewLabel.setTextSize(11f);
    hudPreviewLabel.setTextColor(0xFF34D399);
    hudPreviewLabel.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    labelRow.addView(hudPreviewLabel);
    darkBox.addView(labelRow);

    hudPreviewContent = new LinearLayout(this);
    hudPreviewContent.setPadding(0, UiTheme.dp(this, 8f), 0, 0);
    darkBox.addView(hudPreviewContent);
    previewWrap.addView(darkBox);
    hud.addRow(previewWrap);

    updateHudRowsEnabled();
    refreshHudItemsValue();
    refreshHudPreview();
    UiSections.addSection(container, hud, R.drawable.ui_ic_chart, getString(R.string.set_hud_title));

    // ===== 本机屏幕常亮：三种模式合并为一张分组卡片（模式之间细分割线分隔，开关与同模式超时输入成组） =====
    int[] modes = {0, 1, 2};
    int[] modeNames = {R.string.set_screen_on_full, R.string.set_screen_on_small, R.string.set_screen_on_mini};
    UiCardGroup screenOnCard = new UiCardGroup(this);
    for (int i = 0; i < modes.length; i++) {
      final int mode = modes[i];
      LinearLayout modeBlock = new LinearLayout(this);
      modeBlock.setOrientation(LinearLayout.VERTICAL);
      SettingSwitchRow swRow = new SettingSwitchRow(this)
        .setTitle(getString(modeNames[i]))
        .init(AppData.setting.getScreenOn(mode), val -> {
          AppData.setting.setScreenOn(mode, val);
        });

      SettingInputRow timeoutRow = new SettingInputRow(this)
        .setTitle(getString(R.string.set_screen_on_timeout))
        .setSuffix(getString(R.string.ui_timeout_seconds))
        .setHelper(getString(R.string.set_screen_on_timeout_hint))
        .numeric(false);
      timeoutRow.setText(String.valueOf(AppData.setting.getScreenOnTimeout(mode)));
      timeoutRow.setVisibility(AppData.setting.getScreenOn(mode) ? View.GONE : View.VISIBLE);
      timeoutRow.addWatcher(new TextWatcher() {
        public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
        public void afterTextChanged(Editable s) {}
        public void onTextChanged(CharSequence s, int a, int bb, int c) {
          String t = s.toString().trim();
          try {
            int v = Integer.parseInt(t);
            if (v >= 10) {
              timeoutRow.setError(null);
              AppData.setting.setScreenOnTimeout(mode, v);
            } else {
              timeoutRow.setError(getString(R.string.ui_timeout_min_error));
            }
          } catch (Exception ignored) {
            timeoutRow.setError(t.isEmpty() ? null : getString(R.string.ui_timeout_min_error));
          }
        }
      });
      swRow.setOnRowToggleListener(val -> {
        AppData.setting.setScreenOn(mode, val);
        timeoutRow.setVisibility(val ? View.GONE : View.VISIBLE);
      });
      modeBlock.addView(swRow);
      modeBlock.addView(timeoutRow);
      screenOnCard.addRow(modeBlock);
    }
    UiSections.addSection(container, screenOnCard, R.drawable.ui_ic_sun, getString(R.string.set_screen_on_title));

    // ===== 备份维护（导入导出 / 外部 IP / 缓存） =====
    UiCardGroup general = new UiCardGroup(this);
    general.addRow(choiceRow(getString(R.string.set_backup_title), getString(R.string.ui_backup_row_sub), "", v -> showBackupSheet()));
    general.addRow(choiceRow(getString(R.string.set_other_ip), null, "", v -> startActivity(new Intent(this, IpActivity.class))));
    general.addRow(choiceRow(getString(R.string.set_cache_title), getString(R.string.set_cache_detail), "", v -> showCacheDialog()));
    UiSections.addSection(container, general, R.drawable.ui_ic_backup, getString(R.string.set_backup_title));

    // ===== 日志管理（查看/导出/复制/清空入口 + 最大日志大小配置） =====
    UiCardGroup logCard = new UiCardGroup(this);
    logEntryRow = choiceRow(getString(R.string.ui_log_entry_title), getString(R.string.ui_log_entry_sub), "",
      v -> startActivity(new Intent(this, LogActivity.class)));
    logCard.addRow(logEntryRow);
    SettingInputRow logSizeRow = new SettingInputRow(this)
      .setTitle(getString(R.string.ui_log_max_size_title))
      .setSuffix("MB")
      .setHelper(getString(R.string.ui_log_max_size_hint))
      .numeric(false);
    logSizeRow.setText(String.valueOf(AppData.setting.getLogMaxSizeMb()));
    logSizeRow.addWatcher(new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
      public void afterTextChanged(Editable s) {}
      public void onTextChanged(CharSequence s, int a, int bb, int c) {
        String t = s.toString().trim();
        try {
          int v = Integer.parseInt(t);
          if (v >= top.saymzx.easycontrol.app.helper.LogManager.MIN_SIZE_MB
              && v <= top.saymzx.easycontrol.app.helper.LogManager.MAX_SIZE_MB) {
            logSizeRow.setError(null);
            AppData.setting.setLogMaxSizeMb(v);
          } else {
            logSizeRow.setError(getString(R.string.ui_log_size_error));
          }
        } catch (Exception ignored) {
          logSizeRow.setError(t.isEmpty() ? null : getString(R.string.ui_log_size_error));
        }
      }
    });
    logCard.addRow(logSizeRow);
    UiSections.addSection(container, logCard, R.drawable.ui_ic_log, getString(R.string.ui_log_section));

    // ===== 关于 =====
    UiCardGroup about = new UiCardGroup(this);
    about.addRow(choiceRow(getString(R.string.ui_perm_entry_title), getString(R.string.ui_perm_entry_sub), "",
      v -> startActivity(new Intent(this, PermissionsActivity.class))));
    about.addRow(new SettingSwitchRow(this)
      .setTitle(getString(R.string.ui_auto_check_update))
      .setDetail(getString(R.string.ui_auto_check_update_sub))
      .init(top.saymzx.easycontrol.app.helper.UpdateHelper.isAutoCheckEnabled(),
        val -> top.saymzx.easycontrol.app.helper.UpdateHelper.setAutoCheckEnabled(val)));
    about.addRow(choiceRow(getString(R.string.set_about_website), null, "", v ->
      PublicTools.startUrl(this, "https://github.com/smanx/litecontrol")));
    about.addRow(choiceRow(getString(R.string.set_about_version) + BuildConfig.VERSION_NAME, null, "", v -> checkForUpdate()));
    UiSections.addSection(container, about, R.drawable.ui_ic_info, getString(R.string.set_about_title));
  }

  private SettingChoiceRow choiceRow(String title, String detail, String value, View.OnClickListener click) {
    SettingChoiceRow row = new SettingChoiceRow(this).setTitle(title).setDetail(detail).setValue(value);
    row.setOnClickListener(click);
    return row;
  }

  private void updateHudRowsEnabled() {
    boolean on = AppData.setting.getPerfHudEnabled();
    if (hudShowTitleRow != null) { hudShowTitleRow.setRowEnabled(on); hudShowTitleRow.setEnabled(on); }
    if (hudStyleRow != null) { hudStyleRow.setRowEnabled(on); hudStyleRow.setEnabled(on); }
    if (hudItemsRow != null) { hudItemsRow.setRowEnabled(on); hudItemsRow.setEnabled(on); }
    if (hudPreviewContent != null) hudPreviewContent.setAlpha(on ? 1f : 0.45f);
  }

  private void refreshHudItemsValue() {
    if (hudItemsRow == null) return;
    boolean[] checked = top.saymzx.easycontrol.app.helper.PerfHudItems.checked(AppData.setting.getPerfHudItems());
    int n = 0;
    for (boolean c : checked) if (c) n++;
    hudItemsRow.setValue(n + " / " + checked.length);
  }

  private void refreshHudPreview() {
    if (hudPreviewContent == null || hudPreviewLabel == null) return;
    boolean vertical = AppData.setting.getPerfHudVertical();
    hudPreviewLabel.setVisibility(AppData.setting.getPerfHudShowTitle() ? android.view.View.VISIBLE : android.view.View.GONE);
    hudPreviewContent.removeAllViews();
    hudPreviewContent.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
    String csv = AppData.setting.getPerfHudItems();
    String[][] sample = {
      {"fps", "60 FPS"}, {"bitrate", "8.6 Mbps"}, {"resolution", "1080×2400"}, {"codec", "H.265"},
      {"hwdec", "HW"}, {"decode", "4.2 ms"}, {"dropped", "0"}, {"errors", "0"}, {"name", "Pixel 8 Pro"},
      {"cpu", "18%"}, {"mem", "5.2G"}, {"battery", "86%"}, {"temp", "31°C"}, {"charging", "⚡"}, {"wifi", "-48dBm"}, {"ping", "9 ms"}
    };
    LinearLayout flow = new LinearLayout(this);
    flow.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
    int count = 0;
    for (int i = 0; i < sample.length && count < 7; i++) {
      if (!top.saymzx.easycontrol.app.helper.PerfHudItems.has(csv, sample[i][0])) continue;
      TextView tv = new TextView(this);
      tv.setText(sample[i][1]);
      tv.setTextSize(11f);
      tv.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
      tv.setTextColor(count % 3 == 0 ? 0xFF818CF8 : (count % 3 == 1 ? 0xFFFFFFFF : 0xFF34D399));
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        vertical ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      if (vertical) lp.topMargin = count == 0 ? 0 : UiTheme.dp(this, 4f);
      else lp.setMarginEnd(UiTheme.dp(this, 12f));
      tv.setLayoutParams(lp);
      flow.addView(tv);
      count++;
    }
    hudPreviewContent.addView(flow);
  }

  // 手动检查更新：与启动自动检测共用同一套版本弹窗、镜像测速与自动下载安装逻辑
  private void checkForUpdate() {
    top.saymzx.easycontrol.app.helper.UpdateHelper.checkManually(this);
  }

  // HUD 显示信息项多选底部抽屉（底部按钮固定在外）
  private void showHudItemsSheet() {
    boolean[] checked = PerfHudItems.checked(AppData.setting.getPerfHudItems());
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.set_perf_hud_items));
    MaxHeightScrollView scroll = new MaxHeightScrollView(this);
    scroll.setMaxHeightPx(UiTheme.dp(this, 380f));
    UiCardGroup card = new UiCardGroup(this);
    scroll.addView(card, new android.widget.ScrollView.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    for (int i = 0; i < PerfHudItems.LABELS.length; i++) {
      final int index = i;
      SettingSwitchRow row = new SettingSwitchRow(this)
        .setTitle(getString(PerfHudItems.LABELS[i]))
        .init(checked[i], val -> checked[index] = val);
      card.addRow(row);
    }
    sheet.setContentView(scroll);
    sheet.addButton(getString(R.string.ui_done), UiBottomSheetDialog.BUTTON_PRIMARY,
      (Runnable) () -> {
        AppData.setting.setPerfHudItems(PerfHudItems.toCsv(checked));
        refreshHudItemsValue();
        refreshHudPreview();
      });
    sheet.show();
  }

  // ===== 缓存管理底部抽屉 =====

  private void showCacheDialog() {
    final UiProgressDialog loading = new UiProgressDialog(this, getString(R.string.loading_text));
    loading.setIndeterminate(getString(R.string.loading_text)).show();
    new Thread(() -> {
      final CacheManager.CacheStats stats = CacheManager.scan(getApplicationContext());
      runOnUiThread(() -> {
        loading.dismiss();
        if (isFinishing() || isDestroyed()) return;
        openCacheSheet(stats);
      });
    }, "cache-scan").start();
  }

  private void openCacheSheet(CacheManager.CacheStats stats) {
    cacheSheet = new UiBottomSheetDialog(this, false).setTitle(getString(R.string.cache_dialog_title));
    renderCacheContent(stats);
    cacheSheet.setOnDismissListener(d -> cacheSheet = null);
    cacheSheet.addButton(getString(R.string.ui_clear_cache), UiBottomSheetDialog.BUTTON_PRIMARY,
      (Runnable) this::clearCache);
    cacheSheet.show();
  }

  private void renderCacheContent(CacheManager.CacheStats stats) {
    if (cacheSheet == null) return;
    MaxHeightScrollView scroll = new MaxHeightScrollView(this);
    scroll.setMaxHeightPx(UiTheme.dp(this, 420f));
    LinearLayout content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(content, new android.widget.ScrollView.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    TextView total = new TextView(this);
    total.setText(getString(R.string.cache_total, CacheManager.formatSize(stats.totalBytes())));
    total.setTextColor(UiTheme.text(this));
    total.setTextSize(15f);
    total.setTypeface(Typeface.DEFAULT_BOLD);
    total.setPadding(0, UiTheme.dp(this, 4f), 0, UiTheme.dp(this, 10f));
    content.addView(total);

    TextView apkHeader = new TextView(this);
    apkHeader.setText(getString(R.string.cache_apk_section,
      CacheManager.formatSize(stats.exportedApkBytes), stats.exportedApkCount));
    apkHeader.setTextColor(UiTheme.textSecondary(this));
    apkHeader.setTextSize(13f);
    content.addView(apkHeader);

    if (stats.exportedApkFiles.isEmpty()) {
      TextView empty = new TextView(this);
      empty.setText(R.string.cache_apk_empty);
      empty.setTextColor(UiTheme.textSecondary(this));
      empty.setTextSize(13f);
      empty.setPadding(0, UiTheme.dp(this, 10f), 0, UiTheme.dp(this, 10f));
      content.addView(empty);
    } else {
      for (java.io.File file : stats.exportedApkFiles) content.addView(buildCacheApkRow(file));
    }

    TextView other = new TextView(this);
    other.setText(getString(R.string.cache_internal_item, CacheManager.formatSize(stats.internalCacheBytes)) + "\n"
      + getString(R.string.cache_external_item, CacheManager.formatSize(stats.externalCacheBytes)) + "\n"
      + getString(R.string.cache_transfer_item));
    other.setTextColor(UiTheme.textSecondary(this));
    other.setTextSize(13f);
    other.setLineSpacing(3f, 1f);
    other.setPadding(0, UiTheme.dp(this, 14f), 0, 0);
    content.addView(other);

    TextView hint = new TextView(this);
    hint.setText(R.string.cache_hint);
    hint.setTextColor(UiTheme.textSecondary(this));
    hint.setTextSize(12f);
    hint.setLineSpacing(2f, 1f);
    hint.setPadding(0, UiTheme.dp(this, 8f), 0, 0);
    content.addView(hint);

    cacheSheet.setContentView(scroll);
  }

  private View buildCacheApkRow(java.io.File file) {
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, UiTheme.dp(this, 8f), 0, UiTheme.dp(this, 8f));

    LinearLayout texts = new LinearLayout(this);
    texts.setOrientation(LinearLayout.VERTICAL);
    TextView name = new TextView(this);
    name.setText(resolveApkLabel(file));
    name.setTextColor(UiTheme.text(this));
    name.setTextSize(14f);
    name.setSingleLine(true);
    TextView detail = new TextView(this);
    detail.setText(file.getName() + " · " + CacheManager.formatSize(CacheManager.sizeOf(file)));
    detail.setTextColor(UiTheme.textSecondary(this));
    detail.setTextSize(11f);
    detail.setSingleLine(true);
    texts.addView(name);
    texts.addView(detail);
    row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    TextView installBtn = UiButtons.create(this, getString(R.string.cache_apk_install), UiButtons.SOFT,
      v -> installCachedApk(file));
    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 32f));
    ilp.setMarginStart(UiTheme.dp(this, 6f));
    row.addView(installBtn, ilp);

    TextView delBtn = UiButtons.create(this, getString(R.string.cache_apk_delete), UiButtons.DANGER,
      v -> deleteCachedApk(file));
    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 32f));
    dlp.setMarginStart(UiTheme.dp(this, 6f));
    row.addView(delBtn, dlp);
    return row;
  }

  private String resolveApkLabel(java.io.File file) {
    String name = file.getName();
    String pkg = name.endsWith(".apk") ? name.substring(0, name.length() - 4) : name;
    try {
      android.content.pm.ApplicationInfo info = getPackageManager().getApplicationInfo(pkg, 0);
      CharSequence label = getPackageManager().getApplicationLabel(info);
      if (label != null && label.length() > 0) return label.toString();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return pkg;
  }

  private void installCachedApk(java.io.File file) {
    if (file == null || !file.exists()) {
      Toast.makeText(this, R.string.cache_apk_install_missing, Toast.LENGTH_SHORT).show();
      refreshCacheDialog();
      return;
    }
    pendingInstallLocalFile = file;
    if (LocalApkInstaller.install(this, file)) {
      Toast.makeText(this, R.string.toast_install_local_started, Toast.LENGTH_SHORT).show();
    } else {
      pendingInstallLocalFile = null;
      Toast.makeText(this, R.string.toast_install_local_fail, Toast.LENGTH_SHORT).show();
    }
  }

  private void deleteCachedApk(java.io.File file) {
    if (file == null) return;
    final String fileName = file.getName();
    new Thread(() -> {
      final boolean ok = CacheManager.delete(file);
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        Toast.makeText(this, ok ? getString(R.string.cache_apk_deleted, fileName)
          : getString(R.string.cache_apk_delete_fail), Toast.LENGTH_SHORT).show();
        if (ok) refreshCacheDialog();
      });
    }, "cache-delete").start();
  }

  private void refreshCacheDialog() {
    if (cacheSheet == null || !cacheSheet.isShowing()) return;
    new Thread(() -> {
      final CacheManager.CacheStats stats = CacheManager.scan(getApplicationContext());
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        if (cacheSheet != null && cacheSheet.isShowing()) renderCacheContent(stats);
      });
    }, "cache-refresh").start();
  }

  private void clearCache() {
    new Thread(() -> {
      final long cleared = CacheManager.clear(getApplicationContext());
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        if (cleared > 0) {
          Toast.makeText(this, getString(R.string.cache_clear_success,
            CacheManager.formatSize(cleared)), Toast.LENGTH_SHORT).show();
        } else {
          Toast.makeText(this, R.string.cache_clear_nothing, Toast.LENGTH_SHORT).show();
        }
        refreshCacheDialog();
      });
    }, "cache-clear").start();
  }

  @Override
  protected void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    if (pendingInstallLocalFile != null) {
      outState.putString("pending_install_local_file", pendingInstallLocalFile.getAbsolutePath());
    }
  }

  // ===== 备份与恢复 =====

  private void showBackupSheet() {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false).setTitle(getString(R.string.set_backup_title));
    LinearLayout rows = new LinearLayout(this);
    rows.setOrientation(LinearLayout.VERTICAL);
    UiMenuRows.addAction(rows, R.drawable.ui_ic_download, false, getString(R.string.set_backup_export_file), null,
      false, true, () -> { sheet.dismiss(); exportToFile(); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_backup, false, getString(R.string.set_backup_import_file), null,
      false, true, () -> { sheet.dismiss(); importFromFile(); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_clone, false, getString(R.string.set_backup_export_clipboard), null,
      false, false, () -> { sheet.dismiss(); exportToClipboard(); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_clone, false, getString(R.string.set_backup_import_clipboard), null,
      false, false, () -> { sheet.dismiss(); importFromClipboard(); });
    sheet.setContentView(rows);
    sheet.show();
  }

  private String buildExportJson() {
    try { return AppData.dbHelper.exportDevicesJson(); } catch (Exception e) { return null; }
  }

  private String fileName() {
    String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
    return "easycontrol_devices_" + ts + ".json";
  }

  private void exportToFile() {
    new Thread(() -> {
      final String json = buildExportJson();
      if (json == null) {
        runOnUiThread(() -> Toast.makeText(this, R.string.backup_export_fail, Toast.LENGTH_SHORT).show());
        return;
      }
      pendingExportJson = json;
      runOnUiThread(() -> {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.setType("application/json");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_TITLE, fileName());
        try { startActivityForResult(intent, REQUEST_EXPORT_FILE); }
        catch (Exception e) {
          pendingExportJson = null;
          Toast.makeText(this, R.string.backup_export_fail, Toast.LENGTH_SHORT).show();
        }
      });
    }, "backup-export").start();
  }

  private boolean writeToUri(Uri uri, String json) {
    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
      if (os == null) return false;
      os.write(json.getBytes("UTF-8"));
      os.flush();
      return true;
    } catch (Exception e) { return false; }
  }

  private void exportToClipboard() {
    new Thread(() -> {
      final String json = buildExportJson();
      if (json == null) {
        runOnUiThread(() -> Toast.makeText(this, R.string.backup_export_fail, Toast.LENGTH_SHORT).show());
        return;
      }
      runOnUiThread(() -> {
        AppData.clipBoard.setPrimaryClip(android.content.ClipData.newPlainText("easycontrol_devices", json));
        Toast.makeText(this, R.string.backup_export_success_clipboard, Toast.LENGTH_SHORT).show();
      });
    }, "backup-clip-out").start();
  }

  private void importFromFile() {
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.setType("*/*");
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    try { startActivityForResult(intent, REQUEST_IMPORT_FILE); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  private void importFromClipboard() {
    android.content.ClipData clip = AppData.clipBoard.getPrimaryClip();
    if (clip == null || clip.getItemCount() == 0) {
      Toast.makeText(this, R.string.backup_clipboard_empty, Toast.LENGTH_SHORT).show();
      return;
    }
    CharSequence text = clip.getItemAt(0).getText();
    if (text == null || text.toString().trim().isEmpty()) {
      Toast.makeText(this, R.string.backup_clipboard_empty, Toast.LENGTH_SHORT).show();
      return;
    }
    askImportMode(text.toString());
  }

  private void askImportMode(final String json) {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.backup_import_title))
      .setSubtitle(getString(R.string.backup_import_message));
    LinearLayout rows = new LinearLayout(this);
    rows.setOrientation(LinearLayout.VERTICAL);
    UiMenuRows.addAction(rows, R.drawable.ui_ic_backup, false, getString(R.string.backup_merge),
      getString(R.string.ui_merge_detail), false, false, () -> { sheet.dismiss(); doImport(json, false); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_delete, false, getString(R.string.backup_overwrite),
      getString(R.string.ui_overwrite_detail), true, false, () -> { sheet.dismiss(); doImport(json, true); });
    sheet.setContentView(rows);
    sheet.show();
  }

  private void doImport(final String json, final boolean overwrite) {
    new Thread(() -> {
      int count;
      try { count = AppData.dbHelper.importDevicesJson(json, overwrite); }
      catch (Exception e) { count = -1; }
      final int result = count;
      runOnUiThread(() -> {
        if (result < 0) Toast.makeText(this, R.string.backup_import_fail, Toast.LENGTH_LONG).show();
        else {
          Toast.makeText(this, getString(R.string.backup_import_success, result), Toast.LENGTH_SHORT).show();
          Intent updateIntent = new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST);
          updateIntent.setPackage(getPackageName());
          sendBroadcast(updateIntent);
        }
      });
    }, "backup-import").start();
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (requestCode == LocalApkInstaller.REQUEST_INSTALL_LOCAL) {
      java.io.File file = pendingInstallLocalFile;
      pendingInstallLocalFile = null;
      if (file != null && LocalApkInstaller.isSuccess(resultCode, data)) {
        CacheManager.delete(file);
        Toast.makeText(this, R.string.toast_install_local_cleaned, Toast.LENGTH_SHORT).show();
        refreshCacheDialog();
      } else {
        Toast.makeText(this, R.string.toast_install_local_kept, Toast.LENGTH_SHORT).show();
      }
      return;
    }
    if (requestCode == REQUEST_EXPORT_FILE) {
      if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingExportJson != null) {
        Uri uri = data.getData();
        final String json = pendingExportJson;
        pendingExportJson = null;
        new Thread(() -> {
          final boolean ok = writeToUri(uri, json);
          runOnUiThread(() -> Toast.makeText(this,
            ok ? R.string.backup_export_success_file : R.string.backup_export_fail,
            Toast.LENGTH_LONG).show());
        }, "backup-file-out").start();
      } else pendingExportJson = null;
      return;
    }
    if (requestCode == REQUEST_IMPORT_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
      Uri uri = data.getData();
      new Thread(() -> {
        String json = null;
        try (InputStream is = getContentResolver().openInputStream(uri)) {
          if (is != null) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            json = new String(bos.toByteArray(), "UTF-8");
          }
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        final String result = json;
        runOnUiThread(() -> {
          if (result == null || result.trim().isEmpty())
            Toast.makeText(this, R.string.backup_import_fail, Toast.LENGTH_LONG).show();
          else askImportMode(result);
        });
      }, "backup-file-in").start();
    }
  }
}
