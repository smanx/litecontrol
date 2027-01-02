package top.saymzx.easycontrol.app.ui;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ScrollView;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;

/**
 * 输入框键盘遮挡兜底助手：
 * 1) 窗口显式启用 adjustResize（但不依赖它一定生效——EMUI/HarmonyOS 在 LAYOUT_FULLSCREEN 下可能不触发 resize）；
 * 2) 对比焦点输入框真实屏幕坐标与「可见显示区底部（键盘顶边）」，判断窗口到底缩没缩：
 *    - 窗口没缩：额外给所在 ScrollView 补底部内边距，让内容可以继续上滚；
 *    - 窗口已缩：不重复加键盘高度的 padding，只做轻量对齐，绝不双重补偿；
 * 3) 将焦点输入框滚到键盘（及底部悬浮保存按钮）之上、悬浮顶栏之下。
 */
public final class KeyboardAvoidHelper {
  private KeyboardAvoidHelper() {}

  public static void attach(Activity activity, View topAvoidView, View bottomAvoidView) {
    if (activity == null || activity.getWindow() == null) return;
    // 保留 stateAlwaysHidden（进页面不自动弹键盘），同时明确指定 adjustResize，避免只传 state 清零 adjust 位
    activity.getWindow().setSoftInputMode(
      WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    View content = activity.findViewById(android.R.id.content);
    if (content != null) attachInternal(content, topAvoidView, bottomAvoidView);
  }

  private static void attachInternal(final View root, View topAvoidView, View bottomAvoidView) {
    final WeakReference<View> topRef = new WeakReference<>(topAvoidView);
    final WeakReference<View> botRef = new WeakReference<>(bottomAvoidView);
    final Map<View, Integer> baseBottomPad = new HashMap<>();

    final Runnable[] taskHolder = new Runnable[1];
    final Runnable checkTask = new Runnable() {
      @Override public void run() {
        adjustNow(root, topRef.get(), botRef.get(), baseBottomPad);
      }
    };
    final Runnable schedule = new Runnable() {
      @Override public void run() {
        root.removeCallbacks(checkTask);
        root.postDelayed(checkTask, 80L);
        root.postDelayed(checkTask, 240L); // IME 滑出动画结束后再校正一次，确保落到最终位置
      }
    };
    taskHolder[0] = schedule;

    ViewTreeObserver vto = root.getViewTreeObserver();
    final ViewTreeObserver.OnGlobalLayoutListener layoutListener = new ViewTreeObserver.OnGlobalLayoutListener() {
      @Override public void onGlobalLayout() {
        schedule.run();
      }
    };
    final ViewTreeObserver.OnGlobalFocusChangeListener focusListener =
      new ViewTreeObserver.OnGlobalFocusChangeListener() {
        @Override public void onGlobalFocusChanged(View oldFocus, View newFocus) {
          if (newFocus instanceof EditText) {
            // 新输入框获得焦点时先滚一次，键盘尺寸稳定后再由 schedule 复核
            root.post(checkTask);
            schedule.run();
          }
        }
      };
    vto.addOnGlobalLayoutListener(layoutListener);
    vto.addOnGlobalFocusChangeListener(focusListener);
    root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
      @Override public void onViewAttachedToWindow(View v) {}
      @Override public void onViewDetachedFromWindow(View v) {
        root.removeCallbacks(checkTask);
        ViewTreeObserver t = root.getViewTreeObserver();
        if (t.isAlive()) {
          t.removeOnGlobalLayoutListener(layoutListener);
          t.removeOnGlobalFocusChangeListener(focusListener);
        }
      }
    });
  }

  private static void adjustNow(View root, View topAvoidView, View bottomAvoidView, Map<View, Integer> baseBottomPad) {
    if (root == null || !root.isShown() || root.getHeight() <= 0) return;
    View focus = root.findFocus();
    if (!(focus instanceof EditText)) return;
    EditText edit = (EditText) focus;

    Rect disp = new Rect();
    root.getWindowVisibleDisplayFrame(disp);
    int[] rl = new int[2];
    root.getLocationOnScreen(rl);
    int rootBottomOnScreen = rl[1] + root.getHeight();
    // 键盘顶边：窗口已 adjustResize 时取 root 底部；未缩放（如 EMUI 不触发 resize）时 disp.bottom 即键盘顶边
    int kbTopOnScreen = Math.min(disp.bottom, rootBottomOnScreen);

    int margin = UiTheme.dp(root.getContext(), 14f);
    int limitBottom = kbTopOnScreen - margin;
    if (bottomAvoidView != null && bottomAvoidView.getVisibility() == View.VISIBLE && bottomAvoidView.getHeight() > 0) {
      int[] bl = new int[2];
      bottomAvoidView.getLocationOnScreen(bl);
      int barTop = bl[1];
      // 悬浮保存按钮位于键盘上方且靠近输入框时，输入框需停在其上方而不是被它盖住
      if (barTop < kbTopOnScreen && kbTopOnScreen - barTop < UiTheme.dp(root.getContext(), 120f)) {
        limitBottom = Math.min(limitBottom, barTop - UiTheme.dp(root.getContext(), 8f));
      }
    }

    int topLimit = 0;
    if (topAvoidView != null && topAvoidView.getVisibility() == View.VISIBLE) {
      int[] tl = new int[2];
      topAvoidView.getLocationOnScreen(tl);
      topLimit = tl[1] + topAvoidView.getHeight() + UiTheme.dp(root.getContext(), 8f);
    }

    final ScrollView sv = findParentScrollView(edit);
    if (sv == null) {
      edit.requestRectangleOnScreen(new Rect(0, 0, edit.getWidth(), edit.getHeight()), true);
      return;
    }

    // 计算 ScrollView 自身底边与键盘顶边的重叠，补齐底部可滚动空间（只补重叠部分，resize 已生效时补 0）
    int[] sl = new int[2];
    sv.getLocationOnScreen(sl);
    int svBottomOnScreen = sl[1] + sv.getHeight();
    int extraPad = Math.max(0, svBottomOnScreen - (kbTopOnScreen - margin));
    Integer storedBase = baseBottomPad.get(sv);
    if (storedBase == null) {
      storedBase = sv.getPaddingBottom();
      baseBottomPad.put(sv, storedBase);
    }
    int targetBottomPad = storedBase + extraPad;
    sv.setClipToPadding(false);
    if (sv.getPaddingBottom() != targetBottomPad) {
      sv.setPadding(sv.getPaddingLeft(), sv.getPaddingTop(), sv.getPaddingRight(), targetBottomPad);
    }

    // 等底部 padding 生效后再算位移，保证输入框停在 limitBottom 上方
    final int finalLimitBottom = limitBottom;
    final int finalTopLimit = topLimit;
    sv.post(new Runnable() {
      @Override public void run() {
        if (!edit.hasFocus()) return;
        int[] el = new int[2];
        edit.getLocationOnScreen(el);
        int editTop = el[1], editBottom = editTop + edit.getHeight();
        int dy = 0;
        if (editBottom > finalLimitBottom) dy = editBottom - finalLimitBottom;
        else if (editTop < finalTopLimit) dy = editTop - finalTopLimit;
        if (dy != 0) sv.smoothScrollBy(0, dy);
      }
    });
  }

  private static ScrollView findParentScrollView(View v) {
    android.view.ViewParent p = v.getParent();
    while (p instanceof View) {
      if (p instanceof ScrollView) return (ScrollView) p;
      p = p.getParent();
    }
    return null;
  }
}
