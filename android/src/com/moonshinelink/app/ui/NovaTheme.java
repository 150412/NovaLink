package com.moonshinelink.app.ui;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

/**
 * NovaLink Android Dual-Theme Design System:
 * - Obsidian Kinetic (暗曜钛金 Dark): Matte obsidian & smoked graphite surfaces,
 *   brushed champagne gold (#E8C684 / #F5DAA2) & iridescent cyan-emerald (#3FE3C5) specular accents.
 * - Porcelain Silk (凝脂暖金 Light): Warm porcelain alabaster (#F5F3EE) & crisp silk cards,
 *   burnished bronze-gold (#B8862E) & deep jade-emerald (#0D9488) high-contrast accents.
 *
 * Mirrors iOS Theme.swift and Windows MainWindow.xaml.cs 1:1 with zero external dependencies.
 */
public final class NovaTheme {
    public static final String KEY_DARK_THEME = "dark_theme_v2";

    // Core Brand Palette (shared across Dark / Light)
    public static final int CHAMPAGNE_GOLD        = 0xFFE8C684;
    public static final int CHAMPAGNE_GOLD_BRIGHT = 0xFFF5DAA2;
    public static final int CHAMPAGNE_GOLD_DEEP   = 0xFFD4A553;
    public static final int BRONZE_GOLD           = 0xFFB8862E;
    public static final int BRONZE_GOLD_LIGHT     = 0xFFC9983E;
    public static final int BRONZE_GOLD_DEEP      = 0xFF986B20;
    public static final int KINETIC_CYAN          = 0xFF3FE3C5;
    public static final int KINETIC_CYAN_SOFT_TXT = 0xFF7CF3DE;
    public static final int KINETIC_JADE          = 0xFF0D9488;
    public static final int SKY                   = 0xFF58D2DF;
    public static final int EMERALD               = 0xFF34D399;
    public static final int AMBER                 = 0xFFF3B651;
    public static final int VIOLET                = 0xFFA58BF5;
    public static final int DANGER_DARK           = 0xFFFF6961;
    public static final int DANGER_LIGHT          = 0xFFE11D48;

    private NovaTheme() {}

    // ==================== PERSISTED THEME STATE ====================

    public static boolean isDark(Context ctx) {
        if (ctx == null) return true;
        try {
            return ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_DARK_THEME, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setDark(Context ctx, boolean dark) {
        if (ctx == null) return;
        ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_DARK_THEME, dark).apply();
    }

    // ==================== SEMANTIC COLOR TOKENS ====================

    public static int canvas(boolean dark)          { return dark ? 0xFF0A0C11 : 0xFFF5F3EE; }
    public static int surface(boolean dark)         { return dark ? 0xFF121621 : 0xFFFFFFFF; }
    public static int subSurface(boolean dark)      { return dark ? 0xFF0E121B : 0xFFF0ECE4; }
    public static int navDockBg(boolean dark)       { return dark ? 0xE6141824 : 0xF0FCFBF8; }
    public static int pillBg(boolean dark)          { return dark ? 0x1AFFFFFF : 0x121E2028; }
    public static int inputBg(boolean dark)         { return dark ? 0xFF0E121B : 0xFFF1EDE5; }
    public static int textPrimary(boolean dark)     { return dark ? 0xFFF4F5F8 : 0xFF161A22; }
    public static int textSecondary(boolean dark)   { return dark ? 0xFF8E96A4 : 0xFF5E6472; }
    public static int onAccentText(boolean dark)    { return dark ? 0xFF0B0E15 : 0xFFFFFFFF; }
    public static int accent(boolean dark)          { return dark ? CHAMPAGNE_GOLD : BRONZE_GOLD; }
    public static int accentBright(boolean dark)    { return dark ? CHAMPAGNE_GOLD_BRIGHT : BRONZE_GOLD_LIGHT; }
    public static int secondaryAccent(boolean dark) { return dark ? KINETIC_CYAN : KINETIC_JADE; }
    public static int accentSoft(boolean dark)      { return dark ? 0x26E8C684 : 0x1DB8862E; }
    public static int cyanSoft(boolean dark)        { return dark ? 0x243FE3C5 : 0x1B0D9488; }
    public static int border(boolean dark)          { return dark ? 0x30E8C684 : 0x2CB8862E; }
    public static int divider(boolean dark)         { return dark ? 0x20E8C684 : 0x1CB8862E; }
    public static int danger(boolean dark)          { return dark ? DANGER_DARK : DANGER_LIGHT; }
    public static int dangerSoft(boolean dark)      { return dark ? 0x36FF453A : 0x22E11D48; }

    // ==================== COMPONENT DRAWABLE BUILDERS ====================

    /** Primary Champagne-Gold (Dark) / Burnished Bronze-Gold (Light) CTA gradient background. */
    public static GradientDrawable makePrimaryGoldButton(Context ctx, boolean dark, float radiusDp) {
        int[] cols = dark
                ? new int[]{CHAMPAGNE_GOLD_BRIGHT, CHAMPAGNE_GOLD_DEEP}
                : new int[]{BRONZE_GOLD_LIGHT, BRONZE_GOLD_DEEP};
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, cols);
        gd.setCornerRadius(DisplayScaleHelper.dpf(ctx, radiusDp));
        gd.setStroke(Math.max(1, DisplayScaleHelper.dp(ctx, 0.7f)),
                dark ? 0x55FFFFFF : 0x38FFFFFF);
        return gd;
    }

