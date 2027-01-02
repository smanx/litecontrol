/*
 * 独立入口：由 app_process 以 shell(uid 2000) 身份运行，为「远端启动器」模式提供：
 * 1) icons <结果txt路径> <边长px>：导出被控所有带桌面入口(LAUNCHER)应用的真实图标 PNG Base64 行 ICON|pkg|base64（纯 ASCII，UTF-8 文件）。
 * 2) tasks <结果txt路径> <displayId>：查询指定虚拟屏上存活的任务列表，按最近使用顺序输出 TASK|taskId|pkg 行。
 * 3) remove <结果txt路径> <taskId:pkg> ...：按 taskId 移除任务（失败/无 taskId 时降级 force-stop 对应 pkg）。
 */
package top.saymzx.easycontrol.server.helper;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.IBinder;
import android.util.Base64;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class LauncherHostHelper {
  public static void main(String[] args) {
    try {
      Class<?> vm = Class.forName("dalvik.system.VMRuntime");
      Object rt = vm.getMethod("getRuntime").invoke(null);
      vm.getMethod("setHiddenApiExemptions", String[].class).invoke(rt, (Object) new String[]{"L"});
    } catch (Throwable ignored) {}

    if (args != null && args.length >= 1 && "switch_daemon".equals(args[0])) {
      try { runSwitchDaemon(); } catch (Throwable ignored) {}
      return;
    }
    if (args != null && args.length >= 1 && "daemon".equals(args[0])) {
      try { runHelperDaemon(); } catch (Throwable ignored) {}
      return;
    }
    if (args == null || args.length < 2) return;
    String mode = args[0];
    String outFile = args[1];
    try {
      if ("icons".equals(mode)) {
        exportIcons(outFile, args.length >= 3 ? Integer.parseInt(args[2]) : 96,
          args.length >= 4 ? args[3] : null);
      } else if ("tasks".equals(mode)) {
        listTasks(outFile, Integer.parseInt(args[2]));
      } else if ("tasks_all".equals(mode)) {
        listAllTasks(outFile);
      } else if ("remove".equals(mode)) {
        removeTasks(outFile, args);
      } else if ("front".equals(mode) && args.length >= 3) {
        // front <outFile> <pkg> [displayId]：把指定包在本会话 VD 上的后台存活任务整体 moveTaskToFront 提前台（不重启不杀进程）
        int disp = args.length >= 4 ? Integer.parseInt(args[3]) : -1;
        frontTask(outFile, args[2], disp);
      } else if ("move_main".equals(mode) && args.length >= 3) {
        moveTasksToMainDisplay(outFile, args, 2);
      }
    } catch (Throwable t) {
      try { writeLines(outFile, Collections.singletonList("ERR|" + safeErr(t))); } catch (Throwable ignored) {}
    }
  }

  private static String safeErr(Throwable t) {
    String msg = t.toString();
    if (msg == null) msg = t.getClass().getSimpleName();
    msg = msg.replace("|", " ").replace("\n", " ").replace("\r", " ");
    if (msg.length() > 140) msg = msg.substring(0, 140);
    return msg;
  }

  // 常驻 helper 守护：单次 app_process 启动后循环处理 stdin 指令，复用同一 JVM 与已加载的 PackageManager 上下文，
  // 避免 icons/tasks/remove 每次冷启 JVM（约 1 秒级）。协议：启动输出 READY；每条指令输出若干行结果，以 #END 结束并 flush。
  private static void runHelperDaemon() throws Exception {
    java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(System.in, "UTF-8"));
    System.out.print("READY\n");
    System.out.flush();
    String line;
    while ((line = br.readLine()) != null) {
      line = line.trim();
      if (line.isEmpty()) continue;
      List<String> out = new ArrayList<>();
      try {
        String[] parts = line.split("\\s+");
        String mode = parts[0];
        if ("icons".equals(mode)) {
          int size = parts.length >= 2 ? Integer.parseInt(parts[1]) : 96;
          String filter = parts.length >= 3 ? parts[2] : null;
          out.addAll(exportIconsList(size, filter));
        } else if ("tasks".equals(mode)) {
          out.addAll(listTasksList(Integer.parseInt(parts[1])));
        } else if ("tasks_all".equals(mode)) {
          out.addAll(listAllTasksList());
        } else if ("remove".equals(mode)) {
          // 复用 one-shot 的 "remove <outFile> <tokens...>" 参数布局：tokens 从 index 2 开始
          String[] rargs = new String[parts.length + 1];
          rargs[0] = "remove";
          rargs[1] = "";
          for (int i = 1; i < parts.length; i++) rargs[i + 1] = parts[i];
          out.addAll(removeTasksList(rargs));
        } else {
          out.add("ERR|unknown cmd");
        }
      } catch (Throwable t) {
        out.add("ERR|" + safeErr(t));
      }
      StringBuilder sb = new StringBuilder();
      for (String l : out) { sb.append(l).append('\n'); }
      sb.append("#END\n");
      System.out.print(sb);
      System.out.flush();
    }
  }

  private static Context getContext() throws Exception {
    Context ctx = null;
    try {
      Object app = Class.forName("android.app.AppGlobals").getMethod("getInitialApplication").invoke(null);
      if (app instanceof Context) ctx = (Context) app;
    } catch (Throwable ignored) {}
    if (ctx == null) {
      try { android.os.Looper.prepare(); } catch (Throwable ignored) {}
      Class<?> at = Class.forName("android.app.ActivityThread");
      Object sys = at.getMethod("systemMain").invoke(null);
      ctx = (Context) at.getMethod("getSystemContext").invoke(sys);
    }
    return ctx;
  }

  private static Set<String> launchablePackages(PackageManager pm) {
    Set<String> set = new HashSet<>();
    try {
      Intent it = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
      List<ResolveInfo> list = pm.queryIntentActivities(it, 0);
      if (list != null) {
        for (ResolveInfo ri : list) {
          if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null)
            set.add(ri.activityInfo.packageName);
        }
      }
    } catch (Throwable ignored) {}
    return set;
  }

  private static void exportIcons(String outFile, int sizePx, String filterCsv) throws Exception {
    writeLines(outFile, exportIconsList(sizePx, filterCsv));
  }

  // filterCsv 非空时只导出指定包（逗号分隔），避免每次为几个缺失图标导出全量图标
  private static List<String> exportIconsList(int sizePx, String filterCsv) throws Exception {
    Context ctx = getContext();
    PackageManager pm = ctx.getPackageManager();
    Set<String> launchable = launchablePackages(pm);
    List<String> pkgs;
    if (filterCsv != null && !filterCsv.isEmpty()) {
      Set<String> want = new HashSet<>();
      for (String p : filterCsv.split(",")) { p = p.trim(); if (!p.isEmpty()) want.add(p); }
      pkgs = new ArrayList<>(want);
    } else {
      pkgs = new ArrayList<>(launchable);
    }
    Collections.sort(pkgs);

    List<String> out = new ArrayList<>();
    for (String pkg : pkgs) {
      try {
        if (!launchable.contains(pkg)) continue;
        Drawable d = pm.getApplicationIcon(pkg);
        if (d == null) continue;
        int s = Math.max(48, Math.min(192, sizePx));
        Bitmap bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        d.setBounds(0, 0, s, s);
        d.draw(canvas);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 90, baos);
        bmp.recycle();
        String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
        out.add("ICON|" + pkg + "|" + b64);
      } catch (Throwable ignored) {}
    }
    return out;
  }

  private static Object activityTaskProxy() throws Exception {
    IBinder binder = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class)
      .invoke(null, "activity_task");
    if (binder != null) {
      String[] names = {"android.app.IActivityTaskManager$Stub", "android.os.IActivityTaskManager$Stub"};
      for (String n : names) {
        try {
          Class<?> stub = Class.forName(n);
          return stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        } catch (Throwable ignored) {}
      }
    }
    return null;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> getTasksRaw(Object proxy, int max) throws Exception {
    Method best = null;
    for (Method m : proxy.getClass().getMethods()) {
      if (!"getTasks".equals(m.getName())) continue;
      int pc = m.getParameterTypes().length;
      if (pc >= 2 && pc <= 4) {
        if (best == null || pc > best.getParameterTypes().length) best = m;
      }
    }
    if (best == null) return new ArrayList<>();
    Class<?>[] types = best.getParameterTypes();
    Object[] vals = new Object[types.length];
    for (int i = 0; i < types.length; i++) {
      if (types[i] == int.class || types[i] == Integer.class) vals[i] = i == 0 ? max : 0;
      else if (types[i] == boolean.class || types[i] == Boolean.class) vals[i] = false; // 不开启 filterOnlyVisibleRecents，保留后台任务
      else vals[i] = null;
    }
    Object r = best.invoke(proxy, vals);
    if (r instanceof List) return (List<Object>) r;
    return new ArrayList<>();
  }

  private static int intField(Object o, String name, int fallback) {
    try { Field f = o.getClass().getField(name); return f.getInt(o); } catch (Throwable t) { return fallback; }
  }

  private static Object objField(Object o, String name) {
    try { Field f = o.getClass().getField(name); return f.get(o); } catch (Throwable t) { return null; }
  }

  private static String defaultHomePkg() {
    try {
      Context ctx = getContext();
      Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
      android.content.pm.ResolveInfo ri = ctx.getPackageManager().resolveActivity(home, 0);
      if (ri != null && ri.activityInfo != null) return ri.activityInfo.packageName;
    } catch (Throwable ignored) {}
    return "com.android.launcher";
  }

  // 统一数据源：多任务与扩展屏管理「运行应用」都走同一个 dumpsys 任务树解析，
  // 避免 ColorOS binder getTasks 返回空或把任务 affinity（如 com.android.settings.root）误当包名。
  private static void listTasks(String outFile, int displayId) throws Exception {
    writeLines(outFile, listTasksList(displayId));
  }

  private static List<String> listTasksList(int displayId) throws Exception {
    List<String> lines = new ArrayList<>();
    java.util.Map<Integer, String> descLabels = taskDescriptionLabels();
    for (String[] r : parseVdTasksFromDumpsys(defaultHomePkg())) {
      if (Integer.parseInt(r[0]) == displayId) {
        int tid = Integer.parseInt(r[1]);
        String actCls = r.length > 3 ? r[3] : "";
        String lbl = descLabels.get(tid);
        if (lbl == null || lbl.isEmpty()) lbl = activityLabel(r[2], actCls);
        lines.add("TASK|" + tid + "|" + r[2] + "|" + actCls + "|" + lbl);
      }
    }
    return lines;
  }

  /** 读取系统任务 TaskDescription.label（如 VMOS 虚拟机名「安卓7.1 ..._01」），按 taskId 索引。 */
  private static java.util.Map<Integer, String> taskDescriptionLabels() {
    java.util.Map<Integer, String> map = new java.util.HashMap<>();
    try {
      Object proxy = activityTaskProxy();
      if (proxy == null) return map;
      for (Object t : getTasksRaw(proxy, 200)) {
        if (t == null) continue;
        int tid = intField(t, "taskId", -1);
        if (tid <= 0) continue;
        Object td = objField(t, "taskDescription");
        if (td == null) continue;
        Object cs = td.getClass().getMethod("getLabel").invoke(td);
        if (cs != null) {
          String s = cs.toString().replace("|", " ").replace("\n", " ").replace("\r", " ").trim();
          if (!s.isEmpty()) map.put(tid, s);
        }
      }
    } catch (Throwable ignored) {}
    return map;
  }

  private static final java.util.Map<String, String> ACT_LABEL_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

  /** 查询栈顶 Activity 的本地化标题（如设置子页的「无线调试」），失败退回应用名，做协议字符清洗。 */
  private static String activityLabel(String pkg, String fullCls) {
    if (pkg == null || pkg.isEmpty() || fullCls == null || fullCls.isEmpty()) return "";
    String ck = pkg + "/" + fullCls;
    String cached = ACT_LABEL_CACHE.get(ck);
    if (cached != null) return cached;
    String lbl = "";
    try {
      Context ctx = getContext();
      PackageManager pm = ctx.getPackageManager();
      android.content.pm.ActivityInfo ai = pm.getActivityInfo(new android.content.ComponentName(pkg, fullCls), 0);
      if (ai != null && ai.loadLabel(pm) != null) lbl = ai.loadLabel(pm).toString().trim();
      if (lbl.isEmpty()) {
        CharSequence appCs = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
        if (appCs != null) lbl = appCs.toString().trim();
      }
    } catch (Throwable ignored) {}
    lbl = lbl.replace("|", " ").replace("\n", " ").replace("\r", " ").trim();
    ACT_LABEL_CACHE.put(ck, lbl);
    return lbl;
  }

  private static void listAllTasks(String outFile) throws Exception {
    writeLines(outFile, listAllTasksList());
  }

  private static List<String> listAllTasksList() throws Exception {
    List<String> lines = new ArrayList<>();
    for (String[] r : parseVdTasksFromDumpsys(defaultHomePkg())) {
      lines.add("TASK|" + r[0] + "|" + r[1] + "|" + r[2]);
    }
    return lines;
  }

  /** 解析 dumpsys activity activities 中 Display #N 下 Task display areas 的 * Task{...} 块，返回 [dispId, taskId, pkg]。 */
  private static List<String[]> parseVdTasksFromDumpsys(String homePkg) {
    List<String[]> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    java.io.BufferedReader br = null;
    Process p = null;
    try {
      p = Runtime.getRuntime().exec(new String[]{"dumpsys", "activity", "activities"});
      br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
      java.util.regex.Pattern dispP = java.util.regex.Pattern.compile("^\\s*Display #(\\d+)\\b");
      java.util.regex.Pattern taskP = java.util.regex.Pattern.compile("^\\s*\\* Task\\{");
      java.util.regex.Pattern idP = java.util.regex.Pattern.compile("#(\\d+)\\b");
      java.util.regex.Pattern actP = java.util.regex.Pattern.compile("ActivityRecord\\{[^}]*?\\su\\d+\\s+([a-zA-Z][a-zA-Z0-9_.]*)/([^}\\s]+)");
      java.util.regex.Pattern actTidP = java.util.regex.Pattern.compile("\\bt(\\d+)\\}");
      int curDisp = -1, pendingTid = -1;
      boolean skipTask = false;
      String line;
      while ((line = br.readLine()) != null) {
        String trim = line.trim();
        // 扁平 Display #N 列表在 ActivityTaskSupervisor state / Resumed activities 之后进入全局/树形转储，必须截断
        if ((trim.startsWith("ActivityTaskSupervisor state:") || trim.startsWith("Resumed activities in task display areas")
            || trim.startsWith("Task display areas") || line.startsWith("ACTIVITY MANAGER ")) ) {
          curDisp = -1; pendingTid = -1;
        }
        java.util.regex.Matcher dm = dispP.matcher(line);
        if (dm.find()) { curDisp = Integer.parseInt(dm.group(1)); pendingTid = -1; continue; }
        if (curDisp <= 0) continue;
        if (taskP.matcher(line).find()) {
          skipTask = line.contains("type=home"); // 虚拟屏上的桌面 Launcher 不算应用任务
          pendingTid = -1;
          java.util.regex.Matcher im = idP.matcher(line);
          if (im.find()) { try { pendingTid = Integer.parseInt(im.group(1)); } catch (Exception ignored) {} }
          continue;
        }
        if (pendingTid <= 0 || skipTask) continue;
        java.util.regex.Matcher am = actP.matcher(line);
        if (am.find()) {
          java.util.regex.Matcher tm = actTidP.matcher(line);
          if (tm.find() && Integer.parseInt(tm.group(1)) != pendingTid) continue;
          String pkg = am.group(1);
          if (pkg.isEmpty() || "com.android.systemui".equals(pkg) || pkg.equals(homePkg)) continue;
          // 只按 taskId 去重：同一 App 在同一块虚拟屏上的多个独立任务都要保留，各自成为一张多任务卡
          String key = curDisp + ":" + pendingTid;
          String cls = am.group(2);
          String fullCls = cls.startsWith(".") ? pkg + cls : (cls.contains(".") ? cls : pkg + "." + cls);
          if (seen.add(key)) {
            out.add(new String[]{String.valueOf(curDisp), String.valueOf(pendingTid), pkg, fullCls});
          }
          skipTask = true; // 每个任务只取最顶层一个真实 Activity 包名
        }
      }
      try { p.waitFor(); } catch (Exception ignored) {}
    } catch (Throwable ignored) {
    } finally {
      if (br != null) try { br.close(); } catch (Exception ignored) {}
      if (p != null) try { p.destroy(); } catch (Exception ignored) {}
    }
    return out;
  }

  private static void removeTasks(String outFile, String[] args) throws Exception {
    writeLines(outFile, removeTasksList(args));
  }

  private static List<String> removeTasksList(String[] args) throws Exception {
    Object proxy = null;
    try { proxy = activityTaskProxy(); } catch (Throwable ignored) {}
    Method removeM = null;
    if (proxy != null) {
      try { removeM = proxy.getClass().getMethod("removeTask", int.class); } catch (Throwable ignored) {}
    }
    List<String> out = new ArrayList<>();
    for (int i = 2; i < args.length; i++) {
      String token = args[i];
      int colon = token.indexOf(':');
      int taskId = -1;
      String pkg = "";
      try {
        if (colon > 0) {
          taskId = Integer.parseInt(token.substring(0, colon));
          pkg = token.substring(colon + 1);
        } else taskId = Integer.parseInt(token);
      } catch (Throwable ignored) {}
      boolean removed = false;
      if (taskId > 0 && removeM != null) {
        try { removeM.invoke(proxy, taskId); removed = true; } catch (Throwable ignored) {}
      }
      if (!removed && pkg != null && pkg.matches("[a-zA-Z0-9._]+")) {
        try {
          Runtime.getRuntime().exec(new String[]{"am", "force-stop", pkg}).waitFor();
          removed = true;
        } catch (Throwable ignored) {}
      }
      out.add("RES|" + taskId + "|" + (removed ? "1" : "0"));
    }
    return out;
  }

  // 会话级常驻任务切换守护：单次启动后复用同一 IActivityTaskManager 代理与 Method 缓存循环处理 stdin 命令。
  // 协议：启动就绪输出 READY；读 "<pkg> <displayId>" 执行提前台并确认栈顶已是 pkg 后回 OK/NO；
  // 读 "Q <pkg> <displayId>" 仅查询栈顶是否 pkg 并立即回 OK/NO；stdin EOF 立即退出。
  private static void runSwitchDaemon() throws Exception {
    Object proxy = null;
    try { proxy = activityTaskProxy(); } catch (Throwable ignored) {}
    Method frontM = findMoveFrontMethod(proxy);
    System.out.print("READY\n");
    System.out.flush();
    java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(System.in, "UTF-8"));
    String line;
    while ((line = br.readLine()) != null) {
      line = line.trim();
      if (line.isEmpty()) continue;
      String resp = "NO";
      try {
        String[] parts = line.split("\\s+");
        if ("Q".equals(parts[0]) && parts.length >= 3) {
          String qpkg = parts[1];
          int qdisp = Integer.parseInt(parts[2]);
          if (isTopPkgOnDisplay(proxy, qpkg, qdisp)) resp = "OK";
        } else if ("QT".equals(parts[0]) && parts.length >= 3) {
          int qtid = Integer.parseInt(parts[1]);
          int qdisp = Integer.parseInt(parts[2]);
          if (isTopTaskOnDisplay(proxy, qtid, qdisp)) resp = "OK";
        } else if ("T".equals(parts[0]) && parts.length >= 3) {
          int tid = Integer.parseInt(parts[1]);
          int disp = Integer.parseInt(parts[2]);
          if (proxy != null && frontM != null && callMoveFrontId(proxy, frontM, tid)) {
            resp = waitTopTaskId(proxy, tid, disp, 700L) ? "OK" : "PART";
          }
        } else {
          String pkg = parts[0];
          int disp = parts.length >= 2 ? Integer.parseInt(parts[1]) : -1;
          if (proxy != null && frontM != null && tryMoveFront(proxy, frontM, pkg, disp)) {
            // OK=栈顶已确认；PART=moveTaskToFront 已执行成功但栈顶查询暂未匹配（调用方不得再走 START_APP 冷启动）
            resp = waitTopPackage(proxy, pkg, disp, 700L) ? "OK" : "PART";
          }
        }
      } catch (Throwable ignored) {}
      System.out.print(resp + "\n");
      System.out.flush();
    }
  }

  private static boolean isTopTaskOnDisplay(Object proxy, int taskId, int dispId) {
    try {
      if (proxy == null || taskId <= 0) return false;
      List<Object> tasks = getTasksRaw(proxy, 100);
      for (Object t : tasks) {
        if (t == null) continue;
        int disp = intField(t, "displayId", -1);
        if (dispId > 0 ? disp != dispId : disp == 0) continue;
        return intField(t, "taskId", -1) == taskId;
      }
    } catch (Throwable ignored) {}
    return false;
  }

  private static boolean waitTopTaskId(Object proxy, int taskId, int dispId, long timeoutMs) {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < deadline) {
      if (isTopTaskOnDisplay(proxy, taskId, dispId)) return true;
      try { Thread.sleep(40L); } catch (InterruptedException e) { return false; }
    }
    return isTopTaskOnDisplay(proxy, taskId, dispId);
  }

  // getTasks 按最近使用在前排序：检查目标 display 第一个任务（当前栈顶）是否属于 pkg（兼容 topActivity/baseActivity）
  private static boolean isTopPkgOnDisplay(Object proxy, String pkg, int dispId) {
    try {
      if (proxy == null || pkg == null) return false;
      List<Object> tasks = getTasksRaw(proxy, 100);
      for (Object t : tasks) {
        if (t == null) continue;
        int disp = intField(t, "displayId", -1);
        if (dispId > 0 ? disp != dispId : disp == 0) continue;
        Object comp = objField(t, "topActivity");
        String topPkg = comp != null ? (String) comp.getClass().getMethod("getPackageName").invoke(comp) : null;
        if (pkg.equals(topPkg)) return true;
        Object base = objField(t, "baseActivity");
        String basePkg = base != null ? (String) base.getClass().getMethod("getPackageName").invoke(base) : null;
        return pkg.equals(basePkg);
      }
    } catch (Throwable ignored) {}
    return false;
  }

  private static boolean waitTopPackage(Object proxy, String pkg, int dispId, long timeoutMs) {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < deadline) {
      if (isTopPkgOnDisplay(proxy, pkg, dispId)) return true;
      try { Thread.sleep(40L); } catch (InterruptedException e) { return false; }
    }
    return isTopPkgOnDisplay(proxy, pkg, dispId);
  }

  private static Method findMoveFrontMethod(Object proxy) {
    if (proxy == null) return null;
    Method best = null;
    for (Method m : proxy.getClass().getMethods()) {
      if (!"moveTaskToFront".equals(m.getName())) continue;
      if (best == null || m.getParameterTypes().length > best.getParameterTypes().length) best = m;
    }
    return best;
  }

  // move_main <outFile> <taskId1> <taskId2> ...：把指定 rootTask 移到主屏 display 0 并提前台（不杀进程不重建任务）
  private static void moveTasksToMainDisplay(String outFile, String[] args, int fromIdx) throws Exception {
    Object proxy = null;
    try { proxy = activityTaskProxy(); } catch (Throwable ignored) {}
    Method moveDispM = null;
    if (proxy != null) {
      try { moveDispM = proxy.getClass().getMethod("moveRootTaskToDisplay", int.class, int.class); } catch (Throwable ignored) {}
    }
    Method frontM = findMoveFrontMethod(proxy);
    List<String> out = new ArrayList<>();
    for (int i = fromIdx; i < args.length; i++) {
      int taskId;
      try { taskId = Integer.parseInt(args[i]); } catch (Throwable ignored) { continue; }
      if (taskId <= 0) continue;
      boolean ok = false;
      if (proxy != null && moveDispM != null) {
        try { moveDispM.invoke(proxy, taskId, 0); ok = true; } catch (Throwable ignored) {}
      }
      if (ok && frontM != null) {
        try {
          Class<?>[] types = frontM.getParameterTypes();
          Object[] vals = new Object[types.length];
          int intCount = 0;
          for (int k = 0; k < types.length; k++) {
            if (types[k] == int.class || types[k] == Integer.class) vals[k] = (intCount++ == 0) ? taskId : 0;
            else if (types[k] == boolean.class || types[k] == Boolean.class) vals[k] = false;
            else if ("android.os.Bundle".equals(types[k].getName()))
              vals[k] = Class.forName("android.os.Bundle").getConstructor().newInstance();
            else if (types[k] == String.class) vals[k] = "com.android.shell";
            else vals[k] = null;
          }
          frontM.invoke(proxy, vals);
        } catch (Throwable ignored) {}
      }
      out.add("MOVE|" + taskId + "|" + (ok ? "1" : "0"));
    }
    writeLines(outFile, out);
  }

  private static void frontTask(String outFile, String pkg, int displayId) throws Exception {
    Object proxy = null;
    try { proxy = activityTaskProxy(); } catch (Throwable ignored) {}
    Method frontM = findMoveFrontMethod(proxy);
    boolean moved = tryMoveFront(proxy, frontM, pkg, displayId);
    List<String> lines = new ArrayList<>();
    lines.add(moved ? "MOVED|1" : "NOMOVE|0");
    writeLines(outFile, lines);
  }

  // dispFilter: >0 指定 displayId；-2 任意非主屏(displayId != 0)；其它值仅要求非 display 0 或匹配
  private static int findTaskForPkg(List<Object> tasks, String pkg, int dispFilter) {
    for (Object t : tasks) {
      try {
        if (t == null) continue;
        int disp = intField(t, "displayId", -1);
        if (dispFilter > 0) { if (disp != dispFilter) continue; } // 严格只匹配目标屏上的任务
        else if (dispFilter == -2) { if (disp == 0) continue; }
        Object comp = objField(t, "topActivity");
        if (comp == null) comp = objField(t, "baseActivity");
        String topPkg = comp != null ? (String) comp.getClass().getMethod("getPackageName").invoke(comp) : null;
        if (!pkg.equals(topPkg)) {
          Object base = objField(t, "baseActivity");
          String basePkg = base != null ? (String) base.getClass().getMethod("getPackageName").invoke(base) : null;
          if (!pkg.equals(basePkg)) continue;
        }
        int tid = intField(t, "taskId", -1);
        if (tid > 0) return tid;
      } catch (Throwable ignored) {}
    }
    return -1;
  }

  private static boolean tryMoveFront(Object proxy, Method best, String pkg, int displayId) {
    try {
      if (proxy == null || best == null || pkg == null || pkg.isEmpty()) return false;
      List<Object> tasks = getTasksRaw(proxy, 100);
      int chosenTaskId = findTaskForPkg(tasks, pkg, displayId > 0 ? displayId : -2);
      // 传入明确 displayId 时绝不跨屏兜底：其它屏（含主屏 display 0 或其它会话 VD）上的同名任务由调用方走 --display 启动
      if (chosenTaskId <= 0) return false;
      return callMoveFrontId(proxy, best, chosenTaskId);
    } catch (Throwable ignored) {}
    return false;
  }

  // 对明确 taskId 执行 moveTaskToFront（不跨屏找其它同名任务），用于多任务卡片精确切到指定任务
  private static boolean callMoveFrontId(Object proxy, Method best, int chosenTaskId) {
    try {
      if (proxy == null || best == null || chosenTaskId <= 0) return false;
      boolean[] forceTries = {true, false};
      for (boolean force : forceTries) {
        try {
          Class<?>[] types = best.getParameterTypes();
          Object[] vals = new Object[types.length];
          int intCount = 0;
          for (int i = 0; i < types.length; i++) {
            if (types[i] == int.class || types[i] == Integer.class) vals[i] = (intCount++ == 0) ? chosenTaskId : 0;
            else if (types[i] == boolean.class || types[i] == Boolean.class) vals[i] = force;
            else if ("android.os.Bundle".equals(types[i].getName()))
              vals[i] = Class.forName("android.os.Bundle").getConstructor().newInstance();
            else if (types[i] == String.class) vals[i] = "com.android.shell";
            else vals[i] = null;
          }
          Object r = best.invoke(proxy, vals);
          if (r instanceof Number && ((Number) r).intValue() < 0) continue;
          return true;
        } catch (Throwable ignored) {}
      }
    } catch (Throwable ignored) {}
    return false;
  }

  private static void writeLines(String path, List<String> lines) throws Exception {
    BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(path), "UTF-8"));
    for (String l : lines) { w.write(l); w.write('\n'); }
    w.flush();
    w.close();
  }
}
