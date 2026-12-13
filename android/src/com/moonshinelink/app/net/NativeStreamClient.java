package com.moonshinelink.app.net;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.view.Surface;

import com.limelight.LimeLog;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Ultra-low-latency Native Protocol v1 client for MoonShineLink v6.0.
 * Connects directly to in-process NativeStreamHost (TCP 47995 + UDP 47996):
 *   - Hardware MediaCodec HEVC/H.264 decoding directly to Surface (supports full 120Hz/144Hz on LAN & WAN!)
 *   - UDP fragmented frame reassembly + instant IDR fast-recovery + automatic TCP video fallback
 *   - 48kHz stereo IMA-ADPCM AudioTrack low-latency playback
 *   - Zero-jitter mouse, camera slide, scroll, hardware-scancode keyboard & Chinese Unicode text input
 */
public final class NativeStreamClient {
    public static final int DEFAULT_TCP_PORT = 47995;
    public static final int DEFAULT_UDP_PORT = 47996;

    private static final byte PKT_HELLO = 0x01;
    private static final byte PKT_WELCOME = 0x02;
    private static final byte PKT_VIDEO_TCP = 0x03;
    private static final byte PKT_AUDIO = 0x04;
    private static final byte PKT_INPUT = 0x05;
    private static final byte PKT_REQ_IDR = 0x06;
    private static final byte PKT_RECONFIG = 0x07;
    private static final byte PKT_PING = 0x08;
    private static final byte PKT_PONG = 0x09;

    private static final byte IN_ABS_MOUSE = 1;
    private static final byte IN_REL_MOUSE = 2;
    private static final byte IN_MOUSE_BTN = 3;
    private static final byte IN_MOUSE_SCROLL = 4;
    private static final byte IN_KEY = 5;
    private static final byte IN_UNICODE = 6;
    private static final byte IN_RELEASE_ALL = 7;
    private static final byte IN_TOUCH = 8;

    public interface Listener {
        void onStatus(String msg);
        void onConnected(int width, int height, int fps, String codec, String encoder);
        void onFrameDecoded();
        void onRttMeasured(long rttMs);
        void onDisconnected(int errorCode, String reason);
    }

    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final Object tcpWriteLock = new Object();
    private final Object codecLock = new Object();
    private final Object feedLock = new Object();
    private final ExecutorService tcpInputExec = Executors.newSingleThreadExecutor();
    private volatile long lastFedFrameId = -1L;

    private volatile Socket tcpSocket;
    private volatile DataOutputStream tcpOut;
    private volatile DatagramSocket udpSocket;
    private volatile InetAddress remoteAddr;
    private volatile int remoteUdpPort = DEFAULT_UDP_PORT;
    private volatile int sessionToken = 0;
    private volatile boolean audioEnabled = true;
    private volatile boolean gotFirstKeyFrame = false;
    private volatile long lastIdrRequestMs = 0L;

    private MediaCodec videoDecoder;
    private AudioTrack audioTrack;
    private Thread tcpReadThread;
    private Thread udpReadThread;
    private Thread keepaliveThread;
    private Thread decoderDrainThread;
    private Listener listener;

    public boolean isConnected() {
        return connected.get() && !closed.get();
    }

    public void setAudioEnabled(boolean enabled) {
        this.audioEnabled = enabled;
    }

