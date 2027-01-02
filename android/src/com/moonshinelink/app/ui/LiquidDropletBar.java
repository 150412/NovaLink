package com.moonshinelink.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.util.Locale;

/**
 * NovaLink Liquid Water-Droplet UI Engine for Android:
 * 1. LiquidDropletBar: Horizontal container with real cubic-Bezier concave metaball liquid bridge
 *    flowing smoothly between function buttons / tabs with elastic jelly bounce & arrival ripple.
 * 2. WaterDropletDrawable: Glossy translucent water-droplet button background with top specular meniscus & neon glow.
 * 3. CrystalDropletDrawable: Image 4 exact double-ring crystal water-droplet circular virtual control button + crisp vector icons.
 * 4. GoldResolutionSliderView: Image 4 exact glowing champagne-gold discrete resolution node slider (720P-1080P-2K-4K).
 * 5. QrViewfinderCardView: Image 1 exact glowing cyan QR scan viewfinder card.
 * 6. NotchedFrostedPanelDrawable: Image 4 exact frosted glass panel with top center notch pointing into Dynamic Island.
 */
public final class LiquidDropletBar extends FrameLayout {
    private final LinearLayout row;
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint specPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path liquidPath = new Path();
    private final RectF tmpRect = new RectF();

    private boolean cyanAccent = true;
    private boolean darkTheme = true;
    private int selectedIndex = 0;
    private float fromX, fromW, toX, toW;
    private float curX, curW, curY, curH;
    private float animT = 1f;
    private float rippleT = 1f;
    private boolean hasLayout = false;
    private ValueAnimator flowAnim;
    private ValueAnimator rippleAnim;

    public LiquidDropletBar(Context ctx) {
        this(ctx, true, true);
    }

    public LiquidDropletBar(Context ctx, boolean cyanAccent, boolean darkTheme) {
        super(ctx);
        this.cyanAccent = cyanAccent;
        this.darkTheme = darkTheme;
        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);

