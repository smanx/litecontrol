package top.saymzx.easycontrol.app.console;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppStore;
import top.saymzx.easycontrol.app.helper.LauncherBridge;
import top.saymzx.easycontrol.app.ui.AppLetterIcon;
import top.saymzx.easycontrol.app.ui.UiScreen;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 添加窗口底部抽屉：
 * 左/上：设备 + 分类(收藏/最近/全部) + 搜索 + 应用网格；
 * 右/下：三态落位缩略图（蓝=选中保留、橙=将要加入、灰=未选中可点切换目标）+ 方向 + 方位；
 * 固定底栏：落位摘要 + 加入画布按钮。默认不预选任何应用。
 */
public class ConsoleAddSheet {

  public interface Host {
    ConsoleNode root();
    Map<String, ConsoleLayout.Rect> rects();
    int canvasW();
    int canvasH();
    String activeUid();
    List<Device> devices();
    boolean isAppRunning(String pkg, String deviceUuid);
    boolean isAppInCanvas(String pkg, String deviceUuid);
    void onTargetPicked(String uid);
    void onPreviewChanged(ConsoleTree.Preview preview, String appName);
    void onConfirm(String pkg, String appName, Device device, int dir, int side);
    void onCanvasMenu();
    void onDismiss();
  }

  private interface Pick {
    void on(int idx);
  }

  private static final class Seg extends LinearLayout {
    final TextView[] items;
    final boolean amber;
    final int itemH;
    final float textSp;
    int selected;
    Pick pick;

