package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import top.saymzx.easycontrol.app.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Soft UI 单选卡列表（原型 radioCard）：每行圆角卡片 + 左侧圆圈单选点 + 标题/说明，
 * 选中行使用 primary-soft 底色与 primary 描边，界面本身杜绝互斥开关冲突。
 */
public class UiRadioGroup extends LinearLayout {

  public interface OnSelectListener {
    void onSelect(int index);
  }

  private final List<LinearLayout> rowViews = new ArrayList<>();
  private final List<FrameLayout> ringBoxes = new ArrayList<>();
  private final List<View> innerDots = new ArrayList<>();
  private final List<TextView> titleViews = new ArrayList<>();
  private final List<TextView> subViews = new ArrayList<>();
  private int selectedIndex;
  private final OnSelectListener listener;

  public UiRadioGroup(Context context, String[] titles, String[] subs, int selectedIndex, OnSelectListener listener) {
    super(context);
    setOrientation(VERTICAL);
    this.selectedIndex = Math.max(0, selectedIndex);
    this.listener = listener;
    for (int i = 0; i < titles.length; i++) {
      final int idx = i;
      LinearLayout row = new LinearLayout(context);
      row.setOrientation(HORIZONTAL);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setFocusable(false);
      int padV = UiTheme.dp(context, 13f), padH = UiTheme.dp(context, 14f);
      row.setPadding(padH, padV, padH, padV);
      LayoutParams rowLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
      if (i > 0) rowLp.topMargin = UiTheme.dp(context, 8f);
      row.setLayoutParams(rowLp);

      FrameLayout ring = new FrameLayout(context);
      int rs = UiTheme.dp(context, 21f);
      LinearLayout.LayoutParams ringLp = new LinearLayout.LayoutParams(rs, rs);
      ring.setLayoutParams(ringLp);
      View dot = new View(context);
      FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(UiTheme.dp(context, 11f), UiTheme.dp(context, 11f));
      dotLp.gravity = Gravity.CENTER;
      dot.setLayoutParams(dotLp);
      dot.setBackground(UiTheme.circle(UiTheme.primaryText(context)));
      ring.addView(dot);
      row.addView(ring);

      LinearLayout textBox = new LinearLayout(context);
      textBox.setOrientation(VERTICAL);
      LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
      tbLp.setMarginStart(UiTheme.dp(context, 12f));
      textBox.setLayoutParams(tbLp);
      TextView title = new TextView(context);
      title.setText(titles[i]);
      title.setTextSize(14.5f);
      title.setTypeface(Typeface.DEFAULT_BOLD);
      textBox.addView(title);
      TextView sub = new TextView(context);
      if (subs != null && i < subs.length && subs[i] != null && subs[i].length() > 0) {
        sub.setText(subs[i]);
        sub.setTextSize(12f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        subLp.topMargin = UiTheme.dp(context, 3f);
        sub.setLayoutParams(subLp);
        sub.setVisibility(VISIBLE);
      } else {
        sub.setVisibility(GONE);
      }
      textBox.addView(sub);
      row.addView(textBox);

      row.setOnClickListener(v -> setSelectedIndex(idx, true));
      rowViews.add(row);
      ringBoxes.add(ring);
      innerDots.add(dot);
      titleViews.add(title);
      subViews.add(sub);
      addView(row);
    }
    render();
  }

  public void setSelectedIndex(int index, boolean notify) {
    if (index < 0 || index >= rowViews.size()) return;
    this.selectedIndex = index;
    render();
    if (notify && listener != null) listener.onSelect(index);
  }

  public int getSelectedIndex() { return selectedIndex; }

  private void render() {
    Context c = getContext();
    for (int i = 0; i < rowViews.size(); i++) {
      boolean sel = i == selectedIndex;
      LinearLayout row = rowViews.get(i);
      row.setBackground(sel
        ? UiTheme.rippleStroke(UiTheme.primarySoft(c), UiTheme.dp(c, 14f), UiTheme.primaryText(c), UiTheme.strokePx(c, 1.5f), UiTheme.color(c, R.color.ui_ripple))
        : UiTheme.rippleStroke(UiTheme.surface(c), UiTheme.dp(c, 14f), UiTheme.divider(c), UiTheme.strokePx(c, 1f), UiTheme.color(c, R.color.ui_ripple_neutral)));
      GradientDrawable ringBg = new GradientDrawable();
      ringBg.setShape(GradientDrawable.OVAL);
      ringBg.setColor(Color.TRANSPARENT);
      ringBg.setStroke(UiTheme.strokePx(c, 1.6f), sel ? UiTheme.primaryText(c) : UiTheme.color(c, R.color.ui_control_border));
      ringBoxes.get(i).setBackground(ringBg);
      innerDots.get(i).setVisibility(sel ? View.VISIBLE : View.GONE);
      titleViews.get(i).setTextColor(sel ? UiTheme.primaryText(c) : UiTheme.text(c));
      subViews.get(i).setTextColor(UiTheme.textSecondary(c));
    }
  }
}
