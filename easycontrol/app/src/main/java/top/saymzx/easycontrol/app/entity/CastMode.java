package top.saymzx.easycontrol.app.entity;

/** 投屏方式：镜像 / 空扩展屏（虚拟屏无应用）/ 单应用（虚拟屏+指定应用）/ 远端启动器（单块扩展屏内切换多应用）。 */
public final class CastMode {
  public static final int MIRROR = 0;
  public static final int EXTEND = 1;
  public static final int APP = 2;
  public static final int LAUNCHER = 3;

  private CastMode() {}
}
