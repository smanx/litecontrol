package top.saymzx.easycontrol.app.helper;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import top.saymzx.easycontrol.app.DeviceDetailActivity;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.entity.CastMode;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.databinding.ItemCastAppBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.scrcpy.VdHolderManager;
import top.saymzx.easycontrol.app.ui.AppLetterIcon;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiMenuRows;
import top.saymzx.easycontrol.app.ui.UiProgressDialog;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 被控端应用 / APK 管理公共能力（供首页卡片 ⋮ 菜单与首页「扩展投屏」弹框共用）：
 * - 安装 APK 到被控：本地 APK 文件 或 主控已安装第三方应用推送安装。
 * - APP 管理菜单：结束后台驻留、收藏、应用独立参数配置、重置独立配置、复制包名、导出 APK 到主控、安装 APK 到主控本机。
 * - 后台驻留虚拟屏管理：查询与停止常驻 holder 上的应用。
 * Activity result 由 MainActivity -> DeviceListAdapter.handleActivityResult 转发到本类处理。
 */
public final class RemoteAppAdmin {
  public static final int REQ_INSTALL_APK_TO_TARGET = 7101;
  public static final int REQ_EXPORT_APK_TO_LOCAL = 7102;

  private static Device pendingInstallDevice;
  private static Device pendingExportDevice;
  private static String pendingExportPkg;
  private static File pendingLocalInstallFile;

  public interface ResidentCallback {
    void onResult(Set<String> pkgs);
  }

  private RemoteAppAdmin() {}

  private static String str(int resId) {
    return AppData.applicationContext.getString(resId);
  }

  // ===== 后台驻留查询与停止 =====
  public static void queryResidentAsync(Device device, ResidentCallback cb) {
    if (device == null) {
      cb.onResult(new HashSet<>());
      return;
    }
    new Thread(() -> {
      Set<String> pkgs;
      try {
        pkgs = new HashSet<>(VdHolderManager.queryResidentPackages(device));
      } catch (Exception e) {
        pkgs = new HashSet<>();
      }
      final Set<String> result = pkgs;
      AppData.uiHandler.post(() -> cb.onResult(result));
    }, "lc-query-resident").start();
  }

  /** 仅释放常驻虚拟屏、不结束应用（任务退回主屏继续后台运行）。 */
  public static void releaseResidentOnly(Activity activity, Device device, String pkg, ResidentCallback onDone) {
    new Thread(() -> {
      boolean ok = true;
      try {
        VdHolderManager.releaseResidentDisplay(device, pkg, false);
      } catch (Exception e) {
        ok = false;
      }
      final boolean success = ok;
      AppData.uiHandler.post(() -> {
        if (activity != null && (activity.isFinishing() || activity.isDestroyed())) return;
        Toast.makeText(activity, success ? R.string.toast_resident_released_only : R.string.toast_get_apps_fail,
          Toast.LENGTH_SHORT).show();
        if (onDone != null) queryResidentAsync(device, onDone);
      });
    }, "lc-release-resident-only").start();
  }

  /** 用户显式点击「结束后台运行并关闭应用」：释放常驻虚拟屏并 force-stop 应用。 */
  public static void stopResidentApp(Activity activity, Device device, String pkg, ResidentCallback onDone) {
    new Thread(() -> {
      boolean ok = true;
      try {
        VdHolderManager.releaseResidentDisplay(device, pkg, true);
      } catch (Exception e) {
        ok = false;
      }
      final boolean success = ok;
      AppData.uiHandler.post(() -> {
        if (activity != null && (activity.isFinishing() || activity.isDestroyed())) return;
        Toast.makeText(activity, success ? R.string.toast_resident_stopped : R.string.toast_get_apps_fail,
          Toast.LENGTH_SHORT).show();
        if (onDone != null) queryResidentAsync(device, onDone);
      });
    }, "lc-stop-resident").start();
  }

