// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.adb;

import android.net.ssl.SSLSockets;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * Android 11+ Wireless Debugging Pairing client (exact AOSP
 * {@code pairing_connection.cpp} + {@code pairing_auth.cpp} protocol).
 *
 * <p>Runs completely in-app over localhost TLS 1.3 + SPAKE2 + AES-128-GCM,
 * eliminating any dependency on system notification inline-reply.</p>
 */
public final class AdbPairingClient {

    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int READ_TIMEOUT_MS = 10000;

    private static final byte HEADER_VERSION = 1;
    private static final byte TYPE_SPAKE2_MSG = 0;
    private static final byte TYPE_PEER_INFO = 1;

    private static final int MAX_PEER_INFO_SIZE = 8192;
    private static final int MAX_PAYLOAD_SIZE = MAX_PEER_INFO_SIZE * 2;
    private static final byte PEER_INFO_ADB_RSA_PUB_KEY = 0;

    private static final String EXPORT_KEY_LABEL = "adb-label\0";
    private static final int EXPORT_KEY_LEN = 64;

    // Note: AOSP pairing_auth.cpp passes sizeof(kClientName) INCLUDING trailing NUL!
    private static final byte[] CLIENT_NAME = "adb pair client\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SERVER_NAME = "adb pair server\0".getBytes(StandardCharsets.US_ASCII);

    // Note: AOSP aes_128_gcm.cpp passes sizeof(info) - 1 EXCLUDING trailing NUL!
    private static final byte[] HKDF_INFO =
            "adb pairing_auth aes-128-gcm key".getBytes(StandardCharsets.US_ASCII);

    private AdbPairingClient() {
    }

