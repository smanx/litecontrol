package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * 液态空间（Liquid Glass）极光环境光底图：
 * 冰蓝/深空底色 + 三处柔和径向色雾（钴蓝、薄荷青、薰衣草紫），置于普通 Activity 根视图底层，
 * 半透玻璃卡片浮在其上呈现环境色折射感。
 */
public class AuroraBackdropDrawable extends Drawable {
  private final boolean night;
  private final boolean oled;
  private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint topFadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private int lastW = -1, lastH = -1;
  private RadialGradient blueGlow, mintGlow, violetGlow;
  private LinearGradient topFade;

  public AuroraBackdropDrawable(Context context) {
    this.night = UiTheme.isAppNight(context);
    this.oled = night && UiTheme.isOledActive(context);
    this.basePaint.setColor(oled ? Color.BLACK : UiTheme.bg(context));
  }

  @Override protected void onBoundsChange(android.graphics.Rect bounds) {
    super.onBoundsChange(bounds);
    lastW = -1;
  }

  private void rebuildShaders(int w, int h) {
    if (w == lastW && h == lastH) return;
    lastW = w;
    lastH = h;
    if (oled) return;
    float scale = Math.max(w, h * 0.7f);
    int[] c = night ? new int[] {
      Color.rgb(37, 99, 235), Color.rgb(16, 185, 129), Color.rgb(139, 92, 246)
    } : new int[] {
      Color.rgb(96, 165, 250), Color.rgb(52, 211, 153), Color.rgb(167, 139, 250)
    };
    int[] alpha = night ? new int[] { 88, 58, 66 } : new int[] { 118, 76, 72 };
    blueGlow = new RadialGradient(w * 0.12f, h * 0.06f, scale * 0.62f,
      c[0] != 0 ? withAlpha(c[0], alpha[0]) : 0, Color.TRANSPARENT, Shader.TileMode.CLAMP);
    mintGlow = new RadialGradient(w * 0.96f, h * 0.24f, scale * 0.56f,
      withAlpha(c[1], alpha[1]), Color.TRANSPARENT, Shader.TileMode.CLAMP);
    violetGlow = new RadialGradient(w * 0.42f, h * 0.92f, scale * 0.62f,
      withAlpha(c[2], alpha[2]), Color.TRANSPARENT, Shader.TileMode.CLAMP);
    int topCol = night ? 0x4D0E1D3D : 0x80F7FBFF;
    topFade = new LinearGradient(0, 0, 0, Math.max(1, h * 0.22f), topCol, Color.TRANSPARENT, Shader.TileMode.CLAMP);
  }

  private static int withAlpha(int color, int alpha) {
    return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
  }

  @Override public void draw(Canvas canvas) {
    android.graphics.Rect b = getBounds();
    int w = b.width(), h = b.height();
    if (w <= 0 || h <= 0) return;
    rebuildShaders(w, h);
    canvas.drawColor(basePaint.getColor());
    if (oled) return;
    glowPaint.setShader(blueGlow);
    canvas.drawRect(b, glowPaint);
    glowPaint.setShader(mintGlow);
    canvas.drawRect(b, glowPaint);
    glowPaint.setShader(violetGlow);
    canvas.drawRect(b, glowPaint);
    glowPaint.setShader(null);
    if (topFade != null) {
      topFadePaint.setShader(topFade);
      canvas.drawRect(0, 0, w, h * 0.22f, topFadePaint);
      topFadePaint.setShader(null);
    }
  }

  @Override public void setAlpha(int alpha) { basePaint.setAlpha(alpha); glowPaint.setAlpha(alpha); }
  @Override public void setColorFilter(ColorFilter colorFilter) { glowPaint.setColorFilter(colorFilter); }
  @Override public int getOpacity() { return PixelFormat.OPAQUE; }
}
