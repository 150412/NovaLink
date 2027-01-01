import UIKit
import SwiftUI

/// Pure UIKit Multi-Touch Virtual Controls Engine (1:1 port of Android VirtualControlsOverlay.java).
/// Every control independently owns a single `UITouch` identity (`isMultipleTouchEnabled = true`,
/// `isExclusiveTouch = false`), while untouched regions pass straight through `hitTest(_:with:)`
/// to the underlying video/touch/3D-camera canvas so WASD + Fire-Aim + Jump + Camera work simultaneously!
public final class VirtualControlsUIView: UIView {
    public weak var client: NativeStreamClient?
    public var scheme: KeymapScheme = OfficialKeymapPresets.all()[0] {
        didSet {
            if !isRebuilding {
                rebuildControlViews()
            }
        }
    }
    public var editMode: Bool = false {
        didSet {
            if editMode != oldValue {
                if editMode { releaseAllInputs() }
                closeFolderPopups()
                rebuildControlViews()
                setNeedsDisplay()
            }
        }
    }
    public var selectedItemId: String? = nil {
        didSet {
            if selectedItemId != oldValue {
                updateSelectionVisuals()
                onSelectionChanged?(selectedItemId)
            }
        }
    }
    public var globalScale: CGFloat = 1.0 { didSet { layoutControlViews() } }
    public var globalAlpha: CGFloat = 0.78 { didSet { updateAllControlAlphas() } }
    public var cameraSensitivity: CGFloat = 1.5
    public var snapToGrid: Bool = false { didSet { setNeedsDisplay() } }
    public var hapticEnabled: Bool = true
    public var autoHiddenByCursor: Bool = false {
        didSet {
            if autoHiddenByCursor != oldValue {
                if autoHiddenByCursor { releaseAllInputs(); closeFolderPopups() }
                isHidden = autoHiddenByCursor && !editMode
            }
        }
    }

    // Callbacks back to StreamSessionView
    public var onSchemeMutated: ((KeymapScheme) -> Void)?
    public var onSelectionChanged: ((String?) -> Void)?
    public var onDragStateChanged: ((Bool) -> Void)?
    public var onRequestKeyboard: (() -> Void)?
    public var onRightClickModeChanged: ((Bool) -> Void)?
    public var onMagnifierChanged: ((Bool, CGFloat, CGFloat) -> Void)? // (active, normX, normY)
    public var onScreenTapRequest: ((CGFloat, CGFloat, Bool, Bool) -> Void)? // (xPct, yPct, rightBtn, down)

    private var isRebuilding = false
    private var manualHideAll = false
    private var rightClickModeActive = false
    private var controlViews: [String: BaseControlItemView] = [:]
    private let resizeHandle = UILabel()
    private var activeResizeTouch: UITouch?
    private var resizeStartPt: CGPoint = .zero
    private var resizeStartScale: Float = 1.0

    // Alignment guides while dragging in edit mode
    private var guideX: CGFloat? = nil
    private var guideY: CGFloat? = nil

    // Folder popup layer (Radial Wheel & 2-col List Folder)
    private let popupLayer = PassthroughOverlayView()
    private var activeRadialView: RadialWheelOverlayView?
    private var activeListPanel: UIView?
    private var activeListFolderId: String?

    // Input state tracking for clean releaseAll
    private let inputLock = NSLock()
    private var heldVks: Set<UInt16> = []
    private var heldMouseBtns: Set<UInt8> = []
    private var toggledIds: Set<String> = []
    private var rapidTimers: [String: Timer] = [:]
    private var macroCancelFlags: [String: AtomicBoolFlag] = [:]

    private let lightHaptic = UIImpactFeedbackGenerator(style: .light)

    public override init(frame: CGRect) {
        super.init(frame: frame)
        commonInit()
    }

    public required init?(coder: NSCoder) {
        super.init(coder: coder)
        commonInit()
    }

    private func commonInit() {
        backgroundColor = .clear
        isOpaque = false
        isMultipleTouchEnabled = true
        isExclusiveTouch = false

        popupLayer.frame = bounds
        popupLayer.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addSubview(popupLayer)

        resizeHandle.text = "⤡"
        resizeHandle.textAlignment = .center
        resizeHandle.textColor = .white
        resizeHandle.font = .systemFont(ofSize: 13, weight: .bold)
        resizeHandle.backgroundColor = UIColor(red: 0.176, green: 0.831, blue: 0.749, alpha: 1.0)
        resizeHandle.layer.cornerRadius = 13
        resizeHandle.layer.masksToBounds = true
        resizeHandle.layer.borderWidth = 2
        resizeHandle.layer.borderColor = UIColor.white.cgColor
        resizeHandle.isUserInteractionEnabled = true
        resizeHandle.isHidden = true
        addSubview(resizeHandle)
    }

    public override func layoutSubviews() {
        super.layoutSubviews()
        popupLayer.frame = bounds
        layoutControlViews()
    }

    /// Critical UIKit multi-touch pass-through:
    /// Untouched screen areas return `nil` so touches go directly to StreamCanvasUIView (Trackpad / Touch / 3D Camera),
    /// while individual control subviews capture only the specific `UITouch` landing inside them!
    public override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        if isHidden || alpha < 0.01 { return nil }

        // 1. Active folder popup layer first
        if let hit = popupLayer.hitTest(convert(point, to: popupLayer), with: event) {
            return hit
        }

        // 2. Edit-mode resize handle
        if editMode && !resizeHandle.isHidden {
            let p = convert(point, to: resizeHandle)
            if resizeHandle.bounds.insetBy(dx: -8, dy: -8).contains(p) {
                return self
            }
        }

        // 3. Controls in reverse z-order (buttons/WASD/folders on top, LOOK_PAD at bottom)
        for sub in subviews.reversed() {
            guard let ctrl = sub as? BaseControlItemView else { continue }
            if ctrl.isHidden { continue }
            if !editMode && manualHideAll && !(ctrl.item.type == VirtualControlType.funcKey && ctrl.item.action == VirtualControlType.funcHideAll) {
                continue
            }
            if !editMode && ctrl.item.type == VirtualControlType.lookPad && scheme.cam3d.enabled {
                continue
            }
            let localPt = convert(point, to: ctrl)
            if ctrl.bounds.contains(localPt) {
                return ctrl
            }
        }

