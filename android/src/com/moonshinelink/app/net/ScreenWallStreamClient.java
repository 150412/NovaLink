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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-performance Multi-Quality & Multi-FPS (5~60fps) MJPEG Live Screen Wall client for Android.
 * - Connects via LAN IP or Public IPv6 with automatic dual-path fallback to
 *   /api/v1/screen-wall/stream?fps={5|15|30|60}&quality={low|standard|high|ultra}
 * - 3-slot ring inBitmap reuse eliminates per-frame Bitmap heap churn & GC stutters even at 1080P 60fps
 * - Uses ARGB_8888 for HD/Ultra text clarity and RGB_565 for Smooth/Standard low-memory speed
 * - Tracks live FPS, resolution (360P/540P/720P/1080P), and throughput (KB/s) per host
 * - Preserves latest decoded Bitmap across quality/FPS switches so cards upgrade smoothly with zero black flash
 */
public final class ScreenWallStreamClient {
    public static final String QUALITY_LOW = "low";
    public static final String QUALITY_STANDARD = "standard";
    public static final String QUALITY_HIGH = "high";
    public static final String QUALITY_ULTRA = "ultra";

    public static final class FrameMeta {
        public final int liveFps;
        public final int kbps;
        public final int width;
        public final int height;

        public FrameMeta(int liveFps, int kbps, int width, int height) {
            this.liveFps = liveFps;
            this.kbps = kbps;
            this.width = width;
            this.height = height;
        }
    }

    public interface FrameListener {
        void onFrame(String stableKey, Bitmap frame, int liveFps, int kbps, int width, int height);
        void onStateChanged(String stableKey, boolean live);
    }

    public static String normalizeQuality(String raw) {
        if (raw == null) return QUALITY_STANDARD;
        String q = raw.trim().toLowerCase();
        if ("low".equals(q) || "360p".equals(q)) return QUALITY_LOW;
        if ("high".equals(q) || "720p".equals(q)) return QUALITY_HIGH;
        if ("ultra".equals(q) || "1080p".equals(q)) return QUALITY_ULTRA;
        return QUALITY_STANDARD;
    }

    public static int normalizeFps(int fps) {
        if (fps == 5 || fps == 15 || fps == 30 || fps == 60) return fps;
        return Math.max(1, Math.min(60, fps));
    }

    public static String formatResolutionTag(int w, int h) {
        int maxDim = Math.max(w, h);
        if (maxDim >= 1700) return "1080P";
        if (maxDim >= 1150) return "720P";
        if (maxDim >= 840) return "540P";
        return "360P";
    }

