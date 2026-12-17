// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.content.pm.PackageInstaller;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.dounx.picobox.InstallResultReceiver;
import com.dounx.picobox.ShizukuShell;
import com.dounx.picobox.UpdateController;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Warm Porcelain modal sheet for PicoBox dual-channel OTA updates
 * (Stable / 稳定版 and Latest / 最新版).
 */
public final class UpdateSheet {

    public interface Callbacks {
        ShizukuShell getShizukuShell();
        void onCheckCompleted(UpdateController.CheckResult result);
        void onLog(String message, int level);
        void onToast(String message);
    }

    private enum Phase {
        IDLE,
        CHECKING,
        READY,
        DOWNLOADING,
        INSTALLING,
        ERROR
    }

    private final Context ctx;
    private final FrameLayout host;
    private final Callbacks callbacks;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancelDownload = new AtomicBoolean(false);

    private FrameLayout activeOverlay;
    private TextView currentVersionView;
    private TextView stableTab;
    private TextView latestTab;
    private TextView channelHintView;
    private TextView autoCheckPill;

    private TextView statusTitleView;
    private TextView statusMetaView;
    private ScrollView notesScroll;
    private TextView notesView;
    private LinearLayout progressWrap;
    private ProgressTrackView progressTrack;
    private TextView progressTextView;
    private LinearLayout feedbackBox;
    private TextView feedbackTextView;
    private TextView permissionBtn;

    private TextView secondaryBtn;
    private TextView primaryBtn;

    private String selectedChannel;
    private Phase phase = Phase.IDLE;
    private UpdateController.CheckResult currentResult;
    private String errorMessage = "";
    private boolean needsUnknownSourcePerm = false;
    private int pendingInstallSessionId = -1;
    private int checkSeq = 0;

    private final InstallResultReceiver.Listener installListener;

