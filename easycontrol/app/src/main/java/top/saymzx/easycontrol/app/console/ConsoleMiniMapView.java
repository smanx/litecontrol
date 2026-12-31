package top.saymzx.easycontrol.app.console;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** 三态落位缩略图：蓝=选中保留半格，橙=将要加入，灰=未选中（可点击切换目标）。始终按画布宽高比等比居中绘制。 */
public class ConsoleMiniMapView extends View {
  public static final int STATE_SEL = 0;
  public static final int STATE_NEW = 1;
  public static final int STATE_OTHER = 2;

  public static final class Cell {
    public int x, y, w, h; // 相对画布像素
    public String label; // 仅用于图标未加载时的首字兜底，不再绘制完整名称
    public Bitmap icon;
    public boolean plus;
    public int state;
    public String uid;
  }

  public interface OnCellClickListener {
    void onOtherClick(String uid);
  }

  private int srcW = 1, srcH = 1;
  private final List<Cell> cells = new ArrayList<>();
  private OnCellClickListener listener;
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint tileBg = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final Paint plusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF();
  private final RectF contentRect = new RectF();
  private final RectF tileRect = new RectF();
  private final RectF iconRect = new RectF();
  private final Path clip = new Path();
  private final float density;

  public ConsoleMiniMapView(Context c) {
    super(c);
    density = c.getResources().getDisplayMetrics().density;
    setBackgroundColor(Color.TRANSPARENT);
    background.setStyle(Paint.Style.FILL);
    background.setColor(0xFF0F172A);
    stroke.setStyle(Paint.Style.STROKE);
    text.setTextAlign(Paint.Align.CENTER);
    text.setFakeBoldText(true);
    text.setColor(0xFF0F172A);
    tileBg.setStyle(Paint.Style.FILL);
    tileBg.setColor(0xF2FFFFFF);
    iconPaint.setFilterBitmap(true);
    iconPaint.setDither(true);
    plusPaint.setStyle(Paint.Style.STROKE);
    plusPaint.setStrokeCap(Paint.Cap.ROUND);
    plusPaint.setColor(0xF2FFFFFF);
  }

  public void setListener(OnCellClickListener l) {
    listener = l;
  }

  public void setData(int srcW, int srcH, List<Cell> cells) {
    this.srcW = Math.max(1, srcW);
    this.srcH = Math.max(1, srcH);
    this.cells.clear();
    if (cells != null) this.cells.addAll(cells);
    invalidate();
  }

  private float padX() { return getWidth() * 0.02f; }
  private float padY() { return getHeight() * 0.04f; }

  /** 计算当前 View 内实际可绘制的等比画布区域（居中，保持 srcW:srcH）。 */
  private void computeContentRect() {
    float availW = Math.max(1f, getWidth() - padX() * 2f);
    float availH = Math.max(1f, getHeight() - padY() * 2f);
    float scale = Math.min(availW / srcW, availH / srcH);
    float cw = srcW * scale;
    float ch = srcH * scale;
    float left = (getWidth() - cw) * 0.5f;
    float top = (getHeight() - ch) * 0.5f;
    contentRect.set(left, top, left + cw, top + ch);
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    computeContentRect();
    if (contentRect.width() < 1f || contentRect.height() < 1f) return;
    float radius = Math.min(14f * density * 0.5f, Math.min(contentRect.width(), contentRect.height()) * 0.08f);
    canvas.drawRoundRect(contentRect, radius, radius, background);
    if (cells.isEmpty()) return;
    float sx = contentRect.width() / srcW;
    float sy = contentRect.height() / srcH;
    for (Cell c : cells) {
      rect.set(contentRect.left + c.x * sx, contentRect.top + c.y * sy,
        contentRect.left + (c.x + c.w) * sx, contentRect.top + (c.y + c.h) * sy);
      rect.inset(1.5f, 1.5f);
      if (rect.width() <= 0 || rect.height() <= 0) continue;
      switch (c.state) {
        case STATE_SEL:
          fill.setColor(0xC62563EB);
          stroke.setColor(0xFF60A5FA);
          stroke.setStrokeWidth(2.5f);
          break;
        case STATE_NEW:
          fill.setColor(0xCCF59E0B);
          stroke.setColor(0xFFFDE68A);
          stroke.setStrokeWidth(2.5f);
          break;
        default:
          fill.setColor(0xFF334155);
          stroke.setColor(0xFF64748B);
          stroke.setStrokeWidth(1.5f);
          break;
      }
      canvas.drawRoundRect(rect, 6f, 6f, fill);
      canvas.drawRoundRect(rect, 6f, 6f, stroke);
      // 每个窗格正中显示应用图标（不再绘制应用名称）
      float maxTile = Math.min(rect.width(), rect.height()) * 0.64f;
      float tileSize = Math.min(maxTile, 42f * density);
      if (tileSize < 8f * density) continue;
      float cx = rect.centerX(), cy = rect.centerY();
      tileRect.set(cx - tileSize * 0.5f, cy - tileSize * 0.5f, cx + tileSize * 0.5f, cy + tileSize * 0.5f);
      float tr = tileSize * 0.24f;
      if (c.icon != null && !c.icon.isRecycled()) {
        canvas.drawRoundRect(tileRect, tr, tr, tileBg);
        clip.reset();
        clip.addRoundRect(tileRect, tr, tr, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);
        float pad = tileSize * 0.06f;
        iconRect.set(tileRect.left + pad, tileRect.top + pad, tileRect.right - pad, tileRect.bottom - pad);
        canvas.drawBitmap(c.icon, null, iconRect, iconPaint);
        canvas.restore();
      } else if (c.plus) {
        fill.setColor(0x33FFFFFF);
        canvas.drawCircle(cx, cy, tileSize * 0.40f, fill);
        plusPaint.setStrokeWidth(Math.max(2f * density, tileSize * 0.085f));
        float arm = tileSize * 0.18f;
        canvas.drawLine(cx - arm, cy, cx + arm, cy, plusPaint);
        canvas.drawLine(cx, cy - arm, cx, cy + arm, plusPaint);
      } else {
        // 图标尚未取到时的首字图标兜底（仍居中显示为图标，不显示完整名称）
        canvas.drawRoundRect(tileRect, tr, tr, tileBg);
        String letter = firstLetter(c.label);
        text.setTextSize(tileSize * 0.54f);
        Paint.FontMetrics fm = text.getFontMetrics();
        canvas.drawText(letter, cx, cy - (fm.ascent + fm.descent) * 0.5f, text);
      }
    }
  }

  private static String firstLetter(String s) {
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

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
      computeContentRect();
      if (!contentRect.contains(e.getX(), e.getY())) return true;
      float sx = contentRect.width() / srcW;
      float sy = contentRect.height() / srcH;
      float px = (e.getX() - contentRect.left) / sx;
      float py = (e.getY() - contentRect.top) / sy;
      for (int i = cells.size() - 1; i >= 0; i--) {
        Cell c = cells.get(i);
        if (c.state == STATE_OTHER && c.uid != null
          && px >= c.x && px <= c.x + c.w && py >= c.y && py <= c.y + c.h) {
          if (listener != null) listener.onOtherClick(c.uid);
          return true;
        }
      }
    }
    return true;
  }
}
