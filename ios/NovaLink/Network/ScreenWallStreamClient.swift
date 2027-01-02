import Foundation
import UIKit
import Darwin

public struct ScreenWallFeedState {
    public var image: UIImage?
    public var isLive: Bool = false
    public var fps: Int = 0
    public var kbps: Int = 0
    public var width: Int = 0
    public var height: Int = 0
    public var resTag: String = "540P"
    public var routeHint: String = ""
    public var statusText: String = "连接中..."
    public var authRequired: Bool = false
    public var forbidden: Bool = false

    public var throughputText: String {
        if kbps >= 1024 {
            return String(format: "%.1f MB/s", Double(kbps) / 1024.0)
        }
        return "\(max(0, kbps)) KB/s"
    }
}

/// Triple-Transport Live Screen Wall Engine for iOS (completely bypasses URLSession/CFNetwork multipart quirks):
/// - Tier 1: Direct POSIX BSD TCP HTTP/1.1 MJPEG stream (`/api/v1/screen-wall/stream`, supports chunked & raw, Content-Length & JPEG SOI/EOI).
/// - Tier 2: Direct POSIX BSD TCP HTTP/1.1 single-frame polling (`/api/v1/screen-wall/frame`) if streaming yields 0 frames or drops.
/// - Tier 3: Zero-video-wakeup UltraLink v7 P2P UDP (`M7RC` `/api/v1/screen-wall/frame`) when TCP 47991 is blocked (5G / WAN / NAT / firewall).
@MainActor
public final class ScreenWallStreamClient: ObservableObject {
    @Published public private(set) var feeds: [String: ScreenWallFeedState] = [:]

    private var workers: [String: FeedWorker] = [:]

    public init() {}

    public func syncFeeds(endpoints: [HostEndpoint], quality: WallQualityMode, fps: Int) {
        let wantedKeys = Set(endpoints.map(\.stableKey))
        for key in Array(workers.keys) where !wantedKeys.contains(key) {
            workers[key]?.stop()
            workers.removeValue(forKey: key)
        }

        for ep in endpoints {
            let key = ep.stableKey
            let resolvedAuth = Self.resolvedAuth(for: ep)
            let targets = Self.buildTargets(for: ep)
            let cleanId = ep.deviceId.filter(\.isNumber)

            if targets.isEmpty && cleanId.count != 9 {
                workers[key]?.stop()
                workers.removeValue(forKey: key)
                var cur = feeds[key] ?? ScreenWallFeedState(resTag: quality.resTag)
                cur.isLive = false
                cur.statusText = "缺少可用地址"
                cur.authRequired = false
                feeds[key] = cur
                continue
            }

            let targetSig = targets.map { "\($0.host):\($0.port)" }.joined(separator: ",")
            let authChanged = (workers[key]?.auth != resolvedAuth)
            let paramsChanged = (workers[key]?.quality != quality || workers[key]?.targetFps != fps)

            // Keep an already-running worker alive if its active host is still valid and auth/quality/fps haven't changed
            if let existing = workers[key], !existing.isStopped {
                if !authChanged && !paramsChanged {
                    let activeHost = existing.activeTcpTargetKey
                    let hostStillValid = activeHost.isEmpty || targets.contains { "\($0.host):\($0.port)" == activeHost }
                    if existing.targetSig == targetSig || (existing.isCurrentlyLive && hostStillValid) {
                        continue
                    }
                } else if !authChanged && existing.isUsingP2pUdp {
                    // On P2P UDP, just swap quality/fps in place without re-punching NAT!
                    existing.updateParams(quality: quality, fps: fps)
                    continue
                }
            }

            workers[key]?.stop()
            workers.removeValue(forKey: key)

            let prevImage = feeds[key]?.image
            var initial = feeds[key] ?? ScreenWallFeedState(image: prevImage, resTag: quality.resTag)
            initial.authRequired = false
            initial.forbidden = false
            if prevImage == nil {
                initial.isLive = false
                initial.statusText = targets.first.map { "连接 \($0.shortLabel)..." } ?? "P2P穿透中..."
            }
            feeds[key] = initial

            let workerId = UUID()
            let worker = FeedWorker(
                id: workerId,
                endpoint: ep,
                targets: targets,
                targetSig: targetSig,
                auth: resolvedAuth,
                quality: quality,
                fps: fps,
                hadCachedFrame: prevImage != nil
            ) { [weak self] update in
                guard let self = self else { return }
                guard let current = self.workers[key], current.id == workerId else { return }
                var cur = self.feeds[key] ?? ScreenWallFeedState(resTag: quality.resTag)
                if let img = update.image { cur.image = img }
                cur.isLive = update.isLive
                cur.fps = update.fps
                cur.kbps = update.kbps
                if update.width > 0 { cur.width = update.width }
                if update.height > 0 { cur.height = update.height }
                cur.resTag = update.resTag
                cur.routeHint = update.routeHint
                cur.statusText = update.statusText
                cur.authRequired = update.authRequired
                cur.forbidden = update.forbidden
                self.feeds[key] = cur
            }
            workers[key] = worker
            worker.start()
        }
    }

    /// Forces full reconnection for all online hosts (including hosts halted by 401/403).
    public func forceRetryAll(endpoints: [HostEndpoint], quality: WallQualityMode, fps: Int) {
        for (_, w) in workers { w.stop() }
        workers.removeAll()
        syncFeeds(endpoints: endpoints, quality: quality, fps: fps)
    }

    public func stopAll() {
        for (_, w) in workers { w.stop() }
        workers.removeAll()
        for key in Array(feeds.keys) {
            feeds[key]?.isLive = false
            feeds[key]?.fps = 0
            feeds[key]?.kbps = 0
            feeds[key]?.routeHint = ""
            feeds[key]?.statusText = "已暂停"
        }
    }

    private static func resolvedAuth(for ep: HostEndpoint) -> String {
        let trimmed = ep.auth.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { return trimmed }
        let cleanId = ep.deviceId.filter(\.isNumber)
        if !cleanId.isEmpty,
           let cached = UserDefaults.standard.string(forKey: "auth_\(cleanId)")?.trimmingCharacters(in: .whitespacesAndNewlines),
           !cached.isEmpty {
            return cached
        }
        return ""
    }

    fileprivate struct TcpTarget: Equatable {
        let host: String
        let port: UInt16
        let isIPv6: Bool

        var httpHostHeader: String { isIPv6 ? "[\(host)]:\(port)" : "\(host):\(port)" }
        var shortLabel: String { isIPv6 ? "IPv6" : host }
    }

