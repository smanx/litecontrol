package top.saymzx.easycontrol.server.helper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/**
 * 记录虚拟屏流（display_id>0）的发起方信息，供控制端「扩展屏管理」区分：
 * 本机 App / 其他 App / 另一台手机发起的流。
 *
 * 控制端启动 scrcpy 前把元数据写入 /data/local/tmp/lc_meta_<token>，ScrcpyLauncher 读取后落到
 * /data/local/tmp/lc_streams/s_<pid>（display_id、pid、client_id、app_pkg、device_name，值已 URL 编码），
 * 会话结束（含 shutdown hook）删除记录。
 */
public final class StreamMetaHelper {
  private static final String META_PREFIX = "/data/local/tmp/lc_meta_";
  private static final File DIR = new File("/data/local/tmp/lc_streams");

  private StreamMetaHelper() {}

  public static File register(String token, int displayId) {
    if (token == null || token.isEmpty() || displayId <= 0) return null;
    File meta = new File(META_PREFIX + token);
    if (!meta.exists()) return null;
    String clientId = "", appPkg = "", deviceName = "";
    try {
      BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(meta), StandardCharsets.UTF_8));
      try {
        String line;
        while ((line = br.readLine()) != null) {
          int eq = line.indexOf('=');
          if (eq <= 0) continue;
          String k = line.substring(0, eq).trim();
          String v = line.substring(eq + 1).trim();
          if ("client_id".equals(k)) clientId = v;
          else if ("app_pkg".equals(k)) appPkg = v;
          else if ("device_name".equals(k)) deviceName = v;
        }
      } finally {
        br.close();
      }
    } catch (Throwable ignored) {
    }
    try { meta.delete(); } catch (Throwable ignored) {}
    try {
      if (!DIR.exists()) DIR.mkdirs();
      int pid = android.os.Process.myPid();
      File rec = new File(DIR, "s_" + pid);
      OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(rec), StandardCharsets.UTF_8);
      try {
        w.write("pid=" + pid + "\n");
        w.write("display_id=" + displayId + "\n");
        w.write("client_id=" + sanitize(clientId) + "\n");
        w.write("app_pkg=" + sanitize(appPkg) + "\n");
        w.write("device_name=" + sanitize(deviceName) + "\n");
      } finally {
        w.close();
      }
      return rec;
    } catch (Throwable ignored) {
      return null;
    }
  }

  public static void unregister(File rec) {
    if (rec == null) return;
    try { rec.delete(); } catch (Throwable ignored) {}
  }

  private static String sanitize(String s) {
    if (s == null) return "";
    return s.replace('\n', ' ').replace('\r', ' ').replace('=', '_').trim();
  }
}