        row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        super.addView(row, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    public LinearLayout getRow() {
        return row;
    }

    public void setAccentStyle(boolean cyanAccent, boolean darkTheme) {
        this.cyanAccent = cyanAccent;
        this.darkTheme = darkTheme;
        invalidate();
    }

    public void addItem(View child, LinearLayout.LayoutParams lp) {
        row.addView(child, lp);
    }

    public void selectIndex(int index, boolean animate) {
        if (index < 0 || index >= row.getChildCount()) return;
        boolean changed = (index != selectedIndex) || !hasLayout;
        selectedIndex = index;
        if (getWidth() <= 0) {
            post(() -> snapToChild(selectedIndex, false));
            return;
        }
        snapToChild(selectedIndex, animate && changed && hasLayout);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (row.getChildCount() > 0 && selectedIndex >= 0 && selectedIndex < row.getChildCount()) {
            if (!hasLayout || changed) {
                snapToChild(selectedIndex, false);
            }
        }
    }

    private void snapToChild(int idx, boolean animate) {
        if (idx < 0 || idx >= row.getChildCount()) return;
        View target = row.getChildAt(idx);
        if (target == null || target.getWidth() <= 0 || target.getHeight() <= 0) return;

        float inset = dp(2f);
        float tx = row.getLeft() + target.getLeft() + inset;
        float tw = Math.max(dp(24f), target.getWidth() - inset * 2f);
        float ty = row.getTop() + target.getTop() + inset;
        float th = Math.max(dp(22f), target.getHeight() - inset * 2f);

        curY = ty;
        curH = th;

        if (!animate || !hasLayout) {
            if (flowAnim != null) flowAnim.cancel();
            hasLayout = true;
            fromX = toX = curX = tx;
            fromW = toW = curW = tw;
            animT = 1f;
            rippleT = 1f;
            invalidate();
            return;
        }

        if (flowAnim != null) flowAnim.cancel();
        if (rippleAnim != null) rippleAnim.cancel();
        fromX = curX;
        fromW = curW;
        toX = tx;
        toW = tw;
        animT = 0f;
        rippleT = 1f;

        flowAnim = ValueAnimator.ofFloat(0f, 1f);
        flowAnim.setDuration(380);
        flowAnim.addUpdateListener(a -> {
            animT = (float) a.getAnimatedValue();
            float e = elasticEaseOut(animT);
            curX = fromX + (toX - fromX) * e;
            curW = fromW + (toW - fromW) * e;
            if (animT >= 0.72f && rippleT >= 1f) {
                startArrivalRipple();
            }
            invalidate();
        });
        flowAnim.start();
    }

    private void startArrivalRipple() {
        rippleT = 0f;
        rippleAnim = ValueAnimator.ofFloat(0f, 1f);
        rippleAnim.setDuration(340);
        rippleAnim.setInterpolator(new DecelerateInterpolator());
        rippleAnim.addUpdateListener(a -> {
            rippleT = (float) a.getAnimatedValue();
            invalidate();
        });
        rippleAnim.start();
    }

    private static float elasticEaseOut(float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        float inv = 1f - t;
        return 1f - inv * inv * inv * (float) Math.cos(t * Math.PI * 1.18);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!hasLayout || curW < 4f || curH < 4f) return;

        int accentCol = cyanAccent
                ? (darkTheme ? 0xFF3FE3C5 : 0xFF0D9488)
                : (darkTheme ? 0xFFF5C76B : 0xFFB8862E);
        int brightCol = cyanAccent
                ? (darkTheme ? 0xFF9DFCE8 : 0xFF3FE3C5)
                : (darkTheme ? 0xFFFFE5A8 : 0xFFE8C684);

        float cy = curY + curH * 0.5f;
        float baseR = curH * 0.5f;

        // Jelly squash-and-stretch factor during liquid flow
        float stretchPhase = (float) Math.sin(Math.min(1f, animT) * Math.PI);
        float verticalPinch = stretchPhase * Math.min(curH * 0.14f, dp(3.5f));

        // Build unified metaball liquid droplet geometry
        boolean flowing = animT < 0.96f && Math.abs((toX + toW * 0.5f) - (fromX + fromW * 0.5f)) > dp(6f);

        float drawX, drawW, drawTop, drawBot;
        if (flowing) {
            // Leading head glides rapidly forward; trailing droplet follows smoothly with concave liquid bridge
            float headT = Math.min(1f, animT * 1.55f);
            headT = 1f - (1f - headT) * (1f - headT) * (1f - headT);
            float tailT = Math.max(0f, (animT - 0.16f) / 0.84f);
            tailT = tailT * tailT * (3f - 2f * tailT);

            float headL = fromX + (toX - fromX) * headT;
            float headR = (fromX + fromW) + ((toX + toW) - (fromX + fromW)) * headT;
            float tailL = fromX + (toX - fromX) * tailT;
            float tailR = (fromX + fromW) + ((toX + toW) - (fromX + fromW)) * tailT;

            drawX = Math.min(headL, tailL);
            float drawRight = Math.max(headR, tailR);
            drawW = Math.max(curH, drawRight - drawX);
            drawTop = curY + verticalPinch * 0.45f;
            drawBot = curY + curH - verticalPinch * 0.45f;
        } else {
            drawX = curX;
            drawW = curW;
            drawTop = curY;
            drawBot = curY + curH;
        }

        float h = Math.max(4f, drawBot - drawTop);
        float rad = h * 0.5f;
        float right = drawX + drawW;

        liquidPath.reset();
        if (flowing && drawW > h * 1.35f) {
            // True concave metaball liquid neck connecting source & destination water droplets!
            float pinch = stretchPhase * Math.min(h * 0.24f, dp(6.5f));
            float midX = (drawX + right) * 0.5f;
            liquidPath.moveTo(drawX + rad, drawTop);
            liquidPath.cubicTo(
                    midX - drawW * 0.14f, drawTop + pinch,
                    midX + drawW * 0.14f, drawTop + pinch,
                    right - rad, drawTop);
            tmpRect.set(right - h, drawTop, right, drawBot);
            liquidPath.arcTo(tmpRect, -90f, 180f, false);
            liquidPath.cubicTo(
                    midX + drawW * 0.14f, drawBot - pinch,
                    midX - drawW * 0.14f, drawBot - pinch,
                    drawX + rad, drawBot);
            tmpRect.set(drawX, drawTop, drawX + h, drawBot);
            liquidPath.arcTo(tmpRect, 90f, 180f, false);
            liquidPath.close();
        } else {
            tmpRect.set(drawX, drawTop, right, drawBot);
            liquidPath.addRoundRect(tmpRect, rad, rad, Path.Direction.CW);
        }

        // 1. Soft Neon Water-Droplet Outer Halo Glow
        for (int g = 3; g >= 1; g--) {
            float exp = dp(g * 2.1f);
            glowPaint.setStyle(Paint.Style.FILL);
            glowPaint.setColor(withAlpha(accentCol, darkTheme ? (34 - g * 8) : (26 - g * 6)));
            tmpRect.set(drawX - exp, drawTop - exp * 0.65f, right + exp, drawBot + exp * 0.65f);
            canvas.drawRoundRect(tmpRect, rad + exp, rad + exp, glowPaint);
        }

        // 2. Translucent Water-Droplet Body Gradient (rich glossy liquid feel)
        bodyPaint.setStyle(Paint.Style.FILL);
        int topFill = withAlpha(brightCol, darkTheme ? 105 : 195);
        int midFill = withAlpha(accentCol, darkTheme ? 72 : 175);
        int botFill = withAlpha(accentCol, darkTheme ? 120 : 215);
        bodyPaint.setShader(new LinearGradient(
                drawX, drawTop, drawX, drawBot,
                new int[]{ topFill, midFill, botFill },
                new float[]{ 0f, 0.52f, 1f },
                Shader.TileMode.CLAMP));
        canvas.drawPath(liquidPath, bodyPaint);

        // 3. Curved Top Specular Meniscus Sheen (signature water-droplet glass reflection!)
        float specPadX = Math.max(rad * 0.42f, dp(7f));
        if (drawW > specPadX * 2f + dp(4f)) {
            specPaint.setStyle(Paint.Style.FILL);
            specPaint.setShader(new LinearGradient(
                    drawX, drawTop + dp(1.5f), drawX, drawTop + h * 0.44f,
                    new int[]{ 0x7AFFFFFF, 0x1AFFFFFF, 0x00FFFFFF },
                    new float[]{ 0f, 0.55f, 1f },
                    Shader.TileMode.CLAMP));
            tmpRect.set(drawX + specPadX, drawTop + dp(1.8f), right - specPadX, drawTop + h * 0.44f);
            canvas.drawRoundRect(tmpRect, h * 0.22f, h * 0.22f, specPaint);
        }

        // 4. Crisp Luminous Water-Droplet Outer Rim Stroke
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(dp(1.25f));
        rimPaint.setShader(new LinearGradient(
                drawX, drawTop, right, drawBot,
                new int[]{ 0xCCFFFFFF, withAlpha(brightCol, 225), withAlpha(accentCol, 210) },
                new float[]{ 0f, 0.45f, 1f },
                Shader.TileMode.CLAMP));
        canvas.drawPath(liquidPath, rimPaint);

        // 5. Expanding Circular Water Ripple on Droplet Arrival
        if (rippleT < 1f) {
            float ripAlpha = (1f - rippleT) * 0.62f;
            float exp = rippleT * dp(10f);
            ripplePaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStrokeWidth(dp(1.4f * (1f - rippleT * 0.5f)));
            ripplePaint.setColor(withAlpha(brightCol, Math.round(ripAlpha * 255f)));
            tmpRect.set(curX - exp, curY - exp * 0.5f, curX + curW + exp, curY + curH + exp * 0.5f);
            canvas.drawRoundRect(tmpRect, baseR + exp, baseR + exp, ripplePaint);
        }
    }

