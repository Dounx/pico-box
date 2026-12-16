// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.format.DateFormat;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Runtime Log tab pane: bounded 300-entry styled log buffer, live entry count,
 * copy/clear actions with disabled empty-state affordance, and selectable text.
 */
public final class LogPaneView extends LinearLayout {

    public interface Callbacks {
        void onCopyRequested(String plainLog);
        void onCleared();
    }

    private static final int MAX_ENTRIES = 300;

    private final Callbacks callbacks;
    private final TextView headingView;
    private final TextView copyBtn;
    private final TextView clearBtn;
    private final ScrollView logScroll;
    private final TextView logView;

    private final SpannableStringBuilder logStyled = new SpannableStringBuilder();
    private final StringBuilder logPlain = new StringBuilder();
    private int entryCount = 0;

    public LogPaneView(Context context, Callbacks callbacks) {
        super(context);
        this.callbacks = callbacks;

        setOrientation(VERTICAL);
        setPadding(dp(22), dp(8), dp(22), dp(12));
        SpatialTouch.disableClipping(this);

        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setPadding(dp(2), 0, dp(2), dp(10));
        SpatialTouch.disableClipping(topRow);

        headingView = new TextView(context);
        headingView.setText("运行记录");
        headingView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        headingView.setTypeface(PorcelainTheme.SANS_BOLD);
        headingView.setTextColor(PorcelainTheme.INK_SECONDARY);
        topRow.addView(headingView, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        copyBtn = PorcelainControls.makePillButton(
                context, "复制", PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_PRIMARY,
                44, 64, 16, 8, 13f);
        copyBtn.setOnClickListener(v -> {
            if (callbacks != null && entryCount > 0) {
                callbacks.onCopyRequested(logPlain.toString());
            }
        });
        LayoutParams cblp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cblp.rightMargin = dp(10);
        topRow.addView(copyBtn, cblp);

        clearBtn = PorcelainControls.makePillButton(
                context, "清空", PorcelainTheme.SURFACE_WELL, PorcelainTheme.INK_SECONDARY,
                44, 64, 16, 8, 13f);
        clearBtn.setOnClickListener(v -> clear());
        topRow.addView(clearBtn);
        addView(topRow);

        logScroll = new ScrollView(context);
        logScroll.setBackground(PorcelainTheme.roundedRect(
                context, PorcelainTheme.SURFACE_CHIP, PorcelainTheme.BORDER_SUBTLE, 18f));
        logScroll.setPadding(dp(16), dp(14), dp(16), dp(14));
        logScroll.setClipToPadding(false);

        logView = new TextView(context);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logView.setTypeface(PorcelainTheme.MONO_REGULAR);
        logView.setTextColor(PorcelainTheme.INK_PRIMARY);
        logView.setTextIsSelectable(true);
        logView.setLineSpacing(dpF(4), 1f);
        logScroll.addView(logView);

        addView(logScroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        updateHeaderUi();
    }

    /** Append a log entry on the UI thread. {@code level}: 1=ok, -1=error, 0=info. */
    public void append(String msg, int level) {
        if (msg == null) {
            return;
        }
        String stamp = DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString();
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

        entryCount++;
        while (entryCount > MAX_ENTRIES) {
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
            entryCount--;
        }

        logView.setTextColor(PorcelainTheme.INK_PRIMARY);
        logView.setText(logStyled);
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        updateHeaderUi();
    }

    public void clear() {
        logPlain.setLength(0);
        logStyled.clear();
        entryCount = 0;
        updateHeaderUi();
        SpatialTouch.revealPane(logView);
        if (callbacks != null) {
            callbacks.onCleared();
        }
    }

    private void updateHeaderUi() {
        boolean hasLogs = entryCount > 0;
        headingView.setText(hasLogs ? ("运行记录 · " + entryCount + " 条") : "运行记录");
        SpatialTouch.setEnabled(copyBtn, hasLogs);
        copyBtn.setAlpha(hasLogs ? 1f : 0.45f);
        SpatialTouch.setEnabled(clearBtn, hasLogs);
        clearBtn.setAlpha(hasLogs ? 1f : 0.45f);
        if (!hasLogs) {
            logView.setTextColor(PorcelainTheme.INK_FAINT);
            logView.setText("暂无运行记录");
        }
    }

    private int dp(float v) {
        return PorcelainTheme.dp(getContext(), v);
    }

    private float dpF(float v) {
        return PorcelainTheme.dpF(getContext(), v);
    }
}
