package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.widget.TextView;

/**
 * 自适应缩字号的单行 TextView：在 onMeasure 内按当前 widthMeasureSpec 的可用宽度计算字号，
 * 再用同一字号调用 super.onMeasure 得到匹配的行高与测量宽度。
 * 不依赖外部 OnLayoutChangeListener，横竖屏切换的多次中间测量每次都会从基准字号重算，
 * 不会出现字号被压小后卡住不恢复、或行高与字号不一致导致上下裁切的问题。
 */
public class AutoFitTextView extends TextView {
  private final float maxTextSizePx;
  private final float minTextSizePx;
  private final float stepTextSizePx;

  public AutoFitTextView(Context context) {
    this(context, null);
  }

  public AutoFitTextView(Context context, AttributeSet attrs) {
    this(context, attrs, android.R.attr.textViewStyle);
  }

  public AutoFitTextView(Context context, AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);
    float density = getResources().getDisplayMetrics().scaledDensity;
    this.maxTextSizePx = getTextSize();
    this.minTextSizePx = 6f * density;
    this.stepTextSizePx = 0.25f * density;
    setSingleLine(true);
    setEllipsize(null);
  }

  @Override
  public void setEllipsize(TextUtils.TruncateAt where) {
    super.setEllipsize(null); // 始终禁止省略号截断
  }

  @Override
  protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    int mode = MeasureSpec.getMode(widthMeasureSpec);
    if (mode == MeasureSpec.EXACTLY || mode == MeasureSpec.AT_MOST) {
      int avail = MeasureSpec.getSize(widthMeasureSpec) - getTotalPaddingLeft() - getTotalPaddingRight();
      if (avail > 0) {
        float fitPx = findFitSizePx(avail);
        if (Math.abs(getTextSize() - fitPx) > 0.1f) {
          super.setTextSize(TypedValue.COMPLEX_UNIT_PX, fitPx);
        }
      }
    }
    super.onMeasure(widthMeasureSpec, heightMeasureSpec);
  }

  private float findFitSizePx(int availPx) {
    CharSequence cs = getText();
    String text = cs != null ? cs.toString() : "";
    if (text.isEmpty()) return maxTextSizePx;
    TextPaint p = new TextPaint(getPaint());

    int steps = Math.max(0, Math.round((maxTextSizePx - minTextSizePx) / stepTextSizePx));
    p.setTextSize(maxTextSizePx);
    if (p.measureText(text) <= availPx - 2f) return maxTextSizePx;

    // 二分查找能放下的最大步进档位（步进越小字号越大，fits 随档位单调不增）
    int lo = 0, hi = steps;
    while (lo < hi) {
      int mid = (lo + hi) / 2;
      p.setTextSize(maxTextSizePx - mid * stepTextSizePx);
      if (p.measureText(text) <= availPx - 2f) hi = mid;
      else lo = mid + 1;
    }
    return Math.max(minTextSizePx, maxTextSizePx - lo * stepTextSizePx);
  }
}
