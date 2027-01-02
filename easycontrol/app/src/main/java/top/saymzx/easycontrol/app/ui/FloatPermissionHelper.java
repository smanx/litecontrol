package top.saymzx.easycontrol.app.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import top.saymzx.easycontrol.app.R;

/**
 * 悬浮窗权限引导流程（Soft UI 底部抽屉，宿主为 App 自身 Activity 窗口，因此弹框本身不需要悬浮窗权限）。
 * 用于默认小窗启动、全屏切小窗、最小化悬浮图标时缺权限的场景：
 * - 不销毁当前画面，先保持/落全屏播放；
 * - 点「去开启权限」跳系统「显示在其他应用上层」页，轮询检测授权，授权后自动执行目标小窗/最小化切换。
 */
public final class FloatPermissionHelper {
  private static UiBottomSheetDialog activeSheet = null;
  private static boolean awaitingSettings = false;

  private FloatPermissionHelper() {}

  public static boolean hasFloatPermission(Context context) {
    try {
      return Build.VERSION.SDK_INT < Build.VERSION_CODES.M
        || Settings.canDrawOverlays(context.getApplicationContext());
    } catch (Exception e) {
      return true;
    }
  }

  public static boolean isPromptOrAwaiting() {
    return awaitingSettings || (activeSheet != null && activeSheet.isShowing());
  }

