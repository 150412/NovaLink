using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Runtime.Intrinsics;
using System.Runtime.Intrinsics.X86;
using System.Security.Cryptography;
using System.Text;

namespace MoonShineLink.Services;

/// <summary>
/// Shared wire constants, AES-256-GCM signaling crypto, RFC 5389 STUN helper,
/// 0-RTT XOR-FEC codec, and lightweight Reliable-UDP (M7RC/M7RA) channel for MoonShine UltraLink v7.
/// Bit-exact interoperable with Android UltraLinkProtocol.java.
/// </summary>
public static class UltraLinkProtocol
{
    public const int DefaultUdpPort = 47996;
    public const int DefaultRelayPort = 47997;
    public const int MaxVideoPayload = 1160;
    public const int MaxReliablePayload = 1150;
    public const int MaxVideoPacketsPerFrame = 4096;

    // 4-byte ASCII magic headers (Big-Endian uint32)
    public const uint MAGIC_PUNCH     = 0x4D37504Eu; // "M7PN"
    public const uint MAGIC_PUNCH_ACK = 0x4D375041u; // "M7PA"
    public const uint MAGIC_KEEPALIVE = 0x4D374B41u; // "M7KA"
    public const uint MAGIC_KA_ACK    = 0x4D374B52u; // "M7KR"
    public const uint MAGIC_RELAY     = 0x4D37524Cu; // "M7RL"
    public const uint MAGIC_REL_CTRL  = 0x4D375243u; // "M7RC"
    public const uint MAGIC_REL_ACK   = 0x4D375241u; // "M7RA"
    public const uint MAGIC_INPUT     = 0x4D37494Eu; // "M7IN"
    public const uint MAGIC_VIDEO     = 0x4D375644u; // "M7VD"
    public const uint MAGIC_FEC       = 0x4D374643u; // "M7FC" (Legacy single-parity XOR-FEC)
    public const uint MAGIC_RS_FEC    = 0x4D375246u; // "M7RF" (UltraLink v8.0 GF(2^8) Reed-Solomon multi-parity FEC)
    public const uint MAGIC_NACK      = 0x4D374E4Bu; // "M7NK"
    public const uint MAGIC_IDR       = 0x4D374944u; // "M7ID"
    public const uint MAGIC_AUDIO     = 0x4D374155u; // "M7AU"
    public const uint MAGIC_SECURE    = 0x4D375345u; // "M7SE" (UltraLink v7.2+ AES-256-GCM envelope)

    // In-band M7VD flags (pkt[20]) for UltraLink v8.0 live codec / HDR10 / True-Color 4:4:4 signaling
    public const byte VIDEO_FLAG_KEYFRAME   = 0x01;
    public const byte VIDEO_FLAG_CODEC_HEVC = 0x02;
    public const byte VIDEO_FLAG_CODEC_AV1  = 0x04;
    public const byte VIDEO_FLAG_HDR10      = 0x08;
    public const byte VIDEO_FLAG_CHROMA_444 = 0x10;
    public const byte VIDEO_FLAG_CHROMA_AUX = 0x20;

    // Reliable control message types (inside M7RC)
    public const byte MSG_HELLO             = 0x01;
    public const byte MSG_WELCOME           = 0x02;
    public const byte MSG_KEY_EXCHANGE_REQ  = 0x03;
    public const byte MSG_KEY_EXCHANGE_RESP = 0x04;
    public const byte MSG_INPUT_REL         = 0x05;
    public const byte MSG_REQ_IDR           = 0x06;
    public const byte MSG_RECONFIG          = 0x07;
    public const byte MSG_RECONFIG_ACK      = 0x09;
    public const byte MSG_RPC_REQ           = 0x10;
    public const byte MSG_RPC_RESP          = 0x11;
    public const byte MSG_CLOSE             = 0x1F;

    public static uint ReadMagic(ReadOnlySpan<byte> buf) =>
        buf.Length >= 4 ? BinaryPrimitives.ReadUInt32BigEndian(buf) : 0;

    public static byte[] BuildPunchPacket(bool isAck, ulong sessionNonce, long timestampMs, uint candidateTag)
    {
        byte[] pkt = new byte[24];
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), isAck ? MAGIC_PUNCH_ACK : MAGIC_PUNCH);
        BinaryPrimitives.WriteUInt64BigEndian(pkt.AsSpan(4, 8), sessionNonce);
        BinaryPrimitives.WriteInt64BigEndian(pkt.AsSpan(12, 8), timestampMs);
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(20, 4), candidateTag);
        return pkt;
    }

    public static byte[] BuildKeepalivePacket(bool isAck, uint connId, long timestampMs, byte cursorVisibleFlag = 1)
    {
        byte[] pkt = new byte[isAck ? 17 : 16];
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), isAck ? MAGIC_KA_ACK : MAGIC_KEEPALIVE);
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(4, 4), connId);
        BinaryPrimitives.WriteInt64BigEndian(pkt.AsSpan(8, 8), timestampMs);
        if (isAck) pkt[16] = cursorVisibleFlag;
        return pkt;
    }

    public static byte[] WrapRelayPacket(byte[] roomHash16, ReadOnlySpan<byte> inner)
    {
        byte[] pkt = new byte[20 + inner.Length];
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), MAGIC_RELAY);
        Buffer.BlockCopy(roomHash16, 0, pkt, 4, Math.Min(16, roomHash16.Length));
        inner.CopyTo(pkt.AsSpan(20));
        return pkt;
    }

    public static byte[] ComputeRelayRoomHash(ulong sessionNonce, string? token = null)
    {
        string raw = $"ms7-relay:{sessionNonce:x16}:{token ?? ""}";
        byte[] full = SHA256.HashData(Encoding.UTF8.GetBytes(raw));
        byte[] h16 = new byte[16];
        Buffer.BlockCopy(full, 0, h16, 0, 16);
        return h16;
    }
}

