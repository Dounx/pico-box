// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.TimeInterpolator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

/**
 * Spatial VR raycast hover and tactile press micro-interactions.
 * Explicitly disables Android's default gray focus/hover highlight rectangle
 * that causes muddy overlays in PICO OS 6 floating windows.
 */
public final class SpatialTouch {

    public static final TimeInterpolator EASE_OUT_EXPO =
            new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    public static final TimeInterpolator SPRING_REBOUND =
            new OvershootInterpolator(1.35f);

    private SpatialTouch() {
    }

    /** Disable Android's default hover/focus gray highlight on a view subtree. */
    public static void suppressDefaultHighlight(View view) {
        if (view == null) {
            return;
        }
        view.setDefaultFocusHighlightEnabled(false);
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                suppressDefaultHighlight(vg.getChildAt(i));
            }
        }
    }

    /** Attach smooth PICO raycast hover lift + damped tactile press to any clickable View. */
    public static void bind(View view) {
        bind(view, 1.022f, 0.962f);
    }

    public static void bind(View view, float hoverScale, float pressScale) {
        view.setDefaultFocusHighlightEnabled(false);
        view.setStateListAnimator(null);

        final boolean[] hovering = {false};
        final boolean[] pressing = {false};

        view.setOnHoverListener((v, event) -> {
            if (!v.isEnabled()) {
                return false;
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_HOVER_ENTER) {
                hovering[0] = true;
                if (!pressing[0]) {
                    v.animate().cancel();
                    v.animate()
                            .scaleX(hoverScale)
                            .scaleY(hoverScale)
                            .setDuration(150)
                            .setInterpolator(EASE_OUT_EXPO)
                            .start();
                }
            } else if (action == MotionEvent.ACTION_HOVER_EXIT) {
                hovering[0] = false;
                if (!pressing[0]) {
                    v.animate().cancel();
                    v.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(190)
                            .setInterpolator(EASE_OUT_EXPO)
                            .start();
                }
            }
            return false;
        });

        view.setOnTouchListener((v, event) -> {
            if (!v.isEnabled()) {
                return false;
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pressing[0] = true;
                v.animate().cancel();
                v.animate()
                        .scaleX(pressScale)
                        .scaleY(pressScale)
                        .setDuration(85)
                        .setInterpolator(EASE_OUT_EXPO)
                        .start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                pressing[0] = false;
                float target = hovering[0] ? hoverScale : 1f;
                v.animate().cancel();
                v.animate()
                        .scaleX(target)
                        .scaleY(target)
                        .setDuration(240)
                        .setInterpolator(SPRING_REBOUND)
                        .start();
            }
            return false;
        });
    }

    /** Crisp vertical-lift reveal when switching tab panes. */
    public static void revealPane(View pane) {
        float shift = PorcelainTheme.dpF(pane.getContext(), 7f);
        pane.animate().cancel();
        pane.setAlpha(0f);
        pane.setTranslationY(shift);
        pane.setVisibility(View.VISIBLE);
        pane.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220)
                .setInterpolator(EASE_OUT_EXPO)
                .start();
    }
}
