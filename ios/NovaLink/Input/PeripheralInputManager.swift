import Foundation
import GameController
import Combine

public enum PeripheralKind: String {
    case mouse
    case keyboard
    case gamepad
}

public struct DetectedPeripheral: Identifiable, Equatable {
    public let id: String
    public let kind: PeripheralKind
    public let name: String
    public let detail: String
    public let badge: String

    public var sfSymbol: String {
        switch kind {
        case .mouse: return "computermouse.fill"
        case .keyboard: return "keyboard.fill"
        case .gamepad: return "gamecontroller.fill"
        }
    }

    public var iconEmoji: String {
        switch kind {
        case .mouse: return "🖱"
        case .keyboard: return "⌨"
        case .gamepad: return "🎮"
        }
    }
}

/// Native iOS / iPadOS External Hardware Peripheral Engine (Apple GameController Framework):
/// - Real-time auto-detection & hot-plug notifications for Bluetooth / USB-C Mice (GCMouse),
///   Physical Keyboards (GCKeyboard), and Xbox / PlayStation / Switch / MFi Gamepads (GCController).
/// - Forwards true hardware GCMouse relative deltas, 5 mouse buttons (incl. auxiliary side buttons),
///   and 2D horizontal/vertical scroll wheels directly into NativeStreamClient.
/// - Translates full USB HID Usage Page 0x07 GCKeyCode events into Windows VK codes.
/// - Translates external Gamepad sticks, D-Pad, triggers, and buttons into remote controls.
@MainActor
public final class PeripheralInputManager: ObservableObject {
    public static let shared = PeripheralInputManager()

    @Published public private(set) var devices: [DetectedPeripheral] = []
    public var onHotPlugToast: ((String) -> Void)?

    public var mouseKeyboardEnabled: Bool = true
    public var gamepadEnabled: Bool = true
    public var relativeMouseMode: Bool = false

    private weak var activeClient: NativeStreamClient?
    private var observers: [NSObjectProtocol] = []
    private var gpTimer: Timer?
    private var gpRightX: Float = 0
    private var gpRightY: Float = 0
    private var gpHeldMask: UInt8 = 0
    private var gpLeftDown: Bool = false
    private var gpRightDown: Bool = false

    private init() {
        setupNotifications()
        refreshDevices(announce: false)
    }

    public func attachStreamClient(
        _ client: NativeStreamClient,
        mouseKeyboardEnabled: Bool,
        gamepadEnabled: Bool,
        relativeMouseMode: Bool
    ) {
        self.activeClient = client
        self.mouseKeyboardEnabled = mouseKeyboardEnabled
        self.gamepadEnabled = gamepadEnabled
        self.relativeMouseMode = relativeMouseMode
        refreshDevices(announce: false)
        bindAllConnectedHardware()
    }

    public func updateStreamOptions(mouseKeyboardEnabled: Bool, gamepadEnabled: Bool, relativeMouseMode: Bool) {
        self.mouseKeyboardEnabled = mouseKeyboardEnabled
        self.gamepadEnabled = gamepadEnabled
        self.relativeMouseMode = relativeMouseMode
        if !gamepadEnabled {
            releaseGamepadInputs()
        }
    }

    public func detachStreamClient() {
        releaseGamepadInputs()
        gpTimer?.invalidate()
        gpTimer = nil
        unbindAllHardwareHandlers()
        activeClient = nil
        onHotPlugToast = nil
    }

