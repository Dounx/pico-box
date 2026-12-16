// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.dounx.picobox.adb.AdbKeyPair;
import com.dounx.picobox.adb.AdbMdnsDiscovery;
import com.dounx.picobox.adb.AdbPairingClient;
import com.dounx.picobox.adb.AdbTlsClient;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal Warm Porcelain sheet for in-headset Wireless Debugging pairing and
 * one-tap Shizuku startup — zero computer, zero notification inline-reply.
 */
public final class WirelessAdbSheet {

    public static final String START_SHIZUKU_SHELL_CMD =
            "p=$(pm path moe.shizuku.privileged.api | head -n1); "
                    + "p=${p#package:}; "
                    + "\"${p%/*}/lib/arm64/libshizuku.so\" </dev/null 2>&1; "
                    + "sleep 1.5";

    public interface Callbacks {
        boolean isShizukuAlive();
        void onShizukuStarted();
        void onCopyDesktopCommand();
        void onToast(String message);
    }

    private final Context ctx;
    private final FrameLayout host;
    private final Callbacks callbacks;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private FrameLayout activeOverlay;
    private LinearLayout bodyHost;
    private AdbMdnsDiscovery discovery;

    private boolean pairingMode;
    private volatile int discoveredPairingPort = 0;
    private volatile int discoveredConnectPort = 0;
    private boolean userEditedPairPort = false;
    private boolean userEditedConnectPort = false;

    private String statusMessage = null;
    private boolean statusIsError = false;

    private EditText codeInput;
    private EditText pairPortInput;
    private EditText connectPortInput;
    private TextView eyebrowView;
    private TextView feedbackView;
    private TextView primaryBtn;

    public WirelessAdbSheet(Context ctx, FrameLayout host, Callbacks callbacks) {
        this.ctx = ctx;
        this.host = host;
        this.callbacks = callbacks;
    }

    public boolean isShowing() {
        return activeOverlay != null;
    }

    public void show() {
        dismiss();

        pairingMode = !AdbKeyPair.isMarkedPaired(ctx);
        userEditedPairPort = false;
        userEditedConnectPort = false;
        statusMessage = null;
        statusIsError = false;
        discoveredPairingPort = 0;
        discoveredConnectPort = 0;

        FrameLayout overlay = new FrameLayout(ctx);
        overlay.setBackgroundColor(PorcelainTheme.OVERLAY_SCRIM);
        overlay.setClickable(true);
        overlay.setDefaultFocusHighlightEnabled(false);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(24), dp(22), dp(24), dp(22));
        card.setBackground(PorcelainTheme.sheetSurface(ctx));
        card.setElevation(dpF(18));
        card.setClickable(true);
        card.setDefaultFocusHighlightEnabled(false);

        // Top row: live mDNS status eyebrow + circular × close button
        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        eyebrowView = new TextView(ctx);
        eyebrowView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        eyebrowView.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        elp.rightMargin = dp(12);
        topRow.addView(eyebrowView, elp);

        CloseCircleView closeBtn = new CloseCircleView(ctx);
        closeBtn.setContentDescription("关闭");
        closeBtn.setClickable(true);
        SpatialTouch.bind(closeBtn, 1.07f, 0.93f);
        closeBtn.setOnClickListener(v -> dismiss());
        topRow.addView(closeBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        card.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bodyHost = new LinearLayout(ctx);
        bodyHost.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(10);
        card.addView(bodyHost, blp);

        int hostW = host.getWidth() > 0
                ? host.getWidth()
                : ctx.getResources().getDisplayMetrics().widthPixels;
        int cardW = Math.min(dp(372), Math.max(dp(280), hostW - dp(32)));

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        int m = dp(16);
        clp.setMargins(m, m, m, m);
        overlay.addView(card, clp);

        renderBody();
        SpatialTouch.suppressDefaultHighlight(overlay);

        overlay.setAlpha(0f);
        card.setAlpha(0f);
        card.setTranslationY(dpF(20));
        card.setScaleX(0.97f);
        card.setScaleY(0.97f);

        host.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        activeOverlay = overlay;

        overlay.animate().alpha(1f).setDuration(190).start();
        card.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(250)
                .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                .start();

        discovery = new AdbMdnsDiscovery(ctx, (pairPort, connectPort) -> {
            discoveredPairingPort = pairPort;
            discoveredConnectPort = connectPort;
            onMdnsPortsUpdated();
        });
        discovery.start();
    }

