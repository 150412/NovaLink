package com.moonshinelink.app.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Obsidian Kinetic (暗曜钛金) & Porcelain Silk (凝脂暖金) Dual-Theme modal dialog system for NovaLink Android.
 * Features champagne-gold to cyan-emerald specular hairline rims, smoked obsidian / warm porcelain surfaces,
 * elastic spring overshoot entrances, and crisp zero-smudge outlines.
 */
public final class LiquidGlassDialog {

    public interface OnItemClick {
        void onClick(int which);
    }

    public interface OnConfirm {
        void onConfirm();
    }

    private LiquidGlassDialog() {}

    public static void safeDismiss(Dialog d) {
        if (d == null) return;
        try {
            if (d.isShowing()) d.dismiss();
        } catch (Throwable ignored) {}
    }

    private static void dismissAnimated(Dialog dlg, View card, Runnable after) {
        if (dlg == null) {
            if (after != null) after.run();
            return;
        }
        if (card == null) {
            safeDismiss(dlg);
            if (after != null) after.run();
            return;
        }
        if (Boolean.TRUE.equals(card.getTag(0x4E4C4447))) return;
        card.setTag(0x4E4C4447, Boolean.TRUE);
        card.animate().cancel();
        card.animate().withLayer()
                .alpha(0f).scaleX(0.93f).scaleY(0.93f).translationY(dp(card.getContext(), 10))
                .setDuration(145)
                .setInterpolator(new PathInterpolator(0.4f, 0f, 1f, 1f))
                .withEndAction(() -> {
                    safeDismiss(dlg);
                    if (after != null) after.run();
                })
                .start();
    }

    private static boolean isContextValidForDialog(Context ctx) {
        Context cur = ctx;
        while (cur instanceof android.content.ContextWrapper) {
            if (cur instanceof android.app.Activity) {
                android.app.Activity act = (android.app.Activity) cur;
                return !act.isFinishing() && !act.isDestroyed();
            }
            cur = ((android.content.ContextWrapper) cur).getBaseContext();
        }
        return cur != null;
    }

    public static boolean isDarkTheme(Context ctx) {
        try {
            return ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE)
                    .getBoolean("dark_theme_v2", true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void styleGlassInput(Context ctx, boolean dark, EditText et) {
        if (et == null) return;
        et.setTextColor(dark ? 0xFFF4F5F8 : 0xFF161A22);
        et.setHintTextColor(dark ? 0xFF8E96A4 : 0xFF6B7280);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(dark ? 0xFF0E121B : 0xFFF0ECE4);
        bg.setCornerRadius(dp(ctx, 14));
        bg.setStroke(dp(ctx, 1f), dark ? 0x38E8C684 : 0x34B8862E);
        et.setBackground(bg);
        et.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
    }

    public static Dialog showSingleChoice(
            Context ctx,
            boolean dark,
            String title,
            String[] items,
            int checkedIndex,
            OnItemClick listener) {
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        final Dialog[] dlgHolder = new Dialog[1];
        final View[] cardHolder = new View[1];
        int accent = dark ? 0xFFE8C684 : 0xFFB8862E;
        int secAccent = dark ? 0xFF3FE3C5 : 0xFF0D9488;
        int textCol = dark ? 0xFFF4F5F8 : 0xFF161A22;

        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            boolean selected = (i == checkedIndex);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(ctx, 14), dp(ctx, 13), dp(ctx, 14), dp(ctx, 13));
            row.setBackground(makeChoiceRowBg(ctx, dark, selected));
            attachSpring(row, 0.97f);

            // Luminous Champagne-Gold Radio Indicator
            FrameLayout radio = new FrameLayout(ctx);
            GradientDrawable ring = new GradientDrawable();
            ring.setShape(GradientDrawable.OVAL);
            if (selected) {
                ring.setColor(dark ? 0x26E8C684 : 0x1CB8862E);
                ring.setStroke(dp(ctx, 1.8f), accent);
            } else {
                ring.setColor(Color.TRANSPARENT);
                ring.setStroke(dp(ctx, 1.4f), dark ? 0x668E96A4 : 0x7794A3B8);
            }
            radio.setBackground(ring);
            if (selected) {
                View innerDot = new View(ctx);
                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                dotBg.setColor(accent);
                innerDot.setBackground(dotBg);
                radio.addView(innerDot, new FrameLayout.LayoutParams(dp(ctx, 9), dp(ctx, 9), Gravity.CENTER));
            }
            row.addView(radio, new LinearLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20)));

