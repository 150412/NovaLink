import Foundation
import CryptoKit

/// Bit-exact Swift counterpart of Windows UltraLinkProtocol.cs and Android UltraLinkProtocol.java.
public enum UltraLinkProtocol {
    public static let defaultUdpPort: UInt16 = 47996
    public static let defaultRelayPort: UInt16 = 47997
    public static let maxVideoPayload: Int = 1160
    public static let maxReliablePayload: Int = 1150
    public static let maxVideoPacketsPerFrame: Int = 4096

    // 4-byte ASCII Big-Endian Magic Headers
    public static let magicPunch: UInt32     = 0x4D37504E // "M7PN"
    public static let magicPunchAck: UInt32  = 0x4D375041 // "M7PA"
    public static let magicKeepalive: UInt32 = 0x4D374B41 // "M7KA"
    public static let magicKaAck: UInt32     = 0x4D374B52 // "M7KR"
    public static let magicRelay: UInt32     = 0x4D37524C // "M7RL"
    public static let magicRelCtrl: UInt32   = 0x4D375243 // "M7RC"
    public static let magicRelAck: UInt32    = 0x4D375241 // "M7RA"
    public static let magicInput: UInt32     = 0x4D37494E // "M7IN"
    public static let magicVideo: UInt32     = 0x4D375644 // "M7VD"
    public static let magicFec: UInt32       = 0x4D374643 // "M7FC"
    public static let magicRsFec: UInt32     = 0x4D375246 // "M7RF" (UltraLink v8.0 Reed-Solomon multi-parity FEC)
    public static let magicNack: UInt32      = 0x4D374E4B // "M7NK"
    public static let magicIdr: UInt32       = 0x4D374944 // "M7ID"
    public static let magicAudio: UInt32     = 0x4D374155 // "M7AU"
    public static let magicSecure: UInt32    = 0x4D375345 // "M7SE" (UltraLink v7.2+ AES-256-GCM envelope)

    // In-band M7VD flags (pkt[20]) for UltraLink v8.0 live codec / HDR10 / True-Color 4:4:4 signaling
    public static let videoFlagKeyframe: UInt8   = 0x01
    public static let videoFlagCodecHevc: UInt8  = 0x02
    public static let videoFlagCodecAv1: UInt8   = 0x04
    public static let videoFlagHdr10: UInt8      = 0x08
    public static let videoFlagChroma444: UInt8  = 0x10
    public static let videoFlagChromaAux: UInt8  = 0x20

    // Reliable control message types inside M7RC
    public static let msgHello: UInt8           = 0x01
    public static let msgWelcome: UInt8         = 0x02
    public static let msgKeyExchangeReq: UInt8  = 0x03
    public static let msgKeyExchangeResp: UInt8 = 0x04
    public static let msgInputRel: UInt8        = 0x05
    public static let msgReqIdr: UInt8      = 0x06
    public static let msgReconfig: UInt8    = 0x07
    public static let msgDisplayInfo: UInt8 = 0x08
    public static let msgReconfigAck: UInt8 = 0x09
    public static let msgRpcReq: UInt8      = 0x10
    public static let msgRpcResp: UInt8     = 0x11
    public static let msgClose: UInt8       = 0x1F

    // Input subtypes (iOS -> Windows PC NativeStreamHost)
    public static let inAbsMouse: UInt8        = 1
    public static let inRelMouse: UInt8        = 2
    public static let inMouseBtn: UInt8        = 3
    public static let inMouseScroll: UInt8     = 4
    public static let inKey: UInt8             = 5
    public static let inUnicode: UInt8         = 6
    public static let inReleaseAll: UInt8      = 7
    public static let inTouch: UInt8           = 8
    public static let inTrackpadGesture: UInt8 = 9
    public static let inTrackpadMove: UInt8    = 10

    // MARK: - Big-Endian Wire Helpers

    @inline(__always)
    public static func readUInt16BE(_ data: Data, at offset: Int) -> UInt16 {
        guard offset >= 0, offset + 2 <= data.count else { return 0 }
        let b0 = UInt16(data[data.startIndex + offset])
        let b1 = UInt16(data[data.startIndex + offset + 1])
        return (b0 << 8) | b1
    }

    @inline(__always)
    public static func readUInt32BE(_ data: Data, at offset: Int) -> UInt32 {
        guard offset >= 0, offset + 4 <= data.count else { return 0 }
        let s = data.startIndex + offset
        return (UInt32(data[s]) << 24)
            | (UInt32(data[s + 1]) << 16)
            | (UInt32(data[s + 2]) << 8)
            | UInt32(data[s + 3])
    }

    @inline(__always)
    public static func readInt64BE(_ data: Data, at offset: Int) -> Int64 {
        Int64(bitPattern: readUInt64BE(data, at: offset))
    }

