package top.saymzx.easycontrol.app.ui;

import android.app.Dialog;
import android.content.Context;
import android.os.Build;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.databinding.UiBottomSheetBinding;

/**
 * 自研底部抽屉：顶部圆角、拖动小条、固定标题、内容区（限高滚动或固定高度列表）与底部按钮。
 * 按钮支持返回 false 阻止关闭（如表单校验失败）。
 */
public class UiBottomSheetDialog {
  public static final int BUTTON_SECONDARY = 0;
  public static final int BUTTON_PRIMARY = 1;
  public static final int BUTTON_DANGER = 2;

  public interface ButtonHandler {
    /** 返回 true 表示关闭抽屉，false 表示保持打开。 */
    boolean onClick(UiBottomSheetDialog dialog);
  }

  private final Context context;
  private final UiBottomSheetBinding b;
  private final AnimatedDialog dialog;
  private final boolean overlayWindow;
  private MaxHeightScrollView contentScrollView;
  private float requestedMaxContentHeightDp = -1f;
  private boolean closingAnimated = false;
  private android.animation.ValueAnimator closeAnimator = null;
  private android.view.ViewTreeObserver.OnPreDrawListener enterPreDraw = null;

  /** 接管系统默认 dismiss()/cancel()（返回键、点外部、按钮、代码调用），统一先播下滑消失动画再真正关闭。 */
  private static final class AnimatedDialog extends Dialog {
    private final UiBottomSheetDialog owner;
    boolean immediate = false;

    AnimatedDialog(Context context, UiBottomSheetDialog owner) {
      super(context);
      this.owner = owner;
    }

    @Override public void dismiss() {
      if (immediate) { super.dismiss(); return; }
      owner.dismissAnimated();
    }

    @Override public void cancel() {
      if (immediate) { super.cancel(); return; }
      owner.dismissAnimated();
    }

    void dismissNow() {
      immediate = true;
      try { super.dismiss(); } finally { immediate = false; }
    }
  }

  public UiBottomSheetDialog(Context context, boolean overlayWindow) {
    this.context = context;
    this.overlayWindow = overlayWindow;
    b = UiBottomSheetBinding.inflate(LayoutInflater.from(context));
    dialog = new AnimatedDialog(context, this);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    dialog.setContentView(b.getRoot());
    dialog.setCancelable(true);
    dialog.setCanceledOnTouchOutside(true);
    b.closeButton.setBackground(UiTheme.rippleBorderless(UiTheme.color(context, R.color.ui_ripple_neutral)));
    b.closeButton.setColorFilter(UiTheme.textSecondary(context));
    b.closeButton.setOnClickListener(v -> dismiss());
    setupDragHandleToDismiss();
  }

  private float dragStartRawY, dragLastRawY;
  private long dragStartTime;
  private boolean sheetDragging = false;

  /** 顶部横条把手真实可拖：向下拉跟手移动，松手超过位移阈值或快速下甩则滑出并关闭，否则回弹原位。 */
  @android.annotation.SuppressLint("ClickableViewAccessibility")
  private void setupDragHandleToDismiss() {
    b.dragHandleArea.setOnTouchListener((v, event) -> {
      Window window = dialog.getWindow();
      switch (event.getActionMasked()) {
        case android.view.MotionEvent.ACTION_DOWN:
          b.getRoot().animate().cancel();
          dragStartRawY = event.getRawY();
          dragLastRawY = dragStartRawY;
          dragStartTime = event.getEventTime();
          sheetDragging = true;
          return true;
        case android.view.MotionEvent.ACTION_MOVE:
          if (!sheetDragging) return true;
          dragLastRawY = event.getRawY();
          float dy = Math.max(0f, dragLastRawY - dragStartRawY);
          b.getRoot().setTranslationY(dy);
          if (window != null) {
            float h = Math.max(1f, b.getRoot().getHeight());
            float ratio = Math.min(1f, dy / (h * 0.6f));
            window.setDimAmount(Math.max(0.10f, 0.32f * (1f - ratio)));
          }
          return true;
        case android.view.MotionEvent.ACTION_UP:
        case android.view.MotionEvent.ACTION_CANCEL:
          if (!sheetDragging) return true;
          sheetDragging = false;
          float totalDy = Math.max(0f, dragLastRawY - dragStartRawY);
          long dt = Math.max(1L, event.getEventTime() - dragStartTime);
          float velocity = totalDy / (float) dt;
          int sheetH = Math.max(b.getRoot().getHeight(), 200);
          boolean cancel = event.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL;
          if (!cancel && (totalDy > sheetH * 0.25f || (totalDy > 40 && velocity > 0.9f))) {
            // 从当前下拉位置直接衔接统一的下潜消失动画
            dismissAnimated();
          } else {
            b.getRoot().animate().translationY(0f).setDuration(180).start();
            if (window != null) window.setDimAmount(0.32f);
          }
          return true;
      }
      return true;
    });
  }

