package top.saymzx.easycontrol.app.ui;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.LinearGradient;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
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
  private boolean opaqueFill;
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

  public void setOpaqueFill(boolean opaqueFill) {
    if (this.opaqueFill != opaqueFill) { this.opaqueFill = opaqueFill; invalidateSelf(); }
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
    fillPaint.setColor(dark ? Color.rgb(19, 27, 45) : Color.rgb(250, 252, 255));
    fillPaint.setAlpha(opaqueFill ? 255 : Math.min(255, Math.round((dark ? 235 : 238) * mul)));
    r.set(b.left + 1, b.top + 1, b.right - 1, b.bottom - 1);
    canvas.drawRoundRect(r, rr, rr, fillPaint);

    // 液态玻璃高光边缘：左上镜面亮白渐变到右下冰蓝
    borderPaint.setStrokeWidth(Math.max(1f, 1.15f * densityVal));
    float off = borderPaint.getStrokeWidth() / 2f + 0.8f;
    r.set(b.left + off, b.top + off, b.right - off, b.bottom - off);
    int hiA = Math.min(255, Math.round((dark ? 96 : 220) * mul));
    int loA = Math.min(255, Math.round((dark ? 30 : 92) * mul));
    borderPaint.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
      Color.argb(hiA, 255, 255, 255), Color.argb(loA, 96, 165, 250), Shader.TileMode.CLAMP));
    canvas.drawRoundRect(r, rr, rr, borderPaint);
    borderPaint.setShader(null);
  }
}
