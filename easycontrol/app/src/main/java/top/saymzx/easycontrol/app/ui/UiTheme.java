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
 * 轻控 Soft UI 主题色与 Drawable 工具（对应 docs/ui-prototype 原型 --lc-* 令牌）。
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

  public static GradientDrawable roundOnlyTop(int color, float radiusPx) {
    GradientDrawable d = new GradientDrawable();
    d.setShape(GradientDrawable.RECTANGLE);
    d.setCornerRadii(new float[]{radiusPx, radiusPx, radiusPx, radiusPx, 0, 0, 0, 0});
    d.setColor(color);
    return d;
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
    return roundStroke(surface(c), dp(c, radiusDp), divider(c), strokePx(c, 1f));
  }

  public static RippleDrawable cardRipple(Context context, int strokeColor, int strokeWidthPx) {
    GradientDrawable content = roundStroke(surface(context), dp(context, 18f), strokeColor, strokeWidthPx);
    GradientDrawable mask = round(Color.WHITE, dp(context, 18f));
    return new RippleDrawable(ColorStateList.valueOf(color(context, R.color.ui_ripple_neutral)), content, mask);
  }

  /** 原型标准 Switch：48×30dp 胶囊轨道、22dp 白圆钮、选中实心主色。 */
  public static void styleSwitch(android.widget.Switch sw) {
    Context context = sw.getContext();
    int trackW = dp(context, 48f), trackH = dp(context, 30f);
    GradientDrawable trackOn = round(color(context, R.color.ui_switch_track_on), dp(context, 15f));
    trackOn.setSize(trackW, trackH);
    GradientDrawable trackOff = roundStroke(color(context, R.color.ui_switch_track_off), dp(context, 15f),
      color(context, R.color.ui_control_border), strokePx(context, 1f));
    trackOff.setSize(trackW, trackH);
    android.graphics.drawable.StateListDrawable track = new android.graphics.drawable.StateListDrawable();
    track.addState(new int[]{android.R.attr.state_checked}, trackOn);
    track.addState(new int[]{}, trackOff);
    track.setBounds(0, 0, trackW, trackH);
    sw.setTrackDrawable(track);

    GradientDrawable thumbInner = new GradientDrawable();
    thumbInner.setShape(GradientDrawable.OVAL);
    thumbInner.setColor(Color.WHITE);
    thumbInner.setStroke(strokePx(context, 0.5f), 0x33000000);
    thumbInner.setSize(dp(context, 22f), dp(context, 22f));
    android.graphics.drawable.InsetDrawable thumb = new android.graphics.drawable.InsetDrawable(
      thumbInner, dp(context, 4f), dp(context, 4f), dp(context, 4f), dp(context, 4f));
    sw.setThumbDrawable(thumb);

    android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(trackW, trackH);
    sw.setLayoutParams(lp);
    sw.setMinWidth(trackW);
    sw.setMinHeight(trackH);
  }

  public static ColorStateList switchThumbTint(Context context) {
    return new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked}, new int[]{-android.R.attr.state_checked}},
      new int[]{Color.WHITE, Color.WHITE});
  }

  public static ColorStateList switchTrackTint(Context context) {
    int on = color(context, R.color.ui_switch_track_on);
    int off = color(context, R.color.ui_switch_track_off);
    return new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked}, new int[]{-android.R.attr.state_checked}},
      new int[]{on, off});
  }

  /** 页面系统栏样式：浅色用深色图标，深色用浅色图标（支持 App 内主题切换）。 */
  public static void applyActivityBars(Activity activity) {
    if (activity == null) return;
    activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
    activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
    int barBg = bg(activity);
    activity.getWindow().setStatusBarColor(barBg);
    activity.getWindow().setNavigationBarColor(barBg);
    int flags = activity.getWindow().getDecorView().getSystemUiVisibility();
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      if (isNight(activity)) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
      else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      if (isNight(activity)) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
      else flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
    }
    activity.getWindow().getDecorView().setSystemUiVisibility(flags);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
      lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
      activity.getWindow().setAttributes(lp);
    }
  }
}
