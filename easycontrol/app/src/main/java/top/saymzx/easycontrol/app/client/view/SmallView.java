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
  private boolean isBootstrap = false;
  private boolean bootstrapAwaitSession = false;
  private static final java.util.Map<String, SmallView> BOOTSTRAP_MAP = new java.util.concurrent.ConcurrentHashMap<>();
  // Map.remove(key,value) 需 API 24，低版本用条件检查+remove 兼容
  private static void removeBootstrapIfSame(String uuid, SmallView expected) {
    if (BOOTSTRAP_MAP.get(uuid) == expected) BOOTSTRAP_MAP.remove(uuid);
  }
  private static final java.util.Set<String> CLOSED_BOOTSTRAPS =
    java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

  // 点击瞬间弹出的预显示桌面小窗：不依赖 VD 连接，先显示 APP 列表，会话连好后原地挂视频
  public static void openBootstrapWindow(Device sessionDevice, boolean versionTooLow) {
    AppData.uiHandler.post(() -> {
      try {
        SmallView sv = new SmallView(sessionDevice, true);
        sv.bootstrapAwaitSession = true;
        BOOTSTRAP_MAP.put(sessionDevice.uuid, sv);
        launcherPanelsBindClose(sv);
        sv.show();
        if (versionTooLow) sv.markSessionUnavailable(true);
      } catch (Exception e) {
        e.printStackTrace();
      }
    });
  }

  // 纯本地列表小窗：完全不启动也不依赖扩展虚拟屏，只承载桌面 APP 列表与窗口外壳
  public static void openLocalListWindow(Device device, boolean versionTooLow) {
    AppData.uiHandler.post(() -> {
      try {
        SmallView sv = new SmallView(device, true);
        sv.bootstrapAwaitSession = false;
        sv.show();
        sv.markSessionUnavailable(versionTooLow);
      } catch (Exception e) {
        e.printStackTrace();
      }
    });
  }

  private static void launcherPanelsBindClose(SmallView sv) {
    // 占位无需操作（onRequestClose 在 launcherPanels 创建时赋值）
  }

  // 返回 true 表示已处理（含用户在连接途中关窗后需要补关会话的情况），false 表示非预显示会话
  public static boolean handleBootstrapConnected(String sessionUuid, ClientController cc) {
    SmallView sv = BOOTSTRAP_MAP.get(sessionUuid);
    if (sv == null) {
      if (CLOSED_BOOTSTRAPS.remove(sessionUuid)) {
        Client.sendAction(sessionUuid, "close", null, 0);
        return true;
      }
      return false;
    }
    removeBootstrapIfSame(sessionUuid, sv);
    AppData.uiHandler.post(() -> sv.attachClientController(cc));
    return true;
  }

  public static boolean handleBootstrapConnectFailed(String sessionUuid) {
    SmallView sv = BOOTSTRAP_MAP.get(sessionUuid);
    if (sv != null) {
      AppData.uiHandler.post(() -> sv.markSessionUnavailable(false));
      return true;
    }
    if (CLOSED_BOOTSTRAPS.remove(sessionUuid)) return true; // 用户已手动关窗：静默不再弹任何窗口
    return false;
  }

  private void markSessionUnavailable(boolean versionTooLow) {
    if (launcherPanels != null) launcherPanels.setSessionUnavailable(versionTooLow);
  }  private boolean isShow = false;
  private boolean light = true;
  private top.saymzx.easycontrol.app.client.tools.ScreenOffControlManager standaloneScreenOff;
  private PerfHud perfHud;
  private CastControlPanel controlPanel;
  private LauncherSmallPanels launcherPanels;
  private Context menuContext;
  // 小窗内悬浮导航胶囊：样式/行为与全屏一致（拖动、3 秒变淡、窗口左右边缘吸附与手柄拖动），但坐标限制在小窗窗口内
  private static final float SNAV_ALPHA_ACTIVE = 0.72f;
  private top.saymzx.easycontrol.app.ui.FrostedGlassDrawable snavGlass;
  private static final float SNAV_ALPHA_IDLE = 0.34f;
  private static final float SHANDLE_ALPHA_ACTIVE = 0.68f;
  private static final float SHANDLE_ALPHA_IDLE = 0.30f;
  private final android.os.Handler snavHandler = new android.os.Handler(android.os.Looper.getMainLooper());
  private boolean snavDragging = false;
  private boolean snavUserDragged = false;
  private int snavRotationStep = 0; // 小窗悬浮导航胶囊朝向：0=底部横排 1=右侧竖排 2=顶部横排 3=左侧竖排
  private float snavDownX, snavDownY, snavStartTx, snavStartTy;
  private int snavTouchSlop = 10;
  private boolean snavHandleDragging = false;
  private float snavHandleDownRawY = 0f, snavHandleStartTop = 0f;
  private boolean snavDockLeft = false;
  private final top.saymzx.easycontrol.app.ui.NavPillDimmer snavDimmer = new top.saymzx.easycontrol.app.ui.NavPillDimmer(
    snavHandler, SNAV_ALPHA_ACTIVE, SNAV_ALPHA_IDLE, SHANDLE_ALPHA_ACTIVE, SHANDLE_ALPHA_IDLE, 3000L);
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
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try {
      AppData.windowManager.addView(root, params);
      topOverlay = new java.lang.ref.WeakReference<>(root);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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

  public SmallView(String uuid) {
    device = Client.getDevice(uuid);
    clientController = Client.getClientController(uuid);
    if (device == null || clientController == null) return;
    initCommonView();
  }

  public SmallView(Device bootstrapDevice, boolean bootstrap) {
    this.device = bootstrapDevice;
    this.clientController = null;
    this.isBootstrap = bootstrap;
    initCommonView();
  }

  private void initCommonView() {
    // 小窗外框采用直角矩形：SurfaceView 画面零内缩直接铺满 body，与底层独立 Surface 图层矩形完全重合（不露角、无窄边）
    smallViewParams.gravity = Gravity.START | Gravity.TOP;
    menuContext = AppData.mainActivity != null ? AppData.mainActivity : AppData.applicationContext;
    smallView.barView.setVisibility(View.GONE);
    UiTheme.disableShadowOutline(smallView.barView);
    UiTheme.disableShadowOutline(smallView.barLine);
    UiTheme.disableShadowOutline(smallView.reSizeTl);
    UiTheme.disableShadowOutline(smallView.reSizeTr);
    UiTheme.disableShadowOutline(smallView.reSizeBl);
    UiTheme.disableShadowOutline(smallView.reSizeBr);
    setupSoftShadows();
    buildControlPanel();
    setNavBarHide(true);
    setFloatVideoListener();
    setReSizeListener();
    setBarListener();
    setButtonListener();
    setKeyEvent();
    updateTitleBarText();
    applyChromeTheme();
    smallView.barFull.setOnClickListener(v -> {
      hideMenu();
      if (clientController != null) clientController.handleAction("changeToFull", null, 0);
    });
    smallView.barMinimize.setOnClickListener(v -> {
      hideMenu();
      if (clientController != null) clientController.handleAction("changeToMini", null, 0);
    });
    smallView.barClose.setOnClickListener(v -> closeWindowByUser());
    smallView.body.setOutlineProvider(this);
    smallView.body.setClipToOutline(true);
    smallView.body.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
      alignBarToBody();
      alignSmallFloatingNav();
    });
    smallView.getRoot().getViewTreeObserver().addOnGlobalLayoutListener(this::alignBarToBody);
    smallView.textureViewLayout.setOnTouchListener((v, e) -> {
      if (e.getActionMasked() == MotionEvent.ACTION_DOWN) hideMenu();
      return false;
    });
  }

  private void closeWindowByUser() {
    hideMenu();
    if (isBootstrap && clientController == null) {
      if (device != null) {
        if (bootstrapAwaitSession) CLOSED_BOOTSTRAPS.add(device.uuid);
        removeBootstrapIfSame(device.uuid, this);
      }
      // 若会话已经建立（如即将回调），发关闭指令防残留；未建立时 handleBootstrapConnected 会因 CLOSED_BOOTSTRAPS 补关
      if (Client.getDevice(device.uuid) != null) Client.sendAction(device.uuid, "close", null, 0);
      hide();
    } else {
      Client.sendAction(device.uuid, "close", null, 0);
      hide();
    }
  }

  // 会话就绪后原地挂载 Surface 与控制器（保留已显示的窗口与 APP 列表面板，不打断用户）
  private void attachClientController(ClientController cc) {
    if (cc == null || smallView == null) return;
    stopStandaloneScreenOff();
    this.clientController = cc;
    this.isBootstrap = false;
    cc.attachExistingSmallView(this);
    android.view.View sv = cc.getTextureView();
    if (sv.getParent() instanceof ViewGroup) ((ViewGroup) sv.getParent()).removeView(sv);
    ViewGroup.LayoutParams hlp = smallView.textureViewLayout.getLayoutParams();
    hlp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
    hlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
    smallView.textureViewLayout.setLayoutParams(hlp);
    // 挂入前先按已知 videoSize 设好稳态目标宽高，随后同一主线程帧内同步应用 maxSize 并重算，
    // 避免先按占位 body 挂入再异步缩小产生一次明显尺寸跳动
    Pair<Integer, Integer> vs0 = cc.getVideoSize();
    if (vs0 != null && vs0.first > 0 && vs0.second > 0) {
      LAST_VIDEO_RATIO.put(device.getOriginUuid(), new Pair<>(vs0.first, vs0.second));
    }
    int[] targetPic = computeSteadySmallPicSize(device, vs0);
    ViewGroup.LayoutParams slp = sv.getLayoutParams();
    if (slp != null) {
      slp.width = targetPic[0]; slp.height = targetPic[1];
      sv.setLayoutParams(slp);
    }
    smallView.textureViewLayout.addView(sv, 0);
    updateMaxSize();
    cc.attachFreezeHint(smallView.getRoot());
    if (perfHud == null) perfHud = new PerfHud(AppData.applicationContext);
    perfHud.attach(smallView.getRoot(), true, smallView.body);
    cc.registerPerfHud(perfHud);
    top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.applyMirrorForMode(device, device.useLocalKeyboard, cc.getRemoteSdk(), cc);
    if (device.launcherHosted) {
      if (launcherPanels == null) launcherPanels = new LauncherSmallPanels(device, cc, smallView.textureViewLayout);
      launcherPanels.attachController(cc);
    }
    touchSnav();
  }

  public void show() {
    if (device == null || (clientController == null && !isBootstrap)) return;
    applyChromeTheme();
    setNavBarHide(true);
    smallView.barView.setVisibility(View.GONE);
    smallViewParams.x = device.smallX;
    smallViewParams.y = device.smallY;
    if (clientController != null) updateMaxSize();
    else {
      // 预显示占位直接按最终稳态公式计算目标画面宽高（与 attach 后 reCalculateTextureViewSize 一致），连接前后尺寸不变
      int[] bp = computeSteadySmallPicSize(device, null);
      ViewGroup.LayoutParams tlp = smallView.textureViewLayout.getLayoutParams();
      tlp.width = bp[0]; tlp.height = bp[1];
      smallView.textureViewLayout.setLayoutParams(tlp);
    }
    updateTitleBarText();
    smallView.navHome.setVisibility(View.VISIBLE);
    smallView.navRecents.setVisibility(View.VISIBLE);
    // 顶部已是内嵌标题栏，不再给画面上方留外挂横条的 25dp 空白 padding
    smallView.textureViewLayout.setPadding(0, 0, 0, 0);
    smallView.barView.setVisibility(View.GONE);
    isShow = true;
    smallView.getRoot().post(this::alignBarToBody);
    // 自定义分辨率(2:1)；自定义分辨率/PPI 只对扩展屏/单应用生效，镜像投屏忽略该配置
    boolean customResolutionApplies = device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR
      && device.customResolutionOnConnect;
    if (!customResolutionApplies && device.changeResolutionOnRunning && clientController != null) clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent(0.5f), 0);
    // 显示
    snavUserDragged = false;
    smallView.navEdgeHandle.setVisibility(View.GONE);
    smallView.launcherNavBar.setVisibility(View.VISIBLE);
    smallView.launcherNavBar.setTranslationX(0f);
    smallView.launcherNavBar.setTranslationY(0f);
    AppData.windowManager.addView(smallView.getRoot(), smallViewParams);
    smallView.getRoot().post(() -> { alignSmallFloatingNav(); touchSnav(); });
    registerOverlay(smallView.getRoot());
    topOverlay = new java.lang.ref.WeakReference<>(smallView.getRoot()); // 新显示的窗口即顶层
    if (clientController != null) {
      android.view.View sv = clientController.getTextureView();
      if (sv.getParent() instanceof ViewGroup) ((ViewGroup) sv.getParent()).removeView(sv);
      smallView.textureViewLayout.addView(sv, 0);
    }
    if (device.launcherHosted) {
      if (launcherPanels == null) {
        launcherPanels = new LauncherSmallPanels(device, clientController, smallView.textureViewLayout);
        launcherPanels.onRequestClose = this::markClosedAndHide;
      }
      launcherPanels.onShow();
    }
    if (clientController != null) {
      clientController.attachFreezeHint(smallView.getRoot());
      if (perfHud == null) perfHud = new PerfHud(AppData.applicationContext);
      perfHud.attach(smallView.getRoot(), true, smallView.body);
      clientController.registerPerfHud(perfHud);
    }
    ViewTools.viewAnim(smallView.getRoot(), true, 0, PublicTools.dp2px(40f), null);
    // 本机屏幕常亮策略（悬浮小窗模式）
    top.saymzx.easycontrol.app.helper.ScreenOnManager.start(
      top.saymzx.easycontrol.app.helper.ScreenOnManager.MODE_SMALL);
  }

  private void markClosedAndHide() {
    if (device != null && clientController == null && bootstrapAwaitSession) CLOSED_BOOTSTRAPS.add(device.uuid);
    if (device != null) removeBootstrapIfSame(device.uuid, this);
    hide();
  }

  private void stopStandaloneScreenOff() {
    if (standaloneScreenOff != null) {
      try { standaloneScreenOff.stop(); } catch (Exception ignored) { }
      standaloneScreenOff = null;
    }
  }

  public void hide() {
    stopStandaloneScreenOff();
    snavDimmer.cancel();
    if (launcherPanels != null) launcherPanels.hide();
    if (device != null) removeBootstrapIfSame(device.uuid, this);
    if (device == null) return;
    if (clientController != null) {
      clientController.detachFreezeHint(smallView.getRoot());
      try {
        if (perfHud != null) {
          clientController.unregisterPerfHud(perfHud);
          perfHud.detach();
        }
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      try {
        smallView.textureViewLayout.removeView(clientController.getTextureView());
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    try {
      AppData.windowManager.removeView(smallView.getRoot());
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
        if (device.smallToMiniOnRunning && clientController != null) clientController.handleAction("changeToMini", ByteBuffer.wrap("changeToSmall".getBytes()), 0);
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
    if (clientController != null) top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.applyMirrorForMode(device, device.useLocalKeyboard, clientController.getRemoteSdk(), clientController);
  }

  private final Runnable smallAutoKbTask = () -> {
    final Device dev = clientController != null ? clientController.getDevice() : null;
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
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  private void switchKeyboardMode() {
    if (clientController == null) return;
    final boolean target = !device.useLocalKeyboard;
    try {
      Device dbDev = AppData.dbHelper.getByUUID(device.getOriginUuid());
      if (dbDev != null) {
        dbDev.useLocalKeyboard = target;
        AppData.dbHelper.update(dbDev);
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
    if (target == smallView.barLine) target.setAlpha(SNAV_ALPHA_ACTIVE);
    target.setOnTouchListener((v, event) -> {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN: {
          touchSnav(); // 按下立即唤醒到悬浮导航栏同款激活透明度并重排 3 秒计时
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
          touchSnav(); // 拖动过程中持续保持唤醒、从松手后重新计时
          // 拖动限制，避免拖到状态栏
          if (y < statusBarHeight + 10) return true;
          // 更新
          updateSite(paramsX.get() + flipX, paramsY.get() + flipY);
          break;
        }
        case MotionEvent.ACTION_UP:
          if (!isFilp.get()) changeBarView();
          touchSnav();
          break;
        case MotionEvent.ACTION_CANCEL:
          touchSnav();
          break;
      }
      return true;
    });
  }

  private void toggleFollowSystemRotation() {
    final boolean target = !device.followSystemRotation;
    device.followSystemRotation = target;
    try {
      Device dbDev = AppData.dbHelper.getByUUID(device.getOriginUuid());
      if (dbDev != null) {
        dbDev.followSystemRotation = target;
        AppData.dbHelper.update(dbDev);
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (controlPanel != null) controlPanel.setFollowRotationState(target, menuContext);
    android.widget.Toast.makeText(AppData.applicationContext,
      target ? R.string.toast_follow_rotation_on : R.string.toast_follow_rotation_off,
      android.widget.Toast.LENGTH_SHORT).show();
  }

  private void buildControlPanel() {
    controlPanel = new CastControlPanel(menuContext, device, false, new CastControlPanel.Listener() {
      @Override public void onMini() {
        hideMenu();
        if (clientController == null) return;
        clientController.handleAction("changeToMini", null, 0);
      }

      @Override public void onWindowSwitch() {
        hideMenu();
        if (clientController != null) {
          clientController.handleAction("changeToFull", null, 0);
        } else {
          // 纯本地列表小窗无视频会话：切回全屏纯列表模式（同样不依赖扩展虚拟屏）
          try {
            android.content.Intent it = new android.content.Intent(AppData.applicationContext,
              top.saymzx.easycontrol.app.client.view.RemoteLauncherActivity.class);
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            it.putExtra("uuid", device != null ? device.getOriginUuid() : "");
            it.putExtra("launcherListOnly", true);
            it.putExtra("launcherVdFailed", true);
            AppData.applicationContext.startActivity(it);
            hide();
          } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
      }

      @Override public void onCloseCast() {
        closeWindowByUser();
      }

      @Override public void onRotate() {
        if (clientController != null) clientController.handleAction("buttonRotate", null, 0);
        hideMenu();
      }

      @Override public void onToggleNavBar() {
        // 与全屏一致：菜单里的隐藏导航不影响悬浮胶囊本身，保持常驻可见
        setNavBarHide(true);
      }

      @Override public void onPower() {
        top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.Status st =
          top.saymzx.easycontrol.app.helper.LauncherDeviceStatus.getCached(device != null ? device.getOriginUuid() : null);
        Boolean targetOn = st != null ? !st.awake : null;
        if (clientController != null) clientController.handleAction("buttonPower", null, 0);
        else top.saymzx.easycontrol.app.client.tools.ScreenOffControlManager.runShellOnce(device, "input keyevent 26");
        if (launcherPanels != null) launcherPanels.onScreenControlToggled(targetOn);
        hideMenu();
      }

      @Override public void onToggleLight() {
        light = !light;
        controlPanel.setLightState(light, menuContext);
        if (clientController != null) {
          clientController.handleAction(light ? "buttonLight" : "buttonLightOff", null, 0);
        } else {
          // 无会话列表小窗：复用熄屏 helper 常驻 off/awake 模式，保持每秒 userActivity 防 EMUI 10s 面板超时覆盖
          if (standaloneScreenOff == null) {
            standaloneScreenOff = new top.saymzx.easycontrol.app.client.tools.ScreenOffControlManager(device, light ? "awake" : "off");
            standaloneScreenOff.start();
          } else {
            standaloneScreenOff.setPanelOff(!light);
          }
        }
        if (launcherPanels != null) launcherPanels.onScreenControlToggled(light);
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

      @Override public void onToggleFollowRotation() {
        toggleFollowSystemRotation();
      }
    });
    controlPanel.setLightState(light, menuContext);
    if (clientController != null) controlPanel.setStatsController(clientController);
    controlPanel.setNavBarState(true, menuContext);
    controlPanel.setNavGroupVisible(false); // 小窗常驻悬浮胶囊，菜单最下方导航行不再显示
    controlPanel.applyFrostedGlassBackground();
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
    top.saymzx.easycontrol.app.ui.MaxHeightScrollView menuSv = new top.saymzx.easycontrol.app.ui.MaxHeightScrollView(menuContext);
    menuSv.setVerticalScrollBarEnabled(true);
    android.view.View panelRoot = controlPanel.getRootView();
    int panelW = panelRoot.getLayoutParams() != null && panelRoot.getLayoutParams().width > 0
      ? panelRoot.getLayoutParams().width : ViewGroup.LayoutParams.WRAP_CONTENT;
    menuSv.addView(panelRoot, new android.widget.ScrollView.LayoutParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT));
    smallView.barView.addView(menuSv, new android.widget.LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
  }

  // 小窗底部导航键监听（菜单动作统一由 CastControlPanel 处理）
  private void setButtonListener() {
    smallView.buttonBack.setOnClickListener(v -> navBackAction());
    smallView.buttonHome.setOnClickListener(v -> navHomeAction());
    smallView.buttonSwitch.setOnClickListener(v -> navRecentsAction());
    setupSmallFloatingNavBar();
  }

  private void setupSmallFloatingNavBar() {
    android.content.Context ctx = AppData.applicationContext;
    smallView.navMenu.setContentDescription(ctx.getString(R.string.ui_launcher_menu));
    smallView.navQuickSwitch.setContentDescription(ctx.getString(R.string.ui_panel_quick_switch));
    smallView.navHide.setContentDescription(ctx.getString(R.string.ui_launcher_collapse_nav));
    smallView.navEdgeHandle.setContentDescription(ctx.getString(R.string.ui_launcher_restore_nav));
    smallView.navBack.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
    smallView.navHome.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
    smallView.navRecents.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
    smallView.navMenu.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
    smallView.navQuickSwitch.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
    smallView.navHide.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
    smallView.launcherNavBar.setElevation(UiTheme.dp(ctx, 14f));
    smallView.launcherNavBar.setClipToOutline(true);
    top.saymzx.easycontrol.app.ui.FrostedGlassDrawable.applyLegacyShadowFix(smallView.launcherNavBar);
    applySnavTheme();

    smallView.navHide.setOnClickListener(v -> { touchSnav(); collapseSnavToEdge(); });
    smallView.navBack.setOnClickListener(v -> { touchSnav(); navBackAction(); });
    smallView.navHome.setOnClickListener(v -> { touchSnav(); navHomeAction(); });
    smallView.navRecents.setOnClickListener(v -> { touchSnav(); navRecentsAction(); });
    smallView.navMenu.setOnClickListener(v -> { touchSnav(); changeBarView(); touchSnav(); });
    // 长按三点直接旋转导航栏（无需打开菜单），轻点仍打开菜单
    smallView.navMenu.setOnLongClickListener(v -> {
      touchSnav();
      v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
      hideMenu();
      snavRotationStep = (snavRotationStep + 1) % 4;
      snavUserDragged = false;
      alignSmallFloatingNav();
      int res = snavRotationStep == 0 ? R.string.ui_nav_pos_bottom : snavRotationStep == 1 ? R.string.ui_nav_pos_right
        : snavRotationStep == 2 ? R.string.ui_nav_pos_top : R.string.ui_nav_pos_left;
      android.widget.Toast.makeText(AppData.applicationContext,
        v.getContext().getString(R.string.ui_nav_bar_title) + ": " + v.getContext().getString(res),
        android.widget.Toast.LENGTH_SHORT).show();
      return true;
    });
    // 最右侧快速切换按钮：触发快速切换应用弹框并在选中后切换当前小窗会话
    smallView.navQuickSwitch.setOnClickListener(v -> {
      touchSnav();
      hideMenu();
      showSwitchAppDialog();
    });
    smallView.navEdgeHandle.setOnClickListener(v -> restoreSnavFromEdge());
    smallView.navEdgeHandle.setOnTouchListener(this::onSnavHandleTouch);

    FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) smallView.launcherNavBar.getLayoutParams();
    flp.gravity = Gravity.TOP | Gravity.START;
    smallView.launcherNavBar.setLayoutParams(flp);
    snavTouchSlop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();
    View.OnTouchListener barDrag = this::onSnavBarDragTouch;
    smallView.launcherNavBar.setOnTouchListener(barDrag);
    smallView.navMenu.setOnTouchListener(barDrag);
    smallView.navBack.setOnTouchListener(barDrag);
    smallView.navHome.setOnTouchListener(barDrag);
    smallView.navRecents.setOnTouchListener(barDrag);
    smallView.navHide.setOnTouchListener(barDrag);
    smallView.navQuickSwitch.setOnTouchListener(barDrag);
  }

  private void applySnavTheme() {
    android.content.Context ctx = AppData.applicationContext;
    if (snavGlass == null) snavGlass = new top.saymzx.easycontrol.app.ui.FrostedGlassDrawable(ctx, UiTheme.dp(ctx, 18f));
    snavGlass.setDark(UiTheme.isAppNight(ctx)); // 液态空间胶囊跟随主题玻璃底（浅白玻/深玻）
    snavGlass.setCornerRadius(UiTheme.dp(ctx, 11f)); // 与压扁后的小窗胶囊高度匹配，避免重置成全半圆
    android.content.res.ColorStateList whiteTint = android.content.res.ColorStateList.valueOf(UiTheme.text(ctx));
    if (smallView != null) {
      smallView.navHide.setImageTintList(whiteTint);
      smallView.navBack.setImageTintList(whiteTint);
      smallView.navHome.setImageTintList(whiteTint);
      smallView.navRecents.setImageTintList(whiteTint);
      smallView.navMenu.setImageTintList(whiteTint);
      if (smallView.navQuickSwitch != null) smallView.navQuickSwitch.setImageTintList(whiteTint);
    }
    if (smallView.launcherNavBar.getBackground() != snavGlass) smallView.launcherNavBar.setBackground(snavGlass);
    // 手柄样式与全屏镜像/全屏桌面统一收口，不再单独覆盖成 primary 蓝箭头
    top.saymzx.easycontrol.app.ui.NavEdgeHandleStyle.apply(ctx, smallView.navEdgeHandle);
  }

  private boolean canSnavIdleDim() {
    if (!isShow || smallView == null) return false;
    return smallView.barView == null || smallView.barView.getVisibility() != View.VISIBLE;
  }

  private void scheduleSnavIdleDim() {
    if (smallView == null) return;
    snavDimmer.schedule(smallView.launcherNavBar, smallView.navEdgeHandle, smallView.barLine, snavGlass, this::canSnavIdleDim);
  }

  private void touchSnav() {
    if (smallView == null) return;
    snavDimmer.touch(smallView.launcherNavBar, smallView.navEdgeHandle, smallView.barLine, snavGlass, this::canSnavIdleDim);
  }

  private boolean onSnavBarDragTouch(View v, MotionEvent e) {
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        touchSnav();
        snavDragging = false;
        snavDownX = e.getRawX();
        snavDownY = e.getRawY();
        snavStartTx = smallView.launcherNavBar.getTranslationX();
        snavStartTy = smallView.launcherNavBar.getTranslationY();
        return false;
      case MotionEvent.ACTION_MOVE: {
        float dx = e.getRawX() - snavDownX, dy = e.getRawY() - snavDownY;
        if (!snavDragging && (Math.abs(dx) > snavTouchSlop || Math.abs(dy) > snavTouchSlop)) {
          snavDragging = true;
          v.setPressed(false);
          if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (snavDragging) {
          snavUserDragged = true;
          scheduleSnavIdleDim();
          applyClampedSnavTranslation(snavStartTx + dx, snavStartTy + dy);
          return true;
        }
        return false;
      }
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        if (snavDragging) { snavDragging = false; touchSnav(); return true; }
        return false;
    }
    return false;
  }

  // 胶囊拖动范围限制在小窗 body（含边框）内，绝不脱到小窗外面
  private void applyClampedSnavTranslation(float tx, float ty) {
    View bar = smallView.launcherNavBar;
    int bw = smallView.body.getWidth(), bh = smallView.body.getHeight();
    if (bw <= 0 || bh <= 0) { bar.setTranslationX(tx); bar.setTranslationY(ty); return; }
    int m = UiTheme.dp(AppData.applicationContext, 6f);
    float minTx = smallView.body.getLeft() + m - bar.getLeft();
    float maxTx = smallView.body.getRight() - m - bar.getRight();
    float minTy = smallView.body.getTop() + m - bar.getTop();
    float maxTy = smallView.body.getBottom() - m - bar.getBottom();
    bar.setTranslationX(Math.max(minTx, Math.min(maxTx, tx)));
    bar.setTranslationY(Math.max(minTy, Math.min(maxTy, ty)));
  }

  private int smallTopChromeH() {
    if (smallView.bar.getVisibility() == View.VISIBLE) {
      return smallView.bar.getHeight() > 0 ? smallView.bar.getHeight() : UiTheme.dp(AppData.applicationContext, 34f);
    }
    return UiTheme.dp(AppData.applicationContext, 22f);
  }

  // 手柄纵向活动区间：窗口左/右边框内侧、顶栏下方到底边之间
  private int[] snavHandleTopRange() {
    android.content.Context ctx = AppData.applicationContext;
    int topBarH = smallTopChromeH();
    int minT = smallView.body.getTop() + topBarH + UiTheme.dp(ctx, 8f);
    int hh = UiTheme.dp(ctx, 41f);
    int maxT = smallView.body.getBottom() - hh - UiTheme.dp(ctx, 8f);
    if (maxT < minT) maxT = Math.max(minT, smallView.body.getBottom() - hh);
    return new int[]{minT, maxT};
  }

  private void updateSnavHandleEdgePosition(int topY) {
    android.content.Context ctx = AppData.applicationContext;
    int hw = UiTheme.dp(ctx, 16f);
    int bodyLeft = smallView.body.getLeft();
    int bodyRight = smallView.body.getRight();
    if (bodyRight <= bodyLeft) bodyRight = smallView.getRoot().getWidth() - UiTheme.dp(ctx, 6f);
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(hw, UiTheme.dp(ctx, 41f), Gravity.TOP | Gravity.START);
    lp.leftMargin = snavDockLeft ? bodyLeft + UiTheme.dp(ctx, 1f) : Math.max(bodyLeft, bodyRight - hw - UiTheme.dp(ctx, 1f));
    int[] range = snavHandleTopRange();
    lp.topMargin = Math.max(range[0], Math.min(range[1], topY));
    smallView.navEdgeHandle.setLayoutParams(lp);
    smallView.navEdgeHandle.setRotation(snavDockLeft ? 0f : 180f);
  }

  private boolean snavCollapseAnimating = false;
  private float snavSavedTx = 0f, snavSavedTy = 0f;

  private void collapseSnavToEdge() {
    if (smallView == null || snavCollapseAnimating) return;
    hideMenu();
    if (smallView.body.getWidth() <= 0) return;
    if (smallView.navEdgeHandle.getVisibility() == View.VISIBLE) return;

    final android.widget.LinearLayout bar = smallView.launcherNavBar;
    final android.widget.ImageView handle = smallView.navEdgeHandle;
    top.saymzx.easycontrol.app.ui.NavEdgeHandleStyle.applyTheme(AppData.applicationContext, handle);
    bar.animate().cancel();
    handle.animate().cancel();

    final float savedTx = bar.getTranslationX(), savedTy = bar.getTranslationY();
    snavSavedTx = savedTx; snavSavedTy = savedTy;
    final float cx = bar.getLeft() + bar.getWidth() / 2f + savedTx;
    final float cy = bar.getTop() + bar.getHeight() / 2f + savedTy;
    float bodyL = smallView.body.getLeft(), bodyR = smallView.body.getRight();
    float distLeft = cx - bodyL, distRight = bodyR - cx;
    snavDockLeft = !(distRight < distLeft); // 只有离右窗缘距离 < 离左窗缘才吸右，否则优先吸左

    updateSnavHandleEdgePosition((int) (cy - UiTheme.dp(AppData.applicationContext, 20.5f)));
    FrameLayout.LayoutParams hlp = (FrameLayout.LayoutParams) handle.getLayoutParams();
    int hw = hlp.width, hh = hlp.height;
    float hCx = hlp.leftMargin + hw / 2f, hCy = hlp.topMargin + hh / 2f;
    float targetTx = hCx - (bar.getLeft() + bar.getWidth() / 2f);
    float targetTy = hCy - (bar.getTop() + bar.getHeight() / 2f);

    snavDimmer.cancel();
    snavCollapseAnimating = true;

    handle.setAlpha(0f);
    handle.setScaleX(0.55f);
    handle.setScaleY(0.55f);
    handle.setVisibility(View.VISIBLE);
    handle.animate().alpha(1f).scaleX(1f).scaleY(1f)
      .setStartDelay(110L).setDuration(190L).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();

    bar.animate().translationX(targetTx).translationY(targetTy).scaleX(0.55f).scaleY(0.55f).alpha(0f)
      .setDuration(250L).setInterpolator(new android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f))
      .withEndAction(() -> {
        snavCollapseAnimating = false;
        if (smallView == null) return;
        bar.setVisibility(View.GONE);
        bar.setTranslationX(snavSavedTx);
        bar.setTranslationY(snavSavedTy);
        bar.setScaleX(1f);
        bar.setScaleY(1f);
        bar.setAlpha(1f);
        if (snavGlass != null) snavGlass.setGlassAlpha(SNAV_ALPHA_ACTIVE);
        handle.setAlpha(1f);
        scheduleSnavIdleDim();
      }).start();
  }

  // 吸附手柄：按住可沿小窗左/右窗口边缘上下滑动（左右贴边位置不动），轻点展开还原胶囊
  private boolean onSnavHandleTouch(View v, MotionEvent e) {
    if (smallView == null) return false;
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        touchSnav();
        snavHandleDragging = false;
        snavHandleDownRawY = e.getRawY();
        snavHandleStartTop = ((FrameLayout.LayoutParams) v.getLayoutParams()).topMargin;
        return false;
      case MotionEvent.ACTION_MOVE: {
        float dy = e.getRawY() - snavHandleDownRawY;
        int slop = snavTouchSlop > 0 ? snavTouchSlop : UiTheme.dp(AppData.applicationContext, 8f);
        if (!snavHandleDragging && Math.abs(dy) > slop) {
          snavHandleDragging = true;
          v.setPressed(false);
          if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (snavHandleDragging) {
          touchSnav();
          FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
          updateSnavHandleEdgePosition(Math.round(snavHandleStartTop + dy));
          return true;
        }
        return false;
      }
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        if (snavHandleDragging) {
          snavHandleDragging = false;
          touchSnav();
          return true; // 拖动结束不触发点击展开
        }
        return false;
    }
    return false;
  }

  private void restoreSnavFromEdge() {
    if (smallView == null) return;
    final android.widget.LinearLayout bar = smallView.launcherNavBar;
    final android.widget.ImageView handle = smallView.navEdgeHandle;
    if (bar.getVisibility() == View.VISIBLE && handle.getVisibility() != View.VISIBLE) return;

    snavCollapseAnimating = false;
    bar.animate().cancel();
    handle.animate().cancel();

    FrameLayout.LayoutParams hlp = (FrameLayout.LayoutParams) handle.getLayoutParams();
    float hw = hlp.width, hh = hlp.height;
    float hCx = hlp.leftMargin + hw / 2f, hCy = hlp.topMargin + hh / 2f;

    handle.animate().alpha(0f).scaleX(0.65f).scaleY(0.65f).setDuration(150L)
      .withEndAction(() -> { handle.setVisibility(View.GONE); handle.setScaleX(1f); handle.setScaleY(1f); }).start();

    applyClampedSnavTranslation(snavSavedTx, snavSavedTy);
    float targetTx = bar.getTranslationX(), targetTy = bar.getTranslationY();
    float startTx = hCx - (bar.getLeft() + bar.getWidth() / 2f);
    float startTy = hCy - (bar.getTop() + bar.getHeight() / 2f);
    applyClampedSnavTranslation(startTx, startTy);
    float sx0 = bar.getTranslationX(), sy0 = bar.getTranslationY();

    bar.setVisibility(View.VISIBLE);
    bar.setAlpha(0f);
    bar.setScaleX(0.78f);
    bar.setScaleY(0.78f);
    bar.setTranslationX(sx0);
    bar.setTranslationY(sy0);
    if (snavGlass != null) snavGlass.setGlassAlpha(SNAV_ALPHA_ACTIVE);
    bar.animate().translationX(targetTx).translationY(targetTy).alpha(1f).scaleX(1f).scaleY(1f)
      .setDuration(280L).setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start();
    scheduleSnavIdleDim();
  }

  private int snavScreenEdgeMarginPx() {
    // 最小屏幕边框间距：导航条长度上限 = 屏幕宽度 - 2 倍该间距
    return UiTheme.dp(AppData.applicationContext, 8f);
  }

  // 小窗悬浮胶囊：默认尺寸比全屏小一号（36dp 方块按钮 vs 全屏 46dp），图标同步缩小；
  // 长度上限按屏幕宽 - 2*屏幕边框间距，窗口比胶囊窄时进一步同比缩小
  private void alignSmallFloatingNav() {
    if (smallView == null) return;
    android.content.Context ctx = AppData.applicationContext;
    smallView.navBar.setVisibility(View.GONE);
    int bodyW = smallView.body.getWidth();
    int padH = UiTheme.dp(ctx, 5f);
    // 镜像/单应用小窗胶囊不再显示快速切换按钮（需求移除），保持默认 GONE；桌面小窗保持原 5 键
    smallView.navQuickSwitch.setVisibility(View.GONE);
    View[] btns = {smallView.navHide, smallView.navBack, smallView.navHome, smallView.navRecents, smallView.navMenu};
    int visCount = 0;
    for (View b : btns) if (b.getVisibility() == View.VISIBLE) visCount++;
    visCount = Math.max(1, visCount);

    android.util.DisplayMetrics dm = PublicTools.getScreenSize();
    int maxBarWByScreen = dm.widthPixels - 2 * snavScreenEdgeMarginPx();
    int baseBtn = UiTheme.dp(ctx, 36f); // 小窗默认按钮 36dp，全屏为 46dp
    int btnSize = baseBtn;
    if (bodyW > 0) {
      int maxBarWByBody = bodyW - UiTheme.dp(ctx, 8f);
      int targetBarW = Math.min(maxBarWByScreen, maxBarWByBody);
      btnSize = Math.min(baseBtn, (targetBarW - padH * 2) / visCount);
      btnSize = Math.max(UiTheme.dp(ctx, 18f), btnSize);
    } else {
      btnSize = Math.min(baseBtn, (maxBarWByScreen - padH * 2) / visCount);
    }
    // 压扁小窗悬浮胶囊高度：宽度与图标显示尺寸不变，只减小按钮高度和纵向 padding
    final int btnH = Math.max(UiTheme.dp(ctx, 24f), Math.round(btnSize * 0.8f)); // 默认 36dp 宽 -> 29dp 高
    final boolean verticalBar = (snavRotationStep % 2) != 0;
    final int childW = verticalBar ? btnH : btnSize;
    final int childH = verticalBar ? btnSize : btnH;
    final int iconPad = Math.max(UiTheme.dp(ctx, 3f), Math.round(btnSize * 0.25f));
    final int iconPadV = Math.max(UiTheme.dp(ctx, 3f), Math.round(iconPad * 0.5f));
    for (View b : btns) {
      ViewGroup.LayoutParams lp = b.getLayoutParams();
      if (lp.width != childW || lp.height != childH) {
        lp.width = childW;
        lp.height = childH;
        b.setLayoutParams(lp);
      }
      if (b.getPaddingLeft() != iconPad || b.getPaddingTop() != iconPadV) b.setPadding(iconPad, iconPadV, iconPad, iconPadV);
    }
    // 固定顺序（图标自身 rotation 完全不改）：竖向菜单键在最上面（上→下 ⋮/□/○/△/<），横向菜单键在最右边（左→右 </△/○/□/⋮）
    android.widget.LinearLayout navBar = smallView.launcherNavBar;
    View[] ordered = verticalBar
      ? new View[]{smallView.navMenu, smallView.navRecents, smallView.navHome, smallView.navBack, smallView.navHide}
      : new View[]{smallView.navHide, smallView.navBack, smallView.navHome, smallView.navRecents, smallView.navMenu};
    if (navBar.getChildCount() != ordered.length + 1 || navBar.getChildAt(0) != ordered[0]) {
      navBar.removeAllViews();
      for (View v : ordered) navBar.addView(v);
      navBar.addView(smallView.navQuickSwitch); // 保持隐藏的快速切换视图仍在父容器内
    }
    navBar.setOrientation(verticalBar ? android.widget.LinearLayout.VERTICAL : android.widget.LinearLayout.HORIZONTAL);
    navBar.setGravity(verticalBar ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
    navBar.setPadding(verticalBar ? 0 : padH, verticalBar ? padH : 0, verticalBar ? 0 : padH, verticalBar ? padH : 0);
    if (snavGlass == null) { snavGlass = new top.saymzx.easycontrol.app.ui.FrostedGlassDrawable(ctx, UiTheme.dp(ctx, 999f)); snavGlass.setDark(UiTheme.isAppNight(ctx)); }
    snavGlass.setCornerRadius(Math.min(childW, childH) * 0.45f);
    if (navBar.getBackground() != snavGlass) navBar.setBackground(snavGlass);

    if (bodyW > 0) {
      FrameLayout.LayoutParams barLp = (FrameLayout.LayoutParams) navBar.getLayoutParams();
      barLp.gravity = Gravity.TOP | Gravity.START;
      if (!snavUserDragged) {
        int barW = verticalBar ? (childW + padH * 2) : (childW * visCount + padH * 2);
        int barH = verticalBar ? (childH * visCount + padH * 2) : childH;
        int topBarH = smallTopChromeH();
        int minTop = smallView.body.getTop() + topBarH + UiTheme.dp(ctx, 4f);
        int bodyRight = smallView.body.getRight() > smallView.body.getLeft() ? smallView.body.getRight() : smallView.body.getLeft() + bodyW;
        int nl, nt;
        if (snavRotationStep == 0) {
          nl = smallView.body.getLeft() + Math.max(0, (bodyW - barW) / 2);
          nt = Math.max(minTop, smallView.body.getBottom() - barH - UiTheme.dp(ctx, 12f));
        } else if (snavRotationStep == 2) {
          nl = smallView.body.getLeft() + Math.max(0, (bodyW - barW) / 2);
          nt = minTop;
        } else {
          int sideM = UiTheme.dp(ctx, 8f);
          int availTop = minTop, availBottom = Math.max(minTop, smallView.body.getBottom() - sideM);
          nt = Math.max(minTop, Math.min(availTop + Math.max(0, (availBottom - availTop - barH) / 2),
            Math.max(minTop, smallView.body.getBottom() - barH - sideM)));
          nl = snavRotationStep == 1 ? bodyRight - barW - sideM : smallView.body.getLeft() + sideM;
        }
        if (barLp.leftMargin != nl || barLp.topMargin != nt) {
          barLp.leftMargin = nl;
          barLp.topMargin = nt;
          navBar.setLayoutParams(barLp);
        }
        navBar.setTranslationX(0f);
        navBar.setTranslationY(0f);
      } else {
        applyClampedSnavTranslation(navBar.getTranslationX(), navBar.getTranslationY());
      }
    }
    if (smallView.navEdgeHandle.getVisibility() == View.VISIBLE) {
      FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) smallView.navEdgeHandle.getLayoutParams();
      updateSnavHandleEdgePosition(lp.topMargin);
    }
  }

  private void navBackAction() {
    if (device.launcherHosted && launcherPanels != null) launcherPanels.onNavBack();
    else if (clientController != null) clientController.handleAction("buttonBack", null, 0);
  }

  private void navHomeAction() {
    if (device.launcherHosted && launcherPanels != null) launcherPanels.onNavHome();
    else if (clientController != null) clientController.handleAction("buttonHome", null, 0);
  }

  private void navRecentsAction() {
    if (device.launcherHosted && launcherPanels != null) launcherPanels.onNavRecents();
    else if (clientController != null) clientController.handleAction("buttonSwitch", null, 0);
  }

  private void showSwitchAppDialog() {
    QuickSwitchAppDialog.show(AppData.mainActivity, device, true, (pkg, name) -> {
      if (device.launcherHosted && launcherPanels != null) launcherPanels.launchApp(pkg, name);
      else Client.switchApp(device.uuid, pkg); // 切换当前实例，用实例 uuid
      top.saymzx.easycontrol.app.helper.AppStore.addRecent(device.getOriginUuid(), pkg, name);
    });
  }

  // 小窗导航栏：常驻悬浮胶囊；顶部标题栏恒 GONE，顶部居中只留横杠句柄（拖动移窗/点击弹菜单）
  private void setNavBarHide(boolean ignored) {
    if (clientController != null) clientController.setNavBarShown(true);
    smallView.navBar.setVisibility(View.GONE);
    smallView.bar.setVisibility(View.GONE);
    smallView.barLine.setVisibility(View.VISIBLE);
    smallView.launcherNavBar.setVisibility(View.VISIBLE);
    smallView.navEdgeHandle.setVisibility(View.GONE);
    if (controlPanel != null) controlPanel.setNavBarState(true, menuContext);
    touchSnav();
    smallView.getRoot().post(() -> { alignSmallFloatingNav(); alignBarToBody(); });
  }

  // 小窗顶栏、外框、底部导航栏按 App 当前主题（浅色/深色/OLED）着色
  private void applyChromeTheme() {
    smallView.body.setElevation(0f);
    Context tc = UiTheme.wrapContext(AppData.applicationContext);
    int bodyBg = UiTheme.isOledActive(tc) ? android.graphics.Color.BLACK : UiTheme.surface(tc);
    smallView.body.setBackground(UiTheme.roundStroke(bodyBg, 0f,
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

    applySnavTheme();
    smallView.navBar.setVisibility(View.GONE);
    int pad = UiTheme.dp(tc, 6f);
    smallView.buttonBack.setPadding(pad, pad, pad, pad);
    smallView.buttonHome.setPadding(pad, pad, pad, pad);
    smallView.buttonSwitch.setPadding(pad, pad, pad, pad);
    smallView.buttonBack.setImageTintList(iconTint);
    smallView.buttonHome.setImageTintList(iconTint);
    smallView.buttonSwitch.setImageTintList(iconTint);
  }

  // 控制面板开关：展开时立即 VISIBLE，收起时立即 GONE（不驻留透明动画层，不影响帧延迟）
  private android.view.View menuScrim;

  private void ensureMenuScrim() {
    if (smallView == null || menuScrim != null) return;
    ViewGroup root = (ViewGroup) smallView.getRoot();
    menuScrim = new View(AppData.applicationContext);
    menuScrim.setBackgroundColor(0x00000000); // 透明遮罩，只拦截外部点击关闭菜单不加深背景
    menuScrim.setClickable(true);
    menuScrim.setOnClickListener(v -> hideMenu());
    int idx = root.indexOfChild(smallView.launcherNavBar);
    if (idx < 0) idx = 0;
    root.addView(menuScrim, idx, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
  }

  private void changeBarView() {
    touchSnav();
    ensureMenuScrim();
    boolean toShowView = smallView.barView.getVisibility() == View.GONE;
    // 打开小窗菜单前同步检查主题并刷新小窗外框/顶栏/底栏配色，避免换肤后仍是旧配色
    applyChromeTheme();
    if (toShowView && controlPanel != null && !controlPanel.isThemeUpToDate()) buildControlPanel();
    smallView.barView.animate().cancel();
    smallView.barView.setAlpha(1f); // 普通毛玻璃菜单：背景磨砂为 0.72 透明度，View 保持 1 让文字清晰
    smallView.barView.setTranslationY(0f);
    smallView.barView.setVisibility(toShowView ? View.VISIBLE : View.GONE);
    if (menuScrim != null) menuScrim.setVisibility(toShowView ? View.VISIBLE : View.GONE);
    if (!toShowView) smallView.menuShadow.setVisibility(View.GONE);
    alignBarToBody();
    if (toShowView) smallView.barView.post(this::alignBarToBody);
  }

  public void hideMenu() {
    smallView.barView.animate().cancel();
    if (menuScrim != null) menuScrim.setVisibility(View.GONE);
    touchSnav();
    smallView.barView.setAlpha(1f);
    smallView.barView.setVisibility(View.GONE);
    smallView.menuShadow.setVisibility(View.GONE);
    snavHandler.postDelayed(this::requestLayoutSafe, 60L);
  }

  private void requestLayoutSafe() {
    if (smallView != null) smallView.getRoot().requestLayout();
  }

  private static final int BODY_SHADOW_SPREAD_DP = 17;
  private static final int MENU_SHADOW_SPREAD_DP = 18;

  private void setupSoftShadows() {
    android.content.Context ctx = AppData.applicationContext;
    UiTheme.disableShadowOutline(smallView.bodyShadow);
    UiTheme.disableShadowOutline(smallView.menuShadow);
    smallView.bodyShadow.setBackground(new SoftShadowDrawable(UiTheme.dp(ctx, 2f), UiTheme.dp(ctx, BODY_SHADOW_SPREAD_DP)));
    smallView.menuShadow.setBackground(new SoftShadowDrawable(UiTheme.dp(ctx, 20f), UiTheme.dp(ctx, MENU_SHADOW_SPREAD_DP)));
    smallView.getRoot().setClipToPadding(false);
    smallView.barView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> alignMenuShadowToActual());
  }

  // 让 body 外阴影层精确包住 body（四周外扩 spread，内缘与 body 圆角对齐）
  private void alignBodyShadow() {
    if (smallView == null || smallView.bodyShadow == null) return;
    int spread = UiTheme.dp(AppData.applicationContext, BODY_SHADOW_SPREAD_DP);
    int bw = smallView.body.getWidth(), bh = smallView.body.getHeight();
    if (bw <= 0 || bh <= 0) return;
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) smallView.bodyShadow.getLayoutParams();
    int nl = smallView.body.getLeft() - spread;
    int nt = smallView.body.getTop() - spread;
    int nw = bw + spread * 2, nh = bh + spread * 2;
    if (lp.leftMargin != nl || lp.topMargin != nt || lp.width != nw || lp.height != nh || smallView.bodyShadow.getVisibility() != View.VISIBLE) {
      lp.gravity = Gravity.TOP | Gravity.START;
      lp.leftMargin = Math.max(0, nl);
      lp.topMargin = Math.max(0, nt);
      lp.width = nw;
      lp.height = nh;
      smallView.bodyShadow.setLayoutParams(lp);
      smallView.bodyShadow.setVisibility(View.VISIBLE);
    }
  }

  // 用菜单最终真实布局结果（getLeft/getTop/getWidth/getHeight）对齐阴影，保证内缘与菜单四边像素级一致、四边外扩相等
  private void alignMenuShadowToActual() {
    if (smallView == null) return;
    if (smallView.barView.getVisibility() != View.VISIBLE) {
      if (smallView.menuShadow.getVisibility() != View.GONE) smallView.menuShadow.setVisibility(View.GONE);
      return;
    }
    int mw = smallView.barView.getWidth(), mh = smallView.barView.getHeight();
    int menuLeft = smallView.barView.getLeft(), menuTop = smallView.barView.getTop();
    if (mw <= 0 || mh <= 0) return;
    int spread = UiTheme.dp(AppData.applicationContext, MENU_SHADOW_SPREAD_DP);
    int ml = Math.max(0, menuLeft - spread), mt = Math.max(0, menuTop - spread);
    int pl = menuLeft - ml, pt = menuTop - mt;
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) smallView.menuShadow.getLayoutParams();
    int nl = ml, nt = mt, nw = pl + mw + spread, nh = pt + mh + spread;
    android.graphics.drawable.Drawable bg = smallView.menuShadow.getBackground();
    if (bg instanceof SoftShadowDrawable) ((SoftShadowDrawable) bg).setInnerInsets(pl, pt, spread, spread);
    if (lp.leftMargin != nl || lp.topMargin != nt || lp.width != nw || lp.height != nh
        || lp.gravity != (Gravity.TOP | Gravity.START) || smallView.menuShadow.getVisibility() != View.VISIBLE) {
      lp.gravity = Gravity.TOP | Gravity.START;
      lp.leftMargin = nl;
      lp.topMargin = nt;
      lp.width = nw;
      lp.height = nh;
      smallView.menuShadow.setLayoutParams(lp);
      smallView.menuShadow.setVisibility(View.VISIBLE);
      smallView.getRoot().requestLayout();
    }
  }

  // 拖拽条与分组菜单对齐：画面 body 屏幕坐标不变；菜单严格限制在物理屏幕内且不超出根窗口非负坐标（防裁剪）
  private void alignBarToBody() {
    if (smallView == null || smallView.getRoot() == null) return;
    alignBodyShadow();
    int bodyW = smallView.body.getWidth();
    if (bodyW <= 0) return;

    int bodyLeft = smallView.body.getLeft();
    int bodyTop = smallView.body.getTop();
    if (smallView.menuShadow.getVisibility() == View.VISIBLE && smallView.barView.getVisibility() != View.VISIBLE) {
      smallView.menuShadow.setVisibility(View.GONE);
    }
    // 新版标题栏已内嵌在 body 内全宽铺满；仅兼容旧外挂悬浮横条（FrameLayout 父容器）才做水平居中
    if (smallView.bar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
      FrameLayout.LayoutParams barLp = (FrameLayout.LayoutParams) smallView.bar.getLayoutParams();
      int newBarLeft = bodyLeft + Math.max(0, (bodyW - smallView.bar.getWidth()) / 2);
      if (barLp.leftMargin != newBarLeft) {
        barLp.leftMargin = newBarLeft;
        smallView.bar.setLayoutParams(barLp);
      }
    }

    // 细横线句柄水平居中悬浮在画面上方（与 body 顶边对齐）；
    // 小窗缩到很小时 bodyW 可能小于 bar_line 默认 120dp，此时同步收缩横条宽度，避免 (bodyW-lineW)/2 变负被钳成 0 导致横条偏左不居中
    if (smallView.barLine.getVisibility() == View.VISIBLE) {
      FrameLayout.LayoutParams lineLp = (FrameLayout.LayoutParams) smallView.barLine.getLayoutParams();
      int maxLineW = UiTheme.dp(AppData.applicationContext, 120f);
      int lineW = Math.max(1, Math.min(maxLineW, bodyW));
      int newLineLeft = bodyLeft + (bodyW - lineW) / 2;
      int newLineTop = Math.max(0, bodyTop);
      if (lineLp.width != lineW || lineLp.leftMargin != newLineLeft || lineLp.topMargin != newLineTop) {
        lineLp.width = lineW;
        lineLp.leftMargin = newLineLeft;
        lineLp.topMargin = newLineTop;
        smallView.barLine.setLayoutParams(lineLp);
      }
    }

    View menu = smallView.barView;
    if (menu.getVisibility() != View.VISIBLE) {
      smallView.menuShadow.setVisibility(View.GONE);
      return;
    }

    int[] rootLoc = new int[2];
    smallView.getRoot().getLocationOnScreen(rootLoc);
    DisplayMetrics dm = PublicTools.getScreenSize();
    int screenW = dm.widthPixels, screenH = dm.heightPixels;
    int gap = PublicTools.dp2px(10f), edge = PublicTools.dp2px(8f);
    int minTopScreen = statusBarHeight > 0 ? statusBarHeight + edge : edge;
    // 最小边距大于菜单阴影外扩半径，保证 menu_shadow 四边都完整留出 spread，且菜单 margin 不为负不被裁切
    int minMargin = UiTheme.dp(AppData.applicationContext, MENU_SHADOW_SPREAD_DP + 6f);

    // 菜单限高容器：先放开到整屏可用高度测自然尺寸，再按胶囊周围上/下/左/右择优定最终高度
    top.saymzx.easycontrol.app.ui.MaxHeightScrollView sv =
      smallView.barView.getChildCount() == 1 && smallView.barView.getChildAt(0) instanceof top.saymzx.easycontrol.app.ui.MaxHeightScrollView
        ? (top.saymzx.easycontrol.app.ui.MaxHeightScrollView) smallView.barView.getChildAt(0) : null;
    int availScreenH = Math.max(PublicTools.dp2px(180f), screenH - minTopScreen - edge);
    // 固定内容自然宽度并以它为测量上限，避免等距 Space 在 AT_MOST 下把面板撑成满屏宽
    int maxWAllowed = screenW - edge * 2;
    if (sv != null && sv.getChildCount() > 0) {
      android.view.View content = sv.getChildAt(0);
      content.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
      int cw = content.getMeasuredWidth();
      if (cw > 0) {
        int pinnedW = Math.min(cw, maxWAllowed);
        maxWAllowed = pinnedW;
        content.getLayoutParams().width = pinnedW;
        content.setLayoutParams(content.getLayoutParams());
        sv.getLayoutParams().width = pinnedW;
        sv.setLayoutParams(sv.getLayoutParams());
      }
    }
    if (sv != null) sv.setMaxHeightPx(availScreenH);
    menu.measure(View.MeasureSpec.makeMeasureSpec(maxWAllowed, View.MeasureSpec.AT_MOST),
      View.MeasureSpec.makeMeasureSpec(availScreenH, View.MeasureSpec.AT_MOST));
    int natW = menu.getMeasuredWidth(), natH = menu.getMeasuredHeight();
    if (natW <= 0 || natH <= 0) return;

    // 参考胶囊当前屏幕矩形（旋转后胶囊位置会变），若胶囊隐藏则退回小窗 body 矩形
    android.view.View navRef = smallView.launcherNavBar != null && smallView.launcherNavBar.getVisibility() == View.VISIBLE
      ? smallView.launcherNavBar : smallView.body;
    int[] barLoc = new int[2];
    navRef.getLocationOnScreen(barLoc);
    int sBarL = barLoc[0], sBarT = barLoc[1];
    int sBarR = sBarL + navRef.getWidth(), sBarB = sBarT + navRef.getHeight();
    boolean verticalBar = (sBarR - sBarL) < (sBarB - sBarT);

    int[][] dirS = new int[][]{
      {(int) ((sBarL + sBarR) / 2f - natW / 2f), sBarT - natH - gap}, // 0 上
      {(int) ((sBarL + sBarR) / 2f - natW / 2f), sBarB + gap},        // 1 下
      {sBarL - natW - gap, (int) ((sBarT + sBarB) / 2f - natH / 2f)}, // 2 左
      {sBarR + gap, (int) ((sBarT + sBarB) / 2f - natH / 2f)}         // 3 右
    };
    int[] capH = {sBarT - gap - minTopScreen, screenH - sBarB - gap - edge, screenH - minTopScreen - edge, screenH - minTopScreen - edge};
    int[] capW = {screenW - edge * 2, screenW - edge * 2, sBarL - gap - edge, screenW - sBarR - gap - edge};

    long bestScore = Long.MAX_VALUE;
    int bestIdx = 1, bestW = natW, bestH = natH;
    for (int i = 0; i < 4; i++) {
      int hMax = Math.max(PublicTools.dp2px(160f), capH[i]);
      int wMax = Math.max(PublicTools.dp2px(160f), capW[i]);
      int mw = Math.min(natW, wMax), mh = Math.min(natH, hMax);
      long loss = (long) (natH - mh) + (long) (natW - mw) * 2L; // 被截掉的尺寸越小越完整
      long bias = verticalBar ? (i >= 2 ? 0 : 3) : (i <= 1 ? 0 : 3); // 同朝向方向微优先
      long score = loss * 100L + bias;
      if (score < bestScore) { bestScore = score; bestIdx = i; bestW = mw; bestH = mh; }
    }
    if (sv != null) sv.setMaxHeightPx(bestH);
    menu.measure(View.MeasureSpec.makeMeasureSpec(Math.min(natW, maxWAllowed), View.MeasureSpec.AT_MOST),
      View.MeasureSpec.makeMeasureSpec(bestH, View.MeasureSpec.AT_MOST));
    int mw = menu.getMeasuredWidth(), mh = menu.getMeasuredHeight();

    // 选中方向重新按真实 mw/mh 对齐胶囊中心（上/下按胶囊水平居中，左/右按胶囊垂直居中），再钳制在物理屏幕内
    int wantScreenLeft, wantScreenTop;
    if (bestIdx == 0) { wantScreenLeft = (sBarL + sBarR - mw) / 2; wantScreenTop = sBarT - mh - gap; }
    else if (bestIdx == 1) { wantScreenLeft = (sBarL + sBarR - mw) / 2; wantScreenTop = sBarB + gap; }
    else if (bestIdx == 2) { wantScreenLeft = sBarL - mw - gap; wantScreenTop = (sBarT + sBarB - mh) / 2; }
    else { wantScreenLeft = sBarR + gap; wantScreenTop = (sBarT + sBarB - mh) / 2; }
    wantScreenLeft = Math.max(edge, Math.min(wantScreenLeft, screenW - mw - edge));
    wantScreenTop = Math.max(minTopScreen, Math.min(wantScreenTop, screenH - mh - edge));

    // 保证菜单在根悬浮窗内 margin >= minMargin：不足时左移/上移根窗口原点，并等值补偿 body/导航条/横杠边距使画面位置不变
    int curRootX = rootLoc[0], curRootY = rootLoc[1];
    int shiftX = 0, shiftY = 0;
    if (wantScreenLeft - curRootX < minMargin) shiftX = (minMargin - (wantScreenLeft - curRootX));
    if (wantScreenTop - curRootY < minMargin) shiftY = (minMargin - (wantScreenTop - curRootY));
    if (shiftX > 0 || shiftY > 0) {
      int newRootX = Math.max(0, smallViewParams.x - shiftX);
      int newRootY = Math.max(0, smallViewParams.y - shiftY);
      int realShiftX = smallViewParams.x - newRootX, realShiftY = smallViewParams.y - newRootY;
      smallViewParams.x = newRootX;
      smallViewParams.y = newRootY;
      AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
      if (realShiftX != 0 || realShiftY != 0) {
        FrameLayout.LayoutParams bodyLp = (FrameLayout.LayoutParams) smallView.body.getLayoutParams();
        bodyLp.leftMargin += realShiftX;
        bodyLp.topMargin += realShiftY;
        smallView.body.setLayoutParams(bodyLp);
        // 同步补偿导航条与顶部横杠的 margin，避免画面不动但它们相对 body 跑偏
        FrameLayout.LayoutParams navLp = (FrameLayout.LayoutParams) smallView.launcherNavBar.getLayoutParams();
        navLp.leftMargin += realShiftX; navLp.topMargin += realShiftY;
        smallView.launcherNavBar.setLayoutParams(navLp);
        FrameLayout.LayoutParams lineLp = (FrameLayout.LayoutParams) smallView.barLine.getLayoutParams();
        lineLp.leftMargin += realShiftX; lineLp.topMargin += realShiftY;
        smallView.barLine.setLayoutParams(lineLp);
        rootLoc[0] += realShiftX;
        rootLoc[1] += realShiftY;
      }
    }

    FrameLayout.LayoutParams menuLp = (FrameLayout.LayoutParams) menu.getLayoutParams();
    int targetLeft = Math.max(minMargin, wantScreenLeft - rootLoc[0]);
    int targetTop = Math.max(minMargin, wantScreenTop - rootLoc[1]);
    if (menuLp.leftMargin != targetLeft || menuLp.topMargin != targetTop || menuLp.width != mw) {
      menuLp.leftMargin = targetLeft;
      menuLp.topMargin = targetTop;
      menuLp.width = mw;
      menu.setLayoutParams(menuLp);
    }
    smallView.barView.post(() -> { alignBodyShadow(); alignMenuShadowToActual(); });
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
    final int[] startParamsX = new int[1];
    final int[] startParamsY = new int[1];
    final float[] ratio = new float[1];
    handle.setOnTouchListener((v, event) -> {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          if (clientController == null) return true;
          hideMenu(); // 收起菜单避免其尺寸/边距偏移参与根窗口 WRAP_CONTENT 测量
          downX[0] = (int) event.getRawX();
          downY[0] = (int) event.getRawY();
          ViewGroup.LayoutParams lp = clientController.getTextureView().getLayoutParams();
          startWidth[0] = lp.width;
          startHeight[0] = lp.height;
          startParamsX[0] = smallViewParams.x;
          startParamsY[0] = smallViewParams.y;
          Pair<Integer, Integer> vs = clientController.getVideoSize();
          ratio[0] = (vs != null && vs.second != 0) ? (float) vs.first / vs.second : (float) startWidth[0] / startHeight[0];
          isResizing = true;
          break;
        case MotionEvent.ACTION_MOVE:
          if (!isResizing || clientController == null) break;
          int dx = (int) event.getRawX() - downX[0];
          int dy = (int) event.getRawY() - downY[0];
          // 左/上角：向外拖（dx<0 或 dy<0）应放大，故取反
          int effDx = left ? -dx : dx;
          int effDy = top ? -dy : dy;
          int width, height;
          Pair<Integer, Integer> maxPic = ClientController.getSmallWindowMaxPictureSize();
          if (dragResizeEnabled()) {
            // 拖拽自适应：宽高各自跟随手指独立变化，预钳制在屏幕可容纳范围内防止底层 surface 越界裁剪
            width = Math.max(startWidth[0] + effDx, 1);
            height = Math.max(startHeight[0] + effDy, 1);
            width = Math.min(width, maxPic.first);
            height = Math.min(height, maxPic.second);
          } else {
            // 普通模式：强制等比，取较大位移为基准，并预钳制宽度使换算高度也不超屏幕上限
            float r = ratio[0] > 0 ? ratio[0] : 0.5f;
            float deltaByHeight = effDy * r;
            float delta = Math.abs(effDx) >= Math.abs(deltaByHeight) ? effDx : deltaByHeight;
            width = Math.max(startWidth[0] + (int) delta, 1);
            int maxWByRatio = Math.min(maxPic.first, Math.round(maxPic.second * r));
            width = Math.min(width, Math.max(1, maxWByRatio));
            height = 0; // 控制器按 ratio 从 width 算高度
          }

          // 主线程同步应用画面尺寸与窗口坐标：尺寸增长量中属于被拖动左/上边的部分，
          // 通过反向平移根窗口 x/y 抵消，使对角（右下/右/下/左上）在屏幕上纹丝不动。
          int[] pic = clientController.applySmallWindowSizeSync(width, height);
          int newX = left ? startParamsX[0] + (startWidth[0] - pic[0]) : startParamsX[0];
          int newY = top ? startParamsY[0] + (startHeight[0] - pic[1]) : startParamsY[0];
          if (newX != smallViewParams.x || newY != smallViewParams.y) {
            updateView(newX, newY);
          }

          if (dragResizeEnabled()) {
            lastDragWidth = pic[0];
            lastDragHeight = pic[1];
            long now = System.currentTimeMillis();
            if (now - lastResizeTime >= 300) {
              lastResizeTime = now;
              sendResize(pic[0], pic[1]);
            }
          }
          break;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
          isResizing = false;
          flushDragResize();
          // 持久化缩放后的窗口位置（供下次以小窗打开及方向切换时读取）
          if (clientController != null) updateSite(smallViewParams.x, smallViewParams.y);
          // 松手布局落定后做一次温和位置收拢（仅修正超出屏幕的边缘，不改变比例、不瞬移窗口）
          smallView.getRoot().postDelayed(this::checkSizeAndSite, 160L);
          break;
      }
      return true;
    });
  }

  // 直接把宽高交给控制器设置，绕开按比例 contain 缩放
  private void setSmallWindowSize(int width, int height) {
    if (clientController == null) return;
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
    if (clientController == null) return;
    clientController.handleAction("writeByteBuffer",
      top.saymzx.easycontrol.app.client.tools.ControlPacket.createChangeResolutionEvent(width, height), 0);
  }

  private void updateSite(int x, int y) {
    if (clientController == null) {
      // 纯列表/预显示小窗没有视频会话：直接移动悬浮窗并记录位置
      if (device != null) {
        if (smallView.body.getWidth() <= smallView.body.getHeight()) {
          device.smallX = x;
          device.smallY = y;
        } else {
          device.smallXLan = x;
          device.smallYLan = y;
        }
      }
      updateView(x, y);
      return;
    }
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

  private static final java.util.Map<String, Pair<Integer, Integer>> LAST_VIDEO_RATIO =
    new java.util.concurrent.ConcurrentHashMap<>();

  /** 与 ClientController.reCalculateTextureViewSize 的 maxSize/smallLength 公式保持一致，用于预显示与同步预钳制目标画面宽高。 */
  private static int[] computeSteadySmallPicSize(Device d, Pair<Integer, Integer> knownVideo) {
    int minL = PublicTools.dp2px(200f);
    int lw = Math.max(d.smallLength, minL);
    int lh = Math.max(d.smallLengthLan, minL);
    int vw = 1080, vh = 2160;
    Pair<Integer, Integer> vs = knownVideo;
    if ((vs == null || vs.first <= 0 || vs.second <= 0) && d.getOriginUuid() != null) {
      Pair<Integer, Integer> cached = LAST_VIDEO_RATIO.get(d.getOriginUuid());
      if (cached != null && cached.first > 0 && cached.second > 0) vs = cached;
    }
    if (vs != null && vs.first > 0 && vs.second > 0) {
      vw = vs.first; vh = vs.second;
    } else if (d.customResolutionOnConnect && d.customResolutionWidth > 0 && d.customResolutionHeight > 0) {
      vw = d.customResolutionWidth; vh = d.customResolutionHeight;
    } else if (d.dragResize) {
      android.util.DisplayMetrics dm = PublicTools.getScreenSize();
      vw = dm.widthPixels; vh = dm.heightPixels;
    }
    // 与 reCalculateTextureViewSize 一致：窗口已显示时竖屏上限取 (lw, lw)，横屏取 (lh, lh)
    int mFirst = vw < vh ? lw : lh;
    int mSecond = vw < vh ? lw : lh;
    int tmp1 = vh * mFirst / vw;
    if (mSecond > tmp1) return new int[]{mFirst, tmp1};
    return new int[]{vw * mSecond / vh, mSecond};
  }

  private void updateMaxSize() {
    if (clientController == null) return;
    clientController.applySmallMaxSizeSync(device.smallLength, device.smallLengthLan);
  }

  public boolean isShow() {
    return isShow;
  }

  // 当前小窗在屏幕上的位置与尺寸
  public int[] getWindowRect() {
    int w = smallView.getRoot().getWidth();
    int h = smallView.getRoot().getHeight();
    if (w <= 0 && clientController != null) w = clientController.getTextureView().getWidth();
    if (h <= 0 && clientController != null) h = clientController.getTextureView().getHeight();
    return new int[]{smallViewParams.x, smallViewParams.y, w, h};
  }

  // 设置键盘监听：本机键盘模式走文本/剪贴板同步，远端键盘模式保持 keycode
  private void setKeyEvent() {
    smallView.editText.setRemoteInputListener(new RemoteInputEditText.RemoteInputListener() {
      @Override public void onCommitText(String text) {
        if (clientController != null) clientController.sendLocalInputText(text);
      }
      @Override public void onKeyAction(int keyCode) {
        if (clientController != null) clientController.sendLocalInputKey(keyCode, 0);
      }
    });
    smallView.editText.setLocalKeyboardMode(device.useLocalKeyboard);
    smallView.editText.setOnKeyListener((v, keyCode, event) -> {
      if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) return false;
      if (event.getAction() == KeyEvent.ACTION_DOWN && smallView.editText.handleSpecialKey(keyCode)) {
        if (clientController != null) clientController.handleAction("writeByteBuffer", ControlPacket.createKeyEvent(keyCode, event.getMetaState()), 0);
        return true;
      }
      return false;
    });
  }

  // 检查画面是否超出：只做屏幕安全边界的温和收拢；尺寸已由 setSmallWindowSize 预钳制，不再瞬移窗口或二次改坏比例
  public void checkSizeAndSite() {
    if (!isShow || isResizing || smallView == null) return;
    DisplayMetrics screenSize = PublicTools.getScreenSize();
    int bw = smallView.body.getWidth(), bh = smallView.body.getHeight();
    if (bw <= 0 || bh <= 0) return;
    Pair<Integer, Integer> maxPic = ClientController.getSmallWindowMaxPictureSize();
    if (bw > maxPic.first + 2 || bh > maxPic.second + 2) {
      int w = Math.min(bw, maxPic.first), h = Math.min(bh, maxPic.second);
      setSmallWindowSize(w, dragResizeEnabled() ? h : 0);
      return;
    }
    int[] loc = new int[2];
    smallView.body.getLocationOnScreen(loc);
    int edgePad = PublicTools.dp2px(4f);
    int minLeft = edgePad, maxRight = screenSize.widthPixels - edgePad;
    int minTop = Math.max(edgePad, statusBarHeight / 2), maxBottom = screenSize.heightPixels - edgePad;
    int dx = 0, dy = 0;
    if (loc[0] < minLeft) dx = minLeft - loc[0];
    else if (loc[0] + bw > maxRight) dx = maxRight - (loc[0] + bw);
    if (loc[1] < minTop) dy = minTop - loc[1];
    else if (loc[1] + bh > maxBottom) dy = maxBottom - (loc[1] + bh);
    if (dx != 0 || dy != 0) {
      updateView(smallViewParams.x + dx, smallViewParams.y + dy);
    }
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
    outline.setRect(0, 0, view.getWidth(), view.getHeight());
  }

  private static int statusBarHeight = 0;

  static {
    @SuppressLint("InternalInsetResource") int resourceId = AppData.applicationContext.getResources().getIdentifier("status_bar_height", "dimen", "android");
    if (resourceId > 0) {
      statusBarHeight = AppData.applicationContext.getResources().getDimensionPixelSize(resourceId);
    }
  }

}