    public void destroy() {
        dismiss();
        worker.shutdownNow();
    }

    public void dismiss() {
        if (discovery != null) {
            discovery.stop();
            discovery = null;
        }
        if (activeOverlay == null) {
            return;
        }
        hideKeyboard();
        final FrameLayout overlay = activeOverlay;
        activeOverlay = null;
        View card = overlay.getChildCount() > 0 ? overlay.getChildAt(0) : null;
        if (card != null) {
            card.animate()
                    .translationY(dpF(14))
                    .alpha(0f)
                    .setDuration(150)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .start();
        }
        overlay.animate()
                .alpha(0f)
                .setDuration(160)
                .withEndAction(() -> host.removeView(overlay))
                .start();
    }

    private void onMdnsPortsUpdated() {
        if (activeOverlay == null) {
            return;
        }
        updateEyebrow();
        if (pairingMode && pairPortInput != null && !userEditedPairPort && discoveredPairingPort > 0) {
            String cur = pairPortInput.getText().toString().trim();
            String next = String.valueOf(discoveredPairingPort);
            if (!next.equals(cur)) {
                pairPortInput.setText(next);
            }
        }
        if (!pairingMode && connectPortInput != null && !userEditedConnectPort && discoveredConnectPort > 0) {
            String cur = connectPortInput.getText().toString().trim();
            String next = String.valueOf(discoveredConnectPort);
            if (!next.equals(cur)) {
                connectPortInput.setText(next);
            }
        }
    }

    private void updateEyebrow() {
        if (eyebrowView == null) {
            return;
        }
        if (pairingMode) {
            if (discoveredPairingPort > 0) {
                eyebrowView.setText("✓ 已发现配对端口 " + discoveredPairingPort);
                eyebrowView.setTextColor(PorcelainTheme.JADE);
            } else if (discoveredConnectPort > 0) {
                eyebrowView.setText("● 无线调试已开启 · 请打开配对码");
                eyebrowView.setTextColor(PorcelainTheme.JADE_DARK);
            } else {
                eyebrowView.setText("● 请开启「无线调试」");
                eyebrowView.setTextColor(PorcelainTheme.INK_MUTED);
            }
        } else {
            if (discoveredConnectPort > 0) {
                eyebrowView.setText("✓ 已发现无线调试 · 端口 " + discoveredConnectPort);
                eyebrowView.setTextColor(PorcelainTheme.JADE);
            } else {
                eyebrowView.setText("● 请在开发者选项开启「无线调试」");
                eyebrowView.setTextColor(PorcelainTheme.INK_MUTED);
            }
        }
    }

