// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.adb;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * Minimal pure-Java ADB-over-TLS client ({@code _adb-tls-connect._tcp}) for
 * executing shell commands (such as launching {@code libshizuku.so}) directly
 * against local {@code adbd} without a computer.
 */
public final class AdbTlsClient {

    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int HANDSHAKE_TIMEOUT_MS = 8000;
    private static final int SHELL_TIMEOUT_MS = 12000;

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_STLS = 0x534c5453;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;
    private static final int A_AUTH = 0x48545541;

    private static final int A_VERSION = 0x01000001;
    private static final int A_STLS_VERSION = 0x01000000;
    private static final int MAX_PAYLOAD = 1024 * 1024;

    /** Thrown when adbd rejects our TLS client cert (device is not paired yet). */
    public static final class NotPairedException extends IOException {
        public NotPairedException(String msg, Throwable cause) {
            super(msg, cause);
        }
    }

    private AdbTlsClient() {
    }

    /**
     * Connects to local {@code adbd} over TLS using {@code keyPair} and runs
     * {@code shellCommand}, returning captured stdout/stderr.
     */
    public static String runShell(String host, int port, AdbKeyPair keyPair, String shellCommand)
            throws IOException {
        if (port <= 0 || port > 65535) {
            throw new IOException("无线调试端口无效");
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
            raw.setSoTimeout(HANDSHAKE_TIMEOUT_MS);

            InputStream rawIn = raw.getInputStream();
            OutputStream rawOut = raw.getOutputStream();

            // 1. Plaintext CNXN -> expect STLS
            writeMessage(rawOut, A_CNXN, A_VERSION, MAX_PAYLOAD,
                    "host::features=shell_v2,cmd\0".getBytes(StandardCharsets.UTF_8));

            AdbMessage msg = readMessage(rawIn);
            if (msg.command == A_STLS) {
                // Reply STLS and upgrade socket to TLS 1.3
                writeMessage(rawOut, A_STLS, A_STLS_VERSION, 0, new byte[0]);
                ssl = (SSLSocket) sslCtx.getSocketFactory().createSocket(raw, host, port, true);
                ssl.setEnabledProtocols(new String[]{"TLSv1.3"});
                ssl.setUseClientMode(true);
                ssl.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
                try {
                    ssl.startHandshake();
                } catch (SSLException e) {
                    throw new NotPairedException("尚未完成配对或配对已失效，请先输入配对码配对", e);
                }
            } else if (msg.command == A_AUTH) {
                throw new NotPairedException("设备要求配对授权，请先使用无线调试配对码配对", null);
            } else if (msg.command != A_CNXN) {
                throw new IOException("意外的 ADB 握手响应: 0x" + Integer.toHexString(msg.command));
            }

            InputStream in = ssl != null ? ssl.getInputStream() : rawIn;
            OutputStream out = ssl != null ? ssl.getOutputStream() : rawOut;

            // 2. After TLS upgrade, server sends CNXN if client cert is trusted in adb_keys
            if (ssl != null) {
                try {
                    msg = readMessage(in);
                } catch (SSLException | EOFException e) {
                    throw new NotPairedException("未通过无线调试认证，请先完成配对", e);
                }
                if (msg.command != A_CNXN) {
                    throw new IOException("TLS 认证后收到意外消息: 0x" + Integer.toHexString(msg.command));
                }
            }

            // 3. Open exec:<command>\0 stream (no PTY -> avoids SIGHUP killing background daemons)
            if (ssl != null) {
                ssl.setSoTimeout(SHELL_TIMEOUT_MS);
            } else {
                raw.setSoTimeout(SHELL_TIMEOUT_MS);
            }
            int localId = 1;
            byte[] dest = ("exec:" + shellCommand + "\0").getBytes(StandardCharsets.UTF_8);
            writeMessage(out, A_OPEN, localId, 0, dest);

            int remoteId = 0;
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            while (true) {
                AdbMessage pkt;
                try {
                    pkt = readMessage(in);
                } catch (SocketTimeoutException e) {
                    // Background daemon may hold stdout open; return what we got
                    break;
                } catch (EOFException e) {
                    break;
                }

                if (pkt.command == A_OKAY && pkt.arg1 == localId) {
                    if (remoteId == 0) {
                        remoteId = pkt.arg0;
                    }
                } else if (pkt.command == A_WRTE && pkt.arg1 == localId) {
                    if (remoteId == 0) {
                        remoteId = pkt.arg0;
                    }
                    if (pkt.payload.length > 0) {
                        captured.write(pkt.payload);
                    }
                    writeMessage(out, A_OKAY, localId, remoteId, new byte[0]);
                } else if (pkt.command == A_CLSE && pkt.arg1 == localId) {
                    if (remoteId != 0) {
                        try {
                            writeMessage(out, A_CLSE, localId, remoteId, new byte[0]);
                        } catch (IOException ignored) {
                        }
                    }
                    break;
                }
            }
            return captured.toString(StandardCharsets.UTF_8.name());
        } finally {
            closeQuietly(ssl);
            closeQuietly(raw);
        }
    }

    private static final class AdbMessage {
        final int command;
        final int arg0;
        final int arg1;
        final byte[] payload;

        AdbMessage(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload;
        }
    }

    private static void writeMessage(OutputStream out, int cmd, int arg0, int arg1, byte[] payload)
            throws IOException {
        int sum = 0;
        for (byte b : payload) {
            sum += (b & 0xff);
        }
        ByteBuffer hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(cmd);
        hdr.putInt(arg0);
        hdr.putInt(arg1);
        hdr.putInt(payload.length);
        hdr.putInt(sum);
        hdr.putInt(cmd ^ 0xffffffff);
        out.write(hdr.array());
        if (payload.length > 0) {
            out.write(payload);
        }
        out.flush();
    }

    private static AdbMessage readMessage(InputStream in) throws IOException {
        DataInputStream dis = new DataInputStream(in);
        byte[] hdrBytes = new byte[24];
        dis.readFully(hdrBytes);
        ByteBuffer hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN);
        int cmd = hdr.getInt();
        int arg0 = hdr.getInt();
        int arg1 = hdr.getInt();
        int len = hdr.getInt();
        hdr.getInt(); // checksum
        int magic = hdr.getInt();
        if ((cmd ^ 0xffffffff) != magic) {
            throw new IOException("ADB 帧校验失败");
        }
        if (len < 0 || len > MAX_PAYLOAD) {
            throw new IOException("ADB 负载长度异常: " + len);
        }
        byte[] payload = new byte[len];
        if (len > 0) {
            dis.readFully(payload);
        }
        return new AdbMessage(cmd, arg0, arg1, payload);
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
