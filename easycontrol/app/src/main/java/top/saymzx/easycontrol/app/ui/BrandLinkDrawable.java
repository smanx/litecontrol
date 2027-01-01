package top.saymzx.easycontrol.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.animation.LinearInterpolator;

import top.saymzx.easycontrol.app.R;

/**
 * 主页左上角品牌徽标：默认绘制与 ui_ic_brand_mark.xml 一致的静态双手机线条图标；
 * 当有正在进行的投屏会话时播放「双机互联」循环动效（无线握手 → 画面回传 → 触控下发 → 在线稳态）。
 * 纯 Canvas 矢量绘制，零图片资源；不投屏时完全停止动画帧回调。
 */
public class BrandLinkDrawable extends Drawable {
  private static final int DURATION_MS = 4200;

  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path backPath = new Path();
  private final Path frontPath = new Path();
  private final Path speakerPath = new Path();
  private final Path homeKeyPath = new Path();
  private final Path frontFillPath = new Path();
  private final Path backBodyFillPath = new Path();
  private final Path bridgePath = new Path();
  private final Path wave1Path = new Path();
  private final Path wave2Path = new Path();
  private final Path bridgeSegPath = new Path();
  private final PathMeasure bridgeMeasure;
  private final float bridgeLen;
  private final float[] pos = new float[2];

  private final int frontColor;
  private final int backColor;
  private final int videoColor;
  private final int ctrlColor;
  private final int screenFillColor;
  private final int onlineColor;
  private final int bodyFillColor;

  private float unitScale = 1f;
  private float builtScale = 0f;
  private ValueAnimator animator;
  private int timeMs = 0;
  private boolean castingActive = false;
  private boolean hostResumed = true;
  private boolean viewAttached = true;
  private boolean windowVisible = true;

  public BrandLinkDrawable(Context context) {
    frontColor = UiTheme.primary(context);
    ctrlColor = frontColor;
    backColor = UiTheme.color(context, R.color.ui_brand_phone_back);
    videoColor = UiTheme.color(context, R.color.ui_brand_video_dot);
    screenFillColor = UiTheme.color(context, R.color.ui_brand_screen_fill);
    onlineColor = UiTheme.success(context);
    bodyFillColor = UiTheme.bg(context);

    bridgePath.moveTo(17.4f, 5.6f);
    bridgePath.cubicTo(20.6f, 7.0f, 20.0f, 11.8f, 11.8f, 13.0f);
    bridgeMeasure = new PathMeasure(bridgePath, false);
    bridgeLen = bridgeMeasure.getLength();

    RectF w1 = new RectF(18.769f, 6.95f, 21.869f, 10.05f);
    wave1Path.moveTo(21.3f, 7.3f);
    wave1Path.arcTo(w1, -50.72f, 101.44f, false);
    RectF w2 = new RectF(17.668f, 5.7f, 23.268f, 11.3f);
    wave2Path.moveTo(22.2f, 6.3f);
    wave2Path.arcTo(w2, -51.79f, 103.58f, false);
  }

  /** 正在投屏开关动画；停止投屏时立即停止并回到静态图标。 */
  public void setAnimating(boolean active) {
    if (castingActive == active) return;
    castingActive = active;
    syncAnimator();
  }

  public void setHostResumed(boolean resumed) {
    if (hostResumed == resumed) return;
    hostResumed = resumed;
    syncAnimator();
  }

  public void setViewAttached(boolean attached) {
    if (viewAttached == attached) return;
    viewAttached = attached;
    syncAnimator();
  }

  @Override public boolean setVisible(boolean visible, boolean restart) {
    boolean changed = super.setVisible(visible, restart);
    if (windowVisible != visible) {
      windowVisible = visible;
      syncAnimator();
    }
    return changed;
  }

  private void syncAnimator() {
    boolean shouldRun = castingActive && hostResumed && viewAttached && windowVisible;
    if (shouldRun) {
      if (animator == null) {
        animator = ValueAnimator.ofInt(0, DURATION_MS);
        animator.setDuration(DURATION_MS);
        animator.setInterpolator(new LinearInterpolator());
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setRepeatMode(ValueAnimator.RESTART);
        animator.addUpdateListener(a -> {
          timeMs = (int) a.getAnimatedValue();
          invalidateSelf();
        });
      }
      if (!animator.isStarted()) animator.start();
    } else {
      if (animator != null) animator.cancel();
      timeMs = 0;
      invalidateSelf();
    }
  }

