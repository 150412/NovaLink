import Foundation
import AVFoundation
import QuartzCore

/// Full UltraLink v7 Direct UDP Streaming Client for iOS (1:1 parity with Android NativeStreamClient.java):
///   - M7VD video reassembly + 0-RTT XOR-FEC (M7FC) + 1-RTT Selective NACK (M7NK) + Fast IDR (M7ID)
///   - Zero-copy VideoToolbox hardware decoding into AVSampleBufferDisplayLayer at up to 120Hz ProMotion
///   - Independent 48kHz stereo audio (M7AU)
///   - Split input: zero-HOL unreliable moves/scroll/touch-move (M7IN) + reliable clicks/keys/gestures/RPC (M7RC)
///   - Dynamic M7KA 3D cursor visibility probing (byte 20) + M7KR host cursor unlock notification (byte 16)
///   - Full native aspect-ratio `/api/v1/prepare-display` & `/api/v1/release-display` virtual display lifecycle
public final class NativeStreamClient {
    public struct Stats {
        public var width: Int = 0
        public var height: Int = 0
        public var fps: Int = 0
        public var rttMs: Int = 0
        public var bitrateKbps: Int = 0
        public var codec: String = "HEVC"
        public var routeTag: String = ""
        public var routeDetail: String = ""
        public var fecRecovered: Int = 0
    }

    public struct StreamLaunchOptions {
        public var width: Int
        public var height: Int
        public var fps: Int
        public var bitrateKbps: Int
        public var phoneNativeW: Int
        public var phoneNativeH: Int
        public var lockDisplayW: Int
        public var lockDisplayH: Int
        public var lockDisplayHz: Int
        public var preferredHostDpiScale: Int
        public var preferHevc: Bool
        public var preferredCodec: String
        public var hdrEnabled: Bool
        public var chroma444Enabled: Bool
        public var enableAudio: Bool
        public var p2pSmartOpt: Bool
        public var qualityLevel: Int
        public var customBitrateMode: Bool
        public var customRelay: String
        public var skipPrepareDisplay: Bool

        public init(
            width: Int, height: Int, fps: Int, bitrateKbps: Int,
            phoneNativeW: Int, phoneNativeH: Int,
            lockDisplayW: Int = 0, lockDisplayH: Int = 0, lockDisplayHz: Int = 120,
            preferredHostDpiScale: Int = 0,
            preferHevc: Bool, preferredCodec: String = "auto",
            hdrEnabled: Bool = false, chroma444Enabled: Bool = false,
            enableAudio: Bool, p2pSmartOpt: Bool,
            qualityLevel: Int, customBitrateMode: Bool,
            customRelay: String, skipPrepareDisplay: Bool = false
        ) {
            self.width = width
            self.height = height
            self.fps = fps
            self.bitrateKbps = bitrateKbps
            self.phoneNativeW = phoneNativeW
            self.phoneNativeH = phoneNativeH
            self.lockDisplayW = lockDisplayW > 0 ? lockDisplayW : phoneNativeW
            self.lockDisplayH = lockDisplayH > 0 ? lockDisplayH : phoneNativeH
            self.lockDisplayHz = lockDisplayHz
            self.preferredHostDpiScale = preferredHostDpiScale
            self.preferHevc = preferHevc
            self.preferredCodec = preferredCodec
            self.hdrEnabled = hdrEnabled
            self.chroma444Enabled = chroma444Enabled
            self.enableAudio = enableAudio
            self.p2pSmartOpt = p2pSmartOpt
            self.qualityLevel = qualityLevel
            self.customBitrateMode = customBitrateMode
            self.customRelay = customRelay
            self.skipPrepareDisplay = skipPrepareDisplay
        }
    }

    public var onStatus: ((String) -> Void)?
    public var onMonitorDimensions: ((Int, Int) -> Void)?
    public var onConnected: ((Int, Int, Int, String, String, String, Bool, Bool) -> Void)?
    public var onReconfigApplied: ((Int, Int, Int, String, Bool, Bool) -> Void)?
    public var onStatsUpdated: ((Stats) -> Void)?
    public var onHostCursorVisibility: ((Bool) -> Void)?
    public var onAuthTokenRefreshed: ((String) -> Void)?
    public var onDisconnected: ((String, Bool) -> Void)? // (reason, isUnexpectedError)

    private final class FrameAssembly {
        let frameId: UInt32
        let ptsUs: Int64
        let flags: UInt8
        let isKey: Bool
        let isAux: Bool
        let pktTotal: Int
        let fecGroup: Int
        var chunks: [Data?]
        var gotCount: Int = 0
        var maxPktIdx: Int = -1
        var fecMap: [Int: (groupCount: Int, parity: Data)] = [:]
        var rsFecMap: [Int: (groupCount: Int, shards: [Int: Data])] = [:]
        let firstSeenMs: Int64
        var lastNackMs: Int64 = 0

        init(frameId: UInt32, ptsUs: Int64, flags: UInt8, pktTotal: Int, fecGroup: Int, nowMs: Int64) {
            self.frameId = frameId
            self.ptsUs = ptsUs
            self.flags = flags
            self.isKey = (flags & UltraLinkProtocol.videoFlagKeyframe) != 0
            self.isAux = (flags & UltraLinkProtocol.videoFlagChromaAux) != 0
            self.pktTotal = pktTotal
            self.fecGroup = fecGroup
            self.chunks = Array(repeating: nil, count: pktTotal)
            self.firstSeenMs = nowMs
        }
    }

    private let connId: UInt32 = UInt32.random(in: 100_000...2_000_000_000)
    private let inputQueue = DispatchQueue(label: "com.novalink.inputtx", qos: .userInteractive)
    private let stateLock = NSLock()

    private var endpoint: HostEndpoint?
    private var session: UltraLinkSession?
    private var relChannel: ReliableUdpChannel?
    private var cipher: SecureEnvelopeCipher?
    private var encryptOutbound = false
    private var kexIssuedAuthToken = ""
    private var videoDecoder: HardwareVideoDecoder?
    private var audioPlayer: AudioStreamPlayer?

    private var closed = false
    private var stopping = false
    private var connected = false
    private var audioEnabled = true
    private var need3dCursorProbe = false
    private var reconfigPendingFlush = false
    private var activeCodecName = "hevc"
    private var activeHdr10 = false
    private var activeChroma444 = false
    private var authToken = ""
    private var inputSeq: UInt32 = 1
    private var activeShortcutModCounts: [UInt16: Int] = [:]
    private var lastFedFrameId: Int64 = -1
    private var lastFedAuxFrameId: Int64 = -1
    private var lastIdrReqMs: Int64 = 0
    private var lastGapNackMs: Int64 = 0
    private var lastRttMs: Int = 15
    private var lastRxMs: Int64 = UltraLinkProtocol.uptimeMs()
    private var decodedFramesThisSec: Int = 0
    private var rxVideoBytesThisSec: Int64 = 0
    private var fecRecoveredCount: Int = 0
    private var liveStats = Stats()

    private let kexSem = DispatchSemaphore(value: 0)
    private var kexRespObj: [String: Any]?
    private let welcomeSem = DispatchSemaphore(value: 0)
    private var welcomeObj: [String: Any]?

    private var nextRpcId: Int32 = 1
    private var rpcSemaphores: [Int32: DispatchSemaphore] = [:]
    private var rpcResults: [Int32: (status: Int, body: Data)] = [:]

    public init() {}

    deinit {
        stop()
    }

