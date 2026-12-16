// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Quiet editorial bottom navigation ("主控 · 终端 · 日志") with a layout-free
 * canvas-drawn sliding charcoal indicator bar, smooth label color transitions,
 * and an animated unread dot on the Log tab.
 */
public final class PorcelainNavBar extends FrameLayout {

    public interface OnTabSelectedListener {
        void onTabSelected(int index);
    }

    private final FrameLayout[] slots = new FrameLayout[3];
    private final TextView[] labels = new TextView[3];
    private final int[] labelColors = new int[3];
    private final View logDot;
    private final Paint indicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF indicatorRect = new RectF();
    private final ArgbEvaluator colorEval = new ArgbEvaluator();

    private final float indicatorHeightPx;
    private final float indicatorBottomMarginPx;
    private final float indicatorMinWidthPx;
    private final float indicatorInsetPx;

    private int selectedIndex = 0;
    private OnTabSelectedListener listener;
    private ValueAnimator transitionAnim;

    private boolean indicatorReady = false;
    private float indicatorLeft = 0f;
    private float indicatorWidth = 0f;
    private boolean logUnread = false;

    public PorcelainNavBar(Context context) {
        super(context);
        setWillNotDraw(false);
        setDefaultFocusHighlightEnabled(false);
        setClipChildren(false);
        setClipToPadding(false);

        indicatorHeightPx = PorcelainTheme.dpF(context, 2.5f);
        indicatorBottomMarginPx = PorcelainTheme.dpF(context, 4f);
        indicatorMinWidthPx = PorcelainTheme.dpF(context, 22f);
        indicatorInsetPx = PorcelainTheme.dpF(context, 26f);

        indicatorPaint.setStyle(Paint.Style.FILL);
        indicatorPaint.setColor(PorcelainTheme.INK_PRIMARY);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setClipChildren(false);
        row.setClipToPadding(false);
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
            slot.setBackground(PorcelainTheme.pill(context, Color.TRANSPARENT, 0));
            slot.setClickable(true);
            SpatialTouch.bind(slot, 1.045f, 0.95f);
            slot.setOnClickListener(v -> selectTab(idx, true));
            slots[i] = slot;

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
                dot.setScaleX(0f);
                dot.setScaleY(0f);
                dot.setAlpha(0f);
                int ds = PorcelainTheme.dp(context, 6f);
                LayoutParams dlp = new LayoutParams(ds, ds);
                dlp.gravity = Gravity.TOP | Gravity.END;
                dlp.topMargin = PorcelainTheme.dp(context, 11f);
                dlp.rightMargin = PorcelainTheme.dp(context, 12f);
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

        applyStaticStyles();
    }

