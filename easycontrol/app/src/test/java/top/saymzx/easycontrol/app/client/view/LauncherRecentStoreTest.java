package top.saymzx.easycontrol.app.client.view;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import top.saymzx.easycontrol.app.client.view.LauncherRecentStore.RecentCard;
import top.saymzx.easycontrol.app.helper.LauncherBridge;

public class LauncherRecentStoreTest {
  private static List<String> pkgs(List<RecentCard> list) {
    List<String> out = new ArrayList<>();
    for (RecentCard c : list) out.add(c.pkg);
    return out;
  }

  @Test
  public void bumpOrdersOldestLeftNewestRightAndMovesSelectedToRight() {
    List<RecentCard> list = new ArrayList<>();
    LauncherRecentStore.bump(list, "a", "A");
    LauncherRecentStore.bump(list, "b", "B");
    assertEquals(Arrays.asList("a", "b"), pkgs(list));

    // 选中 B 后 B 仍在最右；选中 A 后 A 移到最右
    LauncherRecentStore.bump(list, "b", "B");
    assertEquals(Arrays.asList("a", "b"), pkgs(list));
    LauncherRecentStore.bump(list, "a", "A");
    assertEquals(Arrays.asList("b", "a"), pkgs(list));
  }

  @Test
  public void bumpDropsOldestLeftCardWhenOverLimit() {
    List<RecentCard> list = new ArrayList<>();
    for (int i = 0; i < 35; i++) LauncherRecentStore.bump(list, "p" + i, "P" + i);
    assertEquals(30, list.size());
    assertEquals("p5", list.get(0).pkg);
    assertEquals("p34", list.get(list.size() - 1).pkg);
  }

  @Test
  public void mergeRemoteOrdersInitialMruListOldestLeftNewestRight() {
    List<RecentCard> list = new ArrayList<>();
    // 远端按最近使用在前返回 [c, b, a]，落到卡片列表应为 [a, b, c]
    LauncherRecentStore.mergeRemote(list, Arrays.asList(
      new LauncherBridge.TaskItem(103, "c"),
      new LauncherBridge.TaskItem(102, "b"),
      new LauncherBridge.TaskItem(101, "a")
    ), null);
    assertEquals(Arrays.asList("a", "b", "c"), pkgs(list));
  }

  @Test
  public void mergeRemoteKeepsLocalOrderAndBackfillsTaskId() {
    List<RecentCard> list = new ArrayList<>();
    LauncherRecentStore.bump(list, "a", "A");
    LauncherRecentStore.bump(list, "b", "B");
    LauncherRecentStore.mergeRemote(list, Arrays.asList(
      new LauncherBridge.TaskItem(101, "b"),
      new LauncherBridge.TaskItem(102, "a"),
      new LauncherBridge.TaskItem(103, "c")
    ), null);
    // 已存在卡片顺序不被远端列表重排；本地未打开过的 c 放到已打开应用左侧，不抢当前应用的最右位置
    assertEquals(Arrays.asList("c", "a", "b"), pkgs(list));
    assertEquals(102, list.get(1).taskId);
    assertEquals(101, list.get(2).taskId);
    assertEquals(103, list.get(0).taskId);
  }

  private static LauncherBridge.TaskItem task(int id, String pkg, String label) {
    return new LauncherBridge.TaskItem(id, pkg, pkg + ".MainActivity", label);
  }

  private static int countPkg(List<RecentCard> list, String pkg) {
    int n = 0;
    for (RecentCard c : list) if (pkg.equals(c.pkg)) n++;
    return n;
  }

  @Test
  public void mergeRemoteKeepsMultipleTasksOfSamePackage() {
    List<RecentCard> list = new ArrayList<>();
    // 远端 MRU：同包任务 202 比 201 更新，另外还有一个其它应用 300
    LauncherRecentStore.mergeRemote(list, Arrays.asList(
      task(201, "vmos", "虚拟机A"),
      task(202, "vmos", "虚拟机B"),
      task(300, "other", "其它")
    ), null);
    assertEquals(3, list.size());
    assertEquals(2, countPkg(list, "vmos"));
    // 远端 MRU 为 [201, 202, 300]（201 最新，300 最旧），卡片左旧右新应为 [300, 202, 201]
    assertEquals(300, list.get(0).taskId);
    assertEquals(202, list.get(1).taskId);
    assertEquals(201, list.get(2).taskId);

    // 再次对账不合并、不重复
    LauncherRecentStore.mergeRemote(list, Arrays.asList(
      task(201, "vmos", "虚拟机A"), task(202, "vmos", "虚拟机B"), task(300, "other", "其它")
    ), null);
    assertEquals(3, list.size());
    assertEquals(2, countPkg(list, "vmos"));
  }

  @Test
  public void bumpTaskOnlyReordersSelectedTaskWithoutMergingSibling() {
    List<RecentCard> list = new ArrayList<>();
    LauncherRecentStore.mergeRemote(list, Arrays.asList(
      task(201, "vmos", "A"), task(202, "vmos", "B")
    ), null);
    assertEquals(2, list.size());
    RecentCard card201 = null;
    for (RecentCard c : list) if (c.taskId == 201) card201 = c;
    // 先把较旧的 202 点一下让它排到最右，再点 201 确认只移动 201
    RecentCard card202 = null;
    for (RecentCard c : list) if (c.taskId == 202) card202 = c;
    LauncherRecentStore.bumpTask(list, card202);
    assertEquals(201, list.get(0).taskId);
    assertEquals(202, list.get(1).taskId);
    LauncherRecentStore.bumpTask(list, card201);
    assertEquals(2, list.size());
    assertEquals(202, list.get(0).taskId);
    assertEquals(201, list.get(1).taskId);
    assertEquals(true, list.get(1).lastOpenAt > 0);
  }

  @Test
  public void deadTaskDemotesToHistoryOrRemovedWhenNeverOpened() {
    List<RecentCard> list = new ArrayList<>();
    LauncherRecentStore.mergeRemote(list, Arrays.asList(
      task(201, "vmos", "A"), task(202, "vmos", "B")
    ), null);
    // 201 被打开过（有历史点击时间），202 只是远端同步来的
    RecentCard c201 = null;
    for (RecentCard c : list) if (c.taskId == 201) c201 = c;
    LauncherRecentStore.bumpTask(list, c201); // 201 移到末尾且 lastOpenAt > 0
    // 远端两个任务都消失：201 保留为 taskId=-1 的历史卡（点击走包名兜底），202 被清理
    LauncherRecentStore.mergeRemote(list, new ArrayList<LauncherBridge.TaskItem>(), null);
    assertEquals(1, list.size());
    assertEquals("vmos", list.get(0).pkg);
    assertEquals(-1, list.get(0).taskId);
  }
}
