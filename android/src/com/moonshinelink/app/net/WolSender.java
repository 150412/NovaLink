package com.moonshinelink.app.net;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * Wake-on-LAN (WoL) UDP Magic Packet sender (Ports 9 & 7 across global + subnet broadcast).
 */
public final class WolSender {
    private WolSender() {}

    public static void sendMagicPacket(String macAddress) throws Exception {
        byte[] macBytes = parseMac(macAddress);
        byte[] packet = new byte[6 + 16 * 6];
        for (int i = 0; i < 6; i++) packet[i] = (byte) 0xFF;
        for (int i = 6; i < packet.length; i += 6) {
            System.arraycopy(macBytes, 0, packet, i, 6);
        }

        List<InetAddress> targets = new ArrayList<>();
        targets.add(InetAddress.getByName("255.255.255.255"));
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (ia.getBroadcast() != null) targets.add(ia.getBroadcast());
                }
            }
        } catch (Throwable ignored) {}

        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            for (InetAddress addr : targets) {
                try {
                    socket.send(new DatagramPacket(packet, packet.length, addr, 9));
                    socket.send(new DatagramPacket(packet, packet.length, addr, 7));
                } catch (Throwable ignored) {}
            }
        }
    }

    public static byte[] parseMac(String raw) {
        if (raw == null) throw new IllegalArgumentException("MAC 地址不能为空");
        String hex = raw.replaceAll("[^0-9A-Fa-f]", "");
        if (hex.length() != 12) {
            throw new IllegalArgumentException("MAC 地址格式无效，示例: AA:BB:CC:DD:EE:FF");
        }
        byte[] out = new byte[6];
        for (int i = 0; i < 6; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