        // In edit mode, tapping empty background deselects current item
        if editMode {
            return self
        }
        return nil
    }

    // MARK: - Edit Mode Resize Handle & Empty Tap

    public override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard editMode, let t = touches.first else { return }
        let pt = t.location(in: self)
        if !resizeHandle.isHidden && resizeHandle.frame.insetBy(dx: -10, dy: -10).contains(pt),
           let selId = selectedItemId,
           let item = scheme.items.first(where: { $0.id == selId }) {
            activeResizeTouch = t
            resizeStartPt = pt
            resizeStartScale = item.scale
            onDragStateChanged?(true)
            return
        }
        selectedItemId = nil
    }

    public override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard editMode, let rt = activeResizeTouch, touches.contains(rt),
              let selId = selectedItemId,
              let idx = scheme.items.firstIndex(where: { $0.id == selId }) else { return }
        let pt = rt.location(in: self)
        let dx = pt.x - resizeStartPt.x
        let dy = pt.y - resizeStartPt.y
        let item = scheme.items[idx]
        let baseSize = max(40.0, CGFloat(item.widthDp + item.heightDp) * 0.5)
        let delta = Float(((dx + dy) * 0.5) / baseSize)
        let rawScale = max(0.50, min(2.20, resizeStartScale + delta))
        let stepped = (rawScale * 20.0).rounded() / 20.0
        if abs(scheme.items[idx].scale - stepped) >= 0.01 {
            isRebuilding = true
            scheme.items[idx].scale = stepped
            controlViews[selId]?.item = scheme.items[idx]
            isRebuilding = false
            layoutControlViews()
            onSchemeMutated?(scheme)
        }
    }

    public override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        if let rt = activeResizeTouch, touches.contains(rt) {
            activeResizeTouch = nil
            onDragStateChanged?(false)
        }
    }

    public override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        if let rt = activeResizeTouch, touches.contains(rt) {
            activeResizeTouch = nil
            onDragStateChanged?(false)
        }
    }

    // MARK: - Edit Mode Grid & Alignment Guides Drawing

    public override func draw(_ rect: CGRect) {
        guard editMode, let ctx = UIGraphicsGetCurrentContext() else { return }
        let w = bounds.width, h = bounds.height

        if snapToGrid {
            ctx.setStrokeColor(UIColor(red: 0.176, green: 0.831, blue: 0.749, alpha: 0.18).cgColor)
            ctx.setLineWidth(0.8)
            for i in 1..<10 {
                let x = w * CGFloat(i) / 10.0
                ctx.move(to: CGPoint(x: x, y: 0))
                ctx.addLine(to: CGPoint(x: x, y: h))
            }
            for j in 1..<8 {
                let y = h * CGFloat(j) / 8.0
                ctx.move(to: CGPoint(x: 0, y: y))
                ctx.addLine(to: CGPoint(x: w, y: y))
            }
            ctx.strokePath()
        }

        if guideX != nil || guideY != nil {
            ctx.setStrokeColor(UIColor(red: 0.22, green: 0.74, blue: 0.97, alpha: 0.88).cgColor)
            ctx.setLineWidth(1.2)
            ctx.setLineDash(phase: 0, lengths: [6, 4])
            if let gx = guideX {
                ctx.move(to: CGPoint(x: gx, y: 0))
                ctx.addLine(to: CGPoint(x: gx, y: h))
            }
            if let gy = guideY {
                ctx.move(to: CGPoint(x: 0, y: gy))
                ctx.addLine(to: CGPoint(x: w, y: gy))
            }
            ctx.strokePath()
        }
    }

    // MARK: - Build & Layout Controls

    private func rebuildControlViews() {
        for (_, v) in controlViews { v.removeFromSuperview() }
        controlViews.removeAll()

        // Render LOOK_PAD first (lowest z-order), then all interactive controls on top
        let sorted = scheme.items.sorted { a, b in
            let aLook = (a.type == VirtualControlType.lookPad)
            let bLook = (b.type == VirtualControlType.lookPad)
            if aLook != bLook { return aLook }
            return false
        }

        for item in sorted {
            let v: BaseControlItemView
            switch item.type {
            case VirtualControlType.wasd:
                v = WasdWheelControlView(item: item, host: self)
            case VirtualControlType.lookPad:
                v = LookPadControlView(item: item, host: self)
            case VirtualControlType.scrollBar:
                v = ScrollBarControlView(item: item, host: self)
            case VirtualControlType.wheelFolder:
                v = WheelFolderControlView(item: item, host: self)
            case VirtualControlType.listFolder:
                v = ListFolderControlView(item: item, host: self)
            default:
                v = StandardButtonControlView(item: item, host: self)
            }
            controlViews[item.id] = v
            insertSubview(v, belowSubview: popupLayer)
        }
        bringSubviewToFront(popupLayer)
        bringSubviewToFront(resizeHandle)
        layoutControlViews()
        updateSelectionVisuals()
        updateAllControlAlphas()
    }

    private func layoutControlViews() {
        let cw = bounds.width, ch = bounds.height
        guard cw > 10, ch > 10 else { return }

        for item in scheme.items {
            guard let v = controlViews[item.id] else { continue }
            let wPt = max(28, round(CGFloat(item.widthDp) * CGFloat(item.scale) * globalScale))
            let hPt = max(28, round(CGFloat(item.heightDp) * CGFloat(item.scale) * globalScale))
            let left = max(0, min(cw - wPt, round(CGFloat(item.xPct) * cw - wPt * 0.5)))
            let top = max(0, min(ch - hPt, round(CGFloat(item.yPct) * ch - hPt * 0.5)))
            v.frame = CGRect(x: left, y: top, width: wPt, height: hPt)
            v.setNeedsDisplay()
        }

        if editMode, let selId = selectedItemId, let selView = controlViews[selId] {
            resizeHandle.isHidden = false
            resizeHandle.frame = CGRect(x: selView.frame.maxX - 13, y: selView.frame.maxY - 13, width: 26, height: 26)
            bringSubviewToFront(resizeHandle)
        } else {
            resizeHandle.isHidden = true
        }
    }

    private func updateSelectionVisuals() {
        for (id, v) in controlViews {
            v.isSelectedInEditor = editMode && (id == selectedItemId)
            v.setNeedsDisplay()
        }
        layoutControlViews()
    }

    private func updateAllControlAlphas() {
        for (_, v) in controlViews {
            v.updateVisualState()
        }
    }

    // MARK: - Edit Mode Dragging with Alignment Guides & Optional Grid Snap

    fileprivate func handleEditDrag(itemId: String, centerInOverlay: CGPoint, ended: Bool) {
        let cw = max(1, bounds.width), ch = max(1, bounds.height)
        guard let idx = scheme.items.firstIndex(where: { $0.id == itemId }) else { return }

        var nx = max(0.02, min(0.98, centerInOverlay.x / cw))
        var ny = max(0.04, min(0.96, centerInOverlay.y / ch))

        var gx: CGFloat? = nil
        var gy: CGFloat? = nil

        if abs(nx - 0.5) < (snapToGrid ? 0.012 : (3.0 / cw)) {
            gx = cw * 0.5
            if snapToGrid { nx = 0.5 }
        }
        if abs(ny - 0.5) < (snapToGrid ? 0.015 : (3.0 / ch)) {
            gy = ch * 0.5
            if snapToGrid { ny = 0.5 }
        }
        for other in scheme.items where other.id != itemId {
            let ox = CGFloat(other.xPct), oy = CGFloat(other.yPct)
            if gx == nil && abs(nx - ox) < (snapToGrid ? 0.010 : (3.0 / cw)) {
                gx = ox * cw
                if snapToGrid { nx = ox }
            }
            if gy == nil && abs(ny - oy) < (snapToGrid ? 0.012 : (3.0 / ch)) {
                gy = oy * ch
                if snapToGrid { ny = oy }
            }
        }
        if snapToGrid {
            if gx == nil { nx = (nx * 40.0).rounded() / 40.0 }
            if gy == nil { ny = (ny * 40.0).rounded() / 40.0 }
        }

        guideX = ended ? nil : gx
        guideY = ended ? nil : gy
        setNeedsDisplay()

        isRebuilding = true
        scheme.items[idx].xPct = Float(nx)
        scheme.items[idx].yPct = Float(ny)
        controlViews[itemId]?.item = scheme.items[idx]
        isRebuilding = false
        layoutControlViews()
        onSchemeMutated?(scheme)
    }

    // MARK: - Input Dispatch & Cleanup

    fileprivate func triggerLightHaptic() {
        if hapticEnabled { lightHaptic.impactOccurred() }
    }

    fileprivate func sendKey(vk: UInt16, down: Bool) {
        inputLock.lock()
        if down { heldVks.insert(vk) } else { heldVks.remove(vk) }
        inputLock.unlock()
        client?.sendKeyboard(vkCode: vk, down: down)
    }

    fileprivate func sendMouseBtn(button: UInt8, down: Bool) {
        inputLock.lock()
        if down { heldMouseBtns.insert(button) } else { heldMouseBtns.remove(button) }
        inputLock.unlock()
        client?.sendMouseButton(down: down, button: button)
    }

    fileprivate func emitToken(_ token: String, down: Bool) {
        let up = token.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if up == "MOUSE_L_DBL" {
            if down {
                sendMouseBtn(button: 1, down: true)
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.036) { [weak self] in
                    self?.sendMouseBtn(button: 1, down: false)
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.052) { [weak self] in
                        self?.sendMouseBtn(button: 1, down: true)
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.036) { [weak self] in
                            self?.sendMouseBtn(button: 1, down: false)
                        }
                    }
                }
            }
            return
        }
        if up == "WHEEL_UP" {
            if down { client?.sendMouseScroll(dy: 120) }
            return
        }
        if up == "WHEEL_DOWN" {
            if down { client?.sendMouseScroll(dy: -120) }
            return
        }
        if let mb = WinVK.resolveMouseButton(up) {
            sendMouseBtn(button: mb, down: down)
            return
        }
        if let vk = WinVK.resolveVk(up) {
            sendKey(vk: vk, down: down)
        }
    }

    fileprivate func emitItemAction(_ item: ControlItem, down: Bool) {
        switch item.type {
        case VirtualControlType.key, VirtualControlType.mouse:
            emitToken(item.action, down: down)
        case VirtualControlType.combo:
            let parts = item.action.split { $0 == "," || $0 == "+" }.map(String.init)
            if down {
                for p in parts { emitToken(p, down: true) }
            } else {
                for p in parts.reversed() { emitToken(p, down: false) }
            }
        case VirtualControlType.screenTap:
            let right = item.action.uppercased() == "MOUSE_R"
            onScreenTapRequest?(CGFloat(item.xPct), CGFloat(item.yPct), right, down)
        case VirtualControlType.funcKey:
            handleFuncItem(item, down: down)
        case VirtualControlType.gpBtn:
            // Graceful keyboard fallback on UltraLink v7
            let fallback: [String: String] = ["A": "SPACE", "B": "C", "X": "E", "Y": "R", "LB": "Q", "RB": "F", "LT": "MOUSE_R", "RT": "MOUSE_L", "START": "ESC", "BACK": "TAB", "L3": "SHIFT", "R3": "MOUSE_M"]
            if let mapped = fallback[item.action.uppercased()] { emitToken(mapped, down: down) }
        default:
            break
        }
    }

    private func handleFuncItem(_ item: ControlItem, down: Bool) {
        switch item.action {
        case VirtualControlType.funcHideAll:
            if down {
                manualHideAll.toggle()
                updateAllControlAlphas()
            }
        case VirtualControlType.funcKeyboard:
            if down { onRequestKeyboard?() }
        case VirtualControlType.funcRightClick:
            rightClickModeActive = down
            onRightClickModeChanged?(down)
        default:
            break
        }
    }

    fileprivate func isToggled(_ key: String) -> Bool {
        toggledIds.contains(key)
    }

    fileprivate func handleStandardButtonPress(item: ControlItem, down: Bool) {
        if item.type == VirtualControlType.funcKey && (item.action == VirtualControlType.funcHideAll || item.action == VirtualControlType.funcKeyboard) {
            if down { handleFuncItem(item, down: true) }
            return
        }
        if item.type == VirtualControlType.macro {
            handleMacroPress(item: item, down: down)
            return
        }

        switch item.triggerMode {
        case VirtualControlType.triggerToggle:
            guard down else { return }
            if toggledIds.contains(item.id) {
                toggledIds.remove(item.id)
                emitItemAction(item, down: false)
            } else {
                toggledIds.insert(item.id)
                emitItemAction(item, down: true)
            }
            controlViews[item.id]?.updateVisualState()

        case VirtualControlType.triggerRapidFire:
            if down {
                rapidTimers[item.id]?.invalidate()
                let intervalSec = max(0.045, min(0.500, 1.0 / Double(max(2, item.rapidRateHz))))
                fireQuickTap(item)
                let timer = Timer.scheduledTimer(withTimeInterval: intervalSec, repeats: true) { [weak self] _ in
                    self?.fireQuickTap(item)
                }
                rapidTimers[item.id] = timer
            } else {
                rapidTimers[item.id]?.invalidate()
                rapidTimers.removeValue(forKey: item.id)
            }

        case VirtualControlType.triggerOnRelease:
            if !down {
                fireQuickTap(item)
            }

        default: // TRIGGER_NORMAL
            emitItemAction(item, down: down)
        }
    }

    private func fireQuickTap(_ item: ControlItem) {
        emitItemAction(item, down: true)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.038) { [weak self] in
            self?.emitItemAction(item, down: false)
        }
    }

    // MARK: - Async Macro Execution Engine (Single / Hold Loop / Toggle Loop + Cleanup)

    private func handleMacroPress(item: ControlItem, down: Bool) {
        switch item.macroLoopMode {
        case VirtualControlType.macroToggleLoop:
            guard down else { return }
            if let flag = macroCancelFlags[item.id] {
                flag.set(true)
                macroCancelFlags.removeValue(forKey: item.id)
                toggledIds.remove(item.id)
                controlViews[item.id]?.updateVisualState()
            } else {
                toggledIds.insert(item.id)
                controlViews[item.id]?.updateVisualState()
                startMacroRunner(item: item, looping: true)
            }
        case VirtualControlType.macroHoldLoop:
            if down {
                startMacroRunner(item: item, looping: true)
            } else {
                macroCancelFlags[item.id]?.set(true)
                macroCancelFlags.removeValue(forKey: item.id)
            }
        default: // Single
            if down {
                startMacroRunner(item: item, looping: false)
            }
        }
    }

    private func startMacroRunner(item: ControlItem, looping: Bool) {
        macroCancelFlags[item.id]?.set(true)
        let cancelFlag = AtomicBoolFlag()
        macroCancelFlags[item.id] = cancelFlag

        let steps = resolvedMacroSteps(for: item)
        DispatchQueue.global(qos: .userInteractive).async { [weak self] in
            guard self != nil else { return }
            var localVks: Set<UInt16> = []
            var localMbs: Set<UInt8> = []

            func sleepInterruptible(_ ms: Int) -> Bool {
                var rem = ms
                while rem > 0 {
                    if cancelFlag.get() { return false }
                    let step = min(25, rem)
                    usleep(useconds_t(step * 1000))
                    rem -= step
                }
                return !cancelFlag.get()
            }

            func press(_ token: String, _ down: Bool) {
                guard let owner = self else { return }
                let up = token.uppercased()
                if let mb = WinVK.resolveMouseButton(up) {
                    if down { localMbs.insert(mb) } else { localMbs.remove(mb) }
                } else if let vk = WinVK.resolveVk(up) {
                    if down { localVks.insert(vk) } else { localVks.remove(vk) }
                }
                owner.emitToken(up, down: down)
            }

            defer {
                if let owner = self {
                    for vk in localVks { owner.sendKey(vk: vk, down: false) }
                    for mb in localMbs { owner.sendMouseBtn(button: mb, down: false) }
                }
            }

            repeat {
                guard self != nil else { return }
                for st in steps {
                    if cancelFlag.get() || self == nil { return }
                    switch st.kind.uppercased() {
                    case "WAIT":
                        if !sleepInterruptible(st.ms) { return }
                    case "DOWN":
                        press(st.token, true)
                    case "UP":
                        press(st.token, false)
                    default: // CLICK (also supports chord "CTRL+SHIFT+ESC")
                        let chord = st.token.split(separator: "+").map(String.init)
                        for t in chord {
                            press(t, true)
                            if chord.count > 1 { usleep(10_000) }
                        }
                        if !sleepInterruptible(max(36, st.ms)) { return }
                        for t in chord.reversed() { press(t, false) }
                    }
                    if !sleepInterruptible(16) { return }
                }
                if looping && !sleepInterruptible(50) { return }
            } while looping && !cancelFlag.get()
        }
    }

    private func resolvedMacroSteps(for item: ControlItem) -> [MacroStep] {
        if let steps = item.macroSteps, !steps.isEmpty { return steps }
        var out: [MacroStep] = []
        let tokens = item.action.split { $0 == "," || $0 == ";" || $0 == ">" }.map { $0.trimmingCharacters(in: .whitespaces) }
        for tok in tokens where !tok.isEmpty {
            if tok.uppercased().hasPrefix("WAIT:") {
                let ms = Int(tok.dropFirst(5)) ?? 100
                out.append(MacroStep(kind: "WAIT", ms: ms))
            } else {
                out.append(MacroStep(kind: "CLICK", token: tok, label: tok, ms: 60))
            }
        }
        return out
    }

    public override func willMove(toWindow newWindow: UIWindow?) {
        super.willMove(toWindow: newWindow)
        if newWindow == nil {
            releaseAllInputs()
        }
    }

    public func releaseAllInputs() {
        for (_, t) in rapidTimers { t.invalidate() }
        rapidTimers.removeAll()
        for (_, flag) in macroCancelFlags { flag.set(true) }
        macroCancelFlags.removeAll()
        toggledIds.removeAll()

        inputLock.lock()
        let vks = Array(heldVks); heldVks.removeAll()
        let mbs = Array(heldMouseBtns); heldMouseBtns.removeAll()
        inputLock.unlock()

        for vk in vks { client?.sendKeyboard(vkCode: vk, down: false) }
        for mb in mbs { client?.sendMouseButton(down: false, button: mb) }
        if rightClickModeActive {
            rightClickModeActive = false
            onRightClickModeChanged?(false)
        }
        onMagnifierChanged?(false, 0.5, 0.5)
        updateAllControlAlphas()
    }

    // MARK: - Radial Wheel Folder & List Folder Popups

    fileprivate func openRadialWheel(for item: ControlItem, hubCenter: CGPoint) {
        closeFolderPopups()
        let subs = Array((item.subItems ?? []).prefix(6))
        guard !subs.isEmpty else { return }
        let rv = RadialWheelOverlayView(frame: popupLayer.bounds, center: hubCenter, subItems: subs, host: self)
        popupLayer.addSubview(rv)
        activeRadialView = rv
    }

    fileprivate func updateRadialWheel(fingerInOverlay: CGPoint) {
        activeRadialView?.updateFinger(fingerInOverlay)
    }

    fileprivate func endRadialWheel(wasQuickTap: Bool) {
        guard let rv = activeRadialView else { return }
        if let selected = rv.selectedSubItem {
            fireSubItemQuick(selected)
            closeFolderPopups()
        } else if wasQuickTap {
            rv.enterStickyTapMode()
        } else {
            closeFolderPopups()
        }
    }

    fileprivate func toggleListFolder(for item: ControlItem, hubFrame: CGRect) {
        if activeListFolderId == item.id {
            closeFolderPopups()
            return
        }
        closeFolderPopups()
        let subs = Array((item.subItems ?? []).prefix(10))
        guard !subs.isEmpty else { return }

        let panelW: CGFloat = 176
        let rows = (subs.count + 1) / 2
        let panelH: CGFloat = CGFloat(rows) * 42 + 16
        var px = hubFrame.maxX + 8
        if px + panelW > bounds.width - 8 {
            px = max(8, hubFrame.minX - panelW - 8)
        }
        let py = max(8, min(bounds.height - panelH - 8, hubFrame.midY - panelH * 0.5))

        let panel = UIVisualEffectView(effect: NovaTheme.makeGlassVisualEffect(
            clear: false,
            interactive: true,
            dark: true,
            tintColor: UIColor(red: 0.06, green: 0.10, blue: 0.18, alpha: 0.56)
        ))
        panel.frame = CGRect(x: px, y: py, width: panelW, height: panelH)
        NovaTheme.applyGlassCorners(to: panel, radius: 16)
        if !NovaTheme.isIOS26OrLater {
            panel.layer.borderWidth = 1.2
            panel.layer.borderColor = UIColor(red: 0.231, green: 0.510, blue: 0.965, alpha: 0.85).cgColor
        }
        panel.isMultipleTouchEnabled = true

        for (i, sub) in subs.enumerated() {
            let col = i % 2
            let row = i / 2
            let btn = FolderSubButtonView(
                frame: CGRect(x: 8 + CGFloat(col) * 82, y: 8 + CGFloat(row) * 42, width: 76, height: 36),
                folderId: item.id,
                sub: sub,
                host: self
            )
            panel.contentView.addSubview(btn)
        }

        popupLayer.addSubview(panel)
        activeListPanel = panel
        activeListFolderId = item.id
        controlViews[item.id]?.updateVisualState()
    }

    fileprivate func isListFolderOpen(_ id: String) -> Bool {
        activeListFolderId == id
    }

    fileprivate func closeFolderPopups() {
        activeRadialView?.removeFromSuperview()
        activeRadialView = nil
        activeListPanel?.removeFromSuperview()
        activeListPanel = nil
        let prev = activeListFolderId
        activeListFolderId = nil
        if let p = prev { controlViews[p]?.updateVisualState() }
    }

    fileprivate func fireSubItemQuick(_ sub: FolderSubItem) {
        triggerLightHaptic()
        if sub.type == VirtualControlType.macro {
            let synthetic = ControlItem(type: VirtualControlType.macro, label: sub.label, action: sub.action, xPct: 0.5, yPct: 0.5, macroSteps: sub.macroSteps)
            startMacroRunner(item: synthetic, looping: false)
            return
        }
        emitSubItem(sub, down: true)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.055) { [weak self] in
            self?.emitSubItem(sub, down: false)
        }
    }

    fileprivate func emitSubItem(_ sub: FolderSubItem, down: Bool) {
        if sub.type == VirtualControlType.combo {
            let parts = sub.action.split { $0 == "," || $0 == "+" }.map(String.init)
            if down { for p in parts { emitToken(p, down: true) } }
            else { for p in parts.reversed() { emitToken(p, down: false) } }
        } else {
            emitToken(sub.action, down: down)
        }
    }

    fileprivate func isHiddenByManualToggle(_ item: ControlItem) -> Bool {
        if editMode { return false }
        if !manualHideAll { return false }
        return !(item.type == VirtualControlType.funcKey && item.action == VirtualControlType.funcHideAll)
    }

    fileprivate func isHideButtonDimmed(_ item: ControlItem) -> Bool {
        !editMode && manualHideAll && item.type == VirtualControlType.funcKey && item.action == VirtualControlType.funcHideAll
    }
}

