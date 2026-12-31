package top.saymzx.easycontrol.app.client.tools;

import android.hardware.usb.UsbDevice;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.UUID;
import java.util.regex.Pattern;

import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;

public class AdbTools {
  private static final java.util.concurrent.ConcurrentHashMap<String, Adb> allAdbConnect = new java.util.concurrent.ConcurrentHashMap<>();
  private static final java.util.concurrent.ConcurrentHashMap<String, Object> CONNECT_LOCKS = new java.util.concurrent.ConcurrentHashMap<>();
  // 投屏串流使用的 ADB 单包上限：比文件传输的 1MB 小，避免一次灌入多帧削弱流控、增加画面/音频缓冲延迟
  public static final int CAST_ADB_MAX_DATA = 64 * 1024;
  // 投屏 TCP 连接使用大收发缓冲 2MB：Nova 2S（Android 9/WiFi）实测 64KB 会触发 TCP 零窗口长时间停顿、
  // 512KB 仍偶发卡顿；加大缓冲余量避免瞬时读取抖动放大成数秒停顿
  public static final int CAST_TCP_BUFFER = 2 * 1024 * 1024;
  public static final ArrayList<Device> devicesList = new ArrayList<>();
  public static final java.util.Map<String, UsbDevice> usbDevicesList = new java.util.concurrent.ConcurrentHashMap<>();

  // 连接ADB（复用缓存连接）。USB 设备严格复用同一条物理 ADB 会话（多路流靠 localId 复用），避免多实例抢占 USB 端点互相搅乱字节流。
  // 锁粒度为「单设备地址」，网络握手不占全局类锁：一台慢设备/无响应设备不会卡死其他设备的 connectADB。
  public static Adb connectADB(Device device) throws Exception {
    String addressId = device.isLinkDevice() ? device.address : (device.adbTls ? "tls:" : "") + device.address + ":" + device.adbPort;
    Adb adb = allAdbConnect.get(addressId);
    if (adb != null && !adb.isClosed()) return adb;
    Object lock = CONNECT_LOCKS.computeIfAbsent(addressId, k -> new Object());
    synchronized (lock) {
      adb = allAdbConnect.get(addressId);
      if (adb != null && !adb.isClosed()) return adb;
      Adb fresh = newAdbDirect(device); // 网络/USB 握手在单设备锁内完成，不持类锁
      if (device.isLinkDevice()) fresh.markUsbShared();
      Adb existing = allAdbConnect.putIfAbsent(addressId, fresh);
      if (existing != null && !existing.isClosed()) {
        // 并发间隙别的调用方已放入新连接：复用已有连接，避免泄漏多余物理会话
        fresh.closeSharedNow();
        return existing;
      }
      if (existing != null) allAdbConnect.put(addressId, fresh);
      return fresh;
    }
  }

  // 主动断开并清理某台 USB 设备缓存的共享 ADB 会话（用于 USB 拔出或重连复位）
  public static void closeSharedUsbAdb(String address) {
    Adb old = allAdbConnect.remove(address);
    if (old != null) old.closeSharedNow();
  }

  // 新建一条独立 ADB 连接（不进缓存）。用于 scrcpy 控制通道分离：
  // 让 control 走独立的 TCP 连接，避免被 video/audio 的大流量和 OKAY 包队头阻塞，降低操控延迟。
  public static Adb newAdb(Device device) throws Exception {
    return newAdb(device, 0);
  }

  // maxData：TCP ADB 声明的最大包大小；0=默认（文件传输用 1MB；投屏应传 CAST_ADB_MAX_DATA）
  public static Adb newAdb(Device device, int maxData) throws Exception {
    return newAdb(device, maxData, 0);
  }

  public static Adb newAdb(Device device, int maxData, int socketBufferSize) throws Exception {
    return newAdb(device, maxData, socketBufferSize, 0);
  }

