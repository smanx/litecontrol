package top.saymzx.easycontrol.app.client.view;

import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import top.saymzx.easycontrol.app.helper.LauncherBridge;

/**
 * 远端启动器会话的共享多任务卡片列表与屏幕快照仓库（按被控 originUuid 复用同一实例）。
 * 全屏 RemoteLauncherActivity 与切出后的小窗 LauncherSmallPanels 读写同一份数据，来回切换列表与截图绝不漂移。
 * 卡片身份以系统 taskId 为准：同一 App 的多个独立任务各自保留一张卡片，不互相合并。
 */
public final class LauncherRecentStore {
  public static final class RecentCard {
    public String pkg;
    public String name;
    public String taskLabel = "";
    public int taskId = -1;
    public long lastOpenAt = 0L;

    /** 截图缓存 key：有 taskId 用任务级 key，避免同包不同任务共用一张缩略图。 */
    public String snapKey() {
      return taskId > 0 ? "t" + taskId : pkg;
    }

    /**
     * 卡片预览角标副标题：同包存在多个任务时显示页面标题（若有）与 #taskId 以便区分；
     * 单任务仅当页面标题与 App 名不同时显示页面标题。返回空串表示不显示角标。
     */
    public String subtitleText(int samePkgCount) {
      String lbl = taskLabel != null ? taskLabel.trim() : "";
      boolean hasDiffLabel = !lbl.isEmpty() && !lbl.equals(name);
      if (samePkgCount <= 1) return hasDiffLabel ? lbl : "";
      StringBuilder sb = new StringBuilder();
      if (hasDiffLabel) sb.append(lbl).append(" · ");
      if (taskId > 0) sb.append('#').append(taskId);
      return sb.toString();
    }
  }

  private static final ConcurrentHashMap<String, List<RecentCard>> LISTS = new ConcurrentHashMap<>();
  private static final ConcurrentHashMap<String, Map<String, Bitmap>> SNAPS = new ConcurrentHashMap<>();

  private LauncherRecentStore() {}

  public static List<RecentCard> cards(String originUuid) {
    List<RecentCard> l = LISTS.get(originUuid);
    if (l == null) {
      l = Collections.synchronizedList(new ArrayList<>());
      List<RecentCard> prev = LISTS.putIfAbsent(originUuid, l);
      if (prev != null) l = prev;
    }
    return l;
  }

  public static Map<String, Bitmap> snaps(String originUuid) {
    Map<String, Bitmap> m = SNAPS.get(originUuid);
    if (m == null) {
      m = Collections.synchronizedMap(new HashMap<>());
      Map<String, Bitmap> prev = SNAPS.putIfAbsent(originUuid, m);
      if (prev != null) m = prev;
    }
    return m;
  }

  /**
   * 从应用列表/桌面图标启动 App：按包恢复最近任务，因此只把该包现有的一张卡片移到最右，没有才新建。
   * 越新打开/刚选中的应用越靠右；超出上限时移除最左侧最早打开的卡片。
   */
  public static void bump(List<RecentCard> list, String pkg, String name) {
    synchronized (list) {
      for (int i = 0; i < list.size(); i++) {
        if (pkg.equals(list.get(i).pkg)) {
          RecentCard old = list.remove(i);
          old.name = name != null ? name : old.name;
          old.lastOpenAt = System.currentTimeMillis();
          list.add(old);
          trimLimit(list);
          return;
        }
      }
      RecentCard c = new RecentCard();
      c.pkg = pkg;
      c.name = name != null ? name : pkg;
      c.lastOpenAt = System.currentTimeMillis();
      list.add(c);
      trimLimit(list);
    }
  }

  /** 点击具体多任务卡片：按 taskId 只移动被点的那张卡，绝不合并同包的其它任务卡片。 */
  public static void bumpTask(List<RecentCard> list, RecentCard card) {
    if (card == null) return;
    if (card.taskId <= 0) {
      bump(list, card.pkg, card.name);
      return;
    }
    synchronized (list) {
      for (int i = 0; i < list.size(); i++) {
        RecentCard c = list.get(i);
        if (c.taskId == card.taskId) {
          list.remove(i);
          c.name = card.name != null ? card.name : c.name;
          c.taskLabel = card.taskLabel != null ? card.taskLabel : c.taskLabel;
          c.lastOpenAt = System.currentTimeMillis();
          list.add(c);
          trimLimit(list);
          return;
        }
      }
      // 极端情况下列表里还没这张卡（如刚被对账移除），直接按 taskId 补入末尾
      card.lastOpenAt = System.currentTimeMillis();
      list.add(card);
      trimLimit(list);
    }
  }

