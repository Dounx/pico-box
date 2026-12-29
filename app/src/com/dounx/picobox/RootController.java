// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Temporary root controller.
 *
 * <p>Uses the CVE-2026-99491 exploit (bundled as asset {@code exp}) which is
 * built and profiled for the PICO Space Pro 6.4.0 kernel
 * ({@code 6.12.58-android16-6-maybe-dirty-4k}).  The patched exploit variant
 * honours {@code CVE99491_CMD} and is used the start the {@code pbd} root
 * daemon, so that later commands do not have to trigger the UAF again.</p>
 */
public class RootController {

    private static final String TAG = "PicoBoxRoot";

    public static final String REMOTE_DIR = Deploy.REMOTE_DIR;
    public static final String REMOTE_SOCK = Deploy.REMOTE_SOCK;
    public static final String REMOTE_EXP = REMOTE_DIR + "/exp";
    public static final String REMOTE_PBD = REMOTE_DIR + "/pbd";

    private static final Pattern RELEASE_PATTERN =
            Pattern.compile("\"release\"\\s*:\\s*\"([^\"]+)\"");

    /** Marker written by the exploit after a failed bootstrap in a boot. */
    public static final String PARKED = REMOTE_DIR + "/PARKED";

    // ---- environment probes ----------------------------------------------

    public static String deviceKernelRelease(ShizukuShell shell) {
        try {
            return shell.exec("uname -r", 15).trim();
        } catch (Exception e) {
            return "";
        }
    }

    public static String profileRelease(Context context) {
        try (InputStream in = context.getAssets().open("profile.json")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            Matcher m = RELEASE_PATTERN.matcher(bos.toString("UTF-8"));
            return m.find() ? m.group(1) : "";
        } catch (Exception e) {
            return "";
        }
    }

    /** Returns null when the bundled profile matches the running kernel. */
    public static String profileMismatch(Context context, ShizukuShell shell) {
        String device = deviceKernelRelease(shell);
        String profile = profileRelease(context);
        if (device.isEmpty()) {
            return "无法读取设备内核版本";
        }
        if (profile.isEmpty()) {
            return "无法读取 profile 内核版本";
        }
        if (!device.equals(profile)) {
            return "内核版本不匹配\n设备: " + device + "\nprofile: " + profile;
        }
        return null;
    }

    /**
     * PARKED is only meaningful for the current boot: its content is the boot
     * id recorded when the exploit failed.  A stale file from a previous boot
     * does not block anything (the exploit re-fires after a reboot).
     */
    public static boolean isParked(ShizukuShell shell) {
        try {
            String out = shell.exec(
                    "if [ -f " + PARKED + " ]; then cat " + PARKED + " 2>/dev/null; fi; echo ---; cat /proc/sys/kernel/random/boot_id",
                    10).trim();
            String[] parts = out.split("---");
            if (parts.length < 2) {
                return false;
            }
            String marker = parts[0].trim();
            String bootId = parts[1].trim();
            return !marker.isEmpty() && marker.equals(bootId);
        } catch (Exception e) {
            return false;
        }
    }

    /** Remove PARKED/exp.bootid only when they belong to a previous boot. */
    public static String cleanStaleMarkers(ShizukuShell shell) throws Exception {
        String bootId = shell.exec("cat /proc/sys/kernel/random/boot_id", 10).trim();
        String script = "if [ -f " + PARKED + " ] && [ \"$(cat " + PARKED
                + " 2>/dev/null)\" != \"" + bootId + "\" ]; then rm -f " + PARKED
                + " " + REMOTE_DIR + "/exp.bootid; echo cleaned; else echo unchanged; fi";
        return shell.exec(script, 15).trim();
    }

    public static String clearParked(ShizukuShell shell) throws Exception {
        return shell.exec("rm -f " + PARKED + " " + REMOTE_DIR + "/exp.bootid; echo cleared", 15).trim();
    }

    public static boolean isDaemonAlive(ShizukuShell shell) {
        try {
            String out = shell.exec(REMOTE_PBD + " ping " + REMOTE_SOCK + " 2>&1", 15);
            return out.contains("PONG");
        } catch (Exception e) {
            return false;
        }
    }

    public static String daemonStatus(ShizukuShell shell) {
        try {
            String out = shell.exec(REMOTE_PBD + " ping " + REMOTE_SOCK + " 2>&1", 15).trim();
            if (out.contains("PONG")) {
                return out.replace("PONG ", "");
            }
            return "未运行";
        } catch (Exception e) {
            return "未运行";
        }
    }

    /**
     * KernelSU {@code su} probe.  Returns the working su path (with the id
     * output proving the ksu domain) or "".
     */
    private static final String SU_PROBE =
            "for s in /system/bin/su /data/adb/ksu/bin/su /system/xbin/su /su/bin/su; do "
                    + "if [ -x \"$s\" ]; then o=$(\"$s\" -c id 2>/dev/null); "
                    + "case \"$o\" in *u:r:ksu:s0*) echo \"$s $o\"; break;; esac; fi; done";

    public static String ksuSuPath(ShizukuShell shell) throws Exception {
        String out = shell.exec(SU_PROBE, 25).trim();
        if (out.isEmpty() || !out.contains("u:r:ksu:s0")) {
            return "";
        }
        int sp = out.indexOf(' ');
        return sp > 0 ? out.substring(0, sp) : out;
    }