  @Override public void draw(Canvas canvas) {
    Rect b = getBounds();
    float w = b.width(), h = b.height();
    if (w <= 0 || h <= 0) return;
    float boxPx = Math.max(24f, Math.round(Math.min(w, h)));
    float scale = boxPx / 24f;
    unitScale = scale;
    if (builtScale != scale) {
      rebuildAlignedPaths();
      builtScale = scale;
    }
    canvas.save();
    float tx = b.left + Math.round((w - boxPx) / 2f);
    float ty = b.top + Math.round((h - boxPx) / 2f);
    canvas.translate(tx, ty);
    canvas.scale(scale, scale);

    if (!castingActive || timeMs <= 0) {
      drawStaticIcon(canvas);
    } else {
      drawAnimated(canvas, timeMs);
    }
    canvas.restore();
  }

  /** 直线中心按物理像素对齐：线宽取整像素，奇数宽中心落在像素中心、偶数宽中心落在像素边界，消除两侧灰边毛刺。 */
  private float snapCenter(float v, float widthLogical) {
    float pxW = Math.max(1f, Math.round(widthLogical * unitScale));
    float posPx = v * unitScale;
    // 奇数像素线宽：中心落在像素中心(x.5) -> 覆盖整数个完整像素；偶数线宽：中心落在像素边界(x.0)
    float snapped = (pxW % 2f >= 0.5f) ? (float) Math.floor(posPx) + 0.5f : Math.round(posPx);
    return snapped / unitScale;
  }

  private float snapEdge(float v) {
    return Math.round(v * unitScale) / unitScale;
  }

  private void rebuildAlignedPaths() {
    float sw = 1.65f;
    backPath.reset();
    backPath.moveTo(snapCenter(9.2f, sw), snapCenter(5.9f, sw));
    backPath.lineTo(snapCenter(9.2f, sw), snapCenter(4.2f, sw));
    backPath.arcTo(new RectF(snapCenter(9.2f, sw), snapCenter(2.0f, sw), snapCenter(13.6f, sw), snapCenter(6.4f, sw)), 180f, 90f, false);
    backPath.lineTo(snapCenter(18.2f, sw), snapCenter(2.0f, sw));
    backPath.arcTo(new RectF(snapCenter(16.0f, sw), snapCenter(2.0f, sw), snapCenter(20.4f, sw), snapCenter(6.4f, sw)), 270f, 90f, false);
    backPath.lineTo(snapCenter(20.4f, sw), snapCenter(16.2f, sw));
    backPath.arcTo(new RectF(snapCenter(16.0f, sw), snapCenter(14.0f, sw), snapCenter(20.4f, sw), snapCenter(18.4f, sw)), 0f, 90f, false);
    backPath.lineTo(snapCenter(14.5f, sw), snapCenter(18.4f, sw));

    backBodyFillPath.reset();
    backBodyFillPath.addRoundRect(new RectF(snapEdge(9.2f), snapEdge(2.0f), snapEdge(20.4f), snapEdge(18.4f)), 2.2f, 2.2f, Path.Direction.CW);

    frontPath.reset();
    frontPath.addRoundRect(new RectF(snapCenter(3.6f, sw), snapCenter(5.6f, sw), snapCenter(14.8f, sw), snapCenter(22.0f, sw)), 2.2f, 2.2f, Path.Direction.CW);

    speakerPath.reset();
    speakerPath.moveTo(snapEdge(7.6f), snapCenter(9.0f, 1.6f));
    speakerPath.lineTo(snapEdge(10.8f), snapCenter(9.0f, 1.6f));

    homeKeyPath.reset();
    homeKeyPath.addRoundRect(new RectF(snapEdge(7.95f), snapEdge(18.45f), snapEdge(10.45f), snapEdge(20.55f)), 0.65f, 0.65f, Path.Direction.CW);

    frontFillPath.reset();
    frontFillPath.addRoundRect(new RectF(snapEdge(4.1f), snapEdge(6.1f), snapEdge(14.3f), snapEdge(21.5f)), 1.7f, 1.7f, Path.Direction.CW);
  }

