// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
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
    private final PorcelainModal modal;
    private final Callbacks callbacks;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final ArgbEvaluator colorEval = new ArgbEvaluator();
    private final ValueAnimator[] segmentAnims = new ValueAnimator[TOTAL_STEPS];
    private View[] progressSegments;
    private GradientDrawable[] segmentDrawables;
    private int[] segmentColors;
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
            if (!modal.isShowing()) {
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
        this.modal = new PorcelainModal(ctx, host);
        this.callbacks = callbacks;
    }

    public boolean isShowing() {
        return modal.isShowing();
    }

    public void show() {
        handler.removeCallbacks(pollTask);
        cancelSegmentAnims();

        state = callbacks != null ? callbacks.queryLiveState() : emptyState();
        currentStep = state.firstIncompleteStep();
        lastRenderedKey = -1;
        lastRenderedStep = -1;

        PorcelainControls.BoundedLinearLayout card = PorcelainControls.makeSheetCard(ctx, 24, 20, 16f);

        // Top row: 4 progress bars + explicit circular × close button for gaze+pinch
        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        SpatialTouch.disableClipping(topRow);

        LinearLayout bars = new LinearLayout(ctx);
        bars.setOrientation(LinearLayout.HORIZONTAL);
        bars.setGravity(Gravity.CENTER_VERTICAL);
        SpatialTouch.disableClipping(bars);
        progressSegments = new View[TOTAL_STEPS];
        segmentDrawables = new GradientDrawable[TOTAL_STEPS];
        segmentColors = new int[TOTAL_STEPS];
        for (int i = 0; i < TOTAL_STEPS; i++) {
            final int idx = i;
            FrameLayout hit = new FrameLayout(ctx);
            hit.setMinimumHeight(dp(36));
            hit.setClickable(true);
            hit.setContentDescription("第 " + (i + 1) + " 步");
            SpatialTouch.bind(hit, 1.03f, 0.96f, 8f);
            hit.setOnClickListener(v -> {
                if (currentStep != idx) {
                    int dir = idx > currentStep ? 1 : -1;
                    currentStep = idx;
                    render(dir);
                }
            });

            View bar = new View(ctx);
            GradientDrawable bg = PorcelainTheme.pill(ctx, PorcelainTheme.BORDER_MEDIUM, 0);
            bar.setBackground(bg);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
            blp.gravity = Gravity.CENTER_VERTICAL;
            hit.addView(bar, blp);
            progressSegments[i] = bar;
            segmentDrawables[i] = bg;
            segmentColors[i] = PorcelainTheme.BORDER_MEDIUM;

            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < TOTAL_STEPS - 1) {
                hlp.rightMargin = dp(8);
            }
            bars.addView(hit, hlp);
        }
        LinearLayout.LayoutParams barsLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        barsLp.rightMargin = dp(12);
        topRow.addView(bars, barsLp);

        PorcelainControls.CloseCircleView closeBtn = new PorcelainControls.CloseCircleView(ctx);
        closeBtn.setOnClickListener(v -> dismiss(false));
        topRow.addView(closeBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));

        card.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Open, airy step content directly on the porcelain card (zero nested boxes)
        bodyHost = new LinearLayout(ctx);
        bodyHost.setOrientation(LinearLayout.VERTICAL);
        SpatialTouch.disableClipping(bodyHost);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = dp(18);
        bodyLp.bottomMargin = dp(24);
        card.addView(bodyHost, bodyLp);

        // Minimal footer: circular ← and →/✓ icon buttons only
        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        SpatialTouch.disableClipping(footer);

        prevBtn = new IconCircleView(ctx, IconCircleView.ICON_PREV);
        prevBtn.setContentDescription("上一步");
        prevBtn.setClickable(true);
        SpatialTouch.bind(prevBtn, 1.07f, 0.93f);
        prevBtn.setOnClickListener(v -> {
            if (currentStep > 0) {
                currentStep--;
                render(-1);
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
                render(1);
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

        render(0);
        modal.present(card, Gravity.CENTER, 260, 368, 0.85f, null, () -> dismiss(false));
        handler.postDelayed(pollTask, POLL_INTERVAL_MS);
    }

    /** Push fresh live state from MainActivity (e.g. onResume or Shizuku callback). */
    public void refreshFromCallbacks(boolean force) {
        if (!modal.isShowing() || callbacks == null) {
            return;
        }
        LiveState next = callbacks.queryLiveState();
        if (!force && next.key() == state.key()) {
            return;
        }
        state = next;
        if (force || next.key() != lastRenderedKey) {
            render(0);
        }
    }

    public void dismiss(boolean completed) {
        handler.removeCallbacks(pollTask);
        cancelSegmentAnims();
        if (!modal.isShowing()) {
            return;
        }
        modal.dismiss();
        if (callbacks != null) {
            callbacks.onDismissed(completed);
        }
    }

    public void destroy() {
        handler.removeCallbacksAndMessages(null);
        cancelSegmentAnims();
        if (modal.isShowing()) {
            modal.dismiss();
        }
    }

    private void cancelSegmentAnims() {
        for (int i = 0; i < segmentAnims.length; i++) {
            if (segmentAnims[i] != null) {
                segmentAnims[i].cancel();
                segmentAnims[i] = null;
            }
            if (progressSegments != null && progressSegments[i] != null) {
                progressSegments[i].animate().cancel();
            }
        }
    }

    private void render(int slideDirection) {
        if (progressSegments == null || bodyHost == null) {
            return;
        }
        boolean animateBody = (slideDirection != 0);
        if (!animateBody && lastRenderedKey == state.key() && lastRenderedStep == currentStep) {
            return;
        }
        lastRenderedKey = state.key();
        lastRenderedStep = currentStep;

        renderProgressBars(animateBody);
        renderBody();
        renderFooter();

        if (animateBody) {
            SpatialTouch.revealSlide(bodyHost, slideDirection);
        }
        SpatialTouch.suppressDefaultHighlight(bodyHost);
    }

    private void renderProgressBars(boolean animate) {
        for (int i = 0; i < TOTAL_STEPS; i++) {
            boolean done = state.stepDone(i);
            boolean active = (i == currentStep);
            final int targetColor = done ? PorcelainTheme.JADE
                    : (active ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.BORDER_MEDIUM);
            final float targetScaleY = active ? 1.35f : 1.0f;
            final View seg = progressSegments[i];
            final GradientDrawable drawable = segmentDrawables[i];

            if (segmentAnims[i] != null) {
                segmentAnims[i].cancel();
                segmentAnims[i] = null;
            }

            if (animate) {
                seg.animate().cancel();
                seg.animate()
                        .scaleY(targetScaleY)
                        .setDuration(220L)
                        .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                        .start();
                final int startColor = segmentColors[i];
                if (startColor != targetColor) {
                    final int idx = i;
                    ValueAnimator ca = ValueAnimator.ofFloat(0f, 1f);
                    ca.setDuration(220L);
                    ca.setInterpolator(SpatialTouch.EASE_OUT_EXPO);
                    ca.addUpdateListener(a -> {
                        int c = (Integer) colorEval.evaluate((float) a.getAnimatedValue(), startColor, targetColor);
                        segmentColors[idx] = c;
                        drawable.setColor(c);
                    });
                    segmentAnims[i] = ca;
                    ca.start();
                }
            } else {
                seg.animate().cancel();
                seg.setScaleY(targetScaleY);
                segmentColors[i] = targetColor;
                drawable.setColor(targetColor);
            }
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
        tvStatus.setTypeface(PorcelainTheme.SANS_BOLD);
        tvStatus.setTextColor(statusColor);
        bodyHost.addView(tvStatus);

        // 2. Crisp bold headline
        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(title);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        tvTitle.setTypeface(PorcelainTheme.SANS_BOLD);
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
                            render(-1);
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
                        int dir = target > currentStep ? 1 : -1;
                        currentStep = target;
                        render(dir);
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
        TextView tv = PorcelainControls.makePillButton(ctx, text, bg, fg, 50, 0, 20, 12, 14f);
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
        private final GradientDrawable bgDrawable;
        private int iconType;
        private int lastBgColor = 0;
        private int lastFgColor = 0;

        IconCircleView(Context context, int iconType) {
            super(context);
            this.iconType = iconType;
            this.bgDrawable = PorcelainTheme.pill(context, PorcelainTheme.SURFACE_STONE, 0);
            setBackground(bgDrawable);
            iconPaint.setStyle(Paint.Style.STROKE);
            iconPaint.setStrokeCap(Paint.Cap.ROUND);
            iconPaint.setStrokeJoin(Paint.Join.ROUND);
            iconPaint.setStrokeWidth(PorcelainTheme.dpF(context, 2.2f));
            setIconStyle(iconType, PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY);
        }

        void setIconStyle(int type, int bgColor, int fgColor) {
            if (this.iconType == type && this.lastBgColor == bgColor && this.lastFgColor == fgColor) {
                return;
            }
            this.iconType = type;
            this.lastBgColor = bgColor;
            this.lastFgColor = fgColor;
            bgDrawable.setColor(bgColor);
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
