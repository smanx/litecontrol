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

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.CastMode;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 投屏内「带文字的分组悬浮卡片」菜单（P3）：
 * - 全屏 FullActivity 与小窗 SmallView 共用同一套分组面板。
 * - 分组：窗口模式 / 画面与设备 / 导航与应用；每个操作带线性图标 + 中文/英文文字标签。
 * - 保留模式显隐规则：
 *   1) 镜像显示首个「转单应用」，导航与应用行显示 返回/主页/最近任务/隐藏导航，不显示「快速切换」；
 *   2) 单应用与空扩展屏隐藏首个「转单应用」，导航与应用行显示 返回/隐藏导航/快速切换。
 * - 所有子控件 focusable=false，避免抢走 FullActivity 隐藏输入框的按键焦点。
 * - 关闭时必须由宿主把外层容器设为 GONE（本类只提供视图，不驻留后台帧开销）。
 */
public class CastControlPanel {
  private static final int STYLE_NORMAL = 0;
  private static final int STYLE_ACCENT = 1;
  private static final int STYLE_DANGER = 2;

  public interface Listener {
    void onToApp();

    void onMini();

    void onWindowSwitch(); // 全屏 -> 小窗；小窗 -> 全屏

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
  }

  private final LinearLayout rootView;
  private final TileRefs appTile;
  private ImageView kbToggleBtn;
  private Device panelDevice;

  public void updateKeyboardToggleState() {
    if (kbToggleBtn == null) return;
    Context c = kbToggleBtn.getContext();
    boolean local = panelDevice != null && panelDevice.useLocalKeyboard;
    kbToggleBtn.setColorFilter(local ? UiTheme.primary(c) : UiTheme.textSecondary(c));
    kbToggleBtn.setBackground(local
      ? UiTheme.round(UiTheme.primarySoft(c), UiTheme.dp(c, 8f))
      : UiTheme.rippleBorderless(UiTheme.color(c, R.color.ui_ripple_neutral)));
    kbToggleBtn.setContentDescription(c.getString(local ? R.string.ui_kb_desc_local : R.string.ui_kb_desc_remote));
  }
  private final TileRefs navBarTile;
  private final TileRefs lightTile;
  private TileRefs autoRotateTile;

  public CastControlPanel(Context context, Device device, boolean fullMode, Listener listener) {
    this.panelDevice = device;
    rootView = new LinearLayout(context);
    rootView.setOrientation(LinearLayout.VERTICAL);
    rootView.setBackground(UiTheme.roundStroke(UiTheme.surface(context), UiTheme.dp(context, 18f),
      UiTheme.divider(context), UiTheme.strokePx(context, 1f)));
    rootView.setElevation(UiTheme.dp(context, 16f));
    int width = UiTheme.dp(context, 268f);
    rootView.setLayoutParams(new LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT));
    rootView.setPadding(0, UiTheme.dp(context, 6f), 0, UiTheme.dp(context, 8f));
    rootView.setFocusable(false);
    rootView.setClickable(true); // 消费面板内空白区域点击，不透传到下层投屏

    // ===== 顶部小标题与关闭菜单按钮 =====
    LinearLayout header = new LinearLayout(context);
    header.setOrientation(LinearLayout.HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(UiTheme.dp(context, 14f), 0, UiTheme.dp(context, 6f), 0);
    header.setLayoutParams(new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(context, 34f)));

