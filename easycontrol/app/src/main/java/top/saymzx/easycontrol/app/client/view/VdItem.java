package top.saymzx.easycontrol.app.client.view;

/** 远端扩展屏（虚拟屏）条目模型。 */
final class VdItem {
  static final int OWNER_IDLE = 0;
  static final int OWNER_SELF = 1;
  static final int OWNER_OTHER_APP = 2;
  static final int OWNER_OTHER_PHONE = 3;

  int id, w, h, dpi;
  String name, state, holderPkg;
  boolean mirrored, isCur;
  String label, appsText;
  int ownerKind = OWNER_IDLE;
  String ownerDetail = "";
  String sessionUuid = null;
}