    /** Secondary selectable chip / pill background. */
    public static GradientDrawable makeChip(Context ctx, boolean dark, boolean active, float radiusDp) {
        if (active) {
            return makePrimaryGoldButton(ctx, dark, radiusDp);
        }
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(subSurface(dark));
        gd.setCornerRadius(DisplayScaleHelper.dpf(ctx, radiusDp));
        gd.setStroke(Math.max(1, DisplayScaleHelper.dp(ctx, 0.85f)), border(dark));
        return gd;
    }

    /** Luminous soft-tinted pill capsule (e.g. IPv6 badge, online node indicator). */
    public static GradientDrawable makeSoftCapsule(Context ctx, boolean dark, boolean useCyan) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(useCyan ? cyanSoft(dark) : accentSoft(dark));
        gd.setCornerRadius(DisplayScaleHelper.dpf(ctx, 999f));
        gd.setStroke(Math.max(1, DisplayScaleHelper.dp(ctx, 0.8f)),
                useCyan ? (dark ? 0x523FE3C5 : 0x420D9488) : (dark ? 0x52E8C684 : 0x42B8862E));
        return gd;
    }

    /** Crisp architectural text-input field background matching LiquidGlassDialog.styleGlassInput. */
    public static GradientDrawable makeInputBox(Context ctx, boolean dark, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(inputBg(dark));
        gd.setCornerRadius(DisplayScaleHelper.dpf(ctx, radiusDp));
        gd.setStroke(Math.max(1, DisplayScaleHelper.dp(ctx, 0.95f)),
                dark ? 0x38E8C684 : 0x34B8862E);
        return gd;
    }

    /** Circular floating icon orb (Theme toggle, Refresh, QR Scan, Back button). */
    public static Drawable makeCircularOrb(Context ctx, boolean dark) {
        return new KineticCardDrawable(dark, DisplayScaleHelper.dpf(ctx, 999f), true, false);
    }

    /** Architectural glass card with Champagne Gold -> Cyan-Emerald hairline rim (zero HWUI smudge). */
    public static Drawable makeCard(Context ctx, boolean dark, float radiusDp, boolean isSubCard) {
        return new KineticCardDrawable(dark, DisplayScaleHelper.dpf(ctx, radiusDp), false, isSubCard);
    }

    /** Floating bottom navigation capsule dock matching iOS MainTabView. */
    public static Drawable makeFloatingDock(Context ctx, boolean dark) {
        return new KineticCardDrawable(dark, DisplayScaleHelper.dpf(ctx, 32f), true, false);
    }

    /** Active tab capsule pill inside the floating bottom dock. */
    public static GradientDrawable makeDockActivePill(Context ctx, boolean dark) {
        return makePrimaryGoldButton(ctx, dark, 999f);
    }

    /** Breathing dual-radial ambient canvas for MainActivity root background. */
    public static Drawable makeAmbientCanvas(boolean dark) {
        return new AmbientCanvasDrawable(dark);
    }

    // ==================== STREAM ACTIVITY (IN-STREAM HUD) BUILDERS ====================

    /** Dynamic Island smoked-obsidian floating capsule / pill for StreamActivity overlays. */
    public static Drawable makeStreamIsland(Context ctx, float radiusDp) {
        return new KineticCardDrawable(true, DisplayScaleHelper.dpf(ctx, radiusDp), true, false);
    }

    /** StreamActivity floating control drawer / popover panel. */
    public static Drawable makeStreamDrawer(Context ctx, float radiusDp) {
        return new KineticCardDrawable(true, DisplayScaleHelper.dpf(ctx, radiusDp), false, false);
    }

    /** StreamActivity option chip (Active = Champagne Gold gradient, Idle = Smoked Obsidian). */
    public static GradientDrawable makeStreamOptionChip(Context ctx, boolean active, float radiusDp) {
        if (active) {
            return makePrimaryGoldButton(ctx, true, radiusDp);
        }
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0xE0141822);
        gd.setCornerRadius(DisplayScaleHelper.dpf(ctx, radiusDp));
        gd.setStroke(Math.max(1, DisplayScaleHelper.dp(ctx, 0.9f)), 0x36E8C684);
        return gd;
    }

    // ==================== KINETIC MICRO-INTERACTIONS ====================

    /** Elastic spring touch feedback matching iOS NovaSpringButtonStyle & LiquidGlassDialog. */
    public static void attachSpring(View v, float pressedScale) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(pressedScale).scaleY(pressedScale).alpha(0.92f)
                        .setDuration(85)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(210)
                        .setInterpolator(new OvershootInterpolator(1.55f))
                        .start();
            }
            return false;
        });
    }

    /**
     * Radar breathing pulse status dot (mirrors iOS KineticPulseDot).
     * Automatically starts when attached to window and cancels on detach to avoid animator leaks.
     */
    public static View createKineticPulseDot(Context ctx, int color, float sizeDp, boolean active) {
        int corePx = DisplayScaleHelper.dp(ctx, sizeDp);
        int boxPx = Math.round(corePx * 2.4f);

        FrameLayout wrap = new FrameLayout(ctx);
        wrap.setLayoutParams(new FrameLayout.LayoutParams(boxPx, boxPx));

        View core = new View(ctx);
        GradientDrawable coreBg = new GradientDrawable();
        coreBg.setShape(GradientDrawable.OVAL);
        coreBg.setColor(color);
        core.setBackground(coreBg);
        wrap.addView(core, new FrameLayout.LayoutParams(corePx, corePx, Gravity.CENTER));

        if (active && ValueAnimator.areAnimatorsEnabled()) {
            View halo = new View(ctx);
            GradientDrawable haloBg = new GradientDrawable();
            haloBg.setShape(GradientDrawable.OVAL);
            haloBg.setColor(color);
            halo.setBackground(haloBg);
            halo.setAlpha(0.50f);
            wrap.addView(halo, 0, new FrameLayout.LayoutParams(corePx, corePx, Gravity.CENTER));

            ObjectAnimator sx = ObjectAnimator.ofFloat(halo, View.SCALE_X, 1.0f, 2.35f);
            ObjectAnimator sy = ObjectAnimator.ofFloat(halo, View.SCALE_Y, 1.0f, 2.35f);
            ObjectAnimator al = ObjectAnimator.ofFloat(halo, View.ALPHA, 0.50f, 0.0f);
            sx.setRepeatCount(ValueAnimator.INFINITE);
            sy.setRepeatCount(ValueAnimator.INFINITE);
            al.setRepeatCount(ValueAnimator.INFINITE);
            sx.setRepeatMode(ValueAnimator.RESTART);
            sy.setRepeatMode(ValueAnimator.RESTART);
            al.setRepeatMode(ValueAnimator.RESTART);

            AnimatorSet set = new AnimatorSet();
            set.playTogether(sx, sy, al);
            set.setDuration(1800);
            set.setInterpolator(new DecelerateInterpolator());

            wrap.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    if (!set.isStarted()) set.start();
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    set.cancel();
                }
            });
        }
        return wrap;
    }

    // ==================== CUSTOM ARCHITECTURAL DRAWABLES ====================

    /** Dual-radial ambient aura canvas (Champagne Gold top-left + Kinetic Cyan bottom-right). */
    public static final class AmbientCanvasDrawable extends Drawable {
        private final boolean dark;
        private final Paint bgPaint = new Paint();
        private final Paint orb1Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint orb2Paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public AmbientCanvasDrawable(boolean dark) {
            this.dark = dark;
            bgPaint.setColor(canvas(dark));
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            canvas.drawRect(b, bgPaint);

            float w = b.width();
            float h = b.height();
            float maxSide = Math.max(w, h);

            float r1 = maxSide * 0.52f;
            orb1Paint.setShader(new RadialGradient(
                    w * 0.14f, h * 0.12f, r1,
                    dark ? 0x26E8C684 : 0x20B8862E,
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP));
            canvas.drawCircle(w * 0.14f, h * 0.12f, r1, orb1Paint);

            float r2 = maxSide * 0.50f;
            orb2Paint.setShader(new RadialGradient(
                    w * 0.88f, h * 0.86f, r2,
                    dark ? 0x1E3FE3C5 : 0x160D9488,
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP));
            canvas.drawCircle(w * 0.88f, h * 0.86f, r2, orb2Paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** Multi-layer Obsidian Kinetic / Porcelain Silk card drawable with specular sheen & hairline rim. */
    public static final class KineticCardDrawable extends Drawable {
        private final boolean dark;
        private final float radiusPx;
        private final boolean isFloatingBar;
        private final boolean isSubCard;
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final Path clipPath = new Path();

        public KineticCardDrawable(boolean dark, float radiusPx, boolean isFloatingBar, boolean isSubCard) {
            this.dark = dark;
            this.radiusPx = radiusPx;
            this.isFloatingBar = isFloatingBar;
            this.isSubCard = isSubCard;
            fillP.setStyle(Paint.Style.FILL);
            sheenP.setStyle(Paint.Style.FILL);
            borderP.setStyle(Paint.Style.STROKE);
        }

        @Override
        public void draw(Canvas canvas) {
            rf.set(getBounds());
            if (rf.width() <= 0 || rf.height() <= 0) return;
            float r = Math.min(radiusPx, Math.min(rf.width(), rf.height()) * 0.5f);
            rf.inset(1.1f, 1.1f);

            int[] fillColors;
            if (isFloatingBar) {
                fillColors = dark
                        ? new int[]{0xEC161B28, 0xF00C1019}
                        : new int[]{0xF2FFFFFF, 0xF5F6F2EA};
            } else if (isSubCard) {
                fillColors = dark
                        ? new int[]{0xEB10141F, 0xF00C0F18}
                        : new int[]{0xF5F3EFE7, 0xF5EEE9DF};
            } else {
                fillColors = dark
                        ? new int[]{0xF0151A27, 0xF20D111B}
                        : new int[]{0xFAFFFFFF, 0xF6F8F5EE};
            }

            fillP.setShader(new LinearGradient(rf.left, rf.top, rf.right, rf.bottom,
                    fillColors, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rf, r, r, fillP);

            float sheenH = Math.min(rf.height() * 0.34f, 84f);
            sheenP.setShader(new LinearGradient(0, rf.top, 0, rf.top + sheenH,
                    dark ? new int[]{0x14E8C684, 0x00E8C684}
                         : new int[]{0x70FFFFFF, 0x00FFFFFF},
                    null, Shader.TileMode.CLAMP));
            clipPath.reset();
            clipPath.addRoundRect(rf, r, r, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clipPath);
            canvas.drawRect(rf.left, rf.top, rf.right, rf.top + sheenH, sheenP);
            canvas.restore();

            borderP.setStrokeWidth(isFloatingBar ? (dark ? 2.2f : 1.8f) : (dark ? 1.8f : 1.5f));
            int[] rimColors = dark
                    ? (isFloatingBar
                        ? new int[]{0x74E8C684, 0x22FFFFFF, 0x5C3FE3C5}
                        : new int[]{0x4CE8C684, 0x16FFFFFF, 0x3C3FE3C5})
                    : (isFloatingBar
                        ? new int[]{0x58B8862E, 0xCCFFFFFF, 0x440D9488}
                        : new int[]{0x3EB8862E, 0xBBFFFFFF, 0x300D9488});
            borderP.setShader(new LinearGradient(rf.left, rf.top, rf.right, rf.bottom,
                    rimColors, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rf, r, r, borderP);
        }

        @Override
        public void getOutline(Outline outline) {
            Rect b = getBounds();
            if (b != null && !b.isEmpty()) {
                float r = Math.min(radiusPx, Math.min(b.width(), b.height()) * 0.5f);
                outline.setRoundRect(b, r);
                outline.setAlpha(0f);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
