package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.databinding.DialogQuickSwitchAppBinding;
import top.saymzx.easycontrol.app.databinding.ItemCastAppBinding;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppStore;
import top.saymzx.easycontrol.app.helper.RemoteAppAdmin;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 单应用快速选择/切换底部抽屉：
 * 收藏 / 最近运行 / 所有应用三段 + 关键字筛选（与设备投屏页 APP 列表同一套规则）。
 */
public final class QuickSwitchAppDialog {
  public interface OnAppSelected {
    void onSelected(String pkg, String name);
  }

  private QuickSwitchAppDialog() {
  }

  public static void show(Context context, Device device, boolean overlayWindow, OnAppSelected onSelected) {
    showInternal(context, device, overlayWindow, null, onSelected);
  }

  /** 首页「扩展投屏」融合入口：标题栏右侧带「空扩展屏」紧凑按钮，下方直接是带搜索/收藏/最近的应用列表。 */
  public static void showForExtend(Context context, Device device, boolean overlayWindow,
                                   Runnable onBlankExtend, OnAppSelected onSelected) {
    showInternal(context, device, overlayWindow, onBlankExtend, onSelected);
  }

  private static void showInternal(Context context, Device device, boolean overlayWindow,
                                   final Runnable onBlankExtend, OnAppSelected onSelected) {
    if (context == null || device == null) return;
    final boolean extendEntryMode = onBlankExtend != null;
    // 收藏/最近/APP 配置按真实设备 uuid 存储；当前投屏实例 uuid 是多实例随机值
    final String storeUuid = device.getOriginUuid();
    final LayoutInflater inflater = LayoutInflater.from(context);
    final DialogQuickSwitchAppBinding binding = DialogQuickSwitchAppBinding.inflate(inflater);
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(context, overlayWindow)
      .setTitle(context.getString(extendEntryMode ? R.string.ui_quick_extend_cast : R.string.switch_app_title));

    // 弹窗外框自带标题与背景，内部只保留搜索框与列表区域
    binding.qsTitle.setVisibility(View.GONE);
    binding.getRoot().setBackgroundColor(0);
    int pad = UiTheme.dp(context, 6f);
    binding.getRoot().setPadding(0, pad, 0, 0);

    final Runnable[] reloadAppsRef = new Runnable[1];
    final Runnable[] menuChangedRef = new Runnable[1];

    // 扩展投屏模式：「空扩展屏」做成标题栏右侧内嵌小胶囊按钮（图标+短文字），不再单独占一行；点击直接开启空扩展屏小窗
    if (extendEntryMode) {
      android.widget.LinearLayout pill = new android.widget.LinearLayout(context);
      pill.setOrientation(android.widget.LinearLayout.HORIZONTAL);
      pill.setGravity(android.view.Gravity.CENTER);
      pill.setPadding(UiTheme.dp(context, 10f), UiTheme.dp(context, 6f),
        UiTheme.dp(context, 11f), UiTheme.dp(context, 6f));
      pill.setMinimumHeight(UiTheme.dp(context, 32f));
      pill.setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(context), UiTheme.dp(context, 16f),
        UiTheme.primaryBorder(context), UiTheme.strokePx(context, 1f),
        UiTheme.color(context, R.color.ui_ripple_neutral)));
      pill.setContentDescription(context.getString(R.string.ui_extend_blank_btn));

      android.widget.ImageView iconIv = new android.widget.ImageView(context);
      iconIv.setImageResource(R.drawable.ui_ic_extend);
      iconIv.setColorFilter(UiTheme.primaryText(context));
      iconIv.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
      android.widget.LinearLayout.LayoutParams ivLp = new android.widget.LinearLayout.LayoutParams(
        UiTheme.dp(context, 15f), UiTheme.dp(context, 15f));
      ivLp.setMarginEnd(UiTheme.dp(context, 5f));
      pill.addView(iconIv, ivLp);

