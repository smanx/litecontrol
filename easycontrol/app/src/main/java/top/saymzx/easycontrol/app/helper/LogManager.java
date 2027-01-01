package top.saymzx.easycontrol.app.helper;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 应用内持久日志：单线程异步写盘，按配置的最大体积（默认 1MB）滚动截断最旧内容。
 * 不依赖 logcat 权限，只记录本应用主动写入的日志。
 */
public final class LogManager {
  public static final int MIN_SIZE_MB = 1;
  public static final int MAX_SIZE_MB = 50;
  public static final int DEFAULT_SIZE_MB = 1;

  private static final String PREF_NAME = "setting";
  private static final String PREF_SIZE_MB = "logMaxSizeMb";
  private static final Object LOCK = new Object();
  private static final ThreadLocal<SimpleDateFormat> TS_FORMAT = new ThreadLocal<>();

  private static volatile Context appContext;
  private static volatile ExecutorService executor;
  private static volatile int cachedMaxSizeMb = DEFAULT_SIZE_MB;
  private static final java.util.concurrent.atomic.AtomicInteger PENDING_WRITES =
    new java.util.concurrent.atomic.AtomicInteger();
  private static File logFile;

  private LogManager() {}

  public static void init(Context context) {
    if (context == null) return;
    synchronized (LOCK) {
      if (appContext != null && executor != null) return;
      appContext = context.getApplicationContext();
      File dir = new File(appContext.getFilesDir(), "logs");
      if (!dir.exists()) dir.mkdirs();
      logFile = new File(dir, "app.log");
      try {
        cachedMaxSizeMb = clampSizeMb(appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
          .getInt(PREF_SIZE_MB, DEFAULT_SIZE_MB));
      } catch (Exception ignored) {
      }
      executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "app-log-writer");
        t.setDaemon(true);
        return t;
      });
    }
  }

  public static int clampSizeMb(int value) {
    return Math.max(MIN_SIZE_MB, Math.min(MAX_SIZE_MB, value));
  }

  public static int getMaxSizeMb() {
    return cachedMaxSizeMb;
  }

  public static void setMaxSizeMb(int value) {
    final int mb = clampSizeMb(value);
    cachedMaxSizeMb = mb;
    Context ctx = appContext;
    if (ctx != null) {
      ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putInt(PREF_SIZE_MB, mb).apply();
    }
    ExecutorService ex = executor;
    if (ex != null) {
      ex.execute(() -> {
        synchronized (LOCK) {
          trimIfNeeded(mb * 1024L * 1024L);
        }
      });
    }
  }

  public static void i(String tag, String msg) { log("I", tag, msg, null); }
  public static void w(String tag, String msg) { log("W", tag, msg, null); }
  public static void w(String tag, String msg, Throwable t) { log("W", tag, msg, t); }
  public static void e(String tag, String msg) { log("E", tag, msg, null); }
  public static void e(String tag, String msg, Throwable t) { log("E", tag, msg, t); }

  private static void log(String level, String tag, String msg, Throwable t) {
    try {
      if (msg == null) msg = "";
      StringBuilder line = new StringBuilder(128);
      SimpleDateFormat sdf = TS_FORMAT.get();
      if (sdf == null) {
        sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
        TS_FORMAT.set(sdf);
      }
      line.append(sdf.format(new Date())).append(' ').append(level).append('/').append(tag).append(": ").append(msg);
      if (t != null) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        line.append('\n').append(sw);
      }
      if (line.length() > 32000) line.setLength(32000);
      line.append('\n');
      final byte[] bytes = line.toString().getBytes(StandardCharsets.UTF_8);
      writeAsync(bytes);
    } catch (Throwable ignored) {
    }
  }

  private static void writeAsync(byte[] bytes) {
    ExecutorService ex = executor;
    if (ex == null) {
      synchronized (LOCK) {
        appendAndTrim(bytes, getMaxSizeMb() * 1024L * 1024L);
      }
      return;
    }
    // 日志风暴时限制待写任务积压，防止队列无限膨胀占用内存
    if (PENDING_WRITES.get() >= 4000) return;
    PENDING_WRITES.incrementAndGet();
    ex.execute(() -> {
      try {
        synchronized (LOCK) {
          appendAndTrim(bytes, getMaxSizeMb() * 1024L * 1024L);
        }
      } finally {
        PENDING_WRITES.decrementAndGet();
      }
    });
  }

  private static void appendAndTrim(byte[] bytes, long maxBytes) {
    if (logFile == null) return;
    try {
      File parent = logFile.getParentFile();
      if (parent != null && !parent.exists()) parent.mkdirs();
      try (FileOutputStream fos = new FileOutputStream(logFile, true)) {
        fos.write(bytes);
      }
      if (logFile.length() > maxBytes) trimIfNeeded(maxBytes);
    } catch (Throwable ignored) {
    }
  }

  private static void trimIfNeeded(long maxBytes) {
    if (logFile == null) return;
    try {
      long length = logFile.length();
      if (length <= maxBytes || length <= 0) return;
      long keep = Math.max(1024L, (long) (maxBytes * 0.75));
      int keepInt = (int) Math.min(keep, Integer.MAX_VALUE);
      byte[] tail = new byte[keepInt];
      try (FileInputStream fis = new FileInputStream(logFile)) {
        long skip = length - keepInt;
        while (skip > 0) {
          long n = fis.skip(skip);
          if (n <= 0) { if (fis.read() < 0) break; n = 1; }
          skip -= n;
        }
        int off = 0;
        while (off < keepInt) {
          int n = fis.read(tail, off, keepInt - off);
          if (n < 0) break;
          off += n;
        }
      }
      int start = 0;
      while (start < tail.length && tail[start] != '\n') start++;
      if (start < tail.length) start++;
      else start = 0;
      try (FileOutputStream fos = new FileOutputStream(logFile, false)) {
        fos.write(tail, start, tail.length - start);
      }
    } catch (Throwable ignored) {
    }
  }

  public static long getSizeBytes() {
    if (logFile == null) return 0L;
    ExecutorService ex = executor;
    if (ex == null) {
      synchronized (LOCK) { return logFile.length(); }
    }
    try {
      Future<Long> f = ex.submit(() -> {
        synchronized (LOCK) {
          if (logFile != null) trimIfNeeded(getMaxSizeMb() * 1024L * 1024L);
          return logFile == null ? 0L : logFile.length();
        }
      });
      return f.get(5, TimeUnit.SECONDS);
    } catch (Exception ignored) {
      return logFile.length();
    }
  }

  public static String readAll() {
    ExecutorService ex = executor;
    if (ex == null) {
      synchronized (LOCK) { return readAllLocked(); }
    }
    try {
      Future<String> f = ex.submit(() -> {
        synchronized (LOCK) {
          if (logFile != null) trimIfNeeded(getMaxSizeMb() * 1024L * 1024L);
          return readAllLocked();
        }
      });
      return f.get(15, TimeUnit.SECONDS);
    } catch (Exception ignored) {
      return "";
    }
  }

  /** 读取日志末尾指定字节数（按行对齐，避免截断半行/半个 UTF-8 字符）。 */
  public static String readTailBytes(int maxBytes) {
    if (maxBytes <= 0) return "";
    ExecutorService ex = executor;
    if (ex == null) {
      synchronized (LOCK) { return readTailBytesLocked(maxBytes); }
    }
    try {
      Future<String> f = ex.submit(() -> {
        synchronized (LOCK) {
          if (logFile != null) trimIfNeeded(getMaxSizeMb() * 1024L * 1024L);
          return readTailBytesLocked(maxBytes);
        }
      });
      return f.get(15, TimeUnit.SECONDS);
    } catch (Exception ignored) {
      return "";
    }
  }

  private static String readTailBytesLocked(int maxBytes) {
    if (logFile == null || !logFile.isFile()) return "";
    long len = logFile.length();
    if (len <= 0) return "";
    int take = (int) Math.min(len, maxBytes);
    byte[] tail = new byte[take];
    try (FileInputStream fis = new FileInputStream(logFile)) {
      long skip = len - take;
      while (skip > 0) {
        long n = fis.skip(skip);
        if (n <= 0) { if (fis.read() < 0) break; n = 1; }
        skip -= n;
      }
      int off = 0;
      while (off < take) {
        int n = fis.read(tail, off, take - off);
        if (n < 0) break;
        off += n;
      }
      int start = 0;
      if (take < len) {
        while (start < take && tail[start] != '\n') start++;
        if (start < take) start++;
        else start = 0;
      }
      return new String(tail, start, take - start, StandardCharsets.UTF_8);
    } catch (IOException e) {
      return "";
    }
  }

  private static String readAllLocked() {
    if (logFile == null || !logFile.isFile()) return "";
    try (FileInputStream fis = new FileInputStream(logFile)) {
      ByteArrayOutputStream bos = new ByteArrayOutputStream();
      byte[] buf = new byte[8192];
      int n;
      while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
      return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return "";
    }
  }

  public static boolean writeTo(OutputStream out) {
    if (out == null) return false;
    ExecutorService ex = executor;
    try {
      Runnable writer = () -> {
        synchronized (LOCK) {
          if (logFile != null) trimIfNeeded(getMaxSizeMb() * 1024L * 1024L);
          if (logFile != null && logFile.isFile()) {
            try (FileInputStream fis = new FileInputStream(logFile)) {
              byte[] buf = new byte[8192];
              int n;
              while ((n = fis.read(buf)) > 0) out.write(buf, 0, n);
            } catch (IOException ignored) {
            }
          }
        }
      };
      if (ex == null) writer.run();
      else ex.submit(writer).get(20, TimeUnit.SECONDS);
      out.flush();
      return true;
    } catch (Exception ignored) {
      return false;
    }
  }

  public static boolean clear() {
    ExecutorService ex = executor;
    try {
      Future<Boolean> f = ex == null ? null : ex.submit(() -> {
        synchronized (LOCK) {
          return clearLocked();
        }
      });
      if (f == null) {
        synchronized (LOCK) { return clearLocked(); }
      }
      return Boolean.TRUE.equals(f.get(10, TimeUnit.SECONDS));
    } catch (Exception ignored) {
      return false;
    }
  }

  private static boolean clearLocked() {
    if (logFile == null) return true;
    try (FileOutputStream fos = new FileOutputStream(logFile, false)) {
      fos.flush();
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  public static void flush(long timeoutMs) {
    ExecutorService ex = executor;
    if (ex == null) return;
    try {
      ex.submit(() -> {}).get(timeoutMs, TimeUnit.MILLISECONDS);
    } catch (Exception ignored) {
    }
  }

  public static String formatSize(long bytes) {
    if (bytes < 1024L) return bytes + " B";
    if (bytes < 1024L * 1024L) return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024f);
    return String.format(Locale.getDefault(), "%.2f MB", bytes / (1024f * 1024f));
  }
}
