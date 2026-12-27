package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;

import top.saymzx.easycontrol.app.databinding.UiSectionHeaderBinding;

/** 区块工具：向纵向页面容器添加「标题 + 卡片分组」。 */
public final class UiSections {
  private UiSections() {}

  public static UiSectionHeader header(Context context, CharSequence title, int iconRes) {
    UiSectionHeader h = new UiSectionHeader(context);
    h.setTitle(title);
    if (iconRes != 0) h.setIcon(iconRes);
    return h;
  }

  public static UiSectionHeader addSection(LinearLayout parent, UiCardGroup card,
                                           int iconRes, CharSequence title) {
    Context context = parent.getContext();
    UiSectionHeader h = header(context, title, iconRes);
    LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
      LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    hp.topMargin = UiTheme.dp(context, 16f);
    hp.bottomMargin = UiTheme.dp(context, 6f);
    h.setLayoutParams(hp);
    parent.addView(h);

    LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
      LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    cp.bottomMargin = UiTheme.dp(context, 4f);
    card.setLayoutParams(cp);
    parent.addView(card);
    return h;
  }

  /** 标准分组标题栏 View。 */
  public static class UiSectionHeader extends LinearLayout {
    private final UiSectionHeaderBinding b;

    public UiSectionHeader(Context context) {
      super(context);
      b = UiSectionHeaderBinding.inflate(LayoutInflater.from(context), this, true);
      b.headerTitle.setTextColor(UiTheme.textSecondary(context));
      b.headerIcon.setColorFilter(UiTheme.textSecondary(context));
    }

    public void setTitle(CharSequence title) { b.headerTitle.setText(title); }
    public CharSequence getTitleText() { return b.headerTitle.getText(); }
    public void setIcon(int iconRes) {
      b.headerIcon.setVisibility(VISIBLE);
      b.headerIcon.setImageResource(iconRes);
    }
    public void setAction(CharSequence text, OnClickListener listener) {
      if (text == null || text.length() == 0) b.headerAction.setVisibility(GONE);
      else {
        b.headerAction.setVisibility(VISIBLE);
        b.headerAction.setText(text);
        b.headerAction.setOnClickListener(listener);
      }
    }
  }
}
