import SwiftUI
import UIKit

/// NovaLink Obsidian Kinetic (暗曜钛金) & Porcelain Silk (凝脂暖金) Dual-Theme Design System.
/// - Dark Mode: Matte obsidian & smoked titanium surfaces with warm brushed champagne gold + iridescent cyan-emerald kinetic light.
/// - Light Mode: Warm porcelain alabaster & frosted silk surfaces with burnished bronze-gold + deep jade-emerald kinetic light.
/// - Preserves 100% API compatibility across iOS 16–26+.
public enum NovaTheme {
    // Core Obsidian Kinetic & Porcelain Silk Palette
    public static let champagneGold = Color(red: 0.910, green: 0.776, blue: 0.518)      // #E8C684
    public static let champagneGoldBright = Color(red: 0.961, green: 0.855, blue: 0.635) // #F5DAA2
    public static let bronzeGold = Color(red: 0.722, green: 0.525, blue: 0.180)         // #B8862E (high-contrast on Light)
    public static let bronzeGoldDeep = Color(red: 0.596, green: 0.420, blue: 0.125)     // #986B20
    public static let kineticCyan = Color(red: 0.247, green: 0.890, blue: 0.773)        // #3FE3C5
    public static let kineticJade = Color(red: 0.051, green: 0.580, blue: 0.533)        // #0D9488 (high-contrast on Light)

    // Semantic Tokens (compatible with all legacy callers)
    public static let accentDark = champagneGold
    public static let accentLight = bronzeGold
    public static let accent = champagneGold
    public static let cyan = kineticCyan
    public static let sky = Color(red: 0.345, green: 0.824, blue: 0.875)
    public static let emerald = Color(red: 0.204, green: 0.827, blue: 0.600)
    public static let amber = Color(red: 0.953, green: 0.714, blue: 0.318)
    public static let crimson = Color(red: 0.945, green: 0.357, blue: 0.380)
    public static let violet = Color(red: 0.647, green: 0.545, blue: 0.961)

    public static func accent(dark: Bool) -> Color {
        dark ? champagneGold : bronzeGold
    }

    public static func secondaryAccent(dark: Bool) -> Color {
        dark ? kineticCyan : kineticJade
    }

    public static func eyebrow(dark: Bool) -> Color {
        dark ? kineticCyan : kineticJade
    }

    public static func textPrimary(dark: Bool) -> Color {
        dark ? Color(red: 0.957, green: 0.961, blue: 0.973) : Color(red: 0.086, green: 0.102, blue: 0.133)
    }

    public static func textSecondary(dark: Bool) -> Color {
        dark ? Color(red: 0.584, green: 0.616, blue: 0.678) : Color(red: 0.380, green: 0.404, blue: 0.459)
    }

    public static func onAccentText(dark: Bool) -> Color {
        dark ? Color(red: 0.055, green: 0.067, blue: 0.094) : Color.white
    }

    public static func canvasColor(dark: Bool) -> Color {
        dark ? Color(red: 0.039, green: 0.047, blue: 0.067) : Color(red: 0.961, green: 0.953, blue: 0.933)
    }

    public static func surfaceColor(dark: Bool) -> Color {
        dark ? Color(red: 0.082, green: 0.094, blue: 0.129) : Color.white
    }

    public static func subSurfaceColor(dark: Bool) -> Color {
        dark ? Color(red: 0.059, green: 0.071, blue: 0.102) : Color(red: 0.937, green: 0.925, blue: 0.898)
    }

    public static func accentSoft(dark: Bool) -> Color {
        dark ? champagneGold.opacity(0.16) : bronzeGold.opacity(0.12)
    }

    public static func cyanSoft(dark: Bool) -> Color {
        dark ? kineticCyan.opacity(0.15) : kineticJade.opacity(0.11)
    }

    public static func pillBg(dark: Bool) -> Color {
        dark ? Color.white.opacity(0.08) : Color(red: 0.12, green: 0.13, blue: 0.16).opacity(0.07)
    }

    public static func inputBg(dark: Bool) -> Color {
        dark ? Color(red: 0.055, green: 0.067, blue: 0.098) : Color(red: 0.945, green: 0.937, blue: 0.914)
    }

    public static func borderColor(dark: Bool) -> Color {
        dark ? champagneGold.opacity(0.18) : bronzeGold.opacity(0.18)
    }

