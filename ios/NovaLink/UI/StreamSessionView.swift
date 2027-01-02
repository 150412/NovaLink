import SwiftUI
import AVFoundation
import QuartzCore
import UIKit
import Network

/// 1:1 SwiftUI + UIKit port of Android StreamActivity.java:
/// - True Forced-Landscape Edge-to-Edge Fullscreen (OrientationManager + HomeIndicator/StatusBar hide + Cutout toggle)
/// - Exact phone native aspect-ratio `/api/v1/prepare-display` & SCALE_STRETCH_FILL (zero black bars!)
/// - 40pt Draggable Floating Orb + Edge Handle + 58pt Right Quick Dock Rail + 7-Page Obsidian Titanium Control Drawer
/// - Hidden Native UIKeyInput Chinese/English IME + 16 Windows System Shortcuts + Clipboard Sync + Remote Screenshot
/// - Pure UIKit Multi-Touch VirtualControlsUIView + Full WindowsTrackpadEngine + Pro 3D Camera + M7KR Auto-Hide
/// - NWPathMonitor Live Wi-Fi <-> 5G Handover & Auto-Reconnect
public struct StreamSessionView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var orientationManager = OrientationManager.shared
    @ObservedObject private var peripherals = PeripheralInputManager.shared
    let endpoint: HostEndpoint

    // Core streaming client & session state
    @State private var client = NativeStreamClient()
    @State private var displayLayerRef: AVSampleBufferDisplayLayer? = nil
    @State private var metalLayerRef: CAMetalLayer? = nil
    @State private var statusText: String = "正在建立 UltraLink v8 极速直连..."
    @State private var isConnected: Bool = false
    @State private var errorMessage: String? = nil
    @State private var stats = NativeStreamClient.Stats()
    @State private var hostWidth: Int = 2560
    @State private var hostHeight: Int = 1440
    @State private var monitorWidth: Int = 0
    @State private var monitorHeight: Int = 0
    @State private var currentFps: Int = 120
    @State private var pcDisplayName: String = "虚拟屏 (自动适配)"
    @State private var sessionStartTime = Date()
    @State private var elapsedClockText = "00:00:00"
    @State private var displayPreparedOnce = false
    @State private var releaseDisplaySent = false
    @State private var negotiatedChroma444 = false
    @State private var reconnectAttempts = 0
    @State private var reconnectWork: DispatchWorkItem? = nil
    @State private var restartWork: DispatchWorkItem? = nil

    // Display reconfig staging (Page 1)
    @State private var hostDpiScale: Int = 100
    @State private var customVddWText: String = "3840"
    @State private var customVddHText: String = "1768"
    @State private var displayConfigDirty: Bool = false

    // Chrome & 7-Page Drawer state + Image 4 Dynamic Island Drop-Down
    @State private var panelOpen: Bool = false
    @State private var islandPanelOpen: Bool = false
    @State private var deviceBatteryPct: Int = 100
    @State private var panelPage: Int = 0 // 0:Main 1:Display 2:Security 3:Peripherals 4:More 5:Shortcuts 6:Trackpad
    @State private var dockCollapsed: Bool = false
    @State private var orbDimmed: Bool = false
    @State private var autoHideWork: DispatchWorkItem? = nil

    // Security / Privacy / Audio / Mouse Pad / Keyboard
    @State private var privacyBlackScreen: Bool = false
    @State private var keyboardTriggerCount: Int = 0
    @State private var mousePadOffset: CGSize = .zero
    @State private var mousePadDragStart: CGSize = .zero
    @State private var rightClickModeOverride: Bool = false
    @State private var magnifierState: (active: Bool, nx: CGFloat, ny: CGFloat) = (false, 0.5, 0.5)

    // Gesture & Toast Pills
    @State private var gestureHudText: String? = nil
    @State private var toastMsg: String? = nil

    // Virtual Controls & Visual Studio Editor state
    @State private var editingScheme: KeymapScheme = OfficialKeymapPresets.all()[0]
    @State private var editSnapshot: [ControlItem] = []
    @State private var editMode: Bool = false
    @State private var editorTopBarCollapsed: Bool = false
    @State private var isDraggingControl: Bool = false
    @State private var selectedControlId: String? = nil
    @State private var hostCursorVisible: Bool = false
    @State private var cursorUnlockedDebounced: Bool = false
    @State private var isCam3dDragging: Bool = false
    @State private var cursorVisWork: DispatchWorkItem? = nil
    @State private var autoHiddenByCursor: Bool = false

    // Studio Modals
    @State private var showSchemeModal = false
    @State private var showKeyPicker = false
    @State private var showComboBuilder = false
    @State private var showCam3dSheet = false
    @State private var showPropertyInspector = false
    @State private var macroEditorTarget: ControlItem? = nil
    @State private var confirmPowerAction: (title: String, action: String)? = nil

    // Network Handover & Periodic Timers
    @State private var pathMonitor: NWPathMonitor? = nil
    @State private var lastPathSignature: String = ""
    @State private var handoverWork: DispatchWorkItem? = nil
    @State private var lastClipboardSeq: Int64 = -1
    @State private var handledGracefulExit: Bool = false
    @State private var activeAuthToken: String = ""
    private let clockTimer = Timer.publish(every: 1.0, on: .main, in: .common).autoconnect()
    private let clipTimer = Timer.publish(every: 12.0, on: .main, in: .common).autoconnect()

    public init(endpoint: HostEndpoint) {
        self.endpoint = endpoint
    }

    private var is3dCursorUnlocked: Bool {
        let is3d = store.virtualButtonsEnabled && editingScheme.cam3d.enabled && !editMode
        return is3d && cursorUnlockedDebounced && editingScheme.cam3d.autoHideKeys
    }

    public var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black.ignoresSafeArea()
                StreamSystemChromeController().frame(width: 0, height: 0)

                // Hidden Native UIKeyInput (iOS Chinese/English/Emoji IME directly into Windows!)
                HiddenImeInputRepresentable(
                    triggerCount: keyboardTriggerCount,
                    onText: { txt in client.sendUnicodeText(txt) },
                    onBackspace: { client.sendShortcut(vk: 0x08, modifiers: 0) },
                    onEnter: { client.sendShortcut(vk: 0x0D, modifiers: 0) }
                )
                .frame(width: 1, height: 1)
                .opacity(0.01)

                // 1. Hardware 120Hz Fullscreen Video Surface + Trackpad / Multi-Touch / 3D Camera Canvas
                StreamVideoCanvasRepresentable(
                    client: client,
                    inputMode: store.inputMode,
                    scaleMode: store.scaleMode,
                    hostWidth: hostWidth,
                    hostHeight: hostHeight,
                    monitorWidth: monitorWidth,
                    monitorHeight: monitorHeight,
                    trackpadConfig: store.trackpadConfig,
                    hapticEnabled: store.hapticEnabled,
                    cam3dConfig: editingScheme.cam3d,
                    virtualKeysActive: store.virtualButtonsEnabled && !editMode,
                    cursorUnlocked: is3dCursorUnlocked,
                    rightClickOverride: rightClickModeOverride,
                    magnifierState: magnifierState,
                    onCam3dDragStateChanged: { dragging in isCam3dDragging = dragging },
                    onGestureFeedback: { showGestureHud($0) },
                    trueColor444Active: negotiatedChroma444,
                    onLayerReady: { layer, mLayer in
                        if displayLayerRef == nil {
                            displayLayerRef = layer
                            metalLayerRef = mLayer
                            launchStream(layer: layer, isHandover: false)
                        }
                    }
                )
                .modifier(CutoutSafeModifier(avoidCutout: store.avoidCutout))

                // 2. Pure UIKit Multi-Touch Virtual Controls Overlay
                if isConnected && (store.virtualButtonsEnabled || editMode) {
                    VirtualControlsRepresentable(
                        client: client,
                        scheme: $editingScheme,
                        editMode: editMode,
                        selectedItemId: $selectedControlId,
                        globalScale: store.globalButtonScale,
                        globalAlpha: store.globalButtonAlpha,
                        cameraSensitivity: store.cameraSensitivity,
                        snapToGrid: store.snapToGrid,
                        hapticEnabled: store.hapticEnabled,
                        autoHiddenByCursor: autoHiddenByCursor,
                        onDragStateChanged: { dragging in isDraggingControl = dragging },
                        onRequestKeyboard: { keyboardTriggerCount += 1 },
                        onRightClickModeChanged: { active in
                            rightClickModeOverride = active
                            showToast(active ? "右键点击模式：已开启" : "右键点击模式：已关闭")
                        },
                        onMagnifierChanged: { active, nx, ny in
                            magnifierState = (active, nx, ny)
                        },
                        onScreenTapRequest: { xPct, yPct, rightBtn, down in
                            let tx = Int16(clamping: Int(round(xPct * CGFloat(hostWidth))))
                            let ty = Int16(clamping: Int(round(yPct * CGFloat(hostHeight))))
                            if down {
                                client.sendMousePosition(x: tx, y: ty, refW: Int16(clamping: hostWidth), refH: Int16(clamping: hostHeight), reliable: true)
                            }
                            client.sendMouseButton(down: down, button: rightBtn ? 3 : 1)
                        }
                    )
                    .ignoresSafeArea()
                }

                // 3. Image 4 Replica: Subtle Top Status Strips + Frosted Dynamic Island + Notched Drop-Down Panel
                if isConnected && !editMode {
                    dynamicIslandTopOverlay(geo: geo)
                        .zIndex(50)
                }

                // 4. Top-Center Trackpad Gesture Feedback Pill
                if let gText = gestureHudText {
                    VStack {
                        Text(gText)
                            .font(.system(size: 12.2, weight: .bold))
                            .foregroundColor(.white)
                            .padding(.horizontal, 15)
                            .padding(.vertical, 7)
                            .liquidGlassCapsule(forceDark: true, tint: NovaTheme.champagneGold.opacity(0.24))
                            .padding(.top, 12)
                        Spacer()
                    }
                    .allowsHitTesting(false)
                    .transition(.opacity.combined(with: .scale(scale: 0.92)))
                }

                // 5. Draggable Floating Mouse Buttons Pad (Bottom-Left, safe-area inset so zero clipping!)
                if isConnected && store.showMouseButtonsPad && !editMode {
                    VStack {
                        Spacer()
                        HStack {
                            floatingMouseButtonsPad
                                .offset(mousePadOffset)
                                .padding(.leading, 12)
                                .padding(.bottom, 10)
                            Spacer()
                        }
                    }
                }

                // 6. Edit Mode Pro Top Bar & Floating Bottom Inspector Dock
                if editMode {
                    editModeChromeOverlay
                }

                // 7. Right-Docked Single-Button Property Inspector
                if editMode && showPropertyInspector,
                   let selId = selectedControlId,
                   let idx = editingScheme.items.firstIndex(where: { $0.id == selId }) {
                    ButtonPropertyInspectorView(
                        item: $editingScheme.items[idx],
                        onDuplicate: { duplicateSelectedControl() },
                        onDelete: { deleteSelectedControl() },
                        onOpenMacroEditor: {
                            showPropertyInspector = false
                            macroEditorTarget = editingScheme.items[idx]
                        },
                        onClose: { showPropertyInspector = false }
                    )
                    .transition(.move(edge: .trailing))
                }

                // 8. Pure UIKit Physical-Edge Floating Orb / Handle (kept mounted to preserve docked edge & Y position!)
                FloatingMenuOrbRepresentable(
                    hidden: editMode || panelOpen,
                    collapsed: dockCollapsed,
                    dimmed: orbDimmed,
                    hapticEnabled: store.hapticEnabled,
                    onTap: {
                        dockCollapsed = false
                        openPanel(page: 0)
                    },
                    onDragStarted: {
                        autoHideWork?.cancel()
                        orbDimmed = false
                    },
                    onDragEnded: {
                        scheduleOrbAutoHide()
                    }
                )
                .ignoresSafeArea()
                .zIndex(45)

                if !editMode && panelOpen {
                    Color.black.opacity(0.26)
                        .ignoresSafeArea()
                        .onTapGesture { closePanel() }
                        .zIndex(55)

                    // Strictly inside safe area so Dynamic Island, rounded OLED corners & Home Indicator never clip toolbars!
                    NovaGlassContainer(spacing: 8) {
                        HStack(spacing: 8) {
                            Spacer(minLength: 8)
                            controlPanelContainer
                                .frame(width: min(322, max(226, geo.size.width - 88)))
                                .transition(.move(edge: .trailing).combined(with: .opacity))
                            rightQuickDockRail
                                .frame(width: 64)
                        }
                        .padding(.vertical, 8)
                        .padding(.trailing, 6)
                    }
                    .zIndex(60)
                }

                // 9. Connecting / Error Overlay
                if !isConnected {
                    VStack(spacing: 14) {
                        if let err = errorMessage {
                            Image(systemName: "wifi.exclamationmark").font(.system(size: 36)).foregroundColor(NovaTheme.amber)
                            Text("连接中断").font(.headline).foregroundColor(.white)
                            Text(err).font(.caption).foregroundColor(.white.opacity(0.82)).multilineTextAlignment(.center).padding(.horizontal, 24)
                            HStack(spacing: 12) {
                                if err.contains("本地网络") {
                                    Button("前往系统设置") {
                                        if let url = URL(string: UIApplication.openSettingsURLString) {
                                            UIApplication.shared.open(url)
                                        }
                                    }
                                    .buttonStyle(.borderedProminent)
                                }
                                Button("重新连接") {
                                    errorMessage = nil
                                    if let l = displayLayerRef { launchStream(layer: l, isHandover: false) }
                                }
                                .buttonStyle(.borderedProminent)
                                Button("返回工作台") { exitGracefully(openTransferTab: false) }
                                    .buttonStyle(.bordered)
                                    .tint(.white)
                            }
                        } else {
                            ProgressView().scaleEffect(1.25).tint(NovaTheme.champagneGold)
                            Text(endpoint.displayTitle).font(.headline).foregroundColor(.white)
                            Text(statusText).font(.caption).foregroundColor(.white.opacity(0.82)).multilineTextAlignment(.center).padding(.horizontal, 24)
                            Button("取消连接") { exitGracefully(openTransferTab: false) }
                                .font(.caption.weight(.semibold)).foregroundColor(.white.opacity(0.75)).padding(.top, 4)
                        }
                    }
                    .padding(24)
                    .liquidGlassCard(cornerRadius: 24, forceDark: true, tint: Color(red: 0.04, green: 0.07, blue: 0.14).opacity(0.68))
                }

                // 10. Toast Pill
                if let msg = toastMsg {
                    VStack {
                        Spacer()
                        Text(msg)
                            .font(.caption.weight(.bold))
                            .foregroundColor(.white)
                            .padding(.horizontal, 16)
                            .padding(.vertical, 8.5)
                            .liquidGlassCapsule(forceDark: true, tint: Color.black.opacity(0.62))
                            .padding(.bottom, 16)
                    }
                    .allowsHitTesting(false)
                    .zIndex(80)
                }
            }
            .coordinateSpace(name: "streamRoot")
            .onChange(of: geo.size) { _ in
                mousePadOffset = .zero
                mousePadDragStart = .zero
            }
        }
        .environment(\.colorScheme, .dark)
        .preferredColorScheme(.dark)
        .statusBarHidden(true)
        .persistentSystemOverlays(.hidden)
        .defersSystemGestures(on: .all)
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = true
            UIDevice.current.isBatteryMonitoringEnabled = true
            let bl = UIDevice.current.batteryLevel
            if bl >= 0 { deviceBatteryPct = max(0, min(100, Int(round(bl * 100)))) }
            OrientationManager.shared.lockLandscape()
            editingScheme = store.activeScheme
            sessionStartTime = Date()
            scheduleOrbAutoHide()
            startNetworkHandoverMonitor()
            peripherals.onHotPlugToast = { msg in showToast(msg) }
            peripherals.refreshDevices(announce: false)
        }
        .onDisappear {
            UIApplication.shared.isIdleTimerDisabled = false
            UIDevice.current.isBatteryMonitoringEnabled = false
            peripherals.detachStreamClient()
            stopNetworkHandoverMonitor()
            autoHideWork?.cancel()
            autoHideWork = nil
            handoverWork?.cancel()
            handoverWork = nil
            reconnectWork?.cancel()
            reconnectWork = nil
            restartWork?.cancel()
            restartWork = nil
            cursorVisWork?.cancel()
            cursorVisWork = nil
            if !handledGracefulExit {
                client.stop()
            }
            OrientationManager.shared.lockPortrait()
            store.syncScreenWall()
        }
        .onReceive(clockTimer) { _ in
            guard isConnected else { return }
            let sec = Int(Date().timeIntervalSince(sessionStartTime))
            elapsedClockText = String(format: "%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60)
            let bl = UIDevice.current.batteryLevel
            if bl >= 0 { deviceBatteryPct = max(0, min(100, Int(round(bl * 100)))) }
        }
        .onReceive(clipTimer) { _ in
            guard isConnected && store.clipboardSyncEnabled && !store.virtualButtonsEnabled else { return }
            Task { await pullHostClipboard(silent: true) }
        }
        .sheet(isPresented: $showSchemeModal) {
            VirtualKeySchemeModalView { applied, enterEdit in
                editingScheme = applied
                sync3dCursorProbe()
                if enterEdit { beginEditMode() }
            }
            .environmentObject(store)
        }
        .sheet(isPresented: $showKeyPicker) {
            KeyPickerStudioSheet { item in
                addStaggeredControl(item)
            }
        }
        .sheet(isPresented: $showComboBuilder) {
            ComboBuilderSheet { item in
                addStaggeredControl(item)
            }
        }
        .sheet(isPresented: $showCam3dSheet) {
            Cam3dConfigSheet(cam3d: $editingScheme.cam3d)
                .onDisappear {
                    store.updateScheme(editingScheme)
                    sync3dCursorProbe()
                }
        }
        .sheet(item: $macroEditorTarget) { target in
            MacroBuilderSheet(item: target) { saved in
                if let idx = editingScheme.items.firstIndex(where: { $0.id == saved.id }) {
                    editingScheme.items[idx] = saved
                    store.updateScheme(editingScheme)
                }
            }
        }
        .alert(confirmPowerAction?.title ?? "确认操作", isPresented: Binding(get: { confirmPowerAction != nil }, set: { if !$0 { confirmPowerAction = nil } })) {
            Button("取消", role: .cancel) {}
            Button("确认执行", role: .destructive) {
                if let act = confirmPowerAction?.action {
                    Task { await sendStreamRemoteAction(act) }
                }
            }
        } message: {
            Text("确定要向远程电脑「\(endpoint.displayTitle)」发送此电源指令吗？")
        }
    }

    // MARK: - Image 4 Replica: Subtle Top Status Strips + Dynamic Island + Attached Notched Frosted Drop-Down

    private static func formatResolutionTierLabel(w: Int, h: Int) -> String {
        if w >= 3200 || h >= 1900 { return "4K" }
        if w >= 2200 || h >= 1300 { return "2K" }
        if w >= 1600 || h >= 960 { return "1080P" }
        return "720P"
    }

    @ViewBuilder
    private func dynamicIslandTopOverlay(geo: GeometryProxy) -> some View {
        let resLabel = Self.formatResolutionTierLabel(w: hostWidth, h: hostHeight)
        let shownFps = stats.fps > 0 ? stats.fps : currentFps
        let rtt = max(1, stats.rttMs)
        let codecStr = stats.codec.isEmpty ? "HEVC" : stats.codec.uppercased()
        let mbps = Double(stats.bitrateKbps > 0 ? stats.bitrateKbps : store.activePreset.bitrateKbps) / 1000.0
        let protoTag = stats.routeTag.isEmpty ? "LAN UDP" : stats.routeTag
        let fpsIdx = store.streamFps <= 60 ? 0 : (store.streamFps <= 90 ? 1 : 2)
        let inputIdx = (store.inputMode == .nativeTouch) ? 1 : 0
        let panelW = min(358.0, max(276.0, geo.size.width - 28.0))

        ZStack(alignment: .top) {
            // Backdrop for tapping outside Notched Drop-Down Panel to dismiss
            if islandPanelOpen {
                Color.black.opacity(0.20)
                    .ignoresSafeArea()
                    .onTapGesture {
                        withAnimation(.spring(response: 0.28, dampingFraction: 0.84)) {
                            islandPanelOpen = false
                        }
                    }
            }

            // Top-Left & Top-Right Subtle Status Strips (Image 4 exact!)
            if store.showHud {
                HStack(alignment: .center) {
                    HStack(spacing: 5) {
                        Image(systemName: "sun.max.fill")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundColor(NovaTheme.champagneGoldBright)
                        Text("NovaLink  |  已连接 (主机: \(endpoint.displayTitle))")
                            .font(.system(size: 11.2, weight: .semibold))
                            .foregroundColor(Color.white.opacity(0.92))
                            .lineLimit(1)
                    }
                    .shadow(color: .black.opacity(0.82), radius: 3, x: 0, y: 1)

                    Spacer()

                    HStack(spacing: 8) {
                        HStack(spacing: 3) {
                            Image(systemName: "battery.100")
                                .font(.system(size: 11.5, weight: .semibold))
                            Text("\(deviceBatteryPct)%")
                                .font(.system(size: 10.8, weight: .semibold, design: .monospaced))
                        }
                        HStack(spacing: 3) {
                            Image(systemName: "wifi")
                                .font(.system(size: 11, weight: .semibold))
                            Text("\(rtt) ms")
                                .font(.system(size: 11, weight: .bold, design: .monospaced))
                        }
                    }
                    .foregroundColor(Color.white.opacity(0.92))
                    .shadow(color: .black.opacity(0.82), radius: 3, x: 0, y: 1)
                }
                .padding(.horizontal, 14)
                .padding(.top, 10)
                .allowsHitTesting(false)
            }

            // Top-Center Dynamic Island + Attached Notched Frosted Panel
            VStack(spacing: 2) {
                Button {
                    if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                    withAnimation(.spring(response: 0.32, dampingFraction: 0.78)) {
                        if !islandPanelOpen && panelOpen { closePanel() }
                        islandPanelOpen.toggle()
                    }
                } label: {
                    VStack(spacing: 2) {
                        HStack(spacing: 5) {
                            Image(systemName: "sun.max.fill")
                                .font(.system(size: 12, weight: .bold))
                                .foregroundColor(NovaTheme.champagneGoldBright)
                            Text("NovaLink")
                                .font(.system(size: 13.8, weight: .bold, design: .rounded))
                                .foregroundColor(.white)
                        }
                        HStack(spacing: 5) {
                            Label(resLabel, systemImage: "display")
                                .foregroundColor(NovaTheme.champagneGoldBright)
                            Text("·").foregroundColor(.white.opacity(0.45))
                            Text("\(shownFps)fps")
                                .foregroundColor(NovaTheme.kineticCyan)
                            Text("·").foregroundColor(.white.opacity(0.45))
                            Text("\(rtt)ms")
                                .foregroundColor(Color(red: 0.56, green: 0.84, blue: 1.0))
                            Text("·").foregroundColor(.white.opacity(0.45))
                            Text(codecStr)
                                .foregroundColor(.white.opacity(0.92))
                            if store.hdrEnabled {
                                Text("·").foregroundColor(.white.opacity(0.45))
                                Text("☀ HDR10")
                                    .foregroundColor(NovaTheme.champagneGoldBright)
                            } else if negotiatedChroma444 {
                                Text("·").foregroundColor(.white.opacity(0.45))
                                Text("4:4:4")
                                    .foregroundColor(NovaTheme.kineticCyan)
                            }
                        }
                        .font(.system(size: 9.8, weight: .bold, design: .monospaced))
                        .lineLimit(1)
                    }
                    .padding(.horizontal, 20)
                    .padding(.vertical, 7)
                    .background(
                        Capsule()
                            .fill(
                                LinearGradient(
                                    colors: [Color(red: 0.16, green: 0.18, blue: 0.22).opacity(0.88), Color(red: 0.09, green: 0.11, blue: 0.14).opacity(0.93)],
                                    startPoint: .top,
                                    endPoint: .bottom
                                )
                            )
                            .overlay(
                                Capsule().strokeBorder(Color.white.opacity(0.50), lineWidth: 1.15)
                            )
                    )
                    .shadow(color: Color.black.opacity(0.42), radius: 14, x: 0, y: 4)
                }
                .buttonStyle(WaterDropletButtonStyle())
                .padding(.top, 6)

                // Attached Notched Frosted Glass Drop-Down Panel ("画质与流控设置 | Stream & Video Settings")
                if islandPanelOpen {
                    VStack(spacing: 10) {
                        // Header Row
                        HStack {
                            HStack(spacing: 5) {
                                Text("画质与流控设置")
                                    .font(.system(size: 12.8, weight: .bold))
                                    .foregroundColor(.white)
                                Text("|  Stream & Video Settings")
                                    .font(.system(size: 11, weight: .medium))
                                    .foregroundColor(Color.white.opacity(0.68))
                                    .lineLimit(1)
                            }
                            Spacer()
                            Button {
                                withAnimation(.spring(response: 0.28, dampingFraction: 0.84)) {
                                    islandPanelOpen = false
                                }
                            } label: {
                                Image(systemName: "chevron.up")
                                    .font(.system(size: 12.5, weight: .bold))
                                    .foregroundColor(Color.white.opacity(0.82))
                                    .padding(4)
                            }
                            .buttonStyle(.plain)
                        }

                        // Glowing Champagne-Gold Discrete Resolution Slider (720P — 1080P — 2K — 4K 原画)
                        GoldResolutionNodeSlider(selectedStop: max(0, min(3, 3 - store.qualityLevel))) { stopIdx in
                            let targetLevel = max(0, min(3, 3 - stopIdx))
                            if store.qualityLevel != targetLevel {
                                store.qualityLevel = targetLevel
                                store.customBitrateMode = false
                                applyLiveReconfig()
                            }
                        }

                        // Recessed Dark Capsule FPS Flow Bar (60Hz | 90Hz | 120Hz) with Cyan Liquid Water Droplet!
                        LiquidDropletFlowBar(count: 3, selectedIndex: fpsIdx, cyanAccent: true, dark: true, cornerRadius: 20) {
                            ForEach([(60, "60Hz"), (90, "90Hz"), (120, "↻ 120Hz")], id: \.0) { val, title in
                                let active = (val == 60 && fpsIdx == 0) || (val == 90 && fpsIdx == 1) || (val == 120 && fpsIdx == 2)
                                Button {
                                    if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                                    if store.streamFps != val {
                                        store.streamFps = val
                                        applyLiveReconfig()
                                    }
                                } label: {
                                    Text(title)
                                        .font(.system(size: 12.2, weight: .bold))
                                        .foregroundColor(active ? Color(red: 0.94, green: 0.99, blue: 0.98) : Color.white.opacity(0.72))
                                        .frame(maxWidth: .infinity, minHeight: 34)
                                        .contentShape(Capsule())
                                }
                                .buttonStyle(WaterDropletButtonStyle())
                            }
                        }
                        .padding(3)
                        .background(
                            Capsule()
                                .fill(Color(red: 0.10, green: 0.13, blue: 0.17).opacity(0.72))
                                .overlay(Capsule().strokeBorder(Color.white.opacity(0.22), lineWidth: 0.9))
                        )

                        // Row 1: HDR10 (Gold Water Droplet) | 真彩 4:4:4 (Cyan Water Droplet)
                        HStack(spacing: 8) {
                            Button {
                                if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                                store.hdrEnabled.toggle()
                                if store.hdrEnabled && store.trueColor444Enabled { store.trueColor444Enabled = false }
                                applyLiveReconfig()
                            } label: {
                                Label("HDR10", systemImage: "sun.max.fill")
                                    .font(.system(size: 12.4, weight: .bold))
                                    .foregroundColor(store.hdrEnabled ? Color(red: 1.0, green: 0.97, blue: 0.88) : Color.white.opacity(0.80))
                                    .frame(maxWidth: .infinity, minHeight: 38)
                                    .background(WaterDropletPillBackground(accent: NovaTheme.champagneGold, active: store.hdrEnabled, dark: true, cornerRadius: 19))
                            }
                            .buttonStyle(WaterDropletButtonStyle())

                            Button {
                                if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                                store.trueColor444Enabled.toggle()
                                if store.trueColor444Enabled && store.hdrEnabled { store.hdrEnabled = false }
                                applyLiveReconfig()
                            } label: {
                                Label("真彩 4:4:4", systemImage: "circle.hexagongrid.fill")
                                    .font(.system(size: 12.4, weight: .bold))
                                    .foregroundColor(store.trueColor444Enabled ? Color(red: 0.94, green: 0.99, blue: 0.98) : Color.white.opacity(0.80))
                                    .frame(maxWidth: .infinity, minHeight: 38)
                                    .background(WaterDropletPillBackground(accent: NovaTheme.kineticCyan, active: store.trueColor444Enabled, dark: true, cornerRadius: 19))
                            }
                            .buttonStyle(WaterDropletButtonStyle())
                        }

                        // Row 2: 精密触控板 | 原生多点 (LiquidDropletFlowBar with flowing cyan water droplet!)
                        LiquidDropletFlowBar(count: 2, selectedIndex: inputIdx, cyanAccent: true, dark: true, cornerRadius: 20) {
                            Button {
                                if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                                store.inputMode = .trackpad
                                wakeHostCursor()
                            } label: {
                                Label("精密触控板", systemImage: "hand.point.up.left.fill")
                                    .font(.system(size: 12.2, weight: .bold))
                                    .foregroundColor(inputIdx == 0 ? Color(red: 0.94, green: 0.99, blue: 0.98) : Color.white.opacity(0.72))
                                    .frame(maxWidth: .infinity, minHeight: 36)
                                    .contentShape(Capsule())
                            }
                            .buttonStyle(WaterDropletButtonStyle())

                            Button {
                                if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                                store.inputMode = .nativeTouch
                            } label: {
                                Label("原生多点", systemImage: "hand.tap.fill")
                                    .font(.system(size: 12.2, weight: .bold))
                                    .foregroundColor(inputIdx == 1 ? Color(red: 0.94, green: 0.99, blue: 0.98) : Color.white.opacity(0.72))
                                    .frame(maxWidth: .infinity, minHeight: 36)
                                    .contentShape(Capsule())
                            }
                            .buttonStyle(WaterDropletButtonStyle())
                        }
                        .padding(3)
                        .background(
                            Capsule()
                                .fill(Color(red: 0.10, green: 0.13, blue: 0.17).opacity(0.72))
                                .overlay(Capsule().strokeBorder(Color.white.opacity(0.22), lineWidth: 0.9))
                        )

                        // Row 3: 虚拟按键工作室 (Cyan Droplet) | 全部控制面板 (Gold Droplet)
                        HStack(spacing: 8) {
                            Button {
                                if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                                islandPanelOpen = false
                                store.virtualButtonsEnabled = true
                                beginEditMode()
                            } label: {
                                Label("虚拟按键工作室", systemImage: "keyboard.badge.ellipsis")
                                    .font(.system(size: 12.2, weight: .bold))
                                    .foregroundColor(Color(red: 0.94, green: 0.99, blue: 0.98))
                                    .frame(maxWidth: .infinity, minHeight: 38)
                                    .background(WaterDropletPillBackground(accent: NovaTheme.kineticCyan, active: store.virtualButtonsEnabled, dark: true, cornerRadius: 19))
                            }
                            .buttonStyle(WaterDropletButtonStyle())

                            Button {
                                if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                                islandPanelOpen = false
                                openPanel(page: 0)
                            } label: {
                                Label("全部控制", systemImage: "slider.horizontal.3")
                                    .font(.system(size: 12.2, weight: .bold))
                                    .foregroundColor(NovaTheme.champagneGoldBright)
                                    .frame(maxWidth: .infinity, minHeight: 38)
                                    .background(WaterDropletPillBackground(accent: NovaTheme.champagneGold, active: false, dark: true, cornerRadius: 19))
                            }
                            .buttonStyle(WaterDropletButtonStyle())
                        }

                        // Footer Telemetry Line (Image 4 Exact!)
                        Text("\(protoTag) · \(String(format: "%.1f", mbps)) Mbps · 0% 丢包 · UltraLink v8.0")
                            .font(.system(size: 10.2, weight: .semibold, design: .monospaced))
                            .foregroundColor(Color.white.opacity(0.64))
                            .lineLimit(1)
                            .padding(.top, 2)
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 20)
                    .padding(.bottom, 13)
                    .frame(width: panelW)
                    .background(
                        NotchedFrostedPanelShape(cornerRadius: 22, notchHeight: 9, notchHalfWidth: 11)
                            .fill(
                                LinearGradient(
                                    colors: [
                                        Color(red: 0.14, green: 0.16, blue: 0.19).opacity(0.88),
                                        Color(red: 0.09, green: 0.11, blue: 0.14).opacity(0.92),
                                        Color(red: 0.07, green: 0.09, blue: 0.11).opacity(0.94)
                                    ],
                                    startPoint: .top,
                                    endPoint: .bottom
                                )
                            )
                            .overlay(
                                NotchedFrostedPanelShape(cornerRadius: 22, notchHeight: 9, notchHalfWidth: 11)
                                    .stroke(
                                        LinearGradient(
                                            colors: [Color.white.opacity(0.48), NovaTheme.champagneGold.opacity(0.32), NovaTheme.kineticCyan.opacity(0.32)],
                                            startPoint: .topLeading,
                                            endPoint: .bottomTrailing
                                        ),
                                        lineWidth: 1.15
                                    )
                            )
                    )
                    .shadow(color: Color.black.opacity(0.48), radius: 22, x: 0, y: 10)
                    .transition(.asymmetric(
                        insertion: .scale(scale: 0.92, anchor: .top).combined(with: .opacity),
                        removal: .scale(scale: 0.94, anchor: .top).combined(with: .opacity)
                    ))
                }
            }
        }
    }

    // MARK: - 64pt Right Vertical Quick Dock Rail (High-Contrast Dark Frosted Glass — crisp over white desktops)

    private var rightQuickDockRail: some View {
        VStack(spacing: 4) {
            dockRailTile(icon: "slider.horizontal.3", title: "操作", active: panelOpen) {
                if panelOpen { closePanel() } else { openPanel(page: 0) }
            }
            dockRailTile(icon: "keyboard", title: "键盘", active: false) {
                closePanel()
                keyboardTriggerCount += 1
            }
            dockRailTile(icon: "macwindow", title: "显示桌面", active: false) {
                client.sendShortcut(vk: 0x44, modifiers: 0x08) // Win+D
                closePanel()
            }
            dockRailTile(icon: "square.grid.2x2", title: "所有窗口", active: false) {
                client.sendShortcut(vk: 0x09, modifiers: 0x08) // Win+Tab
                closePanel()
            }
        }
        .padding(.vertical, 6)
        .padding(.horizontal, 4)
        .background(
            RoundedRectangle(cornerRadius: 22, style: .continuous)
                .fill(Color(red: 0.09, green: 0.10, blue: 0.13).opacity(0.86))
                .overlay(RoundedRectangle(cornerRadius: 22, style: .continuous).strokeBorder(Color.white.opacity(0.16), lineWidth: 0.7))
        )
        .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
        .shadow(color: Color.black.opacity(0.28), radius: 14, x: 0, y: 4)
    }

    private func dockRailTile(icon: String, title: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(systemName: icon)
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundColor(active ? .white : Color.white.opacity(0.88))
                Text(title)
                    .font(.system(size: 10.5, weight: active ? .bold : .medium))
                    .foregroundColor(active ? .white : Color.white.opacity(0.82))
                    .lineLimit(1)
                    .minimumScaleFactor(0.78)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(
                Group {
                    if active {
                        RoundedRectangle(cornerRadius: 15, style: .continuous)
                            .fill(NovaTheme.kineticCyan)
                    }
                }
            )
            .contentShape(RoundedRectangle(cornerRadius: 15, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    // MARK: - 7-Page High-Contrast Obsidian Frosted Control Panel (322pt)

    private var controlPanelContainer: some View {
        VStack(spacing: 0) {
            if panelPage != 0 {
                HStack {
                    Button { withAnimation(.easeOut(duration: 0.18)) { panelPage = 0 } } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "chevron.left")
                            Text(panelPageTitle)
                        }
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(.white)
                        .padding(.vertical, 4)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    Spacer()
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(Color.white.opacity(0.08))
            }

            ScrollView(showsIndicators: false) {
                VStack(spacing: 9) {
                    switch panelPage {
                    case 0: page0Main
                    case 1: page1Display
                    case 2: page2Security
                    case 3: page3Peripherals
                    case 4: page4More
                    case 5: page5Shortcuts
                    default: page6Trackpad
                    }
                }
                .padding(11)
            }
            .novaSoftScrollEdges()
        }
        .background(
            RoundedRectangle(cornerRadius: 22, style: .continuous)
                .fill(Color(red: 0.09, green: 0.10, blue: 0.13).opacity(0.88))
                .overlay(RoundedRectangle(cornerRadius: 22, style: .continuous).strokeBorder(Color.white.opacity(0.16), lineWidth: 0.7))
        )
        .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
        .shadow(color: Color.black.opacity(0.30), radius: 16, x: 0, y: 4)
    }

    private var panelPageTitle: String {
        switch panelPage {
        case 1: return "显示设置"
        case 2: return "安全与电源"
        case 3: return "外设与按键"
        case 4: return "更多设置"
        case 5: return "系统快捷操作"
        case 6: return "触控板手势与设置"
        default: return "操作"
        }
    }

    // PAGE 0: Main Control Panel
    private var page0Main: some View {
        let resLabel = Self.formatResolutionTierLabel(w: hostWidth, h: hostHeight)
        let mbps = Double(stats.bitrateKbps > 0 ? stats.bitrateKbps : store.activePreset.bitrateKbps) / 1000.0
        let rttTint: Color = stats.rttMs <= 25 ? Color(red: 0.19, green: 0.82, blue: 0.35)
            : (stats.rttMs <= 65 ? Color(red: 1.0, green: 0.62, blue: 0.04) : Color(red: 1.0, green: 0.27, blue: 0.23))

        return VStack(spacing: 9) {
            // Top Detailed Telemetry Status Banner (full Mbps/Resolution/Codec/Encryption info lives cleanly here!)
            HStack(spacing: 7) {
                Image(systemName: client.isEncryptedSession ? "lock.shield.fill" : "shield.lefthalf.filled")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(rttTint)
                Text("\(client.activeRouteDetail.isEmpty ? "UltraLink v7.2" : client.activeRouteDetail) · \(stats.rttMs)ms")
                    .font(.system(size: 11.5, weight: .semibold).monospacedDigit())
                    .foregroundColor(.white)
                    .lineLimit(1)
                Spacer(minLength: 4)
                Text(String(format: "%.1fM · %@ %@", mbps, resLabel, stats.codec))
                    .font(.system(size: 10.5, weight: .medium, design: .monospaced))
                    .foregroundColor(Color.white.opacity(0.68))
                    .lineLimit(1)
            }
            .padding(.horizontal, 11).padding(.vertical, 8)
            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.white.opacity(0.08)))

            // 4 Top Quick Action Tiles (62pt tall)
            HStack(spacing: 7) {
                topQuickTile(icon: "rectangle.portrait.and.arrow.right", title: "退出远控", active: false) {
                    exitGracefully(openTransferTab: false)
                }
                topQuickTile(icon: "rotate.right", title: "旋转屏幕", active: !orientationManager.isLandscapeLocked) {
                    closePanel()
                    orientationManager.toggleStreamOrientation()
                }
                topQuickTile(icon: store.enableAudio ? "speaker.wave.2.fill" : "speaker.slash.fill", title: "声音", active: store.enableAudio) {
                    store.enableAudio.toggle()
                    client.setAudioEnabled(store.enableAudio)
                }
                topQuickTile(icon: "gamecontroller.fill", title: "按键编辑", active: store.virtualButtonsEnabled) {
                    store.virtualButtonsEnabled = true
                    closePanel()
                    beginEditMode()
                }
            }

            // 4-Tier Quality Switch Bar (Live MSG_RECONFIG — NEVER touches host virtual display or FPS!)
            panelCard {
                HStack(spacing: 4) {
                    ForEach(store.qualityPresets) { p in
                        let sel = !store.customBitrateMode && store.qualityLevel == p.id
                        Button {
                            store.customBitrateMode = false
                            store.qualityLevel = p.id
                            applyLiveReconfig()
                        } label: {
                            Text(p.shortTitle)
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(sel ? .white : Color.white.opacity(0.80))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 7)
                                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(sel ? NovaTheme.kineticCyan : Color.clear))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }

            // Key Mapping Card
            panelCard {
                VStack(spacing: 8) {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("虚拟按键工作室").font(.subheadline.weight(.semibold)).foregroundColor(.white)
                            Text(store.virtualButtonsEnabled ? editingScheme.name : "已关闭")
                                .font(.caption2)
                                .foregroundColor(Color.white.opacity(0.66))
                        }
                        Spacer()
                        TogglePillSwitch(isOn: Binding(get: { store.virtualButtonsEnabled }, set: { v in
                            store.virtualButtonsEnabled = v
                            sync3dCursorProbe()
                        }))
                    }
                    HStack(spacing: 8) {
                        Button {
                            closePanel()
                            showSchemeModal = true
                        } label: {
                            Label("方案库 / 分享码", systemImage: "books.vertical.fill")
                                .font(.system(size: 11.5, weight: .semibold))
                                .foregroundColor(.white)
                                .frame(maxWidth: .infinity).padding(.vertical, 7.5)
                                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(Color.white.opacity(0.13)))
                        }
                        .buttonStyle(.plain)
                        Button {
                            store.virtualButtonsEnabled = true
                            closePanel()
                            beginEditMode()
                        } label: {
                            Label("编辑键位", systemImage: "pencil")
                                .font(.system(size: 11.5, weight: .semibold))
                                .foregroundColor(.white)
                                .frame(maxWidth: .infinity).padding(.vertical, 7.5)
                                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(NovaTheme.kineticCyan))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }

            // Touch Mode Card
            panelCard {
                VStack(spacing: 8) {
                    HStack(spacing: 6) {
                        ForEach(TouchControlMode.allCases) { m in
                            let sel = store.inputMode == m
                            Button {
                                store.inputMode = m
                                if m == .trackpad { wakeHostCursor() }
                            } label: {
                                Text(m.shortTitle)
                                    .font(.system(size: 12, weight: .semibold))
                                    .foregroundColor(sel ? .white : Color.white.opacity(0.82))
                                    .frame(maxWidth: .infinity).padding(.vertical, 7.5)
                                    .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(sel ? NovaTheme.kineticCyan : Color.white.opacity(0.12)))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    if store.inputMode == .trackpad {
                        HStack(spacing: 6) {
                            Text("拖拽方式").font(.caption2).foregroundColor(Color.white.opacity(0.72))
                            Spacer()
                            ForEach([(1, "双击拖拽"), (2, "长按拖拽")], id: \.0) { dm in
                                Button(dm.1) { store.trackpadConfig.dragMode = dm.0 }
                                    .font(.caption2.bold())
                                    .foregroundColor(store.trackpadConfig.dragMode == dm.0 ? .white : Color.white.opacity(0.78))
                                    .padding(.horizontal, 10).padding(.vertical, 4.5)
                                    .background(Capsule().fill(store.trackpadConfig.dragMode == dm.0 ? NovaTheme.kineticCyan : Color.white.opacity(0.12)))
                                    .buttonStyle(.plain)
                            }
                        }
                    }
                    HStack {
                        Text("显示鼠标按键").font(.caption).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: $store.showMouseButtonsPad)
                    }
                    panelNavRow(title: "触控板手势与设置", hint: "\(store.trackpadConfig.dragModeLabel) · \(String(format: "%.1fx", store.trackpadConfig.cursorSpeed))") {
                        panelPage = 6
                    }
                }
            }

            // Grouped Navigation Card
            panelCard {
                VStack(spacing: 0) {
                    panelNavRow(title: "显示", hint: "\(store.activePreset.shortTitle) · \(currentFps)帧") { panelPage = 1 }
                    Divider().background(Color.white.opacity(0.10))
                    panelNavRow(title: "安全", hint: privacyBlackScreen ? "防窥已开" : "") { panelPage = 2 }
                    Divider().background(Color.white.opacity(0.10))
                    panelNavRow(title: "外设与按键", hint: editingScheme.name) { panelPage = 3 }
                    Divider().background(Color.white.opacity(0.10))
                    panelNavRow(title: "更多", hint: "\(stats.rttMs) ms") { panelPage = 4 }
                }
            }

            // Standalone Shortcuts Card
            panelCard {
                panelNavRow(title: "系统快捷操作", hint: "16 项") { panelPage = 5 }
            }
        }
    }

    // PAGE 1: Display Settings
    private var page1Display: some View {
        let lockedRes = store.resolvedLockedVirtualDisplay()
        let auto4k = AppConstants.computeAspectMatchedResolution(aspect: store.phoneAspect, maxW: 3840, maxH: 2160)
        return VStack(spacing: 10) {
            panelCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text("帧率").font(.caption.bold()).foregroundColor(.gray)
                    HStack(spacing: 6) {
                        ForEach([30, 60, 90, 120], id: \.self) { f in
                            let sel = store.streamFps == f
                            Button("\(f) 帧") {
                                store.streamFps = f
                                applyLiveReconfig()
                            }
                            .font(.caption.bold()).foregroundColor(sel ? .white : .gray)
                            .frame(maxWidth: .infinity).padding(.vertical, 7)
                            .background(RoundedRectangle(cornerRadius: 9).fill(sel ? AnyShapeStyle(NovaTheme.darkPrimaryGradient) : AnyShapeStyle(Color.white.opacity(0.08))))
                        }
                    }

                    Picker("", selection: $store.customBitrateMode) {
                        Text("预设画质").tag(false)
                        Text("自定义码率").tag(true)
                    }
                    .pickerStyle(.segmented)

                    if !store.customBitrateMode {
                        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 6) {
                            ForEach(store.qualityPresets) { p in
                                let sel = store.qualityLevel == p.id
                                Button {
                                    store.qualityLevel = p.id
                                    applyLiveReconfig()
                                } label: {
                                    VStack(spacing: 2) {
                                        Text(p.shortTitle).font(.caption.bold()).foregroundColor(.white)
                                        Text("\(p.width)×\(p.height)").font(.system(size: 9.2)).foregroundColor(.white.opacity(0.75)).lineLimit(1)
                                    }
                                    .frame(maxWidth: .infinity).padding(.vertical, 8)
                                    .background(RoundedRectangle(cornerRadius: 10).fill(sel ? AnyShapeStyle(NovaTheme.darkPrimaryGradient) : AnyShapeStyle(Color.white.opacity(0.08))))
                                }
                            }
                        }
                    } else {
                        Text("码率：\(store.customBitrateMbps) Mbps").font(.caption.bold()).foregroundColor(.white)
                        Slider(value: Binding(get: { Double(store.customBitrateMbps) }, set: { store.customBitrateMbps = Int($0); displayConfigDirty = true }), in: 4...250, step: 2)
                            .tint(NovaTheme.cyan)
                    }

                    if displayConfigDirty {
                        Button {
                            applyLiveReconfig()
                        } label: {
                            Text("应用")
                                .font(.caption.bold()).foregroundColor(.white)
                                .frame(maxWidth: .infinity).padding(.vertical, 9)
                                .background(RoundedRectangle(cornerRadius: 10).fill(NovaTheme.darkPrimaryGradient))
                        }
                    }
                }
            }

            // Virtual Display Resolution, DPI Scaling, HDR, True Color, Codec
            panelCard {
                VStack(alignment: .leading, spacing: 10) {
                    Text("虚拟屏分辨率 · \(lockedRes.width)×\(lockedRes.height)").font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)

                    Picker("虚拟屏分辨率", selection: Binding(get: { store.vddLockMode }, set: { mode in
                        store.vddLockMode = mode
                        if mode != 2 {
                            let target = store.resolvedLockedVirtualDisplay()
                            applyLockedVddChange(width: target.width, height: target.height)
                        } else {
                            customVddWText = "\(store.customVddWidth)"
                            customVddHText = "\(store.customVddHeight)"
                        }
                    })) {
                        Text("等比 4K (\(auto4k.width)×\(auto4k.height))").tag(0)
                        Text("手机原生").tag(1)
                        Text("自定义").tag(2)
                    }
                    .pickerStyle(.segmented)

                    if store.vddLockMode == 2 {
                        HStack(spacing: 6) {
                            TextField("宽", text: $customVddWText)
                                .keyboardType(.numberPad)
                                .font(.caption.monospacedDigit()).foregroundColor(.white)
                                .padding(.horizontal, 8).padding(.vertical, 6)
                                .background(RoundedRectangle(cornerRadius: 8).fill(Color.white.opacity(0.10)))
                            Text("×").font(.caption.bold()).foregroundColor(.gray)
                            TextField("高", text: $customVddHText)
                                .keyboardType(.numberPad)
                                .font(.caption.monospacedDigit()).foregroundColor(.white)
                                .padding(.horizontal, 8).padding(.vertical, 6)
                                .background(RoundedRectangle(cornerRadius: 8).fill(Color.white.opacity(0.10)))
                            Button("应用") {
                                let w = AppConstants.align8Width(Int(customVddWText.trimmingCharacters(in: .whitespaces)) ?? store.customVddWidth)
                                let h = AppConstants.align8Height(Int(customVddHText.trimmingCharacters(in: .whitespaces)) ?? store.customVddHeight)
                                store.customVddWidth = w
                                store.customVddHeight = h
                                customVddWText = "\(w)"
                                customVddHText = "\(h)"
                                applyLockedVddChange(width: w, height: h)
                            }
                            .font(.caption2.bold()).foregroundColor(.white)
                            .padding(.horizontal, 10).padding(.vertical, 6)
                            .background(RoundedRectangle(cornerRadius: 8).fill(NovaTheme.darkPrimaryGradient))
                        }
                    }

                    Divider().background(Color.white.opacity(0.10))

                    // System DPI Scaling Control (100%..250%)
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("系统缩放").font(.caption.bold()).foregroundColor(.white)
                            Spacer()
                            Text("\(hostDpiScale)%").font(.caption2.bold()).foregroundColor(NovaTheme.champagneGold)
                        }
                        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible()), GridItem(.flexible())], spacing: 6) {
                            ForEach([100, 125, 150, 175, 200, 250], id: \.self) { scale in
                                let sel = abs(hostDpiScale - scale) <= 12
                                Button("\(scale)%") {
                                    applyHostDpiScale(scale)
                                }
                                .font(.caption2.bold()).foregroundColor(sel ? .white : .gray)
                                .frame(maxWidth: .infinity).padding(.vertical, 6.5)
                                .background(RoundedRectangle(cornerRadius: 8).fill(sel ? AnyShapeStyle(NovaTheme.darkPrimaryGradient) : AnyShapeStyle(Color.white.opacity(0.08))))
                            }
                        }
                    }

                    Divider().background(Color.white.opacity(0.10))

                    HStack {
                        Text("HDR").font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: Binding(get: { store.hdrEnabled }, set: { v in
                            store.hdrEnabled = v
                            applyLiveReconfig()
                        }))
                    }

                    HStack {
                        Text("真彩显示").font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: Binding(get: { store.trueColor444Enabled }, set: { v in
                            store.trueColor444Enabled = v
                            applyLiveReconfig()
                        }))
                    }

                    HStack {
                        Text("编码格式").font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        Picker("编码格式", selection: Binding(get: { store.preferredCodec }, set: { v in
                            store.preferredCodec = v
                            applyLiveReconfig()
                        })) {
                            Text("自动").tag("auto")
                            Text("AV1").tag("av1")
                            Text("HEVC").tag("hevc")
                            Text("H.264").tag("h264")
                        }
                        .pickerStyle(.menu)
                        .tint(NovaTheme.champagneGold)
                    }
                }
            }

            panelCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text(pcDisplayName).font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)
                    Text("画面比例").font(.caption2).foregroundColor(.gray)
                    Picker("画面比例", selection: $store.scaleMode) {
                        ForEach(VideoScaleMode.allCases) { m in
                            Text(m.shortTitle).tag(m)
                        }
                    }
                    .pickerStyle(.segmented)
                }
            }

            panelCard {
                HStack {
                    Text("自适应防遮挡").font(.caption.bold()).foregroundColor(.white)
                    Spacer()
                    TogglePillSwitch(isOn: $store.avoidCutout)
                }
            }
        }
    }

    // PAGE 2: Security & Power
    private var page2Security: some View {
        VStack(spacing: 10) {
            panelCard {
                VStack(spacing: 10) {
                    HStack {
                        Text("断开后锁屏").font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: $store.lockHostOnExit)
                    }
                    HStack {
                        Text("被控端静音").font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: Binding(get: { store.muteHostDuringStream }, set: { v in
                            store.muteHostDuringStream = v
                            Task { await sendStreamRemoteAction(v ? "mute" : "unmute", silent: true) }
                        }))
                    }
                    HStack {
                        Text("断开后恢复声音").font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: $store.restoreHostAudioOnExit)
                    }
                    Divider().background(Color.white.opacity(0.10))
                    panelNavRow(title: "防窥隐私屏", hint: privacyBlackScreen ? "已开启" : "已关闭") {
                        let next = !privacyBlackScreen
                        privacyBlackScreen = next
                        Task { await sendStreamRemoteAction(next ? "privacy_on" : "privacy_off", silent: true) }
                    }
                }
            }

            panelCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text("电源").font(.caption.bold()).foregroundColor(.gray)
                    HStack(spacing: 8) {
                        shortcutSmallBtn("Ctrl+Alt+Del") { Task { await sendStreamRemoteAction("cad", silent: true) } }
                        shortcutSmallBtn("远程截屏") { closePanel(); captureScreenshotToPhotos() }
                    }
                    HStack(spacing: 8) {
                        shortcutSmallBtn("休眠") { confirmPowerAction = ("确认让电脑休眠", "sleep") }
                        shortcutSmallBtn("重启") { confirmPowerAction = ("确认重启电脑", "reboot") }
                        shortcutSmallBtn("关机") { confirmPowerAction = ("确认关闭电脑", "shutdown") }
                    }
                }
            }
        }
    }

    // PAGE 3: Peripherals & Virtual Keys
    private var page3Peripherals: some View {
        VStack(spacing: 10) {
            panelCard {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("外接外设")
                            .font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        Text("\(peripherals.devices.count) 台")
                            .font(.caption2.bold()).foregroundColor(NovaTheme.champagneGold)
                    }
                    if peripherals.devices.isEmpty {
                        Text("未检测到外接设备")
                            .font(.caption2).foregroundColor(.gray)
                    } else {
                        ForEach(peripherals.devices) { d in
                            HStack(spacing: 8) {
                                Image(systemName: d.sfSymbol)
                                    .font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(d.name).font(.caption2.bold()).foregroundColor(.white).lineLimit(1)
                                    Text(d.detail).font(.system(size: 9.5)).foregroundColor(.gray).lineLimit(1)
                                }
                                Spacer()
                                Text(d.badge)
                                    .font(.system(size: 9.5, weight: .bold))
                                    .foregroundColor(Color(red: 0.525, green: 0.937, blue: 0.675))
                                    .padding(.horizontal, 6).padding(.vertical, 2)
                                    .background(Capsule().fill(Color.green.opacity(0.20)))
                            }
                            .padding(.vertical, 3)
                        }
                    }
                    Divider().background(Color.white.opacity(0.10))
                    HStack {
                        Text("外接键鼠透传").font(.caption2.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: Binding(get: { store.extPeripheralsEnabled }, set: { v in
                            store.extPeripheralsEnabled = v
                            peripherals.updateStreamOptions(mouseKeyboardEnabled: v, gamepadEnabled: store.extGamepadEnabled, relativeMouseMode: store.extMouseRelativeMode)
                        }))
                    }
                    HStack {
                        Text("3D 锁鼠").font(.caption2.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: Binding(get: { store.extMouseRelativeMode }, set: { v in
                            store.extMouseRelativeMode = v
                            peripherals.updateStreamOptions(mouseKeyboardEnabled: store.extPeripheralsEnabled, gamepadEnabled: store.extGamepadEnabled, relativeMouseMode: v)
                        }))
                    }
                    HStack {
                        Text("手柄控制").font(.caption2.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: Binding(get: { store.extGamepadEnabled }, set: { v in
                            store.extGamepadEnabled = v
                            peripherals.updateStreamOptions(mouseKeyboardEnabled: store.extPeripheralsEnabled, gamepadEnabled: v, relativeMouseMode: store.extMouseRelativeMode)
                        }))
                    }
                }
            }

            panelCard {
                VStack(spacing: 8) {
                    Button {
                        closePanel()
                        showSchemeModal = true
                    } label: {
                        Text("📚 官方游戏方案库（原神/永劫/鸣潮/黑神话）与分享码导入")
                            .font(.caption.bold()).foregroundColor(.white)
                            .multilineTextAlignment(.center)
                            .frame(maxWidth: .infinity).padding(.vertical, 10)
                            .background(RoundedRectangle(cornerRadius: 10).fill(NovaTheme.darkPrimaryGradient))
                    }
                    Button {
                        store.virtualButtonsEnabled = true
                        closePanel()
                        beginEditMode()
                    } label: {
                        Text("✎ 自由编辑按键布局 / 功能夹与可视化宏")
                            .font(.caption.bold()).foregroundColor(.white)
                            .frame(maxWidth: .infinity).padding(.vertical, 9)
                            .background(RoundedRectangle(cornerRadius: 10).fill(Color.white.opacity(0.12)))
                    }
                    Button {
                        closePanel()
                        showCam3dSheet = true
                    } label: {
                        Text("◎ 3D 视角控制与光标自动隐藏设置")
                            .font(.caption.bold()).foregroundColor(.white)
                            .frame(maxWidth: .infinity).padding(.vertical, 9)
                            .background(RoundedRectangle(cornerRadius: 10).fill(Color.white.opacity(0.10)))
                    }
                }
            }
            panelCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text(String(format: "视角滑动 / 指针灵敏度：%.1fx", store.cameraSensitivity)).font(.caption.bold()).foregroundColor(.white)
                    Slider(value: $store.cameraSensitivity, in: 0.5...3.5, step: 0.1)
                        .onChange(of: store.cameraSensitivity) { v in store.trackpadConfig.cursorSpeed = v }
                    Text("虚拟按键全局缩放：\(Int(store.globalButtonScale * 100))%").font(.caption.bold()).foregroundColor(.white)
                    Slider(value: $store.globalButtonScale, in: 0.65...1.60, step: 0.05)
                    Text("虚拟按键全局透明度：\(Int(store.globalButtonAlpha * 100))%").font(.caption.bold()).foregroundColor(.white)
                    Slider(value: $store.globalButtonAlpha, in: 0.25...1.0, step: 0.05)
                    HStack {
                        Text("按键触感震动反馈").font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: $store.hapticEnabled)
                    }
                }
            }
        }
    }

    // PAGE 4: More
    private var page4More: some View {
        VStack(spacing: 10) {
            panelCard {
                VStack(spacing: 10) {
                    panelNavRow(title: "跨端文件传输", hint: "跳转文件页") {
                        exitGracefully(openTransferTab: true)
                    }
                    Divider().background(Color.white.opacity(0.10))
                    HStack {
                        Text("网络状态监控 HUD (\(stats.rttMs) ms)").font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: $store.showHud)
                    }
                    HStack {
                        Text("外网低延迟智能优化").font(.caption.bold()).foregroundColor(.white)
                        Spacer()
                        TogglePillSwitch(isOn: $store.p2pSmartOpt)
                    }
                }
            }
            panelCard {
                VStack(alignment: .leading, spacing: 6) {
                    Text("自动隐藏工具栏").font(.caption.bold()).foregroundColor(.gray)
                    ForEach(ToolbarHideMode.allCases) { m in
                        Button {
                            store.toolbarHideMode = m
                            scheduleOrbAutoHide()
                        } label: {
                            HStack {
                                Text(m.title).font(.caption).foregroundColor(.white)
                                Spacer()
                                if store.toolbarHideMode == m { Image(systemName: "checkmark").foregroundColor(NovaTheme.champagneGold) }
                            }
                            .padding(.vertical, 4)
                        }
                    }
                }
            }
        }
    }

    // PAGE 5: 16 Windows System Shortcuts (Exact Android 2-Column Grid)
    private var page5Shortcuts: some View {
        let tiles: [(String, String, () -> Void)] = [
            ("显示桌面", "Win + D", { client.sendShortcut(vk: 0x44, modifiers: 0x08) }),
            ("任务视图", "Win + Tab", { client.sendShortcut(vk: 0x09, modifiers: 0x08) }),
            ("切换窗口", "Alt + Tab", { client.sendShortcut(vk: 0x09, modifiers: 0x04) }),
            ("任务管理器", "Ctrl+Shift+Esc", { client.sendShortcut(vk: 0x1B, modifiers: 0x03) }),
            ("关闭窗口", "Alt + F4", { client.sendShortcut(vk: 0x73, modifiers: 0x04) }),
            ("立即锁屏", "锁定电脑", { Task { await sendStreamRemoteAction("lock") } }),
            ("远程截屏存相册", "保存到相册", { captureScreenshotToPhotos() }),
            ("区域截图", "Win+Shift+S", { client.sendShortcut(vk: 0x53, modifiers: 0x09) }),
            ("发送剪贴板并粘贴", "同步中文+Ctrl+V", { Task { await pushPhoneClipboard(paste: true) } }),
            ("拉取电脑剪贴板", "同步到手机", { Task { await pullHostClipboard(silent: false) } }),
            ("剪贴板自动同步", store.clipboardSyncEnabled ? "当前：已开启" : "当前：已关闭", { store.clipboardSyncEnabled.toggle() }),
            ("3D 视角控制", "灵敏度与拖拽模式", { showCam3dSheet = true }),
            ("复制", "Ctrl + C", { client.sendShortcut(vk: 0x43, modifiers: 0x02) }),
            ("粘贴", "Ctrl + V", { client.sendShortcut(vk: 0x56, modifiers: 0x02) }),
            ("撤销", "Ctrl + Z", { client.sendShortcut(vk: 0x5A, modifiers: 0x02) }),
            ("锁屏安全解锁", "Ctrl+Alt+Del", { Task { await sendStreamRemoteAction("cad") } })
        ]
        return LazyVGrid(columns: [GridItem(.flexible(), spacing: 8), GridItem(.flexible(), spacing: 8)], spacing: 8) {
            ForEach(0..<tiles.count, id: \.self) { i in
                Button {
                    closePanel()
                    tiles[i].2()
                } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(tiles[i].0).font(.caption.bold()).foregroundColor(.white).lineLimit(1)
                        Text(tiles[i].1).font(.system(size: 10)).foregroundColor(.gray).lineLimit(1)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(10)
                    .background(RoundedRectangle(cornerRadius: 12).fill(Color(red: 0.067, green: 0.094, blue: 0.161)).overlay(RoundedRectangle(cornerRadius: 12).stroke(Color.white.opacity(0.14), lineWidth: 0.8)))
                }
            }
        }
    }

    // PAGE 6: Windows 10/11 Precision Trackpad Settings
    private var page6Trackpad: some View {
        VStack(spacing: 10) {
            panelCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text(String(format: "指针速度：%.1fx", store.trackpadConfig.cursorSpeed)).font(.caption.bold()).foregroundColor(.white)
                    Slider(value: $store.trackpadConfig.cursorSpeed, in: 0.5...3.5, step: 0.1)
                    tpToggle("提高指针精确度（速度加速度）", $store.trackpadConfig.pointerAcceleration)
                    tpToggle("单指轻触左键", $store.trackpadConfig.singleFingerTap)
                    tpToggle("双指轻触右键", $store.trackpadConfig.twoFingerRightClick)
                    tpToggle("拖拽锁定（边沿续拖）", $store.trackpadConfig.dragLock)
                    tpToggle("按触控板右下角右键", $store.trackpadConfig.bottomRightClick)
                }
            }
            panelCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text("拖拽手势方式").font(.caption2).foregroundColor(.gray)
                    Picker("", selection: $store.trackpadConfig.dragMode) {
                        Text("双击拖拽").tag(1)
                        Text("长按拖拽").tag(2)
                        Text("关闭").tag(0)
                    }
                    .pickerStyle(.segmented)
                    tpToggle("双指拖动滚动（上下 / 左右）", $store.trackpadConfig.twoFingerScroll)
                    tpToggle("自然滚动（Win11 默认方向）", $store.trackpadConfig.naturalScroll)
                    tpToggle("惯性阻尼滚动", $store.trackpadConfig.scrollInertia)
                    tpToggle("双指捏合缩放", $store.trackpadConfig.pinchZoom)
                    tpToggle("顶部手势提示胶囊", $store.trackpadConfig.gestureHudEnabled)
                }
            }
            panelCard {
                VStack(alignment: .leading, spacing: 8) {
                    Picker("三指滑动", selection: $store.trackpadConfig.threeFingerSwipe) {
                        Text("切换应用与桌面").tag(1); Text("切换虚拟桌面").tag(2); Text("音量与媒体").tag(3); Text("无").tag(0)
                    }
                    Picker("三指轻触", selection: $store.trackpadConfig.threeFingerTap) {
                        Text("搜索 (Win+S)").tag(1); Text("鼠标中键").tag(2); Text("播放/暂停").tag(3); Text("无").tag(0)
                    }
                    Picker("四指滑动", selection: $store.trackpadConfig.fourFingerSwipe) {
                        Text("切换应用与桌面").tag(1); Text("切换虚拟桌面").tag(2); Text("音量与媒体").tag(3); Text("无").tag(0)
                    }
                    Picker("四指轻触", selection: $store.trackpadConfig.fourFingerTap) {
                        Text("通知中心 (Win+N)").tag(4); Text("快速设置 (Win+A)").tag(5); Text("鼠标中键").tag(2); Text("播放/暂停").tag(3); Text("无").tag(0)
                    }
                    Button("恢复 Windows 默认设置") {
                        store.trackpadConfig = TrackpadConfig()
                        showToast("已恢复 Windows 默认触控板设置")
                    }
                    .font(.caption.bold()).foregroundColor(NovaTheme.champagneGold).frame(maxWidth: .infinity).padding(.top, 4)
                }
            }
        }
    }

    // MARK: - Edit Mode Pro Chrome Overlay

    private var editModeChromeOverlay: some View {
        VStack {
            // Collapsible Pro Top Bar
            VStack(spacing: 0) {
                if !editorTopBarCollapsed {
                    HStack(spacing: 8) {
                        Button { showSchemeModal = true } label: {
                            Text("\(editingScheme.name) ▾").font(.caption.bold()).foregroundColor(.white)
                                .padding(.horizontal, 10).padding(.vertical, 6)
                                .background(Capsule().fill(Color.white.opacity(0.14)))
                        }
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                editorPill("+ 单个按键") { showKeyPicker = true }
                                editorPill("+ 组合键") { showComboBuilder = true }
                                editorPill("◎ 3D视角") { showCam3dSheet = true }
                                editorPill("清空", tint: .orange) { editingScheme.items.removeAll(); selectedControlId = nil }
                                editorPill("取消") {
                                    editingScheme.items = editSnapshot
                                    editMode = false
                                    showPropertyInspector = false
                                    selectedControlId = nil
                                    sync3dCursorProbe()
                                }
                            }
                        }
                        Button {
                            store.updateScheme(editingScheme)
                            editMode = false
                            showPropertyInspector = false
                            selectedControlId = nil
                            sync3dCursorProbe()
                            showToast("按键方案已保存")
                        } label: {
                            Text("保存").font(.caption.bold()).foregroundColor(.white)
                                .padding(.horizontal, 14).padding(.vertical, 6)
                                .background(Capsule().fill(NovaTheme.darkPrimaryGradient))
                        }
                    }
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .liquidGlassCard(cornerRadius: 16, isNavBar: true, forceDark: true)
                }

                Button { withAnimation { editorTopBarCollapsed.toggle() } } label: {
                    Image(systemName: editorTopBarCollapsed ? "chevron.down" : "chevron.up")
                        .font(.caption2.bold()).foregroundColor(.white)
                        .frame(width: 60, height: 24)
                        .contentShape(Capsule())
                        .liquidGlassCapsule(interactive: true, forceDark: true)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 8)
            .padding(.top, 4)
            .opacity(isDraggingControl ? 0.22 : 1.0)

            Spacer()

            // Floating Bottom Inspector Dock (shown when an item is selected, safe-area inset!)
            if let selId = selectedControlId, let sel = editingScheme.items.first(where: { $0.id == selId }) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        Text("已选:[\(sel.label)] \(Int(sel.scale * 100))% · \(sel.isInvisibleInPlay ? "隐形(0%)" : "透明\(Int(sel.opacity * 100))%")")
                            .font(.caption2.bold()).foregroundColor(NovaTheme.champagneGold)
                        editorPill("缩小") { adjustSelectedScale(-0.15) }
                        editorPill("放大") { adjustSelectedScale(0.15) }
                        editorPill(sel.isInvisibleInPlay ? "👻 隐形:开" : "👻 隐形:关") { toggleSelectedInvisible() }
                        editorPill("⚙ 属性", tint: NovaTheme.accent) { showPropertyInspector = true }
                        editorPill("⧉ 复制") { duplicateSelectedControl() }
                        editorPill("🗑 删除", tint: .red) { deleteSelectedControl() }
                        editorPill(store.snapToGrid ? "⊞ 吸附:开" : "⊞ 吸附:关") { store.snapToGrid.toggle() }
                    }
                    .padding(.horizontal, 12).padding(.vertical, 8)
                }
                .liquidGlassCard(cornerRadius: 16, isNavBar: true, forceDark: true, tint: NovaTheme.accentDark.opacity(0.22))
                .padding(.horizontal, 10).padding(.bottom, 6)
                .opacity(isDraggingControl ? 0.22 : 1.0)
            }
        }
    }

    // MARK: - Floating Mouse Buttons Pad

    private var floatingMouseButtonsPad: some View {
        HStack(spacing: 6) {
            Capsule()
                .fill(Color.white.opacity(0.45))
                .frame(width: 4, height: 22)
                .padding(.horizontal, 6)
                .frame(minHeight: 34)
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(coordinateSpace: .named("streamRoot"))
                        .onChanged { val in
                            mousePadOffset = CGSize(
                                width: mousePadDragStart.width + val.translation.width,
                                height: mousePadDragStart.height + val.translation.height
                            )
                        }
                        .onEnded { _ in
                            mousePadDragStart = mousePadOffset
                        }
                )
            HoldMouseButtonPill(title: "左键", button: 1, client: client)
            HoldMouseButtonPill(title: "中键", button: 2, client: client)
            HoldMouseButtonPill(title: "右键", button: 3, client: client)
            Button { client.sendMouseScroll(dy: 120) } label: {
                Text("滚轮↑")
                    .font(.caption2.bold())
                    .foregroundColor(.white)
                    .padding(.horizontal, 9).frame(minHeight: 34)
                    .background(RoundedRectangle(cornerRadius: 9, style: .continuous).fill(Color.white.opacity(0.14)))
                    .contentShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
            }
            .buttonStyle(.plain)
            Button { client.sendMouseScroll(dy: -120) } label: {
                Text("滚轮↓")
                    .font(.caption2.bold())
                    .foregroundColor(.white)
                    .padding(.horizontal, 9).frame(minHeight: 34)
                    .background(RoundedRectangle(cornerRadius: 9, style: .continuous).fill(Color.white.opacity(0.14)))
                    .contentShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 6)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Color(red: 0.09, green: 0.10, blue: 0.13).opacity(0.86))
                .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(Color.white.opacity(0.16), lineWidth: 0.7))
        )
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .zIndex(35)
    }

    // MARK: - Small UI Helpers

    private func panelCard<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        content()
            .padding(10.5)
            .background(RoundedRectangle(cornerRadius: 15, style: .continuous).fill(Color.white.opacity(0.08)).overlay(RoundedRectangle(cornerRadius: 15, style: .continuous).strokeBorder(Color.white.opacity(0.14), lineWidth: 0.6)))
    }

    private func topQuickTile(icon: String, title: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 5) {
                Image(systemName: icon).font(.system(size: 17, weight: .semibold)).foregroundColor(.white)
                Text(title).font(.system(size: 10.5, weight: .semibold)).foregroundColor(.white).lineLimit(1).minimumScaleFactor(0.75)
            }
            .frame(maxWidth: .infinity).frame(height: 60)
            .background(RoundedRectangle(cornerRadius: 13, style: .continuous).fill(active ? NovaTheme.kineticCyan : Color.white.opacity(0.11)).overlay(RoundedRectangle(cornerRadius: 13, style: .continuous).strokeBorder(Color.white.opacity(active ? 0.25 : 0.14), lineWidth: 0.6)))
            .contentShape(RoundedRectangle(cornerRadius: 13, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    private func panelNavRow(title: String, hint: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(title).font(.caption.bold()).foregroundColor(.white)
                Spacer()
                if !hint.isEmpty { Text(hint).font(.caption2).foregroundColor(Color.white.opacity(0.68)) }
                Image(systemName: "chevron.right").font(.caption2).foregroundColor(Color.white.opacity(0.55))
            }
            .padding(.vertical, 9)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func shortcutSmallBtn(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(.caption2.bold()).foregroundColor(.white)
                .frame(maxWidth: .infinity, minHeight: 34)
                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(Color.white.opacity(0.12)))
                .contentShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    private func tpToggle(_ title: String, _ binding: Binding<Bool>) -> some View {
        HStack {
            Text(title).font(.caption).foregroundColor(.white)
            Spacer()
            TogglePillSwitch(isOn: binding)
        }
    }

    private func editorPill(_ title: String, tint: Color = Color.white.opacity(0.16), action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(.caption2.bold()).foregroundColor(.white)
                .padding(.horizontal, 11).frame(minHeight: 32)
                .background(Capsule().fill(tint))
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    // MARK: - Stream Lifecycle, Handover, RPCs & Helpers

    private func resolveRequestedStreamParams() -> (w: Int, h: Int, fps: Int, bitrateKbps: Int) {
        let aspect: Double = (monitorWidth >= 640 && monitorHeight >= 360)
            ? Double(monitorWidth) / Double(monitorHeight)
            : store.activeDisplayAspect
        let preset = QualityPreset.forIndex(store.qualityLevel, aspect: aspect)
        let reqFps = max(30, min(120, store.streamFps))
        let reqBitrate = store.customBitrateMode ? (store.customBitrateMbps * 1000) : preset.bitrateKbps
        return (preset.width, preset.height, reqFps, reqBitrate)
    }

    private func applyLockedVddChange(width tw: Int, height th: Int) {
        Task {
            _ = await client.callRpcAsync(path: "/api/v1/prepare-display", body: [
                "width": tw, "height": th, "fps": 120,
                "phoneW": store.phoneNativeW, "phoneH": store.phoneNativeH,
                "hdr": store.hdrEnabled,
                "dpiScale": store.preferredHostDpiScale,
                "clientName": HostApiClient.clientDeviceName(),
                "os": AppConstants.osName, "version": AppConstants.appVersion
            ], timeoutMs: 8500)
            monitorWidth = tw
            monitorHeight = th
            applyLiveReconfig()
        }
    }

    private func applyHostDpiScale(_ scale: Int) {
        let clamped = max(100, min(250, scale))
        hostDpiScale = clamped
        store.preferredHostDpiScale = clamped
        Task {
            if let res = await client.callRpcAsync(path: "/api/v1/set-dpi", body: ["scale": clamped], timeoutMs: 4000),
               res.status == 200,
               let obj = try? JSONSerialization.jsonObject(with: res.body) as? [String: Any],
               let applied = obj["scale"] as? Int, applied >= 100 && applied <= 250 {
                hostDpiScale = applied
                store.preferredHostDpiScale = applied
            }
        }
    }

    private func applyLiveReconfig() {
        let p = resolveRequestedStreamParams()
        displayConfigDirty = false
        if isConnected && client.isConnected {
            client.sendReconfig(
                width: p.w, height: p.h, fps: p.fps, bitrateKbps: p.bitrateKbps,
                codec: store.preferredCodec, hdr: store.hdrEnabled, chroma444: store.trueColor444Enabled
            )
            hostWidth = p.w
            hostHeight = p.h
            currentFps = p.fps
        } else {
            restartStreamLive(isHandover: false)
        }
    }

    private func launchStream(layer: AVSampleBufferDisplayLayer, isHandover: Bool) {
        reconnectWork?.cancel()
        reconnectWork = nil
        restartWork?.cancel()
        restartWork = nil
        negotiatedChroma444 = false
        let p = resolveRequestedStreamParams()
        displayConfigDirty = false
        let locked = store.resolvedLockedVirtualDisplay()
        let lockW = locked.width
        let lockH = locked.height
        if store.preferredHostDpiScale >= 100 && store.preferredHostDpiScale <= 250 {
            hostDpiScale = store.preferredHostDpiScale
        }

        let opts = NativeStreamClient.StreamLaunchOptions(
            width: p.w, height: p.h, fps: p.fps, bitrateKbps: p.bitrateKbps,
            phoneNativeW: store.phoneNativeW, phoneNativeH: store.phoneNativeH,
            lockDisplayW: lockW, lockDisplayH: lockH, lockDisplayHz: 120,
            preferredHostDpiScale: store.preferredHostDpiScale,
            preferHevc: store.preferHevc, preferredCodec: store.preferredCodec,
            hdrEnabled: store.hdrEnabled, chroma444Enabled: store.trueColor444Enabled,
            enableAudio: store.enableAudio,
            p2pSmartOpt: store.p2pSmartOpt, qualityLevel: store.qualityLevel,
            customBitrateMode: store.customBitrateMode, customRelay: store.customRelay,
            skipPrepareDisplay: isHandover && displayPreparedOnce
        )

        let prevClient = self.client
        let fresh = NativeStreamClient()
        self.client = fresh
        peripherals.attachStreamClient(
            fresh,
            mouseKeyboardEnabled: store.extPeripheralsEnabled,
            gamepadEnabled: store.extGamepadEnabled,
            relativeMouseMode: store.extMouseRelativeMode
        )
        monitorWidth = 0
        monitorHeight = 0
        prevClient.stop()

        let resolvedAuth: String = {
            if !prevClient.currentAuthToken.isEmpty { return prevClient.currentAuthToken }
            if !activeAuthToken.isEmpty { return activeAuthToken }
            return endpoint.auth
        }()
        fresh.onStatus = { msg in
            guard client === fresh else { return }
            statusText = msg
        }
        fresh.onAuthTokenRefreshed = { token in
            activeAuthToken = token
            store.updateHostAuth(endpoint, newAuth: token)
        }
        fresh.onHostCursorVisibility = { visible in
            guard client === fresh else { return }
            handleHostCursorVisibility(visible)
        }
        fresh.onStatsUpdated = { s in
            guard client === fresh else { return }
            stats = s
        }
        fresh.onMonitorDimensions = { mw, mh in
            guard client === fresh else { return }
            if mw > 0 && mh > 0 {
                monitorWidth = mw
                monitorHeight = mh
            }
        }
        fresh.onConnected = { w, h, fps, _, _, dispName, _, neg444 in
            guard client === fresh else { return }
            hostWidth = w
            hostHeight = h
            currentFps = fps
            negotiatedChroma444 = neg444
            if !dispName.isEmpty { pcDisplayName = dispName }
            displayPreparedOnce = true
            reconnectAttempts = 0
            errorMessage = nil
            isConnected = true
            sync3dCursorProbe()
            if store.inputMode == .trackpad && !(store.virtualButtonsEnabled && editingScheme.cam3d.enabled) {
                wakeHostCursor()
            }
            if store.muteHostDuringStream { Task { await sendStreamRemoteAction("mute") } }
            Task { await queryHostDisplays() }
        }
        fresh.onDisconnected = { reason, isUnexpected in
            guard client === fresh else { return }
            cursorVisWork?.cancel()
            cursorVisWork = nil
            hostCursorVisible = false
            cursorUnlockedDebounced = false
            autoHiddenByCursor = false
            isCam3dDragging = false
            negotiatedChroma444 = false
            isConnected = false
            if !handledGracefulExit && isUnexpected && store.autoReconnect && reconnectAttempts < 4 {
                reconnectAttempts += 1
                statusText = "网络波动，正在自动重连 (\(reconnectAttempts)/4)..."
                reconnectWork?.cancel()
                let work = DispatchWorkItem {
                    if !handledGracefulExit, client === fresh, let l = displayLayerRef, !isConnected, errorMessage == nil {
                        launchStream(layer: l, isHandover: true)
                    }
                }
                reconnectWork = work
                DispatchQueue.main.asyncAfter(deadline: .now() + 1.0, execute: work)
            } else {
                errorMessage = reason
            }
        }
        fresh.onReconfigApplied = { rw, rh, rfps, _, _, r444 in
            guard client === fresh else { return }
            hostWidth = rw
            hostHeight = rh
            currentFps = rfps
            negotiatedChroma444 = r444
        }
        fresh.start(endpoint: endpoint, auth: resolvedAuth, options: opts, displayLayer: layer, metalLayer: metalLayerRef)
    }

    private func restartStreamLive(isHandover: Bool) {
        guard let layer = displayLayerRef else { return }
        handoverWork?.cancel()
        handoverWork = nil
        reconnectWork?.cancel()
        reconnectWork = nil
        restartWork?.cancel()
        restartWork = nil
        negotiatedChroma444 = false
        isConnected = false
        errorMessage = nil
        statusText = isHandover ? "检测到网络切换，正在无缝重连..." : "正在应用新画质并刷新虚拟屏..."
        client.stop()
        let work = DispatchWorkItem {
            guard !handledGracefulExit else { return }
            launchStream(layer: layer, isHandover: isHandover)
        }
        restartWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15, execute: work)
    }

    private func wakeHostCursor() {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.18) {
            client.sendTrackpadMove(dx: 1, dy: 0)
            client.sendTrackpadMove(dx: -1, dy: 0)
        }
    }

    private func sync3dCursorProbe() {
        let need = store.virtualButtonsEnabled && editingScheme.cam3d.enabled && !editMode
        if !need {
            cursorVisWork?.cancel()
            cursorVisWork = nil
            cursorUnlockedDebounced = false
            autoHiddenByCursor = false
        }
        client.setNeed3dCursorProbe(need)
    }

    private func handleHostCursorVisibility(_ visible: Bool) {
        guard visible != hostCursorVisible else { return }
        hostCursorVisible = visible
        cursorVisWork?.cancel()
        cursorVisWork = nil

        guard store.virtualButtonsEnabled && editingScheme.cam3d.enabled && !editMode else {
            cursorUnlockedDebounced = false
            autoHiddenByCursor = false
            return
        }
        if !visible {
            cursorUnlockedDebounced = false
            autoHiddenByCursor = false
            client.sendNativeTouch(eventType: 0x07, pointerId: 0, nx: 0, ny: 0)
            return
        }
        func scheduleCheck(delay: TimeInterval) {
            let work = DispatchWorkItem {
                cursorVisWork = nil
                guard hostCursorVisible,
                      store.virtualButtonsEnabled,
                      editingScheme.cam3d.enabled,
                      !editMode else { return }
                if isCam3dDragging {
                    scheduleCheck(delay: 0.12)
                    return
                }
                cursorUnlockedDebounced = true
                if editingScheme.cam3d.autoHideKeys {
                    autoHiddenByCursor = true
                }
            }
            cursorVisWork = work
            DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
        }
        scheduleCheck(delay: 0.18)
    }

    private func startNetworkHandoverMonitor() {
        let mon = NWPathMonitor()
        mon.pathUpdateHandler = { path in
            let sig = "\(path.status)-\(path.usesInterfaceType(.wifi))-\(path.usesInterfaceType(.cellular))"
            DispatchQueue.main.async {
                if lastPathSignature.isEmpty {
                    lastPathSignature = sig
                    return
                }
                if sig != lastPathSignature && path.status == .satisfied && isConnected {
                    lastPathSignature = sig
                    handoverWork?.cancel()
                    let work = DispatchWorkItem {
                        restartStreamLive(isHandover: true)
                    }
                    handoverWork = work
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.45, execute: work)
                } else {
                    lastPathSignature = sig
                }
            }
        }
        mon.start(queue: DispatchQueue(label: "com.novalink.netmon"))
        pathMonitor = mon
    }

    private func stopNetworkHandoverMonitor() {
        handoverWork?.cancel()
        handoverWork = nil
        pathMonitor?.cancel()
        pathMonitor = nil
    }

    private func queryHostDisplays() async {
        guard let res = await client.callRpcAsync(path: "/api/v1/displays", body: [:], timeoutMs: 3000),
              let obj = try? JSONSerialization.jsonObject(with: res.body) as? [String: Any] else { return }
        if let pm = obj["privacyMode"] as? Bool { privacyBlackScreen = pm }
        if let dpi = obj["activeDpiScale"] as? Int, dpi >= 100 && dpi <= 250 { hostDpiScale = dpi }
        if let arr = obj["displays"] as? [[String: Any]] {
            if let v = arr.first(where: { ($0["isVirtual"] as? Bool) == true }) ?? arr.first {
                let w = (v["width"] as? Int) ?? hostWidth
                let h = (v["height"] as? Int) ?? hostHeight
                let hz = (v["hz"] as? Int) ?? currentFps
                let isVirt = (v["isVirtual"] as? Bool) ?? false
                pcDisplayName = isVirt ? "虚拟屏 (\(w)×\(h)@\(hz)Hz)" : "主显示器 (\(w)×\(h))"
            }
        }
    }

    private func sendStreamRemoteAction(_ action: String, silent: Bool = false) async {
        let res = await client.callRpcAsync(path: "/api/v1/remote-action", body: ["action": action], timeoutMs: 4000)
        guard !silent else { return }
        if let data = res?.body, let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let msg = (obj["message"] as? String) ?? (obj["error"] as? String) {
            showToast(msg)
        } else {
            showToast("已发送指令：\(action)")
        }
    }

    private func pushPhoneClipboard(paste: Bool) async {
        guard let text = UIPasteboard.general.string, !text.isEmpty else {
            showToast("手机剪贴板为空")
            return
        }
        let trimmed = String(text.prefix(32768))
        if let res = await client.callRpcAsync(path: "/api/v1/clipboard", body: ["text": trimmed, "paste": paste], timeoutMs: 2500), res.status == 200 {
            if let obj = try? JSONSerialization.jsonObject(with: res.body) as? [String: Any], let seq = (obj["seq"] as? NSNumber)?.int64Value {
                lastClipboardSeq = seq
            }
            showToast(paste ? "已同步剪贴板并粘贴到电脑" : "已同步剪贴板")
        } else if paste {
            client.sendUnicodeText(String(trimmed.prefix(1500)))
            showToast("已直发文本至电脑")
        }
    }

    private func pullHostClipboard(silent: Bool) async {
        guard let res = await client.callRpcAsync(path: "/api/v1/clipboard", body: [:], timeoutMs: 2200),
              res.status == 200,
              let obj = try? JSONSerialization.jsonObject(with: res.body) as? [String: Any],
              let text = obj["text"] as? String, !text.isEmpty else {
            if !silent { showToast("电脑剪贴板为空") }
            return
        }
        let seq = (obj["seq"] as? NSNumber)?.int64Value ?? 0
        if silent {
            if lastClipboardSeq < 0 {
                // Seed initial host clipboard sequence without overwriting phone pasteboard on connect
                lastClipboardSeq = seq
                return
            }
            if seq == lastClipboardSeq { return }
        }
        lastClipboardSeq = seq
        UIPasteboard.general.string = text
        if !silent { showToast("已将电脑剪贴板同步到手机") }
    }

    private func captureScreenshotToPhotos() {
        Task {
            try? await Task.sleep(nanoseconds: 220_000_000)
            var captured: UIImage? = nil
            // Try UltraLink M7RC tunnel first so remote screenshot works seamlessly over 5G / WAN / NAT!
            if let rpcRes = await client.callRpcAsync(path: "/api/v1/screen-wall/frame?quality=ultra", body: nil, timeoutMs: 4000),
               rpcRes.status == 200, let decoded = UIImage(data: rpcRes.body) {
                captured = decoded
            } else {
                let auth = !client.currentAuthToken.isEmpty ? client.currentAuthToken : endpoint.auth
                captured = await HostApiClient.fetchScreenWallFrame(from: endpoint, auth: auth, quality: "ultra")
            }

            guard let img = captured else {
                showToast("截屏拉取失败，请检查网络连接")
                return
            }
            PhotoAlbumSaver.save(img) { err in
                if let err = err {
                    showToast("保存相册失败：\(err.localizedDescription)")
                } else {
                    showToast("📸 远程截屏已保存到系统相册")
                }
            }
        }
    }

    private func exitGracefully(openTransferTab: Bool) {
        handledGracefulExit = true
        handoverWork?.cancel(); handoverWork = nil
        reconnectWork?.cancel(); reconnectWork = nil
        restartWork?.cancel(); restartWork = nil
        let doLock = store.lockHostOnExit
        let doUnmute = store.muteHostDuringStream && store.restoreHostAudioOnExit
        let shouldRelease = !releaseDisplaySent && displayPreparedOnce
        releaseDisplaySent = true

        let activeClient = client
        let liveAuth = !activeClient.currentAuthToken.isEmpty ? activeClient.currentAuthToken : endpoint.auth
        DispatchQueue.global(qos: .userInitiated).async {
            if doUnmute { _ = activeClient.callRpc(path: "/api/v1/remote-action", body: ["action": "unmute"], timeoutMs: 1000) }
            if doLock { _ = activeClient.callRpc(path: "/api/v1/remote-action", body: ["action": "lock"], timeoutMs: 1000) }
            if shouldRelease {
                _ = activeClient.callRpc(path: "/api/v1/release-display", body: ["reason": "user_exit", "auth": liveAuth], timeoutMs: 1200)
            }
            activeClient.stop()
        }

        if openTransferTab {
            store.selectedTransferHost = endpoint
            store.selectedTab = 3
        }
        store.activeStreamTarget = nil
        dismiss()
    }

    // MARK: - Panel & Editor Helpers

    private func openPanel(page: Int) {
        autoHideWork?.cancel()
        orbDimmed = false
        islandPanelOpen = false
        panelPage = page
        withAnimation(.timingCurve(0.22, 1.0, 0.36, 1.0, duration: 0.22)) { panelOpen = true }
        Task { await queryHostDisplays() }
    }

    private func closePanel() {
        withAnimation(.easeOut(duration: 0.18)) { panelOpen = false }
        scheduleOrbAutoHide()
    }

    private func scheduleOrbAutoHide() {
        autoHideWork?.cancel()
        orbDimmed = false
        guard store.toolbarHideMode != .never else { return }
        let w = DispatchWorkItem {
            guard !panelOpen && !editMode else { return }
            withAnimation(.easeOut(duration: 0.30)) {
                if store.toolbarHideMode == .fade3s { orbDimmed = true }
                else if store.toolbarHideMode == .edgeHandle { dockCollapsed = true }
            }
        }
        autoHideWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + 3.2, execute: w)
    }

    private func beginEditMode() {
        islandPanelOpen = false
        editSnapshot = editingScheme.items
        selectedControlId = nil
        showPropertyInspector = false
        editorTopBarCollapsed = false
        editMode = true
        sync3dCursorProbe()
    }

    private func addStaggeredControl(_ raw: ControlItem) {
        var item = raw
        if abs(item.xPct - 0.5) < 0.01 && abs(item.yPct - 0.5) < 0.01 {
            let c = editingScheme.items.count
            let ox = Float((c % 5) - 2) * 0.045
            let oy = Float(((c / 5) % 3) - 1) * 0.06
            item.xPct = max(0.12, min(0.88, 0.5 + ox))
            item.yPct = max(0.24, min(0.82, 0.5 + oy))
        }
        editingScheme.items.append(item)
        selectedControlId = item.id
    }

    private func adjustSelectedScale(_ delta: Float) {
        guard let id = selectedControlId, let idx = editingScheme.items.firstIndex(where: { $0.id == id }) else { return }
        editingScheme.items[idx].scale = max(0.50, min(2.20, editingScheme.items[idx].scale + delta))
    }

    private func toggleSelectedInvisible() {
        guard let id = selectedControlId, let idx = editingScheme.items.firstIndex(where: { $0.id == id }) else { return }
        editingScheme.items[idx].opacity = editingScheme.items[idx].isInvisibleInPlay ? 1.0 : 0.0
    }

    private func duplicateSelectedControl() {
        guard let id = selectedControlId, let src = editingScheme.items.first(where: { $0.id == id }) else { return }
        var copy = src
        copy.id = String(UUID().uuidString.prefix(8))
        copy.xPct = min(0.95, src.xPct + 0.05)
        copy.yPct = min(0.92, src.yPct + 0.06)
        editingScheme.items.append(copy)
        selectedControlId = copy.id
    }

    private func deleteSelectedControl() {
        guard let id = selectedControlId else { return }
        editingScheme.items.removeAll { $0.id == id }
        selectedControlId = nil
        showPropertyInspector = false
    }

    private func showGestureHud(_ text: String) {
        withAnimation(.easeOut(duration: 0.12)) { gestureHudText = text }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.78) {
            withAnimation(.easeOut(duration: 0.18)) {
                if gestureHudText == text { gestureHudText = nil }
            }
        }
    }

    private func showToast(_ msg: String) {
        toastMsg = msg
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.2) {
            if toastMsg == msg { toastMsg = nil }
        }
    }
}

