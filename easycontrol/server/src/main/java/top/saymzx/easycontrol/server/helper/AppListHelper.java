/*
 * 独立入口：由 app_process 启动，输出被控端所有应用（包名 + 应用名称 + 版本名 + 安装包字节数）。
 * 输出格式每行：APP|<包名>|<应用名称>|<版本名>|<安装包字节数（含分裂包）>
 * 主控端据此在列表中显示包名、名称、版本与安装包大小，并支持模糊匹配。
 */
package top.saymzx.easycontrol.server.helper;

public final class AppListHelper {

  // stdout 在此环境被以 UTF-16 编码，中文会乱码；改为写 UTF-8 临时文件，主控端用 adb cat 读取
  private static final java.util.List<String> lines = new java.util.ArrayList<>();

  private static void out(String s) {
    lines.add(s);
  }

  public static void main(String[] args) {
    try {
      // app_process 的主线程默认没有 Looper，创建系统 Context 需要先准备 Looper
      try { android.os.Looper.prepare(); } catch (Throwable ignored) { }
      android.content.Context context = null;
      // 方式1：AppGlobals.getInitialApplication()
      try {
        Class<?> appGlobals = Class.forName("android.app.AppGlobals");
        Object app = appGlobals.getMethod("getInitialApplication").invoke(null);
        if (app instanceof android.content.Context) context = (android.content.Context) app;
      } catch (Throwable ignored) { }
      // 方式2：ActivityThread.systemMain + getSystemContext
      if (context == null) {
        Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
        Object activityThread = activityThreadClass.getMethod("systemMain").invoke(null);
        context = (android.content.Context) activityThreadClass.getMethod("getSystemContext").invoke(activityThread);
      }
      if (context == null) throw new IllegalStateException("no context");
      android.content.pm.PackageManager pm = context.getPackageManager();
      // 一次查询所有带桌面启动入口的包名集合（避免逐包 queryIntentActivities 的数百次 IPC 开销）
      java.util.Set<String> launchableSet = new java.util.HashSet<>();
      try {
        android.content.Intent lit = new android.content.Intent(android.content.Intent.ACTION_MAIN)
          .addCategory(android.content.Intent.CATEGORY_LAUNCHER);
        java.util.List<android.content.pm.ResolveInfo> lris = pm.queryIntentActivities(lit, 0);
        if (lris != null) {
          for (android.content.pm.ResolveInfo ri : lris) {
            if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null)
              launchableSet.add(ri.activityInfo.packageName);
          }
        }
      } catch (Throwable ignored) { }
      // 一次批量取 PackageInfo（含 versionName 与 applicationInfo），避免逐包 IPC 查询
      java.util.List<android.content.pm.PackageInfo> pkgs = pm.getInstalledPackages(0);
      for (android.content.pm.PackageInfo pi : pkgs) {
        android.content.pm.ApplicationInfo app = pi.applicationInfo;
        if (app == null) continue;
        String name = "";
        try {
          CharSequence label = pm.getApplicationLabel(app);
          if (label != null) name = label.toString();
        } catch (Throwable ignored) {
        }
        // 去掉可能导致解析错乱的换行/竖线
        name = name.replace("\n", " ").replace("\r", " ").replace("|", " ");
        String ver = pi.versionName == null ? "" : pi.versionName.replace("\n", " ").replace("\r", " ").replace("|", " ").trim();
        // 安装包大小：base.apk + split APK 文件元数据长度累加（只 stat 不读文件内容，微秒级）
        long apkSize = 0;
        try {
          if (app.sourceDir != null) apkSize += new java.io.File(app.sourceDir).length();
          if (app.splitSourceDirs != null) {
            for (String sd : app.splitSourceDirs) if (sd != null) apkSize += new java.io.File(sd).length();
          }
        } catch (Throwable ignored) { }
        out("APP|" + pi.packageName + "|" + name + "|" + ver + "|" + apkSize + "|" + (launchableSet.contains(pi.packageName) ? "1" : "0"));
      }
    } catch (Throwable t) {
      Throwable root = t;
      while (root.getCause() != null) root = root.getCause();
      out("ERR|" + root.getClass().getName() + ": " + (root.getMessage() == null ? "" : root.getMessage()));
    } finally {
      // 写 UTF-8 文件（stdout 通道会破坏中文编码）
      java.io.FileOutputStream fos = null;
      try {
        String outPath = (args != null && args.length > 0 && args[0] != null && args[0].startsWith("/data/local/tmp/"))
          ? args[0] : "/data/local/tmp/easycontrol_applist.txt";
        fos = new java.io.FileOutputStream(outPath);
        for (String line : lines) fos.write((line + "\n").getBytes("UTF-8"));
      } catch (Throwable ignored) {
      } finally {
        if (fos != null) try { fos.close(); } catch (Throwable ignored) { }
      }
    }
  }
}