    /// Resolves safe codec selection on iOS VideoToolbox.
    /// Both HDR10 (10-bit PQ Main10) and True Color 4:4:4 use HEVC to avoid AV1 green-screen / dual-instance limits.
    private static func resolveEffectiveCodec(_ requested: String, supportsAv1: Bool, hdr: Bool, chroma444: Bool) -> String {
        let low = requested.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let eff = low.isEmpty ? "auto" : low
        if hdr {
            return "hevc"
        }
        if chroma444 {
            if eff == "av1" || eff == "auto" { return "hevc" }
            return eff
        }
        if eff == "av1" && !supportsAv1 { return "hevc" }
        return eff
    }

    public var currentAuthToken: String {
        stateLock.lock()
        let t = authToken
        stateLock.unlock()
        return t
    }

    public var isConnected: Bool {
        stateLock.lock()
        let v = connected && !closed
        stateLock.unlock()
        return v
    }

    public var isEncryptedSession: Bool {
        stateLock.lock()
        let v = encryptOutbound && cipher != nil
        stateLock.unlock()
        return v
    }

    public var activeRouteDetail: String {
        stateLock.lock()
        let v = liveStats.routeDetail.isEmpty ? liveStats.routeTag : liveStats.routeDetail
        stateLock.unlock()
        return v
    }

    public func setAudioEnabled(_ enabled: Bool) {
        stateLock.lock()
        audioEnabled = enabled
        let aud = audioPlayer
        stateLock.unlock()
        if enabled { aud?.start() } else { aud?.stop() }
    }

    private func sendProtected(_ payload: Data) {
        stateLock.lock()
        let isCl = closed
        let sess = session
        let enc = encryptOutbound
        let c = cipher
        stateLock.unlock()
        guard !isCl, let sess = sess else { return }
        if enc, let c = c {
            if let wrapped = c.encrypt(payload) {
                sess.send(wrapped)
            }
        } else {
            sess.send(payload)
        }
    }

    public func setNeed3dCursorProbe(_ need: Bool) {
        stateLock.lock()
        let changed = (need3dCursorProbe != need)
        need3dCursorProbe = need
        let rtt = lastRttMs
        let isCl = closed
        stateLock.unlock()

        if changed && !isCl {
            sendProtected(UltraLinkProtocol.buildKeepalivePacket(
                connId: connId,
                timestampMs: UltraLinkProtocol.uptimeMs(),
                measuredRttMs: rtt,
                need3dCursorProbe: need
            ))
        }
    }