    private void renderBody() {
        if (bodyHost == null) {
            return;
        }
        bodyHost.removeAllViews();
        codeInput = null;
        pairPortInput = null;
        connectPortInput = null;
        updateEyebrow();

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(pairingMode ? "无线配对并启动" : "无线启动 Shizuku");
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
        tvTitle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tvTitle.setTextColor(PorcelainTheme.INK_PRIMARY);
        bodyHost.addView(tvTitle);

        TextView tvSub = new TextView(ctx);
        tvSub.setText(pairingMode
                ? "在「无线调试 → 配对码」查看 6 位配对码"
                : "本机已配对，开启「无线调试」后即可一键启动");
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        tvSub.setTextColor(PorcelainTheme.INK_SECONDARY);
        tvSub.setLineSpacing(dpF(2.5f), 1f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(5);
        bodyHost.addView(tvSub, slp);

        // Quick jump to Android Developer Options (opens side-by-side in PICO OS 6)
        TextView openDevBtn = makePill("打开开发者选项", PorcelainTheme.SURFACE_STONE,
                PorcelainTheme.INK_PRIMARY, 46, this::openDeveloperOptions);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(14);
        bodyHost.addView(openDevBtn, dlp);

        if (pairingMode) {
            // Side-by-side 6-digit pairing code + auto-discovered port inputs
            LinearLayout inputRow = new LinearLayout(ctx);
            inputRow.setOrientation(LinearLayout.HORIZONTAL);
            inputRow.setGravity(Gravity.CENTER_VERTICAL);

            codeInput = makeNumericInput("6 位配对码", 6);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, dp(48), 1.3f);
            clp.rightMargin = dp(10);
            inputRow.addView(codeInput, clp);

            pairPortInput = makeNumericInput("配对端口", 5);
            if (discoveredPairingPort > 0) {
                pairPortInput.setText(String.valueOf(discoveredPairingPort));
            }
            pairPortInput.addTextChangedListener(new SimpleAfterWatcher(() -> {
                if (pairPortInput.hasFocus()) {
                    userEditedPairPort = true;
                }
            }));
            inputRow.addView(pairPortInput, new LinearLayout.LayoutParams(0, dp(48), 1f));

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(12);
            bodyHost.addView(inputRow, rlp);
        } else {
            // Quick-start mode: auto-discovered connect port (editable fallback if mDNS is silent)
            connectPortInput = makeNumericInput("无线调试端口（自动检测）", 5);
            if (discoveredConnectPort > 0) {
                connectPortInput.setText(String.valueOf(discoveredConnectPort));
            }
            connectPortInput.addTextChangedListener(new SimpleAfterWatcher(() -> {
                if (connectPortInput.hasFocus()) {
                    userEditedConnectPort = true;
                }
            }));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
            ilp.topMargin = dp(12);
            bodyHost.addView(connectPortInput, ilp);
        }

        // Inline live feedback line (progress or error)
        feedbackView = new TextView(ctx);
        feedbackView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        feedbackView.setLineSpacing(dpF(2), 1f);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(10);
        bodyHost.addView(feedbackView, flp);
        updateFeedbackView();

        // Primary action button
        primaryBtn = makePill(
                pairingMode ? "配对并启动 Shizuku" : "一键启动 Shizuku",
                PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK, 50,
                pairingMode ? this::startPairAndLaunch : this::startDirectLaunch);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(14);
        bodyHost.addView(primaryBtn, plp);

        // Subtle footer links (44dp height for gaze+pinch)
        LinearLayout links = new LinearLayout(ctx);
        links.setOrientation(LinearLayout.HORIZONTAL);
        links.setGravity(Gravity.CENTER);

        TextView switchModeLink = makeTextLink(pairingMode ? "已配对过？直接启动" : "重新配对", () -> {
            if (running.get()) {
                return;
            }
            pairingMode = !pairingMode;
            statusMessage = null;
            statusIsError = false;
            renderBody();
            SpatialTouch.revealPane(bodyHost);
        });
        links.addView(switchModeLink);

        TextView dot = new TextView(ctx);
        dot.setText("·");
        dot.setTextColor(PorcelainTheme.INK_FAINT);
        dot.setPadding(dp(8), 0, dp(8), 0);
        links.addView(dot);

        TextView desktopLink = makeTextLink("复制电脑 adb 命令", () -> {
            if (callbacks != null) {
                callbacks.onCopyDesktopCommand();
            }
        });
        links.addView(desktopLink);

        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(10);
        bodyHost.addView(links, llp);

        SpatialTouch.suppressDefaultHighlight(bodyHost);
    }

