package com.moonshinelink.app.net;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.view.Surface;

import com.limelight.LimeLog;
import com.moonshinelink.app.media.TrueColorGlRenderer;

import org.json.JSONObject;

import java.io.IOException;
import java.net.DatagramPacket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * MoonShine UltraLink v7 Direct UDP Streaming Client for Android:
 *   - Direct peer-to-peer UDP video (M7VD) with 0-RTT XOR-FEC (M7FC) & 1-RTT Selective NACK (M7NK)
 *   - Zero-queue latest-frame hardware MediaCodec rendering for ultra-low-latency 2K 120Hz!
 *   - Independent UDP 48kHz stereo IMA-ADPCM audio (M7AU)
 *   - Split input: zero-HOL unreliable UDP mouse/touch-move (M7IN) + reliable ordered clicks/keys/RPC (M7RC)
 */
public final class NativeStreamClient {
    public static final int DEFAULT_TCP_PORT = 47995;
    public static final int DEFAULT_UDP_PORT = UltraLinkProtocol.DEFAULT_UDP_PORT;

    private static final byte IN_ABS_MOUSE = 1;
    private static final byte IN_REL_MOUSE = 2;
    private static final byte IN_MOUSE_BTN = 3;
    private static final byte IN_MOUSE_SCROLL = 4;
    private static final byte IN_KEY = 5;
    private static final byte IN_UNICODE = 6;
    private static final byte IN_RELEASE_ALL = 7;
    private static final byte IN_TOUCH = 8;
    private static final byte IN_TRACKPAD_GESTURE = 9;
    private static final byte IN_TRACKPAD_MOVE = 10;

    public interface Listener {
        void onStatus(String msg);
        void onConnected(int width, int height, int fps, String codec, String encoder);
        default void onMonitorDimensions(int monitorWidth, int monitorHeight) {}
        default void onAuthTokenReceived(String authToken) {}
        void onFrameDecoded();
        void onRttMeasured(long rttMs);
        default void onHostCursorVisibility(boolean visible) {}
        default void onReconfigApplied(int width, int height, int fps, String codec, boolean hdr, boolean chroma444) {}
        void onDisconnected(int errorCode, String reason);
    }

    public static final class RpcResult {
        public final int status;
        public final byte[] body;
        public RpcResult(int status, byte[] body) { this.status = status; this.body = body; }
        public String bodyUtf8() { return new String(body, StandardCharsets.UTF_8); }
    }

    private static final class FrameAssembly {
        long frameId;
        long ptsUs;
        int flags;
        boolean isKey;
        boolean isAux;
        int pktTotal;
        int fecGroup;
        byte[][] chunks;
        int[] chunkLens;
        int gotCount;
        int maxPktIdx = -1;
        final Map<Integer, FecEntry> fecMap = new HashMap<>();
        final Map<Integer, RsFecEntry> rsFecMap = new HashMap<>();
        long firstSeenMs;
        long lastNackMs;
    }

    private static final class RsFecEntry {
        final int groupCount;
        final Map<Integer, byte[]> shards = new HashMap<>();
        RsFecEntry(int groupCount) { this.groupCount = groupCount; }
    }

