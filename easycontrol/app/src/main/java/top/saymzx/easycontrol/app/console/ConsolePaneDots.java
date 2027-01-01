package top.saymzx.easycontrol.app.console;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** 控制台窗格顶部居中的三个小点：长按弹出窗格菜单，普通触摸穿透到投屏画面。当前激活窗格仅中间点略大，其余颜色与背景完全一致。 */
public class ConsolePaneDots extends View {
  private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final float density;
  private final float spacing;
  private final float dotRadius;
  private final float activeMidRadius;
  private boolean active;

  public ConsolePaneDots(Context c) {
    super(c);
    density = c.getResources().getDisplayMetrics().density;
    spacing = 7f * density;
    dotRadius = 1.8f * density;
    activeMidRadius = 2.5f * density;
    haloPaint.setStyle(Paint.Style.FILL);
    haloPaint.setColor(0x55000000);
    dotPaint.setStyle(Paint.Style.FILL);
    dotPaint.setColor(0xB3FFFFFF);
    setClickable(false);
    setFocusable(false);
    setWillNotDraw(false);
  }

  public void setActive(boolean on) {
    if (active == on) return;
    active = on;
    invalidate();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    float cx = getWidth() * 0.5f;
    float cy = getHeight() * 0.5f;
    for (int i = -1; i <= 1; i++) {
      float x = cx + i * spacing;
      float r = active && i == 0 ? activeMidRadius : dotRadius;
      canvas.drawCircle(x, cy, r + 0.6f * density, haloPaint);
      canvas.drawCircle(x, cy, r, dotPaint);
    }
  }
}
