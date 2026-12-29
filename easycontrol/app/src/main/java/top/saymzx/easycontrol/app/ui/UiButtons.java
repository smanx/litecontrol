package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View.OnClickListener;
import android.widget.TextView;

import top.saymzx.easycontrol.app.R;

/** Soft UI 统一按钮样式（原型 lc-btn：primary 实心 / soft 主色浅底描边 / secondary 浅灰 / danger 危险浅红 / text 文本）。 */
public final class UiButtons {
  public static final int PRIMARY = 0;
  public static final int SOFT = 1;
  public static final int SECONDARY = 2;
  public static final int DANGER = 3;
  public static final int TEXT = 4;
  /** 设备卡「镜像」高频主按钮：primary-soft 底 + primary 细描边 + primaryText 字 */
  public static final int QUICK_PRIMARY = 5;
  /** 设备卡普通三投快捷按钮：surface-2 底 + 正文色字 */
  public static final int QUICK = 6;

  private UiButtons() {}

  /** 给按钮/磁贴/列表行附加清晰的按下回弹反馈（默认缩放到 0.95，配合可见涟漪色）。 */
  public static void applyPressFeedback(android.view.View v) {
    applyPressFeedback(v, 0.95f);
  }

  public static void applyPressFeedback(android.view.View v, float pressedScale) {
    if (v == null) return;
    v.setClickable(true);
    v.setOnTouchListener(new android.view.View.OnTouchListener() {
      @Override public boolean onTouch(android.view.View view, android.view.MotionEvent event) {
        switch (event.getActionMasked()) {
          case android.view.MotionEvent.ACTION_DOWN:
            view.animate().cancel();
            view.animate().scaleX(pressedScale).scaleY(pressedScale).setDuration(85).start();
            break;
          case android.view.MotionEvent.ACTION_UP:
          case android.view.MotionEvent.ACTION_CANCEL:
            view.animate().cancel();
            view.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
            break;
        }
        // 返回 false 不消费触摸，让 View 自身正常触发 pressed 涟漪与 OnClickListener
        return false;
      }
    });
  }

  public static TextView create(Context context, CharSequence text, int style, OnClickListener listener) {
    TextView b = new TextView(context);
    b.setText(text);
    b.setTextSize(14f);
    b.setGravity(Gravity.CENTER);
    b.setSingleLine(true);
    b.setPadding(UiTheme.dp(context, 13f), 0, UiTheme.dp(context, 13f), 0);
    b.setMinHeight(UiTheme.dp(context, 48f));
    applyStyle(b, style);
    b.setOnClickListener(listener);
    return b;
  }

  /** 仅给容器型按钮设置与 style 对应的背景（文字颜色由内部 TextView 自行设置）。 */
  public static void applyContainerStyle(android.view.View b, int style) {
    Context context = b.getContext();
    applyPressFeedback(b);
    float r = UiTheme.dp(context, 13f);
    switch (style) {
      case QUICK_PRIMARY:
        b.setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(context), r,
          UiTheme.primaryBorder(context), UiTheme.strokePx(context, 1f), UiTheme.color(context, R.color.ui_ripple)));
        break;
      case PRIMARY:
        b.setBackground(UiTheme.ripple(UiTheme.primary(context), UiTheme.dp(context, 14f), UiTheme.color(context, R.color.ui_primary_pressed)));
        break;
      case SOFT:
        b.setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(context), r,
          UiTheme.primaryBorder(context), UiTheme.strokePx(context, 1f), UiTheme.color(context, R.color.ui_ripple)));
        break;
      default:
        b.setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(context), r, UiTheme.color(context, R.color.ui_ripple_neutral)));
        break;
    }
  }

  public static void applyStyle(TextView b, int style) {
    Context context = b.getContext();
    applyPressFeedback(b);
    float r = UiTheme.dp(context, 13f);
    b.setGravity(Gravity.CENTER);
    b.setSingleLine(true);
    b.setMinHeight(UiTheme.dp(context, 48f));
    switch (style) {
      case PRIMARY:
        b.setBackground(UiTheme.ripple(UiTheme.primary(context), UiTheme.dp(context, 14f),
          UiTheme.color(context, R.color.ui_primary_pressed)));
        b.setTextColor(UiTheme.color(context, R.color.ui_on_primary));
        b.setTextSize(14f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        break;
      case SOFT:
        b.setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(context), r,
          UiTheme.primaryBorder(context), UiTheme.strokePx(context, 1f), UiTheme.color(context, R.color.ui_ripple)));
        b.setTextColor(UiTheme.primaryText(context));
        b.setTextSize(13.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        break;
      case QUICK_PRIMARY:
        b.setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(context), r,
          UiTheme.primaryBorder(context), UiTheme.strokePx(context, 1f), UiTheme.color(context, R.color.ui_ripple)));
        b.setTextColor(UiTheme.primaryText(context));
        b.setTextSize(13f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        break;
      case QUICK:
        b.setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(context), r,
          UiTheme.color(context, R.color.ui_ripple_neutral)));
        b.setTextColor(UiTheme.text(context));
        b.setTextSize(13f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        break;
      case DANGER:
        b.setBackground(UiTheme.ripple(UiTheme.errorSoft(context), r, 0x38EF4444));
        b.setTextColor(UiTheme.error(context));
        b.setTextSize(13.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        break;
      case TEXT:
        b.setBackground(UiTheme.rippleBorderless(UiTheme.color(context, R.color.ui_ripple_neutral)));
        b.setTextColor(UiTheme.primaryText(context));
        b.setTextSize(13.5f);
        break;
      case SECONDARY:
      default:
        b.setBackground(UiTheme.rippleStroke(UiTheme.surfaceSubtle(context), r,
          UiTheme.divider(context), UiTheme.strokePx(context, 0.8f), UiTheme.color(context, R.color.ui_ripple_neutral)));
        b.setTextColor(UiTheme.text(context));
        b.setTextSize(13.5f);
        break;
    }
  }
}