  /** 首页卡片菜单「后台驻留应用」：列出当前驻留应用，点击行即可结束后台驻留。 */
  public static void showResidentManagerSheet(Activity activity, Device device) {
    UiProgressDialog loading = new UiProgressDialog(activity, activity.getString(R.string.ui_resident_apps_manage))
      .setIndeterminate(activity.getString(R.string.loading_text));
    loading.show();
    queryResidentAsync(device, pkgs -> {
      try { loading.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      if (activity.isFinishing() || activity.isDestroyed()) return;
      UiBottomSheetDialog sheet = new UiBottomSheetDialog(activity, false)
        .setTitle(activity.getString(R.string.ui_resident_apps_manage))
        .setSubtitle(device.name);
      if (pkgs.isEmpty()) {
        TextView tv = new TextView(activity);
        tv.setText(R.string.ui_resident_apps_empty);
        tv.setTextColor(UiTheme.textSecondary(activity));
        tv.setTextSize(13.5f);
        tv.setGravity(Gravity.CENTER);
        int ph = UiTheme.dp(activity, 24f);
        tv.setPadding(ph, ph, ph, ph);
        sheet.setContentView(tv);
      } else {
        LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (String pkg : pkgs) {
          final String targetPkg = pkg;
          UiMenuRows.addAction(rows, R.drawable.ui_ic_power, false, pkg,
            activity.getString(R.string.ui_resident_stop_hint), false, false, () -> {
              sheet.dismiss();
              releaseResidentOnly(activity, device, targetPkg, null);
            });
        }
        sheet.setContentView(rows);
      }
      sheet.show();
    });
  }

  // ===== 安装 APK 到被控 =====
  public static void showInstallSourceSheet(Activity activity, Device device, Runnable onInstalled) {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(activity, false)
      .setTitle(activity.getString(R.string.ui_console_install_title));
    LinearLayout rows = UiMenuRows.container(activity);
    UiMenuRows.addAction(rows, R.drawable.ui_ic_upload, false,
      activity.getString(R.string.install_from_file), null, false, true, () -> {
        sheet.dismiss();
        pickApkFileToTarget(activity, device);
      });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_apps, false,
      activity.getString(R.string.install_from_local_app), null, false, true, () -> {
        sheet.dismiss();
        showLocalAppPicker(activity, device, onInstalled);
      });
    sheet.setContentView(rows);
    sheet.show();
  }

  private static void pickApkFileToTarget(Activity activity, Device device) {
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("application/vnd.android.package-archive");
    try {
      pendingInstallDevice = device;
      activity.startActivityForResult(intent, REQ_INSTALL_APK_TO_TARGET);
    } catch (Exception e) {
      Toast.makeText(activity, R.string.toast_no_file_picker, Toast.LENGTH_SHORT).show();
    }
  }

  private static void showLocalAppPicker(Activity activity, Device device, Runnable onInstalled) {
    PackageManager pm = activity.getPackageManager();
    List<ApplicationInfo> infos = pm.getInstalledApplications(PackageManager.GET_META_DATA);
    final List<String> packages = new ArrayList<>();
    final java.util.Map<String, String> labelOfPkg = new java.util.HashMap<>();
    final java.util.Map<String, String> pathOfPkg = new java.util.HashMap<>();
    for (ApplicationInfo info : infos) {
      if (info.sourceDir == null) continue;
      if ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
      packages.add(info.packageName);
      labelOfPkg.put(info.packageName, String.valueOf(pm.getApplicationLabel(info)));
      pathOfPkg.put(info.packageName, info.sourceDir);
    }
    if (packages.isEmpty()) {
      Toast.makeText(activity, R.string.toast_local_apps_empty, Toast.LENGTH_SHORT).show();
      return;
    }
    Collections.sort(packages, (a, c) -> labelOfPkg.get(a).compareToIgnoreCase(labelOfPkg.get(c)));

    UiBottomSheetDialog sheet = new UiBottomSheetDialog(activity, false)
      .setTitle(activity.getString(R.string.ui_console_install_title))
      .setSubtitle(activity.getString(R.string.install_from_local_app));

    LinearLayout wrapper = new LinearLayout(activity);
    wrapper.setOrientation(LinearLayout.VERTICAL);
    wrapper.setPadding(UiTheme.dp(activity, 14f), 0, UiTheme.dp(activity, 14f), UiTheme.dp(activity, 12f));

    LinearLayout searchBar = new LinearLayout(activity);
    searchBar.setOrientation(LinearLayout.HORIZONTAL);
    searchBar.setGravity(Gravity.CENTER_VERTICAL);
    searchBar.setBackground(UiTheme.round(UiTheme.surfaceSubtle(activity), UiTheme.dp(activity, 10f)));
    searchBar.setPadding(UiTheme.dp(activity, 12f), 0, UiTheme.dp(activity, 12f), 0);
    ImageView searchIcon = new ImageView(activity);
    searchIcon.setImageResource(R.drawable.ui_ic_search);
    searchIcon.setColorFilter(UiTheme.textSecondary(activity));
    searchBar.addView(searchIcon, new LinearLayout.LayoutParams(UiTheme.dp(activity, 18f), UiTheme.dp(activity, 18f)));
    EditText search = new EditText(activity);
    search.setBackground(null);
    search.setSingleLine(true);
    search.setHint(R.string.ui_console_search_local_hint);
    search.setTextSize(14f);
    search.setTextColor(UiTheme.text(activity));
    search.setHintTextColor(UiTheme.textSecondary(activity));
    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, UiTheme.dp(activity, 42f), 1f);
    sLp.setMarginStart(UiTheme.dp(activity, 8f));
    search.setLayoutParams(sLp);
    searchBar.addView(search);
    LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    sbLp.bottomMargin = UiTheme.dp(activity, 8f);
    wrapper.addView(searchBar, sbLp);