private final class PhotoAlbumSaver: NSObject {
    private static var activeSavers: Set<PhotoAlbumSaver> = []
    private let completion: (Error?) -> Void

    private init(completion: @escaping (Error?) -> Void) {
        self.completion = completion
    }

    static func save(_ image: UIImage, completion: @escaping (Error?) -> Void) {
        let saver = PhotoAlbumSaver(completion: completion)
        activeSavers.insert(saver)
        UIImageWriteToSavedPhotosAlbum(image, saver, #selector(image(_:didFinishSavingWithError:contextInfo:)), nil)
    }

    @objc private func image(_ image: UIImage, didFinishSavingWithError error: Error?, contextInfo: UnsafeMutableRawPointer?) {
        DispatchQueue.main.async {
            self.completion(error)
            Self.activeSavers.remove(self)
        }
    }
}

private struct CutoutSafeModifier: ViewModifier {
    let avoidCutout: Bool
    func body(content: Content) -> some View {
        if avoidCutout { content } else { content.ignoresSafeArea() }
    }
}

private struct HoldMouseButtonPill: View {
    let title: String
    let button: UInt8
    let client: NativeStreamClient
    @State private var isDown = false

    var body: some View {
        Text(title)
            .font(.caption2.bold())
            .foregroundColor(.white)
            .padding(.horizontal, 11)
            .frame(minHeight: 34)
            .background(RoundedRectangle(cornerRadius: 9, style: .continuous).fill(isDown ? NovaTheme.accent : Color.white.opacity(0.14)))
            .contentShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in
                        if !isDown {
                            isDown = true
                            client.sendMouseButton(down: true, button: button)
                        }
                    }
                    .onEnded { _ in
                        if isDown {
                            isDown = false
                            client.sendMouseButton(down: false, button: button)
                        }
                    }
            )
            .onDisappear {
                if isDown {
                    isDown = false
                    client.sendMouseButton(down: false, button: button)
                }
            }
    }
}

