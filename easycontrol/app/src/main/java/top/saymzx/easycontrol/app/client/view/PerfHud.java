package top.saymzx.easycontrol.app.client.view;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 投屏性能信息 HUD（重设计）：
 * - 深色半透明磨砂圆角卡片 + 1px 细亮描边，不遮挡看不清、也不生硬笨重。
 * - 竖列：顶部极简 PERF 小标识，下方「标签(浅灰蓝) + 数值(白色等宽)」对齐行，FPS 用亮蓝强调；等宽数字刷新不抖动。
 * - 横条：胶囊条内每个指标「标签 + 数值」紧凑排列，指标之间用竖向细分隔线隔开。
 * - 保留全部原有设置（开关、竖列/横条、显示标题、勾选指标）与拖动位置记忆、小窗 mask 裁剪、钳制逻辑。
 * - panelView 自身不设 elevation，保证 windowMode 下不被绕过父容器裁剪。
 */
public class PerfHud {
  private static final int COLOR_CARD_BG = 0xB81B1E26;      // ~72% 深石板色（更通透不挡画面，同时保证白字可读）
  private static final int COLOR_CARD_STROKE = 0x26FFFFFF;  // 细亮描边
  private static final int COLOR_LABEL = 0xFFA6B3C4;        // 浅灰蓝标签
  private static final int COLOR_VALUE = 0xFFF8FAFC;        // 近白数值
  private static final int COLOR_ACCENT = 0xFF60A5FA;       // FPS 亮蓝
  private static final int COLOR_HINT = 0xFF8E9AAF;         // 小标识灰

  private final Context context;
  private final LinearLayout panelView;
  private final LinearLayout headerView;
  private final LinearLayout metricsBox;
  private final List<LinearLayout> rows = new ArrayList<>();
  private final FrameLayout mask; // 窗口模式下的裁剪容器，尺寸=窗口大小
  private ViewGroup parent;
  private View sizeRef; // 窗口尺寸参照（小窗 body）
  private boolean attached = false;
  private boolean windowMode = false;
  private int windowW = 0, windowH = 0;
  private int maskX = 0, maskY = 0;
  private boolean lastEnabled;
  private boolean lastVertical;
  private boolean lastShowTitle;
  private int offsetXV, offsetYV, offsetXH, offsetYH;
  private int offsetX, offsetY;
  private int contentWidth = 0;
  private float dragStartX, dragStartY;
  private int dragBaseX, dragBaseY;
  private boolean inDrag = false;
  private boolean anchorTopRightMode = false;
  private int anchorTopPx = 0, anchorRightMarginPx = 0;
  private final int baseMargin;

  public PerfHud(Context context) {
    this.context = context;
    baseMargin = PublicTools.dp2px(8f);

    panelView = new LinearLayout(context);
    panelView.setOrientation(LinearLayout.VERTICAL);
    panelView.setFocusable(false);
    panelView.setClickable(true);

    // 顶部小标识：小绿点 + PERF 字样
    headerView = new LinearLayout(context);
    headerView.setOrientation(LinearLayout.HORIZONTAL);
    headerView.setGravity(Gravity.CENTER_VERTICAL);
    View dot = new View(context);
    GradientDrawable dotBg = new GradientDrawable();
    dotBg.setShape(GradientDrawable.OVAL);
    dotBg.setColor(0xFF34D399);
    dotBg.setSize(dp(6f), dp(6f));
    dot.setBackground(dotBg);
    LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(6f), dp(6f));
    headerView.addView(dot, dotLp);
    TextView tag = new TextView(context);
    tag.setText("PERF");
    tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
    tag.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    tag.setLetterSpacing(0.12f);
    tag.setTextColor(COLOR_HINT);
    LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    tagLp.setMarginStart(dp(6f));
    headerView.addView(tag, tagLp);
    panelView.addView(headerView);

    metricsBox = new LinearLayout(context);
    metricsBox.setOrientation(LinearLayout.VERTICAL);
    panelView.addView(metricsBox);

