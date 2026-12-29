// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

/**
 * KernelSU installation helpers.
 *
 * <p>Two separate pieces are needed:</p>
 * <ol>
 *   <li>the KernelSU manager APK ({@code me.weishu.kernelsu}) must be installed —
 *       it ships {@code lib/arm64-v8a/libksud.so}, from which the exploit
 *       extracts {@code ksud} and the matching {@code android16-6.12_kernelsu.ko};</li>
 *   <li>the LKM must be loaded once per boot by the exploit
 *       ({@code exp --ksu}); it patches the module's symbols
 *       against the bundled {@code ko-syms.txt} table and loads it with finit_module.</li>
 * </ol>
 *
 * <p>The LKM lives inside the installed manager APK, so the manager must match
 * the bundled {@code ko-syms.txt} of the running firmware.  {@link #installManager}
 * therefore compares the installed APK with the deployed
 * {@code /data/local/tmp/cve99491/kernelsu.apk} and installs/updates when they differ.</p>
 */
public class KsuController {

    public static final String MANAGER_PACKAGE = "me.weishu.kernelsu";
    public static final String MANAGER_APK = "kernelsu.apk";

    public static boolean managerInstalled(ShizukuShell shell) {
        try {
            String out = shell.exec("pm list packages " + MANAGER_PACKAGE, 15);
            return out.contains("package:" + MANAGER_PACKAGE);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Ensure the installed manager APK is byte-identical to the deployed
     * {@code kernelsu.apk} (the one selected for the running build).  Installs
     * or upgrades/downgrades it if needed.  Throws when the right manager
     * cannot be installed, so an exploit that relies on extracting the LKM
     * from it is never started with a mismatched manager.
     */
    public static String installManager(ShizukuShell shell) throws Exception {
        String remoteApk = Deploy.REMOTE_DIR + "/" + MANAGER_APK;
        String wantMd5 = remoteMd5(shell, remoteApk);
        if (wantMd5.isEmpty()) {
            throw new IllegalStateException("未找到已部署的 KernelSU 管理器 APK: " + remoteApk);
        }
        String oldVer = "";
        if (managerInstalled(shell)) {
            if (wantMd5.equals(installedApkMd5(shell))) {
                return "KernelSU 管理器已安装（" + managerVersion(shell) + "，与随附 APK 一致）";
            }
            oldVer = managerVersion(shell);
        }
        StringBuilder log = new StringBuilder();
        String out = shell.exec("pm install -r -d " + shellQuote(remoteApk) + " 2>&1", 180);
        log.append(out.trim());
        if (!installedMatches(shell, wantMd5) && !oldVer.isEmpty()) {
            // pm install -d cannot downgrade a non-debuggable package, so a
            // clean reinstall is needed when switching the manager downward
            // (e.g. 6.4.0 expects v3.3.1 while v3.3.2 is installed).
            // /data/adb/ksu (module data) is not touched by an app uninstall.
            String un = shell.exec("pm uninstall " + MANAGER_PACKAGE + " 2>&1", 60).trim();
            log.append("\n替换 KernelSU 管理器（已安装 ").append(oldVer)
               .append(" → 随附 APK）：").append(un);
            if (managerInstalled(shell)) {
                throw new IllegalStateException("无法卸载旧版 KernelSU 管理器（" + oldVer + "）\n" + log);
            }
            String out2 = shell.exec("pm install -r -d " + shellQuote(remoteApk) + " 2>&1", 180);
            log.append("\n").append(out2.trim());
        }
        if (!managerInstalled(shell)) {
            throw new IllegalStateException("KernelSU 管理器安装失败\n" + log);
        }
        String haveMd5 = installedApkMd5(shell);
        if (!wantMd5.equals(haveMd5)) {
            throw new IllegalStateException("KernelSU 管理器版本不匹配（已安装 " + managerVersion(shell)
                    + "，期望 md5 " + wantMd5 + "，实际 " + haveMd5 + "）\n" + log);
        }
        return log.toString().trim() + "\n[+] KernelSU 管理器安装成功（" + managerVersion(shell) + "）";
    }

    private static boolean installedMatches(ShizukuShell shell, String wantMd5) {
        return managerInstalled(shell) && wantMd5.equals(installedApkMd5(shell));
    }

    public static String managerVersion(ShizukuShell shell) {
        try {
            String out = shell.exec("dumpsys package " + MANAGER_PACKAGE
                    + " 2>/dev/null | grep -m1 versionName=", 15).trim();
            int i = out.indexOf("versionName=");
            return i >= 0 ? out.substring(i + "versionName=".length()) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String installedApkPath(ShizukuShell shell) {
        try {
            String out = shell.exec("pm path " + MANAGER_PACKAGE + " 2>/dev/null", 15);
            for (String line : out.split("\\R")) {
                line = line.trim();
                if (line.startsWith("package:")) {
                    return line.substring("package:".length()).trim();
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static String installedApkMd5(ShizukuShell shell) {
        String path = installedApkPath(shell);
        if (path.isEmpty()) {
            return "";
        }
        return remoteMd5(shell, path);
    }

    private static String remoteMd5(ShizukuShell shell, String path) {
        try {
            String out = shell.exec("md5sum " + shellQuote(path) + " 2>/dev/null", 15).trim();
            int sp = out.indexOf(' ');
            String sum = (sp > 0 ? out.substring(0, sp) : out).trim();
            return sum.length() == 32 ? sum : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String shellQuote(String s) {
        return ShizukuShell.shQuote(s);
    }
}
