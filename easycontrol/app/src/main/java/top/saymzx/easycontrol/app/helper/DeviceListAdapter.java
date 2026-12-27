package top.saymzx.easycontrol.app.helper;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Rect;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.UUID;

import top.saymzx.easycontrol.app.DeviceDetailActivity;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.client.view.CastActivity;
import top.saymzx.easycontrol.app.client.view.QuickSwitchAppDialog;
import top.saymzx.easycontrol.app.databinding.ItemDevicesItemBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.CastMode;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiMenuRows;
import top.saymzx.easycontrol.app.ui.UiProgressDialog;
import top.saymzx.easycontrol.app.ui.UiTheme;

/** 新版首页设备卡片适配器：快捷直投按钮 + 单击进入控制台 + 底部抽屉操作菜单 + 排序模式。 */
public class DeviceListAdapter extends RecyclerView.Adapter<DeviceListAdapter.ViewHolder> {

  public static final int REQUEST_PUSH_FILE = 4101;

  private final Activity activity;
  private Device sendFileDevice;
  private UiProgressDialog pushProgress;
  private ItemTouchHelper itemTouchHelper;
  private boolean sortMode = false;
  private MyInterface.MyFunction onDataChangedListener;

  public static class ViewHolder extends RecyclerView.ViewHolder {
    final ItemDevicesItemBinding binding;
    ViewHolder(ItemDevicesItemBinding binding) {
      super(binding.getRoot());
      this.binding = binding;
    }
  }

  public DeviceListAdapter(Activity activity) {
    this.activity = activity;
    queryDevices();
  }

  public void setOnDataChangedListener(MyInterface.MyFunction listener) {
    this.onDataChangedListener = listener;
  }

  public void setSortMode(boolean sortMode) {
    this.sortMode = sortMode;
    notifyDataSetChanged();
  }

  public boolean isSortMode() { return sortMode; }

