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

    Class<?> server = Class.forName("com.genymobile.scrcpy.Server");
    Method main = server.getMethod("main", String[].class);
    try {
      main.invoke(null, (Object) all.toArray(new String[0]));
    } catch (InvocationTargetException e) {
      throw e.getCause() != null ? e.getCause() : e;
    }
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
