import SwiftUI
import UIKit

/// Apple HIG Dual-Tier Design System for iOS:
/// - Navigation & Floating Controls (Tab Bar, Circular Toolbar Orbs, HUD Capsules, Pickers):
///   Authentic Apple Liquid Glass (`glassEffect` on iOS 26+ / `.ultraThinMaterial` on iOS 16–25).
/// - Content Layer (Grouped Cards, Lists, Forms):
///   Native Apple System Grouped surfaces (`systemGroupedBackground` / `secondarySystemGroupedBackground`)
///   per Apple HIG §6.1 ("Do not use Liquid Glass in the content layer").
public enum NovaTheme {
    // Authentic Apple System Semantic Colors (auto-adapt across Light, Dark & Increase Contrast)
    public static let accentDark = Color(uiColor: .systemBlue)
    public static let accentLight = Color(uiColor: .systemBlue)
    public static let accent = Color(uiColor: .systemBlue)
    public static let cyan = Color(uiColor: .systemTeal)
    public static let sky = Color(uiColor: .systemBlue)
    public static let emerald = Color(uiColor: .systemGreen)
    public static let amber = Color(uiColor: .systemOrange)
    public static let crimson = Color(uiColor: .systemRed)
    public static let violet = Color(uiColor: .systemIndigo)

    public static func accent(dark: Bool) -> Color { Color(uiColor: .systemBlue) }
    public static func eyebrow(dark: Bool) -> Color { Color(uiColor: .systemBlue) }
    public static func textPrimary(dark: Bool) -> Color { Color(uiColor: .label) }
    public static func textSecondary(dark: Bool) -> Color { Color(uiColor: .secondaryLabel) }
    public static func accentSoft(dark: Bool) -> Color { Color(uiColor: .systemBlue).opacity(dark ? 0.22 : 0.12) }
    public static func pillBg(dark: Bool) -> Color { Color(uiColor: .tertiarySystemFill) }
    public static func inputBg(dark: Bool) -> Color { Color(uiColor: .tertiarySystemFill) }
    public static func borderColor(dark: Bool) -> Color { Color(uiColor: .separator) }