public static class SignalingCrypto
{
    public static string DeriveDeviceTopic(string deviceId)
    {
        string clean = new string((deviceId ?? "").Where(char.IsDigit).ToArray());
        string hex = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes($"ms7-dev-t:{clean}"))).ToLowerInvariant();
        return $"ms7/d/{hex[..16]}";
    }

    public static byte[] DeriveDeviceKey(string deviceId)
    {
        string clean = new string((deviceId ?? "").Where(char.IsDigit).ToArray());
        return SHA256.HashData(Encoding.UTF8.GetBytes($"ms7-dev-k:{clean}"));
    }

    /// <summary>
    /// Wire format: Base64([12B random nonce][ciphertext][16B GCM tag]) — bit-exact with Java AES/GCM/NoPadding!
    /// </summary>
    public static string EncryptBase64(byte[] key32, string plaintextJson)
    {
        byte[] plain = Encoding.UTF8.GetBytes(plaintextJson);
        byte[] nonce = RandomNumberGenerator.GetBytes(12);
        byte[] ct = new byte[plain.Length];
        byte[] tag = new byte[16];
        using (var gcm = new AesGcm(key32, 16))
        {
            gcm.Encrypt(nonce, plain, ct, tag);
        }
        byte[] combined = new byte[12 + ct.Length + 16];
        Buffer.BlockCopy(nonce, 0, combined, 0, 12);
        Buffer.BlockCopy(ct, 0, combined, 12, ct.Length);
        Buffer.BlockCopy(tag, 0, combined, 12 + ct.Length, 16);
        return Convert.ToBase64String(combined);
    }

    public static string? DecryptBase64(byte[] key32, string base64Payload)
    {
        try
        {
            byte[] combined = Convert.FromBase64String(base64Payload.Trim());
            if (combined.Length < 28) return null;
            int ctLen = combined.Length - 28;
            byte[] nonce = new byte[12];
            byte[] ct = new byte[ctLen];
            byte[] tag = new byte[16];
            Buffer.BlockCopy(combined, 0, nonce, 0, 12);
            Buffer.BlockCopy(combined, 12, ct, 0, ctLen);
            Buffer.BlockCopy(combined, 12 + ctLen, tag, 0, 16);
            byte[] plain = new byte[ctLen];
            using (var gcm = new AesGcm(key32, 16))
            {
                gcm.Decrypt(nonce, ct, tag, plain);
            }
            return Encoding.UTF8.GetString(plain);
        }
        catch
        {
            return null;
        }
    }

    public static string ComputeAuthProofHex(string secret, string domain, string idOrConn, string nonceHex, long tsMs)
    {
        byte[] key = SHA256.HashData(Encoding.UTF8.GetBytes($"ms7-ak:{secret ?? ""}"));
        byte[] msg = Encoding.UTF8.GetBytes($"{domain}:{idOrConn}:{nonceHex}:{tsMs}");
        return Convert.ToHexString(HMACSHA256.HashData(key, msg)).ToLowerInvariant();
    }

    public static bool VerifyAuthProofHex(string candidateHex, string secret, string domain, string idOrConn, string nonceHex, long tsMs)
    {
        if (string.IsNullOrWhiteSpace(candidateHex) || string.IsNullOrEmpty(secret)) return false;
        string expected = ComputeAuthProofHex(secret, domain, idOrConn, nonceHex, tsMs);
        byte[] a = Encoding.ASCII.GetBytes(candidateHex.Trim().ToLowerInvariant());
        byte[] b = Encoding.ASCII.GetBytes(expected);
        return a.Length == b.Length && CryptographicOperations.FixedTimeEquals(a, b);
    }

    public static byte[] DeriveSessionKey(string matchedSecret, uint connId, string clientNonceHex, string hostNonceHex)
    {
        string raw = $"ms7-sess:{matchedSecret}:{connId}:{clientNonceHex.ToLowerInvariant()}:{hostNonceHex.ToLowerInvariant()}";
        return SHA256.HashData(Encoding.UTF8.GetBytes(raw));
    }

    public static string ComputeHostProofHex(byte[] sessionKey32, string clientNonceHex, string hostNonceHex)
    {
        byte[] msg = Encoding.UTF8.GetBytes($"ms7-host:{clientNonceHex.ToLowerInvariant()}:{hostNonceHex.ToLowerInvariant()}");
        return Convert.ToHexString(HMACSHA256.HashData(sessionKey32, msg)).ToLowerInvariant();
    }

    // ==================== UltraLink v7.2 ECDH P-256 + HKDF-SHA256 PFS ====================

    public static (ECDiffieHellman Key, string PubHex130) CreateEphemeralP256KeyPair()
    {
        var ec = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        var p = ec.ExportParameters(includePrivateParameters: false);
        byte[] pub65 = new byte[65];
        pub65[0] = 0x04;
        Buffer.BlockCopy(p.Q.X!, 0, pub65, 1, 32);
        Buffer.BlockCopy(p.Q.Y!, 0, pub65, 33, 32);
        return (ec, Convert.ToHexString(pub65).ToLowerInvariant());
    }

    public static byte[]? DeriveP256SharedSecret(ECDiffieHellman ownKey, string peerPubHex)
    {
        if (string.IsNullOrWhiteSpace(peerPubHex)) return null;
        string clean = peerPubHex.Trim().ToLowerInvariant();
        if (clean.Length != 130) return null;
        byte[] pub65;
        try { pub65 = Convert.FromHexString(clean); } catch { return null; }
        if (pub65.Length != 65 || pub65[0] != 0x04) return null;
        try
        {
            var peerParams = new ECParameters
            {
                Curve = ECCurve.NamedCurves.nistP256,
                Q = new ECPoint
                {
                    X = pub65[1..33],
                    Y = pub65[33..65]
                }
            };
            using var peer = ECDiffieHellman.Create(peerParams);
            byte[] shared = ownKey.DeriveRawSecretAgreement(peer.PublicKey);
            return shared.Length == 32 ? shared : null;
        }
        catch
        {
            return null;
        }
    }

    public static string ComputeKex3AuthProofHex(string secret, uint connId, string clientNonceHex, string clientPubHex, long tsMs)
    {
        byte[] key = SHA256.HashData(Encoding.UTF8.GetBytes($"ms7-ak:{secret ?? ""}"));
        byte[] msg = Encoding.UTF8.GetBytes($"kex3:{connId}:{clientNonceHex.ToLowerInvariant()}:{clientPubHex.ToLowerInvariant()}:{tsMs}");
        return Convert.ToHexString(HMACSHA256.HashData(key, msg)).ToLowerInvariant();
    }

    public static bool VerifyKex3AuthProofHex(string candidateHex, string secret, uint connId, string clientNonceHex, string clientPubHex, long tsMs)
    {
        if (string.IsNullOrWhiteSpace(candidateHex) || string.IsNullOrEmpty(secret)) return false;
        string expected = ComputeKex3AuthProofHex(secret, connId, clientNonceHex, clientPubHex, tsMs);
        byte[] a = Encoding.ASCII.GetBytes(candidateHex.Trim().ToLowerInvariant());
        byte[] b = Encoding.ASCII.GetBytes(expected);
        return a.Length == b.Length && CryptographicOperations.FixedTimeEquals(a, b);
    }

    public static byte[] DerivePfsSessionKey(
        byte[] shared32,
        string matchedSecret,
        uint connId,
        string clientNonceHex,
        string hostNonceHex,
        string clientPubHex,
        string hostPubHex)
    {
        string saltRaw = $"ms7-hkdf-salt:{matchedSecret}:{connId}:{clientNonceHex.ToLowerInvariant()}:{hostNonceHex.ToLowerInvariant()}";
        byte[] salt = SHA256.HashData(Encoding.UTF8.GetBytes(saltRaw));
        byte[] prk = HMACSHA256.HashData(salt, shared32);
        byte[] info = Encoding.UTF8.GetBytes($"ms7-v3-aead:{clientPubHex.ToLowerInvariant()}:{hostPubHex.ToLowerInvariant()}\u0001");
        return HMACSHA256.HashData(prk, info);
    }

    public static string ComputeHost3ProofHex(
        byte[] sessionKey32,
        string clientNonceHex,
        string hostNonceHex,
        string clientPubHex,
        string hostPubHex)
    {
        string msg = $"ms7-host3:{clientNonceHex.ToLowerInvariant()}:{hostNonceHex.ToLowerInvariant()}:{clientPubHex.ToLowerInvariant()}:{hostPubHex.ToLowerInvariant()}";
        return Convert.ToHexString(HMACSHA256.HashData(sessionKey32, Encoding.UTF8.GetBytes(msg))).ToLowerInvariant();
    }
}

