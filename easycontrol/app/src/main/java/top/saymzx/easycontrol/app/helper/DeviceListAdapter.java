package top.saymzx.easycontrol.app.helper;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import top.saymzx.easycontrol.app.DeviceDetailActivity;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.view.RemoteLauncherActivity;
import top.saymzx.easycontrol.app.client.view.VdManagerDialog;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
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

/**
 * 首页设备卡片适配器（Soft UI 重设计）：
 * - 会话状态/在线状态与实测延迟分层展示，三投按钮热区提升至 48dp；
 * - 支持全部/在线/投屏中筛选（保持公开 update 接口不变）；
 * - 排序模式除拖拽外提供明确的 ↑ / ↓ 上移下移按钮（无障碍替代方案）。
 */
public class DeviceListAdapter extends RecyclerView.Adapter<DeviceListAdapter.ViewHolder> {

  public static final int REQUEST_PUSH_FILE = 4101;
  public static final int FILTER_ALL = 0;
  public static final int FILTER_ONLINE = 1;
  public static final int FILTER_CASTING = 2;

  private final Activity activity;
  private Device sendFileDevice;
  private UiProgressDialog pushProgress;
  private ItemTouchHelper itemTouchHelper;
  private boolean sortMode = false;
  private int filterMode = FILTER_ALL;
  private MyInterface.MyFunction onDataChangedListener;
  private MyInterface.MyFunction onReachabilityChangedListener;

  private final List<Device> displayList = new ArrayList<>();
  // address:port -> 实测往返 ms（-1 表示连接失败不可达）
  private final Map<String, Long> rttCache = new ConcurrentHashMap<>();
  private volatile long lastProbeStamp = 0L;
  private volatile boolean probing = false;
  // 复用全局探测线程池，避免每 12 秒探测都新建/销毁一组线程
  private static final java.util.concurrent.ExecutorService PROBE_POOL =
    java.util.concurrent.Executors.newFixedThreadPool(6, r -> {
      Thread th = new Thread(r, "lc-dev-ping");
      th.setDaemon(true);
      return th;
    });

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

  public void setOnReachabilityChangedListener(MyInterface.MyFunction l) {
    this.onReachabilityChangedListener = l;
  }

  public void setFilterMode(int mode) {
    if (sortMode && mode != FILTER_ALL) return;
    this.filterMode = mode;
    notifyDataSetChanged();
  }

  public int getFilterMode() { return filterMode; }

  public void setSortMode(boolean sortMode) {
    this.sortMode = sortMode;
    if (sortMode) filterMode = FILTER_ALL;
    notifyDataSetChanged();
  }

  public boolean isSortMode() { return sortMode; }

  public int getCountForFilter(int mode) {
    int n = 0;
    for (Device d : AdbTools.devicesList) {
      if (mode == FILTER_ALL || matchesFilter(d, mode)) n++;
    }
    return n;
  }

  public int getOnlineCount() {
    int n = 0;
    for (Device d : AdbTools.devicesList) if (isDeviceOnline(d)) n++;
    return n;
  }

  private boolean matchesFilter(Device d, int mode) {
    if (mode == FILTER_ONLINE) return isDeviceOnline(d);
    if (mode == FILTER_CASTING) return countSessionsFor(d) > 0;
    return true;
  }

  private boolean isDeviceOnline(Device d) {
    if (d.isLinkDevice()) return AdbTools.usbDevicesList.containsKey(d.address);
    String key = d.address + ":" + d.adbPort;
    Long rtt = rttCache.get(key);
    if (rtt == null) return true; // 首轮未探测完成前默认按在线展示，探测后立即校准
    return rtt >= 0L;
  }

