package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.CastMode;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiSegmentedControl;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 投屏内 Soft UI 分组控制面板（对齐 docs/ui-prototype 11/12）：
 * - 竖屏：头部状态点+设备/模式+键盘/关闭按钮、窗口模式 4 磁贴、画面与设备磁贴、「App 外观主题」快捷行、导航与应用。
 * - 横屏：紧凑右侧抽屉，顶部三段「窗口画面 / 设备性能 / 导航操控」切换组容器显隐，两列横向磁贴避免纵向溢出被裁。
 * - 保留镜像/非镜像菜单规则（镜像：返回/主页/最近任务/隐藏导航；扩展/单应用：返回/隐藏导航/快速切换）。
 */
public class CastControlPanel {
  private static final int STYLE_NORMAL = 0;
  private static final int STYLE_ACCENT = 1;
  private static final int STYLE_DANGER = 2;

  public interface Listener {
    void onToApp();
    void onMini();
    void onWindowSwitch();
    void onCloseCast();
    void onRotate();
    void onToggleNavBar();
    void onToggleAutoRotate();
    void onPower();
    void onToggleLight();
    void onNavBack();
    void onNavHome();
    void onNavRecents();
    void onQuickSwitchApp();
    void onClosePanel();
    default void onToggleLocalKeyboard() {}
  }

  private static final class TileRefs {
    View root;
    FrameLayout iconBox;
    ImageView icon;
    TextView label;
    int style;
  }

  private final Context context;
  private final LinearLayout rootView;
  private final TileRefs appTile;
  private ImageView kbToggleBtn;
  private final Device panelDevice;
  private final boolean fullMode;
  private final boolean landscape;
  private final List<TileRefs> allTiles = new ArrayList<>();
  private final List<TextView> groupLabels = new ArrayList<>();
  private TextView headerTitle, headerSub;

  public void updateKeyboardToggleState() {
    if (kbToggleBtn == null) return;
    Context c = kbToggleBtn.getContext();
    boolean local = panelDevice != null && panelDevice.useLocalKeyboard;
    kbToggleBtn.setColorFilter(local ? UiTheme.primaryText(c) : UiTheme.textSecondary(c));
    kbToggleBtn.setBackground(local
      ? UiTheme.round(UiTheme.primarySoft(c), UiTheme.dp(c, 9f))
      : UiTheme.rippleBorderless(UiTheme.color(c, R.color.ui_ripple_neutral)));
    kbToggleBtn.setContentDescription(c.getString(local ? R.string.ui_kb_desc_local : R.string.ui_kb_desc_remote));
  }

  private final TileRefs navBarTile;
  private final TileRefs lightTile;
  private TileRefs autoRotateTile;
  private TileRefs quickSwitchTile;
  private LinearLayout groupNavBoxRef;
  private LinearLayout groupWinBoxRef, groupDevBoxRef, rowWinRef, rowDevRef, rowNavRef;
  private boolean navGroupHidden = false;
  private top.saymzx.easycontrol.app.ui.FrostedGlassDrawable menuGlass;
  private TileRefs indepWinTile;
  private Runnable indepWinAction;

  /** 按面板实例隐藏/显示「快速切换」磁贴（GONE 不占行内空间）；默认显示不影响其它宿主面板。 */
  public void setQuickSwitchTileVisible(boolean visible) {
    if (quickSwitchTile != null) quickSwitchTile.root.setVisibility(visible ? View.VISIBLE : View.GONE);
    refreshAdaptiveWidth();
  }

  /** 按面板实例隐藏/显示「转单应用」磁贴（默认保持原样，不影响小窗等其它面板）。 */
  public void setToAppTileVisible(boolean visible) {
    if (appTile != null) appTile.root.setVisibility(visible ? View.VISIBLE : View.GONE);
    refreshAdaptiveWidth();
  }

  /** 按面板实例隐藏整个「导航与应用」分组（小窗已有常驻悬浮胶囊，无需菜单底部这一行）。 */
  public void setNavGroupVisible(boolean visible) {
    navGroupHidden = !visible;
    if (groupNavBoxRef != null) groupNavBoxRef.setVisibility(visible ? View.VISIBLE : View.GONE);
    refreshAdaptiveWidth();
  }

