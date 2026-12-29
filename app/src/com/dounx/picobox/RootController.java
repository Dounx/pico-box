// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Temporary root controller.
 *
 * <p>Two exploit generations are supported, selected from the system build
 * ({@code ro.build.version.incremental}) — the kernel release string alone is
 * ambiguous because 6.3.3 and 6.4.0 share the same {@code uname -r}:</p>
 *
 * <ul>
 *   <li><b>6.3.3 ({@code 202612171804})</b>: UAR (CVE-2026-143204, bundled as
 *       asset {@code uar}).  One run leaks the KASLR slide, patches the
 *       shell cred and {@code selinux_state}, starts the {@code pbd} root
 *       daemon and finally loads the patched KernelSU LKM through
 *       {@code exp ksu-load} (see {@code uar_after_root.sh}).</li>
 *   <li><b>6.4.0 ({@code 20261205033947})</b>: CVE-2026-99491 (bundled as
 *       asset {@code exp}, profile driven).  The patched exploit variant
 *       honours {@code CVE99491_CMD} to start {@code pbd}, or {@code --ksu}
 *       to patch and {@code finit_module} the KernelSU LKM.</li>
 * </ul>
 *
 * <p>The method is picked automatically from the build number but can be
 * overridden by the user (persisted in SharedPreferences).  UAR profiles are
 * build specific, so UAR is only allowed on 6.3.3.</p>
 */
public class RootController {

    private static final String TAG = "PicoBoxRoot";

    public static final String REMOTE_DIR = Deploy.REMOTE_DIR;
    public static final String REMOTE_SOCK = Deploy.REMOTE_SOCK;
    public static final String REMOTE_EXP = REMOTE_DIR + "/exp";
    public static final String REMOTE_PBD = REMOTE_DIR + "/pbd";
    public static final String REMOTE_UAR = REMOTE_DIR + "/uar";
    public static final String REMOTE_UAR_PROFILE = REMOTE_DIR + "/uar-profile.json";
    public static final String REMOTE_UAR_AFTER = REMOTE_DIR + "/uar_after_root.sh";
    public static final String REMOTE_UAR_SLIDE = REMOTE_DIR + "/uar_slide.txt";
    public static final String REMOTE_UAR_RUN_LOG = REMOTE_DIR + "/uar_run.log";
    public static final String REMOTE_UAR_LOG = REMOTE_DIR + "/uar_after_root.log";

    /** Real ro.build.version.incremental values (the OTA file name may differ). */
    public static final String BUILD_633 = "20261217181554";
    public static final String BUILD_640 = "20261205033947";

    /** Prefix match on the build date, plus ro.build.display.id fallback. */
    private static final String DATE_633 = "20261217";
    private static final String DATE_640 = "20261205";
    public static final String DISPLAY_633 = "6.3.3";
    public static final String DISPLAY_640 = "6.4.0";

    public static final String METHOD_AUTO = "auto";
    public static final String METHOD_UAR = "uar";
    public static final String METHOD_EXP = "exp";

    private static final String PREFS_NAME = "picobox_prefs";
    private static final String KEY_ROOT_METHOD = "root_method";

    private static final Pattern RELEASE_PATTERN =
            Pattern.compile("\"release\"\\s*:\\s*\"([^\"]+)\"");

    private static final String[] UAR_FAIL_MARKERS = {
            "LEAK_FAIL", "CRED_LEAK_FAIL", "WRITE_FAIL", "VERIFY_FAIL",
            "GATE_FAIL", "VIEW_FAIL", "HANDOFF_FAIL",
    };

    /** Marker written by the exploit after a failed bootstrap in a boot. */
    public static final String PARKED = REMOTE_DIR + "/PARKED";

    // ---- root method preference -------------------------------------------

