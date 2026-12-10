package com.moonshinelink.app.net;

import com.moonshinelink.app.model.HostEndpoint;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class LanScanner {
    public static final int DISCOVERY_PORT = 47992;
    private static final byte[] MAGIC = "MOONSHINE_DISCOVER_V1".getBytes(StandardCharsets.UTF_8);

    public static List<HostEndpoint> scan(int timeoutMs) {
        Map<String, HostEndpoint> found = new LinkedHashMap<>();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(300);

            List<InetAddress> targets = new ArrayList<>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            try {
                Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                while (ifaces != null && ifaces.hasMoreElements()) {
                    NetworkInterface ni = ifaces.nextElement();
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        if (ia.getBroadcast() != null) {
                            targets.add(ia.getBroadcast());
                        }
                    }
                }
            } catch (Exception ignored) {}

            for (InetAddress target : targets) {
                try {
                    DatagramPacket pkt = new DatagramPacket(MAGIC, MAGIC.length, target, DISCOVERY_PORT);
                    socket.send(pkt);
                } catch (Exception ignored) {}
            }

            long deadline = System.currentTimeMillis() + timeoutMs;
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < deadline) {
                try {
                    DatagramPacket resp = new DatagramPacket(buf, buf.length);
                    socket.receive(resp);
                    String jsonStr = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8);
                    JSONObject obj = new JSONObject(jsonStr);
                    HostEndpoint ep = new HostEndpoint();
                    ep.hostName = obj.optString("hostName", resp.getAddress().getHostAddress());
                    ep.deviceId = obj.optString("deviceId", "");
                    ep.lanIp = obj.optString("lanIp", resp.getAddress().getHostAddress());
                    ep.macAddress = obj.optString("macAddress", "");
                    ep.httpPort = obj.optInt("httpPort", 47989);
                    ep.httpsPort = obj.optInt("httpsPort", 47984);
                    ep.coordPort = obj.optInt("coordPort", 47991);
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
}
