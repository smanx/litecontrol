package top.saymzx.easycontrol.app.console;

/**
 * 控制台二叉分割树节点：
 * 叶子 = 一路独立的 flex 虚拟屏（单应用投屏），内部节点 = 左右/上下分割并保存比例。
 */
public class ConsoleNode {
  public static final int TYPE_LEAF = 0;
  public static final int TYPE_SPLIT = 1;
  public static final int DIR_V = 0; // 左右分割
  public static final int DIR_H = 1; // 上下分割

  public int type;
  public String id;

  // ===== 叶子字段 =====
  public String uid;
  public String pkg;
  public String appName;
  public String deviceUuid;
  public String deviceName;

  // ===== 分割字段 =====
  public int dir;
  public float ratio = 0.5f;
  public ConsoleNode a, b;

  // ===== 运行时字段（不持久化） =====
  public String sessionUuid;
  public boolean offline;
  public boolean loading;
  public boolean failed;
  public int resW, resH;     // 当前下发给远端的虚拟屏分辨率
  public int dpi;            // 当前下发/初始化的虚拟屏密度
  public int paneW, paneH;   // 当前 SurfaceView 所在窗格像素尺寸

  public boolean isLeaf() {
    return type == TYPE_LEAF;
  }

  public static ConsoleNode leaf(String uid, String id, String pkg, String appName, String deviceUuid, String deviceName) {
    ConsoleNode n = new ConsoleNode();
    n.type = TYPE_LEAF;
    n.uid = uid;
    n.id = id;
    n.pkg = pkg;
    n.appName = appName;
    n.deviceUuid = deviceUuid;
    n.deviceName = deviceName;
    return n;
  }

  public static ConsoleNode split(String id, int dir, float ratio, ConsoleNode a, ConsoleNode b) {
    ConsoleNode n = new ConsoleNode();
    n.type = TYPE_SPLIT;
    n.id = id;
    n.dir = dir;
    n.ratio = ratio;
    n.a = a;
    n.b = b;
    return n;
  }
}
