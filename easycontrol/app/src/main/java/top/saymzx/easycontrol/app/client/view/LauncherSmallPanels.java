package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.animation.OvershootInterpolator;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.client.view.LauncherRecentStore.RecentCard;
import top.saymzx.easycontrol.app.databinding.ItemLauncherRecentBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppStore;
import top.saymzx.easycontrol.app.helper.LauncherBridge;
import top.saymzx.easycontrol.app.helper.RemoteAppAdmin;
import top.saymzx.easycontrol.app.ui.AppLetterIcon;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 远端启动器切到原生 SmallView 后，底部三键对应的主页/多任务面板。
 * 直接盖在小窗视频区上方（与全屏桌面层盖住视频方式一致），多任务共享全屏同一份 recentCards/snapshots
 * 并使用同一张卡片 XML，样式与全屏一致。窗口外壳（标题栏/缩放/最小化/菜单）全部由原生 SmallView 提供。
 */
public class LauncherSmallPanels {
  public static final int S_DESKTOP = 0, S_APP = 1, S_RECENTS = 2;

  private final Device device;
  private ClientController cc;
  private boolean sessionUnavailable = false;
  private boolean sessionFailVersionTooLow = false;
  public Runnable onRequestClose;
  private final FrameLayout host;
  private final android.content.Context ctx;
  private final int panelBg, textMain, textSub;

  private final LinearLayout homeRoot;
  private final LinearLayout homeHeaderRow;
  private final LinearLayout homeSearchBar;
  private final LinearLayout homeStatusBar;
  private final ImageView homeSearchBtn;
  private final ImageView homeSearchBack, homeSearchClear;
  private final EditText searchInput;
  private final RecyclerView appGrid;
  private final AppGridAdapter appAdapter;
  private final List<LauncherBridge.AppItem> allApps = new ArrayList<>();
  private final List<GridRow> shownRows = new ArrayList<>();
  private final Map<String, Bitmap> iconMap = new HashMap<>();
  private boolean appsLoaded = false;

  private final List<RecentCard> recentCards;
  private int lastForegroundTaskId = -1;
  private final Map<String, Bitmap> snapshots;
  private final LinearLayout recentsRoot;
  private final RecyclerView recList;
  private final TextView memSummaryTv;
  private top.saymzx.easycontrol.app.client.view.MemUsageBarView memUsageBar;
  private boolean memSummaryCompact = true;
  private top.saymzx.easycontrol.app.helper.LauncherMemStats.Snapshot lastMemSnap = null;
  private final Runnable memLoopTask = new Runnable() {
    @Override public void run() {
      if (recentsRoot == null || recentsRoot.getVisibility() != View.VISIBLE) return;
      refreshSmallMem();
      uiHandler.postDelayed(this, 4000L);
    }
  };
  private final RecentsAdapter recAdapter;
  private final LinearLayout recEmpty;
  private final android.os.Handler uiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
  private int lastNonRecentsState = S_APP;
  private boolean configCallbacksRegistered = false;
  private final android.content.ComponentCallbacks displayConfigCallbacks = new android.content.ComponentCallbacks() {
    @Override public void onConfigurationChanged(android.content.res.Configuration newConfig) {
      uiHandler.post(() -> {
        if (homeRoot.getParent() != host && recentsRoot.getParent() != host) return;
        syncOverlaySize();
      });
    }
    @Override public void onLowMemory() {}
  };

  private ImageView makeHeaderIcon(int iconRes, int descRes, View.OnClickListener click) {
    ImageView iv = new ImageView(ctx);
    iv.setImageResource(iconRes);
    iv.setColorFilter(UiTheme.primaryText(ctx));
    iv.setPadding(dp(9), dp(9), dp(9), dp(9));
    iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    iv.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
    iv.setContentDescription(ctx.getString(descRes));
    iv.setOnClickListener(click);
    return iv;
  }

  // 顶部状态图标：亮屏太阳/熄屏月牙（36dp 等宽槽）+ 居中电池槽（固定 68dp 槽位居中，功率文字变化时两侧间距不变）
  private top.saymzx.easycontrol.app.client.view.BatteryNumView smallBatIcon;
  private ImageView smallScreenIcon;

