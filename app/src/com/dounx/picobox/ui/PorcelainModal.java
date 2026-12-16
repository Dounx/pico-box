// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.graphics.Color;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Shared Warm Porcelain modal overlay host used by all sheet dialogs.
 *
 * <p>Guarantees consistent scrim animation, single-scrim depth choreography
 * when modals stack (e.g. Onboarding &rarr; Wireless ADB), accessibility
 * isolation so only the top modal is focusable, responsive width &amp; height
 * clamping on PICO spatial window resize, default focus highlight suppression,
 * and touch-event blocking during exit animations.</p>
 */
public final class PorcelainModal {

    public interface ScrimDismissGuard {
        boolean canDismissOnScrim();
    }

    private final Context ctx;
    private final FrameLayout host;

    private OverlayContainer activeOverlay;
    private View activeCard;
    private int activeMinWidthDp;
    private int activeMaxWidthDp;
    private float activeMaxHeightRatio;
    private int activeMarginDp;

    private final View.OnLayoutChangeListener hostResizeListener =
            (v, l, t, r, b, ol, ot, or2, ob) -> {
                if ((r - l) != (or2 - ol) || (b - t) != (ob - ot)) {
                    applyCardBounds();
                }
            };

    public PorcelainModal(Context ctx, FrameLayout host) {
        this.ctx = ctx;
        this.host = host;
    }

    public boolean isShowing() {
        return activeOverlay != null;
    }

    public View getOverlayView() {
        return activeOverlay;
    }

    public void present(View card, int gravity, int minWidthDp, int maxWidthDp,
                        float maxHeightRatio, ScrimDismissGuard scrimGuard,
                        Runnable onScrimDismiss) {
        removeActiveImmediately();

        activeMinWidthDp = minWidthDp;
        activeMaxWidthDp = maxWidthDp;
        activeMaxHeightRatio = maxHeightRatio;
        activeMarginDp = 16;
        activeCard = card;

        OverlayContainer underlying = findTopActiveOverlay(host, null);
        boolean stacked = (underlying != null);

        OverlayContainer overlay = new OverlayContainer(ctx);
        overlay.setBackgroundColor(stacked ? Color.TRANSPARENT : PorcelainTheme.OVERLAY_SCRIM);
        overlay.setClickable(true);
        overlay.setDefaultFocusHighlightEnabled(false);
        overlay.setOnClickListener(v -> {
            if (scrimGuard != null && !scrimGuard.canDismissOnScrim()) {
                return;
            }
            if (onScrimDismiss != null) {
                onScrimDismiss.run();
            } else {
                dismiss();
            }
        });

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                computeCardWidth(), ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = gravity;
        int m = PorcelainTheme.dp(ctx, activeMarginDp);
        clp.setMargins(m, m, m, m);
        overlay.addView(card, clp);

        applyCardBounds();
        SpatialTouch.suppressDefaultHighlight(overlay);

        overlay.setAlpha(0f);
        card.setAlpha(0f);
        card.setTranslationY(PorcelainTheme.dpF(ctx, 20f));
        card.setScaleX(0.97f);
        card.setScaleY(0.97f);

        activeOverlay = overlay;
        host.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        host.addOnLayoutChangeListener(hostResizeListener);

        if (underlying != null) {
            setReceded(underlying, true);
        }
        syncHostAccessibility(host);

        overlay.animate().alpha(1f).setDuration(190L).start();
        card.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(255L)
                .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                .start();
    }

    public void dismiss() {
        if (activeOverlay == null) {
            return;
        }
        host.removeOnLayoutChangeListener(hostResizeListener);
        final OverlayContainer overlay = activeOverlay;
        final View card = activeCard;
        activeOverlay = null;
        activeCard = null;

        // Immediately block all taps/hovers inside the exiting modal
        overlay.dismissing = true;
        overlay.setClickable(false);
        overlay.setOnClickListener(null);

        OverlayContainer revealed = findTopActiveOverlay(host, overlay);
        if (revealed != null) {
            setReceded(revealed, false);
        }
        syncHostAccessibility(host);

        if (card != null) {
            card.animate().cancel();
            card.animate()
                    .translationY(PorcelainTheme.dpF(ctx, 16f))
                    .alpha(0f)
                    .setDuration(160L)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .start();
        }
        overlay.animate().cancel();
        overlay.animate()
                .alpha(0f)
                .setDuration(175L)
                .withEndAction(() -> {
                    host.removeView(overlay);
                    syncHostAccessibility(host);
                })
                .start();
    }