  private static void trimLimit(List<RecentCard> list) {
    while (list.size() > 30) list.remove(0);
  }

  /**
   * 与远端存活任务对账：
   * 1) 先按 taskId 精确匹配已有卡片；taskId 已不在远端的本地历史卡片降级为 taskId=-1（点击时走包名恢复兜底）。
   * 2) 未匹配 taskId 的卡片再按包名认领尚未被占用的远端任务（每个远端 taskId 只被一张卡认领）。
   * 3) 剩余未认领的远端任务作为新卡片插入到本地已打开历史左侧，保持左旧右新（MRU 最新在最右）。
   * 远端未出现且从未本地打开过的纯远端旧卡片（lastOpenAt=0）会被清理。
   */
  public static void mergeRemote(List<RecentCard> list, List<LauncherBridge.TaskItem> remoteTasks,
                                 Map<String, String> namesByPkg) {
    if (remoteTasks == null) return;
    synchronized (list) {
      List<LauncherBridge.TaskItem> tasks = new ArrayList<>();
      for (LauncherBridge.TaskItem t : remoteTasks) {
        if (t != null && t.taskId > 0 && t.pkg != null) tasks.add(t);
      }
      boolean[] taskUsed = new boolean[tasks.size()];
      boolean[] cardMatched = new boolean[list.size()];

      // Pass 1: taskId 精确匹配
      for (int i = 0; i < list.size(); i++) {
        RecentCard c = list.get(i);
        if (c.taskId <= 0) continue;
        for (int j = 0; j < tasks.size(); j++) {
          if (taskUsed[j]) continue;
          LauncherBridge.TaskItem t = tasks.get(j);
          if (c.taskId == t.taskId) {
            updateCardFromTask(c, t, namesByPkg);
            taskUsed[j] = true;
            cardMatched[i] = true;
            break;
          }
        }
        if (!cardMatched[i]) c.taskId = -1; // 原任务已不在该虚拟屏上
      }

      // Pass 2: 尚未认领任务的卡片按 pkg 认领一个空闲远端任务（按远端 MRU 顺序优先认领最近任务）
      for (int i = 0; i < list.size(); i++) {
        if (cardMatched[i]) continue;
        RecentCard c = list.get(i);
        for (int j = 0; j < tasks.size(); j++) {
          if (taskUsed[j]) continue;
          LauncherBridge.TaskItem t = tasks.get(j);
          if (c.pkg.equals(t.pkg)) {
            updateCardFromTask(c, t, namesByPkg);
            taskUsed[j] = true;
            cardMatched[i] = true;
            break;
          }
        }
      }

      // 清理从未在本地打开过的失效纯远端卡片
      for (int i = list.size() - 1; i >= 0; i--) {
        if (!cardMatched[i] && list.get(i).lastOpenAt <= 0L) list.remove(i);
      }

      // Step 3: 追加剩余远端新任务（倒序遍历 MRU，使旧任务在左、新任务在右）
      for (int ti = tasks.size() - 1; ti >= 0; ti--) {
        if (taskUsed[ti]) continue;
        LauncherBridge.TaskItem t = tasks.get(ti);
        RecentCard c = new RecentCard();
        c.pkg = t.pkg;
        String known = namesByPkg != null ? namesByPkg.get(t.pkg) : null;
        c.name = known != null ? known : t.pkg;
        c.taskLabel = t.label != null ? t.label : "";
        c.taskId = t.taskId;
        c.lastOpenAt = 0L;
        int insertAt = 0;
        while (insertAt < list.size() && list.get(insertAt).lastOpenAt <= 0L) insertAt++;
        list.add(insertAt, c);
      }
    }
  }

  private static void updateCardFromTask(RecentCard c, LauncherBridge.TaskItem t, Map<String, String> namesByPkg) {
    c.taskId = t.taskId;
    c.pkg = t.pkg;
    String known = namesByPkg != null ? namesByPkg.get(t.pkg) : null;
    if (known != null) c.name = known;
    else if (c.name == null) c.name = t.pkg;
    c.taskLabel = t.label != null ? t.label : "";
  }
}