    private static func buildTargets(for ep: HostEndpoint) -> [TcpTarget] {
        let port = UInt16(clamping: ep.coordPort > 0 ? ep.coordPort : AppConstants.defaultCoordPort)
        let lan = ep.lanIp.trimmingCharacters(in: CharacterSet(charactersIn: " []\r\n\t"))
        let rawV6 = ep.publicIpv6.trimmingCharacters(in: CharacterSet(charactersIn: " []\r\n\t"))
        let v6 = rawV6.split(separator: "%").first.map(String.init) ?? ""
        let isLinkLocalV6 = v6.lowercased().hasPrefix("fe80:")

        var raw: [TcpTarget] = []
        if ep.isP2p {
            // Try LAN IP first only if it's non-empty? On same Wi-Fi before scanLan finishes, lan is fast; on WAN, IPv6 goes first.
            if !v6.isEmpty && !isLinkLocalV6 { raw.append(TcpTarget(host: v6, port: port, isIPv6: true)) }
            if !lan.isEmpty { raw.append(TcpTarget(host: lan, port: port, isIPv6: lan.contains(":"))) }
        } else {
            if !lan.isEmpty { raw.append(TcpTarget(host: lan, port: port, isIPv6: lan.contains(":"))) }
            if !v6.isEmpty && !isLinkLocalV6 { raw.append(TcpTarget(host: v6, port: port, isIPv6: true)) }
        }

        var unique: [TcpTarget] = []
        var seen = Set<String>()
        for t in raw where seen.insert("\(t.host.lowercased()):\(t.port)").inserted {
            unique.append(t)
        }
        return unique
    }
}

// MARK: - Feed Worker (Tier 1 POSIX MJPEG -> Tier 2 POSIX Single-Frame -> Tier 3 UltraLink v7 P2P UDP)

private final class FeedWorker {
    struct Update {
        var image: UIImage?
        var isLive: Bool
        var fps: Int
        var kbps: Int
        var width: Int
        var height: Int
        var resTag: String
        var routeHint: String
        var statusText: String
        var authRequired: Bool = false
        var forbidden: Bool = false
    }

    let id: UUID
    let endpoint: HostEndpoint
    let targets: [ScreenWallStreamClient.TcpTarget]
    let targetSig: String
    let auth: String

    private let stateLock = NSLock()
    private var _stopped = false
    private var _quality: WallQualityMode
    private var _targetFps: Int
    private var _isLive = false
    private var _activeTcpTargetKey = ""
    private var _usingP2pUdp = false
    private var _activeSocketFd: Int32 = -1
    private var _activeUdpSession: UltraLinkSession?
    private var _udpCipher: SecureEnvelopeCipher?
    private var _udpEncryptOutbound = false
    private var _udpKexResp: [String: Any]?
    private var _udpKexSem: DispatchSemaphore?
    private var _udpAuthToken: String
    private var _rpcSems: [UInt32: DispatchSemaphore] = [:]
    private var _rpcResults: [UInt32: (status: Int, body: Data)] = [:]
    private var _nextRpcId: UInt32 = 1

    private let onUpdate: (Update) -> Void
    private var _uiDeliveryPending = false
    private var _pendingUpdate: Update?
    private var workerThread: Thread?

    // Stats state (worker-thread owned)
    private var framesInWindow = 0
    private var bytesInWindow = 0
    private var windowStartMs = UltraLinkProtocol.uptimeMs()
    private var lastFps = 0
    private var lastKbps = 0
    private var lastResTag: String
    private var lastFrameW = 0
    private var lastFrameH = 0
    private var lastUiEmitMs: Int64 = 0
    private var skippedBlackCount = 0
    private var connectStartedMs: Int64 = 0

    private static let queryValueAllowed: CharacterSet = {
        var cs = CharacterSet.urlQueryAllowed
        cs.remove(charactersIn: "+&=#;/?:@")
        return cs
    }()

    private static let crlf2 = Data([0x0D, 0x0A, 0x0D, 0x0A])
    private static let lf2 = Data([0x0A, 0x0A])
    private static let crlf = Data([0x0D, 0x0A])
    private static let jpegSoi = Data([0xFF, 0xD8])
    private static let jpegEoi = Data([0xFF, 0xD9])

    var isStopped: Bool {
        stateLock.lock(); defer { stateLock.unlock() }
        return _stopped
    }
    var quality: WallQualityMode {
        stateLock.lock(); defer { stateLock.unlock() }
        return _quality
    }
    var targetFps: Int {
        stateLock.lock(); defer { stateLock.unlock() }
        return _targetFps
    }
    var isCurrentlyLive: Bool {
        stateLock.lock(); defer { stateLock.unlock() }
        return _isLive
    }
    var activeTcpTargetKey: String {
        stateLock.lock(); defer { stateLock.unlock() }
        return _activeTcpTargetKey
    }
    var isUsingP2pUdp: Bool {
        stateLock.lock(); defer { stateLock.unlock() }
        return _usingP2pUdp
    }

    init(
        id: UUID,
        endpoint: HostEndpoint,
        targets: [ScreenWallStreamClient.TcpTarget],
        targetSig: String,
        auth: String,
        quality: WallQualityMode,
        fps: Int,
        hadCachedFrame: Bool,
        onUpdate: @escaping (Update) -> Void
    ) {
        self.id = id
        self.endpoint = endpoint
        self.targets = targets
        self.targetSig = targetSig
        self.auth = auth
        self._udpAuthToken = auth
        self._quality = quality
        self._targetFps = fps
        self._isLive = hadCachedFrame
        self.lastResTag = quality.resTag
        self.onUpdate = onUpdate
    }

    func updateParams(quality: WallQualityMode, fps: Int) {
        stateLock.lock()
        _quality = quality
        _targetFps = fps
        stateLock.unlock()
    }

    func start() {
        let t = Thread { [weak self] in
            self?.runLoop()
        }
        t.name = "NovaLink-Wall-\(id.uuidString.prefix(6))"
        t.qualityOfService = .userInitiated
        workerThread = t
        t.start()
    }

    func stop() {
        stateLock.lock()
        if _stopped {
            stateLock.unlock()
            return
        }
        _stopped = true
        let fd = _activeSocketFd
        _activeSocketFd = -1
        let udp = _activeUdpSession
        _activeUdpSession = nil
        let sems = Array(_rpcSems.values)
        _rpcSems.removeAll()
        let kexSem = _udpKexSem
        _udpKexSem = nil
        stateLock.unlock()

        if fd >= 0 {
            Darwin.shutdown(fd, SHUT_RDWR)
            Darwin.close(fd)
        }
        udp?.close()
        kexSem?.signal()
        for s in sems { s.signal() }
    }

    private func setActiveSocket(_ fd: Int32) {
        stateLock.lock()
        let prev = _activeSocketFd
        let stoppedNow = _stopped
        _activeSocketFd = stoppedNow ? -1 : fd
        stateLock.unlock()

        if prev >= 0 && prev != fd {
            Darwin.shutdown(prev, SHUT_RDWR)
            Darwin.close(prev)
        }
        if stoppedNow && fd >= 0 {
            Darwin.shutdown(fd, SHUT_RDWR)
            Darwin.close(fd)
        }
    }

    private func closeActiveSocket() {
        setActiveSocket(-1)
    }

    private func setIsLive(_ live: Bool, targetKey: String = "", p2p: Bool = false) {
        stateLock.lock()
        _isLive = live
        _activeTcpTargetKey = targetKey
        _usingP2pUdp = p2p
        stateLock.unlock()
    }

