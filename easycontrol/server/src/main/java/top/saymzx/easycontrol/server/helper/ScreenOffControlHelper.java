/*
 * 独立常驻入口：由 app_process 以 shell(uid 2000) 身份运行，实现「物理熄屏但保持可控」。
 * 背景：部分 ROM（如 ColorOS）把 WindowManager 空闲息屏超时覆盖为 10s，物理背光关掉后系统很快进入 Dozing，
 * 一旦进入 Dozing，InputDispatcher 会丢弃注入的触控/按键。服务端 keep_active 在虚拟屏模式下调用的是
 * userActivity(虚拟屏 displayId)，无法刷新主屏(display 0)的用户活动计时。
 * 本 helper 周期性对 display 0 调用 IPowerManager.userActivity(0) 维持系统 Awake，同时用
 * SurfaceControl.setDisplayPowerMode(..., OFF) 保持物理面板电源关闭（powerMode=Off），触控注入照常生效。
 *
 * 模式通过 stdin 按行下发：
 *   off   -> 保持面板 Off + 系统 Awake（非交互态时用 IPowerManager.wakeUp 唤醒后延时关面板恢复，不保持亮屏）
 *   awake -> 只刷 userActivity(0) 防 Doze，不干预面板亮灭（用户主动开背光/亮屏时切换到此模式）
 * stdin 关闭（EOF）立即退出；由客户端持有专属 shell 流保证断开投屏即回收进程。
 */
package top.saymzx.easycontrol.server.helper;

import android.os.Build;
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

  private Object powerService;
  private Method userActivityMethod;
  private Method userActivityMethodOld;
  private Method isInteractiveMethod;
  private Method isDisplayInteractiveMethod;
  private Method wakeUpMethod;

  public static void main(String[] args) {
    try {
      Class<?> vm = Class.forName("dalvik.system.VMRuntime");
      Object rt = vm.getMethod("getRuntime").invoke(null);
      vm.getMethod("setHiddenApiExemptions", String[].class).invoke(rt, (Object) new String[]{"L"});
    } catch (Throwable ignored) {}

    if (args != null && args.length >= 1 && "awake".equals(args[0])) mode = "awake";

    final ScreenOffControlHelper self = new ScreenOffControlHelper();
    self.initReflections();

    Thread stdinThread = new Thread(() -> {
      try {
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = br.readLine()) != null) {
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

    // 启动先立即执行一次面板关闭/用户活动刷新
    try {
      if ("off".equals(mode)) self.setPanelPower(false);
      self.userActivity0();
    } catch (Throwable ignored) {}

    while (running) {
      try {
        if ("off".equals(mode)) {
          if (!self.isInteractive()) {
            // 非交互态（如刚连接时本来就 Dozing，或外部按了电源键）：先 wakeUp 让 PowerManager 恢复 Awake，
            // 等待 DisplayPowerController 异步完成点亮（实测约 350ms 内完成）后立刻把物理面板电源关掉，
            // 最终稳定在「mWakefulness=Awake + powerMode=Off」的息屏可控状态，而不是保持亮屏。
            self.wakeUpNow();
            Thread.sleep(380L);
            if (!running) break;
            self.setPanelPower(false);
            self.userActivity0();
          } else {
            self.userActivity0();
            // 每 tick 幂等设置物理面板 Off（SurfaceFlinger 已是 Off 时不会重复切换画面）
            self.setPanelPower(false);
          }
        } else {
          // awake 模式：只防 Doze，不碰面板
          self.userActivity0();
        }
      } catch (Throwable ignored) {
      }
      try {
        Thread.sleep(1200L);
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
      Object pm = Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, binder);
      powerService = pm;
      Class<?> ipc = Class.forName("android.os.IPowerManager");
      for (Method m : ipc.getMethods()) {
        String n = m.getName();
        if ("userActivity".equals(n)) {
          if (m.getParameterTypes().length == 4) userActivityMethod = m;
          else if (m.getParameterTypes().length == 3) userActivityMethodOld = m;
        } else if ("isDisplayInteractive".equals(n) && m.getParameterTypes().length == 1) {
          isDisplayInteractiveMethod = m;
        } else if ("isInteractive".equals(n) && m.getParameterTypes().length == 0) {
          isInteractiveMethod = m;
        } else if ("wakeUp".equals(n) && m.getParameterTypes().length == 4) {
          wakeUpMethod = m;
        }
      }
    } catch (Throwable ignored) {}
  }

  private boolean isInteractive() {
    try {
      if (Build.VERSION.SDK_INT >= 34 && isDisplayInteractiveMethod != null)
        return (Boolean) isDisplayInteractiveMethod.invoke(powerService, 0);
      if (isInteractiveMethod != null) return (Boolean) isInteractiveMethod.invoke(powerService);
      if (isDisplayInteractiveMethod != null) return (Boolean) isDisplayInteractiveMethod.invoke(powerService, 0);
    } catch (Throwable ignored) {}
    return true;
  }

  private void userActivity0() {
    try {
      long now = SystemClock.uptimeMillis();
      if (userActivityMethod != null) userActivityMethod.invoke(powerService, 0, now, 0, 0);
      else if (userActivityMethodOld != null) userActivityMethodOld.invoke(powerService, now, 0, 0);
    } catch (Throwable ignored) {}
  }

  private void wakeUpNow() {
    try {
      if (wakeUpMethod != null) {
        wakeUpMethod.invoke(powerService, SystemClock.uptimeMillis(), 1, "lc_screen_off_ctrl", "shell");
        return;
      }
    } catch (Throwable ignored) {}
    // 兜底：极少数无 wakeUp(long,int,String,String) 的旧 ROM 用 input 命令唤醒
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
