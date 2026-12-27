package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.ScrollView;

/** 轻量屏幕断点与响应式尺寸计算：兼容竖屏手机、手机横屏与平板/大折叠宽屏。 */
public final class UiScreen {
  private UiScreen() {}

  public static boolean isLandscape(Context context) {
    return context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
  }

  public static int screenWidthPx(Context context) {
    return context.getResources().getDisplayMetrics().widthPixels;
  }

  public static int screenHeightPx(Context context) {
    return context.getResources().getDisplayMetrics().heightPixels;
  }

  public static float screenWidthDp(Context context) {
    DisplayMetrics dm = context.getResources().getDisplayMetrics();
    return dm.widthPixels / dm.density;
  }

  /** 宽屏内容最大宽度（px）：竖屏不限（MATCH_PARENT），手机横屏/平板限制到指定 dp 居中。 */
  public static int contentMaxWidthPx(Context context, float maxDp) {
    return UiTheme.dp(context, maxDp);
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

  /** FrameLayout 内直接子 View 的限宽居中（targetWidthPx < 0 恢复 MATCH_PARENT）。 */
  public static void applyFrameChildWidth(android.view.View child, int targetWidthPx) {
    if (child == null) return;
    ViewGroup.LayoutParams old = child.getLayoutParams();
    int h = (old != null && old.height > 0) ? old.height : ViewGroup.LayoutParams.WRAP_CONTENT;
    android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(targetWidthPx, h);
    lp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
    child.setLayoutParams(lp);
  }

  /** 根 LinearLayout 内直接子容器（如分段 Tab 外框、底部按钮外框）限宽居中。 */
  public static void applyLinearChildWidth(android.view.View child, int targetWidthPx) {
    if (child == null) return;
    ViewGroup.LayoutParams old = child.getLayoutParams();
    int h = (old != null && old.height != 0) ? old.height : ViewGroup.LayoutParams.WRAP_CONTENT;
    android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(targetWidthPx, h);
    lp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
    child.setLayoutParams(lp);
  }

  public static float spToPx(Context context, float sp) {
    return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, context.getResources().getDisplayMetrics());
  }
}
