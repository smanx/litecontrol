package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.LinearLayout;
import android.widget.TextView;

import top.saymzx.easycontrol.app.R;

/** 可放在任意容器中的统一按钮样式（主色实心、浅底、灰底、危险浅底、文本）。 */
public final class UiButtons {
  public static final int PRIMARY = 0;
  public static final int SOFT = 1;
  public static final int SECONDARY = 2;
  public static final int DANGER = 3;
  public static final int TEXT = 4;

  private UiButtons() {}

  public static TextView create(Context context, CharSequence text, int style, OnClickListener listener) {
    TextView b = new TextView(context);
    b.setText(text);
    b.setTextSize(14f);
    b.setGravity(Gravity.CENTER);
    b.setSingleLine(true);
    b.setPadding(UiTheme.dp(context, 12f), 0, UiTheme.dp(context, 12f), 0);
    applyStyle(b, style);
    b.setOnClickListener(listener);
    return b;
  }

  public static void applyStyle(TextView b, int style) {
    Context context = b.getContext();
    float r = UiTheme.dp(context, 11f);
    switch (style) {
      case PRIMARY:
        b.setBackground(UiTheme.ripple(UiTheme.primary(context), r,
          UiTheme.color(context, R.color.ui_primary_pressed)));
        b.setTextColor(UiTheme.color(context, R.color.ui_on_primary));
        b.setTextSize(14f);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        break;
      case SOFT:
        b.setBackground(UiTheme.ripple(UiTheme.primarySoft(context), r,
          UiTheme.color(context, R.color.ui_primary_pressed)));
        b.setTextColor(UiTheme.primary(context));
        break;
      case DANGER:
        b.setBackground(UiTheme.ripple(0x16E5484D, r, 0x22E5484D));
        b.setTextColor(UiTheme.error(context));
        break;
      case TEXT:
        b.setBackground(UiTheme.rippleBorderless(UiTheme.color(context, R.color.ui_ripple_neutral)));
        b.setTextColor(UiTheme.primary(context));
        break;
      case SECONDARY:
      default:
        b.setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(context), r,
          UiTheme.color(context, R.color.ui_ripple_neutral)));
        b.setTextColor(UiTheme.text(context));
        break;
    }
  }
}
