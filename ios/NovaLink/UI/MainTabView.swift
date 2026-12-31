import SwiftUI

/// 5-tab NovaLink shell with comprehensive iOS Liquid Glass adaptation:
/// - iOS 26+: Native floating Liquid Glass `TabView` with optical refraction, magnifying pill drag,
///   and `.tabBarMinimizeBehavior(.onScrollDown)` — zero hit-testing dead zones and zero toolbar clipping.
/// - iOS 16–25: Real `.ultraThinMaterial` frosted floating capsule dock mounted via `.safeAreaInset(edge: .bottom)`
///   so ScrollViews never get stuck under the dock and 100% of each tab button slot is tappable.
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
                ("Direct", "cloud", "cloud.fill"),
                ("Files", "folder", "folder.fill"),
                ("Settings", "gearshape", "gearshape.fill")
            ]
        case "zh-TW":
            return [
                ("裝置", "macbook.and.iphone", "macbook.and.iphone"),
                ("螢幕牆", "square.grid.2x2", "square.grid.2x2.fill"),
                ("直連", "cloud", "cloud.fill"),
                ("檔案", "folder", "folder.fill"),
                ("設定", "gearshape", "gearshape.fill")
            ]
        case "ja":
            return [
                ("デバイス", "macbook.and.iphone", "macbook.and.iphone"),
                ("画面一覧", "square.grid.2x2", "square.grid.2x2.fill"),
                ("直結", "cloud", "cloud.fill"),
                ("ファイル", "folder", "folder.fill"),
                ("設定", "gearshape", "gearshape.fill")
            ]
        default:
            return [
                ("设备", "macbook.and.iphone", "macbook.and.iphone"),
                ("屏幕墙", "square.grid.2x2", "square.grid.2x2.fill"),
                ("直连", "cloud", "cloud.fill"),
                ("文件", "folder", "folder.fill"),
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

            tabShell(dark: dark)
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

    @ViewBuilder
    private func tabShell(dark: Bool) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            TabView(selection: $store.selectedTab) {
                tabPage(DevicesTabView(), index: 0)
                tabPage(ScreenWallTabView(), index: 1)
                tabPage(DirectConnectTabView(), index: 2)
                tabPage(FileTransferTabView(), index: 3)
                tabPage(SettingsTabView(), index: 4)
            }
            .tabBarMinimizeBehavior(.onScrollDown)
            .tint(NovaTheme.accent(dark: dark))
        } else {
            legacyFloatingDockShell(dark: dark)
        }
        #else
        legacyFloatingDockShell(dark: dark)
        #endif
    }

    private func tabPage<V: View>(_ view: V, index: Int) -> some View {
        ZStack {
            AmbientBackground()
            view
        }
        .tabItem {
            Label(tabs[index].title, systemImage: store.selectedTab == index ? tabs[index].activeIcon : tabs[index].icon)
        }
        .tag(index)
    }

    /// iOS 16–25 frosted Liquid Glass floating capsule dock using `.safeAreaInset`
    /// so every scroll view clears the dock automatically and every tab slot has full hit area.
    private func legacyFloatingDockShell(dark: Bool) -> some View {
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
        .transition(.opacity)
        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: store.selectedTab)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            floatingDockBar(dark: dark)
        }
    }

    private func floatingDockBar(dark: Bool) -> some View {
        HStack(spacing: 2) {
            ForEach(0..<tabs.count, id: \.self) { idx in
                let active = (store.selectedTab == idx)
                Button {
                    if reduceMotion {
                        store.selectedTab = idx
                    } else {
                        withAnimation(.spring(response: 0.26, dampingFraction: 0.84)) {
                            store.selectedTab = idx
                        }
                    }
                } label: {
                    VStack(spacing: 3) {
                        Image(systemName: active ? tabs[idx].activeIcon : tabs[idx].icon)
                            .font(.system(size: 18, weight: active ? .semibold : .regular))
                            .foregroundColor(active ? Color(uiColor: .systemBlue) : Color(uiColor: .secondaryLabel))
                            .frame(height: 22)
                        Text(tabs[idx].title)
                            .font(.system(size: 11, weight: active ? .semibold : .regular))
                            .foregroundColor(active ? Color(uiColor: .systemBlue) : Color(uiColor: .secondaryLabel))
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                    }
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .padding(.vertical, 3)
                    .background(
                        Group {
                            if active {
                                Capsule()
                                    .fill(Color(uiColor: .systemBlue).opacity(dark ? 0.18 : 0.12))
                                    .matchedGeometryEffect(id: "dockActiveCapsule", in: dockNamespace)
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
        .liquidGlassCard(cornerRadius: 30, isNavBar: true, interactive: true)
        .padding(.horizontal, 12)
        .padding(.top, 4)
        .padding(.bottom, 6)
    }
}
