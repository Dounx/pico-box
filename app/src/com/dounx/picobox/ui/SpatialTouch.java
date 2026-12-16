// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

import java.util.WeakHashMap;

/**
 * Spatial VR eye-tracking gaze hover and hand-pinch micro-interactions.
 *
 * <p>Provides a softly fading celadon-jade focus ring, elevation lift, and
 * tactile scale feedback so users at 1.75m can confirm gaze lock before
 * pinching, while suppressing Android's default gray focus rectangle and
 * preventing stuck hover/press states when views are disabled or detached.</p>
 */
public final class SpatialTouch {

    public static final TimeInterpolator EASE_OUT_EXPO =
            new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    public static final TimeInterpolator SPRING_REBOUND =
            new OvershootInterpolator(1.35f);

    private static final WeakHashMap<View, Binding> BINDINGS = new WeakHashMap<>();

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

    /** Allow hover scale lift and elevation shadows to breathe outside container bounds. */
    public static void disableClipping(ViewGroup group) {
        if (group == null) {
            return;
        }
        group.setClipChildren(false);
        group.setClipToPadding(false);
    }

    /**
     * Toggle enabled state cleanly on a spatially bound view, clearing any
     * active gaze halo or lift scale when disabling so disabled controls never
     * remain stuck in a hovered/pressed appearance.
     */
    public static void setEnabled(View view, boolean enabled) {
        if (view == null) {
            return;
        }
        view.setEnabled(enabled);
        if (!enabled) {
            reset(view);
        }
    }

    /** Immediately clear hover/press visual state on a bound view. */
    public static void reset(View view) {
        if (view == null) {
            return;
        }
        Binding b = BINDINGS.get(view);
        if (b != null) {
            b.resetImmediate(view);
        } else {
            view.animate().cancel();
            view.setScaleX(1f);
            view.setScaleY(1f);
            view.setTranslationZ(0f);
        }
    }

    /** Attach PICO eye-gaze hover halo + lift + damped pinch press to any clickable View. */
    public static void bind(View view) {
        bind(view, 1.042f, 0.955f);
    }

    public static void bind(View view, float hoverScale, float pressScale) {
        bind(view, hoverScale, pressScale, -1f);
    }

    /**
     * Attach spatial hover/press feedback with an explicit halo corner radius
     * in dp (pass {@code < 0} to infer from the view's GradientDrawable background).
     */
    public static void bind(View view, float hoverScale, float pressScale, float haloRadiusDp) {
        view.setDefaultFocusHighlightEnabled(false);
        view.setStateListAnimator(null);

        Binding prev = BINDINGS.remove(view);
        if (prev != null) {
            prev.detach(view);
        }

        final Binding b = new Binding(view, hoverScale, pressScale, haloRadiusDp);
        BINDINGS.put(view, b);

        view.addOnAttachStateChangeListener(b.attachListener);

        view.setOnHoverListener((v, event) -> {
            if (!v.isEnabled()) {
                b.resetImmediate(v);
                return false;
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_HOVER_ENTER) {
                b.hovering = true;
                b.animateHalo(v, true);
                if (!b.pressing) {
                    v.animate().cancel();
                    v.animate()
                            .scaleX(b.hoverScale)
                            .scaleY(b.hoverScale)
                            .translationZ(b.liftZ)
                            .setDuration(140)
                            .setInterpolator(EASE_OUT_EXPO)
                            .start();
                }
            } else if (action == MotionEvent.ACTION_HOVER_EXIT) {
                b.hovering = false;
                b.animateHalo(v, false);
                if (!b.pressing) {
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
                b.resetImmediate(v);
                return false;
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                b.pressing = true;
                v.animate().cancel();
                v.animate()
                        .scaleX(b.pressScale)
                        .scaleY(b.pressScale)
                        .translationZ(b.pressZ)
                        .setDuration(80)
                        .setInterpolator(EASE_OUT_EXPO)
                        .start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                b.pressing = false;
                boolean cancelled = (action == MotionEvent.ACTION_CANCEL);
                float target = b.hovering ? b.hoverScale : 1f;
                float targetZ = b.hovering ? b.liftZ : 0f;
                v.animate().cancel();
                v.animate()
                        .scaleX(target)
                        .scaleY(target)
                        .translationZ(targetZ)
                        .setDuration(cancelled ? 160 : 220)
                        .setInterpolator(cancelled ? EASE_OUT_EXPO : SPRING_REBOUND)
                        .start();
            }
            return false;
        });
    }

    private static final class Binding {
        final float hoverScale;
        final float pressScale;
        final float haloRadiusDp;
        final float liftZ;
        final float pressZ;
        boolean hovering = false;
        boolean pressing = false;
        GradientDrawable hoverHalo;
        ValueAnimator haloAnim;
        int haloAlpha = 0;

        final View.OnAttachStateChangeListener attachListener = new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                resetImmediate(v);
            }
        };