  /** scene: "launch"（默认小窗启动）/ "switch"（手动切小窗）/ "mini"（最小化） */
  public static void showIfNeeded(Activity host, String scene, Runnable onGranted) {
    if (host == null || host.isFinishing() || (Build.VERSION.SDK_INT >= 17 && host.isDestroyed())) return;
    if (activeSheet != null && activeSheet.isShowing()) return;

    final Handler handler = new Handler(Looper.getMainLooper());
    final boolean[] switchingByGrant = {false};
    final TextView[] statusRef = new TextView[1];
    final long startTs = System.currentTimeMillis();

    UiBottomSheetDialog sheet = new UiBottomSheetDialog(host, false)
      .setTitle(host.getString(R.string.ui_fp_title))
      .setCloseVisible(true);
    sheet.rawDialog().setCanceledOnTouchOutside(false);

    String sub = "launch".equals(scene) ? host.getString(R.string.ui_fp_sub_launch)
      : ("mini".equals(scene) ? host.getString(R.string.ui_fp_sub_mini)
      : ("pair".equals(scene) ? host.getString(R.string.self_pair_perm_needed) : host.getString(R.string.ui_fp_sub_switch)));
    sheet.setSubtitle(sub);

    // 内容区：2 步引导卡片 + 权限状态 pill
    LinearLayout box = new LinearLayout(host);
    box.setOrientation(LinearLayout.VERTICAL);
    LinearLayout card = new LinearLayout(host);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(UiTheme.dp(host, 13f), UiTheme.dp(host, 12f), UiTheme.dp(host, 13f), UiTheme.dp(host, 12f));
    card.setBackground(UiTheme.round(UiTheme.surfaceSubtle(host), UiTheme.dp(host, 13f)));
    card.addView(stepRow(host, "1", host.getString(R.string.ui_fp_step1)));
    LinearLayout.LayoutParams s2Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    s2Lp.topMargin = UiTheme.dp(host, 9f);
    View step2 = stepRow(host, "2", host.getString("pair".equals(scene) ? R.string.self_pair_perm_step2 : R.string.ui_fp_step2));
    card.addView(step2, s2Lp);

    LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    cardLp.setMargins(UiTheme.dp(host, 4f), UiTheme.dp(host, 8f), UiTheme.dp(host, 4f), 0);
    box.addView(card, cardLp);

    TextView status = new TextView(host);
    status.setText(host.getString(R.string.ui_fp_status_off));
    status.setTextSize(12f);
    status.setTypeface(Typeface.DEFAULT_BOLD);
    status.setTextColor(UiTheme.warning(host));
    status.setGravity(Gravity.CENTER_VERTICAL);
    int sPadH = UiTheme.dp(host, 12f), sPadV = UiTheme.dp(host, 9f);
    status.setPadding(sPadH, sPadV, sPadH, sPadV);
    status.setBackground(UiTheme.round(UiTheme.warningSoft(host), UiTheme.dp(host, 11f)));
    LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    stLp.setMargins(UiTheme.dp(host, 4f), UiTheme.dp(host, 12f), UiTheme.dp(host, 4f), 0);
    box.addView(status, stLp);
    statusRef[0] = status;
    sheet.setContentView(box);

    final Runnable[] pollHolder = new Runnable[1];
    pollHolder[0] = new Runnable() {
      @Override public void run() {
        if (host.isFinishing() || (Build.VERSION.SDK_INT >= 17 && host.isDestroyed())) {
          // 宿主 Activity 在系统设置页期间被销毁：清理静态弹窗引用、立即关窗并停止轮询，防 Window/Context 泄漏
          awaitingSettings = false;
          if (activeSheet == sheet) activeSheet = null;
          sheet.dismissImmediately();
          return;
        }
        if (!sheet.isShowing() && !awaitingSettings) return;
        if (hasFloatPermission(host)) {
          switchingByGrant[0] = true;
          awaitingSettings = false;
          sheet.setSubtitle(host.getString(R.string.ui_fp_status_on));
          if (statusRef[0] != null) {
            statusRef[0].setText(R.string.ui_fp_status_on);
            statusRef[0].setTextColor(UiTheme.success(host));
            statusRef[0].setBackground(UiTheme.round(UiTheme.successSoft(host), UiTheme.dp(host, 11f)));
          }
          sheet.dismiss();
          activeSheet = null;
          if (onGranted != null) onGranted.run();
          return;
        }
        if (awaitingSettings) {
          if (System.currentTimeMillis() - startTs > 180000L) {
            awaitingSettings = false;
            sheet.setSubtitle(sub);
            if (statusRef[0] != null) statusRef[0].setText(R.string.ui_fp_status_off);
            return;
          }
          handler.postDelayed(this, 700L);
        }
      }
    };

    sheet.addButtonView("mini".equals(scene) ? host.getString(R.string.ui_fp_keep_now)
        : ("pair".equals(scene) ? host.getString(android.R.string.cancel) : host.getString(R.string.ui_fp_keep_full)),
      UiBottomSheetDialog.BUTTON_SECONDARY, dialog -> {
        awaitingSettings = false;
        handler.removeCallbacks(pollHolder[0]);
        return true;
      });
    sheet.addButtonView(host.getString(R.string.ui_fp_go), UiBottomSheetDialog.BUTTON_PRIMARY, dialog -> {
      awaitingSettings = true; // 先置标志再跳系统页，避免 FullActivity.onPause 读到旧值
      openOverlaySettings(host);
      dialog.setSubtitle(host.getString(R.string.ui_fp_sub_waiting));
      if (statusRef[0] != null) {
        statusRef[0].setText(R.string.ui_fp_status_wait);
        statusRef[0].setTextColor(UiTheme.primaryText(host));
        statusRef[0].setBackground(UiTheme.round(UiTheme.primarySoft(host), UiTheme.dp(host, 11f)));
      }
      handler.removeCallbacks(pollHolder[0]);
      handler.postDelayed(pollHolder[0], 600L);
      return false; // 保持抽屉打开，后台持续检测授权
    });

    sheet.setOnDismissListener(d -> {
      handler.removeCallbacks(pollHolder[0]);
      if (!switchingByGrant[0]) awaitingSettings = false;
      if (activeSheet == sheet) activeSheet = null;
    });
    activeSheet = sheet;
    sheet.show();
  }

  private static View stepRow(Activity host, String num, String text) {
    LinearLayout row = new LinearLayout(host);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    TextView badge = new TextView(host);
    badge.setText(num);
    badge.setTextSize(11.5f);
    badge.setTypeface(Typeface.DEFAULT_BOLD);
    badge.setGravity(Gravity.CENTER);
    badge.setTextColor(UiTheme.primaryText(host));
    badge.setBackground(UiTheme.round(UiTheme.primarySoft(host), UiTheme.dp(host, 11f)));
    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(UiTheme.dp(host, 22f), UiTheme.dp(host, 22f));
    bLp.setMarginEnd(UiTheme.dp(host, 10f));
    row.addView(badge, bLp);

    TextView tv = new TextView(host);
    tv.setText(text);
    tv.setTextSize(12.5f);
    tv.setLineSpacing(1f, 1.15f);
    tv.setTextColor(UiTheme.text(host));
    row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    return row;
  }

  private static void openOverlaySettings(Activity host) {
    try {
      Intent it = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:" + host.getPackageName()));
      host.startActivity(it);
    } catch (Exception e) {
      try {
        Intent it = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
        host.startActivity(it);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }
}