// MARK: - Helper Containers & Atomic Flag

private final class AtomicBoolFlag {
    private let lock = NSLock()
    private var val = false
    func get() -> Bool { lock.lock(); defer { lock.unlock() }; return val }
    func set(_ v: Bool) { lock.lock(); val = v; lock.unlock() }
}

private final class PassthroughOverlayView: UIView {
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        for sub in subviews.reversed() {
            let p = convert(point, to: sub)
            if let hit = sub.hitTest(p, with: event) { return hit }
        }
        return nil
    }
}

// MARK: - Base Control Item View (Handles Edit Dragging + Common Visuals)

fileprivate class BaseControlItemView: UIView {
    var item: ControlItem
    weak var host: VirtualControlsUIView?
    var isSelectedInEditor: Bool = false
    var isPressedVisual: Bool = false

    weak var activeTouch: UITouch?
    private var editDragStartCenter: CGPoint = .zero
    private var editDragStartTouch: CGPoint = .zero

    init(item: ControlItem, host: VirtualControlsUIView) {
        self.item = item
        self.host = host
        super.init(frame: .zero)
        backgroundColor = .clear
        isOpaque = false
        isMultipleTouchEnabled = true
        isExclusiveTouch = false
    }

    required init?(coder: NSCoder) { fatalError() }

    func updateVisualState() {
        guard let host = host else { return }
        if host.isHiddenByManualToggle(item) {
            isHidden = true
            return
        }
        isHidden = false
        if host.isHideButtonDimmed(item) {
            alpha = 0.35
        } else if host.editMode {
            alpha = item.isInvisibleInPlay ? 0.68 : max(0.85, host.globalAlpha * CGFloat(item.opacity))
        } else {
            // Keep alpha >= 0.011 so UIKit hitTest still accepts touches for 0% invisible buttons!
            alpha = item.isInvisibleInPlay ? 1.0 : max(0.011, min(1.0, host.globalAlpha * CGFloat(item.opacity)))
        }
        setNeedsDisplay()
    }

    func effectiveDrawOpacity() -> CGFloat {
        guard let host = host else { return 1.0 }
        if !host.editMode && item.isInvisibleInPlay { return 0.0 }
        return 1.0
    }

    func uiColor(fromArgb argb: UInt32) -> UIColor {
        let a = CGFloat((argb >> 24) & 0xFF) / 255.0
        let r = CGFloat((argb >> 16) & 0xFF) / 255.0
        let g = CGFloat((argb >> 8) & 0xFF) / 255.0
        let b = CGFloat(argb & 0xFF) / 255.0
        return UIColor(red: r, green: g, blue: b, alpha: a)
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let host = host, activeTouch == nil, let t = touches.first else { return }
        activeTouch = t
        if host.editMode {
            host.selectedItemId = item.id
            editDragStartCenter = center
            editDragStartTouch = t.location(in: host)
            host.onDragStateChanged?(true)
        } else {
            onPlayTouchBegan(t)
        }
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let host = host, let at = activeTouch, touches.contains(at) else { return }
        if host.editMode {
            let cur = at.location(in: host)
            let target = CGPoint(x: editDragStartCenter.x + (cur.x - editDragStartTouch.x),
                                 y: editDragStartCenter.y + (cur.y - editDragStartTouch.y))
            host.handleEditDrag(itemId: item.id, centerInOverlay: target, ended: false)
        } else {
            onPlayTouchMoved(at)
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let host = host, let at = activeTouch, touches.contains(at) else { return }
        activeTouch = nil
        if host.editMode {
            let cur = at.location(in: host)
            let target = CGPoint(x: editDragStartCenter.x + (cur.x - editDragStartTouch.x),
                                 y: editDragStartCenter.y + (cur.y - editDragStartTouch.y))
            host.handleEditDrag(itemId: item.id, centerInOverlay: target, ended: true)
            host.onDragStateChanged?(false)
        } else {
            onPlayTouchEnded(at)
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let host = host, let at = activeTouch, touches.contains(at) else { return }
        activeTouch = nil
        if host.editMode {
            host.handleEditDrag(itemId: item.id, centerInOverlay: center, ended: true)
            host.onDragStateChanged?(false)
        } else {
            onPlayTouchEnded(at)
        }
    }

    func onPlayTouchBegan(_ touch: UITouch) {}
    func onPlayTouchMoved(_ touch: UITouch) {}
    func onPlayTouchEnded(_ touch: UITouch) {}
}

// MARK: - 1. Standard Button (KEY / MOUSE / COMBO / MACRO / FUNC / SCREEN_TAP / GP_BTN) + aimOnDrag + Magnifier

private final class StandardButtonControlView: BaseControlItemView {
    private var lastOverlayPt: CGPoint = .zero
    private var aimRemX: CGFloat = 0
    private var aimRemY: CGFloat = 0

    override func onPlayTouchBegan(_ touch: UITouch) {
        guard let host = host else { return }
        isPressedVisual = true
        host.triggerLightHaptic()
        lastOverlayPt = touch.location(in: host)
        aimRemX = 0; aimRemY = 0

        if !item.isInvisibleInPlay {
            UIView.animate(withDuration: 0.04) { self.transform = CGAffineTransform(scaleX: 0.92, y: 0.92) }
        }
        setNeedsDisplay()

        if item.type == VirtualControlType.funcKey && item.action == VirtualControlType.funcMagnifier {
            let nx = max(0.05, min(0.95, lastOverlayPt.x / max(1, host.bounds.width)))
            let ny = max(0.05, min(0.95, lastOverlayPt.y / max(1, host.bounds.height)))
            host.onMagnifierChanged?(true, nx, ny)
            return
        }
        host.handleStandardButtonPress(item: item, down: true)
    }

    override func onPlayTouchMoved(_ touch: UITouch) {
        guard let host = host else { return }
        let cur = touch.location(in: host)
        if item.type == VirtualControlType.funcKey && item.action == VirtualControlType.funcMagnifier {
            let nx = max(0.05, min(0.95, cur.x / max(1, host.bounds.width)))
            let ny = max(0.05, min(0.95, cur.y / max(1, host.bounds.height)))
            host.onMagnifierChanged?(true, nx, ny)
            return
        }

        if item.aimOnDrag {
            let sens = max(0.4, CGFloat(item.sensitivity)) * host.cameraSensitivity
            aimRemX += (cur.x - lastOverlayPt.x) * sens
            aimRemY += (cur.y - lastOverlayPt.y) * sens
            lastOverlayPt = cur
            let ix = Int(round(aimRemX))
            let iy = Int(round(aimRemY))
            if ix != 0 || iy != 0 {
                aimRemX -= CGFloat(ix)
                aimRemY -= CGFloat(iy)
                host.client?.sendMouseMove(
                    dx: Int16(clamping: max(-32000, min(32000, ix))),
                    dy: Int16(clamping: max(-32000, min(32000, iy)))
                )
            }
        }
    }

    override func onPlayTouchEnded(_ touch: UITouch) {
        guard let host = host else { return }
        isPressedVisual = false
        UIView.animate(withDuration: 0.06) { self.transform = .identity }
        setNeedsDisplay()

        if item.type == VirtualControlType.funcKey && item.action == VirtualControlType.funcMagnifier {
            host.onMagnifierChanged?(false, 0.5, 0.5)
            return
        }
        host.handleStandardButtonPress(item: item, down: false)
    }

    override func draw(_ rect: CGRect) {
        guard effectiveDrawOpacity() > 0.001, let ctx = UIGraphicsGetCurrentContext(), let host = host else { return }
        let isGhost = host.editMode && item.isInvisibleInPlay
        let isActive = isPressedVisual || host.isToggled(item.id)

        let insetRect = bounds.insetBy(dx: 1.5, dy: 1.5)
        let path = item.round ? UIBezierPath(ovalIn: insetRect) : UIBezierPath(roundedRect: insetRect, cornerRadius: 11)

        let fillColor: UIColor
        if isGhost { fillColor = uiColor(fromArgb: 0x551E293B) }
        else if isActive { fillColor = uiColor(fromArgb: 0xEE33E6B8) }
        else { fillColor = uiColor(fromArgb: item.colorUInt32) }

        fillColor.setFill()
        path.fill()

        // Border stroke matching Android exact priority
        if isSelectedInEditor {
            uiColor(fromArgb: 0xFFF5C76B).setStroke()
            path.lineWidth = 2.5
        } else if isGhost {
            uiColor(fromArgb: 0xCC94A3B8).setStroke()
            path.lineWidth = 1.4
            let dash: [CGFloat] = [5, 4]
            path.setLineDash(dash, count: 2, phase: 0)
        } else if isActive {
            UIColor.white.setStroke()
            path.lineWidth = 2.0
        } else if item.aimOnDrag {
            uiColor(fromArgb: 0xBB5EEAD4).setStroke()
            path.lineWidth = 1.2
        } else {
            uiColor(fromArgb: 0x9994A3B8).setStroke()
            path.lineWidth = 1.2
        }
        path.stroke()

        // Text + Edit Badges
        var displayText = item.label
        if host.editMode {
            var badges = ""
            if item.isInvisibleInPlay { badges += "隐形 " }
            if item.aimOnDrag { badges += "⌖ " }
            if item.triggerMode == VirtualControlType.triggerRapidFire { badges += "连发" }
            else if item.triggerMode == VirtualControlType.triggerToggle { badges += "锁" }
            else if item.triggerMode == VirtualControlType.triggerOnRelease { badges += "抬" }
            if !badges.isEmpty { displayText += "\n" + badges.trimmingCharacters(in: .whitespaces) }
        }

        let fontSize = max(9.5, min(17.5, 11.8 * CGFloat(item.scale) * host.globalScale))
        let textColor: UIColor = (isActive && !isGhost) ? uiColor(fromArgb: 0xFF042F2E) : .white
        let para = NSMutableParagraphStyle()
        para.alignment = .center
        para.lineBreakMode = .byTruncatingTail
        let attrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: fontSize, weight: .bold),
            .foregroundColor: textColor,
            .paragraphStyle: para
        ]
        let ns = displayText as NSString
        let textRect = ns.boundingRect(with: CGSize(width: bounds.width - 6, height: bounds.height - 4), options: [.usesLineFragmentOrigin, .usesFontLeading], attributes: attrs, context: nil)
        let drawRect = CGRect(x: 3, y: (bounds.height - textRect.height) * 0.5, width: bounds.width - 6, height: textRect.height)
        ns.draw(in: drawRect, withAttributes: attrs)
        _ = ctx
    }
}

