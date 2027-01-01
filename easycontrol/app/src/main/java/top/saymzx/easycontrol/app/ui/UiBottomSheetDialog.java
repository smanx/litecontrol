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
  private android.animation.ValueAnimator enterAnimator = null;
  private android.view.ViewTreeObserver.OnPreDrawListener enterPreDraw = null;
  private boolean detachedCleanupDone = false;

  private void setDimSafe(Window window, float amount) {
    if (window == null || !dialog.isShowing() || b.getRoot().getWindowToken() == null) return;
    try { window.setDimAmount(amount); } catch (Exception ignored) {}
  }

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
      try {
        Window w = getWindow();
        if (isShowing() && w != null && w.getDecorView().getWindowToken() != null) {
          super.dismiss();
        }
      } catch (Exception ignored) {
        // 宿主窗口已被系统销毁时忽略重复移除
      } finally {
        immediate = false;
      }
    }
  }

  public UiBottomSheetDialog(Context context, boolean overlayWindow) {
    this.context = context;
    this.overlayWindow = overlayWindow;
    b = UiBottomSheetBinding.inflate(LayoutInflater.from(context));
    // 半透明抽屉底色：90% 不透明度（透明度较低），透出少量背景又保证文字可读
    if (b.getRoot().getBackground() != null) {
      b.getRoot().getBackground().mutate().setAlpha(230);
    }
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
  private int keyboardInsetPx = 0;
  private int baseBottomGapPx = -1;
  private android.view.ViewTreeObserver.OnGlobalLayoutListener imeLayoutListener;
  private android.view.ViewTreeObserver.OnGlobalFocusChangeListener imeFocusListener;
  private android.view.View.OnAttachStateChangeListener attachCleanupListener;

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

  /** 通用错误提示弹框：标题 + 原因说明 + 确定按钮。 */
  public static void showErrorDialog(android.app.Activity activity, CharSequence title, CharSequence message) {
    if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
    try {
      UiBottomSheetDialog sheet = new UiBottomSheetDialog(activity, false)
        .setTitle(title)
        .setSubtitle(message == null || message.length() == 0 ? activity.getString(R.string.ui_unknown_error) : message);
      sheet.addButton(activity.getString(android.R.string.ok), BUTTON_PRIMARY, (Runnable) null);
      sheet.show();
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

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

  /**
   * 设置内容视图：
   * - 普通非滚动内容（LinearLayout 菜单等）且内部不含滚动控件时，自动包进限高可滚动的 MaxHeightScrollView，
   *   横屏高 PPI / 大屏字体下超高内容自动在弹框内部滚动，不再把弹框顶出屏幕。
   * - 已是 ScrollView/RecyclerView 或内部自带固定高列表的布局不重复套滚动层（避免嵌套滚动冲突），由 applyWindowSize 限高。
   */
  public UiBottomSheetDialog setContentView(View view) {
    b.contentContainer.removeAllViews();
    if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
    requestedMaxContentHeightDp = -1f;
    contentScrollView = null;
    if (view instanceof android.widget.ScrollView || view instanceof androidx.recyclerview.widget.RecyclerView
        || containsScrollableDescendant(view)) {
      b.contentContainer.addView(view, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      return this;
    }
    MaxHeightScrollView scroll = createContentScrollView(view, 520f);
    contentScrollView = scroll;
    b.contentContainer.addView(scroll, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return this;
  }

  private MaxHeightScrollView createContentScrollView(View content, float maxHeightDp) {
    MaxHeightScrollView scroll = new MaxHeightScrollView(context);
    scroll.setMaxHeightPx(resolveContentMaxHeightPx(maxHeightDp));
    scroll.setFillViewport(false);
    scroll.setVerticalScrollBarEnabled(true);
    scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
    scroll.addView(content, new android.widget.ScrollView.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return scroll;
  }

  private static boolean containsScrollableDescendant(View v) {
    if (!(v instanceof ViewGroup)) return false;
    ViewGroup g = (ViewGroup) v;
    for (int i = 0; i < g.getChildCount(); i++) {
      View c = g.getChildAt(i);
      if (c instanceof android.widget.ScrollView || c instanceof androidx.recyclerview.widget.RecyclerView)
        return true;
      if (containsScrollableDescendant(c)) return true;
    }
    return false;
  }

  /** 把普通线性内容包进限高滚动容器，超过最大高度后内部滚动。 */
  public UiBottomSheetDialog setScrollContent(View content, float maxHeightDp) {
    requestedMaxContentHeightDp = maxHeightDp;
    MaxHeightScrollView scroll = createContentScrollView(content, maxHeightDp);
    scroll.setMaxHeightPx(resolveContentMaxHeightPx(maxHeightDp));
    contentScrollView = scroll;
    b.contentContainer.removeAllViews();
    if (scroll.getParent() instanceof ViewGroup) ((ViewGroup) scroll.getParent()).removeView(scroll);
    b.contentContainer.addView(scroll, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return this;
  }

  // 弹窗窗口总高度上限：按系统 WindowMetrics 的真实可用窗口边界计算（不能用 DecorView.getHeight()，WRAP_CONTENT 下它是内容当前高度会越缩越小）
  private int resolveMaxWindowHeightPx() {
    android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
    int usableH = dm.heightPixels;
    if (Build.VERSION.SDK_INT >= 30) {
      try {
        android.view.WindowManager wm = (android.view.WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
          android.graphics.Rect bounds = wm.getCurrentWindowMetrics().getBounds();
          if (bounds.height() > 0) usableH = bounds.height();
        }
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    int bottomMargin = UiTheme.dp(context, 16f);
    int cap = Math.min(usableH - bottomMargin, (int) (usableH * 0.92f));
    // 软键盘弹出时：把弹窗总高收敛到键盘上方剩余空间，让内部滚动区接管并把聚焦输入框滚动到可见位置
    if (keyboardInsetPx > 0) {
      int screenH = Math.max(usableH, dm.heightPixels);
      int aboveKeyboard = screenH - keyboardInsetPx - UiTheme.dp(context, 24f);
      cap = Math.min(cap, Math.max(UiTheme.dp(context, 170f), aboveKeyboard));
    }
    return Math.max(UiTheme.dp(context, 170f), cap);
  }

  private int computeBottomGapPx() {
    Window window = dialog.getWindow();
    if (window == null) return 0;
    android.graphics.Rect r = new android.graphics.Rect();
    window.getDecorView().getWindowVisibleDisplayFrame(r);
    int screenH = context.getResources().getDisplayMetrics().heightPixels;
    return Math.max(0, screenH - r.bottom);
  }

  private int detectKeyboardInsetPx() {
    Window window = dialog.getWindow();
    if (window == null) return 0;
    android.view.View decor = window.getDecorView();
    int ime = 0;
    try {
      android.view.WindowInsets wi = decor.getRootWindowInsets();
      if (wi != null) {
        if (Build.VERSION.SDK_INT >= 30) {
          ime = wi.getInsets(android.view.WindowInsets.Type.ime()).bottom;
        }
        if (ime <= 0) {
          int sysBottom = wi.getSystemWindowInsetBottom();
          int stableBottom = wi.getStableInsetBottom();
          ime = Math.max(0, sysBottom - stableBottom);
        }
      }
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (ime <= 0) {
      int gap = computeBottomGapPx();
      if (baseBottomGapPx >= 0 && gap > baseBottomGapPx + 8) ime = gap - baseBottomGapPx;
    }
    return Math.max(0, ime);
  }

  private static boolean isDescendantOf(View v, View ancestor) {
    if (v == null || ancestor == null) return false;
    android.view.ViewParent p = v.getParent();
    while (p != null) {
      if (p == ancestor) return true;
      p = p.getParent();
    }
    return false;
  }

  /** 键盘弹出/收起或焦点变化后，把当前聚焦的输入框滚动到内容滚动区可见位置，避免被键盘或底部按钮遮挡。 */
  private void scrollFocusedInputIntoView() {
    if (!dialog.isShowing() || contentScrollView == null) return;
    View focus = b.getRoot().findFocus();
    if (focus == null || !isDescendantOf(focus, contentScrollView)) return;
    int viewH = contentScrollView.getHeight();
    if (viewH <= 0) return;
    int top = 0;
    View v = focus;
    while (v != null && v != contentScrollView) {
      top += v.getTop();
      android.view.ViewParent p = v.getParent();
      if (!(p instanceof View)) break;
      v = (View) p;
    }
    int bottom = top + focus.getHeight();
    int scrollY = contentScrollView.getScrollY();
    int pad = UiTheme.dp(context, 28f);
    int target = scrollY;
    if (bottom + pad > scrollY + viewH) target = bottom + pad - viewH;
    else if (top - pad < scrollY) target = Math.max(0, top - pad);
    int contentH = contentScrollView.getChildCount() > 0 ? contentScrollView.getChildAt(0).getHeight() : 0;
    int maxScroll = Math.max(0, contentH - viewH);
    target = Math.max(0, Math.min(maxScroll, target));
    if (target != scrollY) contentScrollView.smoothScrollTo(0, target);
  }

  private void attachKeyboardAvoidance() {
    if (imeLayoutListener != null) return;
    final View root = b.getRoot();
    baseBottomGapPx = computeBottomGapPx();
    keyboardInsetPx = detectKeyboardInsetPx();
    imeLayoutListener = () -> {
      if (!dialog.isShowing()) return;
      int ime = detectKeyboardInsetPx();
      if (Math.abs(ime - keyboardInsetPx) > 2) {
        keyboardInsetPx = ime;
        applyWindowSize();
        root.post(this::scrollFocusedInputIntoView);
      } else if (keyboardInsetPx > 0) {
        root.post(this::scrollFocusedInputIntoView);
      }
    };
    imeFocusListener = (oldFocus, newFocus) -> root.postDelayed(this::scrollFocusedInputIntoView, 90L);
    root.getViewTreeObserver().addOnGlobalLayoutListener(imeLayoutListener);
    root.getViewTreeObserver().addOnGlobalFocusChangeListener(imeFocusListener);
    attachCleanupListener = new View.OnAttachStateChangeListener() {
      @Override public void onViewAttachedToWindow(View v) {}
      @Override public void onViewDetachedFromWindow(View v) {
        detachKeyboardAvoidance();
        // 宿主 recreate()/销毁会直接摘掉窗口 DecorView，必须立即停掉关闭/入场动画，
        // 否则动画帧继续 window.setDimAmount 会抛 not attached to window manager 崩溃。
        if (detachedCleanupDone) return;
        detachedCleanupDone = true;
        closingAnimated = true;
        dismissImmediately();
      }
    };
    root.addOnAttachStateChangeListener(attachCleanupListener);
  }

  private void detachKeyboardAvoidance() {
    View root = b != null ? b.getRoot() : null;
    if (root != null) {
      if (imeLayoutListener != null && root.getViewTreeObserver().isAlive()) {
        root.getViewTreeObserver().removeOnGlobalLayoutListener(imeLayoutListener);
      }
      if (imeFocusListener != null && root.getViewTreeObserver().isAlive()) {
        root.getViewTreeObserver().removeOnGlobalFocusChangeListener(imeFocusListener);
      }
      if (attachCleanupListener != null) root.removeOnAttachStateChangeListener(attachCleanupListener);
    }
    imeLayoutListener = null;
    imeFocusListener = null;
    attachCleanupListener = null;
    keyboardInsetPx = 0;
    baseBottomGapPx = -1;
  }

  // 除内容区外其余固定部件占用的高度（拖动条 + 标题栏 + 可见副标题 + 底部按钮 + 上下 padding）
  private int resolveChromeReservePx() {
    int rootPad = b.getRoot().getPaddingTop() + b.getRoot().getPaddingBottom();
    if (rootPad <= 0) rootPad = UiTheme.dp(context, 32f);
    int dragH = UiTheme.dp(context, 24f);
    android.view.View headerRow = (android.view.View) b.title.getParent();
    int headerH = headerRow != null && headerRow.getHeight() > 0 ? headerRow.getHeight()
      : Math.max(UiTheme.dp(context, 44f), headerRow != null ? headerRow.getMinimumHeight() : 0);
    int subH = b.subtitle.getVisibility() == View.VISIBLE ? UiTheme.dp(context, 30f) : 0;
    int btnH = 0;
    if (b.bottomButtons.getVisibility() == View.VISIBLE) {
      int bh = b.bottomButtons.getHeight() > 0 ? b.bottomButtons.getHeight() : UiTheme.dp(context, 48f);
      btnH = bh + UiTheme.dp(context, 14f);
    }
    return rootPad + dragH + headerH + subH + btnH + UiTheme.dp(context, 8f);
  }

  // 按当前屏幕高度动态计算弹窗内容区最大高度：竖屏基本保持原值，横屏高 PPI 防止写死的 400/480dp 把标题和底部按钮挤出屏幕
  private int resolveContentMaxHeightPx(float requestedDp) {
    int requestedPx = UiTheme.dp(context, requestedDp > 0 ? requestedDp : 520f);
    int windowMaxHeightPx = resolveMaxWindowHeightPx();
    int availablePx = Math.max(UiTheme.dp(context, 96f), windowMaxHeightPx - resolveChromeReservePx());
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

  // 布局后兜底：若窗口总高仍超出屏幕预算（如固定高列表 + 搜索框叠加后超高），精确收缩内部滚动容器消除溢出
  private final View.OnLayoutChangeListener rootHeightGuard = this::onRootHeightGuard;

  private void onRootHeightGuard(View v, int l, int t, int r, int b2, int ol, int ot, int or_, int ob) {
    if (!dialog.isShowing()) return;
    int maxWinH = resolveMaxWindowHeightPx();
    int rootH = v.getHeight();
    if (rootH <= maxWinH + 2) return;
    int overflow = rootH - maxWinH + UiTheme.dp(context, 4f);
    if (contentScrollView != null) {
      int cur = contentScrollView.getHeight() > 0 ? contentScrollView.getHeight() : contentScrollView.getMaxHeightPxInternal();
      int minH = UiTheme.dp(context, 96f);
      int target = Math.max(minH, cur - overflow);
      contentScrollView.setMaxHeightPx(target);
    } else {
      View sc = findFirstScrollable(b.contentContainer);
      if (sc != null && sc.getHeight() > 0) {
        int minH = UiTheme.dp(context, 96f);
        ViewGroup.LayoutParams lp = sc.getLayoutParams();
        lp.height = Math.max(minH, sc.getHeight() - overflow);
        sc.setLayoutParams(lp);
      }
    }
  }

  private static View findFirstScrollable(View v) {
    if (v instanceof android.widget.ScrollView || v instanceof androidx.recyclerview.widget.RecyclerView) return v;
    if (v instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) v;
      for (int i = 0; i < g.getChildCount(); i++) {
        View r = findFirstScrollable(g.getChildAt(i));
        if (r != null) return r;
      }
    }
    return null;
  }

  public UiBottomSheetDialog useVerticalButtons() {
    b.bottomButtons.setOrientation(LinearLayout.VERTICAL);
    b.bottomButtons.setGravity(Gravity.FILL_HORIZONTAL);
    return this;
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
    LinearLayout.LayoutParams lp;
    if (b.bottomButtons.getOrientation() == LinearLayout.VERTICAL) {
      lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(context, 46f));
      lp.setMargins(0, UiTheme.dp(context, 4f), 0, 0);
    } else {
      lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      lp.setMargins(UiTheme.dp(context, 4f), 0, UiTheme.dp(context, 4f), 0);
    }
    btn.setLayoutParams(lp);
    if (style == BUTTON_PRIMARY) {
      btn.setBackground(UiTheme.ripple(UiTheme.primary(context), UiTheme.dp(context, 999f),
        UiTheme.color(context, R.color.ui_primary_pressed)));
      btn.setTextColor(UiTheme.color(context, R.color.ui_on_primary));
    } else if (style == BUTTON_DANGER) {
      btn.setBackground(UiTheme.ripple(UiTheme.errorSoft(context), UiTheme.dp(context, 999f), UiTheme.color(context, R.color.ui_ripple)));
      btn.setTextColor(UiTheme.error(context));
    } else {
      btn.setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(context), UiTheme.dp(context, 999f), UiTheme.color(context, R.color.ui_ripple_neutral)));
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
    detachedCleanupDone = false;
    b.getRoot().setAlpha(1f);
    b.getRoot().setTranslationY(0f);
    dialog.show();
    applyWindowSize();
    attachKeyboardAvoidance();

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
    setDimSafe(window, 0f);

    android.animation.ValueAnimator anim = android.animation.ValueAnimator.ofFloat(0f, 1f);
    enterAnimator = anim;
    anim.setDuration(320L);
    anim.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
    anim.addUpdateListener(a -> {
      if (enterAnimator != a) return;
      float f = (float) a.getAnimatedValue();
      b.getRoot().setTranslationY(h * (1f - f));
      setDimSafe(window, 0.32f * f);
    });
    anim.addListener(new android.animation.AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(android.animation.Animator animation) {
        if (enterAnimator != animation) return;
        enterAnimator = null;
        if (!closingAnimated) {
          b.getRoot().setTranslationY(0f);
          setDimSafe(window, 0.32f);
        }
      }
    });
    anim.start();
  }

  private void dismissAnimated() {
    if (closingAnimated) return;
    detachKeyboardAvoidance();
    if (!dialog.isShowing()) {
      try { dialog.dismissNow(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
      if (closeAnimator != a) return;
      float f = (float) a.getAnimatedValue();
      float targetEnd = h + UiTheme.dp(context, 20f);
      b.getRoot().setTranslationY(startTrans + (targetEnd - startTrans) * f);
      b.getRoot().setAlpha(startAlpha * (1f - f));
      setDimSafe(window, Math.max(0f, startDim * (1f - f)));
    });
    closeAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(android.animation.Animator animation) {
        if (closeAnimator != animation) return;
        closeAnimator = null;
        if (b.getRoot().getWindowToken() != null) {
          dialog.dismissNow(); // 真正关闭并触发外部 OnDismissListener（只触发一次）
        }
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
    if (contentScrollView != null) {
      contentScrollView.setMaxHeightPx(resolveContentMaxHeightPx(requestedMaxContentHeightDp));
    }
    int maxChildPx = resolveContentMaxHeightPx(999f);
    constrainOversizedChildren(b.contentContainer, maxChildPx);
    if (b.getRoot().getHeight() > 0) {
      // 若当前已测量内容超高，先一次性收敛到位再执行 window.setLayout
      int overNow = b.getRoot().getHeight() - resolveMaxWindowHeightPx();
      if (overNow > 0 && contentScrollView != null) {
        contentScrollView.setMaxHeightPx(Math.max(UiTheme.dp(context, 96f), contentScrollView.getHeight() - overNow - UiTheme.dp(context, 4f)));
      }
    }
    window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
    b.getRoot().removeOnLayoutChangeListener(rootHeightGuard);
    b.getRoot().addOnLayoutChangeListener(rootHeightGuard);
  }

  public void dismiss() {
    dismissAnimated();
  }

  // 立即关闭（无 250ms 关闭动画）：用于宿主 Activity onDestroy / 窗口切换销毁路径，防止 WindowLeaked
  public void dismissImmediately() {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
      new android.os.Handler(android.os.Looper.getMainLooper()).post(this::dismissImmediately);
      return;
    }
    detachKeyboardAvoidance();
    closingAnimated = true;
    if (enterPreDraw != null) {
      if (b.getRoot().getViewTreeObserver().isAlive()) {
        b.getRoot().getViewTreeObserver().removeOnPreDrawListener(enterPreDraw);
      }
      enterPreDraw = null;
    }
    b.getRoot().animate().cancel();
    android.animation.ValueAnimator anim = closeAnimator;
    closeAnimator = null;
    if (anim != null) try { anim.cancel(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    android.animation.ValueAnimator enter = enterAnimator;
    enterAnimator = null;
    if (enter != null) try { enter.cancel(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try { dialog.dismissNow(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  public boolean isShowing() { return dialog.isShowing(); }

  public Dialog rawDialog() { return dialog; }

  public void setOnDismissListener(Dialog.OnDismissListener listener) {
    dialog.setOnDismissListener(listener);
  }
}