    @inline(__always)
    public static func readUInt64BE(_ data: Data, at offset: Int) -> UInt64 {
        guard offset >= 0, offset + 8 <= data.count else { return 0 }
        let s = data.startIndex + offset
        var v: UInt64 = 0
        for i in 0..<8 {
            v = (v << 8) | UInt64(data[s + i])
        }
        return v
    }

    public static func appendUInt16BE(_ out: inout Data, _ v: UInt16) {
        out.append(UInt8((v >> 8) & 0xFF))
        out.append(UInt8(v & 0xFF))
    }

    public static func appendInt16BE(_ out: inout Data, _ v: Int16) {
        appendUInt16BE(&out, UInt16(bitPattern: v))
    }

    public static func appendUInt32BE(_ out: inout Data, _ v: UInt32) {
        out.append(UInt8((v >> 24) & 0xFF))
        out.append(UInt8((v >> 16) & 0xFF))
        out.append(UInt8((v >> 8) & 0xFF))
        out.append(UInt8(v & 0xFF))
    }

    public static func appendUInt64BE(_ out: inout Data, _ v: UInt64) {
        for shift in stride(from: 56, through: 0, by: -8) {
            out.append(UInt8((v >> shift) & 0xFF))
        }
    }

    public static func appendInt64BE(_ out: inout Data, _ v: Int64) {
        appendUInt64BE(&out, UInt64(bitPattern: v))
    }

    // MARK: - Packet Builders

    public static func buildPunchPacket(isAck: Bool, sessionNonce: UInt64, timestampMs: Int64, candidateTag: UInt32) -> Data {
        var pkt = Data(capacity: 24)
        appendUInt32BE(&pkt, isAck ? magicPunchAck : magicPunch)
        appendUInt64BE(&pkt, sessionNonce)
        appendInt64BE(&pkt, timestampMs)
        appendUInt32BE(&pkt, candidateTag)
        return pkt
    }

    public static func buildKeepalivePacket(connId: UInt32, timestampMs: Int64, measuredRttMs: Int, need3dCursorProbe: Bool = false) -> Data {
        var pkt = Data(capacity: 21)
        appendUInt32BE(&pkt, magicKeepalive)
        appendUInt32BE(&pkt, connId)
        appendInt64BE(&pkt, timestampMs)
        let clampedRtt = UInt32(max(1, min(4999, measuredRttMs)))
        appendUInt32BE(&pkt, clampedRtt)
        pkt.append(need3dCursorProbe ? 1 : 0)
        return pkt
    }

    public static func wrapRelayPacket(roomHash16: Data, inner: Data) -> Data {
        var pkt = Data(capacity: 20 + inner.count)
        appendUInt32BE(&pkt, magicRelay)
        if roomHash16.count >= 16 {
            pkt.append(roomHash16.prefix(16))
        } else {
            pkt.append(roomHash16)
            pkt.append(Data(repeating: 0, count: 16 - roomHash16.count))
        }
        pkt.append(inner)
        return pkt
    }

    public static func computeRelayRoomHash(sessionNonce: UInt64, token: String = "") -> Data {
        let hex = String(format: "%016llx", sessionNonce)
        let raw = "ms7-relay:\(hex):\(token)"
        let digest = SHA256.hash(data: Data(raw.utf8))
        return Data(digest.prefix(16))
    }

    public static func nowEpochMs() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000.0)
    }

    public static func uptimeMs() -> Int64 {
        Int64(DispatchTime.now().uptimeNanoseconds / 1_000_000)
    }
}

// MARK: - AES-256-GCM Signaling Crypto (Bit-Exact with C# & Java)

public enum SignalingCrypto {
    public static func deriveDeviceTopic(_ deviceId: String) -> String {
        let clean = deviceId.filter(\.isNumber)
        let hash = SHA256.hash(data: Data("ms7-dev-t:\(clean)".utf8))
        let hex = hash.map { String(format: "%02x", $0) }.joined()
        return "ms7/d/\(hex.prefix(16))"
    }

    public static func deriveDeviceKey(_ deviceId: String) -> SymmetricKey {
        let clean = deviceId.filter(\.isNumber)
        let hash = SHA256.hash(data: Data("ms7-dev-k:\(clean)".utf8))
        return SymmetricKey(data: Data(hash))
    }

    /// Wire format: Base64([12B nonce][ciphertext][16B GCM tag])
    public static func encryptBase64(key: SymmetricKey, plaintextJson: String) -> String? {
        guard let plain = plaintextJson.data(using: .utf8) else { return nil }
        do {
            let sealed = try AES.GCM.seal(plain, using: key)
            guard let combined = sealed.combined else { return nil }
            return combined.base64EncodedString()
        } catch {
            return nil
        }
    }

