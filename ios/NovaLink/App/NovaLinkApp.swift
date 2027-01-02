import SwiftUI

@MainActor
public final class AppStore: ObservableObject {
    // Discovery & Hosts
    @Published public var lanHosts: [HostEndpoint] = []
    @Published public var savedHosts: [HostEndpoint] = []
    @Published public var wanStatuses: [String: WanHostStatus] = [:]
    @Published public var isScanning: Bool = false
    @Published public var localNetworkDenied: Bool = false
    @Published public var localIPv6: String = ""
    @Published public var coverRevision: Int = 0

    // Live MJPEG Screen Wall Engine
    public let screenWallClient = ScreenWallStreamClient()

    // Navigation & Modals
    @Published public var selectedTab: Int = 0 { didSet { if selectedTab != oldValue { syncScreenWall() } } } // 0:设备 1:屏幕墙 2:直连 3:文件 4:设置
    @Published public var detailHost: HostEndpoint? = nil
    @Published public var activeStreamTarget: HostEndpoint? = nil { didSet { syncScreenWall() } }
    @Published public var pendingStreamTarget: HostEndpoint? = nil
    @Published public var selectedTransferHost: HostEndpoint? = nil
    @Published public var transferLogs: [TransferLogEntry] = []
    @Published public var appIsActive: Bool = true { didSet { if appIsActive != oldValue { syncScreenWall() } } }

    // Native Phone Resolution (Landscape) & exact physical screen aspect ratio
    public let phoneNativeW: Int
    public let phoneNativeH: Int
    public let phoneAspect: Double

    // Android-Parity Preferences (exact semantics)
    @Published public var qualityLevel: Int { didSet { UserDefaults.standard.set(qualityLevel, forKey: "nl_quality_level") } }
    @Published public var streamFps: Int { didSet { UserDefaults.standard.set(streamFps, forKey: "nl_stream_fps") } }
    @Published public var vddLockMode: Int { didSet { UserDefaults.standard.set(vddLockMode, forKey: "nl_vdd_lock_mode") } } // 0=自动等比4K, 1=手机原生, 2=自定义
    @Published public var customVddWidth: Int { didSet { UserDefaults.standard.set(customVddWidth, forKey: "nl_custom_vdd_w") } }
    @Published public var customVddHeight: Int { didSet { UserDefaults.standard.set(customVddHeight, forKey: "nl_custom_vdd_h") } }
    @Published public var preferredHostDpiScale: Int { didSet { UserDefaults.standard.set(preferredHostDpiScale, forKey: "nl_pref_host_dpi") } } // 0=自动, 100..250=用户指定缩放
    @Published public var inputMode: TouchControlMode { didSet { UserDefaults.standard.set(inputMode.rawValue, forKey: "nl_input_mode") } }
    @Published public var scaleMode: VideoScaleMode { didSet { UserDefaults.standard.set(scaleMode.rawValue, forKey: "nl_scale_mode") } }
    @Published public var avoidCutout: Bool { didSet { UserDefaults.standard.set(avoidCutout, forKey: "nl_avoid_cutout") } }
    @Published public var toolbarHideMode: ToolbarHideMode { didSet { UserDefaults.standard.set(toolbarHideMode.rawValue, forKey: "nl_toolbar_hide") } }
    @Published public var showMouseButtonsPad: Bool { didSet { UserDefaults.standard.set(showMouseButtonsPad, forKey: "nl_mouse_pad") } }
    @Published public var customBitrateMode: Bool { didSet { UserDefaults.standard.set(customBitrateMode, forKey: "nl_custom_br_mode") } }
    @Published public var customBitrateMbps: Int { didSet { UserDefaults.standard.set(customBitrateMbps, forKey: "nl_custom_br_mbps") } }

