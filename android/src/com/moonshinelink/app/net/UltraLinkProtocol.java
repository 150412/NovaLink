package com.moonshinelink.app.net;

import android.os.SystemClock;
import android.util.Base64;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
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
    public static final int MAX_VIDEO_PACKETS_PER_FRAME = 4096;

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
    public static final int MAGIC_RS_FEC    = 0x4D375246; // "M7RF" (UltraLink v8.0 Reed-Solomon multi-parity FEC)
    public static final int MAGIC_NACK      = 0x4D374E4B; // "M7NK"
    public static final int MAGIC_IDR       = 0x4D374944; // "M7ID"
    public static final int MAGIC_AUDIO     = 0x4D374155; // "M7AU"
    public static final int MAGIC_SECURE    = 0x4D375345; // "M7SE" (UltraLink v7.2+ AES-256-GCM envelope)

    public static final int VIDEO_FLAG_KEYFRAME   = 0x01;
    public static final int VIDEO_FLAG_CODEC_HEVC = 0x02;
    public static final int VIDEO_FLAG_CODEC_AV1  = 0x04;
    public static final int VIDEO_FLAG_HDR10      = 0x08;
    public static final int VIDEO_FLAG_CHROMA_444 = 0x10;
    public static final int VIDEO_FLAG_CHROMA_AUX = 0x20;

    public static final byte MSG_HELLO             = 0x01;
    public static final byte MSG_WELCOME           = 0x02;
    public static final byte MSG_KEY_EXCHANGE_REQ  = 0x03;
    public static final byte MSG_KEY_EXCHANGE_RESP = 0x04;
    public static final byte MSG_INPUT_REL         = 0x05;
    public static final byte MSG_REQ_IDR   = 0x06;
    public static final byte MSG_RECONFIG  = 0x07;
    public static final byte MSG_RECONFIG_ACK = 0x09;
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

        public static String hmacSha256Hex(byte[] key, String message) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key, "HmacSHA256"));
                byte[] out = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder(out.length * 2);
                for (byte b : out) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
                return sb.toString();
            } catch (Exception e) {
                return "";
            }
        }

        public static String computeAuthProofHex(String secret, String domain, String idOrConn, String nonceHex, long tsMs) {
            byte[] key = sha256("ms7-ak:" + (secret != null ? secret : ""));
            return hmacSha256Hex(key, domain + ":" + idOrConn + ":" + nonceHex + ":" + tsMs);
        }

        public static byte[] deriveSessionKey(String matchedSecret, int connId, String clientNonceHex, String hostNonceHex) {
            String cid = Long.toString(connId & 0xFFFFFFFFL);
            String raw = "ms7-sess:" + matchedSecret + ":" + cid + ":"
                    + clientNonceHex.toLowerCase(Locale.US) + ":" + hostNonceHex.toLowerCase(Locale.US);
            return sha256(raw);
        }

        public static String computeHostProofHex(byte[] sessionKey32, String clientNonceHex, String hostNonceHex) {
            String msg = "ms7-host:" + clientNonceHex.toLowerCase(Locale.US) + ":" + hostNonceHex.toLowerCase(Locale.US);
            return hmacSha256Hex(sessionKey32, msg);
        }

        public static boolean constantTimeEqualsAscii(String a, String b) {
            if (a == null || b == null) return false;
            byte[] ba = a.trim().toLowerCase(Locale.US).getBytes(StandardCharsets.US_ASCII);
            byte[] bb = b.trim().toLowerCase(Locale.US).getBytes(StandardCharsets.US_ASCII);
            return MessageDigest.isEqual(ba, bb);
        }

        // ==================== UltraLink v7.2 ECDH P-256 + HKDF-SHA256 PFS ====================

        public static byte[] hmacSha256Bytes(byte[] key, byte[] message) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key, "HmacSHA256"));
                return mac.doFinal(message);
            } catch (Exception e) {
                return new byte[32];
            }
        }

        public static String bytesToHexLower(byte[] bytes) {
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            return sb.toString();
        }

        public static byte[] hexToBytes(String hex) {
            if (hex == null || (hex.length() & 1) != 0) return null;
            int n = hex.length() / 2;
            byte[] out = new byte[n];
            for (int i = 0; i < n; i++) {
                int hi = Character.digit(hex.charAt(i * 2), 16);
                int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
                if (hi < 0 || lo < 0) return null;
                out[i] = (byte) ((hi << 4) | lo);
            }
            return out;
        }

        public static byte[] toFixed32(BigInteger v) {
            byte[] raw = v.toByteArray();
            byte[] out = new byte[32];
            if (raw.length == 32) {
                System.arraycopy(raw, 0, out, 0, 32);
            } else if (raw.length > 32) {
                System.arraycopy(raw, raw.length - 32, out, 0, 32);
            } else {
                System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
            }
            return out;
        }

        public static final class EphemeralP256Pair {
            public final KeyPair keyPair;
            public final String pubHex130;
            EphemeralP256Pair(KeyPair keyPair, String pubHex130) {
                this.keyPair = keyPair;
                this.pubHex130 = pubHex130;
            }
        }

        public static EphemeralP256Pair createEphemeralP256KeyPair() throws Exception {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec("secp256r1"), RNG);
            KeyPair kp = kpg.generateKeyPair();
            ECPublicKey ecPub = (ECPublicKey) kp.getPublic();
            ECPoint w = ecPub.getW();
            byte[] pub65 = new byte[65];
            pub65[0] = 0x04;
            System.arraycopy(toFixed32(w.getAffineX()), 0, pub65, 1, 32);
            System.arraycopy(toFixed32(w.getAffineY()), 0, pub65, 33, 32);
            return new EphemeralP256Pair(kp, bytesToHexLower(pub65));
        }

        public static byte[] deriveP256SharedSecret(PrivateKey ownPrivate, String peerPubHex) {
            if (ownPrivate == null || peerPubHex == null) return null;
            String clean = peerPubHex.trim().toLowerCase(Locale.US);
            if (clean.length() != 130) return null;
            byte[] pub65 = hexToBytes(clean);
            if (pub65 == null || pub65.length != 65 || pub65[0] != 0x04) return null;
            try {
                byte[] xBytes = Arrays.copyOfRange(pub65, 1, 33);
                byte[] yBytes = Arrays.copyOfRange(pub65, 33, 65);
                ECPoint point = new ECPoint(new BigInteger(1, xBytes), new BigInteger(1, yBytes));
                ECParameterSpec ecSpec;
                if (ownPrivate instanceof java.security.interfaces.ECPrivateKey) {
                    ecSpec = ((java.security.interfaces.ECPrivateKey) ownPrivate).getParams();
                } else {
                    AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
                    params.init(new ECGenParameterSpec("secp256r1"));
                    ecSpec = params.getParameterSpec(ECParameterSpec.class);
                }
                PublicKey peerPub = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, ecSpec));
                KeyAgreement ka = KeyAgreement.getInstance("ECDH");
                ka.init(ownPrivate);
                ka.doPhase(peerPub, true);
                byte[] shared = ka.generateSecret();
                return shared.length == 32 ? shared : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        public static String computeKex3AuthProofHex(String secret, int connId, String clientNonceHex, String clientPubHex, long tsMs) {
            byte[] key = sha256("ms7-ak:" + (secret != null ? secret : ""));
            String cid = Long.toString(connId & 0xFFFFFFFFL);
            String msg = "kex3:" + cid + ":"
                    + clientNonceHex.toLowerCase(Locale.US) + ":"
                    + clientPubHex.toLowerCase(Locale.US) + ":" + tsMs;
            return hmacSha256Hex(key, msg);
        }

        public static byte[] derivePfsSessionKey(
                byte[] shared32,
                String matchedSecret,
                int connId,
                String clientNonceHex,
                String hostNonceHex,
                String clientPubHex,
                String hostPubHex) {
            String cid = Long.toString(connId & 0xFFFFFFFFL);
            String saltRaw = "ms7-hkdf-salt:" + matchedSecret + ":" + cid + ":"
                    + clientNonceHex.toLowerCase(Locale.US) + ":"
                    + hostNonceHex.toLowerCase(Locale.US);
            byte[] salt = sha256(saltRaw);
            byte[] prk = hmacSha256Bytes(salt, shared32);
            byte[] info = ("ms7-v3-aead:"
                    + clientPubHex.toLowerCase(Locale.US) + ":"
                    + hostPubHex.toLowerCase(Locale.US) + "\u0001").getBytes(StandardCharsets.UTF_8);
            return hmacSha256Bytes(prk, info);
        }

        public static String computeHost3ProofHex(
                byte[] sessionKey32,
                String clientNonceHex,
                String hostNonceHex,
                String clientPubHex,
                String hostPubHex) {
            String msg = "ms7-host3:"
                    + clientNonceHex.toLowerCase(Locale.US) + ":"
                    + hostNonceHex.toLowerCase(Locale.US) + ":"
                    + clientPubHex.toLowerCase(Locale.US) + ":"
                    + hostPubHex.toLowerCase(Locale.US);
            return hmacSha256Hex(sessionKey32, msg);
        }
    }

    // ==================== PER-SESSION AES-256-GCM ENVELOPE ("M7SE") ====================

    public static final class SecureEnvelopeCipher {
        public static final int HEADER_SIZE = 16;
        public static final int TAG_SIZE = 16;
        public static final int OVERHEAD_SIZE = HEADER_SIZE + TAG_SIZE;
        private static final int REPLAY_WINDOW_BITS = 2048;

        private static final byte[] DIR_C2H = new byte[]{ 'C', '2', 'H', 0 };
        private static final byte[] DIR_H2C = new byte[]{ 'H', '2', 'C', 0 };

        private final int connId;
        private final byte[] txDir;
        private final byte[] rxDir;
        private final SecretKeySpec keySpec;
        private final Object txLock = new Object();
        private final Object rxLock = new Object();
        private final Cipher txCipher;
        private final Cipher rxCipher;
        private long txSeq = 0L;
        private long rxMaxSeq = 0L;
        private final long[] rxWin = new long[32];

        public SecureEnvelopeCipher(byte[] key32, int connId, boolean isHost) throws Exception {
            this.connId = connId;
            this.txDir = isHost ? DIR_H2C : DIR_C2H;
            this.rxDir = isHost ? DIR_C2H : DIR_H2C;
            this.keySpec = new SecretKeySpec(key32, "AES");
            this.txCipher = Cipher.getInstance("AES/GCM/NoPadding");
            this.rxCipher = Cipher.getInstance("AES/GCM/NoPadding");
        }

        public byte[] encrypt(byte[] plaintext) {
            if (plaintext == null) plaintext = new byte[0];
            synchronized (txLock) {
                try {
                    long seq = ++txSeq;
                    byte[] header = new byte[HEADER_SIZE];
                    writeInt32(header, 0, MAGIC_SECURE);
                    writeInt32(header, 4, connId);
                    writeInt64(header, 8, seq);

                    byte[] nonce = new byte[12];
                    System.arraycopy(txDir, 0, nonce, 0, 4);
                    writeInt64(nonce, 4, seq);

                    txCipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(128, nonce));
                    txCipher.updateAAD(header);
                    byte[] ctWithTag = txCipher.doFinal(plaintext);

                    byte[] out = new byte[HEADER_SIZE + ctWithTag.length];
                    System.arraycopy(header, 0, out, 0, HEADER_SIZE);
                    System.arraycopy(ctWithTag, 0, out, HEADER_SIZE, ctWithTag.length);
                    return out;
                } catch (Exception e) {
                    return null;
                }
            }
        }

        public byte[] decrypt(byte[] envelope, int off, int len) {
            if (len < OVERHEAD_SIZE) return null;
            if (readInt32(envelope, off) != MAGIC_SECURE) return null;
            if (readInt32(envelope, off + 4) != connId) return null;

            long seq = readInt64(envelope, off + 8);
            if (seq <= 0L) return null;

            byte[] nonce = new byte[12];
            System.arraycopy(rxDir, 0, nonce, 0, 4);
            writeInt64(nonce, 4, seq);

            synchronized (rxLock) {
                if (seq <= rxMaxSeq && isReplayLocked(rxMaxSeq - seq)) {
                    return null;
                }
                try {
                    rxCipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(128, nonce));
                    rxCipher.updateAAD(envelope, off, HEADER_SIZE);
                    byte[] pt = rxCipher.doFinal(envelope, off + HEADER_SIZE, len - HEADER_SIZE);
                    advanceWindowLocked(seq);
                    return pt;
                } catch (Exception e) {
                    return null;
                }
            }
        }

        private boolean isReplayLocked(long diff) {
            if (diff < 0L || diff >= REPLAY_WINDOW_BITS) return true;
            int word = (int) (diff >>> 6);
            int bit = (int) (diff & 63L);
            return (rxWin[word] & (1L << bit)) != 0L;
        }

        private void advanceWindowLocked(long seq) {
            if (seq > rxMaxSeq) {
                long shift = seq - rxMaxSeq;
                if (shift >= REPLAY_WINDOW_BITS) {
                    Arrays.fill(rxWin, 0L);
                } else {
                    int wordShift = (int) (shift >>> 6);
                    int bitShift = (int) (shift & 63L);
                    for (int i = rxWin.length - 1; i >= 0; i--) {
                        int src = i - wordShift;
                        long val = src >= 0 ? rxWin[src] : 0L;
                        if (bitShift != 0) {
                            val <<= bitShift;
                            if (src - 1 >= 0) val |= (rxWin[src - 1] >>> (64 - bitShift));
                        }
                        rxWin[i] = val;
                    }
                }
                rxWin[0] |= 1L;
                rxMaxSeq = seq;
            } else {
                long diff = rxMaxSeq - seq;
                if (diff >= 0L && diff < REPLAY_WINDOW_BITS) {
                    int word = (int) (diff >>> 6);
                    int bit = (int) (diff & 63L);
                    rxWin[word] |= (1L << bit);
                }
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

    // ==================== UltraLink v8.0 GF(2^8) REED-SOLOMON FEC ====================

    public static final class ReedSolomonFecCodec {
        private static final int[] GF_EXP = new int[512];
        private static final int[] GF_LOG = new int[256];
        private static final byte[][] MUL_TABLE = new byte[256][256];

        static {
            int x = 1;
            for (int i = 0; i < 255; i++) {
                GF_EXP[i] = x;
                GF_LOG[x] = i;
                x <<= 1;
                if ((x & 0x100) != 0) x ^= 0x11D;
            }
            for (int i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
            for (int a = 1; a < 256; a++) {
                int la = GF_LOG[a];
                for (int b = 1; b < 256; b++) {
                    MUL_TABLE[a][b] = (byte) GF_EXP[la + GF_LOG[b]];
                }
            }
        }

        private static int gfMul(int a, int b) { return MUL_TABLE[a & 0xFF][b & 0xFF] & 0xFF; }
        private static int gfInv(int a) { return a == 0 ? 0 : GF_EXP[255 - GF_LOG[a & 0xFF]]; }
        public static int coeff(int parityIdx, int dataIdx) { return parityIdx == 0 ? 1 : GF_EXP[(parityIdx * dataIdx) % 255]; }

        public static Map<Integer, byte[]> recoverMissing(byte[][] groupPackets, int[] groupLens, Map<Integer, byte[]> parities) {
            int kCount = groupPackets.length;
            int[] missing = new int[4];
            int m = 0;
            for (int i = 0; i < kCount; i++) {
                if (groupPackets[i] == null) {
                    if (m >= 4) return null;
                    missing[m++] = i;
                }
            }
            if (m == 0 || parities == null || parities.size() < m) return null;

            int[] pIdxs = new int[m];
            byte[][] pBufs = new byte[m][];
            int pi = 0;
            int maxLen = 0;
            for (Map.Entry<Integer, byte[]> e : parities.entrySet()) {
                byte[] v = e.getValue();
                if (v == null || v.length < 2) continue;
                pIdxs[pi] = e.getKey();
                pBufs[pi] = v;
                if (v.length > maxLen) maxLen = v.length;
                if (++pi == m) break;
            }
            if (pi < m || maxLen < 2) return null;

            byte[][] syn = new byte[m][maxLen];
            for (int r = 0; r < m; r++) {
                System.arraycopy(pBufs[r], 0, syn[r], 0, pBufs[r].length);
                for (int k = 0; k < kCount; k++) {
                    byte[] pkt = groupPackets[k];
                    if (pkt == null) continue;
                    int len = groupLens != null ? groupLens[k] : pkt.length;
                    byte[] mul = MUL_TABLE[coeff(pIdxs[r], k)];
                    syn[r][0] ^= mul[(len >>> 8) & 0xFF];
                    syn[r][1] ^= mul[len & 0xFF];
                    int lim = Math.min(len, maxLen - 2);
                    for (int j = 0; j < lim; j++) syn[r][2 + j] ^= mul[pkt[j] & 0xFF];
                }
            }

            int[][] a = new int[m][m];
            int[][] inv = new int[m][m];
            for (int r = 0; r < m; r++) {
                inv[r][r] = 1;
                for (int c = 0; c < m; c++) a[r][c] = coeff(pIdxs[r], missing[c]);
            }
            for (int col = 0; col < m; col++) {
                int pivot = -1;
                for (int r = col; r < m; r++) {
                    if (a[r][col] != 0) { pivot = r; break; }
                }
                if (pivot < 0) return null;
                if (pivot != col) {
                    int[] tmpA = a[col]; a[col] = a[pivot]; a[pivot] = tmpA;
                    int[] tmpI = inv[col]; inv[col] = inv[pivot]; inv[pivot] = tmpI;
                }
                int invP = gfInv(a[col][col]);
                if (invP != 1) {
                    for (int c = 0; c < m; c++) {
                        a[col][c] = gfMul(a[col][c], invP);
                        inv[col][c] = gfMul(inv[col][c], invP);
                    }
                }
                for (int r = 0; r < m; r++) {
                    if (r == col || a[r][col] == 0) continue;
                    int f = a[r][col];
                    for (int c = 0; c < m; c++) {
                        a[r][c] ^= gfMul(f, a[col][c]);
                        inv[r][c] ^= gfMul(f, inv[col][c]);
                    }
                }
            }

            Map<Integer, byte[]> result = new java.util.HashMap<>(m);
            byte[] buf = new byte[maxLen];
            for (int i = 0; i < m; i++) {
                Arrays.fill(buf, (byte) 0);
                for (int r = 0; r < m; r++) {
                    int w = inv[i][r];
                    if (w == 0) continue;
                    byte[] mul = MUL_TABLE[w];
                    byte[] sr = syn[r];
                    for (int j = 0; j < maxLen; j++) buf[j] ^= mul[sr[j] & 0xFF];
                }
                int recLen = ((buf[0] & 0xFF) << 8) | (buf[1] & 0xFF);
                if (recLen < 0 || recLen > maxLen - 2) return null;
                result.put(missing[i], Arrays.copyOfRange(buf, 2, 2 + recLen));
            }
            return result;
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
            long now = SystemClock.elapsedRealtime();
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
            for (int i = 0; i < batch.size(); i++) {
                try { sender.send(batch.get(i)); } catch (Throwable ignored) {}
                if (batch.size() > 10 && ((i + 1) % 10 == 0) && i + 1 < batch.size()) {
                    try { Thread.sleep(1); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                }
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
                if (seq >= nextRxSeq && (seq - nextRxSeq) < 512L && rxBuf.size() < 512 && !rxBuf.containsKey(seq)) {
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
                    long nowMs = SystemClock.elapsedRealtime();
                    boolean isMultiFrag = reassemblyTotal > 1;
                    if (!isMultiFrag && !rxBuf.isEmpty()) {
                        InFrag first = rxBuf.firstEntry().getValue();
                        if (first != null && first.fragTotal > 1) isMultiFrag = true;
                    }
                    long gapLimitMs = isMultiFrag ? 2800L : 650L;
                    if (rxGapStartMs == 0L) {
                        rxGapStartMs = nowMs;
                    } else if (nowMs - rxGapStartMs >= gapLimitMs) {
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
            long now = SystemClock.elapsedRealtime();
            int baseRto = Math.max(12, Math.min(120, (int) (srttMs * 1.4f)));
            List<byte[]> resend = new ArrayList<>();
            List<Long> expired = new ArrayList<>();

            synchronized (txLock) {
                for (Map.Entry<Long, OutPacket> e : unacked.entrySet()) {
                    OutPacket op = e.getValue();
                    int effRto = Math.min(350, baseRto << Math.min(op.retries, 4));
                    if (now - op.lastSentMs >= effRto) {
                        op.retries++;
                        if (op.retries > 45) {
                            expired.add(e.getKey());
                            continue;
                        }
                        op.lastSentMs = now;
                        resend.add(op.raw);
                        if (resend.size() >= 40) break;
                    }
                }
                for (Long k : expired) unacked.remove(k);
            }
            for (int i = 0; i < resend.size(); i++) {
                try { sender.send(resend.get(i)); } catch (Throwable ignored) {}
                if (resend.size() > 12 && ((i + 1) % 12 == 0) && i + 1 < resend.size()) {
                    try { Thread.sleep(1); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                }
            }
        }
    }
}