    public static func decryptBase64(key: SymmetricKey, base64Payload: String) -> String? {
        guard let combined = Data(base64Encoded: base64Payload.trimmingCharacters(in: .whitespacesAndNewlines)),
              combined.count >= 28 else { return nil }
        do {
            let box = try AES.GCM.SealedBox(combined: combined)
            let plain = try AES.GCM.open(box, using: key)
            return String(data: plain, encoding: .utf8)
        } catch {
            return nil
        }
    }

    public static func hmacSha256Hex(key: Data, message: String) -> String {
        let mac = HMAC<SHA256>.authenticationCode(for: Data(message.utf8), using: SymmetricKey(data: key))
        return mac.map { String(format: "%02x", $0) }.joined()
    }

    public static func computeAuthProofHex(secret: String, domain: String, idOrConn: String, nonceHex: String, tsMs: Int64) -> String {
        let keyHash = Data(SHA256.hash(data: Data("ms7-ak:\(secret)".utf8)))
        return hmacSha256Hex(key: keyHash, message: "\(domain):\(idOrConn):\(nonceHex):\(tsMs)")
    }

    public static func deriveSessionKey(matchedSecret: String, connId: UInt32, clientNonceHex: String, hostNonceHex: String) -> Data {
        let raw = "ms7-sess:\(matchedSecret):\(connId):\(clientNonceHex.lowercased()):\(hostNonceHex.lowercased())"
        return Data(SHA256.hash(data: Data(raw.utf8)))
    }

    public static func computeHostProofHex(sessionKey32: Data, clientNonceHex: String, hostNonceHex: String) -> String {
        let msg = "ms7-host:\(clientNonceHex.lowercased()):\(hostNonceHex.lowercased())"
        return hmacSha256Hex(key: sessionKey32, message: msg)
    }

    public static func constantTimeEqualsAscii(_ a: String, _ b: String) -> Bool {
        let ba = Array(a.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().utf8)
        let bb = Array(b.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().utf8)
        guard ba.count == bb.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<ba.count { diff |= (ba[i] ^ bb[i]) }
        return diff == 0
    }

    // MARK: - UltraLink v7.2 ECDH P-256 + HKDF-SHA256 PFS

    public static func bytesToHexLower(_ data: Data) -> String {
        data.map { String(format: "%02x", $0) }.joined()
    }

    public static func hexToData(_ hex: String) -> Data? {
        let clean = hex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard clean.count % 2 == 0 else { return nil }
        var bytes = [UInt8]()
        bytes.reserveCapacity(clean.count / 2)
        var idx = clean.startIndex
        while idx < clean.endIndex {
            let next = clean.index(idx, offsetBy: 2)
            guard let b = UInt8(clean[idx..<next], radix: 16) else { return nil }
            bytes.append(b)
            idx = next
        }
        return Data(bytes)
    }

    public static func hmacSha256Bytes(key: Data, message: Data) -> Data {
        let mac = HMAC<SHA256>.authenticationCode(for: message, using: SymmetricKey(data: key))
        return Data(mac)
    }

    public static func createEphemeralP256KeyPair() -> (privateKey: P256.KeyAgreement.PrivateKey, pubHex130: String) {
        let key = P256.KeyAgreement.PrivateKey()
        return (key, bytesToHexLower(key.publicKey.x963Representation))
    }

    public static func deriveP256SharedSecret(privateKey: P256.KeyAgreement.PrivateKey, peerPubHex: String) -> Data? {
        let clean = peerPubHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard clean.count == 130, let pub65 = hexToData(clean), pub65.count == 65, pub65[pub65.startIndex] == 0x04 else {
            return nil
        }
        guard let peerPub = try? P256.KeyAgreement.PublicKey(x963Representation: pub65),
              let shared = try? privateKey.sharedSecretFromKeyAgreement(with: peerPub) else {
            return nil
        }
        let raw = shared.withUnsafeBytes { Data($0) }
        return raw.count == 32 ? raw : nil
    }

    public static func computeKex3AuthProofHex(secret: String, connId: UInt32, clientNonceHex: String, clientPubHex: String, tsMs: Int64) -> String {
        let keyHash = Data(SHA256.hash(data: Data("ms7-ak:\(secret)".utf8)))
        let msg = "kex3:\(connId):\(clientNonceHex.lowercased()):\(clientPubHex.lowercased()):\(tsMs)"
        return hmacSha256Hex(key: keyHash, message: msg)
    }

    public static func derivePfsSessionKey(
        shared32: Data,
        matchedSecret: String,
        connId: UInt32,
        clientNonceHex: String,
        hostNonceHex: String,
        clientPubHex: String,
        hostPubHex: String
    ) -> Data {
        let saltRaw = "ms7-hkdf-salt:\(matchedSecret):\(connId):\(clientNonceHex.lowercased()):\(hostNonceHex.lowercased())"
        let salt = Data(SHA256.hash(data: Data(saltRaw.utf8)))
        let prk = hmacSha256Bytes(key: salt, message: shared32)
        let info = Data("ms7-v3-aead:\(clientPubHex.lowercased()):\(hostPubHex.lowercased())\u{01}".utf8)
        return hmacSha256Bytes(key: prk, message: info)
    }

