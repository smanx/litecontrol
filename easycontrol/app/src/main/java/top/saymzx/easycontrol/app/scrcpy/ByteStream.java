package top.saymzx.easycontrol.app.scrcpy;

import java.nio.ByteBuffer;

/**
 * scrcpy 数据通道抽象：既可由 ADB localabstract 隧道（BufferStream）承载，
 * 也可由直连 TCP socket（SocketByteStream）承载。
 */
public interface ByteStream {
  void readInto(byte[] dst, int offset, int len) throws Exception;

  ByteBuffer readByteArray(int size) throws Exception;

  ByteBuffer readByteBuffer(int size) throws Exception;

  void write(ByteBuffer data) throws Exception;

  int getSize();

  boolean isClosed();

  // 写侧是否已排空（直连流同步写默认 true；ADB 隧道流由 BufferStream 按 sink 状态返回）
  default boolean isSinkEmpty() { return true; }

  void close();
}
