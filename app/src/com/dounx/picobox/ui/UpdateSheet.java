// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.pm.PackageInstaller;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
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
    private final PorcelainModal modal;
    private final Callbacks callbacks;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancelDownload = new AtomicBoolean(false);

    private TextView currentVersionView;
    private PorcelainSegmentSwitch channelSwitch;
    private TextView channelHintView;
    private TextView autoCheckPill;

    private LinearLayout statusCard;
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
        this.modal = new PorcelainModal(ctx, host);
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
        return modal.isShowing();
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
        modal.dismiss();
    }

    public void destroy() {
        cancelDownload.set(true);
        InstallResultReceiver.removeListener(installListener);
        dismiss();
        worker.shutdownNow();
    }

    // -------------------------------------------------------------- build UI

    private void buildOverlay() {
        PorcelainControls.BoundedLinearLayout card = PorcelainControls.makeSheetCard(ctx, 22, 20, 18f);

        // Header row: title + version + close button
        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        SpatialTouch.disableClipping(topRow);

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

        PorcelainControls.CloseCircleView closeBtn = new PorcelainControls.CloseCircleView(ctx);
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

        // 2-segment sliding porcelain channel switch: Stable vs Latest
        channelSwitch = new PorcelainSegmentSwitch(ctx, "稳定版", "最新版");
        channelSwitch.setOnSegmentSelectedListener(index -> onSelectChannel(
                index == 0 ? UpdateController.CHANNEL_STABLE : UpdateController.CHANNEL_LATEST));
        body.addView(channelSwitch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        channelHintView = new TextView(ctx);
        channelHintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        channelHintView.setTextColor(PorcelainTheme.INK_MUTED);
        channelHintView.setLineSpacing(dpF(2.5f), 1f);
        LinearLayout.LayoutParams chHintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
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
        statusCard = new LinearLayout(ctx);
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
        SpatialTouch.disableClipping(btnRow);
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

        modal.present(card, Gravity.CENTER, 290, 396, 0.88f,
                () -> phase != Phase.DOWNLOADING && phase != Phase.INSTALLING,
                this::dismiss);
    }

    private TextView makePillButton(String text, int bg, int fg) {
        return PorcelainControls.makePillButton(ctx, text, bg, fg, 46, 96, 20, 11, 13.2f);
    }

    // --------------------------------------------------------- state render

    private void onSelectChannel(String channel) {
        if (phase == Phase.DOWNLOADING || phase == Phase.INSTALLING) {
            callbacks.onToast("正在更新中，请稍候切换通道");
            renderChannelUi(true);
            return;
        }
        if (channel.equals(selectedChannel)) {
            return;
        }
        selectedChannel = channel;
        UpdateController.setSelectedChannel(ctx, channel);
        callbacks.onCheckCompleted(null);
        renderChannelUi(true);
        checkNow();
    }

    private void renderChannelUi() {
        renderChannelUi(false);
    }

    private void renderChannelUi(boolean animate) {
        if (channelSwitch == null) {
            return;
        }
        boolean isStable = UpdateController.CHANNEL_STABLE.equals(selectedChannel);
        channelSwitch.setSelectedIndex(isStable ? 0 : 1, animate);
        if (channelHintView != null) {
            channelHintView.setText(isStable
                    ? "仅推送正式发版标签（v*），经过完整验证，适合日常使用。"
                    : "跟随 main 分支每次 CI 构建滚动更新，第一时间体验新功能。");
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
        if (!modal.isShowing() || statusTitleView == null) {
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
                progressWrap.setVisibility(View.VISIBLE);
                progressTrack.setIndeterminate(true);
                progressTextView.setVisibility(View.GONE);
                secondaryBtn.setText("检查中…");
                SpatialTouch.setEnabled(secondaryBtn, false);
                secondaryBtn.setAlpha(0.55f);
                primaryBtn.setVisibility(View.GONE);
                break;

            case READY:
                progressTrack.setIndeterminate(false);
                renderReadyState();
                break;

            case DOWNLOADING:
                renderReleaseHeader(currentResult);
                progressWrap.setVisibility(View.VISIBLE);
                progressTextView.setVisibility(View.VISIBLE);
                secondaryBtn.setText("取消下载");
                SpatialTouch.setEnabled(secondaryBtn, true);
                secondaryBtn.setAlpha(1f);
                primaryBtn.setVisibility(View.GONE);
                break;

            case INSTALLING:
                renderReleaseHeader(currentResult);
                progressWrap.setVisibility(View.VISIBLE);
                progressTrack.setIndeterminate(true);
                progressTextView.setVisibility(View.VISIBLE);
                secondaryBtn.setText("安装中…");
                SpatialTouch.setEnabled(secondaryBtn, false);
                secondaryBtn.setAlpha(0.55f);
                primaryBtn.setVisibility(View.GONE);
                break;

            case ERROR:
                progressTrack.setIndeterminate(false);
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
                SpatialTouch.setEnabled(secondaryBtn, true);
                secondaryBtn.setAlpha(1f);
                if (currentResult != null && currentResult.hasInstallableRelease()) {
                    primaryBtn.setVisibility(View.VISIBLE);
                    primaryBtn.setText(currentResult.isDowngrade() ? "重试切换安装" : "重试更新");
                    SpatialTouch.setEnabled(primaryBtn, true);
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
        SpatialTouch.setEnabled(secondaryBtn, true);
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
            SpatialTouch.setEnabled(primaryBtn, true);
            primaryBtn.setAlpha(1f);
        } else if (r.status == UpdateController.CheckStatus.DOWNGRADE_AVAILABLE) {
            statusTitleView.setTextColor(PorcelainTheme.AMBER_DARK);
            primaryBtn.setText("切换并降级安装");
            primaryBtn.setBackground(PorcelainTheme.pill(ctx, PorcelainTheme.INK_PRIMARY, 0));
            primaryBtn.setVisibility(View.VISIBLE);
            SpatialTouch.setEnabled(primaryBtn, true);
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
                    if (statusCard != null) {
                        SpatialTouch.revealPane(statusCard);
                    }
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
                        if (phase != Phase.DOWNLOADING || !modal.isShowing()) {
                            return;
                        }
                        if (total > 0) {
                            float ratio = Math.min(1f, (float) done / (float) total);
                            progressTrack.setIndeterminate(false);
                            progressTrack.setProgress(ratio);
                            int pct = Math.round(ratio * 100f);
                            progressTextView.setText(String.format(Locale.US,
                                    "正在下载 %d%% · %s / %s",
                                    pct,
                                    UpdateController.formatBytes(done),
                                    UpdateController.formatBytes(total)));
                        } else {
                            progressTrack.setIndeterminate(true);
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

    /** Warm Porcelain horizontal rounded progress track with smooth interpolation & indeterminate sweep. */
    private static final class ProgressTrackView extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float progress = 0f;
        private boolean indeterminate = false;
        private float sweepPhase = 0f;
        private ValueAnimator progressAnim;
        private ValueAnimator sweepAnim;

        ProgressTrackView(Context ctx) {
            super(ctx);
            trackPaint.setColor(PorcelainTheme.SURFACE_WELL);
            fillPaint.setColor(PorcelainTheme.JADE);
        }

        void setIndeterminate(boolean enabled) {
            if (this.indeterminate == enabled) {
                return;
            }
            this.indeterminate = enabled;
            if (enabled) {
                if (progressAnim != null) {
                    progressAnim.cancel();
                    progressAnim = null;
                }
                startSweepIfVisible();
            } else {
                stopSweep();
            }
            invalidate();
        }

        void setProgress(float p) {
            float target = Math.max(0f, Math.min(1f, p));
            if (progressAnim != null) {
                progressAnim.cancel();
                progressAnim = null;
            }
            if (Math.abs(target - progress) < 0.005f || target == 0f) {
                progress = target;
                invalidate();
                return;
            }
            progressAnim = ValueAnimator.ofFloat(progress, target);
            progressAnim.setDuration(140L);
            progressAnim.setInterpolator(SpatialTouch.EASE_OUT_EXPO);
            progressAnim.addUpdateListener(a -> {
                progress = (float) a.getAnimatedValue();
                invalidate();
            });
            progressAnim.start();
        }

        private void startSweepIfVisible() {
            if (!indeterminate || !isAttachedToWindow() || getVisibility() != VISIBLE) {
                return;
            }
            if (sweepAnim != null && sweepAnim.isRunning()) {
                return;
            }
            sweepAnim = ValueAnimator.ofFloat(0f, 1f);
            sweepAnim.setDuration(1150L);
            sweepAnim.setRepeatCount(ValueAnimator.INFINITE);
            sweepAnim.setInterpolator(new LinearInterpolator());
            sweepAnim.addUpdateListener(a -> {
                sweepPhase = (float) a.getAnimatedValue();
                invalidate();
            });
            sweepAnim.start();
        }

        private void stopSweep() {
            if (sweepAnim != null) {
                sweepAnim.cancel();
                sweepAnim = null;
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            startSweepIfVisible();
        }

        @Override
        protected void onDetachedFromWindow() {
            stopSweep();
            if (progressAnim != null) {
                progressAnim.cancel();
                progressAnim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility == VISIBLE) {
                startSweepIfVisible();
            } else {
                stopSweep();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) {
                return;
            }
            float r = h * 0.5f;
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, r, r, trackPaint);
            if (indeterminate) {
                float segW = Math.max(h * 2f, w * 0.34f);
                float left = -segW + sweepPhase * (w + segW);
                float clampedLeft = Math.max(0f, left);
                float clampedRight = Math.min(w, left + segW);
                if (clampedRight > clampedLeft) {
                    rect.set(clampedLeft, 0, clampedRight, h);
                    canvas.drawRoundRect(rect, r, r, fillPaint);
                }
            } else if (progress > 0f) {
                float fw = Math.max(h, w * progress);
                rect.set(0, 0, fw, h);
                canvas.drawRoundRect(rect, r, r, fillPaint);
            }
        }
    }
}
