package top.saymzx.easycontrol.app.adb;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

/**
 * Android 11+ 无线调试「配对码」配对流程（纯 Java + 系统 SSL/JCE，无第三方库）：
 * 1. 连接配对专用 IP:端口，直接进行 TLS 1.3 自签名证书握手（双方均信任对方证书，认证由后续 PAKE 保证）；
 * 2. 通过系统 SSLSockets.exportKeyingMaterial 导出 64 字节会话密钥材料（label "adb-label\0"）；
 * 3. SPAKE2（BoringSSL 变体，角色 Alice）密码 = 6 位配对码 ASCII || 64 字节导出材料，交换 32 字节 SPAKE2 消息；
 * 4. HKDF-SHA256 派生 16 字节 AES-128-GCM 密钥，加密交换 8192 字节 PeerInfo（内含本机 ADB base64 公钥）；
 * 5. 能成功解密对端加密 PeerInfo 并校验通过 GCM tag，即表示配对码正确且 adbd 已将本机公钥写入 adb_keys。
 */
public final class AdbWirelessPair {
  private static final byte[] CLIENT_NAME = new byte[16];
  private static final byte[] SERVER_NAME = new byte[16];
  static {
    byte[] c = "adb pair client".getBytes(StandardCharsets.US_ASCII);
    byte[] s = "adb pair server".getBytes(StandardCharsets.US_ASCII);
    System.arraycopy(c, 0, CLIENT_NAME, 0, 15); // 第 16 字节保持 \0
    System.arraycopy(s, 0, SERVER_NAME, 0, 15); // 第 16 字节保持 \0
  }

  private AdbWirelessPair() {}

  public static boolean isSystemSupported() {
    return android.os.Build.VERSION.SDK_INT >= 29; // SSLSockets.exportKeyingMaterial 自 API 29 提供
  }

  public static void pair(String host, int pairPort, String code, AdbKeyPair keyPair, int timeoutMs) throws Exception {
    if (!isSystemSupported()) {
      throw new Exception("Pairing code requires Android 10+ on controller");
    }
    if (code == null || code.trim().isEmpty()) throw new Exception("Pairing code is empty");

    X509Certificate cert = TlsCertHelper.getOrCreateCert(keyPair.getPrivateKey());
    SSLContext sslContext = TlsCertHelper.createSslContext(keyPair.getPrivateKey(), cert);

    Socket raw = new Socket();
    try {
      raw.connect(new InetSocketAddress(host, pairPort), timeoutMs);
      raw.setTcpNoDelay(true);

      SSLSocket ssl = (SSLSocket) sslContext.getSocketFactory().createSocket(raw, host, pairPort, true);
      ssl.setUseClientMode(true);
      ssl.setSoTimeout(timeoutMs);
      SSLParameters params = ssl.getSSLParameters();
      params.setProtocols(new String[]{"TLSv1.3"});
      ssl.setSSLParameters(params);
      ssl.startHandshake();

      byte[] exported = exportTlsKeyingMaterial(ssl);
      String cleanCode = code.trim();
      byte[] codeBytes = cleanCode.getBytes(StandardCharsets.US_ASCII);
      byte[] password = new byte[codeBytes.length + exported.length];
      System.arraycopy(codeBytes, 0, password, 0, codeBytes.length);
      System.arraycopy(exported, 0, password, codeBytes.length, exported.length);

      Spake2Boring spake = new Spake2Boring(true, CLIENT_NAME, SERVER_NAME);
      byte[] mySpakeMsg = spake.generateMessage(password);

      InputStream in = ssl.getInputStream();
      OutputStream out = ssl.getOutputStream();

      // 1. 交换 SPAKE2 消息（客户端先写后读）
      writePairPacket(out, 0, mySpakeMsg);
      Packet spakeResp = readPairPacket(in);
      if (spakeResp.type != 0 || spakeResp.data.length != 32) {
        throw new Exception("Unexpected SPAKE2 response packet");
      }
      byte[] spakeKey = spake.processMessage(spakeResp.data);
      byte[] aesKey = hkdfSha256_16(spakeKey, "adb pairing_auth aes-128-gcm key".getBytes(StandardCharsets.US_ASCII));

      // 2. 构造并加密本机 PeerInfo（type=0 ADB_RSA_PUB_KEY，data 为 adb base64 公钥字符串，NUL 结尾）
      byte[] peerInfo = new byte[8192];
      peerInfo[0] = 0;
      String pubStr = new String(keyPair.publicKeyBytes, StandardCharsets.US_ASCII).trim();
      byte[] pubBytes = pubStr.getBytes(StandardCharsets.US_ASCII);
      if (pubBytes.length > 8189) throw new Exception("Public key too large for PeerInfo");
      System.arraycopy(pubBytes, 0, peerInfo, 1, pubBytes.length);

      byte[] nonceZero = new byte[12]; // 首帧 nonce 全 0（收发各自独立初始为 0）
      Cipher enc = Cipher.getInstance("AES/GCM/NoPadding");
      enc.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(128, nonceZero));
      byte[] encPeer = enc.doFinal(peerInfo);
      writePairPacket(out, 1, encPeer);

      // 3. 读取并解密对端加密 PeerInfo；GCM tag 校验通过才代表配对码匹配
      Packet peerResp = readPairPacket(in);
      if (peerResp.type != 1 || peerResp.data.length <= 16) {
        throw new Exception("Pairing rejected by target (wrong code or dialog closed)");
      }
      Cipher dec = Cipher.getInstance("AES/GCM/NoPadding");
      dec.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(128, new byte[12]));
      byte[] plainPeer = dec.doFinal(peerResp.data); // tag 校验失败抛 AEADBadTagException
      if (plainPeer.length != 8192) throw new Exception("Invalid peer info length");

