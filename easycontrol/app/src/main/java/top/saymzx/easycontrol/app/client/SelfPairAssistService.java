package top.saymzx.easycontrol.app.client;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import top.saymzx.easycontrol.app.MainActivity;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.AdbSelfPair;
import top.saymzx.easycontrol.app.adb.AdbWirelessPair;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppLog;
import top.saymzx.easycontrol.app.helper.DbHelper;
import top.saymzx.easycontrol.app.helper.MyBroadcastReceiver;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.ui.UiButtons;
import top.saymzx.easycontrol.app.ui.UiTheme;

/**
 * 本机无线调试「设置页内配对」悬浮引导服务。
 * 轻控退到后台后，配对弹窗始终在系统设置前台；由 TYPE_APPLICATION_OVERLAY（FLAG_NOT_FOCUSABLE）
 * 承载配对码展示与自带数字键盘，用户无需切回轻控即可输入、纠错和重试。
 */
public class SelfPairAssistService extends Service {
  public static final String ACTION_START = "top.saymzx.easycontrol.app.action.SELF_PAIR_START";
  public static final String ACTION_CANCEL = "top.saymzx.easycontrol.app.action.SELF_PAIR_CANCEL";

  private static final String CHANNEL_ID = "self_pair_assist";
  private static final int NOTIF_ID = 1012;
  private static final int MODE_WAIT = 0;
  private static final int MODE_CODE = 1;
  private static final int MODE_PROGRESS = 2;
  private static final int MODE_PORT = 3;
  private static final long IDLE_TIMEOUT_MS = 5 * 60 * 1000L;

  private static volatile boolean running = false;

  public static boolean isRunning() { return running; }

