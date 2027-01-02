package com.moonshinelink.app.net;

import com.moonshinelink.app.model.HostEndpoint;

import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Zero-Connect WAN Online Presence Monitor (Scheme 1):
 * Uses MQTT Retained Presence + Last Will Testament (LWT) + lightweight encrypted ping/pong
 * over our existing redundant MQTT signaling brokers so opening the app remotely immediately
 * shows whether saved PCs are online (and whether they are on the lock screen) with ZERO
 * video streaming, ZERO encoder wakeups, and ZERO background battery drain when paused.
 */
public final class WanPresenceMonitor {
    public interface Listener {
        void onPresenceChanged();
    }

    public static final class PresenceState {
        public final String deviceId;
        public final boolean online;
        public final boolean locked;
        public final String hostName;
        public final String lanIp;
        public final String publicIpv6;
        public final int udpPort;
        public final String natType;
        public final int rttMs;
        public final long lastConfirmedLocalMs;

        public PresenceState(
                String deviceId,
                boolean online,
                boolean locked,
                String hostName,
                String lanIp,
                String publicIpv6,
                int udpPort,
                String natType,
                int rttMs,
                long lastConfirmedLocalMs) {
            this.deviceId = deviceId;
            this.online = online;
            this.locked = locked;
            this.hostName = hostName != null ? hostName : "";
            this.lanIp = lanIp != null ? lanIp : "";
            this.publicIpv6 = publicIpv6 != null ? publicIpv6 : "";
            this.udpPort = udpPort > 0 ? udpPort : UltraLinkProtocol.DEFAULT_UDP_PORT;
            this.natType = natType != null ? natType : "";
            this.rttMs = rttMs;
            this.lastConfirmedLocalMs = lastConfirmedLocalMs;
        }
    }

    private static final class WatchedDevice {
        final String deviceId;
        final String devTopic;
        final byte[] devKey;
        final String presenceTopic;
        final String pingTopic;
        final String pongTopic;

        WatchedDevice(String deviceId, String monitorClientId) {
            this.deviceId = deviceId;
            this.devTopic = UltraLinkProtocol.SignalingCrypto.deriveDeviceTopic(deviceId);
            this.devKey = UltraLinkProtocol.SignalingCrypto.deriveDeviceKey(deviceId);
            this.presenceTopic = devTopic + "/presence";
            this.pingTopic = devTopic + "/ping";
            this.pongTopic = devTopic + "/pong/" + monitorClientId;
        }
    }

    // Retained message wall-clock tolerance (PC refreshes every 20s)
    private static final long RETAINED_FRESHNESS_MS = 135_000L;
    // Live local confirmation expiry while app remains open in foreground
    private static final long LIVE_EXPIRY_MS = 105_000L;

    private static final SecureRandom RNG = new SecureRandom();

    private final Listener listener;
    private final String monitorClientId;
    private final ConcurrentHashMap<String, WatchedDevice> watchedById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, WatchedDevice> watchedByTopic = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PresenceState> states = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile MqttSignalingClient mqttClient;
    private volatile Thread maintenanceThread;

    public WanPresenceMonitor(Listener listener) {
        this.listener = listener;
        this.monitorClientId = "pr-" + (100000 + RNG.nextInt(899999));
    }

    public synchronized void start(List<HostEndpoint> savedHosts) {
        registerHostsLocked(savedHosts);
        if (watchedById.isEmpty()) {
            stop();
            return;
        }
        if (running.get() && mqttClient != null) {
            sendPingAllAsync(false);
            return;
        }
        running.set(true);
        MqttSignalingClient client = new MqttSignalingClient(
                "ms7pr-" + monitorClientId,
                this::handleMqttMessage,
                () -> {
                    // Brief settle so broker completes SUBACK before we blast lightweight pings
                    try { Thread.sleep(160); } catch (InterruptedException ignored) {}
                    if (running.get()) sendPingAllNow();
                });
        for (WatchedDevice wd : watchedById.values()) {
            client.addSubscription(wd.presenceTopic);
            client.addSubscription(wd.pongTopic);
        }
        this.mqttClient = client;
        client.start();

        Thread mt = new Thread(this::maintenanceLoop, "MS7-PresenceLoop");
        mt.setDaemon(true);
        this.maintenanceThread = mt;
        mt.start();
    }

