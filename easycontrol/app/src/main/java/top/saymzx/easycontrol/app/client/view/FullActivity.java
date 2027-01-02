package top.saymzx.easycontrol.app.client.view;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.util.Objects;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.client.tools.ControlPacket;
import top.saymzx.easycontrol.app.databinding.ActivityFullBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.UiTheme;

public class FullActivity extends top.saymzx.easycontrol.app.ui.LcActivity implements SensorEventListener {
  @Override protected boolean useSoftUiSystemBars() { return false; }
  @Override protected boolean recreateOnThemeChange() { return false; }
  private volatile boolean isClose = false;
  private Device device;
  private ClientController clientController;
  private ActivityFullBinding activityFullBinding;
  // 拖拽自适应：全屏分辨率=本机真实分辨率，记录上次已发送的尺寸避免重复 resize
  private int lastFullResizeW = 0;
  private int lastFullResizeH = 0;
  private boolean rotationLockedBySetting = false;
  private int lastRemoteOrientation = android.content.res.Configuration.ORIENTATION_UNDEFINED;
  private int lastLocalOrientation = Configuration.ORIENTATION_UNDEFINED;
  private boolean light = true;
  private PerfHud perfHud;
  private CastControlPanel controlPanel;
  private Context menuContext;

  // 悬浮控制按钮：中间时半透明可拖动、单击展开控制条；靠近屏幕边缘时吸附边缘并缩成小按钮
  private boolean navBarShown = true;
  private static final float FNAV_ALPHA_ACTIVE = 0.72f;
  private top.saymzx.easycontrol.app.ui.FrostedGlassDrawable fnavGlass;
  private static final float FNAV_ALPHA_IDLE = 0.34f;
  private static final float FHANDLE_ALPHA_ACTIVE = 0.68f;
  private static final float FHANDLE_ALPHA_IDLE = 0.30f;
  private final android.os.Handler fnavHandler = new android.os.Handler(android.os.Looper.getMainLooper());
  private boolean fnavDragging = false;
  private int fnavRotationStep = 0; // 悬浮导航胶囊朝向：0=底部横排 1=右侧竖排 2=顶部横排 3=左侧竖排
  private float fnavDownX, fnavDownY, fnavStartTx, fnavStartTy;
  private int fnavTouchSlop = 10;
  private final top.saymzx.easycontrol.app.ui.NavPillDimmer navDimmer = new top.saymzx.easycontrol.app.ui.NavPillDimmer(
    fnavHandler, FNAV_ALPHA_ACTIVE, FNAV_ALPHA_IDLE, FHANDLE_ALPHA_ACTIVE, FHANDLE_ALPHA_IDLE, 3000L);
  private int touchSlop;
  private static final int EDGE_NONE = 0;
  private static final int EDGE_LEFT = 1;
  private static final int EDGE_RIGHT = 2;
  private static final int EDGE_TOP = 3;
  private static final int EDGE_BOTTOM = 4;
  private static final float MORE_BTN_SIZE_DP = 44f;
  private static final float MORE_EDGE_THICK_DP = 16f;
  private static final float MORE_EDGE_LENGTH_DP = 44f;
  private static final float MORE_EDGE_SNAP_DP = 16f;
  private static final float MORE_EDGE_GAP_DP = 8f;
  private boolean moreCollapsed = false;
  private int moreCollapsedSide = EDGE_NONE;

  // 悬浮按钮空闲处理：在中间时淡化，靠近边缘时缩小吸附到边缘
  private static final long MORE_FADE_DELAY = 3000L;
  private static final float MORE_FADE_ALPHA = 0.42f;
  private final Runnable fadeMoreRunnable = this::onMoreIdle;

  private static int clampInt(int value, int min, int max) {
    if (max < min) return min;
    return Math.max(min, Math.min(value, max));
  }

  private int[] getFullScreenSize() {
    // 优先用悬浮按钮所在的根容器实测宽高（与 margin 坐标系一致），旋转回调早期窗口尚未重排时再回退 DisplayMetrics
    if (activityFullBinding != null && activityFullBinding.getRoot() != null
        && activityFullBinding.getRoot().getWidth() > 0 && activityFullBinding.getRoot().getHeight() > 0) {
      return new int[]{activityFullBinding.getRoot().getWidth(), activityFullBinding.getRoot().getHeight()};
    }
    android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
    getWindowManager().getDefaultDisplay().getMetrics(dm);
    return new int[]{dm.widthPixels, dm.heightPixels};
  }

  /** 横竖屏/窗口尺寸变化后：把圆球按钮或贴边胶囊重新钳制/吸附在当前屏幕内并保证可见。 */
  private void clampMoreButtonToScreen() {
    if (activityFullBinding == null || activityFullBinding.buttonMore == null) return;
    int[] screen = getFullScreenSize();
    int btn = PublicTools.dp2px(MORE_BTN_SIZE_DP);
    if (moreCollapsed) {
      int side = moreCollapsedSide != EDGE_NONE ? moreCollapsedSide : EDGE_LEFT;
      collapseMoreToEdge(side); // 内部按新宽高重算贴边 leftMargin/topMargin 并设为 VISIBLE + alpha=1
      saveMorePos();
      return;
    }
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    int nx = clampInt(lp.leftMargin, 0, Math.max(0, screen[0] - btn));
    int ny = clampInt(lp.topMargin, 0, Math.max(0, screen[1] - btn));
    if (nx != lp.leftMargin || ny != lp.topMargin) {
      lp.leftMargin = nx;
      lp.topMargin = ny;
      activityFullBinding.buttonMore.setLayoutParams(lp);
      saveMorePos();
    }
    refreshFloatingMoreVisibility();
    // 若旋转前面板开着，重新按当前按钮位置摆放菜单，避免菜单跑出屏幕
    if (activityFullBinding.barView.getVisibility() == View.VISIBLE && !moreCollapsed) {
      activityFullBinding.barView.post(() -> {
        View anchor = activityFullBinding.navMenu;
        if (activityFullBinding.barView.getVisibility() == View.VISIBLE) showMenuBeside(anchor);
      });
    }
  }

  // 当前普通悬浮按钮距屏幕边缘是否在吸附阈值内，返回最近边缘
  private int nearestEdgeSide() {
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    int[] screen = getFullScreenSize();
    int size = PublicTools.dp2px(MORE_BTN_SIZE_DP);
    int left = lp.leftMargin;
    int top = lp.topMargin;
    int right = screen[0] - (left + size);
    int bottom = screen[1] - (top + size);
    int min = Math.min(Math.min(left, right), Math.min(top, bottom));
    if (min > PublicTools.dp2px(MORE_EDGE_SNAP_DP)) return EDGE_NONE;
    if (min == left) return EDGE_LEFT;
    if (min == right) return EDGE_RIGHT;
    if (min == top) return EDGE_TOP;
    return EDGE_BOTTOM;
  }

  // 悬浮按钮空闲：中间圆形按钮 → 淡化；靠近边缘 → 吸附缩成小按钮；贴边小按钮空闲 → 同样淡化
  private void onMoreIdle() {
    if (activityFullBinding.barView.getVisibility() == View.VISIBLE) return;
    if (moreCollapsed) {
      activityFullBinding.buttonMoreEdge.animate().alpha(MORE_FADE_ALPHA).setDuration(400).start();
      return;
    }
    int side = nearestEdgeSide();
    if (side != EDGE_NONE) {
      collapseMoreToEdge(side);
    } else {
      activityFullBinding.buttonMore.animate().alpha(MORE_FADE_ALPHA).setDuration(400).start();
    }
  }

  // 恢复当前形态悬浮按钮不透明并重新计时；菜单展开时不淡化
  private void wakeMore() {
    AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
    View target = moreCollapsed ? activityFullBinding.buttonMoreEdge : activityFullBinding.buttonMore;
    target.animate().alpha(1f).setDuration(120).start();
    if (activityFullBinding.barView.getVisibility() != View.VISIBLE)
      AppData.uiHandler.postDelayed(fadeMoreRunnable, MORE_FADE_DELAY);
  }

  // 根据导航条显隐与贴边缩小状态刷新悬浮按钮形态
  private void refreshFloatingMoreVisibility() {
    // 镜像全屏菜单与底栏统一由桌面投屏同款悬浮胶囊承担，旧三点/贴边/角标按钮一律隐藏不干扰
    activityFullBinding.buttonMoreFixed.setVisibility(View.GONE);
    activityFullBinding.buttonHideNavFixed.setVisibility(View.GONE);
    activityFullBinding.buttonMore.setVisibility(View.GONE);
    activityFullBinding.buttonMoreEdge.setVisibility(View.GONE);
  }

