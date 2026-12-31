package com.moonshinelink.app.net;

import com.moonshinelink.app.model.HostEndpoint;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Privacy-Hardened Paired-Host LAN Probe (Zero Unsolicited LAN Scanning!):
 * - NEVER broadcasts UDP discovery packets to find unknown PCs on the local network.
 * - ONLY checks online LAN availability for PCs the user explicitly paired via QR code
 *   or 9-digit Device ID + 6-digit pairing code (authenticated /api/v1/info?auth=...).
 */
public class LanScanner {
    public static final int DISCOVERY_PORT = 47992;

    /** Legacy unauthenticated broadcast scan is intentionally disabled for LAN privacy & security. */
    public static List<HostEndpoint> scan(int timeoutMs) {
        return Collections.emptyList();
    }

    /**
     * Checks LAN reachability ONLY for already-paired hosts carrying a valid auth secret.
     * Unpaired / stranger PCs on the same Wi-Fi are NEVER discovered or added.
     */
    public static List<HostEndpoint> probePairedHosts(List<HostEndpoint> savedHosts, int timeoutMs) {
        if (savedHosts == null || savedHosts.isEmpty()) {
            return Collections.emptyList();
        }
        List<HostEndpoint> candidates = new ArrayList<>();
        for (HostEndpoint ep : savedHosts) {
            if (ep == null) continue;
            String ip = ep.lanIp != null ? ep.lanIp.trim() : "";
            String auth = ep.auth != null ? ep.auth.trim() : "";
            if (!ip.isEmpty() && !ip.contains(":") && !auth.isEmpty()) {
                candidates.add(ep);
            }
        }
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        final CopyOnWriteArrayList<HostEndpoint> online = new CopyOnWriteArrayList<>();
        final CountDownLatch latch = new CountDownLatch(candidates.size());
        final int perHostTimeout = Math.max(450, Math.min(timeoutMs, 1100));

        for (final HostEndpoint saved : candidates) {
            new Thread(() -> {
                try {
                    HostEndpoint probed = probeSinglePairedHost(saved, perHostTimeout);
                    if (probed != null) online.add(probed);
                } finally {
                    latch.countDown();
                }
            }, "NovaLink-PairedProbe").start();
        }

        try {
            latch.await(perHostTimeout + 250L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {}
        return new ArrayList<>(online);
    }

    private static HostEndpoint probeSinglePairedHost(HostEndpoint saved, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            int port = saved.coordPort > 0 ? saved.coordPort : 47991;
            String encAuth = URLEncoder.encode(saved.auth.trim(), "UTF-8");
            URL url = new URL("http://" + saved.lanIp.trim() + ":" + port + "/api/v1/info?auth=" + encAuth);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setUseCaches(false);
            if (conn.getResponseCode() != 200) {
                return null;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[2048];
                int n;
                while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
            }
            JSONObject obj = new JSONObject(new String(baos.toByteArray(), StandardCharsets.UTF_8));
            if (!obj.optBoolean("ok", false)) return null;

            // Verify responding host matches the paired deviceId if known (prevents DHCP IP-reuse mismatch!)
            String respDevId = obj.optString("deviceId", "").replaceAll("[^0-9]", "");
            String savedDevId = saved.deviceId != null ? saved.deviceId.replaceAll("[^0-9]", "") : "";
            if (!savedDevId.isEmpty() && !respDevId.isEmpty() && !savedDevId.equals(respDevId)) {
                return null;
            }

            HostEndpoint ep = new HostEndpoint();
            ep.hostName = obj.optString("hostName", saved.hostName);
            if (ep.hostName == null || ep.hostName.trim().isEmpty()) ep.hostName = saved.hostName;
            ep.deviceId = !respDevId.isEmpty() ? respDevId : saved.deviceId;
            ep.lanIp = saved.lanIp.trim();
            String v6 = obj.optString("publicIpv6", "");
            ep.publicIpv6 = !v6.isEmpty() ? v6 : saved.publicIpv6;
            ep.macAddress = saved.macAddress;
            ep.auth = saved.auth;
            ep.customRelays = saved.customRelays;
            ep.pinned = saved.pinned;
            ep.lastConnectedMs = saved.lastConnectedMs;
            ep.coordPort = obj.optInt("coordPort", port);
            ep.udpPort = obj.optInt("udpPort", saved.udpPort > 0 ? saved.udpPort : UltraLinkProtocol.DEFAULT_UDP_PORT);
            ep.nativePort = saved.nativePort > 0 ? saved.nativePort : 47995;
            ep.sunshineReady = obj.optBoolean("sunshineReady", true);
            ep.isP2p = false;
            return ep;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }
}