    RecyclerView rv = new RecyclerView(activity);
    rv.setLayoutManager(new LinearLayoutManager(activity));
    rv.setNestedScrollingEnabled(false);
    wrapper.addView(rv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(activity, 340f)));

    final List<String> filtered = new ArrayList<>(packages);
    final java.util.Map<String, Drawable> iconOfPkg = new java.util.HashMap<>();
    final RecyclerView.Adapter<SimpleRowVH> adapter = new RecyclerView.Adapter<SimpleRowVH>() {
      @NonNull @Override public SimpleRowVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemCastAppBinding row = ItemCastAppBinding.inflate(android.view.LayoutInflater.from(parent.getContext()), parent, false);
        row.getRoot().setBackground(UiTheme.ripple(UiTheme.surface(activity), UiTheme.dp(activity, 10f),
          UiTheme.color(activity, R.color.ui_ripple_neutral)));
        row.appMore.setVisibility(View.GONE);
        row.appFavStar.setVisibility(View.GONE);
        row.appMetaRow.setVisibility(View.GONE);
        return new SimpleRowVH(row);
      }
      @Override public void onBindViewHolder(@NonNull SimpleRowVH holder, int position) {
        String pkg = filtered.get(position);
        String label = labelOfPkg.get(pkg);
        holder.row.appName.setText(label);
        holder.row.appPackage.setText(pkg);
        bindLocalAppIcon(activity, holder.row, pm, pkg, label, iconOfPkg);
        holder.row.getRoot().setOnClickListener(v -> {
          String apkPath = pathOfPkg.get(pkg);
          sheet.dismiss();
          if (apkPath == null) return;
          File apkFile = new File(apkPath);
          try { installApkStream(activity, device, new FileInputStream(apkFile), apkFile.length(), onInstalled); }
          catch (Exception e) {
            UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.toast_install_apk_fail),
              AdbTools.describeError(e, null));
          }
        });
      }
      @Override public int getItemCount() { return filtered.size(); }
    };
    rv.setAdapter(adapter);

    search.addTextChangedListener(new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      @Override public void afterTextChanged(Editable s) {}
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
        String kw = s.toString().trim().toLowerCase();
        filtered.clear();
        for (String pkg : packages) {
          String label = labelOfPkg.get(pkg);
          if (kw.isEmpty() || pkg.toLowerCase().contains(kw) || (label != null && label.toLowerCase().contains(kw))) {
            filtered.add(pkg);
          }
        }
        adapter.notifyDataSetChanged();
      }
    });

    sheet.setContentView(wrapper);
    sheet.show();
  }

  // 本地应用选择行显示真实应用图标；取不到图标时才退回首字母占位
  private static void bindLocalAppIcon(Activity activity, ItemCastAppBinding row, PackageManager pm,
                                       String pkg, String label, java.util.Map<String, Drawable> iconCache) {
    Drawable icon = iconCache.get(pkg);
    if (icon == null) {
      try { icon = pm.getApplicationIcon(pkg); } catch (Throwable ignored) {}
      if (icon != null) iconCache.put(pkg, icon);
    }
    if (icon != null) {
      int iconPx = UiTheme.dp(activity, 38f);
      ViewGroup.LayoutParams ilp = row.appIcon.getLayoutParams();
      if (ilp != null && (ilp.width != iconPx || ilp.height != iconPx)) {
        ilp.width = iconPx;
        ilp.height = iconPx;
        row.appIcon.setLayoutParams(ilp);
      }
      row.appIcon.setImageTintList(null);
      row.appIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
      row.appIcon.setImageDrawable(icon);
      row.appIcon.setVisibility(View.VISIBLE);
      row.appIconLetter.setVisibility(View.GONE);
      row.appIconBg.setPadding(0, 0, 0, 0);
      row.appIconBg.setBackgroundColor(android.graphics.Color.TRANSPARENT);
    } else {
      int iconPx = UiTheme.dp(activity, 22f);
      ViewGroup.LayoutParams ilp = row.appIcon.getLayoutParams();
      if (ilp != null && (ilp.width != iconPx || ilp.height != iconPx)) {
        ilp.width = iconPx;
        ilp.height = iconPx;
        row.appIcon.setLayoutParams(ilp);
      }
      AppLetterIcon.apply(row.appIcon, row.appIconLetter, row.appIconBg, pkg, label);
    }
  }

  private static final class SimpleRowVH extends RecyclerView.ViewHolder {
    final ItemCastAppBinding row;
    SimpleRowVH(ItemCastAppBinding row) { super(row.getRoot()); this.row = row; }
  }

  private static void applyFileProgress(UiProgressDialog dialog, int[] lastPct, long done, long total) {
    int pct = CacheManager.progressPercent(done, total);
    if (total > 0 && pct == lastPct[0]) return;
    lastPct[0] = pct;
    AppData.uiHandler.post(() -> {
      if (dialog.isShowing()) dialog.setProgress(pct, CacheManager.formatProgress(done, total));
    });
  }

  private static long queryOpenableSize(Activity activity, Uri uri) {
    if (activity == null || uri == null) return -1L;
    long size = -1L;
    try (android.database.Cursor cursor = activity.getContentResolver().query(uri,
      new String[]{android.provider.OpenableColumns.SIZE}, null, null, null)) {
      if (cursor != null && cursor.moveToFirst()) {
        int idx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
        if (idx >= 0 && !cursor.isNull(idx)) size = cursor.getLong(idx);
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (size <= 0) {
      android.content.res.AssetFileDescriptor afd = null;
      try {
        afd = activity.getContentResolver().openAssetFileDescriptor(uri, "r");
        if (afd != null && afd.getLength() > 0) size = afd.getLength();
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      finally { if (afd != null) try { afd.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
    }
    return size;
  }

  private static String buildInstallErrorText(Activity activity, String error) {
    String raw = error == null ? "" : error.trim();
    String low = raw.toLowerCase(java.util.Locale.ROOT);
    boolean timeout = low.contains("timeout") || low.contains("timed out") || low.contains("未响应")
      || low.contains("user_restricted") || low.contains("user restricted") || low.contains("requires user action");
    if (timeout) {
      String hint = activity.getString(R.string.ui_install_timeout_hint);
      return raw.isEmpty() ? hint : hint + "\n\n" + raw;
    }
    if (low.contains("failed to parse apk") || low.contains("failed to load asset path")) {
      return activity.getString(R.string.ui_install_error_invalid_apk);
    }
    String msg = raw;
    java.util.regex.Matcher failure = java.util.regex.Pattern.compile("Failure \\[[^\\]]+\\](?:[:：][^\\r\\n]*)?").matcher(raw);
    if (failure.find()) {
      msg = failure.group().trim();
    } else if (raw.contains("\n")) {
      // pm install 异常堆栈只保留首条有意义的错误行，避免整段堆栈塞进弹框
      for (String line : raw.split("\\r?\\n")) {
        String s = line.trim();
        if (s.contains("Exception") || s.startsWith("Error:") || s.startsWith("Caused by:") || s.startsWith("java.")) {
          msg = s;
          break;
        }
      }
    }
    if (msg.length() > 360) msg = msg.substring(0, 360) + "…";
    return msg.isEmpty() ? activity.getString(R.string.ui_unknown_error) : msg;
  }

  private static void installApkStream(Activity activity, Device device, InputStream is, long totalBytes, Runnable onInstalled) {
    final UiProgressDialog progress = new UiProgressDialog(activity, activity.getString(R.string.device_install_apk));
    progress.setProgress(0, CacheManager.formatProgress(0, totalBytes)).show();
    final int[] lastPct = {-1};
    AdbTools.installApk(device, is, totalBytes,
      (done, total) -> applyFileProgress(progress, lastPct, done, total),
      () -> AppData.uiHandler.post(() -> {
        if (progress.isShowing()) progress.setProgressMessage(100, activity.getString(R.string.ui_install_progress_hint));
      }),
      error -> {
        try { progress.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (error == null || error.isEmpty()) {
          Toast.makeText(activity, R.string.toast_install_apk_success, Toast.LENGTH_SHORT).show();
          if (onInstalled != null) onInstalled.run();
        } else {
          UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.toast_install_apk_fail),
            buildInstallErrorText(activity, error));
        }
      });
  }

  // ===== APP 管理菜单 =====
  public static void showAppMenu(Activity activity, Device device, String pkg, String appName,
                                 Set<String> residentPkgs, Runnable onChanged) {
    showAppMenu(activity, device, pkg, appName, residentPkgs, onChanged, null);
  }

  public static void showAppMenu(Activity activity, Device device, String pkg, String appName, Set<String> residentPkgs, Runnable onChanged, Runnable onMultiSelect) {
    showAppMenu(activity, device, pkg, appName, residentPkgs, onChanged, onMultiSelect, false);
  }

  /** overlayWindow=true 时抽屉以 TYPE_APPLICATION_OVERLAY 悬浮窗类型弹出，确保盖在小窗/其他悬浮窗上层而不是小窗后面。 */
  public static void showAppMenu(Activity activity, Device device, String pkg, String appName, Set<String> residentPkgs, Runnable onChanged, Runnable onMultiSelect, boolean overlayWindow) {
    final String storeUuid = device.getOriginUuid();
    boolean fav = AppStore.getFavorites(storeUuid).contains(pkg);
    boolean hasCfg = AppStore.hasConfig(storeUuid, pkg);
    boolean resident = residentPkgs != null && residentPkgs.contains(pkg);
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(activity, overlayWindow)
      .setTitle(appName != null && !appName.isEmpty() ? appName : pkg).setSubtitle(pkg);
    LinearLayout rows = UiMenuRows.container(activity);

    if (resident) {
      UiMenuRows.addAction(rows, R.drawable.ui_ic_small_win, false,
        activity.getString(R.string.cast_release_resident_display), activity.getString(R.string.cast_release_resident_display_desc),
        false, false, () -> {
          sheet.dismiss();
          releaseResidentOnly(activity, device, pkg, ignored -> { if (onChanged != null) onChanged.run(); });
        });
      UiMenuRows.addAction(rows, R.drawable.ui_ic_power, false,
        activity.getString(R.string.cast_stop_resident), activity.getString(R.string.cast_stop_resident_desc),
        false, false, () -> {
          sheet.dismiss();
          stopResidentApp(activity, device, pkg, ignored -> { if (onChanged != null) onChanged.run(); });
        });
    }

    UiMenuRows.addAction(rows, R.drawable.ui_ic_star, false,
      activity.getString(fav ? R.string.cast_unfavorite : R.string.cast_favorite), null, false, false, () -> {
        sheet.dismiss();
        AppStore.toggleFavorite(storeUuid, pkg);
        if (onChanged != null) onChanged.run();
      });

    if (onMultiSelect != null) {
      UiMenuRows.addAction(rows, R.drawable.ui_ic_apps, false,
        activity.getString(R.string.ui_multi_select_mode), null, false, false, () -> {
          sheet.dismiss();
          onMultiSelect.run();
        });
    }

    UiMenuRows.addAction(rows, R.drawable.ui_ic_clone, false,
      activity.getString(R.string.cast_copy_app_id), null, false, false, () -> {
        sheet.dismiss();
        AppData.clipBoard.setPrimaryClip(ClipData.newPlainText(ClipDescription.MIMETYPE_TEXT_PLAIN, pkg));
        Toast.makeText(activity, R.string.toast_copy, Toast.LENGTH_SHORT).show();
      });

    UiMenuRows.addAction(rows, R.drawable.ui_ic_export_local, false,
      activity.getString(R.string.cast_export_apk), activity.getString(R.string.ui_console_export_desc),
      false, false, () -> {
        sheet.dismiss();
        exportApk(activity, device, pkg);
      });

    UiMenuRows.addAction(rows, R.drawable.ui_ic_install_local, false,
      activity.getString(R.string.cast_install_local), activity.getString(R.string.ui_console_install_local_desc),
      false, false, () -> {
        sheet.dismiss();
        installApkToLocal(activity, device, pkg);
      });

    sheet.setScrollContent(rows, 480f);
    sheet.show();
  }

  /** 多选批量管理菜单：与单应用菜单同款行样式；隐藏复制应用ID，「收藏」「取消收藏」同时显示，导出/安装对全部选中逐个执行。 */
  public static void showMultiAppMenu(Activity activity, Device device, java.util.List<String> selectedPkgs, Runnable onChanged) {
    showMultiAppMenu(activity, device, selectedPkgs, onChanged, false);
  }

  public static void showMultiAppMenu(Activity activity, Device device, java.util.List<String> selectedPkgs, Runnable onChanged, boolean overlayWindow) {
    if (selectedPkgs == null || selectedPkgs.isEmpty()) return;
    final java.util.List<String> snapshot = new java.util.ArrayList<>(selectedPkgs);
    final String storeUuid = device.getOriginUuid();
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(activity, overlayWindow)
      .setTitle(activity.getString(R.string.ui_multi_menu_title, snapshot.size()))
      .setSubtitle(activity.getString(R.string.ui_multi_menu_subtitle))
      .setCloseVisible(true);
    LinearLayout rows = UiMenuRows.container(activity);

    // 两个收藏按钮同时显示，不区分混合选中里谁已收藏
    UiMenuRows.addAction(rows, R.drawable.ui_ic_star, false,
      activity.getString(R.string.cast_favorite), null, false, false, () -> {
        java.util.Set<String> favs = AppStore.getFavorites(storeUuid);
        favs.addAll(snapshot);
        AppStore.setFavorites(storeUuid, favs);
        sheet.dismiss();
        if (onChanged != null) onChanged.run();
      });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_star, false,
      activity.getString(R.string.cast_unfavorite), null, false, false, () -> {
        java.util.Set<String> favs = AppStore.getFavorites(storeUuid);
        for (String p : snapshot) favs.remove(p);
        AppStore.setFavorites(storeUuid, favs);
        sheet.dismiss();
        if (onChanged != null) onChanged.run();
      });

    UiMenuRows.addAction(rows, R.drawable.ui_ic_export_local, false,
      activity.getString(R.string.cast_export_apk), activity.getString(R.string.ui_multi_export_all_desc),
      false, false, () -> {
        sheet.dismiss();
        batchExportApks(activity, device, snapshot, onChanged);
      });

    UiMenuRows.addAction(rows, R.drawable.ui_ic_upload, false,
      activity.getString(R.string.ui_multi_install_remote), activity.getString(R.string.ui_multi_install_remote_desc),
      false, false, () -> {
        sheet.dismiss();
        batchInstallApksToRemote(activity, device, snapshot, onChanged);
      });

    sheet.setScrollContent(rows, 480f);
    sheet.show();
  }

  // 批量导出：把全部选中的 APK 从远端一个个拉到本地 files/exported 目录，不弹 N 次保存框
  private static void batchExportApks(Activity activity, Device device, java.util.List<String> pkgs, Runnable onChanged) {
    final UiProgressDialog progress = new UiProgressDialog(activity, activity.getString(R.string.cast_export_apk))
      .setIndeterminate(activity.getString(R.string.ui_console_exporting));
    progress.show();
    final File dir = new File(activity.getExternalFilesDir(null), "exported");
    if (!dir.exists()) dir.mkdirs();
    final int[] okCount = {0};
    class Step {
      void run(int idx) {
        if (idx >= pkgs.size()) {
          try { progress.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          if (!activity.isFinishing() && !activity.isDestroyed()) {
            Toast.makeText(activity, activity.getString(R.string.ui_multi_batch_export_done, okCount[0], pkgs.size(), dir.getAbsolutePath()),
              Toast.LENGTH_LONG).show();
          }
          if (onChanged != null) onChanged.run();
          return;
        }
        final String pkg = pkgs.get(idx);
        progress.setIndeterminate(activity.getString(R.string.cast_export_apk) + " (" + (idx + 1) + "/" + pkgs.size() + ")\n" + pkg);
        final File out = new File(dir, pkg + ".apk");
        try {
          AdbTools.pullApk(device, pkg, new FileOutputStream(out), ok -> {
            if (ok) okCount[0]++;
            run(idx + 1);
          });
        } catch (Exception e) {
          run(idx + 1);
        }
      }
    }
    new Step().run(0);
  }

  // 批量安装到远端：逐个把选中 APK 拉取到临时文件后通过 pm install -r 安装到被控端，失败单个跳过继续下一个
  private static void batchInstallApksToRemote(Activity activity, Device device, java.util.List<String> pkgs, Runnable onChanged) {
    final UiProgressDialog progress = new UiProgressDialog(activity, activity.getString(R.string.ui_multi_install_remote))
      .setIndeterminate("");
    progress.show();
    final File tmpDir = new File(activity.getCacheDir(), "batch_install");
    if (!tmpDir.exists()) tmpDir.mkdirs();
    final int[] okCount = {0};
    final int[] failCount = {0};
    class Step {
      void run(int idx) {
        if (idx >= pkgs.size()) {
          try { progress.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          if (!activity.isFinishing() && !activity.isDestroyed()) {
            Toast.makeText(activity, activity.getString(R.string.ui_multi_batch_install_done, okCount[0], failCount[0]),
              Toast.LENGTH_LONG).show();
          }
          if (onChanged != null) onChanged.run();
          return;
        }
        final String pkg = pkgs.get(idx);
        progress.setIndeterminate(activity.getString(R.string.ui_multi_install_remote) + " (" + (idx + 1) + "/" + pkgs.size() + ")\n" + pkg);
        final File tmp = new File(tmpDir, pkg + "_" + idx + ".apk");
        try {
          AdbTools.pullApk(device, pkg, new FileOutputStream(tmp), pulled -> {
            if (!pulled) {
              failCount[0]++;
              tmp.delete();
              run(idx + 1);
              return;
            }
            FileInputStream fis = null;
            try {
              fis = new FileInputStream(tmp);
            } catch (Exception e) {
              failCount[0]++;
              tmp.delete();
              run(idx + 1);
              return;
            }
            final FileInputStream in = fis;
            AdbTools.installApk(device, in, ok -> {
              try { in.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
              tmp.delete();
              if (ok) okCount[0]++; else failCount[0]++;
              run(idx + 1);
            });
          });
        } catch (Exception e) {
          failCount[0]++;
          run(idx + 1);
        }
      }
    }
    new Step().run(0);
  }

  private static void exportApk(Activity activity, Device device, String pkg) {
    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("application/vnd.android.package-archive");
    intent.putExtra(Intent.EXTRA_TITLE, pkg + ".apk");
    try {
      pendingExportDevice = device;
      pendingExportPkg = pkg;
      activity.startActivityForResult(intent, REQ_EXPORT_APK_TO_LOCAL);
    } catch (Exception e) {
      Toast.makeText(activity, R.string.toast_no_file_picker, Toast.LENGTH_SHORT).show();
    }
  }

  private static void installApkToLocal(Activity activity, Device device, String pkg) {
    final UiProgressDialog progress = new UiProgressDialog(activity, activity.getString(R.string.cast_install_local));
    progress.setProgress(0, "").show();
    final int[] lastPct = {-1};
    File dir = new File(activity.getExternalFilesDir(null), "exported");
    if (!dir.exists()) dir.mkdirs();
    final File apkFile = new File(dir, pkg + ".apk");
    try {
      AdbTools.pullApk(device, pkg, new FileOutputStream(apkFile),
        (done, total) -> applyFileProgress(progress, lastPct, done, total), error -> AppData.uiHandler.post(() -> {
        try { progress.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (error != null && !error.isEmpty()) {
          UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.ui_install_local_failed_title), error);
          return;
        }
        pendingLocalInstallFile = apkFile;
        if (!LocalApkInstaller.canRequestPackageInstalls(activity)) {
          if (LocalApkInstaller.requestInstallPermission(activity, LocalApkInstaller.REQUEST_ALLOW_INSTALL)) {
            Toast.makeText(activity, R.string.ui_update_allow_install_hint, Toast.LENGTH_LONG).show();
          } else {
            pendingLocalInstallFile = null;
            UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.ui_install_local_failed_title),
              activity.getString(R.string.toast_install_local_fail));
          }
          return;
        }
        if (LocalApkInstaller.install(activity, apkFile)) {
          Toast.makeText(activity, R.string.toast_install_local_started, Toast.LENGTH_SHORT).show();
        } else {
          pendingLocalInstallFile = null;
          UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.ui_install_local_failed_title),
            activity.getString(R.string.toast_install_local_fail));
        }
      }));
    } catch (Exception e) {
      progress.dismiss();
      UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.ui_install_local_failed_title),
        AdbTools.describeError(e, null));
    }
  }

  /** 处理来自 MainActivity.onActivityResult 的安装/导出/本地安装回调；返回 true 表示已接管。 */
  public static boolean handleActivityResult(Activity activity, int requestCode, int resultCode, Intent data) {
    if (requestCode == LocalApkInstaller.REQUEST_ALLOW_INSTALL) {
      File file = pendingLocalInstallFile;
      if (file == null) return true;
      if (!LocalApkInstaller.canRequestPackageInstalls(activity)) {
        Toast.makeText(activity, R.string.ui_update_allow_install_hint, Toast.LENGTH_LONG).show();
        return true;
      }
      if (LocalApkInstaller.install(activity, file)) {
        Toast.makeText(activity, R.string.toast_install_local_started, Toast.LENGTH_SHORT).show();
      } else {
        pendingLocalInstallFile = null;
        UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.ui_install_local_failed_title),
          activity.getString(R.string.toast_install_local_fail));
      }
      return true;
    }
    if (requestCode == LocalApkInstaller.REQUEST_INSTALL_LOCAL) {
      File file = pendingLocalInstallFile;
      pendingLocalInstallFile = null;
      if (file != null && LocalApkInstaller.isSuccess(resultCode, data)) {
        CacheManager.delete(file);
        Toast.makeText(activity, R.string.toast_install_local_cleaned, Toast.LENGTH_SHORT).show();
      } else {
        Toast.makeText(activity, R.string.toast_install_local_kept, Toast.LENGTH_SHORT).show();
      }
      return true;
    }
    if (requestCode == REQ_INSTALL_APK_TO_TARGET) {
      final Device dev = pendingInstallDevice;
      pendingInstallDevice = null;
      if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || dev == null) return true;
      try {
        Uri srcUri = data.getData();
        long size = queryOpenableSize(activity, srcUri);
        InputStream is = activity.getContentResolver().openInputStream(srcUri);
        installApkStream(activity, dev, is, size, null);
      } catch (Exception e) {
        UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.toast_install_apk_fail),
          AdbTools.describeError(e, null));
      }
      return true;
    }
    if (requestCode == REQ_EXPORT_APK_TO_LOCAL) {
      if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
        pendingExportDevice = null;
        pendingExportPkg = null;
        return true;
      }
      final Device dev = pendingExportDevice;
      final String pkg = pendingExportPkg;
      pendingExportDevice = null;
      pendingExportPkg = null;
      if (dev == null || pkg == null) return true;
      Uri docUri = data.getData();
      final UiProgressDialog progress = new UiProgressDialog(activity, activity.getString(R.string.cast_export_apk));
      progress.setProgress(0, "").show();
      final int[] lastPct = {-1};
      try {
        AdbTools.pullApk(dev, pkg, activity.getContentResolver().openOutputStream(docUri),
          (done, total) -> applyFileProgress(progress, lastPct, done, total), error -> AppData.uiHandler.post(() -> {
          try { progress.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          if (error == null || error.isEmpty()) {
            Toast.makeText(activity, R.string.toast_export_apk_success, Toast.LENGTH_SHORT).show();
          } else {
            UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.toast_export_apk_fail), error);
          }
        }));
      } catch (Exception e) {
        progress.dismiss();
        UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.toast_export_apk_fail),
          AdbTools.describeError(e, null));
      }
      return true;
    }
    return false;
  }
}
