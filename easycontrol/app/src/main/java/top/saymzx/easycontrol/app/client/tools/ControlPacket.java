package top.saymzx.easycontrol.app.client.tools;

import android.view.MotionEvent;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

public final class ControlPacket {

  // 按键事件
  public static ByteBuffer createKeyEvent(int key, int meta) {
    ByteBuffer byteBuffer = ByteBuffer.allocate(9);
    // 输入事件
    byteBuffer.put((byte) 2);
    // 按键类型
    byteBuffer.putInt(key);
    byteBuffer.putInt(meta);
    byteBuffer.flip();
    return byteBuffer;
  }

  // 剪切板事件
  public static ByteBuffer createClipboardEvent(String text) {
    byte[] tmpTextByte = text.getBytes(StandardCharsets.UTF_8);
    if (tmpTextByte.length == 0 || tmpTextByte.length > 5000) return null;
    ByteBuffer byteBuffer = ByteBuffer.allocate(5 + tmpTextByte.length);
    byteBuffer.put((byte) 3);
    byteBuffer.putInt(tmpTextByte.length);
    byteBuffer.put(tmpTextByte);
    byteBuffer.flip();
    return byteBuffer;
  }

  // 心跳包
  public static ByteBuffer createKeepAlive() {
    return ByteBuffer.wrap(new byte[]{4});
  }

  // 修改分辨率事件
  public static ByteBuffer createChangeResolutionEvent(float newSize) {
    ByteBuffer byteBuffer = ByteBuffer.allocate(5);
    byteBuffer.put((byte) 5);
    byteBuffer.putFloat(newSize);
    byteBuffer.flip();
    return byteBuffer;
  }

  // 修改分辨率事件
  public static ByteBuffer createChangeResolutionEvent(int width, int height) {
    ByteBuffer byteBuffer = ByteBuffer.allocate(9);
    byteBuffer.put((byte) 9);
    byteBuffer.putInt(width);
    byteBuffer.putInt(height);
    byteBuffer.flip();
    return byteBuffer;
  }

  // 旋转请求事件
  public static ByteBuffer createRotateEvent() {
    return ByteBuffer.wrap(new byte[]{6});
  }

  // 背光控制事件
  public static ByteBuffer createLightEvent(int mode) {
    return ByteBuffer.wrap(new byte[]{7, (byte) mode});
  }

  // 电源键事件
  public static ByteBuffer createPowerEvent(int mode) {
    ByteBuffer byteBuffer = ByteBuffer.allocate(5);
    byteBuffer.put((byte) 8);
    byteBuffer.putInt(mode);
    byteBuffer.flip();
    return byteBuffer;
  }

  // 电源键按下+抬起（toggle：亮屏锁屏 / 灭屏唤醒），type=10 由 writeToMain 翻译成 scrcpy KEYCODE_POWER
  public static ByteBuffer createPowerKeyEvent() {
    return ByteBuffer.wrap(new byte[]{10});
  }

}
