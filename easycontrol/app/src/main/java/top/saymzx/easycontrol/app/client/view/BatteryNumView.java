package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import top.saymzx.easycontrol.app.ui.UiTheme;

/** 电池图标：圆角外壳 + 正极触头 + 电量填充底色 + 内部直接填写百分比数字（如 100、85）。 */
public final class BatteryNumView extends View {
  private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF body = new RectF(), inner = new RectF();
  private int pct = -1;
  private boolean charging = false;

  public BatteryNumView(Context context) {
    super(context);
    strokePaint.setStyle(Paint.Style.STROKE);
    strokePaint.setStrokeWidth(UiTheme.dp(context, 1.4f));
    textPaint.setTypeface(Typeface.DEFAULT_BOLD);
    textPaint.setTextAlign(Paint.Align.CENTER);
  }

  public void setState(int pct, boolean charging) {
    if (this.pct == pct && this.charging == charging) return;
    this.pct = pct;
    this.charging = charging;
    invalidate();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    Context c = getContext();
    float w = getWidth() - getPaddingLeft() - getPaddingRight();
    float h = getHeight() - getPaddingTop() - getPaddingBottom();
    if (w <= 0 || h <= 0) return;
    float ox = getPaddingLeft(), oy = getPaddingTop();

    float tipW = UiTheme.dp(c, 2.2f);
    float bodyW = w - tipW - UiTheme.dp(c, 1.5f);
    float bodyH = Math.min(UiTheme.dp(c, 19f), h);
    float left = ox, top = oy + (h - bodyH) / 2f;
    body.set(left, top, left + bodyW, top + bodyH);

    int accent = charging ? UiTheme.success(c) : UiTheme.primaryText(c);
    int neutral = UiTheme.textSecondary(c);
    int borderColor = charging ? UiTheme.success(c) : neutral;

    strokePaint.setColor(borderColor);
    // 电量填充底（柔和半透明，不干扰内部数字可读性）
    if (pct > 0) {
      float ratio = Math.max(0.06f, Math.min(1f, pct / 100f));
      float pad = UiTheme.dp(c, 2.4f);
      inner.set(body.left + pad, body.top + pad,
        body.left + pad + (body.width() - pad * 2) * ratio, body.bottom - pad);
      fillPaint.setColor(accent);
      fillPaint.setAlpha(charging ? 90 : 60);
      canvas.drawRoundRect(inner, UiTheme.dp(c, 2.2f), UiTheme.dp(c, 2.2f), fillPaint);
      fillPaint.setAlpha(255);
    }
    // 电池外框与正极触头
    canvas.drawRoundRect(body, UiTheme.dp(c, 4f), UiTheme.dp(c, 4f), strokePaint);
    fillPaint.setColor(borderColor);
    RectF tip = new RectF(body.right, top + bodyH * 0.3f, body.right + tipW, top + bodyH * 0.7f);
    canvas.drawRoundRect(tip, UiTheme.dp(c, 1f), UiTheme.dp(c, 1f), fillPaint);

    // 内部居中数字
    String txt = pct >= 0 ? String.valueOf(pct) : "--";
    float sp = pct >= 100 ? 8.5f : 9.5f;
    textPaint.setTextSize(sp * c.getResources().getDisplayMetrics().scaledDensity);
    textPaint.setColor(UiTheme.text(c));
    float cx = body.left + body.width() / 2f;
    float cy = body.centerY() - (textPaint.ascent() + textPaint.descent()) / 2f;
    canvas.drawText(txt, cx, cy, textPaint);
  }
}