/// <summary>
/// UltraLink v7.2 per-session AES-256-GCM datagram envelope ("M7SE") with PFS key derivation.
/// Wire layout: [4B "M7SE"][4B connId BE][8B seq BE][ciphertext][16B GCM tag].
/// Nonce: [4B dirPrefix ("C2H\0" or "H2C\0")][8B seq BE] — strictly unique per direction with 256-bit replay protection.
/// Bit-exact with Android UltraLinkProtocol.SecureEnvelopeCipher and iOS SecureEnvelopeCipher.
/// </summary>
public sealed class SecureEnvelopeCipher : IDisposable
{
    public const int HeaderSize = 16;
    public const int TagSize = 16;
    public const int OverheadSize = HeaderSize + TagSize;
    private const int ReplayWindowBits = 2048;

    private static readonly byte[] DirC2H = { (byte)'C', (byte)'2', (byte)'H', 0 };
    private static readonly byte[] DirH2C = { (byte)'H', (byte)'2', (byte)'C', 0 };

    private readonly uint _connId;
    private readonly byte[] _txDir;
    private readonly byte[] _rxDir;
    private readonly AesGcm _txGcm;
    private readonly AesGcm _rxGcm;
    private readonly object _txLock = new();
    private readonly object _rxLock = new();
    private ulong _txSeq;
    private ulong _rxMaxSeq;
    private readonly ulong[] _rxWin = new ulong[32];
    private bool _disposed;

    public SecureEnvelopeCipher(byte[] key32, uint connId, bool isHost)
    {
        _connId = connId;
        _txDir = isHost ? DirH2C : DirC2H;
        _rxDir = isHost ? DirC2H : DirH2C;
        _txGcm = new AesGcm(key32, TagSize);
        _rxGcm = new AesGcm(key32, TagSize);
    }

    public int EncryptInto(ReadOnlySpan<byte> plaintext, Span<byte> dest)
    {
        int outLen = HeaderSize + plaintext.Length + TagSize;
        if (dest.Length < outLen) return -1;
        Span<byte> nonce = stackalloc byte[12];
        lock (_txLock)
        {
            if (_disposed) return -1;
            ulong seq = ++_txSeq;
            BinaryPrimitives.WriteUInt32BigEndian(dest.Slice(0, 4), UltraLinkProtocol.MAGIC_SECURE);
            BinaryPrimitives.WriteUInt32BigEndian(dest.Slice(4, 4), _connId);
            BinaryPrimitives.WriteUInt64BigEndian(dest.Slice(8, 8), seq);
            _txDir.CopyTo(nonce);
            BinaryPrimitives.WriteUInt64BigEndian(nonce.Slice(4, 8), seq);
            _txGcm.Encrypt(nonce, plaintext, dest.Slice(HeaderSize, plaintext.Length), dest.Slice(HeaderSize + plaintext.Length, TagSize), dest.Slice(0, HeaderSize));
        }
        return outLen;
    }

    public byte[] Encrypt(ReadOnlySpan<byte> plaintext)
    {
        byte[] outBuf = new byte[HeaderSize + plaintext.Length + TagSize];
        EncryptInto(plaintext, outBuf);
        return outBuf;
    }

    private bool IsReplayLocked(ulong diff)
    {
        if (diff >= ReplayWindowBits) return true;
        int word = (int)(diff >> 6);
        int bit = (int)(diff & 63);
        return (_rxWin[word] & (1UL << bit)) != 0;
    }

    private void AdvanceWindowLocked(ulong seq)
    {
        if (seq > _rxMaxSeq)
        {
            ulong shift = seq - _rxMaxSeq;
            if (shift >= ReplayWindowBits)
            {
                Array.Clear(_rxWin, 0, _rxWin.Length);
            }
            else
            {
                int wordShift = (int)(shift >> 6);
                int bitShift = (int)(shift & 63);
                for (int i = _rxWin.Length - 1; i >= 0; i--)
                {
                    int src = i - wordShift;
                    ulong val = src >= 0 ? _rxWin[src] : 0UL;
                    if (bitShift != 0)
                    {
                        val <<= bitShift;
                        if (src - 1 >= 0) val |= _rxWin[src - 1] >> (64 - bitShift);
                    }
                    _rxWin[i] = val;
                }
            }
            _rxWin[0] |= 1UL;
            _rxMaxSeq = seq;
        }
        else
        {
            ulong diff = _rxMaxSeq - seq;
            if (diff < ReplayWindowBits)
            {
                int word = (int)(diff >> 6);
                int bit = (int)(diff & 63);
                _rxWin[word] |= (1UL << bit);
            }
        }
    }

