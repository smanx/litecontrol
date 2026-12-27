package top.saymzx.easycontrol.app.adb;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * 纯 Java 轻量自签名 X.509 v3 证书生成与 SSLContext 构建（无第三方库，保持 APK 体积轻量）。
 * 用于 ADB 无线配对阶段的 TLS 1.3 通道及配对后的 ADB over TLS (STLS) 双向证书认证。
 */
public final class TlsCertHelper {
  private static volatile PrivateKey cachedKey;
  private static volatile PublicKey cachedPub;
  private static volatile X509Certificate cachedCert;

  private TlsCertHelper() {}

  public static synchronized X509Certificate getOrCreateCert(PrivateKey privateKey) throws Exception {
    PublicKey publicKey = derivePublicKey(privateKey);
    if (cachedCert != null && privateKey.equals(cachedKey) && publicKey.equals(cachedPub)) {
      return cachedCert;
    }
    X509Certificate cert = generateSelfSigned(privateKey, publicKey);
    cachedKey = privateKey;
    cachedPub = publicKey;
    cachedCert = cert;
    return cert;
  }

  public static PublicKey derivePublicKey(PrivateKey privateKey) throws Exception {
    if (privateKey instanceof RSAPrivateCrtKey) {
      RSAPrivateCrtKey crt = (RSAPrivateCrtKey) privateKey;
      return KeyFactory.getInstance("RSA").generatePublic(
        new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
    }
    throw new IllegalArgumentException("Only RSA private key supported for ADB TLS");
  }

  private static X509Certificate generateSelfSigned(PrivateKey pk, PublicKey pub) throws Exception {
    // AlgorithmIdentifier: SHA256withRSA (1.2.840.113549.1.1.11) + NULL
    byte[] algId = derSeq(derTlv(0x06, new byte[]{0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b}),
      derTlv(0x05, new byte[0]));
    byte[] cnName = derName("adb-client");

    byte[] serial = new byte[16];
    new SecureRandom().nextBytes(serial);
    serial[0] &= 0x7f;

    ByteArrayOutputStream tbs = new ByteArrayOutputStream();
    tbs.write(derTlv(0xa0, derTlv(0x02, new byte[]{0x02}))); // [0] EXPLICIT version = v3 (2)
    tbs.write(derInt(new BigInteger(1, serial)));
    tbs.write(algId);
    tbs.write(cnName); // issuer
    ByteArrayOutputStream validity = new ByteArrayOutputStream();
    validity.write(derTlv(0x18, "20240101000000Z".getBytes(StandardCharsets.US_ASCII)));
    validity.write(derTlv(0x18, "20490101000000Z".getBytes(StandardCharsets.US_ASCII)));
    tbs.write(derSeq(validity.toByteArray()));
    tbs.write(cnName); // subject
    tbs.write(pub.getEncoded()); // subjectPublicKeyInfo 本身就是完整 SPKI DER SEQUENCE

    byte[] tbsBytes = derSeq(tbs.toByteArray());
    Signature sig = Signature.getInstance("SHA256withRSA");
    sig.initSign(pk);
    sig.update(tbsBytes);
    byte[] sigBytes = sig.sign();

    ByteArrayOutputStream cert = new ByteArrayOutputStream();
    cert.write(tbsBytes);
    cert.write(algId);
    byte[] bitString = new byte[sigBytes.length + 1];
    bitString[0] = 0; // unused bits = 0
    System.arraycopy(sigBytes, 0, bitString, 1, sigBytes.length);
    cert.write(derTlv(0x03, bitString));

    return (X509Certificate) CertificateFactory.getInstance("X.509")
      .generateCertificate(new ByteArrayInputStream(derSeq(cert.toByteArray())));
  }

  private static byte[] derName(String cn) {
    byte[] oidCommonName = derTlv(0x06, new byte[]{0x55, 0x04, 0x03}); // 2.5.4.3
    byte[] value = derTlv(0x0c, cn.getBytes(StandardCharsets.UTF_8)); // UTF8String
    return derSeq(derSet(derSeq(oidCommonName, value)));
  }

  private static byte[] derInt(BigInteger v) {
    byte[] b = v.toByteArray();
    return derTlv(0x02, b);
  }

  private static byte[] derSeq(byte[]... parts) { return derContainer(0x30, parts); }
  private static byte[] derSet(byte[]... parts) { return derContainer(0x31, parts); }

  private static byte[] derContainer(int tag, byte[]... parts) {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    for (byte[] p : parts) b.write(p, 0, p.length);
    return derTlv(tag, b.toByteArray());
  }

  private static byte[] derTlv(int tag, byte[] content) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(tag);
    int len = content.length;
    if (len < 128) {
      out.write(len);
    } else if (len < 256) {
      out.write(0x81); out.write(len);
    } else {
      out.write(0x82); out.write((len >> 8) & 0xff); out.write(len & 0xff);
    }
    out.write(content, 0, len);
    return out.toByteArray();
  }

  public static SSLContext createSslContext(PrivateKey privateKey, X509Certificate cert) throws Exception {
    final PrivateKey fKey = privateKey;
    final X509Certificate fCert = cert;
    KeyManager[] kms = new KeyManager[]{ new javax.net.ssl.X509ExtendedKeyManager() {
      private boolean isRsa(String kt) { return kt != null && kt.toUpperCase().startsWith("RSA"); }
      @Override public String[] getClientAliases(String keyType, java.security.Principal[] issuers) {
        return isRsa(keyType) ? new String[]{"adb-client"} : null;
      }
      @Override public String chooseClientAlias(String[] keyTypes, java.security.Principal[] issuers, java.net.Socket socket) {
        if (keyTypes != null) {
          for (String kt : keyTypes) if (isRsa(kt)) return "adb-client";
        }
        return null;
      }
      @Override public String chooseEngineClientAlias(String[] keyTypes, java.security.Principal[] issuers, javax.net.ssl.SSLEngine engine) {
        return chooseClientAlias(keyTypes, issuers, null);
      }
      @Override public String[] getServerAliases(String keyType, java.security.Principal[] issuers) {
        return isRsa(keyType) ? new String[]{"adb-client"} : null;
      }
      @Override public String chooseServerAlias(String keyType, java.security.Principal[] issuers, java.net.Socket socket) {
        return isRsa(keyType) ? "adb-client" : null;
      }
      @Override public X509Certificate[] getCertificateChain(String alias) {
        return new X509Certificate[]{fCert};
      }
      @Override public PrivateKey getPrivateKey(String alias) { return fKey; }
    }};
    TrustManager[] tms = new TrustManager[]{ new X509TrustManager() {
      @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
      @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
      @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }};
    SSLContext ctx = SSLContext.getInstance("TLS");
    ctx.init(kms, tms, new SecureRandom());
    return ctx;
  }
}
