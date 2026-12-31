package top.saymzx.easycontrol.app.ui;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.helper.PublicTools;

/** 局域网无线 ADB 扫描：线程安全队列收集结果并回主线程。 */
public final class LanScanner {
  public static final class Host {
    public final String ip;
    public final boolean self;
    Host(String ip, boolean self) { this.ip = ip; this.self = self; }
  }

  public interface Callback { void onResult(List<Host> hosts); }

  private LanScanner() {}

  public static void scan(Callback callback) {
    new Thread(() -> {
      List<Host> result = new ArrayList<>();
      try {
        ConcurrentLinkedQueue<Host> found = new ConcurrentLinkedQueue<>();
        Set<String> seen = Collections.synchronizedSet(new HashSet<>());
        ArrayList<String> ipv4List = PublicTools.getLocalIp().first;
        ExecutorService pool = Executors.newFixedThreadPool(32);
        if (ipv4List != null) {
          for (String localIp : ipv4List) {
            Matcher m = Pattern.compile("(\\d+\\.\\d+\\.\\d+)\\.\\d+").matcher(localIp);
            if (!m.find()) continue;
            final String subnet = m.group(1);
            final String selfIp = localIp;
            for (int i = 1; i <= 254; i++) {
              final String host = subnet + "." + i;
              pool.execute(() -> {
                try (Socket socket = new Socket()) {
                  socket.connect(new InetSocketAddress(host, 5555), 600);
                  if (seen.add(host)) found.offer(new Host(host, host.equals(selfIp)));
                } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
              });
            }
          }
        }
        pool.shutdown();
        try { pool.awaitTermination(6, TimeUnit.SECONDS); }
        catch (InterruptedException ignored) { pool.shutdownNow(); }
        result.addAll(found);
        Collections.sort(result, (a, b) -> Integer.compare(lastOctet(a.ip), lastOctet(b.ip)));
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      AppData.uiHandler.post(() -> callback.onResult(result));
    }, "lan-adb-scan").start();
  }

  private static int lastOctet(String ip) {
    int idx = ip.lastIndexOf('.');
    try { return Integer.parseInt(ip.substring(idx + 1)); } catch (Exception e) { return 0; }
  }
}
