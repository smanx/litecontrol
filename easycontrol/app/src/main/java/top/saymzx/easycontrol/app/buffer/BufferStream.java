package top.saymzx.easycontrol.app.buffer;

import java.io.IOException;
import java.nio.ByteBuffer;

import top.saymzx.easycontrol.app.scrcpy.ByteStream;

public class BufferStream implements ByteStream {
  private volatile boolean isClosed = false;
  private volatile boolean canWrite;
  private final boolean canMultipleSend;

  private final BufferNew source = new BufferNew();
  private final BufferNew sink = new BufferNew();
  private final UnderlySocketFunction underlySocketFunction;

  // ===== 接收侧背压（高水位流控）=====
  // ADB 是 WRTE->OKAY 停等协议：server 每发一个包都要等客户端回 OKAY 才发下一个。
  // 原实现无条件立即回 OKAY，导致 server 全速灌入，客户端 source 无界积压 -> 延迟持续增长。
  // 现在：source 超过 highWater 时挂起 OKAY（server 自动阻塞），消费端把 source 降到
  // lowWater 后再补发 OKAY，形成端到端背压。背压发生在传输层，帧仍按序完整编码，不会花屏。
  // highWater <= 0 表示不启用背压（保持原行为，用于 control 等低流量通道）。
  private final long highWater;
  private final long lowWater;
  // 背压 OKAY 挂起状态：handleIn 写、消费线程读/补发，必须保证跨线程可见并用锁保护
  private volatile boolean okayPending = false;
  private int pendingOkayCount = 0;
  private int pendingArg1 = 0;
  private int pendingArg0 = 0;

  // canWrite的设立，是为了兼容某些底层连接不能随时发送，例如adb协议规定需等待对方回复确认后才可以开始下一次发送，因此使用canWrite限制发送
  // canMultipleSend的设立，是为了兼容某些上层应用需逐次发送的场景，即上层的一次写入对应底层的一次写入，不会将上层多次写入合并在一起写入底层连接
  public BufferStream(boolean canWrite, boolean canMultipleSend, UnderlySocketFunction underlySocketFunction) throws Exception {
    this(canWrite, canMultipleSend, underlySocketFunction, 0);
  }

  // 带背压水位的构造（highWater 字节；lowWater = highWater/4）
  public BufferStream(boolean canWrite, boolean canMultipleSend, UnderlySocketFunction underlySocketFunction, long highWater) throws Exception {
    this.canWrite = canWrite;
    this.canMultipleSend = canMultipleSend;
    this.underlySocketFunction = underlySocketFunction;
    this.highWater = highWater;
    this.lowWater = highWater / 4;
    underlySocketFunction.connect(this);
  }

  public BufferStream(boolean canWrite, UnderlySocketFunction underlySocketFunction) throws Exception {
    this(canWrite, true, underlySocketFunction);
  }

  public BufferStream(UnderlySocketFunction underlySocketFunction) throws Exception {
    this(true, true, underlySocketFunction);
  }

  public void pushSource(ByteBuffer byteBuffer) {
    if (byteBuffer != null) source.write(byteBuffer);
  }

  /**
   * 收包 + 背压决策。返回 true 表示应立即回 OKAY，false 表示本次 OKAY 已挂起。
   * arg1/arg0 是 OKAY 消息需要的 localId/remoteId。
   */
  public boolean pushSourceWithAck(ByteBuffer byteBuffer, int arg1, int arg0) {
    if (byteBuffer != null) source.write(byteBuffer);
    if (highWater > 0) {
      synchronized (this) {
        if (isClosed) return false;
        if (source.getSizeLong() >= highWater) {
          // 超水位：挂起 OKAY（按包计数），让 server 端阻塞；绝不只记最后一包而丢失窗口信用
          okayPending = true;
          pendingOkayCount++;
          pendingArg1 = arg1;
          pendingArg0 = arg0;
          return false;
        }
      }
    }
    return true;
  }

  // 消费后由读取侧调用：source 降到低水位（或已空）时补发所有挂起的 OKAY
  private void checkPendingOkay() {
    if (highWater <= 0 || !okayPending || isClosed) return;
    int arg1;
    int arg0;
    int count;
    synchronized (this) {
      if (!okayPending || isClosed) return;
      long size = source.getSizeLong();
      if (size > lowWater && size != 0) return;
      okayPending = false;
      count = pendingOkayCount;
      pendingOkayCount = 0;
      arg1 = pendingArg1;
      arg0 = pendingArg0;
    }
    // 在锁外发送，避免与 handleIn 写通道形成锁顺序问题；每挂起一个 WRTE 必须补回一个 OKAY
    for (int i = 0; i < count && !isClosed; i++) {
      try {
        underlySocketFunction.sendOkay(this, arg1, arg0);
      } catch (Exception ignored) {
        // 补发失败由底层 close 处理
        break;
      }
    }
  }