// MARK: - Pure UIKit Physical-Edge Draggable Floating Menu Orb & Edge Capsule Handle
// Guarantees 100% reliable tapping above UIKit video/virtual-controls layers and true 0pt physical-edge snapping!

private struct FloatingMenuOrbRepresentable: UIViewRepresentable {
    let hidden: Bool
    let collapsed: Bool
    let dimmed: Bool
    let hapticEnabled: Bool
    let onTap: () -> Void
    let onDragStarted: () -> Void
    let onDragEnded: () -> Void

    func makeUIView(context: Context) -> FloatingMenuOrbOverlayView {
        let v = FloatingMenuOrbOverlayView()
        updateUIView(v, context: context)
        return v
    }

    func updateUIView(_ uiView: FloatingMenuOrbOverlayView, context: Context) {
        uiView.isHidden = hidden
        uiView.hapticEnabled = hapticEnabled
        uiView.onTap = onTap
        uiView.onDragStarted = onDragStarted
        uiView.onDragEnded = onDragEnded
        uiView.applyAppearance(collapsed: collapsed, dimmed: dimmed)
    }
}

private final class FloatingMenuOrbOverlayView: UIView {
    var hapticEnabled: Bool = true
    var onTap: (() -> Void)?
    var onDragStarted: (() -> Void)?
    var onDragEnded: (() -> Void)?

