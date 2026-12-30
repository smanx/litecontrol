package top.saymzx.easycontrol.app.client.view;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import top.saymzx.easycontrol.app.R;

public class MyViewForSmallView extends FrameLayout {

  private MyFunctionMotionEvent onTouchHandle;

  public MyViewForSmallView(@NonNull Context context) {
    super(context);
  }

  public MyViewForSmallView(@NonNull Context context, @Nullable AttributeSet attrs) {
    super(context, attrs);
  }

  public MyViewForSmallView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);
  }

  public MyViewForSmallView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr, int defStyleRes) {
    super(context, attrs, defStyleAttr, defStyleRes);
  }

  // 小窗根窗口为 WRAP_CONTENT：尺寸由 SurfaceView 目标宽高精确驱动。
  // 关键：WRAP_CONTENT 从 WindowManager 拿到的父 AT_MOST 宽度等于「上一帧窗口宽」，若直接 super.onMeasure
  // 会把 body 宽度钳在上一帧宽度内形成自锁（宽涨不上去、高还在涨导致比例崩坏）。这里对 body 直接下发展开
  // 精确 EXACTLY 测量规格（目标宽高由 ClientController 保证等比且预钳制在屏幕可容纳上限内）。
  @Override
  protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    android.view.View body = findViewById(R.id.body);
    int picW = 0, picH = 0;
    android.view.ViewGroup tvl = findViewById(R.id.texture_view_layout);
    if (tvl != null) {
      for (int i = 0; i < tvl.getChildCount(); i++) {
        android.view.View c = tvl.getChildAt(i);
        if (c instanceof android.view.SurfaceView) {
          picW = c.getLayoutParams().width;
          picH = c.getLayoutParams().height;
          break;
        }
      }
    }
    if ((picW <= 0 || picH <= 0) && tvl != null) {
      picW = tvl.getLayoutParams().width;
      picH = tvl.getLayoutParams().height;
    }
    if (body != null && body.getVisibility() != GONE && picW > 0 && picH > 0) {
      int barH = 0;
      android.view.View bar = findViewById(R.id.bar);
      if (bar != null && bar.getVisibility() == VISIBLE) barH = bar.getLayoutParams().height;
      // 直角方框外框：body 与 SurfaceView 画面同宽高零边距铺满
      int bodyW = picW, bodyH = picH + barH;
      body.measure(MeasureSpec.makeMeasureSpec(bodyW, MeasureSpec.EXACTLY),
                   MeasureSpec.makeMeasureSpec(bodyH, MeasureSpec.EXACTLY));
      FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) body.getLayoutParams();
      int w = bodyW + Math.max(0, blp.leftMargin) + Math.max(0, blp.rightMargin);
      int h = bodyH + Math.max(0, blp.topMargin) + Math.max(0, blp.bottomMargin);

      android.view.View menu = findViewById(R.id.bar_view);
      if (menu != null && menu.getVisibility() == VISIBLE) {
        menu.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                     MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        FrameLayout.LayoutParams mlp = (FrameLayout.LayoutParams) menu.getLayoutParams();
        w = Math.max(w, menu.getMeasuredWidth() + Math.max(0, mlp.leftMargin));
        h = Math.max(h, menu.getMeasuredHeight() + Math.max(0, mlp.topMargin));
      }
      android.view.View ms = findViewById(R.id.menu_shadow);
      if (ms != null && ms.getVisibility() == VISIBLE) {
        FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) ms.getLayoutParams();
        if (slp.width > 0) w = Math.max(w, Math.max(0, slp.leftMargin) + slp.width);
        if (slp.height > 0) h = Math.max(h, Math.max(0, slp.topMargin) + slp.height);
      }
      // 其余悬浮子 View（胶囊/横杠/小手柄/四角缩放热区）按常规父规格测量即可（不决定根尺寸）
      int count = getChildCount();
      for (int i = 0; i < count; i++) {
        android.view.View c = getChildAt(i);
        if (c != body && c != menu && c != ms && c.getVisibility() != GONE) {
          measureChildWithMargins(c, widthMeasureSpec, 0, heightMeasureSpec, 0);
        }
      }
      setMeasuredDimension(w, h);
      return;
    }
    super.onMeasure(widthMeasureSpec, heightMeasureSpec);
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent ev) {
    if (onTouchHandle != null) onTouchHandle.run(ev);
    return super.dispatchTouchEvent(ev);
  }

  public void setOnTouchHandle(MyFunctionMotionEvent handle) {
    onTouchHandle = handle;
  }

  public interface MyFunctionMotionEvent {
    void run(MotionEvent event);
  }
}
