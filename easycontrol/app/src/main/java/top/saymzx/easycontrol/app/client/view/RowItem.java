package top.saymzx.easycontrol.app.client.view;

import top.saymzx.easycontrol.app.helper.LauncherBridge;

/** 桌面网格展示项：分组标题（code: 1=收藏 2=最近运行 3=全部应用）或应用项。 */
final class RowItem {
  final int headerCode; // 0 表示应用
  final LauncherBridge.AppItem app;

  RowItem(int headerCode, LauncherBridge.AppItem app) {
    this.headerCode = headerCode;
    this.app = app;
  }

  static RowItem header(int code) { return new RowItem(code, null); }
  static RowItem ofApp(LauncherBridge.AppItem a) { return new RowItem(0, a); }
  boolean isHeader() { return headerCode != 0; }
}