    public int DecryptInto(ReadOnlySpan<byte> envelope, Span<byte> dest)
    {
        if (envelope.Length < OverheadSize) return -1;
        if (BinaryPrimitives.ReadUInt32BigEndian(envelope.Slice(0, 4)) != UltraLinkProtocol.MAGIC_SECURE) return -1;
        if (BinaryPrimitives.ReadUInt32BigEndian(envelope.Slice(4, 4)) != _connId) return -1;

        ulong seq = BinaryPrimitives.ReadUInt64BigEndian(envelope.Slice(8, 8));
        if (seq == 0) return -1;

        int ptLen = envelope.Length - OverheadSize;
        if (dest.Length < ptLen) return -1;

        Span<byte> nonce = stackalloc byte[12];
        _rxDir.CopyTo(nonce);
        BinaryPrimitives.WriteUInt64BigEndian(nonce.Slice(4, 8), seq);

        lock (_rxLock)
        {
            if (_disposed) return -1;
            if (seq <= _rxMaxSeq && IsReplayLocked(_rxMaxSeq - seq)) return -1;
            try
            {
                _rxGcm.Decrypt(nonce, envelope.Slice(HeaderSize, ptLen), envelope.Slice(HeaderSize + ptLen, TagSize), dest.Slice(0, ptLen), envelope.Slice(0, HeaderSize));
            }
            catch
            {
                return -1;
            }
            AdvanceWindowLocked(seq);
        }
        return ptLen;
    }

    public byte[]? Decrypt(ReadOnlySpan<byte> envelope)
    {
        if (envelope.Length < OverheadSize) return null;
        int ptLen = envelope.Length - OverheadSize;
        byte[] pt = new byte[ptLen];
        return DecryptInto(envelope, pt) == ptLen ? pt : null;
    }

    public void Dispose()
    {
        lock (_txLock)
        {
            lock (_rxLock)
            {
                if (_disposed) return;
                _disposed = true;
                try { _txGcm.Dispose(); } catch { }
                try { _rxGcm.Dispose(); } catch { }
            }
        }
    }
}

public static class StunHelper
{
    public static readonly (string Host, int Port)[] DomesticStunServers =
    {
        ("stun.douyucdn.cn", 18000),
        ("stun.hitv.com", 3478),
        ("stun.chat.bilibili.com", 3478),
        ("stun.miwifi.com", 3478)
    };

    public static byte[] BuildBindingRequest(out byte[] txId12)
    {
        byte[] req = new byte[20];
        req[0] = 0x00; req[1] = 0x01; // Binding Request
        req[2] = 0x00; req[3] = 0x00; // Message Length = 0
        req[4] = 0x21; req[5] = 0x12; req[6] = 0xA4; req[7] = 0x42; // RFC 5389 Magic Cookie
        txId12 = RandomNumberGenerator.GetBytes(12);
        Buffer.BlockCopy(txId12, 0, req, 8, 12);
        return req;
    }

    public static bool IsStunResponse(ReadOnlySpan<byte> buf) =>
        buf.Length >= 20
        && buf[0] == 0x01 && buf[1] == 0x01
        && buf[4] == 0x21 && buf[5] == 0x12 && buf[6] == 0xA4 && buf[7] == 0x42;

    public static bool TryParseBindingResponse(ReadOnlySpan<byte> buf, out IPEndPoint? mappedEp, out byte[] txId12)
    {
        mappedEp = null;
        txId12 = Array.Empty<byte>();
        if (!IsStunResponse(buf)) return false;

        txId12 = buf.Slice(8, 12).ToArray();
        int msgLen = BinaryPrimitives.ReadUInt16BigEndian(buf.Slice(2, 2));
        int end = Math.Min(buf.Length, 20 + msgLen);
        int idx = 20;
        IPEndPoint? fallbackMapped = null;

        while (idx + 4 <= end)
        {
            ushort attrType = BinaryPrimitives.ReadUInt16BigEndian(buf.Slice(idx, 2));
            ushort attrLen = BinaryPrimitives.ReadUInt16BigEndian(buf.Slice(idx + 2, 2));
            idx += 4;
            if (idx + attrLen > end) break;

            if (attrType == 0x0020 && attrLen >= 8) // XOR-MAPPED-ADDRESS
            {
                byte fam = buf[idx + 1];
                int port = BinaryPrimitives.ReadUInt16BigEndian(buf.Slice(idx + 2, 2)) ^ 0x2112;
                if (fam == 1)
                {
                    byte[] ip =
                    {
                        (byte)(buf[idx + 4] ^ 0x21),
                        (byte)(buf[idx + 5] ^ 0x12),
                        (byte)(buf[idx + 6] ^ 0xA4),
                        (byte)(buf[idx + 7] ^ 0x42)
                    };
                    mappedEp = new IPEndPoint(new IPAddress(ip), port);
                    return true;
                }
                if (fam == 2 && attrLen >= 20)
                {
                    byte[] ip = new byte[16];
                    for (int k = 0; k < 16; k++) ip[k] = (byte)(buf[idx + 4 + k] ^ buf[4 + k]);
                    mappedEp = new IPEndPoint(new IPAddress(ip), port);
                    return true;
                }
            }
            else if (attrType == 0x0001 && attrLen >= 8) // MAPPED-ADDRESS
            {
                byte fam = buf[idx + 1];
                int port = BinaryPrimitives.ReadUInt16BigEndian(buf.Slice(idx + 2, 2));
                if (fam == 1)
                {
                    byte[] ip = buf.Slice(idx + 4, 4).ToArray();
                    fallbackMapped = new IPEndPoint(new IPAddress(ip), port);
                }
            }

            idx += (attrLen + 3) & ~3;
        }

        if (fallbackMapped != null)
        {
            mappedEp = fallbackMapped;
            return true;
        }
        return false;
    }
}

/// <summary>
/// 0-RTT XOR-FEC codec: XORs [2-byte Big-Endian actualLength][packetPayload...] across each group
/// so even a dropped shorter final packet of a frame reconstructs with exact byte length!
/// </summary>
public static class XorFecCodec
{
    public static byte[] BuildParity(IReadOnlyList<byte[]> groupPackets)
    {
        int maxLen = 0;
        for (int i = 0; i < groupPackets.Count; i++)
        {
            if (groupPackets[i].Length > maxLen) maxLen = groupPackets[i].Length;
        }
        byte[] parity = new byte[2 + maxLen];
        for (int i = 0; i < groupPackets.Count; i++)
        {
            byte[] p = groupPackets[i];
            int len = p.Length;
            parity[0] ^= (byte)(len >> 8);
            parity[1] ^= (byte)(len & 0xFF);
            for (int j = 0; j < len; j++)
            {
                parity[2 + j] ^= p[j];
            }
        }
        return parity;
    }