    public static func computeHost3ProofHex(
        sessionKey32: Data,
        clientNonceHex: String,
        hostNonceHex: String,
        clientPubHex: String,
        hostPubHex: String
    ) -> String {
        let msg = "ms7-host3:\(clientNonceHex.lowercased()):\(hostNonceHex.lowercased()):\(clientPubHex.lowercased()):\(hostPubHex.lowercased())"
        return hmacSha256Hex(key: sessionKey32, message: msg)
    }
}

// MARK: - UltraLink v7.2 Per-Session AES-256-GCM Envelope ("M7SE")

public final class SecureEnvelopeCipher {
    public static let headerSize = 16
    public static let tagSize = 16
    public static let overheadSize = headerSize + tagSize
    private static let replayWindowBits: UInt64 = 2048

    private static let dirC2H: [UInt8] = [0x43, 0x32, 0x48, 0x00] // "C2H\0"
    private static let dirH2C: [UInt8] = [0x48, 0x32, 0x43, 0x00] // "H2C\0"

    private let connId: UInt32
    private let txDir: [UInt8]
    private let rxDir: [UInt8]
    private let key: SymmetricKey
    private let txLock = NSLock()
    private let rxLock = NSLock()
    private var txSeq: UInt64 = 0
    private var rxMaxSeq: UInt64 = 0
    private var rxWin: [UInt64] = Array(repeating: 0, count: 32)

    public init(key32: Data, connId: UInt32, isHost: Bool) {
        self.connId = connId
        self.txDir = isHost ? Self.dirH2C : Self.dirC2H
        self.rxDir = isHost ? Self.dirC2H : Self.dirH2C
        self.key = SymmetricKey(data: key32)
    }

    public func encrypt(_ plaintext: Data) -> Data? {
        txLock.lock()
        txSeq &+= 1
        let seq = txSeq
        txLock.unlock()

        var header = Data(capacity: Self.headerSize)
        UltraLinkProtocol.appendUInt32BE(&header, UltraLinkProtocol.magicSecure)
        UltraLinkProtocol.appendUInt32BE(&header, connId)
        UltraLinkProtocol.appendUInt64BE(&header, seq)

        var nonceBytes = Data(capacity: 12)
        nonceBytes.append(contentsOf: txDir)
        UltraLinkProtocol.appendUInt64BE(&nonceBytes, seq)

        guard let nonce = try? AES.GCM.Nonce(data: nonceBytes),
              let sealed = try? AES.GCM.seal(plaintext, using: key, nonce: nonce, authenticating: header) else {
            return nil
        }
        var out = Data(capacity: Self.headerSize + sealed.ciphertext.count + Self.tagSize)
        out.append(header)
        out.append(sealed.ciphertext)
        out.append(sealed.tag)
        return out
    }

    public func decrypt(_ envelope: Data) -> Data? {
        guard envelope.count >= Self.overheadSize else { return nil }
        guard UltraLinkProtocol.readUInt32BE(envelope, at: 0) == UltraLinkProtocol.magicSecure else { return nil }
        guard UltraLinkProtocol.readUInt32BE(envelope, at: 4) == connId else { return nil }
        let seq = UltraLinkProtocol.readUInt64BE(envelope, at: 8)
        guard seq > 0 else { return nil }

        rxLock.lock()
        if seq <= rxMaxSeq && isReplayLocked(rxMaxSeq - seq) {
            rxLock.unlock()
            return nil
        }
        rxLock.unlock()

        let s = envelope.startIndex
        let header = envelope[s..<(s + Self.headerSize)]
        let ctEnd = s + envelope.count - Self.tagSize
        let ciphertext = envelope[(s + Self.headerSize)..<ctEnd]
        let tag = envelope[ctEnd..<(s + envelope.count)]

        var nonceBytes = Data(capacity: 12)
        nonceBytes.append(contentsOf: rxDir)
        UltraLinkProtocol.appendUInt64BE(&nonceBytes, seq)

        guard let nonce = try? AES.GCM.Nonce(data: nonceBytes),
              let box = try? AES.GCM.SealedBox(nonce: nonce, ciphertext: ciphertext, tag: tag),
              let plain = try? AES.GCM.open(box, using: key, authenticating: header) else {
            return nil
        }

        rxLock.lock()
        advanceWindowLocked(seq)
        rxLock.unlock()
        return plain
    }

    private func isReplayLocked(_ diff: UInt64) -> Bool {
        if diff >= Self.replayWindowBits { return true }
        let word = Int(diff >> 6)
        let bit = diff & 63
        return (rxWin[word] & (1 << bit)) != 0
    }