    private func emitUpdateCoalesced(_ update: Update) {
        let isTerminal = update.authRequired || update.forbidden
        if isStopped && !isTerminal { return }
        var shouldSchedule = false
        stateLock.lock()
        _pendingUpdate = update
        if !_uiDeliveryPending {
            _uiDeliveryPending = true
            shouldSchedule = true
        }
        stateLock.unlock()
        if shouldSchedule {
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.stateLock.lock()
                let snap = self._pendingUpdate
                self._pendingUpdate = nil
                self._uiDeliveryPending = false
                let stoppedNow = self._stopped
                self.stateLock.unlock()
                if let snap = snap, (!stoppedNow || snap.authRequired || snap.forbidden) {
                    self.onUpdate(snap)
                }
            }
        }
    }

    private func emitStatus(_ text: String, routeHint: String = "", authRequired: Bool = false, forbidden: Bool = false) {
        if isStopped { return }
        emitUpdateCoalesced(Update(
            image: nil,
            isLive: false,
            fps: 0,
            kbps: 0,
            width: lastFrameW,
            height: lastFrameH,
            resTag: lastResTag,
            routeHint: routeHint,
            statusText: text,
            authRequired: authRequired,
            forbidden: forbidden
        ))
    }

    private func encodeQuery(_ raw: String) -> String {
        raw.addingPercentEncoding(withAllowedCharacters: Self.queryValueAllowed) ?? ""
    }

    private func buildQueryPath(stream: Bool) -> String {
        let q = quality
        let fps = targetFps
        var params: [String] = []
        if stream { params.append("fps=\(fps)") }
        params.append("quality=\(encodeQuery(q.rawValue))")
        params.append("auth=\(encodeQuery(auth))")
        params.append("clientId=\(encodeQuery(HostApiClient.clientDeviceId()))")
        params.append("clientName=\(encodeQuery(HostApiClient.clientDeviceName()))")
        params.append("clientOs=iOS")
        params.append("clientVer=\(encodeQuery(AppConstants.appVersion))")
        let base = stream ? "/api/v1/screen-wall/stream" : "/api/v1/screen-wall/frame"
        return "\(base)?\(params.joined(separator: "&"))"
    }

    // MARK: - Main Auto-Fallback Loop

    private func runLoop() {
        var backoffMs = 800
        var wanBackoffMs = 3500
        var preferredSingleFrameHost: ScreenWallStreamClient.TcpTarget? = nil

        while !isStopped {
            var anyTcpConnected = false
            var gotAnyFrame = false

            // 1. Try direct POSIX TCP targets (LAN IPv4 / IPv6)
            for target in targets {
                if isStopped { return }
                let targetKey = "\(target.host):\(target.port)"
                setIsLive(false, targetKey: targetKey, p2p: false)
                connectStartedMs = UltraLinkProtocol.nowEpochMs()
                skippedBlackCount = 0

                emitStatus("连接 \(target.shortLabel)...")

                // Tier 1: MJPEG Stream
                if preferredSingleFrameHost != target {
                    let streamOutcome = runTcpMjpegStream(target: target)
                    switch streamOutcome {
                    case .authFailed:
                        emitStatus("需要访问密码", authRequired: true)
                        stop()
                        return
                    case .forbidden:
                        emitStatus("电脑已关闭远程权限", forbidden: true)
                        stop()
                        return
                    case .streamedFrames:
                        anyTcpConnected = true
                        gotAnyFrame = true
                        backoffMs = 800
                        break
                    case .connectedNoFrames:
                        anyTcpConnected = true
                        // Immediately try Tier 2 single-frame polling on the same reachable host!
                        preferredSingleFrameHost = target
                    case .httpError(let code):
                        anyTcpConnected = true
                        emitStatus("HTTP \(code) · 重试")
                        preferredSingleFrameHost = target
                    case .connectFailed:
                        continue
                    }
                    if gotAnyFrame || isStopped { break }
                }

                // Tier 2: Direct POSIX HTTP/1.1 Single-Frame Polling (/api/v1/screen-wall/frame)
                if isStopped { return }
                emitStatus("切换单帧通道...")
                let pollOutcome = runTcpSingleFrameLoop(target: target)
                switch pollOutcome {
                case .authFailed:
                    emitStatus("需要访问密码", authRequired: true)
                    stop()
                    return
                case .forbidden:
                    emitStatus("电脑已关闭远程权限", forbidden: true)
                    stop()
                    return
                case .streamedFrames:
                    anyTcpConnected = true
                    gotAnyFrame = true
                    backoffMs = 800
                    break
                case .connectFailed:
                    preferredSingleFrameHost = nil
                    continue
                case .connectedNoFrames, .httpError:
                    anyTcpConnected = true
                    preferredSingleFrameHost = nil
                    continue
                }
                if gotAnyFrame || isStopped { break }
            }

            if isStopped { return }

            // 2. Tier 3: Zero-video-wakeup UltraLink v7.2 P2P UDP fallback (works on 5G / remote Wi-Fi / firewall-blocked TCP 47991!)
            let cleanId = endpoint.deviceId.filter(\.isNumber)
            if !gotAnyFrame && cleanId.count == 9 {
                setIsLive(false, targetKey: "", p2p: true)
                emitStatus("P2P穿透中...", routeHint: "P2P")
                let udpOutcome = runWanP2pFrameLoop()
                switch udpOutcome {
                case .authFailed:
                    emitStatus("需要访问密码", authRequired: true)
                    stop()
                    return
                case .forbidden:
                    emitStatus("电脑已关闭远程权限", forbidden: true)
                    stop()
                    return
                case .streamedFrames:
                    gotAnyFrame = true
                    wanBackoffMs = 3500
                case .connectedNoFrames, .httpError, .connectFailed:
                    if !isStopped {
                        emitStatus("异地 P2P 暂不可达，重试中...")
                        sleepInterruptible(ms: wanBackoffMs)
                        wanBackoffMs = min(15000, Int(Double(wanBackoffMs) * 1.6))
                    }
                    continue
                }
            }

            if isStopped { return }

            if !gotAnyFrame {
                if anyTcpConnected {
                    emitStatus("等待电脑画面响应...")
                } else if cleanId.count != 9 {
                    emitStatus("TCP 47991 不可达，重试中...")
                }
                sleepInterruptible(ms: backoffMs)
                backoffMs = min(4500, Int(Double(backoffMs) * 1.6))
            } else {
                sleepInterruptible(ms: 350)
            }
        }
    }

    private enum TransportOutcome {
        case streamedFrames
        case connectedNoFrames
        case connectFailed
        case authFailed
        case forbidden
        case httpError(Int)
    }

    // MARK: - Tier 1: Raw POSIX TCP HTTP/1.1 MJPEG Stream

    private func runTcpMjpegStream(target: ScreenWallStreamClient.TcpTarget) -> TransportOutcome {
        let tcpTimeout = endpoint.isP2p ? (target.isIPv6 ? 1300 : 650) : 2200
        guard let fd = connectTcp(host: target.host, port: target.port, isIPv6: target.isIPv6, timeoutMs: tcpTimeout) else {
            return .connectFailed
        }
        setActiveSocket(fd)
        defer { closeActiveSocket() }

        let path = buildQueryPath(stream: true)
        let req = "GET \(path) HTTP/1.1\r\nHost: \(target.httpHostHeader)\r\nConnection: close\r\nCache-Control: no-cache\r\nAccept: multipart/x-mixed-replace, image/jpeg\r\nUser-Agent: NovaLink-iOS/\(AppConstants.appVersion)\r\n\r\n"
        guard sendAll(fd: fd, data: Data(req.utf8), timeoutMs: 2000) else {
            return .connectFailed
        }

        // Read HTTP response header
        var rawBuf = Data()
        guard let hdr = readHttpHeader(fd: fd, buffer: &rawBuf, timeoutMs: 3000) else {
            return .connectFailed
        }
        if hdr.status == 401 { return .authFailed }
        if hdr.status == 403 { return .forbidden }
        if hdr.status != 200 { return .httpError(hdr.status) }

        emitStatus("已连通，等待首帧...")

        // Stream body with optional HTTP/1.1 chunked decoding
        let isChunked = hdr.isChunked
        var chunkState = ChunkDecoder()
        var bodyBuf = Data()
        var parseState = MjpegParseState.header
        var gotAnyFrame = false
        let streamStartMs = UltraLinkProtocol.nowEpochMs()
        let routeTag = target.isIPv6 ? "IPv6" : "LAN"

        if !rawBuf.isEmpty {
            if isChunked {
                if !chunkState.feed(rawBuf, into: &bodyBuf) { return .connectedNoFrames }
            } else {
                bodyBuf.append(rawBuf)
            }
            rawBuf.removeAll(keepingCapacity: true)
            if drainMjpeg(buffer: &bodyBuf, state: &parseState, routeHint: routeTag) {
                gotAnyFrame = true
            }
        }

        var tmp = [UInt8](repeating: 0, count: 65536)
        while !isStopped {
            let timeout = gotAnyFrame ? 4000 : 3200
            let n = recvWithTimeout(fd: fd, buffer: &tmp, maxLen: tmp.count, timeoutMs: timeout)
            if n <= 0 {
                break
            }
            let chunk = Data(tmp[0..<n])
            if isChunked {
                let ok = chunkState.feed(chunk, into: &bodyBuf)
                if drainMjpeg(buffer: &bodyBuf, state: &parseState, routeHint: routeTag) {
                    gotAnyFrame = true
                }
                if !ok { break }
            } else {
                bodyBuf.append(chunk)
                if drainMjpeg(buffer: &bodyBuf, state: &parseState, routeHint: routeTag) {
                    gotAnyFrame = true
                }
            }

            if bodyBuf.count > 8 * 1024 * 1024 {
                bodyBuf.removeAll(keepingCapacity: false)
                parseState = .header
            } else if bodyBuf.startIndex > 65536 {
                bodyBuf = Data(bodyBuf)
            }

            // If server responded 200 but produced zero frames for 3.6s, drop out to Tier 2 single-frame polling
            if !gotAnyFrame && (UltraLinkProtocol.nowEpochMs() - streamStartMs) >= 3600 {
                return .connectedNoFrames
            }
        }

        return gotAnyFrame ? .streamedFrames : .connectedNoFrames
    }

    // MARK: - Tier 2: Raw POSIX TCP HTTP/1.1 Single-Frame Polling

    private func runTcpSingleFrameLoop(target: ScreenWallStreamClient.TcpTarget) -> TransportOutcome {
        var gotAnyFrame = false
        var consecutiveFails = 0
        let routeTag = target.isIPv6 ? "IPv6" : "LAN"

        while !isStopped {
            let loopStart = UltraLinkProtocol.nowEpochMs()
            let tcpTimeout = endpoint.isP2p ? (target.isIPv6 ? 1300 : 650) : 2200
            guard let fd = connectTcp(host: target.host, port: target.port, isIPv6: target.isIPv6, timeoutMs: tcpTimeout) else {
                return gotAnyFrame ? .streamedFrames : .connectFailed
            }
            setActiveSocket(fd)

            let path = buildQueryPath(stream: false)
            let req = "GET \(path) HTTP/1.1\r\nHost: \(target.httpHostHeader)\r\nConnection: close\r\nCache-Control: no-cache\r\nAccept: image/jpeg\r\nUser-Agent: NovaLink-iOS/\(AppConstants.appVersion)\r\n\r\n"
            let sent = sendAll(fd: fd, data: Data(req.utf8), timeoutMs: 1800)
            if !sent {
                closeActiveSocket()
                consecutiveFails += 1
                if consecutiveFails >= 3 { return gotAnyFrame ? .streamedFrames : .connectFailed }
                sleepInterruptible(ms: 250)
                continue
            }

            var rawBuf = Data()
            guard let hdr = readHttpHeader(fd: fd, buffer: &rawBuf, timeoutMs: 2800) else {
                closeActiveSocket()
                consecutiveFails += 1
                if consecutiveFails >= 3 { return gotAnyFrame ? .streamedFrames : .connectedNoFrames }
                sleepInterruptible(ms: 250)
                continue
            }
            if hdr.status == 401 { closeActiveSocket(); return .authFailed }
            if hdr.status == 403 { closeActiveSocket(); return .forbidden }
            if hdr.status != 200 {
                closeActiveSocket()
                if hdr.status == 503 && consecutiveFails < 4 {
                    consecutiveFails += 1
                    sleepInterruptible(ms: 350)
                    continue
                }
                return gotAnyFrame ? .streamedFrames : .httpError(hdr.status)
            }

            let jpeg = readHttpBody(fd: fd, initial: rawBuf, header: hdr, timeoutMs: 3200)
            closeActiveSocket()

            if jpeg.count > 128 && handleDecodedJpeg(jpeg, routeHint: routeTag) {
                gotAnyFrame = true
                consecutiveFails = 0
            } else {
                consecutiveFails += 1
                if consecutiveFails >= 4 && !gotAnyFrame {
                    return .connectedNoFrames
                }
                if consecutiveFails >= 6 {
                    return .streamedFrames
                }
            }

            let cappedFps = max(1, min(60, targetFps))
            let minIntervalMs = Int(1000.0 / Double(cappedFps))
            let elapsed = Int(UltraLinkProtocol.nowEpochMs() - loopStart)
            let waitMs = max(2, minIntervalMs - elapsed)
            sleepInterruptible(ms: waitMs)
        }

        return gotAnyFrame ? .streamedFrames : .connectedNoFrames
    }

    // MARK: - Tier 3: Zero-Video-Wakeup UltraLink v7.2 P2P UDP Frame Loop (M7RC RPC)

    private func runWanP2pFrameLoop() -> TransportOutcome {
        // Hydrate resolved auth into endpoint copy so WanDirectClient attaches MQTT authProof!
        var authEndpoint = endpoint
        if authEndpoint.auth.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !auth.isEmpty {
            authEndpoint.auth = auth
        }
        let sess: UltraLinkSession
        do {
            sess = try WanDirectClient.connectToHostSync(endpoint: authEndpoint, customRelayOverride: authEndpoint.customRelay) { [weak self] msg in
                if msg.contains("打洞") || msg.contains("应答") {
                    self?.emitStatus("P2P打洞中...", routeHint: "P2P")
                }
            }
        } catch {
            return .connectFailed
        }

        if isStopped {
            sess.close()
            return .connectFailed
        }

        let connId = UInt32.random(in: 1...UInt32.max)
        let kexSem = DispatchSemaphore(value: 0)
        stateLock.lock()
        _udpCipher = nil
        _udpEncryptOutbound = false
        _udpKexResp = nil
        _udpKexSem = kexSem
        _udpAuthToken = auth
        stateLock.unlock()

        let sendProtected: (Data) -> Void = { [weak self, weak sess] data in
            guard let self = self, let sess = sess else { return }
            self.stateLock.lock()
            let enc = self._udpEncryptOutbound
            let c = self._udpCipher
            self.stateLock.unlock()
            if enc, let c = c {
                if let wrapped = c.encrypt(data) {
                    sess.send(wrapped)
                }
            } else {
                sess.send(data)
            }
        }
        let rel = ReliableUdpChannel(
            connId: connId,
            sendRaw: sendProtected,
            onMessage: { [weak self] msgType, payload in
                self?.handleUdpRpcMessage(msgType: msgType, payload: payload)
            }
        )
        rel.updateRtt(sess.initialRttMs)

        stateLock.lock()
        if _stopped {
            _udpKexSem = nil
            stateLock.unlock()
            sess.close()
            return .connectFailed
        }
        _activeUdpSession = sess
        _usingP2pUdp = true
        stateLock.unlock()

        defer {
            stateLock.lock()
            let cur = _activeUdpSession
            _activeUdpSession = nil
            _usingP2pUdp = false
            _udpCipher = nil
            _udpEncryptOutbound = false
            _udpKexSem = nil
            let sems = Array(_rpcSems.values)
            _rpcSems.removeAll()
            stateLock.unlock()
            cur?.close()
            for s in sems { s.signal() }
        }

        // Dedicated RX & retransmit pump threads for this lightweight M7RC channel
        let rxDone = NSLock()
        var sessionAlive = true
        func isAlive() -> Bool {
            rxDone.lock(); defer { rxDone.unlock() }
            return sessionAlive && !isStopped
        }

        let rxThread = Thread { [weak self] in
            while isAlive() {
                guard let pkt = sess.socket.receive(maxBytes: 2048, timeoutMs: 120) else { continue }
                var data = pkt.data
                if let room = sess.relayRoomHash {
                    guard data.count >= 24,
                          UltraLinkProtocol.readUInt32BE(data, at: 0) == UltraLinkProtocol.magicRelay,
                          data[(data.startIndex + 4)..<(data.startIndex + 20)] == room.prefix(16) else { continue }
                    data = Data(data[(data.startIndex + 20)...])
                } else if data.count >= 24 && UltraLinkProtocol.readUInt32BE(data, at: 0) == UltraLinkProtocol.magicRelay {
                    data = Data(data[(data.startIndex + 20)...])
                }
                guard data.count >= 8 else { continue }
                if let self = self {
                    let outerMagic = UltraLinkProtocol.readUInt32BE(data, at: 0)
                    self.stateLock.lock()
                    let enc = self._udpEncryptOutbound
                    let c = self._udpCipher
                    self.stateLock.unlock()
                    if outerMagic == UltraLinkProtocol.magicSecure {
                        guard let c = c, let plain = c.decrypt(data), plain.count >= 8 else { continue }
                        data = plain
                    } else if enc {
                        continue
                    }
                }
                let magic = UltraLinkProtocol.readUInt32BE(data, at: 0)
                let pktConn = UltraLinkProtocol.readUInt32BE(data, at: 4)
                guard pktConn == connId else { continue }
                if magic == UltraLinkProtocol.magicRelCtrl {
                    rel.handleIncomingCtrl(data)
                } else if magic == UltraLinkProtocol.magicRelAck {
                    rel.handleIncomingAck(data)
                }
            }
        }
        rxThread.name = "NovaLink-WallUdpRx"
        rxThread.start()

        let pumpThread = Thread {
            var lastKaMs = UltraLinkProtocol.uptimeMs()
            while isAlive() {
                rel.pumpRetransmits()
                let nowMs = UltraLinkProtocol.uptimeMs()
                if nowMs - lastKaMs >= 3800 {
                    lastKaMs = nowMs
                    let kaPkt = UltraLinkProtocol.buildKeepalivePacket(
                        connId: connId,
                        timestampMs: UltraLinkProtocol.nowEpochMs(),
                        measuredRttMs: 1
                    )
                    sendProtected(kaPkt)
                }
                usleep(20_000)
            }
        }
        pumpThread.name = "NovaLink-WallUdpPump"
        pumpThread.start()

        defer {
            rxDone.lock()
            sessionAlive = false
            rxDone.unlock()
        }

        // Mandatory UltraLink v7.2 ECDH P-256 + HKDF-SHA256 M7SE key exchange
        let clientEc = SignalingCrypto.createEphemeralP256KeyPair()
        let clientPubHex = clientEc.pubHex130
        var nonceBytes = [UInt8](repeating: 0, count: 16)
        for i in 0..<16 { nonceBytes[i] = UInt8.random(in: 0...255) }
        let clientNonceHex = nonceBytes.map { String(format: "%02x", $0) }.joined()
        let kexTs = UltraLinkProtocol.nowEpochMs()
        let effSecret = auth.trimmingCharacters(in: .whitespacesAndNewlines)
        let authProof = effSecret.isEmpty
            ? ""
            : SignalingCrypto.computeKex3AuthProofHex(
                secret: effSecret,
                connId: connId,
                clientNonceHex: clientNonceHex,
                clientPubHex: clientPubHex,
                tsMs: kexTs
            )
        let kexReq: [String: Any] = [
            "proto": 3,
            "clientId": HostApiClient.clientDeviceId(),
            "clientNonce": clientNonceHex,
            "clientPub": clientPubHex,
            "authProof": authProof,
            "ts": kexTs
        ]
        guard let kexReqData = try? JSONSerialization.data(withJSONObject: kexReq) else {
            return .connectFailed
        }
        rel.sendMessage(type: UltraLinkProtocol.msgKeyExchangeReq, payload: kexReqData)
        guard kexSem.wait(timeout: .now() + .milliseconds(3000)) == .success else {
            return .connectFailed
        }
        stateLock.lock()
        let kexResp = _udpKexResp
        _udpKexSem = nil
        stateLock.unlock()
        guard let resp = kexResp else { return .connectFailed }
        if (resp["ok"] as? Bool) != true { return .authFailed }
        guard (resp["proto"] as? Int) == 3,
              let hostNonceHex = (resp["hostNonce"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              !hostNonceHex.isEmpty,
              let hostPubHex = (resp["hostPub"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              hostPubHex.count == 130,
              let hostProof = (resp["hostProof"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              !hostProof.isEmpty,
              let shared32 = SignalingCrypto.deriveP256SharedSecret(privateKey: clientEc.privateKey, peerPubHex: hostPubHex) else {
            return .connectFailed
        }
        let matchedSecret = effSecret.isEmpty ? "lan-open" : effSecret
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
            return .authFailed
        }
        let p2pCipher = SecureEnvelopeCipher(key32: sessKey, connId: connId, isHost: false)
        let issuedToken = (resp["authToken"] as? String) ?? ""
        stateLock.lock()
        _udpCipher = p2pCipher
        _udpEncryptOutbound = true
        if !issuedToken.isEmpty { _udpAuthToken = issuedToken }
        stateLock.unlock()

        emitStatus("P2P已通，拉取画面...", routeHint: "P2P")
        connectStartedMs = UltraLinkProtocol.nowEpochMs()
        skippedBlackCount = 0

        var gotAnyFrame = false
        var consecutiveFails = 0

        while !isStopped {
            let loopStart = UltraLinkProtocol.nowEpochMs()
            let q = quality
            let path = "/api/v1/screen-wall/frame?quality=\(encodeQuery(q.rawValue))&wan=1&fps=\(max(1, min(60, targetFps)))&clientId=\(encodeQuery(HostApiClient.clientDeviceId()))&clientName=\(encodeQuery(HostApiClient.clientDeviceName()))&clientOs=iOS&clientVer=\(encodeQuery(AppConstants.appVersion))"
            guard let res = callUdpRpc(rel: rel, path: path, timeoutMs: 4800) else {
                consecutiveFails += 1
                if consecutiveFails >= 3 {
                    return gotAnyFrame ? .streamedFrames : .connectFailed
                }
                sleepInterruptible(ms: 250)
                continue
            }

            if res.status == 401 { return .authFailed }
            if res.status == 403 { return .forbidden }
            if res.status == 200 && res.body.count > 128 {
                if handleDecodedJpeg(res.body, routeHint: "P2P") {
                    gotAnyFrame = true
                    consecutiveFails = 0
                } else {
                    consecutiveFails += 1
                }
            } else {
                consecutiveFails += 1
                if consecutiveFails >= 4 && !gotAnyFrame {
                    return .connectedNoFrames
                }
            }

            let cappedFps = max(1, min(60, targetFps))
            let minIntervalMs = Int(1000.0 / Double(cappedFps))
            let elapsed = Int(UltraLinkProtocol.nowEpochMs() - loopStart)
            let waitMs = max(0, minIntervalMs - elapsed)
            if waitMs > 0 { sleepInterruptible(ms: waitMs) }
        }

        return gotAnyFrame ? .streamedFrames : .connectedNoFrames
    }

    private func handleUdpRpcMessage(msgType: UInt8, payload: Data) {
        if msgType == UltraLinkProtocol.msgKeyExchangeResp {
            if let obj = try? JSONSerialization.jsonObject(with: payload) as? [String: Any] {
                stateLock.lock()
                _udpKexResp = obj
                let sem = _udpKexSem
                stateLock.unlock()
                sem?.signal()
            }
            return
        }
        guard msgType == UltraLinkProtocol.msgRpcResp && payload.count >= 7 else { return }
        let reqId = UltraLinkProtocol.readUInt32BE(payload, at: 0)
        let status = Int(UltraLinkProtocol.readUInt16BE(payload, at: 4))
        let body = Data(payload[(payload.startIndex + 7)...])

        stateLock.lock()
        _rpcResults[reqId] = (status, body)
        let sem = _rpcSems[reqId]
        stateLock.unlock()
        sem?.signal()
    }

    private func callUdpRpc(rel: ReliableUdpChannel, path: String, timeoutMs: Int) -> (status: Int, body: Data)? {
        stateLock.lock()
        let liveAuth = _udpAuthToken
        stateLock.unlock()
        let reqObj: [String: Any] = ["path": path, "auth": liveAuth, "body": ""]
        guard let reqData = try? JSONSerialization.data(withJSONObject: reqObj) else { return nil }

        let sem = DispatchSemaphore(value: 0)
        stateLock.lock()
        guard !_stopped else { stateLock.unlock(); return nil }
        let reqId = _nextRpcId
        _nextRpcId &+= 1
        _rpcSems[reqId] = sem
        stateLock.unlock()

        defer {
            stateLock.lock()
            _rpcSems.removeValue(forKey: reqId)
            _rpcResults.removeValue(forKey: reqId)
            stateLock.unlock()
        }

        var wire = Data(capacity: 4 + reqData.count)
        UltraLinkProtocol.appendUInt32BE(&wire, reqId)
        wire.append(reqData)
        rel.sendMessage(type: UltraLinkProtocol.msgRpcReq, payload: wire)

        guard sem.wait(timeout: .now() + .milliseconds(timeoutMs)) == .success else { return nil }
        stateLock.lock()
        let res = _rpcResults[reqId]
        stateLock.unlock()
        return res
    }

    // MARK: - Chunked & MJPEG Parsers

    private struct HttpHeader {
        let status: Int
        let isChunked: Bool
        let contentLength: Int?
        let contentType: String
    }

    private enum MjpegParseState {
        case header
        case fixedBody(Int)
        case scanJpegEnd
    }

    private struct ChunkDecoder {
        private var pending = Data()
        private var remainingInChunk: Int? = nil
        private var skippingTrailingCrlf = false

        mutating func feed(_ input: Data, into out: inout Data) -> Bool {
            pending.append(input)
            while true {
                if skippingTrailingCrlf {
                    if pending.count >= 2 {
                        let s = pending.startIndex
                        if pending[s] == 0x0D && pending[s + 1] == 0x0A {
                            pending.removeFirst(2)
                        } else if pending[s] == 0x0A {
                            pending.removeFirst(1)
                        }
                        skippingTrailingCrlf = false
                    } else if pending.count == 1 && pending[pending.startIndex] == 0x0A {
                        pending.removeFirst(1)
                        skippingTrailingCrlf = false
                    } else {
                        return true
                    }
                }

                if let rem = remainingInChunk {
                    guard !pending.isEmpty else { return true }
                    let take = min(rem, pending.count)
                    let s = pending.startIndex
                    let e = pending.index(s, offsetBy: take)
                    out.append(pending[s..<e])
                    pending.removeSubrange(s..<e)
                    let left = rem - take
                    if left == 0 {
                        remainingInChunk = nil
                        skippingTrailingCrlf = true
                    } else {
                        remainingInChunk = left
                        return true
                    }
                } else {
                    guard let lineEnd = pending.range(of: FeedWorker.crlf) else {
                        if pending.count > 4096 { return false }
                        return true
                    }
                    let lineData = pending[pending.startIndex..<lineEnd.lowerBound]
                    pending.removeSubrange(pending.startIndex..<lineEnd.upperBound)
                    guard let lineStr = String(data: lineData, encoding: .ascii) else { return false }
                    let hexToken = lineStr.split(separator: ";").first?.trimmingCharacters(in: .whitespaces) ?? ""
                    guard !hexToken.isEmpty else { continue }
                    guard let size = Int(hexToken, radix: 16), size >= 0 else { return false }
                    if size == 0 { return false } // EOF chunk
                    remainingInChunk = size
                }
            }
        }
    }

    private func drainMjpeg(buffer: inout Data, state: inout MjpegParseState, routeHint: String) -> Bool {
        var decodedAny = false
        while true {
            switch state {
            case .header:
                let endRange: Range<Data.Index>?
                if let r1 = buffer.range(of: Self.crlf2), let r2 = buffer.range(of: Self.lf2) {
                    endRange = r1.lowerBound <= r2.lowerBound ? r1 : r2
                } else if let r1 = buffer.range(of: Self.crlf2) {
                    endRange = r1
                } else if let r2 = buffer.range(of: Self.lf2) {
                    endRange = r2
                } else {
                    // Fallback: if server sent raw JPEG directly without multipart headers
                    if buffer.count >= 2 && buffer[buffer.startIndex] == 0xFF && buffer[buffer.startIndex + 1] == 0xD8 {
                        state = .scanJpegEnd
                        continue
                    }
                    return decodedAny
                }
                guard let headerEnd = endRange else { return decodedAny }
                let headerSlice = buffer[buffer.startIndex..<headerEnd.lowerBound]
                buffer.removeSubrange(buffer.startIndex..<headerEnd.upperBound)

                guard let headerStr = String(data: headerSlice, encoding: .isoLatin1) else { continue }
                let lowerAll = headerStr.lowercased()
                let looksValid = lowerAll.contains("novalinkframe") || lowerAll.contains("content-type:") || lowerAll.contains("content-length:")
                if !looksValid {
                    continue
                }

                var parsedLen: Int? = nil
                var parsedW = 0
                var parsedH = 0
                for rawLine in headerStr.split(whereSeparator: \.isNewline) {
                    let line = rawLine.trimmingCharacters(in: .whitespaces)
                    let lower = line.lowercased()
                    if lower.hasPrefix("content-length:") {
                        let val = line.dropFirst("content-length:".count).trimmingCharacters(in: .whitespaces)
                        if let len = Int(val), len > 0 && len <= 6 * 1024 * 1024 {
                            parsedLen = len
                        }
                    } else if lower.hasPrefix("x-frame-width:") {
                        parsedW = Int(line.dropFirst("x-frame-width:".count).trimmingCharacters(in: .whitespaces)) ?? 0
                    } else if lower.hasPrefix("x-frame-height:") {
                        parsedH = Int(line.dropFirst("x-frame-height:".count).trimmingCharacters(in: .whitespaces)) ?? 0
                    }
                }
                if parsedW > 0 { lastFrameW = parsedW }
                if parsedH > 0 { lastFrameH = parsedH }
                state = parsedLen.map { .fixedBody($0) } ?? .scanJpegEnd

            case .fixedBody(let bodyLen):
                guard buffer.count >= bodyLen else { return decodedAny }
                let start = buffer.startIndex
                let end = buffer.index(start, offsetBy: bodyLen)
                let frameBytes = Data(buffer[start..<end])
                buffer.removeSubrange(start..<end)
                state = .header
                if handleDecodedJpeg(frameBytes, routeHint: routeHint) {
                    decodedAny = true
                }

            case .scanJpegEnd:
                guard let soi = buffer.range(of: Self.jpegSoi) else {
                    if buffer.count > 2 {
                        buffer.removeSubrange(buffer.startIndex..<buffer.index(buffer.endIndex, offsetBy: -2))
                    }
                    return decodedAny
                }
                if soi.lowerBound > buffer.startIndex {
                    buffer.removeSubrange(buffer.startIndex..<soi.lowerBound)
                }
                let searchStart = buffer.index(buffer.startIndex, offsetBy: min(2, buffer.count))
                guard let eoi = buffer.range(of: Self.jpegEoi, in: searchStart..<buffer.endIndex) else { return decodedAny }
                let frameBytes = Data(buffer[buffer.startIndex..<eoi.upperBound])
                buffer.removeSubrange(buffer.startIndex..<eoi.upperBound)
                state = .header
                if handleDecodedJpeg(frameBytes, routeHint: routeHint) {
                    decodedAny = true
                }
            }
        }
    }

    @discardableResult
    private func handleDecodedJpeg(_ data: Data, routeHint: String) -> Bool {
        guard data.count > 128, let rawImg = UIImage(data: data) else { return false }
        let img = rawImg.preparingForDisplay() ?? rawImg
        let now = UltraLinkProtocol.uptimeMs()

        // Briefly skip transitional all-black DWM switch frames only on very first frames
        if !isCurrentlyLive && skippedBlackCount < 3 && (UltraLinkProtocol.nowEpochMs() - connectStartedMs) < 900 && Self.isNearlyBlack(img) {
            skippedBlackCount += 1
            return false
        }

        stateLock.lock()
        _isLive = true
        stateLock.unlock()

        skippedBlackCount = 0
        framesInWindow += 1
        bytesInWindow += data.count

        let pixelW = lastFrameW > 0 ? lastFrameW : (img.cgImage?.width ?? Int(img.size.width * img.scale))
        let pixelH = lastFrameH > 0 ? lastFrameH : (img.cgImage?.height ?? Int(img.size.height * img.scale))
        let maxDim = max(pixelW, pixelH)
        if maxDim >= 1700 { lastResTag = "1080P" }
        else if maxDim >= 1150 { lastResTag = "720P" }
        else if maxDim >= 840 { lastResTag = "540P" }
        else { lastResTag = "360P" }

        let elapsed = now - windowStartMs
        if elapsed >= 500 {
            lastFps = max(1, min(60, Int(round(Double(framesInWindow) * 1000.0 / Double(elapsed)))))
            lastKbps = Int((Double(bytesInWindow) / 1024.0) * 1000.0 / Double(elapsed))
            framesInWindow = 0
            bytesInWindow = 0
            windowStartMs = now
        } else if lastFps == 0 {
            lastFps = 1
        }

        if now - lastUiEmitMs >= 13 {
            lastUiEmitMs = now
            emitUpdateCoalesced(Update(
                image: img,
                isLive: true,
                fps: max(1, lastFps),
                kbps: lastKbps,
                width: pixelW,
                height: pixelH,
                resTag: lastResTag,
                routeHint: routeHint,
                statusText: "LIVE"
            ))
        }
        return true
    }

    // MARK: - Low-level POSIX TCP Helpers

    private func connectTcp(host: String, port: UInt16, isIPv6: Bool, timeoutMs: Int) -> Int32? {
        let family = isIPv6 ? AF_INET6 : AF_INET
        let fd = Darwin.socket(family, SOCK_STREAM, IPPROTO_TCP)
        guard fd >= 0 else { return nil }

        var one: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, socklen_t(MemoryLayout<Int32>.size))

        let flags = Darwin.fcntl(fd, F_GETFL, 0)
        if flags >= 0 { _ = Darwin.fcntl(fd, F_SETFL, flags | O_NONBLOCK) }

        var rc: Int32 = -1
        if isIPv6 {
            var addr = sockaddr_in6()
            addr.sin6_len = UInt8(MemoryLayout<sockaddr_in6>.size)
            addr.sin6_family = sa_family_t(AF_INET6)
            addr.sin6_port = port.bigEndian
            guard inet_pton(AF_INET6, host, &addr.sin6_addr) == 1 else {
                Darwin.close(fd); return nil
            }
            rc = withUnsafePointer(to: &addr) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in6>.size))
                }
            }
        } else {
            var addr = sockaddr_in()
            addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
            addr.sin_family = sa_family_t(AF_INET)
            addr.sin_port = port.bigEndian
            guard inet_pton(AF_INET, host, &addr.sin_addr) == 1 else {
                Darwin.close(fd); return nil
            }
            rc = withUnsafePointer(to: &addr) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
        }

        if rc == 0 {
            return fd
        }
        guard errno == EINPROGRESS else {
            Darwin.close(fd); return nil
        }

        let deadline = UltraLinkProtocol.nowEpochMs() + Int64(timeoutMs)
        while !isStopped {
            let remain = Int32(max(10, min(200, deadline - UltraLinkProtocol.nowEpochMs())))
            var pfd = pollfd(fd: fd, events: Int16(POLLOUT), revents: 0)
            let pr = Darwin.poll(&pfd, 1, remain)
            if pr > 0 {
                var soErr: Int32 = 0
                var len = socklen_t(MemoryLayout<Int32>.size)
                if getsockopt(fd, SOL_SOCKET, SO_ERROR, &soErr, &len) == 0 && soErr == 0 {
                    return fd
                }
                Darwin.shutdown(fd, SHUT_RDWR); Darwin.close(fd); return nil
            }
            if pr < 0 && errno != EINTR {
                Darwin.shutdown(fd, SHUT_RDWR); Darwin.close(fd); return nil
            }
            if UltraLinkProtocol.nowEpochMs() >= deadline {
                Darwin.shutdown(fd, SHUT_RDWR); Darwin.close(fd); return nil
            }
        }
        Darwin.shutdown(fd, SHUT_RDWR)
        Darwin.close(fd)
        return nil
    }

    private func sendAll(fd: Int32, data: Data, timeoutMs: Int) -> Bool {
        let deadline = UltraLinkProtocol.nowEpochMs() + Int64(timeoutMs)
        return data.withUnsafeBytes { rawBuf -> Bool in
            guard let base = rawBuf.baseAddress else { return true }
            var sent = 0
            while sent < data.count && !isStopped {
                let remain = Int32(max(10, min(200, deadline - UltraLinkProtocol.nowEpochMs())))
                var pfd = pollfd(fd: fd, events: Int16(POLLOUT), revents: 0)
                let pr = Darwin.poll(&pfd, 1, remain)
                if pr > 0 {
                    let n = Darwin.send(fd, base.advanced(by: sent), data.count - sent, 0)
                    if n > 0 { sent += n }
                    else if n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR) { continue }
                    else { return false }
                } else if pr < 0 && errno != EINTR {
                    return false
                } else if UltraLinkProtocol.nowEpochMs() >= deadline {
                    return false
                }
            }
            return sent == data.count
        }
    }

    private func recvWithTimeout(fd: Int32, buffer: inout [UInt8], maxLen: Int, timeoutMs: Int) -> Int {
        let deadline = UltraLinkProtocol.nowEpochMs() + Int64(timeoutMs)
        while !isStopped {
            let remain = Int32(max(10, min(200, deadline - UltraLinkProtocol.nowEpochMs())))
            var pfd = pollfd(fd: fd, events: Int16(POLLIN), revents: 0)
            let pr = Darwin.poll(&pfd, 1, remain)
            if pr > 0 {
                let n = buffer.withUnsafeMutableBytes { rawPtr -> Int in
                    guard let base = rawPtr.baseAddress else { return -1 }
                    return Darwin.recv(fd, base, maxLen, 0)
                }
                if n > 0 { return n }
                if n == 0 { return 0 }
                if errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR { continue }
                return -1
            }
            if pr < 0 && errno != EINTR { return -1 }
            if UltraLinkProtocol.nowEpochMs() >= deadline { return -1 }
        }
        return -1
    }

    private func readHttpHeader(fd: Int32, buffer: inout Data, timeoutMs: Int) -> HttpHeader? {
        let deadline = UltraLinkProtocol.nowEpochMs() + Int64(timeoutMs)
        var tmp = [UInt8](repeating: 0, count: 4096)
        while !isStopped {
            if let r = buffer.range(of: Self.crlf2) {
                let hdrBytes = buffer[buffer.startIndex..<r.lowerBound]
                buffer.removeSubrange(buffer.startIndex..<r.upperBound)
                return parseHttpHeader(Data(hdrBytes))
            }
            if buffer.count > 32768 { return nil }
            let remain = Int(deadline - UltraLinkProtocol.nowEpochMs())
            if remain <= 0 { return nil }
            let n = recvWithTimeout(fd: fd, buffer: &tmp, maxLen: tmp.count, timeoutMs: min(remain, 1000))
            if n <= 0 {
                if UltraLinkProtocol.nowEpochMs() >= deadline || n == 0 { return nil }
                continue
            }
            buffer.append(contentsOf: tmp[0..<n])
        }
        return nil
    }

    private func parseHttpHeader(_ data: Data) -> HttpHeader? {
        guard let str = String(data: data, encoding: .isoLatin1) else { return nil }
        let lines = str.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }
        guard let statusLine = lines.first else { return nil }
        let parts = statusLine.split(separator: " ")
        guard parts.count >= 2, let code = Int(parts[1]) else { return nil }

        var isChunked = false
        var contentLen: Int? = nil
        var contentType = ""
        for line in lines.dropFirst() {
            let lower = line.lowercased()
            if lower.hasPrefix("transfer-encoding:") && lower.contains("chunked") {
                isChunked = true
            } else if lower.hasPrefix("content-length:") {
                let val = line.dropFirst("content-length:".count).trimmingCharacters(in: .whitespaces)
                contentLen = Int(val)
            } else if lower.hasPrefix("content-type:") {
                contentType = line.dropFirst("content-type:".count).trimmingCharacters(in: .whitespaces)
            }
        }
        return HttpHeader(status: code, isChunked: isChunked, contentLength: contentLen, contentType: contentType)
    }

    private func readHttpBody(fd: Int32, initial: Data, header: HttpHeader, timeoutMs: Int) -> Data {
        let deadline = UltraLinkProtocol.nowEpochMs() + Int64(timeoutMs)
        var raw = initial
        var out = Data()
        var chunkDecoder = ChunkDecoder()
        if header.isChunked && !raw.isEmpty {
            let ok = chunkDecoder.feed(raw, into: &out)
            raw.removeAll(keepingCapacity: true)
            if !ok { return out }
        } else if !header.isChunked {
            out.append(raw)
            raw.removeAll(keepingCapacity: true)
        }

        var tmp = [UInt8](repeating: 0, count: 65536)
        while !isStopped {
            if let len = header.contentLength, out.count >= len {
                return Data(out.prefix(len))
            }
            if out.count > 6 * 1024 * 1024 { break }
            let remain = Int(deadline - UltraLinkProtocol.nowEpochMs())
            if remain <= 0 { break }
            let n = recvWithTimeout(fd: fd, buffer: &tmp, maxLen: tmp.count, timeoutMs: min(remain, 1200))
            if n <= 0 { break }
            let d = Data(tmp[0..<n])
            if header.isChunked {
                if !chunkDecoder.feed(d, into: &out) { break }
            } else {
                out.append(d)
            }
        }
        return out
    }

    private func sleepInterruptible(ms: Int) {
        var rem = ms
        while rem > 0 && !isStopped {
            let step = min(50, rem)
            usleep(useconds_t(step * 1000))
            rem -= step
        }
    }

    private static func isNearlyBlack(_ image: UIImage) -> Bool {
        guard let cg = image.cgImage, cg.width >= 8, cg.height >= 8 else { return false }
        let sampleW = 8, sampleH = 6
        var pixels = [UInt8](repeating: 0, count: sampleW * sampleH * 4)
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        guard let ctx = CGContext(
            data: &pixels,
            width: sampleW,
            height: sampleH,
            bitsPerComponent: 8,
            bytesPerRow: sampleW * 4,
            space: colorSpace,
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else { return false }
        ctx.interpolationQuality = .low
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: sampleW, height: sampleH))
        var i = 0
        while i < pixels.count {
            if pixels[i] > 8 || pixels[i + 1] > 8 || pixels[i + 2] > 8 {
                return false
            }
            i += 4
        }
        return true
    }
}