  public static Adb newAdb(Device device, int maxData, int socketBufferSize, int readTimeoutMs) throws Exception {
    if (device.isLinkDevice()) return connectADB(device); // USB 单流物理总线统一走共享会话，不另开独立 USB 通道
    return newAdbDirect(device, maxData, socketBufferSize, readTimeoutMs);
  }

  private static Adb newAdbDirect(Device device) throws Exception {
    return newAdbDirect(device, 0, 0, 0);
  }

  private static Adb newAdbDirect(Device device, int maxData, int socketBufferSize, int readTimeoutMs) throws Exception {
    if (device.isLinkDevice()) {
      UsbDevice usb = usbDevicesList.get(device.address);
      if (usb == null) throw new Exception("USB 设备未连接或未授权，请重新插拔数据线并允许访问");
      return new Adb(usb, AppData.keyPair);
    }
    String ip = PublicTools.getIp(device.address);
    if (device.adbTls) {
      java.security.cert.X509Certificate tlsCert = top.saymzx.easycontrol.app.adb.TlsCertHelper.getOrCreateCert(AppData.keyPair.getPrivateKey());
      return new Adb(ip, device.adbPort, AppData.keyPair, tlsCert, maxData, socketBufferSize, readTimeoutMs, true);
    }
    return new Adb(ip, device.adbPort, AppData.keyPair, maxData, socketBufferSize, readTimeoutMs);
  }

  public static void runOnceCmd(Device device, String cmd, MyInterface.MyFunctionBoolean handle) {
    new Thread(() -> {
      try {
        Adb adb = connectADB(device);
        adb.runAdbCmd(cmd);
        handle.run(true);
      } catch (Exception ignored) {
        handle.run(false);
      }
    }).start();
  }

  // 获取被控端所有应用（包名 + 应用名称），通过 app_process 运行 AppListHelper 反射 PackageManager
  private static byte[] localServerJarBytes = null;

