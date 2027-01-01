package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import java.util.Locale;

import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 电池图标：圆角外壳 + 正极触头 + 电量填充底色 + 内部电量数字。
 * 当获取到有效非零功率（powerW > 0）时，内部并排显示「电量 | 功率」（放电功率带 -，充电不带 +），
 * 电池外壳宽度按内容自动撑开；powerW <= 0（未获取到或为 0）时只显示电量并收回默认宽度。
 */
public final class BatteryNumView extends View {
  private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint sepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF body = new RectF(), inner = new RectF();
  private int pct = -1;
  private boolean charging = false;
  private float powerW = -1f;

  public BatteryNumView(Context context) {
    super(context);
    strokePaint.setStyle(Paint.Style.STROKE);
    strokePaint.setStrokeWidth(UiTheme.dp(context, 1.4f));
    textPaint.setTypeface(Typeface.DEFAULT_BOLD);
    sepPaint.setStrokeWidth(Math.max(1f, UiTheme.strokePx(context, 1f)));
  }

  public void setState(int pct, boolean charging) {
    setState(pct, charging, -1f);
  }

  public void setState(int pct, boolean charging, float powerW) {
    float pw = powerW > 0f ? powerW : -1f;
    if (this.pct == pct && this.charging == charging && Math.abs(this.powerW - pw) < 0.001f) return;
    boolean layoutMayChange = (this.powerW > 0f) != (pw > 0f) || !powerText(this.powerW, charging).equals(powerText(pw, charging));
    this.pct = pct;
    this.charging = charging;
    this.powerW = pw;
    if (layoutMayChange) requestLayout();
    invalidate();
  }

  private static String powerText(float w, boolean charge) {
    float safe = Math.max(0f, w);
    String num = safe < 100f ? String.format(Locale.US, "%.1f", safe) : String.format(Locale.US, "%.0f", safe);
    return charge ? num : "-" + num;
  }

  private float textSp(Context c, float sp) {
    return sp * c.getResources().getDisplayMetrics().scaledDensity;
  }

  @Override
  protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    Context c = getContext();
    textPaint.setTextSize(textSp(c, 8.5f));
    String pctStr = pct >= 0 ? String.valueOf(pct) : "--";
    boolean showPower = powerW > 0f;
    float sepArea = UiTheme.dp(c, 8f); // 左右各约 4dp 间距，中间画 1 根细竖线
    float contentW = textPaint.measureText(pctStr) + (showPower ? sepArea + textPaint.measureText(powerText(powerW, charging)) : 0f);
    // 内边距左右各 5.5dp + 右侧正极触头 3.7dp；无功率时保持原 40dp 默认最小宽度
    float tipAllow = UiTheme.dp(c, 3.7f);
    float bodyNeedW = contentW + UiTheme.dp(c, 11f);
    float desiredW = Math.max(UiTheme.dp(c, 40f), bodyNeedW + tipAllow) + getPaddingLeft() + getPaddingRight();
    int w = resolveSize((int) Math.ceil(desiredW), widthMeasureSpec);
    int h = resolveSize(UiTheme.dp(c, 30f), heightMeasureSpec);
    setMeasuredDimension(w, h);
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
    float left = ox + UiTheme.dp(c, 0.75f), top = oy + (h - bodyH) / 2f;
    body.set(left, top, left + bodyW, top + bodyH);

    int accent = charging ? UiTheme.success(c) : UiTheme.primaryText(c);
    int neutral = UiTheme.textSecondary(c);
    int borderColor = charging ? UiTheme.success(c) : neutral;

    strokePaint.setColor(borderColor);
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
    canvas.drawRoundRect(body, UiTheme.dp(c, 4f), UiTheme.dp(c, 4f), strokePaint);
    fillPaint.setColor(borderColor);
    RectF tip = new RectF(body.right, top + bodyH * 0.3f, body.right + tipW, top + bodyH * 0.7f);
    canvas.drawRoundRect(tip, UiTheme.dp(c, 1f), UiTheme.dp(c, 1f), fillPaint);

    // 内部文字：仅电量 或 电量 + 细竖线 + 功率
    textPaint.setTextSize(textSp(c, 8.5f));
    textPaint.setTextAlign(Paint.Align.CENTER);
    textPaint.setColor(UiTheme.text(c));
    sepPaint.setColor(neutral);

    String pctStr = pct >= 0 ? String.valueOf(pct) : "--";
    boolean showPower = powerW > 0f;
    float pctW = textPaint.measureText(pctStr);
    float sepArea = UiTheme.dp(c, 8f);
    float powerWpx = showPower ? textPaint.measureText(powerText(powerW, charging)) : 0f;
    float groupW = pctW + (showPower ? sepArea + powerWpx : 0f);

    float gx = body.left + (body.width() - groupW) / 2f;
    float baseline = body.centerY() - (textPaint.ascent() + textPaint.descent()) / 2f;
    canvas.drawText(pctStr, gx + pctW / 2f, baseline, textPaint);
    if (showPower) {
      float sepX = gx + pctW + sepArea / 2f;
      canvas.drawLine(sepX, body.centerY() - UiTheme.dp(c, 4.5f), sepX, body.centerY() + UiTheme.dp(c, 4.5f), sepPaint);
      canvas.drawText(powerText(powerW, charging), sepX + sepArea / 2f + powerWpx / 2f, baseline, textPaint);
    }
  }
}
