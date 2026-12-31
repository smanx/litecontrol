package top.saymzx.easycontrol.app.adb;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;

/**
 * 基于系统 NsdManager 的无线调试 mDNS 端口自动发现：
 * - _adb-tls-connect._tcp：无线调试主界面的「连接端口」（随机 TLS 端口）；
 * - _adb-tls-pairing._tcp：配对弹窗打开时广播的「配对地址与配对端口」。
 * 在 windowMs 时间窗内一旦解析出有效服务立即实时回调主线程，窗口结束后回调结束。
 */
public final class AdbMdns {
  public interface Callback {
    void onFound(String connectIp, Integer connectPort, String pairIp, Integer pairPort);
    void onDone(boolean foundAny);
  }

  private final NsdManager nsdManager;
  private final android.net.wifi.WifiManager.MulticastLock multicastLock;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private NsdManager.DiscoveryListener connectListener;
  private NsdManager.DiscoveryListener pairListener;
  private final long windowMs;
  private final Callback callback;
  private volatile boolean finished = false;
  private String connectIp;
  private Integer connectPort;
  private String pairIp;
  private Integer pairPort;

  public AdbMdns(Context context, long windowMs, Callback callback) {
    this.nsdManager = (NsdManager) context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
    android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
    android.net.wifi.WifiManager.MulticastLock lock = null;
    try {
      if (wm != null) {
        lock = wm.createMulticastLock("litecontrol-nsd");
        lock.setReferenceCounted(true);
        lock.acquire(); // 部分国产 ROM 需持有组播锁才能收到 mDNS 广播
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    this.multicastLock = lock;
    this.windowMs = windowMs;
    this.callback = callback;
  }

  public void start() {
    if (nsdManager == null) {
      finish();
      return;
    }
    connectListener = createDiscoveryListener(true);
    pairListener = createDiscoveryListener(false);
    try {
      nsdManager.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, connectListener);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try {
      nsdManager.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, pairListener);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    mainHandler.postDelayed(this::finish, windowMs);
  }

  public void stop() { finish(); }

  private NsdManager.DiscoveryListener createDiscoveryListener(boolean isConnect) {
    return new NsdManager.DiscoveryListener() {
      @Override public void onDiscoveryStarted(String serviceType) {}
      @Override public void onDiscoveryStopped(String serviceType) {}
      @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {}
      @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}

      @Override
      public void onServiceFound(NsdServiceInfo service) {
        if (finished) return;
        // 宽松匹配类型，避免部分 ROM 在 serviceType 后缀（.local.）上差异漏掉
        String t = service.getServiceType();
        if (t != null) {
          if (isConnect && !t.contains("_adb-tls-connect")) return;
          if (!isConnect && !t.contains("_adb-tls-pairing")) return;
        }
        try {
          nsdManager.resolveService(service, new NsdManager.ResolveListener() {
            @Override public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {}

            @Override
            public void onServiceResolved(NsdServiceInfo info) {
              if (finished) return;
              try {
                String host = null;
                InetAddress addr = info.getHost();
                if (addr instanceof Inet4Address) host = addr.getHostAddress();
                else if (addr != null) {
                  // 优先 IPv4 字面量，避免部分设备返回 link-local IPv6 导致后续 Socket 连接失败
                  String s = addr.getHostAddress();
                  if (s != null && !s.contains("%")) host = s;
                }
                int port = info.getPort();
                if (port <= 0) return;
                synchronized (AdbMdns.this) {
                  if (isConnect) {
                    if (connectPort == null) {
                      connectPort = port;
                      connectIp = host;
                    }
                  } else {
                    if (pairPort == null && host != null) {
                      pairPort = port;
                      pairIp = host;
                    }
                  }
                }
                mainHandler.post(() -> {
                  if (finished) return;
                  String ci; Integer cp; String pi; Integer pp;
                  synchronized (AdbMdns.this) {
                    ci = connectIp; cp = connectPort; pi = pairIp; pp = pairPort;
                  }
                  callback.onFound(ci, cp, pi, pp);
                });
              } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
            }
          });
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }

      @Override
      public void onServiceLost(NsdServiceInfo service) {}
    };
  }

  private void finish() {
    if (finished) return;
    finished = true;
    try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (nsdManager != null) {
      try { if (connectListener != null) nsdManager.stopServiceDiscovery(connectListener); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      try { if (pairListener != null) nsdManager.stopServiceDiscovery(pairListener); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    boolean any;
    synchronized (this) { any = connectPort != null || pairPort != null; }
    callback.onDone(any);
  }
}
