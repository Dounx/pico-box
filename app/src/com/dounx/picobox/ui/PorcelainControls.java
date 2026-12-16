// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Shared Warm Porcelain tactile controls reused across sheets and panes:
 * height-bounded modal cards, unified circular close buttons, and pill buttons.
 */
public final class PorcelainControls {

    private PorcelainControls() {
    }

    /**
     * Vertical LinearLayout that enforces a maximum height during measure so
     * scrollable modal cards fit any PICO spatial window without post-layout jumps.
     */
    public static final class BoundedLinearLayout extends LinearLayout {
        private int maxHeightPx = Integer.MAX_VALUE;

        public BoundedLinearLayout(Context context) {
            super(context);
            setOrientation(VERTICAL);
        }

        public void setMaxHeightPx(int maxHeightPx) {
            int clamped = maxHeightPx > 0 ? maxHeightPx : Integer.MAX_VALUE;
            if (this.maxHeightPx != clamped) {
                this.maxHeightPx = clamped;
                requestLayout();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (maxHeightPx < Integer.MAX_VALUE) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                if (mode == MeasureSpec.UNSPECIFIED) {
                    heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST);
                } else if (size > maxHeightPx) {
                    heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, mode);
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    /** Unified circular × close button for modal sheets. */
    public static final class CloseCircleView extends View {
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path xPath = new Path();

        public CloseCircleView(Context context) {
            super(context);
            setContentDescription("关闭");
            setBackground(PorcelainTheme.pill(context, PorcelainTheme.SURFACE_STONE, 0));
            setClickable(true);
            setDefaultFocusHighlightEnabled(false);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeWidth(PorcelainTheme.dpF(context, 2.0f));
            strokePaint.setColor(PorcelainTheme.INK_SECONDARY);

            SpatialTouch.bind(this, 1.07f, 0.93f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float arm = Math.min(getWidth(), getHeight()) * 0.135f;
            xPath.reset();
            xPath.moveTo(cx - arm, cy - arm);
            xPath.lineTo(cx + arm, cy + arm);
            xPath.moveTo(cx + arm, cy - arm);
            xPath.lineTo(cx - arm, cy + arm);
            canvas.drawPath(xPath, strokePaint);
        }
    }

    public static BoundedLinearLayout makeSheetCard(Context ctx, int padHDp, int padVDp, float elevationDp) {
        BoundedLinearLayout card = new BoundedLinearLayout(ctx);
        int ph = PorcelainTheme.dp(ctx, padHDp);
        int pv = PorcelainTheme.dp(ctx, padVDp);
        card.setPadding(ph, pv, ph, pv);
        card.setBackground(PorcelainTheme.sheetSurface(ctx));
        card.setElevation(PorcelainTheme.dpF(ctx, elevationDp));
        card.setClickable(true); // absorb taps so scrim doesn't trigger through card
        card.setDefaultFocusHighlightEnabled(false);
        return card;
    }

    public static TextView makePillButton(Context ctx, String text, int bg, int fg,
                                          int minHeightDp, int minWidthDp,
                                          int hPadDp, int vPadDp, float textSizeSp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp);
        tv.setTypeface(PorcelainTheme.SANS_BOLD);
        tv.setTextColor(fg);
        tv.setGravity(Gravity.CENTER);
        if (minHeightDp > 0) {
            tv.setMinHeight(PorcelainTheme.dp(ctx, minHeightDp));
        }
        if (minWidthDp > 0) {
            tv.setMinWidth(PorcelainTheme.dp(ctx, minWidthDp));
        }
        tv.setBackground(PorcelainTheme.pill(ctx, bg, 0));
        tv.setPadding(
                PorcelainTheme.dp(ctx, hPadDp), PorcelainTheme.dp(ctx, vPadDp),
                PorcelainTheme.dp(ctx, hPadDp), PorcelainTheme.dp(ctx, vPadDp));
        tv.setClickable(true);
        SpatialTouch.bind(tv);
        return tv;
    }

    /**
     * Applies a Warm Porcelain rounded background to an EditText and highlights
     * its stroke in celadon-jade while focused so VR keyboard focus is obvious.
     */
    public static void bindInputFocusBorder(EditText et, int fillColor, int idleStrokeColor, float radiusDp) {
        Context ctx = et.getContext();
        int idleWidth = Math.max(1, PorcelainTheme.dp(ctx, 1f));
        int focusWidth = Math.max(2, PorcelainTheme.dp(ctx, 2f));
        int focusStroke = PorcelainTheme.withAlpha(PorcelainTheme.JADE, 0.72f);

        GradientDrawable bg = PorcelainTheme.roundedRect(ctx, fillColor, idleStrokeColor, radiusDp);
        et.setBackground(bg);
        et.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                bg.setStroke(focusWidth, focusStroke);
            } else {
                bg.setStroke(idleWidth, idleStrokeColor);
            }
        });
    }
}
