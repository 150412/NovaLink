package com.moonshinelink.app.net;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import com.moonshinelink.app.model.HostEndpoint;
import com.moonshinelink.app.ui.DisplayScaleHelper;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stable Android client identity + throttled presence heartbeat so paired PCs
 * always display this phone accurately in "All Devices" (全部设备) with real online status.
 */
public final class ClientIdentity {
    public static final String APP_VERSION = "2.2.159";
    public static final String OS_NAME = "Android";
    private static final long HEARTBEAT_MIN_INTERVAL_MS = 25_000L;
    private static final ConcurrentHashMap<String, Long> lastHeartbeatMs = new ConcurrentHashMap<>();

    private ClientIdentity() {}

    public static String getDeviceId(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(DisplayScaleHelper.PREFS, Context.MODE_PRIVATE);
        String id = sp.getString("client_device_uuid", "");
        if (id == null || id.trim().isEmpty()) {
            id = "and_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            sp.edit().putString("client_device_uuid", id).apply();
        }
        return id;
    }

    public static String getDeviceName() {
        String mfg = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "";
        String mdl = Build.MODEL != null ? Build.MODEL.trim() : "Android";
        if (!mfg.isEmpty() && !mdl.toLowerCase(Locale.US).startsWith(mfg.toLowerCase(Locale.US))) {
            return mfg + " " + mdl;
        }
        return !mdl.isEmpty() ? mdl : "Android";
    }

    /**
     * Reports this Android phone's presence to a paired/online PC over LAN IP or Public IPv6.
     * Throttled per target PC unless force==true (e.g. immediately after QR pairing).
     */
    public static void sendHeartbeatAsync(final Context ctx, final HostEndpoint ep, final String savedAuth, boolean force) {
        if (ctx == null || ep == null) return;
        final String key = ep.stableKey();
        long now = System.currentTimeMillis();
        if (!force) {
            Long prev = lastHeartbeatMs.get(key);
            if (prev != null && (now - prev) < HEARTBEAT_MIN_INTERVAL_MS) return;
        }
        lastHeartbeatMs.put(key, now);

        final Context appCtx = ctx.getApplicationContext();
        final int port = ep.coordPort > 0 ? ep.coordPort : 47991;
        final String effectiveAuth = (ep.auth != null && !ep.auth.trim().isEmpty())
                ? ep.auth.trim()
                : (savedAuth != null ? savedAuth.trim() : "");

        final List<String> hosts = new ArrayList<>(2);
        String lan = ep.lanIp != null ? ep.lanIp.trim() : "";
        String v6 = ep.publicIpv6 != null ? ep.publicIpv6.trim() : "";
        if (ep.isP2p) {
            if (!v6.isEmpty()) hosts.add(v6);
            if (!lan.isEmpty()) hosts.add(lan);
        } else {
            if (!lan.isEmpty()) hosts.add(lan);
            if (!v6.isEmpty()) hosts.add(v6);
        }
        if (hosts.isEmpty()) return;

        Thread t = new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("deviceId", getDeviceId(appCtx));
                body.put("name", getDeviceName());
                body.put("os", OS_NAME);
                body.put("version", APP_VERSION);
                body.put("auth", effectiveAuth);
                String payload = body.toString();

                byte[] data = payload.getBytes(StandardCharsets.UTF_8);
                for (String h : hosts) {
                    HttpURLConnection conn = null;
                    try {
                        String urlHost = (h.contains(":") && !h.startsWith("[")) ? ("[" + h + "]") : h;
                        String url = "http://" + urlHost + ":" + port + "/api/v1/devices/heartbeat";
                        conn = (HttpURLConnection) new URL(url).openConnection();
                        conn.setConnectTimeout(2200);
                        conn.setReadTimeout(2200);
                        conn.setRequestMethod("POST");
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                        conn.setFixedLengthStreamingMode(data.length);
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(data);
                        }
                        if (conn.getResponseCode() == 200) return;
                    } catch (Throwable ignored) {
                    } finally {
                        if (conn != null) {
                            try { conn.disconnect(); } catch (Throwable ignored) {}
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }, "NovaLink-DevHeartbeat");
        t.setDaemon(true);
        t.start();
    }
}