    public static let primaryGradient = LinearGradient(
        colors: [champagneGoldBright, Color(red: 0.831, green: 0.643, blue: 0.325)],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static let darkPrimaryGradient = LinearGradient(
        colors: [champagneGoldBright, Color(red: 0.831, green: 0.643, blue: 0.325)],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static func buttonGradient(dark: Bool) -> LinearGradient {
        LinearGradient(
            colors: dark
                ? [champagneGoldBright, Color(red: 0.824, green: 0.635, blue: 0.314)]
                : [Color(red: 0.780, green: 0.584, blue: 0.227), bronzeGoldDeep],
            startPoint: .topLeading,
            endPoint: .bottomTrailing
        )
    }

    public static func kineticAuraGradient(dark: Bool) -> LinearGradient {
        LinearGradient(
            colors: dark
                ? [champagneGold, kineticCyan]
                : [bronzeGold, kineticJade],
            startPoint: .topLeading,
            endPoint: .bottomTrailing
        )
    }

    public static let goldBadgeGradient = LinearGradient(
        colors: [champagneGold.opacity(0.24), kineticCyan.opacity(0.16)],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static func color(fromArgb argb: UInt32) -> Color {
        let a = Double((argb >> 24) & 0xFF) / 255.0
        let r = Double((argb >> 16) & 0xFF) / 255.0
        let g = Double((argb >> 8) & 0xFF) / 255.0
        let b = Double(argb & 0xFF) / 255.0
        return Color(red: r, green: g, blue: b, opacity: a)
    }

    public static var isIOS26OrLater: Bool {
        if #available(iOS 26.0, *) { return true }
        return false
    }

    /// Creates a UIKit visual effect backed by real `UIGlassEffect` on iOS 26+ or `UIBlurEffect` on iOS 16–25.
    public static func makeGlassVisualEffect(clear: Bool = false, interactive: Bool = false, dark: Bool = true, tintColor: UIColor? = nil) -> UIVisualEffect {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            let effect = UIGlassEffect(style: clear ? .clear : .regular)
            effect.isInteractive = interactive
            if let tint = tintColor {
                effect.tintColor = tint
            }
            return effect
        }
        #endif
        return UIBlurEffect(style: dark ? .systemUltraThinMaterialDark : .systemUltraThinMaterialLight)
    }

    /// Configures rounded corners using `cornerConfiguration` on iOS 26+ (preserving optical edge refraction).
    public static func applyGlassCorners(to view: UIView, radius: CGFloat, capsule: Bool = false) {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            if capsule {
                view.cornerConfiguration = .capsule()
            } else {
                view.cornerConfiguration = .uniformCorners(radius: .fixed(radius))
            }
            return
        }
        #endif
        view.layer.cornerRadius = capsule ? min(view.bounds.width, view.bounds.height) * 0.5 : radius
        view.layer.cornerCurve = .continuous
        view.clipsToBounds = true
    }
}

// MARK: - Kinetic Breathing Dual-Theme Canvas (Obsidian Dark / Porcelain Silk Light)

public struct AmbientBackground: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var drift = false

    public init() {}

    public var body: some View {
        let dark = (scheme == .dark)
        GeometryReader { geo in
            let maxSide = max(geo.size.width, geo.size.height)
            ZStack {
                NovaTheme.canvasColor(dark: dark)

                // Top-left Champagne Gold breathing ambient light
                Circle()
                    .fill(
                        RadialGradient(
                            colors: [
                                (dark ? NovaTheme.champagneGold : NovaTheme.bronzeGold).opacity(dark ? 0.14 : 0.12),
                                .clear
                            ],
                            center: .center,
                            startRadius: 10,
                            endRadius: maxSide * 0.45
                        )
                    )
                    .frame(width: maxSide * 0.85, height: maxSide * 0.85)
                    .offset(
                        x: -geo.size.width * 0.34 + (drift ? 22 : -14),
                        y: -geo.size.height * 0.32 + (drift ? 16 : -12)
                    )

                // Bottom-right Iridescent Cyan-Emerald breathing ambient light
                Circle()
                    .fill(
                        RadialGradient(
                            colors: [
                                (dark ? NovaTheme.kineticCyan : NovaTheme.kineticJade).opacity(dark ? 0.11 : 0.08),
                                .clear
                            ],
                            center: .center,
                            startRadius: 10,
                            endRadius: maxSide * 0.44
                        )
                    )
                    .frame(width: maxSide * 0.82, height: maxSide * 0.82)
                    .offset(
                        x: geo.size.width * 0.36 + (drift ? -20 : 14),
                        y: geo.size.height * 0.34 + (drift ? -18 : 12)
                    )
            }
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(.easeInOut(duration: 6.5).repeatForever(autoreverses: true)) {
                    drift = true
                }
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
    }
}

// MARK: - Kinetic Pulsing Status Dot (Radar Breathing Halo)

public struct KineticPulseDot: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let color: Color
    let size: CGFloat
    let active: Bool
    @State private var pulsing = false

