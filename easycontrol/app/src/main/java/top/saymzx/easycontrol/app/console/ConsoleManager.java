package top.saymzx.easycontrol.app.console;

import java.util.ArrayList;
import java.util.List;

/** 控制台运行时单例：跨 Activity 重建保留当前画布结构与后台（已移出画布）会话。 */
public final class ConsoleManager {
  private static ConsoleManager instance;

  public ConsoleNode root;
  public String activeUid;
  public ConsoleNode closedBackup;
  public String closedBackupActive;
  public String currentPresetId;
  public String currentPresetName;
  /** 画布显示缩放比例（百分比，默认 100），直接影响各窗格投屏的虚拟屏 PPI，并随画布保存。 */
  public int scalePct = 100;
  /** 确认退出工作画布时暂存的上次画布结构（仅含结构/比例/应用与设备绑定，下一次进入控制台时自动重建）。 */
  public ConsoleNode lastExitTree;
  /** 拖动分隔棒时是否实时下发新分辨率（节流 180ms，松手补发最终值）。 */
  public volatile boolean liveResize = true;
  /** 贴边按钮停靠侧：0=左侧，1=右侧。 */
  public int dockSide = 1;
  /** 贴边按钮纵向位置比例（0~1），-1 表示尚未设置（使用默认位置）。 */
  public float dockYRatio = -1f;
  public final List<BgSession> background = new ArrayList<>();

  private int uidSeq = 0;
  private int idSeq = 0;

  public static synchronized ConsoleManager get() {
    if (instance == null) instance = new ConsoleManager();
    return instance;
  }

  public String newUid() {
    return "t" + (++uidSeq);
  }

  public String newId() {
    return "n" + (++idSeq);
  }

  /** 已移出画布但投屏仍在后台运行的会话（保留原 sessionUuid，可被重新收编）。 */
  public static final class BgSession {
    public String sessionUuid;
    public String pkg;
    public String appName;
    public String deviceUuid;
    public String deviceName;
    public int resW, resH;
  }
}