    public static boolean isKsuActive(ShizukuShell shell) {
        try {
            return !ksuSuPath(shell).isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    // ---- actions ----------------------------------------------------------

    /**
     * Trigger the exploit once and leave a root daemon behind.
     * Blocking (can take 10-240 s); run on a worker thread.
     *
     * @return combined exploit output
     */
    public static String startDaemon(Context context, ShizukuShell shell) throws Exception {
        String mismatch = profileMismatch(context, shell);
        if (mismatch != null) {
            throw new IllegalStateException("profile 与设备内核不匹配，拒绝执行（错配会导致内核 panic）\n" + mismatch);
        }
        if (isKsuActive(shell)) {
            throw new IllegalStateException("KernelSU 已加载：本 boot 每触发一次 exploit 即消耗一次机会；重启后可重新运行");
        }
        if (isDaemonAlive(shell)) {
            return "临时 Root daemon 已在运行 (" + daemonStatus(shell) + ")";
        }
        if (isParked(shell)) {
            throw new IllegalStateException("本 boot 的 exploit 尝试已失败（PARKED），必须重启设备后再试。\n"
                    + "点「重启设备」，开盘后再点「一键临时 Root」。");
        }
        cleanStaleMarkers(shell);
        String startCmd = REMOTE_PBD + " serve " + REMOTE_SOCK;
        String cmd = "cd " + REMOTE_DIR
                + " && CVE99491_CMD=" + shellQuote(startCmd)
                + " " + REMOTE_EXP + " --mode=real_cred --profile ./profile.json 2>&1";
        Log.i(TAG, "starting exploit: " + cmd);
        ShizukuShell.ExecResult res = shell.execStatus(cmd, 300);
        // Give the daemon a moment to bind its socket.
        for (int i = 0; i < 20; i++) {
            if (isDaemonAlive(shell)) {
                return res.output + "\n[+] 临时 Root daemon 已就绪 (" + daemonStatus(shell) + ")";
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("未检测到临时 Root daemon（exploit exit=" + res.exitCode
                + "）\nexploit 输出:\n" + res.output);
    }

    public static String stopDaemon(ShizukuShell shell) throws Exception {
        return shell.exec(REMOTE_PBD + " stop " + REMOTE_SOCK + " 2>&1", 20).trim();
    }

    /**
     * Run one command as root. Prefers KernelSU's {@code su} when loaded,
     * otherwise the pbd daemon.
     */
    public static String execRoot(ShizukuShell shell, String command) throws Exception {
        String su = ksuSuPath(shell);
        if (!su.isEmpty()) {
            return shell.exec(shellQuote(su) + " -c " + shellQuote(command) + " 2>&1", 180);
        }
        if (isDaemonAlive(shell)) {
            return shell.exec(REMOTE_PBD + " exec " + REMOTE_SOCK + " " + shellQuote(command) + " 2>&1", 180);
        }
        throw new IllegalStateException("尚未获得临时 Root：请先点「一键临时 Root」，或加载 KernelSU");
    }

    /**
     * Load the patched kernelsu.ko shipped inside the installed KernelSU
     * manager APK.  Success is ONLY reported when {@code su -c id} actually
     * lands in the {@code u:r:ksu:s0} domain; otherwise an exception carrying
     * the raw exploit output is thrown (never a false "success").
     */
    public static String loadKernelSU(Context context, ShizukuShell shell) throws Exception {
        String mismatch = profileMismatch(context, shell);
        if (mismatch != null) {
            throw new IllegalStateException("profile 与设备内核不匹配，拒绝执行（错配会导致内核 panic）\n" + mismatch);
        }
        if (isKsuActive(shell)) {
            return "KernelSU 已在本 boot 加载（su 可用）";
        }
        if (isParked(shell)) {
            throw new IllegalStateException("本 boot 的 exploit 尝试已失败（PARKED），必须重启设备后再试");
        }
        cleanStaleMarkers(shell);
        String cmd = "cd " + REMOTE_DIR
                + " && " + REMOTE_EXP + " --mode=real_cred --profile ./profile.json"
                + " --ksu --syms ./ko-syms.txt 2>&1";
        Log.i(TAG, "loading KernelSU: " + cmd);
        ShizukuShell.ExecResult res = shell.execStatus(cmd, 360);
        if (isKsuActive(shell)) {
            return res.output + "\n[+] KernelSU 已加载（su → u:r:ksu:s0）";
        }
        throw new IllegalStateException("KernelSU 未激活（su 检查未通过，exploit exit="
                + res.exitCode + "）\nexploit 输出:\n" + res.output);
    }

    public static String kernelSuManagerVersion(ShizukuShell shell) {
        try {
            String out = shell.exec("dumpsys package me.weishu.kernelsu 2>/dev/null | grep -m1 versionName=", 15).trim();
            if (out.isEmpty()) {
                return "";
            }
            int i = out.indexOf("versionName=");
            return i >= 0 ? out.substring(i + "versionName=".length()) : out;
        } catch (Exception e) {
            return "";
        }
    }

    public static String deviceSummary(ShizukuShell shell) {
        try {
            return shell.exec("uname -r; getprop ro.build.version.incremental; getprop ro.product.model; getprop ro.product.device", 15).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static String shellQuote(String s) {
        return ShizukuShell.shQuote(s);
    }
}