    mask = new FrameLayout(context);
    mask.setClipChildren(true);
    mask.setClipToPadding(true);
    // mask 需盖在小窗 body(elevation=4dp) 之上，否则 HUD 被画面挡住；panelView 自身不加 elevation 保证被 mask 裁剪
    mask.setElevation(PublicTools.dp2px(15f)); // 高于小窗列表(4dp)与悬浮胶囊(14dp)，低于菜单弹层(16dp)
    offsetXV = AppData.setting.getPerfHudX();
    offsetYV = AppData.setting.getPerfHudY();
    offsetXH = AppData.setting.getPerfHudHorizontalX();
    offsetYH = AppData.setting.getPerfHudHorizontalY();
    lastEnabled = AppData.setting.getPerfHudEnabled();
    lastVertical = AppData.setting.getPerfHudVertical();
    lastShowTitle = AppData.setting.getPerfHudShowTitle();
    loadOffset();
    applyStyle();
    setDragListener();
  }

  private int dp(float v) {
    return UiTheme.dp(context, v);
  }

  private void loadOffset() {
    if (lastVertical) {
      offsetX = offsetXV;
      offsetY = offsetYV;
    } else {
      offsetX = offsetXH;
      offsetY = offsetYH;
    }
  }

  private void saveOffset() {
    if (lastVertical) {
      offsetXV = offsetX;
      offsetYV = offsetY;
      AppData.setting.setPerfHudX(offsetX);
      AppData.setting.setPerfHudY(offsetY);
    } else {
      offsetXH = offsetX;
      offsetYH = offsetY;
      AppData.setting.setPerfHudHorizontalX(offsetX);
      AppData.setting.setPerfHudHorizontalY(offsetY);
    }
  }

  private void applyStyle() {
    int targetOrientation = lastVertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL;
    if (metricsBox.getOrientation() != targetOrientation) {
      metricsBox.setOrientation(targetOrientation);
      metricsBox.removeAllViews();
      rows.clear();
    }
    if (lastVertical) {
      panelView.setBackground(UiTheme.roundStroke(COLOR_CARD_BG, dp(14f), COLOR_CARD_STROKE, UiTheme.strokePx(context, 1f)));
      panelView.setGravity(Gravity.START | Gravity.TOP);
      panelView.setPadding(dp(12f), dp(9f), dp(12f), dp(10f));
      // 「显示标题」关闭时连顶部 PERF 小标识这一行也一并隐藏（不占空间）
      headerView.setVisibility(lastShowTitle ? View.VISIBLE : View.GONE);
      LinearLayout.LayoutParams hLp = (LinearLayout.LayoutParams) headerView.getLayoutParams();
      hLp.bottomMargin = dp(5f);
      headerView.setLayoutParams(hLp);
      LinearLayout.LayoutParams mLp = (LinearLayout.LayoutParams) metricsBox.getLayoutParams();
      mLp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
      metricsBox.setLayoutParams(mLp);
    } else {
      panelView.setBackground(UiTheme.roundStroke(COLOR_CARD_BG, dp(20f), COLOR_CARD_STROKE, UiTheme.strokePx(context, 1f)));
      panelView.setGravity(Gravity.CENTER_VERTICAL);
      panelView.setPadding(dp(12f), dp(7f), dp(12f), dp(7f));
      headerView.setVisibility(View.GONE);
    }
    measureContentWidth();
    panelView.requestLayout();
  }

  private LinearLayout buildVerticalRow() {
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.topMargin = dp(1.5f);
    row.setLayoutParams(lp);

    TextView label = makeLabel();
    LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(dp(62f), ViewGroup.LayoutParams.WRAP_CONTENT);
    label.setLayoutParams(labelLp);
    row.addView(label);

    TextView value = makeValue();
    row.addView(value);
    return row;
  }

  private LinearLayout buildHorizontalRow() {
    LinearLayout wrapper = new LinearLayout(context);
    wrapper.setOrientation(LinearLayout.HORIZONTAL);
    wrapper.setGravity(Gravity.CENTER_VERTICAL);

    View sep = new View(context);
    sep.setBackgroundColor(0x2EFFFFFF);
    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(UiTheme.strokePx(context, 1f), dp(11f));
    sLp.setMarginStart(dp(9f));
    sLp.setMarginEnd(dp(9f));
    wrapper.addView(sep, sLp);

    LinearLayout item = new LinearLayout(context);
    item.setOrientation(LinearLayout.HORIZONTAL);
    item.setGravity(Gravity.CENTER_VERTICAL);
    item.addView(makeLabel());
    item.addView(makeValue());
    wrapper.addView(item);
    return wrapper;
  }

  private TextView makeLabel() {
    TextView tv = new TextView(context);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
    tv.setTextColor(COLOR_LABEL);
    tv.setSingleLine(true);
    return tv;
  }

  private TextView makeValue() {
    TextView tv = new TextView(context);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
    tv.setTypeface(Typeface.MONOSPACE);
    tv.setTextColor(COLOR_VALUE);
    return tv;
  }

  /** 将 updateText 推送的多行文本渲染为结构化指标行（支持“显示标题”开/关）。 */
  private void renderMetrics(String raw) {
    List<String> lines = new ArrayList<>();
    if (raw != null && !raw.trim().isEmpty()) {
      for (String s : raw.split("\\n")) {
        if (!s.trim().isEmpty()) lines.add(s.trim());
      }
    }
    boolean showTitle = AppData.setting.getPerfHudShowTitle();
    for (int i = 0; i < lines.size(); i++) {
      LinearLayout row;
      if (i < rows.size()) {
        row = rows.get(i);
      } else {
        row = lastVertical ? buildVerticalRow() : buildHorizontalRow();
        rows.add(row);
        metricsBox.addView(row);
      }
      row.setVisibility(View.VISIBLE);

      String ln = lines.get(i);
      String label = "";
      String value = ln;
      boolean hasLabel = false;
      if (showTitle) {
        int tab = ln.indexOf('\t');
        if (tab > 0) {
          label = ln.substring(0, tab).trim();
          value = ln.substring(tab + 1).trim();
          hasLabel = !label.isEmpty() && !value.isEmpty();
        } else {
        int colon = ln.indexOf(':');
        int sp = ln.indexOf(' ');
        if (colon > 0 && (sp < 0 || colon < sp)) {
          label = ln.substring(0, colon).trim();
          value = ln.substring(colon + 1).trim();
          hasLabel = !label.isEmpty() && !value.isEmpty();
        } else if (sp > 0) {
          label = ln.substring(0, sp).trim();
          value = ln.substring(sp + 1).trim();
          hasLabel = !label.isEmpty() && !value.isEmpty();
        }
        }
      }

      boolean isFps = hasLabel && label.equalsIgnoreCase("FPS");
      float valSize = value.length() > 16 ? 9.5f : 11.5f;
      if (lastVertical) {
        TextView labelTv = (TextView) row.getChildAt(0);
        TextView valueTv = (TextView) row.getChildAt(1);
        labelTv.setVisibility(hasLabel ? View.VISIBLE : View.GONE);
        labelTv.setText(label);
        LinearLayout.LayoutParams vlp = (LinearLayout.LayoutParams) valueTv.getLayoutParams();
        vlp.setMarginStart(hasLabel ? dp(10f) : 0);
        valueTv.setLayoutParams(vlp);
        valueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, valSize);
        valueTv.setTextColor(isFps ? COLOR_ACCENT : COLOR_VALUE);
        valueTv.setText(value);
      } else {
        View sep = row.getChildAt(0);
        sep.setVisibility(i == 0 ? View.GONE : View.VISIBLE);
        LinearLayout item = (LinearLayout) row.getChildAt(1);
        TextView labelTv = (TextView) item.getChildAt(0);
        TextView valueTv = (TextView) item.getChildAt(1);
        labelTv.setVisibility(hasLabel ? View.VISIBLE : View.GONE);
        labelTv.setText(label);
        LinearLayout.LayoutParams vlp = (LinearLayout.LayoutParams) valueTv.getLayoutParams();
        vlp.setMarginStart(hasLabel ? dp(4f) : 0);
        valueTv.setLayoutParams(vlp);
        valueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, valSize);
        valueTv.setTextColor(isFps ? COLOR_ACCENT : COLOR_VALUE);
        valueTv.setText(value);
      }
    }
    for (int i = lines.size(); i < rows.size(); i++) {
      rows.get(i).setVisibility(View.GONE);
    }
  }

  private void measureContentWidth() {
    int w = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
    int h = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
    panelView.measure(w, h);
    contentWidth = panelView.getMeasuredWidth();
  }

  private FrameLayout.LayoutParams buildPanelParams() {
    int gravity = lastVertical ? (Gravity.TOP | Gravity.START) : (Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    int width = contentWidth > 0 ? contentWidth : FrameLayout.LayoutParams.WRAP_CONTENT;
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT, gravity);
    lp.leftMargin = offsetX;
    lp.topMargin = baseMargin + offsetY;
    return lp;
  }

  private void syncWindowBounds() {
    if (sizeRef == null) return;
    windowW = sizeRef.getWidth();
    windowH = sizeRef.getHeight();
    maskX = sizeRef.getLeft();
    maskY = sizeRef.getTop();
  }

  private FrameLayout.LayoutParams buildMaskParams() {
    int w = windowW > 0 ? windowW : FrameLayout.LayoutParams.WRAP_CONTENT;
    int h = windowH > 0 ? windowH : FrameLayout.LayoutParams.WRAP_CONTENT;
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.START);
    lp.leftMargin = maskX;
    lp.topMargin = maskY;
    return lp;
  }

  public void attach(ViewGroup p, boolean isWindowMode, View sizeView) {
    parent = p;
    sizeRef = sizeView;
    windowMode = isWindowMode;
    lastEnabled = AppData.setting.getPerfHudEnabled();
    if (lastEnabled) {
      doAttach();
      relayout();
    }
  }

  // 父容器尺寸变化（横竖屏旋转/窗口缩放）时自动同步边界并把 HUD 拉回可视区内
  private final View.OnLayoutChangeListener boundsListener = (v, l, t, r, b, ol, ot, or, ob) -> {
    if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
      v.post(this::relayoutAfterBoundsChanged);
    }
  };

  private void relayoutAfterBoundsChanged() {
    if (!attached) return;
    if (windowMode) syncWindowBounds();
    measureContentWidth();
    clampOffset();
    panelView.setLayoutParams(buildPanelParams());
    if (windowMode) {
      if (windowW > 0 && windowH > 0) mask.setLayoutParams(buildMaskParams());
    }
    if (!anchorTopRightMode) saveOffset();
  }

  private void doAttach() {
    if (parent == null || attached) return;
    try {
      if (windowMode) {
        syncWindowBounds();
        mask.removeAllViews();
        mask.addView(panelView, buildPanelParams());
        parent.addView(mask, buildMaskParams());
      } else {
        panelView.setElevation(PublicTools.dp2px(15f)); // 全屏根容器上不被 bringToFront 的画面/底栏盖掉
        parent.addView(panelView, buildPanelParams());
      }
      parent.removeOnLayoutChangeListener(boundsListener);
      parent.addOnLayoutChangeListener(boundsListener);
      attached = true;
      // 首次挂载待测量完成后立即做一次屏幕内钳制
      parent.post(this::relayoutAfterBoundsChanged);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  private void doDetach() {
    if (!attached) return;
    try {
      if (parent != null) parent.removeOnLayoutChangeListener(boundsListener);
      if (windowMode) {
        mask.removeAllViews();
        if (parent != null) parent.removeView(mask);
      } else if (parent != null) {
        parent.removeView(panelView);
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    attached = false;
  }

  public void detach() {
    doDetach();
    parent = null;
  }

  /** 在当前实例内锚定右上角默认落点（随内容宽度动态保持右间距；用户手动拖动后解除锚定，不写入全局位置偏好）。 */
  public void placeTopRightTransient(int topPx, int rightMarginPx) {
    anchorTopRightMode = true;
    anchorTopPx = topPx;
    anchorRightMarginPx = rightMarginPx;
    computeAnchorOffsets();
    if (attached) panelView.setLayoutParams(buildPanelParams());
  }

  private void computeAnchorOffsets() {
    int[] b = resolveParentBounds();
    measureContentWidth();
    int w = contentWidth > 0 ? contentWidth : panelView.getWidth();
    int leftPx = Math.max(0, b[0] - w - anchorRightMarginPx);
    offsetX = lastVertical ? leftPx : (leftPx - (b[0] - w) / 2);
    offsetY = anchorTopPx - baseMargin;
  }

  /** ClientController 推送性能文本；同时感知全局设置变化实时生效。 */
  public void updateText(String text) {
    lastRaw = text == null ? "" : text;
    boolean enabled = AppData.setting.getPerfHudEnabled();
    if (enabled != lastEnabled) {
      lastEnabled = enabled;
      if (enabled) {
        doAttach();
        relayout();
      } else doDetach();
    }
    boolean vertical = AppData.setting.getPerfHudVertical();
    if (vertical != lastVertical) {
      lastVertical = vertical;
      loadOffset();
      applyStyle();
      if (attached) relayout();
    }
    boolean showTitle = AppData.setting.getPerfHudShowTitle();
    if (showTitle != lastShowTitle) {
      lastShowTitle = showTitle;
      applyStyle();
      if (attached) relayout();
    }
    renderMetrics(lastRaw);
    if (attached) {
      measureContentWidth();
      clampOffset(); // 每秒更新时同样钳制在当前屏幕/窗口内，旋转后偏移越界也会被自动拉回
      panelView.setLayoutParams(buildPanelParams());
      if (windowMode) {
        syncWindowBounds();
        if (windowW > 0 && windowH > 0) mask.setLayoutParams(buildMaskParams());
      }
    }
  }

  private void relayout() {
    if (!attached) return;
    if (windowMode && sizeRef != null) {
      syncWindowBounds();
      if (windowW > 0 && windowH > 0) mask.setLayoutParams(buildMaskParams());
    }
    applyStyle();
    renderMetricsCurrentSafe();
    panelView.post(() -> {
      if (!attached) return;
      if (windowMode && sizeRef != null) {
        syncWindowBounds();
        if (windowW > 0 && windowH > 0) mask.setLayoutParams(buildMaskParams());
      }
      measureContentWidth();
      clampOffset();
      panelView.setLayoutParams(buildPanelParams());
    });
  }

  private String lastRaw = "";

  private void renderMetricsCurrentSafe() {
    renderMetrics(lastRaw);
  }

  /** 当前 panelView 所在父坐标系（mask 或 Activity 根容器）的实际宽高。 */
  private int[] resolveParentBounds() {
    int pw = 0, ph = 0;
    if (windowMode) {
      syncWindowBounds();
      pw = windowW;
      ph = windowH;
    } else {
      if (panelView.getParent() instanceof View) {
        View pv = (View) panelView.getParent();
        pw = pv.getWidth();
        ph = pv.getHeight();
      }
      if ((pw <= 0 || ph <= 0) && parent != null) {
        pw = parent.getWidth();
        ph = parent.getHeight();
      }
    }
    if (pw <= 0 || ph <= 0) {
      DisplayMetrics dm = context.getResources().getDisplayMetrics();
      if (pw <= 0) pw = dm.widthPixels;
      if (ph <= 0) ph = dm.heightPixels;
    }
    return new int[]{Math.max(1, pw), Math.max(1, ph)};
  }

  /** 把 HUD 完整钳制在当前可视父容器内（兼顾竖列与 CENTER_HORIZONTAL 横条两种 gravity），保证任何旋转后都能找到。 */
  private void clampOffset() {
    if (anchorTopRightMode) computeAnchorOffsets();
    if (panelView.getParent() == null) return;
    int[] b = resolveParentBounds();
    int pw = b[0], ph = b[1];
    int w = panelView.getWidth() > 0 ? panelView.getWidth() : contentWidth;
    int h = panelView.getHeight();
    if (w <= 0 || h <= 0) {
      measureContentWidth();
      w = Math.max(w, contentWidth);
    }
    if (w <= 0 || h <= 0) return;

    int baseLeft = lastVertical ? offsetX : (pw - w) / 2 + offsetX;
    int baseTop = baseMargin + offsetY;
    int clampedLeft = clamp(baseLeft, 0, Math.max(0, pw - w));
    int clampedTop = clamp(baseTop, 0, Math.max(0, ph - h));
    offsetX = lastVertical ? clampedLeft : (clampedLeft - (pw - w) / 2);
    offsetY = clampedTop - baseMargin;
  }

  private static int clamp(int v, int lo, int hi) {
    if (lo > hi) return 0;
    return Math.max(lo, Math.min(v, hi));
  }

  @SuppressLint("ClickableViewAccessibility")
  private void setDragListener() {
    panelView.setOnTouchListener((v, event) -> {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          inDrag = true;
          dragStartX = event.getRawX();
          dragStartY = event.getRawY();
          dragBaseX = offsetX;
          dragBaseY = offsetY;
          return true;
        case MotionEvent.ACTION_MOVE:
          anchorTopRightMode = false; // 用户一旦手动拖动，解除默认右上锚定
          offsetX = (int) (dragBaseX + event.getRawX() - dragStartX);
          offsetY = (int) (dragBaseY + event.getRawY() - dragStartY);
          // 横条居中 gravity 下 offsetY 同理走统一钳制；拖拽过程也绝不拖出当前屏幕/窗口外
          clampOffset();
          panelView.setLayoutParams(buildPanelParams());
          saveOffset();
          return true;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
          inDrag = false;
          clampOffset();
          panelView.setLayoutParams(buildPanelParams());
          saveOffset();
          return true;
      }
      return false;
    });
  }
}
