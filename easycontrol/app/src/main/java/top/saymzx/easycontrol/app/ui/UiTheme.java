package top.saymzx.easycontrol.app.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowManager;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.AppData;

/**
 * 轻控 Soft UI 主题色与 Drawable 工具。
 * 支持 App 内独立主题（自动 / 浅色 / 深色），与系统深色模式解耦；纯黑 OLED 可单独开启。
 */
public final class UiTheme {
  private UiTheme() {}

  private static Resources lightRes;
  private static Resources darkRes;

  private static Resources resForNight(Context context, boolean night) {
    Resources r = night ? darkRes : lightRes;
    if (r == null) {
      Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
      Configuration cfg = new Configuration(app.getResources().getConfiguration());
      int mask = Configuration.UI_MODE_NIGHT_MASK;
      cfg.uiMode = (cfg.uiMode & ~mask) | (night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
      r = app.createConfigurationContext(cfg).getResources();
      if (night) darkRes = r; else lightRes = r;
    }
    return r;
  }

  public static int color(Context context, int colorRes) {
    if (context == null) return 0;
    if (context == context.getApplicationContext()) {
      return resForNight(context, isAppNight(context)).getColor(colorRes);
    }
    return context.getResources().getColor(colorRes);
  }

  // App 是否处于深色主题（优先看当前 context 的 uiMode；applicationContext 场景按 Setting 主题配置计算）
  public static boolean isNight(Context context) {
    if (context == null) return false;
    if (context != context.getApplicationContext()) {
      int m = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
      if (m == Configuration.UI_MODE_NIGHT_YES) return true;
      if (m == Configuration.UI_MODE_NIGHT_NO) return false;
    }
    return isAppNight(context);
  }

  private static String prefThemeMode(Context base) {
    if (AppData.setting != null) return AppData.setting.getThemeMode();
    try {
      String m = base.getSharedPreferences("setting", Context.MODE_PRIVATE).getString("themeMode", "auto");
      return ("light".equals(m) || "dark".equals(m)) ? m : "auto";
    } catch (Exception e) { return "auto"; }
  }

  public static boolean isAppNight(Context context) {
    Context base = context.getApplicationContext() != null ? context.getApplicationContext() : context;
    String mode = prefThemeMode(base);
    if ("dark".equals(mode)) return true;
    if ("light".equals(mode)) return false;
    int sys = base.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
    // 部分 ROM 主 applicationContext uiMode 固定为 NO，回退系统 resources 判断
    return sys == Configuration.UI_MODE_NIGHT_YES;
  }

  /** 给 Activity.attachBaseContext 包装 uiMode（使 values-night 资源与 XML 颜色在 App 内主题下正确生效）。 */
  public static Context wrapContext(Context base) {
    if (base == null) return base;
    Configuration cfg = new Configuration(base.getResources().getConfiguration());
    int nightBit = isAppNight(base) ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
    int curBit = cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK;
    if (curBit == nightBit) return base;
    cfg.uiMode = (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightBit;
    return base.createConfigurationContext(cfg);
  }

  public static int primary(Context c) { return color(c, R.color.ui_primary); }
  public static int primarySoft(Context c) { return color(c, R.color.ui_primary_soft); }
  public static int primaryText(Context c) { return color(c, R.color.ui_primary_text); }
  public static int primaryBorder(Context c) { return color(c, R.color.ui_primary_border); }
  public static int bg(Context c) { return isOledActive(c) ? Color.BLACK : color(c, R.color.ui_bg); }
  public static int surface(Context c) { return color(c, R.color.ui_surface); }
  public static int elevated(Context c) { return color(c, R.color.ui_elevated); }
  public static int surfaceSubtle(Context c) { return color(c, R.color.ui_surface_subtle); }
  public static int surface3(Context c) { return color(c, R.color.ui_surface_3); }
  public static int text(Context c) { return color(c, R.color.ui_text); }
  public static int textSecondary(Context c) { return color(c, R.color.ui_text_secondary); }
  public static int textTertiary(Context c) { return color(c, R.color.ui_text_tertiary); }
  public static int divider(Context c) { return color(c, R.color.ui_divider); }
  public static int success(Context c) { return color(c, R.color.ui_success); }
  public static int successSoft(Context c) { return color(c, R.color.ui_success_soft); }
  public static int warning(Context c) { return color(c, R.color.ui_warning); }
  public static int warningSoft(Context c) { return color(c, R.color.ui_warning_soft); }
  public static int error(Context c) { return color(c, R.color.ui_error); }
  public static int errorSoft(Context c) { return color(c, R.color.ui_error_soft); }

  public static boolean isOledActive(Context c) {
    if (!isNight(c)) return false;
    if (AppData.setting != null) return AppData.setting.getOledBlack();
    try {
      return c.getSharedPreferences("setting", Context.MODE_PRIVATE).getBoolean("oledBlack", false);
    } catch (Exception e) { return false; }
  }

  public static int dp(Context context, float value) {
    return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
      context.getResources().getDisplayMetrics()));
  }

