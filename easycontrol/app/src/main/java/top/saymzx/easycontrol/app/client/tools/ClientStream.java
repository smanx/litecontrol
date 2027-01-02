package top.saymzx.easycontrol.app.client.tools;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.buffer.BufferStream;
import top.saymzx.easycontrol.app.client.decode.DecodecTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol;
import top.saymzx.easycontrol.app.scrcpy.ScrcpyStream;

public class ClientStream {
  private volatile boolean isClose = false;
  private boolean connectDirect = false;
  private Adb adb;
  private DataInputStream mainDataInputStream;
  private DataInputStream videoDataInputStream;
  private BufferStream mainBufferStream;
  private BufferStream videoBufferStream;
  private BufferStream shell;
  private Thread connectThread = null;
  // scrcpy 后端
  private volatile ScrcpyStream scrcpyStream;
  public ScrcpyStream getScrcpyStream() { return scrcpyStream; }
  public Adb getAdb() { return adb; }
  // 非 null 表示已判定被控端不支持所选编码（值为请求的编码 h264/h265/av1），供 Client 展示明确提示框
  public volatile String lastCodecError = null;
  private volatile String connectStartStamp = "";

  public String checkTargetCodecError() {
    top.saymzx.easycontrol.app.scrcpy.ScrcpyStream s = scrcpyStream;
    if (s != null) {
      String stamp = s.serverLaunchStamp != null && !s.serverLaunchStamp.isEmpty() ? s.serverLaunchStamp : connectStartStamp;
      return StreamCodecErrorHelper.findTargetCodecError(s.getAdb(), stamp);
    }
    return StreamCodecErrorHelper.findTargetCodecError(adb, connectStartStamp);
  }

  // 检测 ADB 连接是否已丢失：被控端休眠/系统后台管控会重置 TCP socket，
  // 此时 Adb.handleIn 异常关闭所有 BufferStream，controlStream.isClosed() 变 true。
  public boolean isConnectionLost() {
    if (isClose) return true;
    if (scrcpyStream == null) return false; // 还在连接中，不算丢失
    return scrcpyStream.isClosed || scrcpyStream.controlStream == null || scrcpyStream.controlStream.isClosed();
  }

  private static final int timeoutDelay = 1000 * 15;

  public ClientStream(Device device, MyInterface.MyFunctionBoolean handle) {
    this(device, handle, null);
  }

