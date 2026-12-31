package com.moonshinelink.app.net;

import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-Java zero-dependency MQTT 3.1.1 multi-broker signaling client for Android (minSdk=26).
 * Connects to broker.emqx.io + test.mosquitto.org concurrently with ZERO VPN permissions required.
 */
public final class MqttSignalingClient {
    public interface MessageCallback {
        void onMessage(String topic, String payload);
    }

    public static final String[] DEFAULT_BROKERS = {
            "broker.emqx.io:1883",
            "test.mosquitto.org:1883"
    };

    private static final class SingleBroker {
        final String host;
        final int port;
        final String clientId;
        final MessageCallback cb;
        final Runnable onConnected;
        final Set<String> subs = Collections.synchronizedSet(new HashSet<>());
        final Object writeLock = new Object();
        final AtomicBoolean closed = new AtomicBoolean(false);
        final AtomicInteger nextPid = new AtomicInteger(1);

        volatile boolean connected = false;
        volatile Socket socket;
        volatile OutputStream out;
        volatile long lastRxMs = 0L;
        Thread worker;

        SingleBroker(String host, int port, String clientId, MessageCallback cb, Runnable onConnected) {
            this.host = host;
            this.port = port;
            this.clientId = clientId;
            this.cb = cb;
            this.onConnected = onConnected;
        }

        void addSubscription(String topic) {
            if (topic == null || topic.isEmpty()) return;
            boolean added = subs.add(topic);
            if (added && connected) {
                new Thread(() -> sendSubscribe(topic), "MS7-Sub").start();
            }
        }

        void start() {
            if (worker != null) return;
            worker = new Thread(this::runLoop, "MS7-Mqtt-" + host);
            worker.start();
        }

        void runLoop() {
            int backoff = 1500;
            while (!closed.get()) {
                try {
                    connectOnce();
                    backoff = 1500;
                    readLoop();
                } catch (Throwable ignored) {
                } finally {
                    connected = false;
                    closeSocketQuiet();
                }
                if (closed.get()) break;
                try { Thread.sleep(backoff); } catch (InterruptedException e) { break; }
                backoff = Math.min(backoff * 2, 12000);
            }
        }

        void connectOnce() throws Exception {
            Socket s = new Socket();
            boolean promoted = false;
            try {
                s.setTcpNoDelay(true);
                s.connect(new InetSocketAddress(host, port), 4500);
                s.setSoTimeout(45000);
                InputStream in = s.getInputStream();
                OutputStream os = s.getOutputStream();

                ByteArrayOutputStream body = new ByteArrayOutputStream(96);
                writeMqttStr(body, "MQTT");
                body.write(4);    // 3.1.1
                body.write(0x02); // CleanSession
                body.write(0); body.write(45); // KeepAlive 45s
                writeMqttStr(body, clientId);
                os.write(buildFrame((byte) 0x10, body.toByteArray()));
                os.flush();

                byte[] ack = new byte[4];
                if (!readExact(in, ack, 4) || ack[0] != 0x20 || ack[3] != 0) {
                    throw new Exception("CONNACK failed");
                }

                this.socket = s;
                this.out = os;
                this.lastRxMs = SystemClock.elapsedRealtime();
                this.connected = true;
                promoted = true;

                List<String> copy;
                synchronized (subs) { copy = new ArrayList<>(subs); }
                for (String t : copy) sendSubscribe(t);

                if (onConnected != null) {
                    new Thread(() -> {
                        try { onConnected.run(); } catch (Throwable ignored) {}
                    }, "MS7-OnConn").start();
                }
            } finally {
                if (!promoted) {
                    try { s.close(); } catch (Throwable ignored) {}
                }
            }
        }

        void sendSubscribe(String topic) {
            if (!connected) return;
            try {
                int pid = nextPid.getAndIncrement() & 0xFFFF;
                if (pid == 0) pid = 1;
                ByteArrayOutputStream body = new ByteArrayOutputStream(topic.length() + 6);
                body.write((pid >>> 8) & 0xFF);
                body.write(pid & 0xFF);
                writeMqttStr(body, topic);
                body.write(0);
                writeRaw(buildFrame((byte) 0x82, body.toByteArray()));
            } catch (Throwable ignored) {}
        }