    private static final class ReadyFrame {
        final long frameId;
        final long ptsUs;
        final int flags;
        final boolean isKey;
        final boolean isAux;
        final byte[][] chunks;
        final int[] chunkLens;
        final int pktTotal;
        final int totalBytes;
        ReadyFrame(long frameId, long ptsUs, int flags, byte[][] chunks, int[] chunkLens, int pktTotal, int totalBytes) {
            this.frameId = frameId;
            this.ptsUs = ptsUs;
            this.flags = flags;
            this.isKey = (flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
            this.isAux = (flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;
            this.chunks = chunks;
            this.chunkLens = chunkLens;
            this.pktTotal = pktTotal;
            this.totalBytes = totalBytes;
        }
    }

    private static final class FecEntry {
        final int groupCount;
        final byte[] parity;
        FecEntry(int groupCount, byte[] parity) { this.groupCount = groupCount; this.parity = parity; }
    }

    private final AtomicBoolean closing = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final Object codecLock = new Object();
    private final Object feedLock = new Object();
    private final Object surfaceOpLock = new Object();
    private final Object audioInitLock = new Object();
    private final ExecutorService inputExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) {}
            r.run();
        }, "MS7-InputTx");
        t.setPriority(Thread.MAX_PRIORITY);
        return t;
    });
    private final int connId = 100000 + new SecureRandom().nextInt(Integer.MAX_VALUE - 200000);
    private final AtomicInteger inputSeq = new AtomicInteger(1);
    private final AtomicInteger nextRpcId = new AtomicInteger(1);
    private final ConcurrentHashMap<Integer, CountDownLatch> rpcLatches = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, RpcResult> rpcResults = new ConcurrentHashMap<>();

    private volatile WanDirectClient.UltraLinkSession session;
    private volatile UltraLinkProtocol.ReliableUdpChannel relChannel;
    private volatile UltraLinkProtocol.SecureEnvelopeCipher cipher;
    private volatile boolean encryptOutbound = false;
    private volatile String kexIssuedAuthToken = "";
    private final CountDownLatch kexLatch = new CountDownLatch(1);
    private final AtomicReference<JSONObject> kexRespRef = new AtomicReference<>(null);
    private volatile String authToken = "";
    private volatile boolean audioEnabled = true;
    private volatile boolean need3dCursorProbe = false;
    private volatile boolean gotFirstKeyFrame = false;
    private volatile boolean gotFirstAuxKeyFrame = false;
    private volatile boolean pendingResolutionReconfig = false;
    private volatile boolean reconfigPendingFlush = false;
    private volatile boolean reconfiguringCodecs = false;
    private volatile boolean surfaceDetached = false;
    private volatile boolean mainDecoderAdaptive = false;
    private volatile boolean chroma444FallbackDisabled = false;
    private final ArrayBlockingQueue<ReadyFrame> auxDecodeQueue = new ArrayBlockingQueue<>(8);
    private Thread auxInputThread;
    private volatile long lastFedFrameId = -1L;
    private volatile long lastFedAuxFrameId = -1L;
    private volatile long lastIdrRequestMs = 0L;
    private volatile long lastGapNackMs = 0L;
    private volatile long lastRttMs = 15L;
    private volatile long lastRxMs = SystemClock.elapsedRealtime();
    private final AtomicInteger fecRecoveredCounter = new AtomicInteger(0);
    private final AtomicLong rxVideoBytes = new AtomicLong(0L);
    private volatile int liveBitrateKbps = 0;

    private volatile Surface displaySurface;
    private volatile String activeCodecName = "hevc";
    private volatile boolean activeHdr10 = false;
    private volatile boolean activeChroma444 = false;
    private volatile int activeStreamW = 1920, activeStreamH = 1080, activeStreamFps = 120;
    private MediaCodec videoDecoder;
    private MediaCodec auxChromaDecoder;
    private TrueColorGlRenderer trueColorRenderer;
    private Thread auxDrainThread;
    private volatile AudioTrack audioTrack;
    private final Object audioLock = new Object();
    private final TreeMap<Long, byte[]> audioJitterQueue = new TreeMap<>();
    // Zero-GC packet chunk pool (eliminates ~5,000 byte[] allocations/sec & periodic ART GC game stutters!)
    private static final int VIDEO_CHUNK_CAP = UltraLinkProtocol.MAX_VIDEO_PAYLOAD;
    private static final int MAX_POOLED_VIDEO_CHUNKS = 512;
    private final ConcurrentLinkedQueue<byte[]> videoChunkPool = new ConcurrentLinkedQueue<>();
    private final AtomicInteger videoChunkPoolCount = new AtomicInteger(0);
    private final ArrayBlockingQueue<ReadyFrame> decodeQueue = new ArrayBlockingQueue<>(18);
    private Thread audioOutThread;

    private byte[] acquireVideoChunk(int minLen) {
        if (minLen <= VIDEO_CHUNK_CAP) {
            byte[] buf = videoChunkPool.poll();
            if (buf != null) {
                videoChunkPoolCount.decrementAndGet();
                return buf;
            }
            return new byte[VIDEO_CHUNK_CAP];
        }
        return new byte[minLen];
    }

    private void releaseVideoChunk(byte[] buf) {
        if (buf != null && buf.length == VIDEO_CHUNK_CAP && videoChunkPoolCount.get() < MAX_POOLED_VIDEO_CHUNKS) {
            if (videoChunkPool.offer(buf)) {
                videoChunkPoolCount.incrementAndGet();
            }
        }
    }

    private void recycleAssembly(FrameAssembly fa) {
        if (fa == null || fa.chunks == null) return;
        for (int i = 0; i < fa.chunks.length; i++) {
            if (fa.chunks[i] != null) {
                releaseVideoChunk(fa.chunks[i]);
                fa.chunks[i] = null;
            }
        }
    }

    private void recycleReadyFrame(ReadyFrame rf) {
        if (rf == null || rf.chunks == null) return;
        for (int i = 0; i < rf.pktTotal; i++) {
            if (rf.chunks[i] != null) {
                releaseVideoChunk(rf.chunks[i]);
                rf.chunks[i] = null;
            }
        }
    }

    private void clearDecodeQueueAndRecycle() {
        ReadyFrame old;
        while ((old = decodeQueue.poll()) != null) {
            recycleReadyFrame(old);
        }
    }

    private void clearAuxQueueAndRecycle() {
        ReadyFrame old;
        while ((old = auxDecodeQueue.poll()) != null) {
            recycleReadyFrame(old);
        }
    }
    private Thread udpReadThread;
    private Thread pumpThread;
    private Thread decoderInputThread;
    private Thread decoderDrainThread;
    private Listener listener;

    private final CountDownLatch welcomeLatch = new CountDownLatch(1);
    private final AtomicReference<JSONObject> welcomeRef = new AtomicReference<>(null);

    public boolean isConnected() {
        return connected.get() && !closing.get() && !closed.get();
    }

    public int getFecRecoveredCount() {
        return fecRecoveredCounter.get();
    }

    public int getLiveBitrateKbps() {
        return liveBitrateKbps;
    }

    public String getActiveCodecName() {
        return activeCodecName;
    }

    public boolean isActiveHdr10() {
        return activeHdr10;
    }

    public boolean isActiveChroma444() {
        return activeChroma444;
    }

    public void setAudioEnabled(boolean enabled) {
        this.audioEnabled = enabled;
        if (enabled) {
            if (connected.get() && !closing.get() && !closed.get() && audioTrack == null) {
                ensureAudioTrackInitialized();
            }
        } else {
            synchronized (audioLock) {
                audioJitterQueue.clear();
            }
        }
    }

    public void sendFastIdr() {
        if (closing.get() || closed.get() || session == null) return;
        try {
            inputExec.execute(() -> {
                try {
                    requestFastIdrImmediate();
                } catch (Throwable ignored) {}
            });
        } catch (RejectedExecutionException ignored) {}
    }

    private void sendProtected(byte[] payload) {
        WanDirectClient.UltraLinkSession s = this.session;
        if (s == null || closed.get() || payload == null) return;
        UltraLinkProtocol.SecureEnvelopeCipher c = this.cipher;
        if (encryptOutbound && c != null) {
            byte[] enc = c.encrypt(payload);
            if (enc != null) s.send(enc);
        } else {
            s.send(payload);
        }
    }

    public boolean isEncryptedSession() {
        return encryptOutbound && cipher != null;
    }

    public void setNeed3dCursorProbe(final boolean need) {
        if (this.need3dCursorProbe == need) return;
        this.need3dCursorProbe = need;
        if (this.session != null && !closing.get() && !closed.get()) {
            try {
                inputExec.execute(() -> {
                    try {
                        if (!closing.get() && !closed.get()) {
                            sendProtected(UltraLinkProtocol.buildKeepalivePacket(false, connId, SystemClock.elapsedRealtime(), (int) lastRttMs, need));
                        }
                    } catch (Throwable ignored) {}
                });
            } catch (RejectedExecutionException ignored) {}
        }
    }

    /**
     * Attaches the punched UltraLink v7.2 UDP session and runs mandatory ECDH P-256 + HKDF-SHA256
     * key exchange (M7SE AES-256-GCM envelope with PFS). Zero plaintext fallback.
     */
    public void attachSession(WanDirectClient.UltraLinkSession udpSession, String auth) throws IOException {
        attachSession(udpSession, auth, "");
    }

    public void attachSession(WanDirectClient.UltraLinkSession udpSession, String auth, String clientId) throws IOException {
        this.session = udpSession;
        this.authToken = auth != null ? auth : "";
        this.lastRttMs = Math.max(1, udpSession.initialRttMs);
        this.lastRxMs = SystemClock.elapsedRealtime();

        this.relChannel = new UltraLinkProtocol.ReliableUdpChannel(connId, this::sendProtected, this::onReliableMessage);
        this.relChannel.updateRtt((int) lastRttMs);

        udpReadThread = new Thread(this::udpReceiveLoop, "MS7-UdpRx");
        udpReadThread.setPriority(Thread.MAX_PRIORITY);
        udpReadThread.start();

        pumpThread = new Thread(this::pumpAndKeepaliveLoop, "MS7-Pump");
        pumpThread.start();

        try {
            performKeyExchange(clientId);
        } catch (Throwable t) {
            stop();
            if (t instanceof IOException) throw (IOException) t;
            throw new IOException("加密协商失败: " + t.getMessage(), t);
        }
    }

    private void performKeyExchange(String clientId) throws IOException {
        try {
            UltraLinkProtocol.SignalingCrypto.EphemeralP256Pair clientEc =
                    UltraLinkProtocol.SignalingCrypto.createEphemeralP256KeyPair();
            String clientPubHex = clientEc.pubHex130;

            byte[] nonceBytes = new byte[16];
            new SecureRandom().nextBytes(nonceBytes);
            String clientNonceHex = UltraLinkProtocol.SignalingCrypto.bytesToHexLower(nonceBytes);
            long ts = System.currentTimeMillis();
            String effectiveSecret = authToken != null ? authToken.trim() : "";
            String authProof = effectiveSecret.isEmpty()
                    ? ""
                    : UltraLinkProtocol.SignalingCrypto.computeKex3AuthProofHex(
                            effectiveSecret, connId, clientNonceHex, clientPubHex, ts);

            JSONObject req = new JSONObject();
            req.put("proto", 3);
            req.put("clientId", clientId != null ? clientId : "");
            req.put("clientNonce", clientNonceHex);
            req.put("clientPub", clientPubHex);
            req.put("authProof", authProof);
            req.put("ts", ts);
            relChannel.sendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_REQ, req.toString().getBytes(StandardCharsets.UTF_8));

            boolean kexSignaled = kexLatch.await(3000, TimeUnit.MILLISECONDS);
            if (closing.get() || closed.get()) {
                throw new IOException("连接已取消");
            }
            if (!kexSignaled || kexRespRef.get() == null) {
                throw new IOException("主机未响应 UltraLink v7.2 加密握手，请将电脑端升级至最新版");
            }

            JSONObject resp = kexRespRef.get();
            if (!resp.optBoolean("ok", false)) {
                throw new IOException(resp.optString("error", "身份校验失败，请确认连接密码"));
            }
            if (resp.optInt("proto", 0) != 3) {
                throw new IOException("主机协议版本过旧，请升级至 UltraLink v7.2");
            }
            String hostNonceHex = resp.optString("hostNonce", "").trim().toLowerCase(java.util.Locale.US);
            String hostPubHex = resp.optString("hostPub", "").trim().toLowerCase(java.util.Locale.US);
            String hostProof = resp.optString("hostProof", "").trim().toLowerCase(java.util.Locale.US);
            if (hostNonceHex.isEmpty() || hostPubHex.length() != 130 || hostProof.isEmpty()) {
                throw new IOException("主机密钥协商响应不完整");
            }
            byte[] shared32 = UltraLinkProtocol.SignalingCrypto.deriveP256SharedSecret(clientEc.keyPair.getPrivate(), hostPubHex);
            if (shared32 == null || shared32.length != 32) {
                throw new IOException("ECDH P-256 共享密钥计算失败");
            }
            String matchedSecret = effectiveSecret.isEmpty() ? "lan-open" : effectiveSecret;
            byte[] sessKey = UltraLinkProtocol.SignalingCrypto.derivePfsSessionKey(
                    shared32, matchedSecret, connId, clientNonceHex, hostNonceHex, clientPubHex, hostPubHex);
            String expectedHostProof = UltraLinkProtocol.SignalingCrypto.computeHost3ProofHex(
                    sessKey, clientNonceHex, hostNonceHex, clientPubHex, hostPubHex);
            if (!UltraLinkProtocol.SignalingCrypto.constantTimeEqualsAscii(hostProof, expectedHostProof)) {
                throw new IOException("主机加密身份校验失败（可能存在中间人或密码不匹配）");
            }
            this.cipher = new UltraLinkProtocol.SecureEnvelopeCipher(sessKey, connId, false);
            this.encryptOutbound = true;
            String issued = resp.optString("authToken", "");
            if (!issued.isEmpty()) {
                this.authToken = issued;
                this.kexIssuedAuthToken = issued;
            }
        } catch (IOException io) {
            throw io;
        } catch (Throwable t) {
            throw new IOException("加密协商失败: " + t.getMessage(), t);
        }
    }

    public RpcResult callRpc(String path, JSONObject bodyObj, int timeoutMs) {
        UltraLinkProtocol.ReliableUdpChannel rel = this.relChannel;
        if (rel == null || closing.get() || closed.get()) return null;
        int id = nextRpcId.getAndIncrement();
        CountDownLatch latch = new CountDownLatch(1);
        rpcLatches.put(id, latch);
        try {
            if (closing.get() || closed.get()) return null;
            JSONObject req = new JSONObject();
            req.put("path", path);
            req.put("auth", authToken);
            req.put("body", bodyObj != null ? bodyObj.toString() : "");
            byte[] utf8 = req.toString().getBytes(StandardCharsets.UTF_8);
            byte[] wire = new byte[4 + utf8.length];
            UltraLinkProtocol.writeInt32(wire, 0, id);
            System.arraycopy(utf8, 0, wire, 4, utf8.length);
            rel.sendMessage(UltraLinkProtocol.MSG_RPC_REQ, wire);

            if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                if (closing.get() || closed.get()) return null;
                return rpcResults.remove(id);
            }
        } catch (Throwable ignored) {
        } finally {
            rpcLatches.remove(id);
            rpcResults.remove(id);
        }
        return null;
    }

    public static boolean supportsHardwareAv1Decoder() {
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                for (String t : info.getSupportedTypes()) {
                    if ("video/av01".equalsIgnoreCase(t)) {
                        String n = info.getName().toLowerCase(java.util.Locale.US);
                        if (!n.contains("c2.android") && !n.contains("omx.google") && !n.contains("dav1d")) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Resolves safe codec selection for Android hardware decoders.
     * True Color 4:4:4 uses two concurrent MediaCodec pipelines with BT.709 Studio OES reconstruction;
     * mobile AV1 HW decoders commonly allow only 1 HW instance (forcing Aux onto CPU dav1d -> 0fps)
     * and mismatch BT.709/BT.601 OES matrices (neon purple/green tint), so HEVC is used for 4:4:4.
     */
    private static String resolveEffectiveCodec(String requestedCodec, boolean hwAv1, boolean chroma444) {
        String eff = (requestedCodec != null && !requestedCodec.isEmpty()) ? requestedCodec : "auto";
        if (chroma444) {
            if ("av1".equalsIgnoreCase(eff) || "auto".equalsIgnoreCase(eff)) {
                return "hevc";
            }
            return eff;
        }
        if ("av1".equalsIgnoreCase(eff) && !hwAv1) {
            return "hevc";
        }
        return eff;
    }

    /**
     * Standard 25-byte CTA-861.3 Type 1 HDR10 Static Metadata Descriptor (little-endian).
     * Without this metadata, Android SurfaceFlinger/Display HAL assumes a 4000-10000 nit mastering container
     * and dims the video stream while boosting overlay SDR HUD text brightness.
     */
    private static ByteBuffer buildHdr10StaticInfo() {
        ByteBuffer bb = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) 0);            // Static Metadata Type 1
        bb.putShort((short) 8500);   // Display Primary 0 (Green) X: 0.170 * 50000
        bb.putShort((short) 39850);  // Display Primary 0 (Green) Y: 0.797 * 50000
        bb.putShort((short) 6550);   // Display Primary 1 (Blue)  X: 0.131 * 50000
        bb.putShort((short) 2300);   // Display Primary 1 (Blue)  Y: 0.046 * 50000
        bb.putShort((short) 35400);  // Display Primary 2 (Red)   X: 0.708 * 50000
        bb.putShort((short) 14600);  // Display Primary 2 (Red)   Y: 0.292 * 50000
        bb.putShort((short) 15635);  // White Point (D65) X: 0.3127 * 50000
        bb.putShort((short) 16450);  // White Point (D65) Y: 0.3290 * 50000
        bb.putShort((short) 1000);   // Max Mastering Luminance: 1000 cd/m^2
        bb.putShort((short) 50);     // Min Mastering Luminance: 0.0050 cd/m^2 (0.0001 units)
        bb.putShort((short) 1000);   // MaxCLL: 1000 cd/m^2
        bb.putShort((short) 400);    // MaxFALL: 400 cd/m^2
        bb.flip();
        return bb;
    }

    private static boolean checkSupportsAdaptivePlayback(MediaCodec dec, String mime) {
        if (dec == null || mime == null) return false;
        try {
            MediaCodecInfo.CodecCapabilities caps = dec.getCodecInfo().getCapabilitiesForType(mime);
            return caps != null && caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public void startStream(
            String clientName,
            String clientId,
            int width,
            int height,
            int fps,
            int bitrateKbps,
            boolean preferHevc,
            boolean audio,
            Surface surface,
            Listener listener) throws Exception {
        startStream(clientName, clientId, width, height, fps, bitrateKbps, preferHevc ? "auto" : "h264", false, false, audio, surface, listener);
    }

    public void startStream(
            String clientName,
            String clientId,
            int width,
            int height,
            int fps,
            int bitrateKbps,
            String requestedCodec,
            boolean enableHdr,
            boolean enableTrueColor444,
            boolean audio,
            Surface surface,
            Listener listener) throws Exception {

        this.listener = listener;
        this.audioEnabled = audio;
        this.displaySurface = surface;
        WanDirectClient.UltraLinkSession sess = this.session;
        UltraLinkProtocol.ReliableUdpChannel rel = this.relChannel;
        if (sess == null || rel == null) {
            throw new IllegalStateException("UltraLink v8 会话未初始化");
        }

        if (listener != null) {
            listener.onStatus("正在握手 UltraLink v8 (" + sess.routeTag + " · " + width + "×" + height + " @" + fps + "Hz)...");
        }

        boolean hwAv1 = supportsHardwareAv1Decoder();
        boolean allowAv1 = hwAv1 && !enableTrueColor444;
        String effCodec = resolveEffectiveCodec(requestedCodec, hwAv1, enableTrueColor444);

        JSONObject hello = new JSONObject();
        hello.put("auth", authToken);
        hello.put("clientName", clientName != null ? clientName : Build.MODEL);
        if (clientId != null && !clientId.isEmpty()) hello.put("clientId", clientId);
        hello.put("os", ClientIdentity.OS_NAME);
        hello.put("version", ClientIdentity.APP_VERSION);
        hello.put("width", width);
        hello.put("height", height);
        hello.put("fps", fps);
        hello.put("bitrateKbps", bitrateKbps);
        hello.put("codec", effCodec);
        hello.put("supportAv1", allowAv1);
        hello.put("hdr", enableHdr);
        hello.put("chroma444", enableTrueColor444);
        hello.put("support444", true);
        hello.put("supportRsFec", true);
        hello.put("isWan", sess.isWan);
        hello.put("audio", audio);
        rel.sendMessage(UltraLinkProtocol.MSG_HELLO, hello.toString().getBytes(StandardCharsets.UTF_8));

        if (!welcomeLatch.await(7000, TimeUnit.MILLISECONDS) || welcomeRef.get() == null) {
            throw new IOException("握手超时，请检查电脑端防火墙是否放行 UDP 47996");
        }
        if (closed.get()) {
            throw new IOException("连接已取消");
        }
        JSONObject welcome = welcomeRef.get();
        if (!welcome.optBoolean("ok", false)) {
            throw new IOException(welcome.optString("error", "身份认证失败"));
        }

        int negW = welcome.optInt("width", width);
        int negH = welcome.optInt("height", height);
        int monW = welcome.optInt("monitorWidth", 0);
        int monH = welcome.optInt("monitorHeight", 0);
        int negFps = welcome.optInt("fps", fps);
        String negCodec = welcome.optString("codec", "hevc");
        boolean negHdr = welcome.optBoolean("hdr", false);
        boolean neg444 = welcome.optBoolean("chroma444", false);
        String encoder = welcome.optString("encoder", "硬件编码");
        String handoverToken = welcome.optString("authToken", "");
        if (handoverToken.isEmpty() && !kexIssuedAuthToken.isEmpty()) {
            handoverToken = kexIssuedAuthToken;
        }
        if (!handoverToken.isEmpty()) {
            this.authToken = handoverToken;
            if (listener != null) listener.onAuthTokenReceived(handoverToken);
        }

        initVideoDecoder(negCodec, negW, negH, negFps, negHdr, neg444, surface);
        if (audio) initAudioTrack();

        connected.set(true);
        if (listener != null) {
            if (monW > 0 && monH > 0) {
                listener.onMonitorDimensions(monW, monH);
            }
            listener.onConnected(negW, negH, negFps, negCodec, encoder);
        }
    }

    public void sendReconfig(int width, int height, int fps, int bitrateKbps) {
        sendReconfig(width, height, fps, bitrateKbps, activeCodecName, activeHdr10, activeChroma444);
    }

    public void sendReconfig(int width, int height, int fps, int bitrateKbps, String codec, boolean hdr, boolean chroma444) {
        UltraLinkProtocol.ReliableUdpChannel rel = this.relChannel;
        if (rel == null || closed.get()) return;
        try {
            boolean hwAv1 = supportsHardwareAv1Decoder();
            boolean allowAv1 = hwAv1 && !chroma444;
            String effCodec = resolveEffectiveCodec(codec, hwAv1, chroma444);
            JSONObject j = new JSONObject();
            j.put("width", width);
            j.put("height", height);
            j.put("fps", fps);
            j.put("bitrateKbps", bitrateKbps);
            if (effCodec != null && !effCodec.isEmpty()) j.put("codec", effCodec);
            j.put("supportAv1", allowAv1);
            j.put("hdr", hdr);
            j.put("chroma444", chroma444);
            j.put("support444", true);
            rel.sendMessage(UltraLinkProtocol.MSG_RECONFIG, j.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    private void onReliableMessage(byte msgType, byte[] data) {
        if (msgType == UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP) {
            try {
                kexRespRef.set(new JSONObject(new String(data, StandardCharsets.UTF_8)));
                kexLatch.countDown();
            } catch (Throwable ignored) {}
        } else if (msgType == UltraLinkProtocol.MSG_WELCOME) {
            try {
                welcomeRef.set(new JSONObject(new String(data, StandardCharsets.UTF_8)));
                welcomeLatch.countDown();
            } catch (Throwable ignored) {}
        } else if (msgType == UltraLinkProtocol.MSG_RECONFIG_ACK) {
            try {
                JSONObject j = new JSONObject(new String(data, StandardCharsets.UTF_8));
                int rw = j.optInt("width", activeStreamW);
                int rh = j.optInt("height", activeStreamH);
                int rfps = j.optInt("fps", activeStreamFps);
                String rcodec = j.optString("codec", activeCodecName);
                boolean rhdr = j.optBoolean("hdr", activeHdr10);
                boolean r444 = j.optBoolean("chroma444", activeChroma444);
                int prevW = activeStreamW;
                int prevH = activeStreamH;
                boolean resChanged = (rw != prevW || rh != prevH);
                boolean modeChanged = (rhdr != activeHdr10) || !rcodec.equalsIgnoreCase(activeCodecName);
                activeStreamW = rw;
                activeStreamH = rh;
                activeStreamFps = rfps;

                TrueColorGlRenderer tc;
                synchronized (codecLock) { tc = this.trueColorRenderer; }

                if (modeChanged) {
                    // Hard codec or HDR10 <-> SDR transition: flush stale frames and request immediate IDR
                    clearDecodeQueueAndRecycle();
                    clearAuxQueueAndRecycle();
                    gotFirstKeyFrame = false;
                    gotFirstAuxKeyFrame = false;
                    reconfigPendingFlush = true;
                    if (tc != null) {
                        tc.invalidateAux();
                        tc.setAuxEnabled(r444 && !rhdr);
                    }
                    requestFastIdrImmediate();
                } else if (resChanged) {
                    if (mainDecoderAdaptive) {
                        // Seamless AdaptivePlayback: keep Main MediaCodec + queues alive (ZERO 300ms stutter!).
                        // Incoming new-resolution IDR triggers INFO_OUTPUT_FORMAT_CHANGED to update GL dimensions cleanly.
                        if (r444 || activeChroma444) {
                            clearAuxQueueAndRecycle();
                            gotFirstAuxKeyFrame = false;
                            if (tc != null) tc.invalidateAux();
                        }
                    } else {
                        clearDecodeQueueAndRecycle();
                        clearAuxQueueAndRecycle();
                        gotFirstKeyFrame = false;
                        gotFirstAuxKeyFrame = false;
                        reconfigPendingFlush = true;
                        pendingResolutionReconfig = true;
                        if (tc != null) {
                            tc.invalidateAux();
                            tc.updateStreamDimensions(rw, rh);
                        }
                        requestFastIdrImmediate();
                    }
                } else if (r444 != activeChroma444) {
                    clearAuxQueueAndRecycle();
                    gotFirstAuxKeyFrame = false;
                    if (tc != null) {
                        if (!r444) tc.invalidateAux();
                        tc.setAuxEnabled(r444 && !rhdr);
                    }
                }

                if (listener != null) {
                    listener.onReconfigApplied(rw, rh, rfps, rcodec, rhdr, r444);
                }
            } catch (Throwable ignored) {}
        } else if (msgType == UltraLinkProtocol.MSG_RPC_RESP && data.length >= 7) {
            int reqId = UltraLinkProtocol.readInt32(data, 0);
            int status = UltraLinkProtocol.readUInt16(data, 4);
            byte[] body = new byte[data.length - 7];
            System.arraycopy(data, 7, body, 0, body.length);
            rpcResults.put(reqId, new RpcResult(status, body));
            CountDownLatch l = rpcLatches.get(reqId);
            if (l != null) l.countDown();
        }
    }

    private static String codecToMime(String codecName) {
        if ("av1".equalsIgnoreCase(codecName)) return "video/av01";
        if ("hevc".equalsIgnoreCase(codecName) || (codecName != null && codecName.toLowerCase(java.util.Locale.US).contains("265"))) {
            return MediaFormat.MIMETYPE_VIDEO_HEVC;
        }
        return MediaFormat.MIMETYPE_VIDEO_AVC;
    }

    private static MediaCodec createConfiguredDecoder(String codecName, int width, int height, int fps, boolean hdr10, Surface targetSurface) throws IOException {
        String mime = codecToMime(codecName);
        MediaCodec dec = MediaCodec.createDecoderByType(mime);
        int maxInputBytes = Math.max(width * height * 2, 12 * 1024 * 1024);
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, width, height);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        fmt.setInteger(MediaFormat.KEY_OPERATING_RATE, Math.max(fps, 60));
        fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInputBytes);
        fmt.setInteger(MediaFormat.KEY_MAX_WIDTH, Math.max(width, 3840));
        fmt.setInteger(MediaFormat.KEY_MAX_HEIGHT, Math.max(height, 2160));
        if (Build.VERSION.SDK_INT >= 30) {
            fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
        if (Build.VERSION.SDK_INT >= 24) {
            if (hdr10) {
                fmt.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020);
                fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_ST2084);
                fmt.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
                fmt.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, buildHdr10StaticInfo());
            } else {
                // Explicitly lock SDR SurfaceTexture to BT.709 Studio Range (16..235) matching host GpuColorPipeline!
                fmt.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
                fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                fmt.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
            }
        }
        fmt.setInteger("vendor.qti-ext-dec-low-latency.enable", 1);
        fmt.setInteger("vendor.low-latency.enable", 1);
        fmt.setInteger("low-latency", 1);
        try {
            try {
                dec.configure(fmt, targetSurface, null, 0);
            } catch (Throwable fallbackErr) {
                MediaFormat safeFmt = MediaFormat.createVideoFormat(mime, width, height);
                safeFmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                safeFmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
                safeFmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(width * height * 2, 8 * 1024 * 1024));
                if (Build.VERSION.SDK_INT >= 30) safeFmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                if (Build.VERSION.SDK_INT >= 24) {
                    if (hdr10) {
                        safeFmt.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020);
                        safeFmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_ST2084);
                        safeFmt.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
                        safeFmt.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, buildHdr10StaticInfo());
                    } else {
                        safeFmt.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
                        safeFmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                        safeFmt.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
                    }
                }
                dec.reset();
                dec.configure(safeFmt, targetSurface, null, 0);
            }
            dec.start();
            return dec;
        } catch (Throwable startErr) {
            try { dec.release(); } catch (Throwable ignored) {}
            if (startErr instanceof IOException) throw (IOException) startErr;
            throw new IOException("初始化硬件解码器失败: " + startErr.getMessage(), startErr);
        }
    }

    private static MediaCodec createAuxSurfaceDecoder(String codecName, int width, int height, int fps, Surface auxSurface) throws IOException {
        // 1. Primary path: 100% hardware zero-copy MediaCodec -> auxSurfaceTexture (BT.709 Studio Range)!
        try {
            return createConfiguredDecoder(codecName, width, height, Math.min(fps, 60), false, auxSurface);
        } catch (Throwable hwErr) {
            LimeLog.warning("Hardware Aux surface decoder unavailable (" + hwErr.getMessage() + "), checking SW fallback");
        }
        // Never fall back to CPU software decode for AV1 or >1080p Aux (starves Main stream & causes 0fps/color drift!)
        if ("av1".equalsIgnoreCase(codecName) || width > 1920) {
            throw new IOException("Skip heavy SW Aux fallback for " + codecName + " " + width + "x" + height);
        }
        // 2. Fallback: software decoder -> auxSurfaceTexture (only for <=1080p HEVC/H.264)
        String mime = codecToMime(codecName);
        String swName = null;
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                boolean matches = false;
                for (String t : info.getSupportedTypes()) {
                    if (mime.equalsIgnoreCase(t)) { matches = true; break; }
                }
                if (!matches) continue;
                String nl = info.getName().toLowerCase(java.util.Locale.US);
                if (nl.contains("c2.android") || nl.contains("omx.google")) {
                    swName = info.getName();
                    break;
                }
            }
        } catch (Throwable ignored) {}
        if (swName == null) {
            throw new IOException("No software fallback decoder for " + mime);
        }
        MediaCodec dec = MediaCodec.createByCodecName(swName);
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, width, height);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, Math.min(fps, 60));
        fmt.setInteger(MediaFormat.KEY_PRIORITY, 1);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(width * height * 2, 6 * 1024 * 1024));
        if (Build.VERSION.SDK_INT >= 24) {
            fmt.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
            fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
            fmt.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        }
        try {
            dec.configure(fmt, auxSurface, null, 0);
            dec.start();
            return dec;
        } catch (Throwable startErr) {
            try { dec.release(); } catch (Throwable ignored) {}
            throw new IOException("Aux SW surface decoder failed: " + startErr.getMessage(), startErr);
        }
    }

    public void onSurfaceDestroyed() {
        synchronized (surfaceOpLock) {
            surfaceDetached = true;
            this.displaySurface = null;
            if (closing.get() || closed.get()) return;
            synchronized (codecLock) {
                if (trueColorRenderer != null) {
                    try { trueColorRenderer.detachOutputSurface(); } catch (Throwable ignored) {}
                } else if (videoDecoder != null) {
                    try { videoDecoder.stop(); } catch (Throwable ignored) {}
                    try { videoDecoder.release(); } catch (Throwable ignored) {}
                    videoDecoder = null;
                    mainDecoderAdaptive = false;
                }
            }
            gotFirstKeyFrame = false;
        }
    }

    public void onSurfaceAvailable(final Surface newSurface) {
        if (newSurface == null || !newSurface.isValid() || closing.get() || closed.get()) return;
        synchronized (surfaceOpLock) {
            this.displaySurface = newSurface;
            if (!connected.get() || closing.get() || closed.get()) {
                surfaceDetached = false;
                return;
            }
            boolean reattachedGl = false;
            synchronized (codecLock) {
                if (trueColorRenderer != null) {
                    reattachedGl = trueColorRenderer.attachOutputSurface(newSurface);
                }
            }
            surfaceDetached = false;
            if (reattachedGl) {
                gotFirstKeyFrame = false;
                sendFastIdr();
                return;
            }
            // Direct MediaCodec Surface (HDR10 or GL fallback): recreate decoder bound to the new Surface
            final String cName = activeCodecName;
            final int w = activeStreamW;
            final int h = activeStreamH;
            final int f = activeStreamFps;
            final boolean hdr = activeHdr10;
            final boolean c444 = activeChroma444;
            new Thread(() -> {
                if (closing.get() || closed.get()) return;
                reconfigureDecodersHotLocked(cName, w, h, f, hdr, c444, true);
                sendFastIdr();
            }, "MS8-SurfaceReattach").start();
        }
    }

    private void reconfigureDecodersHotLocked(String codecName, int width, int height, int fps, boolean hdr10, boolean chroma444, boolean forceMainRecreate) {
        Surface outSurf = this.displaySurface;
        if (outSurf == null || !outSurf.isValid() || closed.get()) return;

        reconfiguringCodecs = true;
        try {
            synchronized (codecLock) {
                // Keep TrueColorGlRenderer alive across ALL SDR modes (4K/2K/1080P/720P and 4:4:4 ON/OFF)
                // so changing quality or toggling 4:4:4 NEVER disconnects/reconnects EGL on SurfaceFlinger!
                boolean wantGlPipeline = !hdr10 && !chroma444FallbackDisabled;
                boolean hadGlPipeline = (trueColorRenderer != null);
                boolean producerSwitch = (hadGlPipeline != wantGlPipeline);
                boolean want444 = chroma444 && wantGlPipeline && !"av1".equalsIgnoreCase(codecName);
                boolean mainNeedsRecreate = forceMainRecreate
                        || videoDecoder == null
                        || producerSwitch
                        || !codecName.equalsIgnoreCase(activeCodecName)
                        || hdr10 != activeHdr10;

                // Fast path: ONLY True Color 4:4:4 toggled ON/OFF while staying in the exact same SDR codec & resolution!
                if (!mainNeedsRecreate && hadGlPipeline && wantGlPipeline) {
                    activeChroma444 = want444;
                    gotFirstAuxKeyFrame = false;
                    clearAuxQueueAndRecycle();
                    if (auxChromaDecoder != null) {
                        try { auxChromaDecoder.stop(); } catch (Throwable ignored) {}
                        try { auxChromaDecoder.release(); } catch (Throwable ignored) {}
                        auxChromaDecoder = null;
                    }
                    trueColorRenderer.setAuxEnabled(want444);
                    trueColorRenderer.invalidateAux();
                    if (want444) {
                        try {
                            auxChromaDecoder = createAuxSurfaceDecoder(codecName, width, height, fps, trueColorRenderer.getAuxInputSurface());
                        } catch (Throwable auxErr) {
                            LimeLog.warning("Hot Aux 4:4:4 surface decoder unavailable (Main stays uninterrupted): " + auxErr.getMessage());
                            auxChromaDecoder = null;
                            trueColorRenderer.setAuxEnabled(false);
                        }
                    }
                    return;
                }

                // Release codecs safely before touching surfaces
                if (videoDecoder != null) {
                    try { videoDecoder.stop(); } catch (Throwable ignored) {}
                    try { videoDecoder.release(); } catch (Throwable ignored) {}
                    videoDecoder = null;
                    mainDecoderAdaptive = false;
                }
                if (auxChromaDecoder != null) {
                    try { auxChromaDecoder.stop(); } catch (Throwable ignored) {}
                    try { auxChromaDecoder.release(); } catch (Throwable ignored) {}
                    auxChromaDecoder = null;
                }
                if (producerSwitch && trueColorRenderer != null) {
                    try { trueColorRenderer.release(); } catch (Throwable ignored) {}
                    trueColorRenderer = null;
                }
                // Wait for SurfaceFlinger producer disconnect ONLY when switching between EGL <-> Direct HDR10 Surface
                if (producerSwitch) {
                    try { Thread.sleep(80); } catch (InterruptedException ignored) {}
                }

                try {
                    activeCodecName = codecName;
                    activeHdr10 = hdr10;
                    activeChroma444 = want444;
                    activeStreamW = width;
                    activeStreamH = height;
                    activeStreamFps = fps;
                    gotFirstKeyFrame = false;
                    gotFirstAuxKeyFrame = false;
                    clearAuxQueueAndRecycle();

                    Surface mainSurf = outSurf;
                    if (wantGlPipeline) {
                        if (trueColorRenderer == null) {
                            try {
                                trueColorRenderer = new TrueColorGlRenderer(outSurf, width, height, () -> {
                                    if (listener != null) listener.onFrameDecoded();
                                });
                            } catch (Throwable tcErr) {
                                LimeLog.warning("Hot TrueColor/Retina GL fallback to direct Surface: " + tcErr.getMessage());
                                if (trueColorRenderer != null) { try { trueColorRenderer.release(); } catch (Throwable ignored) {} trueColorRenderer = null; }
                                activeChroma444 = false;
                                chroma444FallbackDisabled = true;
                            }
                        }
                        if (trueColorRenderer != null) {
                            trueColorRenderer.setAuxEnabled(activeChroma444);
                            trueColorRenderer.invalidateAux();
                            trueColorRenderer.updateStreamDimensions(width, height);
                            mainSurf = trueColorRenderer.getMainInputSurface();
                        }
                    }

                    // Retry direct-Surface creation once after SurfaceFlinger handoff if switching to HDR10
                    try {
                        videoDecoder = createConfiguredDecoder(codecName, width, height, fps, hdr10, mainSurf);
                    } catch (Throwable firstErr) {
                        if (producerSwitch) {
                            try { Thread.sleep(90); } catch (InterruptedException ignored) {}
                            videoDecoder = createConfiguredDecoder(codecName, width, height, fps, hdr10, mainSurf);
                        } else {
                            throw firstErr;
                        }
                    }
                    mainDecoderAdaptive = checkSupportsAdaptivePlayback(videoDecoder, codecToMime(codecName));

                    // Start zero-copy Dual-SurfaceTexture Aux 4:4:4 decoder independently (NEVER breaks Main!)
                    if (activeChroma444 && trueColorRenderer != null) {
                        try {
                            auxChromaDecoder = createAuxSurfaceDecoder(codecName, width, height, fps, trueColorRenderer.getAuxInputSurface());
                        } catch (Throwable auxErr) {
                            LimeLog.warning("Hot Aux 4:4:4 surface decoder unavailable (Main stays zero-copy GL): " + auxErr.getMessage());
                            auxChromaDecoder = null;
                            trueColorRenderer.setAuxEnabled(false);
                        }
                    }
                } catch (Throwable t) {
                    LimeLog.warning("Hot decoder reconfigure failed: " + t.getMessage());
                    if (trueColorRenderer != null) {
                        try { trueColorRenderer.release(); } catch (Throwable ignored) {}
                        trueColorRenderer = null;
                        activeChroma444 = false;
                        chroma444FallbackDisabled = true;
                        try { Thread.sleep(70); } catch (InterruptedException ignored) {}
                        try {
                            videoDecoder = createConfiguredDecoder(codecName, width, height, fps, hdr10, outSurf);
                            mainDecoderAdaptive = checkSupportsAdaptivePlayback(videoDecoder, codecToMime(codecName));
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } finally {
            reconfiguringCodecs = false;
        }
    }

    private void initVideoDecoder(String codecName, int width, int height, int fps, boolean hdr10, boolean chroma444, Surface surface) throws IOException {
        this.displaySurface = surface;
        this.activeCodecName = codecName;
        this.activeHdr10 = hdr10;
        this.chroma444FallbackDisabled = false;
        this.activeChroma444 = chroma444 && !hdr10 && !"av1".equalsIgnoreCase(codecName);
        this.activeStreamW = width;
        this.activeStreamH = height;
        this.activeStreamFps = fps;

        Surface mainTarget = surface;
        TrueColorGlRenderer tcGl = null;
        MediaCodec auxDec = null;
        // Keep zero-copy GPU GL pipeline active for ALL SDR streams (720P..4K & 4:4:4) so mid-stream quality
        // changes and True Color 4:4:4 toggles NEVER disconnect/reconnect SurfaceFlinger producers!
        boolean wantGlPipeline = !hdr10;
        if (wantGlPipeline) {
            try {
                tcGl = new TrueColorGlRenderer(surface, width, height, () -> {
                    if (listener != null) listener.onFrameDecoded();
                });
                tcGl.setAuxEnabled(this.activeChroma444);
                mainTarget = tcGl.getMainInputSurface();
            } catch (Throwable t) {
                LimeLog.warning("TrueColor/Retina GL init fallback to direct Surface: " + t.getMessage());
                if (tcGl != null) { try { tcGl.release(); } catch (Throwable ignored) {} tcGl = null; }
                this.activeChroma444 = false;
                this.chroma444FallbackDisabled = true;
                mainTarget = surface;
            }
        }

        // Main decoder ALWAYS uses GPU Surface (either SurfaceTexture in GL mode or direct SurfaceView)!
        MediaCodec dec;
        try {
            dec = createConfiguredDecoder(codecName, width, height, fps, hdr10, mainTarget);
        } catch (Throwable mainErr) {
            if (tcGl != null) {
                LimeLog.warning("Main decoder on SurfaceTexture failed, retrying direct Surface: " + mainErr.getMessage());
                try { tcGl.release(); } catch (Throwable ignored) {}
                tcGl = null;
                this.activeChroma444 = false;
                this.chroma444FallbackDisabled = true;
                try { Thread.sleep(70); } catch (InterruptedException ignored) {}
                dec = createConfiguredDecoder(codecName, width, height, fps, hdr10, surface);
            } else {
                throw mainErr;
            }
        }

        // Optional zero-copy Dual-SurfaceTexture Aux 4:4:4 decoder; failure NEVER fails connection!
        if (this.activeChroma444 && tcGl != null) {
            try {
                auxDec = createAuxSurfaceDecoder(codecName, width, height, fps, tcGl.getAuxInputSurface());
            } catch (Throwable auxErr) {
                LimeLog.warning("Aux 4:4:4 surface decoder unavailable on this device (Main stays connected): " + auxErr.getMessage());
                auxDec = null;
                tcGl.setAuxEnabled(false);
            }
        }
        synchronized (codecLock) {
            if (closed.get()) {
                try { dec.stop(); dec.release(); } catch (Throwable ignored) {}
                if (auxDec != null) { try { auxDec.stop(); auxDec.release(); } catch (Throwable ignored) {} }
                if (tcGl != null) { try { tcGl.release(); } catch (Throwable ignored) {} }
                return;
            }
            this.trueColorRenderer = tcGl;
            this.auxChromaDecoder = auxDec;
            this.videoDecoder = dec;
            this.mainDecoderAdaptive = checkSupportsAdaptivePlayback(dec, codecToMime(codecName));
        }

        // Dedicated zero-copy MediaCodec input feeder so MS7-UdpRx NEVER blocks on dequeueInputBuffer!
        decoderInputThread = new Thread(this::decoderInputLoop, "MS7-CodecIn");
        decoderInputThread.setPriority(Thread.MAX_PRIORITY);
        decoderInputThread.start();

        // Dedicated ordered Aux 4:4:4 input feeder (completely independent of Main — ZERO latency impact & ZERO P-frame drops!)
        auxInputThread = new Thread(this::auxDecoderInputLoop, "MS8-AuxCodecIn");
        auxInputThread.start();

        // Smooth Low-Latency Surface Drain: render 1-2 burst frames cleanly on VSync, only drop stale frames if >=3 queued!
        decoderDrainThread = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) {}
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int[] readyIdx = new int[16];
            while (!closed.get()) {
                if (reconfiguringCodecs) {
                    try { Thread.sleep(4); } catch (InterruptedException e) { break; }
                    continue;
                }
                MediaCodec d;
                TrueColorGlRenderer tc;
                synchronized (codecLock) {
                    d = this.videoDecoder;
                    tc = this.trueColorRenderer;
                }
                boolean isGlMode = (tc != null);
                if (d == null) {
                    try { Thread.sleep(5); } catch (InterruptedException e) { break; }
                    continue;
                }
                try {
                    int first = d.dequeueOutputBuffer(info, 4000);
                    if (first == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        try {
                            MediaFormat outFmt = d.getOutputFormat();
                            int ow = (outFmt.containsKey("crop-right") && outFmt.containsKey("crop-left"))
                                    ? (outFmt.getInteger("crop-right") - outFmt.getInteger("crop-left") + 1)
                                    : (outFmt.containsKey(MediaFormat.KEY_WIDTH) ? outFmt.getInteger(MediaFormat.KEY_WIDTH) : activeStreamW);
                            int oh = (outFmt.containsKey("crop-bottom") && outFmt.containsKey("crop-top"))
                                    ? (outFmt.getInteger("crop-bottom") - outFmt.getInteger("crop-top") + 1)
                                    : (outFmt.containsKey(MediaFormat.KEY_HEIGHT) ? outFmt.getInteger(MediaFormat.KEY_HEIGHT) : activeStreamH);
                            if (ow >= 64 && oh >= 64 && tc != null) {
                                tc.updateStreamDimensions(ow, oh);
                            }
                        } catch (Throwable ignored) {}
                        continue;
                    }
                    if (first >= 0) {
                        int count = 0;
                        readyIdx[count++] = first;
                        int next;
                        while (count < readyIdx.length && (next = d.dequeueOutputBuffer(info, 0)) >= 0) {
                            readyIdx[count++] = next;
                        }
                        if (count <= 2) {
                            for (int i = 0; i < count; i++) {
                                d.releaseOutputBuffer(readyIdx[i], true);
                                if (!isGlMode && listener != null) listener.onFrameDecoded();
                            }
                        } else {
                            for (int i = 0; i < count - 1; i++) {
                                d.releaseOutputBuffer(readyIdx[i], false);
                            }
                            d.releaseOutputBuffer(readyIdx[count - 1], true);
                            if (!isGlMode && listener != null) listener.onFrameDecoded();
                        }
                    }
                } catch (Throwable ignored) {
                    if (closed.get()) break;
                }
            }
        }, "MS7-CodecOut");
        decoderDrainThread.setPriority(Thread.MAX_PRIORITY);
        decoderDrainThread.start();

        auxDrainThread = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY); } catch (Throwable ignored) {}
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int[] readyIdx = new int[8];
            while (!closed.get()) {
                if (reconfiguringCodecs) {
                    try { Thread.sleep(6); } catch (InterruptedException e) { break; }
                    continue;
                }
                MediaCodec ad;
                synchronized (codecLock) {
                    ad = this.auxChromaDecoder;
                }
                if (ad == null) {
                    try { Thread.sleep(20); } catch (InterruptedException e) { break; }
                    continue;
                }
                try {
                    int first = ad.dequeueOutputBuffer(info, 5000);
                    if (first >= 0) {
                        int count = 0;
                        readyIdx[count++] = first;
                        int next;
                        while (count < readyIdx.length && (next = ad.dequeueOutputBuffer(info, 0)) >= 0) {
                            readyIdx[count++] = next;
                        }
                        // Zero-copy GPU SurfaceTexture release: skip older queued buffers if backed up, render newest directly!
                        for (int i = 0; i < count - 1; i++) {
                            ad.releaseOutputBuffer(readyIdx[i], false);
                        }
                        ad.releaseOutputBuffer(readyIdx[count - 1], true);
                    }
                } catch (Throwable ignored) {
                    if (closed.get()) break;
                }
            }
        }, "MS8-AuxCodecOut");
        auxDrainThread.start();
    }

    private void ensureAudioTrackInitialized() {
        synchronized (audioInitLock) {
            if (audioTrack != null || closing.get() || closed.get()) return;
            initAudioTrack();
        }
    }

    private void initAudioTrack() {
        synchronized (audioInitLock) {
            if (audioTrack != null || closing.get() || closed.get()) return;
            try {
                int minBuf = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
                AudioTrack.Builder b = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setSampleRate(48000)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .build())
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(Math.max(minBuf * 2, 19200));
                if (Build.VERSION.SDK_INT >= 26) {
                    b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
                }
                AudioTrack built = b.build();
                if (closing.get() || closed.get()) {
                    try { built.release(); } catch (Throwable ignored) {}
                    return;
                }
                audioTrack = built;
                audioTrack.play();

                if (audioOutThread == null || !audioOutThread.isAlive()) {
                    audioOutThread = new Thread(this::audioJitterPlaybackLoop, "MS7-AudioOut");
                    audioOutThread.setPriority(Thread.MAX_PRIORITY);
                    audioOutThread.start();
                }
            } catch (Throwable t) {
                LimeLog.warning("AudioTrack init failed: " + t.getMessage());
            }
        }
    }

    private void audioJitterPlaybackLoop() {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (Throwable ignored) {}
        boolean primed = false;
        long expectedSeq = -1L;
        byte[] lastPcm = null;
        byte[] plcBuf = new byte[960];

        while (!closed.get()) {
            byte[] nextPcm = null;
            synchronized (audioLock) {
                try {
                    if (!primed) {
                        while (!closed.get() && audioJitterQueue.size() < 3) {
                            audioLock.wait(25);
                        }
                        if (closed.get()) break;
                        if (audioJitterQueue.isEmpty()) continue;
                        primed = true;
                        Map.Entry<Long, byte[]> first = audioJitterQueue.pollFirstEntry();
                        expectedSeq = first.getKey() + 1L;
                        nextPcm = first.getValue();
                    } else {
                        // Trim excess backlog (>60ms = 12 packets) to keep tight A/V sync
                        while (audioJitterQueue.size() > 12) {
                            Map.Entry<Long, byte[]> drop = audioJitterQueue.pollFirstEntry();
                            if (drop != null) expectedSeq = drop.getKey() + 1L;
                        }
                        if (audioJitterQueue.isEmpty()) {
                            audioLock.wait(8);
                        }
                        if (closed.get()) break;
                        if (!audioJitterQueue.isEmpty()) {
                            long firstKey = audioJitterQueue.firstKey();
                            if (firstKey <= expectedSeq) {
                                Map.Entry<Long, byte[]> e = audioJitterQueue.pollFirstEntry();
                                expectedSeq = e.getKey() + 1L;
                                nextPcm = e.getValue();
                            } else if (firstKey - expectedSeq <= 2 && audioJitterQueue.size() >= 2) {
                                // Missing 1-2 packets: emit smooth 5ms fade-out PLC frame (zero clicks/pops!)
                                expectedSeq++;
                                nextPcm = buildFadePlcFrame(lastPcm, plcBuf);
                            } else if (firstKey - expectedSeq > 2) {
                                Map.Entry<Long, byte[]> e = audioJitterQueue.pollFirstEntry();
                                expectedSeq = e.getKey() + 1L;
                                nextPcm = e.getValue();
                            } else {
                                // Wait briefly (up to 6ms) for out-of-order packet
                                audioLock.wait(6);
                                if (!audioJitterQueue.isEmpty()) {
                                    Map.Entry<Long, byte[]> e = audioJitterQueue.pollFirstEntry();
                                    expectedSeq = e.getKey() + 1L;
                                    nextPcm = e.getValue();
                                }
                            }
                        }
                    }
                } catch (InterruptedException e) {
                    break;
                }
            }

            if (nextPcm != null && nextPcm.length > 0 && audioEnabled && audioTrack != null) {
                lastPcm = nextPcm;
                try {
                    audioTrack.write(nextPcm, 0, nextPcm.length, AudioTrack.WRITE_BLOCKING);
                } catch (Throwable ignored) {}
            }
        }
    }

    private static byte[] buildFadePlcFrame(byte[] prev, byte[] out) {
        if (prev == null || prev.length < 4) {
            java.util.Arrays.fill(out, (byte) 0);
            return out;
        }
        int pairs = out.length / 4;
        int lastOff = prev.length - 4;
        int l = (short) ((prev[lastOff] & 0xFF) | ((prev[lastOff + 1] & 0xFF) << 8));
        int r = (short) ((prev[lastOff + 2] & 0xFF) | ((prev[lastOff + 3] & 0xFF) << 8));
        for (int i = 0; i < pairs; i++) {
            float g = 1f - ((float) i / pairs);
            short sl = (short) Math.round(l * g);
            short sr = (short) Math.round(r * g);
            int o = i * 4;
            out[o] = (byte) (sl & 0xFF);
            out[o + 1] = (byte) ((sl >>> 8) & 0xFF);
            out[o + 2] = (byte) (sr & 0xFF);
            out[o + 3] = (byte) ((sr >>> 8) & 0xFF);
        }
        return out;
    }

    private void auxDecoderInputLoop() {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY); } catch (Throwable ignored) {}
        while (!closed.get()) {
            ReadyFrame af;
            try {
                af = auxDecodeQueue.take();
            } catch (InterruptedException e) {
                break;
            }
            if (closed.get() || af == null || af.totalBytes <= 0 || reconfiguringCodecs) {
                recycleReadyFrame(af);
                continue;
            }
            try {
                if (!activeChroma444 || activeHdr10) {
                    continue;
                }
                if (!gotFirstAuxKeyFrame && !af.isKey) {
                    continue;
                }
                MediaCodec ad;
                synchronized (codecLock) { ad = this.auxChromaDecoder; }
                if (ad == null) continue;
                int inIdx = ad.dequeueInputBuffer(15000);
                if (inIdx >= 0) {
                    ByteBuffer buf = ad.getInputBuffer(inIdx);
                    if (buf != null) {
                        buf.clear();
                        if (buf.capacity() >= af.totalBytes) {
                            for (int i = 0; i < af.pktTotal; i++) {
                                buf.put(af.chunks[i], 0, af.chunkLens[i]);
                            }
                            gotFirstAuxKeyFrame = true;
                            ad.queueInputBuffer(inIdx, 0, af.totalBytes, af.ptsUs,
                                    af.isKey ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                        } else {
                            ad.queueInputBuffer(inIdx, 0, 0, af.ptsUs, 0);
                            gotFirstAuxKeyFrame = false;
                        }
                    }
                } else {
                    // Input buffer stayed busy: never skip a P-frame mid-GOP, cleanly wait for next Aux IDR!
                    gotFirstAuxKeyFrame = false;
                }
            } catch (Throwable ignored) {
                gotFirstAuxKeyFrame = false;
            } finally {
                recycleReadyFrame(af);
            }
        }
    }

    private void decoderInputLoop() {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) {}
        while (!closed.get()) {
            ReadyFrame rf;
            try {
                rf = decodeQueue.take();
            } catch (InterruptedException e) {
                break;
            }
            if (closed.get() || rf == null || rf.totalBytes <= 0) {
                recycleReadyFrame(rf);
                continue;
            }
            try {
                synchronized (feedLock) {
                    if (rf.isAux) {
                        continue;
                    }

                    // Live in-band codec / HDR10 / True Color 4:4:4 hot-swap without reconnecting!
                    String frameCodec = (rf.flags & UltraLinkProtocol.VIDEO_FLAG_CODEC_AV1) != 0 ? "av1"
                            : ((rf.flags & UltraLinkProtocol.VIDEO_FLAG_CODEC_HEVC) != 0 ? "hevc" : "h264");
                    boolean frameHdr = (rf.flags & UltraLinkProtocol.VIDEO_FLAG_HDR10) != 0;
                    boolean raw444 = (rf.flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_444) != 0;
                    if (!raw444) chroma444FallbackDisabled = false;
                    boolean frame444 = raw444 && !frameHdr && !chroma444FallbackDisabled && !"av1".equalsIgnoreCase(frameCodec);

                    boolean needResReconfig = pendingResolutionReconfig;
                    boolean codecChanged = !frameCodec.equalsIgnoreCase(activeCodecName);
                    boolean hdrChanged = (frameHdr != activeHdr10);
                    boolean chromaChanged = (frame444 != activeChroma444);

                    if (needResReconfig || codecChanged || hdrChanged || chromaChanged) {
                        // Never reconfigure Main decoder on a trailing pre-switch P-frame: wait for the new IDR!
                        if ((needResReconfig || codecChanged || hdrChanged) && !rf.isKey) {
                            gotFirstKeyFrame = false;
                            requestFastIdrThrottled();
                            continue;
                        }
                        pendingResolutionReconfig = false;
                        reconfigureDecodersHotLocked(frameCodec, activeStreamW, activeStreamH, activeStreamFps, frameHdr, frame444, needResReconfig);
                    }

                    if (!gotFirstKeyFrame) {
                        if (!rf.isKey) {
                            requestFastIdrThrottled();
                            continue;
                        }
                        gotFirstKeyFrame = true;
                    }

                    if (surfaceDetached) {
                        gotFirstKeyFrame = false;
                        continue;
                    }
                    MediaCodec dec;
                    synchronized (codecLock) { dec = this.videoDecoder; }
                    if (dec == null) {
                        gotFirstKeyFrame = false;
                        continue;
                    }
                    try {
                        int inIdx = dec.dequeueInputBuffer(20000);
                        if (inIdx >= 0) {
                            ByteBuffer buf = dec.getInputBuffer(inIdx);
                            if (buf != null) {
                                buf.clear();
                                if (buf.capacity() < rf.totalBytes) {
                                    dec.queueInputBuffer(inIdx, 0, 0, rf.ptsUs, 0);
                                    gotFirstKeyFrame = false;
                                    requestFastIdrThrottled();
                                    continue;
                                }
                                for (int i = 0; i < rf.pktTotal; i++) {
                                    buf.put(rf.chunks[i], 0, rf.chunkLens[i]);
                                }
                                int codecFlags = rf.isKey ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                                dec.queueInputBuffer(inIdx, 0, rf.totalBytes, rf.ptsUs, codecFlags);
                            } else {
                                gotFirstKeyFrame = false;
                                requestFastIdrThrottled();
                            }
                        } else {
                            // CRITICAL: NEVER silently drop a P-frame mid-GOP (causes massive macroblock mosaic!).
                            // Gate on the next clean IDR instead!
                            gotFirstKeyFrame = false;
                            requestFastIdrThrottled();
                        }
                    } catch (Throwable ignored) {
                        gotFirstKeyFrame = false;
                        requestFastIdrThrottled();
                    }
                }
            } finally {
                recycleReadyFrame(rf);
            }
        }
    }

    private void udpReceiveLoop() {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) {}
        byte[] rx = new byte[4096];
        DatagramPacket dp = new DatagramPacket(rx, rx.length);
        final TreeMap<Long, FrameAssembly> pending = new TreeMap<>();
        boolean[] awaitingKeyRef = new boolean[]{ false };
        boolean[] awaitingAuxKeyRef = new boolean[]{ true };
        try {
            WanDirectClient.UltraLinkSession initSess = this.session;
            if (initSess != null && !initSess.socket.isClosed()) {
                initSess.socket.setSoTimeout(16);
            }
        } catch (Throwable ignored) {}

        while (!closed.get()) {
            if (reconfigPendingFlush) {
                reconfigPendingFlush = false;
                for (FrameAssembly rfa : pending.values()) recycleAssembly(rfa);
                pending.clear();
                lastFedFrameId = -1L;
                lastFedAuxFrameId = -1L;
                awaitingKeyRef[0] = true;
                awaitingAuxKeyRef[0] = true;
            }
            WanDirectClient.UltraLinkSession sess = this.session;
            if (sess == null || sess.socket.isClosed()) break;
            try {
                sess.socket.receive(dp);
                byte[] pBuf = rx;
                int off = 0, len = dp.getLength();
                if (len >= 24 && UltraLinkProtocol.readInt32(pBuf, 0) == UltraLinkProtocol.MAGIC_RELAY) {
                    off = 20; len -= 20;
                }
                if (len < 8) continue;

                int outerMagic = UltraLinkProtocol.readInt32(pBuf, off);
                if (outerMagic == UltraLinkProtocol.MAGIC_SECURE) {
                    UltraLinkProtocol.SecureEnvelopeCipher c = this.cipher;
                    if (c == null) continue;
                    byte[] plain = c.decrypt(pBuf, off, len);
                    if (plain == null || plain.length < 8) continue;
                    pBuf = plain;
                    off = 0;
                    len = plain.length;
                } else if (encryptOutbound) {
                    // Block unencrypted downgrade packets once M7SE session is active
                    continue;
                }

                long nowMs = SystemClock.elapsedRealtime();
                lastRxMs = nowMs;
                int magic = UltraLinkProtocol.readInt32(pBuf, off);
                int cid = UltraLinkProtocol.readInt32(pBuf, off + 4);
                if (cid != connId) continue;

                switch (magic) {
                    case UltraLinkProtocol.MAGIC_REL_CTRL:
                        if (relChannel != null) relChannel.handleIncomingCtrl(pBuf, off, len);
                        break;

                    case UltraLinkProtocol.MAGIC_REL_ACK:
                        if (relChannel != null) relChannel.handleIncomingAck(pBuf, off, len);
                        break;

                    case UltraLinkProtocol.MAGIC_KA_ACK:
                        if (len >= 16) {
                            long sent = UltraLinkProtocol.readInt64(pBuf, off + 8);
                            if (sent > 0) {
                                long rtt = Math.max(1L, nowMs - sent);
                                lastRttMs = rtt;
                                if (relChannel != null) relChannel.updateRtt((int) rtt);
                                if (listener != null) listener.onRttMeasured(rtt);
                            }
                            if (listener != null && len >= 17) {
                                listener.onHostCursorVisibility(pBuf[off + 16] != 0);
                            }
                        }
                        break;

                    case UltraLinkProtocol.MAGIC_AUDIO:
                        if (audioEnabled && audioTrack != null && len > 21) {
                            long aSeq = UltraLinkProtocol.readUInt32(pBuf, off + 8);
                            byte[] pcmBytes;
                            if (pBuf[off + 20] == 0x01) {
                                int pLen = len - 21;
                                pcmBytes = new byte[pLen];
                                System.arraycopy(pBuf, off + 21, pcmBytes, 0, pLen);
                            } else {
                                short[] pcm = ImaAdpcmCodec.decodeStereoBlock(pBuf, off + 20, len - 20);
                                pcmBytes = new byte[pcm.length * 2];
                                for (int i = 0; i < pcm.length; i++) {
                                    pcmBytes[i * 2] = (byte) (pcm[i] & 0xFF);
                                    pcmBytes[i * 2 + 1] = (byte) ((pcm[i] >>> 8) & 0xFF);
                                }
                            }
                            if (pcmBytes.length > 0) {
                                synchronized (audioLock) {
                                    audioJitterQueue.put(aSeq, pcmBytes);
                                    audioLock.notifyAll();
                                }
                            }
                        }
                        break;

                    case UltraLinkProtocol.MAGIC_VIDEO:
                        if (len >= 29) {
                            rxVideoBytes.addAndGet(len);
                            long fid = UltraLinkProtocol.readUInt32(pBuf, off + 8);
                            long ptsUs = UltraLinkProtocol.readInt64(pBuf, off + 12);
                            int flags = pBuf[off + 20] & 0xFF;
                            boolean isAux = (flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;
                            int pktIdx = UltraLinkProtocol.readUInt16(pBuf, off + 21);
                            int pktTotal = UltraLinkProtocol.readUInt16(pBuf, off + 23);
                            int fecGroup = UltraLinkProtocol.readUInt16(pBuf, off + 25);
                            int pLen = UltraLinkProtocol.readUInt16(pBuf, off + 27);
                            if (pktTotal <= 0 || pktIdx >= pktTotal || pktTotal > UltraLinkProtocol.MAX_VIDEO_PACKETS_PER_FRAME || 29 + pLen > len) break;
                            long lastFed = isAux ? lastFedAuxFrameId : lastFedFrameId;
                            if (lastFed >= 0 && fid <= lastFed) {
                                if ((lastFed - fid) < 120L) break;
                                Iterator<Map.Entry<Long, FrameAssembly>> rstIt = pending.entrySet().iterator();
                                while (rstIt.hasNext()) {
                                    FrameAssembly rfa = rstIt.next().getValue();
                                    if (rfa.isAux == isAux) { recycleAssembly(rfa); rstIt.remove(); }
                                }
                                if (isAux) { lastFedAuxFrameId = -1L; awaitingAuxKeyRef[0] = true; }
                                else { lastFedFrameId = -1L; awaitingKeyRef[0] = true; }
                            }

                            long mapKey = (isAux ? (1L << 32) : 0L) | (fid & 0xFFFFFFFFL);
                            FrameAssembly fa = pending.get(mapKey);
                            if (fa == null) {
                                if (!isAux) {
                                    if (lastFedFrameId >= 0 && fid > lastFedFrameId + 1 && fid - lastFedFrameId <= 3
                                            && (nowMs - lastGapNackMs) >= Math.max(8L, lastRttMs / 2L)) {
                                        lastGapNackMs = nowMs;
                                        for (long mFid = lastFedFrameId + 1; mFid < fid; mFid++) {
                                            if (!pending.containsKey(mFid & 0xFFFFFFFFL)) {
                                                sendSinglePktNack(mFid, 0);
                                            }
                                        }
                                    }
                                    long nackInterval = (lastRttMs <= 12L) ? Math.max(4L, lastRttMs + 2L) : Math.max(12L, lastRttMs / 2L);
                                    for (FrameAssembly older : pending.values()) {
                                        if (older.isAux) continue;
                                        long olderGrace = older.fecGroup > 0 ? 5L : 0L;
                                        if (older.frameId < fid && older.gotCount < older.pktTotal
                                                && (nowMs - older.firstSeenMs) >= olderGrace
                                                && (nowMs - older.lastNackMs) >= nackInterval) {
                                            older.lastNackMs = nowMs;
                                            sendSelectiveNack(older);
                                        }
                                    }
                                }
                                fa = new FrameAssembly();
                                fa.frameId = fid;
                                fa.ptsUs = ptsUs;
                                fa.flags = flags;
                                fa.isKey = (flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
                                fa.isAux = isAux;
                                fa.pktTotal = pktTotal;
                                fa.fecGroup = fecGroup;
                                fa.chunks = new byte[pktTotal][];
                                fa.chunkLens = new int[pktTotal];
                                fa.firstSeenMs = nowMs;
                                pending.put(mapKey, fa);
                            }

                            if (fa.chunks[pktIdx] == null) {
                                byte[] slice = acquireVideoChunk(pLen);
                                System.arraycopy(pBuf, off + 29, slice, 0, pLen);
                                fa.chunks[pktIdx] = slice;
                                fa.chunkLens[pktIdx] = pLen;
                                fa.gotCount++;
                                if (pktIdx > fa.maxPktIdx) fa.maxPktIdx = pktIdx;

                                if (!fa.fecMap.isEmpty() || !fa.rsFecMap.isEmpty()) tryFecRecover(fa);

                                long graceMs = fa.fecGroup > 0 ? 4L : 0L;
                                if (!isAux && fa.gotCount < fa.pktTotal && (nowMs - fa.firstSeenMs) >= graceMs) {
                                    long nackInterval = (lastRttMs <= 12L) ? Math.max(5L, lastRttMs + 2L) : Math.max(12L, lastRttMs / 2L);
                                    int missGap = fa.maxPktIdx + 1 - fa.gotCount;
                                    boolean gap = fa.fecGroup == 0 ? (missGap >= 1) : (missGap >= 2);
                                    boolean atEnd = pktIdx == fa.pktTotal - 1;
                                    if ((atEnd || gap) && (nowMs - fa.lastNackMs) >= nackInterval) {
                                        fa.lastNackMs = nowMs;
                                        sendSelectiveNack(fa);
                                    }
                                }
                            }
                            drainPendingFrames(pending, awaitingKeyRef, awaitingAuxKeyRef, nowMs);
                        }
                        break;

                    case UltraLinkProtocol.MAGIC_RS_FEC:
                        if (len >= 22) {
                            long fid = UltraLinkProtocol.readUInt32(pBuf, off + 8);
                            int gStart = UltraLinkProtocol.readUInt16(pBuf, off + 12);
                            int gCount = UltraLinkProtocol.readUInt16(pBuf, off + 14);
                            int pIdx = pBuf[off + 16] & 0xFF;
                            boolean isAux = (pBuf[off + 18] & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;
                            int pLen = UltraLinkProtocol.readUInt16(pBuf, off + 20);
                            long mapKey = (isAux ? (1L << 32) : 0L) | (fid & 0xFFFFFFFFL);
                            FrameAssembly fa = pending.get(mapKey);
                            if (fa != null && 22 + pLen <= len) {
                                byte[] parity = new byte[pLen];
                                System.arraycopy(pBuf, off + 22, parity, 0, pLen);
                                RsFecEntry entry = fa.rsFecMap.get(gStart);
                                if (entry == null) {
                                    entry = new RsFecEntry(gCount);
                                    fa.rsFecMap.put(gStart, entry);
                                }
                                entry.shards.put(pIdx, parity);
                                tryFecRecover(fa);
                                drainPendingFrames(pending, awaitingKeyRef, awaitingAuxKeyRef, nowMs);
                            }
                        }
                        break;

                    case UltraLinkProtocol.MAGIC_FEC:
                        if (len >= 22) {
                            long fid = UltraLinkProtocol.readUInt32(pBuf, off + 8);
                            int gStart = UltraLinkProtocol.readUInt16(pBuf, off + 12);
                            int gCount = UltraLinkProtocol.readUInt16(pBuf, off + 14);
                            int pLen = UltraLinkProtocol.readUInt16(pBuf, off + 20);
                            FrameAssembly fa = pending.get(fid & 0xFFFFFFFFL);
                            if (fa != null && 22 + pLen <= len) {
                                byte[] parity = new byte[pLen];
                                System.arraycopy(pBuf, off + 22, parity, 0, pLen);
                                fa.fecMap.put(gStart, new FecEntry(gCount, parity));
                                tryFecRecover(fa);
                                drainPendingFrames(pending, awaitingKeyRef, awaitingAuxKeyRef, nowMs);
                            }
                        }
                        break;
                }
            } catch (java.net.SocketTimeoutException ignored) {
                long nowMs = SystemClock.elapsedRealtime();
                if (!pending.isEmpty()) {
                    drainPendingFrames(pending, awaitingKeyRef, awaitingAuxKeyRef, nowMs);
                }
                if (awaitingKeyRef[0]) {
                    requestFastIdrThrottled();
                }
                if (connected.get() && (nowMs - lastRxMs) > 6500) {
                    if (!closed.get() && listener != null) {
                        listener.onDisconnected(1, "网络中断或切换，心跳超时");
                    }
                    break;
                }
            } catch (Throwable t) {
                if (closed.get()) break;
            }
        }
    }

    private void drainPendingFrames(TreeMap<Long, FrameAssembly> pending, boolean[] awaitingKeyRef, boolean[] awaitingAuxKeyRef, long nowMs) {
        if (pending.isEmpty()) return;

        // 0. Strictly ordered Aux 4:4:4 chroma delivery: keyframe fast-jump + consecutive P-frames ONLY (ZERO orphaned P-frames!)
        Long bestAuxKeyFid = null;
        FrameAssembly bestAuxKey = null;
        for (Map.Entry<Long, FrameAssembly> e : pending.entrySet()) {
            FrameAssembly f = e.getValue();
            if (f.isAux && f.isKey && f.gotCount == f.pktTotal) {
                bestAuxKeyFid = e.getKey();
                bestAuxKey = f;
            }
        }
        if (bestAuxKey != null && bestAuxKeyFid != null) {
            Iterator<Map.Entry<Long, FrameAssembly>> it = pending.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, FrameAssembly> e = it.next();
                if (e.getValue().isAux && e.getKey() <= bestAuxKeyFid) {
                    if (e.getValue() != bestAuxKey) recycleAssembly(e.getValue());
                    it.remove();
                }
            }
            awaitingAuxKeyRef[0] = false;
            deliverCompletedFrame(bestAuxKey, awaitingKeyRef, awaitingAuxKeyRef);
        }

        if (!awaitingAuxKeyRef[0]) {
            while (!pending.isEmpty()) {
                Map.Entry<Long, FrameAssembly> firstAux = null;
                for (Map.Entry<Long, FrameAssembly> e : pending.entrySet()) {
                    if (e.getValue().isAux) { firstAux = e; break; }
                }
                if (firstAux == null) break;
                FrameAssembly afa = firstAux.getValue();
                if (lastFedAuxFrameId >= 0 && afa.frameId != lastFedAuxFrameId + 1) break;
                if (afa.gotCount != afa.pktTotal) break;
                pending.remove(firstAux.getKey());
                deliverCompletedFrame(afa, awaitingKeyRef, awaitingAuxKeyRef);
            }
        }

        FrameAssembly oldestAux = null;
        int auxCount = 0;
        for (FrameAssembly f : pending.values()) {
            if (f.isAux) {
                if (oldestAux == null) oldestAux = f;
                auxCount++;
            }
        }
        long auxMaxWait = (oldestAux != null && oldestAux.isKey)
                ? Math.min(260L, Math.max(140L, lastRttMs * 3L + 90L))
                : Math.min(140L, Math.max(60L, lastRttMs * 2L + 45L));
        if (oldestAux != null && ((nowMs - oldestAux.firstSeenMs) > auxMaxWait || auxCount > 12)) {
            Iterator<Map.Entry<Long, FrameAssembly>> it = pending.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, FrameAssembly> e = it.next();
                if (e.getValue().isAux) {
                    recycleAssembly(e.getValue());
                    it.remove();
                }
            }
            awaitingAuxKeyRef[0] = true;
        }

        // 1. Keyframe fast-jump on Main stream
        Long bestKeyFid = null;
        FrameAssembly bestKey = null;
        for (Map.Entry<Long, FrameAssembly> e : pending.entrySet()) {
            FrameAssembly f = e.getValue();
            if (!f.isAux && f.isKey && f.gotCount == f.pktTotal) {
                bestKeyFid = e.getKey();
                bestKey = f;
            }
        }
        if (bestKey != null && bestKeyFid != null) {
            Iterator<Map.Entry<Long, FrameAssembly>> it = pending.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, FrameAssembly> e = it.next();
                if (!e.getValue().isAux && e.getKey() <= bestKeyFid) {
                    if (e.getValue() != bestKey) recycleAssembly(e.getValue());
                    it.remove();
                }
            }
            awaitingKeyRef[0] = false;
            deliverCompletedFrame(bestKey, awaitingKeyRef, awaitingAuxKeyRef);
        }

        // 2. Strictly ordered delivery of consecutive Main frames
        if (!awaitingKeyRef[0]) {
            while (!pending.isEmpty()) {
                Map.Entry<Long, FrameAssembly> first = null;
                for (Map.Entry<Long, FrameAssembly> e : pending.entrySet()) {
                    if (!e.getValue().isAux) { first = e; break; }
                }
                if (first == null) break;
                FrameAssembly fa = first.getValue();
                if (lastFedFrameId >= 0 && fa.frameId != lastFedFrameId + 1) break;
                if (fa.gotCount != fa.pktTotal) break;
                pending.remove(first.getKey());
                deliverCompletedFrame(fa, awaitingKeyRef, awaitingAuxKeyRef);
            }
        }

        // 3. Generous Wi-Fi jitter / NACK recovery budget on Main stream (extra budget for large 2K/4K keyframes!)
        FrameAssembly oldestMain = null;
        int mainCount = 0;
        for (FrameAssembly f : pending.values()) {
            if (!f.isAux) {
                if (oldestMain == null) oldestMain = f;
                mainCount++;
            }
        }
        long maxWaitMs = (oldestMain != null && oldestMain.isKey)
                ? Math.min(340L, Math.max(180L, lastRttMs * 3L + 120L))
                : Math.min(160L, Math.max(70L, lastRttMs * 2L + 50L));
        if (oldestMain != null && ((nowMs - oldestMain.firstSeenMs) > maxWaitMs || mainCount > 30)) {
            Iterator<Map.Entry<Long, FrameAssembly>> it = pending.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, FrameAssembly> e = it.next();
                if (!e.getValue().isAux) {
                    recycleAssembly(e.getValue());
                    it.remove();
                }
            }
            awaitingKeyRef[0] = true;
            requestFastIdrThrottled();
        }
    }

    private void tryFecRecover(FrameAssembly fa) {
        if (!fa.rsFecMap.isEmpty()) {
            for (Map.Entry<Integer, RsFecEntry> e : fa.rsFecMap.entrySet()) {
                int gStart = e.getKey();
                int gCount = e.getValue().groupCount;
                if (gStart + gCount > fa.pktTotal) continue;
                int missCount = 0;
                for (int k = 0; k < gCount; k++) {
                    if (fa.chunks[gStart + k] == null) missCount++;
                }
                if (missCount > 0 && missCount <= e.getValue().shards.size()) {
                    byte[][] slice = new byte[gCount][];
                    int[] sliceLens = new int[gCount];
                    for (int k = 0; k < gCount; k++) {
                        slice[k] = fa.chunks[gStart + k];
                        sliceLens[k] = fa.chunkLens[gStart + k];
                    }
                    Map<Integer, byte[]> rec = UltraLinkProtocol.ReedSolomonFecCodec.recoverMissing(slice, sliceLens, e.getValue().shards);
                    if (rec != null) {
                        for (Map.Entry<Integer, byte[]> rk : rec.entrySet()) {
                            int idx = gStart + rk.getKey();
                            if (fa.chunks[idx] == null) {
                                byte[] rBytes = rk.getValue();
                                byte[] pooled = acquireVideoChunk(rBytes.length);
                                System.arraycopy(rBytes, 0, pooled, 0, rBytes.length);
                                fa.chunks[idx] = pooled;
                                fa.chunkLens[idx] = rBytes.length;
                                fa.gotCount++;
                                fecRecoveredCounter.incrementAndGet();
                            }
                        }
                    }
                }
            }
        }
        for (Map.Entry<Integer, FecEntry> e : fa.fecMap.entrySet()) {
            int gStart = e.getKey();
            int gCount = e.getValue().groupCount;
            if (gStart + gCount > fa.pktTotal) continue;
            int missing = -1, missCount = 0;
            for (int k = 0; k < gCount; k++) {
                if (fa.chunks[gStart + k] == null) {
                    missing = gStart + k;
                    missCount++;
                }
            }
            if (missCount == 1 && missing >= 0) {
                byte[][] slice = new byte[gCount][];
                int[] sliceLens = new int[gCount];
                for (int k = 0; k < gCount; k++) {
                    slice[k] = fa.chunks[gStart + k];
                    sliceLens[k] = fa.chunkLens[gStart + k];
                }
                byte[] dst = acquireVideoChunk(VIDEO_CHUNK_CAP);
                int recLen = UltraLinkProtocol.XorFecCodec.recoverMissingInto(slice, sliceLens, e.getValue().parity, dst);
                if (recLen >= 0) {
                    fa.chunks[missing] = dst;
                    fa.chunkLens[missing] = recLen;
                    fa.gotCount++;
                    fecRecoveredCounter.incrementAndGet();
                } else {
                    releaseVideoChunk(dst);
                }
            }
        }
    }

    private void deliverCompletedFrame(FrameAssembly fa, boolean[] awaitingKeyRef, boolean[] awaitingAuxKeyRef) {
        if (fa.isAux) {
            if (fa.isKey || fa.frameId > lastFedAuxFrameId) lastFedAuxFrameId = fa.frameId;
        } else {
            if (fa.isKey || fa.frameId > lastFedFrameId) lastFedFrameId = fa.frameId;
        }
        int total = 0;
        for (int i = 0; i < fa.pktTotal; i++) total += fa.chunkLens[i];
        if (total <= 0) {
            recycleAssembly(fa);
            return;
        }
        ReadyFrame rf = new ReadyFrame(fa.frameId, fa.ptsUs, fa.flags, fa.chunks, fa.chunkLens, fa.pktTotal, total);
        if (rf.isAux) {
            // Ordered Aux FIFO queue: drainPendingFrames already guarantees strictly consecutive P-frames after an Aux IDR!
            if (rf.isKey) {
                clearAuxQueueAndRecycle();
                if (!auxDecodeQueue.offer(rf)) {
                    recycleReadyFrame(rf);
                    if (awaitingAuxKeyRef != null) awaitingAuxKeyRef[0] = true;
                }
            } else if (!auxDecodeQueue.offer(rf)) {
                clearAuxQueueAndRecycle();
                recycleReadyFrame(rf);
                gotFirstAuxKeyFrame = false;
                if (awaitingAuxKeyRef != null) awaitingAuxKeyRef[0] = true;
            }
            return;
        }
        if (!decodeQueue.offer(rf)) {
            clearDecodeQueueAndRecycle();
            if (rf.isKey) {
                if (!decodeQueue.offer(rf)) recycleReadyFrame(rf);
            } else {
                recycleReadyFrame(rf);
                gotFirstKeyFrame = false;
                if (awaitingKeyRef != null) awaitingKeyRef[0] = true;
                requestFastIdrThrottled();
            }
        }
    }

    private void sendSinglePktNack(long frameId, int pktIdx) {
        if (session == null || closed.get()) return;
        byte[] pkt = new byte[16];
        UltraLinkProtocol.writeInt32(pkt, 0, UltraLinkProtocol.MAGIC_NACK);
        UltraLinkProtocol.writeInt32(pkt, 4, connId);
        UltraLinkProtocol.writeInt32(pkt, 8, (int) frameId);
        UltraLinkProtocol.writeUInt16(pkt, 12, 1);
        UltraLinkProtocol.writeUInt16(pkt, 14, pktIdx);
        sendProtected(pkt);
    }

    private void sendSelectiveNack(FrameAssembly fa) {
        if (session == null || closed.get()) return;
        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < fa.pktTotal && missing.size() < 24; i++) {
            if (fa.chunks[i] == null) missing.add(i);
        }
        if (missing.isEmpty()) return;
        byte[] pkt = new byte[14 + missing.size() * 2];
        UltraLinkProtocol.writeInt32(pkt, 0, UltraLinkProtocol.MAGIC_NACK);
        UltraLinkProtocol.writeInt32(pkt, 4, connId);
        UltraLinkProtocol.writeInt32(pkt, 8, (int) fa.frameId);
        UltraLinkProtocol.writeUInt16(pkt, 12, missing.size());
        for (int i = 0; i < missing.size(); i++) {
            UltraLinkProtocol.writeUInt16(pkt, 14 + i * 2, missing.get(i));
        }
        sendProtected(pkt);
    }

    private void requestFastIdrImmediate() {
        lastIdrRequestMs = SystemClock.elapsedRealtime();
        if (session != null && !closed.get()) {
            byte[] pkt = new byte[8];
            UltraLinkProtocol.writeInt32(pkt, 0, UltraLinkProtocol.MAGIC_IDR);
            UltraLinkProtocol.writeInt32(pkt, 4, connId);
            sendProtected(pkt);
        }
        if (relChannel != null && !closed.get()) {
            relChannel.sendMessage(UltraLinkProtocol.MSG_REQ_IDR, new byte[0]);
        }
    }

    private void requestFastIdrThrottled() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastIdrRequestMs < 350) return;
        lastIdrRequestMs = now;
        if (session != null && !closed.get()) {
            byte[] pkt = new byte[8];
            UltraLinkProtocol.writeInt32(pkt, 0, UltraLinkProtocol.MAGIC_IDR);
            UltraLinkProtocol.writeInt32(pkt, 4, connId);
            sendProtected(pkt);
        }
        if (relChannel != null && !closed.get() && !gotFirstKeyFrame) {
            relChannel.sendMessage(UltraLinkProtocol.MSG_REQ_IDR, new byte[0]);
        }
    }

    private void pumpAndKeepaliveLoop() {
        long lastKa = 0L;
        long lastBw = SystemClock.elapsedRealtime();
        while (!closed.get()) {
            try {
                Thread.sleep(10);
                if (relChannel != null) relChannel.pumpRetransmits();
                long now = SystemClock.elapsedRealtime();
                if (now - lastKa >= 250 && session != null) {
                    lastKa = now;
                    sendProtected(UltraLinkProtocol.buildKeepalivePacket(false, connId, now, (int) lastRttMs, need3dCursorProbe));
                }
                if (now - lastBw >= 1000) {
                    long dt = Math.max(1L, now - lastBw);
                    long bytes = rxVideoBytes.getAndSet(0L);
                    liveBitrateKbps = (int) ((bytes * 8L) / dt);
                    lastBw = now;
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable ignored) {}
        }
    }

    // ==================== SPLIT INPUT API (UNRELIABLE MOVE + RELIABLE CLICK/KEY) ====================

    private void sendUnreliableInput(final byte[] payload) {
        if (closing.get() || closed.get() || session == null) return;
        try {
            inputExec.execute(() -> {
                if (session == null || closing.get() || closed.get()) return;
                byte[] pkt = new byte[12 + payload.length];
                UltraLinkProtocol.writeInt32(pkt, 0, UltraLinkProtocol.MAGIC_INPUT);
                UltraLinkProtocol.writeInt32(pkt, 4, connId);
                UltraLinkProtocol.writeInt32(pkt, 8, inputSeq.getAndIncrement());
                System.arraycopy(payload, 0, pkt, 12, payload.length);
                sendProtected(pkt);
            });
        } catch (RejectedExecutionException ignored) {}
    }

    private void sendReliableInput(final byte[] payload) {
        if (closing.get() || closed.get() || relChannel == null) return;
        try {
            inputExec.execute(() -> {
                if (relChannel != null && !closing.get() && !closed.get()) {
                    relChannel.sendMessage(UltraLinkProtocol.MSG_INPUT_REL, payload);
                }
            });
        } catch (RejectedExecutionException ignored) {}
    }

    public void sendMousePosition(short x, short y, short refW, short refH) {
        byte[] p = new byte[9];
        p[0] = IN_ABS_MOUSE;
        p[1] = (byte) ((x >>> 8) & 0xFF); p[2] = (byte) (x & 0xFF);
        p[3] = (byte) ((y >>> 8) & 0xFF); p[4] = (byte) (y & 0xFF);
        p[5] = (byte) ((refW >>> 8) & 0xFF); p[6] = (byte) (refW & 0xFF);
        p[7] = (byte) ((refH >>> 8) & 0xFF); p[8] = (byte) (refH & 0xFF);
        sendUnreliableInput(p);
    }

    public void sendMouseMove(short dx, short dy) {
        byte[] p = new byte[5];
        p[0] = IN_REL_MOUSE;
        p[1] = (byte) ((dx >>> 8) & 0xFF); p[2] = (byte) (dx & 0xFF);
        p[3] = (byte) ((dy >>> 8) & 0xFF); p[4] = (byte) (dy & 0xFF);
        sendUnreliableInput(p);
    }

    public void sendTrackpadMove(short dx, short dy) {
        byte[] p = new byte[5];
        p[0] = IN_TRACKPAD_MOVE;
        p[1] = (byte) ((dx >>> 8) & 0xFF); p[2] = (byte) (dx & 0xFF);
        p[3] = (byte) ((dy >>> 8) & 0xFF); p[4] = (byte) (dy & 0xFF);
        sendUnreliableInput(p);
    }

    public void sendMouseButton(boolean down, byte button) {
        sendReliableInput(new byte[]{ IN_MOUSE_BTN, button, (byte) (down ? 1 : 0) });
    }

    public void sendMouseScroll(short dy) {
        sendMouseScroll(dy, (short) 0);
    }

    public void sendMouseScroll(short dy, short dx) {
        byte[] p = new byte[5];
        p[0] = IN_MOUSE_SCROLL;
        p[1] = (byte) ((dy >>> 8) & 0xFF); p[2] = (byte) (dy & 0xFF);
        p[3] = (byte) ((dx >>> 8) & 0xFF); p[4] = (byte) (dx & 0xFF);
        sendUnreliableInput(p);
    }

    public void sendTrackpadGesture(byte action, short param1, byte param2) {
        byte[] p = new byte[5];
        p[0] = IN_TRACKPAD_GESTURE;
        p[1] = action;
        p[2] = (byte) ((param1 >>> 8) & 0xFF);
        p[3] = (byte) (param1 & 0xFF);
        p[4] = param2;
        if (action == 2) sendUnreliableInput(p);
        else sendReliableInput(p);
    }

    public void sendKeyboard(short vkCode, boolean down) {
        sendReliableInput(new byte[]{
                IN_KEY,
                (byte) ((vkCode >>> 8) & 0xFF),
                (byte) (vkCode & 0xFF),
                (byte) (down ? 1 : 0)
        });
    }

    public void sendUnicodeText(String text) {
        if (text == null || text.isEmpty()) return;
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[1 + utf8.length];
        p[0] = IN_UNICODE;
        System.arraycopy(utf8, 0, p, 1, utf8.length);
        sendReliableInput(p);
    }

    public void sendTouchEvent(byte eventType, int pointerId, float nx, float ny, float pressure) {
        int ux = Math.max(0, Math.min(65535, Math.round(nx * 65535f)));
        int uy = Math.max(0, Math.min(65535, Math.round(ny * 65535f)));
        int up = Math.max(1, Math.min(1024, Math.round((pressure > 0.01f ? pressure : 0.7f) * 1024f)));
        byte[] p = new byte[12];
        p[0] = IN_TOUCH;
        p[1] = eventType;
        UltraLinkProtocol.writeInt32(p, 2, pointerId);
        UltraLinkProtocol.writeUInt16(p, 6, ux);
        UltraLinkProtocol.writeUInt16(p, 8, uy);
        UltraLinkProtocol.writeUInt16(p, 10, up);
        // 0x03 = LI_TOUCH_EVENT_MOVE, 0x00 = HOVER -> unreliable zero-HOL; DOWN (0x01) & UP (0x02) & CANCEL (0x04/0x07) MUST be reliable!
        if (eventType == 0x03 || eventType == 0x00) sendUnreliableInput(p);
        else sendReliableInput(p);
    }

    public void sendReleaseAll() {
        sendReliableInput(new byte[]{ IN_RELEASE_ALL });
    }

    private static void joinQuietly(Thread t, long timeoutMs) {
        if (t == null || t == Thread.currentThread()) return;
        try { t.join(timeoutMs); } catch (Throwable ignored) {}
    }

    public void stop() {
        if (!closing.compareAndSet(false, true)) return;
        // Send MSG_CLOSE BEFORE flipping closed=true so ReliableUdpChannel actually flushes it on the wire!
        try {
            if (relChannel != null) relChannel.sendMessage(UltraLinkProtocol.MSG_CLOSE, new byte[0]);
            Thread.sleep(20);
        } catch (Throwable ignored) {}

        closed.set(true);
        connected.set(false);
        try { kexLatch.countDown(); } catch (Throwable ignored) {}
        try { welcomeLatch.countDown(); } catch (Throwable ignored) {}
        for (CountDownLatch l : rpcLatches.values()) {
            try { l.countDown(); } catch (Throwable ignored) {}
        }
        rpcLatches.clear();

        try { inputExec.shutdownNow(); } catch (Throwable ignored) {}
        clearDecodeQueueAndRecycle();
        clearAuxQueueAndRecycle();
        videoChunkPool.clear();
        videoChunkPoolCount.set(0);

        Thread[] workers = new Thread[]{
                decoderInputThread, auxInputThread, decoderDrainThread, auxDrainThread,
                udpReadThread, pumpThread, audioOutThread
        };
        for (Thread t : workers) {
            if (t != null) {
                try { t.interrupt(); } catch (Throwable ignored) {}
            }
        }
        synchronized (audioLock) {
            audioJitterQueue.clear();
            audioLock.notifyAll();
        }
        try { if (session != null) session.close(); } catch (Throwable ignored) {}

        // Join decoder & audio threads briefly BEFORE releasing native MediaCodec/EGL/AudioTrack handles
        joinQuietly(decoderInputThread, 350);
        joinQuietly(decoderDrainThread, 350);
        joinQuietly(auxInputThread, 250);
        joinQuietly(auxDrainThread, 250);
        joinQuietly(audioOutThread, 300);

        synchronized (codecLock) {
            if (videoDecoder != null) {
                try { videoDecoder.stop(); } catch (Throwable ignored) {}
                try { videoDecoder.release(); } catch (Throwable ignored) {}
                videoDecoder = null;
                mainDecoderAdaptive = false;
            }
            if (auxChromaDecoder != null) {
                try { auxChromaDecoder.stop(); } catch (Throwable ignored) {}
                try { auxChromaDecoder.release(); } catch (Throwable ignored) {}
                auxChromaDecoder = null;
            }
            if (trueColorRenderer != null) {
                try { trueColorRenderer.release(); } catch (Throwable ignored) {}
                trueColorRenderer = null;
            }
        }
        synchronized (audioInitLock) {
            AudioTrack at = this.audioTrack;
            this.audioTrack = null;
            if (at != null) {
                try { at.stop(); } catch (Throwable ignored) {}
                try { at.release(); } catch (Throwable ignored) {}
            }
        }
    }
}
