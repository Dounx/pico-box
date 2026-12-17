// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.LinearInterpolator;

/**
 * Centerpiece Warm Porcelain 60-tick Sculpted Ceramic Dial.
 *
 * <p>Acts as the single tactile primary trigger on the home view:
 * <ul>
 *   <li>60 engraved Swiss watch ticks around a recessed warm porcelain well;</li>
 *   <li>sculpted matte-white ceramic disc with hardware-accelerated layered contact shadow;</li>
 *   <li>smooth PICO OS raycast hover lift and damped press-into-well depression;</li>
 *   <li>clockwise sweep arc + illuminated ticks + live tabular stopwatch while running;</li>
 *   <li>serene celadon-emerald glaze + subtle expanding ripple when rooted.</li>
 * </ul>
 */
public final class CeramicDialView extends View {

    public enum DialState {
        OFFLINE,
        READY,
        RUNNING,
        KSU_ACTIVE,
        TEMP_ROOT_ACTIVE,
        PARKED,
        MISMATCH
    }

    private DialState state = DialState.READY;
    private String titleText = "一键启用";
    private String subText = "KernelSU · su";

    private long runningStartMs = 0L;
    private boolean hovering = false;
    private boolean pressing = false;
    private boolean interactive = true;
    private OnClickListener pendingClickListener;

    // Smooth animation scalars
    private float discScale = 1f;
    private float targetScale = 1f;
    private float sweepDeg = 0f;
    private float activeFill = 0f;
    private float ripplePhase = 0f;
    private float curR = 24f, curG = 24f, curB = 26f;
    private float dstR = 24f, dstG = 24f, dstB = 26f;

    private long lastFrameMs = 0L;
    private ValueAnimator ticker;

    // Reusable Paints & geometry (zero allocation in onDraw)
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stopwatchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcBounds = new RectF();
    private final RectF glyphRect = new RectF();
    private final Path glyphPath = new Path();

    private Shader cachedDiscReady;
    private Shader cachedDiscJade;
    private Shader cachedDiscAmber;
    private Shader cachedWellShadow;
    private Shader cachedContactShadow;
    private Shader cachedJadeShadow;
    private int cachedW = -1;
    private int cachedH = -1;

