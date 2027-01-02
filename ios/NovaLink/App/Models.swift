import Foundation
import UIKit

public enum AppConstants {
    public static let appVersion = "1.0.5"
    public static let osName = "iOS"
    public static let defaultUdpPort: Int = 47996
    public static let defaultRelayPort: Int = 47997
    public static let defaultCoordPort: Int = 47991
    public static let defaultNativePort: Int = 47995
    public static let discoveryPort: Int = 47992

    /// Computes exact phone/iPad physical landscape resolution (short side capped <= 1440, multiples of 8)
    /// matching Android StreamActivity.detectPhoneLandscapeResolution() so PC virtual display has ZERO black bars.
    @MainActor
    public static func detectPhoneLandscapeResolution() -> (width: Int, height: Int) {
        let nb = UIScreen.main.nativeBounds
        let rw = max(Int(round(nb.width)), Int(round(nb.height)))
        let rh = min(Int(round(nb.width)), Int(round(nb.height)))
        guard rw > 0, rh > 0 else { return (2560, 1440) }
        let aspect = Double(rw) / Double(max(1, rh))
        let cappedH = min(rh, 1440)
        let h = align8Height(cappedH)
        let w = align8Width(Int(round(Double(h) * aspect)))
        return (w, h)
    }

    @MainActor
    public static func detectPhoneRawAspect() -> Double {
        let nb = UIScreen.main.nativeBounds
        let rw = max(nb.width, nb.height)
        let rh = min(nb.width, nb.height)
        guard rw > 0, rh > 0 else { return 16.0 / 9.0 }
        return Double(rw) / Double(rh)
    }

    /// Computes exact 8-aligned dimensions fitting inside (maxW x maxH) while preserving screen aspect ratio.
    /// e.g. iPhone Pro 19.5:9 (2556x1179) -> 4K=3840x1768, 2K=2560x1184, 1080P=1920x888, 720P=1280x592 (ZERO black bars, ZERO stretch!)
    public static func computeAspectMatchedResolution(aspect: Double, maxW: Int, maxH: Int) -> (width: Int, height: Int) {
        let asp = (aspect.isFinite && aspect >= 0.5 && aspect <= 4.0) ? aspect : (16.0 / 9.0)
        let boxAsp = Double(maxW) / Double(max(1, maxH))
        let w: Int
        let h: Int
        if asp >= boxAsp {
            w = max(640, min(maxW, (maxW / 8) * 8))
            h = max(360, min(maxH, (Int(round(Double(w) / asp)) / 8) * 8))
        } else {
            h = max(360, min(maxH, (maxH / 8) * 8))
            w = max(640, min(maxW, (Int(round(Double(h) * asp)) / 8) * 8))
        }
        return (w, h)
    }

    public static func align8Width(_ v: Int) -> Int {
        max(640, min(4096, (v / 8) * 8))
    }

    public static func align8Height(_ v: Int) -> Int {
        max(360, min(2160, (v / 8) * 8))
    }
}

public struct HostEndpoint: Identifiable, Codable, Hashable {
    public var id: String { stableKey }
    public var hostName: String = "Windows PC"
    public var deviceId: String = ""
    public var lanIp: String = ""
    public var publicIpv6: String = ""
    public var stunIpv4: String = ""
    public var macAddress: String = ""
    public var httpPort: Int = 47989
    public var httpsPort: Int = 47984
    public var coordPort: Int = AppConstants.defaultCoordPort
    public var nativePort: Int = AppConstants.defaultNativePort
    public var udpPort: Int = AppConstants.defaultUdpPort
    public var auth: String = ""
    public var customRelay: String = ""
    public var relayToken: String = ""
    public var isP2p: Bool = false
    public var sunshineReady: Bool = true
    public var pinned: Bool = false
    public var lastConnectedMs: Int64 = 0

    // Transient live state (not persisted)
    public var isOnline: Bool = false
    public var liveRouteTag: String = ""
    public var liveLatencyMs: Int = -1
    public var isLocked: Bool = false

    enum CodingKeys: String, CodingKey {
        case hostName, deviceId, lanIp, publicIpv6, stunIpv4, macAddress
        case httpPort, httpsPort, coordPort, nativePort, udpPort
        case auth, customRelay, relayToken, isP2p, sunshineReady, pinned, lastConnectedMs
    }