    public void start(
            String host,
            int tcpPort,
            String auth,
            String acctAuth,
            String clientName,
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
        int port = tcpPort > 0 ? tcpPort : DEFAULT_TCP_PORT;

        if (listener != null) listener.onStatus("正在握手内置串流引擎 (" + host + ":" + port + ")...");
        Socket sock = new Socket();
        sock.setTcpNoDelay(true);
        sock.setReceiveBufferSize(4 * 1024 * 1024);
        sock.connect(new InetSocketAddress(host, port), 6500);
        this.tcpSocket = sock;
        this.remoteAddr = sock.getInetAddress();
        DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 262144));
        DataOutputStream out = new DataOutputStream(sock.getOutputStream());
        this.tcpOut = out;

        JSONObject hello = new JSONObject();
        hello.put("auth", auth != null ? auth : "");
        hello.put("acctAuth", acctAuth != null ? acctAuth : "");
        hello.put("clientName", clientName != null ? clientName : Build.MODEL);
        hello.put("width", width);
        hello.put("height", height);
        hello.put("fps", fps);
        hello.put("bitrateKbps", bitrateKbps);
        hello.put("codec", preferHevc ? "hevc" : "h264");
        hello.put("audio", audio);
        writeTcpPacket(PKT_HELLO, hello.toString().getBytes(StandardCharsets.UTF_8));

        // Wait for WELCOME response
        sock.setSoTimeout(8000);
        byte respType = in.readByte();
        int respLen = in.readInt();
        if (respType != PKT_WELCOME || respLen <= 0 || respLen > 262144) {
            throw new IOException("主机返回异常握手包 (type=" + respType + ")");
        }
        byte[] respBuf = new byte[respLen];
        in.readFully(respBuf);
        sock.setSoTimeout(0);

        JSONObject welcome = new JSONObject(new String(respBuf, StandardCharsets.UTF_8));
        if (!welcome.optBoolean("ok", false)) {
            throw new IOException(welcome.optString("error", "身份认证失败"));
        }

        this.sessionToken = (int) welcome.optLong("sessionToken", 0L);
        int negW = welcome.optInt("width", width);
        int negH = welcome.optInt("height", height);
        int negFps = welcome.optInt("fps", fps);
        String negCodec = welcome.optString("codec", preferHevc ? "hevc" : "h264");
        String encoder = welcome.optString("encoder", "硬件编码");
        this.remoteUdpPort = welcome.optInt("udpPort", DEFAULT_UDP_PORT);

        initVideoDecoder(negCodec, negW, negH, negFps, surface);
        if (audio) initAudioTrack();

        // Open UDP socket for ultra-low-latency video & mouse punches
        DatagramSocket udp = new DatagramSocket();
        try { udp.setReceiveBufferSize(4 * 1024 * 1024); } catch (Throwable ignored) {}
        this.udpSocket = udp;
        sendUdpHelloPunch();

        connected.set(true);
        if (listener != null) listener.onConnected(negW, negH, negFps, negCodec, encoder);

        // 1. UDP Video Receiver Thread (reassembles "MSV1" fragmented Annex-B frames)
        udpReadThread = new Thread(this::udpReceiveLoop, "MoonShine-UdpVideo");
        udpReadThread.setPriority(Thread.MAX_PRIORITY);
        udpReadThread.start();

        // 2. TCP Lossless Ordered Video / Audio / Control Thread (MAX_PRIORITY for 120Hz zero-blur motion!)
        tcpReadThread = new Thread(() -> tcpReceiveLoop(in), "MoonShine-TcpStream");
        tcpReadThread.setPriority(Thread.MAX_PRIORITY);
        tcpReadThread.start();

        // 3. UDP Keepalive + RTT Ping Thread
        keepaliveThread = new Thread(this::keepaliveLoop, "MoonShine-Keepalive");
        keepaliveThread.start();
    }

    private void initVideoDecoder(String codecName, int width, int height, int fps, Surface surface) throws IOException {
        String mime = "hevc".equalsIgnoreCase(codecName) ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
        MediaCodec dec = MediaCodec.createDecoderByType(mime);
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, width, height);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        fmt.setInteger(MediaFormat.KEY_OPERATING_RATE, Math.max(fps, 120));
        fmt.setInteger(MediaFormat.KEY_PRIORITY, 0); // Real-time hardware decode priority
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(width * height, 4 * 1024 * 1024));
        if (Build.VERSION.SDK_INT >= 30) {
            fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
        try {
            dec.configure(fmt, surface, null, 0);
        } catch (Throwable fallbackErr) {
            // Retry without optional low-latency keys on strict OEM MediaCodec builds
            MediaFormat safeFmt = MediaFormat.createVideoFormat(mime, width, height);
            dec.configure(safeFmt, surface, null, 0);
        }
        dec.start();
        synchronized (codecLock) {
            this.videoDecoder = dec;
        }

        // Dedicated output drain thread so MediaCodec renders straight to Surface at full 120Hz+!
        decoderDrainThread = new Thread(() -> {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (!closed.get()) {
                MediaCodec d;
                synchronized (codecLock) { d = this.videoDecoder; }
                if (d == null) break;
                try {
                    int outIdx = d.dequeueOutputBuffer(info, 15000);
                    if (outIdx >= 0) {
                        d.releaseOutputBuffer(outIdx, true);
                        if (listener != null) listener.onFrameDecoded();
                    }
                } catch (Throwable ignored) {
                    if (closed.get()) break;
                }
            }
        }, "MoonShine-CodecOut");
        decoderDrainThread.setPriority(Thread.MAX_PRIORITY);
        decoderDrainThread.start();
    }

    private void initAudioTrack() {
        try {
            int minBuf = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack.Builder b = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(48000)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(Math.max(minBuf, 4800));
            if (Build.VERSION.SDK_INT >= 26) {
                b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }
            audioTrack = b.build();
            audioTrack.play();
        } catch (Throwable t) {
            LimeLog.warning("AudioTrack init failed: " + t.getMessage());
        }
    }

    private void feedVideoFrame(long frameId, byte[] annexB, int offset, int length, long ptsUs, boolean isKeyFrame) {
        if (closed.get() || length <= 0) return;
        synchronized (feedLock) {
            if (frameId >= 0 && frameId <= lastFedFrameId && !isKeyFrame) {
                return;
            }
            if (!gotFirstKeyFrame) {
                if (!isKeyFrame) {
                    requestKeyFrameThrottled();
                    return;
                }
                gotFirstKeyFrame = true;
            }
            MediaCodec dec;
            synchronized (codecLock) { dec = this.videoDecoder; }
            if (dec == null) return;
            try {
                int inIdx = dec.dequeueInputBuffer(12000);
                if (inIdx >= 0) {
                    ByteBuffer buf = dec.getInputBuffer(inIdx);
                    if (buf != null) {
                        buf.clear();
                        if (buf.capacity() < length) {
                            requestKeyFrameThrottled();
                            return;
                        }
                        buf.put(annexB, offset, length);
                        int codecFlags = isKeyFrame ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                        dec.queueInputBuffer(inIdx, 0, length, ptsUs, codecFlags);
                        if (isKeyFrame || frameId > lastFedFrameId) lastFedFrameId = frameId;
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private void udpReceiveLoop() {
        byte[] rx = new byte[1500];
        DatagramPacket dp = new DatagramPacket(rx, rx.length);

        long curFrameId = -1;
        int curTotal = 0;
        int curGot = 0;
        boolean curKey = false;
        long curPtsUs = 0;
        byte[][] chunks = null;
        long lastCompletedFrameId = -1;

        while (!closed.get()) {
            DatagramSocket s = this.udpSocket;
            if (s == null || s.isClosed()) break;
            try {
                s.receive(dp);
                int len = dp.getLength();
                if (len <= 24) continue;
                if (rx[0] != 'M' || rx[1] != 'S' || rx[2] != 'V' || rx[3] != '1') continue;

                int flags = ((rx[4] & 0xFF) << 8) | (rx[5] & 0xFF);
                int pktIdx = ((rx[6] & 0xFF) << 8) | (rx[7] & 0xFF);
                int pktTotal = ((rx[8] & 0xFF) << 8) | (rx[9] & 0xFF);
                long fid = ((rx[12] & 0xFFL) << 24) | ((rx[13] & 0xFFL) << 16) | ((rx[14] & 0xFFL) << 8) | (rx[15] & 0xFFL);
                long ptsUs = 0;
                for (int k = 0; k < 8; k++) ptsUs = (ptsUs << 8) | (rx[16 + k] & 0xFFL);

                if (pktTotal <= 0 || pktIdx >= pktTotal || pktTotal > 600) continue;

                if (fid > curFrameId) {
                    // Previous frame incomplete -> request fast IDR recovery if a non-key frame broke decoder chain!
                    if (curFrameId >= 0 && curGot < curTotal) {
                        requestKeyFrameThrottled();
                    }
                    curFrameId = fid;
                    curTotal = pktTotal;
                    curGot = 0;
                    curKey = (flags & 1) != 0;
                    curPtsUs = ptsUs;
                    chunks = new byte[pktTotal][];
                } else if (fid < curFrameId) {
                    continue;
                }

                if (chunks != null && pktIdx < chunks.length && chunks[pktIdx] == null) {
                    int payloadLen = len - 24;
                    byte[] part = new byte[payloadLen];
                    System.arraycopy(rx, 24, part, 0, payloadLen);
                    chunks[pktIdx] = part;
                    curGot++;

                    if (curGot == curTotal) {
                        if (lastCompletedFrameId >= 0 && fid > lastCompletedFrameId + 1 && !curKey) {
                            requestKeyFrameThrottled();
                        }
                        lastCompletedFrameId = fid;

                        int totalBytes = 0;
                        for (int i = 0; i < curTotal; i++) totalBytes += chunks[i].length;
                        byte[] full = new byte[totalBytes];
                        int pos = 0;
                        for (int i = 0; i < curTotal; i++) {
                            System.arraycopy(chunks[i], 0, full, pos, chunks[i].length);
                            pos += chunks[i].length;
                        }
                        feedVideoFrame(fid, full, 0, full.length, curPtsUs, curKey);
                        chunks = null;
                    }
                }
            } catch (Throwable t) {
                if (closed.get()) break;
            }
        }
    }

    private void tcpReceiveLoop(DataInputStream in) {
        try {
            while (!closed.get()) {
                byte type = in.readByte();
                int len = in.readInt();
                if (len < 0 || len > 16 * 1024 * 1024) break;
                byte[] data = len > 0 ? new byte[len] : new byte[0];
                if (len > 0) in.readFully(data);

                switch (type) {
                    case PKT_VIDEO_TCP:
                        if (len > 13) {
                            boolean isKey = (data[0] & 1) != 0;
                            long fid = ((data[1] & 0xFFL) << 24) | ((data[2] & 0xFFL) << 16)
                                    | ((data[3] & 0xFFL) << 8) | (data[4] & 0xFFL);
                            long ptsUs = 0;
                            for (int k = 0; k < 8; k++) ptsUs = (ptsUs << 8) | (data[5 + k] & 0xFFL);
                            feedVideoFrame(fid, data, 13, len - 13, ptsUs, isKey);
                        }
                        break;
                    case PKT_AUDIO:
                        if (audioEnabled && audioTrack != null && len > 8) {
                            short[] pcm = ImaAdpcmCodec.decodeStereoBlock(data, 8, len - 8);
                            if (pcm.length > 0) {
                                audioTrack.write(pcm, 0, pcm.length, AudioTrack.WRITE_NON_BLOCKING);
                            }
                        }
                        break;
                    case PKT_PONG:
                        if (len >= 8) {
                            long sent = 0;
                            for (int k = 0; k < 8; k++) sent = (sent << 8) | (data[k] & 0xFFL);
                            long rtt = Math.max(1L, System.currentTimeMillis() - sent);
                            if (listener != null) listener.onRttMeasured(rtt);
                        }
                        break;
                }
            }
        } catch (Throwable t) {
            if (!closed.get() && listener != null) {
                listener.onDisconnected(1, t.getMessage() != null ? t.getMessage() : "连接已断开");
            }
            return;
        }
        if (!closed.get() && listener != null) {
            listener.onDisconnected(0, "会话已结束");
        }
    }

    private void keepaliveLoop() {
        byte[] pingBuf = new byte[8];
        while (!closed.get()) {
            try {
                sendUdpHelloPunch();
                long now = System.currentTimeMillis();
                for (int i = 7; i >= 0; i--) { pingBuf[i] = (byte) (now & 0xFF); now >>>= 8; }
                writeTcpPacket(PKT_PING, pingBuf);
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable ignored) {}
        }
    }

    private void sendUdpHelloPunch() {
        DatagramSocket s = this.udpSocket;
        InetAddress addr = this.remoteAddr;
        if (s == null || s.isClosed() || addr == null) return;
        try {
            byte[] p = new byte[8];
            p[0] = 'M'; p[1] = 'S'; p[2] = 'U'; p[3] = '1';
            p[4] = (byte) ((sessionToken >>> 24) & 0xFF);
            p[5] = (byte) ((sessionToken >>> 16) & 0xFF);
            p[6] = (byte) ((sessionToken >>> 8) & 0xFF);
            p[7] = (byte) (sessionToken & 0xFF);
            s.send(new DatagramPacket(p, p.length, addr, remoteUdpPort));
        } catch (Throwable ignored) {}
    }

    private void requestKeyFrameThrottled() {
        long now = System.currentTimeMillis();
        if (now - lastIdrRequestMs < 150) return;
        lastIdrRequestMs = now;
        if (!closed.get()) tcpInputExec.execute(() -> writeTcpPacket(PKT_REQ_IDR, new byte[0]));
    }

    private void sendUdpInputOrControl(byte[] payload) {
        DatagramSocket s = this.udpSocket;
        InetAddress addr = this.remoteAddr;
        if (s == null || s.isClosed() || addr == null || closed.get()) return;
        try {
            byte[] p = new byte[8 + payload.length];
            p[0] = 'M'; p[1] = 'S'; p[2] = 'I'; p[3] = '1';
            p[4] = (byte) ((sessionToken >>> 24) & 0xFF);
            p[5] = (byte) ((sessionToken >>> 16) & 0xFF);
            p[6] = (byte) ((sessionToken >>> 8) & 0xFF);
            p[7] = (byte) (sessionToken & 0xFF);
            System.arraycopy(payload, 0, p, 8, payload.length);
            s.send(new DatagramPacket(p, p.length, addr, remoteUdpPort));
        } catch (Throwable ignored) {}
    }

    private void writeTcpPacket(byte type, byte[] payload) {
        DataOutputStream out = this.tcpOut;
        if (out == null || closed.get()) return;
        synchronized (tcpWriteLock) {
            try {
                out.writeByte(type);
                out.writeInt(payload.length);
                if (payload.length > 0) out.write(payload);
                out.flush();
            } catch (Throwable ignored) {}
        }
    }

    // ==================== INPUT API (ALL OFF UI THREAD OVER TCP NODELAY FOR STRICT FIFO ORDER!) ====================

    public void sendMousePosition(short x, short y, short refW, short refH) {
        final byte[] p = new byte[9];
        p[0] = IN_ABS_MOUSE;
        p[1] = (byte) ((x >>> 8) & 0xFF); p[2] = (byte) (x & 0xFF);
        p[3] = (byte) ((y >>> 8) & 0xFF); p[4] = (byte) (y & 0xFF);
        p[5] = (byte) ((refW >>> 8) & 0xFF); p[6] = (byte) (refW & 0xFF);
        p[7] = (byte) ((refH >>> 8) & 0xFF); p[8] = (byte) (refH & 0xFF);
        if (!closed.get()) tcpInputExec.execute(() -> writeTcpPacket(PKT_INPUT, p));
    }

    public void sendMouseMove(short dx, short dy) {
        final byte[] p = new byte[5];
        p[0] = IN_REL_MOUSE;
        p[1] = (byte) ((dx >>> 8) & 0xFF); p[2] = (byte) (dx & 0xFF);
        p[3] = (byte) ((dy >>> 8) & 0xFF); p[4] = (byte) (dy & 0xFF);
        if (!closed.get()) tcpInputExec.execute(() -> writeTcpPacket(PKT_INPUT, p));
    }

    public void sendMouseButton(boolean down, byte button) {
        final byte[] p = new byte[]{ IN_MOUSE_BTN, button, (byte) (down ? 1 : 0) };
        if (!closed.get()) tcpInputExec.execute(() -> writeTcpPacket(PKT_INPUT, p));
    }

    public void sendMouseScroll(short dy) {
        final byte[] p = new byte[5];
        p[0] = IN_MOUSE_SCROLL;
        p[1] = (byte) ((dy >>> 8) & 0xFF); p[2] = (byte) (dy & 0xFF);
        p[3] = 0; p[4] = 0;
        if (!closed.get()) tcpInputExec.execute(() -> writeTcpPacket(PKT_INPUT, p));
    }

    public void sendKeyboard(short vkCode, boolean down) {
        final byte[] p = new byte[]{
                IN_KEY,
                (byte) ((vkCode >>> 8) & 0xFF),
                (byte) (vkCode & 0xFF),
                (byte) (down ? 1 : 0)
        };
        if (!closed.get()) tcpInputExec.execute(() -> writeTcpPacket(PKT_INPUT, p));
    }

    public void sendUnicodeText(String text) {
        if (text == null || text.isEmpty()) return;
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        final byte[] p = new byte[1 + utf8.length];
        p[0] = IN_UNICODE;
        System.arraycopy(utf8, 0, p, 1, utf8.length);
        if (!closed.get()) tcpInputExec.execute(() -> writeTcpPacket(PKT_INPUT, p));
    }

    public void sendTouchEvent(byte eventType, int pointerId, float nx, float ny, float pressure) {
        int ux = Math.max(0, Math.min(65535, Math.round(nx * 65535f)));
        int uy = Math.max(0, Math.min(65535, Math.round(ny * 65535f)));
        int up = Math.max(1, Math.min(1024, Math.round((pressure > 0.01f ? pressure : 0.7f) * 1024f)));
        final byte[] p = new byte[12];
        p[0] = IN_TOUCH;
        p[1] = eventType;
        p[2] = (byte) ((pointerId >>> 24) & 0xFF);
        p[3] = (byte) ((pointerId >>> 16) & 0xFF);
        p[4] = (byte) ((pointerId >>> 8) & 0xFF);
        p[5] = (byte) (pointerId & 0xFF);
        p[6] = (byte) ((ux >>> 8) & 0xFF);
        p[7] = (byte) (ux & 0xFF);
        p[8] = (byte) ((uy >>> 8) & 0xFF);
        p[9] = (byte) (uy & 0xFF);
        p[10] = (byte) ((up >>> 8) & 0xFF);
        p[11] = (byte) (up & 0xFF);
        if (!closed.get()) tcpInputExec.execute(() -> writeTcpPacket(PKT_INPUT, p));
    }

    public void sendReleaseAll() {
        if (!closed.get()) tcpInputExec.execute(() -> writeTcpPacket(PKT_INPUT, new byte[]{ IN_RELEASE_ALL }));
    }

    public void stop() {
        if (!closed.compareAndSet(false, true)) return;
        connected.set(false);
        try { tcpInputExec.shutdownNow(); } catch (Throwable ignored) {}
        try {
            if (tcpSocket != null) tcpSocket.close();
        } catch (Throwable ignored) {}
        try {
            if (udpSocket != null) udpSocket.close();
        } catch (Throwable ignored) {}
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