    @Published public var preferHevc: Bool { didSet { UserDefaults.standard.set(preferHevc, forKey: "nl_hevc") } }
    @Published public var hdrEnabled: Bool { didSet { UserDefaults.standard.set(hdrEnabled, forKey: "nl_hdr10") } }
    @Published public var trueColor444Enabled: Bool { didSet { UserDefaults.standard.set(trueColor444Enabled, forKey: "nl_truecolor_444") } }
    @Published public var preferredCodec: String { didSet { UserDefaults.standard.set(preferredCodec, forKey: "nl_pref_codec") } }
    @Published public var p2pSmartOpt: Bool { didSet { UserDefaults.standard.set(p2pSmartOpt, forKey: "nl_p2p_smart") } }
    @Published public var autoReconnect: Bool { didSet { UserDefaults.standard.set(autoReconnect, forKey: "nl_auto_reconn") } }
    @Published public var enableAudio: Bool { didSet { UserDefaults.standard.set(enableAudio, forKey: "nl_audio") } }
    @Published public var showHud: Bool { didSet { UserDefaults.standard.set(showHud, forKey: "nl_hud") } }
    @Published public var hapticEnabled: Bool { didSet { UserDefaults.standard.set(hapticEnabled, forKey: "nl_haptic") } }
    @Published public var darkTheme: Bool { didSet { UserDefaults.standard.set(darkTheme, forKey: "nl_dark_theme_v2") } }
    @Published public var uiScaleFactor: Double { didSet { UserDefaults.standard.set(uiScaleFactor, forKey: "nl_ui_scale") } }
    @Published public var appLanguage: String { didSet { UserDefaults.standard.set(appLanguage, forKey: "nl_app_lang") } }

    // Screen Wall Prefs
    @Published public var screenWallEnabled: Bool { didSet { UserDefaults.standard.set(screenWallEnabled, forKey: "nl_wall_enabled"); syncScreenWall() } }
    @Published public var wallPaused: Bool = false { didSet { syncScreenWall() } }
    @Published public var wallLayout: WallLayoutMode { didSet { UserDefaults.standard.set(wallLayout.rawValue, forKey: "nl_wall_layout") } }
    @Published public var wallQuality: WallQualityMode { didSet { UserDefaults.standard.set(wallQuality.rawValue, forKey: "nl_wall_quality"); syncScreenWall() } }
    @Published public var wallFps: Int { didSet { UserDefaults.standard.set(wallFps, forKey: "nl_wall_fps"); syncScreenWall() } }

    // Direct Connect remembered fields
    @Published public var lastTunnelId: String { didSet { UserDefaults.standard.set(lastTunnelId, forKey: "nl_last_tunnel_id") } }
    @Published public var lastAuthCode: String { didSet { UserDefaults.standard.set(lastAuthCode, forKey: "nl_last_auth_code") } }
    @Published public var customRelay: String { didSet { UserDefaults.standard.set(customRelay, forKey: "nl_custom_relay") } }

    // Security & Clipboard Prefs
    @Published public var lockHostOnExit: Bool { didSet { UserDefaults.standard.set(lockHostOnExit, forKey: "nl_lock_exit") } }
    @Published public var muteHostDuringStream: Bool { didSet { UserDefaults.standard.set(muteHostDuringStream, forKey: "nl_mute_host") } }
    @Published public var restoreHostAudioOnExit: Bool { didSet { UserDefaults.standard.set(restoreHostAudioOnExit, forKey: "nl_restore_audio") } }
    @Published public var clipboardSyncEnabled: Bool { didSet { UserDefaults.standard.set(clipboardSyncEnabled, forKey: "nl_clip_sync") } }

    // External Hardware Peripheral Prefs (Bluetooth / USB-C Mice, Keyboards, Gamepads)
    @Published public var extPeripheralsEnabled: Bool { didSet { UserDefaults.standard.set(extPeripheralsEnabled, forKey: "nl_ext_periph") } }
    @Published public var extGamepadEnabled: Bool { didSet { UserDefaults.standard.set(extGamepadEnabled, forKey: "nl_ext_gamepad") } }
    @Published public var extMouseRelativeMode: Bool { didSet { UserDefaults.standard.set(extMouseRelativeMode, forKey: "nl_ext_mouse_rel") } }

    // Trackpad Engine Config
    @Published public var trackpadConfig: TrackpadConfig { didSet { saveTrackpadConfig() } }

