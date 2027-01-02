import SwiftUI
import UIKit

// MARK: - 1. Liquid Water-Droplet Flowing Bar (Concave Cubic-Bezier Metaball Bridge)

/// Horizontal bar whose active indicator behaves like a glossy translucent water droplet
/// flowing with a real concave cubic-Bezier liquid metaball neck between buttons/tabs,
/// complete with curved top specular meniscus sheen, luminous halo glow, and arrival ripple.
public struct LiquidDropletFlowBar<Content: View>: View {
    public let count: Int
    public let selectedIndex: Int
    public let cyanAccent: Bool
    public let dark: Bool
    public let cornerRadius: CGFloat
    private let content: Content

    @State private var prevIndex: Int
    @State private var flowProgress: CGFloat = 1.0
    @State private var rippleProgress: CGFloat = 1.0

    public init(
        count: Int,
        selectedIndex: Int,
        cyanAccent: Bool = true,
        dark: Bool = true,
        cornerRadius: CGFloat = 24,
        @ViewBuilder content: () -> Content
    ) {
        self.count = max(1, count)
        self.selectedIndex = max(0, min(max(0, count - 1), selectedIndex))
        self.cyanAccent = cyanAccent
        self.dark = dark
        self.cornerRadius = cornerRadius
        self.content = content()
        self._prevIndex = State(initialValue: max(0, min(max(0, count - 1), selectedIndex)))
    }

    public var body: some View {
        ZStack {
            LiquidDropletFlowBackdrop(
                count: count,
                fromIndex: prevIndex,
                toIndex: selectedIndex,
                progress: flowProgress,
                ripple: rippleProgress,
                cyanAccent: cyanAccent,
                dark: dark
            )
            .allowsHitTesting(false)

            HStack(spacing: 0) {
                content
            }
        }
        .onChange(of: selectedIndex) { newIdx in
            let clamped = max(0, min(count - 1, newIdx))
            flowProgress = 0.0
            rippleProgress = 0.0
            withAnimation(.spring(response: 0.40, dampingFraction: 0.72, blendDuration: 0.08)) {
                flowProgress = 1.0
            }
            withAnimation(.easeOut(duration: 0.48).delay(0.14)) {
                rippleProgress = 1.0
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.44) {
                if selectedIndex == clamped {
                    prevIndex = clamped
                }
            }
        }
        .onAppear {
            prevIndex = selectedIndex
            flowProgress = 1.0
            rippleProgress = 1.0
        }
    }
}

private struct LiquidDropletFlowBackdrop: View, Animatable {
    let count: Int
    let fromIndex: Int
    let toIndex: Int
    var progress: CGFloat
    var ripple: CGFloat
    let cyanAccent: Bool
    let dark: Bool

    var animatableData: AnimatablePair<CGFloat, CGFloat> {
        get { AnimatablePair(progress, ripple) }
        set {
            progress = newValue.first
            ripple = newValue.second
        }
    }