  public static void getAppList(Device device, MyInterface.MyFunctionString handle) {
    Thread t = new Thread(() -> {
      Adb adb = null;
      try {
        // 使用独立 ADB 连接：共享连接由 AdbTools 缓存统一管理，不能在本方法 finally 里关闭，
        // 否则会连带关闭其他模块正在复用的共享连接（TCP 设备下表现为投屏/控制流被意外断开）
        adb = newAdb(device);
        // jar 大小一致则复用不重推（tmp->mv 原子替换，避免覆盖正在运行的共享 jar）
        String jarPath = "/data/local/tmp/easycontrol_applist_helper.jar";
        byte[] jarBytes;
        synchronized (AdbTools.class) {
          if (localServerJarBytes == null) {
            java.io.InputStream in = AppData.applicationContext.getResources().openRawResource(top.saymzx.easycontrol.app.R.raw.easycontrol_server);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            localServerJarBytes = bos.toByteArray();
          }
          jarBytes = localServerJarBytes;
        }
        String rs = adb.runAdbCmd("stat -c %s " + jarPath + " 2>/dev/null");
        if (rs == null || !rs.trim().equals(String.valueOf(jarBytes.length))) {
          String tmp = jarPath + "." + UUID.randomUUID().toString().replace("-", "") + ".tmp";
          try {
            adb.pushFile(new java.io.ByteArrayInputStream(jarBytes), tmp, null);
            adb.runAdbCmd("mv -f " + tmp + " " + jarPath);
          } finally {
            adb.runAdbCmd("rm -f " + tmp);
          }
        }
        // 每次独立结果文件（带 UUID）防并发互相覆盖；执行完读取并顺带清理远端临时文件
        String resultFile = "/data/local/tmp/easycontrol_applist_" + UUID.randomUUID().toString().replace("-", "") + ".txt";
        String cmd = "rm -f " + resultFile + "; app_process -Djava.class.path=" + jarPath
          + " / top.saymzx.easycontrol.server.helper.AppListHelper " + resultFile + " >/dev/null 2>&1; cat " + resultFile + " 2>/dev/null; rm -f " + resultFile;
        String output = adb.runAdbCmdUtf8(cmd);
        AppData.uiHandler.post(() -> handle.run(output));
      } catch (Exception e) {
        final String reason = e.getMessage() != null ? e.getMessage() : e.toString();
        AppData.uiHandler.post(() -> {
          android.widget.Toast.makeText(AppData.applicationContext, "连接被控失败：" + reason, android.widget.Toast.LENGTH_LONG).show();
          handle.run(null);
        });
      } finally {
        if (adb != null) try { adb.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
    }, "lc-get-applist-priority");
    t.setPriority(Thread.NORM_PRIORITY + 2);
    t.start();
  }

  // 通过当前 USB 或无线调试 TLS 连接让目标设备开启 5555 端口直连，返回被控 IP（失败返回 null）。handle 在主线程回调。
  public static void enableTcpip5555(Device device, MyInterface.MyFunctionString handle) {
    new Thread(() -> {
      String resultIp = null;
      String knownIp = null;
      try {
        // 重启前先从现有通道查出被控局域网 IPv4（USB 设备 address 是序列号，必须先查真 IP）
        if (device.isNetworkDevice()) knownIp = PublicTools.getIp(device.address);
        try {
          Adb adb = connectADB(device);
          String ipOut = adb.runAdbCmd("ip -o -4 addr show");
          for (String line : ipOut.split("\\r?\\n")) {
            int idx = line.indexOf(" inet ");
            if (idx >= 0) {
              String rest = line.substring(idx + 5).trim();
              int slash = rest.indexOf('/');
              String cand = (slash > 0 ? rest.substring(0, slash) : rest.split("\\s+")[0]).trim();
              if (cand.matches("\\d+\\.\\d+\\.\\d+\\.\\d+") && !cand.startsWith("127.") && !cand.startsWith("169.254.")) {
                knownIp = cand;
                break;
              }
            }
          }
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }

        // 发送 ADB tcpip:5555 指令；adbd 重启监听时当前流可能直接断开抛异常，不据此判失败，以稍后 5555 实测连通为准
        try {
          Adb adb = connectADB(device);
          adb.restartOnTcpip(5555);
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }

        // 轮询实测 IP:5555 普通 TCP ADB 通道直到可用（最多约 12 秒）
        for (int i = 0; i < 12; i++) {
          try { Thread.sleep(i == 0 ? 1200 : 1000); } catch (InterruptedException ignored) {}
          String tryIp = knownIp != null ? knownIp : (device.isNetworkDevice() ? PublicTools.getIp(device.address) : null);
          if (tryIp == null || tryIp.isEmpty()) continue;
          Adb test = null;
          try {
            test = new Adb(tryIp, 5555, AppData.keyPair, 0, 512 * 1024, 3500);
            test.runAdbCmd("echo ok");
            resultIp = tryIp;
          } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } finally {
            if (test != null) try { test.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
          }
          if (resultIp != null) break;
        }
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      final String fIp = resultIp;
      AppData.uiHandler.post(() -> handle.run(fIp));
    }, "Enable5555Worker").start();
  }

  public static void restartOnTcpip(Device device, MyInterface.MyFunctionBoolean handle) {
    new Thread(() -> {
      try {
        Adb adb = connectADB(device);
        String output = adb.restartOnTcpip(5555);
        handle.run(output.contains("restarting"));
      } catch (Exception ignored) {
        handle.run(false);
      }
    }).start();
  }

  public static String describeError(Throwable e, String fallback) {
    String msg = e == null ? null : e.getMessage();
    if (msg == null || msg.trim().isEmpty()) msg = fallback;
    if (msg == null || msg.trim().isEmpty()) msg = AppData.applicationContext.getString(top.saymzx.easycontrol.app.R.string.ui_unknown_error);
    return msg.trim();
  }

  public static void pushFile(Device device, InputStream file, String fileName, long totalBytes,
                              MyInterface.MyFunctionProgress handleProgress, MyInterface.MyFunctionString handleResult) {
    new Thread(() -> {
      Adb adb = null;
      String error = null;
      try {
        String tempFileName = fileName;
        // 临时独立 ADB 通道传输文件，避免占用常驻/投屏通道
        adb = newAdb(device);
        // 目标目录不存在时 adb sync SEND 会在远端创建文件失败，先确保目录存在
        try { adb.runAdbCmd("mkdir -p /sdcard/Download/Easycontrol"); } catch (Exception ignored) {}
        // 因为糟糕的ADB，如果使用中文名的话，会崩溃，所以此处使用随机名词
        if (!Pattern.compile("^[a-zA-Z0-9\\(\\)\\-\\_\\[\\]\\.]+$").matcher(tempFileName).matches()) {
          int dotIndex = tempFileName.lastIndexOf(".");
          tempFileName = UUID.randomUUID() + (dotIndex == -1 ? "" : tempFileName.substring(dotIndex));
        }
        adb.pushFile(file, "/sdcard/Download/Easycontrol/" + tempFileName, totalBytes, handleProgress);
      } catch (Throwable e) {
        error = describeError(e, null);
      } finally {
        try { if (file != null) file.close(); } catch (Exception ignored) {}
        if (adb != null) adb.close();
      }
      final String result = error;
      AppData.uiHandler.post(() -> { if (handleResult != null) handleResult.run(result); });
    }).start();
  }

  // 安装 APK 到被控端：专用 ADB 通道推送临时文件再 pm install，完成后关闭通道
  public static void installApk(Device device, InputStream apk, MyInterface.MyFunctionBoolean handle) {
    installApk(device, apk, -1L, null, null, result -> { if (handle != null) handle.run(result == null || result.isEmpty()); });
  }

  public static void installApk(Device device, InputStream apk, long totalBytes,
                                MyInterface.MyFunctionProgress handleProgress, Runnable onTransferDone,
                                MyInterface.MyFunctionString handleResult) {
    new Thread(() -> {
      Adb adb = null;
      String error = null;
      String remote = null;
      try {
        adb = newAdb(device);
        remote = "/data/local/tmp/easycontrol_install_" + UUID.randomUUID() + ".apk";
        adb.pushFile(apk, remote, totalBytes, handleProgress);
        if (onTransferDone != null) onTransferDone.run();
        adb.runAdbCmd("chmod 644 " + remote);
        // -r 覆盖安装，-d 允许降级安装，-t 允许测试包
        String result = adb.runAdbCmd("pm install -r -d -t " + remote);
        boolean ok = result != null && result.toLowerCase().contains("success");
        if (!ok) {
          String msg = result == null ? "" : result.trim();
          error = msg.isEmpty() ? AppData.applicationContext.getString(top.saymzx.easycontrol.app.R.string.ui_unknown_error) : msg;
        }
      } catch (Throwable e) {
        error = describeError(e, null);
      } finally {
        try { if (apk != null) apk.close(); } catch (Exception ignored) {}
        if (adb != null) {
          if (remote != null) try { adb.runAdbCmd("rm -f " + remote); } catch (Exception ignored) {}
          adb.close();
        }
      }
      final String result = error;
      AppData.uiHandler.post(() -> { if (handleResult != null) handleResult.run(result); });
    }).start();
  }

  private static String parseApkPath(String out) {
    if (out == null) return null;
    for (String line : out.split("\\r?\\n")) {
      String s = line.trim();
      if (s.startsWith("package:")) return s.substring("package:".length()).trim();
    }
    return null;
  }

  // 从被控端拉取某个包的 APK 到本地输出流（导出/安装到本机）：使用专用 ADB 通道，完成后关闭
  public static void pullApk(Device device, String pkg, java.io.OutputStream out, MyInterface.MyFunctionBoolean handle) {
    pullApk(device, pkg, out, null, result -> { if (handle != null) handle.run(result == null || result.isEmpty()); });
  }

  public static void pullApk(Device device, String pkg, java.io.OutputStream out,
                             MyInterface.MyFunctionProgress handleProgress, MyInterface.MyFunctionString handleResult) {
    new Thread(() -> {
      final long PULL_STALL_TIMEOUT_MS = 30000L;
      final java.util.concurrent.atomic.AtomicReference<Adb> adbRef = new java.util.concurrent.atomic.AtomicReference<>();
      final java.util.concurrent.atomic.AtomicLong lastProgressMs = new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
      final java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean(false);
      // 看门狗：真机上若 adbd/同步通道在发送前或传输中失联，read 可能永久阻塞导致 loading 一直转圈；
      // 30 秒内没有任何字节进度（pullFile 每收到一个 sync DATA 块都会回调 onActivity）则主动关闭连接，
      // 让上层按失败结束 loading。进度按字节块更新而非每 MB，避免慢速链路第一 MB 未到 30s 就被误杀。
      Thread watchdog = new Thread(() -> {
        try {
          while (!finished.get()) {
            Thread.sleep(1000);
            Adb cur = adbRef.get();
            if (cur != null && System.currentTimeMillis() - lastProgressMs.get() > PULL_STALL_TIMEOUT_MS) {
              top.saymzx.easycontrol.app.helper.AppLog.e("Easycontrol_pull", "pull stalled > " + PULL_STALL_TIMEOUT_MS + "ms, closing: " + pkg);
              cur.close();
              break;
            }
          }
        } catch (InterruptedException ignored) {
        }
      }, "adb-pull-watchdog");
      watchdog.setDaemon(true);
      watchdog.start();
      Adb adb = null;
      String error = null;
      try {
        top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_pull", "start pkg=" + pkg);
        // 拉取连接开启 25s SO_TIMEOUT：握手/等 pm path/等 sync 数据时长时间无任何字节直接超时异常，
        // 不会卡死在 channel.read 上（看门狗是第二道兜底）。
        adb = newAdb(device, 0, 0, 25000);
        adbRef.set(adb);
        lastProgressMs.set(System.currentTimeMillis());
        long tPath = System.currentTimeMillis();
        String path = parseApkPath(adb.runAdbCmd("pm path " + pkg));
        top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_pull", "pm path (" + (System.currentTimeMillis() - tPath) + "ms): " + path);
        if (path == null || path.isEmpty()) {
          top.saymzx.easycontrol.app.helper.AppLog.e("Easycontrol_pull", "pm path empty for " + pkg);
          error = AppData.applicationContext.getString(top.saymzx.easycontrol.app.R.string.ui_pull_apk_not_found);
        } else {
          lastProgressMs.set(System.currentTimeMillis());
          long totalSize = 0L;
          try {
            String sz = adb.runAdbCmd("stat -c %s '" + path.replace("'", "'\\''") + "'");
            if (sz != null) totalSize = Long.parseLong(sz.trim());
          } catch (Throwable ignored) { totalSize = 0L; }
          adb.pullFile(path, out, totalSize, handleProgress, () -> lastProgressMs.set(System.currentTimeMillis()));
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_pull", "pull success pkg=" + pkg);
        }
      } catch (Throwable e) {
        top.saymzx.easycontrol.app.helper.AppLog.e("Easycontrol_pull", "pullApk failed: " + pkg, e);
        error = describeError(e, null);
      } finally {
        finished.set(true);
        watchdog.interrupt();
        try {
          out.close();
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        if (adb != null) adb.close();
      }
      final String result = error;
      AppData.uiHandler.post(() -> { if (handleResult != null) handleResult.run(result); });
    }).start();
  }
}
