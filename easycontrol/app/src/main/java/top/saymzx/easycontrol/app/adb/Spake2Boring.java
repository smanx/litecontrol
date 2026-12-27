package top.saymzx.easycontrol.app.adb;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * BoringSSL 的 SPAKE2（Edwards25519）纯 Java 精简实现（用于 ADB 无线配对码）。
 * 与 crypto/curve25519/spake25519.cc 字节级对齐：
 * - ephemeral = sc_reduce(64随机字节) * 8；
 * - password_scalar = sc_reduce(SHA512(password)) 后按 BoringSSL 兼容修正清低 3 位（加 L/2L/4L）；
 * - Alice 用 M 掩码，解掩码时减 w*N；transcript 为 6 个字段各加 8 字节小端长度前缀的 SHA-512。
 */
public final class Spake2Boring {
  private static final BigInteger P_FIELD = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
  private static final BigInteger L_ORDER = BigInteger.ONE.shiftLeft(252)
      .add(new BigInteger("27742317777372353535851937790883648493"));
  private static final BigInteger D_CURVE = BigInteger.valueOf(-121665)
      .multiply(BigInteger.valueOf(121666).modInverse(P_FIELD)).mod(P_FIELD);
  private static final BigInteger TWO_D = D_CURVE.shiftLeft(1).mod(P_FIELD);
  private static final BigInteger SQRT_M1 = BigInteger.valueOf(2)
      .modPow(P_FIELD.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)), P_FIELD);

  private static final byte[] M_BYTES = hexToBytes("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e");
  private static final byte[] N_BYTES = hexToBytes("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778");
  private static final byte[] BASE_BYTES = hexToBytes("5866666666666666666666666666666666666666666666666666666666666666");

  private static final Point BASE = decode(BASE_BYTES);
  private static final Point M = decode(M_BYTES);
  private static final Point N = decode(N_BYTES);
  private static final Point IDENTITY = new Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);

  private final boolean alice;
  private final byte[] myName;
  private final byte[] theirName;
  private BigInteger privateScalar;
  private BigInteger passwordScalar;
  private byte[] passwordHash;
  private byte[] myMessage;
  private boolean processed = false;

  public Spake2Boring(boolean alice, byte[] myName, byte[] theirName) {
    this.alice = alice;
    this.myName = myName;
    this.theirName = theirName;
  }

  public byte[] generateMessage(byte[] password) throws Exception {
    byte[] random64 = new byte[64];
    new SecureRandom().nextBytes(random64);
    privateScalar = fromLittleEndian(random64).mod(L_ORDER).shiftLeft(3);

    passwordHash = MessageDigest.getInstance("SHA-512").digest(password);
    BigInteger w = fromLittleEndian(passwordHash).mod(L_ORDER);
    // BoringSSL password scalar hack：条件加 L、2L、4L 使低三位清零（模 L 等价）
    if (w.testBit(0)) w = w.add(L_ORDER);
    if ((w.shiftRight(1)).testBit(0)) w = w.add(L_ORDER.shiftLeft(1));
    if ((w.shiftRight(2)).testBit(0)) w = w.add(L_ORDER.shiftLeft(2));
    passwordScalar = w;

    Point mask = scalarMult(w, alice ? M : N);
    Point pStar = add(scalarMult(privateScalar, BASE), mask);
    myMessage = encode(pStar);
    return myMessage.clone();
  }

  /** 返回 64 字节共享密钥（错误配对码也会返回一个不同 key，在后续 AES-GCM tag 校验失败时暴露）。 */
  public byte[] processMessage(byte[] theirMsg) throws Exception {
    if (myMessage == null || processed) throw new IllegalStateException("wrong spake state");
    processed = true;
    if (theirMsg == null || theirMsg.length != 32) throw new IllegalArgumentException("peer message must be 32 bytes");
    Point peerPoint = decode(theirMsg);
    Point peerMask = scalarMult(passwordScalar, alice ? N : M);
    Point unmasked = add(peerPoint, negate(peerMask));
    Point dhPoint = scalarMult(privateScalar, unmasked);
    byte[] sharedEncoded = encode(dhPoint);

    MessageDigest sha = MessageDigest.getInstance("SHA-512");
    if (alice) {
      updateWithLen(sha, myName);
      updateWithLen(sha, theirName);
      updateWithLen(sha, myMessage);
      updateWithLen(sha, theirMsg);
    } else {
      updateWithLen(sha, theirName);
      updateWithLen(sha, myName);
      updateWithLen(sha, theirMsg);
      updateWithLen(sha, myMessage);
    }
    updateWithLen(sha, sharedEncoded);
    updateWithLen(sha, passwordHash);
    return sha.digest();
  }

  private static void updateWithLen(MessageDigest md, byte[] data) {
    long len = data.length;
    for (int i = 0; i < 8; i++) {
      md.update((byte) ((len >>> (8 * i)) & 0xff));
    }
    md.update(data);
  }

  private static class Point {
    final BigInteger x, y, z, t;
    Point(BigInteger x, BigInteger y, BigInteger z, BigInteger t) {
      this.x = x.mod(P_FIELD);
      this.y = y.mod(P_FIELD);
      this.z = z.mod(P_FIELD);
      this.t = t.mod(P_FIELD);
    }
  }

  // 扩展坐标完全加法公式（a = -1，来自 Edwards25519 reference）
  private static Point add(Point p, Point q) {
    BigInteger a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(P_FIELD);
    BigInteger b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(P_FIELD);
    BigInteger c = p.t.multiply(TWO_D).multiply(q.t).mod(P_FIELD);
    BigInteger d = p.z.shiftLeft(1).multiply(q.z).mod(P_FIELD);
    BigInteger e = b.subtract(a).mod(P_FIELD);
    BigInteger f = d.subtract(c).mod(P_FIELD);
    BigInteger g = d.add(c).mod(P_FIELD);
    BigInteger h = b.add(a).mod(P_FIELD);
    return new Point(e.multiply(f), g.multiply(h), f.multiply(g), e.multiply(h));
  }

  private static Point negate(Point p) {
    return new Point(P_FIELD.subtract(p.x), p.y, p.z, P_FIELD.subtract(p.t));
  }

  private static Point scalarMult(BigInteger k, Point pt) {
    if (k.signum() < 0) return scalarMult(k.negate(), negate(pt));
    Point out = IDENTITY;
    for (int i = k.bitLength() - 1; i >= 0; i--) {
      out = add(out, out);
      if (k.testBit(i)) out = add(out, pt);
    }
    return out;
  }

  private static byte[] encode(Point p) {
    BigInteger zInv = p.z.modPow(P_FIELD.subtract(BigInteger.valueOf(2)), P_FIELD);
    BigInteger x = p.x.multiply(zInv).mod(P_FIELD);
    BigInteger y = p.y.multiply(zInv).mod(P_FIELD);
    if (x.testBit(0)) y = y.setBit(255);
    return toLittleEndian(y, 32);
  }

  private static Point decode(byte[] bytes) {
    if (bytes == null || bytes.length != 32) throw new IllegalArgumentException("bad point size");
    BigInteger val = fromLittleEndian(bytes);
    boolean xSign = val.testBit(255);
    BigInteger y = val.clearBit(255);
    BigInteger y2 = y.multiply(y).mod(P_FIELD);
    BigInteger u = y2.subtract(BigInteger.ONE).mod(P_FIELD);
    BigInteger v = D_CURVE.multiply(y2).add(BigInteger.ONE).mod(P_FIELD);
    BigInteger x2 = u.multiply(v.modPow(P_FIELD.subtract(BigInteger.valueOf(2)), P_FIELD)).mod(P_FIELD);
    BigInteger x = x2.modPow(P_FIELD.add(BigInteger.valueOf(3)).divide(BigInteger.valueOf(8)), P_FIELD);
    if (!x.multiply(x).mod(P_FIELD).equals(x2)) {
      x = x.multiply(SQRT_M1).mod(P_FIELD);
    }
    if (!x.multiply(x).mod(P_FIELD).equals(x2)) {
      throw new IllegalArgumentException("point not on Ed25519 curve");
    }
    if (x.testBit(0) != xSign) x = P_FIELD.subtract(x);
    if (x.signum() == 0 && xSign) throw new IllegalArgumentException("invalid x=0 sign");
    return new Point(x, y, BigInteger.ONE, x.multiply(y));
  }

  private static BigInteger fromLittleEndian(byte[] bytes) {
    byte[] be = new byte[bytes.length];
    for (int i = 0; i < bytes.length; i++) be[bytes.length - 1 - i] = bytes[i];
    return new BigInteger(1, be);
  }

  private static byte[] toLittleEndian(BigInteger value, int len) {
    byte[] be = value.toByteArray();
    byte[] out = new byte[len];
    for (int i = 0; i < len; i++) {
      int beIdx = be.length - 1 - i;
      out[i] = beIdx >= 0 ? be[beIdx] : 0;
    }
    return out;
  }

  private static byte[] hexToBytes(String hex) {
    byte[] out = new byte[hex.length() / 2];
    for (int i = 0; i < out.length; i++) {
      out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
    }
    return out;
  }
}
