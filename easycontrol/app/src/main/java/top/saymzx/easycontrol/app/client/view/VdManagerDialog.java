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
import top.saymzx.easycontrol.app.ui.UiMenuRows;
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
  private android.widget.ImageView closeAllHeaderBtn;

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

    // 头部「一键关闭所有扩展屏」危险色紧凑图标按钮：与刷新、关闭弹框一起排在标题栏右侧
    closeAllHeaderBtn = new android.widget.ImageView(activity);
    closeAllHeaderBtn.setImageResource(R.drawable.ui_ic_power);
    closeAllHeaderBtn.setColorFilter(UiTheme.error(activity));
    int pad = UiTheme.dp(activity, 7f);
    closeAllHeaderBtn.setPadding(pad, pad, pad, pad);
    closeAllHeaderBtn.setBackground(UiTheme.rippleBorderless(UiTheme.color(activity, R.color.ui_ripple_neutral)));
    closeAllHeaderBtn.setContentDescription(activity.getString(R.string.ui_vd_mgr_close_all));
    closeAllHeaderBtn.setOnClickListener(v -> confirmCloseAllVds());
    // addHeaderAction 总是插在 × 左侧，先放关闭所有、再放刷新 → 最终顺序 [关闭所有] [刷新] [×]
    dialog.addHeaderAction(closeAllHeaderBtn);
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
        out = adb.runAdbCmd("echo __D__; dumpsys display; echo __P__; ps -A -o PID,ARGS; echo __S__; "
          + "if [ -d /data/local/tmp/lc_streams ]; then for f in /data/local/tmp/lc_streams/s_*; do "
          + "[ -f \"$f\" ] || continue; echo \"@@$f\"; cat \"$f\" 2>/dev/null; echo; done; fi");
      } catch (Exception ignored) {
        AppLog.ignored(ignored);
      } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) { AppLog.ignored(ignored); }
      }
      final List<VdItem> items = new ArrayList<>();
      final String data = out;
      final java.util.Map<Integer, String> localSessions = VdHolderManager.queryLocalMirroredSessionUuids(dev);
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
        // 解析目标端活跃流记录：pid -> 发起方元数据
        java.util.Map<Integer, StreamOwner> ownerByPid = new java.util.HashMap<>();
        String sPart = LauncherTextUtils.secText(data, "__S__", null);
        StreamOwner curOwner = null;
        for (String rawLine : sPart.split("\\r?\\n", -1)) {
          String line = rawLine.trim();
          if (line.startsWith("@@")) {
            String path = line.substring(2).trim();
            String base = path.substring(path.lastIndexOf('/') + 1);
            int pid = -1;
            if (base.startsWith("s_")) {
              try { pid = Integer.parseInt(base.substring(2)); } catch (Exception ignored) {}
            }
            curOwner = new StreamOwner();
            curOwner.pid = pid;
            if (pid > 0) ownerByPid.put(pid, curOwner);
            continue;
          }
          if (curOwner == null || line.isEmpty()) continue;
          int eq = line.indexOf('=');
          if (eq <= 0) continue;
          String k = line.substring(0, eq).trim();
          String v = line.substring(eq + 1).trim();
          if ("client_id".equals(k)) curOwner.clientId = v;
          else if ("app_pkg".equals(k)) curOwner.appPkg = v;
          else if ("device_name".equals(k)) curOwner.deviceName = v;
        }

        java.util.Set<Integer> mirroredIds = new java.util.HashSet<>();
        java.util.Map<Integer, List<Integer>> displayPids = new java.util.HashMap<>();
        String pPart = LauncherTextUtils.secText(data, "__P__", "__S__");
        for (String l : pPart.split("\\r?\\n")) {
          if (!(l.contains("com.genymobile.scrcpy.Server") || l.contains("ScrcpyLauncher")) || l.contains("CleanUp")) continue;
          Matcher m = Pattern.compile("(?:^|\\s)display_id=(\\d+)(?:\\s|$)").matcher(l);
          if (!m.find()) continue;
          int dispId;
          try { dispId = Integer.parseInt(m.group(1)); } catch (Exception e) { continue; }
          mirroredIds.add(dispId);
          String first = l.trim().split("\\s+")[0];
          if (first.matches("\\d+")) {
            try {
              int pid = Integer.parseInt(first);
              List<Integer> pl = displayPids.get(dispId);
              if (pl == null) { pl = new ArrayList<>(); displayPids.put(dispId, pl); }
              pl.add(pid);
            } catch (Exception ignored) {}
          }
        }
        mirroredIds.addAll(localSessions.keySet());
        String myPkg = AppData.applicationContext.getPackageName();
        String myClientId = VdHolderManager.getControllerClientId();
        for (VdItem it : byId.values()) {
          it.mirrored = mirroredIds.contains(it.id);
          if (!it.mirrored) {
            it.ownerKind = VdItem.OWNER_IDLE;
          } else {
            String localSu = localSessions.get(it.id);
            if (localSu != null) {
              it.ownerKind = VdItem.OWNER_SELF;
              it.sessionUuid = localSu;
            } else {
              StreamOwner rec = null;
              List<Integer> pids = displayPids.get(it.id);
              if (pids != null) {
                for (int pid : pids) {
                  StreamOwner o = ownerByPid.get(pid);
                  if (o != null) { rec = o; break; }
                }
              }
              if (rec == null) {
                it.ownerKind = VdItem.OWNER_OTHER_APP;
                it.ownerDetail = activity.getString(R.string.ui_vd_mgr_owner_unknown);
              } else {
                String appPkg = urlDecode(rec.appPkg);
                String clientId = urlDecode(rec.clientId);
                if (myPkg.equals(appPkg) && (clientId.isEmpty() || myClientId.equals(clientId))) {
                  // 同一安装实例发起但本机会话尚未登记/正在切换：仍按本机处理，可由“＋”直接接管打开投屏页
                  it.ownerKind = VdItem.OWNER_SELF;
                } else if (myPkg.equals(appPkg)) {
                  it.ownerKind = VdItem.OWNER_OTHER_PHONE;
                  String nm = urlDecode(rec.deviceName);
                  it.ownerDetail = activity.getString(R.string.ui_vd_mgr_owner_phone_fmt,
                    nm.isEmpty() ? activity.getString(R.string.ui_vd_mgr_other_phone_tag) : nm);
                } else {
                  it.ownerKind = VdItem.OWNER_OTHER_APP;
                  it.ownerDetail = activity.getString(R.string.ui_vd_mgr_owner_app_fmt,
                    appPkg.isEmpty() ? activity.getString(R.string.ui_vd_mgr_unknown_source) : appPkg);
                }
              }
            }
          }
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

  private static final class StreamOwner {
    int pid;
    String clientId = "", appPkg = "", deviceName = "";
  }

  private static String urlDecode(String s) {
    try {
      return java.net.URLDecoder.decode(s == null ? "" : s, "UTF-8");
    } catch (Exception e) {
      return s == null ? "" : s;
    }
  }

  private static String appNameFromTail(String pkg) {
    int dot = pkg.lastIndexOf('.');
    String s = (dot >= 0 && dot < pkg.length() - 1) ? pkg.substring(dot + 1) : pkg;
    return s.length() > 10 ? pkg : s;
  }

  private void renderVdList(List<VdItem> items) {
    if (listContainer == null) return;
    listContainer.removeAllViews();
    boolean hasResident = false;
    for (VdItem it : items) if (it.holderPkg != null) { hasResident = true; break; }
    if (closeAllHeaderBtn != null) {
      closeAllHeaderBtn.setEnabled(hasResident);
      closeAllHeaderBtn.setAlpha(hasResident ? 1f : 0.4f);
    }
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
      int tagRes;
      if (!it.mirrored) tagRes = R.string.ui_vd_mgr_idle_tag;
      else if (it.ownerKind == VdItem.OWNER_SELF) tagRes = R.string.ui_vd_mgr_self_tag;
      else if (it.ownerKind == VdItem.OWNER_OTHER_PHONE) tagRes = R.string.ui_vd_mgr_other_phone_tag;
      else tagRes = R.string.ui_vd_mgr_other_app_tag;
      tag.setText(tagRes);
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

      String ownerLine = it.ownerDetail;
      if (it.mirrored && it.ownerKind == VdItem.OWNER_SELF && it.sessionUuid != null
          && (ownerLine == null || ownerLine.isEmpty())) {
        ownerLine = activity.getString(R.string.ui_vd_mgr_self_hint);
      }
      if (ownerLine != null && !ownerLine.isEmpty()) {
        TextView ownerTv = new TextView(activity);
        ownerTv.setText(ownerLine);
        ownerTv.setTextSize(11f);
        ownerTv.setTextColor(it.ownerKind == VdItem.OWNER_SELF ? UiTheme.primaryText(activity) : UiTheme.textSecondary(activity));
        ownerTv.setPadding(0, UiTheme.dp(activity, 2f), 0, 0);
        card.addView(ownerTv);
      }

      if (it.holderPkg != null) {
        if (it.mirrored && it.ownerKind == VdItem.OWNER_SELF && it.sessionUuid != null) {
          card.setClickable(true);
          card.setOnClickListener(v -> enterSelfVd(it));
        }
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
        } else if (it.ownerKind == VdItem.OWNER_SELF) {
          if (it.sessionUuid != null) {
            TextView enterBtn = makeVdActionBtn(activity.getString(R.string.ui_vd_mgr_enter), true);
            enterBtn.setOnClickListener(v -> enterSelfVd(it));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(activity, 32f));
            lp.rightMargin = UiTheme.dp(activity, 8f);
            btnRow.addView(enterBtn, lp);
          }
          TextView plusBtn = makeVdActionBtn("＋", true);
          plusBtn.setContentDescription(activity.getString(R.string.ui_vd_mgr_open_cast_page));
          plusBtn.setOnClickListener(v -> doTakeoverVdCast(it));
          LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(activity, 32f));
          lp.rightMargin = UiTheme.dp(activity, 8f);
          btnRow.addView(plusBtn, lp);
        } else {
          TextView takeoverBtn = makeVdActionBtn(activity.getString(R.string.ui_vd_mgr_takeover), true);
          takeoverBtn.setOnClickListener(v -> confirmTakeoverVd(it));
          LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(activity, 32f));
          lp.rightMargin = UiTheme.dp(activity, 8f);
          btnRow.addView(takeoverBtn, lp);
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

  private void enterSelfVd(VdItem it) {
    if (it == null || it.sessionUuid == null) return;
    try { if (sheet != null) sheet.dismiss(); } catch (Exception ignored) {}
    top.saymzx.easycontrol.app.helper.DeviceListAdapter.enterExistingVdCast(activity, device, it.id);
  }

  private void confirmTakeoverVd(VdItem it) {
    if (isClosed() || it == null || it.holderPkg == null) return;
    UiBottomSheetDialog cf = new UiBottomSheetDialog(activity, false)
      .setTitle(activity.getString(R.string.ui_vd_mgr_takeover_title))
      .setSubtitle(it.label + " · ID " + it.id)
      .setCloseVisible(true);
    TextView tv = new TextView(activity);
    String who = it.ownerDetail != null && !it.ownerDetail.isEmpty() ? it.ownerDetail : "";
    tv.setText(who.isEmpty()
      ? activity.getString(R.string.ui_vd_mgr_takeover_msg)
      : activity.getString(R.string.ui_vd_mgr_takeover_msg_who, who));
    tv.setTextSize(13.5f);
    tv.setTextColor(UiTheme.textSecondary(activity));
    int p = UiTheme.dp(activity, 20f);
    tv.setPadding(p, UiTheme.dp(activity, 4f), p, UiTheme.dp(activity, 10f));
    cf.setContentView(tv);
    cf.addButton(activity.getString(R.string.config_conflict_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, (Runnable) null);
    cf.addButton(activity.getString(R.string.ui_vd_mgr_takeover), UiBottomSheetDialog.BUTTON_PRIMARY, () -> {
      try { cf.dismiss(); } catch (Exception ignored) { AppLog.ignored(ignored); }
      doTakeoverVdCast(it);
    });
    cf.show();
  }

  /** 结束占用该屏的旧流（本机旧会话优雅关闭 + 其他来源直接终止 scrcpy 进程），再以原尺寸/PPI 直接镜像接管。 */
  private void doTakeoverVdCast(VdItem it) {
    if (isClosed() || it == null || it.holderPkg == null) return;
    final int vid = it.id;
    final String holderPkg = it.holderPkg;
    try { if (sheet != null) sheet.dismiss(); } catch (Exception ignored) {}
    new Thread(() -> {
      boolean ok = true;
      try {
        top.saymzx.easycontrol.app.client.Client.closeLocalSessionsForDisplay(device.getOriginUuid(), vid);
        try { Thread.sleep(260L); } catch (InterruptedException ignored) {}
        VdHolderManager.killStreamsOnDisplay(device, vid);
      } catch (Exception e) {
        ok = false;
        AppLog.ignored(e);
      }
      final boolean okF = ok;
      activity.runOnUiThread(() -> {
        if (isClosed()) return;
        if (okF) {
          top.saymzx.easycontrol.app.helper.DeviceListAdapter.launchTakeoverVdCast(activity, device, holderPkg, vid);
        } else {
          Toast.makeText(AppData.applicationContext, R.string.ui_dinfo_fail, Toast.LENGTH_SHORT).show();
        }
      });
    }, "lc-takeover-vd").start();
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

  /** 顶部电源图标点击后提供两个处理选项（不是确认按钮）：①关闭所有 APP 再销毁扩展屏；②销毁扩展屏并把 APP 移到主屏。 */
  private void confirmCloseAllVds() {
    if (isClosed() || closeAllHeaderBtn == null || !closeAllHeaderBtn.isEnabled()) return;
    UiBottomSheetDialog cf = new UiBottomSheetDialog(activity, false)
      .setTitle(activity.getString(R.string.ui_vd_mgr_close_all_title))
      .setSubtitle(activity.getString(R.string.ui_vd_mgr_close_all_pick_sub))
      .setCloseVisible(true);
    LinearLayout rows = UiMenuRows.container(activity);
    UiMenuRows.addAction(rows, R.drawable.ui_ic_power, true,
      activity.getString(R.string.ui_vd_mgr_opt_stop_apps),
      activity.getString(R.string.ui_vd_mgr_opt_stop_apps_sub),
      true, false, () -> {
        try { cf.dismiss(); } catch (Exception ignored) { AppLog.ignored(ignored); }
        doCloseAllVds(true);
      });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_home, true,
      activity.getString(R.string.ui_vd_mgr_opt_move_main),
      activity.getString(R.string.ui_vd_mgr_opt_move_main_sub),
      false, false, () -> {
        try { cf.dismiss(); } catch (Exception ignored) { AppLog.ignored(ignored); }
        doCloseAllVds(false);
      });
    cf.setContentView(rows);
    cf.show();
  }

  private void doCloseAllVds(boolean closeApps) {
    new Thread(() -> {
      boolean ok = true;
      int closed = 0;
      try {
        // 先收集各扩展屏上的真实应用任务（后面移回主屏或结束应用都要用）
        List<LauncherBridge.VdTask> vdTasks = LauncherBridge.listAllVdTaskListSync(device);

        // 先优雅断开本机正在镜像扩展屏的投屏会话，避免 holder 释放后触发自动重连又建出新屏
        for (String instanceUuid : top.saymzx.easycontrol.app.client.Client.getActiveInstanceUuids()) {
          Device d = top.saymzx.easycontrol.app.client.Client.getDevice(instanceUuid);
          if (d == null || !device.getOriginUuid().equals(d.getOriginUuid())) continue;
          top.saymzx.easycontrol.app.client.tools.ClientController cc =
            top.saymzx.easycontrol.app.client.Client.getClientController(instanceUuid);
          if (cc != null && cc.getTargetImeDisplayId() > 0) {
            top.saymzx.easycontrol.app.client.Client.sendAction(instanceUuid, "close", null, 0);
          }
        }

        if (closeApps) {
          // 选项一：先结束扩展屏上所有真实 APP（桌面 key 是伪包名，只按真实任务包名 force-stop），再销毁扩展屏
          java.util.Set<String> pkgs = new java.util.LinkedHashSet<>();
          for (LauncherBridge.VdTask t : vdTasks) {
            if (t.pkg != null && t.pkg.matches("[a-zA-Z0-9._]+") && !t.pkg.startsWith(VdHolderManager.LAUNCHER_VD_KEY)) {
              pkgs.add(t.pkg);
            }
          }
          if (!pkgs.isEmpty()) {
            Adb adb = AdbTools.newAdb(device);
            try {
              StringBuilder cmd = new StringBuilder();
              for (String p : pkgs) cmd.append("am force-stop ").append(p).append("; ");
              adb.runAdbCmd(cmd.toString());
            } finally {
              try { adb.close(); } catch (Exception ignored) { AppLog.ignored(ignored); }
            }
          }
          closed = VdHolderManager.releaseAllResidentDisplays(device);
        } else {
          // 选项二：先关闭销毁所有扩展屏，再把 APP 任务显式移到主屏 display 0 提前台继续显示（不杀进程）
          List<Integer> taskIds = new ArrayList<>();
          for (LauncherBridge.VdTask t : vdTasks) if (t.taskId > 0) taskIds.add(t.taskId);
          closed = VdHolderManager.releaseAllResidentDisplays(device);
          Thread.sleep(400L);
          LauncherBridge.moveTasksToMainDisplaySync(device, taskIds);
        }
      } catch (Exception e) {
        ok = false;
        AppLog.ignored(e);
      }
      final boolean okF = ok;
      final int closedF = closed;
      activity.runOnUiThread(() -> {
        if (!isClosed()) {
          Toast.makeText(AppData.applicationContext, okF
            ? activity.getString(closeApps ? R.string.ui_vd_mgr_close_all_done_fmt : R.string.ui_vd_mgr_move_main_done_fmt, closedF)
            : activity.getString(R.string.ui_dinfo_fail), Toast.LENGTH_SHORT).show();
          loadVdList();
        }
      });
    }, "lc-close-all-vds").start();
  }
}