  public static void start(Context context) {
    Intent it = new Intent(context, SelfPairAssistService.class);
    it.setAction(ACTION_START);
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(it);
      else context.startService(it);
    } catch (Exception e) {
      AppLog.w("SelfPairAssist", "start service failed", e);
    }
  }

  public static void cancel(Context context, boolean returnToApp) {
    Intent it = new Intent(context, SelfPairAssistService.class);
    it.setAction(ACTION_CANCEL);
    it.putExtra("returnToApp", returnToApp);
    try { context.startService(it); } catch (Exception e) { AppLog.w("SelfPairAssist", "cancel failed", e); }
  }

  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private Context uiCtx;
  private WindowManager wm;
  private LinearLayout overlayCard;
  private boolean viewAttached = false;

  private NsdManager nsdManager;
  private NsdManager.DiscoveryListener pairListener;
  private NsdManager.DiscoveryListener connectListener;
  private WifiManager.MulticastLock multicastLock;
  private PowerManager.WakeLock wakeLock;
  private WifiManager.WifiLock wifiLock;

  private final Set<String> localIps = new HashSet<>();
  private final Set<String> pairServiceNames = new HashSet<>();
  private final Set<String> connectServiceNames = new HashSet<>();
  private final CopyOnWriteArrayList<Integer> mdnsConnectPorts = new CopyOnWriteArrayList<>();
  private String pairIp;
  private Integer pairPort;
  private String activePairKey = "";

  private int mode = MODE_WAIT;
  private String code = "";
  private String portDigits = "";
  private String errorMsg = null;
  private String statusHint = null;
  private int progressPct = 0;
  private boolean[] cancelFlag = new boolean[]{false};
  private long lastActiveTs = System.currentTimeMillis();

  private final Runnable ticker = new Runnable() {
    @Override public void run() {
      if (!running || mode == MODE_PROGRESS) return;
      refreshLocalIps();
      if (System.currentTimeMillis() - lastActiveTs > IDLE_TIMEOUT_MS) {
        stopEverything(false);
        return;
      }
      mainHandler.postDelayed(this, 3000L);
    }
  };

  @Override public IBinder onBind(Intent intent) { return null; }

  @Override public void onCreate() {
    super.onCreate();
    ensureAppData();
    uiCtx = UiTheme.wrapContext(getApplicationContext());
    wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
  }

  private void ensureAppData() {
    Context app = getApplicationContext();
    if (AppData.applicationContext == null) AppData.applicationContext = app;
    if (AppData.uiHandler == null) AppData.uiHandler = mainHandler;
    if (AppData.dbHelper == null) AppData.dbHelper = new DbHelper(app);
    if (AppData.keyPair == null) {
      try { AppData.keyPair = PublicTools.readAdbKeyPair(); }
      catch (Throwable t) { AppLog.w("SelfPairAssist", "read keypair failed", t); }
    }
  }

  @Override public int onStartCommand(Intent intent, int flags, int startId) {
    String action = intent != null ? intent.getAction() : ACTION_START;
    if (ACTION_CANCEL.equals(action)) {
      boolean ret = intent.getBooleanExtra("returnToApp", false);
      stopEverything(ret);
      return START_NOT_STICKY;
    }

    if (!Settings.canDrawOverlays(this)) {
      stopSelf();
      return START_NOT_STICKY;
    }
    startForegroundInternal();

    if (running) {
      // 已在运行：仅重新挂起悬浮窗（不重置当前已输入内容），由前台 MainActivity 负责打开系统页
      attachOverlayIfNeeded();
      return START_NOT_STICKY;
    }

    running = true;
    cancelFlag = new boolean[]{false};
    mode = MODE_WAIT;
    code = "";
    portDigits = "";
    errorMsg = null;
    statusHint = null;
    progressPct = 0;
    activePairKey = "";
    pairIp = null;
    pairPort = null;
    mdnsConnectPorts.clear();
    lastActiveTs = System.currentTimeMillis();

    acquireLocks();
    startNsdDiscovery();
    refreshLocalIps();
    attachOverlayIfNeeded();
    renderOverlay();
    mainHandler.postDelayed(ticker, 3000L);
    return START_NOT_STICKY;
  }

  private void startForegroundInternal() {
    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
      NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
        getString(R.string.self_pair_channel_name), NotificationManager.IMPORTANCE_LOW);
      nm.createNotificationChannel(ch);
    }
    Intent open = new Intent(this, MainActivity.class);
    open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    PendingIntent pi = PendingIntent.getActivity(this, 0, open,
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE : PendingIntent.FLAG_UPDATE_CURRENT);
    Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
    Notification n = b.setSmallIcon(R.drawable.ic_stat_keepalive)
      .setContentTitle(getString(R.string.self_pair_notif_title))
      .setContentText(getString(R.string.self_pair_notif_text))
      .setContentIntent(pi)
      .setOngoing(true)
      .build();
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    else startForeground(NOTIF_ID, n);
  }

  private void acquireLocks() {
    try {
      PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
      if (pm != null) {
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "litecontrol:self_pair");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire(6 * 60 * 1000L);
      }
    } catch (Exception e) { AppLog.ignored(e); }
    try {
      WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
      if (wm != null) {
        wifiLock = wm.createWifiLock(Build.VERSION.SDK_INT >= 18 ? WifiManager.WIFI_MODE_FULL_HIGH_PERF : WifiManager.WIFI_MODE_FULL, "litecontrol:self_pair");
        wifiLock.setReferenceCounted(false);
        wifiLock.acquire();
        WifiManager.MulticastLock ml = wm.createMulticastLock("litecontrol:self_pair_mdns");
        ml.setReferenceCounted(false);
        ml.acquire();
        multicastLock = ml;
      }
    } catch (Exception e) { AppLog.ignored(e); }
  }

  private void releaseLocks() {
    try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
    try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Exception ignored) {}
    try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Exception ignored) {}
    wakeLock = null;
    wifiLock = null;
    multicastLock = null;
  }

  private void refreshLocalIps() {
    try {
      ArrayList<String> ips = PublicTools.getLocalIp().first;
      synchronized (localIps) {
        localIps.clear();
        localIps.add("127.0.0.1");
        if (ips != null) localIps.addAll(ips);
      }
    } catch (Exception ignored) {}
  }

  private boolean isLocalIp(String ip) {
    if (ip == null) return false;
    synchronized (localIps) { return localIps.contains(ip); }
  }

  private void startNsdDiscovery() {
    nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
    if (nsdManager == null) return;
    pairListener = newDiscoveryListener(true);
    connectListener = newDiscoveryListener(false);
    try { nsdManager.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, pairListener); }
    catch (Exception e) { AppLog.w("SelfPairAssist", "discover pair failed", e); }
    try { nsdManager.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, connectListener); }
    catch (Exception e) { AppLog.w("SelfPairAssist", "discover connect failed", e); }
  }

  private void stopNsdDiscovery() {
    if (nsdManager == null) return;
    try { if (pairListener != null) nsdManager.stopServiceDiscovery(pairListener); } catch (Exception ignored) {}
    try { if (connectListener != null) nsdManager.stopServiceDiscovery(connectListener); } catch (Exception ignored) {}
    pairListener = null;
    connectListener = null;
  }

  private NsdManager.DiscoveryListener newDiscoveryListener(final boolean isPair) {
    return new NsdManager.DiscoveryListener() {
      @Override public void onDiscoveryStarted(String serviceType) {}
      @Override public void onDiscoveryStopped(String serviceType) {}
      @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {}
      @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}

      @Override public void onServiceFound(NsdServiceInfo service) {
        final String svcName = service.getServiceName();
        synchronized (SelfPairAssistService.this) {
          if (isPair) pairServiceNames.add(svcName);
          else connectServiceNames.add(svcName);
        }
        try {
          nsdManager.resolveService(service, new NsdManager.ResolveListener() {
            @Override public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {}
            @Override public void onServiceResolved(NsdServiceInfo info) {
              mainHandler.post(() -> handleResolved(isPair, info));
            }
          });
        } catch (Exception e) { AppLog.ignored(e); }
      }

      @Override public void onServiceLost(NsdServiceInfo service) {
        mainHandler.post(() -> {
          boolean changed = false;
          synchronized (SelfPairAssistService.this) {
            if (isPair) {
              pairServiceNames.remove(service.getServiceName());
              if (pairServiceNames.isEmpty() && pairPort != null) {
                pairIp = null; pairPort = null; changed = true;
              }
            } else {
              connectServiceNames.remove(service.getServiceName());
            }
          }
          if (changed) evaluateMdnsState();
        });
      }
    };
  }

  private void handleResolved(boolean isPair, NsdServiceInfo info) {
    if (!running) return;
    try {
      String host = null;
      InetAddress addr = info.getHost();
      if (addr instanceof Inet4Address) host = addr.getHostAddress();
      else if (addr != null) {
        String s = addr.getHostAddress();
        if (s != null && !s.contains("%")) host = s;
      }
      int port = info.getPort();
      if (host == null || port <= 0 || !isLocalIp(host)) return; // 只认领本机服务，忽略局域网其它手机
      synchronized (SelfPairAssistService.this) {
        if (isPair) {
          pairIp = host;
          pairPort = port;
        } else {
          if (!mdnsConnectPorts.contains(port)) mdnsConnectPorts.add(port);
        }
      }
      evaluateMdnsState();
    } catch (Exception e) { AppLog.ignored(e); }
  }

  private synchronized void evaluateMdnsState() {
    if (!running || mode == MODE_PROGRESS) return;
    lastActiveTs = System.currentTimeMillis();
    String key = pairIp != null && pairPort != null ? pairIp + ":" + pairPort : "";
    if (!key.isEmpty()) {
      if (!key.equals(activePairKey)) {
        activePairKey = key;
        code = "";
        errorMsg = null;
        statusHint = null;
      }
      if (mode == MODE_WAIT) mode = MODE_CODE;
    } else {
      activePairKey = "";
      if (mode == MODE_CODE) {
        mode = MODE_WAIT;
        code = "";
        errorMsg = null;
        statusHint = null;
      }
    }
    renderOverlay();
  }

  public static void openWirelessSettings(Context context) {
    try {
      Intent direct = new Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS");
      direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      if (direct.resolveActivity(context.getPackageManager()) != null) {
        context.startActivity(direct);
        return;
      }
    } catch (Exception e) { AppLog.ignored(e); }
    try {
      Intent dev = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
      dev.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      context.startActivity(dev);
    } catch (Exception e) { AppLog.w("SelfPairAssist", "open dev settings failed", e); }
  }

  private void attachOverlayIfNeeded() {
    if (viewAttached || wm == null) return;
    try {
      overlayCard = new LinearLayout(uiCtx);
      overlayCard.setOrientation(LinearLayout.VERTICAL);
      int r = UiTheme.dp(uiCtx, 20f);
      overlayCard.setBackground(UiTheme.roundStroke(UiTheme.elevated(uiCtx), r,
        UiTheme.divider(uiCtx), UiTheme.strokePx(uiCtx, 1f)));
      overlayCard.setPadding(UiTheme.dp(uiCtx, 13f), UiTheme.dp(uiCtx, 12f), UiTheme.dp(uiCtx, 13f), UiTheme.dp(uiCtx, 12f));
      if (Build.VERSION.SDK_INT >= 21) overlayCard.setElevation(UiTheme.dp(uiCtx, 10f));

      int screenW = getResources().getDisplayMetrics().widthPixels;
      WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
      lp.type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
      lp.format = PixelFormat.TRANSLUCENT;
      lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
      lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
      lp.width = Math.min(screenW - UiTheme.dp(uiCtx, 20f), UiTheme.dp(uiCtx, 420f));
      lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
      lp.y = UiTheme.dp(uiCtx, 18f);
      lp.windowAnimations = 0;
      wm.addView(overlayCard, lp);
      viewAttached = true;
    } catch (Exception e) {
      AppLog.w("SelfPairAssist", "attach overlay failed", e);
      stopEverything(false);
    }
  }

  private void detachOverlay() {
    if (viewAttached && overlayCard != null && wm != null) {
      try { wm.removeViewImmediate(overlayCard); } catch (Exception ignored) {}
    }
    viewAttached = false;
    overlayCard = null;
  }

  private void renderOverlay() {
    if (!viewAttached || overlayCard == null) return;
    try {
      overlayCard.removeAllViews();
      if (mode == MODE_CODE) renderCodeMode();
      else if (mode == MODE_PROGRESS) renderProgressMode();
      else if (mode == MODE_PORT) renderPortMode();
      else renderWaitMode();
      overlayCard.post(() -> {
        if (viewAttached && overlayCard != null) {
          try { wm.updateViewLayout(overlayCard, overlayCard.getLayoutParams()); } catch (Exception ignored) {}
        }
      });
    } catch (Exception e) { AppLog.w("SelfPairAssist", "render overlay failed", e); }
  }

  private LinearLayout buildHeader(String title, String pillText, int pillStyle, boolean closeable) {
    Context c = uiCtx;
    LinearLayout row = new LinearLayout(c);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);

    TextView badge = new TextView(c);
    badge.setText("轻");
    badge.setTextSize(11f);
    badge.setTypeface(Typeface.DEFAULT_BOLD);
    badge.setGravity(Gravity.CENTER);
    badge.setTextColor(UiTheme.primaryText(c));
    badge.setBackground(UiTheme.round(UiTheme.primarySoft(c), UiTheme.dp(c, 8f)));
    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(UiTheme.dp(c, 26f), UiTheme.dp(c, 26f));
    bLp.setMarginEnd(UiTheme.dp(c, 8f));
    row.addView(badge, bLp);

    TextView t = new TextView(c);
    t.setText(title);
    t.setTextSize(13.5f);
    t.setTypeface(Typeface.DEFAULT_BOLD);
    t.setTextColor(UiTheme.text(c));
    t.setSingleLine(true);
    row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    if (pillText != null) {
      TextView pill = new TextView(c);
      pill.setText(pillText);
      pill.setTextSize(10.5f);
      pill.setTypeface(Typeface.DEFAULT_BOLD);
      pill.setSingleLine(true);
      int bg = pillStyle == 1 ? UiTheme.successSoft(c) : pillStyle == 2 ? UiTheme.errorSoft(c) : pillStyle == 3 ? UiTheme.warningSoft(c) : UiTheme.primarySoft(c);
      int fg = pillStyle == 1 ? UiTheme.success(c) : pillStyle == 2 ? UiTheme.error(c) : pillStyle == 3 ? UiTheme.warning(c) : UiTheme.primaryText(c);
      pill.setTextColor(fg);
      pill.setBackground(UiTheme.round(bg, UiTheme.dp(c, 999f)));
      int ph = UiTheme.dp(c, 8f);
      pill.setPadding(ph, UiTheme.dp(c, 3f), ph, UiTheme.dp(c, 3f));
      LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      pLp.setMarginEnd(UiTheme.dp(c, 6f));
      row.addView(pill, pLp);
    }

    if (closeable) {
      TextView x = new TextView(c);
      x.setText("✕");
      x.setTextSize(13f);
      x.setGravity(Gravity.CENTER);
      x.setTextColor(UiTheme.textSecondary(c));
      x.setBackground(UiTheme.ripple(UiTheme.surfaceSubtle(c), UiTheme.dp(c, 999f), UiTheme.color(c, R.color.ui_ripple_neutral)));
      LinearLayout.LayoutParams xLp = new LinearLayout.LayoutParams(UiTheme.dp(c, 28f), UiTheme.dp(c, 28f));
      x.setLayoutParams(xLp);
      x.setOnClickListener(v -> {
        lastActiveTs = System.currentTimeMillis();
        stopEverything(true);
      });
      row.addView(x);
    }
    return row;
  }

  private void renderWaitMode() {
    Context c = uiCtx;
    boolean wifiOn = !mdnsConnectPorts.isEmpty();
    overlayCard.addView(buildHeader(getString(R.string.self_pair_title), getString(R.string.self_pair_in_settings), 0, true));

    LinearLayout box = new LinearLayout(c);
    box.setOrientation(LinearLayout.HORIZONTAL);
    box.setGravity(Gravity.CENTER_VERTICAL);
    int pad = UiTheme.dp(c, 11f);
    box.setPadding(pad, UiTheme.dp(c, 10f), pad, UiTheme.dp(c, 10f));
    box.setBackground(UiTheme.round(UiTheme.surfaceSubtle(c), UiTheme.dp(c, 12f)));

    TextView dot = new TextView(c);
    dot.setText("●");
    dot.setTextSize(12f);
    dot.setTextColor(wifiOn ? UiTheme.primary(c) : UiTheme.warning(c));
    LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    dLp.setMarginEnd(UiTheme.dp(c, 8f));
    box.addView(dot, dLp);

    TextView msg = new TextView(c);
    msg.setText(wifiOn ? R.string.self_pair_hint_pair_entry : R.string.self_pair_hint_dev_options);
    msg.setTextSize(12.5f);
    msg.setTypeface(Typeface.DEFAULT_BOLD);
    msg.setTextColor(UiTheme.text(c));
    msg.setLineSpacing(UiTheme.dp(c, 2f), 1.1f);
    box.addView(msg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    bLp.topMargin = UiTheme.dp(c, 9f);
    overlayCard.addView(box, bLp);

    TextView sub = new TextView(c);
    sub.setText(R.string.self_pair_auto_listen_note);
    sub.setTextSize(11f);
    sub.setTextColor(UiTheme.textSecondary(c));
    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    sLp.topMargin = UiTheme.dp(c, 7f);
    sLp.setMarginStart(UiTheme.dp(c, 2f));
    overlayCard.addView(sub, sLp);
  }

  private void renderCodeMode() {
    Context c = uiCtx;
    boolean ready = code.length() == 6;
    overlayCard.addView(buildHeader(getString(R.string.self_pair_code_title), getString(R.string.self_pair_dialog_alive), errorMsg != null ? 2 : 1, true));

    // 自动识别的配对地址条
    TextView addr = new TextView(c);
    addr.setText(getString(R.string.self_pair_addr_ok, pairIp, pairPort));
    addr.setTextSize(11.5f);
    addr.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    addr.setTextColor(UiTheme.success(c));
    addr.setSingleLine(true);
    addr.setBackground(UiTheme.round(UiTheme.successSoft(c), UiTheme.dp(c, 10f)));
    int ap = UiTheme.dp(c, 10f);
    addr.setPadding(ap, UiTheme.dp(c, 7f), ap, UiTheme.dp(c, 7f));
    LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    aLp.topMargin = UiTheme.dp(c, 8f);
    overlayCard.addView(addr, aLp);

    if (errorMsg != null || statusHint != null) {
      TextView err = new TextView(c);
      err.setText(errorMsg != null ? errorMsg : statusHint);
      err.setTextSize(11.5f);
      err.setTypeface(Typeface.DEFAULT_BOLD);
      err.setTextColor(errorMsg != null ? UiTheme.error(c) : UiTheme.textSecondary(c));
      err.setBackground(UiTheme.round(errorMsg != null ? UiTheme.errorSoft(c) : UiTheme.surfaceSubtle(c), UiTheme.dp(c, 9f)));
      err.setPadding(ap, UiTheme.dp(c, 6f), ap, UiTheme.dp(c, 6f));
      LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      eLp.topMargin = UiTheme.dp(c, 6f);
      overlayCard.addView(err, eLp);
    }

    LinearLayout cells = new LinearLayout(c);
    cells.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams cellsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    cellsLp.topMargin = UiTheme.dp(c, 8f);
    overlayCard.addView(cells, cellsLp);
    for (int i = 0; i < 6; i++) {
      TextView cell = new TextView(c);
      String ch = i < code.length() ? String.valueOf(code.charAt(i)) : "";
      cell.setText(ch.isEmpty() ? "·" : ch);
      cell.setTextSize(20f);
      cell.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
      cell.setGravity(Gravity.CENTER);
      cell.setTextColor(ch.isEmpty() ? UiTheme.textTertiary(c) : UiTheme.primaryText(c));
      boolean activeCell = i == code.length();
      cell.setBackground(UiTheme.roundStroke(
        activeCell ? UiTheme.primarySoft(c) : UiTheme.surfaceSubtle(c),
        UiTheme.dp(c, 10f),
        activeCell ? UiTheme.primary(c) : UiTheme.divider(c),
        UiTheme.strokePx(c, activeCell ? 1.5f : 1f)));
      LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, UiTheme.dp(c, 44f), 1f);
      if (i > 0) cLp.setMarginStart(UiTheme.dp(c, 6f));
      cells.addView(cell, cLp);
    }

    addKeypadAndSubmit(false, R.string.self_pair_submit_in_place);
  }

  private void renderPortMode() {
    Context c = uiCtx;
    int port = parsePort(portDigits);
    boolean ok = port > 0 && port <= 65535;
    overlayCard.addView(buildHeader(getString(R.string.self_pair_port_title), null, 0, true));

    TextView tip = new TextView(c);
    tip.setText(R.string.self_pair_port_tip);
    tip.setTextSize(12f);
    tip.setTextColor(UiTheme.textSecondary(c));
    tip.setLineSpacing(2f, 1.1f);
    LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    tLp.topMargin = UiTheme.dp(c, 6f);
    overlayCard.addView(tip, tLp);

    TextView box = new TextView(c);
    box.setText(portDigits.isEmpty() ? "_____" : portDigits);
    box.setTextSize(22f);
    box.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    box.setGravity(Gravity.CENTER);
    box.setLetterSpacing(0.2f);
    box.setTextColor(UiTheme.primaryText(c));
    box.setBackground(UiTheme.roundStroke(UiTheme.surfaceSubtle(c), UiTheme.dp(c, 11f), UiTheme.primaryBorder(c), UiTheme.strokePx(c, 1f)));
    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(c, 44f));
    bLp.topMargin = UiTheme.dp(c, 9f);
    overlayCard.addView(box, bLp);

    if (errorMsg != null) {
      TextView err = new TextView(c);
      err.setText(errorMsg);
      err.setTextSize(11.5f);
      err.setTextColor(UiTheme.error(c));
      LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      eLp.topMargin = UiTheme.dp(c, 6f);
      overlayCard.addView(err, eLp);
    }

    addKeypadAndSubmit(true, R.string.self_pair_port_confirm);
  }

  private void addKeypadAndSubmit(final boolean isPort, int submitLabelRes) {
    Context c = uiCtx;
    // 两行 2×6 键盘：不抢窗口焦点、不弹系统键盘
    String[][] rows = {
      {"1", "2", "3", "4", "5", "⌫"},
      {"6", "7", "8", "9", "0", "清"}
    };
    for (int r = 0; r < rows.length; r++) {
      LinearLayout row = new LinearLayout(c);
      row.setOrientation(LinearLayout.HORIZONTAL);
      LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      rLp.topMargin = UiTheme.dp(c, 7f);
      row.setLayoutParams(rLp);
      for (int i = 0; i < rows[r].length; i++) {
        final String k = rows[r][i];
        TextView key = new TextView(c);
        key.setText(k);
        key.setTextSize(k.length() == 1 && k.charAt(0) >= '0' && k.charAt(0) <= '9' ? 16f : 12f);
        key.setTypeface(Typeface.DEFAULT_BOLD);
        key.setGravity(Gravity.CENTER);
        key.setFocusable(false);
        boolean action = k.equals("⌫") || k.equals("清");
        key.setTextColor(action ? UiTheme.textSecondary(c) : UiTheme.text(c));
        key.setBackground(UiTheme.ripple(
          action ? UiTheme.surface3(c) : UiTheme.surfaceSubtle(c),
          UiTheme.dp(c, 9f), UiTheme.color(c, R.color.ui_ripple_neutral)));
        UiButtons.applyPressFeedback(key, 0.93f);
        LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(0, UiTheme.dp(c, 36f), 1f);
        if (i > 0) kLp.setMarginStart(UiTheme.dp(c, 6f));
        row.addView(key, kLp);
        key.setOnClickListener(v -> onKeyPressed(k, isPort));
      }
      overlayCard.addView(row, rLp);
    }

    final int curLen = isPort ? portDigits.length() : code.length();
    final boolean enabled = isPort ? (parsePort(portDigits) > 0) : (curLen == 6);
    TextView submit = UiButtons.create(c, getString(submitLabelRes), UiButtons.PRIMARY, null);
    submit.setFocusable(false);
    submit.setAlpha(enabled ? 1f : 0.45f);
    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(c, 44f));
    sLp.topMargin = UiTheme.dp(c, 10f);
    submit.setLayoutParams(sLp);
    submit.setOnClickListener(v -> {
      if (!enabled) return;
      lastActiveTs = System.currentTimeMillis();
      if (isPort) submitManualPort();
      else submitCode();
    });
    overlayCard.addView(submit, sLp);
  }

  private void onKeyPressed(String k, boolean isPort) {
    lastActiveTs = System.currentTimeMillis();
    if (isPort) {
      if (k.equals("⌫")) portDigits = portDigits.length() > 0 ? portDigits.substring(0, portDigits.length() - 1) : "";
      else if (k.equals("清")) portDigits = "";
      else if (portDigits.length() < 5) portDigits += k;
      errorMsg = null;
    } else {
      if (k.equals("⌫")) code = code.length() > 0 ? code.substring(0, code.length() - 1) : "";
      else if (k.equals("清")) code = "";
      else if (code.length() < 6) code += k;
      errorMsg = null;
      statusHint = null;
    }
    renderOverlay();
  }

  private static int parsePort(String s) {
    try { return Integer.parseInt(s); } catch (Exception e) { return -1; }
  }

  private void renderProgressMode() {
    Context c = uiCtx;
    overlayCard.addView(buildHeader(getString(R.string.self_pair_progress_title), progressPct + "%", 0, false));

    LinearLayout rows = new LinearLayout(c);
    rows.setOrientation(LinearLayout.VERTICAL);
    int[] thresholds = {45, 85, 100};
    int[] bases = {0, 45, 85};
    String[] labels = {
      getString(R.string.self_pair_prog_1),
      getString(R.string.self_pair_prog_2),
      getString(R.string.self_pair_prog_3)
    };
    for (int i = 0; i < 3; i++) {
      LinearLayout line = new LinearLayout(c);
      line.setOrientation(LinearLayout.HORIZONTAL);
      line.setGravity(Gravity.CENTER_VERTICAL);
      TextView icon = new TextView(c);
      boolean done = progressPct >= thresholds[i];
      boolean active = progressPct >= bases[i] && !done;
      icon.setText(done ? "✓" : active ? "…" : "");
      icon.setGravity(Gravity.CENTER);
      icon.setTextSize(11f);
      icon.setTypeface(Typeface.DEFAULT_BOLD);
      icon.setTextColor(done ? UiTheme.success(c) : UiTheme.primaryText(c));
      icon.setBackground(UiTheme.round(done ? UiTheme.successSoft(c) : UiTheme.primarySoft(c), UiTheme.dp(c, 999f)));
      LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiTheme.dp(c, 20f), UiTheme.dp(c, 20f));
      iLp.setMarginEnd(UiTheme.dp(c, 9f));
      line.addView(icon, iLp);

      TextView tv = new TextView(c);
      tv.setText(labels[i]);
      tv.setTextSize(12.5f);
      tv.setTypeface(done || active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
      tv.setTextColor(done || active ? UiTheme.text(c) : UiTheme.textSecondary(c));
      line.addView(tv);

      LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      lLp.topMargin = UiTheme.dp(c, 7f);
      rows.addView(line, lLp);
    }
    LinearLayout.LayoutParams rowsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    rowsLp.topMargin = UiTheme.dp(c, 4f);
    overlayCard.addView(rows, rowsLp);

    ProgressBar bar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(100);
    bar.setProgress(progressPct);
    bar.setProgressDrawable(new android.graphics.drawable.ClipDrawable(
      UiTheme.round(UiTheme.primary(c), UiTheme.dp(c, 99f)), Gravity.START,
      android.graphics.drawable.ClipDrawable.HORIZONTAL));
    bar.setBackground(UiTheme.round(UiTheme.surface3(c), UiTheme.dp(c, 99f)));
    LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(c, 6f));
    barLp.topMargin = UiTheme.dp(c, 11f);
    overlayCard.addView(bar, barLp);

    TextView stay = new TextView(c);
    stay.setText(R.string.self_pair_stay_note);
    stay.setGravity(Gravity.CENTER);
    stay.setTextSize(11f);
    stay.setTextColor(UiTheme.textSecondary(c));
    LinearLayout.LayoutParams stayLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    stayLp.topMargin = UiTheme.dp(c, 8f);
    overlayCard.addView(stay, stayLp);
  }

  private void submitCode() {
    final String cIp = pairIp;
    final Integer cPort = pairPort;
    final String inputCode = code;
    if (cIp == null || cPort == null || inputCode.length() != 6) return;
    mode = MODE_PROGRESS;
    progressPct = 20;
    errorMsg = null;
    statusHint = null;
    renderOverlay();

    new Thread(() -> {
      String err = null;
      try {
        AdbWirelessPair.pair(cIp, cPort, inputCode, AppData.keyPair, 12000);
      } catch (Exception e) {
        err = e.getMessage() != null ? e.getMessage() : e.toString();
      }
      if (err != null) {
        mainHandler.post(() -> {
          if (!running || cancelFlag[0]) return;
          progressPct = 0;
          mode = MODE_CODE;
          code = "";
          errorMsg = getString(R.string.self_pair_wrong_code);
          renderOverlay();
        });
        return;
      }
      mainHandler.post(() -> {
        if (!running || cancelFlag[0]) return;
        progressPct = 52;
        renderOverlay();
      });

      int manualPort = -1;
      int verifiedPort = AdbSelfPair.findConnectPort(cIp, mdnsConnectPorts, manualPort, 22000L, cancelFlag);
      if (verifiedPort <= 0) {
        mainHandler.post(() -> {
          if (!running || cancelFlag[0]) return;
          mode = MODE_PORT;
          portDigits = "";
          errorMsg = getString(R.string.self_pair_port_auto_fail);
          renderOverlay();
        });
        return;
      }
      finishSuccess(cIp, verifiedPort);
    }, "SelfPairWorker").start();
  }

  private void submitManualPort() {
    final int port = parsePort(portDigits);
    if (port < 1 || port > 65535) return;
    final String cIp = pairIp != null ? pairIp : findLocalConnectIp();
    if (cIp == null) {
      errorMsg = getString(R.string.self_pair_ip_unknown);
      renderOverlay();
      return;
    }
    mode = MODE_PROGRESS;
    progressPct = 85;
    errorMsg = null;
    renderOverlay();
    new Thread(() -> {
      boolean ok = AdbSelfPair.verifyTls(cIp, port);
      if (ok) finishSuccess(cIp, port);
      else {
        mainHandler.post(() -> {
          if (!running || cancelFlag[0]) return;
          mode = MODE_PORT;
          errorMsg = getString(R.string.self_pair_port_invalid);
          renderOverlay();
        });
      }
    }, "SelfPairPortVerify").start();
  }

  private String findLocalConnectIp() {
    try {
      ArrayList<String> ips = PublicTools.getLocalIp().first;
      if (ips != null && !ips.isEmpty()) return ips.get(0);
    } catch (Exception ignored) {}
    return "127.0.0.1";
  }

  private void finishSuccess(String ip, int port) {
    if (cancelFlag[0]) return;
    Device d = AdbSelfPair.saveDevice(getApplicationContext(), ip, port);
    Intent b = new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST);
    b.setPackage(getPackageName());
    sendBroadcast(b);
    mainHandler.post(() -> {
      progressPct = 100;
      renderOverlay();
      mainHandler.postDelayed(() -> {
        stopEverything(false);
        bringMainToFront();
        Toast.makeText(getApplicationContext(), R.string.ui_device_added, Toast.LENGTH_SHORT).show();
      }, 350L);
    });
  }

  private void bringMainToFront() {
    try {
      Intent it = new Intent(this, MainActivity.class);
      it.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
      startActivity(it);
    } catch (Exception e) { AppLog.w("SelfPairAssist", "bring main failed", e); }
  }

  private void stopEverything(boolean returnToApp) {
    if (cancelFlag != null) cancelFlag[0] = true;
    mainHandler.removeCallbacks(ticker);
    stopNsdDiscovery();
    detachOverlay();
    releaseLocks();
    running = false;
    try { stopForeground(true); } catch (Exception ignored) {}
    stopSelf();
    if (returnToApp) bringMainToFront();
  }

  @Override public void onDestroy() {
    running = false;
    if (cancelFlag != null) cancelFlag[0] = true;
    mainHandler.removeCallbacks(ticker);
    stopNsdDiscovery();
    detachOverlay();
    releaseLocks();
    super.onDestroy();
  }
}