    var body: some View {
        Canvas { ctx, size in
            let n = max(1, count)
            let w = size.width
            let h = size.height
            guard w > 8, h > 8 else { return }

            let inset: CGFloat = 2.0
            let slotW = w / CGFloat(n)
            let fromX = CGFloat(fromIndex) * slotW + inset
            let toX = CGFloat(toIndex) * slotW + inset
            let pillW = max(24.0, slotW - inset * 2.0)

            let t = max(0.0, min(1.0, progress))
            let moving = (fromIndex != toIndex) && t < 0.985

            let drawX: CGFloat
            let drawW: CGFloat
            let drawTop: CGFloat
            let drawBot: CGFloat

            let stretchPhase = sin(t * .pi)
            let vertPinch = moving ? (stretchPhase * min(h * 0.13, 3.2)) : 0.0

            if moving {
                // Leading droplet head glides rapidly while trailing tail follows smoothly, stretching a concave liquid bridge
                let rawHead = min(1.0, t * 1.55)
                let headT = 1.0 - pow(1.0 - rawHead, 3.0)
                let rawTail = max(0.0, (t - 0.16) / 0.84)
                let tailT = rawTail * rawTail * (3.0 - 2.0 * rawTail)

                let headL = fromX + (toX - fromX) * headT
                let headR = headL + pillW
                let tailL = fromX + (toX - fromX) * tailT
                let tailR = tailL + pillW

                drawX = min(headL, tailL)
                let drawRight = max(headR, tailR)
                drawW = max(h, drawRight - drawX)
                drawTop = inset + vertPinch * 0.45
                drawBot = h - inset - vertPinch * 0.45
            } else {
                drawX = toX
                drawW = pillW
                drawTop = inset
                drawBot = h - inset
            }

            let drawH = max(6.0, drawBot - drawTop)
            let rad = drawH * 0.5
            let right = drawX + drawW

            let accentCol: Color = cyanAccent
                ? (dark ? Color(red: 0.247, green: 0.890, blue: 0.773) : Color(red: 0.051, green: 0.580, blue: 0.533))
                : (dark ? Color(red: 0.961, green: 0.780, blue: 0.420) : Color(red: 0.722, green: 0.525, blue: 0.180))
            let brightCol: Color = cyanAccent
                ? (dark ? Color(red: 0.616, green: 0.988, blue: 0.910) : Color(red: 0.247, green: 0.890, blue: 0.773))
                : (dark ? Color(red: 1.000, green: 0.898, blue: 0.659) : Color(red: 0.910, green: 0.776, blue: 0.518))

            // Build true concave cubic-Bezier metaball droplet path while flowing
            var dropletPath = Path()
            if moving && drawW > drawH * 1.32 {
                let pinch = stretchPhase * min(drawH * 0.24, 6.2)
                let midX = (drawX + right) * 0.5
                dropletPath.move(to: CGPoint(x: drawX + rad, y: drawTop))
                dropletPath.addCurve(
                    to: CGPoint(x: right - rad, y: drawTop),
                    control1: CGPoint(x: midX - drawW * 0.14, y: drawTop + pinch),
                    control2: CGPoint(x: midX + drawW * 0.14, y: drawTop + pinch)
                )
                dropletPath.addArc(
                    center: CGPoint(x: right - rad, y: drawTop + rad),
                    radius: rad,
                    startAngle: .degrees(-90),
                    endAngle: .degrees(90),
                    clockwise: false
                )
                dropletPath.addCurve(
                    to: CGPoint(x: drawX + rad, y: drawBot),
                    control1: CGPoint(x: midX + drawW * 0.14, y: drawBot - pinch),
                    control2: CGPoint(x: midX - drawW * 0.14, y: drawBot - pinch)
                )
                dropletPath.addArc(
                    center: CGPoint(x: drawX + rad, y: drawTop + rad),
                    radius: rad,
                    startAngle: .degrees(90),
                    endAngle: .degrees(270),
                    clockwise: false
                )
                dropletPath.closeSubpath()
            } else {
                dropletPath.addRoundedRect(
                    in: CGRect(x: drawX, y: drawTop, width: drawW, height: drawH),
                    cornerSize: CGSize(width: rad, height: rad)
                )
            }

            // 1. Soft Neon Water-Droplet Outer Halo Glow
            for g in (1...3).reversed() {
                let exp = CGFloat(g) * 2.2
                let haloRect = CGRect(x: drawX - exp, y: drawTop - exp * 0.65, width: drawW + exp * 2, height: drawH + exp * 1.3)
                let haloPath = Path(roundedRect: haloRect, cornerRadius: rad + exp)
                let op = dark ? Double(4 - g) * 0.055 : Double(4 - g) * 0.04
                ctx.fill(haloPath, with: .color(accentCol.opacity(op)))
            }

            // 2. Translucent Glossy Water-Droplet Liquid Body Fill
            let bodyGrad = Gradient(stops: [
                .init(color: brightCol.opacity(dark ? 0.44 : 0.78), location: 0.0),
                .init(color: accentCol.opacity(dark ? 0.30 : 0.70), location: 0.52),
                .init(color: accentCol.opacity(dark ? 0.48 : 0.86), location: 1.0)
            ])
            ctx.fill(
                dropletPath,
                with: .linearGradient(bodyGrad, startPoint: CGPoint(x: drawX, y: drawTop), endPoint: CGPoint(x: drawX, y: drawBot))
            )

            // 3. Curved Top Specular Meniscus Sheen (signature water-droplet glass reflection!)
            let specPad = max(rad * 0.42, 7.0)
            if drawW > specPad * 2 + 4 {
                let specH = drawH * 0.42
                let specRect = CGRect(x: drawX + specPad, y: drawTop + 1.8, width: drawW - specPad * 2, height: specH)
                let specPath = Path(roundedRect: specRect, cornerRadius: specH * 0.5)
                let specGrad = Gradient(colors: [Color.white.opacity(0.46), Color.white.opacity(0.08), Color.clear])
                ctx.fill(
                    specPath,
                    with: .linearGradient(specGrad, startPoint: CGPoint(x: drawX, y: specRect.minY), endPoint: CGPoint(x: drawX, y: specRect.maxY))
                )
            }

            // 4. Crisp Luminous Water-Droplet Rim Border
            let rimGrad = Gradient(stops: [
                .init(color: Color.white.opacity(0.82), location: 0.0),
                .init(color: brightCol.opacity(0.88), location: 0.45),
                .init(color: accentCol.opacity(0.82), location: 1.0)
            ])
            ctx.stroke(
                dropletPath,
                with: .linearGradient(rimGrad, startPoint: CGPoint(x: drawX, y: drawTop), endPoint: CGPoint(x: right, y: drawBot)),
                lineWidth: 1.25
            )

            // 5. Arrival Water Ripple Ring
            let rip = max(0.0, min(1.0, ripple))
            if rip > 0.01 && rip < 0.99 {
                let exp = rip * 9.0
                let rRect = CGRect(x: toX - exp, y: inset - exp * 0.45, width: pillW + exp * 2, height: (h - inset * 2) + exp * 0.9)
                let rPath = Path(roundedRect: rRect, cornerRadius: (h - inset * 2) * 0.5 + exp)
                ctx.stroke(rPath, with: .color(brightCol.opacity(Double(1.0 - rip) * 0.58)), lineWidth: 1.35 * (1.0 - rip * 0.45))
            }
        }
    }
}