  private void applySmallDeviceStatus() {
    if (homeStatusBar == null) return;
    if (smallScreenIcon == null) {
      homeStatusBar.removeAllViews();
      smallScreenIcon = new ImageView(ctx);
      smallScreenIcon.setColorFilter(UiTheme.textSecondary(ctx));
      smallScreenIcon.setPadding(dp(6), dp(6), dp(6), dp(6));
      smallScreenIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
      homeStatusBar.addView(smallScreenIcon, new LinearLayout.LayoutParams(dp(36), dp(36)));

      android.widget.FrameLayout batSlot = new android.widget.FrameLayout(ctx);
      batSlot.setClipChildren(false);
      batSlot.setClipToPadding(false);
      smallBatIcon = new top.saymzx.easycontrol.app.client.view.BatteryNumView(ctx);
      android.widget.FrameLayout.LayoutParams bLp = new android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(30), Gravity.CENTER);
      batSlot.addView(smallBatIcon, bLp);
      homeStatusBar.addView(batSlot, new LinearLayout.LayoutParams(dp(50), dp(36)));
    }
    top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.Status st =
      top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device.getOriginUuid());
    if (st == null) {
      smallBatIcon.setState(-1, false, -1f);
      smallScreenIcon.setImageResource(R.drawable.ui_ic_sun);
      return;
    }
    smallBatIcon.setState(st.batteryPct, st.charging || st.fullOnPlug, st.batteryPowerW);
    smallBatIcon.setContentDescription(top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.batteryLabel(ctx, st));
    smallScreenIcon.setImageResource(st.awake ? R.drawable.ui_ic_sun : R.drawable.ui_ic_moon);
    smallScreenIcon.setContentDescription(ctx.getString(st.awake ? R.string.ui_dev_st_awake : R.string.ui_dev_st_asleep));
  }

  // 菜单切换电源/背光后：乐观立即刷新顶部太阳/月亮图标，待面板切换稳定后再拉一次真值校准
  public void onScreenControlToggled(Boolean optimisticOn) {
    if (smallScreenIcon != null && optimisticOn != null) {
      smallScreenIcon.setImageResource(optimisticOn ? R.drawable.ui_ic_sun : R.drawable.ui_ic_moon);
      smallScreenIcon.setContentDescription(ctx.getString(optimisticOn ? R.string.ui_dev_st_awake : R.string.ui_dev_st_asleep));
    }
    uiHandler.removeCallbacks(confirmScreenStatusTask);
    uiHandler.postDelayed(confirmScreenStatusTask, 1600L);
  }

  private final Runnable confirmScreenStatusTask = new Runnable() {
    @Override public void run() {
      top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.fetch(device,
        cc != null ? cc.getSessionAdb() : null, s -> { applySmallDeviceStatus(); });
    }
  };

  private final Runnable smallStatusLoopTask = new Runnable() {
    @Override public void run() {
      if (homeRoot == null || homeRoot.getVisibility() != View.VISIBLE || homeRoot.getParent() != host) return;
      top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.fetch(device,
        cc != null ? cc.getSessionAdb() : null, s -> { applySmallDeviceStatus(); });
      uiHandler.postDelayed(this, 5000L);
    }
  };

  private void startSmallStatusLoop() {
    stopSmallStatusLoop();
    applySmallDeviceStatus();
    smallStatusLoopTask.run();
  }

  private void stopSmallStatusLoop() {
    uiHandler.removeCallbacks(smallStatusLoopTask);
    uiHandler.removeCallbacks(confirmScreenStatusTask);
  }

  private void syncSmallSearchBarSizeToHeader() {
    if (homeHeaderRow == null || homeSearchBar == null) return;
    int hw = homeHeaderRow.getWidth();
    int hh = homeHeaderRow.getHeight();
    ViewGroup.LayoutParams lp = homeSearchBar.getLayoutParams();
    if (lp instanceof FrameLayout.LayoutParams) {
      FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
      if (hw > 0) flp.width = hw;
      if (hh > 0) flp.height = hh;
      homeSearchBar.setLayoutParams(flp);
    }
  }

  private void setSmallSearchExpanded(boolean expand) {
    if (homeHeaderRow == null || homeSearchBar == null) return;
    if (expand) {
      syncSmallSearchBarSizeToHeader();
      homeSearchBar.post(this::syncSmallSearchBarSizeToHeader);
    }
    homeHeaderRow.setVisibility(expand ? View.GONE : View.VISIBLE);
    homeSearchBar.setVisibility(expand ? View.VISIBLE : View.GONE);
    android.view.inputmethod.InputMethodManager imm =
      (android.view.inputmethod.InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
    if (expand) {
      searchInput.requestFocus();
      if (imm != null) imm.showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    } else {
      searchInput.setText("");
      searchInput.clearFocus();
      if (imm != null) imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
    }
  }

  public LauncherSmallPanels(Device device, ClientController cc, FrameLayout host) {
    this.device = device;
    this.cc = cc;
    this.host = host;
    this.ctx = UiTheme.wrapContext(AppData.applicationContext);
    this.panelBg = UiTheme.color(ctx, R.color.ui_bg);
    this.textMain = UiTheme.text(ctx);
    this.textSub = UiTheme.textSecondary(ctx);
    this.recentCards = LauncherRecentStore.cards(device.getOriginUuid());
    this.snapshots = LauncherRecentStore.snaps(device.getOriginUuid());

    // ===== 主页层 =====
    homeRoot = new LinearLayout(ctx);
    homeRoot.setOrientation(LinearLayout.VERTICAL);
    homeRoot.setBackgroundColor(panelBg);
    homeRoot.setClickable(true);
    homeRoot.setFocusable(true);
    homeRoot.setFocusableInTouchMode(true);
    homeRoot.setElevation(UiTheme.dp(ctx, 4f));

    // 顶部不再占满一整行：去掉标题文字，只把状态与功能图标聚拢成居中悬浮的半透明毛玻璃小胶囊，
    // 直接叠在应用列表上方，横屏/竖屏都不额外挤占列表高度。
    homeHeaderRow = new LinearLayout(ctx);
    homeHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
    homeHeaderRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.CENTER_HORIZONTAL);
    homeHeaderRow.setPadding(dp(8), dp(2), dp(8), dp(2));
    top.saymzx.easycontrol.app.ui.FrostedGlassDrawable headerGlass =
      new top.saymzx.easycontrol.app.ui.FrostedGlassDrawable(ctx, dp(20));
    headerGlass.setDark(UiTheme.isAppNight(ctx));
    headerGlass.setCornerRadius(dp(20));
    headerGlass.setGlassAlpha(0.34f);
    homeHeaderRow.setBackground(headerGlass);

    // 顺序：亮屏/息屏图标（左）+ 电池（中）+ 搜索（右），不显示刷新按钮
    homeStatusBar = new LinearLayout(ctx);
    homeStatusBar.setOrientation(LinearLayout.HORIZONTAL);
    homeStatusBar.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    homeHeaderRow.addView(homeStatusBar, sbLp);
    applySmallDeviceStatus();

    homeSearchBtn = makeHeaderIcon(R.drawable.ui_ic_search, R.string.ui_launcher_search_hint, v -> setSmallSearchExpanded(true));
    homeSearchBtn.setColorFilter(UiTheme.textSecondary(ctx));
    homeSearchBtn.setPadding(dp(6), dp(6), dp(6), dp(6));
    homeHeaderRow.addView(homeSearchBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

    // 搜索栏（默认隐藏）：与顶部胶囊同宽同位悬浮，不再全宽铺开
    homeSearchBar = new LinearLayout(ctx);
    homeSearchBar.setOrientation(LinearLayout.HORIZONTAL);
    homeSearchBar.setGravity(Gravity.CENTER_VERTICAL);
    homeSearchBar.setPadding(dp(4), 0, dp(4), 0);
    homeSearchBar.setBackground(UiTheme.roundStroke(UiTheme.surface(ctx), dp(20), UiTheme.divider(ctx), 2));
    homeSearchBar.setVisibility(View.GONE);

    homeSearchBack = makeHeaderIcon(R.drawable.ui_ic_back, R.string.ui_panel_back, v -> setSmallSearchExpanded(false));
    homeSearchBar.addView(homeSearchBack, new LinearLayout.LayoutParams(dp(32), dp(32)));

    searchInput = new EditText(ctx);
    searchInput.setHint("搜索远端应用");
    searchInput.setHintTextColor(textSub);
    searchInput.setTextColor(textMain);
    searchInput.setTextSize(12.5f);
    searchInput.setSingleLine(true);
    searchInput.setBackground(null);
    LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
    inputLp.leftMargin = dp(6);
    homeSearchBar.addView(searchInput, inputLp);
    searchInput.clearFocus();
    searchInput.addTextChangedListener(new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      @Override public void afterTextChanged(Editable s) {}
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
        homeSearchClear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
        rebuildShownApps();
      }
    });
    homeSearchClear = makeHeaderIcon(R.drawable.ui_ic_close, R.string.ui_console_search_clear, v -> searchInput.setText(""));
    homeSearchClear.setVisibility(View.GONE);
    homeSearchBar.addView(homeSearchClear, new LinearLayout.LayoutParams(dp(32), dp(32)));

    appGrid = new RecyclerView(ctx);
    GridLayoutManager glm = new GridLayoutManager(ctx, 4);
    glm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
      @Override public int getSpanSize(int position) {
        if (position < 0 || position >= shownRows.size()) return 1;
        return shownRows.get(position).isHeader() ? 4 : 1;
      }
    });
    appGrid.setLayoutManager(glm);
    appGrid.setOverScrollMode(View.OVER_SCROLL_NEVER);
    appAdapter = new AppGridAdapter();
    appGrid.setAdapter(appAdapter);
    OverscrollBounce.attach(appGrid, true);
    // 列表铺满剩余空间，顶部留出悬浮图标胶囊的位置（clipToPadding=false 让滚动内容能透到胶囊下方）
    appGrid.setPadding(dp(4), dp(74), dp(4), dp(52));
    appGrid.setClipToPadding(false);
    android.widget.FrameLayout gridWrap = new android.widget.FrameLayout(ctx);
    homeRoot.addView(gridWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    gridWrap.addView(appGrid, new android.widget.FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    FrameLayout.LayoutParams hhLp = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
      Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    hhLp.topMargin = dp(26); // 避开顶部 bar_line 拖动横杠
    gridWrap.addView(homeHeaderRow, hhLp);
    FrameLayout.LayoutParams hsLp = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
      Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    hsLp.topMargin = dp(26);
    gridWrap.addView(homeSearchBar, hsLp);

    // ===== 多任务层 =====
    recentsRoot = new LinearLayout(ctx);
    recentsRoot.setOrientation(LinearLayout.VERTICAL);
    recentsRoot.setBackgroundColor(panelBg);
    recentsRoot.setClickable(true);
    recentsRoot.setElevation(UiTheme.dp(ctx, 4f));
    recentsRoot.setClipChildren(false);

    LinearLayout recHeader = new LinearLayout(ctx);
    recHeader.setOrientation(LinearLayout.HORIZONTAL);
    recHeader.setGravity(Gravity.CENTER_VERTICAL);
    recHeader.setPadding(dp(10), dp(5), dp(8), dp(2));
    TextView recTitle = new TextView(ctx);
    recTitle.setText("最近任务");
    recTitle.setTextColor(textMain);
    recTitle.setTextSize(12.5f);
    recTitle.setTypeface(Typeface.DEFAULT_BOLD);
    recHeader.addView(recTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    TextView clearBtn = new TextView(ctx);
    clearBtn.setText(R.string.ui_launcher_clear_all);
    clearBtn.setTextSize(11f);
    clearBtn.setTextColor(UiTheme.primaryText(ctx));
    clearBtn.setGravity(Gravity.CENTER);
    clearBtn.setSingleLine(true);
    clearBtn.setMinHeight(0);
    clearBtn.setMinWidth(0);
    clearBtn.setPadding(dp(9), 0, dp(9), 0);
    clearBtn.setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(ctx), dp(8), UiTheme.primaryBorder(ctx),
      UiTheme.strokePx(ctx, 1f), UiTheme.color(ctx, R.color.ui_ripple)));
    clearBtn.setOnClickListener(v -> clearAllTasks());
    LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
    recHeader.addView(clearBtn, cbLp);
    recentsRoot.addView(recHeader, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    LinearLayout memBar = new LinearLayout(ctx);
    memBar.setOrientation(LinearLayout.HORIZONTAL);
    memBar.setGravity(Gravity.CENTER_VERTICAL);
    memBar.setPadding(dp(10), 0, dp(8), 0);
    memSummaryTv = new TextView(ctx);
    memSummaryTv.setTextSize(9.5f);
    memSummaryTv.setGravity(Gravity.CENTER_VERTICAL);
    memSummaryTv.setSingleLine(true);
    memSummaryTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
    memSummaryTv.setTextColor(textSub);
    memBar.addView(memSummaryTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
    memUsageBar = new top.saymzx.easycontrol.app.client.view.MemUsageBarView(ctx);
    LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(0, dp(6), 1f);
    mbLp.leftMargin = dp(10);
    memBar.addView(memUsageBar, mbLp);
    memBar.setOnClickListener(v -> { memSummaryCompact = !memSummaryCompact; renderSmallMemSummary(); });
    recentsRoot.addView(memBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(20)));
    renderSmallMemSummary();

    FrameLayout recBody = new FrameLayout(ctx);
    recBody.setClipChildren(false);
    // 上下 padding 归 0，竖直位置完全由 alignSmallRecListVerticalCenter 按面板总高中线精确指定
    recBody.setPadding(dp(10), 0, dp(10), 0);
    recList = new RecyclerView(ctx);
    recList.setLayoutManager(new LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false));
    recList.setClipToPadding(false);
    recList.setClipChildren(false);
    recList.setOverScrollMode(View.OVER_SCROLL_NEVER);
    recAdapter = new RecentsAdapter();
    recList.setAdapter(recAdapter);
    OverscrollBounce.attach(recList, false);
    recList.setPadding(0, 0, 0, 0);
    // MATCH_PARENT 宽 + 对称侧 padding 让卡片槽位居中；多卡横向滑动、停稳自动居中最近卡（与全屏一致）
    recBody.addView(recList, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200), Gravity.TOP | Gravity.START));
    recList.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or_, ob) -> {
      if (r - l != or_ - ol || bt - t != ob - ot) {
        updateSmallRecListPadding();
        recList.post(() -> centerNearestSmallCard(false));
      }
    });
    recList.addOnScrollListener(new RecyclerView.OnScrollListener() {
      @Override public void onScrollStateChanged(RecyclerView rv, int newState) {
        if (newState != RecyclerView.SCROLL_STATE_IDLE) { cancelSmallRecCenter(); return; }
        rv.post(() -> { if (recentsRoot.getVisibility() == View.VISIBLE) centerNearestSmallCard(true); });
      }
    });
    // 多任务页点击空白区域返回主页
    recentsRoot.setOnClickListener(v -> {
      if (recentsRoot.getVisibility() == View.VISIBLE) onNavHome();
    });
    final int smallRecBlankSlop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();
    final float[] smallRecBlankDown = new float[2];
    recList.setOnTouchListener((v, e) -> {
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          smallRecBlankDown[0] = e.getX();
          smallRecBlankDown[1] = e.getY();
          break;
        case MotionEvent.ACTION_UP: {
          float dx = e.getX() - smallRecBlankDown[0];
          float dy = e.getY() - smallRecBlankDown[1];
          if (dx * dx + dy * dy <= smallRecBlankSlop * smallRecBlankSlop && recentsRoot.getVisibility() == View.VISIBLE) onNavHome();
          break;
        }
      }
      return false;
    });

    recEmpty = new LinearLayout(ctx);
    recEmpty.setOrientation(LinearLayout.VERTICAL);
    recEmpty.setGravity(Gravity.CENTER);
    recEmpty.setVisibility(View.GONE);
    TextView emptyTv = new TextView(ctx);
    emptyTv.setText(R.string.ui_launcher_recent_empty);
    emptyTv.setTextColor(textSub);
    emptyTv.setTextSize(11.5f);
    recEmpty.addView(emptyTv);
    TextView backHome = new TextView(ctx);
    backHome.setText(R.string.ui_launcher_back_to_desktop);
    backHome.setTextColor(textMain);
    backHome.setTextSize(11f);
    backHome.setGravity(Gravity.CENTER);
    backHome.setBackground(UiTheme.round(UiTheme.primarySoft(ctx), dp(8)));
    backHome.setTextColor(UiTheme.primaryText(ctx));
    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    blp.topMargin = dp(8);
    backHome.setOnClickListener(v -> showHome());
    recEmpty.addView(backHome, blp);
    recBody.addView(recEmpty, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    recentsRoot.addView(recBody, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    host.addView(homeRoot, overlayLp());
    host.addView(recentsRoot, overlayLp());
    homeRoot.setVisibility(View.GONE);
    recentsRoot.setVisibility(View.GONE);
    host.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or_, ob) -> syncOverlaySize());
    loadAppsIfNeeded();
  }

  private int dp(float v) { return UiTheme.dp(ctx, v); }

  private FrameLayout.LayoutParams overlayLp() {
    View sv = host;
    int w = sv.getWidth() > 0 ? sv.getWidth() : (sv.getLayoutParams() != null ? sv.getLayoutParams().width : 0);
    int h = sv.getHeight() > 0 ? sv.getHeight() : (sv.getLayoutParams() != null ? sv.getLayoutParams().height : 0);
    if (w <= 0) w = dp(240);
    if (h <= 0) h = dp(400);
    return new FrameLayout.LayoutParams(w, h, Gravity.CENTER); // 居中叠放在视频区正中央，绝不偏左/偏右
  }

  // 覆盖层严格用视频 View 的实际像素宽高，绝不参与 SmallView wrap_content 测量，保证窗口无黑边、底栏不挤出
  private void syncOverlaySize() {
    View sv = host;
    int w = sv.getWidth() > 0 ? sv.getWidth() : (sv.getLayoutParams() != null ? sv.getLayoutParams().width : 0);
    int h = sv.getHeight() > 0 ? sv.getHeight() : (sv.getLayoutParams() != null ? sv.getLayoutParams().height : 0);
    if (w <= 0 || h <= 0) return;
    alignSmallRecEmptyVerticalCenter();
    layoutHomeScaled(w, h);
    layoutRecentsScaled(w, h);
    if (recAdapter != null) recAdapter.notifyDataSetChanged(); // 尺寸变化后强制按新宽高重绑卡片
    if (recentsRoot.getVisibility() == View.VISIBLE && recList != null && !recentCards.isEmpty()) {
      recList.post(() -> {
        if (recentsRoot.getVisibility() != View.VISIBLE) return;
        updateSmallRecListPadding();
        centerNearestSmallCard(false);
      });
    }
  }

  // APP 列表按固定参考画布（450dp，与全屏同宽同布局比例）排布，再整体等比缩放铺满小窗，不做小窗专用重排适配
  private float homeScale = 1f;
  private float lastLoggedHomeScale = -1f;
  private void layoutHomeScaled(int w, int h) {
    int refW = Math.max(1, dp(450f));
    float scale = Math.max(0.05f, w / (float) refW);
    int refH = Math.max(dp(120f), Math.round(h / scale));
    homeScale = scale;
    if (Math.abs(scale - lastLoggedHomeScale) > 0.01f) {
      lastLoggedHomeScale = scale;
      top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_launcher", "home scale hostW=" + w + " hostH=" + h + " refW=" + refW + " scale=" + scale);
    }
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(refW, refH, Gravity.TOP | Gravity.START);
    homeRoot.setLayoutParams(lp);
    homeRoot.setPivotX(0f);
    homeRoot.setPivotY(0f);
    homeRoot.setTranslationX(0f);
    homeRoot.setTranslationY(0f);
    homeRoot.setScaleX(scale);
    homeRoot.setScaleY(scale);
    // 立即按虚拟画布精确测量并布局一次，保证 GridView/RecyclerView 子项马上以完整比例展开（不等下一次父容器遍历）
    homeRoot.measure(
      View.MeasureSpec.makeMeasureSpec(refW, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(refH, View.MeasureSpec.EXACTLY));
    homeRoot.layout(0, 0, refW, refH);
  }

  private android.animation.ValueAnimator smallRecCenterAnim;
  private boolean smallRecAutoSnapping = false;

  private void cancelSmallRecCenter() {
    smallRecAutoSnapping = false;
    if (smallRecCenterAnim != null) { try { smallRecCenterAnim.cancel(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } smallRecCenterAnim = null; }
  }

  private int smallCardMargin() { return dp(5); }

  private void updateSmallRecListPadding() {
    if (recList == null) return;
    int[] wh = scaledCardWH();
    int rvW = recList.getWidth();
    if (rvW > 0) {
      int slotW = wh[0] + smallCardMargin() * 2;
      int side = Math.max(0, (rvW - slotW) / 2);
      if (recList.getPaddingLeft() != side || recList.getPaddingRight() != side) {
        recList.setPadding(side, recList.getPaddingTop(), side, recList.getPaddingBottom());
      }
    }
    alignSmallRecListVerticalCenter(wh[1]);
  }

  // 卡片上下始终居中在小窗视频区（recentsRoot / body）正中间：topMargin 按面板总高中线计算，左右滑动与停稳 Y 不变
  private void alignSmallRecListVerticalCenter(int ch) {
    if (recentsRoot == null || recList == null) return;
    ViewGroup parent = (ViewGroup) recList.getParent();
    int panelH = recentsRoot.getHeight();
    if (parent == null || parent.getHeight() <= 0 || panelH <= 0 || ch <= 0) return;
    int topInParent = Math.round(panelH / 2f - ch / 2f) - parent.getTop();
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) recList.getLayoutParams();
    if (lp.gravity != (Gravity.TOP | Gravity.START) || lp.height != ch || lp.topMargin != topInParent) {
      lp.gravity = Gravity.TOP | Gravity.START;
      lp.height = ch;
      lp.topMargin = topInParent;
      recList.setLayoutParams(lp);
    }
  }

  // 进入多任务页时定位并居中到最右侧（最新/当前选中）的卡片
  private void positionToLastSmallCard() {
    if (recList == null || recentCards.isEmpty()) return;
    cancelSmallRecCenter();
    recList.scrollToPosition(recentCards.size() - 1);
    recList.post(() -> { if (recentsRoot.getVisibility() == View.VISIBLE) centerNearestSmallCard(false); });
  }

  // 小窗多任务：滑动惯性停稳后把离中线最近的卡片平滑滑到小窗正中央（与全屏 centerNearestRecentCard 一致）
  private void centerNearestSmallCard(boolean smooth) {
    if (recList == null || recentCards.isEmpty()) return;
    int rvW = recList.getWidth();
    if (rvW <= 0) return;
    updateSmallRecListPadding();
    int center = rvW / 2;
    View best = null;
    int bestDist = Integer.MAX_VALUE;
    for (int i = 0; i < recList.getChildCount(); i++) {
      View ch = recList.getChildAt(i);
      int c = (ch.getLeft() + ch.getRight()) / 2;
      int d = Math.abs(c - center);
      if (d < bestDist) { bestDist = d; best = ch; }
    }
    if (best == null) return;
    int delta = ((best.getLeft() + best.getRight()) / 2) - center;
    if (Math.abs(delta) <= 1) return;
    if (!smooth) { recList.scrollBy(delta, 0); return; }
    cancelSmallRecCenter();
    smallRecAutoSnapping = true;
    final int[] lastVal = {0};
    smallRecCenterAnim = android.animation.ValueAnimator.ofInt(0, delta);
    smallRecCenterAnim.setDuration(260L);
    smallRecCenterAnim.setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f));
    smallRecCenterAnim.addUpdateListener(anim -> {
      if (recList == null) return;
      int val = (Integer) anim.getAnimatedValue();
      recList.scrollBy(val - lastVal[0], 0);
      lastVal[0] = val;
    });
    smallRecCenterAnim.addListener(new android.animation.AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(android.animation.Animator animation) { smallRecAutoSnapping = false; smallRecCenterAnim = null; }
      @Override public void onAnimationCancel(android.animation.Animator animation) { smallRecAutoSnapping = false; smallRecCenterAnim = null; }
    });
    smallRecCenterAnim.start();
  }

  private int[] scaledCardWH() {
    FrameLayout.LayoutParams ol = overlayLp();
    int panelW = recentsRoot.getWidth() > 0 ? recentsRoot.getWidth() : ol.width;
    int panelH = recentsRoot.getHeight() > 0 ? recentsRoot.getHeight() : ol.height;
    int maxOuterW = Math.max(dp(110), panelW - dp(24));
    // 卡片方向与比例跟随本机当前屏幕横竖屏，而不是远端固定虚拟屏的旧宽高
    android.util.DisplayMetrics realDm = top.saymzx.easycontrol.app.helper.PublicTools.getScreenSize();
    float aspect;
    if (realDm != null && realDm.widthPixels > 0 && realDm.heightPixels > 0) {
      aspect = (float) realDm.widthPixels / realDm.heightPixels;
    } else {
      android.util.Pair<Integer, Integer> vs = cc != null ? cc.getVideoSize() : null;
      aspect = (vs != null && vs.first > 0 && vs.second > 0) ? (float) vs.first / vs.second : 0.5625f;
    }
    int headerH = dp(34), ix = dp(5), it = dp(3), ib = dp(5);
    // 以面板正中线上下对称可用空间计算最大卡高（上方让开「最近任务」顶栏，下方让开悬浮胶囊），保证居中不重叠
    View topHdr = recentsRoot.getChildCount() > 0 ? recentsRoot.getChildAt(0) : null;
    int panelTopHdrH = (topHdr != null && topHdr.getHeight() > 0) ? topHdr.getHeight() : dp(40);
    float cy = panelH / 2f;
    int distUp = Math.round(cy - panelTopHdrH) - dp(10);
    int distDown = Math.round((panelH - dp(62)) - cy) - dp(10);
    int maxCh = 2 * Math.max(dp(70), Math.min(distUp, distDown));
    int maxPh = Math.max(dp(70), Math.min(maxCh - headerH - it - ib, panelH - panelTopHdrH - dp(80)));
    int maxPw = maxOuterW - ix * 2;
    int ph = Math.min(maxPh, Math.round(maxPw / aspect));
    int pw = Math.round(ph * aspect);
    return new int[]{Math.max(dp(88), pw + ix * 2), headerH + it + ph + ib};
  }

  public void attachController(ClientController newCc) {
    this.cc = newCc;
    syncOverlaySize();
    onShow();
  }

  public void setSessionUnavailable(boolean versionTooLow) {
    this.sessionUnavailable = true;
    this.sessionFailVersionTooLow = versionTooLow;
  }

  private void showSessionUnavailableDialog() {
    try {
      top.saymzx.easycontrol.app.ui.UiBottomSheetDialog sheet =
        new top.saymzx.easycontrol.app.ui.UiBottomSheetDialog(ctx, true)
          .setTitle(ctx.getString(R.string.ui_launcher_vd_dialog_title))
          .setCloseVisible(true);
      TextView body = new TextView(ctx);
      body.setText(sessionFailVersionTooLow ? R.string.ui_launcher_vd_dialog_msg_version : R.string.ui_launcher_vd_dialog_msg_fail);
      body.setTextSize(14.5f);
      body.setTextColor(UiTheme.text(ctx));
      body.setLineSpacing(0f, 1.25f);
      int px = UiTheme.dp(ctx, 20f);
      body.setPadding(px, UiTheme.dp(ctx, 2f), px, UiTheme.dp(ctx, 6f));
      sheet.setScrollContent(body, 300f);
      sheet.addButton(ctx.getString(R.string.ui_launcher_vd_dialog_ok), top.saymzx.easycontrol.app.ui.UiBottomSheetDialog.BUTTON_PRIMARY, (Runnable) null);
      sheet.show();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  public void onShow() {
    if (!configCallbacksRegistered) {
      try {
        AppData.applicationContext.registerComponentCallbacks(displayConfigCallbacks);
        configCallbacksRegistered = true;
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    if (homeRoot.getParent() != host) host.addView(homeRoot, overlayLp());
    if (recentsRoot.getParent() != host) host.addView(recentsRoot, overlayLp());
    syncOverlaySize();
    int st = cc != null ? cc.launcherUiState : S_DESKTOP;
    if (st == S_DESKTOP) showHome();
    else if (st == S_RECENTS) showRecents();
    else showApp();
    uiHandler.postDelayed(() -> { syncOverlaySize(); recAdapter.notifyDataSetChanged(); }, 220L);
    uiHandler.postDelayed(() -> { syncOverlaySize(); recAdapter.notifyDataSetChanged(); }, 520L);
  }

  public void hide() {
    dismissSmallSwitchCoverNow();
    stopSmallMemLoop();
    stopSmallStatusLoop();
    if (configCallbacksRegistered) {
      try { AppData.applicationContext.unregisterComponentCallbacks(displayConfigCallbacks); } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      configCallbacksRegistered = false;
    }
    if (homeRoot.getParent() == host) host.removeView(homeRoot);
    if (recentsRoot.getParent() == host) host.removeView(recentsRoot);
    homeRoot.setVisibility(View.GONE);
    recentsRoot.setVisibility(View.GONE);
  }

  public void showApp() {
    stopSmallMemLoop();
    stopSmallStatusLoop();
    homeRoot.setVisibility(View.GONE);
    recentsRoot.setVisibility(View.GONE);
    if (cc != null) cc.launcherUiState = S_APP;
    attachTransitionCover();
  }

  private ImageView transitionCover;
  private void attachTransitionCover() {
    if (transitionCover != null && transitionCover.getParent() instanceof ViewGroup) {
      ((ViewGroup) transitionCover.getParent()).removeView(transitionCover);
      transitionCover = null;
    }
    Bitmap bmp = sTransitionFrameRef.getAndSet(null); // 一次性消费，用完即取空
    long ts = sTransitionFrameTime.get();
    if (bmp == null || bmp.isRecycled() || System.currentTimeMillis() - ts > 4000L || cc == null) return;
    final long baseFrameAt = cc.getLastRenderedFrameAtMs();
    ImageView cover = new ImageView(ctx);
    cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
    cover.setImageBitmap(bmp);
    FrameLayout.LayoutParams ol = overlayLp();
    transitionCover = cover;
    host.addView(cover, 1, new FrameLayout.LayoutParams(ol.width, ol.height)); // index 1 在 surfaceView(0) 上方、面板下方
    final long startAt = System.currentTimeMillis();
    final Runnable[] poll = new Runnable[1];
    poll[0] = () -> {
      if (cover.getParent() != host) return;
      if (cc.getLastRenderedFrameAtMs() > baseFrameAt || System.currentTimeMillis() - startAt > 1100L) {
        cover.animate().alpha(0f).setDuration(130L).withEndAction(() -> {
          try { if (cover.getParent() == host) host.removeView(cover); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          if (transitionCover == cover) transitionCover = null;
        }).start();
      } else {
        uiHandler.postDelayed(poll[0], 45L);
      }
    };
    uiHandler.postDelayed(poll[0], 60L);
  }

  static final java.util.concurrent.atomic.AtomicReference<Bitmap> sTransitionFrameRef = new java.util.concurrent.atomic.AtomicReference<>();
  static final java.util.concurrent.atomic.AtomicLong sTransitionFrameTime = new java.util.concurrent.atomic.AtomicLong(0L);

  public void showHome() {
    dismissSmallSwitchCoverNow();
    stopSmallMemLoop();
    syncOverlaySize();
    recentsRoot.setVisibility(View.GONE);
    homeRoot.setVisibility(View.VISIBLE);
    homeRoot.bringToFront();
    startSmallStatusLoop();
    searchInput.clearFocus();
    homeRoot.requestFocus();
    if (cc != null) cc.launcherUiState = S_DESKTOP;
    loadAppsIfNeeded();
  }

  public void showRecents() {
    dismissSmallSwitchCoverNow();
    stopSmallStatusLoop();
    syncOverlaySize();
    int cur = cc != null ? cc.launcherUiState : S_APP;
    if (cur != S_RECENTS) lastNonRecentsState = cur == S_APP ? S_APP : S_DESKTOP;
    homeRoot.setVisibility(View.GONE);
    if (cc != null) cc.launcherUiState = S_RECENTS;
    recentsRoot.setVisibility(View.VISIBLE);
    recentsRoot.bringToFront();
    captureCurrentSnapshot(() -> { if (recentsRoot.getVisibility() == View.VISIBLE) recAdapter.notifyDataSetChanged(); });
    refreshTasks();
    updateRecentsVisibility();
    recList.post(() -> {
      updateSmallRecListPadding();
      positionToLastSmallCard();
    });
    recList.postDelayed(() -> { if (recentsRoot.getVisibility() == View.VISIBLE) positionToLastSmallCard(); }, 140L);
    uiHandler.removeCallbacks(memLoopTask);
    refreshSmallMem();
    uiHandler.postDelayed(memLoopTask, 4000L);
  }

  private void stopSmallMemLoop() { uiHandler.removeCallbacks(memLoopTask); }

  private void refreshSmallMem() {
    if (device == null) return;
    String ou = device.getOriginUuid();
    top.saymzx.easycontrol.app.helper.LauncherMemStats.Snapshot cached =
      top.saymzx.easycontrol.app.helper.LauncherMemStats.getCached(ou);
    if (cached != null && memSummaryTv != null) applySmallMem(cached);
    java.util.List<String> pkgs = new ArrayList<>();
    synchronized (recentCards) { for (RecentCard c : recentCards) pkgs.add(c.pkg); }
    top.saymzx.easycontrol.app.helper.LauncherMemStats.fetch(device, pkgs, snap -> {
      if (snap == null || recentsRoot.getVisibility() != View.VISIBLE) return;
      applySmallMem(snap);
    });
  }

  private void renderSmallMemSummary() {
    if (memSummaryTv == null) return;
    top.saymzx.easycontrol.app.helper.LauncherMemStats.Snapshot s = lastMemSnap != null ? lastMemSnap
      : (device != null ? top.saymzx.easycontrol.app.helper.LauncherMemStats.getCached(device.getOriginUuid()) : null);
    if (s != null) {
      memSummaryTv.setText(top.saymzx.easycontrol.app.helper.LauncherMemStats.formatSummary(ctx, s, memSummaryCompact));
      if (memUsageBar != null) memUsageBar.setValues(s.vdAppsKb, s.usedKb, s.totalKb);
    } else if (memUsageBar != null) {
      memUsageBar.setValues(0, 0, 0);
    }
  }

  private void applySmallMem(top.saymzx.easycontrol.app.helper.LauncherMemStats.Snapshot snap) {
    lastMemSnap = snap;
    renderSmallMemSummary();
    if (recAdapter != null) {
      try { recAdapter.notifyItemRangeChanged(0, recentCards.size(), top.saymzx.easycontrol.app.helper.LauncherMemStats.PAYLOAD); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  public void onNavHome() {
    if (homeSearchBar != null && homeSearchBar.getVisibility() == View.VISIBLE) setSmallSearchExpanded(false);
    showHome(); stopSmallMemLoop();
  }

  public void onNavRecents() {
    if (cc != null && cc.launcherUiState == S_RECENTS) {
      if (lastNonRecentsState == S_APP) showApp(); else showHome();
    } else showRecents();
  }

  public void onNavBack() {
    int cur = cc != null ? cc.launcherUiState : S_DESKTOP;
    if (cur == S_RECENTS) {
      if (lastNonRecentsState == S_APP) showApp(); else showHome();
    } else if (cur == S_DESKTOP) {
      if (cc != null) showApp(); else if (onRequestClose != null) onRequestClose.run();
    } else {
      if (cc != null) cc.handleAction("buttonBack", null, 0);
    }
  }

  // ===== 小窗切换应用过渡封面：先用预览截图（无截图用图标名称）盖住视频并做本地放大，确认栈顶与新帧后再揭开 =====
  private FrameLayout smallSwitchCover;
  private FrameLayout smallSwitchContent;
  private ImageView smallSwitchImg;
  private LinearLayout smallSwitchFallback;
  private TextView smallSwitchName;
  private FrameLayout smallSwitchIconBg;
  private ImageView smallSwitchIcon;
  private TextView smallSwitchLetter;
  private int smallSwitchSeq = 0;
  private boolean smallSwitchRemoteDone = false;
  private long smallSwitchShownAt = 0L, smallSwitchDoneAt = 0L, smallSwitchBaseFrame = 0L;
  private long smallSwitchAnimMs = 1200L;
  private long smallSwitchTimeoutMs = 6000L;

  // 多任务切换时间（毫秒）：控制过渡封面遮挡时长与本地放大动画时长，数值越大动画越慢
  private long smallSwitchAnimMs() {
    int ms = device != null ? device.taskSwitchAnimMs : 1200;
    if (ms < 100) ms = 100;
    if (ms > 10000) ms = 10000;
    return ms;
  }

  private final Runnable smallSwitchPollTask = new Runnable() {
    @Override public void run() {
      if (smallSwitchCover == null || smallSwitchCover.getVisibility() != View.VISIBLE || smallSwitchCover.getParent() != host) return;
      long now = System.currentTimeMillis();
      long elapsed = now - smallSwitchShownAt;
      boolean newFrame = cc == null || cc.getLastRenderedFrameAtMs() > smallSwitchBaseFrame;
      boolean ready = smallSwitchRemoteDone && elapsed >= smallSwitchAnimMs && (newFrame || now - smallSwitchDoneAt >= 800L);
      if (ready || elapsed >= smallSwitchTimeoutMs) {
        smallSwitchCover.animate().cancel();
        smallSwitchContent.animate().cancel();
        smallSwitchContent.setScaleX(1f);
        smallSwitchContent.setScaleY(1f);
        smallSwitchCover.animate().alpha(0f).setDuration(150L).withEndAction(() -> {
          if (smallSwitchCover != null) {
            smallSwitchCover.setVisibility(View.GONE);
            smallSwitchImg.setImageDrawable(null);
            smallSwitchCover.setAlpha(1f);
          }
        }).start();
      } else {
        uiHandler.postDelayed(this, 40L);
      }
    }
  };

  private void showSmallSwitchCover(String pkg, String name, String snapKey) {
    dismissSmallSwitchCoverNow();
    smallSwitchRemoteDone = false;
    smallSwitchShownAt = System.currentTimeMillis();
    smallSwitchAnimMs = smallSwitchAnimMs();
    smallSwitchTimeoutMs = Math.max(6000L, smallSwitchAnimMs + 1500L);
    if (smallSwitchCover == null) {
      smallSwitchCover = new FrameLayout(ctx);
      smallSwitchCover.setBackgroundColor(panelBg);
      smallSwitchCover.setClickable(true);
      smallSwitchContent = new FrameLayout(ctx);
      smallSwitchCover.addView(smallSwitchContent, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      smallSwitchImg = new ImageView(ctx);
      smallSwitchImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
      smallSwitchImg.setBackgroundColor(android.graphics.Color.BLACK);
      smallSwitchContent.addView(smallSwitchImg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

      smallSwitchFallback = new LinearLayout(ctx);
      smallSwitchFallback.setOrientation(LinearLayout.VERTICAL);
      smallSwitchFallback.setGravity(Gravity.CENTER);
      smallSwitchIconBg = new FrameLayout(ctx);
      smallSwitchIcon = new ImageView(ctx);
      smallSwitchIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
      smallSwitchIcon.setVisibility(View.GONE);
      smallSwitchLetter = new TextView(ctx);
      smallSwitchLetter.setGravity(Gravity.CENTER);
      smallSwitchLetter.setTextSize(28f);
      smallSwitchIconBg.addView(smallSwitchIcon, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      smallSwitchIconBg.addView(smallSwitchLetter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      smallSwitchFallback.addView(smallSwitchIconBg, new LinearLayout.LayoutParams(dp(64), dp(64)));
      smallSwitchName = new TextView(ctx);
      smallSwitchName.setTextColor(textMain);
      smallSwitchName.setTextSize(18f);
      smallSwitchName.setTypeface(Typeface.DEFAULT_BOLD);
      LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      nlp.topMargin = dp(16);
      smallSwitchFallback.addView(smallSwitchName, nlp);
      smallSwitchContent.addView(smallSwitchFallback, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    Bitmap snap = snapshots.get(snapKey);
    if (snap != null && !snap.isRecycled()) {
      smallSwitchImg.setImageBitmap(snap);
      smallSwitchImg.setVisibility(View.VISIBLE);
      smallSwitchFallback.setVisibility(View.GONE);
    } else {
      smallSwitchImg.setImageDrawable(null);
      smallSwitchImg.setVisibility(View.GONE);
      smallSwitchFallback.setVisibility(View.VISIBLE);
      smallSwitchName.setText(name != null ? name : pkg);
      AppLetterIcon.apply(smallSwitchIcon, smallSwitchLetter, smallSwitchIconBg, pkg, name);
    }

    if (smallSwitchCover.getParent() != host) {
      FrameLayout.LayoutParams ol = overlayLp();
      host.addView(smallSwitchCover, new FrameLayout.LayoutParams(ol.width, ol.height, Gravity.CENTER));
    }
    smallSwitchCover.bringToFront();
    smallSwitchCover.setAlpha(1f);
    smallSwitchCover.setVisibility(View.VISIBLE);
    smallSwitchContent.animate().cancel();
    smallSwitchContent.setScaleX(0.84f);
    smallSwitchContent.setScaleY(0.84f);
    smallSwitchContent.animate().scaleX(1f).scaleY(1f).setDuration(smallSwitchAnimMs)
      .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start();
    uiHandler.removeCallbacks(smallSwitchPollTask);
    uiHandler.postDelayed(smallSwitchPollTask, 60L);
  }

  private void dismissSmallSwitchCoverNow() {
    smallSwitchSeq++;
    uiHandler.removeCallbacks(smallSwitchPollTask);
    if (smallSwitchCover != null) {
      smallSwitchCover.animate().cancel();
      smallSwitchContent.animate().cancel();
      smallSwitchCover.setVisibility(View.GONE);
      smallSwitchCover.setAlpha(1f);
      smallSwitchContent.setScaleX(1f);
      smallSwitchContent.setScaleY(1f);
      if (smallSwitchImg != null) smallSwitchImg.setImageDrawable(null);
    }
  }

  public void launchApp(String pkg, String name) {
    if (device == null) return;
    if (sessionUnavailable) { showSessionUnavailableDialog(); return; }
    AppStore.addRecent(device.getOriginUuid(), pkg, name);
    LauncherRecentStore.bump(recentCards, pkg, name);
    lastForegroundTaskId = -1;
    if (cc != null) cc.launcherCurrentPkg = pkg;
    recAdapter.notifyDataSetChanged();
    homeRoot.setVisibility(View.GONE);
    recentsRoot.setVisibility(View.GONE);
    if (cc != null) cc.launcherUiState = S_APP;
    runSmallSwitch(pkg, -1, name, pkg);
  }

  // 点击多任务卡片：按 taskId 精确恢复该任务，保留同包其它任务卡片不合并
  private void openTaskCard(RecentCard card) {
    if (card == null || device == null) return;
    if (sessionUnavailable) { showSessionUnavailableDialog(); return; }
    AppStore.addRecent(device.getOriginUuid(), card.pkg, card.name);
    LauncherRecentStore.bumpTask(recentCards, card);
    lastForegroundTaskId = card.taskId;
    if (cc != null) cc.launcherCurrentPkg = card.pkg;
    recAdapter.notifyDataSetChanged();
    homeRoot.setVisibility(View.GONE);
    recentsRoot.setVisibility(View.GONE);
    if (cc != null) cc.launcherUiState = S_APP;
    String coverName = card.taskLabel != null && !card.taskLabel.isEmpty() ? card.taskLabel : card.name;
    runSmallSwitch(card.pkg, card.taskId, coverName, card.taskId > 0 ? card.snapKey() : card.pkg);
  }

  private void runSmallSwitch(String pkg, int taskId, String name, String snapKey) {
    showSmallSwitchCover(pkg, name, snapKey);
    final int curSeq = smallSwitchSeq;
    top.saymzx.easycontrol.app.entity.MyInterface.MyFunctionBoolean cb = ok -> {
      if (curSeq != smallSwitchSeq || smallSwitchCover == null || smallSwitchCover.getVisibility() != View.VISIBLE) return;
      smallSwitchRemoteDone = true;
      smallSwitchDoneAt = System.currentTimeMillis();
      smallSwitchBaseFrame = cc != null ? cc.getLastRenderedFrameAtMs() : 0L;
      uiHandler.removeCallbacks(smallSwitchPollTask);
      uiHandler.post(smallSwitchPollTask);
    };
    if (taskId > 0) Client.switchTaskWhenReady(device.uuid, taskId, pkg, 12000L, cb);
    else Client.switchAppWhenReady(device.uuid, pkg, 12000L, null, cb);
  }

  private boolean appsRefreshStarted = false;

  private void loadAppsIfNeeded() {
    if (device == null) return;
    if (appsLoaded) {
      // 已显示过：若本实例尚未跑过静默新鲜刷新则补一次，否则不重复拉取
      if (appsRefreshStarted) return;
      appsRefreshStarted = true;
    }
    if (appsRefreshStarted) return;
    appsRefreshStarted = true;
    boolean hadCache = LauncherBridge.hasAnyCachedApps(device.getOriginUuid());
    if (!hadCache) {
      LauncherBridge.loadLauncherApps(device, false, apps -> applyAppsToPanels(apps));
    } else {
      LauncherBridge.loadLauncherApps(device, false, apps -> applyAppsToPanels(apps),
        (apps, changed) -> { if (changed && !apps.isEmpty()) applyAppsToPanels(apps); });
    }
  }

  private void applyAppsToPanels(List<LauncherBridge.AppItem> apps) {
    if (device == null || apps == null) return;
    appsLoaded = true;
    allApps.clear();
    allApps.addAll(apps);
    rebuildShownApps();
    File cacheDir = LauncherBridge.iconCacheDir(ctx, device, apps);
    List<String> pkgs = new ArrayList<>();
    for (LauncherBridge.AppItem a : apps) pkgs.add(a.pkg);
    LauncherBridge.fetchIcons(device, pkgs, cacheDir, icons -> {
      iconMap.putAll(icons);
      appAdapter.notifyDataSetChanged();
      recAdapter.notifyDataSetChanged();
    });
  }

  // 网格行：分区标题行（收藏/全部应用）或 APP 格子
  private static final class GridRow {
    String title, hint;
    LauncherBridge.AppItem app;
    static GridRow header(String title, String hint) { GridRow r = new GridRow(); r.title = title; r.hint = hint; return r; }
    static GridRow ofApp(LauncherBridge.AppItem a) { GridRow r = new GridRow(); r.app = a; return r; }
    boolean isHeader() { return app == null; }
  }

  private void rebuildShownApps() {
    String kw = String.valueOf(searchInput.getText()).trim().toLowerCase(Locale.ROOT);
    shownRows.clear();
    Map<String, LauncherBridge.AppItem> byPkg = new HashMap<>();
    for (LauncherBridge.AppItem a : allApps) byPkg.put(a.pkg, a);
    if (!kw.isEmpty()) {
      // 搜索态：平铺匹配结果，不显示分区标题（与全屏一致）
      for (LauncherBridge.AppItem a : allApps) {
        if (a.name.toLowerCase(Locale.ROOT).contains(kw) || a.pkg.toLowerCase(Locale.ROOT).contains(kw)) {
          shownRows.add(GridRow.ofApp(a));
        }
      }
    } else {
      // 收藏在最上面（无收藏则隐藏标题），下面才是全部应用（与全屏规则一致）
      List<LauncherBridge.AppItem> favs = new ArrayList<>();
      if (device != null) {
        for (String pkg : AppStore.getFavorites(device.getOriginUuid())) {
          LauncherBridge.AppItem a = byPkg.get(pkg);
          if (a != null) favs.add(a);
        }
      }
      if (!favs.isEmpty()) {
        shownRows.add(GridRow.header("收藏", "长按图标打开菜单"));
        for (LauncherBridge.AppItem a : favs) shownRows.add(GridRow.ofApp(a));
      }
      shownRows.add(GridRow.header("全部应用", "长按图标打开菜单"));
      for (LauncherBridge.AppItem a : allApps) shownRows.add(GridRow.ofApp(a));
    }
    appAdapter.notifyDataSetChanged();
  }

  private final class AppGridAdapter extends RecyclerView.Adapter<AppGridAdapter.VH> {
    class VH extends RecyclerView.ViewHolder {
      FrameLayout iconBg;
      ImageView icon;
      TextView letter, name, title, hint;
      VH(View v) {
        super(v);
        if (v instanceof LinearLayout && ((LinearLayout) v).getOrientation() == LinearLayout.HORIZONTAL) {
          return; // 标题行在 onCreate 已装配好
        }
        LinearLayout col = (LinearLayout) v;
        iconBg = new FrameLayout(ctx);
        icon = new ImageView(ctx);
        iconBg.addView(icon, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        letter = new TextView(ctx);
        letter.setGravity(Gravity.CENTER);
        letter.setTextSize(15f);
        letter.setTypeface(Typeface.DEFAULT_BOLD);
        iconBg.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        col.addView(iconBg, new LinearLayout.LayoutParams(dp(54), dp(54)));
        name = new TextView(ctx);
        name.setTextSize(12.5f);
        name.setTextColor(textMain);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(7);
        col.addView(name, nlp);
      }
    }
    @Override public int getItemViewType(int position) { return shownRows.get(position).isHeader() ? 1 : 0; }

    @Override public VH onCreateViewHolder(ViewGroup parent, int viewType) {
      if (viewType == 1) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(8), dp(12), dp(4));
        TextView tv = new TextView(ctx);
        tv.setTextSize(14f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView hv = new TextView(ctx);
        hv.setTextSize(11f);
        hv.setTextColor(textSub);
        bar.addView(hv);
        RecyclerView.LayoutParams rlp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bar.setLayoutParams(rlp);
        VH holder = new VH(bar);
        holder.title = tv;
        holder.hint = hv;
        return holder;
      }
      LinearLayout cell = new LinearLayout(ctx);
      cell.setOrientation(LinearLayout.VERTICAL);
      cell.setGravity(Gravity.CENTER_HORIZONTAL);
      cell.setPadding(dp(4), dp(9), dp(4), dp(8));
      cell.setClickable(true);
      return new VH(cell);
    }

    @Override public void onBindViewHolder(VH h, int pos) {
      GridRow row = shownRows.get(pos);
      if (row.isHeader()) {
        h.title.setText(row.title);
        h.title.setTextColor("收藏".equals(row.title) ? UiTheme.primaryText(ctx) : textSub);
        h.hint.setText(row.hint != null ? row.hint : "");
        return;
      }
      LauncherBridge.AppItem item = row.app;
      h.name.setText(item.name);
      Bitmap bmp = iconMap.get(item.pkg);
      if (bmp != null) AppLetterIcon.applyBitmap(h.icon, h.letter, h.iconBg, bmp);
      else AppLetterIcon.apply(h.icon, h.letter, h.iconBg, item.pkg, item.name);
      bindSmallGridTouch(h.itemView, item.pkg, item.name);
    }
    @Override public int getItemCount() { return shownRows.size(); }
  }

  private void bindSmallGridTouch(View v, final String pkg, final String name) {
    v.setClickable(true);
    final int slop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();
    v.setOnTouchListener(new View.OnTouchListener() {
      float downX, downY;
      boolean moved, lpReady;
      final Runnable lpTask = new Runnable() {
        @Override public void run() {
          if (!moved) {
            lpReady = true; // 长按到点立即弹菜单，不等抬手
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            android.app.Activity act = AppData.mainActivity;
            if (act != null) {
              // 小窗本身是 TYPE_APPLICATION_OVERLAY：长按菜单必须以 overlayWindow=true 弹出才能盖在小窗前面
              try { RemoteAppAdmin.showAppMenu(act, device, pkg, name, new HashSet<>(), () -> rebuildShownApps(), null, true); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
            }
          }
        }
      };
      private void resetScale(View view) {
        view.animate().cancel();
        view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start();
      }
      @Override public boolean onTouch(View view, MotionEvent e) {
        switch (e.getActionMasked()) {
          case MotionEvent.ACTION_DOWN:
            uiHandler.removeCallbacks(lpTask);
            moved = false; lpReady = false;
            downX = e.getX(); downY = e.getY();
            view.animate().cancel();
            view.animate().scaleX(0.9f).scaleY(0.9f).setDuration(85L).start();
            uiHandler.postDelayed(lpTask, 480L);
            return true;
          case MotionEvent.ACTION_MOVE:
            if (!moved) {
              float dx = e.getX() - downX, dy = e.getY() - downY;
              // 父容器等比缩放后 MotionEvent 坐标为子 View 本地未缩放坐标，slop 同步除以 scale 保持屏幕物理容差一致
              float localSlop = homeScale > 0 ? (slop / homeScale) : slop;
              boolean out = e.getX() < -localSlop || e.getX() > view.getWidth() + localSlop || e.getY() < -localSlop || e.getY() > view.getHeight() + localSlop;
              if (dx * dx + dy * dy > localSlop * localSlop || out) {
                moved = true; lpReady = false;
                uiHandler.removeCallbacks(lpTask);
                resetScale(view);
              }
            }
            return true;
          case MotionEvent.ACTION_UP:
            uiHandler.removeCallbacks(lpTask);
            if (lpReady) {
              resetScale(view); // 菜单已在按住到点时弹出，抬手仅复位不重复触发
            } else if (!moved) {
              view.animate().cancel();
              view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(90L).start();
              launchApp(pkg, name);
            } else resetScale(view);
            lpReady = false;
            return true;
          case MotionEvent.ACTION_CANCEL:
            uiHandler.removeCallbacks(lpTask);
            lpReady = false; moved = true;
            resetScale(view);
            return true;
        }
        return false;
      }
    });
  }

  // 空态组中心精确对齐整个小窗桌面层（recentsRoot）几何正中心 panelH/2（与多任务卡片中线一致），不受顶栏高度向下偏移
  // 多任务层与主页层完全一致：按 450dp 参考画布（与全屏同宽同布局比例）排布，再整体等比缩放铺满小窗，
  // 字体、卡片、间距全部随窗口同比缩小，绝不为小窗单独适配固定字号导致缩小时字显得很大
  private void layoutRecentsScaled(int w, int h) {
    int refW = Math.max(1, dp(450f));
    float scale = Math.max(0.05f, w / (float) refW);
    int refH = Math.max(dp(120f), Math.round(h / scale));
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(refW, refH, Gravity.TOP | Gravity.START);
    recentsRoot.setLayoutParams(lp);
    recentsRoot.setPivotX(0f);
    recentsRoot.setPivotY(0f);
    recentsRoot.setTranslationX(0f);
    recentsRoot.setTranslationY(0f);
    recentsRoot.setScaleX(scale);
    recentsRoot.setScaleY(scale);
    recentsRoot.measure(
      View.MeasureSpec.makeMeasureSpec(refW, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(refH, View.MeasureSpec.EXACTLY));
    recentsRoot.layout(0, 0, refW, refH);
  }

  private void alignSmallRecEmptyVerticalCenter() {
    if (recEmpty == null || recentsRoot == null || !(recEmpty.getParent() instanceof ViewGroup)) return;
    ViewGroup parent = (ViewGroup) recEmpty.getParent();
    int panelH = recentsRoot.getHeight();
    if (panelH <= 0 || parent.getHeight() <= 0) return;
    int pw = Math.max(1, recentsRoot.getWidth() - dp(20));
    recEmpty.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.AT_MOST),
      View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    int eh = recEmpty.getMeasuredHeight();
    if (eh <= 0) return;
    int topMargin = Math.round(panelH / 2f - eh / 2f) - parent.getTop();
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) recEmpty.getLayoutParams();
    if (lp.gravity != (Gravity.TOP | Gravity.CENTER_HORIZONTAL) || lp.topMargin != topMargin) {
      lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
      lp.topMargin = topMargin;
      recEmpty.setLayoutParams(lp);
    }
  }

  private void updateRecentsVisibility() {
    boolean empty;
    synchronized (recentCards) { empty = recentCards.isEmpty(); }
    recEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
    recList.setVisibility(empty ? View.GONE : View.VISIBLE);
    alignSmallRecEmptyVerticalCenter();
    recEmpty.post(this::alignSmallRecEmptyVerticalCenter);
    recAdapter.notifyDataSetChanged();
    // 数据更新（如异步合并远端任务）后保持当前卡片居中，不留在左侧起始位
    recList.post(() -> { updateSmallRecListPadding(); centerNearestSmallCard(false); });
    recList.postDelayed(() -> { if (recentsRoot.getVisibility() == View.VISIBLE) centerNearestSmallCard(false); }, 140L);
  }

  private void captureCurrentSnapshot(Runnable onDone) {
    String fgPkg = cc != null ? cc.launcherCurrentPkg : "";
    if (fgPkg == null || fgPkg.isEmpty() || cc == null) { if (onDone != null) onDone.run(); return; }
    View v = cc.getTextureView();
    if (!(v instanceof android.view.SurfaceView) || android.os.Build.VERSION.SDK_INT < 26
        || v.getWidth() <= 0 || v.getHeight() <= 0) { if (onDone != null) onDone.run(); return; }
    android.view.SurfaceView sv = (android.view.SurfaceView) v;
    if (sv.getHolder() == null || sv.getHolder().getSurface() == null || !sv.getHolder().getSurface().isValid()) {
      if (onDone != null) onDone.run(); return;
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
        if (out != null) {
          snapshots.put(fgPkg, out);
          String sk = bestCardSnapKeyForPkg(fgPkg);
          if (sk != null) snapshots.put(sk, out);
        }
        if (onDone != null) uiHandler.post(onDone);
      }, uiHandler);
    } catch (Throwable ignored) {
      if (onDone != null) onDone.run();
    }
  }

  private void refreshTasks() {
    Map<String, String> names = new HashMap<>();
    for (LauncherBridge.AppItem a : allApps) names.put(a.pkg, a.name);
    updateRecentsVisibility();
    int vdId = cc != null ? cc.getTargetImeDisplayId() : -1;
    if (vdId > 0) { queryAndMerge(vdId, names); return; }
    LauncherBridge.resolveNewestSessionVd(device, id -> { if (id > 0) queryAndMerge(id, names); });
  }

  private void queryAndMerge(int dispId, Map<String, String> names) {
    LauncherBridge.listVdTasks(device, dispId, tasks -> {
      LauncherRecentStore.mergeRemote(recentCards, tasks, names);
      updateRecentsVisibility();
    });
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

  private void dismissCardAt(int pos, RecentCard card) {
    if (pos < 0 || pos >= recentCards.size()) return;
    recentCards.remove(pos);
    snapshots.remove(card.snapKey());
    if (samePkgCount(card.pkg) == 0) snapshots.remove(card.pkg);
    if (card.taskId == lastForegroundTaskId) lastForegroundTaskId = -1;
    recAdapter.notifyItemRemoved(pos);
    recAdapter.notifyItemRangeChanged(pos, recentCards.size());
    updateRecentsVisibility();
    List<String> tokens = new ArrayList<>();
    tokens.add(card.taskId + ":" + card.pkg);
    LauncherBridge.removeTasks(device, tokens, null);
  }

  private void clearAllTasks() {
    List<String> tokens = new ArrayList<>();
    synchronized (recentCards) {
      for (RecentCard c : recentCards) tokens.add(c.taskId + ":" + c.pkg);
      recentCards.clear();
    }
    snapshots.clear();
    recAdapter.notifyDataSetChanged();
    updateRecentsVisibility();
    LauncherBridge.removeTasks(device, tokens, null);
  }

  private void bindCardIcon(ImageView icon, TextView letter, FrameLayout bg, String pkg, String name) {
    Bitmap bmp = iconMap.get(pkg);
    if (bmp != null) { AppLetterIcon.applyBitmap(icon, letter, bg, bmp); return; }
    icon.setVisibility(View.GONE);
    letter.setVisibility(View.VISIBLE);
    String label = name != null && !name.isEmpty() ? name : pkg;
    letter.setText(label.substring(0, 1).toUpperCase(Locale.ROOT));
    letter.setTextSize(11f);
    letter.setTextColor(UiTheme.primaryText(ctx));
    letter.setTranslationY(0f);
    bg.setBackground(UiTheme.round(UiTheme.surfaceSubtle(ctx), dp(5)));
  }

  private void styleSmallRecentContent(ItemLauncherRecentBinding row) {
    row.getRoot().setPadding(0, 0, 0, 0);
    View topBar = ((ViewGroup) row.getRoot()).getChildAt(0);
    if (topBar != null) {
      ViewGroup.LayoutParams tblp = topBar.getLayoutParams();
      tblp.height = dp(34);
      topBar.setLayoutParams(tblp);
      topBar.setPadding(dp(8), 0, dp(3), 0);
    }
    android.widget.FrameLayout pf = row.cardPreviewFrame;
    android.widget.LinearLayout.LayoutParams plp = (android.widget.LinearLayout.LayoutParams) pf.getLayoutParams();
    plp.leftMargin = dp(5); plp.rightMargin = dp(5); plp.topMargin = dp(3); plp.bottomMargin = dp(5);
    pf.setLayoutParams(plp);
    pf.setBackground(UiTheme.round(UiTheme.surfaceSubtle(ctx), dp(9)));
    pf.setOutlineProvider(new ViewOutlineProvider() {
      @Override public void getOutline(View v, android.graphics.Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(9)); }
    });
    pf.setClipToOutline(true);
    row.cardSnapshot.setScaleType(ImageView.ScaleType.CENTER_CROP);
    row.cardPreviewFrame.setElevation(0f);
  }

  private final class RecentsAdapter extends RecyclerView.Adapter<RecentsAdapter.VH> {
    class VH extends RecyclerView.ViewHolder {
      final ItemLauncherRecentBinding row;
      VH(ItemLauncherRecentBinding r) { super(r.getRoot()); row = r; }
    }

    @NonNull @Override public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      return new VH(ItemLauncherRecentBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override public void onBindViewHolder(@NonNull VH holder, int position) {
      // 复用被上滑关闭过的 ViewHolder 时复位视图状态
      holder.row.getRoot().setVisibility(View.VISIBLE);
      holder.row.getRoot().setAlpha(1f);
      holder.row.getRoot().setTranslationY(0f);
      RecentCard card = recentCards.get(position);
      int[] wh = scaledCardWH();
      float k = wh[1] / 800f;
      int radius = Math.max(dp(10), (int) (dp(18) * Math.max(0.6f, k)));
      ItemLauncherRecentBinding row = holder.row;

      ViewGroup.LayoutParams rlp = row.getRoot().getLayoutParams();
      rlp.width = wh[0]; rlp.height = wh[1];
      if (rlp instanceof ViewGroup.MarginLayoutParams) ((ViewGroup.MarginLayoutParams) rlp).setMargins(smallCardMargin(), 0, smallCardMargin(), 0); // 左右外边距对称，槽位居中零偏移
      row.getRoot().setLayoutParams(rlp);

      int strokeCol = UiTheme.isAppNight(ctx) ? 0x4DFFFFFF : 0x33000000;
      row.getRoot().setBackground(UiTheme.roundStroke(UiTheme.surface(ctx), radius, strokeCol, Math.max(2, dp(1f))));
      row.getRoot().setElevation(dp(6));
      row.getRoot().setOutlineProvider(new ViewOutlineProvider() {
        @Override public void getOutline(View view, android.graphics.Outline outline) {
          outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
        }
      });
      row.getRoot().setClipToOutline(true);
      styleSmallRecentContent(row);
      ViewGroup.LayoutParams iblp = row.cardIconBg.getLayoutParams();
      iblp.width = dp(20); iblp.height = dp(20);
      row.cardIconBg.setLayoutParams(iblp);
      ViewGroup.MarginLayoutParams titleLp = (ViewGroup.MarginLayoutParams) row.cardTitle.getLayoutParams();
      titleLp.leftMargin = dp(6);
      row.cardTitle.setLayoutParams(titleLp);
      row.cardTitle.setTextSize(11f);
      ViewGroup.LayoutParams clp = row.cardClose.getLayoutParams();
      clp.width = dp(26); clp.height = dp(26);
      row.cardClose.setLayoutParams(clp);
      row.cardClose.setPadding(dp(6), dp(6), dp(6), dp(6));
      row.cardPlaceholder.setTextSize(11f);

      row.cardTitle.setText(card.name);
      String sub = card.subtitleText(samePkgCount(card.pkg));
      if (sub.isEmpty()) row.cardSubtitle.setVisibility(View.GONE);
      else {
        row.cardSubtitle.setText(sub);
        row.cardSubtitle.setTextSize(9.5f);
        row.cardSubtitle.setBackground(UiTheme.round(UiTheme.surface(ctx), dp(8f)));
        row.cardSubtitle.setVisibility(View.VISIBLE);
      }
      top.saymzx.easycontrol.app.helper.LauncherMemStats.bindBadge(row.cardMemText, device.getOriginUuid(), card.pkg, true);
      bindCardIcon(row.cardIcon, row.cardIconLetter, row.cardIconBg, card.pkg, card.name);
      Bitmap snap = snapshots.get(card.snapKey());
      if (snap == null && card.taskId <= 0) snap = snapshots.get(card.pkg);
      if (snap != null && !snap.isRecycled()) {
        row.cardSnapshot.setVisibility(View.VISIBLE);
        row.cardSnapshot.setImageBitmap(snap);
        row.cardPlaceholder.setVisibility(View.GONE);
        row.cardEmptyIcon.setVisibility(View.GONE);
      } else {
        row.cardSnapshot.setVisibility(View.GONE);
        Bitmap icBmp = iconMap.get(card.pkg);
        if (icBmp == null || icBmp.isRecycled()) icBmp = top.saymzx.easycontrol.app.helper.LauncherBridge.getCachedIconSync(device, card.pkg);
        ViewGroup.LayoutParams ielp = row.cardEmptyIcon.getLayoutParams();
        int esz = dp(44);
        ielp.width = esz; ielp.height = esz;
        row.cardEmptyIcon.setLayoutParams(ielp);
        row.cardEmptyIcon.setOnTouchListener((v, e) -> handleSwipeTouch(e, row.getRoot(), holder, card));
        if (icBmp != null && !icBmp.isRecycled()) {
          row.cardEmptyIcon.setImageBitmap(icBmp);
          row.cardEmptyIcon.setVisibility(View.VISIBLE);
          row.cardPlaceholder.setVisibility(View.GONE);
        } else {
          row.cardEmptyIcon.setVisibility(View.GONE);
          row.cardPlaceholder.setVisibility(View.VISIBLE);
          row.cardPlaceholder.setText(card.name);
        }
      }

      row.cardClose.setOnClickListener(v -> {
        int pos = holder.getAdapterPosition();
        if (pos >= 0 && pos < recentCards.size()) {
          row.getRoot().animate().alpha(0f).setDuration(150L).withEndAction(() -> {
            row.getRoot().setVisibility(View.GONE); row.getRoot().setAlpha(0f);
            dismissCardAt(pos, card);
          }).start();
        }
      });
      row.getRoot().setOnClickListener(v -> openTaskCard(card));
      row.cardPreviewFrame.setOnTouchListener((v, e) -> handleSwipeTouch(e, row.getRoot(), holder, card));
      row.cardSnapshot.setOnTouchListener((v, e) -> handleSwipeTouch(e, row.getRoot(), holder, card));
    }

    private float touchDownX, touchDownY;
    private boolean verticalDragging = false;
    private boolean downRubberDragging = false;
    private boolean tapCandidate = false;

    private boolean handleSwipeTouch(MotionEvent e, View cardRoot, VH holder, RecentCard card) {
      int touchSlop = dp(10);
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          touchDownX = e.getRawX(); touchDownY = e.getRawY();
          verticalDragging = false; downRubberDragging = false; tapCandidate = true;
          cardRoot.animate().cancel();
          return true;
        case MotionEvent.ACTION_MOVE:
          float dx = e.getRawX() - touchDownX, dy = e.getRawY() - touchDownY;
          if (!verticalDragging && !downRubberDragging && dy < -touchSlop && Math.abs(dy) > Math.abs(dx)) {
            verticalDragging = true; tapCandidate = false;
            if (cardRoot.getParent() != null) cardRoot.getParent().requestDisallowInterceptTouchEvent(true);
          } else if (!verticalDragging && !downRubberDragging && dy > touchSlop && Math.abs(dy) > Math.abs(dx)) {
            downRubberDragging = true; tapCandidate = false;
            if (cardRoot.getParent() != null) cardRoot.getParent().requestDisallowInterceptTouchEvent(true);
          }
          if (verticalDragging) { cardRoot.setTranslationY(Math.min(0f, dy)); return true; }
          if (downRubberDragging) {
            // 参考画布坐标下的指数阻尼，越往下滑阻力越大；松手弹回中间
            float maxPull = dp(180);
            cardRoot.setTranslationY(maxPull * (1f - (float) Math.exp(-Math.max(0f, dy) / homeScale / maxPull)));
            return true;
          }
          if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) { tapCandidate = false; return false; }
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
            if (totalDy < -dp(56)) {
              int pos = holder.getAdapterPosition();
              cardRoot.animate().translationY(totalDy - dp(160)).alpha(0f).setDuration(170L)
                .withEndAction(() -> {
                  // 保持完全透明并先隐藏，避免 notifyItemRemoved 前卡片在中间闪现一帧
                  cardRoot.setVisibility(View.GONE); cardRoot.setAlpha(0f);
                  if (pos >= 0 && pos < recentCards.size()) dismissCardAt(pos, card);
                }).start();
            } else {
              cardRoot.animate().translationY(0f).setDuration(160L).setInterpolator(new OvershootInterpolator(1.5f)).start();
            }
            return true;
          }
          if (tapCandidate) { launchApp(card.pkg, card.name); return true; }
          return false;
        case MotionEvent.ACTION_CANCEL:
          verticalDragging = false; downRubberDragging = false; tapCandidate = false;
          cardRoot.animate().translationY(0f).setDuration(160L).start();
          break;
      }
      return false;
    }

    @Override public void onBindViewHolder(@NonNull VH holder, int position, java.util.List<Object> payloads) {
      if (!payloads.isEmpty() && payloads.contains(top.saymzx.easycontrol.app.helper.LauncherMemStats.PAYLOAD)) {
        synchronized (recentCards) {
          if (position < recentCards.size()) {
            top.saymzx.easycontrol.app.helper.LauncherMemStats.bindBadge(
              holder.row.cardMemText, device.getOriginUuid(), recentCards.get(position).pkg, true);
          }
        }
        return;
      }
      super.onBindViewHolder(holder, position, payloads);
    }

    @Override public int getItemCount() {
      synchronized (recentCards) { return recentCards.size(); }
    }
  }
}