    private let orbView = OrbHandleView()
    private var isDockedLeft: Bool = false
    private var normY: CGFloat = 0.50
    private var isCollapsedMode: Bool = false
    private var isDimmedMode: Bool = false
    private var isDragging: Bool = false
    private var lastBoundsSize: CGSize = .zero

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false
        isMultipleTouchEnabled = true
        isExclusiveTouch = false

        orbView.owner = self
        addSubview(orbView)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        guard !isHidden, alpha >= 0.01 else { return nil }
        // Generous hit area around the orb/edge pill so tapping on the screen edge is always effortless
        let padX: CGFloat = isCollapsedMode ? 18 : 12
        let padY: CGFloat = 12
        if orbView.frame.insetBy(dx: -padX, dy: -padY).contains(point) {
            return orbView
        }
        return nil
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.size != lastBoundsSize && bounds.width > 20 && bounds.height > 20 {
            lastBoundsSize = bounds.size
            if !isDragging {
                snapToEdge(animated: false)
            }
        }
    }

    override func safeAreaInsetsDidChange() {
        super.safeAreaInsetsDidChange()
        if !isDragging && bounds.width > 20 && bounds.height > 20 {
            snapToEdge(animated: true)
        }
    }

    func applyAppearance(collapsed: Bool, dimmed: Bool) {
        let changed = (collapsed != isCollapsedMode || dimmed != isDimmedMode)
        isCollapsedMode = collapsed
        isDimmedMode = dimmed
        orbView.updateVisual(collapsed: collapsed, dockedLeft: isDockedLeft, dimmed: dimmed)
        if changed && !isDragging && bounds.width > 20 {
            snapToEdge(animated: true)
        }
    }

    func handleDragBegan() {
        isDragging = true
        isDimmedMode = false
        orbView.updateVisual(collapsed: false, dockedLeft: isDockedLeft, dimmed: false)
        if orbView.bounds.width < 40 {
            let c = orbView.center
            orbView.bounds = CGRect(x: 0, y: 0, width: 42, height: 42)
            orbView.center = c
        }
        onDragStarted?()
    }

    func handleDragMoved(to rawCenter: CGPoint) {
        guard bounds.width > 20, bounds.height > 20 else { return }
        let halfW = orbView.bounds.width * 0.5
        let halfH = orbView.bounds.height * 0.5
        let cx = max(halfW, min(bounds.width - halfW, rawCenter.x))
        let cy = max(halfH + 8, min(bounds.height - halfH - 8, rawCenter.y))
        orbView.center = CGPoint(x: cx, y: cy)
    }

    func handleDragEnded(wasTap: Bool) {
        isDragging = false
        if wasTap {
            if hapticEnabled {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
            }
            onTap?()
            return
        }
        if bounds.width > 20 && bounds.height > 20 {
            isDockedLeft = orbView.center.x < bounds.width * 0.5
            normY = max(0.08, min(0.92, orbView.center.y / bounds.height))
        }
        orbView.updateVisual(collapsed: isCollapsedMode, dockedLeft: isDockedLeft, dimmed: isDimmedMode)
        snapToEdge(animated: true)
        onDragEnded?()
    }

    private func snapToEdge(animated: Bool) {
        guard bounds.width > 20, bounds.height > 20 else { return }
        let insets = safeAreaInsets
        let targetSize: CGSize = isCollapsedMode ? CGSize(width: 8, height: 56) : CGSize(width: 44, height: 44)
        let halfW = targetSize.width * 0.5
        let halfH = targetSize.height * 0.5

        // Snap TRUE flush to the physical left/right screen edge (iOS mirrors horizontal safeAreaInsets on BOTH sides in landscape!)
        let edgeInset: CGFloat = isCollapsedMode ? 0 : (isDimmedMode ? -8 : 2)
        let targetX: CGFloat = isDockedLeft ? (edgeInset + halfW) : (bounds.width - edgeInset - halfW)

        let minTop = max(insets.top + 10, 18) + halfH
        let maxBot = bounds.height - max(insets.bottom + 10, 18) - halfH
        var targetY: CGFloat = max(minTop, min(max(minTop, maxBot), normY * bounds.height))

        // Only dodge the Dynamic Island / notch vertical zone on the ONE side that actually has the camera cutout!
        let orient = window?.windowScene?.interfaceOrientation ?? .unknown
        let hasHorizontalCutout = (insets.left > 30 || insets.right > 30)
        let isCutoutSide: Bool = {
            guard hasHorizontalCutout else { return false }
            if orient == .landscapeRight { return isDockedLeft }
            if orient == .landscapeLeft { return !isDockedLeft }
            return false
        }()
        if isCutoutSide {
            let midY = bounds.height * 0.5
            let islandHalfH: CGFloat = 72
            if abs(targetY - midY) < (islandHalfH + halfH) {
                let aboveY = midY - islandHalfH - halfH - 4
                let belowY = midY + islandHalfH + halfH + 4
                if targetY <= midY && aboveY >= minTop {
                    targetY = aboveY
                } else if belowY <= maxBot {
                    targetY = belowY
                } else if aboveY >= minTop {
                    targetY = aboveY
                }
            }
        }

        let apply = {
            self.orbView.bounds = CGRect(origin: .zero, size: targetSize)
            self.orbView.center = CGPoint(x: targetX, y: targetY)
            self.orbView.alpha = self.isDimmedMode && !self.isCollapsedMode ? 0.52 : 1.0
            self.orbView.setNeedsLayout()
            self.orbView.layoutIfNeeded()
        }

        if animated {
            UIView.animate(withDuration: 0.24, delay: 0, usingSpringWithDamping: 0.78, initialSpringVelocity: 0.6, options: [.allowUserInteraction], animations: apply)
        } else {
            apply()
        }
    }

    private final class OrbHandleView: UIView {
        weak var owner: FloatingMenuOrbOverlayView?
        private let glassView = UIVisualEffectView(effect: NovaTheme.makeGlassVisualEffect(clear: false, interactive: true, dark: true, tintColor: UIColor(red: 0.06, green: 0.12, blue: 0.25, alpha: 0.45)))
        private let gradientLayer = CAGradientLayer()
        private let iconView = UIImageView()
        private weak var activeTouch: UITouch?
        private var downInOwner: CGPoint = .zero
        private var startCenter: CGPoint = .zero
        private var didDrag: Bool = false
        private var isCollapsed = false
        private var isDockedLeft = false

        override init(frame: CGRect) {
            super.init(frame: CGRect(x: 0, y: 0, width: 44, height: 44))
            isUserInteractionEnabled = true
            isExclusiveTouch = true

            glassView.isUserInteractionEnabled = false
            addSubview(glassView)

            gradientLayer.startPoint = CGPoint(x: 0, y: 0)
            gradientLayer.endPoint = CGPoint(x: 1, y: 1)
            layer.insertSublayer(gradientLayer, at: 1)

            let cfg = UIImage.SymbolConfiguration(pointSize: 16, weight: .bold)
            iconView.image = UIImage(systemName: "slider.horizontal.3", withConfiguration: cfg)
            iconView.tintColor = .white
            iconView.contentMode = .center
            addSubview(iconView)

            layer.shadowColor = UIColor.black.cgColor
            layer.shadowOpacity = 0.28
            layer.shadowRadius = 6
            layer.shadowOffset = CGSize(width: 0, height: 2)

            updateVisual(collapsed: false, dockedLeft: false, dimmed: false)
        }

        required init?(coder: NSCoder) { fatalError() }

        override func layoutSubviews() {
            super.layoutSubviews()
            glassView.frame = bounds
            gradientLayer.frame = bounds
            iconView.frame = bounds
            if isCollapsed {
                layer.cornerRadius = 4
                layer.maskedCorners = isDockedLeft
                    ? [.layerMaxXMinYCorner, .layerMaxXMaxYCorner]
                    : [.layerMinXMinYCorner, .layerMinXMaxYCorner]
                gradientLayer.cornerRadius = 4
                gradientLayer.maskedCorners = layer.maskedCorners
                glassView.layer.cornerRadius = 4
                glassView.layer.maskedCorners = layer.maskedCorners
                glassView.clipsToBounds = true
            } else {
                let r = min(bounds.width, bounds.height) * 0.5
                layer.cornerRadius = r
                layer.maskedCorners = [.layerMinXMinYCorner, .layerMaxXMinYCorner, .layerMinXMaxYCorner, .layerMaxXMaxYCorner]
                gradientLayer.cornerRadius = r
                gradientLayer.maskedCorners = layer.maskedCorners
                NovaTheme.applyGlassCorners(to: glassView, radius: r, capsule: true)
            }
        }

        func updateVisual(collapsed: Bool, dockedLeft: Bool, dimmed: Bool) {
            isCollapsed = collapsed
            isDockedLeft = dockedLeft
            if collapsed {
                glassView.isHidden = true
                gradientLayer.isHidden = false
                gradientLayer.colors = [
                    UIColor(red: 0.231, green: 0.510, blue: 0.965, alpha: 0.92).cgColor,
                    UIColor(red: 0.024, green: 0.714, blue: 0.831, alpha: 0.92).cgColor
                ]
                layer.borderWidth = 0
                iconView.isHidden = true
            } else {
                glassView.isHidden = false
                gradientLayer.isHidden = true
                layer.borderWidth = NovaTheme.isIOS26OrLater ? 0 : 1.1
                layer.borderColor = UIColor(red: 0.220, green: 0.741, blue: 0.973, alpha: dimmed ? 0.40 : 0.70).cgColor
                iconView.isHidden = false
            }
            setNeedsLayout()
        }

        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
            guard activeTouch == nil, let t = touches.first, let owner = owner else { return }
            activeTouch = t
            downInOwner = t.location(in: owner)
            startCenter = center
            didDrag = false
            UIView.animate(withDuration: 0.07) { self.transform = CGAffineTransform(scaleX: 0.90, y: 0.90) }
            owner.handleDragBegan()
        }

        override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
            guard let at = activeTouch, touches.contains(at), let owner = owner else { return }
            let cur = at.location(in: owner)
            let dx = cur.x - downInOwner.x
            let dy = cur.y - downInOwner.y
            if !didDrag && hypot(dx, dy) > 8 {
                didDrag = true
            }
            if didDrag {
                owner.handleDragMoved(to: CGPoint(x: startCenter.x + dx, y: startCenter.y + dy))
            }
        }

        override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
            guard let at = activeTouch, touches.contains(at), let owner = owner else { return }
            activeTouch = nil
            let wasTap = !didDrag
            UIView.animate(withDuration: 0.12) { self.transform = .identity }
            owner.handleDragEnded(wasTap: wasTap)
        }

        override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
            guard let at = activeTouch, touches.contains(at), let owner = owner else { return }
            activeTouch = nil
            UIView.animate(withDuration: 0.12) { self.transform = .identity }
            owner.handleDragEnded(wasTap: false)
        }
    }
}