  // maxSizeOverride：Client 层预检自动降低后的有效 max_size（null=按 device 原配置）
  private void closeScrcpyStreamQuietly() {
    ScrcpyStream s = scrcpyStream;
    if (s != null) {
      try { s.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  public ClientStream(Device device, MyInterface.MyFunctionBoolean handle, Integer maxSizeOverride) {
    // 终态只允许回调一次：超时和连接线程可能同时失败，避免重复弹窗/清理
    final java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean(false);
    // 超时
    Thread timeOutThread = new Thread(() -> {
      try {
        Thread.sleep(timeoutDelay);
        if (finished.compareAndSet(false, true)) {
          top.saymzx.easycontrol.app.helper.LogManager.e("Easycontrol_stream", "connect timeout after " + timeoutDelay + "ms device=" + device.address);
          PublicTools.logToast("stream", AppData.applicationContext.getString(R.string.toast_timeout), true);
          closeScrcpyStreamQuietly();
          if (connectThread != null) connectThread.interrupt();
          handle.run(false);
        }
      } catch (InterruptedException ignored) {
      }
    }, "easycontrol-stream-timeout");
    // 连接
    connectThread = new Thread(() -> {
      try {
        adb = AdbTools.connectADB(device);
        // ========== scrcpy 后端 ==========
        // 每个投屏实例唯一 scid，使同一被控端可同时建立多个独立数据流
        int scid = device.uuid.hashCode() & 0x7fffffff;
        if (scid == 0) scid = 1;
        try {
          String st = adb.runAdbCmd("date '+%m-%d %H:%M:%S'");
          if (st != null) this.connectStartStamp = st.trim();
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("connect cancelled");
        ScrcpyStream created = new ScrcpyStream(device, device.isAudio, maxSizeOverride, scid);
        scrcpyStream = created;
        if (finished.compareAndSet(false, true)) {
          handle.run(true);
        } else {
          // 已被超时判定失败：关闭刚建好的流，不能再回调成功
          try { created.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
      } catch (Exception e) {
        boolean firstFailure = finished.compareAndSet(false, true);
        closeScrcpyStreamQuietly();
        if (!firstFailure) return;
        final String stamp = scrcpyStream != null && scrcpyStream.serverLaunchStamp != null && !scrcpyStream.serverLaunchStamp.isEmpty()
          ? scrcpyStream.serverLaunchStamp : connectStartStamp;
        top.saymzx.easycontrol.app.helper.AppLog.e("Easycontrol_stream",
          "connect failed device=" + device.address + " mode=" + (device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR ? "mirror" : "virtual")
            + " codec=" + device.getVideoCodec() + " audio=" + device.isAudio + ": " + e, e);
        // 优先诊断是否为被控端不支持所选编码格式（服务端编码器初始化失败）
        String codecErr = StreamCodecErrorHelper.findTargetCodecError(adb, stamp);
        if (codecErr != null) {
          lastCodecError = device.getVideoCodec();
          top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_stream", "target codec unsupported detected: " + codecErr);
          // 不弹通用 "stream:java.lang.Exception..." 原始异常 Toast，由 Client 统一弹明确提示框
          handle.run(false);
          return;
        }
        StreamCodecErrorHelper.dumpTargetStreamLogs(adb, stamp);
        // 虚拟屏模式失败时只弹友好提示（由 Client 回调），不叠加原始异常
        if (device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR)
          PublicTools.logToast("stream", e.toString(), true);
        else top.saymzx.easycontrol.app.helper.AppLog.e("Easycontrol_stream", e.toString(), e);
        handle.run(false);
      } finally {
        timeOutThread.interrupt();
      }
    }, "easycontrol-stream-connect");
    connectThread.start();
    timeOutThread.start();
  }

  public String runShell(String cmd) throws Exception {
    return adb.runAdbCmd(cmd);
  }

  public byte readByteFromMain() throws IOException, InterruptedException {
    if (connectDirect) return mainDataInputStream.readByte();
    else return mainBufferStream.readByte();
  }

  public byte readByteFromVideo() throws IOException, InterruptedException {
    if (connectDirect) return videoDataInputStream.readByte();
    else return videoBufferStream.readByte();
  }

  public int readIntFromMain() throws IOException, InterruptedException {
    if (connectDirect) return mainDataInputStream.readInt();
    else return mainBufferStream.readInt();
  }

  public long readLongFromMain() throws IOException, InterruptedException {
    if (connectDirect) return mainDataInputStream.readLong();
    else return mainBufferStream.readLong();
  }

  public int readIntFromVideo() throws IOException, InterruptedException {
    if (connectDirect) return videoDataInputStream.readInt();
    else return videoBufferStream.readInt();
  }

  public ByteBuffer readByteArrayFromMain(int size) throws IOException, InterruptedException {
    if (connectDirect) {
      byte[] buffer = new byte[size];
      mainDataInputStream.readFully(buffer);
      return ByteBuffer.wrap(buffer);
    } else return mainBufferStream.readByteArray(size);
  }

  public ByteBuffer readByteArrayFromVideo(int size) throws IOException, InterruptedException {
    if (connectDirect) {
      byte[] buffer = new byte[size];
      videoDataInputStream.readFully(buffer);
      return ByteBuffer.wrap(buffer);
    }
    return videoBufferStream.readByteArray(size);
  }

  public ByteBuffer readFrameFromMain() throws Exception {
    if (!connectDirect) mainBufferStream.flush();
    return readByteArrayFromMain(readIntFromMain());
  }

  public ByteBuffer readFrameFromVideo() throws Exception {
    if (!connectDirect) videoBufferStream.flush();
    int size = readIntFromVideo();
    return readByteArrayFromVideo(size);
  }

  // 触控事件直接编码为 scrcpy injectTouch 包：避免控制端中间协议二次编码与多余分配
  public ByteBuffer encodeTouch(int action, long pointerId, float nx, float ny) {
    if (scrcpyStream == null) return null;
    int w = scrcpyStream.videoWidth;
    int h = scrcpyStream.videoHeight;
    if (w <= 0 || h <= 0) return null;
    int x = Math.round(nx * w);
    int y = Math.round(ny * h);
    float pressure = (action == android.view.MotionEvent.ACTION_UP) ? 0f : 1f;
    int actionButton = (action == android.view.MotionEvent.ACTION_DOWN
      || action == android.view.MotionEvent.ACTION_UP)
      ? android.view.MotionEvent.BUTTON_PRIMARY : 0;
    return ScrcpyProtocol.injectTouch(action, pointerId, x, y, w, h, pressure, actionButton, 0);
  }

  // 编码到调用方提供的复用缓冲区；返回 null 表示当前不可发送
  public ByteBuffer encodeTouchInto(ByteBuffer dst, int action, long pointerId, float nx, float ny) {
    if (scrcpyStream == null || dst == null) return null;
    int w = scrcpyStream.videoWidth;
    int h = scrcpyStream.videoHeight;
    if (w <= 0 || h <= 0) return null;
    int x = Math.round(nx * w);
    int y = Math.round(ny * h);
    float pressure = (action == android.view.MotionEvent.ACTION_UP) ? 0f : 1f;
    int actionButton = (action == android.view.MotionEvent.ACTION_DOWN
      || action == android.view.MotionEvent.ACTION_UP)
      ? android.view.MotionEvent.BUTTON_PRIMARY : 0;
    return ScrcpyProtocol.injectTouchInto(dst, action, pointerId, x, y, w, h, pressure, actionButton, 0);
  }

  public void writeScrcpyControl(ByteBuffer data) throws Exception {
    if (scrcpyStream != null) scrcpyStream.writeControl(data);
  }

  public boolean isControlDrained() {
    return scrcpyStream == null || scrcpyStream.isControlDrained();
  }

  // 把旧的 ControlPacket 命令翻译成 scrcpy control 消息
  public void writeToMain(ByteBuffer byteBuffer) throws Exception {
    if (scrcpyStream == null) return;
    if (byteBuffer == null) return;
    byteBuffer.rewind();
    int type = byteBuffer.get() & 0xFF;
    switch (type) {
      case 1: { // 触摸：byte action, byte p, float x(0~1), float y(0~1), int offsetTime
        int action = byteBuffer.get() & 0xFF;
        long pointerId = byteBuffer.get() & 0xFF;
        float nx = byteBuffer.getFloat();
        float ny = byteBuffer.getFloat();
        int w = scrcpyStream.videoWidth;
        int h = scrcpyStream.videoHeight;
        int x = Math.round(nx * w);
        int y = Math.round(ny * h);
        float pressure = (action == android.view.MotionEvent.ACTION_UP) ? 0f : 1f;
        int actionButton = (action == android.view.MotionEvent.ACTION_DOWN
          || action == android.view.MotionEvent.ACTION_UP)
          ? android.view.MotionEvent.BUTTON_PRIMARY : 0;
        scrcpyStream.writeControl(ScrcpyProtocol.injectTouch(action, pointerId, x, y, w, h, pressure, actionButton, 0));
        break;
      }
      case 2: { // 按键：int key, int meta
        int key = byteBuffer.getInt();
        int meta = byteBuffer.getInt();
        int action = android.view.KeyEvent.ACTION_DOWN;
        scrcpyStream.writeControl(ScrcpyProtocol.injectKeycode(action, key, 0, meta));
        scrcpyStream.writeControl(ScrcpyProtocol.injectKeycode(android.view.KeyEvent.ACTION_UP, key, 0, meta));
        break;
      }
      case 3: { // 剪切板：int len, bytes
        int len = byteBuffer.getInt();
        byte[] data = new byte[len];
        byteBuffer.get(data);
        scrcpyStream.writeControl(ScrcpyProtocol.setClipboard(new String(data, java.nio.charset.StandardCharsets.UTF_8), false));
        break;
      }
      case 4: // 心跳：scrcpy 不需要
        break;
      case 6: // 旋转
        scrcpyStream.writeControl(ScrcpyProtocol.rotateDevice());
        break;
      case 8: { // 电源：int mode (-1翻转,1唤醒,0锁定)
        int mode = byteBuffer.getInt();
        if (mode == 1) scrcpyStream.writeControl(ScrcpyProtocol.setDisplayPower(true));
        else if (mode == 0) scrcpyStream.writeControl(ScrcpyProtocol.setDisplayPower(false));
        else {
          // -1 翻转：用 BACK_OR_SCREEN_ON 近似（电源键语义）
          scrcpyStream.writeControl(ScrcpyProtocol.backOrScreenOn(android.view.KeyEvent.ACTION_DOWN));
        }
        break;
      }
      case 7: { // 背光：byte mode（Display.STATE_UNKNOWN=0 关屏 / STATE_OFF=1 / STATE_ON=2 亮屏）
        int mode = byteBuffer.get() & 0xFF;
        // scrcpy 用 setDisplayPower(on/off) 控制被控端物理屏电源（内部走 SurfaceControl.setDisplayPowerMode）。
        // 旧版 CREATE_LIGHT_EVENT：关背光发 STATE_UNKNOWN(0)、亮屏发 STATE_ON(2)。
        // 映射到 scrcpy：0/1 → 熄屏(false)，2 → 亮屏(true)。
        scrcpyStream.writeControl(ScrcpyProtocol.setDisplayPower(mode == 2));
        break;
      }
      case 10: { // 电源键 toggle：注入 KEYCODE_POWER 按下+抬起（亮屏锁屏 / 灭屏唤醒）
        int powerKey = android.view.KeyEvent.KEYCODE_POWER;
        scrcpyStream.writeControl(ScrcpyProtocol.injectKeycode(android.view.KeyEvent.ACTION_DOWN, powerKey, 0, 0));
        scrcpyStream.writeControl(ScrcpyProtocol.injectKeycode(android.view.KeyEvent.ACTION_UP, powerKey, 0, 0));
        break;
      }
      case 9: { // 指定分辨率：[type=9][int width][int height] → scrcpy TYPE_RESIZE_DISPLAY（虚拟屏 flex_display）
        int width = byteBuffer.getInt();
        int height = byteBuffer.getInt();
        if (scrcpyStream.residentVdDisplayId > 0) {
          // 驻留扩展屏走 display_id 镜像，不支持 TYPE_RESIZE_DISPLAY（会导致服务端强转异常断开），交 holder 原生 resize
          final int vdId = scrcpyStream.residentVdDisplayId;
          new Thread(() -> {
            try {
              // 先清掉历史 size/density 覆盖，否则旧 Override 会盖住本次原地 resize 的目标尺寸/密度
              runShell("wm size reset -d " + vdId);
              runShell("wm density reset -d " + vdId);
              String ds = runShell("wm density -d " + vdId);
              int dpi = 240;
              if (ds != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("Physical density:\\s*(\\d+)").matcher(ds);
                while (m.find()) dpi = Integer.parseInt(m.group(1));
              }
              top.saymzx.easycontrol.app.scrcpy.VdHolderManager.writeResizeRequest(adb, vdId, width, height, dpi);
            } catch (Exception ignored) {}
          }, "console-resident-resize").start();
        } else {
          scrcpyStream.writeControl(ScrcpyProtocol.resizeDisplay(width, height));
        }
        break;
      }
      case 5: // 按比例改分辨率：scrcpy 无对应命令，忽略
      default:
        break;
    }
  }

  public void close() {
    if (isClose) return;
    isClose = true;
    if (scrcpyStream != null) scrcpyStream.close();
    if (shell != null) {
      try { shell.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }
}
