package top.saymzx.easycontrol.app.client.view;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.os.Build;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.Pair;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import top.saymzx.easycontrol.app.R;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.client.tools.ControlPacket;
import top.saymzx.easycontrol.app.databinding.ModuleSmallViewBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.UiTheme;

public class SmallView extends ViewOutlineProvider {
  private final Device device;
  private ClientController clientController;
  private boolean isShow = false;
  private boolean light = true;
  private PerfHud perfHud;
  private CastControlPanel controlPanel;
  private LauncherSmallPanels launcherPanels;
  private Context menuContext;
  // 四角拖动缩放中：期间禁用 checkSizeAndSite 的自动位置钳制，
  // 否则每 2 秒的自动修正会在拖动中途把窗口跳走，松手后又跳回，表现为拖动过程错乱。
  private volatile boolean isResizing = false;
  // 拖拽自适应：节流发 resize，记住最后一次拖动尺寸以便松手时补发最终值
  private long lastResizeTime = 0;
  private int lastDragWidth = 0;
  private int lastDragHeight = 0;

  // 当前显示中的投屏悬浮窗(root)集合：用于判断是否只有单个窗口。
  // 单窗口时无需置顶（本就在最上层），且 removeView+addView 置顶会重建 InputChannel 导致
  // input frame 与渲染位置错位、窗口「假死」；只有多窗口并存时才需要置顶被操控的那个。
  private static final java.util.Set<View> activeOverlays =
    java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

  // 悬浮窗
  private final ModuleSmallViewBinding smallView = ModuleSmallViewBinding.inflate(LayoutInflater.from(AppData.applicationContext));
  private final WindowManager.LayoutParams smallViewParams =
    new WindowManager.LayoutParams(
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.WRAP_CONTENT,
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
      LayoutParamsFlagFocus,
      PixelFormat.TRANSLUCENT
    );

  private static final int LayoutParamsFlagFocus = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
  private static final int LayoutParamsFlagNoFocus = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;

  // 当前置顶的投屏悬浮窗（SmallView/MiniView 共用）。同 type 的 overlay 窗口 Z 序由 addView 顺序决定，
  // updateViewLayout 不重排层级，唯一可靠的置顶方式是 removeView + addView 重新追加到窗口链表末尾。
  private static java.lang.ref.WeakReference<View> topOverlay = new java.lang.ref.WeakReference<>(null);

  // 把某个投屏悬浮窗置顶：仅当它不是当前顶层窗口时，先移除再重新添加（复用同一 root 与 params）。
  public static void bringOverlayToFront(View root, WindowManager.LayoutParams params) {
    bringOverlayToFront(root, params, null);
  }

  public static void bringOverlayToFront(View root, WindowManager.LayoutParams params, ClientController cc) {
    if (root == null || params == null) return;
    if (topOverlay.get() == root) return; // 已在顶层，避免无谓的 detach/attach
    // 只有一个投屏窗口时无需置顶：它本就在最上层；且 removeView+addView 会重建 InputChannel，
    // 使 input frame 与渲染位置错位，导致窗口无法拖动/菜单无响应。多窗口时才需要置顶被操控者。
    if (activeOverlays.size() < 2) return;
    try {
      AppData.windowManager.removeView(root);
    } catch (Exception ignored) {
    }
    try {
      AppData.windowManager.addView(root, params);
      topOverlay = new java.lang.ref.WeakReference<>(root);
    } catch (Exception ignored) {
    }
  }

  // 注册/注销显示中的投屏悬浮窗（SmallView 与 MiniView 共用）
  static void registerOverlay(View root) {
    if (root != null) activeOverlays.add(root);
  }

  static void unregisterOverlay(View root) {
    if (root != null) activeOverlays.remove(root);
  }

  // 窗口被移除时，若它是当前顶层窗口则清空记录
  static void clearTopOverlay(View root) {
    if (topOverlay.get() == root) topOverlay = new java.lang.ref.WeakReference<>(null);
  }

  // MiniView 显示时登记为顶层窗口（小窗/悬浮按钮共用同一层级记录）
  public static void setTopOverlay(View root) {
    topOverlay = new java.lang.ref.WeakReference<>(root);
  }

