package top.saymzx.easycontrol.app.client.view;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 多层同心圆角矩形叠加的柔和外阴影：
 * - 不用 BlurMaskFilter（硬件加速下会被忽略或迫使整窗进入软件绘制层拖慢视频），直接在 GPU 硬件 Canvas 上绘制；
 * - 由外向内逐层内缩叠加低透明度深石板蓝黑（15,23,42），重叠层数向外自然减少，形成近似高斯羽化的柔和渐变外阴影。
 */
public class SoftShadowDrawable extends Drawable {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rf = new RectF();
  private final float radiusPx;
  private final int spreadPx;
  private int il, it, ir, ib;
  private static final int LAYERS = 24;

  public SoftShadowDrawable(float radiusPx, int spreadPx) {
    this.radiusPx = radiusPx;
    this.spreadPx = spreadPx;
    this.il = this.it = this.ir = this.ib = spreadPx;
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(0xFF0F172A);
  }

  public int getSpreadPx() { return spreadPx; }

  /** 设置内部实体卡片相对本 Drawable 画布边界的精确内边距（保证阴影内缘与卡片圆角精确对齐）。 */
  public void setInnerInsets(int l, int t, int r, int b) {
    this.il = l; this.it = t; this.ir = r; this.ib = b;
  }

  @Override
  public void draw(Canvas canvas) {
    Rect b = getBounds();
    if (b.width() <= 0 || b.height() <= 0 || spreadPx <= 0) return;
    float offsetY = spreadPx * 0.16f; // 略向下偏移，模拟自然顶部环境光
    for (int k = 0; k < LAYERS; k++) {
      float t = (float) k / (LAYERS - 1); // 0=最外层，1=最内层（贴合卡片边缘）
      float insetL = il * t, insetT = it * t, insetR = ir * t, insetB = ib * t;
      rf.set(b.left + insetL, b.top + insetT + offsetY * (1f - 0.35f * t),
             b.right - insetR, b.bottom - insetB + offsetY * (1f - 0.35f * t));
      float r = Math.max(2f, radiusPx + (1f - t) * spreadPx);
      // 外层每层 alpha=2、内层 alpha=3，24 层叠加后卡片边缘处峰值不透明度约 21%（比原先更淡更轻盈），向外平滑衰减到 0
      paint.setAlpha(t < 0.5f ? 2 : 3);
      canvas.drawRoundRect(rf, r, r, paint);
    }
  }

  @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
  @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
