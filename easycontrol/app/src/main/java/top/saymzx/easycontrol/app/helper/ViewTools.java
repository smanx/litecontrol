package top.saymzx.easycontrol.app.helper;

import android.app.Activity;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewPropertyAnimator;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import java.util.Locale;

import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.MyInterface;

/**
 * 通用视图/窗口工具（P4 已清理旧 AlertDialog 与旧 Switch/Spinner/Text 卡片工厂）：
 * 仅保留全屏沉浸式标志、应用语言设置、全屏投屏系统栏标志与悬浮窗入场动画。
 */
public class ViewTools {
  // 全屏投屏沉浸式标志
  public static void setFullScreen(Activity context) {
    android.view.Window window = context.getWindow();
    // 全屏下窗口/装饰层也统一用纯黑，避免旋转等过渡阶段系统栏区域露出主题白色底
    window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
    window.getDecorView().setBackgroundColor(Color.BLACK);
    window.setStatusBarColor(Color.BLACK);
    window.setNavigationBarColor(Color.BLACK);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      window.setStatusBarContrastEnforced(false);
      window.setNavigationBarContrastEnforced(false);
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      WindowManager.LayoutParams lp = window.getAttributes();
      lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
      window.setAttributes(lp);
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      WindowManager.LayoutParams lp = window.getAttributes();
      lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
      window.setAttributes(lp);
    }
    window.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
    window.getDecorView().setSystemUiVisibility(
      View.SYSTEM_UI_FLAG_FULLSCREEN |
        View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      android.view.WindowInsetsController controller = window.getInsetsController();
      if (controller != null) {
        controller.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        controller.hide(android.view.WindowInsets.Type.systemBars());
      }
    }
  }

  private static final java.util.Map<Activity, String> appliedLocales =
    java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

  // 设置语言（使用 config.setLocale 同步更新 locales 列表，同时应用到 Activity 与 Application Resources）
  public static void setLocale(Activity context) {
    String locale = AppData.setting != null && AppData.setting.getLocale() != null ? AppData.setting.getLocale() : "";
    Locale target = locale.isEmpty() ? Locale.getDefault()
      : ("en".equals(locale) ? Locale.ENGLISH : Locale.SIMPLIFIED_CHINESE);
    Resources resources = context.getResources();
    Configuration config = new Configuration(resources.getConfiguration());
    config.setLocale(target);
    config.setLayoutDirection(target);
    resources.updateConfiguration(config, resources.getDisplayMetrics());

    if (AppData.applicationContext != null) {
      Resources appRes = AppData.applicationContext.getResources();
      if (appRes != resources) {
        Configuration appCfg = new Configuration(appRes.getConfiguration());
        appCfg.setLocale(target);
        appCfg.setLayoutDirection(target);
        appRes.updateConfiguration(appCfg, appRes.getDisplayMetrics());
      }
    }
    appliedLocales.put(context, locale);
  }

  /** 返回前台时若全局语言已变而本 Activity 仍是旧语言构建，则立即按新语言重建；已重建或无需变更返回 false。 */
  public static boolean recreateIfLocaleChanged(Activity activity) {
    String cur = AppData.setting != null && AppData.setting.getLocale() != null ? AppData.setting.getLocale() : "";
    String applied = appliedLocales.get(activity);
    if (applied == null || applied.equals(cur) || activity.isFinishing() || activity.isDestroyed()) return false;
    setLocale(activity);
    activity.recreate();
    return true;
  }

  // 全屏投屏窗口系统栏标志（普通页面请使用 UiTheme.applyActivityBars）
  public static void setStatusAndNavBar(Activity context) {
    context.getWindow().setNavigationBarColor(context.getResources().getColor(android.R.color.black));
    context.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
    context.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
    context.getWindow().setStatusBarColor(context.getResources().getColor(android.R.color.black));
    if ((context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES)
      context.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      WindowManager.LayoutParams lp = context.getWindow().getAttributes();
      lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
      context.getWindow().setAttributes(lp);
    }
  }

  // 悬浮窗入场/出场平移淡入动画（仅用于窗口显示过渡）
  public static void viewAnim(View view, boolean toShowView, int translationX, int translationY, MyInterface.MyFunctionBoolean action) {
    view.setTranslationX(toShowView ? translationX : 0);
    float endX = toShowView ? 0 : translationX;
    view.setTranslationY(toShowView ? translationY : 0);
    float endY = toShowView ? 0 : translationY;
    view.setAlpha(toShowView ? 0f : 1f);
    float endAlpha = toShowView ? 1f : 0f;

    ViewPropertyAnimator animator = view.animate()
      .translationX(endX)
      .translationY(endY)
      .alpha(endAlpha)
      .setDuration(toShowView ? 300 : 200)
      .setInterpolator(toShowView ? new OvershootInterpolator() : new DecelerateInterpolator());
    animator.withStartAction(() -> {
      if (action != null) action.run(true);
    });
    animator.withEndAction(() -> {
      if (action != null) action.run(false);
    });
    animator.start();
  }
}
