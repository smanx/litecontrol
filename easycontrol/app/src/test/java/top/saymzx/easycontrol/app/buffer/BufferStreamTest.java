package top.saymzx.easycontrol.app.buffer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BufferStreamTest {

  private static final class FakeUnderly implements BufferStream.UnderlySocketFunction {
    final List<byte[]> written = new ArrayList<>();
    final AtomicInteger okayCount = new AtomicInteger(0);

    @Override public void connect(BufferStream bufferStream) {}
    @Override public void write(BufferStream bufferStream, ByteBuffer buffer) {
      byte[] arr = new byte[buffer.remaining()];
      buffer.get(arr);
      written.add(arr);
    }
    @Override public void flush(BufferStream bufferStream) {}
    @Override public void close(BufferStream bufferStream) {}
    @Override public void sendOkay(BufferStream bufferStream, int arg1, int arg0) {
      okayCount.incrementAndGet();
    }
  }

  @Test
  public void adbWriteWaitsForOkayBeforeEachBatch() throws Exception {
    FakeUnderly underly = new FakeUnderly();
    BufferStream stream = new BufferStream(false, true, underly);
    stream.write(ByteBuffer.wrap(new byte[]{1, 2, 3}));
    assertEquals(0, underly.written.size()); // 尚未收到 OKAY，不能发

    stream.setCanWrite(true);
    assertEquals(1, underly.written.size());
    assertEquals(3, underly.written.get(0).length);

    stream.write(ByteBuffer.wrap(new byte[]{4, 5}));
    assertEquals(1, underly.written.size()); // 上批发出后已收回写许可，不能无确认直发

    stream.setCanWrite(true);
    assertEquals(2, underly.written.size());
    assertEquals(2, underly.written.get(1).length);
  }

  @Test
  public void backpressureCreditsEveryWithheldPacketAfterDrain() throws Exception {
    FakeUnderly underly = new FakeUnderly();
    BufferStream stream = new BufferStream(false, true, underly, 100L); // highWater=100, lowWater=25

    assertTrue(stream.pushSourceWithAck(ByteBuffer.wrap(new byte[60]), 1, 2)); // 60 < 100 -> 立即 OKAY（由调用方发）
    assertFalse(stream.pushSourceWithAck(ByteBuffer.wrap(new byte[50]), 1, 2)); // 110 >= 100 -> 挂起 #1
    assertFalse(stream.pushSourceWithAck(ByteBuffer.wrap(new byte[40]), 1, 2)); // 150 >= 100 -> 挂起 #2
    assertEquals(0, underly.okayCount.get());

    byte[] out = new byte[100];
    stream.readInto(out, 0, 100); // 剩 50 字节 > lowWater(25)，暂不补发 OKAY
    assertEquals(0, underly.okayCount.get());

    byte[] tail = new byte[35];
    stream.readInto(tail, 0, 35); // 剩 15 <= lowWater -> 必须一次性补回全部 2 个挂起 OKAY
    assertEquals(2, underly.okayCount.get());
    stream.close();
  }

  @Test
  public void closeWakesBlockedReader() throws Exception {
    FakeUnderly underly = new FakeUnderly();
    BufferStream stream = new BufferStream(true, true, underly);
    stream.pushSource(ByteBuffer.wrap(new byte[]{9, 8}));
    final AtomicInteger errorType = new AtomicInteger(0);
    Thread t = new Thread(() -> {
      try {
        stream.readByteArray(10);
      } catch (IOException e) {
        errorType.set(1);
      } catch (InterruptedException e) {
        errorType.set(2);
      }
    });
    t.setDaemon(true);
    t.start();
    Thread.sleep(80L);
    stream.close();
    t.join(2000L);
    assertFalse("blocked reader should have woken up", t.isAlive());
    assertEquals(1, errorType.get());
  }
}
