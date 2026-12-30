package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.widget.CompoundButton;
import android.widget.LinearLayout;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.databinding.UiSwitchRowBinding;
import top.saymzx.easycontrol.app.entity.MyInterface;

/** 统一开关配置行：点击整行切换，避免开关自身点击与行点击双触发。 */
public class SettingSwitchRow extends LinearLayout {
  private final UiSwitchRowBinding b;
  private MyInterface.MyFunctionBoolean listener;
  private CompoundButton.OnCheckedChangeListener checkedListener;

  public SettingSwitchRow(Context context) {
    super(context);
    b = UiSwitchRowBinding.inflate(LayoutInflater.from(context), this, true);
    setBackground(UiTheme.ripple(android.graphics.Color.TRANSPARENT, UiTheme.dp(context, 4f),
      UiTheme.color(context, R.color.ui_ripple_neutral)));
    UiTheme.styleSwitch(b.switchView);
    // 行内 Switch 共用同一 XML id（switch_view），禁止系统按 id 做自动状态恢复，
    // 否则 recreate()/旋转后会把其他开关的勾选态回灌进来并触发监听器写脏设置。
    b.switchView.setSaveEnabled(false);
    b.switchView.setSaveFromParentEnabled(false);
  }

  public SettingSwitchRow setTitle(CharSequence text) { b.title.setText(text); return this; }
  public SettingSwitchRow setDetail(CharSequence text) {
    if (text == null || text.length() == 0) b.detail.setVisibility(GONE);
    else { b.detail.setText(text); b.detail.setVisibility(VISIBLE); }
    return this;
  }

  public SettingSwitchRow init(boolean checked, MyInterface.MyFunctionBoolean listener) {
    this.listener = listener;
    b.switchView.setOnCheckedChangeListener(null);
    b.switchView.setChecked(checked);
    UiTheme.styleSwitch(b.switchView);
    checkedListener = (buttonView, isChecked) -> {
      if (SettingSwitchRow.this.listener != null) SettingSwitchRow.this.listener.run(isChecked);
    };
    b.switchView.setOnCheckedChangeListener(checkedListener);
    setOnClickListener(v -> {
      if (isEnabledState()) b.switchView.toggle();
    });
    return this;
  }

  public SettingSwitchRow setOnRowToggleListener(MyInterface.MyFunctionBoolean listener) {
    this.listener = listener;
    return this;
  }

  private boolean isEnabledState() { return rowEnabled; }

  private boolean rowEnabled = true;

  public SettingSwitchRow setRowEnabled(boolean enabled) {
    rowEnabled = enabled;
    setAlpha(enabled ? 1f : 0.42f);
    return this;
  }

  public SettingSwitchRow setCheckedSilent(boolean checked) {
    b.switchView.setOnCheckedChangeListener(null);
    b.switchView.setChecked(checked);
    UiTheme.styleSwitch(b.switchView);
    if (checkedListener != null) b.switchView.setOnCheckedChangeListener(checkedListener);
    return this;
  }

  public boolean isChecked() { return b.switchView.isChecked(); }
}