// MARK: - Hidden Native iOS UIKeyInput View (Full Chinese Pinyin / English IME -> Windows Unicode)

private struct HiddenImeInputRepresentable: UIViewRepresentable {
    let triggerCount: Int
    let onText: (String) -> Void
    let onBackspace: () -> Void
    let onEnter: () -> Void

    func makeUIView(context: Context) -> HiddenImeKeyView {
        let v = HiddenImeKeyView()
        v.onText = onText
        v.onBackspace = onBackspace
        v.onEnter = onEnter
        return v
    }

    func updateUIView(_ uiView: HiddenImeKeyView, context: Context) {
        uiView.onText = onText
        uiView.onBackspace = onBackspace
        uiView.onEnter = onEnter
        if uiView.lastTriggerCount != triggerCount {
            uiView.lastTriggerCount = triggerCount
            DispatchQueue.main.async {
                if uiView.isFirstResponder { uiView.resignFirstResponder() }
                else { uiView.becomeFirstResponder() }
            }
        }
    }

    final class HiddenImeKeyView: UIView, UIKeyInput {
        var lastTriggerCount: Int = 0
        var onText: ((String) -> Void)?
        var onBackspace: (() -> Void)?
        var onEnter: (() -> Void)?

        override var canBecomeFirstResponder: Bool { true }
        var hasText: Bool { true }
        func insertText(_ text: String) {
            if text == "\n" { onEnter?() }
            else if !text.isEmpty { onText?(text) }
        }
        func deleteBackward() { onBackspace?() }
    }
}

