// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Minimal Warm Porcelain 4-step onboarding sheet.
 *
 * <p>No nested cards, no redundant step counters, automatic live completion
 * detection, single primary action per step, and circular vector icons for
 * comfortable PICO OS 6 eye-tracking + hand-pinch navigation.</p>
 */
public final class OnboardingSheet {

    public static final class LiveState {
        public final boolean installed;
        public final boolean binderAlive;
        public final boolean hasPermission;
        public final boolean bound;
        public final boolean profileOk;
        public final boolean busy;
        public final boolean ksuMode;
        public final boolean ksuActive;
        public final boolean pbdAlive;
        public final boolean parked;
        public final boolean ksuMgrInstalled;

        public LiveState(boolean installed, boolean binderAlive, boolean hasPermission,
                         boolean bound, boolean profileOk, boolean busy, boolean ksuMode,
                         boolean ksuActive, boolean pbdAlive, boolean parked,
                         boolean ksuMgrInstalled) {
            this.installed = installed;
            this.binderAlive = binderAlive;
            this.hasPermission = hasPermission;
            this.bound = bound;
            this.profileOk = profileOk;
            this.busy = busy;
            this.ksuMode = ksuMode;
            this.ksuActive = ksuActive;
            this.pbdAlive = pbdAlive;
            this.parked = parked;
            this.ksuMgrInstalled = ksuMgrInstalled;
        }

        public boolean rootReady() {
            return ksuActive || pbdAlive;
        }

        public boolean stepDone(int step) {
            switch (step) {
                case 0:
                    return installed;
                case 1:
                    return installed && binderAlive;
                case 2:
                    return installed && binderAlive && hasPermission && bound;
                case 3:
                    return rootReady();
                default:
                    return false;
            }
        }

        public int firstIncompleteStep() {
            if (!installed) {
                return 0;
            }
            if (!binderAlive) {
                return 1;
            }
            if (!hasPermission || !bound) {
                return 2;
            }
            return 3;
        }

        int key() {
            return (installed ? 1 : 0)
                    | (binderAlive ? 2 : 0)
                    | (hasPermission ? 4 : 0)
                    | (bound ? 8 : 0)
                    | (profileOk ? 16 : 0)
                    | (busy ? 32 : 0)
                    | (ksuMode ? 64 : 0)
                    | (ksuActive ? 128 : 0)
                    | (pbdAlive ? 256 : 0)
                    | (parked ? 512 : 0)
                    | (ksuMgrInstalled ? 1024 : 0);
        }
    }

    public interface Callbacks {
        LiveState queryLiveState();
        void onInstallShizuku();
        void onOpenWirelessStart();
        void onCopyCommand(String label, String command);
        void onRequestPermission();
        void onTriggerEnable();
        void onOpenTerminal();
        void onOpenKsuManager();
        void onRequestReboot();
        void onDismissed(boolean completed);
    }

    /** Self-contained one-liner that works for standalone APK users without cloning any repo. */
    public static final String CMD_ADB_START =
            "adb shell 'p=$(pm path moe.shizuku.privileged.api | head -n1); "
                    + "p=${p#package:}; \"${p%/*}/lib/arm64/libshizuku.so\"'";

    private static final int TOTAL_STEPS = 4;
    private static final long POLL_INTERVAL_MS = 1200L;

    private final Context ctx;
    private final FrameLayout host;
    private final Callbacks callbacks;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private FrameLayout activeOverlay;
    private View[] progressSegments;
    private LinearLayout bodyHost;
    private IconCircleView prevBtn;
    private IconCircleView nextBtn;

    private int currentStep = 0;
    private LiveState state = emptyState();
    private int lastRenderedKey = -1;
    private int lastRenderedStep = -1;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (activeOverlay == null) {
                return;
            }
            refreshFromCallbacks(false);
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    private static LiveState emptyState() {
        return new LiveState(false, false, false, false, true, false, true, false, false, false, false);
    }

    public OnboardingSheet(Context ctx, FrameLayout host, Callbacks callbacks) {
        this.ctx = ctx;
        this.host = host;
        this.callbacks = callbacks;
    }

    public boolean isShowing() {
        return activeOverlay != null;
    }