    private func setupNotifications() {
        let nc = NotificationCenter.default
        let names: [Notification.Name] = [
            .GCMouseDidConnect, .GCMouseDidDisconnect,
            .GCKeyboardDidConnect, .GCKeyboardDidDisconnect,
            .GCControllerDidConnect, .GCControllerDidDisconnect
        ]
        for name in names {
            let token = nc.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor [weak self] in
                    if name == .GCControllerDidDisconnect {
                        self?.releaseGamepadInputs()
                    }
                    self?.refreshDevices(announce: true)
                    if self?.activeClient != nil {
                        self?.bindAllConnectedHardware()
                    }
                }
            }
            observers.append(token)
        }
    }

    public func refreshDevices(announce: Bool) {
        let prev = devices
        var found: [DetectedPeripheral] = []

        // 1. External Mice (Bluetooth / USB-C / Magic Trackpad)
        for (idx, m) in GCMouse.mice().enumerated() {
            let name = (m.vendorName?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 } ?? "外接鼠标 \(idx + 1)"
            let auxCount = m.mouseInput?.auxiliaryButtons?.count ?? 0
            let det = auxCount > 0 ? "含 \(auxCount) 个侧键 · 2D 滚轮 · 原生位移" : "蓝牙 / USB-C 指针 · 2D 滚轮"
            found.append(DetectedPeripheral(
                id: "mouse_\(ObjectIdentifier(m).hashValue)",
                kind: .mouse,
                name: name,
                detail: det,
                badge: "Raw 透传"
            ))
        }

        // 2. External Physical Keyboard (Bluetooth / Magic Keyboard / USB-C)
        if let kb = GCKeyboard.coalesced {
            let name = (kb.vendorName?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 } ?? "外接物理键盘"
            found.append(DetectedPeripheral(
                id: "kbd_\(ObjectIdentifier(kb).hashValue)",
                kind: .keyboard,
                name: name,
                detail: "完整 HID 键位 · 支持组合键与功能键",
                badge: "键码透传"
            ))
        }

        // 3. External Gamepads (Xbox / DualSense / Switch Pro / MFi / Backbone)
        for (idx, c) in GCController.controllers().enumerated() {
            guard c.extendedGamepad != nil else { continue }
            let name = (c.vendorName?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 } ?? "外接游戏手柄 \(idx + 1)"
            let cat = c.productCategory.isEmpty ? "蓝牙 / USB-C 手柄" : c.productCategory
            found.append(DetectedPeripheral(
                id: "pad_\(ObjectIdentifier(c).hashValue)",
                kind: .gamepad,
                name: name,
                detail: "\(cat) · 摇杆与扳机即插即用",
                badge: "手柄就绪"
            ))
        }

        devices = found

        if announce && !prev.isEmpty || (announce && !found.isEmpty) {
            let prevIds = Set(prev.map(\.id))
            let curIds = Set(found.map(\.id))
            if let added = found.first(where: { !prevIds.contains($0.id) }) {
                onHotPlugToast?("🔌 自动识别外设：\(added.iconEmoji) \(added.name)（已启用透传）")
            } else if let removed = prev.first(where: { !curIds.contains($0.id) }) {
                onHotPlugToast?("🔌 外设已断开：\(removed.name)")
            }
        }
    }

    private func bindAllConnectedHardware() {
        // 1. Bind all GCMouse devices
        for m in GCMouse.mice() {
            guard let mi = m.mouseInput else { continue }
            mi.mouseMovedHandler = { [weak self] _, dx, dy in
                Task { @MainActor [weak self] in
                    guard let self = self, self.mouseKeyboardEnabled, let c = self.activeClient, c.isConnected else { return }
                    let ix = Int16(clamping: Int(round(dx)))
                    let iy = Int16(clamping: Int(round(-dy))) // Invert Apple Y-up -> Windows Y-down
                    guard ix != 0 || iy != 0 else { return }
                    if self.relativeMouseMode {
                        c.sendMouseMove(dx: ix, dy: iy)
                    } else {
                        c.sendTrackpadMove(dx: ix, dy: iy)
                    }
                }
            }
            mi.leftButton.pressedChangedHandler = { [weak self] _, _, pressed in
                Task { @MainActor [weak self] in
                    guard let self = self, self.mouseKeyboardEnabled, let c = self.activeClient, c.isConnected else { return }
                    c.sendMouseButton(down: pressed, button: 1)
                }
            }
            mi.middleButton?.pressedChangedHandler = { [weak self] _, _, pressed in
                Task { @MainActor [weak self] in
                    guard let self = self, self.mouseKeyboardEnabled, let c = self.activeClient, c.isConnected else { return }
                    c.sendMouseButton(down: pressed, button: 2)
                }
            }
            mi.rightButton?.pressedChangedHandler = { [weak self] _, _, pressed in
                Task { @MainActor [weak self] in
                    guard let self = self, self.mouseKeyboardEnabled, let c = self.activeClient, c.isConnected else { return }
                    c.sendMouseButton(down: pressed, button: 3)
                }
            }
            if let aux = mi.auxiliaryButtons {
                for (i, btn) in aux.prefix(2).enumerated() {
                    let protoBtn: UInt8 = (i == 0) ? 4 : 5
                    btn.pressedChangedHandler = { [weak self] _, _, pressed in
                        Task { @MainActor [weak self] in
                            guard let self = self, self.mouseKeyboardEnabled, let c = self.activeClient, c.isConnected else { return }
                            c.sendMouseButton(down: pressed, button: protoBtn)
                        }
                    }
                }
            }
            mi.scroll.valueChangedHandler = { [weak self] _, xVal, yVal in
                Task { @MainActor [weak self] in
                    guard let self = self, self.mouseKeyboardEnabled, let c = self.activeClient, c.isConnected else { return }
                    let dy = Int16(clamping: Int(round(yVal * 120.0)))
                    let dx = Int16(clamping: Int(round(xVal * 120.0)))
                    if dy != 0 || dx != 0 {
                        c.sendMouseScroll(dy: dy, dx: dx)
                    }
                }
            }
        }

        // 2. Bind coalesced physical GCKeyboard
        if let ki = GCKeyboard.coalesced?.keyboardInput {
            ki.keyChangedHandler = { [weak self] _, _, keyCode, pressed in
                Task { @MainActor [weak self] in
                    guard let self = self, self.mouseKeyboardEnabled, let c = self.activeClient, c.isConnected else { return }
                    if let vk = Self.mapHidUsageToWindowsVk(Int(keyCode.rawValue)) {
                        c.sendKeyboard(vkCode: vk, down: pressed)
                    }
                }
            }
        }

        // 3. Bind all Extended Gamepads
        for ctrl in GCController.controllers() {
            guard let gp = ctrl.extendedGamepad else { continue }
            gp.valueChangedHandler = { [weak self] pad, _ in
                Task { @MainActor [weak self] in
                    self?.handleExtendedGamepadChange(pad)
                }
            }
        }
    }

    private func unbindAllHardwareHandlers() {
        for m in GCMouse.mice() {
            m.mouseInput?.mouseMovedHandler = nil
            m.mouseInput?.leftButton.pressedChangedHandler = nil
            m.mouseInput?.middleButton?.pressedChangedHandler = nil
            m.mouseInput?.rightButton?.pressedChangedHandler = nil
            m.mouseInput?.scroll.valueChangedHandler = nil
            if let aux = m.mouseInput?.auxiliaryButtons {
                for b in aux { b.pressedChangedHandler = nil }
            }
        }
        GCKeyboard.coalesced?.keyboardInput?.keyChangedHandler = nil
        for ctrl in GCController.controllers() {
            ctrl.extendedGamepad?.valueChangedHandler = nil
        }
    }

    private func handleExtendedGamepadChange(_ gp: GCExtendedGamepad) {
        guard gamepadEnabled, let c = activeClient, c.isConnected else { return }

        var mask: UInt8 = 0
        if gp.leftThumbstick.yAxis.value > 0.35 || gp.dpad.up.isPressed { mask |= 1 }    // W
        if gp.leftThumbstick.yAxis.value < -0.35 || gp.dpad.down.isPressed { mask |= 2 } // S
        if gp.leftThumbstick.xAxis.value < -0.35 || gp.dpad.left.isPressed { mask |= 4 } // A
        if gp.leftThumbstick.xAxis.value > 0.35 || gp.dpad.right.isPressed { mask |= 8 } // D
        if gp.buttonX.isPressed { mask |= 16 }                                           // Space
        if gp.buttonY.isPressed { mask |= 32 }                                           // E
        if gp.leftShoulder.isPressed { mask |= 64 }                                      // LShift
        if gp.buttonMenu.isPressed { mask |= 128 }                                       // Esc

        if mask != gpHeldMask {
            func syncBit(_ bit: UInt8, _ vk: UInt16) {
                let was = (gpHeldMask & bit) != 0
                let now = (mask & bit) != 0
                if was != now { c.sendKeyboard(vkCode: vk, down: now) }
            }
            syncBit(1, 0x57)
            syncBit(2, 0x53)
            syncBit(4, 0x41)
            syncBit(8, 0x44)
            syncBit(16, 0x20)
            syncBit(32, 0x45)
            syncBit(64, 0xA0)
            syncBit(128, 0x1B)
            gpHeldMask = mask
        }

        let lClick = gp.rightTrigger.value > 0.35 || gp.buttonA.isPressed
        let rClick = gp.leftTrigger.value > 0.35 || gp.buttonB.isPressed
        if lClick != gpLeftDown {
            gpLeftDown = lClick
            c.sendMouseButton(down: lClick, button: 1)
        }
        if rClick != gpRightDown {
            gpRightDown = rClick
            c.sendMouseButton(down: rClick, button: 3)
        }

        let rx = gp.rightThumbstick.xAxis.value
        let ry = gp.rightThumbstick.yAxis.value
        gpRightX = abs(rx) > 0.18 ? rx : 0
        gpRightY = abs(ry) > 0.18 ? ry : 0
        if (gpRightX != 0 || gpRightY != 0) && gpTimer == nil {
            gpTimer = Timer.scheduledTimer(withTimeInterval: 1.0 / 60.0, repeats: true) { [weak self] _ in
                Task { @MainActor [weak self] in
                    guard let self = self, self.gamepadEnabled, let cli = self.activeClient, cli.isConnected else { return }
                    let dx = Int16(clamping: Int(round(self.gpRightX * 18.0)))
                    let dy = Int16(clamping: Int(round(-self.gpRightY * 18.0)))
                    if dx != 0 || dy != 0 {
                        cli.sendMouseMove(dx: dx, dy: dy)
                    }
                }
            }
        } else if gpRightX == 0 && gpRightY == 0, let t = gpTimer {
            t.invalidate()
            gpTimer = nil
        }
    }

    private func releaseGamepadInputs() {
        gpRightX = 0
        gpRightY = 0
        gpTimer?.invalidate()
        gpTimer = nil
        guard let c = activeClient else {
            gpHeldMask = 0
            gpLeftDown = false
            gpRightDown = false
            return
        }
        if gpHeldMask != 0 {
            if (gpHeldMask & 1) != 0 { c.sendKeyboard(vkCode: 0x57, down: false) }
            if (gpHeldMask & 2) != 0 { c.sendKeyboard(vkCode: 0x53, down: false) }
            if (gpHeldMask & 4) != 0 { c.sendKeyboard(vkCode: 0x41, down: false) }
            if (gpHeldMask & 8) != 0 { c.sendKeyboard(vkCode: 0x44, down: false) }
            if (gpHeldMask & 16) != 0 { c.sendKeyboard(vkCode: 0x20, down: false) }
            if (gpHeldMask & 32) != 0 { c.sendKeyboard(vkCode: 0x45, down: false) }
            if (gpHeldMask & 64) != 0 { c.sendKeyboard(vkCode: 0xA0, down: false) }
            if (gpHeldMask & 128) != 0 { c.sendKeyboard(vkCode: 0x1B, down: false) }
            gpHeldMask = 0
        }
        if gpLeftDown { gpLeftDown = false; c.sendMouseButton(down: false, button: 1) }
        if gpRightDown { gpRightDown = false; c.sendMouseButton(down: false, button: 3) }
    }

    /// Maps standard USB HID Keyboard Usage IDs (GCKeyCode rawValue) to exact Windows VK codes.
    private static func mapHidUsageToWindowsVk(_ usage: Int) -> UInt16? {
        if usage >= 0x04 && usage <= 0x1D { return UInt16(0x41 + (usage - 0x04)) } // A-Z
        if usage >= 0x1E && usage <= 0x26 { return UInt16(0x31 + (usage - 0x1E)) } // 1-9
        if usage == 0x27 { return 0x30 }                                           // 0
        if usage >= 0x3A && usage <= 0x45 { return UInt16(0x70 + (usage - 0x3A)) } // F1-F12
        if usage >= 0x59 && usage <= 0x61 { return UInt16(0x61 + (usage - 0x59)) } // Numpad 1-9
        if usage == 0x62 { return 0x60 }                                           // Numpad 0

        switch usage {
        case 0x28, 0x58: return 0x0D // Return / Numpad Enter
        case 0x29: return 0x1B       // Escape
        case 0x2A: return 0x08       // Backspace
        case 0x2B: return 0x09       // Tab
        case 0x2C: return 0x20       // Spacebar
        case 0x2D: return 0xBD       // -
        case 0x2E: return 0xBB       // =
        case 0x2F: return 0xDB       // [
        case 0x30: return 0xDD       // ]
        case 0x31: return 0xDC       // backslash
        case 0x33: return 0xBA       // ;
        case 0x34: return 0xDE       // '
        case 0x35: return 0xC0       // `
        case 0x36: return 0xBC       // ,
        case 0x37: return 0xBE       // .
        case 0x38: return 0xBF       // /
        case 0x39: return 0x14       // CapsLock
        case 0x46: return 0x2C       // PrintScreen
        case 0x47: return 0x91       // ScrollLock
        case 0x48: return 0x13       // Pause
        case 0x49: return 0x2D       // Insert
        case 0x4A: return 0x24       // Home
        case 0x4B: return 0x21       // PageUp
        case 0x4C: return 0x2E       // Delete
        case 0x4D: return 0x23       // End
        case 0x4E: return 0x22       // PageDown
        case 0x4F: return 0x27       // RightArrow
        case 0x50: return 0x25       // LeftArrow
        case 0x51: return 0x28       // DownArrow
        case 0x52: return 0x26       // UpArrow
        case 0x53: return 0x90       // NumLock
        case 0x54: return 0x6F       // Numpad /
        case 0x55: return 0x6A       // Numpad *
        case 0x56: return 0x6D       // Numpad -
        case 0x57: return 0x6B       // Numpad +
        case 0x63: return 0x6E       // Numpad .
        case 0x65: return 0x5D       // Menu / Apps
        case 0xE0: return 0xA2       // Left Control
        case 0xE1: return 0xA0       // Left Shift
        case 0xE2: return 0xA4       // Left Alt / Option
        case 0xE3: return 0x5B       // Left GUI / Command -> LWin
        case 0xE4: return 0xA3       // Right Control
        case 0xE5: return 0xA1       // Right Shift
        case 0xE6: return 0xA5       // Right Alt / Option
        case 0xE7: return 0x5C       // Right GUI / Command -> RWin
        default: return nil
        }
    }
}