    private void removeActiveImmediately() {
        host.removeOnLayoutChangeListener(hostResizeListener);
        if (activeOverlay != null) {
            OverlayContainer prev = activeOverlay;
            prev.dismissing = true;
            prev.animate().cancel();
            if (activeCard != null) {
                activeCard.animate().cancel();
            }
            host.removeView(prev);
            activeOverlay = null;
            activeCard = null;
            OverlayContainer revealed = findTopActiveOverlay(host, null);
            if (revealed != null) {
                setReceded(revealed, false);
            }
            syncHostAccessibility(host);
        }
    }

    private static OverlayContainer findTopActiveOverlay(FrameLayout host, OverlayContainer exclude) {
        for (int i = host.getChildCount() - 1; i >= 0; i--) {
            View child = host.getChildAt(i);
            if (child instanceof OverlayContainer && child != exclude) {
                OverlayContainer oc = (OverlayContainer) child;
                if (!oc.dismissing) {
                    return oc;
                }
            }
        }
        return null;
    }

    private static void setReceded(OverlayContainer overlay, boolean receded) {
        View card = overlay.getChildCount() > 0 ? overlay.getChildAt(0) : null;
        if (card == null) {
            return;
        }
        overlay.receded = receded;
        card.animate().cancel();
        if (receded) {
            card.animate()
                    .alpha(0f)
                    .scaleX(0.95f)
                    .scaleY(0.95f)
                    .setDuration(170L)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .withEndAction(() -> {
                        if (overlay.receded) {
                            card.setVisibility(View.INVISIBLE);
                        }
                    })
                    .start();
        } else {
            card.setVisibility(View.VISIBLE);
            card.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .start();
        }
    }

    /** Ensure only the topmost active modal (or main shell if none) is accessible. */
    private static void syncHostAccessibility(FrameLayout host) {
        OverlayContainer top = findTopActiveOverlay(host, null);
        for (int i = 0; i < host.getChildCount(); i++) {
            View child = host.getChildAt(i);
            if (top == null) {
                if (!(child instanceof OverlayContainer)) {
                    child.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                }
            } else if (child == top) {
                child.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            } else {
                child.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
        }
    }

    private int computeCardWidth() {
        int hostW = host.getWidth() > 0
                ? host.getWidth()
                : ctx.getResources().getDisplayMetrics().widthPixels;
        int avail = Math.max(PorcelainTheme.dp(ctx, activeMinWidthDp),
                hostW - PorcelainTheme.dp(ctx, activeMarginDp * 2));
        return Math.min(PorcelainTheme.dp(ctx, activeMaxWidthDp), avail);
    }

    private int computeMaxCardHeight() {
        int hostH = host.getHeight() > 0
                ? host.getHeight()
                : ctx.getResources().getDisplayMetrics().heightPixels;
        int padded = Math.max(PorcelainTheme.dp(ctx, 240f),
                hostH - PorcelainTheme.dp(ctx, activeMarginDp * 2 + 12));
        if (activeMaxHeightRatio > 0f && activeMaxHeightRatio < 1f) {
            return Math.min(padded, Math.max(PorcelainTheme.dp(ctx, 260f), Math.round(hostH * activeMaxHeightRatio)));
        }
        return padded;
    }

    private void applyCardBounds() {
        if (activeCard == null) {
            return;
        }
        int targetW = computeCardWidth();
        ViewGroup.LayoutParams lp = activeCard.getLayoutParams();
        if (lp != null && lp.width != targetW) {
            lp.width = targetW;
            activeCard.setLayoutParams(lp);
        }
        if (activeCard instanceof PorcelainControls.BoundedLinearLayout) {
            ((PorcelainControls.BoundedLinearLayout) activeCard).setMaxHeightPx(computeMaxCardHeight());
        }
    }

    private static final class OverlayContainer extends FrameLayout {
        boolean dismissing = false;
        boolean receded = false;

        OverlayContainer(Context context) {
            super(context);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            return dismissing || super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean onInterceptHoverEvent(MotionEvent event) {
            return dismissing || super.onInterceptHoverEvent(event);
        }
    }
}