  /** 按需展示窗口模式首枚「独立小窗」磁贴（桌面投屏启用），点击回调由宿主执行。 */
  public void setIndepWindowAction(Runnable action) {
    this.indepWinAction = action;
    if (indepWinTile != null) {
      indepWinTile.root.setVisibility(action != null ? View.VISIBLE : View.GONE);
      refreshAdaptiveWidth();
    }
  }

  /** 菜单背景切换为与悬浮导航胶囊同款普通毛玻璃（默认玻璃透明度 0.72），图标文字保持全清晰。 */
  public top.saymzx.easycontrol.app.ui.FrostedGlassDrawable applyFrostedGlassBackground() {
    if (menuGlass == null) menuGlass = new top.saymzx.easycontrol.app.ui.FrostedGlassDrawable(context, UiTheme.dp(context, 20f));
    menuGlass.setDark(UiTheme.isAppNight(context));
    rootView.setBackground(menuGlass);
    rootView.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
    rootView.setClipToOutline(true);
    return menuGlass;
  }

  /** 竖屏面板宽度由最宽可见磁贴行实际按钮宽度撑开并自适应（隐藏某磁贴/组后自动重算），不再写死固定宽。 */
  private void refreshAdaptiveWidth() {
    if (landscape || rootView == null) return;
    int maxRowW = 0;
    LinearLayout[] rows = new LinearLayout[]{ rowWinRef, rowDevRef, rowNavRef };
    for (LinearLayout row : rows) {
      if (row == null) continue;
      if (row == rowNavRef && (navGroupHidden || groupNavBoxRef == null || groupNavBoxRef.getVisibility() != View.VISIBLE)) continue;
      if (row.getVisibility() != View.VISIBLE) continue;
      row.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
      int rowSum = 0;
      for (int i = 0; i < row.getChildCount(); i++) {
        View c = row.getChildAt(i);
        if (c.getVisibility() != View.VISIBLE) continue;
        ViewGroup.LayoutParams rawLp = c.getLayoutParams();
        int cw = rawLp != null && rawLp.width > 0 ? rawLp.width : UiTheme.dp(context, 60f);
        int ml = 0, mr = 0;
        if (rawLp instanceof ViewGroup.MarginLayoutParams) {
          ml = ((ViewGroup.MarginLayoutParams) rawLp).leftMargin;
          mr = ((ViewGroup.MarginLayoutParams) rawLp).rightMargin;
        }
        rowSum += cw + ml + mr;
      }
      ViewGroup.LayoutParams rlp = row.getLayoutParams();
      int rMargin = rlp instanceof ViewGroup.MarginLayoutParams
        ? ((ViewGroup.MarginLayoutParams) rlp).leftMargin + ((ViewGroup.MarginLayoutParams) rlp).rightMargin : 0;
      maxRowW = Math.max(maxRowW, rowSum + rMargin);
    }
    if (maxRowW <= 0) return;
    android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
    int maxAllowed = Math.min(UiTheme.dp(context, 340f), Math.round(dm.widthPixels * 0.86f));
    int w = Math.max(UiTheme.dp(context, 230f), Math.min(maxAllowed, maxRowW));
    ViewGroup.LayoutParams lp = rootView.getLayoutParams();
    if (lp != null) {
      lp.width = w;
      rootView.setLayoutParams(lp);
    }
  }

