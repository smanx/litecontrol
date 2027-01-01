package top.saymzx.easycontrol.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import top.saymzx.easycontrol.app.databinding.ActivityLogBinding;
import top.saymzx.easycontrol.app.helper.LogManager;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiScreen;
import top.saymzx.easycontrol.app.ui.UiTheme;
import top.saymzx.easycontrol.app.ui.UiTopBar;

public class LogActivity extends top.saymzx.easycontrol.app.ui.LcActivity {
  private static final int REQUEST_EXPORT_LOG = 1;

  private ActivityLogBinding b;
  private UiTopBar topBar;
  private boolean loading = false;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);
    b = ActivityLogBinding.inflate(getLayoutInflater());
    setContentView(b.getRoot());

    topBar = new UiTopBar(this);
    topBar.setBackVisible(true);
    topBar.setTitle(getString(R.string.ui_log_title));
    topBar.setOnBackClickListener(v -> finish());
    topBar.addAction(R.drawable.ui_ic_refresh, getString(R.string.ui_log_refresh), v -> loadLogs(true));
    b.topBarContainer.addView(topBar);

    b.logScroll.setBackground(UiTheme.roundStroke(UiTheme.surface(this), UiTheme.dp(this, 18f),
      UiTheme.glassBorder(this), UiTheme.strokePx(this, 1f)));
    int pad = UiTheme.dp(this, 12f);
    b.logText.setPadding(pad, pad, pad, pad);
    b.logText.setTextColor(UiTheme.text(this));
    b.logText.setTypeface(Typeface.MONOSPACE);

    buildBottomButtons();
    applyResponsiveLayout();
  }

  private void buildBottomButtons() {
    LinearLayout bar = b.logBottomBar;
    bar.removeAllViews();
    addBarButton(getString(R.string.ui_log_copy), UiButtons.SOFT, v -> copyLogs());
    addBarButton(getString(R.string.ui_log_export), UiButtons.PRIMARY, v -> exportLogs());
    addBarButton(getString(R.string.ui_log_clear), UiButtons.DANGER, v -> confirmClearLogs());
  }

  private void addBarButton(String text, int style, android.view.View.OnClickListener listener) {
    android.widget.TextView btn = UiButtons.create(this, text, style, listener);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiTheme.dp(this, 44f), 1f);
    lp.setMargins(UiTheme.dp(this, 4f), 0, UiTheme.dp(this, 4f), 0);
    b.logBottomBar.addView(btn, lp);
  }

  private void applyResponsiveLayout() {
    if (b == null) return;
    boolean land = UiScreen.isLandscape(this);
    if (topBar != null) topBar.setCompact(land);
    int screenW = getResources().getDisplayMetrics().widthPixels;
    int targetW = land ? Math.min(screenW - UiTheme.dp(this, 32f), UiTheme.dp(this, 860f))
      : screenW - UiTheme.dp(this, 32f);
    int margin = land ? Math.max(0, (screenW - targetW) / 2) : UiTheme.dp(this, 16f);
    ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) b.logBodyContainer.getLayoutParams();
    lp.setMargins(margin, lp.topMargin, margin, lp.bottomMargin);
    b.logBodyContainer.setLayoutParams(lp);
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    applyResponsiveLayout();
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (ViewTools.recreateIfLocaleChanged(this)) return;
    loadLogs(true);
  }

  private void loadLogs(boolean scrollToBottom) {
    if (loading || b == null) return;
    loading = true;
    new Thread(() -> {
      final String raw = LogManager.readAll();
      // 页面只渲染最近 120KB，避免超大日志在单个 TextView 中排版绘制导致主线程 ANR；完整内容走复制/导出
      final String content;
      if (raw.length() > 120000) {
        int start = raw.length() - 120000;
        int nl = raw.indexOf('\n', start);
        if (nl > start && nl < raw.length() - 1) start = nl + 1;
        content = getString(R.string.ui_log_preview_truncated) + "\n" + raw.substring(start);
      } else {
        content = raw;
      }
      final long size = LogManager.getSizeBytes();
      final int maxMb = LogManager.getMaxSizeMb();
      runOnUiThread(() -> {
        loading = false;
        if (isFinishing() || isDestroyed() || b == null) return;
        b.logText.setText(content.isEmpty() ? getString(R.string.ui_log_empty) : content);
        b.logText.setTextColor(content.isEmpty() ? UiTheme.textSecondary(this) : UiTheme.text(this));
        topBar.setSubtitle(getString(R.string.ui_log_subtitle_fmt, LogManager.formatSize(size), maxMb));
        if (scrollToBottom) b.logScroll.post(() -> b.logScroll.fullScroll(android.view.View.FOCUS_DOWN));
      });
    }, "log-page-read").start();
  }

  private void copyLogs() {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.ui_log_copy_size_title))
      .setSubtitle(getString(R.string.ui_log_copy_size_sub))
      .useVerticalButtons();
    sheet.addButton(getString(R.string.ui_log_copy_10k), UiBottomSheetDialog.BUTTON_PRIMARY,
      () -> copyLogsWithLimit(10 * 1024));
    sheet.addButton(getString(R.string.ui_log_copy_100k), UiBottomSheetDialog.BUTTON_SECONDARY,
      () -> copyLogsWithLimit(100 * 1024));
    sheet.addButton(getString(R.string.ui_log_copy_1m), UiBottomSheetDialog.BUTTON_SECONDARY,
      () -> copyLogsWithLimit(1024 * 1024));
    sheet.addButton(getString(R.string.ui_log_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, (Runnable) null);
    sheet.show();
  }

  private void copyLogsWithLimit(final int limitBytes) {
    new Thread(() -> {
      String content = LogManager.readTailBytes(limitBytes);
      // Android 剪贴板 Binder 事务上限约 1MB（UTF-16 按 2 字节/字符计算），超过会 TransactionTooLargeException
      final int MAX_CLIP_CHARS = 450_000;
      boolean limited = false;
      if (content.length() > MAX_CLIP_CHARS) {
        int start = content.length() - MAX_CLIP_CHARS;
        int nl = content.indexOf('\n', start);
        if (nl > start && nl < content.length() - 1) start = nl + 1;
        content = content.substring(start);
        limited = true;
      }
      final String toCopy = content;
      final boolean wasLimited = limited;
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        if (toCopy.trim().isEmpty()) {
          Toast.makeText(this, R.string.ui_log_copy_empty, Toast.LENGTH_SHORT).show();
          return;
        }
        try {
          ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
          if (cm == null) {
            Toast.makeText(this, R.string.ui_log_copy_failed, Toast.LENGTH_SHORT).show();
            return;
          }
          cm.setPrimaryClip(ClipData.newPlainText("litecontrol_log", toCopy));
          Toast.makeText(this, wasLimited ? R.string.ui_log_copy_limited : R.string.ui_log_copied,
            Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
          Toast.makeText(this, R.string.ui_log_copy_failed, Toast.LENGTH_SHORT).show();
        }
      });
    }, "log-page-copy").start();
  }

  private void exportLogs() {
    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
    intent.setType("text/plain");
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
    intent.putExtra(Intent.EXTRA_TITLE, "litecontrol_log_" + ts + ".log");
    try {
      startActivityForResult(intent, REQUEST_EXPORT_LOG);
    } catch (Exception e) {
      Toast.makeText(this, R.string.ui_log_export_failed, Toast.LENGTH_SHORT).show();
    }
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (requestCode != REQUEST_EXPORT_LOG) return;
    if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
    final Uri uri = data.getData();
    new Thread(() -> {
      boolean ok = false;
      try (OutputStream os = getContentResolver().openOutputStream(uri)) {
        if (os != null) ok = LogManager.writeTo(os);
      } catch (Exception ignored) {
      }
      final boolean success = ok;
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        Toast.makeText(this, success ? R.string.ui_log_export_success : R.string.ui_log_export_failed,
          Toast.LENGTH_LONG).show();
        loadLogs(false);
      });
    }, "log-page-export").start();
  }

  private void confirmClearLogs() {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false)
      .setTitle(getString(R.string.ui_log_clear_title))
      .setSubtitle(getString(R.string.ui_log_clear_msg));
    sheet.addButton(getString(R.string.ui_log_cancel), UiBottomSheetDialog.BUTTON_SECONDARY, (Runnable) null);
    sheet.addButton(getString(R.string.ui_log_clear), UiBottomSheetDialog.BUTTON_DANGER, (Runnable) () -> new Thread(() -> {
      final boolean ok = LogManager.clear();
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        Toast.makeText(this, ok ? R.string.ui_log_cleared : R.string.ui_log_clear_failed, Toast.LENGTH_SHORT).show();
        loadLogs(true);
      });
    }, "log-page-clear").start());
    sheet.show();
  }
}