    public CeramicDialView(Context context) {
        super(context);
        setDefaultFocusHighlightEnabled(false);
        setClickable(true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                int size = Math.min(view.getWidth(), view.getHeight());
                if (size <= 0) {
                    return;
                }
                int cx = view.getWidth() / 2;
                int cy = view.getHeight() / 2;
                int r = Math.round(size * 0.410f);
                outline.setOval(cx - r, cy - r, cx + r, cy + r);
            }
        });
        setClipToOutline(false);

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);

        glyphPaint.setStyle(Paint.Style.STROKE);
        glyphPaint.setStrokeCap(Paint.Cap.ROUND);
        glyphPaint.setStrokeJoin(Paint.Join.ROUND);

        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        stopwatchPaint.setTextAlign(Paint.Align.CENTER);
        stopwatchPaint.setTypeface(Typeface.MONOSPACE);
        stopwatchPaint.setFontFeatureSettings("tnum");

        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTypeface(Typeface.MONOSPACE);
    }

    @Override
    public void setOnClickListener(OnClickListener l) {
        pendingClickListener = l;
        super.setOnClickListener(interactive ? l : null);
        if (!interactive) {
            setClickable(false);
            setFocusable(false);
        }
    }

    public void setDialState(DialState newState, String title, String subtitle) {
        boolean becameRunning = (newState == DialState.RUNNING && this.state != DialState.RUNNING);
        this.state = newState;
        this.titleText = title != null ? title : "";
        this.subText = subtitle != null ? subtitle : "";

        if (becameRunning) {
            runningStartMs = SystemClock.elapsedRealtime();
        }

        int targetColor;
        switch (newState) {
            case RUNNING:
            case KSU_ACTIVE:
            case TEMP_ROOT_ACTIVE:
                targetColor = PorcelainTheme.JADE;
                break;
            case PARKED:
                targetColor = PorcelainTheme.AMBER;
                break;
            case MISMATCH:
                targetColor = PorcelainTheme.CARMINE;
                break;
            case OFFLINE:
                targetColor = PorcelainTheme.INK_MUTED;
                break;
            case READY:
            default:
                targetColor = PorcelainTheme.INK_PRIMARY;
                break;
        }
        dstR = Color.red(targetColor);
        dstG = Color.green(targetColor);
        dstB = Color.blue(targetColor);

        boolean nextInteractive = (newState != DialState.RUNNING && newState != DialState.MISMATCH);
        this.interactive = nextInteractive;
        super.setOnClickListener(nextInteractive ? pendingClickListener : null);
        setEnabled(nextInteractive);
        setClickable(nextInteractive);
        setFocusable(nextInteractive);
        setImportantForAccessibility(nextInteractive
                ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (!nextInteractive) {
            hovering = false;
            pressing = false;
            targetScale = 1f;
        }
        ensureTicker();
        invalidate();
    }

    public DialState getDialState() {
        return state;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ensureTicker();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopTicker();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE) {
            stopTicker();
        } else if (needsContinuousTicker()) {
            ensureTicker();
        }
    }

    private boolean needsContinuousTicker() {
        return state == DialState.RUNNING
                || state == DialState.KSU_ACTIVE
                || state == DialState.TEMP_ROOT_ACTIVE;
    }

    private void ensureTicker() {
        if (!isAttachedToWindow() || getVisibility() != VISIBLE) {
            return;
        }
        if (ticker != null && ticker.isRunning()) {
            return;
        }
        lastFrameMs = SystemClock.elapsedRealtime();
        ticker = ValueAnimator.ofFloat(0f, 1f);
        ticker.setDuration(1000L);
        ticker.setRepeatCount(ValueAnimator.INFINITE);
        ticker.setInterpolator(new LinearInterpolator());
        ticker.addUpdateListener(a -> stepFrame());
        ticker.start();
    }

    private void stopTicker() {
        if (ticker != null) {
            ticker.cancel();
            ticker = null;
        }
    }

    private void stepFrame() {
        long now = SystemClock.elapsedRealtime();
        float dt = Math.min((now - lastFrameMs) / 1000f, 0.05f);
        lastFrameMs = now;

        boolean dirty = false;

        // Smooth scale interpolation
        float ds = targetScale - discScale;
        if (Math.abs(ds) > 0.0008f) {
            discScale += ds * Math.min(1f, dt * 14f);
            dirty = true;
        } else if (discScale != targetScale) {
            discScale = targetScale;
            dirty = true;
        }

        // Smooth accent color transition
        float dr = dstR - curR, dg = dstG - curG, db = dstB - curB;
        if (Math.abs(dr) + Math.abs(dg) + Math.abs(db) > 0.5f) {
            float k = Math.min(1f, dt * 6.5f);
            curR += dr * k;
            curG += dg * k;
            curB += db * k;
            dirty = true;
        }

        boolean isActive = (state == DialState.KSU_ACTIVE || state == DialState.TEMP_ROOT_ACTIVE);
        float dstFill = isActive ? 1f : 0f;
        if (Math.abs(dstFill - activeFill) > 0.002f) {
            activeFill += (dstFill - activeFill) * Math.min(1f, dt * 6f);
            dirty = true;
        } else {
            activeFill = dstFill;
        }

        if (state == DialState.RUNNING) {
            sweepDeg = (sweepDeg + dt * 142f) % 360f;
            dirty = true;
        } else if (isActive) {
            ripplePhase = (ripplePhase + dt * 0.34f) % 1f;
            dirty = true;
        }

        if (dirty) {
            invalidate();
        } else if (!needsContinuousTicker()) {
            stopTicker();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desired = PorcelainTheme.dp(getContext(), 224f);
        int w = resolveSize(desired, widthMeasureSpec);
        int h = resolveSize(desired, heightMeasureSpec);
        int size = Math.min(w, h);
        setMeasuredDimension(size, size);
    }

    @Override
    public boolean onHoverEvent(MotionEvent event) {
        if (!isEnabled()) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_HOVER_ENTER) {
            hovering = true;
            if (!pressing) {
                targetScale = 1.024f;
                ensureTicker();
            }
        } else if (action == MotionEvent.ACTION_HOVER_EXIT) {
            hovering = false;
            if (!pressing) {
                targetScale = 1f;
                ensureTicker();
            }
        }
        return super.onHoverEvent(event);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            float dx = event.getX() - getWidth() * 0.5f;
            float dy = event.getY() - getHeight() * 0.5f;
            float discR = getWidth() * 0.40f;
            if (dx * dx + dy * dy > discR * discR) {
                return false;
            }
            pressing = true;
            targetScale = 0.952f;
            ensureTicker();
            return true;
        } else if (action == MotionEvent.ACTION_UP) {
            if (pressing) {
                pressing = false;
                targetScale = hovering ? 1.024f : 1f;
                ensureTicker();
                float dx = event.getX() - getWidth() * 0.5f;
                float dy = event.getY() - getHeight() * 0.5f;
                float discR = getWidth() * 0.44f;
                if (dx * dx + dy * dy <= discR * discR) {
                    performClick();
                }
            }
            return true;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            pressing = false;
            targetScale = hovering ? 1.024f : 1f;
            ensureTicker();
            return true;
        }
        return super.onTouchEvent(event);
    }

    private void ensureShaders(int w, int h, float size) {
        if (w == cachedW && h == cachedH) {
            return;
        }
        cachedW = w;
        cachedH = h;
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float wellR = size * 0.41f;
        float discR = size * 0.365f;

        cachedWellShadow = new LinearGradient(
                cx, cy - wellR, cx, cy + wellR,
                new int[]{0xFFDFDCD3, 0xFFEAE7DF, 0xFFF4F2EC},
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP);

        cachedDiscReady = new LinearGradient(
                cx - discR * 0.6f, cy - discR, cx + discR * 0.6f, cy + discR,
                new int[]{0xFFFFFFFF, 0xFFF7F5F0, 0xFFEDE9E0},
                new float[]{0f, 0.62f, 1f},
                Shader.TileMode.CLAMP);

        cachedDiscJade = new LinearGradient(
                cx - discR * 0.6f, cy - discR, cx + discR * 0.6f, cy + discR,
                new int[]{0xFFFFFFFF, PorcelainTheme.JADE_TINT_TOP, PorcelainTheme.JADE_TINT_BOT},
                new float[]{0f, 0.65f, 1f},
                Shader.TileMode.CLAMP);

        cachedDiscAmber = new LinearGradient(
                cx - discR * 0.6f, cy - discR, cx + discR * 0.6f, cy + discR,
                new int[]{PorcelainTheme.AMBER_TINT_TOP, PorcelainTheme.AMBER_TINT_BOT},
                null,
                Shader.TileMode.CLAMP);

        cachedContactShadow = new RadialGradient(
                cx, cy + size * 0.042f, discR * 1.12f,
                new int[]{0x261C1914, 0x121C1914, 0x001C1914},
                new float[]{0.62f, 0.84f, 1f},
                Shader.TileMode.CLAMP);

        cachedJadeShadow = new RadialGradient(
                cx, cy + size * 0.036f, discR * 1.15f,
                new int[]{0x30158F65, 0x14158F65, 0x00158F65},
                new float[]{0.60f, 0.84f, 1f},
                Shader.TileMode.CLAMP);
    }

    private int currentAccent(float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        return Color.argb(a, Math.round(curR), Math.round(curG), Math.round(curB));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth(), getHeight());
        if (size <= 0f) {
            return;
        }
        ensureShaders(getWidth(), getHeight(), size);

        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float wellR = size * 0.410f;
        float discR = size * 0.365f;
        float tickInner = size * 0.442f;
        float tickMinor = size * 0.464f;
        float tickMajor = size * 0.478f;

        boolean isActive = (state == DialState.KSU_ACTIVE || state == DialState.TEMP_ROOT_ACTIVE);

        // 1. Subtle expanding ceramic ripple when rooted
        if (isActive) {
            float rr = wellR + ripplePhase * (size * 0.085f);
            arcPaint.setColor(currentAccent((1f - ripplePhase) * 0.24f));
            arcPaint.setStrokeWidth(size * 0.007f);
            canvas.drawCircle(cx, cy, rr, arcPaint);
        }

        // 2. 60 precision engraved Swiss ticks
        for (int i = 0; i < 60; i++) {
            float deg = i * 6f - 90f;
            double rad = Math.toRadians(deg);
            boolean major = (i % 5 == 0);
            float rOut = major ? tickMajor : tickMinor;

            int color = PorcelainTheme.withAlpha(PorcelainTheme.INK_PRIMARY, major ? 0.20f : 0.10f);
            float lw = size * (major ? 0.0085f : 0.0055f);

            if (state == DialState.RUNNING) {
                float normDeg = (deg + 90f + 360f) % 360f;
                float diff = (normDeg - sweepDeg + 720f) % 360f;
                if (diff > 245f) {
                    float t = (diff - 245f) / 115f;
                    color = currentAccent(0.18f + t * 0.82f);
                    lw = size * (major ? 0.0105f : 0.008f);
                }
            } else if (isActive) {
                color = currentAccent(major ? 0.74f : 0.34f);
                lw = size * (major ? 0.0095f : 0.0062f);
            } else if (state == DialState.PARKED || state == DialState.MISMATCH) {
                color = currentAccent(major ? 0.58f : 0.24f);
            }

            tickPaint.setColor(color);
            tickPaint.setStrokeWidth(lw);
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            canvas.drawLine(
                    cx + cos * tickInner, cy + sin * tickInner,
                    cx + cos * rOut, cy + sin * rOut,
                    tickPaint);
        }

        // 3. Recessed porcelain well
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(cachedWellShadow);
        canvas.drawCircle(cx, cy, wellR, paint);
        paint.setShader(null);

        // 4. Inner bezel progress arc (running sweep or active full ring)
        float arcR = wellR + size * 0.011f;
        arcBounds.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR);
        if (state == DialState.RUNNING) {
            arcPaint.setColor(currentAccent(0.92f));
            arcPaint.setStrokeWidth(size * 0.012f);
            canvas.drawArc(arcBounds, sweepDeg - 90f - 68f, 68f, false, arcPaint);
        } else if (activeFill > 0.02f) {
            arcPaint.setColor(currentAccent(0.55f * activeFill));
            arcPaint.setStrokeWidth(size * 0.010f);
            canvas.drawArc(arcBounds, -90f, 360f * activeFill, false, arcPaint);
        }

        // 5. Sculpted Ceramic Disc (scaled by hover/press physics)
        canvas.save();
        canvas.scale(discScale, discScale, cx, cy);

        // Soft grounded contact shadow (compresses slightly when pressed)
        if (!pressing) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(isActive ? cachedJadeShadow : cachedContactShadow);
            canvas.drawCircle(cx, cy + size * 0.036f, discR * 1.14f, paint);
            paint.setShader(null);
        }

        // Porcelain matte dome fill
        paint.setStyle(Paint.Style.FILL);
        if (isActive) {
            paint.setShader(cachedDiscJade);
        } else if (state == DialState.PARKED) {
            paint.setShader(cachedDiscAmber);
        } else {
            paint.setShader(cachedDiscReady);
        }
        canvas.drawCircle(cx, cy, discR, paint);
        paint.setShader(null);

        // Crisp 1dp specular rim
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1.5f, size * 0.0055f));
        if (isActive) {
            paint.setColor(PorcelainTheme.withAlpha(PorcelainTheme.JADE, 0.28f));
        } else if (state == DialState.PARKED) {
            paint.setColor(PorcelainTheme.withAlpha(PorcelainTheme.AMBER, 0.30f));
        } else {
            paint.setColor(0xF5FFFFFF);
        }
        canvas.drawCircle(cx, cy, discR - paint.getStrokeWidth() * 0.5f, paint);

        // 6. Center Glyph / Stopwatch + Title + Subtitle
        drawDiscContent(canvas, cx, cy, discR, isActive);

        canvas.restore();
    }

    private void drawDiscContent(Canvas canvas, float cx, float cy, float discR, boolean isActive) {
        if (state == DialState.RUNNING) {
            long elapsedMs = Math.max(0L, SystemClock.elapsedRealtime() - runningStartMs);
            long totalTenths = elapsedMs / 100L;
            long mins = totalTenths / 600L;
            long secs = (totalTenths / 10L) % 60L;
            long tenths = totalTenths % 10L;
            String sw = String.format(java.util.Locale.US, "%02d:%02d.%d", mins, secs, tenths);

            stopwatchPaint.setColor(PorcelainTheme.INK_PRIMARY);
            stopwatchPaint.setTextSize(discR * 0.31f);
            canvas.drawText(sw, cx, cy + discR * 0.04f, stopwatchPaint);

            subPaint.setColor(PorcelainTheme.INK_MUTED);
            subPaint.setTextSize(discR * 0.135f);
            canvas.drawText(subText, cx, cy + discR * 0.30f, subPaint);
            return;
        }

        // Vector glyph above title
        float glyphCy = cy - discR * 0.30f;
        float gR = discR * 0.155f;
        glyphPaint.setStrokeWidth(Math.max(2f, discR * 0.028f));

        int glyphColor;
        int titleColor;
        if (isActive) {
            glyphColor = PorcelainTheme.JADE;
            titleColor = PorcelainTheme.JADE_DARK;
        } else if (state == DialState.PARKED) {
            glyphColor = PorcelainTheme.AMBER;
            titleColor = PorcelainTheme.AMBER_DARK;
        } else if (state == DialState.MISMATCH) {
            glyphColor = PorcelainTheme.CARMINE;
            titleColor = PorcelainTheme.CARMINE_DARK;
        } else if (state == DialState.OFFLINE) {
            glyphColor = PorcelainTheme.INK_SECONDARY;
            titleColor = PorcelainTheme.INK_PRIMARY;
        } else {
            glyphColor = PorcelainTheme.INK_PRIMARY;
            titleColor = PorcelainTheme.INK_PRIMARY;
        }
        glyphPaint.setColor(glyphColor);

        if (isActive) {
            // Crisp checkmark
            glyphPath.reset();
            glyphPath.moveTo(cx - gR * 0.78f, glyphCy + gR * 0.05f);
            glyphPath.lineTo(cx - gR * 0.18f, glyphCy + gR * 0.65f);
            glyphPath.lineTo(cx + gR * 0.85f, glyphCy - gR * 0.55f);
            canvas.drawPath(glyphPath, glyphPaint);
        } else if (state == DialState.PARKED) {
            // Circular refresh/reboot arrow
            glyphRect.set(cx - gR, glyphCy - gR, cx + gR, glyphCy + gR);
            canvas.drawArc(glyphRect, -40f, 290f, false, glyphPaint);
            glyphPath.reset();
            glyphPath.moveTo(cx + gR * 0.88f, glyphCy - gR * 0.92f);
            glyphPath.lineTo(cx + gR * 0.88f, glyphCy - gR * 0.25f);
            glyphPath.lineTo(cx + gR * 0.25f, glyphCy - gR * 0.25f);
            canvas.drawPath(glyphPath, glyphPaint);
        } else if (state == DialState.MISMATCH) {
            // Minimal padlock
            float bw = gR * 1.4f;
            float bh = gR * 1.0f;
            glyphRect.set(cx - bw * 0.5f, glyphCy - bh * 0.15f, cx + bw * 0.5f, glyphCy + bh * 0.85f);
            canvas.drawRoundRect(glyphRect, gR * 0.2f, gR * 0.2f, glyphPaint);
            glyphRect.set(cx - gR * 0.42f, glyphCy - gR * 0.85f, cx + gR * 0.42f, glyphCy + gR * 0.05f);
            canvas.drawArc(glyphRect, 180f, 180f, false, glyphPaint);
        } else if (state == DialState.OFFLINE) {
            // Minimal link chain
            canvas.save();
            canvas.rotate(-45f, cx, glyphCy);
            glyphRect.set(cx - gR * 1.05f, glyphCy - gR * 0.38f, cx + gR * 0.15f, glyphCy + gR * 0.38f);
            canvas.drawRoundRect(glyphRect, gR * 0.38f, gR * 0.38f, glyphPaint);
            glyphRect.set(cx - gR * 0.15f, glyphCy - gR * 0.38f, cx + gR * 1.05f, glyphCy + gR * 0.38f);
            canvas.drawRoundRect(glyphRect, gR * 0.38f, gR * 0.38f, glyphPaint);
            canvas.restore();
        } else {
            // Iconic power glyph
            glyphRect.set(cx - gR * 0.88f, glyphCy - gR * 0.88f, cx + gR * 0.88f, glyphCy + gR * 0.88f);
            canvas.drawArc(glyphRect, -54f, 288f, false, glyphPaint);
            canvas.drawLine(cx, glyphCy - gR * 1.08f, cx, glyphCy - gR * 0.10f, glyphPaint);
        }

        // Primary Title
        titlePaint.setColor(titleColor);
        titlePaint.setTextSize(discR * 0.235f);
        canvas.drawText(titleText, cx, cy + discR * 0.15f, titlePaint);

        // Monospace Subtitle
        subPaint.setColor(PorcelainTheme.INK_MUTED);
        subPaint.setTextSize(discR * 0.135f);
        canvas.drawText(subText, cx, cy + discR * 0.40f, subPaint);
    }
}
