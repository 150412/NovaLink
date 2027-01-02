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
            // Water-droplet elastic jelly squash on touch down
            UIView.animate(withDuration: 0.07, delay: 0, options: [.allowUserInteraction, .curveEaseOut]) {
                self.transform = CGAffineTransform(scaleX: 1.07, y: 0.89)
            }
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
        UIView.animate(withDuration: 0.24, delay: 0, usingSpringWithDamping: 0.48, initialSpringVelocity: 0.8, options: [.allowUserInteraction]) {
            self.transform = .identity
        }
        setNeedsDisplay()

        if item.type == VirtualControlType.funcKey && item.action == VirtualControlType.funcMagnifier {
            host.onMagnifierChanged?(false, 0.5, 0.5)
            return
        }
        host.handleStandardButtonPress(item: item, down: false)
    }

    private func resolvedVectorIconKey() -> String {
        let lbl = item.label.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let act = item.action.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        for candidate in [lbl, act] {
            if candidate.contains("attack") || candidate.contains("攻击") || candidate == "lmb" || candidate == "mouse_l" || candidate == "左键" || candidate.contains("开火") { return "attack" }
            if candidate.contains("dodge") || candidate.contains("闪避") || candidate == "rmb" || candidate == "mouse_r" || candidate == "右键" { return "dodge" }
            if candidate.contains("skill") || candidate.contains("技能") || candidate == "q" { return "skill" }
            if candidate.contains("jump") || candidate.contains("跳") { return "jump" }
            if candidate == "space" || candidate == "空格" { return "space" }
            if candidate.contains("shift") || candidate.contains("冲刺") || candidate.contains("sprint") { return "shift" }
            if candidate == "e" { return "e" }
            if candidate == "f" { return "f" }
            if candidate == "r" { return "r" }
        }
        return ""
    }

    override func draw(_ rect: CGRect) {
        guard effectiveDrawOpacity() > 0.001, let ctx = UIGraphicsGetCurrentContext(), let host = host else { return }
        let isGhost = host.editMode && item.isInvisibleInPlay
        let isActive = isPressedVisual || host.isToggled(item.id)
        let w = bounds.width, h = bounds.height
        let cx = w * 0.5, cy = h * 0.5
        let iconKey = (!host.editMode && item.round) ? resolvedVectorIconKey() : ""

        ctx.saveGState()
        if item.round {
            // Exact Image 4 Crystal Double-Ring Water-Droplet Circular Button
            let outerR = min(cx, cy) - 2.0
            guard outerR > 6 else { ctx.restoreGState(); return }
            let gap = max(2.6, outerR * 0.088)
            let innerR = max(4, outerR - gap)

            // 1. Soft Outer Neon Glow when Pressed or Selected
            if isActive || isSelectedInEditor {
                let haloCol = isSelectedInEditor
                    ? UIColor(red: 0.961, green: 0.780, blue: 0.420, alpha: 0.42)
                    : UIColor(red: 0.247, green: 0.890, blue: 0.773, alpha: 0.44)
                let colors = [haloCol.cgColor, haloCol.withAlphaComponent(0).cgColor] as CFArray
                if let grad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors, locations: [0.55, 1.0]) {
                    ctx.drawRadialGradient(grad, startCenter: CGPoint(x: cx, y: cy), startRadius: innerR * 0.6, endCenter: CGPoint(x: cx, y: cy), endRadius: outerR + 3.0, options: [])
                }
            }

            // 2. Subtle Frosted Glass Moat Between Outer & Inner Rings
            let outerCircle = UIBezierPath(ovalIn: CGRect(x: cx - outerR, y: cy - outerR, width: outerR * 2, height: outerR * 2))
            let moatCol = isGhost ? UIColor(white: 0.2, alpha: 0.14) : (isActive ? UIColor(red: 0.247, green: 0.890, blue: 0.773, alpha: 0.28) : UIColor.white.withAlphaComponent(0.16))
            moatCol.setFill()
            outerCircle.fill()

            // 3. Inner Frosted Translucent Obsidian Water-Droplet Disc
            let innerRect = CGRect(x: cx - innerR, y: cy - innerR, width: innerR * 2, height: innerR * 2)
            let innerCircle = UIBezierPath(ovalIn: innerRect)
            ctx.saveGState()
            innerCircle.addClip()
            let discColors: [CGColor]
            if isGhost {
                discColors = [uiColor(fromArgb: 0x501E293B).cgColor, uiColor(fromArgb: 0x501E293B).cgColor]
            } else if isActive {
                discColors = [
                    UIColor(red: 0.47, green: 0.98, blue: 0.88, alpha: 0.92).cgColor,
                    UIColor(red: 0.16, green: 0.79, blue: 0.68, alpha: 0.88).cgColor,
                    UIColor(red: 0.08, green: 0.36, blue: 0.34, alpha: 0.94).cgColor
                ]
            } else {
                discColors = [
                    UIColor(red: 0.24, green: 0.28, blue: 0.35, alpha: 0.56).cgColor,
                    UIColor(red: 0.11, green: 0.14, blue: 0.19, alpha: 0.68).cgColor,
                    UIColor(red: 0.07, green: 0.09, blue: 0.13, alpha: 0.78).cgColor
                ]
            }
            if let grad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: discColors as CFArray, locations: discColors.count == 3 ? [0.0, 0.58, 1.0] : [0.0, 1.0]) {
                let startPt = CGPoint(x: cx - innerR * 0.25, y: cy - innerR * 0.30)
                ctx.drawRadialGradient(grad, startCenter: startPt, startRadius: 1, endCenter: CGPoint(x: cx, y: cy), endRadius: innerR * 1.15, options: [.drawsAfterEndLocation])
            }

            // 4. Glossy Top Curved Specular Water Meniscus + Bottom Caustic Sheen
            if !isGhost {
                let topSpec = UIBezierPath(ovalIn: CGRect(x: cx - innerR * 0.72, y: cy - innerR * 0.92, width: innerR * 1.44, height: innerR * 0.76))
                ctx.saveGState()
                topSpec.addClip()
                let spColors = [UIColor.white.withAlphaComponent(isActive ? 0.58 : 0.38).cgColor, UIColor.clear.cgColor] as CFArray
                if let spGrad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: spColors, locations: [0.0, 1.0]) {
                    ctx.drawLinearGradient(spGrad, start: CGPoint(x: cx, y: cy - innerR * 0.92), end: CGPoint(x: cx, y: cy - innerR * 0.14), options: [])
                }
                ctx.restoreGState()

                let botSpec = UIBezierPath(ovalIn: CGRect(x: cx - innerR * 0.54, y: cy + innerR * 0.50, width: innerR * 1.08, height: innerR * 0.44))
                UIColor.white.withAlphaComponent(0.16).setFill()
                botSpec.fill()
            }
            ctx.restoreGState()

            // 5. Inner Concentric Crystal Hairline Ring
            (isActive ? UIColor.white.withAlphaComponent(0.86) : UIColor.white.withAlphaComponent(0.45)).setStroke()
            innerCircle.lineWidth = 1.05
            innerCircle.stroke()

            // 6. Outer Crisp Silver-White / Glowing Crystal Ring (Signature Image 4 Double Ring!)
            if isSelectedInEditor {
                uiColor(fromArgb: 0xFFF5C76B).setStroke()
                outerCircle.lineWidth = 2.8
            } else if isGhost {
                uiColor(fromArgb: 0xCC94A3B8).setStroke()
                outerCircle.lineWidth = 1.5
                let dash: [CGFloat] = [5, 4]
                outerCircle.setLineDash(dash, count: 2, phase: 0)
            } else if isActive {
                UIColor.white.setStroke()
                outerCircle.lineWidth = 2.4
            } else if item.aimOnDrag {
                uiColor(fromArgb: 0xDD5EEAD4).setStroke()
                outerCircle.lineWidth = 1.9
            } else {
                UIColor(white: 0.96, alpha: 0.84).setStroke()
                outerCircle.lineWidth = 1.85
            }
            outerCircle.stroke()

            // 7. Crisp Custom Vector Gaming Icon (above bottom caption when matched!)
            if !iconKey.isEmpty && innerR >= 18 {
                let iconCol: UIColor = isActive ? uiColor(fromArgb: 0xFF042F2E) : UIColor.white.withAlphaComponent(0.96)
                drawActionVectorIcon(in: ctx, key: iconKey, center: CGPoint(x: cx, y: cy - innerR * 0.22), size: innerR * 0.36, color: iconCol)
            }
        } else {
            // Pill / Rounded-Rect Glossy Crystal Water-Droplet Button
            let insetRect = bounds.insetBy(dx: 1.5, dy: 1.5)
            let cr = min(insetRect.width, insetRect.height) * 0.34
            let path = UIBezierPath(roundedRect: insetRect, cornerRadius: cr)
            ctx.saveGState()
            path.addClip()
            let fillColors: [CGColor] = isGhost
                ? [uiColor(fromArgb: 0x551E293B).cgColor, uiColor(fromArgb: 0x551E293B).cgColor]
                : (isActive
                    ? [UIColor(red: 0.36, green: 0.95, blue: 0.84, alpha: 0.92).cgColor, UIColor(red: 0.13, green: 0.66, blue: 0.57, alpha: 0.94).cgColor]
                    : [UIColor(red: 0.16, green: 0.20, blue: 0.26, alpha: 0.72).cgColor, UIColor(red: 0.08, green: 0.10, blue: 0.15, alpha: 0.80).cgColor])
            if let grad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: fillColors as CFArray, locations: [0.0, 1.0]) {
                ctx.drawLinearGradient(grad, start: CGPoint(x: cx, y: insetRect.minY), end: CGPoint(x: cx, y: insetRect.maxY), options: [])
            }
            if !isGhost {
                let specRect = CGRect(x: insetRect.minX + cr * 0.45, y: insetRect.minY + 2, width: max(0, insetRect.width - cr * 0.9), height: insetRect.height * 0.42)
                UIColor.white.withAlphaComponent(0.24).setFill()
                UIBezierPath(roundedRect: specRect, cornerRadius: specRect.height * 0.5).fill()
            }
            ctx.restoreGState()

            if isSelectedInEditor {
                uiColor(fromArgb: 0xFFF5C76B).setStroke()
                path.lineWidth = 2.4
            } else if isGhost {
                uiColor(fromArgb: 0xCC94A3B8).setStroke()
                path.lineWidth = 1.4
                let dash: [CGFloat] = [5, 4]
                path.setLineDash(dash, count: 2, phase: 0)
            } else if isActive {
                UIColor.white.setStroke()
                path.lineWidth = 2.0
            } else {
                UIColor(white: 0.95, alpha: 0.76).setStroke()
                path.lineWidth = 1.5
            }
            path.stroke()
        }
        ctx.restoreGState()

        // Text Label + Edit Badges (positioned at lower rim when vector icon is shown, centered otherwise!)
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

        let hasIcon = !iconKey.isEmpty && (min(cx, cy) - 5) >= 18
        let baseFs = hasIcon ? 9.6 : 11.8
        let fontSize = max(8.8, min(hasIcon ? 12.5 : 17.5, baseFs * CGFloat(item.scale) * host.globalScale))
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
        let textRect = ns.boundingRect(with: CGSize(width: bounds.width - 8, height: bounds.height - 4), options: [.usesLineFragmentOrigin, .usesFontLeading], attributes: attrs, context: nil)
        let drawY = hasIcon ? (cy + (min(cx, cy) * 0.24) - textRect.height * 0.12) : ((bounds.height - textRect.height) * 0.5)
        let drawRect = CGRect(x: 4, y: drawY, width: bounds.width - 8, height: textRect.height)
        ns.draw(in: drawRect, withAttributes: attrs)
    }

    private func drawActionVectorIcon(in ctx: CGContext, key: String, center: CGPoint, size s: CGFloat, color: UIColor) {
        ctx.saveGState()
        ctx.setStrokeColor(color.cgColor)
        ctx.setFillColor(color.cgColor)
        ctx.setLineCap(.round)
        ctx.setLineJoin(.round)
        ctx.setLineWidth(max(1.8, s * 0.17))
        let cx = center.x, cy = center.y

        switch key {
        case "attack":
            // Crisp Sword icon (Image 4 Attack!)
            ctx.move(to: CGPoint(x: cx - s * 0.65, y: cy + s * 0.65))
            ctx.addLine(to: CGPoint(x: cx + s * 0.72, y: cy - s * 0.72))
            ctx.move(to: CGPoint(x: cx - s * 0.42, y: cy + s * 0.10))
            ctx.addLine(to: CGPoint(x: cx - s * 0.08, y: cy + s * 0.44))
            ctx.strokePath()
            ctx.move(to: CGPoint(x: cx + s * 0.78, y: cy - s * 0.78))
            ctx.addLine(to: CGPoint(x: cx + s * 0.40, y: cy - s * 0.68))
            ctx.addLine(to: CGPoint(x: cx + s * 0.68, y: cy - s * 0.40))
            ctx.closePath()
            ctx.fillPath()
        case "dodge":
            // Dash crescent + right arrow (Image 4 Dodge!)
            ctx.addArc(center: CGPoint(x: cx - s * 0.12, y: cy), radius: s * 0.62, startAngle: .pi * 0.65, endAngle: .pi * 1.35, clockwise: false)
            ctx.move(to: CGPoint(x: cx - s * 0.24, y: cy))
            ctx.addLine(to: CGPoint(x: cx + s * 0.72, y: cy))
            ctx.move(to: CGPoint(x: cx + s * 0.36, y: cy - s * 0.32))
            ctx.addLine(to: CGPoint(x: cx + s * 0.72, y: cy))
            ctx.addLine(to: CGPoint(x: cx + s * 0.36, y: cy + s * 0.32))
            ctx.strokePath()
        case "skill":
            // Starburst magic ring (Image 4 Skill!)
            ctx.addEllipse(in: CGRect(x: cx - s * 0.48, y: cy - s * 0.48, width: s * 0.96, height: s * 0.96))
            for i in 0..<8 {
                let a = CGFloat(i) * .pi / 4.0
                ctx.move(to: CGPoint(x: cx + cos(a) * s * 0.56, y: cy + sin(a) * s * 0.56))
                ctx.addLine(to: CGPoint(x: cx + cos(a) * s * 0.85, y: cy + sin(a) * s * 0.85))
            }
            ctx.strokePath()
            ctx.fillEllipse(in: CGRect(x: cx - s * 0.20, y: cy - s * 0.20, width: s * 0.40, height: s * 0.40))
        case "jump":
            // Dynamic Leap / Runner silhouette (Image 4 Jump!)
            ctx.fillEllipse(in: CGRect(x: cx + s * 0.16 - s * 0.20, y: cy - s * 0.62 - s * 0.20, width: s * 0.40, height: s * 0.40))
            ctx.move(to: CGPoint(x: cx + s * 0.08, y: cy - s * 0.32))
            ctx.addLine(to: CGPoint(x: cx - s * 0.10, y: cy + s * 0.14))
            ctx.move(to: CGPoint(x: cx - s * 0.42, y: cy - s * 0.12))
            ctx.addLine(to: CGPoint(x: cx + s * 0.48, y: cy - s * 0.24))
            ctx.move(to: CGPoint(x: cx - s * 0.10, y: cy + s * 0.14))
            ctx.addLine(to: CGPoint(x: cx + s * 0.42, y: cy + s * 0.45))
            ctx.move(to: CGPoint(x: cx - s * 0.10, y: cy + s * 0.14))
            ctx.addLine(to: CGPoint(x: cx - s * 0.48, y: cy + s * 0.62))
            ctx.strokePath()
        case "space":
            // Diagonal blade slash (Image 4 Space!)
            ctx.move(to: CGPoint(x: cx - s * 0.58, y: cy + s * 0.58))
            ctx.addLine(to: CGPoint(x: cx + s * 0.58, y: cy - s * 0.58))
            ctx.move(to: CGPoint(x: cx - s * 0.22, y: cy + s * 0.58))
            ctx.addLine(to: CGPoint(x: cx + s * 0.58, y: cy - s * 0.22))
            ctx.strokePath()
        case "shift":
            // Mouse / Sprint capsule (Image 4 Shift!)
            let rRect = CGRect(x: cx - s * 0.44, y: cy - s * 0.66, width: s * 0.88, height: s * 1.32)
            ctx.addPath(UIBezierPath(roundedRect: rRect, cornerRadius: s * 0.44).cgPath)
            ctx.move(to: CGPoint(x: cx, y: cy - s * 0.42))
            ctx.addLine(to: CGPoint(x: cx, y: cy - s * 0.08))
            ctx.strokePath()
        case "e":
            // Camera / Interact icon (Image 4 E!)
            let cRect = CGRect(x: cx - s * 0.68, y: cy - s * 0.42, width: s * 1.36, height: s * 0.94)
            ctx.addPath(UIBezierPath(roundedRect: cRect, cornerRadius: s * 0.18).cgPath)
            ctx.addEllipse(in: CGRect(x: cx - s * 0.24, y: cy + s * 0.05 - s * 0.24, width: s * 0.48, height: s * 0.48))
            ctx.strokePath()
        case "f":
            // Flag / Mark icon (Image 4 F!)
            ctx.move(to: CGPoint(x: cx - s * 0.34, y: cy - s * 0.62))
            ctx.addLine(to: CGPoint(x: cx - s * 0.34, y: cy + s * 0.66))
            ctx.strokePath()
            ctx.move(to: CGPoint(x: cx - s * 0.34, y: cy - s * 0.62))
            ctx.addLine(to: CGPoint(x: cx + s * 0.52, y: cy - s * 0.30))
            ctx.addLine(to: CGPoint(x: cx - s * 0.34, y: cy + s * 0.04))
            ctx.closePath()
            ctx.fillPath()
        case "r":
            ctx.addArc(center: CGPoint(x: cx, y: cy), radius: s * 0.55, startAngle: -.pi * 0.25, endAngle: .pi * 1.25, clockwise: false)
            ctx.strokePath()
        default:
            break
        }
        ctx.restoreGState()
    }
}