// MARK: - 2. WASD / Arrows 8-Way Virtual Wheel (sprintLock + dynamicStick)

private final class WasdWheelControlView: BaseControlItemView {
    private var originPt: CGPoint? = nil
    private var normX: CGFloat = 0
    private var normY: CGFloat = 0
    private var wDown = false, aDown = false, sDown = false, dDown = false, sprintDown = false

    private var isArrows: Bool {
        item.action.caseInsensitiveCompare("ARROWS") == .orderedSame
    }

    override func onPlayTouchBegan(_ touch: UITouch) {
        let p = touch.location(in: self)
        originPt = item.dynamicStick ? p : CGPoint(x: bounds.midX, y: bounds.midY)
        updateStick(at: p)
    }

    override func onPlayTouchMoved(_ touch: UITouch) {
        updateStick(at: touch.location(in: self))
    }

    override func onPlayTouchEnded(_ touch: UITouch) {
        originPt = nil
        normX = 0; normY = 0
        applyKeys(w: false, a: false, s: false, d: false, sprint: false)
        setNeedsDisplay()
    }

    private func updateStick(at pt: CGPoint) {
        let center = originPt ?? CGPoint(x: bounds.midX, y: bounds.midY)
        let maxR = max(1.0, min(bounds.width, bounds.height) * 0.33)
        var dx = pt.x - center.x
        var dy = pt.y - center.y
        let dist = hypot(dx, dy)
        let rawRatio = dist / maxR
        if dist > maxR {
            dx = dx / dist * maxR
            dy = dy / dist * maxR
        }
        normX = dx / maxR
        normY = dy / maxR

        let wantW = normY < -0.20
        let wantS = normY > 0.20
        let wantA = normX < -0.20
        let wantD = normX > 0.20
        let wantSprint = item.sprintLock && wantW && rawRatio > 0.90 && abs(normX) < 0.65
        if wantSprint && !sprintDown { host?.triggerLightHaptic() }
        applyKeys(w: wantW, a: wantA, s: wantS, d: wantD, sprint: wantSprint)
        setNeedsDisplay()
    }

