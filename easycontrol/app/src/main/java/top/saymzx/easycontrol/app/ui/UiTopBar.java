package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.databinding.UiTopBarBinding;

/** 统一顶部栏：返回按钮 + 标题/副标题 + 右侧线性图标动作按钮。 */
public class UiTopBar extends LinearLayout {
  private final UiTopBarBinding b;
  private boolean compact = false;

  public UiTopBar(Context context) {
    super(context);
    setOrientation(HORIZONTAL);
    b = UiTopBarBinding.inflate(LayoutInflater.from(context), this, true);
    b.backButton.setBackground(UiTheme.rippleBorderless(UiTheme.color(context, R.color.ui_ripple_neutral)));
    b.backButton.setColorFilter(UiTheme.text(context));
    b.title.setTextColor(UiTheme.text(context));
    b.subtitle.setTextColor(UiTheme.textSecondary(context));
  }

  /** 横屏紧凑模式：降低顶栏最小高度与按钮尺寸，给主体内容腾出纵向空间。 */
  public void setCompact(boolean compact) {
    this.compact = compact;
    setMinimumHeight(UiTheme.dp(getContext(), compact ? 46f : 58f));
    int btnSize = UiTheme.dp(getContext(), compact ? 40f : 48f);
    android.view.ViewGroup.LayoutParams blp = b.backButton.getLayoutParams();
    if (blp != null) {
      blp.width = btnSize;
      blp.height = btnSize;
      b.backButton.setLayoutParams(blp);
    }
    b.title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, compact ? 18f : 20f);
    b.subtitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, compact ? 11.5f : 13f);
    for (int i = 0; i < b.actions.getChildCount(); i++) {
      android.view.View child = b.actions.getChildAt(i);
      android.view.ViewGroup.LayoutParams lp = child.getLayoutParams();
      if (lp != null) {
        lp.width = btnSize;
        lp.height = btnSize;
        child.setLayoutParams(lp);
      }
    }
    requestLayout();
  }

  public void setBackVisible(boolean visible) {
    b.backButton.setVisibility(visible ? View.VISIBLE : View.GONE);
  }

  public void setOnBackClickListener(OnClickListener listener) {
    b.backButton.setOnClickListener(listener);
  }

  public void setTitle(CharSequence title) { b.title.setText(title); }
  public void setSubtitle(CharSequence subtitle) {
    if (subtitle == null || subtitle.length() == 0) b.subtitle.setVisibility(View.GONE);
    else { b.subtitle.setText(subtitle); b.subtitle.setVisibility(View.VISIBLE); }
  }

  public ImageView addAction(int iconRes, CharSequence contentDesc, OnClickListener listener) {
    ImageView iv = new ImageView(getContext());
    iv.setImageResource(iconRes);
    iv.setColorFilter(UiTheme.text(getContext()));
    int pad = UiTheme.dp(getContext(), compact ? 10f : 13f);
    iv.setPadding(pad, pad, pad, pad);
    int size = UiTheme.dp(getContext(), compact ? 40f : 48f);
    LayoutParams lp = new LayoutParams(size, size);
    iv.setLayoutParams(lp);
    iv.setBackground(UiTheme.rippleBorderless(UiTheme.color(getContext(), R.color.ui_ripple_neutral)));
    if (contentDesc != null) iv.setContentDescription(contentDesc);
    iv.setOnClickListener(listener);
    b.actions.addView(iv);
    return iv;
  }
}
