package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 多任务内存三色分段条（一整条圆角线）：
 * 总长度 = 总内存；左段「本屏占用」（品牌紫）+ 中段「手机其余已用」（天蓝）+ 右段「剩余可用」（浅灰底）。
 */
public final class MemUsageBarView extends View {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path clipPath = new Path();
  private final RectF rect = new RectF();
  private long vdKb = 0L, usedKb = 0L, totalKb = 0L;

  public MemUsageBarView(Context context) { super(context); }
  public MemUsageBarView(Context context, AttributeSet attrs) { super(context, attrs); }

  public void setValues(long vdKb, long usedKb, long totalKb) {
    if (this.vdKb == vdKb && this.usedKb == usedKb && this.totalKb == totalKb) return;
    this.vdKb = Math.max(0L, vdKb);
    this.usedKb = Math.max(0L, usedKb);
    this.totalKb = Math.max(0L, totalKb);
    invalidate();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    int w = getWidth(), h = getHeight();
    if (w <= 0 || h <= 0) return;
    float left = getPaddingLeft(), top = getPaddingTop();
    float right = w - getPaddingRight(), bottom = h - getPaddingBottom();
    if (right <= left || bottom <= top) return;
    rect.set(left, top, right, bottom);
    float rr = (bottom - top) / 2f;

    Context c = getContext();
    int colVd = UiTheme.primary(c);
    int colUsed = Color.rgb(14, 165, 233);
    int colRest = UiTheme.isAppNight(c) ? Color.argb(85, 148, 163, 184) : Color.argb(70, 100, 116, 139);

    // 底轨即第三段（剩余内存），先画满整条圆角底
    paint.setColor(colRest);
    canvas.drawRoundRect(rect, rr, rr, paint);

    float vdFrac = totalKb > 0 ? Math.min(1f, vdKb / (float) totalKb) : 0f;
    float usedOtherFrac = totalKb > 0 ? Math.max(0f, (Math.max(usedKb, vdKb) - vdKb) / (float) totalKb) : 0f;
    if (vdFrac + usedOtherFrac > 1f) usedOtherFrac = Math.max(0f, 1f - vdFrac);

    float x0 = left, x1 = left + (right - left) * vdFrac, x2 = x1 + (right - left) * usedOtherFrac;
    clipPath.reset();
    clipPath.addRoundRect(rect, rr, rr, Path.Direction.CW);
    canvas.save();
    canvas.clipPath(clipPath);
    if (x1 > x0) { paint.setColor(colVd); canvas.drawRect(x0, top, x1, bottom, paint); }
    if (x2 > x1) { paint.setColor(colUsed); canvas.drawRect(x1, top, x2, bottom, paint); }
    canvas.restore();
  }
}