    private func advanceWindowLocked(_ seq: UInt64) {
        if seq > rxMaxSeq {
            let shift = seq - rxMaxSeq
            if shift >= Self.replayWindowBits {
                rxWin = Array(repeating: 0, count: 32)
            } else {
                let wordShift = Int(shift >> 6)
                let bitShift = Int(shift & 63)
                for i in stride(from: rxWin.count - 1, through: 0, by: -1) {
                    let src = i - wordShift
                    var val: UInt64 = src >= 0 ? rxWin[src] : 0
                    if bitShift != 0 {
                        val <<= bitShift
                        if src - 1 >= 0 {
                            val |= (rxWin[src - 1] >> (64 - bitShift))
                        }
                    }
                    rxWin[i] = val
                }
            }
            rxWin[0] |= 1
            rxMaxSeq = seq
        } else {
            let diff = rxMaxSeq - seq
            if diff < Self.replayWindowBits {
                let word = Int(diff >> 6)
                let bit = diff & 63
                rxWin[word] |= (1 << bit)
            }
        }
    }
}

// MARK: - RFC 5389 STUN Helper

public enum StunHelper {
    public static let domesticStunServers: [(host: String, port: UInt16)] = [
        ("stun.douyucdn.cn", 18000),
        ("stun.hitv.com", 3478),
        ("stun.chat.bilibili.com", 3478),
        ("stun.miwifi.com", 3478)
    ]

    public static func buildBindingRequest() -> (packet: Data, txId: Data) {
        var tx = Data(count: 12)
        for i in 0..<12 { tx[i] = UInt8.random(in: 0...255) }
        var req = Data(capacity: 20)
        req.append(contentsOf: [0x00, 0x01, 0x00, 0x00, 0x21, 0x12, 0xA4, 0x42])
        req.append(tx)
        return (req, tx)
    }

    public static func isStunResponse(_ data: Data) -> Bool {
        guard data.count >= 20 else { return false }
        let s = data.startIndex
        return data[s] == 0x01 && data[s + 1] == 0x01
            && data[s + 4] == 0x21 && data[s + 5] == 0x12
            && data[s + 6] == 0xA4 && data[s + 7] == 0x42
    }

    public static func parseMappedAddress(_ data: Data, expectedTxId: Data? = nil) -> (ip: String, port: UInt16)? {
        guard isStunResponse(data) else { return nil }
        if let expected = expectedTxId, expected.count == 12 {
            let rxTx = Data(data[(data.startIndex + 8)..<(data.startIndex + 20)])
            if rxTx != expected { return nil }
        }
        let msgLen = Int(UltraLinkProtocol.readUInt16BE(data, at: 2))
        let end = min(data.count, 20 + msgLen)
        var idx = 20
        var fallback: (String, UInt16)? = nil

        while idx + 4 <= end {
            let attrType = UltraLinkProtocol.readUInt16BE(data, at: idx)
            let attrLen = Int(UltraLinkProtocol.readUInt16BE(data, at: idx + 2))
            idx += 4
            if idx + attrLen > end { break }

            let s = data.startIndex + idx
            if attrType == 0x0020 && attrLen >= 8 { // XOR-MAPPED-ADDRESS
                let family = data[s + 1]
                let port = UltraLinkProtocol.readUInt16BE(data, at: idx + 2) ^ 0x2112
                if family == 1 {
                    let b0 = data[s + 4] ^ 0x21
                    let b1 = data[s + 5] ^ 0x12
                    let b2 = data[s + 6] ^ 0xA4
                    let b3 = data[s + 7] ^ 0x42
                    return ("\(b0).\(b1).\(b2).\(b3)", port)
                }
            } else if attrType == 0x0001 && attrLen >= 8 { // MAPPED-ADDRESS
                let family = data[s + 1]
                let port = UltraLinkProtocol.readUInt16BE(data, at: idx + 2)
                if family == 1 {
                    let ip = "\(data[s + 4]).\(data[s + 5]).\(data[s + 6]).\(data[s + 7])"
                    fallback = (ip, port)
                }
            }
            idx += (attrLen + 3) & ~3
        }
        return fallback
    }
}

// MARK: - 0-RTT XOR-FEC Single-Packet Recovery

public enum XorFecCodec {
    public static func recoverMissing(groupPackets: [Data?], parity: Data) -> Data? {
        guard parity.count >= 2 else { return nil }
        var missingIdx = -1
        for i in 0..<groupPackets.count {
            if groupPackets[i] == nil {
                if missingIdx >= 0 { return nil } // >1 missing
                missingIdx = i
            }
        }
        guard missingIdx >= 0 else { return nil }

        var acc = [UInt8](parity)
        for i in 0..<groupPackets.count where i != missingIdx {
            guard let pkt = groupPackets[i] else { continue }
            let len = pkt.count
            acc[0] ^= UInt8((len >> 8) & 0xFF)
            acc[1] ^= UInt8(len & 0xFF)
            let lim = min(len, acc.count - 2)
            pkt.withUnsafeBytes { raw in
                guard let ptr = raw.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return }
                for j in 0..<lim {
                    acc[2 + j] ^= ptr[j]
                }
            }
        }

