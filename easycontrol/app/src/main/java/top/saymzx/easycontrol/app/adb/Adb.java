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
  private volatile int maxInboundPayload = AdbProtocol.CONNECT_MAXDATA_TCP;
  private int MAX_DATA = AdbProtocol.CONNECT_MAXDATA;
  private final ConcurrentHashMap<Integer, BufferStream> connectionStreams = new ConcurrentHashMap<>(10);
  private final ConcurrentHashMap<Integer, BufferStream> openStreams = new ConcurrentHashMap<>(5);
  // 正在等待首个 OKAY 的 localId 集合：只有这些 localId 允许在 handleIn 中首次建流，杜绝未知流乱建
  private final java.util.Set<Integer> pendingOpenIds = java.util.Collections.newSetFromMap(new ConcurrentHashMap<Integer, Boolean>());
  private final java.util.Set<Integer> openFailedIds = java.util.Collections.newSetFromMap(new ConcurrentHashMap<Integer, Boolean>());
  // open() 在发起连接时登记每个 localId 的背压水位，createNewStream() 读取（仅连接阶段短暂存在）
  private final ConcurrentHashMap<Integer, Long> streamHighWater = new ConcurrentHashMap<>();
  private static final int HANDSHAKE_TIMEOUT_MS = 8000;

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
    channel = new TcpChannel(address, port, socketBufferSize, Math.max(readTimeoutMs, HANDSHAKE_TIMEOUT_MS));
    try {
      connect(keyPair);
      ((TcpChannel) channel).setReadTimeout(readTimeoutMs);
    } catch (Exception e) {
      closeInternal(true);
      throw e;
    }
  }

  public Adb(UsbDevice usbDevice, AdbKeyPair keyPair) throws Exception {
    if (usbDevice == null) throw new IOException("no usb connect");
    this.requestedMaxData = 0;
    channel = new UsbChannel(usbDevice);
    ((UsbChannel) channel).setReadTimeout(15000);
    try {
      connect(keyPair);
      ((UsbChannel) channel).setReadTimeout(0);
    } catch (Exception e) {
      closeInternal(true);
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
    channel = new TcpChannel(address, port, socketBufferSize, Math.max(readTimeoutMs, HANDSHAKE_TIMEOUT_MS));
    if (!wirelessTls) {
      try {
        connect(keyPair);
        ((TcpChannel) channel).setReadTimeout(readTimeoutMs);
      } catch (Exception e) {
        closeInternal(true);
        throw e;
      }
      return;
    }
    try {
      connectWirelessTls(address, port, keyPair, tlsCert, maxData, Math.max(readTimeoutMs, HANDSHAKE_TIMEOUT_MS));
      ((TcpChannel) channel).setReadTimeout(readTimeoutMs);
    } catch (Exception e) {
      closeInternal(true);
      throw e;
    }
  }

  private void connectWirelessTls(String address, int port, AdbKeyPair keyPair, java.security.cert.X509Certificate tlsCert,
                                  int maxData, int readTimeoutMs) throws Exception {
    int defaultMaxData = AdbProtocol.CONNECT_MAXDATA_TCP;
    int localMaxData = maxData > 0 ? Math.min(maxData, defaultMaxData) : defaultMaxData;
    maxInboundPayload = localMaxData;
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
    maxInboundPayload = localMaxData;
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
      if (isClosed) throw new InterruptedException("adb connection closed");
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
    // 记录该 localId 期望的背压水位与挂起 OPEN 身份，createNewStream 时取用
    streamHighWater.put(localId, highWater);
    pendingOpenIds.add(localId);
    BufferStream bufferStream = null;
    boolean opened = false;
    boolean remoteClosed = false;
    try {
      writeToChannel(AdbProtocol.generateOpen(localId, destination));
      if (isClosed) throw new java.io.UncheckedIOException(new java.io.IOException("adb connection closed before open: " + destination));
      long deadline = System.currentTimeMillis() + OPEN_TIMEOUT_MS;
      // 条件谓词循环（先检查 openStreams 再 wait）：handleIn 可能在 wait 前就创建好流并 notifyAll
      synchronized (this) {
        while (!isClosed) {
          bufferStream = openStreams.remove(localId);
          if (bufferStream != null) {
            opened = true;
            break;
          }
          if (openFailedIds.remove(localId)) { // 远端对 OPEN 直接回 CLSE（如隧道 socket 尚未就绪）
            remoteClosed = true;
            break;
          }
          long remain = deadline - System.currentTimeMillis();
          if (remain <= 0) break;
          wait(remain);
        }
      }
      if (bufferStream == null) {
        // 注意：超时/远端拒绝/连接关闭都不可抛 InterruptedException（调用方会误判为线程中断而放弃重试）
        String reason = remoteClosed ? "open stream rejected by remote (CLSE)" : (isClosed ? "adb connection closed during open" : "open stream timeout");
        throw new java.io.UncheckedIOException(new java.io.IOException(reason + ": " + destination));
      }
      return bufferStream;
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt(); // 真正的线程中断：恢复中断标志并原样抛出
      throw ie;
    } finally {
      pendingOpenIds.remove(localId);
      openFailedIds.remove(localId);
      streamHighWater.remove(localId);
      if (!opened) {
        // 超时/异常路径必须清掉可能晚到的流并通知远端关闭，防止后台残留孤儿 shell/forward
        BufferStream leftover = openStreams.remove(localId);
        if (leftover != null) {
          try { leftover.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        }
        if (!isClosed && !remoteClosed) writeToChannel(AdbProtocol.generateClose(localId, 0));
      }
    }
  }

  public String restartOnTcpip(int port) throws InterruptedException {
    BufferStream bufferStream = open("tcpip:" + port, false);
    waitStreamClosed(bufferStream, CLOSE_TIMEOUT_MS);
    return new String(bufferStream.readByteArrayBeforeClose().array());
  }

  // 缺少 java.nio.charset.StandardCharsets 导入时使用全限定名兜底
  private static final java.nio.charset.Charset UTF8 = java.nio.charset.StandardCharsets.UTF_8;

  public void pushFile(InputStream file, String remotePath, MyInterface.MyFunctionInt handleProcess) throws Exception {
    long total = measureInputLength(file);
    MyInterface.MyFunctionProgress cb = null;
    if (handleProcess != null) {
      final int[] last = {-1};
      cb = (current, all) -> {
        int p = all > 0 ? (int) Math.min(100, current * 100L / all) : 100;
        if (p != last[0]) { last[0] = p; handleProcess.run(p); }
      };
    }
    pushFile(file, remotePath, total, cb);
  }

  public void pushFile(InputStream file, String remotePath, long totalLength, MyInterface.MyFunctionProgress handleProgress) throws Exception {
    BufferStream bufferStream = null;
    boolean ok = false;
    try {
      bufferStream = open("sync:", false);
      String sendString = remotePath + ",33206";
      byte[] bytes = sendString.getBytes(UTF8);
      ByteBuffer sendPacket = ByteBuffer.allocate(8 + bytes.length);
      sendPacket.put(AdbProtocol.generateSyncHeader("SEND", bytes.length));
      sendPacket.put(bytes);
      sendPacket.flip();
      bufferStream.write(sendPacket);
      // 发送文件：sync 协议单块最大 64KB，同时不超过 ADB 单包上限
      int chunkSize = Math.max(1024, Math.min(64 * 1024, MAX_DATA - 128));
      byte[] byteArray = new byte[chunkSize];
      long hasSendLen = 0;
      long allNeedSendLen = totalLength > 0 ? totalLength : measureInputLength(file);
      int lastPercent = -1;
      int sentChunks = 0;
      int consumedAcks = 0;
      int len = file.read(byteArray, 0, byteArray.length);
      while (len > 0) {
        ByteBuffer dataPacket = ByteBuffer.allocate(8 + len);
        dataPacket.put(AdbProtocol.generateSyncHeader("DATA", len));
        dataPacket.put(byteArray, 0, len);
        dataPacket.flip();
        bufferStream.writeWithBackpressure(dataPacket, 4L * 1024L * 1024L);
        sentChunks++;
        hasSendLen += len;
        if (handleProgress != null) {
          if (allNeedSendLen > 0) {
            int pct = (int) Math.min(100, hasSendLen * 100L / allNeedSendLen);
            if (pct != lastPercent) { lastPercent = pct; handleProgress.run(hasSendLen, allNeedSendLen); }
          } else if (lastPercent < 0 || hasSendLen % (256L * 1024L) < len) {
            lastPercent = 0;
            handleProgress.run(hasSendLen, -1L);
          }
        }
        // 主动排空已到达的 OKAY/FAIL 回包，防止远端缓冲写满导致停等互锁，并及时发现空间不足/权限错误
        consumedAcks += drainPushResponses(bufferStream, false, 0L);
        len = file.read(byteArray, 0, byteArray.length);
      }
      if (handleProgress != null) handleProgress.run(hasSendLen, allNeedSendLen > 0 ? allNeedSendLen : hasSendLen);
      // 传输完成，为了方便，文件日期定为2024.1.1 0:0
      bufferStream.write(AdbProtocol.generateSyncHeader("DONE", 1704038400));
      bufferStream.write(AdbProtocol.generateSyncHeader("QUIT", 0));
      // 收齐/确认剩余 ACK（服务端完成 DONE 后通常会主动关闭流，isClosed 也可作为完成条件）
      long overallDeadline = System.currentTimeMillis() + 20000L;
      long lastAckProgressMs = System.currentTimeMillis();
      while (bufferStream != null && !bufferStream.isClosed() && System.currentTimeMillis() < overallDeadline) {
        long sliceDeadline = Math.min(overallDeadline, System.currentTimeMillis() + 1500L);
        int got;
        try {
          got = drainPushResponses(bufferStream, true, sliceDeadline);
        } catch (java.io.IOException ioe) {
          // adbd 处理完 DONE 后收到 QUIT 会立即 CLSE 关流；最后一包 ACK 与 CLSE 同批到达时属于正常完成
          if (bufferStream.isClosed()) break;
          throw ioe;
        }
        consumedAcks += got;
        if (got > 0) lastAckProgressMs = System.currentTimeMillis();
        if (consumedAcks >= sentChunks + 1) break;
        if (consumedAcks > 0 && System.currentTimeMillis() - lastAckProgressMs > 2000L) break;
      }
      ok = true;
      // 本地主动关流会发 CLSE 释放远端 sync 服务；无需再等 CLOSE_TIMEOUT_MS
      try { bufferStream.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      if (Thread.interrupted()) Thread.currentThread().interrupt();
    } finally {
      if (file != null) { try { file.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); } }
      if (bufferStream != null && (!ok || !bufferStream.isClosed())) {
        try { bufferStream.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
    }
  }

  private static long measureInputLength(InputStream file) {
    try {
      if (file instanceof java.io.FileInputStream) return ((java.io.FileInputStream) file).getChannel().size();
      if (file instanceof java.io.ByteArrayInputStream) return file.available();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try { return file.available(); } catch (Exception ignored) { return -1L; }
  }

  // 解析接收缓冲中完整的 sync 响应头；waitAll 时等待直到还有完整 8 字节或 deadline
  private static int drainPushResponses(BufferStream bs, boolean waitSome, long deadline) throws Exception {
    int acks = 0;
    byte[] header = new byte[8];
    while (true) {
      if (bs.getSize() < 8) {
        if (!waitSome || bs.isClosed() || System.currentTimeMillis() >= deadline) break;
        Thread.sleep(5L);
        continue;
      }
      if (!bs.readBuffered(header, 0, 8)) {
        if (bs.isClosed()) break;
        if (!waitSome || System.currentTimeMillis() >= deadline) break;
        Thread.sleep(5L);
        continue;
      }
      String id = new String(header, 0, 4, "UTF-8");
      int arg = (header[4] & 0xFF) | ((header[5] & 0xFF) << 8) | ((header[6] & 0xFF) << 16) | ((header[7] & 0xFF) << 24);
      if ("OKAY".equals(id)) {
        acks++;
      } else if ("FAIL".equals(id)) {
        String err = readSyncErrorText(bs, arg);
        throw new java.io.IOException("adb push failed: " + err);
      } else {
        throw new java.io.IOException("unexpected adb sync response: " + id);
      }
    }
    return acks;
  }

  private static String readSyncErrorText(BufferStream bs, int len) throws Exception {
    int n = Math.max(0, Math.min(len, 64 * 1024));
    if (n == 0) return "unknown error";
    long deadline = System.currentTimeMillis() + 5000L;
    byte[] out = new byte[n];
    int pos = 0;
    while (pos < n && System.currentTimeMillis() < deadline) {
      int avail = bs.getSize();
      if (avail <= 0) {
        Thread.sleep(5L);
        continue;
      }
      int chunk = Math.min(avail, n - pos);
      if (!bs.readBuffered(out, pos, chunk)) {
        if (bs.isClosed()) break;
        Thread.sleep(5L);
        continue;
      }
      pos += chunk;
    }
    return new String(out, 0, pos, UTF8);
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
    pullFileInternal(remotePath, out, -1L, null, handleProcess, onActivity);
  }

  public void pullFile(String remotePath, java.io.OutputStream out, long totalLength, MyInterface.MyFunctionProgress handleProgress, Runnable onActivity) throws Exception {
    pullFileInternal(remotePath, out, totalLength, handleProgress, null, onActivity);
  }

  private void pullFileInternal(String remotePath, java.io.OutputStream out, long totalLength,
                                MyInterface.MyFunctionProgress handleProgress, MyInterface.MyFunctionInt handleProcess,
                                Runnable onActivity) throws Exception {
    BufferStream bufferStream = open("sync:", false, PULL_SYNC_HIGH_WATER);
    byte[] pathBytes = (remotePath + "\0").getBytes("UTF-8");
    ByteBuffer recvPacket = ByteBuffer.allocate(8 + pathBytes.length);
    recvPacket.put(AdbProtocol.generateSyncHeader("RECV", pathBytes.length));
    recvPacket.put(pathBytes);
    recvPacket.flip();
    bufferStream.write(recvPacket);
    long total = 0;
    int lastProcess = 0;
    int lastPercent = -1;
    long lastReportedBytes = 0;
    // 复用头部/数据缓冲区，避免大文件分块拉取时每块都新分配 byte[]
    byte[] header = new byte[8];
    byte[] data = new byte[64 * 1024];
    while (true) {
      bufferStream.readInto(header, 0, 8);
      String id = new String(header, 0, 4, "UTF-8");
      int size = (header[4] & 0xFF) | ((header[5] & 0xFF) << 8) | ((header[6] & 0xFF) << 16) | ((header[7] & 0xFF) << 24);
      if ("DATA".equals(id)) {
        if (size < 0 || size > 64 * 1024 * 1024) throw new java.io.IOException("invalid sync DATA size: " + size);
        int remain = size;
        while (remain > 0) {
          int n = Math.min(remain, data.length);
          bufferStream.readInto(data, 0, n);
          out.write(data, 0, n);
          remain -= n;
        }
        total += size;
        if (onActivity != null) onActivity.run();
        if (handleProgress != null) {
          if (totalLength > 0) {
            int pct = (int) Math.min(100, total * 100L / totalLength);
            if (pct != lastPercent) { lastPercent = pct; handleProgress.run(total, totalLength); }
          } else if (total - lastReportedBytes >= 256L * 1024L) {
            lastReportedBytes = total;
            handleProgress.run(total, -1L);
          }
        } else if (handleProcess != null && total > 0) {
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
        throw new java.io.IOException("unexpected adb sync reply in pull: " + id);
      }
    }
    if (handleProgress != null) handleProgress.run(total, totalLength > 0 ? totalLength : total);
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
      while (!Thread.interrupted() && !isClosed) {
        AdbProtocol.AdbMessage message = AdbProtocol.AdbMessage.parseAdbMessage(channel, maxInboundPayload);
        BufferStream bufferStream = connectionStreams.get(message.arg1);
        boolean isNeedNotify = false;
        switch (message.command) {
          case AdbProtocol.CMD_OKAY:
            if (bufferStream != null) {
              bufferStream.setCanWrite(true);
            } else if (pendingOpenIds.remove(message.arg1)) {
              // 仅未完成的本地 OPEN 收到首个 OKAY 才允许建流；迟到/重复的无主流 OKAY 直接忽略
              bufferStream = createNewStream(message.arg1, message.arg0, message.arg1 > 0);
              // 关键：ADB 首个 OKAY 同时是第一笔写信用，BufferStream 初始 canWrite=false 必须在此置 true，
              // 否则后续所有首包 write 都卡在 sink 里直到超时（且无更多 OKAY 可等）。
              bufferStream.setCanWrite(true);
              isNeedNotify = true;
            }
            break;
          case AdbProtocol.CMD_WRTE:
            // 背压：未超水位立即回 OKAY；超水位则挂起计数，消费端降到低水位后一次性补齐所有 OKAY
            if (bufferStream != null) {
              if (bufferStream.pushSourceWithAck(message.payload, message.arg1, message.arg0))
                writeToChannel(AdbProtocol.generateOkay(message.arg1, message.arg0));
            }
            break;
          case AdbProtocol.CMD_CLSE:
            // 已建流的 CLSE 关流并唤醒等待者；pending OPEN 收到 CLSE 说明远端拒绝（隧道未就绪等），立即唤醒 open 重试；
            // 其余无主流 CLSE 忽略（不新建流、不回 CLSE 回环）。
            if (bufferStream != null) {
              connectionStreams.remove(message.arg1, bufferStream);
              bufferStream.close();
              isNeedNotify = true;
            } else if (pendingOpenIds.remove(message.arg1)) {
              openFailedIds.add(message.arg1);
              isNeedNotify = true;
            }
            break;
          default:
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
      top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored);
      // 致命错误必须硬关闭（即便 USB 共享连接）：否则 isClosed=false 的假活连接会被继续复用
      closeInternal(true);
    }
  }

  private void writeToChannel(ByteBuffer byteBuffer) {
    synchronized (channel) {
      if (isClosed) return;
      try {
        channel.write(byteBuffer);
      } catch (Exception ignored) {
        top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored);
        closeInternal(true);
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
    pendingOpenIds.clear();
    streamHighWater.clear();
    if (handleInThread.isAlive()) handleInThread.interrupt();
    for (Object bufferStream : connectionStreams.values().toArray()) ((BufferStream) bufferStream).close();
    try {
      channel.close();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    synchronized (this) {
      notifyAll();
    }
  }

}