    private func applyKeys(w: Bool, a: Bool, s: Bool, d: Bool, sprint: Bool) {
        let vkW: UInt16 = isArrows ? 0x26 : 0x57
        let vkA: UInt16 = isArrows ? 0x25 : 0x41
        let vkS: UInt16 = isArrows ? 0x28 : 0x53
        let vkD: UInt16 = isArrows ? 0x27 : 0x44
        if w != wDown { wDown = w; host?.sendKey(vk: vkW, down: w) }
        if a != aDown { aDown = a; host?.sendKey(vk: vkA, down: a) }
        if s != sDown { sDown = s; host?.sendKey(vk: vkS, down: s) }
        if d != dDown { dDown = d; host?.sendKey(vk: vkD, down: d) }
        if sprint != sprintDown { sprintDown = sprint; host?.sendKey(vk: 0x10, down: sprint) }
    }

    override func draw(_ rect: CGRect) {
        guard effectiveDrawOpacity() > 0.001, let ctx = UIGraphicsGetCurrentContext() else { return }
        let cx = bounds.midX, cy = bounds.midY
        let r = min(bounds.width, bounds.height) * 0.5 - 5
        guard r > 6 else { return }

        let ringRect = CGRect(x: cx - r, y: cy - r, width: r * 2, height: r * 2)
        let ring = UIBezierPath(ovalIn: ringRect)
        uiColor(fromArgb: item.colorUInt32).setFill()
        ring.fill()

        if isSelectedInEditor {
            uiColor(fromArgb: 0xFFF5C76B).setStroke()
            ring.lineWidth = 2.6
        } else if sprintDown {
            uiColor(fromArgb: 0xFFFACC15).setStroke()
            ring.lineWidth = 5.0
        } else {
            uiColor(fromArgb: 0x8894A3B8).setStroke()
            ring.lineWidth = 1.6
        }
        ring.stroke()

        // Cardinal labels
        let topStr = sprintDown ? (isArrows ? "⚡↑" : "⚡W") : (isArrows ? "↑" : "W")
        let labels: [(String, CGPoint, Bool)] = [
            (topStr, CGPoint(x: cx, y: cy - r + 15), wDown || sprintDown),
            (isArrows ? "↓" : "S", CGPoint(x: cx, y: cy + r - 15), sDown),
            (isArrows ? "←" : "A", CGPoint(x: cx - r + 15, y: cy), aDown),
            (isArrows ? "→" : "D", CGPoint(x: cx + r - 15, y: cy), dDown)
        ]
        for (txt, pt, lit) in labels {
            let color: UIColor = (sprintDown && txt.hasPrefix("⚡")) ? uiColor(fromArgb: 0xFFFACC15) : (lit ? .white : UIColor.white.withAlphaComponent(0.65))
            let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 11, weight: .bold), .foregroundColor: color]
            let sz = (txt as NSString).size(withAttributes: attrs)
            (txt as NSString).draw(at: CGPoint(x: pt.x - sz.width * 0.5, y: pt.y - sz.height * 0.5), withAttributes: attrs)
        }

        // Thumb knob
        let knobR = r * 0.34
        let travel = r - knobR
        let knobCenterBase = originPt ?? CGPoint(x: cx, y: cy)
        let kx = knobCenterBase.x + normX * travel
        let ky = knobCenterBase.y + normY * travel
        let knobPath = UIBezierPath(ovalIn: CGRect(x: kx - knobR, y: ky - knobR, width: knobR * 2, height: knobR * 2))
        let knobFill = sprintDown ? uiColor(fromArgb: 0xEEFACC15) : uiColor(fromArgb: 0xCCF5C76B)
        knobFill.setFill()
        knobPath.fill()
        UIColor.white.withAlphaComponent(0.75).setStroke()
        knobPath.lineWidth = 1.4
        knobPath.stroke()
        _ = ctx
    }
}

