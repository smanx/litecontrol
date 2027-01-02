/*
 * 独立常驻入口：由 app_process 以 shell(uid 2000) 身份运行，协助投屏会话管理物理背光与防 Doze。
 * 模式通过 stdin 按行下发（由客户端每 3 秒写一次 ping 心跳保活）：
 *   off   -> 关一次物理面板 powerMode（SurfaceFlinger，保持 layerStack 与投屏画面不断流），随后刷 userActivity 防 Doze
 *   awake -> 点亮物理面板：原生休眠先 wakeUp；EMUI 熄背光态走原生 goToSleep/wakeUp 循环触发 DPC 重拉背光；其余直接开 SF powerMode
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
  private static volatile Thread mainThread;
  private static volatile boolean panelOffApplied = false;

  private Object powerService;
  private Method userActivityMethod;
  private Method userActivityMethodOld;
  private Method wakeUpMethod;
  private Method wakeUpMethodOld;
  private Method isInteractiveMethod;
  private Method goToSleepMethod;
  private static Boolean emuiRom;

  public static void main(String[] args) {
    try {
      Class<?> vm = Class.forName("dalvik.system.VMRuntime");
      Object rt = vm.getMethod("getRuntime").invoke(null);
      vm.getMethod("setHiddenApiExemptions", String[].class).invoke(rt, (Object) new String[]{"L"});
    } catch (Throwable ignored) {}

    final ScreenOffControlHelper self = new ScreenOffControlHelper();
    self.initReflections();

    if (args != null && args.length >= 1 && "awake".equals(args[0])) mode = args[0];
    lastStdinAt = System.currentTimeMillis();
    mainThread = Thread.currentThread();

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
            Thread mt = mainThread;
            if (mt != null) mt.interrupt(); // 立即唤醒主循环，免去最长 1s 轮询延迟
          }
        }
      } catch (Throwable ignored) {
      } finally {
        running = false;
        Thread mt = mainThread;
        if (mt != null) mt.interrupt();
      }
    }, "keepoff-stdin");
    stdinThread.setDaemon(true);
    stdinThread.start();

    int lastSeq = -1;
    while (running) {
      Thread.interrupted(); // 清掉上一轮 stdin 唤醒遗留的中断标志，避免后续 sleep 立刻抛异常
      // 心跳看门狗：20s 无任何 stdin 数据（客户端消失且 adbd 未关闭管道）则自退出，杜绝孤儿 helper 残留控屏
      if (System.currentTimeMillis() - lastStdinAt > 20000L) break;
      try {
        if (modeSeq != lastSeq) {
          lastSeq = modeSeq;
          if ("awake".equals(mode)) {
            self.turnPanelOnNow();
            if (!running) break;
          } else {
            self.setPanelPower(false);
            panelOffApplied = true;
          }
        }
        // 关键：目标可能连接前已自然休眠（Dozing/Asleep）。PowerManager.userActivity 在 Dozing 下不会唤醒设备，
        // 而 ColorOS 在非交互态会丢弃注入到虚拟屏的所有触摸事件（页面看起来正常但完全点不动）。
        // 因此 off 模式下若发现设备非交互，先正规 wakeUp 进入 Awake（保持输入可用），再关掉物理面板背光，
        // 实现“屏不亮但触控可用”；后续每轮仍刷 userActivity 并持续压住物理面板 powerMode=Off，
        // 避免刚唤醒后 DisplayPowerController 的亮屏过渡把面板重新点亮。
        if ("off".equals(mode)) {
          if (!self.isInteractiveNow()) {
            self.wakeUpNow();
            long waitStart = System.currentTimeMillis();
            while (!self.isInteractiveNow() && System.currentTimeMillis() - waitStart < 800L) {
              try { Thread.sleep(60L); } catch (InterruptedException ignored) { break; }
            }
            try { Thread.sleep(300L); } catch (InterruptedException ignored) {}
          }
          self.setPanelPower(false);
          panelOffApplied = true;
        }
        self.userActivity0();
      } catch (Throwable ignored) {
      }
      try {
        Thread.sleep(1000L);
      } catch (InterruptedException interrupted) {
        if (!running) break;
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
        } else if ("wakeUp".equals(n)) {
          // Android 10+ 为 4 参数 (long,int,String,String)，Android 8/9 为 3 参数 (long,String,String)
          if (m.getParameterTypes().length == 4) wakeUpMethod = m;
          else if (m.getParameterTypes().length == 3 && m.getParameterTypes()[0] == long.class) wakeUpMethodOld = m;
        } else if ("isInteractive".equals(n) && m.getParameterTypes().length == 0) {
          isInteractiveMethod = m;
        } else if ("goToSleep".equals(n) && m.getParameterTypes().length >= 3 && m.getParameterTypes()[0] == long.class) {
          goToSleepMethod = m;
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

  private boolean isInteractiveNow() {
    try {
      if (isInteractiveMethod != null) return Boolean.TRUE.equals(isInteractiveMethod.invoke(powerService));
    } catch (Throwable ignored) {}
    return false;
  }

  private void turnPanelOnNow() {
    try {
      boolean interactive = isInteractiveNow();
      userActivity0();
      if (!interactive) {
        // 已处于原生休眠（mWakefulness=Asleep）：wakeUp 本身会完整恢复系统背光
        wakeUpNow();
        try { Thread.sleep(200L); } catch (InterruptedException ignored) {}
        setPanelPower(true);
      } else if (panelOffApplied && isEmuiRom()) {
        // EMUI 熄背光只关了 SF 面板，DPC 的 ScreenState 仍停在 ON；单纯恢复 powerMode 不会重启背光电流。
        // 走一次原生 goToSleep -> wakeUp 让 DisplayPowerController 完整执行 ScreenState 1->0->1 与背光动画拉起。
        goToSleepNow();
        try { Thread.sleep(550L); } catch (InterruptedException ignored) {}
        wakeUpNow();
        try { Thread.sleep(250L); } catch (InterruptedException ignored) {}
        setPanelPower(true);
      } else {
        setPanelPower(true);
      }
      panelOffApplied = false;
      userActivity0();
    } catch (Throwable ignored) {}
  }

  private static boolean isEmuiRom() {
    if (emuiRom != null) return emuiRom;
    boolean isEmui = false;
    try {
      String v = (String) Class.forName("android.os.SystemProperties")
        .getMethod("get", String.class, String.class).invoke(null, "ro.build.version.emui", "");
      isEmui = v != null && !v.trim().isEmpty();
    } catch (Throwable ignored) {}
    emuiRom = isEmui;
    return isEmui;
  }

  private void goToSleepNow() {
    try {
      if (goToSleepMethod != null) {
        Class<?>[] pt = goToSleepMethod.getParameterTypes();
        Object[] av = new Object[pt.length];
        av[0] = SystemClock.uptimeMillis();
        for (int i = 1; i < pt.length; i++) av[i] = Integer.valueOf(i == 1 ? 4 : 0); // reason=4，其余 flags=0
        goToSleepMethod.invoke(powerService, av);
        return;
      }
    } catch (Throwable ignored) {}
    try {
      Runtime.getRuntime().exec(new String[]{"input", "keyevent", "26"}).waitFor();
    } catch (Throwable ignored) {}
  }

  private void wakeUpNow() {
    try {
      long now = SystemClock.uptimeMillis();
      if (wakeUpMethod != null) {
        wakeUpMethod.invoke(powerService, now, 1, "lc_screen_off_ctrl", "shell");
        return;
      }
      if (wakeUpMethodOld != null) {
        wakeUpMethodOld.invoke(powerService, now, "lc_screen_off_ctrl", "shell");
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