  /** 轻量真实 TCP 连接探测获取在线状态与往返毫秒（仅 800ms 超时，不在主线程执行）。 */
  public void refreshReachability(boolean force) {
    long now = System.currentTimeMillis();
    if (probing || (!force && now - lastProbeStamp < 12000L)) return;
    probing = true;
    lastProbeStamp = now;
    final List<Device> snapshot = new ArrayList<>(AdbTools.devicesList);
    Thread t = new Thread(() -> {
      final Map<String, Long> result = new ConcurrentHashMap<>();
      java.util.List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
      for (Device d : snapshot) {
        if (!d.isNetworkDevice()) continue;
        futures.add(PROBE_POOL.submit(() -> {
          String key = d.address + ":" + d.adbPort;
          long t0 = System.currentTimeMillis();
          try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(d.address, d.adbPort), 750);
            result.put(key, Math.max(1L, System.currentTimeMillis() - t0));
          } catch (Exception e) {
            result.put(key, -1L);
          }
        }));
      }
      for (java.util.concurrent.Future<?> f : futures) {
        try { f.get(1200, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      Map<String, Long> before = new java.util.HashMap<>(rttCache);
      rttCache.putAll(result);
      boolean changed = !rttCache.equals(before);
      probing = false;
      if (!changed) return;
      AppData.uiHandler.post(() -> {
        notifyDataSetChanged();
        if (onReachabilityChangedListener != null) onReachabilityChangedListener.run();
      });
    }, "lc-reachability-probe");
    t.setDaemon(true);
    t.start();
  }

  public int countSessionsFor(Device d) {
    int n = 0;
    try {
      for (String id : Client.getActiveInstanceUuids()) {
        Device inst = Client.getDevice(id);
        if (inst != null && inst.getOriginUuid().equals(d.getOriginUuid())) n++;
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    return n;
  }

  private void rebuildDisplayList() {
    displayList.clear();
    for (Device d : AdbTools.devicesList) {
      if (sortMode || matchesFilter(d, filterMode)) displayList.add(d);
    }
  }

  @NonNull
  @Override
  public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
    ItemDevicesItemBinding binding = ItemDevicesItemBinding.inflate(LayoutInflater.from(activity), parent, false);
    return new ViewHolder(binding);
  }

  @Override
  public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
    if (position < 0 || position >= displayList.size()) return;
    Device device = displayList.get(position);
    bindDevice(device, holder.binding, holder);
  }

  private void bindDevice(Device device, ItemDevicesItemBinding b, ViewHolder holder) {
    Context ctx = activity;
    boolean network = device.isNetworkDevice();
    boolean online = isDeviceOnline(device);
    int sessions = countSessionsFor(device);
    boolean casting = sessions > 0;

    if (network) {
      b.deviceIconBackground.setBackground(UiTheme.round(UiTheme.primarySoft(ctx), UiTheme.dp(ctx, 16f)));
      b.deviceIcon.setImageResource(R.drawable.ui_ic_wifi);
      b.deviceIcon.setColorFilter(UiTheme.primaryText(ctx));
      b.deviceSubtitle.setText(device.address + ":" + device.adbPort);
    } else {
      b.deviceIconBackground.setBackground(UiTheme.round(UiTheme.surface3(ctx), UiTheme.dp(ctx, 16f)));
      b.deviceIcon.setImageResource(R.drawable.ui_ic_link);
      b.deviceIcon.setColorFilter(UiTheme.textSecondary(ctx));
      b.deviceSubtitle.setText(device.address);
    }
    b.deviceSubtitle.setTypeface(Typeface.MONOSPACE);

    Long rtt = network ? rttCache.get(device.address + ":" + device.adbPort) : null;
    if (rtt != null && rtt >= 0L) {
      b.pingText.setVisibility(View.VISIBLE);
      b.pingText.setText(rtt + " ms");
      b.pingText.setTextColor(UiTheme.success(ctx));
    } else {
      b.pingText.setVisibility(View.GONE);
    }

    b.deviceName.setText(device.name);
    if (sessions > 0) {
      b.castingBadge.setVisibility(View.VISIBLE);
      b.castingBadge.setText(ctx.getString(R.string.ui_sessions_badge_fmt, sessions));
      b.castingBadge.setBackground(UiTheme.round(UiTheme.primarySoft(ctx), UiTheme.dp(ctx, 8f)));
      b.castingBadge.setTextColor(UiTheme.primaryText(ctx));
    } else {
      b.castingBadge.setVisibility(View.GONE);
    }

    b.onlineBadge.setVisibility(View.VISIBLE);
    if (!network) {
      b.onlineBadge.setText("USB");
      b.onlineBadge.setBackground(UiTheme.round(UiTheme.surfaceSubtle(ctx), UiTheme.dp(ctx, 8f)));
      b.onlineBadge.setTextColor(UiTheme.textSecondary(ctx));
    } else if (online) {
      b.onlineBadge.setText("● " + ctx.getString(R.string.ui_online_status));
      b.onlineBadge.setBackground(UiTheme.round(UiTheme.successSoft(ctx), UiTheme.dp(ctx, 8f)));
      b.onlineBadge.setTextColor(UiTheme.success(ctx));
    } else {
      b.onlineBadge.setText("● " + ctx.getString(R.string.ui_offline_status));
      b.onlineBadge.setBackground(UiTheme.round(UiTheme.errorSoft(ctx), UiTheme.dp(ctx, 8f)));
      b.onlineBadge.setTextColor(UiTheme.error(ctx));
    }

    // 编码与配置帧率
    String codecRaw = device.getVideoCodec();
    String codecLabel = "h265".equals(codecRaw) ? "H.265" : ("av1".equals(codecRaw) ? "AV1" : "H.264");
    String meta = codecLabel + (device.maxFps > 0 ? " · " + device.maxFps + "fps" : "");
    b.metaText.setText(meta);
    b.metaText.setTextColor(UiTheme.text(ctx));

    bindResolutionPpiColumn(device, ctx, b);
    b.bitrateValueText.setText(device.maxVideoBit + " " + ctx.getString(R.string.ui_bitrate_suffix));
    b.statsStrip.setBackground(UiTheme.round(UiTheme.surfaceSubtle(ctx), UiTheme.dp(ctx, 12f)));

    int borderColor = casting ? UiTheme.primary(ctx) : UiTheme.divider(ctx);
    int borderWidth = UiTheme.strokePx(ctx, casting ? 1.4f : 1f);
    b.getRoot().setBackground(UiTheme.cardRipple(ctx, borderColor, borderWidth));

    b.getRoot().setOnClickListener(v -> onDeviceCardClick(device));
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
    b.moveUpBtn.setVisibility(sortMode ? View.VISIBLE : View.GONE);
    b.moveDownBtn.setVisibility(sortMode ? View.VISIBLE : View.GONE);
    if (sortMode) {
      b.moveUpBtn.setTextColor(UiTheme.primaryText(ctx));
      b.moveDownBtn.setTextColor(UiTheme.primaryText(ctx));
      b.moveUpBtn.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
      b.moveDownBtn.setBackground(UiTheme.rippleBorderless(UiTheme.color(ctx, R.color.ui_ripple_neutral)));
      b.moveUpBtn.setContentDescription(ctx.getString(R.string.ui_sort_move_up));
      b.moveDownBtn.setContentDescription(ctx.getString(R.string.ui_sort_move_down));
      b.moveUpBtn.setOnClickListener(v -> moveDevice(device, -1));
      b.moveDownBtn.setOnClickListener(v -> moveDevice(device, 1));
    }

    b.statsStrip.setVisibility(sortMode ? View.GONE : View.VISIBLE);
    b.quickActions.setVisibility(sortMode ? View.GONE : View.VISIBLE);
    UiButtons.applyContainerStyle(b.btnMirror, UiButtons.QUICK_PRIMARY);
    UiButtons.applyContainerStyle(b.btnExtend, UiButtons.QUICK);
    b.btnMirrorLabel.setTextColor(UiTheme.primaryText(ctx));
    b.btnExtendLabel.setTextColor(UiTheme.text(ctx));
    b.btnMirrorIcon.setColorFilter(UiTheme.primaryText(ctx));
    b.btnExtendIcon.setColorFilter(UiTheme.textSecondary(ctx));

    b.btnMirror.setOnClickListener(v -> launchMode(device, CastMode.MIRROR));
    // 桌面投屏按钮与整张卡片共用同一个点击事件：优先打开已存在的桌面投屏会话，没有则新建
    b.btnExtend.setOnClickListener(v -> onDeviceCardClick(device));

    // 「桌面投屏」按钮图标：全屏配置保持默认图标，窗口配置换成窗口图标
    b.btnExtendIcon.setImageResource(device.changeToFullOnConnect ? R.drawable.ui_ic_apps : R.drawable.ui_ic_small_win);
    b.btnExtendIcon.setColorFilter(UiTheme.textSecondary(ctx));
  }

  // 只展示配置数值：优先取配置的宽高与 PPI，配置留空回退本机默认值；跟随本机用独立手机小图标标记并垂直居中
  private void bindResolutionPpiColumn(Device device, Context ctx, ItemDevicesItemBinding b) {
    android.util.DisplayMetrics dm = PublicTools.getScreenSize();
    int dpi = device.ppi > 0 ? device.ppi : dm.densityDpi;
    boolean hasCustomSize = device.customResolutionOnConnect
      && device.customResolutionWidth > 0 && device.customResolutionHeight > 0 && !device.dragResize;
    int w = device.customResolutionWidth > 0 ? device.customResolutionWidth : dm.widthPixels;
    int h = device.customResolutionHeight > 0 ? device.customResolutionHeight : dm.heightPixels;
    b.resValueText.setText(w + "×" + h + " · " + dpi);
    b.resFollowIcon.setVisibility(hasCustomSize ? View.GONE : View.VISIBLE);
    if (!hasCustomSize) {
      String followText = ctx.getString(R.string.ui_card_follow_host);
      b.resFollowIcon.setColorFilter(UiTheme.primaryText(ctx));
      b.resValueText.setContentDescription(w + "×" + h + "，" + dpi + "，" + followText);
      b.resValueText.setOnLongClickListener(v -> {
        Toast.makeText(ctx, followText, Toast.LENGTH_SHORT).show();
        return true;
      });
    } else {
      b.resValueText.setContentDescription(null);
      b.resValueText.setOnLongClickListener(null);
    }
  }

  /** 卡片/桌面投屏按钮共用点击事件：默认优先打开已存在的桌面投屏链接，没有则新建。 */
  private void onDeviceCardClick(Device device) {
    if (sortMode) return;
    openDesktopCast(device);
  }

  /** 桌面投屏入口：优先恢复已有桌面会话；新建会话时优先接管一块空闲扩展屏，没有空闲再新建扩展屏。 */
  private void openDesktopCast(Device device) {
    Device fresh = AppData.dbHelper.getByUUID(device.uuid);
    boolean openFull = fresh != null ? fresh.changeToFullOnConnect : device.changeToFullOnConnect;
    String originUuid = device.getOriginUuid();
    String existingSu = Client.findLauncherSessionUuid(originUuid);
    top.saymzx.easycontrol.app.client.tools.ClientController existingCc =
      existingSu != null ? Client.getClientController(existingSu) : null;

    if (openFull) {
      // 配置开启「默认全屏启动」：已有小窗/Mini 会话则走原生恢复全屏（抓过渡帧 + 隐藏小窗 + 复用同一会话）
      if (existingCc != null && existingCc.viewMode != 3) {
        existingCc.handleAction("changeToFull", null, 0);
        return;
      }
    } else if (existingCc != null) {
      existingCc.handleAction("changeToSmall", null, 0);
      return;
    }
    openDesktopCastPreferIdleVd(device);
  }

  // 新建桌面投屏会话前查询空闲的 holder 驻留扩展屏：有空闲则传入其 holderKey 直接复用，否则生成新 key 新建扩展屏
  private void openDesktopCastPreferIdleVd(Device device) {
    UiProgressDialog loading = new UiProgressDialog(activity, activity.getString(R.string.loading_text))
      .setIndeterminate(activity.getString(R.string.ui_vd_mgr_loading));
    loading.show();
    final Device dev = device;
    new Thread(() -> {
      // 按目标分辨率/PPI 挑空闲驻留屏：只复用宽、高、PPI 完全匹配的屏，不一致直接跳过（不原地 resize）
      android.util.DisplayMetrics dm = PublicTools.getScreenSize();
      boolean custom = dev.customResolutionOnConnect && dev.customResolutionWidth > 0 && dev.customResolutionHeight > 0;
      int targetW = custom ? dev.customResolutionWidth : dm.widthPixels;
      int targetH = custom ? dev.customResolutionHeight : dm.heightPixels;
      int targetDpi = dev.ppi > 0 ? dev.ppi : dm.densityDpi;
      String idleKey = top.saymzx.easycontrol.app.scrcpy.VdHolderManager.findIdleHolderKey(dev, targetW, targetH, targetDpi);
      AppData.uiHandler.post(() -> {
        try { loading.dismiss(); } catch (Exception ignored) { }
        if (activity.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) return;
        String chosenKey = idleKey != null && !idleKey.isEmpty() ? idleKey
          : top.saymzx.easycontrol.app.scrcpy.VdHolderManager.LAUNCHER_VD_KEY
            + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        launchDesktopCastOnVd(activity, dev, chosenKey, false);
      });
    }, "lc-pick-idle-vd").start();
  }

  /**
   * 指定 holder 驻留扩展屏（holderKey）直接开始桌面投屏；供扩展屏管理「开始桌面投屏」与首页空闲复用共用。
   * forceNewSession=true 时不复用本机已有桌面会话，强制在指定屏上新建独立会话。
   */
  public static void launchDesktopCastOnVd(Activity activity, Device device, String launcherVdKey, boolean forceNewSession) {
    if (activity == null || device == null) return;
    Device fresh = AppData.dbHelper.getByUUID(device.uuid);
    boolean openFull = fresh != null ? fresh.changeToFullOnConnect : device.changeToFullOnConnect;
    if (openFull) {
      Intent intent = new Intent(activity, RemoteLauncherActivity.class);
      intent.putExtra("uuid", device.uuid);
      if (forceNewSession) intent.putExtra("forceNewSession", true);
      if (launcherVdKey != null && !launcherVdKey.isEmpty()) intent.putExtra("launcherVdKey", launcherVdKey);
      activity.startActivity(intent);
      return;
    }
    launchDesktopCastSmall(activity, device, launcherVdKey);
  }

  /** 直接进入本机已在使用的扩展屏投屏页（复用现有会话，不新建流）。 */
  public static void enterExistingVdCast(Activity activity, Device device, int displayId) {
    if (activity == null || device == null || displayId <= 0) return;
    String su = top.saymzx.easycontrol.app.client.Client.findLauncherSessionUuidForDisplay(device.getOriginUuid(), displayId);
    if (su != null) {
      top.saymzx.easycontrol.app.client.tools.ClientController cc =
        top.saymzx.easycontrol.app.client.Client.getClientController(su);
      if (cc != null) {
        cc.handleAction("changeToFull", null, 0);
        return;
      }
    }
    Intent intent = new Intent(activity, RemoteLauncherActivity.class);
    intent.putExtra("uuid", device.uuid);
    intent.putExtra("reuseVdDisplayId", displayId);
    activity.startActivity(intent);
  }

  /**
   * 强制接管已有驻留扩展屏并直接打开投屏页：调用方需先结束占用该屏的旧流；
   * 新会话通过 takeoverVdDisplayId 直接镜像原 display_id，不重建 holder/虚拟屏、不改尺寸与 PPI、不重启屏上应用。
   */
  public static void launchTakeoverVdCast(Activity activity, Device device, String launcherVdKey, int displayId) {
    if (activity == null || device == null || displayId <= 0) return;
    Intent intent = new Intent(activity, RemoteLauncherActivity.class);
    intent.putExtra("uuid", device.uuid);
    intent.putExtra("forceNewSession", true);
    if (launcherVdKey != null && !launcherVdKey.isEmpty()) intent.putExtra("launcherVdKey", launcherVdKey);
    intent.putExtra("takeoverVdDisplayId", displayId);
    activity.startActivity(intent);
  }

  /** 强制新建一个全新的桌面投屏会话（不恢复已有会话/窗口形态），供三点菜单「新建桌面投屏」使用。 */
  private void openNewDesktopCast(Device device) {
    Device fresh = AppData.dbHelper.getByUUID(device.uuid);
    boolean openFull = fresh != null ? fresh.changeToFullOnConnect : device.changeToFullOnConnect;
    String newKey = top.saymzx.easycontrol.app.scrcpy.VdHolderManager.LAUNCHER_VD_KEY
      + "_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    if (openFull) {
      Intent intent = new Intent(activity, RemoteLauncherActivity.class);
      intent.putExtra("uuid", device.uuid);
      intent.putExtra("forceNewSession", true);
      intent.putExtra("launcherVdKey", newKey);
      activity.startActivity(intent);
      return;
    }
    openDesktopCastInSmallWindow(device, newKey);
  }

