// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * In-app Google Mobile Services (GMS) installer & enabler for PICO Space Pro
 * (swan, Android 16, PICO OS 6.4.0) under KernelSU late-load.
 *
 * <p>Strategy (verified on swan 6.4.0 / kernel 6.12.58):
 * <ul>
 *   <li>Stages core GMS priv-apps (GmsCore, Phonesky, GoogleServicesFramework,
 *       GooglePartnerSetup) + Android 16 privapp/sysconfig XMLs + swan-specific
 *       supplemental privapp allowlist onto a /product mirror in
 *       {@code /data/local/gms/product} (217 MB stock /product + 287 MB GMS).</li>
 *   <li>Because the mirror persists in {@code /data/local/gms/product},
 *       subsequent boots skip downloading & copying and bind-mount in <1s.</li>
 *   <li>Applies live SELinux rules for {@code hal_audio_default} (unblocks
 *       Qualcomm audio HAL on soft-reboot) and {@code gmscore_app} (allows
 *       PICO spatial_container_service so GMS UI windows don't NPE), flushes
 *       servicemanager's userspace AVC via {@code /sys/fs/selinux/load},
 *       triggers {@code ksud soft-reboot} from a detached {@code setsid} script,
 *       grants full GMS runtime permissions (including BLE scan for passkeys),
 *       and launches Google Play Store.</li>
 * </ul>
 * Never writes to /system, /product, /vendor, or /boot; a normal reboot
 * restores stock state.</p>
 */
public class GmsController {

    private static final String TAG = "PicoBoxGms";

    public static final String GMS_PKG = "com.google.android.gms";
    public static final String PLAY_PKG = "com.android.vending";
    public static final String GSF_PKG = "com.google.android.gsf";

    public static final String DEV_ROOT = "/data/local/gms";
    public static final String DEV_MIRROR = DEV_ROOT + "/product";
    public static final String DEV_OVERLAY = DEV_ROOT + "/overlay";
    public static final String DEV_ENABLE_SCRIPT = DEV_ROOT + "/run_enable.sh";
    public static final String DEV_ENABLE_LOG = DEV_ROOT + "/enable.log";

    public static final String GAPPS_TAG = "MindTheGapps-16.0.0-arm64-20261023_034858";
    public static final String GAPPS_URL =
            "https://github.com/MindTheGapps/16.0.0-arm64/releases/download/"
                    + GAPPS_TAG + "/" + GAPPS_TAG + ".zip";
    public static final String GAPPS_SHA256 =
            "6929593937cd85541228e4e5db9cbb5455338bf33c75eabf610de632ac155810";

    public interface Progress {
        void onStep(String dialSub, String logLine);
    }

    private static final Map<String, String> ZIP_EXTRACT_MAP = new HashMap<>();
    static {
        ZIP_EXTRACT_MAP.put("system/product/priv-app/GmsCore/GmsCore.apk",
                "priv-app/GmsCore/GmsCore.apk");
        ZIP_EXTRACT_MAP.put("system/product/priv-app/Phonesky/Phonesky.apk",
                "priv-app/Phonesky/Phonesky.apk");
        ZIP_EXTRACT_MAP.put("system/system_ext/priv-app/GoogleServicesFramework/GoogleServicesFramework.apk",
                "priv-app/GoogleServicesFramework/GoogleServicesFramework.apk");
        ZIP_EXTRACT_MAP.put("system/product/priv-app/GooglePartnerSetup/GooglePartnerSetup.apk",
                "priv-app/GooglePartnerSetup/GooglePartnerSetup.apk");
        ZIP_EXTRACT_MAP.put("system/product/etc/permissions/privapp-permissions-google-product.xml",
                "etc/permissions/privapp-permissions-google-product.xml");
        ZIP_EXTRACT_MAP.put("system/product/etc/permissions/privapp-permissions-mtg.xml",
                "etc/permissions/privapp-permissions-mtg.xml");
        ZIP_EXTRACT_MAP.put("system/product/etc/sysconfig/google.xml",
                "etc/sysconfig/google.xml");
        ZIP_EXTRACT_MAP.put("system/product/etc/sysconfig/google-hiddenapi-package-allowlist.xml",
                "etc/sysconfig/google-hiddenapi-package-allowlist.xml");
        ZIP_EXTRACT_MAP.put("system/product/etc/sysconfig/sysconfig-mtg.xml",
                "etc/sysconfig/sysconfig-mtg.xml");
    }

    private static final String SWAN_PRIVAPP_XML =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
            + "<permissions>\n"
            + "    <privapp-permissions package=\"com.google.android.gsf\">\n"
            + "        <permission name=\"android.permission.ACCESS_CACHE_FILESYSTEM\"/>\n"
            + "        <permission name=\"android.permission.ACCESS_DOWNLOAD_MANAGER\"/>\n"
            + "        <permission name=\"android.permission.ACCESS_DOWNLOAD_MANAGER_ADVANCED\"/>\n"
            + "        <permission name=\"android.permission.BACKUP\"/>\n"
            + "        <permission name=\"android.permission.CHANGE_COMPONENT_ENABLED_STATE\"/>\n"
            + "        <permission name=\"android.permission.DUMP\"/>\n"
            + "        <permission name=\"android.permission.INTERACT_ACROSS_USERS\"/>\n"
            + "        <permission name=\"android.permission.INVOKE_CARRIER_SETUP\"/>\n"
            + "        <permission name=\"android.permission.MANAGE_USERS\"/>\n"
            + "        <permission name=\"android.permission.MASTER_CLEAR\"/>\n"
            + "        <permission name=\"android.permission.READ_DREAM_STATE\"/>\n"
            + "        <permission name=\"android.permission.READ_NETWORK_USAGE_HISTORY\"/>\n"
            + "        <permission name=\"android.permission.REBOOT\"/>\n"
            + "        <permission name=\"android.permission.RECEIVE_DATA_ACTIVITY_CHANGE\"/>\n"
            + "        <permission name=\"android.permission.RECOVERY\"/>\n"
            + "        <permission name=\"android.permission.SET_TIME\"/>\n"
            + "        <permission name=\"android.permission.STATUS_BAR\"/>\n"
            + "        <permission name=\"android.permission.UPDATE_DEVICE_STATS\"/>\n"
            + "        <permission name=\"android.permission.WRITE_GSERVICES\"/>\n"
            + "        <permission name=\"android.permission.WRITE_SECURE_SETTINGS\"/>\n"
            + "    </privapp-permissions>\n"
            + "    <privapp-permissions package=\"com.google.android.gms\">\n"
            + "        <permission name=\"android.permission.ACCESS_DOWNLOAD_MANAGER\"/>\n"
            + "        <permission name=\"android.permission.ACCESS_DOWNLOAD_MANAGER_ADVANCED\"/>\n"
            + "    </privapp-permissions>\n"
            + "    <privapp-permissions package=\"com.android.vending\">\n"
            + "        <permission name=\"android.permission.ACCESS_DOWNLOAD_MANAGER\"/>\n"
            + "        <permission name=\"android.permission.ACCESS_DOWNLOAD_MANAGER_ADVANCED\"/>\n"
            + "    </privapp-permissions>\n"
            + "</permissions>\n";

    private static final String[] GMS_RUNTIME_PERMS = new String[] {
            "android.permission.BLUETOOTH_SCAN",
            "android.permission.BLUETOOTH_CONNECT",
            "android.permission.BLUETOOTH_ADVERTISE",
            "android.permission.NEARBY_WIFI_DEVICES",
            "android.permission.CAMERA",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.GET_ACCOUNTS",
            "android.permission.READ_CONTACTS",
            "android.permission.WRITE_CONTACTS",
            "android.permission.READ_PHONE_STATE",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.ACTIVITY_RECOGNITION",
            "android.permission.UWB_RANGING"
    };

    private static final String[] PLAY_RUNTIME_PERMS = new String[] {
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.GET_ACCOUNTS",
            "android.permission.READ_PHONE_STATE",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION"
    };

    // -------------------------------------------------------------- queries

    public static boolean isMirrorReady(ShizukuShell shell) {
        try {
            String fp = Build.FINGERPRINT != null ? Build.FINGERPRINT : "";
            String out = ksuExec(shell,
                    "if [ -f " + DEV_MIRROR + "/priv-app/GmsCore/GmsCore.apk ]"
                            + " && [ -f " + DEV_MIRROR + "/etc/permissions/privapp-permissions-google-swan.xml ]"
                            + " && [ \"$(cat " + DEV_ROOT + "/base_fingerprint 2>/dev/null)\" = " + sq(fp) + " ]; then"
                            + " echo READY; else echo MISSING; fi",
                    15);
            return out.contains("READY");
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isMounted(ShizukuShell shell) {
        try {
            String out = shell.exec(
                    "if [ -e /product/priv-app/GmsCore/GmsCore.apk ]; then echo YES; else echo NO; fi",
                    10);
            return out.contains("YES");
        } catch (Exception e) {
            return false;
        }
    }

    // -------------------------------------------------------- main workflow

    /**
     * One-tap in-app GMS install & enable.
     * Stages MindTheGapps 16.0 arm64 into /data/local/gms/product if not cached,
     * then launches a detached root script that mounts /product, patches SELinux,
     * flushes servicemanager AVC, runs ksud soft-reboot, grants permissions, and
     * opens Google Play Store.
     */
    public static String installAndEnable(Context context, ShizukuShell shell, Progress progress) throws Exception {
        if (!RootController.isKsuActive(shell)) {
            throw new IllegalStateException("需要先启用 KernelSU（u:r:ksu:s0），临时 Root (pbd) 无法挂载系统目录。");
        }
        StringBuilder log = new StringBuilder();

        if (isMounted(shell)) {
            // Already mounted on this boot: ensure SELinux & permissions are applied.
            emit(progress, "正在刷新 GMS 权限…", "[*] GMS 已在本次开机挂载，正在补齐 SELinux 规则与运行时权限…", log);
            applySepolicyAndFlush(shell);
            String grants = grantPermissions(shell);
            log.append(grants).append("\n");
            return log.toString();
        }

        if (!isMirrorReady(shell)) {
            stageMirrorOnDevice(context, shell, progress, log);
        } else {
            emit(progress, "命中本地 GMS 镜像…", "[+] 检测到已缓存的 /data/local/gms/product 镜像，跳过下载与拷贝。", log);
        }

        // Write detached enable script and launch it in PID 1 mount namespace.
        emit(progress, "准备挂载并软重启…", "[*] 写入后台挂载脚本并触发框架软重启（约 15 秒，完成后自动打开 Google Play）…", log);
        File workDir = new File(context.getFilesDir(), "gms");
        if (!workDir.exists() && !workDir.mkdirs()) {
            throw new IllegalStateException("无法创建工作目录: " + workDir);
        }
        File localScript = new File(workDir, "run_enable.sh");
        writeText(localScript, buildDetachedEnableScript());

        String launchCmd = "set -e; mkdir -p " + DEV_ROOT
                + "; cp " + sq(localScript.getAbsolutePath()) + " " + DEV_ENABLE_SCRIPT
                + "; chmod 755 " + DEV_ENABLE_SCRIPT
                + "; rm -f " + sq(localScript.getAbsolutePath())
                + "; setsid /system/bin/sh " + DEV_ENABLE_SCRIPT
                + " </dev/null >" + DEV_ENABLE_LOG + " 2>&1 & echo LAUNCHED";
        String out = ksuExec(shell, launchCmd, 20);
        if (!out.contains("LAUNCHED")) {
            throw new IllegalStateException("启动后台挂载脚本失败: " + out);
        }
        log.append("[+] 后台挂载与软重启流程已启动，请稍候约 15 秒，系统界面刷新后将自动打开 Google Play 商店。\n");
        return log.toString();
    }

    /**
     * Download (if needed), verify SHA-256, extract core 4 GMS APKs + XMLs,
     * and build the /product mirror at /data/local/gms/product.
     */
    private static void stageMirrorOnDevice(Context context, ShizukuShell shell,
                                            Progress progress, StringBuilder log) throws Exception {
        File workDir = new File(context.getFilesDir(), "gms");
        if (!workDir.exists() && !workDir.mkdirs()) {
            throw new IllegalStateException("无法创建工作目录: " + workDir);
        }
        File zipFile = new File(workDir, GAPPS_TAG + ".zip");
        File stagedDir = new File(workDir, "staged");

        // 1. Reuse existing valid zip in app dir or /sdcard/Download if present.
        boolean haveValidZip = false;
        if (zipFile.isFile() && zipFile.length() > 100_000_000L) {
            emit(progress, "校验已缓存 GApps…", "[*] 校验本地缓存 " + zipFile.getName() + " SHA-256…", log);
            if (GAPPS_SHA256.equalsIgnoreCase(sha256File(zipFile))) {
                haveValidZip = true;
                log.append("[+] 本地 GApps 校验通过。\n");
            } else {
                zipFile.delete();
            }
        }
        if (!haveValidZip) {
            // Check if user manually placed MindTheGapps-16*.zip in /sdcard/Download
            String sdMatch = shell.exec(
                    "ls -t /sdcard/Download/MindTheGapps-16*.zip 2>/dev/null | head -n 1", 10).trim();
            if (!sdMatch.isEmpty()) {
                emit(progress, "发现本地下载包…", "[*] 使用 /sdcard/Download 中的 GApps 包: " + sdMatch, log);
                ksuExec(shell, "cp " + sq(sdMatch) + " " + sq(zipFile.getAbsolutePath())
                        + " && chmod 644 " + sq(zipFile.getAbsolutePath()), 60);
                if (zipFile.isFile() && zipFile.length() > 100_000_000L) {
                    haveValidZip = true;
                }
            }
        }
        if (!haveValidZip) {
            emit(progress, "下载 MindTheGapps…",
                    "[*] 正在下载官方 Android 16 arm64 MindTheGapps（约 500 MB，需可访问 GitHub 网络）…", log);
            downloadFile(GAPPS_URL, zipFile, progress);
            emit(progress, "校验 GApps SHA-256…", "[*] 下载完成，正在校验 SHA-256…", log);
            String actual = sha256File(zipFile);
            if (!GAPPS_SHA256.equalsIgnoreCase(actual)) {
                zipFile.delete();
                throw new IllegalStateException("GApps SHA-256 校验失败\n期望: " + GAPPS_SHA256 + "\n实际: " + actual);
            }
            log.append("[+] MindTheGapps 下载并校验通过。\n");
        }

        // 2. Extract only the 4 core priv-app APKs + 5 XML configs + swan supplemental XML.
        emit(progress, "解压核心 GMS 组件…", "[*] 解压 4 个核心 GMS APK 与权限/sysconfig 配置…", log);
        deleteRecursive(stagedDir);
        int extracted = extractCoreGms(zipFile, stagedDir);
        if (extracted < 9) {
            deleteRecursive(stagedDir);
            throw new IllegalStateException("GApps 解压不完整（仅解出 " + extracted + "/9 个核心文件）");
        }
        File swanXml = new File(stagedDir, "etc/permissions/privapp-permissions-google-swan.xml");
        writeText(swanXml, SWAN_PRIVAPP_XML);
        // Remove the 500 MB zip immediately to free storage
        zipFile.delete();
        log.append("[+] 已解压核心 GMS 载荷并清理临时压缩包。\n");

        // 3. Mirror stock /product (~217 MB) + merge GMS overlay + chcon u:object_r:system_file:s0.
        emit(progress, "构建 /product 镜像…", "[*] 镜像原厂 /product（约 217 MB）并合入 GMS 与 SELinux 标签…", log);
        String fp = Build.FINGERPRINT != null ? Build.FINGERPRINT : "";
        String mirrorScript =
                "set -e\n"
                + "if [ -e /product/priv-app/GmsCore/GmsCore.apk ]; then\n"
                + "  echo 'ERROR: /product/priv-app already mounted' >&2; exit 1\n"
                + "fi\n"
                + "mkdir -p " + DEV_ROOT + "\n"
                + "rm -rf " + DEV_OVERLAY + "\n"
                + "mv " + sq(stagedDir.getAbsolutePath()) + " " + DEV_OVERLAY + "\n"
                + "CUR_FP=$(cat " + DEV_ROOT + "/base_fingerprint 2>/dev/null || true)\n"
                + "if [ \"$CUR_FP\" != " + sq(fp) + " ] || [ ! -d " + DEV_MIRROR + "/priv-app/XRRuntime ]; then\n"
                + "  rm -rf " + DEV_MIRROR + "\n"
                + "  mkdir -p " + DEV_MIRROR + "/priv-app " + DEV_MIRROR + "/etc/permissions " + DEV_MIRROR + "/etc/sysconfig\n"
                + "  cp -a /product/priv-app/. " + DEV_MIRROR + "/priv-app/\n"
                + "  cp -a /product/etc/permissions/. " + DEV_MIRROR + "/etc/permissions/\n"
                + "  cp -a /product/etc/sysconfig/. " + DEV_MIRROR + "/etc/sysconfig/\n"
                + "  printf '%s\\n' " + sq(fp) + " > " + DEV_ROOT + "/base_fingerprint\n"
                + "else\n"
                + "  rm -rf " + DEV_MIRROR + "/priv-app/GmsCore "
                + DEV_MIRROR + "/priv-app/Phonesky "
                + DEV_MIRROR + "/priv-app/GoogleServicesFramework "
                + DEV_MIRROR + "/priv-app/GooglePartnerSetup\n"
                + "fi\n"
                + "cp -a " + DEV_OVERLAY + "/priv-app/. " + DEV_MIRROR + "/priv-app/\n"
                + "cp -a " + DEV_OVERLAY + "/etc/permissions/. " + DEV_MIRROR + "/etc/permissions/\n"
                + "cp -a " + DEV_OVERLAY + "/etc/sysconfig/. " + DEV_MIRROR + "/etc/sysconfig/\n"
                + "rm -rf " + DEV_OVERLAY + "\n"
                + "chown -R 0:0 " + DEV_MIRROR + "\n"
                + "find " + DEV_MIRROR + " -type d -exec chmod 755 {} +\n"
                + "find " + DEV_MIRROR + " -type f -exec chmod 644 {} +\n"
                + "chcon -R u:object_r:system_file:s0 " + DEV_MIRROR + "\n"
                + "du -sh " + DEV_MIRROR + "\n";

        String mirrorOut = ksuExec(shell, mirrorScript, 180);
        deleteRecursive(stagedDir);
        log.append("[+] /product 镜像就绪: ").append(mirrorOut.trim()).append("\n");
    }

    // --------------------------------------------------- maintenance helpers

    public static String grantPermissions(ShizukuShell shell) throws Exception {
        if (!RootController.isKsuActive(shell)) {
            throw new IllegalStateException("需要 KernelSU (su) 权限。");
        }
        StringBuilder sb = new StringBuilder();
        for (String p : GMS_RUNTIME_PERMS) {
            sb.append("pm grant ").append(GMS_PKG).append(" ").append(p).append(" 2>/dev/null || true\n");
        }
        for (String p : PLAY_RUNTIME_PERMS) {
            sb.append("pm grant ").append(PLAY_PKG).append(" ").append(p).append(" 2>/dev/null || true\n");
        }
        sb.append("echo GRANTS_DONE\n");
        String out = ksuExec(shell, sb.toString(), 40);
        return out.contains("GRANTS_DONE")
                ? "[+] 已为 GMS 与 Google Play 补授全部运行时权限（含蓝牙扫描、相机、定位、附近设备）。"
                : out;
    }

    public static String applySepolicyAndFlush(ShizukuShell shell) throws Exception {
        String script = buildSepolicyPatchSnippet() + "\necho SEPOLICY_DONE\n";
        return ksuExec(shell, script, 20);
    }

    /**
     * Uninstall any /data/app update of com.google.android.gms (e.g. 26.x)
     * so it reverts to our mounted /product/priv-app 25.38.30 version,
     * fixing the "Checking info" hang on new Google account sign-ins.
     */
    public static String revertGmsUpdate(ShizukuShell shell) throws Exception {
        if (!RootController.isKsuActive(shell)) {
            throw new IllegalStateException("需要 KernelSU (su) 权限。");
        }
        StringBuilder sb = new StringBuilder();
        sb.append("pm uninstall ").append(GMS_PKG).append(" 2>&1 || true\n");
        for (String p : GMS_RUNTIME_PERMS) {
            sb.append("pm grant ").append(GMS_PKG).append(" ").append(p).append(" 2>/dev/null || true\n");
        }
        sb.append("am force-stop ").append(PLAY_PKG).append(" 2>/dev/null || true\n");
        sb.append("pm path ").append(GMS_PKG).append("\n");
        sb.append("dumpsys package ").append(GMS_PKG).append(" | grep -m1 versionName= || true\n");
        return ksuExec(shell, sb.toString(), 40);
    }

    public static String disableMounts(ShizukuShell shell) throws Exception {
        if (!RootController.isKsuActive(shell)) {
            throw new IllegalStateException("需要 KernelSU (su) 权限。");
        }
        String script =
                "for m in /product/etc/sysconfig /product/etc/permissions /product/priv-app; do\n"
                + "  if [ -e \"$m/GmsCore\" ] || [ -e \"$m/privapp-permissions-google-swan.xml\" ] || [ -e \"$m/sysconfig-mtg.xml\" ]; then\n"
                + "    umount \"$m\" 2>/dev/null || umount -l \"$m\" 2>/dev/null || true\n"
                + "    echo \"[-] Unmounted $m\"\n"
                + "  fi\n"
                + "done\n"
                + "echo DISABLE_DONE\n";
        String out = ksuExec(shell, script, 20);
        return out + "\n提示：要彻底恢复原厂干净状态，请直接重启设备。";
    }

    public static String cleanCache(Context context, ShizukuShell shell) throws Exception {
        if (!RootController.isKsuActive(shell)) {
            throw new IllegalStateException("需要 KernelSU (su) 权限。");
        }
        deleteRecursive(new File(context.getFilesDir(), "gms"));
        String script =
                "for m in /product/etc/sysconfig /product/etc/permissions /product/priv-app; do\n"
                + "  if [ -e \"$m/GmsCore\" ] || [ -e \"$m/privapp-permissions-google-swan.xml\" ] || [ -e \"$m/sysconfig-mtg.xml\" ]; then\n"
                + "    umount \"$m\" 2>/dev/null || umount -l \"$m\" 2>/dev/null || true\n"
                + "  fi\n"
                + "done\n"
                + "rm -rf " + DEV_ROOT + "\n"
                + "echo CLEANED\n";
        return ksuExec(shell, script, 30);
    }

    // --------------------------------------------------- script builders

    private static String buildSepolicyPatchSnippet() {
        return "/data/adb/ksud sepolicy patch \""
                + "allow hal_audio_default hal_audio_default socket *\n"
                + "allow hal_audio_default vendor_pd_locater_dbg_prop file *\n"
                + "allow gmscore_app spatial_container_service service_manager find\n"
                + "allow gmscore_app apprecordservice_service service_manager find\n"
                + "allow gmscore_app vendor_hal_unsignedhexlp_service service_manager find\n"
                + "allow gmscore_app pxr_notification_service service_manager find\n"
                + "allow gmscore_app pvr_manager_service service_manager find\n"
                + "allow gmscore_app pxrconfigurationservice_service service_manager find\n"
                + "allow gmscore_app pxrhmdservice_service service_manager find\n"
                + "allow gmscore_app pxr_net_service service_manager find\"\n"
                + "cp /sys/fs/selinux/policy /data/local/tmp/cur_sepolicy\n"
                + "dd if=/data/local/tmp/cur_sepolicy of=/sys/fs/selinux/load bs=4194304 2>/dev/null || true\n"
                + "rm -f /data/local/tmp/cur_sepolicy\n";
    }

    private static String buildDetachedEnableScript() {
        StringBuilder sb = new StringBuilder();
        sb.append("#!/system/bin/sh\n");
        sb.append("set -e\n");
        sb.append("echo \"[$(date)] PicoBox GMS detached enable starting\"\n");
        sb.append("chcon -R u:object_r:system_file:s0 ").append(DEV_MIRROR).append("\n");
        sb.append("mount_bind() {\n");
        sb.append("  if [ ! -e \"$2/$3\" ]; then\n");
        sb.append("    mount --bind \"$1\" \"$2\"\n");
        sb.append("    mount -o remount,ro,bind \"$2\" 2>/dev/null || true\n");
        sb.append("    echo \"[+] Mounted $2\"\n");
        sb.append("  fi\n");
        sb.append("}\n");
        sb.append("mount_bind ").append(DEV_MIRROR).append("/priv-app /product/priv-app GmsCore/GmsCore.apk\n");
        sb.append("mount_bind ").append(DEV_MIRROR).append("/etc/permissions /product/etc/permissions privapp-permissions-google-swan.xml\n");
        sb.append("mount_bind ").append(DEV_MIRROR).append("/etc/sysconfig /product/etc/sysconfig sysconfig-mtg.xml\n");
        sb.append("/data/adb/ksud resetprop persist.sys.process_intercept.enable 0 || true\n");
        sb.append(buildSepolicyPatchSnippet());
        sb.append("sleep 1\n");
        sb.append("OLD_SS=$(pidof system_server || true)\n");
        sb.append("/data/adb/ksud soft-reboot\n");
        sb.append("i=0\n");
        sb.append("while [ $i -lt 45 ]; do\n");
        sb.append("  sleep 2\n");
        sb.append("  i=$((i + 1))\n");
        sb.append("  NEW_SS=$(pidof system_server || true)\n");
        sb.append("  BC=$(getprop sys.boot_completed || true)\n");
        sb.append("  if [ -n \"$NEW_SS\" ] && [ \"$NEW_SS\" != \"$OLD_SS\" ] && [ \"$BC\" = \"1\" ]; then\n");
        sb.append("    if pm path ").append(GMS_PKG).append(" 2>/dev/null | grep -q '^package:'; then\n");
        sb.append("      echo \"[+] Soft-reboot ready (system_server=$NEW_SS)\"\n");
        sb.append("      break\n");
        sb.append("    fi\n");
        sb.append("  fi\n");
        sb.append("done\n");
        for (String p : GMS_RUNTIME_PERMS) {
            sb.append("pm grant ").append(GMS_PKG).append(" ").append(p).append(" 2>/dev/null || true\n");
        }
        for (String p : PLAY_RUNTIME_PERMS) {
            sb.append("pm grant ").append(PLAY_PKG).append(" ").append(p).append(" 2>/dev/null || true\n");
        }
        // Restart shizuku_server so PicoBox reconnects cleanly to the new system_server
        sb.append("SZ_APK=$(pm path moe.shizuku.privileged.api 2>/dev/null | sed 's/^package://')\n");
        sb.append("if [ -n \"$SZ_APK\" ]; then\n");
        sb.append("  SZ_LIB=\"$(dirname \"$SZ_APK\")/lib/arm64/libshizuku.so\"\n");
        sb.append("  [ -x \"$SZ_LIB\" ] && su 2000 -c \"$SZ_LIB\" >/dev/null 2>&1 || true\n");
        sb.append("fi\n");
        sb.append("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p ")
                .append(PLAY_PKG).append(" 2>/dev/null || true\n");
        sb.append("echo \"[$(date)] PicoBox GMS enable complete\"\n");
        return sb.toString();
    }

    // --------------------------------------------------- IO & network utils

    private static void downloadFile(String urlStr, File dest, Progress progress) throws Exception {
        File part = new File(dest.getParentFile(), dest.getName() + ".part");
        HttpURLConnection conn = openWithRedirects(urlStr);
        try {
            long total = conn.getContentLengthLong();
            long downloaded = 0;
            long lastReport = 0;
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 65536);
                 OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    downloaded += n;
                    long now = System.currentTimeMillis();
                    if (progress != null && (now - lastReport >= 600 || downloaded == total)) {
                        lastReport = now;
                        if (total > 0) {
                            int pct = (int) ((downloaded * 100L) / total);
                            String sub = String.format(Locale.US, "下载 GApps %d%% (%d/%d MB)",
                                    pct, downloaded / (1024 * 1024), total / (1024 * 1024));
                            progress.onStep(sub, null);
                        } else {
                            String sub = String.format(Locale.US, "下载 GApps %d MB…",
                                    downloaded / (1024 * 1024));
                            progress.onStep(sub, null);
                        }
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
        if (dest.exists()) {
            dest.delete();
        }
        if (!part.renameTo(dest)) {
            throw new IllegalStateException("重命名下载文件失败: " + part);
        }
    }

    private static HttpURLConnection openWithRedirects(String urlStr) throws Exception {
        String cur = urlStr;
        for (int hops = 0; hops < 8; hops++) {
            HttpURLConnection conn = (HttpURLConnection) URI.create(cur).toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(30_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "PicoBox/0.2");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IllegalStateException("下载重定向缺少 Location");
                }
                cur = URI.create(cur).resolve(loc).toString();
                continue;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect();
                throw new IllegalStateException("下载失败 HTTP " + code + "（请确认头显网络可访问 GitHub）");
            }
            return conn;
        }
        throw new IllegalStateException("下载重定向次数过多");
    }

    private static int extractCoreGms(File zipFile, File destRoot) throws Exception {
        int count = 0;
        byte[] buf = new byte[65536];
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile), 65536))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String relTarget = ZIP_EXTRACT_MAP.get(entry.getName());
                if (relTarget != null) {
                    File outFile = new File(destRoot, relTarget);
                    File parent = outFile.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        throw new IllegalStateException("无法创建目录: " + parent);
                    }
                    try (OutputStream out = new FileOutputStream(outFile)) {
                        int n;
                        while ((n = zis.read(buf)) > 0) {
                            out.write(buf, 0, n);
                        }
                    }
                    count++;
                }
                zis.closeEntry();
            }
        }
        return count;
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
        byte[] digest = md.digest();
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            hex.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return hex.toString();
    }

    private static void writeText(File f, String text) throws Exception {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("无法创建目录: " + parent);
        }
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        f.delete();
    }

    private static String ksuExec(ShizukuShell shell, String script, int timeoutSec) throws Exception {
        String cmd = "/system/bin/su -M -c " + sq(script);
        Log.d(TAG, "ksuExec (timeout=" + timeoutSec + "s)");
        return shell.exec(cmd, timeoutSec);
    }

    private static String sq(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static void emit(Progress p, String sub, String logLine, StringBuilder log) {
        if (logLine != null) {
            log.append(logLine).append("\n");
        }
        if (p != null) {
            p.onStep(sub, logLine);
        }
    }
}
