package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.databinding.UiInputRowBinding;

/** 文本/数值输入配置行，支持后缀、辅助说明、错误提示。 */
public class SettingInputRow extends LinearLayout {
  private final UiInputRowBinding b;
  // XML 根 LinearLayout（非 merge，是 this 的唯一子容器），重排必须作用于它而非外层 this
  private final LinearLayout innerRoot;
  private boolean landscapeCompact = false;
  private LinearLayout compactLeftBox;

  public SettingInputRow(Context context) {
    super(context);
    b = UiInputRowBinding.inflate(LayoutInflater.from(context), this, true);
    innerRoot = (LinearLayout) b.title.getParent();
    b.inputContainer.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(context),
      UiTheme.dp(context, 24f), UiTheme.color(context, R.color.ui_control_border), UiTheme.strokePx(context, 1f)));
    b.input.setOnFocusChangeListener((v, hasFocus) -> refreshInputBorder());
    // 用户继续输入时先清除旧错误提示（外部校验监听在构造之后注册，仍会覆盖此结果）
    b.input.addTextChangedListener(new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      @Override public void afterTextChanged(android.text.Editable s) {}
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
        if (b.error.getVisibility() == VISIBLE) setError(null);
      }
    });
  }

  /**
   * 横屏横排紧凑模式：左侧标题/说明、右侧输入框（行高约 60dp 替代竖排近 100dp），保留 EditText 实例不丢输入内容。
   */
  public void setLandscapeCompact(boolean compact) {
    if (landscapeCompact == compact || innerRoot == null) return;
    int hPad = UiTheme.dp(getContext(), 16f);
    if (compact) {
      innerRoot.removeView(b.title);
      innerRoot.removeView(b.inputContainer);
      innerRoot.removeView(b.helper);
      innerRoot.removeView(b.error);

      compactLeftBox = new LinearLayout(getContext());
      compactLeftBox.setOrientation(VERTICAL);
      compactLeftBox.setGravity(Gravity.CENTER_VERTICAL);
      LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.44f);
      leftLp.rightMargin = UiTheme.dp(getContext(), 12f);
      compactLeftBox.addView(b.title, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      compactLeftBox.addView(b.helper, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      compactLeftBox.addView(b.error, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

      innerRoot.setOrientation(HORIZONTAL);
      innerRoot.setGravity(Gravity.CENTER_VERTICAL);
      innerRoot.setPadding(hPad, UiTheme.dp(getContext(), 8f), hPad, UiTheme.dp(getContext(), 8f));
      innerRoot.addView(compactLeftBox, leftLp);
      LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, UiTheme.dp(getContext(), 40f), 0.56f);
      innerRoot.addView(b.inputContainer, inputLp);
      landscapeCompact = true;
    } else {
      if (compactLeftBox != null) {
        compactLeftBox.removeView(b.title);
        compactLeftBox.removeView(b.helper);
        compactLeftBox.removeView(b.error);
      }
      innerRoot.removeView(compactLeftBox);
      innerRoot.removeView(b.inputContainer);

      innerRoot.setOrientation(VERTICAL);
      innerRoot.setPadding(hPad, UiTheme.dp(getContext(), 12f), hPad, UiTheme.dp(getContext(), 12f));
      innerRoot.addView(b.title, 0, matchWrapLp(0));
      LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(getContext(), 44f));
      inputLp.topMargin = UiTheme.dp(getContext(), 8f);
      innerRoot.addView(b.inputContainer, 1, inputLp);
      innerRoot.addView(b.helper, 2, matchWrapLp(UiTheme.dp(getContext(), 6f)));
      innerRoot.addView(b.error, 3, matchWrapLp(UiTheme.dp(getContext(), 6f)));
      landscapeCompact = false;
    }
  }

  private LinearLayout.LayoutParams matchWrapLp(int topMarginPx) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.topMargin = topMarginPx;
    return lp;
  }

  public SettingInputRow setTitle(CharSequence text) { b.title.setText(text); return this; }

  public SettingInputRow setHint(CharSequence hint) { b.input.setHint(hint); return this; }

  public SettingInputRow setMonospace(boolean mono) {
    b.input.setTypeface(mono ? android.graphics.Typeface.MONOSPACE : android.graphics.Typeface.DEFAULT);
    b.input.setLetterSpacing(mono ? 0.03f : 0f);
    return this;
  }

  public SettingInputRow setMonoSpacing(float letterSpacing) {
    b.input.setTypeface(android.graphics.Typeface.MONOSPACE);
    b.input.setLetterSpacing(letterSpacing);
    return this;
  }

  public SettingInputRow setInputPaddingEndExtra(int extraDp) {
    int base = UiTheme.dp(getContext(), 14f);
    b.inputContainer.setPadding(base, b.inputContainer.getPaddingTop(),
      base + UiTheme.dp(getContext(), extraDp), b.inputContainer.getPaddingBottom());
    return this;
  }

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
      refreshInputBorder();
    } else {
      b.error.setText(error);
      b.error.setVisibility(VISIBLE);
      b.inputContainer.setBackground(UiTheme.roundStroke(UiTheme.surface(getContext()),
        UiTheme.dp(getContext(), 13f), UiTheme.error(getContext()), UiTheme.strokePx(getContext(), 1.2f)));
    }
    return this;
  }

  private void refreshInputBorder() {
    if (b.error.getVisibility() == VISIBLE) return;
    boolean focus = b.input.hasFocus();
    b.inputContainer.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(getContext()),
      UiTheme.dp(getContext(), 24f), focus ? UiTheme.primary(getContext()) : UiTheme.color(getContext(), R.color.ui_control_border),
      UiTheme.strokePx(getContext(), focus ? 1.3f : 1f)));
  }

  /** 在输入框右侧内嵌一个挂件（例如「粘贴」小按钮），与输入框同行排布。 */
  public SettingInputRow addRightWidget(android.view.View widget) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMarginStart(UiTheme.dp(getContext(), 6f));
    lp.gravity = Gravity.CENTER_VERTICAL;
    widget.setLayoutParams(lp);
    b.inputContainer.addView(widget);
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
