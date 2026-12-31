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

  /** 越新打开/刚选中的应用越靠右（最右为当前应用）；超出上限时移除最左侧最早打开的卡片。 */
  public static void bump(List<RecentCard> list, String pkg, String name) {
    synchronized (list) {
      for (int i = 0; i < list.size(); i++) {
        if (pkg.equals(list.get(i).pkg)) {
          RecentCard old = list.remove(i);
          old.name = name != null ? name : old.name;
          old.lastOpenAt = System.currentTimeMillis();
          list.add(old);
          return;
        }
      }
      RecentCard c = new RecentCard();
      c.pkg = pkg;
      c.name = name != null ? name : pkg;
      c.lastOpenAt = System.currentTimeMillis();
      list.add(c);
      while (list.size() > 30) list.remove(0);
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
      // 远端列表为最近使用在前（MRU）。本地未打开过的任务（lastOpenAt=0）倒序插入到已按时间打开的应用左侧，
      // 使它们同样满足左旧右新，且不会把当前/最近打开的应用从最右挤走。
      for (int ti = remoteTasks.size() - 1; ti >= 0; ti--) {
        LauncherBridge.TaskItem t = remoteTasks.get(ti);
        boolean exists = false;
        for (RecentCard c : list) if (c.pkg.equals(t.pkg)) { exists = true; break; }
        if (!exists) {
          RecentCard c = new RecentCard();
          c.pkg = t.pkg;
          String known = namesByPkg != null ? namesByPkg.get(t.pkg) : null;
          c.name = known != null ? known : t.pkg;
          c.taskId = t.taskId;
          c.lastOpenAt = 0L;
          int insertAt = 0;
          while (insertAt < list.size() && list.get(insertAt).lastOpenAt <= 0L) insertAt++;
          list.add(insertAt, c);
        }
      }
    }
  }
}