  // 吸附到边缘并缩小为贴边小按钮
  private void collapseMoreToEdge(int side) {
    if (activityFullBinding.barView.getVisibility() == View.VISIBLE)
      activityFullBinding.barView.setVisibility(View.GONE);
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    int[] screen = getFullScreenSize();
    int btn = PublicTools.dp2px(MORE_BTN_SIZE_DP);
    int gap = PublicTools.dp2px(MORE_EDGE_GAP_DP);
    int thick = PublicTools.dp2px(MORE_EDGE_THICK_DP);
    int len = PublicTools.dp2px(MORE_EDGE_LENGTH_DP);
    int centerX = lp.leftMargin + btn / 2;
    int centerY = lp.topMargin + btn / 2;
    int maxLeft = Math.max(gap, screen[0] - btn - gap);
    int maxTop = Math.max(gap, screen[1] - btn - gap);
    int snappedLeft = lp.leftMargin;
    int snappedTop = lp.topMargin;
    switch (side) {
      case EDGE_LEFT:
        snappedLeft = gap;
        snappedTop = clampInt(centerY - btn / 2, gap, maxTop);
        break;
      case EDGE_RIGHT:
        snappedLeft = maxLeft;
        snappedTop = clampInt(centerY - btn / 2, gap, maxTop);
        break;
      case EDGE_TOP:
        snappedTop = gap;
        snappedLeft = clampInt(centerX - btn / 2, gap, maxLeft);
        break;
      case EDGE_BOTTOM:
        snappedTop = maxTop;
        snappedLeft = clampInt(centerX - btn / 2, gap, maxLeft);
        break;
    }
    // 记录贴边后的普通按钮位置，展开时回到这里
    lp.leftMargin = snappedLeft;
    lp.topMargin = snappedTop;
    activityFullBinding.buttonMore.setLayoutParams(lp);
    saveMorePos();
    // 小按钮位置：吸附在屏幕边缘，沿边中心与普通按钮中心一致
    boolean horizontal = side == EDGE_TOP || side == EDGE_BOTTOM;
    android.view.ViewGroup.MarginLayoutParams edgeLp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMoreEdge.getLayoutParams();
    edgeLp.width = horizontal ? len : thick;
    edgeLp.height = horizontal ? thick : len;
    if (side == EDGE_LEFT) {
      edgeLp.leftMargin = 0;
      edgeLp.topMargin = clampInt(snappedTop + btn / 2 - len / 2, 0, Math.max(0, screen[1] - len));
    } else if (side == EDGE_RIGHT) {
      edgeLp.leftMargin = Math.max(0, screen[0] - thick);
      edgeLp.topMargin = clampInt(snappedTop + btn / 2 - len / 2, 0, Math.max(0, screen[1] - len));
    } else if (side == EDGE_TOP) {
      edgeLp.leftMargin = clampInt(snappedLeft + btn / 2 - len / 2, 0, Math.max(0, screen[0] - len));
      edgeLp.topMargin = 0;
    } else {
      edgeLp.leftMargin = clampInt(snappedLeft + btn / 2 - len / 2, 0, Math.max(0, screen[0] - len));
      edgeLp.topMargin = Math.max(0, screen[1] - thick);
    }
    activityFullBinding.buttonMoreEdge.setLayoutParams(edgeLp);
    // 贴边胶囊外侧直角贴合屏幕边缘、内侧 8dp 圆角 + 磨砂墨蓝灰玻璃底，避免外凸圆角悬空感
    applyEdgePillBackground(side);
    // 小按钮内的 3 个连续小点方向随贴边方向切换（左右边竖向排列，上下边横向排列）
    activityFullBinding.buttonMoreEdgeHandle.setRotation(horizontal ? 90f : 0f);
    moreCollapsed = true;
    moreCollapsedSide = side;
    AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
    activityFullBinding.buttonMoreEdge.animate().cancel();
    activityFullBinding.buttonMoreEdge.setAlpha(1f);
    refreshFloatingMoreVisibility();
    // 贴边小按钮出现后同样 3 秒无操作变半透明
    wakeMore();
  }

  private void applyEdgePillBackground(int side) {
    android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
    gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
    gd.setColor(0xB81F2433);
    float r = PublicTools.dp2px(8f);
    // cornerRadii 顺序：左上x,y 右上x,y 右下x,y 左下x,y；靠屏幕外缘的角置 0
    float[] radii;
    switch (side) {
      case EDGE_LEFT: // 贴左屏边：左角为 0，右侧（屏幕内）圆角
        radii = new float[]{0, 0, r, r, r, r, 0, 0};
        break;
      case EDGE_RIGHT: // 贴右屏边：右角为 0，左侧圆角
        radii = new float[]{r, r, 0, 0, 0, 0, r, r};
        break;
      case EDGE_TOP: // 贴上屏边：上角为 0，下侧圆角
        radii = new float[]{0, 0, 0, 0, r, r, r, r};
        break;
      case EDGE_BOTTOM:
      default:
        radii = new float[]{r, r, r, r, 0, 0, 0, 0};
        break;
    }
    gd.setCornerRadii(radii);
    gd.setStroke(Math.max(1, PublicTools.dp2px(0.8f)), 0x2EFFFFFF);
    android.graphics.drawable.GradientDrawable mask = new android.graphics.drawable.GradientDrawable();
    mask.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
    mask.setCornerRadii(radii);
    mask.setColor(android.graphics.Color.WHITE);
    activityFullBinding.buttonMoreEdge.setBackground(new android.graphics.drawable.RippleDrawable(
      android.content.res.ColorStateList.valueOf(0x26FFFFFF), gd, mask));
  }

  // 菜单 toggle：同一个按钮再次点击即隐藏；菜单出现在触发按钮旁边
  private void toggleMenu(View anchor) {
    if (activityFullBinding.barView.getVisibility() == View.VISIBLE) {
      hideMenu();
    } else {
      showMenuBeside(anchor);
    }
  }