    public static int BuildParitySpan(ReadOnlySpan<byte> annexB, int groupStart, int groupCount, int maxPayload, Span<byte> dest)
    {
        int maxLen = 0;
        for (int k = 0; k < groupCount; k++)
        {
            int off = (groupStart + k) * maxPayload;
            int len = Math.Min(maxPayload, Math.Max(0, annexB.Length - off));
            if (len > maxLen) maxLen = len;
        }
        int outLen = 2 + maxLen;
        if (dest.Length < outLen) return 0;
        dest.Slice(0, outLen).Clear();
        int vecSize = System.Numerics.Vector<byte>.Count;
        for (int k = 0; k < groupCount; k++)
        {
            int off = (groupStart + k) * maxPayload;
            int len = Math.Min(maxPayload, Math.Max(0, annexB.Length - off));
            dest[0] ^= (byte)(len >> 8);
            dest[1] ^= (byte)(len & 0xFF);
            var src = annexB.Slice(off, len);
            var dBody = dest.Slice(2, len);
            int j = 0;
            if (System.Numerics.Vector.IsHardwareAccelerated && len >= vecSize)
            {
                for (; j + vecSize <= len; j += vecSize)
                {
                    var v = new System.Numerics.Vector<byte>(dBody.Slice(j, vecSize)) ^ new System.Numerics.Vector<byte>(src.Slice(j, vecSize));
                    v.CopyTo(dBody.Slice(j, vecSize));
                }
            }
            for (; j < len; j++) dBody[j] ^= src[j];
        }
        return outLen;
    }

    public static byte[]? RecoverMissing(byte[]?[] groupPackets, byte[] parity)
    {
        if (parity.Length < 2) return null;
        int missingIdx = -1;
        for (int i = 0; i < groupPackets.Length; i++)
        {
            if (groupPackets[i] == null)
            {
                if (missingIdx >= 0) return null; // More than 1 packet missing
                missingIdx = i;
            }
        }
        if (missingIdx < 0) return null;

        byte[] acc = new byte[parity.Length];
        Buffer.BlockCopy(parity, 0, acc, 0, parity.Length);
        for (int i = 0; i < groupPackets.Length; i++)
        {
            if (i == missingIdx) continue;
            byte[] p = groupPackets[i]!;
            int len = p.Length;
            acc[0] ^= (byte)(len >> 8);
            acc[1] ^= (byte)(len & 0xFF);
            int lim = Math.Min(len, acc.Length - 2);
            for (int j = 0; j < lim; j++)
            {
                acc[2 + j] ^= p[j];
            }
        }

        int recoveredLen = (acc[0] << 8) | acc[1];
        if (recoveredLen < 0 || recoveredLen > acc.Length - 2) return null;
        byte[] result = new byte[recoveredLen];
        Buffer.BlockCopy(acc, 2, result, 0, recoveredLen);
        return result;
    }
}

/// <summary>
/// UltraLink v8.0 GF(2^8) Vandermonde Reed-Solomon FEC (poly 0x11D, generator 2).
/// Recovers up to 4 simultaneous burst-lost packets per group in 0-RTT with exact 2-byte length prefix.
/// Hardware-accelerated via AVX2 / SSSE3 split-nibble PSHUFB SIMD (15-25x faster for 2K/4K 120Hz bitrates).
/// Bit-exact with Android UltraLinkProtocol.ReedSolomonFecCodec and iOS ReedSolomonFecCodec.
/// </summary>
public static class ReedSolomonFecCodec
{
    private static readonly byte[] GfExp = new byte[512];
    private static readonly byte[] GfLog = new byte[256];
    private static readonly byte[][] MulTable = new byte[256][];
    private static readonly Vector128<byte>[] LowNibble128 = new Vector128<byte>[256];
    private static readonly Vector128<byte>[] HighNibble128 = new Vector128<byte>[256];
    private static readonly Vector256<byte>[] LowNibble256 = new Vector256<byte>[256];
    private static readonly Vector256<byte>[] HighNibble256 = new Vector256<byte>[256];

    static ReedSolomonFecCodec()
    {
        int x = 1;
        for (int i = 0; i < 255; i++)
        {
            GfExp[i] = (byte)x;
            GfLog[x] = (byte)i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) GfExp[i] = GfExp[i - 255];

        var loArr = new byte[16];
        var hiArr = new byte[16];
        for (int a = 0; a < 256; a++)
        {
            var row = new byte[256];
            if (a != 0)
            {
                int la = GfLog[a];
                for (int b = 1; b < 256; b++)
                    row[b] = GfExp[la + GfLog[b]];
            }
            MulTable[a] = row;
            for (int n = 0; n < 16; n++)
            {
                loArr[n] = row[n];
                hiArr[n] = row[n << 4];
            }
            var v128Lo = Unsafe.ReadUnaligned<Vector128<byte>>(ref loArr[0]);
            var v128Hi = Unsafe.ReadUnaligned<Vector128<byte>>(ref hiArr[0]);
            LowNibble128[a] = v128Lo;
            HighNibble128[a] = v128Hi;
            LowNibble256[a] = Vector256.Create(v128Lo, v128Lo);
            HighNibble256[a] = Vector256.Create(v128Hi, v128Hi);
        }
    }

    private static byte GfMul(byte a, byte b) => MulTable[a][b];
    private static byte GfInv(byte a) => a == 0 ? (byte)0 : GfExp[255 - GfLog[a]];
    public static byte Coeff(int parityIdx, int dataIdx) => parityIdx == 0 ? (byte)1 : GfExp[(parityIdx * dataIdx) % 255];