    public func start(
        endpoint: HostEndpoint,
        auth: String,
        options: StreamLaunchOptions,
        displayLayer: AVSampleBufferDisplayLayer,
        metalLayer: CAMetalLayer? = nil
    ) {
        stateLock.lock()
        self.authToken = auth.isEmpty ? endpoint.auth : auth
        stateLock.unlock()
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            self?.runConnectAndStream(endpoint: endpoint, auth: auth, options: options, displayLayer: displayLayer, metalLayer: metalLayer)
        }
    }

    public func sendReconfig(
        width: Int,
        height: Int,
        fps: Int,
        bitrateKbps: Int,
        codec: String,
        hdr: Bool,
        chroma444: Bool
    ) {
        stateLock.lock()
        let rel = relChannel
        let isCl = closed
        stateLock.unlock()
        guard !isCl, let rel = rel else { return }
        let supportsAv1 = HardwareVideoDecoder.supportsHardwareAv1()
        let allowAv1 = supportsAv1 && !hdr && !chroma444
        let effCodec = Self.resolveEffectiveCodec(codec, supportsAv1: supportsAv1, hdr: hdr, chroma444: chroma444)
        let obj: [String: Any] = [
            "width": width,
            "height": height,
            "fps": fps,
            "bitrateKbps": bitrateKbps,
            "codec": effCodec,
            "supportAv1": allowAv1,
            "hdr": hdr,
            "chroma444": chroma444,
            "support444": true
        ]
        if let data = try? JSONSerialization.data(withJSONObject: obj) {
            rel.sendMessage(type: UltraLinkProtocol.msgReconfig, payload: data)
        }
    }

    private func isClosed() -> Bool {
        stateLock.lock()
        let c = closed
        stateLock.unlock()
        return c
    }

    private func runConnectAndStream(
        endpoint: HostEndpoint,
        auth: String,
        options: StreamLaunchOptions,
        displayLayer: AVSampleBufferDisplayLayer,
        metalLayer: CAMetalLayer?
    ) {
        do {
            let sess = try WanDirectClient.connectToHostSync(endpoint: endpoint, customRelayOverride: options.customRelay) { [weak self] status in
                self?.notifyStatus(status)
            }
            if isClosed() {
                sess.close()
                return
            }

            let decoder = HardwareVideoDecoder(displayLayer: displayLayer, metalLayer: metalLayer)
            decoder.onRequestKeyframe = { [weak self] in
                self?.requestFastIdrThrottled()
            }
            let audio = AudioStreamPlayer()

            stateLock.lock()
            self.endpoint = endpoint
            self.session = sess
            self.authToken = auth.isEmpty ? endpoint.auth : auth
            self.audioEnabled = options.enableAudio
            self.videoDecoder = decoder
            self.audioPlayer = audio
            self.lastRttMs = sess.initialRttMs
            self.lastRxMs = UltraLinkProtocol.uptimeMs()
            self.liveStats.routeTag = sess.routeTag
            self.liveStats.routeDetail = sess.routeDetail
            self.liveStats.rttMs = sess.initialRttMs
            stateLock.unlock()

            let rel = ReliableUdpChannel(connId: connId, sendRaw: { [weak self] data in
                self?.sendProtected(data)
            }, onMessage: { [weak self] msgType, payload in
                self?.handleReliableMessage(msgType: msgType, payload: payload)
            })
            rel.updateRtt(sess.initialRttMs)

            stateLock.lock()
            self.relChannel = rel
            stateLock.unlock()

            let rxThread = Thread { [weak self] in self?.udpReceiveLoop() }
            rxThread.name = "MS7-iOS-UdpRx"
            rxThread.qualityOfService = .userInteractive
            rxThread.start()

            let pumpThread = Thread { [weak self] in self?.pumpAndKeepaliveLoop() }
            pumpThread.name = "MS7-iOS-Pump"
            pumpThread.start()

            // UltraLink v7.2 mandatory ECDH P-256 + HKDF-SHA256 M7SE key exchange (before prepare-display & HELLO)
            try performKeyExchange(rel: rel)

            // Adaptive WAN start bitrate cap matching Android applyAdaptiveWanParameters()
            var effBitrate = options.bitrateKbps
            if sess.isWan && options.p2pSmartOpt && !options.customBitrateMode {
                let wanCaps = [16_000, 11_000, 7_500, 4_500]
                let cap = wanCaps[max(0, min(wanCaps.count - 1, options.qualityLevel))]
                effBitrate = min(effBitrate, cap)
            }
            let effHevc = options.preferHevc || sess.isWan
            let supportsAv1 = HardwareVideoDecoder.supportsHardwareAv1()
            let allowAv1 = supportsAv1 && !options.hdrEnabled && !options.chroma444Enabled
            let reqCodec = options.preferredCodec.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let rawCodec = (reqCodec.isEmpty || reqCodec == "auto") ? (effHevc ? "auto" : "h264") : reqCodec
            let effCodec = Self.resolveEffectiveCodec(rawCodec, supportsAv1: supportsAv1, hdr: options.hdrEnabled, chroma444: options.chroma444Enabled)

            // Lock virtual display ONCE on connect (quality adjustments afterwards NEVER alter host virtual display!)
            if !options.skipPrepareDisplay {
                notifyStatus("正在锁定电脑虚拟屏 (\(options.lockDisplayW)×\(options.lockDisplayH) @\(options.lockDisplayHz)Hz)...")
                let prepBody: [String: Any] = [
                    "width": options.lockDisplayW,
                    "height": options.lockDisplayH,
                    "fps": options.lockDisplayHz,
                    "phoneW": options.phoneNativeW,
                    "phoneH": options.phoneNativeH,
                    "hdr": options.hdrEnabled,
                    "dpiScale": options.preferredHostDpiScale,
                    "clientId": HostApiClient.clientDeviceId(),
                    "clientName": HostApiClient.clientDeviceName(),
                    "os": AppConstants.osName,
                    "version": AppConstants.appVersion,
                    "auth": self.authToken
                ]
                var prepResp: (status: Int, body: Data)? = nil
                for attempt in 0..<2 {
                    if isClosed() { return }
                    prepResp = callRpc(path: "/api/v1/prepare-display", body: prepBody, timeoutMs: 8500)
                    if prepResp != nil { break }
                    if attempt == 0 { usleep(350_000) }
                }
                if let resp = prepResp,
                   let obj = try? JSONSerialization.jsonObject(with: resp.body) as? [String: Any],
                   (obj["reloadedSunshine"] as? Bool) == true {
                    usleep(450_000)
                }
            }

            if isClosed() { return }
            notifyStatus("正在建立 UltraLink v8 极速画面通道 (\(sess.routeTag))...")

            let helloObj: [String: Any] = [
                "auth": self.authToken,
                "clientName": HostApiClient.clientDeviceName(),
                "clientId": HostApiClient.clientDeviceId(),
                "os": AppConstants.osName,
                "version": AppConstants.appVersion,
                "width": options.width,
                "height": options.height,
                "fps": options.fps,
                "bitrateKbps": effBitrate,
                "codec": effCodec,
                "supportAv1": allowAv1,
                "hdr": options.hdrEnabled,
                "chroma444": options.chroma444Enabled,
                "support444": true,
                "supportRsFec": true,
                "isWan": sess.isWan,
                "audio": options.enableAudio
            ]
            guard let helloData = try? JSONSerialization.data(withJSONObject: helloObj) else {
                throw NSError(domain: "NovaLink", code: -1, userInfo: [NSLocalizedDescriptionKey: "编码 HELLO 失败"])
            }
            rel.sendMessage(type: UltraLinkProtocol.msgHello, payload: helloData)

            if welcomeSem.wait(timeout: .now() + .seconds(7)) != .success {
                throw NSError(domain: "NovaLink", code: -2, userInfo: [NSLocalizedDescriptionKey: "握手超时，请检查电脑防火墙是否放行 UDP 47996"])
            }

            stateLock.lock()
            let wObj = welcomeObj
            stateLock.unlock()

            guard let welcome = wObj else {
                throw NSError(domain: "NovaLink", code: -3, userInfo: [NSLocalizedDescriptionKey: "未收到主机握手响应"])
            }
            if (welcome["ok"] as? Bool) != true {
                let err = (welcome["error"] as? String) ?? "身份认证失败，请核对 6 位连接密码"
                throw NSError(domain: "NovaLink", code: 401, userInfo: [NSLocalizedDescriptionKey: err])
            }

            let rawNewToken = (welcome["authToken"] as? String) ?? ""
            let newToken = !rawNewToken.isEmpty ? rawNewToken : kexIssuedAuthToken
            if !newToken.isEmpty {
                stateLock.lock()
                authToken = newToken
                stateLock.unlock()
                DispatchQueue.main.async { [weak self] in
                    self?.onAuthTokenRefreshed?(newToken)
                }
            }

            let negW = (welcome["width"] as? Int) ?? options.width
            let negH = (welcome["height"] as? Int) ?? options.height
            let monW = (welcome["monitorWidth"] as? Int) ?? 0
            let monH = (welcome["monitorHeight"] as? Int) ?? 0
            let negFps = (welcome["fps"] as? Int) ?? options.fps
            let negCodec = (welcome["codec"] as? String) ?? (effHevc ? "hevc" : "h264")
            let negHdr = (welcome["hdr"] as? Bool) ?? false
            let neg444 = (welcome["chroma444"] as? Bool) ?? false
            let encoder = (welcome["encoder"] as? String) ?? "硬件编码"
            let dispName = (welcome["displayName"] as? String) ?? ""

            decoder.updateStreamDimensions(width: negW, height: negH)
            decoder.configure(codec: negCodec, hdr10: negHdr, chroma444: neg444)
            if options.enableAudio { audio.start() }

            stateLock.lock()
            connected = true
            activeCodecName = negCodec
            activeHdr10 = negHdr
            activeChroma444 = neg444
            liveStats.width = negW
            liveStats.height = negH
            let codecLabel = negCodec.lowercased().contains("av1") ? "AV1"
                : ((negCodec.lowercased().contains("hevc") || negCodec.lowercased().contains("265")) ? "HEVC" : "H.264")
            liveStats.codec = codecLabel + (negHdr ? "·HDR" : "") + (neg444 ? "·444" : "")
            stateLock.unlock()

            DispatchQueue.main.async { [weak self] in
                if monW > 0 && monH > 0 {
                    self?.onMonitorDimensions?(monW, monH)
                }
                self?.onConnected?(negW, negH, negFps, negCodec, encoder, dispName, sess.isWan, neg444)
            }
        } catch {
            stop()
            let shouldAutoRetry: Bool = {
                if let we = error as? WanDirectError {
                    switch we {
                    case .authFailed, .localNetworkDenied, .missingDeviceId:
                        return false
                    default:
                        return true
                    }
                }
                if (error as NSError).code == 401 { return false }
                return true
            }()
            DispatchQueue.main.async { [weak self] in
                self?.onDisconnected?(error.localizedDescription, shouldAutoRetry)
            }
        }
    }

    private func notifyStatus(_ msg: String) {
        DispatchQueue.main.async { [weak self] in
            self?.onStatus?(msg)
        }
    }

    private func performKeyExchange(rel: ReliableUdpChannel) throws {
        let clientEc = SignalingCrypto.createEphemeralP256KeyPair()
        let clientPubHex = clientEc.pubHex130

        var nonceBytes = [UInt8](repeating: 0, count: 16)
        for i in 0..<16 { nonceBytes[i] = UInt8.random(in: 0...255) }
        let clientNonceHex = nonceBytes.map { String(format: "%02x", $0) }.joined()
        let ts = UltraLinkProtocol.nowEpochMs()
        stateLock.lock()
        let effectiveSecret = authToken.trimmingCharacters(in: .whitespacesAndNewlines)
        stateLock.unlock()

        let authProof = effectiveSecret.isEmpty
            ? ""
            : SignalingCrypto.computeKex3AuthProofHex(
                secret: effectiveSecret,
                connId: connId,
                clientNonceHex: clientNonceHex,
                clientPubHex: clientPubHex,
                tsMs: ts
            )

        let reqObj: [String: Any] = [
            "proto": 3,
            "clientId": HostApiClient.clientDeviceId(),
            "clientNonce": clientNonceHex,
            "clientPub": clientPubHex,
            "authProof": authProof,
            "ts": ts
        ]
        guard let reqData = try? JSONSerialization.data(withJSONObject: reqObj) else {
            throw NSError(domain: "NovaLink", code: -10, userInfo: [NSLocalizedDescriptionKey: "构造密钥协商请求失败"])
        }
        rel.sendMessage(type: UltraLinkProtocol.msgKeyExchangeReq, payload: reqData)

        if kexSem.wait(timeout: .now() + .milliseconds(3000)) != .success {
            throw NSError(domain: "NovaLink", code: -11, userInfo: [NSLocalizedDescriptionKey: "主机未响应 UltraLink v7.2 加密握手，请将电脑端升级至最新版"])
        }

        stateLock.lock()
        let resp = kexRespObj
        stateLock.unlock()
        guard let resp = resp else {
            throw NSError(domain: "NovaLink", code: -12, userInfo: [NSLocalizedDescriptionKey: "加密握手响应为空"])
        }
        if (resp["ok"] as? Bool) != true {
            let err = (resp["error"] as? String) ?? "身份校验失败，请确认连接密码"
            throw NSError(domain: "NovaLink", code: 401, userInfo: [NSLocalizedDescriptionKey: err])
        }
        guard (resp["proto"] as? Int) == 3 else {
            throw NSError(domain: "NovaLink", code: -14, userInfo: [NSLocalizedDescriptionKey: "主机协议版本过旧，请升级至 UltraLink v7.2"])
        }
        let hostNonceHex = ((resp["hostNonce"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let hostPubHex = ((resp["hostPub"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let hostProof = ((resp["hostProof"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !hostNonceHex.isEmpty, hostPubHex.count == 130, !hostProof.isEmpty else {
            throw NSError(domain: "NovaLink", code: -13, userInfo: [NSLocalizedDescriptionKey: "主机密钥协商响应不完整"])
        }
        guard let shared32 = SignalingCrypto.deriveP256SharedSecret(privateKey: clientEc.privateKey, peerPubHex: hostPubHex) else {
            throw NSError(domain: "NovaLink", code: -15, userInfo: [NSLocalizedDescriptionKey: "ECDH P-256 共享密钥计算失败"])
        }
        let matchedSecret = effectiveSecret.isEmpty ? "lan-open" : effectiveSecret
        let sessKey = SignalingCrypto.derivePfsSessionKey(
            shared32: shared32,
            matchedSecret: matchedSecret,
            connId: connId,
            clientNonceHex: clientNonceHex,
            hostNonceHex: hostNonceHex,
            clientPubHex: clientPubHex,
            hostPubHex: hostPubHex
        )
        let expectedHostProof = SignalingCrypto.computeHost3ProofHex(
            sessionKey32: sessKey,
            clientNonceHex: clientNonceHex,
            hostNonceHex: hostNonceHex,
            clientPubHex: clientPubHex,
            hostPubHex: hostPubHex
        )
        guard SignalingCrypto.constantTimeEqualsAscii(hostProof, expectedHostProof) else {
            throw NSError(domain: "NovaLink", code: 403, userInfo: [NSLocalizedDescriptionKey: "主机加密身份校验失败（可能存在中间人或密码不匹配）"])
        }
        let newCipher = SecureEnvelopeCipher(key32: sessKey, connId: connId, isHost: false)
        let issued = (resp["authToken"] as? String) ?? ""
        stateLock.lock()
        self.cipher = newCipher
        self.encryptOutbound = true
        if !issued.isEmpty {
            self.authToken = issued
            self.kexIssuedAuthToken = issued
        }
        stateLock.unlock()
    }

    private func handleReliableMessage(msgType: UInt8, payload: Data) {
        if msgType == UltraLinkProtocol.msgKeyExchangeResp {
            if let obj = try? JSONSerialization.jsonObject(with: payload) as? [String: Any] {
                stateLock.lock()
                kexRespObj = obj
                stateLock.unlock()
                kexSem.signal()
            }
        } else if msgType == UltraLinkProtocol.msgWelcome {
            if let obj = try? JSONSerialization.jsonObject(with: payload) as? [String: Any] {
                stateLock.lock()
                welcomeObj = obj
                stateLock.unlock()
                welcomeSem.signal()
            }
        } else if msgType == UltraLinkProtocol.msgReconfigAck {
            if let obj = try? JSONSerialization.jsonObject(with: payload) as? [String: Any] {
                stateLock.lock()
                let prevW = liveStats.width
                let prevH = liveStats.height
                let prevCodec = activeCodecName
                let prevHdr = activeHdr10
                let prev444 = activeChroma444
                let dec = videoDecoder
                stateLock.unlock()

                let rw = (obj["width"] as? Int) ?? prevW
                let rh = (obj["height"] as? Int) ?? prevH
                let rfps = (obj["fps"] as? Int) ?? 120
                let rcodec = (obj["codec"] as? String) ?? prevCodec
                let rhdr = (obj["hdr"] as? Bool) ?? prevHdr
                let r444 = (obj["chroma444"] as? Bool) ?? prev444
                let cLabel = rcodec.lowercased().contains("av1") ? "AV1"
                    : ((rcodec.lowercased().contains("hevc") || rcodec.lowercased().contains("265")) ? "HEVC" : "H.264")
                let newCodecTag = cLabel + (rhdr ? "·HDR" : "") + (r444 ? "·444" : "")
                let resChanged = (rw != prevW || rh != prevH)
                let modeChanged = (rcodec.lowercased() != prevCodec.lowercased()) || (rhdr != prevHdr) || (r444 != prev444)

                stateLock.lock()
                liveStats.width = rw
                liveStats.height = rh
                liveStats.codec = newCodecTag
                activeCodecName = rcodec
                activeHdr10 = rhdr
                activeChroma444 = r444
                if modeChanged {
                    reconfigPendingFlush = true
                }
                stateLock.unlock()

                if modeChanged {
                    dec?.prepareForReconfig(width: rw, height: rh, codec: rcodec, hdr10: rhdr, chroma444: r444)
                    requestFastIdrImmediate()
                } else if resChanged {
                    // Pure quality/resolution switch: keep pending queue & displayLayer intact for zero-stutter transition!
                    dec?.updateStreamDimensions(width: rw, height: rh)
                    if r444 {
                        dec?.invalidateAuxOnly()
                    }
                }

                DispatchQueue.main.async { [weak self] in
                    self?.onReconfigApplied?(rw, rh, rfps, rcodec, rhdr, r444)
                }
            }
        } else if msgType == UltraLinkProtocol.msgRpcResp && payload.count >= 7 {
            let reqId = Int32(bitPattern: UltraLinkProtocol.readUInt32BE(payload, at: 0))
            let status = Int(UltraLinkProtocol.readUInt16BE(payload, at: 4))
            let body = Data(payload[(payload.startIndex + 7)...])
            stateLock.lock()
            rpcResults[reqId] = (status, body)
            let sem = rpcSemaphores[reqId]
            stateLock.unlock()
            sem?.signal()
        }
    }

    @discardableResult
    public func callRpc(path: String, body: [String: Any]?, timeoutMs: Int = 3000) -> (status: Int, body: Data)? {
        stateLock.lock()
        guard let rel = relChannel, !closed else {
            stateLock.unlock()
            return nil
        }
        let id = nextRpcId
        nextRpcId &+= 1
        let sem = DispatchSemaphore(value: 0)
        rpcSemaphores[id] = sem
        let token = authToken
        stateLock.unlock()

        defer {
            stateLock.lock()
            rpcSemaphores.removeValue(forKey: id)
            rpcResults.removeValue(forKey: id)
            stateLock.unlock()
        }

        var bodyStr = ""
        if let b = body, let bData = try? JSONSerialization.data(withJSONObject: b) {
            bodyStr = String(data: bData, encoding: .utf8) ?? ""
        }
        let reqObj: [String: Any] = ["path": path, "auth": token, "body": bodyStr]
        guard let reqData = try? JSONSerialization.data(withJSONObject: reqObj) else { return nil }

        var wire = Data(capacity: 4 + reqData.count)
        UltraLinkProtocol.appendUInt32BE(&wire, UInt32(bitPattern: id))
        wire.append(reqData)
        rel.sendMessage(type: UltraLinkProtocol.msgRpcReq, payload: wire)

        if sem.wait(timeout: .now() + .milliseconds(timeoutMs)) == .success {
            stateLock.lock()
            let res = rpcResults[id]
            stateLock.unlock()
            return res
        }
        return nil
    }

    /// Async RPC over UltraLink M7RC first (works across 5G/WAN/NAT!), with LAN HTTP fallback when on LAN.
    public func callRpcAsync(path: String, body: [String: Any]?, timeoutMs: Int = 3500) async -> (status: Int, body: Data)? {
        let epSnapshot: HostEndpoint?
        let isWan: Bool
        let token: String
        stateLock.lock()
        epSnapshot = endpoint
        isWan = session?.isWan ?? false
        token = authToken
        stateLock.unlock()

        let rpcResult: (status: Int, body: Data)? = await withCheckedContinuation { cont in
            DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                cont.resume(returning: self?.callRpc(path: path, body: body, timeoutMs: timeoutMs))
            }
        }
        if let r = rpcResult { return r }
        if !isWan, let ep = epSnapshot {
            let routeOnly = (path.split(separator: "?", maxSplits: 1).first.map(String.init) ?? path)
                .trimmingCharacters(in: .whitespacesAndNewlines)
                .lowercased()
            let isGetRoute = (
                routeOnly == "/api/v1/displays"
                || routeOnly == "/api/v1/screen-wall/frame"
                || routeOnly == "/api/v1/quicklaunch/list"
                || routeOnly == "/api/v1/info"
                || routeOnly == "/api/v1/status"
                || (routeOnly == "/api/v1/clipboard" && (body?.isEmpty ?? true))
            )
            let timeoutSec = Double(timeoutMs) / 1000.0
            if isGetRoute {
                if let httpRes = await HostApiClient.getJson(to: ep, path: path, auth: token, timeoutSec: timeoutSec) {
                    return (httpRes.status, httpRes.data)
                }
            } else {
                var enriched = body ?? [:]
                if enriched["auth"] == nil { enriched["auth"] = token }
                if let httpRes = await HostApiClient.postJson(to: ep, path: path, body: enriched, auth: token, timeoutSec: timeoutSec) {
                    return (httpRes.status, httpRes.data)
                }
            }
        }
        return nil
    }

    // MARK: - UDP Receive, XOR-FEC, Selective NACK & Video Assembly

    private func udpReceiveLoop() {
        var pending: [UInt64: FrameAssembly] = [:]
        var awaitingKey = false
        var awaitingAuxKey = true

        func makeKey(_ fid: UInt32, isAux: Bool) -> UInt64 {
            (isAux ? (UInt64(1) << 32) : 0) | UInt64(fid)
        }

        func tryFecRecover(_ fa: FrameAssembly) {
            // UltraLink v8.0 Multi-Parity GF(2^8) Reed-Solomon FEC
            for (gStart, entry) in fa.rsFecMap {
                guard gStart + entry.groupCount <= fa.pktTotal else { continue }
                var missCount = 0
                for k in 0..<entry.groupCount where fa.chunks[gStart + k] == nil { missCount += 1 }
                if missCount > 0 && missCount <= entry.shards.count {
                    let slice = (0..<entry.groupCount).map { fa.chunks[gStart + $0] }
                    if let recovered = ReedSolomonFecCodec.recoverMissing(groupPackets: slice, parities: entry.shards) {
                        for (relIdx, data) in recovered {
                            if fa.chunks[gStart + relIdx] == nil {
                                fa.chunks[gStart + relIdx] = data
                                fa.gotCount += 1
                                stateLock.lock()
                                fecRecoveredCount += 1
                                stateLock.unlock()
                            }
                        }
                    }
                }
            }
            // Legacy XOR-FEC
            for (gStart, entry) in fa.fecMap {
                guard gStart + entry.groupCount <= fa.pktTotal else { continue }
                var missing = -1
                var missCount = 0
                for k in 0..<entry.groupCount {
                    if fa.chunks[gStart + k] == nil {
                        missing = gStart + k
                        missCount += 1
                    }
                }
                if missCount == 1 && missing >= 0 {
                    let slice = (0..<entry.groupCount).map { fa.chunks[gStart + $0] }
                    if let recovered = XorFecCodec.recoverMissing(groupPackets: slice, parity: entry.parity) {
                        fa.chunks[missing] = recovered
                        fa.gotCount += 1
                        stateLock.lock()
                        fecRecoveredCount += 1
                        stateLock.unlock()
                    }
                }
            }
        }

        func deliver(_ fa: FrameAssembly) {
            stateLock.lock()
            if fa.isAux {
                if fa.isKey || Int64(fa.frameId) > lastFedAuxFrameId { lastFedAuxFrameId = Int64(fa.frameId) }
            } else {
                if fa.isKey || Int64(fa.frameId) > lastFedFrameId { lastFedFrameId = Int64(fa.frameId) }
                decodedFramesThisSec += 1
            }
            let dec = videoDecoder
            stateLock.unlock()

            var total = 0
            for c in fa.chunks { total += c?.count ?? 0 }
            guard total > 0 else { return }
            var frameData = Data(capacity: total)
            for c in fa.chunks {
                if let part = c { frameData.append(part) }
            }
            dec?.decodeFrame(frameData, ptsUs: fa.ptsUs, flags: fa.flags)
        }

        func drainPending(nowMs: Int64) {
            guard !pending.isEmpty else { return }

            // 0. Drain complete Aux 4:4:4 frames strictly in consecutive order (keyframe fast-jump + ordered P-frames!)
            var bestAuxKey: UInt64? = nil
            for (k, fa) in pending where fa.isAux && fa.isKey && fa.gotCount == fa.pktTotal {
                if bestAuxKey == nil || k > bestAuxKey! { bestAuxKey = k }
            }
            if let akKey = bestAuxKey, let akFa = pending[akKey] {
                for k in Array(pending.keys) where (k >> 32) != 0 && k <= akKey {
                    pending.removeValue(forKey: k)
                }
                awaitingAuxKey = false
                deliver(akFa)
            }

            if !awaitingAuxKey {
                while true {
                    let auxKeys = pending.keys.filter { ($0 >> 32) != 0 }
                    guard let minKey = auxKeys.min(), let afa = pending[minKey] else { break }
                    stateLock.lock()
                    let lastAuxFid = lastFedAuxFrameId
                    stateLock.unlock()
                    if lastAuxFid >= 0 && Int64(afa.frameId) != lastAuxFid + 1 { break }
                    if afa.gotCount != afa.pktTotal { break }
                    pending.removeValue(forKey: minKey)
                    deliver(afa)
                }
            }

            let auxKeysLeft = pending.keys.filter { ($0 >> 32) != 0 }
            if let oldestAuxKey = auxKeysLeft.min(), let oldestAux = pending[oldestAuxKey] {
                let auxMaxWait: Int64 = oldestAux.isKey ? 240 : 120
                if (nowMs - oldestAux.firstSeenMs) > auxMaxWait || auxKeysLeft.count > 12 {
                    for ak in auxKeysLeft { pending.removeValue(forKey: ak) }
                    awaitingAuxKey = true
                }
            }

            // 1. Keyframe fast-forward on Main stream
            var bestKey: UInt64? = nil
            for (k, fa) in pending where !fa.isAux && fa.isKey && fa.gotCount == fa.pktTotal {
                if bestKey == nil || k > bestKey! { bestKey = k }
            }
            if let kKey = bestKey, let kFa = pending[kKey] {
                for k in Array(pending.keys) where (k >> 32) == 0 && k <= kKey {
                    pending.removeValue(forKey: k)
                }
                awaitingKey = false
                deliver(kFa)
            }

            if !awaitingKey {
                while true {
                    let mainKeys = pending.keys.filter { ($0 >> 32) == 0 }
                    guard let minKey = mainKeys.min(), let fa = pending[minKey] else { break }
                    stateLock.lock()
                    let lastFid = lastFedFrameId
                    stateLock.unlock()
                    if lastFid >= 0 && Int64(fa.frameId) != lastFid + 1 { break }
                    if fa.gotCount != fa.pktTotal { break }
                    pending.removeValue(forKey: minKey)
                    deliver(fa)
                }
            }

            let mainKeys = pending.keys.filter { ($0 >> 32) == 0 }
            if let oldestKey = mainKeys.min(), let oldest = pending[oldestKey] {
                stateLock.lock()
                let rtt = lastRttMs
                stateLock.unlock()
                let maxWait = oldest.isKey ? Int64(min(340, max(180, rtt * 3 + 120))) : Int64(min(160, max(70, rtt * 2 + 50)))
                if (nowMs - oldest.firstSeenMs) > maxWait || mainKeys.count > 28 {
                    for mk in mainKeys { pending.removeValue(forKey: mk) }
                    awaitingKey = true
                    requestFastIdrThrottled()
                }
            }
        }

        while !isClosed() {
            stateLock.lock()
            let sess = session
            let needFlush = reconfigPendingFlush
            if needFlush {
                reconfigPendingFlush = false
                lastFedFrameId = -1
                lastFedAuxFrameId = -1
            }
            stateLock.unlock()
            if needFlush {
                pending.removeAll()
                awaitingKey = true
                awaitingAuxKey = true
            }
            guard let sess = sess, !sess.socket.isClosed else { break }

            guard let rx = sess.socket.receive(maxBytes: 4096, timeoutMs: 16) else {
                let nowMs = UltraLinkProtocol.uptimeMs()
                if !pending.isEmpty { drainPending(nowMs: nowMs) }
                if awaitingKey { requestFastIdrThrottled() }
                stateLock.lock()
                let isConn = connected
                let idleMs = nowMs - lastRxMs
                stateLock.unlock()
                if isConn && idleMs > 10000 {
                    stop()
                    DispatchQueue.main.async { [weak self] in
                        self?.onDisconnected?("网络中断或切换，心跳超时", true)
                    }
                    break
                }
                continue
            }

            var pkt = rx.data
            if pkt.count >= 24 && UltraLinkProtocol.readUInt32BE(pkt, at: 0) == UltraLinkProtocol.magicRelay {
                pkt = Data(pkt[(pkt.startIndex + 20)...])
            }
            guard pkt.count >= 8 else { continue }

            let outerMagic = UltraLinkProtocol.readUInt32BE(pkt, at: 0)
            stateLock.lock()
            let encActive = encryptOutbound
            let curCipher = cipher
            stateLock.unlock()
            if outerMagic == UltraLinkProtocol.magicSecure {
                guard let c = curCipher, let plain = c.decrypt(pkt), plain.count >= 8 else { continue }
                pkt = plain
            } else if encActive {
                continue
            }

            let nowMs = UltraLinkProtocol.uptimeMs()
            let magic = UltraLinkProtocol.readUInt32BE(pkt, at: 0)
            let cid = UltraLinkProtocol.readUInt32BE(pkt, at: 4)
            guard cid == connId else { continue }

            stateLock.lock()
            lastRxMs = nowMs
            let rel = relChannel
            let audOn = audioEnabled
            let audPlayer = audioPlayer
            let rttCur = lastRttMs
            let lastFid = lastFedFrameId
            stateLock.unlock()

            switch magic {
            case UltraLinkProtocol.magicRelCtrl:
                rel?.handleIncomingCtrl(pkt)

            case UltraLinkProtocol.magicRelAck:
                rel?.handleIncomingAck(pkt)

            case UltraLinkProtocol.magicKaAck:
                if pkt.count >= 16 {
                    let sent = UltraLinkProtocol.readInt64BE(pkt, at: 8)
                    if sent > 0 {
                        let rtt = max(1, min(999, Int(nowMs - sent)))
                        stateLock.lock()
                        lastRttMs = rtt
                        liveStats.rttMs = rtt
                        stateLock.unlock()
                        rel?.updateRtt(rtt)
                    }
                    if pkt.count >= 17 {
                        let visible = pkt[pkt.startIndex + 16] != 0
                        DispatchQueue.main.async { [weak self] in
                            self?.onHostCursorVisibility?(visible)
                        }
                    }
                }

            case UltraLinkProtocol.magicAudio:
                if audOn, pkt.count > 21 {
                    let aSeq = UltraLinkProtocol.readUInt32BE(pkt, at: 8)
                    let payload = Data(pkt[(pkt.startIndex + 20)...])
                    audPlayer?.enqueueAudioPayload(payload, seq: aSeq)
                }

            case UltraLinkProtocol.magicVideo:
                guard pkt.count >= 29 else { break }
                stateLock.lock()
                rxVideoBytesThisSec += Int64(pkt.count)
                let lastAuxFid = lastFedAuxFrameId
                stateLock.unlock()

                let fid = UltraLinkProtocol.readUInt32BE(pkt, at: 8)
                let ptsUs = UltraLinkProtocol.readInt64BE(pkt, at: 12)
                let flags = pkt[pkt.startIndex + 20]
                let isAux = (flags & UltraLinkProtocol.videoFlagChromaAux) != 0
                let pktIdx = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 21))
                let pktTotal = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 23))
                let fecGroup = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 25))
                let pLen = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 27))
                guard pktTotal > 0, pktIdx < pktTotal, pktTotal <= UltraLinkProtocol.maxVideoPacketsPerFrame, 29 + pLen <= pkt.count else { break }

                let refLast = isAux ? lastAuxFid : lastFid
                if refLast >= 0 && Int64(fid) <= refLast {
                    if (refLast - Int64(fid)) < 120 { break }
                    for k in Array(pending.keys) where ((k >> 32) != 0) == isAux { pending.removeValue(forKey: k) }
                    stateLock.lock()
                    if isAux { lastFedAuxFrameId = -1 } else { lastFedFrameId = -1 }
                    stateLock.unlock()
                }

                let mapKey = makeKey(fid, isAux: isAux)
                let fa: FrameAssembly
                if let existing = pending[mapKey] {
                    fa = existing
                } else {
                    if !isAux {
                        if lastFid >= 0 && Int64(fid) > lastFid + 1 && Int64(fid) - lastFid <= 3 {
                            stateLock.lock()
                            let shouldGapNack = (nowMs - lastGapNackMs) >= Int64(max(8, rttCur / 2))
                            if shouldGapNack { lastGapNackMs = nowMs }
                            stateLock.unlock()
                            if shouldGapNack {
                                for mFid in UInt32(lastFid + 1)..<fid where pending[makeKey(mFid, isAux: false)] == nil {
                                    sendSinglePktNack(frameId: mFid, pktIdx: 0)
                                }
                            }
                        }
                        let nackInterval: Int64 = (rttCur <= 12) ? Int64(max(4, rttCur + 2)) : Int64(max(12, rttCur / 2))
                        for older in pending.values where !older.isAux && older.frameId < fid && older.gotCount < older.pktTotal {
                            let grace: Int64 = older.fecGroup > 0 ? 5 : 0
                            if (nowMs - older.firstSeenMs) >= grace && (nowMs - older.lastNackMs) >= nackInterval {
                                older.lastNackMs = nowMs
                                sendSelectiveNack(older)
                            }
                        }
                    }
                    fa = FrameAssembly(frameId: fid, ptsUs: ptsUs, flags: flags, pktTotal: pktTotal, fecGroup: fecGroup, nowMs: nowMs)
                    pending[mapKey] = fa
                }

                if fa.chunks[pktIdx] == nil {
                    let start = pkt.startIndex + 29
                    fa.chunks[pktIdx] = Data(pkt[start..<(start + pLen)])
                    fa.gotCount += 1
                    if pktIdx > fa.maxPktIdx { fa.maxPktIdx = pktIdx }
                    if !fa.fecMap.isEmpty || !fa.rsFecMap.isEmpty { tryFecRecover(fa) }

                    let grace: Int64 = fa.fecGroup > 0 ? 4 : 0
                    if !isAux && fa.gotCount < fa.pktTotal && (nowMs - fa.firstSeenMs) >= grace {
                        let nackInterval: Int64 = (rttCur <= 12) ? Int64(max(5, rttCur + 2)) : Int64(max(12, rttCur / 2))
                        let missGap = fa.maxPktIdx + 1 - fa.gotCount
                        let gap = fa.fecGroup == 0 ? (missGap >= 1) : (missGap >= 2)
                        let atEnd = pktIdx == fa.pktTotal - 1
                        if (atEnd || gap) && (nowMs - fa.lastNackMs) >= nackInterval {
                            fa.lastNackMs = nowMs
                            sendSelectiveNack(fa)
                        }
                    }
                }
                drainPending(nowMs: nowMs)

            case UltraLinkProtocol.magicRsFec:
                guard pkt.count >= 22 else { break }
                let fid = UltraLinkProtocol.readUInt32BE(pkt, at: 8)
                let gStart = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 12))
                let gCount = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 14))
                let pIdx = Int(pkt[pkt.startIndex + 16])
                let isAux = (pkt[pkt.startIndex + 18] & UltraLinkProtocol.videoFlagChromaAux) != 0
                let pLen = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 20))
                if let fa = pending[makeKey(fid, isAux: isAux)], 22 + pLen <= pkt.count {
                    let start = pkt.startIndex + 22
                    var entry = fa.rsFecMap[gStart] ?? (gCount, [:])
                    entry.shards[pIdx] = Data(pkt[start..<(start + pLen)])
                    fa.rsFecMap[gStart] = entry
                    tryFecRecover(fa)
                    drainPending(nowMs: nowMs)
                }

            case UltraLinkProtocol.magicFec:
                guard pkt.count >= 22 else { break }
                let fid = UltraLinkProtocol.readUInt32BE(pkt, at: 8)
                let gStart = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 12))
                let gCount = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 14))
                let pLen = Int(UltraLinkProtocol.readUInt16BE(pkt, at: 20))
                if let fa = pending[makeKey(fid, isAux: false)], 22 + pLen <= pkt.count {
                    let start = pkt.startIndex + 22
                    fa.fecMap[gStart] = (gCount, Data(pkt[start..<(start + pLen)]))
                    tryFecRecover(fa)
                    drainPending(nowMs: nowMs)
                }

            default:
                break
            }
        }
    }

    private func sendSinglePktNack(frameId: UInt32, pktIdx: UInt16) {
        var pkt = Data(capacity: 16)
        UltraLinkProtocol.appendUInt32BE(&pkt, UltraLinkProtocol.magicNack)
        UltraLinkProtocol.appendUInt32BE(&pkt, connId)
        UltraLinkProtocol.appendUInt32BE(&pkt, frameId)
        UltraLinkProtocol.appendUInt16BE(&pkt, 1)
        UltraLinkProtocol.appendUInt16BE(&pkt, pktIdx)
        sendProtected(pkt)
    }

    private func sendSelectiveNack(_ fa: FrameAssembly) {
        var missing: [UInt16] = []
        for i in 0..<fa.pktTotal where fa.chunks[i] == nil {
            missing.append(UInt16(i))
            if missing.count >= 24 { break }
        }
        guard !missing.isEmpty else { return }
        var pkt = Data(capacity: 14 + missing.count * 2)
        UltraLinkProtocol.appendUInt32BE(&pkt, UltraLinkProtocol.magicNack)
        UltraLinkProtocol.appendUInt32BE(&pkt, connId)
        UltraLinkProtocol.appendUInt32BE(&pkt, fa.frameId)
        UltraLinkProtocol.appendUInt16BE(&pkt, UInt16(missing.count))
        for idx in missing { UltraLinkProtocol.appendUInt16BE(&pkt, idx) }
        sendProtected(pkt)
    }

    public func requestFastIdrImmediate() {
        let now = UltraLinkProtocol.uptimeMs()
        stateLock.lock()
        guard !closed else {
            stateLock.unlock()
            return
        }
        lastIdrReqMs = now
        let rel = relChannel
        stateLock.unlock()

        var pkt = Data(capacity: 8)
        UltraLinkProtocol.appendUInt32BE(&pkt, UltraLinkProtocol.magicIdr)
        UltraLinkProtocol.appendUInt32BE(&pkt, connId)
        sendProtected(pkt)
        rel?.sendMessage(type: UltraLinkProtocol.msgReqIdr, payload: Data())
    }

    public func requestFastIdrThrottled() {
        let now = UltraLinkProtocol.uptimeMs()
        stateLock.lock()
        guard !closed, (now - lastIdrReqMs) >= 350 else {
            stateLock.unlock()
            return
        }
        lastIdrReqMs = now
        stateLock.unlock()

        var pkt = Data(capacity: 8)
        UltraLinkProtocol.appendUInt32BE(&pkt, UltraLinkProtocol.magicIdr)
        UltraLinkProtocol.appendUInt32BE(&pkt, connId)
        sendProtected(pkt)
    }

    private func pumpAndKeepaliveLoop() {
        var lastKa: Int64 = 0
        var lastSec = UltraLinkProtocol.uptimeMs()
        while !isClosed() {
            usleep(10_000)
            stateLock.lock()
            let rel = relChannel
            let hasSession = (session != nil)
            let rtt = lastRttMs
            let probe = need3dCursorProbe
            stateLock.unlock()

            rel?.pumpRetransmits()
            let now = UltraLinkProtocol.uptimeMs()
            if now - lastKa >= 250, hasSession {
                lastKa = now
                sendProtected(UltraLinkProtocol.buildKeepalivePacket(
                    connId: connId,
                    timestampMs: now,
                    measuredRttMs: rtt,
                    need3dCursorProbe: probe
                ))
            }
            if now - lastSec >= 1000 {
                let dt = max(1, now - lastSec)
                lastSec = now
                stateLock.lock()
                let fps = decodedFramesThisSec
                decodedFramesThisSec = 0
                let bytes = rxVideoBytesThisSec
                rxVideoBytesThisSec = 0
                liveStats.fps = fps
                liveStats.bitrateKbps = Int((bytes * 8) / dt)
                liveStats.fecRecovered = fecRecoveredCount
                let snap = liveStats
                stateLock.unlock()

                DispatchQueue.main.async { [weak self] in
                    self?.onStatsUpdated?(snap)
                }
            }
        }
    }

    // MARK: - Complete Split Input API (Exact Parity with Android StreamInputRouter)

    private func sendUnreliableInput(_ payload: Data) {
        inputQueue.async { [weak self] in
            guard let self = self else { return }
            self.stateLock.lock()
            guard !self.closed else {
                self.stateLock.unlock()
                return
            }
            let seq = self.inputSeq
            self.inputSeq &+= 1
            self.stateLock.unlock()

            var pkt = Data(capacity: 12 + payload.count)
            UltraLinkProtocol.appendUInt32BE(&pkt, UltraLinkProtocol.magicInput)
            UltraLinkProtocol.appendUInt32BE(&pkt, self.connId)
            UltraLinkProtocol.appendUInt32BE(&pkt, seq)
            pkt.append(payload)
            self.sendProtected(pkt)
        }
    }

    private func sendReliableInput(_ payload: Data) {
        inputQueue.async { [weak self] in
            guard let self = self else { return }
            self.stateLock.lock()
            let rel = self.relChannel
            let isCl = self.closed
            self.stateLock.unlock()
            guard !isCl else { return }
            rel?.sendMessage(type: UltraLinkProtocol.msgInputRel, payload: payload)
        }
    }

    public func sendMousePosition(x: Int16, y: Int16, refW: Int16, refH: Int16, reliable: Bool = false) {
        var p = Data(capacity: 9)
        p.append(UltraLinkProtocol.inAbsMouse)
        UltraLinkProtocol.appendInt16BE(&p, x)
        UltraLinkProtocol.appendInt16BE(&p, y)
        UltraLinkProtocol.appendInt16BE(&p, refW)
        UltraLinkProtocol.appendInt16BE(&p, refH)
        if reliable {
            sendReliableInput(p)
        } else {
            sendUnreliableInput(p)
        }
    }

    public func sendMouseMove(dx: Int16, dy: Int16) {
        var p = Data(capacity: 5)
        p.append(UltraLinkProtocol.inRelMouse)
        UltraLinkProtocol.appendInt16BE(&p, dx)
        UltraLinkProtocol.appendInt16BE(&p, dy)
        sendUnreliableInput(p)
    }

    public func sendTrackpadMove(dx: Int16, dy: Int16) {
        var p = Data(capacity: 5)
        p.append(UltraLinkProtocol.inTrackpadMove)
        UltraLinkProtocol.appendInt16BE(&p, dx)
        UltraLinkProtocol.appendInt16BE(&p, dy)
        sendUnreliableInput(p)
    }

    public func sendMouseButton(down: Bool, button: UInt8) {
        sendReliableInput(Data([UltraLinkProtocol.inMouseBtn, button, down ? 1 : 0]))
    }

    public func sendMouseScroll(dy: Int16, dx: Int16 = 0) {
        var p = Data(capacity: 5)
        p.append(UltraLinkProtocol.inMouseScroll)
        UltraLinkProtocol.appendInt16BE(&p, dy)
        UltraLinkProtocol.appendInt16BE(&p, dx)
        sendUnreliableInput(p)
    }

    public func sendKeyboard(vkCode: UInt16, down: Bool) {
        var p = Data(capacity: 4)
        p.append(UltraLinkProtocol.inKey)
        UltraLinkProtocol.appendUInt16BE(&p, vkCode)
        p.append(down ? 1 : 0)
        sendReliableInput(p)
    }

    /// Sends Windows shortcut with Android modifier bitmask: 0x01=Shift, 0x02=Ctrl, 0x04=Alt, 0x08=Win.
    public func sendShortcut(vk: UInt16, modifiers: UInt8) {
        var mods: [UInt16] = []
        if (modifiers & 0x01) != 0 { mods.append(0x10) }
        if (modifiers & 0x02) != 0 { mods.append(0x11) }
        if (modifiers & 0x04) != 0 { mods.append(0x12) }
        if (modifiers & 0x08) != 0 { mods.append(0x5B) }

        var modsToPress: [UInt16] = []
        stateLock.lock()
        for m in mods {
            let prev = activeShortcutModCounts[m, default: 0]
            activeShortcutModCounts[m] = prev + 1
            if prev == 0 {
                modsToPress.append(m)
            }
        }
        stateLock.unlock()

        for m in modsToPress { sendKeyboard(vkCode: m, down: true) }
        sendKeyboard(vkCode: vk, down: true)
        DispatchQueue.global(qos: .userInteractive).asyncAfter(deadline: .now() + 0.05) { [weak self] in
            guard let self = self else { return }
            self.sendKeyboard(vkCode: vk, down: false)
            var modsToRelease: [UInt16] = []
            self.stateLock.lock()
            for m in mods.reversed() {
                let cur = self.activeShortcutModCounts[m, default: 0]
                if cur <= 1 {
                    self.activeShortcutModCounts.removeValue(forKey: m)
                    if cur == 1 {
                        modsToRelease.append(m)
                    }
                } else {
                    self.activeShortcutModCounts[m] = cur - 1
                }
            }
            self.stateLock.unlock()
            for m in modsToRelease { self.sendKeyboard(vkCode: m, down: false) }
        }
    }

    /// Native Windows Multi-Touch injection (`IN_TOUCH = 8`, 12 bytes).
    /// eventType: 1=DOWN, 2=UP, 3=MOVE, 4=CANCEL, 7=CANCEL_ALL.
    public func sendNativeTouch(eventType: UInt8, pointerId: Int32, nx: Float, ny: Float, pressure: Float = 0.7) {
        let clampedX = max(0, min(1, nx))
        let clampedY = max(0, min(1, ny))
        let ux = UInt16(clamping: Int(round(clampedX * 65535.0)))
        let uy = UInt16(clamping: Int(round(clampedY * 65535.0)))
        let up = UInt16(clamping: max(1, min(1024, Int(round((pressure > 0.05 ? pressure : 0.7) * 1024.0)))))

        var p = Data(capacity: 12)
        p.append(UltraLinkProtocol.inTouch)
        p.append(eventType)
        UltraLinkProtocol.appendUInt32BE(&p, UInt32(bitPattern: pointerId))
        UltraLinkProtocol.appendUInt16BE(&p, ux)
        UltraLinkProtocol.appendUInt16BE(&p, uy)
        UltraLinkProtocol.appendUInt16BE(&p, up)

        if eventType == 0x03 || eventType == 0x00 {
            sendUnreliableInput(p)
        } else {
            sendReliableInput(p)
        }
    }

    /// Windows 10/11 Precision Touchpad Gesture (`IN_TRACKPAD_GESTURE = 9`, 5 bytes).
    public func sendTrackpadGesture(action: UInt8, param1: Int16 = 0, param2: UInt8 = 0) {
        var p = Data(capacity: 5)
        p.append(UltraLinkProtocol.inTrackpadGesture)
        p.append(action)
        UltraLinkProtocol.appendInt16BE(&p, param1)
        p.append(param2)

        if action == 2 { // PINCH_DELTA
            sendUnreliableInput(p)
        } else {
            sendReliableInput(p)
        }
    }

    public func sendUnicodeText(_ text: String) {
        guard !text.isEmpty else { return }
        var p = Data([UltraLinkProtocol.inUnicode])
        p.append(Data(text.utf8))
        sendReliableInput(p)
    }

    public func stop() {
        stateLock.lock()
        if closed || stopping {
            stateLock.unlock()
            return
        }
        stopping = true
        connected = false
        activeShortcutModCounts.removeAll()
        let rel = relChannel
        let sess = session
        let dec = videoDecoder
        let aud = audioPlayer
        let sems = Array(rpcSemaphores.values)
        rpcSemaphores.removeAll()
        stateLock.unlock()

        // Transmit msgClose BEFORE marking closed = true so sendProtected does not drop it.
        rel?.sendMessage(type: UltraLinkProtocol.msgClose, payload: Data())

        stateLock.lock()
        closed = true
        stateLock.unlock()

        kexSem.signal()
        welcomeSem.signal()
        for s in sems { s.signal() }
        dec?.flush()
        aud?.stop(deactivateSession: true)
        DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + 0.04) {
            sess?.close()
        }
    }
}
