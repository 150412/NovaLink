import UIKit

/// 1:1 Swift port of Android's WindowsTrackpadEngine.java:
/// Full Windows 10/11 Precision Touchpad state machine with:
/// - Coalesced 120Hz touch samples + asymmetric velocity smoothing + Windows EPP nonlinear acceleration
/// - Sub-pixel cursor accumulator sending IN_TRACKPAD_MOVE (eliminates OS double-acceleration)
/// - 1-finger tap left click, bottom-right corner right click, deferred double-tap-drag vs double-click
/// - Long-press drag (320ms), Drag Lock edge continuation (340ms)
/// - 2-finger tap right click, smart-axis-locked smooth scroll with 16ms inertia decay, pinch zoom
/// - 3-finger & 4-finger swipes (App Switcher, Virtual Desktops, Task View, Show Desktop, Media/Volume) & taps
/// - COOLDOWN_UNTIL_UP anti-ghost-jump protection + gesture HUD feedback pill callback
public final class WindowsTrackpadEngine {
    public enum GestureCode {
        public static let pinchBegin: UInt8 = 1
        public static let pinchDelta: UInt8 = 2
        public static let pinchEnd: UInt8 = 3
        public static let appSwitchBegin: UInt8 = 4
        public static let appSwitchStep: UInt8 = 5
        public static let appSwitchEnd: UInt8 = 6
        public static let appSwitchCancel: UInt8 = 7
        public static let taskView: UInt8 = 10
        public static let showDesktop: UInt8 = 11
        public static let desktopNext: UInt8 = 12
        public static let desktopPrev: UInt8 = 13
        public static let openSearch: UInt8 = 14
        public static let notifications: UInt8 = 15
        public static let quickSettings: UInt8 = 16
        public static let volumeUp: UInt8 = 17
        public static let volumeDown: UInt8 = 18
        public static let mediaPlayPause: UInt8 = 19
        public static let mediaNext: UInt8 = 20
        public static let mediaPrev: UInt8 = 21
    }

    private enum State {
        case idle, undecided, cursorMove
        case twoScroll, twoPinch
        case threePending, threeSwipeH, threeSwipeVCont, threeSwipeLatched
        case fourPending, fourSwipeH, fourSwipeVCont, fourSwipeLatched
        case cooldownUntilUp
    }

    public var config: TrackpadConfig
    public var hapticEnabled: Bool = true
    public weak var client: NativeStreamClient?
    public var onGestureFeedback: ((String) -> Void)?

    private var state: State = .idle
    private var trackedTouches: [UITouch: CGPoint] = [:]
    private weak var primaryTouch: UITouch?
    private var primaryDownPt: CGPoint = .zero
    private var primaryLastPt: CGPoint = .zero
    private var primaryDownTimeMs: Int64 = 0
    private var lastMoveTimeMs: Int64 = 0
    private var maxFingers: Int = 0
    private var maxDisp: CGFloat = 0

    // Cursor acceleration & sub-pixel remainders
    private var smoothVelPtMs: Double = 0
    private var remX: Double = 0
    private var remY: Double = 0

    // Click, double-tap-drag, long-press-drag, drag lock
    private var dragActive = false
    private var dragMoved = false
    private var dragContinuation = false
    private var dragSuppressedTap1 = false
    private var lastTapUpTimeMs: Int64 = 0
    private var lastTapUpPt: CGPoint = .zero
    private var lastDoubleClickUpMs: Int64 = 0
    private var pendingTap1Work: DispatchWorkItem?
    private var longPressWork: DispatchWorkItem?
    private var dragLockWork: DispatchWorkItem?

    // 2-finger scroll / pinch / inertia
    private var twoStartSpan: CGFloat = 0
    private var twoStartAvg: CGPoint = .zero
    private var twoLastAvg: CGPoint = .zero
    private var twoLastSpan: CGFloat = 0
    private var scrollAxisLock: Int = 0 // 0=none, 1=vert, 2=horiz, 3=free
    private var scrollTotalX: CGFloat = 0
    private var scrollTotalY: CGFloat = 0
    private var scrollRemX: Double = 0
    private var scrollRemY: Double = 0
    private var scrollVelX: Double = 0
    private var scrollVelY: Double = 0
    private var lastScrollMoveMs: Int64 = 0
    private var pinchAccumPt: CGFloat = 0
    private var inertiaTimer: Timer?

