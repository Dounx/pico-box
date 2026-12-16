// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.content.Context;

/**
 * Probes local and shell-mediated device state (kernel profile match, pbd,
 * KernelSU, GMS mount/cache status, SELinux, PARKED marker) and returns an
 * immutable {@link Snapshot}.
 */
public final class DeviceStatusProbe {

    public static final class Snapshot {
        public final String profileRelease;
        public final String kernelRelease;
        public final boolean profileOk;
        public final String buildIncremental;
        public final boolean pbdAlive;
        public final String pbdInfo;
        public final boolean ksuActive;
        public final String ksuMgrVersion;
        public final String selinuxMode;
        public final boolean parkedCurrentBoot;
        public final boolean gmsMounted;
        public final boolean gmsStaged;
        public final String gmsVersion;

        public Snapshot(String profileRelease, String kernelRelease, boolean profileOk,
                        String buildIncremental, boolean pbdAlive, String pbdInfo,
                        boolean ksuActive, String ksuMgrVersion, String selinuxMode,
                        boolean parkedCurrentBoot, boolean gmsMounted, boolean gmsStaged,
                        String gmsVersion) {
            this.profileRelease = profileRelease != null ? profileRelease : "";
            this.kernelRelease = kernelRelease != null ? kernelRelease : "";
            this.profileOk = profileOk;
            this.buildIncremental = buildIncremental != null ? buildIncremental : "";
            this.pbdAlive = pbdAlive;
            this.pbdInfo = pbdInfo != null ? pbdInfo : "";
            this.ksuActive = ksuActive;
            this.ksuMgrVersion = ksuMgrVersion != null ? ksuMgrVersion : "";
            this.selinuxMode = selinuxMode != null ? selinuxMode : "";
            this.parkedCurrentBoot = parkedCurrentBoot;
            this.gmsMounted = gmsMounted;
            this.gmsStaged = gmsStaged;
            this.gmsVersion = gmsVersion != null ? gmsVersion : "";
        }
    }

    private DeviceStatusProbe() {
    }

    /** Instant local-only snapshot (no Shizuku shell needed). */
    public static Snapshot localOnly(Context ctx) {
        String profile = RootController.profileRelease(ctx);
        String kernel = System.getProperty("os.version", "");
        boolean ok = !profile.isEmpty() && profile.equals(kernel);
        return new Snapshot(profile, kernel, ok, "", false, "", false, "", "", false, false, false, "");
    }

    /**
     * Queries live privilege &amp; GMS state via Shizuku shell on a worker thread.
     * Falls back to {@code base} if the shell query fails.
     */
    public static Snapshot probeRemote(Snapshot base, ShizukuShell shizuku) {
        if (shizuku == null || !shizuku.isBound()) {
            return base;
        }
        String info = runProbeScript(shizuku);
        if (info == null || info.startsWith("ERR=")) {
            return base;
        }
        return parse(base, info);
    }

    private static String runProbeScript(ShizukuShell shizuku) {
        try {
            String script =
                    "echo REL=$(getprop ro.build.version.incremental); " +
                    "echo BOOTID=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null); " +
                    "echo PARKID=$(cat " + RootController.PARKED + " 2>/dev/null); " +
                    "echo PBD=$(" + RootController.REMOTE_PBD + " ping " + RootController.REMOTE_SOCK + " 2>&1 | head -1); " +
                    "echo SU=$(/system/bin/su -c id 2>&1 | head -1); " +
                    "echo MGR=$(dumpsys package " + KsuController.MANAGER_PACKAGE + " 2>/dev/null | grep -m1 versionName=); " +
                    "echo ENF=$(getenforce); " +
                    "if [ -e /product/priv-app/GmsCore/GmsCore.apk ]; then echo GMSMNT=1; else echo GMSMNT=0; fi; " +
                    "echo GMSSTG=$(/system/bin/su -M -c 'if [ -f " + GmsController.DEV_MIRROR + "/priv-app/GmsCore/GmsCore.apk ]; then echo 1; else echo 0; fi' 2>/dev/null || echo 0); " +
                    "echo GMSVER=$(dumpsys package " + GmsController.GMS_PKG + " 2>/dev/null | grep -m1 versionName=)";
            return shizuku.exec(script, 25);
        } catch (Throwable t) {
            return "ERR=" + t.getMessage();
        }
    }

    static Snapshot parse(Snapshot base, String info) {
        String rel = "";
        String bootId = "";
        String parkId = "";
        String pbd = "";
        String su = "";
        String mgr = "";
        String enf = "";
        String gmsMnt = "";
        String gmsStg = "";
        String gmsVer = "";
        for (String line : info.split("\n")) {
            if (line.startsWith("REL=")) {
                rel = line.substring(4).trim();
            } else if (line.startsWith("BOOTID=")) {
                bootId = line.substring(7).trim();
            } else if (line.startsWith("PARKID=")) {
                parkId = line.substring(7).trim();
            } else if (line.startsWith("PBD=")) {
                pbd = line.substring(4).trim();
            } else if (line.startsWith("SU=")) {
                su = line.substring(3).trim();
            } else if (line.startsWith("MGR=")) {
                mgr = line.substring(4).trim();
            } else if (line.startsWith("ENF=")) {
                enf = line.substring(4).trim();
            } else if (line.startsWith("GMSMNT=")) {
                gmsMnt = line.substring(7).trim();
            } else if (line.startsWith("GMSSTG=")) {
                gmsStg = line.substring(7).trim();
            } else if (line.startsWith("GMSVER=")) {
                gmsVer = line.substring(7).trim();
            }
        }
        boolean pbdAlive = pbd.contains("PONG");
        String pbdInfo = pbdAlive ? pbd.replace("PONG ", "").trim() : "";
        boolean ksuActive = su.contains("u:r:ksu:s0");
        String ksuMgrVersion = mgr.replace("versionName=", "").trim();
        boolean parked = !parkId.isEmpty() && !bootId.isEmpty() && parkId.equals(bootId);
        boolean gmsMounted = "1".equals(gmsMnt);
        boolean gmsStaged = "1".equals(gmsStg);
        String cleanGmsVer = gmsVer.replace("versionName=", "").trim();
        int sp = cleanGmsVer.indexOf(' ');
        String gmsVersion = sp > 0 ? cleanGmsVer.substring(0, sp) : cleanGmsVer;

        return new Snapshot(
                base.profileRelease,
                base.kernelRelease,
                base.profileOk,
                rel,
                pbdAlive,
                pbdInfo,
                ksuActive,
                ksuMgrVersion,
                enf,
                parked,
                gmsMounted,
                gmsStaged,
                gmsVersion);
    }
}