        let recLen = (Int(acc[0]) << 8) | Int(acc[1])
        guard recLen >= 0 && recLen <= acc.count - 2 else { return nil }
        return Data(acc[2..<(2 + recLen)])
    }
}

// MARK: - UltraLink v8.0 GF(2^8) Vandermonde Reed-Solomon FEC

public enum ReedSolomonFecCodec {
    private static let tables: (exp: [UInt8], log: [UInt8], mul: [[UInt8]]) = {
        var exp = [UInt8](repeating: 0, count: 512)
        var log = [UInt8](repeating: 0, count: 256)
        var x = 1
        for i in 0..<255 {
            exp[i] = UInt8(x)
            log[x] = UInt8(i)
            x <<= 1
            if (x & 0x100) != 0 { x ^= 0x11D }
        }
        for i in 255..<512 { exp[i] = exp[i - 255] }
        var mul = Array(repeating: [UInt8](repeating: 0, count: 256), count: 256)
        for a in 1..<256 {
            let la = Int(log[a])
            for b in 1..<256 {
                mul[a][b] = exp[la + Int(log[b])]
            }
        }
        return (exp, log, mul)
    }()

    private static func gfMul(_ a: UInt8, _ b: UInt8) -> UInt8 { tables.mul[Int(a)][Int(b)] }
    private static func gfInv(_ a: UInt8) -> UInt8 { a == 0 ? 0 : tables.exp[255 - Int(tables.log[Int(a)])] }
    public static func coeff(parityIdx: Int, dataIdx: Int) -> UInt8 {
        parityIdx == 0 ? 1 : tables.exp[(parityIdx * dataIdx) % 255]
    }

    public static func recoverMissing(groupPackets: [Data?], parities: [Int: Data]) -> [Int: Data]? {
        let kCount = groupPackets.count
        var missing: [Int] = []
        for i in 0..<kCount where groupPackets[i] == nil {
            missing.append(i)
            if missing.count > 4 { return nil }
        }
        let m = missing.count
        guard m > 0, parities.count >= m else { return nil }

        var pIdxs: [Int] = []
        var pBufs: [Data] = []
        var maxLen = 0
        for (pIdx, data) in parities {
            guard data.count >= 2 else { continue }
            pIdxs.append(pIdx)
            pBufs.append(data)
            if data.count > maxLen { maxLen = data.count }
            if pIdxs.count == m { break }
        }
        guard pIdxs.count == m, maxLen >= 2 else { return nil }

        var syn = Array(repeating: [UInt8](repeating: 0, count: maxLen), count: m)
        for r in 0..<m {
            let pb = [UInt8](pBufs[r])
            for j in 0..<pb.count { syn[r][j] = pb[j] }
            for k in 0..<kCount {
                guard let pkt = groupPackets[k] else { continue }
                let mul = tables.mul[Int(coeff(parityIdx: pIdxs[r], dataIdx: k))]
                let len = pkt.count
                syn[r][0] ^= mul[(len >> 8) & 0xFF]
                syn[r][1] ^= mul[len & 0xFF]
                let lim = min(len, maxLen - 2)
                pkt.withUnsafeBytes { raw in
                    guard let ptr = raw.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return }
                    for j in 0..<lim { syn[r][2 + j] ^= mul[Int(ptr[j])] }
                }
            }
        }

        var a = Array(repeating: [UInt8](repeating: 0, count: m), count: m)
        var inv = Array(repeating: [UInt8](repeating: 0, count: m), count: m)
        for r in 0..<m {
            inv[r][r] = 1
            for c in 0..<m { a[r][c] = coeff(parityIdx: pIdxs[r], dataIdx: missing[c]) }
        }

        for col in 0..<m {
            var pivot = -1
            for r in col..<m where a[r][col] != 0 { pivot = r; break }
            guard pivot >= 0 else { return nil }
            if pivot != col {
                a.swapAt(col, pivot)
                inv.swapAt(col, pivot)
            }
            let invP = gfInv(a[col][col])
            if invP != 1 {
                for c in 0..<m {
                    a[col][c] = gfMul(a[col][c], invP)
                    inv[col][c] = gfMul(inv[col][c], invP)
                }
            }
            for r in 0..<m where r != col && a[r][col] != 0 {
                let f = a[r][col]
                for c in 0..<m {
                    a[r][c] ^= gfMul(f, a[col][c])
                    inv[r][c] ^= gfMul(f, inv[col][c])
                }
            }
        }