    // 3/4-finger swipe state
    private var multiStartAvg: CGPoint = .zero
    private var multiStepAnchor: CGPoint = .zero
    private var appSwitchActive = false

    private let lightHaptic = UIImpactFeedbackGenerator(style: .light)
    private let medHaptic = UIImpactFeedbackGenerator(style: .medium)

    public init(config: TrackpadConfig) {
        self.config = config
    }

    private func nowMs() -> Int64 {
        Int64(ProcessInfo.processInfo.systemUptime * 1000.0)
    }

    private func feedback(_ text: String, heavy: Bool = false) {
        if hapticEnabled {
            if heavy { medHaptic.impactOccurred() } else { lightHaptic.impactOccurred() }
        }
        if config.gestureHudEnabled {
            onGestureFeedback?(text)
        }
    }

    private func centroid() -> CGPoint {
        guard !trackedTouches.isEmpty else { return .zero }
        var sx: CGFloat = 0, sy: CGFloat = 0
        for p in trackedTouches.values { sx += p.x; sy += p.y }
        let c = CGFloat(trackedTouches.count)
        return CGPoint(x: sx / c, y: sy / c)
    }

    private func twoFingerSpan() -> CGFloat {
        let pts = Array(trackedTouches.values)
        guard pts.count >= 2 else { return 0 }
        return hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y)
    }

    private func stopInertia() {
        inertiaTimer?.invalidate()
        inertiaTimer = nil
        scrollVelX = 0
        scrollVelY = 0
    }

    private func cancelLongPress() {
        longPressWork?.cancel()
        longPressWork = nil
    }

    private func cancelDragLock() {
        dragLockWork?.cancel()
        dragLockWork = nil
    }

    public func reset() {
        stopInertia()
        cancelLongPress()
        cancelDragLock()
        pendingTap1Work?.cancel()
        pendingTap1Work = nil
        if dragActive {
            client?.sendMouseButton(down: false, button: 1)
            dragActive = false
        }
        if appSwitchActive {
            client?.sendTrackpadGesture(action: GestureCode.appSwitchCancel)
            appSwitchActive = false
        }
        trackedTouches.removeAll()
        primaryTouch = nil
        state = .idle
        dragMoved = false
        dragContinuation = false
        dragSuppressedTap1 = false
    }

    // MARK: - Touch Event Entry Points (in View Point Coordinates)

    public func touchesBegan(_ touches: Set<UITouch>, in view: UIView, event: UIEvent?) {
        stopInertia()
        let now = nowMs()
        let wasEmpty = trackedTouches.isEmpty

        for t in touches {
            trackedTouches[t] = t.location(in: view)
        }
        let count = trackedTouches.count
        if count > maxFingers { maxFingers = count }

        if wasEmpty, let first = touches.first {
            let pt = first.location(in: view)
            primaryTouch = first
            primaryDownPt = pt
            primaryLastPt = pt
            primaryDownTimeMs = now
            lastMoveTimeMs = now
            maxFingers = count
            maxDisp = 0
            smoothVelPtMs = 0
            remX = 0
            remY = 0
            state = .undecided
            dragMoved = false

            // Only run 1-finger drag / double-tap-drag / long-press logic when a single finger landed
            if count == 1 {
                // Drag Lock Continuation
                if dragActive && dragLockWork != nil {
                    cancelDragLock()
                    dragContinuation = true
                    dragSuppressedTap1 = false
                    state = .cursorMove
                    return
                }

                // Double-Tap-Drag detection (dragMode == 1)
                if config.dragMode == 1 {
                    let dtTap = now - lastTapUpTimeMs
                    let distTap = hypot(pt.x - lastTapUpPt.x, pt.y - lastTapUpPt.y)
                    if pendingTap1Work != nil && dtTap <= 360 && distTap <= 68 {
                        pendingTap1Work?.cancel()
                        pendingTap1Work = nil
                        client?.sendMouseButton(down: true, button: 1)
                        dragActive = true
                        dragMoved = false
                        dragContinuation = false
                        dragSuppressedTap1 = true
                        state = .cursorMove
                        return
                    } else if dtTap > 235 && dtTap <= 380 && (now - lastDoubleClickUpMs) > 320 && distTap <= 68 {
                        client?.sendMouseButton(down: true, button: 1)
                        dragActive = true
                        dragMoved = false
                        dragContinuation = false
                        dragSuppressedTap1 = false
                        state = .cursorMove
                        feedback("双击拖拽中")
                        return
                    }
                }

                // Long-Press Drag arming (dragMode == 2)
                if config.dragMode == 2 {
                    cancelLongPress()
                    let work = DispatchWorkItem { [weak self] in
                        guard let self = self, self.trackedTouches.count == 1, !self.dragActive, self.maxDisp <= 10 else { return }
                        self.client?.sendMouseButton(down: true, button: 1)
                        self.dragActive = true
                        self.dragMoved = true
                        self.dragSuppressedTap1 = false
                        self.state = .cursorMove
                        self.feedback("长按拖拽中", heavy: true)
                    }
                    longPressWork = work
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.32, execute: work)
                }
                return
            }
        }

        // Additional finger(s) landed — upgrade gesture cleanly
        cancelLongPress()
        if dragActive && count >= 2 {
            client?.sendMouseButton(down: false, button: 1)
            dragActive = false
            dragContinuation = false
        }
        let dt = now - primaryDownTimeMs

        if count == 2 {
            let canUpgrade = (state == .undecided) || (state == .cursorMove && dt < 125 && maxDisp < 14)
            if canUpgrade {
                state = .undecided
                twoStartAvg = centroid()
                twoLastAvg = twoStartAvg
                twoStartSpan = twoFingerSpan()
                twoLastSpan = twoStartSpan
                scrollAxisLock = 0
                scrollTotalX = 0
                scrollTotalY = 0
                scrollRemX = 0
                scrollRemY = 0
                pinchAccumPt = 0
            }
        } else if count == 3 {
            let canUpgrade = (state == .undecided) || (state == .twoScroll && dt < 160) || (state == .twoPinch)
            if canUpgrade {
                if state == .twoPinch { client?.sendTrackpadGesture(action: GestureCode.pinchEnd) }
                state = .threePending
                multiStartAvg = centroid()
                multiStepAnchor = multiStartAvg
            }
        } else if count >= 4 {
            if appSwitchActive {
                client?.sendTrackpadGesture(action: GestureCode.appSwitchCancel)
                appSwitchActive = false
            }
            if state == .undecided || state == .twoScroll || state == .twoPinch || state == .threePending || state == .threeSwipeH {
                if state == .twoPinch { client?.sendTrackpadGesture(action: GestureCode.pinchEnd) }
                state = .fourPending
                multiStartAvg = centroid()
                multiStepAnchor = multiStartAvg
            }
        }
    }

    public func touchesMoved(_ touches: Set<UITouch>, in view: UIView, event: UIEvent?) {
        let now = nowMs()
        if state == .cooldownUntilUp {
            for t in touches { trackedTouches[t] = t.location(in: view) }
            return
        }

        let count = trackedTouches.count

        // 1-Finger Cursor / Drag
        if count == 1, let pTouch = primaryTouch, touches.contains(pTouch) {
            let samples = event?.coalescedTouches(for: pTouch) ?? [pTouch]
            let slop: CGFloat = (config.dragMode == 2) ? 3.5 : 2.2

            for sample in samples {
                let pt = sample.location(in: view)
                let dx = pt.x - primaryLastPt.x
                let dy = pt.y - primaryLastPt.y
                let disp = hypot(pt.x - primaryDownPt.x, pt.y - primaryDownPt.y)
                if disp > maxDisp { maxDisp = disp }

                if state == .undecided && disp > slop {
                    cancelLongPress()
                    state = .cursorMove
                }

                if state == .cursorMove {
                    if dragActive && !dragMoved {
                        let dragSlop: CGFloat = dragContinuation ? 3.0 : 8.0
                        if disp > dragSlop {
                            dragMoved = true
                            if !dragContinuation { feedback("双击拖拽中") }
                        } else {
                            primaryLastPt = pt
                            continue
                        }
                    }
                    accumulateCursorSample(dx: dx, dy: dy, nowMs: now, scale: view.contentScaleFactor)
                }
                primaryLastPt = pt
                trackedTouches[pTouch] = pt
            }
            flushCursorDelta()
            return
        }

        // Update tracked coordinates for multi-finger
        for t in touches {
            trackedTouches[t] = t.location(in: view)
        }

        // 2-Finger Disambiguation / Scroll / Pinch
        if count == 2 {
            let avg = centroid()
            let span = twoFingerSpan()
            let moveDist = hypot(avg.x - twoStartAvg.x, avg.y - twoStartAvg.y)
            let spanDelta = abs(span - twoStartSpan)
            if moveDist > maxDisp { maxDisp = moveDist }

            if state == .undecided {
                if config.pinchZoom && spanDelta > 16 && spanDelta > moveDist * 1.15 {
                    state = .twoPinch
                    twoLastSpan = span
                    pinchAccumPt = 0
                    client?.sendTrackpadGesture(action: GestureCode.pinchBegin)
                } else if config.twoFingerScroll && moveDist > 10 {
                    state = .twoScroll
                    twoLastAvg = avg
                    lastScrollMoveMs = now
                }
            }

            if state == .twoScroll {
                let dx = avg.x - twoLastAvg.x
                let dy = avg.y - twoLastAvg.y
                twoLastAvg = avg
                handleTwoFingerScroll(dx: dx, dy: dy, nowMs: now)
            } else if state == .twoPinch {
                let ds = span - twoLastSpan
                twoLastSpan = span
                pinchAccumPt += ds
                while pinchAccumPt >= 22 {
                    pinchAccumPt -= 22
                    client?.sendTrackpadGesture(action: GestureCode.pinchDelta, param1: 120)
                    feedback("放大")
                }
                while pinchAccumPt <= -22 {
                    pinchAccumPt += 22
                    client?.sendTrackpadGesture(action: GestureCode.pinchDelta, param1: -120)
                    feedback("缩小")
                }
            }
            return
        }

        // 3-Finger / 4-Finger Swipes
        if count == 3 || count == 4 {
            let avg = centroid()
            let dx = avg.x - multiStartAvg.x
            let dy = avg.y - multiStartAvg.y
            let disp = hypot(dx, dy)
            if disp > maxDisp { maxDisp = disp }
            handleMultiFingerMove(fingers: count, avg: avg, dx: dx, dy: dy, disp: disp)
        }
    }

    public func touchesEnded(_ touches: Set<UITouch>, in view: UIView, event: UIEvent?) {
        let now = nowMs()
        let countBefore = trackedTouches.count
        for t in touches { trackedTouches.removeValue(forKey: t) }
        let remaining = trackedTouches.count
        let dt = now - primaryDownTimeMs

        cancelLongPress()

        // Multi-finger gesture end -> enter COOLDOWN_UNTIL_UP when partial lift occurs
        if state == .twoScroll {
            if config.scrollInertia && (now - lastScrollMoveMs) < 90 && hypot(scrollVelX, scrollVelY) > 6.0 {
                startScrollInertia()
            }
            state = remaining == 0 ? .idle : .cooldownUntilUp
            if remaining == 0 { primaryTouch = nil }
            return
        }
        if state == .twoPinch {
            client?.sendTrackpadGesture(action: GestureCode.pinchEnd)
            state = remaining == 0 ? .idle : .cooldownUntilUp
            if remaining == 0 { primaryTouch = nil }
            return
        }
        if state == .threeSwipeH || state == .fourSwipeH {
            if appSwitchActive {
                client?.sendTrackpadGesture(action: GestureCode.appSwitchEnd)
                appSwitchActive = false
            }
            state = remaining == 0 ? .idle : .cooldownUntilUp
            if remaining == 0 { primaryTouch = nil }
            return
        }
        if state == .threeSwipeVCont || state == .threeSwipeLatched || state == .fourSwipeVCont || state == .fourSwipeLatched {
            state = remaining == 0 ? .idle : .cooldownUntilUp
            if remaining == 0 { primaryTouch = nil }
            return
        }

        // Multi-finger Taps (triggered when all fingers finish lifting cleanly)
        if remaining == 0 {
            defer {
                state = .idle
                primaryTouch = nil
                maxFingers = 0
            }

            if state == .cooldownUntilUp { return }

            // 1-Finger Drag release / Double-click disambiguation / Drag Lock
            if dragActive {
                if !dragMoved && dt < 250 && !dragContinuation {
                    let needSecondClick = dragSuppressedTap1
                    dragSuppressedTap1 = false
                    client?.sendMouseButton(down: false, button: 1)
                    dragActive = false
                    lastDoubleClickUpMs = now
                    if needSecondClick {
                        // Genuine double-click (tap 1 was deferred and cancelled, so emit click #2 now)
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.04) { [weak self] in
                            self?.client?.sendMouseButton(down: true, button: 1)
                            DispatchQueue.main.asyncAfter(deadline: .now() + 0.04) { [weak self] in
                                self?.client?.sendMouseButton(down: false, button: 1)
                            }
                        }
                    }
                    return
                }
                dragSuppressedTap1 = false
                if dragContinuation && !dragMoved && dt < 210 && maxDisp < 5 {
                    client?.sendMouseButton(down: false, button: 1)
                    dragActive = false
                    dragContinuation = false
                    return
                }
                if config.dragLock && dragMoved {
                    cancelDragLock()
                    feedback("拖拽锁定")
                    let w = DispatchWorkItem { [weak self] in
                        guard let self = self else { return }
                        if self.dragActive {
                            self.client?.sendMouseButton(down: false, button: 1)
                            self.dragActive = false
                            self.dragContinuation = false
                        }
                    }
                    dragLockWork = w
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.34, execute: w)
                    return
                }
                client?.sendMouseButton(down: false, button: 1)
                dragActive = false
                dragContinuation = false
                return
            }

            // 1-Finger Tap -> Left Click (or Bottom-Right Corner Right Click)
            if maxFingers == 1 && ((state == .undecided && dt < 260 && maxDisp < 12) || (state == .cursorMove && dt < 160 && maxDisp < 11)) {
                if config.bottomRightClick && primaryDownPt.x >= view.bounds.width * 0.78 && primaryDownPt.y >= view.bounds.height * 0.76 {
                    emitQuickMouseClick(button: 3, holdMs: 45)
                    feedback("右键")
                    return
                }
                guard config.singleFingerTap else { return }
                lastTapUpTimeMs = now
                lastTapUpPt = primaryDownPt
                if config.dragMode == 1 && (now - lastDoubleClickUpMs) > 320 {
                    pendingTap1Work?.cancel()
                    let work = DispatchWorkItem { [weak self] in
                        self?.pendingTap1Work = nil
                        self?.emitQuickMouseClick(button: 1, holdMs: 42)
                    }
                    pendingTap1Work = work
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.235, execute: work)
                } else {
                    emitQuickMouseClick(button: 1, holdMs: 42)
                }
                return
            }

            // 2-Finger Tap -> Right Click
            if maxFingers == 2 && config.twoFingerRightClick && dt < 280 && maxDisp < 18 {
                emitQuickMouseClick(button: 3, holdMs: 45)
                feedback("右键")
                return
            }

            // 3-Finger Tap
            if maxFingers == 3 && state == .threePending && dt < 300 && maxDisp < 22 {
                executeMultiTap(action: config.threeFingerTap)
                return
            }

            // 4-Finger Tap
            if maxFingers >= 4 && state == .fourPending && dt < 320 && maxDisp < 26 {
                executeMultiTap(action: config.fourFingerTap)
                return
            }
        } else if countBefore > 1 && state != .undecided && state != .threePending && state != .fourPending {
            state = .cooldownUntilUp
        }
    }

    public func touchesCancelled(_ touches: Set<UITouch>, in view: UIView, event: UIEvent?) {
        reset()
    }

    // MARK: - Precision Cursor Acceleration Math

    private func accumulateCursorSample(dx: CGFloat, dy: CGFloat, nowMs: Int64, scale: CGFloat) {
        let dtMs = max(2.0, min(32.0, Double(nowMs - lastMoveTimeMs)))
        lastMoveTimeMs = nowMs
        let distPt = Double(hypot(dx, dy))
        let instVel = distPt / dtMs

        if instVel >= smoothVelPtMs {
            smoothVelPtMs = smoothVelPtMs * 0.55 + instVel * 0.45
        } else {
            smoothVelPtMs = min(smoothVelPtMs * 0.15 + instVel * 0.85, instVel * 1.10)
        }

        let accel: Double
        if !config.pointerAcceleration {
            accel = 1.0
        } else if smoothVelPtMs <= 0.16 {
            accel = 0.62
        } else if smoothVelPtMs <= 0.85 {
            accel = 0.62 + ((smoothVelPtMs - 0.16) / 0.69) * (1.12 - 0.62)
        } else {
            accel = 1.12 + min(0.63, sqrt((smoothVelPtMs - 0.85) * 0.40) * 0.63)
        }

        let scaleFactor = max(0.65 * Double(scale), min(1.45 * Double(scale), 2.50))
        let gain = config.cursorSpeed * scaleFactor * accel
        remX += Double(dx) * gain
        remY += Double(dy) * gain
    }

    private func flushCursorDelta() {
        let ix = Int(round(remX))
        let iy = Int(round(remY))
        guard ix != 0 || iy != 0 else { return }
        remX -= Double(ix)
        remY -= Double(iy)
        let cx = Int16(clamping: max(-32000, min(32000, ix)))
        let cy = Int16(clamping: max(-32000, min(32000, iy)))
        client?.sendTrackpadMove(dx: cx, dy: cy)
    }

    // MARK: - 2-Finger Smart-Axis Scroll & Inertia

    private func handleTwoFingerScroll(dx: CGFloat, dy: CGFloat, nowMs: Int64) {
        let dtMs = max(4.0, min(40.0, Double(nowMs - lastScrollMoveMs)))
        lastScrollMoveMs = nowMs

        scrollTotalX += abs(dx)
        scrollTotalY += abs(dy)
        if scrollAxisLock == 0 && (scrollTotalX + scrollTotalY) > 14 {
            if scrollTotalY > scrollTotalX * 2.2 { scrollAxisLock = 1 }
            else if scrollTotalX > scrollTotalY * 2.2 { scrollAxisLock = 2 }
            else { scrollAxisLock = 3 }
        } else if scrollAxisLock == 1 && abs(dx) > 36 {
            scrollAxisLock = 3
        } else if scrollAxisLock == 2 && abs(dy) > 36 {
            scrollAxisLock = 3
        }

        let effDx: Double = (scrollAxisLock == 1) ? 0 : Double(dx)
        let effDy: Double = (scrollAxisLock == 2) ? 0 : Double(dy)

        let signY: Double = config.naturalScroll ? 1.0 : -1.0
        let signX: Double = config.naturalScroll ? -1.0 : 1.0
        let wx = effDx * 5.2 * signX
        let wy = effDy * 5.2 * signY

        scrollRemX += wx
        scrollRemY += wy
        scrollVelX = scrollVelX * 0.55 + (wx * 16.0 / dtMs) * 0.45
        scrollVelY = scrollVelY * 0.55 + (wy * 16.0 / dtMs) * 0.45

        if abs(scrollRemY) >= 12 || abs(scrollRemX) >= 12 {
            let iy = Int16(clamping: Int(round(scrollRemY)))
            let ix = Int16(clamping: Int(round(scrollRemX)))
            scrollRemY -= Double(iy)
            scrollRemX -= Double(ix)
            client?.sendMouseScroll(dy: iy, dx: ix)
        }
    }

    private func startScrollInertia() {
        stopInertia()
        var vx = scrollVelX
        var vy = scrollVelY
        var rx: Double = 0
        var ry: Double = 0
        inertiaTimer = Timer.scheduledTimer(withTimeInterval: 0.016, repeats: true) { [weak self] timer in
            guard let self = self else { timer.invalidate(); return }
            vx *= 0.89
            vy *= 0.89
            if hypot(vx, vy) < 2.2 {
                timer.invalidate()
                self.inertiaTimer = nil
                return
            }
            rx += vx
            ry += vy
            if abs(rx) >= 6 || abs(ry) >= 6 {
                let ix = Int16(clamping: Int(round(rx)))
                let iy = Int16(clamping: Int(round(ry)))
                rx -= Double(ix)
                ry -= Double(iy)
                self.client?.sendMouseScroll(dy: iy, dx: ix)
            }
        }
    }

    // MARK: - 3-Finger & 4-Finger Swipes / Taps

    private func handleMultiFingerMove(fingers: Int, avg: CGPoint, dx: CGFloat, dy: CGFloat, disp: CGFloat) {
        let mode = (fingers == 3) ? config.threeFingerSwipe : config.fourFingerSwipe
        guard mode != 0 else { return }

        let isPending = (state == .threePending || state == .fourPending)
        if isPending && disp >= 26 {
            let isVert = abs(dy) >= abs(dx) * 1.15
            if isVert {
                if mode == 3 { // Volume continuous
                    state = (fingers == 3) ? .threeSwipeVCont : .fourSwipeVCont
                    multiStepAnchor = avg
                } else {
                    state = (fingers == 3) ? .threeSwipeLatched : .fourSwipeLatched
                    if dy < 0 {
                        client?.sendTrackpadGesture(action: GestureCode.taskView)
                        feedback("任务视图", heavy: true)
                    } else {
                        client?.sendTrackpadGesture(action: GestureCode.showDesktop)
                        feedback("显示桌面", heavy: true)
                    }
                }
            } else {
                if mode == 1 { // App Switcher
                    state = (fingers == 3) ? .threeSwipeH : .fourSwipeH
                    multiStepAnchor = avg
                    appSwitchActive = true
                    let dir: Int16 = dx > 0 ? 1 : -1
                    client?.sendTrackpadGesture(action: GestureCode.appSwitchBegin, param1: dir)
                    feedback("切换应用")
                } else if mode == 2 { // Virtual Desktops
                    state = (fingers == 3) ? .threeSwipeH : .fourSwipeH
                    multiStepAnchor = avg
                    if dx < 0 {
                        client?.sendTrackpadGesture(action: GestureCode.desktopNext)
                        feedback("下一个桌面", heavy: true)
                    } else {
                        client?.sendTrackpadGesture(action: GestureCode.desktopPrev)
                        feedback("上一个桌面", heavy: true)
                    }
                } else if mode == 3 { // Media Track
                    state = (fingers == 3) ? .threeSwipeLatched : .fourSwipeLatched
                    if dx > 0 {
                        client?.sendTrackpadGesture(action: GestureCode.mediaNext)
                        feedback("下一曲", heavy: true)
                    } else {
                        client?.sendTrackpadGesture(action: GestureCode.mediaPrev)
                        feedback("上一曲", heavy: true)
                    }
                }
            }
            return
        }

        if state == .threeSwipeH || state == .fourSwipeH {
            let stepDx = avg.x - multiStepAnchor.x
            if mode == 1 && appSwitchActive {
                if abs(stepDx) >= 42 {
                    let dir: Int16 = stepDx > 0 ? 1 : -1
                    client?.sendTrackpadGesture(action: GestureCode.appSwitchStep, param1: dir)
                    multiStepAnchor.x = avg.x
                    feedback(dir > 0 ? "切换窗口 ›" : "‹ 切换窗口")
                }
            } else if mode == 2 {
                if abs(stepDx) >= 58 {
                    if stepDx < 0 {
                        client?.sendTrackpadGesture(action: GestureCode.desktopNext)
                        feedback("下一个桌面")
                    } else {
                        client?.sendTrackpadGesture(action: GestureCode.desktopPrev)
                        feedback("上一个桌面")
                    }
                    multiStepAnchor.x = avg.x
                }
            }
        } else if state == .threeSwipeVCont || state == .fourSwipeVCont {
            let stepDy = avg.y - multiStepAnchor.y
            if abs(stepDy) >= 18 {
                if stepDy < 0 {
                    client?.sendTrackpadGesture(action: GestureCode.volumeUp)
                    feedback("音量 +")
                } else {
                    client?.sendTrackpadGesture(action: GestureCode.volumeDown)
                    feedback("音量 -")
                }
                multiStepAnchor.y = avg.y
            }
        }
    }

    private func executeMultiTap(action: Int) {
        switch action {
        case 1:
            client?.sendTrackpadGesture(action: GestureCode.openSearch)
            feedback("搜索 (Win+S)", heavy: true)
        case 2:
            emitQuickMouseClick(button: 2, holdMs: 45)
            feedback("鼠标中键", heavy: true)
        case 3:
            client?.sendTrackpadGesture(action: GestureCode.mediaPlayPause)
            feedback("播放 / 暂停", heavy: true)
        case 4:
            client?.sendTrackpadGesture(action: GestureCode.notifications)
            feedback("通知中心 (Win+N)", heavy: true)
        case 5:
            client?.sendTrackpadGesture(action: GestureCode.quickSettings)
            feedback("快速设置 (Win+A)", heavy: true)
        default:
            break
        }
    }

    private func emitQuickMouseClick(button: UInt8, holdMs: Int) {
        client?.sendMouseButton(down: true, button: button)
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(holdMs)) { [weak self] in
            self?.client?.sendMouseButton(down: false, button: button)
        }
    }
}
