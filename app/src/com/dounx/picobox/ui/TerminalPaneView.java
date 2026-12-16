// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.text.InputType;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Root Terminal tab pane: privilege badge, warm-espresso output console,
 * 2x3 gaze-friendly preset commands, and command input bar.
 */
public final class TerminalPaneView extends LinearLayout {

    public interface Callbacks {
        void onExecuteCommand(String command);
        void onToast(String message);
    }

    private static final String[] PRESET_CMDS = {
            "id", "getenforce", "ls -l /dev/uhid", "cat /proc/cmdline", "free -m", "dmesg | tail -20"
    };
    private static final String[] PRESET_LABELS = {
            "id", "getenforce", "/dev/uhid", "cmdline", "free -m", "dmesg"
    };

    private final Callbacks callbacks;
    private final TextView termBadge;
    private final ScrollView termScroll;
    private final LinearLayout termTranscript;
    private final EditText commandInput;
    private final TextView runBtn;

    public TerminalPaneView(Context context, Callbacks callbacks) {
        super(context);
        this.callbacks = callbacks;

        setOrientation(VERTICAL);
        setPadding(dp(22), dp(8), dp(22), dp(12));
        SpatialTouch.disableClipping(this);

        // Top meta row
        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setPadding(dp(2), 0, dp(2), dp(10));
        SpatialTouch.disableClipping(topRow);

        termBadge = new TextView(context);
        termBadge.setText("未提权");
        termBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        termBadge.setTypeface(PorcelainTheme.MONO_REGULAR);
        termBadge.setTextColor(PorcelainTheme.INK_MUTED);
        topRow.addView(termBadge, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = PorcelainControls.makePillButton(
                context, "清屏", PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_SECONDARY,
                44, 64, 16, 8, 13f);
        clearBtn.setOnClickListener(v -> clear());
        topRow.addView(clearBtn);
        addView(topRow);

        // Warm charcoal-espresso framed console
        termScroll = new ScrollView(context);
        termScroll.setBackground(PorcelainTheme.roundedRect(
                context, PorcelainTheme.SURFACE_CONSOLE, PorcelainTheme.BORDER_CONSOLE, 18f));
        termScroll.setPadding(dp(16), dp(14), dp(16), dp(14));
        termScroll.setClipToPadding(false);

        termTranscript = new LinearLayout(context);
        termTranscript.setOrientation(VERTICAL);
        addHint("# 提权完成后，注视点击下方预设命令或输入执行。");
        termScroll.addView(termTranscript);

        addView(termScroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 2x3 gaze-friendly preset command grid
        LinearLayout presetGrid = new LinearLayout(context);
        presetGrid.setOrientation(VERTICAL);
        presetGrid.setPadding(0, dp(10), 0, dp(10));
        SpatialTouch.disableClipping(presetGrid);

        for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(HORIZONTAL);
            SpatialTouch.disableClipping(row);
            for (int col = 0; col < 3; col++) {
                int i = rowIdx * 3 + col;
                final String fullCmd = PRESET_CMDS[i];
                TextView chip = new TextView(context);
                chip.setText(PRESET_LABELS[i]);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
                chip.setTypeface(PorcelainTheme.MONO_REGULAR);
                chip.setTextColor(PorcelainTheme.INK_PRIMARY);
                chip.setGravity(Gravity.CENTER);
                chip.setMinHeight(dp(44));
                chip.setBackground(PorcelainTheme.pill(
                        context, PorcelainTheme.SURFACE_CHIP, PorcelainTheme.BORDER_SUBTLE));
                chip.setPadding(dp(10), dp(10), dp(10), dp(10));
                chip.setClickable(true);
                SpatialTouch.bind(chip);
                chip.setOnClickListener(v -> {
                    setCommandText(fullCmd);
                    dispatchExecute();
                });
                LayoutParams p = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col < 2) {
                    p.rightMargin = dp(8);
                }
                row.addView(chip, p);
            }
            LayoutParams rlp = new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (rowIdx == 0) {
                rlp.bottomMargin = dp(8);
            }
            presetGrid.addView(row, rlp);
        }
        addView(presetGrid);

        // Input bar + dark ink Execute pill
        LinearLayout inputRow = new LinearLayout(context);
        inputRow.setOrientation(HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        SpatialTouch.disableClipping(inputRow);

        commandInput = new EditText(context);
        commandInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        commandInput.setTypeface(PorcelainTheme.MONO_REGULAR);
        commandInput.setTextColor(PorcelainTheme.INK_PRIMARY);
        commandInput.setHintTextColor(PorcelainTheme.INK_FAINT);
        commandInput.setHint("# 输入 root 命令");
        commandInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        commandInput.setSingleLine(true);
        commandInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        PorcelainControls.bindInputFocusBorder(
                commandInput, PorcelainTheme.SURFACE_WHITE, PorcelainTheme.BORDER_SUBTLE, 999f);
        commandInput.setPadding(dp(16), dp(10), dp(16), dp(10));
        commandInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                dispatchExecute();
                return true;
            }
            return false;
        });

        LayoutParams ilp = new LayoutParams(0, dp(48), 1f);
        ilp.rightMargin = dp(10);
        inputRow.addView(commandInput, ilp);

        runBtn = PorcelainControls.makePillButton(
                context, "运行", PorcelainTheme.INK_PRIMARY, PorcelainTheme.INK_ON_DARK,
                48, 78, 22, 0, 13.5f);
        runBtn.setOnClickListener(v -> dispatchExecute());
        inputRow.addView(runBtn, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));

        addView(inputRow);
    }

    public void setPrivilegeState(boolean ksuActive, boolean pbdAlive) {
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
    }

    public void setBusy(boolean isBusy) {
        SpatialTouch.setEnabled(runBtn, !isBusy);
        runBtn.setAlpha(isBusy ? 0.55f : 1f);
        runBtn.setText(isBusy ? "执行中…" : "运行");
    }

    public void setCommandText(String cmd) {
        String text = cmd != null ? cmd : "";
        commandInput.setText(text);
        commandInput.setSelection(text.length());
    }

    public void executeCommand(String cmd) {
        setCommandText(cmd);
        dispatchExecute();
    }

    public void appendResult(String cmd, String output, boolean isError) {
        LinearLayout block = new LinearLayout(getContext());
        block.setOrientation(VERTICAL);
        LayoutParams blp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(10);

        String stamp = DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString();
        TextView header = new TextView(getContext());
        header.setText("# " + cmd + "   " + stamp);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        header.setTypeface(PorcelainTheme.MONO_BOLD);
        header.setTextColor(PorcelainTheme.CONSOLE_PROMPT);
        header.setClickable(true);
        header.setOnClickListener(v -> {
            setCommandText(cmd);
            if (callbacks != null) {
                callbacks.onToast("已填入命令");
            }
        });
        block.addView(header);

        TextView body = new TextView(getContext());
        String display = (output == null || output.trim().isEmpty()) ? "(无输出)" : output.trim();
        body.setText(display);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        body.setTypeface(PorcelainTheme.MONO_REGULAR);
        body.setTextColor(isError ? PorcelainTheme.CONSOLE_ERR : PorcelainTheme.CONSOLE_TEXT);
        body.setTextIsSelectable(true);
        body.setLineSpacing(dpF(2.5f), 1f);
        LayoutParams olp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.topMargin = dp(3);
        block.addView(body, olp);

        termTranscript.addView(block, blp);
        SpatialTouch.revealPane(block);
        termScroll.post(() -> termScroll.fullScroll(View.FOCUS_DOWN));
    }

    public void clear() {
        termTranscript.removeAllViews();
        addHint("# 终端已清屏。");
    }

    private void dispatchExecute() {
        String cmd = commandInput.getText().toString().trim();
        if (callbacks != null) {
            callbacks.onExecuteCommand(cmd);
        }
    }

    private void addHint(String text) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(PorcelainTheme.MONO_REGULAR);
        tv.setTextColor(PorcelainTheme.CONSOLE_DIM);
        termTranscript.addView(tv);
    }

    private int dp(float v) {
        return PorcelainTheme.dp(getContext(), v);
    }

    private float dpF(float v) {
        return PorcelainTheme.dpF(getContext(), v);
    }
}