    Seg(Context c, String[] labels, int sel, boolean amber, Pick p, int itemHeightDp, float textSizeSp) {
      super(c);
      this.amber = amber;
      this.selected = sel;
      this.pick = p;
      this.itemH = itemHeightDp;
      this.textSp = textSizeSp;
      setOrientation(HORIZONTAL);
      setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 2));
      setBackground(UiTheme.round(UiTheme.surfaceSubtle(c), dp(c, 11)));
      items = new TextView[labels.length];
      for (int i = 0; i < labels.length; i++) {
        final int idx = i;
        TextView t = ConsoleUi.tv(c, labels[i], textSp, UiTheme.textSecondary(c), false);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        LayoutParams lp = new LayoutParams(0, dp(c, itemH), 1f);
        if (i > 0) lp.leftMargin = dp(c, 4);
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> {
          if (selected != idx) {
            selected = idx;
            render();
            if (pick != null) pick.on(idx);
          }
        });
        items[i] = t;
        addView(t);
      }
      render();
    }

    void setLabels(String[] labels) {
      for (int i = 0; i < items.length && i < labels.length; i++) items[i].setText(labels[i]);
    }

    void setSelected(int idx) {
      if (idx < 0 || idx >= items.length) return;
      selected = idx;
      render();
    }

    void render() {
      Context c = getContext();
      boolean night = UiTheme.isNight(c);
      for (int i = 0; i < items.length; i++) {
        boolean s = i == selected;
        TextView t = items[i];
        if (s) {
          // 选中态：仅加柔和主题色背景 + 描边 + 主色文字，不再用实心高饱和填充（避免看起来像主操作按钮）
          int bg = amber ? (night ? 0x33F59E0B : 0x26F59E0B) : UiTheme.primarySoft(c);
          int border = amber ? (night ? 0x99F59E0B : 0x66D97706) : UiTheme.primaryBorder(c);
          int ripple = amber ? 0x33F59E0B : UiTheme.color(c, R.color.ui_ripple);
          t.setBackground(UiTheme.rippleStroke(bg, dp(c, 9), border, UiTheme.strokePx(c, 1), ripple));
          t.setTextColor(amber ? (night ? 0xFFFCD34D : 0xFFB45309) : UiTheme.primaryText(c));
          t.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
          // 可点击未选中：带描边的实体按钮底色 + 涟漪，明确提示可点
          t.setBackground(UiTheme.rippleStroke(UiTheme.surface(c), dp(c, 9),
            UiTheme.divider(c), UiTheme.strokePx(c, 1), UiTheme.color(c, R.color.ui_ripple_neutral)));
          t.setTextColor(UiTheme.text(c));
          t.setTypeface(Typeface.DEFAULT);
        }
      }
    }
  }

  private static final class IconBox extends FrameLayout {
    final ImageView iv;
    final TextView letter;

    IconBox(Context c, int sizeDp) {
      super(c);
      int s = dp(c, sizeDp);
      iv = new ImageView(c);
      iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
      addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      letter = new TextView(c);
      letter.setGravity(Gravity.CENTER);
      addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    void apply(String pkg, String name) {
      AppLetterIcon.apply(iv, letter, this, pkg, name);
    }

    void applyBitmap(Bitmap bmp) {
      if (bmp == null || bmp.isRecycled()) return;
      iv.setImageTintList(null);
      iv.clearColorFilter();
      iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
      ViewGroup.LayoutParams lp = iv.getLayoutParams();
      if (lp != null) {
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        iv.setLayoutParams(lp);
      }
      AppLetterIcon.applyBitmap(iv, letter, this, bmp);
    }
  }

  private final Activity act;
  private final Host host;
  private final ViewGroup overlayHost;
  private boolean landscape;
  private boolean compactLandscape;
  private int builtHostW, builtHostH;
  private int gridCols = 4;

  private FrameLayout overlay;
  private LinearLayout sheet;

  private static final int MIN_EXTEND_SDK = 29; // Android 10 起支持 scrcpy new_display 虚拟屏
  private static final int SDK_UNKNOWN = Integer.MIN_VALUE;

  private final List<Device> devices = new ArrayList<>();
  private Device device;
  private String storeUuid = "";
  private final Map<String, Integer> sdkCache = new HashMap<>();
  private final Set<String> sdkQuerying = new HashSet<>();
  private String appsDeviceUuid = null;

  private final List<LauncherBridge.AppItem> allApps = new ArrayList<>();
  private final Map<String, String> nameOfPkg = new HashMap<>();
  private Set<String> favorites = new HashSet<>();
  private List<AppStore.RecentApp> recents = new ArrayList<>();
  private final Map<String, List<View[]>> iconRegistry = new HashMap<>();
  private boolean appsLoaded = false;
  private boolean iconsBusy = false;
  private boolean iconsAgain = false;

  private String tab = "fav";
  private String query = "";
  private String searchRaw = "";
  private String selectedPkg = null;
  private String selectedName = null;
  private int dir = ConsoleNode.DIR_V;
  private int side = 1; // 0=before(左/上), 1=after(右/下)
  private String targetUid;

  private LinearLayout devRow;
  private LinearLayout tabRow;
  private LinearLayout gridWrap;
  private ScrollView gridScroll;
  private EditText searchField;
  private final Map<String, LinearLayout> cellsByPkg = new HashMap<>();
  private final Map<String, TextView> nameLabels = new HashMap<>();
  private final Set<String> runningPkgs = new HashSet<>();
  private final Set<String> inCanvasPkgs = new HashSet<>();
  private final Set<String> previewIconRequested = new HashSet<>();
  private ConsoleMiniMapView miniMap;
  private Seg dirSeg, sideSeg;
  private FrameLayout footIcon;
  private IconBox footIconBox;
  private LinearLayout infoRow;
  private FrameLayout summarySlot;
  private TextView hintChip;
  private TextView footTitle, footDesc, confirmBtn;
  private boolean dismissed = false;

  public ConsoleAddSheet(Activity act, Host host, ViewGroup overlayHost) {
    this.act = act;
    this.host = host;
    this.overlayHost = overlayHost;
    devices.addAll(host.devices());
    for (Device d : devices) {
      if (d == null || d.uuid == null) continue;
      Integer cached = LauncherBridge.getCachedRemoteSdk(d);
      if (cached != null) sdkCache.put(d.uuid, cached);
    }
    Device firstSupported = preferredSupportedDevice();
    if (firstSupported != null) device = firstSupported;
    else if (!devices.isEmpty()) device = devices.get(0);
    targetUid = host.activeUid();
    build(true);
    for (Device d : devices) ensureSdk(d);
    if (isDeviceSupported(device)) loadApps();
    else {
      appsLoaded = true;
      renderGrid();
      refreshPreview();
    }
  }

  private int sdkOf(Device d) {
    if (d == null || d.uuid == null) return SDK_UNKNOWN;
    Integer cached = sdkCache.get(d.uuid);
    if (cached != null) return cached;
    Integer known = LauncherBridge.getCachedRemoteSdk(d);
    if (known != null) {
      sdkCache.put(d.uuid, known);
      return known;
    }
    return SDK_UNKNOWN;
  }

  private boolean isDeviceSupported(Device d) {
    return sdkOf(d) >= MIN_EXTEND_SDK;
  }

  /** 优先选择设备列表中第一台“确认支持扩展屏”的设备；若前面还有未检测完的设备则先等待，避免抢跑到后面的设备。 */
  private Device preferredSupportedDevice() {
    for (Device d : devices) {
      if (d == null) continue;
      int sdk = sdkOf(d);
      if (sdk >= MIN_EXTEND_SDK) return d;
      if (sdk == SDK_UNKNOWN) return null;
    }
    return null;
  }

  private boolean isCheckingDevices() {
    if (isDeviceSupported(device)) return false;
    for (Device d : devices) {
      int sdk = sdkOf(d);
      if (sdk == SDK_UNKNOWN) return true;
      if (sdk >= MIN_EXTEND_SDK) return false;
    }
    return false;
  }

  private void ensureSdk(final Device d) {
    if (d == null || d.uuid == null) return;
    if (sdkCache.containsKey(d.uuid) || sdkQuerying.contains(d.uuid)) return;
    sdkQuerying.add(d.uuid);
    final String uuid = d.uuid;
    LauncherBridge.queryRemoteSdk(d, sdk -> {
      sdkQuerying.remove(uuid);
      if (dismissed) return;
      sdkCache.put(uuid, sdk);
      boolean curSupported = isDeviceSupported(device);
      Device preferred = preferredSupportedDevice();

      if (!curSupported) {
        if (preferred != null) {
          boolean changed = device == null || !preferred.uuid.equals(device.uuid);
          if (changed) {
            device = preferred;
            selectedPkg = null;
            selectedName = null;
          }
          renderDeviceRow();
          loadApps();
          refreshPreview();
        } else {
          // 当前设备仍不支持/不可用，且前面没有已确认可用的设备：更新检测进度与禁用提示
          renderDeviceRow();
          renderGrid();
          refreshPreview();
        }
      } else {
        renderDeviceRow();
        // queryRemoteSdk 可能先从 SDK_MEM 命中并被 renderDeviceRow 提前写入 sdkCache，
        // 因此以该设备是否已真正触发过 loadApps 为准，避免停留在旧的“检测中”占位。
        if (device != null && device.uuid.equals(uuid) && !uuid.equals(appsDeviceUuid)) {
          loadApps();
          refreshPreview();
        }
      }
    });
  }

  private final Runnable pendingRebuild = new Runnable() {
    @Override public void run() {
      rebuildPosted = false;
      performRebuildNow();
    }
  };
  private boolean rebuildPosted = false;

  /** 宿主画布尺寸或横竖屏发生变化：合并到布局遍历结束后的单次异步重建，避免同步 remove/add 撞上一次 layout 导致 0×0 不测量。 */
  public void onHostGeometryChanged() {
    if (!isShowing()) return;
    if (rebuildPosted) return;
    rebuildPosted = true;
    overlayHost.post(pendingRebuild);
  }

  private void performRebuildNow() {
    if (!isShowing()) return;
    int hostW = hostWidth();
    int hostH = hostHeight();
    boolean land = UiScreen.isLandscape(act);
    float density = act.getResources().getDisplayMetrics().density;
    boolean curCompact = land && (hostH / Math.max(0.5f, density)) < 320f;
    if (land == landscape && curCompact == compactLandscape && hostW == builtHostW && hostH == builtHostH) {
      refreshPreview();
      return;
    }
    boolean searchWasFocused = searchField != null && searchField.hasFocus();
    int scrollY = gridScroll != null ? gridScroll.getScrollY() : 0;
    View old = overlay;
    overlay = null;
    if (old != null && old.getParent() instanceof ViewGroup) ((ViewGroup) old.getParent()).removeView(old);
    build(false);
    if (gridScroll != null) {
      final int sy = scrollY;
      gridScroll.post(() -> {
        if (gridScroll != null) gridScroll.setScrollY(sy);
      });
    }
    if (searchWasFocused && searchField != null) {
      searchField.post(() -> {
        if (searchField != null) {
          searchField.requestFocus();
          searchField.setSelection(searchField.length());
        }
      });
    }
  }

  private int hostWidth() {
    int w = overlayHost.getWidth();
    return w > 0 ? w : act.getResources().getDisplayMetrics().widthPixels;
  }

  private int hostHeight() {
    int h = overlayHost.getHeight();
    return h > 0 ? h : act.getResources().getDisplayMetrics().heightPixels;
  }

  private static int clampInt(int v, int min, int max) {
    return Math.max(min, Math.min(max, v));
  }

  /** 由外部指定初始拆分方向（从菜单「左右拆半 / 上下拆半」进入时使用）。 */
  public void setDir(int d) {
    dir = d == ConsoleNode.DIR_H ? ConsoleNode.DIR_H : ConsoleNode.DIR_V;
    if (dirSeg != null) dirSeg.setSelected(dir == ConsoleNode.DIR_H ? 1 : 0);
    refreshSideLabels();
    refreshPreview();
  }

  private static int dp(Context c, float v) {
    return UiTheme.dp(c, v);
  }

  private String s(int resId) {
    return act.getString(resId);
  }

  /* ---------------- build ---------------- */

  private void build(boolean initial) {
    Context c = act;
    landscape = UiScreen.isLandscape(act);
    int hostW = hostWidth();
    int hostH = hostHeight();
    float density = c.getResources().getDisplayMetrics().density;
    float hostWdp = hostW / Math.max(0.5f, density);
    float hostHdp = hostH / Math.max(0.5f, density);
    compactLandscape = landscape && hostHdp < 320f;

    int rightW = 0;
    if (landscape) {
      // 横屏右侧落位区：上方缩略预览 + 下方操作按钮上下排列，宽度只需容纳下方控件
      int ctrlColW = dp(c, compactLandscape ? 128 : 180);
      int padH = compactLandscape ? 8 : 12;
      int marginEnd = compactLandscape ? 8 : 12;
      rightW = ctrlColW + padH * 2 + marginEnd;
    }
    float leftAreaWdp = landscape ? (hostW - rightW) / Math.max(0.5f, density) - (compactLandscape ? 20 : 28) : hostWdp - 28f;
    gridCols = landscape
      ? clampInt((int) Math.floor(leftAreaWdp / (compactLandscape ? 72f : 112f)), 2, 5)
      : clampInt((int) Math.floor(leftAreaWdp / 84f), 4, 6);
    builtHostW = hostW;
    builtHostH = hostH;

    overlay = new FrameLayout(c);
    overlay.setClickable(true);
    View scrim = new View(c);
    scrim.setBackgroundColor(0x77000000);
    scrim.setOnClickListener(v -> dismiss());
    overlay.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    sheet = new LinearLayout(c);
    sheet.setOrientation(LinearLayout.VERTICAL);
    // 拦截弹框内部空白区域的触摸，避免穿透到下层遮罩导致弹框被关闭
    sheet.setClickable(true);
    sheet.setFocusable(true);
    boolean night = UiTheme.isNight(c);
    int sheetColor = night ? 0xE6162036 : 0xE6FFFFFF; // 90% 不透明度，微透背景
    int sheetH;
    FrameLayout.LayoutParams slp;
    if (landscape) {
      // 横屏：四周留边的居中悬浮卡片，不再是从底部顶满全宽的大抽屉
      int mH = dp(c, compactLandscape ? 6 : 10);
      int mV = dp(c, compactLandscape ? 6 : 10);
      sheetH = Math.max(dp(c, 170), hostH - mV * 2);
      sheet.setBackground(UiTheme.roundStroke(sheetColor, dp(c, 20), UiTheme.divider(c), UiTheme.strokePx(c, 1)));
      slp = new FrameLayout.LayoutParams(Math.max(dp(c, 240), hostW - mH * 2), sheetH, Gravity.CENTER);
    } else {
      // 竖屏：底部抽屉，顶部圆角 + 顶部小把手
      sheetH = clampInt((int) (hostH * 0.90f), dp(c, 320), hostH);
      sheet.setBackground(ConsoleUi.topRounded(sheetColor, dp(c, 24), UiTheme.divider(c), UiTheme.strokePx(c, 1)));
      slp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, sheetH, Gravity.BOTTOM);
    }
    sheet.setClipToOutline(true);
    overlay.addView(sheet, slp);

    if (!landscape) {
      LinearLayout grabRow = new LinearLayout(c);
      grabRow.setGravity(Gravity.CENTER);
      View bar = new View(c);
      bar.setBackground(UiTheme.round(UiTheme.divider(c), dp(c, 999)));
      grabRow.addView(bar, new LinearLayout.LayoutParams(dp(c, 34), dp(c, 4)));
      sheet.addView(grabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 12)));
    }

    // header：单行紧凑标题栏
    LinearLayout head = new LinearLayout(c);
    head.setOrientation(LinearLayout.HORIZONTAL);
    head.setGravity(Gravity.CENTER_VERTICAL);
    if (landscape) head.setPadding(dp(c, 14), dp(c, compactLandscape ? 4 : 7), dp(c, 10), dp(c, compactLandscape ? 3 : 5));
    else head.setPadding(dp(c, 16), dp(c, 2), dp(c, 12), dp(c, 8));
    TextView titleView = ConsoleUi.tv(c, s(R.string.console_add_sheet_title), landscape ? 15f : 16f, UiTheme.text(c), true);
    titleView.setSingleLine(true);
    head.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    // 画布管理入口：图标按钮（分栏画布图标），集中承载保存/加载画布、收编后台会话、恢复与关闭画布
    int headBtnH = landscape && compactLandscape ? 26 : 28;
    ImageView canvasBtn = new ImageView(c);
    canvasBtn.setImageResource(R.drawable.ui_ic_console);
    canvasBtn.setColorFilter(UiTheme.primary(c));
    canvasBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    canvasBtn.setPadding(dp(c, 5), dp(c, 5), dp(c, 5), dp(c, 5));
    canvasBtn.setContentDescription(s(R.string.console_canvas_manage));
    canvasBtn.setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(c), dp(c, headBtnH / 2f),
      UiTheme.primaryBorder(c), UiTheme.strokePx(c, 1), UiTheme.color(c, R.color.ui_ripple)));
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(c, headBtnH), dp(c, headBtnH));
    clp.rightMargin = dp(c, 8);
    canvasBtn.setOnClickListener(v -> {
      dismiss();
      host.onCanvasMenu();
    });
    head.addView(canvasBtn, clp);
    TextView close = ConsoleUi.tv(c, "✕", 13f, UiTheme.textSecondary(c), true);
    close.setGravity(Gravity.CENTER);
    close.setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(c), dp(c, 14), UiTheme.color(c, R.color.ui_ripple_neutral)));
    close.setOnClickListener(v -> dismiss());
    head.addView(close, new LinearLayout.LayoutParams(dp(c, headBtnH), dp(c, headBtnH)));
    sheet.addView(head);

    // body：竖屏仅放应用选择区，落位卡片固定在抽屉底部；横屏左右并排
    LinearLayout body = new LinearLayout(c);
    body.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
    sheet.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    // left: filters + app grid
    LinearLayout left = new LinearLayout(c);
    left.setOrientation(LinearLayout.VERTICAL);
    body.addView(left, landscape
      ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
      : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    int sidePad = landscape ? (compactLandscape ? 10 : 14) : 14;
    LinearLayout filters = new LinearLayout(c);
    filters.setOrientation(LinearLayout.VERTICAL);
    filters.setPadding(dp(c, sidePad), dp(c, landscape ? 0 : 2), dp(c, sidePad), dp(c, landscape ? 2 : 4));
    HorizontalScrollView hsv = new HorizontalScrollView(c);
    hsv.setHorizontalScrollBarEnabled(false);
    hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
    devRow = new LinearLayout(c);
    devRow.setOrientation(LinearLayout.HORIZONTAL);
    hsv.addView(devRow);
    filters.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, landscape && compactLandscape ? 24 : 28)));

    LinearLayout row2 = new LinearLayout(c);
    row2.setOrientation(LinearLayout.HORIZONTAL);
    row2.setGravity(Gravity.CENTER_VERTICAL);
    tabRow = new LinearLayout(c);
    tabRow.setOrientation(LinearLayout.HORIZONTAL);
    tabRow.setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 2));
    tabRow.setBackground(UiTheme.round(UiTheme.surfaceSubtle(c), dp(c, 10)));
    String[] tabKeys = {"fav", "recent", "all"};
    String[] tabLabels = {s(R.string.console_tab_fav), s(R.string.console_tab_recent), s(R.string.console_tab_all)};
    for (int i = 0; i < 3; i++) {
      final String key = tabKeys[i];
      TextView t = ConsoleUi.tv(c, tabLabels[i], landscape && compactLandscape ? 10.5f : 11.5f, UiTheme.textSecondary(c), false);
      t.setGravity(Gravity.CENTER);
      t.setSingleLine(true);
      t.setPadding(dp(c, landscape && compactLandscape ? 8 : 10), dp(c, 3), dp(c, landscape && compactLandscape ? 8 : 10), dp(c, 3));
      t.setTag(key);
      t.setOnClickListener(v -> {
        tab = key;
        renderTabs();
        renderGrid();
      });
      LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, landscape && compactLandscape ? 22 : 26));
      tabRow.addView(t, tlp);
    }
    row2.addView(tabRow);
    EditText search = new EditText(c);
    search.setHint(R.string.console_search_hint);
    search.setTextSize(11.5f);
    search.setSingleLine(true);
    search.setHintTextColor(UiTheme.textTertiary(c));
    search.setTextColor(UiTheme.text(c));
    search.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(c), dp(c, 9), UiTheme.divider(c), UiTheme.strokePx(c, 1)));
    search.setPadding(dp(c, 10), 0, dp(c, 8), 0);
    searchField = search;
    if (searchRaw != null && !searchRaw.isEmpty()) {
      search.setText(searchRaw);
      search.setSelection(search.getText().length());
    }
    search.addTextChangedListener(new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

      @Override public void afterTextChanged(Editable s) {
        searchRaw = s == null ? "" : s.toString();
        query = searchRaw.trim().toLowerCase();
        renderGrid();
      }
    });
    LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(0, dp(c, landscape && compactLandscape ? 28 : 32), 1f);
    slp2.leftMargin = dp(c, 8);
    row2.addView(search, slp2);
    LinearLayout.LayoutParams row2lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    row2lp.topMargin = dp(c, landscape && compactLandscape ? 4 : 6);
    filters.addView(row2, row2lp);
    left.addView(filters);

    gridScroll = new ScrollView(c);
    gridScroll.setVerticalScrollBarEnabled(false);
    gridScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
    gridWrap = new LinearLayout(c);
    gridWrap.setOrientation(LinearLayout.VERTICAL);
    gridWrap.setPadding(dp(c, sidePad - 4), dp(c, 2), dp(c, sidePad - 4), dp(c, 10));
    gridScroll.addView(gridWrap, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    left.addView(gridScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    int canvasW = Math.max(1, host.canvasW());
    int canvasH = Math.max(1, host.canvasH());
    float aspect = Math.max(0.1f, Math.min(10f, canvasW / (float) canvasH));

    if (landscape) {
      // 横屏右侧独立落位卡：顶部图例行，上方缩略预览，下方方向/方位/摘要/加入按钮（上下布局）
      int rightPadH = dp(c, compactLandscape ? 8 : 12);
      int rightPadV = dp(c, compactLandscape ? 4 : 9);
      int cardMarginEnd = dp(c, compactLandscape ? 8 : 12);
      int cardMarginBottom = dp(c, compactLandscape ? 8 : 12);
      LinearLayout right = new LinearLayout(c);
      right.setOrientation(LinearLayout.VERTICAL);
      right.setPadding(rightPadH, rightPadV, rightPadH, rightPadV);
      right.setBackground(UiTheme.round(UiTheme.surfaceSubtle(c), dp(c, 16)));
      LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
        rightW - cardMarginEnd, ViewGroup.LayoutParams.MATCH_PARENT);
      rlp.setMargins(0, 0, cardMarginEnd, cardMarginBottom);
      body.addView(right, rlp);

      LinearLayout legend = new LinearLayout(c);
      legend.setOrientation(LinearLayout.HORIZONTAL);
      legend.setGravity(Gravity.CENTER_VERTICAL);
      legend.addView(legendItem(0xFF2563EB, s(R.string.console_legend_sel)));
      legend.addView(legendItem(0xFFF59E0B, s(R.string.console_legend_new)));
      legend.addView(legendItem(0xFF64748B, s(R.string.console_legend_other_short)));
      LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, compactLandscape ? 15 : 18));
      llp.bottomMargin = dp(c, compactLandscape ? 2 : 4);
      right.addView(legend, llp);

      // 上：缩略预览（占满剩余弹性空间，内部按画布宽高比等比居中）
      miniMap = new ConsoleMiniMapView(c);
      miniMap.setListener(uid -> {
        host.onTargetPicked(uid);
        targetUid = uid;
        refreshPreview();
      });
      LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
      mlp.bottomMargin = dp(c, compactLandscape ? 4 : 8);
      right.addView(miniMap, mlp);

      // 下：方向 / 方位 / 摘要提示 / 加入按钮
      LinearLayout opsCol = new LinearLayout(c);
      opsCol.setOrientation(LinearLayout.VERTICAL);
      right.addView(opsCol, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

      int itemH = compactLandscape ? 20 : 28;
      int segH = itemH + 4;
      dirSeg = new Seg(c, dirSegLabels(), dir == ConsoleNode.DIR_H ? 1 : 0, false, idx -> {
        dir = idx == 0 ? ConsoleNode.DIR_V : ConsoleNode.DIR_H;
        refreshSideLabels();
        refreshPreview();
      }, itemH, compactLandscape ? 11f : 12f);
      opsCol.addView(labeledSegRow(R.string.console_dir_label, dirSeg, false, compactLandscape ? 10f : 10.5f, compactLandscape ? 42 : 48),
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, segH)));

      sideSeg = new Seg(c, sideSegLabels(), side, true, idx -> {
        side = idx;
        refreshPreview();
      }, itemH, compactLandscape ? 11f : 12f);
      LinearLayout.LayoutParams slpSeg = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, segH));
      slpSeg.topMargin = dp(c, compactLandscape ? 3 : 6);
      opsCol.addView(labeledSegRow(R.string.console_side_label, sideSeg, true, compactLandscape ? 10f : 10.5f, compactLandscape ? 42 : 48), slpSeg);

      buildSummaryAndConfirm(opsCol, compactLandscape ? 22 : 34, compactLandscape ? 28 : 36,
        compactLandscape ? 3 : 6, compactLandscape ? 18 : 26, compactLandscape);
    } else {
      // 竖屏底部落位卡：标题+图例一行；左等比竖向缩略图 + 右整宽对齐的方向/方位/提示条/按钮
      LinearLayout bottomPanel = new LinearLayout(c);
      bottomPanel.setOrientation(LinearLayout.VERTICAL);
      bottomPanel.setPadding(dp(c, 14), dp(c, 9), dp(c, 14), dp(c, 14));
      bottomPanel.setBackground(UiTheme.round(UiTheme.surfaceSubtle(c), dp(c, 20)));
      LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      blp.setMargins(dp(c, 10), 0, dp(c, 10), dp(c, 10));
      sheet.addView(bottomPanel, blp);

      LinearLayout topStrip = new LinearLayout(c);
      topStrip.setOrientation(LinearLayout.HORIZONTAL);
      topStrip.setGravity(Gravity.CENTER_VERTICAL);
      topStrip.addView(ConsoleUi.tv(c, s(R.string.console_minimap_title), 11.5f, UiTheme.text(c), true));
      TextView hint = ConsoleUi.tv(c, s(R.string.console_minimap_hint), 9.5f, UiTheme.textTertiary(c), false);
      LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      hlp.leftMargin = dp(c, 6);
      topStrip.addView(hint, hlp);
      View stripSp = new View(c);
      topStrip.addView(stripSp, new LinearLayout.LayoutParams(0, 1, 1f));

      LinearLayout legend = new LinearLayout(c);
      legend.setOrientation(LinearLayout.HORIZONTAL);
      legend.setGravity(Gravity.CENTER_VERTICAL);
      legend.addView(legendItem(0xFF2563EB, s(R.string.console_legend_sel)));
      legend.addView(legendItem(0xFFF59E0B, s(R.string.console_legend_new)));
      legend.addView(legendItem(0xFF64748B, s(R.string.console_legend_other_short)));
      topStrip.addView(legend);
      bottomPanel.addView(topStrip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 18)));

      LinearLayout row = new LinearLayout(c);
      row.setOrientation(LinearLayout.HORIZONTAL);
      LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 176));
      rowLp.topMargin = dp(c, 8);
      bottomPanel.addView(row, rowLp);

      // 竖向画布缩略图列宽按可用高度与画布宽高比计算，消除两侧黑边
      float rowHDp = 176f;
      int portraitMiniWDp = Math.round(Math.min(rowHDp - 4f, Math.max(64f, rowHDp * Math.min(aspect, 1.2f))));
      miniMap = new ConsoleMiniMapView(c);
      miniMap.setListener(uid -> {
        host.onTargetPicked(uid);
        targetUid = uid;
        refreshPreview();
      });
      LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(c, portraitMiniWDp), ViewGroup.LayoutParams.MATCH_PARENT);
      mlp.rightMargin = dp(c, 14);
      row.addView(miniMap, mlp);

      LinearLayout opsCol = new LinearLayout(c);
      opsCol.setOrientation(LinearLayout.VERTICAL);
      row.addView(opsCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

      dirSeg = new Seg(c, dirSegLabels(), dir == ConsoleNode.DIR_H ? 1 : 0, false, idx -> {
        dir = idx == 0 ? ConsoleNode.DIR_V : ConsoleNode.DIR_H;
        refreshSideLabels();
        refreshPreview();
      }, 27, 11.5f);
      opsCol.addView(labeledSegRow(R.string.console_dir_label, dirSeg, false, 10.5f, 52),
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 31)));

      sideSeg = new Seg(c, sideSegLabels(), side, true, idx -> {
        side = idx;
        refreshPreview();
      }, 27, 11.5f);
      LinearLayout.LayoutParams slpSeg = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 31));
      slpSeg.topMargin = dp(c, 7);
      opsCol.addView(labeledSegRow(R.string.console_side_label, sideSeg, true, 10.5f, 52), slpSeg);

      View flex = new View(c);
      opsCol.addView(flex, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

      buildSummaryAndConfirm(opsCol, 38, 40, 8, 28, false);
    }

    styleConfirm(false);
    renderDeviceRow();
    renderTabs();
    renderGrid();
    refreshPreview();

    overlayHost.addView(overlay, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    if (initial) {
      if (landscape) {
        sheet.setAlpha(0f);
        sheet.setScaleX(0.97f);
        sheet.setScaleY(0.97f);
        sheet.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start();
      } else {
        sheet.setTranslationY(sheetH);
        sheet.animate().translationY(0f).setDuration(240).start();
      }
    } else {
      sheet.setAlpha(1f);
      overlay.requestLayout();
    }
  }

  private int cellHeightDp() {
    return landscape ? (compactLandscape ? 38 : 44) : 84;
  }

  /** 提示条与应用摘要放在同一个固定高度槽位中叠放（整宽横幅样式，左右对齐），切换时按钮零位移。 */
  private void buildSummaryAndConfirm(LinearLayout parent, int slotHDp, int btnHDp,
                                      int slotTopMarginDp, int iconDp, boolean compact) {
    Context c = act;
    summarySlot = new FrameLayout(c);
    LinearLayout.LayoutParams sslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, slotHDp));
    sslp.topMargin = dp(c, slotTopMarginDp);
    parent.addView(summarySlot, sslp);

    hintChip = ConsoleUi.tv(c, s(R.string.console_add_footer_hint), compact ? 9f : 11f, UiTheme.primary(c), true);
    hintChip.setGravity(Gravity.CENTER);
    hintChip.setSingleLine(true);
    hintChip.setEllipsize(TextUtils.TruncateAt.END);
    hintChip.setPadding(dp(c, compact ? 4 : 8), 0, dp(c, compact ? 4 : 8), 0);
    hintChip.setBackground(UiTheme.roundStroke(UiTheme.primarySoft(c), dp(c, 10),
      UiTheme.primaryBorder(c), UiTheme.strokePx(c, 1)));
    summarySlot.addView(hintChip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    infoRow = new LinearLayout(c);
    infoRow.setOrientation(LinearLayout.HORIZONTAL);
    infoRow.setGravity(Gravity.CENTER_VERTICAL);
    infoRow.setPadding(dp(c, 8), dp(c, 2), dp(c, 8), dp(c, 2));
    infoRow.setBackground(UiTheme.roundStroke(UiTheme.surface(c), dp(c, 10), UiTheme.primaryBorder(c), UiTheme.strokePx(c, 1)));
    footIcon = new FrameLayout(c);
    footIconBox = new IconBox(c, iconDp);
    footIcon.addView(footIconBox, new FrameLayout.LayoutParams(dp(c, iconDp), dp(c, iconDp)));
    LinearLayout.LayoutParams filp = new LinearLayout.LayoutParams(dp(c, iconDp), dp(c, iconDp));
    filp.rightMargin = dp(c, 7);
    infoRow.addView(footIcon, filp);
    LinearLayout icol = new LinearLayout(c);
    icol.setOrientation(LinearLayout.VERTICAL);
    icol.setGravity(Gravity.CENTER_VERTICAL);
    footTitle = ConsoleUi.tv(c, "", compact ? 10.5f : 11.5f, UiTheme.text(c), true);
    footTitle.setSingleLine(true);
    footTitle.setEllipsize(TextUtils.TruncateAt.END);
    footDesc = ConsoleUi.tv(c, "", compact ? 8.5f : 9.5f, UiTheme.textSecondary(c), false);
    footDesc.setSingleLine(true);
    footDesc.setEllipsize(TextUtils.TruncateAt.END);
    icol.addView(footTitle);
    icol.addView(footDesc);
    if (compact) footDesc.setVisibility(View.GONE);
    infoRow.addView(icol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    infoRow.setVisibility(View.GONE);
    summarySlot.addView(infoRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    confirmBtn = ConsoleUi.tv(c, s(R.string.console_confirm_add), compact ? 12f : 13f, 0xFFFFFFFF, true);
    confirmBtn.setGravity(Gravity.CENTER);
    confirmBtn.setSingleLine(true);
    confirmBtn.setOnClickListener(v -> {
      if (device == null || !isDeviceSupported(device)) {
        if (device != null && !isCheckingDevices()) {
          Toast.makeText(act, s(R.string.console_device_no_extend_toast), Toast.LENGTH_SHORT).show();
        }
        return;
      }
      if (selectedPkg != null && device != null) {
        if (host.isAppInCanvas(selectedPkg, device.uuid)) {
          showInCanvasToast(selectedName == null ? selectedPkg : selectedName);
          selectedPkg = null;
          selectedName = null;
          renderGrid();
          refreshPreview();
          return;
        }
        host.onConfirm(selectedPkg, selectedName, device, dir, side);
      }
    });
    LinearLayout.LayoutParams pclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, btnHDp));
    pclp.topMargin = dp(c, compact ? 5 : 7);
    parent.addView(confirmBtn, pclp);
  }

  private View legendItem(int color, String text) {
    Context c = act;
    LinearLayout row = new LinearLayout(c);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    View dot = new View(c);
    dot.setBackground(UiTheme.round(color, dp(c, 2)));
    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(c, 6), dp(c, 6));
    dlp.rightMargin = dp(c, 3);
    row.addView(dot, dlp);
    row.addView(ConsoleUi.tv(c, text, 8.5f, UiTheme.textSecondary(c), false));
    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    rlp.rightMargin = dp(c, 7);
    row.setLayoutParams(rlp);
    return row;
  }

  /** 给分段控件加行首标签，明确区分「拆分方向」与「放置方位」两行布局选项。 */
  private LinearLayout labeledSegRow(int labelRes, Seg seg, boolean amber, float labelSp, int labelWDp) {
    Context c = act;
    LinearLayout row = new LinearLayout(c);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    boolean night = UiTheme.isNight(c);
    int labelColor = amber ? (night ? 0xFFFCD34D : 0xFFB45309) : UiTheme.primaryText(c);
    TextView label = ConsoleUi.tv(c, s(labelRes), labelSp, labelColor, true);
    label.setSingleLine(true);
    label.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams labLp = new LinearLayout.LayoutParams(dp(c, labelWDp), ViewGroup.LayoutParams.MATCH_PARENT);
    labLp.rightMargin = dp(c, 4);
    row.addView(label, labLp);
    row.addView(seg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
    return row;
  }

  private String[] dirSegLabels() {
    if (landscape) return new String[]{s(R.string.console_split_dir_v), s(R.string.console_split_dir_h)};
    return new String[]{s(R.string.console_dir_v), s(R.string.console_dir_h)};
  }

  private String[] sideSegLabels() {
    if (dir == ConsoleNode.DIR_H) {
      if (landscape) return new String[]{s(R.string.console_pos_top), s(R.string.console_pos_bottom)};
      return new String[]{s(R.string.console_side_top), s(R.string.console_side_bottom)};
    }
    if (landscape) return new String[]{s(R.string.console_pos_left), s(R.string.console_pos_right)};
    return new String[]{s(R.string.console_side_left), s(R.string.console_side_right)};
  }

  private void refreshSideLabels() {
    if (sideSeg != null) sideSeg.setLabels(sideSegLabels());
  }

  /* ---------------- device / apps ---------------- */

  private void renderDeviceRow() {
    Context c = act;
    devRow.removeAllViews();
    boolean compact = landscape && compactLandscape;
    int chipH = compact ? 24 : 28;
    float nameSp = compact ? 10f : 11f;
    for (Device d : devices) {
      if (d == null) continue;
      int sdk = sdkOf(d);
      boolean supported = sdk >= MIN_EXTEND_SDK;
      boolean sel = supported && device != null && d.uuid.equals(device.uuid);
      String label = d.name == null ? "" : d.name;
      int dotColor;
      if (supported) {
        dotColor = sel ? UiTheme.primary(c) : 0xFF22C55E;
      } else if (sdk == SDK_UNKNOWN) {
        label = label + " · " + s(R.string.console_device_checking_tag);
        dotColor = 0xFFF59E0B;
      } else if (sdk > 0) {
        label = label + " · " + s(R.string.console_device_no_extend_short);
        dotColor = UiTheme.textTertiary(c);
      } else {
        label = label + " · " + s(R.string.console_device_unavailable_tag);
        dotColor = UiTheme.textTertiary(c);
      }
      LinearLayout chip = new LinearLayout(c);
      chip.setOrientation(LinearLayout.HORIZONTAL);
      chip.setGravity(Gravity.CENTER_VERTICAL);
      chip.setPadding(dp(c, 9), 0, dp(c, 10), 0);
      chip.setAlpha(supported ? 1f : 0.78f);
      chip.setBackground(supported
        ? (sel
          ? UiTheme.rippleStroke(UiTheme.primarySoft(c), dp(c, 999), UiTheme.primaryBorder(c), UiTheme.strokePx(c, 1), UiTheme.color(c, R.color.ui_ripple))
          : UiTheme.ripple(UiTheme.surfaceSubtle(c), dp(c, 999), UiTheme.color(c, R.color.ui_ripple_neutral)))
        : UiTheme.roundStroke(UiTheme.surfaceSubtle(c), dp(c, 999), UiTheme.divider(c), UiTheme.strokePx(c, 1)));

      View dot = new View(c);
      dot.setBackground(UiTheme.round(dotColor, dp(c, 99)));
      LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(c, 6), dp(c, 6));
      dotLp.rightMargin = dp(c, 5);
      chip.addView(dot, dotLp);

      TextView tv = ConsoleUi.tv(c, label, nameSp,
        supported ? (sel ? UiTheme.primary(c) : UiTheme.textSecondary(c)) : UiTheme.textTertiary(c), supported && sel);
      tv.setSingleLine(true);
      chip.addView(tv);

      chip.setOnClickListener(v -> {
        if (!isDeviceSupported(d)) {
          if (sdkOf(d) != SDK_UNKNOWN) {
            Toast.makeText(act, s(R.string.console_device_no_extend_toast), Toast.LENGTH_SHORT).show();
          }
          return;
        }
        if (device == null || !d.uuid.equals(device.uuid)) {
          device = d;
          selectedPkg = null;
          selectedName = null;
          renderDeviceRow();
          loadApps();
          refreshPreview();
        }
      });
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, chipH));
      p.rightMargin = dp(c, 6);
      devRow.addView(chip, p);
    }
  }

  private void renderTabs() {
    Context c = act;
    for (int i = 0; i < tabRow.getChildCount(); i++) {
      TextView t = (TextView) tabRow.getChildAt(i);
      boolean sel = String.valueOf(t.getTag()).equals(tab);
      if (sel) {
        t.setBackground(UiTheme.ripple(UiTheme.surface(c), dp(c, 999), UiTheme.color(c, R.color.ui_ripple_neutral)));
        t.setTextColor(UiTheme.primary(c));
        t.setTypeface(Typeface.DEFAULT_BOLD);
      } else {
        t.setBackground(UiTheme.rippleBorderless(UiTheme.color(c, R.color.ui_ripple_neutral)));
        t.setTextColor(UiTheme.textSecondary(c));
        t.setTypeface(Typeface.DEFAULT);
      }
    }
  }

  private void loadApps() {
    if (device == null || !isDeviceSupported(device)) {
      appsDeviceUuid = null;
      allApps.clear();
      favorites = new HashSet<>();
      recents = new ArrayList<>();
      appsLoaded = true;
      renderGrid();
      refreshPreview();
      return;
    }
    appsDeviceUuid = device.uuid;
    storeUuid = device.getOriginUuid();
    favorites = AppStore.getFavorites(storeUuid);
    recents = new ArrayList<>(AppStore.getRecents(storeUuid));
    // 没有收藏时默认展示「全部」，避免打开抽屉就是空列表
    if (favorites.isEmpty() && "fav".equals(tab)) {
      tab = "all";
      renderTabs();
    }
    for (AppStore.RecentApp r : recents) {
      if (r.name != null && !r.name.isEmpty()) nameOfPkg.put(r.pkg, r.name);
    }
    appsLoaded = false;
    renderGrid();
    final Device dev = device;
    LauncherBridge.loadLauncherApps(dev, false, apps -> {
      if (device == null || !dev.uuid.equals(device.uuid)) return;
      if (apps != null) {
        allApps.clear();
        allApps.addAll(apps);
        for (LauncherBridge.AppItem a : apps) nameOfPkg.put(a.pkg, a.name);
      }
      appsLoaded = true;
      renderGrid();
      if (overlay != null) refreshPreview();
    });
  }

  private List<LauncherBridge.AppItem> visibleApps() {
    List<LauncherBridge.AppItem> out = new ArrayList<>();
    if ("fav".equals(tab)) {
      for (String pkg : favorites) {
        String nm = nameOfPkg.get(pkg);
        if (nm == null || nm.isEmpty()) nm = pkg;
        out.add(new LauncherBridge.AppItem(pkg, nm, ""));
      }
    } else if ("recent".equals(tab)) {
      for (AppStore.RecentApp r : recents) {
        String nm = (r.name == null || r.name.isEmpty()) ? nameOfPkg.get(r.pkg) : r.name;
        if (nm == null || nm.isEmpty()) nm = r.pkg;
        out.add(new LauncherBridge.AppItem(r.pkg, nm, ""));
      }
    } else {
      out.addAll(allApps);
    }
    if (query.isEmpty()) return out;
    List<LauncherBridge.AppItem> filtered = new ArrayList<>();
    for (LauncherBridge.AppItem a : out) {
      String nm = a.name == null ? "" : a.name.toLowerCase();
      String pk = a.pkg == null ? "" : a.pkg.toLowerCase();
      if (nm.contains(query) || pk.contains(query)) filtered.add(a);
    }
    return filtered;
  }

  private void renderUnsupportedGrid(Context c) {
    boolean checking = isCheckingDevices();
    LinearLayout card = new LinearLayout(c);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setGravity(Gravity.CENTER_HORIZONTAL);
    card.setPadding(dp(c, 18), dp(c, 22), dp(c, 18), dp(c, 22));
    card.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(c), dp(c, 16),
      UiTheme.divider(c), UiTheme.strokePx(c, 1)));

    TextView badge = ConsoleUi.tv(c,
      s(checking ? R.string.console_device_checking_tag : R.string.console_no_extend_device_badge),
      9.5f, checking ? UiTheme.primary(c) : UiTheme.error(c), true);
    badge.setGravity(Gravity.CENTER);
    badge.setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 4));
    badge.setBackground(UiTheme.round(checking ? UiTheme.primarySoft(c) : UiTheme.errorSoft(c), dp(c, 999)));
    card.addView(badge);

    TextView title = ConsoleUi.tv(c,
      s(checking ? R.string.console_device_checking : R.string.console_no_extend_device),
      14f, UiTheme.text(c), true);
    title.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    tlp.topMargin = dp(c, 12);
    card.addView(title, tlp);

    TextView desc = ConsoleUi.tv(c,
      s(checking ? R.string.console_device_checking_sub : R.string.console_no_extend_device_sub),
      11f, UiTheme.textSecondary(c), false);
    desc.setGravity(Gravity.CENTER);
    desc.setLineSpacing(dp(c, 2), 1f);
    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    dlp.topMargin = dp(c, 8);
    card.addView(desc, dlp);

    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    clp.topMargin = dp(c, 10);
    gridWrap.addView(card, clp);
  }

  private void renderGrid() {
    Context c = act;
    gridWrap.removeAllViews();
    cellsByPkg.clear();
    nameLabels.clear();
    iconRegistry.clear();
    runningPkgs.clear();
    inCanvasPkgs.clear();
    if (!isDeviceSupported(device)) {
      selectedPkg = null;
      selectedName = null;
      renderUnsupportedGrid(c);
      return;
    }
    if (!appsLoaded) {
      TextView t = ConsoleUi.tv(c, s(R.string.console_apps_loading), 12.5f, UiTheme.textTertiary(c), false);
      t.setGravity(Gravity.CENTER);
      t.setPadding(0, dp(c, 30), 0, dp(c, 30));
      gridWrap.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      return;
    }
    List<LauncherBridge.AppItem> list = visibleApps();
    if (device != null) {
      for (LauncherBridge.AppItem item : list) {
        if (host.isAppInCanvas(item.pkg, device.uuid)) {
          inCanvasPkgs.add(item.pkg);
        } else if (host.isAppRunning(item.pkg, device.uuid)) {
          runningPkgs.add(item.pkg);
        }
      }
    }
    boolean clearedRunningSelection = false;
    if (selectedPkg != null && inCanvasPkgs.contains(selectedPkg)) {
      selectedPkg = null;
      selectedName = null;
      clearedRunningSelection = true;
    }
    if (list.isEmpty()) {
      String msg = "fav".equals(tab) && query.isEmpty() ? s(R.string.console_fav_empty) : s(R.string.console_apps_empty);
      TextView t = ConsoleUi.tv(c, msg, 12.5f, UiTheme.textTertiary(c), false);
      t.setGravity(Gravity.CENTER);
      t.setPadding(0, dp(c, 30), 0, dp(c, 30));
      gridWrap.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      return;
    }
    int cols = gridCols;
    LinearLayout row = null;
    int count = 0;
    for (LauncherBridge.AppItem item : list) {
      if (row == null) {
        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(c, landscape ? 2 : 4);
        gridWrap.addView(row, rlp);
      }
      LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(c, cellHeightDp()), 1f);
      clp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
      row.addView(appCell(item), clp);
      count++;
      if (count % cols == 0) row = null;
    }
    if (row != null) {
      int rem = count % cols;
      for (int i = rem; i < cols; i++) {
        LinearLayout.LayoutParams fillLp = new LinearLayout.LayoutParams(0, 1, 1f);
        fillLp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
        row.addView(new View(c), fillLp);
      }
    }
    requestIcons(list);
    if (clearedRunningSelection && overlay != null) refreshPreview();
  }

  private Bitmap previewIcon(String pkg) {
    if (device == null || pkg == null || pkg.isEmpty()) return null;
    Bitmap b = LauncherBridge.getCachedIconSync(device, pkg);
    if (b != null) return b;
    requestPreviewIcon(device, pkg);
    return null;
  }

  private void requestPreviewIcon(final Device dev, final String pkg) {
    if (dev == null || pkg == null || pkg.isEmpty()) return;
    final String key = dev.getOriginUuid() + "|" + pkg;
    if (previewIconRequested.contains(key)) return;
    LauncherBridge.AppItem item = null;
    for (LauncherBridge.AppItem a : allApps) {
      if (a != null && pkg.equals(a.pkg)) { item = a; break; }
    }
    if (item == null) {
      List<LauncherBridge.AppItem> cached = LauncherBridge.getCachedApps(dev.getOriginUuid());
      if (cached != null) {
        for (LauncherBridge.AppItem a : cached) {
          if (a != null && pkg.equals(a.pkg)) { item = a; break; }
        }
      }
    }
    if (item == null) return;
    previewIconRequested.add(key);
    final LauncherBridge.AppItem fitem = item;
    final String fdevUuid = dev.uuid;
    LauncherBridge.fetchIconsForItems(dev, java.util.Collections.singletonList(fitem), icons -> {
      if (icons == null || icons.get(pkg) == null) return;
      if (dismissed || overlay == null || device == null || !fdevUuid.equals(device.uuid)) return;
      refreshPreview();
    });
  }

  private View appCell(LauncherBridge.AppItem item) {
    Context c = act;
    final boolean inCanvas = inCanvasPkgs.contains(item.pkg);
    final boolean running = !inCanvas && runningPkgs.contains(item.pkg);
    LinearLayout cell = new LinearLayout(c);
    cell.setGravity(landscape ? Gravity.CENTER_VERTICAL : Gravity.CENTER_HORIZONTAL);

    int iconDp = landscape ? (compactLandscape ? 21 : 28) : 38;
    IconBox ib = new IconBox(c, iconDp);
    ib.apply(item.pkg, item.name);

    TextView name = ConsoleUi.tv(c, item.name == null ? item.pkg : item.name,
      landscape && compactLandscape ? 10.5f : 11f, UiTheme.text(c), false);
    name.setSingleLine(true);
    name.setEllipsize(TextUtils.TruncateAt.END);
    nameLabels.put(item.pkg, name);

    String tagText = inCanvas ? s(R.string.console_app_in_canvas) : (running ? s(R.string.console_app_running) : null);
    if (landscape) {
      // 横屏：图标在左、名称（及状态标签）在右的横向紧凑格子
      cell.setOrientation(LinearLayout.HORIZONTAL);
      cell.setPadding(dp(c, compactLandscape ? 3 : 6), dp(c, 2), dp(c, compactLandscape ? 3 : 6), dp(c, 2));
      LinearLayout.LayoutParams ibLp = new LinearLayout.LayoutParams(dp(c, iconDp), dp(c, iconDp));
      ibLp.rightMargin = dp(c, compactLandscape ? 4 : 6);
      FrameLayout ibWrap = new FrameLayout(c);
      ibWrap.addView(ib, new FrameLayout.LayoutParams(dp(c, iconDp), dp(c, iconDp), Gravity.CENTER));
      if (tagText != null) {
        View dot = new View(c);
        dot.setBackground(UiTheme.round(inCanvas ? UiTheme.textTertiary(c) : UiTheme.success(c), dp(c, 99)));
        ibWrap.addView(dot, new FrameLayout.LayoutParams(dp(c, 7), dp(c, 7), Gravity.TOP | Gravity.END));
      }
      cell.addView(ibWrap, ibLp);
      LinearLayout col = new LinearLayout(c);
      col.setOrientation(LinearLayout.VERTICAL);
      col.setGravity(Gravity.CENTER_VERTICAL);
      col.addView(name);
      if (tagText != null) {
        TextView tag = ConsoleUi.tv(c, tagText, 8f, inCanvas ? UiTheme.textTertiary(c) : UiTheme.success(c), true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(c, 1);
        col.addView(tag, tlp);
      }
      cell.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    } else {
      // 竖屏：固定行高的纵向格子；状态角标叠在图标下沿
      cell.setOrientation(LinearLayout.VERTICAL);
      cell.setPadding(dp(c, 3), dp(c, 7), dp(c, 3), dp(c, 4));
      FrameLayout iconWrap = new FrameLayout(c);
      iconWrap.addView(ib, new FrameLayout.LayoutParams(dp(c, iconDp), dp(c, iconDp), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
      if (tagText != null) {
        TextView badge = ConsoleUi.tv(c, tagText, 8f, 0xFFFFFFFF, true);
        badge.setGravity(Gravity.CENTER);
        badge.setPadding(dp(c, 4), 0, dp(c, 4), 0);
        badge.setBackground(UiTheme.round(inCanvas ? 0xD9334155 : 0xD9159D62, dp(c, 99)));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 13), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        iconWrap.addView(badge, blp);
      }
      cell.addView(iconWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 44)));
      name.setGravity(Gravity.CENTER);
      name.setMaxWidth(dp(c, 92));
      LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      nlp.topMargin = dp(c, 4);
      cell.addView(name, nlp);
    }

    cell.setOnClickListener(v -> {
      if (inCanvasPkgs.contains(item.pkg) || host.isAppInCanvas(item.pkg, device == null ? "" : device.uuid)) {
        if (!inCanvasPkgs.contains(item.pkg)) renderGrid();
        showInCanvasToast(item.name == null || item.name.isEmpty() ? item.pkg : item.name);
        return;
      }
      selectApp(item.pkg, item.name);
    });
    cellsByPkg.put(item.pkg, cell);
    List<View[]> reg = iconRegistry.get(item.pkg);
    if (reg == null) {
      reg = new ArrayList<>();
      iconRegistry.put(item.pkg, reg);
    }
    reg.add(new View[]{ib.iv, ib.letter, ib, cell});
    Bitmap cached = LauncherBridge.getCachedIconSync(device, item.pkg);
    if (cached != null) ib.applyBitmap(cached);
    if (inCanvas) ib.setAlpha(0.45f);
    styleCell(cell, item.pkg.equals(selectedPkg), inCanvas);
    return cell;
  }

  private void styleCell(LinearLayout cell, boolean selected, boolean inCanvas) {
    Context c = act;
    if (inCanvas) {
      cell.setBackground(UiTheme.round(UiTheme.surfaceSubtle(c), dp(c, 12)));
      cell.setAlpha(0.72f);
    } else if (selected) {
      cell.setAlpha(1f);
      cell.setBackground(UiTheme.rippleStroke(UiTheme.primarySoft(c), dp(c, 12), UiTheme.primary(c),
        UiTheme.strokePx(c, 1.4f), UiTheme.color(c, R.color.ui_ripple)));
    } else {
      cell.setAlpha(1f);
      cell.setBackground(UiTheme.ripple(0x00000000, dp(c, 12), UiTheme.color(c, R.color.ui_ripple_neutral)));
    }
    for (Map.Entry<String, TextView> e : nameLabels.entrySet()) {
      if (cellsByPkg.get(e.getKey()) == cell) {
        TextView name = e.getValue();
        name.setTextColor(inCanvas ? UiTheme.textTertiary(c) : (selected ? UiTheme.primary(c) : UiTheme.text(c)));
        name.setTypeface(!inCanvas && selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        break;
      }
    }
  }

  private void showInCanvasToast(String appName) {
    Toast.makeText(act, s(R.string.console_app_in_canvas_toast_fmt).replace("%1$s", appName == null ? "" : appName),
      Toast.LENGTH_SHORT).show();
  }

  private void requestIcons(List<LauncherBridge.AppItem> list) {
    if (device == null || list == null || list.isEmpty()) return;
    if (iconsBusy) {
      iconsAgain = true;
      return;
    }
    iconsBusy = true;
    LauncherBridge.fetchIconsForItems(device, list, icons -> {
      iconsBusy = false;
      if (icons != null) {
        for (Map.Entry<String, Bitmap> e : icons.entrySet()) {
          List<View[]> reg = iconRegistry.get(e.getKey());
          if (reg == null) continue;
          for (View[] arr : reg) {
            if (arr == null || arr.length < 3 || arr[2].getParent() == null) continue;
            ((IconBox) arr[2]).applyBitmap(e.getValue());
          }
        }
      }
      if (iconsAgain) {
        iconsAgain = false;
        requestIcons(visibleApps());
      }
      if (overlay != null) refreshPreview();
    });
  }

  private void selectApp(String pkg, String name) {
    if (pkg == null) return;
    if (!isDeviceSupported(device)) {
      if (!isCheckingDevices()) Toast.makeText(act, s(R.string.console_device_no_extend_toast), Toast.LENGTH_SHORT).show();
      return;
    }
    if (device != null && host.isAppInCanvas(pkg, device.uuid)) {
      if (!inCanvasPkgs.contains(pkg)) renderGrid();
      showInCanvasToast(name == null || name.isEmpty() ? pkg : name);
      return;
    }
    selectedPkg = pkg;
    selectedName = name == null || name.isEmpty() ? pkg : name;
    for (Map.Entry<String, LinearLayout> e : cellsByPkg.entrySet()) {
      styleCell(e.getValue(), e.getKey().equals(pkg), inCanvasPkgs.contains(e.getKey()));
    }
    refreshPreview();
  }

  /* ---------------- preview / footer ---------------- */

  private ConsoleNode targetLeaf() {
    ConsoleNode root = host.root();
    if (root == null) return null;
    ConsoleNode t = ConsoleTree.findLeaf(root, targetUid);
    if (t == null) t = ConsoleTree.findLeaf(root, host.activeUid());
    if (t == null) t = ConsoleTree.firstLeaf(root);
    if (t != null) targetUid = t.uid;
    return t;
  }

  private String posText() {
    if (dir == ConsoleNode.DIR_H) return side == 0 ? s(R.string.console_pos_top) : s(R.string.console_pos_bottom);
    return side == 0 ? s(R.string.console_pos_left) : s(R.string.console_pos_right);
  }

  private String sideTextFull() {
    if (dir == ConsoleNode.DIR_H) return side == 0 ? s(R.string.console_side_top) : s(R.string.console_side_bottom);
    return side == 0 ? s(R.string.console_side_left) : s(R.string.console_side_right);
  }

  private static String shortName(String name) {
    if (name == null) return "";
    return name.length() > 4 ? name.substring(0, 4) : name;
  }

  public void refreshPreview() {
    if (overlay == null) return;
    ConsoleNode root = host.root();
    ConsoleNode t = targetLeaf();
    ConsoleTree.Preview p = ConsoleTree.computePreview(root, host.rects(), targetUid, dir, side, host.canvasW(), host.canvasH());

    List<ConsoleMiniMapView.Cell> cells = new ArrayList<>();
    if (p.oldRect != null) {
      ConsoleMiniMapView.Cell c = new ConsoleMiniMapView.Cell();
      c.x = p.oldRect.x;
      c.y = p.oldRect.y;
      c.w = p.oldRect.w;
      c.h = p.oldRect.h;
      c.state = ConsoleMiniMapView.STATE_SEL;
      c.icon = previewIcon(t != null ? t.pkg : null);
      c.label = t != null ? t.appName : "";
      cells.add(c);
    }
    if (p.newRect != null) {
      ConsoleMiniMapView.Cell c = new ConsoleMiniMapView.Cell();
      c.x = p.newRect.x;
      c.y = p.newRect.y;
      c.w = p.newRect.w;
      c.h = p.newRect.h;
      c.state = ConsoleMiniMapView.STATE_NEW;
      if (selectedPkg != null) {
        c.icon = previewIcon(selectedPkg);
        c.label = selectedName;
      } else {
        c.plus = true;
      }
      cells.add(c);
    }
    for (ConsoleTree.OtherCell oc : p.others) {
      if (oc.rect == null) continue;
      ConsoleMiniMapView.Cell c = new ConsoleMiniMapView.Cell();
      c.x = oc.rect.x;
      c.y = oc.rect.y;
      c.w = oc.rect.w;
      c.h = oc.rect.h;
      c.state = ConsoleMiniMapView.STATE_OTHER;
      c.uid = oc.uid;
      ConsoleNode ol = ConsoleTree.findLeaf(root, oc.uid);
      c.icon = previewIcon(ol != null ? ol.pkg : null);
      c.label = oc.appName;
      cells.add(c);
    }
    miniMap.setData(host.canvasW(), host.canvasH(), cells);

    // footer
    if (!isDeviceSupported(device)) {
      selectedPkg = null;
      selectedName = null;
      boolean checking = isCheckingDevices();
      hintChip.setText(checking ? R.string.console_device_checking : R.string.console_no_extend_device_footer);
      hintChip.setVisibility(View.VISIBLE);
      infoRow.setVisibility(View.GONE);
      styleConfirm(false);
      host.onPreviewChanged(p, null);
      return;
    }
    String pos = sideTextFull();
    if (selectedPkg == null) {
      hintChip.setText(R.string.console_add_footer_hint);
      hintChip.setVisibility(View.VISIBLE);
      infoRow.setVisibility(View.GONE);
      styleConfirm(false);
    } else {
      hintChip.setVisibility(View.GONE);
      infoRow.setVisibility(View.VISIBLE);
      footTitle.setText((landscape && compactLandscape) ? selectedName : selectedName + " · " + pos);
      if (t != null) {
        String dirTxt = dir == ConsoleNode.DIR_H ? s(R.string.console_split_dir_h) : s(R.string.console_split_dir_v);
        footDesc.setText(s(R.string.console_split_desc_fmt)
          .replace("%1$s", t.appName == null ? "" : t.appName)
          .replace("%2$s", dirTxt)
          .replace("%3$s", pos));
      } else {
        footDesc.setText(s(R.string.console_full_desc_fmt).replace("%1$s", device == null ? "" : device.name));
      }
      footIconBox.setVisibility(View.VISIBLE);
      footIconBox.apply(selectedPkg, selectedName);
      Bitmap summaryBmp = previewIcon(selectedPkg);
      if (summaryBmp != null) footIconBox.applyBitmap(summaryBmp);
      styleConfirm(true);
    }
    host.onPreviewChanged(p, selectedPkg != null ? selectedName : null);
  }

  private void styleConfirm(boolean enabled) {
    Context c = act;
    if (enabled) {
      confirmBtn.setEnabled(true);
      confirmBtn.setBackground(UiTheme.ripple(UiTheme.primary(c), dp(c, 999), UiTheme.color(c, R.color.ui_primary_pressed)));
      confirmBtn.setTextColor(UiTheme.color(c, R.color.ui_on_primary));
      confirmBtn.setAlpha(1f);
    } else {
      confirmBtn.setEnabled(false);
      boolean night = UiTheme.isNight(c);
      confirmBtn.setBackground(UiTheme.roundStroke(night ? 0xFF2A364E : 0xFFE2E8F0, dp(c, 10),
        night ? 0xFF3B4A66 : 0xFFCBD5E1, UiTheme.strokePx(c, 1)));
      confirmBtn.setTextColor(night ? 0xFF94A3B8 : 0xFF64748B);
      confirmBtn.setAlpha(1f);
    }
  }

  public void dismiss() {
    if (dismissed) return;
    dismissed = true;
    rebuildPosted = false;
    overlayHost.removeCallbacks(pendingRebuild);
    View ov = overlay;
    overlay = null;
    host.onPreviewChanged(null, null);
    if (ov != null && ov.getParent() instanceof ViewGroup) ((ViewGroup) ov.getParent()).removeView(ov);
    host.onDismiss();
  }

  public boolean isShowing() {
    return !dismissed && overlay != null;
  }
}