  // 把分组悬浮卡片定位到悬浮导航胶囊旁边的最佳空位（上/下/左/右择优），保证完整显示且不压住胶囊
  private void showMenuBeside(View anchor) {
    cancelPendingAutoKb(); // 展开菜单时立即取消任何待执行的本机键盘弹出检查
    navDimmer.cancel();
    android.widget.LinearLayout bar = activityFullBinding.barView;
    bar.animate().cancel();
    bar.setAlpha(1f); // 普通毛玻璃菜单：背景磨砂为 0.72 透明度，View 保持 1 让文字清晰
    bar.setTranslationX(0f);
    bar.setTranslationY(0f);
    // 换肤后未重开投屏也要立即用最新主题：展开菜单前同步检查主题签名，不一致则原地重建面板
    if (controlPanel != null && !controlPanel.isThemeUpToDate()) buildControlPanel();

    android.view.View rootView = activityFullBinding.getRoot();
    int rootW = rootView.getWidth() > 0 ? rootView.getWidth() : getResources().getDisplayMetrics().widthPixels;
    int rootH = rootView.getHeight() > 0 ? rootView.getHeight() : getResources().getDisplayMetrics().heightPixels;
    int edge = PublicTools.dp2px(8f), gap = PublicTools.dp2px(10f);

    // 让菜单内容放进限高 ScrollView，横屏或小屏候选侧高度不足时可在菜单内部滚动而不是被屏幕裁切
    if (bar.getChildCount() != 1 || !(bar.getChildAt(0) instanceof top.saymzx.easycontrol.app.ui.MaxHeightScrollView)) {
      if (bar.getChildCount() > 0) {
        android.view.View content = bar.getChildAt(0);
        bar.removeAllViews();
        top.saymzx.easycontrol.app.ui.MaxHeightScrollView sv = new top.saymzx.easycontrol.app.ui.MaxHeightScrollView(this);
        sv.addView(content, new android.widget.ScrollView.LayoutParams(
          content.getLayoutParams() != null && content.getLayoutParams().width > 0 ? content.getLayoutParams().width : ViewGroup.LayoutParams.WRAP_CONTENT,
          ViewGroup.LayoutParams.WRAP_CONTENT));
        bar.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      }
    }
    top.saymzx.easycontrol.app.ui.MaxHeightScrollView sv =
      bar.getChildCount() == 1 && bar.getChildAt(0) instanceof top.saymzx.easycontrol.app.ui.MaxHeightScrollView
        ? (top.saymzx.easycontrol.app.ui.MaxHeightScrollView) bar.getChildAt(0) : null;
    // 先用 UNSPECIFIED 测出面板真实自然宽度并固定到内容/容器，再以该宽度为测量上限，避免被弹性 Space 拉满屏幕宽
    int maxWAllowed = rootW - edge * 2;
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
    if (sv != null) sv.setMaxHeightPx(rootH - edge * 2);
    bar.measure(View.MeasureSpec.makeMeasureSpec(maxWAllowed, View.MeasureSpec.AT_MOST),
      View.MeasureSpec.makeMeasureSpec(rootH - edge * 2, View.MeasureSpec.AT_MOST));
    int natW = bar.getMeasuredWidth(), natH = bar.getMeasuredHeight();

    // 参考对象：整条悬浮导航胶囊（若已收起成小手柄则用锚点），位置坐标换算到 bar 的父容器
    android.view.View navRef = activityFullBinding.launcherNavBar != null
      && activityFullBinding.launcherNavBar.getVisibility() == View.VISIBLE ? activityFullBinding.launcherNavBar : anchor;
    int[] aLoc = new int[2], pLoc = new int[2];
    navRef.getLocationOnScreen(aLoc);
    ((View) bar.getParent()).getLocationOnScreen(pLoc);
    int barL = aLoc[0] - pLoc[0], barT = aLoc[1] - pLoc[1];
    int barR = barL + navRef.getWidth(), barB = barT + navRef.getHeight();
    boolean verticalBar = barR - barL < barB - barT;

    int[][] dirLp = new int[][]{
      {(int) ((barL + barR) / 2f - natW / 2f), barT - natH - gap},
      {(int) ((barL + barR) / 2f - natW / 2f), barB + gap},
      {barL - natW - gap, (int) ((barT + barB) / 2f - natH / 2f)},
      {barR + gap, (int) ((barT + barB) / 2f - natH / 2f)}
    };
    int[] capH = {barT - gap - edge, rootH - barB - gap - edge, rootH - edge * 2, rootH - edge * 2};
    int[] capW = {rootW - edge * 2, rootW - edge * 2, barL - gap - edge, rootW - barR - gap - edge};

    long bestScore = Long.MAX_VALUE;
    int bestW = natW, bestH = natH, bestL = edge, bestT = edge;
    for (int i = 0; i < 4; i++) {
      int hMax = Math.max(PublicTools.dp2px(140f), capH[i]);
      int wMax = Math.max(PublicTools.dp2px(140f), capW[i]);
      int mw = Math.min(natW, wMax), mh = Math.min(natH, hMax);
      long loss = (long) (natH - mh) + (long) (natW - mw) * 2L;
      long bias = verticalBar ? (i >= 2 ? 0 : 3) : (i <= 1 ? 0 : 3);
      long score = loss * 100L + bias;
      if (score < bestScore) {
        bestScore = score; bestW = mw; bestH = mh;
        bestL = clampInt(dirLp[i][0], edge, Math.max(edge, rootW - mw - edge));
        bestT = clampInt(dirLp[i][1], edge, Math.max(edge, rootH - mh - edge));
      }
    }
    if (sv != null) sv.setMaxHeightPx(bestH);
    android.view.ViewGroup.LayoutParams rawLp = bar.getLayoutParams();
    rawLp.width = bestW;
    rawLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
    android.view.ViewGroup.MarginLayoutParams lp = (android.view.ViewGroup.MarginLayoutParams) rawLp;
    lp.leftMargin = bestL;
    lp.topMargin = bestT;
    bar.setLayoutParams(lp);
    bar.setVisibility(View.VISIBLE);
    // 菜单展开：保持悬浮按钮不透明、停掉淡化计时
    AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
    activityFullBinding.buttonMore.animate().cancel();
    activityFullBinding.buttonMore.setAlpha(1f);
    activityFullBinding.buttonMoreEdge.animate().cancel();
    activityFullBinding.buttonMoreEdge.setAlpha(1f);
  }

  // 收起菜单：立即设为 GONE（不驻留透明浮层，避免影响帧延迟），并恢复淡化计时
  private void hideMenu() {
    if (activityFullBinding.barView.getVisibility() != View.VISIBLE) return;
    activityFullBinding.barView.animate().cancel();
    activityFullBinding.barView.setVisibility(View.GONE);
    wakeMore();
    scheduleFnavIdleDim();
  }

  // 悬浮按钮位置记忆：横竖屏分别保存/恢复，下次进入全屏回到上次位置
  private String morePosKey() {
    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    return land ? "l" : "p";
  }

  private void restoreMorePos() {
    android.content.SharedPreferences sp = getSharedPreferences("easycontrol_float_btn", MODE_PRIVATE);
    String k = morePosKey();
    int defX = PublicTools.dp2px(8f), defY = PublicTools.dp2px(8f);
    int x = sp.getInt("x_" + k, defX);
    int y = sp.getInt("y_" + k, defY);
    int[] screen = getFullScreenSize();
    int btn = PublicTools.dp2px(MORE_BTN_SIZE_DP);
    x = clampInt(x, 0, Math.max(0, screen[0] - btn));
    y = clampInt(y, 0, Math.max(0, screen[1] - btn));
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    lp.leftMargin = x;
    lp.topMargin = y;
    activityFullBinding.buttonMore.setLayoutParams(lp);
    // 上次位置靠近边缘时直接显示为贴边小按钮，在中间保持普通悬浮按钮
    int side = nearestEdgeSide();
    if (side != EDGE_NONE) collapseMoreToEdge(side);
    else refreshFloatingMoreVisibility();
  }

