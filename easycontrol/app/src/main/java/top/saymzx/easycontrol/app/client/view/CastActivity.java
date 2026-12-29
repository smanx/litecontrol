package top.saymzx.easycontrol.app.client.view;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import top.saymzx.easycontrol.app.DeviceDetailActivity;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.databinding.ActivityCastBinding;
import top.saymzx.easycontrol.app.databinding.ItemCastAppBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.CastMode;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppStore;
import top.saymzx.easycontrol.app.helper.CacheManager;
import top.saymzx.easycontrol.app.helper.LocalApkInstaller;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiMenuRows;
import top.saymzx.easycontrol.app.ui.UiProgressDialog;
import top.saymzx.easycontrol.app.ui.UiSegmentedControl;
import top.saymzx.easycontrol.app.ui.UiTheme;
import top.saymzx.easycontrol.app.ui.UiScreen;
import top.saymzx.easycontrol.app.ui.UiTopBar;

/**
 * 设备控制台（投屏入口 + 单应用列表）：P2 重设计。
 * - 顶部 UiTopBar：返回、设备名与地址副标题、安装 APP、修改设备设置。
 * - 单 RecyclerView（ConcatAdapter：头部卡片 + 应用列表），整页一起滚动，RecyclerView 复用避免全量 inflate 卡顿。
 * - 头部：镜像 / 空扩展屏并排大卡 + 搜索框 + 分段控件（全部 / 收藏 / 最近）。
 * - APP 行：统一浅蓝图标底、独立配置软蓝 pill、收藏星标、右侧 ⋮ 或长按弹底部抽屉菜单。
 */
public class CastActivity extends top.saymzx.easycontrol.app.ui.LcActivity {
  private static final int REQUEST_EXPORT_APK = 1002;
  private static final int REQUEST_INSTALL_APK = 1003;
  private static final int TAB_ALL = 0, TAB_FAV = 1, TAB_RECENT = 2;

  private ActivityCastBinding b;
  private UiTopBar topBar;
  private UiSegmentedControl tabs;
  private Device device;
  private String deviceName;

  private final List<String> allPackages = new ArrayList<>();
  private final Map<String, String> nameOfPkg = new HashMap<>();
  private final Map<String, String> versionOfPkg = new HashMap<>();
  private final Map<String, String> sizeTextOfPkg = new HashMap<>();
  private final List<String> visiblePkgs = new ArrayList<>();
  private final List<AppStore.RecentApp> cachedRecents = new ArrayList<>();
  private final Map<String, String> cachedRecentNames = new HashMap<>();
  private Set<String> cachedFavorites = new HashSet<>();

  private boolean appsLoaded = false;
  private boolean loadingApps = false;
  private boolean loadFailed = false;
  private int selectedTab = TAB_ALL;
  private String lastTabLabelsKey = "";