    public init(
        hostName: String = "Windows PC",
        deviceId: String = "",
        lanIp: String = "",
        publicIpv6: String = "",
        stunIpv4: String = "",
        macAddress: String = "",
        httpPort: Int = 47989,
        httpsPort: Int = 47984,
        coordPort: Int = AppConstants.defaultCoordPort,
        nativePort: Int = AppConstants.defaultNativePort,
        udpPort: Int = AppConstants.defaultUdpPort,
        auth: String = "",
        customRelay: String = "",
        relayToken: String = "",
        isP2p: Bool = false,
        sunshineReady: Bool = true,
        pinned: Bool = false,
        lastConnectedMs: Int64 = 0
    ) {
        self.hostName = hostName
        self.deviceId = deviceId
        self.lanIp = lanIp
        self.publicIpv6 = publicIpv6
        self.stunIpv4 = stunIpv4
        self.macAddress = macAddress
        self.httpPort = httpPort
        self.httpsPort = httpsPort
        self.coordPort = coordPort
        self.nativePort = nativePort
        self.udpPort = udpPort
        self.auth = auth
        self.customRelay = customRelay
        self.relayToken = relayToken
        self.isP2p = isP2p
        self.sunshineReady = sunshineReady
        self.pinned = pinned
        self.lastConnectedMs = lastConnectedMs
    }

    public var stableKey: String {
        let digits = deviceId.filter(\.isNumber)
        if digits.count == 9 { return "id_\(digits)" }
        if !lanIp.trimmingCharacters(in: .whitespaces).isEmpty { return "ip_\(lanIp.trimmingCharacters(in: .whitespaces))" }
        if !publicIpv6.trimmingCharacters(in: .whitespaces).isEmpty { return "v6_\(publicIpv6.trimmingCharacters(in: .whitespaces))" }
        return "name_\(hostName)"
    }

    public var formattedCode: String {
        let d = deviceId.filter(\.isNumber)
        if d.count == 9 {
            let i1 = d.index(d.startIndex, offsetBy: 3)
            let i2 = d.index(d.startIndex, offsetBy: 6)
            return "\(d[..<i1]) \(d[i1..<i2]) \(d[i2...])"
        }
        return !deviceId.isEmpty ? deviceId : lanIp
    }

    public var preferredHttpHost: String {
        let lan = lanIp.trimmingCharacters(in: .whitespaces)
        let v6 = publicIpv6.trimmingCharacters(in: .whitespaces)
        if isP2p {
            if !v6.isEmpty { return v6 }
            if !lan.isEmpty { return lan }
            return ""
        }
        if !lan.isEmpty { return lan }
        if !v6.isEmpty { return v6 }
        return ""
    }

    public var displayTitle: String {
        let trimmed = hostName.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { return trimmed }
        return "电脑 \(formattedCode)"
    }

    public static func parseQrOrUrl(_ raw: String) -> HostEndpoint? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        guard let comps = URLComponents(string: trimmed) else { return nil }
        let scheme = (comps.scheme ?? "").lowercased()
        guard ["moonshine", "moonshinelink", "http", "https"].contains(scheme) else { return nil }
        let items = comps.queryItems ?? []
        func q(_ keys: [String]) -> String {
            for k in keys {
                if let val = items.first(where: { $0.name.lowercased() == k.lowercased() })?.value, !val.isEmpty {
                    return val
                }
            }
            return ""
        }

        var ep = HostEndpoint()
        ep.hostName = q(["name"]).isEmpty ? "Windows PC" : q(["name"])
        ep.deviceId = q(["id"]).filter(\.isNumber)
        var ip = q(["ip"])
        if ip.isEmpty, let h = comps.host, h.lowercased() != "connect" {
            ip = h
        }
        ep.lanIp = ip
        ep.publicIpv6 = q(["ipv6"])
        ep.auth = q(["auth", "pass", "token"])
        ep.macAddress = q(["mac"])
        ep.customRelay = q(["r", "relay"])
        ep.relayToken = q(["rt", "relayToken"])
        if let v = Int(q(["hp"])), v > 0 { ep.httpPort = v }
        if let v = Int(q(["hsp"])), v > 0 { ep.httpsPort = v }
        if let v = Int(q(["cp", "coordPort"])), v > 0 { ep.coordPort = v }
        if let v = Int(q(["np", "nativePort"])), v > 0 { ep.nativePort = v }
        if let v = Int(q(["up", "udpPort"])), v > 0 { ep.udpPort = v }