    // Virtual Controls & Studio Persistence
    @Published public var userSchemes: [KeymapScheme] = []
    @Published public var activeSchemeId: String { didSet { UserDefaults.standard.set(activeSchemeId, forKey: "nl_active_keymap_id") } }
    @Published public var virtualButtonsEnabled: Bool { didSet { UserDefaults.standard.set(virtualButtonsEnabled, forKey: "nl_vbtn_enabled") } }
    @Published public var globalButtonScale: Double { didSet { UserDefaults.standard.set(globalButtonScale, forKey: "nl_vbtn_scale") } }
    @Published public var globalButtonAlpha: Double { didSet { UserDefaults.standard.set(globalButtonAlpha, forKey: "nl_vbtn_alpha") } }
    @Published public var cameraSensitivity: Double { didSet { UserDefaults.standard.set(cameraSensitivity, forKey: "nl_cam_sens") } }
    @Published public var snapToGrid: Bool { didSet { UserDefaults.standard.set(snapToGrid, forKey: "nl_snap_grid") } }

    private let presenceMonitor = WanPresenceMonitor()
    private let savedHostsKey = "nl_saved_hosts_v2"
    private let userSchemesKey = "nl_user_keymaps_v2"
    private let trackpadKey = "nl_trackpad_cfg_v1"

    public init() {
        let ud = UserDefaults.standard
        let native = AppConstants.detectPhoneLandscapeResolution()
        self.phoneNativeW = native.width
        self.phoneNativeH = native.height
        self.phoneAspect = AppConstants.detectPhoneRawAspect()
        let def4k = AppConstants.computeAspectMatchedResolution(aspect: self.phoneAspect, maxW: 3840, maxH: 2160)

        self.qualityLevel = ud.object(forKey: "nl_quality_level") as? Int ?? 0
        self.streamFps = max(30, min(120, ud.object(forKey: "nl_stream_fps") as? Int ?? 120))
        self.vddLockMode = max(0, min(2, ud.object(forKey: "nl_vdd_lock_mode") as? Int ?? 0))
        self.customVddWidth = AppConstants.align8Width(ud.object(forKey: "nl_custom_vdd_w") as? Int ?? def4k.width)
        self.customVddHeight = AppConstants.align8Height(ud.object(forKey: "nl_custom_vdd_h") as? Int ?? def4k.height)
        let savedDpi = ud.object(forKey: "nl_pref_host_dpi") as? Int ?? 0
        self.preferredHostDpiScale = (savedDpi >= 100 && savedDpi <= 250) ? savedDpi : 0
        self.inputMode = TouchControlMode(rawValue: ud.object(forKey: "nl_input_mode") as? Int ?? 1) ?? .trackpad
        self.scaleMode = VideoScaleMode(rawValue: ud.object(forKey: "nl_scale_mode") as? Int ?? 0) ?? .stretchFill
        self.avoidCutout = ud.object(forKey: "nl_avoid_cutout") as? Bool ?? false
        self.toolbarHideMode = ToolbarHideMode(rawValue: ud.object(forKey: "nl_toolbar_hide") as? Int ?? 1) ?? .fade3s
        self.showMouseButtonsPad = ud.object(forKey: "nl_mouse_pad") as? Bool ?? false
        self.customBitrateMode = ud.object(forKey: "nl_custom_br_mode") as? Bool ?? false
        self.customBitrateMbps = ud.object(forKey: "nl_custom_br_mbps") as? Int ?? 35

        self.preferHevc = ud.object(forKey: "nl_hevc") as? Bool ?? true
        self.hdrEnabled = ud.object(forKey: "nl_hdr10") as? Bool ?? false
        self.trueColor444Enabled = ud.object(forKey: "nl_truecolor_444") as? Bool ?? false
        self.preferredCodec = ud.string(forKey: "nl_pref_codec") ?? "auto"
        self.p2pSmartOpt = ud.object(forKey: "nl_p2p_smart") as? Bool ?? true
        self.autoReconnect = ud.object(forKey: "nl_auto_reconn") as? Bool ?? true
        self.enableAudio = ud.object(forKey: "nl_audio") as? Bool ?? true
        self.showHud = ud.object(forKey: "nl_hud") as? Bool ?? true
        self.hapticEnabled = ud.object(forKey: "nl_haptic") as? Bool ?? true
        self.darkTheme = ud.object(forKey: "nl_dark_theme_v2") as? Bool ?? false
        self.uiScaleFactor = ud.object(forKey: "nl_ui_scale") as? Double ?? 1.0
        self.appLanguage = ud.string(forKey: "nl_app_lang") ?? "auto"

        self.screenWallEnabled = ud.object(forKey: "nl_wall_enabled") as? Bool ?? true
        self.wallLayout = WallLayoutMode(rawValue: ud.string(forKey: "nl_wall_layout") ?? "") ?? .grid2
        self.wallQuality = WallQualityMode(rawValue: ud.string(forKey: "nl_wall_quality") ?? "") ?? .standard
        self.wallFps = ud.object(forKey: "nl_wall_fps") as? Int ?? 30

        self.lastTunnelId = ud.string(forKey: "nl_last_tunnel_id") ?? ""
        self.lastAuthCode = ud.string(forKey: "nl_last_auth_code") ?? ""
        self.customRelay = ud.string(forKey: "nl_custom_relay") ?? ""

        self.lockHostOnExit = ud.object(forKey: "nl_lock_exit") as? Bool ?? false
        self.muteHostDuringStream = ud.object(forKey: "nl_mute_host") as? Bool ?? false
        self.restoreHostAudioOnExit = ud.object(forKey: "nl_restore_audio") as? Bool ?? true
        self.clipboardSyncEnabled = ud.object(forKey: "nl_clip_sync") as? Bool ?? true
        self.extPeripheralsEnabled = ud.object(forKey: "nl_ext_periph") as? Bool ?? true
        self.extGamepadEnabled = ud.object(forKey: "nl_ext_gamepad") as? Bool ?? true
        self.extMouseRelativeMode = ud.object(forKey: "nl_ext_mouse_rel") as? Bool ?? false

        if let td = ud.data(forKey: "nl_trackpad_cfg_v1"), let tc = try? JSONDecoder().decode(TrackpadConfig.self, from: td) {
            self.trackpadConfig = tc
        } else {
            self.trackpadConfig = TrackpadConfig()
        }

        self.activeSchemeId = ud.string(forKey: "nl_active_keymap_id") ?? "my_off_genshin"
        self.virtualButtonsEnabled = ud.object(forKey: "nl_vbtn_enabled") as? Bool ?? false
        self.globalButtonScale = ud.object(forKey: "nl_vbtn_scale") as? Double ?? 1.0
        self.globalButtonAlpha = ud.object(forKey: "nl_vbtn_alpha") as? Double ?? 0.78
        self.cameraSensitivity = ud.object(forKey: "nl_cam_sens") as? Double ?? 1.5
        self.snapToGrid = ud.object(forKey: "nl_snap_grid") as? Bool ?? false

        HostApiClient.captureDeviceName()
        loadSavedHosts()
        loadUserSchemes()
        refreshNetworkInfo()
        startPresenceMonitor()
    }

