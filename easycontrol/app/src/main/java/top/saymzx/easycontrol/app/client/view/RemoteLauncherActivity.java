package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.PixelCopy;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.databinding.ActivityRemoteLauncherBinding;
import top.saymzx.easycontrol.app.databinding.ItemLauncherAppBinding;
import top.saymzx.easycontrol.app.databinding.ItemLauncherRecentBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.CastMode;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppStore;
import top.saymzx.easycontrol.app.helper.LauncherBridge;
import top.saymzx.easycontrol.app.helper.RemoteAppAdmin;
import top.saymzx.easycontrol.app.client.view.LauncherRecentStore.RecentCard;
import top.saymzx.easycontrol.app.helper.ScreenOnManager;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.AppLetterIcon;
import top.saymzx.easycontrol.app.ui.LcActivity;
import top.saymzx.easycontrol.app.ui.MaxHeightScrollView;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 全新「远端启动器」投屏模式（属于扩展投屏家族，只能全屏运行）：
 * - 只建立 1 个会话、1 块扩展屏虚拟屏、1 条视频流；所有远端 APP 都在这一块虚拟屏的任务栈内前后台切换。
 * - 本地原生启动器桌面（远端真实图标 + 首字占位）→ 点图标缩放动画全屏打开该 APP（复用 switchApp 不重建流、不 force-stop）。
 * - 底部常驻三大金刚键（返回 / 主页 / 多任务）；多任务为横向卡片流 + 离开前真实画面快照，支持点切、上滑或点 × 移除、全部清除。
 */
public class RemoteLauncherActivity extends LcActivity {
  private static final int S_DESKTOP = 0, S_APP = 1, S_RECENTS = 2;

  private ActivityRemoteLauncherBinding b;
  private Device device;
  private String deviceName = "";
  private String sessionUuid;
  private volatile int sessionVdDisplayId = -1;
  private ClientController clientController;
  private volatile boolean streamConnected = false;
  private boolean connectingSession = false;
  private boolean keepSessionOnDestroy = false;
  private String pendingOpenPkg = null;
  // 首页设备卡「桌面投屏」按钮强制新建会话：跳过复用上次会话，且按新会话 uuid 绑定（不覆盖同设备的旧会话回调）
  private boolean forceNewSession = false;
  private String launcherVdKey = null;

  private int uiState = S_DESKTOP;
  private boolean listOnlyMode = false;
  private boolean multiSelectMode = false;
  private PerfHud perfHud;
  private top.saymzx.easycontrol.app.ui.FrostedGlassDrawable navGlass;
  private boolean launcherHudPosed = false;
  private top.saymzx.easycontrol.app.client.view.BatteryNumView batteryStatusIcon;
  private android.widget.ImageView screenStatusIcon;
  private top.saymzx.easycontrol.app.ui.UiBottomSheetDialog infoDialog;
  private top.saymzx.easycontrol.app.ui.UiBottomSheetDialog vdDialog;
  private LinearLayout vdListContainer;
  private TextView vdListStatusTv;
  private final java.util.Map<String, TextView> infoValViews = new java.util.HashMap<>();
  private LinearLayout infoLoadingRow;
  private TextView infoLoadingText;
  private volatile boolean deviceInfoLoading = false;
  private boolean statusLoopStarted = false;
  private boolean activityResumed = false;
  private static final long STATUS_POLL_INTERVAL_MS = 10000L;

  private boolean canRunStatusPoll() {
    return b != null && !closedActivity() && device != null && statusLoopStarted
      && activityResumed && uiState == S_DESKTOP;
  }

  // 统一按「当前在桌面主页 + 前台可见」启停状态定时器：满足时立即刷一次并周期排程；不满足时彻底停排
  private void syncStatusTimer() {
    mainHandler.removeCallbacks(deviceStatusTask);
    if (!canRunStatusPoll()) return;
    refreshDeviceStatus();
    mainHandler.postDelayed(deviceStatusTask, STATUS_POLL_INTERVAL_MS);
  }
  private long onCreateStartMs = System.currentTimeMillis();
  private int appLoadSeq = 0;
  private final Runnable statusFallbackTask = new Runnable() {
    @Override public void run() { kickDeviceStatusAndSdkNow(); }
  };

  // APP 列表新鲜拉取完成后（或 3s 兜底超时）再启动状态栏电量轮询与 SDK 预取，避免开屏并发 ADB 抢占应用列表通道
  private void kickDeviceStatusAndSdkNow() {
    if (b == null || closedActivity()) return;
    android.util.Log.i("Easycontrol_launcher", "status+sdk kicked after apps, costFromCreate=" + (System.currentTimeMillis() - onCreateStartMs) + "ms");
    mainHandler.removeCallbacks(statusFallbackTask);
    if (!statusLoopStarted) {
      statusLoopStarted = true;
      syncStatusTimer(); // 内部仅在主页且前台时立即刷一次并启动 5s 周期循环
    }
    if (device != null) LauncherBridge.queryRemoteSdk(device, sdk -> {});
  }
  private final Runnable deviceStatusTask = new Runnable() {
    @Override public void run() {
      if (!canRunStatusPoll()) { mainHandler.removeCallbacks(deviceStatusTask); return; }
      android.util.Log.i("Easycontrol_launcher", "status poll tick on home");
      refreshDeviceStatus();
      mainHandler.postDelayed(this, STATUS_POLL_INTERVAL_MS);
    }
  };
  private final Runnable memRefreshTask = new Runnable() {
    @Override public void run() {
      if (b == null || closedActivity() || uiState != S_RECENTS) return;
      refreshRecentsMem();
      mainHandler.postDelayed(this, 4000L);
    }
  };
  private final java.util.LinkedHashSet<String> multiSelectedPkgs = new java.util.LinkedHashSet<>(); // 仅展示 APP 列表（对方不支持虚拟屏或虚拟屏创建失败时的兜底模式）
  private boolean vdConnectFailed = false; // 预建虚拟屏失败标记：进入不弹错，点击 APP 时才弹框提示
  private int beforeRecents = S_DESKTOP;
  private String currentAppPkg = "";

  private final List<LauncherBridge.AppItem> allApps = new ArrayList<>();
  // 桌面网格展示项条目模型已抽离到同包 RowItem.java
  private final List<RowItem> gridItems = new ArrayList<>();
  private final Map<String, LauncherBridge.AppItem> appByPkg = new HashMap<>();
  private final Map<String, Bitmap> iconMap = new HashMap<>();
  private boolean appsLoaded = false;

  private List<RecentCard> recentCards = new ArrayList<>();
  private Map<String, Bitmap> snapshots = new HashMap<>();

