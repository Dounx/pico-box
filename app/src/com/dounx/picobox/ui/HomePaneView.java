// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Home tab pane: centerpiece {@link CeramicDialView}, responsive portrait/wide
 * layout, live Shizuku {@link SetupChecklistView}, and Root/GMS quick actions.
 */
public final class HomePaneView extends ScrollView {

    public interface Callbacks {
        void onDialClicked(CeramicDialView.DialState state);
        void onOpenTerminal();
        void onOpenKsuManager();
        void onGmsPrimaryClicked();
        void onShowGmsSheet();
        SetupChecklistView.Callbacks setupChecklistCallbacks();
    }

    private final LinearLayout homeLayout;
    private final LinearLayout homeMetaCol;
    private final CeramicDialView dialView;
    private final SetupChecklistView setupChecklist;
    private final LinearLayout activeActionsRow;
    private final TextView openMgrBtn;
    private final LinearLayout gmsActionsRow;
    private final TextView gmsPrimaryBtn;
    private final TextView gmsManageBtn;
    private final TextView homeCaption;

    private static final int MODE_NONE = -1;
    private static final int MODE_RUNNING = 0;
    private static final int MODE_MISMATCH = 1;
    private static final int MODE_OFFLINE = 2;
    private static final int MODE_KSU_ACTIVE = 3;
    private static final int MODE_TEMP_ROOT = 4;
    private static final int MODE_PARKED = 5;
    private static final int MODE_READY = 6;

    private boolean isWideLayout = false;
    private int lastChecklistW = -1;
    private int lastDialSize = -1;
    private int lastVisualMode = MODE_NONE;