    public func resolvedLockedVirtualDisplay() -> (width: Int, height: Int) {
        if vddLockMode == 2 && customVddWidth >= 640 && customVddHeight >= 360 {
            return (AppConstants.align8Width(customVddWidth), AppConstants.align8Height(customVddHeight))
        }
        if vddLockMode == 1 {
            return (phoneNativeW, phoneNativeH)
        }
        return AppConstants.computeAspectMatchedResolution(aspect: phoneAspect, maxW: 3840, maxH: 2160)
    }

    public var activeDisplayAspect: Double {
        if vddLockMode == 2 && customVddWidth >= 640 && customVddHeight >= 360 {
            return Double(customVddWidth) / Double(customVddHeight)
        }
        return phoneAspect
    }

    public var qualityPresets: [QualityPreset] {
        QualityPreset.all(aspect: activeDisplayAspect)
    }

    public var activePreset: QualityPreset {
        QualityPreset.forIndex(qualityLevel, aspect: activeDisplayAspect)
    }

    public var activeScheme: KeymapScheme {
        if let found = userSchemes.first(where: { $0.id == activeSchemeId }) { return found }
        if let first = userSchemes.first { return first }
        return OfficialKeymapPresets.all()[0]
    }

    public var onlineHosts: [HostEndpoint] {
        var result: [HostEndpoint] = []
        var seen = Set<String>()

        for var lan in lanHosts {
            let cleanId = lan.deviceId.filter(\.isNumber)
            if let saved = savedHosts.first(where: { $0.stableKey == lan.stableKey }) {
                if lan.auth.isEmpty { lan.auth = saved.auth }
                if lan.macAddress.isEmpty { lan.macAddress = saved.macAddress }
                if lan.relayToken.isEmpty { lan.relayToken = saved.relayToken }
                if lan.customRelay.isEmpty { lan.customRelay = saved.customRelay }
                lan.pinned = saved.pinned
                lan.lastConnectedMs = max(lan.lastConnectedMs, saved.lastConnectedMs)
                if !saved.hostName.isEmpty && !saved.hostName.hasPrefix("电脑 ") {
                    lan.hostName = saved.hostName
                }
            }
            if lan.auth.isEmpty, !cleanId.isEmpty, let cached = UserDefaults.standard.string(forKey: "auth_\(cleanId)") {
                lan.auth = cached
            }
            lan.isOnline = true
            if let st = wanStatuses[cleanId], st.locked {
                lan.isLocked = true
                lan.liveRouteTag = "局域网 · 锁屏中"
            } else {
                lan.liveRouteTag = "局域网"
            }
            if seen.insert(lan.stableKey).inserted {
                result.append(lan)
            }
        }

        for saved in savedHosts {
            guard !seen.contains(saved.stableKey) else { continue }
            let cleanId = saved.deviceId.filter(\.isNumber)
            if let st = wanStatuses[cleanId] {
                var copy = saved
                if !st.hostName.isEmpty { copy.hostName = st.hostName }
                if !st.lanIp.isEmpty { copy.lanIp = st.lanIp }
                if !st.publicIpv6.isEmpty { copy.publicIpv6 = st.publicIpv6 }
                if copy.auth.isEmpty, let cached = UserDefaults.standard.string(forKey: "auth_\(cleanId)") {
                    copy.auth = cached
                }
                copy.udpPort = st.udpPort
                copy.isOnline = true
                copy.isP2p = true
                copy.isLocked = st.locked
                copy.liveLatencyMs = st.rttMs
                copy.liveRouteTag = st.locked ? "异地在线 · 锁屏中" : (!copy.publicIpv6.isEmpty ? "异地在线 · IPv6" : "异地在线")
                if seen.insert(copy.stableKey).inserted {
                    result.append(copy)
                }
            }
        }
        return result.sorted { a, b in
            if a.pinned != b.pinned { return a.pinned }
            return a.lastConnectedMs > b.lastConnectedMs
        }
    }

