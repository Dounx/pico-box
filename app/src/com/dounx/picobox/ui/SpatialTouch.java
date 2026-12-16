// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

/**
 * Spatial VR eye-tracking gaze hover and hand-pinch micro-interactions.
 *
 * <p>Provides an unmistakable celadon-jade focus ring, elevation lift, and
 * tactile scale feedback so users at 1.75m can confirm gaze lock before
 * pinching, while suppressing Android's default gray focus rectangle.</p>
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

    /** Attach PICO eye-gaze hover halo + lift + damped pinch press to any clickable View. */
    public static void bind(View view) {
        bind(view, 1.042f, 0.955f);
    }

    public static void bind(View view, float hoverScale, float pressScale) {
        view.setDefaultFocusHighlightEnabled(false);
        view.setStateListAnimator(null);

        final boolean[] hovering = {false};
        final boolean[] pressing = {false};
        final Drawable[] hoverHalo = {null};
        final float liftZ = PorcelainTheme.dpF(view.getContext(), 5f);
        final float pressZ = PorcelainTheme.dpF(view.getContext(), 1f);

        view.setOnHoverListener((v, event) -> {
            if (!v.isEnabled()) {
                return false;
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_HOVER_ENTER) {
                hovering[0] = true;
                if (hoverHalo[0] == null) {
                    hoverHalo[0] = createGazeHalo(v);
                }
                v.setForeground(hoverHalo[0]);
                if (!pressing[0]) {
                    v.animate().cancel();
                    v.animate()
                            .scaleX(hoverScale)
                            .scaleY(hoverScale)
                            .translationZ(liftZ)
                            .setDuration(140)
                            .setInterpolator(EASE_OUT_EXPO)
                            .start();
                }
            } else if (action == MotionEvent.ACTION_HOVER_EXIT) {
                hovering[0] = false;
                v.setForeground(null);
                if (!pressing[0]) {
                    v.animate().cancel();
                    v.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .translationZ(0f)
                            .setDuration(180)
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
                        .translationZ(pressZ)
                        .setDuration(80)
                        .setInterpolator(EASE_OUT_EXPO)
                        .start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                pressing[0] = false;
                float target = hovering[0] ? hoverScale : 1f;
                float targetZ = hovering[0] ? liftZ : 0f;
                v.animate().cancel();
                v.animate()
                        .scaleX(target)
                        .scaleY(target)
                        .translationZ(targetZ)
                        .setDuration(220)
                        .setInterpolator(SPRING_REBOUND)
                        .start();
            }
            return false;
        });
    }

    private static Drawable createGazeHalo(View view) {
        Context ctx = view.getContext();
        float radiusPx = PorcelainTheme.dpF(ctx, 14f);
        Drawable bg = view.getBackground();
        if (bg instanceof GradientDrawable) {
            float r = ((GradientDrawable) bg).getCornerRadius();
            if (r > 0f) {
                radiusPx = r;
            }
        }
        GradientDrawable d = new GradientDrawable();
        d.setColor(PorcelainTheme.withAlpha(PorcelainTheme.JADE, 0.08f));
        d.setCornerRadius(radiusPx);
        d.setStroke(Math.max(2, PorcelainTheme.dp(ctx, 2f)),
                PorcelainTheme.withAlpha(PorcelainTheme.JADE, 0.72f));
        return d;
    }

    /** Crisp vertical-lift reveal when switching tab panes or sheet steps. */
    public static void revealPane(View pane) {
        float shift = PorcelainTheme.dpF(pane.getContext(), 7f);
        pane.animate().cancel();
        pane.setAlpha(0f);
        pane.setTranslationX(0f);
        pane.setTranslationY(shift);
        pane.setVisibility(View.VISIBLE);
        pane.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220)
                .setInterpolator(EASE_OUT_EXPO)
                .start();
    }

    /**
     * Directional cross-slide transition between peer tab panes.
     *
     * @param outgoing  previously active pane (may be null)
     * @param incoming  newly selected pane
     * @param direction +1 when moving toward a higher-index tab, -1 toward a lower-index tab
     */
    public static void switchPane(View outgoing, View incoming, int direction) {
        if (incoming == null || outgoing == incoming) {
            return;
        }
        float slideIn = PorcelainTheme.dpF(incoming.getContext(), 12f) * (direction == 0 ? 1 : direction);
        float slideOut = PorcelainTheme.dpF(incoming.getContext(), 6f) * (direction == 0 ? 1 : direction);

        if (outgoing != null && outgoing.getVisibility() == View.VISIBLE) {
            outgoing.animate().cancel();
            outgoing.animate()
                    .alpha(0f)
                    .translationX(-slideOut)
                    .setDuration(120)
                    .setInterpolator(EASE_OUT_EXPO)
                    .withEndAction(() -> {
                        if (outgoing.getAlpha() <= 0.01f) {
                            outgoing.setVisibility(View.GONE);
                            outgoing.setTranslationX(0f);
                            outgoing.setAlpha(1f);
                        }
                    })
                    .start();
        }

        incoming.animate().cancel();
        incoming.setAlpha(0f);
        incoming.setTranslationX(slideIn);
        incoming.setTranslationY(0f);
        incoming.setVisibility(View.VISIBLE);
        incoming.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(230)
                .setInterpolator(EASE_OUT_EXPO)
                .start();
    }
}
