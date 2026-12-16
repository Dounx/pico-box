// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Shared I/O, HTTPS redirect, and cryptographic hashing helpers reused across
 * {@link UpdateController} and {@link GmsController}.
 */
public final class IoUtils {

    private static final int MAX_REDIRECT_HOPS = 8;

    private IoUtils() {
    }

    /**
     * Opens an HTTPS URL following up to {@value #MAX_REDIRECT_HOPS} redirects
     * while strictly rejecting non-HTTPS schemes on every hop.
     */
    public static HttpURLConnection openHttpsWithRedirects(
            String urlStr, boolean githubApi, int connectTimeoutMs, int readTimeoutMs) throws Exception {
        String cur = urlStr;
        for (int hops = 0; hops < MAX_REDIRECT_HOPS; hops++) {
            URI uri = URI.create(cur);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                throw new IOException("仅允许 HTTPS 连接：" + cur);
            }
            HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", "PicoBox/" + BuildInfo.VERSION_NAME);
            conn.setRequestProperty("Cache-Control", "no-cache");
            if (githubApi) {
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            }
            int code;
            try {
                code = conn.getResponseCode();
            } catch (IOException e) {
                conn.disconnect();
                throw new IOException("无法连接 GitHub，请检查头显网络连接（" + e.getMessage() + "）", e);
            }
            if (code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("重定向缺少 Location 头");
                }
                cur = uri.resolve(loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("网络重定向次数过多");
    }

    public static String sha256File(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        try (InputStream in = new BufferedInputStream(new FileInputStream(f), 65536)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        return hex(md.digest());
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(String.format(Locale.US, "%02x", x & 0xff));
        }
        return sb.toString();
    }
}
