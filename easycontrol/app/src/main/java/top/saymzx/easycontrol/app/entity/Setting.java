package top.saymzx.easycontrol.app.entity;

import android.content.SharedPreferences;

import top.saymzx.easycontrol.app.helper.PerfHudItems;

import java.util.UUID;

public final class Setting {
  private final SharedPreferences sharedPreferences;
  // HUD 开关在解码线程每帧读取，缓存为字段避免每帧访问 SharedPreferences 的锁和 Map
  private volatile boolean perfHudEnabled;
  // 音画同步开关：开启后视频按音频播放时钟对齐（迟到帧丢弃、提前帧按时刻调度渲染），解码线程每帧读取故缓存 volatile
  private volatile boolean avSyncEnabled;
  // HUD 明细项与标题开关每秒被 updatePerfText/采集线程读取，同样缓存避免频繁读 SharedPreferences
  private volatile String perfHudItems;
  private volatile boolean perfHudShowTitle;

  public String getLocale() {
    return sharedPreferences.getString("locale", "");
  }

  public void setLocale(String value) {
    sharedPreferences.edit().putString("locale", value).apply();
  }

  public boolean getAutoRotate() {
    return sharedPreferences.getBoolean("autoRotate", true);
  }

  public void setAutoRotate(boolean value) {
    sharedPreferences.edit().putBoolean("autoRotate", value).apply();
  }

  // ===== 本机屏幕常亮策略：三种投屏视图各自配置（0=全屏 1=悬浮小窗 2=悬浮按钮）=====
  // 是否常亮：true=一直亮；false=无操作超过超时时间后允许系统锁屏
  public boolean getScreenOn(int mode) {
    // 全屏投屏（mode=0）默认一直亮屏，避免默认 300s WakeLock 到期触发息屏锁屏进而把全屏自动挂起成小窗；
    // 用户在全局设置里手动关闭该开关后仍按超时秒数自动锁屏。小窗/Mini 默认不变。
    return sharedPreferences.getBoolean("screenOn_" + mode, mode == 0);
  }

  public void setScreenOn(int mode, boolean value) {
    sharedPreferences.edit().putBoolean("screenOn_" + mode, value).apply();
  }

  // 无操作超时时间（秒）：到时后允许锁屏，默认 300 秒
  public int getScreenOnTimeout(int mode) {
    return sharedPreferences.getInt("screenOnTimeout_" + mode, 300);
  }

  public void setScreenOnTimeout(int mode, int value) {
    sharedPreferences.edit().putInt("screenOnTimeout_" + mode, value).apply();
  }

  // ===== 性能信息 HUD：开关、横竖样式、拖动位置 =====
  public boolean getPerfHudEnabled() {
    return perfHudEnabled;
  }

  public void setPerfHudEnabled(boolean value) {
    perfHudEnabled = value;
    sharedPreferences.edit().putBoolean("perfHudEnabled", value).apply();
  }

  public boolean getPerfHudVertical() {
    return sharedPreferences.getBoolean("perfHudVertical", true);
  }

  // HUD 是否显示标题（如 "FPS:"、"解码 "），默认显示
  public boolean getPerfHudShowTitle() {
    return perfHudShowTitle;
  }

  public void setPerfHudShowTitle(boolean value) {
    perfHudShowTitle = value;
    sharedPreferences.edit().putBoolean("perfHudShowTitle", value).apply();
  }

  // HUD 显示的信息项（逗号分隔 id），默认全部显示
  public String getPerfHudItems() {
    return perfHudItems;
  }

  public void setPerfHudItems(String value) {
    perfHudItems = value == null ? "" : value;
    sharedPreferences.edit().putString("perfHudItems", perfHudItems).apply();
  }

  public void setPerfHudVertical(boolean value) {
    sharedPreferences.edit().putBoolean("perfHudVertical", value).apply();
  }

  public int getPerfHudX() {
    return sharedPreferences.getInt("perfHudX", 0);
  }

  public void setPerfHudX(int value) {
    sharedPreferences.edit().putInt("perfHudX", value).apply();
  }

  public int getPerfHudY() {
    return sharedPreferences.getInt("perfHudY", 0);
  }

  public void setPerfHudY(int value) {
    sharedPreferences.edit().putInt("perfHudY", value).apply();
  }

  // 横条样式的位置（与竖列分开保存）
  public int getPerfHudHorizontalX() {
    return sharedPreferences.getInt("perfHudHorizontalX", 0);
  }

  public void setPerfHudHorizontalX(int value) {
    sharedPreferences.edit().putInt("perfHudHorizontalX", value).apply();
  }

  public int getPerfHudHorizontalY() {
    return sharedPreferences.getInt("perfHudHorizontalY", 0);
  }

  public void setPerfHudHorizontalY(int value) {
    sharedPreferences.edit().putInt("perfHudHorizontalY", value).apply();
  }

  public String getLocalUUID() {
    if (!sharedPreferences.contains("UUID")) {
      sharedPreferences.edit().putString("UUID", UUID.randomUUID().toString()).apply();
    }
    return sharedPreferences.getString("UUID", "");
  }

  public Setting(SharedPreferences sharedPreferences) {
    this.sharedPreferences = sharedPreferences;
    this.perfHudEnabled = sharedPreferences.getBoolean("perfHudEnabled", false);
    this.avSyncEnabled = sharedPreferences.getBoolean("avSyncEnabled", true);
    this.perfHudItems = sharedPreferences.getString("perfHudItems", PerfHudItems.DEFAULT);
    this.perfHudShowTitle = sharedPreferences.getBoolean("perfHudShowTitle", true);
  }

  // ===== App 外观与主题（仅作用于轻控主控界面，不影响被控投屏画面）=====
  // themeMode: "auto"（跟随系统，默认）/ "light"（浅色 Soft UI）/ "dark"（深色）
  public String getThemeMode() {
    String m = sharedPreferences.getString("themeMode", "auto");
    return ("light".equals(m) || "dark".equals(m)) ? m : "auto";
  }

  public void setThemeMode(String mode) {
    if (!"light".equals(mode) && !"dark".equals(mode)) mode = "auto";
    sharedPreferences.edit().putString("themeMode", mode).apply();
  }

  public boolean getOledBlack() {
    return sharedPreferences.getBoolean("oledBlack", false);
  }

  public void setOledBlack(boolean value) {
    sharedPreferences.edit().putBoolean("oledBlack", value).apply();
  }

  public boolean getThemeAnim() {
    return sharedPreferences.getBoolean("themeAnim", true);
  }

  public void setThemeAnim(boolean value) {
    sharedPreferences.edit().putBoolean("themeAnim", value).apply();
  }

  public boolean getAvSyncEnabled() {
    return avSyncEnabled;
  }

  public void setAvSyncEnabled(boolean value) {
    avSyncEnabled = value;
    sharedPreferences.edit().putBoolean("avSyncEnabled", value).apply();
  }

  public int getLogMaxSizeMb() {
    return top.saymzx.easycontrol.app.helper.LogManager.clampSizeMb(
      sharedPreferences.getInt("logMaxSizeMb", top.saymzx.easycontrol.app.helper.LogManager.DEFAULT_SIZE_MB));
  }

  public void setLogMaxSizeMb(int value) {
    int mb = top.saymzx.easycontrol.app.helper.LogManager.clampSizeMb(value);
    sharedPreferences.edit().putInt("logMaxSizeMb", mb).apply();
    top.saymzx.easycontrol.app.helper.LogManager.setMaxSizeMb(mb);
  }
}
