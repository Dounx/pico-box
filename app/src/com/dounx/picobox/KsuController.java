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
 *       ({@code exp --ksu}); it patches the module's symbols against the
 *       bundled {@code ko-syms.txt} table and loads it with finit_module.</li>
 * </ol>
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

    public static String installManager(ShizukuShell shell) throws Exception {
        if (managerInstalled(shell)) {
            return "KernelSU 管理器已安装";
        }
        String out = shell.exec("pm install -r -d " + Deploy.REMOTE_DIR + "/" + MANAGER_APK + " 2>&1", 180);
        if (managerInstalled(shell)) {
            return out.trim() + "\n[+] KernelSU 管理器安装成功";
        }
        return out.trim() + "\n[-] KernelSU 管理器安装失败";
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
}
