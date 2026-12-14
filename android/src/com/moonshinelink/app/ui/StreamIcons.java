package com.moonshinelink.app.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * Crisp minimalist geometric vector icon drawables for MoonShineLink v3.1 remote control UI.
 * Uniform rounded strokes, razor-sharp at any display density, zero emoji inconsistency.
 */
public final class StreamIcons {
    public static final int SLIDERS    = 1;  // 操作 (control center)
    public static final int KEYBOARD   = 2;  // 键盘
    public static final int DESKTOP    = 3;  // 显示桌面
    public static final int WINDOWS    = 4;  // 展示所有窗口
    public static final int EXIT       = 5;  // 退出远控
    public static final int ROTATE     = 6;  // 旋转屏幕
    public static final int SOUND_ON   = 7;  // 声音开
    public static final int SOUND_OFF  = 8;  // 声音关
    public static final int KEYMAP     = 9;  // 启用按键映射
    public static final int DISPLAY    = 10; // 显示
    public static final int SHIELD     = 11; // 安全
    public static final int GAMEPAD    = 12; // 外设与按键
    public static final int MORE       = 13; // 更多
    public static final int SYSTEM     = 14; // 系统快捷操作
    public static final int BACK       = 15; // 返回 <
    public static final int CHEVRON    = 16; // 箭头 >
    public static final int LOCK       = 17; // 锁屏
    public static final int MUTE_HOST  = 18; // 被控端静音
    public static final int PRIVACY    = 19; // 防窥黑屏
    public static final int FILE_XFER  = 20; // 文件传输
    public static final int NETWORK    = 21; // 网络状态
    public static final int BOOST      = 22; // 智能加速
    public static final int PIP        = 23; // 小窗模式
    public static final int AUTOHIDE   = 24; // 自动隐藏工具栏
    public static final int CUTOUT     = 25; // 自适应防遮挡
    public static final int EDIT_KEYS  = 26; // 按键编辑
    public static final int SCAN       = 27; // 扫码
    public static final int LINK       = 28; // 口令连接
    public static final int SETTINGS   = 29; // 设置齿轮
    public static final int MOON       = 30; // 深色主题
    public static final int SUN        = 31; // 浅色主题
    public static final int TOUCH      = 32; // 触控方式
    public static final int QUALITY    = 33; // 画质
    public static final int RULER         = 34; // 界面缩放
    public static final int CLOUD         = 35; // 云/异地组网
    public static final int USER_CHECK    = 36; // 我的
    public static final int TERMINAL      = 37; // 终端
    public static final int PLAY_SCREEN   = 38; // 观看模式
    public static final int PLUS          = 39; // 添加 +
    public static final int WINDOWS_BADGE = 40; // Windows 4格图标
    public static final int CHEVRON_UP    = 41; // 上箭头 ^
    public static final int CHEVRON_DOWN  = 42; // 下箭头 v
    public static final int DEVICES_DUAL  = 43; // 我的设备(电脑+手机)
    public static final int MORE_VERT     = 44; // 竖三点 ⋮

    private StreamIcons() {}

    public static Drawable create(int kind, int color, int sizePx) {
        return new VectorDrawable(kind, color, sizePx);
    }

    private static final class VectorDrawable extends Drawable {
        private final int kind;
        private final int sizePx;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final Path path = new Path();

        VectorDrawable(int kind, int color, int sizePx) {
            this.kind = kind;
            this.sizePx = sizePx;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(color);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
        }