    private void startPairAndLaunch() {
        if (running.get()) {
            return;
        }
        String code = codeInput != null ? codeInput.getText().toString().trim() : "";
        String portStr = pairPortInput != null ? pairPortInput.getText().toString().trim() : "";
        if (code.length() != 6) {
            setStatus("请输入完整的 6 位配对码", true);
            return;
        }
        int pairPort = parsePort(portStr);
        if (pairPort <= 0) {
            pairPort = discoveredPairingPort;
        }
        if (pairPort <= 0) {
            setStatus("请等待自动发现端口，或手动输入配对端口", true);
            return;
        }

        hideKeyboard();
        final int finalPairPort = pairPort;
        running.set(true);
        setBusyUi(true, "正在配对…");

        worker.execute(() -> {
            try {
                AdbKeyPair keyPair = AdbKeyPair.loadOrCreate(ctx);
                AdbPairingClient.pair("127.0.0.1", finalPairPort, code, keyPair);
                AdbKeyPair.setPairedFlag(ctx, true);

                postStatus("配对成功，正在连接无线调试…", false);
                int connectPort = waitForConnectPort(7000L);
                if (connectPort <= 0) {
                    mainHandler.post(() -> {
                        running.set(false);
                        pairingMode = false;
                        statusMessage = "配对成功！请填入无线调试主页面上的端口后点击启动";
                        statusIsError = false;
                        renderBody();
                    });
                    return;
                }

                launchShizukuOverTls(connectPort, keyPair);
            } catch (Exception e) {
                final String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                mainHandler.post(() -> {
                    running.set(false);
                    setBusyUi(false, null);
                    setStatus(msg, true);
                });
            }
        });
    }

    private void startDirectLaunch() {
        if (running.get()) {
            return;
        }
        String portStr = connectPortInput != null ? connectPortInput.getText().toString().trim() : "";
        int manualPort = parsePort(portStr);
        int targetPort = manualPort > 0 ? manualPort : discoveredConnectPort;

        hideKeyboard();
        running.set(true);
        setBusyUi(true, targetPort > 0 ? "正在连接无线调试…" : "正在查找无线调试端口…");

        worker.execute(() -> {
            try {
                int port = targetPort > 0 ? targetPort : waitForConnectPort(4500L);
                if (port <= 0) {
                    throw new IllegalStateException("未检测到无线调试，请先打开开关或手动输入端口");
                }
                AdbKeyPair keyPair = AdbKeyPair.loadOrCreate(ctx);
                launchShizukuOverTls(port, keyPair);
            } catch (AdbTlsClient.NotPairedException e) {
                AdbKeyPair.setPairedFlag(ctx, false);
                mainHandler.post(() -> {
                    running.set(false);
                    pairingMode = true;
                    statusMessage = "尚未配对或配对已失效，请输入 6 位配对码重新配对";
                    statusIsError = true;
                    renderBody();
                });
            } catch (Exception e) {
                final String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                mainHandler.post(() -> {
                    running.set(false);
                    setBusyUi(false, null);
                    setStatus(msg, true);
                });
            }
        });
    }

    private void launchShizukuOverTls(int connectPort, AdbKeyPair keyPair) throws Exception {
        postStatus("正在启动 Shizuku 服务…", false);
        String out = AdbTlsClient.runShell("127.0.0.1", connectPort, keyPair, START_SHIZUKU_SHELL_CMD);
        if (out != null && out.contains("not found") && !out.contains("shizuku_starter exit with 0")) {
            throw new IllegalStateException("未找到 Shizuku，请先完成第 1 步安装");
        }

        postStatus("等待 Shizuku 服务就绪…", false);
        long deadline = System.currentTimeMillis() + 6000L;
        boolean alive = false;
        while (System.currentTimeMillis() < deadline) {
            if (callbacks != null && callbacks.isShizukuAlive()) {
                alive = true;
                break;
            }
            try {
                Thread.sleep(250L);
            } catch (InterruptedException ignored) {
                break;
            }
        }

        final boolean started = alive;
        mainHandler.post(() -> {
            running.set(false);
            if (started) {
                if (callbacks != null) {
                    callbacks.onShizukuStarted();
                    callbacks.onToast("Shizuku 已启动");
                }
                dismiss();
            } else {
                setBusyUi(false, null);
                setStatus("已发送启动命令，若服务仍未就绪请重试一次", true);
            }
        });
    }