    TextView modeTitle = new TextView(context);
    int modeRes = device.castMode == CastMode.MIRROR ? R.string.ui_panel_mode_mirror
      : (device.castMode == CastMode.EXTEND ? R.string.ui_panel_mode_extend : R.string.ui_panel_mode_app);
    modeTitle.setText(modeRes);
    modeTitle.setTextSize(12f);
    modeTitle.setTextColor(UiTheme.textSecondary(context));
    modeTitle.setTypeface(Typeface.DEFAULT_BOLD);
    modeTitle.setSingleLine(true);
    header.addView(modeTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    ImageView closeBtn = new ImageView(context);
    closeBtn.setImageResource(R.drawable.ui_ic_close);
    closeBtn.setColorFilter(UiTheme.textSecondary(context));
    closeBtn.setPadding(UiTheme.dp(context, 7f), UiTheme.dp(context, 7f),
      UiTheme.dp(context, 7f), UiTheme.dp(context, 7f));
    closeBtn.setBackground(UiTheme.rippleBorderless(UiTheme.color(context, R.color.ui_ripple_neutral)));
    closeBtn.setFocusable(false);
    closeBtn.setContentDescription(context.getString(R.string.ui_panel_close_menu));
    // 标题栏右侧（关闭按钮左侧）键盘模式快捷切换图标：蓝色=本机键盘，灰=远端键盘（不占行、不破坏网格间距）
    kbToggleBtn = new ImageView(context);
    kbToggleBtn.setImageResource(R.drawable.ui_ic_keyboard);
    kbToggleBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    kbToggleBtn.setPadding(UiTheme.dp(context, 6f), UiTheme.dp(context, 6f),
      UiTheme.dp(context, 6f), UiTheme.dp(context, 6f));
    kbToggleBtn.setFocusable(false);
    LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(UiTheme.dp(context, 32f), UiTheme.dp(context, 30f));
    kbLp.setMarginEnd(UiTheme.dp(context, 2f));
    kbToggleBtn.setLayoutParams(kbLp);
    kbToggleBtn.setOnClickListener(v -> listener.onToggleLocalKeyboard());
    updateKeyboardToggleState();
    header.addView(kbToggleBtn, kbLp);

    closeBtn.setOnClickListener(v -> listener.onClosePanel());
    LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(UiTheme.dp(context, 30f), UiTheme.dp(context, 30f));
    closeLp.setMarginEnd(UiTheme.dp(context, 2f));
    header.addView(closeBtn, closeLp);
    rootView.addView(header);

    addDivider(context);

    // ===== 分组 1：窗口模式 =====
    addGroupLabel(context, R.string.ui_panel_group_window);
    LinearLayout row1 = addRow(context);
    boolean isMirror = device.castMode == CastMode.MIRROR;
    appTile = addTile(context, row1, R.drawable.ui_ic_to_app, context.getString(R.string.ui_panel_to_app),
      STYLE_ACCENT, listener::onToApp);
    appTile.root.setVisibility(isMirror ? View.VISIBLE : View.GONE);
    addTile(context, row1, R.drawable.ui_ic_minimize, context.getString(R.string.ui_panel_mini),
      STYLE_NORMAL, listener::onMini);
    addTile(context, row1, fullMode ? R.drawable.ui_ic_small_win : R.drawable.ui_ic_full_win,
      context.getString(fullMode ? R.string.ui_panel_small_win : R.string.ui_panel_full_win),
      STYLE_NORMAL, listener::onWindowSwitch);
    addTile(context, row1, R.drawable.ui_ic_close, context.getString(R.string.ui_panel_close_cast),
      STYLE_DANGER, listener::onCloseCast);

    // ===== 分组 2：画面与设备（一行图标磁贴） =====
    addGroupLabel(context, R.string.ui_panel_group_device);
    LinearLayout row2 = addRow(context);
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

    // ===== 分组 3：导航与应用（按投屏类型区分两套菜单） =====
    addGroupLabel(context, R.string.ui_panel_group_nav);
    LinearLayout row3 = addRow(context);
    addTile(context, row3, R.drawable.ui_ic_back, context.getString(R.string.ui_panel_back),
      STYLE_NORMAL, listener::onNavBack);
    if (isMirror) {
      // 镜像投屏：返回 / 主页 / 最近任务 / 隐藏导航（4 列网格对齐上方两行），不提供快速切换
      addTile(context, row3, R.drawable.ui_ic_home, context.getString(R.string.ui_panel_home),
        STYLE_NORMAL, listener::onNavHome);
      addTile(context, row3, R.drawable.ui_ic_recents, context.getString(R.string.ui_panel_recents),
        STYLE_NORMAL, listener::onNavRecents);
      navBarTile = addTile(context, row3, R.drawable.ui_ic_navbar, context.getString(R.string.ui_panel_hide_nav),
        STYLE_NORMAL, listener::onToggleNavBar);
    } else {
      // 扩展屏 / 单应用：返回 / 隐藏导航 / 快速切换
      navBarTile = addTile(context, row3, R.drawable.ui_ic_navbar, context.getString(R.string.ui_panel_hide_nav),
        STYLE_NORMAL, listener::onToggleNavBar);
      addTile(context, row3, R.drawable.ui_ic_apps,
        context.getString(R.string.ui_panel_quick_switch), STYLE_ACCENT, listener::onQuickSwitchApp);
    }
  }

  public View getRootView() { return rootView; }

  public void setAutoRotateState(boolean enabled, Context context) {
    if (autoRotateTile == null) return;
    applyTileStyle(context, autoRotateTile, enabled ? STYLE_ACCENT : STYLE_NORMAL);
    autoRotateTile.root.setContentDescription(
      context.getString(enabled ? R.string.ui_panel_auto_rotate_on : R.string.ui_panel_auto_rotate_off));
  }

  /** 同步导航栏当前显隐状态（shown=true 表示底部/侧边导航栏当前显示中，点击后隐藏）。 */
  public void setNavBarState(boolean shown, Context context) {
    if (navBarTile == null) return;
    applyTileStyle(context, navBarTile, !shown ? STYLE_ACCENT : STYLE_NORMAL);
    navBarTile.label.setText(context.getString(shown ? R.string.ui_panel_hide_nav : R.string.ui_panel_show_nav));
    navBarTile.root.setContentDescription(navBarTile.label.getText());
  }

