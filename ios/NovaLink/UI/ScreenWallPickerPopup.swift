import SwiftUI
import UIKit

/// Native iOS 26 Liquid Glass popover presentation helper.
/// - iOS 26+: Uses system `.popover` with `.presentationCompactAdaptation(.popover)` and leaves
///   `.presentationBackground` untouched so Apple's authentic Liquid Glass refraction, lensing,
///   and morph-from-anchor transition render natively without glass-on-glass artifacts.
/// - iOS 16.4–25: Uses compact `.popover` backed by `.ultraThinMaterial`.
/// - iOS 16.0–16.3: Compiles cleanly with native sheet fallback.
extension View {
    @ViewBuilder
    func novaLiquidGlassPopoverPresentation() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            self
                .presentationCompactAdaptation(.popover)
        } else if #available(iOS 16.4, *) {
            self
                .presentationCompactAdaptation(.popover)
                .presentationBackground(.ultraThinMaterial)
        } else {
            self
        }
        #else
        if #available(iOS 16.4, *) {
            self
                .presentationCompactAdaptation(.popover)
                .presentationBackground(.ultraThinMaterial)
        } else {
            self
        }
        #endif
    }
}

/// Anchored Liquid Glass popover for selecting Screen Wall preview resolution / quality.
struct ScreenWallQualityPopover: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.colorScheme) private var scheme
    @Binding var isPresented: Bool

    var body: some View {
        let accent = NovaTheme.accentDark
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Image(systemName: "sparkles.tv")
                    .font(.system(size: 13.5, weight: .semibold))
                    .foregroundColor(accent)
                Text("屏幕墙画质")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundColor(Color(uiColor: .label))
                Spacer(minLength: 6)
                Text(store.wallQuality.resTag)
                    .font(.system(size: 11.5, weight: .semibold).monospacedDigit())
                    .foregroundColor(accent)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(Capsule().fill(accent.opacity(scheme == .dark ? 0.20 : 0.12)))
            }
            .padding(.horizontal, 14)
            .padding(.top, 13)
            .padding(.bottom, 10)

            Divider()
                .opacity(0.45)
                .padding(.horizontal, 12)

            VStack(spacing: 3) {
                ForEach(WallQualityMode.allCases) { q in
                    ScreenWallPopoverOptionRow(
                        title: q.shortTitle,
                        subtitle: qualitySubtitle(q),
                        tag: q.resTag,
                        accent: accent,
                        selected: store.wallQuality == q
                    ) {
                        if store.hapticEnabled {
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        }
                        store.wallQuality = q
                        isPresented = false
                    }
                }
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 8)
        }
        .frame(width: 284)
        .fixedSize(horizontal: false, vertical: true)
    }

    private func qualitySubtitle(_ q: WallQualityMode) -> String {
        switch q {
        case .low: return "低带宽消耗 · 弱网与多屏优先"
        case .standard: return "均衡清晰度 · 推荐日常多屏预览"
        case .high: return "高清锐利 · 细节与流畅兼顾"
        case .ultra: return "原画级预览 · 局域网高速推荐"
        }
    }
}

/// Anchored Liquid Glass popover for selecting Screen Wall live refresh rate (FPS).
struct ScreenWallFpsPopover: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.colorScheme) private var scheme
    @Binding var isPresented: Bool

    private let fpsOptions: [(value: Int, label: String, subtitle: String, tag: String?)] = [
        (5, "5 FPS", "极省流量与电量 · 静态状态监控", nil),
        (15, "15 FPS", "低负载预览 · 多台电脑同时在线", nil),
        (30, "30 FPS", "流畅实时预览 · 兼顾画质与功耗", nil),
        (60, "60 FPS", "满帧 60Hz 丝滑 · 硬件加速直出", "推荐")
    ]

    var body: some View {
        let accent = NovaTheme.cyan
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Image(systemName: "speedometer")
                    .font(.system(size: 13.5, weight: .semibold))
                    .foregroundColor(accent)
                Text("屏幕墙帧率")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundColor(Color(uiColor: .label))
                Spacer(minLength: 6)
                Text("\(store.wallFps) FPS")
                    .font(.system(size: 11.5, weight: .semibold).monospacedDigit())
                    .foregroundColor(accent)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(Capsule().fill(accent.opacity(scheme == .dark ? 0.20 : 0.12)))
            }
            .padding(.horizontal, 14)
            .padding(.top, 13)
            .padding(.bottom, 10)

            Divider()
                .opacity(0.45)
                .padding(.horizontal, 12)

            VStack(spacing: 3) {
                ForEach(fpsOptions, id: \.value) { opt in
                    ScreenWallPopoverOptionRow(
                        title: opt.label,
                        subtitle: opt.subtitle,
                        tag: opt.tag,
                        accent: accent,
                        selected: store.wallFps == opt.value
                    ) {
                        if store.hapticEnabled {
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        }
                        store.wallFps = opt.value
                        isPresented = false
                    }
                }
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 8)
        }
        .frame(width: 284)
        .fixedSize(horizontal: false, vertical: true)
    }
}

/// Clean transparent-resting option row designed to sit inside native iOS 26 Liquid Glass popovers
/// without opaque backing layers or glass-on-glass stacking.
private struct ScreenWallPopoverOptionRow: View {
    @Environment(\.colorScheme) private var scheme
    let title: String
    let subtitle: String
    let tag: String?
    let accent: Color
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 15, weight: selected ? .semibold : .medium).monospacedDigit())
                        .foregroundColor(selected ? accent : Color(uiColor: .label))
                    Text(subtitle)
                        .font(.system(size: 11.5))
                        .foregroundColor(Color(uiColor: .secondaryLabel))
                        .lineLimit(1)
                }

                Spacer(minLength: 4)

                if let tag = tag {
                    Text(tag)
                        .font(.system(size: 10.8, weight: .semibold).monospacedDigit())
                        .foregroundColor(selected ? accent : Color(uiColor: .secondaryLabel))
                        .padding(.horizontal, 7)
                        .padding(.vertical, 3)
                        .background(
                            Capsule().fill(
                                selected
                                    ? accent.opacity(scheme == .dark ? 0.22 : 0.14)
                                    : Color(uiColor: .label).opacity(scheme == .dark ? 0.10 : 0.06)
                            )
                        )
                }

                Image(systemName: "checkmark")
                    .font(.system(size: 13.5, weight: .bold))
                    .foregroundColor(accent)
                    .opacity(selected ? 1 : 0)
                    .frame(width: 18)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 9)
            .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(selected ? accent.opacity(scheme == .dark ? 0.22 : 0.13) : Color.clear)
            )
            .contentShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .buttonStyle(ScreenWallPopoverRowButtonStyle(dark: scheme == .dark))
    }
}

private struct ScreenWallPopoverRowButtonStyle: ButtonStyle {
    let dark: Bool

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(configuration.isPressed ? Color(uiColor: .label).opacity(dark ? 0.12 : 0.08) : Color.clear)
            )
            .scaleEffect(configuration.isPressed ? 0.985 : 1.0)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}
