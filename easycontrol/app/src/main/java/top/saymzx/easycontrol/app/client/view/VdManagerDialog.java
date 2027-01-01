package top.saymzx.easycontrol.app.client.view;

import android.app.Activity;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppLog;
import top.saymzx.easycontrol.app.helper.LauncherBridge;
import top.saymzx.easycontrol.app.scrcpy.VdHolderManager;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 扩展屏管理底部弹框：列出被控所有非主屏扩展屏，查看运行应用并关闭轻控驻留屏。
 * 供「我的设备列表」卡片菜单等任意页面直接打开，不依赖桌面投屏会话。
 */
public final class VdManagerDialog {
  private final Activity activity;
  private final Device device;
  private UiBottomSheetDialog sheet;
  private LinearLayout listContainer;
  private TextView statusTv;

  private VdManagerDialog(Activity activity, Device device) {
    this.activity = activity;
    this.device = device;
  }

  public static void show(Activity activity, Device device) {
    if (activity == null || device == null) return;
    if (activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) return;
    VdManagerDialog dialog = new VdManagerDialog(activity, device);
    dialog.open();
  }

  private boolean isClosed() {
    return activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed());
  }

  private void open() {
    if (sheet != null && sheet.isShowing()) return;
    UiBottomSheetDialog dialog = new UiBottomSheetDialog(activity, false)
      .setTitle(activity.getString(R.string.ui_vd_mgr_btn))
      .setSubtitle(activity.getString(R.string.ui_vd_mgr_sub))
      .setCloseVisible(true);

    android.widget.ImageView refIv = new android.widget.ImageView(activity);
    refIv.setImageResource(R.drawable.ui_ic_refresh);
    refIv.setColorFilter(UiTheme.textSecondary(activity));
    refIv.setPadding(UiTheme.dp(activity, 8f), UiTheme.dp(activity, 8f), UiTheme.dp(activity, 8f), UiTheme.dp(activity, 8f));
    refIv.setBackground(UiTheme.rippleBorderless(UiTheme.color(activity, R.color.ui_ripple_neutral)));
    refIv.setContentDescription(activity.getString(R.string.ui_dinfo_refresh));
    refIv.setOnClickListener(v -> loadVdList());
    dialog.addHeaderAction(refIv);

    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    statusTv = new TextView(activity);
    statusTv.setTextSize(12f);
    statusTv.setTextColor(UiTheme.textSecondary(activity));
    statusTv.setPadding(UiTheme.dp(activity, 4f), UiTheme.dp(activity, 2f), UiTheme.dp(activity, 4f), UiTheme.dp(activity, 10f));
    statusTv.setText(R.string.ui_vd_mgr_loading);
    root.addView(statusTv);

    listContainer = new LinearLayout(activity);
    listContainer.setOrientation(LinearLayout.VERTICAL);
    root.addView(listContainer);

    dialog.setScrollContent(root, 480f);
    dialog.setOnDismissListener(d -> sheet = null);
    sheet = dialog;
    dialog.show();
    loadVdList();
  }

  private void loadVdList() {
    if (device == null || sheet == null || !sheet.isShowing()) return;
    if (listContainer != null) listContainer.removeAllViews();
    if (statusTv != null) {
      statusTv.setText(R.string.ui_vd_mgr_loading);
      statusTv.setVisibility(View.VISIBLE);
    }
    final Map<String, String> pkgNames = new java.util.HashMap<>();
    List<LauncherBridge.AppItem> cachedApps = LauncherBridge.getCachedApps(device.getOriginUuid());
    if (cachedApps != null) {
      for (LauncherBridge.AppItem a : cachedApps) {
        if (a != null && a.pkg != null) pkgNames.put(a.pkg, a.name != null ? a.name : a.pkg);
      }
    }
    final Device dev = device;
    new Thread(() -> {
      Adb adb = null;
      String out = null;
      try {
        adb = AdbTools.newAdb(dev);
        out = adb.runAdbCmd("echo __D__; dumpsys display; echo __P__; ps -A -o PID,ARGS");
      } catch (Exception ignored) {
        AppLog.ignored(ignored);
      } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) { AppLog.ignored(ignored); }
      }
      final List<VdItem> items = new ArrayList<>();
      final String data = out;
      final java.util.Set<Integer> localBusyIds = VdHolderManager.queryLocalMirroredDisplayIds(dev);
      final Map<Integer, List<String>> appsByDisp = LauncherBridge.listAllVdTasksSync(dev);
      activity.runOnUiThread(() -> {
        if (sheet == null || !sheet.isShowing() || isClosed()) return;
        if (data == null) {
          if (statusTv != null) statusTv.setText(R.string.ui_dinfo_fail);
          return;
        }
        Map<Integer, VdItem> byId = new java.util.TreeMap<>();
        String dPart = LauncherTextUtils.secText(data, "__D__", "__P__");
        for (String raw : dPart.split("\\r?\\n")) {
          String s = raw.trim();
          if (!s.contains("mBaseDisplayInfo=DisplayInfo{")) continue;
          try {
            Matcher nm = Pattern.compile("DisplayInfo\\{\"([^\"]*)\"").matcher(s);
            String name = nm.find() ? nm.group(1) : "";
            Matcher idm = Pattern.compile("displayId (\\d+)").matcher(s);
            if (!idm.find()) continue;
            int id = Integer.parseInt(idm.group(1));
            if (id <= 0) continue;
            Matcher rm = Pattern.compile("real (\\d+) x (\\d+)").matcher(s);
            int w = 0, h = 0;
            if (rm.find()) { w = Integer.parseInt(rm.group(1)); h = Integer.parseInt(rm.group(2)); }
            Matcher dm = Pattern.compile("density (\\d+)").matcher(s);
            int dpi = dm.find() ? Integer.parseInt(dm.group(1)) : 0;
            Matcher stm = Pattern.compile("state ([A-Za-z]+)").matcher(s);
            String st = "";
            while (stm.find()) st = stm.group(1);
            VdItem it = byId.get(id);
            if (it == null) { it = new VdItem(); it.id = id; byId.put(id, it); }
            it.name = name; it.w = w; it.h = h; it.dpi = dpi; it.state = st;
            if (name != null && name.startsWith("lc:") && name.length() > 3) it.holderPkg = name.substring(3);
          } catch (Exception ignored) {
            AppLog.ignored(ignored);
          }
        }
        java.util.Set<Integer> mirroredIds = new java.util.HashSet<>();
        String pPart = LauncherTextUtils.secText(data, "__P__", null);
        for (String l : pPart.split("\\r?\\n")) {
          if (!(l.contains("com.genymobile.scrcpy.Server") || l.contains("ScrcpyLauncher")) || l.contains("CleanUp")) continue;
          Matcher m = Pattern.compile("display_id=(\\d+)").matcher(l);
          if (m.find()) mirroredIds.add(Integer.parseInt(m.group(1)));
        }
        mirroredIds.addAll(localBusyIds);
        for (VdItem it : byId.values()) {
          it.mirrored = mirroredIds.contains(it.id);
          if (it.holderPkg != null) {
            if (it.holderPkg.startsWith(VdHolderManager.LAUNCHER_VD_KEY)) {
              it.label = activity.getString(R.string.ui_vd_mgr_name_desk);
            } else {
              String nm = pkgNames.get(it.holderPkg);
              if (nm == null) nm = appNameFromTail(it.holderPkg);
              it.label = activity.getString(R.string.ui_vd_mgr_name_app_fmt, nm);
            }
          } else {
            it.label = activity.getString(R.string.ui_vd_mgr_name_temp)
              + (it.name != null && !it.name.isEmpty() && !"scrcpy".equals(it.name) ? " · " + it.name : "");
          }
          List<String> pkgs = appsByDisp.get(it.id);
          if (pkgs == null || pkgs.isEmpty()) {
            it.appsText = activity.getString(R.string.ui_vd_mgr_no_apps);
          } else {
            List<String> names = new ArrayList<>();
            for (String p : pkgs.subList(0, Math.min(3, pkgs.size()))) {
              String n = pkgNames.get(p);
              names.add(n != null ? n : appNameFromTail(p));
            }
            it.appsText = activity.getString(R.string.ui_vd_mgr_apps_prefix) + android.text.TextUtils.join("、", names);
          }
          items.add(it);
        }
        if (statusTv != null) {
          if (items.isEmpty()) statusTv.setText(R.string.ui_vd_mgr_empty);
          else statusTv.setVisibility(View.GONE);
        }
        renderVdList(items);
      });
    }, "lc-query-vds").start();
  }

  private static String appNameFromTail(String pkg) {
    int dot = pkg.lastIndexOf('.');
    String s = (dot >= 0 && dot < pkg.length() - 1) ? pkg.substring(dot + 1) : pkg;
    return s.length() > 10 ? pkg : s;
  }

  private void renderVdList(List<VdItem> items) {
    if (listContainer == null) return;
    listContainer.removeAllViews();
    for (VdItem it : items) {
      LinearLayout card = new LinearLayout(activity);
      card.setOrientation(LinearLayout.VERTICAL);
      card.setPadding(UiTheme.dp(activity, 12f), UiTheme.dp(activity, 10f), UiTheme.dp(activity, 12f), UiTheme.dp(activity, 10f));
      card.setBackground(UiTheme.roundStroke(UiTheme.surface(activity), UiTheme.dp(activity, 14f),
        UiTheme.divider(activity), UiTheme.strokePx(activity, 1f)));
      LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      clp.setMargins(0, UiTheme.dp(activity, 2f), 0, UiTheme.dp(activity, 8f));
      listContainer.addView(card, clp);

      LinearLayout topRow = new LinearLayout(activity);
      topRow.setOrientation(LinearLayout.HORIZONTAL);
      topRow.setGravity(Gravity.CENTER_VERTICAL);
      TextView title = new TextView(activity);
      title.setText(it.label);
      title.setTextSize(13.5f);
      title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
      title.setTextColor(UiTheme.text(activity));
      topRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

      TextView tag = new TextView(activity);
      tag.setText(it.mirrored ? R.string.ui_vd_mgr_other_tag : R.string.ui_vd_mgr_idle_tag);
      tag.setTextSize(10.5f);
      tag.setTextColor(it.mirrored ? UiTheme.primaryText(activity) : UiTheme.textSecondary(activity));
      tag.setBackground(UiTheme.round(it.mirrored ? UiTheme.primarySoft(activity) : UiTheme.surfaceSubtle(activity), UiTheme.dp(activity, 6f)));
      tag.setPadding(UiTheme.dp(activity, 7f), UiTheme.dp(activity, 2f), UiTheme.dp(activity, 7f), UiTheme.dp(activity, 2f));
      topRow.addView(tag);
      card.addView(topRow);

      TextView meta = new TextView(activity);
      String dim = (it.w > 0 ? it.w + "×" + it.h : "") + (it.dpi > 0 ? " / " + it.dpi + "dpi" : "");
      meta.setText("ID " + it.id + (dim.isEmpty() ? "" : " · " + dim) + (it.state != null && !it.state.isEmpty() ? " · " + it.state : ""));
      meta.setTextSize(11.5f);
      meta.setTextColor(UiTheme.textSecondary(activity));
      meta.setPadding(0, UiTheme.dp(activity, 4f), 0, 0);
      card.addView(meta);

      TextView apps = new TextView(activity);
      apps.setText(it.appsText);
      apps.setTextSize(11.5f);
      apps.setTextColor(UiTheme.textSecondary(activity));
      apps.setPadding(0, UiTheme.dp(activity, 2f), 0, 0);
      card.addView(apps);

      if (it.holderPkg != null) {
        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        btnRow.setPadding(0, UiTheme.dp(activity, 8f), 0, 0);
        if (!it.mirrored) {
          TextView castBtn = makeVdActionBtn(activity.getString(R.string.ui_vd_mgr_use_cast), true);
          castBtn.setOnClickListener(v -> {
            try { if (sheet != null) sheet.dismiss(); } catch (Exception ignored) { }
            top.saymzx.easycontrol.app.helper.DeviceListAdapter.launchDesktopCastOnVd(
              activity, device, it.holderPkg, true);
          });
          LinearLayout.LayoutParams castLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(activity, 32f));
          castLp.rightMargin = UiTheme.dp(activity, 8f);
          btnRow.addView(castBtn, castLp);
        }
        TextView closeBtn = makeVdActionBtn(activity.getString(R.string.ui_vd_mgr_close), false);
        closeBtn.setOnClickListener(v -> confirmCloseVd(it));
        btnRow.addView(closeBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(activity, 32f)));
        card.addView(btnRow);
      } else {
        TextView hint = new TextView(activity);
        hint.setText(R.string.ui_vd_mgr_temp_hint);
        hint.setTextSize(10.5f);
        hint.setTextColor(UiTheme.textSecondary(activity));
        hint.setPadding(0, UiTheme.dp(activity, 6f), 0, 0);
        card.addView(hint);
      }
    }
  }

  private TextView makeVdActionBtn(String text, boolean primary) {
    TextView b = new TextView(activity);
    b.setText(text);
    b.setTextSize(11.5f);
    b.setGravity(Gravity.CENTER);
    b.setSingleLine(true);
    b.setTextColor(primary ? UiTheme.primaryText(activity) : UiTheme.textSecondary(activity));
    int bg = primary ? UiTheme.primarySoft(activity) : UiTheme.surfaceSubtle(activity);
    b.setBackground(UiTheme.ripple(bg, UiTheme.dp(activity, 16f),
      UiTheme.color(activity, R.color.ui_ripple_neutral)));
    b.setPadding(UiTheme.dp(activity, 14f), 0, UiTheme.dp(activity, 14f), 0);
    return b;
  }

  private void confirmCloseVd(VdItem it) {
    if (isClosed() || it.holderPkg == null) return;
    UiBottomSheetDialog cf = new UiBottomSheetDialog(activity, false)
      .setTitle(activity.getString(R.string.ui_vd_mgr_close_title))
      .setSubtitle(it.label + " · ID " + it.id)
      .setCloseVisible(true);
    TextView tv = new TextView(activity);
    tv.setText(R.string.ui_vd_mgr_close_msg);
    tv.setTextSize(13.5f);
    tv.setTextColor(UiTheme.textSecondary(activity));
    int p = UiTheme.dp(activity, 20f);
    tv.setPadding(p, UiTheme.dp(activity, 4f), p, UiTheme.dp(activity, 10f));
    cf.setContentView(tv);
    cf.addButton(activity.getString(R.string.config_conflict_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, (Runnable) null);
    cf.addButton(activity.getString(R.string.ui_vd_mgr_close_confirm_btn), UiBottomSheetDialog.BUTTON_DANGER, () -> {
      final String pkg = it.holderPkg;
      final int vid = it.id;
      try { cf.dismiss(); } catch (Exception ignored) { AppLog.ignored(ignored); }
      new Thread(() -> {
        boolean ok = true;
        try {
          VdHolderManager.releaseResidentDisplay(device, pkg, false);
        } catch (Exception e) {
          ok = false;
        }
        final boolean okF = ok;
        activity.runOnUiThread(() -> {
          Toast.makeText(AppData.applicationContext, okF
            ? activity.getString(R.string.ui_vd_mgr_closed_fmt, vid)
            : activity.getString(R.string.ui_dinfo_fail), Toast.LENGTH_SHORT).show();
          if (!isClosed()) loadVdList();
        });
      }, "lc-force-close-vd").start();
    });
    cf.show();
  }
}