    public var offlineHosts: [HostEndpoint] {
        let onKeys = Set(onlineHosts.map(\.stableKey))
        return savedHosts.filter { !onKeys.contains($0.stableKey) }
    }

    public func syncScreenWall() {
        guard appIsActive, activeStreamTarget == nil else {
            screenWallClient.stopAll()
            return
        }
        let shouldStream = (selectedTab == 0 && screenWallEnabled) || (selectedTab == 1 && !wallPaused)
        if shouldStream && !onlineHosts.isEmpty {
            screenWallClient.syncFeeds(endpoints: onlineHosts, quality: wallQuality, fps: wallFps)
        } else {
            screenWallClient.stopAll()
        }
    }

    public func retryScreenWall() {
        guard appIsActive, activeStreamTarget == nil else { return }
        wallPaused = false
        if !onlineHosts.isEmpty {
            screenWallClient.forceRetryAll(endpoints: onlineHosts, quality: wallQuality, fps: wallFps)
        }
    }

    public func refreshNetworkInfo() {
        DispatchQueue.global(qos: .utility).async { [weak self] in
            let v6 = PosixUdpSocket.detectActiveGlobalIPv6()
            DispatchQueue.main.async {
                self?.localIPv6 = v6
            }
        }
    }

    /// Privacy-first online refresh: ONLY probes already-paired savedHosts (via authenticated LAN ping
    /// + encrypted MQTT presence). NEVER scans or auto-pairs unknown LAN computers!
    public func scanLan() async {
        guard !isScanning else { return }
        isScanning = true
        refreshNetworkInfo()

        // Hydrate cached auth tokens for already-paired saved hosts
        let pairedHosts: [HostEndpoint] = savedHosts.map { ep in
            var copy = ep
            let cleanId = copy.deviceId.filter(\.isNumber)
            if copy.auth.isEmpty, !cleanId.isEmpty, let cached = UserDefaults.standard.string(forKey: "auth_\(cleanId)") {
                copy.auth = cached
            }
            return copy
        }

        let result = await LanScanner.probePairedHosts(savedHosts: pairedHosts, timeoutMs: 1100)
        self.lanHosts = result.hosts
        self.localNetworkDenied = result.localNetworkDenied
        self.isScanning = false

        for ep in result.hosts {
            Task { await HostApiClient.sendHeartbeat(to: ep, auth: ep.auth) }
        }
        if !pairedHosts.isEmpty { startPresenceMonitor() }
        if selectedTransferHost == nil {
            selectedTransferHost = onlineHosts.first ?? savedHosts.first
        }
        syncScreenWall()
    }

