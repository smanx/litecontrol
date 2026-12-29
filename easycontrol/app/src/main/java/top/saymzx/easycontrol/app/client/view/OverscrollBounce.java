package top.saymzx.easycontrol.app.client.view;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;

import androidx.recyclerview.widget.RecyclerView;

/**
 * 列表边界橡皮筋回弹：到顶/到底（或横向到首/尾）后继续拖动产生阻尼拉伸位移，松手后弹性缓出复位。
 * 通过 addOnItemTouchListener 被动观察手势且 onInterceptTouchEvent 恒返回 false，
 * 绝不抢触摸，不影响列表正常滚动、点击打开 APP、卡片上滑关闭等手势。
 */
public final class OverscrollBounce {
  private OverscrollBounce() {}

  public static void attach(RecyclerView rv, boolean vertical) {
    if (rv == null) return;
    rv.setOverScrollMode(View.OVER_SCROLL_NEVER); // 关闭原生光晕，只保留干净的橡皮筋回弹
    final boolean[] tracking = {false};
    final float[] lastPos = {0f};
    final float[] pullRaw = {0f};
    final float[] startTrans = {0f};
    final ValueAnimator[] animRef = new ValueAnimator[1];
    final float maxPullPx = rv.getResources().getDisplayMetrics().density * 150f; // 手指累计拉距上限

    rv.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
      @Override public boolean onInterceptTouchEvent(RecyclerView r, MotionEvent e) {
        switch (e.getActionMasked()) {
          case MotionEvent.ACTION_DOWN:
            if (animRef[0] != null) animRef[0].cancel();
            tracking[0] = true;
            lastPos[0] = vertical ? e.getRawY() : e.getRawX();
            pullRaw[0] = 0f;
            startTrans[0] = vertical ? r.getTranslationY() : r.getTranslationX();
            break;
          case MotionEvent.ACTION_MOVE: {
            if (!tracking[0]) break;
            float pos = vertical ? e.getRawY() : e.getRawX();
            float d = pos - lastPos[0];
            lastPos[0] = pos;
            float curTrans = vertical ? r.getTranslationY() : r.getTranslationX();
            boolean canBack = vertical ? r.canScrollVertically(-1) : r.canScrollHorizontally(-1);
            boolean canFwd = vertical ? r.canScrollVertically(1) : r.canScrollHorizontally(1);
            // 在边缘且朝界外拉（d>0 向下/向右拉顶部/首部；d<0 向上/向左拉底部/尾部），或回拉已有拉伸量时累计阻尼
            boolean pullingEdge = (!canBack && d > 0f) || (!canFwd && d < 0f);
            boolean reducingPull = pullRaw[0] != 0f && Math.signum(pullRaw[0]) != Math.signum(d);
            if (pullingEdge || reducingPull || curTrans != 0f) {
              pullRaw[0] = clamp(pullRaw[0] + d, -maxPullPx, maxPullPx);
              float damped = damp(pullRaw[0]);
              if (vertical) r.setTranslationY(damped); else r.setTranslationX(damped);
            }
            break;
          }
          case MotionEvent.ACTION_UP:
          case MotionEvent.ACTION_CANCEL: {
            tracking[0] = false;
            float from = vertical ? r.getTranslationY() : r.getTranslationX();
            pullRaw[0] = 0f;
            if (Math.abs(from) > 0.5f) {
              ValueAnimator a = ValueAnimator.ofFloat(from, 0f);
              a.setDuration(420L);
              // 轻微回弹过冲再回到 0：模拟橡皮筋松手弹性
              a.setInterpolator(new PathInterpolator(0.2f, 1.35f, 0.36f, 1f));
              a.addUpdateListener(va -> {
                float v = (float) va.getAnimatedValue();
                if (vertical) r.setTranslationY(v); else r.setTranslationX(v);
              });
              animRef[0] = a;
              a.start();
            }
            break;
          }
        }
        return false; // 永远不拦截，手势完全交给列表与子项
      }
    });
  }

  // 平滑阻尼：初始约 0.55 跟手，越拉阻力越大，最大位移约 56dp（320dpi 下约 112px）
  private static float damp(float raw) {
    float sign = raw < 0 ? -1f : 1f;
    double x = Math.abs(raw);
    double out = 120.0 * (1.0 - Math.exp(-x / 170.0));
    return (float) (sign * out * 0.95);
  }

  private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
}
