package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.widget.LinearLayout;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.databinding.UiChoiceRowBinding;

/** 单值配置行：右侧显示当前值 + 右箭头，点击通常打开底部抽屉单选。 */
public class SettingChoiceRow extends LinearLayout {
  private final UiChoiceRowBinding b;

  public SettingChoiceRow(Context context) {
    super(context);
    b = UiChoiceRowBinding.inflate(LayoutInflater.from(context), this, true);
    setBackground(UiTheme.ripple(UiTheme.surface(context), UiTheme.dp(context, 12f),
      UiTheme.color(context, R.color.ui_ripple_neutral)));
    b.value.setTextColor(UiTheme.primary(context));
    b.arrow.setColorFilter(UiTheme.textSecondary(context));
  }

  public SettingChoiceRow setTitle(CharSequence text) { b.title.setText(text); return this; }
  public SettingChoiceRow setDetail(CharSequence text) {
    if (text == null || text.length() == 0) b.detail.setVisibility(GONE);
    else { b.detail.setText(text); b.detail.setVisibility(VISIBLE); }
    return this;
  }

  public SettingChoiceRow setValue(CharSequence value) { b.value.setText(value); return this; }

  public SettingChoiceRow setRowEnabled(boolean enabled) {
    setAlpha(enabled ? 1f : 0.42f);
    return this;
  }
}