    public func rescanLanIfNeededOnActive() async {
        if !savedHosts.isEmpty && (lanHosts.isEmpty || localNetworkDenied) && !isScanning {
            await scanLan()
        }
    }

    public func startPresenceMonitor() {
        presenceMonitor.start(hosts: savedHosts) { [weak self] statuses in
            self?.wanStatuses = statuses
            self?.syncScreenWall()
        }
    }

    public func upsertSavedHost(_ incoming: HostEndpoint, updateTimestamp: Bool = true, restartPresence: Bool = true) {
        let cleanId = incoming.deviceId.filter(\.isNumber)
        if !cleanId.isEmpty && !incoming.auth.isEmpty {
            UserDefaults.standard.set(incoming.auth, forKey: "auth_\(cleanId)")
        }
        if let idx = savedHosts.firstIndex(where: { $0.stableKey == incoming.stableKey }) {
            var cur = savedHosts[idx]
            if !incoming.hostName.isEmpty && !incoming.hostName.hasPrefix("远程电脑") && !incoming.hostName.hasPrefix("电脑 ") {
                cur.hostName = incoming.hostName
            }
            if !incoming.lanIp.isEmpty { cur.lanIp = incoming.lanIp }
            if !incoming.publicIpv6.isEmpty { cur.publicIpv6 = incoming.publicIpv6 }
            if !incoming.deviceId.isEmpty { cur.deviceId = incoming.deviceId }
            if !incoming.macAddress.isEmpty { cur.macAddress = incoming.macAddress }
            if !incoming.auth.isEmpty { cur.auth = incoming.auth }
            if !incoming.customRelay.isEmpty { cur.customRelay = incoming.customRelay }
            if !incoming.relayToken.isEmpty { cur.relayToken = incoming.relayToken }
            cur.coordPort = incoming.coordPort > 0 ? incoming.coordPort : cur.coordPort
            cur.udpPort = incoming.udpPort > 0 ? incoming.udpPort : cur.udpPort
            if updateTimestamp { cur.lastConnectedMs = UltraLinkProtocol.nowEpochMs() }
            savedHosts[idx] = cur
        } else {
            var copy = incoming
            if updateTimestamp { copy.lastConnectedMs = UltraLinkProtocol.nowEpochMs() }
            savedHosts.insert(copy, at: 0)
        }
        savedHosts.sort { a, b in
            if a.pinned != b.pinned { return a.pinned }
            return a.lastConnectedMs > b.lastConnectedMs
        }
        if savedHosts.count > 12 { savedHosts = Array(savedHosts.prefix(12)) }
        saveSavedHosts()
        if restartPresence { startPresenceMonitor() }
    }

    public func togglePin(_ ep: HostEndpoint) {
        if let idx = savedHosts.firstIndex(where: { $0.stableKey == ep.stableKey }) {
            savedHosts[idx].pinned.toggle()
            saveSavedHosts()
        }
    }

    public func updateHostAliasAndMac(_ ep: HostEndpoint, name: String, mac: String) {
        let trimmedName = name.trimmingCharacters(in: .whitespaces)
        let trimmedMac = mac.trimmingCharacters(in: .whitespaces)
        var copy = ep
        if !trimmedName.isEmpty { copy.hostName = trimmedName }
        copy.macAddress = trimmedMac
        if let idx = savedHosts.firstIndex(where: { $0.stableKey == ep.stableKey }) {
            if !trimmedName.isEmpty { savedHosts[idx].hostName = trimmedName }
            savedHosts[idx].macAddress = trimmedMac
            copy = savedHosts[idx]
            saveSavedHosts()
        } else {
            upsertSavedHost(copy, updateTimestamp: false)
        }
        if detailHost?.stableKey == ep.stableKey { detailHost = copy }
    }

