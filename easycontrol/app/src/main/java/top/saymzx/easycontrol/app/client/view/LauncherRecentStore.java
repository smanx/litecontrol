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
 */
public final class LauncherRecentStore {
  public static final class RecentCard {
    public String pkg;
    public String name;
    public int taskId = -1;
    public long lastOpenAt = 0L;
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

  /** 与全屏 bumpRecentCard 完全一致的置顶/去重/上限逻辑（不操作任何 View）。 */
  public static void bump(List<RecentCard> list, String pkg, String name) {
    synchronized (list) {
      for (int i = 0; i < list.size(); i++) {
        if (pkg.equals(list.get(i).pkg)) {
          RecentCard old = list.remove(i);
          old.name = name != null ? name : old.name;
          old.lastOpenAt = System.currentTimeMillis();
          list.add(0, old);
          return;
        }
      }
      RecentCard c = new RecentCard();
      c.pkg = pkg;
      c.name = name != null ? name : pkg;
      c.lastOpenAt = System.currentTimeMillis();
      list.add(0, c);
      while (list.size() > 30) list.remove(list.size() - 1);
    }
  }

  /** 与全屏 rebuildRecentCardsFromRemote 完全一致的对账合并逻辑：保留本地卡片，回填 taskId，追加未知远端任务。 */
  public static void mergeRemote(List<RecentCard> list, List<LauncherBridge.TaskItem> remoteTasks,
                                 Map<String, String> namesByPkg) {
    if (remoteTasks == null) return;
    synchronized (list) {
      Map<String, Integer> foundId = new HashMap<>();
      for (LauncherBridge.TaskItem t : remoteTasks) {
        if (!foundId.containsKey(t.pkg)) foundId.put(t.pkg, t.taskId);
      }
      for (RecentCard c : list) {
        Integer rid = foundId.get(c.pkg);
        if (rid != null) c.taskId = rid;
      }
      for (LauncherBridge.TaskItem t : remoteTasks) {
        boolean exists = false;
        for (RecentCard c : list) if (c.pkg.equals(t.pkg)) { exists = true; break; }
        if (!exists) {
          RecentCard c = new RecentCard();
          c.pkg = t.pkg;
          String known = namesByPkg != null ? namesByPkg.get(t.pkg) : null;
          c.name = known != null ? known : t.pkg;
          c.taskId = t.taskId;
          c.lastOpenAt = 0L;
          list.add(c);
        }
      }
    }
  }
}
