package com.moonshinelink.app.net;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.moonshinelink.app.model.HostEndpoint;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Triple-Transport Multi-Quality & Multi-FPS (5~60fps) Live Screen Wall client for Android:
 * - Tier 1: HTTP/1.1 MJPEG stream (/api/v1/screen-wall/stream) over LAN IPv4 / Public IPv6
 * - Tier 2: HTTP/1.1 single-frame polling (/api/v1/screen-wall/frame) if MJPEG yields 0 frames
 * - Tier 3: UltraLink v7.2 P2P UDP (WanDirectClient hole-punch -> mandatory ECDH P-256 + HKDF-SHA256
 *           M7SE AEAD -> encrypted M7RC RPC /api/v1/screen-wall/frame?wan=1 + M7KA keepalive)
 *           so Screen Wall works seamlessly across 5G / remote Wi-Fi / symmetric NAT / blocked TCP 47991!
 */
public final class ScreenWallStreamClient {
    public static final String QUALITY_LOW = "low";
    public static final String QUALITY_STANDARD = "standard";
    public static final String QUALITY_HIGH = "high";
    public static final String QUALITY_ULTRA = "ultra";

    private static final SecureRandom RNG = new SecureRandom();

    public static final class FrameMeta {
        public final int liveFps;
        public final int kbps;
        public final int width;
        public final int height;
        public final String routeHint;

        public FrameMeta(int liveFps, int kbps, int width, int height) {
            this(liveFps, kbps, width, height, "");
        }

        public FrameMeta(int liveFps, int kbps, int width, int height, String routeHint) {
            this.liveFps = liveFps;
            this.kbps = kbps;
            this.width = width;
            this.height = height;
            this.routeHint = routeHint != null ? routeHint : "";
        }
    }

    public interface FrameListener {
        void onFrame(String stableKey, Bitmap frame, int liveFps, int kbps, int width, int height);
        void onStateChanged(String stableKey, boolean live);
    }

    public static String normalizeQuality(String raw) {
        if (raw == null) return QUALITY_STANDARD;
        String q = raw.trim().toLowerCase(Locale.US);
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
            return String.format(Locale.US, "%.1f MB/s", kbps / 1024.0);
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
    private final ConcurrentHashMap<String, String> activeRouteHints = new ConcurrentHashMap<>();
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

    public String getActiveRouteHint(String stableKey) {
        if (stableKey == null) return "";
        String r = activeRouteHints.get(stableKey);
        return r != null ? r : "";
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
            String cleanId = ep.deviceId != null ? ep.deviceId.replaceAll("[^0-9]", "") : "";
            String savedAuth = authMap != null ? authMap.get(ep.deviceId) : null;
            if ((savedAuth == null || savedAuth.trim().isEmpty()) && authMap != null && !cleanId.isEmpty()) {
                savedAuth = authMap.get(cleanId);
            }
            String effectiveAuth = (ep.auth != null && !ep.auth.trim().isEmpty())
                    ? ep.auth.trim()
                    : (savedAuth != null ? savedAuth.trim() : "");

            List<HttpTarget> httpTargets = buildHttpTargets(ep, effectiveAuth, normQuality, normFps, clientIdParam, clientNameParam);
            if (httpTargets.isEmpty() && cleanId.length() != 9) continue;
            keepKeys.add(key);

            String endpointSig = cleanId + "|" + effectiveAuth + "|" + ep.isP2p + "|"
                    + (ep.lanIp != null ? ep.lanIp : "") + "|" + (ep.publicIpv6 != null ? ep.publicIpv6 : "")
                    + "|" + (ep.customRelays != null ? ep.customRelays : "");
            String fullSig = normQuality + "|" + normFps + "|" + endpointSig;

            StreamSession existing = sessions.get(key);
            if (existing != null && !existing.stopped.get()) {
                if (fullSig.equals(existing.configSignature)) {
                    continue;
                }
                // On active WAN P2P UDP session, update quality & FPS in-place without re-punching NAT!
                if (existing.usingP2pUdp && endpointSig.equals(existing.endpointSignature)) {
                    existing.updateLiveParams(normQuality, normFps, fullSig);
                    continue;
                }
            }
            if (existing != null) {
                existing.stop();
                sessions.remove(key);
            }
            HostEndpoint epCopy = cloneEndpointWithAuth(ep, effectiveAuth);
            StreamSession next = new StreamSession(
                    key, epCopy, effectiveAuth, httpTargets, fullSig, endpointSig, normQuality, normFps);
            sessions.put(key, next);
            next.start();
        }

        // Stop sessions for hosts no longer online
        for (String key : new HashSet<>(sessions.keySet())) {
            if (!keepKeys.contains(key)) {
                StreamSession s = sessions.remove(key);
                if (s != null) s.stop();
                latestMetaMap.remove(key);
                activeRouteHints.remove(key);
            }
        }
    }

