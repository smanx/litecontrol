package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import top.saymzx.easycontrol.app.entity.AppData;

/**
 * 投屏键盘输入接收框：
 * - 远端键盘模式（localMode=false）：保持 InputType.TYPE_NULL，不弹本机键盘，仅转发硬键盘 keycode；
 * - 本机键盘模式（localMode=true）：TYPE_CLASS_TEXT，弹本机输入法，通过 InputConnection 拦截 commitText
 *   将上屏中文/文字交给外部同步到远端（拼音组词过程留在本地，commit 后清空本地 composing 串），删除/回车走按键事件。
 */
public class RemoteInputEditText extends EditText {

  public interface RemoteInputListener {
    void onCommitText(String text);
    void onKeyAction(int keyCode);
  }

  private RemoteInputListener listener;
  private boolean localMode = false;

  public RemoteInputEditText(Context context) { super(context); init(); }
  public RemoteInputEditText(Context context, AttributeSet attrs) { super(context, attrs); init(); }
  public RemoteInputEditText(Context context, AttributeSet attrs, int defStyleAttr) { super(context, attrs, defStyleAttr); init(); }

  private void init() {
    setBackgroundColor(0);
    setTextSize(8f);
    // 关闭「获得焦点就自动弹软键盘」：本机键盘只能由我们显式 showSoftKeyboard() 拉出，杜绝连接成功/切页/菜单展开时误弹
    setShowSoftInputOnFocus(false);
    setInputType(android.text.InputType.TYPE_NULL);
  }

  public void setRemoteInputListener(RemoteInputListener l) { this.listener = l; }

  public void setLocalKeyboardMode(boolean on) {
    if (localMode == on) return;
    localMode = on;
    try {
      setInputType(on ? android.text.InputType.TYPE_CLASS_TEXT : android.text.InputType.TYPE_NULL);
      if (!on) hideSoftKeyboard();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  public void showSoftKeyboard() {
    if (!localMode) return;
    try {
      InputMethodManager imm = (InputMethodManager) AppData.applicationContext.getSystemService(Context.INPUT_METHOD_SERVICE);
      if (!isFocused()) requestFocus();
      if (imm != null) imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  public void hideSoftKeyboard() {
    try {
      InputMethodManager imm = (InputMethodManager) AppData.applicationContext.getSystemService(Context.INPUT_METHOD_SERVICE);
      if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  @Override
  public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
    InputConnection base = super.onCreateInputConnection(outAttrs);
    if (!localMode || base == null) return base;
    outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT;
    outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE;
    return new InputConnectionWrapper(base, true) {
      @Override
      public boolean commitText(CharSequence text, int newCursorPosition) {
        String s = text == null ? "" : text.toString();
        try { super.setComposingText("", 1); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        if (!s.isEmpty() && listener != null) listener.onCommitText(s);
        return true;
      }

      @Override
      public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        if (listener != null) listener.onKeyAction(KeyEvent.KEYCODE_DEL);
        return true;
      }

      @Override
      public boolean performEditorAction(int editorAction) {
        if (listener != null) listener.onKeyAction(KeyEvent.KEYCODE_ENTER);
        return true;
      }
    };
  }

  // 本机键盘模式下拦截走 keycode 的功能键（其余字母键放行给 InputConnection.commitText 统一去重）
  public boolean handleSpecialKey(int keyCode) {
    if (!localMode) return true; // 远端键盘模式保持原有全部键码转发
    return keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_TAB
      || keyCode == KeyEvent.KEYCODE_ESCAPE || (keyCode >= KeyEvent.KEYCODE_DPAD_UP && keyCode <= KeyEvent.KEYCODE_DPAD_CENTER)
      || keyCode == KeyEvent.KEYCODE_MOVE_HOME || keyCode == KeyEvent.KEYCODE_MOVE_END;
  }
}
