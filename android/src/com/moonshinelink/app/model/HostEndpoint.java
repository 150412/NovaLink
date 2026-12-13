package com.moonshinelink.app.model;

import android.net.Uri;

import com.moonshinelink.app.net.MoonShineVpnService;

import org.json.JSONObject;

import java.io.Serializable;

public class HostEndpoint implements Serializable {
    public String hostName = "Windows PC";
    public String deviceId = "";
    public String lanIp = "";
    public String tunnelHost = "";   // FRP domain/IP, UPnP public IPv4, or Custom DDNS
    public String publicIpv6 = "";   // Native public IPv6 direct penetration address
    public String overlayVpnIp = ""; // Legacy Tailscale/ZeroTier field (retained for JSON compatibility)
    public String vpnHost = MoonShineVpnService.HOST_VPN_IP; // Built-in MoonShine VPN target IP (10.144.88.1)
    public String macAddress = "";
    public int httpPort = 47989;
    public int httpsPort = 47984;
    public int coordPort = 47991;
    public int rtspPort = 48010;
    public int nativePort = 47995;
    public String auth = "";
    public String acctAuth = "";
    public String customRelays = "";
    public boolean isP2p = false;    // True when user explicitly initiates WAN penetration connect
    public boolean p2pEnabled = true; // PC EasyTier v2.6.4 zero-config P2P hole-punching enabled
    public boolean fromAccountMesh = false;
    public String liveRouteTag = "";
    public int liveLatencyMs = -1;
    public boolean sunshineReady = false;
    public boolean pinned = false;
    public long lastConnectedMs = 0L;

    public String stableKey() {
        if (deviceId != null && !deviceId.isEmpty()) return "id_" + deviceId;
        if (overlayVpnIp != null && !overlayVpnIp.isEmpty()) return "ts_" + overlayVpnIp;
        if (tunnelHost != null && !tunnelHost.isEmpty()) return "th_" + tunnelHost;
        if (publicIpv6 != null && !publicIpv6.isEmpty()) return "v6_" + publicIpv6;
        if (lanIp != null && !lanIp.isEmpty()) return "ip_" + lanIp;
        return "name_" + hostName;
    }

    public String preferredFileTransferHost() {
        if (fromAccountMesh && MoonShineVpnService.isAccountMode() && vpnHost != null && !vpnHost.isEmpty()) {
            return vpnHost;
        }
        if (MoonShineVpnService.isRunningFor(deviceId)) {
            return (vpnHost != null && !vpnHost.isEmpty()) ? vpnHost : MoonShineVpnService.HOST_VPN_IP;
        }
        if (isP2p) {
            if (p2pEnabled && deviceId != null && deviceId.length() == 9) {
                return (vpnHost != null && !vpnHost.isEmpty()) ? vpnHost : MoonShineVpnService.HOST_VPN_IP;
            }
            if (lanIp != null && !lanIp.isEmpty()) return lanIp;
            return "";
        }
        if (lanIp != null && !lanIp.isEmpty()) return lanIp;
        if (p2pEnabled && deviceId != null && deviceId.length() == 9 && MoonShineVpnService.isRunning()) {
            return MoonShineVpnService.HOST_VPN_IP;
        }
        return "";
    }

