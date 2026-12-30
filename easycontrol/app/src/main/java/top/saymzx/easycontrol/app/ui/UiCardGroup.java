package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

/** 液态空间玻璃分组卡片：22dp 大圆角、半透明玻璃底、镜面高光描边、柔和投影，addRow 自动补分割线。 */
public class UiCardGroup extends LinearLayout {
  private boolean showDividers = true;

  public UiCardGroup(Context context) {
    super(context);
    setOrientation(VERTICAL);
    setBackground(UiTheme.roundStroke(UiTheme.surface(context), UiTheme.dp(context, 22f),
      UiTheme.glassBorder(context), UiTheme.strokePx(context, 1f)));
    setClipToOutline(true);
    setElevation(UiTheme.dp(context, 2f));
  }

  public UiCardGroup setShowDividers(boolean show) { this.showDividers = show; return this; }

  public void addRow(View row) {
    if (showDividers && getChildCount() > 0) {
      View divider = new View(getContext());
      divider.setBackgroundColor(UiTheme.divider(getContext()));
      LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, UiTheme.strokePx(getContext(), 0.5f)));
      lp.setMarginStart(UiTheme.dp(getContext(), 16f));
      divider.setLayoutParams(lp);
      addView(divider);
    }
    addView(row);
  }
}
