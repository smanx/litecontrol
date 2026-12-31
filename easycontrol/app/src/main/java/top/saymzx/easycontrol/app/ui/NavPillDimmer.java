package top.saymzx.easycontrol.app.ui;

import android.os.Handler;
import android.view.View;

/**
 * 悬浮导航胶囊（毛玻璃）与边缘手柄的「唤醒恢复高亮 / 静置 3 秒变淡」统一组件。
 * 收口 FullActivity、RemoteLauncherActivity、SmallView 原先各自复制的一套动画参数与调度逻辑。
 * 宿主需在退后台/关闭时调用 cancel()，避免滞留延迟回调与 View 引用。
 */
public final class NavPillDimmer {
  public interface Guard { boolean canDim(); }

  private final Handler handler;
  private final float glassActive;
  private final float glassIdle;
  private final float handleActive;
  private final float handleIdle;
  private final long idleDelayMs;

  private View pillView;
  private View handleView;
  private View secondaryView; // SmallView 的顶部蓝色横杠（与胶囊同透明度），无则传 null
  private FrostedGlassDrawable glass;
  private Guard guard;

  public NavPillDimmer(Handler handler) {
    this(handler, 0.72f, 0.34f, 0.68f, 0.30f, 3000L);
  }

  public NavPillDimmer(Handler handler, float glassActive, float glassIdle, float handleActive, float handleIdle, long idleDelayMs) {
    this.handler = handler;
    this.glassActive = glassActive;
    this.glassIdle = glassIdle;
    this.handleActive = handleActive;
    this.handleIdle = handleIdle;
    this.idleDelayMs = idleDelayMs;
  }

  private static FrostedGlassDrawable handleGlass(View handleView) {
    if (handleView != null && handleView.getBackground() instanceof FrostedGlassDrawable) {
      return (FrostedGlassDrawable) handleView.getBackground();
    }
    return null;
  }

  // 玻璃材质手柄保持固定样式（View alpha 恒为 1，底色为不透明主题玻璃色），不随闲置变淡，
  // 保证箭头与底色在镜像黑边/桌面壁纸/小窗任意背景下四场景像素级一致；非玻璃手柄保留原回退逻辑。
  private void setHandleAlphaActive(View handleView, long durationMs) {
    FrostedGlassDrawable hg = handleGlass(handleView);
    if (hg != null) {
      if (handleView.getAlpha() != 1f) handleView.setAlpha(1f);
    } else if (handleView != null && handleView.getAlpha() < handleActive - 0.02f) {
      handleView.animate().cancel();
      handleView.animate().alpha(handleActive).setDuration(durationMs).start();
    }
  }

  public void touch(View pillView, View handleView, View secondaryView, FrostedGlassDrawable glass, Guard guard) {
    if (pillView != null && pillView.getAlpha() != 1f) pillView.setAlpha(1f);
    if (glass != null && glass.getGlassAlpha() < glassActive - 0.02f) glass.animateGlassAlpha(glassActive, 140L);
    if (handleView != null) setHandleAlphaActive(handleView, 140L);
    if (secondaryView != null && secondaryView.getAlpha() < glassActive - 0.02f) {
      secondaryView.animate().cancel();
      secondaryView.animate().alpha(glassActive).setDuration(140L).start();
    }
    schedule(pillView, handleView, secondaryView, glass, guard);
  }

  public void schedule(View pillView, View handleView, View secondaryView, FrostedGlassDrawable glass, Guard guard) {
    this.pillView = pillView;
    this.handleView = handleView;
    this.secondaryView = secondaryView;
    this.glass = glass;
    this.guard = guard;
    handler.removeCallbacks(idleTask);
    handler.postDelayed(idleTask, idleDelayMs);
  }

  public void cancel() {
    handler.removeCallbacks(idleTask);
  }

  private final Runnable idleTask = new Runnable() {
    @Override public void run() {
      Guard g = guard;
      if (g != null && !g.canDim()) return;
      if (pillView != null && glass != null && pillView.getVisibility() == View.VISIBLE) {
        glass.animateGlassAlpha(glassIdle, 280L);
      }
      if (secondaryView != null && secondaryView.getVisibility() == View.VISIBLE) {
        secondaryView.animate().cancel();
        secondaryView.animate().alpha(glassIdle).setDuration(280L).start();
      }
      if (handleView != null && handleView.getVisibility() == View.VISIBLE) {
        FrostedGlassDrawable hg = handleGlass(handleView);
        if (hg != null) {
          handleView.animate().cancel();
          if (handleView.getAlpha() != 1f) handleView.setAlpha(1f);
        } else {
          handleView.animate().cancel();
          handleView.animate().alpha(handleIdle).setDuration(280L).start();
        }
      }
    }
  };
}