  private AppGridAdapter appAdapter;
  private RecentAdapter recentAdapter;
  private int recentCardW = 0, recentCardH = 0;
  private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());

  // 悬浮导航栏状态：菜单元数据、拖动偏移、边缘吸附
  private CastControlPanel launcherPanel;
  private boolean menuOpen = false;
  private boolean menuLightOn = true;
  private boolean barDragging = false;
  private float barDownX, barDownY, barStartTx, barStartTy;
  private int barTouchSlop = 10;
  // 悬浮栏两级透明度：平时半透 0.72，静置 3 秒进一步变透 0.34；触摸/拖动立即还原 0.72
  private static final float BAR_ALPHA_ACTIVE = 0.72f;
  private static final float BAR_ALPHA_IDLE = 0.34f;
  private static final float HANDLE_ALPHA_ACTIVE = 0.68f;
  private static final float HANDLE_ALPHA_IDLE = 0.30f;
  private static final long BAR_IDLE_DIM_MS = 3000L;
  private final Runnable barIdleDimTask = new Runnable() {
    @Override public void run() {
      if (b == null || closedActivity() || menuOpen || barDragging) return;
      if (b.launcherNavBar.getVisibility() == View.VISIBLE && navGlass != null) {
        navGlass.animateGlassAlpha(BAR_ALPHA_IDLE, 280L);
      }
      if (b.navEdgeHandle.getVisibility() == View.VISIBLE) {
        b.navEdgeHandle.animate().cancel();
        b.navEdgeHandle.animate().alpha(HANDLE_ALPHA_IDLE).setDuration(280L).start();
      }
    }
  };

  private final Runnable hideSplashTask = this::dismissSplashCover;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    onCreateStartMs = System.currentTimeMillis();
    super.onCreate(savedInstanceState);
    ViewTools.setLocale(this);
    ViewTools.setStatusAndNavBar(this);
    ViewTools.setFullScreen(this);
    b = ActivityRemoteLauncherBinding.inflate(getLayoutInflater());
    setContentView(b.getRoot());
    // 进入桌面投屏不自动聚焦搜索框、不弹软键盘（点击搜索框仍可正常聚焦输入）
    getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
    b.rootFrame.requestFocus();
    b.launcherSearch.clearFocus();
    getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

    String uuid = getIntent().getStringExtra("uuid");
    device = uuid != null ? AppData.dbHelper.getByUUID(uuid) : null;
    if (device == null) { finish(); return; }
    // 多任务卡片与截图使用会话级共享仓库，切到小窗/恢复全屏后仍引用同一份数据
    recentCards = LauncherRecentStore.cards(device.getOriginUuid());
    snapshots = LauncherRecentStore.snaps(device.getOriginUuid());
    listOnlyMode = getIntent().getBooleanExtra("launcherListOnly", false);
    vdConnectFailed = getIntent().getBooleanExtra("launcherVdFailed", false);
    forceNewSession = getIntent().getBooleanExtra("forceNewSession", false);
    launcherVdKey = getIntent().getStringExtra("launcherVdKey");
    deviceName = device.name != null ? device.name : device.address;
    b.launcherTitle.setText(deviceName);

    UiTheme.applyActivityBars(this);
    ViewTools.setFullScreen(this);
    setupViews();
    if (b != null) { b.rootFrame.setBackground(new top.saymzx.easycontrol.app.ui.AuroraBackdropDrawable(this)); b.desktopLayer.setBackground(new top.saymzx.easycontrol.app.ui.AuroraBackdropDrawable(this)); }
    setupMemSummaryToggle();
    setupVdManageButton();
    setupLauncherPerfHud();
    // 严格优先 APP 列表：先发起并展示列表，状态胶囊先只显示本地缓存文本，首次真实拉取延后到列表新鲜刷新完成后
    loadAppsAndIcons(false);
    initDeviceStatusChips();
    applyDeviceStatus(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device.getOriginUuid()));
    mainHandler.postDelayed(statusFallbackTask, 3000L);
    if (listOnlyMode) {
      uiState = S_DESKTOP;
      dismissSplashCover();
      b.appLayer.setVisibility(View.GONE);
    } else {
      startLauncherSession();
    }
    if (getIntent().getBooleanExtra("openVdManager", false)) {
      b.rootFrame.postDelayed(this::showVdManagerDialog, 400L);
    }
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    // singleTop 复用已有实例：会话保持继续运行，不重复建扩展屏；无会话时收到列表兜底请求则切到纯列表
    if (intent != null && intent.getBooleanExtra("launcherListOnly", false) && !streamConnected) {
      listOnlyMode = true;
      vdConnectFailed = vdConnectFailed || intent.getBooleanExtra("launcherVdFailed", false);
      uiState = S_DESKTOP;
      dismissSplashCover();
      b.appLayer.setVisibility(View.GONE);
      loadAppsAndIcons(false);
    }
  }

  // 搜索态切换：默认顶部只显示搜索按钮，点击后展开全宽搜索栏并聚焦输入；收起时清空筛选并恢复标题行
  private void setSearchExpanded(boolean expand) {
    if (b == null) return;
    b.launcherHeaderRow.setVisibility(expand ? View.GONE : View.VISIBLE);
    b.launcherSearchBar.setVisibility(expand ? View.VISIBLE : View.GONE);
    android.view.inputmethod.InputMethodManager imm =
      (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
    if (expand) {
      b.launcherSearch.requestFocus();
      if (imm != null) imm.showSoftInput(b.launcherSearch, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    } else {
      b.launcherSearch.setText("");
      b.launcherSearch.clearFocus();
      if (imm != null) imm.hideSoftInputFromWindow(b.launcherSearch.getWindowToken(), 0);
      b.rootFrame.requestFocus();
    }
  }

  private void setupViews() {
    // 预热：appLayer 保持 VISIBLE 但压在桌面下方，保证 surfaceView 一挂上就有有效 Surface、提前初始化 ClientPlayer
    b.appLayer.setVisibility(View.VISIBLE);
    b.appLayer.setAlpha(1f);
    b.desktopLayer.bringToFront();
    b.refreshAppsBtn.setColorFilter(UiTheme.primaryText(this));
    b.refreshAppsBtn.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.refreshAppsBtn.setOnClickListener(v -> {
      if (appsRefreshing) return; // 旋转刷新期间不可重复点击
      startAppsRefreshSpin();
      loadAppsAndIcons(true);
      if (device != null) LauncherBridge.listVdTasks(device, resolveVdDisplayId(), tasks -> {
        // 手动刷新时顺带把任务卡片与远端存活任务对齐
        if (!isFinishing()) rebuildRecentCardsFromRemote(tasks, true);
      });
    });

    // 顶部搜索按钮：点击后隐藏标题行、展开全宽搜索栏并聚焦输入，实时筛选下方应用
    b.launcherSearchBtn.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.launcherSearchBtn.setOnClickListener(v -> setSearchExpanded(true));
    b.launcherSearchBack.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.launcherSearchBack.setOnClickListener(v -> setSearchExpanded(false));
    b.launcherSearch.setTextColor(UiTheme.text(this));
    b.launcherSearch.setHintTextColor(UiTheme.textSecondary(this));
    b.launcherSearchClear.setColorFilter(UiTheme.textSecondary(this));
    b.launcherSearchClear.setOnClickListener(v -> b.launcherSearch.setText(""));
    b.launcherSearch.addTextChangedListener(new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      @Override public void afterTextChanged(Editable s) {}
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
        b.launcherSearchClear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
        rebuildFilteredApps();
      }
    });

    GridLayoutManager glm = new GridLayoutManager(this, 4);
    glm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
      @Override public int getSpanSize(int position) {
        if (position < 0 || position >= gridItems.size()) return 1;
        if (!gridItems.get(position).isHeader()) return 1;
        RecyclerView.LayoutManager lm = b.appGrid.getLayoutManager();
        return (lm instanceof GridLayoutManager) ? ((GridLayoutManager) lm).getSpanCount() : 4;
      }
    });
    b.appGrid.setLayoutManager(glm);
    appAdapter = new AppGridAdapter();
    b.appGrid.setAdapter(appAdapter);
    b.appGrid.setItemAnimator(null);
    OverscrollBounce.attach(b.appGrid, true); // APP 列表上下滑到顶/到底的橡皮筋回弹

      LinearLayoutManager recentLm = new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false);
    b.recentList.setLayoutManager(recentLm);
    b.recentList.setClipChildren(false);
    if (b.recentList.getParent() instanceof ViewGroup)
      ((ViewGroup) b.recentList.getParent()).setClipChildren(false);
    recentAdapter = new RecentAdapter();
    b.recentList.setAdapter(recentAdapter);
    b.recentList.setItemAnimator(new DefaultItemAnimator());
    OverscrollBounce.attach(b.recentList, false); // 多任务左右滑到首/尾时的横向橡皮筋回弹
    b.recentList.setClipToPadding(false);
    b.recentList.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
      if (r - l != or - ol) {
        updateRecentListPadding();
        b.recentList.post(() -> centerNearestRecentCard(false));
      }
    });
    b.recentList.addOnScrollListener(new RecyclerView.OnScrollListener() {
      @Override public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
        if (newState != RecyclerView.SCROLL_STATE_IDLE) {
          // 用户再次拖动/甩动时立刻取消正在进行的居中补间，不跟手势抢控制权
          cancelRecentCenterAnimator();
          return;
        }
        // 惯性滚动自然停稳后：用平滑缓出动画慢慢滑到屏幕正中间（不再瞬时跳动）
        b.recentList.post(() -> {
          if (!recentsAutoSnapping && uiState == S_RECENTS) centerNearestRecentCard(true);
        });
      }
    });

    // 全屏桌面投屏多任务顶栏（左「最近任务」右「全部清除」）顶部距离在原 6dp 基础上加大一个系统状态栏高度
    int sbHeightPx = 0;
    int sbResId = getResources().getIdentifier("status_bar_height", "dimen", "android");
    if (sbResId > 0) sbHeightPx = getResources().getDimensionPixelSize(sbResId);
    b.recentsHeaderBar.setPadding(b.recentsHeaderBar.getPaddingLeft(), b.recentsHeaderBar.getPaddingTop() + sbHeightPx,
      b.recentsHeaderBar.getPaddingRight(), b.recentsHeaderBar.getPaddingBottom());
    b.clearAllBtn.setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 999f), UiTheme.color(this, R.color.ui_ripple)));
    UiButtons.applyStyle(b.recentBackHomeBtn, UiButtons.SOFT);
    b.clearAllBtn.setOnClickListener(v -> clearAllRecentTasks());
    b.recentBackHomeBtn.setOnClickListener(v -> {
      closeRecents(false);
      showDesktop(true);
    });

    b.navMenu.setOnClickListener(v -> { touchBarKeepAwake(); toggleMenuPopup(); });
    b.navHide.setOnClickListener(v -> { touchBarKeepAwake(); collapseNavBarToEdge(); });
    b.navBack.setOnClickListener(v -> onNavBack());
    b.navHome.setOnClickListener(v -> onNavHome());
    b.navRecents.setOnClickListener(v -> onNavRecents());
    b.navMenu.setContentDescription(getString(R.string.ui_launcher_menu));
    b.navHide.setContentDescription(getString(R.string.ui_launcher_collapse_nav));
    b.navEdgeHandle.setContentDescription(getString(R.string.ui_launcher_restore_nav));
    b.navBack.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.navHome.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.navRecents.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.navMenu.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.navHide.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));

    // 悬浮胶囊外观 + 阴影 + 圆角裁剪
    navGlass = new top.saymzx.easycontrol.app.ui.FrostedGlassDrawable(this, UiTheme.dp(this, 24f));
    for (int id : new int[]{R.id.nav_hide, R.id.nav_back, R.id.nav_home, R.id.nav_recents, R.id.nav_menu}) { android.view.View v = b.getRoot().findViewById(id); if (v instanceof android.widget.ImageView) ((android.widget.ImageView) v).setImageTintList(android.content.res.ColorStateList.valueOf(UiTheme.text(this))); }
    navGlass.setCornerRadius(UiTheme.dp(this, 999f));
    b.launcherNavBar.setBackground(navGlass);
    b.launcherNavBar.setElevation(UiTheme.dp(this, 12f));
    b.launcherNavBar.setClipToOutline(true);
    b.menuScrim.setOnClickListener(v -> dismissMenuPopup());
    // 吸附手柄低存在感设计：中性半透明深灰磨砂底 + 细浅描边 + 柔和浅白箭头（不再用显眼品牌蓝）
    b.navEdgeHandle.setBackground(UiTheme.roundStroke(UiTheme.surface(this), UiTheme.dp(this, 8f), UiTheme.glassBorder(this), UiTheme.strokePx(this, 1f)));
    b.navEdgeHandle.setImageTintList(android.content.res.ColorStateList.valueOf(android.graphics.Color.argb(215, 255, 255, 255)));
    b.navEdgeHandle.setPadding(UiTheme.dp(this, 2f), UiTheme.dp(this, 3f), UiTheme.dp(this, 2f), UiTheme.dp(this, 3f));
    b.navEdgeHandle.setOnClickListener(v -> restoreNavBarFromEdge());
    b.navEdgeHandle.setOnTouchListener(this::onEdgeHandleTouch);
    b.launcherNavBar.setAlpha(1f);
    if (navGlass != null) navGlass.setGlassAlpha(BAR_ALPHA_ACTIVE);
    scheduleBarIdleDim();

    // 整个悬浮胶囊（含各个图标按钮区域）都支持手指拖动
    barTouchSlop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
    View.OnTouchListener barDrag = this::onBarDragTouch;
    b.launcherNavBar.setOnTouchListener(barDrag);
    b.navMenu.setOnTouchListener(barDrag);
    b.navBack.setOnTouchListener(barDrag);
    b.navHome.setOnTouchListener(barDrag);
    b.navRecents.setOnTouchListener(barDrag);
    b.navHide.setOnTouchListener(barDrag);

    b.surfaceBox.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
      if (r - l != or - ol || bt - t != ob - ot) sendSurfaceMaxSize();
    });
    applyGridSpan();
    updateRecentCardSizes();
  }

  private void applyGridSpan() {
    android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
    float widthDp = dm.widthPixels / dm.density;
    int span = Math.max(3, Math.min(8, (int) (widthDp / 94f)));
    RecyclerView.LayoutManager lm = b.appGrid.getLayoutManager();
    if (lm instanceof GridLayoutManager && ((GridLayoutManager) lm).getSpanCount() != span) {
      ((GridLayoutManager) lm).setSpanCount(span);
      rebuildFilteredApps(); // 列数变化时刷新网格与标题整行跨度
    }
  }


  private void updateRecentCardSizes() {
    android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
    boolean land = dm.widthPixels > dm.heightPixels;
    int screenW = b.getRoot().getWidth() > 0 ? b.getRoot().getWidth() : dm.widthPixels;
    int screenH = b.getRoot().getHeight() > 0 ? b.getRoot().getHeight() : dm.heightPixels;
    // 先定卡片高度预算（避开顶部标题与底部悬浮胶囊），再按视频原始比例反推预览宽高与卡片总宽，
    // 使预览框宽高比与截图完全一致（FIT_CENTER 不裁状态栏/标题，衔接自然）
    // 以投屏层竖直中线为基准计算对称可用高度（上方避开标题栏、下方避开悬浮胶囊且上下边距对称）
    int layerH = b.recentsLayer.getHeight() > 0 ? b.recentsLayer.getHeight() : screenH;
    int topHdrH = (b.recentsLayer.getChildCount() > 0 && b.recentsLayer.getChildAt(0).getHeight() > 0)
      ? b.recentsLayer.getChildAt(0).getHeight() : UiTheme.dp(this, 52f);
    float centerY = layerH / 2f;
    int distUp = Math.round(centerY - topHdrH) - UiTheme.dp(this, 12f);
    int distDown = Math.round((layerH - UiTheme.dp(this, 60f)) - centerY) - UiTheme.dp(this, 12f);
    int maxSymmetricH = 2 * Math.max(UiTheme.dp(this, 120f), Math.min(distUp, distDown));
    int availH = Math.max(UiTheme.dp(this, 160f), screenH - UiTheme.dp(this, 112f));
    int chBudget = Math.min((int) (availH * 0.88f), maxSymmetricH);
    float ratio = recentStreamRatio();
    int headerH = UiTheme.dp(this, 42f), ix = UiTheme.dp(this, 8f), it = UiTheme.dp(this, 3f), ib = UiTheme.dp(this, 8f);
    int ph = Math.max(UiTheme.dp(this, 120f), chBudget - headerH - it - ib);
    int pw = Math.round(ph * ratio);
    int maxW = Math.min(UiTheme.dp(this, 300f), (int) (screenW * (land ? 0.34f : 0.62f)));
    if (pw + ix * 2 > maxW) { pw = maxW - ix * 2; ph = Math.round(pw / ratio); }
    recentCardW = Math.max(UiTheme.dp(this, 140f), pw + ix * 2);
    recentCardH = headerH + it + ph + ib;
    if (recentAdapter != null) recentAdapter.notifyDataSetChanged();
    updateRecentListPadding();
  }

  private void updateRecentListPadding() {
    if (b == null || b.recentList == null) return;
    int rvW = b.recentList.getWidth() > 0 ? b.recentList.getWidth() : b.getRoot().getWidth();
    if (rvW <= 0 || recentCardW <= 0) return;
    int itemM = UiTheme.dp(this, 7f); // 与卡片左右对称外边距一致，槽位宽 = 卡宽 + 2*itemM
    int side = Math.max(0, (rvW - (recentCardW + itemM * 2)) / 2);
    if (b.recentList.getPaddingLeft() != side || b.recentList.getPaddingRight() != side) {
      b.recentList.setPadding(side, b.recentList.getPaddingTop(), side, b.recentList.getPaddingBottom());
    }
    alignRecentListVerticalCenter();
  }

  // 多任务卡片上下始终居中在投屏层（recents_layer 全屏高度）正中间：固定列表高度并显式 topMargin，滑动与停稳 Y 均不变
  private void alignRecentListVerticalCenter() {
    if (b == null || b.recentList == null || b.recentsLayer == null) return;
    int layerH = b.recentsLayer.getHeight();
    ViewGroup parent = (ViewGroup) b.recentList.getParent();
    if (layerH <= 0 || parent == null || parent.getHeight() <= 0) return;
    int ch = recentCardH > 0 ? recentCardH : b.recentList.getHeight();
    if (ch <= 0) return;
    int topInParent = Math.round(layerH / 2f - ch / 2f) - parent.getTop();
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) b.recentList.getLayoutParams();
    if (lp.gravity != (Gravity.TOP | Gravity.START) || lp.height != ch || lp.topMargin != topInParent) {
      lp.gravity = Gravity.TOP | Gravity.START;
      lp.height = ch;
      lp.topMargin = topInParent;
      b.recentList.setLayoutParams(lp);
    }
  }

  private android.animation.ValueAnimator recentCenterAnimator;
  private boolean recentsAutoSnapping = false;

  private void cancelRecentCenterAnimator() {
    recentsAutoSnapping = false;
    if (recentCenterAnimator != null) {
      try { recentCenterAnimator.cancel(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      recentCenterAnimator = null;
    }
  }

  /** 将离屏幕正中线最近的卡片中心与列表中心对齐：smooth=true 走 260ms 缓出补间平滑过渡，false 仅初始开页立即定位。 */
  private void centerNearestRecentCard(boolean smooth) {
    if (b == null || b.recentList == null || recentCards.isEmpty()) return;
    int rvW = b.recentList.getWidth();
    if (rvW <= 0) return;
    updateRecentListPadding();
    int center = rvW / 2;
    View best = null;
    int bestDist = Integer.MAX_VALUE;
    for (int i = 0; i < b.recentList.getChildCount(); i++) {
      View ch = b.recentList.getChildAt(i);
      int c = (ch.getLeft() + ch.getRight()) / 2;
      int d = Math.abs(c - center);
      if (d < bestDist) { bestDist = d; best = ch; }
    }
    if (best == null) return;
    int delta = ((best.getLeft() + best.getRight()) / 2) - center;
    if (Math.abs(delta) <= 2) return;
    if (!smooth) {
      b.recentList.scrollBy(delta, 0);
      return;
    }
    cancelRecentCenterAnimator();
    recentsAutoSnapping = true;
    final int[] lastVal = {0};
    recentCenterAnimator = android.animation.ValueAnimator.ofInt(0, delta);
    recentCenterAnimator.setDuration(260L);
    // ease-out 曲线：起步承接惯性顺滑跟进、末端轻柔减速停稳
    recentCenterAnimator.setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f));
    recentCenterAnimator.addUpdateListener(anim -> {
      if (b == null || b.recentList == null) return;
      int val = (Integer) anim.getAnimatedValue();
      int step = val - lastVal[0];
      lastVal[0] = val;
      // RecyclerView.scrollBy 不会改变 SCROLL_STATE_IDLE，不会再次触发 IDLE 回调形成循环
      b.recentList.scrollBy(step, 0);
    });
    recentCenterAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(android.animation.Animator animation) {
        recentsAutoSnapping = false;
        recentCenterAnimator = null;
      }
      @Override public void onAnimationCancel(android.animation.Animator animation) {
        recentsAutoSnapping = false;
      }
    });
    recentCenterAnimator.start();
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    ViewTools.setFullScreen(this);
    applyGridSpan();
    b.appGrid.post(this::updateRecentCardSizes);
    b.appGrid.postDelayed(this::sendSurfaceMaxSize, 120L);
  }

  private void setGridLoadingCentered(boolean bottomDock) {
    if (b == null) return;
    android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) b.gridLoading.getLayoutParams();
    lp.gravity = bottomDock ? (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL) : Gravity.CENTER;
    lp.bottomMargin = bottomDock ? UiTheme.dp(this, 86f) : 0;
    b.gridLoading.setLayoutParams(lp);
  }

  private interface AppsRender { void run(List<LauncherBridge.AppItem> apps, boolean kickAfter); }

  private volatile boolean appsRefreshing = false;
  private android.animation.ObjectAnimator refreshBtnAnimator = null;
  private final Runnable stopRefreshSpinTimeoutTask = new Runnable() {
    @Override public void run() { stopAppsRefreshSpin(); }
  };

  // 手动刷新开始：按钮绕中心匀速持续旋转且禁用点击，并设 10s 兜底超时防卡死
  private long refreshSpinStartAtMs = 0L;
  private void startAppsRefreshSpin() {
    if (appsRefreshing || b == null || b.refreshAppsBtn == null) return;
    appsRefreshing = true;
    refreshSpinStartAtMs = System.currentTimeMillis();
    android.util.Log.i("Easycontrol_launcher", "refresh spin START enabled=false");
    b.refreshAppsBtn.setEnabled(false);
    b.refreshAppsBtn.setClickable(false);
    b.refreshAppsBtn.setPivotX(b.refreshAppsBtn.getWidth() / 2f);
    b.refreshAppsBtn.setPivotY(b.refreshAppsBtn.getHeight() / 2f);
    try {
      if (refreshBtnAnimator != null) refreshBtnAnimator.cancel();
      android.animation.ObjectAnimator anim = android.animation.ObjectAnimator.ofFloat(b.refreshAppsBtn, "rotation", 0f, 360f);
      anim.setDuration(850L);
      anim.setInterpolator(new android.view.animation.LinearInterpolator());
      anim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
      anim.start();
      refreshBtnAnimator = anim;
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    mainHandler.removeCallbacks(stopRefreshSpinTimeoutTask);
    mainHandler.postDelayed(stopRefreshSpinTimeoutTask, 10000L);
  }

  // 刷新完成/失败/超时统一入口：停止旋转并复位角度、恢复可点击
  private void stopAppsRefreshSpin() {
    if (!appsRefreshing && refreshBtnAnimator == null) return;
    if (appsRefreshing) android.util.Log.i("Easycontrol_launcher", "refresh spin STOP enabled=true elapsed=" + (System.currentTimeMillis() - refreshSpinStartAtMs) + "ms");
    mainHandler.removeCallbacks(stopRefreshSpinTimeoutTask);
    if (refreshBtnAnimator != null) {
      try { refreshBtnAnimator.cancel(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      refreshBtnAnimator = null;
    }
    appsRefreshing = false;
    if (b != null && b.refreshAppsBtn != null) {
      b.refreshAppsBtn.setRotation(0f);
      b.refreshAppsBtn.setEnabled(true);
      b.refreshAppsBtn.setClickable(true);
    }
  }

  private void loadAppsAndIcons(boolean forceRefresh) {
    if (device == null) return;
    List<LauncherBridge.AppItem> cached = LauncherBridge.getCachedApps(device.getOriginUuid());
    boolean hasVisibleData = !allApps.isEmpty() || (cached != null && !cached.isEmpty());
    if (cached != null && allApps.isEmpty()) {
      allApps.clear();
      allApps.addAll(cached);
      appByPkg.clear();
      for (LauncherBridge.AppItem a : cached) appByPkg.put(a.pkg, a);
      rebuildFilteredApps();
    }
    appsLoaded = hasVisibleData;
    b.gridEmptyText.setVisibility(View.GONE);

    // 全量列表未就绪前：先把本地收藏（含上次缓存的中文应用名）立即渲染到「收藏」分区，不让用户干看空白 Loading
    boolean earlyFavsShown = false;
    if (!hasVisibleData) {
      java.util.Set<String> favPkgs = AppStore.getFavorites(device.getOriginUuid());
      if (!favPkgs.isEmpty()) {
        Map<String, String> nameMap = new HashMap<>();
        for (AppStore.RecentApp r : AppStore.getRecents(device.getOriginUuid())) {
          if (r.name != null && !r.name.isEmpty()) nameMap.put(r.pkg, r.name);
        }
        nameMap.putAll(LauncherBridge.getCachedAppNames(device));
        for (String pkg : favPkgs) {
          String nm = nameMap.get(pkg);
          if (nm == null || nm.isEmpty()) nm = pkg;
          appByPkg.put(pkg, new LauncherBridge.AppItem(pkg, nm, ""));
        }
        rebuildFilteredApps(); // appsLoaded=false 时只生成收藏区，不提前渲染「全部应用」
        earlyFavsShown = true;
        b.appGrid.setVisibility(View.VISIBLE);
        b.appGrid.setAlpha(1f);
      }
    }
    // 有完整缓存：秒显全部且隐藏 Loading；有提前收藏：显示收藏，Loading 指示移到下方避开收藏；完全无数据：居中 Loading
    b.appGrid.setAlpha(hasVisibleData || earlyFavsShown ? 1f : 0f);
    b.gridLoading.setVisibility(hasVisibleData ? View.GONE : View.VISIBLE);
    setGridLoadingCentered(!hasVisibleData && earlyFavsShown);

    final int loadToken = ++appLoadSeq;
    AppsRender firstRender = (apps, kickAfter) -> {
      if (isFinishing() || isDestroyed() || b == null || loadToken != appLoadSeq) return;
      android.util.Log.i("Easycontrol_launcher", "apps grid rendered count=" + (apps != null ? apps.size() : 0) + " kick=" + kickAfter + " costFromCreate=" + (System.currentTimeMillis() - onCreateStartMs) + "ms");
      appsLoaded = true;
      allApps.clear();
      allApps.addAll(apps);
      appByPkg.clear();
      for (LauncherBridge.AppItem a : apps) appByPkg.put(a.pkg, a);
      rebuildFilteredApps();
      b.appGrid.setAlpha(1f);
      b.gridLoading.setVisibility(View.GONE);
      setGridLoadingCentered(false);
      final java.io.File cacheDir = LauncherBridge.iconCacheDir(this, device, apps);
      List<String> pkgs = new ArrayList<>();
      for (LauncherBridge.AppItem a : apps) pkgs.add(a.pkg);
      LauncherBridge.fetchIcons(device, pkgs, cacheDir, icons -> {
        if (isFinishing() || isDestroyed() || b == null || loadToken != appLoadSeq) return;
        iconMap.putAll(icons);
        appAdapter.notifyDataSetChanged();
      });
      if (kickAfter) kickDeviceStatusAndSdkNow();
      if (forceRefresh || appsRefreshing) stopAppsRefreshSpin();
    };
    final boolean hadCacheAtStart = LauncherBridge.hasAnyCachedApps(device.getOriginUuid());
    LauncherBridge.loadLauncherApps(device, forceRefresh,
      // 首返：有缓存时立即铺满列表（稍后由 silentCb 完成后补状态）；无缓存/强制刷新时本次本身就是新鲜拉取，直接完成后启动状态
      apps -> firstRender.run(apps, !hadCacheAtStart || forceRefresh),
      // 静默新鲜刷新：列表内容变化才原地更新（不闪屏、不重建未变列表），完成后立即启动状态轮询
      (apps, changed) -> {
        if (changed && !apps.isEmpty()) firstRender.run(apps, false);
        kickDeviceStatusAndSdkNow();
        stopAppsRefreshSpin();
      });
  }

  // ===== 跨窗口切换 Surface 过渡封面：先 PixelCopy 抓当前帧，切换后盖在 Surface 上方直到新帧渲染再淡出 =====
  private static Bitmap sTransitionFrame;
  private static long sTransitionFrameAtMs = 0L;
  private static final android.os.Handler uiStaticHandler = new android.os.Handler(android.os.Looper.getMainLooper());

  public static void captureTransitionSnapshot(SurfaceView sv, long maxWaitMs, Runnable onDone) {
    AppData.uiHandler.post(() -> {
      final boolean[] finished = {false};
      final Runnable finishOnce = () -> {
        if (finished[0]) return;
        finished[0] = true;
        if (onDone != null) onDone.run();
      };
      uiStaticHandler.postDelayed(finishOnce, maxWaitMs);
      if (sv == null || Build.VERSION.SDK_INT < 26 || sv.getWidth() <= 0 || sv.getHeight() <= 0
          || sv.getHolder() == null || sv.getHolder().getSurface() == null || !sv.getHolder().getSurface().isValid()) {
        finishOnce.run();
        return;
      }
      try {
        final Bitmap raw = Bitmap.createBitmap(sv.getWidth(), sv.getHeight(), Bitmap.Config.ARGB_8888);
        PixelCopy.request(sv, raw, result -> {
          if (result == PixelCopy.SUCCESS && !raw.isRecycled()) {
            sTransitionFrame = raw;
            sTransitionFrameAtMs = System.currentTimeMillis();
            LauncherSmallPanels.sTransitionFrameRef.set(raw);
            LauncherSmallPanels.sTransitionFrameTime.set(sTransitionFrameAtMs);
            // 静态过渡帧只服务跨窗口切换动画（4 秒过期），超时后主动释放引用，避免整屏 Bitmap 长期滞留
            uiStaticHandler.postDelayed(() -> {
              if (sTransitionFrame == raw) sTransitionFrame = null;
              if (LauncherSmallPanels.sTransitionFrameRef.compareAndSet(raw, null)) {
                LauncherSmallPanels.sTransitionFrameTime.set(0L);
              }
            }, 5000L);
          } else if (!raw.isRecycled()) {
            raw.recycle();
          }
          finishOnce.run();
        }, uiStaticHandler);
      } catch (Throwable ignored) {
        finishOnce.run();
      }
    });
  }

  // 在视频容器里盖一张最近抓取的过渡帧，等新解码帧出来后自动淡出移除（不拦截触摸）
  private void attachTransitionCover(FrameLayout box) {
    if (b == null || sTransitionFrame == null || sTransitionFrame.isRecycled()) return;
    if (System.currentTimeMillis() - sTransitionFrameAtMs > 4000L) { sTransitionFrame = null; return; }
    final Bitmap bmp = sTransitionFrame;
    sTransitionFrame = null; // 一次性消费，防止后续打开应用误贴旧封面
    if (clientController == null) return;
    final long baseFrameAt = clientController.getLastRenderedFrameAtMs();
    ImageView cover = new ImageView(this);
    cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
    cover.setImageBitmap(bmp);
    ViewGroup.LayoutParams slp = clientController.getTextureView().getLayoutParams();
    int w = slp != null && slp.width > 0 ? slp.width : box.getWidth();
    int h = slp != null && slp.height > 0 ? slp.height : box.getHeight();
    box.addView(cover, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
    final long startAt = System.currentTimeMillis();
    final Runnable[] poll = new Runnable[1];
    poll[0] = () -> {
      if (box.getParent() == null || closedActivity()) {
        try { box.removeView(cover); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        return;
      }
      boolean newFrame = clientController.getLastRenderedFrameAtMs() > baseFrameAt;
      boolean timeout = System.currentTimeMillis() - startAt > 1100L;
      if (newFrame || timeout) {
        cover.animate().alpha(0f).setDuration(130L).withEndAction(() -> {
          try { if (cover.getParent() instanceof ViewGroup) ((ViewGroup) cover.getParent()).removeView(cover); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }).start();
      } else {
        uiStaticHandler.postDelayed(poll[0], 45L);
      }
    };
    uiStaticHandler.postDelayed(poll[0], 60L);
  }

  private void rebuildFilteredApps() {
    if (b == null) return;
    String kw = String.valueOf(b.launcherSearch.getText()).trim().toLowerCase(java.util.Locale.ROOT);
    gridItems.clear();
    if (!kw.isEmpty()) {
      // 搜索态：直接展示匹配结果平铺网格，不加分区标题
      for (LauncherBridge.AppItem a : allApps) {
        if (a.pkg.toLowerCase(java.util.Locale.ROOT).contains(kw)
            || a.name.toLowerCase(java.util.Locale.ROOT).contains(kw)) gridItems.add(RowItem.ofApp(a));
      }
    } else if (device != null) {
      String su = device.getOriginUuid();
      // 1) 收藏在最上面，无数量上限（全部收藏项完整展示）
      List<LauncherBridge.AppItem> favItems = new ArrayList<>();
      for (String pkg : AppStore.getFavorites(su)) {
        LauncherBridge.AppItem a = appByPkg.get(pkg);
        if (a != null) favItems.add(a);
      }
      if (!favItems.isEmpty()) {
        gridItems.add(RowItem.header(1));
        for (LauncherBridge.AppItem a : favItems) gridItems.add(RowItem.ofApp(a));
      }
      // 2) 「最近运行」区块不展示；全量列表未加载完前（appsLoaded=false）只先展示上方「收藏」分区，不提前显示半截全部应用
      if (appsLoaded) {
        gridItems.add(RowItem.header(3));
        for (LauncherBridge.AppItem a : allApps) gridItems.add(RowItem.ofApp(a));
      }
    }
    if (appAdapter != null) appAdapter.notifyDataSetChanged();
    boolean hasApp = false;
    for (RowItem ri : gridItems) if (!ri.isHeader()) { hasApp = true; break; }
    if (appsLoaded) {
      // 数据就绪：收起 Loading，平滑淡入显示应用列表（空结果则显示提示文案）
      b.gridLoading.setVisibility(View.GONE);
      b.gridEmptyText.setVisibility(hasApp ? View.GONE : View.VISIBLE);
      b.appGrid.setVisibility(View.VISIBLE);
      b.appGrid.animate().cancel();
      b.appGrid.animate().alpha(1f).setDuration(260L).start();
    }
  }



  // ===== 单块扩展屏会话托管 =====
  private void startLauncherSession() {
    if (listOnlyMode) { dismissSplashCover(); return; } // 列表兜底模式不预建虚拟屏
    if (connectingSession || streamConnected || device == null) return;
    Integer cachedSdk = LauncherBridge.getCachedRemoteSdk(device);
    if (cachedSdk != null && cachedSdk > 0 && cachedSdk < MIN_EXTEND_SDK) {
      // 低版本不支持扩展屏：不预建虚拟屏，应用列表照常通过 ADB 浏览，点图标时直接弹不支持提示
      connectingSession = false;
      dismissSplashCover();
      return;
    }
    final String originUuid = device.getOriginUuid();
    // 从小窗/最小化恢复时：同一块虚拟屏会话仍在后台存活，直接复用不新建虚拟屏；
    // 首页设备卡「桌面投屏」按钮强制新建时跳过复用，始终创建新会话
    String existingSu = forceNewSession ? null : Client.findLauncherSessionUuid(originUuid);
    if (existingSu != null && Client.getDevice(existingSu) != null && Client.getClientController(existingSu) != null) {
      sessionUuid = existingSu;
      streamConnected = true;
      clientController = Client.getClientController(sessionUuid);
      currentAppPkg = clientController.launcherCurrentPkg;
      clientController.viewMode = 3;
      clientController.setLauncherFullView(this);
      Client.prewarmTaskSwitchDaemon(sessionUuid);
      sessionVdDisplayId = -1;
      ensureSessionVdIdResolved();
      attachSurfaceView();
      b.appGrid.postDelayed(this::sendSurfaceMaxSize, 300L);
      b.appGrid.postDelayed(this::sendSurfaceMaxSize, 1200L);
      // 从悬浮小窗 / Mini 恢复全屏：恢复与切出前（或小窗内切换后）一致的页面状态
      if (clientController.launcherUiState == S_APP) { showAppLayer(false); attachTransitionCover(b.surfaceBox); }
      else if (clientController.launcherUiState == S_RECENTS) { showDesktop(false); openRecents(false); }
      else showDesktop(false);
      return;
    }
    connectingSession = true;
    Device d = device.clone(UUID.randomUUID().toString());
    d.ephemeral = true;
    d.castMode = CastMode.EXTEND; // 单块扩展屏，所有 APP 在这块屏内切换
    d.launcherVdKey = launcherVdKey; // 强制新建时携带唯一 holder key，使用全新扩展屏
    d.launcherHosted = true;
    d.startApp = "";
    d.showNavBarOnConnect = true; // 悬浮导航胶囊默认常驻显示（桌面投屏与小窗共用）
    d.dragResize = false;
    d.changeToFullOnConnect = false;
    d.changeResolutionOnRunning = false;
    if (forceNewSession) {
      final String newUuid = d.uuid;
      Client.startDevice(d, ok -> runOnUiThread(() -> onLauncherConnected(ok, newUuid)), this);
    } else {
      Client.registerLauncherCallback(originUuid, ok -> runOnUiThread(() -> onLauncherConnected(ok, null)));
      Client.startDevice(d, null, this);
    }
  }

  // 会话连接结果统一处理；targetUuid 非空时为「强制新建」的会话，避免与同设备旧会话混淆
  private void onLauncherConnected(boolean ok, String targetUuid) {
    connectingSession = false;
    String originUuid = device != null ? device.getOriginUuid() : null;
    if (isFinishing() || isDestroyed()) {
      if (ok && !keepSessionOnDestroy) {
        String su = targetUuid != null ? targetUuid : Client.findLauncherSessionUuid(originUuid);
        if (su != null) Client.sendAction(su, "close", null, 0);
      }
      return;
    }
    if (ok) {
      String activeSu = targetUuid != null ? targetUuid : Client.findLauncherSessionUuid(originUuid);
      if (activeSu != null) sessionUuid = activeSu;
      streamConnected = sessionUuid != null;
      if (streamConnected) {
        clientController = Client.getClientController(sessionUuid);
        setupLauncherPerfHud();
        if (clientController != null) {
          clientController.viewMode = 3;
          clientController.setLauncherFullView(this);
        }
        Client.prewarmTaskSwitchDaemon(sessionUuid);
        sessionVdDisplayId = -1;
        ensureSessionVdIdResolved();
        attachSurfaceView();
        b.appGrid.postDelayed(this::sendSurfaceMaxSize, 300L);
        b.appGrid.postDelayed(this::sendSurfaceMaxSize, 1200L);
      }
      String toOpen = pendingOpenPkg;
      pendingOpenPkg = null;
      if (toOpen != null && streamConnected) {
        switchSessionAppWhenReady(toOpen);
      } else if (uiState == S_APP && currentAppPkg != null && !currentAppPkg.isEmpty() && streamConnected) {
        switchSessionAppWhenReady(currentAppPkg);
      } else if (!streamConnected) {
        dismissSplashCover();
        showDesktop(true);
      }
    } else {
      // 进入桌面投屏预建虚拟屏失败：保持 APP 列表可见可用且不弹失败提示，仅记录状态，等用户点 APP 时再弹框说明
      streamConnected = false;
      vdConnectFailed = true;
      dismissSplashCover();
      if (uiState == S_APP) showDesktop(true);
    }
  }

  private void attachSurfaceView() {
    if (clientController == null || b == null) return;
    SurfaceView sv = clientController.getTextureView();
    if (sv.getParent() != b.surfaceBox || b.surfaceBox.getChildCount() != 1) {
      b.surfaceBox.removeAllViews();
      if (sv.getParent() instanceof ViewGroup) ((ViewGroup) sv.getParent()).removeView(sv);
      FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
      b.surfaceBox.addView(sv, lp);
    }
    sendSurfaceMaxSize();
  }

  private void sendSurfaceMaxSize() {
    if (clientController == null || closedActivity()) return;
    int w = b.surfaceBox.getWidth();
    int h = b.surfaceBox.getHeight();
    if (w <= 0 || h <= 0) {
      android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
      w = dm.widthPixels;
      h = dm.heightPixels - UiTheme.dp(this, 40f);
    }
    ByteBuffer bb = ByteBuffer.allocate(8);
    bb.putInt(w);
    bb.putInt(h);
    bb.flip();
    clientController.handleAction("updateMaxSize", bb, 0);
  }

  private boolean closedActivity() {
    return isFinishing() || isDestroyed() || b == null;
  }

  private int resolveVdDisplayId() {
    return sessionVdDisplayId;
  }

  private void ensureSessionVdIdResolved() {
    if (sessionVdDisplayId > 0 || device == null) return;
    try {
      if (clientController != null) {
        int tid = clientController.getTargetImeDisplayId();
        if (tid > 0) {
          sessionVdDisplayId = tid;
          if (uiState == S_RECENTS) refreshTasksFromRemoteAsync();
          return;
        }
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    LauncherBridge.resolveNewestSessionVd(device, id -> {
      if (id > 0 && sessionVdDisplayId <= 0) {
        sessionVdDisplayId = id;
        if (uiState == S_RECENTS) refreshTasksFromRemoteAsync();
      }
    });
  }

  // ===== APP 打开 / 切换 / 桌面 =====
  private void switchSessionAppWhenReady(String pkg) {
    // 只有当前真的弹着「正在启动」冷启动封面时才需要定时收起；后台任务热恢复直接露画面不弹封面
    boolean splashShowing = b != null && b.splashCover.getVisibility() == View.VISIBLE;
    final String su = sessionUuid;
    if (splashShowing) {
      scheduleDismissSplash(10000L); // 安全兜底：即使异常最终也不永久停在封面
      Client.switchAppWhenReady(su, pkg, 12000L, () -> scheduleDismissSplash(450L));
    } else {
      mainHandler.removeCallbacks(hideSplashTask);
      Client.switchAppWhenReady(su, pkg, 12000L, null);
    }
  }

  private boolean isTaskInSessionRecents(String pkg) {
    if (pkg == null) return false;
    synchronized (recentCards) {
      for (RecentCard c : recentCards) if (pkg.equals(c.pkg)) return true;
    }
    return false;
  }

  // scrcpy new_display 扩展虚拟屏最低支持 Android 10（API 29）；低于此版本直接提示不支持，绝不发起投屏尝试
  private static final int MIN_EXTEND_SDK = 29;

  private void openAppFromGrid(String pkg) {
    Integer sdk = LauncherBridge.getCachedRemoteSdk(device);
    if (sdk != null && sdk > 0 && sdk < MIN_EXTEND_SDK) {
      showVdUnavailableDialog(true); // 低版本不支持虚拟屏：点 APP 时弹框提示，不发起任何投屏尝试
      return;
    }
    if (sdk == null) {
      // 首次尚未查到 SDK：先查一次再分流，低版本或不支持时不发起投屏，弹框提示；不阻断长按菜单
      LauncherBridge.queryRemoteSdk(device, checked -> {
        if (closedActivity()) return;
        if (checked > 0 && checked < MIN_EXTEND_SDK) {
          showVdUnavailableDialog(true);
          return;
        }
        if (listOnlyMode || vdConnectFailed) {
          showVdUnavailableDialog(false);
          return;
        }
        openAppFromGridInternal(pkg);
      });
      return;
    }
    if (listOnlyMode || vdConnectFailed) {
      showVdUnavailableDialog(false);
      return;
    }
    openAppFromGridInternal(pkg);
  }

  // 点击 APP 时的弹框提示（与编码不支持提示同款底部 Soft UI 对话框）
  private void showVdUnavailableDialog(boolean versionTooLow) {
    if (closedActivity()) return;
    try {
      top.saymzx.easycontrol.app.ui.UiBottomSheetDialog sheet =
        new top.saymzx.easycontrol.app.ui.UiBottomSheetDialog(this, false)
          .setTitle(getString(R.string.ui_launcher_vd_dialog_title))
          .setCloseVisible(true);
      TextView body = new TextView(this);
      body.setText(versionTooLow ? getString(R.string.ui_launcher_vd_dialog_msg_version)
        : getString(R.string.ui_launcher_vd_dialog_msg_fail));
      body.setTextSize(14.5f);
      body.setTextColor(UiTheme.text(this));
      body.setLineSpacing(0f, 1.25f);
      int px = UiTheme.dp(this, 20f);
      body.setPadding(px, UiTheme.dp(this, 2f), px, UiTheme.dp(this, 6f));
      sheet.setScrollContent(body, 300f);
      sheet.addButton(getString(R.string.ui_launcher_vd_dialog_ok), top.saymzx.easycontrol.app.ui.UiBottomSheetDialog.BUTTON_PRIMARY, (Runnable) null);
      sheet.show();
    } catch (Exception e) {
      Toast.makeText(this, versionTooLow ? R.string.ui_launcher_vd_dialog_msg_version : R.string.ui_launcher_vd_dialog_msg_fail,
        Toast.LENGTH_LONG).show();
    }
  }

  private void openAppFromGridInternal(String pkg) {
    boolean warmResume = isTaskInSessionRecents(pkg); // 已在本次会话打开过的应用按后台热恢复处理，不再弹启动封面
    LauncherBridge.AppItem item = appByPkg.get(pkg);
    String name = item != null ? item.name : pkg;
    if (device != null) AppStore.addRecent(device.getOriginUuid(), pkg, name);
    currentAppPkg = pkg;
    if (clientController != null) clientController.launcherCurrentPkg = pkg;
    bumpRecentCard(pkg, name);

    boolean sessionAlive = sessionUuid != null && Client.getDevice(sessionUuid) != null;
    // 先决定封面显隐（在 switchSessionAppWhenReady 之前完成，后者据此决定是否需定时收起封面）
    if (!warmResume || !streamConnected || !sessionAlive) {
      showSplashFor(pkg, name); // 仅真正冷启动的新应用显示启动封面
    } else {
      dismissSplashCover(); // 已在后台运行的应用直接露出画面
    }
    if (streamConnected && sessionAlive) {
      switchSessionAppWhenReady(pkg);
    } else {
      pendingOpenPkg = pkg;
      if (!connectingSession) {
        streamConnected = false;
        sessionUuid = null;
        startLauncherSession();
      }
    }
    showAppLayer(true);
  }

  private void switchToTaskFromRecents(RecentCard card) {
    if (device != null) AppStore.addRecent(device.getOriginUuid(), card.pkg, card.name);
    currentAppPkg = card.pkg;
    if (clientController != null) clientController.launcherCurrentPkg = card.pkg;
    bumpRecentCard(card.pkg, card.name);
    // 多任务切换默认都是后台已运行任务：不弹「正在启动」封面，直接展示原应用画面（先收起可能残留的封面）
    dismissSplashCover();
    if (streamConnected && sessionUuid != null && Client.getDevice(sessionUuid) != null) {
      switchSessionAppWhenReady(card.pkg);
    } else {
      pendingOpenPkg = card.pkg;
      startLauncherSession();
    }
    showAppLayer(true);
  }

  private void bumpRecentCard(String pkg, String name) {
    LauncherRecentStore.bump(recentCards, pkg, name);
    if (recentAdapter != null) recentAdapter.notifyDataSetChanged();
  }

  private void showSplashFor(String pkg, String name) {
    if (b == null) return;
    b.splashName.setText(name != null ? name : pkg);
    Bitmap bmp = iconMap.get(pkg);
    if (bmp != null) AppLetterIcon.applyBitmap(b.splashIcon, b.splashIconLetter, b.splashIconBg, bmp);
    else AppLetterIcon.apply(b.splashIcon, b.splashIconLetter, b.splashIconBg, pkg, name);
    b.splashHint.setText(streamConnected ? R.string.ui_launcher_loading_app : R.string.ui_launcher_apps_loading);
    b.splashCover.setAlpha(1f);
    b.splashCover.setVisibility(View.VISIBLE);
  }

  private void scheduleDismissSplash(long delayMs) {
    mainHandler.removeCallbacks(hideSplashTask);
    mainHandler.postDelayed(hideSplashTask, delayMs);
  }

  private void dismissSplashCover() {
    if (b == null || closedActivity()) return;
    b.splashCover.animate().cancel();
    b.splashCover.animate().alpha(0f).setDuration(220L).withEndAction(() -> {
      if (b != null) b.splashCover.setVisibility(View.GONE);
    }).start();
  }

  private void showAppLayer(boolean animate) {
    if (b == null) return;
    uiState = S_APP;
    syncStatusTimer();
    if (clientController != null) clientController.launcherUiState = S_APP;
    mainHandler.removeCallbacks(desktopResetTask);
    b.desktopLayer.animate().cancel();
    b.appLayer.animate().cancel();
    b.appLayer.bringToFront();
    // appLayer 始终保持 VISIBLE（SurfaceView 不销毁、秒切）；桌面层隐藏即可
    b.appLayer.setVisibility(View.VISIBLE);
    b.appLayer.setAlpha(1f);
    if (animate) {
      b.appLayer.setScaleX(0.86f);
      b.appLayer.setScaleY(0.86f);
      b.appLayer.setAlpha(0f);
      b.appLayer.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(280L)
        .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
      b.desktopLayer.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(240L).withEndAction(() -> {
        if (uiState != S_DESKTOP && b != null) b.desktopLayer.setVisibility(View.GONE);
      }).start();
    } else {
      b.appLayer.setScaleX(1f);
      b.appLayer.setScaleY(1f);
      b.desktopLayer.setVisibility(View.GONE);
      b.desktopLayer.setAlpha(1f);
      b.desktopLayer.setScaleX(1f);
      b.desktopLayer.setScaleY(1f);
    }
  }

  private final Runnable desktopResetTask = () -> {
    if (uiState == S_DESKTOP && b != null) {
      b.desktopLayer.setAlpha(1f);
      b.desktopLayer.setScaleX(1f);
      b.desktopLayer.setScaleY(1f);
    }
  };

  private void showDesktop(boolean animate) {
    if (b == null) return;
    rebuildFilteredApps(); // 回到桌面时同步最新收藏与最近运行
    final String leavingPkg = currentAppPkg;
    uiState = S_DESKTOP;
    syncStatusTimer();
    if (clientController != null) clientController.launcherUiState = S_DESKTOP;
    if (leavingPkg != null && !leavingPkg.isEmpty()) captureSnapshot(leavingPkg, null);
    b.recentsLayer.setVisibility(View.GONE);
    b.desktopLayer.setVisibility(View.VISIBLE);
    b.desktopLayer.bringToFront();
    b.desktopLayer.animate().cancel();
    b.appLayer.animate().cancel();
    // appLayer 在桌面下方继续保活 Surface（不 GONE，不触发 surfaceDestroyed）
    b.appLayer.setVisibility(View.VISIBLE);
    b.appLayer.setAlpha(1f);
    if (animate) {
      b.desktopLayer.setScaleX(0.93f);
      b.desktopLayer.setScaleY(0.93f);
      b.desktopLayer.setAlpha(0.4f);
      b.desktopLayer.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260L)
        .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
    } else {
      b.desktopLayer.setAlpha(1f);
      b.desktopLayer.setScaleX(1f);
      b.desktopLayer.setScaleY(1f);
    }
  }

  // ===== 多任务（Recents） =====
  private void initDeviceStatusChips() {
    if (b == null || b.deviceStatusBar == null) return;
    if (batteryStatusIcon != null) {
      applyDeviceStatus(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device != null ? device.getOriginUuid() : null));
      return;
    }
    b.deviceStatusBar.removeAllViews();
    android.content.res.ColorStateList subTint = android.content.res.ColorStateList.valueOf(UiTheme.color(this, R.color.ui_text_secondary));

    batteryStatusIcon = new top.saymzx.easycontrol.app.client.view.BatteryNumView(this);
    batteryStatusIcon.setOnClickListener(v -> showDeviceInfoDialog());
    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(UiTheme.dp(this, 40f), UiTheme.dp(this, 30f));
    bLp.leftMargin = UiTheme.dp(this, 2f);
    b.deviceStatusBar.addView(batteryStatusIcon, bLp);

    screenStatusIcon = new android.widget.ImageView(this);
    screenStatusIcon.setImageResource(R.drawable.ui_ic_sun);
    screenStatusIcon.setImageTintList(subTint);
    screenStatusIcon.setPadding(UiTheme.dp(this, 5f), UiTheme.dp(this, 5f), UiTheme.dp(this, 5f), UiTheme.dp(this, 5f));
    screenStatusIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    screenStatusIcon.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    screenStatusIcon.setOnClickListener(v -> showDeviceInfoDialog());
    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(UiTheme.dp(this, 32f), UiTheme.dp(this, 30f));
    sLp.leftMargin = UiTheme.dp(this, 2f);
    b.deviceStatusBar.addView(screenStatusIcon, sLp);

    if (device != null) applyDeviceStatus(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device.getOriginUuid()));
  }

  private void applyDeviceStatus(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.Status s) {
    if (b == null || batteryStatusIcon == null || screenStatusIcon == null || s == null) return;
    menuLightOn = s.awake;
    if (launcherPanel != null) launcherPanel.setLightState(menuLightOn, this);
    batteryStatusIcon.setState(s.batteryPct, s.charging || s.fullOnPlug);
    batteryStatusIcon.setContentDescription(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.batteryLabel(this, s));
    screenStatusIcon.setImageResource(s.awake ? R.drawable.ui_ic_sun : R.drawable.ui_ic_moon);
    screenStatusIcon.setContentDescription(getString(s.awake ? R.string.ui_dev_st_awake : R.string.ui_dev_st_asleep));
  }

  // 桌面投屏接入性能信息 HUD：挂在根容器最上层（遵循全局 HUD 开关/指标/横竖样式），默认右上角刷新键下方不遮标题
  private void setupLauncherPerfHud() {
    if (b == null) return;
    if (perfHud == null) perfHud = new PerfHud(this);
    perfHud.attach(b.rootFrame, false, null);
    if (!launcherHudPosed) {
      launcherHudPosed = true;
      b.rootFrame.post(() -> {
        if (perfHud != null && b != null) {
          perfHud.placeTopRightTransient(UiTheme.dp(this, 142f), UiTheme.dp(this, 12f));
        }
      });
    }
    if (clientController != null) clientController.registerPerfHud(perfHud);
  }

  private void refreshDeviceStatus() {
    if (device == null) return;
    applyDeviceStatus(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device.getOriginUuid()));
    top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.fetch(device,
      clientController != null ? clientController.getSessionAdb() : null, s -> {
      if (b != null && !closedActivity()) applyDeviceStatus(s);
    });
  }

  // ===== 目标设备完整信息弹窗：点击状态图标打开，单条 ADB 命令批量拉取所有只读信息 =====
  private void showDeviceInfoDialog() {
    if (closedActivity()) return;
    if (infoDialog != null && infoDialog.isShowing()) return;
    infoValViews.clear();
    top.saymzx.easycontrol.app.ui.UiBottomSheetDialog sheet =
      new top.saymzx.easycontrol.app.ui.UiBottomSheetDialog(this, false)
        .setTitle(device != null ? device.name : getString(R.string.ui_dinfo_title))
        .setSubtitle(getString(R.string.ui_dinfo_title))
        .setCloseVisible(true);

    android.widget.ImageView refreshIv = new android.widget.ImageView(this);
    refreshIv.setImageResource(R.drawable.ui_ic_refresh);
    refreshIv.setColorFilter(UiTheme.textSecondary(this));
    refreshIv.setPadding(UiTheme.dp(this, 8f), UiTheme.dp(this, 8f), UiTheme.dp(this, 8f), UiTheme.dp(this, 8f));
    refreshIv.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    refreshIv.setContentDescription(getString(R.string.ui_dinfo_refresh));
    refreshIv.setOnClickListener(v -> loadDeviceFullInfo());
    sheet.addHeaderAction(refreshIv);

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);

    infoLoadingRow = new LinearLayout(this);
    infoLoadingRow.setOrientation(LinearLayout.HORIZONTAL);
    infoLoadingRow.setGravity(Gravity.CENTER_VERTICAL);
    infoLoadingRow.setPadding(UiTheme.dp(this, 4f), UiTheme.dp(this, 2f), UiTheme.dp(this, 4f), UiTheme.dp(this, 8f));
    android.widget.ProgressBar pb = new android.widget.ProgressBar(this);
    pb.setIndeterminate(true);
    pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(UiTheme.primary(this)));
    LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(UiTheme.dp(this, 18f), UiTheme.dp(this, 18f));
    pbLp.setMarginEnd(UiTheme.dp(this, 8f));
    infoLoadingRow.addView(pb, pbLp);
    infoLoadingText = new TextView(this);
    infoLoadingText.setTextSize(12f);
    infoLoadingText.setTextColor(UiTheme.textSecondary(this));
    infoLoadingText.setText(R.string.ui_dinfo_loading);
    infoLoadingRow.addView(infoLoadingText);
    root.addView(infoLoadingRow);

    // 先用当前已知状态/缓存预填电池/网络/屏幕，加载完成后补全所有详情
    top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.Status cached =
      top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device != null ? device.getOriginUuid() : null);

    LinearLayout sysCard = addInfoCard(root, getString(R.string.ui_dinfo_sec_sys));
    addInfoRow(sysCard, "brand", getString(R.string.ui_dinfo_l_brand));
    addInfoRow(sysCard, "code", getString(R.string.ui_dinfo_l_code));
    addInfoRow(sysCard, "android", getString(R.string.ui_dinfo_l_android));
    addInfoRow(sysCard, "patch", getString(R.string.ui_dinfo_l_patch));
    addInfoRow(sysCard, "build", getString(R.string.ui_dinfo_l_build));
    addInfoRow(sysCard, "cpu", getString(R.string.ui_dinfo_l_cpu));
    addInfoRow(sysCard, "uptime", getString(R.string.ui_dinfo_l_uptime));

    LinearLayout scrCard = addInfoCard(root, getString(R.string.ui_dinfo_sec_screen));
    addInfoRow(scrCard, "scrstate", getString(R.string.ui_dinfo_l_scrstate));
    addInfoRow(scrCard, "res", getString(R.string.ui_dinfo_l_res));
    addInfoRow(scrCard, "dpi", getString(R.string.ui_dinfo_l_dpi));
    addInfoRow(scrCard, "inch", getString(R.string.ui_dinfo_l_inch));

    LinearLayout batCard = addInfoCard(root, getString(R.string.ui_dinfo_sec_bat));
    addInfoRow(batCard, "batlevel", getString(R.string.ui_dinfo_l_batlevel));
    addInfoRow(batCard, "batsrc", getString(R.string.ui_dinfo_l_batsrc));
    addInfoRow(batCard, "bathealth", getString(R.string.ui_dinfo_l_bathealth));
    addInfoRow(batCard, "batvt", getString(R.string.ui_dinfo_l_batvt));
    addInfoRow(batCard, "battech", getString(R.string.ui_dinfo_l_battech));
    if (cached != null) {
      setInfoVal("batlevel", getString(R.string.ui_dinfo_l_batlevel), cached.batteryPct + "%" + (cached.charging ? " · " + getString(R.string.ui_dinfo_v_charging) : (cached.fullOnPlug ? " · " + getString(R.string.ui_dinfo_v_full) : "")));
      setInfoVal("scrstate", getString(R.string.ui_dinfo_l_scrstate), getString(cached.awake ? R.string.ui_dev_st_awake : R.string.ui_dev_st_asleep));
    }

    LinearLayout netCard = addInfoCard(root, getString(R.string.ui_dinfo_sec_net));
    addInfoRow(netCard, "nettype", getString(R.string.ui_dinfo_l_nettype));
    addInfoRow(netCard, "wifiinfo", getString(R.string.ui_dinfo_l_wifiinfo));
    addInfoRow(netCard, "gsm", getString(R.string.ui_dinfo_l_gsm));
    addInfoRow(netCard, "ipv4", getString(R.string.ui_dinfo_l_ipv4));
    addInfoRow(netCard, "ipv6", getString(R.string.ui_dinfo_l_ipv6));

    LinearLayout memCard = addInfoCard(root, getString(R.string.ui_dinfo_sec_mem));
    addInfoRow(memCard, "ram", getString(R.string.ui_dinfo_l_ram));
    addInfoRow(memCard, "storage", getString(R.string.ui_dinfo_l_storage));
    top.saymzx.easycontrol.app.helper.LauncherMemStats.Snapshot ms = device != null
      ? top.saymzx.easycontrol.app.helper.LauncherMemStats.getCached(device.getOriginUuid()) : null;
    if (ms != null) {
      setInfoVal("ram", getString(R.string.ui_dinfo_l_ram),
        String.format(java.util.Locale.ROOT, "%.1f / %.1f GB（可用 %.1f GB）",
          ms.usedKb / 1048576f, ms.totalKb / 1048576f, Math.max(0f, (ms.totalKb - ms.usedKb) / 1048576f)));
    }

    sheet.setScrollContent(root, 520f);
    sheet.setOnDismissListener(d -> {
      infoDialog = null;
      infoValViews.clear();
    });
    infoDialog = sheet;
    sheet.show();
    loadDeviceFullInfo();
  }

  private LinearLayout addInfoCard(LinearLayout parent, String title) {
    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(UiTheme.dp(this, 12f), UiTheme.dp(this, 8f), UiTheme.dp(this, 12f), UiTheme.dp(this, 8f));
    card.setBackground(UiTheme.roundStroke(UiTheme.surface(this), UiTheme.dp(this, 14f),
      UiTheme.divider(this), UiTheme.strokePx(this, 1f)));
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    clp.setMargins(0, UiTheme.dp(this, 4f), 0, UiTheme.dp(this, 6f));
    parent.addView(card, clp);
    TextView t = new TextView(this);
    t.setText(title);
    t.setTextSize(12f);
    t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    t.setTextColor(UiTheme.primaryText(this));
    t.setPadding(0, 0, 0, UiTheme.dp(this, 4f));
    card.addView(t);
    return card;
  }

  private void addInfoRow(LinearLayout card, String key, String label) {
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.TOP);
    row.setPadding(0, UiTheme.dp(this, 4f), 0, UiTheme.dp(this, 4f));
    TextView l = new TextView(this);
    l.setText(label);
    l.setTextSize(12f);
    l.setTextColor(UiTheme.textSecondary(this));
    l.setSingleLine(true);
    LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(UiTheme.dp(this, 96f), ViewGroup.LayoutParams.WRAP_CONTENT);
    row.addView(l, llp);
    TextView v = new TextView(this);
    v.setText("…");
    v.setTextSize(12f);
    v.setTextColor(UiTheme.text(this));
    v.setGravity(Gravity.RIGHT);
    v.setLineSpacing(0f, 1.15f);
    row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    card.addView(row);
    infoValViews.put(key, v);
  }

  private void setInfoVal(String key, String label, String value) {
    TextView tv = infoValViews.get(key);
    if (tv != null) tv.setText(value == null || value.isEmpty() ? "—" : value);
  }

  private void loadDeviceFullInfo() {
    if (device == null || deviceInfoLoading || closedActivity()) return;
    deviceInfoLoading = true;
    if (infoLoadingRow != null) infoLoadingRow.setVisibility(View.VISIBLE);
    if (infoLoadingText != null) {
      infoLoadingText.setText(R.string.ui_dinfo_loading);
      infoLoadingText.setTextColor(UiTheme.textSecondary(this));
    }
    final Device dev = device;
    new Thread(() -> {
      top.saymzx.easycontrol.app.adb.Adb adb = null;
      String out = null;
      try {
        adb = top.saymzx.easycontrol.app.client.tools.AdbTools.newAdb(dev);
        String cmd = "echo __GP__; getprop; "
          + "echo __BAT__; dumpsys battery; "
          + "echo __NET__; dumpsys wifi | grep -m 1 'mWifiInfo'; dumpsys connectivity | grep -m 1 'NetworkAgentInfo{'; "
          + "ip -o -4 addr show 2>/dev/null; ip -o -6 addr show scope global 2>/dev/null; "
          + "echo __SCR__; wm size; wm density; dumpsys power | grep -m 1 'mWakefulness='; dumpsys display | grep -m 1 'mBaseDisplayInfo'; "
          + "echo __MEM__; cat /proc/meminfo | head -n 4; df -k /data | tail -n 1; cat /proc/uptime";
        out = adb.runAdbCmd(cmd);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      final String data = out;
      runOnUiThread(() -> {
        deviceInfoLoading = false;
        if (infoDialog == null || !infoDialog.isShowing() || closedActivity()) return;
        if (data == null || data.trim().isEmpty()) {
          if (infoLoadingText != null) {
            infoLoadingText.setText(R.string.ui_dinfo_fail);
            infoLoadingText.setTextColor(UiTheme.color(this, R.color.ui_error));
          }
          return;
        }
        populateDeviceInfo(data);
        if (infoLoadingRow != null) infoLoadingRow.setVisibility(View.GONE);
      });
    }, "lc-full-dev-info").start();
  }

  private static String propOrEmpty(java.util.Map<String, String> props, String key, String def) {
    String v = props.get(key);
    return v != null ? v : def;
  }

  private void populateDeviceInfo(String out) {
    java.util.Map<String, String> props = new java.util.HashMap<>();
    for (String l : LauncherTextUtils.secText(out, "__GP__", "__BAT__").split("\\r?\\n")) {
      java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\[([^\\]]+)\\]: \\[(.*)\\]").matcher(l.trim());
      if (m.find()) props.put(m.group(1), m.group(2));
    }
    String brandS = propOrEmpty(props, "ro.product.brand", ""), modelS = propOrEmpty(props, "ro.product.model", ""), manu = propOrEmpty(props, "ro.product.manufacturer", "");
    String brandModel = (brandS + " " + modelS).trim();
    if (!manu.isEmpty() && !brandS.equalsIgnoreCase(manu)) brandModel += "（" + manu + "）";
    setInfoVal("brand", "", brandModel);
    setInfoVal("code", "", propOrEmpty(props, "ro.product.device", ""));
    String sdkS = propOrEmpty(props, "ro.build.version.sdk", "");
    setInfoVal("android", "", "Android " + propOrEmpty(props, "ro.build.version.release", "") + (sdkS.isEmpty() ? "" : "（API " + sdkS + "）"));
    setInfoVal("patch", "", propOrEmpty(props, "ro.build.version.security_patch", ""));
    String bid = propOrEmpty(props, "ro.build.display.id", propOrEmpty(props, "ro.build.version.incremental", ""));
    setInfoVal("build", "", bid);
    String plat = propOrEmpty(props, "ro.board.platform", "");
    if (plat.isEmpty()) plat = propOrEmpty(props, "ro.hardware.chipname", "");
    setInfoVal("cpu", "", propOrEmpty(props, "ro.product.cpu.abi", "") + (plat.isEmpty() ? "" : " · " + plat));

    // 电池
    String bPart = LauncherTextUtils.secText(out, "__BAT__", "__NET__");
    int level = -1, scale = 100, status = -1, health = -1, voltage = -1, temp = -1;
    boolean ac = false, usb = false, wl = false;
    String tech = "";
    for (String l : bPart.split("\\r?\\n")) {
      String s = l.trim();
      if (s.startsWith("level:")) level = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("scale:")) { int v = LauncherTextUtils.firstInt(s); if (v > 0) scale = v; }
      else if (s.startsWith("status:")) status = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("health:")) health = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("voltage:")) voltage = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("temperature:")) temp = LauncherTextUtils.firstInt(s);
      else if (s.startsWith("AC powered:")) ac = s.contains("true");
      else if (s.startsWith("USB powered:")) usb = s.contains("true");
      else if (s.startsWith("Wireless powered:")) wl = s.contains("true");
      else if (s.startsWith("technology:")) tech = s.substring(11).trim();
    }
    if (level >= 0) {
      int pct = Math.max(0, Math.min(100, Math.round(level * 100f / scale)));
      String st = status == 5 ? getString(R.string.ui_dinfo_v_full) : (status == 2 ? getString(R.string.ui_dinfo_v_charging) : "");
      setInfoVal("batlevel", "", pct + "%" + (st.isEmpty() ? "" : "（" + st + "）"));
      java.util.List<String> src = new ArrayList<>();
      if (ac) src.add(getString(R.string.ui_dinfo_v_ac));
      if (usb) src.add(getString(R.string.ui_dinfo_v_usb));
      if (wl) src.add(getString(R.string.ui_dinfo_v_wireless));
      setInfoVal("batsrc", "", src.isEmpty() ? getString(R.string.ui_dinfo_v_unplugged) : android.text.TextUtils.join(" + ", src));
    }
    String healthS = "—";
    if (health == 2) healthS = getString(R.string.ui_dinfo_v_good);
    else if (health == 3) healthS = getString(R.string.ui_dinfo_v_overheat);
    else if (health == 4 || health == 5) healthS = getString(R.string.ui_dinfo_v_damage);
    setInfoVal("bathealth", "", healthS);
    String vt = (voltage > 0 ? String.format(java.util.Locale.ROOT, "%.2f V", voltage / 1000f) : "") +
      (temp > 0 ? (voltage > 0 ? " · " : "") + String.format(java.util.Locale.ROOT, "%.1f ℃", temp / 10f) : "");
    setInfoVal("batvt", "", vt);
    setInfoVal("battech", "", tech);

    // 屏幕
    String sPart = LauncherTextUtils.secText(out, "__SCR__", "__MEM__");
    String wake = "";
    int physW = 0, physH = 0, physDpi = 0, overW = 0, overH = 0, overDpi = 0;
    String baseInfo = "";
    for (String l : sPart.split("\\r?\\n")) {
      String s = l.trim();
      if (s.contains("mWakefulness=")) {
        int idx = s.indexOf("mWakefulness=");
        String w = s.substring(idx + "mWakefulness=".length());
        int sp = w.indexOf(' ');
        wake = sp > 0 ? w.substring(0, sp) : w;
      } else if (s.startsWith("Physical size:") || s.startsWith("Override size:")) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\s*x\\s*(\\d+)").matcher(s);
        if (m.find()) {
          int w = Integer.parseInt(m.group(1)), h = Integer.parseInt(m.group(2));
          if (s.startsWith("Override")) { overW = w; overH = h; } else { physW = w; physH = h; }
        }
      } else if (s.startsWith("Physical density:") || s.startsWith("Override density:")) {
        int d = LauncherTextUtils.firstInt(s);
        if (s.startsWith("Override")) overDpi = d; else physDpi = d;
      } else if (s.contains("mBaseDisplayInfo=") && baseInfo.isEmpty()) {
        baseInfo = s;
      }
    }
    boolean awake = "Awake".equalsIgnoreCase(wake);
    top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.Status cs =
      top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device != null ? device.getOriginUuid() : null);
    if (wake.isEmpty() && cs != null) awake = cs.awake;
    setInfoVal("scrstate", "", wake.isEmpty() ? getString(awake ? R.string.ui_dev_st_awake : R.string.ui_dev_st_asleep)
      : (awake ? getString(R.string.ui_dev_st_awake) : getString(R.string.ui_dev_st_asleep) + "（" + wake + "）"));
    int rw = overW > 0 ? overW : physW, rh = overH > 0 ? overH : physH;
    setInfoVal("res", "", rw > 0 ? rw + " × " + rh : "");
    int rd = overDpi > 0 ? overDpi : physDpi;
    setInfoVal("dpi", "", rd > 0 ? rd + " dpi" : "");
    if (physW > 0 && physH > 0 && physDpi > 0) {
      double inch = Math.sqrt(physW * (double) physW + physH * (double) physH) / physDpi;
      setInfoVal("inch", "", String.format(java.util.Locale.ROOT, "%.2f", inch) + (getString(R.string.ui_dinfo_l_inch).contains("Size") ? " in" : " 英寸"));
    }

    // 网络
    String nPart = LauncherTextUtils.secText(out, "__NET__", "__SCR__");
    String agentLine = "", wifiLine = "", gsm = "";
    java.util.List<String> ipv4 = new ArrayList<>(), ipv6 = new ArrayList<>();
    for (String l : nPart.split("\\r?\\n")) {
      String s = l.trim();
      if (s.startsWith("mWifiInfo")) { wifiLine = s; continue; }
      if (s.startsWith("NetworkAgentInfo{")) { agentLine = s; continue; }
      if (s.contains(" inet ")) {
        String iface = "";
        java.util.regex.Matcher im = java.util.regex.Pattern.compile("\\d+:\\s+(\\S+)").matcher(s);
        if (im.find()) iface = im.group(1);
        if ("lo".equals(iface)) continue;
        java.util.regex.Matcher am = java.util.regex.Pattern.compile("inet\\s+(\\S+)").matcher(s);
        if (am.find()) ipv4.add(iface + ": " + am.group(1));
      } else if (s.contains(" inet6 ") && !s.contains(" fe80::")) {
        String iface = "";
        java.util.regex.Matcher im = java.util.regex.Pattern.compile("\\d+:\\s+(\\S+)").matcher(s);
        if (im.find()) iface = im.group(1);
        if ("lo".equals(iface)) continue;
        java.util.regex.Matcher am = java.util.regex.Pattern.compile("inet6\\s+([^\\s/]+)(/\\d+)?").matcher(s);
        if (am.find()) ipv6.add(iface + ": " + am.group(1));
      } else if (s.matches("[A-Z0-9_,\\-]+") && !s.contains(" ")) {
        gsm = s;
      }
    }
    String netKind = getString(R.string.ui_dinfo_l_nettype);
    if (!agentLine.isEmpty()) {
      if (agentLine.contains("WIFI")) netKind = "WiFi";
      else if (agentLine.contains("MOBILE") || agentLine.contains("CELLULAR")) {
        netKind = (gsm.contains("NR") || gsm.contains("5G")) ? "移动数据 5G" : (gsm.contains("LTE") ? "移动数据 4G" : "移动数据");
      } else if (agentLine.contains("ETHERNET")) netKind = "以太网";
    }
    setInfoVal("nettype", "", netKind);
    String wifiDetail = wifiLine;
    if (!wifiLine.isEmpty()) {
      String ssid = "", rssi = "", speed = "";
      java.util.regex.Matcher sm = java.util.regex.Pattern.compile("SSID:\\s*\"?([^,\"]+)\"?").matcher(wifiLine);
      if (sm.find()) ssid = sm.group(1);
      java.util.regex.Matcher rm = java.util.regex.Pattern.compile("RSSI:\\s*(-?\\d+)").matcher(wifiLine);
      if (rm.find()) rssi = rm.group(1) + " dBm";
      java.util.regex.Matcher lm = java.util.regex.Pattern.compile("Link speed:\\s*(\\d+\\s*Mbps)").matcher(wifiLine);
      if (lm.find()) speed = lm.group(1);
      java.util.List<String> parts = new ArrayList<>();
      if (!ssid.isEmpty() && !"<unknown ssid>".equals(ssid)) parts.add(ssid);
      if (!rssi.isEmpty()) parts.add(rssi);
      if (!speed.isEmpty()) parts.add(speed);
      if (!parts.isEmpty()) wifiDetail = android.text.TextUtils.join(" · ", parts);
      else if (wifiLine.length() > 90) wifiDetail = wifiLine.substring(0, 90) + "…";
    }
    setInfoVal("wifiinfo", "", wifiDetail);
    setInfoVal("gsm", "", gsm);
    setInfoVal("ipv4", "", android.text.TextUtils.join("\n", ipv4));
    setInfoVal("ipv6", "", android.text.TextUtils.join("\n", ipv6));

    // 内存与存储
    String mPart = LauncherTextUtils.secText(out, "__MEM__", null);
    long ramTotal = 0, ramAvail = 0, diskTotal = 0, diskUsed = 0, diskAvail = 0;
    double upSec = -1;
    for (String l : mPart.split("\\r?\\n")) {
      String s = l.trim();
      if (s.startsWith("MemTotal:")) ramTotal = kbNum(s);
      else if (s.startsWith("MemAvailable:")) ramAvail = kbNum(s);
      else if (s.startsWith("/dev/") || s.startsWith("/mnt/") || s.contains("/data")) {
        String[] cols = s.split("\\s+");
        if (cols.length >= 4 && cols[1].matches("\\d+")) {
          diskTotal = Long.parseLong(cols[1]);
          diskUsed = Long.parseLong(cols[2]);
          diskAvail = Long.parseLong(cols[3]);
        }
      } else if (upSec < 0 && s.matches("[\\d.]+\\s+[\\d.]+")) {
        upSec = Double.parseDouble(s.split("\\s+")[0]);
      }
    }
    if (ramTotal > 0) {
      long used = Math.max(0, ramTotal - ramAvail);
      setInfoVal("ram", "", String.format(java.util.Locale.ROOT, "已用 %s / 共 %s（可用 %s）",
        LauncherTextUtils.fmtGbFromKb(used), LauncherTextUtils.fmtGbFromKb(ramTotal), LauncherTextUtils.fmtGbFromKb(ramAvail)));
    }
    if (diskTotal > 0) {
      setInfoVal("storage", "", String.format(java.util.Locale.ROOT, "已用 %s / 共 %s（可用 %s）",
        LauncherTextUtils.fmtGbFromKb(diskUsed), LauncherTextUtils.fmtGbFromKb(diskTotal), LauncherTextUtils.fmtGbFromKb(diskAvail)));
    }
    if (upSec >= 0) {
      long mins = (long) (upSec / 60);
      long d = mins / 1440, h = (mins % 1440) / 60, m = mins % 60;
      setInfoVal("uptime", "", d > 0 ? getString(R.string.ui_dinfo_v_dayhour, (int) d, (int) h, (int) m)
        : (h > 0 ? getString(R.string.ui_dinfo_v_hourmin, (int) h, (int) m) : getString(R.string.ui_dinfo_v_min, (int) m)));
    }
  }

  private static long kbNum(String s) {
    try {
      java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+").matcher(s);
      return m.find() ? Long.parseLong(m.group()) : 0L;
    } catch (Exception e) { return 0L; }
  }


  // ===== 扩展屏管理：列出被控所有非主屏扩展屏，支持切换当前桌面会话使用的屏 / 关闭空闲的轻控驻留屏 =====
  private void setupVdManageButton() {
    if (b == null || b.vdManageBtn == null) return;
    b.vdManageBtn.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.vdManageBtn.setOnClickListener(v -> showVdManagerDialog());
  }

  // 扩展屏条目模型已抽离到同包 VdItem.java
  private void showVdManagerDialog() {
    if (closedActivity() || device == null) return;
    if (vdDialog != null && vdDialog.isShowing()) return;
    top.saymzx.easycontrol.app.ui.UiBottomSheetDialog sheet =
      new top.saymzx.easycontrol.app.ui.UiBottomSheetDialog(this, false)
        .setTitle(getString(R.string.ui_vd_mgr_btn))
        .setSubtitle(getString(R.string.ui_vd_mgr_sub))
        .setCloseVisible(true);

    android.widget.ImageView refIv = new android.widget.ImageView(this);
    refIv.setImageResource(R.drawable.ui_ic_refresh);
    refIv.setColorFilter(UiTheme.textSecondary(this));
    refIv.setPadding(UiTheme.dp(this, 8f), UiTheme.dp(this, 8f), UiTheme.dp(this, 8f), UiTheme.dp(this, 8f));
    refIv.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    refIv.setContentDescription(getString(R.string.ui_dinfo_refresh));
    refIv.setOnClickListener(v -> loadVdList());
    sheet.addHeaderAction(refIv);

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    vdListStatusTv = new TextView(this);
    vdListStatusTv.setTextSize(12f);
    vdListStatusTv.setTextColor(UiTheme.textSecondary(this));
    vdListStatusTv.setPadding(UiTheme.dp(this, 4f), UiTheme.dp(this, 2f), UiTheme.dp(this, 4f), UiTheme.dp(this, 10f));
    vdListStatusTv.setText(R.string.ui_vd_mgr_loading);
    root.addView(vdListStatusTv);

    vdListContainer = new LinearLayout(this);
    vdListContainer.setOrientation(LinearLayout.VERTICAL);
    root.addView(vdListContainer);

    sheet.setScrollContent(root, 480f);
    sheet.setOnDismissListener(d -> vdDialog = null);
    vdDialog = sheet;
    sheet.show();
    loadVdList();
  }

  private void loadVdList() {
    if (device == null || vdDialog == null || !vdDialog.isShowing()) return;
    if (vdListContainer != null) vdListContainer.removeAllViews();
    if (vdListStatusTv != null) {
      vdListStatusTv.setText(R.string.ui_vd_mgr_loading);
      vdListStatusTv.setVisibility(View.VISIBLE);
    }
    final int curVd = currentSessionVdId();
    final java.util.Map<String, String> pkgNames = new java.util.HashMap<>();
    java.util.List<top.saymzx.easycontrol.app.helper.LauncherBridge.AppItem> cachedApps =
      top.saymzx.easycontrol.app.helper.LauncherBridge.getCachedApps(device.getOriginUuid());
    if (cachedApps != null) {
      for (top.saymzx.easycontrol.app.helper.LauncherBridge.AppItem a : cachedApps) {
        if (a != null && a.pkg != null) pkgNames.put(a.pkg, a.name != null ? a.name : a.pkg);
      }
    }
    final Device dev = device;
    new Thread(() -> {
      top.saymzx.easycontrol.app.adb.Adb adb = null;
      String out = null;
      try {
        adb = top.saymzx.easycontrol.app.client.tools.AdbTools.newAdb(dev);
        out = adb.runAdbCmd("echo __D__; dumpsys display; echo __P__; ps -A -o PID,ARGS");
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      final java.util.List<VdItem> items = new ArrayList<>();
      final String data = out;
      final java.util.Map<Integer, java.util.List<String>> appsByDisp =
        top.saymzx.easycontrol.app.helper.LauncherBridge.listAllVdTasksSync(dev);
      runOnUiThread(() -> {
        if (vdDialog == null || !vdDialog.isShowing() || closedActivity()) return;
        if (data == null) {
          if (vdListStatusTv != null) vdListStatusTv.setText(R.string.ui_dinfo_fail);
          return;
        }
        // 1. 解析非 0 显示
        java.util.Map<Integer, VdItem> byId = new java.util.TreeMap<>();
        String dPart = LauncherTextUtils.secText(data, "__D__", "__P__");
        for (String raw : dPart.split("\\r?\\n")) {
          String s = raw.trim();
          if (!s.contains("mBaseDisplayInfo=DisplayInfo{")) continue;
          try {
            java.util.regex.Matcher nm = java.util.regex.Pattern.compile("DisplayInfo\\{\"([^\"]*)\"").matcher(s);
            String name = nm.find() ? nm.group(1) : "";
            java.util.regex.Matcher idm = java.util.regex.Pattern.compile("displayId (\\d+)").matcher(s);
            if (!idm.find()) continue;
            int id = Integer.parseInt(idm.group(1));
            if (id <= 0) continue;
            java.util.regex.Matcher rm = java.util.regex.Pattern.compile("real (\\d+) x (\\d+)").matcher(s);
            int w = 0, h = 0;
            if (rm.find()) { w = Integer.parseInt(rm.group(1)); h = Integer.parseInt(rm.group(2)); }
            java.util.regex.Matcher dm = java.util.regex.Pattern.compile("density (\\d+)").matcher(s);
            int dpi = dm.find() ? Integer.parseInt(dm.group(1)) : 0;
            java.util.regex.Matcher stm = java.util.regex.Pattern.compile("state ([A-Za-z]+)").matcher(s);
            String st = ""; while (stm.find()) st = stm.group(1);
            VdItem it = byId.get(id);
            if (it == null) { it = new VdItem(); it.id = id; byId.put(id, it); }
            it.name = name; it.w = w; it.h = h; it.dpi = dpi; it.state = st;
            if (name != null && name.startsWith("lc:") && name.length() > 3) it.holderPkg = name.substring(3);
          } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
        // 2. 哪些 display_id 正被 scrcpy 进程镜像
        java.util.Set<Integer> mirroredIds = new java.util.HashSet<>();
        String pPart = LauncherTextUtils.secText(data, "__P__", null);
        for (String l : pPart.split("\\r?\\n")) {
          if (!l.contains("com.genymobile.scrcpy.Server") || l.contains("CleanUp")) continue;
          java.util.regex.Matcher m = java.util.regex.Pattern.compile("display_id=(\\d+)").matcher(l);
          if (m.find()) mirroredIds.add(Integer.parseInt(m.group(1)));
        }
        for (VdItem it : byId.values()) {
          it.mirrored = mirroredIds.contains(it.id);
          it.isCur = (it.id == curVd);
          if (it.holderPkg != null) {
            if (it.holderPkg != null && it.holderPkg.startsWith(top.saymzx.easycontrol.app.scrcpy.VdHolderManager.LAUNCHER_VD_KEY)) {
              it.label = getString(R.string.ui_vd_mgr_name_desk);
            } else {
              String nm = pkgNames.get(it.holderPkg);
              if (nm == null) nm = appNameFromTail(it.holderPkg);
              it.label = getString(R.string.ui_vd_mgr_name_app_fmt, nm);
            }
          } else {
            it.label = getString(R.string.ui_vd_mgr_name_temp) + (it.name != null && !it.name.isEmpty() && !"scrcpy".equals(it.name) ? " · " + it.name : "");
          }
          java.util.List<String> pkgs = appsByDisp.get(it.id);
          if (pkgs == null || pkgs.isEmpty()) it.appsText = getString(R.string.ui_vd_mgr_no_apps);
          else {
            java.util.List<String> names = new ArrayList<>();
            for (String p : pkgs.subList(0, Math.min(3, pkgs.size()))) {
              String n = pkgNames.get(p);
              names.add(n != null ? n : appNameFromTail(p));
            }
            it.appsText = getString(R.string.ui_vd_mgr_apps_prefix) + android.text.TextUtils.join("、", names);
          }
          items.add(it);
        }
        if (vdListStatusTv != null) {
          if (items.isEmpty()) {
            vdListStatusTv.setText(R.string.ui_vd_mgr_empty);
          } else {
            vdListStatusTv.setVisibility(View.GONE);
          }
        }
        renderVdList(items);
      });
    }, "lc-query-vds").start();
  }

  private int currentSessionVdId() {
    int id = -1;
    try { if (clientController != null) id = clientController.getTargetImeDisplayId(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (id <= 0) id = sessionVdDisplayId;
    return id;
  }

  private String appNameFromTail(String pkg) {
    int dot = pkg.lastIndexOf('.');
    String s = (dot >= 0 && dot < pkg.length() - 1) ? pkg.substring(dot + 1) : pkg;
    return s.length() > 10 ? pkg : s;
  }

  private void renderVdList(java.util.List<VdItem> items) {
    if (vdListContainer == null) return;
    vdListContainer.removeAllViews();
    int curVd = currentSessionVdId();
    for (VdItem it : items) {
      LinearLayout card = new LinearLayout(this);
      card.setOrientation(LinearLayout.VERTICAL);
      card.setPadding(UiTheme.dp(this, 12f), UiTheme.dp(this, 10f), UiTheme.dp(this, 12f), UiTheme.dp(this, 10f));
      card.setBackground(UiTheme.roundStroke(UiTheme.surface(this), UiTheme.dp(this, 14f),
        UiTheme.divider(this), UiTheme.strokePx(this, 1f)));
      LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      clp.setMargins(0, UiTheme.dp(this, 2f), 0, UiTheme.dp(this, 8f));
      vdListContainer.addView(card, clp);

      // 标题 + 状态徽章
      LinearLayout topRow = new LinearLayout(this);
      topRow.setOrientation(LinearLayout.HORIZONTAL);
      topRow.setGravity(Gravity.CENTER_VERTICAL);
      TextView title = new TextView(this);
      title.setText(it.label);
      title.setTextSize(13.5f);
      title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
      title.setTextColor(UiTheme.text(this));
      topRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

      boolean usingCur = (it.id == curVd);
      TextView tag = new TextView(this);
      String tagTxt = usingCur ? getString(R.string.ui_vd_mgr_cur_tag) : (it.mirrored ? getString(R.string.ui_vd_mgr_other_tag) : getString(R.string.ui_vd_mgr_idle_tag));
      tag.setText(tagTxt);
      tag.setTextSize(10.5f);
      boolean hi = usingCur || it.mirrored;
      tag.setTextColor(hi ? UiTheme.primaryText(this) : UiTheme.textSecondary(this));
      tag.setBackground(UiTheme.round(hi ? UiTheme.primarySoft(this) : UiTheme.surfaceSubtle(this), UiTheme.dp(this, 6f)));
      tag.setPadding(UiTheme.dp(this, 7f), UiTheme.dp(this, 2f), UiTheme.dp(this, 7f), UiTheme.dp(this, 2f));
      topRow.addView(tag);
      card.addView(topRow);

      TextView meta = new TextView(this);
      String dim = (it.w > 0 ? it.w + "×" + it.h : "") + (it.dpi > 0 ? " / " + it.dpi + "dpi" : "");
      meta.setText("ID " + it.id + (dim.isEmpty() ? "" : " · " + dim) + (it.state != null && !it.state.isEmpty() ? " · " + it.state : ""));
      meta.setTextSize(11.5f);
      meta.setTextColor(UiTheme.textSecondary(this));
      meta.setPadding(0, UiTheme.dp(this, 4f), 0, 0);
      card.addView(meta);

      TextView apps = new TextView(this);
      apps.setText(it.appsText);
      apps.setTextSize(11.5f);
      apps.setTextColor(UiTheme.textSecondary(this));
      apps.setPadding(0, UiTheme.dp(this, 2f), 0, 0);
      card.addView(apps);

      // 底部操作行：仅轻控 holder 驻留屏提供「关闭此屏」（不提供切换到此屏）；非 holder 临时屏给出回收说明
      if (it.holderPkg != null) {
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        btnRow.setPadding(0, UiTheme.dp(this, 8f), 0, 0);
        TextView closeBtn = makeVdActionBtn(getString(R.string.ui_vd_mgr_close), false);
        closeBtn.setAlpha(1f);
        closeBtn.setOnClickListener(v -> confirmCloseVd(it));
        btnRow.addView(closeBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 32f)));
        card.addView(btnRow);
      } else if (!usingCur) {
        TextView hint = new TextView(this);
        hint.setText(R.string.ui_vd_mgr_temp_hint);
        hint.setTextSize(10.5f);
        hint.setTextColor(UiTheme.textSecondary(this));
        hint.setPadding(0, UiTheme.dp(this, 6f), 0, 0);
        card.addView(hint);
      }
    }
  }

  private TextView makeVdActionBtn(String text, boolean primary) {
    TextView b = new TextView(this);
    b.setText(text);
    b.setTextSize(11.5f);
    b.setGravity(Gravity.CENTER);
    b.setSingleLine(true);
    b.setTextColor(primary ? UiTheme.primaryText(this) : UiTheme.textSecondary(this));
    int bg = primary ? UiTheme.primarySoft(this) : UiTheme.surfaceSubtle(this);
    int ripple = UiTheme.color(this, R.color.ui_ripple_neutral);
    b.setBackground(UiTheme.ripple(bg, UiTheme.dp(this, 16f), ripple));
    b.setPadding(UiTheme.dp(this, 14f), 0, UiTheme.dp(this, 14f), 0);
    return b;
  }

  private void confirmCloseVd(VdItem it) {
    if (closedActivity() || it.holderPkg == null) return;
    top.saymzx.easycontrol.app.ui.UiBottomSheetDialog cf =
      new top.saymzx.easycontrol.app.ui.UiBottomSheetDialog(this, false)
        .setTitle(getString(R.string.ui_vd_mgr_close_title))
        .setSubtitle(it.label + " · ID " + it.id)
        .setCloseVisible(true);
    TextView tv = new TextView(this);
    tv.setText(R.string.ui_vd_mgr_close_msg);
    tv.setTextSize(13.5f);
    tv.setTextColor(UiTheme.textSecondary(this));
    int p = UiTheme.dp(this, 20f);
    tv.setPadding(p, UiTheme.dp(this, 4f), p, UiTheme.dp(this, 10f));
    cf.setContentView(tv);
    cf.addButton(getString(R.string.config_conflict_cancel), top.saymzx.easycontrol.app.ui.UiBottomSheetDialog.BUTTON_SECONDARY, (Runnable) null);
    cf.addButton(getString(R.string.ui_vd_mgr_close_confirm_btn), top.saymzx.easycontrol.app.ui.UiBottomSheetDialog.BUTTON_DANGER, () -> {
      final String pkg = it.holderPkg;
      final int vid = it.id;
      final boolean closingCurrent = (vid == currentSessionVdId());
      try { cf.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      if (closingCurrent) {
        // 当前屏正被本会话投屏：先干净关闭会话并退出桌面页，禁止自动重连重建，再强制销毁 holder 与虚拟屏
        try { if (vdDialog != null) vdDialog.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        keepSessionOnDestroy = false;
        finish();
      }
      new Thread(() -> {
        boolean ok = true;
        try {
          if (closingCurrent) Thread.sleep(1800L); // 等 scrcpy 流完全断开，避免正在销毁时仍占用镜像
          top.saymzx.easycontrol.app.scrcpy.VdHolderManager.releaseResidentDisplay(device, pkg, false);
        } catch (Exception e) {
          ok = false;
        }
        final boolean okF = ok;
        runOnUiThread(() -> {
          android.content.Context appCtx = AppData.applicationContext;
          android.widget.Toast.makeText(appCtx, okF
            ? getString(R.string.ui_vd_mgr_closed_fmt, vid)
            : getString(R.string.ui_dinfo_fail), android.widget.Toast.LENGTH_SHORT).show();
          if (!closedActivity()) loadVdList();
        });
      }, "lc-force-close-vd").start();
    });
    cf.show();
  }

  private void refreshRecentsMem() {
    if (b == null || device == null) return;
    String ou = device.getOriginUuid();
    top.saymzx.easycontrol.app.helper.LauncherMemStats.Snapshot cached =
      top.saymzx.easycontrol.app.helper.LauncherMemStats.getCached(ou);
    if (cached != null) applyMemSnapshot(cached);
    java.util.List<String> pkgs = new ArrayList<>();
    synchronized (recentCards) { for (RecentCard c : recentCards) pkgs.add(c.pkg); }
    top.saymzx.easycontrol.app.helper.LauncherMemStats.fetch(device, pkgs, snap -> {
      if (b == null || closedActivity() || uiState != S_RECENTS || snap == null) return;
      applyMemSnapshot(snap);
    });
  }

  private boolean memSummaryCompact = true; // 默认精简显示，点击该行在精简/详情间切换
  private top.saymzx.easycontrol.app.helper.LauncherMemStats.Snapshot lastMemSnap = null;

  private void setupMemSummaryToggle() {
    if (b == null || b.recentsMemBar == null) return;
    b.recentsMemBar.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    b.recentsMemBar.setContentDescription("内存摘要，点击切换精简/详情");
    b.recentsMemBar.setOnClickListener(v -> {
      memSummaryCompact = !memSummaryCompact;
      renderMemSummary();
    });
    if (device != null && lastMemSnap == null) {
      lastMemSnap = top.saymzx.easycontrol.app.helper.LauncherMemStats.getCached(device.getOriginUuid());
    }
    renderMemSummary();
  }

  private void renderMemSummary() {
    if (b == null || b.recentsMemSummary == null) return;
    if (lastMemSnap != null) {
      b.recentsMemSummary.setText(top.saymzx.easycontrol.app.helper.LauncherMemStats.formatSummary(this, lastMemSnap, memSummaryCompact));
      if (b.recentsMemBarGraph != null) {
        b.recentsMemBarGraph.setValues(lastMemSnap.vdAppsKb, lastMemSnap.usedKb, lastMemSnap.totalKb);
      }
    }
  }

  private void applyMemSnapshot(top.saymzx.easycontrol.app.helper.LauncherMemStats.Snapshot snap) {
    if (b == null) return;
    lastMemSnap = snap;
    renderMemSummary();
    if (recentAdapter != null && recentCards.size() > 0) {
      try { recentAdapter.notifyItemRangeChanged(0, recentCards.size(), top.saymzx.easycontrol.app.helper.LauncherMemStats.PAYLOAD); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  private boolean recentEmptyLayoutHooked = false;

  private void setRecentEmptyVisible(boolean show) {
    if (b == null || b.recentEmpty == null) return;
    b.recentEmpty.setVisibility(show ? View.VISIBLE : View.GONE);
    if (!recentEmptyLayoutHooked) {
      recentEmptyLayoutHooked = true;
      b.recentEmpty.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, ob, or_) -> alignRecentEmptyToLayerCenter());
      if (b.recentEmpty.getParent() instanceof View) {
        ((View) b.recentEmpty.getParent()).addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, ob, or_) -> alignRecentEmptyToLayerCenter());
      }
    }
    alignRecentEmptyToLayerCenter();
    b.recentEmpty.post(this::alignRecentEmptyToLayerCenter);
  }

  // 「暂无最近任务 + 回到桌面」整组中心精确对齐整个桌面层（recents_layer）几何正中心 layerH/2，而非标题下方剩余空间中心
  private void alignRecentEmptyToLayerCenter() {
    if (b == null || b.recentEmpty == null || b.recentsLayer == null) return;
    if (!(b.recentEmpty.getParent() instanceof ViewGroup)) return;
    ViewGroup parent = (ViewGroup) b.recentEmpty.getParent();
    int layerH = b.recentsLayer.getHeight();
    if (layerH <= 0 || parent.getHeight() <= 0) return;
    b.recentEmpty.measure(
      View.MeasureSpec.makeMeasureSpec(Math.max(1, b.recentsLayer.getWidth()), View.MeasureSpec.AT_MOST),
      View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    int eh = b.recentEmpty.getMeasuredHeight();
    if (eh <= 0) return;
    int topMargin = Math.round(layerH / 2f - eh / 2f) - parent.getTop();
    android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) b.recentEmpty.getLayoutParams();
    if (lp.gravity != (Gravity.TOP | Gravity.CENTER_HORIZONTAL) || lp.topMargin != topMargin) {
      lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
      lp.topMargin = topMargin;
      b.recentEmpty.setLayoutParams(lp);
    }
  }

  private void openRecents(boolean animate) {
    if (b == null || uiState == S_RECENTS) return;
    beforeRecents = uiState == S_APP ? S_APP : S_DESKTOP;
    uiState = S_RECENTS;
    syncStatusTimer();
    if (clientController != null) clientController.launcherUiState = S_RECENTS;
    final String fgPkg = currentAppPkg;
    updateRecentCardSizes();
    rebuildRecentCardsFromRemote(null, false); // 先用本地缓存秒开
    b.recentList.setVisibility(recentCards.isEmpty() ? View.GONE : View.VISIBLE);
    setRecentEmptyVisible(recentCards.isEmpty());
    b.recentsLayer.setVisibility(View.VISIBLE);
    b.recentsLayer.bringToFront();
    b.recentsLayer.setAlpha(1f);
    b.recentsLayer.setTranslationY(0f);
    if (animate) {
      b.recentsLayer.setTranslationY(UiTheme.dp(this, 28f));
      b.recentsLayer.setAlpha(0f);
      b.recentsLayer.animate().alpha(1f).translationY(0f).setDuration(240L)
        .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
    }
    // 先抓当前前台画面快照再刷新卡片缩略图，同时后台对账远端该 VD 真实存活任务
    captureSnapshot(fgPkg, () -> { if (uiState == S_RECENTS) recentAdapter.notifyDataSetChanged(); });
    refreshTasksFromRemoteAsync();
    b.recentList.post(() -> {
      updateRecentListPadding();
      centerNearestRecentCard(false);
      b.recentList.postDelayed(() -> centerNearestRecentCard(false), 120L);
    });
    // 内存统计：先用缓存立即显示，随后后台拉新并每 4 秒低频刷新（局部更新不重排卡片居中位置）
    mainHandler.removeCallbacks(memRefreshTask);
    refreshRecentsMem();
    mainHandler.postDelayed(memRefreshTask, 4000L);
  }

  private void closeRecents(boolean animate) {
    mainHandler.removeCallbacks(memRefreshTask);
    if (b == null || uiState != S_RECENTS) return;
    uiState = beforeRecents;
    b.recentsLayer.animate().cancel();
    if (animate) {
      b.recentsLayer.animate().alpha(0f).translationY(UiTheme.dp(this, 20f)).setDuration(200L).withEndAction(() -> {
        if (b != null) {
          b.recentsLayer.setVisibility(View.GONE);
          b.recentsLayer.setAlpha(1f);
          b.recentsLayer.setTranslationY(0f);
        }
      }).start();
    } else {
      b.recentsLayer.setVisibility(View.GONE);
      b.recentsLayer.setAlpha(1f);
      b.recentsLayer.setTranslationY(0f);
    }
    if (uiState == S_APP) showAppLayer(true);
    else showDesktop(true);
  }

  private void refreshTasksFromRemoteAsync() {
    if (device == null) return;
    int dispId = resolveVdDisplayId();
    if (dispId > 0) { queryRemoteTasksNow(dispId); return; }
    ensureSessionVdIdResolved();
  }

  private void queryRemoteTasksNow(int dispId) {
    LauncherBridge.listVdTasks(device, dispId, tasks -> {
      if (isFinishing() || isDestroyed()) return;
      rebuildRecentCardsFromRemote(tasks, true);
    });
  }

  private void rebuildRecentCardsFromRemote(List<LauncherBridge.TaskItem> remoteTasks, boolean remoteValid) {
    if (remoteValid && remoteTasks != null) {
      Map<String, String> namesByPkg = new HashMap<>();
      for (Map.Entry<String, LauncherBridge.AppItem> en : appByPkg.entrySet()) namesByPkg.put(en.getKey(), en.getValue().name);
      LauncherRecentStore.mergeRemote(recentCards, remoteTasks, namesByPkg);
    }
    if (b != null) {
      recentAdapter.notifyDataSetChanged();
      boolean empty = recentCards.isEmpty();
      setRecentEmptyVisible(uiState == S_RECENTS && empty);
      b.recentList.setVisibility(empty ? View.GONE : View.VISIBLE);
      if (!empty) b.recentList.post(() -> centerNearestRecentCard(false));
    }
  }

  private void captureSnapshot(String pkg, Runnable onDone) {
    if (pkg == null || pkg.isEmpty()) { if (onDone != null) onDone.run(); return; }
    SurfaceView sv = clientController != null ? clientController.getTextureView() : null;
    if (Build.VERSION.SDK_INT < 26 || sv == null || sv.getWidth() <= 0 || sv.getHeight() <= 0
        || sv.getHolder() == null || sv.getHolder().getSurface() == null || !sv.getHolder().getSurface().isValid()) {
      if (onDone != null) onDone.run();
      return;
    }
    try {
      final Bitmap raw = Bitmap.createBitmap(sv.getWidth(), sv.getHeight(), Bitmap.Config.ARGB_8888);
      PixelCopy.request(sv, raw, result -> {
        Bitmap out = null;
        if (result == PixelCopy.SUCCESS) {
          int tw = Math.min(360, raw.getWidth());
          int th = Math.max(1, Math.round(raw.getHeight() * (tw / (float) Math.max(1, raw.getWidth()))));
          Bitmap scaled = Bitmap.createScaledBitmap(raw, tw, th, true);
          if (scaled != raw) raw.recycle();
          out = scaled;
        } else raw.recycle();
        final Bitmap store = out;
        if (store != null) snapshots.put(pkg, store);
        runOnUiThread(() -> { if (onDone != null) onDone.run(); });
      }, mainHandler);
    } catch (Throwable ignored) {
      if (onDone != null) onDone.run();
    }
  }

  private void dismissRecentCardAt(int pos, RecentCard card) {
    if (pos < 0 || pos >= recentCards.size()) return;
    recentCards.remove(pos);
    snapshots.remove(card.pkg);
    recentAdapter.notifyItemRemoved(pos);
    recentAdapter.notifyItemRangeChanged(pos, recentCards.size());
    if (recentCards.isEmpty()) {
      setRecentEmptyVisible(uiState == S_RECENTS);
      b.recentList.setVisibility(View.GONE);
    } else {
      b.recentList.postDelayed(() -> centerNearestRecentCard(true), 200L);
    }
    if (card.pkg.equals(currentAppPkg)) beforeRecents = S_DESKTOP;
    List<String> tokens = new ArrayList<>();
    tokens.add(card.taskId + ":" + card.pkg);
    LauncherBridge.removeTasks(device, tokens, null);
  }

  private void clearAllRecentTasks() {
    if (recentCards.isEmpty()) return;
    List<String> tokens = new ArrayList<>();
    for (RecentCard c : recentCards) tokens.add(c.taskId + ":" + c.pkg);
    recentCards.clear();
    snapshots.clear();
    recentAdapter.notifyDataSetChanged();
    setRecentEmptyVisible(uiState == S_RECENTS);
    b.recentList.setVisibility(View.GONE);
    beforeRecents = S_DESKTOP;
    LauncherBridge.removeTasks(device, tokens, null);
  }

  // ===== 悬浮导航栏：透明度计时 / 拖动 / 菜单 / 边缘吸附与还原 =====
  private void scheduleBarIdleDim() {
    mainHandler.removeCallbacks(barIdleDimTask);
    mainHandler.postDelayed(barIdleDimTask, BAR_IDLE_DIM_MS);
  }

  private void touchBarKeepAwake() {
    if (b == null) return;
    if (b.launcherNavBar.getAlpha() != 1f) b.launcherNavBar.setAlpha(1f);
    if (navGlass != null && navGlass.getGlassAlpha() < BAR_ALPHA_ACTIVE - 0.02f) {
      navGlass.animateGlassAlpha(BAR_ALPHA_ACTIVE, 140L);
    }
    if (b.navEdgeHandle.getAlpha() < HANDLE_ALPHA_ACTIVE - 0.02f) {
      b.navEdgeHandle.animate().cancel();
      b.navEdgeHandle.animate().alpha(HANDLE_ALPHA_ACTIVE).setDuration(140L).start();
    }
    scheduleBarIdleDim();
  }

  private boolean onBarDragTouch(View v, MotionEvent e) {
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        touchBarKeepAwake();
        barDragging = false;
        barDownX = e.getRawX();
        barDownY = e.getRawY();
        barStartTx = b.launcherNavBar.getTranslationX();
        barStartTy = b.launcherNavBar.getTranslationY();
        return false; // 短按交给原按钮 click
      case MotionEvent.ACTION_MOVE:
        float dx = e.getRawX() - barDownX;
        float dy = e.getRawY() - barDownY;
        if (!barDragging && (Math.abs(dx) > barTouchSlop || Math.abs(dy) > barTouchSlop)) {
          barDragging = true;
          v.setPressed(false);
          if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (barDragging) {
          scheduleBarIdleDim(); // 拖动过程中持续续期，静置 3 秒计时从松手后再算
          applyClampedBarTranslation(barStartTx + dx, barStartTy + dy);
          return true;
        }
        return false;
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        if (barDragging) {
          barDragging = false;
          return true; // 消费掉 UP，防止误触发按钮点击
        }
        return false;
    }
    return false;
  }

  private void applyClampedBarTranslation(float tx, float ty) {
    View bar = b.launcherNavBar;
    View root = b.rootFrame;
    if (root.getWidth() <= 0 || root.getHeight() <= 0) { bar.setTranslationX(tx); bar.setTranslationY(ty); return; }
    int margin = UiTheme.dp(this, 6f);
    float minTx = margin - bar.getLeft();
    float maxTx = root.getWidth() - margin - bar.getRight();
    float minTy = margin - bar.getTop();
    float maxTy = root.getHeight() - margin - bar.getBottom();
    bar.setTranslationX(Math.max(minTx, Math.min(maxTx, tx)));
    bar.setTranslationY(Math.max(minTy, Math.min(maxTy, ty)));
  }

  private boolean navCollapseAnimating = false;
  private float edgeSavedTx = 0f, edgeSavedTy = 0f;

  // 方向规则：只有离右边距离 < 离左边距离才吸到右边，居中或偏左一律优先吸到左边
  private void collapseNavBarToEdge() {
    if (b == null || navCollapseAnimating) return;
    dismissMenuPopup();
    if (b.navEdgeHandle.getVisibility() == View.VISIBLE) return;
    int rootW = b.rootFrame.getWidth(), rootH = b.rootFrame.getHeight();
    if (rootW <= 0 || rootH <= 0) { b.launcherNavBar.setVisibility(View.GONE); return; }

    final android.widget.LinearLayout bar = b.launcherNavBar;
    final android.widget.ImageView handle = b.navEdgeHandle;
    bar.animate().cancel();
    handle.animate().cancel();

    final float savedTx = bar.getTranslationX(), savedTy = bar.getTranslationY();
    edgeSavedTx = savedTx; edgeSavedTy = savedTy;
    final float visualCenterX = bar.getLeft() + bar.getWidth() / 2f + savedTx;
    final float visualCenterY = bar.getTop() + bar.getHeight() / 2f + savedTy;
    float distLeft = visualCenterX;
    float distRight = rootW - visualCenterX;
    boolean dockLeft = !(distRight < distLeft); // 距离右 < 距离左才右吸，否则优先左吸

    int hw = UiTheme.dp(this, 16f), hh = UiTheme.dp(this, 41f);
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(hw, hh, Gravity.TOP | Gravity.START);
    lp.leftMargin = dockLeft ? UiTheme.dp(this, 2f) : Math.max(0, rootW - hw - UiTheme.dp(this, 2f));
    int topMargin = Math.round(visualCenterY - hh / 2f);
    lp.topMargin = Math.max(UiTheme.dp(this, 16f), Math.min(rootH - hh - UiTheme.dp(this, 16f), topMargin));
    handle.setLayoutParams(lp);
    handle.setRotation(dockLeft ? 0f : 180f);

    float hCx = lp.leftMargin + hw / 2f, hCy = lp.topMargin + hh / 2f;
    float targetTx = hCx - (bar.getLeft() + bar.getWidth() / 2f);
    float targetTy = hCy - (bar.getTop() + bar.getHeight() / 2f);

    mainHandler.removeCallbacks(barIdleDimTask);
    navCollapseAnimating = true;

    // 小手柄稍后交叉淡入放大，胶囊同时向目标边缘移动、缩小并淡出
    handle.setAlpha(0f);
    handle.setScaleX(0.55f);
    handle.setScaleY(0.55f);
    handle.setVisibility(View.VISIBLE);
    handle.animate().alpha(HANDLE_ALPHA_ACTIVE).scaleX(1f).scaleY(1f)
      .setStartDelay(110L).setDuration(190L).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();

    bar.animate().translationX(targetTx).translationY(targetTy).scaleX(0.55f).scaleY(0.55f).alpha(0f)
      .setDuration(250L).setInterpolator(new android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f))
      .withEndAction(() -> {
        navCollapseAnimating = false;
        if (b == null) return;
        bar.setVisibility(View.GONE);
        // 恢复用户原拖动位置供下次还原使用（静态属性无残留缩放/偏移）
        bar.setTranslationX(edgeSavedTx);
        bar.setTranslationY(edgeSavedTy);
        bar.setScaleX(1f);
        bar.setScaleY(1f);
        bar.setAlpha(1f);
        if (navGlass != null) navGlass.setGlassAlpha(BAR_ALPHA_ACTIVE);
        handle.setAlpha(HANDLE_ALPHA_ACTIVE);
        scheduleBarIdleDim();
      }).start();
  }

  private boolean edgeHandleDragging = false;
  private float edgeHandleDownRawY = 0f, edgeHandleStartTop = 0f;

  // 吸附态边缘手柄：可直接沿屏幕左/右边缘上下拖动（leftMargin 锁死不动），轻点才展开还原胶囊
  private boolean onEdgeHandleTouch(View v, MotionEvent e) {
    if (b == null) return false;
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        touchBarKeepAwake();
        edgeHandleDragging = false;
        edgeHandleDownRawY = e.getRawY();
        edgeHandleStartTop = ((android.widget.FrameLayout.LayoutParams) v.getLayoutParams()).topMargin;
        return false; // 不消费 DOWN，保证纯点击仍触发还原
      case MotionEvent.ACTION_MOVE: {
        float dy = e.getRawY() - edgeHandleDownRawY;
        int slop = barTouchSlop > 0 ? barTouchSlop : UiTheme.dp(this, 8f);
        if (!edgeHandleDragging && Math.abs(dy) > slop) {
          edgeHandleDragging = true;
          v.setPressed(false);
          if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (edgeHandleDragging) {
          touchBarKeepAwake(); // 拖动期间保持唤醒亮度与计时续期
          android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) v.getLayoutParams();
          int rootH = b.rootFrame.getHeight();
          int minM = UiTheme.dp(this, 16f);
          int maxTop = Math.max(minM, (rootH > 0 ? rootH : v.getResources().getDisplayMetrics().heightPixels) - lp.height - minM);
          lp.topMargin = Math.max(minM, Math.min(maxTop, Math.round(edgeHandleStartTop + dy)));
          // lp.leftMargin 保持不变：始终吸附在当前屏幕边缘拖动
          v.setLayoutParams(lp);
          return true;
        }
        return false;
      }
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        if (edgeHandleDragging) {
          edgeHandleDragging = false;
          touchBarKeepAwake();
          return true; // 消费掉 UP，防止拖动结束后触发 click 展开胶囊
        }
        return false;
    }
    return false;
  }

  private void restoreNavBarFromEdge() {
    if (b == null) return;
    final android.widget.LinearLayout bar = b.launcherNavBar;
    final android.widget.ImageView handle = b.navEdgeHandle;
    if (bar.getVisibility() == View.VISIBLE && handle.getVisibility() != View.VISIBLE) return;

    navCollapseAnimating = false;
    bar.animate().cancel();
    handle.animate().cancel();

    android.widget.FrameLayout.LayoutParams hlp = (android.widget.FrameLayout.LayoutParams) handle.getLayoutParams();
    float hw = UiTheme.dp(this, 16f), hh = UiTheme.dp(this, 41f);
    float hCx = hlp.leftMargin + hw / 2f, hCy = hlp.topMargin + hh / 2f;

    // 手柄淡出缩小退场
    handle.animate().alpha(0f).scaleX(0.65f).scaleY(0.65f).setDuration(150L)
      .withEndAction(() -> { handle.setVisibility(View.GONE); handle.setScaleX(1f); handle.setScaleY(1f); }).start();

    // 胶囊从手柄当前位置滑回悬浮栏原位置（带位移 + 透明度 + 缩放还原动画）
    applyClampedBarTranslation(edgeSavedTx, edgeSavedTy);
    float targetTx = bar.getTranslationX(), targetTy = bar.getTranslationY();
    float startTx = hCx - (bar.getLeft() + bar.getWidth() / 2f);
    float startTy = hCy - (bar.getTop() + bar.getHeight() / 2f);
    applyClampedBarTranslation(startTx, startTy);
    float sx0 = bar.getTranslationX(), sy0 = bar.getTranslationY();

    bar.setVisibility(View.VISIBLE);
    bar.setAlpha(0f);
    bar.setScaleX(0.78f);
    bar.setScaleY(0.78f);
    bar.setTranslationX(sx0);
    bar.setTranslationY(sy0);
    if (navGlass != null) navGlass.setGlassAlpha(BAR_ALPHA_ACTIVE);
    bar.animate().translationX(targetTx).translationY(targetTy).alpha(1f).scaleX(1f).scaleY(1f)
      .setDuration(280L).setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start();
    scheduleBarIdleDim();
  }

  private void toggleMenuPopup() {
    if (menuOpen) dismissMenuPopup();
    else showMenuPopup();
  }

  private void dismissMenuPopup() {
    if (b == null) return;
    menuOpen = false;
    scheduleBarIdleDim();
    b.menuScrim.setVisibility(View.GONE);
    b.menuPopup.animate().cancel();
    b.menuPopup.setVisibility(View.GONE);
    b.menuPopup.removeAllViews();
    launcherPanel = null;
  }

  private void showMenuPopup() {
    if (b == null || device == null) return;
    menuOpen = true;
    touchBarKeepAwake();
    // 用扩展屏模式的 Device 构建 CastControlPanel（与之前扩展投屏菜单栏完全一致的非镜像面板规则）
    Device panelDevice;
    if (clientController != null && clientController.getDevice() != null) panelDevice = clientController.getDevice();
    else { panelDevice = device.clone(UUID.randomUUID().toString()); panelDevice.castMode = CastMode.EXTEND; }
    if (panelDevice.castMode == CastMode.MIRROR) panelDevice.castMode = CastMode.EXTEND;
    panelDevice.launcherHosted = true; // 面板标题显示「桌面投屏」

    launcherPanel = new CastControlPanel(this, panelDevice, true, new CastControlPanel.Listener() {
      @Override public void onMini() {
        // 最小化整个投屏窗口为 Mini 悬浮钮（与扩展屏一致），不是最小化虚拟屏里的 APP
        dismissMenuPopup();
        if (clientController != null) clientController.handleAction("changeToMini", null, 0);
      }
      @Override public void onWindowSwitch() {
        // 有健康虚拟屏会话：照旧切原生视频小窗；无可用会话/不支持扩展投屏：切为纯本地列表小窗（不涉及虚拟屏）
        dismissMenuPopup();
        boolean liveSession = clientController != null && streamConnected && sessionUuid != null
          && Client.getDevice(sessionUuid) != null && Client.getClientController(sessionUuid) != null;
        if (liveSession) {
          if (uiState == S_APP) {
            captureTransitionSnapshot(clientController.getTextureView(), 150L,
              () -> clientController.handleAction("changeToSmall", null, 0));
          } else {
            clientController.handleAction("changeToSmall", null, 0);
          }
          return;
        }
        Device localDev = device.clone(java.util.UUID.randomUUID().toString());
        localDev.launcherHosted = true;
        localDev.castMode = CastMode.EXTEND;
        localDev.startApp = "";
        localDev.ephemeral = true;
        Integer sdk = LauncherBridge.getCachedRemoteSdk(device);
        boolean lowSdk = (sdk != null && sdk > 0 && sdk < MIN_EXTEND_SDK);
        SmallView.openLocalListWindow(localDev, lowSdk || listOnlyMode || vdConnectFailed);
        finish(); // keepSessionOnDestroy 默认 false，onDestroy 自动关闭残留的失败会话与回调
      }
      @Override public void onCloseCast() { dismissMenuPopup(); finish(); }
      @Override public void onRotate() {
        dismissMenuPopup();
        if (clientController != null) clientController.handleAction("buttonRotate", null, 0);
      }
      @Override public void onToggleNavBar() {
        // 菜单内的「隐藏导航」对该悬浮导航栏没有任何影响：保持悬浮栏可见与当前状态
        if (launcherPanel != null) launcherPanel.setNavBarState(true, RemoteLauncherActivity.this);
      }
      @Override public void onPower() {
        if (clientController != null) clientController.handleAction("buttonPower", null, 0);
        dismissMenuPopup();
      }
      @Override public void onToggleLight() {
        menuLightOn = !menuLightOn;
        if (clientController != null) clientController.handleAction(menuLightOn ? "buttonLight" : "buttonLightOff", null, 0);
        if (launcherPanel != null) launcherPanel.setLightState(menuLightOn, RemoteLauncherActivity.this);
      }
      @Override public void onNavBack() {
        dismissMenuPopup();
        if (clientController != null) clientController.handleAction("buttonBack", null, 0);
      }
      @Override public void onNavHome() {
        dismissMenuPopup();
        if (clientController != null) clientController.handleAction("buttonHome", null, 0);
      }
      @Override public void onNavRecents() {
        dismissMenuPopup();
        if (clientController != null) clientController.handleAction("buttonSwitch", null, 0);
      }
      @Override public void onQuickSwitchApp() { /* 桌面投屏已移除快速切换按钮 */ }
      @Override public void onClosePanel() { dismissMenuPopup(); }
    });
    launcherPanel.setQuickSwitchTileVisible(false); // 桌面投屏菜单不展示「快速切换」（其它面板默认仍显示）
    launcherPanel.setNavGroupVisible(false); // 胶囊自带导航键，菜单不再显示「导航与应用」整行
    launcherPanel.applyFrostedGlassBackground();
    launcherPanel.setLightState(menuLightOn, this);
    launcherPanel.setNavBarState(true, this);
    if (clientController != null) launcherPanel.setStatsController(clientController);

    b.menuPopup.removeAllViews();
    View pRoot = launcherPanel.getRootView();
    if (pRoot.getParent() instanceof ViewGroup) ((ViewGroup) pRoot.getParent()).removeView(pRoot);
    int panelW = pRoot.getLayoutParams() != null && pRoot.getLayoutParams().width > 0
      ? pRoot.getLayoutParams().width : UiTheme.dp(this, 300f);
    MaxHeightScrollView sv = new MaxHeightScrollView(this);
    sv.setVerticalScrollBarEnabled(true);
    sv.addView(pRoot, new android.widget.ScrollView.LayoutParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT));
    FrameLayout.LayoutParams popLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    b.menuPopup.setLayoutParams(popLp);
    b.menuPopup.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    b.menuScrim.setVisibility(View.VISIBLE);
    b.menuPopup.bringToFront();
    b.menuPopup.setVisibility(View.VISIBLE);
    b.menuPopup.setAlpha(0f);
    b.menuPopup.setScaleX(0.95f);
    b.menuPopup.setScaleY(0.95f);
    b.menuPopup.post(() -> {
      positionMenuPopup();
      // 普通毛玻璃菜单：背景磨砂透明度为 0.72，面板 View 保持不透明让文字/磁贴清晰
      b.menuPopup.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200L).start();
    });
  }


  private void positionMenuPopup() {
    if (b == null || b.menuPopup.getChildCount() == 0) return;
    View svChild = b.menuPopup.getChildAt(0);
    View refParent = b.menuPopup.getParent() instanceof View ? (View) b.menuPopup.getParent() : b.rootFrame;
    int rootW = refParent.getWidth(), rootH = refParent.getHeight();
    if (rootW <= 0 || rootH <= 0) return;
    int[] rLoc = new int[2], barLoc = new int[2], mLoc = new int[2];
    refParent.getLocationOnScreen(rLoc);
    b.launcherNavBar.getLocationOnScreen(barLoc);
    b.navMenu.getLocationOnScreen(mLoc);
    int barTop = barLoc[1] - rLoc[1];
    int availAbove = Math.max(UiTheme.dp(this, 150f), barTop - UiTheme.dp(this, 22f));
    int maxMenuH = Math.min(availAbove, (int) (rootH * 0.78f));
    if (svChild instanceof MaxHeightScrollView) ((MaxHeightScrollView) svChild).setMaxHeightPx(maxMenuH);
    b.menuPopup.measure(
      View.MeasureSpec.makeMeasureSpec(rootW, View.MeasureSpec.AT_MOST),
      View.MeasureSpec.makeMeasureSpec(rootH, View.MeasureSpec.AT_MOST));
    int mw = b.menuPopup.getMeasuredWidth();
    int mh = b.menuPopup.getMeasuredHeight();
    int left = Math.max(UiTheme.dp(this, 8f), Math.min(rootW - mw - UiTheme.dp(this, 8f), (rootW - mw) / 2));
    int top = barTop - mh - UiTheme.dp(this, 10f);
    if (top < UiTheme.dp(this, 8f)) top = UiTheme.dp(this, 8f);
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) b.menuPopup.getLayoutParams();
    lp.leftMargin = left;
    lp.topMargin = top;
    b.menuPopup.setLayoutParams(lp);
  }

  // ===== 三大金刚键 & 系统返回 =====
  private void onNavBack() {
    if (menuOpen) { dismissMenuPopup(); return; }
    if (b != null && b.launcherSearchBar.getVisibility() == View.VISIBLE) { setSearchExpanded(false); return; }
    if (multiSelectMode) { exitMultiSelect(); return; }
    if (uiState == S_RECENTS) {
      closeRecents(true);
    } else if (uiState == S_APP) {
      if (sessionUuid != null && streamConnected) Client.sendAction(sessionUuid, "buttonBack", null, 0);
    } else {
      // 桌面 APP 列表主页按返回不退出投屏：与主页键一致只给图标轻晃反馈，不做其它操作
      android.util.Log.i("Easycontrol_launcher", "back on desktop home -> icon jiggle only, session kept");
      playHomeAlreadyFeedback();
    }
  }

  private void onNavHome() {
    dismissMenuPopup();
    if (b != null && b.launcherSearchBar.getVisibility() == View.VISIBLE) setSearchExpanded(false);
    if (uiState == S_RECENTS) {
      closeRecents(false);
      showDesktop(true);
    } else if (uiState == S_APP) {
      showDesktop(true);
    } else {
      // 已经处在桌面应用列表（主页）：给图标集体轻晃 ~1 秒 + 主页键缩放脉冲作为「已在主页」明确反馈
      playHomeAlreadyFeedback();
    }
  }

  private android.animation.ValueAnimator homeJiggleAnim;
  private final java.util.List<View> homeJiggleViews = new ArrayList<>();

  private void playHomeAlreadyFeedback() {
    if (b == null || b.appGrid == null || closedActivity()) return;
    // 主页键自身轻微缩放回弹，即时响应点击
    b.navHome.animate().cancel();
    b.navHome.setScaleX(0.84f);
    b.navHome.setScaleY(0.84f);
    b.navHome.animate().scaleX(1f).scaleY(1f).setDuration(220L).start();

    if (homeJiggleAnim != null) {
      homeJiggleAnim.cancel(); // onAnimationCancel 会把上次图标 rotation 复位为 0
    }
    final java.util.List<View> icons = new ArrayList<>();
    collectAppIconViews(b.appGrid, icons);
    homeJiggleViews.clear();
    homeJiggleViews.addAll(icons);
    if (icons.isEmpty()) return;

    homeJiggleAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
    homeJiggleAnim.setDuration(1050L);
    homeJiggleAnim.setInterpolator(new android.view.animation.LinearInterpolator());
    homeJiggleAnim.addUpdateListener(anim -> {
      float prog = (float) anim.getAnimatedValue();
      float env = Math.min(1f, (1f - prog) / 0.18f); // 末段 18% 幅度平滑收敛到 0，收尾不突兀
      for (int i = 0; i < homeJiggleViews.size(); i++) {
        View v = homeJiggleViews.get(i);
        float phase = (i % 2 == 0) ? 0f : (float) Math.PI; // 相邻图标左右反向交替摆动
        float angle = (float) Math.sin(prog * Math.PI * 2f * 4.5f + phase) * 5.5f * env;
        v.setRotation(angle);
      }
    });
    homeJiggleAnim.addListener(new android.animation.AnimatorListenerAdapter() {
      private void resetAll() {
        for (View v : homeJiggleViews) if (v != null) v.setRotation(0f);
        homeJiggleViews.clear();
      }
      @Override public void onAnimationEnd(android.animation.Animator animation) { resetAll(); }
      @Override public void onAnimationCancel(android.animation.Animator animation) { resetAll(); }
    });
    homeJiggleAnim.start();
  }

  private void collectAppIconViews(View root, java.util.List<View> out) {
    if (root == null) return;
    if (root.getId() == R.id.app_icon_bg && root.isShown()) { out.add(root); return; }
    if (root instanceof ViewGroup) {
      ViewGroup vg = (ViewGroup) root;
      for (int i = 0; i < vg.getChildCount(); i++) collectAppIconViews(vg.getChildAt(i), out);
    }
  }

  private void onNavRecents() {
    dismissMenuPopup();
    if (uiState == S_RECENTS) closeRecents(true);
    else openRecents(true);
  }

  @Override
  public void onBackPressed() {
    onNavBack();
  }

  /** 桌面投屏与单应用画面全程隐藏系统状态栏/导航栏，不走普通页面的系统栏着色逻辑（避免 onResume 清掉全屏标志露出状态栏空隙）。 */
  @Override
  protected boolean useSoftUiSystemBars() { return false; }

  @Override
  public void onWindowFocusChanged(boolean hasFocus) {
    super.onWindowFocusChanged(hasFocus);
    if (hasFocus) ViewTools.setFullScreen(this);
  }

  @Override
  protected void onResume() {
    super.onResume();
    ViewTools.setFullScreen(this);
    activityResumed = true;
    setupLauncherPerfHud();
    if (statusLoopStarted) syncStatusTimer();
    else {
      mainHandler.removeCallbacks(statusFallbackTask);
      mainHandler.postDelayed(statusFallbackTask, 3000L);
    }
    if (b != null) { rebuildFilteredApps(); touchBarKeepAwake(); }
    try { ScreenOnManager.start(ScreenOnManager.MODE_FULL); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  @Override
  protected void onPause() {
    activityResumed = false;
    mainHandler.removeCallbacks(deviceStatusTask);
    mainHandler.removeCallbacks(barIdleDimTask);
    try { ScreenOnManager.release(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    super.onPause();
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    // 长按菜单中的「导出到本地 / 安装 APK 到被控 / 安装到本机」结果回调转发（与首页 MainActivity 同一套处理）
    RemoteAppAdmin.handleActivityResult(this, requestCode, resultCode, data);
  }

  // 切到小窗或 Mini 悬浮图标：只移交 Surface 并关闭本 Activity 界面，虚拟屏会话保持存活
  public void hideForOverlaySwitch() {
    if (b == null) { keepSessionOnDestroy = true; finish(); return; }
    keepSessionOnDestroy = true;
    if (device != null) Client.unregisterLauncherCallback(device.getOriginUuid());
    dismissMenuPopup();
    if (clientController != null) {
      try {
        SurfaceView sv = clientController.getTextureView();
        if (b != null && sv.getParent() == b.surfaceBox) b.surfaceBox.removeView(sv);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      clientController.clearLauncherFullView(this);
    }
    finish();
  }

  @Override
  protected void onDestroy() {
    if (refreshBtnAnimator != null) { try { refreshBtnAnimator.cancel(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } refreshBtnAnimator = null; }
    appsRefreshing = false;
    if (perfHud != null) {
      if (clientController != null) clientController.unregisterPerfHud(perfHud);
      try { perfHud.detach(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      perfHud = null;
    }
    activityResumed = false;
    mainHandler.removeCallbacks(deviceStatusTask);
    mainHandler.removeCallbacks(statusFallbackTask);
    mainHandler.removeCallbacks(memRefreshTask);
    cancelRecentCenterAnimator();
    dismissMenuPopup();
    mainHandler.removeCallbacksAndMessages(null);
    try { if (vdDialog != null) vdDialog.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (clientController != null) clientController.clearLauncherFullView(this);
    if (!keepSessionOnDestroy) {
      if (device != null) Client.unregisterLauncherCallback(device.getOriginUuid());
      if (sessionUuid != null) {
        Client.sendAction(sessionUuid, "close", null, 0);
        sessionUuid = null;
      }
    }
    if (b != null && clientController != null) {
      try {
        SurfaceView sv = clientController.getTextureView();
        // 只允许清理仍挂在本 Activity 容器里的画面；若已移交 SmallView/Mini 等新宿主绝不能拔走
        if (sv.getParent() == b.surfaceBox) b.surfaceBox.removeView(sv);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    super.onDestroy();
  }

  // ===== 图标绑定工具 =====
  private void bindIcon(ImageView icon, TextView letter, FrameLayout bg, String pkg, String name) {
    Bitmap bmp = iconMap.get(pkg);
    if (bmp != null) AppLetterIcon.applyBitmap(icon, letter, bg, bmp);
    else AppLetterIcon.apply(icon, letter, bg, pkg, name);
  }

  private void bindTinyCardIcon(ImageView icon, TextView letter, FrameLayout bg, String pkg, String name) {
    Bitmap bmp = iconMap.get(pkg);
    if (bmp != null) {
      AppLetterIcon.applyBitmap(icon, letter, bg, bmp);
      return;
    }
    icon.setVisibility(View.GONE);
    letter.setVisibility(View.VISIBLE);
    String label = name != null && !name.isEmpty() ? name : pkg;
    String first = label.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
    letter.setText(first);
    letter.setTextSize(13f);
    letter.setTextColor(UiTheme.primaryText(this));
    letter.setTranslationY(0f);
    bg.setBackground(UiTheme.round(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 6f)));
  }

  // ===== 桌面网格 Adapter（分组标题整行 + 应用格 + 长按收藏/取消收藏） =====
  private final class AppGridAdapter extends RecyclerView.Adapter<AppGridAdapter.VH> {
    static final int TYPE_APP = 1, TYPE_HEADER = 2;
    final class VH extends RecyclerView.ViewHolder {
      final ItemLauncherAppBinding row;
      VH(ItemLauncherAppBinding r) { super(r.getRoot()); row = r; }
      VH(View headerRoot) { super(headerRoot); row = null; }
    }

    @Override public int getItemViewType(int position) {
      return gridItems.get(position).isHeader() ? TYPE_HEADER : TYPE_APP;
    }

    @NonNull @Override public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      if (viewType == TYPE_HEADER) {
        LinearLayout bar = new LinearLayout(parent.getContext());
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setContentDescription("launcher_section_header");
        int pl = UiTheme.dp(parent.getContext(), 12f);
        bar.setPadding(pl, UiTheme.dp(parent.getContext(), 10f), pl, UiTheme.dp(parent.getContext(), 3f));
        RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bar.setLayoutParams(lp);
        TextView title = new TextView(parent.getContext());
        title.setTextSize(13.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(title, tlp);
        TextView hint = new TextView(parent.getContext());
        hint.setText(R.string.ui_launcher_fav_longpress_hint);
        hint.setTextSize(11f);
        hint.setTextColor(UiTheme.textSecondary(parent.getContext()));
        bar.addView(hint, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new VH(bar);
      }
      ItemLauncherAppBinding row = ItemLauncherAppBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
      row.getRoot().setBackground(UiTheme.ripple(Color.TRANSPARENT, UiTheme.dp(parent.getContext(), 14f),
        UiTheme.color(parent.getContext(), R.color.ui_ripple_neutral)));
      return new VH(row);
    }

    @Override public void onBindViewHolder(@NonNull VH holder, int position) {
      RowItem ri = gridItems.get(position);
      if (ri.isHeader()) {
        LinearLayout bar = (LinearLayout) holder.itemView;
        TextView title = (TextView) bar.getChildAt(0);
        TextView hint = (TextView) bar.getChildAt(1);
        if (ri.headerCode == 1) {
          title.setText(R.string.ui_launcher_fav_header);
          title.setTextColor(UiTheme.primaryText(RemoteLauncherActivity.this));
        } else {
          title.setText(R.string.ui_launcher_all_header);
          title.setTextColor(UiTheme.textSecondary(RemoteLauncherActivity.this));
        }
        hint.setVisibility(View.VISIBLE);
        if (multiSelectMode) {
          // 多选模式下右侧提示变为已选计数 + 点击完成退出多选
          hint.setText(getString(R.string.ui_multi_selected_hint, multiSelectedPkgs.size()));
          hint.setTextColor(UiTheme.primaryText(RemoteLauncherActivity.this));
          bar.setOnClickListener(v -> exitMultiSelect());
        } else {
          hint.setText(R.string.ui_launcher_fav_longpress_hint);
          hint.setTextColor(UiTheme.textSecondary(RemoteLauncherActivity.this));
          bar.setOnClickListener(null);
        }
        return;
      }
      LauncherBridge.AppItem item = ri.app;
      holder.row.appName.setText(item.name);
      holder.row.appName.setTextColor(UiTheme.text(RemoteLauncherActivity.this));
      holder.row.appIconBg.setRotation(0f); // 复用 ViewHolder 时清零摆动角度防残留
      bindIcon(holder.row.appIcon, holder.row.appIconLetter, holder.row.appIconBg, item.pkg, item.name);
      boolean sel = multiSelectMode && multiSelectedPkgs.contains(item.pkg);
      holder.row.appIconBg.setAlpha(multiSelectMode ? (sel ? 1f : 0.5f) : 1f);
      holder.row.getRoot().setBackground(sel
        ? UiTheme.roundStroke(UiTheme.primarySoft(RemoteLauncherActivity.this), UiTheme.dp(RemoteLauncherActivity.this, 14f),
            UiTheme.primary(RemoteLauncherActivity.this), UiTheme.strokePx(RemoteLauncherActivity.this, 1.5f))
        : UiTheme.ripple(Color.TRANSPARENT, UiTheme.dp(RemoteLauncherActivity.this, 14f),
            UiTheme.color(RemoteLauncherActivity.this, R.color.ui_ripple_neutral)));
      bindGridAppTouch(holder.row.getRoot(), item.pkg, item.name);
    }

    @Override public int getItemCount() { return gridItems.size(); }
  }

  private void showGridAppMenu(String pkg, String name) {
    if (device == null || closedActivity()) return;
    // 长按菜单与点击启动完全独立：即使目标设备安卓版本低不支持扩展屏启动，长按菜单仍正常打开；附「多选模式」入口
    RemoteAppAdmin.showAppMenu(RemoteLauncherActivity.this, device, pkg, name,
      new java.util.HashSet<>(), () -> { if (!closedActivity()) rebuildFilteredApps(); },
      () -> { if (!closedActivity()) enterMultiSelect(pkg); });
  }

  private void enterMultiSelect(String pkg) {
    multiSelectMode = true;
    multiSelectedPkgs.clear();
    if (pkg != null) multiSelectedPkgs.add(pkg);
    if (appAdapter != null) appAdapter.notifyDataSetChanged();
  }

  private void exitMultiSelect() {
    multiSelectMode = false;
    multiSelectedPkgs.clear();
    if (appAdapter != null) appAdapter.notifyDataSetChanged();
  }

  private void toggleMultiSelected(String pkg) {
    if (!multiSelectedPkgs.add(pkg)) multiSelectedPkgs.remove(pkg);
    if (appAdapter != null) appAdapter.notifyDataSetChanged();
  }

  private void openMultiSelectedMenu() {
    if (device == null || multiSelectedPkgs.isEmpty()) return;
    RemoteAppAdmin.showMultiAppMenu(this, device, new ArrayList<>(multiSelectedPkgs), () -> {
      exitMultiSelect();
      rebuildFilteredApps();
    });
  }

  /**
   * 网格图标统一触摸手势：
   * - 手指按下立即给按压缩放效果（点击与长按都有）；
   * - 按住满指定时长（480ms）且未划走 -> 到点立即弹出长按菜单（无需抬手），抬手只复位按压不再触发其它动作；
   * - 长按前划走（超 touchSlop 或越出图标区域）或父列表滚动接管 -> 取消长按且松手不触发点击；
   * - 正常短按松手 -> 播放原点击缩放动画并走版本预检打开（低版本直接提示不支持，不发起投屏）。
   */
  private void bindGridAppTouch(View root, final String pkg, final String name) {
    root.setClickable(true);
    final long holdMs = 480L;
    final int touchSlop = android.view.ViewConfiguration.get(root.getContext()).getScaledTouchSlop();
    final android.os.Handler h = mainHandler;
    root.setOnTouchListener(new View.OnTouchListener() {
      float downX, downY;
      boolean moved, lpTriggered;
      final Runnable lpTask = new Runnable() {
        @Override public void run() {
          if (!moved && root.getParent() != null) {
            lpTriggered = true;
            root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            if (multiSelectMode && multiSelectedPkgs.contains(pkg)) openMultiSelectedMenu(); // 多选中长按已选项弹批量菜单
            else showGridAppMenu(pkg, name); // 否则弹原单应用菜单（含多选模式入口）
          }
        }
      };

      private void resetScale(View v) {
        v.animate().cancel();
        v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start();
      }

      @Override public boolean onTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
          case MotionEvent.ACTION_DOWN:
            h.removeCallbacks(lpTask);
            moved = false;
            lpTriggered = false;
            downX = e.getX(); downY = e.getY();
            v.setPressed(true);
            v.animate().cancel();
            v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(85L).start(); // 按下即有的按一下效果
            h.postDelayed(lpTask, holdMs);
            return true;
          case MotionEvent.ACTION_MOVE: {
            if (moved || lpTriggered) return true; // 菜单已弹出后的微动不再改变本次手势结果
            float dx = e.getX() - downX, dy = e.getY() - downY;
            boolean outOfBounds = e.getX() < -touchSlop || e.getX() > v.getWidth() + touchSlop
              || e.getY() < -touchSlop || e.getY() > v.getHeight() + touchSlop;
            if (dx * dx + dy * dy > touchSlop * touchSlop || outOfBounds) {
              moved = true;
              h.removeCallbacks(lpTask);
              v.setPressed(false);
              resetScale(v);
            }
            return true;
          }
          case MotionEvent.ACTION_UP: {
            h.removeCallbacks(lpTask);
            v.setPressed(false);
            if (lpTriggered) {
              resetScale(v); // 长按菜单已在按住期间弹出，抬手只恢复缩放，不重复弹也不触发点击
            } else if (!moved) {
              if (multiSelectMode) {
                // 多选模式下点击格子：只切换选中/取消选中并刷新高亮，不启动应用
                resetScale(v);
                v.setAlpha(1f);
                toggleMultiSelected(pkg);
              } else {
                v.animate().cancel();
                v.animate().scaleX(1.1f).scaleY(1.1f).alpha(0.5f).setDuration(130L).withEndAction(() -> {
                  v.setScaleX(1f); v.setScaleY(1f); v.setAlpha(1f);
                  if (!closedActivity()) openAppFromGrid(pkg);
                }).start();
              }
            } else {
              resetScale(v); // 长按前划走后松手：只复位，不触发任何动作
            }
            lpTriggered = false;
            return true;
          }
          case MotionEvent.ACTION_CANCEL:
            h.removeCallbacks(lpTask);
            lpTriggered = false; moved = true;
            v.setPressed(false);
            resetScale(v);
            return true;
        }
        return false;
      }
    });
  }

  private float recentStreamRatio() {
    android.util.Pair<Integer, Integer> vs = clientController != null ? clientController.getVideoSize() : null;
    if (vs != null && vs.first > 0 && vs.second > 0) return (float) vs.first / vs.second;
    for (Bitmap b : recentSnapshots().values()) {
      if (b != null && !b.isRecycled() && b.getWidth() > 0 && b.getHeight() > 0) return (float) b.getWidth() / b.getHeight();
    }
    return 0.45f;
  }

  private java.util.Map<String, Bitmap> recentSnapshots() {
    return LauncherRecentStore.snaps(device.getOriginUuid());
  }

  // 预览框统一左右等宽内缩 + 底部等距内缩 + 圆角裁切 + FIT_CENTER 完整不裁切，让预览与顶部标题衔接自然
  private void styleRecentCardContent(ItemLauncherRecentBinding row, boolean small) {
    android.content.Context c = row.getRoot().getContext();
    int ix = small ? UiTheme.dp(c, 5f) : UiTheme.dp(c, 8f);
    int ib = ix, it = UiTheme.dp(c, 3f);
    int headerH = UiTheme.dp(c, small ? 34f : 42f);
    View topBar = ((ViewGroup) row.getRoot()).getChildAt(0);
    if (topBar != null) {
      ViewGroup.LayoutParams tblp = topBar.getLayoutParams();
      tblp.height = headerH;
      topBar.setLayoutParams(tblp);
      topBar.setPadding(UiTheme.dp(c, small ? 8f : 12f), 0, UiTheme.dp(c, small ? 4f : 8f), 0);
    }
    row.getRoot().setPadding(0, 0, 0, 0);
    android.widget.FrameLayout pf = row.cardPreviewFrame;
    android.widget.LinearLayout.LayoutParams plp = (android.widget.LinearLayout.LayoutParams) pf.getLayoutParams();
    plp.leftMargin = ix; plp.rightMargin = ix; plp.topMargin = it; plp.bottomMargin = ib;
    pf.setLayoutParams(plp);
    int pr = UiTheme.dp(c, small ? 9f : 12f);
    pf.setBackground(UiTheme.round(UiTheme.surfaceSubtle(c), pr));
    pf.setOutlineProvider(new ViewOutlineProvider() {
      @Override public void getOutline(View v, android.graphics.Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), pr); }
    });
    pf.setClipToOutline(true);
    row.cardSnapshot.setScaleType(ImageView.ScaleType.FIT_CENTER);
    row.cardPreviewFrame.setElevation(0f);
  }

  // ===== 最近任务卡片 Adapter（含上滑关闭手势） =====
  private final class RecentAdapter extends RecyclerView.Adapter<RecentAdapter.VH> {
    final class VH extends RecyclerView.ViewHolder {
      final ItemLauncherRecentBinding row;
      VH(ItemLauncherRecentBinding r) { super(r.getRoot()); row = r; }
    }

    @NonNull @Override public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      ItemLauncherRecentBinding row = ItemLauncherRecentBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
      ViewGroup.LayoutParams lp0 = row.getRoot().getLayoutParams();
      lp0.width = recentCardW;
      lp0.height = recentCardH;
      if (lp0 instanceof ViewGroup.MarginLayoutParams) {
        int m = UiTheme.dp(parent.getContext(), 7f);
        ((ViewGroup.MarginLayoutParams) lp0).setMargins(m, 0, m, 0); // 左右对称 margin，居中计算无半 gap 偏移
      }
      row.getRoot().setLayoutParams(lp0);
      // 外圈描边 + 外投影：elevation 配合圆角 outline 在卡片外圈投出柔和阴影（父容器已放开 clipChildren）
      int strokeCol = UiTheme.isAppNight(parent.getContext()) ? 0x4DFFFFFF : 0x33000000;
      row.getRoot().setBackground(UiTheme.roundStroke(UiTheme.surface(parent.getContext()), UiTheme.dp(parent.getContext(), 18f),
        strokeCol, Math.max(2, UiTheme.dp(parent.getContext(), 1.2f))));
      row.getRoot().setElevation(UiTheme.dp(parent.getContext(), 12f));
      if (lp0 instanceof ViewGroup.MarginLayoutParams) {
        int m = UiTheme.dp(parent.getContext(), 7f);
        ((ViewGroup.MarginLayoutParams) lp0).setMargins(m, 0, m, 0);
      }
      row.getRoot().setPadding(0, 0, 0, 0);
      row.cardSnapshot.setScaleType(ImageView.ScaleType.CENTER_CROP);
      final int radius = UiTheme.dp(parent.getContext(), 18f);
      row.getRoot().setOutlineProvider(new ViewOutlineProvider() {
        @Override public void getOutline(View view, android.graphics.Outline outline) {
          outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
        }
      });
      row.getRoot().setClipToOutline(true);
      styleRecentCardContent(row, false);
      return new VH(row);
    }

    @Override public void onBindViewHolder(@NonNull VH holder, int position) {
      // 复用被上滑关闭过的 ViewHolder 时复位视图状态（关闭动画结束时保持 GONE/alpha=0）
      holder.row.getRoot().setVisibility(View.VISIBLE);
      holder.row.getRoot().setAlpha(1f);
      holder.row.getRoot().setTranslationY(0f);
      RecentCard card = recentCards.get(position);
      styleRecentCardContent(holder.row, false);
      holder.row.cardTitle.setText(card.name);
      top.saymzx.easycontrol.app.helper.LauncherMemStats.bindBadge(holder.row.cardMemText, device.getOriginUuid(), card.pkg, false);
      bindTinyCardIcon(holder.row.cardIcon, holder.row.cardIconLetter, holder.row.cardIconBg, card.pkg, card.name);
      Bitmap snap = snapshots.get(card.pkg);
      if (snap != null && !snap.isRecycled()) {
        holder.row.cardSnapshot.setVisibility(View.VISIBLE);
        holder.row.cardSnapshot.setImageBitmap(snap);
        holder.row.cardPlaceholder.setVisibility(View.GONE);
        holder.row.cardEmptyIcon.setVisibility(View.GONE);
      } else {
        holder.row.cardSnapshot.setVisibility(View.GONE);
        // 无预览画面时在预览框正中间显示应用大图标（不显示应用名称文字）；图标缓存缺失才退回文字兜底
        Bitmap icBmp = iconMap.get(card.pkg);
        if (icBmp == null || icBmp.isRecycled()) {
          icBmp = top.saymzx.easycontrol.app.helper.LauncherBridge.getCachedIconSync(device, card.pkg);
        }
        ViewGroup.LayoutParams ielp = holder.row.cardEmptyIcon.getLayoutParams();
        int esz = UiTheme.dp(RemoteLauncherActivity.this, 72f);
        ielp.width = esz; ielp.height = esz;
        holder.row.cardEmptyIcon.setLayoutParams(ielp);
        holder.row.cardEmptyIcon.setOnTouchListener((v, e) -> handleSwipeTouch(e, holder.row.getRoot(), holder, card));
        if (icBmp != null && !icBmp.isRecycled()) {
          holder.row.cardEmptyIcon.setImageBitmap(icBmp);
          holder.row.cardEmptyIcon.setVisibility(View.VISIBLE);
          holder.row.cardPlaceholder.setVisibility(View.GONE);
        } else {
          holder.row.cardEmptyIcon.setVisibility(View.GONE);
          holder.row.cardPlaceholder.setVisibility(View.VISIBLE);
          holder.row.cardPlaceholder.setText(card.name);
        }
      }
      ViewGroup.LayoutParams rlp = holder.row.getRoot().getLayoutParams();
      rlp.width = recentCardW;
      rlp.height = recentCardH;
      if (rlp instanceof ViewGroup.MarginLayoutParams) {
        int m = UiTheme.dp(RemoteLauncherActivity.this, 7f);
        ((ViewGroup.MarginLayoutParams) rlp).setMargins(m, 0, m, 0);
      }
      holder.row.getRoot().setElevation(UiTheme.dp(RemoteLauncherActivity.this, 12f));
      styleRecentCardContent(holder.row, false);
      holder.row.getRoot().setLayoutParams(rlp);

      holder.row.cardClose.setOnClickListener(v -> {
        int pos = holder.getAdapterPosition();
        if (pos >= 0 && pos < recentCards.size()) {
          holder.row.getRoot().animate().alpha(0f).setDuration(150L).withEndAction(() -> {
            holder.row.getRoot().setVisibility(View.GONE);
            dismissRecentCardAt(pos, card);
          }).start();
        }
      });
      holder.row.getRoot().setOnClickListener(v -> switchToTaskFromRecents(card));

      holder.row.cardSnapshot.setOnTouchListener((v, e) -> handleSwipeTouch(e, holder.row.getRoot(), holder, card));
      holder.row.cardPreviewFrame.setOnTouchListener((v, e) -> handleSwipeTouch(e, holder.row.getRoot(), holder, card));
    }

    private float touchDownX, touchDownY;
    private boolean verticalDragging = false;
    private boolean downRubberDragging = false;
    private final int touchSlop = UiTheme.dp(RemoteLauncherActivity.this, 10f);

    private boolean handleSwipeTouch(MotionEvent e, View cardRoot, VH holder, RecentCard card) {
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          touchDownX = e.getRawX();
          touchDownY = e.getRawY();
          verticalDragging = false;
          downRubberDragging = false;
          cardRoot.animate().cancel();
          return true; // 必须消费 DOWN 才能收到后续 MOVE/UP（水平滑交给 RecyclerView 拦截）
        case MotionEvent.ACTION_MOVE:
          float dx = e.getRawX() - touchDownX;
          float dy = e.getRawY() - touchDownY;
          if (!verticalDragging && !downRubberDragging && dy < -touchSlop && Math.abs(dy) > Math.abs(dx)) {
            verticalDragging = true;
            if (cardRoot.getParent() != null) cardRoot.getParent().requestDisallowInterceptTouchEvent(true);
          } else if (!verticalDragging && !downRubberDragging && dy > touchSlop && Math.abs(dy) > Math.abs(dx)) {
            // 下滑：允许拖动但越往下滑阻力越大（指数逼近上限），松手弹回中间
            downRubberDragging = true;
            if (cardRoot.getParent() != null) cardRoot.getParent().requestDisallowInterceptTouchEvent(true);
          }
          if (verticalDragging) {
            cardRoot.setTranslationY(Math.min(0f, dy));
            return true;
          }
          if (downRubberDragging) {
            float maxPull = UiTheme.dp(RemoteLauncherActivity.this, 180f);
            cardRoot.setTranslationY(maxPull * (1f - (float) Math.exp(-Math.max(0f, dy) / maxPull)));
            return true;
          }
          if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
            // 横向手势：交回给横向任务列表滚动
            return false;
          }
          return true;
        case MotionEvent.ACTION_UP:
          if (downRubberDragging) {
            downRubberDragging = false;
            cardRoot.animate().translationY(0f).setDuration(260L)
              .setInterpolator(new OvershootInterpolator(1.2f)).start();
            return true;
          }
          if (verticalDragging) {
            float totalDy = e.getRawY() - touchDownY;
            verticalDragging = false;
            if (totalDy < -UiTheme.dp(RemoteLauncherActivity.this, 64f)) {
              int pos = holder.getAdapterPosition();
              cardRoot.animate().translationY(totalDy - UiTheme.dp(RemoteLauncherActivity.this, 200f)).alpha(0f).setDuration(180L)
                .withEndAction(() -> {
                  // 保持完全透明并先隐藏，避免 notifyItemRemoved 前卡片在中间闪现一帧
                  cardRoot.setVisibility(View.GONE);
                  cardRoot.setAlpha(0f);
                  if (pos >= 0 && pos < recentCards.size()) dismissRecentCardAt(pos, card);
                }).start();
            } else {
              cardRoot.animate().translationY(0f).setDuration(180L)
                .setInterpolator(new OvershootInterpolator(1.5f)).start();
            }
            return true;
          }
          // 未进入纵向拖拽的短按：切换回该任务（水平位移大则说明交给列表滚动，不触发）
          if (Math.abs(e.getRawX() - touchDownX) < touchSlop && Math.abs(e.getRawY() - touchDownY) < touchSlop) {
            switchToTaskFromRecents(card);
          }
          return true;
        case MotionEvent.ACTION_CANCEL:
          downRubberDragging = false;
          if (verticalDragging) {
            verticalDragging = false;
            cardRoot.animate().translationY(0f).setDuration(160L).start();
            return true;
          }
          return false;
      }
      return false;
    }

    @Override public void onBindViewHolder(@NonNull VH holder, int position, java.util.List<Object> payloads) {
      if (!payloads.isEmpty() && payloads.contains(top.saymzx.easycontrol.app.helper.LauncherMemStats.PAYLOAD)) {
        if (position < recentCards.size()) {
          top.saymzx.easycontrol.app.helper.LauncherMemStats.bindBadge(
            holder.row.cardMemText, device.getOriginUuid(), recentCards.get(position).pkg, false);
        }
        return; // 内存更新只改文字，不动尺寸/动画/截图
      }
      super.onBindViewHolder(holder, position, payloads);
    }

    @Override public int getItemCount() { return recentCards.size(); }
  }
}
