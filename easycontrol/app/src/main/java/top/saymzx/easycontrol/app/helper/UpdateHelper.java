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
import java.util.concurrent.atomic.AtomicInteger;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.AppData;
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
    new Source("gh-proxy.com", "https://gh-proxy.com/"),
    new Source("ghproxy.net", "https://ghproxy.net/"),
    new Source("ghfast.top", "https://ghfast.top/")
  };

  public static final class ReleaseInfo {
    public String tag;
    public String version;
    public String apkUrl;
    public String notes;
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
    new Thread(() -> {
      ReleaseInfo result = null;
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
            ReleaseInfo info = new ReleaseInfo();
            info.tag = tag;
            info.version = (tag.startsWith("v") || tag.startsWith("V")) ? tag.substring(1) : tag;
            info.notes = obj.optString("body", "");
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
            if (apkUrl == null) {
              // 按仓库命名惯例兜底
              apkUrl = "https://github.com/smanx/litecontrol/releases/download/" + tag + "/LiteControl-" + info.version + ".apk";
            }
            info.apkUrl = apkUrl;
            result = info;
          }
        }
      } catch (Exception ignored) {
      } finally {
        if (conn != null) conn.disconnect();
      }
      final ReleaseInfo out = result;
      UI.post(() -> cb.onResult(out));
    }, "litecontrol-update-fetch").start();
  }

  private static String readText(InputStream is) throws IOException {
    if (is == null) return "";
    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
    byte[] buf = new byte[4096];
    int n;
    try {
      while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
    } finally {
      try { is.close(); } catch (Exception ignored) {}
    }
    return new String(bos.toByteArray(), "UTF-8");
  }

  static boolean isNewerVersion(String remote, String current) {
    if (remote == null || current == null) return false;
    String r = remote.trim().replaceFirst("^[vV]", "");
    String c = current.trim().replaceFirst("^[vV]", "");
    String[] rp = r.split("[._\\-]");
    String[] cp = c.split("[._\\-]");
    try {
      int len = Math.max(rp.length, cp.length);
      for (int i = 0; i < len; i++) {
        int rv = i < rp.length ? Integer.parseInt(rp[i].replaceAll("[^0-9].*$", "").isEmpty() ? "0" : rp[i].replaceAll("[^0-9].*$", "")) : 0;
        int cv = i < cp.length ? Integer.parseInt(cp[i].replaceAll("[^0-9].*$", "").isEmpty() ? "0" : cp[i].replaceAll("[^0-9].*$", "")) : 0;
        if (rv != cv) return rv > cv;
      }
      return false;
    } catch (Exception e) {
      return !r.equals(c);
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
      try { if (conn.getInputStream() != null) conn.getInputStream().close(); } catch (Exception ignored) {}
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
    TextView secondaryBtn, primaryBtn, testStatusLabel, progressLabel;
    ProgressBar progressBar;
    LinearLayout progressBox;
    LinearLayout sourceBox;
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
      this.selectedIdx = Math.max(0, Math.min(SOURCES.length - 1, prefs().getInt("source_idx", 0)));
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

      // 更新说明卡片（精简限 4 行）
      String notes = cleanNotes(info.notes);
      if (!notes.isEmpty()) {
        TextView noteTv = new TextView(c);
        noteTv.setText(notes);
        noteTv.setTextSize(11.5f);
        noteTv.setTextColor(UiTheme.textSecondary(c));
        noteTv.setMaxLines(4);
        noteTv.setEllipsize(TextUtils.TruncateAt.END);
        noteTv.setLineSpacing(0, 1.12f);
        noteTv.setPadding(UiTheme.dp(c, 10f), UiTheme.dp(c, 8f), UiTheme.dp(c, 10f), UiTheme.dp(c, 8f));
        noteTv.setBackground(UiTheme.round(UiTheme.surfaceSubtle(c), UiTheme.dp(c, 11f)));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.bottomMargin = UiTheme.dp(c, 12f);
        noteTv.setLayoutParams(nlp);
        content.addView(noteTv);
      }

      // 下载源标题 + 重新测速按钮
      LinearLayout srcHeader = new LinearLayout(c);
      srcHeader.setOrientation(LinearLayout.HORIZONTAL);
      srcHeader.setGravity(Gravity.CENTER_VERTICAL);
      TextView srcTitle = new TextView(c);
      srcTitle.setText(R.string.ui_update_src_title);
      srcTitle.setTextSize(13.5f);
      srcTitle.setTypeface(Typeface.DEFAULT_BOLD);
      srcTitle.setTextColor(UiTheme.text(c));
      srcHeader.addView(srcTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

      TextView reTest = new TextView(c);
      reTest.setText(R.string.ui_update_retest);
      reTest.setTextSize(12f);
      reTest.setTextColor(UiTheme.primaryText(c));
      reTest.setGravity(Gravity.CENTER);
      int rPad = UiTheme.dp(c, 6f);
      reTest.setPadding(rPad, rPad / 2, rPad, rPad / 2);
      reTest.setBackground(UiTheme.rippleBorderless(UiTheme.color(c, R.color.ui_ripple_neutral)));
      reTest.setOnClickListener(v -> { if (!downloading) startLatencyTests(); });
      srcHeader.addView(reTest);
      content.addView(srcHeader);

      testStatusLabel = new TextView(c);
      testStatusLabel.setText(R.string.ui_update_testing_sub);
      testStatusLabel.setTextSize(11.5f);
      testStatusLabel.setTextColor(UiTheme.textSecondary(c));
      LinearLayout.LayoutParams tslLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      tslLp.topMargin = UiTheme.dp(c, 2f);
      tslLp.bottomMargin = UiTheme.dp(c, 8f);
      testStatusLabel.setLayoutParams(tslLp);
      content.addView(testStatusLabel);

      // 镜像列表
      sourceBox = new LinearLayout(c);
      sourceBox.setOrientation(LinearLayout.VERTICAL);
      for (int i = 0; i < SOURCES.length; i++) {
        final int idx = i;
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(UiTheme.dp(c, 10f), UiTheme.dp(c, 8f), UiTheme.dp(c, 10f), UiTheme.dp(c, 8f));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = UiTheme.dp(c, 6f);
        row.setLayoutParams(rlp);
        row.setBackground(UiTheme.rippleBorderless(UiTheme.color(c, R.color.ui_ripple_neutral)));

        // 左侧 radio 圆环
        FrameLayout radioBox = new FrameLayout(c);
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(UiTheme.dp(c, 20f), UiTheme.dp(c, 20f));
        rbLp.setMarginEnd(UiTheme.dp(c, 10f));
        radioBox.setLayoutParams(rbLp);
        View outer = new View(c);
        FrameLayout.LayoutParams oLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        outer.setLayoutParams(oLp);
        View inner = new View(c);
        FrameLayout.LayoutParams iLp = new FrameLayout.LayoutParams(UiTheme.dp(c, 10f), UiTheme.dp(c, 10f), Gravity.CENTER);
        inner.setLayoutParams(iLp);
        radioBox.addView(outer);
        radioBox.addView(inner);
        outerRings[i] = outer;
        innerDots[i] = inner;
        row.addView(radioBox);

        // 中间名称与副标题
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

        // 右侧延迟状态
        TextView latTv = new TextView(c);
        latTv.setText(R.string.ui_update_latency_testing);
        latTv.setTextSize(12f);
        latTv.setTypeface(Typeface.DEFAULT_BOLD);
        latTv.setTextColor(UiTheme.textSecondary(c));
        latTv.setGravity(Gravity.END);
        latencies[i] = 0;
        latencyTvs[i] = latTv;
        row.addView(latTv);

        row.setOnClickListener(v -> { if (!downloading) selectSource(idx); });
        rows[i] = row;
        sourceBox.addView(row);
      }
      content.addView(sourceBox);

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

    private static String cleanNotes(String raw) {
      if (raw == null) return "";
      String s = raw.replace("\r", "").replace("**", "").trim();
      if (s.length() > 260) s = s.substring(0, 260) + "…";
      return s;
    }

    private void selectSource(int idx) {
      selectedIdx = idx;
      prefs().edit().putInt("source_idx", idx).apply();
      applySelectionVisuals();
    }

    private void applySelectionVisuals() {
      Context c = activity;
      for (int i = 0; i < rows.length; i++) {
        if (rows[i] == null) continue;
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

    // ===== 并发测速 =====
    private void startLatencyTests() {
      if (dismissed) return;
      final int round = speedTestRound.incrementAndGet();
      Context c = activity;
      testStatusLabel.setText(R.string.ui_update_testing_sub);
      for (int i = 0; i < SOURCES.length; i++) {
        latencyTvs[i].setText(R.string.ui_update_latency_testing);
        latencyTvs[i].setTextColor(UiTheme.textSecondary(c));
        latencies[i] = 0;
      }
      final AtomicInteger finished = new AtomicInteger(0);
      for (int i = 0; i < SOURCES.length; i++) {
        final int idx = i;
        final String testUrl = SOURCES[i].wrap(info.apkUrl);
        new Thread(() -> {
          long ms = measureLatencyMs(testUrl);
          h.post(() -> {
            if (dismissed || round != speedTestRound.get()) return;
            latencies[idx] = ms;
            TextView tv = latencyTvs[idx];
            if (tv != null) {
              if (ms >= 0) {
                tv.setText(ms + " ms");
                tv.setTextColor(ms < 800 ? UiTheme.success(c) : UiTheme.warning(c));
              } else {
                tv.setText(R.string.ui_update_unreachable);
                tv.setTextColor(UiTheme.error(c));
              }
            }
            if (finished.incrementAndGet() == SOURCES.length) onAllLatencyDone();
          });
        }, "update-latency-" + i).start();
      }
    }

    private void onAllLatencyDone() {
      if (dismissed) return;
      // 若当前选中的源不可达，自动切到延迟最低的可用源
      int bestIdx = -1;
      long bestMs = Long.MAX_VALUE;
      for (int i = 0; i < latencies.length; i++) {
        if (latencies[i] >= 0 && latencies[i] < bestMs) { bestMs = latencies[i]; bestIdx = i; }
      }
      testStatusLabel.setText(bestIdx >= 0 ? R.string.ui_update_src_test_done : R.string.ui_update_unreachable);
      if (bestIdx >= 0 && latencies[selectedIdx] < 0 && !downloading) {
        selectSource(bestIdx);
        testStatusLabel.setText(R.string.ui_update_src_auto_best);
      }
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
      new Thread(() -> {
        File dir = new File(activity.getApplicationContext().getExternalFilesDir(null), "update");
        if (!dir.exists() && !dir.mkdirs()) { postDownloadFail("dir create failed"); return; }
        File partFile = new File(dir, "LiteControl-" + info.version + ".apk.part");
        File outFile = new File(dir, "LiteControl-" + info.version + ".apk");
        if (partFile.exists()) partFile.delete();
        HttpURLConnection conn = null;
        FileOutputStream fos = null;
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
          long contentLen = conn.getContentLengthLong();
          InputStream is = conn.getInputStream();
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
          if (!downloadCanceled) {
            if (totalRead <= 0) throw new IOException("empty file");
            if (outFile.exists()) outFile.delete();
            if (!partFile.renameTo(outFile)) throw new IOException("rename failed");
            downloadedFile = outFile;
          }
        } catch (Exception e) {
          errMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } finally {
          if (fos != null) { try { fos.close(); } catch (Exception ignored) {} }
          if (conn != null) conn.disconnect();
          if (downloadCanceled || errMsg != null) { try { if (partFile.exists()) partFile.delete(); } catch (Exception ignored) {} }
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
      }, "litecontrol-update-download").start();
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
          try { activity.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); } catch (Exception ignored) {}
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
      try { sheet.rawDialog().dismiss(); } catch (Exception ignored) {}
    }
  }
}
