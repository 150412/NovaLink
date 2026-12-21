using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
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
    public const uint MAGIC_FEC       = 0x4D374643u; // "M7FC"
    public const uint MAGIC_NACK      = 0x4D374E4Bu; // "M7NK"
    public const uint MAGIC_IDR       = 0x4D374944u; // "M7ID"
    public const uint MAGIC_AUDIO     = 0x4D374155u; // "M7AU"

    // Reliable control message types (inside M7RC)
    public const byte MSG_HELLO     = 0x01;
    public const byte MSG_WELCOME   = 0x02;
    public const byte MSG_INPUT_REL = 0x05;
    public const byte MSG_REQ_IDR   = 0x06;
    public const byte MSG_RECONFIG  = 0x07;
    public const byte MSG_RPC_REQ   = 0x10;
    public const byte MSG_RPC_RESP  = 0x11;
    public const byte MSG_CLOSE     = 0x1F;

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
        for (int k = 0; k < groupCount; k++)
        {
            int off = (groupStart + k) * maxPayload;
            int len = Math.Min(maxPayload, Math.Max(0, annexB.Length - off));
            dest[0] ^= (byte)(len >> 8);
            dest[1] ^= (byte)(len & 0xFF);
            var src = annexB.Slice(off, len);
            for (int j = 0; j < len; j++) dest[2 + j] ^= src[j];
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
/// Lightweight reliable ordered UDP control/input/RPC channel (M7RC + M7RA with fragmentation & SACK).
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

        foreach (byte[] p in toSend)
        {
            try { _sendRaw(p); } catch { }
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
            if (seq >= _nextRxSeq && !_rxBuf.ContainsKey(seq))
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
                if (_rxGapStartMs == 0) _rxGapStartMs = nowMs;
                else if (nowMs - _rxGapStartMs >= 650)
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
        int rto = Math.Clamp((int)(_srttMs * 1.4), 12, 120);
        var resend = new List<byte[]>();

        lock (_txLock)
        {
            var expired = new List<uint>();
            foreach (var kv in _unacked)
            {
                var p = kv.Value;
                if (now - p.LastSentMs >= rto)
                {
                    p.Retries++;
                    if (p.Retries > 60)
                    {
                        expired.Add(kv.Key);
                        continue;
                    }
                    p.LastSentMs = now;
                    resend.Add(p.RawBytes);
                    if (resend.Count >= 16) break;
                }
            }
            foreach (uint k in expired) _unacked.Remove(k);
        }

        foreach (byte[] raw in resend)
        {
            try { _sendRaw(raw); } catch { }
        }
    }
}