  private void drawStaticIcon(Canvas canvas) {
    fill(bodyFillColor, 1f);
    canvas.drawPath(backBodyFillPath, paint);
    stroke(backColor, 1.65f, Paint.Cap.BUTT, 1f);
    canvas.drawPath(backPath, paint);

    fill(bodyFillColor, 1f);
    canvas.drawPath(frontPath, paint);
    stroke(frontColor, 1.65f, Paint.Cap.ROUND, 1f);
    canvas.drawPath(frontPath, paint);

    stroke(frontColor, 1.6f, Paint.Cap.ROUND, 1f);
    canvas.drawPath(speakerPath, paint);

    fill(frontColor, 1f);
    canvas.drawPath(homeKeyPath, paint);
  }

  private void drawAnimated(Canvas canvas, float t) {
    float endFade = 1f - easeInOutCubic(win(t, 3680f, 4190f));

    // 后侧手机轻微上浮致意（0~900ms）+ 受控响应缩放（2760~3300ms）
    float lift = (float) Math.sin(win(t, 0f, 900f) * Math.PI);
    float scaleBump = (t >= 2760f && t <= 3300f)
      ? (float) Math.sin(win(t, 2760f, 3300f) * Math.PI * 2) * 0.025f : 0f;
    float by = -0.38f * lift;
    float bScale = 1f + scaleBump;

    canvas.save();
    canvas.translate(0f, by);
    canvas.translate(14.8f, 10.2f);
    canvas.scale(bScale, bScale);
    canvas.translate(-14.8f, -10.2f);

    // 后机先铺不透明底色遮挡背景，再叠屏幕微光
    fill(bodyFillColor, 1f);
    canvas.drawPath(backBodyFillPath, paint);

    // 后机屏幕可见区域微光
    float backGlowIn = easeOutCubic(win(t, 900f, 1180f));
    float backGlowOut = easeInOutCubic(win(t, 3600f, 4100f));
    float backGlow = backGlowIn * (1f - 0.75f * backGlowOut);
    if (backGlow > 0.005f) {
      fill(videoColor, backGlow * 0.16f);
      canvas.drawRoundRect(15.0f, 3.4f, 19.2f, 17.0f, 0.6f, 0.6f, paint);
      fill(backColor, backGlow * 0.28f);
      canvas.drawRoundRect(10.4f, 3.2f, 15.6f, 5.4f, 0.5f, 0.5f, paint);
      float respPulse = Math.min(1f, pulseAt(t, 2850f) + pulseAt(t, 3120f) * 0.85f) * endFold(t);
      fill(videoColor, (0.7f + 0.3f * respPulse) * backGlow);
      canvas.drawRoundRect(15.9f, 4.8f, 18.3f, 5.55f, 0.38f, 0.38f, paint);
      fill(videoColor, 0.45f * backGlow);
      canvas.drawRoundRect(15.9f, 6.4f, 17.6f, 7.15f, 0.38f, 0.38f, paint);
    }

    // 后机本体轮廓
    stroke(backColor, 1.65f, Paint.Cap.BUTT, 1f);
    canvas.drawPath(backPath, paint);
    canvas.restore();

    // 无线信号弧
    float w1 = (float) Math.sin(win(t, 30f, 460f) * Math.PI);
    float w2 = (float) Math.sin(win(t, 190f, 650f) * Math.PI);
    float w1b = (float) Math.sin(win(t, 480f, 840f) * Math.PI) * 0.6f;
    float w1op = Math.max(w1, w1b);
    if (w1op > 0.01f) {
      stroke(videoColor, 0.95f, Paint.Cap.ROUND, w1op);
      canvas.drawPath(wave1Path, paint);
    }
    if (w2 > 0.01f) {
      stroke(videoColor, 0.95f, Paint.Cap.ROUND, w2);
      canvas.drawPath(wave2Path, paint);
    }

    // 前机机身始终铺不透明底色，避免后机线条与背景杂物透进前机
    fill(bodyFillColor, 1f);
    canvas.drawPath(frontPath, paint);

    // 前机内屏淡入（仅在镜像/反控阶段叠加屏幕色）
    float fillOp = 0.94f * smooth(win(t, 950f, 1250f)) * endFade;
    if (fillOp > 0.005f) {
      fill(screenFillColor, fillOp);
      canvas.drawPath(frontFillPath, paint);
    }
    float frontGlowOp = 0.11f * backGlowIn * endFade;
    float resp = Math.min(1f, pulseAt(t, 2850f) + pulseAt(t, 3120f) * 0.85f) * endFold(t);
    frontGlowOp = Math.max(frontGlowOp, 0.12f * resp * endFade);
    if (frontGlowOp > 0.005f) {
      fill(videoColor, frontGlowOp);
      canvas.drawRoundRect(4.4f, 6.4f, 14.0f, 21.2f, 1.4f, 1.4f, paint);
    }

    // 主控屏幕镜像微缩画面条
    float m1 = 0.62f * smooth(win(t, 1480f, 1650f)) * endFade;
    float m2 = 0.48f * smooth(win(t, 1720f, 1890f)) * endFade;
    if (m1 > 0.005f) {
      fill(frontColor, m1);
      canvas.drawRoundRect(6.1f, 10.7f, 11.9f, 11.5f, 0.4f, 0.4f, paint);
    }
    if (m2 > 0.005f) {
      fill(frontColor, m2);
      canvas.drawRoundRect(6.1f, 12.2f, 10.2f, 13.0f, 0.4f, 0.4f, paint);
    }

    // 触控涟漪
    drawTapRipple(canvas, t, 2140f, 560f, true);
    drawTapRipple(canvas, t, 2370f, 520f, false);

    // 常亮弱虚线连接桥
    float ambOp = 0.3f * easeOutCubic(win(t, 820f, 1150f)) * endFade;
    if (ambOp > 0.005f) {
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeWidth(0.75f);
      paint.setStrokeCap(Paint.Cap.ROUND);
      paint.setColor(backColor);
      paint.setAlpha(alpha255(ambOp));
      paint.setPathEffect(new android.graphics.DashPathEffect(new float[]{0.6f, 1.3f}, 0f));
      canvas.drawPath(bridgePath, paint);
      paint.setPathEffect(null);
    }

    // 建立时的光桥生长（用 PathMeasure 截取片段）
    float drawP = easeOutCubic(win(t, 140f, 780f));
    float drawOp = win(t, 140f, 360f) * (1f - 0.82f * easeInOutCubic(win(t, 800f, 1050f))) * endFade;
    if (drawOp > 0.005f) {
      stroke(videoColor, 1.05f, Paint.Cap.ROUND, drawOp);
      bridgeSegPath.reset();
      bridgeMeasure.getSegment(0f, bridgeLen * drawP, bridgeSegPath, true);
      canvas.drawPath(bridgeSegPath, paint);
    }

    // 光点飞行：0~2 号槽位在画面流与控制流时间段内互不重叠
    // 握手侦察光点（后机 → 前机）
    if (t >= 230f && t <= 840f) {
      float local = win(t, 230f, 840f);
      placePacket(canvas, easeInOutCubic(local), (float) Math.sin(local * Math.PI), false);
    }
    // 视频帧光点（被控 → 主控，向下左）
    int[] videoStarts = {960, 1200, 1440};
    for (int st : videoStarts) {
      if (t >= st && t <= st + 560f) {
        float local = win(t, st, st + 560f);
        float op = smooth(Math.min(1f, local / 0.18f)) * (1f - smooth(win(local, 0.82f, 1f)));
        placePacket(canvas, easeInOutCubic(local), op, false);
      }
    }
    // 反向控制指令包（前机 → 后机，向上右）
    int[] ctrlStarts = {2330, 2600, 2870};
    for (int st : ctrlStarts) {
      if (t >= st && t <= st + 500f) {
        float local = win(t, st, st + 500f);
        float op = smooth(Math.min(1f, local / 0.18f)) * (1f - smooth(win(local, 0.84f, 1f)));
        placePacket(canvas, 1f - easeInOutCubic(local), op, true);
      }
    }

    // 前机轮廓、听筒、Home 键（置顶保持锐利）
    stroke(frontColor, 1.65f, Paint.Cap.ROUND, 1f);
    canvas.drawPath(frontPath, paint);
    stroke(frontColor, 1.6f, Paint.Cap.ROUND, 1f);
    canvas.drawPath(speakerPath, paint);

    float hk = (t >= 740f && t <= 930f) ? (float) Math.sin(win(t, 740f, 930f) * Math.PI) : 0f;
    fill(frontColor, 1f - 0.45f * hk);
    canvas.drawPath(homeKeyPath, paint);

    // 在线状态小绿点呼吸（04 稳态）
    if (t >= 3300f) {
      float inFade = smooth(win(t, 3300f, 3500f));
      float breath = 0.5f + 0.5f * (float) Math.sin((t - 3300f) / 280f * Math.PI);
      float op = clamp01(inFade * endFade * (0.55f + 0.45f * breath));
      fill(onlineColor, op * 0.25f);
      canvas.drawCircle(18.2f, 16.5f, 1.4f + 0.6f * breath, paint);
      fill(onlineColor, op);
      canvas.drawCircle(18.2f, 16.5f, 0.78f, paint);
    }
  }

