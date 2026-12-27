package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.view.LayoutInflater;
import android.widget.LinearLayout;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.databinding.UiActionRowBinding;

/** 底部抽屉内的菜单行、单选行构建工具。 */
public final class UiMenuRows {
  private UiMenuRows() {}

  public static LinearLayout container(Context context) {
    LinearLayout linear = new LinearLayout(context);
    linear.setOrientation(LinearLayout.VERTICAL);
    return linear;
  }

  public static void addAction(LinearLayout parent, int iconRes, boolean softIconBg,
                               String title, String detail, boolean danger,
                               boolean showArrow, Runnable action) {
    Context context = parent.getContext();
    UiActionRowBinding b = UiActionRowBinding.inflate(LayoutInflater.from(context), parent, false);
    b.getRoot().setBackground(UiTheme.ripple(UiTheme.surface(context), UiTheme.dp(context, 12f),
      UiTheme.color(context, R.color.ui_ripple_neutral)));
    b.check.setVisibility(android.view.View.GONE);
    b.trailingSwitch.setVisibility(android.view.View.GONE);
    b.arrow.setVisibility(showArrow ? android.view.View.VISIBLE : android.view.View.GONE);
    b.arrow.setColorFilter(UiTheme.textSecondary(context));

    if (iconRes == 0) {
      b.iconBox.setVisibility(android.view.View.GONE);
    } else {
      b.iconBox.setVisibility(android.view.View.VISIBLE);
      b.icon.setImageResource(iconRes);
      int fg = danger ? UiTheme.error(context) : UiTheme.text(context);
      b.icon.setColorFilter(fg);
      if (softIconBg) {
        int bg = danger ? 0x1AE5484D : UiTheme.primarySoft(context);
        b.iconBox.setBackground(UiTheme.round(bg, UiTheme.dp(context, 10f)));
        if (!danger) b.icon.setColorFilter(UiTheme.primary(context));
      } else {
        b.iconBox.setBackground(null);
      }
    }
    b.title.setText(title);
    b.title.setTextColor(danger ? UiTheme.error(context) : UiTheme.text(context));
    if (detail == null || detail.length() == 0) b.detail.setVisibility(android.view.View.GONE);
    else { b.detail.setText(detail); b.detail.setVisibility(android.view.View.VISIBLE); }
    b.getRoot().setOnClickListener(v -> { if (action != null) action.run(); });
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    lp.setMargins(0, UiTheme.dp(context, 2f), 0, UiTheme.dp(context, 2f));
    b.getRoot().setLayoutParams(lp);
    parent.addView(b.getRoot());
  }

  public static void addChoice(LinearLayout parent, String title, String detail,
                               boolean selected, Runnable action) {
    Context context = parent.getContext();
    UiActionRowBinding b = UiActionRowBinding.inflate(LayoutInflater.from(context), parent, false);
    b.getRoot().setBackground(UiTheme.ripple(selected ? UiTheme.primarySoft(context) : UiTheme.surface(context),
      UiTheme.dp(context, 12f), UiTheme.color(context, R.color.ui_ripple_neutral)));
    b.iconBox.setVisibility(android.view.View.GONE);
    b.arrow.setVisibility(android.view.View.GONE);
    b.trailingSwitch.setVisibility(android.view.View.GONE);
    b.check.setVisibility(selected ? android.view.View.VISIBLE : android.view.View.GONE);
    b.check.setColorFilter(UiTheme.primary(context));
    b.title.setText(title);
    b.title.setTextColor(selected ? UiTheme.primary(context) : UiTheme.text(context));
    b.title.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    if (detail == null || detail.length() == 0) b.detail.setVisibility(android.view.View.GONE);
    else { b.detail.setText(detail); b.detail.setVisibility(android.view.View.VISIBLE); }
    b.getRoot().setOnClickListener(v -> { if (action != null) action.run(); });
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    lp.setMargins(0, UiTheme.dp(context, 2f), 0, UiTheme.dp(context, 2f));
    b.getRoot().setLayoutParams(lp);
    parent.addView(b.getRoot());
  }
}
