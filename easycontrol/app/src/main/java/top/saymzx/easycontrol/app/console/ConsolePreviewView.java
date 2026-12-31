package top.saymzx.easycontrol.app.console;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.LauncherBridge;

/** 画布结构缩略预览（预设卡片 / 保存画布弹层），按分割树等比绘制每格并居中显示应用图标。 */
public class ConsolePreviewView extends View {
  private ConsoleNode tree;
  private final float density;
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint tileBg = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final RectF tileRect = new RectF();
  private final RectF iconRect = new RectF();
  private final Path clip = new Path();
  private final Set<String> requested = new HashSet<>();

  public ConsolePreviewView(Context context) {
    super(context);
    density = context.getResources().getDisplayMetrics().density;
    text.setTextAlign(Paint.Align.CENTER);
    text.setFakeBoldText(true);
    text.setColor(0xFF0F172A);
    tileBg.setStyle(Paint.Style.FILL);
    tileBg.setColor(0xF2FFFFFF);
    iconPaint.setFilterBitmap(true);
    iconPaint.setDither(true);
  }

  public void setTree(ConsoleNode t) {
    tree = t;
    requested.clear();
    invalidate();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    canvas.drawColor(0xFF0B1120);
    if (tree == null) return;
    drawNode(canvas, tree, 0f, 0f, getWidth(), getHeight());
  }

  private void drawNode(Canvas c, ConsoleNode n, float x, float y, float w, float h) {
    if (n == null || w <= 0 || h <= 0) return;
    if (n.isLeaf()) {
      fill.setColor(appColor(n.pkg));
      fill.setAlpha(225);
      c.drawRoundRect(x + 1f, y + 1f, x + w - 1f, y + h - 1f, 4f, 4f, fill);
      // 格子正中间显示应用图标（不再绘制应用名称）
      float tileSize = Math.min(Math.min(w, h) * 0.72f, 64f * density);
      if (tileSize < 7f * density) return;
      float cx = x + w / 2f, cy = y + h / 2f;
      tileRect.set(cx - tileSize / 2f, cy - tileSize / 2f, cx + tileSize / 2f, cy + tileSize / 2f);
      float tr = tileSize * 0.24f;
      c.drawRoundRect(tileRect, tr, tr, tileBg);
      Bitmap icon = previewIcon(n);
      if (icon != null && !icon.isRecycled()) {
        clip.reset();
        clip.addRoundRect(tileRect, tr, tr, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        float pad = tileSize * 0.08f;
        iconRect.set(tileRect.left + pad, tileRect.top + pad, tileRect.right - pad, tileRect.bottom - pad);
        c.drawBitmap(icon, null, iconRect, iconPaint);
        c.restore();
      } else {
        // 图标尚未取到时的首字图标兜底（仍居中显示，不显示完整名称）
        String label = n.appName != null && !n.appName.isEmpty() ? n.appName
          : (n.pkg == null ? "?" : n.pkg);
        text.setTextSize(tileSize * 0.52f);
        Paint.FontMetrics fm = text.getFontMetrics();
        c.drawText(firstLetter(label), cx, cy - (fm.ascent + fm.descent) * 0.5f, text);
      }
      return;
    }
    if (n.dir == ConsoleNode.DIR_V) {
      float sw = w * n.ratio;
      drawNode(c, n.a, x, y, sw, h);
      drawNode(c, n.b, x + sw, y, w - sw, h);
    } else {
      float sh = h * n.ratio;
      drawNode(c, n.a, x, y, w, sh);
      drawNode(c, n.b, x, y + sh, w, h - sh);
    }
  }

  private Bitmap previewIcon(ConsoleNode n) {
    if (n == null || n.pkg == null || n.pkg.isEmpty() || AppData.dbHelper == null) return null;
    Device dev = AppData.dbHelper.getByUUID(n.deviceUuid);
    if (dev == null) return null;
    Bitmap bmp = LauncherBridge.getCachedIconSync(dev, n.pkg);
    if (bmp != null) return bmp;
    final String key = dev.getOriginUuid() + "|" + n.pkg;
    if (requested.add(key)) {
      final String pkg = n.pkg;
      final String name = n.appName == null ? pkg : n.appName;
      LauncherBridge.fetchIconsForItems(dev,
        Collections.singletonList(new LauncherBridge.AppItem(pkg, name, "")), icons -> {
          if (icons != null && icons.get(pkg) != null) postInvalidateOnAnimation();
        });
    }
    return null;
  }

  private static String firstLetter(String s) {
    if (s == null || s.isEmpty()) return "?";
    int start = 0;
    while (start < s.length() && Character.isWhitespace(s.charAt(start))) start++;
    if (start >= s.length()) return "?";
    int cp = s.codePointAt(start);
    if (cp >= 0xD800 && cp <= 0xDFFF) return "?";
    String one = new String(Character.toChars(cp));
    if (Character.isLetter(cp) && cp <= 0xFFFF) return one.toUpperCase(Locale.ROOT);
    return one;
  }

  private static int appColor(String pkg) {
    int hash = pkg == null ? 0 : pkg.hashCode();
    float hue = ((hash % 360) + 360) % 360;
    return Color.HSVToColor(new float[]{hue, 0.55f, 0.72f});
  }
}