  public byte readByte() throws InterruptedException, IOException {
    return readByteArray(1).get();
  }

  public short readShort() throws InterruptedException, IOException {
    return readByteArray(2).getShort();
  }

  public int readInt() throws InterruptedException, IOException {
    return readByteArray(4).getInt();
  }

  public long readLong() throws InterruptedException, IOException {
    return readByteArray(8).getLong();
  }

  public ByteBuffer readAllBytes() throws InterruptedException, IOException {
    return readByteArray(getSize());
  }

  public ByteBuffer readByteArray(int size) throws InterruptedException, IOException {
    if (isClosed) throw new IOException("connection is closed");
    ByteBuffer result = source.read(size, this::checkPendingOkay);
    return result;
  }

  // 直接读入复用数组，减少流式读取的临时对象分配
  public void readInto(byte[] dst, int offset, int len) throws InterruptedException, IOException {
    if (isClosed) throw new IOException("connection is closed");
    source.readInto(dst, offset, len, this::checkPendingOkay);
  }

  // 零拷贝/尽量少拷贝地读取一帧视频数据（块内共享 slice，跨块才拼接）
  public ByteBuffer readByteBuffer(int size) throws InterruptedException, IOException {
    if (isClosed) throw new IOException("connection is closed");
    return source.readByteBuffer(size, this::checkPendingOkay);
  }

  public ByteBuffer readByteArrayBeforeClose() {
    return source.readByteArrayBeforeClose();
  }

  public void write(ByteBuffer byteBuffer) throws Exception {
    if (isClosed) throw new IOException("connection is closed");
    sink.write(byteBuffer);
    pollSink();
  }

  /** 发送侧背压：限制 sink 待发送队列字节数，避免大文件 push 时对端 ACK 较慢导致内存无界堆积 OOM。 */
  public void writeWithBackpressure(ByteBuffer byteBuffer, long maxQueuedBytes) throws Exception {
    if (isClosed) throw new IOException("connection is closed");
    if (maxQueuedBytes > 0) {
      while (!isClosed && sink.getSizeLong() >= maxQueuedBytes) {
        synchronized (this) {
          try {
            wait(200L);
          } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw ie;
          }
        }
      }
    }
    write(byteBuffer);
  }

  public synchronized void setCanWrite(boolean canWrite) throws Exception {
    if (isClosed) return;
    this.canWrite = canWrite;
    if (canWrite) {
      pollSink();
      notifyAll();
    }
  }

  private synchronized void pollSink() throws Exception {
    if (isClosed || !canWrite || sink.isEmpty()) return;
    ByteBuffer batch = canMultipleSend ? sink.read(sink.getSize()) : sink.readNext();
    // ADB 停等流控：发出一批 WRTE 后必须等下一个 OKAY，不能一直保持 canWrite=true 无确认直灌
    canWrite = false;
    try {
      underlySocketFunction.write(this, batch);
    } catch (Exception e) {
      // 写失败通常会导致连接关闭；若连接尚未关闭则恢复可写标志以便重试/收尾
      if (!isClosed) canWrite = true;
      throw e;
    }
  }

  public boolean isEmpty() {
    return source.isEmpty();
  }

  // 写侧是否已全部排空（用于判断复用缓冲区是否已被底层消费）
  public boolean isSinkEmpty() {
    return sink.isEmpty();
  }

  public int getSize() {
    return source.getSize();
  }

  /** 读取关闭前已入队的残余字节；通道已关闭且缓存不足时返回 false。 */
  public boolean readBuffered(byte[] dst, int offset, int len) {
    return source.readBuffered(dst, offset, len);
  }

  public boolean isClosed() {
    return isClosed;
  }

  public void flush() throws Exception {
    underlySocketFunction.flush(this);
  }

  public synchronized void close() {
    if (isClosed) return;
    isClosed = true;
    source.close();
    sink.close();
    try {
      underlySocketFunction.close(this);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  public interface UnderlySocketFunction {
    void connect(BufferStream bufferStream) throws Exception;

    void write(BufferStream bufferStream, ByteBuffer buffer) throws Exception;

    void flush(BufferStream bufferStream) throws Exception;

    void close(BufferStream bufferStream) throws Exception;

    // 补发被背压挂起的 OKAY（默认空实现，兼容旧实现）
    default void sendOkay(BufferStream bufferStream, int arg1, int arg0) throws Exception {
    }
  }
}
