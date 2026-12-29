package top.saymzx.easycontrol.app.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

import top.saymzx.easycontrol.app.AppearanceActivity;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.AppData;

/** 外观主题文案与「切换主题」快捷底部面板（首页顶栏、投屏控制面板均可调用）。 */
public final class ThemeHelper {
  private ThemeHelper() {}

  public static String modeLabel(Context c, String mode) {
    if ("light".equals(mode)) return c.getString(R.string.ui_theme_light);
    if ("dark".equals(mode)) return c.getString(R.string.ui_theme_dark);
    return c.getString(R.string.ui_theme_auto);
  }

  public static String effectiveLabel(Context c) {
    return UiTheme.isAppNight(c) ? c.getString(R.string.ui_theme_dark_short) : c.getString(R.string.ui_theme_light_short);
  }

  public static String pickerSubtitle(Context c) {
    String mode = AppData.setting != null ? AppData.setting.getThemeMode() : "auto";
    String sys = isSystemDark(c) ? c.getString(R.string.ui_theme_dark_short) : c.getString(R.string.ui_theme_light_short);
    if ("auto".equals(mode)) {
      return c.getString(R.string.ui_theme_picker_sub_auto, sys);
    }
    return modeLabel(c, mode) + " · " + c.getString(R.string.ui_theme_effective_prefix) + effectiveLabel(c);
  }

  public static boolean isSystemDark(Context c) {
    Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
    int sys = app.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
    return sys == android.content.res.Configuration.UI_MODE_NIGHT_YES;
  }

  /**
   * 弹出快捷「切换主题」面板。
   * @param ctx 宿主 Activity（小窗/悬浮窗场景传 AppData.mainActivity 并将 overlayWindow=true）
   * @param overlayWindow 面板是否作为 TYPE_APPLICATION_OVERLAY 悬浮窗弹出
   * @param recreateHost 非悬浮 Activity 切换后是否立即 recreate 生效（投屏中传 false，仅通过 onApplied 回调刷新面板）
   * @param onApplied 选择主题后的额外界面刷新回调（如重建投屏控制面板颜色）
   */
  public static void showThemePicker(Context ctx, boolean overlayWindow, boolean recreateHost, Runnable onApplied) {
    final Context hostCtx = ctx != null ? ctx : AppData.mainActivity;
    if (hostCtx == null) return;
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(hostCtx, overlayWindow)
      .setTitle(hostCtx.getString(R.string.ui_theme_picker_title))
      .setSubtitle(pickerSubtitle(hostCtx))
      .setCloseVisible(true);

    final String[] titles = {
      hostCtx.getString(R.string.ui_theme_auto) + "  · " + hostCtx.getString(R.string.ui_theme_default_tag),
      hostCtx.getString(R.string.ui_theme_light),
      hostCtx.getString(R.string.ui_theme_dark)
    };
    final String[] modes = {"auto", "light", "dark"};
    String cur = AppData.setting != null ? AppData.setting.getThemeMode() : "auto";
    final int initial = "light".equals(cur) ? 1 : ("dark".equals(cur) ? 2 : 0);
    String sys = isSystemDark(hostCtx) ? hostCtx.getString(R.string.ui_theme_dark_short) : hostCtx.getString(R.string.ui_theme_light_short);
    final String[] subs = {
      hostCtx.getString(R.string.ui_theme_auto_sub, sys),
      hostCtx.getString(R.string.ui_theme_light_sub),
      hostCtx.getString(R.string.ui_theme_dark_sub)
    };

    final UiRadioGroup group = new UiRadioGroup(hostCtx, titles, subs, initial, index -> {
      String mode = modes[index];
      if (AppData.setting != null) AppData.setting.setThemeMode(mode);
      if (!overlayWindow && hostCtx instanceof Activity) {
        Activity act = (Activity) hostCtx;
        if (recreateHost && !act.isFinishing() && !act.isDestroyed()) {
          // 必须先关掉底部弹窗并等窗口从 WindowManager 移除后，再异步 recreate，
          // 否则残留 Dialog 子窗口会阻塞同 AppWindowToken 新主窗口的完成绘制与焦点获取（触发无焦点输入 ANR）。
          sheet.dismiss();
          AppData.uiHandler.postDelayed(() -> {
            if (!act.isFinishing() && !act.isDestroyed()) act.recreate();
          }, 120L);
        } else if (recreateHost) {
          UiTheme.applyActivityBars(act);
        }
      } else {
        sheet.setSubtitle(pickerSubtitle(hostCtx));
      }
      if (onApplied != null) onApplied.run();
    });
    sheet.setScrollContent(group, 360f);

    sheet.addButton(hostCtx.getString(R.string.ui_theme_more_settings), UiBottomSheetDialog.BUTTON_SECONDARY, dialog -> {
      try {
        Intent intent = new Intent(hostCtx, AppearanceActivity.class);
        if (overlayWindow || !(hostCtx instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        hostCtx.startActivity(intent);
      } catch (Exception e) {
        Toast.makeText(hostCtx, R.string.ui_theme_picker_title, Toast.LENGTH_SHORT).show();
      }
      return true;
    });
    sheet.show();
  }
}