  // 小窗形态桌面投屏：Android < 10（SDK < 29）不支持扩展屏输入与画面，直接进本地列表小窗且不创建虚拟屏会话。
  // SDK 缓存未命中时先异步查一次 SDK 再决定是否建会话，避免低版本首点误入虚拟屏流程卡死。
  private void openDesktopCastInSmallWindow(Device device, String launcherVdKey) {
    launchDesktopCastSmall(activity, device, launcherVdKey);
  }

  private static void launchDesktopCastSmall(Activity activity, Device device, String launcherVdKey) {
    Integer cachedSdk = LauncherBridge.getCachedRemoteSdk(device);
    if (cachedSdk != null) {
      startDesktopCastSmallInternal(activity, device, launcherVdKey, cachedSdk > 0 && cachedSdk < 29);
      return;
    }
    LauncherBridge.queryRemoteSdk(device, sdk ->
      startDesktopCastSmallInternal(activity, device, launcherVdKey, sdk > 0 && sdk < 29));
  }

  private static void startDesktopCastSmallInternal(Activity activity, Device device, String launcherVdKey, boolean lowSdk) {
    Device d = device.clone(UUID.randomUUID().toString());
    d.ephemeral = true;
    d.castMode = CastMode.EXTEND;
    d.launcherHosted = true;
    d.startApp = "";
    d.showNavBarOnConnect = true;
    d.dragResize = false;
    d.changeToFullOnConnect = false;
    d.changeResolutionOnRunning = false;
    d.launcherOpenInSmall = true;
    d.launcherVdKey = launcherVdKey;
    top.saymzx.easycontrol.app.client.view.SmallView.openBootstrapWindow(d, lowSdk);
    if (lowSdk) return; // 不支持虚拟屏：只开本地列表小窗不建虚拟屏，点 APP 时弹框提示
    Client.startDevice(d, null, activity);
  }

