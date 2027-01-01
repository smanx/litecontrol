package top.saymzx.easycontrol.app.adb;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;

public class TcpChannel implements AdbChannel {
  private final Socket socket;
  private InputStream inputStream;
  private OutputStream outputStream;

  public TcpChannel(String host, int port) throws IOException {
    this(host, port, 0, 0);
  }

  // socketBufferSize > 0 时使用指定 TCP 收发缓冲（投屏低延迟连接用小缓冲，文件传输用大缓冲）
  public TcpChannel(String host, int port, int socketBufferSize) throws IOException {
    this(host, port, socketBufferSize, 0);
  }

  // readTimeoutMs > 0 时启用 SO_TIMEOUT：拉取专用连接在握手/等待同步数据时若长期无字节返回会抛
  // SocketTimeoutException，配合看门狗避免真机网络异常时永久阻塞在 read()。
  public TcpChannel(String host, int port, int socketBufferSize, int readTimeoutMs) throws IOException {
    socket = new Socket();
    try {
      // 显式连接超时：避免部分真机在 WiFi 睡眠/路由异常时 connect() 长时间无响应且无任何报错
      socket.connect(new InetSocketAddress(host, port), 10000);
      if (readTimeoutMs > 0) socket.setSoTimeout(readTimeoutMs);
      // 关闭 Nagle：触摸/控制是小包，Nagle 会等待 ACK 累积小包，带来最高 40ms 延迟。
      // 视频/音频/控制都走这条 TCP 连接，关闭后三路延迟都降低。
      socket.setTcpNoDelay(true);
      try { socket.setKeepAlive(true); } catch (Exception ignored) { }
      try {
        int buf = socketBufferSize > 0 ? socketBufferSize : 512 * 1024;
        socket.setSendBufferSize(buf);
        socket.setReceiveBufferSize(buf);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      inputStream = socket.getInputStream();
      outputStream = socket.getOutputStream();
    } catch (IOException e) {
      try { socket.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      throw e;
    }
  }

  public Socket getSocket() { return socket; }

  // 动态调整读超时（握手阶段建议 5~8s 防挂死，长连接建立后可设为 0 关闭）
  public void setReadTimeout(int timeoutMs) throws IOException {
    socket.setSoTimeout(timeoutMs);
    if (tlsSocket != null) tlsSocket.setSoTimeout(timeoutMs);
  }

  private volatile javax.net.ssl.SSLSocket tlsSocket;

  // 完成明文 CNXN -> STLS 协商后，把底层流切换到已握手的 SSLSocket 加密流
  public void upgradeToTls(javax.net.ssl.SSLSocket sslSocket) throws IOException {
    this.tlsSocket = sslSocket;
    this.inputStream = sslSocket.getInputStream();
    this.outputStream = sslSocket.getOutputStream();
  }

  @Override
  public void write(ByteBuffer data) throws IOException {
    if (data.hasArray()) {
      outputStream.write(data.array(), data.arrayOffset() + data.position(), data.remaining());
    } else {
      byte[] tmp = new byte[data.remaining()];
      data.duplicate().get(tmp);
      outputStream.write(tmp);
    }
  }

  @Override
  public void flush() throws IOException {
    outputStream.flush();
  }

  @Override
  public ByteBuffer read(int size) throws IOException {
    byte[] buffer = new byte[size];
    int bytesRead = 0;
    while (bytesRead < size) {
      int read = inputStream.read(buffer, bytesRead, size - bytesRead);
      if (read == -1) {
        // 必须抛 EOF：原实现 break 后返回尾部补 0 的数组，handleIn 会把它解析成 command=0 的消息
        // 并在已断开的 socket 上空转，既不退出也不关闭流，导致上层永久卡在读数据/等关闭。
        throw new EOFException("adb channel closed");
      }
      bytesRead += read;
    }
    return ByteBuffer.wrap(buffer);
  }

  @Override
  public void close() {
    // 先关底层 socket 立即解除阻塞读写，避免 SSLSocket close_notify 对端不读时卡在优雅关闭上
    try { socket.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try { if (tlsSocket != null && tlsSocket != socket) tlsSocket.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try {
      if (inputStream != null) inputStream.close();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    try {
      if (outputStream != null) outputStream.close();
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }
}
