// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.content.Context;
import android.system.Os;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * PicoBox shell service.
 *
 * <p>This class is instantiated by the Shizuku server inside a dedicated
 * {@code app_process}.  When Shizuku was started through ADB, that process
 * runs as uid 2000 (shell) in the {@code u:r:shell:s0} SELinux domain with
 * the shell supplementary groups, i.e. it can run the CVE-2026-99491 exploit
 * exactly like {@code adb shell} can.</p>
 *
 * <p>The service deliberately does the bare minimum: execute commands and
 * return their output.  All policy decisions live in the app process.</p>
 */
public class PicoShellService extends IPicoShell.Stub {

    private static final String TAG = "PicoBoxShell";
    private static final int MAX_OUTPUT = 400_000;

    /** No-arg constructor required by Shizuku server for older API versions. */
    public PicoShellService() {
        Log.i(TAG, "PicoShellService()");
    }

    /** Context constructor used by Shizuku API v13 when available. */
    public PicoShellService(Context context) {
        Log.i(TAG, "PicoShellService(context)");
    }

    @Override
    public void destroy() {
        Log.i(TAG, "destroy requested");
        // Reserved method: Shizuku asks the user service to exit.
        System.exit(0);
    }

    @Override
    public int uid() {
        return Os.getuid();
    }

    @Override
    public String version() {
        return "pico-shell/2";
    }

    @Override
    public String exec(String cmd, int timeoutSec) {
        return run(cmd, timeoutSec)[0];
    }

    @Override
    public String[] execResult(String cmd, int timeoutSec) {
        return run(cmd, timeoutSec);
    }

    private static String[] run(String cmd, int timeoutSec) {
        if (cmd == null || cmd.isEmpty()) {
            return new String[]{"", "0"};
        }
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
            pb.redirectErrorStream(true);
            process = pb.start();

            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final InputStream in = process.getInputStream();
            Thread reader = new Thread(() -> {
                byte[] buf = new byte[8192];
                try {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        synchronized (out) {
                            if (out.size() < MAX_OUTPUT) {
                                out.write(buf, 0, n);
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }, "pico-shell-reader");
            reader.setDaemon(true);
            reader.start();

            int t = Math.max(1, timeoutSec);
            boolean finished = process.waitFor(t, java.util.concurrent.TimeUnit.SECONDS);
            int exitCode;
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
                exitCode = 124;
            } else {
                exitCode = process.exitValue();
            }
            reader.join(2000);

            String text;
            synchronized (out) {
                text = out.toString("UTF-8");
            }
            if (!finished) {
                text += "\n[pico-shell] 命令超时（" + t + "s）被终止";
            }
            if (text.length() > MAX_OUTPUT) {
                text = text.substring(0, MAX_OUTPUT) + "\n[pico-shell] 输出过大已截断";
            }
            return new String[]{text, String.valueOf(exitCode)};
        } catch (Exception e) {
            Log.w(TAG, "exec failed", e);
            return new String[]{"[pico-shell] 执行失败: " + e, "127"};
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