// MARK: - 2. Standalone Glossy Water-Droplet Pill / Button Background & Jelly Spring Style

public struct WaterDropletPillBackground: View {
    public let accent: Color
    public let active: Bool
    public let dark: Bool
    public let cornerRadius: CGFloat

    public init(accent: Color, active: Bool = false, dark: Bool = true, cornerRadius: CGFloat = 18) {
        self.accent = accent
        self.active = active
        self.dark = dark
        self.cornerRadius = cornerRadius
    }

    public var body: some View {
        ZStack {
            // Frosted liquid droplet body
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .fill(
                    LinearGradient(
                        colors: active
                            ? [
                                accent.opacity(dark ? 0.42 : 0.80),
                                dark ? Color(red: 0.11, green: 0.14, blue: 0.18).opacity(0.84) : accent.opacity(0.90),
                                accent.opacity(dark ? 0.36 : 0.85)
                              ]
                            : [
                                dark ? Color(red: 0.17, green: 0.20, blue: 0.25).opacity(0.76) : Color.white.opacity(0.94),
                                dark ? Color(red: 0.09, green: 0.11, blue: 0.15).opacity(0.82) : Color(red: 0.92, green: 0.90, blue: 0.86).opacity(0.92)
                              ],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                )

            // Curved top specular water meniscus sheen
            GeometryReader { g in
                let insetX = max(min(cornerRadius * 0.38, g.size.width * 0.18), 6)
                Capsule()
                    .fill(
                        LinearGradient(
                            colors: [
                                Color.white.opacity(active ? 0.42 : (dark ? 0.22 : 0.55)),
                                Color.clear
                            ],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                    )
                    .frame(width: max(0, g.size.width - insetX * 2), height: max(4, g.size.height * 0.40))
                    .position(x: g.size.width * 0.5, y: max(2, g.size.height * 0.22))
            }
            .allowsHitTesting(false)

            // Crisp luminous rim border
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .strokeBorder(
                    LinearGradient(
                        colors: active
                            ? [Color.white.opacity(0.86), accent.opacity(0.94), accent.opacity(0.78)]
                            : [Color.white.opacity(dark ? 0.32 : 0.55), accent.opacity(dark ? 0.34 : 0.24)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ),
                    lineWidth: active ? 1.55 : 0.95
                )
        }
        .shadow(
            color: active ? accent.opacity(dark ? 0.42 : 0.28) : Color.black.opacity(dark ? 0.22 : 0.07),
            radius: active ? 12 : 5,
            x: 0,
            y: active ? 3 : 2
        )
    }
}

/// Elastic jelly water-droplet spring press style (squash-and-stretch on touch down).
public struct WaterDropletButtonStyle: ButtonStyle {
    public init() {}

    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(
                x: configuration.isPressed ? 1.055 : 1.0,
                y: configuration.isPressed ? 0.915 : 1.0
            )
            .brightness(configuration.isPressed ? 0.06 : 0.0)
            .animation(.spring(response: 0.26, dampingFraction: 0.56), value: configuration.isPressed)
    }
}

// MARK: - 3. Image 4 Glowing Champagne-Gold Discrete Resolution Slider (720P — 1080P — 2K — 4K 原画)

public struct GoldResolutionNodeSlider: View {
    public let selectedStop: Int // 0=720P, 1=1080P, 2=2K, 3=4K 原画
    public let onSelect: (Int) -> Void

    private let labels = ["720P", "1080P", "2K", "4K 原画"]
    @State private var dragStop: CGFloat? = nil

    public init(selectedStop: Int, onSelect: @escaping (Int) -> Void) {
        self.selectedStop = max(0, min(3, selectedStop))
        self.onSelect = onSelect
    }

    public var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let padX: CGFloat = 24
            let trackY: CGFloat = 18
            let span = max(1, w - padX * 2)
            let curStop = dragStop ?? CGFloat(selectedStop)
            let knobX = padX + (curStop / 3.0) * span

            ZStack(alignment: .topLeading) {
                // Background track
                Capsule()
                    .fill(Color.white.opacity(0.28))
                    .frame(width: span, height: 2.6)
                    .position(x: padX + span * 0.5, y: trackY)

                // Active champagne-gold glowing track
                Capsule()
                    .fill(
                        LinearGradient(
                            colors: [NovaTheme.champagneGold.opacity(0.60), NovaTheme.champagneGoldBright],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                    )
                    .frame(width: max(4, knobX - padX), height: 3.2)
                    .position(x: padX + max(2, (knobX - padX) * 0.5), y: trackY)

                // Discrete stop dots + labels
                ForEach(0..<4, id: \.self) { i in
                    let nx = padX + (CGFloat(i) / 3.0) * span
                    let reached = i <= Int(round(curStop))
                    let isSel = i == Int(round(curStop))

                    Circle()
                        .fill(reached ? NovaTheme.champagneGoldBright : Color.white.opacity(0.45))
                        .frame(width: 8, height: 8)
                        .position(x: nx, y: trackY)

                    Text(labels[i])
                        .font(.system(size: 11, weight: isSel ? .bold : .semibold))
                        .foregroundColor(isSel ? NovaTheme.champagneGoldBright : Color.white.opacity(0.72))
                        .fixedSize()
                        .position(x: nx, y: 40)
                }

                // Signature Image 4 Luminous Double-Ring Gold Water-Droplet Halo Knob
                ZStack {
                    Circle()
                        .fill(
                            RadialGradient(
                                colors: [NovaTheme.champagneGoldBright.opacity(0.65), NovaTheme.champagneGold.opacity(0.18), .clear],
                                center: .center,
                                startRadius: 2,
                                endRadius: 17
                            )
                        )
                        .frame(width: 34, height: 34)
                    Circle()
                        .strokeBorder(NovaTheme.champagneGoldBright.opacity(0.92), lineWidth: 1.7)
                        .frame(width: 21, height: 21)
                    Circle()
                        .fill(
                            RadialGradient(
                                colors: [.white, NovaTheme.champagneGold],
                                center: UnitPoint(x: 0.35, y: 0.32),
                                startRadius: 0.5,
                                endRadius: 8
                            )
                        )
                        .frame(width: 12, height: 12)
                }
                .position(x: knobX, y: trackY)
                .animation(.spring(response: 0.28, dampingFraction: 0.78), value: selectedStop)
            }
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { val in
                        let frac = max(0.0, min(1.0, (val.location.x - padX) / span))
                        dragStop = frac * 3.0
                    }
                    .onEnded { val in
                        let frac = max(0.0, min(1.0, (val.location.x - padX) / span))
                        let nearest = Int(round(frac * 3.0))
                        dragStop = nil
                        UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        onSelect(nearest)
                    }
            )
        }
        .frame(height: 52)
    }
}

