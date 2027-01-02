package top.saymzx.easycontrol.app.console;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.client.tools.ControlPacket;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.CastMode;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.ScreenOnManager;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiMenuRows;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 控制台：全屏平铺多窗（二叉分割树）。
 * - 每个叶子 = 一路独立 flex 虚拟屏（CastMode.APP）单应用投屏，SurfaceView 由本界面托管；
 * - 相邻窗口之间有可拖动的分隔小棒；拖动中直接拉伸当前画面且不改远端分辨率，松手后才统一下发一次新分辨率；
 * - 右侧贴边唯一按钮“+”直接打开添加窗口抽屉；画布级功能（保存/加载画布、收编后台会话、恢复/关闭画布）收进抽屉头部的“画布管理”入口；
 * - 支持添加窗口（三态落位缩略图 + 方向/方位）、单窗移出/断开、关闭画布三选一、保存与加载画布、后台会话收编。
 */
public class ConsoleActivity extends top.saymzx.easycontrol.app.ui.LcActivity {

  @Override protected boolean useSoftUiSystemBars() { return false; }
  @Override protected boolean recreateOnThemeChange() { return mgr.root == null; }

  private final ConsoleManager mgr = ConsoleManager.get();

  private FrameLayout rootView, canvasLayer, dividerLayer, overlayLayer, uiLayer, sheetHost;
  private final Map<String, PaneHolder> panes = new HashMap<>();
  private final Map<String, ConsoleLayout.Rect> rects = new HashMap<>();
  private final List<ConsoleLayout.Divider> divs = new ArrayList<>();
  private final List<ConsoleNode> leaves = new ArrayList<>();
  private final Map<String, View> divViews = new HashMap<>();

  private FrameLayout keepBox, ghostBox;
  private TextView keepTag, ghostTag, ghostRes;
  private TextView toastView;
  private TextView dockHandle;
  private android.widget.ImageView homeHandle;
  private boolean dockWantedVisible = false;
  private boolean dockDragging = false;
  private boolean dockDragMoved = false;
  private float dockDownRawX, dockDownRawY, dockStartGroupX, dockStartGroupTop;
  private android.animation.ValueAnimator dockSnapAnim;
  private int dockIdleFadeGen = 0;
  private static final int DOCK_W_DP = 18;
  private static final int DOCK_H_DP = 56;
  private static final int DOCK_GAP_DP = 0;
  private static final int DOCK_EDGE_PAD_DP = 8;
  private View emptyView;
  private TextView emptyPresetsBtn, emptyPresetChip, emptyRestoreBtn, emptyBgBtn;
  private LinearLayout emptyContextRow;
  private ConsoleAddSheet addSheet;
  private boolean exitConfirmShowing = false;
  private String focusUid = null;
  // 画布窗格蓝色选中框默认不显示；仅在“添加窗口到画布”的落位预览中由 keepBox 显示蓝框
  private boolean highlightActivePane = false;
  private DragSession drag;
  private int lastW = 0, lastH = 0;
  private int minPanePx = 0;
  private boolean started = false;
  private final Runnable resyncResRunnable = this::applyPaneResolutionsNow;
  private boolean resyncPosted = false;


  // 窗格中央三个点的长按菜单手势（不消费按下事件，短按/滑动直接穿透给投屏画面）
  private String dotsPressUid;
  private float dotsDownX, dotsDownY;
  private boolean dotsLongFired = false;
  private boolean dotsSuppress = false;
  private MotionEvent dotsDownEvent;
  private int dotsSlop = 0;

  private static final class PaneHolder {
    FrameLayout root;
    View sv;
    ClientController controller;
    ConsolePaneDots dots;
    View border;
    TextView overlay;
    int paneW, paneH;
    boolean mediaOverlay;
  }

  /** 切换窗格 SurfaceView 的媒体覆盖层子层级：仅在状态变化时调用，避免重复触发布局。 */
  private void setSurfaceMediaOverlay(PaneHolder ph, boolean on) {
    if (ph == null || ph.mediaOverlay == on) return;
    ph.mediaOverlay = on;
    if (ph.sv instanceof android.view.SurfaceView) {
      ((android.view.SurfaceView) ph.sv).setZOrderMediaOverlay(on);
    }
  }

  private static final class DragSession {
    ConsoleNode node;
    int dir;
    float startPos;
    float startRatio;
    float span;
    float minRatio;
    Set<String> affected;
    boolean moved;
  }

  private int ui(float dp) {
    return UiTheme.dp(this, dp);
  }

  private static int align8(int v) {
    // 向下对齐到 8 的倍数，保证下发给远端的虚拟屏分辨率不超过窗格实际尺寸，避免放大裁切/拉伸
    int r = (v / 8) * 8;
    return Math.max(160, Math.min(4096, r));
  }

  private static final int SCALE_MIN = 50;
  private static final int SCALE_MAX = 200;
  private static final int SCALE_STEP = 5;
  private static final int[] SCALE_PRESETS = {75, 100, 125, 150, 200};

  private static int clampScalePct(int pct) {
    int v = Math.round(pct / (float) SCALE_STEP) * SCALE_STEP;
    return Math.max(SCALE_MIN, Math.min(SCALE_MAX, v));
  }

  /** 按窗格短边像素计算虚拟屏密度：保持逻辑短边约 360dp，再叠加画布显示缩放比例；缩放直接作用于投屏 PPI。 */
  private int consoleDpi(int w, int h) {
    int shortEdge = Math.max(1, Math.min(w, h));
    int base = Math.round(shortEdge * 160f / 360f / 5f) * 5;
    base = Math.max(72, Math.min(640, base));
    int dpi = Math.round(base * mgr.scalePct / 100f / 5f) * 5;
    return Math.max(48, Math.min(640, dpi));
  }

  /* ================= lifecycle ================= */

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setLocale(this);
    ViewTools.setStatusAndNavBar(this);
    ViewTools.setFullScreen(this);
    minPanePx = ui(64);
    dotsSlop = ViewConfiguration.get(this).getScaledTouchSlop();

    rootView = new FrameLayout(this);
    rootView.setBackgroundColor(0xFF070B18);
    canvasLayer = new FrameLayout(this);
    dividerLayer = new FrameLayout(this);
    overlayLayer = new FrameLayout(this);
    uiLayer = new FrameLayout(this);
    sheetHost = new FrameLayout(this);
    rootView.addView(canvasLayer, match());
    rootView.addView(dividerLayer, match());
    rootView.addView(overlayLayer, match());
    rootView.addView(uiLayer, match());
    rootView.addView(sheetHost, match());
    setContentView(rootView);

    buildOverlays();
    // 空态先加入 uiLayer，确保之后创建的右侧菜单遮罩和面板位于空态之上
    buildEmptyView();
    buildEdgeButton();
    buildToast();
    autoRestoreLastCanvasIfNeeded();

