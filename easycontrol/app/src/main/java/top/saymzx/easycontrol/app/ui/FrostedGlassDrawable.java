package top.saymzx.easycontrol.app.ui;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 普通毛玻璃背景：均匀半透明磨砂底色 + 一圈简单细描边（无液态虹彩/高光弧），
 * 支持只改背景透明度 glassAlpha（默认 0.72，静置 0.34），上面图标文字保持清晰不变暗。
 */
public final class FrostedGlassDrawable extends Drawable {
  private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF r = new RectF();

  private float radiusPx;
  private float glassAlpha = 0.72f;
  private boolean dark;
  private ValueAnimator glassAnim;
  private static final float BASE_ALPHA = 0.72f;

  public FrostedGlassDrawable(android.content.Context ctx, float cornerRadiusPx) {
    this.densitySet(ctx);
    this.radiusPx = cornerRadiusPx;
    this.dark = ctx != null && UiTheme.isAppNight(ctx);
    borderPaint.setStyle(Paint.Style.STROKE);
    borderPaint.setStrokeWidth(Math.max(1f, 1f * this.densityVal));
  }

  private float densityVal = 2f;
  private void densitySet(android.content.Context ctx) {
    this.densityVal = ctx != null ? ctx.getResources().getDisplayMetrics().density : 2f;
    borderPaint.setStrokeWidth(Math.max(1f, 0.8f * densityVal));
  }

  public void setDark(boolean dark) {
    if (this.dark != dark) { this.dark = dark; invalidateSelf(); }
  }

  public void setCornerRadius(float px) {
    if (Math.abs(this.radiusPx - px) > 0.5f) { this.radiusPx = px; invalidateSelf(); }
  }

  public float getGlassAlpha() { return glassAlpha; }

  public void setGlassAlpha(float alpha) {
    float clamped = Math.max(0f, Math.min(1f, alpha));
    if (Math.abs(this.glassAlpha - clamped) > 0.001f) {
      this.glassAlpha = clamped;
      invalidateSelf();
    }
  }

  public void animateGlassAlpha(float target, long durationMs) {
    if (glassAnim != null) glassAnim.cancel();
    float start = this.glassAlpha;
    if (Math.abs(start - target) < 0.005f) { setGlassAlpha(target); return; }
    glassAnim = ValueAnimator.ofFloat(start, target);
    glassAnim.setDuration(durationMs);
    glassAnim.addUpdateListener(a -> setGlassAlpha((Float) a.getAnimatedValue()));
    glassAnim.start();
  }

  @Override public void setAlpha(int alpha) { setGlassAlpha(alpha / 255f); }
  @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) { }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

  @Override
  public void getOutline(Outline outline) {
    outline.setRoundRect(getBounds(), Math.min(radiusPx, Math.min(getBounds().width(), getBounds().height()) / 2f));
  }

  @Override
  public void draw(Canvas canvas) {
    Rect b = getBounds();
    if (b.width() <= 2 || b.height() <= 2) return;
    float rr = Math.min(radiusPx, (b.height() - 2) / 2f);
    float mul = Math.max(0f, Math.min(1.4f, glassAlpha / BASE_ALPHA));

    // 普通均匀毛玻璃底色：激活态约 90% 磨砂不透明度，静置态随 glassAlpha 等比变薄
    fillPaint.setColor(dark ? Color.rgb(36, 40, 52) : Color.rgb(246, 248, 253));
    fillPaint.setAlpha(Math.min(255, Math.round((dark ? 224 : 234) * mul)));
    r.set(b.left + 1, b.top + 1, b.right - 1, b.bottom - 1);
    canvas.drawRoundRect(r, rr, rr, fillPaint);

    // 低存在感柔和发丝边线：低饱和浅灰蓝（浅色）/ 极淡白（深色），不再用深墨色突兀黑边
    if (dark) {
      borderPaint.setColor(Color.argb(Math.min(255, Math.round(22 * mul)), 255, 255, 255));
    } else {
      borderPaint.setColor(Color.argb(Math.min(255, Math.round(20 * mul)), 120, 132, 152));
    }
    float off = borderPaint.getStrokeWidth() / 2f + 0.5f;
    r.set(b.left + off, b.top + off, b.right - off, b.bottom - off);
    canvas.drawRoundRect(r, rr, rr, borderPaint);
  }
}