    public init(color: Color, size: CGFloat = 7, active: Bool = true) {
        self.color = color
        self.size = size
        self.active = active
    }

    public var body: some View {
        ZStack {
            if active && !reduceMotion {
                Circle()
                    .fill(color.opacity(pulsing ? 0.0 : 0.48))
                    .frame(width: size, height: size)
                    .scaleEffect(pulsing ? 2.45 : 1.0)
            }
            Circle()
                .fill(color)
                .frame(width: size, height: size)
                .shadow(color: active ? color.opacity(0.65) : .clear, radius: 4, x: 0, y: 0)
        }
        .frame(width: size + 4, height: size + 4)
        .onAppear {
            guard active && !reduceMotion else { return }
            withAnimation(.easeOut(duration: 1.8).repeatForever(autoreverses: false)) {
                pulsing = true
            }
        }
    }
}

// MARK: - Glass Effect Grouping Container

public struct NovaGlassContainer<Content: View>: View {
    let spacing: CGFloat
    @ViewBuilder let content: () -> Content

    public init(spacing: CGFloat = 12, @ViewBuilder content: @escaping () -> Content) {
        self.spacing = spacing
        self.content = content
    }

    public var body: some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            GlassEffectContainer(spacing: spacing) {
                content()
            }
        } else {
            content()
        }
        #else
        content()
        #endif
    }
}

// MARK: - Obsidian Kinetic & Porcelain Silk Architectural Card Modifier

public struct LiquidGlassSurfaceModifier<S: InsettableShape>: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    let shape: S
    let isNavBar: Bool
    let isSubCard: Bool
    let interactive: Bool
    let forceDark: Bool
    let tint: Color?
    let clearStyle: Bool

    @ViewBuilder
    public func body(content: Content) -> some View {
        let dark = forceDark || (scheme == .dark)
        let (topFill, botFill): (Color, Color) = {
            if let tint = tint {
                return (
                    tint.opacity(forceDark ? 0.86 : (dark ? 0.42 : 0.24)),
                    tint.opacity(forceDark ? 0.78 : (dark ? 0.28 : 0.14))
                )
            } else if forceDark {
                return (
                    Color(red: 0.082, green: 0.098, blue: 0.133).opacity(0.88),
                    Color(red: 0.047, green: 0.059, blue: 0.086).opacity(0.84)
                )
            } else if isNavBar {
                return (
                    dark ? Color(red: 0.098, green: 0.114, blue: 0.153).opacity(0.86) : Color.white.opacity(0.88),
                    dark ? Color(red: 0.063, green: 0.075, blue: 0.106).opacity(0.90) : Color(red: 0.976, green: 0.969, blue: 0.949).opacity(0.92)
                )
            } else if isSubCard {
                return (
                    dark ? Color(red: 0.067, green: 0.078, blue: 0.110).opacity(0.92) : Color(red: 0.953, green: 0.945, blue: 0.925).opacity(0.92),
                    dark ? Color(red: 0.051, green: 0.063, blue: 0.090).opacity(0.94) : Color(red: 0.933, green: 0.922, blue: 0.898).opacity(0.94)
                )
            } else {
                return (
                    dark ? Color(red: 0.102, green: 0.118, blue: 0.157).opacity(0.86) : Color.white.opacity(0.94),
                    dark ? Color(red: 0.067, green: 0.078, blue: 0.110).opacity(0.90) : Color(red: 0.984, green: 0.976, blue: 0.961).opacity(0.92)
                )
            }
        }() else if forceDark {
            topFill = Color(red: 0.082, green: 0.098, blue: 0.133).opacity(0.88)
            botFill = Color(red: 0.047, green: 0.059, blue: 0.086).opacity(0.84)
        } else if isNavBar {
            topFill = dark
                ? Color(red: 0.098, green: 0.114, blue: 0.153).opacity(0.86)
                : Color.white.opacity(0.88)
            botFill = dark
                ? Color(red: 0.063, green: 0.075, blue: 0.106).opacity(0.90)
                : Color(red: 0.976, green: 0.969, blue: 0.949).opacity(0.92)
        } else if isSubCard {
            topFill = dark
                ? Color(red: 0.067, green: 0.078, blue: 0.110).opacity(0.92)
                : Color(red: 0.953, green: 0.945, blue: 0.925).opacity(0.92)
            botFill = dark
                ? Color(red: 0.051, green: 0.063, blue: 0.090).opacity(0.94)
                : Color(red: 0.933, green: 0.922, blue: 0.898).opacity(0.94)
        } else {
            topFill = dark
                ? Color(red: 0.102, green: 0.118, blue: 0.157).opacity(0.86)
                : Color.white.opacity(0.94)
            botFill = dark
                ? Color(red: 0.067, green: 0.078, blue: 0.110).opacity(0.90)
                : Color(red: 0.984, green: 0.976, blue: 0.961).opacity(0.92)
        }

        let rimColors: [Color] = dark
            ? [
                NovaTheme.champagneGold.opacity(isNavBar ? 0.36 : 0.24),
                Color.white.opacity(0.08),
                NovaTheme.kineticCyan.opacity(isNavBar ? 0.28 : 0.18)
            ]
            : [
                NovaTheme.bronzeGold.opacity(isNavBar ? 0.30 : 0.20),
                Color.white.opacity(0.90),
                NovaTheme.kineticJade.opacity(isNavBar ? 0.20 : 0.14)
            ]

        content
            .background(
                ZStack {
                    if isNavBar || forceDark || clearStyle {
                        shape.fill(dark ? Material.ultraThinMaterial : Material.regularMaterial)
                    }
                    shape.fill(LinearGradient(colors: [topFill, botFill], startPoint: .topLeading, endPoint: .bottomTrailing))

                    // Delicate upper architectural specular glaze
                    LinearGradient(
                        colors: [
                            (dark ? NovaTheme.champagneGold : Color.white).opacity(dark ? 0.08 : 0.65),
                            .clear
                        ],
                        startPoint: .top,
                        endPoint: .center
                    )
                    .clipShape(shape)

                    // Signature Champagne-Gold -> Cyan-Emerald hairline rim
                    shape.strokeBorder(
                        LinearGradient(colors: rimColors, startPoint: .topLeading, endPoint: .bottomTrailing),
                        lineWidth: isNavBar ? 1.0 : 0.85
                    )
                }
                .allowsHitTesting(false)
            )
            .clipShape(shape)
            .shadow(
                color: dark
                    ? Color.black.opacity(isNavBar ? 0.50 : 0.28)
                    : Color(red: 0.24, green: 0.20, blue: 0.14).opacity(isNavBar ? 0.12 : 0.06),
                radius: isNavBar ? 18 : 10,
                x: 0,
                y: isNavBar ? 8 : 4
            )
            .contentShape(shape)
    }
}

