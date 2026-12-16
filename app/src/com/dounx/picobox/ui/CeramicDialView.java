// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Centerpiece Warm Porcelain 60-tick Sculpted Ceramic Dial.
 *
 * <p>Acts as the single tactile primary trigger on the home view:
 * <ul>
 *   <li>60 engraved Swiss watch ticks around a recessed warm porcelain well;</li>
 *   <li>sculpted matte-white ceramic disc with smooth press-modulated contact shadow;</li>
 *   <li>circular-radius eye-gaze hover detection with a soft celadon focus rim;</li>
 *   <li>clockwise sweep arc + illuminated ticks + live tabular stopwatch while running;</li>
 *   <li>auto-fitted typography that never overflows the circular ceramic dome;</li>
 *   <li>serene celadon-emerald glaze + expanding ripple when rooted, amber glaze when parked,
 *       and rose-porcelain glaze when kernel-mismatched.</li>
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
    private boolean windowVisible = true;

    // Smooth animation scalars
    private float discScale = 1f;
    private float targetScale = 1f;
    private float hoverGlow = 0f;
    private float pressFraction = 0f;
    private float sweepDeg = 0f;
    private float activeFill = 0f;
    private float ripplePhase = 0f;
    private float curR = 24f, curG = 24f, curB = 26f;
    private float dstR = 24f, dstG = 24f, dstB = 26f;

    private long lastFrameMs = 0L;
    private ValueAnimator ticker;

    // Reusable Paints & geometry (zero allocation in onDraw)
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
    private Shader cachedDiscCarmine;
    private Shader cachedWellShadow;
    private Shader cachedContactShadow;
    private Shader cachedJadeShadow;
    private int cachedW = -1;
    private int cachedH = -1;

    public CeramicDialView(Context context) {
        super(context);
        setDefaultFocusHighlightEnabled(false);
        setClickable(true);

        shadowPaint.setStyle(Paint.Style.FILL);

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);

        glyphPaint.setStyle(Paint.Style.STROKE);
        glyphPaint.setStrokeCap(Paint.Cap.ROUND);
        glyphPaint.setStrokeJoin(Paint.Join.ROUND);

        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setTypeface(PorcelainTheme.SANS_BOLD);

        stopwatchPaint.setTextAlign(Paint.Align.CENTER);
        stopwatchPaint.setTypeface(PorcelainTheme.MONO_REGULAR);
        stopwatchPaint.setFontFeatureSettings("tnum");

        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTypeface(PorcelainTheme.MONO_REGULAR);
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

        boolean interactive = (newState != DialState.RUNNING && newState != DialState.MISMATCH);
        setEnabled(interactive);
        setClickable(interactive);
        if (!interactive) {
            hovering = false;
            pressing = false;
            targetScale = 1f;
        }

        String desc = this.titleText.isEmpty() ? this.subText
                : (this.subText.isEmpty() ? this.titleText : this.titleText + "，" + this.subText);
        setContentDescription(desc);

        ensureTicker();
        invalidate();
    }

    public DialState getDialState() {
        return state;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        windowVisible = (getWindowVisibility() == VISIBLE);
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

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        windowVisible = (visibility == VISIBLE);
        if (!windowVisible) {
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
        if (!isAttachedToWindow() || !windowVisible || getVisibility() != VISIBLE) {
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

        // Smooth gaze hover glow
        float dstHover = hovering ? 1f : 0f;
        float dh = dstHover - hoverGlow;
        if (Math.abs(dh) > 0.005f) {
            hoverGlow += dh * Math.min(1f, dt * 13f);
            dirty = true;
        } else if (hoverGlow != dstHover) {
            hoverGlow = dstHover;
            dirty = true;
        }

        // Smooth press depression fraction (modulates contact shadow continuously)
        float dstPress = pressing ? 1f : 0f;
        float dp = dstPress - pressFraction;
        if (Math.abs(dp) > 0.005f) {
            pressFraction += dp * Math.min(1f, dt * 18f);
            dirty = true;
        } else if (pressFraction != dstPress) {
            pressFraction = dstPress;
            dirty = true;
        }

        // Smooth accent color transition with clean snap on convergence
        float dr = dstR - curR, dg = dstG - curG, db = dstB - curB;
        if (Math.abs(dr) + Math.abs(dg) + Math.abs(db) > 0.5f) {
            float k = Math.min(1f, dt * 6.5f);
            curR += dr * k;
            curG += dg * k;
            curB += db * k;
            dirty = true;
        } else if (curR != dstR || curG != dstG || curB != dstB) {
            curR = dstR;
            curG = dstG;
            curB = dstB;
            dirty = true;
        }

        boolean isActive = (state == DialState.KSU_ACTIVE || state == DialState.TEMP_ROOT_ACTIVE);
        float dstFill = isActive ? 1f : 0f;
        if (Math.abs(dstFill - activeFill) > 0.002f) {
            activeFill += (dstFill - activeFill) * Math.min(1f, dt * 6f);
            dirty = true;
        } else if (activeFill != dstFill) {
            activeFill = dstFill;
            dirty = true;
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

    private boolean isInsideDisc(float x, float y, float radiusRatio) {
        float size = Math.min(getWidth(), getHeight());
        float dx = x - getWidth() * 0.5f;
        float dy = y - getHeight() * 0.5f;
        float r = size * radiusRatio;
        return dx * dx + dy * dy <= r * r;
    }

    private void setHovering(boolean next) {
        if (hovering == next) {
            return;
        }
        hovering = next;
        if (!pressing) {
            targetScale = hovering ? 1.026f : 1f;
        }
        ensureTicker();
    }

    @Override
    public boolean onHoverEvent(MotionEvent event) {
        if (!isEnabled()) {
            setHovering(false);
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_MOVE) {
            setHovering(isInsideDisc(event.getX(), event.getY(), 0.42f));
        } else if (action == MotionEvent.ACTION_HOVER_EXIT) {
            setHovering(false);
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
            if (!isInsideDisc(event.getX(), event.getY(), 0.40f)) {
                return false;
            }
            pressing = true;
            targetScale = 0.952f;
            ensureTicker();
            return true;
        } else if (action == MotionEvent.ACTION_UP) {
            if (pressing) {
                pressing = false;
                targetScale = hovering ? 1.026f : 1f;
                ensureTicker();
                if (isInsideDisc(event.getX(), event.getY(), 0.44f)) {
                    performClick();
                }
            }
            return true;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            pressing = false;
            targetScale = hovering ? 1.026f : 1f;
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

        cachedDiscCarmine = new LinearGradient(
                cx - discR * 0.6f, cy - discR, cx + discR * 0.6f, cy + discR,
                new int[]{0xFFFFFFFF, PorcelainTheme.CARMINE_TINT_TOP, PorcelainTheme.CARMINE_TINT_BOT},
                new float[]{0f, 0.62f, 1f},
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

        // Soft grounded contact shadow (smoothly compresses as disc depresses)
        float shadowAlpha = 1f - 0.62f * pressFraction;
        if (shadowAlpha > 0.02f) {
            shadowPaint.setShader(isActive ? cachedJadeShadow : cachedContactShadow);
            shadowPaint.setAlpha(Math.round(shadowAlpha * 255f));
            float shadowDy = size * (0.036f * (1f - 0.55f * pressFraction) + 0.008f * hoverGlow);
            canvas.drawCircle(cx, cy + shadowDy, discR * 1.14f, shadowPaint);
            shadowPaint.setShader(null);
            shadowPaint.setAlpha(255);
        }

        // Porcelain matte dome fill
        paint.setStyle(Paint.Style.FILL);
        if (isActive) {
            paint.setShader(cachedDiscJade);
        } else if (state == DialState.PARKED) {
            paint.setShader(cachedDiscAmber);
        } else if (state == DialState.MISMATCH) {
            paint.setShader(cachedDiscCarmine);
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
        } else if (state == DialState.MISMATCH) {
            paint.setColor(PorcelainTheme.withAlpha(PorcelainTheme.CARMINE, 0.28f));
        } else {
            paint.setColor(0xF5FFFFFF);
        }
        canvas.drawCircle(cx, cy, discR - paint.getStrokeWidth() * 0.5f, paint);

        // Eye-gaze hover focus halo around the ceramic disc
        if (hoverGlow > 0.01f) {
            arcPaint.setColor(PorcelainTheme.withAlpha(PorcelainTheme.JADE, 0.62f * hoverGlow));
            arcPaint.setStrokeWidth(Math.max(2f, size * 0.0095f));
            canvas.drawCircle(cx, cy, discR - arcPaint.getStrokeWidth() * 0.45f, arcPaint);
        }

        // 6. Center Glyph / Stopwatch + Title + Subtitle
        drawDiscContent(canvas, cx, cy, discR, isActive);

        canvas.restore();
    }

    private void drawDiscContent(Canvas canvas, float cx, float cy, float discR, boolean isActive) {
        float maxSubWidth = discR * 1.56f;
        float maxTitleWidth = discR * 1.66f;

        if (state == DialState.RUNNING) {
            long elapsedMs = Math.max(0L, SystemClock.elapsedRealtime() - runningStartMs);
            long totalTenths = elapsedMs / 100L;
            long mins = totalTenths / 600L;
            long secs = (totalTenths / 10L) % 60L;
            long tenths = totalTenths % 10L;
            String sw = String.format(java.util.Locale.US, "%02d:%02d.%d", mins, secs, tenths);

            stopwatchPaint.setColor(PorcelainTheme.INK_PRIMARY);
            drawFittedText(canvas, sw, cx, cy + discR * 0.04f, stopwatchPaint, discR * 0.31f, maxTitleWidth);

            subPaint.setColor(PorcelainTheme.INK_MUTED);
            drawFittedText(canvas, subText, cx, cy + discR * 0.30f, subPaint, discR * 0.135f, maxSubWidth);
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
            // Minimal padlock with cleanly joined shackle legs above the lock body
            float bw = gR * 1.44f;
            float bh = gR * 0.94f;
            float bodyTop = glyphCy - bh * 0.08f;
            glyphRect.set(cx - bw * 0.5f, bodyTop, cx + bw * 0.5f, bodyTop + bh);
            canvas.drawRoundRect(glyphRect, gR * 0.22f, gR * 0.22f, glyphPaint);

            float shackleR = gR * 0.42f;
            float archCy = bodyTop - gR * 0.28f;
            glyphPath.reset();
            glyphPath.moveTo(cx - shackleR, bodyTop);
            glyphPath.lineTo(cx - shackleR, archCy);
            glyphRect.set(cx - shackleR, archCy - shackleR, cx + shackleR, archCy + shackleR);
            glyphPath.arcTo(glyphRect, 180f, 180f, false);
            glyphPath.lineTo(cx + shackleR, bodyTop);
            canvas.drawPath(glyphPath, glyphPaint);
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
        drawFittedText(canvas, titleText, cx, cy + discR * 0.15f, titlePaint, discR * 0.235f, maxTitleWidth);

        // Monospace Subtitle
        subPaint.setColor(PorcelainTheme.INK_MUTED);
        drawFittedText(canvas, subText, cx, cy + discR * 0.40f, subPaint, discR * 0.135f, maxSubWidth);
    }

    /** Shrinks font down to 72% if needed, then ellipsizes so text never escapes the ceramic disc. */
    private static void drawFittedText(Canvas canvas, String text, float cx, float baselineY,
                                       Paint p, float baseSize, float maxWidth) {
        if (text == null || text.isEmpty()) {
            return;
        }
        p.setTextSize(baseSize);
        float w = p.measureText(text);
        if (w <= maxWidth) {
            canvas.drawText(text, cx, baselineY, p);
            return;
        }
        float minSize = baseSize * 0.72f;
        float scaled = Math.max(minSize, baseSize * (maxWidth / w));
        p.setTextSize(scaled);
        if (p.measureText(text) <= maxWidth) {
            canvas.drawText(text, cx, baselineY, p);
            return;
        }
        int end = p.breakText(text, true, Math.max(1f, maxWidth - p.measureText("…")), null);
        String clipped = end > 0 ? text.substring(0, end) + "…" : "…";
        canvas.drawText(clipped, cx, baselineY, p);
    }
}