    public static let primaryGradient = LinearGradient(
        colors: [Color(uiColor: .systemBlue), Color(uiColor: .systemBlue)],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static let darkPrimaryGradient = LinearGradient(
        colors: [Color(uiColor: .systemBlue), Color(uiColor: .systemBlue)],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static let goldBadgeGradient = LinearGradient(
        colors: [Color(uiColor: .systemBlue).opacity(0.16), Color(uiColor: .systemBlue).opacity(0.16)],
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

// MARK: - Native Apple Grouped Canvas (HIG §6.1: clean neutral background behind content)

public struct AmbientBackground: View {
    public init() {}

    public var body: some View {
        Color(uiColor: .systemGroupedBackground)
            .ignoresSafeArea()
            .allowsHitTesting(false)
    }
}

// MARK: - Glass Effect Grouping Container (Morphs & shares lighting on iOS 26+)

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

// MARK: - Optical Liquid Glass Card & Shape Modifiers

public struct LiquidGlassSurfaceModifier<S: InsettableShape>: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    let shape: S
    let isNavBar: Bool
    let isSubCard: Bool
    let interactive: Bool
    let forceDark: Bool
    let tint: Color?
    let clearStyle: Bool

    private func resolvedGlassTint(dark: Bool) -> Color? {
        if let tint = tint { return tint }
        if forceDark {
            return Color(red: 0.07, green: 0.08, blue: 0.11).opacity(0.78)
        }
        if isNavBar {
            return dark ? Color(red: 0.10, green: 0.11, blue: 0.14).opacity(0.60) : Color.white.opacity(0.32)
        }
        return nil
    }

    @ViewBuilder
    public func body(content: Content) -> some View {
        let dark = forceDark || (scheme == .dark)
        // Apple HIG §6.1: Reserve Liquid Glass for floating navigation/control layers (NavBar, Orbs, Capsules, HUDs).
        // Standard content cards use clean native Apple Grouped surfaces for optimal hierarchy & readability.
        let useGlassLayer = isNavBar || forceDark || clearStyle || tint != nil || (S.self == Circle.self) || (S.self == Capsule.self)

        if !useGlassLayer {
            let fillCol = isSubCard
                ? Color(uiColor: .tertiarySystemGroupedBackground)
                : Color(uiColor: .secondarySystemGroupedBackground)
            content
                .background(
                    shape
                        .fill(fillCol)
                        .overlay(
                            shape.strokeBorder(Color(uiColor: .separator).opacity(dark ? 0.36 : 0.28), lineWidth: 0.5)
                        )
                        .allowsHitTesting(false)
                )
                .clipShape(shape)
                .contentShape(shape)
        } else {
            #if compiler(>=6.2)
            if #available(iOS 26.0, *) {
                let baseGlass: Glass = clearStyle ? .clear : .regular
                let tintedGlass: Glass = resolvedGlassTint(dark: dark).map { baseGlass.tint($0) } ?? baseGlass
                let finalGlass: Glass = interactive ? tintedGlass.interactive() : tintedGlass

                if forceDark {
                    content
                        .environment(\.colorScheme, .dark)
                        .glassEffect(finalGlass, in: shape)
                        .contentShape(shape)
                } else {
                    content
                        .glassEffect(finalGlass, in: shape)
                        .contentShape(shape)
                }
            } else {
                fallbackMaterialBody(content: content, dark: dark)
            }
            #else
            fallbackMaterialBody(content: content, dark: dark)
            #endif
        }
    }

    private func fallbackMaterialBody(content: Content, dark: Bool) -> some View {
        let topFill: Color
        let botFill: Color
        if let tint = tint {
            topFill = tint.opacity(forceDark ? 0.84 : (dark ? 0.56 : 0.42))
            botFill = tint.opacity(forceDark ? 0.78 : (dark ? 0.42 : 0.30))
        } else if forceDark {
            topFill = Color(red: 0.08, green: 0.09, blue: 0.12).opacity(0.84)
            botFill = Color(red: 0.05, green: 0.06, blue: 0.09).opacity(0.80)
        } else if isNavBar {
            topFill = dark ? Color(red: 0.067, green: 0.106, blue: 0.196).opacity(0.62) : Color.white.opacity(0.62)
            botFill = dark ? Color(red: 0.043, green: 0.075, blue: 0.145).opacity(0.56) : Color(red: 0.94, green: 0.96, blue: 1.0).opacity(0.54)
        } else if isSubCard {
            topFill = dark ? Color(red: 0.106, green: 0.165, blue: 0.290).opacity(0.44) : Color.white.opacity(0.52)
            botFill = dark ? Color(red: 0.075, green: 0.122, blue: 0.227).opacity(0.36) : Color(red: 0.93, green: 0.96, blue: 1.0).opacity(0.44)
        } else {
            topFill = dark ? Color(red: 0.090, green: 0.145, blue: 0.267).opacity(0.52) : Color.white.opacity(0.62)
            botFill = dark ? Color(red: 0.055, green: 0.098, blue: 0.188).opacity(0.44) : Color(red: 0.95, green: 0.97, blue: 1.0).opacity(0.52)
        }

        return content
            .background(
                ZStack {
                    shape.fill(isNavBar ? .thinMaterial : .ultraThinMaterial)
                    shape.fill(LinearGradient(colors: [topFill, botFill], startPoint: .top, endPoint: .bottom))
                    // Upper Specular Sheen Glaze
                    LinearGradient(
                        colors: [Color.white.opacity(dark ? 0.16 : 0.48), Color.white.opacity(dark ? 0.03 : 0.08), .clear],
                        startPoint: .top,
                        endPoint: .center
                    )
                    .clipShape(shape)
                    // Caustic Rim Border
                    shape.strokeBorder(
                        LinearGradient(
                            colors: dark
                                ? [Color.white.opacity(0.36), Color.white.opacity(0.11), NovaTheme.sky.opacity(0.26)]
                                : [Color.white.opacity(0.95), Color(red: 0.76, green: 0.82, blue: 0.90).opacity(0.55), Color(red: 0.54, green: 0.74, blue: 0.98).opacity(0.65)],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        ),
                        lineWidth: 0.9
                    )
                }
                .allowsHitTesting(false)
            )
            .clipShape(shape)
            .contentShape(shape)
    }
}

public extension View {
    func liquidGlassCard(
        cornerRadius: CGFloat = 18,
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

    /// Applies soft optical scroll-edge fade under Liquid Glass toolbars on iOS 26+.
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

    /// Bottom breathing room so scrollable content always clears the tab bar cleanly.
    @ViewBuilder
    func novaTabScrollBottomPadding() -> some View {
        if #available(iOS 26.0, *) {
            self.padding(.bottom, 28)
        } else {
            self.padding(.bottom, 20)
        }
    }
}

// MARK: - Procedural Win11 Wavy Hero Fallback Wallpaper

public struct Win11WallpaperView: View {
    let muted: Bool

    public init(muted: Bool = false) {
        self.muted = muted
    }

    public var body: some View {
        GeometryReader { geo in
            ZStack {
                LinearGradient(
                    colors: muted
                        ? [Color(red: 0.118, green: 0.161, blue: 0.231), Color(red: 0.200, green: 0.255, blue: 0.333), Color(red: 0.278, green: 0.333, blue: 0.412)]
                        : [Color(red: 0.051, green: 0.094, blue: 0.212), Color(red: 0.086, green: 0.200, blue: 0.424), Color(red: 0.145, green: 0.388, blue: 0.922), Color(red: 0.220, green: 0.741, blue: 0.973)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                RadialGradient(
                    colors: [Color(red: 0.388, green: 0.400, blue: 0.945).opacity(muted ? 0.40 : 0.67), .clear],
                    center: UnitPoint(x: 0.28, y: 0.78),
                    startRadius: 0,
                    endRadius: max(geo.size.width, geo.size.height) * 0.60
                )
                RadialGradient(
                    colors: [Color(red: 0.220, green: 0.741, blue: 0.973).opacity(muted ? 0.33 : 0.73), .clear],
                    center: UnitPoint(x: 0.78, y: 0.22),
                    startRadius: 0,
                    endRadius: max(geo.size.width, geo.size.height) * 0.50
                )
            }
        }
        .allowsHitTesting(false)
    }
}

// MARK: - Accessible Liquid Glass Toggle Switch (Full-capsule Button hit area)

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
                withAnimation(.spring(response: 0.24, dampingFraction: 0.82)) {
                    isOn.toggle()
                }
            }
        } label: {
            ZStack(alignment: isOn ? .trailing : .leading) {
                Capsule()
                    .fill(isOn
                          ? Color(uiColor: .systemGreen)
                          : (dark ? Color(uiColor: .systemFill) : Color(red: 0.85, green: 0.85, blue: 0.88)))
                    .frame(width: 51, height: 31)

                Circle()
                    .fill(Color.white)
                    .frame(width: 27, height: 27)
                    .shadow(color: Color.black.opacity(0.16), radius: 2, x: 0, y: 1)
                    .padding(2)
            }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? [.isButton, .isSelected] : [.isButton])
        .accessibilityValue(isOn ? "开" : "关")
    }
}

// MARK: - Spring Press Button Style

public struct NovaSpringButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var scale: CGFloat = 0.96
    public init(scale: CGFloat = 0.96) { self.scale = scale }
    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect((configuration.isPressed && !reduceMotion) ? scale : 1.0)
            .opacity(configuration.isPressed ? 0.90 : 1.0)
            .animation(reduceMotion ? nil : .spring(response: 0.22, dampingFraction: 0.80), value: configuration.isPressed)
    }
}

// MARK: - Apple HIG Large Title Header Helper

public struct EditorialHeaderView: View {
    let eyebrow: String
    let title: String

    public init(eyebrow: String = "", title: String) {
        self.eyebrow = eyebrow
        self.title = title
    }

    public var body: some View {
        Text(title)
            .font(.system(size: 32, weight: .bold))
            .tracking(-0.4)
            .foregroundColor(Color(uiColor: .label))
            .lineLimit(1)
            .minimumScaleFactor(0.78)
            .accessibilityAddTraits(.isHeader)
    }
}
