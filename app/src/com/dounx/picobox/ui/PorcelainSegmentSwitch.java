// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Warm-porcelain 2-segment capsule switch with a smoothly gliding white thumb,
 * animated label color cross-fade, and pill-shaped spatial gaze halos.
 *
 * <p>Positions the sliding thumb directly inside {@link #onLayout} without
 * calling {@code setLayoutParams}, eliminating redundant layout passes and
 * preventing mid-flight animation cancellations.</p>
 */
public final class PorcelainSegmentSwitch extends FrameLayout {

    public interface OnSegmentSelectedListener {
        void onSegmentSelected(int index);
    }

    private final View thumb;
    private final TextView[] labels = new TextView[2];
    private final int[] currentColors = new int[2];
    private final ArgbEvaluator colorEval = new ArgbEvaluator();
    private final int padPx;

    private int selectedIndex = 0;
    private boolean layoutReady = false;
    private ValueAnimator slideAnim;
    private OnSegmentSelectedListener listener;

    public PorcelainSegmentSwitch(Context context, String leftText, String rightText) {
        super(context);
        setDefaultFocusHighlightEnabled(false);
        setClipChildren(false);
        setClipToPadding(false);

        padPx = PorcelainTheme.dp(context, 4f);
        setPadding(padPx, padPx, padPx, padPx);
        setBackground(PorcelainTheme.pill(context, PorcelainTheme.SURFACE_WELL, PorcelainTheme.BORDER_SUBTLE));

        // Sliding white porcelain cap
        thumb = new View(context);
        thumb.setBackground(PorcelainTheme.pill(context, PorcelainTheme.SURFACE_WHITE, PorcelainTheme.BORDER_LIGHT));
        thumb.setElevation(PorcelainTheme.dpF(context, 2f));
        thumb.setDefaultFocusHighlightEnabled(false);
        addView(thumb, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setElevation(PorcelainTheme.dpF(context, 3f));
        row.setOutlineProvider(null);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setDefaultFocusHighlightEnabled(false);

        labels[0] = makeTabLabel(context, leftText, 0);
        labels[1] = makeTabLabel(context, rightText, 1);

        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(
                0, LayoutParams.MATCH_PARENT, 1f);
        row.addView(labels[0], half);
        row.addView(labels[1], half);
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        applyStaticStyles();
    }

    private TextView makeTabLabel(Context ctx, String text, final int index) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(PorcelainTheme.pill(ctx, Color.TRANSPARENT, 0));
        tv.setClickable(true);
        tv.setDefaultFocusHighlightEnabled(false);
        SpatialTouch.bind(tv, 1.015f, 0.965f, 999f);
        tv.setOnClickListener(v -> {
            if (!isEnabled()) {
                return;
            }
            if (listener != null) {
                listener.onSegmentSelected(index);
            } else {
                setSelectedIndex(index, true);
            }
        });
        return tv;
    }

    public void setOnSegmentSelectedListener(OnSegmentSelectedListener listener) {
        this.listener = listener;
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public void setSelectedIndex(int index, boolean animate) {
        if (index < 0 || index > 1) {
            return;
        }
        boolean changed = (this.selectedIndex != index);
        this.selectedIndex = index;
        updateTypefacesAndSelection();
        if (!layoutReady) {
            applyStaticStyles();
            return;
        }
        if (animate && changed) {
            animateToSelected();
        } else {
            snapToSelected();
        }
    }

    private void applyStaticStyles() {
        for (int i = 0; i < 2; i++) {
            boolean active = (i == selectedIndex);
            int color = active ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.INK_SECONDARY;
            currentColors[i] = color;
            labels[i].setTextColor(color);
            labels[i].setTypeface(active ? PorcelainTheme.SANS_BOLD : PorcelainTheme.SANS_REGULAR);
            labels[i].setSelected(active);
        }
    }

    private void updateTypefacesAndSelection() {
        for (int i = 0; i < 2; i++) {
            boolean active = (i == selectedIndex);
            labels[i].setTypeface(active ? PorcelainTheme.SANS_BOLD : PorcelainTheme.SANS_REGULAR);
            labels[i].setSelected(active);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        int innerW = (right - left) - getPaddingLeft() - getPaddingRight();
        int innerH = (bottom - top) - getPaddingTop() - getPaddingBottom();
        if (innerW > 0 && innerH > 0) {
            int halfW = innerW / 2;
            thumb.layout(padPx, padPx, padPx + halfW, padPx + innerH);
            if (!layoutReady || changed) {
                layoutReady = true;
                if (slideAnim == null || !slideAnim.isRunning()) {
                    snapToSelected();
                }
            }
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (slideAnim != null) {
            slideAnim.cancel();
            slideAnim = null;
        }
        super.onDetachedFromWindow();
    }

    private float targetThumbX() {
        int innerW = getWidth() - getPaddingLeft() - getPaddingRight();
        return selectedIndex == 0 ? 0f : (innerW / 2f);
    }

    private void snapToSelected() {
        if (slideAnim != null) {
            slideAnim.cancel();
            slideAnim = null;
        }
        thumb.setTranslationX(targetThumbX());
        applyStaticStyles();
    }

    private void animateToSelected() {
        if (slideAnim != null) {
            slideAnim.cancel();
            slideAnim = null;
        }
        final float startX = thumb.getTranslationX();
        final float endX = targetThumbX();
        final int[] startColors = currentColors.clone();
        final int[] endColors = new int[]{
                selectedIndex == 0 ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.INK_SECONDARY,
                selectedIndex == 1 ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.INK_SECONDARY
        };

        slideAnim = ValueAnimator.ofFloat(0f, 1f);
        slideAnim.setDuration(250L);
        slideAnim.setInterpolator(SpatialTouch.EASE_OUT_EXPO);
        slideAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            thumb.setTranslationX(startX + (endX - startX) * t);
            for (int i = 0; i < 2; i++) {
                int c = (Integer) colorEval.evaluate(t, startColors[i], endColors[i]);
                currentColors[i] = c;
                labels[i].setTextColor(c);
            }
        });
        slideAnim.start();
    }
}
