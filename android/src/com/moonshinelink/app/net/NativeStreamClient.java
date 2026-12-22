package com.moonshinelink.app.net;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Process;
import android.view.Surface;

import com.limelight.LimeLog;

import org.json.JSONObject;

import java.io.IOException;
import java.net.DatagramPacket;
import java.nio.ByteBuffer;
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
        default void onAuthTokenReceived(String authToken) {}
        void onFrameDecoded();
        void onRttMeasured(long rttMs);
        default void onHostCursorVisibility(boolean visible) {}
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
        boolean isKey;
        int pktTotal;
        int fecGroup;
        byte[][] chunks;
        int[] chunkLens;
        int gotCount;
        int maxPktIdx = -1;
        final Map<Integer, FecEntry> fecMap = new HashMap<>();
        long firstSeenMs;
        long lastNackMs;
    }

    private static final class ReadyFrame {
        final long frameId;
        final long ptsUs;
        final boolean isKey;
        final byte[][] chunks;
        final int[] chunkLens;
        final int pktTotal;
        final int totalBytes;
        ReadyFrame(long frameId, long ptsUs, boolean isKey, byte[][] chunks, int[] chunkLens, int pktTotal, int totalBytes) {
            this.frameId = frameId;
            this.ptsUs = ptsUs;
            this.isKey = isKey;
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

    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final Object codecLock = new Object();
    private final Object feedLock = new Object();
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
    private volatile String authToken = "";
    private volatile boolean audioEnabled = true;
    private volatile boolean need3dCursorProbe = false;
    private volatile boolean gotFirstKeyFrame = false;
    private volatile long lastFedFrameId = -1L;
    private volatile long lastIdrRequestMs = 0L;
    private volatile long lastRttMs = 15L;
    private volatile long lastRxMs = System.currentTimeMillis();
    private final AtomicInteger fecRecoveredCounter = new AtomicInteger(0);
    private final AtomicLong rxVideoBytes = new AtomicLong(0L);
    private volatile int liveBitrateKbps = 0;

    private MediaCodec videoDecoder;
    private AudioTrack audioTrack;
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
    private Thread udpReadThread;
    private Thread pumpThread;
    private Thread decoderInputThread;
    private Thread decoderDrainThread;
    private Listener listener;

    private final CountDownLatch welcomeLatch = new CountDownLatch(1);
    private final AtomicReference<JSONObject> welcomeRef = new AtomicReference<>(null);

    public boolean isConnected() {
        return connected.get() && !closed.get();
    }

    public int getFecRecoveredCount() {
        return fecRecoveredCounter.get();
    }

    public int getLiveBitrateKbps() {
        return liveBitrateKbps;
    }

    public void setAudioEnabled(boolean enabled) {
        this.audioEnabled = enabled;
    }

    public void setNeed3dCursorProbe(final boolean need) {
        if (this.need3dCursorProbe == need) return;
        this.need3dCursorProbe = need;
        final WanDirectClient.UltraLinkSession s = this.session;
        if (s != null && !closed.get()) {
            inputExec.execute(() -> {
                try {
                    s.send(UltraLinkProtocol.buildKeepalivePacket(false, connId, System.currentTimeMillis(), (int) lastRttMs, need));
                } catch (Throwable ignored) {}
            });
        }
    }

    /**
     * Attaches the punched UltraLink v7 UDP session & starts background RX/pump loops so
     * WAN RPC calls (e.g. prepare-display) can run BEFORE sending HELLO!
     */
    public void attachSession(WanDirectClient.UltraLinkSession udpSession, String auth) {
        this.session = udpSession;
        this.authToken = auth != null ? auth : "";
        this.lastRttMs = Math.max(1, udpSession.initialRttMs);
        this.lastRxMs = System.currentTimeMillis();

        this.relChannel = new UltraLinkProtocol.ReliableUdpChannel(connId, udpSession::send, this::onReliableMessage);
        this.relChannel.updateRtt((int) lastRttMs);

        udpReadThread = new Thread(this::udpReceiveLoop, "MS7-UdpRx");
        udpReadThread.setPriority(Thread.MAX_PRIORITY);
        udpReadThread.start();

        pumpThread = new Thread(this::pumpAndKeepaliveLoop, "MS7-Pump");
        pumpThread.start();
    }

    public RpcResult callRpc(String path, JSONObject bodyObj, int timeoutMs) {
        UltraLinkProtocol.ReliableUdpChannel rel = this.relChannel;
        if (rel == null || closed.get()) return null;
        int id = nextRpcId.getAndIncrement();
        CountDownLatch latch = new CountDownLatch(1);
        rpcLatches.put(id, latch);
        try {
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
                return rpcResults.remove(id);
            }
        } catch (Throwable ignored) {
        } finally {
            rpcLatches.remove(id);
            rpcResults.remove(id);
        }
        return null;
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

        this.listener = listener;
        this.audioEnabled = audio;
        WanDirectClient.UltraLinkSession sess = this.session;
        UltraLinkProtocol.ReliableUdpChannel rel = this.relChannel;
        if (sess == null || rel == null) {
            throw new IllegalStateException("UltraLink v7 会话未初始化");
        }

        if (listener != null) {
            listener.onStatus("正在握手 UltraLink v7 (" + sess.routeTag + " · " + width + "×" + height + " @" + fps + "Hz)...");
        }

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
        hello.put("codec", preferHevc ? "hevc" : "h264");
        hello.put("isWan", sess.isWan);
        hello.put("audio", audio);
        rel.sendMessage(UltraLinkProtocol.MSG_HELLO, hello.toString().getBytes(StandardCharsets.UTF_8));

        if (!welcomeLatch.await(7000, TimeUnit.MILLISECONDS) || welcomeRef.get() == null) {
            throw new IOException("握手超时，请检查电脑端防火墙是否放行 UDP 47996");
        }
        JSONObject welcome = welcomeRef.get();
        if (!welcome.optBoolean("ok", false)) {
            throw new IOException(welcome.optString("error", "身份认证失败"));
        }

        int negW = welcome.optInt("width", width);
        int negH = welcome.optInt("height", height);
        int negFps = welcome.optInt("fps", fps);
        String negCodec = welcome.optString("codec", preferHevc ? "hevc" : "h264");
        String encoder = welcome.optString("encoder", "硬件编码");
        String handoverToken = welcome.optString("authToken", "");
        if (!handoverToken.isEmpty()) {
            this.authToken = handoverToken;
            if (listener != null) listener.onAuthTokenReceived(handoverToken);
        }

        initVideoDecoder(negCodec, negW, negH, negFps, surface);
        if (audio) initAudioTrack();

        connected.set(true);
        if (listener != null) listener.onConnected(negW, negH, negFps, negCodec, encoder);
    }

    public void sendReconfig(int width, int height, int fps, int bitrateKbps) {
        UltraLinkProtocol.ReliableUdpChannel rel = this.relChannel;
        if (rel == null || closed.get()) return;
        try {
            JSONObject j = new JSONObject();
            j.put("width", width);
            j.put("height", height);
            j.put("fps", fps);
            j.put("bitrateKbps", bitrateKbps);
            rel.sendMessage(UltraLinkProtocol.MSG_RECONFIG, j.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    private void onReliableMessage(byte msgType, byte[] data) {
        if (msgType == UltraLinkProtocol.MSG_WELCOME) {
            try {
                welcomeRef.set(new JSONObject(new String(data, StandardCharsets.UTF_8)));
                welcomeLatch.countDown();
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

    private void initVideoDecoder(String codecName, int width, int height, int fps, Surface surface) throws IOException {
        String mime = "hevc".equalsIgnoreCase(codecName) ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
        MediaCodec dec = MediaCodec.createDecoderByType(mime);
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, width, height);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        fmt.setInteger(MediaFormat.KEY_OPERATING_RATE, Math.max(fps, 60));
        fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(width * height * 2, 4 * 1024 * 1024));
        if (Build.VERSION.SDK_INT >= 30) {
            fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
        // Vendor instant-output low-latency decoder hints (Qualcomm Snapdragon / MediaTek Dimensity / Exynos)
        fmt.setInteger("vendor.qti-ext-dec-low-latency.enable", 1);
        fmt.setInteger("vendor.low-latency.enable", 1);
        fmt.setInteger("low-latency", 1);
        try {
            dec.configure(fmt, surface, null, 0);
        } catch (Throwable fallbackErr) {
            MediaFormat safeFmt = MediaFormat.createVideoFormat(mime, width, height);
            safeFmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            safeFmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
            safeFmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(width * height, 2 * 1024 * 1024));
            if (Build.VERSION.SDK_INT >= 30) {
                safeFmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            }
            dec.reset();
            dec.configure(safeFmt, surface, null, 0);
        }
        dec.start();
        synchronized (codecLock) {
            this.videoDecoder = dec;
        }

        // Dedicated zero-copy MediaCodec input feeder so MS7-UdpRx NEVER blocks on dequeueInputBuffer!
        decoderInputThread = new Thread(this::decoderInputLoop, "MS7-CodecIn");
        decoderInputThread.setPriority(Thread.MAX_PRIORITY);
        decoderInputThread.start();

        // Smooth Low-Latency Surface Drain: render 1-2 burst frames cleanly on VSync, only drop stale frames if >=3 queued!
        decoderDrainThread = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) {}
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int[] readyIdx = new int[16];
            while (!closed.get()) {
                MediaCodec d;
                synchronized (codecLock) { d = this.videoDecoder; }
                if (d == null) break;
                try {
                    int first = d.dequeueOutputBuffer(info, 4000);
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
                                if (listener != null) listener.onFrameDecoded();
                            }
                        } else {
                            // True decoder backlog (>=3 frames): drop stale intermediate frames, keep freshest!
                            for (int i = 0; i < count - 1; i++) {
                                d.releaseOutputBuffer(readyIdx[i], false);
                            }
                            d.releaseOutputBuffer(readyIdx[count - 1], true);
                            if (listener != null) listener.onFrameDecoded();
                        }
                    }
                } catch (Throwable ignored) {
                    if (closed.get()) break;
                }
            }
        }, "MS7-CodecOut");
        decoderDrainThread.setPriority(Thread.MAX_PRIORITY);
        decoderDrainThread.start();
    }

    private void initAudioTrack() {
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
            audioTrack = b.build();
            audioTrack.play();

            audioOutThread = new Thread(this::audioJitterPlaybackLoop, "MS7-AudioOut");
            audioOutThread.setPriority(Thread.MAX_PRIORITY);
            audioOutThread.start();
        } catch (Throwable t) {
            LimeLog.warning("AudioTrack init failed: " + t.getMessage());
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
                    if (!gotFirstKeyFrame) {
                        if (!rf.isKey) {
                            requestFastIdrThrottled();
                            continue;
                        }
                        gotFirstKeyFrame = true;
                    }
                    MediaCodec dec;
                    synchronized (codecLock) { dec = this.videoDecoder; }
                    if (dec == null) continue;
                    try {
                        int inIdx = dec.dequeueInputBuffer(8000);
                        if (inIdx >= 0) {
                            ByteBuffer buf = dec.getInputBuffer(inIdx);
                            if (buf != null) {
                                buf.clear();
                                if (buf.capacity() < rf.totalBytes) {
                                    dec.queueInputBuffer(inIdx, 0, 0, rf.ptsUs, 0);
                                    requestFastIdrThrottled();
                                    continue;
                                }
                                for (int i = 0; i < rf.pktTotal; i++) {
                                    buf.put(rf.chunks[i], 0, rf.chunkLens[i]);
                                }
                                int codecFlags = rf.isKey ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                                dec.queueInputBuffer(inIdx, 0, rf.totalBytes, rf.ptsUs, codecFlags);
                            }
                        }
                    } catch (Throwable ignored) {}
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
        try {
            WanDirectClient.UltraLinkSession initSess = this.session;
            if (initSess != null && !initSess.socket.isClosed()) {
                initSess.socket.setSoTimeout(16);
            }
        } catch (Throwable ignored) {}

        while (!closed.get()) {
            WanDirectClient.UltraLinkSession sess = this.session;
            if (sess == null || sess.socket.isClosed()) break;
            try {
                sess.socket.receive(dp);
                int off = 0, len = dp.getLength();
                if (len >= 24 && UltraLinkProtocol.readInt32(rx, 0) == UltraLinkProtocol.MAGIC_RELAY) {
                    off = 20; len -= 20;
                }
                if (len < 8) continue;

                long nowMs = System.currentTimeMillis();
                lastRxMs = nowMs;
                int magic = UltraLinkProtocol.readInt32(rx, off);
                int cid = UltraLinkProtocol.readInt32(rx, off + 4);
                if (cid != connId) continue;

                switch (magic) {
                    case UltraLinkProtocol.MAGIC_REL_CTRL:
                        if (relChannel != null) relChannel.handleIncomingCtrl(rx, off, len);
                        break;

                    case UltraLinkProtocol.MAGIC_REL_ACK:
                        if (relChannel != null) relChannel.handleIncomingAck(rx, off, len);
                        break;

                    case UltraLinkProtocol.MAGIC_KA_ACK:
                        if (len >= 16) {
                            long sent = UltraLinkProtocol.readInt64(rx, off + 8);
                            if (sent > 0) {
                                long rtt = Math.max(1L, nowMs - sent);
                                lastRttMs = rtt;
                                if (relChannel != null) relChannel.updateRtt((int) rtt);
                                if (listener != null) listener.onRttMeasured(rtt);
                            }
                            if (listener != null && len >= 17) {
                                listener.onHostCursorVisibility(rx[off + 16] != 0);
                            }
                        }
                        break;

                    case UltraLinkProtocol.MAGIC_AUDIO:
                        if (audioEnabled && audioTrack != null && len > 21) {
                            long aSeq = UltraLinkProtocol.readUInt32(rx, off + 8);
                            byte[] pcmBytes;
                            if (rx[off + 20] == 0x01) {
                                // Hi-Fi 48kHz 16-bit LE stereo lossless PCM
                                int pLen = len - 21;
                                pcmBytes = new byte[pLen];
                                System.arraycopy(rx, off + 21, pcmBytes, 0, pLen);
                            } else {
                                // Legacy IMA-ADPCM fallback
                                short[] pcm = ImaAdpcmCodec.decodeStereoBlock(rx, off + 20, len - 20);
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
                            long fid = UltraLinkProtocol.readUInt32(rx, off + 8);
                            long ptsUs = UltraLinkProtocol.readInt64(rx, off + 12);
                            int flags = rx[off + 20] & 0xFF;
                            int pktIdx = UltraLinkProtocol.readUInt16(rx, off + 21);
                            int pktTotal = UltraLinkProtocol.readUInt16(rx, off + 23);
                            int fecGroup = UltraLinkProtocol.readUInt16(rx, off + 25);
                            int pLen = UltraLinkProtocol.readUInt16(rx, off + 27);
                            if (pktTotal <= 0 || pktIdx >= pktTotal || pktTotal > 1200 || 29 + pLen > len) break;
                            if (lastFedFrameId >= 0 && fid <= lastFedFrameId) break;

                            FrameAssembly fa = pending.get(fid);
                            if (fa == null) {
                                // 0ms instant NACK when FEC=0 (LAN), 5ms grace when FEC>0 (WAN) so trailing XOR-FEC heals single drops!
                                long nackInterval = (lastRttMs <= 12L) ? Math.max(4L, lastRttMs + 2L) : Math.max(12L, lastRttMs / 2L);
                                for (FrameAssembly older : pending.values()) {
                                    long olderGrace = older.fecGroup > 0 ? 5L : 0L;
                                    if (older.frameId < fid && older.gotCount < older.pktTotal
                                            && (nowMs - older.firstSeenMs) >= olderGrace
                                            && (nowMs - older.lastNackMs) >= nackInterval) {
                                        older.lastNackMs = nowMs;
                                        sendSelectiveNack(older);
                                    }
                                }
                                fa = new FrameAssembly();
                                fa.frameId = fid;
                                fa.ptsUs = ptsUs;
                                fa.isKey = (flags & 1) != 0;
                                fa.pktTotal = pktTotal;
                                fa.fecGroup = fecGroup;
                                fa.chunks = new byte[pktTotal][];
                                fa.chunkLens = new int[pktTotal];
                                fa.firstSeenMs = nowMs;
                                pending.put(fid, fa);
                            }

                            if (fa.chunks[pktIdx] == null) {
                                byte[] slice = acquireVideoChunk(pLen);
                                System.arraycopy(rx, off + 29, slice, 0, pLen);
                                fa.chunks[pktIdx] = slice;
                                fa.chunkLens[pktIdx] = pLen;
                                fa.gotCount++;
                                if (pktIdx > fa.maxPktIdx) fa.maxPktIdx = pktIdx;

                                if (!fa.fecMap.isEmpty()) tryFecRecover(fa);

                                long graceMs = fa.fecGroup > 0 ? 4L : 0L;
                                if (fa.gotCount < fa.pktTotal && (nowMs - fa.firstSeenMs) >= graceMs) {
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
                            drainPendingFrames(pending, awaitingKeyRef, nowMs);
                        }
                        break;

                    case UltraLinkProtocol.MAGIC_FEC:
                        if (len >= 22) {
                            long fid = UltraLinkProtocol.readUInt32(rx, off + 8);
                            int gStart = UltraLinkProtocol.readUInt16(rx, off + 12);
                            int gCount = UltraLinkProtocol.readUInt16(rx, off + 14);
                            int pLen = UltraLinkProtocol.readUInt16(rx, off + 20);
                            FrameAssembly fa = pending.get(fid);
                            if (fa != null && 22 + pLen <= len) {
                                byte[] parity = new byte[pLen];
                                System.arraycopy(rx, off + 22, parity, 0, pLen);
                                fa.fecMap.put(gStart, new FecEntry(gCount, parity));
                                tryFecRecover(fa);
                                drainPendingFrames(pending, awaitingKeyRef, nowMs);
                            }
                        }
                        break;
                }
            } catch (java.net.SocketTimeoutException ignored) {
                long nowMs = System.currentTimeMillis();
                if (!pending.isEmpty()) {
                    drainPendingFrames(pending, awaitingKeyRef, nowMs);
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

    private void drainPendingFrames(TreeMap<Long, FrameAssembly> pending, boolean[] awaitingKeyRef, long nowMs) {
        if (pending.isEmpty()) return;

        // 1. Keyframe fast-jump: if a newer complete IDR is ready, jump directly to it!
        Long bestKeyFid = null;
        FrameAssembly bestKey = null;
        for (Map.Entry<Long, FrameAssembly> e : pending.entrySet()) {
            FrameAssembly f = e.getValue();
            if (f.isKey && f.gotCount == f.pktTotal) {
                bestKeyFid = e.getKey();
                bestKey = f;
            }
        }
        if (bestKey != null && bestKeyFid != null) {
            Iterator<Map.Entry<Long, FrameAssembly>> it = pending.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, FrameAssembly> e = it.next();
                if (e.getKey() <= bestKeyFid) {
                    if (e.getValue() != bestKey) recycleAssembly(e.getValue());
                    it.remove();
                }
            }
            awaitingKeyRef[0] = false;
            deliverCompletedFrame(bestKey, awaitingKeyRef);
        }

        // 2. Strictly ordered delivery of consecutive completed frames (zero reference corruption!)
        if (!awaitingKeyRef[0]) {
            while (!pending.isEmpty()) {
                Map.Entry<Long, FrameAssembly> first = pending.firstEntry();
                if (first == null) break;
                long fid = first.getKey();
                FrameAssembly fa = first.getValue();
                if (lastFedFrameId >= 0 && fid != lastFedFrameId + 1) break;
                if (fa.gotCount != fa.pktTotal) break;
                pending.pollFirstEntry();
                deliverCompletedFrame(fa, awaitingKeyRef);
            }
        }

        // 3. Generous Wi-Fi jitter / NACK recovery budget: prevents false IDR freezes on transient 30-50ms Wi-Fi spikes!
        if (!pending.isEmpty()) {
            Map.Entry<Long, FrameAssembly> oldest = pending.firstEntry();
            long maxWaitMs = Math.min(140L, Math.max(60L, lastRttMs * 2L + 45L));
            if (oldest != null && ((nowMs - oldest.getValue().firstSeenMs) > maxWaitMs || pending.size() > 30)) {
                for (FrameAssembly staleFa : pending.values()) recycleAssembly(staleFa);
                pending.clear();
                awaitingKeyRef[0] = true;
                requestFastIdrThrottled();
            }
        }
    }

    private void tryFecRecover(FrameAssembly fa) {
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

    private void deliverCompletedFrame(FrameAssembly fa, boolean[] awaitingKeyRef) {
        if (fa.isKey || fa.frameId > lastFedFrameId) {
            lastFedFrameId = fa.frameId;
        }
        int total = 0;
        for (int i = 0; i < fa.pktTotal; i++) total += fa.chunkLens[i];
        if (total <= 0) {
            recycleAssembly(fa);
            return;
        }
        ReadyFrame rf = new ReadyFrame(fa.frameId, fa.ptsUs, fa.isKey, fa.chunks, fa.chunkLens, fa.pktTotal, total);
        if (!decodeQueue.offer(rf)) {
            clearDecodeQueueAndRecycle();
            if (rf.isKey) {
                if (!decodeQueue.offer(rf)) recycleReadyFrame(rf);
            } else {
                recycleReadyFrame(rf);
                // Mark awaiting clean IDR so we NEVER feed orphaned P-frames with broken reference frames to MediaCodec!
                if (awaitingKeyRef != null) awaitingKeyRef[0] = true;
                requestFastIdrThrottled();
            }
        }
    }

    private void sendSelectiveNack(FrameAssembly fa) {
        WanDirectClient.UltraLinkSession sess = this.session;
        if (sess == null || closed.get()) return;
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
        sess.send(pkt);
    }

    private void requestFastIdrThrottled() {
        long now = System.currentTimeMillis();
        if (now - lastIdrRequestMs < 350) return;
        lastIdrRequestMs = now;
        WanDirectClient.UltraLinkSession sess = this.session;
        if (sess != null && !closed.get()) {
            byte[] pkt = new byte[8];
            UltraLinkProtocol.writeInt32(pkt, 0, UltraLinkProtocol.MAGIC_IDR);
            UltraLinkProtocol.writeInt32(pkt, 4, connId);
            sess.send(pkt);
        }
    }

    private void pumpAndKeepaliveLoop() {
        long lastKa = 0L;
        long lastBw = System.currentTimeMillis();
        while (!closed.get()) {
            try {
                Thread.sleep(10);
                if (relChannel != null) relChannel.pumpRetransmits();
                long now = System.currentTimeMillis();
                if (now - lastKa >= 250 && session != null) {
                    lastKa = now;
                    session.send(UltraLinkProtocol.buildKeepalivePacket(false, connId, now, (int) lastRttMs, need3dCursorProbe));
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
        if (closed.get() || session == null) return;
        inputExec.execute(() -> {
            WanDirectClient.UltraLinkSession s = this.session;
            if (s == null || closed.get()) return;
            byte[] pkt = new byte[12 + payload.length];
            UltraLinkProtocol.writeInt32(pkt, 0, UltraLinkProtocol.MAGIC_INPUT);
            UltraLinkProtocol.writeInt32(pkt, 4, connId);
            UltraLinkProtocol.writeInt32(pkt, 8, inputSeq.getAndIncrement());
            System.arraycopy(payload, 0, pkt, 12, payload.length);
            s.send(pkt);
        });
    }

    private void sendReliableInput(final byte[] payload) {
        if (closed.get() || relChannel == null) return;
        inputExec.execute(() -> {
            if (relChannel != null && !closed.get()) {
                relChannel.sendMessage(UltraLinkProtocol.MSG_INPUT_REL, payload);
            }
        });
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

    public void stop() {
        if (!closed.compareAndSet(false, true)) return;
        connected.set(false);
        try {
            if (relChannel != null) relChannel.sendMessage(UltraLinkProtocol.MSG_CLOSE, new byte[0]);
        } catch (Throwable ignored) {}
        try { inputExec.shutdownNow(); } catch (Throwable ignored) {}
        clearDecodeQueueAndRecycle();
        videoChunkPool.clear();
        videoChunkPoolCount.set(0);
        if (decoderInputThread != null) {
            try { decoderInputThread.interrupt(); } catch (Throwable ignored) {}
        }
        synchronized (audioLock) {
            audioJitterQueue.clear();
            audioLock.notifyAll();
        }
        try { if (session != null) session.close(); } catch (Throwable ignored) {}
        synchronized (codecLock) {
            if (videoDecoder != null) {
                try { videoDecoder.stop(); } catch (Throwable ignored) {}
                try { videoDecoder.release(); } catch (Throwable ignored) {}
                videoDecoder = null;
            }
        }
        if (audioTrack != null) {
            try { audioTrack.stop(); } catch (Throwable ignored) {}
            try { audioTrack.release(); } catch (Throwable ignored) {}
            audioTrack = null;
        }
    }
}
