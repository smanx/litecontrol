package top.saymzx.easycontrol.server;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import top.saymzx.easycontrol.server.helper.OplusGestureRegionHelper;
import top.saymzx.easycontrol.server.helper.StreamMetaHelper;

/**
 * scrcpy-server 启动器。
 *
 * 部分三星机型（如 SM-G9860）的 ACodec 会把 /proc/&lt;pid&gt;/cmdline 复制到约 256 字节的栈缓冲区，
 * 当 app_process 命令行过长时触发 -fstack-protector 崩溃（stack corruption detected / SIGABRT）。
 * 这里把完整参数写入设备端临时文件，app_process 的 argv 只保留启动器类名、参数文件路径和极短的
 * 识别参数（如 display_id=N），确保 cmdline 始终远小于 255 字节。
 */
public final class ScrcpyLauncher {
  public static void main(String[] args) throws Throwable {
    if (args.length < 1) throw new IllegalArgumentException("missing scrcpy options file");
    File optFile = new File(args[0]);
    String raw = readUtf8(optFile);
    // 读取后立即删除，避免在设备端残留会话参数
    //noinspection ResultOfMethodCallIgnored
    optFile.delete();

    List<String> all = new ArrayList<>();
    String trimmed = raw.trim();
    if (!trimmed.isEmpty()) all.addAll(Arrays.asList(trimmed.split("\\s+")));
    // 命令行附加参数（例如供虚拟屏管理界面识别的 display_id=N）
    for (int i = 1; i < args.length; i++) {
      if (args[i] != null && !args[i].isEmpty()) all.add(args[i]);
    }
    // 控制端附带的发起方元数据 token（不能传给 scrcpy Server.main）
    String metaToken = null;
    for (int i = 0; i < all.size(); ) {
      String a = all.get(i);
      if (a != null && a.startsWith("lcmeta=")) {
        metaToken = a.substring("lcmeta=".length()).trim();
        all.remove(i);
      } else {
        i++;
      }
    }

    Class<?> server = Class.forName("com.genymobile.scrcpy.Server");
    Method main = server.getMethod("main", String[].class);
    // 仅镜像/控制非主屏（驻留虚拟屏 display_id>0 或 scrcpy 自建 new_display）时才处理 ColorOS 虚拟屏边缘拦截；
    // 主屏镜像沿用系统原本的 gesture 无效区域，不做任何改动。
    boolean virtualDisplaySession = false;
    int residentDisplayId = -1;
    for (String a : all) {
      if (a == null) continue;
      if (a.startsWith("display_id=")) {
        try {
          int v = Integer.parseInt(a.substring("display_id=".length()).trim());
          if (v > 0) {
            virtualDisplaySession = true;
            residentDisplayId = v;
          }
        } catch (Throwable ignored) {}
      } else if (a.startsWith("new_display")) {
        virtualDisplaySession = true;
      }
    }
    // 记录本次流发起方（本机/其他手机/其他 APP），供扩展屏管理区分占用来源
    File streamRecord = null;
    if (metaToken != null && residentDisplayId > 0) {
      streamRecord = StreamMetaHelper.register(metaToken, residentDisplayId);
      if (streamRecord != null) {
        final File recRef = streamRecord;
        try {
          Runtime.getRuntime().addShutdownHook(new Thread(() -> StreamMetaHelper.unregister(recRef), "lc-stream-meta-cleanup"));
        } catch (Throwable ignored) {}
      }
    }
    boolean useOplusFix = virtualDisplaySession && OplusGestureRegionHelper.isSupported();
    final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
    Thread watchdog = null;
    if (useOplusFix) {
      OplusGestureRegionHelper.acquireForCurrentProcess();
      // scrcpy Server.main 结束时会调用 System.exit，finally 不会执行；必须靠 shutdown hook 及时恢复 gesture 区域
      try {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
          running.set(false);
          try { OplusGestureRegionHelper.releaseForCurrentProcess(); } catch (Throwable ignored) {}
        }, "oplus-gesture-region-release"));
      } catch (Throwable ignored) {}
      watchdog = new Thread(() -> {
        while (running.get()) {
          try {
            Thread.sleep(3000L);
          } catch (InterruptedException e) {
            break;
          }
          if (!running.get()) break;
          try {
            OplusGestureRegionHelper.ensureClearedForCurrentProcess();
          } catch (Throwable ignored) {}
        }
      }, "oplus-gesture-region");
      watchdog.setDaemon(true);
      watchdog.start();
    }
    Throwable thrown = null;
    try {
      main.invoke(null, (Object) all.toArray(new String[0]));
    } catch (InvocationTargetException e) {
      thrown = e.getCause() != null ? e.getCause() : e;
    } finally {
      running.set(false);
      if (watchdog != null) {
        watchdog.interrupt();
        try { watchdog.join(500L); } catch (InterruptedException ignored) {}
      }
      if (useOplusFix) {
        try { OplusGestureRegionHelper.releaseForCurrentProcess(); } catch (Throwable ignored) {}
      }
      if (streamRecord != null) {
        try { StreamMetaHelper.unregister(streamRecord); } catch (Throwable ignored) {}
      }
    }
    if (thrown != null) throw thrown;
  }

  private static String readUtf8(File f) throws Exception {
    try (FileInputStream in = new FileInputStream(f);
         ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
      byte[] buf = new byte[1024];
      int n;
      while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
      return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
  }
}
