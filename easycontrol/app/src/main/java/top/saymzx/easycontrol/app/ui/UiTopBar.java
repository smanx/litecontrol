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

  public UiTopBar(Context context) {
    super(context);
    setOrientation(HORIZONTAL);
    b = UiTopBarBinding.inflate(LayoutInflater.from(context), this, true);
    b.backButton.setBackground(UiTheme.rippleBorderless(UiTheme.color(context, R.color.ui_ripple_neutral)));
    b.backButton.setColorFilter(UiTheme.text(context));
    b.title.setTextColor(UiTheme.text(context));
    b.subtitle.setTextColor(UiTheme.textSecondary(context));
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
    iv.setPadding(UiTheme.dp(getContext(), 13f), UiTheme.dp(getContext(), 13f),
      UiTheme.dp(getContext(), 13f), UiTheme.dp(getContext(), 13f));
    LayoutParams lp = new LayoutParams(UiTheme.dp(getContext(), 48f), UiTheme.dp(getContext(), 48f));
    iv.setLayoutParams(lp);
    iv.setBackground(UiTheme.rippleBorderless(UiTheme.color(getContext(), R.color.ui_ripple_neutral)));
    if (contentDesc != null) iv.setContentDescription(contentDesc);
    iv.setOnClickListener(listener);
    b.actions.addView(iv);
    return iv;
  }
}
