package com.moonshinelink.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * Obsidian Kinetic (暗曜钛金) & Porcelain Silk (凝脂暖金) 52x30dp kinetic pill toggle switch:
 * - Dark mode ON: brushed champagne gold (#E8C684) -> iridescent cyan-emerald (#3FE3C5) gradient track
 * - Light mode ON: burnished bronze gold (#B8862E) -> deep jade-emerald (#0D9488) gradient track
 * - Elastic spring overshoot animation on thumb travel with subtle tactile halo.
 */
public class TogglePillView extends View {
    private boolean checked = false;
    private boolean darkMode = true;
    private float thumbProgress = 0f;
    private ValueAnimator animator;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final RectF thumbRect = new RectF();

    public TogglePillView(Context context) {
        super(context);
        thumbPaint.setColor(Color.WHITE);
        shadowPaint.setColor(0x36000000);
        rimPaint.setStyle(Paint.Style.STROKE);
    }

    public void setChecked(boolean isChecked) {
        if (this.checked != isChecked) {
            this.checked = isChecked;
            float target = isChecked ? 1f : 0f;
            if (isAttachedToWindow() && getWidth() > 0 && ValueAnimator.areAnimatorsEnabled()) {
                if (animator != null) animator.cancel();
                animator = ValueAnimator.ofFloat(thumbProgress, target);
                animator.setDuration(260);
                animator.setInterpolator(new OvershootInterpolator(1.15f));
                animator.addUpdateListener(a -> {
                    thumbProgress = (Float) a.getAnimatedValue();
                    invalidate();
                });
                animator.start();
            } else {
                thumbProgress = target;
                invalidate();
            }
        }
    }

    public boolean isChecked() {
        return checked;
    }

    public void setDarkMode(boolean dark) {
        this.darkMode = dark;
        invalidate();
    }

    private static int blendColor(int c0, int c1, float t) {
        float tc = Math.max(0f, Math.min(1f, t));
        float inv = 1f - tc;
        int a = Math.round(Color.alpha(c0) * inv + Color.alpha(c1) * tc);
        int r = Math.round(Color.red(c0) * inv + Color.red(c1) * tc);
        int g = Math.round(Color.green(c0) * inv + Color.green(c1) * tc);
        int b = Math.round(Color.blue(c0) * inv + Color.blue(c1) * tc);
        return Color.argb(a, r, g, b);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = DisplayScaleHelper.dp(getContext(), 52);
        int h = DisplayScaleHelper.dp(getContext(), 30);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float stroke = DisplayScaleHelper.dpf(getContext(), 0.95f);
        float r = h * 0.5f;
        float t = Math.max(0f, Math.min(1f, thumbProgress));
        trackRect.set(stroke * 0.5f, stroke * 0.5f, w - stroke * 0.5f, h - stroke * 0.5f);

        int offColor = darkMode ? 0xFF1D2230 : 0xFFE6E1D8;
        int onStart = darkMode ? 0xFFE8C684 : 0xFFB8862E;
        int onEnd = darkMode ? 0xFF3FE3C5 : 0xFF0D9488;
        int cLeft = blendColor(offColor, onStart, t);
        int cRight = blendColor(offColor, onEnd, t);

        trackPaint.setShader(new LinearGradient(trackRect.left, 0f, trackRect.right, 0f, cLeft, cRight, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(trackRect, r, r, trackPaint);

        // Champagne-gold hairline border in Off state -> luminous translucent rim in On state
        rimPaint.setStrokeWidth(stroke);
        int offRim = darkMode ? 0x36E8C684 : 0x2AB8862E;
        int onRim = darkMode ? 0x55FFFFFF : 0x38FFFFFF;
        rimPaint.setColor(blendColor(offRim, onRim, t));
        canvas.drawRoundRect(trackRect, r, r, rimPaint);

        // Smooth kinetic thumb with subtle overshoot stretch
        float pad = DisplayScaleHelper.dpf(getContext(), 3f);
        float thumbH = h - pad * 2f;
        float travelStretch = (float) Math.sin(t * Math.PI) * DisplayScaleHelper.dpf(getContext(), 2.4f);
        float thumbW = Math.min(w * 0.54f, thumbH + travelStretch);
        float clampedPos = Math.max(-0.04f, Math.min(1.04f, thumbProgress));
        float left = pad + (w - pad * 2f - thumbW) * clampedPos;
        left = Math.max(pad * 0.6f, Math.min(w - pad * 0.6f - thumbW, left));
        float thumbR = thumbH * 0.5f;

        thumbRect.set(left, pad + DisplayScaleHelper.dpf(getContext(), 1.1f), left + thumbW, pad + thumbH + DisplayScaleHelper.dpf(getContext(), 1.1f));
        canvas.drawRoundRect(thumbRect, thumbR, thumbR, shadowPaint);

        thumbRect.set(left, pad, left + thumbW, pad + thumbH);
        canvas.drawRoundRect(thumbRect, thumbR, thumbR, thumbPaint);
    }
}