// MARK: - Hardware Video Display + Full Trackpad / Multi-Touch / 3D Camera / Magnifier Surface

private struct StreamVideoCanvasRepresentable: UIViewRepresentable {
    let client: NativeStreamClient
    let inputMode: TouchControlMode
    let scaleMode: VideoScaleMode
    let hostWidth: Int
    let hostHeight: Int
    let monitorWidth: Int
    let monitorHeight: Int
    let trackpadConfig: TrackpadConfig
    let hapticEnabled: Bool
    let cam3dConfig: Cam3dConfig
    let virtualKeysActive: Bool
    let cursorUnlocked: Bool
    let rightClickOverride: Bool
    let magnifierState: (active: Bool, nx: CGFloat, ny: CGFloat)
    let onCam3dDragStateChanged: (Bool) -> Void
    let onGestureFeedback: (String) -> Void
    let trueColor444Active: Bool
    let onLayerReady: (AVSampleBufferDisplayLayer, CAMetalLayer) -> Void

    func makeUIView(context: Context) -> StreamCanvasUIView {
        let v = StreamCanvasUIView()
        updateUIView(v, context: context)
        DispatchQueue.main.async { onLayerReady(v.displayLayer, v.metalLayer) }
        return v
    }

    func updateUIView(_ uiView: StreamCanvasUIView, context: Context) {
        uiView.client = client
        uiView.inputMode = inputMode
        uiView.scaleMode = scaleMode
        uiView.hostWidth = hostWidth
        uiView.hostHeight = hostHeight
        uiView.monitorWidth = monitorWidth
        uiView.monitorHeight = monitorHeight
        uiView.trueColor444Active = trueColor444Active
        uiView.trackpad.client = client
        uiView.trackpad.config = trackpadConfig
        uiView.trackpad.hapticEnabled = hapticEnabled
        uiView.trackpad.onGestureFeedback = onGestureFeedback
        uiView.cam3dConfig = cam3dConfig
        uiView.virtualKeysActive = virtualKeysActive
        uiView.cursorUnlocked = cursorUnlocked
        uiView.rightClickOverride = rightClickOverride
        uiView.onCam3dDragStateChanged = onCam3dDragStateChanged
        uiView.applyMagnifier(active: magnifierState.active, nx: magnifierState.nx, ny: magnifierState.ny)
    }
}