            TextView tv = new TextView(ctx);
            tv.setText(I18n.t(items[i]));
            tv.setTextColor(selected ? accent : textCol);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            tv.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            tv.setPadding(dp(ctx, 13), 0, dp(ctx, 6), 0);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (selected) {
                TextView chk = new TextView(ctx);
                chk.setText("✓");
                chk.setTextColor(secAccent);
                chk.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
                chk.setTypeface(null, Typeface.BOLD);
                row.addView(chk);
            }

            row.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, ctx, false);
                dismissAnimated(dlgHolder[0], cardHolder[0], () -> {
                    if (listener != null) listener.onClick(idx);
                });
            });

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rLp.topMargin = dp(ctx, 8);
            list.addView(row, rLp);
        }

        ScrollView sv = wrapBoundedScroll(ctx, list, 0.56f);
        dlgHolder[0] = buildAndShow(ctx, dark, title, null, sv, null, "取消", false, null, cardHolder);
        return dlgHolder[0];
    }

    public static Dialog showActionList(
            Context ctx,
            boolean dark,
            String title,
            String[] items,
            OnItemClick listener) {
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        final Dialog[] dlgHolder = new Dialog[1];
        final View[] cardHolder = new View[1];
        int textCol = dark ? 0xFFF4F5F8 : 0xFF161A22;
        int subCol = dark ? 0xFF8E96A4 : 0xFF64748B;

        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            String raw = items[i] != null ? items[i] : "";
            boolean danger = raw.contains("删除") || raw.contains("清空") || raw.contains("Remove") || raw.contains("Delete");

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(ctx, 14), dp(ctx, 13), dp(ctx, 14), dp(ctx, 13));
            if (danger) {
                GradientDrawable dbg = new GradientDrawable();
                dbg.setColor(dark ? 0x38BE123C : 0xCCFFE4E6);
                dbg.setCornerRadius(dp(ctx, 14));
                dbg.setStroke(dp(ctx, 1f), dark ? 0x66FB7185 : 0xFFFECDD3);
                row.setBackground(dbg);
            } else {
                row.setBackground(makeChoiceRowBg(ctx, dark, false));
            }
            attachSpring(row, 0.97f);

            TextView tv = new TextView(ctx);
            tv.setText(I18n.t(raw));
            tv.setTextColor(danger ? (dark ? 0xFFFDA4AF : 0xFFE11D48) : textCol);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f);
            tv.setTypeface(null, danger ? Typeface.BOLD : Typeface.NORMAL);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView chev = new TextView(ctx);
            chev.setText("›");
            chev.setTextColor(danger ? (dark ? 0xFFFDA4AF : 0xFFE11D48) : subCol);
            chev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            row.addView(chev);

            row.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, ctx, false);
                dismissAnimated(dlgHolder[0], cardHolder[0], () -> {
                    if (listener != null) listener.onClick(idx);
                });
            });

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rLp.topMargin = dp(ctx, 7.5f);
            list.addView(row, rLp);
        }

        ScrollView sv = wrapBoundedScroll(ctx, list, 0.58f);
        dlgHolder[0] = buildAndShow(ctx, dark, title, null, sv, null, "取消", false, null, cardHolder);
        return dlgHolder[0];
    }

    public static Dialog showConfirm(
            Context ctx,
            boolean dark,
            String title,
            String message,
            String positiveText,
            String negativeText,
            boolean destructive,
            OnConfirm onConfirm) {
        return buildAndShow(ctx, dark, title, message, null, positiveText, negativeText, destructive, onConfirm);
    }

    public static Dialog showMessage(
            Context ctx,
            boolean dark,
            String title,
            String message,
            String okText,
            boolean monospace) {
        TextView tv = new TextView(ctx);
        tv.setText(message != null ? message : "");
        tv.setTextColor(dark ? 0xFFE2E8F0 : 0xFF1E293B);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, monospace ? 12f : 13.5f);
        if (monospace) tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(dp(ctx, 3), 1f);
        tv.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(dark ? 0xCC0A0D14 : 0xCCF2EFE8);
        boxBg.setCornerRadius(dp(ctx, 14));
        boxBg.setStroke(dp(ctx, 1f), dark ? 0x34E8C684 : 0x34B8862E);
        tv.setBackground(boxBg);

        ScrollView sv = wrapBoundedScroll(ctx, tv, 0.50f);
        return buildAndShow(ctx, dark, title, null, sv, okText != null ? okText : "确定", null, false, null);
    }

    public static Dialog showCustom(
            Context ctx,
            boolean dark,
            String title,
            String message,
            View customView,
            String positiveText,
            String negativeText,
            boolean destructivePositive,
            OnConfirm onPositive) {
        return buildAndShow(ctx, dark, title, message, customView, positiveText, negativeText, destructivePositive, onPositive);
    }

    private static Dialog buildAndShow(
            Context ctx,
            boolean dark,
            String title,
            String message,
            View bodyView,
            String positiveText,
            String negativeText,
            boolean destructivePositive,
            OnConfirm onPositive) {
        return buildAndShow(ctx, dark, title, message, bodyView, positiveText, negativeText, destructivePositive, onPositive, null);
    }

    private static Dialog buildAndShow(
            Context ctx,
            boolean dark,
            String title,
            String message,
            View bodyView,
            String positiveText,
            String negativeText,
            boolean destructivePositive,
            OnConfirm onPositive,
            View[] cardOut) {
        final Dialog dlg = new Dialog(ctx);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCanceledOnTouchOutside(true);

        int textCol = dark ? 0xFFF5DAA2 : 0xFF161A22;
        int subCol = dark ? 0xFF949BA8 : 0xFF5E6472;

        // Outer Obsidian Kinetic / Porcelain Silk Card
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new DialogLiquidGlassDrawable(dark, dp(ctx, 26)));
        card.setPadding(dp(ctx, 20), dp(ctx, 18), dp(ctx, 20), dp(ctx, 18));
        card.setElevation(0f);
        if (cardOut != null && cardOut.length > 0) cardOut[0] = card;

        // Header Row: Title + Circular Close Button
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(I18n.t(title != null ? title : ""));
        tvTitle.setTextColor(textCol);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnX = new TextView(ctx);
        btnX.setText("✕");
        btnX.setTextColor(subCol);
        btnX.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        btnX.setTypeface(null, Typeface.BOLD);
        btnX.setGravity(Gravity.CENTER);
        GradientDrawable xBg = new GradientDrawable();
        xBg.setShape(GradientDrawable.OVAL);
        xBg.setColor(dark ? 0x1EE8C684 : 0x1AB8862E);
        btnX.setBackground(xBg);
        attachSpring(btnX, 0.88f);
        btnX.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, ctx, false);
            dismissAnimated(dlg, card, null);
        });
        LinearLayout.LayoutParams xLp = new LinearLayout.LayoutParams(dp(ctx, 28), dp(ctx, 28));
        xLp.leftMargin = dp(ctx, 10);
        header.addView(btnX, xLp);
        card.addView(header);

        if (message != null && !message.isEmpty()) {
            TextView tvMsg = new TextView(ctx);
            tvMsg.setText(I18n.t(message));
            tvMsg.setTextColor(subCol);
            tvMsg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
            tvMsg.setLineSpacing(dp(ctx, 3.5f), 1f);
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mLp.topMargin = dp(ctx, 10);
            card.addView(tvMsg, mLp);
        }

        if (bodyView != null) {
            if (bodyView.getParent() instanceof ViewGroup) {
                ((ViewGroup) bodyView.getParent()).removeView(bodyView);
            }
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = dp(ctx, 14);
            card.addView(bodyView, bLp);
        }

        // Bottom Action Buttons Row
        if ((positiveText != null && !positiveText.isEmpty()) || (negativeText != null && !negativeText.isEmpty())) {
            LinearLayout btnRow = new LinearLayout(ctx);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            brLp.topMargin = dp(ctx, 16);

            boolean hasPos = positiveText != null && !positiveText.isEmpty();
            boolean hasNeg = negativeText != null && !negativeText.isEmpty();

            if (hasNeg) {
                TextView btnNeg = new TextView(ctx);
                btnNeg.setText(I18n.t(negativeText));
                btnNeg.setTextColor(dark ? 0xFFD6DCE8 : 0xFF333945);
                btnNeg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.8f);
                btnNeg.setTypeface(null, Typeface.BOLD);
                btnNeg.setGravity(Gravity.CENTER);
                btnNeg.setMinHeight(dp(ctx, 44));
                btnNeg.setPadding(dp(ctx, 14), dp(ctx, 11), dp(ctx, 14), dp(ctx, 11));
                GradientDrawable nBg = new GradientDrawable();
                nBg.setColor(dark ? 0xFF181D29 : 0xFFECE7DE);
                nBg.setStroke(dp(ctx, 0.8f), dark ? 0x26E8C684 : 0x24B8862E);
                nBg.setCornerRadius(dp(ctx, 14));
                btnNeg.setBackground(nBg);
                attachSpring(btnNeg, 0.96f);
                btnNeg.setOnClickListener(v -> {
                    DisplayScaleHelper.vibrateTick(v, ctx, false);
                    dismissAnimated(dlg, card, null);
                });
                LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (hasPos) nLp.rightMargin = dp(ctx, 10);
                btnRow.addView(btnNeg, nLp);
            }

            if (hasPos) {
                TextView btnPos = new TextView(ctx);
                btnPos.setText(I18n.t(positiveText));
                btnPos.setTextColor(destructivePositive ? Color.WHITE : (dark ? 0xFF0B0E15 : Color.WHITE));
                btnPos.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.8f);
                btnPos.setTypeface(null, Typeface.BOLD);
                btnPos.setGravity(Gravity.CENTER);
                btnPos.setMinHeight(dp(ctx, 44));
                btnPos.setPadding(dp(ctx, 14), dp(ctx, 11), dp(ctx, 14), dp(ctx, 11));
                GradientDrawable pBg;
                if (destructivePositive) {
                    pBg = new GradientDrawable();
                    pBg.setColor(dark ? 0xFFFF453A : 0xFFE11D48);
                } else {
                    pBg = new GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            dark ? new int[]{0xFFF5DAA2, 0xFFD4A553} : new int[]{0xFFC9983E, 0xFF986B20}
                    );
                }
                pBg.setCornerRadius(dp(ctx, 14));
                btnPos.setBackground(pBg);
                attachSpring(btnPos, 0.96f);
                btnPos.setOnClickListener(v -> {
                    DisplayScaleHelper.vibrateTick(v, ctx, true);
                    dismissAnimated(dlg, card, () -> {
                        if (onPositive != null) onPositive.onConfirm();
                    });
                });
                LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, hasNeg ? 1.15f : 1f);
                btnRow.addView(btnPos, pLp);
            }

            card.addView(btnRow, brLp);
        }

        FrameLayout outer = new FrameLayout(ctx);
        outer.setBackgroundColor(Color.TRANSPARENT);
        outer.setPadding(dp(ctx, 16), dp(ctx, 16), dp(ctx, 16), dp(ctx, 16));
        outer.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(outer);

        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams wlp = win.getAttributes();
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            int maxW = Math.min(dm.widthPixels - dp(ctx, 20), dp(ctx, 412));
            wlp.width = maxW;
            wlp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            wlp.gravity = Gravity.CENTER;
            wlp.dimAmount = dark ? 0.58f : 0.28f;
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                win.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                wlp.setBlurBehindRadius(dp(ctx, 28));
            }
            win.setAttributes(wlp);
        }

        I18n.localizeViewTree(card);
        if (!isContextValidForDialog(ctx)) {
            return dlg;
        }
        try {
            dlg.show();
        } catch (Throwable ignored) {
            return dlg;
        }

        // Elastic Kinetic Spring Entrance
        card.setAlpha(0f);
        card.setScaleX(0.92f);
        card.setScaleY(0.92f);
        card.setTranslationY(dp(ctx, 16));
        card.animate().withLayer()
                .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(270)
                .setInterpolator(new PathInterpolator(0.16f, 1f, 0.3f, 1f))
                .start();
        return dlg;
    }

    private static ScrollView wrapBoundedScroll(Context ctx, View child, float maxHeightRatio) {
        final int maxH = Math.round(ctx.getResources().getDisplayMetrics().heightPixels * maxHeightRatio);
        ScrollView sv = new ScrollView(ctx) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int capped = MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST);
                super.onMeasure(widthMeasureSpec, capped);
            }
        };
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(child, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private static GradientDrawable makeChoiceRowBg(Context ctx, boolean dark, boolean selected) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(ctx, 14));
        if (selected) {
            bg.setColor(dark ? 0x24E8C684 : 0x1BB8862E);
            bg.setStroke(dp(ctx, 1.15f), dark ? 0x80E8C684 : 0x80B8862E);
        } else {
            bg.setColor(dark ? 0xFF141822 : 0xFFF3EFE8);
            bg.setStroke(dp(ctx, 0.7f), dark ? 0x20E8C684 : 0x1AB8862E);
        }
        return bg;
    }

    private static void attachSpring(View v, float pressedScale) {
        v.setOnTouchListener((view, ev) -> {
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(pressedScale).scaleY(pressedScale).alpha(0.92f)
                        .setDuration(80).setInterpolator(new DecelerateInterpolator()).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(200).setInterpolator(new OvershootInterpolator(1.6f)).start();
            }
            return false;
        });
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /** Multi-layer Obsidian Kinetic / Porcelain Silk card background for dialogs (Zero HWUI smudge). */
    private static final class DialogLiquidGlassDrawable extends Drawable {
        private final boolean dark;
        private final float radiusPx;
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final Path clipPath = new Path();

        DialogLiquidGlassDrawable(boolean dark, float radiusPx) {
            this.dark = dark;
            this.radiusPx = radiusPx;
            fillP.setStyle(Paint.Style.FILL);
            sheenP.setStyle(Paint.Style.FILL);
            borderP.setStyle(Paint.Style.STROKE);
        }

        @Override
        public void draw(Canvas canvas) {
            rf.set(getBounds());
            if (rf.width() <= 0 || rf.height() <= 0) return;
            rf.inset(1.2f, 1.2f);

            fillP.setShader(new LinearGradient(0, rf.top, 0, rf.bottom,
                    dark ? new int[]{0xF2141824, 0xEE0B0E15}
                         : new int[]{0xFAFCFBF8, 0xF5F4F0E8},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rf, radiusPx, radiusPx, fillP);

            float sheenH = Math.min(rf.height() * 0.30f, 92f);
            sheenP.setShader(new LinearGradient(0, rf.top, 0, rf.top + sheenH,
                    dark ? new int[]{0x18E8C684, 0x00E8C684}
                         : new int[]{0x80FFFFFF, 0x00FFFFFF},
                    null, Shader.TileMode.CLAMP));
            clipPath.reset();
            clipPath.addRoundRect(rf, radiusPx, radiusPx, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clipPath);
            canvas.drawRect(rf.left, rf.top, rf.right, rf.top + sheenH, sheenP);
            canvas.restore();

            borderP.setStrokeWidth(dark ? 2.2f : 1.8f);
            borderP.setShader(new LinearGradient(rf.left, rf.top, rf.right, rf.bottom,
                    dark ? new int[]{0x70E8C684, 0x24FFFFFF, 0x583FE3C5}
                         : new int[]{0x58B8862E, 0xAAFFFFFF, 0x440D9488},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rf, radiusPx, radiusPx, borderP);
        }

        @Override
        public void getOutline(Outline outline) {
            Rect b = getBounds();
            if (b != null && !b.isEmpty()) {
                outline.setRoundRect(b, radiusPx);
                outline.setAlpha(0f);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
