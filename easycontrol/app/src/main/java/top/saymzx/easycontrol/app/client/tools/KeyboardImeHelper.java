package top.saymzx.easycontrol.app.client.tools;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiTheme;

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
  private static final Set<String> activeLocalAddresses = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
  // deviceKey -> 已施加 HIDE 策略的 displayId（恢复时精确还原同一 display）
  private static final Map<String, Integer> policyHideApplied = new ConcurrentHashMap<>();
  private static final Map<String, ClientController> reqControllers = new ConcurrentHashMap<>();
  private static final Map<String, Boolean> desiredLocal = new ConcurrentHashMap<>();
  private static final Set<String> runningKeys = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
  private static final Set<String> pushedJarDevices = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
  private static volatile long lastHealStamp = 0L;

  // ===== 集成 ADB Keyboard（内置 APK 一键安装 + 非强制引导）=====
  private static final String ADB_KB_PKG = "com.android.adbkeyboard";
  private static final String PREF_KB = "keyboard_ime";
  private static final long INSTALL_CACHE_TTL_MS = 30_000L;
  private static final Map<String, Boolean> installedCache = new ConcurrentHashMap<>();
  private static final Map<String, Long> installedCacheAt = new ConcurrentHashMap<>();
  private static final Set<String> installingKeys = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
  // 本次 App 运行期间用户通过 X / 外部点击关闭提示的设备（不持久化，重启 App 后仍可再引导一次）
  private static final Set<String> promptClosedSessionKeys = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

  public interface BoolCallback { void onResult(boolean value); }
  public interface InstallCallback { void onResult(boolean ok, String detail); }

  private static SharedPreferences kbPrefs() {
    return AppData.applicationContext.getSharedPreferences(PREF_KB, Context.MODE_PRIVATE);
  }

  private static String deviceStoreKey(Device device) {
    String u = device.getOriginUuid();
    if (u == null || u.isEmpty()) u = device.uuid != null ? device.uuid : device.address;
    return u;
  }

  private static boolean isAdbKbPromptDismissed(Device device) {
    String k = deviceStoreKey(device);
    if (k == null) return true;
    try {
      if (kbPrefs().getBoolean("adbkb_dismissed_" + k, false)) return true;
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return promptClosedSessionKeys.contains(k);
  }

  private static void persistAdbKbDismissed(Device device, boolean dismissed) {
    String k = deviceStoreKey(device);
    if (k == null) return;
    try {
      kbPrefs().edit().putBoolean("adbkb_dismissed_" + k, dismissed).apply();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  private static void postUi(Runnable r) {
    if (AppData.uiHandler != null) AppData.uiHandler.post(r);
    else new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
  }

  // 异步检查被控是否已安装 ADB Keyboard（默认缓存 30 秒；forceRefresh=true 强制重查），回调在主线程
  public static void checkAdbKeyboardInstalledAsync(Device device, boolean forceRefresh, BoolCallback cb) {
    if (device == null) {
      postUi(() -> { if (cb != null) cb.onResult(false); });
      return;
    }
    final String key = device.uuid != null ? device.uuid : device.address;
    Long at = installedCacheAt.get(key);
    Boolean cached = installedCache.get(key);
    if (!forceRefresh && cached != null && at != null && System.currentTimeMillis() - at < INSTALL_CACHE_TTL_MS) {
      postUi(() -> { if (cb != null) cb.onResult(cached); });
      return;
    }
    Thread t = new Thread(() -> {
      Adb adb = null;
      boolean installed = false;
      try {
        adb = AdbTools.newAdb(device);
        String out = adb.runAdbCmd("pm path " + ADB_KB_PKG);
        installed = out != null && out.contains("package:");
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
        closeAdb(adb);
      }
      installedCache.put(key, installed);
      installedCacheAt.put(key, System.currentTimeMillis());
      final boolean res = installed;
      postUi(() -> { if (cb != null) cb.onResult(res); });
    }, "lc-adbkb-check");
    t.setDaemon(true);
    t.start();
  }

  // 手动切换为本机键盘时的非强制引导：仅当被控未安装且用户未选择「暂不安装」时弹出
  public static void maybePromptAdbKeyboardOnSwitch(Device device, Activity hostActivity, boolean overlayWindow, ClientController activeController) {
    if (device == null || isAdbKbPromptDismissed(device)) return;
    checkAdbKeyboardInstalledAsync(device, false, installed -> {
      if (installed || isAdbKbPromptDismissed(device)) return;
      try {
        final Context ctx;
        if (overlayWindow) {
          // 小窗为悬浮窗，与 QuickSwitchAppDialog 一致使用 MainActivity 上下文 + overlayWindow=true
          if (AppData.mainActivity == null || AppData.mainActivity.isFinishing()) return;
          ctx = AppData.mainActivity;
        } else {
          if (hostActivity == null || hostActivity.isFinishing()) return;
          ctx = hostActivity;
        }
        final UiBottomSheetDialog sheet = new UiBottomSheetDialog(ctx, overlayWindow)
          .setTitle(ctx.getString(R.string.ui_adbkb_prompt_title))
          .setCloseVisible(true);

        TextView body = new TextView(ctx);
        body.setText(ctx.getString(R.string.ui_adbkb_prompt_msg));
        body.setTextSize(14.5f);
        body.setTextColor(UiTheme.text(ctx));
        body.setLineSpacing(0f, 1.25f);
        int px = UiTheme.dp(ctx, 20f);
        body.setPadding(px, UiTheme.dp(ctx, 2f), px, UiTheme.dp(ctx, 6f));
        sheet.setScrollContent(body, 300f);

        final boolean[] handled = {false};
        sheet.addButton(ctx.getString(R.string.ui_adbkb_btn_install), UiBottomSheetDialog.BUTTON_PRIMARY, dialog -> {
          handled[0] = true;
          persistAdbKbDismissed(device, false);
          Toast.makeText(AppData.applicationContext, R.string.ui_adbkb_installing, Toast.LENGTH_SHORT).show();
          installAdbKeyboardAsync(device, activeController, (ok, detail) -> {
            if (ok) {
              Toast.makeText(AppData.applicationContext, R.string.ui_adbkb_install_ok, Toast.LENGTH_SHORT).show();
            } else {
              Context app = AppData.applicationContext;
              String msg = app.getString(R.string.ui_adbkb_install_fail);
              if (detail != null && !detail.isEmpty()) msg = msg + "\n" + detail;
              Toast.makeText(app, msg, Toast.LENGTH_LONG).show();
            }
          });
          return true;
        });
        sheet.addButton(ctx.getString(R.string.ui_adbkb_btn_not_now), UiBottomSheetDialog.BUTTON_SECONDARY, dialog -> {
          handled[0] = true;
          persistAdbKbDismissed(device, true);
          return true;
        });
        sheet.setOnDismissListener((DialogInterface d) -> {
          if (!handled[0]) {
            // 点 X / 外部 / 返回取消：本次 App 运行内不再自动弹，不持久化写入
            String k = deviceStoreKey(device);
            if (k != null) promptClosedSessionKeys.add(k);
          }
        });
        sheet.show();
      } catch (Exception e) {
        Toast.makeText(AppData.applicationContext, R.string.ui_adbkb_prompt_title, Toast.LENGTH_SHORT).show();
      }
    });
  }

  // 一键安装内置的 ADB Keyboard APK 到被控并启用输入法；成功且当前会话处于本机键盘模式时立即切换生效
  public static void installAdbKeyboardAsync(Device device, ClientController activeController, InstallCallback cb) {
    if (device == null) {
      postUi(() -> { if (cb != null) cb.onResult(false, ""); });
      return;
    }
    final String key = device.uuid != null ? device.uuid : device.address;
    if (!installingKeys.add(key)) {
      // 同一设备已有安装任务在跑：只提示正在安装，不触发失败回调误导用户
      postUi(() -> Toast.makeText(AppData.applicationContext, R.string.ui_adbkb_installing, Toast.LENGTH_SHORT).show());
      return;
    }
    Thread t = new Thread(() -> {
      Adb pushAdb = null, installAdb = null, checkAdb = null;
      boolean ok = false;
      String errDetail = "";
      String remoteApk = "/data/local/tmp/lc_adb_keyboard_" + BuildConfig.VERSION_CODE + ".apk";
      final String[] installOut = new String[1];
      final Object finishLock = new Object();
      final boolean[] finished = {false};
      try {
        // 1. 推送内置 APK 到被控临时目录（独立连接）
        pushAdb = AdbTools.newAdb(device);
        pushAdb.runAdbCmd("rm -f " + remoteApk);
        InputStream in = AppData.applicationContext.getResources().openRawResource(R.raw.adb_keyboard);
        pushAdb.pushFile(in, remoteApk, null);
        closeAdb(pushAdb);
        pushAdb = null;

        // 2. 独立连接执行 pm install：ColorOS/MIUI 等 ROM 可能拉起被控端安装确认页并挂起等待用户点击，
        //    因此不让它阻塞结果轮询连接
        installAdb = AdbTools.newAdb(device);
        final Adb iadb = installAdb;
        Thread it = new Thread(() -> {
          try {
            installOut[0] = iadb.runAdbCmd("pm install -r -d " + remoteApk);
          } catch (Exception e) {
            installOut[0] = "EX:" + (e.getMessage() != null ? e.getMessage() : "");
          } finally {
            synchronized (finishLock) { finished[0] = true; finishLock.notifyAll(); }
          }
        }, "lc-adbkb-pm");
        it.setDaemon(true);
        it.start();

        // 3. 使用独立查询连接轮询 pm path：一旦远端确认完成（或原生系统秒装完成）立即感知成功
        checkAdb = AdbTools.newAdb(device);
        long deadline = System.currentTimeMillis() + 60_000L;
        while (System.currentTimeMillis() < deadline) {
          try { Thread.sleep(1500); } catch (InterruptedException ie) { break; }
          String pathOut = null;
          try {
            pathOut = checkAdb.runAdbCmd("pm path " + ADB_KB_PKG);
          } catch (Exception e) {
            closeAdb(checkAdb);
            try { checkAdb = AdbTools.newAdb(device); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
            continue;
          }
          if (pathOut != null && pathOut.contains("package:")) {
            ok = true;
            break;
          }
          synchronized (finishLock) {
            // pm 明确返回 Failure（非超时异常 EX:）且包仍未装上：立即报错退出，无需空等
            if (finished[0] && installOut[0] != null && !installOut[0].startsWith("EX:")
                && installOut[0].contains("Failure")) {
              String[] lines = installOut[0].trim().split("\n");
              String last = lines.length > 0 ? lines[lines.length - 1].trim() : installOut[0].trim();
              errDetail = last.length() > 100 ? last.substring(0, 100) : last;
              break;
            }
          }
        }
        if (ok) {
          try { checkAdb.runAdbCmd("ime enable " + ADB_IME); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          installedCache.put(key, true);
          installedCacheAt.put(key, System.currentTimeMillis());
          persistAdbKbDismissed(device, false);
        } else if (errDetail.isEmpty()) {
          errDetail = AppData.applicationContext.getString(R.string.ui_adbkb_confirm_timeout_hint);
        }
      } catch (Exception e) {
        errDetail = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        if (errDetail.length() > 100) errDetail = errDetail.substring(0, 100);
      } finally {
        closeAdb(pushAdb);
        closeAdb(installAdb);
        closeAdb(checkAdb);
        // 用全新独立连接清理临时安装包，确保前面任何超时/阻塞都不影响 rm -f 执行
        Adb cleanAdb = null;
        try {
          cleanAdb = AdbTools.newAdb(device);
          cleanAdb.runAdbCmd("rm -f " + remoteApk);
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
          closeAdb(cleanAdb);
        }
        installingKeys.remove(key);
      }
      final boolean resOk = ok;
      final String resDetail = errDetail;
      // 若调用方传入了当前活跃会话的 Controller 且仍处于本机键盘模式，安装成功后立即切换到 ADB Keyboard 生效
      if (resOk && activeController != null) {
        try {
          Device cd = activeController.getDevice();
          if (cd != null && cd.useLocalKeyboard) {
            applyMirrorForMode(cd, true, activeController.getRemoteSdk(), activeController);
          }
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      postUi(() -> { if (cb != null) cb.onResult(resOk, resDetail); });
    }, "lc-adbkb-install");
    t.setDaemon(true);
    t.start();
  }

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
        try { if (adb != null) closeAdb(adb); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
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
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
      closeAdb(adb);
    }
  }

  // 会话关闭/控制器销毁时清理静态引用，避免已关闭的 ClientController 被长期持有
  public static void onControllerClosed(Device device, ClientController controller) {
    if (controller != null) {
      for (Map.Entry<String, ClientController> e : reqControllers.entrySet()) {
        if (e.getValue() == controller) reqControllers.remove(e.getKey(), controller);
      }
    }
    if (device != null) {
      String key = device.uuid != null ? device.uuid : device.address;
      if (key != null) reqControllers.remove(key);
      // 不清理 desiredLocal：restoreMirror 可能刚投递了 false 恢复任务，需由 drainQueue 正常消费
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
        // 若之前走过 setDisplayImePolicy(HIDE) 兜底分支，保留 policyHideApplied 记录以便 restoreRemoteIme 时还原策略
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
          } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
        dispId = maxNonZero;
      }
      adb.runAdbCmd("app_process -Djava.class.path=" + JAR_PATH
        + " / top.saymzx.easycontrol.server.helper.ImePolicyHelper " + dispId + " 2");
      policyHideApplied.put(key, dispId);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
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
        // Android 常量 0 = DISPLAY_IME_POLICY_LOCAL（本地显示键盘）
        adb.runAdbCmd("app_process -Djava.class.path=" + JAR_PATH
          + " / top.saymzx.easycontrol.server.helper.ImePolicyHelper " + hiddenDisp + " 0");
      }
      // 远端键盘模式下始终确保当前会话目标屏为 LOCAL(0)：scrcpy 对 display_id 模式启动时不设置 policy，
      // 虚拟屏默认是 FALLBACK_DISPLAY(1) 会把键盘退回主屏 0 显示，导致投屏内看不到远端键盘。
      if (device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR) {
        int curDisp = controller != null ? controller.getTargetImeDisplayId() : -1;
        if (curDisp > 0) {
          ensureJar(adb, key);
          adb.runAdbCmd("app_process -Djava.class.path=" + JAR_PATH
            + " / top.saymzx.easycontrol.server.helper.ImePolicyHelper " + curDisp + " 0");
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_ime", "restoreRemoteIme set LOCAL(0) on vd=" + curDisp);
        }
      }
      activeLocalAddresses.remove(device.address);
    } catch (Exception ignored) {
      activeLocalAddresses.remove(device.address);
    } finally {
      closeAdb(adb);
    }
  }

  /**
     * 非镜像会话建立后提前把目标虚拟屏的 DisplayImePolicy 设为 LOCAL(0)。
     * 后台异步执行不阻塞建流；最多等待目标 VD id 约 4 秒（驻留 VD 在 ScrcpyStream 阶段即已生成 id）。
     */
  public static void ensureVdLocalImePolicy(final Device device, final ClientController controller) {
    if (device == null || device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR) return;
    Thread t = new Thread(() -> {
      Adb adb = null;
      try {
        int vdId = -1;
        for (int i = 0; i < 16; i++) {
          if (controller != null) vdId = controller.getTargetImeDisplayId();
          if (vdId > 0) break;
          Thread.sleep(500L);
        }
        if (vdId <= 0) {
          top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_ime", "ensureVdLocalImePolicy skip: vdId unresolved");
          return;
        }
        adb = AdbTools.newAdb(device);
        ensureJar(adb, device.uuid != null ? device.uuid : device.getOriginUuid());
        String out = adb.runAdbCmd("app_process -Djava.class.path=" + JAR_PATH
          + " / top.saymzx.easycontrol.server.helper.ImePolicyHelper " + vdId + " 0");
        top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_ime", "ensure LOCAL(0) on vd=" + vdId + " -> " + (out != null ? out.trim() : ""));
      } catch (Exception e) {
        top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_ime", "ensureVdLocalImePolicy failed: " + e.getMessage());
      } finally {
        closeAdb(adb);
      }
    }, "lc-vd-ime-policy");
    t.setDaemon(true);
    t.start();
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
      try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }
}
