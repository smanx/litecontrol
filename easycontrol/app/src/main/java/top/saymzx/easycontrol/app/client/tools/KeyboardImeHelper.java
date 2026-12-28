package top.saymzx.easycontrol.app.client.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/**
 * 主屏镜像（display 0）本机键盘模式下「远端不弹键盘、输入框焦点完整保留」方案。
 * 优先方案：被控已安装无界面 ADB Keyboard（com.android.adbkeyboard/.AdbIME）时，临时切默认输入法到它——
 * 它是系统原生绑定的 InputMethodService（输入框焦点与 InputConnection 完整保留），但不弹大键盘（仅底部一条窄状态条），
 * 本机键盘文字经 injectText / 剪贴板粘贴稳定进框，不会出现 BACK 收键盘导致的失焦问题。
 * 正常恢复：切回远端键盘、关闭会话（ClientController.close）时立即恢复原默认输入法。
 * 异常自愈：若主控被强杀未能及时恢复，不在被控驻留任何后台进程；待主控 App 回到主界面（MainActivity.onResume）
 * 调用 healStrayAdbImeAsync() 时，自动把处于空闲态但仍停留在 ADB Keyboard 的在线设备切回正常输入法。
 * 兜底：被控未安装 ADB Keyboard 时退回 setDisplayImePolicy(policy=2) 纯窗口隐藏（不发 BACK/ESC，不碰焦点）。
 */
public final class KeyboardImeHelper {
  private static final String ADB_IME = "com.android.adbkeyboard/.AdbIME";
  private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
  private static final String JAR_PATH = "/data/local/tmp/lc_ime_helper_" + top.saymzx.easycontrol.app.BuildConfig.VERSION_CODE + ".apk";

  private static final Map<String, String> savedOrigImes = new ConcurrentHashMap<>();
  private static final Set<String> activeLocalAddresses = ConcurrentHashMap.newKeySet();
  // deviceKey -> 已施加 HIDE 策略的 displayId（恢复时精确还原同一 display）
  private static final Map<String, Integer> policyHideApplied = new ConcurrentHashMap<>();
  private static final Map<String, ClientController> reqControllers = new ConcurrentHashMap<>();
  private static final Map<String, Boolean> desiredLocal = new ConcurrentHashMap<>();
  private static final Set<String> runningKeys = ConcurrentHashMap.newKeySet();
  private static final Set<String> pushedJarDevices = ConcurrentHashMap.newKeySet();
  private static volatile long lastHealStamp = 0L;

  private KeyboardImeHelper() {}

  // 缓存一条用于按需查询被控 IME 状态的 ADB 连接（只在用户点击画面后查一次，不做持续轮询）
  private static final Map<String, Adb> queryAdbs = new ConcurrentHashMap<>();

