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
}