    /**
     * Pairs {@code keyPair} with local {@code adbd} wireless pairing server at
     * {@code host:port} using the 6-digit {@code pairingCode}.
     */
    public static void pair(String host, int port, String pairingCode, AdbKeyPair keyPair)
            throws IOException {
        if (port <= 0 || port > 65535) {
            throw new IOException("配对端口无效");
        }
        String code = pairingCode == null ? "" : pairingCode.trim();
        if (code.isEmpty()) {
            throw new IOException("请输入 6 位配对码");
        }

        SSLContext sslCtx;
        try {
            sslCtx = keyPair.createSslContext();
        } catch (Exception e) {
            throw new IOException("初始化 TLS 密钥失败: " + e.getMessage(), e);
        }

        Socket raw = new Socket();
        SSLSocket ssl = null;
        try {
            raw.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(READ_TIMEOUT_MS);

            ssl = (SSLSocket) sslCtx.getSocketFactory().createSocket(raw, host, port, true);
            ssl.setEnabledProtocols(new String[]{"TLSv1.3"});
            ssl.setUseClientMode(true);
            ssl.setSoTimeout(READ_TIMEOUT_MS);
            ssl.startHandshake();

            // 1. Export 64-byte TLS keying material bound to this TLS 1.3 session
            byte[] exported = SSLSockets.exportKeyingMaterial(ssl, EXPORT_KEY_LABEL, null, EXPORT_KEY_LEN);
            if (exported == null || exported.length != EXPORT_KEY_LEN) {
                throw new IOException("TLS 密钥导出失败");
            }

            byte[] codeBytes = code.getBytes(StandardCharsets.UTF_8);
            byte[] spakePassword = new byte[codeBytes.length + exported.length];
            System.arraycopy(codeBytes, 0, spakePassword, 0, codeBytes.length);
            System.arraycopy(exported, 0, spakePassword, codeBytes.length, exported.length);

            DataInputStream in = new DataInputStream(ssl.getInputStream());
            DataOutputStream out = new DataOutputStream(ssl.getOutputStream());

            // 2. SPAKE2 key exchange
            Spake25519 spake = new Spake25519(Spake25519.ROLE_ALICE, CLIENT_NAME, SERVER_NAME);
            byte[] ourMsg = spake.generateMsg(spakePassword);
            writePacket(out, TYPE_SPAKE2_MSG, ourMsg);

            byte[] theirMsg = readPacket(in, TYPE_SPAKE2_MSG);
            byte[] sharedKey;
            try {
                sharedKey = spake.processMsg(theirMsg);
            } catch (Exception e) {
                throw new IOException("SPAKE2 握手失败: " + e.getMessage(), e);
            }

            // 3. Derive 16-byte AES-128-GCM key via HKDF-SHA256
            byte[] aesKey;
            try {
                aesKey = hkdfSha256(sharedKey, HKDF_INFO, 16);
            } catch (Exception e) {
                throw new IOException("密钥派生失败: " + e.getMessage(), e);
            }

            // 4. Build and encrypt 8192-byte PeerInfo containing our ADB RSA public key
            byte[] peerInfo = new byte[MAX_PEER_INFO_SIZE];
            peerInfo[0] = PEER_INFO_ADB_RSA_PUB_KEY;
            byte[] adbPubKey = keyPair.encodeAdbPublicKeyString();
            System.arraycopy(adbPubKey, 0, peerInfo, 1,
                    Math.min(adbPubKey.length, MAX_PEER_INFO_SIZE - 1));

            byte[] encPeerInfo;
            try {
                encPeerInfo = aesGcmEncrypt(aesKey, 0L, peerInfo);
            } catch (Exception e) {
                throw new IOException("加密公钥失败: " + e.getMessage(), e);
            }
            writePacket(out, TYPE_PEER_INFO, encPeerInfo);

            // 5. Read and authenticate server's encrypted PeerInfo (verifies pairing code matched!)
            byte[] theirEncPeerInfo;
            try {
                theirEncPeerInfo = readPacket(in, TYPE_PEER_INFO);
            } catch (EOFException e) {
                throw new IOException("配对码错误或配对弹窗已关闭", e);
            }
            try {
                aesGcmDecrypt(aesKey, 0L, theirEncPeerInfo);
            } catch (AEADBadTagException e) {
                throw new IOException("配对码错误，请核对后重试", e);
            } catch (Exception e) {
                throw new IOException("验证服务端响应失败: " + e.getMessage(), e);
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("配对失败: " + e.getMessage(), e);
        } finally {
            closeQuietly(ssl);
            closeQuietly(raw);
        }
    }

    private static void writePacket(DataOutputStream out, byte type, byte[] payload) throws IOException {
        out.writeByte(HEADER_VERSION);
        out.writeByte(type);
        out.writeInt(payload.length); // network byte order (big-endian)
        out.write(payload);
        out.flush();
    }

    private static byte[] readPacket(DataInputStream in, byte expectedType) throws IOException {
        byte version = in.readByte();
        byte type = in.readByte();
        int len = in.readInt();
        if (version != HEADER_VERSION) {
            throw new IOException("不支持的配对协议版本: " + (version & 0xff));
        }
        if (type != expectedType) {
            throw new IOException("配对包类型异常: " + (type & 0xff));
        }
        if (len <= 0 || len > MAX_PAYLOAD_SIZE) {
            throw new IOException("配对包长度异常: " + len);
        }
        byte[] payload = new byte[len];
        in.readFully(payload);
        return payload;
    }

    /** RFC 5869 HKDF-SHA256 with empty salt (32 zero bytes). */
    static byte[] hkdfSha256(byte[] ikm, byte[] info, int outLen) throws Exception {
        Mac hmac = Mac.getInstance("HmacSHA256");
        // Extract: PRK = HMAC-SHA256(salt=zeros(32), IKM)
        hmac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = hmac.doFinal(ikm);

        // Expand: T(1) = HMAC-SHA256(PRK, info || 0x01)
        hmac.init(new SecretKeySpec(prk, "HmacSHA256"));
        hmac.update(info);
        hmac.update((byte) 0x01);
        byte[] t1 = hmac.doFinal();
        return Arrays.copyOf(t1, outLen);
    }

    private static byte[] aesGcmEncrypt(byte[] key, long seq, byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,
                new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, sequenceNonce(seq)));
        return cipher.doFinal(plain);
    }

    private static byte[] aesGcmDecrypt(byte[] key, long seq, byte[] ct) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,
                new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, sequenceNonce(seq)));
        return cipher.doFinal(ct);
    }

    /** 12-byte GCM nonce matching AOSP Aes128Gcm (little-endian uint64 seq + 4 zero bytes). */
    private static byte[] sequenceNonce(long seq) {
        byte[] nonce = new byte[12];
        ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).putLong(0, seq);
        return nonce;
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
