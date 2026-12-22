package com.moonshinelink.app.net;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import com.moonshinelink.app.model.HostEndpoint;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight 30fps MJPEG Live Screen Wall client for Android MainActivity.
 * - Connects directly via LAN IP or Public IPv6 to /api/v1/screen-wall/stream?fps=30
 * - Zero-bloat binary Content-Length multipart reader + RGB_565 fast decode + UI frame coalescing
 * - Caches latest decoded Bitmap per host key so card re-renders never flicker
 * - Strictly pauses/stops all connections when app backgrounds, leaves Tab 0, or enters remote stream.
 */
public final class ScreenWallStreamClient {
    public interface FrameListener {
        void onFrame(String stableKey, Bitmap frame, int liveFps);
        void onStateChanged(String stableKey, boolean live);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final FrameListener listener;
    private final ConcurrentHashMap<String, StreamSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Bitmap> latestFrames = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> latestFpsMap = new ConcurrentHashMap<>();
    private final AtomicBoolean active = new AtomicBoolean(false);

    public ScreenWallStreamClient(FrameListener listener) {
        this.listener = listener;
    }

    public Bitmap getCachedFrame(String stableKey) {
        return stableKey != null ? latestFrames.get(stableKey) : null;
    }

    public int getLiveFps(String stableKey) {
        if (stableKey == null) return 0;
        Integer v = latestFpsMap.get(stableKey);
        return v != null ? v : 0;
    }

    public boolean isLive(String stableKey) {
        if (stableKey == null) return false;
        StreamSession s = sessions.get(stableKey);
        return s != null && s.isLive;
    }

    public synchronized void syncTargets(List<HostEndpoint> onlineHosts, Map<String, String> authMap, boolean enabled) {
        if (!enabled || onlineHosts == null || onlineHosts.isEmpty()) {
            stopAll();
            return;
        }
        active.set(true);

        Set<String> keepKeys = new HashSet<>();
        for (HostEndpoint ep : onlineHosts) {
            if (ep == null) continue;
            String key = ep.stableKey();
            String url = buildStreamUrl(ep, authMap != null ? authMap.get(ep.deviceId) : null);
            if (url == null) continue;
            keepKeys.add(key);

            StreamSession existing = sessions.get(key);
            if (existing != null && url.equals(existing.streamUrl) && !existing.stopped.get()) {
                continue;
            }
            if (existing != null) {
                existing.stop();
                sessions.remove(key);
            }
            StreamSession next = new StreamSession(key, url);
            sessions.put(key, next);
            next.start();
        }

        // Stop sessions for hosts no longer online
        for (String key : new HashSet<>(sessions.keySet())) {
            if (!keepKeys.contains(key)) {
                StreamSession s = sessions.remove(key);
                if (s != null) s.stop();
                latestFpsMap.remove(key);
            }
        }
    }

    public synchronized void clearCache() {
        latestFrames.clear();
        latestFpsMap.clear();
    }

    public synchronized void stopAll() {
        active.set(false);
        for (StreamSession s : sessions.values()) {
            s.stop();
        }
        sessions.clear();
        latestFpsMap.clear();
    }

    private static String buildStreamUrl(HostEndpoint ep, String savedAuth) {
        int port = ep.coordPort > 0 ? ep.coordPort : 47991;
        String host = null;
        if (!ep.isP2p && ep.lanIp != null && !ep.lanIp.trim().isEmpty()) {
            host = ep.lanIp.trim();
        } else if (ep.publicIpv6 != null && !ep.publicIpv6.trim().isEmpty()) {
            String v6 = ep.publicIpv6.trim();
            host = v6.startsWith("[") ? v6 : ("[" + v6 + "]");
        } else if (ep.lanIp != null && !ep.lanIp.trim().isEmpty()) {
            host = ep.lanIp.trim();
        }
        if (host == null || host.isEmpty()) return null;

        String effectiveAuth = (ep.auth != null && !ep.auth.trim().isEmpty())
                ? ep.auth.trim()
                : (savedAuth != null ? savedAuth.trim() : "");
        StringBuilder sb = new StringBuilder();
        sb.append("http://").append(host).append(":").append(port).append("/api/v1/screen-wall/stream?fps=30");
        if (!effectiveAuth.isEmpty()) {
            try {
                sb.append("&auth=").append(URLEncoder.encode(effectiveAuth, "UTF-8"));
            } catch (Throwable ignored) {}
        }
        return sb.toString();
    }

    private final class StreamSession {
        final String stableKey;
        final String streamUrl;
        final AtomicBoolean stopped = new AtomicBoolean(false);
        final AtomicBoolean uiDeliveryPending = new AtomicBoolean(false);
        volatile boolean isLive = false;
        volatile HttpURLConnection activeConn;
        Thread worker;

        StreamSession(String stableKey, String streamUrl) {
            this.stableKey = stableKey;
            this.streamUrl = streamUrl;
        }

        void start() {
            worker = new Thread(this::runLoop, "NovaLink-Wall-" + stableKey);
            worker.setDaemon(true);
            worker.start();
        }