private final class StreamCanvasUIView: UIView {
    let displayLayer = AVSampleBufferDisplayLayer()
    let metalLayer = CAMetalLayer()

    weak var client: NativeStreamClient?
    var trueColor444Active: Bool = false {
        didSet {
            if trueColor444Active != oldValue {
                CATransaction.begin()
                CATransaction.setDisableActions(true)
                metalLayer.isHidden = !trueColor444Active
                CATransaction.commit()
            }
        }
    }
    var inputMode: TouchControlMode = .trackpad
    var scaleMode: VideoScaleMode = .stretchFill {
        didSet { if scaleMode != oldValue { updateVideoLayout() } }
    }
    var hostWidth: Int = 2560 {
        didSet { if hostWidth != oldValue { updateVideoLayout() } }
    }
    var hostHeight: Int = 1440 {
        didSet { if hostHeight != oldValue { updateVideoLayout() } }
    }
    var monitorWidth: Int = 0 {
        didSet { if monitorWidth != oldValue { updateVideoLayout() } }
    }
    var monitorHeight: Int = 0 {
        didSet { if monitorHeight != oldValue { updateVideoLayout() } }
    }
    let trackpad = WindowsTrackpadEngine(config: TrackpadConfig())
    var cam3dConfig = Cam3dConfig()
    var virtualKeysActive = false
    var cursorUnlocked = false
    var rightClickOverride = false
    var onCam3dDragStateChanged: ((Bool) -> Void)?

