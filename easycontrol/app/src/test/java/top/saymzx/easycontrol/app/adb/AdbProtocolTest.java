package top.saymzx.easycontrol.app.adb;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class AdbProtocolTest {

  private static final class FakeChannel implements AdbChannel {
    private final ByteBuffer input;
    final ByteArrayOutputStream output = new ByteArrayOutputStream();

    FakeChannel(ByteBuffer input) {
      this.input = input;
    }

    @Override
    public void write(ByteBuffer data) {
      byte[] tmp = new byte[data.remaining()];
      data.get(tmp);
      output.write(tmp, 0, tmp.length);
    }

    @Override
    public void flush() {
    }

    @Override
    public ByteBuffer read(int size) throws IOException {
      if (input.remaining() < size) throw new IOException("not enough bytes");
      ByteBuffer out = input.slice();
      out.limit(size);
      input.position(input.position() + size);
      return out;
    }

    @Override
    public void close() {
    }
  }

  @Test
  public void generateConnectHasLittleEndianHeaderAndPayload() {
    ByteBuffer packet = AdbProtocol.generateConnect(4096);
    assertEquals(AdbProtocol.ADB_HEADER_LENGTH + AdbProtocol.CONNECT_PAYLOAD.length, packet.remaining());
    packet.order(ByteOrder.LITTLE_ENDIAN);
    assertEquals(AdbProtocol.CMD_CNXN, packet.getInt());
    assertEquals(AdbProtocol.CONNECT_VERSION, packet.getInt());
    assertEquals(4096, packet.getInt());
    assertEquals(AdbProtocol.CONNECT_PAYLOAD.length, packet.getInt());
    packet.getInt(); // checksum
    assertEquals(~AdbProtocol.CMD_CNXN, packet.getInt()); // magic
    byte[] payload = new byte[AdbProtocol.CONNECT_PAYLOAD.length];
    packet.get(payload);
    assertArrayEquals(AdbProtocol.CONNECT_PAYLOAD, payload);
  }

  @Test
  public void generateOpenAllocatesUtf8LengthAndTerminates() {
    String dest = "localabstract:测试通道";
    ByteBuffer packet = AdbProtocol.generateOpen(7, dest);
    packet.order(ByteOrder.LITTLE_ENDIAN);
    assertEquals(AdbProtocol.CMD_OPEN, packet.getInt());
    assertEquals(7, packet.getInt());
    assertEquals(0, packet.getInt());
    byte[] expected = (dest + "\0").getBytes(StandardCharsets.UTF_8);
    assertEquals(expected.length, packet.getInt());
    packet.getInt(); // checksum
    assertEquals(~AdbProtocol.CMD_OPEN, packet.getInt()); // magic
    byte[] actual = new byte[expected.length];
    packet.get(actual);
    assertArrayEquals(expected, actual);
  }

  @Test
  public void parseAdbMessageReadsHeaderAndPayload() throws Exception {
    byte[] payload = "host::\0".getBytes(StandardCharsets.UTF_8);
    ByteBuffer raw = ByteBuffer.allocate(AdbProtocol.ADB_HEADER_LENGTH + payload.length).order(ByteOrder.LITTLE_ENDIAN);
    raw.putInt(AdbProtocol.CMD_CNXN).putInt(AdbProtocol.CONNECT_VERSION).putInt(8192).putInt(payload.length).putInt(0).putInt(0).put(payload);
    raw.flip();
    AdbProtocol.AdbMessage msg = AdbProtocol.AdbMessage.parseAdbMessage(new FakeChannel(raw));
    assertEquals(AdbProtocol.CMD_CNXN, msg.command);
    assertEquals(AdbProtocol.CONNECT_VERSION, msg.arg0);
    assertEquals(8192, msg.arg1);
    assertEquals(payload.length, msg.payloadLength);
    byte[] actual = new byte[payload.length];
    msg.payload.get(actual);
    assertArrayEquals(payload, actual);
  }
}
