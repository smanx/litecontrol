package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.view.View;
import android.widget.LinearLayout;

import top.saymzx.easycontrol.app.R;

/** 白色圆角分组卡片，addRow 自动补分割线，裁剪子视图涟漪。 */
public class UiCardGroup extends LinearLayout {
  private boolean showDividers = true;

  public UiCardGroup(Context context) {
    super(context);
    setOrientation(VERTICAL);
    setBackground(UiTheme.roundStroke(UiTheme.surface(context), UiTheme.dp(context, 18f),
      UiTheme.divider(context), UiTheme.strokePx(context, 1f)));
    setClipToOutline(true);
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