    public synchronized void clearCache() {
        latestFrames.clear();
        latestMetaMap.clear();
        activeRouteHints.clear();
    }

    public synchronized void stopAll() {
        active.set(false);
        for (StreamSession s : sessions.values()) {
            s.stop();
        }
        sessions.clear();
        latestMetaMap.clear();
        activeRouteHints.clear();
    }

    private static HostEndpoint cloneEndpointWithAuth(HostEndpoint src, String effectiveAuth) {
        HostEndpoint c = new HostEndpoint();
        c.hostName = src.hostName;
        c.deviceId = src.deviceId;
        c.lanIp = src.lanIp;
        c.tunnelHost = src.tunnelHost;
        c.publicIpv6 = src.publicIpv6;
        c.stunIpv4 = src.stunIpv4;
        c.macAddress = src.macAddress;
        c.httpPort = src.httpPort;
        c.httpsPort = src.httpsPort;
        c.coordPort = src.coordPort;
        c.rtspPort = src.rtspPort;
        c.nativePort = src.nativePort;
        c.udpPort = src.udpPort;
        c.auth = effectiveAuth != null ? effectiveAuth : "";
        c.customRelays = src.customRelays;
        c.relayToken = src.relayToken;
        c.isP2p = src.isP2p;
        c.p2pEnabled = src.p2pEnabled;
        c.pinned = src.pinned;
        c.lastConnectedMs = src.lastConnectedMs;
        return c;
    }

    private static final class HttpTarget {
        final String streamUrl;
        final String frameUrl;
        final String routeTag;
        final boolean isIPv6;

        HttpTarget(String streamUrl, String frameUrl, String routeTag, boolean isIPv6) {
            this.streamUrl = streamUrl;
            this.frameUrl = frameUrl;
            this.routeTag = routeTag;
            this.isIPv6 = isIPv6;
        }
    }

    private static List<HttpTarget> buildHttpTargets(
            HostEndpoint ep, String effectiveAuth, String quality, int fps, String clientId, String clientName) {
        List<HttpTarget> targets = new ArrayList<>(2);
        int port = ep.coordPort > 0 ? ep.coordPort : 47991;
        String lan = (ep.lanIp != null && !ep.lanIp.trim().isEmpty()) ? ep.lanIp.trim() : null;
        String v6 = null;
        if (ep.publicIpv6 != null && !ep.publicIpv6.trim().isEmpty()) {
            String rawV6 = ep.publicIpv6.trim();
            int pct = rawV6.indexOf('%');
            if (pct > 0) rawV6 = rawV6.substring(0, pct);
            if (!rawV6.toLowerCase(Locale.US).startsWith("fe80:")) {
                v6 = rawV6.startsWith("[") ? rawV6 : ("[" + rawV6 + "]");
            }
        }

        StringBuilder commonQuery = new StringBuilder();
        commonQuery.append("quality=").append(quality);
        if (effectiveAuth != null && !effectiveAuth.isEmpty()) {
            try { commonQuery.append("&auth=").append(URLEncoder.encode(effectiveAuth, "UTF-8")); } catch (Throwable ignored) {}
        }
        if (clientId != null && !clientId.isEmpty()) {
            try { commonQuery.append("&clientId=").append(URLEncoder.encode(clientId, "UTF-8")); } catch (Throwable ignored) {}
        }
        if (clientName != null && !clientName.isEmpty()) {
            try {
                commonQuery.append("&clientName=").append(URLEncoder.encode(clientName, "UTF-8"));
                commonQuery.append("&clientOs=").append(ClientIdentity.OS_NAME);
                commonQuery.append("&clientVer=").append(ClientIdentity.APP_VERSION);
            } catch (Throwable ignored) {}
        }
        String streamSuffix = "/api/v1/screen-wall/stream?fps=" + fps + "&" + commonQuery;
        String frameSuffix = "/api/v1/screen-wall/frame?" + commonQuery;

        if (ep.isP2p) {
            if (v6 != null) targets.add(new HttpTarget("http://" + v6 + ":" + port + streamSuffix, "http://" + v6 + ":" + port + frameSuffix, "IPv6", true));
            if (lan != null) targets.add(new HttpTarget("http://" + lan + ":" + port + streamSuffix, "http://" + lan + ":" + port + frameSuffix, "LAN", false));
        } else {
            if (lan != null) targets.add(new HttpTarget("http://" + lan + ":" + port + streamSuffix, "http://" + lan + ":" + port + frameSuffix, "LAN", false));
            if (v6 != null) targets.add(new HttpTarget("http://" + v6 + ":" + port + streamSuffix, "http://" + v6 + ":" + port + frameSuffix, "IPv6", true));
        }
        return targets;
    }