    public void show() {
        if (activeOverlay != null) {
            host.removeView(activeOverlay);
            activeOverlay = null;
        }
        handler.removeCallbacks(pollTask);

        state = callbacks != null ? callbacks.queryLiveState() : emptyState();
        currentStep = state.firstIncompleteStep();
        lastRenderedKey = -1;
        lastRenderedStep = -1;

        FrameLayout overlay = new FrameLayout(ctx);
        overlay.setBackgroundColor(PorcelainTheme.OVERLAY_SCRIM);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> dismiss(false));
        overlay.setDefaultFocusHighlightEnabled(false);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(24), dp(20), dp(24), dp(22));
        card.setBackground(PorcelainTheme.sheetSurface(ctx));
        card.setElevation(dpF(16));
        card.setClickable(true);
        card.setDefaultFocusHighlightEnabled(false);

        // Top bar: 4 clean full-width progress bars
        LinearLayout bars = new LinearLayout(ctx);
        bars.setOrientation(LinearLayout.HORIZONTAL);
        bars.setGravity(Gravity.CENTER_VERTICAL);
        progressSegments = new View[TOTAL_STEPS];
        for (int i = 0; i < TOTAL_STEPS; i++) {
            final int idx = i;
            FrameLayout hit = new FrameLayout(ctx);
            hit.setMinimumHeight(dp(36));
            hit.setClickable(true);
            hit.setContentDescription("第 " + (i + 1) + " 步");
            hit.setOnClickListener(v -> {
                if (currentStep != idx) {
                    currentStep = idx;
                    render(true);
                }
            });

            View bar = new View(ctx);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
            blp.gravity = Gravity.CENTER_VERTICAL;
            hit.addView(bar, blp);
            progressSegments[i] = bar;

            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < TOTAL_STEPS - 1) {
                hlp.rightMargin = dp(8);
            }
            bars.addView(hit, hlp);
        }
        card.addView(bars, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Open, airy step content directly on the porcelain card (zero nested boxes)
        bodyHost = new LinearLayout(ctx);
        bodyHost.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = dp(20);
        bodyLp.bottomMargin = dp(24);
        card.addView(bodyHost, bodyLp);

        // Minimal footer: circular ← and →/✓ icon buttons only
        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);

        prevBtn = new IconCircleView(ctx, IconCircleView.ICON_PREV);
        prevBtn.setContentDescription("上一步");
        prevBtn.setClickable(true);
        SpatialTouch.bind(prevBtn, 1.07f, 0.93f);
        prevBtn.setOnClickListener(v -> {
            if (currentStep > 0) {
                currentStep--;
                render(true);
            }
        });
        footer.addView(prevBtn, new LinearLayout.LayoutParams(dp(50), dp(50)));

        footer.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

        nextBtn = new IconCircleView(ctx, IconCircleView.ICON_NEXT);
        nextBtn.setContentDescription("下一步");
        nextBtn.setClickable(true);
        SpatialTouch.bind(nextBtn, 1.07f, 0.93f);
        nextBtn.setOnClickListener(v -> {
            if (currentStep < TOTAL_STEPS - 1) {
                currentStep++;
                render(true);
            } else {
                dismiss(true);
                if (state.rootReady() && callbacks != null) {
                    callbacks.onOpenTerminal();
                }
            }
        });
        footer.addView(nextBtn, new LinearLayout.LayoutParams(dp(50), dp(50)));
        card.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int hostW = host.getWidth() > 0
                ? host.getWidth()
                : ctx.getResources().getDisplayMetrics().widthPixels;
        int cardW = Math.min(dp(360), Math.max(dp(260), hostW - dp(32)));

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        int m = dp(16);
        clp.setMargins(m, m, m, m);
        overlay.addView(card, clp);

        render(false);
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
                .setDuration(260)
                .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                .start();

        handler.postDelayed(pollTask, POLL_INTERVAL_MS);
    }

    /** Push fresh live state from MainActivity (e.g. onResume or Shizuku callback). */
    public void refreshFromCallbacks(boolean force) {
        if (activeOverlay == null || callbacks == null) {
            return;
        }
        LiveState next = callbacks.queryLiveState();
        if (!force && next.key() == state.key()) {
            return;
        }
        state = next;
        if (force || next.key() != lastRenderedKey) {
            render(false);
        }
    }

    public void dismiss(boolean completed) {
        handler.removeCallbacks(pollTask);
        if (activeOverlay == null) {
            return;
        }
        final FrameLayout overlay = activeOverlay;
        activeOverlay = null;
        View card = overlay.getChildCount() > 0 ? overlay.getChildAt(0) : null;
        if (card != null) {
            card.animate()
                    .translationY(dpF(16))
                    .alpha(0f)
                    .setDuration(160)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .start();
        }
        overlay.animate()
                .alpha(0f)
                .setDuration(170)
                .withEndAction(() -> host.removeView(overlay))
                .start();
        if (callbacks != null) {
            callbacks.onDismissed(completed);
        }
    }

    private void render(boolean animateBody) {
        if (progressSegments == null || bodyHost == null) {
            return;
        }
        if (!animateBody && lastRenderedKey == state.key() && lastRenderedStep == currentStep) {
            return;
        }
        lastRenderedKey = state.key();
        lastRenderedStep = currentStep;

        renderProgressBars();
        renderBody();
        renderFooter();

        if (animateBody) {
            SpatialTouch.revealPane(bodyHost);
        }
        SpatialTouch.suppressDefaultHighlight(bodyHost);
    }

    private void renderProgressBars() {
        for (int i = 0; i < TOTAL_STEPS; i++) {
            boolean done = state.stepDone(i);
            boolean active = (i == currentStep);
            int color = done ? PorcelainTheme.JADE
                    : (active ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.BORDER_MEDIUM);
            progressSegments[i].setBackground(PorcelainTheme.pill(ctx, color, 0));
        }
    }

    private void renderBody() {
        bodyHost.removeAllViews();

        boolean done = state.stepDone(currentStep);
        String status;
        int statusColor = done ? PorcelainTheme.JADE : PorcelainTheme.INK_MUTED;
        String title;
        String subtitle;

        if (currentStep == 0) {
            status = done ? "✓ 已安装" : "● 待安装";
            title = "安装 Shizuku";
            subtitle = done ? "已自动检测到 Shizuku" : "安装内置 Shizuku 以建立执行通道";
        } else if (currentStep == 1) {
            status = done ? "✓ 运行中" : "● 待启动";
            title = "启动 Shizuku";
            subtitle = done ? "服务已就绪" : "头显内开启无线调试直接启动，无需电脑";
        } else if (currentStep == 2) {
            if (done) {
                status = "✓ 已连接";
                subtitle = "shell 通道已就绪";
            } else if (!state.binderAlive) {
                status = "● 待启动";
                subtitle = "需先完成上一步启动 Shizuku";
            } else if (!state.hasPermission) {
                status = "● 待授权";
                subtitle = "允许 PicoBox 访问 Shizuku 通道";
            } else {
                status = "● 连接中";
                subtitle = "正在自动建立连接…";
            }
            title = "授予权限";
        } else {
            title = "启用 KernelSU";
            if (state.ksuActive) {
                status = "✓ 已激活";
                subtitle = "仅本次开机有效，重启自动恢复";
            } else if (state.pbdAlive) {
                status = "✓ 已提权";
                subtitle = "临时 Root 运行中，重启自动恢复";
            } else if (!state.profileOk) {
                status = "✗ 内核不匹配";
                statusColor = PorcelainTheme.CARMINE;
                subtitle = "当前固件与内置 profile 不一致，已锁定";
            } else if (state.busy) {
                status = "● 启用中";
                statusColor = PorcelainTheme.JADE;
                subtitle = "自动部署并加载中（约 10s–2m）";
            } else if (state.parked) {
                status = "● 需重启";
                statusColor = PorcelainTheme.AMBER_DARK;
                subtitle = "本开机机会已消耗，重启后再试";
            } else if (!state.bound) {
                status = "● 待准备";
                subtitle = "完成前序步骤后即可一键启用";
            } else {
                status = "● 已就绪";
                statusColor = PorcelainTheme.JADE;
                subtitle = "内存态加载，重启自动恢复";
            }
        }

        // 1. Minimal status eyebrow
        TextView tvStatus = new TextView(ctx);
        tvStatus.setText(status);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvStatus.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tvStatus.setTextColor(statusColor);
        bodyHost.addView(tvStatus);

        // 2. Crisp bold headline
        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(title);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        tvTitle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tvTitle.setTextColor(PorcelainTheme.INK_PRIMARY);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(6);
        bodyHost.addView(tvTitle, tlp);

        // 3. Single short calm line
        TextView tvSub = new TextView(ctx);
        tvSub.setText(subtitle);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
        tvSub.setTextColor(PorcelainTheme.INK_SECONDARY);
        tvSub.setLineSpacing(dpF(3), 1f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(6);
        bodyHost.addView(tvSub, slp);

        // 4. Single clear primary action (omitted when step 0-2 is already done)
        View action = buildPrimaryAction(done);
        if (action != null) {
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = dp(20);
            bodyHost.addView(action, alp);
        }
    }

    private View buildPrimaryAction(boolean done) {
        if (currentStep < 3 && done) {
            return null;
        }
        if (currentStep == 0) {
            return makeActionButton("安装 Shizuku", PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK,
                    () -> {
                        if (callbacks != null) {
                            callbacks.onInstallShizuku();
                        }
                    });
        }
        if (currentStep == 1) {
            return makeActionButton("无线调试启动", PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK,
                    () -> {
                        if (callbacks != null) {
                            callbacks.onOpenWirelessStart();
                        }
                    });
        }
        if (currentStep == 2) {
            if (!state.binderAlive) {
                return makeActionButton("返回第 2 步", PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY,
                        () -> {
                            currentStep = 1;
                            render(true);
                        });
            }
            if (!state.hasPermission) {
                return makeActionButton("授予权限", PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK,
                        () -> {
                            if (callbacks != null) {
                                callbacks.onRequestPermission();
                            }
                        });
            }
            return null;
        }

        // Step 3 (KernelSU)
        if (state.rootReady()) {
            return makeActionButton("打开 Root 终端 →", PorcelainTheme.JADE, PorcelainTheme.SURFACE_WHITE,
                    () -> {
                        dismiss(true);
                        if (callbacks != null) {
                            callbacks.onOpenTerminal();
                        }
                    });
        }
        if (!state.profileOk || state.busy) {
            return null;
        }
        if (state.parked) {
            return makeActionButton("重启设备", PorcelainTheme.CARMINE, PorcelainTheme.SURFACE_WHITE,
                    () -> {
                        dismiss(false);
                        if (callbacks != null) {
                            callbacks.onRequestReboot();
                        }
                    });
        }
        if (!state.bound) {
            int target = !state.installed ? 0 : (!state.binderAlive ? 1 : 2);
            return makeActionButton("前往第 " + (target + 1) + " 步",
                    PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY,
                    () -> {
                        currentStep = target;
                        render(true);
                    });
        }
        return makeActionButton("一键启用 KernelSU", PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK,
                () -> {
                    dismiss(true);
                    if (callbacks != null) {
                        callbacks.onTriggerEnable();
                    }
                });
    }

    private void renderFooter() {
        prevBtn.setVisibility(currentStep > 0 ? View.VISIBLE : View.INVISIBLE);
        prevBtn.setIconStyle(IconCircleView.ICON_PREV, PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY);

        boolean currentDone = state.stepDone(currentStep);
        if (currentStep < TOTAL_STEPS - 1) {
            nextBtn.setContentDescription("下一步");
            nextBtn.setIconStyle(IconCircleView.ICON_NEXT,
                    currentDone ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.SURFACE_STONE,
                    currentDone ? PorcelainTheme.INK_ON_DARK : PorcelainTheme.INK_PRIMARY);
        } else if (state.rootReady()) {
            nextBtn.setContentDescription("进入终端");
            nextBtn.setIconStyle(IconCircleView.ICON_DONE,
                    PorcelainTheme.JADE, PorcelainTheme.SURFACE_WHITE);
        } else {
            nextBtn.setContentDescription("完成");
            nextBtn.setIconStyle(IconCircleView.ICON_DONE,
                    PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY);
        }
    }

    private TextView makeActionButton(String text, int bg, int fg, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setTextColor(fg);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(50));
        tv.setBackground(PorcelainTheme.pill(ctx, bg, 0));
        tv.setPadding(dp(20), dp(12), dp(20), dp(12));
        tv.setClickable(true);
        SpatialTouch.bind(tv);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private int dp(float v) {
        return PorcelainTheme.dp(ctx, v);
    }

    private float dpF(float v) {
        return PorcelainTheme.dpF(ctx, v);
    }

    /** Crisp circular vector icon button (← / → / ✓) for spatial gaze+pinch navigation. */
    private static final class IconCircleView extends View {
        static final int ICON_PREV = 0;
        static final int ICON_NEXT = 1;
        static final int ICON_DONE = 2;

        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path iconPath = new Path();
        private int iconType;

        IconCircleView(Context context, int iconType) {
            super(context);
            this.iconType = iconType;
            iconPaint.setStyle(Paint.Style.STROKE);
            iconPaint.setStrokeCap(Paint.Cap.ROUND);
            iconPaint.setStrokeJoin(Paint.Join.ROUND);
            iconPaint.setStrokeWidth(PorcelainTheme.dpF(context, 2.2f));
            setIconStyle(iconType, PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY);
        }

        void setIconStyle(int type, int bgColor, int fgColor) {
            this.iconType = type;
            setBackground(PorcelainTheme.pill(getContext(), bgColor, 0));
            iconPaint.setColor(fgColor);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(getWidth(), getHeight()) * 0.16f;
            iconPath.reset();
            if (iconType == ICON_PREV) {
                iconPath.moveTo(cx + r, cy);
                iconPath.lineTo(cx - r, cy);
                iconPath.moveTo(cx - r * 0.15f, cy - r * 0.85f);
                iconPath.lineTo(cx - r, cy);
                iconPath.lineTo(cx - r * 0.15f, cy + r * 0.85f);
            } else if (iconType == ICON_NEXT) {
                iconPath.moveTo(cx - r, cy);
                iconPath.lineTo(cx + r, cy);
                iconPath.moveTo(cx + r * 0.15f, cy - r * 0.85f);
                iconPath.lineTo(cx + r, cy);
                iconPath.lineTo(cx + r * 0.15f, cy + r * 0.85f);
            } else {
                iconPath.moveTo(cx - r * 0.95f, cy + r * 0.05f);
                iconPath.lineTo(cx - r * 0.2f, cy + r * 0.78f);
                iconPath.lineTo(cx + r * 1.05f, cy - r * 0.65f);
            }
            canvas.drawPath(iconPath, iconPaint);
        }
    }
}