        var out: [Int: Data] = [:]
        var buf = [UInt8](repeating: 0, count: maxLen)
        for i in 0..<m {
            for j in 0..<maxLen { buf[j] = 0 }
            for r in 0..<m {
                let w = inv[i][r]
                guard w != 0 else { continue }
                let mul = tables.mul[Int(w)]
                for j in 0..<maxLen { buf[j] ^= mul[Int(syn[r][j])] }
            }
            let recLen = (Int(buf[0]) << 8) | Int(buf[1])
            guard recLen >= 0 && recLen <= maxLen - 2 else { return nil }
            out[missing[i]] = Data(buf[2..<(2 + recLen)])
        }
        return out
    }
}

// MARK: - Lightweight Reliable Ordered UDP Control/Input/RPC Channel (M7RC / M7RA)

public final class ReliableUdpChannel {
    private struct OutPacket {
        let seq: UInt32
        let rawBytes: Data
        var lastSentMs: Int64
        var retries: Int
    }

    private struct InFragment {
        let msgType: UInt8
        let fragIdx: UInt16
        let fragTotal: UInt16
        let payload: Data
    }

    private let connId: UInt32
    private let sendRaw: (Data) -> Void
    private let onMessage: (UInt8, Data) -> Void

    private let txLock = NSLock()
    private var unacked: [UInt32: OutPacket] = [:]
    private var nextTxSeq: UInt32 = 1

    private let rxLock = NSLock()
    private var rxBuf: [UInt32: InFragment] = [:]
    private var nextRxSeq: UInt32 = 1
    private var rxGapStartMs: Int64 = 0
    private var reassembly: [Data] = []
    private var reassemblyType: UInt8 = 0
    private var reassemblyTotal: Int = 0

    private var srttMs: Int = 30

    public init(connId: UInt32, sendRaw: @escaping (Data) -> Void, onMessage: @escaping (UInt8, Data) -> Void) {
        self.connId = connId
        self.sendRaw = sendRaw
        self.onMessage = onMessage
    }

    public func updateRtt(_ rttMs: Int) {
        guard rttMs > 0 else { return }
        txLock.lock()
        srttMs = max(4, min(400, (srttMs * 3 + rttMs) / 4))
        txLock.unlock()
    }

    public func sendMessage(type: UInt8, payload: Data) {
        let maxP = UltraLinkProtocol.maxReliablePayload
        let totalFrags = max(1, (payload.count + maxP - 1) / maxP)
        guard totalFrags <= Int(UInt16.max) else { return }
        let now = UltraLinkProtocol.uptimeMs()
        var toSend: [Data] = []
        toSend.reserveCapacity(totalFrags)

        txLock.lock()
        for f in 0..<totalFrags {
            let off = f * maxP
            let len = min(maxP, max(0, payload.count - off))
            let seq = nextTxSeq
            nextTxSeq &+= 1

            var pkt = Data(capacity: 19 + len)
            UltraLinkProtocol.appendUInt32BE(&pkt, UltraLinkProtocol.magicRelCtrl)
            UltraLinkProtocol.appendUInt32BE(&pkt, connId)
            UltraLinkProtocol.appendUInt32BE(&pkt, seq)
            pkt.append(type)
            UltraLinkProtocol.appendUInt16BE(&pkt, UInt16(f))
            UltraLinkProtocol.appendUInt16BE(&pkt, UInt16(totalFrags))
            UltraLinkProtocol.appendUInt16BE(&pkt, UInt16(len))
            if len > 0 {
                let start = payload.startIndex + off
                pkt.append(payload[start..<(start + len)])
            }
            unacked[seq] = OutPacket(seq: seq, rawBytes: pkt, lastSentMs: now, retries: 0)
            toSend.append(pkt)
        }
        txLock.unlock()

        for (idx, p) in toSend.enumerated() {
            sendRaw(p)
            if toSend.count > 10 && ((idx + 1) % 10 == 0) && idx + 1 < toSend.count {
                usleep(1200)
            }
        }
    }