        Binding(View view, float hoverScale, float pressScale, float haloRadiusDp) {
            this.hoverScale = hoverScale;
            this.pressScale = pressScale;
            this.haloRadiusDp = haloRadiusDp;
            Context ctx = view.getContext();
            this.liftZ = PorcelainTheme.dpF(ctx, 5f);
            this.pressZ = PorcelainTheme.dpF(ctx, 1f);
        }

        void detach(View view) {
            view.removeOnAttachStateChangeListener(attachListener);
            resetImmediate(view);
        }

        void resetImmediate(View v) {
            hovering = false;
            pressing = false;
            if (haloAnim != null) {
                haloAnim.cancel();
                haloAnim = null;
            }
            haloAlpha = 0;
            if (hoverHalo != null && v.getForeground() == hoverHalo) {
                v.setForeground(null);
            }
            v.animate().cancel();
            v.setScaleX(1f);
            v.setScaleY(1f);
            v.setTranslationZ(0f);
        }

        void animateHalo(View v, boolean show) {
            if (hoverHalo == null) {
                hoverHalo = createGazeHalo(v, haloRadiusDp);
                hoverHalo.setAlpha(0);
            }
            if (show && v.getForeground() != hoverHalo) {
                v.setForeground(hoverHalo);
            }
            int target = show ? 255 : 0;
            if (haloAlpha == target && haloAnim == null) {
                if (!show && v.getForeground() == hoverHalo) {
                    v.setForeground(null);
                }
                return;
            }
            if (haloAnim != null) {
                haloAnim.cancel();
            }
            final int start = haloAlpha;
            haloAnim = ValueAnimator.ofInt(start, target);
            haloAnim.setDuration(show ? 120L : 160L);
            haloAnim.setInterpolator(EASE_OUT_EXPO);
            haloAnim.addUpdateListener(a -> {
                haloAlpha = (Integer) a.getAnimatedValue();
                if (hoverHalo != null) {
                    hoverHalo.setAlpha(haloAlpha);
                }
                if (haloAlpha == 0 && !hovering && v.getForeground() == hoverHalo) {
                    v.setForeground(null);
                }
            });
            haloAnim.start();
        }
    }

    private static GradientDrawable createGazeHalo(View view, float explicitRadiusDp) {
        Context ctx = view.getContext();
        float radiusPx;
        if (explicitRadiusDp >= 0f) {
            radiusPx = PorcelainTheme.dpF(ctx, explicitRadiusDp);
        } else {
            radiusPx = PorcelainTheme.dpF(ctx, 14f);
            Drawable bg = view.getBackground();
            if (bg instanceof GradientDrawable) {
                float r = ((GradientDrawable) bg).getCornerRadius();
                if (r > 0f) {
                    radiusPx = r;
                }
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

    /** Directional horizontal slide-in reveal for multi-step flows (e.g. onboarding). */
    public static void revealSlide(View pane, int direction) {
        if (direction == 0) {
            revealPane(pane);
            return;
        }
        float shift = PorcelainTheme.dpF(pane.getContext(), 14f) * (direction > 0 ? 1f : -1f);
        pane.animate().cancel();
        pane.setAlpha(0f);
        pane.setTranslationX(shift);
        pane.setTranslationY(0f);
        pane.setVisibility(View.VISIBLE);
        pane.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(230)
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