  public static int strokePx(Context context, float dp) {
    return Math.max(1, Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
      context.getResources().getDisplayMetrics())));
  }

  public static GradientDrawable round(int color, float radiusPx) {
    GradientDrawable d = new GradientDrawable();
    d.setShape(GradientDrawable.RECTANGLE);
    d.setCornerRadius(radiusPx);
    d.setColor(color);
    return d;
  }

  public static GradientDrawable roundStroke(int color, float radiusPx, int strokeColor, int strokeWidthPx) {
    GradientDrawable d = round(color, radiusPx);
    d.setStroke(strokeWidthPx, strokeColor);
    return d;
  }

  public static GradientDrawable circle(int color) {
    GradientDrawable d = new GradientDrawable();
    d.setShape(GradientDrawable.OVAL);
    d.setColor(color);
    return d;
  }

  /**
   * 透明容器或触摸热区保留 elevation 带来的 Z 轴层级（避免改变触控分发优先级），
   * 但通过 outline alpha=0 使其自身不投射任何矩形阴影，消除圆角外层的尖角方框阴影。
   */
  public static void disableShadowOutline(View v) {
    if (v == null) return;
    v.setOutlineProvider(new android.view.ViewOutlineProvider() {
      @Override public void getOutline(View view, android.graphics.Outline outline) {
        outline.setRect(0, 0, view.getWidth(), view.getHeight());
        outline.setAlpha(0f);
      }
    });
  }

  public static RippleDrawable ripple(int contentColor, float radiusPx, int rippleColor) {
    GradientDrawable content = round(contentColor, radiusPx);
    GradientDrawable mask = round(rippleColor, radiusPx);
    return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
  }

  public static RippleDrawable rippleBorderless(int rippleColor) {
    return new RippleDrawable(ColorStateList.valueOf(rippleColor), null, null);
  }

  public static RippleDrawable rippleStroke(int contentColor, float radiusPx, int strokeColor, int strokeWidthPx, int rippleColor) {
    GradientDrawable content = roundStroke(contentColor, radiusPx, strokeColor, strokeWidthPx);
    GradientDrawable mask = round(Color.WHITE, radiusPx);
    return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
  }

  /** 标准 Soft UI 卡片背景（1dp 描边 + 圆角，可带涟漪点击反馈）。 */
  public static android.graphics.drawable.Drawable cardBg(Context c, float radiusDp) {
    return roundStroke(surface(c), dp(c, 22f), glassBorder(c), strokePx(c, 1f));
  }

  public static int glassBorder(Context c) {
    return color(c, R.color.ui_glass_border);
  }

  public static RippleDrawable cardRipple(Context context, int strokeColor, int strokeWidthPx) {
    GradientDrawable content = roundStroke(surface(context), dp(context, 22f), strokeColor, strokeWidthPx);
    GradientDrawable mask = round(Color.WHITE, dp(context, 22f));
    return new RippleDrawable(ColorStateList.valueOf(color(context, R.color.ui_ripple_neutral)), content, mask);
  }

  /** 原型标准 Switch：48×30dp 胶囊轨道、22dp 白圆钮、选中实心主色。 */
  public static void styleSwitch(android.widget.Switch sw) {
    Context context = sw.getContext();
    int trackW = dp(context, 44f), trackH = dp(context, 25f);
    LiquidSwitchDrawable bg = new LiquidSwitchDrawable(context, sw.isChecked());
    sw.setBackground(bg);
    // 原生 track/thumb 用透明占位（保留 Switch 自身测量尺寸逻辑，实际绘制由背景整体完成）
    GradientDrawable ghostTrack = round(Color.TRANSPARENT, trackH / 2f);
    ghostTrack.setSize(trackW, trackH);
    sw.setTrackDrawable(ghostTrack);
    GradientDrawable ghostThumb = new GradientDrawable();
    ghostThumb.setShape(GradientDrawable.OVAL);
    ghostThumb.setColor(Color.TRANSPARENT);
    ghostThumb.setSize(dp(context, 20f), dp(context, 20f));
    sw.setThumbDrawable(ghostThumb);
    android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(trackW, trackH);
    sw.setLayoutParams(lp);
    sw.setMinWidth(trackW);
    sw.setMinHeight(trackH);
    sw.refreshDrawableState();
  }

  public static int statusBarHeight(Context c) {
    int sbRes = c.getResources().getIdentifier("status_bar_height", "dimen", "android");
    return sbRes > 0 ? c.getResources().getDimensionPixelSize(sbRes) : dp(c, 24f);
  }

  /** 悬浮顶栏渐变遮罩：顶部柔和半透明底色透出极光与滚动内容，底部渐隐无硬边，保证标题可读。 */
  public static GradientDrawable headerScrim(Context c) {
    int base = bg(c);
    int topCol = Color.argb(196, Color.red(base), Color.green(base), Color.blue(base));
    int midCol = Color.argb(150, Color.red(base), Color.green(base), Color.blue(base));
    GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
      new int[]{topCol, midCol, Color.TRANSPARENT});
    d.setShape(GradientDrawable.RECTANGLE);
    return d;
  }

  /** 页面系统栏样式：浅色用深色图标，深色用浅色图标（支持 App 内主题切换）。 */
  public static void applyActivityBars(Activity activity) {
    if (activity == null) return;
    android.view.Window window = activity.getWindow();
    window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
    window.setStatusBarColor(android.graphics.Color.TRANSPARENT); // 沉浸式：状态栏透明透出极光底图
    window.setNavigationBarColor(bg(activity));
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.setStatusBarContrastEnforced(false);
    int flags = window.getDecorView().getSystemUiVisibility();
    flags |= View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      if (isNight(activity)) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
      else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      if (isNight(activity)) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
      else flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
    }
    window.getDecorView().setSystemUiVisibility(flags);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      WindowManager.LayoutParams lp = window.getAttributes();
      lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
      window.setAttributes(lp);
    }
    // 内容下移到状态栏之下（根背景 drawable 绘制包含 padding 区，仍铺满状态栏实现真沉浸）
    Runnable applyInset = () -> {
      android.view.View content = activity.findViewById(android.R.id.content);
      if (!(content instanceof android.view.ViewGroup)) return;
      android.view.ViewGroup cg = (android.view.ViewGroup) content;
      if (cg.getChildCount() == 0) return;
      if ((window.getAttributes().flags & WindowManager.LayoutParams.FLAG_FULLSCREEN) != 0) return;
      android.view.View root = cg.getChildAt(0);
      int sbRes = activity.getResources().getIdentifier("status_bar_height", "dimen", "android");
      int sbH = sbRes > 0 ? activity.getResources().getDimensionPixelSize(sbRes) : dp(activity, 24f);
      // 列表穿透顶栏/状态栏的页面打 ui_edge_top 标记：根布局不预留状态栏 padding，由页面内部给列表加顶内边距
      int targetTop = Boolean.TRUE.equals(root.getTag(R.id.ui_tag_edge_top)) ? 0 : sbH;
      if (root.getPaddingTop() != targetTop) root.setPadding(root.getPaddingLeft(), targetTop, root.getPaddingRight(), root.getPaddingBottom());
    };
    window.getDecorView().post(applyInset);
  }
}