public extension View {
    func liquidGlassCard(
        cornerRadius: CGFloat = 20,
        isNavBar: Bool = false,
        isSubCard: Bool = false,
        interactive: Bool = false,
        forceDark: Bool = false,
        tint: Color? = nil,
        clearStyle: Bool = false
    ) -> some View {
        modifier(LiquidGlassSurfaceModifier(
            shape: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous),
            isNavBar: isNavBar,
            isSubCard: isSubCard,
            interactive: interactive,
            forceDark: forceDark,
            tint: tint,
            clearStyle: clearStyle
        ))
    }

    func liquidGlassCapsule(
        interactive: Bool = false,
        forceDark: Bool = false,
        tint: Color? = nil,
        clearStyle: Bool = false
    ) -> some View {
        modifier(LiquidGlassSurfaceModifier(
            shape: Capsule(),
            isNavBar: false,
            isSubCard: false,
            interactive: interactive,
            forceDark: forceDark,
            tint: tint,
            clearStyle: clearStyle
        ))
    }

    func liquidGlassCircle(
        interactive: Bool = false,
        forceDark: Bool = false,
        tint: Color? = nil,
        clearStyle: Bool = false
    ) -> some View {
        modifier(LiquidGlassSurfaceModifier(
            shape: Circle(),
            isNavBar: false,
            isSubCard: false,
            interactive: interactive,
            forceDark: forceDark,
            tint: tint,
            clearStyle: clearStyle
        ))
    }

    @ViewBuilder
    func novaSoftScrollEdges(_ edges: Edge.Set = .all) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            self.scrollEdgeEffectStyle(.soft, for: edges)
        } else {
            self
        }
        #else
        self
        #endif
    }

    @ViewBuilder
    func novaTabScrollBottomPadding() -> some View {
        self.padding(.bottom, 26)
    }
}

// MARK: - Procedural Obsidian-Gold-Cyan Kinetic Hero Wallpaper Fallback

