package com.moonshinelink.app.ui;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.WindowMetrics;

import java.util.Locale;

/**
 * Deterministic DPI / FontScale sanitizer + Android 15/16 Edge-to-Edge WindowInsets & Haptics helper.
 *
 * Fixes OEM compatibility-mode & post-landscape-return DPI collapse bugs (where density drops to 1.0
 * or fontScale shrinks on Android 14/15/16 ColorOS/Realme/HyperOS devices causing tiny unreadable text).
 */
public final class DisplayScaleHelper {
    public static final String PREFS = "moonshine_prefs_v2";
    public static final String KEY_UI_SCALE = "ui_scale_factor";
    public static final String KEY_HAPTIC = "haptic_enabled";

    private static final int TAG_BASE_PAD = 0x7F0A1101;

    private DisplayScaleHelper() {}

    public static float loadUserUiScale(Context ctx) {
        try {
            float v = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_UI_SCALE, 1.0f);
            return Math.max(0.85f, Math.min(1.25f, v));
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    public static void saveUserUiScale(Context ctx, float scale) {
        float clamped = Math.max(0.85f, Math.min(1.25f, scale));
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(KEY_UI_SCALE, clamped).apply();
    }

    public static boolean isHapticEnabled(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_HAPTIC, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setHapticEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HAPTIC, enabled).apply();
    }

