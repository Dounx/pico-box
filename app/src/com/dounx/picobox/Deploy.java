// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Deploys the bundled exploit payload (exploit binaries, profiles, KernelSU
 * LKM symbol tables, manager APKs) from the APK assets to
 * /data/local/tmp/cve99491.
 *
 * <p>Assets are first written to the app's external files directory (the shell
 * can read that) and then copied with the shell user service, because a normal
 * app process cannot write to /data/local/tmp (uid 2000 only) and cannot exec
 * binaries from its own data directory.</p>
 *
 * <p>Two firmware generations are bundled:</p>
 * <ul>
 *   <li>6.3.3 ({@code 202612171804}): UAR (CVE-2026-143204) + profile-6.3.3 +
 *       KernelSU manager v3.3.2 (243-symbol LKM);</li>
 *   <li>6.4.0 ({@code 20261205033947}): exp (CVE-2026-99491) + profile-6.4.0 +
 *       KernelSU manager v3.3.1 (226-symbol LKM).</li>
 * </ul>
 * The CVE-2026-99491 {@code exp} binary itself is profile driven and shared;
 * only {@code profile.json} / {@code ko-syms.txt} / {@code kernelsu.apk} differ
 * per firmware.  The kernel LKM is extracted from the *installed* manager APK,
 * so its version must match the ko-syms table of the build.
 */
public class Deploy {

    private static final String TAG = "PicoBoxDeploy";

    /** Directory used by the exploits (profile ksu_workdir / UAR script dir). */
    public static final String REMOTE_DIR = "/data/local/tmp/cve99491";
    public static final String REMOTE_SOCK = "@picobox-pbd";

    /** Order matters only for readability. */
    public static final String[] ASSETS = {
            "exp",
            "pbd",
            "uar",
            "uar-profile.json",
            "uar_after_root.sh",
            "profile-6.3.3.json",
            "ko-syms-6.3.3.txt",
            "profile-6.4.0.json",
            "ko-syms-6.4.0.txt",
            "kernelsu-6.3.3.apk",
            "kernelsu-6.4.0.apk",
            "shizuku.apk",
    };

    /** Files that need the executable bit. */
    private static final String[] EXECUTABLES = {"exp", "pbd", "uar", "uar_after_root.sh"};

    /** Files that stay world-readable but need no exec bit. */
    private static final String[] DATA_FILES =
            {"profile.json", "ko-syms.txt", "uar-profile.json", "kernelsu.apk", "shizuku.apk"};

    public static class Result {
        public final String log;
        public final String error;

        Result(String log, String error) {
            this.log = log;
            this.error = error;
        }
    }

    /** One staged asset and the name it gets on the device. */
    private static final class Entry {
        final String asset;
        final String remote;
        final boolean executable;

        Entry(String asset, String remote, boolean executable) {
            this.asset = asset;
            this.remote = remote;
            this.executable = executable;
        }
    }

    private static List<Entry> entriesForBuild(String build) {
        List<Entry> list = new ArrayList<>();
        for (String name : ASSETS) {
            if (name.equals("profile-6.3.3.json") || name.equals("ko-syms-6.3.3.txt")) {
                if (RootController.isBuild633(build)) {
                    String remote = name.startsWith("profile") ? "profile.json" : "ko-syms.txt";
                    list.add(new Entry(name, remote, false));
                }
                continue;
            }
            if (name.equals("profile-6.4.0.json") || name.equals("ko-syms-6.4.0.txt")) {
                if (RootController.isBuild640(build)) {
                    String remote = name.startsWith("profile") ? "profile.json" : "ko-syms.txt";
                    list.add(new Entry(name, remote, false));
                }
                continue;
            }
            // The exploit extracts ksud + kernelsu.ko from the *installed*
            // manager APK, so the bundled manager must match the ko-syms
            // table of the build (6.3.3: v3.3.2, 6.4.0: v3.3.1).
            if (name.equals("kernelsu-6.3.3.apk")) {
                if (RootController.isBuild633(build)) {
                    list.add(new Entry(name, "kernelsu.apk", false));
                }
                continue;
            }
            if (name.equals("kernelsu-6.4.0.apk")) {
                if (RootController.isBuild640(build)) {
                    list.add(new Entry(name, "kernelsu.apk", false));
                }
                continue;
            }
            boolean exec = false;
            for (String e : EXECUTABLES) {
                if (e.equals(name)) {
                    exec = true;
                    break;
                }
            }
            list.add(new Entry(name, name, exec));
        }
        return list;
    }