    public HomePaneView(Context context, Callbacks callbacks) {
        super(context);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(View.OVER_SCROLL_NEVER);
        setDefaultFocusHighlightEnabled(false);

        homeLayout = new LinearLayout(context);
        homeLayout.setOrientation(LinearLayout.VERTICAL);
        homeLayout.setGravity(Gravity.CENTER);
        homeLayout.setPadding(dp(24), dp(8), dp(24), dp(8));
        SpatialTouch.disableClipping(homeLayout);

        dialView = new CeramicDialView(context);
        dialView.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onDialClicked(dialView.getDialState());
            }
        });
        homeLayout.addView(dialView, new LinearLayout.LayoutParams(dp(228), dp(228)));

        homeMetaCol = new LinearLayout(context);
        homeMetaCol.setOrientation(LinearLayout.VERTICAL);
        homeMetaCol.setGravity(Gravity.CENTER_HORIZONTAL);
        SpatialTouch.disableClipping(homeMetaCol);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = dp(20);
        homeLayout.addView(homeMetaCol, metaLp);

        setupChecklist = new SetupChecklistView(
                context, callbacks != null ? callbacks.setupChecklistCallbacks() : null);
        setupChecklist.setVisibility(View.GONE);
        homeMetaCol.addView(setupChecklist, new LinearLayout.LayoutParams(
                dp(316), ViewGroup.LayoutParams.WRAP_CONTENT));

        activeActionsRow = new LinearLayout(context);
        activeActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        activeActionsRow.setGravity(Gravity.CENTER);
        activeActionsRow.setVisibility(View.GONE);
        SpatialTouch.disableClipping(activeActionsRow);

        TextView openTermBtn = PorcelainControls.makePillButton(
                context, "打开 Root 终端 →", PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK,
                48, 0, 22, 12, 13.5f);
        openTermBtn.setElevation(dpF(4));
        openTermBtn.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onOpenTerminal();
            }
        });
        activeActionsRow.addView(openTermBtn);

        openMgrBtn = PorcelainControls.makePillButton(
                context, "管理器 ↗", PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY,
                48, 0, 18, 12, 13.5f);
        openMgrBtn.setVisibility(View.GONE);
        openMgrBtn.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onOpenKsuManager();
            }
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.leftMargin = dp(12);
        activeActionsRow.addView(openMgrBtn, mlp);

        homeMetaCol.addView(activeActionsRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        gmsActionsRow = new LinearLayout(context);
        gmsActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        gmsActionsRow.setGravity(Gravity.CENTER);
        gmsActionsRow.setVisibility(View.GONE);
        SpatialTouch.disableClipping(gmsActionsRow);

        gmsPrimaryBtn = PorcelainControls.makePillButton(
                context, "安装 Google 框架", PorcelainTheme.JADE_TINT_BOT, PorcelainTheme.JADE_DARK,
                48, 0, 20, 12, 13.5f);
        gmsPrimaryBtn.setBackground(PorcelainTheme.pill(
                context, PorcelainTheme.JADE_TINT_BOT, PorcelainTheme.JADE_BORDER));
        gmsPrimaryBtn.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onGmsPrimaryClicked();
            }
        });
        gmsActionsRow.addView(gmsPrimaryBtn);

        gmsManageBtn = PorcelainControls.makePillButton(
                context, "GMS 管理", PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY,
                48, 0, 16, 12, 13.5f);
        gmsManageBtn.setVisibility(View.GONE);
        gmsManageBtn.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onShowGmsSheet();
            }
        });
        LinearLayout.LayoutParams gmlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gmlp.leftMargin = dp(10);
        gmsActionsRow.addView(gmsManageBtn, gmlp);

        LinearLayout.LayoutParams gmsRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gmsRowLp.topMargin = dp(10);
        homeMetaCol.addView(gmsActionsRow, gmsRowLp);

        homeCaption = new TextView(context);
        homeCaption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        homeCaption.setTextColor(PorcelainTheme.INK_MUTED);
        homeCaption.setGravity(Gravity.CENTER);
        homeCaption.setMaxWidth(dp(320));
        homeCaption.setLineSpacing(dpF(3.5f), 1f);
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        capLp.topMargin = dp(12);
        homeMetaCol.addView(homeCaption, capLp);

        addView(homeLayout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    public void playEntranceAnimation() {
        dialView.setAlpha(0f);
        dialView.setScaleX(0.94f);
        dialView.setScaleY(0.94f);
        dialView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(380L)
                .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                .start();
    }

    public void updateResponsiveLayout(int rootWidth, int rootHeight) {
        if (rootWidth <= 0 || rootHeight <= 0) {
            return;
        }
        boolean wide = (rootWidth >= dp(540) && rootWidth > rootHeight);

        int targetDial = (rootHeight < dp(460) || rootWidth < dp(320)) ? dp(196) : dp(228);
        if (targetDial != lastDialSize) {
            lastDialSize = targetDial;
            ViewGroup.LayoutParams dlp = dialView.getLayoutParams();
            dlp.width = targetDial;
            dlp.height = targetDial;
            dialView.setLayoutParams(dlp);
        }

        int availChecklistW = wide
                ? Math.max(dp(240), rootWidth - targetDial - dp(96))
                : Math.max(dp(220), rootWidth - dp(48));
        int targetChecklistW = Math.min(dp(316), availChecklistW);
        if (targetChecklistW != lastChecklistW) {
            lastChecklistW = targetChecklistW;
            ViewGroup.LayoutParams clp = setupChecklist.getLayoutParams();
            clp.width = targetChecklistW;
            setupChecklist.setLayoutParams(clp);
        }

        if (wide == isWideLayout) {
            return;
        }
        isWideLayout = wide;
        homeLayout.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = (LinearLayout.LayoutParams) homeMetaCol.getLayoutParams();
        if (wide) {
            metaLp.topMargin = 0;
            metaLp.leftMargin = dp(36);
            homeMetaCol.setGravity(Gravity.START);
            homeCaption.setGravity(Gravity.START);
        } else {
            metaLp.topMargin = dp(24);
            metaLp.leftMargin = 0;
            homeMetaCol.setGravity(Gravity.CENTER_HORIZONTAL);
            homeCaption.setGravity(Gravity.CENTER);
        }
        homeMetaCol.setLayoutParams(metaLp);
    }

    public void setRunningSubtitle(String sub) {
        dialView.setDialState(CeramicDialView.DialState.RUNNING, "", sub);
    }

    public void renderRunning(String sub) {
        boolean transitioned = transitionToMode(MODE_RUNNING, true);
        dialView.setDialState(CeramicDialView.DialState.RUNNING, "", sub);
        homeCaption.setText("请保持窗口开启，完成后自动就绪（约 10 秒～2 分钟）");
        if (transitioned) {
            SpatialTouch.revealPane(homeMetaCol);
        }
    }

    public void renderMismatch() {
        boolean transitioned = transitionToMode(MODE_MISMATCH, true);
        dialView.setDialState(CeramicDialView.DialState.MISMATCH, "已锁定", "内核不匹配");
        homeCaption.setText("为避免内核 panic，请用对应固件重建 payload");
        if (transitioned) {
            SpatialTouch.revealPane(homeMetaCol);
        }
    }

    public void renderOffline(boolean installed, boolean alive, boolean granted) {
        boolean transitioned = transitionToMode(MODE_OFFLINE, false);
        if (!installed) {
            dialView.setDialState(CeramicDialView.DialState.OFFLINE, "安装通道", "步骤 1/3 · 未安装");
        } else if (!alive) {
            dialView.setDialState(CeramicDialView.DialState.OFFLINE, "启动通道", "步骤 2/3 · 未运行");
        } else if (!granted) {
            dialView.setDialState(CeramicDialView.DialState.OFFLINE, "授予权限", "步骤 3/3 · 待授权");
        } else {
            dialView.setDialState(CeramicDialView.DialState.OFFLINE, "连接中…", "绑定 shell 服务");
        }
        setupChecklist.updateState(installed, alive, granted, false);
        setupChecklist.setVisibility(View.VISIBLE);
        if (transitioned) {
            SpatialTouch.revealPane(homeMetaCol);
        }
    }

    public void renderKsuActive(String ksuMgrVersion, boolean gmsMounted, boolean gmsStaged) {
        boolean transitioned = transitionToMode(MODE_KSU_ACTIVE, true);
        dialView.setDialState(CeramicDialView.DialState.KSU_ACTIVE, "已激活",
                gmsMounted ? "su · GMS 已就绪" : "su · u:r:ksu:s0");
        activeActionsRow.setVisibility(View.VISIBLE);
        gmsActionsRow.setVisibility(View.VISIBLE);
        if (gmsMounted) {
            gmsPrimaryBtn.setText("Google Play ↗");
            gmsManageBtn.setVisibility(View.VISIBLE);
        } else if (gmsStaged) {
            gmsPrimaryBtn.setText("启用 Google 框架");
            gmsManageBtn.setVisibility(View.VISIBLE);
        } else {
            gmsPrimaryBtn.setText("安装 Google 框架");
            gmsManageBtn.setVisibility(View.GONE);
        }
        if (ksuMgrVersion != null && !ksuMgrVersion.isEmpty()) {
            openMgrBtn.setVisibility(View.VISIBLE);
            homeCaption.setText(gmsMounted
                    ? "KernelSU 与 Google 框架已就绪，重启后需重新启用"
                    : "KernelSU " + ksuMgrVersion + " 已就绪，可一键安装或启用 Google 框架");
        } else {
            homeCaption.setText(gmsMounted
                    ? "KernelSU 与 Google 框架已就绪，重启后需重新启用"
                    : "KernelSU 已就绪，可一键安装或启用 Google 框架");
        }
        if (transitioned) {
            SpatialTouch.revealPane(homeMetaCol);
        }
    }

    public void renderTempRootActive(String pbdInfo) {
        boolean transitioned = transitionToMode(MODE_TEMP_ROOT, true);
        dialView.setDialState(CeramicDialView.DialState.TEMP_ROOT_ACTIVE, "已提权", "pbd · uid=0");
        activeActionsRow.setVisibility(View.VISIBLE);
        homeCaption.setText("Root 守护进程运行中 (" + (pbdInfo == null || pbdInfo.isEmpty() ? "pbd" : pbdInfo) + ")");
        if (transitioned) {
            SpatialTouch.revealPane(homeMetaCol);
        }
    }

    public void renderParked() {
        boolean transitioned = transitionToMode(MODE_PARKED, true);
        dialView.setDialState(CeramicDialView.DialState.PARKED, "重启设备", "PARKED · 需重启");
        homeCaption.setText("本 boot 机会已消耗，重启后可重新尝试");
        if (transitioned) {
            SpatialTouch.revealPane(homeMetaCol);
        }
    }

    public void renderReady() {
        boolean transitioned = transitionToMode(MODE_READY, true);
        dialView.setDialState(CeramicDialView.DialState.READY, "一键启用", "KernelSU · su");
        homeCaption.setText("自动部署并安装管理器 · 耗时约 10s–2m · 重启恢复");
        if (transitioned) {
            SpatialTouch.revealPane(homeMetaCol);
        }
    }

    private boolean transitionToMode(int nextMode, boolean showCaption) {
        boolean changed = (lastVisualMode != MODE_NONE && lastVisualMode != nextMode);
        lastVisualMode = nextMode;
        setupChecklist.setVisibility(View.GONE);
        activeActionsRow.setVisibility(View.GONE);
        openMgrBtn.setVisibility(View.GONE);
        gmsActionsRow.setVisibility(View.GONE);
        gmsManageBtn.setVisibility(View.GONE);
        homeCaption.setVisibility(showCaption ? View.VISIBLE : View.GONE);
        return changed;
    }

    private int dp(float v) {
        return PorcelainTheme.dp(getContext(), v);
    }

    private float dpF(float v) {
        return PorcelainTheme.dpF(getContext(), v);
    }
}
