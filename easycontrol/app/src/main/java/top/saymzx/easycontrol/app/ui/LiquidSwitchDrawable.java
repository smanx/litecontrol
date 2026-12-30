package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import top.saymzx.easycontrol.app.R;

/** 液态空间胶囊开关背景：整体自绘圆角轨道 + 白色圆球滑块，避免框架 Switch 裁切内部 thumb/track。 */
public final class LiquidSwitchDrawable extends Drawable {
  private final Context context;
  private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint thumbRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF();
  private boolean checked;
  private final int trackW, trackH;

  public LiquidSwitchDrawable(Context context, boolean checked) {
    this.context = context;
    this.checked = checked;
    float d = context.getResources().getDisplayMetrics().density;
    trackW = Math.round(44f * d);
    trackH = Math.round(25f * d);
    strokePaint.setStyle(Paint.Style.STROKE);
    strokePaint.setStrokeWidth(Math.max(1f, d));
    strokePaint.setColor(UiTheme.color(context, R.color.ui_control_border));
    thumbRingPaint.setStyle(Paint.Style.STROKE);
    thumbRingPaint.setStrokeWidth(Math.max(1f, d));
    thumbRingPaint.setColor(Color.argb(30, 15, 23, 42));
    thumbPaint.setColor(Color.WHITE);
  }

  @Override
  public boolean isStateful() {
    return true;
  }

  @Override
  protected boolean onStateChange(int[] stateSet) {
    boolean on = false;
    for (int s : stateSet) {
      if (s == android.R.attr.state_checked) { on = true; break; }
    }
    if (checked != on) {
      checked = on;
      invalidateSelf();
      return true;
    }
    return false;
  }

  @Override
  public int getIntrinsicWidth() {
    return trackW;
  }

  @Override
  public int getIntrinsicHeight() {
    return trackH;
  }

  @Override
  public void draw(Canvas canvas) {
    android.graphics.Rect b = getBounds();
    float w = b.width() > 0 ? b.width() : trackW;
    float h = b.height() > 0 ? b.height() : trackH;
    float left = b.left, top = b.top;
    trackPaint.setColor(UiTheme.color(context,
      checked ? R.color.ui_switch_track_on : R.color.ui_switch_track_off));
    rect.set(left, top, left + w, top + h);
    float r = h / 2f;
    canvas.drawRoundRect(rect, r, r, trackPaint);
    if (!checked) {
      float s = strokePaint.getStrokeWidth() / 2f;
      rect.set(left + s, top + s, left + w - s, top + h - s);
      canvas.drawRoundRect(rect, r - s, r - s, strokePaint);
    }
    float d = context.getResources().getDisplayMetrics().density;
    float pad = 3f * d;
    float tr = (h - 2f * pad) / 2f;
    float cx = checked ? (left + w - pad - tr) : (left + pad + tr);
    float cy = top + h / 2f;
    canvas.drawCircle(cx, cy, tr + 0.5f * d, thumbRingPaint);
    canvas.drawCircle(cx, cy, tr, thumbPaint);
  }

  @Override
  public void setAlpha(int alpha) {
    trackPaint.setAlpha(alpha);
  }

  @Override
  public void setColorFilter(android.graphics.ColorFilter colorFilter) {
  }

  @Override
  public int getOpacity() {
    return android.graphics.PixelFormat.TRANSLUCENT;
  }
}
