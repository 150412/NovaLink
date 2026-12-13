package com.moonshinelink.app.net;

import android.os.Build;

import com.easytier.jni.EasyTierJNI;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * EasyTier v2.6.4 TOML builder, verified Beijing/Shanghai/Nanjing ultra-low-latency relay manager,
 * and live Account Mesh PC peer discovery for MoonShineVpnService.
 */
public final class P2pTunnelManager {
    public static final String INSTANCE_NAME = "moonshine-vpn";
    public static final String HOST_VIRTUAL_IP = "10.144.88.1";

    public static final String RELAY_SHANGHAI = "udp://1.117.47.174:11010,tcp://1.117.47.174:11010";
    public static final String RELAY_NANJING  = "udp://1.13.173.155:11010,tcp://1.13.173.155:11010,tcp://1.13.18.126:11010";
    public static final String RELAY_BEIJING  = "udp://1.14.63.143:11010,tcp://1.14.63.143:11010";

    public static final String DEFAULT_RELAYS =
            "udp://1.117.47.174:11010,tcp://1.117.47.174:11010," +
            "udp://1.13.173.155:11010,tcp://1.13.173.155:11010," +
            "udp://1.14.63.143:11010,tcp://1.14.63.143:11010," +
            "tcp://easytier.weiai.org.cn:11010";

    private P2pTunnelManager() {}

    public static String getRelaysForRegion(String region) {
        if (region == null) return DEFAULT_RELAYS;
        switch (region.toLowerCase(Locale.US)) {
            case "shanghai": return RELAY_SHANGHAI + "," + RELAY_NANJING;
            case "nanjing":  return RELAY_NANJING + "," + RELAY_SHANGHAI;
            case "beijing":  return RELAY_BEIJING + "," + RELAY_SHANGHAI;
            default:         return DEFAULT_RELAYS;
        }
    }

    public static class AccountPcPeer {
        public String deviceId = "";
        public String vpnIp = "";
        public int coordPort = 47991;
        public boolean isDirectP2p = false;
        public int latencyMs = -1;
        public String tunnelProto = "";
    }

    public static class ProgressInfo {
        public boolean relayConnected = false;
        public boolean hostFound = false;
        public boolean isDirectP2p = false;
        public int hostCost = 99;
        public int tunnelLatencyMs = -1;
        public String tunnelProto = "";
        public int peerCount = 0;
        public String summary = "正在接入沪/宁/京低延迟节点并打洞直连...";