  public UiBottomSheetDialog setTitle(CharSequence title) { b.title.setText(title); return this; }

  /** 在标题栏右侧、关闭按钮左侧插入紧凑操作按钮（不新增独立行，不占垂直空间）。 */
  public UiBottomSheetDialog addHeaderAction(View view) {
    if (view == null) return this;
    ViewGroup parent = (ViewGroup) b.closeButton.getParent();
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMarginEnd(UiTheme.dp(context, 4f));
    parent.addView(view, parent.indexOfChild(b.closeButton), lp);
    return this;
  }

  public UiBottomSheetDialog setSubtitle(CharSequence subtitle) {
    if (subtitle == null || subtitle.length() == 0) b.subtitle.setVisibility(View.GONE);
    else { b.subtitle.setText(subtitle); b.subtitle.setVisibility(View.VISIBLE); }
    return this;
  }

  public UiBottomSheetDialog setCloseVisible(boolean visible) {
    b.closeButton.setVisibility(visible ? View.VISIBLE : View.GONE);
    return this;
  }

  /** 设置内容视图（适合固定高度 RecyclerView 或自行包好限高 ScrollView 的视图）。 */
  public UiBottomSheetDialog setContentView(View view) {
    b.contentContainer.removeAllViews();
    if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
    b.contentContainer.addView(view, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return this;
  }

  /** 把普通线性内容包进限高滚动容器，超过最大高度后内部滚动。 */
  public UiBottomSheetDialog setScrollContent(View content, float maxHeightDp) {
    MaxHeightScrollView scroll = new MaxHeightScrollView(context);
    requestedMaxContentHeightDp = maxHeightDp;
    scroll.setMaxHeightPx(resolveContentMaxHeightPx(maxHeightDp));
    scroll.setFillViewport(false);
    scroll.setVerticalScrollBarEnabled(true);
    scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
    scroll.addView(content, new android.widget.ScrollView.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    contentScrollView = scroll;
    return setContentView(scroll);
  }

  // 按当前屏幕高度动态计算弹窗内容区最大高度：竖屏基本保持原值，横屏防止写死的 400/480dp 把标题和底部按钮挤出屏幕
  private int resolveContentMaxHeightPx(float requestedDp) {
    int requestedPx = UiTheme.dp(context, requestedDp);
    android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
    int windowMaxHeightPx = (int) (dm.heightPixels * 0.86f);
    int reserveForChromePx = UiTheme.dp(context, 140f); // 标题栏 + 副标题 + 底部按钮 + 上下 padding/margin
    int availablePx = Math.max(UiTheme.dp(context, 110f), windowMaxHeightPx - reserveForChromePx);
    return Math.min(requestedPx, availablePx);
  }

  // 兼容 setContentView 直接放入的固定高度列表/滚动容器：超过弹窗允许内容区高度时收敛其高度，避免底部按钮溢出屏幕
  private void constrainOversizedChildren(ViewGroup group, int maxHeightPx) {
    if (group == null || maxHeightPx <= 0) return;
    for (int i = 0; i < group.getChildCount(); i++) {
      View child = group.getChildAt(i);
      if (child == contentScrollView) continue;
      ViewGroup.LayoutParams lp = child.getLayoutParams();
      if (lp != null && lp.height > maxHeightPx
          && (child instanceof android.widget.ScrollView || child instanceof androidx.recyclerview.widget.RecyclerView)) {
        lp.height = maxHeightPx;
        child.setLayoutParams(lp);
      }
      if (child instanceof ViewGroup) constrainOversizedChildren((ViewGroup) child, maxHeightPx);
    }
  }

  public TextView addButtonView(String text, int style, ButtonHandler handler) {
    TextView btn = new TextView(context);
    btn.setText(text);
    btn.setTextSize(14.5f);
    btn.setGravity(Gravity.CENTER);
    btn.setSingleLine(true);
    btn.setMinWidth(UiTheme.dp(context, 96f));
    btn.setMinHeight(UiTheme.dp(context, 48f));
    btn.setPadding(UiTheme.dp(context, 16f), 0, UiTheme.dp(context, 16f), 0);
    btn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    lp.setMargins(UiTheme.dp(context, 4f), 0, UiTheme.dp(context, 4f), 0);
    btn.setLayoutParams(lp);
    if (style == BUTTON_PRIMARY) {
      btn.setBackground(UiTheme.ripple(UiTheme.primary(context), UiTheme.dp(context, 12f),
        UiTheme.color(context, R.color.ui_primary_pressed)));
      btn.setTextColor(UiTheme.color(context, R.color.ui_on_primary));
    } else if (style == BUTTON_DANGER) {
      btn.setBackground(UiTheme.ripple(0x16E5484D, UiTheme.dp(context, 12f), 0x22E5484D));
      btn.setTextColor(UiTheme.error(context));
    } else {
      btn.setBackground(UiTheme.rippleStroke(UiTheme.surfaceSubtle(context), UiTheme.dp(context, 13f),
        UiTheme.divider(context), UiTheme.strokePx(context, 0.8f), UiTheme.color(context, R.color.ui_ripple_neutral)));
      btn.setTextColor(UiTheme.text(context));
    }
    btn.setOnClickListener(v -> {
      boolean close = handler == null || handler.onClick(this);
      if (close) dismiss();
    });
    b.bottomButtons.setVisibility(View.VISIBLE);
    b.bottomButtons.addView(btn);
    return btn;
  }

  public UiBottomSheetDialog addButton(String text, int style, ButtonHandler handler) {
    addButtonView(text, style, handler);
    return this;
  }

  public TextView addButtonView(String text, int style, Runnable action) {
    return addButtonView(text, style, dialog -> { if (action != null) action.run(); return true; });
  }

  public UiBottomSheetDialog addButton(String text, int style, Runnable action) {
    return addButton(text, style, dialog -> { if (action != null) action.run(); return true; });
  }

  public void show() {
    Window window = dialog.getWindow();
    if (window != null) {
      window.setBackgroundDrawableResource(android.R.color.transparent);
      window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
      // 关闭系统窗口进出动画，改由视图位移 + 遮罩值逐帧驱动，保证出现/消失节奏干净一致
      window.setWindowAnimations(0);
      window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
      window.setDimAmount(0f);
      // 键盘弹出时调整窗口尺寸而非整体上移，避免横屏下底部按钮或输入框被顶出屏幕
      window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
      if (overlayWindow) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
          window.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        else window.setType(WindowManager.LayoutParams.TYPE_PHONE);
      }
    }
    closingAnimated = false;
    b.getRoot().setAlpha(1f);
    b.getRoot().setTranslationY(0f);
    dialog.show();
    applyWindowSize();

    // 首帧绘制前（测量完成后）先把抽屉放到下沿屏外，再启动上滑动画，避免第一帧先停在最终位置闪烁一下
    enterPreDraw = new android.view.ViewTreeObserver.OnPreDrawListener() {
      @Override public boolean onPreDraw() {
        if (b.getRoot().getViewTreeObserver().isAlive()) {
          b.getRoot().getViewTreeObserver().removeOnPreDrawListener(this);
        }
        if (enterPreDraw == this) enterPreDraw = null;
        startEnterAnimation();
        return true;
      }
    };
    b.getRoot().getViewTreeObserver().addOnPreDrawListener(enterPreDraw);
  }

  private void startEnterAnimation() {
    if (closingAnimated || !dialog.isShowing()) return;
    Window window = dialog.getWindow();
    final float h = Math.max(1f, b.getRoot().getHeight());
    b.getRoot().animate().cancel();
    b.getRoot().setTranslationY(h);
    b.getRoot().setAlpha(1f);
    if (window != null) window.setDimAmount(0f);

    android.animation.ValueAnimator anim = android.animation.ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(320L);
    anim.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
    anim.addUpdateListener(a -> {
      float f = (float) a.getAnimatedValue();
      b.getRoot().setTranslationY(h * (1f - f));
      if (window != null) window.setDimAmount(0.32f * f);
    });
    anim.addListener(new android.animation.AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(android.animation.Animator animation) {
        if (!closingAnimated) {
          b.getRoot().setTranslationY(0f);
          if (window != null && dialog.isShowing()) window.setDimAmount(0.32f);
        }
      }
    });
    anim.start();
  }