    public func updateHostAuth(_ ep: HostEndpoint, newAuth: String) {
        let trimmedAuth = newAuth.trimmingCharacters(in: .whitespaces)
        let cleanId = ep.deviceId.filter(\.isNumber)
        if !cleanId.isEmpty {
            if trimmedAuth.isEmpty {
                UserDefaults.standard.removeObject(forKey: "auth_\(cleanId)")
            } else {
                UserDefaults.standard.set(trimmedAuth, forKey: "auth_\(cleanId)")
            }
        }
        var copy = ep
        copy.auth = trimmedAuth
        if let idx = savedHosts.firstIndex(where: { $0.stableKey == ep.stableKey }) {
            savedHosts[idx].auth = trimmedAuth
            copy = savedHosts[idx]
            saveSavedHosts()
        } else {
            upsertSavedHost(copy, updateTimestamp: false)
        }
        for i in lanHosts.indices where lanHosts[i].stableKey == ep.stableKey {
            lanHosts[i].auth = trimmedAuth
        }
        if detailHost?.stableKey == ep.stableKey { detailHost = copy }
        syncScreenWall()
    }

    public func removeSavedHost(_ ep: HostEndpoint) {
        let key = ep.stableKey
        savedHosts.removeAll { $0.stableKey == key }
        lanHosts.removeAll { $0.stableKey == key }
        let cleanId = ep.deviceId.filter(\.isNumber)
        if !cleanId.isEmpty {
            UserDefaults.standard.removeObject(forKey: "auth_\(cleanId)")
        }
        if detailHost?.stableKey == key { detailHost = nil }
        if selectedTransferHost?.stableKey == key {
            selectedTransferHost = onlineHosts.first ?? savedHosts.first
        }
        saveSavedHosts()
        startPresenceMonitor()
        syncScreenWall()
    }

    public func connect(to ep: HostEndpoint) {
        var resolved = ep
        let cleanId = resolved.deviceId.filter(\.isNumber)
        if resolved.auth.isEmpty, !cleanId.isEmpty, let cached = UserDefaults.standard.string(forKey: "auth_\(cleanId)") {
            resolved.auth = cached
        }
        upsertSavedHost(resolved, updateTimestamp: true)
        selectedTransferHost = resolved
        screenWallClient.stopAll()
        Task { await HostApiClient.sendHeartbeat(to: resolved, auth: resolved.auth) }
        if detailHost != nil {
            pendingStreamTarget = resolved
            detailHost = nil
        } else {
            activeStreamTarget = resolved
        }
    }

    public func flushPendingStreamTargetIfNeeded() {
        guard let pending = pendingStreamTarget, detailHost == nil else { return }
        pendingStreamTarget = nil
        Task { @MainActor [weak self] in
            self?.activeStreamTarget = pending
        }
    }

    public func appendTransferLog(_ message: String) {
        let f = DateFormatter()
        f.dateFormat = "HH:mm:ss"
        transferLogs.insert(TransferLogEntry(text: "[\(f.string(from: Date()))] \(message)"), at: 0)
        if transferLogs.count > 8 { transferLogs = Array(transferLogs.prefix(8)) }
    }

    // MARK: - Virtual Keymap Scheme Management (1:1 with Android VirtualButtonConfig)

    public func applyOfficialScheme(_ official: KeymapScheme) -> KeymapScheme {
        let myId = "my_\(official.id)"
        if let existing = userSchemes.first(where: { $0.id == myId }) {
            activeSchemeId = existing.id
            virtualButtonsEnabled = true
            return existing
        }
        var copy = official
        copy.id = myId
        copy.official = false
        userSchemes.insert(copy, at: 0)
        activeSchemeId = copy.id
        virtualButtonsEnabled = true
        saveUserSchemes()
        return copy
    }

