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
import android.view.animation.DecelerateInterpolator;

/**
 * Sleek NovaLink cosmic-sapphire sliding pill toggle switch with smooth 200ms thumb animation.
 */
public class TogglePillView extends View {
    private boolean checked = false;
    private boolean darkMode = false;
    private float thumbProgress = 0f;
    private ValueAnimator animator;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();

    public TogglePillView(Context context) {
        super(context);
        thumbPaint.setColor(Color.WHITE);
        shadowPaint.setColor(0x30000000);
    }

    public void setChecked(boolean isChecked) {
        if (this.checked != isChecked) {
            this.checked = isChecked;
            float target = isChecked ? 1f : 0f;
            if (isAttachedToWindow() && getWidth() > 0) {
                if (animator != null) animator.cancel();
                animator = ValueAnimator.ofFloat(thumbProgress, target);
                animator.setDuration(220);
                animator.setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f));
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
        float inv = 1f - t;
        int a = Math.round(Color.alpha(c0) * inv + Color.alpha(c1) * t);
        int r = Math.round(Color.red(c0) * inv + Color.red(c1) * t);
        int g = Math.round(Color.green(c0) * inv + Color.green(c1) * t);
        int b = Math.round(Color.blue(c0) * inv + Color.blue(c1) * t);
        return Color.argb(a, r, g, b);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = DisplayScaleHelper.dp(getContext(), 48);
        int h = DisplayScaleHelper.dp(getContext(), 28);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float r = h * 0.5f;
        trackRect.set(0, 0, w, h);

        int offColor = darkMode ? 0xFF263248 : 0xFFD0D9E8;
        if (thumbProgress <= 0.01f) {
            trackPaint.setShader(null);
            trackPaint.setColor(offColor);
        } else {
            int startCol = blendColor(offColor, 0xFF3B82F6, thumbProgress);
            int endCol = blendColor(offColor, 0xFF06B6D4, thumbProgress);
            trackPaint.setShader(new LinearGradient(0, 0, w, h, startCol, endCol, Shader.TileMode.CLAMP));
        }
        canvas.drawRoundRect(trackRect, r, r, trackPaint);

        float pad = DisplayScaleHelper.dpf(getContext(), 3f);
        float thumbR = (h - pad * 2f) * 0.5f;
        float minCx = pad + thumbR;
        float maxCx = w - pad - thumbR;
        float cx = minCx + (maxCx - minCx) * thumbProgress;
        float cy = h * 0.5f;

        canvas.drawCircle(cx, cy + DisplayScaleHelper.dpf(getContext(), 1.2f), thumbR, shadowPaint);
        canvas.drawCircle(cx, cy, thumbR, thumbPaint);
    }
}
