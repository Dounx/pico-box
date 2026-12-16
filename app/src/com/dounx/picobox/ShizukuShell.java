// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.util.Log;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;

/**
 * Thin wrapper around Shizuku's user-service API.
 *
 * <p>We use a Shizuku "user service" instead of the (now deprecated and
 * private) {@code Shizuku.newProcess}: the user service is instantiated by the
 * Shizuku server in its own {@code app_process}, running as uid 2000 shell in
 * the shell SELinux domain, which is precisely the context needed to run the
 * CVE-2026-99491 exploit.</p>
 */
public class ShizukuShell {

    public static final String SHIZUKU_PACKAGE = "moe.shizuku.privileged.api";
    public static final int REQUEST_PERMISSION_CODE = 0x5348; // "SH"

    private static final String TAG = "PicoBoxShizuku";
    private static final long BIND_TIMEOUT_MS = 15000L;

    public interface Listener {
        void onShellStateChanged();
    }

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bindExecutor = Executors.newSingleThreadExecutor();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private volatile IPicoShell shell;
    private volatile boolean binding;
    private volatile String lastError = "";
    private volatile CountDownLatch bindLatch;

    private Shizuku.UserServiceArgs serviceArgs;
    private ServiceConnection serviceConnection;

    private final Shizuku.OnBinderReceivedListener binderListener = this::onShizukuBinderReceived;
    private final Shizuku.OnBinderDeadListener binderDeadListener = this::onShizukuBinderDead;
    private final Shizuku.OnRequestPermissionResultListener permissionListener =
            (requestCode, grantResult) -> {
                if (requestCode == REQUEST_PERMISSION_CODE) {
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        lastError = "";
                        mainHandler.post(this::ensureBoundAsync);
                    }
                    notifyChanged();
                }
            };

    public ShizukuShell(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void start() {
        try {
            Shizuku.addBinderReceivedListenerSticky(binderListener);
            Shizuku.addBinderDeadListener(binderDeadListener);
            Shizuku.addRequestPermissionResultListener(permissionListener);
        } catch (Throwable t) {
            Log.w(TAG, "register Shizuku listeners failed", t);
        }
        onShizukuBinderReceived();
    }

    public void stop() {
        try {
            Shizuku.removeBinderReceivedListener(binderListener);
            Shizuku.removeBinderDeadListener(binderDeadListener);
            Shizuku.removeRequestPermissionResultListener(permissionListener);
        } catch (Throwable ignored) {
        }
        unbind(false);
        bindExecutor.shutdownNow();
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) {
            listeners.add(l);
        }
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyChanged() {
        mainHandler.post(() -> {
            for (Listener l : listeners) {
                try {
                    l.onShellStateChanged();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private void onShizukuBinderReceived() {
        if (binderAlive() && hasPermission()) {
            mainHandler.post(this::ensureBoundAsync);
        }
        notifyChanged();
    }

    private void onShizukuBinderDead() {
        shell = null;
        lastError = "Shizuku 服务已停止";
        notifyChanged();
    }

    // ---- Shizuku capability probes ----------------------------------------

    public boolean shizukuInstalled() {
        try {
            PackageManager pm = appContext.getPackageManager();
            pm.getPackageInfo(SHIZUKU_PACKAGE, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean binderAlive() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean hasPermission() {
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public void requestPermission() {
        try {
            Shizuku.requestPermission(REQUEST_PERMISSION_CODE);
        } catch (Throwable t) {
            lastError = "请求 Shizuku 权限失败: " + t;
            Log.w(TAG, "requestPermission failed", t);
        }
    }

    public int shizukuVersion() {
        try {
            return Shizuku.getVersion();
        } catch (Throwable t) {
            return -1;
        }
    }

    public boolean isBound() {
        return shell != null;
    }

    public String lastError() {
        return lastError;
    }

    // ---- user service binding ---------------------------------------------

    private synchronized Shizuku.UserServiceArgs serviceArgs() {
        if (serviceArgs == null) {
            serviceArgs = new Shizuku.UserServiceArgs(
                    new ComponentName(appContext.getPackageName(), PicoShellService.class.getName()))
                    .daemon(true)
                    .processNameSuffix("shell")
                    .version(1)
                    .debuggable(false);
        }
        return serviceArgs;
    }

    private synchronized ServiceConnection serviceConnection() {
        if (serviceConnection == null) {
            serviceConnection = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder binder) {
                    try {
                        shell = IPicoShell.Stub.asInterface(binder);
                        lastError = "";
                        Log.i(TAG, "user service connected: uid=" + shell.uid());
                    } catch (Throwable t) {
                        lastError = "绑定 shell 服务失败: " + t;
                        shell = null;
                    }
                    CountDownLatch latch = bindLatch;
                    if (latch != null) {
                        latch.countDown();
                    }
                    notifyChanged();
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    shell = null;
                    lastError = "shell 服务已断开（Shizuku 可能被重启）";
                    notifyChanged();
                }

                @Override
                public void onBindingDied(ComponentName name) {
                    shell = null;
                    lastError = "shell 服务绑定失效";
                    notifyChanged();
                }
            };
        }
        return serviceConnection;
    }

    /** Bind the shell user service if possible; returns true when bound. */
    public boolean ensureBound(long timeoutMs) {
        if (shell != null) {
            return true;
        }
        if (!binderAlive()) {
            lastError = "Shizuku 服务未运行";
            return false;
        }
        if (!hasPermission()) {
            lastError = "尚未获得 Shizuku 授权";
            requestPermission();
            return false;
        }
        CountDownLatch latch;
        synchronized (this) {
            if (shell != null) {
                return true;
            }
            if (!binding) {
                binding = true;
                bindLatch = new CountDownLatch(1);
                final Shizuku.UserServiceArgs args = serviceArgs();
                final ServiceConnection conn = serviceConnection();
                mainHandler.post(() -> {
                    try {
                        Shizuku.bindUserService(args, conn);
                    } catch (Throwable t) {
                        lastError = "绑定 shell 服务失败: " + t;
                        Log.w(TAG, "bindUserService failed", t);
                        CountDownLatch l = bindLatch;
                        if (l != null) {
                            l.countDown();
                        }
                    }
                });
            }
            latch = bindLatch;
        }
        try {
            if (latch != null) {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            binding = false;
            bindLatch = null;
        }
        if (shell == null && lastError.isEmpty()) {
            lastError = "等待 shell 服务超时";
        }
        return shell != null;
    }

    /** Bind without blocking the caller (fire and forget). */
    public void ensureBoundAsync() {
        if (shell != null || binding) {
            return;
        }
        synchronized (this) {
            if (shell != null || binding) {
                return;
            }
            binding = true;
            bindLatch = new CountDownLatch(1);
            final Shizuku.UserServiceArgs args = serviceArgs();
            final ServiceConnection conn = serviceConnection();
            mainHandler.post(() -> {
                try {
                    Shizuku.bindUserService(args, conn);
                } catch (Throwable t) {
                    lastError = "绑定 shell 服务失败: " + t;
                    Log.w(TAG, "bindUserService failed", t);
                    CountDownLatch l = bindLatch;
                    if (l != null) {
                        l.countDown();
                    }
                }
            });
        }
        // Release the "binding" flag shortly after the latch resolves.
        if (!bindExecutor.isShutdown()) {
            bindExecutor.execute(() -> {
                CountDownLatch l;
                synchronized (ShizukuShell.this) {
                    l = bindLatch;
                }
                try {
                    if (l != null) {
                        l.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                synchronized (ShizukuShell.this) {
                    binding = false;
                    bindLatch = null;
                }
                notifyChanged();
            });
        }
    }

    public void unbind(boolean remove) {
        try {
            Shizuku.unbindUserService(serviceArgs(), serviceConnection(), remove);
        } catch (Throwable ignored) {
        }
        shell = null;
    }

    // ---- command execution ------------------------------------------------

    /**
     * Run a command through the shell user service. Blocking; call from a
     * worker thread. Returns merged stdout+stderr.
     */
    public String exec(String cmd, int timeoutSec) throws Exception {
        if (shell == null && !ensureBound(BIND_TIMEOUT_MS)) {
            throw new IllegalStateException(lastError.isEmpty() ? "shell 服务不可用" : lastError);
        }
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            IPicoShell s = shell;
            if (s == null) {
                if (!ensureBound(BIND_TIMEOUT_MS)) {
                    throw new IllegalStateException(lastError.isEmpty() ? "shell 服务不可用" : lastError);
                }
                s = shell;
            }
            try {
                return s.exec(cmd, timeoutSec);
            } catch (RemoteException | RuntimeException e) {
                last = e;
                shell = null;
                try {
                    Thread.sleep(300);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw last != null ? last : new IllegalStateException("shell 服务不可用");
    }

    public int serviceUid() {
        try {
            IPicoShell s = shell;
            return s == null ? -1 : s.uid();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Quote a string so that /system/bin/sh treats it as one literal word. */
    public static String shQuote(String s) {
        if (s == null) {
            return "''";
        }
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