// MARK: - 4. Image 1 Glowing Cyan QR Scan Viewfinder Card

public struct QrViewfinderCard: View {
    public let dark: Bool

    public init(dark: Bool = true) {
        self.dark = dark
    }

    public var body: some View {
        let cyan = dark ? Color(red: 0.247, green: 0.890, blue: 0.773) : Color(red: 0.051, green: 0.580, blue: 0.533)
        ZStack {
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .fill(
                    LinearGradient(
                        colors: dark
                            ? [Color(red: 0.067, green: 0.098, blue: 0.137).opacity(0.95), Color(red: 0.043, green: 0.071, blue: 0.094).opacity(0.96)]
                            : [Color(red: 0.95, green: 0.98, blue: 0.97), Color(red: 0.89, green: 0.95, blue: 0.93)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    )
                )

            // Central emerald-cyan ambient aura
            Circle()
                .fill(
                    RadialGradient(
                        colors: [cyan.opacity(dark ? 0.44 : 0.26), cyan.opacity(dark ? 0.14 : 0.06), .clear],
                        center: .center,
                        startRadius: 4,
                        endRadius: 68
                    )
                )
                .offset(y: -12)

            Canvas { ctx, size in
                let cx = size.width * 0.5
                let cy = size.height * 0.44
                let lensR = min(size.width, size.height) * 0.24
                let boxHalf = min(size.width, size.height) * 0.30
                let arm = boxHalf * 0.38

                // Concentric glowing glass lens rings
                ctx.stroke(
                    Path(ellipseIn: CGRect(x: cx - lensR * 1.18, y: cy - lensR * 1.18, width: lensR * 2.36, height: lensR * 2.36)),
                    with: .color(cyan.opacity(0.72)),
                    lineWidth: 1.5
                )
                let innerDisc = Path(ellipseIn: CGRect(x: cx - lensR * 0.85, y: cy - lensR * 0.85, width: lensR * 1.70, height: lensR * 1.70))
                ctx.fill(
                    innerDisc,
                    with: .radialGradient(
                        Gradient(colors: [cyan.opacity(0.55), Color(red: 0.06, green: 0.15, blue: 0.17).opacity(0.88)]),
                        center: CGPoint(x: cx - lensR * 0.2, y: cy - lensR * 0.2),
                        startRadius: 2,
                        endRadius: lensR
                    )
                )
                ctx.stroke(
                    Path(ellipseIn: CGRect(x: cx - lensR * 0.52, y: cy - lensR * 0.52, width: lensR * 1.04, height: lensR * 1.04)),
                    with: .color(Color(red: 0.62, green: 0.99, blue: 0.91).opacity(0.90)),
                    lineWidth: 2.0
                )

                // Horizontal scanline
                var line = Path()
                line.move(to: CGPoint(x: cx - boxHalf - 5, y: cy))
                line.addLine(to: CGPoint(x: cx + boxHalf + 5, y: cy))
                ctx.stroke(line, with: .color(cyan.opacity(0.45)), lineWidth: 1.0)

                // 4 Crisp Neon Viewfinder Corner Brackets
                let l = cx - boxHalf, r = cx + boxHalf, t = cy - boxHalf, b = cy + boxHalf
                var br = Path()
                // TL
                br.move(to: CGPoint(x: l, y: t + arm)); br.addLine(to: CGPoint(x: l, y: t)); br.addLine(to: CGPoint(x: l + arm, y: t))
                // TR
                br.move(to: CGPoint(x: r - arm, y: t)); br.addLine(to: CGPoint(x: r, y: t)); br.addLine(to: CGPoint(x: r, y: t + arm))
                // BL
                br.move(to: CGPoint(x: l, y: b - arm)); br.addLine(to: CGPoint(x: l, y: b)); br.addLine(to: CGPoint(x: l + arm, y: b))
                // BR
                br.move(to: CGPoint(x: r - arm, y: b)); br.addLine(to: CGPoint(x: r, y: b)); br.addLine(to: CGPoint(x: r, y: b - arm))
                ctx.stroke(br, with: .color(cyan), style: StrokeStyle(lineWidth: 2.6, lineCap: .round, lineJoin: .round))
            }
            .allowsHitTesting(false)

            VStack {
                Spacer()
                Text("扫码连接 · QR Scan")
                    .font(.system(size: 11.4, weight: .bold))
                    .foregroundColor(dark ? Color(red: 0.90, green: 0.96, blue: 0.95) : Color(red: 0.06, green: 0.24, blue: 0.22))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                    .padding(.bottom, 13)
            }
        }
        .overlay(
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .strokeBorder(
                    LinearGradient(
                        colors: [cyan.opacity(0.76), NovaTheme.champagneGold.opacity(dark ? 0.42 : 0.35)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ),
                    lineWidth: 1.3
                )
        )
        .shadow(color: cyan.opacity(dark ? 0.28 : 0.14), radius: 14, x: 0, y: 4)
    }
}

// MARK: - 5. Image 4 Notched Frosted Dynamic Island Drop-Down Panel Shape

public struct NotchedFrostedPanelShape: Shape {
    public let cornerRadius: CGFloat
    public let notchHeight: CGFloat
    public let notchHalfWidth: CGFloat

    public init(cornerRadius: CGFloat = 22, notchHeight: CGFloat = 9, notchHalfWidth: CGFloat = 11) {
        self.cornerRadius = cornerRadius
        self.notchHeight = notchHeight
        self.notchHalfWidth = notchHalfWidth
    }

    public func path(in rect: CGRect) -> Path {
        let top = rect.minY + notchHeight
        let r = min(cornerRadius, (rect.height - notchHeight) * 0.4)
        let cx = rect.midX
        var p = Path()
        p.move(to: CGPoint(x: rect.minX + r, y: top))
        p.addLine(to: CGPoint(x: cx - notchHalfWidth, y: top))
        p.addLine(to: CGPoint(x: cx, y: rect.minY))
        p.addLine(to: CGPoint(x: cx + notchHalfWidth, y: top))
        p.addLine(to: CGPoint(x: rect.maxX - r, y: top))
        p.addArc(center: CGPoint(x: rect.maxX - r, y: top + r), radius: r, startAngle: .degrees(-90), endAngle: .degrees(0), clockwise: false)
        p.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY - r))
        p.addArc(center: CGPoint(x: rect.maxX - r, y: rect.maxY - r), radius: r, startAngle: .degrees(0), endAngle: .degrees(90), clockwise: false)
        p.addLine(to: CGPoint(x: rect.minX + r, y: rect.maxY))
        p.addArc(center: CGPoint(x: rect.minX + r, y: rect.maxY - r), radius: r, startAngle: .degrees(90), endAngle: .degrees(180), clockwise: false)
        p.addLine(to: CGPoint(x: rect.minX, y: top + r))
        p.addArc(center: CGPoint(x: rect.minX + r, y: top + r), radius: r, startAngle: .degrees(180), endAngle: .degrees(270), clockwise: false)
        p.closeSubpath()
        return p
    }
}
