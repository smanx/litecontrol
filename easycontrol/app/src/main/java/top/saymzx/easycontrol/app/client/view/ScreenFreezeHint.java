package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import top.saymzx.easycontrol.app.helper.PublicTools;

/**
 * 投屏状态轻提示小圆点（顶部居中）：
 * - 非点击、非焦点 View：不拦截触控，不遮挡画面内容。
 * - 黄点：画面超过 3.5s 未更新（不一定代表失去控制）；红点：高置信判定被控非 Awake 持续导致注入控制被丢弃。
 */
public class ScreenFreezeHint extends View {
  private static final int MODE_HIDDEN = 0;
  private static final int MODE_YELLOW = 1;
  private static final int MODE_RED = 2;

  private final View targetView;
  private int currentMode = -1;

  public ScreenFreezeHint(Context context, View targetView) {
    super(context);
    this.targetView = targetView;
    setClickable(false);
    setFocusable(false);
    int size = PublicTools.dp2px(8f);
    setLayoutParams(new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START));
    setVisibility(GONE);
    targetView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
      updatePosition());
  }

  private int dp(float v) {
    return PublicTools.dp2px(v);
  }

  /** red=true 显示红点（远端失控），yellow=true 显示黄点（画面未更新），均 false 隐藏。 */
  public void showDot(boolean red, boolean yellow) {
    int mode = red ? MODE_RED : (yellow ? MODE_YELLOW : MODE_HIDDEN);
    if (mode == MODE_HIDDEN) {
      currentMode = MODE_HIDDEN;
      if (getVisibility() != GONE) setVisibility(GONE);
      return;
    }
    if (mode != currentMode) {
      GradientDrawable bg = new GradientDrawable();
      bg.setShape(GradientDrawable.OVAL);
      bg.setColor(mode == MODE_RED ? 0xFFEF4444 : 0xFFFBBF24);
      bg.setStroke(Math.max(1, dp(1)), 0xD9FFFFFF);
      bg.setSize(dp(8), dp(8));
      setBackground(bg);
      currentMode = mode;
    }
    if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
    updatePosition();
  }

  public void updatePosition() {
    if (getParent() == null || targetView == null || targetView.getWidth() <= 0 || targetView.getHeight() <= 0) return;
    int[] rootLoc = new int[2];
    int[] svLoc = new int[2];
    View p = (View) getParent();
    p.getLocationInWindow(rootLoc);
    targetView.getLocationInWindow(svLoc);
    int svLeft = svLoc[0] - rootLoc[0];
    int svTop = svLoc[1] - rootLoc[1];
    int svW = targetView.getWidth();
    int w = getLayoutParams().width > 0 ? getLayoutParams().width : dp(8);
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
    int left = svLeft + Math.max(0, (svW - w) / 2);
    // 顶部间距与圆点直径一致（顶边距画面顶部正好一个直径 8dp）
    int top = svTop + (getLayoutParams().height > 0 ? getLayoutParams().height : dp(8));
    if (lp.leftMargin != left || lp.topMargin != top) {
      lp.leftMargin = left;
      lp.topMargin = top;
      setLayoutParams(lp);
    }
  }
}
