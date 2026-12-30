package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ScrollView;

/** 限制最大高度的 ScrollView，避免底部抽屉中的长表单超出屏幕。 */
public class MaxHeightScrollView extends ScrollView {
  private int maxHeightPx = 0;

  public MaxHeightScrollView(Context context) {
    super(context);
    setVerticalFadingEdgeEnabled(false); // 菜单滚动时不做顶部/底部渐隐，避免首行按钮边框顶部被淡化截掉
  }
  public MaxHeightScrollView(Context context, AttributeSet attrs) {
    super(context, attrs);
    setVerticalFadingEdgeEnabled(false);
  }

  public void setMaxHeightPx(int maxHeightPx) {
    if (this.maxHeightPx == maxHeightPx) return;
    this.maxHeightPx = maxHeightPx;
    requestLayout();
  }

  public int getMaxHeightPxInternal() {
    return maxHeightPx;
  }

  @Override
  protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    if (maxHeightPx > 0) {
      heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST);
    }
    super.onMeasure(widthMeasureSpec, heightMeasureSpec);
  }
}
