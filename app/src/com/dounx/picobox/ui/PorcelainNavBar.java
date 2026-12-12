// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Quiet editorial bottom navigation ("主控 · 终端 · 日志") with a smooth
 * sliding 2dp charcoal indicator bar and optional unread dot on the Log tab.
 */
public final class PorcelainNavBar extends FrameLayout {

    public interface OnTabSelectedListener {
        void onTabSelected(int index);
    }

    private final TextView[] labels = new TextView[3];
    private final View logDot;
    private final View indicator;
    private int selectedIndex = 0;
    private OnTabSelectedListener listener;
    private ValueAnimator indicatorAnim;

    public PorcelainNavBar(Context context) {
        super(context);
        setDefaultFocusHighlightEnabled(false);
        setClipChildren(false);
        setClipToPadding(false);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setDefaultFocusHighlightEnabled(false);

        String[] names = {"主控", "终端", "日志"};
        int hPad = PorcelainTheme.dp(context, 18f);
        int vPad = PorcelainTheme.dp(context, 12f);

        View dot = null;
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            FrameLayout slot = new FrameLayout(context);
            slot.setDefaultFocusHighlightEnabled(false);
            slot.setMinimumWidth(PorcelainTheme.dp(context, 78f));
            slot.setMinimumHeight(PorcelainTheme.dp(context, 48f));
            slot.setClickable(true);
            SpatialTouch.bind(slot, 1.045f, 0.95f);
            slot.setOnClickListener(v -> selectTab(idx, true));

            TextView tv = new TextView(context);
            tv.setText(names[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            tv.setPadding(hPad, vPad, hPad, vPad);
            tv.setGravity(Gravity.CENTER);
            tv.setDefaultFocusHighlightEnabled(false);
            LayoutParams tvLp = new LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tvLp.gravity = Gravity.CENTER;
            slot.addView(tv, tvLp);
            labels[i] = tv;

            if (i == 2) {
                dot = new View(context);
                dot.setBackground(PorcelainTheme.dot(PorcelainTheme.JADE));
                dot.setVisibility(View.GONE);
                int ds = PorcelainTheme.dp(context, 6f);
                LayoutParams dlp = new LayoutParams(ds, ds);
                dlp.gravity = Gravity.TOP | Gravity.END;
                dlp.topMargin = PorcelainTheme.dp(context, 10f);
                dlp.rightMargin = PorcelainTheme.dp(context, 10f);
                slot.addView(dot, dlp);
            }

            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            int gap = PorcelainTheme.dp(context, 10f);
            slp.setMargins(gap, 0, gap, 0);
            row.addView(slot, slp);
        }
        this.logDot = dot;

        LayoutParams rlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rlp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        addView(row, rlp);

        indicator = new View(context);
        indicator.setBackground(PorcelainTheme.pill(context, PorcelainTheme.INK_PRIMARY, 0));
        LayoutParams ilp = new LayoutParams(
                PorcelainTheme.dp(context, 24f),
                PorcelainTheme.dp(context, 2f));
        ilp.gravity = Gravity.BOTTOM | Gravity.START;
        ilp.bottomMargin = PorcelainTheme.dp(context, 3f);
        addView(indicator, ilp);

        updateStyles();
    }

    public void setOnTabSelectedListener(OnTabSelectedListener listener) {
        this.listener = listener;
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public void setLogUnread(boolean unread) {
        if (logDot != null) {
            logDot.setVisibility(unread && selectedIndex != 2 ? View.VISIBLE : View.GONE);
        }
    }

    public void selectTab(int index, boolean notify) {
        if (index < 0 || index >= labels.length) {
            return;
        }
        boolean changed = (index != selectedIndex);
        selectedIndex = index;
        if (index == 2 && logDot != null) {
            logDot.setVisibility(View.GONE);
        }
        updateStyles();
        moveIndicator(true);
        if (changed && notify && listener != null) {
            listener.onTabSelected(index);
        }
    }

    private void updateStyles() {
        for (int i = 0; i < labels.length; i++) {
            boolean active = (i == selectedIndex);
            labels[i].setTextColor(active ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.INK_MUTED);
            labels[i].setTypeface(Typeface.create(Typeface.SANS_SERIF,
                    active ? Typeface.BOLD : Typeface.NORMAL));
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        moveIndicator(false);
    }

    private void moveIndicator(boolean animate) {
        TextView target = labels[selectedIndex];
        View slot = (View) target.getParent();
        View row = (View) slot.getParent();
        if (slot.getWidth() == 0) {
            return;
        }
        int barW = Math.max(PorcelainTheme.dp(getContext(), 20f),
                slot.getWidth() - PorcelainTheme.dp(getContext(), 28f));
        float targetX = row.getLeft() + slot.getLeft() + (slot.getWidth() - barW) * 0.5f;

        if (indicatorAnim != null) {
            indicatorAnim.cancel();
            indicatorAnim = null;
        }
        if (!animate) {
            LayoutParams lp = (LayoutParams) indicator.getLayoutParams();
            if (lp.width != barW) {
                lp.width = barW;
                indicator.setLayoutParams(lp);
            }
            indicator.setTranslationX(targetX);
            return;
        }

        final float startX = indicator.getTranslationX();
        final int startW = indicator.getWidth() > 0 ? indicator.getWidth() : barW;
        indicatorAnim = ValueAnimator.ofFloat(0f, 1f);
        indicatorAnim.setDuration(260L);
        indicatorAnim.setInterpolator(SpatialTouch.EASE_OUT_EXPO);
        indicatorAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            indicator.setTranslationX(startX + (targetX - startX) * t);
            int w = Math.round(startW + (barW - startW) * t);
            LayoutParams lp = (LayoutParams) indicator.getLayoutParams();
            if (lp.width != w) {
                lp.width = w;
                indicator.setLayoutParams(lp);
            }
        });
        indicatorAnim.start();
    }
}