      android.widget.TextView labelTv = new android.widget.TextView(context);
      labelTv.setText(R.string.ui_extend_blank_btn);
      labelTv.setTextSize(12.5f);
      labelTv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
      labelTv.setTextColor(UiTheme.primaryText(context));
      labelTv.setSingleLine(true);
      pill.addView(labelTv);

      pill.setOnClickListener(v -> {
        sheet.dismiss();
        if (onBlankExtend != null) onBlankExtend.run();
      });
      top.saymzx.easycontrol.app.ui.UiButtons.applyPressFeedback(pill, 0.96f);
      sheet.addHeaderAction(pill);
    }

    final List<String> allPackages = new ArrayList<>();
    final Map<String, String> nameOfPkg = new HashMap<>();
    final Set<String> favorites = AppStore.getFavorites(storeUuid);
    final List<AppStore.RecentApp> recents = new ArrayList<>(AppStore.getRecents(storeUuid));
    final Map<String, String> recentNames = new HashMap<>();
    for (AppStore.RecentApp r : recents) {
      if (r.name != null && !r.name.isEmpty()) recentNames.put(r.pkg, r.name);
    }
    final boolean[] appsLoaded = {false};
    final Set<String> residentPkgs = new HashSet<>();

    final Runnable render = () -> {
      String keyword = String.valueOf(binding.qsSearch.getText()).trim().toLowerCase();

      binding.favList.removeAllViews();
      int favShown = 0;
      for (String pkg : favorites) {
        if (!matches(pkg, keyword, nameOfPkg, recentNames)) continue;
        binding.favList.addView(appRow(inflater, context, sheet, storeUuid, pkg,
          resolveName(pkg, nameOfPkg, recentNames), favorites, onSelected,
          device, extendEntryMode, residentPkgs,
          () -> { if (menuChangedRef[0] != null) menuChangedRef[0].run(); }));
        favShown++;
      }
      binding.favHeader.setVisibility(favShown == 0 ? View.GONE : View.VISIBLE);
      styleHeader(context, binding.favHeader, R.color.ui_primary);

      binding.recentList.removeAllViews();
      int recentShown = 0;
      for (AppStore.RecentApp r : recents) {
        if (!matches(r.pkg, keyword, nameOfPkg, recentNames)) continue;
        String name = (r.name == null || r.name.isEmpty()) ? resolveName(r.pkg, nameOfPkg, recentNames) : r.name;
        binding.recentList.addView(appRow(inflater, context, sheet, storeUuid, r.pkg,
          name, favorites, onSelected,
          device, extendEntryMode, residentPkgs,
          () -> { if (menuChangedRef[0] != null) menuChangedRef[0].run(); }));
        recentShown++;
      }
      binding.recentHeader.setVisibility(View.VISIBLE);
      styleHeader(context, binding.recentHeader, R.color.ui_text_secondary);
      binding.recentEmpty.setVisibility(recentShown == 0 ? View.VISIBLE : View.GONE);

      binding.allList.removeAllViews();
      int allShown = 0;
      for (String pkg : allPackages) {
        if (!matches(pkg, keyword, nameOfPkg, recentNames)) continue;
        binding.allList.addView(appRow(inflater, context, sheet, storeUuid, pkg,
          resolveName(pkg, nameOfPkg, recentNames), favorites, onSelected,
          device, extendEntryMode, residentPkgs,
          () -> { if (menuChangedRef[0] != null) menuChangedRef[0].run(); }));
        allShown++;
      }
      binding.allHeader.setVisibility(allShown == 0 ? View.GONE : View.VISIBLE);
      styleHeader(context, binding.allHeader, R.color.ui_text_secondary);

      boolean any = favShown + recentShown + allShown > 0;
      binding.appEmpty.setVisibility((appsLoaded[0] || !keyword.isEmpty()) && !any ? View.VISIBLE : View.GONE);
      binding.loadingHint.setVisibility(appsLoaded[0] ? View.GONE : View.VISIBLE);
    };

    binding.qsSearch.setBackground(UiTheme.round(UiTheme.surfaceSubtle(context), UiTheme.dp(context, 10f)));
    binding.qsSearch.setTextColor(UiTheme.text(context));
    binding.qsSearch.setHintTextColor(UiTheme.textSecondary(context));
    binding.qsSearch.addTextChangedListener(new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      public void onTextChanged(CharSequence s, int start, int before, int count) { render.run(); }
      public void afterTextChanged(Editable s) {}
    });

    binding.getRoot().setFocusableInTouchMode(true);
    binding.getRoot().requestFocus();

    DisplayMetrics dm = context.getResources().getDisplayMetrics();
    boolean landscape = dm.widthPixels > dm.heightPixels;
    int listHeight = landscape
      ? Math.max(UiTheme.dp(context, 96f), Math.min(UiTheme.dp(context, 280f), (int) (dm.heightPixels * 0.40f)))
      : Math.min((int) (dm.heightPixels * 0.46f), UiTheme.dp(context, 360f));
    ViewGroup.LayoutParams scrollLp = binding.qsScroll.getLayoutParams();
    scrollLp.height = listHeight;
    binding.qsScroll.setLayoutParams(scrollLp);

    menuChangedRef[0] = () -> {
      favorites.clear();
      favorites.addAll(AppStore.getFavorites(storeUuid));
      recents.clear();
      recents.addAll(AppStore.getRecents(storeUuid));
      recentNames.clear();
      for (AppStore.RecentApp r : recents) recentNames.put(r.pkg, r.name);
      if (extendEntryMode) {
        RemoteAppAdmin.queryResidentAsync(device, pkgs -> {
          if (!sheet.isShowing()) return;
          residentPkgs.clear();
          residentPkgs.addAll(pkgs);
          render.run();
        });
      }
      render.run();
    };

    sheet.setContentView(binding.getRoot());
    render.run();
    sheet.show();

    reloadAppsRef[0] = () -> AdbTools.getAppList(device, output -> {
      if (!sheet.isShowing()) return;
      appsLoaded[0] = true;
      if (output == null) {
        Toast.makeText(context, R.string.toast_get_apps_fail, Toast.LENGTH_SHORT).show();
        render.run();
        return;
      }
      allPackages.clear();
      nameOfPkg.clear();
      for (String line : output.split("\\r?\\n")) {
        String t = line.trim();
        if (!t.startsWith("APP|")) continue;
        // 兼容新版 5 段格式 APP|包名|名称|版本|大小，按 -1 拆分确保 parts[2] 仅为应用名
        String[] parts = t.split("\\|", -1);
        if (parts.length < 2) continue;
        String pkg = parts[1].trim();
        if (pkg.isEmpty() || allPackages.contains(pkg)) continue;
        allPackages.add(pkg);
        nameOfPkg.put(pkg, parts.length >= 3 ? parts[2].trim() : "");
      }
      Collections.sort(allPackages);
      if (allPackages.isEmpty()) {
        Toast.makeText(context, R.string.toast_get_apps_empty, Toast.LENGTH_SHORT).show();
      }
      render.run();
    });
    reloadAppsRef[0].run();
    if (extendEntryMode) {
      RemoteAppAdmin.queryResidentAsync(device, pkgs -> {
        if (!sheet.isShowing()) return;
        residentPkgs.clear();
        residentPkgs.addAll(pkgs);
        render.run();
      });
    }
  }

  private static android.app.Activity findActivity(android.content.Context ctx) {
    while (ctx instanceof android.content.ContextWrapper) {
      if (ctx instanceof android.app.Activity) return (android.app.Activity) ctx;
      android.content.Context base = ((android.content.ContextWrapper) ctx).getBaseContext();
      if (base == ctx) break;
      ctx = base;
    }
    return null;
  }

  private static void styleHeader(Context context, android.widget.TextView tv, int colorRes) {
    tv.setTextColor(context.getResources().getColor(colorRes));
    tv.setTextSize(13f);
  }

  private static boolean matches(String pkg, String keyword, Map<String, String> nameOfPkg,
                                 Map<String, String> recentNames) {
    if (keyword.isEmpty()) return true;
    if (pkg.toLowerCase().contains(keyword)) return true;
    String name = nameOfPkg.get(pkg);
    if (name != null && name.toLowerCase().contains(keyword)) return true;
    String recentName = recentNames.get(pkg);
    return recentName != null && recentName.toLowerCase().contains(keyword);
  }

  private static String resolveName(String pkg, Map<String, String> nameOfPkg, Map<String, String> recentNames) {
    String name = nameOfPkg.get(pkg);
    if (name == null || name.isEmpty()) name = recentNames.get(pkg);
    if (name == null || name.isEmpty()) name = pkg;
    int paren = name.indexOf("  (");
    if (paren > 0) name = name.substring(0, paren);
    return name;
  }

  private static View appRow(LayoutInflater inflater, Context context, UiBottomSheetDialog sheet,
                             String storeUuid, String pkg, String displayName, Set<String> favorites,
                             OnAppSelected onSelected, Device device, boolean extendMode,
                             Set<String> residentPkgs, Runnable onMenuChanged) {
    ItemCastAppBinding row = ItemCastAppBinding.inflate(inflater);
    String name = displayName == null || displayName.isEmpty() ? pkg : displayName;
    row.appName.setText(name);
    row.appName.setTextColor(UiTheme.text(context));
    row.appName.setTextSize(14f);
    boolean resident = extendMode && residentPkgs != null && residentPkgs.contains(pkg);
    row.appPackage.setText(resident ? pkg + "  ·  " + context.getString(R.string.cast_resident_badge) : pkg);
    row.appPackage.setTextColor(UiTheme.textSecondary(context));
    row.appPackage.setTextSize(12f);
    row.appMetaRow.setVisibility(View.GONE); // 快速切换弹窗保持紧凑两行布局

    boolean hasCfg = AppStore.hasConfig(storeUuid, pkg);
    row.appCfgMark.setVisibility(hasCfg ? View.VISIBLE : View.GONE);
    if (hasCfg) {
      row.appCfgMark.setText(R.string.cast_cfg_mark);
      row.appCfgMark.setTextColor(UiTheme.primary(context));
      row.appCfgMark.setTextSize(11f);
      row.appCfgMark.setBackground(UiTheme.round(UiTheme.primarySoft(context), UiTheme.dp(context, 7f)));
    }

    row.appFavStar.setVisibility(favorites.contains(pkg) ? View.VISIBLE : View.GONE);
    row.appFavStar.setColorFilter(0xFFF59E0B);
    row.getRoot().setBackground(UiTheme.ripple(UiTheme.surface(context), UiTheme.dp(context, 10f),
      UiTheme.color(context, R.color.ui_ripple_neutral)));

    // 与控制台主应用列表一致的中性细边底 + 包名哈希彩色首字图标（覆盖主页「单应用」与投屏菜单切换 APP 入口）
    top.saymzx.easycontrol.app.ui.AppLetterIcon.apply(row.appIcon, row.appIconLetter, row.appIconBg, pkg, name);

    row.getRoot().setOnClickListener(v -> {
      sheet.dismiss();
      if (onSelected != null) onSelected.onSelected(pkg, name);
    });
    if (extendMode && device != null) {
      // 首页融合弹框：行尾 ⋮ 接完整应用管理菜单（驻留停止/收藏/独立配置/导出APK/安装到本机）
      row.appMore.setVisibility(View.VISIBLE);
      row.appMore.setBackground(UiTheme.rippleBorderless(UiTheme.color(context, R.color.ui_ripple_neutral)));
      row.appMore.setColorFilter(UiTheme.textSecondary(context));
      row.appMore.setOnClickListener(v -> {
        android.app.Activity act = findActivity(context);
        if (act != null) RemoteAppAdmin.showAppMenu(act, device, pkg, name, residentPkgs, onMenuChanged);
      });
    } else {
      // 非首页投屏快捷切换场景不挂死图标，隐藏无响应的 ⋮
      row.appMore.setVisibility(View.GONE);
    }
    return row.getRoot();
  }
}
