package com.moonshinelink.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Sleek flagship iOS / GT-Pro style sliding pill toggle switch (zero external library dependency).
 */
public class TogglePillView extends View {
    private boolean checked = false;
    private boolean darkMode = false;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();

    public TogglePillView(Context context) {
        super(context);
        thumbPaint.setColor(Color.WHITE);
        shadowPaint.setColor(0x28000000);
    }

    public void setChecked(boolean isChecked) {
        if (this.checked != isChecked) {
            this.checked = isChecked;
            invalidate();
        }
    }

    public boolean isChecked() {
        return checked;
    }

    public void setDarkMode(boolean dark) {
        this.darkMode = dark;
        invalidate();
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

        if (checked) {
            trackPaint.setShader(new LinearGradient(0, 0, w, h, 0xFF14B8A6, 0xFF0D9488, Shader.TileMode.CLAMP));
        } else {
            trackPaint.setShader(null);
            trackPaint.setColor(darkMode ? 0xFF243B4A : 0xFFCBD5E1);
        }
        canvas.drawRoundRect(trackRect, r, r, trackPaint);

        float pad = DisplayScaleHelper.dpf(getContext(), 3f);
        float thumbR = (h - pad * 2f) * 0.5f;
        float cx = checked ? (w - pad - thumbR) : (pad + thumbR);
        float cy = h * 0.5f;

        canvas.drawCircle(cx, cy + DisplayScaleHelper.dpf(getContext(), 1f), thumbR, shadowPaint);
        canvas.drawCircle(cx, cy, thumbR, thumbPaint);
    }
}
