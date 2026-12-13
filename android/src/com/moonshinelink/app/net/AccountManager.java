package com.moonshinelink.app.net;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import com.moonshinelink.app.ui.DisplayScaleHelper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Zero-Server Encrypted Account Mesh Manager (bit-exact match with Windows AppSettings.cs v6.0).
 * Logging into the same Account + Password on PC & Android derives the exact same encrypted EasyTier
 * mesh room & auth token for automatic device discovery, live Screen Wall, and passwordless 1-tap connect.
 */
public final class AccountManager {
    private static final String KEY_LOGGED_IN = "acct_logged_in";
    private static final String KEY_NAME = "acct_name";
    private static final String KEY_SECRET_HASH = "acct_secret_hash";
    private static final String KEY_RELAY_REGION = "relay_region_preset";

    private AccountManager() {}

    public static String computeSecretHash(String account, String password) {
        try {
            String normAcct = account != null ? account.trim().toLowerCase(Locale.US) : "";
            String raw = "moonshine-acct-v6:" + normAcct + ":" + (password != null ? password : "");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : dig) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static void login(Context ctx, String account, String password) {
        String hash = computeSecretHash(account, password);
        SharedPreferences sp = ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE);
        sp.edit()
                .putBoolean(KEY_LOGGED_IN, true)
                .putString(KEY_NAME, account != null ? account.trim() : "")
                .putString(KEY_SECRET_HASH, hash)
                .apply();
    }

    public static void logout(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE);
        sp.edit()
                .putBoolean(KEY_LOGGED_IN, false)
                .putString(KEY_NAME, "")
                .putString(KEY_SECRET_HASH, "")
                .apply();
    }

    public static boolean isLoggedIn(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_LOGGED_IN, false) && getSecretHash(ctx).length() >= 60;
    }

    public static String getAccountName(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE);
        return sp.getString(KEY_NAME, "");
    }

    public static String getSecretHash(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE);
        return sp.getString(KEY_SECRET_HASH, "");
    }

    public static String getNetworkName(Context ctx) {
        String h = getSecretHash(ctx);
        return h.length() >= 60 ? ("msacc-" + h.substring(0, 12)) : "";
    }

    public static String getNetworkSecret(Context ctx) {
        String h = getSecretHash(ctx);
        return h.length() >= 60 ? h.substring(12, 36) : "";
    }

    public static String getAuthToken(Context ctx) {
        String h = getSecretHash(ctx);
        return h.length() >= 60 ? h.substring(36, 60) : "";
    }

    public static String getRelayRegion(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE);
        return sp.getString(KEY_RELAY_REGION, "auto");
    }

    public static void setRelayRegion(Context ctx, String region) {
        SharedPreferences sp = ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_RELAY_REGION, region != null ? region : "auto").apply();
    }

    /**
     * Deterministic mobile virtual IP on 10.144.0.0/16 (oct3 in 190..249, never collides with PC 1..180!).
     */
    public static String computeMobileAccountIp(Context ctx) {
        String seed = null;
        try {
            seed = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Throwable ignored) {}
        if (seed == null || seed.isEmpty()) seed = Build.MODEL + "-" + Build.DEVICE;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(("ms-mb-ip-v6:" + seed).getBytes(StandardCharsets.UTF_8));
            int oct3 = 190 + ((h[0] & 0xFF) % 60);
            int oct4 = 2 + ((h[1] & 0xFF) % 250);
            return "10.144." + oct3 + "." + oct4;
        } catch (Exception e) {
            int oct4 = 10 + (Math.abs(seed.hashCode()) % 220);
            return "10.144.200." + oct4;
        }
    }
}