  private void drawTapRipple(Canvas canvas, float t, float start, float dur, boolean withCore) {
    if (t < start || t > start + dur) return;
    float l = (t - start) / dur;
    float ringR = lerp(0.4f, 2.25f, easeOutCubic(l));
    stroke(ctrlColor, withCore ? 0.75f : 0.65f, Paint.Cap.ROUND, (1f - l) * 0.85f);
    canvas.drawCircle(9.2f, 14.8f, ringR, paint);
    if (withCore) {
      float coreOp = (float) Math.sin(win(l, 0f, 0.35f) * Math.PI);
      if (coreOp > 0.01f) {
        fill(ctrlColor, coreOp);
        canvas.drawCircle(9.2f, 14.8f, 0.7f, paint);
      }
    }
  }

  private void placePacket(Canvas canvas, float bridgeFraction, float opacity, boolean isCtrl) {
    if (opacity <= 0.01f) return;
    bridgeMeasure.getPosTan(clamp01(bridgeFraction) * bridgeLen, pos, null);
    int col = isCtrl ? ctrlColor : videoColor;
    fill(col, opacity * 0.28f);
    canvas.drawCircle(pos[0], pos[1], isCtrl ? 2.1f : 1.9f, paint);
    fill(col, opacity);
    canvas.drawCircle(pos[0], pos[1], isCtrl ? 0.86f : 0.8f, paint);
  }

