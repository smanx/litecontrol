package top.saymzx.easycontrol.app.console;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 控制台二叉分割树操作：查找 / 插入 / 移除 / 添加落位预览计算。 */
public final class ConsoleTree {
  private ConsoleTree() {}

  public static ConsoleNode findLeaf(ConsoleNode n, String uid) {
    if (n == null || uid == null) return null;
    if (n.isLeaf()) return uid.equals(n.uid) ? n : null;
    ConsoleNode r = findLeaf(n.a, uid);
    return r != null ? r : findLeaf(n.b, uid);
  }

  public static ConsoleNode firstLeaf(ConsoleNode n) {
    if (n == null) return null;
    if (n.isLeaf()) return n;
    ConsoleNode r = firstLeaf(n.a);
    return r != null ? r : firstLeaf(n.b);
  }

  public static int countLeaves(ConsoleNode n) {
    if (n == null) return 0;
    if (n.isLeaf()) return 1;
    return countLeaves(n.a) + countLeaves(n.b);
  }

  public static void collect(ConsoleNode n, List<ConsoleNode> out) {
    if (n == null) return;
    if (n.isLeaf()) {
      out.add(n);
      return;
    }
    collect(n.a, out);
    collect(n.b, out);
  }

  /**
   * 把 newLeaf 插到 targetUid 所在窗格旁：dir=DIR_V 左右 / DIR_H 上下；side=0 放在前（左/上）/1 放在后（右/下）。
   * 返回新的根节点。
   */
  public static ConsoleNode insertLeaf(ConsoleNode root, ConsoleNode newLeaf, String targetUid,
                                      int dir, int side, String newSplitId) {
    if (root == null) return newLeaf;
    ConsoleNode target = findLeaf(root, targetUid);
    if (target == null) target = firstLeaf(root);
    if (target == null) return newLeaf;
    ConsoleNode pair = ConsoleNode.split(newSplitId, dir, 0.5f,
      side == 0 ? newLeaf : target, side == 0 ? target : newLeaf);
    if (root == target) return pair;
    replaceIn(root, target, pair);
    return root;
  }

  private static boolean replaceIn(ConsoleNode node, ConsoleNode target, ConsoleNode repl) {
    if (node == null || node.isLeaf()) return false;
    if (node.a == target) {
      node.a = repl;
      return true;
    }
    if (node.b == target) {
      node.b = repl;
      return true;
    }
    return replaceIn(node.a, target, repl) || replaceIn(node.b, target, repl);
  }

  /** 移除叶子：父节点由兄弟顶替；若树只剩该叶子则返回 null。 */
  public static ConsoleNode removeLeaf(ConsoleNode root, String uid) {
    if (root == null || uid == null) return root;
    if (root.isLeaf()) return uid.equals(root.uid) ? null : root;
    return removeIn(root, uid);
  }

  private static ConsoleNode removeIn(ConsoleNode node, String uid) {
    if (node == null || node.isLeaf()) return node;
    if (node.a != null && node.a.isLeaf() && uid.equals(node.a.uid)) return node.b;
    if (node.b != null && node.b.isLeaf() && uid.equals(node.b.uid)) return node.a;
    node.a = removeIn(node.a, uid);
    node.b = removeIn(node.b, uid);
    return node;
  }

  public static final class OtherCell {
    public String uid;
    public String appName;
    public ConsoleLayout.Rect rect;
  }

  public static final class Preview {
    public ConsoleLayout.Rect oldRect;
    public ConsoleLayout.Rect newRect;
    public String targetUid;
    public String targetAppName;
    public int dir;
    public int side;
    public final List<OtherCell> others = new ArrayList<>();
  }

  /** 计算添加落位预览：oldRect=目标窗格保留半格（蓝），newRect=新窗口半格（橙），others=未选中窗格（灰）。 */
  public static Preview computePreview(ConsoleNode root, Map<String, ConsoleLayout.Rect> rects,
                                       String targetUid, int dir, int side, int W, int H) {
    Preview p = new Preview();
    p.dir = dir;
    p.side = side;
    if (root == null) {
      ConsoleLayout.Rect full = new ConsoleLayout.Rect();
      full.set(0, 0, Math.max(1, W), Math.max(1, H));
      p.newRect = full;
      p.oldRect = null;
      return p;
    }
    ConsoleNode target = findLeaf(root, targetUid);
    if (target == null) target = firstLeaf(root);
    if (target == null) return p;
    p.targetUid = target.uid;
    p.targetAppName = target.appName;
    ConsoleLayout.Rect tr = rects.get(target.uid);
    if (tr == null) {
      tr = new ConsoleLayout.Rect();
      tr.set(0, 0, Math.max(1, W), Math.max(1, H));
    }
    boolean before = side == 0;
    ConsoleLayout.Rect oldR = new ConsoleLayout.Rect();
    ConsoleLayout.Rect newR = new ConsoleLayout.Rect();
    if (dir == ConsoleNode.DIR_V) {
      int half = Math.max(1, tr.w / 2);
      int rest = Math.max(1, tr.w - half);
      if (before) {
        newR.set(tr.x, tr.y, half, tr.h);
        oldR.set(tr.x + half, tr.y, rest, tr.h);
      } else {
        oldR.set(tr.x, tr.y, half, tr.h);
        newR.set(tr.x + half, tr.y, rest, tr.h);
      }
    } else {
      int half = Math.max(1, tr.h / 2);
      int rest = Math.max(1, tr.h - half);
      if (before) {
        newR.set(tr.x, tr.y, tr.w, half);
        oldR.set(tr.x, tr.y + half, tr.w, rest);
      } else {
        oldR.set(tr.x, tr.y, tr.w, half);
        newR.set(tr.x, tr.y + half, tr.w, rest);
      }
    }
    p.oldRect = oldR;
    p.newRect = newR;
    List<ConsoleNode> all = new ArrayList<>();
    collect(root, all);
    for (ConsoleNode l : all) {
      if (target.uid.equals(l.uid)) continue;
      OtherCell oc = new OtherCell();
      oc.uid = l.uid;
      oc.appName = l.appName;
      ConsoleLayout.Rect r = rects.get(l.uid);
      if (r != null) {
        ConsoleLayout.Rect c = new ConsoleLayout.Rect();
        c.set(r.x, r.y, r.w, r.h);
        oc.rect = c;
      }
      p.others.add(oc);
    }
    return p;
  }
}