    public synchronized void updateHosts(List<HostEndpoint> savedHosts) {
        boolean hadAny = !watchedById.isEmpty();
        registerHostsLocked(savedHosts);
        if (watchedById.isEmpty()) {
            stop();
            return;
        }
        if (!running.get()) {
            if (!hadAny) start(savedHosts);
            return;
        }
        MqttSignalingClient c = this.mqttClient;
        if (c != null) {
            for (WatchedDevice wd : watchedById.values()) {
                c.addSubscription(wd.presenceTopic);
                c.addSubscription(wd.pongTopic);
            }
            sendPingAllAsync(false);
        }
    }

    public void refreshNow(List<HostEndpoint> savedHosts) {
        if (savedHosts != null) {
            synchronized (this) {
                registerHostsLocked(savedHosts);
                if (!running.get() && !watchedById.isEmpty()) {
                    start(savedHosts);
                    return;
                }
                MqttSignalingClient c = this.mqttClient;
                if (c != null) {
                    for (WatchedDevice wd : watchedById.values()) {
                        c.addSubscription(wd.presenceTopic);
                        c.addSubscription(wd.pongTopic);
                    }
                }
            }
        }
        sendPingAllAsync(true);
    }

    public synchronized void stop() {
        running.set(false);
        MqttSignalingClient c = this.mqttClient;
        this.mqttClient = null;
        if (c != null) {
            new Thread(() -> {
                try { c.close(); } catch (Throwable ignored) {}
            }, "MS7-PresenceStop").start();
        }
        Thread mt = this.maintenanceThread;
        this.maintenanceThread = null;
        if (mt != null) mt.interrupt();
    }

    public PresenceState getOnlineState(String rawDeviceId) {
        String id = normalizeDeviceId(rawDeviceId);
        if (id.isEmpty()) return null;
        PresenceState st = states.get(id);
        if (st == null || !st.online) return null;
        if (System.currentTimeMillis() - st.lastConfirmedLocalMs > LIVE_EXPIRY_MS) {
            return null;
        }
        return st;
    }

    private void registerHostsLocked(List<HostEndpoint> savedHosts) {
        java.util.Set<String> keepIds = new java.util.HashSet<>();
        if (savedHosts != null) {
            for (HostEndpoint ep : savedHosts) {
                if (ep == null) continue;
                String id = normalizeDeviceId(ep.deviceId);
                if (id.length() != 9) continue;
                keepIds.add(id);
                if (!watchedById.containsKey(id)) {
                    WatchedDevice wd = new WatchedDevice(id, monitorClientId);
                    watchedById.put(id, wd);
                    watchedByTopic.put(wd.presenceTopic, wd);
                    watchedByTopic.put(wd.pongTopic, wd);
                }
            }
        }
        boolean evicted = false;
        for (String existingId : new ArrayList<>(watchedById.keySet())) {
            if (!keepIds.contains(existingId)) {
                WatchedDevice removed = watchedById.remove(existingId);
                if (removed != null) {
                    watchedByTopic.remove(removed.presenceTopic);
                    watchedByTopic.remove(removed.pongTopic);
                }
                states.remove(existingId);
                evicted = true;
            }
        }
        if (evicted && listener != null) {
            try { listener.onPresenceChanged(); } catch (Throwable ignored) {}
        }
    }

    private void sendPingAllAsync(final boolean waitBrieflyIfConnecting) {
        new Thread(() -> {
            if (waitBrieflyIfConnecting) {
                long start = System.currentTimeMillis();
                while (running.get() && (mqttClient == null || !mqttClient.isAnyConnected())
                        && System.currentTimeMillis() - start < 2200) {
                    try { Thread.sleep(80); } catch (InterruptedException e) { return; }
                }
            }
            sendPingAllNow();
        }, "MS7-PresencePing").start();
    }

    private void sendPingAllNow() {
        MqttSignalingClient c = this.mqttClient;
        if (!running.get() || c == null || !c.isAnyConnected()) return;
        long now = System.currentTimeMillis();
        for (WatchedDevice wd : watchedById.values()) {
            try {
                JSONObject req = new JSONObject();
                req.put("clientId", monitorClientId);
                req.put("ts", now);
                String enc = UltraLinkProtocol.SignalingCrypto.encryptBase64(wd.devKey, req.toString());
                if (enc != null && !enc.isEmpty()) {
                    c.publish(wd.pingTopic, enc, false);
                }
            } catch (Throwable ignored) {}
        }
    }