    private static final class RpcResult {
        final int status;
        final byte[] body;
        RpcResult(int status, byte[] body) {
            this.status = status;
            this.body = body;
        }
    }

    private final class StreamSession {
        final String stableKey;
        final HostEndpoint endpoint;
        final String auth;
        final List<HttpTarget> httpTargets;
        volatile String configSignature;
        final String endpointSignature;
        volatile String qualityKey;
        volatile int targetFps;
        final AtomicBoolean stopped = new AtomicBoolean(false);
        final AtomicBoolean uiDeliveryPending = new AtomicBoolean(false);
        volatile boolean isLive = false;
        volatile boolean usingP2pUdp = false;
        volatile HttpURLConnection activeConn;
        volatile WanDirectClient.UltraLinkSession activeUdpSession;
        Thread worker;

        StreamSession(
                String stableKey,
                HostEndpoint endpoint,
                String auth,
                List<HttpTarget> httpTargets,
                String configSignature,
                String endpointSignature,
                String qualityKey,
                int targetFps) {
            this.stableKey = stableKey;
            this.endpoint = endpoint;
            this.auth = auth != null ? auth : "";
            this.httpTargets = httpTargets;
            this.configSignature = configSignature;
            this.endpointSignature = endpointSignature;
            this.qualityKey = qualityKey;
            this.targetFps = targetFps;
        }

        void updateLiveParams(String nextQuality, int nextFps, String nextSig) {
            this.qualityKey = nextQuality;
            this.targetFps = nextFps;
            this.configSignature = nextSig;
        }

        void start() {
            worker = new Thread(this::runLoop, "NovaLink-Wall-" + stableKey);
            worker.setDaemon(true);
            worker.start();
        }

        void stop() {
            if (!stopped.compareAndSet(false, true)) return;
            isLive = false;
            usingP2pUdp = false;
            HttpURLConnection c = activeConn;
            activeConn = null;
            WanDirectClient.UltraLinkSession u = activeUdpSession;
            activeUdpSession = null;
            if (c != null || u != null) {
                new Thread(() -> {
                    if (c != null) { try { c.disconnect(); } catch (Throwable ignored) {} }
                    if (u != null) { try { u.close(); } catch (Throwable ignored) {} }
                }, "NovaLink-WallClose").start();
            }
            if (worker != null) worker.interrupt();
        }