  public SmallView(String uuid) {
    device = Client.getDevice(uuid);
    clientController = Client.getClientController(uuid);
    if (device == null || clientController == null) return;
    smallViewParams.gravity = Gravity.START | Gravity.TOP;
    menuContext = AppData.mainActivity != null ? AppData.mainActivity : AppData.applicationContext;
    smallView.barView.setVisibility(View.GONE);
    // bar_view 与四角透明缩放热区仅借 elevation 抬升触控层级，自身背景透明不应投射矩形阴影（否则圆角外出现方角阴影）
    UiTheme.disableShadowOutline(smallView.barView);
    UiTheme.disableShadowOutline(smallView.barLine);
    UiTheme.disableShadowOutline(smallView.reSizeTl);
    UiTheme.disableShadowOutline(smallView.reSizeTr);
    UiTheme.disableShadowOutline(smallView.reSizeBl);
    UiTheme.disableShadowOutline(smallView.reSizeBr);
    buildControlPanel();
    // 导航条状态由 ClientController 统一持有，继承当前运行时状态而非连接配置
    setNavBarHide(clientController.isNavBarShown());
    // 设置监听控制
    setFloatVideoListener();
    setReSizeListener();
    setBarListener();
    setButtonListener();
    setKeyEvent();
    // 原型 lc-float-titlebar 右侧按钮：最小化为 Mini 悬浮胶囊、关闭当前投屏（左侧标题区仍可拖动与点击展开菜单）
    updateTitleBarText();
    applyChromeTheme();
    // 顶栏右侧：切全屏按钮位于最小化左边
    smallView.barFull.setOnClickListener(v -> {
      hideMenu();
      clientController.handleAction("changeToFull", null, 0);
    });
    smallView.barMinimize.setOnClickListener(v -> {
      hideMenu();
      clientController.handleAction("changeToMini", null, 0);
    });
    smallView.barClose.setOnClickListener(v -> {
      hideMenu();
      Client.sendAction(device.uuid, "close", null, 0);
    });
    // 设置圆角
    smallView.body.setOutlineProvider(this);
    smallView.body.setClipToOutline(true);
    smallView.body.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> alignBarToBody());
    smallView.getRoot().getViewTreeObserver().addOnGlobalLayoutListener(this::alignBarToBody);
    // 点击小窗画面时若控制面板展开则收起（返回 false 不消费画面触摸）
    smallView.textureViewLayout.setOnTouchListener((v, e) -> {
      if (e.getActionMasked() == MotionEvent.ACTION_DOWN) hideMenu();
      return false;
    });
  }

  public void show() {
    if (device == null || clientController == null) return;
    applyChromeTheme();
    setNavBarHide(clientController.isNavBarShown());
    // 初始化
    smallView.barView.setVisibility(View.GONE);
    smallViewParams.x = device.smallX;
    smallViewParams.y = device.smallY;
    updateMaxSize();
    updateTitleBarText();
    if (!Objects.equals(device.startApp, "")) {
      smallView.buttonHome.setVisibility(View.GONE);
      smallView.buttonSwitch.setVisibility(View.GONE);
    } else {
      smallView.buttonHome.setVisibility(View.VISIBLE);
      smallView.buttonSwitch.setVisibility(View.VISIBLE);
    }
    // 顶部已是内嵌标题栏，不再给画面上方留外挂横条的 25dp 空白 padding
    smallView.textureViewLayout.setPadding(0, 0, 0, 0);
    smallView.barView.setVisibility(View.GONE);
    isShow = true;
    smallView.getRoot().post(this::alignBarToBody);
    // 自定义分辨率(2:1)；自定义分辨率/PPI 只对扩展屏/单应用生效，镜像投屏忽略该配置
    boolean customResolutionApplies = device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR
      && device.customResolutionOnConnect;
    if (!customResolutionApplies && device.changeResolutionOnRunning) clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent(0.5f), 0);
    // 显示
    AppData.windowManager.addView(smallView.getRoot(), smallViewParams);
    registerOverlay(smallView.getRoot());
    topOverlay = new java.lang.ref.WeakReference<>(smallView.getRoot()); // 新显示的窗口即顶层
    smallView.textureViewLayout.addView(clientController.getTextureView(), 0);
    if (device.launcherHosted) {
      // 远端启动器切到 SmallView：底栏主页/多任务用共享面板，顶栏/缩放/最小化/菜单均由原生 SmallView 提供
      if (launcherPanels == null) launcherPanels = new LauncherSmallPanels(device, clientController, smallView.textureViewLayout);
      launcherPanels.onShow();
    }
    clientController.attachFreezeHint(smallView.getRoot());
    // 性能信息 HUD：覆盖在投屏画面顶部，可拖动；SmallView 对象复用，仅重新挂载并注册
    if (perfHud == null) perfHud = new PerfHud(AppData.applicationContext);
    perfHud.attach(smallView.getRoot(), true, smallView.body);
    clientController.registerPerfHud(perfHud);
    ViewTools.viewAnim(smallView.getRoot(), true, 0, PublicTools.dp2px(40f), null);
    // 本机屏幕常亮策略（悬浮小窗模式）
    top.saymzx.easycontrol.app.helper.ScreenOnManager.start(
      top.saymzx.easycontrol.app.helper.ScreenOnManager.MODE_SMALL);
  }

  public void hide() {
    if (launcherPanels != null) launcherPanels.hide();
    if (device == null || clientController == null) return;
    clientController.detachFreezeHint(smallView.getRoot());
    try {
      if (perfHud != null) {
        clientController.unregisterPerfHud(perfHud);
        perfHud.detach();
      }
    } catch (Exception ignored) {
    }
    try {
      smallView.textureViewLayout.removeView(clientController.getTextureView());
    } catch (Exception ignored) {
    }
    try {
      AppData.windowManager.removeView(smallView.getRoot());
    } catch (Exception ignored) {
    }
    unregisterOverlay(smallView.getRoot());
    clearTopOverlay(smallView.getRoot());
    isShow = false;
    top.saymzx.easycontrol.app.helper.ScreenOnManager.release();
  }

  private float touchDownX, touchDownY;
  private long touchDownTime = 0L;
  private boolean kbMovedForAvoidance = false;
  private int kbSavedY = 0;

  // 设置焦点监听
  @SuppressLint("ClickableViewAccessibility")
  private void setFloatVideoListener() {
    smallView.getRoot().setOnTouchHandle(event -> {
      if (event.getAction() == MotionEvent.ACTION_DOWN) {
        top.saymzx.easycontrol.app.helper.ScreenOnManager.touch();
        touchDownX = event.getRawX(); touchDownY = event.getRawY();
        touchDownTime = System.currentTimeMillis();
      }
      // 手势结束后置顶当前操控的窗口
      if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
        smallView.getRoot().post(() -> bringOverlayToFront(smallView.getRoot(), smallViewParams, clientController));
      }
      if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
        if (device.smallToMiniOnRunning) clientController.handleAction("changeToMini", ByteBuffer.wrap("changeToSmall".getBytes()), 0);
        else if (smallViewParams.flags != LayoutParamsFlagNoFocus) {
          if (device.useLocalKeyboard) smallView.editText.hideSoftKeyboard();
          smallView.editText.clearFocus();
          smallViewParams.flags = LayoutParamsFlagNoFocus;
          AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
        }
      } else {
        if (smallViewParams.flags != LayoutParamsFlagFocus) {
          smallViewParams.flags = LayoutParamsFlagFocus;
          AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
          smallView.editText.requestFocus();
        }
        // 本机键盘模式下：单击画面后先查被控是否真聚焦了输入框（mInputShown=true），浏览/翻页不弹本机键盘
        if (device.useLocalKeyboard && event.getAction() == MotionEvent.ACTION_UP) {
          float dx = event.getRawX() - touchDownX, dy = event.getRawY() - touchDownY;
          int slop = android.view.ViewConfiguration.get(smallView.getRoot().getContext()).getScaledTouchSlop();
          if (dx * dx + dy * dy < slop * slop && System.currentTimeMillis() - touchDownTime < 600L) {
            smallView.getRoot().removeCallbacks(smallAutoKbTask);
            smallView.getRoot().postDelayed(smallAutoKbTask, 380L);
          }
        }
      }
    });
    initKeyboardAvoidanceForSmallView();
    top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.applyMirrorForMode(device, device.useLocalKeyboard, clientController.getRemoteSdk(), clientController);
  }

  private final Runnable smallAutoKbTask = () -> {
    final Device dev = clientController.getDevice();
    if (dev == null || !dev.useLocalKeyboard || smallView == null) return;
    new Thread(() -> {
      final boolean wanted = top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.isRemoteImeRequested(dev);
      AppData.uiHandler.post(() -> {
        Device d = clientController.getDevice();
        if (d != null && d.useLocalKeyboard && smallView != null && wanted) {
          smallView.editText.showSoftKeyboard();
        }
      });
    }).start();
  };

  // 小窗防遮挡：本机键盘弹出时把小窗整体上移到键盘上方（临时偏移不持久化），收起后恢复原位置
  private void initKeyboardAvoidanceForSmallView() {
    try {
      smallViewParams.softInputMode = android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
      smallView.getRoot().setOnApplyWindowInsetsListener((v, insets) -> {
        applySmallKeyboardAvoidance(Math.max(insets.getSystemWindowInsetBottom(), computeKbHeightByVisibleFrame()));
        return insets;
      });
      smallView.getRoot().getViewTreeObserver().addOnGlobalLayoutListener(() -> {
        if (smallView != null) applySmallKeyboardAvoidance(computeKbHeightByVisibleFrame());
      });
    } catch (Exception ignored) {}
  }

  private int computeKbHeightByVisibleFrame() {
    try {
      if (smallView == null || !device.useLocalKeyboard) return 0;
      android.graphics.Rect r = new android.graphics.Rect();
      smallView.getRoot().getWindowVisibleDisplayFrame(r);
      int screenH = PublicTools.getScreenSize().heightPixels;
      int kbH = screenH - r.bottom;
      int threshold = PublicTools.dp2px(180f);
      return kbH > threshold ? kbH : 0;
    } catch (Exception e) {
      return 0;
    }
  }

  private void applySmallKeyboardAvoidance(int kbH) {
    try {
      int threshold = PublicTools.dp2px(180f);
      if (device.useLocalKeyboard && kbH > threshold) {
        int screenH = PublicTools.getScreenSize().heightPixels;
        int winH = smallView.getRoot().getHeight();
        int limitBottom = screenH - kbH - PublicTools.dp2px(8f);
        if (!kbMovedForAvoidance) {
          kbSavedY = smallViewParams.y;
          kbMovedForAvoidance = true;
          int targetY = Math.max(0, limitBottom - winH);
          if (smallViewParams.y != targetY) {
            smallViewParams.y = targetY;
            AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
          }
        } else {
          int targetY = Math.max(0, limitBottom - winH);
          if (smallViewParams.y + winH > limitBottom && smallViewParams.y != targetY) {
            smallViewParams.y = targetY;
            AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
          }
        }
      } else if (kbMovedForAvoidance) {
        kbMovedForAvoidance = false;
        smallViewParams.y = kbSavedY;
        AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
      }
    } catch (Exception ignored) {}
  }

  private void switchKeyboardMode() {
    final boolean target = !device.useLocalKeyboard;
    try {
      Device dbDev = AppData.dbHelper.getByUUID(device.getOriginUuid());
      if (dbDev != null) {
        dbDev.useLocalKeyboard = target;
        AppData.dbHelper.update(dbDev);
      }
    } catch (Exception ignored) {}
    hideMenu();
    if (target) {
      top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.maybePromptAdbKeyboardOnSwitch(device, AppData.mainActivity, true, clientController);
    }
    if (device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR) {
      device.useLocalKeyboard = target;
      smallView.editText.setLocalKeyboardMode(target);
      if (!target) {
        smallView.editText.hideSoftKeyboard();
        applySmallKeyboardAvoidance(0);
      }
      top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.applyMirrorForMode(device, target, clientController.getRemoteSdk(), clientController);
      if (controlPanel != null) controlPanel.updateKeyboardToggleState();
      Toast.makeText(AppData.applicationContext, target ? R.string.ui_kb_toast_local : R.string.ui_kb_toast_remote, Toast.LENGTH_SHORT).show();
      return;
    }
    if (!clientController.getImePolicyUsed().equals(clientController.getTargetImePolicyForMode(target))) {
      Toast.makeText(AppData.applicationContext, target ? R.string.ui_kb_toast_local : R.string.ui_kb_toast_remote, Toast.LENGTH_SHORT).show();
      device.useLocalKeyboard = target;
      top.saymzx.easycontrol.app.client.Client.restartForKeyboardSwitch(device, clientController.viewMode);
      return;
    }
    device.useLocalKeyboard = target;
    smallView.editText.setLocalKeyboardMode(target);
    if (!target) {
      smallView.editText.hideSoftKeyboard();
      applySmallKeyboardAvoidance(0);
    }
    top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.applyMirrorForMode(device, target, clientController.getRemoteSdk(), clientController);
    if (controlPanel != null) controlPanel.updateKeyboardToggleState();
    Toast.makeText(AppData.applicationContext, target ? R.string.ui_kb_toast_local : R.string.ui_kb_toast_remote, Toast.LENGTH_SHORT).show();
  }

  // 设置顶栏/细横线句柄监听：点击切换控制面板，按住拖动窗口
  private void setBarListener() {
    bindDragBar(smallView.bar);
    bindDragBar(smallView.barLine);
  }

  @SuppressLint("ClickableViewAccessibility")
  private void bindDragBar(android.view.View target) {
    AtomicBoolean isFilp = new AtomicBoolean(false);
    AtomicInteger xx = new AtomicInteger();
    AtomicInteger yy = new AtomicInteger();
    AtomicInteger paramsX = new AtomicInteger();
    AtomicInteger paramsY = new AtomicInteger();
    target.setOnTouchListener((v, event) -> {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN: {
          xx.set((int) event.getRawX());
          yy.set((int) event.getRawY());
          paramsX.set(smallViewParams.x);
          paramsY.set(smallViewParams.y);
          isFilp.set(false);
          break;
        }
        case MotionEvent.ACTION_MOVE: {
          int x = (int) event.getRawX();
          int y = (int) event.getRawY();
          int flipX = x - xx.get();
          int flipY = y - yy.get();
          // 适配一些机器将点击视作小范围移动(小于4的圆内不做处理)
          if (!isFilp.get()) {
            if (flipX * flipX + flipY * flipY < 16) return true;
            isFilp.set(true);
          }
          // 拖动限制，避免拖到状态栏
          if (y < statusBarHeight + 10) return true;
          // 更新
          updateSite(paramsX.get() + flipX, paramsY.get() + flipY);
          break;
        }
        case MotionEvent.ACTION_UP:
          if (!isFilp.get()) changeBarView();
          break;
      }
      return true;
    });
  }

  private void buildControlPanel() {
    controlPanel = new CastControlPanel(menuContext, device, false, new CastControlPanel.Listener() {
      @Override public void onToApp() {
        clientController.handleAction("changeToApp", null, 0);
        hideMenu();
      }

      @Override public void onMini() {
        hideMenu();
        clientController.handleAction("changeToMini", null, 0);
      }

      @Override public void onWindowSwitch() {
        hideMenu();
        clientController.handleAction("changeToFull", null, 0);
      }

      @Override public void onCloseCast() {
        hideMenu();
        Client.sendAction(device.uuid, "close", null, 0);
      }

      @Override public void onRotate() {
        clientController.handleAction("buttonRotate", null, 0);
        hideMenu();
      }

      @Override public void onToggleNavBar() {
        setNavBarHide(smallView.navBar.getVisibility() == View.GONE);
        hideMenu();
      }

      @Override public void onToggleAutoRotate() {
        // 小窗菜单不显示自动旋转项
      }

      @Override public void onPower() {
        clientController.handleAction("buttonPower", null, 0);
        hideMenu();
      }

      @Override public void onToggleLight() {
        light = !light;
        controlPanel.setLightState(light, menuContext);
        clientController.handleAction(light ? "buttonLight" : "buttonLightOff", null, 0);
        hideMenu();
      }

      @Override public void onNavBack() {
        navBackAction();
        hideMenu();
      }

      @Override public void onNavHome() {
        navHomeAction();
        hideMenu();
      }

      @Override public void onNavRecents() {
        navRecentsAction();
        hideMenu();
      }

      @Override public void onQuickSwitchApp() {
        hideMenu();
        showSwitchAppDialog();
      }

      @Override public void onClosePanel() {
        hideMenu();
      }

      @Override public void onToggleLocalKeyboard() {
        switchKeyboardMode();
      }
    });
    controlPanel.setLightState(light, menuContext);
    controlPanel.setStatsController(clientController);
    controlPanel.setNavBarState(smallView.navBar.getVisibility() == View.VISIBLE, menuContext);
    controlPanel.setOnThemeChangeListener(() -> {
      boolean wasOpen = smallView.barView.getVisibility() == View.VISIBLE;
      applyChromeTheme();
      updateTitleBarText();
      buildControlPanel();
      if (wasOpen) {
        smallView.barView.setVisibility(View.VISIBLE);
        smallView.barView.post(this::alignBarToBody);
      }
    });
    smallView.barView.removeAllViews();
    smallView.barView.addView(controlPanel.getRootView());
  }

  // 小窗底部导航键监听（菜单动作统一由 CastControlPanel 处理）
  private void setButtonListener() {
    smallView.buttonBack.setOnClickListener(v -> navBackAction());
    smallView.buttonHome.setOnClickListener(v -> navHomeAction());
    smallView.buttonSwitch.setOnClickListener(v -> navRecentsAction());
  }

  private void navBackAction() {
    if (device.launcherHosted && launcherPanels != null) launcherPanels.onNavBack();
    else clientController.handleAction("buttonBack", null, 0);
  }

  private void navHomeAction() {
    if (device.launcherHosted && launcherPanels != null) launcherPanels.onNavHome();
    else clientController.handleAction("buttonHome", null, 0);
  }

  private void navRecentsAction() {
    if (device.launcherHosted && launcherPanels != null) launcherPanels.onNavRecents();
    else clientController.handleAction("buttonSwitch", null, 0);
  }

  private void showSwitchAppDialog() {
    QuickSwitchAppDialog.show(AppData.mainActivity, device, true, (pkg, name) -> {
      Client.switchApp(device.uuid, pkg); // 切换当前实例，用实例 uuid
      top.saymzx.easycontrol.app.helper.AppStore.addRecent(device.getOriginUuid(), pkg, name);
    });
  }

  // 导航栏隐藏/显示：隐藏底部导航栏的同时收起顶部 34dp 标题栏，画面上方改留细横线句柄
  private void setNavBarHide(boolean isShow) {
    clientController.setNavBarShown(isShow);
    smallView.navBar.setVisibility(isShow ? View.VISIBLE : View.GONE);
    smallView.bar.setVisibility(isShow ? View.VISIBLE : View.GONE);
    smallView.barLine.setVisibility(isShow ? View.GONE : View.VISIBLE);
    if (controlPanel != null) controlPanel.setNavBarState(isShow, menuContext);
    smallView.getRoot().post(this::alignBarToBody);
  }

  // 小窗顶栏、外框、底部导航栏按 App 当前主题（浅色/深色/OLED）着色
  private void applyChromeTheme() {
    smallView.body.setElevation(0f);
    Context tc = UiTheme.wrapContext(AppData.applicationContext);
    int bodyBg = UiTheme.isOledActive(tc) ? android.graphics.Color.BLACK : UiTheme.surface(tc);
    smallView.body.setBackground(UiTheme.roundStroke(bodyBg, UiTheme.dp(tc, 22f),
      UiTheme.divider(tc), UiTheme.strokePx(tc, 1f)));
    int chromeBg = UiTheme.surfaceSubtle(tc);
    smallView.bar.setBackgroundColor(chromeBg);
    smallView.barTitle.setTextColor(UiTheme.text(tc));
    smallView.barLinePill.setBackground(UiTheme.round(UiTheme.primary(tc), UiTheme.dp(tc, 2f)));
    android.content.res.ColorStateList iconTint =
      android.content.res.ColorStateList.valueOf(UiTheme.textSecondary(tc));
    smallView.barFull.setImageTintList(iconTint);
    smallView.barMinimize.setImageTintList(iconTint);
    smallView.barClose.setImageTintList(iconTint);

    smallView.navBar.setBackgroundColor(chromeBg);
    ViewGroup.LayoutParams nlp = smallView.navBar.getLayoutParams();
    int navH = UiTheme.dp(tc, 28f);
    if (nlp.height != navH) {
      nlp.height = navH;
      smallView.navBar.setLayoutParams(nlp);
    }
    int pad = UiTheme.dp(tc, 6f);
    smallView.buttonBack.setPadding(pad, pad, pad, pad);
    smallView.buttonHome.setPadding(pad, pad, pad, pad);
    smallView.buttonSwitch.setPadding(pad, pad, pad, pad);
    smallView.buttonBack.setImageTintList(iconTint);
    smallView.buttonHome.setImageTintList(iconTint);
    smallView.buttonSwitch.setImageTintList(iconTint);
  }

  // 控制面板开关：展开时立即 VISIBLE，收起时立即 GONE（不驻留透明动画层，不影响帧延迟）
  private void changeBarView() {
    boolean toShowView = smallView.barView.getVisibility() == View.GONE;
    // 打开小窗菜单前同步检查主题并刷新小窗外框/顶栏/底栏配色，避免换肤后仍是旧配色
    applyChromeTheme();
    if (toShowView && controlPanel != null && !controlPanel.isThemeUpToDate()) buildControlPanel();
    smallView.barView.animate().cancel();
    smallView.barView.setAlpha(1f);
    smallView.barView.setTranslationY(0f);
    smallView.barView.setVisibility(toShowView ? View.VISIBLE : View.GONE);
    alignBarToBody();
    if (toShowView) smallView.barView.post(this::alignBarToBody);
  }

  public void hideMenu() {
    smallView.barView.animate().cancel();
    smallView.barView.setAlpha(1f);
    smallView.barView.setVisibility(View.GONE);
  }

  public boolean isMenuShowing() {
    return smallView.barView.getVisibility() == View.VISIBLE;
  }

  // 拖拽条与分组菜单对齐：画面 body 屏幕坐标不变；菜单严格限制在物理屏幕内且不超出根窗口非负坐标（防裁剪）
  private void alignBarToBody() {
    if (smallView == null || smallView.getRoot() == null) return;
    int bodyW = smallView.body.getWidth();
    if (bodyW <= 0) return;

    int bodyLeft = smallView.body.getLeft();
    int bodyTop = smallView.body.getTop();
    // 新版标题栏已内嵌在 body 内全宽铺满；仅兼容旧外挂悬浮横条（FrameLayout 父容器）才做水平居中
    if (smallView.bar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
      FrameLayout.LayoutParams barLp = (FrameLayout.LayoutParams) smallView.bar.getLayoutParams();
      int newBarLeft = bodyLeft + Math.max(0, (bodyW - smallView.bar.getWidth()) / 2);
      if (barLp.leftMargin != newBarLeft) {
        barLp.leftMargin = newBarLeft;
        smallView.bar.setLayoutParams(barLp);
      }
    }

    // 细横线句柄水平居中悬浮在画面上方（与 body 顶边对齐）
    if (smallView.barLine.getVisibility() == View.VISIBLE) {
      FrameLayout.LayoutParams lineLp = (FrameLayout.LayoutParams) smallView.barLine.getLayoutParams();
      int lineW = smallView.barLine.getWidth() > 0 ? smallView.barLine.getWidth() : UiTheme.dp(AppData.applicationContext, 120f);
      int newLineLeft = bodyLeft + Math.max(0, (bodyW - lineW) / 2);
      int newLineTop = Math.max(0, bodyTop);
      if (lineLp.leftMargin != newLineLeft || lineLp.topMargin != newLineTop) {
        lineLp.leftMargin = newLineLeft;
        lineLp.topMargin = newLineTop;
        smallView.barLine.setLayoutParams(lineLp);
      }
    }

    View menu = smallView.barView;
    if (menu.getVisibility() != View.VISIBLE) return;

    int spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
    menu.measure(spec, spec);
    int mw = menu.getMeasuredWidth();
    int mh = menu.getMeasuredHeight();
    if (mw <= 0 || mh <= 0) return;

    int[] rootLoc = new int[2];
    smallView.getRoot().getLocationOnScreen(rootLoc);
    DisplayMetrics dm = PublicTools.getScreenSize();
    int screenW = dm.widthPixels, screenH = dm.heightPixels;
    int gap = PublicTools.dp2px(8f);
    int minMargin = UiTheme.dp(AppData.applicationContext, 4f);

    // 期望菜单位置（在物理屏幕内，底部或顶部超出时向上/下收回屏幕内）
    int wantScreenLeft = rootLoc[0] + bodyLeft + bodyW / 2 - mw / 2;
    wantScreenLeft = Math.max(gap, Math.min(wantScreenLeft, screenW - mw - gap));
    int topChromeH = smallView.bar.getVisibility() == View.VISIBLE
      ? (smallView.bar.getHeight() > 0 ? smallView.bar.getHeight() : UiTheme.dp(AppData.applicationContext, 34f))
      : UiTheme.dp(AppData.applicationContext, 24f);
    int wantScreenTop = rootLoc[1] + bodyTop + topChromeH;
    wantScreenTop = Math.max(statusBarHeight + gap, Math.min(wantScreenTop, screenH - mh - gap));

    // 若期望位置超出根窗口左上边界（负边距会被父容器 clip 且触摸丢失），
    // 根窗口原点左移/上移对应量，同时等值补偿 body 的 margin，使画面屏幕坐标完全不变。
    int curRootX = smallViewParams.x;
    if (wantScreenLeft < curRootX + minMargin) {
      int newRootX = Math.max(0, wantScreenLeft - minMargin);
      if (newRootX < curRootX) {
        int shiftX = curRootX - newRootX;
        smallViewParams.x = newRootX;
        AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
        FrameLayout.LayoutParams bodyLp = (FrameLayout.LayoutParams) smallView.body.getLayoutParams();
        bodyLp.leftMargin += shiftX;
        smallView.body.setLayoutParams(bodyLp);
        rootLoc[0] = newRootX;
      }
    }
    int curRootY = smallViewParams.y;
    if (wantScreenTop < curRootY + minMargin) {
      int newRootY = Math.max(0, wantScreenTop - minMargin);
      if (newRootY < curRootY) {
        int shiftY = curRootY - newRootY;
        smallViewParams.y = newRootY;
        AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
        FrameLayout.LayoutParams bodyLp = (FrameLayout.LayoutParams) smallView.body.getLayoutParams();
        bodyLp.topMargin += shiftY;
        smallView.body.setLayoutParams(bodyLp);
        rootLoc[1] = newRootY;
      }
    }

    FrameLayout.LayoutParams menuLp = (FrameLayout.LayoutParams) menu.getLayoutParams();
    int targetLeft = Math.max(minMargin, wantScreenLeft - rootLoc[0]);
    int targetTop = Math.max(minMargin, wantScreenTop - rootLoc[1]);
    if (menuLp.leftMargin != targetLeft || menuLp.topMargin != targetTop) {
      menuLp.leftMargin = targetLeft;
      menuLp.topMargin = targetTop;
      menu.setLayoutParams(menuLp);
    }
  }

  // 设置四角拖动缩放监听
  @SuppressLint("ClickableViewAccessibility")
  private void setReSizeListener() {
    // 等比缩放：按下时记录画面宽高与视频比例，拖动时把 dy 换算成等效宽度增量，
    // 取水平/竖直方向中位移较大的作为缩放依据，再按视频比例算出高度，保证比例不变。
    // left/top 表示拖动的是左/上角：此时窗口被拖动的角要跟着手指走，因此窗口位置(x,y)要随之调整，
    // 使对角的角保持固定（右下角拖动时窗口位置不变，与原逻辑一致）。
    bindResize(smallView.reSizeBr, false, false);
    bindResize(smallView.reSizeBl, true, false);
    bindResize(smallView.reSizeTr, false, true);
    bindResize(smallView.reSizeTl, true, true);
  }

  private void bindResize(android.view.View handle, final boolean left, final boolean top) {
    final int[] downX = new int[1];
    final int[] downY = new int[1];
    final int[] startWidth = new int[1];
    final int[] startHeight = new int[1];
    final float[] ratio = new float[1];
    handle.setOnTouchListener((v, event) -> {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          downX[0] = (int) event.getRawX();
          downY[0] = (int) event.getRawY();
          ViewGroup.LayoutParams lp = clientController.getTextureView().getLayoutParams();
          startWidth[0] = lp.width;
          startHeight[0] = lp.height;
          Pair<Integer, Integer> vs = clientController.getVideoSize();
          ratio[0] = (vs != null && vs.second != 0) ? (float) vs.first / vs.second : (float) startWidth[0] / startHeight[0];
          isResizing = true;
          break;
        case MotionEvent.ACTION_MOVE:
          int dx = (int) event.getRawX() - downX[0];
          int dy = (int) event.getRawY() - downY[0];
          // 左/上角：向外拖（dx<0 或 dy<0）应放大，故取反
          int effDx = left ? -dx : dx;
          int effDy = top ? -dy : dy;
          int width, height;
          if (dragResizeEnabled()) {
            // 拖拽自适应：宽高各自跟随手指独立变化（最小下限由 ClientController 统一按初始小窗尺寸固定）
            width = Math.max(startWidth[0] + effDx, 1);
            height = Math.max(startHeight[0] + effDy, 1);
          } else {
            // 普通模式：强制等比，取较大位移为基准；最小宽度由控制器固定为初始小窗尺寸统一限制
            float deltaByHeight = effDy * ratio[0];
            float delta = Math.abs(effDx) >= Math.abs(deltaByHeight) ? effDx : deltaByHeight;
            width = Math.max(startWidth[0] + (int) delta, 1);
            height = 0; // 控制器按 ratio 从 width 算高度
          }

          // 拖动中只改画面尺寸，窗口 WRAP_CONTENT 自动缩放，实时流畅。
          // 不调 updateViewLayout 改位置——那会触发窗口重测吞掉尺寸，导致"只平移不放大"。
          setSmallWindowSize(width, height);
          break;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
          isResizing = false;
          flushDragResize();
          break;
      }
      return true;
    });
  }

  // 直接把宽高交给控制器设置，绕开按比例 contain 缩放
  private void setSmallWindowSize(int width, int height) {
    ByteBuffer byteBuffer = ByteBuffer.allocate(8);
    byteBuffer.putInt(width);
    byteBuffer.putInt(height);
    byteBuffer.flip();
    clientController.handleAction("setSmallWindowSize", byteBuffer, 0);
    // 拖拽自适应：宽高独立（不等比），窗口像素尺寸即虚拟屏目标分辨率，节流发送
    if (dragResizeEnabled()) {
      int w = width;
      int h = height > 0 ? height : width;
      lastDragWidth = w;
      lastDragHeight = h;
      long now = System.currentTimeMillis();
      if (now - lastResizeTime >= 300) {
        lastResizeTime = now;
        sendResize(w, h);
      }
    }
  }

  // 拖拽自适应是否生效：仅扩展屏/单应用且配置开启
  private boolean dragResizeEnabled() {
    return device.dragResize && device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
  }

  // 松手时补发最终分辨率（避开节流丢失最后一次）
  private void flushDragResize() {
    if (dragResizeEnabled() && lastDragWidth > 0)
      sendResize(lastDragWidth, lastDragHeight);
  }

  private void sendResize(int width, int height) {
    clientController.handleAction("writeByteBuffer",
      top.saymzx.easycontrol.app.client.tools.ControlPacket.createChangeResolutionEvent(width, height), 0);
  }

  private void updateSite(int x, int y) {
    ByteBuffer byteBuffer = ByteBuffer.allocate(8);
    byteBuffer.putInt(x);
    byteBuffer.putInt(y);
    byteBuffer.flip();
    clientController.handleAction("updateSite", byteBuffer, 0);
  }

  public void updateView(int x, int y) {
    smallViewParams.x = x;
    smallViewParams.y = y;
    AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
  }

  private void updateMaxSize() {
    ByteBuffer byteBuffer = ByteBuffer.allocate(8);
    byteBuffer.putInt(device.smallLength);
    byteBuffer.putInt(device.smallLengthLan);
    byteBuffer.flip();
    clientController.handleAction("updateMaxSize", byteBuffer, 0);
  }

  public boolean isShow() {
    return isShow;
  }

  // 当前小窗在屏幕上的位置与尺寸（用于最小化到悬浮按钮时决定吸附/停留位置）
  public int[] getWindowRect() {
    int w = smallView.getRoot().getWidth();
    int h = smallView.getRoot().getHeight();
    if (w <= 0) w = clientController.getTextureView().getWidth();
    if (h <= 0) h = clientController.getTextureView().getHeight();
    return new int[]{smallViewParams.x, smallViewParams.y, w, h};
  }

  // 设置键盘监听：本机键盘模式走文本/剪贴板同步，远端键盘模式保持 keycode
  private void setKeyEvent() {
    smallView.editText.setRemoteInputListener(new RemoteInputEditText.RemoteInputListener() {
      @Override public void onCommitText(String text) {
        clientController.sendLocalInputText(text);
      }
      @Override public void onKeyAction(int keyCode) {
        clientController.sendLocalInputKey(keyCode, 0);
      }
    });
    smallView.editText.setLocalKeyboardMode(device.useLocalKeyboard);
    smallView.editText.setOnKeyListener((v, keyCode, event) -> {
      if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) return false;
      if (event.getAction() == KeyEvent.ACTION_DOWN && smallView.editText.handleSpecialKey(keyCode)) {
        clientController.handleAction("writeByteBuffer", ControlPacket.createKeyEvent(keyCode, event.getMetaState()), 0);
        return true;
      }
      return false;
    });
  }

  // 检查画面是否超出
  public void checkSizeAndSite() {
    if (!isShow || isResizing) return;
    DisplayMetrics screenSize = PublicTools.getScreenSize();
    int screenMaxWidth = screenSize.widthPixels - 50;
    int screenMaxHeight = screenSize.heightPixels - statusBarHeight - 50;
    ViewGroup.LayoutParams textureViewLayoutParams = clientController.getTextureView().getLayoutParams();
    int width = textureViewLayoutParams.width;
    int height = textureViewLayoutParams.height;
    int startX = smallViewParams.x;
    int startY = smallViewParams.y;
    // 检测到大小超出：按视频比例等比钳制回屏幕范围
    if (width > screenMaxWidth + 200 || height > screenMaxHeight + 200) {
      float ratio = (float) width / height;
      int fitWidth = Math.min(width, screenMaxWidth);
      int fitHeight = (int) (fitWidth / ratio);
      if (fitHeight > screenMaxHeight) {
        fitHeight = screenMaxHeight;
        fitWidth = (int) (fitHeight * ratio);
      }
      setSmallWindowSize(fitWidth, fitHeight);
      updateSite(0, statusBarHeight);
      return;
    }
    // 检测到位置超出过多
    int halfWidth = (int) (width * 0.5);
    if (startX < -1 * halfWidth) updateSite(-1 * halfWidth + 50, startY);
    if (startX > screenSize.widthPixels - halfWidth) updateSite(screenSize.widthPixels - halfWidth - 50, startY);
    if (startY < statusBarHeight / 2) updateSite(startX, statusBarHeight);
    if (startY > screenSize.heightPixels - 100) updateSite(startX, screenSize.heightPixels - 200);
  }

  private void updateTitleBarText() {
    if (smallView.barTitle == null || device == null) return;
    String modeShort = device.launcherHosted ? getStringSafe(R.string.ui_quick_desktop_cast)
      : device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR
      ? getStringSafe(R.string.ui_quick_mirror)
      : device.castMode == top.saymzx.easycontrol.app.entity.CastMode.EXTEND
        ? getStringSafe(R.string.ui_quick_extend) : getStringSafe(R.string.cast_app);
    smallView.barTitle.setText((device.name != null ? device.name : "") + " · " + modeShort);
  }

  private String getStringSafe(int resId) {
    return AppData.applicationContext.getString(resId);
  }

  @Override
  public void getOutline(View view, Outline outline) {
    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), UiTheme.dp(AppData.applicationContext, 22f));
  }

  private static int statusBarHeight = 0;

  static {
    @SuppressLint("InternalInsetResource") int resourceId = AppData.applicationContext.getResources().getIdentifier("status_bar_height", "dimen", "android");
    if (resourceId > 0) {
      statusBarHeight = AppData.applicationContext.getResources().getDimensionPixelSize(resourceId);
    }
  }

}
