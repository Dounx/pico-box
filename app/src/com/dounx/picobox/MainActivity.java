// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.dounx.picobox.ui.CeramicDialView;
import com.dounx.picobox.ui.HomePaneView;
import com.dounx.picobox.ui.LogPaneView;
import com.dounx.picobox.ui.OnboardingSheet;
import com.dounx.picobox.ui.PorcelainNavBar;
import com.dounx.picobox.ui.PorcelainSheet;
import com.dounx.picobox.ui.PorcelainTheme;
import com.dounx.picobox.ui.SetupChecklistView;
import com.dounx.picobox.ui.SpatialTouch;
import com.dounx.picobox.ui.TerminalPaneView;
import com.dounx.picobox.ui.UpdateSheet;
import com.dounx.picobox.ui.WirelessAdbSheet;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PicoBox — Warm Porcelain spatial temporary-root &amp; KernelSU toolbox for
 * PICO Space Pro (B3110 / swan, Android 16, PICO OS 6).
 *
 * <p>The UI process itself has no privilege. Commands are executed through a
 * Shizuku user service (uid 2000 shell). All one-tap flows automatically
 * stage/deploy payloads and install the KernelSU manager when needed.</p>
 */
public class MainActivity extends Activity implements ShizukuShell.Listener {

    private static final String TAG = "PicoBox";
    private static final String PREFS_NAME = "picobox_prefs";
    private static final String KEY_ONBOARDING_DONE = "onboarding_v1_done";

    private static final int TAB_HOME = 0;
    private static final int TAB_TERM = 1;
    private static final int TAB_LOG = 2;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService statusWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService updateCheckWorker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean(false);

    private ShizukuShell shizuku;
    private PorcelainSheet sheet;
    private OnboardingSheet onboardingSheet;
    private WirelessAdbSheet wirelessAdbSheet;
    private UpdateSheet updateSheet;

    // Root & navigation views
    private FrameLayout rootOverlayHost;
    private View headerDot;
    private ObjectAnimator headerDotPulse;
    private TextView updateBadgePill;
    private PorcelainNavBar navBar;
    private HomePaneView homePane;
    private TerminalPaneView terminalPane;
    private LogPaneView logPane;
    private View[] tabPanes = new View[3];
    private int currentTabIndex = TAB_HOME;
    private TextView toastPill;
    private Runnable hideToastTask;
    private UpdateController.CheckResult lastUpdateCheck;
    private OnBackInvokedCallback backInvokedCallback;
    private boolean backCallbackRegistered = false;

    // Live device & privilege snapshot
    private int statusSeq = 0;
    private boolean ksuMode = true;
    private String runningSub = "";
    private DeviceStatusProbe.Snapshot status;

    private interface Task {
        String run() throws Exception;
    }

    // -------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureSystemBars();

        status = DeviceStatusProbe.localOnly(this);

        buildUi();
        initBackNavigation();

        shizuku = new ShizukuShell(this);
        shizuku.addListener(this);
        shizuku.start();

        appendLog("PicoBox " + UpdateController.currentVersionDisplay(this)
                + " 启动。设备: " + Build.MODEL + " / " + Build.DEVICE, 0);
        appendLog("临时 Root 与 KernelSU 仅在本 boot 内存态有效，重启自动恢复。", 0);

        updateCheckWorker.execute(() -> UpdateController.cleanStaleDownloads(this));

