package top.saymzx.easycontrol.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.databinding.ItemActiveSessionBinding;
import top.saymzx.easycontrol.app.databinding.ActivityMainBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.DeviceListAdapter;
import top.saymzx.easycontrol.app.helper.MyBroadcastReceiver;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.LanScanner;
import top.saymzx.easycontrol.app.ui.MaxHeightScrollView;
import top.saymzx.easycontrol.app.ui.SettingInputRow;
import top.saymzx.easycontrol.app.ui.UiBottomSheetDialog;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiMenuRows;
import top.saymzx.easycontrol.app.ui.UiSegmentedControl;
import top.saymzx.easycontrol.app.ui.UiTheme;
import top.saymzx.easycontrol.app.ui.UiTopBar;

public class MainActivity extends Activity {

  private ActivityMainBinding binding;
  public DeviceListAdapter deviceListAdapter;
  private final MyBroadcastReceiver myBroadcastReceiver = new MyBroadcastReceiver();
  private UiTopBar topBar;
  private boolean sortMode = false;
  private boolean resumed = false;

  private final Runnable sessionPollRunnable = new Runnable() {
    @Override
    public void run() {
      if (!resumed) return;
      refreshHeaderSummary();
      refreshActiveSessions();
      AppData.uiHandler.postDelayed(this, 2000);
    }
  };