  private void dismissAnimated() {
    if (closingAnimated) return;
    if (!dialog.isShowing()) {
      try { dialog.dismissNow(); } catch (Exception ignored) {}
      return;
    }
    closingAnimated = true;
    if (enterPreDraw != null) {
      if (b.getRoot().getViewTreeObserver().isAlive()) {
        b.getRoot().getViewTreeObserver().removeOnPreDrawListener(enterPreDraw);
      }
      enterPreDraw = null;
    }

    final Window window = dialog.getWindow();
    final float startTrans = b.getRoot().getTranslationY();
    final float h = Math.max(b.getRoot().getHeight(), UiTheme.dp(context, 200f));
    final float startAlpha = b.getRoot().getAlpha();
    final float startDim = window != null ? window.getAttributes().dimAmount : 0.32f;
    b.getRoot().animate().cancel();

    closeAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f);
    closeAnimator.setDuration(250L);
    closeAnimator.setInterpolator(new android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f));
    closeAnimator.addUpdateListener(a -> {
      float f = (float) a.getAnimatedValue();
      float targetEnd = h + UiTheme.dp(context, 20f);
      b.getRoot().setTranslationY(startTrans + (targetEnd - startTrans) * f);
      b.getRoot().setAlpha(startAlpha * (1f - f));
      if (window != null) window.setDimAmount(Math.max(0f, startDim * (1f - f)));
    });
    closeAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(android.animation.Animator animation) {
        if (closeAnimator == animation) closeAnimator = null;
        try {
          dialog.dismissNow(); // 真正关闭并触发外部 OnDismissListener（只触发一次）
        } catch (Exception ignored) {}
      }
    });
    closeAnimator.start();
  }

  private void applyWindowSize() {
    Window window = dialog.getWindow();
    if (window == null) return;
    android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
    int width;
    if (dm.widthPixels > dm.heightPixels) width = Math.min((int) (dm.widthPixels * 0.62f), UiTheme.dp(context, 560f));
    else width = Math.min((int) (dm.widthPixels * 0.94f), UiTheme.dp(context, 560f));
    // 每次 show 或尺寸刷新都按当前屏幕高度重算内容限高，适配横竖屏与折叠屏展开
    if (contentScrollView != null && requestedMaxContentHeightDp > 0) {
      contentScrollView.setMaxHeightPx(resolveContentMaxHeightPx(requestedMaxContentHeightDp));
    }
    int maxChildPx = resolveContentMaxHeightPx(999f);
    constrainOversizedChildren(b.contentContainer, maxChildPx);
    window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
  }

  public void dismiss() {
    dismissAnimated();
  }

  public boolean isShowing() { return dialog.isShowing(); }

  public Dialog rawDialog() { return dialog; }

  public void setOnDismissListener(Dialog.OnDismissListener listener) {
    dialog.setOnDismissListener(listener);
  }
}
