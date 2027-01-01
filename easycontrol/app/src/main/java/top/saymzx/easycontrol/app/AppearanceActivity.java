package top.saymzx.easycontrol.app;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.LcActivity;
import top.saymzx.easycontrol.app.ui.SettingSwitchRow;
import top.saymzx.easycontrol.app.ui.ThemeHelper;
import top.saymzx.easycontrol.app.ui.UiCardGroup;
import top.saymzx.easycontrol.app.ui.UiRadioGroup;
import top.saymzx.easycontrol.app.ui.UiSections;
import top.saymzx.easycontrol.app.ui.UiTheme;
import top.saymzx.easycontrol.app.ui.UiTopBar;

/** 外观与主题二级设置页（原型 07：双机预览 + 三态单选 + 纯黑 OLED + 切换过渡动效，选择立即生效自动保存）。 */
public class AppearanceActivity extends LcActivity {

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(UiTheme.bg(this));
    root.setTag(R.id.ui_tag_edge_top, Boolean.TRUE);
    setContentView(root);

    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    UiTopBar topBar = new UiTopBar(this);
    topBar.setBackVisible(true);
    topBar.setOnBackClickListener(v -> finish());
    topBar.setTitle(getString(R.string.ui_appearance_title));
    topBar.setSubtitle(getString(R.string.ui_appearance_subtitle));
    if (land) topBar.setCompact(true);