    // 3D Camera Control tracking
    private weak var camTouch: UITouch?
    private var camDownPt: CGPoint = .zero
    private var camLastPt: CGPoint = .zero
    private var camMoved = false
    private var camHeldBtn: UInt8 = 0
    private var camRemX: CGFloat = 0
    private var camRemY: CGFloat = 0

    // Native Multi-Touch pointer ID mapping
    private var touchIdMap: [UITouch: Int32] = [:]
    private var nextTouchId: Int32 = 1

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        clipsToBounds = true
        isMultipleTouchEnabled = true
        isExclusiveTouch = false
        displayLayer.videoGravity = .resize
        displayLayer.backgroundColor = UIColor.black.cgColor
        layer.addSublayer(displayLayer)
        metalLayer.backgroundColor = UIColor.black.cgColor
        metalLayer.isHidden = true
        layer.addSublayer(metalLayer)
        updateVideoLayout()
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        updateVideoLayout()
    }

    private var aspectDimensions: (Int, Int) {
        if monitorWidth > 0 && monitorHeight > 0 {
            return (monitorWidth, monitorHeight)
        }
        return (hostWidth, hostHeight)
    }

    /// Prevents severe stretching when rotating to portrait while streaming a landscape desktop
    /// (or vice versa): auto-protects `.stretchFill` with `.aspectFit` on orientation mismatch.
    private var effectiveScaleMode: VideoScaleMode {
        let bw = bounds.width, bh = bounds.height
        let (aw, ah) = aspectDimensions
        guard bw > 1, bh > 1, aw > 0, ah > 0 else { return scaleMode }
        let orientationMismatch = (aw > ah) != (bw > bh)
        if scaleMode == .stretchFill && orientationMismatch {
            return .aspectFit
        }
        return scaleMode
    }

    private func updateVideoLayout() {
        let rect = videoRect()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        if displayLayer.videoGravity != .resize {
            displayLayer.videoGravity = .resize
        }
        if displayLayer.frame != rect {
            displayLayer.frame = rect
        }
        if metalLayer.frame != rect {
            metalLayer.frame = rect
            let scale = window?.screen.scale ?? UIScreen.main.scale
            metalLayer.contentsScale = scale
            metalLayer.drawableSize = CGSize(width: max(1, rect.width * scale), height: max(1, rect.height * scale))
        }
        CATransaction.commit()
    }

    func applyMagnifier(active: Bool, nx: CGFloat, ny: CGFloat) {
        if active {
            let dx = (0.5 - nx) * bounds.width
            let dy = (0.5 - ny) * bounds.height
            let t = CGAffineTransform(translationX: dx, y: dy).scaledBy(x: 2.0, y: 2.0)
            UIView.animate(withDuration: 0.09) { self.transform = t }
        } else if transform != .identity {
            UIView.animate(withDuration: 0.12) { self.transform = .identity }
        }
    }

    private func videoRect() -> CGRect {
        let bw = bounds.width, bh = bounds.height
        let (aw, ah) = aspectDimensions
        guard bw > 1, bh > 1, aw > 0, ah > 0 else { return bounds }
        let mode = effectiveScaleMode
        if mode == .stretchFill { return bounds }
        let aspect = CGFloat(aw) / CGFloat(ah)
        let w: CGFloat, h: CGFloat
        if (mode == .aspectFit && bw / bh > aspect) || (mode == .cropFill && bw / bh < aspect) {
            h = bh; w = h * aspect
        } else {
            w = bw; h = w / aspect
        }
        return CGRect(x: (bw - w) * 0.5, y: (bh - h) * 0.5, width: w, height: h)
    }

    private func normalizedCoord(for pt: CGPoint) -> (Float, Float) {
        let r = videoRect()
        let nx = max(0, min(1, Float((pt.x - r.minX) / max(1, r.width))))
        let ny = max(0, min(1, Float((pt.y - r.minY) / max(1, r.height))))
        return (nx, ny)
    }

    private var is3dCameraActive: Bool {
        cam3dConfig.enabled && virtualKeysActive && !cursorUnlocked
    }

    private func in3dRegion(_ pt: CGPoint) -> Bool {
        cam3dConfig.region == 0 || pt.x >= bounds.width * 0.5
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        // Priority 1: Right-Click Mode Override
        if rightClickOverride, let first = touches.first {
            let (nx, ny) = normalizedCoord(for: first.location(in: self))
            client?.sendMousePosition(x: Int16(clamping: Int(round(nx * Float(hostWidth)))), y: Int16(clamping: Int(round(ny * Float(hostHeight)))), refW: Int16(clamping: hostWidth), refH: Int16(clamping: hostHeight), reliable: true)
            client?.sendMouseButton(down: true, button: 3)
            return
        }

        // Priority 2: Pro 3D Camera Control
        if is3dCameraActive {
            for t in touches {
                let pt = t.location(in: self)
                if camTouch == nil && in3dRegion(pt) {
                    camTouch = t
                    camDownPt = pt
                    camLastPt = pt
                    camMoved = false
                    camHeldBtn = 0
                    camRemX = 0; camRemY = 0
                    onCam3dDragStateChanged?(true)
                }
            }
            return
        }

        // Priority 3: Native Multi-Touch (Windows Touch Injection)
        if inputMode == .nativeTouch || cursorUnlocked {
            for t in touches {
                let pid = nextTouchId; nextTouchId &+= 1
                touchIdMap[t] = pid
                let (nx, ny) = normalizedCoord(for: t.location(in: self))
                client?.sendNativeTouch(eventType: 0x01, pointerId: pid, nx: nx, ny: ny)
            }
            return
        }

        // Priority 4: Windows 10/11 Precision Trackpad Engine
        trackpad.touchesBegan(touches, in: self, event: event)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        if rightClickOverride { return }

        if is3dCameraActive {
            if let ct = camTouch, touches.contains(ct) {
                let pt = ct.location(in: self)
                if !camMoved && hypot(pt.x - camDownPt.x, pt.y - camDownPt.y) > 4 {
                    camMoved = true
                    let btn: UInt8 = (cam3dConfig.triggerMode == 1) ? 1 : (cam3dConfig.triggerMode == 2 ? 3 : (cam3dConfig.triggerMode == 3 ? 2 : 0))
                    if btn != 0 {
                        camHeldBtn = btn
                        client?.sendMouseButton(down: true, button: btn)
                    }
                }
                camRemX += (pt.x - camLastPt.x) * 1.45 * CGFloat(cam3dConfig.sensX)
                camRemY += (pt.y - camLastPt.y) * 1.45 * CGFloat(cam3dConfig.sensY)
                camLastPt = pt
                let ix = Int(round(camRemX)), iy = Int(round(camRemY))
                if ix != 0 || iy != 0 {
                    camRemX -= CGFloat(ix); camRemY -= CGFloat(iy)
                    client?.sendMouseMove(dx: Int16(clamping: max(-32000, min(32000, ix))), dy: Int16(clamping: max(-32000, min(32000, iy))))
                }
            }
            return
        }

        if inputMode == .nativeTouch || cursorUnlocked {
            for t in touches {
                guard let pid = touchIdMap[t] else { continue }
                let (nx, ny) = normalizedCoord(for: t.location(in: self))
                client?.sendNativeTouch(eventType: 0x03, pointerId: pid, nx: nx, ny: ny)
            }
            return
        }

        trackpad.touchesMoved(touches, in: self, event: event)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        if rightClickOverride {
            client?.sendMouseButton(down: false, button: 3)
            return
        }

        if is3dCameraActive || camTouch != nil {
            if let ct = camTouch, touches.contains(ct) {
                // Pointer handoff to another finger still in 3D region (scoped to this view so virtual button touches are never stolen)
                let remaining = (event?.touches(for: self) ?? []).filter { $0 != ct && $0.phase != .ended && $0.phase != .cancelled && in3dRegion($0.location(in: self)) }
                if let next = remaining.first {
                    camTouch = next
                    camLastPt = next.location(in: self)
                    return
                }
                camTouch = nil
                onCam3dDragStateChanged?(false)
                if camHeldBtn != 0 {
                    client?.sendMouseButton(down: false, button: camHeldBtn)
                    camHeldBtn = 0
                } else if !camMoved && !cam3dConfig.disableBgClick {
                    client?.sendMouseButton(down: true, button: 1)
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.055) { [weak self] in
                        self?.client?.sendMouseButton(down: false, button: 1)
                    }
                }
            }
            return
        }

        if !touchIdMap.isEmpty {
            for t in touches {
                guard let pid = touchIdMap.removeValue(forKey: t) else { continue }
                let (nx, ny) = normalizedCoord(for: t.location(in: self))
                client?.sendNativeTouch(eventType: 0x02, pointerId: pid, nx: nx, ny: ny)
            }
            return
        }

        trackpad.touchesEnded(touches, in: self, event: event)
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        if camHeldBtn != 0 {
            client?.sendMouseButton(down: false, button: camHeldBtn)
            camHeldBtn = 0
        }
        camTouch = nil
        onCam3dDragStateChanged?(false)
        if !touchIdMap.isEmpty {
            for t in touches {
                guard let pid = touchIdMap.removeValue(forKey: t) else { continue }
                let (nx, ny) = normalizedCoord(for: t.location(in: self))
                client?.sendNativeTouch(eventType: 0x04, pointerId: pid, nx: nx, ny: ny)
            }
        }
        trackpad.touchesCancelled(touches, in: self, event: event)
    }
}
