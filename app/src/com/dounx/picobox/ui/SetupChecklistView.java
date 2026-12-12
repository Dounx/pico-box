// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Live 3-step Shizuku preparation checklist shown on the Home pane while the
 * shell execution channel is offline.
 */
public final class SetupChecklistView extends LinearLayout {

    public interface Callbacks {
        void onInstallShizuku();
        void onOpenWirelessStart();
        void onCopyCommand(String label, String command);
        void onRequestPermission();
        void onShowGuide();
    }

    private final Callbacks callbacks;
    private final LinearLayout stepsContainer;

    private int lastStateKey = -1;

    public SetupChecklistView(Context context, Callbacks callbacks) {
        super(context);
        this.callbacks = callbacks;

        setOrientation(VERTICAL);
        setPadding(dp(15), dp(13), dp(15), dp(13));
        setBackground(PorcelainTheme.roundedRect(
                context, PorcelainTheme.SURFACE_WHITE, PorcelainTheme.BORDER_SUBTLE, 18f));
        setElevation(dpF(2));
        setDefaultFocusHighlightEnabled(false);

        // Header
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(context);
        title.setText("准备 Shizuku 通道");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        title.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        title.setTextColor(PorcelainTheme.INK_PRIMARY);
        header.addView(title, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView guideBtn = new TextView(context);
        guideBtn.setText("使用引导 ›");
        guideBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        guideBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        guideBtn.setTextColor(PorcelainTheme.JADE_DARK);
        guideBtn.setGravity(Gravity.CENTER);
        guideBtn.setMinHeight(dp(40));
        guideBtn.setBackground(PorcelainTheme.pill(context, PorcelainTheme.JADE_TINT_BOT, 0));
        guideBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        guideBtn.setClickable(true);
        SpatialTouch.bind(guideBtn);
        guideBtn.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onShowGuide();
            }
        });
        header.addView(guideBtn);

        LayoutParams hlp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(10);
        addView(header, hlp);

        stepsContainer = new LinearLayout(context);
        stepsContainer.setOrientation(VERTICAL);
        addView(stepsContainer, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    public void updateState(boolean installed, boolean binderAlive, boolean hasPermission, boolean bound) {
        int key = (installed ? 1 : 0)
                | (binderAlive ? 2 : 0)
                | (hasPermission ? 4 : 0)
                | (bound ? 8 : 0);
        if (key == lastStateKey) {
            return;
        }
        lastStateKey = key;
        stepsContainer.removeAllViews();

        // Step 1: Install Shizuku
        int s1 = installed ? STEP_DONE : STEP_ACTIVE;
        addStepRow(1, s1, "安装 Shizuku",
                s1 == STEP_ACTIVE ? "点击下方按钮安装内置 Shizuku APK" : null,
                s1 == STEP_ACTIVE ? buildStep1Actions() : null,
                true);

        // Step 2: Start Shizuku server
        int s2 = !installed ? STEP_PENDING : (binderAlive ? STEP_DONE : STEP_ACTIVE);
        addStepRow(2, s2, "启动 Shizuku 服务",
                s2 == STEP_ACTIVE ? "头显内无线调试启动，无需电脑" : null,
                s2 == STEP_ACTIVE ? buildStep2Actions() : null,
                true);

        // Step 3: Authorize & bind PicoBox
        int s3;
        String s3Title;
        String s3Sub = null;
        View s3Actions = null;
        if (!installed || !binderAlive) {
            s3 = STEP_PENDING;
            s3Title = "授权并连接";
        } else if (bound) {
            s3 = STEP_DONE;
            s3Title = "已连接 shell";
        } else if (!hasPermission) {
            s3 = STEP_ACTIVE;
            s3Title = "授予权限";
            s3Sub = "允许 PicoBox 访问 Shizuku";
            s3Actions = buildSingleAction("立即授权", PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK,
                    () -> {
                        if (callbacks != null) {
                            callbacks.onRequestPermission();
                        }
                    });
        } else {
            s3 = STEP_ACTIVE;
            s3Title = "连接 shell 服务";
            s3Sub = "● 正在自动连接…";
        }
        addStepRow(3, s3, s3Title, s3Sub, s3Actions, false);
        SpatialTouch.suppressDefaultHighlight(stepsContainer);
    }

    private static final int STEP_PENDING = 0;
    private static final int STEP_ACTIVE = 1;
    private static final int STEP_DONE = 2;

    private void addStepRow(int num, int state, String title, String subtitle, View extra, boolean hasNext) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.TOP);

        TextView badge = new TextView(getContext());
        badge.setGravity(Gravity.CENTER);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        badge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        if (state == STEP_DONE) {
            badge.setText("✓");
            badge.setTextColor(PorcelainTheme.SURFACE_WHITE);
            badge.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
        } else if (state == STEP_ACTIVE) {
            badge.setText(String.valueOf(num));
            badge.setTextColor(PorcelainTheme.INK_ON_DARK);
            badge.setBackground(PorcelainTheme.dot(PorcelainTheme.INK_PRIMARY));
        } else {
            badge.setText(String.valueOf(num));
            badge.setTextColor(PorcelainTheme.INK_FAINT);
            badge.setBackground(PorcelainTheme.dot(PorcelainTheme.SURFACE_STONE));
        }
        LayoutParams blp = new LayoutParams(dp(19), dp(19));
        blp.topMargin = dp(1);
        blp.rightMargin = dp(10);
        row.addView(badge, blp);

        LinearLayout content = new LinearLayout(getContext());
        content.setOrientation(VERTICAL);

        TextView tvTitle = new TextView(getContext());
        tvTitle.setText(title);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        if (state == STEP_ACTIVE) {
            tvTitle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tvTitle.setTextColor(PorcelainTheme.INK_PRIMARY);
        } else if (state == STEP_DONE) {
            tvTitle.setTextColor(PorcelainTheme.INK_SECONDARY);
        } else {
            tvTitle.setTextColor(PorcelainTheme.INK_FAINT);
        }
        content.addView(tvTitle);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView tvSub = new TextView(getContext());
            tvSub.setText(subtitle);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
            tvSub.setTextColor(PorcelainTheme.INK_MUTED);
            tvSub.setLineSpacing(dpF(2), 1f);
            LayoutParams slp = new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(2);
            content.addView(tvSub, slp);
        }

        if (extra != null) {
            LayoutParams elp = new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.topMargin = dp(7);
            content.addView(extra, elp);
        }

        row.addView(content, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LayoutParams rlp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (hasNext) {
            rlp.bottomMargin = dp(state == STEP_ACTIVE ? 11 : 8);
        }
        stepsContainer.addView(row, rlp);
    }

    private View buildStep1Actions() {
        return buildSingleAction("安装内置 Shizuku", PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK,
                () -> {
                    if (callbacks != null) {
                        callbacks.onInstallShizuku();
                    }
                });
    }

    private View buildStep2Actions() {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView wirelessBtn = makeChip("无线调试启动", PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK);
        wirelessBtn.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onOpenWirelessStart();
            }
        });
        LayoutParams wlp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.rightMargin = dp(8);
        row.addView(wirelessBtn, wlp);

        TextView cmdBtn = makeChip("电脑命令", PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY);
        cmdBtn.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onCopyCommand("adb 启动命令", OnboardingSheet.CMD_ADB_START);
            }
        });
        row.addView(cmdBtn);
        return row;
    }

    private View buildSingleAction(String label, int bg, int fg, Runnable onClick) {
        LinearLayout wrap = new LinearLayout(getContext());
        wrap.setOrientation(HORIZONTAL);
        TextView btn = makeChip(label, bg, fg);
        btn.setOnClickListener(v -> onClick.run());
        wrap.addView(btn);
        return wrap;
    }

    private TextView makeChip(String text, int bg, int fg) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setTextColor(fg);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(44));
        tv.setBackground(PorcelainTheme.pill(getContext(), bg, 0));
        tv.setPadding(dp(14), dp(10), dp(14), dp(10));
        tv.setClickable(true);
        SpatialTouch.bind(tv);
        return tv;
    }

    private int dp(float v) {
        return PorcelainTheme.dp(getContext(), v);
    }

    private float dpF(float v) {
        return PorcelainTheme.dpF(getContext(), v);
    }
}
