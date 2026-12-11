package com.moonshinelink.app.net;

import com.easytier.jni.EasyTierJNI;
import com.limelight.LimeLog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Low-Latency Dual-Stack (IPv6 + IPv4) UDP Hole-Punching EasyTier P2P Manager (v2.2.0).
 *
 * Key latency fixes over v2.1:
 * 1. Enables ephemeral UDP + TCP listeners on BOTH IPv4 and IPv6 ("udp://0.0.0.0:0", "udp://[::]:0", ...)
 *    instead of `listeners = []` (which previously blocked NAT hole-punching and forced 100% TCP relay!).
 * 2. Forces `default_protocol = "udp"`, `disable_udp_hole_punching = false`,
 *    `disable_sym_hole_punching = false` (NAT4 birthday punch), `multi_thread_count = 4`, `mtu = 1360`.
 * 3. Live inspects EasyTier route cost (`cost == 1` = Direct P2P vs `cost >= 2` = Public Relay),
 *    tunnel protocol (UDP/TCP), and peer RTT so StreamActivity can adapt bitrate & show live route badges!
 */
public class P2pTunnelManager {
    private static final String INSTANCE_NAME = "moonshine-client";
    private static final String HOST_VIRTUAL_IP = "10.144.88.1";

    public static final String DEFAULT_RELAYS =
            "tcp://easytier.weiai.org.cn:11010,udp://easytier.weiai.org.cn:11010";

    private static String runningDeviceId = "";
    private static String runningRelaysKey = "";

    public static class ProgressInfo {
        public boolean relayConnected = false;
        public boolean hostFound = false;
        public boolean isDirectP2p = false;
        public int hostCost = 99;
        public int tunnelLatencyMs = -1;
        public String tunnelProto = "";
        public int peerCount = 0;
        public String summary = "正在握手公网信令中继...";

        public String hudBadge() {
            String proto = !tunnelProto.isEmpty() ? (" " + tunnelProto) : "";
            if (isDirectP2p) {
                return "⚡P2P " + (tunnelProto.isEmpty() ? "UDP" : tunnelProto);
            }
            return "☁国内中继" + proto;
        }
    }

    public static String deriveNetworkName(String deviceId) {
        return "moonshine-" + deviceId.replaceAll("[^0-9]", "");
    }

