package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.MyInterface;

/** 自研分段选择控件（无 Material 依赖），支持静默设置选中项。 */
public class UiSegmentedControl extends LinearLayout {
  private final List<TextView> segments = new ArrayList<>();
  private int selectedIndex = 0;
  private MyInterface.MyFunctionInt onSelectedListener;

  public UiSegmentedControl(Context context) {
    super(context);
    setOrientation(HORIZONTAL);
    setPadding(UiTheme.dp(context, 3f), UiTheme.dp(context, 3f),
      UiTheme.dp(context, 3f), UiTheme.dp(context, 3f));
    setBackground(UiTheme.round(UiTheme.surfaceSubtle(context), UiTheme.dp(context, 999f)));
  }

  public UiSegmentedControl setSegments(String[] labels) {
    removeAllViews();
    segments.clear();
    for (int i = 0; i < labels.length; i++) {
      final int index = i;
      TextView tv = new TextView(getContext());
      tv.setText(labels[i]);
      tv.setTextSize(14f);
      tv.setGravity(Gravity.CENTER);
      tv.setSingleLine(true);
      LayoutParams lp = new LayoutParams(0, UiTheme.dp(getContext(), 44f), 1f);
      int gap = UiTheme.dp(getContext(), 2f);
      lp.setMargins(gap, 0, gap, 0);
      tv.setLayoutParams(lp);
      tv.setOnClickListener(v -> select(index, true));
      segments.add(tv);
      addView(tv);
    }
    render();
    return this;
  }

  public void setOnSelectedListener(MyInterface.MyFunctionInt listener) {
    this.onSelectedListener = listener;
  }

  public int getSelectedIndex() { return selectedIndex; }

  public void select(int index, boolean notify) {
    if (index < 0 || index >= segments.size()) return;
    selectedIndex = index;
    render();
    if (notify && onSelectedListener != null) onSelectedListener.run(index);
  }

  public void setSelectedSilent(int index) { select(index, false); }

  private void render() {
    Context context = getContext();
    for (int i = 0; i < segments.size(); i++) {
      TextView tv = segments.get(i);
      boolean sel = i == selectedIndex;
      if (sel) {
        tv.setBackground(UiTheme.rippleStroke(UiTheme.surface(context), UiTheme.dp(context, 999f),
          UiTheme.glassBorder(context), UiTheme.strokePx(context, 1f), UiTheme.color(context, R.color.ui_ripple_neutral)));
        tv.setTextColor(UiTheme.primary(context));
        tv.setTypeface(Typeface.DEFAULT_BOLD);
      } else {
        tv.setBackground(UiTheme.ripple(android.graphics.Color.TRANSPARENT, UiTheme.dp(context, 999f),
          UiTheme.color(context, R.color.ui_ripple_neutral)));
        tv.setTextColor(UiTheme.textSecondary(context));
        tv.setTypeface(Typeface.DEFAULT);
      }
    }
  }
}