  @NonNull
  @Override
  public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
    ItemDevicesItemBinding binding = ItemDevicesItemBinding.inflate(LayoutInflater.from(activity), parent, false);
    return new ViewHolder(binding);
  }

  @Override
  public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
    Device device = AdbTools.devicesList.get(position);
    bindDevice(device, holder.binding, holder);
  }

  private void bindDevice(Device device, ItemDevicesItemBinding b, ViewHolder holder) {
    android.content.Context ctx = activity;
    boolean network = device.isNetworkDevice();
    boolean casting = Client.isCasting(device.uuid);

    // 固定语义色图标（不再随机换色）
    if (network) {
      b.deviceIconBackground.setBackground(UiTheme.round(UiTheme.primarySoft(ctx), UiTheme.dp(ctx, 12f)));
      b.deviceIcon.setImageResource(R.drawable.ui_ic_wifi);
      b.deviceIcon.setColorFilter(UiTheme.primary(ctx));
      b.deviceSubtitle.setText(ctx.getString(R.string.main_device_type_network) + " · " + device.address + ":" + device.adbPort);
    } else {
      b.deviceIconBackground.setBackground(UiTheme.round(UiTheme.surfaceSubtle(ctx), UiTheme.dp(ctx, 12f)));
      b.deviceIcon.setImageResource(R.drawable.ui_ic_link);
      b.deviceIcon.setColorFilter(UiTheme.textSecondary(ctx));
      b.deviceSubtitle.setText(ctx.getString(R.string.main_device_type_link) + " · " + device.address);
    }

    b.deviceName.setText(device.name);
    b.castingBadge.setVisibility(casting ? View.VISIBLE : View.GONE);
    b.castingBadge.setBackground(UiTheme.round(UiTheme.primarySoft(ctx), UiTheme.dp(ctx, 8f)));
    b.castingBadge.setTextColor(UiTheme.primary(ctx));

    int borderColor = casting ? UiTheme.primary(ctx) : UiTheme.divider(ctx);
    int borderWidth = UiTheme.strokePx(ctx, casting ? 1.4f : 1f);
    b.getRoot().setBackground(UiTheme.cardRipple(ctx, borderColor, borderWidth));

    b.getRoot().setOnClickListener(v -> {
      if (sortMode) return;
      Intent intent = new Intent(activity, CastActivity.class);
      intent.putExtra("uuid", device.uuid);
      activity.startActivity(intent);
    });
    b.getRoot().setOnLongClickListener(v -> {
      if (sortMode) return true;
      showDeviceMenu(device);
      return true;
    });

    b.moreButton.setVisibility(sortMode ? View.GONE : View.VISIBLE);
    b.moreButton.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
    b.moreButton.setColorFilter(UiTheme.textSecondary(ctx));
    b.moreButton.setOnClickListener(v -> showDeviceMenu(device));

    b.dragHandle.setVisibility(sortMode ? View.VISIBLE : View.GONE);
    b.dragHandle.setColorFilter(UiTheme.textSecondary(ctx));
    b.dragHandle.setOnTouchListener((v, event) -> {
      if (event.getActionMasked() == MotionEvent.ACTION_DOWN && sortMode && itemTouchHelper != null) {
        itemTouchHelper.startDrag(holder);
      }
      return true;
    });

    b.cardDivider.setVisibility(sortMode ? View.GONE : View.VISIBLE);
    b.quickActions.setVisibility(sortMode ? View.GONE : View.VISIBLE);
    UiButtons.applyStyle(b.btnMirror, UiButtons.SOFT);
    UiButtons.applyStyle(b.btnExtend, UiButtons.SOFT);
    UiButtons.applyStyle(b.btnApp, UiButtons.SOFT);
    b.btnMirror.setOnClickListener(v -> launchMode(device, CastMode.MIRROR));
    b.btnExtend.setOnClickListener(v -> launchMode(device, CastMode.EXTEND));
    b.btnApp.setOnClickListener(v -> {
      // 单应用快捷入口：弹出应用选择抽屉，选定后直接投屏
      QuickSwitchAppDialog.show(activity, device, false, (pkg, name) -> launchApp(device, pkg, name));
    });
  }

  @Override
  public int getItemCount() {
    return AdbTools.devicesList.size();
  }

  public void attachToRecyclerView(RecyclerView recyclerView) {
    recyclerView.setLayoutManager(new LinearLayoutManager(activity));
    final int gap = UiTheme.dp(activity, 10f);
    recyclerView.addItemDecoration(new RecyclerView.ItemDecoration() {
      @Override
      public void getItemOffsets(@NonNull Rect outRect, @NonNull View view, @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        int pos = parent.getChildAdapterPosition(view);
        outRect.bottom = (pos < 0 || pos == state.getItemCount() - 1) ? 0 : gap;
      }
    });

    itemTouchHelper = new ItemTouchHelper(new ItemTouchHelper.Callback() {
      @Override
      public int getMovementFlags(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        return sortMode ? makeMovementFlags(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) : 0;
      }

      @Override
      public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder from,
                            @NonNull RecyclerView.ViewHolder to) {
        int fromPos = from.getBindingAdapterPosition();
        int toPos = to.getBindingAdapterPosition();
        if (fromPos == RecyclerView.NO_POSITION || toPos == RecyclerView.NO_POSITION) return false;
        Device moved = AdbTools.devicesList.remove(fromPos);
        AdbTools.devicesList.add(toPos, moved);
        notifyItemMoved(fromPos, toPos);
        return true;
      }

      @Override
      public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {}

      @Override
      public boolean isLongPressDragEnabled() { return false; }

      @Override
      public void onSelectedChanged(@Nullable RecyclerView.ViewHolder viewHolder, int actionState) {
        super.onSelectedChanged(viewHolder, actionState);
        if (viewHolder != null && actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
          viewHolder.itemView.setElevation(8f);
        }
      }

      @Override
      public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        super.clearView(recyclerView, viewHolder);
        viewHolder.itemView.setElevation(0f);
        AppData.dbHelper.updateSortOrder(AdbTools.devicesList);
      }
    });
    itemTouchHelper.attachToRecyclerView(recyclerView);
  }

  // ===== 直投启动（复用 CastActivity 克隆临时实例逻辑） =====

  public void launchMode(Device source, int mode) {
    Device base = AppData.dbHelper.getByUUID(source.uuid);
    if (base == null) base = source;
    Device d = base.clone(UUID.randomUUID().toString());
    d.ephemeral = true;
    d.castMode = mode;
    d.startApp = "";
    Client.startDevice(d, null, activity);
  }

  public void launchApp(Device source, String pkg, String name) {
    if (pkg == null || pkg.isEmpty()) return;
    Device base = AppData.dbHelper.getByUUID(source.uuid);
    if (base == null) base = source;
    Device d = base.clone(UUID.randomUUID().toString());
    String storeUuid = source.getOriginUuid();
    d.ephemeral = true;
    d.castMode = CastMode.APP;
    d.startApp = pkg;
    AppStore.applyConfig(d, AppStore.getConfig(storeUuid, pkg));
    AppStore.addRecent(storeUuid, pkg, name == null ? pkg : name);
    Client.startDevice(d, null, activity);
  }

  // ===== 长按/更多菜单：底部抽屉 =====

  public void showDeviceMenu(Device device) {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(activity, false)
      .setTitle(device.name)
      .setSubtitle(device.isNetworkDevice() ? device.address + ":" + device.adbPort : device.address);
    android.widget.LinearLayout rows = new android.widget.LinearLayout(activity);
    rows.setOrientation(android.widget.LinearLayout.VERTICAL);
    UiMenuRows.addAction(rows, R.drawable.ui_ic_edit, false, activity.getString(R.string.ui_action_edit), null,
      false, true, () -> {
        sheet.dismiss();
        Intent intent = new Intent(activity, DeviceDetailActivity.class);
        intent.putExtra("uuid", device.uuid);
        activity.startActivity(intent);
      });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_send, false, activity.getString(R.string.ui_action_send_file), null,
      false, true, () -> { sheet.dismiss(); launchFilePicker(device); });
    if (device.isLinkDevice()) {
      UiMenuRows.addAction(rows, R.drawable.ui_ic_wifi, false, activity.getString(R.string.ui_action_enable_wireless), null,
        false, false, () -> { sheet.dismiss(); restartWireless(device); });
    }
    UiMenuRows.addAction(rows, R.drawable.ui_ic_restore, false, activity.getString(R.string.ui_action_reset_resolution), null,
      false, false, () -> { sheet.dismiss(); resetResolution(device); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_clone, false, activity.getString(R.string.ui_action_clone), null,
      false, false, () -> { sheet.dismiss(); cloneDevice(device); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_delete, false, activity.getString(R.string.ui_action_delete), null,
      true, false, () -> { sheet.dismiss(); confirmDelete(device); });
    sheet.setContentView(rows);
    sheet.show();
  }

  private void confirmDelete(Device device) {
    UiBottomSheetDialog confirm = new UiBottomSheetDialog(activity, false)
      .setTitle(activity.getString(R.string.ui_confirm_delete_title, device.name))
      .setSubtitle(activity.getString(R.string.ui_confirm_delete_message));
    confirm.addButton(activity.getString(android.R.string.cancel), UiBottomSheetDialog.BUTTON_SECONDARY,
      (Runnable) null);
    confirm.addButton(activity.getString(R.string.ui_action_delete), UiBottomSheetDialog.BUTTON_DANGER, () -> {
      AppData.dbHelper.delete(device);
      update();
      Toast.makeText(activity, R.string.toast_success, Toast.LENGTH_SHORT).show();
    });
    confirm.show();
  }

  // ===== 发送文件到设备 =====

  public void launchFilePicker(Device device) {
    sendFileDevice = device;
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.setType("*/*");
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
    activity.startActivityForResult(intent, REQUEST_PUSH_FILE);
  }

  public boolean handleActivityResult(int requestCode, int resultCode, Intent data) {
    if (requestCode != REQUEST_PUSH_FILE) return false;
    if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return true;
    Uri uri = data.getData();
    String fileName = "easycontrol_push_file";
    try (Cursor cursor = activity.getContentResolver().query(uri, null, null, null, null)) {
      if (cursor != null && cursor.moveToFirst()) {
        int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
        if (nameIndex >= 0 && cursor.getString(nameIndex) != null) fileName = cursor.getString(nameIndex);
      }
    } catch (Exception ignored) {}
    try {
      InputStream is = activity.getContentResolver().openInputStream(uri);
      pushFile(is, fileName);
    } catch (Exception e) {
      Toast.makeText(activity, R.string.toast_fail, Toast.LENGTH_SHORT).show();
    }
    return true;
  }

  public void pushFile(InputStream inputStream, String fileName) {
    if (inputStream == null || sendFileDevice == null) return;
    pushProgress = new UiProgressDialog(activity, activity.getString(R.string.ui_send_progress_title));
    pushProgress.setProgress(0).show();
    AdbTools.pushFile(sendFileDevice, inputStream, fileName, process ->
      AppData.uiHandler.post(() -> {
        if (pushProgress == null) return;
        if (process < 0) {
          pushProgress.dismiss();
          pushProgress = null;
          Toast.makeText(activity, R.string.toast_fail, Toast.LENGTH_SHORT).show();
        } else if (process == 100) {
          pushProgress.dismiss();
          pushProgress = null;
          Toast.makeText(activity, R.string.toast_success, Toast.LENGTH_SHORT).show();
        } else {
          pushProgress.setProgress(process);
        }
      }));
  }

  // ===== 其他设备动作 =====

  private void restartWireless(Device device) {
    UiProgressDialog loading = new UiProgressDialog(activity, activity.getString(R.string.ui_action_enable_wireless));
    loading.setIndeterminate(activity.getString(R.string.loading_text)).show();
    AdbTools.restartOnTcpip(device, result -> AppData.uiHandler.post(() -> {
      loading.dismiss();
      Toast.makeText(activity, contextResult(result), Toast.LENGTH_SHORT).show();
    }));
  }

  private String contextResult(boolean ok) {
    return activity.getString(ok ? R.string.toast_success : R.string.toast_fail);
  }

  private void cloneDevice(Device device) {
    Device cloned = device.clone(UUID.randomUUID().toString());
    cloned.name = device.name + activity.getString(R.string.device_clone_suffix);
    AppData.dbHelper.insert(cloned);
    update();
    Toast.makeText(activity, R.string.toast_success, Toast.LENGTH_SHORT).show();
  }

  private void resetResolution(Device device) {
    UiProgressDialog loading = new UiProgressDialog(activity, activity.getString(R.string.ui_action_reset_resolution));
    loading.setIndeterminate(activity.getString(R.string.loading_text)).show();
    AdbTools.runOnceCmd(device, "wm size reset", result -> AppData.uiHandler.post(() -> {
      loading.dismiss();
      Toast.makeText(activity, contextResult(result), Toast.LENGTH_SHORT).show();
    }));
  }

  public void queryDevices() {
    ArrayList<Device> rawDevices = AppData.dbHelper.getAll();
    AdbTools.devicesList.clear();
    for (Device device : rawDevices) {
      if (device.isLinkDevice()) {
        if (AdbTools.usbDevicesList.containsKey(device.address)) AdbTools.devicesList.add(device);
      } else if (device.isNetworkDevice()) {
        AdbTools.devicesList.add(device);
      }
    }
  }

  public void update() {
    queryDevices();
    notifyDataSetChanged();
    if (onDataChangedListener != null) onDataChangedListener.run();
  }
}