    public static String formatThroughput(int kbps) {
        if (kbps >= 1024) {
            return String.format(java.util.Locale.US, "%.1f MB/s", kbps / 1024.0);
        }
        if (kbps > 0) {
            return kbps + " KB/s";
        }
        return "";
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final FrameListener listener;
    private final ConcurrentHashMap<String, StreamSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Bitmap> latestFrames = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FrameMeta> latestMetaMap = new ConcurrentHashMap<>();
    private final AtomicBoolean active = new AtomicBoolean(false);
    private volatile String clientIdParam = "";
    private volatile String clientNameParam = "";

    public ScreenWallStreamClient(FrameListener listener) {
        this.listener = listener;
    }

    public void setClientIdentity(String clientId, String clientName) {
        this.clientIdParam = clientId != null ? clientId.trim() : "";
        this.clientNameParam = clientName != null ? clientName.trim() : "";
    }

    public Bitmap getCachedFrame(String stableKey) {
        return stableKey != null ? latestFrames.get(stableKey) : null;
    }

    public FrameMeta getLatestMeta(String stableKey) {
        return stableKey != null ? latestMetaMap.get(stableKey) : null;
    }

    public int getLiveFps(String stableKey) {
        FrameMeta m = getLatestMeta(stableKey);
        return m != null ? m.liveFps : 0;
    }

    public boolean isLive(String stableKey) {
        if (stableKey == null) return false;
        StreamSession s = sessions.get(stableKey);
        return s != null && s.isLive;
    }

    public synchronized void syncTargets(
            List<HostEndpoint> onlineHosts,
            Map<String, String> authMap,
            boolean enabled,
            String qualityKey,
            int targetFps) {
        if (!enabled || onlineHosts == null || onlineHosts.isEmpty()) {
            stopAll();
            return;
        }
        final String normQuality = normalizeQuality(qualityKey);
        final int normFps = normalizeFps(targetFps);
        active.set(true);

        Set<String> keepKeys = new HashSet<>();
        for (HostEndpoint ep : onlineHosts) {
            if (ep == null) continue;
            String key = ep.stableKey();
            List<String> urls = buildCandidateStreamUrls(
                    ep, authMap != null ? authMap.get(ep.deviceId) : null, normQuality, normFps,
                    clientIdParam, clientNameParam);
            if (urls.isEmpty()) continue;
            keepKeys.add(key);

            String signature = normQuality + "|" + normFps + "|" + urls.toString();
            StreamSession existing = sessions.get(key);
            if (existing != null && signature.equals(existing.configSignature) && !existing.stopped.get()) {
                continue;
            }
            if (existing != null) {
                existing.stop();
                sessions.remove(key);
            }
            StreamSession next = new StreamSession(key, urls, signature, normQuality, normFps);
            sessions.put(key, next);
            next.start();
        }

        // Stop sessions for hosts no longer online
        for (String key : new HashSet<>(sessions.keySet())) {
            if (!keepKeys.contains(key)) {
                StreamSession s = sessions.remove(key);
                if (s != null) s.stop();
                latestMetaMap.remove(key);
            }
        }
    }

    public synchronized void clearCache() {
        latestFrames.clear();
        latestMetaMap.clear();
    }

    public synchronized void stopAll() {
        active.set(false);
        for (StreamSession s : sessions.values()) {
            s.stop();
        }
        sessions.clear();
        latestMetaMap.clear();
    }

    private static List<String> buildCandidateStreamUrls(
            HostEndpoint ep, String savedAuth, String quality, int fps, String clientId, String clientName) {
        List<String> urls = new ArrayList<>(2);
        int port = ep.coordPort > 0 ? ep.coordPort : 47991;
        String lan = (ep.lanIp != null && !ep.lanIp.trim().isEmpty()) ? ep.lanIp.trim() : null;
        String v6 = null;
        if (ep.publicIpv6 != null && !ep.publicIpv6.trim().isEmpty()) {
            String rawV6 = ep.publicIpv6.trim();
            v6 = rawV6.startsWith("[") ? rawV6 : ("[" + rawV6 + "]");
        }

        String effectiveAuth = (ep.auth != null && !ep.auth.trim().isEmpty())
                ? ep.auth.trim()
                : (savedAuth != null ? savedAuth.trim() : "");
        StringBuilder suffix = new StringBuilder();
        suffix.append("/api/v1/screen-wall/stream?fps=").append(fps).append("&quality=").append(quality);
        if (!effectiveAuth.isEmpty()) {
            try {
                suffix.append("&auth=").append(URLEncoder.encode(effectiveAuth, "UTF-8"));
            } catch (Throwable ignored) {}
        }
        if (clientId != null && !clientId.isEmpty()) {
            try {
                suffix.append("&clientId=").append(URLEncoder.encode(clientId, "UTF-8"));
            } catch (Throwable ignored) {}
        }
        if (clientName != null && !clientName.isEmpty()) {
            try {
                suffix.append("&clientName=").append(URLEncoder.encode(clientName, "UTF-8"));
                suffix.append("&clientOs=").append(ClientIdentity.OS_NAME);
                suffix.append("&clientVer=").append(ClientIdentity.APP_VERSION);
            } catch (Throwable ignored) {}
        }

        // Order LAN first when on LAN, IPv6 first when on WAN/P2P, keeping the other as automatic fallback
        if (ep.isP2p) {
            if (v6 != null) urls.add("http://" + v6 + ":" + port + suffix);
            if (lan != null) urls.add("http://" + lan + ":" + port + suffix);
        } else {
            if (lan != null) urls.add("http://" + lan + ":" + port + suffix);
            if (v6 != null) urls.add("http://" + v6 + ":" + port + suffix);
        }
        return urls;
    }

    private final class StreamSession {
        final String stableKey;
        final List<String> candidateUrls;
        final String configSignature;
        final String qualityKey;
        final int targetFps;
        final AtomicBoolean stopped = new AtomicBoolean(false);
        final AtomicBoolean uiDeliveryPending = new AtomicBoolean(false);
        volatile boolean isLive = false;
        volatile HttpURLConnection activeConn;
        Thread worker;

        StreamSession(String stableKey, List<String> candidateUrls, String configSignature, String qualityKey, int targetFps) {
            this.stableKey = stableKey;
            this.candidateUrls = candidateUrls;
            this.configSignature = configSignature;
            this.qualityKey = qualityKey;
            this.targetFps = targetFps;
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
            int backoffMs = 1200;
            int urlIdx = 0;
            while (!stopped.get() && active.get()) {
                String url = candidateUrls.get(urlIdx % candidateUrls.size());
                boolean hadFrames = false;
                try {
                    hadFrames = streamOnce(url);
                    if (hadFrames) backoffMs = 1200;
                } catch (Throwable ignored) {
                } finally {
                    if (isLive) {
                        isLive = false;
                        latestMetaMap.remove(stableKey);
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

                // Rotate immediately to fallback candidate URL (e.g. LAN -> IPv6) before sleeping
                if (!hadFrames && candidateUrls.size() > 1) {
                    urlIdx++;
                    if (urlIdx % candidateUrls.size() != 0) {
                        continue;
                    }
                }
                try { Thread.sleep(backoffMs); } catch (InterruptedException e) { break; }
                backoffMs = Math.min(backoffMs * 2, 5000);
            }
        }

        boolean streamOnce(String streamUrl) throws Exception {
            HttpURLConnection conn = (HttpURLConnection) new URL(streamUrl).openConnection();
            conn.setConnectTimeout(2600);
            conn.setReadTimeout(4500);
            conn.setRequestMethod("GET");
            conn.setDoInput(true);
            activeConn = conn;

            int code = conn.getResponseCode();
            if (code == 401 || code == 403) {
                stopped.set(true);
                return false;
            }
            if (code != 200) return false;

            InputStream raw = conn.getInputStream();
            BufferedInputStream in = new BufferedInputStream(raw, 65536);

            // HD/Ultra use ARGB_8888 for crisp desktop text; Low/Standard use RGB_565 for half RAM & blazing speed
            Bitmap.Config preferredCfg = (QUALITY_HIGH.equals(qualityKey) || QUALITY_ULTRA.equals(qualityKey))
                    ? Bitmap.Config.ARGB_8888
                    : Bitmap.Config.RGB_565;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = preferredCfg;
            opts.inDither = false;
            opts.inMutable = true;
            opts.inSampleSize = 1;

            // 3-slot ping-pong Bitmap ring for zero-GC steady-state decoding (safe against RenderThread overlap)
            Bitmap[] ring = new Bitmap[3];
            int ringIdx = 0;

            byte[] frameBuf = new byte[192 * 1024];
            long statWindowStart = System.currentTimeMillis();
            int fpsCount = 0;
            long bytesWindow = 0;
            int reportedFps = targetFps;
            int reportedKbps = 0;
            boolean gotAnyFrame = false;

            while (!stopped.get() && active.get()) {
                int contentLength = readPartContentLength(in);
                if (contentLength <= 0 || contentLength > 4 * 1024 * 1024) {
                    if (contentLength < 0) break;
                    continue;
                }
                if (frameBuf.length < contentLength) {
                    frameBuf = new byte[Math.max(contentLength, frameBuf.length * 2)];
                }
                if (!readExact(in, frameBuf, contentLength)) break;

                Bitmap reuseCandidate = ring[ringIdx];
                Bitmap bmp = null;
                if (reuseCandidate != null && !reuseCandidate.isRecycled()) {
                    opts.inBitmap = reuseCandidate;
                    try {
                        bmp = BitmapFactory.decodeByteArray(frameBuf, 0, contentLength, opts);
                    } catch (IllegalArgumentException mismatch) {
                        // Resolution changed on host (e.g. virtual display switch) — reallocate cleanly
                        opts.inBitmap = null;
                        ring[0] = ring[1] = ring[2] = null;
                        bmp = BitmapFactory.decodeByteArray(frameBuf, 0, contentLength, opts);
                    }
                } else {
                    opts.inBitmap = null;
                    bmp = BitmapFactory.decodeByteArray(frameBuf, 0, contentLength, opts);
                }
                if (bmp == null) continue;

                ring[ringIdx] = bmp;
                ringIdx = (ringIdx + 1) % ring.length;

                // Guard against transient pure-black DWM mode-switch frames right after remote disconnect
                if (!isLive && isMostlyBlack(bmp)) continue;

                gotAnyFrame = true;
                final int bw = bmp.getWidth();
                final int bh = bmp.getHeight();
                latestFrames.put(stableKey, bmp);

                fpsCount++;
                bytesWindow += contentLength;
                long now = System.currentTimeMillis();
                long elapsed = now - statWindowStart;
                if (elapsed >= 1000L) {
                    reportedFps = Math.max(1, Math.min(60, Math.round(fpsCount * 1000f / elapsed)));
                    reportedKbps = (int) Math.round((bytesWindow * 1000.0 / elapsed) / 1024.0);
                    fpsCount = 0;
                    bytesWindow = 0;
                    statWindowStart = now;
                }
                latestMetaMap.put(stableKey, new FrameMeta(reportedFps, reportedKbps, bw, bh));

                if (!isLive) {
                    isLive = true;
                    mainHandler.post(() -> {
                        if (listener != null) listener.onStateChanged(stableKey, true);
                    });
                }

                if (uiDeliveryPending.compareAndSet(false, true)) {
                    final int fpsToSend = reportedFps;
                    final int kbpsToSend = reportedKbps;
                    mainHandler.post(() -> {
                        uiDeliveryPending.set(false);
                        if (stopped.get() || !active.get()) return;
                        Bitmap latest = latestFrames.get(stableKey);
                        if (latest != null && listener != null) {
                            listener.onFrame(stableKey, latest, fpsToSend, kbpsToSend, latest.getWidth(), latest.getHeight());
                        }
                    });
                }
            }
            return gotAnyFrame;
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
