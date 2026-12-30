package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.view.ViewGroup;
import android.widget.ScrollView;

/** 轻量屏幕断点与响应式尺寸计算：兼容竖屏手机、手机横屏与平板/大折叠宽屏。 */
public final class UiScreen {
  private UiScreen() {}

  public static boolean isLandscape(Context context) {
    return context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
  }

  public static float screenWidthDp(Context context) {
    DisplayMetrics dm = context.getResources().getDisplayMetrics();
    return dm.widthPixels / dm.density;
  }

  /** 递归遍历容器里的 SettingInputRow，统一切换横/竖排紧凑模式。 */
  public static void applyInputRowsOrientation(ViewGroup group, boolean landscapeCompact) {
    if (group == null) return;
    for (int i = 0; i < group.getChildCount(); i++) {
      android.view.View child = group.getChildAt(i);
      if (child instanceof SettingInputRow) {
        ((SettingInputRow) child).setLandscapeCompact(landscapeCompact);
      } else if (child instanceof ViewGroup) {
        applyInputRowsOrientation((ViewGroup) child, landscapeCompact);
      }
    }
  }

  /** ScrollView 直接子容器的限宽居中调整（宽屏居中避免超宽面条行；targetWidthPx < 0 恢复 MATCH_PARENT）。 */
  public static void applyScrollChildWidth(ScrollView scrollView, ViewGroup innerContainer, int targetWidthPx) {
    if (innerContainer == null) return;
    android.widget.ScrollView.LayoutParams lp = new android.widget.ScrollView.LayoutParams(
      targetWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.gravity = targetWidthPx > 0 ? android.view.Gravity.CENTER_HORIZONTAL : android.view.Gravity.TOP;
    innerContainer.setLayoutParams(lp);
    if (scrollView != null) scrollView.requestLayout();
  }

}