public struct Win11WallpaperView: View {
    let muted: Bool

    public init(muted: Bool = false) {
        self.muted = muted
    }

    public var body: some View {
        GeometryReader { geo in
            let maxSide = max(geo.size.width, geo.size.height)
            ZStack {
                LinearGradient(
                    colors: muted
                        ? [Color(red: 0.08, green: 0.09, blue: 0.12), Color(red: 0.12, green: 0.14, blue: 0.18)]
                        : [Color(red: 0.045, green: 0.055, blue: 0.082), Color(red: 0.078, green: 0.098, blue: 0.142), Color(red: 0.055, green: 0.078, blue: 0.110)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                RadialGradient(
                    colors: [NovaTheme.champagneGold.opacity(muted ? 0.18 : 0.42), .clear],
                    center: UnitPoint(x: 0.24, y: 0.72),
                    startRadius: 0,
                    endRadius: maxSide * 0.58
                )
                RadialGradient(
                    colors: [NovaTheme.kineticCyan.opacity(muted ? 0.15 : 0.38), .clear],
                    center: UnitPoint(x: 0.78, y: 0.24),
                    startRadius: 0,
                    endRadius: maxSide * 0.55
                )
            }
        }
        .allowsHitTesting(false)
    }
}

// MARK: - Kinetic Fluid Toggle Switch (Champagne Gold / Cyan Glow)

public struct TogglePillSwitch: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Binding var isOn: Bool

    public init(isOn: Binding<Bool>) {
        self._isOn = isOn
    }

    public var body: some View {
        let dark = (scheme == .dark)
        Button {
            if reduceMotion {
                isOn.toggle()
            } else {
                withAnimation(.spring(response: 0.28, dampingFraction: 0.72)) {
                    isOn.toggle()
                }
            }
        } label: {
            ZStack(alignment: isOn ? .trailing : .leading) {
                Capsule()
                    .fill(
                        isOn
                        ? AnyShapeStyle(LinearGradient(
                            colors: dark
                                ? [NovaTheme.champagneGold, NovaTheme.kineticCyan]
                                : [NovaTheme.bronzeGold, NovaTheme.kineticJade],
                            startPoint: .leading,
                            endPoint: .trailing
                        ))
                        : AnyShapeStyle(dark ? Color.white.opacity(0.12) : Color.black.opacity(0.10))
                    )
                    .overlay(
                        Capsule().strokeBorder(
                            isOn
                            ? Color.white.opacity(dark ? 0.35 : 0.25)
                            : NovaTheme.borderColor(dark: dark),
                            lineWidth: 0.8
                        )
                    )
                    .frame(width: 52, height: 30)
                    .shadow(
                        color: isOn ? (dark ? NovaTheme.kineticCyan.opacity(0.32) : NovaTheme.kineticJade.opacity(0.22)) : .clear,
                        radius: 6, x: 0, y: 2
                    )

                Circle()
                    .fill(Color.white)
                    .frame(width: 24, height: 24)
                    .shadow(color: Color.black.opacity(0.22), radius: 2.5, x: 0, y: 1)
                    .padding(3)
            }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? [.isButton, .isSelected] : [.isButton])
        .accessibilityValue(isOn ? "开" : "关")
    }
}

// MARK: - Elastic Spring Press Button Style

public struct NovaSpringButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var scale: CGFloat = 0.96
    public init(scale: CGFloat = 0.96) { self.scale = scale }
    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect((configuration.isPressed && !reduceMotion) ? scale : 1.0)
            .opacity(configuration.isPressed ? 0.92 : 1.0)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.72), value: configuration.isPressed)
    }
}

// MARK: - Architectural Kinetic Title Header

public struct EditorialHeaderView: View {
    @Environment(\.colorScheme) private var scheme
    let eyebrow: String
    let title: String

    public init(eyebrow: String = "", title: String) {
        self.eyebrow = eyebrow
        self.title = title
    }

    public var body: some View {
        let dark = (scheme == .dark)
        VStack(alignment: .leading, spacing: 2) {
            if !eyebrow.isEmpty {
                Text(eyebrow.uppercased())
                    .font(.system(size: 10.5, weight: .bold, design: .monospaced))
                    .tracking(1.6)
                    .foregroundColor(NovaTheme.accent(dark: dark))
            }
            Text(title)
                .font(.system(size: 30, weight: .bold, design: .rounded))
                .tracking(-0.4)
                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                .lineLimit(1)
                .minimumScaleFactor(0.78)
                .accessibilityAddTraits(.isHeader)
        }
    }
}
