package top.saymzx.easycontrol.app.client.tools;

import android.app.Activity;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 目标端编码器不支持的诊断与醒目提示：
 * 读取被控端 scrcpy 服务端本次启动之后产生的错误日志（不清空设备日志），
 * 匹配编码器初始化失败特征（如 Failed to initialize video/av01、createEncoderByType 异常栈等），
 * 命中时弹出明确的「目标不支持当前编码格式」对话框，替代笼统的连接断开/原始异常提示。
 */
public final class StreamCodecErrorHelper {
  private StreamCodecErrorHelper() {}

  // 防止同一失败在多个线程（连接回调、播放线程、断开回调）里重复弹框
  private static volatile long lastDialogShownAt = 0;

  public static String labelOf(String codec) {
    if ("av1".equals(codec)) return "AV1";
    if ("h265".equals(codec)) return "H.265";
    return "H.264";
  }

  /**
   * 在被控端 logcat 的 scrcpy 标签里查找 sinceStamp（MM-DD HH:MM:SS，可空）之后的编码器初始化错误。
   * 返回匹配到的关键日志行；未匹配或读取失败返回 null。
   */
  /** 失败时把本次启动之后目标端 scrcpy 相关的告警/错误尾部写入应用日志，便于离线诊断。 */
  public static void dumpTargetStreamLogs(top.saymzx.easycontrol.app.adb.Adb adb, String sinceStamp) {
    if (adb == null) return;
    try {
      String out = adb.runAdbCmd("logcat -d -v time -t 400 -s scrcpy AndroidRuntime:E *:S");
      if (out == null || out.trim().isEmpty()) {
        out = adb.runAdbCmd("logcat -d -v time -t 150");
      }
      if (out == null || out.isEmpty()) return;
      String sinceSec = normalizeStamp(sinceStamp);
      java.util.ArrayList<String> tail = new java.util.ArrayList<>();
      for (String rawLine : out.split("\n")) {
        String line = rawLine == null ? "" : rawLine.trim();
        if (line.length() < 14 || line.startsWith("---")) continue;
        if (!sinceSec.isEmpty() && line.substring(0, 14).compareTo(sinceSec) < 0) continue;
        if (line.length() > 400) line = line.substring(0, 400);
        tail.add(line);
        if (tail.size() > 50) tail.remove(0);
      }
      if (!tail.isEmpty()) {
        StringBuilder sb = new StringBuilder();
        for (String l : tail) sb.append('\n').append(l);
        top.saymzx.easycontrol.app.helper.LogManager.w("Easycontrol_stream",
          "target logcat tail (" + tail.size() + " lines since " + sinceSec + "):" + sb);
      }
    } catch (Exception ignored) {
    }
  }

  private static String normalizeStamp(String stamp) {
    if (stamp == null) return "";
    String s = stamp.trim();
    return s.length() > 14 ? s.substring(0, 14) : s;
  }

  public static String findTargetCodecError(top.saymzx.easycontrol.app.adb.Adb adb, String sinceStamp) {
    if (adb == null) return null;
    try {
      String out = adb.runAdbCmd("logcat -d -v time -t 200 -s scrcpy");
      if (out == null || out.isEmpty()) return null;
      String sinceSec = normalizeStamp(sinceStamp);
      String found = null;
      for (String rawLine : out.split("\n")) {
        String line = rawLine == null ? "" : rawLine.trim();
        if (line.length() < 14 || line.startsWith("---")) continue;
        if (!sinceSec.isEmpty() && line.substring(0, 14).compareTo(sinceSec) < 0) continue;
        String lower = line.toLowerCase(Locale.ROOT);
        boolean hit =
          (lower.contains("failed to initialize") && (lower.contains("video/") || lower.contains("codec") || lower.contains("encoder")))
            || lower.contains("createencoderbytype")
            || lower.contains("encoderexception")
            || lower.contains("could not create encoder")
            || lower.contains("failed to create encoder")
            || (lower.contains("video/") && (lower.contains("illegalargumentexception") || lower.contains("codecexception")))
            || (lower.contains("surfaceencoder") && lower.contains("exception"));
        if (hit) {
          found = line.length() > 160 ? line.substring(0, 160) : line;
        }
      }
      return found;
    } catch (Exception e) {
      return null;
    }
  }

  /** 弹出醒目的「目标不支持当前编码格式」底部圆角对话框；若宿主 Activity 已销毁则降级为长 Toast 保底。 */
  public static void showCodecUnsupportedDialog(Activity preferredHost, String codec) {
    long now = System.currentTimeMillis();
    synchronized (StreamCodecErrorHelper.class) {
      if (now - lastDialogShownAt < 10_000L) return;
      lastDialogShownAt = now;
    }
    AppData.uiHandler.post(() -> {
      try {
        android.content.Context ctx = AppData.applicationContext;
        String suggest = "h265".equals(codec) ? "H.264" : ("h264".equals(codec) ? "H.265" : "H.264 / H.265");
        String msg = ctx.getString(R.string.codec_unsupported_message, labelOf(codec), suggest);
        Activity act = pickActivity(preferredHost);
        if (act == null) {
          Toast.makeText(ctx, ctx.getString(R.string.codec_unsupported_title) + "\n" + msg, Toast.LENGTH_LONG).show();
          return;
        }
        UiBottomSheetDialog sheet = new UiBottomSheetDialog(act, false)
          .setTitle(act.getString(R.string.codec_unsupported_title))
          .setSubtitle(act.getString(R.string.codec_unsupported_subtitle, labelOf(codec)))
          .setCloseVisible(false);

        TextView body = new TextView(act);
        body.setText(msg);
        body.setTextSize(14.5f);
        body.setTextColor(UiTheme.text(act));
        body.setLineSpacing(0f, 1.25f);
        int px = UiTheme.dp(act, 20f);
        body.setPadding(px, UiTheme.dp(act, 2f), px, UiTheme.dp(act, 6f));
        sheet.setScrollContent(body, 300f);

        sheet.addButton(act.getString(R.string.codec_unsupported_ok), UiBottomSheetDialog.BUTTON_PRIMARY, (Runnable) null);
        sheet.show();
      } catch (Exception e) {
        try {
          Toast.makeText(AppData.applicationContext, AppData.applicationContext.getString(R.string.codec_unsupported_title),
            Toast.LENGTH_LONG).show();
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
    });
  }

  private static Activity pickActivity(Activity preferred) {
    if (isValidActivity(preferred)) return preferred;
    Activity main = AppData.mainActivity;
    return isValidActivity(main) ? main : null;
  }

  private static boolean isValidActivity(Activity a) {
    return a != null && !a.isFinishing() && (android.os.Build.VERSION.SDK_INT < 17 || !a.isDestroyed());
  }
}