    private static void MulAccSpan(ReadOnlySpan<byte> src, Span<byte> dst, byte coeff)
    {
        int len = Math.Min(src.Length, dst.Length);
        if (len <= 0 || coeff == 0) return;

        int j = 0;
        ref byte srcRef = ref MemoryMarshal.GetReference(src);
        ref byte dstRef = ref MemoryMarshal.GetReference(dst);

        if (coeff == 1)
        {
            if (Avx2.IsSupported && len >= 32)
            {
                for (; j <= len - 32; j += 32)
                {
                    var sv = Unsafe.ReadUnaligned<Vector256<byte>>(ref Unsafe.Add(ref srcRef, j));
                    var dv = Unsafe.ReadUnaligned<Vector256<byte>>(ref Unsafe.Add(ref dstRef, j));
                    Unsafe.WriteUnaligned(ref Unsafe.Add(ref dstRef, j), Avx2.Xor(dv, sv));
                }
            }
            if (Sse2.IsSupported && len - j >= 16)
            {
                for (; j <= len - 16; j += 16)
                {
                    var sv = Unsafe.ReadUnaligned<Vector128<byte>>(ref Unsafe.Add(ref srcRef, j));
                    var dv = Unsafe.ReadUnaligned<Vector128<byte>>(ref Unsafe.Add(ref dstRef, j));
                    Unsafe.WriteUnaligned(ref Unsafe.Add(ref dstRef, j), Sse2.Xor(dv, sv));
                }
            }
            for (; j < len; j++) dst[j] ^= src[j];
            return;
        }

        if (Avx2.IsSupported && len >= 32)
        {
            var lowTbl = LowNibble256[coeff];
            var highTbl = HighNibble256[coeff];
            var mask0F = Vector256.Create((byte)0x0F);
            for (; j <= len - 32; j += 32)
            {
                var sv = Unsafe.ReadUnaligned<Vector256<byte>>(ref Unsafe.Add(ref srcRef, j));
                var lo = Avx2.And(sv, mask0F);
                var hi = Avx2.And(Avx2.ShiftRightLogical(sv.AsUInt16(), 4).AsByte(), mask0F);
                var prod = Avx2.Xor(Avx2.Shuffle(lowTbl, lo), Avx2.Shuffle(highTbl, hi));
                var dv = Unsafe.ReadUnaligned<Vector256<byte>>(ref Unsafe.Add(ref dstRef, j));
                Unsafe.WriteUnaligned(ref Unsafe.Add(ref dstRef, j), Avx2.Xor(dv, prod));
            }
        }
        if (Ssse3.IsSupported && len - j >= 16)
        {
            var lowTbl = LowNibble128[coeff];
            var highTbl = HighNibble128[coeff];
            var mask0F = Vector128.Create((byte)0x0F);
            for (; j <= len - 16; j += 16)
            {
                var sv = Unsafe.ReadUnaligned<Vector128<byte>>(ref Unsafe.Add(ref srcRef, j));
                var lo = Sse2.And(sv, mask0F);
                var hi = Sse2.And(Sse2.ShiftRightLogical(sv.AsUInt16(), 4).AsByte(), mask0F);
                var prod = Sse2.Xor(Ssse3.Shuffle(lowTbl, lo), Ssse3.Shuffle(highTbl, hi));
                var dv = Unsafe.ReadUnaligned<Vector128<byte>>(ref Unsafe.Add(ref dstRef, j));
                Unsafe.WriteUnaligned(ref Unsafe.Add(ref dstRef, j), Sse2.Xor(dv, prod));
            }
        }
        byte[] mul = MulTable[coeff];
        for (; j < len; j++) dst[j] ^= mul[src[j]];
    }

    public static int BuildParitySpan(ReadOnlySpan<byte> annexB, int groupStart, int groupCount, int parityIdx, int maxPayload, Span<byte> dest)
    {
        if (parityIdx == 0)
            return XorFecCodec.BuildParitySpan(annexB, groupStart, groupCount, maxPayload, dest);

        int maxLen = 0;
        for (int k = 0; k < groupCount; k++)
        {
            int off = (groupStart + k) * maxPayload;
            int len = Math.Min(maxPayload, Math.Max(0, annexB.Length - off));
            if (len > maxLen) maxLen = len;
        }
        int outLen = 2 + maxLen;
        if (dest.Length < outLen) return 0;
        dest.Slice(0, outLen).Clear();

        for (int k = 0; k < groupCount; k++)
        {
            int off = (groupStart + k) * maxPayload;
            int len = Math.Min(maxPayload, Math.Max(0, annexB.Length - off));
            byte c = Coeff(parityIdx, k);
            byte[] mul = MulTable[c];
            dest[0] ^= mul[(byte)(len >> 8)];
            dest[1] ^= mul[(byte)(len & 0xFF)];
            if (len > 0)
                MulAccSpan(annexB.Slice(off, len), dest.Slice(2, len), c);
        }
        return outLen;
    }

