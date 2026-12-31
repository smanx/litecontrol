/*
 * 本页大量借鉴学习了开源ADB库：https://github.com/wuxudong/flashbot/blob/master/adblib/src/main/java/com/cgutman/adblib/UsbChannel.java，在此对该项目表示感谢
 */
package top.saymzx.easycontrol.app.adb;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbRequest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedList;

import top.saymzx.easycontrol.app.buffer.BufferNew;
import top.saymzx.easycontrol.app.entity.AppData;

public class UsbChannel implements AdbChannel {

  private final UsbDeviceConnection usbConnection;
  private UsbInterface usbInterface = null;
  private UsbEndpoint endpointIn = null;
  private UsbEndpoint endpointOut = null;
  private final BufferNew sourceBuffer = new BufferNew();
  private final Thread readBackgroundThread = new Thread(this::readBackground);
  private final LinkedList<UsbRequest> mInRequestPool = new LinkedList<>();

  public UsbChannel(UsbDevice usbDevice) throws IOException {
    // 连接USB设备
    if (AppData.usbManager == null) throw new IOException("not have usbManager");
    usbConnection = AppData.usbManager.openDevice(usbDevice);
    if (usbConnection == null) {
      throw new IOException("USB 设备打开失败：请确认已允许轻控访问 USB 设备，并重新插拔数据线");
    }
    // 查找ADB的接口
    for (int i = 0; i < usbDevice.getInterfaceCount(); i++) {
      UsbInterface tmpUsbInterface = usbDevice.getInterface(i);
      if ((tmpUsbInterface.getInterfaceClass() == UsbConstants.USB_CLASS_VENDOR_SPEC) && (tmpUsbInterface.getInterfaceSubclass() == 66) && (tmpUsbInterface.getInterfaceProtocol() == 1)) {
        usbInterface = tmpUsbInterface;
        break;
      }
    }
    if (usbInterface == null) {
      try { usbConnection.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      throw new IOException("未找到 USB ADB 接口：请在被控手机下拉通知栏把 USB 用途改为「传输文件(MTP)」，关闭「USB 网络共享」，并开启「USB 调试」");
    }
    // 宣告独占接口
    boolean claimed = false;
    try {
      claimed = usbConnection.claimInterface(usbInterface, true);
      if (claimed) {
        // 查找输入输出端点
        for (int i = 0; i < usbInterface.getEndpointCount(); i++) {
          UsbEndpoint endpoint = usbInterface.getEndpoint(i);
          if (endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
            if (endpoint.getDirection() == UsbConstants.USB_DIR_OUT) endpointOut = endpoint;
            else if (endpoint.getDirection() == UsbConstants.USB_DIR_IN) endpointIn = endpoint;
            if (endpointIn != null && endpointOut != null) {
              readBackgroundThread.setDaemon(true);
              readBackgroundThread.start();
              return;
            }
          }
        }
      }
    } catch (Exception e) {
      if (claimed) {
        try { usbConnection.releaseInterface(usbInterface); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      try { usbConnection.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      throw new IOException("USB 接口独占失败：接口被占用或缺少批量读写端点", e);
    }
    if (claimed) {
      try { usbConnection.releaseInterface(usbInterface); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    try { usbConnection.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    throw new IOException("USB 接口独占失败：接口被占用或缺少批量读写端点");
  }

  @Override
  public synchronized void write(ByteBuffer data) throws IOException {
    // 此处感谢群友：○_○ 的帮助，ADB通过USB连接时必须头部和载荷分开发送，否则会导致ADB连接重置（官方的实现真差劲，明明可以顺序读取的）
    while (data.remaining() > 0) {
      // 读取头部
      byte[] header = new byte[AdbProtocol.ADB_HEADER_LENGTH];
      data.get(header);
      int w1 = usbConnection.bulkTransfer(endpointOut, header, header.length, 5000);
      if (w1 < 0) throw new IOException("USB 头部写入失败（ret=" + w1 + "）");
      // 读取载荷
      int payloadLength = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(12);
      if (payloadLength > 0) {
        byte[] payload = new byte[payloadLength];
        data.get(payload);
        int w2 = usbConnection.bulkTransfer(endpointOut, payload, payload.length, 5000);
        if (w2 < 0) throw new IOException("USB 载荷写入失败（ret=" + w2 + "）");
      }
    }
  }

  // 默认握手阶段 15s 超时；Adb 握手完成后改为 0（无限等待），避免 USB 空闲 20s 误判断连杀掉共享会话
  private volatile int readTimeoutMs = 15000;

  public void setReadTimeout(int timeoutMs) {
    this.readTimeoutMs = timeoutMs;
  }

  @Override
  public ByteBuffer read(int size) throws InterruptedException, IOException {
    try {
      int t = readTimeoutMs;
      return t > 0 ? sourceBuffer.readWithTimeout(size, t) : sourceBuffer.read(size, null);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("USB ADB 读取被中断", e);
    } catch (IOException e) {
      throw new IOException("USB ADB 响应超时或断开：请解锁被控手机，检查是否弹出了「允许 USB 调试吗」授权框并点击允许", e);
    }
  }

  private void readBackground() {
    try {
      while (!Thread.interrupted()) {
        // 读取头部
        ByteBuffer header = readRequest(AdbProtocol.ADB_HEADER_LENGTH).order(ByteOrder.LITTLE_ENDIAN);
        if (header.remaining() < AdbProtocol.ADB_HEADER_LENGTH) throw new IOException("read error");
        sourceBuffer.write(header);
        // 读取载荷
        int payloadLength = header.getInt(12);
        if (payloadLength > 0) {
          ByteBuffer payload = readRequest(payloadLength);
          sourceBuffer.write(payload);
        }
      }
    } catch (IOException ignored) {
      sourceBuffer.close();
    }
  }

  private ByteBuffer readRequest(int len) throws IOException {
    // 获取Request
    UsbRequest request;
    if (mInRequestPool.isEmpty()) {
      request = new UsbRequest();
      request.initialize(usbConnection, endpointIn);
    } else request = mInRequestPool.removeFirst();
    ByteBuffer data = ByteBuffer.allocate(len);
    request.setClientData(data);
    // 加入异步请求
    if (!request.queue(data, len)) throw new IOException("fail to queue read UsbRequest");
    // 等待请求回应
    while (true) {
      UsbRequest wait = usbConnection.requestWait();
      if (wait == null) throw new IOException("Connection.requestWait return null");
      if (wait.getEndpoint() == endpointIn) {
        ByteBuffer clientData = (ByteBuffer) wait.getClientData();
        mInRequestPool.add(request);
        if (clientData == data) {
          data.flip();
          return data;
        }
      }
    }
  }

  @Override
  public void flush() {
  }

  private final java.util.concurrent.atomic.AtomicBoolean closeGuard = new java.util.concurrent.atomic.AtomicBoolean(false);

  @Override
  public void close() {
    if (!closeGuard.compareAndSet(false, true)) return;
    readBackgroundThread.interrupt();
    // 立即关闭读缓冲唤醒阻塞消费者；切勿向 USB OUT 端点写垃圾包（会冲垮被控 adbd 的 USB 包流导致整机 USB 重枚举）
    try { sourceBuffer.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try {
      usbConnection.close(); // close connection 同时会取消 pending UsbRequest，使 requestWait 退出
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try {
      usbConnection.releaseInterface(usbInterface);
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

}