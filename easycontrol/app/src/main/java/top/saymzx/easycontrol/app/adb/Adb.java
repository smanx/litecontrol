package top.saymzx.easycontrol.app.adb;

import android.hardware.usb.UsbDevice;
import android.util.Pair;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentHashMap;

import top.saymzx.easycontrol.app.buffer.BufferStream;
import top.saymzx.easycontrol.app.entity.MyInterface;

// 此部分代码摘抄借鉴了tananaev大佬的开源代码(https://github.com/tananaev/adblib)以及开源库dadb(https://github.com/mobile-dev-inc/dadb)
// 因为官方adb协议文档写的十分糟糕，因此此部分代码的实现参考了cstyan大佬所整理的文档，再次进行感谢：https://github.com/cstyan/adbDocumentation
public class Adb {
  private volatile boolean isClosed = false;
  private final java.util.concurrent.atomic.AtomicBoolean closeGuard = new java.util.concurrent.atomic.AtomicBoolean(false);
  private final AdbChannel channel;
  // 0=按通道类型自动选择（TCP 1MB / USB 15KB）；投屏流可传较小值以保持低延迟背压精度
  private final int requestedMaxData;
  private int localIdPool = 1;
  private int MAX_DATA = AdbProtocol.CONNECT_MAXDATA;
  private final ConcurrentHashMap<Integer, BufferStream> connectionStreams = new ConcurrentHashMap<>(10);
  private final ConcurrentHashMap<Integer, BufferStream> openStreams = new ConcurrentHashMap<>(5);
  // open() 在发起连接时登记每个 localId 的背压水位，createNewStream() 读取（仅连接阶段短暂存在）
  // 必须用线程安全 Map：open() 线程写、handleIn 线程读，无额外锁保护
  private final ConcurrentHashMap<Integer, Long> streamHighWater = new ConcurrentHashMap<>();

  private final Thread handleInThread = new Thread(this::handleIn);

  public Adb(String address,int port, AdbKeyPair keyPair) throws Exception {
    this(address, port, keyPair, 0, 0);
  }

  public Adb(String address, int port, AdbKeyPair keyPair, int maxData) throws Exception {
    this(address, port, keyPair, maxData, 0);
  }

  public Adb(String address, int port, AdbKeyPair keyPair, int maxData, int socketBufferSize) throws Exception {
    this(address, port, keyPair, maxData, socketBufferSize, 0);
  }

  // readTimeoutMs > 0 时该连接启用 SO_TIMEOUT（用于一次性文件拉取，避免网络异常时永久阻塞）
  public Adb(String address, int port, AdbKeyPair keyPair, int maxData, int socketBufferSize, int readTimeoutMs) throws Exception {
    this.requestedMaxData = maxData;
    channel = new TcpChannel(address, port, socketBufferSize, readTimeoutMs);
    try {
      connect(keyPair);
    } catch (Exception e) {
      closeChannelQuietly();
      throw e;
    }
  }

  public Adb(UsbDevice usbDevice, AdbKeyPair keyPair) throws Exception {
    if (usbDevice == null) throw new IOException("no usb connect");
    this.requestedMaxData = 0;
    channel = new UsbChannel(usbDevice);
    try {
      connect(keyPair);
    } catch (Exception e) {
      closeChannelQuietly();
      throw e;
    }
  }