    public String displayCode() {
        if (deviceId == null || deviceId.length() != 9) return deviceId != null ? deviceId : "";
        return deviceId.substring(0, 3) + " " + deviceId.substring(3, 6) + " " + deviceId.substring(6, 9);
    }

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("hostName", hostName != null ? hostName : "Windows PC");
        o.put("deviceId", deviceId != null ? deviceId : "");
        o.put("lanIp", lanIp != null ? lanIp : "");
        o.put("tunnelHost", tunnelHost != null ? tunnelHost : "");
        o.put("publicIpv6", publicIpv6 != null ? publicIpv6 : "");
        o.put("overlayVpnIp", overlayVpnIp != null ? overlayVpnIp : "");
        o.put("vpnHost", vpnHost != null ? vpnHost : MoonShineVpnService.HOST_VPN_IP);
        o.put("macAddress", macAddress != null ? macAddress : "");
        o.put("httpPort", httpPort);
        o.put("httpsPort", httpsPort);
        o.put("coordPort", coordPort);
        o.put("rtspPort", rtspPort);
        o.put("nativePort", nativePort);
        o.put("auth", auth != null ? auth : "");
        o.put("acctAuth", acctAuth != null ? acctAuth : "");
        o.put("fromAccountMesh", fromAccountMesh);
        o.put("customRelays", customRelays != null ? customRelays : "");
        o.put("isP2p", isP2p);
        o.put("p2pEnabled", p2pEnabled);
        o.put("pinned", pinned);
        o.put("lastConnectedMs", lastConnectedMs);
        return o;
    }

    public static HostEndpoint fromJson(JSONObject o) {
        HostEndpoint ep = new HostEndpoint();
        ep.hostName = o.optString("hostName", "Windows PC");
        ep.deviceId = o.optString("deviceId", "");
        ep.lanIp = o.optString("lanIp", "");
        ep.tunnelHost = o.optString("tunnelHost", "");
        ep.publicIpv6 = o.optString("publicIpv6", "");
        ep.overlayVpnIp = o.optString("overlayVpnIp", "");
        ep.vpnHost = o.optString("vpnHost", MoonShineVpnService.HOST_VPN_IP);
        ep.macAddress = o.optString("macAddress", "");
        ep.httpPort = o.optInt("httpPort", 47989);
        ep.httpsPort = o.optInt("httpsPort", 47984);
        ep.coordPort = o.optInt("coordPort", 47991);
        ep.rtspPort = o.optInt("rtspPort", 48010);
        ep.nativePort = o.optInt("nativePort", 47995);
        ep.auth = o.optString("auth", "");
        ep.acctAuth = o.optString("acctAuth", "");
        ep.fromAccountMesh = o.optBoolean("fromAccountMesh", false);
        ep.customRelays = o.optString("customRelays", "");
        ep.isP2p = o.optBoolean("isP2p", false);
        ep.p2pEnabled = o.optBoolean("p2pEnabled", true);
        ep.pinned = o.optBoolean("pinned", false);
        ep.lastConnectedMs = o.optLong("lastConnectedMs", 0L);
        return ep;
    }

    public static HostEndpoint parseQrOrUrl(String raw) {
        if (raw == null) return null;
        String text = raw.trim();
        if (text.isEmpty()) return null;

        if (text.startsWith("moonshine://") || text.startsWith("moonshinelink://")
                || text.startsWith("http://") || text.startsWith("https://")) {
            try {
                Uri uri = Uri.parse(text);
                HostEndpoint ep = new HostEndpoint();
                String id = uri.getQueryParameter("id");
                if (id != null) ep.deviceId = id.replaceAll("[^0-9]", "");
                String ip = uri.getQueryParameter("ip");
                if (ip != null && !ip.isEmpty()) ep.lanIp = ip;
                else if (text.startsWith("http")) ep.lanIp = uri.getHost() != null ? uri.getHost() : "";
                String th = uri.getQueryParameter("th");
                if (th != null && !th.isEmpty()) ep.tunnelHost = th.trim();
                String v6 = uri.getQueryParameter("ipv6");
                if (v6 != null && !v6.isEmpty()) ep.publicIpv6 = v6.trim().replace("[", "").replace("]", "");
                String mac = uri.getQueryParameter("mac");
                if (mac != null && !mac.isEmpty()) ep.macAddress = mac;
                String ts = uri.getQueryParameter("ts");
                if (ts != null && !ts.isEmpty()) ep.overlayVpnIp = ts.trim();
                String r = uri.getQueryParameter("r");
                if (r != null && !r.isEmpty()) ep.customRelays = r.trim();
                String vip = uri.getQueryParameter("vip");
                if (vip != null && !vip.isEmpty()) ep.vpnHost = vip.trim();
                String vpnParam = uri.getQueryParameter("vpn");
                String p2p = uri.getQueryParameter("p2p");
                if (vpnParam != null) {
                    ep.p2pEnabled = !("0".equals(vpnParam) || "false".equalsIgnoreCase(vpnParam));
                } else {
                    ep.p2pEnabled = !("0".equals(p2p) || "false".equalsIgnoreCase(p2p));
                }
                String name = uri.getQueryParameter("name");
                if (name != null && !name.isEmpty()) ep.hostName = name;
                String auth = uri.getQueryParameter("auth");
                if (auth != null) ep.auth = auth;
                ep.httpPort = parseIntOr(uri.getQueryParameter("hp"), 47989);
                ep.httpsPort = parseIntOr(uri.getQueryParameter("hsp"), 47984);
                ep.coordPort = parseIntOr(uri.getQueryParameter("cp"), 47991);
                ep.rtspPort = parseIntOr(uri.getQueryParameter("rp"), 48010);
                ep.nativePort = parseIntOr(uri.getQueryParameter("np"), 47995);
                ep.sunshineReady = true;
                return ep;
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static int parseIntOr(String val, int defVal) {
        if (val == null || val.isEmpty()) return defVal;
        try { return Integer.parseInt(val); } catch (NumberFormatException e) { return defVal; }
    }
}