// MARK: - 3. Dedicated Camera Look Pad (LOOK_PAD)

private final class LookPadControlView: BaseControlItemView {
    private var downPt: CGPoint = .zero
    private var lastPt: CGPoint = .zero
    private var downTime: TimeInterval = 0
    private var remX: CGFloat = 0
    private var remY: CGFloat = 0

    override func onPlayTouchBegan(_ touch: UITouch) {
        downPt = touch.location(in: self)
        lastPt = downPt
        downTime = touch.timestamp
        remX = 0; remY = 0
    }

    override func onPlayTouchMoved(_ touch: UITouch) {
        guard let host = host else { return }
        let cur = touch.location(in: self)
        let sens = max(0.4, CGFloat(item.sensitivity)) * host.cameraSensitivity
        remX += (cur.x - lastPt.x) * sens
        remY += (cur.y - lastPt.y) * sens
        lastPt = cur
        let ix = Int(round(remX)), iy = Int(round(remY))
        if ix != 0 || iy != 0 {
            remX -= CGFloat(ix); remY -= CGFloat(iy)
            host.client?.sendMouseMove(dx: Int16(clamping: max(-32000, min(32000, ix))), dy: Int16(clamping: max(-32000, min(32000, iy))))
        }
    }

    override func onPlayTouchEnded(_ touch: UITouch) {
        let cur = touch.location(in: self)
        let dt = touch.timestamp - downTime
        if dt < 0.18 && hypot(cur.x - downPt.x, cur.y - downPt.y) < 10 {
            host?.sendMouseBtn(button: 1, down: true)
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.055) { [weak self] in
                self?.host?.sendMouseBtn(button: 1, down: false)
            }
        }
    }

    override func draw(_ rect: CGRect) {
        guard let host = host else { return }
        if !host.editMode {
            guard effectiveDrawOpacity() > 0.001 else { return }
            let path = UIBezierPath(roundedRect: bounds.insetBy(dx: 1, dy: 1), cornerRadius: 14)
            uiColor(fromArgb: item.colorUInt32).setFill()
            path.fill()
            return
        }
        let path = UIBezierPath(roundedRect: bounds.insetBy(dx: 2, dy: 2), cornerRadius: 14)
        uiColor(fromArgb: 0x4433E6B8).setFill()
        path.fill()
        let strokeCol = isSelectedInEditor ? uiColor(fromArgb: 0xFFF5C76B) : uiColor(fromArgb: 0xCC2DD4BF)
        strokeCol.setStroke()
        path.lineWidth = isSelectedInEditor ? 2.5 : 1.5
        let dash: [CGFloat] = [12, 8]
        path.setLineDash(dash, count: 2, phase: 0)
        path.stroke()

        let caption = String(format: "%@ (%.1fx)%@", item.label, item.sensitivity, item.isInvisibleInPlay ? " · 隐形" : "")
        let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 12, weight: .bold), .foregroundColor: UIColor.white]
        let sz = (caption as NSString).size(withAttributes: attrs)
        (caption as NSString).draw(at: CGPoint(x: (bounds.width - sz.width) * 0.5, y: (bounds.height - sz.height) * 0.5), withAttributes: attrs)
    }
}