    public static File stageDir(Context context) throws IOException {
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            throw new IOException("外部存储不可用（getExternalFilesDir == null）");
        }
        File stage = new File(base, "stage");
        if (!stage.exists() && !stage.mkdirs()) {
            throw new IOException("无法创建暂存目录: " + stage);
        }
        return stage;
    }

    /** Copy assets to the stage dir; skips files whose md5 sidecar matches. */
    public static String stageAssets(Context context, boolean force) throws IOException {
        File stage = stageDir(context);
        StringBuilder sb = new StringBuilder();
        for (String name : ASSETS) {
            File dst = new File(stage, name);
            File md5File = new File(stage, name + ".md5");
            String want = md5Asset(context, name);
            String have = readText(md5File);
            if (!force && dst.exists() && dst.length() > 0 && want.equals(have)) {
                sb.append("· ").append(name).append(" 已是最新\n");
                continue;
            }
            copyAsset(context, name, dst);
            writeText(md5File, want);
            sb.append("· ").append(name).append(" 已写入 (").append(dst.length()).append(" B)\n");
        }
        return sb.toString();
    }

    /**
     * Stage + push the payload to the device via the shell user service and
     * check the remote md5 sums against the staged copies.
     */
    public static Result deploy(Context context, ShizukuShell shell, boolean force) throws Exception {
        String stageLog = stageAssets(context, force);
        File stage = stageDir(context);

        String build = "";
        try {
            build = shell.exec("echo $(getprop ro.build.version.incremental)/$(getprop ro.build.display.id)", 10).trim();
        } catch (Exception ignored) {
        }
        List<Entry> entries = entriesForBuild(build);

        StringBuilder cp = new StringBuilder();
        StringBuilder chmod = new StringBuilder();
        StringBuilder sums = new StringBuilder();
        for (Entry e : entries) {
            File src = new File(stage, e.asset);
            cp.append("cp -f ").append(shellQuote(src.getAbsolutePath()))
              .append(" ").append(REMOTE_DIR).append("/").append(e.remote).append("; ");
            if (e.executable) {
                chmod.append("chmod 755 ").append(REMOTE_DIR).append("/").append(e.remote).append("; ");
            }
            sums.append("md5sum ").append(REMOTE_DIR).append("/").append(e.remote)
                .append(" 2>/dev/null; ");
        }
        for (String name : DATA_FILES) {
            chmod.append("chmod 644 ").append(REMOTE_DIR).append("/").append(name).append(" 2>/dev/null; ");
        }
        String bootId = shell.exec("cat /proc/sys/kernel/random/boot_id", 10).trim();
        String clean = "if [ -f " + REMOTE_DIR + "/PARKED ] && [ \"$(cat " + REMOTE_DIR
                + "/PARKED 2>/dev/null)\" != \"" + bootId + "\" ]; then rm -f "
                + REMOTE_DIR + "/PARKED " + REMOTE_DIR + "/exp.bootid; fi; "
                + "rm -f " + REMOTE_DIR + "/exp_cmd "
                + REMOTE_DIR + "/ko-syms-6.12.58-android16-6-maybe-dirty-4k.txt; ";
        String cmd = "mkdir -p " + REMOTE_DIR + " && " + clean + cp + chmod
                + "echo ---; " + sums;
        String out = shell.exec(cmd, 180);

        // Compare the remote md5 list with what we staged.
        StringBuilder mismatches = new StringBuilder();
        int checked = 0;
        for (String line : out.split("\n")) {
            line = line.trim();
            String[] parts = line.split("\\s+");
            if (parts.length < 2 || parts[0].length() != 32) {
                continue; // not "md5  path"
            }
            String sum = parts[0];
            String path = parts[1];
            String remote = new File(path).getName();
            Entry matched = null;
            for (Entry e : entries) {
                if (e.remote.equals(remote)) {
                    matched = e;
                    break;
                }
            }
            if (matched == null) {
                continue;
            }
            File local = new File(stage, matched.asset);
            if (!local.exists()) {
                continue;
            }
            String localSum = md5File(local);
            checked++;
            if (!localSum.equals(sum)) {
                mismatches.append(remote).append(" ");
            }
        }
        StringBuilder log = new StringBuilder();
        log.append(stageLog);
        log.append("--- 部署到 ").append(REMOTE_DIR)
           .append(build.isEmpty() ? "" : "（系统构建 " + build + "）").append(" ---\n");
        log.append(out);
        if (mismatches.length() > 0) {
            return new Result(log.toString(), "远程文件校验失败: " + mismatches);
        }
        if (checked < entries.size()) {
            log.append("\n[提示] 只校验到 ").append(checked).append("/")
               .append(entries.size()).append(" 个文件");
        }
        return new Result(log.toString(), null);
    }

    // ---- helpers ----------------------------------------------------------

    public static String shellQuote(String s) {
        if (s == null) {
            return "''";
        }
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static void copyAsset(Context context, String name, File dst) throws IOException {
        AssetManager am = context.getAssets();
        File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
        try (InputStream in = am.open(name);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        if (dst.exists() && !dst.delete()) {
            throw new IOException("无法替换 " + dst);
        }
        if (!tmp.renameTo(dst)) {
            throw new IOException("无法重命名 " + tmp);
        }
        Log.i(TAG, "staged " + name + " -> " + dst);
    }

    private static String md5Asset(Context context, String name) throws IOException {
        MessageDigest md = newMd5();
        try (InputStream in = context.getAssets().open(name)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        return hex(md.digest());
    }

    private static String md5File(File f) throws IOException {
        MessageDigest md = newMd5();
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        return hex(md.digest());
    }

    private static MessageDigest newMd5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xf, 16));
            sb.append(Character.forDigit(x & 0xf, 16));
        }
        return sb.toString();
    }

    private static String readText(File f) {
        if (!f.exists()) {
            return "";
        }
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 4096)];
            int n = in.read(buf);
            return n <= 0 ? "" : new String(buf, 0, n, "UTF-8").trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static void writeText(File f, String s) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes("UTF-8"));
        }
    }
}