        @Override public int getIntrinsicWidth() { return sizePx; }
        @Override public int getIntrinsicHeight() { return sizePx; }
        @Override public void setAlpha(int alpha) { stroke.setAlpha(alpha); fill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { stroke.setColorFilter(cf); fill.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height());
            if (s <= 0f) s = sizePx;
            float ox = b.left + (b.width() - s) * 0.5f;
            float oy = b.top + (b.height() - s) * 0.5f;
            float u = s / 24f;
            stroke.setStrokeWidth(Math.max(1.6f, 1.85f * u));

            c.save();
            c.translate(ox, oy);
            switch (kind) {
                case SLIDERS: {
                    // Two rounded pill sliders (matches "操作" dock icon)
                    rf.set(3 * u, 5 * u, 21 * u, 10.5f * u);
                    c.drawRoundRect(rf, 2.8f * u, 2.8f * u, stroke);
                    c.drawCircle(15.8f * u, 7.75f * u, 1.55f * u, fill);
                    rf.set(3 * u, 13.5f * u, 21 * u, 19 * u);
                    c.drawRoundRect(rf, 2.8f * u, 2.8f * u, stroke);
                    c.drawCircle(8.2f * u, 16.25f * u, 1.55f * u, fill);
                    break;
                }
                case KEYBOARD: {
                    rf.set(2.5f * u, 5.5f * u, 21.5f * u, 18.5f * u);
                    c.drawRoundRect(rf, 2.6f * u, 2.6f * u, stroke);
                    for (int i = 0; i < 4; i++) {
                        c.drawCircle((6.2f + i * 3.85f) * u, 9.6f * u, 0.95f * u, fill);
                        c.drawCircle((6.2f + i * 3.85f) * u, 12.6f * u, 0.95f * u, fill);
                    }
                    c.drawLine(7.5f * u, 15.6f * u, 16.5f * u, 15.6f * u, stroke);
                    break;
                }
                case DESKTOP: {
                    rf.set(3 * u, 4 * u, 21 * u, 16.2f * u);
                    c.drawRoundRect(rf, 2.4f * u, 2.4f * u, stroke);
                    c.drawLine(8 * u, 20 * u, 16 * u, 20 * u, stroke);
                    c.drawLine(12 * u, 16.2f * u, 12 * u, 20 * u, stroke);
                    c.drawLine(6.2f * u, 13.2f * u, 17.8f * u, 13.2f * u, stroke);
                    break;
                }
                case WINDOWS: {
                    rf.set(3 * u, 4 * u, 10.6f * u, 11.2f * u);
                    c.drawRoundRect(rf, 1.8f * u, 1.8f * u, stroke);
                    rf.set(13.4f * u, 4 * u, 21 * u, 11.2f * u);
                    c.drawRoundRect(rf, 1.8f * u, 1.8f * u, stroke);
                    rf.set(3 * u, 13.4f * u, 10.6f * u, 20 * u);
                    c.drawRoundRect(rf, 1.8f * u, 1.8f * u, stroke);
                    rf.set(13.4f * u, 13.4f * u, 21 * u, 20 * u);
                    c.drawRoundRect(rf, 1.8f * u, 1.8f * u, stroke);
                    break;
                }
                case EXIT: {
                    path.reset();
                    path.moveTo(13 * u, 4.5f * u);
                    path.lineTo(6 * u, 4.5f * u);
                    path.lineTo(6 * u, 19.5f * u);
                    path.lineTo(13 * u, 19.5f * u);
                    c.drawPath(path, stroke);
                    c.drawLine(10.5f * u, 12 * u, 19.5f * u, 12 * u, stroke);
                    path.reset();
                    path.moveTo(16.2f * u, 8.6f * u);
                    path.lineTo(19.6f * u, 12 * u);
                    path.lineTo(16.2f * u, 15.4f * u);
                    c.drawPath(path, stroke);
                    break;
                }
                case ROTATE: {
                    rf.set(4 * u, 5 * u, 12.2f * u, 19 * u);
                    c.drawRoundRect(rf, 2 * u, 2 * u, stroke);
                    rf.set(11.8f * u, 12.2f * u, 20.5f * u, 19 * u);
                    c.drawRoundRect(rf, 1.8f * u, 1.8f * u, stroke);
                    rf.set(13.2f * u, 4.5f * u, 20 * u, 11.3f * u);
                    c.drawArc(rf, -80, 120, false, stroke);
                    break;
                }
                case SOUND_ON: {
                    path.reset();
                    path.moveTo(4 * u, 9.2f * u);
                    path.lineTo(8.2f * u, 9.2f * u);
                    path.lineTo(13 * u, 5 * u);
                    path.lineTo(13 * u, 19 * u);
                    path.lineTo(8.2f * u, 14.8f * u);
                    path.lineTo(4 * u, 14.8f * u);
                    path.close();
                    c.drawPath(path, fill);
                    rf.set(13 * u, 8.2f * u, 18 * u, 15.8f * u);
                    c.drawArc(rf, -52, 104, false, stroke);
                    rf.set(13.5f * u, 5.2f * u, 21.2f * u, 18.8f * u);
                    c.drawArc(rf, -52, 104, false, stroke);
                    break;
                }
                case SOUND_OFF: {
                    path.reset();
                    path.moveTo(4 * u, 9.2f * u);
                    path.lineTo(8.2f * u, 9.2f * u);
                    path.lineTo(12.8f * u, 5.2f * u);
                    path.lineTo(12.8f * u, 18.8f * u);
                    path.lineTo(8.2f * u, 14.8f * u);
                    path.lineTo(4 * u, 14.8f * u);
                    path.close();
                    c.drawPath(path, stroke);
                    c.drawLine(16 * u, 9.2f * u, 20.6f * u, 14.8f * u, stroke);
                    c.drawLine(20.6f * u, 9.2f * u, 16 * u, 14.8f * u, stroke);
                    break;
                }
                case KEYMAP: {
                    rf.set(3.5f * u, 3.5f * u, 20.5f * u, 20.5f * u);
                    c.drawRoundRect(rf, 3.2f * u, 3.2f * u, stroke);
                    path.reset();
                    path.moveTo(8.6f * u, 16.5f * u);
                    path.lineTo(12 * u, 7.5f * u);
                    path.lineTo(15.4f * u, 16.5f * u);
                    c.drawPath(path, stroke);
                    c.drawLine(9.8f * u, 13.8f * u, 14.2f * u, 13.8f * u, stroke);
                    break;
                }
                case DISPLAY: {
                    rf.set(3 * u, 4.5f * u, 21 * u, 16.2f * u);
                    c.drawRoundRect(rf, 2.4f * u, 2.4f * u, stroke);
                    c.drawLine(8.5f * u, 19.8f * u, 15.5f * u, 19.8f * u, stroke);
                    c.drawLine(12 * u, 16.2f * u, 12 * u, 19.8f * u, stroke);
                    break;
                }
                case SHIELD: {
                    path.reset();
                    path.moveTo(12 * u, 3.2f * u);
                    path.lineTo(19.5f * u, 6.2f * u);
                    path.lineTo(19.5f * u, 12.2f * u);
                    path.quadTo(19.5f * u, 18.2f * u, 12 * u, 21 * u);
                    path.quadTo(4.5f * u, 18.2f * u, 4.5f * u, 12.2f * u);
                    path.lineTo(4.5f * u, 6.2f * u);
                    path.close();
                    c.drawPath(path, stroke);
                    path.reset();
                    path.moveTo(9.2f * u, 12.2f * u);
                    path.lineTo(11.2f * u, 14.4f * u);
                    path.lineTo(15.2f * u, 9.8f * u);
                    c.drawPath(path, stroke);
                    break;
                }
                case GAMEPAD: {
                    rf.set(2.8f * u, 6.5f * u, 21.2f * u, 17.8f * u);
                    c.drawRoundRect(rf, 5.2f * u, 5.2f * u, stroke);
                    c.drawLine(6.6f * u, 12.1f * u, 10.2f * u, 12.1f * u, stroke);
                    c.drawLine(8.4f * u, 10.3f * u, 8.4f * u, 13.9f * u, stroke);
                    c.drawCircle(15.5f * u, 10.8f * u, 1.05f * u, fill);
                    c.drawCircle(17.7f * u, 13.2f * u, 1.05f * u, fill);
                    break;
                }
                case MORE: {
                    c.drawCircle(7.8f * u, 7.8f * u, 2.7f * u, stroke);
                    c.drawCircle(16.2f * u, 7.8f * u, 2.7f * u, stroke);
                    c.drawCircle(7.8f * u, 16.2f * u, 2.7f * u, stroke);
                    c.drawCircle(16.2f * u, 16.2f * u, 2.7f * u, stroke);
                    break;
                }
                case SYSTEM: {
                    rf.set(3.5f * u, 3.5f * u, 10.8f * u, 10.8f * u);
                    c.drawRoundRect(rf, 1.6f * u, 1.6f * u, fill);
                    rf.set(13.2f * u, 3.5f * u, 20.5f * u, 10.8f * u);
                    c.drawRoundRect(rf, 1.6f * u, 1.6f * u, fill);
                    rf.set(3.5f * u, 13.2f * u, 10.8f * u, 20.5f * u);
                    c.drawRoundRect(rf, 1.6f * u, 1.6f * u, fill);
                    rf.set(13.2f * u, 13.2f * u, 20.5f * u, 20.5f * u);
                    c.drawRoundRect(rf, 1.6f * u, 1.6f * u, fill);
                    break;
                }
                case BACK: {
                    path.reset();
                    path.moveTo(15 * u, 5.2f * u);
                    path.lineTo(8.5f * u, 12 * u);
                    path.lineTo(15 * u, 18.8f * u);
                    c.drawPath(path, stroke);
                    break;
                }
                case CHEVRON: {
                    path.reset();
                    path.moveTo(9.2f * u, 6.2f * u);
                    path.lineTo(15.2f * u, 12 * u);
                    path.lineTo(9.2f * u, 17.8f * u);
                    c.drawPath(path, stroke);
                    break;
                }
                case LOCK: {
                    rf.set(5 * u, 10.2f * u, 19 * u, 20.2f * u);
                    c.drawRoundRect(rf, 2.5f * u, 2.5f * u, stroke);
                    rf.set(8 * u, 4.2f * u, 16 * u, 13.2f * u);
                    c.drawArc(rf, 180, 180, false, stroke);
                    c.drawCircle(12 * u, 15.2f * u, 1.5f * u, fill);
                    break;
                }
                case MUTE_HOST: {
                    rf.set(3 * u, 5.2f * u, 21 * u, 18.8f * u);
                    c.drawRoundRect(rf, 2.6f * u, 2.6f * u, stroke);
                    path.reset();
                    path.moveTo(6.2f * u, 10.2f * u);
                    path.lineTo(8.8f * u, 10.2f * u);
                    path.lineTo(11.6f * u, 7.8f * u);
                    path.lineTo(11.6f * u, 16.2f * u);
                    path.lineTo(8.8f * u, 13.8f * u);
                    path.lineTo(6.2f * u, 13.8f * u);
                    path.close();
                    c.drawPath(path, fill);
                    c.drawLine(14.5f * u, 9.8f * u, 18.4f * u, 14.2f * u, stroke);
                    c.drawLine(18.4f * u, 9.8f * u, 14.5f * u, 14.2f * u, stroke);
                    break;
                }
                case PRIVACY: {
                    rf.set(3 * u, 5.2f * u, 21 * u, 18.8f * u);
                    c.drawRoundRect(rf, 2.6f * u, 2.6f * u, stroke);
                    rf.set(7 * u, 8.5f * u, 17 * u, 14.5f * u);
                    c.drawArc(rf, 10, 160, false, stroke);
                    c.drawLine(12 * u, 14.5f * u, 12 * u, 16.5f * u, stroke);
                    c.drawLine(8.8f * u, 13.8f * u, 7.6f * u, 15.5f * u, stroke);
                    c.drawLine(15.2f * u, 13.8f * u, 16.4f * u, 15.5f * u, stroke);
                    break;
                }
                case FILE_XFER: {
                    path.reset();
                    path.moveTo(3.5f * u, 6 * u);
                    path.lineTo(9.5f * u, 6 * u);
                    path.lineTo(11.4f * u, 8.4f * u);
                    path.lineTo(20.5f * u, 8.4f * u);
                    path.lineTo(20.5f * u, 18.5f * u);
                    path.lineTo(3.5f * u, 18.5f * u);
                    path.close();
                    c.drawPath(path, stroke);
                    c.drawLine(9 * u, 13.5f * u, 15.5f * u, 13.5f * u, stroke);
                    c.drawLine(13.2f * u, 11.4f * u, 15.5f * u, 13.5f * u, stroke);
                    c.drawLine(13.2f * u, 15.6f * u, 15.5f * u, 13.5f * u, stroke);
                    break;
                }
                case NETWORK: {
                    c.drawCircle(12 * u, 12 * u, 8.4f * u, stroke);
                    c.drawLine(3.6f * u, 12 * u, 20.4f * u, 12 * u, stroke);
                    rf.set(8.2f * u, 3.6f * u, 15.8f * u, 20.4f * u);
                    c.drawOval(rf, stroke);
                    break;
                }
                case BOOST: {
                    c.drawCircle(12 * u, 12 * u, 8.4f * u, stroke);
                    c.drawLine(8 * u, 10 * u, 16 * u, 10 * u, stroke);
                    c.drawLine(13.5f * u, 7.8f * u, 16 * u, 10 * u, stroke);
                    c.drawLine(16 * u, 14 * u, 8 * u, 14 * u, stroke);
                    c.drawLine(10.5f * u, 16.2f * u, 8 * u, 14 * u, stroke);
                    break;
                }
                case PIP: {
                    rf.set(3 * u, 5 * u, 21 * u, 19 * u);
                    c.drawRoundRect(rf, 2.4f * u, 2.4f * u, stroke);
                    rf.set(11.8f * u, 11.5f * u, 18.6f * u, 16.6f * u);
                    c.drawRoundRect(rf, 1.4f * u, 1.4f * u, fill);
                    break;
                }
                case AUTOHIDE: {
                    rf.set(4 * u, 4 * u, 20 * u, 20 * u);
                    c.drawArc(rf, -30, 60, false, stroke);
                    c.drawArc(rf, 150, 60, false, stroke);
                    rf.set(7.2f * u, 9.2f * u, 16.8f * u, 14.8f * u);
                    c.drawArc(rf, 10, 160, false, stroke);
                    break;
                }
                case CUTOUT: {
                    rf.set(3 * u, 5.2f * u, 21 * u, 18.8f * u);
                    c.drawRoundRect(rf, 2.6f * u, 2.6f * u, stroke);
                    c.drawLine(7.5f * u, 5.2f * u, 7.5f * u, 18.8f * u, stroke);
                    c.drawLine(16.5f * u, 5.2f * u, 16.5f * u, 18.8f * u, stroke);
                    break;
                }
                case EDIT_KEYS: {
                    path.reset();
                    path.moveTo(4.5f * u, 19.5f * u);
                    path.lineTo(6.2f * u, 14.2f * u);
                    path.lineTo(15.6f * u, 4.8f * u);
                    path.lineTo(19.2f * u, 8.4f * u);
                    path.lineTo(9.8f * u, 17.8f * u);
                    path.close();
                    c.drawPath(path, stroke);
                    break;
                }
                case SCAN: {
                    // Minimalist QR scan frame (matches Image 2 top-right scan icon!)
                    float m = 4.2f * u, len = 4.2f * u;
                    path.reset();
                    path.moveTo(m, m + len); path.lineTo(m, m); path.lineTo(m + len, m);
                    path.moveTo(24 * u - m - len, m); path.lineTo(24 * u - m, m); path.lineTo(24 * u - m, m + len);
                    path.moveTo(m, 24 * u - m - len); path.lineTo(m, 24 * u - m); path.lineTo(m + len, 24 * u - m);
                    path.moveTo(24 * u - m - len, 24 * u - m); path.lineTo(24 * u - m, 24 * u - m); path.lineTo(24 * u - m, 24 * u - m - len);
                    c.drawPath(path, stroke);
                    c.drawLine(6.5f * u, 12 * u, 17.5f * u, 12 * u, stroke);
                    break;
                }
                case LINK: {
                    rf.set(3.5f * u, 8.2f * u, 13.2f * u, 15.8f * u);
                    c.drawRoundRect(rf, 3.8f * u, 3.8f * u, stroke);
                    rf.set(10.8f * u, 8.2f * u, 20.5f * u, 15.8f * u);
                    c.drawRoundRect(rf, 3.8f * u, 3.8f * u, stroke);
                    break;
                }
                case SETTINGS: {
                    c.drawCircle(12 * u, 12 * u, 3.3f * u, stroke);
                    c.drawCircle(12 * u, 12 * u, 7.6f * u, stroke);
                    for (int a = 0; a < 8; a++) {
                        double rad = a * Math.PI / 4.0;
                        float x1 = 12 * u + (float) Math.cos(rad) * 7.6f * u;
                        float y1 = 12 * u + (float) Math.sin(rad) * 7.6f * u;
                        float x2 = 12 * u + (float) Math.cos(rad) * 9.8f * u;
                        float y2 = 12 * u + (float) Math.sin(rad) * 9.8f * u;
                        c.drawLine(x1, y1, x2, y2, stroke);
                    }
                    break;
                }
                case MOON: {
                    rf.set(4.5f * u, 4.5f * u, 19.5f * u, 19.5f * u);
                    c.drawArc(rf, 35, 255, false, stroke);
                    rf.set(9.5f * u, 4.5f * u, 20.5f * u, 15.5f * u);
                    c.drawArc(rf, 95, 135, false, stroke);
                    break;
                }
                case SUN: {
                    c.drawCircle(12 * u, 12 * u, 4.2f * u, stroke);
                    for (int a = 0; a < 8; a++) {
                        double rad = a * Math.PI / 4.0;
                        c.drawLine(12 * u + (float) Math.cos(rad) * 6.8f * u,
                                12 * u + (float) Math.sin(rad) * 6.8f * u,
                                12 * u + (float) Math.cos(rad) * 9.2f * u,
                                12 * u + (float) Math.sin(rad) * 9.2f * u, stroke);
                    }
                    break;
                }
                case TOUCH: {
                    c.drawCircle(12 * u, 8.5f * u, 3.2f * u, stroke);
                    path.reset();
                    path.moveTo(12 * u, 11.7f * u);
                    path.lineTo(12 * u, 19.8f * u);
                    path.moveTo(8.5f * u, 15.5f * u);
                    path.lineTo(15.5f * u, 15.5f * u);
                    c.drawPath(path, stroke);
                    break;
                }
                case QUALITY: {
                    rf.set(3.2f * u, 5 * u, 20.8f * u, 19 * u);
                    c.drawRoundRect(rf, 2.8f * u, 2.8f * u, stroke);
                    c.drawLine(7.5f * u, 9.2f * u, 7.5f * u, 14.8f * u, stroke);
                    c.drawLine(11.2f * u, 9.2f * u, 11.2f * u, 14.8f * u, stroke);
                    c.drawLine(7.5f * u, 12 * u, 11.2f * u, 12 * u, stroke);
                    rf.set(14 * u, 9.2f * u, 17.6f * u, 14.8f * u);
                    c.drawRoundRect(rf, 1.4f * u, 1.4f * u, stroke);
                    break;
                }
                case RULER: {
                    rf.set(4 * u, 7.5f * u, 20 * u, 16.5f * u);
                    c.drawRoundRect(rf, 2 * u, 2 * u, stroke);
                    c.drawLine(8 * u, 7.5f * u, 8 * u, 11.2f * u, stroke);
                    c.drawLine(12 * u, 7.5f * u, 12 * u, 12.2f * u, stroke);
                    c.drawLine(16 * u, 7.5f * u, 16 * u, 11.2f * u, stroke);
                    break;
                }
                case CLOUD: {
                    path.reset();
                    path.moveTo(7 * u, 18 * u);
                    path.lineTo(17.5f * u, 18 * u);
                    path.cubicTo(20.5f * u, 18 * u, 21.5f * u, 14.8f * u, 19.8f * u, 12.6f * u);
                    path.cubicTo(19.2f * u, 11.8f * u, 18.2f * u, 11.2f * u, 17.2f * u, 11.2f * u);
                    path.cubicTo(16.6f * u, 7.8f * u, 13.8f * u, 5.8f * u, 10.6f * u, 6.2f * u);
                    path.cubicTo(7.8f * u, 6.5f * u, 5.8f * u, 8.8f * u, 5.8f * u, 11.6f * u);
                    path.cubicTo(3.4f * u, 12.2f * u, 2.5f * u, 15.2f * u, 4.2f * u, 17 * u);
                    path.cubicTo(5 * u, 17.7f * u, 6 * u, 18 * u, 7 * u, 18 * u);
                    c.drawPath(path, stroke);
                    break;
                }
                case USER_CHECK: {
                    c.drawCircle(11 * u, 7.5f * u, 3.6f * u, stroke);
                    path.reset();
                    path.moveTo(4 * u, 19.5f * u);
                    path.cubicTo(4.5f * u, 15 * u, 7.5f * u, 13.5f * u, 11 * u, 13.5f * u);
                    path.cubicTo(12.8f * u, 13.5f * u, 14.3f * u, 14 * u, 15.4f * u, 15 * u);
                    c.drawPath(path, stroke);
                    c.drawCircle(17.5f * u, 17.2f * u, 3.2f * u, stroke);
                    path.reset();
                    path.moveTo(16.1f * u, 17.2f * u);
                    path.lineTo(17.1f * u, 18.2f * u);
                    path.lineTo(19 * u, 16.2f * u);
                    c.drawPath(path, stroke);
                    break;
                }
                case TERMINAL: {
                    rf.set(3 * u, 4.5f * u, 21 * u, 19.5f * u);
                    c.drawRoundRect(rf, 2.8f * u, 2.8f * u, stroke);
                    path.reset();
                    path.moveTo(7.2f * u, 9.2f * u);
                    path.lineTo(10.6f * u, 12 * u);
                    path.lineTo(7.2f * u, 14.8f * u);
                    c.drawPath(path, stroke);
                    c.drawLine(12.2f * u, 14.8f * u, 16.6f * u, 14.8f * u, stroke);
                    break;
                }
                case PLAY_SCREEN: {
                    rf.set(3 * u, 4.5f * u, 21 * u, 19.5f * u);
                    c.drawRoundRect(rf, 2.8f * u, 2.8f * u, stroke);
                    path.reset();
                    path.moveTo(10 * u, 9 * u);
                    path.lineTo(15.2f * u, 12 * u);
                    path.lineTo(10 * u, 15 * u);
                    path.close();
                    c.drawPath(path, fill);
                    break;
                }
                case PLUS: {
                    c.drawLine(12 * u, 5.5f * u, 12 * u, 18.5f * u, stroke);
                    c.drawLine(5.5f * u, 12 * u, 18.5f * u, 12 * u, stroke);
                    break;
                }
                case WINDOWS_BADGE: {
                    rf.set(2.5f * u, 2.5f * u, 21.5f * u, 21.5f * u);
                    c.drawRoundRect(rf, 4.5f * u, 4.5f * u, fill);
                    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                    p.setColor(0xFFFFFFFF);
                    p.setStyle(Paint.Style.FILL);
                    rf.set(6.4f * u, 6.4f * u, 11.1f * u, 11.1f * u);
                    c.drawRoundRect(rf, 0.8f * u, 0.8f * u, p);
                    rf.set(12.9f * u, 6.4f * u, 17.6f * u, 11.1f * u);
                    c.drawRoundRect(rf, 0.8f * u, 0.8f * u, p);
                    rf.set(6.4f * u, 12.9f * u, 11.1f * u, 17.6f * u);
                    c.drawRoundRect(rf, 0.8f * u, 0.8f * u, p);
                    rf.set(12.9f * u, 12.9f * u, 17.6f * u, 17.6f * u);
                    c.drawRoundRect(rf, 0.8f * u, 0.8f * u, p);
                    break;
                }
                case CHEVRON_UP: {
                    path.reset();
                    path.moveTo(6.5f * u, 14.8f * u);
                    path.lineTo(12 * u, 9.2f * u);
                    path.lineTo(17.5f * u, 14.8f * u);
                    c.drawPath(path, stroke);
                    break;
                }
                case CHEVRON_DOWN: {
                    path.reset();
                    path.moveTo(6.5f * u, 9.2f * u);
                    path.lineTo(12 * u, 14.8f * u);
                    path.lineTo(17.5f * u, 9.2f * u);
                    c.drawPath(path, stroke);
                    break;
                }
                case DEVICES_DUAL: {
                    rf.set(2.8f * u, 5 * u, 15.5f * u, 15.5f * u);
                    c.drawRoundRect(rf, 2.2f * u, 2.2f * u, stroke);
                    c.drawLine(6.2f * u, 18.8f * u, 12 * u, 18.8f * u, stroke);
                    c.drawLine(9.1f * u, 15.5f * u, 9.1f * u, 18.8f * u, stroke);
                    rf.set(14.5f * u, 8.8f * u, 21.2f * u, 19.2f * u);
                    c.drawRoundRect(rf, 2 * u, 2 * u, stroke);
                    break;
                }
                case MORE_VERT: {
                    c.drawCircle(12 * u, 6 * u, 1.45f * u, fill);
                    c.drawCircle(12 * u, 12 * u, 1.45f * u, fill);
                    c.drawCircle(12 * u, 18 * u, 1.45f * u, fill);
                    break;
                }
            }
            c.restore();
        }
    }
}