        void stop() {
            if (!stopped.compareAndSet(false, true)) return;
            isLive = false;
            HttpURLConnection c = activeConn;
            activeConn = null;
            if (c != null) {
                new Thread(() -> {
                    try { c.disconnect(); } catch (Throwable ignored) {}
                }, "NovaLink-WallClose").start();
            }
            if (worker != null) worker.interrupt();
        }

        void runLoop() {
            int backoffMs = 1500;
            while (!stopped.get() && active.get()) {
                try {
                    streamOnce();
                    backoffMs = 1500;
                } catch (Throwable ignored) {
                } finally {
                    if (isLive) {
                        isLive = false;
                        latestFpsMap.remove(stableKey);
                        mainHandler.post(() -> {
                            if (listener != null) listener.onStateChanged(stableKey, false);
                        });
                    }
                    HttpURLConnection c = activeConn;
                    activeConn = null;
                    if (c != null) {
                        try { c.disconnect(); } catch (Throwable ignored) {}
                    }
                }
                if (stopped.get() || !active.get()) break;
                try { Thread.sleep(backoffMs); } catch (InterruptedException e) { break; }
                backoffMs = Math.min(backoffMs * 2, 6000);
            }
        }

        void streamOnce() throws Exception {
            HttpURLConnection conn = (HttpURLConnection) new URL(streamUrl).openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(4500);
            conn.setRequestMethod("GET");
            conn.setDoInput(true);
            activeConn = conn;

            int code = conn.getResponseCode();
            if (code == 401 || code == 403) {
                // Unauthorized: stop retrying aggressively until host auth updates
                stopped.set(true);
                return;
            }
            if (code != 200) return;

            InputStream raw = conn.getInputStream();
            BufferedInputStream in = new BufferedInputStream(raw, 65536);

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            opts.inDither = false;

            byte[] frameBuf = new byte[128 * 1024];
            long fpsWindowStart = System.currentTimeMillis();
            int fpsCount = 0;
            int reportedFps = 30;

            while (!stopped.get() && active.get()) {
                int contentLength = readPartContentLength(in);
                if (contentLength <= 0 || contentLength > 2 * 1024 * 1024) {
                    if (contentLength < 0) break;
                    continue;
                }
                if (frameBuf.length < contentLength) {
                    frameBuf = new byte[Math.max(contentLength, frameBuf.length * 2)];
                }
                if (!readExact(in, frameBuf, contentLength)) break;

                Bitmap bmp = BitmapFactory.decodeByteArray(frameBuf, 0, contentLength, opts);
                if (bmp == null) continue;
                // Guard against transient pure-black DWM mode-switch frames right after remote disconnect
                if (!isLive && isMostlyBlack(bmp)) continue;

                latestFrames.put(stableKey, bmp);
                fpsCount++;
                long now = System.currentTimeMillis();
                if (now - fpsWindowStart >= 1000L) {
                    reportedFps = Math.max(1, Math.min(30, Math.round(fpsCount * 1000f / (now - fpsWindowStart))));
                    latestFpsMap.put(stableKey, reportedFps);
                    fpsCount = 0;
                    fpsWindowStart = now;
                } else if (!isLive) {
                    latestFpsMap.put(stableKey, 30);
                }

                if (!isLive) {
                    isLive = true;
                    mainHandler.post(() -> {
                        if (listener != null) listener.onStateChanged(stableKey, true);
                    });
                }

                if (uiDeliveryPending.compareAndSet(false, true)) {
                    final int fpsToSend = reportedFps;
                    mainHandler.post(() -> {
                        uiDeliveryPending.set(false);
                        if (stopped.get() || !active.get()) return;
                        Bitmap latest = latestFrames.get(stableKey);
                        if (latest != null && listener != null) {
                            listener.onFrame(stableKey, latest, fpsToSend);
                        }
                    });
                }
            }
        }
    }

    private static boolean isMostlyBlack(Bitmap bmp) {
        try {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            if (w < 8 || h < 8) return true;
            for (int yi = 1; yi <= 3; yi++) {
                int y = (h * yi) / 4;
                for (int xi = 1; xi <= 3; xi++) {
                    int x = (w * xi) / 4;
                    int px = bmp.getPixel(x, y);
                    if (((px >> 16) & 0xFF) > 6 || ((px >> 8) & 0xFF) > 6 || (px & 0xFF) > 6) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int readPartContentLength(BufferedInputStream in) throws Exception {
        int contentLength = 0;
        boolean sawBoundaryOrHeader = false;
        ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(96);
        while (true) {
            lineBuf.reset();
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') break;
                if (b != '\r') lineBuf.write(b);
            }
            if (b == -1 && lineBuf.size() == 0) return -1;
            String line = lineBuf.toString("ISO-8859-1").trim();
            if (line.isEmpty()) {
                if (sawBoundaryOrHeader && contentLength > 0) return contentLength;
                continue;
            }
            sawBoundaryOrHeader = true;
            if (line.regionMatches(true, 0, "Content-Length:", 0, 15)) {
                try {
                    contentLength = Integer.parseInt(line.substring(15).trim());
                } catch (NumberFormatException ignored) {}
            }
        }
    }

    private static boolean readExact(InputStream in, byte[] buf, int len) throws Exception {
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r <= 0) return false;
            off += r;
        }
        return true;
    }
}
