package top.saymzx.easycontrol.app.helper;

import android.content.Context;
import android.widget.TextView;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/**
 * 桌面投屏多任务内存统计：
 * 单条独立 ADB 命令读取 /proc/meminfo（总内存与可用内存）+ ps RSS 表，
 * 后台线程解析并按当前虚拟屏任务卡片包名归并 RSS，避免阻塞 UI 与重复并发查询。
 */
public final class LauncherMemStats {
  public static final String PAYLOAD = "lc_mem_stats";

  public static final class Snapshot {
    public final long totalKb;
    public final long usedKb;
    public final long vdAppsKb;
    public final Map<String, Long> rssByPkg;
    public final long timeMs;

    Snapshot(long totalKb, long usedKb, long vdAppsKb, Map<String, Long> rssByPkg) {
      this.totalKb = totalKb;
      this.usedKb = usedKb;
      this.vdAppsKb = vdAppsKb;
      this.rssByPkg = rssByPkg;
      this.timeMs = System.currentTimeMillis();
    }
  }

  public interface Callback { void onResult(Snapshot snapshot); }

  private static final Map<String, Snapshot> CACHE = new ConcurrentHashMap<>();
  private static final Set<String> INFLIGHT = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

  private LauncherMemStats() {}

  public static Snapshot getCached(String originUuid) {
    return originUuid != null ? CACHE.get(originUuid) : null;
  }

  public static void fetch(Device device, List<String> activePkgs, Callback cb) {
    if (device == null || cb == null) return;
    final String key = device.getOriginUuid();
    if (!INFLIGHT.add(key)) return; // 上一轮还在拉取，避免 4s 轮询叠加 ADB 连接
    final Set<String> pkgs = new LinkedHashSet<>();
    if (activePkgs != null) pkgs.addAll(activePkgs);
    new Thread(() -> {
      Snapshot snap = null;
      Adb adb = null;
      try {
        adb = AdbTools.newAdb(device);
        String out = adb.runAdbCmd("head -n 4 /proc/meminfo; echo __PS__; ps -A -o RSS,NAME");
        if (out != null && out.contains("__PS__")) {
          int idx = out.indexOf("__PS__");
          String head = out.substring(0, idx);
          String ps = out.substring(idx + 5);
          long totalKb = 0, availKb = 0;
          for (String line : head.split("\\r?\\n")) {
            if (line.startsWith("MemTotal:")) totalKb = firstLong(line);
            else if (line.startsWith("MemAvailable:")) availKb = firstLong(line);
          }
          if (availKb <= 0) {
            // 极低版本内核兜底：用 MemFree 近似可用内存
            for (String line : head.split("\\r?\\n")) {
              if (line.startsWith("MemFree:")) availKb = firstLong(line);
            }
          }
          Map<String, Long> rssMap = new ConcurrentHashMap<>();
          for (String line : ps.split("\\r?\\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("RSS ")) continue;
            int sp = s.indexOf(' ');
            if (sp <= 0) continue;
            String rssStr = s.substring(0, sp).trim();
            String name = s.substring(sp + 1).trim();
            // 取最后一个空格分隔 token 作为进程名，兼容内核线程含空格情况
            int lastSp = name.lastIndexOf(' ');
            if (lastSp >= 0) name = name.substring(lastSp + 1);
            long rssKb;
            try { rssKb = Long.parseLong(rssStr); } catch (Exception e) { continue; }
            if (rssKb <= 0 || name.isEmpty()) continue;
            for (String pkg : pkgs) {
              if (pkg == null || pkg.isEmpty()) continue;
              if (name.equals(pkg) || name.startsWith(pkg + ":")) {
                Long prev = rssMap.get(pkg);
                rssMap.put(pkg, (prev != null ? prev : 0L) + rssKb);
                break;
              }
            }
          }
          long vdAppsKb = 0;
          for (Long v : rssMap.values()) if (v != null) vdAppsKb += v;
          long usedKb = Math.max(0L, totalKb - availKb);
          snap = new Snapshot(totalKb, usedKb, vdAppsKb, rssMap);
        }
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      INFLIGHT.remove(key);
      if (snap != null) CACHE.put(key, snap);
      final Snapshot result = snap;
      AppData.uiHandler.post(() -> cb.onResult(result));
    }, "lc-launcher-mem").start();
  }

  private static long firstLong(String line) {
    try {
      java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+").matcher(line);
      return m.find() ? Long.parseLong(m.group()) : 0L;
    } catch (Exception e) {
      return 0L;
    }
  }

  public static String formatMem(long kb) {
    if (kb <= 0) return "0 MB";
    if (kb < 1048576L) return Math.max(1L, Math.round(kb / 1024f)) + " MB";
    return String.format(Locale.ROOT, "%.1f GB", kb / 1048576f);
  }

  public static String formatSummary(Context ctx, Snapshot s) {
    return formatSummary(ctx, s, false);
  }

  /** 顺序固定为：本屏应用 -> 手机已用 -> 总内存；compact=true 为精简短标签样式，false 为详情全标签样式。 */
  public static String formatSummary(Context ctx, Snapshot s, boolean compact) {
    if (s == null) return "";
    return ctx.getString(compact ? R.string.ui_mem_summary_fmt_compact : R.string.ui_mem_summary_fmt,
      formatMem(s.vdAppsKb), formatMem(s.usedKb), formatMem(s.totalKb));
  }

  public static void bindBadge(TextView tv, String originUuid, String pkg, boolean small) {
    if (tv == null) return;
    Snapshot s = getCached(originUuid);
    if (s == null) { tv.setVisibility(android.view.View.GONE); return; }
    Long rss = s.rssByPkg.get(pkg);
    tv.setText(formatMem(rss != null ? rss : 0L));
    tv.setTextSize(small ? 9.5f : 10.5f);
    tv.setVisibility(android.view.View.VISIBLE);
  }
}