  private void moveDevice(Device target, int delta) {
    int idx = -1;
    for (int i = 0; i < AdbTools.devicesList.size(); i++) {
      if (AdbTools.devicesList.get(i).uuid.equals(target.uuid)) { idx = i; break; }
    }
    int next = idx + delta;
    if (idx < 0 || next < 0 || next >= AdbTools.devicesList.size()) return;
    Device other = AdbTools.devicesList.get(next);
    AdbTools.devicesList.set(next, target);
    AdbTools.devicesList.set(idx, other);
    AppData.dbHelper.updateSortOrder(AdbTools.devicesList);
    notifyDataSetChanged();
  }

  @Override
  public int getItemCount() {
    rebuildDisplayList();
    return displayList.size();
  }

  private RecyclerView attachedRecyclerView;
  private RecyclerView.ItemDecoration currentItemDecoration;
  private int currentSpanCount = -1;

  public void attachToRecyclerView(RecyclerView recyclerView) {
    attachedRecyclerView = recyclerView;
    applyGridLayout(recyclerView);

    itemTouchHelper = new ItemTouchHelper(new ItemTouchHelper.Callback() {
      @Override
      public int getMovementFlags(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        if (!sortMode) return 0;
        int dirs = (currentSpanCount > 1)
          ? (ItemTouchHelper.UP | ItemTouchHelper.DOWN | ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT)
          : (ItemTouchHelper.UP | ItemTouchHelper.DOWN);
        return makeMovementFlags(dirs, 0);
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

  public void applyGridLayout(RecyclerView recyclerView) {
    if (recyclerView == null) return;
    attachedRecyclerView = recyclerView;
    computeAndApply(recyclerView);
    recyclerView.post(() -> computeAndApply(recyclerView));
  }

  private void computeAndApply(RecyclerView rv) {
    android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
    int availPx = rv.getWidth() - rv.getPaddingLeft() - rv.getPaddingRight();
    int cfgWidthPx = (int) (activity.getResources().getConfiguration().screenWidthDp * dm.density);
    if (availPx <= 0 || cfgWidthPx - availPx > dm.density * 40) {
      availPx = cfgWidthPx - UiTheme.dp(activity, 32f);
    }
    int cardMinPx = UiTheme.dp(activity, 330f);
    int spanCount = Math.max(1, Math.min(4, availPx / Math.max(1, cardMinPx)));

    androidx.recyclerview.widget.RecyclerView.LayoutManager lm = rv.getLayoutManager();
    if (!(lm instanceof GridLayoutManager) || currentSpanCount != spanCount) {
      rv.setLayoutManager(new GridLayoutManager(activity, spanCount));
      currentSpanCount = spanCount;
      if (currentItemDecoration != null) rv.removeItemDecoration(currentItemDecoration);
      final int gapPx = UiTheme.dp(activity, 12f);
      currentItemDecoration = new RecyclerView.ItemDecoration() {
        @Override
        public void getItemOffsets(@NonNull Rect outRect, @NonNull View view, @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
          int pos = parent.getChildAdapterPosition(view);
          if (pos < 0) return;
          outRect.bottom = gapPx;
          if (spanCount > 1) {
            GridLayoutManager.LayoutParams glp = (GridLayoutManager.LayoutParams) view.getLayoutParams();
            int spanIndex = glp.getSpanIndex();
            outRect.left = (spanIndex * gapPx) / spanCount;
            outRect.right = gapPx - ((spanIndex + 1) * gapPx) / spanCount;
          }
        }
      };
      rv.addItemDecoration(currentItemDecoration);
    }
  }

  // ===== 直投启动 =====

  public void launchMode(Device source, int mode) {
    if (mode == CastMode.MIRROR) {
      // 主页「镜像」链接只保留一条镜像视频流：后台已有该设备的镜像会话时直接打开现有会话，不重复建流
      String existingUuid = findExistingMirrorSessionUuid(source.getOriginUuid());
      if (existingUuid != null) {
        Client.sendAction(existingUuid, "changeToFull", null, 0);
        return;
      }
    }
    Device base = AppData.dbHelper.getByUUID(source.uuid);
    if (base == null) base = source;
    Device d = base.clone(UUID.randomUUID().toString());
    d.ephemeral = true;
    d.castMode = mode;
    d.startApp = "";
    Client.startDevice(d, null, activity);
  }

  /** 查找同一被控设备（originUuid）已在运行的纯镜像会话（排除桌面投屏与控制台托管会话），无则返回 null。 */
  private String findExistingMirrorSessionUuid(String originUuid) {
    if (originUuid == null) return null;
    for (String instanceUuid : Client.getActiveInstanceUuids()) {
      Device inst = Client.getDevice(instanceUuid);
      if (inst == null || inst.launcherHosted || inst.consoleHosted) continue;
      if (inst.castMode == CastMode.MIRROR && originUuid.equals(inst.getOriginUuid())) return instanceUuid;
    }
    return null;
  }

  // ===== 长按/更多菜单 =====

  public void showDeviceMenu(Device device) {
    UiBottomSheetDialog sheet = new UiBottomSheetDialog(activity, false)
      .setTitle(device.name)
      .setSubtitle(device.isNetworkDevice() ? device.address + ":" + device.adbPort : device.address);
    android.widget.LinearLayout rows = new android.widget.LinearLayout(activity);
    rows.setOrientation(android.widget.LinearLayout.VERTICAL);
    UiMenuRows.addAction(rows, R.drawable.ui_ic_extend, false, activity.getString(R.string.ui_action_new_desktop_cast), null,
      false, true, () -> { sheet.dismiss(); openNewDesktopCast(device); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_extend, false, activity.getString(R.string.ui_vd_mgr_btn), null,
      false, true, () -> { sheet.dismiss(); VdManagerDialog.show(activity, device); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_edit, false, activity.getString(R.string.ui_action_edit), null,
      false, true, () -> {
        sheet.dismiss();
        Intent intent = new Intent(activity, DeviceDetailActivity.class);
        intent.putExtra("uuid", device.uuid);
        activity.startActivity(intent);
      });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_send, false, activity.getString(R.string.ui_action_send_file), null,
      false, true, () -> { sheet.dismiss(); launchFilePicker(device); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_upload, false, activity.getString(R.string.device_install_apk), null,
      false, true, () -> { sheet.dismiss(); RemoteAppAdmin.showInstallSourceSheet(activity, device, null); });
    UiMenuRows.addAction(rows, R.drawable.ui_ic_apps, false, activity.getString(R.string.ui_resident_apps_manage), null,
      false, true, () -> { sheet.dismiss(); RemoteAppAdmin.showResidentManagerSheet(activity, device); });
    if (device.isLinkDevice()) {
      UiMenuRows.addAction(rows, R.drawable.ui_ic_wifi, false, activity.getString(R.string.ui_action_enable_wireless), null,
        false, false, () -> { sheet.dismiss(); restartWireless(device); });
    }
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

  public void launchFilePicker(Device device) {
    sendFileDevice = device;
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.setType("*/*");
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
    activity.startActivityForResult(intent, REQUEST_PUSH_FILE);
  }

  public boolean handleActivityResult(int requestCode, int resultCode, Intent data) {
    if (RemoteAppAdmin.handleActivityResult(activity, requestCode, resultCode, data)) return true;
    if (requestCode != REQUEST_PUSH_FILE) return false;
    if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return true;
    Uri uri = data.getData();
    String fileName = "easycontrol_push_file";
    long fileSize = -1L;
    try (Cursor cursor = activity.getContentResolver().query(uri, null, null, null, null)) {
      if (cursor != null && cursor.moveToFirst()) {
        int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
        if (nameIndex >= 0 && cursor.getString(nameIndex) != null) fileName = cursor.getString(nameIndex);
        int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
        if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) fileSize = cursor.getLong(sizeIndex);
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (fileSize <= 0) {
      android.content.res.AssetFileDescriptor afd = null;
      try {
        afd = activity.getContentResolver().openAssetFileDescriptor(uri, "r");
        if (afd != null && afd.getLength() > 0) fileSize = afd.getLength();
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      finally { if (afd != null) try { afd.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
    }
    try {
      InputStream is = activity.getContentResolver().openInputStream(uri);
      pushFile(is, fileName, fileSize);
    } catch (Exception e) {
      Toast.makeText(activity, R.string.toast_fail, Toast.LENGTH_SHORT).show();
    }
    return true;
  }

  public void pushFile(InputStream inputStream, String fileName, long totalBytes) {
    if (inputStream == null || sendFileDevice == null) return;
    if (pushProgress != null) { try { pushProgress.dismiss(); } catch (Exception ignored) {} }
    final UiProgressDialog dialog = new UiProgressDialog(activity, activity.getString(R.string.ui_send_progress_title));
    pushProgress = dialog;
    final long total = totalBytes > 0 ? totalBytes : -1L;
    dialog.setProgress(0, CacheManager.formatProgress(0, total)).show();
    final int[] lastPct = {-1};
    AdbTools.pushFile(sendFileDevice, inputStream, fileName, total, (doneBytes, totalLen) -> {
      int pct = CacheManager.progressPercent(doneBytes, totalLen);
      if (totalLen > 0 && pct == lastPct[0]) return;
      lastPct[0] = pct;
      AppData.uiHandler.post(() -> {
        if (pushProgress != dialog) return;
        dialog.setProgress(pct, CacheManager.formatProgress(doneBytes, totalLen));
      });
    }, error -> {
      if (pushProgress == dialog) pushProgress = null;
      dialog.dismiss();
      if (error == null || error.isEmpty()) {
        Toast.makeText(activity, R.string.toast_success, Toast.LENGTH_SHORT).show();
      } else {
        UiBottomSheetDialog.showErrorDialog(activity, activity.getString(R.string.ui_file_send_failed_title), error);
      }
    });
  }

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
    refreshReachability(false);
    notifyDataSetChanged();
    if (onDataChangedListener != null) onDataChangedListener.run();
  }
}
