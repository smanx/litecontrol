package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import top.saymzx.easycontrol.app.databinding.UiInputRowBinding;

/** 文本/数值输入配置行，支持后缀、辅助说明、错误提示。 */
public class SettingInputRow extends LinearLayout {
  private final UiInputRowBinding b;

  public SettingInputRow(Context context) {
    super(context);
    b = UiInputRowBinding.inflate(LayoutInflater.from(context), this, true);
    b.inputContainer.setBackground(UiTheme.round(UiTheme.surfaceSubtle(context),
      UiTheme.dp(context, 10f)));
    // 用户继续输入时先清除旧错误提示（外部校验监听在构造之后注册，仍会覆盖此结果）
    b.input.addTextChangedListener(new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      @Override public void afterTextChanged(android.text.Editable s) {}
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
        if (b.error.getVisibility() == VISIBLE) setError(null);
      }
    });
  }

  public SettingInputRow setTitle(CharSequence text) { b.title.setText(text); return this; }

  public SettingInputRow setHint(CharSequence hint) { b.input.setHint(hint); return this; }

  public SettingInputRow setText(CharSequence text) { b.input.setText(text); return this; }
  public String getText() { return b.input.getText() == null ? "" : b.input.getText().toString(); }

  public SettingInputRow setSuffix(CharSequence suffix) {
    if (suffix == null || suffix.length() == 0) b.suffix.setVisibility(GONE);
    else { b.suffix.setText(suffix); b.suffix.setVisibility(VISIBLE); }
    return this;
  }

  public SettingInputRow setHelper(CharSequence helper) {
    if (helper == null || helper.length() == 0) b.helper.setVisibility(GONE);
    else { b.helper.setText(helper); b.helper.setVisibility(VISIBLE); }
    return this;
  }

  public SettingInputRow setError(CharSequence error) {
    if (error == null || error.length() == 0) {
      b.error.setVisibility(GONE);
      b.inputContainer.setBackground(UiTheme.round(UiTheme.surfaceSubtle(getContext()),
        UiTheme.dp(getContext(), 10f)));
    } else {
      b.error.setText(error);
      b.error.setVisibility(VISIBLE);
      b.inputContainer.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(getContext()),
        UiTheme.dp(getContext(), 10f), UiTheme.error(getContext()), UiTheme.strokePx(getContext(), 1f)));
    }
    return this;
  }

  public SettingInputRow numeric(boolean decimal) {
    b.input.setInputType(decimal ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
      : InputType.TYPE_CLASS_NUMBER);
    return this;
  }

  public SettingInputRow inputType(int type) { b.input.setInputType(type); return this; }

  public SettingInputRow alignEnd(boolean end) {
    b.input.setGravity(end ? Gravity.END : Gravity.START);
    ViewGroup.LayoutParams lp = b.input.getLayoutParams();
    b.input.setLayoutParams(lp);
    return this;
  }

  public SettingInputRow addWatcher(TextWatcher watcher) {
    b.input.addTextChangedListener(watcher);
    return this;
  }

  /** 在输入框右侧（后缀之后）追加一个小型软色操作按钮，如「扫描」。 */
  public SettingInputRow setAction(CharSequence text, android.view.View.OnClickListener listener) {
    android.widget.TextView btn = new android.widget.TextView(getContext());
    btn.setText(text);
    btn.setTextSize(13f);
    btn.setSingleLine(true);
    btn.setGravity(Gravity.CENTER);
    int hPad = UiTheme.dp(getContext(), 10f);
    btn.setPadding(hPad, 0, hPad, 0);
    android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(getContext(), 32f));
    lp.setMargins(UiTheme.dp(getContext(), 8f), 0, 0, 0);
    btn.setLayoutParams(lp);
    UiButtons.applyStyle(btn, UiButtons.SOFT);
    btn.setOnClickListener(listener);
    if (actionBtn != null) b.inputContainer.removeView(actionBtn);
    actionBtn = btn;
    b.inputContainer.addView(btn);
    return this;
  }

  private android.widget.TextView actionBtn;

  public android.widget.EditText getInputView() { return b.input; }
}
