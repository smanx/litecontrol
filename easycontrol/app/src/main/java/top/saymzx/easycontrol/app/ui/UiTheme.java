package top.saymzx.easycontrol.app.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowManager;

import top.saymzx.easycontrol.app.R;

/** 新版 UI 主题色与 Drawable 工具：统一取色，避免颜色散落硬编码。 */
public final class UiTheme {
  private UiTheme() {
  }

  public static int color(Context context, int colorRes) {
    return context.getResources().getColor(colorRes);
  }

  public static int primary(Context context) { return color(context, R.color.ui_primary); }
  public static int primarySoft(Context context) { return color(context, R.color.ui_primary_soft); }
  public static int bg(Context context) { return color(context, R.color.ui_bg); }
  public static int surface(Context context) { return color(context, R.color.ui_surface); }
  public static int surfaceSubtle(Context context) { return color(context, R.color.ui_surface_subtle); }
  public static int text(Context context) { return color(context, R.color.ui_text); }
  public static int textSecondary(Context context) { return color(context, R.color.ui_text_secondary); }
  public static int divider(Context context) { return color(context, R.color.ui_divider); }
  public static int error(Context context) { return color(context, R.color.ui_error); }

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

  /** 卡片背景涟漪：保留 16dp 圆角与描边（如投屏中高亮边框）。 */
  public static RippleDrawable cardRipple(Context context, int strokeColor, int strokeWidthPx) {
    GradientDrawable content = roundStroke(surface(context), dp(context, 16f), strokeColor, strokeWidthPx);
    return new RippleDrawable(ColorStateList.valueOf(color(context, R.color.ui_ripple_neutral)), content,
      round(Color.WHITE, dp(context, 16f)));
  }

  /** 自绘轨道/滑块颜色，避免系统 Switch 轨道自带半透明 alpha 导致颜色发灰。 */
  public static void styleSwitch(android.widget.Switch sw) {
    Context context = sw.getContext();
    int trackW = dp(context, 40f), trackH = dp(context, 23f), thumbSize = dp(context, 19f);
    GradientDrawable trackOn = round(color(context, R.color.ui_primary), dp(context, 12f));
    trackOn.setSize(trackW, trackH);
    GradientDrawable trackOff = round(color(context, R.color.ui_switch_track_off), dp(context, 12f));
    trackOff.setSize(trackW, trackH);
    android.graphics.drawable.StateListDrawable track = new android.graphics.drawable.StateListDrawable();
    track.addState(new int[]{android.R.attr.state_checked}, trackOn);
    track.addState(new int[]{}, trackOff);
    track.setBounds(0, 0, trackW, trackH);
    sw.setTrackDrawable(track);

    GradientDrawable thumbInner = new GradientDrawable();
    thumbInner.setShape(GradientDrawable.OVAL);
    thumbInner.setColor(Color.WHITE);
    thumbInner.setStroke(strokePx(context, 0.5f), 0x1F000000);
    thumbInner.setSize(dp(context, 15f), dp(context, 15f));
    android.graphics.drawable.InsetDrawable thumb = new android.graphics.drawable.InsetDrawable(
      thumbInner, dp(context, 2.5f), dp(context, 3f), dp(context, 2.5f), dp(context, 3f));
    sw.setThumbDrawable(thumb);

    android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(trackW, trackH);
    sw.setLayoutParams(lp);
    sw.setMinWidth(trackW);
    sw.setMinHeight(trackH);
  }

  public static ColorStateList switchThumbTint(Context context) {
    int on = Color.WHITE;
    int off = Color.WHITE;
    int[][] states = new int[][]{
      new int[]{android.R.attr.state_checked},
      new int[]{-android.R.attr.state_checked}
    };
    return new ColorStateList(states, new int[]{on, off});
  }

  public static ColorStateList switchTrackTint(Context context) {
    int on = color(context, R.color.ui_switch_track_on);
    int off = color(context, R.color.ui_switch_track_off);
    int[][] states = new int[][]{
      new int[]{android.R.attr.state_checked},
      new int[]{-android.R.attr.state_checked}
    };
    return new ColorStateList(states, new int[]{on, off});
  }

  /** 统一浅色页面状态栏/导航栏样式（深状态栏文字图标）。 */
  public static void applyActivityBars(Activity activity) {
    activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
    activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
    activity.getWindow().setStatusBarColor(bg(activity));
    activity.getWindow().setNavigationBarColor(bg(activity));
    int flags = activity.getWindow().getDecorView().getSystemUiVisibility();
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
    activity.getWindow().getDecorView().setSystemUiVisibility(flags);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
      lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
      activity.getWindow().setAttributes(lp);
    }
  }

  public static boolean isNight(Context context) {
    return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
      == Configuration.UI_MODE_NIGHT_YES;
  }
}