    private int waitForConnectPort(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            int p = discoveredConnectPort;
            if (p > 0) {
                return p;
            }
            try {
                Thread.sleep(200L);
            } catch (InterruptedException ignored) {
                break;
            }
        }
        return discoveredConnectPort;
    }

    private void openDeveloperOptions() {
        boolean devEnabled = Settings.Global.getInt(
                ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0;
        if (devEnabled) {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            Intent info = new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS);
            info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(info);
            if (callbacks != null) {
                callbacks.onToast("请先连续点击「版本号」开启开发者选项");
            }
        } catch (Exception e) {
            try {
                Intent settings = new Intent(Settings.ACTION_SETTINGS);
                settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(settings);
            } catch (Exception ignored) {
            }
        }
    }

    private void postStatus(String msg, boolean isError) {
        mainHandler.post(() -> setStatus(msg, isError));
    }

    private void setStatus(String msg, boolean isError) {
        statusMessage = msg;
        statusIsError = isError;
        updateFeedbackView();
    }

    private void setBusyUi(boolean isBusy, String msg) {
        if (msg != null) {
            setStatus(msg, false);
        }
        if (primaryBtn != null) {
            SpatialTouch.setEnabled(primaryBtn, !isBusy);
            primaryBtn.setAlpha(isBusy ? 0.55f : 1f);
            primaryBtn.setText(isBusy
                    ? "处理中…"
                    : (pairingMode ? "配对并启动 Shizuku" : "一键启动 Shizuku"));
        }
    }

    private void updateFeedbackView() {
        if (feedbackView == null) {
            return;
        }
        if (statusMessage == null || statusMessage.isEmpty()) {
            feedbackView.setVisibility(View.GONE);
        } else {
            feedbackView.setVisibility(View.VISIBLE);
            feedbackView.setText(statusMessage);
            feedbackView.setTextColor(statusIsError ? PorcelainTheme.CARMINE : PorcelainTheme.JADE_DARK);
        }
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && activeOverlay != null) {
                imm.hideSoftInputFromWindow(activeOverlay.getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    private static int parsePort(String s) {
        if (s == null || s.isEmpty()) {
            return 0;
        }
        try {
            int p = Integer.parseInt(s);
            return (p > 0 && p <= 65535) ? p : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private EditText makeNumericInput(String hint, int maxLen) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(PorcelainTheme.INK_FAINT);
        et.setTextColor(PorcelainTheme.INK_PRIMARY);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        et.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        et.setGravity(Gravity.CENTER);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLen)});
        et.setBackground(PorcelainTheme.roundedRect(
                ctx, PorcelainTheme.SURFACE_WELL, PorcelainTheme.BORDER_MEDIUM, 14f));
        et.setPadding(dp(12), dp(8), dp(12), dp(8));
        return et;
    }

    private TextView makePill(String text, int bg, int fg, int minHeightDp, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setTextColor(fg);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(minHeightDp));
        tv.setBackground(PorcelainTheme.pill(ctx, bg, 0));
        tv.setPadding(dp(18), dp(10), dp(18), dp(10));
        tv.setClickable(true);
        SpatialTouch.bind(tv);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private TextView makeTextLink(String text, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tv.setTextColor(PorcelainTheme.INK_SECONDARY);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(44));
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        tv.setClickable(true);
        SpatialTouch.bind(tv, 1.04f, 0.95f);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private int dp(float v) {
        return PorcelainTheme.dp(ctx, v);
    }

    private float dpF(float v) {
        return PorcelainTheme.dpF(ctx, v);
    }

    private static final class SimpleAfterWatcher implements TextWatcher {
        private final Runnable after;

        SimpleAfterWatcher(Runnable after) {
            this.after = after;
        }

        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
        }

        @Override
        public void afterTextChanged(Editable s) {
            after.run();
        }
    }

    private static final class CloseCircleView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        CloseCircleView(Context context) {
            super(context);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(PorcelainTheme.dpF(context, 2.2f));
            paint.setColor(PorcelainTheme.INK_SECONDARY);
            setBackground(PorcelainTheme.pill(context, PorcelainTheme.SURFACE_WELL, 0));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float c = Math.min(getWidth(), getHeight()) * 0.13f;
            path.reset();
            path.moveTo(cx - c, cy - c);
            path.lineTo(cx + c, cy + c);
            path.moveTo(cx + c, cy - c);
            path.lineTo(cx - c, cy + c);
            canvas.drawPath(path, paint);
        }
    }
}