    public func handleIncomingCtrl(_ pkt: Data) {
        guard pkt.count >= 19 else { return }
        let seq = UltraLinkProtocol.readUInt32BE(pkt, at: 8)
        let msgType = pkt[pkt.startIndex + 12]
        let fragIdx = UltraLinkProtocol.readUInt16BE(pkt, at: 13)
        let fragTotal = UltraLinkProtocol.readUInt16BE(pkt, at: 15)
        let len = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 17))
        guard 19 + len <= pkt.count, fragTotal > 0, fragIdx < fragTotal else { return }

        var ready: [(UInt8, Data)] = []
        var ackSeq: UInt32 = 0
        var sackMask: UInt32 = 0

        rxLock.lock()
        if seq >= nextRxSeq && (seq &- nextRxSeq) < 512 && rxBuf.count < 512 && rxBuf[seq] == nil {
            let start = pkt.startIndex + 19
            let body = len > 0 ? Data(pkt[start..<(start + len)]) : Data()
            rxBuf[seq] = InFragment(msgType: msgType, fragIdx: fragIdx, fragTotal: fragTotal, payload: body)
        }

        func drainConsecutive() {
            while let frag = rxBuf.removeValue(forKey: nextRxSeq) {
                nextRxSeq &+= 1
                if frag.fragTotal == 1 {
                    ready.append((frag.msgType, frag.payload))
                } else {
                    if frag.fragIdx == 0 {
                        reassembly.removeAll(keepingCapacity: true)
                        reassemblyType = frag.msgType
                        reassemblyTotal = Int(frag.fragTotal)
                    }
                    if Int(frag.fragIdx) == reassembly.count && Int(frag.fragTotal) == reassemblyTotal {
                        reassembly.append(frag.payload)
                        if reassembly.count == reassemblyTotal {
                            var full = Data()
                            for part in reassembly { full.append(part) }
                            ready.append((reassemblyType, full))
                            reassembly.removeAll(keepingCapacity: true)
                            reassemblyTotal = 0
                        }
                    }
                }
            }
        }

        drainConsecutive()
        if rxBuf.isEmpty {
            rxGapStartMs = 0
        } else {
            let nowMs = UltraLinkProtocol.uptimeMs()
            var isMultiFrag = reassemblyTotal > 1
            if !isMultiFrag, let minKey = rxBuf.keys.min(), let firstFrag = rxBuf[minKey], firstFrag.fragTotal > 1 {
                isMultiFrag = true
            }
            let gapLimitMs: Int64 = isMultiFrag ? 2800 : 650
            if rxGapStartMs == 0 {
                rxGapStartMs = nowMs
            } else if nowMs - rxGapStartMs >= gapLimitMs {
                if let minKey = rxBuf.keys.min() {
                    nextRxSeq = minKey
                }
                reassembly.removeAll(keepingCapacity: true)
                reassemblyTotal = 0
                rxGapStartMs = 0
                drainConsecutive()
                if !rxBuf.isEmpty { rxGapStartMs = nowMs }
            }
        }

        ackSeq = nextRxSeq &- 1
        for bit in 0..<32 {
            if rxBuf[nextRxSeq &+ 1 &+ UInt32(bit)] != nil {
                sackMask |= (1 << UInt32(bit))
            }
        }
        rxLock.unlock()

        var ack = Data(capacity: 16)
        UltraLinkProtocol.appendUInt32BE(&ack, UltraLinkProtocol.magicRelAck)
        UltraLinkProtocol.appendUInt32BE(&ack, connId)
        UltraLinkProtocol.appendUInt32BE(&ack, ackSeq)
        UltraLinkProtocol.appendUInt32BE(&ack, sackMask)
        sendRaw(ack)

        for (t, d) in ready {
            onMessage(t, d)
        }
    }

    public func handleIncomingAck(_ pkt: Data) {
        guard pkt.count >= 16 else { return }
        let ackSeq = UltraLinkProtocol.readUInt32BE(pkt, at: 8)
        let sackMask = UltraLinkProtocol.readUInt32BE(pkt, at: 12)

        txLock.lock()
        for k in Array(unacked.keys) where k <= ackSeq {
            unacked.removeValue(forKey: k)
        }
        if sackMask != 0 {
            for bit in 0..<32 where (sackMask & (1 << UInt32(bit))) != 0 {
                unacked.removeValue(forKey: ackSeq &+ 2 &+ UInt32(bit))
            }
        }
        txLock.unlock()
    }

    public func pumpRetransmits() {
        let now = UltraLinkProtocol.uptimeMs()
        var resend: [Data] = []

        txLock.lock()
        let baseRto = Int64(max(12, min(120, Int(Double(srttMs) * 1.4))))
        let sortedKeys = unacked.keys.sorted()
        var expired: [UInt32] = []
        for k in sortedKeys {
            guard var p = unacked[k] else { continue }
            let effRto = min(Int64(350), baseRto << min(p.retries, 4))
            if now - p.lastSentMs >= effRto {
                p.retries += 1
                if p.retries > 45 {
                    expired.append(k)
                    continue
                }
                p.lastSentMs = now
                unacked[k] = p
                resend.append(p.rawBytes)
                if resend.count >= 40 { break }
            }
        }
        for k in expired { unacked.removeValue(forKey: k) }
        txLock.unlock()

        for (idx, raw) in resend.enumerated() {
            sendRaw(raw)
            if resend.count > 12 && ((idx + 1) % 12 == 0) && idx + 1 < resend.count {
                usleep(1200)
            }
        }
    }
}
