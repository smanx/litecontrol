/*
 * 独立常驻入口：由 app_process 以 shell(uid 2000) 身份运行，协助投屏会话管理物理背光与防 Doze。
 * 模式通过 stdin 按行下发（由客户端每 3 秒写一次 ping 心跳保活）：
 *   off   -> 释放唤醒锁并关一次面板背光，随后仅刷 userActivity(0) 防 Doze，绝不周期性强压面板
 *   awake -> 主动 wakeUp + 点亮物理面板 + 每秒刷 userActivity 防 ColorOS WindowManager 10s 超时覆盖，
 *            保持屏幕正常亮屏不再被自动熄掉
 * stdin 心跳超过 20 秒未收到（如主控被强杀残留孤儿）或 EOF 立即退出。
 */
package top.saymzx.easycontrol.server.helper;

import android.os.IBinder;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

import top.saymzx.easycontrol.server.wrappers.SurfaceControl;

public final class ScreenOffControlHelper {
  private static volatile boolean running = true;
  private static volatile String mode = "off";
  private static volatile int modeSeq = 0;
  private static volatile long lastStdinAt = System.currentTimeMillis();


  private Object powerService;
  private Method userActivityMethod;
  private Method userActivityMethodOld;
  private Method wakeUpMethod;

  public static void main(String[] args) {
    try {
      Class<?> vm = Class.forName("dalvik.system.VMRuntime");
      Object rt = vm.getMethod("getRuntime").invoke(null);
      vm.getMethod("setHiddenApiExemptions", String[].class).invoke(rt, (Object) new String[]{"L"});
    } catch (Throwable ignored) {}

    if (args != null && args.length >= 1 && "awake".equals(args[0])) mode = "awake";
    lastStdinAt = System.currentTimeMillis();

    final ScreenOffControlHelper self = new ScreenOffControlHelper();
    self.initReflections();

    Thread stdinThread = new Thread(() -> {
      try {
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = br.readLine()) != null) {
          lastStdinAt = System.currentTimeMillis();
          String cmd = line.trim();
          if ("off".equals(cmd) || "awake".equals(cmd)) {
            mode = cmd;
            modeSeq++;
          }
        }
      } catch (Throwable ignored) {
      } finally {
        running = false;
      }
    }, "keepoff-stdin");
    stdinThread.setDaemon(true);
    stdinThread.start();

    int lastSeq = -1;
    while (running) {
        // 心跳看门狗：20s 无任何 stdin 数据（客户端消失且 adbd 未关闭管道）则自退出，杜绝孤儿 helper 残留控屏
        if (System.currentTimeMillis() - lastStdinAt > 20000L) break;
        try {
          if (modeSeq != lastSeq) {
            lastSeq = modeSeq;
            if ("awake".equals(mode)) {
              self.wakeUpNow();
              Thread.sleep(120L);
              if (!running) break;
              self.setPanelPower(true);
            } else {
              self.setPanelPower(false);
            }
          }
          self.userActivity0();
        } catch (Throwable ignored) {
        }
        try {
          Thread.sleep(1000L);
        } catch (InterruptedException ignored) {
          break;
        }
    }
  }

  private void initReflections() {
    try {
      SurfaceControl.init();
    } catch (Throwable ignored) {}
    try {
      Method getService = Class.forName("android.os.ServiceManager").getDeclaredMethod("getService", String.class);
      IBinder binder = (IBinder) getService.invoke(null, "power");
      powerService = Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, binder);
      Class<?> ipc = Class.forName("android.os.IPowerManager");
      for (Method m : ipc.getMethods()) {
        String n = m.getName();
        if ("userActivity".equals(n)) {
          if (m.getParameterTypes().length == 4) userActivityMethod = m;
          else if (m.getParameterTypes().length == 3) userActivityMethodOld = m;
        } else if ("wakeUp".equals(n) && m.getParameterTypes().length == 4) {
          wakeUpMethod = m;
        }
      }
    } catch (Throwable ignored) {}
  }

  private void userActivity0() {
    try {
      long now = SystemClock.uptimeMillis();
      if (userActivityMethod != null) {
        // ColorOS 为 (int event, long when, int flags, int displayId)，AOSP 为 (long when, int event, int flags, int displayId)
        Class<?>[] pt = userActivityMethod.getParameterTypes();
        Object[] av = new Object[4];
        if (pt[0] == long.class) { av[0] = Long.valueOf(now); av[1] = Integer.valueOf(0); }
        else { av[0] = Integer.valueOf(0); av[1] = Long.valueOf(now); }
        av[2] = Integer.valueOf(0); av[3] = Integer.valueOf(0);
        userActivityMethod.invoke(powerService, av);
      } else if (userActivityMethodOld != null) {
        Class<?>[] pt = userActivityMethodOld.getParameterTypes();
        Object[] av = new Object[3];
        if (pt[0] == long.class) { av[0] = Long.valueOf(now); av[1] = Integer.valueOf(0); }
        else { av[0] = Integer.valueOf(0); av[1] = Long.valueOf(now); }
        av[2] = Integer.valueOf(0);
        userActivityMethodOld.invoke(powerService, av);
      }
    } catch (Throwable ignored) {}
  }

  private void wakeUpNow() {
    try {
      if (wakeUpMethod != null) {
        wakeUpMethod.invoke(powerService, SystemClock.uptimeMillis(), 1, "lc_screen_off_ctrl", "shell");
        return;
      }
    } catch (Throwable ignored) {}
    try {
      Runtime.getRuntime().exec(new String[]{"input", "keyevent", "224"}).waitFor();
    } catch (Throwable ignored) {}
  }

  private void setPanelPower(boolean on) {
    try {
      long[] ids = SurfaceControl.getPhysicalDisplayIds();
      if (ids != null && ids.length > 0) {
        for (long id : ids) {
          IBinder token = SurfaceControl.getPhysicalDisplayToken(id);
          if (token != null) SurfaceControl.setDisplayPowerMode(token, on ? 2 : 0);
        }
        return;
      }
      IBinder token = SurfaceControl.getBuiltInDisplay();
      if (token != null) SurfaceControl.setDisplayPowerMode(token, on ? 2 : 0);
    } catch (Throwable ignored) {}
  }
}