  private void stroke(int color, float width, Paint.Cap cap, float alpha) {
    paint.setPathEffect(null);
    paint.setStyle(Paint.Style.STROKE);
    float pxWidth = Math.max(1f, Math.round(width * unitScale));
    paint.setStrokeWidth(pxWidth / unitScale);
    paint.setStrokeCap(cap);
    paint.setStrokeJoin(Paint.Join.ROUND);
    paint.setColor(color);
    paint.setAlpha(alpha255(alpha));
  }

  private void fill(int color, float alpha) {
    paint.setPathEffect(null);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(color);
    paint.setAlpha(alpha255(alpha));
  }

  private static int alpha255(float a) {
    return Math.round(255f * clamp01(a));
  }

  private static float pulseAt(float t, float center) {
    float d = (t - center) / 130f;
    return (float) Math.exp(-d * d);
  }

  private static float endFold(float t) {
    return 1f - smooth(win(t, 3560f, 4080f));
  }

  private static float win(float t, float a, float b) {
    return clamp01((t - a) / (b - a));
  }

  private static float clamp01(float x) {
    return Math.max(0f, Math.min(1f, x));
  }

  private static float lerp(float a, float b, float t) {
    return a + (b - a) * t;
  }

  private static float smooth(float x) {
    return x * x * (3f - 2f * x);
  }

  private static float easeOutCubic(float x) {
    return 1f - (float) Math.pow(1f - x, 3);
  }

  private static float easeInOutCubic(float x) {
    return x < 0.5f ? 4f * x * x * x : 1f - (float) Math.pow(-2f * x + 2f, 3) / 2f;
  }

  @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
  @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
  @Override public int getOpacity() { return PixelFormat.TRANSPARENT; }
}