  private void saveMorePos() {
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    getSharedPreferences("easycontrol_float_btn", MODE_PRIVATE).edit()
      .putInt("x_" + morePosKey(), lp.leftMargin)
      .putInt("y_" + morePosKey(), lp.topMargin)
      .apply();
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setLocale(this);
    ViewTools.setFullScreen(this);
    activityFullBinding = ActivityFullBinding.inflate(this.getLayoutInflater());
    setContentView(activityFullBinding.getRoot());
    String uuid = getIntent().getStringExtra("uuid");
    device = Client.getDevice(uuid);
    clientController = Client.getClientController(uuid);
    if (device == null || clientController == null) return;
    menuContext = this;
    clientController.setFullView(this);
    clientController.setVideoSizeListener((w, h) -> onRemoteVideoSizeChanged(w, h));
    refreshRemoteOrientationFromVideoSize();
    lastLocalOrientation = getResources().getConfiguration().orientation;
    touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
    activityFullBinding.barView.setVisibility(View.GONE);
    buildControlPanel();
    setupFloatingNavBar();
    applyNavBarOrientation();
    setNavBarHide(true);
    // 按键监听
    setButtonListener();
    // 点击投屏画面区域时若菜单展开则关闭（返回 false 不消费事件，不影响画面触摸透传）
    activityFullBinding.textureViewLayout.setOnTouchListener((v, e) -> {
      if (e.getActionMasked() == MotionEvent.ACTION_DOWN) hideMenu();
      return false;
    });
    restoreMorePos(); // 恢复悬浮按钮上次位置
    // 监听根容器尺寸变化（横竖屏旋转、键盘/分屏导致窗口缩放）：尺寸一变立即把悬浮按钮拉回屏幕内
    activityFullBinding.getRoot().addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
      if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
        activityFullBinding.getRoot().post(this::applyWindowFlagsForKeyboardMode);
        activityFullBinding.getRoot().post(this::clampFnavToScreen);
        activityFullBinding.getRoot().post(this::clampMoreButtonToScreen);
        activityFullBinding.getRoot().postDelayed(this::clampFnavToScreen, 200L);
        activityFullBinding.getRoot().postDelayed(this::clampMoreButtonToScreen, 200L);
      }
    });
    activityFullBinding.getRoot().post(this::clampMoreButtonToScreen);
    setKeyEvent();
    // 更新textureView
    activityFullBinding.textureViewLayout.addView(clientController.getTextureView(), 0);
    clientController.attachFreezeHint((android.view.ViewGroup) activityFullBinding.getRoot());
    activityFullBinding.textureViewLayout.post(this::updateMaxSize);
    // 性能信息 HUD：覆盖在投屏画面顶部，可拖动，样式/开关由全局设置控制
    perfHud = new PerfHud(this);
    perfHud.attach((android.view.ViewGroup) activityFullBinding.getRoot(), false, null);
    clientController.registerPerfHud(perfHud);
    // 页面自动旋转监听在 onResume/onPause 成对注册注销，避免返回前台后失效
    // 悬浮按钮空闲自动淡化计时
    wakeMore();
    // 本机屏幕常亮策略（全屏模式）
    top.saymzx.easycontrol.app.helper.ScreenOnManager.start(
      top.saymzx.easycontrol.app.helper.ScreenOnManager.MODE_FULL);
    initLocalKeyboardAvoidance();
    applyLocalKeyboardMode();
    top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.applyMirrorForMode(device, device.useLocalKeyboard, clientController.getRemoteSdk(), clientController);
  }

  private float fullTouchDownX, fullTouchDownY;
  private long fullTouchDownTime = 0L;

  private void initLocalKeyboardAvoidance() {
    try {
      // 防止系统在 IME/焦点变化后重置沉浸标志导致状态栏重新常驻：本机键盘模式下一旦失去 FULLSCREEN 标志立即补回
      activityFullBinding.getRoot().setOnSystemUiVisibilityChangeListener((visibility) -> {
        if (device != null && device.useLocalKeyboard && (visibility & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
          activityFullBinding.getRoot().post(this::applyWindowFlagsForKeyboardMode);
        }
      });
      // 用系统标准 ADJUST_RESIZE：键盘弹出时系统自动把根容器缩到键盘上方，再在布局/inset 变化后重算画面尺寸
      getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
      activityFullBinding.bodyLayout.setOnApplyWindowInsetsListener((v, insets) -> {
        v.post(() -> { if (activityFullBinding != null) activityFullBinding.getRoot().post(this::updateMaxSize); });
        return insets;
      });
      activityFullBinding.textureViewLayout.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
        if (activityFullBinding != null) {
          activityFullBinding.getRoot().removeCallbacks(updateMaxSizeOnce);
          activityFullBinding.getRoot().postDelayed(updateMaxSizeOnce, 60L);
        }
      });
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  private final Runnable updateMaxSizeOnce = () -> { if (activityFullBinding != null) updateMaxSize(); };

  private final Runnable reapplyFullscreenTask = () -> {
    if (activityFullBinding != null) applyWindowFlagsForKeyboardMode();
  };

  // 旋转/回到前台/重新获得焦点后系统可能重置沉浸标志，立即与布局稳定后各补一次，避免状态栏区域露出白条
  private void reapplyFullscreenAfterLayout() {
    if (activityFullBinding == null) return;
    applyWindowFlagsForKeyboardMode();
    View root = activityFullBinding.getRoot();
    root.removeCallbacks(reapplyFullscreenTask);
    root.post(reapplyFullscreenTask);
    root.postDelayed(reapplyFullscreenTask, 120L);
    root.postDelayed(reapplyFullscreenTask, 350L);
  }

  private void applyKeyboardAvoidance(int ignoredKbH) {
    if (activityFullBinding != null) activityFullBinding.textureViewLayout.post(this::updateMaxSize);
  }

  // 本机键盘模式下保留沉浸隐藏状态栏的 View 标志（IMMERSIVE_STICKY / SYSTEM_UI_FLAG_FULLSCREEN），
  // 只清掉会阻止 ADJUST_RESIZE 窗口缩放的 Window FLAG_FULLSCREEN 布局参数，从而兼顾「全屏无状态栏」与「画面避让键盘」。
  private void applyWindowFlagsForKeyboardMode() {
    try {
      if (device != null && device.useLocalKeyboard) {
        // 隐藏系统状态栏/导航栏但不设 LAYOUT_FULLSCREEN（后者会阻止 ADJUST_RESIZE 缩放内容区），
        // 同时清掉窗口 FLAG_FULLSCREEN，实现全屏沉浸隐藏状态栏 + 画面避让键盘兼得
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (android.os.Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(true);
        // 系统栏与窗口底统一纯黑，避免旋转过渡期间露出主题白色底
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK));
        getWindow().getDecorView().setBackgroundColor(android.graphics.Color.BLACK);
        getWindow().setStatusBarColor(android.graphics.Color.BLACK);
        getWindow().setNavigationBarColor(android.graphics.Color.BLACK);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
          getWindow().setStatusBarContrastEnforced(false);
          getWindow().setNavigationBarContrastEnforced(false);
        }
        getWindow().getDecorView().setSystemUiVisibility(
          View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
          | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
      } else {
        ViewTools.setFullScreen(this);
        // 非本机键盘模式：内容铺满整个屏幕（含状态栏/导航栏/刘海区域），系统栏过渡显隐时也不产生顶部留白
        if (android.os.Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  private void applyLocalKeyboardMode() {
    applyWindowFlagsForKeyboardMode();
    activityFullBinding.editText.setLocalKeyboardMode(device.useLocalKeyboard);
    if (!device.useLocalKeyboard) {
      activityFullBinding.editText.hideSoftKeyboard();
      activityFullBinding.editText.requestFocus();
      applyKeyboardAvoidance(0);
    }
  }

  private void switchKeyboardMode() {
    final boolean target = !device.useLocalKeyboard;
    // 写回该设备的默认配置（设备级持久化）
    try {
      Device dbDev = AppData.dbHelper.getByUUID(device.getOriginUuid());
      if (dbDev != null) {
        dbDev.useLocalKeyboard = target;
        AppData.dbHelper.update(dbDev);
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    hideMenu();
    if (target) {
      top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.maybePromptAdbKeyboardOnSwitch(device, this, false, clientController);
    }
    // 主屏镜像通过 IWindowManager 策略动态切换远端键盘显隐，无需重连视频流，切换即时生效且画面不断
    if (device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR) {
      device.useLocalKeyboard = target;
      applyLocalKeyboardMode();
      top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.applyMirrorForMode(device, target, clientController.getRemoteSdk(), clientController);
      if (controlPanel != null) controlPanel.updateKeyboardToggleState();
      Toast.makeText(this, target ? R.string.ui_kb_toast_local : R.string.ui_kb_toast_remote, Toast.LENGTH_SHORT).show();
      return;
    }
    // 非镜像（虚拟屏）的远端键盘显示策略在流启动参数中指定，改变策略时保留视图模式静默重连
    if (!clientController.getImePolicyUsed().equals(clientController.getTargetImePolicyForMode(target))) {
      Toast.makeText(this, target ? R.string.ui_kb_toast_local : R.string.ui_kb_toast_remote, Toast.LENGTH_SHORT).show();
      device.useLocalKeyboard = target;
      top.saymzx.easycontrol.app.client.Client.restartForKeyboardSwitch(device, clientController.viewMode);
      return;
    }
    device.useLocalKeyboard = target;
    applyLocalKeyboardMode();
    top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.applyMirrorForMode(device, target, clientController.getRemoteSdk(), clientController);
    if (controlPanel != null) controlPanel.updateKeyboardToggleState();
    Toast.makeText(this, target ? R.string.ui_kb_toast_local : R.string.ui_kb_toast_remote, Toast.LENGTH_SHORT).show();
  }

  @Override
  protected void onDestroy() {
    cancelPendingAutoKb();
    navDimmer.cancel();
    if (clientController != null) {
      clientController.setVideoSizeListener(null);
      clientController.detachFreezeHint((android.view.ViewGroup) activityFullBinding.getRoot());
    }
    super.onDestroy();
  }

  private boolean isLocalKbVisibleNow() {
    if (activityFullBinding == null) return false;
    try {
      int screenH = PublicTools.getScreenSize().heightPixels;
      int rootH = activityFullBinding.getRoot().getHeight();
      return screenH - rootH > PublicTools.dp2px(150f); // ADJUST_RESIZE 下键盘弹出会压缩根容器高度
    } catch (Exception e) {
      return false;
    }
  }

  // 本机键盘模式下：只有点画面后「被控真的聚焦了输入框并请求软键盘」才弹本地键盘，浏览设置/返回翻页不弹
  private final Runnable autoShowLocalKbTask = () -> {
    if (device == null || !device.useLocalKeyboard || activityFullBinding == null) return;
    if (activityFullBinding.barView.getVisibility() == View.VISIBLE || isLocalKbVisibleNow()) return;
    final Device dev = device;
    new Thread(() -> {
      final boolean wanted = top.saymzx.easycontrol.app.client.tools.KeyboardImeHelper.isRemoteImeRequested(dev);
      AppData.uiHandler.post(() -> {
        if (device != null && device.useLocalKeyboard && activityFullBinding != null
          && activityFullBinding.barView.getVisibility() != View.VISIBLE && !isLocalKbVisibleNow() && wanted) {
          activityFullBinding.editText.showSoftKeyboard();
        }
      });
    }).start();
  };

  private void cancelPendingAutoKb() {
    if (activityFullBinding != null) activityFullBinding.getRoot().removeCallbacks(autoShowLocalKbTask);
  }

  @Override
  public boolean dispatchTouchEvent(android.view.MotionEvent event) {
    // 菜单展开时点菜单与悬浮胶囊之外的空白处关闭菜单（事件照常透传给画面）
    if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN
        && activityFullBinding != null && activityFullBinding.barView != null
        && activityFullBinding.barView.getVisibility() == View.VISIBLE) {
      android.graphics.Rect br = new android.graphics.Rect();
      activityFullBinding.barView.getGlobalVisibleRect(br);
      android.graphics.Rect nr = new android.graphics.Rect();
      if (activityFullBinding.launcherNavBar != null) activityFullBinding.launcherNavBar.getGlobalVisibleRect(nr);
      int tx = Math.round(event.getRawX()), ty = Math.round(event.getRawY());
      if (!br.contains(tx, ty) && (nr.isEmpty() || !nr.contains(tx, ty))) hideMenu();
    }
    int act = event.getActionMasked();
    boolean scheduleKbCheck = false;
    if (act == android.view.MotionEvent.ACTION_DOWN) {
      top.saymzx.easycontrol.app.helper.ScreenOnManager.touch();
      fullTouchDownX = event.getRawX(); fullTouchDownY = event.getRawY();
      fullTouchDownTime = System.currentTimeMillis();
    } else if (act == android.view.MotionEvent.ACTION_UP && device != null && device.useLocalKeyboard && activityFullBinding != null) {
      float dx = event.getRawX() - fullTouchDownX, dy = event.getRawY() - fullTouchDownY;
      if (dx * dx + dy * dy < touchSlop * touchSlop && System.currentTimeMillis() - fullTouchDownTime < 600L
        && activityFullBinding.barView.getVisibility() != android.view.View.VISIBLE) {
        android.view.View tv = clientController.getTextureView();
        if (tv != null) {
          int[] loc = new int[2];
          tv.getLocationOnScreen(loc);
          float rx = event.getRawX(), ry = event.getRawY();
          if (rx >= loc[0] && rx <= loc[0] + tv.getWidth()
            && ry >= loc[1] && ry <= loc[1] + tv.getHeight()) {
            scheduleKbCheck = true;
          }
        }
      }
    }
    // 先让 ACTION_UP 完整派发给 SurfaceView，再延迟检查被控 IME 状态决定是否弹本机键盘
    boolean handled = super.dispatchTouchEvent(event);
    if (scheduleKbCheck && activityFullBinding != null) {
      cancelPendingAutoKb();
      activityFullBinding.getRoot().postDelayed(autoShowLocalKbTask, 380L);
    }
    return handled;
  }

  @Override
  protected void onResume() {
    super.onResume();
    refreshRemoteOrientationFromVideoSize();
    applyFollowRotationSetting(false);
    reapplyFullscreenAfterLayout();
    if (clientController != null) clientController.attachFreezeHint((android.view.ViewGroup) activityFullBinding.getRoot());
    if (clientController != null && device != null) {
      try {
        AppData.sensorManager.registerListener(this,
          AppData.sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), SensorManager.SENSOR_DELAY_NORMAL);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    try {
      top.saymzx.easycontrol.app.helper.ScreenOnManager.start(top.saymzx.easycontrol.app.helper.ScreenOnManager.MODE_FULL);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  @Override
  protected void onPause() {
    cancelPendingAutoKb();
    top.saymzx.easycontrol.app.helper.ScreenOnManager.release();
    AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
    AppData.sensorManager.unregisterListener(this);
    // APP 切后台 / 按 Home / 多任务切换均不再自动挂起为 Mini 或小窗：全屏会话与画面原地保留，
    // 与桌面投屏一致，只有用户手动点菜单「最小化 / 切换小窗」才改变窗口形态。
    if (isChangingConfigurations()) activityFullBinding.textureViewLayout.removeView(clientController.getTextureView());
    super.onPause();
  }

  @Override
  public void onWindowFocusChanged(boolean hasFocus) {
    super.onWindowFocusChanged(hasFocus);
    if (hasFocus) reapplyFullscreenAfterLayout();
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    int localOrient = newConfig != null ? newConfig.orientation : getResources().getConfiguration().orientation;
    if (localOrient != lastLocalOrientation) {
      lastLocalOrientation = localOrient;
      // 开启跟随系统旋转时，本机自动旋转后同步通知被控端切到相同横竖方向
      if (device != null && device.followSystemRotation && clientController != null
        && (localOrient == Configuration.ORIENTATION_LANDSCAPE || localOrient == Configuration.ORIENTATION_PORTRAIT)) {
        clientController.rotateRemoteToOrientation(localOrient == Configuration.ORIENTATION_LANDSCAPE);
      }
    }
    // 旋转时菜单弹框不跟随重排，直接关闭，避免弹出框在屏幕中乱跑/超出屏幕
    if (activityFullBinding != null && activityFullBinding.barView.getVisibility() == View.VISIBLE) {
      hideMenu();
    }
    // 加 configChanges 后旋转不再销毁 Activity/SurfaceView：Surface 与解码器保持复用，仅调整布局方向与显示尺寸
    applyWindowFlagsForKeyboardMode();
    reapplyFullscreenAfterLayout();
    applyNavBarOrientation();
    // 旋转后立即及布局完成后多次钳制悬浮按钮与悬浮导航条，防止旧方向的平移/边距落在新宽高之外导致看不见
    clampMoreButtonToScreen();
    clampFnavToScreen();
    activityFullBinding.getRoot().post(this::clampMoreButtonToScreen);
    activityFullBinding.getRoot().post(this::clampFnavToScreen);
    activityFullBinding.getRoot().postDelayed(this::clampMoreButtonToScreen, 150L);
    activityFullBinding.getRoot().postDelayed(this::clampFnavToScreen, 150L);
    activityFullBinding.getRoot().postDelayed(this::clampFnavToScreen, 350L);
    // 横竖屏切换后重建控制面板，确保横屏紧凑三段抽屉与竖屏完整面板形态正确
    buildControlPanel();
    if (controlPanel != null) controlPanel.setNavBarState(true, menuContext);
    if (activityFullBinding != null) {
      activityFullBinding.textureViewLayout.post(this::updateMaxSize);
    }
  }

  @Override
  public void onMultiWindowModeChanged(boolean isInMultiWindowMode, Configuration newConfig) {
    reapplyFullscreenAfterLayout();
    applyNavBarOrientation();
    clampFnavToScreen();
    activityFullBinding.getRoot().post(this::clampFnavToScreen);
    activityFullBinding.textureViewLayout.post(this::updateMaxSize);
    super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig);
  }

  @Override
  public void onBackPressed() {
    if (activityFullBinding != null && activityFullBinding.barView.getVisibility() == View.VISIBLE) {
      hideMenu();
    }
  }

  private void updateMaxSize() {
    int width = activityFullBinding.textureViewLayout.getMeasuredWidth();
    int height = activityFullBinding.textureViewLayout.getMeasuredHeight();
    ByteBuffer byteBuffer = ByteBuffer.allocate(8);
    byteBuffer.putInt(width);
    byteBuffer.putInt(height);
    byteBuffer.flip();
    clientController.handleAction("updateMaxSize", byteBuffer, 0);
    // 自定义分辨率/PPI 只对扩展屏/单应用生效，镜像投屏忽略该配置，因此镜像仍可自适应分辨率
    boolean customResolutionApplies = device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR
      && device.customResolutionOnConnect;
    if (!customResolutionApplies && device.changeResolutionOnRunning) clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent((float) width / height), 0);
    // 拖拽自适应：全屏时虚拟屏分辨率保持与控制端全屏（本机真实分辨率）一致
    if (device.dragResize && device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR) {
      android.util.DisplayMetrics metrics = top.saymzx.easycontrol.app.helper.PublicTools.getScreenSize();
      int rw = metrics.widthPixels, rh = metrics.heightPixels;
      if (rw != lastFullResizeW || rh != lastFullResizeH) {
        lastFullResizeW = rw;
        lastFullResizeH = rh;
        clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent(rw, rh), 0);
      }
    }
  }

  public void hide() {
    if (device == null || clientController == null) return;
    try {
      isClose = true;
      if (perfHud != null) {
        clientController.unregisterPerfHud(perfHud);
        perfHud.detach();
        perfHud = null;
      }
      activityFullBinding.textureViewLayout.removeView(clientController.getTextureView());
      finish();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  // 构建分组悬浮控制卡片（仅绑定动作，不影响解码/网络/SurfaceView 管线）
  private void buildControlPanel() {
    controlPanel = new CastControlPanel(menuContext, device, true, new CastControlPanel.Listener() {
      @Override public void onMini() {
        hideMenu();
        clientController.handleAction("changeToMini", null, 0);
      }

      @Override public void onWindowSwitch() {
        hideMenu();
        clientController.handleAction("changeToSmall", null, 0);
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
        // 与桌面投屏一致：菜单里的隐藏导航不影响悬浮胶囊本身，保持常驻可见
        if (controlPanel != null) controlPanel.setNavBarState(true, menuContext);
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
        clientController.handleAction("buttonBack", null, 0);
        hideMenu();
      }

      @Override public void onNavHome() {
        clientController.handleAction("buttonHome", null, 0);
        hideMenu();
      }

      @Override public void onNavRecents() {
        clientController.handleAction("buttonSwitch", null, 0);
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
    controlPanel.setNavGroupVisible(false); // 悬浮胶囊已含导航键，菜单隐藏「导航与应用」整行
    controlPanel.applyFrostedGlassBackground();
    controlPanel.setLightState(light, menuContext);
    controlPanel.setStatsController(clientController);
    controlPanel.setOnThemeChangeListener(() -> {
      // 换肤时面板若正在展示（或后续常驻），原地重建为新主题，不重启 FullActivity / 投屏会话
      boolean wasOpen = activityFullBinding.barView.getVisibility() == View.VISIBLE;
      buildControlPanel();
      if (wasOpen) {
        View anchor = activityFullBinding.navMenu;
        showMenuBeside(anchor);
      }
    });
    UiTheme.disableShadowOutline(activityFullBinding.barView);
    activityFullBinding.barView.removeAllViews();
    activityFullBinding.barView.addView(controlPanel.getRootView());
  }

  // 单一 XML 同时支持竖屏底部导航栏与横屏左侧竖向导航栏，避免维护两份布局漏 ID
  private void applyNavBarOrientation() {
    if (activityFullBinding == null) return;
    // 底栏已改为悬浮胶囊叠在画面上：内容容器铺满整个全屏，不再给底部/侧边停靠栏让位
    LinearLayout body = activityFullBinding.bodyLayout;
    body.setOrientation(LinearLayout.VERTICAL);
    activityFullBinding.textureViewLayout.setLayoutParams(new LinearLayout.LayoutParams(
      LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    refreshFloatingMoreVisibility();
  }

  // 设置导航栏与悬浮入口监听（菜单按钮统一在 buildControlPanel 中绑定）
  private void setButtonListener() {
    setupFloatingNavBar();
  }

  private void setupFloatingNavBar() {
    if (activityFullBinding == null) return;
    // 与桌面投屏完全一致的胶囊外观、按钮涟漪、恢复手柄样式与透明度计时
    activityFullBinding.navMenu.setContentDescription(getString(R.string.ui_launcher_menu));
    activityFullBinding.navQuickSwitch.setContentDescription(getString(R.string.ui_panel_quick_switch));
    activityFullBinding.navHide.setContentDescription(getString(R.string.ui_launcher_collapse_nav));
    activityFullBinding.navEdgeHandle.setContentDescription(getString(R.string.ui_launcher_restore_nav));
    activityFullBinding.navBack.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    activityFullBinding.navHome.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    activityFullBinding.navRecents.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    activityFullBinding.navMenu.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    activityFullBinding.navQuickSwitch.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    activityFullBinding.navHide.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
    if (fnavGlass == null) fnavGlass = new top.saymzx.easycontrol.app.ui.FrostedGlassDrawable(this, UiTheme.dp(this, 24f));
    for (int id : new int[]{R.id.nav_hide, R.id.nav_back, R.id.nav_home, R.id.nav_recents, R.id.nav_menu, R.id.nav_quick_switch}) { android.view.View v = activityFullBinding.getRoot().findViewById(id); if (v instanceof android.widget.ImageView) ((android.widget.ImageView) v).setImageTintList(android.content.res.ColorStateList.valueOf(UiTheme.text(this))); }
    fnavGlass.setCornerRadius(UiTheme.dp(this, 14f)); // 匹配压扁后的 44dp 胶囊高度，收紧两侧弧度
    activityFullBinding.launcherNavBar.setBackground(fnavGlass);
    activityFullBinding.launcherNavBar.setElevation(UiTheme.dp(this, 12f));
    activityFullBinding.launcherNavBar.setClipToOutline(true);
    top.saymzx.easycontrol.app.ui.FrostedGlassDrawable.applyLegacyShadowFix(activityFullBinding.launcherNavBar);
    top.saymzx.easycontrol.app.ui.NavEdgeHandleStyle.apply(this, activityFullBinding.navEdgeHandle);
    activityFullBinding.navEdgeHandle.setOnClickListener(v -> restoreFnavFromEdge());
    activityFullBinding.navEdgeHandle.setOnTouchListener(this::onFnavEdgeHandleTouch);
    // 功能与桌面投屏一致：吸附、返回、主页、多任务、菜单（菜单复用当前镜像面板弹出逻辑）
    activityFullBinding.navHide.setOnClickListener(v -> { touchFnav(); collapseFnavToEdge(); });
    activityFullBinding.navBack.setOnClickListener(v -> { touchFnav(); if (clientController != null) clientController.handleAction("buttonBack", null, 0); });
    activityFullBinding.navHome.setOnClickListener(v -> { touchFnav(); if (clientController != null) clientController.handleAction("buttonHome", null, 0); });
    activityFullBinding.navRecents.setOnClickListener(v -> { touchFnav(); if (clientController != null) clientController.handleAction("buttonSwitch", null, 0); });
    activityFullBinding.navMenu.setOnClickListener(v -> { touchFnav(); toggleMenu(v); });
    // 长按三点直接旋转导航栏（无需打开菜单），轻点仍打开菜单
    activityFullBinding.navMenu.setOnLongClickListener(v -> {
      touchFnav();
      v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
      hideMenu();
      rotateFnavStepAndNotify(true);
      return true;
    });
    // 单应用模式已移除：全屏胶囊不再有快速切换按钮，主页/多任务键恒显示
    activityFullBinding.navHome.setVisibility(View.VISIBLE);
    activityFullBinding.navRecents.setVisibility(View.VISIBLE);
    activityFullBinding.navQuickSwitch.setVisibility(View.GONE);
    activityFullBinding.launcherNavBar.setVisibility(View.VISIBLE);
    activityFullBinding.navEdgeHandle.setVisibility(View.GONE);
    activityFullBinding.launcherNavBar.setAlpha(1f);
    if (fnavGlass != null) fnavGlass.setGlassAlpha(FNAV_ALPHA_ACTIVE);
    activityFullBinding.launcherNavBar.setTranslationX(0f);
    activityFullBinding.launcherNavBar.setTranslationY(0f);

    fnavTouchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
    View.OnTouchListener barDrag = this::onFnavBarDragTouch;
    activityFullBinding.launcherNavBar.setOnTouchListener(barDrag);
    activityFullBinding.navMenu.setOnTouchListener(barDrag);
    activityFullBinding.navBack.setOnTouchListener(barDrag);
    activityFullBinding.navHome.setOnTouchListener(barDrag);
    activityFullBinding.navRecents.setOnTouchListener(barDrag);
    activityFullBinding.navHide.setOnTouchListener(barDrag);
    activityFullBinding.navQuickSwitch.setOnTouchListener(barDrag);
    scheduleFnavIdleDim();
    refreshFloatingMoreVisibility();
  }

  private boolean canFnavIdleDim() {
    if (activityFullBinding == null || isFinishing() || isDestroyed()) return false;
    return activityFullBinding.barView == null || activityFullBinding.barView.getVisibility() != View.VISIBLE;
  }

  private void scheduleFnavIdleDim() {
    if (activityFullBinding == null) return;
    navDimmer.schedule(activityFullBinding.launcherNavBar, activityFullBinding.navEdgeHandle, null, fnavGlass, this::canFnavIdleDim);
  }

  private void touchFnav() {
    if (activityFullBinding == null) return;
    navDimmer.touch(activityFullBinding.launcherNavBar, activityFullBinding.navEdgeHandle, null, fnavGlass, this::canFnavIdleDim);
  }

  private boolean onFnavBarDragTouch(View v, MotionEvent e) {
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        touchFnav();
        fnavDragging = false;
        fnavDownX = e.getRawX();
        fnavDownY = e.getRawY();
        fnavStartTx = activityFullBinding.launcherNavBar.getTranslationX();
        fnavStartTy = activityFullBinding.launcherNavBar.getTranslationY();
        return false; // 不消费 DOWN，短按仍触发按钮 click
      case MotionEvent.ACTION_MOVE: {
        float dx = e.getRawX() - fnavDownX, dy = e.getRawY() - fnavDownY;
        if (!fnavDragging && (Math.abs(dx) > fnavTouchSlop || Math.abs(dy) > fnavTouchSlop)) {
          fnavDragging = true;
          v.setPressed(false);
          if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (fnavDragging) {
          scheduleFnavIdleDim();
          applyClampedFnavTranslation(fnavStartTx + dx, fnavStartTy + dy);
          return true;
        }
        return false;
      }
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        if (fnavDragging) { fnavDragging = false; return true; }
        return false;
    }
    return false;
  }

  private void rotateFnavStepAndNotify(boolean toast) {
    fnavRotationStep = (fnavRotationStep + 1) % 4;
    applyFnavRotation();
    if (toast) {
      int res = fnavRotationStep == 0 ? R.string.ui_nav_pos_bottom : fnavRotationStep == 1 ? R.string.ui_nav_pos_right
        : fnavRotationStep == 2 ? R.string.ui_nav_pos_top : R.string.ui_nav_pos_left;
      android.widget.Toast.makeText(this, getString(R.string.ui_nav_bar_title) + ": " + getString(res), android.widget.Toast.LENGTH_SHORT).show();
    }
  }

  /** 顺时针旋转悬浮导航胶囊：横/竖排布局、按钮顺序与停靠位置随档位变化，内部图标自身角度完全不动。 */
  private void applyFnavRotation() {
    if (activityFullBinding == null || activityFullBinding.launcherNavBar == null) return;
    final android.widget.LinearLayout bar = activityFullBinding.launcherNavBar;
    final int step = fnavRotationStep;
    final boolean vertical = (step % 2) != 0;

    bar.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
    bar.setGravity(vertical ? android.view.Gravity.CENTER_HORIZONTAL : android.view.Gravity.CENTER_VERTICAL);
    int padLong = UiTheme.dp(this, 7f), padShort = UiTheme.dp(this, 3f);
    bar.setPadding(vertical ? padShort : padLong, vertical ? padLong : padShort,
      vertical ? padShort : padLong, vertical ? padLong : padShort);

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
      ? new View[]{activityFullBinding.navMenu, activityFullBinding.navRecents, activityFullBinding.navHome, activityFullBinding.navBack, activityFullBinding.navHide}
      : new View[]{activityFullBinding.navHide, activityFullBinding.navBack, activityFullBinding.navHome, activityFullBinding.navRecents, activityFullBinding.navMenu};
    bar.removeAllViews();
    for (View v : ordered) bar.addView(v);
    bar.addView(activityFullBinding.navQuickSwitch); // 恒隐藏的快速切换视图保留在父容器内

    android.widget.FrameLayout.LayoutParams lp =
      new android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
    int margin = UiTheme.dp(this, 14f);
    if (step == 0) {
      lp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
      lp.bottomMargin = margin;
    } else if (step == 1) {
      lp.gravity = android.view.Gravity.RIGHT | android.view.Gravity.CENTER_VERTICAL;
      lp.rightMargin = margin;
    } else if (step == 2) {
      lp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
      lp.topMargin = margin;
    } else {
      lp.gravity = android.view.Gravity.LEFT | android.view.Gravity.CENTER_VERTICAL;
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
    if (fnavGlass != null) fnavGlass.setGlassAlpha(FNAV_ALPHA_ACTIVE);
    bar.post(this::clampFnavToScreen);
    scheduleFnavIdleDim();
  }

  private void applyClampedFnavTranslation(float tx, float ty) {
    View bar = activityFullBinding.launcherNavBar;
    View root = (View) activityFullBinding.getRoot();
    if (root.getWidth() <= 0 || root.getHeight() <= 0) { bar.setTranslationX(tx); bar.setTranslationY(ty); return; }
    int margin = UiTheme.dp(this, 6f);
    float minTx = margin - bar.getLeft(), maxTx = root.getWidth() - margin - bar.getRight();
    float minTy = margin - bar.getTop(), maxTy = root.getHeight() - margin - bar.getBottom();
    bar.setTranslationX(Math.max(minTx, Math.min(maxTx, tx)));
    bar.setTranslationY(Math.max(minTy, Math.min(maxTy, ty)));
  }

  /** 旋转/窗口尺寸变化后把悬浮导航条（或已收起的边缘手柄）强制限制在屏幕内，避免跑到窗口外。 */
  private void clampFnavToScreen() {
    if (activityFullBinding == null) return;
    View root = activityFullBinding.getRoot();
    int rootW = root.getWidth(), rootH = root.getHeight();
    if (rootW <= 0 || rootH <= 0) return;
    android.widget.LinearLayout bar = activityFullBinding.launcherNavBar;
    android.widget.ImageView handle = activityFullBinding.navEdgeHandle;
    if (bar != null && bar.getVisibility() == View.VISIBLE && !fnavCollapseAnimating
      && bar.getWidth() > 0 && bar.getHeight() > 0) {
      applyClampedFnavTranslation(bar.getTranslationX(), bar.getTranslationY());
    }
    if (handle != null && handle.getVisibility() == View.VISIBLE) {
      android.view.ViewGroup.LayoutParams raw = handle.getLayoutParams();
      if (raw instanceof android.widget.FrameLayout.LayoutParams) {
        android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) raw;
        int hw = lp.width > 0 ? lp.width : UiTheme.dp(this, 16f);
        int hh = lp.height > 0 ? lp.height : UiTheme.dp(this, 41f);
        int edge = UiTheme.dp(this, 2f);
        int minTop = UiTheme.dp(this, 16f);
        int maxTop = Math.max(minTop, rootH - hh - minTop);
        boolean dockLeft = handle.getRotation() == 0f;
        int left = dockLeft ? edge : Math.max(edge, rootW - hw - edge);
        int top = Math.max(minTop, Math.min(maxTop, lp.topMargin));
        if (lp.leftMargin != left || lp.topMargin != top) {
          lp.leftMargin = left;
          lp.topMargin = top;
          handle.setLayoutParams(lp);
        }
      }
    }
  }

  private boolean fnavCollapseAnimating = false;
  private float fnavSavedTx = 0f, fnavSavedTy = 0f;

  // 方向规则：只有离右边距离 < 离左边距离才吸到右边，居中或偏左一律优先吸到左边
  private void collapseFnavToEdge() {
    if (activityFullBinding == null || fnavCollapseAnimating) return;
    hideMenu();
    if (activityFullBinding.navEdgeHandle.getVisibility() == View.VISIBLE) return;
    int rootW = activityFullBinding.getRoot().getWidth(), rootH = activityFullBinding.getRoot().getHeight();
    if (rootW <= 0 || rootH <= 0) return;

    final android.widget.LinearLayout bar = activityFullBinding.launcherNavBar;
    final android.widget.ImageView handle = activityFullBinding.navEdgeHandle;
    bar.animate().cancel();
    handle.animate().cancel();

    final float savedTx = bar.getTranslationX(), savedTy = bar.getTranslationY();
    fnavSavedTx = savedTx; fnavSavedTy = savedTy;
    final float cx = bar.getLeft() + bar.getWidth() / 2f + savedTx;
    final float cy = bar.getTop() + bar.getHeight() / 2f + savedTy;
    float distLeft = cx, distRight = rootW - cx;
    boolean dockLeft = !(distRight < distLeft);

    int hw = UiTheme.dp(this, 16f), hh = UiTheme.dp(this, 41f);
    android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(hw, hh, android.view.Gravity.TOP | android.view.Gravity.START);
    lp.leftMargin = dockLeft ? UiTheme.dp(this, 2f) : Math.max(0, rootW - hw - UiTheme.dp(this, 2f));
    lp.topMargin = Math.max(UiTheme.dp(this, 16f), Math.min(rootH - hh - UiTheme.dp(this, 16f), (int) (cy - hh / 2f)));
    handle.setLayoutParams(lp);
    handle.setRotation(dockLeft ? 0f : 180f);

    float hCx = lp.leftMargin + hw / 2f, hCy = lp.topMargin + hh / 2f;
    float targetTx = hCx - (bar.getLeft() + bar.getWidth() / 2f);
    float targetTy = hCy - (bar.getTop() + bar.getHeight() / 2f);

    navDimmer.cancel();
    fnavCollapseAnimating = true;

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
        fnavCollapseAnimating = false;
        if (activityFullBinding == null) return;
        bar.setVisibility(View.GONE);
        bar.setTranslationX(fnavSavedTx);
        bar.setTranslationY(fnavSavedTy);
        bar.setScaleX(1f);
        bar.setScaleY(1f);
        bar.setAlpha(1f);
        if (fnavGlass != null) fnavGlass.setGlassAlpha(FNAV_ALPHA_ACTIVE);
        handle.setAlpha(1f);
        scheduleFnavIdleDim();
      }).start();
  }

  private boolean fnavHandleDragging = false;
  private float fnavHandleDownRawY = 0f, fnavHandleStartTop = 0f;

  // 镜像全屏吸附态边缘手柄：按住可沿屏幕左/右边缘上下拖动（始终贴边），轻点则展开还原胶囊
  private boolean onFnavEdgeHandleTouch(View v, MotionEvent e) {
    if (activityFullBinding == null) return false;
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        touchFnav();
        fnavHandleDragging = false;
        fnavHandleDownRawY = e.getRawY();
        fnavHandleStartTop = ((android.widget.FrameLayout.LayoutParams) v.getLayoutParams()).topMargin;
        return false;
      case MotionEvent.ACTION_MOVE: {
        float dy = e.getRawY() - fnavHandleDownRawY;
        int slop = fnavTouchSlop > 0 ? fnavTouchSlop : UiTheme.dp(this, 8f);
        if (!fnavHandleDragging && Math.abs(dy) > slop) {
          fnavHandleDragging = true;
          v.setPressed(false);
          if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (fnavHandleDragging) {
          touchFnav();
          android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) v.getLayoutParams();
          View root = (View) activityFullBinding.getRoot();
          int rootH = root.getHeight() > 0 ? root.getHeight() : getResources().getDisplayMetrics().heightPixels;
          int minM = UiTheme.dp(this, 16f);
          int maxTop = Math.max(minM, rootH - lp.height - minM);
          lp.topMargin = Math.max(minM, Math.min(maxTop, Math.round(fnavHandleStartTop + dy)));
          v.setLayoutParams(lp);
          return true;
        }
        return false;
      }
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        if (fnavHandleDragging) {
          fnavHandleDragging = false;
          touchFnav();
          return true; // 拖动结束不触发点击展开
        }
        return false;
    }
    return false;
  }

  private void restoreFnavFromEdge() {
    if (activityFullBinding == null) return;
    final android.widget.LinearLayout bar = activityFullBinding.launcherNavBar;
    final android.widget.ImageView handle = activityFullBinding.navEdgeHandle;
    if (bar.getVisibility() == View.VISIBLE && handle.getVisibility() != View.VISIBLE) return;

    fnavCollapseAnimating = false;
    bar.animate().cancel();
    handle.animate().cancel();

    android.widget.FrameLayout.LayoutParams hlp = (android.widget.FrameLayout.LayoutParams) handle.getLayoutParams();
    float hw = UiTheme.dp(this, 16f), hh = UiTheme.dp(this, 41f);
    float hCx = hlp.leftMargin + hw / 2f, hCy = hlp.topMargin + hh / 2f;

    handle.animate().alpha(0f).scaleX(0.65f).scaleY(0.65f).setDuration(150L)
      .withEndAction(() -> { handle.setVisibility(View.GONE); handle.setScaleX(1f); handle.setScaleY(1f); }).start();

    applyClampedFnavTranslation(fnavSavedTx, fnavSavedTy);
    float targetTx = bar.getTranslationX(), targetTy = bar.getTranslationY();
    float startTx = hCx - (bar.getLeft() + bar.getWidth() / 2f);
    float startTy = hCy - (bar.getTop() + bar.getHeight() / 2f);
    applyClampedFnavTranslation(startTx, startTy);
    float sx0 = bar.getTranslationX(), sy0 = bar.getTranslationY();

    bar.setVisibility(View.VISIBLE);
    bar.setAlpha(0f);
    bar.setScaleX(0.78f);
    bar.setScaleY(0.78f);
    bar.setTranslationX(sx0);
    bar.setTranslationY(sy0);
    if (fnavGlass != null) fnavGlass.setGlassAlpha(FNAV_ALPHA_ACTIVE);
    bar.animate().translationX(targetTx).translationY(targetTy).alpha(1f).scaleX(1f).scaleY(1f)
      .setDuration(280L).setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start();
    // 若收起期间发生过旋转，还原时的旧坐标/平移可能落在新屏幕外，布局完成后强制拉回屏幕内
    bar.post(this::clampFnavToScreen);
    bar.postDelayed(this::clampFnavToScreen, 300L);
    scheduleFnavIdleDim();
  }

  // 快速切换应用：与设备投屏页 APP 列表同一套展示逻辑（收藏 / 最近运行 / 所有应用 + 关键词筛选）
  private void showSwitchAppDialog() {
    QuickSwitchAppDialog.show(this, device, false, (pkg, name) -> {
      Client.switchApp(device.uuid, pkg); // 切换当前实例，用实例 uuid
      top.saymzx.easycontrol.app.helper.AppStore.addRecent(device.getOriginUuid(), pkg, name);
    });
  }

  // 导航栏显隐：悬浮按钮与导航条互斥——导航条显示时隐藏悬浮按钮，隐藏导航条时才出现
  private void setNavBarHide(boolean isShow) {
    navBarShown = true;
    clientController.setNavBarShown(true);
    activityFullBinding.launcherNavBar.setVisibility(View.VISIBLE);
    if (controlPanel != null) controlPanel.setNavBarState(true, menuContext);
    activityFullBinding.textureViewLayout.post(this::updateMaxSize);
    refreshFloatingMoreVisibility();
    touchFnav();
  }

  private int lastOrientation = -1;

  @Override
  public void onSensorChanged(SensorEvent sensorEvent) {
    if (device == null || !device.followSystemRotation) return;
    if (Sensor.TYPE_ACCELEROMETER != sensorEvent.sensor.getType()) return;
    float[] values = sensorEvent.values;
    float x = values[0];
    float y = values[1];
    int newOrientation = lastOrientation;

    if (x > -3 && x < 3 && y >= 4.5) newOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
    else if (y > -3 && y < 3 && x >= 4.5) newOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
    else if (y > -3 && y < 3 && x <= -4.5) newOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
    else if (x > -3 && x < 3 && y <= -4.5) newOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;

    if (lastOrientation != newOrientation) {
      lastOrientation = newOrientation;
      setRequestedOrientation(newOrientation);
    }
  }

  @Override
  public void onAccuracyChanged(Sensor sensor, int i) {

  }

  // 跟随系统旋转：关闭时锁定方向并忽略本机重力感应，但目标设备主动旋转时仍跟随目标画面方向；
  // 开启时恢复由本机重力感应/系统方向驱动旋转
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
    if (device != null && !device.followSystemRotation && activityFullBinding != null
      && !isFinishing() && !isDestroyed()) {
      // 镜像全屏锁定旋转时，目标设备主动横竖屏切换，当前设备跟随切到相同方向，避免画面在竖屏里被拉伸/挤压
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
      lastOrientation = -1;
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
    persistFollowSystemRotation(target);
    applyFollowRotationSetting(true);
    if (controlPanel != null) controlPanel.setFollowRotationState(target, menuContext);
    Toast.makeText(this, target ? R.string.toast_follow_rotation_on : R.string.toast_follow_rotation_off,
      Toast.LENGTH_SHORT).show();
  }

  // 设置键盘监听
  private void setKeyEvent() {
    activityFullBinding.editText.setRemoteInputListener(new RemoteInputEditText.RemoteInputListener() {
      @Override public void onCommitText(String text) {
        clientController.sendLocalInputText(text);
      }
      @Override public void onKeyAction(int keyCode) {
        clientController.sendLocalInputKey(keyCode, 0);
      }
    });
    activityFullBinding.editText.setLocalKeyboardMode(device.useLocalKeyboard);
    activityFullBinding.editText.setOnKeyListener((v, keyCode, event) -> {
      if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) return false;
      if (event.getAction() == KeyEvent.ACTION_DOWN && activityFullBinding.editText.handleSpecialKey(keyCode)) {
        clientController.handleAction("writeByteBuffer", ControlPacket.createKeyEvent(keyCode, event.getMetaState()), 0);
        return true;
      }
      return false;
    });
  }
}