    canvasLayer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
      int w = r - l, h = b - t;
      if (w <= 0 || h <= 0) return;
      if (w != lastW || h != lastH) {
        // 不能在父容器正在 layout 的流程中同步 remove/add 分隔棒，否则新子 View 不会被测量布局而停在 0×0
        postRender();
      }
    });
  }

  private FrameLayout.LayoutParams match() {
    return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
  }

  @Override
  protected void onResume() {
    super.onResume();
    ScreenOnManager.start(this, ScreenOnManager.MODE_FULL);
    render();
    if (!started) {
      started = true;
      // 每 2 秒检查已挂载会话是否被外部断开，及时在窗格上提示
      AppData.uiHandler.postDelayed(sessionWatch, 2000);
    }
  }

  @Override
  protected void onPause() {
    // 离开工作台（包括系统 Home / 切到后台）时持久化当前画布，进程被回收后再次进入可自动恢复
    if (mgr.root != null) persistCurrentCanvas();
    ScreenOnManager.release(this);
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    AppData.uiHandler.removeCallbacks(sessionWatch);
    AppData.uiHandler.removeCallbacks(resyncResRunnable);
    AppData.uiHandler.removeCallbacks(settleRotateRunnable);
    cancelDockSnapAnim();
    clearDotsPress();
    if (addSheet != null && addSheet.isShowing()) addSheet.dismiss();
    if (isFinishing() && mgr.root != null) {
      // 非退出确认路径结束 Activity 时兜底只断开投屏镜像：驻留扩展屏与屏上应用继续在远端后台运行
      List<ConsoleNode> rest = new ArrayList<>();
      ConsoleTree.collect(mgr.root, rest);
      for (ConsoleNode lf : rest) {
        if (lf.sessionUuid != null) Client.sendAction(lf.sessionUuid, "close", null, 0);
      }
    }
    super.onDestroy();
  }

  private final Runnable sessionWatch = new Runnable() {
    @Override public void run() {
      boolean changed = false;
      List<ConsoleNode> lvs = new ArrayList<>();
      ConsoleTree.collect(mgr.root, lvs);
      for (ConsoleNode lf : lvs) {
        if (lf.sessionUuid != null && Client.getClientController(lf.sessionUuid) == null) {
          lf.sessionUuid = null;
          lf.failed = true;
          changed = true;
        }
      }
      if (changed) render();
      AppData.uiHandler.postDelayed(this, 2000);
    }
  };

  @Override
  public void onConfigurationChanged(Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    ViewTools.setStatusAndNavBar(this);
    ViewTools.setFullScreen(this);
    lastW = 0;
    lastH = 0;
    if (rootView != null) rootView.requestLayout();
    if (canvasLayer != null) canvasLayer.requestLayout();
    if (sheetHost != null) sheetHost.requestLayout();
    // 配置回调发生时新窗口尺寸尚未完成 layout：post 到 layout 结束后再按真实画布尺寸重排，并在旋转动画稳定后补一次终态刷新
    AppData.uiHandler.removeCallbacks(settleRotateRunnable);
    postRender();
    AppData.uiHandler.postDelayed(settleRotateRunnable, 220L);
    if (uiLayer != null) uiLayer.post(() -> layoutDockHandles(false));
  }

  @Override
  public void onBackPressed() {
    if (addSheet != null && addSheet.isShowing()) {
      addSheet.dismiss();
      return;
    }
    if (focusUid != null) {
      exitFocus();
      return;
    }
    if (mgr.root == null || ConsoleTree.firstLeaf(mgr.root) == null) {
      finish();
      return;
    }
    // 系统返回键始终优先交给当前激活的扩展屏；返回主页请用右侧贴边「主页」按钮或画布管理菜单
    ConsoleNode lf = ConsoleTree.findLeaf(mgr.root, mgr.activeUid);
    PaneHolder ph = lf != null ? panes.get(lf.uid) : null;
    ClientController cc = ph != null ? ph.controller : null;
    if (cc != null && !lf.offline) cc.handleAction("buttonBack", null, 0);
    else showExitConfirmSheet();
  }

  private static final int EXIT_DISCONNECT = 0;
  private static final int EXIT_STOP_APPS = 1;
  private static final int EXIT_CLEAR = 2;

  private void showExitConfirmSheet() {
    if (exitConfirmShowing || isFinishing() || isDestroyed()) return;
    if (mgr.root == null || ConsoleTree.firstLeaf(mgr.root) == null) {
      finish();
      return;
    }
    exitConfirmShowing = true;
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.console_exit_confirm_title))
      .setSubtitle(getString(R.string.console_exit_confirm_sub))
      .useVerticalButtons();
    sheet.setOnDismissListener(d -> exitConfirmShowing = false);
    sheet.addButton(getString(R.string.console_exit_confirm_btn), UiBottomSheetDialog.BUTTON_PRIMARY, () -> {
      exitConfirmShowing = false;
      exitCanvasAndFinish(EXIT_DISCONNECT);
    });
    sheet.addButton(getString(R.string.console_exit_stop_apps_btn), UiBottomSheetDialog.BUTTON_SECONDARY, () -> {
      exitConfirmShowing = false;
      exitCanvasAndFinish(EXIT_STOP_APPS);
    });
    sheet.addButton(getString(R.string.console_exit_clear_btn), UiBottomSheetDialog.BUTTON_DANGER, () -> {
      exitConfirmShowing = false;
      exitCanvasAndFinish(EXIT_CLEAR);
    });
    sheet.addButton(getString(R.string.console_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, () -> { });
    sheet.show();
  }

  /** 保存当前画布结构，供下次进入工作台自动重建（不保存临时 sessionUuid）。 */
  private void persistCurrentCanvas() {
    if (mgr.root == null) {
      mgr.lastExitTree = null;
      ConsoleStore.clearLastCanvas(this);
      return;
    }
    ConsoleNode spec = ConsoleStore.copyTree(mgr.root);
    if (spec == null) return;
    mgr.lastExitTree = null;
    ConsoleStore.saveLastCanvas(this, spec, mgr.scalePct);
  }

  /** 进入工作台时自动重建上次退出时保存的画布（仅在当前没有画布时触发）。 */
  private void autoRestoreLastCanvasIfNeeded() {
    if (mgr.root != null) return;
    ConsoleNode spec = mgr.lastExitTree;
    if (spec == null) {
      spec = ConsoleStore.loadLastCanvas(this);
      if (spec != null) mgr.scalePct = clampScalePct(ConsoleStore.loadLastCanvasScale(this));
    }
    if (spec == null) return;
    ConsoleNode restored = instantiate(spec, new int[]{0, 0});
    mgr.lastExitTree = null;
    if (restored == null) return;
    mgr.root = restored;
    ConsoleNode first = ConsoleTree.firstLeaf(restored);
    mgr.activeUid = first != null ? first.uid : null;
    highlightActivePane = false;
  }

  private void exitCanvasAndFinish(int mode) {
    final List<ConsoleNode> lvs = new ArrayList<>();
    if (mgr.root != null) ConsoleTree.collect(mgr.root, lvs);
    if (mode == EXIT_CLEAR || lvs.isEmpty()) {
      mgr.lastExitTree = null;
      ConsoleStore.clearLastCanvas(this);
    } else {
      ConsoleNode spec = ConsoleStore.copyTree(mgr.root);
      if (spec != null) {
        mgr.lastExitTree = null;
        ConsoleStore.saveLastCanvas(this, spec, mgr.scalePct);
      }
    }
    final List<String> closeUuids = new ArrayList<>();
    final Set<String> stopKeys = new HashSet<>();
    final List<ConsoleNode> stopApps = new ArrayList<>();
    for (ConsoleNode lf : lvs) {
      if (lf.sessionUuid != null) closeUuids.add(lf.sessionUuid);
      if (mode != EXIT_DISCONNECT && lf.pkg != null && lf.deviceUuid != null
        && stopKeys.add(lf.deviceUuid + "|" + lf.pkg)) stopApps.add(lf);
    }
    mgr.root = null;
    mgr.activeUid = null;
    mgr.closedBackup = null;
    mgr.closedBackupActive = null;
    mgr.scalePct = ConsoleStore.DEFAULT_SCALE_PCT;
    focusUid = null;
    clearDotsPress();
    clearPanes();

    final Runnable closeStreams = () -> {
      for (String u : closeUuids) Client.sendAction(u, "close", null, 0);
    };
    if (mode == EXIT_DISCONNECT) {
      // 仅断开投屏连接，应用与常驻扩展屏保留；退出画布后再关闭本地会话
      AppData.uiHandler.postDelayed(closeStreams, 260);
    } else if (!stopApps.isEmpty()) {
      // 先关闭应用、再断开销毁扩展屏（releaseResidentDisplay 内部保证顺序），最后关闭本地投屏会话
      new Thread(() -> {
        for (ConsoleNode lf : stopApps) {
          try {
            Device dev = AppData.dbHelper.getByUUID(lf.deviceUuid);
            if (dev == null) continue;
            top.saymzx.easycontrol.app.scrcpy.VdHolderManager.releaseResidentDisplay(dev, lf.pkg, true);
          } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
        AppData.uiHandler.post(closeStreams);
      }, "lc-console-stop-apps").start();
    } else if (!closeUuids.isEmpty()) {
      AppData.uiHandler.postDelayed(closeStreams, 260);
    }

    if (mode == EXIT_CLEAR) {
      // 清空工作台：留在当前页面显示空画布，不返回主页
      render();
    } else if (rootView != null) rootView.post(this::finish);
    else finish();
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent ev) {
    ScreenOnManager.touch(this);
    int action = ev.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      clearDotsPress();
      // 普通点击/操作某个窗格即视为当前激活的扩展屏，顶部三个点随之高亮
      String touchedPane = paneAt(ev.getX(), ev.getY());
      if (touchedPane != null && !touchedPane.equals(mgr.activeUid)) {
        mgr.activeUid = touchedPane;
        updateDotsActive();
      }
      String uid = dotsPaneAt(ev.getX(), ev.getY());
      if (uid != null) {
        dotsPressUid = uid;
        dotsDownX = ev.getX();
        dotsDownY = ev.getY();
        dotsLongFired = false;
        dotsSuppress = false;
        dotsDownEvent = MotionEvent.obtain(ev);
        AppData.uiHandler.removeCallbacks(dotsLongPressRunnable);
        AppData.uiHandler.postDelayed(dotsLongPressRunnable, ViewConfiguration.getLongPressTimeout());
      }
      return super.dispatchTouchEvent(ev);
    }
    if (dotsPressUid != null) {
      if (action == MotionEvent.ACTION_MOVE) {
        if (dotsLongFired) return true; // 长按已触发：吞掉后续移动，弹框期间不穿透
        float dx = ev.getX() - dotsDownX;
        float dy = ev.getY() - dotsDownY;
        if (dx * dx + dy * dy > dotsSlop * dotsSlop) clearDotsPress();
      } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
        if (!dotsLongFired) clearDotsPress();
      } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        boolean suppress = dotsLongFired || dotsSuppress;
        clearDotsPress();
        if (suppress) return true;
      }
    }
    return super.dispatchTouchEvent(ev);
  }

  private final Runnable dotsLongPressRunnable = () -> {
    if (dotsPressUid == null || dotsLongFired) return;
    String uid = dotsPressUid;
    dotsLongFired = true;
    dotsSuppress = true;
    PaneHolder ph = panes.get(uid);
    if (ph != null && ph.sv != null && dotsDownEvent != null) {
      MotionEvent cancel = MotionEvent.obtain(dotsDownEvent);
      cancel.setAction(MotionEvent.ACTION_CANCEL);
      ph.sv.dispatchTouchEvent(cancel);
      cancel.recycle();
    }
    if (rootView != null) rootView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    showTilePop(uid);
  };

  private void clearDotsPress() {
    AppData.uiHandler.removeCallbacks(dotsLongPressRunnable);
    dotsPressUid = null;
    dotsLongFired = false;
    dotsSuppress = false;
    if (dotsDownEvent != null) {
      try { dotsDownEvent.recycle(); } catch (Exception ignored) { }
      dotsDownEvent = null;
    }
  }

  private boolean onDividerHit(float x, float y) {
    for (ConsoleLayout.Divider d : divs) {
      if (d.dir == ConsoleNode.DIR_V) {
        if (Math.abs(x - d.cx) <= ui(13) && y >= d.cy && y <= d.cy + d.len) return true;
      } else {
        if (Math.abs(y - d.cy) <= ui(13) && x >= d.cx && x <= d.cx + d.len) return true;
      }
    }
    return false;
  }

  private static final int DOTS_TOP_DP = 14;
  private static final int DOTS_HEIGHT_DP = 24;

  private String paneAt(float x, float y) {
    if (drag != null || onDividerHit(x, y)) return null;
    for (ConsoleNode lf : leaves) {
      ConsoleLayout.Rect r = rects.get(lf.uid);
      if (r == null) continue;
      if (x >= r.x && x <= r.x + r.w && y >= r.y && y <= r.y + r.h) return lf.uid;
    }
    return null;
  }

  private void updateDotsActive() {
    for (ConsoleNode lf : leaves) {
      PaneHolder ph = panes.get(lf.uid);
      if (ph != null && ph.dots != null) ph.dots.setActive(lf.uid.equals(mgr.activeUid));
    }
  }

  private String dotsPaneAt(float x, float y) {
    if (addSheet != null && addSheet.isShowing()) return null;
    if (drag != null) return null;
    if (onDividerHit(x, y)) return null;
    // 触摸命中区顶部距窗格上沿 ≥14dp，避开分隔棒上下 ±13dp 的拖动热区
    float halfW = ui(30), halfH = ui(12);
    for (ConsoleNode lf : leaves) {
      PaneHolder ph = panes.get(lf.uid);
      if (ph == null || ph.dots == null || ph.dots.getVisibility() != View.VISIBLE) continue;
      ConsoleLayout.Rect r = rects.get(lf.uid);
      if (r == null) continue;
      float cx = r.x + r.w * 0.5f;
      float cy = r.y + ui(DOTS_TOP_DP) + ui(DOTS_HEIGHT_DP) * 0.5f;
      if (Math.abs(x - cx) <= halfW && Math.abs(y - cy) <= halfH) return lf.uid;
    }
    return null;
  }

  /* ================= overlays ================= */

  private void buildOverlays() {
    keepBox = new FrameLayout(this);
    keepBox.setBackground(UiTheme.roundStroke(0x223B82F6, ui(12), 0xFF3B82F6, ui(3)));
    keepBox.setVisibility(View.GONE);
    keepTag = ConsoleUi.tv(this, "", 11.5f, 0xFFFFFFFF, true);
    keepTag.setPadding(ui(10), ui(4), ui(10), ui(4));
    keepTag.setBackground(UiTheme.round(0xFF2563EB, ui(999)));
    keepTag.setSingleLine(true);
    FrameLayout.LayoutParams ktLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
    ktLp.setMargins(ui(10), ui(10), 0, 0);
    keepBox.addView(keepTag, ktLp);
    overlayLayer.addView(keepBox, match());

    ghostBox = new FrameLayout(this);
    ghostBox.setBackground(UiTheme.roundStroke(0x33F59E0B, ui(12), 0xFFF59E0B, ui(3)));
    ghostBox.setVisibility(View.GONE);
    LinearLayout gcol = new LinearLayout(this);
    gcol.setOrientation(LinearLayout.VERTICAL);
    ghostTag = ConsoleUi.tv(this, "", 11.5f, 0xFFFFFFFF, true);
    ghostTag.setPadding(ui(10), ui(4), ui(10), ui(4));
    ghostTag.setBackground(UiTheme.round(0xFFD97706, ui(999)));
    ghostTag.setSingleLine(true);
    ghostRes = ConsoleUi.tv(this, "", 10.5f, 0xFFFDE68A, false);
    ghostRes.setPadding(0, ui(4), 0, 0);
    gcol.addView(ghostTag);
    gcol.addView(ghostRes);
    FrameLayout.LayoutParams gcolLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
    gcolLp.setMargins(ui(12), ui(12), 0, 0);
    ghostBox.addView(gcol, gcolLp);
    overlayLayer.addView(ghostBox, match());
  }

  private void buildToast() {
    toastView = ConsoleUi.tv(this, "", 12.5f, 0xFFFFFFFF, true);
    toastView.setGravity(Gravity.CENTER);
    toastView.setPadding(ui(16), ui(9), ui(16), ui(9));
    toastView.setBackground(UiTheme.round(0xDD0F172A, ui(999)));
    toastView.setVisibility(View.GONE);
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    lp.bottomMargin = ui(46);
    uiLayer.addView(toastView, lp);
  }

  private void toast(String msg) {
    if (toastView == null) return;
    toastView.setText(msg);
    toastView.setVisibility(View.VISIBLE);
    toastView.animate().cancel();
    toastView.setAlpha(1f);
    toastView.animate().alpha(0f).setStartDelay(1800).setDuration(400).withEndAction(() -> toastView.setVisibility(View.GONE)).start();
  }

  private boolean emptyNight() { return UiTheme.isAppNight(this); }

  private int emptyCol(int nightColor, int lightColor) { return emptyNight() ? nightColor : lightColor; }

  private android.graphics.drawable.RippleDrawable emptyGlassBg(float radiusDp) {
    return UiTheme.rippleStroke(emptyCol(0xD914223B, 0xF2FFFFFF), ui(radiusDp),
      emptyCol(0x3D5B86C4, 0x2E2563EB), ui(1), emptyCol(0x334B8BFF, 0x142563EB));
  }

  private void buildEmptyView() {
    boolean night = emptyNight();
    FrameLayout page = new FrameLayout(this);
    page.setBackgroundColor(night ? 0xFF070B18 : 0xFFF4F7FC);

    // 顶部柔和蓝色氛围光晕
    View glow = new View(this);
    android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
    gd.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
    gd.setColors(night ? new int[]{0x423B82F6, 0x1A3B82F6, 0x00070B18}
      : new int[]{0x2E3B82F6, 0x123B82F6, 0x00F4F7FC});
    gd.setGradientCenter(0.5f, 0.32f);
    gd.setGradientRadius(ui(380));
    gd.setDither(true);
    glow.setBackground(gd);
    page.addView(glow, match());

    // 顶部快捷栏：返回主页 + 我的画布数量入口
    LinearLayout topBar = new LinearLayout(this);
    topBar.setOrientation(LinearLayout.HORIZONTAL);
    topBar.setGravity(Gravity.CENTER_VERTICAL);

    LinearLayout homePill = new LinearLayout(this);
    homePill.setOrientation(LinearLayout.HORIZONTAL);
    homePill.setGravity(Gravity.CENTER_VERTICAL);
    homePill.setPadding(ui(12), 0, ui(14), 0);
    homePill.setBackground(emptyGlassBg(999));
    UiButtons.applyPressFeedback(homePill, 0.96f);
    homePill.setOnClickListener(v -> finish());
    android.widget.ImageView homeIcon = new android.widget.ImageView(this);
    homeIcon.setImageResource(R.drawable.ui_ic_home);
    homeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(night ? 0xFF93C5FD : 0xFF2563EB));
    homePill.addView(homeIcon, new LinearLayout.LayoutParams(ui(15), ui(15)));
    TextView homeTxt = ConsoleUi.tv(this, getString(R.string.console_back_home), 12.5f, night ? 0xFFD6E4F8 : 0xFF1E293B, true);
    LinearLayout.LayoutParams htlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    htlp.leftMargin = ui(6);
    homePill.addView(homeTxt, htlp);
    topBar.addView(homePill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui(36)));

    View spacer = new View(this);
    topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

    emptyPresetChip = emptyIconButton(getString(R.string.console_my_presets_fmt, 0), R.drawable.ui_ic_console, false, v -> showPresetsSheet());
    emptyPresetChip.setTextSize(12f);
    emptyPresetChip.setPadding(ui(12), 0, ui(14), 0);
    emptyPresetChip.setBackground(emptyGlassBg(999));
    topBar.addView(emptyPresetChip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui(36)));

    FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
    tlp.leftMargin = ui(20);
    tlp.rightMargin = ui(20);
    tlp.topMargin = ui(18);

    // 中间内容可滚动：竖屏居中展示，横屏或矮屏自动滚动避免裁切
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.setPadding(ui(24), ui(72), ui(24), ui(26));

    LinearLayout col = new LinearLayout(this);
    col.setOrientation(LinearLayout.VERTICAL);
    col.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);

    LinearLayout badge = new LinearLayout(this);
    badge.setOrientation(LinearLayout.HORIZONTAL);
    badge.setGravity(Gravity.CENTER_VERTICAL);
    badge.setPadding(ui(11), 0, ui(12), 0);
    badge.setBackground(UiTheme.roundStroke(night ? 0x262F6BFF : 0x142563EB, ui(999),
      night ? 0x473B82F6 : 0x2E2563EB, ui(1)));
    View dot = new View(this);
    dot.setBackground(UiTheme.circle(night ? 0xFF60A5FA : 0xFF2563EB));
    badge.addView(dot, new LinearLayout.LayoutParams(ui(6), ui(6)));
    TextView badgeTxt = ConsoleUi.tv(this, getString(R.string.console_empty_badge), 11f, night ? 0xFF93C5FD : 0xFF1D4ED8, true);
    LinearLayout.LayoutParams btlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    btlp.leftMargin = ui(6);
    badge.addView(badgeTxt, btlp);
    col.addView(badge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui(26)));

    TextView title = ConsoleUi.tv(this, getString(R.string.console_empty_title), 25f, night ? 0xFFF8FAFC : 0xFF0F172A, true);
    title.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams ttlLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    ttlLp.topMargin = ui(14);
    col.addView(title, ttlLp);

    TextView sub = ConsoleUi.tv(this, getString(R.string.console_empty_sub), 13.5f, night ? 0xFF94A3B8 : 0xFF475569, false);
    sub.setGravity(Gravity.CENTER);
    sub.setMaxWidth(ui(410));
    sub.setLineSpacing(ui(3), 1.18f);
    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    slp.topMargin = ui(10);
    col.addView(sub, slp);

    int screenW = getResources().getDisplayMetrics().widthPixels;
    int artW = Math.max(ui(240), Math.min(ui(430), screenW - ui(56)));
    int artH = (int) (artW * 0.47f);
    ConsoleEmptyArtView art = new ConsoleEmptyArtView(this, night);
    art.setLabels(getString(R.string.console_empty_art_badge), getString(R.string.console_empty_add_short));
    art.setContentDescription(getString(R.string.console_empty_add));
    art.setOnClickListener(v -> openAddSheet(-1));
    UiButtons.applyPressFeedback(art, 0.985f);
    LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(artW, artH);
    artLp.topMargin = ui(22);
    col.addView(art, artLp);

    int actionW = Math.min(ui(350), screenW - ui(64));
    TextView add = emptyIconButton(getString(R.string.console_empty_add), R.drawable.ui_ic_add, true, v -> openAddSheet(-1));
    add.setTextSize(15f);
    LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(actionW, ui(50));
    alp.topMargin = ui(22);
    col.addView(add, alp);

    emptyPresetsBtn = emptyIconButton("", R.drawable.ui_ic_console, false, v -> showPresetsSheet());
    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(actionW, ui(46));
    plp.topMargin = ui(10);
    col.addView(emptyPresetsBtn, plp);

    // 有可恢复画布或后台投屏时，显示对应的快捷收编入口
    emptyContextRow = new LinearLayout(this);
    emptyContextRow.setOrientation(LinearLayout.HORIZONTAL);
    emptyRestoreBtn = emptyIconButton(getString(R.string.console_restore_canvas), R.drawable.ui_ic_refresh, false, v -> restoreClosedCanvas());
    emptyRestoreBtn.setTextSize(12f);
    emptyBgBtn = emptyIconButton("", R.drawable.ui_ic_link, false, v -> importBackground());
    emptyBgBtn.setTextSize(12f);
    LinearLayout.LayoutParams clp1 = new LinearLayout.LayoutParams(0, ui(40), 1f);
    LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(0, ui(40), 1f);
    clp2.leftMargin = ui(10);
    emptyContextRow.addView(emptyRestoreBtn, clp1);
    emptyContextRow.addView(emptyBgBtn, clp2);
    LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(actionW, ViewGroup.LayoutParams.WRAP_CONTENT);
    crLp.topMargin = ui(10);
    col.addView(emptyContextRow, crLp);

    TextView tips = ConsoleUi.tv(this, getString(R.string.console_empty_tips), 11.5f, 0xFF64748B, false);
    tips.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams tipsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    tipsLp.topMargin = ui(20);
    col.addView(tips, tipsLp);

    scroll.addView(col, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    page.addView(scroll, match());
    page.addView(topBar, tlp);

    emptyView = page;
    uiLayer.addView(emptyView, 0, match());
    refreshEmptyActions();
  }

  private TextView emptyIconButton(String text, int iconRes, boolean primary, View.OnClickListener listener) {
    TextView b = ConsoleUi.tv(this, text, 13.5f,
      primary ? 0xFFFFFFFF : emptyCol(0xFFD6E4F8, 0xFF1E293B), true);
    b.setGravity(Gravity.CENTER);
    b.setSingleLine(true);
    b.setPadding(ui(14), 0, ui(14), 0);
    android.graphics.drawable.Drawable icon = getDrawable(iconRes);
    if (icon != null) {
      icon.setBounds(0, 0, ui(17), ui(17));
      icon.setTint(primary ? 0xFFFFFFFF : emptyCol(0xFF93C5FD, 0xFF2563EB));
      b.setCompoundDrawables(icon, null, null, null);
      b.setCompoundDrawablePadding(ui(7));
    }
    if (primary) {
      android.graphics.drawable.GradientDrawable base = new android.graphics.drawable.GradientDrawable(
        android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFF2F7BFF, 0xFF4F46E5});
      base.setCornerRadius(ui(14));
      b.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x3DFFFFFF), base, null));
    } else {
      b.setBackground(emptyGlassBg(14));
    }
    b.setOnClickListener(listener);
    UiButtons.applyPressFeedback(b, 0.975f);
    return b;
  }

  private void refreshEmptyActions() {
    int count = ConsoleStore.list(this).size();
    if (emptyPresetsBtn != null) {
      emptyPresetsBtn.setText(getString(R.string.console_empty_presets_fmt, count));
    }
    if (emptyPresetChip != null) {
      emptyPresetChip.setText(getString(R.string.console_my_presets_fmt, count));
    }
    int bg = aliveBackgroundCount();
    boolean canRestore = mgr.closedBackup != null;
    if (emptyContextRow != null) {
      emptyContextRow.setVisibility(canRestore || bg > 0 ? View.VISIBLE : View.GONE);
      if (emptyRestoreBtn != null) emptyRestoreBtn.setVisibility(canRestore ? View.VISIBLE : View.GONE);
      if (emptyBgBtn != null) {
        emptyBgBtn.setVisibility(bg > 0 ? View.VISIBLE : View.GONE);
        emptyBgBtn.setText(getString(R.string.console_empty_import_bg_fmt, bg));
        ViewGroup.MarginLayoutParams blp = (ViewGroup.MarginLayoutParams) emptyBgBtn.getLayoutParams();
        blp.leftMargin = canRestore ? ui(10) : 0;
        emptyBgBtn.setLayoutParams(blp);
      }
    }
  }

  private void buildEdgeButton() {
    // 贴边双按钮（“+”添加窗口 / 主页）：可在左右屏幕边缘上下拖动停靠，停靠侧与纵向位置由 ConsoleManager 记住
    dockHandle = ConsoleUi.tv(this, "+", 17f, 0xFFFFFFFF, true);
    dockHandle.setGravity(Gravity.CENTER);
    dockHandle.setOnClickListener(v -> openAddSheet(-1));
    FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(ui(DOCK_W_DP), ui(DOCK_H_DP), Gravity.TOP | Gravity.START);
    uiLayer.addView(dockHandle, hlp);
    dockHandle.setAlpha(DOCK_HANDLE_IDLE_ALPHA);
    dockHandle.setVisibility(View.INVISIBLE);

    // “+”按钮上方「返回主页」入口：直接打开返回主页三选项弹框，避免依赖系统返回键判断远端是否已到底
    homeHandle = new android.widget.ImageView(this);
    homeHandle.setImageResource(R.drawable.ui_ic_home);
    homeHandle.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
    homeHandle.setPadding(ui(3), ui(3), ui(3), ui(3));
    homeHandle.setContentDescription(getString(R.string.console_back_home));
    homeHandle.setOnClickListener(v -> showExitConfirmSheet());
    FrameLayout.LayoutParams homeLp = new FrameLayout.LayoutParams(ui(DOCK_W_DP), ui(DOCK_H_DP), Gravity.TOP | Gravity.START);
    uiLayer.addView(homeHandle, homeLp);
    homeHandle.setAlpha(DOCK_HANDLE_IDLE_ALPHA);
    homeHandle.setVisibility(View.INVISIBLE);

    attachDockDrag(dockHandle);
    attachDockDrag(homeHandle);
    updateDockBackgrounds();
    uiLayer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
      if (r - l != or - ol || b - t != ob - ot) layoutDockHandles(false);
    });
  }

  private static final float DOCK_HANDLE_IDLE_ALPHA = 0.88f;

  private int dockHandleW() {
    return Math.max(1, dockHandle.getWidth() > 0 ? dockHandle.getWidth() : ui(DOCK_W_DP));
  }

  private int dockHandleH() {
    return Math.max(1, dockHandle.getHeight() > 0 ? dockHandle.getHeight() : ui(DOCK_H_DP));
  }

  private int dockGroupH() {
    return dockHandleH() * 2 + ui(DOCK_GAP_DP);
  }

  private float clampDockTop(float top, int H) {
    int minY = ui(DOCK_EDGE_PAD_DP);
    int maxTop = Math.max(minY, H - dockGroupH() - ui(DOCK_EDGE_PAD_DP));
    return Math.max(minY, Math.min(maxTop, top));
  }

  private float dockRatioForTop(float top, int H) {
    int minY = ui(DOCK_EDGE_PAD_DP);
    int maxTop = Math.max(minY, H - dockGroupH() - ui(DOCK_EDGE_PAD_DP));
    if (maxTop <= minY) return 0f;
    return Math.max(0f, Math.min(1f, (top - minY) / (float) (maxTop - minY)));
  }

  /** 按停靠侧与纵向比例摆放贴边双按钮；屏幕旋转或容器尺寸变化时重新计算，确保始终在屏幕内。 */
  private void layoutDockHandles(boolean animate) {
    if (uiLayer == null || dockHandle == null || homeHandle == null) return;
    if (dockDragging) return;
    int W = uiLayer.getWidth(), H = uiLayer.getHeight();
    if (W <= 0 || H <= 0) return;
    int w = dockHandleW();
    int h = dockHandleH();
    int gap = ui(DOCK_GAP_DP);
    int groupH = dockGroupH();
    int minY = ui(DOCK_EDGE_PAD_DP);
    int maxTop = Math.max(minY, H - groupH - ui(DOCK_EDGE_PAD_DP));
    float ratio = mgr.dockYRatio;
    if (ratio < 0f) {
      // 默认位置沿用原设计：按钮组底部距底边 92dp
      int defaultTop = Math.max(minY, H - ui(92) - groupH);
      ratio = maxTop > minY ? (defaultTop - minY) / (float) (maxTop - minY) : 0f;
      mgr.dockYRatio = ratio;
    }
    ratio = Math.max(0f, Math.min(1f, ratio));
    float top = Math.round(minY + (maxTop - minY) * ratio);
    boolean left = mgr.dockSide == 0;
    float targetX = left ? 0f : W - w;
    float homeY = top;
    float dockY = top + h + gap;
    if (animate) {
      animateDockTo(targetX, homeY, dockY);
    } else {
      cancelDockSnapAnim();
      cancelDockIdleFade();
      setDockPos(dockHandle, targetX, dockY);
      setDockPos(homeHandle, targetX, homeY);
      dockHandle.setAlpha(DOCK_HANDLE_IDLE_ALPHA);
      homeHandle.setAlpha(DOCK_HANDLE_IDLE_ALPHA);
    }
    if (dockWantedVisible) {
      if (dockHandle.getVisibility() != View.VISIBLE) dockHandle.setVisibility(View.VISIBLE);
      if (homeHandle.getVisibility() != View.VISIBLE) homeHandle.setVisibility(View.VISIBLE);
    }
  }

  private void cancelDockSnapAnim() {
    if (dockSnapAnim != null) {
      android.animation.ValueAnimator a = dockSnapAnim;
      dockSnapAnim = null;
      a.cancel();
    }
  }

  private void cancelDockIdleFade() {
    dockIdleFadeGen++;
  }

  /** 松手后淡回半透明：用 Handler 延迟直接设回，避免与位移动画共用 ViewPropertyAnimator 相互取消。 */
  private void scheduleDockIdleFade(int delayMs) {
    final int gen = ++dockIdleFadeGen;
    AppData.uiHandler.postDelayed(() -> {
      if (gen != dockIdleFadeGen || dockDragging || isFinishing() || isDestroyed()) return;
      if (dockHandle == null || homeHandle == null) return;
      dockHandle.setAlpha(DOCK_HANDLE_IDLE_ALPHA);
      homeHandle.setAlpha(DOCK_HANDLE_IDLE_ALPHA);
      if (rootView != null) { rootView.requestLayout(); rootView.invalidate(); }
    }, delayMs);
  }

  /** 移动贴边按钮位置（使用 View 坐标平移，并主动重绘窗口 UI，兼容旧版系统在 SurfaceView 上方局部不刷新的问题）。 */
  private void setDockPos(View v, float x, float y) {
    if (v == null) return;
    v.setX(x);
    v.setY(y);
    if (rootView != null) rootView.invalidate();
  }

  private float dockLeft(View v) {
    return v == null ? 0f : v.getX();
  }

  private float dockTop(View v) {
    return v == null ? 0f : v.getY();
  }

  /** 用独立 ValueAnimator 驱动两个贴边按钮的吸附位移动画，结束后显式写入终态位置，避免动画状态异常导致按钮消失。 */
  private void animateDockTo(final float targetX, final float targetHomeY, final float targetDockY) {
    cancelDockSnapAnim();
    cancelDockIdleFade();
    if (dockHandle == null || homeHandle == null) return;
    final float startX = dockLeft(dockHandle);
    final float startHomeY = dockTop(homeHandle);
    final float startDockY = dockTop(dockHandle);
    final boolean[] cancelled = {false};
    android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(0f, 1f);
    va.setDuration(220);
    va.setInterpolator(new android.view.animation.DecelerateInterpolator());
    va.addUpdateListener(anim -> {
      float f = (float) anim.getAnimatedValue();
      float x = startX + (targetX - startX) * f;
      float hy = startHomeY + (targetHomeY - startHomeY) * f;
      float dy = startDockY + (targetDockY - startDockY) * f;
      setDockPos(dockHandle, x, dy);
      setDockPos(homeHandle, x, hy);
      if (rootView != null) rootView.requestLayout();
    });
    va.addListener(new android.animation.AnimatorListenerAdapter() {
      @Override public void onAnimationCancel(android.animation.Animator animation) {
        cancelled[0] = true;
      }

      @Override public void onAnimationEnd(android.animation.Animator animation) {
        if (dockSnapAnim == animation) dockSnapAnim = null;
        if (cancelled[0] || dockDragging || isFinishing() || isDestroyed()) return;
        if (dockHandle == null || homeHandle == null) return;
        // 强制提交终态位置，保证动画结束后按钮一定停在屏幕内可见位置
        setDockPos(dockHandle, targetX, targetDockY);
        setDockPos(homeHandle, targetX, targetHomeY);
        if (rootView != null) rootView.requestLayout();
        scheduleDockIdleFade(300);
      }
    });
    dockSnapAnim = va;
    va.start();
  }

  /** 两个按钮紧贴拼成一整条竖向胶囊：贴边一侧直角，仅整组顶/底的内侧角为圆角，中间接缝由描边形成分隔线。 */
  private void updateDockBackgrounds() {
    if (dockHandle == null || homeHandle == null) return;
    boolean left = mgr.dockSide == 0;
    float r = ui(12);
    int stroke = UiTheme.strokePx(this, 1);
    int fill = 0x990F172A;
    int line = 0x44FFFFFF;
    if (left) {
      // 停靠左边缘：内侧为右侧，上方主页保留右上圆角，下方“+”保留右下圆角
      homeHandle.setBackground(ConsoleUi.radii(fill, new float[]{0, 0, r, r, 0, 0, 0, 0}, line, stroke));
      dockHandle.setBackground(ConsoleUi.radii(fill, new float[]{0, 0, 0, 0, r, r, 0, 0}, line, stroke));
    } else {
      // 停靠右边缘：内侧为左侧，上方主页保留左上圆角，下方“+”保留左下圆角
      homeHandle.setBackground(ConsoleUi.radii(fill, new float[]{r, r, 0, 0, 0, 0, 0, 0}, line, stroke));
      dockHandle.setBackground(ConsoleUi.radii(fill, new float[]{0, 0, 0, 0, 0, 0, r, r}, line, stroke));
    }
  }

  /** 贴边双按钮拖动：上下沿边缘滑动，横向拖过屏幕中线切换停靠侧，松手带过渡动画吸附到该侧。 */
  private void attachDockDrag(final View v) {
    v.setOnTouchListener((view, e) -> {
      int action = e.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN) {
        dockDragging = true;
        dockDragMoved = false;
        dockDownRawX = e.getRawX();
        dockDownRawY = e.getRawY();
        dockStartGroupX = dockLeft(dockHandle);
        dockStartGroupTop = Math.min(dockTop(dockHandle), dockTop(homeHandle));
        cancelDockSnapAnim();
        cancelDockIdleFade();
        dockHandle.setAlpha(1f);
        homeHandle.setAlpha(1f);
        return true;
      }
      if (action == MotionEvent.ACTION_MOVE) {
        if (!dockDragging) return true;
        float dx = e.getRawX() - dockDownRawX;
        float dy = e.getRawY() - dockDownRawY;
        if (!dockDragMoved && (dx * dx + dy * dy) > dotsSlop * dotsSlop) dockDragMoved = true;
        if (dockDragMoved && uiLayer != null) {
          int W = uiLayer.getWidth(), H = uiLayer.getHeight();
          int w = dockHandleW();
          int h = dockHandleH();
          int gap = ui(DOCK_GAP_DP);
          float nx = Math.max(0f, Math.min(Math.max(0f, W - w), dockStartGroupX + dx));
          float ntop = clampDockTop(dockStartGroupTop + dy, H);
          setDockPos(homeHandle, nx, ntop);
          setDockPos(dockHandle, nx, ntop + h + gap);
          int side = (nx + w / 2f) < W / 2f ? 0 : 1;
          if (side != mgr.dockSide) {
            mgr.dockSide = side;
            updateDockBackgrounds();
          }
        }
        return true;
      }
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        boolean moved = dockDragMoved;
        dockDragging = false;
        dockDragMoved = false;
        if (action == MotionEvent.ACTION_UP && !moved) view.performClick();
        if (moved) {
          if (uiLayer != null && uiLayer.getHeight() > 0) {
            float top = Math.min(dockTop(dockHandle), dockTop(homeHandle));
            mgr.dockYRatio = dockRatioForTop(top, uiLayer.getHeight());
          }
          updateDockBackgrounds();
          layoutDockHandles(true);
        } else {
          scheduleDockIdleFade(300);
        }
        return true;
      }
      return false;
    });
  }

  private void showDockHandle() {
    dockWantedVisible = true;
    if (dockHandle == null || homeHandle == null) return;
    cancelDockSnapAnim();
    cancelDockIdleFade();
    int W = uiLayer != null ? uiLayer.getWidth() : 0;
    int H = uiLayer != null ? uiLayer.getHeight() : 0;
    if (W > 0 && H > 0) {
      layoutDockHandles(false);
      dockHandle.setAlpha(DOCK_HANDLE_IDLE_ALPHA);
      homeHandle.setAlpha(DOCK_HANDLE_IDLE_ALPHA);
      dockHandle.setVisibility(View.VISIBLE);
      homeHandle.setVisibility(View.VISIBLE);
    } else {
      dockHandle.setVisibility(View.INVISIBLE);
      homeHandle.setVisibility(View.INVISIBLE);
    }
  }

  private void hideDockHandle() {
    dockWantedVisible = false;
    if (dockHandle != null) {
      cancelDockSnapAnim();
      cancelDockIdleFade();
      dockHandle.setVisibility(View.GONE);
    }
    if (homeHandle != null) {
      homeHandle.setVisibility(View.GONE);
    }
  }

  private int aliveBackgroundCount() {
    int n = 0;
    for (ConsoleManager.BgSession b : mgr.background) {
      if (b.sessionUuid != null && Client.getClientController(b.sessionUuid) != null) n++;
    }
    return n;
  }

  private int canvasDividerCount() {
    int d = 0;
    if (mgr.root != null) {
      List<ConsoleLayout.Divider> tmp = new ArrayList<>();
      ConsoleLayout.compute(mgr.root, 100, 100, new HashMap<>(), tmp, new ArrayList<>(), 1);
      d = tmp.size();
    }
    return d;
  }

  /** 画布管理：集中承载保存画布、我的画布、收编后台会话、恢复/关闭画布等画布级功能。 */
  private void showCanvasMenuSheet() {
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.console_canvas_menu_title))
      .setSubtitle(getString(R.string.console_sub_fmt, ConsoleTree.countLeaves(mgr.root), canvasDividerCount()));
    LinearLayout box = UiMenuRows.container(this);
    UiMenuRows.addAction(box, R.drawable.ui_ic_backup, true,
      getString(R.string.console_save_canvas), getString(R.string.console_save_sheet_sub), false, true, () -> {
        sheet.dismiss();
        AppData.uiHandler.postDelayed(this::showSaveSheet, 140);
      });
    int presetCount = ConsoleStore.list(this).size();
    UiMenuRows.addAction(box, R.drawable.ui_ic_console, true,
      getString(R.string.console_my_presets_fmt, presetCount),
      getString(R.string.console_canvas_presets_sub), false, true, () -> {
        sheet.dismiss();
        AppData.uiHandler.postDelayed(this::showPresetsSheet, 140);
      });
    UiMenuRows.addAction(box, R.drawable.ui_ic_full_win, true,
      getString(R.string.console_scale_row_fmt, mgr.scalePct),
      getString(R.string.console_scale_row_sub), false, true, () -> {
        sheet.dismiss();
        AppData.uiHandler.postDelayed(this::showScaleSheet, 140);
      });
    final int bg = aliveBackgroundCount();
    UiMenuRows.addAction(box, R.drawable.ui_ic_link, true,
      getString(R.string.console_import_bg_fmt, bg),
      getString(R.string.console_canvas_import_sub), false, true, () -> {
        sheet.dismiss();
        AppData.uiHandler.postDelayed(this::importBackground, 140);
      });
    if (bg == 0) box.getChildAt(box.getChildCount() - 1).setAlpha(0.45f);
    if (mgr.closedBackup != null) {
      UiMenuRows.addAction(box, R.drawable.ui_ic_refresh, true,
        getString(R.string.console_restore_canvas),
        getString(R.string.console_canvas_restore_sub), false, true, () -> {
          sheet.dismiss();
          AppData.uiHandler.postDelayed(this::restoreClosedCanvas, 140);
        });
    }
    UiMenuRows.addAction(box, R.drawable.ui_ic_close, true,
      getString(R.string.console_close_sheet_title),
      getString(R.string.console_canvas_close_sub), true, true, () -> {
        sheet.dismiss();
        AppData.uiHandler.postDelayed(this::showExitConfirmSheet, 140);
      });
    sheet.setContentView(box);
    sheet.addButton(getString(R.string.console_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, () -> { });
    sheet.show();
  }

  /** 应用画布显示缩放：直接改变所有窗格的投屏 PPI，并立即同步当前可见窗格、持久化到上次画布。 */
  private void applyConsoleScale(int newPct) {
    int pct = clampScalePct(newPct);
    if (pct == mgr.scalePct) return;
    mgr.scalePct = pct;
    syncPaneResolutions();
    persistCurrentCanvas();
  }

  /** 显示缩放调节弹窗：预设档位 + 5% 步进微调 + 恢复 100%，调整即时生效。 */
  private void showScaleSheet() {
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.console_scale_title))
      .setSubtitle(getString(R.string.console_scale_sub));
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(ui(2), ui(4), ui(2), ui(4));

    final TextView value = ConsoleUi.tv(this, "", 32f, UiTheme.primary(this), true);
    value.setGravity(Gravity.CENTER);
    box.addView(value, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    final TextView note = ConsoleUi.tv(this, "", 11.5f, UiTheme.textTertiary(this), false);
    note.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    nlp.topMargin = ui(4);
    box.addView(note, nlp);

    final Runnable[] refresh = new Runnable[1];
    LinearLayout stepper = new LinearLayout(this);
    stepper.setOrientation(LinearLayout.HORIZONTAL);
    TextView minus = UiButtons.create(this, getString(R.string.console_scale_dec), UiButtons.SECONDARY,
      v -> { applyConsoleScale(mgr.scalePct - SCALE_STEP); refresh[0].run(); });
    TextView reset = UiButtons.create(this, getString(R.string.console_scale_reset), UiButtons.SOFT,
      v -> { applyConsoleScale(ConsoleStore.DEFAULT_SCALE_PCT); refresh[0].run(); });
    TextView plus = UiButtons.create(this, getString(R.string.console_scale_inc), UiButtons.SECONDARY,
      v -> { applyConsoleScale(mgr.scalePct + SCALE_STEP); refresh[0].run(); });
    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, ui(44), 1f);
    dlp.rightMargin = ui(8);
    stepper.addView(minus, dlp);
    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ui(44), 1.5f);
    rlp.rightMargin = ui(8);
    stepper.addView(reset, rlp);
    stepper.addView(plus, new LinearLayout.LayoutParams(0, ui(44), 1f));
    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    slp.topMargin = ui(14);
    slp.bottomMargin = ui(12);
    box.addView(stepper, slp);

    LinearLayout presets = new LinearLayout(this);
    presets.setOrientation(LinearLayout.HORIZONTAL);
    final List<TextView> chips = new ArrayList<>();
    for (int i = 0; i < SCALE_PRESETS.length; i++) {
      final int pct = SCALE_PRESETS[i];
      TextView chip = UiButtons.create(this, getString(R.string.console_scale_value_fmt, pct), UiButtons.SECONDARY,
        v -> { applyConsoleScale(pct); refresh[0].run(); });
      LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ui(38), 1f);
      if (i < SCALE_PRESETS.length - 1) clp.rightMargin = ui(6);
      presets.addView(chip, clp);
      chips.add(chip);
    }
    box.addView(presets, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    refresh[0] = () -> {
      value.setText(getString(R.string.console_scale_value_fmt, mgr.scalePct));
      note.setText(R.string.console_scale_tip);
      for (int i = 0; i < chips.size(); i++) {
        TextView chip = chips.get(i);
        UiButtons.applyStyle(chip, SCALE_PRESETS[i] == mgr.scalePct ? UiButtons.SOFT : UiButtons.SECONDARY);
        chip.setTextSize(12.5f);
        chip.setMinHeight(0);
      }
    };
    refresh[0].run();
    sheet.setContentView(box);
    sheet.addButton(getString(R.string.console_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, () -> { });
    sheet.show();
  }

  /* ================= layout / render ================= */

  private String activeLeafUid() {
    if (mgr.root == null) return null;
    ConsoleNode t = ConsoleTree.findLeaf(mgr.root, mgr.activeUid);
    if (t == null) t = ConsoleTree.firstLeaf(mgr.root);
    if (t != null) mgr.activeUid = t.uid;
    return t == null ? null : t.uid;
  }

  private void selectLeaf(String uid) {
    if (uid == null) return;
    if (!uid.equals(mgr.activeUid)) {
      mgr.activeUid = uid;
      render();
    }
  }

  private boolean renderPosted = false;

  private void postRender() {
    if (renderPosted || rootView == null) return;
    renderPosted = true;
    rootView.post(() -> {
      renderPosted = false;
      if (isFinishing() || isDestroyed()) return;
      render();
      if (addSheet != null && addSheet.isShowing()) addSheet.onHostGeometryChanged();
    });
  }

  private final Runnable settleRotateRunnable = () -> {
    if (isFinishing() || isDestroyed() || rootView == null || canvasLayer == null) return;
    int w = canvasLayer.getWidth(), h = canvasLayer.getHeight();
    if (w > 0 && h > 0) {
      lastW = 0; // 强制按当前最终尺寸完整重算窗格与分隔线
      render();
      layoutDockHandles(false);
      if (addSheet != null && addSheet.isShowing()) addSheet.onHostGeometryChanged();
    }
  };

  private void render() {
    if (canvasLayer == null) return;
    // 正在 layout 流程中不得增删/重建子 View：否则新子 View 未经 measure 会以 0×0 参与布局
    if (rootView != null && rootView.isInLayout()) {
      postRender();
      return;
    }
    int W = canvasLayer.getWidth(), H = canvasLayer.getHeight();
    if (W <= 0 || H <= 0) {
      canvasLayer.post(this::render);
      return;
    }
    lastW = W;
    lastH = H;
    ConsoleLayout.compute(mgr.root, W, H, rects, divs, leaves, minPanePx);

    if (focusUid != null) {
      ConsoleNode f = ConsoleTree.findLeaf(mgr.root, focusUid);
      if (f == null) {
        focusUid = null;
      } else {
        ConsoleLayout.Rect full = new ConsoleLayout.Rect();
        full.set(0, 0, W, H);
        rects.clear();
        rects.put(f.uid, full);
        divs.clear();
        leaves.clear();
        leaves.add(f);
      }
    }

    boolean empty = mgr.root == null;
    if (emptyView != null) emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
    if (empty) refreshEmptyActions();
    boolean hideDock = empty || focusUid != null || (addSheet != null && addSheet.isShowing());
    if (dockHandle != null) {
      if (hideDock) {
        hideDockHandle();
      } else if (dockHandle.getVisibility() != View.VISIBLE) {
        showDockHandle();
      }
    }
    if (empty && focusUid != null) focusUid = null;

    // 1. 全部叶子（含被聚焦隐藏的）先确保 pane 存在
    List<ConsoleNode> all = new ArrayList<>();
    ConsoleTree.collect(mgr.root, all);
    // 清理已不在树上的 pane
    List<String> stale = new ArrayList<>();
    for (String uid : panes.keySet()) {
      boolean found = false;
      for (ConsoleNode lf : all) if (lf.uid.equals(uid)) { found = true; break; }
      if (!found) stale.add(uid);
    }
    for (String uid : stale) detachPane(uid);

    for (ConsoleNode leaf : all) {
      PaneHolder ph = ensurePane(leaf);
      if (focusUid != null && !focusUid.equals(leaf.uid)) {
        ph.root.setVisibility(View.GONE);
        setSurfaceMediaOverlay(ph, false);
        continue;
      }
      ConsoleLayout.Rect r = rects.get(leaf.uid);
      if (r == null) {
        ph.root.setVisibility(View.GONE);
        setSurfaceMediaOverlay(ph, false);
        continue;
      }
      ph.root.setVisibility(View.VISIBLE);
      FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) ph.root.getLayoutParams();
      if (lp == null) lp = new FrameLayout.LayoutParams(r.w, r.h);
      if (lp.width != r.w || lp.height != r.h || lp.leftMargin != r.x || lp.topMargin != r.y) {
        lp.width = r.w;
        lp.height = r.h;
        lp.leftMargin = r.x;
        lp.topMargin = r.y;
        ph.root.setLayoutParams(lp);
      }

      ensureSession(leaf);
      attach(ph, leaf);
      // 聚焦时把该窗格的 SurfaceView 提升到媒体覆盖层（sub-layer -1，仍在窗口 UI 之下），
      // 确保放大画面位于其它窗格 Surface 之上，不会被残留画面遮挡
      setSurfaceMediaOverlay(ph, focusUid != null);
      if (ph.controller != null && (ph.paneW != r.w || ph.paneH != r.h)) {
        ph.paneW = r.w;
        ph.paneH = r.h;
        ph.controller.setConsolePaneSize(r.w, r.h);
      }
      updateOverlay(ph, leaf);
      boolean active = leaf.uid.equals(mgr.activeUid);
      ph.dots.setActive(active);
      ph.border.setVisibility(active && focusUid == null && highlightActivePane ? View.VISIBLE : View.GONE);
    }

    // 2. 分隔棒
    rebuildDividers();

    // 3. 结构变化后同步受影响窗口的分辨率
    syncPaneResolutions();
  }

  private PaneHolder ensurePane(ConsoleNode leaf) {
    PaneHolder ph = panes.get(leaf.uid);
    if (ph != null) return ph;
    ph = new PaneHolder();
    ph.root = new FrameLayout(this);
    ph.root.setBackgroundColor(0xFF0F172A);
    final String uid = leaf.uid;

    // 窗格水平居中靠顶部三个小点：只用于长按弹出窗格菜单，普通点击/滑动由 Activity 放行穿透到投屏
    ph.dots = new ConsolePaneDots(this);
    FrameLayout.LayoutParams dotsLp = new FrameLayout.LayoutParams(ui(36), ui(DOTS_HEIGHT_DP), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    dotsLp.topMargin = ui(DOTS_TOP_DP);
    ph.root.addView(ph.dots, dotsLp);

    ph.overlay = ConsoleUi.tv(this, "", 12.5f, 0xFFFFFFFF, true);
    ph.overlay.setGravity(Gravity.CENTER);
    ph.overlay.setPadding(ui(14), ui(8), ui(14), ui(8));
    ph.overlay.setBackground(UiTheme.round(0xCC0F172A, ui(14)));
    ph.overlay.setVisibility(View.GONE);
    ph.overlay.setOnClickListener(v -> {
      ConsoleNode lf = ConsoleTree.findLeaf(mgr.root, uid);
      if (lf != null && lf.failed) {
        lf.failed = false;
        render();
      }
    });
    ph.root.addView(ph.overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

    ph.border = new View(this);
    ph.border.setBackground(UiTheme.roundStroke(0x00000000, 0, 0xFF3B82F6, ui(2.5f)));
    ph.border.setVisibility(View.GONE);
    ph.root.addView(ph.border, match());

    canvasLayer.addView(ph.root, match());
    panes.put(leaf.uid, ph);
    return ph;
  }

  private void updateOverlay(PaneHolder ph, ConsoleNode leaf) {
    if (ph.overlay == null) return;
    String text = null;
    if (leaf.offline) text = getString(R.string.console_offline);
    else if (leaf.failed) text = getString(R.string.console_failed);
    else if (leaf.loading) text = getString(R.string.console_loading);
    if (ph.dots != null) ph.dots.setVisibility(text == null ? View.VISIBLE : View.GONE);
    if (text == null) {
      if (ph.overlay.getVisibility() != View.GONE) ph.overlay.setVisibility(View.GONE);
      return;
    }
    if (!text.contentEquals(ph.overlay.getText())) ph.overlay.setText(text);
    if (ph.overlay.getVisibility() != View.VISIBLE) ph.overlay.setVisibility(View.VISIBLE);
    ph.overlay.setClickable(leaf.failed);
  }

  /* ================= session start / attach ================= */

  private void ensureSession(ConsoleNode leaf) {
    if (leaf.sessionUuid != null) {
      if (Client.getClientController(leaf.sessionUuid) != null) return;
      leaf.sessionUuid = null;
    }
    if (leaf.loading || leaf.failed || leaf.offline) return;
    if (leaf.pkg == null || leaf.pkg.isEmpty()) return;
    Device base = AppData.dbHelper.getByUUID(leaf.deviceUuid);
    if (base == null) {
      leaf.offline = true;
      return;
    }
    ConsoleLayout.Rect r = rects.get(leaf.uid);
    int w = r != null ? align8(r.w) : 720;
    int h = r != null ? align8(r.h) : 1280;
    if (leaf.resW <= 0 || leaf.resH <= 0) {
      leaf.resW = w;
      leaf.resH = h;
    }
    final Device d = base.clone(UUID.randomUUID().toString());
    leaf.dpi = consoleDpi(leaf.resW, leaf.resH);
    d.ppi = leaf.dpi;
    d.ephemeral = true;
    d.castMode = CastMode.APP;
    d.startApp = leaf.pkg;
    d.consoleHosted = true;
    d.launcherHosted = false;
    d.changeToFullOnConnect = false;
    d.dragResize = true;
    d.customResolutionOnConnect = true;
    d.customResolutionWidth = leaf.resW;
    d.customResolutionHeight = leaf.resH;
    d.showNavBarOnConnect = false;
    d.isAudio = false;
    d.useLocalKeyboard = false;
    d.listenClip = false;
    d.wakeOnConnect = false;
    d.lightOffOnConnect = false;
    d.reconnectOnClose = false;
    // 断开控制台只断开投屏镜像：不触发断开后熄屏/锁屏/电源恢复等副作用
    d.wakeOnConnectAdb = false;
    d.sleepOnConnectAdb = false;
    d.lockOnConnectAdb = false;
    d.unlockOnConnectAdb = false;
    d.wakeOnCloseAdb = false;
    d.sleepOnCloseAdb = false;
    d.lockOnCloseAdb = false;
    d.unlockOnCloseAdb = false;
    d.lockOnClose = false;
    d.screenOffOnClose = false;
    d.lightOnClose = false;
    final String leafUid = leaf.uid;
    final String suuid = d.uuid;
    leaf.loading = true;
    leaf.failed = false;
    Client.startDevice(d, ok -> runOnUiThread(() -> {
      if (isFinishing() || isDestroyed()) {
        if (ok) Client.sendAction(suuid, "close", null, 0);
        return;
      }
      ConsoleNode lf = ConsoleTree.findLeaf(mgr.root, leafUid);
      if (lf == null) {
        if (ok) Client.sendAction(suuid, "close", null, 0);
        return;
      }
      lf.loading = false;
      if (ok) lf.sessionUuid = suuid;
      else lf.failed = true;
      render();
    }), this);
  }

  private void attach(PaneHolder ph, ConsoleNode leaf) {
    if (leaf.sessionUuid == null) return;
    ClientController cc = Client.getClientController(leaf.sessionUuid);
    if (cc == null) return;
    View sv = cc.getTextureView();
    if (ph.sv == sv) {
      ph.controller = cc;
      return;
    }
    if (ph.sv != null && ph.sv.getParent() == ph.root) ph.root.removeView(ph.sv);
    if (sv.getParent() instanceof ViewGroup) ((ViewGroup) sv.getParent()).removeView(sv);
    ph.sv = sv;
    ph.mediaOverlay = false;
    // 新挂载的 SurfaceView 默认回到普通子层，随后由 render 按是否聚焦再决定是否提升
    if (sv instanceof android.view.SurfaceView) {
      ((android.view.SurfaceView) sv).setZOrderMediaOverlay(false);
    }
    ph.controller = cc;
    int w = ph.paneW > 0 ? ph.paneW : ViewGroup.LayoutParams.MATCH_PARENT;
    int h = ph.paneH > 0 ? ph.paneH : ViewGroup.LayoutParams.MATCH_PARENT;
    ph.root.addView(sv, 0, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
  }

  private void detach(PaneHolder ph) {
    if (ph.sv != null && ph.sv.getParent() == ph.root) ph.root.removeView(ph.sv);
    ph.sv = null;
    ph.mediaOverlay = false;
    ph.controller = null;
    ph.paneW = 0;
    ph.paneH = 0;
  }

  private void detachPane(String uid) {
    PaneHolder ph = panes.remove(uid);
    if (ph == null) return;
    detach(ph);
    if (ph.root.getParent() instanceof ViewGroup) ((ViewGroup) ph.root.getParent()).removeView(ph.root);
  }

  private void clearPanes() {
    for (PaneHolder ph : panes.values()) detach(ph);
    panes.clear();
    canvasLayer.removeAllViews();
    dividerLayer.removeAllViews();
    divViews.clear();
  }

  private void sendResize(ConsoleNode leaf, int w, int h) {
    if (leaf.sessionUuid == null) return;
    ClientController cc = Client.getClientController(leaf.sessionUuid);
    if (cc == null) return;
    cc.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent(w, h), 0);
  }

  private void syncPaneResolutions() {
    // 旋转/拖动等连续布局变化合并为一次下发，避免远端编码器与 DPI 被中间态尺寸反复重启
    boolean need = false;
    for (ConsoleNode lf : leaves) {
      if (lf.sessionUuid == null) continue;
      ConsoleLayout.Rect r = rects.get(lf.uid);
      if (r == null) continue;
      int w = align8(r.w), h = align8(r.h);
      int dpi = consoleDpi(w, h);
      if (w != lf.resW || h != lf.resH || dpi != lf.dpi) {
        need = true;
        break;
      }
    }
    if (!need) return;
    AppData.uiHandler.removeCallbacks(resyncResRunnable);
    AppData.uiHandler.postDelayed(resyncResRunnable, 180L);
    resyncPosted = true;
  }

  private void applyPaneResolutionsNow() {
    resyncPosted = false;
    if (isFinishing() || isDestroyed()) return;
    for (ConsoleNode lf : leaves) {
      if (lf.sessionUuid == null) continue;
      ConsoleLayout.Rect r = rects.get(lf.uid);
      if (r == null) continue;
      ClientController cc = Client.getClientController(lf.sessionUuid);
      if (cc == null) continue;
      int w = align8(r.w), h = align8(r.h);
      int dpi = consoleDpi(w, h);
      if (w == lf.resW && h == lf.resH && dpi == lf.dpi) continue;
      lf.resW = w;
      lf.resH = h;
      lf.dpi = dpi;
      cc.consoleResizeRemote(w, h, dpi, r.w, r.h);
    }
    persistCurrentCanvas();
  }

  /* ================= dividers & drag ================= */

  private FrameLayout.LayoutParams dividerLp(ConsoleLayout.Divider d) {
    FrameLayout.LayoutParams lp;
    if (d.dir == ConsoleNode.DIR_V) {
      lp = new FrameLayout.LayoutParams(ui(24), d.len);
      lp.leftMargin = d.cx - ui(12);
      lp.topMargin = d.cy;
    } else {
      lp = new FrameLayout.LayoutParams(d.len, ui(24));
      lp.leftMargin = d.cx;
      lp.topMargin = d.cy - ui(12);
    }
    return lp;
  }

  private View buildDivider(ConsoleLayout.Divider d) {
    FrameLayout hit = new FrameLayout(this);
    // 贯穿整条分割线的窄边界：深色描边 + 细亮芯，亮/暗画面上都能看清两个应用的边界
    View boundary = new View(this);
    boundary.setBackgroundColor(0xF20B1220);
    View core = new View(this);
    core.setBackgroundColor(0x66FFFFFF);
    if (d.dir == ConsoleNode.DIR_V) {
      hit.addView(boundary, new FrameLayout.LayoutParams(ui(2), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
      hit.addView(core, new FrameLayout.LayoutParams(ui(1), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
    } else {
      hit.addView(boundary, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui(2), Gravity.CENTER));
      hit.addView(core, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui(1), Gravity.CENTER));
    }
    View pill = new View(this);
    if (d.dir == ConsoleNode.DIR_V) {
      pill.setBackground(UiTheme.roundStroke(0xF2FFFFFF, ui(2.5f), 0x66000000, UiTheme.strokePx(this, 1.2f)));
      hit.addView(pill, new FrameLayout.LayoutParams(ui(5), ui(38), Gravity.CENTER));
    } else {
      pill.setBackground(UiTheme.roundStroke(0xF2FFFFFF, ui(2.5f), 0x66000000, UiTheme.strokePx(this, 1.2f)));
      hit.addView(pill, new FrameLayout.LayoutParams(ui(38), ui(5), Gravity.CENTER));
    }
    final ConsoleLayout.Divider info = d;
    hit.setOnTouchListener((v, e) -> {
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          startDrag(info, e);
          return true;
        case MotionEvent.ACTION_MOVE:
          if (drag != null) onDragMove(e);
          return true;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
          finishDrag();
          return true;
      }
      return false;
    });
    return hit;
  }

  private void rebuildDividers() {
    if (focusUid != null) {
      if (dividerLayer.getChildCount() > 0) {
        dividerLayer.removeAllViews();
        divViews.clear();
      }
      return;
    }
    // 原地复用并更新分隔棒尺寸参数，避免每次全量 removeAllViews 触发多余重建
    Set<String> validIds = new HashSet<>();
    for (ConsoleLayout.Divider d : divs) validIds.add(d.node.id);
    List<String> staleIds = new ArrayList<>();
    for (String id : divViews.keySet()) if (!validIds.contains(id)) staleIds.add(id);
    for (String id : staleIds) {
      View old = divViews.remove(id);
      if (old != null) dividerLayer.removeView(old);
    }
    boolean orderDirty = dividerLayer.getChildCount() != divs.size();
    if (!orderDirty) {
      for (int i = 0; i < divs.size(); i++) {
        if (divViews.get(divs.get(i).node.id) != dividerLayer.getChildAt(i)) { orderDirty = true; break; }
      }
    }
    if (orderDirty) {
      dividerLayer.removeAllViews();
      for (ConsoleLayout.Divider d : divs) {
        View v = buildDivider(d);
        dividerLayer.addView(v, dividerLp(d));
        divViews.put(d.node.id, v);
      }
    } else {
      for (ConsoleLayout.Divider d : divs) {
        View v = divViews.get(d.node.id);
        if (v == null) continue;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
        if (d.dir == ConsoleNode.DIR_V) {
          lp.width = ui(24);
          lp.height = d.len;
          lp.leftMargin = d.cx - ui(12);
          lp.topMargin = d.cy;
        } else {
          lp.width = d.len;
          lp.height = ui(24);
          lp.leftMargin = d.cx;
          lp.topMargin = d.cy - ui(12);
        }
        v.setLayoutParams(lp);
      }
    }
    dividerLayer.requestLayout();
    dividerLayer.invalidate();
  }

  private void startDrag(ConsoleLayout.Divider d, MotionEvent e) {
    if (d.node == null) return;
    DragSession s = new DragSession();
    s.node = d.node;
    s.dir = d.dir;
    s.startPos = d.dir == ConsoleNode.DIR_V ? e.getRawX() : e.getRawY();
    s.startRatio = d.node.ratio;
    s.span = Math.max(1, d.span);
    s.minRatio = Math.min(0.45f, Math.max(0.05f, minPanePx / s.span));
    s.affected = new HashSet<>();
    List<ConsoleNode> tmp = new ArrayList<>();
    ConsoleTree.collect(d.node.a, tmp);
    ConsoleTree.collect(d.node.b, tmp);
    for (ConsoleNode lf : tmp) s.affected.add(lf.uid);
    drag = s;
  }

  private void onDragMove(MotionEvent e) {
    DragSession s = drag;
    if (s == null) return;
    float pos = s.dir == ConsoleNode.DIR_V ? e.getRawX() : e.getRawY();
    float raw = s.startRatio + (pos - s.startPos) / s.span;
    s.node.ratio = Math.max(s.minRatio, Math.min(1f - s.minRatio, raw));
    s.moved = true;
    relayoutDuringDrag();
  }

  private void relayoutDuringDrag() {
    if (lastW <= 0 || lastH <= 0) return;
    ConsoleLayout.compute(mgr.root, lastW, lastH, rects, divs, leaves, minPanePx);
    for (ConsoleNode leaf : leaves) {
      PaneHolder ph = panes.get(leaf.uid);
      ConsoleLayout.Rect r = rects.get(leaf.uid);
      if (ph == null || r == null) continue;
      FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) ph.root.getLayoutParams();
      if (lp == null) lp = new FrameLayout.LayoutParams(r.w, r.h);
      if (lp.width != r.w || lp.height != r.h || lp.leftMargin != r.x || lp.topMargin != r.y) {
        lp.width = r.w;
        lp.height = r.h;
        lp.leftMargin = r.x;
        lp.topMargin = r.y;
        ph.root.setLayoutParams(lp);
      }
      // 拖动中直接拉伸当前画面铺满新窗格（不保持比例），但不发送远端分辨率
      if (ph.controller != null && (ph.paneW != r.w || ph.paneH != r.h)) {
        ph.controller.setConsoleStretchSize(r.w, r.h);
        if (ph.sv != null) {
          ViewGroup.LayoutParams slp = ph.sv.getLayoutParams();
          if (slp != null && (slp.width != r.w || slp.height != r.h)) {
            slp.width = r.w;
            slp.height = r.h;
            ph.sv.setLayoutParams(slp);
          }
        }
      }
    }
    for (ConsoleLayout.Divider d : divs) {
      View v = divViews.get(d.node.id);
      if (v == null) continue;
      FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
      if (lp == null) continue;
      if (d.dir == ConsoleNode.DIR_V) {
        lp.width = ui(24);
        lp.height = d.len;
        lp.leftMargin = d.cx - ui(12);
        lp.topMargin = d.cy;
      } else {
        lp.width = d.len;
        lp.height = ui(24);
        lp.leftMargin = d.cx;
        lp.topMargin = d.cy - ui(12);
      }
      v.setLayoutParams(lp);
    }
  }

  private void finishDrag() {
    DragSession s = drag;
    if (s == null) return;
    drag = null;
    if (!s.moved) return;
    int changed = s.affected.size();
    int total = ConsoleTree.countLeaves(mgr.root);
    // 松手后统一重排窗格并下发一次最终分辨率；等待新画面期间保持当前画面拉伸显示
    render();
    toast(getString(R.string.console_toast_resized_fmt, changed, Math.max(0, total - changed)));
  }

  /* ================= add sheet ================= */

  private static boolean appInTree(ConsoleNode tree, String pkg, String deviceUuid) {
    if (tree == null) return false;
    List<ConsoleNode> lvs = new ArrayList<>();
    ConsoleTree.collect(tree, lvs);
    for (ConsoleNode lf : lvs) {
      if (pkg.equals(lf.pkg) && deviceUuid.equals(lf.deviceUuid)) return true;
    }
    return false;
  }

  private final ConsoleAddSheet.Host addHost = new ConsoleAddSheet.Host() {
    @Override public ConsoleNode root() { return mgr.root; }

    @Override public Map<String, ConsoleLayout.Rect> rects() { return rects; }

    @Override public int canvasW() { return canvasLayer.getWidth(); }

    @Override public int canvasH() { return canvasLayer.getHeight(); }

    @Override public String activeUid() { return activeLeafUid(); }

    @Override public List<Device> devices() {
      ArrayList<Device> list = new ArrayList<>();
      if (AppData.dbHelper != null) list.addAll(AppData.dbHelper.getAll());
      return list;
    }

    @Override public boolean isAppRunning(String pkg, String deviceUuid) {
      // 「运行中」= 不在当前画布、但在后台会话或其它投屏实例中运行（可选，加入时优先接管会话）
      if (pkg == null || deviceUuid == null || appInTree(mgr.root, pkg, deviceUuid)) return false;
      if (appInTree(mgr.closedBackup, pkg, deviceUuid)) return true;
      for (ConsoleManager.BgSession b : mgr.background) {
        if (pkg.equals(b.pkg) && deviceUuid.equals(b.deviceUuid)
          && b.sessionUuid != null && Client.getClientController(b.sessionUuid) != null) {
          return true;
        }
      }
      return Client.isAppRunningOnDevice(deviceUuid, pkg);
    }

    @Override public boolean isAppInCanvas(String pkg, String deviceUuid) {
      // 仅「当前画布中」的应用不可重复选择
      return pkg != null && deviceUuid != null && appInTree(mgr.root, pkg, deviceUuid);
    }

    @Override public void onTargetPicked(String uid) {
      if (uid == null) return;
      mgr.activeUid = uid;
      render();
    }

    @Override public void onPreviewChanged(ConsoleTree.Preview p, String appName) {
      applyPreview(p, appName);
    }

    @Override public void onConfirm(String pkg, String appName, Device device, int dir, int side) {
      confirmAdd(pkg, appName, device, dir, side);
    }

    @Override public void onCanvasMenu() {
      showCanvasMenuSheet();
    }

    @Override public void onDismiss() {
      addSheet = null;
      highlightActivePane = false;
      if (focusUid == null) showDockHandle();
      applyPreview(null, null);
      render();
    }
  };

  private void openAddSheet(int forceDir) {
    if (addSheet != null && addSheet.isShowing()) return;
    if (mgr.root != null && rects.isEmpty()) render();
    highlightActivePane = false;
    hideDockHandle();
    addSheet = new ConsoleAddSheet(this, addHost, sheetHost);
    if (forceDir >= 0) addSheet.setDir(forceDir);
    render();
  }

  private void confirmAdd(String pkg, String appName, Device device, int dir, int side) {
    if (pkg == null || device == null) return;
    String target = activeLeafUid();
    ConsoleNode leaf = ConsoleNode.leaf(mgr.newUid(), mgr.newId(), pkg, appName, device.uuid, device.name);
    // 「运行中」应用加入画布：若已有移出画布的后台投屏会话在跑，直接接管该会话，不重复开流
    for (Iterator<ConsoleManager.BgSession> it = mgr.background.iterator(); it.hasNext(); ) {
      ConsoleManager.BgSession b = it.next();
      if (b.sessionUuid != null && pkg.equals(b.pkg) && device.uuid.equals(b.deviceUuid)
          && Client.getClientController(b.sessionUuid) != null) {
        leaf.sessionUuid = b.sessionUuid;
        leaf.resW = b.resW;
        leaf.resH = b.resH;
        // 接管后台会话时 dpi 置 0，交由 render 后 syncPaneResolutions 按当前缩放比例统一下发
        leaf.dpi = 0;
        it.remove();
        break;
      }
    }
    if (mgr.root == null) {
      mgr.root = leaf;
      mgr.activeUid = leaf.uid;
      toast(getString(R.string.console_toast_first_fmt, appName));
    } else {
      mgr.root = ConsoleTree.insertLeaf(mgr.root, leaf, target, dir, side, mgr.newId());
      mgr.activeUid = leaf.uid;
      toast(getString(R.string.console_toast_added_fmt, appName, sideText(dir, side)));
    }
    if (addSheet != null && addSheet.isShowing()) addSheet.dismiss();
    else {
      showDockHandle();
      applyPreview(null, null);
    }
    persistCurrentCanvas();
    render();
  }

  private String sideText(int dir, int side) {
    if (dir == ConsoleNode.DIR_H) {
      return side == 0 ? getString(R.string.console_side_top) : getString(R.string.console_side_bottom);
    }
    return side == 0 ? getString(R.string.console_side_left) : getString(R.string.console_side_right);
  }

  private void applyPreview(ConsoleTree.Preview p, String appName) {
    if (p == null || p.newRect == null) {
      keepBox.setVisibility(View.GONE);
      ghostBox.setVisibility(View.GONE);
      return;
    }
    if (p.oldRect != null) {
      keepBox.setVisibility(View.VISIBLE);
      FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(p.oldRect.w, p.oldRect.h);
      lp.leftMargin = p.oldRect.x;
      lp.topMargin = p.oldRect.y;
      keepBox.setLayoutParams(lp);
      keepTag.setText(getString(R.string.console_keep_tag_fmt, p.targetAppName == null ? "" : p.targetAppName));
    } else {
      keepBox.setVisibility(View.GONE);
    }
    ghostBox.setVisibility(View.VISIBLE);
    FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(p.newRect.w, p.newRect.h);
    glp.leftMargin = p.newRect.x;
    glp.topMargin = p.newRect.y;
    ghostBox.setLayoutParams(glp);
    String pos = sideText(p.dir, p.side);
    if (appName != null) {
      ghostTag.setText(getString(R.string.console_ghost_fmt, appName, pos));
      ghostRes.setText(getString(R.string.console_ghost_res_fmt, align8(p.newRect.w), align8(p.newRect.h)));
    } else {
      ghostTag.setText(getString(R.string.console_ghost_wait_fmt, pos));
      ghostRes.setText(getString(R.string.console_ghost_wait_sub));
    }
  }

  /* ================= per-tile pop ================= */

  private void showTilePop(String uid) {
    ConsoleNode lf = ConsoleTree.findLeaf(mgr.root, uid);
    if (lf == null) return;
    mgr.activeUid = uid;
    highlightActivePane = false;
    render();
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(lf.appName == null ? lf.pkg : lf.appName)
      .setSubtitle((lf.deviceName == null ? "" : lf.deviceName + " · ") + (lf.resW > 0 ? lf.resW + "×" + lf.resH : "…"));
    LinearLayout box = UiMenuRows.container(this);
    UiMenuRows.addAction(box, R.drawable.ui_ic_minimize, true, getString(R.string.console_tile_remove),
      getString(R.string.console_tile_remove_sub), false, false, () -> {
        sheet.dismiss();
        removeLeaf(uid, false);
      });
    if (uid.equals(focusUid)) {
      // 已处于放大状态：同一菜单项变为“还原”，点击恢复平铺画布
      UiMenuRows.addAction(box, R.drawable.ui_ic_shrink, true, getString(R.string.console_tile_restore),
        getString(R.string.console_tile_restore_sub), false, false, () -> {
          sheet.dismiss();
          exitFocus();
        });
    } else {
      UiMenuRows.addAction(box, R.drawable.ui_ic_full_win, true, getString(R.string.console_tile_focus),
        getString(R.string.console_tile_focus_sub), false, false, () -> {
          sheet.dismiss();
          focusLeaf(uid);
        });
    }
    UiMenuRows.addAction(box, R.drawable.ui_ic_refresh, true, getString(R.string.console_tile_restart_app),
      getString(R.string.console_tile_restart_app_sub), false, false, () -> {
        sheet.dismiss();
        restartLeafApp(uid);
      });
    UiMenuRows.addAction(box, R.drawable.ui_ic_close, true, getString(R.string.console_tile_disconnect),
      getString(R.string.console_tile_disconnect_sub), true, false, () -> {
        sheet.dismiss();
        closeLeafWithStopApp(uid);
      });
    sheet.setContentView(box);
    sheet.addButton(getString(R.string.console_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, () -> { });
    sheet.show();
  }

  /** 关闭投屏：先关闭目标应用并销毁常驻扩展屏，再断开投屏连接并移出画布。 */
  private void closeLeafWithStopApp(String uid) {
    ConsoleNode lf = ConsoleTree.findLeaf(mgr.root, uid);
    if (lf == null) return;
    Device dev = lf.deviceUuid == null ? null : AppData.dbHelper.getByUUID(lf.deviceUuid);
    if (dev == null || lf.pkg == null || lf.pkg.isEmpty()) {
      removeLeaf(uid, true);
      return;
    }
    final String appName = lf.appName == null ? lf.pkg : lf.appName;
    toast(getString(R.string.console_toast_closing_app_fmt, appName));
    new Thread(() -> {
      try {
        top.saymzx.easycontrol.app.scrcpy.VdHolderManager.releaseResidentDisplay(dev, lf.pkg, true);
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      AppData.uiHandler.post(() -> {
        if (isFinishing() || isDestroyed()) return;
        ConsoleNode cur = ConsoleTree.findLeaf(mgr.root, uid);
        if (cur == null) return;
        removeLeaf(uid, true);
      });
    }, "lc-console-close-app").start();
  }

  /** 重启当前扩展屏上的应用：先关闭应用并销毁常驻扩展屏，再在同一窗格重新建立会话。 */
  private void restartLeafApp(String uid) {
    ConsoleNode lf = ConsoleTree.findLeaf(mgr.root, uid);
    if (lf == null || lf.pkg == null || lf.deviceUuid == null) return;
    Device dev = AppData.dbHelper.getByUUID(lf.deviceUuid);
    if (dev == null) {
      toast(getString(R.string.console_offline));
      return;
    }
    lf.loading = true;
    lf.failed = false;
    render();
    new Thread(() -> {
      try {
        top.saymzx.easycontrol.app.scrcpy.VdHolderManager.releaseResidentDisplay(dev, lf.pkg, true);
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      AppData.uiHandler.post(() -> {
        if (isFinishing() || isDestroyed()) return;
        ConsoleNode cur = ConsoleTree.findLeaf(mgr.root, uid);
        if (cur == null) return;
        if (cur.sessionUuid != null) {
          Client.sendAction(cur.sessionUuid, "close", null, 0);
          cur.sessionUuid = null;
        }
        cur.loading = false;
        cur.failed = false;
        cur.offline = false;
        ensureSession(cur);
        render();
        toast(getString(R.string.console_toast_restart_app_fmt, cur.appName == null ? cur.pkg : cur.appName));
      });
    }, "lc-console-restart-app").start();
  }

  private void focusLeaf(String uid) {
    ConsoleNode lf = ConsoleTree.findLeaf(mgr.root, uid);
    if (lf == null) return;
    focusUid = uid;
    mgr.activeUid = uid;
    render();
    toast(getString(R.string.console_toast_focus_fmt, lf.appName == null ? lf.pkg : lf.appName));
  }

  private void exitFocus() {
    if (focusUid == null) return;
    focusUid = null;
    render();
    toast(getString(R.string.console_toast_exit_focus));
  }

  /* ================= remove / close / restore ================= */

  private void pushBackground(ConsoleNode lf) {
    if (lf == null || lf.sessionUuid == null) return;
    if (Client.getClientController(lf.sessionUuid) == null) return;
    for (ConsoleManager.BgSession b : mgr.background) {
      if (lf.sessionUuid.equals(b.sessionUuid)) return;
    }
    ConsoleManager.BgSession b = new ConsoleManager.BgSession();
    b.sessionUuid = lf.sessionUuid;
    b.pkg = lf.pkg;
    b.appName = lf.appName;
    b.deviceUuid = lf.deviceUuid;
    b.deviceName = lf.deviceName;
    b.resW = lf.resW;
    b.resH = lf.resH;
    mgr.background.add(b);
  }

  private void removeLeaf(String uid, boolean disconnect) {
    ConsoleNode lf = ConsoleTree.findLeaf(mgr.root, uid);
    if (lf == null) return;
    if (disconnect) {
      if (lf.sessionUuid != null) Client.sendAction(lf.sessionUuid, "close", null, 0);
    } else {
      pushBackground(lf);
    }
    detachPane(uid);
    mgr.root = ConsoleTree.removeLeaf(mgr.root, uid);
    if (mgr.activeUid == null || mgr.activeUid.equals(uid)) {
      ConsoleNode f = ConsoleTree.firstLeaf(mgr.root);
      mgr.activeUid = f == null ? null : f.uid;
    }
    if (focusUid != null && focusUid.equals(uid)) focusUid = null;
    if (mgr.root == null) {
      mgr.lastExitTree = null;
      mgr.scalePct = ConsoleStore.DEFAULT_SCALE_PCT;
      ConsoleStore.clearLastCanvas(this);
    } else {
      persistCurrentCanvas();
    }
    render();
    String name = lf.appName == null ? lf.pkg : lf.appName;
    toast(disconnect ? getString(R.string.console_toast_disconnected_fmt, name)
      : getString(R.string.console_toast_removed_fmt, name));
  }

  private void restoreClosedCanvas() {
    if (mgr.closedBackup == null) {
      toast(getString(R.string.console_toast_no_preset));
      return;
    }
    mgr.root = mgr.closedBackup;
    mgr.closedBackup = null;
    List<ConsoleNode> lvs = new ArrayList<>();
    ConsoleTree.collect(mgr.root, lvs);
    for (ConsoleNode lf : lvs) {
      lf.loading = false;
      lf.failed = false;
      lf.offline = false;
      if (lf.sessionUuid != null && Client.getClientController(lf.sessionUuid) == null) lf.sessionUuid = null;
    }
    mgr.activeUid = mgr.closedBackupActive;
    if (ConsoleTree.findLeaf(mgr.root, mgr.activeUid) == null) {
      ConsoleNode f = ConsoleTree.firstLeaf(mgr.root);
      mgr.activeUid = f == null ? null : f.uid;
    }
    persistCurrentCanvas();
    render();
    toast(getString(R.string.console_toast_restored_fmt, lvs.size()));
  }

  private void importBackground() {
    if (mgr.background.isEmpty()) {
      toast(getString(R.string.console_toast_no_bg));
      return;
    }
    int n = 0;
    for (Iterator<ConsoleManager.BgSession> it = mgr.background.iterator(); it.hasNext(); ) {
      ConsoleManager.BgSession b = it.next();
      if (b.sessionUuid == null || Client.getClientController(b.sessionUuid) == null) {
        it.remove();
        continue;
      }
      ConsoleNode leaf = ConsoleNode.leaf(mgr.newUid(), mgr.newId(), b.pkg, b.appName, b.deviceUuid, b.deviceName);
      leaf.sessionUuid = b.sessionUuid;
      leaf.resW = b.resW;
      leaf.resH = b.resH;
      if (mgr.root == null) {
        mgr.root = leaf;
        mgr.activeUid = leaf.uid;
      } else {
        String target = activeLeafUid();
        ConsoleLayout.Rect tr = target != null ? rects.get(target) : null;
        int dir = (tr != null && tr.w >= tr.h * 1.05f) ? ConsoleNode.DIR_V : ConsoleNode.DIR_H;
        mgr.root = ConsoleTree.insertLeaf(mgr.root, leaf, target, dir, 1, mgr.newId());
        mgr.activeUid = leaf.uid;
      }
      it.remove();
      n++;
    }
    persistCurrentCanvas();
    render();
    if (n > 0) toast(getString(R.string.console_toast_imported_fmt, n));
    else toast(getString(R.string.console_toast_no_bg));
  }

  /* ================= save / presets ================= */

  private void showSaveSheet() {
    if (mgr.root == null) {
      toast(getString(R.string.console_toast_saved_empty));
      return;
    }
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.console_save_sheet_title))
      .setSubtitle(getString(R.string.console_save_sheet_sub));
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    ConsolePreviewView pv = new ConsolePreviewView(this);
    pv.setTree(mgr.root);
    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui(112));
    box.addView(pv, plp);

    final EditText nameInput = new EditText(this);
    nameInput.setSingleLine(true);
    nameInput.setTextSize(14f);
    nameInput.setTextColor(UiTheme.text(this));
    nameInput.setHintTextColor(UiTheme.textTertiary(this));
    nameInput.setHint(R.string.console_save_name_hint);
    nameInput.setInputType(InputType.TYPE_CLASS_TEXT);
    nameInput.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(this), ui(12), UiTheme.divider(this), UiTheme.strokePx(this, 1)));
    nameInput.setPadding(ui(12), ui(10), ui(12), ui(10));
    int n = ConsoleTree.countLeaves(mgr.root);
    String defaultName = mgr.currentPresetName != null ? mgr.currentPresetName : getString(R.string.console_default_preset_name, n);
    if (mgr.currentPresetId != null) {
      ConsoleStore.Preset existing = ConsoleStore.find(this, mgr.currentPresetId);
      if (existing != null) defaultName = existing.name;
    }
    nameInput.setText(defaultName);
    nameInput.setSelection(nameInput.getText().length());
    LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    nlp.topMargin = ui(10);
    box.addView(nameInput, nlp);

    List<ConsoleNode> lvs = new ArrayList<>();
    ConsoleTree.collect(mgr.root, lvs);
    StringBuilder devs = new StringBuilder();
    Set<String> seen = new HashSet<>();
    for (ConsoleNode lf : lvs) {
      String dn = lf.deviceName == null ? "" : lf.deviceName;
      if (seen.add(dn)) {
        if (devs.length() > 0) devs.append("、");
        devs.append(dn);
      }
    }
    TextView meta = ConsoleUi.tv(this, getString(R.string.console_save_meta_fmt, n, devs.toString()), 11.5f, UiTheme.textTertiary(this), false);
    meta.setPadding(0, ui(8), 0, 0);
    box.addView(meta);

    sheet.setContentView(box);
    sheet.addButtonView(getString(R.string.console_save_copy), UiBottomSheetDialog.BUTTON_SECONDARY,
      (UiBottomSheetDialog.ButtonHandler) d -> {
        commitSave(nameInput.getText().toString(), true);
        return true;
      });
    sheet.addButtonView(getString(R.string.console_save_confirm), UiBottomSheetDialog.BUTTON_PRIMARY,
      (UiBottomSheetDialog.ButtonHandler) d -> {
        commitSave(nameInput.getText().toString(), false);
        return true;
      });
    sheet.show();
  }

  private void commitSave(String name, boolean asCopy) {
    if (mgr.root == null) return;
    String nm = name == null ? "" : name.trim();
    if (nm.isEmpty()) nm = getString(R.string.console_default_preset_name, ConsoleTree.countLeaves(mgr.root));
    String id = (!asCopy && mgr.currentPresetId != null) ? mgr.currentPresetId : null;
    ConsoleStore.Preset p = ConsoleStore.upsert(this, id, nm, mgr.root, mgr.scalePct);
    mgr.currentPresetId = p.id;
    mgr.currentPresetName = p.name;
    toast(getString(R.string.console_toast_saved_fmt, p.name));
  }

  private void showPresetsSheet() {
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.console_presets_title))
      .setSubtitle(getString(R.string.console_presets_sub));
    final TextView countBadge = ConsoleUi.tv(this, "", 11f, UiTheme.primary(this), true);
    countBadge.setGravity(Gravity.CENTER);
    countBadge.setPadding(ui(10), 0, ui(10), 0);
    countBadge.setBackground(UiTheme.round(UiTheme.primarySoft(this), ui(999)));
    LinearLayout.LayoutParams cbl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui(24));
    cbl.rightMargin = ui(4);
    countBadge.setLayoutParams(cbl);
    sheet.addHeaderAction(countBadge);

    LinearLayout box = UiMenuRows.container(this);
    box.setPadding(ui(2), ui(4), ui(2), ui(4));
    final Runnable[] rebuild = new Runnable[1];
    rebuild[0] = () -> {
      box.removeAllViews();
      List<ConsoleStore.Preset> list = ConsoleStore.list(this);
      countBadge.setText(getString(R.string.console_presets_count_badge_fmt, list.size()));
      if (list.isEmpty()) {
        TextView empty = ConsoleUi.tv(this, getString(R.string.console_preset_empty), 13f, UiTheme.textTertiary(this), false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, ui(32), 0, ui(32));
        box.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return;
      }
      for (int i = 0; i < list.size(); i++) {
        View card = presetCard(list.get(i), sheet, rebuild);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = i < list.size() - 1 ? ui(12) : ui(2);
        box.addView(card, lp);
      }
    };
    rebuild[0].run();
    sheet.setContentView(box);
    sheet.addButton(getString(R.string.console_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, () -> { });
    sheet.show();
  }

  /** 我的画布卡片：上下两段式。上段为缩略图 + 标题/元信息/状态胶囊，下段为独立等宽按钮栏，避免横向挤压。 */
  private View presetCard(final ConsoleStore.Preset p, final UiBottomSheetDialog sheet, final Runnable[] rebuild) {
    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setBackground(UiTheme.roundStroke(UiTheme.surface(this), ui(18), UiTheme.divider(this), UiTheme.strokePx(this, 1)));

    // ---- 上段：信息区 ----
    LinearLayout infoRow = new LinearLayout(this);
    infoRow.setOrientation(LinearLayout.HORIZONTAL);
    infoRow.setGravity(Gravity.CENTER_VERTICAL);
    infoRow.setPadding(ui(14), ui(14), ui(14), ui(12));

    FrameLayout thumbFrame = new FrameLayout(this);
    thumbFrame.setBackground(UiTheme.round(0xFF0B1120, ui(12)));
    thumbFrame.setClipToOutline(true);
    ConsolePreviewView thumb = new ConsolePreviewView(this);
    thumb.setTree(p.tree);
    thumbFrame.addView(thumb, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ui(108), ui(68));
    tlp.rightMargin = ui(14);
    infoRow.addView(thumbFrame, tlp);

    LinearLayout col = new LinearLayout(this);
    col.setOrientation(LinearLayout.VERTICAL);
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    infoRow.addView(col, clp);

    int total = ConsoleTree.countLeaves(p.tree);
    int reusable = countReusable(p.tree);
    int offline = countOffline(p.tree);
    boolean isCur = p.id != null && p.id.equals(mgr.currentPresetId);

    LinearLayout titleRow = new LinearLayout(this);
    titleRow.setOrientation(LinearLayout.HORIZONTAL);
    titleRow.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = ConsoleUi.tv(this, p.name, 14.5f, UiTheme.text(this), true);
    title.setSingleLine(true);
    title.setEllipsize(TextUtils.TruncateAt.END);
    titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    if (isCur) {
      TextView curBadge = ConsoleUi.tv(this, getString(R.string.console_preset_cur), 9.5f, UiTheme.primary(this), true);
      curBadge.setGravity(Gravity.CENTER);
      curBadge.setPadding(ui(7), 0, ui(7), 0);
      curBadge.setBackground(UiTheme.round(UiTheme.primarySoft(this), ui(999)));
      LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui(20));
      cblp.leftMargin = ui(8);
      titleRow.addView(curBadge, cblp);
    }
    col.addView(titleRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    String date = android.text.format.DateFormat.format("MM-dd HH:mm", p.updatedAt).toString();
    TextView meta = ConsoleUi.tv(this, getString(R.string.console_preset_meta_fmt, total, date), 11.5f, UiTheme.textSecondary(this), false);
    meta.setSingleLine(true);
    meta.setEllipsize(TextUtils.TruncateAt.END);
    LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    mlp.topMargin = ui(5);
    col.addView(meta, mlp);

    String statusTxt = offline > 0
      ? getString(R.string.console_preset_offline_short_fmt, offline)
      : getString(R.string.console_preset_reusable_short_fmt, reusable);
    TextView status = ConsoleUi.tv(this, statusTxt, 10f, offline > 0 ? UiTheme.warning(this) : UiTheme.success(this), true);
    status.setGravity(Gravity.CENTER);
    status.setSingleLine(true);
    status.setBackground(UiTheme.round(offline > 0 ? UiTheme.warningSoft(this) : UiTheme.successSoft(this), ui(999)));
    LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui(22));
    stlp.topMargin = ui(7);
    col.addView(status, stlp);

    card.addView(infoRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    // ---- 分隔线 ----
    View line = new View(this);
    line.setBackgroundColor(UiTheme.divider(this));
    LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui(0.6f)));
    ll.setMargins(ui(14), 0, ui(14), 0);
    card.addView(line, ll);

    // ---- 下段：独立按钮栏（重命名 / 删除 / 加载） ----
    LinearLayout ops = new LinearLayout(this);
    ops.setOrientation(LinearLayout.HORIZONTAL);
    ops.setGravity(Gravity.CENTER_VERTICAL);
    ops.setPadding(ui(12), ui(10), ui(12), ui(10));

    TextView rename = UiButtons.create(this, getString(R.string.console_preset_rename), UiButtons.SECONDARY, v -> showRenameSheet(p, rebuild));
    rename.setTextSize(12.5f);
    rename.setMinHeight(0);
    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ui(38), 1f);
    rlp.rightMargin = ui(8);
    ops.addView(rename, rlp);

    TextView del = UiButtons.create(this, getString(R.string.console_preset_delete), UiButtons.DANGER, v -> confirmDeletePreset(p, rebuild));
    del.setTextSize(12.5f);
    del.setMinHeight(0);
    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, ui(38), 1f);
    dlp.rightMargin = ui(8);
    ops.addView(del, dlp);

    TextView load = UiButtons.create(this, getString(R.string.console_preset_load), UiButtons.PRIMARY, v -> {
      sheet.dismiss();
      AppData.uiHandler.postDelayed(() -> loadPreset(p), 120);
    });
    load.setTextSize(13f);
    load.setMinHeight(0);
    ops.addView(load, new LinearLayout.LayoutParams(0, ui(38), 1.2f));

    card.addView(ops, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return card;
  }

  private int countReusable(ConsoleNode tree) {
    List<ConsoleNode> lvs = new ArrayList<>();
    ConsoleTree.collect(tree, lvs);
    int n = 0;
    Set<String> used = new HashSet<>();
    for (ConsoleNode spec : lvs) {
      for (ConsoleManager.BgSession b : mgr.background) {
        if (b.sessionUuid == null || used.contains(b.sessionUuid)) continue;
        if (b.pkg != null && b.pkg.equals(spec.pkg) && b.deviceUuid != null && b.deviceUuid.equals(spec.deviceUuid)
          && Client.getClientController(b.sessionUuid) != null) {
          used.add(b.sessionUuid);
          n++;
          break;
        }
      }
    }
    return n;
  }

  private int countOffline(ConsoleNode tree) {
    List<ConsoleNode> lvs = new ArrayList<>();
    ConsoleTree.collect(tree, lvs);
    int n = 0;
    for (ConsoleNode lf : lvs) {
      if (AppData.dbHelper == null || AppData.dbHelper.getByUUID(lf.deviceUuid) == null) n++;
    }
    return n;
  }

  private void showRenameSheet(final ConsoleStore.Preset p, final Runnable[] rebuild) {
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false).setTitle(getString(R.string.console_rename_title));
    EditText input = new EditText(this);
    input.setSingleLine(true);
    input.setTextSize(14f);
    input.setTextColor(UiTheme.text(this));
    input.setHint(R.string.console_rename_hint);
    input.setHintTextColor(UiTheme.textTertiary(this));
    input.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(this), ui(12), UiTheme.divider(this), UiTheme.strokePx(this, 1)));
    input.setPadding(ui(12), ui(10), ui(12), ui(10));
    input.setText(p.name);
    input.setSelection(input.getText().length());
    LinearLayout wrap = new LinearLayout(this);
    wrap.setOrientation(LinearLayout.VERTICAL);
    wrap.setPadding(ui(2), ui(4), ui(2), ui(4));
    wrap.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    sheet.setContentView(wrap);
    sheet.addButton(getString(R.string.console_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, () -> { });
    sheet.addButtonView(getString(R.string.console_ok), UiBottomSheetDialog.BUTTON_PRIMARY,
      (UiBottomSheetDialog.ButtonHandler) d -> {
        String nm = input.getText().toString().trim();
        if (!nm.isEmpty()) {
          ConsoleStore.rename(this, p.id, nm);
          if (p.id.equals(mgr.currentPresetId)) mgr.currentPresetName = nm;
          if (rebuild != null && rebuild[0] != null) rebuild[0].run();
        }
        return true;
      });
    sheet.show();
  }

  private void confirmDeletePreset(final ConsoleStore.Preset p, final Runnable[] rebuild) {
    final UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.console_preset_delete_title))
      .setSubtitle(getString(R.string.console_preset_delete_msg_fmt, p.name));
    LinearLayout box = new LinearLayout(this);
    sheet.setContentView(box);
    sheet.addButton(getString(R.string.console_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, () -> { });
    sheet.addButtonView(getString(R.string.console_delete), UiBottomSheetDialog.BUTTON_DANGER,
      (UiBottomSheetDialog.ButtonHandler) d -> {
        ConsoleStore.remove(this, p.id);
        if (p.id.equals(mgr.currentPresetId)) {
          mgr.currentPresetId = null;
          mgr.currentPresetName = null;
        }
        if (rebuild != null && rebuild[0] != null) rebuild[0].run();
        return true;
      });
    sheet.show();
  }

  private void loadPreset(ConsoleStore.Preset p) {
    if (p == null || p.tree == null) return;
    // 当前画布全部转后台
    List<ConsoleNode> old = new ArrayList<>();
    ConsoleTree.collect(mgr.root, old);
    for (ConsoleNode lf : old) pushBackground(lf);
    clearPanes();
    focusUid = null;
    final int[] stats = {0, 0};
    mgr.scalePct = clampScalePct(p.scalePct);
    mgr.root = instantiate(p.tree, stats);
    mgr.closedBackup = null;
    mgr.currentPresetId = p.id;
    mgr.currentPresetName = p.name;
    ConsoleNode f = ConsoleTree.firstLeaf(mgr.root);
    mgr.activeUid = f == null ? null : f.uid;
    persistCurrentCanvas();
    render();
    toast(getString(R.string.console_toast_loaded_fmt, p.name, stats[0], stats[1]));
  }

  private ConsoleNode instantiate(ConsoleNode spec, int[] stats) {
    if (spec == null) return null;
    if (spec.isLeaf()) {
      ConsoleNode leaf = ConsoleNode.leaf(mgr.newUid(), mgr.newId(), spec.pkg, spec.appName, spec.deviceUuid, spec.deviceName);
      // 复用后台同设备同应用的存活会话
      ConsoleManager.BgSession hit = null;
      for (ConsoleManager.BgSession b : mgr.background) {
        if (b.sessionUuid == null || Client.getClientController(b.sessionUuid) == null) continue;
        if (b.pkg != null && b.pkg.equals(spec.pkg) && b.deviceUuid != null && b.deviceUuid.equals(spec.deviceUuid)) {
          hit = b;
          break;
        }
      }
      if (hit != null) {
        leaf.sessionUuid = hit.sessionUuid;
        leaf.resW = hit.resW;
        leaf.resH = hit.resH;
        mgr.background.remove(hit);
        stats[0]++;
      } else {
        if (AppData.dbHelper == null || AppData.dbHelper.getByUUID(spec.deviceUuid) == null) leaf.offline = true;
        stats[1]++;
      }
      return leaf;
    }
    ConsoleNode a = instantiate(spec.a, stats);
    ConsoleNode b = instantiate(spec.b, stats);
    if (a == null) return b;
    if (b == null) return a;
    return ConsoleNode.split(mgr.newId(), spec.dir, spec.ratio, a, b);
  }
}
