package com.moonshinelink.app.net;

import android.content.Context;
import android.content.SharedPreferences;

import com.moonshinelink.app.model.HostEndpoint;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Persistent store for recently connected & pinned PCs (LAN + P2P + MAC for Wake-on-LAN).
 */
public final class SavedHostsStore {
    private static final String PREFS = "moonshine_saved_hosts_v1";
    private static final String KEY_LIST = "hosts_json";
    private static final int MAX_SAVED = 12;

    private SavedHostsStore() {}

    public static List<HostEndpoint> loadAll(Context ctx) {
        List<HostEndpoint> list = new ArrayList<>();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_LIST, null);
            if (raw != null && !raw.isEmpty()) {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    list.add(HostEndpoint.fromJson(arr.getJSONObject(i)));
                }
            }
        } catch (Throwable ignored) {}
        sortList(list);
        return list;
    }

    public static void saveOrUpdate(Context ctx, HostEndpoint incoming) {
        if (incoming == null) return;
        List<HostEndpoint> list = loadAll(ctx);
        String key = incoming.stableKey();
        HostEndpoint existing = null;
        for (HostEndpoint h : list) {
            if (h.stableKey().equals(key)) {
                existing = h;
                break;
            }
        }
        if (existing != null) {
            if (incoming.hostName != null && !incoming.hostName.isEmpty() && !incoming.hostName.startsWith("远程电脑 ")) {
                existing.hostName = incoming.hostName;
            }
            if (incoming.lanIp != null && !incoming.lanIp.isEmpty()) existing.lanIp = incoming.lanIp;
            if (incoming.tunnelHost != null && !incoming.tunnelHost.isEmpty()) existing.tunnelHost = incoming.tunnelHost;
            if (incoming.publicIpv6 != null && !incoming.publicIpv6.isEmpty()) existing.publicIpv6 = incoming.publicIpv6;
            if (incoming.stunIpv4 != null && !incoming.stunIpv4.isEmpty()) existing.stunIpv4 = incoming.stunIpv4;
            if (incoming.deviceId != null && !incoming.deviceId.isEmpty()) existing.deviceId = incoming.deviceId;
            if (incoming.macAddress != null && !incoming.macAddress.isEmpty()) existing.macAddress = incoming.macAddress;
            if (incoming.auth != null && !incoming.auth.isEmpty()) existing.auth = incoming.auth;
            if (incoming.customRelays != null && !incoming.customRelays.isEmpty()) existing.customRelays = incoming.customRelays;
            if (incoming.relayToken != null && !incoming.relayToken.isEmpty()) existing.relayToken = incoming.relayToken;
            existing.httpPort = incoming.httpPort;
            existing.httpsPort = incoming.httpsPort;
            existing.coordPort = incoming.coordPort;
            existing.rtspPort = incoming.rtspPort;
            if (incoming.nativePort > 0) existing.nativePort = incoming.nativePort;
            if (incoming.udpPort > 0) existing.udpPort = incoming.udpPort;
            existing.isP2p = incoming.isP2p;
            existing.p2pEnabled = incoming.p2pEnabled;
            existing.lastConnectedMs = System.currentTimeMillis();
        } else {
            HostEndpoint copy = new HostEndpoint();
            copy.hostName = incoming.hostName;
            copy.deviceId = incoming.deviceId;
            copy.lanIp = incoming.lanIp;
            copy.tunnelHost = incoming.tunnelHost;
            copy.publicIpv6 = incoming.publicIpv6;
            copy.stunIpv4 = incoming.stunIpv4;
            copy.macAddress = incoming.macAddress;
            copy.httpPort = incoming.httpPort;
            copy.httpsPort = incoming.httpsPort;
            copy.coordPort = incoming.coordPort;
            copy.rtspPort = incoming.rtspPort;
            copy.nativePort = incoming.nativePort > 0 ? incoming.nativePort : NativeStreamClient.DEFAULT_TCP_PORT;
            copy.udpPort = incoming.udpPort > 0 ? incoming.udpPort : UltraLinkProtocol.DEFAULT_UDP_PORT;
            copy.auth = incoming.auth;
            copy.customRelays = incoming.customRelays;
            copy.relayToken = incoming.relayToken;
            copy.isP2p = incoming.isP2p;
            copy.p2pEnabled = incoming.p2pEnabled;
            copy.pinned = incoming.pinned;
            copy.lastConnectedMs = System.currentTimeMillis();
            list.add(0, copy);
        }
        sortList(list);
        while (list.size() > MAX_SAVED) {
            list.remove(list.size() - 1);
        }
        persist(ctx, list);
    }

    public static void updateMacAndName(Context ctx, String key, String newName, String newMac) {
        List<HostEndpoint> list = loadAll(ctx);
        for (HostEndpoint h : list) {
            if (h.stableKey().equals(key)) {
                if (newName != null && !newName.trim().isEmpty()) h.hostName = newName.trim();
                if (newMac != null) h.macAddress = newMac.trim().toUpperCase();
                break;
            }
        }
        persist(ctx, list);
    }

    public static void togglePin(Context ctx, String key) {
        List<HostEndpoint> list = loadAll(ctx);
        for (HostEndpoint h : list) {
            if (h.stableKey().equals(key)) {
                h.pinned = !h.pinned;
                break;
            }
        }
        sortList(list);
        persist(ctx, list);
    }

    public static void remove(Context ctx, String key) {
        List<HostEndpoint> list = loadAll(ctx);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).stableKey().equals(key)) {
                list.remove(i);
            }
        }
        persist(ctx, list);
    }

    private static void sortList(List<HostEndpoint> list) {
        Collections.sort(list, (a, b) -> {
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            return Long.compare(b.lastConnectedMs, a.lastConnectedMs);
        });
    }

    private static void persist(Context ctx, List<HostEndpoint> list) {
        try {
            JSONArray arr = new JSONArray();
            for (HostEndpoint h : list) {
                arr.put(h.toJson());
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LIST, arr.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }
}