    public UpdateSheet(Context ctx, FrameLayout host, Callbacks callbacks) {
        this.ctx = ctx;
        this.host = host;
        this.callbacks = callbacks;
        this.selectedChannel = UpdateController.getSelectedChannel(ctx);
        this.installListener = (sessionId, status, rawMessage, friendlyMessage) -> mainHandler.post(() -> {
            if (pendingInstallSessionId < 0 || sessionId != pendingInstallSessionId) {
                return;
            }
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                if (progressTextView != null) {
                    progressTextView.setText(friendlyMessage);
                }
                return;
            }
            pendingInstallSessionId = -1;
            if (status == PackageInstaller.STATUS_SUCCESS) {
                this.callbacks.onLog("✔ 应用更新安装成功", 1);
                this.callbacks.onToast("更新安装完成");
                phase = Phase.READY;
                renderState();
            } else {
                phase = Phase.ERROR;
                errorMessage = friendlyMessage;
                needsUnknownSourcePerm = false;
                this.callbacks.onLog("✘ 更新安装失败: " + friendlyMessage, -1);
                renderState();
            }
        });
        InstallResultReceiver.addListener(installListener);
    }

    public boolean isShowing() {
        return activeOverlay != null;
    }

    public void show(UpdateController.CheckResult cachedResult) {
        dismiss();

        selectedChannel = UpdateController.getSelectedChannel(ctx);
        errorMessage = "";
        needsUnknownSourcePerm = false;
        pendingInstallSessionId = -1;

        boolean canUseCached = cachedResult != null
                && selectedChannel.equals(cachedResult.requestedChannel);
        if (canUseCached) {
            currentResult = cachedResult;
            phase = Phase.READY;
        } else {
            currentResult = null;
            phase = Phase.IDLE;
        }

        buildOverlay();
        renderChannelUi();
        renderAutoCheckUi();
        renderState();

        if (!canUseCached) {
            checkNow();
        }
    }

    public void dismiss() {
        if (phase == Phase.DOWNLOADING) {
            cancelDownload.set(true);
        }
        if (activeOverlay == null) {
            return;
        }
        final FrameLayout overlay = activeOverlay;
        activeOverlay = null;
        View card = overlay.getChildCount() > 0 ? overlay.getChildAt(0) : null;
        if (card != null) {
            card.animate()
                    .translationY(dpF(18))
                    .alpha(0f)
                    .setDuration(170)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .start();
        }
        overlay.animate()
                .alpha(0f)
                .setDuration(180)
                .withEndAction(() -> host.removeView(overlay))
                .start();
    }

    public void destroy() {
        cancelDownload.set(true);
        InstallResultReceiver.removeListener(installListener);
        dismiss();
        worker.shutdownNow();
    }

    // -------------------------------------------------------------- build UI

    private void buildOverlay() {
        FrameLayout overlay = new FrameLayout(ctx);
        overlay.setBackgroundColor(PorcelainTheme.OVERLAY_SCRIM);
        overlay.setClickable(true);
        overlay.setDefaultFocusHighlightEnabled(false);
        overlay.setOnClickListener(v -> {
            if (phase != Phase.DOWNLOADING && phase != Phase.INSTALLING) {
                dismiss();
            }
        });

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(22), dp(20), dp(22), dp(20));
        card.setBackground(PorcelainTheme.sheetSurface(ctx));
        card.setElevation(dpF(18));
        card.setClickable(true);
        card.setDefaultFocusHighlightEnabled(false);

        // Header row: title + version + close button
        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(ctx);
        title.setText("应用更新");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        title.setTextColor(PorcelainTheme.INK_PRIMARY);
        titleCol.addView(title);

        currentVersionView = new TextView(ctx);
        currentVersionView.setText("当前：" + UpdateController.currentVersionDisplay(ctx));
        currentVersionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        currentVersionView.setTypeface(Typeface.MONOSPACE);
        currentVersionView.setTextColor(PorcelainTheme.INK_MUTED);
        LinearLayout.LayoutParams cvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cvLp.topMargin = dp(2);
        titleCol.addView(currentVersionView, cvLp);

        topRow.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        CloseCircleView closeBtn = new CloseCircleView(ctx);
        closeBtn.setContentDescription("关闭");
        closeBtn.setClickable(true);
        SpatialTouch.bind(closeBtn, 1.07f, 0.93f);
        closeBtn.setOnClickListener(v -> dismiss());
        topRow.addView(closeBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        card.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Scrollable middle container for small / landscape spatial windows
        ScrollView bodyScroll = new ScrollView(ctx);
        bodyScroll.setVerticalScrollBarEnabled(false);
        bodyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        bodyScroll.setDefaultFocusHighlightEnabled(false);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        // Channel label
        TextView chLabel = new TextView(ctx);
        chLabel.setText("更新通道");
        chLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        chLabel.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        chLabel.setTextColor(PorcelainTheme.INK_SECONDARY);
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clLp.topMargin = dp(14);
        clLp.bottomMargin = dp(6);
        body.addView(chLabel, clLp);

        // 2-segment porcelain channel switch: Stable vs Latest
        LinearLayout channelBar = new LinearLayout(ctx);
        channelBar.setOrientation(LinearLayout.HORIZONTAL);
        channelBar.setBackground(PorcelainTheme.pill(ctx, PorcelainTheme.SURFACE_WELL, 0));
        int wellPad = dp(4);
        channelBar.setPadding(wellPad, wellPad, wellPad, wellPad);

        stableTab = makeSegmentTab("稳定版", () -> onSelectChannel(UpdateController.CHANNEL_STABLE));
        latestTab = makeSegmentTab("最新版", () -> onSelectChannel(UpdateController.CHANNEL_LATEST));
        channelBar.addView(stableTab, new LinearLayout.LayoutParams(0, dp(42), 1f));
        channelBar.addView(latestTab, new LinearLayout.LayoutParams(0, dp(42), 1f));
        body.addView(channelBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        channelHintView = new TextView(ctx);
        channelHintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        channelHintView.setTextColor(PorcelainTheme.INK_MUTED);
        channelHintView.setLineSpacing(dpF(2.5f), 1f);
        channelHintView.setClickable(false);
        channelHintView.setFocusable(false);
        channelHintView.setDefaultFocusHighlightEnabled(false);
        channelHintView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams chHintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chHintLp.topMargin = dp(6);
        body.addView(channelHintView, chHintLp);

        // Auto-check toggle row
        LinearLayout autoRow = new LinearLayout(ctx);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setMinimumHeight(dp(46));
        autoRow.setPadding(dp(14), dp(8), dp(12), dp(8));
        autoRow.setBackground(PorcelainTheme.roundedRect(
                ctx, PorcelainTheme.SURFACE_WHITE, PorcelainTheme.BORDER_SUBTLE, 14f));
        autoRow.setClickable(true);
        SpatialTouch.bind(autoRow, 1.015f, 0.98f);
        autoRow.setOnClickListener(v -> {
            boolean next = !UpdateController.isAutoCheckEnabled(ctx);
            UpdateController.setAutoCheckEnabled(ctx, next);
            renderAutoCheckUi();
            callbacks.onToast(next ? "已开启启动自动检查更新" : "已关闭启动自动检查更新");
        });

        TextView autoLabel = new TextView(ctx);
        autoLabel.setText("启动时自动检查更新");
        autoLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        autoLabel.setTextColor(PorcelainTheme.INK_PRIMARY);
        autoRow.addView(autoLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        autoCheckPill = new TextView(ctx);
        autoCheckPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        autoCheckPill.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        autoCheckPill.setPadding(dp(12), dp(5), dp(12), dp(5));
        autoRow.addView(autoCheckPill);

        LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        autoLp.topMargin = dp(10);
        body.addView(autoRow, autoLp);

        // Release / Status card
        LinearLayout statusCard = new LinearLayout(ctx);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        statusCard.setBackground(PorcelainTheme.roundedRect(
                ctx, PorcelainTheme.SURFACE_WHITE, PorcelainTheme.BORDER_SUBTLE, 16f));

        statusTitleView = new TextView(ctx);
        statusTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f);
        statusTitleView.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        statusTitleView.setTextColor(PorcelainTheme.INK_PRIMARY);
        statusCard.addView(statusTitleView);

        statusMetaView = new TextView(ctx);
        statusMetaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        statusMetaView.setTypeface(Typeface.MONOSPACE);
        statusMetaView.setTextColor(PorcelainTheme.INK_MUTED);
        statusMetaView.setLineSpacing(dpF(2.5f), 1f);
        LinearLayout.LayoutParams smLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        smLp.topMargin = dp(4);
        statusCard.addView(statusMetaView, smLp);

        notesScroll = new ScrollView(ctx);
        notesScroll.setVisibility(View.GONE);
        notesScroll.setBackground(PorcelainTheme.roundedRect(
                ctx, PorcelainTheme.SURFACE_PURE, PorcelainTheme.BORDER_SUBTLE, 12f));
        notesScroll.setPadding(dp(12), dp(10), dp(12), dp(10));
        notesScroll.setDefaultFocusHighlightEnabled(false);

        notesView = new TextView(ctx);
        notesView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        notesView.setTextColor(PorcelainTheme.INK_SECONDARY);
        notesView.setLineSpacing(dpF(3f), 1f);
        notesScroll.addView(notesView);

        LinearLayout.LayoutParams nsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(112));
        nsLp.topMargin = dp(10);
        statusCard.addView(notesScroll, nsLp);

        // Progress bar section
        progressWrap = new LinearLayout(ctx);
        progressWrap.setOrientation(LinearLayout.VERTICAL);
        progressWrap.setVisibility(View.GONE);

        progressTrack = new ProgressTrackView(ctx);
        progressWrap.addView(progressTrack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));

        progressTextView = new TextView(ctx);
        progressTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        progressTextView.setTypeface(Typeface.MONOSPACE);
        progressTextView.setTextColor(PorcelainTheme.JADE_DARK);
        LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ptLp.topMargin = dp(6);
        progressWrap.addView(progressTextView, ptLp);

        LinearLayout.LayoutParams pwLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pwLp.topMargin = dp(12);
        statusCard.addView(progressWrap, pwLp);

        // Feedback / error / permission box
        feedbackBox = new LinearLayout(ctx);
        feedbackBox.setOrientation(LinearLayout.VERTICAL);
        feedbackBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        feedbackBox.setBackground(PorcelainTheme.roundedRect(
                ctx, PorcelainTheme.AMBER_TINT_BOT, 0x33D97706, 12f));
        feedbackBox.setVisibility(View.GONE);

        feedbackTextView = new TextView(ctx);
        feedbackTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        feedbackTextView.setTextColor(PorcelainTheme.AMBER_DARK);
        feedbackTextView.setLineSpacing(dpF(3f), 1f);
        feedbackBox.addView(feedbackTextView);

        permissionBtn = new TextView(ctx);
        permissionBtn.setText("前往开启「安装未知应用」权限");
        permissionBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        permissionBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        permissionBtn.setTextColor(PorcelainTheme.INK_ON_DARK);
        permissionBtn.setGravity(Gravity.CENTER);
        permissionBtn.setMinHeight(dp(42));
        permissionBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        permissionBtn.setBackground(PorcelainTheme.pill(ctx, PorcelainTheme.AMBER_DARK, 0));
        permissionBtn.setClickable(true);
        permissionBtn.setVisibility(View.GONE);
        SpatialTouch.bind(permissionBtn);
        permissionBtn.setOnClickListener(v -> {
            try {
                ctx.startActivity(UpdateController.unknownSourceSettingsIntent(ctx));
            } catch (Throwable t) {
                callbacks.onToast("无法打开权限设置：" + t.getMessage());
            }
        });
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = dp(8);
        feedbackBox.addView(permissionBtn, pbLp);

        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fbLp.topMargin = dp(10);
        statusCard.addView(feedbackBox, fbLp);

        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.topMargin = dp(12);
        body.addView(statusCard, scLp);

        bodyScroll.addView(body);
        LinearLayout.LayoutParams bsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        card.addView(bodyScroll, bsLp);

        // Bottom actions row
        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(16);

        secondaryBtn = makePillButton("重新检查", PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY);
        secondaryBtn.setOnClickListener(v -> onSecondaryClicked());
        btnRow.addView(secondaryBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        primaryBtn = makePillButton("立即更新", PorcelainTheme.JADE, PorcelainTheme.SURFACE_WHITE);
        primaryBtn.setOnClickListener(v -> onPrimaryClicked());
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.leftMargin = dp(10);
        btnRow.addView(primaryBtn, pLp);

        card.addView(btnRow, brLp);

        int hostW = host.getWidth() > 0
                ? host.getWidth()
                : ctx.getResources().getDisplayMetrics().widthPixels;
        int hostH = host.getHeight() > 0
                ? host.getHeight()
                : ctx.getResources().getDisplayMetrics().heightPixels;
        int cardW = Math.min(dp(396), Math.max(dp(290), hostW - dp(32)));
        int maxH = Math.max(dp(320), hostH - dp(40));

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        int m = dp(16);
        clp.setMargins(m, m, m, m);
        overlay.addView(card, clp);

        // Clamp card height to viewport so bodyScroll scrolls smoothly if needed
        card.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            if (b - t > maxH && card.getLayoutParams().height != maxH) {
                ViewGroup.LayoutParams lp = card.getLayoutParams();
                lp.height = maxH;
                card.setLayoutParams(lp);
            }
        });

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
    }

    private TextView makeSegmentTab(String text, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        SpatialTouch.bind(tv, 1.02f, 0.96f);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private TextView makePillButton(String text, int bg, int fg) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setTextColor(fg);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(46));
        tv.setMinWidth(dp(96));
        tv.setBackground(PorcelainTheme.pill(ctx, bg, 0));
        tv.setPadding(dp(20), dp(11), dp(20), dp(11));
        tv.setClickable(true);
        SpatialTouch.bind(tv);
        return tv;
    }

    // --------------------------------------------------------- state render

    private void onSelectChannel(String channel) {
        if (phase == Phase.DOWNLOADING || phase == Phase.INSTALLING) {
            callbacks.onToast("正在更新中，请稍候切换通道");
            return;
        }
        if (channel.equals(selectedChannel)) {
            return;
        }
        selectedChannel = channel;
        UpdateController.setSelectedChannel(ctx, channel);
        callbacks.onCheckCompleted(null);
        renderChannelUi();
        checkNow();
    }

    private void renderChannelUi() {
        if (stableTab == null || latestTab == null) {
            return;
        }
        boolean isStable = UpdateController.CHANNEL_STABLE.equals(selectedChannel);
        styleSegmentTab(stableTab, isStable);
        styleSegmentTab(latestTab, !isStable);
        if (channelHintView != null) {
            channelHintView.setText(isStable
                    ? "仅推送正式发版标签（v*），经过完整验证，适合日常使用。"
                    : "跟随 main 分支每次 CI 构建滚动更新，第一时间体验新功能。");
        }
    }

    private void styleSegmentTab(TextView tv, boolean selected) {
        if (selected) {
            tv.setBackground(PorcelainTheme.pill(ctx, PorcelainTheme.SURFACE_WHITE, 0));
            tv.setTextColor(PorcelainTheme.INK_PRIMARY);
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tv.setElevation(dpF(2));
        } else {
            tv.setBackground(null);
            tv.setTextColor(PorcelainTheme.INK_SECONDARY);
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
            tv.setElevation(0f);
        }
    }

    private void renderAutoCheckUi() {
        if (autoCheckPill == null) {
            return;
        }
        boolean enabled = UpdateController.isAutoCheckEnabled(ctx);
        autoCheckPill.setText(enabled ? "已开启" : "已关闭");
        autoCheckPill.setTextColor(enabled ? PorcelainTheme.JADE_DARK : PorcelainTheme.INK_SECONDARY);
        autoCheckPill.setBackground(PorcelainTheme.pill(
                ctx,
                enabled ? PorcelainTheme.JADE_TINT_BOT : PorcelainTheme.SURFACE_STONE,
                enabled ? 0x33158F65 : 0));
    }

    private void renderState() {
        if (activeOverlay == null || statusTitleView == null) {
            return;
        }
        String chName = UpdateController.channelDisplayName(selectedChannel);
        feedbackBox.setVisibility(View.GONE);
        permissionBtn.setVisibility(View.GONE);
        progressWrap.setVisibility(View.GONE);
        notesScroll.setVisibility(View.GONE);

        switch (phase) {
            case IDLE:
            case CHECKING:
                statusTitleView.setText("正在检查" + chName + "更新…");
                statusTitleView.setTextColor(PorcelainTheme.INK_PRIMARY);
                statusMetaView.setText("正在连接 GitHub Releases 获取清单");
                statusMetaView.setVisibility(View.VISIBLE);
                secondaryBtn.setText("检查中…");
                secondaryBtn.setEnabled(false);
                secondaryBtn.setAlpha(0.55f);
                primaryBtn.setVisibility(View.GONE);
                break;

            case READY:
                renderReadyState();
                break;

            case DOWNLOADING:
                renderReleaseHeader(currentResult);
                progressWrap.setVisibility(View.VISIBLE);
                secondaryBtn.setText("取消下载");
                secondaryBtn.setEnabled(true);
                secondaryBtn.setAlpha(1f);
                primaryBtn.setVisibility(View.GONE);
                break;

            case INSTALLING:
                renderReleaseHeader(currentResult);
                progressWrap.setVisibility(View.VISIBLE);
                progressTrack.setProgress(1f);
                secondaryBtn.setText("安装中…");
                secondaryBtn.setEnabled(false);
                secondaryBtn.setAlpha(0.55f);
                primaryBtn.setVisibility(View.GONE);
                break;

            case ERROR:
                if (currentResult != null && currentResult.release != null) {
                    renderReleaseHeader(currentResult);
                } else {
                    statusTitleView.setText("检查更新未完成");
                    statusTitleView.setTextColor(PorcelainTheme.CARMINE);
                    statusMetaView.setVisibility(View.GONE);
                }
                feedbackBox.setVisibility(View.VISIBLE);
                feedbackTextView.setText(errorMessage);
                permissionBtn.setVisibility(needsUnknownSourcePerm ? View.VISIBLE : View.GONE);
                secondaryBtn.setText("重新检查");
                secondaryBtn.setEnabled(true);
                secondaryBtn.setAlpha(1f);
                if (currentResult != null && currentResult.hasInstallableRelease()) {
                    primaryBtn.setVisibility(View.VISIBLE);
                    primaryBtn.setText(currentResult.isDowngrade() ? "重试切换安装" : "重试更新");
                    primaryBtn.setEnabled(true);
                    primaryBtn.setAlpha(1f);
                } else {
                    primaryBtn.setVisibility(View.GONE);
                }
                break;
        }
    }

    private void renderReadyState() {
        UpdateController.CheckResult r = currentResult;
        secondaryBtn.setText("重新检查");
        secondaryBtn.setEnabled(true);
        secondaryBtn.setAlpha(1f);

        if (r == null) {
            statusTitleView.setText("点击下方按钮检查更新");
            statusTitleView.setTextColor(PorcelainTheme.INK_PRIMARY);
            statusMetaView.setVisibility(View.GONE);
            primaryBtn.setVisibility(View.GONE);
            return;
        }

        renderReleaseHeader(r);

        if (r.status == UpdateController.CheckStatus.UPDATE_AVAILABLE) {
            statusTitleView.setTextColor(PorcelainTheme.JADE_DARK);
            ShizukuShell shell = callbacks.getShizukuShell();
            boolean silent = shell != null && shell.isBound();
            primaryBtn.setText(silent ? "静默更新并重启" : "立即下载更新");
            primaryBtn.setBackground(PorcelainTheme.pill(ctx, PorcelainTheme.JADE, 0));
            primaryBtn.setVisibility(View.VISIBLE);
            primaryBtn.setEnabled(true);
            primaryBtn.setAlpha(1f);
        } else if (r.status == UpdateController.CheckStatus.DOWNGRADE_AVAILABLE) {
            statusTitleView.setTextColor(PorcelainTheme.AMBER_DARK);
            primaryBtn.setText("切换并降级安装");
            primaryBtn.setBackground(PorcelainTheme.pill(ctx, PorcelainTheme.INK_PRIMARY, 0));
            primaryBtn.setVisibility(View.VISIBLE);
            primaryBtn.setEnabled(true);
            primaryBtn.setAlpha(1f);
        } else if (r.status == UpdateController.CheckStatus.UP_TO_DATE) {
            statusTitleView.setTextColor(PorcelainTheme.JADE);
            primaryBtn.setVisibility(View.GONE);
        } else {
            // NO_RELEASE
            statusTitleView.setTextColor(PorcelainTheme.INK_SECONDARY);
            primaryBtn.setVisibility(View.GONE);
        }
    }

    private void renderReleaseHeader(UpdateController.CheckResult r) {
        if (r == null) {
            return;
        }
        statusTitleView.setText(r.summary);
        UpdateController.ReleaseInfo rel = r.release;
        if (rel == null) {
            statusMetaView.setVisibility(View.GONE);
            notesScroll.setVisibility(View.GONE);
            return;
        }

        StringBuilder meta = new StringBuilder();
        meta.append("v").append(rel.versionName);
        if (rel.versionCode > 0) {
            meta.append(" · #").append(rel.versionCode);
        }
        if (rel.apkSize > 0) {
            meta.append(" · ").append(UpdateController.formatBytes(rel.apkSize));
        }
        String date = UpdateController.formatShortDate(rel.publishedAt);
        if (!date.isEmpty()) {
            meta.append("\n").append(date);
        }
        if (!rel.commit.isEmpty()) {
            meta.append(" · commit ").append(rel.commit);
        }
        statusMetaView.setText(meta.toString());
        statusMetaView.setVisibility(View.VISIBLE);

        if (!rel.notes.isEmpty()) {
            notesView.setText(rel.notes);
            notesScroll.setVisibility(View.VISIBLE);
        } else {
            notesScroll.setVisibility(View.GONE);
        }
    }

    // -------------------------------------------------------------- actions

    private void onSecondaryClicked() {
        if (phase == Phase.DOWNLOADING) {
            cancelDownload.set(true);
            callbacks.onToast("正在取消下载…");
            return;
        }
        if (phase == Phase.CHECKING || phase == Phase.INSTALLING) {
            return;
        }
        checkNow();
    }

    private void onPrimaryClicked() {
        if (phase == Phase.DOWNLOADING || phase == Phase.INSTALLING || phase == Phase.CHECKING) {
            return;
        }
        if (currentResult == null || !currentResult.hasInstallableRelease()) {
            return;
        }
        startDownloadAndInstall(currentResult);
    }

    private void checkNow() {
        final int seq = ++checkSeq;
        final String channel = selectedChannel;
        phase = Phase.CHECKING;
        errorMessage = "";
        needsUnknownSourcePerm = false;
        renderState();

        worker.execute(() -> {
            try {
                UpdateController.CheckResult res = UpdateController.checkUpdate(ctx, channel);
                mainHandler.post(() -> {
                    if (seq != checkSeq) {
                        return;
                    }
                    currentResult = res;
                    phase = Phase.READY;
                    callbacks.onCheckCompleted(res);
                    renderState();
                });
            } catch (Throwable t) {
                String msg = t.getMessage() != null ? t.getMessage() : t.toString();
                mainHandler.post(() -> {
                    if (seq != checkSeq) {
                        return;
                    }
                    phase = Phase.ERROR;
                    errorMessage = msg;
                    needsUnknownSourcePerm = false;
                    callbacks.onLog("✘ 检查更新失败: " + msg, -1);
                    renderState();
                });
            }
        });
    }

    private void startDownloadAndInstall(UpdateController.CheckResult result) {
        final UpdateController.ReleaseInfo rel = result.release;
        final boolean allowDowngrade = result.isDowngrade();
        cancelDownload.set(false);
        phase = Phase.DOWNLOADING;
        errorMessage = "";
        needsUnknownSourcePerm = false;
        renderState();
        if (progressTrack != null) {
            progressTrack.setProgress(0f);
        }
        if (progressTextView != null) {
            progressTextView.setText("正在连接下载服务器…");
        }
        callbacks.onLog("▶ 开始下载 PicoBox " + rel.versionName + " (" + rel.channel + ") …", 0);

        worker.execute(() -> {
            try {
                File apk = UpdateController.downloadAndVerify(ctx, rel, cancelDownload, (done, total) -> {
                    mainHandler.post(() -> {
                        if (phase != Phase.DOWNLOADING || activeOverlay == null) {
                            return;
                        }
                        if (total > 0) {
                            float ratio = Math.min(1f, (float) done / (float) total);
                            progressTrack.setProgress(ratio);
                            int pct = Math.round(ratio * 100f);
                            progressTextView.setText(String.format(Locale.US,
                                    "正在下载 %d%% · %s / %s",
                                    pct,
                                    UpdateController.formatBytes(done),
                                    UpdateController.formatBytes(total)));
                        } else {
                            progressTextView.setText("正在下载 " + UpdateController.formatBytes(done) + "…");
                        }
                    });
                });

                mainHandler.post(() -> {
                    phase = Phase.INSTALLING;
                    renderState();
                    ShizukuShell shell = callbacks.getShizukuShell();
                    boolean viaShizuku = shell != null && shell.isBound();
                    if (progressTextView != null) {
                        progressTextView.setText(viaShizuku
                                ? "校验通过 · 正在通过 Shizuku 安装并重启…"
                                : "校验通过 · 正在调起系统安装器…");
                    }
                });
                callbacks.onLog("✔ 安装包下载并校验完成（" + UpdateController.formatBytes(apk.length()) + "）", 1);

                ShizukuShell shell = callbacks.getShizukuShell();
                UpdateController.InstallResult installRes =
                        UpdateController.installApk(ctx, apk, allowDowngrade, shell);

                mainHandler.post(() -> {
                    if (installRes.mode == UpdateController.InstallMode.NEEDS_UNKNOWN_SOURCE_PERMISSION) {
                        phase = Phase.ERROR;
                        errorMessage = installRes.message;
                        needsUnknownSourcePerm = true;
                        callbacks.onLog("⚠ " + installRes.message, -1);
                        renderState();
                    } else if (installRes.mode == UpdateController.InstallMode.PACKAGE_INSTALLER) {
                        pendingInstallSessionId = installRes.sessionId;
                        if (progressTextView != null) {
                            progressTextView.setText(installRes.message);
                        }
                        callbacks.onLog("▶ " + installRes.message, 0);
                        callbacks.onToast("请在弹窗中确认安装更新");
                    } else {
                        if (progressTextView != null) {
                            progressTextView.setText(installRes.message);
                        }
                        callbacks.onLog("✔ " + installRes.message, 1);
                        callbacks.onToast(installRes.message);
                    }
                });
            } catch (CancellationException ce) {
                mainHandler.post(() -> {
                    phase = Phase.READY;
                    callbacks.onLog("已取消更新下载。", 0);
                    callbacks.onToast("已取消下载");
                    renderState();
                });
            } catch (Throwable t) {
                String msg = t.getMessage() != null ? t.getMessage() : t.toString();
                mainHandler.post(() -> {
                    phase = Phase.ERROR;
                    errorMessage = msg;
                    needsUnknownSourcePerm = false;
                    callbacks.onLog("✘ 更新失败: " + msg, -1);
                    callbacks.onToast("更新失败");
                    renderState();
                });
            }
        });
    }

    // --------------------------------------------------------- custom views

    private int dp(float v) {
        return PorcelainTheme.dp(ctx, v);
    }

    private float dpF(float v) {
        return PorcelainTheme.dpF(ctx, v);
    }

    /** Warm Porcelain horizontal rounded progress track. */
    private static final class ProgressTrackView extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float progress = 0f;

        ProgressTrackView(Context ctx) {
            super(ctx);
            trackPaint.setColor(PorcelainTheme.SURFACE_WELL);
            fillPaint.setColor(PorcelainTheme.JADE);
        }

        void setProgress(float p) {
            progress = Math.max(0f, Math.min(1f, p));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = h * 0.5f;
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, r, r, trackPaint);
            if (progress > 0f) {
                float fw = Math.max(h, w * progress);
                rect.set(0, 0, fw, h);
                canvas.drawRoundRect(rect, r, r, fillPaint);
            }
        }
    }

    /** Tactile circular close button (matches WirelessAdbSheet). */
    private static final class CloseCircleView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path xPath = new Path();
        private final float d;

        CloseCircleView(Context ctx) {
            super(ctx);
            this.d = ctx.getResources().getDisplayMetrics().density;
            bgPaint.setColor(PorcelainTheme.SURFACE_STONE);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeWidth(1.8f * d);
            strokePaint.setColor(PorcelainTheme.INK_SECONDARY);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(cx, cy) - 2f * d;
            canvas.drawCircle(cx, cy, r, bgPaint);
            float arm = 5.5f * d;
            xPath.reset();
            xPath.moveTo(cx - arm, cy - arm);
            xPath.lineTo(cx + arm, cy + arm);
            xPath.moveTo(cx + arm, cy - arm);
            xPath.lineTo(cx - arm, cy + arm);
            canvas.drawPath(xPath, strokePaint);
        }
    }
}
