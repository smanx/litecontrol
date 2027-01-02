package top.saymzx.easycontrol.app.scrcpy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/**
 * 单应用「驻留虚拟屏」管理器：
 * 用一个独立轻量守护进程（LiteVdHolder，约 2KB jar）创建并长期持有一块固定分辨率/DPI 的虚拟屏。
 * scrcpy 每次连接仅通过 display_id=<vdId> 镜像它（SurfaceControl 层叠镜像），退出时只断开镜像、不销毁虚拟屏，
 * 因此游戏全程留在同一块分辨率/DPI 不变的虚拟屏上，断开重连不会回主屏、不会触发 configuration 重建。
 *
 * 虚拟屏生命周期绑定于 holder 进程：Android 在 holder 进程死亡（含 SIGKILL）时会自动回收其虚拟屏，绝不残留孤儿屏。
 * 释放虚拟屏与结束 App 彻底解耦：超时/上限淘汰只收回虚拟屏（应用退回主屏继续运行）；仅用户显式点「结束应用」才 force-stop。
 *
 * 所有 ADB 操作均使用独立新建的临时 ADB 连接，在 finally 关闭，绝不占用/干扰投屏主 ADB 连接。
 */
public final class VdHolderManager {
  private static final String HOLDER_REMOTE_JAR_BASE = "/data/local/tmp/easycontrol_vd_holder";
  private static final String LAUNCHER_REMOTE_SCRIPT = "/data/local/tmp/easycontrol_vd_launcher.sh";

  // 无竞态后台守护启动脚本：
  // 子进程必须先完成 setsid 脱离旧 session/pgrp 后才写 .ok 标记，再 exec app_process；
  // 外层 shell 前台等 .ok 出现才退出——保证 adbd 在 shell 关闭时清理旧进程组时，holder 早已不在该进程组内，绝不会被误杀。
  private static final String LAUNCHER_SCRIPT_CONTENT =
    "#!/system/bin/sh\n" +
    "SF=\"$6\"\n" +
    "OK=\"${SF}.ok\"\n" +
    "echo \"$7\" > \"${SF}.cfg\"\n" +
    "rm -f \"$OK\" \"$SF\"\n" +
    "setsid sh -c \"export CLASSPATH='$1'; echo ok > '$OK'; exec app_process / LiteVdHolder '$2' '$3' '$4' '$5' '$6' '$7' '$8' > '${SF%.state}.log' 2>&1\" </dev/null >/dev/null 2>&1 &\n" +
    "i=0\n" +
    "while [ ! -f \"$OK\" ] && [ \"$i\" -lt 50 ]; do\n" +
    "  i=$((i+1))\n" +
    "  sleep 0.1\n" +
    "done\n" +
    "rm -f \"$OK\"\n";
  private static final String VD_NAME_PREFIX = "lc:";
  /** 桌面投屏专用驻留屏标识（不是真实应用包名）：独立计时 15 分钟空闲释放，不参与单应用驻留列表与 LRU 上限淘汰。 */
  public static final String LAUNCHER_VD_KEY = "__desktop_launcher__";

  private VdHolderManager() {}

  /** 本机当前活跃投屏会话正在镜像的目标 displayId 集合，用于补充远端 ps 无法识别的占用。 */
  public static Set<Integer> queryLocalMirroredDisplayIds(Device device) {
    return queryLocalMirroredSessionUuids(device).keySet();
  }

