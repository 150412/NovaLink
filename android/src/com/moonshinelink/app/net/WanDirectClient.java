package com.moonshinelink.app.net;

import com.moonshinelink.app.model.HostEndpoint;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * MoonShine UltraLink v7 Zero-VPN Direct P2P Client for Android.
 * Completely replaces MoonShineVpnService & EasyTierJNI:
 *   - ZERO Android VpnService permission popups, ZERO VPN icon, NEVER conflicts with phone proxies!
 *   - Races: LAN UDP -> Direct Public IPv6 P2P -> IPv4 STUN/ICE Hole-Punching (+ Symmetric port spray) -> Optional Custom UDP Relay!
 */
public final class WanDirectClient {
    public interface StatusCallback {
        void onStatus(String msg);
    }

    public static final class UltraLinkSession {
        public final DatagramSocket socket;
        public final InetSocketAddress remoteAddress;
        public final byte[] relayRoomHash; // null if direct P2P/LAN
        public final boolean isWan;
        public final String routeTag;
        public final String routeDetail;
        public final int initialRttMs;
        private final List<DatagramSocket> ownedSockets;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        public UltraLinkSession(
                DatagramSocket socket,
                InetSocketAddress remoteAddress,
                byte[] relayRoomHash,
                boolean isWan,
                String routeTag,
                String routeDetail,
                int initialRttMs,
                List<DatagramSocket> ownedSockets) {
            this.socket = socket;
            this.remoteAddress = remoteAddress;
            this.relayRoomHash = relayRoomHash;
            this.isWan = isWan;
            this.routeTag = routeTag;
            this.routeDetail = routeDetail;
            this.initialRttMs = initialRttMs;
            this.ownedSockets = ownedSockets;
        }

        public void send(byte[] payload) {
            if (closed.get() || payload == null) return;
            try {
                byte[] wire = relayRoomHash != null
                        ? UltraLinkProtocol.wrapRelayPacket(relayRoomHash, payload, 0, payload.length)
                        : payload;
                socket.send(new DatagramPacket(wire, wire.length, remoteAddress));
            } catch (Throwable ignored) {}
        }