  private void closeChannelQuietly() {
    try { channel.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  // Android 11+ 原生无线调试随机端口（ADB over TLS）：先发明文 CNXN，收到 STLS 后回 STLS 并在同一 Socket 上握手 TLS 1.3，
  // 之后复用原 CNXN/AUTH 逻辑与接收循环，对上层透明返回普通 Adb 实例。
  public Adb(String address, int port, AdbKeyPair keyPair, java.security.cert.X509Certificate tlsCert,
             int maxData, int socketBufferSize, int readTimeoutMs, boolean wirelessTls) throws Exception {
    this.requestedMaxData = maxData;
    channel = new TcpChannel(address, port, socketBufferSize, readTimeoutMs);
    if (!wirelessTls) {
      try {
        connect(keyPair);
      } catch (Exception e) {
        closeChannelQuietly();
        throw e;
      }
      return;
    }
    try {
      connectWirelessTls(address, port, keyPair, tlsCert, maxData, readTimeoutMs);
    } catch (Exception e) {
      if (!isClosed) closeChannelQuietly();
      throw e;
    }
  }

  private void connectWirelessTls(String address, int port, AdbKeyPair keyPair, java.security.cert.X509Certificate tlsCert,
                                  int maxData, int readTimeoutMs) throws Exception {
    int defaultMaxData = AdbProtocol.CONNECT_MAXDATA_TCP;
    int localMaxData = maxData > 0 ? Math.min(maxData, defaultMaxData) : defaultMaxData;
    channel.write(AdbProtocol.generateConnect(localMaxData));
    AdbProtocol.AdbMessage first = AdbProtocol.AdbMessage.parseAdbMessage(channel);
    if (first != null && first.command == AdbProtocol.CMD_STLS) {
      channel.write(AdbProtocol.generateStls());
      javax.net.ssl.SSLContext ctx = TlsCertHelper.createSslContext(keyPair.getPrivateKey(), tlsCert);
      java.net.Socket rawSock = ((TcpChannel) channel).getSocket();
      javax.net.ssl.SSLSocket ssl = (javax.net.ssl.SSLSocket) ctx.getSocketFactory().createSocket(rawSock, address, port, true);
      ssl.setUseClientMode(true);
      ssl.setTcpNoDelay(true);
      if (readTimeoutMs > 0) ssl.setSoTimeout(readTimeoutMs);
      javax.net.ssl.SSLParameters p = ssl.getSSLParameters();
      p.setProtocols(new String[]{"TLSv1.3"});
      ssl.setSSLParameters(p);
      ssl.startHandshake();
      ((TcpChannel) channel).upgradeToTls(ssl);
      // ADB over TLS：TLS 握手完成后由 adbd 主动下发 CNXN，客户端直接读取即可；
      // 切勿再主动发送客户端 CNXN（已连接状态下重复 CNXN 会导致 adbd 重置连接，后续 OPEN 无响应）。
      AdbProtocol.AdbMessage tlsMsg = AdbProtocol.AdbMessage.parseAdbMessage(channel);
      if (tlsMsg != null && tlsMsg.command == AdbProtocol.CMD_CNXN) {
        int remoteMaxData = tlsMsg.arg1 > 0 ? tlsMsg.arg1 : localMaxData;
        MAX_DATA = Math.min(remoteMaxData, localMaxData);
        handleInThread.setPriority(Thread.MAX_PRIORITY);
        handleInThread.start();
      } else {
        close();
        throw new IOException("ADB TLS unexpected handshake reply");
      }
    } else {
      // wirelessTls 模式下若对端直接回明文 CNXN（如 5555 明文端口），拒绝降级为非加密连接，避免误认端口
      close();
      throw new Exception("ADB TLS port did not respond with STLS");
    }
  }

  private void connect(AdbKeyPair keyPair) throws Exception {
    boolean isTcp = channel instanceof TcpChannel;
    int defaultMaxData = isTcp ? AdbProtocol.CONNECT_MAXDATA_TCP : AdbProtocol.CONNECT_MAXDATA;
    int localMaxData = requestedMaxData > 0 ? Math.min(requestedMaxData, defaultMaxData) : defaultMaxData;
    if (!isTcp) localMaxData = Math.min(localMaxData, AdbProtocol.CONNECT_MAXDATA);
    // 连接ADB并认证
    channel.write(AdbProtocol.generateConnect(localMaxData));
    AdbProtocol.AdbMessage message = AdbProtocol.AdbMessage.parseAdbMessage(channel);
    if (message.command == AdbProtocol.CMD_AUTH) {
      channel.write(AdbProtocol.generateAuth(AdbProtocol.AUTH_TYPE_SIGNATURE, keyPair.signPayload(message.payload)));
      message = AdbProtocol.AdbMessage.parseAdbMessage(channel);
      if (message.command == AdbProtocol.CMD_AUTH) {
        channel.write(AdbProtocol.generateAuth(AdbProtocol.AUTH_TYPE_RSA_PUBLIC, keyPair.publicKeyBytes));
        message = AdbProtocol.AdbMessage.parseAdbMessage(channel);
      }
    }
    if (message.command != AdbProtocol.CMD_CNXN) {
      channel.close();
      throw new Exception("ADB连接失败");
    }
    int remoteMaxData = message.arg1 > 0 ? message.arg1 : localMaxData;
    MAX_DATA = Math.min(remoteMaxData, localMaxData);
    // 启动后台进程
    handleInThread.setPriority(Thread.MAX_PRIORITY);
    handleInThread.start();
  }

  private static final long OPEN_TIMEOUT_MS = 15000L;
  private static final long CLOSE_TIMEOUT_MS = 30000L;

  // 等待流关闭：必须先检查条件再 wait，否则 handleIn 在调用方进入 wait 前已收到 CLSE 并 notifyAll，
  // 通知会丢失导致永久挂起（表现为导出/安装到本机时偶尔一直转圈、流量为 0）。
  private void waitStreamClosed(BufferStream bufferStream, long timeoutMs) throws InterruptedException {
    long deadline = System.currentTimeMillis() + timeoutMs;
    synchronized (this) {
      while (!bufferStream.isClosed() && !isClosed) {
        long remain = deadline - System.currentTimeMillis();
        if (remain <= 0) throw new InterruptedException("wait stream close timeout");
        wait(remain);
      }
    }
  }

  private BufferStream open(String destination, boolean canMultipleSend) throws InterruptedException {
    return open(destination, canMultipleSend, 0);
  }

  private BufferStream open(String destination, boolean canMultipleSend, long highWater) throws InterruptedException {
    final int localId;
    synchronized (this) {
      localId = localIdPool++ * (canMultipleSend ? 1 : -1);
    }
    // 记录该 localId 期望的背压水位，createNewStream 时取用
    streamHighWater.put(localId, highWater);
    writeToChannel(AdbProtocol.generateOpen(localId, destination));
    BufferStream bufferStream = null;
    long deadline = System.currentTimeMillis() + OPEN_TIMEOUT_MS;
    // 条件谓词循环（先检查 openStreams 再 wait）：handleIn 可能在 wait 前就创建好流并 notifyAll，
    // 同时带超时兜底，避免 adbd 无响应时永久等待
    synchronized (this) {
      while (!isClosed) {
        bufferStream = openStreams.remove(localId);
        if (bufferStream != null) break;
        long remain = deadline - System.currentTimeMillis();
        if (remain <= 0) break;
        wait(remain);
      }
    }
    streamHighWater.remove(localId);
    if (bufferStream == null) throw new InterruptedException("open stream timeout: " + destination);
    return bufferStream;
  }

  public String restartOnTcpip(int port) throws InterruptedException {
    BufferStream bufferStream = open("tcpip:" + port, false);
    waitStreamClosed(bufferStream, CLOSE_TIMEOUT_MS);
    return new String(bufferStream.readByteArrayBeforeClose().array());
  }

  public void pushFile(InputStream file, String remotePath, MyInterface.MyFunctionInt handleProcess) throws Exception {
    // 打开链接
    BufferStream bufferStream = open("sync:", false);
    // 发送信令，建立push通道（头部与路径合并为一次写入）
    String sendString = remotePath + ",33206";
    byte[] bytes = sendString.getBytes();
    ByteBuffer sendPacket = ByteBuffer.allocate(8 + bytes.length);
    sendPacket.put(AdbProtocol.generateSyncHeader("SEND", bytes.length));
    sendPacket.put(bytes);
    sendPacket.flip();
    bufferStream.write(sendPacket);
    // 发送文件：sync 协议单块最大 64KB，同时不超过 ADB 单包上限
    int chunkSize = Math.max(1024, Math.min(64 * 1024, MAX_DATA - 128));
    byte[] byteArray = new byte[chunkSize];
    long hasSendLen = 0;
    long allNeedSendLen = file.available();
    int lastProcess = 0;
    int len = file.read(byteArray, 0, byteArray.length);
    do {
      ByteBuffer dataPacket = ByteBuffer.allocate(8 + len);
      dataPacket.put(AdbProtocol.generateSyncHeader("DATA", len));
      dataPacket.put(byteArray, 0, len);
      dataPacket.flip();
      bufferStream.write(dataPacket);
      hasSendLen += len;
      int newProcess = allNeedSendLen > 0 ? (int) (((double) hasSendLen / allNeedSendLen) * 100) : 100;
      if (newProcess != lastProcess) {
        lastProcess = newProcess;
        if (handleProcess != null) handleProcess.run(lastProcess);
      }
      len = file.read(byteArray, 0, byteArray.length);
    } while (len > 0);
    file.close();
    // 传输完成，为了方便，文件日期定为2024.1.1 0:0
    bufferStream.write(AdbProtocol.generateSyncHeader("DONE", 1704038400));
    bufferStream.write(AdbProtocol.generateSyncHeader("QUIT", 0));
    waitStreamClosed(bufferStream, CLOSE_TIMEOUT_MS);
  }

  // 从被控端拉取文件到本地输出流（ADB sync RECV 协议）
  // 接收侧启用 2MB 水位背压：大 APK 拉取时按消费端写入速度放行服务端，
  // 避免 handleIn 无条件回 OKAY 导致 source 队列在真机内存中无限堆积（GC/OOM/卡死）。
  private static final long PULL_SYNC_HIGH_WATER = 2 * 1024 * 1024L;

  public void pullFile(String remotePath, java.io.OutputStream out, MyInterface.MyFunctionInt handleProcess) throws Exception {
    pullFile(remotePath, out, handleProcess, null);
  }

  // onActivity：每收到一块 sync DATA 就回调，用于拉取看门狗/进度保活（不能只依赖每 MB 回调，
  // 否则慢速链路上第一 MB 耗时超过看门狗阈值会被误杀，表现为流量很低或刚起步就导出失败）。
  public void pullFile(String remotePath, java.io.OutputStream out, MyInterface.MyFunctionInt handleProcess, Runnable onActivity) throws Exception {
    BufferStream bufferStream = open("sync:", false, PULL_SYNC_HIGH_WATER);
    byte[] pathBytes = (remotePath + "\0").getBytes("UTF-8");
    ByteBuffer recvPacket = ByteBuffer.allocate(8 + pathBytes.length);
    recvPacket.put(AdbProtocol.generateSyncHeader("RECV", pathBytes.length));
    recvPacket.put(pathBytes);
    recvPacket.flip();
    bufferStream.write(recvPacket);
    long total = 0;
    int lastProcess = 0;
    // 复用头部/数据缓冲区，避免大文件分块拉取时每块都新分配 byte[]
    byte[] header = new byte[8];
    byte[] data = new byte[64 * 1024];
    while (true) {
      bufferStream.readInto(header, 0, 8);
      String id = new String(header, 0, 4, "UTF-8");
      int size = (header[4] & 0xFF) | ((header[5] & 0xFF) << 8) | ((header[6] & 0xFF) << 16) | ((header[7] & 0xFF) << 24);
      if ("DATA".equals(id)) {
        int remain = size;
        while (remain > 0) {
          int n = Math.min(remain, data.length);
          bufferStream.readInto(data, 0, n);
          out.write(data, 0, n);
          remain -= n;
        }
        total += size;
        if (onActivity != null) onActivity.run();
        if (handleProcess != null && total > 0) {
          int p = (int) (total / 1048576); // 每 MB 回调一次进度
          if (p != lastProcess) { lastProcess = p; handleProcess.run(p); }
        }
      } else if ("DONE".equals(id)) {
        break;
      } else if ("FAIL".equals(id)) {
        byte[] err = new byte[Math.max(0, Math.min(size, 64 * 1024))];
        if (err.length > 0) bufferStream.readInto(err, 0, err.length);
        throw new Exception("pull failed: " + new String(err, "UTF-8"));
      } else {
        break;
      }
    }
    out.flush();
    bufferStream.write(AdbProtocol.generateSyncHeader("QUIT", 0));
    bufferStream.close();
  }

  public String runAdbCmd(String cmd) throws Exception {
    BufferStream bufferStream = open("shell:" + cmd, true);
    waitStreamClosed(bufferStream, CLOSE_TIMEOUT_MS);
    return new String(bufferStream.readByteArrayBeforeClose().array());
  }

  // 以 UTF-8 解码命令输出（用于读取含中文的文本文件）
  public String runAdbCmdUtf8(String cmd) throws Exception {
    BufferStream bufferStream = open("shell:" + cmd, true);
    waitStreamClosed(bufferStream, CLOSE_TIMEOUT_MS);
    return new String(bufferStream.readByteArrayBeforeClose().array(), java.nio.charset.StandardCharsets.UTF_8);
  }

  public BufferStream getShell() throws InterruptedException {
    return open("shell:", true);
  }

  // 直接执行指定 shell 命令的非交互流（无 PTY 提示符与输入回显），用于持续 stdin/stdout 协议守护进程
  public BufferStream execShell(String cmd) throws InterruptedException {
    return open("shell:" + cmd, true);
  }

  public BufferStream tcpForward(int port) throws IOException, InterruptedException {
    BufferStream bufferStream = open("tcp:" + port, true);
    if (bufferStream.isClosed()) throw new IOException("error forward");
    return bufferStream;
  }

  public BufferStream localSocketForward(String socketName) throws IOException, InterruptedException {
    return localSocketForward(socketName, 0);
  }

  // highWater > 0 时启用接收侧背压（video/audio 用），control 等低流量通道传 0 不启用
  public BufferStream localSocketForward(String socketName, long highWater) throws IOException, InterruptedException {
    BufferStream bufferStream = open("localabstract:" + socketName, true, highWater);
    if (bufferStream.isClosed()) throw new IOException("error forward");
    return bufferStream;
  }

  private void handleIn() {
    try {
      while (!Thread.interrupted()) {
        AdbProtocol.AdbMessage message = AdbProtocol.AdbMessage.parseAdbMessage(channel);
        BufferStream bufferStream = connectionStreams.get(message.arg1);
        boolean isNeedNotify = bufferStream == null;
        // 新连接
        if (isNeedNotify) bufferStream = createNewStream(message.arg1, message.arg0, message.arg1 > 0);
        switch (message.command) {
          case AdbProtocol.CMD_OKAY:
            bufferStream.setCanWrite(true);
            break;
          case AdbProtocol.CMD_WRTE:
            // 背压：未超水位立即回 OKAY；超水位则挂起，等消费端降到低水位后由 sendOkay 补发。
            // 这样 server 端全速灌入时会自然阻塞，source 不再无界积压。
            if (bufferStream.pushSourceWithAck(message.payload, message.arg1, message.arg0))
              writeToChannel(AdbProtocol.generateOkay(message.arg1, message.arg0));
            break;
          case AdbProtocol.CMD_CLSE:
            bufferStream.close();
            isNeedNotify = true;
            break;
        }
        if (isNeedNotify) {
          synchronized (this) {
            notifyAll();
          }
        }
      }
    } catch (Throwable ignored) {
      // 必须捕获 Throwable（含 OOM）：handleIn 线程若因异常直接退出而不关闭流，
      // 拉取线程会永远阻塞在 BufferNew.takeFirst()，表现为 loading 无限转圈、无流量。
      close();
    }
  }

  private void writeToChannel(ByteBuffer byteBuffer) {
    synchronized (channel) {
      try {
        channel.write(byteBuffer);
      } catch (Exception ignored) {
        close();
      }
    }
  }

  private BufferStream createNewStream(int localId, int remoteId, boolean canMultipleSend) throws Exception {
    Long highWater = streamHighWater.get(localId);
    return new BufferStream(false, canMultipleSend, new BufferStream.UnderlySocketFunction() {
      @Override
      public void connect(BufferStream bufferStream) {
        connectionStreams.put(localId, bufferStream);
        openStreams.put(localId, bufferStream);
      }

      @Override
      public void write(BufferStream bufferStream, ByteBuffer buffer) {
        while (buffer.hasRemaining()) {
          byte[] byteArray = new byte[Math.min(MAX_DATA - 128, buffer.remaining())];
          buffer.get(byteArray);
          writeToChannel(AdbProtocol.generateWrite(localId, remoteId, byteArray));
        }
      }

      @Override
      public void flush(BufferStream bufferStream) {
        writeToChannel(AdbProtocol.generateOkay(localId, remoteId));
      }

      @Override
      public void close(BufferStream bufferStream) {
        connectionStreams.remove(localId);
        writeToChannel(AdbProtocol.generateClose(localId, remoteId));
      }

      @Override
      public void sendOkay(BufferStream bufferStream, int arg1, int arg0) {
        // 背压补发：arg1=localId, arg0=remoteId（与 handleIn 收到 WRTE 时一致）
        writeToChannel(AdbProtocol.generateOkay(arg1, arg0));
      }
    }, highWater == null ? 0 : highWater);
  }

  public boolean isClosed() {
    return isClosed;
  }

  // USB 共享会话模式：USB 物理总线只有一条 ADB 命令流，临时任务调 close() 不应关闭整条共享通道
  private volatile boolean usbSharedMode = false;
  public void markUsbShared() { this.usbSharedMode = true; }

  public void closeSharedNow() {
    closeInternal(true);
  }

  public void close() {
    closeInternal(false);
  }

  private void closeInternal(boolean force) {
    if (!force && usbSharedMode) return;
    if (!closeGuard.compareAndSet(false, true)) return;
    usbSharedMode = false;
    isClosed = true;
    handleInThread.interrupt();
    for (Object bufferStream : connectionStreams.values().toArray()) ((BufferStream) bufferStream).close();
    try {
      channel.close();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    synchronized (this) {
      notifyAll();
    }
  }

}