// MARK: - 4. Vertical Scroll Strip (SCROLL_BAR)

private final class ScrollBarControlView: BaseControlItemView {
    private var lastY: CGFloat = 0
    private var accum: CGFloat = 0

    override func onPlayTouchBegan(_ touch: UITouch) {
        isPressedVisual = true
        lastY = touch.location(in: self).y
        accum = 0
        setNeedsDisplay()
    }

    override func onPlayTouchMoved(_ touch: UITouch) {
        let y = touch.location(in: self).y
        let dy = lastY - y // drag up = scroll up (+)
        lastY = y
        accum += dy * max(0.5, CGFloat(item.sensitivity)) * 3.8
        let send = Int(round(accum))
        if abs(send) >= 16 {
            accum -= CGFloat(send)
            let clamped = Int16(clamping: max(-480, min(480, send)))
            host?.client?.sendMouseScroll(dy: clamped)
        }
    }

    override func onPlayTouchEnded(_ touch: UITouch) {
        isPressedVisual = false
        setNeedsDisplay()
    }

    override func draw(_ rect: CGRect) {
        guard effectiveDrawOpacity() > 0.001 else { return }
        let path = UIBezierPath(roundedRect: bounds.insetBy(dx: 1.5, dy: 1.5), cornerRadius: bounds.width * 0.45)
        (isPressedVisual ? uiColor(fromArgb: 0xCC33E6B8) : uiColor(fromArgb: item.colorUInt32)).setFill()
        path.fill()
        (isSelectedInEditor ? uiColor(fromArgb: 0xFFF5C76B) : uiColor(fromArgb: 0x9994A3B8)).setStroke()
        path.lineWidth = isSelectedInEditor ? 2.4 : 1.2
        path.stroke()

        let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 12, weight: .bold), .foregroundColor: UIColor.white]
        for (txt, y) in [("▲", 14.0), ("≡", Double(bounds.midY)), ("▼", Double(bounds.height - 14))] {
            let sz = (txt as NSString).size(withAttributes: attrs)
            (txt as NSString).draw(at: CGPoint(x: bounds.midX - sz.width * 0.5, y: CGFloat(y) - sz.height * 0.5), withAttributes: attrs)
        }
    }
}

// MARK: - 5. Radial Wheel Folder Hub & Popup

private final class WheelFolderControlView: BaseControlItemView {
    private var downTime: TimeInterval = 0

    override func onPlayTouchBegan(_ touch: UITouch) {
        guard let host = host else { return }
        isPressedVisual = true
        downTime = touch.timestamp
        host.triggerLightHaptic()
        host.openRadialWheel(for: item, hubCenter: center)
        setNeedsDisplay()
    }

    override func onPlayTouchMoved(_ touch: UITouch) {
        guard let host = host else { return }
        host.updateRadialWheel(fingerInOverlay: touch.location(in: host))
    }

    override func onPlayTouchEnded(_ touch: UITouch) {
        isPressedVisual = false
        setNeedsDisplay()
        host?.endRadialWheel(wasQuickTap: (touch.timestamp - downTime) < 0.20)
    }

    override func draw(_ rect: CGRect) {
        guard effectiveDrawOpacity() > 0.001 else { return }
        let path = UIBezierPath(ovalIn: bounds.insetBy(dx: 1.5, dy: 1.5))
        (isPressedVisual ? uiColor(fromArgb: 0xEE33E6B8) : uiColor(fromArgb: item.colorUInt32)).setFill()
        path.fill()
        (isSelectedInEditor ? uiColor(fromArgb: 0xFFF5C76B) : UIColor.white.withAlphaComponent(0.7)).setStroke()
        path.lineWidth = isSelectedInEditor ? 2.5 : 1.4
        path.stroke()

        let txt = "☸\n\(item.label)" as NSString
        let para = NSMutableParagraphStyle(); para.alignment = .center
        let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 10.5, weight: .bold), .foregroundColor: UIColor.white, .paragraphStyle: para]
        let r = txt.boundingRect(with: bounds.insetBy(dx: 4, dy: 4).size, options: [.usesLineFragmentOrigin], attributes: attrs, context: nil)
        txt.draw(in: CGRect(x: 2, y: (bounds.height - r.height) * 0.5, width: bounds.width - 4, height: r.height), withAttributes: attrs)
    }
}

private final class RadialWheelOverlayView: UIView {
    private static let outerR: CGFloat = 105
    private static let innerR: CGFloat = 36
    private let wheelCenter: CGPoint
    private let outerR: CGFloat = RadialWheelOverlayView.outerR
    private let innerR: CGFloat = RadialWheelOverlayView.innerR
    private let subItems: [FolderSubItem]
    private weak var host: VirtualControlsUIView?

    private var highlightedIndex: Int = -1
    private var stickyTapMode: Bool = false

    var selectedSubItem: FolderSubItem? {
        guard highlightedIndex >= 0 && highlightedIndex < subItems.count else { return nil }
        return subItems[highlightedIndex]
    }

    init(frame: CGRect, center: CGPoint, subItems: [FolderSubItem], host: VirtualControlsUIView) {
        let pad = Self.outerR + 14
        let clamped = CGPoint(
            x: max(pad, min(frame.width - pad, center.x)),
            y: max(pad, min(frame.height - pad, center.y))
        )
        self.wheelCenter = clamped
        self.subItems = subItems
        self.host = host
        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false
    }

    required init?(coder: NSCoder) { fatalError() }

    func enterStickyTapMode() {
        stickyTapMode = true
        setNeedsDisplay()
    }

    func updateFinger(_ pt: CGPoint) {
        let dx = pt.x - wheelCenter.x
        let dy = pt.y - wheelCenter.y
        let dist = hypot(dx, dy)
        let prev = highlightedIndex
        if dist < innerR || subItems.isEmpty {
            highlightedIndex = -1
        } else {
            var deg = atan2(dy, dx) * 180.0 / .pi + 90.0
            if deg < 0 { deg += 360.0 }
            let sweep = 360.0 / CGFloat(subItems.count)
            var shifted = deg + sweep * 0.5
            if shifted >= 360.0 { shifted -= 360.0 }
            highlightedIndex = min(subItems.count - 1, max(0, Int(shifted / sweep)))
        }
        if highlightedIndex != prev {
            if highlightedIndex >= 0 { host?.triggerLightHaptic() }
            setNeedsDisplay()
        }
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard stickyTapMode, let pt = touches.first?.location(in: self) else { return }
        updateFinger(pt)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard stickyTapMode else { return }
        if let sel = selectedSubItem {
            host?.fireSubItemQuick(sel)
        }
        host?.closeFolderPopups()
    }

