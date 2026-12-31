package top.saymzx.easycontrol.app.helper;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import top.saymzx.easycontrol.app.adb.UsbChannel;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

public class MyBroadcastReceiver extends BroadcastReceiver {

  public static final String ACTION_UPDATE_USB = "top.saymzx.easycontrol.app.UPDATE_USB";
  private static final String ACTION_USB_PERMISSION = "top.saymzx.easycontrol.app.USB_PERMISSION";
  public static final String ACTION_UPDATE_DEVICE_LIST = "top.saymzx.easycontrol.app.UPDATE_DEVICE_LIST";
  public static final String ACTION_CONTROL = "top.saymzx.easycontrol.app.CONTROL";
  private static final String INTERNAL_PERMISSION = "top.saymzx.easycontrol.app.permission.INTERNAL";

  private DeviceListAdapter deviceListAdapter;
  // UI 监听（如添加设备抽屉中的「本机 USB」列表）：USB 设备插入/权限变化/列表更新时实时回调刷新
  public volatile Runnable onUsbListChangedListener;
  // 同一 USB 设备路径的权限请求节流：10 秒内不重复弹系统权限框，防止重枚举时弹窗堆积轰炸
  private final HashMap<String, Long> usbReqTimestamps = new HashMap<>();

  // 注册广播
  @SuppressLint("UnspecifiedRegisterReceiverFlag")
  public void register(Context context) {
    IntentFilter filter = new IntentFilter();
    filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
    filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
    filter.addAction(ACTION_USB_PERMISSION);
    filter.addAction(ACTION_UPDATE_USB);
    filter.addAction(ACTION_UPDATE_DEVICE_LIST);
    filter.addAction(ACTION_CONTROL);
    // 仅接收系统广播与本应用显式广播：Android 13+ 使用 NOT_EXPORTED，旧版本要求发送方持有签名级权限
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      context.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED);
    } else {
      context.registerReceiver(this, filter, INTERNAL_PERMISSION, null);
    }
  }

  public void unRegister(Context context) {
    context.unregisterReceiver(this);
  }

  @Override
  public void onReceive(Context context, Intent intent) {
    String action = intent.getAction();
    if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
      updateUSB(); // 插入立即刷新列表（含未授权设备），让用户马上看到设备可点击授权
      AppData.uiHandler.postDelayed(() -> onConnectUsb(context, intent), 1000);
    }
    else if (ACTION_UPDATE_USB.equals(action) || ACTION_USB_PERMISSION.equals(action) || UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) updateUSB();
    else if (ACTION_UPDATE_DEVICE_LIST.equals(action)) deviceListAdapter.update();
    else if (ACTION_CONTROL.equals(action)) handleControl(intent);
  }


  public void setDeviceListAdapter(DeviceListAdapter deviceListAdapter) {
    this.deviceListAdapter = deviceListAdapter;
  }

  private void handleControl(Intent intent) {
    String action = intent.getStringExtra("action");
    String uuid = intent.getStringExtra("uuid");
    if (action == null || uuid == null) return;
    if (action.equals("runShell")) {
      String cmd = intent.getStringExtra("cmd");
      if (cmd == null) return;
      Client.sendAction(uuid, action, ByteBuffer.wrap(cmd.getBytes()), 0);
    } else Client.sendAction(uuid, action, null, 0);
  }

  // 请求USB设备权限
  @SuppressLint({"MutableImplicitPendingIntent", "UnspecifiedImmutableFlag"})
  private void onConnectUsb(Context context, Intent intent) {
    UsbDevice usbDevice = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    if (usbDevice == null || AppData.usbManager == null) return;
    if (!AppData.usbManager.hasPermission(usbDevice)) {
      long now = System.currentTimeMillis();
      synchronized (usbReqTimestamps) {
        Long last = usbReqTimestamps.get(usbDevice.getDeviceName());
        if (last != null && now - last < 10000L) return; // 10 秒内已发起过请求，忽略重复触发
        usbReqTimestamps.put(usbDevice.getDeviceName(), now);
      }
      Intent usbPermissionIntent = new Intent(ACTION_USB_PERMISSION);
      usbPermissionIntent.setPackage(AppData.applicationContext.getPackageName());
      PendingIntent permissionIntent = PendingIntent.getBroadcast(context, 1, usbPermissionIntent, Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
      AppData.usbManager.requestPermission(usbDevice, permissionIntent);
    }
  }

  public synchronized void updateUSB() {
    if (AppData.usbManager == null) return;
    ArrayList<String> removedKeys = new ArrayList<>();
    for (String k : AdbTools.usbDevicesList.keySet()) {
      boolean stillPresent = false;
      for (UsbDevice d : AppData.usbManager.getDeviceList().values()) {
        if (d != null && k.equals(d.getSerialNumber())) { stillPresent = true; break; }
      }
      if (!stillPresent) removedKeys.add(k);
    }
    for (String k : removedKeys) AdbTools.closeSharedUsbAdb(k);
    AdbTools.usbDevicesList.clear();
    for (Map.Entry<String, UsbDevice> entry : AppData.usbManager.getDeviceList().entrySet()) {
      UsbDevice usbDevice = entry.getValue();
      if (usbDevice == null) return;
      if (AppData.usbManager.hasPermission(usbDevice)) {
        // 有线设备使用序列号作为唯一标识符
        String uuid = usbDevice.getSerialNumber();
        if (uuid == null) return;
        // 若没有该设备，则新建设备
        Device device = AppData.dbHelper.getByUUID(uuid);
        if (device == null) {
          device = new Device(uuid, Device.TYPE_LINK);
          device.address = uuid;
          AppData.dbHelper.insert(device);
        }
        AdbTools.usbDevicesList.put(uuid, usbDevice);
      }
    }
    if (deviceListAdapter != null) deviceListAdapter.update();
    Runnable l = onUsbListChangedListener;
    if (l != null) AppData.uiHandler.post(l);
  }

  public synchronized void resetUSB() {
    // 清理缓存的共享 USB ADB 会话即可；切勿为了「复位」去 new UsbChannel 强开再写垃圾包导致 USB 重枚举
    for (String key : new ArrayList<>(AdbTools.usbDevicesList.keySet())) {
      AdbTools.closeSharedUsbAdb(key);
    }
    updateUSB();
  }

}
