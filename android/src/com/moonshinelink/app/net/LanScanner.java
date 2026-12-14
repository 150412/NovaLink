package com.moonshinelink.app.net;

import com.moonshinelink.app.model.HostEndpoint;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class LanScanner {
    public static final int DISCOVERY_PORT = 47992;
    private static final byte[] MAGIC = "MOONSHINE_DISCOVER_V1".getBytes(StandardCharsets.UTF_8);

    public static List<HostEndpoint> scan(int timeoutMs) {
        Map<String, HostEndpoint> found = new LinkedHashMap<>();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(260);

            Set<InetAddress> targets = new LinkedHashSet<>();
            try {
                Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                while (ifaces != null && ifaces.hasMoreElements()) {
                    NetworkInterface ni = ifaces.nextElement();
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    String name = ni.getName() != null ? ni.getName().toLowerCase(Locale.US) : "";
                    // Skip VPN TUN interfaces so LAN broadcasts always go out over real Wi-Fi/Ethernet!
                    if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet") || name.startsWith("ccmni")) {
                        continue;
                    }
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        InetAddress addr = ia.getAddress();
                        if (!(addr instanceof Inet4Address)) continue;
                        String ipStr = addr.getHostAddress();
                        if (ipStr != null && ipStr.startsWith("10.144.")) continue;
                        if (ia.getBroadcast() != null) {
                            targets.add(ia.getBroadcast());
                        }
                    }
                }
            } catch (Exception ignored) {}
            targets.add(InetAddress.getByName("255.255.255.255"));

            // Send 2 spaced waves for reliable discovery on busy 5GHz Wi-Fi routers
            sendWave(socket, targets);
            boolean sentSecondWave = false;
            long start = System.currentTimeMillis();
            long deadline = start + Math.max(800, timeoutMs);
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < deadline) {
                if (!sentSecondWave && (System.currentTimeMillis() - start) >= 280) {
                    sendWave(socket, targets);
                    sentSecondWave = true;
                }
                try {
                    DatagramPacket resp = new DatagramPacket(buf, buf.length);
                    socket.receive(resp);
                    String jsonStr = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8);
                    JSONObject obj = new JSONObject(jsonStr);
                    HostEndpoint ep = new HostEndpoint();
                    ep.hostName = obj.optString("hostName", resp.getAddress().getHostAddress());
                    ep.deviceId = obj.optString("deviceId", "");
                    ep.lanIp = obj.optString("lanIp", resp.getAddress().getHostAddress());
                    String v6 = obj.optString("publicIpv6", "");
                    if (!v6.isEmpty()) ep.publicIpv6 = v6;
                    ep.macAddress = obj.optString("macAddress", "");
                    ep.httpPort = obj.optInt("httpPort", 47989);
                    ep.httpsPort = obj.optInt("httpsPort", 47984);
                    ep.coordPort = obj.optInt("coordPort", 47991);
                    ep.nativePort = obj.optInt("nativePort", 47995);
                    ep.udpPort = obj.optInt("udpPort", UltraLinkProtocol.DEFAULT_UDP_PORT);
                    ep.sunshineReady = obj.optBoolean("sunshineReady", false);
                    ep.isP2p = false;
                    String key = ep.deviceId.isEmpty() ? ep.lanIp : ep.deviceId;
                    found.put(key, ep);
                } catch (Exception e) {
                    // Timeout or parse error
                }
            }
        } catch (Exception ignored) {}
        return new ArrayList<>(found.values());
    }

    private static void sendWave(DatagramSocket socket, Set<InetAddress> targets) {
        for (InetAddress target : targets) {
            try {
                DatagramPacket pkt = new DatagramPacket(MAGIC, MAGIC.length, target, DISCOVERY_PORT);
                socket.send(pkt);
            } catch (Exception ignored) {}
        }
    }
}
