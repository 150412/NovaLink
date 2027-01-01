import SwiftUI
import UIKit

/// Redesigned Studio Preferences & Appearance Center (Obsidian Kinetic Dark / Porcelain Silk Light):
/// - Dedicated dual-theme visual card (`暗曜钛金` Dark / `凝脂暖金` Light) with live mini previews & spring morph
/// - 2x2 Bento quick selectors + Language pill + grouped streaming/interaction/peripheral studio cards
public struct SettingsTabView: View {
    @EnvironmentObject private var store: AppStore
    @ObservedObject private var peripherals = PeripheralInputManager.shared
    @Environment(\.colorScheme) private var scheme

    @State private var showQualityDialog = false
    @State private var showStreamFpsDialog = false
    @State private var showTouchDialog = false
    @State private var showScaleDialog = false
    @State private var showLangDialog = false
    @State private var showWallQualityDialog = false
    @State private var showWallFpsDialog = false

    public init() {}

    private var languageLabel: String {
        switch store.appLanguage {
        case "zh-CN": return "简体中文"
        case "en": return "English"
        case "zh-TW": return "繁體中文"
        case "ja": return "日本語"
        default: return "跟随系统 (Auto)"
        }
    }

    public var body: some View {
        let dark = (scheme == .dark)
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 0) {
                EditorialHeaderView(eyebrow: "Studio Preferences", title: "设置")
                    .padding(.top, 4)
                    .padding(.bottom, 14)

                // Luxury Brand Identity Card
                HStack(spacing: 14) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 15, style: .continuous)
                            .fill(NovaTheme.buttonGradient(dark: dark))
                            .frame(width: 48, height: 48)
                            .shadow(color: NovaTheme.accent(dark: dark).opacity(0.35), radius: 8, x: 0, y: 3)
                        Image(systemName: "bolt.horizontal.fill")
                            .font(.system(size: 19, weight: .bold))
                            .foregroundColor(NovaTheme.onAccentText(dark: dark))
                    }

                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 8) {
                            Text("NovaLink")
                                .font(.system(size: 18, weight: .bold, design: .rounded))
                                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                            Text("v\(AppConstants.appVersion)")
                                .font(.system(size: 11, weight: .bold, design: .monospaced))
                                .foregroundColor(NovaTheme.accent(dark: dark))
                                .padding(.horizontal, 8).padding(.vertical, 2.5)
                                .background(Capsule().fill(NovaTheme.accentSoft(dark: dark)))
                        }
                        let k4 = AppConstants.computeAspectMatchedResolution(aspect: store.phoneAspect, maxW: 3840, maxH: 2160)
                        Text("UltraLink v8 · 等比 4K \(k4.width)×\(k4.height) · 120Hz")
                            .font(.system(size: 11.5, design: .monospaced))
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                    }
                    Spacer()
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 22)

                // Dual-Theme Showcase Card (暗曜钛金 Dark vs 凝脂暖金 Light)
                sectionLabel("外观主题 · APPEARANCE")
                HStack(spacing: 10) {
                    themePreviewTile(
                        title: "暗曜钛金",
                        subtitle: "Obsidian Dark",
                        isDarkPreview: true,
                        selected: store.darkTheme
                    ) {
                        if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                        withAnimation(.spring(response: 0.34, dampingFraction: 0.80)) {
                            store.darkTheme = true
                        }
                    }

                    themePreviewTile(
                        title: "凝脂暖金",
                        subtitle: "Porcelain Light",
                        isDarkPreview: false,
                        selected: !store.darkTheme
                    ) {
                        if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                        withAnimation(.spring(response: 0.34, dampingFraction: 0.80)) {
                            store.darkTheme = false
                        }
                    }
                }

                // 2x2 Visual Bento Selector Grid
                LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
                    settingsBento(icon: "sparkles.tv", color: NovaTheme.accent(dark: dark), label: "默认画质", value: store.activePreset.shortTitle) {
                        showQualityDialog = true
                    }
                    settingsBento(icon: "gauge.with.dots.needle.67percent", color: NovaTheme.secondaryAccent(dark: dark), label: "默认帧率", value: "\(store.streamFps) Hz") {
                        showStreamFpsDialog = true
                    }
                    settingsBento(icon: "hand.point.up.left.fill", color: NovaTheme.sky, label: "默认触控", value: store.inputMode.shortTitle) {
                        showTouchDialog = true
                    }
                    settingsBento(icon: "ruler.fill", color: NovaTheme.violet, label: "界面缩放", value: "\(Int(round(store.uiScaleFactor * 100)))%") {
                        showScaleDialog = true
                    }
                }
                .padding(.top, 12)

                // Prominent Language Selector Card
                Button { showLangDialog = true } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "globe")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundColor(NovaTheme.secondaryAccent(dark: dark))
                            .frame(width: 34, height: 34)
                            .background(RoundedRectangle(cornerRadius: 10).fill(NovaTheme.cyanSoft(dark: dark)))
                        Text("界面语言")
                            .font(.system(size: 14.5, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                        Spacer()
                        Text("\(languageLabel)  ›")
                            .font(.system(size: 12.6, weight: .bold))
                            .foregroundColor(NovaTheme.accent(dark: dark))
                    }
                    .padding(.leading, 16).padding(.trailing, 14).padding(.vertical, 14)
                    .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .liquidGlassCard(cornerRadius: 18, interactive: true)
                }
                .buttonStyle(NovaSpringButtonStyle())
                .padding(.top, 10)

                // Group 1: 串流与网络
                sectionLabel("串流与网络 · STREAMING")
                VStack(spacing: 0) {
                    switchRow(icon: "square.grid.2x2", title: "首页屏幕墙", isOn: $store.screenWallEnabled)
                    rowDivider
                    pickerRow(icon: "sparkles.tv", title: "屏幕墙画质", value: store.wallQuality.shortTitle) { showWallQualityDialog = true }
                    rowDivider
                    pickerRow(icon: "speedometer", title: "屏幕墙帧率", value: "\(store.wallFps) FPS") { showWallFpsDialog = true }
                    rowDivider
                    switchRow(icon: "display", title: "HEVC 硬解优先", isOn: $store.preferHevc)
                    rowDivider
                    switchRow(icon: "bolt.fill", title: "弱网低延迟保护", isOn: $store.p2pSmartOpt)
                    rowDivider
                    switchRow(icon: "shield.fill", title: "断线自动重连", isOn: $store.autoReconnect)
                }
                .padding(.leading, 16).padding(.trailing, 14).padding(.vertical, 4)
                .liquidGlassCard(cornerRadius: 22)

                // Group 2: 交互与影音体验
                sectionLabel("交互与影音 · EXPERIENCE")
                VStack(spacing: 0) {
                    switchRow(icon: "speaker.wave.2.fill", title: "远程音频", isOn: $store.enableAudio)
                    rowDivider
                    switchRow(icon: "waveform.path.ecg", title: "性能状态浮窗", isOn: $store.showHud)
                    rowDivider
                    switchRow(icon: "gamecontroller.fill", title: "触觉反馈", isOn: $store.hapticEnabled)
                }
                .padding(.leading, 16).padding(.trailing, 14).padding(.vertical, 4)
                .liquidGlassCard(cornerRadius: 22)

                // Group 3: 外接外设
                sectionLabel("外接外设 · PERIPHERALS")
                VStack(alignment: .leading, spacing: 10) {
                    if peripherals.devices.isEmpty {
                        HStack(spacing: 10) {
                            Image(systemName: "keyboard.badge.ellipsis")
                                .font(.system(size: 16.5, weight: .semibold))
                                .foregroundColor(NovaTheme.accent(dark: dark))
                            Text("未检测到外接设备")
                                .font(.system(size: 13.5, weight: .semibold))
                                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                        }
                    } else {
                        ForEach(peripherals.devices) { d in
                            HStack(spacing: 10) {
                                Image(systemName: d.sfSymbol)
                                    .font(.system(size: 16, weight: .semibold))
                                    .foregroundColor(NovaTheme.accent(dark: dark))
                                    .frame(width: 28, height: 28)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(d.name)
                                        .font(.system(size: 13.5, weight: .semibold))
                                        .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                    Text(d.detail)
                                        .font(.system(size: 11.2))
                                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                }
                                Spacer()
                                Text(d.badge)
                                    .font(.system(size: 10.5, weight: .bold))
                                    .foregroundColor(NovaTheme.secondaryAccent(dark: dark))
                                    .padding(.horizontal, 8).padding(.vertical, 3)
                                    .background(Capsule().fill(NovaTheme.cyanSoft(dark: dark)))
                            }
                        }
                    }
                    rowDivider
                    HStack(spacing: 8) {
                        Image(systemName: "lock.shield.fill")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundColor(NovaTheme.secondaryAccent(dark: dark))
                        Text("局域网防扫描保护 · AES-256-GCM 强制加密")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                    }
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 22)

                // About Footer
                Text("NovaLink v\(AppConstants.appVersion) · Obsidian Kinetic UI")
                    .font(.system(size: 10.8, design: .monospaced))
                    .foregroundColor(NovaTheme.textSecondary(dark: dark))
                    .frame(maxWidth: .infinity)
                    .padding(.top, 18)
                    .padding(.bottom, 6)
            }
            .padding(.horizontal, 18)
            .padding(.top, 10)
            .novaTabScrollBottomPadding()
        }
        .novaSoftScrollEdges()
        .confirmationDialog("默认画质", isPresented: $showQualityDialog) {
            ForEach(store.qualityPresets) { p in
                Button(p.shortTitle) { store.qualityLevel = p.id }
            }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog("默认帧率", isPresented: $showStreamFpsDialog) {
            Button("30 Hz") { store.streamFps = 30 }
            Button("60 Hz") { store.streamFps = 60 }
            Button("90 Hz") { store.streamFps = 90 }
            Button("120 Hz") { store.streamFps = 120 }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog("默认触控", isPresented: $showTouchDialog) {
            ForEach(TouchControlMode.allCases) { m in
                Button(m.shortTitle) { store.inputMode = m }
            }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog("界面缩放比例", isPresented: $showScaleDialog) {
            Button("紧凑 90%") { store.uiScaleFactor = 0.90 }
            Button("标准 100%") { store.uiScaleFactor = 1.00 }
            Button("舒适 110%") { store.uiScaleFactor = 1.10 }
            Button("大字 120%") { store.uiScaleFactor = 1.20 }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog("选择界面语言", isPresented: $showLangDialog) {
            Button("跟随系统 (Auto)") { store.appLanguage = "auto" }
            Button("简体中文") { store.appLanguage = "zh-CN" }
            Button("English") { store.appLanguage = "en" }
            Button("繁體中文") { store.appLanguage = "zh-TW" }
            Button("日本語") { store.appLanguage = "ja" }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog("屏幕墙画质", isPresented: $showWallQualityDialog) {
            ForEach(WallQualityMode.allCases) { q in
                Button(q.detailTitle) { store.wallQuality = q }
            }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog("屏幕墙帧率", isPresented: $showWallFpsDialog) {
            Button("5 FPS") { store.wallFps = 5 }
            Button("15 FPS") { store.wallFps = 15 }
            Button("30 FPS") { store.wallFps = 30 }
            Button("60 FPS") { store.wallFps = 60 }
            Button("取消", role: .cancel) {}
        }
    }

    private func themePreviewTile(title: String, subtitle: String, isDarkPreview: Bool, selected: Bool, action: @escaping () -> Void) -> some View {
        let dark = (scheme == .dark)
        let previewBg = isDarkPreview ? Color(red: 0.055, green: 0.067, blue: 0.094) : Color(red: 0.961, green: 0.953, blue: 0.933)
        let previewCard = isDarkPreview ? Color(red: 0.11, green: 0.13, blue: 0.18) : Color.white
        let previewGold = isDarkPreview ? NovaTheme.champagneGold : NovaTheme.bronzeGold
        let previewCyan = isDarkPreview ? NovaTheme.kineticCyan : NovaTheme.kineticJade

        return Button(action: action) {
            VStack(alignment: .leading, spacing: 10) {
                // Mini live swatch preview
                ZStack {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(previewBg)
                    HStack(spacing: 6) {
                        RoundedRectangle(cornerRadius: 7, style: .continuous)
                            .fill(previewCard)
                            .overlay(
                                VStack(spacing: 4) {
                                    Circle()
                                        .stroke(LinearGradient(colors: [previewGold, previewCyan], startPoint: .topLeading, endPoint: .bottomTrailing), lineWidth: 2)
                                        .frame(width: 20, height: 20)
                                    Capsule().fill(previewGold).frame(width: 24, height: 4)
                                }
                            )
                        VStack(spacing: 5) {
                            Capsule().fill(previewGold.opacity(0.85)).frame(height: 10)
                            Capsule().fill(previewCyan.opacity(0.75)).frame(height: 10)
                            RoundedRectangle(cornerRadius: 5).fill(previewCard)
                        }
                    }
                    .padding(7)
                }
                .frame(height: 58)
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(previewGold.opacity(0.32), lineWidth: 0.8)
                )

                HStack {
                    VStack(alignment: .leading, spacing: 1.5) {
                        Text(title)
                            .font(.system(size: 13.8, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                        Text(subtitle)
                            .font(.system(size: 10, design: .monospaced))
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                    }
                    Spacer()
                    Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundColor(selected ? NovaTheme.accent(dark: dark) : NovaTheme.textSecondary(dark: dark).opacity(0.45))
                }
            }
            .padding(12)
            .liquidGlassCard(cornerRadius: 20, interactive: true)
            .overlay(
                RoundedRectangle(cornerRadius: 20, style: .continuous)
                    .strokeBorder(
                        selected ? AnyShapeStyle(NovaTheme.kineticAuraGradient(dark: dark)) : AnyShapeStyle(Color.clear),
                        lineWidth: 1.6
                    )
                    .allowsHitTesting(false)
            )
        }
        .buttonStyle(NovaSpringButtonStyle())
    }

    private func settingsBento(icon: String, color: Color, label: String, value: String, action: @escaping () -> Void) -> some View {
        let dark = (scheme == .dark)
        return Button(action: action) {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 8) {
                    Image(systemName: icon)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(color)
                        .frame(width: 30, height: 30)
                        .background(RoundedRectangle(cornerRadius: 10).fill(color.opacity(dark ? 0.16 : 0.12)))
                    Text(label)
                        .font(.system(size: 11.5, weight: .medium))
                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                    Spacer()
                }
                Text(value)
                    .font(.system(size: 15.5, weight: .bold))
                    .foregroundColor(NovaTheme.textPrimary(dark: dark))
                    .lineLimit(1)
                    .padding(.top, 10)
            }
            .padding(.horizontal, 14).padding(.vertical, 13)
            .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .liquidGlassCard(cornerRadius: 18, interactive: true)
        }
        .buttonStyle(NovaSpringButtonStyle())
    }

    private func sectionLabel(_ title: String) -> some View {
        let dark = (scheme == .dark)
        return Text(title)
            .font(.system(size: 11, weight: .bold, design: .monospaced))
            .tracking(1.0)
            .foregroundColor(NovaTheme.textSecondary(dark: dark))
            .padding(.leading, 4).padding(.top, 18).padding(.bottom, 8)
    }

    private func switchRow(icon: String, title: String, isOn: Binding<Bool>) -> some View {
        let dark = (scheme == .dark)
        return HStack(spacing: 12) {
            iconMedallion(icon)
            Text(title)
                .font(.system(size: 15, weight: .medium))
                .foregroundColor(NovaTheme.textPrimary(dark: dark))
            Spacer()
            TogglePillSwitch(isOn: isOn)
        }
        .frame(minHeight: 48)
        .padding(.vertical, 4)
    }

    private func pickerRow(icon: String, title: String, value: String, action: @escaping () -> Void) -> some View {
        let dark = (scheme == .dark)
        return Button(action: action) {
            HStack(spacing: 12) {
                iconMedallion(icon)
                Text(title)
                    .font(.system(size: 15, weight: .medium))
                    .foregroundColor(NovaTheme.textPrimary(dark: dark))
                Spacer()
                HStack(spacing: 5) {
                    Text(value)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(NovaTheme.accent(dark: dark))
                    Image(systemName: "chevron.right")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                }
            }
            .frame(minHeight: 48)
            .padding(.vertical, 4)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func iconMedallion(_ name: String) -> some View {
        let dark = (scheme == .dark)
        return Image(systemName: name)
            .font(.system(size: 14.5, weight: .semibold))
            .foregroundColor(NovaTheme.accent(dark: dark))
            .frame(width: 32, height: 32)
            .background(RoundedRectangle(cornerRadius: 10).fill(NovaTheme.accentSoft(dark: dark)))
    }

    private var rowDivider: some View {
        let dark = (scheme == .dark)
        return Rectangle()
            .fill(NovaTheme.borderColor(dark: dark).opacity(0.65))
            .frame(height: 0.65)
            .padding(.leading, 44)
    }
}