  public CastControlPanel(Context context, Device device, boolean fullMode, Listener listener) {
    // 用最新 App 主题包装 Context：即使宿主 FullActivity/旧 MainActivity 未 recreate，资源 uiMode 也保持最新深浅色
    context = UiTheme.wrapContext(context);
    this.context = context;
    this.appliedThemeSig = currentThemeSig(context);
    this.panelDevice = device;
    this.fullMode = fullMode;
    this.landscape = context.getResources().getConfiguration().orientation
      == android.content.res.Configuration.ORIENTATION_LANDSCAPE;

    rootView = new LinearLayout(context);
    rootView.setOrientation(LinearLayout.VERTICAL);
    rootView.setBackground(UiTheme.roundStroke(UiTheme.elevated(context), UiTheme.dp(context, 20f),
      UiTheme.divider(context), UiTheme.strokePx(context, 1f)));
    rootView.setElevation(0f);
    rootView.setOutlineProvider(new android.view.ViewOutlineProvider() {
      @Override public void getOutline(View view, android.graphics.Outline outline) {
        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), UiTheme.dp(view.getContext(), 20f));
        outline.setAlpha(1f);
      }
    });
    android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
    int width = landscape
      ? Math.min(UiTheme.dp(context, 366f), Math.round(dm.widthPixels * 0.48f))
      : Math.min(UiTheme.dp(context, 306f), Math.round(dm.widthPixels * 0.86f));
    rootView.setLayoutParams(new LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT));
    rootView.setPadding(0, UiTheme.dp(context, 6f), 0, UiTheme.dp(context, landscape ? 8f : 10f));
    rootView.setFocusable(false);
    rootView.setClickable(true);

    // ===== 头部：绿点 + 设备·模式 + 真实参数摘要 + 键盘切换 + 关闭 =====
    LinearLayout header = new LinearLayout(context);
    header.setOrientation(LinearLayout.HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(UiTheme.dp(context, 14f), UiTheme.dp(context, 2f), UiTheme.dp(context, 6f), UiTheme.dp(context, 2f));
    LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    hLp.bottomMargin = UiTheme.dp(context, landscape ? 2f : 6f);
    header.setLayoutParams(hLp);

    View dot = new View(context);
    LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(UiTheme.dp(context, 7f), UiTheme.dp(context, 7f));
    dotLp.setMarginEnd(UiTheme.dp(context, 8f));
    dot.setLayoutParams(dotLp);
    dot.setBackground(UiTheme.circle(UiTheme.success(context)));
    header.addView(dot);

    LinearLayout titleCol = new LinearLayout(context);
    titleCol.setOrientation(LinearLayout.VERTICAL);
    headerTitle = new TextView(context);
    int modeRes = device.launcherHosted ? R.string.ui_quick_desktop_cast
      : device.castMode == CastMode.MIRROR ? R.string.ui_panel_mode_mirror
      : (device.castMode == CastMode.EXTEND ? R.string.ui_panel_mode_extend : R.string.ui_panel_mode_app);
    headerTitle.setText((device.name != null && !device.name.isEmpty() ? device.name : "") + " · " + context.getString(modeRes));
    headerTitle.setTextSize(13.5f);
    headerTitle.setTextColor(UiTheme.text(context));
    headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
    headerTitle.setSingleLine(true);
    headerTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
    titleCol.addView(headerTitle);

    headerSub = new TextView(context);
    headerSub.setText(buildLiveStatsLine());
    headerSub.setTextSize(10.5f);
    headerSub.setTextColor(UiTheme.textSecondary(context));
    headerSub.setSingleLine(true);
    headerSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
    LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    subLp.topMargin = UiTheme.dp(context, 2f);
    headerSub.setLayoutParams(subLp);
    headerSub.setVisibility(View.VISIBLE);
    titleCol.addView(headerSub);
    header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    // 头部右上角键盘切换按钮按要求移除显示（键盘模式功能本身保留；kbToggleBtn 保持 null 使状态同步方法安全空转）
    ImageView closeBtn = new ImageView(context);
    closeBtn.setImageResource(R.drawable.ui_ic_close);
    closeBtn.setColorFilter(UiTheme.textSecondary(context));
    closeBtn.setPadding(UiTheme.dp(context, 9f), UiTheme.dp(context, 9f), UiTheme.dp(context, 9f), UiTheme.dp(context, 9f));
    closeBtn.setBackground(UiTheme.rippleBorderless(UiTheme.color(context, R.color.ui_ripple_neutral)));
    closeBtn.setFocusable(false);
    closeBtn.setContentDescription(context.getString(R.string.ui_panel_close_menu));
    closeBtn.setOnClickListener(v -> listener.onClosePanel());
    header.addView(closeBtn, new LinearLayout.LayoutParams(UiTheme.dp(context, 36f), UiTheme.dp(context, 36f)));
    rootView.addView(header);

    addDivider(context);

    // ===== 磁贴构造（分组 1：窗口模式） =====
    LinearLayout groupWinBox = new LinearLayout(context);
    groupWinBox.setOrientation(LinearLayout.VERTICAL);
    groupWinBoxRef = groupWinBox;
    boolean isMirror = device.castMode == CastMode.MIRROR;
    if (!landscape) {
      addGroupLabel(groupWinBox, R.string.ui_panel_group_window,
        fullMode ? context.getString(R.string.ui_panel_current_full) : context.getString(R.string.ui_panel_current_small));
    }
    LinearLayout row1 = landscape ? addGridRow(groupWinBox) : addRow(groupWinBox, context);
    rowWinRef = row1;
    indepWinTile = addTile(context, row1, R.drawable.ui_ic_to_app,
      context.getString(R.string.ui_panel_indep_small), STYLE_NORMAL,
      () -> { if (indepWinAction != null) indepWinAction.run(); });
    indepWinTile.root.setVisibility(View.GONE);
    // 竖屏顺序：独立小窗(按需显示) / 切换小窗 / 转单应用(镜像) / 最小化 Mini / 关闭投屏
    addTile(context, row1, fullMode ? R.drawable.ui_ic_small_win : R.drawable.ui_ic_full_win,
      context.getString(fullMode ? R.string.ui_panel_small_win : R.string.ui_panel_full_win),
      STYLE_NORMAL, listener::onWindowSwitch);
    appTile = addTile(context, row1, R.drawable.ui_ic_to_app, context.getString(R.string.ui_panel_to_app),
      STYLE_ACCENT, listener::onToApp);
    appTile.root.setVisibility(isMirror ? View.VISIBLE : View.GONE);
    addTile(context, row1, R.drawable.ui_ic_minimize, context.getString(R.string.ui_panel_mini),
      STYLE_NORMAL, listener::onMini);
    addTile(context, row1, R.drawable.ui_ic_power, context.getString(R.string.ui_panel_close_cast),
      STYLE_DANGER, listener::onCloseCast);
    if (landscape) rearrangeToTwoColGrid(groupWinBox);
    if (!landscape) rootView.addView(groupWinBox);

    // ===== 分组 2：画面与设备 =====
    LinearLayout groupDevBox = new LinearLayout(context);
    groupDevBox.setOrientation(LinearLayout.VERTICAL);
    groupDevBoxRef = groupDevBox;
    String kbHint = context.getString(device.useLocalKeyboard ? R.string.ui_panel_kb_local : R.string.ui_panel_kb_remote);
    if (!landscape) addGroupLabel(groupDevBox, R.string.ui_panel_group_device, kbHint);
    LinearLayout row2 = landscape ? addGridRow(groupDevBox) : addRow(groupDevBox, context);
    rowDevRef = row2;
    addTile(context, row2, R.drawable.ui_ic_rotate, context.getString(R.string.ui_panel_rotate),
      STYLE_NORMAL, listener::onRotate);
    if (fullMode) {
      autoRotateTile = addTile(context, row2, R.drawable.ui_ic_auto_rotate, context.getString(R.string.ui_panel_auto_rotate),
        STYLE_NORMAL, listener::onToggleAutoRotate);
    } else {
      autoRotateTile = null;
    }
    addTile(context, row2, R.drawable.ui_ic_power, context.getString(R.string.ui_panel_power),
      STYLE_NORMAL, listener::onPower);
    lightTile = addTile(context, row2, R.drawable.ui_ic_sun, context.getString(R.string.ui_panel_light_off),
      STYLE_NORMAL, listener::onToggleLight);
    if (landscape) rearrangeToTwoColGrid(groupDevBox);
    if (!landscape) rootView.addView(groupDevBox);

    // ===== 分组 3：导航与应用 =====
    LinearLayout groupNavBox = new LinearLayout(context);
    groupNavBoxRef = groupNavBox;
    groupNavBox.setOrientation(LinearLayout.VERTICAL);
    if (!landscape) addGroupLabel(groupNavBox, R.string.ui_panel_group_nav, "");
    LinearLayout row3 = landscape ? addGridRow(groupNavBox) : addRow(groupNavBox, context);
    rowNavRef = row3;
    addTile(context, row3, R.drawable.ui_ic_back, context.getString(R.string.ui_panel_back),
      STYLE_NORMAL, listener::onNavBack);
    if (isMirror) {
      addTile(context, row3, R.drawable.ui_ic_home, context.getString(R.string.ui_panel_home),
        STYLE_NORMAL, listener::onNavHome);
      addTile(context, row3, R.drawable.ui_ic_recents, context.getString(R.string.ui_panel_recents),
        STYLE_NORMAL, listener::onNavRecents);
      navBarTile = addTile(context, row3, R.drawable.ui_ic_navbar, context.getString(R.string.ui_panel_hide_nav),
        STYLE_NORMAL, listener::onToggleNavBar);
    } else {
      navBarTile = addTile(context, row3, R.drawable.ui_ic_navbar, context.getString(R.string.ui_panel_hide_nav),
        STYLE_NORMAL, listener::onToggleNavBar);
      quickSwitchTile = addTile(context, row3, R.drawable.ui_ic_apps,
        context.getString(R.string.ui_panel_quick_switch), STYLE_ACCENT, listener::onQuickSwitchApp);
    }
    if (landscape) rearrangeToTwoColGrid(groupNavBox);

    if (!landscape) {
      rootView.addView(groupNavBox);
    } else {
      // 横屏：三段分段切换三个组容器（同一时刻只显示当前组，高度严格可控）
      UiSegmentedControl seg = new UiSegmentedControl(context);
      seg.setSegments(new String[]{
        context.getString(R.string.ui_land_tab_window),
        context.getString(R.string.ui_land_tab_device),
        context.getString(R.string.ui_land_tab_nav)
      });
      // 压缩横屏分段条高度为 34dp，适配 360px 左右的横屏高度
      for (int i = 0; i < seg.getChildCount(); i++) {
        android.view.View child = seg.getChildAt(i);
        if (child.getLayoutParams() instanceof LinearLayout.LayoutParams) {
          child.getLayoutParams().height = UiTheme.dp(context, 32f);
        }
      }
      seg.setPadding(UiTheme.dp(context, 3f), UiTheme.dp(context, 3f), UiTheme.dp(context, 3f), UiTheme.dp(context, 3f));
      LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      segLp.setMargins(UiTheme.dp(context, 10f), UiTheme.dp(context, 6f), UiTheme.dp(context, 10f), UiTheme.dp(context, 4f));
      seg.setLayoutParams(segLp);
      rootView.addView(seg);
      seg.setOnSelectedListener(idx -> {
        groupWinBox.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        groupDevBox.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        groupNavBox.setVisibility(idx == 2 && !navGroupHidden ? View.VISIBLE : View.GONE);
      });
      rootView.addView(groupWinBox);
      rootView.addView(groupDevBox);
      rootView.addView(groupNavBox);
      groupDevBox.setVisibility(View.GONE);
      groupNavBox.setVisibility(navGroupHidden ? View.GONE : View.GONE);
    }
    refreshAdaptiveWidth();

    // 面板 attach 时启动每秒实时统计刷新，detach（关闭/重建面板）时移除，不驻留后台帧开销
    rootView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
      @Override public void onViewAttachedToWindow(View v) {
        liveHandler.removeCallbacks(liveStatsRunnable);
        headerSub.setText(buildLiveStatsLine());
        liveHandler.postDelayed(liveStatsRunnable, 1000L);
      }
      @Override public void onViewDetachedFromWindow(View v) {
        liveHandler.removeCallbacks(liveStatsRunnable);
      }
    });
  }

  private final String appliedThemeSig;
  private Runnable onThemeChangeListener;
  private top.saymzx.easycontrol.app.client.tools.ClientController statsController;
  private final android.os.Handler liveHandler = new android.os.Handler(android.os.Looper.getMainLooper());
  private final Runnable liveStatsRunnable = new Runnable() {
    @Override public void run() {
      if (!isThemeUpToDate() && onThemeChangeListener != null) {
        liveHandler.removeCallbacks(this);
        Runnable cb = onThemeChangeListener;
        onThemeChangeListener = null;
        cb.run(); // 宿主原地重建面板，旧视图 detach 后回调自然移除
        return;
      }
      if (headerSub != null && rootView.isShown()) headerSub.setText(buildLiveStatsLine());
      liveHandler.postDelayed(this, 1000L);
    }
  };

  private static String currentThemeSig(Context c) {
    return (UiTheme.isAppNight(c) ? "night" : "light") + "|" + UiTheme.isOledActive(c);
  }

  /** 当前面板是否已是 App 最新主题（供打开菜单时同步兜底检查）。 */
  public boolean isThemeUpToDate() {
    return appliedThemeSig != null && appliedThemeSig.equals(currentThemeSig(context));
  }

  public void setOnThemeChangeListener(Runnable r) {
    this.onThemeChangeListener = r;
  }

  public void setStatsController(top.saymzx.easycontrol.app.client.tools.ClientController cc) {
    this.statsController = cc;
    if (headerSub != null) headerSub.setText(buildLiveStatsLine());
  }

  private String buildLiveStatsLine() {
    top.saymzx.easycontrol.app.client.tools.ClientController cc = statsController != null
      ? statsController : top.saymzx.easycontrol.app.client.Client.getClientController(panelDevice.uuid);
    int fps = cc != null ? cc.getLiveFps() : 0;
    double mbps = cc != null ? cc.getLiveBitrateMbps() : 0;
    String codec = cc != null ? cc.getLiveCodecDisplayLabel() : "H.264";
    boolean hw = cc == null || cc.isLiveHardwareDecoder();
    StringBuilder sb = new StringBuilder();
    sb.append(fps).append(" FPS · ").append(String.format(java.util.Locale.US, "%.1f", mbps)).append(" Mbps");
    sb.append(" · ").append(codec).append(" · ")
      .append(context.getString(hw ? R.string.ui_hud_hw : R.string.ui_hud_sw));
    long ping = top.saymzx.easycontrol.app.scrcpy.RemoteStats.getPingMs();
    if (ping >= 0) sb.append(" · ").append(ping).append("ms");
    return sb.toString();
  }

  public View getRootView() { return rootView; }

  public void setAutoRotateState(boolean enabled, Context context) {
    if (autoRotateTile == null) return;
    applyTileStyle(context, autoRotateTile, enabled ? STYLE_ACCENT : STYLE_NORMAL);
    autoRotateTile.root.setContentDescription(
      context.getString(enabled ? R.string.ui_panel_auto_rotate_on : R.string.ui_panel_auto_rotate_off));
  }

  public void setNavBarState(boolean shown, Context context) {
    if (navBarTile == null) return;
    applyTileStyle(context, navBarTile, !shown ? STYLE_ACCENT : STYLE_NORMAL);
    navBarTile.label.setText(context.getString(shown ? R.string.ui_panel_hide_nav : R.string.ui_panel_show_nav));
    navBarTile.root.setContentDescription(navBarTile.label.getText());
  }

  public void setLightState(boolean lightOn, Context context) {
    if (lightTile == null) return;
    applyTileStyle(context, lightTile, lightOn ? STYLE_NORMAL : STYLE_ACCENT);
    lightTile.label.setText(context.getString(lightOn ? R.string.ui_panel_light_off : R.string.ui_panel_light_on));
    lightTile.root.setContentDescription(lightTile.label.getText());
  }

  private void addDivider(Context context) {
    View d = new View(context);
    d.setBackgroundColor(UiTheme.divider(context));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.strokePx(context, 0.6f));
    lp.setMargins(UiTheme.dp(context, 14f), 0, UiTheme.dp(context, 14f), UiTheme.dp(context, 2f));
    d.setLayoutParams(lp);
    rootView.addView(d);
  }

  private TextView addGroupLabel(LinearLayout parent, int textRes, String rightHint) {
    LinearLayout wrap = new LinearLayout(context);
    wrap.setOrientation(LinearLayout.HORIZONTAL);
    wrap.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMargins(UiTheme.dp(context, 15f), UiTheme.dp(context, 9f), UiTheme.dp(context, 15f), UiTheme.dp(context, 3f));
    wrap.setLayoutParams(lp);
    TextView tv = new TextView(context);
    tv.setText(textRes);
    tv.setTextSize(11f);
    tv.setTypeface(Typeface.DEFAULT_BOLD);
    tv.setTextColor(UiTheme.textSecondary(context));
    tv.setSingleLine(true);
    groupLabels.add(tv);
    wrap.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    if (rightHint != null && !rightHint.isEmpty()) {
      TextView rh = new TextView(context);
      rh.setText(rightHint);
      rh.setTextSize(10.5f);
      rh.setTextColor(UiTheme.textTertiary(context));
      wrap.addView(rh);
    }
    parent.addView(wrap);
    return tv;
  }

  private LinearLayout addRow(LinearLayout parent, Context context) {
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.TOP);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMargins(UiTheme.dp(context, 6f), UiTheme.dp(context, 3f), UiTheme.dp(context, 6f), 0);
    row.setLayoutParams(lp);
    parent.addView(row);
    return row;
  }

  private LinearLayout addGridRow(LinearLayout parent) {
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMargins(UiTheme.dp(context, 7f), UiTheme.dp(context, 5f), UiTheme.dp(context, 7f), 0);
    row.setLayoutParams(lp);
    parent.addView(row);
    return row;
  }

  /** 横屏：将某组容器内按单行生成的磁贴重排为每行 2 个的横向网格（先从旧行 removeView 解绑）。 */
  private void rearrangeToTwoColGrid(LinearLayout groupBox) {
    List<View> tiles = new ArrayList<>();
    List<LinearLayout> oldRows = new ArrayList<>();
    for (int i = 0; i < groupBox.getChildCount(); i++) {
      if (!(groupBox.getChildAt(i) instanceof LinearLayout)) continue;
      LinearLayout row = (LinearLayout) groupBox.getChildAt(i);
      oldRows.add(row);
      for (int j = 0; j < row.getChildCount(); j++) tiles.add(row.getChildAt(j));
    }
    for (LinearLayout row : oldRows) row.removeAllViews();
    groupBox.removeAllViews();
    LinearLayout cur = null;
    int col = 0;
    for (View tile : tiles) {
      if (tile.getVisibility() != View.VISIBLE) continue;
      if (cur == null || col >= 2) {
        cur = addGridRow(groupBox);
        col = 0;
      }
      LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) tile.getLayoutParams();
      lp.setMargins(UiTheme.dp(context, 4f), 0, UiTheme.dp(context, 4f), 0);
      tile.setLayoutParams(lp);
      cur.addView(tile);
      col++;
    }
  }

  private TileRefs addTile(Context context, LinearLayout row, int iconRes, String label,
                           int style, Runnable action) {
    TileRefs refs = new TileRefs();
    LinearLayout tile = new LinearLayout(context);
    // 竖屏磁贴统一为正方形固定边长（宽=高，weight=0 不按剩余按钮拉伸，只剩 2~3 个按钮时也不会撑成大长条）
    final int squareSide = UiTheme.dp(context, 60f);
    tile.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
    tile.setGravity(landscape ? Gravity.CENTER_VERTICAL : Gravity.CENTER);
    tile.setFocusable(false);
    tile.setClickable(true);
    LinearLayout.LayoutParams lp;
    if (landscape) {
      lp = new LinearLayout.LayoutParams(0, UiTheme.dp(context, 50f), 1f);
      lp.setMargins(UiTheme.dp(context, 5f), 0, UiTheme.dp(context, 5f), UiTheme.dp(context, 2f));
    } else {
      lp = new LinearLayout.LayoutParams(squareSide, squareSide);
      lp.setMargins(UiTheme.dp(context, 4f), 0, UiTheme.dp(context, 4f), UiTheme.dp(context, 4f));
    }
    tile.setLayoutParams(lp);

    refs.iconBox = new FrameLayout(context);
    refs.icon = new ImageView(context);
    refs.icon.setImageResource(iconRes);
    int iconSize = UiTheme.dp(context, 20f);
    FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(iconSize, iconSize);
    iconLp.gravity = Gravity.CENTER;
    refs.icon.setLayoutParams(iconLp);
    refs.iconBox.addView(refs.icon);
    LinearLayout.LayoutParams boxLp;
    if (landscape) {
      boxLp = new LinearLayout.LayoutParams(UiTheme.dp(context, 24f), UiTheme.dp(context, 26f));
    } else {
      boxLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(context, 24f));
      boxLp.topMargin = 0;
    }
    refs.iconBox.setLayoutParams(boxLp);
    tile.addView(refs.iconBox);

    refs.label = new TextView(context);
    refs.label.setText(label);
    refs.label.setTextSize(landscape ? 12f : 10.5f);
    refs.label.setSingleLine(true);
    refs.label.setGravity(landscape ? Gravity.LEFT : Gravity.CENTER);
    LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
      landscape ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT,
      ViewGroup.LayoutParams.WRAP_CONTENT);
    labelLp.topMargin = landscape ? 0 : UiTheme.dp(context, 3f);
    if (landscape) labelLp.setMarginStart(UiTheme.dp(context, 8f));
    refs.label.setLayoutParams(labelLp);
    tile.addView(refs.label);

    refs.root = tile;
    if (landscape) {
      tile.setPadding(UiTheme.dp(context, 11f), 0, UiTheme.dp(context, 8f), 0);
    } else {
      tile.setPadding(0, 0, 0, 0);
    }
    applyTileStyle(context, refs, style);
    tile.setOnClickListener(v -> action.run());
    row.addView(tile);
    return refs;
  }

  private void applyTileStyle(Context context, TileRefs refs, int style) {
    context = this.context; // 始终使用建面板时的最新主题 Context，避免宿主传入旧 menuContext
    refs.style = style;
    UiButtons.applyPressFeedback(refs.root, 0.95f);
    if (style == STYLE_ACCENT) {
      refs.root.setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(context), UiTheme.dp(context, 14f),
        UiTheme.primaryBorder(context), UiTheme.strokePx(context, 1f), UiTheme.color(context, R.color.ui_ripple)));
      refs.iconBox.setBackground(null);
      refs.icon.setColorFilter(UiTheme.primaryText(context));
      refs.label.setTextColor(UiTheme.primaryText(context));
      refs.label.setTypeface(Typeface.DEFAULT_BOLD);
    } else if (style == STYLE_DANGER) {
      refs.root.setBackground(UiTheme.ripple(UiTheme.errorSoft(context), UiTheme.dp(context, 14f), 0x38EF4444));
      refs.iconBox.setBackground(null);
      refs.icon.setColorFilter(UiTheme.error(context));
      refs.label.setTextColor(UiTheme.error(context));
      refs.label.setTypeface(Typeface.DEFAULT_BOLD);
    } else {
      refs.root.setBackground(UiTheme.rippleStroke(UiTheme.surfaceSubtle(context), UiTheme.dp(context, 14f),
        UiTheme.divider(context), UiTheme.strokePx(context, 0.7f), UiTheme.color(context, R.color.ui_ripple_neutral)));
      refs.iconBox.setBackground(null);
      refs.icon.setColorFilter(UiTheme.text(context));
      refs.label.setTextColor(UiTheme.text(context));
      refs.label.setTypeface(Typeface.DEFAULT_BOLD);
    }
  }
}