    public static String methodPref(Context context) {
        String v = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ROOT_METHOD, METHOD_AUTO);
        if (!METHOD_UAR.equals(v) && !METHOD_EXP.equals(v)) {
            return METHOD_AUTO;
        }
        return v;
    }

    public static void setMethodPref(Context context, String method) {
        if (!METHOD_UAR.equals(method) && !METHOD_EXP.equals(method)) {
            method = METHOD_AUTO;
        }
        SharedPreferences.Editor ed = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit();
        ed.putString(KEY_ROOT_METHOD, method);
        ed.apply();
    }

    /** True when the build string identifies the 6.3.3 firmware. */
    public static boolean isBuild633(String build) {
        if (build == null || build.isEmpty()) {
            return false;
        }
        return build.contains(DISPLAY_633) || build.contains(BUILD_633)
                || build.contains("202612171804") || build.contains(DATE_633);
    }

    /** True when the build string identifies the 6.4.0 firmware. */
    public static boolean isBuild640(String build) {
        if (build == null || build.isEmpty()) {
            return false;
        }
        return build.contains(DISPLAY_640) || build.contains(BUILD_640)
                || build.contains(DATE_640);
    }

    /**
     * Method that matches the system build, or "" when unknown.  The build
     * string may be the incremental value or "incremental/display.id".
     */
    public static String defaultMethodForBuild(String incremental) {
        if (incremental == null || incremental.isEmpty()) {
            return "";
        }
        if (isBuild633(incremental)) {
            return METHOD_UAR;
        }
        if (isBuild640(incremental)) {
            return METHOD_EXP;
        }
        return "";
    }

    /**
     * Method that will actually be used.  Returns "" when the user's manual
     * selection is not valid for this build (e.g. UAR on 6.4.0) or the build
     * is unknown.
     */
    public static String effectiveMethod(Context context, String incremental) {
        String auto = defaultMethodForBuild(incremental);
        String pref = methodPref(context);
        if (METHOD_EXP.equals(pref)) {
            return auto.isEmpty() ? "" : METHOD_EXP;
        }
        if (METHOD_UAR.equals(pref)) {
            return isBuild633(incremental) ? METHOD_UAR : "";
        }
        return auto;
    }

    public static String methodLabel(String method) {
        if (METHOD_UAR.equals(method)) {
            return "UAR (CVE-2026-143204)";
        }
        if (METHOD_EXP.equals(method)) {
            return "exp (CVE-2026-99491)";
        }
        if (METHOD_AUTO.equals(method)) {
            return "自动";
        }
        return "未知";
    }

    // ---- environment probes ----------------------------------------------

    public static String deviceKernelRelease(ShizukuShell shell) {
        try {
            return shell.exec("uname -r", 15).trim();
        } catch (Exception e) {
            return "";
        }
    }

    public static String buildIncremental(ShizukuShell shell) {
        try {
            return shell.exec("getprop ro.build.version.incremental", 15).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static String assetRelease(Context context, String asset) {
        try (InputStream in = context.getAssets().open(asset)) {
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

    /** Kernel release of the bundled exp profiles (both builds share it). */
    public static String profileRelease(Context context) {
        return assetRelease(context, "profile-6.3.3.json");
    }

    public static String uarProfileRelease(Context context) {
        return assetRelease(context, "uar-profile.json");
    }

    /**
     * Returns null when the bundled profile + selected root method match the
     * running device; otherwise a human readable reason.  Refuses to run an
     * exploit against a mismatched kernel because that can panic the device.
     */
    public static String profileMismatch(Context context, ShizukuShell shell) {
        String device = deviceKernelRelease(shell);
        String build = buildIncremental(shell);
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
        if (build.isEmpty()) {
            return "无法读取系统构建号 (ro.build.version.incremental)";
        }
        String method = effectiveMethod(context, build);
        if (method.isEmpty()) {
            String pref = methodPref(context);
            if (METHOD_UAR.equals(pref) && !isBuild633(build)) {
                return "手动选择的 UAR 方式仅适配 6.3.3 (" + BUILD_633 + ")\n当前系统构建: "
                        + build + "\n请在「Root 方式」中切换为自动或 exp";
            }
            if (METHOD_EXP.equals(pref) && !isBuild633(build) && !isBuild640(build)) {
                return "手动选择的 exp 方式不适用于当前系统构建: " + build;
            }
            return "当前系统构建不受支持: " + build + "\n支持的构建: 6.3.3 ("
                    + BUILD_633 + ") / 6.4.0 (" + BUILD_640 + ")";
        }
        if (METHOD_UAR.equals(method)) {
            String uarRelease = uarProfileRelease(context);
            if (!uarRelease.isEmpty() && !uarRelease.equals(device)) {
                return "UAR profile 内核版本不匹配\n设备: " + device + "\nuar-profile: " + uarRelease;
            }
        }
        return null;
    }

    /**
     * UI-side profile check using values already fetched from the device.
     * Returns null when everything matches (or the build is not known yet).
     */
    public static String profileProblem(Context context, String build, String kernel) {
        String profile = profileRelease(context);
        if (profile.isEmpty() || kernel == null || kernel.isEmpty()) {
            return "无法读取内核/profile 版本";
        }
        if (!profile.equals(kernel)) {
            return "内核不匹配（设备 " + kernel + " / profile " + profile + "），请用对应固件重建 payload";
        }
        if (build == null || build.isEmpty()) {
            return null; // status query still in flight
        }
        String method = effectiveMethod(context, build);
        if (!method.isEmpty()) {
            return null;
        }
        String pref = methodPref(context);
        if (METHOD_UAR.equals(pref) && !isBuild633(build)) {
            return "手动 UAR 仅适配 6.3.3，当前构建 " + build + "；请切换 Root 方式";
        }
        if (METHOD_EXP.equals(pref) && !isBuild633(build) && !isBuild640(build)) {
            return "手动 exp 不适用于当前构建 " + build + "；请切换 Root 方式";
        }
        return "当前系统构建 " + build + " 不受支持；请切换 Root 方式";
    }

    private static String requireMethod(Context context, ShizukuShell shell) {
        String mismatch = profileMismatch(context, shell);
        if (mismatch != null) {
            throw new IllegalStateException(
                    "profile/系统版本检查未通过，拒绝执行（错配会导致内核 panic）\n" + mismatch);
        }
        String build = buildIncremental(shell);
        String method = effectiveMethod(context, build);
        if (method.isEmpty()) {
            throw new IllegalStateException("无法确定 Root 方式（系统构建: " + build + "）");
        }
        return method;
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

    public static boolean isKsuActive(ShizukuShell shell) {
        try {
            String out = shell.exec("/system/bin/su -c id 2>/dev/null", 20);
            return out.contains("u:r:ksu:s0");
        } catch (Exception e) {
            return false;
        }
    }

    // ---- UAR runner -------------------------------------------------------

    private static final class UarRun {
        boolean handoff;
        boolean failed;
        String marker = "";
        String runLog = "";
        String afterLog = "";

        String summary() {
            StringBuilder sb = new StringBuilder();
            if (!runLog.isEmpty()) {
                sb.append("--- UAR log (tail) ---\n").append(runLog).append("\n");
            }
            if (!afterLog.isEmpty()) {
                sb.append("--- uar_after_root.log ---\n").append(afterLog).append("\n");
            }
            if (failed && !marker.isEmpty()) {
                sb.append("[-] UAR 失败原因: ").append(marker);
            }
            return sb.toString().trim();
        }
    }

    private static void killUar(ShizukuShell shell) {
        try {
            shell.exec("for p in $(pidof uar 2>/dev/null); do kill -9 $p 2>/dev/null; done; true", 10);
        } catch (Exception ignored) {
        }
    }

    private static void markParkedIfSameBoot(ShizukuShell shell, String bootId) {
        try {
            String cur = shell.exec("cat /proc/sys/kernel/random/boot_id", 10).trim();
            if (!bootId.isEmpty() && bootId.equals(cur)) {
                shell.exec("cat /proc/sys/kernel/random/boot_id > " + PARKED, 10);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Launch UAR (CVE-2026-143204) in the background and wait for its handoff
     * script ({@code uar_after_root.sh}) to finish.  The UAR process stays
     * paused forever after printing {@code handoff script done}, so we poll
     * its log instead of waiting for the process.
     */
    private static UarRun runUar(ShizukuShell shell) throws Exception {
        UarRun res = new UarRun();
        String bootId = shell.exec("cat /proc/sys/kernel/random/boot_id", 10).trim();
        String inner = "cd " + REMOTE_DIR + " && ./uar --profile ./uar-profile.json > "
                + REMOTE_UAR_RUN_LOG + " 2>&1 < /dev/null";
        String launch = "cd " + REMOTE_DIR
                + " && rm -f " + REMOTE_UAR_RUN_LOG + " " + REMOTE_UAR_LOG + " " + REMOTE_UAR_SLIDE
                + " && (setsid sh -c " + shellQuote(inner)
                + " >/dev/null 2>&1 < /dev/null &); echo launched";
        Log.i(TAG, "launching UAR: " + launch);
        shell.exec(launch, 30);

        long deadline = System.currentTimeMillis() + 240_000L;
        int emptyPidPolls = 0;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(1500);
            String probe;
            try {
                probe = shell.exec(
                        "tail -c 4000 " + REMOTE_UAR_RUN_LOG + " 2>/dev/null; echo; "
                                + "echo '@@@AFTER@@@'; cat " + REMOTE_UAR_LOG + " 2>/dev/null; echo; "
                                + "echo '@@@PROBE@@@'; pidof uar 2>/dev/null; cat /proc/sys/kernel/random/boot_id",
                        15);
            } catch (Exception e) {
                continue; // transient shell/SELinux blip while the kernel is being patched
            }
            int ia = probe.indexOf("@@@AFTER@@@");
            int ip = probe.indexOf("@@@PROBE@@@");
            if (ia < 0 || ip < 0) {
                continue;
            }
            String runTail = probe.substring(0, ia).trim();
            String after = probe.substring(ia + "@@@AFTER@@@".length(), ip).trim();
            String meta = probe.substring(ip + "@@@PROBE@@@".length()).trim();
            String[] metaLines = meta.split("\\R");
            String pid = metaLines.length > 0 ? metaLines[0].trim() : "";
            String curBoot = metaLines.length > 1 ? metaLines[metaLines.length - 1].trim() : "";
            res.runLog = runTail;
            res.afterLog = after;

            if (runTail.contains("handoff script done")) {
                res.handoff = true;
                return res;
            }
            for (String m : UAR_FAIL_MARKERS) {
                if (runTail.contains(m)) {
                    res.failed = true;
                    res.marker = m;
                    break;
                }
            }
            if (res.failed) {
                killUar(shell);
                markParkedIfSameBoot(shell, bootId);
                return res;
            }
            if (!curBoot.isEmpty() && !bootId.isEmpty() && !curBoot.equals(bootId)) {
                res.failed = true;
                res.marker = "设备已重启";
                return res;
            }
            if (pid.isEmpty() && !runTail.isEmpty()) {
                emptyPidPolls++;
                if (emptyPidPolls >= 3) {
                    res.failed = true;
                    res.marker = "uar 进程已退出";
                    markParkedIfSameBoot(shell, bootId);
                    return res;
                }
            } else {
                emptyPidPolls = 0;
            }
        }
        res.failed = true;
        res.marker = "超时";
        killUar(shell);
        markParkedIfSameBoot(shell, bootId);
        return res;
    }

    // ---- actions ----------------------------------------------------------

    /**
     * Trigger the selected exploit once and leave a root daemon behind.
     * Blocking (can take 10-240 s); run on a worker thread.
     *
     * @return combined exploit output
     */
    public static String startDaemon(Context context, ShizukuShell shell) throws Exception {
        String method = requireMethod(context, shell);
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

        if (METHOD_UAR.equals(method)) {
            UarRun r = runUar(shell);
            for (int i = 0; i < 12 && !isDaemonAlive(shell); i++) {
                Thread.sleep(500);
            }
            if (!isDaemonAlive(shell)) {
                throw new IllegalStateException("UAR 未成功启动临时 Root daemon"
                        + (r.marker.isEmpty() ? "" : "（" + r.marker + "）")
                        + (r.failed ? "，本 boot 建议重启后再试" : "")
                        + "\n" + r.summary());
            }
            return r.summary() + "\n[+] 临时 Root daemon 已就绪 (" + daemonStatus(shell) + ")";
        }

        String startCmd = REMOTE_PBD + " serve " + REMOTE_SOCK;
        String cmd = "cd " + REMOTE_DIR
                + " && CVE99491_CMD=" + shellQuote(startCmd)
                + " " + REMOTE_EXP + " --mode=real_cred --profile ./profile.json 2>&1";
        Log.i(TAG, "starting exploit: " + cmd);
        String out = shell.exec(cmd, 300);
        // Give the daemon a moment to bind its socket.
        for (int i = 0; i < 20; i++) {
            if (isDaemonAlive(shell)) {
                return out + "\n[+] 临时 Root daemon 已就绪 (" + daemonStatus(shell) + ")";
            }
            Thread.sleep(500);
        }
        return out + "\n[-] 未检测到临时 Root daemon";
    }

    public static String stopDaemon(ShizukuShell shell) throws Exception {
        return shell.exec(REMOTE_PBD + " stop " + REMOTE_SOCK + " 2>&1", 20).trim();
    }

    /**
     * Run one command as root. Prefers KernelSU's {@code su} when loaded,
     * otherwise the pbd daemon.
     */
    public static String execRoot(ShizukuShell shell, String command) throws Exception {
        if (isKsuActive(shell)) {
            return shell.exec("/system/bin/su -c " + shellQuote(command) + " 2>&1", 180);
        }
        if (isDaemonAlive(shell)) {
            return shell.exec(REMOTE_PBD + " exec " + REMOTE_SOCK + " " + shellQuote(command) + " 2>&1", 180);
        }
        throw new IllegalStateException("尚未获得临时 Root：请先点「一键临时 Root」，或加载 KernelSU");
    }

    /**
     * Run the exploit with {@code --ksu}: load the patched kernelsu.ko shipped
     * inside the installed KernelSU manager APK.
     */
    public static String loadKernelSU(Context context, ShizukuShell shell) throws Exception {
        String method = requireMethod(context, shell);
        if (isKsuActive(shell)) {
            return "KernelSU 已在本 boot 加载（su 可用）";
        }
        if (isParked(shell)) {
            throw new IllegalStateException("本 boot 的 exploit 尝试已失败（PARKED），必须重启设备后再试");
        }
        cleanStaleMarkers(shell);

        if (METHOD_UAR.equals(method)) {
            if (isDaemonAlive(shell)) {
                return retryKsuLoadViaPbd(shell);
            }
            UarRun r = runUar(shell);
            for (int i = 0; i < 10 && !isKsuActive(shell); i++) {
                Thread.sleep(500);
            }
            if (isKsuActive(shell)) {
                return r.summary() + "\n[+] KernelSU 已加载（su → u:r:ksu:s0）";
            }
            throw new IllegalStateException("UAR 流程结束但 KernelSU 未激活（su 检查未通过）"
                    + (r.marker.isEmpty() ? "" : "（" + r.marker + "）") + "\n" + r.summary());
        }

        String cmd = "cd " + REMOTE_DIR
                + " && " + REMOTE_EXP + " --mode=real_cred --profile ./profile.json"
                + " --ksu --syms ./ko-syms.txt 2>&1";
        Log.i(TAG, "loading KernelSU: " + cmd);
        String out = shell.exec(cmd, 360);
        if (isKsuActive(shell)) {
            return out + "\n[+] KernelSU 已加载（su → u:r:ksu:s0）";
        }
        if (out.contains("[+] ksu ready")) {
            return out + "\n[?] 输出显示 ksu ready，但 su 检查未通过";
        }
        return out;
    }

    /**
     * Retry {@code exp ksu-load} through the already-running pbd root daemon
     * (UAR already leaked the slide and made SELinux permissive in this boot).
     */
    private static String retryKsuLoadViaPbd(ShizukuShell shell) throws Exception {
        // exp ksu-load only works while SELinux is permissive.  The pbd
        // daemon left behind by UAR cannot switch enforce back to 0 once it
        // has been restored, so check first instead of running exp for
        // nothing (exp would just fail and report misleading errors).
        String probe = shell.exec(REMOTE_PBD + " exec " + REMOTE_SOCK + " "
                + shellQuote("echo 0 > /sys/fs/selinux/enforce 2>/dev/null; "
                + "cat /sys/fs/selinux/enforce 2>/dev/null")
                + " 2>&1", 20).trim();
        if (!probe.endsWith("0")) {
            throw new IllegalStateException("pbd 无法将 SELinux 切回 permissive（enforce="
                    + (probe.isEmpty() ? "未知" : probe) + "），无法通过 pbd 重新加载 KernelSU。\n"
                    + "请重启设备后再点「一键临时 Root」（每次重启只有一次 UAR 机会）。\n" + probe);
        }
        String inner = "cd " + REMOTE_DIR + " || exit 1; "
                + "SLIDE=$(cat " + REMOTE_UAR_SLIDE + " 2>/dev/null); echo \"slide=$SLIDE\"; "
                + "CVE99491_SLIDE=\"$SLIDE\" CVE99491_SYMS=\"" + REMOTE_DIR + "/ko-syms.txt\" "
                + "CVE99491_WORKDIR=\"" + REMOTE_DIR + "\" ./exp ksu-load 2>&1; echo ksu-load rc=$?";
        String out = shell.exec(REMOTE_PBD + " exec " + REMOTE_SOCK + " " + shellQuote(inner) + " 2>&1", 180);
        for (int i = 0; i < 6 && !isKsuActive(shell); i++) {
            Thread.sleep(500);
        }
        if (isKsuActive(shell)) {
            return out + "\n[+] KernelSU 已加载（su → u:r:ksu:s0）";
        }
        throw new IllegalStateException("通过 pbd 重新加载 KernelSU 失败（su 检查未通过）\n" + out);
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
