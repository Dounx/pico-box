// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dual-channel OTA self-updater for PicoBox.
 *
 * <p>Supports two release channels backed by GitHub Releases:
 * <ul>
 *   <li>{@link #CHANNEL_STABLE} ("稳定版"): tagged stable releases ({@code v*}),
 *       resolved via {@code /releases/latest/download/update.json}.</li>
 *   <li>{@link #CHANNEL_LATEST} ("最新版"): rolling {@code main} CI builds on
 *       pre-release tag {@code latest-build}, resolved via
 *       {@code /releases/download/latest-build/update.json}.</li>
 * </ul>
 * Uses direct release-asset manifest URLs to avoid GitHub API 60 req/hr rate
 * limits, with automatic fallback to GitHub REST API for legacy releases.</p>
 */
public final class UpdateController {

    private static final String TAG = "PicoBoxUpdate";

    public static final String CHANNEL_STABLE = "stable";
    public static final String CHANNEL_LATEST = "latest";
    public static final String TAG_LATEST_CHANNEL = "latest-build";

    private static final String PREFS_NAME = "picobox_prefs";
    private static final String KEY_UPDATE_CHANNEL = "update_channel";
    private static final String KEY_AUTO_CHECK = "auto_update_check";

    private static final String REMOTE_UPDATE_APK = "/data/local/tmp/picobox-update.apk";
    private static final String REMOTE_UPDATE_SCRIPT = "/data/local/tmp/picobox-update.sh";
    private static final String REMOTE_UPDATE_RESULT = "/data/local/tmp/picobox-update.result";

    public enum CheckStatus {
        UPDATE_AVAILABLE,
        UP_TO_DATE,
        DOWNGRADE_AVAILABLE,
        NO_RELEASE
    }

    public static final class ReleaseInfo {
        public final String channel;
        public final String tag;
        public final String versionName;
        public final int versionCode;
        public final String commit;
        public final String publishedAt;
        public final String apkName;
        public final String apkUrl;
        public final long apkSize;
        public final String sha256;
        public final String notes;

        public ReleaseInfo(String channel, String tag, String versionName, int versionCode,
                           String commit, String publishedAt, String apkName, String apkUrl,
                           long apkSize, String sha256, String notes) {
            this.channel = channel != null ? channel : "";
            this.tag = tag != null ? tag : "";
            this.versionName = versionName != null ? versionName : "";
            this.versionCode = versionCode;
            this.commit = commit != null ? commit : "";
            this.publishedAt = publishedAt != null ? publishedAt : "";
            this.apkName = apkName != null && !apkName.isEmpty() ? apkName : "PicoBox.apk";
            this.apkUrl = apkUrl != null ? apkUrl : "";
            this.apkSize = apkSize;
            this.sha256 = sha256 != null ? sha256.trim().toLowerCase(Locale.US) : "";
            this.notes = notes != null ? notes.trim() : "";
        }
    }

    public static final class CheckResult {
        public final CheckStatus status;
        public final String requestedChannel;
        public final ReleaseInfo release;
        public final String localVersionName;
        public final int localVersionCode;
        public final String localChannel;
        public final String localCommit;
        public final String summary;

        public CheckResult(CheckStatus status, String requestedChannel, ReleaseInfo release,
                           String localVersionName, int localVersionCode,
                           String localChannel, String localCommit, String summary) {
            this.status = status;
            this.requestedChannel = requestedChannel;
            this.release = release;
            this.localVersionName = localVersionName;
            this.localVersionCode = localVersionCode;
            this.localChannel = localChannel;
            this.localCommit = localCommit;
            this.summary = summary;
        }

        public boolean hasInstallableRelease() {
            return release != null
                    && !release.apkUrl.isEmpty()
                    && (status == CheckStatus.UPDATE_AVAILABLE || status == CheckStatus.DOWNGRADE_AVAILABLE);
        }

        public boolean isDowngrade() {
            return status == CheckStatus.DOWNGRADE_AVAILABLE;
        }
    }

    public interface DownloadProgress {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    public enum InstallMode {
        SHIZUKU_SILENT,
        PACKAGE_INSTALLER,
        NEEDS_UNKNOWN_SOURCE_PERMISSION
    }

    public static final class InstallResult {
        public final InstallMode mode;
        public final int sessionId;
        public final String message;

        public InstallResult(InstallMode mode, int sessionId, String message) {
            this.mode = mode;
            this.sessionId = sessionId;
            this.message = message;
        }
    }

    private UpdateController() {
    }

    // ----------------------------------------------------------- preferences

    public static String getSelectedChannel(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String defaultCh = CHANNEL_LATEST.equals(BuildInfo.CHANNEL) ? CHANNEL_LATEST : CHANNEL_STABLE;
        String saved = prefs.getString(KEY_UPDATE_CHANNEL, defaultCh);
        return CHANNEL_LATEST.equals(saved) ? CHANNEL_LATEST : CHANNEL_STABLE;
    }

    public static void setSelectedChannel(Context ctx, String channel) {
        String normalized = CHANNEL_LATEST.equals(channel) ? CHANNEL_LATEST : CHANNEL_STABLE;
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_UPDATE_CHANNEL, normalized)
                .apply();
    }

    public static boolean isAutoCheckEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_CHECK, true);
    }

    public static void setAutoCheckEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_CHECK, enabled)
                .apply();
    }

    public static String channelDisplayName(String channel) {
        if (CHANNEL_STABLE.equals(channel)) {
            return "稳定版";
        }
        if (CHANNEL_LATEST.equals(channel)) {
            return "最新版";
        }
        if ("prerelease".equals(channel)) {
            return "预发布版";
        }
        if ("pr".equals(channel)) {
            return "PR 构建";
        }
        return "本地构建";
    }

    public static String currentVersionDisplay(Context ctx) {
        String name = getLocalVersionName(ctx);
        int code = getLocalVersionCode(ctx);
        String ch = channelDisplayName(BuildInfo.CHANNEL);
        StringBuilder sb = new StringBuilder();
        sb.append("v").append(name).append(" (").append(ch);
        if (code > 0) {
            sb.append(" · #").append(code);
        }
        if (BuildInfo.GIT_SHA != null && !BuildInfo.GIT_SHA.isEmpty()
                && !name.contains(BuildInfo.GIT_SHA)) {
            sb.append(" · ").append(BuildInfo.GIT_SHA);
        }
        sb.append(")");
        return sb.toString();
    }

    public static String getLocalVersionName(Context ctx) {
        if (BuildInfo.VERSION_NAME != null && !BuildInfo.VERSION_NAME.isEmpty()) {
            return BuildInfo.VERSION_NAME;
        }
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (pi.versionName != null && !pi.versionName.isEmpty()) {
                return pi.versionName;
            }
        } catch (Throwable ignored) {
        }
        return "0.2.0";
    }

    public static int getLocalVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long code = pi.getLongVersionCode();
            if (code > 0 && code <= Integer.MAX_VALUE) {
                return (int) code;
            }
        } catch (Throwable ignored) {
        }
        return BuildInfo.VERSION_CODE;
    }

    // ---------------------------------------------------------- update check

    public static CheckResult checkUpdate(Context ctx, String channel) throws Exception {
        String ch = CHANNEL_LATEST.equals(channel) ? CHANNEL_LATEST : CHANNEL_STABLE;
        String localName = getLocalVersionName(ctx);
        int localCode = getLocalVersionCode(ctx);
        String localChannel = BuildInfo.CHANNEL != null ? BuildInfo.CHANNEL : "local";
        String localCommit = BuildInfo.GIT_SHA != null ? BuildInfo.GIT_SHA : "";

        ReleaseInfo remote = fetchRelease(ch);
        return evaluate(remote, ch, localName, localCode, localChannel, localCommit);
    }

    static CheckResult evaluate(ReleaseInfo remote, String requestedChannel,
                                String localVersionName, int localVersionCode,
                                String localChannel, String localCommit) {
        if (remote == null) {
            String msg = CHANNEL_STABLE.equals(requestedChannel)
                    ? "当前仓库尚未发布稳定版 Release，可切换至「最新版」通道获取最新构建。"
                    : "当前仓库尚未发布最新版构建，请等待 main 分支 CI 完成或切换至「稳定版」通道。";
            return new CheckResult(CheckStatus.NO_RELEASE, requestedChannel, null,
                    localVersionName, localVersionCode, localChannel, localCommit, msg);
        }

        boolean sameCommit = !remote.commit.isEmpty()
                && !localCommit.isEmpty()
                && remote.commit.equalsIgnoreCase(localCommit);

        if (remote.versionCode > 0 && localVersionCode > 0) {
            if (remote.versionCode > localVersionCode) {
                String msg = "发现新" + channelDisplayName(requestedChannel) + "：" + remote.versionName;
                return new CheckResult(CheckStatus.UPDATE_AVAILABLE, requestedChannel, remote,
                        localVersionName, localVersionCode, localChannel, localCommit, msg);
            }
            if (remote.versionCode == localVersionCode) {
                if (!remote.commit.isEmpty() && !localCommit.isEmpty() && !sameCommit) {
                    String msg = "发现新构建：" + remote.versionName + " (" + remote.commit + ")";
                    return new CheckResult(CheckStatus.UPDATE_AVAILABLE, requestedChannel, remote,
                            localVersionName, localVersionCode, localChannel, localCommit, msg);
                }
                return new CheckResult(CheckStatus.UP_TO_DATE, requestedChannel, remote,
                        localVersionName, localVersionCode, localChannel, localCommit,
                        "当前已是最新" + channelDisplayName(requestedChannel));
            }
            // remote.versionCode < localVersionCode
            if (sameCommit) {
                return new CheckResult(CheckStatus.UP_TO_DATE, requestedChannel, remote,
                        localVersionName, localVersionCode, localChannel, localCommit,
                        "当前已包含最新提交（与" + channelDisplayName(requestedChannel) + "代码一致）");
            }
            String msg = "当前安装版本高于该通道的 " + remote.versionName + "（可切换降级安装）";
            return new CheckResult(CheckStatus.DOWNGRADE_AVAILABLE, requestedChannel, remote,
                    localVersionName, localVersionCode, localChannel, localCommit, msg);
        }

        // Fallback when remote manifest lacked versionCode (legacy GitHub Release API)
        int cmp = compareSemver(remote.versionName, localVersionName);
        if (cmp > 0) {
            return new CheckResult(CheckStatus.UPDATE_AVAILABLE, requestedChannel, remote,
                    localVersionName, localVersionCode, localChannel, localCommit,
                    "发现新" + channelDisplayName(requestedChannel) + "：" + remote.versionName);
        }
        if (cmp == 0) {
            return new CheckResult(CheckStatus.UP_TO_DATE, requestedChannel, remote,
                    localVersionName, localVersionCode, localChannel, localCommit,
                    "当前已是最新" + channelDisplayName(requestedChannel));
        }
        return new CheckResult(CheckStatus.DOWNGRADE_AVAILABLE, requestedChannel, remote,
                localVersionName, localVersionCode, localChannel, localCommit,
                "当前安装版本高于该通道的 " + remote.versionName);
    }

    static int compareSemver(String a, String b) {
        String na = stripLeadingV(a);
        String nb = stripLeadingV(b);
        String[] pa = na.split("-", 2);
        String[] pb = nb.split("-", 2);
        String[] numsA = pa[0].split("\\.");
        String[] numsB = pb[0].split("\\.");
        int len = Math.max(numsA.length, numsB.length);
        for (int i = 0; i < len; i++) {
            int va = i < numsA.length ? parseIntPrefix(numsA[i]) : 0;
            int vb = i < numsB.length ? parseIntPrefix(numsB[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        boolean preA = pa.length > 1 && !pa[1].isEmpty();
        boolean preB = pb.length > 1 && !pb[1].isEmpty();
        if (preA != preB) {
            // Stable release (no pre-release suffix) is greater than pre-release of same numeric version.
            return preA ? -1 : 1;
        }
        if (preA) {
            return pa[1].compareTo(pb[1]);
        }
        return 0;
    }

    private static String stripLeadingV(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        if (t.startsWith("v") || t.startsWith("V")) {
            return t.substring(1);
        }
        return t;
    }

    private static int parseIntPrefix(String s) {
        int val = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                break;
            }
            val = val * 10 + (c - '0');
        }
        return val;
    }

    private static ReleaseInfo fetchRelease(String channel) throws Exception {
        String repo = (BuildInfo.REPO != null && !BuildInfo.REPO.isEmpty())
                ? BuildInfo.REPO : "Dounx/pico-box";
        String manifestUrl = CHANNEL_STABLE.equals(channel)
                ? "https://github.com/" + repo + "/releases/latest/download/update.json"
                : "https://github.com/" + repo + "/releases/download/" + TAG_LATEST_CHANNEL + "/update.json";
        String apiUrl = CHANNEL_STABLE.equals(channel)
                ? "https://api.github.com/repos/" + repo + "/releases/latest"
                : "https://api.github.com/repos/" + repo + "/releases/tags/" + TAG_LATEST_CHANNEL;

        HttpResult res = fetchText(manifestUrl, false);
        if (res.code == HttpURLConnection.HTTP_OK) {
            return parseManifestJson(res.body, channel);
        }
        if (res.code == HttpURLConnection.HTTP_NOT_FOUND) {
            Log.i(TAG, "update.json not found at " + manifestUrl + ", falling back to GitHub API");
            return fetchFromGithubApi(apiUrl, channel);
        }
        throw new IOException("检查更新失败（HTTP " + res.code + "）");
    }

    private static ReleaseInfo parseManifestJson(String json, String fallbackChannel) throws Exception {
        JSONObject obj = new JSONObject(json);
        String channel = obj.optString("channel", fallbackChannel);
        String tag = obj.optString("tag", "");
        String versionName = obj.optString("versionName", stripLeadingV(tag));
        int versionCode = obj.optInt("versionCode", 0);
        String commit = obj.optString("commit", "");
        String publishedAt = obj.optString("publishedAt", "");
        String apkName = obj.optString("apkName", "PicoBox.apk");
        String apkUrl = obj.optString("apkUrl", "");
        long apkSize = obj.optLong("apkSize", -1L);
        String sha256 = obj.optString("sha256", "");
        String notes = obj.optString("notes", "");
        if (apkUrl.isEmpty() || !apkUrl.startsWith("https://")) {
            throw new IOException("更新清单中的下载地址无效");
        }
        return new ReleaseInfo(channel, tag, versionName, versionCode, commit,
                publishedAt, apkName, apkUrl, apkSize, sha256, notes);
    }

    private static ReleaseInfo fetchFromGithubApi(String apiUrl, String channel) throws Exception {
        HttpResult res = fetchText(apiUrl, true);
        if (res.code == HttpURLConnection.HTTP_NOT_FOUND) {
            return null;
        }
        if (res.code == 403 || res.code == 429) {
            throw new IOException("GitHub API 请求频率受限（HTTP " + res.code + "），请稍后再试");
        }
        if (res.code != HttpURLConnection.HTTP_OK) {
            throw new IOException("GitHub API 检查更新失败（HTTP " + res.code + "）");
        }
        JSONObject obj = new JSONObject(res.body);
        String tag = obj.optString("tag_name", "");
        String versionName = stripLeadingV(tag);
        String publishedAt = obj.optString("published_at", "");
        String notes = obj.optString("body", "");
        String apkName = "PicoBox.apk";
        String apkUrl = "";
        long apkSize = -1L;
        String shaUrl = "";

        JSONArray assets = obj.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) {
                    continue;
                }
                String name = a.optString("name", "");
                String dl = a.optString("browser_download_url", "");
                if ("update.json".equals(name) && dl.startsWith("https://")) {
                    HttpResult mRes = fetchText(dl, false);
                    if (mRes.code == HttpURLConnection.HTTP_OK) {
                        return parseManifestJson(mRes.body, channel);
                    }
                } else if (name.endsWith(".apk") && dl.startsWith("https://")) {
                    if (apkUrl.isEmpty() || "PicoBox.apk".equals(name)) {
                        apkName = name;
                        apkUrl = dl;
                        apkSize = a.optLong("size", -1L);
                    }
                } else if (name.endsWith(".apk.sha256") && dl.startsWith("https://")) {
                    shaUrl = dl;
                }
            }
        }
        if (apkUrl.isEmpty()) {
            return null;
        }
        String sha256 = "";
        if (!shaUrl.isEmpty()) {
            try {
                HttpResult sRes = fetchText(shaUrl, false);
                if (sRes.code == HttpURLConnection.HTTP_OK && sRes.body != null) {
                    String first = sRes.body.trim().split("\\s+")[0];
                    if (first.length() == 64) {
                        sha256 = first;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return new ReleaseInfo(channel, tag, versionName, 0, "", publishedAt,
                apkName, apkUrl, apkSize, sha256, notes);
    }

    // --------------------------------------------------- download & verify

    public static File updatesDir(Context ctx) throws IOException {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) {
            base = ctx.getCacheDir();
        }
        File dir = new File(base, "updates");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建更新缓存目录：" + dir);
        }
        return dir;
    }

    public static void cleanStaleDownloads(Context ctx) {
        try {
            File dir = updatesDir(ctx);
            File[] files = dir.listFiles();
            if (files == null) {
                return;
            }
            long now = System.currentTimeMillis();
            for (File f : files) {
                if (f.getName().endsWith(".part") || (now - f.lastModified() > 2 * 3600_000L)) {
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static File downloadAndVerify(Context ctx, ReleaseInfo release,
                                         AtomicBoolean cancelFlag,
                                         DownloadProgress progress) throws Exception {
        if (release == null || release.apkUrl.isEmpty() || !release.apkUrl.startsWith("https://")) {
            throw new IOException("无效的更新下载地址");
        }
        File dir = updatesDir(ctx);
        File dest = new File(dir, "PicoBox-update.apk");
        File part = new File(dir, "PicoBox-update.apk.part");

        // Reuse already-downloaded APK if its size, SHA-256, and package name still match
        // (e.g. after returning from the "Install unknown apps" permission screen).
        if (dest.isFile() && !release.sha256.isEmpty()
                && (release.apkSize <= 0 || dest.length() == release.apkSize)) {
            try {
                if (release.sha256.equalsIgnoreCase(sha256File(dest))) {
                    PackageInfo cachedPkg = ctx.getPackageManager()
                            .getPackageArchiveInfo(dest.getAbsolutePath(), 0);
                    if (cachedPkg != null && ctx.getPackageName().equals(cachedPkg.packageName)) {
                        if (progress != null) {
                            progress.onProgress(dest.length(), dest.length());
                        }
                        return dest;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (part.exists()) {
            part.delete();
        }

        HttpURLConnection conn = openWithRedirects(release.apkUrl, false, 20_000, 60_000);
        int code = conn.getResponseCode();
        if (code != HttpURLConnection.HTTP_OK) {
            conn.disconnect();
            throw new IOException("下载失败（HTTP " + code + "），请确认头显网络可访问 GitHub");
        }

        long total = conn.getContentLengthLong();
        if (total <= 0 && release.apkSize > 0) {
            total = release.apkSize;
        }

        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        long downloaded = 0;
        long lastNotify = 0;
        try (InputStream in = new BufferedInputStream(conn.getInputStream(), 32768);
             OutputStream out = new FileOutputStream(part)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelFlag != null && cancelFlag.get()) {
                    throw new CancellationException("已取消下载");
                }
                out.write(buf, 0, n);
                sha.update(buf, 0, n);
                downloaded += n;
                long now = System.currentTimeMillis();
                if (progress != null && (now - lastNotify >= 120 || (total > 0 && downloaded >= total))) {
                    lastNotify = now;
                    progress.onProgress(downloaded, total);
                }
            }
            out.flush();
        } catch (Throwable t) {
            part.delete();
            throw t;
        } finally {
            conn.disconnect();
        }

        if (downloaded <= 0) {
            part.delete();
            throw new IOException("下载的安装包为空");
        }
        if (release.apkSize > 0 && downloaded != release.apkSize) {
            part.delete();
            throw new IOException("安装包大小不完整（已下载 " + downloaded + " / 预期 " + release.apkSize + " B）");
        }

        String actualSha = hex(sha.digest());
        if (!release.sha256.isEmpty() && !release.sha256.equalsIgnoreCase(actualSha)) {
            part.delete();
            throw new IOException("安装包 SHA-256 校验失败，已中止安装");
        }

        if (dest.exists() && !dest.delete()) {
            part.delete();
            throw new IOException("无法替换旧的缓存安装包");
        }
        if (!part.renameTo(dest)) {
            part.delete();
            throw new IOException("无法保存下载的安装包");
        }

        // Verify the downloaded file is a valid APK for this package.
        PackageInfo archive = ctx.getPackageManager().getPackageArchiveInfo(dest.getAbsolutePath(), 0);
        if (archive == null) {
            dest.delete();
            throw new IOException("下载的文件不是有效的 Android 安装包");
        }
        if (!ctx.getPackageName().equals(archive.packageName)) {
            dest.delete();
            throw new IOException("安装包包名不匹配：" + archive.packageName);
        }
        return dest;
    }

    // ------------------------------------------------------------- install

    public static Intent unknownSourceSettingsIntent(Context ctx) {
        Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + ctx.getPackageName()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    public static InstallResult installApk(Context ctx, File apk, boolean allowDowngrade,
                                           ShizukuShell shizuku) throws Exception {
        if (apk == null || !apk.isFile()) {
            throw new IOException("安装包不存在，请重新下载");
        }

        // Prefer Shizuku uid-2000 shell install when bound: supports silent
        // upgrade, auto-relaunch, and cross-channel downgrade (-r -d).
        if (shizuku != null && shizuku.isBound()) {
            return installViaShizuku(ctx, apk, allowDowngrade, shizuku);
        }

        if (allowDowngrade) {
            throw new IllegalStateException(
                    "当前已安装版本高于目标版本，系统安装器不允许降级。\n"
                            + "请先连接 Shizuku 后重试（可自动降级），或卸载当前版本后重新安装。");
        }

        if (!ctx.getPackageManager().canRequestPackageInstalls()) {
            return new InstallResult(InstallMode.NEEDS_UNKNOWN_SOURCE_PERMISSION, -1,
                    "请先授予 PicoBox「安装未知应用」权限，授权后再次点击立即更新。");
        }

        int sessionId = commitPackageInstaller(ctx, apk);
        return new InstallResult(InstallMode.PACKAGE_INSTALLER, sessionId,
                "已提交系统安装器，请在弹窗中确认安装更新。");
    }

    private static InstallResult installViaShizuku(Context ctx, File apk, boolean allowDowngrade,
                                                   ShizukuShell shizuku) throws Exception {
        String pkg = ctx.getPackageName();
        String flags = allowDowngrade ? "-r -d" : "-r";

        String script = "#!/system/bin/sh\n"
                + "sleep 0.4\n"
                + "out=$(pm install " + flags + " " + REMOTE_UPDATE_APK + " 2>&1)\n"
                + "rc=$?\n"
                + "rm -f " + REMOTE_UPDATE_APK + " " + REMOTE_UPDATE_SCRIPT + "\n"
                + "printf '%d\\n%s\\n' \"$rc\" \"$out\" > " + REMOTE_UPDATE_RESULT + ".tmp\n"
                + "mv -f " + REMOTE_UPDATE_RESULT + ".tmp " + REMOTE_UPDATE_RESULT + "\n"
                + "if [ \"$rc\" -eq 0 ]; then\n"
                + "  sleep 0.5\n"
                + "  am start -n " + pkg + "/.MainActivity >/dev/null 2>&1\n"
                + "fi\n";

        File localScript = new File(apk.getParentFile(), "run_update.sh");
        try (OutputStream out = new FileOutputStream(localScript)) {
            out.write(script.getBytes(StandardCharsets.UTF_8));
        }

        String launchCmd = "set -e; rm -f " + REMOTE_UPDATE_RESULT + " " + REMOTE_UPDATE_APK + " " + REMOTE_UPDATE_SCRIPT
                + "; cp -f " + Deploy.shellQuote(apk.getAbsolutePath()) + " " + REMOTE_UPDATE_APK
                + "; cp -f " + Deploy.shellQuote(localScript.getAbsolutePath()) + " " + REMOTE_UPDATE_SCRIPT
                + "; chmod 644 " + REMOTE_UPDATE_APK
                + "; chmod 755 " + REMOTE_UPDATE_SCRIPT
                + "; rm -f " + Deploy.shellQuote(localScript.getAbsolutePath())
                + "; setsid /system/bin/sh " + REMOTE_UPDATE_SCRIPT + " </dev/null >/dev/null 2>&1 & echo LAUNCHED";

        String launchOut = shizuku.exec(launchCmd, 25);
        if (!launchOut.contains("LAUNCHED")) {
            throw new IOException("启动 Shizuku 更新脚本失败：" + launchOut.trim());
        }

        // Poll briefly for failure output. On success, Android terminates this
        // process while replacing the package and the script auto-relaunches us.
        for (int i = 0; i < 60; i++) {
            Thread.sleep(500);
            String res;
            try {
                res = shizuku.exec("if [ -f " + REMOTE_UPDATE_RESULT + " ]; then cat "
                        + REMOTE_UPDATE_RESULT + "; rm -f " + REMOTE_UPDATE_RESULT + "; fi", 10);
            } catch (Throwable t) {
                // Binder death here is expected when our package is replaced.
                return new InstallResult(InstallMode.SHIZUKU_SILENT, -1,
                        "正在安装新版本并自动重启 PicoBox…");
            }
            if (res == null || res.trim().isEmpty()) {
                continue;
            }
            String trimmed = res.trim();
            int nl = trimmed.indexOf('\n');
            String rcStr = nl >= 0 ? trimmed.substring(0, nl).trim() : trimmed;
            String outMsg = nl >= 0 ? trimmed.substring(nl + 1).trim() : "";
            if ("0".equals(rcStr)) {
                return new InstallResult(InstallMode.SHIZUKU_SILENT, -1,
                        "更新安装完成，正在重启 PicoBox…");
            }
            throw new IOException(friendlyPmError(outMsg));
        }

        return new InstallResult(InstallMode.SHIZUKU_SILENT, -1,
                "已通过 Shizuku 触发后台更新，请稍候片刻。");
    }

    private static String friendlyPmError(String raw) {
        String lower = raw == null ? "" : raw.toLowerCase(Locale.US);
        if (lower.contains("update_incompatible") || lower.contains("signatures do not match")) {
            return "安装包签名与当前应用不一致（例如本地调试签名与 CI 签名不同），请卸载旧版后重新安装。";
        }
        if (lower.contains("version_downgrade")) {
            return "安装包版本低于当前版本，降级安装被拒绝。";
        }
        if (lower.contains("insufficient_storage")) {
            return "设备存储空间不足，无法安装更新。";
        }
        return "Shizuku 安装失败：" + (raw == null || raw.isEmpty() ? "未知错误" : raw);
    }

    private static int commitPackageInstaller(Context ctx, File apk) throws Exception {
        PackageInstaller installer = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(ctx.getPackageName());
        params.setSize(apk.length());
        int sessionId = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                session.fsync(out);
            }
            Intent cbIntent = new Intent(ctx, InstallResultReceiver.class);
            PendingIntent pending = PendingIntent.getBroadcast(
                    ctx, sessionId, cbIntent,
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            session.commit(pending.getIntentSender());
        }
        return sessionId;
    }

    // --------------------------------------------------------- HTTP helpers

    private static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static HttpResult fetchText(String urlStr, boolean githubApi) throws Exception {
        HttpURLConnection conn = openWithRedirects(urlStr, githubApi, 15_000, 20_000);
        try {
            int code = conn.getResponseCode();
            InputStream stream = (code >= 200 && code < 400)
                    ? conn.getInputStream() : conn.getErrorStream();
            String body = "";
            if (stream != null) {
                try (InputStream in = new BufferedInputStream(stream, 8192)) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) > 0 && total < 512 * 1024) {
                        out.write(buf, 0, n);
                        total += n;
                    }
                    body = out.toString(StandardCharsets.UTF_8.name());
                }
            }
            return new HttpResult(code, body);
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openWithRedirects(String urlStr, boolean githubApi,
                                                       int connectTimeoutMs, int readTimeoutMs) throws Exception {
        String cur = urlStr;
        for (int hops = 0; hops < 8; hops++) {
            URI uri = URI.create(cur);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                throw new IOException("仅允许 HTTPS 更新连接：" + cur);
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

    public static String formatBytes(long bytes) {
        if (bytes < 0) {
            return "未知大小";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    public static String formatShortDate(String iso) {
        if (iso == null || iso.isEmpty()) {
            return "";
        }
        // e.g. "2026-12-14T15:00:00Z" -> "2026-12-14 15:00 UTC"
        int t = iso.indexOf('T');
        if (t > 0 && iso.length() >= t + 6) {
            return iso.substring(0, t) + " " + iso.substring(t + 1, t + 6) + " UTC";
        }
        return iso;
    }

    private static String sha256File(File f) throws Exception {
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

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(String.format(Locale.US, "%02x", x & 0xff));
        }
        return sb.toString();
    }
}
