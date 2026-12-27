package top.saymzx.easycontrol.app.ui;

import android.content.Context;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.entity.MyInterface;

/** 底部抽屉单选器：替代原生 Spinner。 */
public final class ChoicePicker {
  private ChoicePicker() {}

  public static void show(Context context, boolean overlayWindow, CharSequence title,
                          String[] options, int selectedIndex, MyInterface.MyFunctionInt listener) {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(context, overlayWindow).setTitle(title);
    LinearLayoutGroup group = new LinearLayoutGroup(context, options, selectedIndex, sheet, listener);
    sheet.setScrollContent(group.view, 480f);
    sheet.show();
  }

  /** 包装单选列表视图与选项点击逻辑。 */
  private static final class LinearLayoutGroup {
    final UiCardGroup view;
    LinearLayoutGroup(Context context, String[] options, int selectedIndex,
                      UiBottomSheetDialog sheet, MyInterface.MyFunctionInt listener) {
      view = new UiCardGroup(context);
      for (int i = 0; i < options.length; i++) {
        final int index = i;
        UiMenuRows.addChoice(view, options[i], null, i == selectedIndex, () -> {
          if (listener != null) listener.run(index);
          sheet.dismiss();
        });
      }
    }
  }
}