        void runLoop() {
            int backoffMs = 1000;
            int wanBackoffMs = 3000;
            String cleanId = endpoint.deviceId != null ? endpoint.deviceId.replaceAll("[^0-9]", "") : "";

            while (!stopped.get() && active.get()) {
                boolean hadFrames = false;
                boolean authOrForbidden = false;

                // Tier 1 & Tier 2: Direct HTTP MJPEG -> Single-Frame over LAN / Public IPv6
                for (HttpTarget target : httpTargets) {
                    if (stopped.get() || !active.get()) return;
                    usingP2pUdp = false;
                    int connectTimeout = endpoint.isP2p ? (target.isIPv6 ? 1400 : 650) : 2200;

                    try {
                        int outcome = streamHttpMjpeg(target, connectTimeout);
                        if (outcome == 1) {
                            hadFrames = true;
                            backoffMs = 1000;
                            break;
                        }
                        if (outcome == -401 || outcome == -403) {
                            authOrForbidden = true;
                            break;
                        }
                        if (outcome == 0) {
                            // Server responded 200/503 without streaming frames -> try Tier 2 HTTP single-frame
                            int pollOutcome = pollHttpSingleFrame(target, connectTimeout);
                            if (pollOutcome == 1) {
                                hadFrames = true;
                                backoffMs = 1000;
                                break;
                            }
                            if (pollOutcome == -401 || pollOutcome == -403) {
                                authOrForbidden = true;
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        clearLiveState();
                        closeActiveHttp();
                    }
                }

                if (authOrForbidden || stopped.get() || !active.get()) {
                    if (authOrForbidden) stopped.set(true);
                    break;
                }

                // Tier 3: UltraLink v7.2 Encrypted P2P UDP Fallback (works across 5G / NAT / blocked TCP 47991!)
                if (!hadFrames && cleanId.length() == 9) {
                    usingP2pUdp = true;
                    try {
                        int udpOutcome = runWanP2pFrameLoop();
                        if (udpOutcome == 1) {
                            hadFrames = true;
                            wanBackoffMs = 3000;
                        } else if (udpOutcome == -401 || udpOutcome == -403) {
                            stopped.set(true);
                            break;
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        usingP2pUdp = false;
                        clearLiveState();
                        closeActiveUdp();
                    }
                    if (stopped.get() || !active.get()) break;
                    if (!hadFrames) {
                        try { Thread.sleep(wanBackoffMs); } catch (InterruptedException e) { break; }
                        wanBackoffMs = Math.min(12000, (int) (wanBackoffMs * 1.6));
                        continue;
                    }
                }

                if (stopped.get() || !active.get()) break;
                if (!hadFrames) {
                    try { Thread.sleep(backoffMs); } catch (InterruptedException e) { break; }
                    backoffMs = Math.min(5000, backoffMs * 2);
                } else {
                    try { Thread.sleep(350); } catch (InterruptedException e) { break; }
                }
            }
        }

        private void clearLiveState() {
            if (isLive) {
                isLive = false;
                latestMetaMap.remove(stableKey);
                activeRouteHints.remove(stableKey);
                mainHandler.post(() -> {
                    if (listener != null) listener.onStateChanged(stableKey, false);
                });
            }
        }

        private void closeActiveHttp() {
            HttpURLConnection c = activeConn;
            activeConn = null;
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }

        private void closeActiveUdp() {
            WanDirectClient.UltraLinkSession u = activeUdpSession;
            activeUdpSession = null;
            if (u != null) {
                try { u.close(); } catch (Throwable ignored) {}
            }
        }

        private Bitmap decodeWithRing(
                byte[] buf, int len, Bitmap[] ring, int ringIdx, BitmapFactory.Options opts, String curQuality) {
            Bitmap.Config preferredCfg = (QUALITY_HIGH.equals(curQuality) || QUALITY_ULTRA.equals(curQuality))
                    ? Bitmap.Config.ARGB_8888
                    : Bitmap.Config.RGB_565;
            opts.inPreferredConfig = preferredCfg;
            Bitmap reuseCandidate = ring[ringIdx];
            if (reuseCandidate != null && !reuseCandidate.isRecycled()) {
                opts.inBitmap = reuseCandidate;
                try {
                    return BitmapFactory.decodeByteArray(buf, 0, len, opts);
                } catch (IllegalArgumentException mismatch) {
                    opts.inBitmap = null;
                    ring[0] = ring[1] = ring[2] = null;
                    return BitmapFactory.decodeByteArray(buf, 0, len, opts);
                }
            }
            opts.inBitmap = null;
            return BitmapFactory.decodeByteArray(buf, 0, len, opts);
        }

        private void publishDecodedFrame(Bitmap bmp, int reportedFps, int reportedKbps, String routeTag) {
            final int bw = bmp.getWidth();
            final int bh = bmp.getHeight();
            latestFrames.put(stableKey, bmp);
            activeRouteHints.put(stableKey, routeTag);
            latestMetaMap.put(stableKey, new FrameMeta(reportedFps, reportedKbps, bw, bh, routeTag));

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

        /**
         * Returns: 1 = streamed frames, 0 = connected but no frames, -1 = connect failed, -401/-403 = auth/forbidden.
         */
        private int streamHttpMjpeg(HttpTarget target, int connectTimeoutMs) throws Exception {
            HttpURLConnection conn = (HttpURLConnection) new URL(target.streamUrl).openConnection();
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(3800);
            conn.setRequestMethod("GET");
            conn.setDoInput(true);
            activeConn = conn;

            int code = conn.getResponseCode();
            if (code == 401) return -401;
            if (code == 403) return -403;
            if (code != 200) return 0;

            InputStream raw = conn.getInputStream();
            BufferedInputStream in = new BufferedInputStream(raw, 65536);

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inDither = false;
            opts.inMutable = true;
            opts.inSampleSize = 1;

            Bitmap[] ring = new Bitmap[3];
            int ringIdx = 0;
            byte[] frameBuf = new byte[192 * 1024];
            long statWindowStart = SystemClock.elapsedRealtime();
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

                Bitmap bmp = decodeWithRing(frameBuf, contentLength, ring, ringIdx, opts, qualityKey);
                if (bmp == null) continue;
                ring[ringIdx] = bmp;
                ringIdx = (ringIdx + 1) % ring.length;

                if (!isLive && isMostlyBlack(bmp)) continue;

                gotAnyFrame = true;
                fpsCount++;
                bytesWindow += contentLength;
                long now = SystemClock.elapsedRealtime();
                long elapsed = now - statWindowStart;
                if (elapsed >= 500L) {
                    reportedFps = Math.max(1, Math.min(60, Math.round(fpsCount * 1000f / elapsed)));
                    reportedKbps = (int) Math.round((bytesWindow * 1000.0 / elapsed) / 1024.0);
                    fpsCount = 0;
                    bytesWindow = 0;
                    statWindowStart = now;
                }
                publishDecodedFrame(bmp, reportedFps, reportedKbps, target.routeTag);
            }
            return gotAnyFrame ? 1 : 0;
        }

        private int pollHttpSingleFrame(HttpTarget target, int connectTimeoutMs) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inDither = false;
            opts.inMutable = true;
            opts.inSampleSize = 1;
            Bitmap[] ring = new Bitmap[3];
            int ringIdx = 0;
            boolean gotAnyFrame = false;
            int consecutiveFails = 0;
            long statWindowStart = SystemClock.elapsedRealtime();
            int fpsCount = 0;
            long bytesWindow = 0;
            int reportedFps = Math.min(targetFps, 30);
            int reportedKbps = 0;

            while (!stopped.get() && active.get()) {
                long loopStart = SystemClock.elapsedRealtime();
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(target.frameUrl).openConnection();
                    conn.setConnectTimeout(connectTimeoutMs);
                    conn.setReadTimeout(3000);
                    conn.setRequestMethod("GET");
                    activeConn = conn;
                    int code = conn.getResponseCode();
                    if (code == 401) return -401;
                    if (code == 403) return -403;
                    if (code == 200) {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
                        try (InputStream is = conn.getInputStream()) {
                            byte[] tmp = new byte[16384];
                            int n;
                            while ((n = is.read(tmp)) > 0) baos.write(tmp, 0, n);
                        }
                        byte[] jpeg = baos.toByteArray();
                        if (jpeg.length > 128) {
                            Bitmap bmp = decodeWithRing(jpeg, jpeg.length, ring, ringIdx, opts, qualityKey);
                            if (bmp != null && (isLive || !isMostlyBlack(bmp))) {
                                ring[ringIdx] = bmp;
                                ringIdx = (ringIdx + 1) % ring.length;
                                gotAnyFrame = true;
                                consecutiveFails = 0;
                                fpsCount++;
                                bytesWindow += jpeg.length;
                                long now = SystemClock.elapsedRealtime();
                                long elapsed = now - statWindowStart;
                                if (elapsed >= 500L) {
                                    reportedFps = Math.max(1, Math.min(60, Math.round(fpsCount * 1000f / elapsed)));
                                    reportedKbps = (int) Math.round((bytesWindow * 1000.0 / elapsed) / 1024.0);
                                    fpsCount = 0;
                                    bytesWindow = 0;
                                    statWindowStart = now;
                                }
                                publishDecodedFrame(bmp, reportedFps, reportedKbps, target.routeTag);
                            } else {
                                consecutiveFails++;
                            }
                        } else {
                            consecutiveFails++;
                        }
                    } else {
                        consecutiveFails++;
                    }
                } catch (Throwable ignored) {
                    consecutiveFails++;
                } finally {
                    if (conn != null) { try { conn.disconnect(); } catch (Throwable ignored) {} }
                    activeConn = null;
                }

                if (consecutiveFails >= 3 && !gotAnyFrame) return -1;
                if (consecutiveFails >= 5) return gotAnyFrame ? 1 : -1;

                int minIntervalMs = Math.max(16, 1000 / Math.max(1, Math.min(60, targetFps)));
                long waitMs = Math.max(8L, minIntervalMs - (SystemClock.elapsedRealtime() - loopStart));
                try { Thread.sleep(waitMs); } catch (InterruptedException e) { break; }
            }
            return gotAnyFrame ? 1 : 0;
        }

        /**
         * Tier 3: Zero-video-wakeup UltraLink v7.2 P2P UDP Screen Wall loop!
         * Performs NAT hole-punch -> mandatory ECDH P-256 + HKDF-SHA256 M7SE AEAD ->
         * encrypted M7RC RPC /api/v1/screen-wall/frame?quality=...&wan=1 + periodic M7KA keepalive.
         */
        private int runWanP2pFrameLoop() {
            final WanDirectClient.UltraLinkSession sess;
            try {
                sess = WanDirectClient.connectToHost(endpoint, endpoint.customRelays, null, stopped);
            } catch (Throwable t) {
                return -1;
            }
            if (stopped.get() || !active.get()) {
                sess.close();
                return -1;
            }
            activeUdpSession = sess;

            final int connId = Math.max(1, RNG.nextInt(Integer.MAX_VALUE));
            final AtomicReference<UltraLinkProtocol.SecureEnvelopeCipher> cipherRef = new AtomicReference<>(null);
            final AtomicBoolean encryptOut = new AtomicBoolean(false);
            final AtomicBoolean sessionAlive = new AtomicBoolean(true);

            final CountDownLatch kexLatch = new CountDownLatch(1);
            final AtomicReference<JSONObject> kexRespRef = new AtomicReference<>(null);
            final ConcurrentHashMap<Integer, CountDownLatch> rpcLatches = new ConcurrentHashMap<>();
            final ConcurrentHashMap<Integer, RpcResult> rpcResults = new ConcurrentHashMap<>();
            final AtomicInteger nextRpcId = new AtomicInteger(1);

            final UltraLinkProtocol.ReliableUdpChannel.RawSender protectedSender = raw -> {
                if (!sessionAlive.get() || stopped.get()) return;
                UltraLinkProtocol.SecureEnvelopeCipher c = encryptOut.get() ? cipherRef.get() : null;
                if (c != null) {
                    byte[] wrapped = c.encrypt(raw);
                    if (wrapped != null) sess.send(wrapped);
                } else {
                    sess.send(raw);
                }
            };

            final UltraLinkProtocol.ReliableUdpChannel rel = new UltraLinkProtocol.ReliableUdpChannel(
                    connId,
                    protectedSender,
                    (msgType, payload) -> {
                        if (msgType == UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP) {
                            try {
                                String s = new String(payload, StandardCharsets.UTF_8);
                                kexRespRef.set(new JSONObject(s));
                            } catch (Throwable ignored) {}
                            kexLatch.countDown();
                            return;
                        }
                        if (msgType == UltraLinkProtocol.MSG_RPC_RESP && payload != null && payload.length >= 7) {
                            int reqId = UltraLinkProtocol.readInt32(payload, 0);
                            int status = UltraLinkProtocol.readUInt16(payload, 4);
                            byte[] body = Arrays.copyOfRange(payload, 7, payload.length);
                            rpcResults.put(reqId, new RpcResult(status, body));
                            CountDownLatch l = rpcLatches.get(reqId);
                            if (l != null) l.countDown();
                        }
                    });
            rel.updateRtt(sess.initialRttMs);

            Thread rxThread = new Thread(() -> {
                try { sess.socket.setSoTimeout(150); } catch (Throwable ignored) {}
                byte[] rxBuf = new byte[4096];
                DatagramPacket dp = new DatagramPacket(rxBuf, rxBuf.length);
                while (sessionAlive.get() && !stopped.get() && active.get()) {
                    try {
                        dp.setLength(rxBuf.length);
                        sess.socket.receive(dp);
                        int off = dp.getOffset();
                        int len = dp.getLength();
                        byte[] pkt = dp.getData();

                        if (sess.relayRoomHash != null) {
                            if (len < 24 || UltraLinkProtocol.readInt32(pkt, off) != UltraLinkProtocol.MAGIC_RELAY) continue;
                            boolean roomMatch = true;
                            for (int i = 0; i < 16; i++) {
                                if (pkt[off + 4 + i] != sess.relayRoomHash[i]) { roomMatch = false; break; }
                            }
                            if (!roomMatch) continue;
                            off += 20;
                            len -= 20;
                        } else if (len >= 24 && UltraLinkProtocol.readInt32(pkt, off) == UltraLinkProtocol.MAGIC_RELAY) {
                            off += 20;
                            len -= 20;
                        }
                        if (len < 8) continue;

                        int outerMagic = UltraLinkProtocol.readInt32(pkt, off);
                        if (outerMagic == UltraLinkProtocol.MAGIC_SECURE) {
                            UltraLinkProtocol.SecureEnvelopeCipher c = cipherRef.get();
                            if (c == null) continue;
                            byte[] plain = c.decrypt(pkt, off, len);
                            if (plain == null || plain.length < 8) continue;
                            pkt = plain;
                            off = 0;
                            len = plain.length;
                        } else if (encryptOut.get()) {
                            continue;
                        }

                        int magic = UltraLinkProtocol.readInt32(pkt, off);
                        int pktConn = UltraLinkProtocol.readInt32(pkt, off + 4);
                        if (pktConn != connId) continue;

                        if (magic == UltraLinkProtocol.MAGIC_REL_CTRL) {
                            rel.handleIncomingCtrl(pkt, off, len);
                        } else if (magic == UltraLinkProtocol.MAGIC_REL_ACK) {
                            rel.handleIncomingAck(pkt, off, len);
                        }
                    } catch (java.net.SocketTimeoutException ignored) {
                    } catch (Throwable t) {
                        if (!sessionAlive.get() || stopped.get()) break;
                    }
                }
            }, "NovaLink-WallUdpRx");
            rxThread.setDaemon(true);
            rxThread.start();

            Thread pumpThread = new Thread(() -> {
                long lastKaMs = SystemClock.elapsedRealtime();
                while (sessionAlive.get() && !stopped.get() && active.get()) {
                    rel.pumpRetransmits();
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastKaMs >= 3800L) {
                        lastKaMs = now;
                        byte[] ka = UltraLinkProtocol.buildKeepalivePacket(false, connId, System.currentTimeMillis());
                        protectedSender.send(ka);
                    }
                    try { Thread.sleep(20); } catch (InterruptedException e) { break; }
                }
            }, "NovaLink-WallUdpPump");
            pumpThread.setDaemon(true);
            pumpThread.start();

            try {
                // Mandatory UltraLink v7.2 ECDH P-256 + HKDF-SHA256 M7SE Key Exchange (KEX3)
                UltraLinkProtocol.SignalingCrypto.EphemeralP256Pair clientEc =
                        UltraLinkProtocol.SignalingCrypto.createEphemeralP256KeyPair();
                byte[] nonceBytes = new byte[16];
                RNG.nextBytes(nonceBytes);
                String clientNonceHex = UltraLinkProtocol.SignalingCrypto.bytesToHexLower(nonceBytes);
                long kexTs = System.currentTimeMillis();
                String effSecret = auth != null ? auth.trim() : "";
                String authProof = effSecret.isEmpty()
                        ? ""
                        : UltraLinkProtocol.SignalingCrypto.computeKex3AuthProofHex(
                                effSecret, connId, clientNonceHex, clientEc.pubHex130, kexTs);

                JSONObject kexReq = new JSONObject();
                kexReq.put("proto", 3);
                kexReq.put("clientId", clientIdParam);
                kexReq.put("clientNonce", clientNonceHex);
                kexReq.put("clientPub", clientEc.pubHex130);
                kexReq.put("authProof", authProof);
                kexReq.put("ts", kexTs);
                rel.sendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_REQ,
                        kexReq.toString().getBytes(StandardCharsets.UTF_8));

                if (!kexLatch.await(3200, TimeUnit.MILLISECONDS)) {
                    return -1;
                }
                JSONObject kexResp = kexRespRef.get();
                if (kexResp == null) return -1;
                if (!kexResp.optBoolean("ok", false)) return -401;
                if (kexResp.optInt("proto", 0) != 3) return -1;

                String hostNonceHex = kexResp.optString("hostNonce", "").trim().toLowerCase(Locale.US);
                String hostPubHex = kexResp.optString("hostPub", "").trim().toLowerCase(Locale.US);
                String hostProof = kexResp.optString("hostProof", "").trim().toLowerCase(Locale.US);
                if (hostNonceHex.isEmpty() || hostPubHex.length() != 130 || hostProof.isEmpty()) return -1;

                byte[] shared32 = UltraLinkProtocol.SignalingCrypto.deriveP256SharedSecret(
                        clientEc.keyPair.getPrivate(), hostPubHex);
                if (shared32 == null) return -1;

                String matchedSecret = effSecret.isEmpty() ? "lan-open" : effSecret;
                byte[] sessKey = UltraLinkProtocol.SignalingCrypto.derivePfsSessionKey(
                        shared32, matchedSecret, connId, clientNonceHex, hostNonceHex, clientEc.pubHex130, hostPubHex);
                String expHostProof = UltraLinkProtocol.SignalingCrypto.computeHost3ProofHex(
                        sessKey, clientNonceHex, hostNonceHex, clientEc.pubHex130, hostPubHex);
                if (!UltraLinkProtocol.SignalingCrypto.constantTimeEqualsAscii(hostProof, expHostProof)) {
                    return -401;
                }

                UltraLinkProtocol.SecureEnvelopeCipher cipher =
                        new UltraLinkProtocol.SecureEnvelopeCipher(sessKey, connId, false);
                cipherRef.set(cipher);
                encryptOut.set(true);

                String liveAuthToken = kexResp.optString("authToken", "").trim();
                if (liveAuthToken.isEmpty()) liveAuthToken = effSecret;

                // Continuous WAN P2P encrypted Screen Wall frame polling
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inDither = false;
                opts.inMutable = true;
                opts.inSampleSize = 1;
                Bitmap[] ring = new Bitmap[3];
                int ringIdx = 0;

                boolean gotAnyFrame = false;
                int consecutiveFails = 0;
                long statWindowStart = SystemClock.elapsedRealtime();
                int fpsCount = 0;
                long bytesWindow = 0;
                int reportedFps = Math.min(targetFps, 15);
                int reportedKbps = 0;
                String routeBadge = (sess.routeTag != null && sess.routeTag.contains("IPv6")) ? "IPv6 P2P" : "P2P";

                while (!stopped.get() && active.get()) {
                    long loopStart = SystemClock.elapsedRealtime();
                    String curQ = qualityKey;
                    StringBuilder pathSb = new StringBuilder();
                    pathSb.append("/api/v1/screen-wall/frame?quality=").append(curQ)
                          .append("&wan=1&fps=").append(Math.max(1, Math.min(60, targetFps)));
                    if (!clientIdParam.isEmpty()) {
                        try { pathSb.append("&clientId=").append(URLEncoder.encode(clientIdParam, "UTF-8")); } catch (Throwable ignored) {}
                    }
                    if (!clientNameParam.isEmpty()) {
                        try {
                            pathSb.append("&clientName=").append(URLEncoder.encode(clientNameParam, "UTF-8"));
                            pathSb.append("&clientOs=").append(ClientIdentity.OS_NAME);
                            pathSb.append("&clientVer=").append(ClientIdentity.APP_VERSION);
                        } catch (Throwable ignored) {}
                    }

                    RpcResult res = callUdpRpc(rel, rpcLatches, rpcResults, nextRpcId, pathSb.toString(), liveAuthToken, 4800);
                    if (res == null) {
                        consecutiveFails++;
                        if (consecutiveFails >= 3) {
                            return gotAnyFrame ? 1 : -1;
                        }
                        try { Thread.sleep(220); } catch (InterruptedException e) { break; }
                        continue;
                    }
                    if (res.status == 401) return -401;
                    if (res.status == 403) return -403;

                    if (res.status == 200 && res.body != null && res.body.length > 128) {
                        Bitmap bmp = decodeWithRing(res.body, res.body.length, ring, ringIdx, opts, curQ);
                        if (bmp != null && (isLive || !isMostlyBlack(bmp))) {
                            ring[ringIdx] = bmp;
                            ringIdx = (ringIdx + 1) % ring.length;
                            gotAnyFrame = true;
                            consecutiveFails = 0;

                            fpsCount++;
                            bytesWindow += res.body.length;
                            long now = SystemClock.elapsedRealtime();
                            long elapsed = now - statWindowStart;
                            if (elapsed >= 600L) {
                                reportedFps = Math.max(1, Math.min(60, Math.round(fpsCount * 1000f / elapsed)));
                                reportedKbps = (int) Math.round((bytesWindow * 1000.0 / elapsed) / 1024.0);
                                fpsCount = 0;
                                bytesWindow = 0;
                                statWindowStart = now;
                            }
                            publishDecodedFrame(bmp, reportedFps, reportedKbps, routeBadge);
                        } else {
                            consecutiveFails++;
                        }
                    } else {
                        consecutiveFails++;
                        if (consecutiveFails >= 4 && !gotAnyFrame) return 0;
                    }

                    int cappedFps = Math.max(1, Math.min(60, targetFps));
                    int minIntervalMs = 1000 / cappedFps;
                    long waitMs = Math.max(0L, minIntervalMs - (SystemClock.elapsedRealtime() - loopStart));
                    if (waitMs > 0) { try { Thread.sleep(waitMs); } catch (InterruptedException e) { break; } }
                }
                return gotAnyFrame ? 1 : 0;
            } catch (Throwable t) {
                return -1;
            } finally {
                sessionAlive.set(false);
                try { rel.sendMessage(UltraLinkProtocol.MSG_CLOSE, new byte[0]); } catch (Throwable ignored) {}
                for (CountDownLatch l : rpcLatches.values()) l.countDown();
                rpcLatches.clear();
                rpcResults.clear();
                closeActiveUdp();
            }
        }

