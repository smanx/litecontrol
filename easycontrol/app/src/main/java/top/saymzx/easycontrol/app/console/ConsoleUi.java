package top.saymzx.easycontrol.app.console;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.widget.TextView;

/** 控制台通用小工具：统一 TextView 样式与圆角背景。 */
public final class ConsoleUi {
  private ConsoleUi() {}

  public static TextView tv(Context c, CharSequence text, float sp, int color, boolean bold) {
    TextView t = new TextView(c);
    t.setText(text);
    t.setTextSize(sp);
    t.setTextColor(color);
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    t.setIncludeFontPadding(false);
    return t;
  }

  public static GradientDrawable topRounded(int color, float radius, int strokeColor, int strokeWidth) {
    return radii(color, new float[]{radius, radius, radius, radius, 0, 0, 0, 0}, strokeColor, strokeWidth);
  }

  public static GradientDrawable leftRounded(int color, float radius, int strokeColor, int strokeWidth) {
    return radii(color, new float[]{radius, radius, 0, 0, 0, 0, radius, radius}, strokeColor, strokeWidth);
  }

  public static GradientDrawable rightRounded(int color, float radius, int strokeColor, int strokeWidth) {
    return radii(color, new float[]{0, 0, radius, radius, radius, radius, 0, 0}, strokeColor, strokeWidth);
  }

  public static GradientDrawable radii(int color, float[] radii, int strokeColor, int strokeWidth) {
    GradientDrawable d = new GradientDrawable();
    d.setShape(GradientDrawable.RECTANGLE);
    d.setColor(color);
    d.setCornerRadii(radii);
    if (strokeWidth > 0) d.setStroke(strokeWidth, strokeColor);
    return d;
  }

  /** 左侧圆角、右侧贴边的胶囊按钮背景（带涟漪）。 */
  public static android.graphics.drawable.RippleDrawable leftRipple(int color, float radius, int strokeColor, int strokeWidth, int rippleColor) {
    GradientDrawable content = leftRounded(color, radius, strokeColor, strokeWidth);
    GradientDrawable mask = leftRounded(android.graphics.Color.WHITE, radius, 0, 0);
    return new android.graphics.drawable.RippleDrawable(
      android.content.res.ColorStateList.valueOf(rippleColor), content, mask);
  }
}