  @SuppressLint("SourceLockedOrientationActivity")
  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    AppData.init(this);
    ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);
    binding = ActivityMainBinding.inflate(getLayoutInflater());
    setContentView(binding.getRoot());

    // 顶部栏：摘要副标题 + 添加(+)/设置图标按钮（不单独放自动扫描入口，手动添加抽屉内可点“扫描”按需扫描）
    topBar = new UiTopBar(this);
    topBar.setBackVisible(false);
    topBar.setTitle(getString(R.string.app_name_simple));
    topBar.addAction(R.drawable.ui_ic_add, getString(R.string.ui_add_device), v -> showQuickAddSheet("", false));
    topBar.addAction(R.drawable.ui_ic_settings, getString(R.string.set_title), v ->
      startActivity(new Intent(this, SetActivity.class)));
    binding.topBarContainer.addView(topBar);

    deviceListAdapter = new DeviceListAdapter(this);
    binding.devicesList.setAdapter(deviceListAdapter);
    deviceListAdapter.attachToRecyclerView(binding.devicesList);
    deviceListAdapter.setOnDataChangedListener(this::refreshAll);
    myBroadcastReceiver.setDeviceListAdapter(deviceListAdapter);
    myBroadcastReceiver.register(this);
    myBroadcastReceiver.resetUSB();

    // 空态按钮与排序按钮
    UiButtons.applyStyle(binding.emptyScanButton, UiButtons.SOFT);
    UiButtons.applyStyle(binding.emptyAddButton, UiButtons.PRIMARY);
    binding.emptyIcon.setColorFilter(UiTheme.textSecondary(this));
    binding.emptyScanButton.setOnClickListener(v -> showQuickAddSheet("", true));
    binding.emptyAddButton.setOnClickListener(v -> showQuickAddSheet("", false));
    binding.sortActionButton.setOnClickListener(v -> toggleSortMode());

    refreshAll();

    // 自启动设备（保留原功能）
    AppData.uiHandler.postDelayed(() -> {
      if (isFinishing() || isDestroyed()) return;
      for (Device device : new ArrayList<>(AdbTools.devicesList)) {
        if (device.connectOnStart) Client.startDevice(device);
      }
    }, 2000);
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (ViewTools.recreateIfLocaleChanged(this)) return;
    resumed = true;
    // 返回首页时退出排序模式并刷新设备/会话卡片
    setSortMode(false);
    deviceListAdapter.update();
    refreshAll();
    AppData.uiHandler.removeCallbacks(sessionPollRunnable);
    AppData.uiHandler.postDelayed(sessionPollRunnable, 2000);
  }

  @Override
  protected void onPause() {
    resumed = false;
    AppData.uiHandler.removeCallbacks(sessionPollRunnable);
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    resumed = false;
    AppData.uiHandler.removeCallbacks(sessionPollRunnable);
    try { myBroadcastReceiver.unRegister(this); } catch (Exception ignored) {}
    super.onDestroy();
  }

  private void toggleSortMode() {
    setSortMode(!sortMode);
  }

  private void setSortMode(boolean enabled) {
    sortMode = enabled;
    if (deviceListAdapter != null) deviceListAdapter.setSortMode(enabled);
    binding.sortActionButton.setText(enabled ? R.string.ui_sort_done : R.string.ui_sort);
    binding.sortHintText.setVisibility(enabled ? View.VISIBLE : View.GONE);
  }

  private void refreshAll() {
    refreshHeaderSummary();
    refreshActiveSessions();
    refreshEmptyState();
  }

  private void refreshHeaderSummary() {
    int total = AdbTools.devicesList.size();
    int castingCount = Client.getActiveInstanceUuids().size();
    topBar.setSubtitle(castingCount > 0 ? getResources().getQuantityString(R.plurals.ui_summary_casting, total, total, castingCount)
      : getResources().getQuantityString(R.plurals.ui_summary_devices, total, total));
  }

  private void refreshEmptyState() {
    boolean empty = AdbTools.devicesList.isEmpty();
    binding.emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
    binding.devicesList.setVisibility(empty ? View.GONE : View.VISIBLE);
  }

  private void refreshActiveSessions() {
    List<String> ids = Client.getActiveInstanceUuids();
    binding.activeSessionsContainer.removeAllViews();
    if (ids.isEmpty()) {
      binding.activeSection.setVisibility(View.GONE);
      return;
    }
    binding.activeSection.setVisibility(View.VISIBLE);
    binding.activeSectionTitle.setText(getString(R.string.ui_active_sessions, ids.size()));

    MaxHeightScrollView scroll = new MaxHeightScrollView(this);
    scroll.setMaxHeightPx(UiTheme.dp(this, 190f));
    LinearLayout list = new LinearLayout(this);
    list.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(list, new android.widget.ScrollView.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    for (int i = 0; i < ids.size(); i++) {
      final String instanceUuid = ids.get(i);
      Device inst = Client.getDevice(instanceUuid);
      String name = inst != null ? inst.name : getString(R.string.ui_mode_unknown);
      int mode = Client.getCastMode(instanceUuid);
      String modeLabel = mode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR ? getString(R.string.cast_mirror)
        : mode == top.saymzx.easycontrol.app.entity.CastMode.EXTEND ? getString(R.string.cast_extend)
        : getString(R.string.cast_app);
      String currentApp = Client.getCurrentApp(instanceUuid);
      String appLabel = resolveAppLabel(currentApp);
      String detail = (appLabel != null && !appLabel.isEmpty()) ? modeLabel + " · " + appLabel : modeLabel;

      ItemActiveSessionBinding sb = ItemActiveSessionBinding.inflate(getLayoutInflater(), list, false);
      sb.sessionTitle.setText(name);
      sb.sessionSubtitle.setText(detail);
      sb.sessionIconBox.setBackground(UiTheme.round(UiTheme.primarySoft(this), UiTheme.dp(this, 11f)));
      sb.sessionIcon.setColorFilter(UiTheme.primary(this));
      sb.getRoot().setBackground(UiTheme.cardRipple(this, UiTheme.primary(this), UiTheme.strokePx(this, 1f)));
      sb.sessionOpen.setText(R.string.ui_session_open);
      UiButtons.applyStyle(sb.sessionOpen, UiButtons.SOFT);
      sb.sessionClose.setColorFilter(UiTheme.textSecondary(this));
      sb.sessionClose.setBackground(UiTheme.rippleBorderless(UiTheme.color(this, R.color.ui_ripple_neutral)));
      sb.sessionOpen.setOnClickListener(v -> {
        Client.sendAction(instanceUuid, "changeToFull", null, 0);
      });
      sb.getRoot().setOnClickListener(v -> Client.sendAction(instanceUuid, "changeToFull", null, 0));
      sb.sessionClose.setOnClickListener(v -> {
        Client.sendAction(instanceUuid, "close", null, 0);
        AppData.uiHandler.postDelayed(this::refreshAll, 600);
      });
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      if (i < ids.size() - 1) lp.bottomMargin = UiTheme.dp(this, 8f);
      sb.getRoot().setLayoutParams(lp);
      list.addView(sb.getRoot());
    }
    binding.activeSessionsContainer.addView(scroll);
  }

  // 把单应用包名解析为主控本机可读的应用名（带缓存），让「正在投屏」列表一眼区分多个单应用会话
  private final java.util.Map<String, String> appLabelCache = new java.util.HashMap<>();

  private String resolveAppLabel(String pkg) {
    if (pkg == null || pkg.isEmpty()) return "";
    String cached = appLabelCache.get(pkg);
    if (cached != null) return cached;
    String label = pkg;
    try {
      android.content.pm.ApplicationInfo info = getPackageManager().getApplicationInfo(pkg, 0);
      CharSequence cs = getPackageManager().getApplicationLabel(info);
      if (cs != null && cs.length() > 0) label = cs.toString();
    } catch (Exception ignored) {
    }
    appLabelCache.put(pkg, label);
    return label;
  }

  // ===== 快速添加设备底部抽屉（无线 ADB / 本机 USB + 局域网扫描） =====

  private void showQuickAddSheet(String prefillAddress, boolean autoStartScan) {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(this, false).setTitle(getString(R.string.ui_add_device));
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);

    UiSegmentedControl segments = new UiSegmentedControl(this)
      .setSegments(new String[]{getString(R.string.ui_add_tab_wifi), getString(R.string.ui_add_tab_usb)});
    LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    segLp.bottomMargin = UiTheme.dp(this, 12f);
    segments.setLayoutParams(segLp);
    root.addView(segments);

    // ===== 无线容器 =====
    LinearLayout wifiBox = new LinearLayout(this);
    wifiBox.setOrientation(LinearLayout.VERTICAL);
    SettingInputRow nameInput = new SettingInputRow(this).setTitle(getString(R.string.ui_name_optional));
    nameInput.setHint(getString(R.string.ui_name_default_hint));
    SettingInputRow addressInput = new SettingInputRow(this).setTitle(getString(R.string.ui_address_required))
      .setText(prefillAddress).setHint(getString(R.string.ui_address_hint));
    addressInput.inputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    SettingInputRow portInput = new SettingInputRow(this).setTitle(getString(R.string.ui_port_label))
      .setText("5555").numeric(false);

    wifiBox.addView(nameInput);
    wifiBox.addView(addressInput);
    wifiBox.addView(portInput);

    // 扫描行：扫描按钮 + 进度圈 + 状态文案
    LinearLayout scanBar = new LinearLayout(this);
    scanBar.setOrientation(LinearLayout.HORIZONTAL);
    scanBar.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams scanBarLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    scanBarLp.topMargin = UiTheme.dp(this, 8f);
    scanBar.setLayoutParams(scanBarLp);
    TextView scanBtn = UiButtons.create(this, getString(R.string.ui_scan_lan), UiButtons.SECONDARY, null);
    scanBtn.setLayoutParams(new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 38f)));
    scanBar.addView(scanBtn);
    ProgressBar progress = new ProgressBar(this);
    LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(
      UiTheme.dp(this, 24f), UiTheme.dp(this, 24f));
    progLp.setMarginStart(UiTheme.dp(this, 12f));
    progress.setLayoutParams(progLp);
    progress.setIndeterminate(true);
    progress.setVisibility(View.GONE);
    scanBar.addView(progress);
    TextView scanStatus = new TextView(this);
    scanStatus.setTextSize(12f);
    scanStatus.setTextColor(UiTheme.textSecondary(this));
    LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    stLp.setMarginStart(UiTheme.dp(this, 10f));
    scanStatus.setLayoutParams(stLp);
    scanBar.addView(scanStatus);
    wifiBox.addView(scanBar);

    LinearLayout scanResults = new LinearLayout(this);
    scanResults.setOrientation(LinearLayout.VERTICAL);
    wifiBox.addView(scanResults);

    TextView tip = new TextView(this);
    tip.setText(R.string.ui_quick_add_tip);
    tip.setTextSize(12f);
    tip.setTextColor(UiTheme.textSecondary(this));
    tip.setLineSpacing(2f, 1f);
    LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    tipLp.topMargin = UiTheme.dp(this, 8f);
    tip.setLayoutParams(tipLp);
    wifiBox.addView(tip);

    // ===== USB 容器 =====
    LinearLayout usbBox = new LinearLayout(this);
    usbBox.setOrientation(LinearLayout.VERTICAL);
    usbBox.setVisibility(View.GONE);
    TextView usbHint = new TextView(this);
    usbHint.setText(R.string.ui_usb_hint);
    usbHint.setTextSize(13f);
    usbHint.setTextColor(UiTheme.textSecondary(this));
    usbBox.addView(usbHint);
    LinearLayout usbList = new LinearLayout(this);
    usbList.setOrientation(LinearLayout.VERTICAL);
    LinearLayout.LayoutParams usbListLp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    usbListLp.topMargin = UiTheme.dp(this, 10f);
    usbList.setLayoutParams(usbListLp);
    usbBox.addView(usbList);

    Runnable refreshUsbList = () -> {
      usbList.removeAllViews();
      int shown = 0;
      if (AppData.usbManager != null) {
        for (UsbDevice usbDevice : AppData.usbManager.getDeviceList().values()) {
          if (usbDevice == null) continue;
          final UsbDevice finalUsb = usbDevice;
          String serial = null;
          try { if (AppData.usbManager.hasPermission(usbDevice)) serial = usbDevice.getSerialNumber(); }
          catch (Exception ignored) {}
          if (serial == null || serial.isEmpty()) serial = "USB-" + usbDevice.getDeviceId();
          final String devSerial = serial;
          String label = usbDevice.getProductName() == null || usbDevice.getProductName().isEmpty()
            ? devSerial : usbDevice.getProductName().toString();
          boolean authorized = AppData.usbManager.hasPermission(usbDevice);
          shown++;
          UiMenuRows.addAction(usbList, R.drawable.ui_ic_link, false, label, devSerial,
            false, false, () -> {
              if (!authorized) {
                Toast.makeText(this, R.string.ui_usb_authorize_first, Toast.LENGTH_SHORT).show();
                return;
              }
              addUsbDevice(finalUsb, devSerial, label);
              sheet.dismiss();
            });
        }
      }
      if (shown == 0) {
        TextView empty = new TextView(this);
        empty.setText(R.string.ui_usb_empty);
        empty.setTextColor(UiTheme.textSecondary(this));
        empty.setTextSize(14f);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, UiTheme.dp(this, 22f), 0, UiTheme.dp(this, 22f));
        usbList.addView(empty);
      }
    };

    root.addView(wifiBox);
    root.addView(usbBox);
    sheet.setScrollContent(root, 380f);

    // 固定底部按钮：无线页显示两个添加按钮，USB 页显示关闭按钮，键盘弹出时也保持可见
    TextView btnDone = sheet.addButtonView(getString(R.string.ui_add_and_done), UiBottomSheetDialog.BUTTON_PRIMARY,
      dialog -> {
        Device d = buildValidatedNetworkDevice(nameInput, addressInput, portInput);
        if (d == null) return false;
        saveNewDevice(d);
        Toast.makeText(this, R.string.ui_device_added, Toast.LENGTH_SHORT).show();
        return true;
      });
    TextView btnSaveConfig = sheet.addButtonView(getString(R.string.ui_save_and_config), UiBottomSheetDialog.BUTTON_SECONDARY,
      dialog -> {
        Device d = buildValidatedNetworkDevice(nameInput, addressInput, portInput);
        if (d == null) return false;
        saveNewDevice(d);
        Intent intent = new Intent(this, DeviceDetailActivity.class);
        intent.putExtra("uuid", d.uuid);
        startActivity(intent);
        return true;
      });
    TextView btnCloseUsb = sheet.addButtonView(getString(R.string.ui_close), UiBottomSheetDialog.BUTTON_SECONDARY, (UiBottomSheetDialog.ButtonHandler) null);
    btnCloseUsb.setVisibility(View.GONE);

    segments.setOnSelectedListener(index -> {
      boolean isWifi = index == 0;
      wifiBox.setVisibility(isWifi ? View.VISIBLE : View.GONE);
      usbBox.setVisibility(isWifi ? View.GONE : View.VISIBLE);
      btnDone.setVisibility(isWifi ? View.VISIBLE : View.GONE);
      btnSaveConfig.setVisibility(isWifi ? View.VISIBLE : View.GONE);
      btnCloseUsb.setVisibility(isWifi ? View.GONE : View.VISIBLE);
      if (!isWifi) refreshUsbList.run();
    });

    // 扫描逻辑：点击按钮或外部入口自动触发
    scanBtn.setOnClickListener(v -> runLanScan(scanResults, progress, scanStatus, addressInput, sheet));
    if (autoStartScan) runLanScan(scanResults, progress, scanStatus, addressInput, sheet);

    sheet.show();
  }

  private void runLanScan(LinearLayout resultsBox, ProgressBar progress, TextView status,
                          SettingInputRow addressInput, UiBottomSheetDialog sheetToCheck) {
    resultsBox.removeAllViews();
    progress.setVisibility(View.VISIBLE);
    status.setText(R.string.ui_scanning);
    LanScanner.scan(hosts -> {
      if (sheetToCheck != null && !sheetToCheck.isShowing()) return;
      progress.setVisibility(View.GONE);
      if (hosts.isEmpty()) {
        status.setText(R.string.ui_scan_empty);
        return;
      }
      status.setText(getString(R.string.ui_scan_found, hosts.size()));
      for (LanScanner.Host h : hosts) {
        String label = h.ip + (h.self ? " (" + getString(R.string.ui_lan_device_local) + ")" : "");
        UiMenuRows.addAction(resultsBox, R.drawable.ui_ic_wifi, false, label, null, false, true, () -> {
          addressInput.setText(h.ip);
          addressInput.setError(null);
          status.setText(getString(R.string.ui_address_filled, h.ip));
        });
      }
    });
  }

  private Device buildValidatedNetworkDevice(SettingInputRow nameInput, SettingInputRow addressInput,
                                             SettingInputRow portInput) {
    String raw = addressInput.getText().trim();
    int port;
    try { port = Integer.parseInt(portInput.getText().trim()); }
    catch (Exception e) { port = -1; }

    // 支持用户直接输入 IP:端口（仅单冒号时拆分，避免破坏 IPv6）
    int firstColon = raw.indexOf(':');
    if (firstColon > 0 && firstColon == raw.lastIndexOf(':')) {
      String maybePort = raw.substring(firstColon + 1).trim();
      try {
        int p = Integer.parseInt(maybePort);
        if (p > 0 && p <= 65535) {
          raw = raw.substring(0, firstColon).trim();
          port = p;
          portInput.setText(String.valueOf(port));
        }
      } catch (Exception ignored) {}
    }

    if (raw.isEmpty() || raw.contains(" ")) {
      addressInput.setError(getString(R.string.ui_address_error));
      return null;
    }
    addressInput.setError(null);
    if (port < 1 || port > 65535) {
      portInput.setError(getString(R.string.ui_port_error));
      return null;
    }
    portInput.setError(null);
    Device d = new Device(UUID.randomUUID().toString(), Device.TYPE_NETWORK);
    String name = nameInput.getText().trim();
    d.name = name.isEmpty() ? raw : name;
    d.address = raw;
    d.adbPort = port;
    return d;
  }

  private void saveNewDevice(Device d) {
    AppData.dbHelper.insert(d);
    sendBroadcast(new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST));
    if (deviceListAdapter != null) deviceListAdapter.update();
  }

  private void addUsbDevice(UsbDevice usbDevice, String serial, String label) {
    Device existing = AppData.dbHelper.getByUUID(serial);
    if (existing == null) {
      Device d = new Device(serial, Device.TYPE_LINK);
      d.address = serial;
      d.name = label;
      AppData.dbHelper.insert(d);
    }
    AdbTools.usbDevicesList.put(serial, usbDevice);
    sendBroadcast(new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST));
    if (deviceListAdapter != null) deviceListAdapter.update();
    Toast.makeText(this, R.string.ui_device_added, Toast.LENGTH_SHORT).show();
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (deviceListAdapter != null) deviceListAdapter.handleActivityResult(requestCode, resultCode, data);
  }
}
