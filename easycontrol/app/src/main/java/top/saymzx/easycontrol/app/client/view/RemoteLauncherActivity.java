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
import top.saymzx.easycontrol.app.entity.MyInterface;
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
  private int reuseVdDisplayId = -1;
  private int takeoverVdDisplayId = -1;

  private int uiState = S_DESKTOP;
  private boolean listOnlyMode = false;
  private boolean multiSelectMode = false;
  private PerfHud perfHud;
  private top.saymzx.easycontrol.app.ui.FrostedGlassDrawable navGlass;
  private boolean launcherHudPosed = false;
  private top.saymzx.easycontrol.app.client.view.BatteryNumView batteryStatusIcon;
  private android.widget.ImageView screenStatusIcon;
  private TextView recentsCpuView;
  private top.saymzx.easycontrol.app.ui.UiBottomSheetDialog exitCastDialog;
  private boolean statusLoopStarted = false;
  private boolean activityResumed = false;
  private static final long STATUS_POLL_INTERVAL_MS = 5000L; // 顶部电池充放电功率每 5s 刷新一次

  private boolean canRunStatusPoll() {
    return b != null && !closedActivity() && device != null && statusLoopStarted
      && activityResumed && (uiState == S_DESKTOP || uiState == S_RECENTS);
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
    top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "status+sdk kicked after apps, costFromCreate=" + (System.currentTimeMillis() - onCreateStartMs) + "ms");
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
      top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "status poll tick on home");
      refreshDeviceStatus();
      mainHandler.postDelayed(this, STATUS_POLL_INTERVAL_MS);
    }
  };
  private final Runnable memRefreshTask = new Runnable() {
    @Override public void run() {
      if (b == null || closedActivity() || !activityResumed || uiState != S_RECENTS) return;
      refreshRecentsMem();
      mainHandler.postDelayed(this, 4000L);
    }
  };
  private final java.util.LinkedHashSet<String> multiSelectedPkgs = new java.util.LinkedHashSet<>(); // 仅展示 APP 列表（对方不支持虚拟屏或虚拟屏创建失败时的兜底模式）
  private boolean vdConnectFailed = false; // 预建虚拟屏失败标记：进入不弹错，点击 APP 时才弹框提示
  private int beforeRecents = S_DESKTOP;
  private String currentAppPkg = "";
  private int lastForegroundTaskId = -1;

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
  private int launcherNavBarRotationStep = 0; // 悬浮导航栏朝向：0=底部横排 1=右侧竖排 2=顶部横排 3=左侧竖排
  private float barDownX, barDownY, barStartTx, barStartTy;
  private int barTouchSlop = 10;
  private boolean rotationLockedBySetting = false;
  private int lastRemoteOrientation = android.content.res.Configuration.ORIENTATION_UNDEFINED;
  private int lastLocalOrientation = android.content.res.Configuration.ORIENTATION_UNDEFINED;
  private final ClientController.VideoSizeListener videoSizeListener = this::onRemoteVideoSizeChanged;
  // 悬浮栏两级透明度：平时半透 0.72，静置 3 秒进一步变透 0.34；触摸/拖动立即还原 0.72
  private static final float BAR_ALPHA_ACTIVE = 0.72f;
  private static final float BAR_ALPHA_IDLE = 0.34f;
  private static final float HANDLE_ALPHA_ACTIVE = 0.68f;
  private static final float HANDLE_ALPHA_IDLE = 0.30f;
  private static final long BAR_IDLE_DIM_MS = 3000L;
  private final top.saymzx.easycontrol.app.ui.NavPillDimmer barDimmer = new top.saymzx.easycontrol.app.ui.NavPillDimmer(
    mainHandler, BAR_ALPHA_ACTIVE, BAR_ALPHA_IDLE, HANDLE_ALPHA_ACTIVE, HANDLE_ALPHA_IDLE, BAR_IDLE_DIM_MS);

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
    lastLocalOrientation = getResources().getConfiguration().orientation;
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
    reuseVdDisplayId = getIntent().getIntExtra("reuseVdDisplayId", -1);
    takeoverVdDisplayId = getIntent().getIntExtra("takeoverVdDisplayId", -1);
    if (takeoverVdDisplayId > 0) forceNewSession = true;
    deviceName = device.name != null ? device.name : device.address;
    b.launcherTitle.setText(deviceName);

    UiTheme.applyActivityBars(this);
    ViewTools.setFullScreen(this);
    setupViews();
    if (b != null) { b.rootFrame.setBackground(new top.saymzx.easycontrol.app.ui.AuroraBackdropDrawable(this)); b.desktopLayer.setBackground(new top.saymzx.easycontrol.app.ui.AuroraBackdropDrawable(this)); }
    setupMemSummaryToggle();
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

  private void syncSearchBarSizeToHeader() {
    if (b == null) return;
    int hw = b.launcherHeaderRow.getWidth();
    int hh = b.launcherHeaderRow.getHeight();
    ViewGroup.LayoutParams lp = b.launcherSearchBar.getLayoutParams();
    if (lp instanceof FrameLayout.LayoutParams) {
      FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
      if (hw > 0) flp.width = hw;
      if (hh > 0) flp.height = hh;
      b.launcherSearchBar.setLayoutParams(flp);
    }
  }

  // 搜索态切换：点击搜索后在与顶部胶囊同宽的位置展开搜索框并聚焦输入；收起时清空筛选并恢复胶囊
  private void setSearchExpanded(boolean expand) {
    if (b == null) return;
    if (expand) {
      syncSearchBarSizeToHeader();
      b.launcherSearchBar.post(this::syncSearchBarSizeToHeader);
    }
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
    // 顶部去掉长标题与两侧撑开弹簧，只留状态+功能图标聚拢成居中悬浮的半透明毛玻璃胶囊，
    // 直接叠在应用列表上方不再独占一整行（横屏尤其省高度）。
    for (int i = b.launcherHeaderRow.getChildCount() - 1; i >= 0; i--) {
      View ch = b.launcherHeaderRow.getChildAt(i);
      ViewGroup.LayoutParams plp = ch.getLayoutParams();
      if (ch == b.launcherTitle || (plp instanceof android.widget.LinearLayout.LayoutParams
          && ((android.widget.LinearLayout.LayoutParams) plp).weight > 0)) {
        b.launcherHeaderRow.removeView(ch);
      }
    }
    b.launcherHeaderRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.CENTER_HORIZONTAL);
    b.launcherHeaderRow.setPadding(UiTheme.dp(this, 8f), UiTheme.dp(this, 2f),
      UiTheme.dp(this, 8f), UiTheme.dp(this, 2f));
    // 重排为：亮屏/息屏图标（左）+ 电池（中）+ 搜索（右），刷新按钮已移除
    b.launcherHeaderRow.removeView(b.launcherSearchBtn);
    b.launcherHeaderRow.removeView(b.deviceStatusBar);
    android.widget.LinearLayout.LayoutParams statusLp = new android.widget.LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    b.launcherHeaderRow.addView(b.deviceStatusBar, statusLp);
    b.launcherSearchBtn.setPadding(UiTheme.dp(this, 6f), UiTheme.dp(this, 6f), UiTheme.dp(this, 6f), UiTheme.dp(this, 6f));
    b.launcherSearchBtn.setImageTintList(android.content.res.ColorStateList.valueOf(UiTheme.color(this, R.color.ui_text_secondary)));
    b.launcherHeaderRow.addView(b.launcherSearchBtn, new android.widget.LinearLayout.LayoutParams(
      UiTheme.dp(this, 36f), UiTheme.dp(this, 36f)));
    top.saymzx.easycontrol.app.ui.FrostedGlassDrawable headerGlass =
      new top.saymzx.easycontrol.app.ui.FrostedGlassDrawable(this, UiTheme.dp(this, 20f));
    headerGlass.setDark(UiTheme.isAppNight(this));
    headerGlass.setGlassAlpha(0.34f);
    b.launcherHeaderRow.setBackground(headerGlass);
    ViewGroup headerOldParent = (ViewGroup) b.launcherHeaderRow.getParent();
    if (headerOldParent != null) headerOldParent.removeView(b.launcherHeaderRow);
    ViewGroup gridParent = (ViewGroup) b.appGrid.getParent();
    android.widget.FrameLayout.LayoutParams hhLp = new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
      Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    hhLp.topMargin = UiTheme.dp(this, 6f);
    gridParent.addView(b.launcherHeaderRow, hhLp);
    // 搜索框移到同一浮层并居中对齐顶部胶囊，展开时宽度动态取胶囊宽度
    ViewGroup searchOldParent = (ViewGroup) b.launcherSearchBar.getParent();
    if (searchOldParent != null) searchOldParent.removeView(b.launcherSearchBar);
    android.widget.FrameLayout.LayoutParams sbarLp = new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
      Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    sbarLp.topMargin = UiTheme.dp(this, 6f);
    gridParent.addView(b.launcherSearchBar, sbarLp);
    b.launcherSearchBar.setPadding(UiTheme.dp(this, 4f), 0, UiTheme.dp(this, 4f), 0);
    b.launcherSearchBar.setBackground(UiTheme.roundStroke(UiTheme.surface(this), UiTheme.dp(this, 20f),
      UiTheme.divider(this), UiTheme.strokePx(this, 1f)));
    android.widget.LinearLayout.LayoutParams backLp = (android.widget.LinearLayout.LayoutParams) b.launcherSearchBack.getLayoutParams();
    backLp.width = UiTheme.dp(this, 32f); backLp.height = UiTheme.dp(this, 32f);
    b.launcherSearchBack.setLayoutParams(backLp);
    android.widget.LinearLayout.LayoutParams clearLp = (android.widget.LinearLayout.LayoutParams) b.launcherSearchClear.getLayoutParams();
    clearLp.width = UiTheme.dp(this, 32f); clearLp.height = UiTheme.dp(this, 32f);
    b.launcherSearchClear.setLayoutParams(clearLp);
    b.launcherSearch.setTextSize(12.5f);
    b.appGrid.setPadding(b.appGrid.getPaddingLeft(), UiTheme.dp(this, 56f),
      b.appGrid.getPaddingRight(), b.appGrid.getPaddingBottom());

    // 预热：appLayer 保持 VISIBLE 但压在桌面下方，保证 surfaceView 一挂上就有有效 Surface、提前初始化 ClientPlayer
    b.appLayer.setVisibility(View.VISIBLE);
    b.appLayer.setAlpha(1f);
    b.desktopLayer.bringToFront();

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
        // 滚动停稳后居中；手指还按着或已启动加速吸附时不插手
        b.recentList.post(() -> {
          if (!recentsAutoSnapping && !recentTouchActive && uiState == S_RECENTS) centerNearestRecentCard(true);
        });
      }
    });
    // 多任务页点击空白区域返回主页（桌面）
    b.recentsLayer.setOnClickListener(v -> {
      if (uiState == S_RECENTS) onNavHome();
    });
    // 吞掉 RecyclerView 默认的减速惯性滑行，松手改由加速吸附动画把卡片送到目标槽位
    b.recentList.setOnFlingListener(new RecyclerView.OnFlingListener() {
      @Override public boolean onFling(int velocityX, int velocityY) {
        if (uiState != S_RECENTS) return false;
        // 非纯横向手势但仍产生惯性时，用速度方向补一次加速吸附，避免停在两张卡中间
        if (!recentReleaseSnapped) snapRecentCardOnRelease(b.recentList, -velocityX * 0.08f);
        return true;
      }
    });
    // 用 OnItemTouchListener 观察全部触摸（含卡片子视图消费的事件），不抢手势，
    // 这样即使卡片正在滚动也能准确区分「点卡片」和「点空白」，不会误返回主页
    final int recentBlankTouchSlop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
    b.recentList.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
      @Override public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
        if (uiState != S_RECENTS) return false;
        switch (e.getActionMasked()) {
          case MotionEvent.ACTION_DOWN: {
            cancelRecentCenterAnimator();
            recentTouchActive = true;
            recentReleaseSnapped = false;
            recentDownX = e.getX();
            recentDownY = e.getY();
            recentHorizontalSwiping = false;
            View hit = rv.findChildViewUnder(e.getX(), e.getY());
            recentBlankTapActive = hit == null;
            recentDownCenterIdx = findNearestRecentCardIndex(rv);
            // 卡片还在滚动/惯性滑动时点按：立刻停住列表，让本次点按命中手指下的那张卡片
            // （否则卡片继续移动会被回收复用或被父列表抢走手势，误判成点空白返回主页）
            if (hit != null && rv.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) rv.stopScroll();
            break;
          }
          case MotionEvent.ACTION_MOVE: {
            float dx = e.getX() - recentDownX;
            float dy = e.getY() - recentDownY;
            if (dx * dx + dy * dy > recentBlankTouchSlop * recentBlankTouchSlop) {
              recentBlankTapActive = false;
              if (!recentHorizontalSwiping && Math.abs(dx) > recentBlankTouchSlop && Math.abs(dx) > Math.abs(dy)) {
                recentHorizontalSwiping = true;
              }
            }
            break;
          }
          case MotionEvent.ACTION_UP: {
            recentTouchActive = false;
            float dx = e.getX() - recentDownX;
            float dy = e.getY() - recentDownY;
            boolean tap = dx * dx + dy * dy <= recentBlankTouchSlop * recentBlankTouchSlop;
            View hit = rv.findChildViewUnder(e.getX(), e.getY());
            if (recentBlankTapActive && tap && hit == null) {
              onNavHome();
            } else if (recentHorizontalSwiping) {
              // 手指离开卡片：沿滑动方向加速吸附到对应卡片位置，不再减速滑行
              snapRecentCardOnRelease(rv, dx);
            } else if (hit == null) {
              b.recentList.post(() -> {
                if (!recentsAutoSnapping && uiState == S_RECENTS) centerNearestRecentCard(true);
              });
            }
            recentBlankTapActive = false;
            recentHorizontalSwiping = false;
            break;
          }
          case MotionEvent.ACTION_CANCEL:
            recentTouchActive = false;
            recentBlankTapActive = false;
            recentHorizontalSwiping = false;
            break;
        }
        return false; // 只观察手势，不拦截
      }
    });

    // 全屏桌面投屏多任务顶栏（左「最近任务」右「全部清除」）顶部距离在原 6dp 基础上加大一个系统状态栏高度
    int sbHeightPx = 0;
    int sbResId = getResources().getIdentifier("status_bar_height", "dimen", "android");
    if (sbResId > 0) sbHeightPx = getResources().getDimensionPixelSize(sbResId);
    b.recentsHeaderBar.setPadding(b.recentsHeaderBar.getPaddingLeft(), b.recentsHeaderBar.getPaddingTop() + sbHeightPx,
      b.recentsHeaderBar.getPaddingRight(), b.recentsHeaderBar.getPaddingBottom());
    b.clearAllBtn.setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(this), UiTheme.dp(this, 999f), UiTheme.color(this, R.color.ui_ripple)));
    recentsCpuView = b.recentsCpuStatus;
    android.graphics.drawable.Drawable cpuIcon = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ui_ic_cpu);
    if (cpuIcon != null) {
      cpuIcon.setTint(UiTheme.color(this, R.color.ui_text_secondary));
      int ico = UiTheme.dp(this, 13f);
      cpuIcon.setBounds(0, 0, ico, ico);
      recentsCpuView.setCompoundDrawables(cpuIcon, null, null, null);
      recentsCpuView.setCompoundDrawablePadding(UiTheme.dp(this, 2f));
    }
    recentsCpuView.setVisibility(View.GONE);
    UiButtons.applyStyle(b.recentBackHomeBtn, UiButtons.SOFT);
    b.clearAllBtn.setOnClickListener(v -> clearAllRecentTasks());
    b.recentBackHomeBtn.setOnClickListener(v -> {
      closeRecents(false);
      showDesktop(true);
    });

    b.navMenu.setOnClickListener(v -> { touchBarKeepAwake(); toggleMenuPopup(); });
    // 长按三点直接旋转导航栏（无需打开菜单），轻点仍打开菜单
    b.navMenu.setOnLongClickListener(v -> {
      touchBarKeepAwake();
      v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
      dismissMenuPopup();
      rotateLauncherNavBar();
      int res = launcherNavBarRotationStep == 0 ? R.string.ui_nav_pos_bottom : launcherNavBarRotationStep == 1 ? R.string.ui_nav_pos_right
        : launcherNavBarRotationStep == 2 ? R.string.ui_nav_pos_top : R.string.ui_nav_pos_left;
      Toast.makeText(this, getString(R.string.ui_nav_bar_title) + ": " + getString(res), Toast.LENGTH_SHORT).show();
      return true;
    });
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
    navGlass = new top.saymzx.easycontrol.app.ui.FrostedGlassDrawable(this, UiTheme.dp(this, 14f)); // 匹配 44dp 胶囊高度，收紧两侧弧度
    for (int id : new int[]{R.id.nav_hide, R.id.nav_back, R.id.nav_home, R.id.nav_recents, R.id.nav_menu}) { android.view.View v = b.getRoot().findViewById(id); if (v instanceof android.widget.ImageView) ((android.widget.ImageView) v).setImageTintList(android.content.res.ColorStateList.valueOf(UiTheme.text(this))); }
    navGlass.setCornerRadius(UiTheme.dp(this, 999f));
    b.launcherNavBar.setBackground(navGlass);
    b.launcherNavBar.setElevation(UiTheme.dp(this, 12f));
    b.launcherNavBar.setClipToOutline(true);
    top.saymzx.easycontrol.app.ui.FrostedGlassDrawable.applyLegacyShadowFix(b.launcherNavBar);
    b.menuScrim.setOnClickListener(v -> dismissMenuPopup());
    // 吸附手柄样式与镜像/小窗完全统一：同材质玻璃底 + 与胶囊图标同色（UiTheme.text）的箭头
    top.saymzx.easycontrol.app.ui.NavEdgeHandleStyle.apply(this, b.navEdgeHandle);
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
    b.rootFrame.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
      if (r - l != or - ol || bt - t != ob - ot) {
        b.rootFrame.post(this::clampNavBarToScreen);
        b.rootFrame.postDelayed(this::clampNavBarToScreen, 200L);
      }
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
    // 卡片方向与比例跟随本机当前屏幕横竖屏（而不是远端固定虚拟屏的旧宽高），旋转后立即切换为新的横/竖比例
    android.util.DisplayMetrics realDm = top.saymzx.easycontrol.app.helper.PublicTools.getScreenSize();
    boolean hasReal = realDm != null && realDm.widthPixels > 0 && realDm.heightPixels > 0;
    int screenW = hasReal ? realDm.widthPixels : (b.getRoot().getWidth() > 0 ? b.getRoot().getWidth() : dm.widthPixels);
    int screenH = hasReal ? realDm.heightPixels : (b.getRoot().getHeight() > 0 ? b.getRoot().getHeight() : dm.heightPixels);
    boolean land = screenW > screenH;
    // 先定卡片高度预算（避开顶部标题与底部悬浮胶囊），再按本机屏幕比例反推预览宽高与卡片总宽，
    // 预览图按 CENTER_CROP 填满新方向的预览框（旋转后旧方向截图不会被压缩或留白）
    // 以投屏层竖直中线为基准计算对称可用高度（上方避开标题栏、下方避开悬浮胶囊且上下边距对称）
    // 投屏层全屏铺满，直接用本机当前屏幕高度；旋转后 recents_layer 隐藏期间 getHeight() 可能仍是旧方向缓存高度，导致首次打开卡片被算小
    int layerH = screenH;
    int topHdrH = (b.recentsLayer.getChildCount() > 0 && b.recentsLayer.getChildAt(0).getHeight() > 0)
      ? b.recentsLayer.getChildAt(0).getHeight() : UiTheme.dp(this, 52f);
    float centerY = layerH / 2f;
    int distUp = Math.round(centerY - topHdrH) - UiTheme.dp(this, 12f);
    int distDown = Math.round((layerH - UiTheme.dp(this, 60f)) - centerY) - UiTheme.dp(this, 12f);
    int maxSymmetricH = 2 * Math.max(UiTheme.dp(this, 120f), Math.min(distUp, distDown));
    int availH = Math.max(UiTheme.dp(this, 160f), screenH - UiTheme.dp(this, 112f));
    int chBudget = Math.min((int) (availH * 0.88f), maxSymmetricH);
    float ratio = (float) screenW / Math.max(1, screenH);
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
  private boolean recentTouchActive = false; // 手指是否按在多任务列表上（点按/拖动期间不自动居中）
  private boolean recentBlankTapActive = false; // 本次按下是否落在卡片间的空白处
  private boolean recentHorizontalSwiping = false; // 本次手势是否为横向滑动卡片
  private boolean recentReleaseSnapped = false; // 本次松手是否已启动加速吸附
  private float recentDownX = 0f, recentDownY = 0f;
  private int recentDownCenterIdx = -1;

  private void cancelRecentCenterAnimator() {
    recentsAutoSnapping = false;
    if (recentCenterAnimator != null) {
      try { recentCenterAnimator.cancel(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      recentCenterAnimator = null;
    }
  }

  /** 打开多任务页时定位并居中到最右侧（最新/当前选中）的卡片。 */
  private void positionToLastRecentCard() {
    if (b == null || b.recentList == null || recentCards.isEmpty()) return;
    cancelRecentCenterAnimator();
    b.recentList.scrollToPosition(recentCards.size() - 1);
    b.recentList.post(() -> {
      if (uiState == S_RECENTS) centerNearestRecentCard(false);
    });
  }

  /** 找离屏幕正中线最近的卡片索引。 */
  private int findNearestRecentCardIndex(RecyclerView rv) {
    if (rv == null || recentCards.isEmpty()) return -1;
    int center = rv.getWidth() / 2;
    int bestDist = Integer.MAX_VALUE, bestIdx = -1;
    for (int i = 0; i < rv.getChildCount(); i++) {
      View ch = rv.getChildAt(i);
      int idx = rv.getChildAdapterPosition(ch);
      if (idx == RecyclerView.NO_POSITION) continue;
      int d = Math.abs((ch.getLeft() + ch.getRight()) / 2 - center);
      if (d < bestDist) { bestDist = d; bestIdx = idx; }
    }
    return bestIdx;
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
    animateRecentScrollBy(delta, false);
  }

  /**
   * 手指左右滑动松手后：沿滑动方向加速吸附到对应卡片槽位。
   * swipeDx < 0 表示手指向左滑（去右边的新卡），swipeDx > 0 表示向右滑（去左边的旧卡）。
   */
  private void snapRecentCardOnRelease(RecyclerView rv, float swipeDx) {
    if (rv == null || recentCards.isEmpty()) return;
    recentReleaseSnapped = true;
    int rvW = rv.getWidth();
    if (rvW <= 0) return;
    updateRecentListPadding();
    int center = rvW / 2;
    int slot = recentCardW + UiTheme.dp(this, 14f); // 卡宽 + 左右各 7dp margin
    if (slot <= 0) return;
    float threshold = Math.max(slot * 0.18f, UiTheme.dp(this, 20f));
    int baseIdx = recentDownCenterIdx >= 0 ? recentDownCenterIdx : findNearestRecentCardIndex(rv);
    int delta;
    if (Math.abs(swipeDx) <= threshold || baseIdx < 0) {
      // 微移：原地加速对齐到最近的卡片槽位
      View nearest = null;
      int bestDist = Integer.MAX_VALUE;
      for (int i = 0; i < rv.getChildCount(); i++) {
        View ch = rv.getChildAt(i);
        int d = Math.abs((ch.getLeft() + ch.getRight()) / 2 - center);
        if (d < bestDist) { bestDist = d; nearest = ch; }
      }
      if (nearest == null) return;
      delta = ((nearest.getLeft() + nearest.getRight()) / 2) - center;
    } else {
      // 至少推进一张卡片，滑得越远按整卡步距多推进；左滑 -> 右侧新卡，右滑 -> 左侧旧卡
      boolean forward = swipeDx < 0;
      int step = Math.min(2, Math.max(1, Math.round(Math.abs(swipeDx) / (float) slot)));
      int targetIdx = Math.max(0, Math.min(recentCards.size() - 1, baseIdx + (forward ? step : -step)));
      View target = null;
      for (int i = 0; i < rv.getChildCount(); i++) {
        View ch = rv.getChildAt(i);
        if (rv.getChildAdapterPosition(ch) == targetIdx) { target = ch; break; }
      }
      delta = target != null
        ? ((target.getLeft() + target.getRight()) / 2) - center
        : (forward ? slot * step : -slot * step);
    }
    if (Math.abs(delta) <= 2) return;
    rv.stopScroll(); // 结束 DRAGGING 并阻止默认减速 fling 接管
    animateRecentScrollBy(delta, true);
  }

  /** 卡片列表补间滚动：accelerate=true 用顺滑加速入位曲线（松手吸附），false 用缓出曲线（静止后居中）。 */
  private void animateRecentScrollBy(int delta, boolean accelerate) {
    cancelRecentCenterAnimator();
    recentsAutoSnapping = true;
    final float[] lastFloat = {0f};
    recentCenterAnimator = android.animation.ValueAnimator.ofFloat(0f, (float) delta);
    recentCenterAnimator.setDuration(260L);
    // 松手吸附曲线：P1(0.25, 0.15) 起步不滞涩、顺势把卡片带起来，P2(0.2, 1.0) 末段切向水平 → 平滑收速入位不生硬急停
    recentCenterAnimator.setInterpolator(accelerate
      ? new PathInterpolator(0.25f, 0.15f, 0.2f, 1f)
      : new PathInterpolator(0.22f, 1f, 0.36f, 1f));
    recentCenterAnimator.addUpdateListener(anim -> {
      if (b == null || b.recentList == null) return;
      float val = (Float) anim.getAnimatedValue();
      int step = Math.round(val - lastFloat[0]);
      if (step == 0) return;
      lastFloat[0] += step;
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
    int localOrient = newConfig != null ? newConfig.orientation : getResources().getConfiguration().orientation;
    if (localOrient != lastLocalOrientation) {
      lastLocalOrientation = localOrient;
      // 开启跟随系统旋转时，本机自动旋转后同步通知被控端切到相同横竖方向
      if (device != null && device.followSystemRotation && clientController != null
        && (localOrient == android.content.res.Configuration.ORIENTATION_LANDSCAPE
          || localOrient == android.content.res.Configuration.ORIENTATION_PORTRAIT)) {
        clientController.rotateRemoteToOrientation(localOrient == android.content.res.Configuration.ORIENTATION_LANDSCAPE);
      }
    }
    ViewTools.setFullScreen(this);
    top.saymzx.easycontrol.app.ui.NavEdgeHandleStyle.applyTheme(this, b.navEdgeHandle);
    applyGridSpan();
    // 旋转后立即及布局完成后多次钳制悬浮导航条/边缘手柄，防止旧方向的平移落在新宽高之外
    clampNavBarToScreen();
    b.rootFrame.post(this::clampNavBarToScreen);
    b.rootFrame.postDelayed(this::clampNavBarToScreen, 150L);
    b.rootFrame.postDelayed(this::clampNavBarToScreen, 350L);
    // 横竖屏切换后立即按本机新方向重算多任务卡片尺寸与比例，并在布局稳定后再校正一次
    updateRecentCardSizes();
    b.appGrid.post(this::updateRecentCardSizes);
    if (uiState == S_RECENTS) {
      b.recentList.postDelayed(() -> {
        if (closedActivity() || uiState != S_RECENTS) return;
        updateRecentListPadding();
        centerNearestRecentCard(false);
      }, 140L);
    }
    b.appGrid.postDelayed(this::updateRecentCardSizes, 120L);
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
      top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "apps grid rendered count=" + (apps != null ? apps.size() : 0) + " kick=" + kickAfter + " costFromCreate=" + (System.currentTimeMillis() - onCreateStartMs) + "ms");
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
    };
    final boolean hadCacheAtStart = LauncherBridge.hasAnyCachedApps(device.getOriginUuid());
    LauncherBridge.loadLauncherApps(device, forceRefresh,
      // 首返：有缓存时立即铺满列表（稍后由 silentCb 完成后补状态）；无缓存/强制刷新时本次本身就是新鲜拉取，直接完成后启动状态
      apps -> firstRender.run(apps, !hadCacheAtStart || forceRefresh),
      // 静默新鲜刷新：列表内容变化才原地更新（不闪屏、不重建未变列表），完成后立即启动状态轮询
      (apps, changed) -> {
        if (changed && !apps.isEmpty()) firstRender.run(apps, false);
        kickDeviceStatusAndSdkNow();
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
      // 2) 最近运行：按最近启动从新到旧，最多展示当前网格列数对应的 2 行
      int span = 4;
      RecyclerView.LayoutManager rlm = b.appGrid.getLayoutManager();
      if (rlm instanceof GridLayoutManager) span = ((GridLayoutManager) rlm).getSpanCount();
      int maxRecent = Math.max(2, span) * 2;
      List<LauncherBridge.AppItem> recentItems = new ArrayList<>();
      for (AppStore.RecentApp r : AppStore.getRecents(su)) {
        if (recentItems.size() >= maxRecent) break;
        LauncherBridge.AppItem a = appByPkg.get(r.pkg);
        if (a != null) recentItems.add(a);
      }
      if (!recentItems.isEmpty()) {
        gridItems.add(RowItem.header(2));
        for (LauncherBridge.AppItem a : recentItems) gridItems.add(RowItem.ofApp(a));
      }
      // 3) 全部应用；全量列表未加载完前（appsLoaded=false）只先展示上方分区，不提前显示半截全部应用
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
    startLauncherSession(false);
  }

  private void startLauncherSession(boolean sdkChecked) {
    if (listOnlyMode) { dismissSplashCover(); return; } // 列表兜底模式不预建虚拟屏
    if (connectingSession || streamConnected || device == null) return;
    Integer cachedSdk = LauncherBridge.getCachedRemoteSdk(device);
    if (cachedSdk == null && !sdkChecked) {
      // SDK 缓存未命中时先查一次再决定是否建虚拟屏，避免 Android 9 首点桌面投屏误入虚拟屏卡死
      LauncherBridge.queryRemoteSdk(device, sdk -> {
        if (closedActivity() || listOnlyMode) return;
        if (sdk > 0 && sdk < MIN_EXTEND_SDK) {
          listOnlyMode = true;
          connectingSession = false;
          dismissSplashCover();
          return;
        }
        startLauncherSession(true);
      });
      return;
    }
    if (cachedSdk != null && cachedSdk > 0 && cachedSdk < MIN_EXTEND_SDK) {
      // 低版本不支持扩展屏：不预建虚拟屏，应用列表照常通过 ADB 浏览，点图标时直接弹不支持提示
      listOnlyMode = true;
      connectingSession = false;
      dismissSplashCover();
      return;
    }
    final String originUuid = device.getOriginUuid();
    // 从小窗/最小化恢复时：同一块虚拟屏会话仍在后台存活，直接复用不新建虚拟屏；
    // 首页设备卡「桌面投屏」按钮强制新建时跳过复用，始终创建新会话
    boolean skipReuse = forceNewSession || takeoverVdDisplayId > 0;
    String existingSu = null;
    if (!skipReuse) {
      if (reuseVdDisplayId > 0) {
        existingSu = Client.findLauncherSessionUuidForDisplay(originUuid, reuseVdDisplayId);
        if (existingSu == null) existingSu = Client.findLauncherSessionUuid(originUuid);
      } else {
        existingSu = Client.findLauncherSessionUuid(originUuid);
      }
    }
    if (existingSu != null && Client.getDevice(existingSu) != null && Client.getClientController(existingSu) != null) {
      sessionUuid = existingSu;
      streamConnected = true;
      clientController = Client.getClientController(sessionUuid);
      currentAppPkg = clientController.launcherCurrentPkg;
      clientController.viewMode = 3;
      clientController.setLauncherFullView(this);
      bindVideoSizeListener();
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
    d.takeoverVdDisplayId = takeoverVdDisplayId; // >0：直接接管已有扩展屏，保持原尺寸/PPI 且不重建屏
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
          bindVideoSizeListener();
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
        switchSessionAppWhenReady(toOpen, true);
      } else if (uiState == S_APP && currentAppPkg != null && !currentAppPkg.isEmpty() && streamConnected) {
        switchSessionAppWhenReady(currentAppPkg, false);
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
  private int switchCoverSeq = 0;
  private boolean switchCoverRemoteDone = false;
  private long switchCoverShownAtMs = 0L;
  private long switchCoverRemoteDoneAtMs = 0L;
  private long switchCoverDoneBaseFrameAt = 0L;
  private long switchCoverTimeoutMs = 6000L;
  private long switchCoverAnimMs = 1200L;

  // 多任务切换时间（毫秒）：控制过渡封面遮挡时长与本地放大动画时长，数值越大动画越慢
  private long switchAnimMs() {
    int ms = device != null ? device.taskSwitchAnimMs : 1200;
    if (ms < 100) ms = 100;
    if (ms > 10000) ms = 10000;
    return ms;
  }

  private final Runnable switchCoverPollTask = new Runnable() {
    @Override public void run() {
      if (b == null || closedActivity() || b.switchCover.getVisibility() != View.VISIBLE) return;
      long now = System.currentTimeMillis();
      long elapsed = now - switchCoverShownAtMs;
      boolean newFrameRendered = clientController == null
        || clientController.getLastRenderedFrameAtMs() > switchCoverDoneBaseFrameAt;
      boolean ready = switchCoverRemoteDone && elapsed >= switchCoverAnimMs
        && (newFrameRendered || now - switchCoverRemoteDoneAtMs >= 800L);
      if (ready || elapsed >= switchCoverTimeoutMs) {
        revealSwitchCover();
      } else {
        mainHandler.postDelayed(this, 40L);
      }
    }
  };

  private void switchSessionAppWhenReady(String pkg, boolean coldStart) {
    if (b == null) return;
    String name = pkg;
    LauncherBridge.AppItem item = appByPkg.get(pkg);
    if (item != null && item.name != null) name = item.name;
    else {
      synchronized (recentCards) {
        for (RecentCard c : recentCards) if (pkg.equals(c.pkg) && c.name != null) { name = c.name; break; }
      }
    }
    showSwitchCoverFor(pkg, name, coldStart, pkg);
    showAppLayerForSwitch();
    runSwitchCoverWatch(sessionUuid, pkg, -1);
  }

  private void switchSessionTaskWhenReady(RecentCard card) {
    if (b == null) return;
    String name = card.name != null ? card.name : card.pkg;
    String coverName = card.taskLabel != null && !card.taskLabel.isEmpty() ? card.taskLabel : name;
    showSwitchCoverFor(card.pkg, coverName, false, card.snapKey());
    showAppLayerForSwitch();
    runSwitchCoverWatch(sessionUuid, card.pkg, card.taskId);
  }

  private void runSwitchCoverWatch(String su, String pkg, int taskId) {
    final int seq = switchCoverSeq;
    MyInterface.MyFunctionBoolean cb = ok -> {
      if (b == null || closedActivity() || seq != switchCoverSeq) return;
      switchCoverRemoteDone = true;
      switchCoverRemoteDoneAtMs = System.currentTimeMillis();
      // 以「远端已确认切到目标应用」时刻的解码帧为基准，等待其后出现的新帧再揭开，避免旧应用仍在渲染的帧误触发
      switchCoverDoneBaseFrameAt = clientController != null ? clientController.getLastRenderedFrameAtMs() : 0L;
      mainHandler.removeCallbacks(switchCoverPollTask);
      mainHandler.post(switchCoverPollTask);
    };
    if (taskId > 0) Client.switchTaskWhenReady(su, taskId, pkg, 12000L, cb);
    else Client.switchAppWhenReady(su, pkg, 12000L, null, cb);
  }

  // 切换封面外层全程 alpha=1 不透明盖住扩展屏（SurfaceView 不受普通 View alpha 混合保护，封面半透明会透出旧画面），
  // 放大动画只作用在内层内容容器上，缩放边缘露出的是纯色底而非旧应用画面。
  private void showSwitchCoverFor(String pkg, String name, boolean coldStart, String snapKey) {
    mainHandler.removeCallbacks(hideSplashTask);
    mainHandler.removeCallbacks(switchCoverPollTask);
    switchCoverSeq++;
    switchCoverRemoteDone = false;
    switchCoverRemoteDoneAtMs = 0L;
    switchCoverDoneBaseFrameAt = 0L;
    switchCoverShownAtMs = System.currentTimeMillis();
    switchCoverAnimMs = switchAnimMs();
    switchCoverTimeoutMs = Math.max(coldStart ? 10000L : 6000L, switchCoverAnimMs + 1500L);

    b.splashCover.animate().cancel();
    b.splashCover.setVisibility(View.GONE);

    Bitmap snap = snapshots.get(snapKey);
    if (snap != null && !snap.isRecycled()) {
      b.switchCoverImg.setImageBitmap(snap);
      b.switchCoverImg.setVisibility(View.VISIBLE);
      b.switchCoverFallback.setVisibility(View.GONE);
    } else {
      b.switchCoverImg.setImageDrawable(null);
      b.switchCoverImg.setVisibility(View.GONE);
      b.switchCoverFallback.setVisibility(View.VISIBLE);
      b.switchCoverName.setText(name != null ? name : pkg);
      bindIcon(b.switchCoverIcon, b.switchCoverLetter, b.switchCoverIconBg, pkg, name);
    }

    b.switchCover.animate().cancel();
    b.switchCoverContent.animate().cancel();
    b.switchCover.setAlpha(1f);
    b.switchCover.setVisibility(View.VISIBLE);
    b.switchCover.bringToFront();
    b.switchCoverContent.setScaleX(0.82f);
    b.switchCoverContent.setScaleY(0.82f);
    b.switchCoverContent.animate().scaleX(1f).scaleY(1f).setDuration(switchCoverAnimMs)
      .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
    top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher",
      "switch cover shown pkg=" + pkg + " snap=" + (snap != null) + " cold=" + coldStart + " anim=" + switchCoverAnimMs + "ms");
    mainHandler.postDelayed(switchCoverPollTask, 60L);
  }

  private void showAppLayerForSwitch() {
    if (b == null) return;
    uiState = S_APP;
    syncStatusTimer();
    if (clientController != null) clientController.launcherUiState = S_APP;
    mainHandler.removeCallbacks(desktopResetTask);
    b.appLayer.animate().cancel();
    b.appLayer.setVisibility(View.VISIBLE);
    b.appLayer.setAlpha(1f);
    b.appLayer.setScaleX(1f);
    b.appLayer.setScaleY(1f);
    b.appLayer.bringToFront();
    b.recentsLayer.animate().cancel();
    b.recentsLayer.setVisibility(View.GONE);
    b.desktopLayer.animate().cancel();
    b.desktopLayer.setVisibility(View.GONE);
    b.desktopLayer.setAlpha(1f);
    b.desktopLayer.setScaleX(1f);
    b.desktopLayer.setScaleY(1f);
  }

  private void revealSwitchCover() {
    mainHandler.removeCallbacks(switchCoverPollTask);
    if (b == null) return;
    top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher",
      "switch cover reveal remoteDone=" + switchCoverRemoteDone + " elapsed=" + (System.currentTimeMillis() - switchCoverShownAtMs) + "ms");
    b.switchCover.animate().cancel();
    b.switchCoverContent.animate().cancel();
    b.switchCoverContent.setScaleX(1f);
    b.switchCoverContent.setScaleY(1f);
    b.switchCover.animate().alpha(0f).setDuration(160L).withEndAction(() -> {
      if (b != null) {
        b.switchCover.setVisibility(View.GONE);
        b.switchCoverImg.setImageDrawable(null);
        b.switchCover.setAlpha(1f);
      }
    }).start();
  }

  private void dismissSwitchCoverNow() {
    switchCoverSeq++;
    mainHandler.removeCallbacks(switchCoverPollTask);
    if (b == null) return;
    b.switchCover.animate().cancel();
    b.switchCoverContent.animate().cancel();
    b.switchCover.setVisibility(View.GONE);
    b.switchCover.setAlpha(1f);
    b.switchCoverContent.setScaleX(1f);
    b.switchCoverContent.setScaleY(1f);
    b.switchCoverImg.setImageDrawable(null);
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
    lastForegroundTaskId = -1;
    if (clientController != null) clientController.launcherCurrentPkg = pkg;
    bumpRecentCard(pkg, name);

    boolean sessionAlive = sessionUuid != null && Client.getDevice(sessionUuid) != null;
    if (streamConnected && sessionAlive) {
      // switchSessionAppWhenReady 内部先用预览图/图标封面盖住扩展屏并播放本地放大动画，切换确认后再揭开
      switchSessionAppWhenReady(pkg, !warmResume);
    } else {
      if (!warmResume || !streamConnected || !sessionAlive) showSplashFor(pkg, name);
      pendingOpenPkg = pkg;
      if (!connectingSession) {
        streamConnected = false;
        sessionUuid = null;
        startLauncherSession();
      }
      showAppLayer(true);
    }
  }

  private void switchToTaskFromRecents(RecentCard card) {
    if (device != null) AppStore.addRecent(device.getOriginUuid(), card.pkg, card.name);
    currentAppPkg = card.pkg;
    lastForegroundTaskId = card.taskId;
    if (clientController != null) clientController.launcherCurrentPkg = card.pkg;
    LauncherRecentStore.bumpTask(recentCards, card);
    if (recentAdapter != null) recentAdapter.notifyDataSetChanged();
    if (streamConnected && sessionUuid != null && Client.getDevice(sessionUuid) != null) {
      if (card.taskId > 0) switchSessionTaskWhenReady(card);
      else switchSessionAppWhenReady(card.pkg, false);
    } else {
      pendingOpenPkg = card.pkg;
      showSplashFor(card.pkg, card.name);
      showAppLayer(true);
      startLauncherSession();
    }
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
    dismissSwitchCoverNow();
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

    screenStatusIcon = new android.widget.ImageView(this);
    screenStatusIcon.setImageResource(R.drawable.ui_ic_sun);
    screenStatusIcon.setImageTintList(subTint);
    screenStatusIcon.setPadding(UiTheme.dp(this, 6f), UiTheme.dp(this, 6f), UiTheme.dp(this, 6f), UiTheme.dp(this, 6f));
    screenStatusIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    screenStatusIcon.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    screenStatusIcon.setOnClickListener(v -> showDeviceInfoDialog());
    b.deviceStatusBar.setGravity(Gravity.CENTER_VERTICAL);
    b.deviceStatusBar.addView(screenStatusIcon, new LinearLayout.LayoutParams(UiTheme.dp(this, 36f), UiTheme.dp(this, 36f)));

    // 电池放在固定紧凑槽位内居中：两侧图标离电池更近且左右对称；功率文字撑宽电池时不推挤邻位也不裁切
    android.widget.FrameLayout batSlot = new android.widget.FrameLayout(this);
    batSlot.setClipChildren(false);
    batSlot.setClipToPadding(false);
    batteryStatusIcon = new top.saymzx.easycontrol.app.client.view.BatteryNumView(this);
    batteryStatusIcon.setOnClickListener(v -> showDeviceInfoDialog());
    batSlot.addView(batteryStatusIcon, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 30f), Gravity.CENTER));
    b.deviceStatusBar.addView(batSlot, new LinearLayout.LayoutParams(UiTheme.dp(this, 50f), UiTheme.dp(this, 36f)));

    if (device != null) applyDeviceStatus(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device.getOriginUuid()));
  }

  private top.saymzx.easycontrol.app.client.tools.ScreenOffControlManager standaloneScreenOff;

  private void applyDeviceStatus(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.Status s) {
    if (b == null || batteryStatusIcon == null || screenStatusIcon == null || s == null) return;
    // s.awake 已综合 SurfaceFlinger 面板 powerMode 与框架唤醒态，熄背光/休眠后均准确，可直接同步菜单背光文案
    menuLightOn = s.awake;
    if (launcherPanel != null) launcherPanel.setLightState(menuLightOn, this);
    batteryStatusIcon.setState(s.batteryPct, s.charging || s.fullOnPlug, s.batteryPowerW);
    batteryStatusIcon.setContentDescription(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.batteryLabel(this, s));
    screenStatusIcon.setImageResource(s.awake ? R.drawable.ui_ic_sun : R.drawable.ui_ic_moon);
    screenStatusIcon.setContentDescription(getString(s.awake ? R.string.ui_dev_st_awake : R.string.ui_dev_st_asleep));
    if (recentsCpuView != null) {
      if (s.cpuUsagePct >= 0) {
        recentsCpuView.setText(getString(R.string.ui_dev_st_cpu_fmt, s.cpuUsagePct));
        recentsCpuView.setContentDescription(getString(R.string.ui_dev_st_cpu_desc_fmt, s.cpuUsagePct));
        recentsCpuView.setVisibility(View.VISIBLE);
      } else {
        recentsCpuView.setVisibility(View.GONE);
      }
    }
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

  // ===== 目标设备完整信息弹窗：由 LauncherDeviceInfoDialog 自包含管理 UI 与生命周期 =====
  private LauncherDeviceInfoDialog deviceInfoDialog;

  private void showDeviceInfoDialog() {
    if (closedActivity()) return;
    if (deviceInfoDialog == null) deviceInfoDialog = new LauncherDeviceInfoDialog(this, device);
    deviceInfoDialog.show();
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
    dismissSwitchCoverNow();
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
      updateRecentCardSizes();
      updateRecentListPadding();
      positionToLastRecentCard();
      b.recentList.postDelayed(() -> { if (uiState == S_RECENTS) positionToLastRecentCard(); }, 120L);
    });
    // 内存统计：先用缓存立即显示，随后后台拉新并每 4 秒低频刷新（局部更新不重排卡片居中位置）
    mainHandler.removeCallbacks(memRefreshTask);
    refreshRecentsMem();
    mainHandler.postDelayed(memRefreshTask, 4000L);
  }

  private void closeRecents(boolean animate) {
    mainHandler.removeCallbacks(memRefreshTask);
    if (b == null || uiState != S_RECENTS) return;
    cancelRecentCenterAnimator();
    recentTouchActive = false;
    recentBlankTapActive = false;
    recentHorizontalSwiping = false;
    recentReleaseSnapped = false;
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
        if (store != null) {
          snapshots.put(pkg, store);
          String sk = bestCardSnapKeyForPkg(pkg);
          if (sk != null) snapshots.put(sk, store);
        }
        runOnUiThread(() -> { if (onDone != null) onDone.run(); });
      }, mainHandler);
    } catch (Throwable ignored) {
      if (onDone != null) onDone.run();
    }
  }

  private String bestCardSnapKeyForPkg(String pkg) {
    RecentCard best = null;
    synchronized (recentCards) {
      for (RecentCard c : recentCards) {
        if (!pkg.equals(c.pkg)) continue;
        if (lastForegroundTaskId > 0 && c.taskId == lastForegroundTaskId) { best = c; break; }
        if (best == null || c.lastOpenAt > best.lastOpenAt) best = c;
      }
    }
    return best != null ? best.snapKey() : null;
  }

  private int samePkgCount(String pkg) {
    int n = 0;
    synchronized (recentCards) { for (RecentCard c : recentCards) if (pkg.equals(c.pkg)) n++; }
    return n;
  }

  private void dismissRecentCardAt(int pos, RecentCard card) {
    if (pos < 0 || pos >= recentCards.size()) return;
    recentCards.remove(pos);
    snapshots.remove(card.snapKey());
    boolean pkgStillInList = samePkgCount(card.pkg) > 0;
    if (!pkgStillInList) snapshots.remove(card.pkg);
    recentAdapter.notifyItemRemoved(pos);
    recentAdapter.notifyItemRangeChanged(pos, recentCards.size());
    if (recentCards.isEmpty()) {
      setRecentEmptyVisible(uiState == S_RECENTS);
      b.recentList.setVisibility(View.GONE);
    } else {
      b.recentList.postDelayed(() -> centerNearestRecentCard(true), 200L);
    }
    if (card.pkg.equals(currentAppPkg) && (card.taskId <= 0 || card.taskId == lastForegroundTaskId || !pkgStillInList)) {
      beforeRecents = S_DESKTOP;
      if (card.taskId == lastForegroundTaskId) lastForegroundTaskId = -1;
    }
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
  private boolean canBarIdleDim() {
    return b != null && !closedActivity() && !menuOpen && !barDragging;
  }

  private void scheduleBarIdleDim() {
    if (b == null) return;
    barDimmer.schedule(b.launcherNavBar, b.navEdgeHandle, null, navGlass, this::canBarIdleDim);
  }

  private void touchBarKeepAwake() {
    if (b == null) return;
    barDimmer.touch(b.launcherNavBar, b.navEdgeHandle, null, navGlass, this::canBarIdleDim);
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

  /** 旋转/窗口尺寸变化后把悬浮导航条（或已收起的边缘手柄）强制限制在屏幕内，避免跑到窗口外。 */
  private void clampNavBarToScreen() {
    if (b == null) return;
    int rootW = b.rootFrame.getWidth(), rootH = b.rootFrame.getHeight();
    if (rootW <= 0 || rootH <= 0) return;
    if (b.launcherNavBar != null && b.launcherNavBar.getVisibility() == View.VISIBLE
      && !navCollapseAnimating && b.launcherNavBar.getWidth() > 0 && b.launcherNavBar.getHeight() > 0) {
      applyClampedBarTranslation(b.launcherNavBar.getTranslationX(), b.launcherNavBar.getTranslationY());
    }
    if (b.navEdgeHandle != null && b.navEdgeHandle.getVisibility() == View.VISIBLE) {
      android.view.ViewGroup.LayoutParams raw = b.navEdgeHandle.getLayoutParams();
      if (raw instanceof FrameLayout.LayoutParams) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
        int hw = lp.width > 0 ? lp.width : UiTheme.dp(this, 16f);
        int hh = lp.height > 0 ? lp.height : UiTheme.dp(this, 41f);
        int edge = UiTheme.dp(this, 2f);
        int minTop = UiTheme.dp(this, 16f);
        int maxTop = Math.max(minTop, rootH - hh - minTop);
        boolean dockLeft = b.navEdgeHandle.getRotation() == 0f;
        int left = dockLeft ? edge : Math.max(edge, rootW - hw - edge);
        int top = Math.max(minTop, Math.min(maxTop, lp.topMargin));
        if (lp.leftMargin != left || lp.topMargin != top) {
          lp.leftMargin = left;
          lp.topMargin = top;
          b.navEdgeHandle.setLayoutParams(lp);
        }
      }
    }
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

    barDimmer.cancel();
    navCollapseAnimating = true;

    // 小手柄稍后交叉淡入放大，胶囊同时向目标边缘移动、缩小并淡出
    top.saymzx.easycontrol.app.ui.NavEdgeHandleStyle.applyTheme(this, handle);
    handle.setAlpha(0f);
    handle.setScaleX(0.55f);
    handle.setScaleY(0.55f);
    handle.setVisibility(View.VISIBLE);
    handle.animate().alpha(1f).scaleX(1f).scaleY(1f)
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
        handle.setAlpha(1f);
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
    // 若收起期间发生过旋转，还原时的旧坐标/平移可能落在新屏幕外，布局完成后强制拉回屏幕内
    bar.post(this::clampNavBarToScreen);
    bar.postDelayed(this::clampNavBarToScreen, 300L);
    scheduleBarIdleDim();
  }

  private void toggleMenuPopup() {
    if (menuOpen) dismissMenuPopup();
    else showMenuPopup();
  }

  /** 菜单「旋转导航」：每次点击顺时针旋转一档（底部横 → 右侧竖 → 顶部横 → 左侧竖），共 4 个方向循环。 */
  private void rotateLauncherNavBar() {
    launcherNavBarRotationStep = (launcherNavBarRotationStep + 1) % 4;
    applyLauncherNavBarRotation();
  }

  /** 应用悬浮导航栏当前朝向：横/竖排布局、按钮顺序与停靠位置随档位变化，内部图标自身角度完全不动。 */
  private void applyLauncherNavBarRotation() {
    if (b == null || b.launcherNavBar == null) return;
    final android.widget.LinearLayout bar = b.launcherNavBar;
    final int step = launcherNavBarRotationStep;
    final boolean vertical = (step % 2) != 0;

    // 方向与对称内边距：竖排时长边 padding 放上下，短边放左右，保持胶囊比例与原横排一致
    bar.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
    bar.setGravity(vertical ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
    int padLong = UiTheme.dp(this, 7f), padShort = UiTheme.dp(this, 3f);
    bar.setPadding(vertical ? padShort : padLong, vertical ? padLong : padShort,
      vertical ? padShort : padLong, vertical ? padLong : padShort);

    // 按钮宽高交换（横排 46x38，竖排 38x46），保证竖排胶囊厚度与横排一致；不改任何子图标 rotation
    for (int i = 0; i < bar.getChildCount(); i++) {
      View child = bar.getChildAt(i);
      android.view.ViewGroup.LayoutParams lp = child.getLayoutParams();
      if (lp != null) {
        lp.width = vertical ? UiTheme.dp(this, 38f) : UiTheme.dp(this, 46f);
        lp.height = vertical ? UiTheme.dp(this, 46f) : UiTheme.dp(this, 38f);
        child.setLayoutParams(lp);
      }
    }

    // 固定规则：竖向菜单键在最上面（上→下 ⋮/□/○/△/<），横向菜单键在最右边（左→右 </△/○/□/⋮）
    View[] ordered = vertical
      ? new View[]{b.navMenu, b.navRecents, b.navHome, b.navBack, b.navHide}
      : new View[]{b.navHide, b.navBack, b.navHome, b.navRecents, b.navMenu};
    bar.removeAllViews();
    for (View v : ordered) bar.addView(v);

    // 停靠到对应边（顶部留出顶栏空间），清空旧的拖动偏移，避免旋转后跑到屏幕外
    android.widget.FrameLayout.LayoutParams lp =
      new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    int margin = UiTheme.dp(this, 14f);
    if (step == 0) {
      lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
      lp.bottomMargin = margin;
    } else if (step == 1) {
      lp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
      lp.rightMargin = margin;
    } else if (step == 2) {
      lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
      lp.topMargin = UiTheme.dp(this, 52f);
    } else {
      lp.gravity = Gravity.LEFT | Gravity.CENTER_VERTICAL;
      lp.leftMargin = margin;
    }
    bar.animate().cancel();
    bar.setLayoutParams(lp);
    bar.setTranslationX(0f);
    bar.setTranslationY(0f);
    bar.setScaleX(1f);
    bar.setScaleY(1f);
    bar.setAlpha(1f);
    bar.setVisibility(View.VISIBLE);
    if (navGlass != null) navGlass.setGlassAlpha(BAR_ALPHA_ACTIVE);
    bar.post(this::clampNavBarToScreen);
    scheduleBarIdleDim();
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
        if (clientController != null) {
          clientController.handleAction("buttonPower", null, 0);
        } else {
          top.saymzx.easycontrol.app.client.tools.ScreenOffControlManager.runShellOnce(device, "input keyevent 26");
        }
        if (screenStatusIcon != null) {
          top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.Status st =
            top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device.getOriginUuid());
          boolean next = st == null || !st.awake;
          screenStatusIcon.setImageResource(next ? R.drawable.ui_ic_sun : R.drawable.ui_ic_moon);
        }
        mainHandler.postDelayed(RemoteLauncherActivity.this::refreshDeviceStatus, 1600L);
        dismissMenuPopup();
      }
      @Override public void onToggleLight() {
        menuLightOn = !menuLightOn;
        if (clientController != null) {
          clientController.handleAction(menuLightOn ? "buttonLight" : "buttonLightOff", null, 0);
        } else {
          if (standaloneScreenOff == null) {
            standaloneScreenOff = new top.saymzx.easycontrol.app.client.tools.ScreenOffControlManager(device, menuLightOn ? "awake" : "off");
            standaloneScreenOff.start();
          } else {
            standaloneScreenOff.setPanelOff(!menuLightOn);
          }
        }
        if (launcherPanel != null) launcherPanel.setLightState(menuLightOn, RemoteLauncherActivity.this);
        if (screenStatusIcon != null) {
          screenStatusIcon.setImageResource(menuLightOn ? R.drawable.ui_ic_sun : R.drawable.ui_ic_moon);
          screenStatusIcon.setContentDescription(getString(menuLightOn ? R.string.ui_dev_st_awake : R.string.ui_dev_st_asleep));
        }
        mainHandler.postDelayed(RemoteLauncherActivity.this::refreshDeviceStatus, 1600L);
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
      @Override public void onToggleFollowRotation() { toggleFollowSystemRotation(); }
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
    MaxHeightScrollView sv = new MaxHeightScrollView(this);
    sv.setVerticalScrollBarEnabled(true);
    sv.addView(pRoot, new android.widget.ScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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
    int edge = UiTheme.dp(this, 8f), gap = UiTheme.dp(this, 10f);
    int[] rLoc = new int[2], barLoc = new int[2];
    refParent.getLocationOnScreen(rLoc);
    b.launcherNavBar.getLocationOnScreen(barLoc);
    int barL = barLoc[0] - rLoc[0], barT = barLoc[1] - rLoc[1];
    int barR = barL + b.launcherNavBar.getWidth(), barB = barT + b.launcherNavBar.getHeight();

    // 先用 UNSPECIFIED 测内容（标题栏/按钮行）真实自然宽度，再以此宽度为测量上限，防止弹性 Space 把面板撑成满屏宽
    int maxWAllowed = rootW - edge * 2;
    if (svChild instanceof ViewGroup && ((ViewGroup) svChild).getChildCount() > 0) {
      View content = ((ViewGroup) svChild).getChildAt(0);
      content.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
      int cw = content.getMeasuredWidth();
      if (cw > 0) {
        int pinnedW = Math.min(cw, maxWAllowed);
        maxWAllowed = pinnedW;
        content.getLayoutParams().width = pinnedW;
        content.setLayoutParams(content.getLayoutParams());
        svChild.getLayoutParams().width = pinnedW;
        svChild.setLayoutParams(svChild.getLayoutParams());
      }
    }
    if (svChild instanceof MaxHeightScrollView) ((MaxHeightScrollView) svChild).setMaxHeightPx(rootH - edge * 2);
    b.menuPopup.measure(
      View.MeasureSpec.makeMeasureSpec(maxWAllowed, View.MeasureSpec.AT_MOST),
      View.MeasureSpec.makeMeasureSpec(rootH - edge * 2, View.MeasureSpec.AT_MOST));
    int natW = b.menuPopup.getMeasuredWidth(), natH = b.menuPopup.getMeasuredHeight();
    if (natW <= 0 || natH <= 0) return;
    boolean verticalBar = (launcherNavBarRotationStep % 2) != 0;

    int[][] dirLp = new int[][]{
      {(int) ((barL + barR) / 2f - natW / 2f), barT - natH - gap}, // 0 上
      {(int) ((barL + barR) / 2f - natW / 2f), barB + gap},        // 1 下
      {barL - natW - gap, (int) ((barT + barB) / 2f - natH / 2f)}, // 2 左
      {barR + gap, (int) ((barT + barB) / 2f - natH / 2f)}         // 3 右
    };
    int[] capH = {
      barT - gap - edge, rootH - barB - gap - edge, rootH - edge * 2, rootH - edge * 2
    };
    int[] capW = {rootW - edge * 2, rootW - edge * 2, barL - gap - edge, rootW - barR - gap - edge};

    long bestScore = Long.MAX_VALUE;
    int bestW = natW, bestH = natH, bestL = edge, bestT = edge;
    for (int i = 0; i < 4; i++) {
      int hMax = Math.max(UiTheme.dp(this, 120f), capH[i]);
      int wMax = Math.max(UiTheme.dp(this, 120f), capW[i]);
      int mw = Math.min(natW, wMax), mh = Math.min(natH, hMax);
      long loss = (long) (natH - mh) + (long) (natW - mw) * 2L; // 被截断的高度/宽度损失，越小越完整
      long bias = verticalBar ? (i >= 2 ? 0 : 3) : (i <= 1 ? 0 : 3);
      long score = loss * 100L + bias;
      if (score < bestScore) {
        bestScore = score; bestW = mw; bestH = mh;
        bestL = Math.max(edge, Math.min(rootW - mw - edge, dirLp[i][0]));
        bestT = Math.max(edge, Math.min(rootH - mh - edge, dirLp[i][1]));
      }
    }
    if (svChild instanceof MaxHeightScrollView) ((MaxHeightScrollView) svChild).setMaxHeightPx(bestH);
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) b.menuPopup.getLayoutParams();
    lp.width = bestW;
    lp.leftMargin = bestL;
    lp.topMargin = bestT;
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
      // 在「全部应用」列表按返回：弹框确认是否退出投屏（取消则留在当前画布）
      showExitCastConfirm();
    }
  }

  /** 桌面投屏「全部应用」列表按返回：弹框确认退出投屏，确认后关闭当前投屏会话并退出。 */
  private void showExitCastConfirm() {
    if (closedActivity()) return;
    if (exitCastDialog != null && exitCastDialog.isShowing()) return;
    final top.saymzx.easycontrol.app.ui.UiBottomSheetDialog cf =
      new top.saymzx.easycontrol.app.ui.UiBottomSheetDialog(this, false)
        .setTitle(getString(R.string.ui_launcher_exit_cast_title))
        .setSubtitle(getString(R.string.ui_launcher_exit_cast_sub))
        .setCloseVisible(true);
    exitCastDialog = cf;
    cf.addButton(getString(R.string.config_conflict_cancel), top.saymzx.easycontrol.app.ui.UiBottomSheetDialog.BUTTON_SECONDARY, (Runnable) null);
    cf.addButton(getString(R.string.ui_launcher_exit_cast_confirm), top.saymzx.easycontrol.app.ui.UiBottomSheetDialog.BUTTON_DANGER, () -> {
      try { cf.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      finish();
    });
    cf.show();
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

  // 跟随系统旋转：关闭时锁定方向并忽略本机重力感应，但目标设备主动旋转时仍跟随目标画面方向；
  // 开启时恢复跟随系统/重力感应
  private void bindVideoSizeListener() {
    if (clientController == null) return;
    clientController.setVideoSizeListener(videoSizeListener);
    refreshRemoteOrientationFromVideoSize();
  }

  private void refreshRemoteOrientationFromVideoSize() {
    if (clientController == null) return;
    android.util.Pair<Integer, Integer> vs = clientController.getVideoSize();
    if (vs == null || vs.first == null || vs.second == null || vs.first <= 0 || vs.second <= 0) return;
    lastRemoteOrientation = vs.first > vs.second
      ? android.content.res.Configuration.ORIENTATION_LANDSCAPE
      : android.content.res.Configuration.ORIENTATION_PORTRAIT;
  }

  private void onRemoteVideoSizeChanged(int width, int height) {
    if (width <= 0 || height <= 0) return;
    int orient = width > height
      ? android.content.res.Configuration.ORIENTATION_LANDSCAPE
      : android.content.res.Configuration.ORIENTATION_PORTRAIT;
    if (orient == lastRemoteOrientation) return;
    lastRemoteOrientation = orient;
    if (device != null && !device.followSystemRotation && b != null && !closedActivity()) {
      // 全屏桌面投屏锁定旋转时，目标画面主动横竖屏切换，当前设备跟随切到相同方向，避免画面被拉伸
      setRequestedOrientation(orient == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
      rotationLockedBySetting = true;
    }
  }

  private void applyFollowRotationSetting(boolean unlockIfNeeded) {
    if (device == null) return;
    if (!device.followSystemRotation) {
      if (lastRemoteOrientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
      } else if (lastRemoteOrientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
      } else {
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED);
      }
      rotationLockedBySetting = true;
    } else if (unlockIfNeeded) {
      rotationLockedBySetting = false;
      setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }
  }

  private void persistFollowSystemRotation(boolean enabled) {
    try {
      Device dbDev = AppData.dbHelper.getByUUID(device.getOriginUuid());
      if (dbDev != null) {
        dbDev.followSystemRotation = enabled;
        AppData.dbHelper.update(dbDev);
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  private void toggleFollowSystemRotation() {
    if (device == null) return;
    final boolean target = !device.followSystemRotation;
    device.followSystemRotation = target;
    Device cd = clientController != null ? clientController.getDevice() : null;
    if (cd != null) cd.followSystemRotation = target;
    persistFollowSystemRotation(target);
    applyFollowRotationSetting(true);
    if (launcherPanel != null) launcherPanel.setFollowRotationState(target, this);
    Toast.makeText(this, target ? R.string.toast_follow_rotation_on : R.string.toast_follow_rotation_off,
      Toast.LENGTH_SHORT).show();
  }

  @Override
  public void onWindowFocusChanged(boolean hasFocus) {
    super.onWindowFocusChanged(hasFocus);
    if (hasFocus) ViewTools.setFullScreen(this);
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (clientController != null) bindVideoSizeListener();
    applyFollowRotationSetting(false);
    ViewTools.setFullScreen(this);
    if (b != null) {
      clampNavBarToScreen();
      b.rootFrame.post(this::clampNavBarToScreen);
    }
    activityResumed = true;
    setupLauncherPerfHud();
    if (statusLoopStarted) syncStatusTimer();
    else {
      mainHandler.removeCallbacks(statusFallbackTask);
      mainHandler.postDelayed(statusFallbackTask, 3000L);
    }
    if (b != null) { rebuildFilteredApps(); touchBarKeepAwake(); }
    mainHandler.removeCallbacks(memRefreshTask);
    if (uiState == S_RECENTS) mainHandler.postDelayed(memRefreshTask, 400L);
    try { ScreenOnManager.start(this, ScreenOnManager.MODE_FULL); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  @Override
  protected void onPause() {
    activityResumed = false;
    mainHandler.removeCallbacks(deviceStatusTask);
    barDimmer.cancel();
    mainHandler.removeCallbacks(memRefreshTask);
    try { ScreenOnManager.release(this); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
    dismissSwitchCoverNow();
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
    if (standaloneScreenOff != null) { try { standaloneScreenOff.stop(); } catch (Exception ignored) { } standaloneScreenOff = null; }
    if (clientController != null) clientController.setVideoSizeListener(null);
    dismissSwitchCoverNow();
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
    if (deviceInfoDialog != null) { try { deviceInfoDialog.dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } deviceInfoDialog = null; }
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
        } else if (ri.headerCode == 2) {
          title.setText(R.string.ui_launcher_recent_header);
          title.setTextColor(UiTheme.textSecondary(RemoteLauncherActivity.this));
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

  // 预览框统一左右等宽内缩 + 底部等距内缩 + 圆角裁切 + CENTER_CROP 填满当前方向预览框（旧方向截图也不留白）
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
    row.cardSnapshot.setScaleType(ImageView.ScaleType.CENTER_CROP);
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
      String sub = card.subtitleText(samePkgCount(card.pkg));
      if (sub.isEmpty()) holder.row.cardSubtitle.setVisibility(View.GONE);
      else {
        holder.row.cardSubtitle.setText(sub);
        holder.row.cardSubtitle.setTextSize(10.5f);
        holder.row.cardSubtitle.setBackground(UiTheme.round(UiTheme.surface(holder.row.getRoot().getContext()), UiTheme.dp(RemoteLauncherActivity.this, 9f)));
        holder.row.cardSubtitle.setVisibility(View.VISIBLE);
      }
      top.saymzx.easycontrol.app.helper.LauncherMemStats.bindBadge(holder.row.cardMemText, device.getOriginUuid(), card.pkg, false);
      bindTinyCardIcon(holder.row.cardIcon, holder.row.cardIconLetter, holder.row.cardIconBg, card.pkg, card.name);
      Bitmap snap = snapshots.get(card.snapKey());
      if (snap == null && card.taskId <= 0) snap = snapshots.get(card.pkg);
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