  // 后台线程调用：查询被控当前是否处于「输入框已请求软键盘」状态（mInputShown=true）
  public static boolean isRemoteImeRequested(Device device) {
    if (device == null) return false;
    String key = device.uuid != null ? device.uuid : device.address;
    if (key == null) return false;
    synchronized (queryAdbs) {
      Adb adb = queryAdbs.get(key);
      try {
        if (adb == null || adb.isClosed()) {
          adb = AdbTools.newAdb(device);
          queryAdbs.put(key, adb);
        }
        String out = adb.runAdbCmd("dumpsys input_method");
        if (out != null) {
          for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.startsWith("mShowRequested=")) {
              return t.contains("mInputShown=true") || t.contains("mInputShown : true");
            }
          }
        }
      } catch (Exception e) {
        try { if (adb != null) closeAdb(adb); } catch (Exception ignored) {}
        queryAdbs.remove(key);
      }
      return false;
    }
  }

  // 主屏镜像与单应用/扩展屏统一：ColorOS 上 IWindowManager.setDisplayImePolicy 对虚拟屏 hide 也可能失效，
  // 用系统绑定的无界面 ADB Keyboard 切默认输入法可跨所有 display 稳定不弹远端键盘且保留焦点
  public static void applyMirrorForMode(Device device, boolean localMode, int remoteSdk) {
    applyMirrorForMode(device, localMode, remoteSdk, null);
  }

  public static void applyMirrorForMode(Device device, boolean localMode, int remoteSdk, ClientController controller) {
    if (device == null) return;
    requestMode(device, localMode && remoteSdk >= 29, controller);
  }

  public static void restoreMirror(Device device) {
    restoreMirror(device, null);
  }

  public static void restoreMirror(Device device, ClientController controller) {
    if (device == null) return;
    String key = device.uuid != null ? device.uuid : device.address;
    if (key == null) return;
    if (!activeLocalAddresses.contains(device.address) && !savedOrigImes.containsKey(key) && !policyHideApplied.containsKey(key) && !Boolean.TRUE.equals(desiredLocal.get(key))) return;
    requestMode(device, false, controller);
  }

  // 主界面回到前台时自愈上次异常强杀残留的 ADB Keyboard（仅切非活跃本机键盘会话的设备）
  public static void healStrayAdbImeAsync() {
    long now = System.currentTimeMillis();
    if (now - lastHealStamp < 8000L) return;
    lastHealStamp = now;
    final List<Device> snapshot = new ArrayList<>(AdbTools.devicesList);
    EXEC.execute(() -> {
      for (Device d : snapshot) {
        if (d == null || d.isLinkDevice() || activeLocalAddresses.contains(d.address)) continue;
        healOneDevice(d);
      }
    });
  }

  private static void healOneDevice(Device d) {
    Adb adb = null;
    try {
      adb = AdbTools.newAdb(d);
      String cur = adb.runAdbCmd("settings get secure default_input_method");
      if (cur != null && cur.contains("com.android.adbkeyboard") && !activeLocalAddresses.contains(d.address)) {
        String list = adb.runAdbCmd("ime list -s");
        if (list != null) {
          for (String line : list.split("\n")) {
            String id = line.trim();
            if (id.length() > 3 && !id.startsWith("com.android.adbkeyboard")) {
              adb.runAdbCmd("ime set " + id);
              break;
            }
          }
        }
      }
    } catch (Exception ignored) {
    } finally {
      closeAdb(adb);
    }
  }

  private static void requestMode(Device device, boolean localMode, ClientController controller) {
    final String key = device.uuid != null ? device.uuid : device.address;
    if (key == null) return;
    if (controller != null) reqControllers.put(key, controller);
    desiredLocal.put(key, localMode);
    if (runningKeys.add(key)) EXEC.execute(() -> drainQueue(device, key));
  }

  private static void drainQueue(Device device, String key) {
    try {
      while (true) {
        Boolean target = desiredLocal.remove(key);
        if (target == null) break;
        Boolean newer = desiredLocal.remove(key);
        if (newer != null) target = newer;
        ClientController controller = reqControllers.get(key);
        if (target) applyLocalMode(device, key, controller);
        else restoreRemoteIme(device, key, controller);
      }
    } finally {
      runningKeys.remove(key);
      if (desiredLocal.containsKey(key) && runningKeys.add(key)) {
        EXEC.execute(() -> drainQueue(device, key));
      }
    }
  }

  // 解析未安装 ADB Keyboard 时的兜底策略目标 displayId：镜像恒为 0，非镜像取当前会话真实虚拟屏 ID
  // （虚拟屏认领是异步的，未就绪时最多等 ~2.4s；仍未知再从 dumpsys display 取非 0 的最大 displayId 兜底）。
  private static int resolveFallbackDisplayId(Device device, ClientController controller) {
    if (device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR) return 0;
    for (int i = 0; i < 6; i++) {
      if (controller != null) {
        int id = controller.getTargetImeDisplayId();
        if (id > 0) return id;
      }
      try { Thread.sleep(400); } catch (InterruptedException e) { break; }
    }
    return -1;
  }

  private static void applyLocalMode(Device device, String key, ClientController controller) {
    Adb adb = null;
    try {
      adb = AdbTools.newAdb(device);
      String probe = adb.runAdbCmd("pm path com.android.adbkeyboard; settings get secure default_input_method");
      String path = null, cur = null;
      if (probe != null) {
        for (String line : probe.split("\n")) {
          String t = line.trim();
          if (t.startsWith("package:")) path = t;
          else if (t.contains("/") && !t.contains(" ")) cur = t;
        }
      }
      if (path != null) {
        String origIme = savedOrigImes.get(key);
        if (origIme == null && cur != null && cur.contains("/") && !cur.contains("com.android.adbkeyboard")) {
          origIme = cur;
          savedOrigImes.put(key, origIme);
        }
        activeLocalAddresses.add(device.address);
        adb.runAdbCmd("ime enable " + ADB_IME + "; ime set " + ADB_IME);
        policyHideApplied.remove(key);
        return;
      }

      activeLocalAddresses.add(device.address);
      ensureJar(adb, key);
      int dispId = resolveFallbackDisplayId(device, controller);
      if (dispId < 0) {
        // 非镜像仍未认领到时，从被控在线显示器里挑非主屏的最大 displayId（新建的虚拟屏 ID 单调递增）
        String dumps = adb.runAdbCmd("dumpsys display");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("mDisplayId=(\\d+)").matcher(dumps != null ? dumps : "");
        int maxNonZero = 0;
        while (m.find()) {
          try {
            int v = Integer.parseInt(m.group(1));
            if (v > maxNonZero) maxNonZero = v;
          } catch (Exception ignored) {}
        }
        dispId = maxNonZero;
      }
      adb.runAdbCmd("app_process -Djava.class.path=" + JAR_PATH
        + " / top.saymzx.easycontrol.server.helper.ImePolicyHelper " + dispId + " 2");
      policyHideApplied.put(key, dispId);
    } catch (Exception ignored) {
    } finally {
      closeAdb(adb);
    }
  }

  private static void restoreRemoteIme(Device device, String key, ClientController controller) {
    synchronized (queryAdbs) {
      Adb q = queryAdbs.remove(key);
      if (q != null) closeAdb(q);
    }
    Adb adb = null;
    try {
      adb = AdbTools.newAdb(device);
      String orig = savedOrigImes.remove(key);
      String curNow = adb.runAdbCmd("settings get secure default_input_method");
      if (curNow != null) curNow = curNow.trim();
      if (orig != null && orig.length() > 0 && !orig.contains("com.android.adbkeyboard")) {
        adb.runAdbCmd("ime set " + orig);
      } else if (curNow != null && curNow.contains("com.android.adbkeyboard")) {
        String list = adb.runAdbCmd("ime list -s");
        if (list != null) {
          for (String line : list.split("\n")) {
            String id = line.trim();
            if (id.length() > 3 && !id.startsWith("com.android.adbkeyboard")) {
              adb.runAdbCmd("ime set " + id);
              break;
            }
          }
        }
      }

      Integer hiddenDisp = policyHideApplied.remove(key);
      if (hiddenDisp != null) {
        ensureJar(adb, key);
        // 非镜像 scrcpy 启动参数为 display_ime_policy=local(0)，镜像 display 0 恢复 0 也是正常本地显示
        adb.runAdbCmd("app_process -Djava.class.path=" + JAR_PATH
          + " / top.saymzx.easycontrol.server.helper.ImePolicyHelper " + hiddenDisp + " 0");
        if (controller != null) {
          int curDisp = controller.getTargetImeDisplayId();
          if (curDisp > 0 && curDisp != hiddenDisp) {
            adb.runAdbCmd("app_process -Djava.class.path=" + JAR_PATH
              + " / top.saymzx.easycontrol.server.helper.ImePolicyHelper " + curDisp + " 0");
          }
        }
      }
      activeLocalAddresses.remove(device.address);
    } catch (Exception ignored) {
      activeLocalAddresses.remove(device.address);
    } finally {
      closeAdb(adb);
    }
  }

  private static void ensureJar(Adb adb, String key) throws Exception {
    if (!pushedJarDevices.contains(key)) {
      adb.runAdbCmd("rm -f " + JAR_PATH);
      adb.pushFile(AppData.applicationContext.getResources().openRawResource(R.raw.easycontrol_server), JAR_PATH, null);
      pushedJarDevices.add(key);
    }
  }

  private static void closeAdb(Adb adb) {
    if (adb != null) {
      try { adb.close(); } catch (Exception ignored) {}
    }
  }
}
