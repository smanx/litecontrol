package top.saymzx.easycontrol.app.helper;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.ScaleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.ui.MaxHeightScrollView;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 版本更新统一流程（启动自动检测与设置里手动检测共用同一套弹窗、镜像测速与自动下载安装逻辑）：
 * - 自动检测：可在设置关闭；同一目标新版本只自动弹一次（持久化记录已提示 tag），失败静默不打扰。
 * - 下载源：GitHub 官方直连 + 多个热门加速镜像；弹窗内自动并发测连通性与首字节延迟，也可手动重新测速或自由点选。
 * - 自动下载：App 内直接流式下载 APK 到私有目录（带百分比进度），完成后自动调起系统安装器；
 *   若缺「安装未知应用」权限则引导去系统设置开启，开启后自动继续安装。
 */
public final class UpdateHelper {
  private UpdateHelper() {}

  private static final String API_LATEST = "https://api.github.com/repos/smanx/litecontrol/releases/latest";
  private static final String API_RELEASES = "https://api.github.com/repos/smanx/litecontrol/releases?per_page=40";
  // 代理检测用的 GitHub 最新 Release 页面（302 Location 中带最新 tag，兼容仅代理 github.com 的加速站）
  private static final String LATEST_PAGE = "https://github.com/smanx/litecontrol/releases/latest";
  private static final Handler UI = new Handler(Looper.getMainLooper());
  private static volatile boolean startupAutoCheckFired = false;

  public static final class Source {
    public final String label;
    public final String prefix;
    Source(String label, String prefix) { this.label = label; this.prefix = prefix; }
    String wrap(String rawUrl) { return prefix.length() == 0 ? rawUrl : prefix + rawUrl; }
  }

  // 热门 GitHub Release 加速前缀镜像（rawUrl 为 https://github.com/... 完整链接，镜像按前缀拼接）
  public static final Source[] SOURCES = {
    new Source("GitHub 原始链接", ""),
    new Source("极速节点 A · gh-proxy.com", "https://gh-proxy.com/"),
    new Source("高速节点 B · ghfast.top", "https://ghfast.top/"),
    new Source("稳定节点 C · ghproxy.net", "https://ghproxy.net/"),
    new Source("亚太节点 D · gh.llkk.cc", "https://gh.llkk.cc/"),
    new Source("镜像节点 E · mirror.ghproxy.com", "https://mirror.ghproxy.com/")
  };

  private static java.util.concurrent.ThreadFactory daemonFactory(String name) {
    return r -> {
      Thread t = new Thread(r, name);
      t.setDaemon(true);
      return t;
    };
  }

  // 共享线程池：更新检查/测速复用固定源数量线程，下载单独串行，避免每次操作新建线程
  private static final java.util.concurrent.ExecutorService TASK_POOL =
    java.util.concurrent.Executors.newCachedThreadPool(daemonFactory("lc-update-task"));
  private static final java.util.concurrent.ExecutorService FETCH_POOL =
    java.util.concurrent.Executors.newFixedThreadPool(Math.max(2, SOURCES.length), daemonFactory("lc-update-fetch"));
  private static final java.util.concurrent.ExecutorService DOWNLOAD_POOL =
    java.util.concurrent.Executors.newSingleThreadExecutor(daemonFactory("lc-update-download"));

  public static final class ReleaseInfo {
    public String tag;
    public String version;
    public String apkUrl;
    public String notes;
    public final List<NoteItem> notesList = new ArrayList<>();
  }

  public static final class NoteItem {
    public final String version;
    public final String body;
    NoteItem(String version, String body) { this.version = version; this.body = body; }
  }

  private interface FetchCallback { void onResult(ReleaseInfo info); }

  private static SharedPreferences prefs() {
    return AppData.applicationContext.getSharedPreferences("update_prefs", Context.MODE_PRIVATE);
  }

  public static boolean isAutoCheckEnabled() {
    return prefs().getBoolean("auto_check", true);
  }

  public static void setAutoCheckEnabled(boolean enabled) {
    prefs().edit().putBoolean("auto_check", enabled).apply();
  }

  // ===== 启动自动检测 =====
  public static void checkOnAppStart(Activity activity) {
    if (startupAutoCheckFired) return;
    startupAutoCheckFired = true;
    if (activity == null || activity.isFinishing() || activity.isDestroyed() || !isAutoCheckEnabled()) return;
    fetchLatestRelease(info -> {
      if (!isAlive(activity) || info == null) return;
      if (!isNewerVersion(info.version, BuildConfig.VERSION_NAME)) return;
      // 同一目标新版本只自动弹一次（持久化标记，重启 App 也不会重复弹同一版本）
      String lastPrompted = prefs().getString("prompted_tag", "");
      if (info.tag.equals(lastPrompted)) return;
      prefs().edit().putString("prompted_tag", info.tag).apply();
      new UpdateDialogSession(activity, info).show();
    });
  }

  // ===== 设置内手动检测（与自动检测共用 show 弹窗与下载流程） =====
  public static void checkManually(Activity activity) {
    if (!isAlive(activity)) return;
    Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show();
    fetchLatestRelease(info -> {
      if (!isAlive(activity)) return;
      if (info == null) {
        Toast.makeText(activity, R.string.update_fail, Toast.LENGTH_SHORT).show();
        return;
      }
      if (!isNewerVersion(info.version, BuildConfig.VERSION_NAME)) {
        Toast.makeText(activity, R.string.update_latest, Toast.LENGTH_SHORT).show();
        return;
      }
      new UpdateDialogSession(activity, info).show();
    });
  }

  private static boolean isAlive(Activity a) {
    return a != null && !a.isFinishing() && !a.isDestroyed();
  }