    public static Dictionary<int, byte[]>? RecoverMissing(byte[]?[] groupPackets, IReadOnlyDictionary<int, byte[]> parities)
    {
        int kCount = groupPackets.Length;
        var missing = new List<int>(4);
        for (int i = 0; i < kCount; i++)
        {
            if (groupPackets[i] == null) missing.Add(i);
        }
        int m = missing.Count;
        if (m == 0 || m > 4 || parities.Count < m) return null;

        var pIdxList = new List<int>(m);
        int maxParityLen = 0;
        foreach (var kv in parities)
        {
            if (kv.Value == null || kv.Value.Length < 2) continue;
            pIdxList.Add(kv.Key);
            if (kv.Value.Length > maxParityLen) maxParityLen = kv.Value.Length;
            if (pIdxList.Count == m) break;
        }
        if (pIdxList.Count < m || maxParityLen < 2) return null;

        // Build RHS syndromes: syn[r] = parity[r] XOR sum_{known k} coeff(p_r, k) * data[k]
        var syn = new byte[m][];
        for (int r = 0; r < m; r++)
        {
            int pIdx = pIdxList[r];
            byte[] pBuf = parities[pIdx];
            var s = new byte[maxParityLen];
            Buffer.BlockCopy(pBuf, 0, s, 0, pBuf.Length);
            for (int k = 0; k < kCount; k++)
            {
                var pkt = groupPackets[k];
                if (pkt == null) continue;
                byte c = Coeff(pIdx, k);
                byte[] mul = MulTable[c];
                int len = pkt.Length;
                s[0] ^= mul[(byte)(len >> 8)];
                s[1] ^= mul[(byte)(len & 0xFF)];
                int lim = Math.Min(len, maxParityLen - 2);
                if (lim > 0)
                    MulAccSpan(pkt.AsSpan(0, lim), s.AsSpan(2, lim), c);
            }
            syn[r] = s;
        }

        // Build M x M matrix A[r, c] = Coeff(pIdxList[r], missing[c]) and invert via Gauss-Jordan over GF(2^8)
        var a = new byte[m, m];
        var inv = new byte[m, m];
        for (int r = 0; r < m; r++)
        {
            inv[r, r] = 1;
            for (int c = 0; c < m; c++) a[r, c] = Coeff(pIdxList[r], missing[c]);
        }

        for (int col = 0; col < m; col++)
        {
            int pivot = -1;
            for (int r = col; r < m; r++)
            {
                if (a[r, col] != 0) { pivot = r; break; }
            }
            if (pivot < 0) return null;
            if (pivot != col)
            {
                for (int c = 0; c < m; c++)
                {
                    (a[col, c], a[pivot, c]) = (a[pivot, c], a[col, c]);
                    (inv[col, c], inv[pivot, c]) = (inv[pivot, c], inv[col, c]);
                }
            }
            byte invPivot = GfInv(a[col, col]);
            if (invPivot != 1)
            {
                for (int c = 0; c < m; c++)
                {
                    a[col, c] = GfMul(a[col, c], invPivot);
                    inv[col, c] = GfMul(inv[col, c], invPivot);
                }
            }
            for (int r = 0; r < m; r++)
            {
                if (r == col || a[r, col] == 0) continue;
                byte f = a[r, col];
                for (int c = 0; c < m; c++)
                {
                    a[r, c] ^= GfMul(f, a[col, c]);
                    inv[r, c] ^= GfMul(f, inv[col, c]);
                }
            }
        }

        var recovered = new Dictionary<int, byte[]>(m);
        var buf = new byte[maxParityLen];
        for (int i = 0; i < m; i++)
        {
            Array.Clear(buf, 0, maxParityLen);
            for (int r = 0; r < m; r++)
            {
                byte w = inv[i, r];
                if (w == 0) continue;
                MulAccSpan(syn[r], buf, w);
            }
            int recLen = (buf[0] << 8) | buf[1];
            if (recLen < 0 || recLen > maxParityLen - 2) return null;
            byte[] res = new byte[recLen];
            Buffer.BlockCopy(buf, 2, res, 0, recLen);
            recovered[missing[i]] = res;
        }
        return recovered;
    }
}

/// <summary>
/// Lightweight reliable ordered UDP control/input/RPC channel (M7RC + M7RA with fragmentation &amp; SACK).
/// </summary>
public sealed class ReliableUdpChannel
{
    private sealed class OutPacket
    {
        public uint Seq;
        public byte[] RawBytes = Array.Empty<byte>();
        public long LastSentMs;
        public int Retries;
    }

    private sealed class InFragment
    {
        public byte MsgType;
        public ushort FragIdx;
        public ushort FragTotal;
        public byte[] Payload = Array.Empty<byte>();
    }

    private readonly uint _connId;
    private readonly Action<byte[]> _sendRaw;
    private readonly Action<byte, byte[]> _onMessage;

    private readonly object _txLock = new();
    private readonly SortedDictionary<uint, OutPacket> _unacked = new();
    private uint _nextTxSeq = 1;

    private readonly object _rxLock = new();
    private readonly SortedDictionary<uint, InFragment> _rxBuf = new();
    private uint _nextRxSeq = 1;
    private long _rxGapStartMs = 0;
    private readonly List<byte[]> _reassembly = new();
    private byte _reassemblyType;
    private int _reassemblyTotal;

    private volatile int _srttMs = 30;

    public ReliableUdpChannel(uint connId, Action<byte[]> sendRaw, Action<byte, byte[]> onMessage)
    {
        _connId = connId;
        _sendRaw = sendRaw;
        _onMessage = onMessage;
    }

    public void UpdateRtt(int rttMs)
    {
        if (rttMs <= 0) return;
        _srttMs = Math.Clamp((_srttMs * 3 + rttMs) / 4, 4, 400);
    }