  /** displayId -> 本机活跃投屏实例 uuid；用于扩展屏管理区分「本机当前 APP 在使用」。 */
  public static java.util.Map<Integer, String> queryLocalMirroredSessionUuids(Device device) {
    java.util.Map<Integer, String> map = new java.util.HashMap<>();
    if (device == null) return map;
    try {
      String origin = device.getOriginUuid();
      for (String instanceUuid : top.saymzx.easycontrol.app.client.Client.getActiveInstanceUuids()) {
        Device d = top.saymzx.easycontrol.app.client.Client.getDevice(instanceUuid);
        if (d == null || !origin.equals(d.getOriginUuid())) continue;
        top.saymzx.easycontrol.app.client.tools.ClientController cc =
          top.saymzx.easycontrol.app.client.Client.getClientController(instanceUuid);
        if (cc == null) continue;
        int id = cc.getTargetImeDisplayId();
        if (id > 0) map.put(id, instanceUuid);
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return map;
  }

  /** 本机 App 安装实例 id（用于扩展屏管理区分本机/其他手机）；首次生成后持久化。 */
  public static String getControllerClientId() {
    try {
      android.content.SharedPreferences sp = AppData.applicationContext
        .getSharedPreferences("lc_controller_id", android.content.Context.MODE_PRIVATE);
      String id = sp.getString("id", null);
      if (id == null || id.isEmpty()) {
        id = java.util.UUID.randomUUID().toString();
        sp.edit().putString("id", id).apply();
      }
      return id;
    } catch (Throwable t) {
      return "";
    }
  }

  /** 本机设备展示名（供其他手机在扩展屏管理里识别发起方）。 */
  public static String getControllerDeviceName() {
    String m = android.os.Build.MANUFACTURER == null ? "" : android.os.Build.MANUFACTURER.trim();
    String model = android.os.Build.MODEL == null ? "" : android.os.Build.MODEL.trim();
    if (m.isEmpty()) return model;
    if (model.toLowerCase(java.util.Locale.ROOT).startsWith(m.toLowerCase(java.util.Locale.ROOT))) return model;
    return m + " " + model;
  }

  /** 强制结束正在镜像指定虚拟屏的 scrcpy 流进程（不动 holder / 虚拟屏 / 屏上任务），供“强制接管”使用。 */
  public static int killStreamsOnDisplay(Device device, int displayId) throws Exception {
    if (device == null || displayId <= 0) return 0;
    Adb adb = null;
    try {
      adb = openAdb(device);
      String ps = adb.runAdbCmd("ps -A -o PID,ARGS");
      List<String> pids = new ArrayList<>();
      if (ps != null) {
        for (String raw : ps.split("\\r?\\n")) {
          String line = raw.trim();
          if (line.isEmpty()) continue;
          if (!(line.contains("com.genymobile.scrcpy.Server") || line.contains("ScrcpyLauncher"))) continue;
          if (line.contains("CleanUp")) continue;
          java.util.regex.Matcher m = Pattern.compile("(?:^|\\s)display_id=(\\d+)(?:\\s|$)").matcher(line);
          if (!m.find()) continue;
          int id;
          try { id = Integer.parseInt(m.group(1)); } catch (Exception e) { continue; }
          if (id != displayId) continue;
          String first = line.split("\\s+")[0];
          if (first.matches("\\d+")) pids.add(first);
        }
      }
      if (pids.isEmpty()) return 0;
      StringBuilder term = new StringBuilder();
      for (String pid : pids) term.append("kill ").append(pid).append(" 2>/dev/null; ");
      adb.runAdbCmd(term.toString());
      try { Thread.sleep(350L); } catch (InterruptedException ignored) {}
      StringBuilder clean = new StringBuilder();
      for (String pid : pids) {
        String alive = adb.runAdbCmd("test -d /proc/" + pid + " && echo ALIVE");
        if (alive != null && alive.contains("ALIVE")) clean.append("kill -9 ").append(pid).append(" 2>/dev/null; ");
        clean.append("rm -f /data/local/tmp/lc_streams/s_").append(pid).append("; ");
      }
      adb.runAdbCmd(clean.toString());
      return pids.size();
    } finally {
      if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  /** 一块当前空闲的 holder 驻留扩展屏信息（名称/尺寸/DPI 来自 mBaseDisplayInfo 基准，不含 wm 覆盖）。 */
  public static final class ResidentVd {
    public final String key;
    public final int displayId, w, h, dpi;
    ResidentVd(String key, int displayId, int w, int h, int dpi) {
      this.key = key; this.displayId = displayId; this.w = w; this.h = h; this.dpi = dpi;
    }
    public boolean matches(int reqW, int reqH, int reqDpi) {
      return reqW > 0 && reqH > 0 && w == reqW && h == reqH && (reqDpi <= 0 || dpi == reqDpi);
    }
  }

  /** 查询所有未被任何投屏流镜像的轻控 holder 驻留扩展屏（桌面投屏专用屏排在最前）。需在后台线程调用。 */
  public static List<ResidentVd> queryIdleResidentVds(Device device) {
    Adb adb = null;
    try {
      adb = openAdb(device);
      return queryIdleResidentVds(adb, device);
    } catch (Exception ignored) {
      top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored);
      return new ArrayList<>();
    } finally {
      if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  private static List<ResidentVd> queryIdleResidentVds(Adb adb, Device device) throws Exception {
    List<ResidentVd> out = new ArrayList<>();
    String outStr = adb.runAdbCmd("echo __D__; dumpsys display; echo __P__; ps -A -o PID,ARGS");
    if (outStr == null) return out;
    int di = outStr.indexOf("__D__"), pi = outStr.indexOf("__P__");
    if (di < 0 || pi < 0 || pi <= di) return out;
    String dPart = outStr.substring(di, pi), pPart = outStr.substring(pi);

    Set<Integer> busyIds = new HashSet<>(queryLocalMirroredDisplayIds(device));
    for (String l : pPart.split("\\r?\\n")) {
      if (!(l.contains("com.genymobile.scrcpy.Server") || l.contains("ScrcpyLauncher")) || l.contains("CleanUp")) continue;
      java.util.regex.Matcher m = Pattern.compile("display_id=(\\d+)").matcher(l);
      if (m.find()) busyIds.add(Integer.parseInt(m.group(1)));
    }

    List<ResidentVd> desktops = new ArrayList<>(), others = new ArrayList<>();
    for (String raw : dPart.split("\\r?\\n")) {
      String s = raw.trim();
      if (!s.contains("mBaseDisplayInfo=DisplayInfo{")) continue;
      try {
        java.util.regex.Matcher nm = Pattern.compile("DisplayInfo\\{\"([^\"]*)\"").matcher(s);
        String name = nm.find() ? nm.group(1) : "";
        if (name == null || !name.startsWith(VD_NAME_PREFIX) || name.length() <= VD_NAME_PREFIX.length()) continue;
        java.util.regex.Matcher idm = Pattern.compile("displayId (\\d+)").matcher(s);
        if (!idm.find()) continue;
        int id = Integer.parseInt(idm.group(1));
        if (id <= 0 || busyIds.contains(id)) continue;
        java.util.regex.Matcher sm = Pattern.compile("\\breal (\\d+) x (\\d+)\\b").matcher(s);
        java.util.regex.Matcher dm = Pattern.compile("\\bdensity (\\d+)\\b").matcher(s);
        int w = sm.find() ? Integer.parseInt(sm.group(1)) : 0;
        int h = Integer.parseInt(sm.group(2));
        int dpi = dm.find() ? Integer.parseInt(dm.group(1)) : 0;
        String key = name.substring(VD_NAME_PREFIX.length());
        ResidentVd info = new ResidentVd(key, id, w, h, dpi);
        if (key.startsWith(LAUNCHER_VD_KEY)) desktops.add(info);
        else others.add(info);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    out.addAll(desktops);
    out.addAll(others);
    return out;
  }

  /**
   * 查找一块可复用的空闲 holder 驻留扩展屏，返回其 holderKey（display 名 lc: 后的部分）。
   * 指定目标尺寸/PPI 时只复用宽、高、PPI 完全匹配的空闲屏；不一致的直接跳过（不原地改尺寸），
   * 没有匹配的返回 null 由调用方新建扩展屏。需在后台线程调用。
   */
  public static String findIdleHolderKey(Device device) {
    return findIdleHolderKey(device, 0, 0, 0);
  }

  public static String findIdleHolderKey(Device device, int reqW, int reqH, int reqDpi) {
    List<ResidentVd> idle = queryIdleResidentVds(device);
    if (reqW > 0 && reqH > 0) {
      for (ResidentVd v : idle) if (v.matches(reqW, reqH, reqDpi)) return v.key;
      return null;
    }
    return idle.isEmpty() ? null : idle.get(0).key;
  }

  private static String pkgTag(String pkg) {
    // 用 SHA-256 前 16 hex 替代 String.hashCode()，避免哈希碰撞导致不同应用共用 .state/.log
    try {
      byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(pkg.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      StringBuilder sb = new StringBuilder(16);
      for (int i = 0; i < 8; i++) sb.append(String.format(java.util.Locale.ROOT, "%02x", d[i]));
      return sb.toString();
    } catch (Exception e) {
      return Integer.toHexString(pkg.hashCode());
    }
  }

  private static String stateFile(String pkg) {
    return "/data/local/tmp/lc_vd_" + pkgTag(pkg) + ".state";
  }

  private static String logFile(String pkg) {
    return "/data/local/tmp/lc_vd_" + pkgTag(pkg) + ".log";
  }

  private static String vdName(String pkg) {
    return VD_NAME_PREFIX + pkg;
  }

  // 带重试的独立临时 ADB 连接：投屏建连高峰期多条 TCP 同时打向被控端 5555 端口时偶发握手超时，重试可消除
  private static Adb openAdb(Device device) throws Exception {
    Exception last = null;
    for (int i = 0; i < 3; i++) {
      try {
        return AdbTools.newAdb(device, AdbTools.CAST_ADB_MAX_DATA, AdbTools.CAST_TCP_BUFFER);
      } catch (Exception e) {
        last = e;
        try { Thread.sleep(700); } catch (InterruptedException ignored) {}
      }
    }
    throw last;
  }

  private static byte[] readHolderJarBytes() throws Exception {
    InputStream in = AppData.applicationContext.getResources().openRawResource(R.raw.vd_holder);
    try {
      ByteArrayOutputStream bos = new ByteArrayOutputStream();
      byte[] buf = new byte[4096];
      int n;
      while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
      return bos.toByteArray();
    } finally {
      in.close();
    }
  }

  private static final Object HOLDER_JAR_LOCK = new Object();

  // 按内容哈希区分远端 jar 文件名，避免只按大小比对时同大小新 jar 漏推或复用旧逻辑 holder
  private static String holderRemoteJar(byte[] jarBytes) {
    return HOLDER_REMOTE_JAR_BASE + "_" + Integer.toHexString(java.util.Arrays.hashCode(jarBytes)) + ".jar";
  }

  private static void ensureHolderJarPushed(Adb adb, byte[] jarBytes) throws Exception {
    synchronized (HOLDER_JAR_LOCK) {
      String dst = holderRemoteJar(jarBytes);
      String check = adb.runAdbCmd("stat -c %s " + dst + " 2>/dev/null");
      if (check != null && check.trim().equals(String.valueOf(jarBytes.length))) return;
      String tmp = dst + "." + System.nanoTime() + ".tmp";
      try {
        adb.pushFile(new ByteArrayInputStream(jarBytes), tmp, null);
        adb.runAdbCmd("mv -f " + tmp + " " + dst); // 原子替换，避免并发启动读到半截 jar
      } finally {
        try { adb.runAdbCmd("rm -f " + tmp); } catch (Exception ignored) { }
      }
    }
  }

  private static String resizeReqFile(int vdId) {
    return "/data/local/tmp/lc_vd_resize_" + vdId + ".req";
  }

  /** 请求 holder 原地调整指定驻留虚拟屏尺寸/DPI（VirtualDisplay.resize，不销毁虚拟屏）。 */
  public static void writeResizeRequest(Adb adb, int vdId, int w, int h, int dpi) throws Exception {
    String req = resizeReqFile(vdId);
    String tmp = req + "." + System.nanoTime() + ".tmp";
    adb.runAdbCmd("echo '" + w + " " + h + " " + dpi + "' > " + tmp + " && mv -f " + tmp + " " + req);
  }

  private static int[] parseMainScreenSize(Adb adb) {
    try {
      String s = adb.runAdbCmd("wm size");
      if (s != null) {
        java.util.regex.Matcher m = Pattern.compile("(\\d+)\\s*x\\s*(\\d+)").matcher(s);
        int lastW = 0, lastH = 0;
        while (m.find()) {
          lastW = Integer.parseInt(m.group(1));
          lastH = Integer.parseInt(m.group(2));
        }
        if (lastW > 0 && lastH > 0) return new int[]{lastW, lastH};
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return new int[]{1080, 1920};
  }

  /**
   * 获取（或创建）指定包名的驻留虚拟屏 displayId。若已有驻留屏且分辨率/DPI 参数未变则直接复用；
   * 若用户修改了自定义分辨率/DPI，则先释放旧 holder 再按新参数重建。
   * idleTimeoutMillis：空闲超时毫秒数（<=0 表示一直保留不超时）；每次访问都会写入 .cfg 供 holder 热生效。
   * maxCount：最多同时驻留数量（<=0 表示不限）；新建前若超出上限会按 LRU 淘汰最久未投屏的后台应用。
   */
  public static int ensureResidentDisplay(Device device, String pkg, int reqW, int reqH, int reqDpi,
                                          String serverPackPath, long idleTimeoutMillis, int maxCount) throws Exception {
    return ensureResidentDisplay(device, pkg, reqW, reqH, reqDpi, serverPackPath, idleTimeoutMillis, maxCount, false);
  }

  /**
   * resizeInPlace=true（控制台驻留扩展屏）：已存在的驻留屏尺寸/DPI 与窗格不一致时，用 wm size/wm density -d 原地调整，
   * 不杀 holder、不销毁虚拟屏，屏上应用任务始终留在原虚拟屏上继续运行。
   */
  public static int ensureResidentDisplay(Device device, String pkg, int reqW, int reqH, int reqDpi,
                                          String serverPackPath, long idleTimeoutMillis, int maxCount,
                                          boolean resizeInPlace) throws Exception {
    // 硬时间预算 7 秒：ClientStream 外层有 15 秒总超时，预留充足余量给后续 scrcpy server 启动与流握手，
    // 超预算立即回退 new_display，绝不卡住整个串流构造。
    final long tEnter = System.currentTimeMillis();
    final long deadline = tEnter + 8500L;
    Adb adb = openAdb(device);
    try {
      byte[] holderBytes = readHolderJarBytes();
      String holderJar = holderRemoteJar(holderBytes);
      // 1 次往返同时读 jar 大小和旧状态文件
      String initOut = adb.runAdbCmd("stat -c %s " + holderJar + " 2>/dev/null; echo \"|\"; cat " + stateFile(pkg) + " 2>/dev/null");
      String sf = stateFile(pkg);
      String jarSizeStr = initOut != null && initOut.contains("|") ? initOut.split("\\|", 2)[0].trim() : "";
      if (!jarSizeStr.equals(String.valueOf(holderBytes.length))) {
        ensureHolderJarPushed(adb, holderBytes);
      }
      String existing = initOut != null && initOut.contains("|") ? initOut.substring(initOut.indexOf('|') + 1).trim() : "";

      if (reqW <= 0 || reqH <= 0) {
        int[] mainSize = parseMainScreenSize(adb);
        reqW = mainSize[0];
        reqH = mainSize[1];
      }
      if (reqDpi <= 0) reqDpi = 240;

      if (!existing.isEmpty()) {
        String[] p = existing.trim().split("\\s+");
        if (p.length >= 6) {
          String pid = p[0];
          int vdId = -1, ow = 0, oh = 0, odpi = 0;
          try {
            vdId = Integer.parseInt(p[1]);
            ow = Integer.parseInt(p[2]);
            oh = Integer.parseInt(p[3]);
            odpi = Integer.parseInt(p[4]);
          } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          if (vdId > 0) {
            // 设备端 shell 内一次完成：进程存活 + 使用本次新版 holder jar（避免旧 holder 残留旧识别/超时 bug）+ mDisplayId 匹配；
            // 并发建连时 dumpsys 偶发慢/失败，重试 2 次再判死
            String aliveCmd = "if [ -d /proc/" + pid + " ] && grep -q " + holderJar + " /proc/" + pid + "/environ 2>/dev/null && { dumpsys display 2>/dev/null | grep -E \"mDisplayId="
              + vdId + "[[:space:]]*$\" >/dev/null || dumpsys window displays 2>/dev/null | grep -q \"mDisplayId=" + vdId + " \"; }; then echo ALIVE; fi";
            String alive = adb.runAdbCmd(aliveCmd);
            for (int retry = 0; retry < 2 && (alive == null || !alive.contains("ALIVE")); retry++) {
              Thread.sleep(450L);
              alive = adb.runAdbCmd(aliveCmd);
            }
            if (alive != null && alive.contains("ALIVE")) {
              if (resizeInPlace) {
                // 已存在的驻留屏直接原地调整：请求 holder 调用 VirtualDisplay.resize(w,h,dpi)，不销毁虚拟屏、不退回主屏。
                adb.runAdbCmd("echo " + idleTimeoutMillis + " > " + sf + ".cfg");
                // 清掉该显示历史上残留的 wm size/density override：应用退出后系统或 compat 模式可能留下覆盖尺寸，
                // 不先 reset 就会盖住 VirtualDisplay.resize 的新尺寸/密度，导致桌面投屏点开 APP 分辨率既非配置也非本机。
                try { adb.runAdbCmd("wm size reset -d " + vdId); } catch (Exception ignored) { }
                try { adb.runAdbCmd("wm density reset -d " + vdId); } catch (Exception ignored) { }
                boolean ok = (ow == reqW && oh == reqH && odpi == reqDpi);
                if (!ok) {
                  top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "resize resident vd in place: pkg=" + pkg + " vdId=" + vdId
                    + " from " + ow + "x" + oh + "/" + odpi + " to " + reqW + "x" + reqH + "/" + reqDpi);
                  writeResizeRequest(adb, vdId, reqW, reqH, reqDpi);
                  long until = System.currentTimeMillis() + 2600L;
                  while (System.currentTimeMillis() < until) {
                    Thread.sleep(200L);
                    String stNow = adb.runAdbCmd("cat " + sf + " 2>/dev/null");
                    if (stNow != null) {
                      String[] np = stNow.trim().split("\\s+");
                      if (np.length >= 5) {
                        try {
                          int nw = Integer.parseInt(np[2]), nh = Integer.parseInt(np[3]), nd = Integer.parseInt(np[4]);
                          if (nw == reqW && nh == reqH && nd == reqDpi) { ok = true; break; }
                        } catch (Exception ignored) { }
                      }
                    }
                  }
                }
                if (ok) {
                  top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "reuse resident vd (in-place): pkg=" + pkg + " vdId=" + vdId + " pid=" + pid);
                  return vdId;
                }
                // 原地改分辨率失败/超时：先看有没有分辨率+PPI 完全对得上的空闲驻留屏，有就直接复用
                Integer exact = findExactMatchIdleVd(adb, device, reqW, reqH, reqDpi, vdId);
                if (exact != null) {
                  top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream",
                    "reuse exact-match resident vd: vdId=" + exact + " target=" + reqW + "x" + reqH + "/" + reqDpi);
                  return exact;
                }
                // 既改不了也没有完全匹配的空闲屏：新建一块独立扩展屏，不误杀旧应用驻留屏上的任务
                top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_stream",
                  "resident vd in-place resize failed and no exact match, create new vd: " + pkg);
                if (!pkg.startsWith(LAUNCHER_VD_KEY)) {
                  pkg = LAUNCHER_VD_KEY + "_" + Long.toHexString(System.nanoTime());
                  sf = stateFile(pkg);
                } else {
                  stopHolderProcesses(adb, pkg, pid);
                  adb.runAdbCmd("rm -f " + sf + " " + sf + ".active " + sf + ".cfg");
                }
              } else if (ow == reqW && oh == reqH && odpi == reqDpi) {
                adb.runAdbCmd("echo " + idleTimeoutMillis + " > " + sf + ".cfg");
                top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "reuse resident vd: pkg=" + pkg + " vdId=" + vdId + " pid=" + pid);
                return vdId;
              }
              top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "resident vd config changed, recreate: pkg=" + pkg
                + " old=" + ow + "x" + oh + "/" + odpi + " new=" + reqW + "x" + reqH + "/" + reqDpi);
              stopHolderProcesses(adb, pkg, pid);
            } else {
              adb.runAdbCmd("rm -f " + sf + " " + sf + ".active " + sf + ".cfg");
            }
          } else {
            adb.runAdbCmd("rm -f " + sf + " " + sf + ".active " + sf + ".cfg");
          }
        } else {
          adb.runAdbCmd("rm -f " + sf + " " + sf + ".active " + sf + ".cfg");
        }
      }

      // 新建前执行最大驻留数量限制（LRU 淘汰最久未投屏的旧驻留应用）
      if (maxCount > 0 && System.currentTimeMillis() < deadline - 1500L) {
        evictLruIfNeeded(adb, device, pkg, maxCount);
      }

      // 下发无竞态启动脚本（仅几百字节纯 ASCII，走 shell base64 写入，避免 sync push 被 adbd 提前 CLSE 误报 connection is closed）
      String scriptB64 = android.util.Base64.encodeToString(
        LAUNCHER_SCRIPT_CONTENT.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
      String scriptTmp = LAUNCHER_REMOTE_SCRIPT + "." + pkgTag(pkg) + "." + System.nanoTime() + ".tmp";
      adb.runAdbCmd("echo " + scriptB64 + " | base64 -d > " + scriptTmp);

      // 新建前兜底清理可能残留的同 key 孤儿 holder（尤其 idleTimeout=0 永不超时的控制台驻留屏）
      stopHolderProcesses(adb, pkg, null);
      String holderCls = holderJar + ":" + serverPackPath;
      String name = vdName(pkg);
      // 启动脚本路径也按 holderKey 隔离，避免多窗格同时首次建 holder 时 mv 同一个公共脚本互相抢占
      String scriptDst = LAUNCHER_REMOTE_SCRIPT + "." + pkgTag(pkg);
      String launchCmd = "mv -f " + scriptTmp + " " + scriptDst + " && sh " + scriptDst
        + " \"" + holderCls + "\" \"" + name + "\" " + reqW + " " + reqH + " " + reqDpi
        + " \"" + sf + "\" " + idleTimeoutMillis + " \"" + pkg + "\"";

      if (System.currentTimeMillis() < deadline - 500L) {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("interrupted");
        long tL = System.currentTimeMillis();
        adb.runAdbCmd(launchCmd);
        top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "holder handshake launcher returned cost=" + (System.currentTimeMillis() - tL)
          + "ms total=" + (System.currentTimeMillis() - tEnter) + "ms pkg=" + pkg);

        String readyCmd = "s=$(cat " + sf + " 2>/dev/null); set -- $s; if [ -n \"$1\" ] && [ -n \"$2\" ] && [ -d \"/proc/$1\" ] "
          + "&& dumpsys display 2>/dev/null | grep -E \"mDisplayId=$2[[:space:]]*$\" >/dev/null; then echo \"OK $2\"; fi";
        while (System.currentTimeMillis() < deadline) {
          Thread.sleep(200);
          String st = adb.runAdbCmd(readyCmd);
          if (st != null && st.trim().startsWith("OK ")) {
            try {
              int vdId = Integer.parseInt(st.trim().substring(3).trim());
              top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "created resident vd ok: pkg=" + pkg + " vdId=" + vdId
                + " size=" + reqW + "x" + reqH + "/" + reqDpi + " totalCost=" + (System.currentTimeMillis() - tEnter) + "ms");
              return vdId;
            } catch (NumberFormatException ignored) {}
          }
        }
      }
      stopHolderProcesses(adb, pkg, null);
      adb.runAdbCmd("rm -f " + sf + " " + sf + ".active " + sf + ".cfg");
      throw new RuntimeException("holder start over budget");
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt();
      throw ie;
    } finally {
      try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  /** 查找分辨率与 PPI 完全匹配目标的其它空闲驻留屏（排除当前这块），用于原地 resize 失败时复用。 */
  private static Integer findExactMatchIdleVd(Adb adb, Device device, int reqW, int reqH, int reqDpi, int excludeVdId) {
    try {
      for (ResidentVd v : queryIdleResidentVds(adb, device)) {
        if (v.displayId != excludeVdId && v.matches(reqW, reqH, reqDpi)) return v.displayId;
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return null;
  }

  // 杀掉匹配该包名的所有 holder 进程（先 TERM 优雅释放虚拟屏，超时再 KILL）
  private static void stopHolderProcesses(Adb adb, String pkg, String extraPid) throws Exception {
    Set<String> pids = new HashSet<>();
    if (extraPid != null && extraPid.matches("\\d+")) pids.add(extraPid);
    String ps = adb.runAdbCmd("ps -A -o PID,ARGS");
    if (ps != null) {
      String tag = "LiteVdHolder";
      String nameTag = vdName(pkg);
      for (String line : ps.split("\n")) {
        // 精确匹配完整 argv token，避免子串把 lc:com.foo.bar 误判为 lc:com.foo 一起杀掉
        boolean nameMatch = false;
        for (String token : line.trim().split("\\s+")) {
          if (nameTag.equals(token)) { nameMatch = true; break; }
        }
        if (line.contains(tag) && nameMatch && line.contains("app_process") && !line.contains("sh -c")) {
          String t = line.trim();
          String first = t.split("\\s+")[0];
          if (first.matches("\\d+")) pids.add(first);
        }
      }
    }
    if (pids.isEmpty()) return;
    StringBuilder killTerm = new StringBuilder();
    for (String pid : pids) killTerm.append("kill ").append(pid).append("; ");
    adb.runAdbCmd(killTerm.toString());
    Thread.sleep(2000);
    StringBuilder kill9 = new StringBuilder();
    for (String pid : pids) {
      String alive = adb.runAdbCmd("test -d /proc/" + pid + " && echo ALIVE");
      if (alive != null && alive.contains("ALIVE")) kill9.append("kill -9 ").append(pid).append("; ");
    }
    if (kill9.length() > 0) adb.runAdbCmd(kill9.toString());
  }

  /**
   * LRU 数量上限控制：新建一块驻留屏前，若当前存活驻留数量已达到上限，按 .active 文件修改时间（最后投屏活跃时间）
   * 升序挑选最久未投屏的应用淘汰：只释放其驻留虚拟屏（任务退回主屏、绝不 force-stop 应用进程），为新屏腾出名额。
   * 保护当前正被本机投屏会话使用的其它应用不被淘汰。
   */
  private static void evictLruIfNeeded(Adb adb, Device device, String newPkg, int maxCount) throws Exception {
    String out = adb.runAdbCmd(
      "for f in /data/local/tmp/lc_vd_*.state; do [ -f \"$f\" ] || continue; "
        + "set -- $(cat \"$f\" 2>/dev/null); "
        + "if [ -n \"$1\" ] && [ -d \"/proc/$1\" ] && [ -n \"$6\" ]; then "
        + "t=$(stat -c %Y \"$f.active\" 2>/dev/null || stat -c %Y \"$f\" 2>/dev/null || echo 0); "
        + "echo \"$t|$6\"; else rm -f \"$f\" \"$f.active\" \"$f.cfg\"; fi; done");
    List<String[]> items = new ArrayList<>();
    if (out != null) {
      for (String raw : out.split("\\r?\\n")) {
        String line = raw.trim();
        if (!line.contains("|")) continue;
        String[] parts = line.split("\\|", 2);
        if (parts.length < 2 || !parts[1].startsWith(VD_NAME_PREFIX)) continue;
        String p = parts[1].substring(VD_NAME_PREFIX.length()).trim();
        if (p.equals(newPkg) || p.startsWith(LAUNCHER_VD_KEY) || p.isEmpty()) continue;
        long ts;
        try { ts = Long.parseLong(parts[0].trim()); } catch (Exception e) { ts = 0L; }
        items.add(new String[]{String.valueOf(ts), p});
      }
    }
    if (items.size() < maxCount) return; // 加一个后仍不超过上限（本包当前未驻留）

    // 收集当前设备正在本机投屏的应用包名作为保护名单，避免把正在投屏的实例杀掉
    Set<String> protecting = new HashSet<>();
    protecting.add(newPkg);
    try {
      for (String instanceUuid : top.saymzx.easycontrol.app.client.Client.getActiveInstanceUuids()) {
        Device d = top.saymzx.easycontrol.app.client.Client.getDevice(instanceUuid);
        String curApp = top.saymzx.easycontrol.app.client.Client.getCurrentApp(instanceUuid);
        if (d != null && device.getOriginUuid().equals(d.getOriginUuid()) && curApp != null && !curApp.isEmpty()) {
          protecting.add(curApp);
        }
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }

    java.util.Collections.sort(items, (a, b) -> {
      long ta = Long.parseLong(a[0]), tb = Long.parseLong(b[0]);
      return ta < tb ? -1 : (ta == tb ? 0 : 1);
    });

    int toEvict = Math.max(1, items.size() - maxCount + 1);
    int evicted = 0;
    for (String[] entry : items) {
      if (evicted >= toEvict) break;
      String victimPkg = entry[1];
      if (protecting.contains(victimPkg)) continue;
      top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "LRU release resident display (app kept alive): " + victimPkg + " to make room for " + newPkg);
      stopHolderProcesses(adb, victimPkg, null);
      adb.runAdbCmd("rm -f " + stateFile(victimPkg)
        + " " + stateFile(victimPkg) + ".active " + stateFile(victimPkg) + ".cfg " + logFile(victimPkg));
      evicted++;
    }
  }

  /**
   * 释放指定包名的常驻虚拟屏（应用随任务退回主屏继续运行）；仅当 forceStopApp=true（用户显式点「结束应用」）时才 force-stop。
   */
  public static void releaseResidentDisplay(Device device, String pkg, boolean forceStopApp) throws Exception {
    Adb adb = openAdb(device);
    try {
      String sf = stateFile(pkg);
      String existing = adb.runAdbCmd("cat " + sf + " 2>/dev/null");
      String extraPid = null;
      if (existing != null && !existing.trim().isEmpty()) {
        String first = existing.trim().split("\\s+")[0];
        if (first.matches("\\d+")) extraPid = first;
      }
      if (forceStopApp) {
        // 先关闭应用，再断开/销毁常驻扩展屏，避免 holder 在退出过程中重建任务
        adb.runAdbCmd("am force-stop " + pkg);
      }
      stopHolderProcesses(adb, pkg, extraPid);
      adb.runAdbCmd("rm -f " + sf + " " + sf + ".active " + sf + ".cfg " + logFile(pkg));
    } finally {
      try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  /** 一键释放该设备全部轻控驻留虚拟屏（应用退回主屏继续运行，不 force-stop），返回释放的屏数量。 */
  public static int releaseAllResidentDisplays(Device device) throws Exception {
    Adb adb = openAdb(device);
    try {
      Set<String> keys = new HashSet<>();
      Set<String> pids = new HashSet<>();
      String out = adb.runAdbCmd("for f in /data/local/tmp/lc_vd_*.state; do [ -f \"$f\" ] || continue; "
        + "set -- $(cat \"$f\" 2>/dev/null); if [ -n \"$6\" ]; then echo \"KEY:$6\"; "
        + "if [ -n \"$1\" ] && [ -d \"/proc/$1\" ]; then echo \"PID:$1\"; fi; fi; done");
      if (out != null) {
        for (String line : out.split("\\r?\\n")) {
          String s = line.trim();
          if (s.startsWith("KEY:")) {
            String n = s.substring(4);
            if (n.startsWith(VD_NAME_PREFIX) && n.length() > VD_NAME_PREFIX.length()) {
              keys.add(n.substring(VD_NAME_PREFIX.length()));
            }
          } else if (s.startsWith("PID:")) {
            String pid = s.substring(4);
            if (pid.matches("\\d+")) pids.add(pid);
          }
        }
      }
      if (!pids.isEmpty()) {
        StringBuilder term = new StringBuilder();
        for (String pid : pids) term.append("kill ").append(pid).append("; ");
        adb.runAdbCmd(term.toString());
        Thread.sleep(2000L);
        StringBuilder kill9 = new StringBuilder();
        for (String pid : pids) {
          kill9.append("[ -d /proc/").append(pid).append(" ] && kill -9 ").append(pid).append("; ");
        }
        adb.runAdbCmd(kill9.toString());
      }
      StringBuilder rm = new StringBuilder("rm -f");
      for (String key : keys) {
        String sf = stateFile(key);
        rm.append(" ").append(sf).append(" ").append(sf).append(".active ")
          .append(sf).append(".cfg ").append(logFile(key));
      }
      adb.runAdbCmd(rm.toString());
      return keys.size();
    } finally {
      try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  public static void updateLauncherIdleTimeoutAsync(Device device, long idleTimeoutMillis) {
    final Device dev = device;
    final long ms = Math.max(0L, idleTimeoutMillis);
    Thread t = new Thread(() -> {
      Adb adb = null;
      try {
        adb = openAdb(dev);
        String cmd = "for f in /data/local/tmp/lc_vd_*.state; do "
          + "[ -f \"$f\" ] || continue; set -- $(cat \"$f\" 2>/dev/null); "
          + "case \"$6\" in lc:" + LAUNCHER_VD_KEY + "*) "
          + "if [ -d \"/proc/$1\" ]; then echo " + ms + " > \"$f.cfg\"; fi ;; esac; done";
        adb.runAdbCmd(cmd);
        top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream",
          "launcher idle timeout updated dynamically: ms=" + ms);
      } catch (Exception e) {
        top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_stream",
          "update launcher idle timeout failed: " + e);
      } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
    }, "lc-launcher-idle-cfg");
    t.setDaemon(true);
    t.start();
  }

  /**
   * 查询被控端当前有哪些包正处于「后台驻留中」（holder 进程存活且状态文件有效）。
   * 只执行一次 shell 命令完成批量检查，返回包名集合。
   */
  public static Set<String> queryResidentPackages(Device device) {
    Set<String> result = new HashSet<>();
    Adb adb = null;
    try {
      adb = openAdb(device);
      String out = adb.runAdbCmd(
        "for f in /data/local/tmp/lc_vd_*.state; do [ -f \"$f\" ] || continue; "
          + "set -- $(cat \"$f\" 2>/dev/null); "
          + "[ -n \"$1\" ] && [ -d \"/proc/$1\" ] && [ -n \"$6\" ] && echo \"$6\"; done");
      if (out != null) {
        for (String raw : out.split("\\r?\\n")) {
          String s = raw.trim();
          if (s.startsWith(VD_NAME_PREFIX) && s.length() > VD_NAME_PREFIX.length()) {
            String p = s.substring(VD_NAME_PREFIX.length());
            if (!p.startsWith(LAUNCHER_VD_KEY)) result.add(p);
          }
        }
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
      if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    return result;
  }
}