  private AppListAdapter appAdapter;
  private String pendingExportPkg = null;
  private File pendingInstallLocalFile = null;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);
    b = ActivityCastBinding.inflate(getLayoutInflater());
    setContentView(b.getRoot());
    if (savedInstanceState != null) {
      String pendingPath = savedInstanceState.getString("pending_install_local_file");
      if (pendingPath != null) pendingInstallLocalFile = new File(pendingPath);
    }
    b.getRoot().requestFocus();
    String uuid = getIntent().getStringExtra("uuid");
    device = uuid == null ? null : AppData.dbHelper.getByUUID(uuid);
    if (device == null) { finish(); return; }
    deviceName = device.name;

    topBar = new UiTopBar(this);
    topBar.setBackVisible(true);
    topBar.setOnBackClickListener(v -> finish());
    topBar.setTitle(deviceName);
    topBar.setSubtitle(subtitleOf(device));
    b.topBarContainer.addView(topBar);

    setupHeaderAndRecycler();

    updateListCaches();
    // 旋转/横竖屏切换重建时恢复已加载的应用列表、Tab 与搜索现场，避免重新转圈拉取几十秒
    boolean restoredApps = false;
    int restoreScrollPos = -1;
    if (savedInstanceState != null) {
      java.util.ArrayList<String> savedPkgs = savedInstanceState.getStringArrayList("saved_all_pkgs");
      if (savedPkgs != null && !savedPkgs.isEmpty()) {
        allPackages.addAll(savedPkgs);
        java.util.ArrayList<String> savedLabels = savedInstanceState.getStringArrayList("saved_app_labels");
        if (savedLabels != null) {
          for (int i = 0; i < savedPkgs.size() && i < savedLabels.size(); i++) {
            nameOfPkg.put(savedPkgs.get(i), savedLabels.get(i));
          }
        }
        java.util.ArrayList<String> savedVers = savedInstanceState.getStringArrayList("saved_app_versions");
        if (savedVers != null) {
          for (int i = 0; i < savedPkgs.size() && i < savedVers.size(); i++) {
            versionOfPkg.put(savedPkgs.get(i), savedVers.get(i));
          }
        }
        java.util.ArrayList<String> savedSizes = savedInstanceState.getStringArrayList("saved_app_sizes");
        if (savedSizes != null) {
          for (int i = 0; i < savedPkgs.size() && i < savedSizes.size(); i++) {
            sizeTextOfPkg.put(savedPkgs.get(i), savedSizes.get(i));
          }
        }
        selectedTab = savedInstanceState.getInt("saved_selected_tab", TAB_ALL);
        appsLoaded = true;
        loadingApps = false;
        loadFailed = savedInstanceState.getBoolean("saved_load_failed", false);
        restoredApps = true;
      }
      restoreScrollPos = savedInstanceState.getInt("saved_scroll_pos", -1);
    }
    rebuildFilteredList();
    if (!restoredApps) loadApps();
    if (restoreScrollPos >= 0) {
      final int sp = restoreScrollPos;
      b.castRecycler.post(() -> b.castRecycler.scrollToPosition(sp));
    }
    applyCastGridLayout();
  }

  private RecyclerView.ItemDecoration castItemDeco;
  private int castSpanCount = -1;

  // 横屏使用自适应多列网格（手机横屏 2 列、宽屏 3~4 列），竖屏保持单列；同时切换顶栏紧凑态
  private void applyCastGridLayout() {
    if (b == null || b.castRecycler == null) return;
    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    if (topBar != null) topBar.setCompact(land);
    if (tabs != null) {
      ViewGroup.LayoutParams tlp = tabs.getLayoutParams();
      if (tlp != null) {
        int wantW = land ? UiTheme.dp(this, 206f) : ViewGroup.LayoutParams.MATCH_PARENT;
        if (tlp.width != wantW) {
          tlp.width = wantW;
          tabs.setLayoutParams(tlp);
        }
      }
    }

    int availPx = b.castRecycler.getWidth() - b.castRecycler.getPaddingLeft() - b.castRecycler.getPaddingRight();
    if (availPx <= 0) availPx = getResources().getDisplayMetrics().widthPixels - UiTheme.dp(this, 248f);
    int span = land ? Math.max(2, Math.min(4, availPx / Math.max(1, UiTheme.dp(this, 270f)))) : 1;
    int firstPos = -1;
    RecyclerView.LayoutManager oldLm = b.castRecycler.getLayoutManager();
    if (oldLm instanceof LinearLayoutManager) {
      firstPos = ((LinearLayoutManager) oldLm).findFirstVisibleItemPosition();
    }
    if (!(oldLm instanceof androidx.recyclerview.widget.GridLayoutManager) || castSpanCount != span) {
      b.castRecycler.setLayoutManager(new androidx.recyclerview.widget.GridLayoutManager(this, span));
      castSpanCount = span;
      if (firstPos >= 0) b.castRecycler.scrollToPosition(firstPos);
    }
    if (castItemDeco != null) {
      b.castRecycler.removeItemDecoration(castItemDeco);
      castItemDeco = null;
    }
    if (span > 1) {
      final int bottomGap = UiTheme.dp(this, 4f);
      castItemDeco = new RecyclerView.ItemDecoration() {
        @Override
        public void getItemOffsets(@androidx.annotation.NonNull android.graphics.Rect outRect,
                                  @androidx.annotation.NonNull View view,
                                  @androidx.annotation.NonNull RecyclerView parent,
                                  @androidx.annotation.NonNull RecyclerView.State state) {
          outRect.bottom = bottomGap;
        }
      };
      b.castRecycler.addItemDecoration(castItemDeco);
    }
    if (appAdapter != null) appAdapter.notifyDataSetChanged();
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    // CastActivity 未在 Manifest 配 configChanges，系统默认会走重建并自动加载 layout-land；此处兜底动态刷新网格
    applyCastGridLayout();
  }

  private String subtitleOf(Device d) {
    if (d.isNetworkDevice()) return d.address + ":" + d.adbPort;
    return d.address;
  }

  private void openDeviceDetail() {
    Intent intent = new Intent(this, DeviceDetailActivity.class);
    intent.putExtra("uuid", device.uuid);
    startActivity(intent);
  }

  private void setupHeaderAndRecycler() {
    // 两张快捷大卡涟漪背景 + 点击投屏
    b.btnMirror.setBackground(UiTheme.cardRipple(this, UiTheme.divider(this), UiTheme.strokePx(this, 1f)));
    b.btnExtend.setBackground(UiTheme.cardRipple(this, UiTheme.divider(this), UiTheme.strokePx(this, 1f)));
    UiButtons.applyPressFeedback(b.btnMirror, 0.975f);
    UiButtons.applyPressFeedback(b.btnExtend, 0.975f);
    b.btnMirror.setOnClickListener(v -> startCast(CastMode.MIRROR, null, null));
    b.btnExtend.setOnClickListener(v -> startCast(CastMode.EXTEND, null, null));

    // 卡片下方带文字双按钮：安装 APK / 参数配置（替代表面狭小的顶栏角标）
    UiButtons.applyStyle(b.btnInstallApkCard, UiButtons.SECONDARY);
    UiButtons.applyStyle(b.btnParamsConfig, UiButtons.SOFT);
    b.btnInstallApkCard.setOnClickListener(v -> showInstallSourceSheet());
    b.btnParamsConfig.setOnClickListener(v -> openDeviceDetail());

    // 刷新应用按钮
    b.buttonRefreshApps.setColorFilter(UiTheme.primaryText(this));
    b.buttonRefreshApps.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.buttonRefreshApps.setOnClickListener(v -> loadApps());

    // 搜索框
    b.appSearch.setTextColor(UiTheme.text(this));
    b.appSearch.setHintTextColor(UiTheme.textSecondary(this));
    b.searchClear.setColorFilter(UiTheme.textSecondary(this));
    b.searchClear.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.searchClear.setOnClickListener(v -> b.appSearch.setText(""));
    b.appSearch.addTextChangedListener(new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      @Override public void afterTextChanged(Editable s) {}
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
        b.searchClear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
        rebuildFilteredList();
      }
    });

    // 重试按钮
    UiButtons.applyStyle(b.appRetry, UiButtons.SOFT);
    b.appRetry.setOnClickListener(v -> loadApps());

    // 分段控件
    tabs = new UiSegmentedControl(this);
    tabs.setSegments(new String[]{
      getString(R.string.ui_console_tab_all),
      getString(R.string.ui_console_tab_fav),
      getString(R.string.ui_console_tab_recent)
    });
    tabs.setOnSelectedListener(index -> {
      selectedTab = index;
      rebuildFilteredList();
    });
    b.appTabContainer.addView(tabs, new ViewGroup.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    b.castRecycler.setItemAnimator(null);
    appAdapter = new AppListAdapter();
    b.castRecycler.setAdapter(appAdapter);
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (ViewTools.recreateIfLocaleChanged(this)) return;
    if (device == null || b == null) return;
    Device latest = AppData.dbHelper.getByUUID(device.uuid);
    if (latest != null) {
      device = latest;
      deviceName = latest.name;
      if (topBar != null) {
        topBar.setTitle(deviceName);
        topBar.setSubtitle(subtitleOf(device));
      }
    }
    // RecyclerView 只绑定可见行，onResume 刷新缓存与列表开销极小，且保留滚动位置
    updateListCaches();
    rebuildFilteredList();
    refreshResidentPkgsAsync();
  }

  // 当前在被控端持有常驻虚拟屏（单应用后台保活中）的包名集合
  private final java.util.Set<String> cachedResidentPkgs = new java.util.HashSet<>();

  private void refreshResidentPkgsAsync() {
    if (device == null) return;
    final Device dev = device;
    new Thread(() -> {
      java.util.Set<String> s = top.saymzx.easycontrol.app.scrcpy.VdHolderManager.queryResidentPackages(dev);
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        cachedResidentPkgs.clear();
        cachedResidentPkgs.addAll(s);
        rebuildFilteredList();
      });
    }, "query-resident-vd").start();
  }

  private void stopResidentApp(String pkg) {
    final Device dev = device;
    new Thread(() -> {
      boolean ok = true;
      try {
        top.saymzx.easycontrol.app.scrcpy.VdHolderManager.releaseResidentDisplay(dev, pkg, true);
      } catch (Exception e) {
        ok = false;
      }
      final boolean success = ok;
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        cachedResidentPkgs.remove(pkg);
        rebuildFilteredList();
        Toast.makeText(this, success ? R.string.toast_resident_stopped : R.string.toast_get_apps_fail, Toast.LENGTH_SHORT).show();
      });
    }, "stop-resident-app").start();
  }

  private void loadApps() {
    if (loadingApps || device == null) return;
    loadingApps = true;
    loadFailed = false;
    rebuildFilteredList();
    AdbTools.getAppList(device, output -> {
      loadingApps = false;
      if (isFinishing() || isDestroyed()) return;
      if (output == null) {
        loadFailed = true;
        Toast.makeText(this, R.string.toast_get_apps_fail, Toast.LENGTH_SHORT).show();
      } else {
        allPackages.clear();
        nameOfPkg.clear();
        versionOfPkg.clear();
        sizeTextOfPkg.clear();
        for (String line : output.split("\\r?\\n")) {
          String t = line.trim();
          if (!t.startsWith("APP|")) continue;
          // APP|包名|名称|版本|字节数；按 -1 拆分兼容旧版 3 段格式且不会把后续段并入名称
          String[] parts = t.split("\\|", -1);
          if (parts.length < 2) continue;
          String pkg = parts[1].trim();
          if (pkg.isEmpty() || allPackages.contains(pkg)) continue;
          allPackages.add(pkg);
          nameOfPkg.put(pkg, parts.length >= 3 ? parts[2].trim() : "");
          versionOfPkg.put(pkg, parts.length >= 4 ? parts[3].trim() : "");
          long szBytes = 0;
          if (parts.length >= 5) {
            try { szBytes = Long.parseLong(parts[4].trim()); } catch (Throwable ignored) { }
          }
          sizeTextOfPkg.put(pkg, formatApkSize(szBytes));
        }
        Collections.sort(allPackages);
        appsLoaded = true;
        if (allPackages.isEmpty()) {
          Toast.makeText(this, R.string.toast_get_apps_empty, Toast.LENGTH_SHORT).show();
        }
      }
      rebuildFilteredList();
    });
  }

  private void updateListCaches() {
    cachedFavorites = new java.util.LinkedHashSet<>(AppStore.getFavorites(device.uuid));
    cachedRecents.clear();
    cachedRecents.addAll(AppStore.getRecents(device.uuid));
    cachedRecentNames.clear();
    for (AppStore.RecentApp r : cachedRecents) {
      if (r.name != null && !r.name.isEmpty()) cachedRecentNames.put(r.pkg, r.name);
    }
  }

  /** 把安装包字节数格式化为紧凑的 B / KB / MB / GB 文本，供应用列表第三行直接展示。 */
  private static String formatApkSize(long bytes) {
    if (bytes <= 0) return "";
    if (bytes < 1024) return bytes + " B";
    if (bytes < 1024L * 1024) return Math.max(1L, Math.round(bytes / 1024.0)) + " KB";
    double mb = bytes / (1024.0 * 1024.0);
    if (mb < 1024) return String.format(java.util.Locale.ROOT, "%.1f MB", mb);
    return String.format(java.util.Locale.ROOT, "%.1f GB", mb / 1024.0);
  }

  private String resolveName(String pkg) {
    String name = nameOfPkg.get(pkg);
    if (name == null || name.isEmpty()) name = cachedRecentNames.get(pkg);
    if (name == null || name.isEmpty()) name = pkg;
    int paren = name.indexOf("  (");
    if (paren > 0) name = name.substring(0, paren);
    return name;
  }

  private boolean match(String pkg, String kw) {
    if (kw.isEmpty()) return true;
    if (pkg.toLowerCase().contains(kw)) return true;
    String name = resolveName(pkg);
    return name.toLowerCase().contains(kw);
  }

  private void rebuildFilteredList() {
    if (b == null || appAdapter == null || device == null) return;
    String kw = String.valueOf(b.appSearch.getText()).trim().toLowerCase();
    List<String> next = new ArrayList<>();
    if (selectedTab == TAB_FAV) {
      for (String pkg : cachedFavorites) if (match(pkg, kw)) next.add(pkg);
    } else if (selectedTab == TAB_RECENT) {
      for (AppStore.RecentApp r : cachedRecents) {
        if (!next.contains(r.pkg) && match(r.pkg, kw)) next.add(r.pkg);
      }
    } else {
      for (String pkg : allPackages) if (match(pkg, kw)) next.add(pkg);
    }
    appAdapter.setData(next);

    // 分段标签带收藏/最近数量，便于一眼看到是否有收藏
    String favLabel = getString(R.string.ui_console_tab_fav);
    String recLabel = getString(R.string.ui_console_tab_recent);
    String allLabel = getString(R.string.ui_console_tab_all);
    String l1 = cachedFavorites.isEmpty() ? favLabel : favLabel + " " + cachedFavorites.size();
    String l2 = cachedRecents.isEmpty() ? recLabel : recLabel + " " + cachedRecents.size();
    String key = allLabel + "|" + l1 + "|" + l2 + "|" + selectedTab;
    if (!key.equals(lastTabLabelsKey) && tabs != null) {
      lastTabLabelsKey = key;
      tabs.setSegments(new String[]{allLabel, l1, l2});
      tabs.setSelectedSilent(selectedTab);
    }

    // 数量与加载/空状态提示
    int totalInTab = selectedTab == TAB_FAV ? cachedFavorites.size()
      : (selectedTab == TAB_RECENT ? cachedRecents.size() : allPackages.size());
    b.appCountText.setText(getString(R.string.ui_console_apps_count, totalInTab));

    boolean showLoading = loadingApps && next.isEmpty();
    b.loadingRow.setVisibility(showLoading ? View.VISIBLE : View.GONE);

    boolean showEmpty = !showLoading && next.isEmpty();
    b.appEmptyContainer.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
    if (showEmpty) {
      if (loadFailed && selectedTab == TAB_ALL) {
        b.appEmpty.setText(R.string.toast_get_apps_fail);
        b.appRetry.setVisibility(View.VISIBLE);
        b.appRetry.setText(R.string.ui_console_retry);
      } else if (!kw.isEmpty()) {
        b.appEmpty.setText(R.string.device_no_app_match);
        b.appRetry.setVisibility(View.GONE);
      } else if (selectedTab == TAB_FAV) {
        b.appEmpty.setText(R.string.ui_console_no_fav);
        b.appRetry.setVisibility(View.GONE);
      } else if (selectedTab == TAB_RECENT) {
        b.appEmpty.setText(R.string.cast_recent_empty);
        b.appRetry.setVisibility(View.GONE);
      } else if (appsLoaded && allPackages.isEmpty()) {
        b.appEmpty.setText(R.string.toast_get_apps_empty);
        b.appRetry.setVisibility(View.VISIBLE);
        b.appRetry.setText(R.string.ui_console_retry);
      } else {
        b.appEmpty.setText(R.string.ui_console_load_apps);
        b.appRetry.setVisibility(View.VISIBLE);
        b.appRetry.setText(R.string.ui_console_load_apps);
      }
    }
  }

  // ===== APP 行与菜单 =====
  private static class AppVH extends RecyclerView.ViewHolder {
    final ItemCastAppBinding row;
    AppVH(ItemCastAppBinding row) { super(row.getRoot()); this.row = row; }
  }

  private class AppListAdapter extends RecyclerView.Adapter<AppVH> {
    private final List<String> data = new ArrayList<>();

    void setData(List<String> list) {
      data.clear();
      data.addAll(list);
      notifyDataSetChanged();
    }

    @NonNull
    @Override
    public AppVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      ItemCastAppBinding row = ItemCastAppBinding.inflate(getLayoutInflater(), parent, false);
      // 原型：应用行直接在页面底色上，行之间无白框卡片，按压仅显示透明涟漪
      row.getRoot().setBackground(UiTheme.ripple(android.graphics.Color.TRANSPARENT, UiTheme.dp(CastActivity.this, 12f),
        UiTheme.color(CastActivity.this, R.color.ui_ripple_neutral)));
      row.appIconBg.setBackground(UiTheme.round(UiTheme.surfaceSubtle(CastActivity.this), UiTheme.dp(CastActivity.this, 12f)));
      row.appIcon.setColorFilter(UiTheme.primaryText(CastActivity.this));
      row.appMore.setBackground(UiTheme.rippleBorderless(UiTheme.color(CastActivity.this, R.color.ui_ripple_neutral)));
      row.appFavStar.setBackground(UiTheme.rippleBorderless(UiTheme.color(CastActivity.this, R.color.ui_ripple_neutral)));
      UiButtons.applyPressFeedback(row.appMore, 0.9f);
      UiButtons.applyPressFeedback(row.appFavStar, 0.88f);
      row.appFavStar.setVisibility(View.VISIBLE);
      row.appMore.setVisibility(View.VISIBLE);
      // 方案A定稿：包名浅灰弱化，第三行主题色版本胶囊 + 深色安装包大小
      row.getRoot().setMinimumHeight(UiTheme.dp(CastActivity.this, 82f));
      row.appPackage.setTextSize(11.5f);
      row.appPackage.setTextColor(UiTheme.textTertiary(CastActivity.this));
      row.appVerBadge.setBackground(UiTheme.round(UiTheme.primarySoft(CastActivity.this), UiTheme.dp(CastActivity.this, 5f)));
      row.appVerBadge.setTextColor(UiTheme.primaryText(CastActivity.this));
      row.appSize.setTextColor(UiTheme.text(CastActivity.this));
      return new AppVH(row);
    }

    @Override
    public void onBindViewHolder(@NonNull AppVH holder, int position) {
      String pkg = data.get(position);
      String name = resolveName(pkg);
      ItemCastAppBinding row = holder.row;
      android.view.ViewGroup.LayoutParams rlp = row.getRoot().getLayoutParams();
      boolean multiCol = UiScreen.isLandscape(CastActivity.this) && castSpanCount > 1;
      if (rlp instanceof android.view.ViewGroup.MarginLayoutParams) {
        android.view.ViewGroup.MarginLayoutParams mlp = (android.view.ViewGroup.MarginLayoutParams) rlp;
        int sideMargin = UiTheme.dp(CastActivity.this, multiCol ? 6f : 12f);
        mlp.leftMargin = sideMargin;
        mlp.rightMargin = sideMargin;
        mlp.topMargin = UiTheme.dp(CastActivity.this, 1f);
        mlp.bottomMargin = UiTheme.dp(CastActivity.this, 1f);
        row.getRoot().setLayoutParams(mlp);
      }
      row.appName.setText(name);
      top.saymzx.easycontrol.app.ui.AppLetterIcon.apply(row.appIcon, row.appIconLetter, row.appIconBg, pkg, name);
      row.appPackage.setText(cachedResidentPkgs.contains(pkg)
        ? pkg + "  ·  " + getString(R.string.cast_resident_badge) : pkg);
      String ver = versionOfPkg.get(pkg);
      String szText = sizeTextOfPkg.get(pkg);
      String verDisp = ver == null ? "" : ver.trim();
      if (multiCol && verDisp.length() > 6) verDisp = verDisp.substring(0, 6) + "…";
      // 横屏窄列微缩徽章/字号与间距，保证安装包大小（含单位）完整显示
      row.appVerBadge.setTextSize(multiCol ? 10f : 10.5f);
      row.appSize.setTextSize(multiCol ? 12f : 12.5f);
      android.view.ViewGroup.LayoutParams szLp = row.appSize.getLayoutParams();
      if (szLp instanceof android.view.ViewGroup.MarginLayoutParams) {
        ((android.view.ViewGroup.MarginLayoutParams) szLp).setMarginStart(UiTheme.dp(CastActivity.this, multiCol ? 6f : 8f));
      }
      boolean hasVer = !verDisp.isEmpty();
      boolean hasSize = szText != null && !szText.isEmpty();
      row.appVerBadge.setText(hasVer ? "v" + verDisp : "");
      row.appVerBadge.setVisibility(hasVer ? View.VISIBLE : View.GONE);
      row.appSize.setText(hasSize ? szText : "");
      row.appSize.setVisibility(hasSize ? View.VISIBLE : View.GONE);
      row.appMetaRow.setVisibility(hasVer || hasSize ? View.VISIBLE : View.GONE);
      boolean hasCfg = AppStore.hasConfig(device.uuid, pkg);
      row.appCfgMark.setVisibility(hasCfg ? View.VISIBLE : View.GONE);
      if (hasCfg) {
        row.appCfgMark.setText(R.string.cast_cfg_mark);
        row.appCfgMark.setTextColor(UiTheme.primaryText(CastActivity.this));
        row.appCfgMark.setBackground(UiTheme.round(UiTheme.primarySoft(CastActivity.this), UiTheme.dp(CastActivity.this, 7f)));
      }
      boolean fav = cachedFavorites.contains(pkg);
      row.appFavStar.setVisibility(View.VISIBLE);
      row.appFavStar.setColorFilter(fav ? 0xFFF59E0B : UiTheme.textTertiary(CastActivity.this));
      row.appFavStar.setAlpha(fav ? 1f : 0.55f);
      row.appFavStar.setContentDescription(getString(fav ? R.string.cast_unfavorite : R.string.cast_favorite));
      row.appFavStar.setOnClickListener(v -> {
        AppStore.toggleFavorite(device.uuid, pkg);
        updateListCaches();
        if (selectedTab == TAB_FAV) rebuildFilteredList();
        else {
          // 全量/最近页只刷新当前行与 Tab 数字，避免列表跳动
          int p = holder.getBindingAdapterPosition();
          if (p != RecyclerView.NO_POSITION) notifyItemChanged(p);
          refreshTabCountsOnly();
        }
      });
      row.appMore.setVisibility(View.VISIBLE);
      row.appMore.setOnClickListener(v -> showAppMenu(pkg));
      bindAppRowTouch(row.getRoot(), pkg, name);
    }

    /** 应用行交互：按住时仅显示按压缩放/涟漪不弹菜单；松手时才按长按或短按分发；手指移动超 touchSlop 则不弹菜单也不点击。 */
    private void bindAppRowTouch(final View root, final String pkg, final String name) {
      root.setOnClickListener(null);
      root.setOnLongClickListener(null);
      root.setClickable(true); // 保留原生 pressed 状态与 RippleDrawable 涟漪
      final int slop = android.view.ViewConfiguration.get(CastActivity.this).getScaledTouchSlop();
      final long longMs = android.view.ViewConfiguration.getLongPressTimeout();
      root.setOnTouchListener(new View.OnTouchListener() {
        float downX, downY;
        long downTime;
        boolean moved, longReady, ended;
        final Runnable longTick = new Runnable() {
          @Override public void run() {
            if (!moved && !ended) longReady = true; // 到点只标记，不弹菜单（等手指松开）
          }
        };

        @Override public boolean onTouch(View v, android.view.MotionEvent event) {
          switch (event.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
              downX = event.getRawX();
              downY = event.getRawY();
              downTime = event.getEventTime();
              moved = false;
              longReady = false;
              ended = false;
              v.removeCallbacks(longTick);
              v.postDelayed(longTick, longMs);
              v.animate().cancel();
              v.animate().scaleX(0.985f).scaleY(0.985f).setDuration(85).start();
              break;
            case android.view.MotionEvent.ACTION_MOVE:
              if (!moved) {
                float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                if (dx * dx + dy * dy > (float) slop * slop) {
                  moved = true;
                  longReady = false;
                  v.removeCallbacks(longTick);
                  v.animate().cancel();
                  v.animate().scaleX(1f).scaleY(1f).setDuration(100).start();
                }
              }
              break;
            case android.view.MotionEvent.ACTION_UP:
              ended = true;
              v.removeCallbacks(longTick);
              long dt = event.getEventTime() - downTime;
              boolean isLong = !moved && (longReady || dt >= longMs);
              v.animate().cancel();
              v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
              if (!moved) {
                v.post(() -> {
                  if (isFinishing() || isDestroyed()) return;
                  if (isLong) showAppMenu(pkg); // 长按且未移动：手指松开这一刻才弹菜单
                  else startCast(CastMode.APP, pkg, name); // 短按且未移动：正常点击投屏
                });
              }
              break;
            case android.view.MotionEvent.ACTION_CANCEL:
              ended = true;
              longReady = false;
              v.removeCallbacks(longTick);
              v.animate().cancel();
              v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
              break;
          }
          // 返回 false：由 View 原生处理 pressed 状态与涟漪消除（OnClick/OnLongClick 均已置 null，不会重复触发）
          return false;
        }
      });
    }

    private void refreshTabCountsOnly() {
      String favLabel = getString(R.string.ui_console_tab_fav);
      String recLabel = getString(R.string.ui_console_tab_recent);
      String allLabel = getString(R.string.ui_console_tab_all);
      String l1 = cachedFavorites.isEmpty() ? favLabel : favLabel + " " + cachedFavorites.size();
      String l2 = cachedRecents.isEmpty() ? recLabel : recLabel + " " + cachedRecents.size();
      String key = allLabel + "|" + l1 + "|" + l2 + "|" + selectedTab;
      if (!key.equals(lastTabLabelsKey) && tabs != null) {
        lastTabLabelsKey = key;
        tabs.setSegments(new String[]{allLabel, l1, l2});
        tabs.setSelectedSilent(selectedTab);
      }
    }

    @Override
    public int getItemCount() { return data.size(); }
  }

  private void showAppMenu(String pkg) {
    String appTitle = resolveName(pkg);
    boolean fav = cachedFavorites.contains(pkg);
    boolean hasCfg = AppStore.hasConfig(device.uuid, pkg);
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(appTitle).setSubtitle(pkg);
    LinearLayout rows = UiMenuRows.container(this);

    if (cachedResidentPkgs.contains(pkg)) {
      UiMenuRows.addAction(rows, R.drawable.ui_ic_power, false,
        getString(R.string.cast_stop_resident), getString(R.string.cast_stop_resident_desc), false, false,
        wrapSheet(sheet, () -> stopResidentApp(pkg)));
    }

    UiMenuRows.addAction(rows, R.drawable.ui_ic_star, false,
      getString(fav ? R.string.cast_unfavorite : R.string.cast_favorite), null, false, false,
      wrapSheet(sheet, () -> {
        AppStore.toggleFavorite(device.uuid, pkg);
        updateListCaches();
        rebuildFilteredList();
      }));

    UiMenuRows.addAction(rows, R.drawable.ui_ic_edit, false,
      getString(R.string.ui_console_cfg_action),
      getString(hasCfg ? R.string.ui_console_cfg_indep_on : R.string.ui_console_cfg_dev_default),
      false, true, wrapSheet(sheet, () -> {
        Intent intent = new Intent(this, DeviceDetailActivity.class);
        intent.putExtra("uuid", device.uuid);
        intent.putExtra("configPkg", pkg);
        intent.putExtra("configName", appTitle);
        startActivity(intent);
      }));

    if (hasCfg) {
      UiMenuRows.addAction(rows, R.drawable.ui_ic_restore, false,
        getString(R.string.cast_reset_config), null, false, false, wrapSheet(sheet, () -> {
          AppStore.removeConfig(device.uuid, pkg);
          updateListCaches();
          rebuildFilteredList();
          Toast.makeText(this, R.string.toast_success, Toast.LENGTH_SHORT).show();
        }));
    }

    UiMenuRows.addAction(rows, R.drawable.ui_ic_clone, false,
      getString(R.string.cast_copy_app_id), null, false, false, wrapSheet(sheet, () -> {
        AppData.clipBoard.setPrimaryClip(ClipData.newPlainText(ClipDescription.MIMETYPE_TEXT_PLAIN, pkg));
        Toast.makeText(this, R.string.toast_copy, Toast.LENGTH_SHORT).show();
      }));

    UiMenuRows.addAction(rows, R.drawable.ui_ic_download, false,
      getString(R.string.cast_export_apk), getString(R.string.ui_console_export_desc), false, false,
      wrapSheet(sheet, () -> exportApk(pkg)));

    UiMenuRows.addAction(rows, R.drawable.ui_ic_download, false,
      getString(R.string.cast_install_local), getString(R.string.ui_console_install_local_desc), false, false,
      wrapSheet(sheet, () -> installApkToLocal(pkg)));

    sheet.setScrollContent(rows, 480f);
    sheet.show();
  }

  private Runnable wrapSheet(UiBottomSheetDialog sheet, Runnable action) {
    return () -> { sheet.dismiss(); action.run(); };
  }

  // ===== 安装 APK 到被控端 =====
  private void showInstallSourceSheet() {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.ui_console_install_title));
    LinearLayout rows = UiMenuRows.container(this);
    UiMenuRows.addAction(rows, R.drawable.ui_ic_upload, false,
      getString(R.string.install_from_file), null, false, true,
      wrapSheet(sheet, this::pickApkFile));
    UiMenuRows.addAction(rows, R.drawable.ui_ic_apps, false,
      getString(R.string.install_from_local_app), null, false, true,
      wrapSheet(sheet, this::showLocalAppPicker));
    sheet.setContentView(rows);
    sheet.show();
  }

  private void pickApkFile() {
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("application/vnd.android.package-archive");
    try {
      startActivityForResult(intent, REQUEST_INSTALL_APK);
    } catch (Exception e) {
      Toast.makeText(this, R.string.toast_no_file_picker, Toast.LENGTH_SHORT).show();
    }
  }

  /** 从本机已安装第三方应用选择，底部抽屉内搜索 + 固定高度 RecyclerView。 */
  private void showLocalAppPicker() {
    PackageManager pm = getPackageManager();
    List<ApplicationInfo> infos = pm.getInstalledApplications(PackageManager.GET_META_DATA);
    final List<String> packages = new ArrayList<>();
    final Map<String, String> labelOfPkg = new HashMap<>();
    final Map<String, String> pathOfPkg = new HashMap<>();
    for (ApplicationInfo info : infos) {
      if (info.sourceDir == null) continue;
      if ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
      packages.add(info.packageName);
      labelOfPkg.put(info.packageName, String.valueOf(pm.getApplicationLabel(info)));
      pathOfPkg.put(info.packageName, info.sourceDir);
    }
    if (packages.isEmpty()) {
      Toast.makeText(this, R.string.toast_local_apps_empty, Toast.LENGTH_SHORT).show();
      return;
    }
    Collections.sort(packages, (a, c) -> labelOfPkg.get(a).compareToIgnoreCase(labelOfPkg.get(c)));

    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.ui_console_install_title))
      .setSubtitle(getString(R.string.install_from_local_app));

    LinearLayout wrapper = new LinearLayout(this);
    wrapper.setOrientation(LinearLayout.VERTICAL);
    wrapper.setPadding(UiTheme.dp(this, 14f), 0, UiTheme.dp(this, 14f), UiTheme.dp(this, 12f));

    LinearLayout searchBar = new LinearLayout(this);
    searchBar.setOrientation(LinearLayout.HORIZONTAL);
    searchBar.setGravity(Gravity.CENTER_VERTICAL);
    searchBar.setBackground(UiTheme.round(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 10f)));
    searchBar.setPadding(UiTheme.dp(this, 12f), 0, UiTheme.dp(this, 12f), 0);
    ImageView searchIcon = new ImageView(this);
    searchIcon.setImageResource(R.drawable.ui_ic_search);
    searchIcon.setColorFilter(UiTheme.textSecondary(this));
    searchBar.addView(searchIcon, new LinearLayout.LayoutParams(UiTheme.dp(this, 18f), UiTheme.dp(this, 18f)));
    EditText search = new EditText(this);
    search.setBackground(null);
    search.setSingleLine(true);
    search.setHint(R.string.ui_console_search_local_hint);
    search.setTextSize(14f);
    search.setTextColor(UiTheme.text(this));
    search.setHintTextColor(UiTheme.textSecondary(this));
    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, UiTheme.dp(this, 42f), 1f);
    sLp.setMarginStart(UiTheme.dp(this, 8f));
    search.setLayoutParams(sLp);
    searchBar.addView(search);
    LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    sbLp.bottomMargin = UiTheme.dp(this, 8f);
    searchBar.setLayoutParams(sbLp);
    wrapper.addView(searchBar);

    RecyclerView rv = new RecyclerView(this);
    rv.setLayoutManager(new LinearLayoutManager(this));
    rv.setNestedScrollingEnabled(false);
    wrapper.addView(rv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(this, 340f)));

    final List<String> filtered = new ArrayList<>(packages);
    final RecyclerView.Adapter<AppVH> adapter = new RecyclerView.Adapter<AppVH>() {
      @NonNull @Override public AppVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemCastAppBinding row = ItemCastAppBinding.inflate(getLayoutInflater(), parent, false);
        row.getRoot().setBackground(UiTheme.ripple(UiTheme.surface(CastActivity.this), UiTheme.dp(CastActivity.this, 10f),
          UiTheme.color(CastActivity.this, R.color.ui_ripple_neutral)));
        ViewGroup.LayoutParams rawLp = row.getRoot().getLayoutParams();
        if (rawLp instanceof ViewGroup.MarginLayoutParams) {
          ((ViewGroup.MarginLayoutParams) rawLp).setMarginStart(UiTheme.dp(CastActivity.this, 4f));
          ((ViewGroup.MarginLayoutParams) rawLp).setMarginEnd(UiTheme.dp(CastActivity.this, 4f));
        }
        row.appIconBg.setBackground(UiTheme.round(UiTheme.primarySoft(CastActivity.this), UiTheme.dp(CastActivity.this, 11f)));
        row.appIcon.setColorFilter(UiTheme.primary(CastActivity.this));
        return new AppVH(row);
      }
      @Override public void onBindViewHolder(@NonNull AppVH holder, int position) {
        String pkg = filtered.get(position);
        holder.row.appName.setText(labelOfPkg.get(pkg));
        holder.row.appPackage.setText(pkg);
        holder.row.appMetaRow.setVisibility(View.GONE);
        holder.row.appIconLetter.setVisibility(View.GONE);
        holder.row.getRoot().setOnClickListener(v -> {
          String apkPath = pathOfPkg.get(pkg);
          sheet.dismiss();
          if (apkPath == null) return;
          try { installApkStream(new FileInputStream(apkPath)); }
          catch (Exception e) { Toast.makeText(CastActivity.this, R.string.toast_install_apk_fail, Toast.LENGTH_SHORT).show(); }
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

  private void installApkStream(InputStream is) {
    UiProgressDialog progress = new UiProgressDialog(this, getString(R.string.device_install_apk))
      .setIndeterminate(getString(R.string.ui_console_installing));
    progress.show();
    AdbTools.installApk(device, is, ok -> {
      progress.dismiss();
      Toast.makeText(this, ok ? R.string.toast_install_apk_success : R.string.toast_install_apk_fail,
        Toast.LENGTH_SHORT).show();
    });
  }

  // ===== 导出 / 安装到本机（保留原业务逻辑） =====
  private void exportApk(String pkg) {
    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("application/vnd.android.package-archive");
    intent.putExtra(Intent.EXTRA_TITLE, pkg + ".apk");
    try {
      pendingExportPkg = pkg;
      startActivityForResult(intent, REQUEST_EXPORT_APK);
    } catch (Exception e) {
      Toast.makeText(this, R.string.toast_no_file_picker, Toast.LENGTH_SHORT).show();
    }
  }

  private void installApkToLocal(String pkg) {
    UiProgressDialog progress = new UiProgressDialog(this, getString(R.string.cast_install_local))
      .setIndeterminate(getString(R.string.ui_console_pulling_local));
    progress.show();
    File dir = new File(getExternalFilesDir(null), "exported");
    if (!dir.exists()) dir.mkdirs();
    final File apkFile = new File(dir, pkg + ".apk");
    try {
      AdbTools.pullApk(device, pkg, new FileOutputStream(apkFile), ok -> {
        progress.dismiss();
        if (!ok) {
          Toast.makeText(this, R.string.toast_export_apk_fail, Toast.LENGTH_SHORT).show();
          return;
        }
        installLocalApk(apkFile);
      });
    } catch (Exception e) {
      progress.dismiss();
      Toast.makeText(this, R.string.toast_export_apk_fail, Toast.LENGTH_SHORT).show();
    }
  }

  private void installLocalApk(File apkFile) {
    pendingInstallLocalFile = apkFile;
    if (LocalApkInstaller.install(this, apkFile)) {
      Toast.makeText(this, R.string.toast_install_local_started, Toast.LENGTH_SHORT).show();
    } else {
      pendingInstallLocalFile = null;
      Toast.makeText(this, R.string.toast_install_local_fail, Toast.LENGTH_SHORT).show();
    }
  }

  @Override
  protected void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    if (pendingInstallLocalFile != null) {
      outState.putString("pending_install_local_file", pendingInstallLocalFile.getAbsolutePath());
    }
    if (appsLoaded && !allPackages.isEmpty()) {
      outState.putStringArrayList("saved_all_pkgs", new java.util.ArrayList<>(allPackages));
      java.util.ArrayList<String> labels = new java.util.ArrayList<>();
      for (String p : allPackages) labels.add(nameOfPkg.get(p));
      outState.putStringArrayList("saved_app_labels", labels);
      java.util.ArrayList<String> vers = new java.util.ArrayList<>();
      java.util.ArrayList<String> sizes = new java.util.ArrayList<>();
      for (String p : allPackages) {
        vers.add(versionOfPkg.get(p));
        sizes.add(sizeTextOfPkg.get(p));
      }
      outState.putStringArrayList("saved_app_versions", vers);
      outState.putStringArrayList("saved_app_sizes", sizes);
      outState.putInt("saved_selected_tab", selectedTab);
      outState.putBoolean("saved_load_failed", loadFailed);
      if (b != null && b.castRecycler.getLayoutManager() instanceof LinearLayoutManager) {
        outState.putInt("saved_scroll_pos",
          ((LinearLayoutManager) b.castRecycler.getLayoutManager()).findFirstVisibleItemPosition());
      }
    }
  }

  private void startCast(int mode, String pkg, String appName) {
    // 单应用模式：同一台被控设备同一个包只允许一个单应用会话（安卓同一任务不支持同时出现在两块屏上）。
    // 若该应用已在单应用投屏中，直接打开现有投屏窗口，不再新建虚拟屏互抢任务。
    if (mode == CastMode.APP && pkg != null) {
      String existingUuid = Client.findActiveSingleAppInstance(device.getOriginUuid(), pkg);
      if (existingUuid != null) {
        Toast.makeText(this, R.string.toast_app_already_casting, Toast.LENGTH_SHORT).show();
        Client.sendAction(existingUuid, "changeToFull", null, 0);
        finish();
        return;
      }
    }
    Device latest = AppData.dbHelper.getByUUID(device.uuid);
    if (latest != null) device = latest;
    Device d = device.clone(UUID.randomUUID().toString());
    d.ephemeral = true;
    d.castMode = mode;
    if (mode == CastMode.APP && pkg != null) {
      d.startApp = pkg;
      AppStore.applyConfig(d, AppStore.getConfig(device.uuid, pkg));
      AppStore.addRecent(device.uuid, pkg, appName == null ? pkg : appName);
    } else {
      d.startApp = "";
    }
    Client.startDevice(d, null, this);
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (requestCode == LocalApkInstaller.REQUEST_INSTALL_LOCAL) {
      File file = pendingInstallLocalFile;
      pendingInstallLocalFile = null;
      if (file != null && LocalApkInstaller.isSuccess(resultCode, data)) {
        CacheManager.delete(file);
        Toast.makeText(this, R.string.toast_install_local_cleaned, Toast.LENGTH_SHORT).show();
      } else {
        Toast.makeText(this, R.string.toast_install_local_kept, Toast.LENGTH_SHORT).show();
      }
      return;
    }
    if (requestCode == REQUEST_INSTALL_APK) {
      if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
      try {
        InputStream is = getContentResolver().openInputStream(data.getData());
        installApkStream(is);
      } catch (Exception e) {
        Toast.makeText(this, R.string.toast_install_apk_fail, Toast.LENGTH_SHORT).show();
      }
      return;
    }
    if (requestCode != REQUEST_EXPORT_APK || resultCode != RESULT_OK || data == null || data.getData() == null) return;
    String pkg = pendingExportPkg;
    pendingExportPkg = null;
    if (pkg == null) return;
    android.net.Uri docUri = data.getData();
    UiProgressDialog progress = new UiProgressDialog(this, getString(R.string.cast_export_apk))
      .setIndeterminate(getString(R.string.ui_console_exporting));
    progress.show();
    try {
      AdbTools.pullApk(device, pkg, getContentResolver().openOutputStream(docUri), ok -> {
        progress.dismiss();
        Toast.makeText(this, ok ? R.string.toast_export_apk_success : R.string.toast_export_apk_fail,
          Toast.LENGTH_SHORT).show();
      });
    } catch (Exception e) {
      progress.dismiss();
      Toast.makeText(this, R.string.toast_export_apk_fail, Toast.LENGTH_SHORT).show();
    }
  }
}
