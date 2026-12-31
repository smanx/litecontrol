package top.saymzx.easycontrol.app.console;

import java.util.List;
import java.util.Map;

/** 控制台二叉分割树布局计算：任何比例下所有叶子矩形严格铺满画布（面积覆盖率 1.0）。 */
public final class ConsoleLayout {
  private ConsoleLayout() {}

  public static final class Rect {
    public int x, y, w, h;

    public void set(int x, int y, int w, int h) {
      this.x = x;
      this.y = y;
      this.w = w;
      this.h = h;
    }
  }

  public static final class Divider {
    public ConsoleNode node;
    public int dir;
    public int cx, cy;       // 分割线中点（垂直分割线 x=cx；水平分割线 y=cy）
    public int len;          // 分割线长度
    public int span;         // 可拖动跨度（垂直分割为区域宽度，水平分割为区域高度）
    public int regionX, regionY, regionW, regionH;
  }

  public static void compute(ConsoleNode root, int W, int H,
                             Map<String, Rect> rects, List<Divider> divs, List<ConsoleNode> leaves,
                             int minPane) {
    rects.clear();
    divs.clear();
    leaves.clear();
    if (root == null || W <= 0 || H <= 0) return;
    walk(root, 0, 0, W, H, rects, divs, leaves, Math.max(1, minPane));
  }

  private static void walk(ConsoleNode node, int x, int y, int w, int h,
                           Map<String, Rect> rects, List<Divider> divs, List<ConsoleNode> leaves,
                           int minPane) {
    if (node == null) return;
    if (node.isLeaf()) {
      Rect r = new Rect();
      r.set(x, y, w, h);
      rects.put(node.uid, r);
      leaves.add(node);
      return;
    }
    if (node.dir == ConsoleNode.DIR_V) {
      int min = Math.min(minPane, Math.max(1, w / 2));
      int sw = clamp(Math.round(w * node.ratio), min, Math.max(min, w - min));
      Divider d = new Divider();
      d.node = node;
      d.dir = ConsoleNode.DIR_V;
      d.cx = x + sw;
      d.cy = y;
      d.len = h;
      d.span = w;
      d.regionX = x;
      d.regionY = y;
      d.regionW = w;
      d.regionH = h;
      divs.add(d);
      walk(node.a, x, y, sw, h, rects, divs, leaves, minPane);
      walk(node.b, x + sw, y, w - sw, h, rects, divs, leaves, minPane);
    } else {
      int min = Math.min(minPane, Math.max(1, h / 2));
      int sh = clamp(Math.round(h * node.ratio), min, Math.max(min, h - min));
      Divider d = new Divider();
      d.node = node;
      d.dir = ConsoleNode.DIR_H;
      d.cx = x;
      d.cy = y + sh;
      d.len = w;
      d.span = h;
      d.regionX = x;
      d.regionY = y;
      d.regionW = w;
      d.regionH = h;
      divs.add(d);
      walk(node.a, x, y, w, sh, rects, divs, leaves, minPane);
      walk(node.b, x, y + sh, w, h - sh, rects, divs, leaves, minPane);
    }
  }

  private static int clamp(int v, int min, int max) {
    if (max < min) return min;
    return Math.max(min, Math.min(v, max));
  }
}
