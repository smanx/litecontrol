/*
 * 独立入口：由 app_process 以 shell(uid 2000) 身份运行，设置指定 display 的输入法显示策略。
 * 参数：args[0]=displayId，args[1]=policy（与 Android/scrcpy 常量一致：0=LOCAL 本地显示，1=FALLBACK_DISPLAY 回退主屏，2=HIDE 隐藏）；
 * 只传 args[0] 不传 args[1] 时为只读查询当前 policy（用于诊断，不修改设置）。
 * 用于主屏镜像下被控未安装无界面 ADB Keyboard 时的纯窗口隐藏兜底（不干预输入框焦点与 InputConnection）。
 */
package top.saymzx.easycontrol.server.helper;

import android.os.IBinder;

import java.lang.reflect.Method;

public final class ImePolicyHelper {
  public static void main(String[] args) {
    int displayId = 0;
    int policy = 0;
    try {
      if (args != null && args.length >= 1) displayId = Integer.parseInt(args[0]);
      if (args != null && args.length >= 2) policy = Integer.parseInt(args[1]);
    } catch (Exception ignored) {}

    try {
      if (args != null && args.length < 2) {
        Class.forName("android.view.IWindowManager"); // 预热类加载
      }
      Method getService = Class.forName("android.os.ServiceManager").getDeclaredMethod("getService", String.class);
      IBinder binder = (IBinder) getService.invoke(null, "window");
      Method asInterface = Class.forName("android.view.IWindowManager$Stub").getMethod("asInterface", IBinder.class);
      Object wm = asInterface.invoke(null, binder);
      int sdk = android.os.Build.VERSION.SDK_INT;
      if (sdk >= 31) {
        if (args == null || args.length < 2) {
          int cur = (Integer) Class.forName("android.view.IWindowManager").getMethod("getDisplayImePolicy", int.class).invoke(wm, displayId);
          System.out.println("IME_POLICY_GET display=" + displayId + " policy=" + cur);
          return;
        }
        Class.forName("android.view.IWindowManager").getMethod("setDisplayImePolicy", int.class, int.class).invoke(wm, displayId, policy);
      } else {
        Class.forName("android.view.IWindowManager").getMethod("setShouldShowIme", int.class, boolean.class).invoke(wm, displayId, policy != 2);
      }
      System.out.println("IME_POLICY_OK display=" + displayId + " policy=" + policy);
    } catch (Throwable t) {
      System.out.println("IME_POLICY_ERR " + t.getClass().getSimpleName() + ": " + t.getMessage());
    }
  }
}