  /** 同步背光状态（lightOn=true 表示当前背光亮，点击后关闭背光）。 */
  public void setLightState(boolean lightOn, Context context) {
    if (lightTile == null) return;
    applyTileStyle(context, lightTile, lightOn ? STYLE_NORMAL : STYLE_ACCENT);
    lightTile.label.setText(context.getString(lightOn ? R.string.ui_panel_light_off : R.string.ui_panel_light_on));
    lightTile.root.setContentDescription(lightTile.label.getText());
  }

  private void addDivider(Context context) {
    View d = new View(context);
    d.setBackgroundColor(UiTheme.divider(context));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.strokePx(context, 0.5f));
    lp.setMargins(UiTheme.dp(context, 14f), UiTheme.dp(context, 2f), UiTheme.dp(context, 14f), 0);
    d.setLayoutParams(lp);
    rootView.addView(d);
  }

  private void addGroupLabel(Context context, int textRes) {
    TextView tv = new TextView(context);
    tv.setText(textRes);
    tv.setTextSize(10.5f);
    tv.setTextColor(UiTheme.textSecondary(context));
    tv.setSingleLine(true);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMargins(UiTheme.dp(context, 14f), UiTheme.dp(context, 8f), UiTheme.dp(context, 14f), UiTheme.dp(context, 2f));
    tv.setLayoutParams(lp);
    rootView.addView(tv);
  }

  // 统一间距单位：12dp。tile 左右各 6dp、row 左右各 6dp，保证「相邻按钮间距」与「按钮到面板左右边框距离」都严格等于 12dp。
  private LinearLayout addRow(Context context) {
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.TOP);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMargins(UiTheme.dp(context, 6f), UiTheme.dp(context, 4f), UiTheme.dp(context, 6f), 0);
    row.setLayoutParams(lp);
    rootView.addView(row);
    return row;
  }

  private TileRefs addTile(Context context, LinearLayout row, int iconRes, String label,
                           int style, Runnable action) {
    TileRefs refs = new TileRefs();
    LinearLayout tile = new LinearLayout(context);
    tile.setOrientation(LinearLayout.VERTICAL);
    tile.setGravity(Gravity.CENTER_HORIZONTAL);
    tile.setFocusable(false);
    tile.setClickable(true);
    tile.setPadding(0, UiTheme.dp(context, 3f), 0, UiTheme.dp(context, 5f));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    lp.setMargins(UiTheme.dp(context, 6f), 0, UiTheme.dp(context, 6f), 0);
    tile.setLayoutParams(lp);

    refs.iconBox = new FrameLayout(context);
    refs.icon = new ImageView(context);
    refs.icon.setImageResource(iconRes);
    int iconSize = UiTheme.dp(context, 18f);
    FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(iconSize, iconSize);
    iconLp.gravity = Gravity.CENTER;
    refs.icon.setLayoutParams(iconLp);
    refs.iconBox.addView(refs.icon);
    // 色块宽度占满 tile 宽度（不再固定 32dp 居中留白导致视觉间距不一致），高度 38dp 圆角块
    LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(context, 38f));
    refs.iconBox.setLayoutParams(boxLp);
    tile.addView(refs.iconBox);

    refs.label = new TextView(context);
    refs.label.setText(label);
    refs.label.setTextSize(11f);
    refs.label.setSingleLine(true);
    refs.label.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    labelLp.topMargin = UiTheme.dp(context, 4f);
    refs.label.setLayoutParams(labelLp);
    tile.addView(refs.label);

    refs.root = tile;
    applyTileStyle(context, refs, style);
    tile.setOnClickListener(v -> action.run());
    row.addView(tile);
    return refs;
  }

  private void applyTileStyle(Context context, TileRefs refs, int style) {
    refs.root.setBackground(UiTheme.ripple(UiTheme.surface(context), UiTheme.dp(context, 10f),
      UiTheme.color(context, R.color.ui_ripple_neutral)));
    if (style == STYLE_ACCENT) {
      refs.iconBox.setBackground(UiTheme.round(UiTheme.primarySoft(context), UiTheme.dp(context, 10f)));
      refs.icon.setColorFilter(UiTheme.primary(context));
      refs.label.setTextColor(UiTheme.primary(context));
      refs.label.setTypeface(Typeface.DEFAULT_BOLD);
    } else if (style == STYLE_DANGER) {
      refs.iconBox.setBackground(UiTheme.round(0x14E5484D, UiTheme.dp(context, 10f)));
      refs.icon.setColorFilter(UiTheme.error(context));
      refs.label.setTextColor(UiTheme.error(context));
      refs.label.setTypeface(Typeface.DEFAULT);
    } else {
      refs.iconBox.setBackground(UiTheme.round(UiTheme.surfaceSubtle(context), UiTheme.dp(context, 10f)));
      refs.icon.setColorFilter(UiTheme.text(context));
      refs.label.setTextColor(UiTheme.text(context));
      refs.label.setTypeface(Typeface.DEFAULT);
    }
  }
}
