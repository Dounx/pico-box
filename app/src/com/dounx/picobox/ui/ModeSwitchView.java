// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Warm-stone capsule toggle with a crisp white sliding porcelain thumb
 * for selecting between KernelSU and Temporary Root before triggering.
 */
public final class ModeSwitchView extends FrameLayout {

    public interface OnModeChangedListener {
        void onModeChanged(boolean ksuMode);
    }

    private final View thumb;
    private final TextView leftLabel;
    private final TextView rightLabel;

    private boolean ksuSelected = true;
    private OnModeChangedListener listener;

    public ModeSwitchView(Context context) {
        super(context);
        setDefaultFocusHighlightEnabled(false);
        setClipChildren(false);
        setClipToPadding(false);

        int pad = PorcelainTheme.dp(context, 4f);
        setPadding(pad, pad, pad, pad);
        setBackground(PorcelainTheme.pill(context, PorcelainTheme.SURFACE_STONE, PorcelainTheme.BORDER_SUBTLE));

        // Sliding white porcelain cap
        thumb = new View(context);
        thumb.setBackground(PorcelainTheme.pill(context, PorcelainTheme.SURFACE_WHITE, PorcelainTheme.BORDER_LIGHT));
        thumb.setElevation(PorcelainTheme.dpF(context, 2f));
        thumb.setDefaultFocusHighlightEnabled(false);
        addView(thumb, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Two equal text slots
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setDefaultFocusHighlightEnabled(false);

        leftLabel = makeTabLabel(context, "KernelSU");
        rightLabel = makeTabLabel(context, "临时 Root");

        leftLabel.setOnClickListener(v -> setKsuSelected(true, true));
        rightLabel.setOnClickListener(v -> setKsuSelected(false, true));

        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(
                0, LayoutParams.MATCH_PARENT, 1f);
        row.addView(leftLabel, half);
        row.addView(rightLabel, half);
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        updateTextStyle();
    }

    private TextView makeTabLabel(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setDefaultFocusHighlightEnabled(false);
        SpatialTouch.bind(tv, 1.0f, 0.96f);
        return tv;
    }

    public void setOnModeChangedListener(OnModeChangedListener listener) {
        this.listener = listener;
    }

    public boolean isKsuSelected() {
        return ksuSelected;
    }

    public void setKsuSelected(boolean ksu, boolean notify) {
        if (this.ksuSelected == ksu) {
            return;
        }
        this.ksuSelected = ksu;
        updateTextStyle();
        animateThumb(true);
        if (notify && listener != null) {
            listener.onModeChanged(ksu);
        }
    }

    private void updateTextStyle() {
        leftLabel.setTextColor(ksuSelected ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.INK_SECONDARY);
        leftLabel.setTypeface(Typeface.create(Typeface.SANS_SERIF,
                ksuSelected ? Typeface.BOLD : Typeface.NORMAL));
        rightLabel.setTextColor(!ksuSelected ? PorcelainTheme.INK_PRIMARY : PorcelainTheme.INK_SECONDARY);
        rightLabel.setTypeface(Typeface.create(Typeface.SANS_SERIF,
                !ksuSelected ? Typeface.BOLD : Typeface.NORMAL));
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        int innerW = (right - left) - getPaddingLeft() - getPaddingRight();
        int innerH = (bottom - top) - getPaddingTop() - getPaddingBottom();
        if (innerW > 0 && innerH > 0) {
            int halfW = innerW / 2;
            LayoutParams lp = (LayoutParams) thumb.getLayoutParams();
            if (lp.width != halfW || lp.height != innerH) {
                lp.width = halfW;
                lp.height = innerH;
                thumb.setLayoutParams(lp);
            }
            animateThumb(false);
        }
    }

    private void animateThumb(boolean animate) {
        int innerW = getWidth() - getPaddingLeft() - getPaddingRight();
        if (innerW <= 0) {
            return;
        }
        float targetX = ksuSelected ? 0f : (innerW / 2f);
        thumb.animate().cancel();
        if (animate) {
            thumb.animate()
                    .translationX(targetX)
                    .setDuration(260)
                    .setInterpolator(SpatialTouch.EASE_OUT_EXPO)
                    .start();
        } else {
            thumb.setTranslationX(targetX);
        }
    }
}
