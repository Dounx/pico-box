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

/**
 * Deploys the bundled exploit payload (exploit binary, profile, KernelSU LKM
 * symbol table, manager APKs) from the APK assets to /data/local/tmp/cve99491.
 *
 * <p>Assets are first written to the app's external files directory (the shell
 * can read that) and then copied with the shell user service, because a normal
 * app process cannot write to /data/local/tmp (uid 2000 only) and cannot exec
 * binaries from its own data directory.</p>
 */
public class Deploy {

    private static final String TAG = "PicoBoxDeploy";

    /** Directory used by the exploit itself (profile ksu_workdir). */
    public static final String REMOTE_DIR = "/data/local/tmp/cve99491";
    public static final String REMOTE_SOCK = "@picobox-pbd";

    /** Order matters only for readability. */
    public static final String[] ASSETS = {
            "exp",
            "pbd",
            "profile.json",
            "ko-syms.txt",
            "kernelsu.apk",
            "shizuku.apk",
    };

    /** Files that need the executable bit. */
    private static final String[] EXECUTABLES = {"exp", "pbd"};

    public static class Result {
        public final String log;
        public final String error;

        Result(String log, String error) {
            this.log = log;
            this.error = error;
        }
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
        String ext = stage.getAbsolutePath();

        StringBuilder cp = new StringBuilder();
        for (String name : ASSETS) {
            cp.append("cp -f ").append(shellQuote(new File(stage, name).getAbsolutePath()))
              .append(" ").append(REMOTE_DIR).append("/").append(name).append("; ");
        }
        StringBuilder chmod = new StringBuilder();
        for (String name : EXECUTABLES) {
            chmod.append("chmod 755 ").append(REMOTE_DIR).append("/").append(name).append("; ");
        }
        StringBuilder sums = new StringBuilder();
        for (String name : ASSETS) {
            sums.append("md5sum ").append(REMOTE_DIR).append("/").append(name)
                .append(" 2>/dev/null; ");
        }
        String bootId = shell.exec("cat /proc/sys/kernel/random/boot_id", 10).trim();
        String clean = "if [ -f " + REMOTE_DIR + "/PARKED ] && [ \"$(cat " + REMOTE_DIR
                + "/PARKED 2>/dev/null)\" != \"" + bootId + "\" ]; then rm -f "
                + REMOTE_DIR + "/PARKED " + REMOTE_DIR + "/exp.bootid; fi; "
                + "rm -f " + REMOTE_DIR + "/exp_cmd "
                + REMOTE_DIR + "/ko-syms-6.12.58-android16-6-maybe-dirty-4k.txt; ";
        String cmd = "mkdir -p " + REMOTE_DIR + " && " + clean + cp + chmod
                + "chmod 644 " + REMOTE_DIR + "/profile.json " + REMOTE_DIR
                + "/ko-syms.txt " + REMOTE_DIR + "/kernelsu.apk " + REMOTE_DIR
                + "/shizuku.apk 2>/dev/null; echo ---; " + sums;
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
            String name = new File(path).getName();
            File local = new File(stage, name);
            if (!local.exists()) {
                continue;
            }
            String localSum = md5File(local);
            checked++;
            if (!localSum.equals(sum)) {
                mismatches.append(name).append(" ");
            }
        }
        StringBuilder log = new StringBuilder();
        log.append(stageLog);
        log.append("--- 部署到 ").append(REMOTE_DIR).append(" ---\n");
        log.append(out);
        if (mismatches.length() > 0) {
            return new Result(log.toString(), "远程文件校验失败: " + mismatches);
        }
        if (checked < ASSETS.length) {
            log.append("\n[提示] 只校验到 ").append(checked).append("/")
               .append(ASSETS.length).append(" 个文件");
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