    /**
     * Computes a guaranteed sane logical density from real physical display bounds.
     * Prevents OEM/compat-mode DPI collapse (e.g. density=1.0 on 1440x3132 flagship phones).
     */
    public static float computeSafeDensity(Context ctx) {
        DisplayMetrics origDm = ctx.getResources().getDisplayMetrics();
        Configuration origCfg = ctx.getResources().getConfiguration();

        int realW = origDm.widthPixels;
        int realH = origDm.heightPixels;
        float xdpi = origDm.xdpi;
        float ydpi = origDm.ydpi;

        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                if (Build.VERSION.SDK_INT >= 30) {
                    WindowMetrics metrics = wm.getMaximumWindowMetrics();
                    Rect b = metrics.getBounds();
                    if (b.width() > 0 && b.height() > 0) {
                        realW = b.width();
                        realH = b.height();
                    }
                } else {
                    @SuppressWarnings("deprecation")
                    Display d = wm.getDefaultDisplay();
                    if (d != null) {
                        DisplayMetrics rm = new DisplayMetrics();
                        d.getRealMetrics(rm);
                        if (rm.widthPixels > 0 && rm.heightPixels > 0) {
                            realW = rm.widthPixels;
                            realH = rm.heightPixels;
                            xdpi = rm.xdpi;
                            ydpi = rm.ydpi;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        int shortPx = Math.max(320, Math.min(realW, realH));
        int longPx = Math.max(shortPx, Math.max(realW, realH));

        float reportedDensity = origCfg.densityDpi > 0 ? (origCfg.densityDpi / 160f) : origDm.density;
        if (reportedDensity <= 0.25f || reportedDensity > 8f) {
            reportedDensity = Math.max(1.0f, shortPx / 392f);
        }

        // Estimate physical short-side inches cleanly to distinguish phones from tablets/foldables
        float refDpi = (xdpi >= 120f && xdpi <= 800f && ydpi >= 120f && ydpi <= 800f)
                ? Math.min(xdpi, ydpi)
                : (reportedDensity * 160f);
        float shortInches = shortPx / Math.max(120f, refDpi);
        float aspect = (float) longPx / (float) shortPx;
        boolean isTabletOrUnfolded = (shortInches >= 5.0f && shortPx >= 1400)
                || (shortInches >= 4.7f && aspect < 1.45f && shortPx >= 1200);

        float reportedSwDp = shortPx / reportedDensity;
        float safeDensity = reportedDensity;

        if (isTabletOrUnfolded) {
            if (reportedSwDp > 880f) {
                safeDensity = shortPx / 720f;
            } else if (reportedSwDp < 480f) {
                safeDensity = shortPx / 600f;
            }
        } else {
            // Standard phone: sane logical shortest width MUST stay in [350dp..430dp]
            if (reportedSwDp > 435f) {
                safeDensity = shortPx / 392f;
            } else if (reportedSwDp < 330f) {
                safeDensity = shortPx / 360f;
            }
        }

        float userScale = loadUserUiScale(ctx);
        return Math.max(1.25f, Math.min(5.2f, safeDensity * userScale));
    }

    public static float computeSafeFontScale(Configuration cfg) {
        float fs = cfg != null ? cfg.fontScale : 1.0f;
        if (fs <= 0.1f || Float.isNaN(fs)) fs = 1.0f;
        return Math.max(0.92f, Math.min(1.20f, fs));
    }

    /**
     * Call from Activity.attachBaseContext(DisplayScaleHelper.wrapContext(newBase)).
     */
    public static Context wrapContext(Context newBase) {
        if (newBase == null) return null;
        try {
            Configuration origCfg = newBase.getResources().getConfiguration();
            float safeDensity = computeSafeDensity(newBase);
            float safeFontScale = computeSafeFontScale(origCfg);
            int targetDpi = Math.round(safeDensity * 160f);

            Configuration fixedCfg = new Configuration(origCfg);
            fixedCfg.densityDpi = targetDpi;
            fixedCfg.fontScale = safeFontScale;
            return newBase.createConfigurationContext(fixedCfg);
        } catch (Throwable ignored) {
            return newBase;
        }
    }

    /**
     * Re-asserts safe DisplayMetrics on an Activity after rotation, multi-window, or returning
     * from landscape StreamActivity on aggressive OEM ROMs. Returns true if metrics drifted.
     */
    @SuppressWarnings("deprecation")
    public static boolean sanitizeActivityMetrics(Activity activity) {
        if (activity == null) return false;
        try {
            Resources res = activity.getResources();
            DisplayMetrics dm = res.getDisplayMetrics();
            Configuration cfg = res.getConfiguration();
            float safeDensity = computeSafeDensity(activity);
            float safeFontScale = computeSafeFontScale(cfg);
            int safeDpi = Math.round(safeDensity * 160f);

            boolean drifted = Math.abs(dm.density - safeDensity) > 0.08f
                    || Math.abs(dm.scaledDensity - (safeDensity * safeFontScale)) > 0.10f
                    || Math.abs(cfg.densityDpi - safeDpi) > 14;

            if (drifted) {
                dm.density = safeDensity;
                dm.densityDpi = safeDpi;
                dm.scaledDensity = safeDensity * safeFontScale;
                cfg.densityDpi = safeDpi;
                cfg.fontScale = safeFontScale;
                res.updateConfiguration(cfg, dm);
            }
            return drifted;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int dp(Context ctx, float dpValue) {
        float d = ctx != null ? ctx.getResources().getDisplayMetrics().density : 2.5f;
        if (d < 1.0f || d > 6.0f) d = computeSafeDensity(ctx);
        return Math.round(dpValue * d);
    }

    public static float dpf(Context ctx, float dpValue) {
        float d = ctx != null ? ctx.getResources().getDisplayMetrics().density : 2.5f;
        if (d < 1.0f || d > 6.0f) d = computeSafeDensity(ctx);
        return dpValue * d;
    }

    public static String describeDisplayMetrics(Context ctx) {
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int sw = Math.min(dm.widthPixels, dm.heightPixels);
        int lw = Math.max(dm.widthPixels, dm.heightPixels);
        int swDp = Math.round(sw / Math.max(0.5f, dm.density));
        return String.format(Locale.US, "%d×%d · %.2fx (%ddp) · DPI %d · 字体保护已生效",
                sw, lw, dm.density, swDp, dm.densityDpi);
    }

    /**
     * Full Android 15/16 (targetSdk 35) Edge-to-Edge WindowInsets & System Bars styling.
     * Ensures zero collision with status bars, punch-hole cutouts, and gesture navigation bars.
     */
    @SuppressWarnings("deprecation")
    public static void applyEdgeToEdge(Activity activity, boolean darkTheme, View root, View topBar, View bottomBar) {
        applyEdgeToEdge(activity, darkTheme, root, topBar, bottomBar, (View[]) null);
    }

    @SuppressWarnings("deprecation")
    public static void applyEdgeToEdge(Activity activity, boolean darkTheme, View root, View topBar, View bottomBar, View... extraOverlays) {
        if (activity == null) return;
        Window window = activity.getWindow();
        if (window == null) return;

        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
            window.setStatusBarContrastEnforced(false);
        }

        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(darkTheme ? 0 : mask, mask);
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (!darkTheme) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            window.getDecorView().setSystemUiVisibility(flags);
        }

        if (topBar != null) recordBasePadding(topBar);
        if (bottomBar != null) recordBasePadding(bottomBar);
        if (extraOverlays != null) {
            for (View ov : extraOverlays) {
                if (ov != null) recordBasePadding(ov);
            }
        }
        if (root != null) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                int topInset = 0;
                int bottomInset = 0;
                int leftInset = 0;
                int rightInset = 0;
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets sys = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    Insets ime = insets.getInsets(WindowInsets.Type.ime());
                    topInset = sys.top;
                    bottomInset = Math.max(sys.bottom, ime.bottom);
                    leftInset = sys.left;
                    rightInset = sys.right;
                } else {
                    topInset = insets.getSystemWindowInsetTop();
                    bottomInset = insets.getSystemWindowInsetBottom();
                    leftInset = insets.getSystemWindowInsetLeft();
                    rightInset = insets.getSystemWindowInsetRight();
                }

                if (topBar != null) {
                    int[] bp = getBasePadding(topBar);
                    topBar.setPadding(bp[0] + leftInset, bp[1] + topInset, bp[2] + rightInset, bp[3]);
                }
                if (bottomBar != null) {
                    int[] bp = getBasePadding(bottomBar);
                    bottomBar.setPadding(bp[0] + leftInset, bp[1], bp[2] + rightInset, bp[3] + bottomInset);
                }
                if (extraOverlays != null) {
                    for (View ov : extraOverlays) {
                        if (ov != null) {
                            int[] bp = getBasePadding(ov);
                            ov.setPadding(bp[0] + leftInset, bp[1] + topInset, bp[2] + rightInset, bp[3] + bottomInset);
                        }
                    }
                }
                return insets;
            });
            root.requestApplyInsets();
        }
    }

    private static void recordBasePadding(View v) {
        if (v.getTag(TAG_BASE_PAD) == null) {
            v.setTag(TAG_BASE_PAD, new int[]{v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), v.getPaddingBottom()});
        }
    }

    private static int[] getBasePadding(View v) {
        Object o = v.getTag(TAG_BASE_PAD);
        if (o instanceof int[]) return (int[]) o;
        return new int[]{v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), v.getPaddingBottom()};
    }

    /**
     * Crisp low-latency haptic feedback for virtual controls and key taps.
     */
    public static void vibrateTick(View view, Context ctx, boolean strong) {
        if (ctx == null || !isHapticEnabled(ctx)) return;
        try {
            if (view != null) {
                int flag = strong ? HapticFeedbackConstants.VIRTUAL_KEY : HapticFeedbackConstants.KEYBOARD_TAP;
                if (Build.VERSION.SDK_INT >= 30 && !strong) {
                    flag = HapticFeedbackConstants.CLOCK_TICK;
                }
                if (view.performHapticFeedback(flag, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)) {
                    return;
                }
            }
            Vibrator vib = null;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = (VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) vib = vm.getDefaultVibrator();
            } else {
                @SuppressWarnings("deprecation")
                Vibrator v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
                vib = v;
            }
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 29) {
                    vib.vibrate(VibrationEffect.createPredefined(
                            strong ? VibrationEffect.EFFECT_CLICK : VibrationEffect.EFFECT_TICK));
                } else {
                    vib.vibrate(VibrationEffect.createOneShot(strong ? 14 : 8, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            }
        } catch (Throwable ignored) {}
    }
}