        public String hudBadge() {
            String proto = !tunnelProto.isEmpty() ? (" " + tunnelProto) : "";
            if (isDirectP2p) {
                return "⚡VPN P2P" + proto;
            }
            return "☁国内低延迟中继" + proto;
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
                sb.append(String.format(Locale.US, "%02x", digest[i] & 0xFF));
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
            if (low.contains("public.easytier.top") || low.contains("public.easytier.cn") || low.contains("225284.xyz")) {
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

    public static String buildVpnToml(String deviceId, String clientVirtualIp, String customRelays) {
        return buildMeshToml(
                deriveNetworkName(deviceId),
                deriveNetworkSecret(deviceId),
                clientVirtualIp,
                24,
                customRelays);
    }

    public static String buildAccountVpnToml(String netName, String netSecret, String clientVirtualIp, String customRelays) {
        return buildMeshToml(netName, netSecret, clientVirtualIp, 16, customRelays);
    }

    private static String buildMeshToml(String netName, String netSecret, String clientVirtualIp, int prefixLen, String customRelays) {
        List<String> relays = parseRelayList(customRelays);
        String safeModel = (Build.MODEL != null ? Build.MODEL : "Android").replaceAll("[^A-Za-z0-9_-]", "");
        if (safeModel.length() > 16) safeModel = safeModel.substring(0, 16);
        String ipv4Field = clientVirtualIp.contains("/") ? clientVirtualIp : (clientVirtualIp + "/" + prefixLen);

        StringBuilder sb = new StringBuilder();
        sb.append("instance_name = \"").append(INSTANCE_NAME).append("\"\n");
        sb.append("hostname = \"MSMB-").append(safeModel).append("\"\n");
        sb.append("ipv4 = \"").append(ipv4Field).append("\"\n");
        sb.append("dhcp = false\n");
        sb.append("listeners = [\"udp://0.0.0.0:0\", \"tcp://0.0.0.0:0\"]\n");
        sb.append("stun_servers = [\"stun.miwifi.com:3478\", \"stun.chat.bilibili.com:3478\", \"stun.hitv.com:3478\"]\n\n");
        sb.append("[network_identity]\n");
        sb.append("network_name = \"").append(netName).append("\"\n");
        sb.append("network_secret = \"").append(netSecret).append("\"\n\n");
        for (String relay : relays) {
            sb.append("[[peer]]\n");
            sb.append("uri = \"").append(relay).append("\"\n\n");
        }

        sb.append("[flags]\n");
        sb.append("default_protocol = \"udp\"\n");
        sb.append("no_tun = false\n");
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

    /**
     * Discovers all online Windows PCs logged into the same Account Mesh (hostname: MSPC-{9digit}-{coordPort}).
     */
    public static List<AccountPcPeer> discoverAccountPcPeers() {
        List<AccountPcPeer> result = new ArrayList<>();
        if (!EasyTierJNI.isAvailable()) return result;
        try {
            String json = EasyTierJNI.collectNetworkInfos();
            if (json == null || json.isEmpty()) return result;
            JSONObject root = new JSONObject(json);
            JSONObject map = root.optJSONObject("map");
            JSONObject inst = (map != null && map.has(INSTANCE_NAME)) ? map.optJSONObject(INSTANCE_NAME) : null;
            if (inst == null) return result;

            JSONArray routes = inst.optJSONArray("routes");
            JSONArray peers = inst.optJSONArray("peers");
            if (routes == null) return result;

            for (int i = 0; i < routes.length(); i++) {
                JSONObject r = routes.optJSONObject(i);
                if (r == null) continue;
                String hn = r.optString("hostname", "");
                if (!hn.startsWith("MSPC-")) continue;

                String ip = extractIpv4FromRoute(r);
                if (ip == null || ip.isEmpty()) continue;

                String[] parts = hn.split("-");
                String devId = parts.length >= 2 ? parts[1].replaceAll("[^0-9]", "") : "";
                int cp = 47991;
                if (parts.length >= 3) {
                    try { cp = Integer.parseInt(parts[2]); } catch (Throwable ignored) {}
                }

                AccountPcPeer p = new AccountPcPeer();
                p.deviceId = devId;
                p.vpnIp = ip;
                p.coordPort = cp;
                int cost = r.optInt("cost", 2);
                p.isDirectP2p = (cost <= 1);
                long peerId = r.optLong("peer_id", -1L);
                if (peers != null && peerId > 0) {
                    fillPeerLatency(peers, peerId, p);
                }
                result.add(p);
            }
        } catch (Throwable ignored) {}
        return result;
    }

    private static String extractIpv4FromRoute(JSONObject r) {
        try {
            Object addrObj = r.opt("ipv4_addr");
            if (addrObj instanceof String) {
                String s = ((String) addrObj).trim();
                int slash = s.indexOf('/');
                return slash > 0 ? s.substring(0, slash) : s;
            }
            if (addrObj instanceof JSONObject) {
                JSONObject jo = (JSONObject) addrObj;
                JSONObject inner = jo.optJSONObject("address");
                long addr = inner != null ? inner.optLong("addr", 0L) : jo.optLong("addr", 0L);
                if (addr != 0L) {
                    return ((addr >>> 24) & 0xFF) + "." + ((addr >>> 16) & 0xFF) + "." + ((addr >>> 8) & 0xFF) + "." + (addr & 0xFF);
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static void fillPeerLatency(JSONArray peers, long peerId, AccountPcPeer out) {
        for (int i = 0; i < peers.length(); i++) {
            JSONObject po = peers.optJSONObject(i);
            if (po == null || po.optLong("peer_id", -2L) != peerId) continue;
            JSONArray conns = po.optJSONArray("conns");
            if (conns != null && conns.length() > 0) {
                JSONObject c0 = conns.optJSONObject(0);
                if (c0 != null) {
                    String raw = c0.toString().toLowerCase(Locale.US);
                    out.tunnelProto = raw.contains("\"udp\"") || raw.contains("udp://") ? "UDP"
                            : (raw.contains("\"quic\"") ? "QUIC" : "TCP");
                    JSONObject stats = c0.optJSONObject("stats");
                    if (stats != null) {
                        long us = stats.optLong("latency_us", 0L);
                        if (us > 0) out.latencyMs = (int) Math.max(1L, Math.round(us / 1000.0));
                    }
                    out.isDirectP2p = true;
                }
            }
            break;
        }
    }

    public static ProgressInfo inspectProgress() {
        return inspectProgressForIp(HOST_VIRTUAL_IP);
    }

    public static ProgressInfo inspectProgressForIp(String targetVpnIp) {
        String needleIp = (targetVpnIp != null && !targetVpnIp.trim().isEmpty()) ? targetVpnIp.trim() : HOST_VIRTUAL_IP;
        ProgressInfo info = new ProgressInfo();
        if (!EasyTierJNI.isAvailable()) return info;
        try {
            String json = EasyTierJNI.collectNetworkInfos();
            if (json == null || json.isEmpty()) return info;

            JSONObject root = new JSONObject(json);
            JSONObject map = root.optJSONObject("map");
            JSONObject inst = (map != null && map.has(INSTANCE_NAME)) ? map.optJSONObject(INSTANCE_NAME) : null;
            if (inst == null) return info;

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
                    String rip = extractIpv4FromRoute(r);
                    if (needleIp.equals(rip) || r.toString().contains(needleIp)) {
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

            if (peers != null) {
                for (int i = 0; i < peers.length(); i++) {
                    JSONObject p = peers.optJSONObject(i);
                    if (p == null) continue;
                    String peerHostName = p.optString("hostname", "");
                    if (peerHostName.startsWith("PublicServer") || p.toString().contains("PublicServer")) continue;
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
                    info.summary = "⚡ VPN 同网段 P2P 直连 (" + (info.tunnelProto.isEmpty() ? "UDP" : info.tunnelProto) + latTag + ")";
                } else {
                    info.summary = "已加入同网段 VPN，正在尝试 P2P 直连 (沪宁京低延迟中继" + latTag + ")...";
                }
            } else if (info.relayConnected) {
                info.summary = "已接入国内节点 (" + info.peerCount + " 节点)，正在寻址电脑 (" + needleIp + ")...";
            }
        } catch (Throwable ignored) {}
        return info;
    }

    public static synchronized void stopTunnel() {
        if (!EasyTierJNI.isAvailable()) return;
        try {
            EasyTierJNI.retainNetworkInstance(new String[0]);
        } catch (Throwable ignored) {}
    }
}
