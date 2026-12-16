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

import java.util.List;

/**
 * Warm Porcelain modal overlays mounted cleanly inside the root FrameLayout:
 * device telemetry sheet, utilities sheet, and destructive-action confirmation modal.
 */
public class PorcelainSheet {

    public static class RowItem {
        public final String label;
        public final String value;
        public final int valueColor;

        public RowItem(String label, String value, int valueColor) {
            this.label = label;
            this.value = value;
            this.valueColor = valueColor;
        }
    }

    public static class ActionItem {
        public final String label;
        public final String subtitle;
        public final int toneColor;
        public final Runnable onClick;

        public ActionItem(String label, String subtitle, int toneColor, Runnable onClick) {
            this.label = label;
            this.subtitle = subtitle;
            this.toneColor = toneColor;
            this.onClick = onClick;
        }
    }

    private final Context ctx;
    private final PorcelainModal modal;

    public PorcelainSheet(Context ctx, FrameLayout host) {
        this.ctx = ctx;
        this.modal = new PorcelainModal(ctx, host);
    }

    public boolean isShowing() {
        return modal.isShowing();
    }

    public void dismiss() {
        modal.dismiss();
    }

    /** Show key-value device/environment telemetry bottom sheet. */
    public void showInfoSheet(String title, List<RowItem> rows) {
        PorcelainControls.BoundedLinearLayout card = PorcelainControls.makeSheetCard(ctx, 18, 18, 14f);
        card.addView(makeSheetHeader(title, "完成", this::dismiss));

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setDefaultFocusHighlightEnabled(false);

        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < rows.size(); i++) {
            RowItem r = rows.get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int vp = PorcelainTheme.dp(ctx, 10f);
            row.setPadding(PorcelainTheme.dp(ctx, 4f), vp, PorcelainTheme.dp(ctx, 4f), vp);

            TextView k = new TextView(ctx);
            k.setText(r.label);
            k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            k.setTypeface(PorcelainTheme.MONO_REGULAR);
            k.setTextColor(PorcelainTheme.INK_MUTED);
            row.addView(k, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView v = new TextView(ctx);
            v.setText(r.value);
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            v.setTypeface(PorcelainTheme.MONO_REGULAR);
            v.setTextColor(r.valueColor != 0 ? r.valueColor : PorcelainTheme.INK_PRIMARY);
            v.setGravity(Gravity.END);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            vlp.leftMargin = PorcelainTheme.dp(ctx, 16f);
            row.addView(v, vlp);

            list.addView(row);

            if (i < rows.size() - 1) {
                View div = new View(ctx);
                div.setBackgroundColor(PorcelainTheme.BORDER_SUBTLE);
                list.addView(div, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, PorcelainTheme.dp(ctx, 1f))));
            }
        }
        sv.addView(list);
        card.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        modal.present(card, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 240, 368, 0.80f, null, null);
    }

    /** Show clean action list bottom sheet (triggered by top-right ⋯ or Shizuku helper). */
    public void showActionSheet(String title, List<ActionItem> actions) {
        PorcelainControls.BoundedLinearLayout card = PorcelainControls.makeSheetCard(ctx, 16, 18, 14f);
        card.addView(makeSheetHeader(title, "关闭", this::dismiss));

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setDefaultFocusHighlightEnabled(false);
        sv.setClipToPadding(false);
        int svPad = PorcelainTheme.dp(ctx, 4f);
        sv.setPadding(svPad, svPad, svPad, svPad);

        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        SpatialTouch.disableClipping(list);

        for (int i = 0; i < actions.size(); i++) {
            ActionItem item = actions.get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(PorcelainTheme.dp(ctx, 56f));
            int hp = PorcelainTheme.dp(ctx, 16f);
            int vp = PorcelainTheme.dp(ctx, 12f);
            row.setPadding(hp, vp, hp, vp);
            row.setBackground(PorcelainTheme.roundedRect(ctx, PorcelainTheme.SURFACE_WHITE,
                    PorcelainTheme.BORDER_SUBTLE, 14f));
            row.setClickable(true);
            SpatialTouch.bind(row, 1.02f, 0.975f);
            row.setOnClickListener(v -> {
                dismiss();
                if (item.onClick != null) {
                    item.onClick.run();
                }
            });

            TextView t = new TextView(ctx);
            t.setText(item.label);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            t.setTypeface(PorcelainTheme.SANS_BOLD);
            t.setTextColor(item.toneColor != 0 ? item.toneColor : PorcelainTheme.INK_PRIMARY);
            row.addView(t);

            if (item.subtitle != null && !item.subtitle.isEmpty()) {
                TextView s = new TextView(ctx);
                s.setText(item.subtitle);
                s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                s.setTextColor(PorcelainTheme.INK_MUTED);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.topMargin = PorcelainTheme.dp(ctx, 2f);
                row.addView(s, slp);
            }

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < actions.size() - 1) {
                rlp.bottomMargin = PorcelainTheme.dp(ctx, 10f);
            }
            list.addView(row, rlp);
        }

        sv.addView(list);
        card.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        modal.present(card, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 240, 368, 0.80f, null, null);
    }

    /** Show destructive-action confirmation modal (Reboot / Clear PARKED / GMS). */
    public void showConfirm(String title, String message, String confirmLabel,
                            int confirmBgColor, Runnable onConfirm) {
        PorcelainControls.BoundedLinearLayout card = PorcelainControls.makeSheetCard(ctx, 22, 22, 16f);

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        t.setTypeface(PorcelainTheme.SANS_BOLD);
        t.setTextColor(PorcelainTheme.INK_PRIMARY);
        card.addView(t);

        ScrollView msgScroll = new ScrollView(ctx);
        msgScroll.setVerticalScrollBarEnabled(false);
        msgScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        msgScroll.setDefaultFocusHighlightEnabled(false);

        TextView m = new TextView(ctx);
        m.setText(message);
        m.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        m.setTextColor(PorcelainTheme.INK_SECONDARY);
        m.setLineSpacing(PorcelainTheme.dpF(ctx, 3f), 1f);
        msgScroll.addView(m);

        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        mlp.topMargin = PorcelainTheme.dp(ctx, 8f);
        mlp.bottomMargin = PorcelainTheme.dp(ctx, 18f);
        card.addView(msgScroll, mlp);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        SpatialTouch.disableClipping(btnRow);

        TextView cancel = PorcelainControls.makePillButton(
                ctx, "取消", PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_SECONDARY,
                46, 92, 20, 11, 13.5f);
        cancel.setOnClickListener(v -> dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = PorcelainTheme.dp(ctx, 12f);
        btnRow.addView(cancel, clp);

        TextView ok = PorcelainControls.makePillButton(
                ctx, confirmLabel, confirmBgColor, PorcelainTheme.SURFACE_WHITE,
                46, 92, 20, 11, 13.5f);
        ok.setOnClickListener(v -> {
            dismiss();
            if (onConfirm != null) {
                onConfirm.run();
            }
        });
        btnRow.addView(ok);

        card.addView(btnRow);
        modal.present(card, Gravity.CENTER, 260, 368, 0.80f, null, null);
    }

    private LinearLayout makeSheetHeader(String title, String closeLabel, Runnable onClose) {
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(PorcelainTheme.dp(ctx, 6f), 0, PorcelainTheme.dp(ctx, 4f), PorcelainTheme.dp(ctx, 12f));
        SpatialTouch.disableClipping(header);

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        t.setTypeface(PorcelainTheme.SANS_BOLD);
        t.setTextColor(PorcelainTheme.INK_PRIMARY);
        header.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = PorcelainControls.makePillButton(
                ctx, closeLabel, PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_SECONDARY,
                44, 68, 16, 10, 13f);
        close.setOnClickListener(v -> onClose.run());
        header.addView(close);
        return header;
    }
}
