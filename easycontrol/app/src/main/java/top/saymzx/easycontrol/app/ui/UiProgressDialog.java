package top.saymzx.easycontrol.app.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.Window;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.databinding.UiProgressDialogBinding;

/** 轻量进度弹窗（文件发送等），与新版视觉一致。 */
public class UiProgressDialog {
  private final Dialog dialog;
  private final UiProgressDialogBinding b;

  public UiProgressDialog(Context context, CharSequence title) {
    b = UiProgressDialogBinding.inflate(LayoutInflater.from(context));
    dialog = new Dialog(context);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    dialog.setContentView(b.getRoot());
    dialog.setCancelable(false);
    dialog.setCanceledOnTouchOutside(false);
    b.title.setText(title);
    b.progressBar.setProgressTintList(ColorStateList.valueOf(UiTheme.primary(context)));
    b.progressBar.setIndeterminateTintList(ColorStateList.valueOf(UiTheme.primary(context)));
    b.progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(UiTheme.divider(context)));
    Window w = dialog.getWindow();
    if (w != null) w.setBackgroundDrawableResource(android.R.color.transparent);
  }

  public UiProgressDialog setIndeterminate(CharSequence message) {
    b.progressBar.setIndeterminate(true);
    b.progressText.setGravity(android.view.Gravity.START);
    b.progressText.setText(message);
    return this;
  }

  public UiProgressDialog setProgress(int percent) {
    b.progressBar.setIndeterminate(false);
    b.progressBar.setProgress(Math.max(0, Math.min(100, percent)));
    b.progressText.setGravity(android.view.Gravity.END);
    b.progressText.setText(percent + "%");
    return this;
  }

  public void show() { if (!dialog.isShowing()) dialog.show(); }
  public void dismiss() { try { dialog.dismiss(); } catch (Exception ignored) {} }
  public boolean isShowing() { return dialog.isShowing(); }
}