    private float dp(float v) {
        return DisplayScaleHelper.dpf(getContext(), v);
    }

    private static int withAlpha(int color, int alpha) {
        int a = Math.max(0, Math.min(255, alpha));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    // ==================== STANDALONE WATER-DROPLET PILL DRAWABLE ====================

    /**
     * Glossy translucent water-droplet pill/card background matching Images 1 & 4:
     * soft outer glow, frosted liquid glass body, curved top specular meniscus sheen, luminous rim.
     */
    public static final class WaterDropletDrawable extends Drawable {
        private final float radiusPx;
        private final int accentColor;
        private final boolean active;
        private final boolean dark;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint specPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF specRect = new RectF();

        public WaterDropletDrawable(float radiusPx, int accentColor, boolean active, boolean dark) {
            this.radiusPx = radiusPx;
            this.accentColor = accentColor;
            this.active = active;
            this.dark = dark;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            float w = b.width();
            float h = b.height();
            float r = Math.min(radiusPx, Math.min(w, h) * 0.5f);

            // Subtle inner glow halo when active
            if (active) {
                glowPaint.setStyle(Paint.Style.STROKE);
                glowPaint.setStrokeWidth(4.5f);
                glowPaint.setColor(withAlpha(accentColor, dark ? 62 : 45));
                rect.set(2.5f, 2.5f, w - 2.5f, h - 2.5f);
                canvas.drawRoundRect(rect, r, r, glowPaint);
            }

            // Frosted liquid droplet body
            rect.set(1.5f, 1.5f, w - 1.5f, h - 1.5f);
            fillPaint.setStyle(Paint.Style.FILL);
            if (active) {
                int c0 = withAlpha(accentColor, dark ? 96 : 195);
                int c1 = dark ? 0xCC1B222C : withAlpha(accentColor, 220);
                int c2 = withAlpha(accentColor, dark ? 84 : 210);
                fillPaint.setShader(new LinearGradient(0f, 0f, 0f, h,
                        new int[]{ c0, c1, c2 }, new float[]{ 0f, 0.5f, 1f }, Shader.TileMode.CLAMP));
            } else {
                int c0 = dark ? 0xBF28303B : 0xF2F7F4EE;
                int c1 = dark ? 0xC8171C25 : 0xEAEBE5DA;
                fillPaint.setShader(new LinearGradient(0f, 0f, 0f, h, c0, c1, Shader.TileMode.CLAMP));
            }
            canvas.drawRoundRect(rect, r, r, fillPaint);

            // Top specular water meniscus crescent highlight
            float insetX = Math.max(r * 0.34f, 6f);
            if (w > insetX * 2f + 4f) {
                specPaint.setStyle(Paint.Style.FILL);
                specPaint.setShader(new LinearGradient(0f, 2.5f, 0f, h * 0.44f,
                        active ? 0x6AFFFFFF : (dark ? 0x36FFFFFF : 0x88FFFFFF),
                        0x00FFFFFF, Shader.TileMode.CLAMP));
                specRect.set(insetX, 2.5f, w - insetX, h * 0.44f);
                canvas.drawRoundRect(specRect, h * 0.22f, h * 0.22f, specPaint);
            }

            // Crisp luminous rim border
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(active ? 2.4f : 1.35f);
            if (active) {
                rimPaint.setShader(new LinearGradient(0f, 0f, w, h,
                        new int[]{ 0xEEFFFFFF, withAlpha(accentColor, 245), withAlpha(accentColor, 210) },
                        new float[]{ 0f, 0.4f, 1f }, Shader.TileMode.CLAMP));
            } else {
                rimPaint.setShader(new LinearGradient(0f, 0f, w, h,
                        dark ? 0x55FFFFFF : 0x44B8862E,
                        dark ? withAlpha(accentColor, 82) : 0x260D9488,
                        Shader.TileMode.CLAMP));
            }
            canvas.drawRoundRect(rect, r, r, rimPaint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ==================== IMAGE 4 CRYSTAL DOUBLE-RING WATER-DROPLET VIRTUAL BUTTON ====================

    /**
     * Exact Image 4 replica for circular/pill virtual game controls:
     * Outer luminous silver-white crystal ring + glass moat gap + inner frosted obsidian water-droplet disc
     * with top-left specular crescent highlight + crisp custom vector gaming icons (Attack/Dodge/Skill/Jump/Shift/Space/E/F)!
     */
    public static final class CrystalDropletDrawable extends Drawable {
        private final boolean round;
        private final boolean pressed;
        private final boolean selected;
        private final boolean ghost;
        private final int tintColor;
        private final String iconKey;
        private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pRing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pSpec = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pIcon = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path iconPath = new Path();

        public CrystalDropletDrawable(boolean round, boolean pressed, boolean selected, boolean ghost, int tintColor, String iconKey) {
            this.round = round;
            this.pressed = pressed;
            this.selected = selected;
            this.ghost = ghost;
            this.tintColor = tintColor;
            this.iconKey = iconKey != null ? iconKey.toLowerCase(Locale.US) : "";
        }

        public static boolean hasVectorIcon(String labelOrAction) {
            if (labelOrAction == null) return false;
            String k = labelOrAction.trim().toLowerCase(Locale.US);
            return k.contains("attack") || k.contains("攻击") || k.equals("lmb") || k.equals("左键")
                    || k.contains("dodge") || k.contains("闪避") || k.equals("rmb") || k.equals("右键")
                    || k.contains("skill") || k.contains("技能") || k.equals("q")
                    || k.contains("jump") || k.contains("跳") || k.equals("space") || k.equals("空格")
                    || k.contains("shift") || k.contains("冲刺") || k.contains("sprint")
                    || k.equals("e") || k.equals("f") || k.equals("r") || k.contains("开火");
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 2f || h <= 2f) return;

            float cx = w * 0.5f;
            float cy = h * 0.5f;

            if (round) {
                float outerR = Math.min(cx, cy) - 2.5f;
                float gap = Math.max(2.8f, outerR * 0.085f);
                float innerR = Math.max(4f, outerR - gap);

                // Soft outer aura when pressed or selected
                if (pressed || selected) {
                    int haloCol = selected ? 0xFFF5C76B : 0xFF3FE3C5;
                    pFill.setStyle(Paint.Style.FILL);
                    pFill.setShader(new RadialGradient(cx, cy, outerR + 3f,
                            new int[]{ withAlpha(haloCol, 95), withAlpha(haloCol, 0) },
                            new float[]{ 0.6f, 1f }, Shader.TileMode.CLAMP));
                    canvas.drawCircle(cx, cy, outerR + 2.5f, pFill);
                }

                // Subtle translucent glass moat between outer & inner rings
                pFill.setStyle(Paint.Style.FILL);
                pFill.setShader(null);
                pFill.setColor(ghost ? 0x221E293B : (pressed ? 0x453FE3C5 : 0x28FFFFFF));
                canvas.drawCircle(cx, cy, outerR, pFill);

                // Inner Frosted Translucent Water-Droplet Sphere Disc
                if (ghost) {
                    pFill.setShader(null);
                    pFill.setColor(0x441E293B);
                } else if (pressed) {
                    pFill.setShader(new RadialGradient(cx - innerR * 0.25f, cy - innerR * 0.30f, innerR * 1.35f,
                            new int[]{ 0xEE78FBE2, 0xDD2AC9AD, 0xEE135D57 },
                            new float[]{ 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
                } else {
                    int coreDark = 0x9E19202B;
                    int edgeGlass = 0x7A384252;
                    pFill.setShader(new RadialGradient(cx - innerR * 0.22f, cy - innerR * 0.28f, innerR * 1.25f,
                            new int[]{ edgeGlass, coreDark, 0xBA121720 },
                            new float[]{ 0f, 0.62f, 1f }, Shader.TileMode.CLAMP));
                }
                canvas.drawCircle(cx, cy, innerR, pFill);

                // Glossy Top-Left Curved Water-Droplet Specular Crescent Meniscus
                if (!ghost) {
                    pSpec.setStyle(Paint.Style.FILL);
                    pSpec.setShader(new LinearGradient(cx, cy - innerR, cx, cy - innerR * 0.1f,
                            pressed ? 0x98FFFFFF : 0x62FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                    rect.set(cx - innerR * 0.72f, cy - innerR * 0.90f, cx + innerR * 0.72f, cy - innerR * 0.12f);
                    canvas.drawOval(rect, pSpec);

                    // Subtle Bottom Caustic Rim Reflection
                    pSpec.setShader(new LinearGradient(cx, cy + innerR * 0.45f, cx, cy + innerR * 0.95f,
                            0x00FFFFFF, 0x32FFFFFF, Shader.TileMode.CLAMP));
                    rect.set(cx - innerR * 0.55f, cy + innerR * 0.52f, cx + innerR * 0.55f, cy + innerR * 0.92f);
                    canvas.drawOval(rect, pSpec);
                }

                // Inner Concentric Crystal Ring
                pRing.setStyle(Paint.Style.STROKE);
                pRing.setPathEffect(null);
                pRing.setStrokeWidth(1.2f);
                pRing.setColor(pressed ? 0xDDFFFFFF : 0x72FFFFFF);
                canvas.drawCircle(cx, cy, innerR, pRing);

                // Outer Signature Double-Ring Crisp Silver-White / Glowing Bezel
                pRing.setStrokeWidth(selected ? 3.8f : (pressed ? 3.0f : 2.1f));
                pRing.setPathEffect(ghost ? new DashPathEffect(new float[]{10f, 7f}, 0f) : null);
                pRing.setColor(selected ? 0xFFF5C76B : (pressed ? 0xFFFFFFFF : (ghost ? 0xCC94A3B8 : 0xD2F4F7FA)));
                canvas.drawCircle(cx, cy, outerR, pRing);

                // Optional Crisp Vector Icon above bottom caption (Image 4 style!)
                if (!iconKey.isEmpty() && innerR >= 18f) {
                    drawActionVectorIcon(canvas, cx, cy - innerR * 0.22f, innerR * 0.38f, pressed ? 0xFF042F2E : 0xF5FFFFFF);
                }
            } else {
                // Pill / Rectangular Double-Ring Crystal Droplet
                float rad = Math.min(w, h) * 0.34f;
                rect.set(2f, 2f, w - 2f, h - 2f);
                pFill.setStyle(Paint.Style.FILL);
                pFill.setShader(pressed
                        ? new LinearGradient(0f, 0f, 0f, h, 0xEE5CF2D6, 0xEE22A892, Shader.TileMode.CLAMP)
                        : new LinearGradient(0f, 0f, 0f, h, 0xA826303E, 0xBA141A24, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(rect, rad, rad, pFill);

                pSpec.setStyle(Paint.Style.FILL);
                pSpec.setShader(new LinearGradient(0f, 3f, 0f, h * 0.45f, 0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                RectF sp = new RectF(rad * 0.45f, 3f, w - rad * 0.45f, h * 0.45f);
                canvas.drawRoundRect(sp, rad * 0.45f, rad * 0.45f, pSpec);

                pRing.setStyle(Paint.Style.STROKE);
                pRing.setPathEffect(ghost ? new DashPathEffect(new float[]{10f, 7f}, 0f) : null);
                pRing.setStrokeWidth(selected ? 3.5f : (pressed ? 2.6f : 1.8f));
                pRing.setColor(selected ? 0xFFF5C76B : (pressed ? 0xFFFFFFFF : 0xC8F0F4F8));
                canvas.drawRoundRect(rect, rad, rad, pRing);
            }
        }

        private void drawActionVectorIcon(Canvas canvas, float cx, float cy, float s, int color) {
            pIcon.setColor(color);
            pIcon.setStrokeCap(Paint.Cap.ROUND);
            pIcon.setStrokeJoin(Paint.Join.ROUND);
            pIcon.setStrokeWidth(Math.max(2f, s * 0.17f));
            iconPath.reset();

            if (iconKey.contains("attack") || iconKey.contains("攻击") || iconKey.equals("lmb") || iconKey.equals("左键") || iconKey.contains("开火")) {
                // Crisp Sword icon (Image 4 Attack!)
                pIcon.setStyle(Paint.Style.STROKE);
                canvas.drawLine(cx - s * 0.65f, cy + s * 0.65f, cx + s * 0.72f, cy - s * 0.72f, pIcon);
                canvas.drawLine(cx - s * 0.42f, cy + s * 0.10f, cx - s * 0.08f, cy + s * 0.44f, pIcon);
                pIcon.setStyle(Paint.Style.FILL);
                iconPath.moveTo(cx + s * 0.78f, cy - s * 0.78f);
                iconPath.lineTo(cx + s * 0.40f, cy - s * 0.68f);
                iconPath.lineTo(cx + s * 0.68f, cy - s * 0.40f);
                iconPath.close();
                canvas.drawPath(iconPath, pIcon);
            } else if (iconKey.contains("dodge") || iconKey.contains("闪避") || iconKey.equals("rmb") || iconKey.equals("右键")) {
                // Dash crescent + right arrow (Image 4 Dodge!)
                pIcon.setStyle(Paint.Style.STROKE);
                rect.set(cx - s * 0.7f, cy - s * 0.65f, cx + s * 0.45f, cy + s * 0.65f);
                canvas.drawArc(rect, 115f, 130f, false, pIcon);
                canvas.drawLine(cx - s * 0.25f, cy, cx + s * 0.72f, cy, pIcon);
                canvas.drawLine(cx + s * 0.36f, cy - s * 0.32f, cx + s * 0.72f, cy, pIcon);
                canvas.drawLine(cx + s * 0.36f, cy + s * 0.32f, cx + s * 0.72f, cy, pIcon);
            } else if (iconKey.contains("skill") || iconKey.contains("技能") || iconKey.equals("q")) {
                // Starburst magic ring (Image 4 Skill!)
                pIcon.setStyle(Paint.Style.STROKE);
                canvas.drawCircle(cx, cy, s * 0.48f, pIcon);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4.0;
                    canvas.drawLine(
                            cx + (float) Math.cos(a) * s * 0.56f, cy + (float) Math.sin(a) * s * 0.56f,
                            cx + (float) Math.cos(a) * s * 0.85f, cy + (float) Math.sin(a) * s * 0.85f, pIcon);
                }
                pIcon.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, s * 0.20f, pIcon);
            } else if (iconKey.contains("jump") || iconKey.contains("跳")) {
                // Dynamic Leap / Runner silhouette (Image 4 Jump!)
                pIcon.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx + s * 0.16f, cy - s * 0.62f, s * 0.21f, pIcon);
                pIcon.setStyle(Paint.Style.STROKE);
                canvas.drawLine(cx + s * 0.08f, cy - s * 0.32f, cx - s * 0.10f, cy + s * 0.14f, pIcon);
                canvas.drawLine(cx - s * 0.42f, cy - s * 0.12f, cx + s * 0.48f, cy - s * 0.24f, pIcon);
                canvas.drawLine(cx - s * 0.10f, cy + s * 0.14f, cx + s * 0.42f, cy + s * 0.45f, pIcon);
                canvas.drawLine(cx - s * 0.10f, cy + s * 0.14f, cx - s * 0.48f, cy + s * 0.62f, pIcon);
            } else if (iconKey.equals("space") || iconKey.equals("空格")) {
                // Diagonal energy blade / Space slash (Image 4 Space!)
                pIcon.setStyle(Paint.Style.STROKE);
                canvas.drawLine(cx - s * 0.58f, cy + s * 0.58f, cx + s * 0.58f, cy - s * 0.58f, pIcon);
                canvas.drawLine(cx - s * 0.22f, cy + s * 0.58f, cx + s * 0.58f, cy - s * 0.22f, pIcon);
            } else if (iconKey.contains("shift") || iconKey.contains("冲刺") || iconKey.contains("sprint")) {
                // Mouse / Sprint capsule (Image 4 Shift!)
                pIcon.setStyle(Paint.Style.STROKE);
                rect.set(cx - s * 0.44f, cy - s * 0.66f, cx + s * 0.44f, cy + s * 0.66f);
                canvas.drawRoundRect(rect, s * 0.44f, s * 0.44f, pIcon);
                canvas.drawLine(cx, cy - s * 0.42f, cx, cy - s * 0.08f, pIcon);
            } else if (iconKey.equals("e")) {
                // Camera / Interact icon (Image 4 E!)
                pIcon.setStyle(Paint.Style.STROKE);
                rect.set(cx - s * 0.68f, cy - s * 0.42f, cx + s * 0.68f, cy + s * 0.52f);
                canvas.drawRoundRect(rect, s * 0.18f, s * 0.18f, pIcon);
                canvas.drawCircle(cx, cy + s * 0.05f, s * 0.24f, pIcon);
            } else if (iconKey.equals("f")) {
                // Flag / Mark icon (Image 4 F!)
                pIcon.setStyle(Paint.Style.STROKE);
                canvas.drawLine(cx - s * 0.34f, cy - s * 0.62f, cx - s * 0.34f, cy + s * 0.66f, pIcon);
                pIcon.setStyle(Paint.Style.FILL);
                iconPath.moveTo(cx - s * 0.34f, cy - s * 0.62f);
                iconPath.lineTo(cx + s * 0.52f, cy - s * 0.30f);
                iconPath.lineTo(cx - s * 0.34f, cy + s * 0.04f);
                iconPath.close();
                canvas.drawPath(iconPath, pIcon);
            } else if (iconKey.equals("r")) {
                // Reload circular arrow
                pIcon.setStyle(Paint.Style.STROKE);
                rect.set(cx - s * 0.55f, cy - s * 0.55f, cx + s * 0.55f, cy + s * 0.55f);
                canvas.drawArc(rect, -45f, 275f, false, pIcon);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ==================== IMAGE 4 GLOWING GOLD RESOLUTION NODE SLIDER ====================

    /**
     * Exact Image 4 replica: glowing champagne-gold discrete slider (720P — 1080P — 2K — 4K 原画)
     * with smooth animated liquid golden halo ring thumb.
     */
    public static final class GoldResolutionSliderView extends View {
        public interface OnStopSelectedListener {
            void onStopSelected(int stopIndex);
        }

        private final String[] labels = { "720P", "1080P", "2K", "4K 原画" };
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nodePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int selectedStop = 3; // 0=720P, 1=1080P, 2=2K, 3=4K 原画
        private float animStop = 3f;
        private ValueAnimator knobAnim;
        private OnStopSelectedListener listener;

        public GoldResolutionSliderView(Context ctx) {
            super(ctx);
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setTextSize(DisplayScaleHelper.dpf(ctx, 11.2f));
            labelPaint.setTypeface(Typeface.DEFAULT_BOLD);
        }

        public void setOnStopSelectedListener(OnStopSelectedListener l) {
            this.listener = l;
        }

        public void setSelectedStop(int stop, boolean animate) {
            int clamped = Math.max(0, Math.min(labels.length - 1, stop));
            selectedStop = clamped;
            if (!animate) {
                if (knobAnim != null) knobAnim.cancel();
                animStop = clamped;
                invalidate();
                return;
            }
            if (knobAnim != null) knobAnim.cancel();
            knobAnim = ValueAnimator.ofFloat(animStop, (float) clamped);
            knobAnim.setDuration(260);
            knobAnim.setInterpolator(new DecelerateInterpolator());
            knobAnim.addUpdateListener(a -> {
                animStop = (float) a.getAnimatedValue();
                invalidate();
            });
            knobAnim.start();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = DisplayScaleHelper.dp(getContext(), 54);
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float padX = DisplayScaleHelper.dpf(getContext(), 26f);
            float trackY = DisplayScaleHelper.dpf(getContext(), 19f);
            float span = Math.max(1f, w - padX * 2f);
            int n = labels.length;

            // Background recessed track
            trackPaint.setStrokeCap(Paint.Cap.ROUND);
            trackPaint.setStrokeWidth(DisplayScaleHelper.dpf(getContext(), 2.6f));
            trackPaint.setColor(0x558E96A4);
            canvas.drawLine(padX, trackY, padX + span, trackY, trackPaint);

            // Luminous champagne-gold active track
            float knobX = padX + (animStop / (n - 1)) * span;
            activePaint.setStrokeCap(Paint.Cap.ROUND);
            activePaint.setStrokeWidth(DisplayScaleHelper.dpf(getContext(), 3.2f));
            activePaint.setShader(new LinearGradient(padX, trackY, knobX + 1f, trackY,
                    0x88E8C684, 0xFFFFE099, Shader.TileMode.CLAMP));
            canvas.drawLine(padX, trackY, knobX, trackY, activePaint);

            // Discrete circular node stops + bottom labels
            float nodeR = DisplayScaleHelper.dpf(getContext(), 4.2f);
            float labelY = DisplayScaleHelper.dpf(getContext(), 45f);
            for (int i = 0; i < n; i++) {
                float nx = padX + ((float) i / (n - 1)) * span;
                boolean reached = i <= selectedStop;
                nodePaint.setStyle(Paint.Style.FILL);
                nodePaint.setColor(reached ? 0xFFF5D28C : 0x888E96A4);
                canvas.drawCircle(nx, trackY, nodeR, nodePaint);

                labelPaint.setColor(i == selectedStop ? 0xFFFFE099 : 0xB8CBD5E1);
                canvas.drawText(labels[i], nx, labelY, labelPaint);
            }

            // Signature Image 4 Luminous Double-Ring Gold Water-Droplet Halo Knob
            float haloR = DisplayScaleHelper.dpf(getContext(), 16f);
            knobPaint.setStyle(Paint.Style.FILL);
            knobPaint.setShader(new RadialGradient(knobX, trackY, haloR,
                    new int[]{ 0x95FFE099, 0x35F5C76B, 0x00F5C76B },
                    new float[]{ 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
            canvas.drawCircle(knobX, trackY, haloR, knobPaint);

            float ringR = DisplayScaleHelper.dpf(getContext(), 10.2f);
            knobPaint.setShader(null);
            knobPaint.setStyle(Paint.Style.STROKE);
            knobPaint.setStrokeWidth(DisplayScaleHelper.dpf(getContext(), 1.8f));
            knobPaint.setColor(0xEEFFE099);
            canvas.drawCircle(knobX, trackY, ringR, knobPaint);

            float coreR = DisplayScaleHelper.dpf(getContext(), 6.2f);
            knobPaint.setStyle(Paint.Style.FILL);
            knobPaint.setShader(new RadialGradient(knobX - coreR * 0.25f, trackY - coreR * 0.25f, coreR * 1.2f,
                    0xFFFFFFFF, 0xFFF5C76B, Shader.TileMode.CLAMP));
            canvas.drawCircle(knobX, trackY, coreR, knobPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE || act == MotionEvent.ACTION_UP) {
                float padX = DisplayScaleHelper.dpf(getContext(), 26f);
                float span = Math.max(1f, getWidth() - padX * 2f);
                float frac = Math.max(0f, Math.min(1f, (event.getX() - padX) / span));
                int nearest = Math.round(frac * (labels.length - 1));
                if (act == MotionEvent.ACTION_MOVE) {
                    animStop = frac * (labels.length - 1);
                    selectedStop = nearest;
                    invalidate();
                } else if (act == MotionEvent.ACTION_UP) {
                    DisplayScaleHelper.vibrateTick(this, getContext(), false);
                    setSelectedStop(nearest, true);
                    if (listener != null) listener.onStopSelected(nearest);
                }
                return true;
            }
            return super.onTouchEvent(event);
        }
    }

    // ==================== IMAGE 1 GLOWING CYAN QR VIEWFINDER CARD ====================

    /**
     * Exact Image 1 right-phone replica: obsidian glass card with glowing emerald-cyan ambient aura,
     * crisp viewfinder brackets, luminous concentric glass lens rings, and "扫码连接 · QR Scan".
     */
    public static final class QrViewfinderCardView extends View {
        private final boolean dark;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        public QrViewfinderCardView(Context ctx, boolean dark) {
            super(ctx);
            this.dark = dark;
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextSize(DisplayScaleHelper.dpf(ctx, 11.2f));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 4f || h <= 4f) return;
            float rad = DisplayScaleHelper.dpf(getContext(), 20f);
            float cx = w * 0.5f;
            float cy = h * 0.44f;

            // Obsidian card body
            rect.set(2f, 2f, w - 2f, h - 2f);
            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setShader(new LinearGradient(0f, 0f, w, h,
                    dark ? 0xF0111923 : 0xF5F4F9F7,
                    dark ? 0xF00B1218 : 0xF0E6F2EE, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, rad, rad, bgPaint);

            // Central emerald-cyan ambient glow
            int cyan = dark ? 0xFF3FE3C5 : 0xFF0D9488;
            float glowR = Math.min(w, h) * 0.48f;
            glowPaint.setStyle(Paint.Style.FILL);
            glowPaint.setShader(new RadialGradient(cx, cy, glowR,
                    new int[]{ withAlpha(cyan, dark ? 115 : 68), withAlpha(cyan, dark ? 35 : 18), 0x003FE3C5 },
                    new float[]{ 0f, 0.52f, 1f }, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, glowR, glowPaint);

            // Glowing concentric glass lens rings + center water droplet lens
            float lensR = Math.min(w, h) * 0.24f;
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(DisplayScaleHelper.dpf(getContext(), 1.6f));
            ringPaint.setColor(withAlpha(cyan, 180));
            canvas.drawCircle(cx, cy, lensR * 1.18f, ringPaint);

            bgPaint.setShader(new RadialGradient(cx - lensR * 0.2f, cy - lensR * 0.25f, lensR,
                    new int[]{ withAlpha(cyan, 145), dark ? 0xDD10262A : 0xCC164E4A, dark ? 0xEE081216 : 0xCC0D9488 },
                    new float[]{ 0f, 0.6f, 1f }, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, lensR * 0.86f, bgPaint);

            ringPaint.setStrokeWidth(DisplayScaleHelper.dpf(getContext(), 2.2f));
            ringPaint.setColor(0xDD9DFCE8);
            canvas.drawCircle(cx, cy, lensR * 0.52f, ringPaint);

            // 4 Glowing Cyan Viewfinder Corner Brackets
            float boxHalf = Math.min(w, h) * 0.30f;
            float arm = boxHalf * 0.36f;
            float cr = DisplayScaleHelper.dpf(getContext(), 6f);
            bracketPaint.setStyle(Paint.Style.STROKE);
            bracketPaint.setStrokeCap(Paint.Cap.ROUND);
            bracketPaint.setStrokeWidth(DisplayScaleHelper.dpf(getContext(), 2.8f));
            bracketPaint.setColor(cyan);

            float l = cx - boxHalf, t = cy - boxHalf, r = cx + boxHalf, b = cy + boxHalf;
            // TL
            canvas.drawLine(l, t + arm, l, t + cr, bracketPaint);
            canvas.drawLine(l + cr, t, l + arm, t, bracketPaint);
            // TR
            canvas.drawLine(r - arm, t, r - cr, t, bracketPaint);
            canvas.drawLine(r, t + cr, r, t + arm, bracketPaint);
            // BL
            canvas.drawLine(l, b - arm, l, b - cr, bracketPaint);
            canvas.drawLine(l + cr, b, l + arm, b, bracketPaint);
            // BR
            canvas.drawLine(r - arm, b, r - cr, b, bracketPaint);
            canvas.drawLine(r, b - cr, r, b - arm, bracketPaint);

            // Subtle horizontal scan hairline
            ringPaint.setStrokeWidth(DisplayScaleHelper.dpf(getContext(), 1.1f));
            ringPaint.setColor(withAlpha(cyan, 110));
            canvas.drawLine(l - dp(4f), cy, r + dp(4f), cy, ringPaint);

            // Card glowing cyan-gold rim border
            ringPaint.setStrokeWidth(DisplayScaleHelper.dpf(getContext(), 1.4f));
            ringPaint.setShader(new LinearGradient(0f, 0f, w, h,
                    withAlpha(cyan, 195), dark ? 0x66F5C76B : 0x55B8862E, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, rad, rad, ringPaint);
            ringPaint.setShader(null);

            // Caption
            textPaint.setColor(dark ? 0xFFE6F4F1 : 0xFF0F3D38);
            canvas.drawText(I18n.t("扫码连接 · QR Scan"), cx, h - DisplayScaleHelper.dpf(getContext(), 15f), textPaint);
        }

        private float dp(float v) {
            return DisplayScaleHelper.dpf(getContext(), v);
        }
    }

    // ==================== IMAGE 4 NOTCHED FROSTED DYNAMIC ISLAND PANEL ====================

    /**
     * Exact Image 4 replica: dark frosted obsidian glass panel with an upward center pointer notch
     * pointing seamlessly into the Dynamic Island above it.
     */
    public static final class NotchedFrostedPanelDrawable extends Drawable {
        private final float radiusPx;
        private final float notchH;
        private final float notchHalfW;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path panelPath = new Path();
        private final RectF corner = new RectF();

        public NotchedFrostedPanelDrawable(Context ctx) {
            this.radiusPx = DisplayScaleHelper.dpf(ctx, 22f);
            this.notchH = DisplayScaleHelper.dpf(ctx, 9f);
            this.notchHalfW = DisplayScaleHelper.dpf(ctx, 11f);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 8f || h <= notchH + 8f) return;

            float top = notchH;
            float r = Math.min(radiusPx, (h - top) * 0.4f);
            float cx = w * 0.5f;

            panelPath.reset();
            panelPath.moveTo(1.5f + r, top);
            panelPath.lineTo(cx - notchHalfW, top);
            panelPath.lineTo(cx, 1.5f);
            panelPath.lineTo(cx + notchHalfW, top);
            panelPath.lineTo(w - 1.5f - r, top);
            corner.set(w - 1.5f - r * 2f, top, w - 1.5f, top + r * 2f);
            panelPath.arcTo(corner, -90f, 90f, false);
            panelPath.lineTo(w - 1.5f, h - 1.5f - r);
            corner.set(w - 1.5f - r * 2f, h - 1.5f - r * 2f, w - 1.5f, h - 1.5f);
            panelPath.arcTo(corner, 0f, 90f, false);
            panelPath.lineTo(1.5f + r, h - 1.5f);
            corner.set(1.5f, h - 1.5f - r * 2f, 1.5f + r * 2f, h - 1.5f);
            panelPath.arcTo(corner, 90f, 90f, false);
            panelPath.lineTo(1.5f, top + r);
            corner.set(1.5f, top, 1.5f + r * 2f, top + r * 2f);
            panelPath.arcTo(corner, 180f, 90f, false);
            panelPath.close();

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setShader(new LinearGradient(0f, top, 0f, h,
                    new int[]{ 0xE2232830, 0xE8161B23, 0xEE11151C },
                    new float[]{ 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
            canvas.drawPath(panelPath, fillPaint);

            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(1.8f);
            borderPaint.setShader(new LinearGradient(0f, 0f, w, h,
                    new int[]{ 0x80FFFFFF, 0x55E8C684, 0x553FE3C5 },
                    new float[]{ 0f, 0.5f, 1f }, Shader.TileMode.CLAMP));
            canvas.drawPath(panelPath, borderPaint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
