package top.saymzx.easycontrol.app.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.ScaleDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.databinding.UiProgressDialogBinding;

/**
 * 轻量加载/进度弹窗（Soft UI 风格，支持 App 浅色/深色/OLED 主题）：
 * - 不确定模式 setIndeterminate：主色浅底圆光环 + 主色圆环 Spinner + 标题 + 说明。
 * - 确定进度模式 setProgress：主题色圆角进度条 + 百分比文字。
 */
public class UiProgressDialog {
  private final Dialog dialog;
  private final UiProgressDialogBinding b;
  private final Context themeContext;
  private int currentDimAmount = 70;

  public UiProgressDialog(Context context, CharSequence title) {
    b = UiProgressDialogBinding.inflate(LayoutInflater.from(context));
    themeContext = UiTheme.wrapContext(context);
    dialog = new Dialog(context);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    dialog.setContentView(b.getRoot());
    dialog.setCancelable(false);
    dialog.setCanceledOnTouchOutside(false);
    b.title.setText(title);
    applyThemeColors();
    b.progressBar.setIndeterminate(false);
  }

  private void applyThemeColors() {
    Context c = themeContext;
    int baseCardBg = UiTheme.isOledActive(c) ? Color.BLACK : UiTheme.elevated(c);
    // 与底部弹框一致：背景保持约 90% 不透明度（alpha 230），轻微透出底层画面
    int cardBg = Color.argb(230, Color.red(baseCardBg), Color.green(baseCardBg), Color.blue(baseCardBg));
    b.getRoot().setBackground(UiTheme.roundStroke(cardBg, UiTheme.dp(c, 24f),
      UiTheme.divider(c), UiTheme.strokePx(c, 1f)));
    b.getRoot().setOutlineProvider(new android.view.ViewOutlineProvider() {
      @Override public void getOutline(View view, android.graphics.Outline outline) {
        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), UiTheme.dp(view.getContext(), 24f));
        outline.setAlpha(1f);
      }
    });
    android.graphics.drawable.GradientDrawable ringWellBg = UiTheme.circle(UiTheme.primarySoft(c));
    ringWellBg.setAlpha(230);
    b.progressRingWell.setBackground(ringWellBg);
    b.progressRing.setIndeterminateTintList(ColorStateList.valueOf(UiTheme.primary(c)));
    b.title.setTextColor(UiTheme.text(c));
    b.progressText.setTextColor(UiTheme.textSecondary(c));

    // 进度轨道用 surface3，进度填充用主色到浅紫的主色渐变胶囊（与原型 lc-progress-bar 对齐）
    GradientDrawable track = UiTheme.round(UiTheme.surface3(c), UiTheme.dp(c, 4f));
    GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
      new int[]{UiTheme.primary(c), Color.parseColor("#818CF8")});
    fill.setShape(GradientDrawable.RECTANGLE);
    fill.setCornerRadius(UiTheme.dp(c, 4f));
    ScaleDrawable scale = new ScaleDrawable(fill, Gravity.START, 1f, 0f);
    LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{track, scale});
    layers.setId(0, android.R.id.background);
    layers.setId(1, android.R.id.progress);
    b.progressBar.setProgressDrawable(layers);

    currentDimAmount = UiTheme.isNight(c) ? 45 : 28;
  }

  public UiProgressDialog setIndeterminate(CharSequence message) {
    b.progressRingWell.setVisibility(View.VISIBLE);
    b.progressRing.setVisibility(View.VISIBLE);
    b.progressRing.setIndeterminate(true);
    b.progressBar.setVisibility(View.GONE);
    applyTitleMargin();
    b.progressText.setGravity(Gravity.CENTER);
    b.progressText.setText(message);
    return this;
  }

  private void applyTitleMargin() {
    android.widget.LinearLayout.LayoutParams lp = (android.widget.LinearLayout.LayoutParams) b.title.getLayoutParams();
    lp.topMargin = UiTheme.dp(themeContext, b.progressRingWell.getVisibility() == View.VISIBLE ? 12f : 4f);
    b.title.setLayoutParams(lp);
  }

  public UiProgressDialog setProgress(int percent) {
    return setProgress(percent, null);
  }

  public UiProgressDialog setProgress(int percent, CharSequence detail) {
    int clamped = showProgressBar(percent);
    b.progressText.setText(detail == null || detail.length() == 0 ? clamped + "%" : clamped + "% · " + detail);
    return this;
  }

  /** 进度条保持百分比，但说明文字完全自定义（可多行，用于“正在安装中 + 手动授权提示”等状态）。 */
  public UiProgressDialog setProgressMessage(int percent, CharSequence message) {
    showProgressBar(percent);
    b.progressText.setText(message);
    return this;
  }

  private int showProgressBar(int percent) {
    int clamped = Math.max(0, Math.min(100, percent));
    b.progressRingWell.setVisibility(View.GONE);
    b.progressRing.setVisibility(View.GONE);
    b.progressBar.setVisibility(View.VISIBLE);
    b.progressBar.setIndeterminate(false);
    b.progressBar.setProgress(clamped);
    applyTitleMargin();
    b.progressText.setGravity(Gravity.CENTER);
    return clamped;
  }

  public void show() {
    applyThemeColors();
    if (!dialog.isShowing()) dialog.show();
    Window w = dialog.getWindow();
    if (w != null) {
      w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
      w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
      w.setDimAmount(currentDimAmount / 100f);
      w.setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
  }

  public void dismiss() { try { dialog.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
  public boolean isShowing() { return dialog.isShowing(); }
}
