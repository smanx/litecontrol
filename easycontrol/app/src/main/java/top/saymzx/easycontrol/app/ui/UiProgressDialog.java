package top.saymzx.easycontrol.app.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.databinding.UiProgressDialogBinding;

/**
 * 轻量加载/进度弹窗：
 * - 不确定模式 setIndeterminate：居中蓝色圆环 Spinner + 标题 + 说明。
 * - 确定进度模式 setProgress：细圆角进度条 + 百分比文字。
 */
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
    b.progressRing.setIndeterminateTintList(ColorStateList.valueOf(UiTheme.primary(context)));
    b.progressBar.setProgressDrawable(context.getResources().getDrawable(R.drawable.ui_progress_rounded, null));
    b.progressBar.setIndeterminate(false);
  }

  public UiProgressDialog setIndeterminate(CharSequence message) {
    b.progressRing.setVisibility(android.view.View.VISIBLE);
    b.progressRing.setIndeterminate(true);
    b.progressBar.setVisibility(android.view.View.GONE);
    applyTitleMargin();
    b.progressText.setGravity(Gravity.CENTER);
    b.progressText.setText(message);
    return this;
  }

  private void applyTitleMargin() {
    android.widget.LinearLayout.LayoutParams lp = (android.widget.LinearLayout.LayoutParams) b.title.getLayoutParams();
    lp.topMargin = UiTheme.dp(b.title.getContext(), b.progressRing.getVisibility() == android.view.View.VISIBLE ? 14f : 2f);
    b.title.setLayoutParams(lp);
  }

  public UiProgressDialog setProgress(int percent) {
    b.progressRing.setVisibility(android.view.View.GONE);
    b.progressBar.setVisibility(android.view.View.VISIBLE);
    b.progressBar.setIndeterminate(false);
    b.progressBar.setProgress(Math.max(0, Math.min(100, percent)));
    applyTitleMargin();
    b.progressText.setGravity(Gravity.CENTER);
    b.progressText.setText(percent + "%");
    return this;
  }

  public void show() {
    if (!dialog.isShowing()) dialog.show();
    Window w = dialog.getWindow();
    if (w != null) {
      w.setBackgroundDrawableResource(android.R.color.transparent);
      w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
      w.setDimAmount(0.25f);
      w.setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
  }

  public void dismiss() { try { dialog.dismiss(); } catch (Exception ignored) {} }
  public boolean isShowing() { return dialog.isShowing(); }
}
