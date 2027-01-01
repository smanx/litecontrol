package top.saymzx.easycontrol.app.console;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/** 工作台空画布插画：绘制蓝图网格上的多窗口布局与「添加窗口」占位格。 */
public class ConsoleEmptyArtView extends View {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF();
  private final Path path = new Path();
  private final float d;
  private final boolean night;
  private String badgeText = "";
  private String addHint = "";

  public ConsoleEmptyArtView(Context context, boolean night) {
    super(context);
    this.night = night;
    d = getResources().getDisplayMetrics().density;
    textPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    textPaint.setTextAlign(Paint.Align.LEFT);
  }

  private int col(int nightColor, int lightColor) { return night ? nightColor : lightColor; }

  public void setLabels(String badge, String addLabel) {
    badgeText = badge == null ? "" : badge;
    addHint = addLabel == null ? "" : addLabel;
    invalidate();
  }

  private float dp(float v) { return v * d; }

  @Override
  protected void onDraw(Canvas c) {
    super.onDraw(c);
    float w = getWidth(), h = getHeight();
    if (w <= 0 || h <= 0) return;

    // 画布卡片外阴影与圆角底板
    rect.set(dp(6), dp(8), w - dp(6), h - dp(8));
    fillRound(c, rect, dp(18), col(0x66000000, 0x1A0F172A), 0, 0);
    rect.set(dp(6), dp(4), w - dp(6), h - dp(12));
    float radius = dp(18);
    path.reset();
    path.addRoundRect(rect, radius, radius, Path.Direction.CW);
    paint.setStyle(Paint.Style.FILL);
    paint.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
      col(0xFF12203A, 0xFFFFFFFF), col(0xFF0A1222, 0xFFEAF1FD), Shader.TileMode.CLAMP));
    c.drawPath(path, paint);
    paint.setShader(null);

    c.save();
    c.clipPath(path);
    // 环境蓝光
    paint.setShader(new RadialGradient(w * 0.3f, h * 0.42f, w * 0.55f,
      night ? new int[]{0x423B82F6, 0x143B82F6, 0x00000000} : new int[]{0x263B82F6, 0x0D3B82F6, 0x00000000},
      null, Shader.TileMode.CLAMP));
    c.drawRect(rect, paint);
    paint.setShader(null);

    // 蓝图网格
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(dp(0.6f));
    paint.setColor(col(0x1A60A5FA, 0x1A2563EB));
    float step = dp(18);
    for (float x = rect.left; x <= rect.right; x += step) c.drawLine(x, rect.top, x, rect.bottom, paint);
    for (float y = rect.top; y <= rect.bottom; y += step) c.drawLine(rect.left, y, rect.right, y, paint);
    c.restore();
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(dp(1));
    paint.setColor(col(0x334B8BFF, 0x2E2563EB));
    c.drawRoundRect(rect, radius, radius, paint);
    paint.setStyle(Paint.Style.FILL);

    // 顶部模拟画布工具条
    float barY = dp(19);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(0xFF3B82F6);
    c.drawCircle(dp(24), barY, dp(3), paint);
    fillRound(c, new RectF(dp(31), barY - dp(3), dp(78), barY + dp(3)), dp(3), col(0x4D93C5FD, 0x592563EB), 0, 0);
    fillRound(c, new RectF(w - dp(86), barY - dp(7), w - dp(54), barY + dp(7)), dp(7), col(0x242F6BFF, 0x1F2563EB), 0, 0);
    fillRound(c, new RectF(w - dp(50), barY - dp(7), w - dp(22), barY + dp(7)), dp(7), col(0x1A94A3B8, 0x1A64748B), 0, 0);

    // 三格模拟工作区：左大窗 + 右上小窗 + 右下添加占位
    float gap = dp(9);
    RectF left = new RectF(dp(20), dp(34), w * 0.575f, h - dp(26));
    float rx = left.right + gap;
    RectF rightTop = new RectF(rx, dp(34), w - dp(20), dp(34) + (h - dp(60) - gap) * 0.45f);
    RectF slot = new RectF(rx, rightTop.bottom + gap, w - dp(20), left.bottom);

    drawWindow(c, left, 0xFF3B82F6, 0xFF2563EB, 0);
    drawWindow(c, rightTop, 0xFF8B5CF6, 0xFF7C3AED, 1);
    drawAddSlot(c, slot);

    // 分隔小棒
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(0xFF60A5FA);
    float midY = left.centerY();
    float midX = left.right + gap / 2f;
    fillRound(c, new RectF(midX - dp(1.6f), midY - dp(13), midX + dp(1.6f), midY + dp(13)), dp(2), 0x9960A5FA, 0, 0);
    float rightMidX = (slot.left + slot.right) / 2f;
    float midGapY = rightTop.bottom + gap / 2f;
    fillRound(c, new RectF(rightMidX - dp(12), midGapY - dp(1.5f), rightMidX + dp(12), midGapY + dp(1.5f)), dp(2), 0x668B5CF6, 0, 0);

    // 悬浮标签胶囊
    textPaint.setTextSize(dp(10.5f));
    float labelW = badgeText.isEmpty() ? 0 : textPaint.measureText(badgeText);
    float pillW = labelW + dp(32);
    float pillLeft = dp(24);
    float pillTop = h - dp(34);
    RectF pill = new RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + dp(23));
    fillRound(c, pill, dp(12), col(0xF2182C4C, 0xF5FFFFFF), dp(1), 0x664B8BFF);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(col(0xFF34D399, 0xFF10B981));
    c.drawCircle(pillLeft + dp(11), pill.centerY(), dp(3), paint);
    textPaint.setColor(col(0xFFD6E6FF, 0xFF1D4ED8));
    Paint.FontMetrics fm = textPaint.getFontMetrics();
    c.drawText(badgeText, pillLeft + dp(19), pill.centerY() - (fm.ascent + fm.descent) / 2f, textPaint);
  }

  private void drawWindow(Canvas c, RectF r, int accent, int deepAccent, int variant) {
    c.save();
    path.reset();
    path.addRoundRect(r, dp(10), dp(10), Path.Direction.CW);
    c.clipPath(path);
    float rad = dp(10);
    fillRound(c, new RectF(r.left, r.top + dp(3), r.right, r.bottom + dp(3)), rad, col(0x55000000, 0x140F172A), 0, 0);
    fillRound(c, r, rad, col(0xF2142038, 0xFFFFFFFF), dp(1.2f), (accent & 0x00FFFFFF) | col(0x99000000, 0x59000000));

    // 标题栏（圆角仅上方）
    float headH = dp(15);
    float[] radii = {rad, rad, rad, rad, 0, 0, 0, 0};
    path.reset();
    rect.set(r.left + dp(0.6f), r.top + dp(0.6f), r.right - dp(0.6f), r.top + headH);
    path.addRoundRect(rect, radii, Path.Direction.CW);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(col(0xFF1D3050, 0xFFEEF4FF));
    c.drawPath(path, paint);
    paint.setColor(col(0x334B6A99, 0x1F2563EB));
    paint.setStrokeWidth(dp(0.6f));
    c.drawLine(r.left, r.top + headH, r.right, r.top + headH, paint);

    // 呼应窗格中央三点：中间点略大
    paint.setStyle(Paint.Style.FILL);
    float cy = r.top + headH / 2f;
    paint.setColor(col(0xFF7FA6D9, 0xFF93C5FD));
    c.drawCircle(r.centerX() - dp(5), cy, dp(1.4f), paint);
    paint.setColor(col(0xFFBFDBFE, 0xFF3B82F6));
    c.drawCircle(r.centerX(), cy, dp(1.9f), paint);
    paint.setColor(col(0xFF7FA6D9, 0xFF93C5FD));
    c.drawCircle(r.centerX() + dp(5), cy, dp(1.4f), paint);

    float pad = dp(8);
    float ix = r.left + pad, ir = r.right - pad;
    float iy = r.top + headH + pad;
    if (variant == 0) {
      float bannerH = Math.min(dp(38), (r.height() - headH) * 0.36f);
      RectF banner = new RectF(ix, iy, ir, iy + bannerH);
      fillRound(c, banner, dp(7), accent, 0, 0);
      paint.setShader(new LinearGradient(banner.left, banner.top, banner.right, banner.bottom,
        deepAccent, 0xFF6366F1, Shader.TileMode.CLAMP));
      c.drawRoundRect(banner, dp(7), dp(7), paint);
      paint.setShader(null);
      paint.setStyle(Paint.Style.FILL);
      paint.setColor(0x3DFFFFFF);
      c.drawCircle(ix + dp(12), iy + bannerH / 2f, dp(7), paint);
      fillRound(c, new RectF(ix + dp(24), iy + bannerH / 2f - dp(5), ir - dp(10), iy + bannerH / 2f - dp(1)), dp(2), 0xCCFFFFFF, 0, 0);
      fillRound(c, new RectF(ix + dp(24), iy + bannerH / 2f + dp(2), ir - dp(24), iy + bannerH / 2f + dp(5.5f)), dp(2), 0x66FFFFFF, 0, 0);

      float lineY = banner.bottom + dp(9);
      fillRound(c, new RectF(ix, lineY, ir - dp(18), lineY + dp(4)), dp(2), col(0x4D94A3B8, 0x40475569), 0, 0);
      fillRound(c, new RectF(ix, lineY + dp(9), ir - dp(38), lineY + dp(13)), dp(2), col(0x3394A3B8, 0x2B475569), 0, 0);

      // 底部 2×2 微应用磁贴
      float tilesTop = lineY + dp(23);
      float tw = (ir - ix - dp(7)) / 2f;
      int[] cols = {0x332563EB, 0x330D9488, 0x337C3AED, 0x33D97706};
      int[] darkCols = {0x552563EB, 0x550D9488, 0x557C3AED, 0x55D97706};
      int[] solidCols = {0xCC2563EB, 0xCC0D9488, 0xCC7C3AED, 0xCCD97706};
      for (int i = 0; i < 4; i++) {
        float tx = ix + (i % 2) * (tw + dp(7));
        float ty = tilesTop + (i / 2) * (dp(17) + dp(5));
        RectF tile = new RectF(tx, ty, tx + tw, Math.min(r.bottom - pad, ty + dp(17)));
        if (tile.height() >= dp(6)) {
          fillRound(c, tile, dp(5), night ? darkCols[i] : cols[i], 0, 0);
          int iconCol = night ? 0x99FFFFFF : solidCols[i];
          int iconSubCol = night ? 0x66FFFFFF : (solidCols[i] & 0x00FFFFFF) | 0x80000000;
          fillRound(c, new RectF(tile.left + dp(6), tile.centerY() - dp(3), tile.left + dp(12), tile.centerY() + dp(3)), dp(2), iconCol, 0, 0);
          fillRound(c, new RectF(tile.left + dp(16), tile.centerY() - dp(2), tile.right - dp(6), tile.centerY() + dp(2)), dp(1), iconSubCol, 0, 0);
        }
      }
    } else {
      paint.setStyle(Paint.Style.FILL);
      paint.setColor(col(0x668B5CF6, 0x268B5CF6));
      c.drawCircle(ix + dp(9), iy + dp(9), dp(9), paint);
      fillRound(c, new RectF(ix + dp(23), iy + dp(3), ir - dp(4), iy + dp(7)), dp(2), col(0xBBA5B4FC, 0xCC7C3AED), 0, 0);
      fillRound(c, new RectF(ix + dp(23), iy + dp(11), ir - dp(18), iy + dp(14)), dp(1.5f), col(0x557E8BA3, 0x4D475569), 0, 0);
      fillRound(c, new RectF(ix, iy + dp(24), ir, iy + dp(28)), dp(2), col(0x3D94A3B8, 0x33475569), 0, 0);
      fillRound(c, new RectF(ix, iy + dp(33), ir - dp(16), iy + dp(37)), dp(2), col(0x2994A3B8, 0x26475569), 0, 0);
    }
    c.restore();
  }

  private void drawAddSlot(Canvas c, RectF r) {
    rect.set(r.left, r.top, r.right, r.bottom);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(col(0xCC132342, 0xFFF2F7FF));
    c.drawRoundRect(rect, dp(10), dp(10), paint);

    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(dp(1.2f));
    paint.setColor(0xB33B82F6);
    paint.setPathEffect(new DashPathEffect(new float[]{dp(4), dp(3)}, 0));
    c.drawRoundRect(rect, dp(10), dp(10), paint);
    paint.setPathEffect(null);
    paint.setStyle(Paint.Style.FILL);

    float cx = r.centerX();
    float cy = r.centerY() - (addHint.isEmpty() ? 0 : dp(7));
    paint.setShader(new RadialGradient(cx, cy, dp(26), col(0x553B82F6, 0x333B82F6), 0x003B82F6, Shader.TileMode.CLAMP));
    c.drawCircle(cx, cy, dp(26), paint);
    paint.setShader(null);

    paint.setColor(0xFF2F6BFF);
    c.drawCircle(cx, cy, dp(13), paint);
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeCap(Paint.Cap.ROUND);
    paint.setStrokeWidth(dp(2.2f));
    paint.setColor(0xFFFFFFFF);
    c.drawLine(cx - dp(5.5f), cy, cx + dp(5.5f), cy, paint);
    c.drawLine(cx, cy - dp(5.5f), cx, cy + dp(5.5f), paint);
    paint.setStrokeCap(Paint.Cap.BUTT);
    paint.setStyle(Paint.Style.FILL);

    if (!addHint.isEmpty()) {
      textPaint.setTextAlign(Paint.Align.CENTER);
      textPaint.setTextSize(dp(10.5f));
      textPaint.setColor(col(0xFF93C5FD, 0xFF2563EB));
      Paint.FontMetrics fm = textPaint.getFontMetrics();
      c.drawText(addHint, cx, cy + dp(26) - (fm.ascent + fm.descent) / 2f, textPaint);
      textPaint.setTextAlign(Paint.Align.LEFT);
    }
  }

  private void fillRound(Canvas c, RectF r, float rad, int color, float strokeW, int strokeColor) {
    paint.setPathEffect(null);
    paint.setShader(null);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(color);
    c.drawRoundRect(r, rad, rad, paint);
    if (strokeW > 0 && Color.alpha(strokeColor) > 0) {
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeWidth(strokeW);
      paint.setColor(strokeColor);
      c.drawRoundRect(r, rad, rad, paint);
      paint.setStyle(Paint.Style.FILL);
    }
  }
}
