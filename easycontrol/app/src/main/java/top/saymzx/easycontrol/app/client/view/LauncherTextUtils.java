package top.saymzx.easycontrol.app.client.view;

/** 启动器/设备信息文本解析的小工具方法集合（从 RemoteLauncherActivity 抽离）。 */
final class LauncherTextUtils {
  private LauncherTextUtils() {}

  static String secText(String all, String from, String to) {
    int a = all.indexOf(from);
    if (a < 0) return "";
    a += from.length();
    int b = to != null ? all.indexOf(to, a) : -1;
    return b >= 0 ? all.substring(a, b) : all.substring(a);
  }

  static String fmtGbFromKb(long kb) {
    if (kb <= 0) return "0 GB";
    return String.format(java.util.Locale.ROOT, "%.1f GB", kb / 1048576f);
  }

  private static final java.util.regex.Pattern INT_PATTERN = java.util.regex.Pattern.compile("-?\\d+");

  static int firstInt(String s) {
    try {
      java.util.regex.Matcher m = INT_PATTERN.matcher(s);
      return m.find() ? Integer.parseInt(m.group()) : -1;
    } catch (Exception e) { return -1; }
  }
}
