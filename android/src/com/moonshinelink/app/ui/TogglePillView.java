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
import android.view.animation.PathInterpolator;

/**
 * iOS Liquid Glass 50x30dp pill toggle switch with luminous frosted track,
 * crisp Fresnel hairline rim, and smooth capsule thumb matching iOS TogglePillSwitch 1:1.
 */
public class TogglePillView extends View {
    private boolean checked = false;
    private boolean darkMode = false;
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
        shadowPaint.setColor(0x32000000);
        rimPaint.setStyle(Paint.Style.STROKE);
    }

    public void setChecked(boolean isChecked) {
        if (this.checked != isChecked) {
            this.checked = isChecked;
            float target = isChecked ? 1f : 0f;
            if (isAttachedToWindow() && getWidth() > 0 && ValueAnimator.areAnimatorsEnabled()) {
                if (animator != null) animator.cancel();
                animator = ValueAnimator.ofFloat(thumbProgress, target);
                animator.setDuration(220);
                animator.setInterpolator(new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f));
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
        int w = DisplayScaleHelper.dp(getContext(), 50);
        int h = DisplayScaleHelper.dp(getContext(), 30);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float stroke = DisplayScaleHelper.dpf(getContext(), 0.9f);
        float r = h * 0.5f;
        trackRect.set(stroke * 0.5f, stroke * 0.5f, w - stroke * 0.5f, h - stroke * 0.5f);

        int offColor = darkMode ? 0xFF39393D : 0xFFE5E5EA;
        int onColor = darkMode ? 0xFF30D158 : 0xFF34C759; // Apple HIG System Green
        trackPaint.setShader(null);
        trackPaint.setColor(blendColor(offColor, onColor, thumbProgress));
        canvas.drawRoundRect(trackRect, r, r, trackPaint);

        // Delicate hairline border only in Off state for crisp contrast
        rimPaint.setStrokeWidth(stroke);
        int rimCol = blendColor(darkMode ? 0x22FFFFFF : 0x1A000000, 0x00FFFFFF, thumbProgress);
        rimPaint.setColor(rimCol);
        canvas.drawRoundRect(trackRect, r, r, rimPaint);

        // Capsule thumb (26x24dp inside 50x30dp track — exact iOS Liquid Glass geometry)
        float pad = DisplayScaleHelper.dpf(getContext(), 3f);
        float thumbH = h - pad * 2f;
        float thumbW = Math.min(w * 0.52f, thumbH * 1.09f);
        float left = pad + (w - pad * 2f - thumbW) * thumbProgress;
        float thumbR = thumbH * 0.5f;

        thumbRect.set(left, pad + DisplayScaleHelper.dpf(getContext(), 1.1f), left + thumbW, pad + thumbH + DisplayScaleHelper.dpf(getContext(), 1.1f));
        canvas.drawRoundRect(thumbRect, thumbR, thumbR, shadowPaint);

        thumbRect.set(left, pad, left + thumbW, pad + thumbH);
        canvas.drawRoundRect(thumbRect, thumbR, thumbR, thumbPaint);
    }
}