    private void maintenanceLoop() {
        while (running.get()) {
            try {
                Thread.sleep(30_000);
            } catch (InterruptedException e) {
                break;
            }
            if (!running.get()) break;

            // Expire any stale hosts if PC went silent without LWT
            long now = System.currentTimeMillis();
            boolean changed = false;
            List<String> staleIds = new ArrayList<>();
            for (Map.Entry<String, PresenceState> e : states.entrySet()) {
                PresenceState st = e.getValue();
                if (st.online && (now - st.lastConfirmedLocalMs > LIVE_EXPIRY_MS)) {
                    staleIds.add(e.getKey());
                }
            }
            for (String id : staleIds) {
                PresenceState prev = states.get(id);
                if (prev != null && prev.online) {
                    states.put(id, new PresenceState(id, false, false, prev.hostName, prev.lanIp, prev.publicIpv6, prev.udpPort, prev.natType, -1, prev.lastConfirmedLocalMs));
                    changed = true;
                }
            }
            if (changed && listener != null) {
                try { listener.onPresenceChanged(); } catch (Throwable ignored) {}
            }

            // Re-ping live PCs to refresh RTT & lock state
            sendPingAllNow();
        }
    }

    private void handleMqttMessage(String topic, String payload) {
        if (!running.get() || topic == null || payload == null || payload.isEmpty()) return;
        WatchedDevice wd = watchedByTopic.get(topic);
        if (wd == null) return;

        String plain = UltraLinkProtocol.SignalingCrypto.decryptBase64(wd.devKey, payload);
        if (plain == null || plain.isEmpty()) return;

        try {
            JSONObject o = new JSONObject(plain);
            String stStr = o.optString("st", "");
            long now = System.currentTimeMillis();
            boolean isPong = topic.equals(wd.pongTopic);

            if ("offline".equalsIgnoreCase(stStr)) {
                PresenceState prev = states.get(wd.deviceId);
                PresenceState next = new PresenceState(
                        wd.deviceId, false, false,
                        prev != null ? prev.hostName : "",
                        prev != null ? prev.lanIp : "",
                        prev != null ? prev.publicIpv6 : "",
                        prev != null ? prev.udpPort : UltraLinkProtocol.DEFAULT_UDP_PORT,
                        prev != null ? prev.natType : "",
                        -1, now);
                states.put(wd.deviceId, next);
                if (prev == null || prev.online) {
                    notifyChanged();
                }
                return;
            }

            if (!"online".equalsIgnoreCase(stStr)) return;

            if (!isPong) {
                // Retained or periodic heartbeat: guard against stale ghost retained messages
                long pcTs = o.optLong("ts", 0L);
                if (pcTs <= 0L || Math.abs(now - pcTs) > RETAINED_FRESHNESS_MS) {
                    // Do not trust stale retained state; our parallel ping/pong will confirm if truly online
                    return;
                }
            }

            PresenceState prev = states.get(wd.deviceId);
            int rttMs = prev != null ? prev.rttMs : -1;
            if (isPong) {
                long pingTs = o.optLong("pingTs", 0L);
                if (pingTs > 0L && now >= pingTs && (now - pingTs) < 15_000L) {
                    rttMs = (int) Math.max(1L, now - pingTs);
                }
            }

            boolean locked = o.optBoolean("locked", false);
            String hostName = o.optString("hostName", prev != null ? prev.hostName : "");
            String lanIp = o.optString("lanIp", prev != null ? prev.lanIp : "");
            String ipv6 = o.optString("ipv6", prev != null ? prev.publicIpv6 : "");
            int udpPort = o.optInt("udpPort", prev != null ? prev.udpPort : UltraLinkProtocol.DEFAULT_UDP_PORT);
            String nat = o.optString("nat", prev != null ? prev.natType : "");

            PresenceState next = new PresenceState(
                    wd.deviceId, true, locked, hostName, lanIp, ipv6, udpPort, nat, rttMs, now);
            states.put(wd.deviceId, next);

            boolean visualChanged = prev == null
                    || !prev.online
                    || prev.locked != next.locked
                    || !prev.hostName.equals(next.hostName)
                    || !prev.publicIpv6.equals(next.publicIpv6)
                    || (prev.rttMs <= 0 && next.rttMs > 0)
                    || (prev.rttMs > 0 && next.rttMs > 0 && Math.abs(prev.rttMs - next.rttMs) >= 15);
            if (visualChanged) {
                notifyChanged();
            }
        } catch (Throwable ignored) {}
    }

    private void notifyChanged() {
        if (listener != null) {
            try { listener.onPresenceChanged(); } catch (Throwable ignored) {}
        }
    }

    private static String normalizeDeviceId(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[^0-9]", "");
    }
}
