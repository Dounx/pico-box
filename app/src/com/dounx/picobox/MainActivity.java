// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.app.Activity;
import android.content.pm.PackageInstaller;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PicoBox — one-stop temporary-root / KernelSU toolbox for the PICO Space Pro
 * (B3110 / swan, Android 16, kernel 6.12.58-android16-6-maybe-dirty-4k).
 *
 * <p>The UI process itself has no privilege.  Commands are executed through a
 * Shizuku user service (uid 2000 shell), which is used to:</p>
 * <ul>
 *   <li>deploy the bundled exploit payload to /data/local/tmp/cve99491,</li>
 *   <li>fire CVE-2026-99491 once and leave a root daemon (pbd) behind,</li>
 *   <li>or fire it with --ksu to load the patched kernelsu.ko.</li>
 * </ul>
 */
public class MainActivity extends Activity implements ShizukuShell.Listener {

    private static final String TAG = "PicoBox";
    private static final String VERSION = "0.1.0";

    private static final int C_BG = 0xFF0B1014;
    private static final int C_TEXT = 0xFFE6F1F5;
    private static final int C_DIM = 0xFF8FA3B0;
    private static final int C_ACCENT = 0xFF6FF7C7;
    private static final int C_WARN = 0xFFFFC857;
    private static final int C_BAD = 0xFFFF6B6B;
    private static final int C_PANEL = 0xFF11191F;
    private static final int C_PANEL_STROKE = 0xFF24323C;
    private static final int C_LOG = 0xFFB9C9D3;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService statusWorker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean(false);

    private ShizukuShell shizuku;

    private TextView titleView;
    private TextView statusView;
    private TextView tipView;
    private TextView logView;
    private ScrollView logScroll;
    private EditText commandInput;

    private int statusSeq = 0;
    private final StringBuilder logBuffer = new StringBuilder();
    private int logEntries = 0;

    private interface Task {
        String run() throws Exception;
    }

    // ------------------------------------------------------------------ UI --

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(C_BG);
        getWindow().setNavigationBarColor(C_BG);

        buildUi();

        shizuku = new ShizukuShell(this);
        shizuku.addListener(this);
        shizuku.start();