        guard !ep.lanIp.isEmpty || ep.deviceId.count == 9 || !ep.publicIpv6.isEmpty else { return nil }
        return ep
    }
}

/// 4 Standardized Quality Tiers (0=原画 4K, 1=高清 2K, 2=清晰 1080P, 3=流畅 720P), preserving exact aspect ratio (FPS is independent!).
public struct QualityPreset: Identifiable, Hashable {
    public let id: Int
    public let shortTitle: String
    public let title: String
    public let subtitle: String
    public let width: Int
    public let height: Int
    public let fps: Int
    public let bitrateKbps: Int

    public static func all(aspect: Double) -> [QualityPreset] {
        let k4 = AppConstants.computeAspectMatchedResolution(aspect: aspect, maxW: 3840, maxH: 2160)
        let k2 = AppConstants.computeAspectMatchedResolution(aspect: aspect, maxW: 2560, maxH: 1440)
        let fhd = AppConstants.computeAspectMatchedResolution(aspect: aspect, maxW: 1920, maxH: 1080)
        let hd = AppConstants.computeAspectMatchedResolution(aspect: aspect, maxW: 1280, maxH: 720)
        return [
            QualityPreset(id: 0, shortTitle: "原画", title: "原画 (4K 等比满屏)", subtitle: "4K 等比", width: k4.width, height: k4.height, fps: 120, bitrateKbps: 80_000),
            QualityPreset(id: 1, shortTitle: "高清", title: "高清 (2K 等比满屏)", subtitle: "2K 等比", width: k2.width, height: k2.height, fps: 120, bitrateKbps: 35_000),
            QualityPreset(id: 2, shortTitle: "清晰", title: "清晰 (1080P 等比满屏)", subtitle: "1080P", width: fhd.width, height: fhd.height, fps: 120, bitrateKbps: 18_000),
            QualityPreset(id: 3, shortTitle: "流畅", title: "流畅 (720P 低延迟)", subtitle: "720P", width: hd.width, height: hd.height, fps: 120, bitrateKbps: 8_000)
        ]
    }

    public static func all(phoneW: Int, phoneH: Int) -> [QualityPreset] {
        all(aspect: Double(max(640, phoneW)) / Double(max(360, phoneH)))
    }

    public static func forIndex(_ idx: Int, aspect: Double) -> QualityPreset {
        let list = all(aspect: aspect)
        if idx >= 0 && idx < list.count { return list[idx] }
        return list[0]
    }

    public static func forIndex(_ idx: Int, phoneW: Int, phoneH: Int) -> QualityPreset {
        forIndex(idx, aspect: Double(max(640, phoneW)) / Double(max(360, phoneH)))
    }
}

public enum TouchControlMode: Int, Codable, CaseIterable, Identifiable {
    case trackpad = 1
    case nativeTouch = 2

    public var id: Int { rawValue }
    public var shortTitle: String {
        switch self {
        case .trackpad: return "触控板"
        case .nativeTouch: return "原生多点"
        }
    }
    public var title: String {
        switch self {
        case .trackpad: return "触控板（单指滑控指针 / 双指滚轮与右键）"
        case .nativeTouch: return "原生多点（Windows 触屏直触）"
        }
    }
}

/// Exact Android Video Scale Modes (default 0 = SCALE_STRETCH_FILL = zero black bars!)
public enum VideoScaleMode: Int, Codable, CaseIterable, Identifiable {
    case stretchFill = 0
    case cropFill = 1
    case aspectFit = 2

    public var id: Int { rawValue }
    public var title: String {
        switch self {
        case .stretchFill: return "全屏铺满（无黑边）"
        case .cropFill: return "裁剪满屏（等比无拉伸）"
        case .aspectFit: return "等比适配（完整画面）"
        }
    }
    public var shortTitle: String {
        switch self {
        case .stretchFill: return "全屏铺满"
        case .cropFill: return "裁剪满屏"
        case .aspectFit: return "等比适配"
        }
    }
}