    android.widget.FrameLayout stage = new android.widget.FrameLayout(this);
    root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    int sbH = UiTheme.statusBarHeight(this);
    android.widget.FrameLayout headerWrap = new android.widget.FrameLayout(this);
    headerWrap.setPadding(0, sbH, 0, 0);
    headerWrap.setBackground(UiTheme.headerScrim(this));
    headerWrap.addView(topBar, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    android.widget.FrameLayout.LayoutParams headerLp = new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
    stage.addView(headerWrap, headerLp);

    ScrollView scroll = new ScrollView(this);
    scroll.setClipToPadding(false);
    int headerH = sbH + Math.max(topBar.getMinimumHeight(), UiTheme.dp(this, land ? 46f : 58f));
    scroll.setPadding(0, headerH, 0, 0);
    LinearLayout body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(UiTheme.dp(this, 16f), UiTheme.dp(this, 6f), UiTheme.dp(this, 16f), UiTheme.dp(this, 28f));
    scroll.addView(body, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    stage.addView(scroll, 0, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    headerWrap.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
      int h = bottom - top;
      if (h > 0 && scroll.getPaddingTop() != h) {
        scroll.setPadding(scroll.getPaddingLeft(), h, scroll.getPaddingRight(), scroll.getPaddingBottom());
      }
    });

    // 1. 双机实时预览卡
    UiCardGroup previewCard = new UiCardGroup(this);
    previewCard.setPadding(UiTheme.dp(this, 14f), UiTheme.dp(this, 12f), UiTheme.dp(this, 14f), UiTheme.dp(this, 12f));
    String sysLabel = ThemeHelper.isSystemDark(this) ? getString(R.string.ui_theme_dark_short) : getString(R.string.ui_theme_light_short);
    LinearLayout topLabels = new LinearLayout(this);
    topLabels.setOrientation(LinearLayout.HORIZONTAL);
    topLabels.addView(labelTv(getString(R.string.ui_theme_sys_prefix) + "：" + sysLabel, 11.5f, UiTheme.textSecondary(this), false),
      new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    TextView appEff = labelTv(getString(R.string.ui_theme_app_show_prefix) + "：" +
      (UiTheme.isNight(this) ? getString(R.string.ui_theme_dark_short) + " UI" : "Soft UI"), 11.5f, UiTheme.primaryText(this), true);
    appEff.setGravity(Gravity.RIGHT);
    topLabels.addView(appEff, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    previewCard.addRow(topLabels);

    LinearLayout dual = new LinearLayout(this);
    dual.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams dualLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    dualLp.topMargin = UiTheme.dp(this, 12f);
    dual.setLayoutParams(dualLp);
    dual.addView(buildMiniPreview(false), miniLp());
    dual.addView(buildMiniPreview(true), miniLpWithMargin());
    previewCard.addRow(dual);

    LinearLayout bottomLabels = new LinearLayout(this);
    bottomLabels.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams blLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    blLp.topMargin = UiTheme.dp(this, 8f);
    bottomLabels.setLayoutParams(blLp);
    TextView l1 = labelTv("浅色 Soft UI", 12f, UiTheme.text(this), true); l1.setGravity(Gravity.CENTER);
    TextView l2 = labelTv("深色 OLED", 12f, UiTheme.text(this), true); l2.setGravity(Gravity.CENTER);
    bottomLabels.addView(l1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    bottomLabels.addView(l2, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    previewCard.addRow(bottomLabels);
    LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    pcLp.bottomMargin = UiTheme.dp(this, 6f);
    previewCard.setLayoutParams(pcLp);
    body.addView(previewCard);

    // 2. 主题模式（三态单选卡）
    TextView modeLabel = sectionLabel(getString(R.string.ui_theme_mode_section));
    body.addView(modeLabel);
    String cur = AppData.setting.getThemeMode();
    int initial = "light".equals(cur) ? 1 : ("dark".equals(cur) ? 2 : 0);
    final String[] modes = {"auto", "light", "dark"};
    final String[] titles = {
      getString(R.string.ui_theme_auto) + "  " + getString(R.string.ui_theme_default_tag),
      getString(R.string.ui_theme_light),
      getString(R.string.ui_theme_dark)
    };
    String sysShort = ThemeHelper.isSystemDark(this) ? getString(R.string.ui_theme_dark_short) : getString(R.string.ui_theme_light_short);
    final String[] subs = {
      getString(R.string.ui_theme_auto_desc_full, sysShort),
      getString(R.string.ui_theme_light_desc_full),
      getString(R.string.ui_theme_dark_desc_full)
    };
    UiRadioGroup group = new UiRadioGroup(this, titles, subs, initial, index -> {
      AppData.setting.setThemeMode(modes[index]);
      recreate();
    });
    body.addView(group);

    // 3. 深色与切换动效
    UiCardGroup fxCard = new UiCardGroup(this);
    boolean darkNow = UiTheme.isNight(this);
    SettingSwitchRow oledRow = new SettingSwitchRow(this)
      .setTitle(getString(R.string.ui_oled_title))
      .setDetail(getString(darkNow ? R.string.ui_oled_detail_on : R.string.ui_oled_detail_off))
      .init(AppData.setting.getOledBlack(), val -> {
        AppData.setting.setOledBlack(val);
        if (darkNow) recreate();
      });
    oledRow.setRowEnabled(darkNow);
    fxCard.addRow(oledRow);
    fxCard.addRow(new SettingSwitchRow(this)
      .setTitle(getString(R.string.ui_theme_anim_title))
      .setDetail(getString(R.string.ui_theme_anim_detail))
      .init(AppData.setting.getThemeAnim(), val -> AppData.setting.setThemeAnim(val)));
    LinearLayout.LayoutParams fxLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    fxLp.topMargin = UiTheme.dp(this, 14f);
    fxCard.setLayoutParams(fxLp);
    body.addView(fxCard);

    TextView note = new TextView(this);
    note.setText(R.string.ui_theme_only_app_note);
    note.setTextSize(12f);
    note.setLineSpacing(2f, 1.2f);
    note.setTextColor(UiTheme.textSecondary(this));
    int p = UiTheme.dp(this, 12f);
    note.setPadding(p, UiTheme.dp(this, 14f), p, UiTheme.dp(this, 6f));
    note.setBackground(UiTheme.round(UiTheme.primarySoft(this), UiTheme.dp(this, 13f)));
    LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    nLp.topMargin = UiTheme.dp(this, 16f);
    note.setLayoutParams(nLp);
    body.addView(note);
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    recreate();
  }

  private TextView labelTv(String text, float sp, int color, boolean bold) {
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextSize(sp);
    tv.setTextColor(color);
    if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
    return tv;
  }

  private TextView sectionLabel(String text) {
    TextView tv = labelTv(text, 12f, UiTheme.textTertiary(this), true);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.topMargin = UiTheme.dp(this, 14f);
    lp.bottomMargin = UiTheme.dp(this, 8f);
    tv.setLayoutParams(lp);
    tv.setPadding(UiTheme.dp(this, 4f), 0, UiTheme.dp(this, 4f), 0);
    return tv;
  }

  private LinearLayout.LayoutParams miniLp() {
    return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
  }

  private LinearLayout.LayoutParams miniLpWithMargin() {
    LinearLayout.LayoutParams lp = miniLp();
    lp.setMarginStart(UiTheme.dp(this, 12f));
    return lp;
  }

  // 绘制迷你 Soft UI 预览框（纯 View 组合，清晰还原原型的双预览小卡）
  private View buildMiniPreview(boolean dark) {
    int bg = dark ? Color.parseColor("#0B0F17") : Color.parseColor("#F4F5FB");
    int sf = dark ? Color.parseColor("#141A26") : Color.WHITE;
    int bar = dark ? Color.parseColor("#F4F6FB") : Color.parseColor("#161B28");
    int soft = dark ? Color.parseColor("#263044") : Color.parseColor("#E2E7F3");
    LinearLayout outer = new LinearLayout(this);
    outer.setOrientation(LinearLayout.VERTICAL);
    outer.setBackground(UiTheme.roundStroke(bg, UiTheme.dp(this, 13f),
      dark ? Color.parseColor("#263044") : Color.parseColor("#E1E6F0"), UiTheme.strokePx(this, 1f)));
    outer.setPadding(UiTheme.dp(this, 9f), UiTheme.dp(this, 9f), UiTheme.dp(this, 9f), UiTheme.dp(this, 9f));

    View topBarV = new View(this);
    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(this, 6f));
    topBarV.setLayoutParams(tlp);
    topBarV.setBackground(UiTheme.round(bar, UiTheme.dp(this, 3f)));
    outer.addView(topBarV);

    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setBackground(UiTheme.round(sf, UiTheme.dp(this, 7f)));
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    clp.topMargin = UiTheme.dp(this, 7f);
    card.setLayoutParams(clp);
    card.setPadding(UiTheme.dp(this, 7f), UiTheme.dp(this, 7f), UiTheme.dp(this, 7f), UiTheme.dp(this, 7f));

    card.addView(chipBar(dark ? Color.parseColor("#818CF8") : Color.parseColor("#4F46E5"), 0.62f));
    card.addView(chipBar(Color.parseColor(dark ? "#34D399" : "#047857"), 0.78f));
    outer.addView(card);
    return outer;
  }

  private View chipBar(int color, float widthFraction) {
    LinearLayout holder = new LinearLayout(this);
    holder.setOrientation(LinearLayout.HORIZONTAL);
    View bar = new View(this);
    int h = UiTheme.dp(this, 8f);
    bar.setBackground(UiTheme.round(color, UiTheme.dp(this, 3f)));
    LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, h, widthFraction);
    hlp.topMargin = UiTheme.dp(this, 5f);
    LinearLayout.LayoutParams spacerLp = new LinearLayout.LayoutParams(0, h, 1f - widthFraction);
    holder.addView(bar, hlp);
    holder.addView(new View(this), spacerLp);
    return holder;
  }
}
