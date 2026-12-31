package top.saymzx.easycontrol.app.adb;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public class AdbProtocol {
  public static final int ADB_HEADER_LENGTH = 24;

  public static final int AUTH_TYPE_TOKEN = 1;
  public static final int AUTH_TYPE_SIGNATURE = 2;
  public static final int AUTH_TYPE_RSA_PUBLIC = 3;

  public static final int CMD_AUTH = 0x48545541;
  public static final int CMD_CNXN = 0x4e584e43;
  public static final int CMD_OPEN = 0x4e45504f;
  public static final int CMD_OKAY = 0x59414b4f;
  public static final int CMD_CLSE = 0x45534c43;
  public static final int CMD_WRTE = 0x45545257;
  public static final int CMD_STLS = 0x534c5453;
  public static final int STLS_VERSION = 0x01000000;

  public static final int CONNECT_VERSION = 0x01000000;
  // 最大数据大小一般为1024*1024，此处设置为15*1024，是因为有些设备USB仅支持最大16*1024，所以如果ADB使用了过大的数据，会导致USB无法传输，丢失数据，所以限制ADB协议最大为15k
  // 旧版本的adb服务端硬编码maxdata=4096，若设备实在太老，可尝试将此处修改为4096
  // USB 仍按 15KB 限制（部分 USB 设备最大只支持 16KB）；网络 ADB 可用官方常用的 1MB
  public static final int CONNECT_MAXDATA = 15 * 1024;
  public static final int CONNECT_MAXDATA_TCP = 1024 * 1024;

  public static final byte[] CONNECT_PAYLOAD = "host::\0".getBytes();

  public static ByteBuffer generateConnect() {
    return generateConnect(CONNECT_MAXDATA);
  }

  public static ByteBuffer generateConnect(int maxData) {
    return generateMessage(CMD_CNXN, CONNECT_VERSION, maxData, CONNECT_PAYLOAD);
  }

  public static ByteBuffer generateStls() {
    return generateMessage(CMD_STLS, STLS_VERSION, 0, null);
  }

  public static ByteBuffer generateAuth(int type, byte[] data) {
    return generateMessage(CMD_AUTH, type, 0, data);
  }

  public static ByteBuffer generateOpen(int localId, String dest) {
    // 注意按 UTF-8 字节数分配：String.length() 对中文等字符偏小，会导致 BufferOverflow/截断
    byte[] destBytes = dest.getBytes(StandardCharsets.UTF_8);
    ByteBuffer bbuf = ByteBuffer.allocate(destBytes.length + 1);
    bbuf.put(destBytes);
    bbuf.put((byte) 0);
    return generateMessage(CMD_OPEN, localId, 0, bbuf.array());
  }

  public static ByteBuffer generateWrite(int localId, int remoteId, byte[] data) {
    return generateMessage(CMD_WRTE, localId, remoteId, data);
  }

  public static ByteBuffer generateClose(int localId, int remoteId) {
    return generateMessage(CMD_CLSE, localId, remoteId, null);
  }

  public static ByteBuffer generateOkay(int localId, int remoteId) {
    return generateMessage(CMD_OKAY, localId, remoteId, null);
  }

  private static ByteBuffer generateMessage(int cmd, int arg0, int arg1, byte[] payload) {

    int size = payload == null ? ADB_HEADER_LENGTH : (ADB_HEADER_LENGTH + payload.length);
    ByteBuffer buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);

    buffer.putInt(cmd);
    buffer.putInt(arg0);
    buffer.putInt(arg1);

    if (payload == null) {
      buffer.putInt(0);
      buffer.putInt(0);
    } else {
      buffer.putInt(payload.length);
      buffer.putInt(payloadChecksum(payload));
    }

    buffer.putInt(~cmd);
    if (payload != null) buffer.put(payload);
    buffer.flip();

    return buffer;
  }

  public static ByteBuffer generateSyncHeader(String id, int arg) {
    ByteBuffer tmpBuffer = ByteBuffer.allocate(8);
    tmpBuffer.order(ByteOrder.LITTLE_ENDIAN);
    tmpBuffer.clear();
    tmpBuffer.put(id.getBytes(StandardCharsets.UTF_8));
    tmpBuffer.putInt(arg);
    tmpBuffer.flip();
    return tmpBuffer;
  }

  private static int payloadChecksum(byte[] payload) {
    int checksum = 0;
    for (byte b : payload) checksum += (b & 0xFF);
    return checksum;
  }

  final static class AdbMessage {
    public int command;
    public int arg0;
    public int arg1;
    public int payloadLength;
    public ByteBuffer payload = null;

    private static final int DEFAULT_MAX_PAYLOAD = 8 * 1024 * 1024;

    public static AdbMessage parseAdbMessage(AdbChannel channel) throws IOException, InterruptedException {
      return parseAdbMessage(channel, DEFAULT_MAX_PAYLOAD);
    }

    public static AdbMessage parseAdbMessage(AdbChannel channel, int maxPayloadBytes) throws IOException, InterruptedException {
      AdbMessage msg = new AdbMessage();
      ByteBuffer buffer = channel.read(ADB_HEADER_LENGTH).order(ByteOrder.LITTLE_ENDIAN);
      if (buffer == null || buffer.remaining() < ADB_HEADER_LENGTH) throw new IOException("short adb header");

      msg.command = buffer.getInt();
      msg.arg0 = buffer.getInt();
      msg.arg1 = buffer.getInt();
      msg.payloadLength = buffer.getInt();
      buffer.getInt(); // checksum（新版 adbd 固定写 0，协议要求忽略）
      int magic = buffer.getInt();

      if (!isValidCommand(msg.command)) throw new IOException("unknown adb command: 0x" + Integer.toHexString(msg.command));
      if (magic != ~msg.command) throw new IOException("adb magic mismatch");
      if (msg.payloadLength < 0 || msg.payloadLength > Math.min(maxPayloadBytes, DEFAULT_MAX_PAYLOAD * 4)) {
        throw new IOException("invalid adb payload length: " + msg.payloadLength);
      }
      // 注意：ADB 规范规定新版 adbd 把 checksum 置 0 且接收方忽略 checksum，只校验 magic/长度
      if (msg.payloadLength > 0) {
        msg.payload = channel.read(msg.payloadLength);
        if (msg.payload == null || msg.payload.remaining() < msg.payloadLength) throw new IOException("short adb payload");
      }

      return msg;
    }

    private static boolean isValidCommand(int cmd) {
      return cmd == CMD_AUTH || cmd == CMD_CNXN || cmd == CMD_OPEN || cmd == CMD_OKAY
        || cmd == CMD_WRTE || cmd == CMD_CLSE || cmd == CMD_STLS;
    }
  }
}