        refreshStatus();
        boolean hasExternalCmd = hasIntentCommand(getIntent());
        handleIntentCommand(getIntent());
        if (!hasExternalCmd && shouldShowFirstRunOnboarding()) {
            ui.postDelayed(this::showOnboarding, 320);
        }
        if (!hasExternalCmd && UpdateController.isAutoCheckEnabled(this)) {
            ui.postDelayed(this::checkForUpdatesSilently, 1600);
        }
    }

    @SuppressWarnings("deprecation")
    private void configureSystemBars() {
        getWindow().setStatusBarColor(PorcelainTheme.BG_TOP);
        getWindow().setNavigationBarColor(PorcelainTheme.BG_BOTTOM);
        View decor = getWindow().getDecorView();
        WindowInsetsController ctrl = decor.getWindowInsetsController();
        if (ctrl != null) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            ctrl.setSystemBarsAppearance(mask, mask);
        }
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
        if (onboardingSheet != null && onboardingSheet.isShowing()) {
            onboardingSheet.refreshFromCallbacks(true);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateResponsiveHomeLayout();
    }

    private void initBackNavigation() {
        backInvokedCallback = () -> {
            if (!handleInAppBack()) {
                unregisterBackCallback();
                finish();
            }
        };
        if (rootOverlayHost != null) {
            rootOverlayHost.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override
                public void onChildViewAdded(View parent, View child) {
                    syncBackCallback();
                }

                @Override
                public void onChildViewRemoved(View parent, View child) {
                    syncBackCallback();
                }
            });
        }
        syncBackCallback();
    }

    private boolean hasInAppBackTarget() {
        return (updateSheet != null && updateSheet.isShowing())
                || (wirelessAdbSheet != null && wirelessAdbSheet.isShowing())
                || (onboardingSheet != null && onboardingSheet.isShowing())
                || (sheet != null && sheet.isShowing())
                || (navBar != null && navBar.getSelectedIndex() != TAB_HOME);
    }

    private void syncBackCallback() {
        if (backInvokedCallback == null) {
            return;
        }
        boolean shouldIntercept = hasInAppBackTarget();
        if (shouldIntercept && !backCallbackRegistered) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCallback);
            backCallbackRegistered = true;
        } else if (!shouldIntercept && backCallbackRegistered) {
            unregisterBackCallback();
        }
    }

    private void unregisterBackCallback() {
        if (backCallbackRegistered && backInvokedCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback);
            backCallbackRegistered = false;
        }
    }

    private boolean handleInAppBack() {
        if (updateSheet != null && updateSheet.isShowing()) {
            updateSheet.dismiss();
            syncBackCallback();
            return true;
        }
        if (wirelessAdbSheet != null && wirelessAdbSheet.isShowing()) {
            wirelessAdbSheet.dismiss();
            syncBackCallback();
            return true;
        }
        if (onboardingSheet != null && onboardingSheet.isShowing()) {
            onboardingSheet.dismiss(false);
            syncBackCallback();
            return true;
        }
        if (sheet != null && sheet.isShowing()) {
            sheet.dismiss();
            syncBackCallback();
            return true;
        }
        if (navBar != null && navBar.getSelectedIndex() != TAB_HOME) {
            navBar.selectTab(TAB_HOME, true);
            syncBackCallback();
            return true;
        }
        return false;
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (handleInAppBack()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        stopHeaderDotPulse();
        if (toastPill != null) {
            toastPill.animate().cancel();
        }
        unregisterBackCallback();
        ui.removeCallbacksAndMessages(null);
        if (updateSheet != null) {
            updateSheet.destroy();
        }
        if (wirelessAdbSheet != null) {
            wirelessAdbSheet.destroy();
        }
        if (onboardingSheet != null && onboardingSheet.isShowing()) {
            onboardingSheet.dismiss(false);
        }
        if (shizuku != null) {
            shizuku.removeListener(this);
            shizuku.stop();
        }
        worker.shutdownNow();
        statusWorker.shutdownNow();
        updateCheckWorker.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onShellStateChanged() {
        refreshStatus();
    }

    // --------------------------------------------------- host intent commands

    private boolean hasIntentCommand(Intent intent) {
        if (intent == null) {
            return false;
        }
        String cmd = intent.getStringExtra("cmd");
        return cmd != null && !cmd.isEmpty();
    }

    /**
     * Host-driven command interface (used by host/picobox.sh &amp; tests):
     *   adb shell am start -n com.dounx.picobox/.MainActivity --es cmd root
     * Commands: deploy | root | stop | ksu | installksu | gms | exec (needs --es arg) |
     *           reboot | clear | status | update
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
        appendLog("收到外部指令: " + cmd + (arg != null ? " " + arg : ""), 0);
        ui.postDelayed(() -> {
            switch (cmd) {
                case "deploy":
                    deployPayload();
                    break;
                case "root":
                    ksuMode = false;
                    oneTapRoot();
                    break;
                case "stop":
                    stopRoot();
                    break;
                case "ksu":
                    ksuMode = true;
                    loadKernelSu();
                    break;
                case "installksu":
                    installKsuManager();
                    break;
                case "gms":
                    installOrEnableGms();
                    break;
                case "exec":
                    if (arg == null || arg.isEmpty()) {
                        appendLog("exec 需要 --es arg <命令>", -1);
                    } else {
                        navBar.selectTab(TAB_TERM, true);
                        terminalPane.executeCommand(arg);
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
                case "update":
                    showUpdateSheet();
                    break;
                default:
                    appendLog("未知外部指令: " + cmd, -1);
            }
        }, 2500);
    }

    // -------------------------------------------------------------- build UI

    private void buildUi() {
        rootOverlayHost = new FrameLayout(this);
        rootOverlayHost.setBackground(PorcelainTheme.windowBackdrop());
        rootOverlayHost.setDefaultFocusHighlightEnabled(false);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setDefaultFocusHighlightEnabled(false);

        shell.addView(buildHeader(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout viewport = new FrameLayout(this);
        viewport.setDefaultFocusHighlightEnabled(false);

        homePane = new HomePaneView(this, new HomePaneView.Callbacks() {
            @Override
            public void onDialClicked(CeramicDialView.DialState state) {
                MainActivity.this.onDialClicked(state);
            }

            @Override
            public void onOpenTerminal() {
                navBar.selectTab(TAB_TERM, true);
            }

            @Override
            public void onOpenKsuManager() {
                openKsuManager();
            }

            @Override
            public void onGmsPrimaryClicked() {
                MainActivity.this.onGmsPrimaryClicked();
            }

            @Override
            public void onShowGmsSheet() {
                showGmsSheet();
            }

            @Override
            public SetupChecklistView.Callbacks setupChecklistCallbacks() {
                return new SetupChecklistView.Callbacks() {
                    @Override
                    public void onInstallShizuku() {
                        installShizukuFromAsset();
                    }

                    @Override
                    public void onOpenWirelessStart() {
                        showWirelessAdbSheet();
                    }

                    @Override
                    public void onCopyCommand(String label, String command) {
                        copyText(label, command);
                    }

                    @Override
                    public void onRequestPermission() {
                        requestShizukuPermission();
                    }

                    @Override
                    public void onShowGuide() {
                        showOnboarding();
                    }
                };
            }
        });

        terminalPane = new TerminalPaneView(this, new TerminalPaneView.Callbacks() {
            @Override
            public void onExecuteCommand(String command) {
                runCommand(command);
            }

            @Override
            public void onToast(String message) {
                showToast(message);
            }
        });

        logPane = new LogPaneView(this, new LogPaneView.Callbacks() {
            @Override
            public void onCopyRequested(String plainLog) {
                copyText("日志", plainLog);
            }

            @Override
            public void onCleared() {
                showToast("日志已清空");
            }
        });

        tabPanes[TAB_HOME] = homePane;
        tabPanes[TAB_TERM] = terminalPane;
        tabPanes[TAB_LOG] = logPane;

        tabPanes[TAB_HOME].setVisibility(View.VISIBLE);
        tabPanes[TAB_TERM].setVisibility(View.GONE);
        tabPanes[TAB_LOG].setVisibility(View.GONE);

        for (View pane : tabPanes) {
            viewport.addView(pane, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        shell.addView(viewport, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        navBar = new PorcelainNavBar(this);
        navBar.setOnTabSelectedListener(this::onSwitchTab);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60));
        nlp.bottomMargin = dp(8);
        shell.addView(navBar, nlp);

        rootOverlayHost.addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        rootOverlayHost.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            shell.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        // Floating dark-ink toast pill
        toastPill = new TextView(this);
        toastPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        toastPill.setTextColor(PorcelainTheme.INK_ON_DARK);
        toastPill.setBackground(PorcelainTheme.pill(this, PorcelainTheme.INK_PRIMARY, 0));
        toastPill.setPadding(dp(18), dp(8), dp(18), dp(8));
        toastPill.setElevation(dpF(8));
        toastPill.setAlpha(0f);
        toastPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tlp.bottomMargin = dp(76);
        rootOverlayHost.addView(toastPill, tlp);

        initSheets();

        rootOverlayHost.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            if ((r - l) != (or2 - ol) || (b - t) != (ob - ot)) {
                updateResponsiveHomeLayout();
            }
        });

        SpatialTouch.suppressDefaultHighlight(rootOverlayHost);
        setContentView(rootOverlayHost);
        homePane.playEntranceAnimation();
    }

    private void initSheets() {
        sheet = new PorcelainSheet(this, rootOverlayHost);
        wirelessAdbSheet = new WirelessAdbSheet(this, rootOverlayHost, new WirelessAdbSheet.Callbacks() {
            @Override
            public boolean isShizukuAlive() {
                return shizuku != null && shizuku.binderAlive();
            }

            @Override
            public void onShizukuStarted() {
                refreshStatus();
                if (onboardingSheet != null && onboardingSheet.isShowing()) {
                    onboardingSheet.refreshFromCallbacks(true);
                }
            }

            @Override
            public void onCopyDesktopCommand() {
                copyText("adb 启动命令", OnboardingSheet.CMD_ADB_START);
            }

            @Override
            public void onToast(String message) {
                showToast(message);
            }
        });
        onboardingSheet = new OnboardingSheet(this, rootOverlayHost, new OnboardingSheet.Callbacks() {
            @Override
            public OnboardingSheet.LiveState queryLiveState() {
                return queryOnboardingLiveState();
            }

            @Override
            public void onInstallShizuku() {
                installShizukuFromAsset();
            }

            @Override
            public void onOpenWirelessStart() {
                showWirelessAdbSheet();
            }

            @Override
            public void onCopyCommand(String label, String command) {
                copyText(label, command);
            }

            @Override
            public void onRequestPermission() {
                requestShizukuPermission();
            }

            @Override
            public void onTriggerEnable() {
                loadKernelSu();
            }

            @Override
            public void onOpenTerminal() {
                navBar.selectTab(TAB_TERM, true);
            }

            @Override
            public void onOpenKsuManager() {
                openKsuManager();
            }

            @Override
            public void onRequestReboot() {
                confirmReboot();
            }

            @Override
            public void onDismissed(boolean completed) {
                markOnboardingSeen();
            }
        });
        updateSheet = new UpdateSheet(this, rootOverlayHost, new UpdateSheet.Callbacks() {
            @Override
            public ShizukuShell getShizukuShell() {
                return shizuku;
            }

            @Override
            public void onCheckCompleted(UpdateController.CheckResult result) {
                lastUpdateCheck = result;
                renderUpdateBadge();
            }

            @Override
            public void onLog(String message, int level) {
                appendLog(message, level);
            }

            @Override
            public void onToast(String message) {
                showToast(message);
            }
        });
    }

    private View buildHeader() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(24), dp(20), dp(22), dp(8));
        SpatialTouch.disableClipping(bar);

        // Left: Status dot + PicoBox brand (tap to open full telemetry sheet)
        LinearLayout brandBtn = new LinearLayout(this);
        brandBtn.setOrientation(LinearLayout.HORIZONTAL);
        brandBtn.setGravity(Gravity.CENTER_VERTICAL);
        brandBtn.setMinimumHeight(dp(46));
        brandBtn.setPadding(dp(10), dp(8), dp(14), dp(8));
        brandBtn.setBackground(PorcelainTheme.roundedRect(this, Color.TRANSPARENT, 0, 14f));
        brandBtn.setClickable(true);
        SpatialTouch.bind(brandBtn, 1.04f, 0.95f);
        brandBtn.setOnClickListener(v -> showDeviceInfoSheet());

        headerDot = new View(this);
        headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dlp.rightMargin = dp(9);
        brandBtn.addView(headerDot, dlp);

        TextView brand = new TextView(this);
        brand.setText("PicoBox");
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        brand.setTypeface(PorcelainTheme.SANS_BOLD);
        brand.setTextColor(PorcelainTheme.INK_PRIMARY);
        brandBtn.addView(brand);

        bar.addView(brandBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        // Update available pill (visible only when a newer release is detected)
        updateBadgePill = new TextView(this);
        updateBadgePill.setText("↑ 新版本");
        updateBadgePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        updateBadgePill.setTypeface(PorcelainTheme.SANS_BOLD);
        updateBadgePill.setTextColor(PorcelainTheme.JADE_DARK);
        updateBadgePill.setGravity(Gravity.CENTER);
        updateBadgePill.setMinHeight(dp(44));
        updateBadgePill.setBackground(PorcelainTheme.pill(
                this, PorcelainTheme.JADE_TINT_BOT, PorcelainTheme.JADE_BORDER));
        updateBadgePill.setPadding(dp(14), dp(8), dp(14), dp(8));
        updateBadgePill.setClickable(true);
        updateBadgePill.setVisibility(View.GONE);
        SpatialTouch.bind(updateBadgePill);
        updateBadgePill.setOnClickListener(v -> showUpdateSheet());
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.rightMargin = dp(8);
        bar.addView(updateBadgePill, ulp);

        // Device pill (also opens telemetry sheet)
        TextView devChip = new TextView(this);
        devChip.setText(Build.MODEL != null && !Build.MODEL.isEmpty() ? Build.MODEL : "B3110");
        devChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        devChip.setTypeface(PorcelainTheme.MONO_REGULAR);
        devChip.setTextColor(PorcelainTheme.INK_SECONDARY);
        devChip.setGravity(Gravity.CENTER);
        devChip.setMinHeight(dp(44));
        devChip.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_HOVER, 0));
        devChip.setPadding(dp(14), dp(8), dp(14), dp(8));
        devChip.setClickable(true);
        SpatialTouch.bind(devChip);
        devChip.setOnClickListener(v -> showDeviceInfoSheet());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = dp(10);
        bar.addView(devChip, clp);

        // Top-right ⋯ Utilities button (48x48dp gaze-friendly target)
        TextView moreBtn = new TextView(this);
        moreBtn.setText("⋯");
        moreBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        moreBtn.setTypeface(PorcelainTheme.SANS_BOLD);
        moreBtn.setTextColor(PorcelainTheme.INK_PRIMARY);
        moreBtn.setGravity(Gravity.CENTER);
        moreBtn.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_HOVER, 0));
        moreBtn.setClickable(true);
        SpatialTouch.bind(moreBtn, 1.07f, 0.93f);
        moreBtn.setOnClickListener(v -> showToolsSheet());
        bar.addView(moreBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));

        return bar;
    }

    private void updateResponsiveHomeLayout() {
        if (rootOverlayHost != null && homePane != null) {
            homePane.updateResponsiveLayout(rootOverlayHost.getWidth(), rootOverlayHost.getHeight());
        }
    }

    private void onSwitchTab(int index) {
        if (index < 0 || index >= tabPanes.length) {
            return;
        }
        int prev = currentTabIndex;
        currentTabIndex = index;
        if (prev == index) {
            syncBackCallback();
            return;
        }
        int direction = index > prev ? 1 : -1;
        for (int i = 0; i < tabPanes.length; i++) {
            if (i != prev && i != index) {
                tabPanes[i].animate().cancel();
                tabPanes[i].setVisibility(View.GONE);
                tabPanes[i].setTranslationX(0f);
                tabPanes[i].setAlpha(1f);
            }
        }
        SpatialTouch.switchPane(tabPanes[prev], tabPanes[index], direction);
        syncBackCallback();
    }

    // --------------------------------------------------------- state rendering

    private void renderHomeState() {
        if (homePane == null) {
            return;
        }
        if (onboardingSheet != null && onboardingSheet.isShowing()) {
            onboardingSheet.refreshFromCallbacks(false);
        }
        boolean shizukuBound = shizuku != null && shizuku.isBound();
        boolean isBusy = busy.get();

        if (terminalPane != null) {
            terminalPane.setPrivilegeState(status.ksuActive, status.pbdAlive);
            terminalPane.setBusy(isBusy);
        }

        if (isBusy) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
            startHeaderDotPulse();
            homePane.renderRunning(runningSub);
            return;
        }
        stopHeaderDotPulse();

        if (!status.profileOk) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.CARMINE));
            homePane.renderMismatch();
            return;
        }

        if (!shizukuBound) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.INK_FAINT));
            boolean installed = shizuku != null && shizuku.shizukuInstalled();
            boolean alive = installed && shizuku.binderAlive();
            boolean granted = alive && shizuku.hasPermission();
            homePane.renderOffline(installed, alive, granted);
            return;
        }

        if (status.ksuActive) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
            homePane.renderKsuActive(status.ksuMgrVersion, status.gmsMounted, status.gmsStaged);
            return;
        }

        if (status.pbdAlive) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
            homePane.renderTempRootActive(status.pbdInfo);
            return;
        }

        if (status.parkedCurrentBoot) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.AMBER));
            homePane.renderParked();
            return;
        }

        headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
        homePane.renderReady();
    }

    private void startHeaderDotPulse() {
        if (headerDot == null) {
            return;
        }
        if (headerDotPulse != null && headerDotPulse.isRunning()) {
            return;
        }
        headerDotPulse = ObjectAnimator.ofPropertyValuesHolder(
                headerDot,
                PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.30f),
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.22f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.22f));
        headerDotPulse.setDuration(720L);
        headerDotPulse.setRepeatCount(ValueAnimator.INFINITE);
        headerDotPulse.setRepeatMode(ValueAnimator.REVERSE);
        headerDotPulse.start();
    }

    private void stopHeaderDotPulse() {
        if (headerDotPulse != null) {
            headerDotPulse.cancel();
            headerDotPulse = null;
        }
        if (headerDot != null) {
            headerDot.setAlpha(1f);
            headerDot.setScaleX(1f);
            headerDot.setScaleY(1f);
        }
    }

    private void onDialClicked(CeramicDialView.DialState ds) {
        switch (ds) {
            case READY:
                loadKernelSu();
                break;
            case KSU_ACTIVE:
            case TEMP_ROOT_ACTIVE:
                navBar.selectTab(TAB_TERM, true);
                break;
            case OFFLINE:
                handleOfflineOneTap();
                break;
            case PARKED:
                confirmReboot();
                break;
            default:
                break;
        }
    }

    private void handleOfflineOneTap() {
        if (!shizuku.shizukuInstalled()) {
            installShizukuFromAsset();
        } else if (!shizuku.binderAlive()) {
            showWirelessAdbSheet();
        } else if (!shizuku.hasPermission()) {
            requestShizukuPermission();
        } else {
            shizuku.ensureBoundAsync();
            showToast("正在连接 Shizuku…");
            refreshStatus();
        }
    }

    // -------------------------------------------------------- sheets & modals

    private void showDeviceInfoSheet() {
        List<PorcelainSheet.RowItem> rows = new ArrayList<>();
        rows.add(new PorcelainSheet.RowItem("PicoBox", UpdateController.currentVersionDisplay(this), 0));
        rows.add(new PorcelainSheet.RowItem("更新通道",
                UpdateController.channelDisplayName(UpdateController.getSelectedChannel(this)),
                PorcelainTheme.JADE_DARK));
        rows.add(new PorcelainSheet.RowItem("设备", Build.MODEL + " / " + Build.DEVICE, 0));
        String sys = "Android " + Build.VERSION.RELEASE
                + (status.buildIncremental.isEmpty() ? "" : " · " + status.buildIncremental);
        rows.add(new PorcelainSheet.RowItem("系统", sys, 0));
        rows.add(new PorcelainSheet.RowItem("内核", status.kernelRelease, 0));
        rows.add(new PorcelainSheet.RowItem("Profile",
                status.profileOk ? "✓ 匹配" : "✗ 不匹配",
                status.profileOk ? PorcelainTheme.JADE : PorcelainTheme.CARMINE));
        rows.add(new PorcelainSheet.RowItem("Shizuku", shizukuStateText(),
                (shizuku != null && shizuku.isBound()) ? PorcelainTheme.JADE : PorcelainTheme.INK_SECONDARY));
        if (status.pbdAlive) {
            rows.add(new PorcelainSheet.RowItem("临时 Root",
                    "✓ 已启用 (" + status.pbdInfo + ")", PorcelainTheme.JADE));
        }
        rows.add(new PorcelainSheet.RowItem("KernelSU",
                status.ksuActive ? "✓ 已加载 (su)" : "未加载",
                status.ksuActive ? PorcelainTheme.JADE : PorcelainTheme.INK_MUTED));
        String gmsLabel = status.gmsMounted
                ? ("✓ 已启用" + (status.gmsVersion.isEmpty() ? "" : " (" + status.gmsVersion + ")"))
                : (status.gmsStaged ? "已缓存（待启用）" : "未安装");
        rows.add(new PorcelainSheet.RowItem("Google 框架", gmsLabel,
                status.gmsMounted ? PorcelainTheme.JADE : PorcelainTheme.INK_SECONDARY));
        if (!status.ksuMgrVersion.isEmpty()) {
            rows.add(new PorcelainSheet.RowItem("KSU 管理器", status.ksuMgrVersion, 0));
        }
        if (!status.selinuxMode.isEmpty()) {
            rows.add(new PorcelainSheet.RowItem("SELinux", status.selinuxMode, 0));
        }
        rows.add(new PorcelainSheet.RowItem("PARKED",
                status.parkedCurrentBoot ? ((status.pbdAlive || status.ksuActive) ? "有（已激活，正常）" : "有（需重启）") : "无",
                (status.parkedCurrentBoot && !status.pbdAlive && !status.ksuActive)
                        ? PorcelainTheme.AMBER : PorcelainTheme.INK_SECONDARY));

        sheet.showInfoSheet("设备与环境", rows);
    }

    private void showToolsSheet() {
        List<PorcelainSheet.ActionItem> items = new ArrayList<>();
        boolean hasUpdate = lastUpdateCheck != null
                && lastUpdateCheck.status == UpdateController.CheckStatus.UPDATE_AVAILABLE
                && lastUpdateCheck.release != null;
        String chName = UpdateController.channelDisplayName(UpdateController.getSelectedChannel(this));
        String updateSub = hasUpdate
                ? ("发现新" + chName + " v" + lastUpdateCheck.release.versionName + " · 点击立即更新")
                : ("当前 v" + UpdateController.getLocalVersionName(this) + " · 通道：" + chName + "（支持稳定版 / 最新版）");
        items.add(new PorcelainSheet.ActionItem(
                hasUpdate ? "应用更新（发现新版本）" : "检查更新与通道",
                updateSub,
                hasUpdate ? PorcelainTheme.JADE : 0,
                this::showUpdateSheet));
        items.add(new PorcelainSheet.ActionItem(
                "使用引导", "查看工作原理、Shizuku 准备步骤与提权模式说明",
                PorcelainTheme.JADE_DARK, this::showOnboarding));
        items.add(new PorcelainSheet.ActionItem(
                "刷新状态", "重新检测 Shizuku、pbd、KernelSU 与 PARKED",
                0, () -> {
                    refreshStatus();
                    showToast("已刷新状态");
                }));
        items.add(new PorcelainSheet.ActionItem(
                "重新部署载荷", "手动同步 payload 到 /data/local/tmp/cve99491",
                0, this::deployPayload));
        items.add(new PorcelainSheet.ActionItem(
                "Shizuku 通道管理", "安装内置 APK、复制 adb 启动命令或请求授权",
                0, this::showShizukuSheet));
        items.add(new PorcelainSheet.ActionItem(
                "Google 框架 (GMS)",
                status.gmsMounted ? "已启用 · 管理权限、打开 Play 商店或卸载挂载"
                        : (status.gmsStaged ? "本地镜像已缓存 · 点击一键挂载并软重启"
                        : (status.ksuActive ? "一键下载并安装 MindTheGapps 16.0（免脚本）"
                        : "需先一键启用 KernelSU")),
                PorcelainTheme.JADE, this::showGmsSheet));
        items.add(new PorcelainSheet.ActionItem(
                "仅安装 KernelSU 管理器",
                status.ksuMgrVersion.isEmpty() ? "安装内置管理器 APK" : "当前已安装 " + status.ksuMgrVersion,
                0, this::installKsuManager));
        if (status.pbdAlive) {
            items.add(new PorcelainSheet.ActionItem(
                    "停止临时 Root 守护进程", "停止 pbd（需重启后才能再次触发 exploit）",
                    PorcelainTheme.AMBER_DARK, this::stopRoot));
        } else if (status.profileOk && !status.ksuActive && shizuku != null && shizuku.isBound()) {
            items.add(new PorcelainSheet.ActionItem(
                    "备用：仅启用临时 Root (pbd)", "不安装 KernelSU 管理器，仅启动轻量守护进程",
                    PorcelainTheme.INK_SECONDARY, this::oneTapRoot));
        }
        items.add(new PorcelainSheet.ActionItem(
                "清除 PARKED 标记", "仅对旧 boot 残留有效（需二次确认）",
                PorcelainTheme.AMBER_DARK, this::confirmClearParked));
        items.add(new PorcelainSheet.ActionItem(
                "重启设备", "清除内存态提权并恢复干净状态",
                PorcelainTheme.CARMINE, this::confirmReboot));

        sheet.showActionSheet("维护与工具", items);
    }

    private void showShizukuSheet() {
        List<PorcelainSheet.ActionItem> items = new ArrayList<>();
        items.add(new PorcelainSheet.ActionItem(
                "无线调试启动 Shizuku", "头显内免电脑配对并直接启动服务",
                PorcelainTheme.JADE, this::showWirelessAdbSheet));
        items.add(new PorcelainSheet.ActionItem(
                "复制 adb 启动命令", "连接电脑开启 USB 调试后在终端运行（每次开机一次）",
                PorcelainTheme.JADE_DARK,
                () -> copyText("adb 启动命令", OnboardingSheet.CMD_ADB_START)));
        items.add(new PorcelainSheet.ActionItem(
                "安装内置 Shizuku", shizuku.shizukuInstalled() ? "已安装" : "从内置资产安装 Shizuku APK",
                0, this::installShizukuFromAsset));
        items.add(new PorcelainSheet.ActionItem(
                "请求 Shizuku 授权", "在 Shizuku 弹窗中允许 PicoBox 使用 shell 通道",
                PorcelainTheme.JADE, this::requestShizukuPermission));
        sheet.showActionSheet("Shizuku 执行通道", items);
    }

    private void onGmsPrimaryClicked() {
        if (status.gmsMounted) {
            openPlayStore();
        } else {
            confirmEnableGms();
        }
    }

    private void showGmsSheet() {
        List<PorcelainSheet.ActionItem> items = new ArrayList<>();
        if (!status.ksuActive) {
            items.add(new PorcelainSheet.ActionItem(
                    "需先启用 KernelSU", "Google 框架依赖 KernelSU 全局挂载，请先回到主控点「一键启用」",
                    PorcelainTheme.AMBER_DARK, () -> {}));
            sheet.showActionSheet("Google 框架 (GMS)", items);
            return;
        }
        if (status.gmsMounted) {
            items.add(new PorcelainSheet.ActionItem(
                    "打开 Google Play 商店", "直接进入已挂载的 Play 商店",
                    PorcelainTheme.JADE, this::openPlayStore));
            items.add(new PorcelainSheet.ActionItem(
                    "补授 GMS 运行时权限", "授予蓝牙扫描/相机/定位等权限（修复通行密钥扫码等，无需重启）",
                    PorcelainTheme.JADE_DARK, this::grantGmsPermissions));
            items.add(new PorcelainSheet.ActionItem(
                    "登录卡在「正在核对信息」？", "登录新 Google 账号卡住时，需先在系统设置中关闭设备 PIN 锁屏",
                    PorcelainTheme.AMBER_DARK, this::showGmsPinTip));
            items.add(new PorcelainSheet.ActionItem(
                    "卸载本次挂载", "取消 /product 绑定挂载（彻底恢复原厂建议重启设备）",
                    PorcelainTheme.INK_SECONDARY, this::disableGmsMounts));
        } else if (status.gmsStaged) {
            items.add(new PorcelainSheet.ActionItem(
                    "一键启用 Google 框架", "命中本地镜像 · 挂载 + 软重启框架约 15 秒，完成后自动打开 Play 商店",
                    PorcelainTheme.JADE, this::confirmEnableGms));
        } else {
            items.add(new PorcelainSheet.ActionItem(
                    "一键下载并安装 Google 框架", "下载 MindTheGapps 16.0（约 500 MB）→ 镜像 /product → 软重启（免电脑脚本）",
                    PorcelainTheme.JADE, this::confirmEnableGms));
        }
        if (status.gmsStaged || status.gmsMounted) {
            items.add(new PorcelainSheet.ActionItem(
                    "清理本地 GMS 缓存", "删除 /data/local/gms（释放约 640 MB，下次需重新下载）",
                    PorcelainTheme.CARMINE, this::confirmCleanGmsCache));
        }
        sheet.showActionSheet("Google 框架 (GMS)", items);
    }

    private void confirmEnableGms() {
        String title = status.gmsStaged ? "启用 Google 框架？" : "下载并安装 Google 框架？";
        String body = status.gmsStaged
                ? "将从本地缓存镜像挂载到 /product 并执行框架软重启（约 15 秒，屏幕会短暂闪动后自动打开 Play 商店）。\n不写系统分区，重启设备自动恢复干净状态。\n\n提示：若登录新 Google 账号卡在「正在核对信息」，请先关闭设备 PIN 锁屏。"
                : "首次安装会从 GitHub 下载官方 Android 16 MindTheGapps（约 500 MB，需头显可访问 GitHub），构建 /product 镜像并执行框架软重启。\n本地缓存后，以后每次重启仅需 15 秒一键启用。\n\n提示：若登录新 Google 账号卡在「正在核对信息」，请先关闭设备 PIN 锁屏。";
        sheet.showConfirm(
                title,
                body,
                status.gmsStaged ? "立即启用" : "开始安装",
                PorcelainTheme.JADE,
                this::installOrEnableGms);
    }

    private void showGmsPinTip() {
        sheet.showConfirm(
                "登录卡在「正在核对信息」？",
                "在 PICO OS 6 上，若头显设置了设备 PIN 锁屏，添加新 Google 账号时会在「正在核对信息」阶段拉起锁屏凭据校验而卡住。\n\n请先在系统设置中关闭设备 PIN 锁屏，完成登录后再按需重新开启。",
                "打开系统设置",
                PorcelainTheme.JADE,
                this::openSystemSettings);
    }

    private void confirmCleanGmsCache() {
        sheet.showConfirm(
                "清理本地 GMS 缓存？",
                "会卸载当前挂载并删除 /data/local/gms（约 640 MB），不影响原厂系统分区；下次启用需要重新下载。",
                "确认清理",
                PorcelainTheme.CARMINE,
                this::cleanGmsCache);
    }

    private void showWirelessAdbSheet() {
        if (sheet != null && sheet.isShowing()) {
            sheet.dismiss();
        }
        if (wirelessAdbSheet != null) {
            wirelessAdbSheet.show();
        }
    }

    private void showUpdateSheet() {
        if (sheet != null && sheet.isShowing()) {
            sheet.dismiss();
        }
        if (updateSheet != null) {
            updateSheet.show(lastUpdateCheck);
        }
    }

    private void checkForUpdatesSilently() {
        final String channel = UpdateController.getSelectedChannel(this);
        updateCheckWorker.execute(() -> {
            try {
                UpdateController.CheckResult res = UpdateController.checkUpdate(this, channel);
                ui.post(() -> {
                    lastUpdateCheck = res;
                    renderUpdateBadge();
                    if (res.status == UpdateController.CheckStatus.UPDATE_AVAILABLE && res.release != null) {
                        appendLog("发现新" + UpdateController.channelDisplayName(channel)
                                + "：v" + res.release.versionName + "（可点击右上角「↑ 新版本」升级）", 1);
                    }
                });
            } catch (Throwable t) {
                Log.d(TAG, "silent update check skipped: " + t.getMessage());
            }
        });
    }

    private void renderUpdateBadge() {
        if (updateBadgePill == null) {
            return;
        }
        String selectedCh = UpdateController.getSelectedChannel(this);
        boolean show = lastUpdateCheck != null
                && selectedCh.equals(lastUpdateCheck.requestedChannel)
                && lastUpdateCheck.status == UpdateController.CheckStatus.UPDATE_AVAILABLE
                && lastUpdateCheck.release != null;
        if (show) {
            updateBadgePill.setText("↑ 新版本");
            if (updateBadgePill.getVisibility() != View.VISIBLE) {
                updateBadgePill.setAlpha(0f);
                updateBadgePill.setVisibility(View.VISIBLE);
                updateBadgePill.animate().alpha(1f).setDuration(220).start();
            }
        } else {
            updateBadgePill.setVisibility(View.GONE);
        }
    }

    private boolean shouldShowFirstRunOnboarding() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        return !prefs.getBoolean(KEY_ONBOARDING_DONE, false);
    }

    private void markOnboardingSeen() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ONBOARDING_DONE, true)
                .apply();
    }

    private OnboardingSheet.LiveState queryOnboardingLiveState() {
        boolean installed = shizuku != null && shizuku.shizukuInstalled();
        boolean alive = installed && shizuku.binderAlive();
        boolean granted = alive && shizuku.hasPermission();
        boolean bound = granted && shizuku.isBound();
        if (granted && !bound) {
            shizuku.ensureBoundAsync();
        }
        return new OnboardingSheet.LiveState(
                installed, alive, granted, bound,
                status.profileOk, busy.get(), ksuMode, status.ksuActive, status.pbdAlive,
                status.parkedCurrentBoot, !status.ksuMgrVersion.isEmpty());
    }

    private void showOnboarding() {
        if (sheet != null && sheet.isShowing()) {
            sheet.dismiss();
        }
        if (onboardingSheet != null) {
            onboardingSheet.show();
        }
    }

    private void copyText(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            showToast("已复制" + label);
        } catch (Throwable t) {
            showToast("复制失败: " + t.getMessage());
        }
    }

    private void confirmReboot() {
        sheet.showConfirm(
                "重启设备？",
                "重启后提权状态会全部清除，设备恢复干净状态；下次开机后需重新启动 Shizuku 服务。",
                "确认重启",
                PorcelainTheme.CARMINE,
                this::rebootDevice);
    }

    private void confirmClearParked() {
        sheet.showConfirm(
                "清除 PARKED 标记？",
                "仅在残留「上一次开机」的旧标记时有效；若本次开机已尝试失败，强行清除后再次执行仍可能失败或触发重启。",
                "确认清除",
                PorcelainTheme.AMBER,
                this::clearParked);
    }

    // -------------------------------------------------------- toast & logs

    private void showToast(String msg) {
        ui.post(() -> {
            if (hideToastTask != null) {
                ui.removeCallbacks(hideToastTask);
            }
            toastPill.setText(msg);
            toastPill.setVisibility(View.VISIBLE);
            toastPill.bringToFront();
            toastPill.animate().cancel();
            toastPill.setTranslationY(dpF(10));
            toastPill.setScaleX(0.96f);
            toastPill.setScaleY(0.96f);
            toastPill.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(210)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .start();
            hideToastTask = () -> toastPill.animate()
                    .alpha(0f)
                    .translationY(dpF(8))
                    .scaleX(0.97f)
                    .scaleY(0.97f)
                    .setDuration(190)
                    .withEndAction(() -> toastPill.setVisibility(View.GONE))
                    .start();
            ui.postDelayed(hideToastTask, 2300);
        });
    }

    /** level: 1=ok, -1=error, 0=info */
    private void appendLog(String msg, int level) {
        if (msg == null) {
            return;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(() -> appendLog(msg, level));
            return;
        }
        if (logPane != null) {
            logPane.append(msg, level);
        }
        if (navBar != null && navBar.getSelectedIndex() != TAB_LOG) {
            navBar.setLogUnread(true);
        }
        Log.i(TAG, msg);
    }

    // --------------------------------------------------------- async runners

    private void runAsync(String label, String dialSub, Task task, Runnable onSuccessToast) {
        if (!busy.compareAndSet(false, true)) {
            showToast("上一个操作仍在运行，请稍候");
            return;
        }
        if (!shizuku.shizukuInstalled()) {
            busy.set(false);
            appendLog("✘ " + shellHint(), -1);
            showToast("Shizuku 未安装");
            return;
        }
        runningSub = dialSub;
        renderHomeState();
        appendLog("▶ " + label + " …", 0);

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
                    appendLog(r, 0);
                }
                if (e != null) {
                    appendLog("✘ " + label + " 失败:\n" + e, -1);
                    showToast(label + " 失败: " + e.split("\n")[0]);
                } else {
                    appendLog("✔ " + label + " 完成", 1);
                    if (onSuccessToast != null) {
                        onSuccessToast.run();
                    }
                }
                refreshStatus();
            });
        });
    }

    private void runPlainAsync(String label, String dialSub, Task task) {
        if (!busy.compareAndSet(false, true)) {
            showToast("上一个操作仍在运行，请稍候");
            return;
        }
        runningSub = dialSub;
        renderHomeState();
        appendLog("▶ " + label + " …", 0);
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
                    appendLog(r, 0);
                }
                if (e != null) {
                    appendLog("✘ " + label + " 失败:\n" + e, -1);
                    showToast(label + " 失败");
                } else {
                    appendLog("✔ " + label + " 完成", 1);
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
            why.append("\n→ 请先安装内置 Shizuku。");
        } else if (!shizuku.binderAlive()) {
            why.append("\n→ Shizuku 已安装但服务未运行：可通过无线调试或电脑 adb 启动（每次开机一次）。");
        } else if (!shizuku.hasPermission()) {
            why.append("\n→ PicoBox 未被 Shizuku 授权：请点击授予权限并在弹窗中允许。");
        }
        return why.toString();
    }

    // --------------------------------------------------------------- actions

    private void deployPayload() {
        runAsync("部署载荷到 /data/local/tmp/cve99491", "正在部署载荷…", () -> {
            Deploy.Result r = Deploy.deploy(this, shizuku, false);
            if (r.error != null) {
                throw new IllegalStateException(r.error);
            }
            return r.log;
        }, () -> showToast("载荷部署完成"));
    }

    private void oneTapRoot() {
        runAsync("一键临时 Root", "正在启用临时 Root…", () -> {
            Deploy.Result r = Deploy.deploy(this, shizuku, false);
            if (r.error != null) {
                throw new IllegalStateException(r.error);
            }
            String out = RootController.startDaemon(this, shizuku);
            if (!RootController.isDaemonAlive(shizuku)) {
                throw new IllegalStateException("Root daemon 未启动。exploit 输出:\n" + out);
            }
            return r.log + "\n" + out;
        }, () -> showToast("临时 Root 已启用"));
    }

    private void stopRoot() {
        runAsync("停止临时 Root daemon", "正在停止 pbd…",
                () -> RootController.stopDaemon(shizuku),
                () -> showToast("已停止临时 Root"));
    }

    private void clearParked() {
        runAsync("清除 PARKED 标记", "正在清除标记…",
                () -> RootController.clearParked(shizuku),
                () -> showToast("已清除 PARKED 标记"));
    }

    private void rebootDevice() {
        runAsync("重启设备", "正在发送重启指令…", () -> {
            String out = shizuku.exec("reboot", 10);
            return "重启指令已发送。" + out;
        }, () -> showToast("已发送重启指令"));
    }

    private void runCommand(final String cmd) {
        if (cmd == null || cmd.isEmpty()) {
            showToast("请输入命令");
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            showToast("上一个操作仍在运行，请稍候");
            return;
        }
        runningSub = "执行命令中…";
        renderHomeState();
        appendLog("▶ Root 命令: " + cmd + " …", 0);

        worker.execute(() -> {
            String result = null;
            String error = null;
            try {
                if (!shizuku.ensureBound(20000)) {
                    throw new IllegalStateException(shellHint());
                }
                result = RootController.execRoot(shizuku, cmd);
            } catch (Throwable t) {
                error = t.getMessage() != null ? t.getMessage() : t.toString();
            }
            final String r = result;
            final String e = error;
            ui.post(() -> {
                busy.set(false);
                if (e != null) {
                    if (terminalPane != null) {
                        terminalPane.appendResult(cmd, e, true);
                    }
                    appendLog("✘ Root 命令: " + cmd + " 失败:\n" + e, -1);
                } else {
                    if (terminalPane != null) {
                        terminalPane.appendResult(cmd, r, false);
                    }
                    if (r != null && !r.trim().isEmpty()) {
                        appendLog(r, 0);
                    }
                    appendLog("✔ Root 命令: " + cmd + " 完成", 1);
                }
                refreshStatus();
            });
        });
    }

    private void installKsuManager() {
        runAsync("安装 KernelSU 管理器", "正在安装管理器…", () -> {
            Deploy.Result r = Deploy.deploy(this, shizuku, false);
            if (r.error != null) {
                throw new IllegalStateException(r.error);
            }
            return KsuController.installManager(shizuku);
        }, () -> showToast("KernelSU 管理器已就绪"));
    }

    private void loadKernelSu() {
        runAsync("加载 KernelSU（late-load）", "正在加载 KernelSU…", () -> {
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
        }, () -> showToast("KernelSU 已激活"));
    }

    private void openKsuManager() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(KsuController.MANAGER_PACKAGE);
            if (launch == null) {
                showToast("未找到 KernelSU 管理器");
                return;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
        } catch (Throwable t) {
            showToast("打开管理器失败: " + t.getMessage());
        }
    }

    private void openPlayStore() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(GmsController.PLAY_PKG);
            if (launch == null) {
                showToast("未找到 Google Play 商店，请先启用 Google 框架");
                return;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
        } catch (Throwable t) {
            showToast("打开 Play 商店失败: " + t.getMessage());
        }
    }

    private void installOrEnableGms() {
        final boolean wasMounted = status.gmsMounted;
        String label = status.gmsStaged ? "启用 Google 框架" : "安装并启用 Google 框架";
        runAsync(label, status.gmsStaged ? "正在挂载 Google 框架…" : "准备下载 MindTheGapps…", () ->
                GmsController.installAndEnable(this, shizuku, (sub, line) -> {
                    if (sub != null) {
                        ui.post(() -> {
                            runningSub = sub;
                            if (busy.get() && homePane != null) {
                                homePane.setRunningSubtitle(sub);
                            }
                        });
                    }
                    if (line != null) {
                        appendLog(line, 0);
                    }
                }),
                () -> showToast(wasMounted
                        ? "GMS 权限与策略已刷新"
                        : "已触发框架软重启，约 15 秒后自动打开 Play 商店"));
    }

    private void grantGmsPermissions() {
        runAsync("补授 GMS 运行时权限", "正在授予 GMS 权限…", () -> {
            GmsController.applySepolicyAndFlush(shizuku);
            return GmsController.grantPermissions(shizuku);
        }, () -> showToast("GMS 权限与策略已刷新"));
    }

    private void openSystemSettings() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage("com.picovr.settings");
            if (launch == null) {
                launch = new Intent(Settings.ACTION_SECURITY_SETTINGS);
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
        } catch (Throwable t) {
            try {
                Intent fallback = new Intent(Settings.ACTION_SETTINGS);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(fallback);
            } catch (Throwable t2) {
                showToast("无法打开系统设置: " + t2.getMessage());
            }
        }
    }

    private void disableGmsMounts() {
        runAsync("卸载 GMS 挂载", "正在卸载挂载…",
                () -> GmsController.disableMounts(shizuku),
                () -> showToast("已卸载 GMS 挂载"));
    }

    private void cleanGmsCache() {
        runAsync("清理本地 GMS 缓存", "正在清理 /data/local/gms…",
                () -> GmsController.cleanCache(this, shizuku),
                () -> showToast("已清理 GMS 缓存"));
    }

    private void requestShizukuPermission() {
        if (!shizuku.shizukuInstalled()) {
            showToast("尚未安装 Shizuku");
            return;
        }
        if (!shizuku.binderAlive()) {
            appendLog("Shizuku 服务未运行，请先通过无线调试或电脑 adb 启动服务。", -1);
            showToast("请先启动 Shizuku 服务");
            return;
        }
        shizuku.requestPermission();
        appendLog("已请求 Shizuku 授权；请在弹出的 Shizuku 界面中允许 PicoBox。", 0);
        showToast("请在弹窗中允许 Shizuku 授权");
    }

    private void installShizukuFromAsset() {
        if (shizuku.shizukuInstalled()) {
            appendLog("Shizuku 已安装。", 0);
            showToast("Shizuku 已安装");
            return;
        }
        runPlainAsync("安装 Shizuku", "正在安装 Shizuku…", () -> {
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
                    return "[+] Shizuku 安装成功。可通过无线调试或电脑 adb 启动 Shizuku 服务。";
                }
                Thread.sleep(1000);
            }
            return "[?] 等待安装确认超时：请确认设备上的安装弹窗。";
        });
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
        appendLog("已提交安装请求（如出现系统确认弹窗，请允许）。", 0);
    }

    // --------------------------------------------------------------- status

    private void refreshStatus() {
        final int seq = ++statusSeq;
        final DeviceStatusProbe.Snapshot local = DeviceStatusProbe.localOnly(this);

        if (shizuku == null || !shizuku.isBound()) {
            status = local;
            renderHomeState();
            return;
        }
        status = new DeviceStatusProbe.Snapshot(
                local.profileRelease, local.kernelRelease, local.profileOk,
                status.buildIncremental, status.pbdAlive, status.pbdInfo,
                status.ksuActive, status.ksuMgrVersion, status.selinuxMode,
                status.parkedCurrentBoot, status.gmsMounted, status.gmsStaged, status.gmsVersion);
        renderHomeState();

        statusWorker.execute(() -> {
            DeviceStatusProbe.Snapshot probed = DeviceStatusProbe.probeRemote(local, shizuku);
            ui.post(() -> {
                if (seq != statusSeq) {
                    return;
                }
                status = probed;
                renderHomeState();
            });
        });
    }

    private String shizukuStateText() {
        if (shizuku == null || !shizuku.shizukuInstalled()) {
            return "未安装";
        }
        if (!shizuku.binderAlive()) {
            return "未运行（需无线调试或 adb 启动）";
        }
        if (!shizuku.hasPermission()) {
            return "已运行 · 未授权";
        }
        if (!shizuku.isBound()) {
            return "绑定中…";
        }
        return "v" + shizuku.shizukuVersion() + " · uid=" + shizuku.serviceUid();
    }

    private int dp(float v) {
        return PorcelainTheme.dp(this, v);
    }

    private float dpF(float v) {
        return PorcelainTheme.dpF(this, v);
    }
}