    public void SendMessage(byte msgType, ReadOnlySpan<byte> payload)
    {
        int totalFrags = Math.Max(1, (payload.Length + UltraLinkProtocol.MaxReliablePayload - 1) / UltraLinkProtocol.MaxReliablePayload);
        if (totalFrags > ushort.MaxValue) throw new ArgumentException("Payload too large for ReliableUdpChannel");

        long now = Environment.TickCount64;
        var toSend = new List<byte[]>(totalFrags);

        lock (_txLock)
        {
            for (int f = 0; f < totalFrags; f++)
            {
                int off = f * UltraLinkProtocol.MaxReliablePayload;
                int len = Math.Min(UltraLinkProtocol.MaxReliablePayload, payload.Length - off);
                uint seq = _nextTxSeq++;

                byte[] pkt = new byte[19 + len];
                BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), UltraLinkProtocol.MAGIC_REL_CTRL);
                BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(4, 4), _connId);
                BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(8, 4), seq);
                pkt[12] = msgType;
                BinaryPrimitives.WriteUInt16BigEndian(pkt.AsSpan(13, 2), (ushort)f);
                BinaryPrimitives.WriteUInt16BigEndian(pkt.AsSpan(15, 2), (ushort)totalFrags);
                BinaryPrimitives.WriteUInt16BigEndian(pkt.AsSpan(17, 2), (ushort)len);
                if (len > 0) payload.Slice(off, len).CopyTo(pkt.AsSpan(19));

                _unacked[seq] = new OutPacket { Seq = seq, RawBytes = pkt, LastSentMs = now, Retries = 0 };
                toSend.Add(pkt);
            }
        }

        for (int i = 0; i < toSend.Count; i++)
        {
            try { _sendRaw(toSend[i]); } catch { }
            if (toSend.Count > 10 && ((i + 1) % 10 == 0) && i + 1 < toSend.Count)
            {
                Thread.Sleep(1);
            }
        }
    }

    public void HandleIncomingCtrl(ReadOnlySpan<byte> pkt)
    {
        if (pkt.Length < 19) return;
        uint seq = BinaryPrimitives.ReadUInt32BigEndian(pkt.Slice(8, 4));
        byte msgType = pkt[12];
        ushort fragIdx = BinaryPrimitives.ReadUInt16BigEndian(pkt.Slice(13, 2));
        ushort fragTotal = BinaryPrimitives.ReadUInt16BigEndian(pkt.Slice(15, 2));
        ushort len = BinaryPrimitives.ReadUInt16BigEndian(pkt.Slice(17, 2));
        if (19 + len > pkt.Length || fragTotal == 0 || fragIdx >= fragTotal) return;

        var ready = new List<(byte Type, byte[] Data)>();
        uint ackSeq;
        uint sackMask = 0;

        lock (_rxLock)
        {
            if (seq >= _nextRxSeq && (seq - _nextRxSeq) < 512 && _rxBuf.Count < 512 && !_rxBuf.ContainsKey(seq))
            {
                byte[] body = len > 0 ? pkt.Slice(19, len).ToArray() : Array.Empty<byte>();
                _rxBuf[seq] = new InFragment { MsgType = msgType, FragIdx = fragIdx, FragTotal = fragTotal, Payload = body };
            }

            void DrainConsecutive()
            {
                while (_rxBuf.TryGetValue(_nextRxSeq, out var frag))
                {
                    _rxBuf.Remove(_nextRxSeq);
                    _nextRxSeq++;

                    if (frag.FragTotal == 1)
                    {
                        ready.Add((frag.MsgType, frag.Payload));
                    }
                    else
                    {
                        if (frag.FragIdx == 0)
                        {
                            _reassembly.Clear();
                            _reassemblyType = frag.MsgType;
                            _reassemblyTotal = frag.FragTotal;
                        }
                        if (frag.FragIdx == _reassembly.Count && frag.FragTotal == _reassemblyTotal)
                        {
                            _reassembly.Add(frag.Payload);
                            if (_reassembly.Count == _reassemblyTotal)
                            {
                                int totalLen = 0;
                                for (int i = 0; i < _reassembly.Count; i++) totalLen += _reassembly[i].Length;
                                byte[] full = new byte[totalLen];
                                int pos = 0;
                                for (int i = 0; i < _reassembly.Count; i++)
                                {
                                    Buffer.BlockCopy(_reassembly[i], 0, full, pos, _reassembly[i].Length);
                                    pos += _reassembly[i].Length;
                                }
                                ready.Add((_reassemblyType, full));
                                _reassembly.Clear();
                                _reassemblyTotal = 0;
                            }
                        }
                    }
                }
            }

            DrainConsecutive();
            if (_rxBuf.Count == 0)
            {
                _rxGapStartMs = 0;
            }
            else
            {
                long nowMs = Environment.TickCount64;
                bool isMultiFrag = _reassemblyTotal > 1;
                if (!isMultiFrag)
                {
                    foreach (var kv in _rxBuf)
                    {
                        if (kv.Value.FragTotal > 1) { isMultiFrag = true; break; }
                        break;
                    }
                }
                long gapLimitMs = isMultiFrag ? 2800L : 650L;
                if (_rxGapStartMs == 0) _rxGapStartMs = nowMs;
                else if (nowMs - _rxGapStartMs >= gapLimitMs)
                {
                    // Auto-recover from a permanently dropped/expired sequence so input never deadlocks!
                    foreach (uint firstKey in _rxBuf.Keys) { _nextRxSeq = firstKey; break; }
                    _reassembly.Clear();
                    _reassemblyTotal = 0;
                    _rxGapStartMs = 0;
                    DrainConsecutive();
                    if (_rxBuf.Count > 0) _rxGapStartMs = nowMs;
                }
            }

            ackSeq = _nextRxSeq - 1;
            for (int bit = 0; bit < 32; bit++)
            {
                if (_rxBuf.ContainsKey(_nextRxSeq + 1 + (uint)bit))
                {
                    sackMask |= (1u << bit);
                }
            }
        }

        // Send immediate ACK
        byte[] ack = new byte[16];
        BinaryPrimitives.WriteUInt32BigEndian(ack.AsSpan(0, 4), UltraLinkProtocol.MAGIC_REL_ACK);
        BinaryPrimitives.WriteUInt32BigEndian(ack.AsSpan(4, 4), _connId);
        BinaryPrimitives.WriteUInt32BigEndian(ack.AsSpan(8, 4), ackSeq);
        BinaryPrimitives.WriteUInt32BigEndian(ack.AsSpan(12, 4), sackMask);
        try { _sendRaw(ack); } catch { }

        foreach (var item in ready)
        {
            try { _onMessage(item.Type, item.Data); } catch { }
        }
    }

    public void HandleIncomingAck(ReadOnlySpan<byte> pkt)
    {
        if (pkt.Length < 16) return;
        uint ackSeq = BinaryPrimitives.ReadUInt32BigEndian(pkt.Slice(8, 4));
        uint sackMask = BinaryPrimitives.ReadUInt32BigEndian(pkt.Slice(12, 4));

        lock (_txLock)
        {
            var toRemove = new List<uint>();
            foreach (uint s in _unacked.Keys)
            {
                if (s <= ackSeq) toRemove.Add(s);
                else break;
            }
            foreach (uint s in toRemove) _unacked.Remove(s);

            if (sackMask != 0)
            {
                for (int bit = 0; bit < 32; bit++)
                {
                    if ((sackMask & (1u << bit)) != 0)
                    {
                        _unacked.Remove(ackSeq + 2 + (uint)bit);
                    }
                }
            }
        }
    }

    public void PumpRetransmits()
    {
        long now = Environment.TickCount64;
        int baseRto = Math.Clamp((int)(_srttMs * 1.5), 16, 220);
        var resend = new List<byte[]>();

        lock (_txLock)
        {
            var expired = new List<uint>();
            foreach (var kv in _unacked)
            {
                var p = kv.Value;
                int expFactor = p.Retries < 4 ? (1 << Math.Min(p.Retries, 2)) : 4;
                int rto = Math.Min(350, baseRto * expFactor);
                if (now - p.LastSentMs >= rto)
                {
                    p.Retries++;
                    if (p.Retries > 45)
                    {
                        expired.Add(kv.Key);
                        continue;
                    }
                    p.LastSentMs = now;
                    resend.Add(p.RawBytes);
                    if (resend.Count >= 40) break;
                }
            }
            foreach (uint k in expired) _unacked.Remove(k);
        }

        for (int i = 0; i < resend.Count; i++)
        {
            try { _sendRaw(resend[i]); } catch { }
            if (resend.Count > 12 && ((i + 1) % 12 == 0) && i + 1 < resend.Count)
            {
                Thread.Sleep(1);
            }
        }
    }
}
