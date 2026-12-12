// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.graphics.Typeface;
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
    private final FrameLayout host;
    private FrameLayout activeOverlay;

    public PorcelainSheet(Context ctx, FrameLayout host) {
        this.ctx = ctx;
        this.host = host;
    }

    public boolean isShowing() {
        return activeOverlay != null;
    }

    public void dismiss() {
        if (activeOverlay == null) {
            return;
        }
        final FrameLayout overlay = activeOverlay;
        activeOverlay = null;
        View card = overlay.getChildCount() > 0 ? overlay.getChildAt(0) : null;
        if (card != null) {
            card.animate()
                    .translationY(PorcelainTheme.dpF(ctx, 18f))
                    .alpha(0f)
                    .setDuration(170)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .start();
        }
        overlay.animate()
                .alpha(0f)
                .setDuration(180)
                .withEndAction(() -> host.removeView(overlay))
                .start();
    }

    /** Show key-value device/environment telemetry bottom sheet. */
    public void showInfoSheet(String title, List<RowItem> rows) {
        LinearLayout card = makeCard();
        card.addView(makeSheetHeader(title, "完成", this::dismiss));

        ScrollView sv = new ScrollView(ctx);
        sv.setDefaultFocusHighlightEnabled(false);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < rows.size(); i++) {
            RowItem r = rows.get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int vp = PorcelainTheme.dp(ctx, 9f);
            row.setPadding(0, vp, 0, vp);

            TextView k = new TextView(ctx);
            k.setText(r.label);
            k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            k.setTypeface(Typeface.MONOSPACE);
            k.setTextColor(PorcelainTheme.INK_MUTED);
            row.addView(k, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView v = new TextView(ctx);
            v.setText(r.value);
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            v.setTypeface(Typeface.MONOSPACE);
            v.setTextColor(r.valueColor != 0 ? r.valueColor : PorcelainTheme.INK_PRIMARY);
            v.setGravity(Gravity.END);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            vlp.leftMargin = PorcelainTheme.dp(ctx, 12f);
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
        card.addView(sv);

        present(card, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    }

    /** Show clean action list bottom sheet (triggered by top-right ⋯ or Shizuku helper). */
    public void showActionSheet(String title, List<ActionItem> actions) {
        LinearLayout card = makeCard();
        card.addView(makeSheetHeader(title, "关闭", this::dismiss));

        ScrollView sv = new ScrollView(ctx);
        sv.setDefaultFocusHighlightEnabled(false);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        for (ActionItem item : actions) {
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
            SpatialTouch.bind(row, 1.022f, 0.97f);
            row.setOnClickListener(v -> {
                dismiss();
                if (item.onClick != null) {
                    item.onClick.run();
                }
            });

            TextView t = new TextView(ctx);
            t.setText(item.label);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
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
            rlp.bottomMargin = PorcelainTheme.dp(ctx, 10f);
            list.addView(row, rlp);
        }

        sv.addView(list);
        card.addView(sv);

        present(card, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    }

    /** Show destructive-action confirmation modal (Reboot / Clear PARKED). */
    public void showConfirm(String title, String message, String confirmLabel,
                            int confirmBgColor, Runnable onConfirm) {
        LinearLayout card = makeCard();
        int pad = PorcelainTheme.dp(ctx, 22f);
        card.setPadding(pad, pad, pad, pad);

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setTextColor(PorcelainTheme.INK_PRIMARY);
        card.addView(t);

        TextView m = new TextView(ctx);
        m.setText(message);
        m.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        m.setTextColor(PorcelainTheme.INK_SECONDARY);
        m.setLineSpacing(PorcelainTheme.dpF(ctx, 3f), 1f);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = PorcelainTheme.dp(ctx, 8f);
        mlp.bottomMargin = PorcelainTheme.dp(ctx, 18f);
        card.addView(m, mlp);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

        TextView cancel = makePillButton("取消", PorcelainTheme.SURFACE_STONE, PorcelainTheme.INK_SECONDARY);
        cancel.setOnClickListener(v -> dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = PorcelainTheme.dp(ctx, 12f);
        btnRow.addView(cancel, clp);

        TextView ok = makePillButton(confirmLabel, confirmBgColor, PorcelainTheme.SURFACE_WHITE);
        ok.setOnClickListener(v -> {
            dismiss();
            if (onConfirm != null) {
                onConfirm.run();
            }
        });
        btnRow.addView(ok);

        card.addView(btnRow);
        present(card, Gravity.CENTER);
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = PorcelainTheme.dp(ctx, 18f);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(PorcelainTheme.sheetSurface(ctx));
        card.setElevation(PorcelainTheme.dpF(ctx, 14f));
        card.setClickable(true); // absorb clicks
        card.setDefaultFocusHighlightEnabled(false);
        return card;
    }

    private LinearLayout makeSheetHeader(String title, String closeLabel, Runnable onClose) {
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(PorcelainTheme.dp(ctx, 4f), 0, PorcelainTheme.dp(ctx, 4f), PorcelainTheme.dp(ctx, 12f));

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setTextColor(PorcelainTheme.INK_PRIMARY);
        header.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = new TextView(ctx);
        close.setText(closeLabel);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        close.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        close.setTextColor(PorcelainTheme.INK_SECONDARY);
        close.setGravity(Gravity.CENTER);
        close.setMinHeight(PorcelainTheme.dp(ctx, 44f));
        close.setMinWidth(PorcelainTheme.dp(ctx, 68f));
        close.setBackground(PorcelainTheme.pill(ctx, PorcelainTheme.SURFACE_STONE, 0));
        close.setPadding(PorcelainTheme.dp(ctx, 16f), PorcelainTheme.dp(ctx, 10f),
                PorcelainTheme.dp(ctx, 16f), PorcelainTheme.dp(ctx, 10f));
        close.setClickable(true);
        SpatialTouch.bind(close);
        close.setOnClickListener(v -> onClose.run());
        header.addView(close);
        return header;
    }

    private TextView makePillButton(String text, int bg, int fg) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setTextColor(fg);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(PorcelainTheme.dp(ctx, 46f));
        tv.setMinWidth(PorcelainTheme.dp(ctx, 92f));
        tv.setBackground(PorcelainTheme.pill(ctx, bg, 0));
        tv.setPadding(PorcelainTheme.dp(ctx, 20f), PorcelainTheme.dp(ctx, 11f),
                PorcelainTheme.dp(ctx, 20f), PorcelainTheme.dp(ctx, 11f));
        tv.setClickable(true);
        SpatialTouch.bind(tv);
        return tv;
    }

    private void present(View card, int gravity) {
        if (activeOverlay != null) {
            host.removeView(activeOverlay);
            activeOverlay = null;
        }
        FrameLayout overlay = new FrameLayout(ctx);
        overlay.setBackgroundColor(PorcelainTheme.OVERLAY_SCRIM);
        overlay.setClickable(true);
        overlay.setDefaultFocusHighlightEnabled(false);
        overlay.setOnClickListener(v -> dismiss());

        int hostW = host.getWidth() > 0
                ? host.getWidth()
                : ctx.getResources().getDisplayMetrics().widthPixels;
        int maxW = Math.min(PorcelainTheme.dp(ctx, 360f),
                Math.max(PorcelainTheme.dp(ctx, 240f), hostW - PorcelainTheme.dp(ctx, 32f)));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                maxW > 0 ? maxW : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = gravity;
        int m = PorcelainTheme.dp(ctx, 16f);
        clp.setMargins(m, m, m, m);
        overlay.addView(card, clp);

        overlay.setAlpha(0f);
        card.setAlpha(0f);
        card.setTranslationY(PorcelainTheme.dpF(ctx, 22f));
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
    }
}