        public void close() {
            if (!closed.compareAndSet(false, true)) return;
            for (DatagramSocket s : ownedSockets) {
                try { s.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static final SecureRandom RNG = new SecureRandom();

    private WanDirectClient() {}

    public static List<String> detectAllGlobalIpv6() {
        List<String> nonEui = new ArrayList<>();
        List<String> eui = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet6Address) {
                        if (a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isLoopbackAddress() || a.isMulticastAddress())
                            continue;
                        byte[] b = a.getAddress();
                        if ((b[0] & 0xE0) == 0x20) {
                            String host = a.getHostAddress();
                            if (host != null) {
                                int pct = host.indexOf('%');
                                String clean = pct > 0 ? host.substring(0, pct) : host;
                                if (clean.toLowerCase(Locale.US).contains("ff:fe")) eui.add(clean);
                                else nonEui.add(clean);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        List<String> all = new ArrayList<>(nonEui.size() + eui.size());
        all.addAll(nonEui);
        all.addAll(eui);
        return all;
    }

    /**
     * Detects the EXACT active default-route global IPv6 address selected by the Android kernel
     * (RFC 4941 temporary privacy IPv6 on 5G/Wi-Fi), avoiding EUI-64 vs temporary source-IP mismatch!
     */
    public static String detectActiveGlobalIpv6() {
        try (DatagramSocket probe = new DatagramSocket()) {
            probe.connect(InetAddress.getByName("2400:3200::1"), 53);
            InetAddress local = probe.getLocalAddress();
            if (local instanceof Inet6Address && !local.isLinkLocalAddress() && !local.isSiteLocalAddress() && !local.isLoopbackAddress()) {
                byte[] b = local.getAddress();
                if ((b[0] & 0xE0) == 0x20) {
                    String host = local.getHostAddress();
                    if (host != null) {
                        int pct = host.indexOf('%');
                        return pct > 0 ? host.substring(0, pct) : host;
                    }
                }
            }
        } catch (Throwable ignored) {}
        List<String> all = detectAllGlobalIpv6();
        return all.isEmpty() ? "" : all.get(0);
    }

    public static String detectLocalLanIpv4() {
        String best = "";
        int bestScore = 999;
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() != null ? ni.getName().toLowerCase(Locale.US) : "";
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet") || name.startsWith("ccmni")) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    byte[] b = a.getAddress();
                    int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF;
                    if (b0 == 127 || (b0 == 169 && b1 == 254) || (b0 == 10 && b1 == 144)
                            || (b0 == 198 && (b1 == 18 || b1 == 19)) || (b0 == 28 && b1 == 0)) {
                        continue;
                    }
                    boolean isPrivate = (b0 == 192 && b1 == 168) || b0 == 10 || (b0 == 172 && b1 >= 16 && b1 <= 31);
                    if (!isPrivate) continue;
                    int score = (name.startsWith("wlan") || name.startsWith("eth")) ? 0 : 10;
                    if (score < bestScore) {
                        bestScore = score;
                        best = a.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return best;
    }

    public static String detectLocalGlobalIpv6() {
        return detectActiveGlobalIpv6();
    }

    public static UltraLinkSession connectToHost(HostEndpoint ep, String customRelayOverride, StatusCallback cb) throws Exception {
        return connectToHost(ep, customRelayOverride, cb, null);
    }

    public static UltraLinkSession connectToHost(HostEndpoint ep, String customRelayOverride, StatusCallback cb, AtomicBoolean cancelFlag) throws Exception {
        List<DatagramSocket> owned = new ArrayList<>();
        DatagramSocket udp4 = new DatagramSocket(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0));
        try { udp4.setReceiveBufferSize(4 * 1024 * 1024); udp4.setSendBufferSize(2 * 1024 * 1024); udp4.setTrafficClass(0x88); } catch (Throwable ignored) {}
        owned.add(udp4);

        List<String> allV6 = detectAllGlobalIpv6();
        String myIpv6 = detectActiveGlobalIpv6();
        if (!myIpv6.isEmpty() && !allV6.contains(myIpv6)) {
            allV6.add(0, myIpv6);
        }
        DatagramSocket udp6 = null;
        if (!myIpv6.isEmpty()) {
            try {
                // CRITICAL FIX: Explicitly bind to active global IPv6 (NOT :: wildcard!)
                // so outbound source IPv6 is 100% identical to myIpv6 sent to PC!
                udp6 = new DatagramSocket(new InetSocketAddress(InetAddress.getByName(myIpv6), 0));
                try { udp6.setReceiveBufferSize(4 * 1024 * 1024); udp6.setSendBufferSize(2 * 1024 * 1024); udp6.setTrafficClass(0x88); } catch (Throwable ignored) {}
                owned.add(udp6);
            } catch (Throwable ignored) { udp6 = null; }
        }

        long nonce = Math.abs(RNG.nextLong()) | 1L;
        String nonceHex = String.format(Locale.US, "%016x", nonce);
        int targetPort = ep.udpPort > 0 ? ep.udpPort : UltraLinkProtocol.DEFAULT_UDP_PORT;

        try {
            if (cancelFlag != null && cancelFlag.get()) throw new IllegalStateException("连接已取消");

            // 1. Instant LAN UDP fast-path (ALWAYS probe when lanIp exists so 5G -> Wi-Fi handover upgrades straight to 1ms LAN!)
            //    Exits in <5ms on cellular ENETUNREACH or <=220ms on non-matching LAN.
            if (ep.lanIp != null && !ep.lanIp.trim().isEmpty()) {
                if (cb != null) cb.onStatus("正在检测局域网极速 UDP 直连 (" + ep.lanIp.trim() + ")...");
                try {
                    InetSocketAddress lanAddr = new InetSocketAddress(InetAddress.getByName(ep.lanIp.trim()), targetPort);
                    int rtt = tryDirectPunch(udp4, lanAddr, nonce, null, 240, cancelFlag);
                    if (rtt > 0) {
                        return new UltraLinkSession(udp4, lanAddr, null, false, "⚡ LAN UDP", "局域网极速直连", rtt, owned);
                    }
                } catch (Throwable ignored) {}
            }

            if (cancelFlag != null && cancelFlag.get()) throw new IllegalStateException("连接已取消");

            // 2. Direct saved Public IPv6 fast-path (0 signaling wait if router permits inbound IPv6!)
            if (udp6 != null && ep.publicIpv6 != null && !ep.publicIpv6.trim().isEmpty()) {
                if (cb != null) cb.onStatus("正在尝试 IPv6 直通连接...");
                try {
                    InetSocketAddress v6Addr = new InetSocketAddress(InetAddress.getByName(ep.publicIpv6.trim()), targetPort);
                    int rtt = tryDirectPunch(udp6, v6Addr, nonce, null, 320, cancelFlag);
                    if (rtt > 0) {
                        return new UltraLinkSession(udp6, v6Addr, null, true, "⚡ IPv6 P2P", "IPv6 原生直通", rtt, owned);
                    }
                } catch (Throwable ignored) {}
            }

            String devId = ep.deviceId != null ? ep.deviceId.replaceAll("[^0-9]", "") : "";
            if (devId.length() != 9) {
                throw new IllegalStateException("局域网主机不可达，请扫码或输入 9 位电脑识别码进行异地直连");
            }

            // 3. Probe phone's own STUN IPv4 + NAT type on udp4 (both STUN #1 & #2 for multi-pool CGNAT!)
            if (cb != null) cb.onStatus("正在探测网络 (IPv6 + 国内 STUN 打洞地址)...");
            String[] stunResult = probeStunOnSocket(udp4);
            String myStunV4 = stunResult[0];
            String myNatType = stunResult[1];
            String myStunV4Alt = stunResult.length > 2 ? stunResult[2] : "";
            String myLanIp = detectLocalLanIpv4();
            int myLanPort = udp4.getLocalPort();
            int myV6Port = udp6 != null ? udp6.getLocalPort() : 0;

            // 4. Encrypted MQTT Signaling Rendezvous (PUNCH_REQ -> PUNCH_ACK)
            if (cb != null) cb.onStatus("正在通过加密信令唤醒电脑 " + ep.displayCode() + "...");
            String devTopic = UltraLinkProtocol.SignalingCrypto.deriveDeviceTopic(devId);
            byte[] devKey = UltraLinkProtocol.SignalingCrypto.deriveDeviceKey(devId);
            String clientId = "mb-" + (100000 + RNG.nextInt(899999));

            final CountDownLatch ackLatch = new CountDownLatch(1);
            final AtomicReference<String> ackJsonRef = new AtomicReference<>(null);
            MqttSignalingClient sig = new MqttSignalingClient("ms7m-" + clientId, (topic, payload) -> {
                if ((devTopic + "/ack/" + clientId).equals(topic)) {
                    String plain = UltraLinkProtocol.SignalingCrypto.decryptBase64(devKey, payload);
                    if (plain != null && !plain.isEmpty()) {
                        ackJsonRef.set(plain);
                        ackLatch.countDown();
                    }
                }
            });
            sig.addSubscription(devTopic + "/ack/" + clientId);
            sig.start();

            try {
                long sigStart = System.currentTimeMillis();
                while (!sig.isAnyConnected() && System.currentTimeMillis() - sigStart < 4500) {
                    if (cancelFlag != null && cancelFlag.get()) throw new IllegalStateException("连接已取消");
                    Thread.sleep(80);
                }
                if (!sig.isAnyConnected()) {
                    throw new IllegalStateException("无法连接异地信令节点，请检查手机网络连接");
                }
                // Brief settle so SUBSCRIBE(ack) is processed by broker before PUBLISH(req)
                Thread.sleep(180);

                String effectiveRelay = (customRelayOverride != null && !customRelayOverride.trim().isEmpty())
                        ? customRelayOverride.trim()
                        : (ep.customRelays != null ? ep.customRelays.trim() : "");

                JSONArray v6Arr = new JSONArray();
                for (String v : allV6) v6Arr.put(v);

                long reqTs = System.currentTimeMillis();
                JSONObject req = new JSONObject();
                req.put("clientId", clientId);
                req.put("nonce", nonceHex);
                req.put("ipv6", myIpv6);
                req.put("ipv6List", v6Arr);
                req.put("ipv6Port", myV6Port);
                req.put("lanIp", myLanIp);
                req.put("lanPort", myLanPort);
                req.put("stunIpv4", myStunV4);
                req.put("stunIpv4Alt", myStunV4Alt);
                req.put("natType", myNatType);
                req.put("relayAddr", effectiveRelay);
                req.put("ts", reqTs);
                if (ep.auth != null && !ep.auth.trim().isEmpty()) {
                    String proof = UltraLinkProtocol.SignalingCrypto.computeAuthProofHex(
                            ep.auth.trim(), "punch", clientId, nonceHex, reqTs);
                    req.put("authProof", proof);
                }

                String encReq = UltraLinkProtocol.SignalingCrypto.encryptBase64(devKey, req.toString());
                sig.publish(devTopic + "/req", encReq, false);

                long ackDeadline1 = System.currentTimeMillis() + 2200L;
                while (ackJsonRef.get() == null && System.currentTimeMillis() < ackDeadline1) {
                    if (cancelFlag != null && cancelFlag.get()) throw new IllegalStateException("连接已取消");
                    if (ackLatch.await(100, TimeUnit.MILLISECONDS)) break;
                }
                if (ackJsonRef.get() == null) {
                    if (cancelFlag != null && cancelFlag.get()) throw new IllegalStateException("连接已取消");
                    // Re-encrypt with fresh AES-GCM IV so Windows MultiBrokerSignaling dedup never drops the retry!
                    String encReqRetry = UltraLinkProtocol.SignalingCrypto.encryptBase64(devKey, req.toString());
                    sig.publish(devTopic + "/req", encReqRetry, false);
                    long ackDeadline2 = System.currentTimeMillis() + 4200L;
                    while (ackJsonRef.get() == null && System.currentTimeMillis() < ackDeadline2) {
                        if (cancelFlag != null && cancelFlag.get()) throw new IllegalStateException("连接已取消");
                        if (ackLatch.await(100, TimeUnit.MILLISECONDS)) break;
                    }
                }
                if (ackJsonRef.get() == null) {
                    throw new IllegalStateException("未收到电脑 " + ep.displayCode() + " 响应（请确认电脑已运行NovaLink v7.0+ 且开启异地直连）");
                }
            } finally {
                sig.close();
            }

            JSONObject ack = new JSONObject(ackJsonRef.get());
            if (!ack.optBoolean("ok", true)) {
                throw new IllegalStateException(ack.optString("message", "连接密码错误或未填写，请核对电脑端 6 位访问密码"));
            }
            String hostLan = ack.optString("lanIp", "");
            String hostV6 = ack.optString("ipv6", "");
            List<String> hostV6Candidates = new ArrayList<>();
            if (!hostV6.trim().isEmpty()) hostV6Candidates.add(hostV6.trim());
            JSONArray hostV6Arr = ack.optJSONArray("ipv6List");
            if (hostV6Arr != null) {
                for (int i = 0; i < hostV6Arr.length() && hostV6Candidates.size() < 4; i++) {
                    String cand = hostV6Arr.optString(i, "").trim();
                    if (!cand.isEmpty()) {
                        boolean dup = false;
                        for (String existing : hostV6Candidates) {
                            if (existing.equalsIgnoreCase(cand)) { dup = true; break; }
                        }
                        if (!dup) hostV6Candidates.add(cand);
                    }
                }
            }
            int hostUdpPort = ack.optInt("udpPort", targetPort);
            String hostStunV4 = ack.optString("stunIpv4", "");
            String hostNat = ack.optString("natType", "");
            String hostRelay = ack.optString("relayAddr", "");
            String ackRelayToken = ack.optString("relayToken", "");
            if (ackRelayToken.isEmpty() && ep.relayToken != null) ackRelayToken = ep.relayToken.trim();
            if (hostRelay.isEmpty() && customRelayOverride != null) hostRelay = customRelayOverride.trim();

            if (cb != null) {
                String hint = (!hostV6.isEmpty() && !myIpv6.isEmpty()) ? "IPv6 + IPv4 双栈同步打洞中..." : "IPv4 STUN 同步打洞直连中...";
                cb.onStatus(hint);
            }

            // 5. Parallel Candidate Hole-Punching Race (single receiver per socket -> zero receive() contention!)
            final CountDownLatch winLatch = new CountDownLatch(1);
            final AtomicReference<UltraLinkSession> winnerRef = new AtomicReference<>(null);
            final AtomicBoolean raceDone = new AtomicBoolean(false);

            final DatagramSocket finalUdp6 = udp6;
            final String lanAddrNorm = hostLan;
            InetSocketAddress parsedRelay = null;
            byte[] parsedRelayHash = null;
            if (!hostRelay.isEmpty()) {
                try {
                    String cleanR = hostRelay.contains("://") ? hostRelay.substring(hostRelay.indexOf("://") + 3) : hostRelay;
                    cleanR = cleanR.trim();
                    String rh;
                    int rp = UltraLinkProtocol.DEFAULT_RELAY_PORT;
                    if (cleanR.startsWith("[")) {
                        int rb = cleanR.indexOf(']');
                        if (rb > 0) {
                            rh = cleanR.substring(1, rb);
                            if (rb + 2 < cleanR.length() && cleanR.charAt(rb + 1) == ':') {
                                rp = Integer.parseInt(cleanR.substring(rb + 2).trim());
                            }
                        } else {
                            rh = cleanR.replace("[", "").replace("]", "");
                        }
                    } else {
                        int firstC = cleanR.indexOf(':');
                        int lastC = cleanR.lastIndexOf(':');
                        if (firstC > 0 && firstC == lastC) {
                            rh = cleanR.substring(0, lastC);
                            rp = Integer.parseInt(cleanR.substring(lastC + 1).trim());
                        } else {
                            rh = cleanR;
                        }
                    }
                    parsedRelay = new InetSocketAddress(InetAddress.getByName(rh), rp);
                    parsedRelayHash = UltraLinkProtocol.computeRelayRoomHash(nonce, ackRelayToken);
                } catch (Throwable ignored) {
                    parsedRelay = null;
                    parsedRelayHash = null;
                }
            }
            final InetSocketAddress relayTarget = parsedRelay;
            final byte[] relayRoomHash = parsedRelayHash;
            final boolean relayIsV6 = relayTarget != null && (relayTarget.getAddress() instanceof java.net.Inet6Address);

            List<Thread> rxThreads = new ArrayList<>();
            Thread rx4 = startRaceReceiver(udp4, false, lanAddrNorm,
                    relayIsV6 ? null : relayTarget, relayIsV6 ? null : relayRoomHash, nonce, raceDone, winnerRef, winLatch);
            rxThreads.add(rx4);
            if (finalUdp6 != null) {
                rxThreads.add(startRaceReceiver(finalUdp6, true, "",
                        relayIsV6 ? relayTarget : null, relayIsV6 ? relayRoomHash : null, nonce, raceDone, winnerRef, winLatch));
            }

            // Candidate A: LAN IPv4 (in case phone is actually on same Wi-Fi!)
            if (!hostLan.isEmpty()) {
                spawnPunchSender(udp4, hostLan, hostUdpPort, nonce, null, false, 0, false, raceDone);
            }
            // Candidate B: Native Public IPv6 P2P across ALL host IPv6 candidates (10-30ms, full ISP upload, 2K 120Hz!)
            if (finalUdp6 != null && !hostV6Candidates.isEmpty()) {
                for (String v6Cand : hostV6Candidates) {
                    spawnPunchSender(finalUdp6, v6Cand, hostUdpPort, nonce, null, true, 0, false, raceDone);
                }
            }
            // Candidate C: Direct IPv4 STUN P2P (+ 12-socket birthday punch when phone is Symmetric NAT!)
            if (!hostStunV4.isEmpty()) {
                int c = hostStunV4.lastIndexOf(':');
                if (c > 0) {
                    String h = hostStunV4.substring(0, c);
                    int p = Integer.parseInt(hostStunV4.substring(c + 1));
                    boolean spray = hostNat.toLowerCase(Locale.US).contains("symmetric");
                    spawnPunchSender(udp4, h, p, nonce, null, true, 0, spray, raceDone);
                    if (myNatType.toLowerCase(Locale.US).contains("symmetric")) {
                        for (int bi = 0; bi < 12; bi++) {
                            try {
                                DatagramSocket bs = new DatagramSocket(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0));
                                try { bs.setReceiveBufferSize(2 * 1024 * 1024); bs.setSendBufferSize(2 * 1024 * 1024); } catch (Throwable ignored) {}
                                owned.add(bs);
                                rxThreads.add(startRaceReceiver(bs, false, "", null, null, nonce, raceDone, winnerRef, winLatch));
                                spawnPunchSender(bs, h, p, nonce, null, true, bi * 25, false, raceDone);
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            }
            // Candidate D: Optional Custom Pure-UDP UltraRelay (starts after 2.4s if direct P2P hasn't won!)
            if (relayTarget != null && relayRoomHash != null) {
                DatagramSocket relaySock = relayIsV6 ? finalUdp6 : udp4;
                if (relaySock != null) {
                    spawnPunchSender(relaySock, relayTarget.getAddress().getHostAddress(), relayTarget.getPort(), nonce, relayRoomHash, true, 2400, false, raceDone);
                }
            }

            long punchDeadline = System.currentTimeMillis() + 7200L;
            boolean won = false;
            while (System.currentTimeMillis() < punchDeadline) {
                if (cancelFlag != null && cancelFlag.get()) {
                    raceDone.set(true);
                    throw new IllegalStateException("连接已取消");
                }
                if (winLatch.await(120, TimeUnit.MILLISECONDS)) {
                    won = winnerRef.get() != null;
                    break;
                }
            }
            raceDone.set(true);
            for (Thread t : rxThreads) {
                try { t.join(300); } catch (InterruptedException ignored) {}
            }

            if (won) {
                UltraLinkSession win = winnerRef.get();
                for (DatagramSocket s : owned) {
                    if (s != win.socket) {
                        try { s.close(); } catch (Throwable ignored) {}
                    }
                }
                return win;
            }
            throw new IllegalStateException("直连打洞超时（IPv6: 本机=" + (myIpv6.isEmpty() ? "无" : "有")
                    + "/电脑=" + (hostV6.isEmpty() ? "无" : "有")
                    + " · IPv4 NAT: 本机=" + myNatType + "/电脑=" + hostNat + "）");
        } catch (Exception ex) {
            for (DatagramSocket s : owned) { try { s.close(); } catch (Throwable ignored) {} }
            throw ex;
        }
    }

    private static Thread startRaceReceiver(
            final DatagramSocket sock,
            final boolean isV6,
            final String hostLanIp,
            final InetSocketAddress relayTarget,
            final byte[] relayRoomHash,
            final long nonce,
            final AtomicBoolean raceDone,
            final AtomicReference<UltraLinkSession> winnerRef,
            final CountDownLatch winLatch) {
        Thread rx = new Thread(() -> {
            byte[] buf = new byte[2048];
            DatagramPacket dp = new DatagramPacket(buf, buf.length);
            try { sock.setSoTimeout(60); } catch (Throwable ignored) {}
            while (!raceDone.get() && !sock.isClosed()) {
                try {
                    sock.receive(dp);
                    int off = 0, len = dp.getLength();
                    boolean isRelayed = false;
                    if (len >= 24 && UltraLinkProtocol.readInt32(buf, 0) == UltraLinkProtocol.MAGIC_RELAY) {
                        off = 20; len -= 20;
                        isRelayed = true;
                    }
                    if (len < 24) continue;
                    int magic = UltraLinkProtocol.readInt32(buf, off);
                    if (magic == UltraLinkProtocol.MAGIC_PUNCH_ACK || magic == UltraLinkProtocol.MAGIC_PUNCH) {
                        long rxNonce = UltraLinkProtocol.readInt64(buf, off + 4);
                        if (rxNonce == nonce) {
                            long sentTs = UltraLinkProtocol.readInt64(buf, off + 12);
                            int rtt = magic == UltraLinkProtocol.MAGIC_PUNCH_ACK
                                    ? (int) Math.max(1, Math.min(999, System.currentTimeMillis() - sentTs))
                                    : 18;
                            InetSocketAddress from = new InetSocketAddress(dp.getAddress(), dp.getPort());
                            byte[] winRelay = isRelayed ? relayRoomHash : null;
                            if (magic == UltraLinkProtocol.MAGIC_PUNCH) {
                                byte[] ack = UltraLinkProtocol.buildPunchPacket(true, nonce, sentTs, 0);
                                byte[] wire = winRelay != null ? UltraLinkProtocol.wrapRelayPacket(winRelay, ack, 0, ack.length) : ack;
                                try { sock.send(new DatagramPacket(wire, wire.length, from)); } catch (Throwable ignored) {}
                            }

                            boolean isLan = !isV6 && !isRelayed && !hostLanIp.isEmpty()
                                    && hostLanIp.equals(dp.getAddress().getHostAddress());
                            boolean wan = !isLan;
                            String tag = isV6 ? "⚡ IPv6 P2P"
                                    : (isRelayed ? "☁ UDP 中继" : (isLan ? "⚡ LAN UDP" : "⚡ IPv4 P2P"));
                            String detail = isV6 ? "IPv6 零延迟直连"
                                    : (isRelayed ? "自建极速 UDP 中继" : (isLan ? "局域网直连" : "IPv4 打洞直连"));
                            InetSocketAddress peerAddr = (isRelayed && relayTarget != null) ? relayTarget : from;
                            List<DatagramSocket> singleOwned = new ArrayList<>(1);
                            singleOwned.add(sock);

                            if (winnerRef.compareAndSet(null,
                                    new UltraLinkSession(sock, peerAddr, winRelay, wan, tag, detail, rtt, singleOwned))) {
                                raceDone.set(true);
                                winLatch.countDown();
                            }
                            break;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }, "MS7-RaceRx-" + (isV6 ? "v6" : "v4"));
        rx.start();
        return rx;
    }

    private static void spawnPunchSender(
            final DatagramSocket sock,
            final String host,
            final int port,
            final long nonce,
            final byte[] relayRoom,
            final boolean isWan,
            final int delayMs,
            final boolean sprayPorts,
            final AtomicBoolean raceDone) {
        new Thread(() -> {
            try {
                if (delayMs > 0) {
                    long end = System.currentTimeMillis() + delayMs;
                    while (!raceDone.get() && System.currentTimeMillis() < end) Thread.sleep(50);
                    if (raceDone.get()) return;
                }
                InetAddress addr = InetAddress.getByName(host);
                InetSocketAddress target = new InetSocketAddress(addr, port);

                for (int round = 0; round < 115 && !raceDone.get() && !sock.isClosed(); round++) {
                    byte[] pkt = UltraLinkProtocol.buildPunchPacket(false, nonce, System.currentTimeMillis(), isWan ? 4 : 1);
                    byte[] wire = relayRoom != null ? UltraLinkProtocol.wrapRelayPacket(relayRoom, pkt, 0, pkt.length) : pkt;
                    try { sock.send(new DatagramPacket(wire, wire.length, target)); } catch (Throwable ignored) {}
                    if (sprayPorts) {
                        int d = (round % 48) + 1;
                        if (port + d <= 65535) try { sock.send(new DatagramPacket(wire, wire.length, new InetSocketAddress(addr, port + d))); } catch (Throwable ignored) {}
                        if (port - d >= 1024) try { sock.send(new DatagramPacket(wire, wire.length, new InetSocketAddress(addr, port - d))); } catch (Throwable ignored) {}
                    }
                    Thread.sleep(55);
                }
            } catch (Throwable ignored) {}
        }, "MS7-PunchTx-" + host).start();
    }

    private static int tryDirectPunch(DatagramSocket sock, InetSocketAddress target, long nonce, byte[] relayRoom, int timeoutMs, AtomicBoolean cancelFlag) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        byte[] buf = new byte[2048];
        DatagramPacket dp = new DatagramPacket(buf, buf.length);
        try {
            sock.setSoTimeout(100);
            while (System.currentTimeMillis() < deadline) {
                if (cancelFlag != null && cancelFlag.get()) return -1;
                long now = System.currentTimeMillis();
                byte[] pkt = UltraLinkProtocol.buildPunchPacket(false, nonce, now, 1);
                byte[] wire = relayRoom != null ? UltraLinkProtocol.wrapRelayPacket(relayRoom, pkt, 0, pkt.length) : pkt;
                try {
                    sock.send(new DatagramPacket(wire, wire.length, target));
                } catch (java.io.IOException sendErr) {
                    // Fail fast on ENETUNREACH / EHOSTUNREACH (e.g. probing LAN IP right after switching to 5G!)
                    return -1;
                }
                try {
                    sock.receive(dp);
                    int off = 0, len = dp.getLength();
                    if (len >= 24 && UltraLinkProtocol.readInt32(buf, 0) == UltraLinkProtocol.MAGIC_RELAY) { off = 20; len -= 20; }
                    if (len >= 24) {
                        int m = UltraLinkProtocol.readInt32(buf, off);
                        long rxNonce = UltraLinkProtocol.readInt64(buf, off + 4);
                        if (rxNonce == nonce) {
                            long sentTs = UltraLinkProtocol.readInt64(buf, off + 12);
                            if (m == UltraLinkProtocol.MAGIC_PUNCH_ACK) {
                                return (int) Math.max(1, Math.min(999, System.currentTimeMillis() - sentTs));
                            } else if (m == UltraLinkProtocol.MAGIC_PUNCH) {
                                byte[] ack = UltraLinkProtocol.buildPunchPacket(true, nonce, sentTs, 0);
                                byte[] ackWire = relayRoom != null ? UltraLinkProtocol.wrapRelayPacket(relayRoom, ack, 0, ack.length) : ack;
                                try { sock.send(new DatagramPacket(ackWire, ackWire.length, dp.getAddress(), dp.getPort())); } catch (Throwable ignored) {}
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static String[] probeStunOnSocket(DatagramSocket udp4) {
        List<InetSocketAddress> mapped = new ArrayList<>();
        byte[] buf = new byte[512];
        DatagramPacket dp = new DatagramPacket(buf, buf.length);
        try {
            udp4.setSoTimeout(950);
            for (String[] srv : UltraLinkProtocol.StunHelper.DOMESTIC_STUN) {
                try {
                    InetAddress ip = InetAddress.getByName(srv[0]);
                    if (!(ip instanceof Inet4Address)) continue;
                    int port = Integer.parseInt(srv[1]);
                    byte[] req = UltraLinkProtocol.StunHelper.buildBindingRequest();
                    udp4.send(new DatagramPacket(req, req.length, ip, port));
                    long rxDeadline = System.currentTimeMillis() + 950;
                    while (System.currentTimeMillis() < rxDeadline) {
                        udp4.receive(dp);
                        int rLen = dp.getLength();
                        if (rLen < 20 || !UltraLinkProtocol.StunHelper.isStunResponse(buf, rLen)) continue;
                        boolean txMatch = true;
                        for (int k = 8; k < 20; k++) {
                            if (buf[k] != req[k]) { txMatch = false; break; }
                        }
                        if (!txMatch) continue;
                        InetSocketAddress res = UltraLinkProtocol.StunHelper.parseMappedAddress(buf, rLen);
                        if (res != null) {
                            mapped.add(res);
                        }
                        break;
                    }
                    if (mapped.size() >= 2) break;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}

        if (mapped.isEmpty()) return new String[]{ "", "Unknown", "" };
        String addrStr = mapped.get(0).getAddress().getHostAddress() + ":" + mapped.get(0).getPort();
        String altStr = mapped.size() >= 2
                ? (mapped.get(1).getAddress().getHostAddress() + ":" + mapped.get(1).getPort())
                : "";
        String nat = "Cone";
        if (mapped.size() >= 2) {
            int diff = Math.abs(mapped.get(0).getPort() - mapped.get(1).getPort());
            nat = diff == 0 ? "Cone" : (diff <= 16 ? "SymmetricSeq" : "Symmetric");
        }
        return new String[]{ addrStr, nat, altStr };
    }
}