    public void setOnTabSelectedListener(OnTabSelectedListener listener) {
        this.listener = listener;
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public void setLogUnread(boolean unread) {
        boolean shouldShow = unread && selectedIndex != 2;
        if (logUnread == shouldShow) {
            return;
        }
        logUnread = shouldShow;
        if (logDot == null) {
            return;
        }
        logDot.animate().cancel();
        if (shouldShow) {
            logDot.setVisibility(View.VISIBLE);
            logDot.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(240L)
                    .setInterpolator(SpatialTouch.SPRING_REBOUND)
                    .start();
        } else {
            logDot.animate()
                    .scaleX(0f)
                    .scaleY(0f)
                    .alpha(0f)
                    .setDuration(140L)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .withEndAction(() -> {
                        if (!logUnread) {
                            logDot.setVisibility(View.GONE);
                        }
                    })
                    .start();
        }
    }

    public void selectTab(int index, boolean notify) {
        if (index < 0 || index >= labels.length || index == selectedIndex) {
            return;
        }
        selectedIndex = index;
        if (index == 2) {
            setLogUnread(false);
        }
        updateTypefacesAndSelection();
        animateToSelected();
        if (notify && listener != null) {
            listener.onTabSelected(index);
        }
    }

    private void applyStaticStyles() {
        for (int i = 0; i < labels.length; i++) {
            boolean active = (i == selectedIndex);
            int color = active ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.INK_MUTED;
            labelColors[i] = color;
            labels[i].setTextColor(color);
            labels[i].setTypeface(active ? PorcelainTheme.SANS_BOLD : PorcelainTheme.SANS_REGULAR);
            slots[i].setSelected(active);
        }
    }

    private void updateTypefacesAndSelection() {
        for (int i = 0; i < labels.length; i++) {
            boolean active = (i == selectedIndex);
            labels[i].setTypeface(active ? PorcelainTheme.SANS_BOLD : PorcelainTheme.SANS_REGULAR);
            slots[i].setSelected(active);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (!indicatorReady || changed) {
            snapIndicatorToSelected();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (transitionAnim != null) {
            transitionAnim.cancel();
            transitionAnim = null;
        }
        if (logDot != null) {
            logDot.animate().cancel();
        }
        super.onDetachedFromWindow();
    }

    private float targetIndicatorWidth(int index) {
        View slot = slots[index];
        return Math.max(indicatorMinWidthPx, slot.getWidth() - indicatorInsetPx);
    }

    private float targetIndicatorLeft(int index, float barW) {
        View slot = slots[index];
        View row = (View) slot.getParent();
        return row.getLeft() + slot.getLeft() + (slot.getWidth() - barW) * 0.5f;
    }

    private void snapIndicatorToSelected() {
        View slot = slots[selectedIndex];
        if (slot.getWidth() <= 0) {
            return;
        }
        if (transitionAnim != null && transitionAnim.isRunning()) {
            transitionAnim.cancel();
            transitionAnim = null;
        }
        indicatorWidth = targetIndicatorWidth(selectedIndex);
        indicatorLeft = targetIndicatorLeft(selectedIndex, indicatorWidth);
        indicatorReady = true;
        applyStaticStyles();
        invalidate();
    }

    private void animateToSelected() {
        View slot = slots[selectedIndex];
        if (slot.getWidth() <= 0 || !indicatorReady) {
            snapIndicatorToSelected();
            return;
        }

        if (transitionAnim != null) {
            transitionAnim.cancel();
            transitionAnim = null;
        }

        final float startX = indicatorLeft;
        final float startW = indicatorWidth;
        final float endW = targetIndicatorWidth(selectedIndex);
        final float endX = targetIndicatorLeft(selectedIndex, endW);
        final int[] startColors = labelColors.clone();
        final int[] endColors = new int[labels.length];
        for (int i = 0; i < labels.length; i++) {
            endColors[i] = (i == selectedIndex) ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.INK_MUTED;
        }

        transitionAnim = ValueAnimator.ofFloat(0f, 1f);
        transitionAnim.setDuration(260L);
        transitionAnim.setInterpolator(SpatialTouch.EASE_OUT_EXPO);
        transitionAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            // Subtle mid-flight elastic stretch (peaks at t=0.5) for tactile glide
            float stretch = (float) Math.sin(t * Math.PI) * Math.min(PorcelainTheme.dpF(getContext(), 10f), Math.abs(endX - startX) * 0.14f);
            float w = startW + (endW - startW) * t + stretch;
            float centerStart = startX + startW * 0.5f;
            float centerEnd = endX + endW * 0.5f;
            float center = centerStart + (centerEnd - centerStart) * t;
            indicatorWidth = w;
            indicatorLeft = center - w * 0.5f;

            for (int i = 0; i < labels.length; i++) {
                int c = (Integer) colorEval.evaluate(t, startColors[i], endColors[i]);
                labelColors[i] = c;
                labels[i].setTextColor(c);
            }
            invalidate();
        });
        transitionAnim.start();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (!indicatorReady || indicatorWidth <= 0f) {
            return;
        }
        float bottom = getHeight() - indicatorBottomMarginPx;
        float top = bottom - indicatorHeightPx;
        float radius = indicatorHeightPx * 0.5f;
        indicatorRect.set(indicatorLeft, top, indicatorLeft + indicatorWidth, bottom);
        canvas.drawRoundRect(indicatorRect, radius, radius, indicatorPaint);
    }
}
