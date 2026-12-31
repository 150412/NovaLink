import SwiftUI

/// 1:1 SwiftUI port of Android Tab 4 (偏好设置 · Studio Control Center):
/// Brand Identity Banner (dynamic version badge + native WxH 120Hz), 2x2 Visual Bento Grid
/// (默认画质 / 默认触控 / 界面缩放 / 外观主题), Language card, and 2 grouped Liquid Glass cards.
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
                EditorialHeaderView(title: "设置")
                    .padding(.top, 4)
                    .padding(.bottom, 16)

                // Clean Apple HIG Identity Header Card (no fake gold badge)
                HStack(spacing: 14) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .fill(Color(uiColor: .systemBlue))
                            .frame(width: 48, height: 48)
                        Image(systemName: "bolt.horizontal.fill")
                            .font(.system(size: 20, weight: .semibold))
                            .foregroundColor(.white)
                    }

                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 8) {
                            Text("NovaLink")
                                .font(.system(size: 17, weight: .semibold))
                                .foregroundColor(Color(uiColor: .label))
                            Text("v\(AppConstants.appVersion)")
                                .font(.system(size: 11.5, weight: .semibold).monospacedDigit())
                                .foregroundColor(Color(uiColor: .systemBlue))
                                .padding(.horizontal, 7).padding(.vertical, 2)
                                .background(Capsule().fill(NovaTheme.accentSoft(dark: dark)))
                        }
                        let k4 = AppConstants.computeAspectMatchedResolution(aspect: store.phoneAspect, maxW: 3840, maxH: 2160)
                        Text("UltraLink v8.0 · 等比 4K \(k4.width)×\(k4.height) · 最高 120Hz")
                            .font(.system(size: 12.2).monospacedDigit())
                            .foregroundColor(Color(uiColor: .secondaryLabel))
                    }
                    Spacer()
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 18)

                // 2x2 Visual Bento Selector Grid
                LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
                    settingsBento(icon: "sparkles.tv", color: NovaTheme.accentDark, label: "默认画质", value: store.activePreset.shortTitle) {
                        showQualityDialog = true
                    }
                    settingsBento(icon: "hand.point.up.left.fill", color: NovaTheme.cyan, label: "默认触控", value: store.inputMode.shortTitle) {
                        showTouchDialog = true
                    }
                    settingsBento(icon: "ruler.fill", color: NovaTheme.violet, label: "界面缩放", value: "\(Int(round(store.uiScaleFactor * 100)))%") {
                        showScaleDialog = true
                    }
                    settingsBento(icon: dark ? "moon.stars.fill" : "sun.max.fill", color: NovaTheme.amber, label: "外观主题", value: store.darkTheme ? "深色" : "浅色") {
                        withAnimation(.easeInOut(duration: 0.22)) { store.darkTheme.toggle() }
                    }
                }
                .padding(.top, 14)

                // Prominent Language Selector Card
                Button { showLangDialog = true } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "globe")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundColor(Color(red: 0.055, green: 0.647, blue: 0.914))
                            .frame(width: 34, height: 34)
                            .background(RoundedRectangle(cornerRadius: 10).fill(Color(red: 0.055, green: 0.647, blue: 0.914).opacity(0.14)))
                        Text("界面语言")
                            .font(.system(size: 14.2, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                        Spacer()
                        Text("\(languageLabel)  ›")
                            .font(.system(size: 12.6, weight: .bold))
                            .foregroundColor(NovaTheme.eyebrow(dark: dark))
                    }
                    .padding(.leading, 16).padding(.trailing, 14).padding(.vertical, 14)
                    .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .liquidGlassCard(cornerRadius: 18, interactive: true)
                }
                .buttonStyle(.plain)
                .padding(.top, 10)

                // Group 1: 串流与网络
                sectionLabel("串流与网络")
                VStack(spacing: 0) {
                    pickerRow(icon: "gauge.with.dots.needle.67percent", title: "默认帧率", value: "\(store.streamFps) Hz") { showStreamFpsDialog = true }
                    rowDivider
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
                .liquidGlassCard(cornerRadius: 20)

                // Group 2: 交互与影音体验 (deduplicated: Dark Mode lives cleanly in top Appearance tile)
                sectionLabel("交互与影音体验")
                VStack(spacing: 0) {
                    switchRow(icon: "speaker.wave.2.fill", title: "远程音频", isOn: $store.enableAudio)
                    rowDivider
                    switchRow(icon: "waveform.path.ecg", title: "性能状态浮窗", isOn: $store.showHud)
                    rowDivider
                    switchRow(icon: "gamecontroller.fill", title: "触觉反馈", isOn: $store.hapticEnabled)
                }
                .padding(.leading, 16).padding(.trailing, 14).padding(.vertical, 4)
                .liquidGlassCard(cornerRadius: 16)

                // Group 3: 外接外设
                sectionLabel("外接外设")
                VStack(alignment: .leading, spacing: 10) {
                    if peripherals.devices.isEmpty {
                        HStack(spacing: 10) {
                            Image(systemName: "keyboard.badge.ellipsis")
                                .font(.system(size: 17, weight: .semibold))
                                .foregroundColor(Color(uiColor: .systemBlue))
                            Text("未检测到外接设备")
                                .font(.system(size: 13.5, weight: .semibold))
                                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                        }
                    } else {
                        ForEach(peripherals.devices) { d in
                            HStack(spacing: 10) {
                                Image(systemName: d.sfSymbol)
                                    .font(.system(size: 16, weight: .semibold))
                                    .foregroundColor(Color(uiColor: .systemBlue))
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
                                    .foregroundColor(Color(uiColor: .systemGreen))
                                    .padding(.horizontal, 8).padding(.vertical, 3)
                                    .background(Capsule().fill(Color(uiColor: .systemGreen).opacity(0.14)))
                            }
                        }
                    }
                    rowDivider
                    HStack(spacing: 8) {
                        Image(systemName: "lock.shield.fill")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundColor(Color(uiColor: .systemGreen))
                        Text("局域网防扫描保护")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                    }
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 16)

                // About Footer
                Text("NovaLink v\(AppConstants.appVersion)")
                    .font(.system(size: 10.8))
                    .foregroundColor(NovaTheme.textSecondary(dark: dark))
                    .frame(maxWidth: .infinity)
                    .padding(.top, 18)
                    .padding(.bottom, 6)
            }
            .padding(.horizontal, 18)
            .padding(.top, 12)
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

    private func settingsBento(icon: String, color: Color, label: String, value: String, action: @escaping () -> Void) -> some View {
        let dark = (scheme == .dark)
        return Button(action: action) {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 8) {
                    Image(systemName: icon)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(color)
                        .frame(width: 30, height: 30)
                        .background(RoundedRectangle(cornerRadius: 10).fill(color.opacity(dark ? 0.18 : 0.12)))
                    Text(label)
                        .font(.system(size: 11.5))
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
        .buttonStyle(.plain)
    }

    private func sectionLabel(_ title: String) -> some View {
        let dark = (scheme == .dark)
        return Text(title)
            .font(.system(size: 11.8, weight: .bold))
            .tracking(0.5)
            .foregroundColor(NovaTheme.textSecondary(dark: dark))
            .padding(.leading, 4).padding(.top, 18).padding(.bottom, 8)
    }

    private func switchRow(icon: String, title: String, isOn: Binding<Bool>) -> some View {
        return HStack(spacing: 12) {
            iconMedallion(icon)
            Text(title)
                .font(.system(size: 16, weight: .regular))
                .foregroundColor(Color(uiColor: .label))
            Spacer()
            TogglePillSwitch(isOn: isOn)
        }
        .frame(minHeight: 48)
        .padding(.vertical, 4)
    }

    private func pickerRow(icon: String, title: String, value: String, action: @escaping () -> Void) -> some View {
        return Button(action: action) {
            HStack(spacing: 12) {
                iconMedallion(icon)
                Text(title)
                    .font(.system(size: 16, weight: .regular))
                    .foregroundColor(Color(uiColor: .label))
                Spacer()
                HStack(spacing: 5) {
                    Text(value)
                        .font(.system(size: 15))
                        .foregroundColor(Color(uiColor: .secondaryLabel))
                    Image(systemName: "chevron.right")
                        .font(.system(size: 12.5, weight: .semibold))
                        .foregroundColor(Color(uiColor: .tertiaryLabel))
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
            .foregroundColor(dark ? Color(red: 0.376, green: 0.647, blue: 0.980) : NovaTheme.accentLight)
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