        private RpcResult callUdpRpc(
                UltraLinkProtocol.ReliableUdpChannel rel,
                ConcurrentHashMap<Integer, CountDownLatch> rpcLatches,
                ConcurrentHashMap<Integer, RpcResult> rpcResults,
                AtomicInteger nextRpcId,
                String path,
                String authToken,
                int timeoutMs) {
            try {
                int reqId = nextRpcId.getAndIncrement();
                JSONObject req = new JSONObject();
                req.put("path", path);
                req.put("auth", authToken != null ? authToken : "");
                req.put("body", "");
                byte[] jsonBytes = req.toString().getBytes(StandardCharsets.UTF_8);
                byte[] wire = new byte[4 + jsonBytes.length];
                UltraLinkProtocol.writeInt32(wire, 0, reqId);
                System.arraycopy(jsonBytes, 0, wire, 4, jsonBytes.length);

                CountDownLatch latch = new CountDownLatch(1);
                rpcLatches.put(reqId, latch);
                try {
                    rel.sendMessage(UltraLinkProtocol.MSG_RPC_REQ, wire);
                    if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null;
                    return rpcResults.remove(reqId);
                } finally {
                    rpcLatches.remove(reqId);
                    rpcResults.remove(reqId);
                }
            } catch (Throwable ignored) {
                return null;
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
