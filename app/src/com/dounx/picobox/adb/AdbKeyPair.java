// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.adb;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Persistent 2048-bit RSA keypair + self-signed X.509 v3 certificate for
 * Android 11+ Wireless Debugging (TLS 1.3 pairing and adb-over-TLS connect).
 *
 * <p>Uses pure JDK crypto + minimal ASN.1 DER encoding (zero external
 * dependencies) so both pairing and TLS client authentication work reliably
 * on PICO OS 6 / Android 16.</p>
 */
public final class AdbKeyPair {

    private static final String KEY_FILE = "adb_wireless_key.p8";
    private static final String CERT_FILE = "adb_wireless_cert.der";
    private static final String PREFS = "picobox_wireless_adb";
    private static final String KEY_PAIRED = "paired_once";

    private static final int ANDROID_PUBKEY_MODULUS_SIZE = 256;
    private static final int ANDROID_PUBKEY_MODULUS_SIZE_WORDS = ANDROID_PUBKEY_MODULUS_SIZE / 4;
    private static final int ANDROID_PUBKEY_ENCODED_SIZE = 4 + 4 + 256 + 256 + 4; // 524 bytes

    private final RSAPrivateKey privateKey;
    private final RSAPublicKey publicKey;
    private final X509Certificate certificate;

    private AdbKeyPair(RSAPrivateKey privateKey, RSAPublicKey publicKey, X509Certificate certificate) {
        this.privateKey = privateKey;
        this.publicKey = publicKey;
        this.certificate = certificate;
    }

    /** Loads the persisted keypair + certificate, or generates and saves a fresh one. */
    public static synchronized AdbKeyPair loadOrCreate(Context ctx) throws Exception {
        File dir = ctx.getFilesDir();
        File keyFile = new File(dir, KEY_FILE);
        File certFile = new File(dir, CERT_FILE);

        if (keyFile.isFile() && certFile.isFile()) {
            try {
                byte[] keyBytes = readBytes(keyFile);
                byte[] certBytes = readBytes(certFile);
                KeyFactory kf = KeyFactory.getInstance("RSA");
                RSAPrivateKey priv = (RSAPrivateKey) kf.generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                X509Certificate cert = (X509Certificate) cf.generateCertificate(
                        new ByteArrayInputStream(certBytes));
                RSAPublicKey pub = (RSAPublicKey) cert.getPublicKey();
                if (pub.getModulus().bitLength() == 2048) {
                    return new AdbKeyPair(priv, pub, cert);
                }
            } catch (Exception ignored) {
                // Regenerate below if corrupted
            }
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();
        RSAPrivateKey priv = (RSAPrivateKey) kp.getPrivate();
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();
        byte[] certDer = buildSelfSignedCertDer(priv, pub);

        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate cert = (X509Certificate) cf.generateCertificate(
                new ByteArrayInputStream(certDer));

        writeBytes(keyFile, priv.getEncoded());
        writeBytes(certFile, certDer);
        setPairedFlag(ctx, false);
        return new AdbKeyPair(priv, pub, cert);
    }

    public static boolean isMarkedPaired(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PAIRED, false);
    }

