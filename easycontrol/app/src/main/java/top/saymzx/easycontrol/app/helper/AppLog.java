package top.saymzx.easycontrol.app.helper;

import android.util.Log;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 统一限流日志：给大量“忽略异常”的兜底 catch 补上最小上下文，
 * 同一调用点每 60 秒最多输出 3 条，避免异常风暴刷屏。
 */
public final class AppLog {
  private static final String TAG = "Easycontrol";
  private static final long WINDOW_MS = 60_000L;
  private static final int MAX_PER_WINDOW = 3;
  private static final ConcurrentHashMap<String, long[]> RATE = new ConcurrentHashMap<>();
  // 异常风暴下 new Throwable().getStackTrace()（抓栈 fillInStackTrace）本身比打日志更耗 CPU。
  // 先按异常类型做廉价的采样预算（每类每分钟最多抓栈 24 次），风暴期直接零抓栈返回；正常多调用点不受影响。
  private static final long CLASS_BUDGET_WINDOW_MS = 60_000L;
  private static final int MAX_TRACES_PER_CLASS_WINDOW = 24;
  private static final ConcurrentHashMap<String, long[]> CLASS_BUDGET = new ConcurrentHashMap<>();

  private AppLog() {}

  private static boolean allowStackCapture(String clsName) {
    long now = System.currentTimeMillis();
    long[] slot = CLASS_BUDGET.get(clsName);
    if (slot == null) {
      if (CLASS_BUDGET.size() > 256) return false;
      long[] created = {now, 0L};
      long[] prev = CLASS_BUDGET.putIfAbsent(clsName, created);
      slot = prev != null ? prev : created;
    }
    synchronized (slot) {
      if (now - slot[0] >= CLASS_BUDGET_WINDOW_MS) {
        slot[0] = now;
        slot[1] = 0L;
      }
      if (slot[1] >= MAX_TRACES_PER_CLASS_WINDOW) return false;
      slot[1]++;
      return true;
    }
  }

  public static void ignored(Throwable t) {
    if (t == null) return;
    try {
      if (!allowStackCapture(t.getClass().getName())) return;
      StackTraceElement[] trace = new Throwable().getStackTrace();
      StackTraceElement site = trace.length > 2 ? trace[2] : (trace.length > 0 ? trace[trace.length - 1] : null);
      String key = site == null ? "unknown" : site.getClassName() + "." + site.getMethodName() + ":" + site.getLineNumber();
      long now = System.currentTimeMillis();
      long[] slot = RATE.get(key);
      if (slot == null) {
        long[] created = {now, 0L};
        long[] prev = RATE.putIfAbsent(key, created);
        slot = prev != null ? prev : created;
      }
      synchronized (slot) {
        if (now - slot[0] >= WINDOW_MS) {
          slot[0] = now;
          slot[1] = 0L;
        }
        if (slot[1] >= MAX_PER_WINDOW) return;
        slot[1]++;
      }
      Log.w(TAG, "ignored @" + key + ": " + t, t);
      LogManager.w(TAG, "ignored @" + key + ": " + t, t);
    } catch (Throwable ignored) {
    }
  }

  public static void i(String tag, String msg) {
    Log.i(tag, msg);
    LogManager.i(tag, msg);
  }

  public static void w(String tag, String msg) {
    Log.w(tag, msg);
    LogManager.w(tag, msg);
  }

  public static void w(String tag, String msg, Throwable tr) {
    Log.w(tag, msg, tr);
    LogManager.w(tag, msg, tr);
  }

  public static void e(String tag, String msg) {
    Log.e(tag, msg);
    LogManager.e(tag, msg);
  }

  public static void e(String tag, String msg, Throwable tr) {
    Log.e(tag, msg, tr);
    LogManager.e(tag, msg, tr);
  }
}
