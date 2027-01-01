import SwiftUI
import UIKit

/// NovaLink Obsidian Kinetic / Porcelain Silk Shell:
/// Replaces standard iOS Tab Bar with a unified floating kinetic morphing capsule dock across iOS 16–26+,
/// with champagne-gold to cyan-emerald active pill morphing, spring icon micro-interactions, and fluid page transitions.
public struct MainTabView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.colorScheme) private var scheme
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var dockNamespace

    private var tabs: [(title: String, icon: String, activeIcon: String)] {
        switch store.appLanguage {
        case "en":
            return [
                ("Devices", "macbook.and.iphone", "macbook.and.iphone"),
                ("Wall", "square.grid.2x2", "square.grid.2x2.fill"),
                ("Direct", "link", "link.circle.fill"),
                ("Files", "arrow.up.arrow.down", "arrow.up.arrow.down.circle.fill"),
                ("Settings", "gearshape", "gearshape.fill")
            ]
        case "zh-TW":
            return [
                ("裝置", "macbook.and.iphone", "macbook.and.iphone"),
                ("螢幕牆", "square.grid.2x2", "square.grid.2x2.fill"),
                ("直連", "link", "link.circle.fill"),
                ("傳輸", "arrow.up.arrow.down", "arrow.up.arrow.down.circle.fill"),
                ("設定", "gearshape", "gearshape.fill")
            ]
        case "ja":
            return [
                ("デバイス", "macbook.and.iphone", "macbook.and.iphone"),
                ("画面壁", "square.grid.2x2", "square.grid.2x2.fill"),
                ("直結", "link", "link.circle.fill"),
                ("転送", "arrow.up.arrow.down", "arrow.up.arrow.down.circle.fill"),
                ("設定", "gearshape", "gearshape.fill")
            ]
        default:
            return [
                ("设备", "macbook.and.iphone", "macbook.and.iphone"),
                ("屏幕墙", "square.grid.2x2", "square.grid.2x2.fill"),
                ("直连", "link", "link.circle.fill"),
                ("传输", "arrow.up.arrow.down", "arrow.up.arrow.down.circle.fill"),
                ("设置", "gearshape", "gearshape.fill")
            ]
        }
    }

    public init() {}

    private enum ActiveFullScreenCover: Identifiable {
        case detail(HostEndpoint)
        case stream(HostEndpoint)

        var id: String {
            switch self {
            case .detail(let ep): return "detail_\(ep.stableKey)"
            case .stream(let ep): return "stream_\(ep.stableKey)"
            }
        }
    }

    private var activeCoverBinding: Binding<ActiveFullScreenCover?> {
        Binding(
            get: {
                if let target = store.activeStreamTarget {
                    return .stream(target)
                }
                if let detail = store.detailHost {
                    return .detail(detail)
                }
                return nil
            },
            set: { newValue in
                if newValue == nil {
                    if store.activeStreamTarget != nil {
                        store.activeStreamTarget = nil
                    }
                    if store.detailHost != nil {
                        store.detailHost = nil
                    }
                }
            }
        )
    }

    public var body: some View {
        let dark = (scheme == .dark)
        ZStack {
            AmbientBackground()

            Group {
                switch store.selectedTab {
                case 0: DevicesTabView()
                case 1: ScreenWallTabView()
                case 2: DirectConnectTabView()
                case 3: FileTransferTabView()
                default: SettingsTabView()
                }
            }
            .id(store.selectedTab)
            .transition(reduceMotion ? .opacity : .asymmetric(
                insertion: .opacity.combined(with: .scale(scale: 0.985)),
                removal: .opacity
            ))
            .animation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 0.86), value: store.selectedTab)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                kineticFloatingDock(dark: dark)
            }
        }
        .onChange(of: scenePhase) { phase in
            store.appIsActive = (phase == .active)
            if phase == .active {
                Task { await store.rescanLanIfNeededOnActive() }
            }
        }
        .task {
            if !store.savedHosts.isEmpty {
                await store.scanLan()
            } else {
                store.refreshNetworkInfo()
            }
        }
        .fullScreenCover(item: activeCoverBinding, onDismiss: {
            store.flushPendingStreamTargetIfNeeded()
        }) { cover in
            switch cover {
            case .detail(let ep):
                DeviceDetailOverlayView(endpoint: ep)
                    .environmentObject(store)
                    .preferredColorScheme(store.darkTheme ? .dark : .light)
            case .stream(let target):
                StreamSessionView(endpoint: target)
                    .environmentObject(store)
            }
        }
    }

    private func kineticFloatingDock(dark: Bool) -> some View {
        HStack(spacing: 4) {
            ForEach(0..<tabs.count, id: \.self) { idx in
                let active = (store.selectedTab == idx)
                Button {
                    if store.hapticEnabled {
                        UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    }
                    if reduceMotion {
                        store.selectedTab = idx
                    } else {
                        withAnimation(.spring(response: 0.34, dampingFraction: 0.76)) {
                            store.selectedTab = idx
                        }
                    }
                } label: {
                    VStack(spacing: 3) {
                        Image(systemName: active ? tabs[idx].activeIcon : tabs[idx].icon)
                            .font(.system(size: 16.5, weight: active ? .bold : .medium))
                            .foregroundColor(active ? NovaTheme.onAccentText(dark: dark) : NovaTheme.textSecondary(dark: dark))
                            .scaleEffect(active ? 1.08 : 1.0)
                            .frame(height: 20)
                        Text(tabs[idx].title)
                            .font(.system(size: 10.2, weight: active ? .bold : .medium))
                            .foregroundColor(active ? NovaTheme.onAccentText(dark: dark) : NovaTheme.textSecondary(dark: dark))
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                    }
                    .frame(maxWidth: .infinity, minHeight: 50)
                    .padding(.vertical, 3)
                    .background(
                        ZStack {
                            if active {
                                Capsule()
                                    .fill(NovaTheme.buttonGradient(dark: dark))
                                    .overlay(
                                        Capsule().strokeBorder(
                                            Color.white.opacity(dark ? 0.38 : 0.25),
                                            lineWidth: 0.7
                                        )
                                    )
                                    .shadow(
                                        color: NovaTheme.accent(dark: dark).opacity(dark ? 0.38 : 0.26),
                                        radius: 10, x: 0, y: 3
                                    )
                                    .matchedGeometryEffect(id: "kineticDockPill", in: dockNamespace)
                            }
                        }
                    )
                    .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(tabs[idx].title)
                .accessibilityAddTraits(active ? [.isButton, .isSelected] : [.isButton])
            }
        }
        .padding(.horizontal, 6)
        .padding(.vertical, 5)
        .liquidGlassCard(cornerRadius: 32, isNavBar: true, interactive: true)
        .padding(.horizontal, 14)
        .padding(.top, 4)
        .padding(.bottom, 6)
    }
}
