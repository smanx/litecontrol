package top.saymzx.easycontrol.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import top.saymzx.easycontrol.app.R;

/**
 * 悬浮导航胶囊「吸附到边缘」恢复手柄的统一视觉样式。
 * 供 FullActivity（全屏镜像）、RemoteLauncherActivity（全屏桌面）、SmallView（小窗镜像/小窗桌面）共用，
 * 保证尺寸、内边距、图标、圆角、玻璃材质背景、描边与箭头颜色完全一致：
 * - 箭头颜色恒等于悬浮导航栏各按钮的图标颜色 UiTheme.text(ctx)，随深浅主题同步变化；
 * - 背景使用与胶囊同系列的 FrostedGlassDrawable（深玻/浅玻 + 高光描边），不再出现浅色底配白箭头看不清的问题。
 */
public final class NavEdgeHandleStyle {
  public static final int WIDTH_DP = 16;
  public static final int HEIGHT_DP = 41;
  private static final float CORNER_DP = 8f;
  private static final float PAD_H_DP = 2f;
  private static final float PAD_V_DP = 3f;

  private NavEdgeHandleStyle() {}

  /** 完整应用手柄样式（初始化与每次吸附显示手柄前调用）。 */
  public static void apply(Context ctx, ImageView handle) {
    if (handle == null || ctx == null) return;
    handle.setImageResource(R.drawable.ui_ic_chevron_right);
    handle.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    handle.setPadding(
      UiTheme.dp(ctx, PAD_H_DP), UiTheme.dp(ctx, PAD_V_DP),
      UiTheme.dp(ctx, PAD_H_DP), UiTheme.dp(ctx, PAD_V_DP));
    applyTheme(ctx, handle);
  }

  /** 仅刷新主题相关项（背景深浅与箭头 tint），不覆盖位置 LayoutParams。 */
  public static void applyTheme(Context ctx, ImageView handle) {
    if (handle == null || ctx == null) return;
    boolean dark = UiTheme.isAppNight(ctx);
    FrostedGlassDrawable glass;
    Drawable bg = handle.getBackground();
    if (bg instanceof FrostedGlassDrawable) {
      glass = (FrostedGlassDrawable) bg;
    } else {
      glass = new FrostedGlassDrawable(ctx, UiTheme.dp(ctx, CORNER_DP));
      handle.setBackground(glass);
    }
    glass.setDark(dark);
    glass.setOpaqueFill(true); // 不透明主题玻璃底色，避免半透明叠在镜像黑边/小窗浅色壁纸上变成不同颜色
    glass.setCornerRadius(UiTheme.dp(ctx, CORNER_DP));
    glass.setGlassAlpha(0.72f); // 描边高光与胶囊激活态同一基准（mul=1.0）
    handle.setImageTintList(ColorStateList.valueOf(UiTheme.text(ctx)));
  }
}