    public static void setPairedFlag(Context ctx, boolean paired) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        prefs.edit().putBoolean(KEY_PAIRED, paired).apply();
    }

    /** Creates a TLS 1.3 SSLContext presenting this client certificate and trusting peer cert. */
    public SSLContext createSslContext() throws Exception {
        final X509Certificate[] chain = new X509Certificate[]{certificate};
        final KeyManager km = new X509ExtendedKeyManager() {
            private static final String ALIAS = "picobox-adb";

            @Override
            public String[] getClientAliases(String keyType, Principal[] issuers) {
                return new String[]{ALIAS};
            }

            @Override
            public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
                return ALIAS;
            }

            @Override
            public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
                return ALIAS;
            }

            @Override
            public String[] getServerAliases(String keyType, Principal[] issuers) {
                return null;
            }

            @Override
            public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
                return null;
            }

            @Override
            public X509Certificate[] getCertificateChain(String alias) {
                return chain;
            }

            @Override
            public PrivateKey getPrivateKey(String alias) {
                return privateKey;
            }
        };

        final TrustManager tm = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] c, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] c, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };

        SSLContext sslContext = SSLContext.getInstance("TLSv1.3");
        sslContext.init(new KeyManager[]{km}, new TrustManager[]{tm}, new SecureRandom());
        return sslContext;
    }

    /**
     * Encodes the RSA public key into AOSP {@code adb_keys} line format:
     * {@code "<base64(RSAPublicKey_524B)> picobox@pico\0"}.
     */
    public byte[] encodeAdbPublicKeyString() {
        byte[] raw = encodeAndroidRsaPublicKey(publicKey);
        String b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
        return (b64 + " picobox@pico\0").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Exact Java implementation of AOSP {@code android_pubkey_encode}
     * ({@code system/core/libcrypto_utils/android_pubkey.c}).
     */
    static byte[] encodeAndroidRsaPublicKey(RSAPublicKey pub) {
        BigInteger n = pub.getModulus();
        BigInteger e = pub.getPublicExponent();

        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0 = n.mod(r32);
        BigInteger n0inv = r32.subtract(n0.modInverse(r32));

        // rr = (2^(2048))^2 mod n = 2^4096 mod n
        BigInteger rr = BigInteger.ONE.shiftLeft(ANDROID_PUBKEY_MODULUS_SIZE * 8 * 2).mod(n);

        ByteBuffer buf = ByteBuffer.allocate(ANDROID_PUBKEY_ENCODED_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ANDROID_PUBKEY_MODULUS_SIZE_WORDS);
        buf.putInt(n0inv.intValue());
        buf.put(toLittleEndianPadded(n, ANDROID_PUBKEY_MODULUS_SIZE));
        buf.put(toLittleEndianPadded(rr, ANDROID_PUBKEY_MODULUS_SIZE));
        buf.putInt(e.intValue());
        return buf.array();
    }

    private static byte[] toLittleEndianPadded(BigInteger v, int size) {
        byte[] out = new byte[size];
        byte[] be = v.toByteArray();
        int src = be.length - 1;
        for (int i = 0; i < size && src >= 0; i++, src--) {
            out[i] = be[src];
        }
        return out;
    }

    // --------------------------------------------------------- Minimal X.509 v3 DER

    private static byte[] buildSelfSignedCertDer(RSAPrivateKey priv, RSAPublicKey pub) throws Exception {
        // sha256WithRSAEncryption OID 1.2.840.113549.1.1.11 + NULL
        byte[] algId = derSequence(
                derOid(new byte[]{0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b}),
                new byte[]{0x05, 0x00});

        // Subject / Issuer: CN=PicoBox (OID 2.5.4.3 = 55 04 03)
        byte[] cnAttr = derSequence(
                derOid(new byte[]{0x55, 0x04, 0x03}),
                derUtf8String("PicoBox"));
        byte[] name = derSequence(derSet(cnAttr));

        // Validity: 1 year ago to 20 years ahead (UTCTime YYMMDDHHMMSSZ, safe through 2049)
        long now = System.currentTimeMillis();
        long notBeforeMs = now - 86400_000L * 30L;
        long notAfterMs = Math.min(now + 86400_000L * 365L * 20L, 2524521600_000L); // <= 2049-12-31
        byte[] validity = derSequence(derUtcTime(notBeforeMs), derUtcTime(notAfterMs));

        // Positive random 64-bit serial number
        byte[] serialBytes = new byte[8];
        new SecureRandom().nextBytes(serialBytes);
        serialBytes[0] &= 0x7f;
        if (serialBytes[0] == 0) {
            serialBytes[0] = 0x01;
        }
        byte[] serial = derInteger(serialBytes);

        // Version [0] EXPLICIT INTEGER 2 (X.509 v3)
        byte[] version = derExplicit(0, derInteger(new byte[]{0x02}));

        // SubjectPublicKeyInfo is already valid DER from RSAPublicKey.getEncoded()
        byte[] spki = pub.getEncoded();

        byte[] tbs = derSequence(version, serial, algId, name, validity, name, spki);

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(priv);
        sig.update(tbs);
        byte[] sigBytes = sig.sign();

        return derSequence(tbs, algId, derBitString(sigBytes));
    }

    private static byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        writeDerLength(out, content.length);
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static byte[] derSequence(byte[]... items) {
        return derTag(0x30, concat(items));
    }

    private static byte[] derSet(byte[]... items) {
        return derTag(0x31, concat(items));
    }

    private static byte[] derExplicit(int tagNo, byte[] content) {
        return derTag(0xa0 | tagNo, content);
    }

    private static byte[] derOid(byte[] oidBytes) {
        return derTag(0x06, oidBytes);
    }

    private static byte[] derUtf8String(String s) {
        return derTag(0x0c, s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] derUtcTime(long epochMs) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        return derTag(0x17, fmt.format(new Date(epochMs)).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derInteger(byte[] positiveBytes) {
        int off = 0;
        while (off < positiveBytes.length - 1 && positiveBytes[off] == 0 && (positiveBytes[off + 1] & 0x80) == 0) {
            off++;
        }
        boolean needPad = (positiveBytes[off] & 0x80) != 0;
        byte[] body = new byte[(positiveBytes.length - off) + (needPad ? 1 : 0)];
        System.arraycopy(positiveBytes, off, body, needPad ? 1 : 0, positiveBytes.length - off);
        return derTag(0x02, body);
    }

    private static byte[] derBitString(byte[] bytes) {
        byte[] body = new byte[bytes.length + 1];
        body[0] = 0x00;
        System.arraycopy(bytes, 0, body, 1, bytes.length);
        return derTag(0x03, body);
    }

    private static void writeDerLength(ByteArrayOutputStream out, int len) {
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else if (len < 65536) {
            out.write(0x82);
            out.write((len >> 8) & 0xff);
            out.write(len & 0xff);
        } else {
            out.write(0x83);
            out.write((len >> 16) & 0xff);
            out.write((len >> 8) & 0xff);
            out.write(len & 0xff);
        }
    }

    private static byte[] concat(byte[]... arrays) {
        int total = 0;
        for (byte[] a : arrays) {
            total += a.length;
        }
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, out, pos, a.length);
            pos += a.length;
        }
        return out;
    }

    private static byte[] readBytes(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void writeBytes(File f, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
        f.setReadable(false, false);
        f.setReadable(true, true);
        f.setWritable(false, false);
        f.setWritable(true, true);
    }
}