    public func updateScheme(_ scheme: KeymapScheme) {
        if let idx = userSchemes.firstIndex(where: { $0.id == scheme.id }) {
            userSchemes[idx] = scheme
        } else {
            userSchemes.insert(scheme, at: 0)
        }
        saveUserSchemes()
    }

    public func createBlankScheme(name: String) -> KeymapScheme {
        let scheme = KeymapScheme(
            id: "custom_\(UUID().uuidString.prefix(8))",
            name: name.isEmpty ? "自定义方案" : name,
            category: "自定义",
            subtitle: "用户自定义布局",
            official: false,
            cam3d: Cam3dConfig(),
            items: []
        )
        userSchemes.insert(scheme, at: 0)
        activeSchemeId = scheme.id
        virtualButtonsEnabled = true
        saveUserSchemes()
        return scheme
    }

    public func duplicateScheme(_ source: KeymapScheme) -> KeymapScheme {
        var copy = source
        copy.id = "dup_\(UUID().uuidString.prefix(8))"
        copy.name = "\(source.name) 副本"
        copy.official = false
        userSchemes.insert(copy, at: 0)
        saveUserSchemes()
        return copy
    }

    public func deleteScheme(id: String) {
        userSchemes.removeAll { $0.id == id }
        if userSchemes.isEmpty {
            userSchemes = OfficialKeymapPresets.defaultUserSeed()
        }
        if activeSchemeId == id {
            activeSchemeId = userSchemes[0].id
        }
        saveUserSchemes()
    }

    public func importShareCode(_ raw: String) -> KeymapScheme? {
        guard let decoded = ShareCodeCodec.importCode(raw) else { return nil }
        userSchemes.insert(decoded, at: 0)
        activeSchemeId = decoded.id
        virtualButtonsEnabled = true
        saveUserSchemes()
        return decoded
    }

    // MARK: - Persistence

    private func loadSavedHosts() {
        guard let data = UserDefaults.standard.data(forKey: savedHostsKey),
              let decoded = try? JSONDecoder().decode([HostEndpoint].self, from: data) else { return }
        savedHosts = decoded
    }

    private func saveSavedHosts() {
        if let data = try? JSONEncoder().encode(savedHosts) {
            UserDefaults.standard.set(data, forKey: savedHostsKey)
        }
    }

    private func loadUserSchemes() {
        if let data = UserDefaults.standard.data(forKey: userSchemesKey),
           let decoded = try? JSONDecoder().decode([KeymapScheme].self, from: data),
           !decoded.isEmpty {
            userSchemes = decoded
        } else {
            userSchemes = OfficialKeymapPresets.defaultUserSeed()
            saveUserSchemes()
        }
    }

    private func saveUserSchemes() {
        if let data = try? JSONEncoder().encode(userSchemes) {
            UserDefaults.standard.set(data, forKey: userSchemesKey)
        }
    }

    private func saveTrackpadConfig() {
        if let data = try? JSONEncoder().encode(trackpadConfig) {
            UserDefaults.standard.set(data, forKey: trackpadKey)
        }
    }
}

@main
struct NovaLinkApp: App {
    @UIApplicationDelegateAdaptor(NovaAppDelegate.self) var appDelegate
    @StateObject private var store = AppStore()

    private var resolvedDynamicType: DynamicTypeSize {
        if store.uiScaleFactor <= 0.93 { return .small }
        if store.uiScaleFactor >= 1.18 { return .xxLarge }
        if store.uiScaleFactor >= 1.08 { return .xLarge }
        return .large
    }

    private var resolvedLocale: Locale {
        switch store.appLanguage {
        case "zh-CN": return Locale(identifier: "zh-Hans")
        case "zh-TW": return Locale(identifier: "zh-Hant")
        case "en": return Locale(identifier: "en")
        case "ja": return Locale(identifier: "ja")
        default: return Locale.autoupdatingCurrent
        }
    }

    var body: some Scene {
        WindowGroup {
            MainTabView()
                .environmentObject(store)
                .preferredColorScheme(store.darkTheme ? .dark : .light)
                .dynamicTypeSize(resolvedDynamicType)
                .environment(\.locale, resolvedLocale)
                .onOpenURL { url in
                    if let ep = HostEndpoint.parseQrOrUrl(url.absoluteString) {
                        store.connect(to: ep)
                    }
                }
        }
    }
}