  private static void fetchLatestRelease(FetchCallback cb) {
    TASK_POOL.execute(() -> {
      final int n = SOURCES.length;
      final AtomicReferenceArray<ReleaseInfo> results = new AtomicReferenceArray<>(n);
      final CountDownLatch githubDone = new CountDownLatch(1);
      final long startMs = SystemClock.elapsedRealtime();
      // 同时发起 GitHub 官方与全部代理链接检测
      for (int i = 0; i < n; i++) {
        final int idx = i;
        FETCH_POOL.execute(() -> {
          try {
            ReleaseInfo info = idx == 0 ? fetchLatestFromGithubApi() : fetchLatestFromProxy(SOURCES[idx]);
            if (info != null) results.set(idx, info);
          } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
            if (idx == 0) githubDone.countDown();
          }
        });
      }
      // GitHub 优先：先等官方 API 结果，成功立即采用，不再等待代理
      boolean githubFinished;
      try {
        // 覆盖 connectTimeout + readTimeout（各 10s），避免 GitHub 慢但在超时内成功时被提前放弃
        githubFinished = githubDone.await(21, TimeUnit.SECONDS);
      } catch (InterruptedException ignored) {
        githubFinished = false;
      }
      ReleaseInfo result = githubFinished ? results.get(0) : null;
      boolean fromGithub = result != null;
      if (result == null) {
        // GitHub 失败/超时：选择代理检测结果（并行进行中，谁先成功用谁，同时完成按 SOURCES 顺序取先者）
        long deadline = startMs + 21000L;
        while (true) {
          for (int i = 1; i < n; i++) {
            ReleaseInfo r = results.get(i);
            if (r != null) { result = r; break; }
          }
          if (result != null) break;
          long remain = deadline - SystemClock.elapsedRealtime();
          if (remain <= 0) break;
          try {
            Thread.sleep(Math.min(120L, remain));
          } catch (InterruptedException ignored) {
            break;
          }
        }
      }
      if (result != null && fromGithub) fillAggregatedNotes(result);
      final ReleaseInfo out = result;
      UI.post(() -> cb.onResult(out));
    });
  }

  private static ReleaseInfo fetchLatestFromGithubApi() {
    HttpURLConnection conn = null;
    try {
      conn = (HttpURLConnection) new URL(API_LATEST).openConnection();
      conn.setRequestMethod("GET");
      conn.setConnectTimeout(10000);
      conn.setReadTimeout(10000);
      conn.setUseCaches(false);
      conn.setRequestProperty("Accept", "application/vnd.github+json");
      conn.setRequestProperty("User-Agent", "LiteControl");
      if (conn.getResponseCode() == 200) {
        String json = readText(conn.getInputStream());
        JSONObject obj = new JSONObject(json);
        String tag = obj.optString("tag_name", "").trim();
        if (!tag.isEmpty()) {
          String apkUrl = null;
          JSONArray assets = obj.optJSONArray("assets");
          if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
              JSONObject a = assets.optJSONObject(i);
              if (a == null) continue;
              String name = a.optString("name", "");
              String url = a.optString("browser_download_url", "");
              if (name.endsWith(".apk") && url.startsWith("http")) {
                if (apkUrl == null || name.contains("LiteControl")) apkUrl = url;
                if (name.contains("LiteControl")) break;
              }
            }
          }
          return buildReleaseInfo(tag, obj.optString("body", ""), apkUrl);
        }
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
      if (conn != null) conn.disconnect();
    }
    return null;
  }

  /** 通过代理前缀检测 GitHub releases/latest 的跳转 Location（或自行跟随后的 HTML）提取最新 tag */
  private static ReleaseInfo fetchLatestFromProxy(Source source) {
    if (source == null || source.prefix == null || source.prefix.isEmpty()) return null;
    HttpURLConnection conn = null;
    try {
      conn = (HttpURLConnection) new URL(source.wrap(LATEST_PAGE)).openConnection();
      conn.setRequestMethod("GET");
      conn.setInstanceFollowRedirects(false);
      conn.setConnectTimeout(10000);
      conn.setReadTimeout(10000);
      conn.setUseCaches(false);
      conn.setRequestProperty("User-Agent", "LiteControl");
      int code = conn.getResponseCode();
      String tag = null;
      if (code >= 300 && code < 400) {
        tag = extractReleaseTag(conn.getHeaderField("Location"));
      }
      if (tag == null && code == 200) {
        // 部分代理会自行跟随 302 返回 HTML，从页面兜底提取 tag
        tag = extractReleaseTag(readText(conn.getInputStream()));
      }
      if (tag == null || tag.isEmpty()) return null;
      return buildReleaseInfo(tag, "", null);
    } catch (Throwable ignored) {
      return null;
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  private static String extractReleaseTag(String text) {
    if (text == null || text.isEmpty()) return null;
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("/releases/tag/([^/?#\\s\"'<>]+)").matcher(text);
    return m.find() ? m.group(1).trim() : null;
  }

  private static ReleaseInfo buildReleaseInfo(String tag, String notes, String apkUrl) {
    if (tag == null) return null;
    tag = tag.trim();
    if (tag.isEmpty()) return null;
    ReleaseInfo info = new ReleaseInfo();
    info.tag = tag;
    info.version = (tag.startsWith("v") || tag.startsWith("V")) ? tag.substring(1) : tag;
    info.notes = notes != null ? notes : "";
    if (apkUrl == null || !apkUrl.startsWith("http")) {
      // 按仓库命名惯例兜底
      apkUrl = "https://github.com/smanx/litecontrol/releases/download/" + tag + "/LiteControl-" + info.version + ".apk";
    }
    info.apkUrl = apkUrl;
    return info;
  }

  private static String readText(InputStream is) throws IOException {
    if (is == null) return "";
    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
    byte[] buf = new byte[4096];
    int n;
    try {
      while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
    } finally {
      try { is.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    return new String(bos.toByteArray(), "UTF-8");
  }

  /** 拉取从当前版本到最新版本之间的所有正式版 Release 说明（过滤 prerelease/manual 与草稿），失败时回退为最新一版说明。 */
  private static void fillAggregatedNotes(ReleaseInfo latest) {
    HttpURLConnection conn = null;
    List<NoteItem> collected = new ArrayList<>();
    try {
      conn = (HttpURLConnection) new URL(API_RELEASES).openConnection();
      conn.setRequestMethod("GET");
      conn.setConnectTimeout(8000);
      conn.setReadTimeout(8000);
      conn.setUseCaches(false);
      conn.setRequestProperty("Accept", "application/vnd.github+json");
      conn.setRequestProperty("User-Agent", "LiteControl");
      if (conn.getResponseCode() == 200) {
        JSONArray arr = new JSONArray(readText(conn.getInputStream()));
        for (int i = 0; i < arr.length(); i++) {
          JSONObject o = arr.optJSONObject(i);
          if (o == null || o.optBoolean("draft", false) || o.optBoolean("prerelease", false)) continue;
          String tag = o.optString("tag_name", "").trim();
          if (tag.isEmpty() || tag.startsWith("manual-")) continue;
          String ver = tag.replaceFirst("^[vV]", "");
          if (!isNewerVersion(ver, BuildConfig.VERSION_NAME)) continue;
          if (isNewerVersion(ver, latest.version)) continue; // 不超过最新目标版本
          boolean dup = false;
          for (NoteItem it : collected) if (it.version.equals(ver)) { dup = true; break; }
          if (dup) continue;
          String body = cleanNoteBody(o.optString("body", ""));
          collected.add(new NoteItem(ver, body));
        }
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
      if (conn != null) conn.disconnect();
    }
    java.util.Collections.sort(collected, (a, b) -> compareVersionStrings(b.version, a.version)); // 新版本在前
    latest.notesList.clear();
    if (!collected.isEmpty()) {
      latest.notesList.addAll(collected);
    } else {
      latest.notesList.add(new NoteItem(latest.version, cleanNoteBody(latest.notes)));
    }
  }

  private static String cleanNoteBody(String raw) {
    if (raw == null) return "";
    String[] lines = raw.replace("\r", "").split("\n");
    StringBuilder sb = new StringBuilder();
    int blank = 0;
    for (String rawLine : lines) {
      String line = rawLine.trim();
      if (line.isEmpty()) {
        blank++;
        if (blank <= 1 && sb.length() > 0) sb.append('\n');
        continue;
      }
      if (line.contains("Full Changelog") || line.contains("完整变更记录")) continue;
      if (line.matches("^-{3,}$|^\\*{3,}$|^_{3,}$")) continue; // 去掉 Markdown 分隔横线，避免显示成 '--' 残片
      if (line.matches("^#{1,6}\\s*(更新内容|更新说明|What's Changed|Changelog).*$")) continue;
      line = line.replace("**", "");
      if (line.startsWith("- ")) line = "• " + line.substring(2).trim();
      blank = 0;
      sb.append(line).append('\n');
    }
    return sb.toString().trim();
  }

  static boolean isNewerVersion(String remote, String current) {
    return compareVersionStrings(remote, current) > 0;
  }

  private static int compareVersionStrings(String a, String b) {
    String r = a == null ? "" : a.trim().replaceFirst("^[vV]", "");
    String c = b == null ? "" : b.trim().replaceFirst("^[vV]", "");
    String[] rp = r.split("[._\\-]");
    String[] cp = c.split("[._\\-]");
    try {
      int len = Math.max(rp.length, cp.length);
      for (int i = 0; i < len; i++) {
        int rv = i < rp.length ? Integer.parseInt(rp[i].replaceAll("[^0-9].*$", "").isEmpty() ? "0" : rp[i].replaceAll("[^0-9].*$", "")) : 0;
        int cv = i < cp.length ? Integer.parseInt(cp[i].replaceAll("[^0-9].*$", "").isEmpty() ? "0" : cp[i].replaceAll("[^0-9].*$", "")) : 0;
        if (rv != cv) return rv > cv ? 1 : -1;
      }
      return 0;
    } catch (Exception e) {
      return r.equals(c) ? 0 : (r.compareTo(c) > 0 ? 1 : -1);
    }
  }

  /** 测连通与首字节延迟：GET 带 Range: bytes=0-0，拿到响应头立即断开，不下载文件体 */
  private static long measureLatencyMs(String targetUrl) {
    HttpURLConnection conn = null;
    long t0 = SystemClock.elapsedRealtime();
    try {
      conn = (HttpURLConnection) new URL(targetUrl).openConnection();
      conn.setRequestMethod("GET");
      conn.setInstanceFollowRedirects(true);
      conn.setConnectTimeout(4000);
      conn.setReadTimeout(4000);
      conn.setUseCaches(false);
      conn.setRequestProperty("User-Agent", "LiteControl");
      conn.setRequestProperty("Range", "bytes=0-0");
      long elapsed = SystemClock.elapsedRealtime() - t0;
      int code = conn.getResponseCode();
      elapsed = SystemClock.elapsedRealtime() - t0;
      try { if (conn.getInputStream() != null) conn.getInputStream().close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      if (code >= 200 && code < 300) return elapsed;
      return -1L;
    } catch (Exception e) {
      return -1L;
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  // ==================== 更新弹窗 + 测速 + 自动下载会话 ====================
  private static final class UpdateDialogSession {
    final Activity activity;
    final ReleaseInfo info;
    final Handler h = UI;
    UiBottomSheetDialog sheet;
    UiBottomSheetDialog sourceSheet;
    TextView secondaryBtn, primaryBtn, testStatusLabel, progressLabel;
    ProgressBar progressBar;
    LinearLayout progressBox;
    View sourceEntryRow;
    TextView sourceNameTv, sourceLatTv;
    final LinearLayout[] rows = new LinearLayout[SOURCES.length];
    final TextView[] latencyTvs = new TextView[SOURCES.length];
    final View[] outerRings = new View[SOURCES.length];
    final View[] innerDots = new View[SOURCES.length];
    final long[] latencies = new long[SOURCES.length];

    int selectedIdx;
    volatile boolean downloading = false;
    volatile boolean downloadCanceled = false;
    volatile boolean dismissed = false;
    volatile boolean destroyedRows = false;
    File downloadedFile = null;
    private final AtomicInteger speedTestRound = new AtomicInteger(0);
    private final boolean[] pendingPermInstall = {false};
    private final Runnable installPermPoll = new Runnable() {
      @Override public void run() {
        if (dismissed || !pendingPermInstall[0]) return;
        if (canInstallPackages()) {
          pendingPermInstall[0] = false;
          doInstallNow();
        } else {
          h.postDelayed(this, 900L);
        }
      }
    };

    UpdateDialogSession(Activity activity, ReleaseInfo info) {
      this.activity = activity;
      this.info = info;
      // 默认固定选择 GitHub 原始链接（索引 0），不沿用上次存储的镜像下标，也不因测速自动切走
      this.selectedIdx = 0;
    }

    void show() {
      if (!isAlive(activity)) return;
      Context c = activity;
      sheet = new UiBottomSheetDialog(c, false)
        .setTitle(c.getString(R.string.update_found_title) + " v" + info.version)
        .setSubtitle(c.getString(R.string.ui_update_cur_latest, BuildConfig.VERSION_NAME, info.version));

      LinearLayout content = new LinearLayout(c);
      content.setOrientation(LinearLayout.VERTICAL);
      content.setPadding(UiTheme.dp(c, 18f), UiTheme.dp(c, 2f), UiTheme.dp(c, 18f), UiTheme.dp(c, 4f));

      // 1) 多版本更新记录（当前版本 → 最新版本），限高卡片内上下滚动
      List<NoteItem> blocks = info.notesList.isEmpty()
        ? java.util.Collections.singletonList(new NoteItem(info.version, cleanNoteBody(info.notes)))
        : info.notesList;
      TextView notesLabel = new TextView(c);
      notesLabel.setText(c.getString(R.string.ui_update_notes_count, blocks.size()));
      notesLabel.setTextSize(12f);
      notesLabel.setTypeface(Typeface.DEFAULT_BOLD);
      notesLabel.setTextColor(UiTheme.primaryText(c));
      LinearLayout.LayoutParams nlLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      nlLp.leftMargin = UiTheme.dp(c, 2f);
      nlLp.bottomMargin = UiTheme.dp(c, 6f);
      notesLabel.setLayoutParams(nlLp);
      content.addView(notesLabel);

      LinearLayout notesInner = new LinearLayout(c);
      notesInner.setOrientation(LinearLayout.VERTICAL);
      notesInner.setPadding(UiTheme.dp(c, 11f), UiTheme.dp(c, 8f), UiTheme.dp(c, 11f), UiTheme.dp(c, 8f));
      notesInner.setBackground(UiTheme.round(UiTheme.surfaceSubtle(c), UiTheme.dp(c, 11f)));
      for (int i = 0; i < blocks.size(); i++) {
        NoteItem item = blocks.get(i);
        TextView verTv = new TextView(c);
        verTv.setText("v" + item.version);
        verTv.setTextSize(12.5f);
        verTv.setTypeface(Typeface.DEFAULT_BOLD);
        verTv.setTextColor(UiTheme.text(c));
        notesInner.addView(verTv);

        TextView bodyTv = new TextView(c);
        bodyTv.setText(item.body.isEmpty() ? c.getString(R.string.ui_update_notes_empty_body) : item.body);
        bodyTv.setTextSize(11.5f);
        bodyTv.setTextColor(UiTheme.textSecondary(c));
        bodyTv.setLineSpacing(0, 1.14f);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = UiTheme.dp(c, 2f);
        bodyTv.setLayoutParams(bLp);
        notesInner.addView(bodyTv);

        if (i < blocks.size() - 1) {
          View sep = new View(c);
          sep.setBackgroundColor(UiTheme.divider(c));
          LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.strokePx(c, 1f));
          sLp.topMargin = UiTheme.dp(c, 7f);
          sLp.bottomMargin = UiTheme.dp(c, 7f);
          sep.setLayoutParams(sLp);
          notesInner.addView(sep);
        }
      }

      MaxHeightScrollView notesScroll = new MaxHeightScrollView(c);
      notesScroll.setMaxHeightPx(UiTheme.dp(c, 180f));
      notesScroll.setFillViewport(false);
      notesScroll.setVerticalScrollBarEnabled(true);
      notesScroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
      notesScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
      notesScroll.addView(notesInner, new android.widget.ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      // 手指在更新记录区域滑动时禁止外层抽屉抢手势，保证内层顺畅滚动
      notesScroll.setOnTouchListener((v, ev) -> {
        if (v.getParent() != null) {
          int a = ev.getActionMasked();
          if (a == android.view.MotionEvent.ACTION_DOWN) v.getParent().requestDisallowInterceptTouchEvent(true);
          else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL)
            v.getParent().requestDisallowInterceptTouchEvent(false);
        }
        return false;
      });
      LinearLayout.LayoutParams nsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      nsLp.bottomMargin = UiTheme.dp(c, 12f);
      notesScroll.setLayoutParams(nsLp);
      content.addView(notesScroll);

      // 2) 下载源入口行：点击弹出二级下载源选择弹框
      LinearLayout sourceEntry = new LinearLayout(c);
      sourceEntry.setOrientation(LinearLayout.HORIZONTAL);
      sourceEntry.setGravity(Gravity.CENTER_VERTICAL);
      sourceEntry.setPadding(UiTheme.dp(c, 12f), UiTheme.dp(c, 11f), UiTheme.dp(c, 12f), UiTheme.dp(c, 11f));
      sourceEntry.setBackground(UiTheme.rippleStroke(UiTheme.surfaceSubtle(c), UiTheme.dp(c, 12f),
        UiTheme.divider(c), UiTheme.strokePx(c, 1f), UiTheme.color(c, R.color.ui_ripple_neutral)));

      TextView srcLabel = new TextView(c);
      srcLabel.setText(R.string.ui_update_src_title);
      srcLabel.setTextSize(13.5f);
      srcLabel.setTypeface(Typeface.DEFAULT_BOLD);
      srcLabel.setTextColor(UiTheme.text(c));
      sourceEntry.addView(srcLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

      sourceNameTv = new TextView(c);
      sourceNameTv.setTextSize(13f);
      sourceNameTv.setTypeface(Typeface.DEFAULT_BOLD);
      sourceNameTv.setTextColor(UiTheme.primaryText(c));
      sourceEntry.addView(sourceNameTv);

      sourceLatTv = new TextView(c);
      sourceLatTv.setTextSize(11f);
      sourceLatTv.setTextColor(UiTheme.textSecondary(c));
      LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      slLp.leftMargin = UiTheme.dp(c, 6f);
      sourceLatTv.setLayoutParams(slLp);
      sourceEntry.addView(sourceLatTv);

      TextView arrowTv = new TextView(c);
      arrowTv.setText("›");
      arrowTv.setTextSize(20f);
      arrowTv.setGravity(Gravity.CENTER);
      arrowTv.setTextColor(UiTheme.textTertiary(c));
      LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      aLp.leftMargin = UiTheme.dp(c, 4f);
      arrowTv.setLayoutParams(aLp);
      sourceEntry.addView(arrowTv);

      sourceEntry.setOnClickListener(v -> { if (!downloading) showSourcePickerSheet(); });
      sourceEntryRow = sourceEntry;
      LinearLayout.LayoutParams seLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      seLp.bottomMargin = UiTheme.dp(c, 8f);
      sourceEntry.setLayoutParams(seLp);
      content.addView(sourceEntry);

      // 下载进度区（初始隐藏）
      progressBox = new LinearLayout(c);
      progressBox.setOrientation(LinearLayout.VERTICAL);
      progressBox.setVisibility(View.GONE);
      LinearLayout.LayoutParams pbBoxLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      pbBoxLp.topMargin = UiTheme.dp(c, 6f);
      progressBox.setLayoutParams(pbBoxLp);

      progressBar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
      progressBar.setMax(100);
      progressBar.setProgress(0);
      LayerDrawable pd = buildProgressDrawable(c);
      progressBar.setProgressDrawable(pd);
      LinearLayout.LayoutParams pbarLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(c, 6f));
      pbarLp.topMargin = UiTheme.dp(c, 4f);
      progressBar.setLayoutParams(pbarLp);
      progressBox.addView(progressBar);

      progressLabel = new TextView(c);
      progressLabel.setTextSize(11.5f);
      progressLabel.setTextColor(UiTheme.textSecondary(c));
      LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      plLp.topMargin = UiTheme.dp(c, 6f);
      progressLabel.setLayoutParams(plLp);
      progressBox.addView(progressLabel);
      content.addView(progressBox);

      sheet.setScrollContent(content, 470f);
      secondaryBtn = sheet.addButtonView(activity.getString(R.string.ui_update_later), UiBottomSheetDialog.BUTTON_SECONDARY,
        (UiBottomSheetDialog.ButtonHandler) d -> {
          if (downloading) {
            downloadCanceled = true;
            dismissQuietly();
            return true;
          }
          return true;
        });
      primaryBtn = sheet.addButtonView(activity.getString(R.string.ui_update_download_now), UiBottomSheetDialog.BUTTON_PRIMARY,
        (UiBottomSheetDialog.ButtonHandler) d -> {
          onPrimaryAction();
          return false; // 保持在弹窗内展示进度与下载源切换
        });

      sheet.setOnDismissListener(d -> {
        dismissed = true;
        if (sourceSheet != null) sourceSheet.dismiss();
        if (downloading) downloadCanceled = true;
        pendingPermInstall[0] = false;
        h.removeCallbacks(installPermPoll);
      });

      applySelectionVisuals();
      sheet.show();
      startLatencyTests();
    }

    private static LayerDrawable buildProgressDrawable(Context c) {
      GradientDrawable track = UiTheme.round(UiTheme.surface3(c), UiTheme.dp(c, 4f));
      GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
        new int[]{UiTheme.primary(c), Color.parseColor("#818CF8")});
      fill.setShape(GradientDrawable.RECTANGLE);
      fill.setCornerRadius(UiTheme.dp(c, 4f));
      ScaleDrawable scale = new ScaleDrawable(fill, Gravity.START, 1f, 0f);
      LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{track, scale});
      layers.setId(0, android.R.id.background);
      layers.setId(1, android.R.id.progress);
      return layers;
    }

    // ===== 二级下载源选择弹框 =====
    private void showSourcePickerSheet() {
      if (downloading || !isAlive(activity)) return;
      if (sourceSheet != null && sourceSheet.isShowing()) return;
      Context c = activity;
      sourceSheet = new UiBottomSheetDialog(c, false).setTitle(c.getString(R.string.ui_update_src_title));

      LinearLayout srcContent = new LinearLayout(c);
      srcContent.setOrientation(LinearLayout.VERTICAL);
      srcContent.setPadding(UiTheme.dp(c, 18f), UiTheme.dp(c, 2f), UiTheme.dp(c, 18f), UiTheme.dp(c, 4f));

      testStatusLabel = new TextView(c);
      boolean allDone = true;
      for (long ms : latencies) if (ms == 0) { allDone = false; break; }
      testStatusLabel.setText(allDone ? R.string.ui_update_src_test_done : R.string.ui_update_testing_sub);
      testStatusLabel.setTextSize(11.5f);
      testStatusLabel.setTextColor(UiTheme.textSecondary(c));
      LinearLayout.LayoutParams tslLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      tslLp.bottomMargin = UiTheme.dp(c, 8f);
      testStatusLabel.setLayoutParams(tslLp);
      srcContent.addView(testStatusLabel);

      for (int i = 0; i < SOURCES.length; i++) {
        final int idx = i;
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(UiTheme.dp(c, 10f), UiTheme.dp(c, 8f), UiTheme.dp(c, 10f), UiTheme.dp(c, 8f));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = UiTheme.dp(c, 6f);
        row.setLayoutParams(rlp);

        FrameLayout radioBox = new FrameLayout(c);
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(UiTheme.dp(c, 20f), UiTheme.dp(c, 20f));
        rbLp.setMarginEnd(UiTheme.dp(c, 10f));
        radioBox.setLayoutParams(rbLp);
        View outer = new View(c);
        outer.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View inner = new View(c);
        inner.setLayoutParams(new FrameLayout.LayoutParams(UiTheme.dp(c, 10f), UiTheme.dp(c, 10f), Gravity.CENTER));
        radioBox.addView(outer);
        radioBox.addView(inner);
        outerRings[i] = outer;
        innerDots[i] = inner;
        row.addView(radioBox);

        LinearLayout labelCol = new LinearLayout(c);
        labelCol.setOrientation(LinearLayout.VERTICAL);
        TextView nameTv = new TextView(c);
        nameTv.setText(SOURCES[i].label);
        nameTv.setTextSize(13f);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        nameTv.setTextColor(UiTheme.text(c));
        labelCol.addView(nameTv);
        TextView subTv = new TextView(c);
        subTv.setText(i == 0 ? R.string.ui_update_direct_sub : R.string.ui_update_mirror_sub);
        subTv.setTextSize(10.5f);
        subTv.setTextColor(UiTheme.textSecondary(c));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = UiTheme.dp(c, 1f);
        subTv.setLayoutParams(subLp);
        labelCol.addView(subTv);
        row.addView(labelCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView latTv = new TextView(c);
        latTv.setTextSize(12f);
        latTv.setTypeface(Typeface.DEFAULT_BOLD);
        latTv.setTextColor(UiTheme.textSecondary(c));
        latTv.setGravity(Gravity.END);
        bindLatencyText(latTv, c, latencies[i]);
        latencyTvs[i] = latTv;
        row.addView(latTv);

        row.setOnClickListener(v -> {
          if (downloading) return;
          selectSource(idx);
          dismissSourceSheet();
        });
        rows[i] = row;
        srcContent.addView(row);
      }

      sourceSheet.addButtonView(activity.getString(R.string.ui_update_retest), UiBottomSheetDialog.BUTTON_SECONDARY,
        (UiBottomSheetDialog.ButtonHandler) d -> {
          if (!downloading) startLatencyTests();
          return false;
        });
      sourceSheet.addButtonView(activity.getString(R.string.ui_update_choose_done), UiBottomSheetDialog.BUTTON_PRIMARY,
        (UiBottomSheetDialog.ButtonHandler) d -> true);

      sourceSheet.setScrollContent(srcContent, 440f);
      sourceSheet.setOnDismissListener(d -> {
        sourceSheet = null;
        testStatusLabel = null;
        clearSourceRowRefs();
        applySelectionVisuals();
      });
      sourceSheet.show();
      applySelectionVisuals();
    }

    private void dismissSourceSheet() {
      if (sourceSheet != null) sourceSheet.dismiss();
    }

    private void clearSourceRowRefs() {
      for (int i = 0; i < rows.length; i++) {
        rows[i] = null;
        latencyTvs[i] = null;
        outerRings[i] = null;
        innerDots[i] = null;
      }
    }

    private void bindLatencyText(TextView tv, Context c, long ms) {
      if (tv == null) return;
      if (ms > 0) {
        tv.setText(ms + " ms");
        tv.setTextColor(ms < 800 ? UiTheme.success(c) : UiTheme.warning(c));
      } else if (ms < 0) {
        tv.setText(R.string.ui_update_unreachable);
        tv.setTextColor(UiTheme.error(c));
      } else {
        tv.setText(R.string.ui_update_latency_testing);
        tv.setTextColor(UiTheme.textSecondary(c));
      }
    }

    private void selectSource(int idx) {
      selectedIdx = idx;
      applySelectionVisuals();
    }

    private void applySelectionVisuals() {
      Context c = activity;
      if (sourceNameTv != null) sourceNameTv.setText(SOURCES[selectedIdx].label);
      if (sourceEntryRow != null) sourceEntryRow.setAlpha(downloading ? 0.55f : 1f);
      updateMainSourceLatency();
      for (int i = 0; i < rows.length; i++) {
        if (rows[i] == null || outerRings[i] == null || innerDots[i] == null) continue;
        boolean sel = i == selectedIdx;
        int bg = sel ? UiTheme.primarySoft(c) : UiTheme.surfaceSubtle(c);
        int stroke = sel ? UiTheme.primary(c) : UiTheme.divider(c);
        rows[i].setBackground(UiTheme.roundStroke(bg, UiTheme.dp(c, 12f), stroke, UiTheme.strokePx(c, 1f)));
        rows[i].setAlpha(downloading ? 0.55f : 1f);
        GradientDrawable outer = new GradientDrawable();
        outer.setShape(GradientDrawable.OVAL);
        outer.setColor(Color.TRANSPARENT);
        outer.setStroke(UiTheme.strokePx(c, 2f), sel ? UiTheme.primary(c) : UiTheme.textTertiary(c));
        outerRings[i].setBackground(outer);
        innerDots[i].setBackground(UiTheme.circle(UiTheme.primary(c)));
        innerDots[i].setVisibility(sel ? View.VISIBLE : View.GONE);
      }
    }

    private void updateMainSourceLatency() {
      if (sourceLatTv == null) return;
      bindLatencyText(sourceLatTv, activity, latencies[selectedIdx]);
      sourceLatTv.setTextSize(11f);
    }

    // ===== 并发测速 =====
    private void startLatencyTests() {
      if (dismissed) return;
      final int round = speedTestRound.incrementAndGet();
      Context c = activity;
      if (testStatusLabel != null) testStatusLabel.setText(R.string.ui_update_testing_sub);
      for (int i = 0; i < SOURCES.length; i++) {
        if (latencyTvs[i] != null) {
          latencyTvs[i].setText(R.string.ui_update_latency_testing);
          latencyTvs[i].setTextColor(UiTheme.textSecondary(c));
        }
        latencies[i] = 0;
      }
      applySelectionVisuals();
      final AtomicInteger finished = new AtomicInteger(0);
      for (int i = 0; i < SOURCES.length; i++) {
        final int idx = i;
        final String testUrl = SOURCES[i].wrap(info.apkUrl);
        FETCH_POOL.execute(() -> {
          long ms = measureLatencyMs(testUrl);
          h.post(() -> {
            if (dismissed || round != speedTestRound.get()) return;
            latencies[idx] = ms;
            bindLatencyText(latencyTvs[idx], c, ms);
            updateMainSourceLatency();
            if (finished.incrementAndGet() == SOURCES.length) onAllLatencyDone();
          });
        });
      }
    }

    private void onAllLatencyDone() {
      if (dismissed) return;
      int bestIdx = -1;
      long bestMs = Long.MAX_VALUE;
      for (int i = 0; i < latencies.length; i++) {
        if (latencies[i] >= 0 && latencies[i] < bestMs) { bestMs = latencies[i]; bestIdx = i; }
      }
      if (testStatusLabel != null) {
        testStatusLabel.setText(bestIdx >= 0 ? R.string.ui_update_src_test_done : R.string.ui_update_unreachable);
      }
      updateMainSourceLatency();
    }

    // ===== 自动下载与安装 =====
    private void onPrimaryAction() {
      if (downloading) return;
      if (downloadedFile != null && downloadedFile.exists() && downloadedFile.length() > 0) {
        launchInstallFlow();
        return;
      }
      startDownload();
    }

    private void startDownload() {
      downloading = true;
      downloadCanceled = false;
      Context c = activity;
      applySelectionVisuals();
      progressBox.setVisibility(View.VISIBLE);
      progressLabel.setTextColor(UiTheme.textSecondary(c));
      progressLabel.setText(R.string.ui_update_testing_sub);
      progressBar.setIndeterminate(false);
      progressBar.setProgress(0);
      primaryBtn.setText(c.getString(R.string.ui_update_downloading, 0));
      primaryBtn.setEnabled(false);
      primaryBtn.setAlpha(0.7f);
      secondaryBtn.setText(R.string.ui_update_cancel_dl);

      final int srcIdx = selectedIdx;
      final String dlUrl = SOURCES[srcIdx].wrap(info.apkUrl);
      DOWNLOAD_POOL.execute(() -> {
        File dir = new File(activity.getApplicationContext().getExternalFilesDir(null), "update");
        if (!dir.exists() && !dir.mkdirs()) { postDownloadFail("dir create failed"); return; }
        File partFile = new File(dir, "LiteControl-" + info.version + ".apk.part");
        File outFile = new File(dir, "LiteControl-" + info.version + ".apk");
        // 清理历史版本遗留安装包与其它 .part 临时文件（最多只保留当前目标包与当前 .part）
        cleanupStaleUpdateFiles(dir, outFile, partFile);
        if (partFile.exists()) partFile.delete();
        HttpURLConnection conn = null;
        FileOutputStream fos = null;
        InputStream is = null;
        String errMsg = null;
        long totalRead = 0;
        try {
          conn = (HttpURLConnection) new URL(dlUrl).openConnection();
          conn.setRequestMethod("GET");
          conn.setInstanceFollowRedirects(true);
          conn.setConnectTimeout(12000);
          conn.setReadTimeout(15000);
          conn.setUseCaches(false);
          conn.setRequestProperty("User-Agent", "LiteControl");
          int code = conn.getResponseCode();
          if (code != 200) throw new IOException("HTTP " + code);
          long contentLen = -1L;
          String clHeader = conn.getHeaderField("Content-Length");
          if (clHeader != null) {
            try { contentLen = Long.parseLong(clHeader.trim()); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          }
          is = conn.getInputStream();
          fos = new FileOutputStream(partFile);
          byte[] buf = new byte[16384];
          long lastUi = 0;
          int n;
          while ((n = is.read(buf)) != -1) {
            if (downloadCanceled || dismissed) { downloadCanceled = true; break; }
            fos.write(buf, 0, n);
            totalRead += n;
            long now = SystemClock.uptimeMillis();
            if (now - lastUi >= 120L) {
              lastUi = now;
              final long rNow = totalRead, lenNow = contentLen;
              h.post(() -> {
                if (dismissed) return;
                if (lenNow > 0) {
                  int pct = (int) Math.min(100, rNow * 100 / lenNow);
                  progressBar.setProgress(pct);
                  primaryBtn.setText(c.getString(R.string.ui_update_downloading, pct));
                  progressLabel.setText(String.format(java.util.Locale.US, "%.2f / %.2f MB", rNow / 1048576.0, lenNow / 1048576.0));
                } else {
                  progressLabel.setText(c.getString(R.string.ui_update_downloading_size, rNow / 1048576.0));
                }
              });
            }
          }
          fos.flush();
          fos.close();
          fos = null;
          is.close();
          is = null;
          if (!downloadCanceled) {
            if (totalRead <= 0) throw new IOException("empty file");
            if (outFile.exists()) outFile.delete();
            if (!partFile.renameTo(outFile)) throw new IOException("rename failed");
            downloadedFile = outFile;
          }
        } catch (Exception e) {
          errMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } finally {
          if (is != null) { try { is.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
          if (fos != null) { try { fos.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
          if (conn != null) conn.disconnect();
          if (downloadCanceled || errMsg != null) { try { if (partFile.exists()) partFile.delete(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
        }
        final boolean canceled = downloadCanceled;
        final String err = errMsg;
        h.post(() -> {
          if (dismissed) return;
          downloading = false;
          applySelectionVisuals();
          primaryBtn.setEnabled(true);
          primaryBtn.setAlpha(1f);
          secondaryBtn.setText(R.string.ui_update_later);
          if (canceled) {
            progressLabel.setTextColor(UiTheme.textSecondary(c));
            primaryBtn.setText(R.string.ui_update_download_now);
            return;
          }
          if (err != null || downloadedFile == null || !downloadedFile.exists()) {
            progressBar.setProgress(0);
            progressLabel.setTextColor(UiTheme.error(c));
            progressLabel.setText(c.getString(R.string.ui_update_download_failed, err != null ? err : "unknown"));
            primaryBtn.setText(R.string.ui_update_retry_download);
            Toast.makeText(c, R.string.ui_update_toast_download_failed, Toast.LENGTH_SHORT).show();
          } else {
            progressBar.setProgress(100);
            progressLabel.setTextColor(UiTheme.success(c));
            progressLabel.setText(R.string.ui_update_download_done);
            primaryBtn.setText(R.string.ui_update_install_now);
            launchInstallFlow(); // 自动下载完成后立即尝试调起安装
          }
        });
      });
    }

    private boolean canInstallPackages() {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
      try { return activity.getPackageManager().canRequestPackageInstalls(); } catch (Exception e) { return false; }
    }

    private void launchInstallFlow() {
      if (!isAlive(activity) || downloadedFile == null || !downloadedFile.exists()) return;
      if (!canInstallPackages()) {
        pendingPermInstall[0] = true;
        Toast.makeText(activity, R.string.ui_update_allow_install_hint, Toast.LENGTH_LONG).show();
        try {
          Intent it = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + activity.getPackageName()));
          activity.startActivity(it);
        } catch (Exception e) {
          try { activity.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
        h.removeCallbacks(installPermPoll);
        h.postDelayed(installPermPoll, 900L);
        return;
      }
      doInstallNow();
    }

    private void doInstallNow() {
      if (!isAlive(activity) || downloadedFile == null) return;
      boolean ok = LocalApkInstaller.install(activity, downloadedFile);
      Toast.makeText(activity, ok ? R.string.toast_install_local_started : R.string.toast_install_local_fail,
        Toast.LENGTH_SHORT).show();
    }

    private static void cleanupStaleUpdateFiles(File dir, File keepApk, File keepPart) {
      try {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
          if (f == null || !f.isFile()) continue;
          String n = f.getName();
          if (!n.startsWith("LiteControl-") || !n.endsWith(".apk") && !n.endsWith(".apk.part")) continue;
          if (keepApk != null && f.equals(keepApk)) continue;
          if (keepPart != null && f.equals(keepPart)) continue;
          try { if (!f.delete()) top.saymzx.easycontrol.app.helper.AppLog.ignored(new IOException("delete stale apk failed: " + f)); }
          catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }

    private void postDownloadFail(String msg) {
      h.post(() -> {
        if (dismissed) return;
        downloading = false;
        applySelectionVisuals();
        primaryBtn.setEnabled(true);
        primaryBtn.setAlpha(1f);
        secondaryBtn.setText(R.string.ui_update_later);
        primaryBtn.setText(R.string.ui_update_retry_download);
        progressLabel.setTextColor(UiTheme.error(activity));
        progressLabel.setText(activity.getString(R.string.ui_update_download_failed, msg));
      });
    }

    private void dismissQuietly() {
      try { sheet.rawDialog().dismiss(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }
}