      try { ssl.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    } finally {
      try { raw.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
  }

  private static byte[] exportTlsKeyingMaterial(SSLSocket ssl) throws Exception {
    try {
      Class<?> cls = Class.forName("android.net.ssl.SSLSockets");
      Method m = cls.getMethod("exportKeyingMaterial", SSLSocket.class, String.class, byte[].class, int.class);
      Object res = m.invoke(null, ssl, "adb-label\u0000", null, 64);
      if (res instanceof byte[] && ((byte[]) res).length == 64) return (byte[]) res;
      throw new Exception("Invalid exported keying material");
    } catch (Exception e) {
      Throwable cause = e.getCause() != null ? e.getCause() : e;
      throw new Exception("TLS keying material export failed: " + cause.getMessage(), cause);
    }
  }

  private static void writePairPacket(OutputStream out, int type, byte[] payload) throws Exception {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    b.write(1); // version 1
    b.write(type & 0xff);
    int len = payload.length;
    b.write((len >>> 24) & 0xff);
    b.write((len >>> 16) & 0xff);
    b.write((len >>> 8) & 0xff);
    b.write(len & 0xff);
    out.write(b.toByteArray());
    out.write(payload);
    out.flush();
  }

  private static class Packet {
    final int type;
    final byte[] data;
    Packet(int type, byte[] data) { this.type = type; this.data = data; }
  }

  private static Packet readPairPacket(InputStream in) throws Exception {
    DataInputStream dis = new DataInputStream(in);
    byte[] header = new byte[6];
    dis.readFully(header);
    if ((header[0] & 0xff) != 1) throw new Exception("Unsupported pairing header version");
    int type = header[1] & 0xff;
    int len = ((header[2] & 0xff) << 24) | ((header[3] & 0xff) << 16) | ((header[4] & 0xff) << 8) | (header[5] & 0xff);
    if (len <= 0 || len > 16384) throw new Exception("Invalid pairing payload size: " + len);
    byte[] data = new byte[len];
    dis.readFully(data);
    return new Packet(type, data);
  }

  // RFC 5869 HKDF-SHA256，L=16：空 salt 等价于 32 字节零，单轮 T(1) 即够 16 字节
  private static byte[] hkdfSha256_16(byte[] ikm, byte[] info) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
    byte[] prk = mac.doFinal(ikm);
    mac.init(new SecretKeySpec(prk, "HmacSHA256"));
    mac.update(info);
    mac.update((byte) 1);
    byte[] t1 = mac.doFinal();
    return Arrays.copyOf(t1, 16);
  }
}
