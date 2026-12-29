package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 投屏画面停滞轻提示浮标：
 * - 非点击、非焦点 View：不拦截任何触控，手指点下去仍直接落到下方 SurfaceView。
 * - 仅贴附在 SmallView / FullActivity 根 FrameLayout 内，跟随 SurfaceView 位置居中显示在画面上方 1/5 处。
 */
public class ScreenFreezeHint extends FrameLayout {
  private final View targetView;
  private final LinearLayout card;
  private final TextView titleView;
  private final TextView subView;

  public ScreenFreezeHint(Context context, View targetView) {
    super(context);
    this.targetView = targetView;
    setClickable(false);
    setFocusable(false);

    card = new LinearLayout(context);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setGravity(Gravity.CENTER_HORIZONTAL);
    card.setPadding(dp(14), dp(9), dp(14), dp(9));
    card.setClickable(false);
    card.setFocusable(false);
    card.setBackground(UiTheme.roundStroke(0xDE171B24, dp(16), 0x5560A5FA, Math.max(1, dp(1))));

    LinearLayout titleRow = new LinearLayout(context);
    titleRow.setOrientation(LinearLayout.HORIZONTAL);
    titleRow.setGravity(Gravity.CENTER_VERTICAL);

    View dot = new View(context);
    GradientDrawable dotBg = new GradientDrawable();
    dotBg.setShape(GradientDrawable.OVAL);
    dotBg.setColor(0xFF60A5FA);
    dotBg.setSize(dp(7), dp(7));
    dot.setBackground(dotBg);
    LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(7), dp(7));
    dotLp.setMarginEnd(dp(7));
    titleRow.addView(dot, dotLp);

    titleView = new TextView(context);
    titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
    titleView.setTypeface(Typeface.DEFAULT_BOLD);
    titleView.setTextColor(0xFFF8FAFC);
    titleView.setSingleLine(true);
    titleView.setText(R.string.ui_freeze_stall_title);
    titleRow.addView(titleView);

    subView = new TextView(context);
    subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
    subView.setTextColor(0xFFC7D2E0);
    subView.setSingleLine(true);
    subView.setText(R.string.ui_freeze_stall_sub);
    LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    subLp.topMargin = dp(3);
    subView.setLayoutParams(subLp);

    card.addView(titleRow, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    card.addView(subView);
    addView(card, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));
    setVisibility(GONE);

    targetView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
      updatePosition());
  }

  private int dp(float v) {
    return PublicTools.dp2px(v);
  }

  public void showAlert(boolean show) {
    int target = show ? VISIBLE : GONE;
    if (getVisibility() != target) setVisibility(target);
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
    int svH = targetView.getHeight();
    measure(
      MeasureSpec.makeMeasureSpec(Math.max(dp(120), p.getWidth()), MeasureSpec.AT_MOST),
      MeasureSpec.makeMeasureSpec(p.getHeight(), MeasureSpec.AT_MOST));
    int w = getMeasuredWidth();
    int h = getMeasuredHeight();
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
    int left = svLeft + Math.max(0, (svW - w) / 2);
    int top = svTop + (int) (svH * 0.2f);
    top = Math.min(top, Math.max(svTop, svTop + svH - h - dp(8)));
    if (lp.leftMargin != left || lp.topMargin != top) {
      lp.leftMargin = left;
      lp.topMargin = top;
      setLayoutParams(lp);
    }
  }
}