        boolean publish(String topic, String payload, boolean retain) {
            if (!connected) return false;
            try {
                ByteArrayOutputStream body = new ByteArrayOutputStream(topic.length() + payload.length() + 8);
                writeMqttStr(body, topic);
                body.write(payload.getBytes(StandardCharsets.UTF_8));
                byte hdr = (byte) (0x30 | (retain ? 0x01 : 0x00));
                writeRaw(buildFrame(hdr, body.toByteArray()));
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        void readLoop() throws Exception {
            Socket s = this.socket;
            if (s == null) return;
            InputStream in = s.getInputStream();

            final AtomicBoolean reading = new AtomicBoolean(true);
            Thread pinger = new Thread(() -> {
                byte[] ping = new byte[]{ (byte) 0xC0, 0x00 };
                while (reading.get() && connected && !closed.get()) {
                    try {
                        Thread.sleep(15000);
                        if (connected) {
                            if (SystemClock.elapsedRealtime() - lastRxMs > 42000L) {
                                closeSocketQuiet();
                                break;
                            }
                            writeRaw(ping);
                        }
                    } catch (Throwable e) { break; }
                }
            }, "MS7-Ping");
            pinger.start();

            try {
                byte[] hdr = new byte[1];
                while (!closed.get() && connected) {
                    if (!readExact(in, hdr, 1)) break;
                    lastRxMs = SystemClock.elapsedRealtime();
                    int type = (hdr[0] & 0xFF) >>> 4;
                    int qos = ((hdr[0] & 0xFF) >>> 1) & 0x03;
                    int remLen = readRemLen(in);
                    if (remLen < 0 || remLen > 512 * 1024) break;
                    byte[] body = remLen > 0 ? new byte[remLen] : new byte[0];
                    if (remLen > 0 && !readExact(in, body, remLen)) break;

                    if (type == 3 && body.length >= 2) {
                        int tLen = ((body[0] & 0xFF) << 8) | (body[1] & 0xFF);
                        int pos = 2 + tLen;
                        if (pos > body.length) continue;
                        String topic = new String(body, 2, tLen, StandardCharsets.UTF_8);
                        if (qos > 0) pos += 2;
                        if (pos > body.length) continue;
                        String payload = new String(body, pos, body.length - pos, StandardCharsets.UTF_8);
                        try { cb.onMessage(topic, payload); } catch (Throwable ignored) {}
                    }
                }
            } finally {
                reading.set(false);
                pinger.interrupt();
            }
        }

        void writeRaw(byte[] data) throws Exception {
            synchronized (writeLock) {
                OutputStream os = this.out;
                if (os != null && connected) {
                    os.write(data);
                    os.flush();
                }
            }
        }

        void closeSocketQuiet() {
            try { if (socket != null) socket.close(); } catch (Throwable ignored) {}
            socket = null;
            out = null;
        }

        void close() {
            closed.set(true);
            connected = false;
            closeSocketQuiet();
        }
    }

    private final List<SingleBroker> brokers = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();
    private final LinkedList<String> seenOrder = new LinkedList<>();
    private final MessageCallback callback;

    public MqttSignalingClient(String clientIdPrefix, MessageCallback callback) {
        this(clientIdPrefix, callback, null);
    }

    public MqttSignalingClient(String clientIdPrefix, MessageCallback callback, Runnable onConnected) {
        this.callback = callback;
        Random rnd = new Random();
        int idx = 0;
        for (String raw : DEFAULT_BROKERS) {
            int c = raw.lastIndexOf(':');
            String h = c > 0 ? raw.substring(0, c) : raw;
            int p = c > 0 ? Integer.parseInt(raw.substring(c + 1)) : 1883;
            brokers.add(new SingleBroker(h, p, clientIdPrefix + "-" + (idx++) + "-" + (1000 + rnd.nextInt(8999)), this::handleDedup, onConnected));
        }
    }

    private void handleDedup(String topic, String payload) {
        String key = topic + "|" + payload.length() + "|" + (payload.length() > 32 ? payload.substring(0, 32) : payload);
        synchronized (seen) {
            if (!seen.add(key)) return;
            seenOrder.addLast(key);
            while (seenOrder.size() > 256) {
                seen.remove(seenOrder.removeFirst());
            }
        }
        callback.onMessage(topic, payload);
    }

    public void addSubscription(String topic) {
        for (SingleBroker b : brokers) b.addSubscription(topic);
    }

    public void start() {
        for (SingleBroker b : brokers) b.start();
    }

    public boolean isAnyConnected() {
        for (SingleBroker b : brokers) if (b.connected) return true;
        return false;
    }

    public boolean publish(String topic, String payload, boolean retain) {
        boolean any = false;
        for (SingleBroker b : brokers) {
            if (b.publish(topic, payload, retain)) any = true;
        }
        return any;
    }

    public void close() {
        for (SingleBroker b : brokers) b.close();
    }

    private static void writeMqttStr(ByteArrayOutputStream out, String s) {
        byte[] u = s.getBytes(StandardCharsets.UTF_8);
        out.write((u.length >>> 8) & 0xFF);
        out.write(u.length & 0xFF);
        out.write(u, 0, u.length);
    }

    private static byte[] buildFrame(byte header, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(body.length + 5);
        out.write(header & 0xFF);
        int len = body.length;
        do {
            int enc = len % 128;
            len /= 128;
            if (len > 0) enc |= 128;
            out.write(enc);
        } while (len > 0);
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    private static boolean readExact(InputStream in, byte[] buf, int count) throws Exception {
        int got = 0;
        while (got < count) {
            int r = in.read(buf, got, count - got);
            if (r <= 0) return false;
            got += r;
        }
        return true;
    }

    private static int readRemLen(InputStream in) throws Exception {
        int mult = 1, val = 0;
        for (int i = 0; i < 4; i++) {
            int b = in.read();
            if (b < 0) return -1;
            val += (b & 0x7F) * mult;
            if ((b & 0x80) == 0) return val;
            mult *= 128;
        }
        return -1;
    }
}
