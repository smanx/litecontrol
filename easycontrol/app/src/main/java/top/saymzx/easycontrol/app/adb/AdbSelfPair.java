package top.saymzx.easycontrol.app.adb;

import android.content.Context;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/** 本机无线调试配对的连接端口探测、TLS 实测与设备入库。 */
public final class AdbSelfPair {
  private AdbSelfPair() {}

  public static Device findExisting(Context context, String ip) {
    try {
      for (Device d : AppData.dbHelper.getAll()) {
        if (d.isNetworkDevice() && d.adbTls && ip.equals(d.address)) return d;
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return null;
  }

  public static Device saveDevice(Context context, String ip, int port) {
    Device saved = findExisting(context, ip);
    if (saved == null) {
      saved = new Device(UUID.randomUUID().toString(), Device.TYPE_NETWORK);
      saved.name = context.getString(R.string.self_pair_device_name);
      saved.address = ip;
      saved.adbPort = port;
      saved.adbTls = true;
      AppData.dbHelper.insert(saved);
    } else {
      saved.adbPort = port;
      AppData.dbHelper.update(saved);
    }
    return saved;
  }

  public static boolean verifyTls(String host, int port) {
    Device probe = new Device("self-probe-" + UUID.randomUUID(), Device.TYPE_NETWORK);
    probe.address = host;
    probe.adbPort = port;
    probe.adbTls = true;
    top.saymzx.easycontrol.app.adb.Adb adb = null;
    try {
      adb = AdbTools.newAdb(probe, 0, 2 * 1024 * 1024, 2500);
      adb.runAdbCmd("echo ok");
      return true;
    } catch (Exception ignored) {
      return false;
    } finally {
      if (adb != null) try { adb.close(); } catch (Exception ignored) {}
    }
  }

  /**
   * 在 host 上查找可用 TLS 连接端口：优先 mDNS 已发现的端口与 manualPort，未命中再并发 TCP 扫描临时端口区间。
   * 返回 >0 为实测通过 `echo ok` 的端口，超时返回 -1。
   */
  public static int findConnectPort(String host, Collection<Integer> mdnsPorts, int manualPort,
                                    long timeoutMs, boolean[] cancelFlag) {
    Set<Integer> priorityPorts = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
    if (manualPort > 0) priorityPorts.add(manualPort);
    for (Integer p : mdnsPorts) {
      if (p != null && p > 0 && p != manualPort) priorityPorts.add(p);
    }

    long deadline = System.currentTimeMillis() + timeoutMs;
    Set<Integer> tried = new HashSet<>();
    ExecutorService scanPool = Executors.newFixedThreadPool(64, r -> {
      Thread t = new Thread(r, "SelfAdbTlsProbe");
      t.setDaemon(true);
      return t;
    });
    int scanCursor = 32768;
    try {
      while (!cancelFlag[0] && System.currentTimeMillis() < deadline) {
        ArrayList<Integer> toTry = new ArrayList<>();
        synchronized (priorityPorts) {
          for (Integer p : priorityPorts) {
            if (p == null) continue;
            if (!tried.contains(p) || p == manualPort) toTry.add(p);
          }
        }
        if (toTry.isEmpty() && manualPort <= 0) {
          for (Integer op : tcpProbeOpenPorts(scanPool, host, scanCursor, 400)) {
            if (!tried.contains(op)) toTry.add(op);
          }
          scanCursor += 400;
          if (scanCursor > 60999) scanCursor = 32768;
        }
        for (int p : toTry) {
          if (cancelFlag[0]) break;
          tried.add(p);
          if (verifyTls(host, p)) return p;
        }
        if (cancelFlag[0]) break;
        try { Thread.sleep(250); } catch (InterruptedException ignored) { break; }
        if (manualPort > 0) tried.remove(manualPort);
      }
    } finally {
      scanPool.shutdownNow();
    }
    return -1;
  }

  private static ArrayList<Integer> tcpProbeOpenPorts(ExecutorService pool, String host, int startPort, int count) {
    ArrayList<Integer> open = new ArrayList<>();
    ExecutorCompletionService<Integer> ecs = new ExecutorCompletionService<>(pool);
    int submitted = 0;
    for (int i = 0; i < count; i++) {
      int port = startPort + i;
      if (port > 65535) break;
      ecs.submit(() -> {
        Socket s = new Socket();
        try {
          s.connect(new InetSocketAddress(host, port), 180);
          return port;
        } catch (Exception e) {
          return -1;
        } finally {
          try { s.close(); } catch (Exception ignored) {}
        }
      });
      submitted++;
    }
    long waitDeadline = System.currentTimeMillis() + 700;
    for (int i = 0; i < submitted; i++) {
      long remain = waitDeadline - System.currentTimeMillis();
      if (remain <= 0) break;
      try {
        java.util.concurrent.Future<Integer> f = ecs.poll(remain, java.util.concurrent.TimeUnit.MILLISECONDS);
        if (f == null) break;
        Integer r = f.get();
        if (r != null && r > 0) open.add(r);
      } catch (Exception ignored) {}
    }
    return open;
  }
}