    override func draw(_ rect: CGRect) {
        guard let ctx = UIGraphicsGetCurrentContext(), !subItems.isEmpty else { return }
        let count = subItems.count
        let sweepRad = (2.0 * CGFloat.pi) / CGFloat(count)

        for i in 0..<count {
            let start = -CGFloat.pi * 0.5 + CGFloat(i) * sweepRad - sweepRad * 0.5
            let end = start + sweepRad
            let path = UIBezierPath()
            path.addArc(withCenter: wheelCenter, radius: outerR, startAngle: start, endAngle: end, clockwise: true)
            path.addArc(withCenter: wheelCenter, radius: innerR, startAngle: end, endAngle: start, clockwise: false)
            path.close()

            let fill = (i == highlightedIndex)
                ? UIColor(red: 0.078, green: 0.722, blue: 0.651, alpha: 0.92)
                : UIColor(red: 0.08, green: 0.11, blue: 0.18, alpha: 0.88)
            fill.setFill()
            path.fill()
            UIColor.white.withAlphaComponent(0.32).setStroke()
            path.lineWidth = 1.2
            path.stroke()

            let midAngle = (start + end) * 0.5
            let labelR = (outerR + innerR) * 0.52
            let lx = wheelCenter.x + cos(midAngle) * labelR
            let ly = wheelCenter.y + sin(midAngle) * labelR
            let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 11.5, weight: .bold), .foregroundColor: UIColor.white]
            let txt = subItems[i].label as NSString
            let sz = txt.size(withAttributes: attrs)
            txt.draw(at: CGPoint(x: lx - sz.width * 0.5, y: ly - sz.height * 0.5), withAttributes: attrs)
        }

        // Center cancel circle
        let cPath = UIBezierPath(ovalIn: CGRect(x: wheelCenter.x - innerR + 3, y: wheelCenter.y - innerR + 3, width: (innerR - 3) * 2, height: (innerR - 3) * 2))
        UIColor(red: 0.06, green: 0.08, blue: 0.14, alpha: 0.92).setFill()
        cPath.fill()
        let cancelTxt = "取消" as NSString
        let cAttrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 11, weight: .bold), .foregroundColor: UIColor.lightGray]
        let cSz = cancelTxt.size(withAttributes: cAttrs)
        cancelTxt.draw(at: CGPoint(x: wheelCenter.x - cSz.width * 0.5, y: wheelCenter.y - cSz.height * 0.5), withAttributes: cAttrs)
        _ = ctx
    }
}

// MARK: - 6. List Folder Hub & Sub-Item Button

private final class ListFolderControlView: BaseControlItemView {
    override func onPlayTouchBegan(_ touch: UITouch) {
        host?.triggerLightHaptic()
        host?.toggleListFolder(for: item, hubFrame: frame)
    }

    override func draw(_ rect: CGRect) {
        guard effectiveDrawOpacity() > 0.001, let host = host else { return }
        let isOpen = host.isListFolderOpen(item.id)
        let path = UIBezierPath(roundedRect: bounds.insetBy(dx: 1.5, dy: 1.5), cornerRadius: 10)
        (isOpen ? uiColor(fromArgb: 0xEEE5A93C) : uiColor(fromArgb: item.colorUInt32)).setFill()
        path.fill()
        (isSelectedInEditor ? uiColor(fromArgb: 0xFFF5C76B) : UIColor.white.withAlphaComponent(0.65)).setStroke()
        path.lineWidth = isSelectedInEditor ? 2.4 : 1.2
        path.stroke()

        let txt = "☰ \(item.label)" as NSString
        let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 11.5, weight: .bold), .foregroundColor: UIColor.white]
        let sz = txt.size(withAttributes: attrs)
        txt.draw(at: CGPoint(x: (bounds.width - sz.width) * 0.5, y: (bounds.height - sz.height) * 0.5), withAttributes: attrs)
    }
}

private final class FolderSubButtonView: UIView {
    private let folderId: String
    private let sub: FolderSubItem
    private weak var host: VirtualControlsUIView?
    private weak var activeTouch: UITouch?
    private var isPressed = false
    private var isLatched = false

    init(frame: CGRect, folderId: String, sub: FolderSubItem, host: VirtualControlsUIView) {
        self.folderId = folderId
        self.sub = sub
        self.host = host
        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false
        isMultipleTouchEnabled = true
        isExclusiveTouch = false
    }

    required init?(coder: NSCoder) { fatalError() }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard activeTouch == nil, let t = touches.first else { return }
        activeTouch = t
        isPressed = true
        host?.triggerLightHaptic()
        if sub.triggerMode == VirtualControlType.triggerToggle {
            isLatched.toggle()
            host?.emitSubItem(sub, down: isLatched)
        } else {
            host?.emitSubItem(sub, down: true)
        }
        setNeedsDisplay()
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let at = activeTouch, touches.contains(at) else { return }
        activeTouch = nil
        isPressed = false
        if sub.triggerMode != VirtualControlType.triggerToggle {
            host?.emitSubItem(sub, down: false)
        }
        setNeedsDisplay()
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        touchesEnded(touches, with: event)
    }

    override func draw(_ rect: CGRect) {
        let path = UIBezierPath(roundedRect: bounds.insetBy(dx: 1, dy: 1), cornerRadius: 8)
        let bg = (isPressed || isLatched)
            ? UIColor(red: 0.078, green: 0.722, blue: 0.651, alpha: 0.93)
            : UIColor(red: 0.14, green: 0.18, blue: 0.27, alpha: 0.92)
        bg.setFill()
        path.fill()
        UIColor.white.withAlphaComponent(0.28).setStroke()
        path.lineWidth = 1
        path.stroke()

        let txt = sub.label as NSString
        let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 11, weight: .bold), .foregroundColor: UIColor.white]
        let sz = txt.size(withAttributes: attrs)
        txt.draw(at: CGPoint(x: (bounds.width - sz.width) * 0.5, y: (bounds.height - sz.height) * 0.5), withAttributes: attrs)
    }
}

// MARK: - SwiftUI Bridge

public struct VirtualControlsRepresentable: UIViewRepresentable {
    let client: NativeStreamClient
    @Binding var scheme: KeymapScheme
    let editMode: Bool
    @Binding var selectedItemId: String?
    let globalScale: Double
    let globalAlpha: Double
    let cameraSensitivity: Double
    let snapToGrid: Bool
    let hapticEnabled: Bool
    let autoHiddenByCursor: Bool
    let onDragStateChanged: (Bool) -> Void
    let onRequestKeyboard: () -> Void
    let onRightClickModeChanged: (Bool) -> Void
    let onMagnifierChanged: (Bool, CGFloat, CGFloat) -> Void
    let onScreenTapRequest: (CGFloat, CGFloat, Bool, Bool) -> Void

    public func makeUIView(context: Context) -> VirtualControlsUIView {
        let v = VirtualControlsUIView()
        v.client = client
        v.scheme = scheme
        v.editMode = editMode
        v.globalScale = CGFloat(globalScale)
        v.globalAlpha = CGFloat(globalAlpha)
        v.cameraSensitivity = CGFloat(cameraSensitivity)
        v.snapToGrid = snapToGrid
        v.hapticEnabled = hapticEnabled
        v.autoHiddenByCursor = autoHiddenByCursor
        v.onSchemeMutated = { updated in
            DispatchQueue.main.async { scheme = updated }
        }
        v.onSelectionChanged = { sel in
            DispatchQueue.main.async { selectedItemId = sel }
        }
        v.onDragStateChanged = onDragStateChanged
        v.onRequestKeyboard = onRequestKeyboard
        v.onRightClickModeChanged = onRightClickModeChanged
        v.onMagnifierChanged = onMagnifierChanged
        v.onScreenTapRequest = onScreenTapRequest
        return v
    }

    public func updateUIView(_ uiView: VirtualControlsUIView, context: Context) {
        uiView.client = client
        if uiView.scheme != scheme { uiView.scheme = scheme }
        if uiView.editMode != editMode { uiView.editMode = editMode }
        if uiView.selectedItemId != selectedItemId { uiView.selectedItemId = selectedItemId }
        uiView.globalScale = CGFloat(globalScale)
        uiView.globalAlpha = CGFloat(globalAlpha)
        uiView.cameraSensitivity = CGFloat(cameraSensitivity)
        uiView.snapToGrid = snapToGrid
        uiView.hapticEnabled = hapticEnabled
        uiView.autoHiddenByCursor = autoHiddenByCursor
        uiView.onSchemeMutated = { updated in
            DispatchQueue.main.async { scheme = updated }
        }
        uiView.onSelectionChanged = { sel in
            DispatchQueue.main.async { selectedItemId = sel }
        }
        uiView.onDragStateChanged = onDragStateChanged
        uiView.onRequestKeyboard = onRequestKeyboard
        uiView.onRightClickModeChanged = onRightClickModeChanged
        uiView.onMagnifierChanged = onMagnifierChanged
        uiView.onScreenTapRequest = onScreenTapRequest
    }
}
