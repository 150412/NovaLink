package com.moonshinelink.app.net;

import android.util.Base64;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Bit-exact Android counterpart of C# UltraLinkProtocol.cs:
 *   - Unified UDP wire headers (M7PN/M7PA/M7KA/M7KR/M7RL/M7RC/M7RA/M7IN/M7VD/M7FC/M7NK/M7ID/M7AU)
 *   - AES-256-GCM signaling encryption (compatible with C# AesGcm)
 *   - RFC 5389 STUN Binding Request/Response helper
 *   - 0-RTT XOR-FEC single-packet recovery (with 2-byte length prefix)
 *   - Reliable ordered UDP control/input/RPC channel (M7RC/M7RA with SACK + fragmentation)
 */
public final class UltraLinkProtocol {
    public static final int DEFAULT_UDP_PORT = 47996;
    public static final int DEFAULT_RELAY_PORT = 47997;
    public static final int MAX_VIDEO_PAYLOAD = 1160;
    public static final int MAX_RELIABLE_PAYLOAD = 1150;

    public static final int MAGIC_PUNCH     = 0x4D37504E; // "M7PN"
    public static final int MAGIC_PUNCH_ACK = 0x4D375041; // "M7PA"
    public static final int MAGIC_KEEPALIVE = 0x4D374B41; // "M7KA"
    public static final int MAGIC_KA_ACK    = 0x4D374B52; // "M7KR"
    public static final int MAGIC_RELAY     = 0x4D37524C; // "M7RL"
    public static final int MAGIC_REL_CTRL  = 0x4D375243; // "M7RC"
    public static final int MAGIC_REL_ACK   = 0x4D375241; // "M7RA"
    public static final int MAGIC_INPUT     = 0x4D37494E; // "M7IN"
    public static final int MAGIC_VIDEO     = 0x4D375644; // "M7VD"
    public static final int MAGIC_FEC       = 0x4D374643; // "M7FC"
    public static final int MAGIC_NACK      = 0x4D374E4B; // "M7NK"
    public static final int MAGIC_IDR       = 0x4D374944; // "M7ID"
    public static final int MAGIC_AUDIO     = 0x4D374155; // "M7AU"

    public static final byte MSG_HELLO     = 0x01;
    public static final byte MSG_WELCOME   = 0x02;
    public static final byte MSG_INPUT_REL = 0x05;
    public static final byte MSG_REQ_IDR   = 0x06;
    public static final byte MSG_RECONFIG  = 0x07;
    public static final byte MSG_RPC_REQ   = 0x10;
    public static final byte MSG_RPC_RESP  = 0x11;
    public static final byte MSG_CLOSE     = 0x1F;

    private static final SecureRandom RNG = new SecureRandom();

    private UltraLinkProtocol() {}

    public static int readInt32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    public static long readUInt32(byte[] b, int off) {
        return readInt32(b, off) & 0xFFFFFFFFL;
    }

    public static int readUInt16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    public static long readInt64(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[off + i] & 0xFFL);
        return v;
    }

    public static void writeInt32(byte[] b, int off, int v) {
        b[off]     = (byte) ((v >>> 24) & 0xFF);
        b[off + 1] = (byte) ((v >>> 16) & 0xFF);
        b[off + 2] = (byte) ((v >>> 8) & 0xFF);
        b[off + 3] = (byte) (v & 0xFF);
    }

    public static void writeUInt16(byte[] b, int off, int v) {
        b[off]     = (byte) ((v >>> 8) & 0xFF);
        b[off + 1] = (byte) (v & 0xFF);
    }

    public static void writeInt64(byte[] b, int off, long v) {
        for (int i = 7; i >= 0; i--) {
            b[off + i] = (byte) (v & 0xFFL);
            v >>>= 8;
        }
    }

    public static byte[] buildPunchPacket(boolean isAck, long sessionNonce, long timestampMs, int candidateTag) {
        byte[] pkt = new byte[24];
        writeInt32(pkt, 0, isAck ? MAGIC_PUNCH_ACK : MAGIC_PUNCH);
        writeInt64(pkt, 4, sessionNonce);
        writeInt64(pkt, 12, timestampMs);
        writeInt32(pkt, 20, candidateTag);
        return pkt;
    }

    public static byte[] buildKeepalivePacket(boolean isAck, int connId, long timestampMs) {
        byte[] pkt = new byte[16];
        writeInt32(pkt, 0, isAck ? MAGIC_KA_ACK : MAGIC_KEEPALIVE);
        writeInt32(pkt, 4, connId);
        writeInt64(pkt, 8, timestampMs);
        return pkt;
    }

    public static byte[] buildKeepalivePacket(boolean isAck, int connId, long timestampMs, int measuredRttMs) {
        return buildKeepalivePacket(isAck, connId, timestampMs, measuredRttMs, false);
    }

    public static byte[] buildKeepalivePacket(boolean isAck, int connId, long timestampMs, int measuredRttMs, boolean need3dCursorProbe) {
        byte[] pkt = new byte[21];
        writeInt32(pkt, 0, isAck ? MAGIC_KA_ACK : MAGIC_KEEPALIVE);
        writeInt32(pkt, 4, connId);
        writeInt64(pkt, 8, timestampMs);
        writeInt32(pkt, 16, Math.max(1, Math.min(4999, measuredRttMs)));
        pkt[20] = (byte) (need3dCursorProbe ? 1 : 0);
        return pkt;
    }

    public static byte[] wrapRelayPacket(byte[] roomHash16, byte[] inner, int innerOff, int innerLen) {
        byte[] pkt = new byte[20 + innerLen];
        writeInt32(pkt, 0, MAGIC_RELAY);
        System.arraycopy(roomHash16, 0, pkt, 4, Math.min(16, roomHash16.length));
        System.arraycopy(inner, innerOff, pkt, 20, innerLen);
        return pkt;
    }

    public static byte[] computeRelayRoomHash(long sessionNonce, String token) {
        String hex = String.format(Locale.US, "%016x", sessionNonce);
        byte[] full = sha256("ms7-relay:" + hex + ":" + (token != null ? token : ""));
        return Arrays.copyOf(full, 16);
    }

    public static byte[] sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new byte[32];
        }
    }

    public static String sha256Hex(String s) {
        byte[] d = sha256(s);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        return sb.toString();
    }

    // ==================== AES-256-GCM SIGNALING CRYPTO ====================

    public static final class SignalingCrypto {
        public static String deriveDeviceTopic(String deviceId) {
            String clean = deviceId != null ? deviceId.replaceAll("[^0-9]", "") : "";
            return "ms7/d/" + sha256Hex("ms7-dev-t:" + clean).substring(0, 16);
        }

        public static byte[] deriveDeviceKey(String deviceId) {
            String clean = deviceId != null ? deviceId.replaceAll("[^0-9]", "") : "";
            return sha256("ms7-dev-k:" + clean);
        }

        public static String encryptBase64(byte[] key32, String plaintextJson) {
            try {
                byte[] nonce = new byte[12];
                RNG.nextBytes(nonce);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key32, "AES"), new GCMParameterSpec(128, nonce));
                byte[] ctWithTag = c.doFinal(plaintextJson.getBytes(StandardCharsets.UTF_8));
                byte[] combined = new byte[12 + ctWithTag.length];
                System.arraycopy(nonce, 0, combined, 0, 12);
                System.arraycopy(ctWithTag, 0, combined, 12, ctWithTag.length);
                return Base64.encodeToString(combined, Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            }
        }

        public static String decryptBase64(byte[] key32, String base64Payload) {
            try {
                byte[] combined = Base64.decode(base64Payload.trim(), Base64.DEFAULT);
                if (combined.length < 28) return null;
                byte[] nonce = Arrays.copyOfRange(combined, 0, 12);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key32, "AES"), new GCMParameterSpec(128, nonce));
                byte[] plain = c.doFinal(combined, 12, combined.length - 12);
                return new String(plain, StandardCharsets.UTF_8);
            } catch (Exception e) {
                return null;
            }
        }
    }

    // ==================== RFC 5389 STUN HELPER ====================

    public static final class StunHelper {
        public static final String[][] DOMESTIC_STUN = {
                { "stun.douyucdn.cn", "18000" },
                { "stun.hitv.com", "3478" },
                { "stun.chat.bilibili.com", "3478" },
                { "stun.miwifi.com", "3478" }
        };

        public static byte[] buildBindingRequest() {
            byte[] req = new byte[20];
            req[0] = 0x00; req[1] = 0x01;
            req[4] = 0x21; req[5] = 0x12; req[6] = (byte) 0xA4; req[7] = 0x42;
            byte[] tx = new byte[12];
            RNG.nextBytes(tx);
            System.arraycopy(tx, 0, req, 8, 12);
            return req;
        }

        public static boolean isStunResponse(byte[] buf, int len) {
            return len >= 20 && buf[0] == 0x01 && buf[1] == 0x01
                    && buf[4] == 0x21 && buf[5] == 0x12 && (buf[6] & 0xFF) == 0xA4 && buf[7] == 0x42;
        }

        public static InetSocketAddress parseMappedAddress(byte[] buf, int len) {
            if (!isStunResponse(buf, len)) return null;
            int msgLen = readUInt16(buf, 2);
            int end = Math.min(len, 20 + msgLen);
            int idx = 20;
            InetSocketAddress fallback = null;
            try {
                while (idx + 4 <= end) {
                    int attrType = readUInt16(buf, idx);
                    int attrLen = readUInt16(buf, idx + 2);
                    idx += 4;
                    if (idx + attrLen > end) break;
                    if (attrType == 0x0020 && attrLen >= 8) {
                        int fam = buf[idx + 1] & 0xFF;
                        int port = readUInt16(buf, idx + 2) ^ 0x2112;
                        if (fam == 1) {
                            byte[] ip = new byte[]{
                                    (byte) (buf[idx + 4] ^ 0x21),
                                    (byte) (buf[idx + 5] ^ 0x12),
                                    (byte) (buf[idx + 6] ^ 0xA4),
                                    (byte) (buf[idx + 7] ^ 0x42)
                            };
                            return new InetSocketAddress(InetAddress.getByAddress(ip), port);
                        } else if (fam == 2 && attrLen >= 20) {
                            byte[] ip = new byte[16];
                            for (int k = 0; k < 16; k++) ip[k] = (byte) (buf[idx + 4 + k] ^ buf[4 + k]);
                            return new InetSocketAddress(InetAddress.getByAddress(ip), port);
                        }
                    } else if (attrType == 0x0001 && attrLen >= 8 && (buf[idx + 1] & 0xFF) == 1) {
                        int port = readUInt16(buf, idx + 2);
                        byte[] ip = Arrays.copyOfRange(buf, idx + 4, idx + 8);
                        fallback = new InetSocketAddress(InetAddress.getByAddress(ip), port);
                    }
                    idx += (attrLen + 3) & ~3;
                }
            } catch (Throwable ignored) {}
            return fallback;
        }
    }

    // ==================== 0-RTT XOR-FEC RECOVERY ====================

    public static final class XorFecCodec {
        public static byte[] recoverMissing(byte[][] groupPackets, byte[] parity) {
            if (parity == null || parity.length < 2) return null;
            int missing = -1;
            for (int i = 0; i < groupPackets.length; i++) {
                if (groupPackets[i] == null) {
                    if (missing >= 0) return null;
                    missing = i;
                }
            }
            if (missing < 0) return null;

            byte[] acc = Arrays.copyOf(parity, parity.length);
            for (int i = 0; i < groupPackets.length; i++) {
                if (i == missing) continue;
                byte[] p = groupPackets[i];
                int len = p.length;
                acc[0] ^= (byte) ((len >>> 8) & 0xFF);
                acc[1] ^= (byte) (len & 0xFF);
                int lim = Math.min(len, acc.length - 2);
                for (int j = 0; j < lim; j++) {
                    acc[2 + j] ^= p[j];
                }
            }
            int recLen = ((acc[0] & 0xFF) << 8) | (acc[1] & 0xFF);
            if (recLen < 0 || recLen > acc.length - 2) return null;
            return Arrays.copyOfRange(acc, 2, 2 + recLen);
        }

        /**
         * Pooled-buffer overload: recovers single missing packet using explicit per-packet lengths
         * into a caller-supplied pooled buffer (zero extra array allocations!). Returns recovered length or -1.
         */
        public static int recoverMissingInto(byte[][] groupPackets, int[] groupLens, byte[] parity, byte[] dstOut) {
            if (groupPackets == null || groupLens == null || parity == null || parity.length < 2 || dstOut == null) return -1;
            int missing = -1;
            for (int i = 0; i < groupPackets.length; i++) {
                if (groupPackets[i] == null) {
                    if (missing >= 0) return -1;
                    missing = i;
                }
            }
            if (missing < 0) return -1;

            byte[] acc = Arrays.copyOf(parity, parity.length);
            for (int i = 0; i < groupPackets.length; i++) {
                if (i == missing) continue;
                byte[] p = groupPackets[i];
                int len = groupLens[i];
                acc[0] ^= (byte) ((len >>> 8) & 0xFF);
                acc[1] ^= (byte) (len & 0xFF);
                int lim = Math.min(len, acc.length - 2);
                for (int j = 0; j < lim; j++) {
                    acc[2 + j] ^= p[j];
                }
            }
            int recLen = ((acc[0] & 0xFF) << 8) | (acc[1] & 0xFF);
            if (recLen < 0 || recLen > acc.length - 2 || recLen > dstOut.length) return -1;
            System.arraycopy(acc, 2, dstOut, 0, recLen);
            return recLen;
        }
    }

    // ==================== RELIABLE ORDERED UDP CHANNEL (M7RC / M7RA) ====================

    public static final class ReliableUdpChannel {
        public interface RawSender { void send(byte[] raw); }
        public interface MessageListener { void onMessage(byte msgType, byte[] payload); }

        private static final class OutPacket {
            long seq;
            byte[] raw;
            long lastSentMs;
            int retries;
        }

        private static final class InFrag {
            byte msgType;
            int fragIdx;
            int fragTotal;
            byte[] payload;
        }

        private final int connId;
        private final RawSender sender;
        private final MessageListener listener;

        private final Object txLock = new Object();
        private final TreeMap<Long, OutPacket> unacked = new TreeMap<>();
        private long nextTxSeq = 1L;

        private final Object rxLock = new Object();
        private final TreeMap<Long, InFrag> rxBuf = new TreeMap<>();
        private long nextRxSeq = 1L;
        private long rxGapStartMs = 0L;
        private final List<byte[]> reassembly = new ArrayList<>();
        private byte reassemblyType = 0;
        private int reassemblyTotal = 0;
        private volatile int srttMs = 30;

        public ReliableUdpChannel(int connId, RawSender sender, MessageListener listener) {
            this.connId = connId;
            this.sender = sender;
            this.listener = listener;
        }

        public void updateRtt(int rttMs) {
            if (rttMs <= 0) return;
            srttMs = Math.max(4, Math.min(400, (srttMs * 3 + rttMs) / 4));
        }

        public void sendMessage(byte msgType, byte[] payload) {
            if (payload == null) payload = new byte[0];
            int totalFrags = Math.max(1, (payload.length + MAX_RELIABLE_PAYLOAD - 1) / MAX_RELIABLE_PAYLOAD);
            long now = System.currentTimeMillis();
            List<byte[]> batch = new ArrayList<>(totalFrags);

            synchronized (txLock) {
                for (int f = 0; f < totalFrags; f++) {
                    int off = f * MAX_RELIABLE_PAYLOAD;
                    int len = Math.min(MAX_RELIABLE_PAYLOAD, payload.length - off);
                    long seq = nextTxSeq++;

                    byte[] pkt = new byte[19 + len];
                    writeInt32(pkt, 0, MAGIC_REL_CTRL);
                    writeInt32(pkt, 4, connId);
                    writeInt32(pkt, 8, (int) seq);
                    pkt[12] = msgType;
                    writeUInt16(pkt, 13, f);
                    writeUInt16(pkt, 15, totalFrags);
                    writeUInt16(pkt, 17, len);
                    if (len > 0) System.arraycopy(payload, off, pkt, 19, len);

                    OutPacket op = new OutPacket();
                    op.seq = seq;
                    op.raw = pkt;
                    op.lastSentMs = now;
                    unacked.put(seq, op);
                    batch.add(pkt);
                }
            }
            for (byte[] p : batch) {
                try { sender.send(p); } catch (Throwable ignored) {}
            }
        }

        public void handleIncomingCtrl(byte[] pkt, int pktOff, int pktLen) {
            if (pktLen < 19) return;
            long seq = readUInt32(pkt, pktOff + 8);
            byte msgType = pkt[pktOff + 12];
            int fragIdx = readUInt16(pkt, pktOff + 13);
            int fragTotal = readUInt16(pkt, pktOff + 15);
            int len = readUInt16(pkt, pktOff + 17);
            if (19 + len > pktLen || fragTotal <= 0 || fragIdx >= fragTotal) return;

            List<Object[]> ready = new ArrayList<>();
            long ackSeq;
            int sackMask = 0;

            synchronized (rxLock) {
                if (seq >= nextRxSeq && !rxBuf.containsKey(seq)) {
                    InFrag fr = new InFrag();
                    fr.msgType = msgType;
                    fr.fragIdx = fragIdx;
                    fr.fragTotal = fragTotal;
                    fr.payload = len > 0 ? Arrays.copyOfRange(pkt, pktOff + 19, pktOff + 19 + len) : new byte[0];
                    rxBuf.put(seq, fr);
                }

                drainConsecutiveRxLocked(ready);
                if (rxBuf.isEmpty()) {
                    rxGapStartMs = 0L;
                } else {
                    long nowMs = System.currentTimeMillis();
                    if (rxGapStartMs == 0L) {
                        rxGapStartMs = nowMs;
                    } else if (nowMs - rxGapStartMs >= 650L) {
                        // Auto-recover from a permanently dropped/expired sequence so reliable channel never deadlocks!
                        nextRxSeq = rxBuf.firstKey();
                        reassembly.clear();
                        reassemblyTotal = 0;
                        rxGapStartMs = 0L;
                        drainConsecutiveRxLocked(ready);
                        if (!rxBuf.isEmpty()) rxGapStartMs = nowMs;
                    }
                }

                ackSeq = nextRxSeq - 1;
                for (int bit = 0; bit < 32; bit++) {
                    if (rxBuf.containsKey(nextRxSeq + 1L + bit)) {
                        sackMask |= (1 << bit);
                    }
                }
            }

            byte[] ack = new byte[16];
            writeInt32(ack, 0, MAGIC_REL_ACK);
            writeInt32(ack, 4, connId);
            writeInt32(ack, 8, (int) ackSeq);
            writeInt32(ack, 12, sackMask);
            try { sender.send(ack); } catch (Throwable ignored) {}

            for (Object[] item : ready) {
                try { listener.onMessage((Byte) item[0], (byte[]) item[1]); } catch (Throwable ignored) {}
            }
        }

        private void drainConsecutiveRxLocked(List<Object[]> ready) {
            while (rxBuf.containsKey(nextRxSeq)) {
                InFrag fr = rxBuf.remove(nextRxSeq);
                nextRxSeq++;
                if (fr.fragTotal == 1) {
                    ready.add(new Object[]{ fr.msgType, fr.payload });
                } else {
                    if (fr.fragIdx == 0) {
                        reassembly.clear();
                        reassemblyType = fr.msgType;
                        reassemblyTotal = fr.fragTotal;
                    }
                    if (fr.fragIdx == reassembly.size() && fr.fragTotal == reassemblyTotal) {
                        reassembly.add(fr.payload);
                        if (reassembly.size() == reassemblyTotal) {
                            int totalBytes = 0;
                            for (byte[] b : reassembly) totalBytes += b.length;
                            byte[] full = new byte[totalBytes];
                            int pos = 0;
                            for (byte[] b : reassembly) {
                                System.arraycopy(b, 0, full, pos, b.length);
                                pos += b.length;
                            }
                            ready.add(new Object[]{ reassemblyType, full });
                            reassembly.clear();
                            reassemblyTotal = 0;
                        }
                    }
                }
            }
        }

        public void handleIncomingAck(byte[] pkt, int pktOff, int pktLen) {
            if (pktLen < 16) return;
            long ackSeq = readUInt32(pkt, pktOff + 8);
            int sackMask = readInt32(pkt, pktOff + 12);

            synchronized (txLock) {
                while (!unacked.isEmpty() && unacked.firstKey() <= ackSeq) {
                    unacked.remove(unacked.firstKey());
                }
                if (sackMask != 0) {
                    for (int bit = 0; bit < 32; bit++) {
                        if ((sackMask & (1 << bit)) != 0) {
                            unacked.remove(ackSeq + 2L + bit);
                        }
                    }
                }
            }
        }

        public void pumpRetransmits() {
            long now = System.currentTimeMillis();
            int rto = Math.max(12, Math.min(120, (int) (srttMs * 1.4f)));
            List<byte[]> resend = new ArrayList<>();
            List<Long> expired = new ArrayList<>();

            synchronized (txLock) {
                for (Map.Entry<Long, OutPacket> e : unacked.entrySet()) {
                    OutPacket op = e.getValue();
                    if (now - op.lastSentMs >= rto) {
                        op.retries++;
                        if (op.retries > 60) {
                            expired.add(e.getKey());
                            continue;
                        }
                        op.lastSentMs = now;
                        resend.add(op.raw);
                        if (resend.size() >= 16) break;
                    }
                }
                for (Long k : expired) unacked.remove(k);
            }
            for (byte[] raw : resend) {
                try { sender.send(raw); } catch (Throwable ignored) {}
            }
        }
    }
}
