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
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.dounx.picobox.ui.CeramicDialView;
import com.dounx.picobox.ui.OnboardingSheet;
import com.dounx.picobox.ui.PorcelainNavBar;
import com.dounx.picobox.ui.PorcelainSheet;
import com.dounx.picobox.ui.PorcelainTheme;
import com.dounx.picobox.ui.SetupChecklistView;
import com.dounx.picobox.ui.SpatialTouch;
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
 * PicoBox — Warm Porcelain spatial temporary-root & KernelSU toolbox for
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
    private View[] tabPanes = new View[3];
    private int currentTabIndex = TAB_HOME;
    private TextView toastPill;
    private Runnable hideToastTask;
    private UpdateController.CheckResult lastUpdateCheck;
    private OnBackInvokedCallback backInvokedCallback;
    private boolean backCallbackRegistered = false;

    // Home tab views
    private LinearLayout homeLayout;
    private LinearLayout homeMetaCol;
    private CeramicDialView dialView;
    private SetupChecklistView setupChecklist;
    private LinearLayout activeActionsRow;
    private TextView openMgrBtn;
    private LinearLayout gmsActionsRow;
    private TextView gmsPrimaryBtn;
    private TextView gmsManageBtn;
    private TextView homeCaption;
    private boolean isWideLayout = false;

    // Terminal tab views
    private TextView termBadge;
    private ScrollView termScroll;
    private LinearLayout termTranscript;
    private EditText commandInput;
    private TextView termRunBtn;

    // Log tab views
    private TextView logHeading;
    private TextView logCopyBtn;
    private TextView logClearBtn;
    private ScrollView logScroll;
    private TextView logView;
    private final SpannableStringBuilder logStyled = new SpannableStringBuilder();
    private final StringBuilder logPlain = new StringBuilder();
    private int logEntries = 0;

    // Live device & privilege state
    private int statusSeq = 0;
    private boolean ksuMode = true;
    private String runningSub = "";
    private String profileRelease = "";
    private String kernelRelease = "";
    private boolean profileOk = true;
    private String buildIncremental = "";
    private boolean pbdAlive = false;
    private String pbdInfo = "";
    private boolean ksuActive = false;
    private String ksuMgrVersion = "";
    private String selinuxMode = "";
    private boolean parkedCurrentBoot = false;
    private boolean gmsMounted = false;
    private boolean gmsStaged = false;
    private String gmsVersion = "";

    private interface Task {
        String run() throws Exception;
    }

    // -------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureSystemBars();

        profileRelease = RootController.profileRelease(this);
        kernelRelease = System.getProperty("os.version", "");
        profileOk = !profileRelease.isEmpty() && profileRelease.equals(kernelRelease);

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
            ui.postDelayed(() -> showOnboarding(), 320);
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
     * Host-driven command interface (used by host/picobox.sh & tests):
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
        tabPanes[TAB_HOME] = buildHomePane();
        tabPanes[TAB_TERM] = buildTerminalPane();
        tabPanes[TAB_LOG] = buildLogPane();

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

        // Handle Android 15/16 edge-to-edge system bars & IME insets cleanly
        // (zero insets in PICO OS floating panels; proper padding on full-screen / keyboard)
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

        rootOverlayHost.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            if ((r - l) != (or2 - ol) || (b - t) != (ob - ot)) {
                updateResponsiveHomeLayout();
            }
        });

        SpatialTouch.suppressDefaultHighlight(rootOverlayHost);
        setContentView(rootOverlayHost);

        // Subtle entrance choreography for the centerpiece dial
        dialView.setAlpha(0f);
        dialView.setScaleX(0.94f);
        dialView.setScaleY(0.94f);
        dialView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(380)
                .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                .start();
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
        brand.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        brand.setTextColor(PorcelainTheme.INK_PRIMARY);
        brandBtn.addView(brand);

        bar.addView(brandBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Spacer
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        // Update available pill (visible only when a newer release is detected)
        updateBadgePill = new TextView(this);
        updateBadgePill.setText("↑ 新版本");
        updateBadgePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        updateBadgePill.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        updateBadgePill.setTextColor(PorcelainTheme.JADE_DARK);
        updateBadgePill.setGravity(Gravity.CENTER);
        updateBadgePill.setMinHeight(dp(44));
        updateBadgePill.setBackground(PorcelainTheme.pill(
                this, PorcelainTheme.JADE_TINT_BOT, 0x33158F65));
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
        devChip.setTypeface(Typeface.MONOSPACE);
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
        moreBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        moreBtn.setTextColor(PorcelainTheme.INK_PRIMARY);
        moreBtn.setGravity(Gravity.CENTER);
        moreBtn.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_HOVER, 0));
        moreBtn.setClickable(true);
        SpatialTouch.bind(moreBtn, 1.07f, 0.93f);
        moreBtn.setOnClickListener(v -> showToolsSheet());
        bar.addView(moreBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));

        return bar;
    }

    private View buildHomePane() {
        ScrollView wrapper = new ScrollView(this);
        wrapper.setFillViewport(true);
        wrapper.setVerticalScrollBarEnabled(false);
        wrapper.setOverScrollMode(View.OVER_SCROLL_NEVER);
        wrapper.setDefaultFocusHighlightEnabled(false);

        homeLayout = new LinearLayout(this);
        homeLayout.setOrientation(LinearLayout.VERTICAL);
        homeLayout.setGravity(Gravity.CENTER);
        homeLayout.setPadding(dp(24), dp(8), dp(24), dp(8));

        // Centerpiece 60-tick Sculpted Ceramic Dial
        dialView = new CeramicDialView(this);
        dialView.setOnClickListener(v -> onDialClicked());
        LinearLayout.LayoutParams dialLp = new LinearLayout.LayoutParams(dp(228), dp(228));
        homeLayout.addView(dialView, dialLp);

        // Lower / Right clean controls column
        homeMetaCol = new LinearLayout(this);
        homeMetaCol.setOrientation(LinearLayout.VERTICAL);
        homeMetaCol.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = dp(20);
        homeLayout.addView(homeMetaCol, metaLp);

        // Live 3-step Shizuku preparation checklist — visible only in OFFLINE state
        setupChecklist = new SetupChecklistView(this, new SetupChecklistView.Callbacks() {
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
        });
        setupChecklist.setVisibility(View.GONE);
        homeMetaCol.addView(setupChecklist, new LinearLayout.LayoutParams(
                dp(316), ViewGroup.LayoutParams.WRAP_CONTENT));

        // Active quick-jump pills (visible only when Rooted)
        activeActionsRow = new LinearLayout(this);
        activeActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        activeActionsRow.setGravity(Gravity.CENTER);
        activeActionsRow.setVisibility(View.GONE);
        SpatialTouch.disableClipping(activeActionsRow);

        TextView openTermBtn = new TextView(this);
        openTermBtn.setText("打开 Root 终端 →");
        openTermBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        openTermBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        openTermBtn.setTextColor(PorcelainTheme.INK_ON_DARK);
        openTermBtn.setGravity(Gravity.CENTER);
        openTermBtn.setMinHeight(dp(48));
        openTermBtn.setBackground(PorcelainTheme.pill(this, PorcelainTheme.INK_PRIMARY, 0));
        openTermBtn.setPadding(dp(22), dp(12), dp(22), dp(12));
        openTermBtn.setElevation(dpF(4));
        openTermBtn.setClickable(true);
        SpatialTouch.bind(openTermBtn);
        openTermBtn.setOnClickListener(v -> navBar.selectTab(TAB_TERM, true));
        activeActionsRow.addView(openTermBtn);

        openMgrBtn = new TextView(this);
        openMgrBtn.setText("管理器 ↗");
        openMgrBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        openMgrBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        openMgrBtn.setTextColor(PorcelainTheme.INK_PRIMARY);
        openMgrBtn.setGravity(Gravity.CENTER);
        openMgrBtn.setMinHeight(dp(48));
        openMgrBtn.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_STONE, 0));
        openMgrBtn.setPadding(dp(18), dp(12), dp(18), dp(12));
        openMgrBtn.setClickable(true);
        openMgrBtn.setVisibility(View.GONE);
        SpatialTouch.bind(openMgrBtn);
        openMgrBtn.setOnClickListener(v -> openKsuManager());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.leftMargin = dp(12);
        activeActionsRow.addView(openMgrBtn, mlp);

        homeMetaCol.addView(activeActionsRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // GMS quick-action row (visible when KernelSU is active)
        gmsActionsRow = new LinearLayout(this);
        gmsActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        gmsActionsRow.setGravity(Gravity.CENTER);
        gmsActionsRow.setVisibility(View.GONE);
        SpatialTouch.disableClipping(gmsActionsRow);

        gmsPrimaryBtn = new TextView(this);
        gmsPrimaryBtn.setText("安装 Google 框架");
        gmsPrimaryBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        gmsPrimaryBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        gmsPrimaryBtn.setTextColor(PorcelainTheme.JADE_DARK);
        gmsPrimaryBtn.setGravity(Gravity.CENTER);
        gmsPrimaryBtn.setMinHeight(dp(48));
        gmsPrimaryBtn.setBackground(PorcelainTheme.pill(
                this, PorcelainTheme.JADE_TINT_BOT, 0x33158F65));
        gmsPrimaryBtn.setPadding(dp(20), dp(12), dp(20), dp(12));
        gmsPrimaryBtn.setClickable(true);
        SpatialTouch.bind(gmsPrimaryBtn);
        gmsPrimaryBtn.setOnClickListener(v -> onGmsPrimaryClicked());
        gmsActionsRow.addView(gmsPrimaryBtn);

        gmsManageBtn = new TextView(this);
        gmsManageBtn.setText("GMS 管理");
        gmsManageBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        gmsManageBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        gmsManageBtn.setTextColor(PorcelainTheme.INK_PRIMARY);
        gmsManageBtn.setGravity(Gravity.CENTER);
        gmsManageBtn.setMinHeight(dp(48));
        gmsManageBtn.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_STONE, 0));
        gmsManageBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        gmsManageBtn.setClickable(true);
        gmsManageBtn.setVisibility(View.GONE);
        SpatialTouch.bind(gmsManageBtn);
        gmsManageBtn.setOnClickListener(v -> showGmsSheet());
        LinearLayout.LayoutParams gmlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gmlp.leftMargin = dp(10);
        gmsActionsRow.addView(gmsManageBtn, gmlp);

        LinearLayout.LayoutParams gmsRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gmsRowLp.topMargin = dp(10);
        homeMetaCol.addView(gmsActionsRow, gmsRowLp);

        // Calm caption / mode expectation line
        homeCaption = new TextView(this);
        homeCaption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        homeCaption.setTextColor(PorcelainTheme.INK_MUTED);
        homeCaption.setGravity(Gravity.CENTER);
        homeCaption.setLineSpacing(dpF(3.5f), 1f);
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        capLp.topMargin = dp(12);
        homeMetaCol.addView(homeCaption, capLp);

        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wrapper.addView(homeLayout, hlp);
        return wrapper;
    }

    private void updateResponsiveHomeLayout() {
        if (rootOverlayHost == null || homeLayout == null) {
            return;
        }
        int w = rootOverlayHost.getWidth();
        int h = rootOverlayHost.getHeight();
        if (w == 0 || h == 0) {
            return;
        }
        boolean wide = (w >= dp(540) && w > h);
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

    private View buildTerminalPane() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(8), dp(22), dp(12));
        SpatialTouch.disableClipping(root);

        // Top meta row
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setPadding(dp(2), 0, dp(2), dp(10));
        SpatialTouch.disableClipping(topRow);

        termBadge = new TextView(this);
        termBadge.setText("未提权");
        termBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        termBadge.setTypeface(Typeface.MONOSPACE);
        termBadge.setTextColor(PorcelainTheme.INK_MUTED);
        topRow.addView(termBadge, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = new TextView(this);
        clearBtn.setText("清屏");
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        clearBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        clearBtn.setTextColor(PorcelainTheme.INK_SECONDARY);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setMinHeight(dp(44));
        clearBtn.setMinWidth(dp(64));
        clearBtn.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_STONE, 0));
        clearBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
        clearBtn.setClickable(true);
        SpatialTouch.bind(clearBtn);
        clearBtn.setOnClickListener(v -> clearTerminal());
        topRow.addView(clearBtn);
        root.addView(topRow);

        // Warm charcoal-espresso framed console
        termScroll = new ScrollView(this);
        termScroll.setBackground(PorcelainTheme.roundedRect(
                this, PorcelainTheme.SURFACE_CONSOLE, 0x16FFFFFF, 18f));
        termScroll.setPadding(dp(16), dp(14), dp(16), dp(14));
        termScroll.setClipToPadding(false);

        termTranscript = new LinearLayout(this);
        termTranscript.setOrientation(LinearLayout.VERTICAL);
        addTerminalHint("# 提权完成后，注视点击下方预设命令或输入执行。");
        termScroll.addView(termTranscript);

        root.addView(termScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 2x3 gaze-friendly preset command grid (zero horizontal dragging needed)
        LinearLayout presetGrid = new LinearLayout(this);
        presetGrid.setOrientation(LinearLayout.VERTICAL);
        presetGrid.setPadding(0, dp(10), 0, dp(10));
        SpatialTouch.disableClipping(presetGrid);

        String[] cmds = {"id", "getenforce", "ls -l /dev/uhid", "cat /proc/cmdline", "free -m", "dmesg | tail -20"};
        String[] labels = {"id", "getenforce", "/dev/uhid", "cmdline", "free -m", "dmesg"};
        for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            SpatialTouch.disableClipping(row);
            for (int col = 0; col < 3; col++) {
                int i = rowIdx * 3 + col;
                final String fullCmd = cmds[i];
                TextView chip = new TextView(this);
                chip.setText(labels[i]);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
                chip.setTypeface(Typeface.MONOSPACE);
                chip.setTextColor(PorcelainTheme.INK_PRIMARY);
                chip.setGravity(Gravity.CENTER);
                chip.setMinHeight(dp(44));
                chip.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_CHIP, PorcelainTheme.BORDER_SUBTLE));
                chip.setPadding(dp(10), dp(10), dp(10), dp(10));
                chip.setClickable(true);
                SpatialTouch.bind(chip);
                chip.setOnClickListener(v -> {
                    commandInput.setText(fullCmd);
                    commandInput.setSelection(fullCmd.length());
                    runCommand();
                });
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col < 2) {
                    p.rightMargin = dp(8);
                }
                row.addView(chip, p);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (rowIdx == 0) {
                rlp.bottomMargin = dp(8);
            }
            presetGrid.addView(row, rlp);
        }
        root.addView(presetGrid);

        // Input bar + dark ink Execute pill (48dp tall for eye+pinch)
        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        SpatialTouch.disableClipping(inputRow);

        commandInput = new EditText(this);
        commandInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        commandInput.setTypeface(Typeface.MONOSPACE);
        commandInput.setTextColor(PorcelainTheme.INK_PRIMARY);
        commandInput.setHintTextColor(PorcelainTheme.INK_FAINT);
        commandInput.setHint("# 输入 root 命令");
        commandInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        commandInput.setSingleLine(true);
        commandInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        commandInput.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_WHITE, PorcelainTheme.BORDER_SUBTLE));
        commandInput.setPadding(dp(16), dp(10), dp(16), dp(10));
        commandInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                runCommand();
                return true;
            }
            return false;
        });

        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        ilp.rightMargin = dp(10);
        inputRow.addView(commandInput, ilp);

        termRunBtn = new TextView(this);
        termRunBtn.setText("运行");
        termRunBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        termRunBtn.setTypeface(PorcelainTheme.SANS_BOLD);
        termRunBtn.setTextColor(PorcelainTheme.INK_ON_DARK);
        termRunBtn.setGravity(Gravity.CENTER);
        termRunBtn.setMinWidth(dp(78));
        termRunBtn.setBackground(PorcelainTheme.pill(this, PorcelainTheme.INK_PRIMARY, 0));
        termRunBtn.setPadding(dp(22), 0, dp(22), 0);
        termRunBtn.setClickable(true);
        SpatialTouch.bind(termRunBtn);
        termRunBtn.setOnClickListener(v -> runCommand());
        inputRow.addView(termRunBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));

        root.addView(inputRow);
        return root;
    }

    private View buildLogPane() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(8), dp(22), dp(12));
        SpatialTouch.disableClipping(root);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setPadding(dp(2), 0, dp(2), dp(10));
        SpatialTouch.disableClipping(topRow);

        logHeading = new TextView(this);
        logHeading.setText("运行记录");
        logHeading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        logHeading.setTypeface(PorcelainTheme.SANS_BOLD);
        logHeading.setTextColor(PorcelainTheme.INK_SECONDARY);
        topRow.addView(logHeading, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        logCopyBtn = new TextView(this);
        logCopyBtn.setText("复制");
        logCopyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        logCopyBtn.setTypeface(PorcelainTheme.SANS_BOLD);
        logCopyBtn.setTextColor(PorcelainTheme.INK_PRIMARY);
        logCopyBtn.setGravity(Gravity.CENTER);
        logCopyBtn.setMinHeight(dp(44));
        logCopyBtn.setMinWidth(dp(64));
        logCopyBtn.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_STONE, 0));
        logCopyBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
        logCopyBtn.setClickable(true);
        SpatialTouch.bind(logCopyBtn);
        logCopyBtn.setOnClickListener(v -> copyLog());
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cblp.rightMargin = dp(10);
        topRow.addView(logCopyBtn, cblp);

        logClearBtn = new TextView(this);
        logClearBtn.setText("清空");
        logClearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        logClearBtn.setTypeface(PorcelainTheme.SANS_BOLD);
        logClearBtn.setTextColor(PorcelainTheme.INK_SECONDARY);
        logClearBtn.setGravity(Gravity.CENTER);
        logClearBtn.setMinHeight(dp(44));
        logClearBtn.setMinWidth(dp(64));
        logClearBtn.setBackground(PorcelainTheme.pill(this, PorcelainTheme.SURFACE_WELL, 0));
        logClearBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
        logClearBtn.setClickable(true);
        SpatialTouch.bind(logClearBtn);
        logClearBtn.setOnClickListener(v -> clearLog());
        topRow.addView(logClearBtn);
        root.addView(topRow);

        logScroll = new ScrollView(this);
        logScroll.setBackground(PorcelainTheme.roundedRect(
                this, PorcelainTheme.SURFACE_CHIP, PorcelainTheme.BORDER_SUBTLE, 18f));
        logScroll.setPadding(dp(16), dp(14), dp(16), dp(14));
        logScroll.setClipToPadding(false);

        logView = new TextView(this);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logView.setTypeface(PorcelainTheme.MONO_REGULAR);
        logView.setTextColor(PorcelainTheme.INK_PRIMARY);
        logView.setTextIsSelectable(true);
        logView.setLineSpacing(dpF(4), 1f);
        logScroll.addView(logView);

        root.addView(logScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        updateLogHeaderUi();
        return root;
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
        if (dialView == null) {
            return;
        }
        if (onboardingSheet != null && onboardingSheet.isShowing()) {
            onboardingSheet.refreshFromCallbacks(false);
        }
        boolean shizukuBound = shizuku != null && shizuku.isBound();

        // Update terminal badge
        if (ksuActive) {
            termBadge.setText("su · u:r:ksu:s0");
            termBadge.setTextColor(PorcelainTheme.JADE);
        } else if (pbdAlive) {
            termBadge.setText("pbd · uid=0");
            termBadge.setTextColor(PorcelainTheme.JADE);
        } else {
            termBadge.setText("未提权（请先在主控一键启用）");
            termBadge.setTextColor(PorcelainTheme.INK_MUTED);
        }

        setupChecklist.setVisibility(View.GONE);
        activeActionsRow.setVisibility(View.GONE);
        openMgrBtn.setVisibility(View.GONE);
        gmsActionsRow.setVisibility(View.GONE);
        gmsManageBtn.setVisibility(View.GONE);
        homeCaption.setVisibility(View.VISIBLE);

        boolean isBusy = busy.get();
        if (termRunBtn != null) {
            SpatialTouch.setEnabled(termRunBtn, !isBusy);
            termRunBtn.setAlpha(isBusy ? 0.55f : 1f);
            termRunBtn.setText(isBusy ? "执行中…" : "运行");
        }

        if (isBusy) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
            startHeaderDotPulse();
            dialView.setDialState(CeramicDialView.DialState.RUNNING, "", runningSub);
            homeCaption.setText("请保持窗口开启，完成后自动就绪（约 10 秒～2 分钟）");
            return;
        }
        stopHeaderDotPulse();

        if (!profileOk) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.CARMINE));
            dialView.setDialState(CeramicDialView.DialState.MISMATCH, "已锁定", "内核不匹配");
            homeCaption.setText("为避免内核 panic，请用对应固件重建 payload");
            return;
        }

        if (!shizukuBound) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.INK_FAINT));
            boolean installed = shizuku != null && shizuku.shizukuInstalled();
            boolean alive = installed && shizuku.binderAlive();
            boolean granted = alive && shizuku.hasPermission();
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
            homeCaption.setVisibility(View.GONE);
            return;
        }

        if (ksuActive) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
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
            if (!ksuMgrVersion.isEmpty()) {
                openMgrBtn.setVisibility(View.VISIBLE);
                homeCaption.setText(gmsMounted
                        ? "KernelSU 与 Google 框架已就绪，重启后需重新启用"
                        : "KernelSU " + ksuMgrVersion + " 已就绪，可一键安装或启用 Google 框架");
            } else {
                homeCaption.setText(gmsMounted
                        ? "KernelSU 与 Google 框架已就绪，重启后需重新启用"
                        : "KernelSU 已就绪，可一键安装或启用 Google 框架");
            }
            return;
        }

        if (pbdAlive) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
            dialView.setDialState(CeramicDialView.DialState.TEMP_ROOT_ACTIVE, "已提权", "pbd · uid=0");
            activeActionsRow.setVisibility(View.VISIBLE);
            homeCaption.setText("Root 守护进程运行中 (" + (pbdInfo.isEmpty() ? "pbd" : pbdInfo) + ")");
            return;
        }

        if (parkedCurrentBoot) {
            headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.AMBER));
            dialView.setDialState(CeramicDialView.DialState.PARKED, "重启设备", "PARKED · 需重启");
            homeCaption.setText("本 boot 机会已消耗，重启后可重新尝试");
            return;
        }

        // Default READY state (KernelSU primary flow; Temp Root tucked in Tools menu)
        headerDot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
        dialView.setDialState(CeramicDialView.DialState.READY, "一键启用", "KernelSU · su");
        homeCaption.setText("自动部署并安装管理器 · 耗时约 10s–2m · 重启恢复");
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

    private void onDialClicked() {
        CeramicDialView.DialState ds = dialView.getDialState();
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
                + (buildIncremental.isEmpty() ? "" : " · " + buildIncremental);
        rows.add(new PorcelainSheet.RowItem("系统", sys, 0));
        rows.add(new PorcelainSheet.RowItem("内核", kernelRelease, 0));
        rows.add(new PorcelainSheet.RowItem("Profile",
                profileOk ? "✓ 匹配" : "✗ 不匹配",
                profileOk ? PorcelainTheme.JADE : PorcelainTheme.CARMINE));
        rows.add(new PorcelainSheet.RowItem("Shizuku", shizukuStateText(),
                (shizuku != null && shizuku.isBound()) ? PorcelainTheme.JADE : PorcelainTheme.INK_SECONDARY));
        if (pbdAlive) {
            rows.add(new PorcelainSheet.RowItem("临时 Root",
                    "✓ 已启用 (" + pbdInfo + ")", PorcelainTheme.JADE));
        }
        rows.add(new PorcelainSheet.RowItem("KernelSU",
                ksuActive ? "✓ 已加载 (su)" : "未加载",
                ksuActive ? PorcelainTheme.JADE : PorcelainTheme.INK_MUTED));
        String gmsLabel = gmsMounted
                ? ("✓ 已启用" + (gmsVersion.isEmpty() ? "" : " (" + gmsVersion + ")"))
                : (gmsStaged ? "已缓存（待启用）" : "未安装");
        rows.add(new PorcelainSheet.RowItem("Google 框架", gmsLabel,
                gmsMounted ? PorcelainTheme.JADE : PorcelainTheme.INK_SECONDARY));
        if (!ksuMgrVersion.isEmpty()) {
            rows.add(new PorcelainSheet.RowItem("KSU 管理器", ksuMgrVersion, 0));
        }
        if (!selinuxMode.isEmpty()) {
            rows.add(new PorcelainSheet.RowItem("SELinux", selinuxMode, 0));
        }
        rows.add(new PorcelainSheet.RowItem("PARKED",
                parkedCurrentBoot ? ((pbdAlive || ksuActive) ? "有（已激活，正常）" : "有（需重启）") : "无",
                (parkedCurrentBoot && !pbdAlive && !ksuActive) ? PorcelainTheme.AMBER : PorcelainTheme.INK_SECONDARY));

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
                gmsMounted ? "已启用 · 管理权限、打开 Play 商店或卸载挂载"
                        : (gmsStaged ? "本地镜像已缓存 · 点击一键挂载并软重启"
                        : (ksuActive ? "一键下载并安装 MindTheGapps 16.0（免脚本）"
                        : "需先一键启用 KernelSU")),
                PorcelainTheme.JADE, this::showGmsSheet));
        items.add(new PorcelainSheet.ActionItem(
                "仅安装 KernelSU 管理器", ksuMgrVersion.isEmpty() ? "安装内置管理器 APK" : "当前已安装 " + ksuMgrVersion,
                0, this::installKsuManager));
        if (pbdAlive) {
            items.add(new PorcelainSheet.ActionItem(
                    "停止临时 Root 守护进程", "停止 pbd（需重启后才能再次触发 exploit）",
                    PorcelainTheme.AMBER_DARK, this::stopRoot));
        } else if (profileOk && !ksuActive && shizuku != null && shizuku.isBound()) {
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
        if (gmsMounted) {
            openPlayStore();
        } else {
            confirmEnableGms();
        }
    }

    private void showGmsSheet() {
        List<PorcelainSheet.ActionItem> items = new ArrayList<>();
        if (!ksuActive) {
            items.add(new PorcelainSheet.ActionItem(
                    "需先启用 KernelSU", "Google 框架依赖 KernelSU 全局挂载，请先回到主控点「一键启用」",
                    PorcelainTheme.AMBER_DARK, () -> {}));
            sheet.showActionSheet("Google 框架 (GMS)", items);
            return;
        }
        if (gmsMounted) {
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
        } else if (gmsStaged) {
            items.add(new PorcelainSheet.ActionItem(
                    "一键启用 Google 框架", "命中本地镜像 · 挂载 + 软重启框架约 15 秒，完成后自动打开 Play 商店",
                    PorcelainTheme.JADE, this::confirmEnableGms));
        } else {
            items.add(new PorcelainSheet.ActionItem(
                    "一键下载并安装 Google 框架", "下载 MindTheGapps 16.0（约 500 MB）→ 镜像 /product → 软重启（免电脑脚本）",
                    PorcelainTheme.JADE, this::confirmEnableGms));
        }
        if (gmsStaged || gmsMounted) {
            items.add(new PorcelainSheet.ActionItem(
                    "清理本地 GMS 缓存", "删除 /data/local/gms（释放约 640 MB，下次需重新下载）",
                    PorcelainTheme.CARMINE, this::confirmCleanGmsCache));
        }
        sheet.showActionSheet("Google 框架 (GMS)", items);
    }

    private void confirmEnableGms() {
        String title = gmsStaged ? "启用 Google 框架？" : "下载并安装 Google 框架？";
        String body = gmsStaged
                ? "将从本地缓存镜像挂载到 /product 并执行框架软重启（约 15 秒，屏幕会短暂闪动后自动打开 Play 商店）。\n不写系统分区，重启设备自动恢复干净状态。\n\n提示：若登录新 Google 账号卡在「正在核对信息」，请先关闭设备 PIN 锁屏。"
                : "首次安装会从 GitHub 下载官方 Android 16 MindTheGapps（约 500 MB，需头显可访问 GitHub），构建 /product 镜像并执行框架软重启。\n本地缓存后，以后每次重启仅需 15 秒一键启用。\n\n提示：若登录新 Google 账号卡在「正在核对信息」，请先关闭设备 PIN 锁屏。";
        sheet.showConfirm(
                title,
                body,
                gmsStaged ? "立即启用" : "开始安装",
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
                profileOk, busy.get(), ksuMode, ksuActive, pbdAlive,
                parkedCurrentBoot, !ksuMgrVersion.isEmpty());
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

    // -------------------------------------------------------- terminal & logs

    private void addTerminalHint(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextColor(PorcelainTheme.CONSOLE_DIM);
        termTranscript.addView(tv);
    }

    private void appendTerminalResult(String cmd, String output, boolean isError) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(() -> appendTerminalResult(cmd, output, isError));
            return;
        }
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(10);

        String stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString();
        TextView header = new TextView(this);
        header.setText("# " + cmd + "   " + stamp);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        header.setTypeface(PorcelainTheme.MONO_BOLD);
        header.setTextColor(PorcelainTheme.CONSOLE_PROMPT);
        header.setClickable(true);
        header.setOnClickListener(v -> {
            if (commandInput != null) {
                commandInput.setText(cmd);
                commandInput.setSelection(cmd.length());
                showToast("已填入命令");
            }
        });
        block.addView(header);

        TextView body = new TextView(this);
        String display = (output == null || output.trim().isEmpty()) ? "(无输出)" : output.trim();
        body.setText(display);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        body.setTypeface(PorcelainTheme.MONO_REGULAR);
        body.setTextColor(isError ? PorcelainTheme.CONSOLE_ERR : PorcelainTheme.CONSOLE_TEXT);
        body.setTextIsSelectable(true);
        body.setLineSpacing(dpF(2.5f), 1f);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.topMargin = dp(3);
        block.addView(body, olp);

        termTranscript.addView(block, blp);
        SpatialTouch.revealPane(block);
        termScroll.post(() -> termScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void clearTerminal() {
        termTranscript.removeAllViews();
        addTerminalHint("# 终端已清屏。");
    }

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
        String stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString();
        String prefix = "[" + stamp + "] ";
        String body = msg + (msg.endsWith("\n") ? "" : "\n");

        logPlain.append(prefix).append(body);

        int pStart = logStyled.length();
        logStyled.append(prefix);
        logStyled.setSpan(new ForegroundColorSpan(PorcelainTheme.INK_FAINT),
                pStart, logStyled.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        int bStart = logStyled.length();
        logStyled.append(body);
        int textColor = level > 0 ? PorcelainTheme.JADE
                : (level < 0 ? PorcelainTheme.CARMINE : PorcelainTheme.INK_PRIMARY);
        logStyled.setSpan(new ForegroundColorSpan(textColor),
                bStart, logStyled.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        logEntries++;
        while (logEntries > 300) {
            int cutPlain = logPlain.indexOf("\n");
            if (cutPlain >= 0) {
                logPlain.delete(0, cutPlain + 1);
            }
            int cutStyled = -1;
            for (int i = 0; i < logStyled.length(); i++) {
                if (logStyled.charAt(i) == '\n') {
                    cutStyled = i;
                    break;
                }
            }
            if (cutStyled >= 0) {
                logStyled.delete(0, cutStyled + 1);
            }
            logEntries--;
        }

        if (logView != null) {
            logView.setTextColor(PorcelainTheme.INK_PRIMARY);
            logView.setText(logStyled);
            if (logScroll != null) {
                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            }
        }
        updateLogHeaderUi();
        if (navBar != null && navBar.getSelectedIndex() != TAB_LOG) {
            navBar.setLogUnread(true);
        }
        Log.i(TAG, msg);
    }

    private void updateLogHeaderUi() {
        if (logHeading != null) {
            logHeading.setText(logEntries > 0 ? ("运行记录 · " + logEntries + " 条") : "运行记录");
        }
        boolean hasLogs = logEntries > 0;
        if (logCopyBtn != null) {
            SpatialTouch.setEnabled(logCopyBtn, hasLogs);
            logCopyBtn.setAlpha(hasLogs ? 1f : 0.45f);
        }
        if (logClearBtn != null) {
            SpatialTouch.setEnabled(logClearBtn, hasLogs);
            logClearBtn.setAlpha(hasLogs ? 1f : 0.45f);
        }
        if (!hasLogs && logView != null) {
            logView.setTextColor(PorcelainTheme.INK_FAINT);
            logView.setText("暂无运行记录");
        }
    }

    private void clearLog() {
        logPlain.setLength(0);
        logStyled.clear();
        logEntries = 0;
        updateLogHeaderUi();
        if (logView != null) {
            SpatialTouch.revealPane(logView);
        }
        showToast("日志已清空");
    }

    private void copyLog() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("PicoBox log", logPlain.toString()));
            showToast("日志已复制");
        } catch (Throwable t) {
            showToast("复制失败: " + t.getMessage());
        }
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

    private void runCommand() {
        final String cmd = commandInput.getText().toString().trim();
        if (cmd.isEmpty()) {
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
                    appendTerminalResult(cmd, e, true);
                    appendLog("✘ Root 命令: " + cmd + " 失败:\n" + e, -1);
                } else {
                    appendTerminalResult(cmd, r, false);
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
        String label = gmsStaged ? "启用 Google 框架" : "安装并启用 Google 框架";
        runAsync(label, gmsStaged ? "正在挂载 Google 框架…" : "准备下载 MindTheGapps…", () ->
                GmsController.installAndEnable(this, shizuku, (sub, line) -> {
                    if (sub != null) {
                        ui.post(() -> {
                            runningSub = sub;
                            if (busy.get()) {
                                dialView.setDialState(CeramicDialView.DialState.RUNNING, "", sub);
                            }
                        });
                    }
                    if (line != null) {
                        appendLog(line, 0);
                    }
                }),
                () -> showToast(gmsMounted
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
        profileRelease = RootController.profileRelease(this);
        kernelRelease = System.getProperty("os.version", "");
        profileOk = !profileRelease.isEmpty() && profileRelease.equals(kernelRelease);

        if (shizuku == null || !shizuku.isBound()) {
            pbdAlive = false;
            pbdInfo = "";
            ksuActive = false;
            parkedCurrentBoot = false;
            gmsMounted = false;
            gmsStaged = false;
            gmsVersion = "";
            renderHomeState();
            return;
        }
        renderHomeState();

        statusWorker.execute(() -> {
            String info = queryStatusInfo();
            ui.post(() -> {
                if (seq != statusSeq) {
                    return;
                }
                applyStatusInfo(info);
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

    private String queryStatusInfo() {
        try {
            String script =
                    "echo REL=$(getprop ro.build.version.incremental); " +
                    "echo BOOTID=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null); " +
                    "echo PARKID=$(cat " + RootController.PARKED + " 2>/dev/null); " +
                    "echo PBD=$(" + RootController.REMOTE_PBD + " ping " + RootController.REMOTE_SOCK + " 2>&1 | head -1); " +
                    "echo SU=$(/system/bin/su -c id 2>&1 | head -1); " +
                    "echo MGR=$(dumpsys package " + KsuController.MANAGER_PACKAGE + " 2>/dev/null | grep -m1 versionName=); " +
                    "echo ENF=$(getenforce); " +
                    "if [ -e /product/priv-app/GmsCore/GmsCore.apk ]; then echo GMSMNT=1; else echo GMSMNT=0; fi; " +
                    "echo GMSSTG=$(/system/bin/su -M -c 'if [ -f " + GmsController.DEV_MIRROR + "/priv-app/GmsCore/GmsCore.apk ]; then echo 1; else echo 0; fi' 2>/dev/null || echo 0); " +
                    "echo GMSVER=$(dumpsys package " + GmsController.GMS_PKG + " 2>/dev/null | grep -m1 versionName=)";
            return shizuku.exec(script, 25);
        } catch (Throwable t) {
            return "ERR=" + t.getMessage();
        }
    }

    private void applyStatusInfo(String info) {
        if (info == null || info.startsWith("ERR=")) {
            return;
        }
        String rel = "";
        String bootId = "";
        String parkId = "";
        String pbd = "";
        String su = "";
        String mgr = "";
        String enf = "";
        String gmsMnt = "";
        String gmsStg = "";
        String gmsVer = "";
        for (String line : info.split("\n")) {
            if (line.startsWith("REL=")) {
                rel = line.substring(4).trim();
            } else if (line.startsWith("BOOTID=")) {
                bootId = line.substring(7).trim();
            } else if (line.startsWith("PARKID=")) {
                parkId = line.substring(7).trim();
            } else if (line.startsWith("PBD=")) {
                pbd = line.substring(4).trim();
            } else if (line.startsWith("SU=")) {
                su = line.substring(3).trim();
            } else if (line.startsWith("MGR=")) {
                mgr = line.substring(4).trim();
            } else if (line.startsWith("ENF=")) {
                enf = line.substring(4).trim();
            } else if (line.startsWith("GMSMNT=")) {
                gmsMnt = line.substring(7).trim();
            } else if (line.startsWith("GMSSTG=")) {
                gmsStg = line.substring(7).trim();
            } else if (line.startsWith("GMSVER=")) {
                gmsVer = line.substring(7).trim();
            }
        }
        buildIncremental = rel;
        pbdAlive = pbd.contains("PONG");
        pbdInfo = pbdAlive ? pbd.replace("PONG ", "").trim() : "";
        ksuActive = su.contains("u:r:ksu:s0");
        ksuMgrVersion = mgr.replace("versionName=", "").trim();
        selinuxMode = enf;
        parkedCurrentBoot = !parkId.isEmpty() && !bootId.isEmpty() && parkId.equals(bootId);
        gmsMounted = "1".equals(gmsMnt);
        gmsStaged = "1".equals(gmsStg);
        String cleanGmsVer = gmsVer.replace("versionName=", "").trim();
        int sp = cleanGmsVer.indexOf(' ');
        gmsVersion = sp > 0 ? cleanGmsVer.substring(0, sp) : cleanGmsVer;
    }

    private int dp(float v) {
        return PorcelainTheme.dp(this, v);
    }

    private float dpF(float v) {
        return PorcelainTheme.dpF(this, v);
    }
}