public enum ToolbarHideMode: Int, Codable, CaseIterable, Identifiable {
    case never = 0
    case fade3s = 1
    case edgeHandle = 2

    public var id: Int { rawValue }
    public var title: String {
        switch self {
        case .never: return "悬浮开关（常亮显示）"
        case .fade3s: return "悬浮开关（3 秒淡出半透明）"
        case .edgeHandle: return "极简边缘小条"
        }
    }
}

public enum WallLayoutMode: String, Codable, CaseIterable, Identifiable {
    case single = "single"
    case grid2 = "grid2"
    case list = "list"

    public var id: String { rawValue }
    public var title: String {
        switch self {
        case .single: return "单列大图"
        case .grid2: return "双列网格"
        case .list: return "紧凑列表"
        }
    }
}

public enum WallQualityMode: String, Codable, CaseIterable, Identifiable {
    case low = "low"
    case standard = "standard"
    case high = "high"
    case ultra = "ultra"

    public var id: String { rawValue }
    public var shortTitle: String {
        switch self {
        case .low: return "流畅 360P"
        case .standard: return "标清 540P"
        case .high: return "高清 720P"
        case .ultra: return "超清 1080P"
        }
    }
    public var detailTitle: String {
        switch self {
        case .low: return "流畅 360P"
        case .standard: return "标清 540P"
        case .high: return "高清 720P"
        case .ultra: return "1080P 超清"
        }
    }
    public var resTag: String {
        switch self {
        case .low: return "360P"
        case .standard: return "540P"
        case .high: return "720P"
        case .ultra: return "1080P"
        }
    }
}

/// Complete Windows 10/11 Precision Trackpad Config matching WindowsTrackpadEngine.java 1:1.
public struct TrackpadConfig: Codable, Equatable {
    public var cursorSpeed: Double = 1.5
    public var pointerAcceleration: Bool = true
    public var singleFingerTap: Bool = true
    public var twoFingerRightClick: Bool = true
    public var dragMode: Int = 1 // 0=Off, 1=DoubleTapDrag, 2=LongPressDrag
    public var dragLock: Bool = true
    public var bottomRightClick: Bool = true
    public var twoFingerScroll: Bool = true
    public var naturalScroll: Bool = true
    public var scrollInertia: Bool = true
    public var pinchZoom: Bool = true
    public var threeFingerSwipe: Int = 1 // 0=None, 1=SwitchApps, 2=SwitchDesktops, 3=MediaVol
    public var threeFingerTap: Int = 1   // 0=None, 1=Search(Win+S), 2=MiddleClick, 3=PlayPause
    public var fourFingerSwipe: Int = 2  // 0=None, 1=SwitchApps, 2=SwitchDesktops, 3=MediaVol
    public var fourFingerTap: Int = 4    // 0=None, 2=MiddleClick, 3=PlayPause, 4=Notifications(Win+N), 5=QuickSettings(Win+A)
    public var gestureHudEnabled: Bool = true

    public init() {}

    public var dragModeLabel: String {
        switch dragMode {
        case 1: return "双击拖拽"
        case 2: return "长按拖拽"
        default: return "关闭拖拽"
        }
    }
}

public struct RemoteSharedFile: Identifiable, Hashable {
    public let id: String
    public let name: String
    public let size: Int64
    public let sizeText: String
    public let timestamp: String

    public var emojiBadge: String {
        let lower = name.lowercased()
        if [".png", ".jpg", ".jpeg", ".webp", ".gif", ".heic", ".bmp"].contains(where: { lower.hasSuffix($0) }) { return "🖼" }
        if [".mp4", ".mov", ".mkv", ".avi", ".webm"].contains(where: { lower.hasSuffix($0) }) { return "🎬" }
        if [".mp3", ".wav", ".flac", ".aac", ".m4a", ".ogg"].contains(where: { lower.hasSuffix($0) }) { return "🎵" }
        if [".zip", ".rar", ".7z", ".tar", ".gz", ".apk", ".ipa", ".exe"].contains(where: { lower.hasSuffix($0) }) { return "📦" }
        return "📄"
    }
}

public struct QuickLaunchApp: Identifiable, Hashable {
    public let id: String
    public let name: String
    public let iconEmoji: String
}

public struct TransferLogEntry: Identifiable, Hashable {
    public let id = UUID().uuidString
    public let text: String
}
