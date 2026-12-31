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

  private AppLog() {}

  public static void ignored(Throwable t) {
    if (t == null) return;
    try {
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
    } catch (Throwable ignored) {
    }
  }
}
