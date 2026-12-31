package top.saymzx.easycontrol.app;

import android.app.Application;

import top.saymzx.easycontrol.app.helper.AppLog;
import top.saymzx.easycontrol.app.helper.LogManager;

public class LiteControlApp extends Application {
  @Override
  public void onCreate() {
    super.onCreate();
    LogManager.init(this);
    // 进程可能由 Service 或非主页 Activity 直接拉起，提前补齐基础上下文，保证日志 Toast/流初始化可用
    if (top.saymzx.easycontrol.app.entity.AppData.applicationContext == null) {
      top.saymzx.easycontrol.app.entity.AppData.applicationContext = getApplicationContext();
      top.saymzx.easycontrol.app.entity.AppData.uiHandler = new android.os.Handler(getMainLooper());
      top.saymzx.easycontrol.app.entity.AppData.setting = new top.saymzx.easycontrol.app.entity.Setting(
        getSharedPreferences("setting", MODE_PRIVATE));
    }
    final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
      try {
        AppLog.e("Easycontrol", "uncaught exception in " + thread.getName(), throwable);
        LogManager.flush(1500L);
      } catch (Throwable ignored) {
      }
      if (previous != null) previous.uncaughtException(thread, throwable);
    });
  }
}
