package top.saymzx.easycontrol.app.ui;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.View;

/**
 * 轻控主题感知基础 Activity：在 attachBaseContext 注入 App 内主题 uiMode，
 * 并在回到前台时检测主题是否被其他页面（外观设置/快捷面板）修改后自动重建界面。
 */
public abstract class LcActivity extends Activity {
  private static java.lang.ref.WeakReference<Activity> sResumedRef = new java.lang.ref.WeakReference<>(null);
  private String appliedThemeSig = null;

  /** 当前处于 onResume 态的 App 内 Activity（用于在权限弹框等场景选择正确的窗口 token 宿主）。 */
  public static Activity getCurrentResumedActivity() {
    Activity a = sResumedRef.get();
    if (a == null || a.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && a.isDestroyed())) return null;
    return a;
  }

  private String themeSig() {
    boolean night = UiTheme.isAppNight(this);
    boolean oled = night && UiTheme.isOledActive(this);
    return night + "|" + oled;
  }

  @Override
  protected void attachBaseContext(Context newBase) {
    // 只覆盖 uiMode 夜间位：既让 values-night 随 App 主题生效，又避免 createConfigurationContext 快照冻结 Configuration。
    android.content.res.Configuration overrideCfg = new android.content.res.Configuration();
    int nightBit = UiTheme.isAppNight(newBase) ? android.content.res.Configuration.UI_MODE_NIGHT_YES
      : android.content.res.Configuration.UI_MODE_NIGHT_NO;
    overrideCfg.uiMode = nightBit;
    applyOverrideConfiguration(overrideCfg);
    super.attachBaseContext(newBase);
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    appliedThemeSig = themeSig();
  }

  /** 投屏全屏 Activity 覆写返回 false，避免主题工具改全屏黑栏标志。 */
  protected boolean useSoftUiSystemBars() { return true; }

  /** 全屏投屏 Activity 覆写返回 false，换肤不重建投屏会话（由面板自行刷新颜色）。 */
  protected boolean recreateOnThemeChange() { return true; }

  @Override
  protected void onPostCreate(Bundle savedInstanceState) {
    super.onPostCreate(savedInstanceState);
    applySoftUiRootBg();
  }

  protected void applySoftUiRootBg() {
    if (useSoftUiSystemBars() && getWindow() != null && getWindow().getDecorView() != null) {
      applySoftUiBarsInternal();
    }
  }

  private void applySoftUiBarsInternal() {
    UiTheme.applyActivityBars(this);
    View content = findViewById(android.R.id.content);
    if (content instanceof android.view.ViewGroup && ((android.view.ViewGroup) content).getChildCount() > 0) {
      ((android.view.ViewGroup) content).getChildAt(0).setBackground(new AuroraBackdropDrawable(this));
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    sResumedRef = new java.lang.ref.WeakReference<>(this);
    String sig = themeSig();
    if (appliedThemeSig != null && !appliedThemeSig.equals(sig)) {
      appliedThemeSig = sig;
      if (recreateOnThemeChange()) recreate();
      return;
    }
    appliedThemeSig = sig;
    applySoftUiRootBg();
  }

  @Override
  protected void onPause() {
    if (sResumedRef.get() == this) sResumedRef.clear();
    super.onPause();
  }
}
