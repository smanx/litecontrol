package top.saymzx.easycontrol.app.ui;

import android.content.Context;

import top.saymzx.easycontrol.app.R;

/** 外观主题文案与系统深浅色判定。 */
public final class ThemeHelper {
  private ThemeHelper() {}

  public static String modeLabel(Context c, String mode) {
    if ("light".equals(mode)) return c.getString(R.string.ui_theme_light);
    if ("dark".equals(mode)) return c.getString(R.string.ui_theme_dark);
    return c.getString(R.string.ui_theme_auto);
  }

  public static boolean isSystemDark(Context c) {
    Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
    int sys = app.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
    return sys == android.content.res.Configuration.UI_MODE_NIGHT_YES;
  }
}