// MARK: - 2. Image 4 Exact Crystal Double-Ring Frosted Glass WASD Joystick (sprintLock + dynamicStick)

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
        let outerR = min(bounds.width, bounds.height) * 0.5 - 3.0
        guard outerR > 12 else { return }
        let gap = max(3.5, outerR * 0.068)
        let innerR = outerR - gap

        ctx.saveGState()

        // 1. Subtle Frosted Glass Moat Fill
        let outerRing = UIBezierPath(ovalIn: CGRect(x: cx - outerR, y: cy - outerR, width: outerR * 2, height: outerR * 2))
        UIColor.white.withAlphaComponent(0.14).setFill()
        outerRing.fill()

        // 2. Inner Frosted Translucent Glass Disc (Image 4 exact crystal radial gradient)
        let innerRing = UIBezierPath(ovalIn: CGRect(x: cx - innerR, y: cy - innerR, width: innerR * 2, height: innerR * 2))
        ctx.saveGState()
        innerRing.addClip()
        let discColors = [
            UIColor(red: 0.28, green: 0.33, blue: 0.40, alpha: 0.46).cgColor,
            UIColor(red: 0.14, green: 0.18, blue: 0.24, alpha: 0.58).cgColor,
            UIColor(red: 0.09, green: 0.12, blue: 0.16, alpha: 0.68).cgColor
        ] as CFArray
        if let grad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: discColors, locations: [0.0, 0.58, 1.0]) {
            ctx.drawRadialGradient(grad, startCenter: CGPoint(x: cx - innerR * 0.25, y: cy - innerR * 0.28), startRadius: 2, endCenter: CGPoint(x: cx, y: cy), endRadius: innerR * 1.12, options: [.drawsAfterEndLocation])
        }

        // Curved Top Specular Glass Sheen
        let sheen = UIBezierPath(ovalIn: CGRect(x: cx - innerR * 0.72, y: cy - innerR * 0.94, width: innerR * 1.44, height: innerR * 0.66))
        UIColor.white.withAlphaComponent(0.18).setFill()
        sheen.fill()

        // 3. Signature Image 4 Subtle 45-Degree Diagonal Sector Dividers
        let diagOuter = innerR * 0.96
        let diagInner = innerR * 0.38
        ctx.setStrokeColor(UIColor.white.withAlphaComponent(0.24).cgColor)
        ctx.setLineWidth(1.0)
        for deg in [45.0, 135.0, 225.0, 315.0] {
            let rad = CGFloat(deg * .pi / 180.0)
            ctx.move(to: CGPoint(x: cx + cos(rad) * diagInner, y: cy + sin(rad) * diagInner))
            ctx.addLine(to: CGPoint(x: cx + cos(rad) * diagOuter, y: cy + sin(rad) * diagOuter))
        }
        ctx.strokePath()
        ctx.restoreGState()

        // 4. Inner & Outer Crisp Luminous Double Crystal Rings
        UIColor.white.withAlphaComponent(0.42).setStroke()
        innerRing.lineWidth = 1.1
        innerRing.stroke()

        if isSelectedInEditor {
            uiColor(fromArgb: 0xFFF5C76B).setStroke()
            outerRing.lineWidth = 2.8
        } else if sprintDown {
            uiColor(fromArgb: 0xFFFACC15).setStroke()
            outerRing.lineWidth = 3.2
        } else {
            UIColor(white: 0.96, alpha: 0.86).setStroke()
            outerRing.lineWidth = 2.1
        }
        outerRing.stroke()

        // 5. Crisp W/A/S/D Labels + Outward Directional Triangles (▲ ◀ ▶ ▼)
        let lblDist = innerR * 0.78
        let triDist = innerR * 0.54
        let triSz = max(3.6, innerR * 0.068)
        let activeCyan = uiColor(fromArgb: 0xFF3FE3C5)
        let activeGold = uiColor(fromArgb: 0xFFFACC15)

        let topStr = sprintDown ? (isArrows ? "⚡↑" : "⚡W") : (isArrows ? "↑" : "W")
        let dirs: [(String, CGPoint, CGPoint, CGFloat, Bool, Bool)] = [
            (topStr, CGPoint(x: cx, y: cy - lblDist), CGPoint(x: cx, y: cy - triDist), -.pi / 2, wDown || sprintDown, sprintDown),
            (isArrows ? "↓" : "S", CGPoint(x: cx, y: cy + lblDist), CGPoint(x: cx, y: cy + triDist), .pi / 2, sDown, false),
            (isArrows ? "←" : "A", CGPoint(x: cx - lblDist, y: cy), CGPoint(x: cx - triDist, y: cy), .pi, aDown, false),
            (isArrows ? "→" : "D", CGPoint(x: cx + lblDist, y: cy), CGPoint(x: cx + triDist, y: cy), 0, dDown, false)
        ]
        for (txt, pt, triPt, angle, lit, isSprint) in dirs {
            let col: UIColor = isSprint ? activeGold : (lit ? activeCyan : UIColor.white.withAlphaComponent(0.86))
            let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: max(11, innerR * 0.18), weight: .bold), .foregroundColor: col]
            let sz = (txt as NSString).size(withAttributes: attrs)
            (txt as NSString).draw(at: CGPoint(x: pt.x - sz.width * 0.5, y: pt.y - sz.height * 0.5), withAttributes: attrs)

            // Directional triangle pointer
            ctx.saveGState()
            ctx.translateBy(x: triPt.x, y: triPt.y)
            ctx.rotate(by: angle)
            ctx.setFillColor((lit ? col : UIColor.white.withAlphaComponent(0.54)).cgColor)
            ctx.move(to: CGPoint(x: triSz, y: 0))
            ctx.addLine(to: CGPoint(x: -triSz * 0.72, y: -triSz * 0.75))
            ctx.addLine(to: CGPoint(x: -triSz * 0.72, y: triSz * 0.75))
            ctx.closePath()
            ctx.fillPath()
            ctx.restoreGState()
        }

        // 6. Image 4 Signature 3D Glossy Translucent Water-Droplet Glass Sphere Thumb!
        let knobR = innerR * 0.34
        let travel = innerR - knobR - 3.0
        let baseCenter = originPt ?? CGPoint(x: cx, y: cy)
        let kx = baseCenter.x + normX * travel
        let ky = baseCenter.y + normY * travel
        let knobRect = CGRect(x: kx - knobR, y: ky - knobR, width: knobR * 2, height: knobR * 2)
        let knobPath = UIBezierPath(ovalIn: knobRect)

        // Soft drop shadow beneath sphere
        ctx.saveGState()
        let shadowPath = UIBezierPath(ovalIn: knobRect.offsetBy(dx: 0, dy: 2.5))
        UIColor.black.withAlphaComponent(0.32).setFill()
        shadowPath.fill()

        // 3D off-center glass sphere radial shading
        knobPath.addClip()
        let sphereColors: [CGColor] = sprintDown
            ? [UIColor.white.cgColor, UIColor(red: 1.0, green: 0.90, blue: 0.45, alpha: 0.92).cgColor, UIColor(red: 0.85, green: 0.62, blue: 0.12, alpha: 0.95).cgColor]
            : [UIColor(white: 1.0, alpha: 0.92).cgColor, UIColor(red: 0.74, green: 0.80, blue: 0.85, alpha: 0.78).cgColor, UIColor(red: 0.36, green: 0.42, blue: 0.48, alpha: 0.88).cgColor]
        if let sGrad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: sphereColors as CFArray, locations: [0.0, 0.55, 1.0]) {
            ctx.drawRadialGradient(sGrad, startCenter: CGPoint(x: kx - knobR * 0.30, y: ky - knobR * 0.32), startRadius: 1, endCenter: CGPoint(x: kx, y: ky), endRadius: knobR * 1.15, options: [.drawsAfterEndLocation])
        }

        // Top-Left Specular Water-Droplet Crescent Highlight
        let specDot = UIBezierPath(ovalIn: CGRect(x: kx - knobR * 0.58, y: ky - knobR * 0.76, width: knobR * 0.88, height: knobR * 0.48))
        UIColor.white.withAlphaComponent(0.68).setFill()
        specDot.fill()
        ctx.restoreGState()

        // Luminous Silver-White Glass Sphere Rim
        UIColor.white.withAlphaComponent(0.92).setStroke()
        knobPath.lineWidth = 1.6
        knobPath.stroke()

        ctx.restoreGState()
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
