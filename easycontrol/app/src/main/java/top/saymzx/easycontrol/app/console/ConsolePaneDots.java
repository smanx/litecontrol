package top.saymzx.easycontrol.app.console;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** 窗格正中的三个横排小点：仅作为长按菜单提示，不拦截触摸（点击穿透到下层投屏画面）。 */
public class ConsolePaneDots extends View {
  private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final float density;
  private final float spacing;
  private final float dotRadius;

  public ConsolePaneDots(Context c) {
    super(c);
    density = c.getResources().getDisplayMetrics().density;
    spacing = 7f * density;
    dotRadius = 1.8f * density;
    haloPaint.setStyle(Paint.Style.FILL);
    haloPaint.setColor(0x55000000);
    dotPaint.setStyle(Paint.Style.FILL);
    dotPaint.setColor(0xB3FFFFFF);
    setClickable(false);
    setFocusable(false);
    setWillNotDraw(false);
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    float cx = getWidth() * 0.5f;
    float cy = getHeight() * 0.5f;
    for (int i = -1; i <= 1; i++) {
      float x = cx + i * spacing;
      canvas.drawCircle(x, cy, dotRadius + 0.6f * density, haloPaint);
      canvas.drawCircle(x, cy, dotRadius, dotPaint);
    }
  }
}