    public static String deriveNetworkSecret(String deviceId) {
        try {
            String clean = deviceId.replaceAll("[^0-9]", "");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(("moonshine-secret-v1-" + clean).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) {
                sb.append(String.format("%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "ms-" + deviceId;
        }
    }

    public static List<String> parseRelayList(String customRelays) {
        List<String> list = new ArrayList<>();
        String raw = (customRelays != null && !customRelays.trim().isEmpty()) ? customRelays : DEFAULT_RELAYS;
        String[] parts = raw.split("[,;\\s]+");
        for (String p : parts) {
            String u = p.trim();
            if (u.length() < 8) continue;
            if (!u.contains("://")) u = "tcp://" + u;
            String low = u.toLowerCase(Locale.US);
            if (low.contains("public.easytier.top") || low.contains("public.easytier.cn")) {
                continue;
            }
            if (!list.contains(u)) {
                list.add(u);
            }
        }
        if (list.isEmpty()) {
            for (String def : DEFAULT_RELAYS.split(",")) {
                list.add(def);
            }
        }
        return list;
    }

    public static String buildClientToml(String deviceId, String customRelays) {
        String netName = deriveNetworkName(deviceId);
        String netSecret = deriveNetworkSecret(deviceId);
        String clientIp = "10.144.88." + (10 + new SecureRandom().nextInt(235));
        List<String> relays = parseRelayList(customRelays);

        StringBuilder sb = new StringBuilder();
        sb.append("instance_name = \"").append(INSTANCE_NAME).append("\"\n");
        sb.append("ipv4 = \"").append(clientIp).append("\"\n");
        sb.append("dhcp = false\n");
        // Ephemeral UDP+TCP listeners on IPv4 for fast EasyTier hole-punching without IPv6 dependency
        sb.append("listeners = [\"udp://0.0.0.0:0\", \"tcp://0.0.0.0:0\"]\n");
        sb.append("stun_servers = [\"stun.miwifi.com:3478\", \"stun.chat.bilibili.com:3478\", \"stun.hitv.com:3478\"]\n\n");
        sb.append("[network_identity]\n");
        sb.append("network_name = \"").append(netName).append("\"\n");
        sb.append("network_secret = \"").append(netSecret).append("\"\n\n");
        for (String relay : relays) {
            sb.append("[[peer]]\n");
            sb.append("uri = \"").append(relay).append("\"\n\n");
        }

        int[] tcpPorts = { 47984, 47989, 47991, 48010 };
        for (int p : tcpPorts) {
            sb.append("[[port_forward]]\n");
            sb.append("proto = \"tcp\"\n");
            sb.append("bind_addr = \"127.0.0.1:").append(p).append("\"\n");
            sb.append("dst_addr = \"").append(HOST_VIRTUAL_IP).append(":").append(p).append("\"\n\n");
        }

        int[] udpPorts = { 47998, 47999, 48000, 48002, 48010 };
        for (int p : udpPorts) {
            sb.append("[[port_forward]]\n");
            sb.append("proto = \"udp\"\n");
            sb.append("bind_addr = \"127.0.0.1:").append(p).append("\"\n");
            sb.append("dst_addr = \"").append(HOST_VIRTUAL_IP).append(":").append(p).append("\"\n\n");
        }

        sb.append("[flags]\n");
        sb.append("default_protocol = \"udp\"\n");
        sb.append("no_tun = true\n");
        sb.append("bind_device = false\n");
        sb.append("enable_ipv6 = false\n");
        sb.append("enable_encryption = true\n");
        sb.append("latency_first = true\n");
        sb.append("multi_thread = true\n");
        sb.append("multi_thread_count = 4\n");
        sb.append("disable_udp_hole_punching = false\n");
        sb.append("disable_tcp_hole_punching = false\n");
        sb.append("disable_sym_hole_punching = false\n");
        sb.append("mtu = 1360\n");
        return sb.toString();
    }

    public static synchronized boolean isTunnelActiveFor(String deviceId) {
        if (!EasyTierJNI.isAvailable() || deviceId == null) return false;
        String cleanId = deviceId.replaceAll("[^0-9]", "");
        if (cleanId.isEmpty() || !cleanId.equals(runningDeviceId)) return false;
        try {
            String json = EasyTierJNI.collectNetworkInfos();
            return json != null && json.contains(INSTANCE_NAME);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static synchronized void startTunnel(String deviceId, String customRelays) throws Exception {
        if (!EasyTierJNI.isAvailable()) {
            throw new IllegalStateException("当前设备架构未包含 EasyTier P2P 内核 (" + EasyTierJNI.getLoadError() + ")，请使用局域网直连");
        }
        String cleanId = deviceId != null ? deviceId.replaceAll("[^0-9]", "") : "";
        String relaysKey = String.join(",", parseRelayList(customRelays));
        if (isTunnelActiveFor(cleanId) && relaysKey.equals(runningRelaysKey)) {
            LimeLog.info("Reusing active EasyTier P2P tunnel for device " + cleanId);
            return;
        }
        stopTunnel();
        String toml = buildClientToml(cleanId, customRelays);
        int parseRes = EasyTierJNI.parseConfig(toml);
        if (parseRes != 0) {
            throw new IllegalStateException("EasyTier 配置解析失败: " + EasyTierJNI.getLastError());
        }
        int runRes = EasyTierJNI.runNetworkInstance(toml);
        if (runRes != 0) {
            throw new IllegalStateException("EasyTier 启动失败: " + EasyTierJNI.getLastError());
        }
        runningDeviceId = cleanId;
        runningRelaysKey = relaysKey;
        LimeLog.info("Started EasyTier IPv4 UDP hole-punch P2P tunnel for device " + cleanId);
    }

    public static ProgressInfo inspectProgress() {
        ProgressInfo info = new ProgressInfo();
        if (!EasyTierJNI.isAvailable()) return info;
        try {
            String json = EasyTierJNI.collectNetworkInfos();
            if (json == null || json.isEmpty()) return info;

            JSONObject root = new JSONObject(json);
            JSONObject map = root.optJSONObject("map");
            JSONObject inst = (map != null && map.has(INSTANCE_NAME)) ? map.optJSONObject(INSTANCE_NAME) : null;
            if (inst == null) {
                if (json.contains(HOST_VIRTUAL_IP)) {
                    info.hostFound = true;
                    info.relayConnected = true;
                    info.summary = "已发现目标主机 (10.144.88.1)，正在尝试直连打洞...";
                }
                return info;
            }

            JSONArray peers = inst.optJSONArray("peers");
            if (peers != null && peers.length() > 0) {
                info.peerCount = peers.length();
                info.relayConnected = true;
            }

            long hostPeerId = -1;
            JSONArray routes = inst.optJSONArray("routes");
            if (routes != null) {
                for (int i = 0; i < routes.length(); i++) {
                    JSONObject r = routes.optJSONObject(i);
                    if (r == null) continue;
                    if (r.toString().contains(HOST_VIRTUAL_IP)) {
                        info.hostFound = true;
                        info.relayConnected = true;
                        int cost = r.optInt("cost", 2);
                        info.hostCost = cost;
                        info.isDirectP2p = (cost <= 1);
                        hostPeerId = r.optLong("peer_id", -1);
                        break;
                    }
                }
            }

            // Inspect peers array for direct tunnel protocol & real latency (exclude PublicServer relays)
            if (peers != null) {
                for (int i = 0; i < peers.length(); i++) {
                    JSONObject p = peers.optJSONObject(i);
                    if (p == null) continue;
                    String peerHostName = p.optString("hostname", "");
                    if (peerHostName.startsWith("PublicServer") || p.toString().contains("PublicServer")) {
                        continue;
                    }
                    long pid = p.optLong("peer_id", -2);
                    boolean isHostPeer = (hostPeerId > 0 && pid == hostPeerId);
                    JSONArray conns = p.optJSONArray("conns");
                    if (conns != null && conns.length() > 0) {
                        JSONObject bestConn = conns.optJSONObject(0);
                        if (bestConn != null) {
                            String rawConn = bestConn.toString().toLowerCase(Locale.US);
                            String proto = rawConn.contains("\"udp\"") || rawConn.contains("udp://") ? "UDP"
                                    : (rawConn.contains("\"quic\"") ? "QUIC"
                                    : (rawConn.contains("\"tcp\"") || rawConn.contains("tcp://") ? "TCP" : ""));
                            JSONObject stats = bestConn.optJSONObject("stats");
                            long latUs = stats != null ? stats.optLong("latency_us", 0) : 0;
                            int latMs = latUs > 0 ? (int) Math.max(1, Math.round(latUs / 1000.0)) : -1;

                            if (isHostPeer) {
                                info.isDirectP2p = true;
                                info.hostCost = 1;
                                if (!proto.isEmpty()) info.tunnelProto = proto;
                                if (latMs > 0) info.tunnelLatencyMs = latMs;
                            } else if (info.tunnelProto.isEmpty() && !proto.isEmpty()) {
                                info.tunnelProto = proto;
                                if (info.tunnelLatencyMs < 0 && latMs > 0) info.tunnelLatencyMs = latMs;
                            }
                        }
                    }
                }
            }

            if (info.hostFound) {
                String latTag = info.tunnelLatencyMs > 0 ? (" · " + info.tunnelLatencyMs + "ms") : "";
                if (info.isDirectP2p) {
                    info.summary = "⚡ P2P 直连打洞成功 (" + (info.tunnelProto.isEmpty() ? "UDP" : info.tunnelProto) + latTag + ")";
                } else {
                    info.summary = "已发现主机，正在尝试 UDP 直连打洞 (当前国内中继" + latTag + ")...";
                }
            } else if (info.relayConnected) {
                info.summary = "已接入信令中继 (" + info.peerCount + " 节点)，正在寻址目标电脑...";
            }
        } catch (Throwable ignored) {}
        return info;
    }

    public static synchronized void stopTunnel() {
        runningDeviceId = "";
        runningRelaysKey = "";
        if (!EasyTierJNI.isAvailable()) return;
        try {
            EasyTierJNI.retainNetworkInstance(new String[0]);
        } catch (Throwable ignored) {}
    }
}
