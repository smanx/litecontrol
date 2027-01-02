package top.saymzx.easycontrol.app.helper;

import android.content.Context;
import android.os.PowerManager;

import java.util.HashMap;
import java.util.Map;

import top.saymzx.easycontrol.app.entity.AppData;

/**
 * 本机屏幕常亮策略管理：按投屏视图模式（全屏/悬浮小窗）应用配置。
 * - 配置为"一直亮"：持有 SCREEN_BRIGHT_WAKE_LOCK，屏幕持续常亮
 * - 配置为"超时"：持有带超时的 WakeLock，用户无操作超过设定秒数后自动释放，屏幕交还系统超时息屏
 * 各视图按 owner 独立登记/注销，互不释放对方的锁；全部退出后立即释放，不影响普通页面息屏。
 */
public final class ScreenOnManager {
  public static final int MODE_FULL = 0;
  public static final int MODE_SMALL = 1;

  private static final class Holder {
    boolean keepOn;
    int timeoutSec;
  }

  private static final Map<Object, Holder> holders = new HashMap<>();
  private static PowerManager.WakeLock wakeLock = null;
  private static boolean wakeLockKeep = false;
  private static final Object lock = new Object();

  private ScreenOnManager() {}

  // 视图进入或回到前台时调用
  public static void start(Object owner, int mode) {
    if (owner == null) return;
    synchronized (lock) {
      Holder h = new Holder();
      h.keepOn = AppData.setting.getScreenOn(mode);
      h.timeoutSec = AppData.setting.getScreenOnTimeout(mode);
      holders.put(owner, h);
      applyLocked(true);
    }
  }

  // 用户触摸时调用：重置超时计时（仅超时模式需要）
  public static void touch(Object owner) {
    synchronized (lock) {
      Holder h = holders.get(owner);
      if (h == null || h.keepOn) return;
      applyLocked(true);
    }
  }

  // 视图退出/隐藏时调用：只注销自己的常亮需求
  public static void release(Object owner) {
    if (owner == null) return;
    synchronized (lock) {
      holders.remove(owner);
      applyLocked(false);
    }
  }

  private static void applyLocked(boolean renewTimeout) {
    if (holders.isEmpty()) {
      releaseLockLocked();
      return;
    }
    boolean anyKeep = false;
    int maxTimeoutSec = 0;
    for (Holder h : holders.values()) {
      if (h.keepOn) anyKeep = true;
      else if (h.timeoutSec > maxTimeoutSec) maxTimeoutSec = h.timeoutSec;
    }
    if (wakeLock != null && wakeLock.isHeld() && wakeLockKeep == anyKeep) {
      if (anyKeep || !renewTimeout) return;
    }
    releaseLockLocked();
    try {
      PowerManager pm = (PowerManager) AppData.applicationContext.getSystemService(Context.POWER_SERVICE);
      if (pm == null) return;
      int level = PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP;
      wakeLock = pm.newWakeLock(level, "easycontrol:screen_on");
      wakeLock.setReferenceCounted(false);
      if (anyKeep) wakeLock.acquire();
      else wakeLock.acquire(Math.max(10L, maxTimeoutSec) * 1000L);
      wakeLockKeep = anyKeep;
    } catch (Exception e) {
      AppLog.ignored(e);
      wakeLock = null;
    }
  }

  private static void releaseLockLocked() {
    try {
      if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    } catch (Exception ignored) {}
    wakeLock = null;
  }
}
