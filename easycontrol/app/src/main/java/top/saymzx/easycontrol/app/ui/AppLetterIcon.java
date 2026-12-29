package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.core.content.ContextCompat;

/**
 * 应用列表首字单色字母图标（Soft UI 风格）：
 * 图标底采用主题中性微灰 surfaceSubtle + 1dp ui_divider 细描边圆角方块，背景不铺彩色；
 * 只给首字母本身着色——颜色由包名 ID 哈希决定，同一包名永远同色，色相覆盖完整 0~360°；
 * 字色饱和度保持醇厚宝石感，明度按当前浅/深主题底自动调整至 WCAG 对比度 ≥4.8，任何色相都清晰可读。
 */
public final class AppLetterIcon {
  private AppLetterIcon() {}

  public static void apply(ImageView iconView, TextView letterView, FrameLayout bgView, String pkg, String displayName) {
    if (letterView == null || bgView == null) return;
    Context ctx = bgView.getContext();
    boolean dark = UiTheme.isAppNight(ctx);
    int tileBg = UiTheme.surfaceSubtle(ctx);
    int borderColor = UiTheme.color(ctx, top.saymzx.easycontrol.app.R.color.ui_divider);

    if (iconView != null) iconView.setVisibility(android.view.View.GONE);
    bgView.setBackground(UiTheme.roundStroke(tileBg, UiTheme.dp(ctx, 11f), borderColor, UiTheme.strokePx(ctx, 1f)));
    String letter = firstLetterOf(displayName != null && !displayName.trim().isEmpty()
      ? displayName.trim() : (pkg == null ? "?" : pkg));
    letterView.setText(letter);
    letterView.setTextColor(letterColorForPackage(pkg, tileBg, dark));
    letterView.setTranslationY(0f);
    letterView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, isCjk(letter) ? 25f : 32f);
    letterView.setVisibility(android.view.View.VISIBLE);
    centerInkVertically(letterView, letter);
  }

  /** 切换到真实远端图标 Bitmap（隐藏首字占位与方块底）。 */
  public static void applyBitmap(ImageView iconView, TextView letterView, FrameLayout bgView, android.graphics.Bitmap bitmap) {
    if (bitmap == null || iconView == null || letterView == null || bgView == null) return;
    bgView.setBackgroundColor(android.graphics.Color.TRANSPARENT);
    letterView.setVisibility(android.view.View.GONE);
    iconView.setImageBitmap(bitmap);
    iconView.setVisibility(android.view.View.VISIBLE);
  }

  private static boolean isCjk(String s) {
    if (s == null || s.isEmpty()) return false;
    int cp = s.codePointAt(0);
    return (cp >= 0x2E80 && cp <= 0x9FFF) || (cp >= 0xF900 && cp <= 0xFAFF) || (cp >= 0x3000 && cp <= 0x303F);
  }

  /** 读取 TextView 真实 Layout 基线与字形墨迹边界计算偏移，使英文与汉字在方块内视觉居中且不裁切。 */
  private static void centerInkVertically(final TextView tv, final String text) {
    Runnable task = new Runnable() {
      @Override public void run() {
        android.text.Layout layout = tv.getLayout();
        if (layout == null) return;
        android.graphics.Paint paint = tv.getPaint();
        android.graphics.Rect bounds = new android.graphics.Rect();
        paint.getTextBounds(text, 0, text.length(), bounds);
        float h = tv.getHeight();
        float baseline = tv.getTotalPaddingTop() + layout.getLineBaseline(0);
        float inkCenter = baseline + (bounds.top + bounds.bottom) / 2f;
        tv.setTranslationY(h / 2f - inkCenter);
      }
    };
    if (tv.getLayout() != null && tv.getHeight() > 0) task.run();
    else tv.post(task);
  }

  /** 取应用名首字符（中文取第一个汉字，英文转大写；兼容 emoji 代理对）。 */
  static String firstLetterOf(String s) {
    if (s == null || s.isEmpty()) return "?";
    int start = 0;
    while (start < s.length() && Character.isWhitespace(s.charAt(start))) start++;
    if (start >= s.length()) return "?";
    int cp = s.codePointAt(start);
    if (cp >= 0xD800 && cp <= 0xDFFF) return "?";
    String one = new String(Character.toChars(cp));
    if (Character.isLetter(cp) && cp <= 0xFFFF) return one.toUpperCase(java.util.Locale.ROOT);
    return one;
  }

  /** 由包名生成确定性字母色：色相全谱分布，明度迭代至与图标底对比度 ≥4.8。 */
  public static int letterColorForPackage(String pkg, int tileBg, boolean dark) {
    String key = pkg == null ? "" : pkg;
    int h = key.hashCode();
    h ^= (h >>> 16);
    int hueInt = h % 360;
    if (hueInt < 0) hueInt += 360;
    float hue = hueInt / 360f;

    float s = (dark ? 0.64f : 0.72f) + ((h >>> 8) & 3) * (dark ? 0.02f : 0.025f);
    float l;
    if (dark) l = (hueInt >= 38 && hueInt <= 175) ? 0.60f : 0.66f;
    else l = (hueInt >= 35 && hueInt <= 190) ? 0.38f : 0.44f;

    float tileLum = relativeLuminance(tileBg);
    int rgb = hslToColor(hue, s, l);
    for (int i = 0; i < 60; i++) {
      rgb = hslToColor(hue, s, l);
      float lum = relativeLuminance(rgb);
      float c = lum > tileLum ? (lum + 0.05f) / (tileLum + 0.05f) : (tileLum + 0.05f) / (lum + 0.05f);
      if (c >= 4.8f) return rgb;
      l += dark ? 0.01f : -0.01f;
      l = Math.max(0.18f, Math.min(0.85f, l));
    }
    return rgb;
  }

  private static float relativeLuminance(int color) {
    float r = lin(((color >> 16) & 0xFF) / 255f);
    float g = lin(((color >> 8) & 0xFF) / 255f);
    float b = lin((color & 0xFF) / 255f);
    return 0.2126f * r + 0.7152f * g + 0.0722f * b;
  }

  private static float lin(float c) {
    return c <= 0.03928f ? c / 12.92f : (float) Math.pow((c + 0.055f) / 1.055f, 2.4);
  }

  /** HSL（h∈[0,1), s∈[0,1], l∈[0,1]）转不透明 ColorInt。 */
  static int hslToColor(float h, float s, float l) {
    float c = (1f - Math.abs(2f * l - 1f)) * s;
    float hp = h * 6f;
    float x = c * (1f - Math.abs(hp % 2f - 1f));
    float r1 = 0, g1 = 0, b1 = 0;
    int seg = (int) Math.floor(hp);
    switch (seg) {
      case 0: r1 = c; g1 = x; break;
      case 1: r1 = x; g1 = c; break;
      case 2: g1 = c; b1 = x; break;
      case 3: g1 = x; b1 = c; break;
      case 4: r1 = x; b1 = c; break;
      default: r1 = c; b1 = x; break;
    }
    float m = l - c / 2f;
    int r = Math.round((r1 + m) * 255f);
    int g = Math.round((g1 + m) * 255f);
    int b = Math.round((b1 + m) * 255f);
    return Color.rgb(r, g, b);
  }
}