        appendLog("PicoBox " + VERSION + " 启动。设备: " + Build.MODEL + " / " + Build.DEVICE);
        appendLog("临时 Root 仅在本 boot 有效；重启后需重新执行。");
        refreshStatus();
        handleIntentCommand(getIntent());
    }

    /**
     * Host-driven command interface (also used by tests):
     *   adb shell am start -n com.dounx.picobox/.MainActivity --es cmd root
     * Commands: deploy | root | stop | ksu | installksu | exec (needs --es arg) |
     *           reboot | clear | status
     */
    private void handleIntentCommand(Intent intent) {
        if (intent == null) {
            return;
        }
        String cmd = intent.getStringExtra("cmd");
        if (cmd == null || cmd.isEmpty()) {
            return;
        }
        final String arg = intent.getStringExtra("arg");
        appendLog("收到外部指令: " + cmd + (arg != null ? " " + arg : ""));
        ui.postDelayed(() -> {
            switch (cmd) {
                case "deploy":
                    deployPayload();
                    break;
                case "root":
                    oneTapRoot();
                    break;
                case "stop":
                    stopRoot();
                    break;
                case "ksu":
                    loadKernelSu();
                    break;
                case "installksu":
                    installKsuManager();
                    break;
                case "exec":
                    if (arg == null || arg.isEmpty()) {
                        appendLog("exec 需要 --es arg <命令>");
                    } else {
                        commandInput.setText(arg);
                        runCommand();
                    }
                    break;
                case "reboot":
                    rebootDevice();
                    break;
                case "clear":
                    clearParked();
                    break;
                case "status":
                    refreshStatus();
                    break;
                default:
                    appendLog("未知外部指令: " + cmd);
            }
        }, 2500);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntentCommand(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        if (shizuku != null) {
            shizuku.removeListener(this);
            shizuku.stop();
        }
        worker.shutdownNow();
        statusWorker.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onShellStateChanged() {
        refreshStatus();
    }

    private int dp(int v) {
        return (int) (getResources().getDisplayMetrics().density * v);
    }

    private TextView textView(String text, float sizeSp, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        tv.setTextColor(color);
        return tv;
    }

    private GradientDrawable roundRect(int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(14));
        if (stroke != 0) {
            d.setStroke(dp(1), stroke);
        }
        return d;
    }

    private Button button(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setTextColor(C_TEXT);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(64));
        b.setPadding(dp(18), dp(14), dp(18), dp(14));
        b.setBackground(roundRect(C_PANEL, C_PANEL_STROKE));
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> {
            try {
                action.run();
            } catch (Throwable t) {
                toast("操作失败: " + t.getMessage());
            }
        });
        return b;
    }

    private Button smallButton(String label, Runnable action) {
        Button b = button(label, action);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setMinHeight(dp(44));
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        return b;
    }

    private LinearLayout row(int weightSum) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.HORIZONTAL);
        ll.setGravity(Gravity.CENTER_VERTICAL);
        if (weightSum > 0) {
            ll.setWeightSum(weightSum);
        }
        return ll;
    }

    private LinearLayout.LayoutParams lp(float weight, int width, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                width, height == 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : height);
        if (weight > 0) {
            p.weight = weight;
            p.width = 0;
        }
        return p;
    }

    private void addRow(LinearLayout parent, View... views) {
        LinearLayout r = row(views.length);
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            p.setMargins(dp(4), dp(4), dp(4), dp(4));
            r.addView(views[i], p);
        }
        parent.addView(r);
    }

    private void section(LinearLayout parent, String title, String hint) {
        TextView h = textView(title, 20, C_ACCENT);
        h.setPadding(0, dp(22), 0, dp(4));
        parent.addView(h);
        if (hint != null && !hint.isEmpty()) {
            TextView t = textView(hint, 13, C_DIM);
            t.setPadding(0, 0, 0, dp(6));
            parent.addView(t);
        }
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(C_BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(26);
        root.setPadding(pad, dp(20), pad, dp(28));

        titleView = textView("PicoBox", 34, C_ACCENT);
        titleView.setTypeface(titleView.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(titleView);

        TextView subtitle = textView(
                "PICO Space Pro (B3110) · 临时 Root / KernelSU 工具箱 · v" + VERSION, 14, C_DIM);
        root.addView(subtitle);

        statusView = textView("正在读取状态…", 13, C_TEXT);
        statusView.setTypeface(android.graphics.Typeface.MONOSPACE);
        statusView.setBackground(roundRect(C_PANEL, C_PANEL_STROKE));
        statusView.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.setMargins(0, dp(16), 0, dp(6));
        statusView.setLayoutParams(statusLp);
        root.addView(statusView);

        tipView = textView("", 12, C_WARN);
        tipView.setPadding(0, 0, 0, dp(4));
        root.addView(tipView);

        // ---- Shizuku -----------------------------------------------------
        section(root, "① Shizuku 执行通道",
                "PicoBox 自身没有特权，所有命令经 Shizuku 以 shell(2000) 身份执行。"
                        + "每次设备重启后 Shizuku 服务都需要在电脑上重新启动一次（见 host/setup.sh）。");
        addRow(root,
                button("安装 Shizuku", this::installShizukuFromAsset),
                button("打开 Shizuku", this::openShizuku),
                button("授予权限", this::requestShizukuPermission));

        // ---- 临时 Root ---------------------------------------------------
        section(root, "② 临时 Root（CVE-2026-99491）",
                "一次性触发内核漏洞，并常驻一个 root daemon（pbd）。重启后失效；"
                        + "失败会写 PARKED 标记，必须重启再试；极少数情况会内核 panic 重启，不会变砖。");
        addRow(root,
                button("部署载荷", this::deployPayload),
                button("一键临时 Root", this::oneTapRoot),
                button("停止 Root", this::stopRoot));
        addRow(root,
                button("清除 PARKED 标记", this::clearParked),
                button("重启设备", this::rebootDevice));

        // ---- Root 命令 ---------------------------------------------------
        section(root, "③ Root 命令", "启动临时 Root（或加载 KernelSU）后，可在这里执行任意命令。");
        LinearLayout cmdRow = row(0);
        commandInput = new EditText(this);
        commandInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        commandInput.setTextColor(C_TEXT);
        commandInput.setHintTextColor(C_DIM);
        commandInput.setHint("输入命令，例如 id、getenforce、ls -l /data/adb");
        commandInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        commandInput.setSingleLine(true);
        commandInput.setBackground(roundRect(C_PANEL, C_PANEL_STROKE));
        commandInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        inputLp.setMargins(dp(4), dp(4), dp(4), dp(4));
        cmdRow.addView(commandInput, inputLp);
        Button runBtn = button("执行", this::runCommand);
        LinearLayout.LayoutParams runLp = new LinearLayout.LayoutParams(dp(120),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        runLp.setMargins(dp(4), dp(4), dp(4), dp(4));
        cmdRow.addView(runBtn, runLp);
        root.addView(cmdRow);

        HorizontalScrollView presets = new HorizontalScrollView(this);
        presets.setHorizontalScrollBarEnabled(false);
        LinearLayout presetRow = row(0);
        for (String cmd : new String[]{"id", "getenforce", "ls -l /dev/uhid",
                "cat /proc/cmdline", "free -m", "dmesg | tail -20"}) {
            Button b = smallButton(cmd, () -> {
                commandInput.setText(cmd);
                commandInput.setSelection(cmd.length());
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(dp(4), dp(2), dp(4), dp(2));
            presetRow.addView(b, p);
        }
        presets.addView(presetRow);
        root.addView(presets);

        // ---- KernelSU ----------------------------------------------------
        section(root, "④ KernelSU（临时 late-load）",
                "先安装 KernelSU 管理器，再让漏洞执行一次 --ksu：从管理器提取 ksud 与 "
                        + "android16-6.12 的 kernelsu.ko，用本机内核符号表 patch 后 finit_module 加载。"
                        + "与临时 Root 相同：每次开机需要重新加载一次。");
        addRow(root,
                button("安装 KernelSU 管理器", this::installKsuManager),
                button("加载 KernelSU", this::loadKernelSu));

        // ---- 其他 --------------------------------------------------------
        section(root, "⑤ 辅助", null);
        addRow(root,
                button("刷新状态", this::refreshStatus),
                button("复制日志", this::copyLog),
                button("清空日志", this::clearLog));

        // ---- 日志 --------------------------------------------------------
        section(root, "日志", null);
        logScroll = new ScrollView(this);
        logScroll.setBackground(roundRect(C_PANEL, C_PANEL_STROKE));
        logScroll.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(260));
        logLp.setMargins(0, dp(6), 0, 0);
        logScroll.setLayoutParams(logLp);
        logView = textView("", 12, C_LOG);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logScroll.addView(logView);
        root.addView(logScroll);

        TextView footer = textView(
                "仅用于你拥有或获授权测试的设备。Root/Exploit 有风险：可能 panic 重启、触发 SELinux 审计；"
                        + "临时 root 与 KernelSU 都不会持久化，重启即恢复干净状态。", 11, C_DIM);
        footer.setPadding(0, dp(18), 0, 0);
        root.addView(footer);

        scroll.addView(root);
        setContentView(scroll);
    }

    // -------------------------------------------------------------- helpers --

    private void toast(String msg) {
        ui.post(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
    }

    private void appendLog(String msg) {
        if (msg == null) {
            return;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(() -> appendLog(msg));
            return;
        }
        String stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString();
        String block = "[" + stamp + "] " + msg + (msg.endsWith("\n") ? "" : "\n");
        logBuffer.append(block);
        logEntries++;
        while (logEntries > 300) {
            int cut = logBuffer.indexOf("\n");
            if (cut < 0) {
                break;
            }
            logBuffer.delete(0, cut + 1);
            logEntries--;
        }
        if (logView != null) {
            logView.setText(logBuffer.toString());
            if (logScroll != null) {
                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            }
        }
        Log.i(TAG, msg);
    }

    private void clearLog() {
        logBuffer.setLength(0);
        logEntries = 0;
        if (logView != null) {
            logView.setText("");
        }
    }

    private void copyLog() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("PicoBox log", logBuffer.toString()));
            toast("日志已复制");
        } catch (Throwable t) {
            toast("复制失败: " + t.getMessage());
        }
    }

    private boolean ensureShell() {
        if (shizuku.isBound()) {
            return true;
        }
        StringBuilder why = new StringBuilder();
        why.append("Shizuku shell 服务未就绪。");
        if (shizuku.lastError() != null && !shizuku.lastError().isEmpty()) {
            why.append("原因: ").append(shizuku.lastError()).append("。");
        }
        if (!shizuku.shizukuInstalled()) {
            why.append("\n→ 先点「安装 Shizuku」，或在电脑上运行 host/setup.sh。");
        } else if (!shizuku.binderAlive()) {
            why.append("\n→ Shizuku 已安装但服务没在运行：在电脑上运行 host/setup.sh（每次开机一次）。");
        } else if (!shizuku.hasPermission()) {
            why.append("\n→ 已向 Shizuku 请求授权，请在 Shizuku 弹窗/管理器中允许 PicoBox。");
            shizuku.requestPermission();
        }
        appendLog("✘ " + why);
        return false;
    }

    private void runAsync(String label, Task task) {
        if (!busy.compareAndSet(false, true)) {
            toast("上一个操作仍在运行，请稍候");
            return;
        }
        if (!shizuku.shizukuInstalled()) {
            busy.set(false);
            appendLog("✘ " + shellHint());
            return;
        }
        appendLog("▶ " + label + " …");
        worker.execute(() -> {
            String result = null;
            String error = null;
            try {
                if (!shizuku.ensureBound(20000)) {
                    throw new IllegalStateException(shellHint());
                }
                result = task.run();
            } catch (Throwable t) {
                error = t.getMessage() != null ? t.getMessage() : t.toString();
                if (!(t instanceof IllegalStateException)) {
                    Log.w(TAG, label + " failed", t);
                }
            }
            final String r = result;
            final String e = error;
            ui.post(() -> {
                busy.set(false);
                if (r != null && !r.trim().isEmpty()) {
                    appendLog(r);
                }
                if (e != null) {
                    appendLog("✘ " + label + " 失败:\n" + e);
                    toast(label + " 失败: " + e.split("\n")[0]);
                } else {
                    appendLog("✔ " + label + " 完成");
                }
                refreshStatus();
            });
        });
    }

    private String shellHint() {
        StringBuilder why = new StringBuilder("Shizuku shell 服务不可用。");
        if (shizuku.lastError() != null && !shizuku.lastError().isEmpty()) {
            why.append("原因: ").append(shizuku.lastError()).append("。");
        }
        if (!shizuku.shizukuInstalled()) {
            why.append("\n→ 先点「安装 Shizuku」，或在电脑上运行 host/setup.sh。");
        } else if (!shizuku.binderAlive()) {
            why.append("\n→ Shizuku 已安装但服务没在运行：在电脑上运行 host/setup.sh（每次开机一次）。");
        } else if (!shizuku.hasPermission()) {
            why.append("\n→ PicoBox 未被 Shizuku 授权：点「授予权限」或在电脑上重新运行 host/setup.sh。");
        }
        return why.toString();
    }

    private void runPlainAsync(String label, Task task) {
        if (!busy.compareAndSet(false, true)) {
            toast("上一个操作仍在运行，请稍候");
            return;
        }
        appendLog("▶ " + label + " …");
        worker.execute(() -> {
            String result = null;
            String error = null;
            try {
                result = task.run();
            } catch (Throwable t) {
                error = t.getMessage() != null ? t.getMessage() : t.toString();
            }
            final String r = result;
            final String e = error;
            ui.post(() -> {
                busy.set(false);
                if (r != null && !r.trim().isEmpty()) {
                    appendLog(r);
                }
                if (e != null) {
                    appendLog("✘ " + label + " 失败:\n" + e);
                } else {
                    appendLog("✔ " + label + " 完成");
                }
                refreshStatus();
            });
        });
    }

    // ------------------------------------------------------------- actions --

    private void deployPayload() {
        runAsync("部署载荷到 /data/local/tmp/cve99491", () -> {
            Deploy.Result r = Deploy.deploy(this, shizuku, false);
            if (r.error != null) {
                throw new IllegalStateException(r.error);
            }
            return r.log;
        });
    }

    private void oneTapRoot() {
        runAsync("一键临时 Root", () -> {
            Deploy.Result r = Deploy.deploy(this, shizuku, false);
            if (r.error != null) {
                throw new IllegalStateException(r.error);
            }
            String out = RootController.startDaemon(this, shizuku);
            if (!RootController.isDaemonAlive(shizuku)) {
                throw new IllegalStateException("Root daemon 未启动。exploit 输出:\n" + out);
            }
            return r.log + "\n" + out;
        });
    }

    private void stopRoot() {
        runAsync("停止临时 Root daemon", () -> RootController.stopDaemon(shizuku));
    }

    private void clearParked() {
        runAsync("清除 PARKED 标记", () -> RootController.clearParked(shizuku));
    }

    private void rebootDevice() {
        runAsync("重启设备", () -> {
            String out = shizuku.exec("reboot", 10);
            return "重启指令已发送。" + out;
        });
    }

    private void runCommand() {
        final String cmd = commandInput.getText().toString().trim();
        if (cmd.isEmpty()) {
            toast("请输入命令");
            return;
        }
        runAsync("Root 命令: " + cmd, () -> RootController.execRoot(shizuku, cmd));
    }

    private void installKsuManager() {
        runAsync("安装 KernelSU 管理器", () -> {
            Deploy.Result r = Deploy.deploy(this, shizuku, false);
            if (r.error != null) {
                throw new IllegalStateException(r.error);
            }
            return KsuController.installManager(shizuku);
        });
    }

    private void loadKernelSu() {
        runAsync("加载 KernelSU（late-load）", () -> {
            Deploy.Result dr = Deploy.deploy(this, shizuku, false);
            if (dr.error != null) {
                throw new IllegalStateException(dr.error);
            }
            String install = KsuController.installManager(shizuku);
            if (!KsuController.managerInstalled(shizuku)) {
                throw new IllegalStateException("KernelSU 管理器未安装，无法提取 ksud/LKM。\n" + install);
            }
            String out = RootController.loadKernelSU(this, shizuku);
            return dr.log + "\n" + install + "\n" + out;
        });
    }

    private void requestShizukuPermission() {
        if (!shizuku.shizukuInstalled()) {
            toast("尚未安装 Shizuku");
            return;
        }
        if (!shizuku.binderAlive()) {
            appendLog("Shizuku 服务未运行。请在电脑上执行 host/setup.sh 启动服务。");
            return;
        }
        shizuku.requestPermission();
        appendLog("已请求 Shizuku 授权；请在弹出的 Shizuku 界面中允许 PicoBox。");
    }

    private void openShizuku() {
        if (!shizuku.shizukuInstalled()) {
            toast("尚未安装 Shizuku");
            return;
        }
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName(ShizukuShell.SHIZUKU_PACKAGE,
                    "moe.shizuku.manager.MainActivity"));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            toast("打开 Shizuku 失败: " + t.getMessage());
        }
    }

    private void installShizukuFromAsset() {
        if (shizuku.shizukuInstalled()) {
            appendLog("Shizuku 已安装。");
            openShizuku();
            return;
        }
        runPlainAsync("安装 Shizuku", () -> {
            File stage = Deploy.stageDir(this);
            File apk = new File(stage, "shizuku.apk");
            if (!apk.exists() || apk.length() == 0) {
                Deploy.stageAssets(this, false);
            }
            if (!apk.exists() || apk.length() == 0) {
                throw new IllegalStateException("无法从 assets 解出 shizuku.apk");
            }
            installApk(apk);
            for (int i = 0; i < 30; i++) {
                if (shizuku.shizukuInstalled()) {
                    return "[+] Shizuku 安装成功。下次开机后仍需在电脑上运行 host/setup.sh 启动服务。";
                }
                Thread.sleep(1000);
            }
            return "[?] 等待安装确认超时：请确认设备上的安装弹窗；或改用电脑端 host/setup.sh。";
        });
    }

    private boolean packageInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void installApk(File apk) throws Exception {
        PackageInstaller installer = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int sessionId = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                session.fsync(out);
            }
            PendingIntent pending = PendingIntent.getBroadcast(this, sessionId,
                    new Intent(this, InstallResultReceiver.class),
                    PendingIntent.FLAG_MUTABLE);
            session.commit(pending.getIntentSender());
        }
        appendLog("已提交安装请求（如出现系统确认弹窗，请允许）。");
    }

    // -------------------------------------------------------------- status --

    private void refreshStatus() {
        final int seq = ++statusSeq;
        final String profileRelease = RootController.profileRelease(this);
        StringBuilder sb = new StringBuilder();
        sb.append("设备  ").append(Build.MODEL).append(" / ").append(Build.DEVICE).append("\n");
        sb.append("系统  Android ").append(Build.VERSION.RELEASE)
          .append(" · ").append(Build.DISPLAY).append("\n");
        sb.append("内核  ").append(System.getProperty("os.version")).append("\n");
        sb.append("profile  ").append(profileRelease.isEmpty() ? "缺失" : profileRelease).append("\n");
        String mismatch = null;
        if (!profileRelease.isEmpty()) {
            if (profileRelease.equals(System.getProperty("os.version"))) {
                sb.append("profile 校验  ✓ 与当前内核匹配\n");
            } else {
                sb.append("profile 校验  ✗ 与当前内核不匹配（禁止执行 exploit）\n");
                mismatch = "profile 与当前内核不匹配";
            }
        }
        sb.append("Shizuku  ").append(shizukuStateText()).append("\n");
        if (!shizuku.isBound()) {
            sb.append("Root  ").append("—（需要 Shizuku）").append("\n");
            sb.append("KernelSU  ").append("—（需要 Shizuku）").append("\n");
        }
        if (mismatch != null) {
            tipView.setText("⚠ " + mismatch + "：请使用与固件匹配的 profile 重新构建后再试。");
        } else if (!shizuku.isBound()) {
            tipView.setText("提示：先安装并启动 Shizuku（电脑端 host/setup.sh），PicoBox 才能执行命令。");
        } else {
            tipView.setText("");
        }
        statusView.setText(sb.toString());

        if (!shizuku.isBound()) {
            return;
        }
        statusWorker.execute(() -> {
            String info = queryStatusInfo();
            ui.post(() -> {
                if (seq != statusSeq) {
                    return;
                }
                statusView.setText(buildStatusText(profileRelease, info));
            });
        });
    }

    private String shizukuStateText() {
        if (!shizuku.shizukuInstalled()) {
            return "未安装";
        }
        if (!shizuku.binderAlive()) {
            return "服务未运行（需 host/setup.sh）";
        }
        if (!shizuku.hasPermission()) {
            return "已运行 · 未授权（点「授予权限」）";
        }
        if (!shizuku.isBound()) {
            return "已授权 · shell 服务绑定中…";
        }
        return "已就绪 · v" + shizuku.shizukuVersion() + " · shell uid=" + shizuku.serviceUid();
    }

    private String queryStatusInfo() {
        try {
            String script =
                    "echo REL=$(getprop ro.build.version.incremental); " +
                    "echo PARKED=$(ls " + RootController.PARKED + " 2>/dev/null | wc -l); " +
                    "echo PBD=$(" + RootController.REMOTE_PBD + " ping " + RootController.REMOTE_SOCK + " 2>&1 | head -1); " +
                    "echo SU=$(/system/bin/su -c id 2>&1 | head -1); " +
                    "echo MGR=$(dumpsys package " + KsuController.MANAGER_PACKAGE + " 2>/dev/null | grep -m1 versionName=); " +
                    "echo ENF=$(getenforce)";
            return shizuku.exec(script, 25);
        } catch (Throwable t) {
            return "ERR=" + t.getMessage();
        }
    }

    private String buildStatusText(String profileRelease, String info) {
        String rel = "";
        String parked = "";
        String pbd = "";
        String su = "";
        String mgr = "";
        String enf = "";
        for (String line : info.split("\n")) {
            if (line.startsWith("REL=")) {
                rel = line.substring(4).trim();
            } else if (line.startsWith("PARKED=")) {
                parked = line.substring(7).trim();
            } else if (line.startsWith("PBD=")) {
                pbd = line.substring(4).trim();
            } else if (line.startsWith("SU=")) {
                su = line.substring(3).trim();
            } else if (line.startsWith("MGR=")) {
                mgr = line.substring(4).trim();
            } else if (line.startsWith("ENF=")) {
                enf = line.substring(4).trim();
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("设备  ").append(Build.MODEL).append(" / ").append(Build.DEVICE).append("\n");
        sb.append("系统  Android ").append(Build.VERSION.RELEASE)
          .append(" · ").append(rel.isEmpty() ? Build.DISPLAY : rel).append("\n");
        String kernel = System.getProperty("os.version");
        sb.append("内核  ").append(kernel).append("\n");
        boolean profileOk = profileRelease.equals(kernel);
        sb.append("profile  ").append(profileOk ? "✓ 匹配" : "✗ 不匹配 (" + profileRelease + ")").append("\n");
        sb.append("Shizuku  ").append(shizukuStateText()).append("\n");
        boolean pbdAlive = pbd.contains("PONG");
        sb.append("临时 Root  ").append(pbdAlive ? "✓ 已启用 (" + pbd.replace("PONG ", "") + ")" : "未启用").append("\n");
        boolean suOk = su.contains("u:r:ksu:s0");
        sb.append("KernelSU  ")
          .append(suOk ? "✓ 模块已加载 (su → u:r:ksu:s0)" : "未加载").append("\n");
        if (!mgr.isEmpty()) {
            sb.append("KSU 管理器  ").append(mgr.replace("versionName=", "")).append("\n");
        }
        if (!enf.isEmpty()) {
            sb.append("SELinux  ").append(enf).append("\n");
        }
        if (!parked.isEmpty()) {
            if (parked.equals("0")) {
                sb.append("PARKED  无\n");
            } else if (pbdAlive || suOk) {
                sb.append("PARKED  有（本 boot 已触发过 exploit，属正常）\n");
            } else {
                sb.append("PARKED  有（本 boot 的尝试已用掉，需重启后才能再试）\n");
            }
        }
        return sb.toString().trim();
    }
}
