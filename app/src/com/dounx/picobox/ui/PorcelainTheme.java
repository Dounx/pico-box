// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;

/**
 * Warm Porcelain (温润陶瓷极简) color palette and Drawable factories.
 * Designed for glare-free visual comfort in PICO OS 6 dark spatial rooms.
 */
public final class PorcelainTheme {

    // ---- Cached Typefaces ----
    public static final Typeface SANS_REGULAR = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
    public static final Typeface SANS_BOLD = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    public static final Typeface MONO_REGULAR = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL);
    public static final Typeface MONO_BOLD = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);

    // ---- Surface Palette ----
    public static final int BG_TOP = 0xFFF5F3EE;
    public static final int BG_BOTTOM = 0xFFEEEBE4;
    public static final int SURFACE_PURE = 0xFFFAF9F6;
    public static final int SURFACE_WHITE = 0xFFFFFFFF;
    public static final int SURFACE_WELL = 0xFFE8E5DD;
    public static final int SURFACE_STONE = 0xFFE6E3DB;
    public static final int SURFACE_CHIP = 0xD9FFFFFF;
    public static final int SURFACE_HOVER = 0x0C18181A;
    public static final int SURFACE_CONSOLE = 0xFF1B1C1F;

    // ---- Borders / Hairlines ----
    public static final int BORDER_SUBTLE = 0x1218181A;
    public static final int BORDER_MEDIUM = 0x1F18181A;
    public static final int BORDER_LIGHT = 0xEBFFFFFF;
    public static final int BORDER_CONSOLE = 0x16FFFFFF;
    public static final int JADE_BORDER = 0x33158F65;
    public static final int AMBER_BORDER = 0x33D97706;

    // ---- Typography ----
    public static final int INK_PRIMARY = 0xFF18181A;
    public static final int INK_SECONDARY = 0xFF6D6A63;
    public static final int INK_MUTED = 0xFF8C8981;
    public static final int INK_FAINT = 0xFFA3A098;
    public static final int INK_ON_DARK = 0xFFF7F5F0;

    // ---- Console Typography ----
    public static final int CONSOLE_TEXT = 0xFFE8E5DE;
    public static final int CONSOLE_DIM = 0xFF7D7F86;
    public static final int CONSOLE_PROMPT = 0xFF5EEAB4;
    public static final int CONSOLE_ERR = 0xFFFB7185;

    // ---- Semantic Accents ----
    public static final int JADE = 0xFF158F65;
    public static final int JADE_DARK = 0xFF126B4C;
    public static final int JADE_TINT_TOP = 0xFFF4FBF7;
    public static final int JADE_TINT_BOT = 0xFFE7F4EC;

    public static final int AMBER = 0xFFD97706;
    public static final int AMBER_DARK = 0xFF92400E;
    public static final int AMBER_TINT_TOP = 0xFFFFFDF8;
    public static final int AMBER_TINT_BOT = 0xFFFDF5E6;

    public static final int CARMINE = 0xFFD63B4C;
    public static final int CARMINE_DARK = 0xFF9F1239;
    public static final int CARMINE_TINT_TOP = 0xFFFFFBFB;
    public static final int CARMINE_TINT_BOT = 0xFFFDF0F2;

    public static final int OVERLAY_SCRIM = 0x52101012;

    private PorcelainTheme() {
    }

    public static int dp(Context ctx, float dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()));
    }

    public static float dpF(Context ctx, float dp) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics());
    }

    public static GradientDrawable windowBackdrop() {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{BG_TOP, BG_BOTTOM});
        return d;
    }

    public static GradientDrawable roundedRect(Context ctx, int fill, int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dpF(ctx, radiusDp));
        if (stroke != 0) {
            d.setStroke(Math.max(1, dp(ctx, 1)), stroke);
        }
        return d;
    }

    public static GradientDrawable pill(Context ctx, int fill, int stroke) {
        return roundedRect(ctx, fill, stroke, 999f);
    }

    public static GradientDrawable sheetSurface(Context ctx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(SURFACE_PURE);
        d.setCornerRadius(dpF(ctx, 26f));
        d.setStroke(Math.max(1, dp(ctx, 1)), BORDER_LIGHT);
        return d;
    }

    public static GradientDrawable dot(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    public static int withAlpha(int rgb, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        return Color.argb(a, Color.red(rgb), Color.green(rgb), Color.blue(rgb));
    }
}
