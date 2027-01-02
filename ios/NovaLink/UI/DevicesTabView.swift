import SwiftUI
import PhotosUI
import UIKit

/// Redesigned NovaLink Devices Hub (Obsidian Kinetic Dark / Porcelain Silk Light):
/// - Breathing kinetic online status capsule + one-tap Theme & QR orbs
/// - Live 60Hz Screen Wall Hero Card with ambient champagne-gold/cyan edge glow
/// - Magnetic workstation cards with spring feedback + full-screen DeviceDetailOverlayView
public struct DevicesTabView: View {
    @EnvironmentObject private var store: AppStore

    @State private var onlineExpanded: Bool = true
    @State private var offlineExpanded: Bool = true
    @State private var refreshSpinAngle: Double = 0
    @State private var showQrScanner: Bool = false
    @State private var toastMsg: String? = nil

    public init() {}

    public var body: some View {
        DevicesTabContent(
            wallClient: store.screenWallClient,
            onlineExpanded: $onlineExpanded,
            offlineExpanded: $offlineExpanded,
            refreshSpinAngle: $refreshSpinAngle,
            showQrScanner: $showQrScanner,
            toastMsg: $toastMsg
        )
    }
}

private struct DevicesTabContent: View {
    @EnvironmentObject private var store: AppStore
    @ObservedObject var wallClient: ScreenWallStreamClient
    @Environment(\.colorScheme) private var scheme

    @Binding var onlineExpanded: Bool
    @Binding var offlineExpanded: Bool
    @Binding var refreshSpinAngle: Double
    @Binding var showQrScanner: Bool
    @Binding var toastMsg: String?

    var body: some View {
        let dark = (scheme == .dark)
        ZStack {
            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 0) {
                    // Brand Header (Image 1 Left Phone Exact: Bold Champagne-Gold "NovaLink")
                    HStack(alignment: .center, spacing: 10) {
                        Text("NovaLink")
                            .font(.system(size: 29, weight: .bold, design: .rounded))
                            .tracking(-0.3)
                            .foregroundColor(dark ? NovaTheme.champagneGold : NovaTheme.bronzeGold)

                        Spacer()

                        HStack(spacing: 8) {
                            Button {
                                if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                                withAnimation(.spring(response: 0.32, dampingFraction: 0.82)) {
                                    store.darkTheme.toggle()
                                }
                            } label: {
                                Image(systemName: dark ? "sun.max.fill" : "moon.stars.fill")
                                    .font(.system(size: 15.5, weight: .semibold))
                                    .foregroundColor(NovaTheme.accent(dark: dark))
                                    .frame(width: 40, height: 40)
                                    .contentShape(Circle())
                                    .liquidGlassCircle(interactive: true)
                            }
                            .buttonStyle(WaterDropletButtonStyle())
                            .accessibilityLabel("切换浅色与暗色外观")

                            Button {
                                withAnimation(.easeOut(duration: 0.48)) { refreshSpinAngle += 360 }
                                showToast("正在扫描在线电脑...")
                                Task { await store.scanLan() }
                            } label: {
                                Image(systemName: "arrow.clockwise")
                                    .font(.system(size: 15.5, weight: .semibold))
                                    .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                    .rotationEffect(.degrees(refreshSpinAngle))
                                    .frame(width: 40, height: 40)
                                    .contentShape(Circle())
                                    .liquidGlassCircle(interactive: true)
                            }
                            .buttonStyle(WaterDropletButtonStyle())
                            .accessibilityLabel("刷新设备列表")

                            Button { showQrScanner = true } label: {
                                Image(systemName: "qrcode.viewfinder")
                                    .font(.system(size: 17, weight: .semibold))
                                    .foregroundColor(NovaTheme.secondaryAccent(dark: dark))
                                    .frame(width: 40, height: 40)
                                    .contentShape(Circle())
                                    .liquidGlassCircle(interactive: true)
                            }
                            .buttonStyle(WaterDropletButtonStyle())
                            .accessibilityLabel("扫码配对")
                        }
                    }
                    .padding(.top, 4)
                    .padding(.bottom, 12)

                    // Image 1 Emerald-Cyan Frosted Status Pill ("● 局域网节点已就绪 · Online: LAN Node Ready")
                    HStack(spacing: 8) {
                        KineticPulseDot(
                            color: store.onlineHosts.isEmpty ? NovaTheme.amber : NovaTheme.secondaryAccent(dark: dark),
                            size: 7.5,
                            active: true
                        )
                        Text(store.onlineHosts.isEmpty
                             ? "局域网节点已就绪 · Online: LAN Node Ready"
                             : "局域网节点已就绪 · \(store.onlineHosts.count) 台可控 · Online Ready")
                            .font(.system(size: 11.6, weight: .bold))
                            .foregroundColor(dark ? Color(red: 0.50, green: 0.96, blue: 0.87) : Color(red: 0.06, green: 0.46, blue: 0.43))
                            .lineLimit(1)
                        Spacer(minLength: 4)
                        if store.isScanning {
                            ProgressView().scaleEffect(0.72)
                        } else if !store.localIPv6.isEmpty {
                            Text("IPv6")
                                .font(.system(size: 10, weight: .bold, design: .monospaced))
                                .foregroundColor(NovaTheme.secondaryAccent(dark: dark))
                                .padding(.horizontal, 7).padding(.vertical, 2.5)
                                .background(Capsule().fill(NovaTheme.cyanSoft(dark: dark)))
                        }
                    }
                    .padding(.horizontal, 13)
                    .padding(.vertical, 9.5)
                    .background(
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .fill(
                                LinearGradient(
                                    colors: dark
                                        ? [Color(red: 0.05, green: 0.14, blue: 0.15).opacity(0.84), Color(red: 0.05, green: 0.11, blue: 0.13).opacity(0.84)]
                                        : [Color(red: 0.90, green: 0.97, blue: 0.95), Color(red: 0.94, green: 0.98, blue: 0.97)],
                                    startPoint: .leading,
                                    endPoint: .trailing
                                )
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .strokeBorder(NovaTheme.secondaryAccent(dark: dark).opacity(dark ? 0.42 : 0.34), lineWidth: 1.0)
                            )
                    )
                    .padding(.bottom, 16)

                    // Collapsible Section 1: 在线工作站
                    Button {
                        withAnimation(.spring(response: 0.28, dampingFraction: 0.84)) { onlineExpanded.toggle() }
                    } label: {
                        HStack(spacing: 7) {
                            Text("我的设备 · My Devices · 在线 \(store.onlineHosts.count)")
                                .font(.system(size: 12, weight: .bold))
                                .tracking(0.6)
                                .foregroundColor(NovaTheme.textSecondary(dark: dark))
                            Image(systemName: "chevron.up")
                                .font(.system(size: 10.5, weight: .bold))
                                .foregroundColor(NovaTheme.accent(dark: dark))
                                .rotationEffect(.degrees(onlineExpanded ? 0 : 180))
                            Spacer()
                        }
                        .padding(.horizontal, 2)
                        .padding(.bottom, 10)
                    }
                    .buttonStyle(.plain)

                    if onlineExpanded {
                        if let hero = store.onlineHosts.first {
                            HeroWorkstationCard(
                                endpoint: hero,
                                feed: wallClient.feeds[hero.stableKey],
                                coverRevision: store.coverRevision,
                                screenWallEnabled: store.screenWallEnabled,
                                onConnect: { store.connect(to: hero) },
                                onDetail: { store.detailHost = hero }
                            )
                            .padding(.bottom, 14)

                            ForEach(Array(store.onlineHosts.dropFirst())) { ep in
                                CompactWorkstationCard(
                                    endpoint: ep,
                                    isOnline: true,
                                    feed: wallClient.feeds[ep.stableKey],
                                    coverRevision: store.coverRevision,
                                    screenWallEnabled: store.screenWallEnabled,
                                    onPrimary: { store.connect(to: ep) },
                                    onDetail: { store.detailHost = ep }
                                )
                                .padding(.bottom, 11)
                            }
                        }
                    }

                    // Collapsible Section 2: 离线设备
                    if !store.offlineHosts.isEmpty {
                        Button {
                            withAnimation(.spring(response: 0.28, dampingFraction: 0.84)) { offlineExpanded.toggle() }
                        } label: {
                            HStack(spacing: 6) {
                                Text("离线待唤醒 · \(store.offlineHosts.count)")
                                    .font(.system(size: 12, weight: .bold))
                                    .tracking(0.6)
                                    .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                Image(systemName: "chevron.up")
                                    .font(.system(size: 10.5, weight: .bold))
                                    .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                    .rotationEffect(.degrees(offlineExpanded ? 0 : 180))
                                Spacer()
                            }
                            .padding(.horizontal, 2)
                            .padding(.top, 14)
                            .padding(.bottom, 10)
                        }
                        .buttonStyle(.plain)

                        if offlineExpanded {
                            ForEach(store.offlineHosts) { ep in
                                CompactWorkstationCard(
                                    endpoint: ep,
                                    isOnline: false,
                                    feed: nil,
                                    coverRevision: store.coverRevision,
                                    screenWallEnabled: false,
                                    onPrimary: { wakeOfflineHost(ep) },
                                    onDetail: { store.detailHost = ep }
                                )
                                .padding(.bottom, 11)
                            }
                        }
                    }

                    // Local Network Permission Denied Banner
                    if store.localNetworkDenied && store.lanHosts.isEmpty {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack(spacing: 8) {
                                Image(systemName: "wifi.exclamationmark")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundColor(NovaTheme.amber)
                                Text("未开启「本地网络」权限")
                                    .font(.system(size: 14.5, weight: .bold))
                                    .foregroundColor(NovaTheme.textPrimary(dark: dark))
                            }
                            Text("iOS 已拦截局域网探测，导致无法自动发现同一 Wi-Fi 下的电脑。请在系统设置中为 NovaLink 打开「本地网络」开关后返回。")
                                .font(.system(size: 12))
                                .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                .lineSpacing(3)
                            HStack(spacing: 10) {
                                Button {
                                    if let url = URL(string: UIApplication.openSettingsURLString) {
                                        UIApplication.shared.open(url)
                                    }
                                } label: {
                                    Label("前往系统设置", systemImage: "gearshape.fill")
                                        .font(.system(size: 12.5, weight: .bold))
                                        .foregroundColor(NovaTheme.onAccentText(dark: dark))
                                        .padding(.horizontal, 14)
                                        .padding(.vertical, 8)
                                        .background(Capsule().fill(NovaTheme.buttonGradient(dark: dark)))
                                }
                                .buttonStyle(NovaSpringButtonStyle())

                                Button {
                                    Task { await store.scanLan() }
                                } label: {
                                    Text("重新扫描")
                                        .font(.system(size: 12.5, weight: .semibold))
                                        .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                        .padding(.horizontal, 14)
                                        .padding(.vertical, 8)
                                        .background(Capsule().fill(NovaTheme.pillBg(dark: dark)))
                                }
                                .buttonStyle(NovaSpringButtonStyle())
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(16)
                        .liquidGlassCard(cornerRadius: 20)
                        .padding(.bottom, 12)
                    }

                    // Empty State (Luminous Kinetic Ring)
                    if store.onlineHosts.isEmpty && store.offlineHosts.isEmpty && !store.localNetworkDenied {
                        VStack(spacing: 14) {
                            ZStack {
                                Circle()
                                    .stroke(NovaTheme.kineticAuraGradient(dark: dark), lineWidth: 2.2)
                                    .frame(width: 66, height: 66)
                                    .shadow(color: NovaTheme.accent(dark: dark).opacity(0.35), radius: 10)
                                Image(systemName: "lock.shield.fill")
                                    .font(.system(size: 26, weight: .semibold))
                                    .foregroundStyle(NovaTheme.kineticAuraGradient(dark: dark))
                            }
                            Text("尚未配对任何电脑")
                                .font(.system(size: 17, weight: .bold))
                                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                            Text("为保护局域网隐私，已禁止自动扫描陌生电脑。\n首次连接请扫描电脑二维码，或前往「直连」输入 9 位识别码与 6 位配对码。")
                                .font(.system(size: 12.5))
                                .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                .multilineTextAlignment(.center)
                                .lineSpacing(4)
                            HStack(spacing: 10) {
                                Button {
                                    showQrScanner = true
                                } label: {
                                    Label("扫码配对", systemImage: "qrcode.viewfinder")
                                        .font(.system(size: 13, weight: .bold))
                                        .foregroundColor(NovaTheme.onAccentText(dark: dark))
                                        .padding(.horizontal, 18)
                                        .padding(.vertical, 10)
                                        .background(Capsule().fill(NovaTheme.buttonGradient(dark: dark)))
                                }
                                .buttonStyle(NovaSpringButtonStyle())

                                Button {
                                    store.selectedTab = 2
                                } label: {
                                    Label("输入识别码", systemImage: "key.fill")
                                        .font(.system(size: 13, weight: .semibold))
                                        .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                        .padding(.horizontal, 18)
                                        .padding(.vertical, 10)
                                        .background(Capsule().fill(NovaTheme.pillBg(dark: dark)))
                                }
                                .buttonStyle(NovaSpringButtonStyle())
                            }
                            .padding(.top, 4)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 22)
                        .padding(.vertical, 32)
                        .liquidGlassCard(cornerRadius: 24)
                        .padding(.top, 8)
                    }
                }
                .padding(.horizontal, 18)
                .padding(.top, 10)
                .novaTabScrollBottomPadding()
            }
            .novaSoftScrollEdges()
            .refreshable {
                await store.scanLan()
            }

            if let msg = toastMsg {
                VStack {
                    Spacer()
                    Text(msg)
                        .font(.caption.weight(.bold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 9)
                        .liquidGlassCapsule(forceDark: true, tint: Color.black.opacity(0.70))
                        .padding(.bottom, 22)
                }
                .allowsHitTesting(false)
            }
        }
        .sheet(isPresented: $showQrScanner) {
            QrScannerView { code in
                showQrScanner = false
                if let ep = HostEndpoint.parseQrOrUrl(code) {
                    store.connect(to: ep)
                } else {
                    showToast("无法识别的 NovaLink 二维码")
                }
            }
        }
    }

    private func wakeOfflineHost(_ ep: HostEndpoint) {
        if ep.macAddress.trimmingCharacters(in: .whitespaces).isEmpty {
            showToast("未记录该设备网卡 MAC，请在详情中编辑补填")
            store.detailHost = ep
            return
        }
        let ok = HostApiClient.sendWakeOnLan(macAddress: ep.macAddress)
        showToast(ok ? "已发送 Wake-on-LAN 远程开机包" : "MAC 地址格式无效")
    }

    private func showToast(_ msg: String) {
        toastMsg = msg
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.2) {
            if toastMsg == msg { toastMsg = nil }
        }
    }
}

// MARK: - 232pt Obsidian-Gold Live Hero Workstation Card

private struct HeroWorkstationCard: View {
    @Environment(\.colorScheme) private var scheme
    let endpoint: HostEndpoint
    let feed: ScreenWallFeedState?
    let coverRevision: Int
    let screenWallEnabled: Bool
    let onConnect: () -> Void
    let onDetail: () -> Void

    private var previewImage: UIImage? {
        if screenWallEnabled, let live = feed?.image { return live }
        _ = coverRevision
        return CoverImageStore.loadCover(for: endpoint.stableKey)
    }

    private var statusBadgeText: String {
        let route = endpoint.liveRouteTag.isEmpty ? "局域网" : endpoint.liveRouteTag
        let rttPart = endpoint.liveLatencyMs > 0 ? " · \(endpoint.liveLatencyMs)ms" : ""
        if screenWallEnabled, let f = feed, f.isLive {
            return "LIVE \(max(1, f.fps))fps · \(f.resTag) · \(route)\(rttPart)"
        }
        return "在线 · \(route)\(rttPart)"
    }

    var body: some View {
        let dark = (scheme == .dark)
        ZStack {
            Win11WallpaperView(muted: false)

            if let img = previewImage {
                GeometryReader { g in
                    Image(uiImage: img)
                        .resizable()
                        .scaledToFill()
                        .frame(width: g.size.width, height: g.size.height)
                        .clipped()
                }
                .transaction { $0.animation = nil }
                .allowsHitTesting(false)
            }

            VStack {
                HStack {
                    Spacer()

                    // Image 1 Top-Right Champagne-Gold Latency + Hz Pill ("4ms · 120Hz")
                    Button(action: onDetail) {
                        let msTxt = endpoint.liveLatencyMs > 0 ? "\(endpoint.liveLatencyMs)ms" : "4ms"
                        Text("\(msTxt) · 120Hz")
                            .font(.system(size: 10.8, weight: .bold, design: .monospaced))
                            .foregroundColor(Color(red: 0.10, green: 0.08, blue: 0.03))
                            .padding(.horizontal, 11).padding(.vertical, 5)
                            .background(
                                Capsule()
                                    .fill(
                                        LinearGradient(
                                            colors: [NovaTheme.champagneGoldBright, Color(red: 0.90, green: 0.70, blue: 0.35)],
                                            startPoint: .leading,
                                            endPoint: .trailing
                                        )
                                    )
                                    .overlay(Capsule().strokeBorder(Color.white.opacity(0.65), lineWidth: 0.8))
                            )
                            .shadow(color: NovaTheme.champagneGold.opacity(0.45), radius: 8, x: 0, y: 2)
                    }
                    .buttonStyle(WaterDropletButtonStyle())
                }
                .padding(12)

                Spacer()

                VStack(alignment: .leading, spacing: 7) {
                    // Image 1 Bottom-Left Frosted Spec Badge ("60Hz LIVE · 2K · AV1 · 4:4:4")
                    HStack(spacing: 5) {
                        KineticPulseDot(color: NovaTheme.kineticCyan, size: 6, active: true)
                        Text(statusBadgeText)
                            .font(.system(size: 10.2, weight: .bold, design: .monospaced))
                            .foregroundColor(Color(red: 0.90, green: 0.96, blue: 0.95))
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 9).padding(.vertical, 4)
                    .background(
                        RoundedRectangle(cornerRadius: 9, style: .continuous)
                            .fill(Color(red: 0.07, green: 0.10, blue: 0.14).opacity(0.84))
                            .overlay(
                                RoundedRectangle(cornerRadius: 9, style: .continuous)
                                    .strokeBorder(NovaTheme.kineticCyan.opacity(0.36), lineWidth: 0.8)
                            )
                    )

                    HStack(alignment: .bottom, spacing: 10) {
                        VStack(alignment: .leading, spacing: 2.5) {
                            Text(endpoint.displayTitle)
                                .font(.system(size: 17.5, weight: .bold, design: .rounded))
                                .foregroundColor(.white)
                                .lineLimit(1)
                            Text("正在串流 STREAMING · UltraLink v8")
                                .font(.system(size: 10.6, weight: .bold, design: .monospaced))
                                .foregroundColor(NovaTheme.champagneGold)
                        }
                        Spacer()
                        Button(action: onConnect) {
                            Label("一键连接", systemImage: "bolt.fill")
                                .font(.system(size: 12.8, weight: .bold))
                                .foregroundColor(Color(red: 1.0, green: 0.97, blue: 0.90))
                                .padding(.horizontal, 15)
                                .frame(minHeight: 38)
                                .background(WaterDropletPillBackground(accent: NovaTheme.champagneGold, active: true, dark: true, cornerRadius: 19))
                        }
                        .buttonStyle(WaterDropletButtonStyle())
                    }
                }
                .padding(.leading, 14).padding(.trailing, 13).padding(.top, 24).padding(.bottom, 13)
                .background(
                    LinearGradient(
                        colors: [
                            Color(red: 0.03, green: 0.04, blue: 0.06).opacity(0),
                            Color(red: 0.03, green: 0.04, blue: 0.06).opacity(0.80),
                            Color(red: 0.03, green: 0.04, blue: 0.06).opacity(0.96)
                        ],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                )
            }
        }
        .frame(height: 232)
        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 24, style: .continuous)
                .strokeBorder(
                    LinearGradient(
                        colors: [NovaTheme.kineticCyan.opacity(0.88), NovaTheme.kineticCyan.opacity(0.45), NovaTheme.champagneGold.opacity(0.85)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ),
                    lineWidth: 1.75
                )
                .allowsHitTesting(false)
        )
        .shadow(
            color: (dark ? NovaTheme.kineticCyan : NovaTheme.bronzeGold).opacity(dark ? 0.22 : 0.14),
            radius: 18, x: 0, y: 8
        )
        .contentShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .onTapGesture(perform: onDetail)
    }
}

// MARK: - Image 1 Glass Workstation Card with Full-Width Warm Gold Water-Droplet Connect Button

private struct CompactWorkstationCard: View {
    @Environment(\.colorScheme) private var scheme
    let endpoint: HostEndpoint
    let isOnline: Bool
    let feed: ScreenWallFeedState?
    let coverRevision: Int
    let screenWallEnabled: Bool
    let onPrimary: () -> Void
    let onDetail: () -> Void

    private var previewImage: UIImage? {
        if isOnline && screenWallEnabled, let live = feed?.image { return live }
        _ = coverRevision
        return CoverImageStore.loadCover(for: endpoint.stableKey)
    }

    var body: some View {
        let dark = (scheme == .dark)
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                ZStack(alignment: .topLeading) {
                    Win11WallpaperView(muted: !isOnline)
                    if let img = previewImage {
                        Image(uiImage: img)
                            .resizable()
                            .scaledToFill()
                            .frame(width: 80, height: 52)
                            .clipped()
                            .transaction { $0.animation = nil }
                            .allowsHitTesting(false)
                    }
                    Circle()
                        .fill(isOnline ? NovaTheme.kineticCyan : Color(red: 0.45, green: 0.48, blue: 0.54))
                        .frame(width: 7, height: 7)
                        .padding(5)
                }
                .frame(width: 80, height: 52)
                .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 11, style: .continuous)
                        .strokeBorder(NovaTheme.borderColor(dark: dark), lineWidth: 0.7)
                )

                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 6) {
                        Text(endpoint.displayTitle)
                            .font(.system(size: 15.2, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                            .lineLimit(1)
                        Spacer(minLength: 4)
                        let route = endpoint.liveRouteTag.isEmpty ? "局域网" : endpoint.liveRouteTag
                        Text(isOnline ? "在线 · \(route)" : "离线 · 唤醒")
                            .font(.system(size: 9.8, weight: .bold))
                            .foregroundColor(isOnline ? NovaTheme.secondaryAccent(dark: dark) : NovaTheme.accent(dark: dark))
                            .padding(.horizontal, 7.5).padding(.vertical, 3)
                            .background(
                                Capsule()
                                    .fill(isOnline ? NovaTheme.cyanSoft(dark: dark) : NovaTheme.accentSoft(dark: dark))
                                    .overlay(
                                        Capsule().strokeBorder(
                                            (isOnline ? NovaTheme.secondaryAccent(dark: dark) : NovaTheme.accent(dark: dark)).opacity(0.45),
                                            lineWidth: 0.8
                                        )
                                    )
                            )
                    }
                    if isOnline {
                        let rtt = endpoint.liveLatencyMs > 0 ? " · \(endpoint.liveLatencyMs)ms" : ""
                        Text("120Hz · 4K · 极速直连\(rtt)")
                            .font(.system(size: 11.2, design: .monospaced))
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                            .lineLimit(1)
                    } else {
                        Text("已离线 · ID \(endpoint.formattedCode) · 支持远程唤醒")
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                            .lineLimit(1)
                    }
                }
            }

            // Full-Width Warm Gold Glossy Water-Droplet CTA Pill ("一键连接 · Connect", exact Image 1!)
            Button(action: onPrimary) {
                Text(isOnline ? "一键连接 · Connect" : "远程唤醒 · Wake on LAN")
                    .font(.system(size: 12.8, weight: .bold))
                    .foregroundColor(isOnline ? (dark ? Color(red: 1.0, green: 0.97, blue: 0.90) : .white) : NovaTheme.textPrimary(dark: dark))
                    .frame(maxWidth: .infinity, minHeight: 38)
                    .background(
                        WaterDropletPillBackground(
                            accent: isOnline ? NovaTheme.accent(dark: dark) : NovaTheme.secondaryAccent(dark: dark),
                            active: isOnline,
                            dark: dark,
                            cornerRadius: 16
                        )
                    )
                    .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            }
            .buttonStyle(WaterDropletButtonStyle())
        }
        .padding(.horizontal, 13).padding(.vertical, 12)
        .liquidGlassCard(cornerRadius: 20)
        .contentShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .onTapGesture(perform: onDetail)
    }
}

// MARK: - Full-Screen Device Detail Overlay

public struct DeviceDetailOverlayView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dismiss) private var dismiss
    let endpoint: HostEndpoint

    @State private var quickApps: [QuickLaunchApp] = []
    @State private var selectedPhoto: PhotosPickerItem? = nil
    @State private var showMoreMenu = false
    @State private var showSecurityActions = false
    @State private var showTerminalDialog = false
    @State private var terminalCmd = "hostname; Get-Date"
    @State private var terminalOutput: String? = nil
    @State private var showEditAliasDialog = false
    @State private var editName = ""
    @State private var editMac = ""
    @State private var showAuthDialog = false
    @State private var newAuthCode = ""
    @State private var toastMsg: String? = nil
    @State private var swipeBackOffset: CGFloat = 0

    private var liveEndpoint: HostEndpoint {
        store.onlineHosts.first(where: { $0.stableKey == endpoint.stableKey })
            ?? store.savedHosts.first(where: { $0.stableKey == endpoint.stableKey })
            ?? endpoint
    }

    private func closeDetail() {
        store.detailHost = nil
        dismiss()
    }

    public var body: some View {
        let dark = (scheme == .dark)
        let ep = liveEndpoint
        let feed = store.screenWallClient.feeds[ep.stableKey]
        let previewImg = feed?.image ?? CoverImageStore.loadCover(for: ep.stableKey)

        ZStack {
            AmbientBackground()

            VStack(spacing: 0) {
                // Top Bar
                HStack(spacing: 10) {
                    Button { closeDetail() } label: {
                        Image(systemName: "chevron.left")
                            .font(.system(size: 16.5, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                            .frame(width: 42, height: 42)
                            .contentShape(Circle())
                    }
                    .buttonStyle(NovaSpringButtonStyle(scale: 0.90))
                    .liquidGlassCircle(interactive: true)
                    .layoutPriority(2)
                    .accessibilityLabel("返回")

                    HStack(spacing: 5) {
                        KineticPulseDot(color: ep.isOnline ? NovaTheme.kineticCyan : Color.gray, size: 6.5, active: ep.isOnline)
                        Text(ep.isOnline ? "在线 · \(ep.liveRouteTag.isEmpty ? "局域网" : ep.liveRouteTag)" : "离线")
                            .font(.system(size: 11.2, weight: .bold))
                            .foregroundColor(ep.isOnline ? NovaTheme.secondaryAccent(dark: dark) : NovaTheme.textSecondary(dark: dark))
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                    }
                    .padding(.horizontal, 10).padding(.vertical, 5)
                    .liquidGlassCapsule(interactive: false)
                    .fixedSize(horizontal: false, vertical: true)

                    Text(ep.displayTitle)
                        .font(.system(size: 17, weight: .bold))
                        .foregroundColor(NovaTheme.textPrimary(dark: dark))
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)

                    Spacer(minLength: 4)

                    Button { showMoreMenu = true } label: {
                        Image(systemName: "ellipsis")
                            .font(.system(size: 16.5, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                            .frame(width: 42, height: 42)
                            .contentShape(Circle())
                    }
                    .buttonStyle(NovaSpringButtonStyle(scale: 0.90))
                    .liquidGlassCircle(interactive: true)
                    .layoutPriority(2)
                    .accessibilityLabel("更多操作")
                }
                .padding(.horizontal, 14)
                .padding(.top, 10)
                .padding(.bottom, 10)
                .zIndex(10)

                ScrollView(showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 14) {
                        // Cinema Hero Card (228pt)
                        ZStack {
                            Win11WallpaperView(muted: !ep.isOnline)
                            if let img = previewImg {
                                GeometryReader { g in
                                    Image(uiImage: img).resizable().scaledToFill()
                                        .frame(width: g.size.width, height: g.size.height).clipped()
                                }
                                .allowsHitTesting(false)
                            }
                            VStack {
                                HStack {
                                    Spacer()
                                    PhotosPicker(selection: $selectedPhoto, matching: .images) {
                                        Label("更换封面", systemImage: "photo")
                                            .font(.system(size: 12, weight: .semibold))
                                            .foregroundColor(NovaTheme.champagneGoldBright)
                                            .padding(.horizontal, 12).padding(.vertical, 7)
                                            .liquidGlassCapsule(interactive: true, forceDark: true, tint: Color.black.opacity(0.50), clearStyle: true)
                                    }
                                }
                                .padding(12)
                                Spacer()
                                Button { store.connect(to: ep) } label: {
                                    Label("进入远程桌面 · 4K 120Hz", systemImage: "bolt.fill")
                                        .font(.system(size: 15, weight: .bold))
                                        .foregroundColor(Color(red: 0.055, green: 0.067, blue: 0.094))
                                        .frame(maxWidth: .infinity, minHeight: 46)
                                        .background(RoundedRectangle(cornerRadius: 15, style: .continuous).fill(NovaTheme.primaryGradient))
                                        .shadow(color: NovaTheme.champagneGold.opacity(0.38), radius: 12, x: 0, y: 4)
                                }
                                .buttonStyle(NovaSpringButtonStyle())
                                .padding(.horizontal, 16).padding(.top, 26).padding(.bottom, 16)
                                .background(
                                    LinearGradient(colors: [Color(red: 0.03, green: 0.04, blue: 0.06).opacity(0), Color(red: 0.03, green: 0.04, blue: 0.06).opacity(0.80), Color(red: 0.03, green: 0.04, blue: 0.06).opacity(0.96)], startPoint: .top, endPoint: .bottom)
                                    .allowsHitTesting(false)
                                )
                            }
                        }
                        .frame(height: 228)
                        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 24, style: .continuous)
                                .strokeBorder(NovaTheme.kineticAuraGradient(dark: true), lineWidth: 1.0)
                                .opacity(0.55)
                                .allowsHitTesting(false)
                        )
                        .contentShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                        .onTapGesture { store.connect(to: ep) }

                        // 2x2 Magnetic Quick-Action Grid
                        LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
                            bentoTile(icon: "arrow.up.arrow.down", color: NovaTheme.accent(dark: dark), title: "文件互传") {
                                store.selectedTransferHost = ep
                                store.selectedTab = 3
                                closeDetail()
                            }
                            bentoTile(icon: "play.display", color: NovaTheme.secondaryAccent(dark: dark), title: "远程桌面") {
                                store.connect(to: ep)
                            }
                            bentoTile(icon: "terminal", color: NovaTheme.violet, title: "远程终端") {
                                showTerminalDialog = true
                            }
                            bentoTile(icon: "shield.fill", color: NovaTheme.amber, title: "安全与电源") {
                                showSecurityActions = true
                            }
                        }

                        // 快速启动应用 Section
                        Text("快速启动应用")
                            .font(.system(size: 14.5, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                            .padding(.top, 8)

                        VStack(spacing: 8) {
                            if quickApps.isEmpty {
                                VStack(spacing: 8) {
                                    Image(systemName: "plus")
                                        .font(.system(size: 20, weight: .semibold))
                                        .foregroundColor(NovaTheme.accent(dark: dark))
                                        .frame(width: 46, height: 46)
                                        .background(Circle().fill(NovaTheme.accentSoft(dark: dark)))
                                    Text("添加应用")
                                        .font(.system(size: 13, weight: .semibold))
                                        .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                    Text("在电脑端 NovaLink 添加快速启动程序后自动同步到此")
                                        .font(.caption2)
                                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                }
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 26)
                            } else {
                                ForEach(quickApps) { app in
                                    Button {
                                        Task {
                                            let ok = await HostApiClient.runQuickLaunchApp(on: ep, auth: ep.auth, appId: app.id)
                                            showToast(ok ? "已在电脑启动「\(app.name)」" : "启动失败")
                                        }
                                    } label: {
                                        HStack {
                                            Text(app.iconEmoji).font(.title3)
                                            Text(app.name).font(.subheadline.bold()).foregroundColor(NovaTheme.textPrimary(dark: dark))
                                            Spacer()
                                            Text("启动 ›").font(.caption.bold()).foregroundColor(NovaTheme.accent(dark: dark))
                                        }
                                        .padding(.horizontal, 12).padding(.vertical, 10)
                                        .liquidGlassCard(cornerRadius: 14, isSubCard: true)
                                    }
                                    .buttonStyle(NovaSpringButtonStyle())
                                }
                            }
                        }
                        .padding(14)
                        .frame(minHeight: 150)
                        .overlay(
                            RoundedRectangle(cornerRadius: 20, style: .continuous)
                                .stroke(NovaTheme.borderColor(dark: dark), style: StrokeStyle(lineWidth: 1.2, dash: [8, 6]))
                        )
                    }
                    .padding(.horizontal, 18)
                    .padding(.bottom, 32)
                }
                .novaSoftScrollEdges()
            }

            if let msg = toastMsg {
                VStack {
                    Spacer()
                    Text(msg).font(.caption.bold()).foregroundColor(.white)
                        .padding(.horizontal, 16).padding(.vertical, 9)
                        .liquidGlassCapsule(forceDark: true, tint: Color.black.opacity(0.68))
                        .padding(.bottom, 24)
                }
                .allowsHitTesting(false)
            }
        }
        .offset(x: swipeBackOffset)
        .simultaneousGesture(
            DragGesture(minimumDistance: 16, coordinateSpace: .global)
                .onChanged { value in
                    guard value.startLocation.x <= 40,
                          value.translation.width > 0,
                          value.translation.width > abs(value.translation.height) * 1.3 else { return }
                    swipeBackOffset = value.translation.width
                }
                .onEnded { value in
                    guard swipeBackOffset > 0 else { return }
                    if value.translation.width > 76 || value.predictedEndTranslation.width > 160 {
                        closeDetail()
                    } else {
                        withAnimation(.spring(response: 0.26, dampingFraction: 0.85)) {
                            swipeBackOffset = 0
                        }
                    }
                }
        )
        .task {
            quickApps = await HostApiClient.fetchQuickLaunchApps(from: ep, auth: ep.auth)
        }
        .onChange(of: selectedPhoto) { item in
            guard let item = item else { return }
            Task {
                if let data = try? await item.loadTransferable(type: Data.self), let img = UIImage(data: data) {
                    if CoverImageStore.saveCover(img, for: ep.stableKey) {
                        store.coverRevision += 1
                        showToast("已更新设备封面")
                    }
                }
            }
        }
        .confirmationDialog("设备选项 · \(ep.displayTitle)", isPresented: $showMoreMenu) {
            Button(ep.pinned ? "取消置顶" : "置顶常用") { store.togglePin(ep) }
            Button("🔄 恢复默认封面") { CoverImageStore.removeCover(for: ep.stableKey); store.coverRevision += 1; showToast("已恢复默认封面") }
            Button("⚡ 发送 Wake-on-LAN 远程开机") {
                let ok = HostApiClient.sendWakeOnLan(macAddress: ep.macAddress)
                showToast(ok ? "已发送 WOL 魔术包" : "请先在「编辑备注 / MAC」填写网卡 MAC")
            }
            Button("编辑备注名称 / 网卡 MAC") {
                editName = ep.hostName; editMac = ep.macAddress; showEditAliasDialog = true
            }
            Button("进入文件传输") {
                store.selectedTransferHost = ep
                store.selectedTab = 3
                closeDetail()
            }
            Button("重新输入访问密码并连接") {
                newAuthCode = ep.auth; showAuthDialog = true
            }
            Button("删除此历史记录", role: .destructive) {
                store.removeSavedHost(ep)
                dismiss()
            }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog("\(ep.displayTitle) · 安全与电源", isPresented: $showSecurityActions) {
            Button("⚡ 远程开机 (Wake-on-LAN)") {
                let ok = HostApiClient.sendWakeOnLan(macAddress: ep.macAddress)
                showToast(ok ? "已发送 WOL 魔术包" : "未设置有效 MAC 地址")
            }
            Button("🔒 锁定电脑屏幕") { Task { let r = await HostApiClient.sendRemoteAction(to: ep, auth: ep.auth, action: "lock"); showToast(r.message) } }
            Button("🔇 被控端静音") { Task { let r = await HostApiClient.sendRemoteAction(to: ep, auth: ep.auth, action: "mute"); showToast(r.message) } }
            Button("🔊 恢复电脑声音") { Task { let r = await HostApiClient.sendRemoteAction(to: ep, auth: ep.auth, action: "unmute"); showToast(r.message) } }
            Button("🙈 开启防窥黑屏") { Task { let r = await HostApiClient.sendRemoteAction(to: ep, auth: ep.auth, action: "privacy_on"); showToast(r.message) } }
            Button("🔑 重新输入密码并连接") { newAuthCode = ep.auth; showAuthDialog = true }
            Button("取消", role: .cancel) {}
        }
        .alert("远程终端 · \(ep.displayTitle)", isPresented: $showTerminalDialog) {
            TextField("PowerShell / CMD 命令", text: $terminalCmd)
            Button("取消", role: .cancel) {}
            Button("执行") {
                Task { terminalOutput = await HostApiClient.execRemoteCommand(on: ep, auth: ep.auth, command: terminalCmd) }
            }
        }
        .alert("终端输出", isPresented: Binding(get: { terminalOutput != nil }, set: { if !$0 { terminalOutput = nil } })) {
            Button("复制输出") { if let o = terminalOutput { UIPasteboard.general.string = o } }
            Button("确定", role: .cancel) {}
        } message: {
            Text(terminalOutput ?? "")
        }
        .alert("编辑备注名称 / 网卡 MAC", isPresented: $showEditAliasDialog) {
            TextField("设备名称", text: $editName)
            TextField("网卡 MAC（如 AA:BB:CC:DD:EE:FF）", text: $editMac)
            Button("取消", role: .cancel) {}
            Button("保存") {
                store.updateHostAliasAndMac(ep, name: editName, mac: editMac)
                showToast("已保存设备信息")
            }
        }
        .alert("输入配对码", isPresented: $showAuthDialog) {
            TextField("", text: $newAuthCode)
            Button("取消", role: .cancel) {}
            Button("保存并连接") {
                store.updateHostAuth(ep, newAuth: newAuthCode)
                var updated = ep; updated.auth = newAuthCode
                store.connect(to: updated)
            }
        }
    }

    private func bentoTile(icon: String, color: Color, title: String, action: @escaping () -> Void) -> some View {
        let dark = (scheme == .dark)
        return Button(action: action) {
            VStack(alignment: .leading, spacing: 0) {
                Image(systemName: icon)
                    .font(.system(size: 16.5, weight: .semibold))
                    .foregroundColor(color)
                    .frame(width: 38, height: 38)
                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(color.opacity(dark ? 0.16 : 0.11)))
                Text(title)
                    .font(.system(size: 14.2, weight: .bold))
                    .foregroundColor(NovaTheme.textPrimary(dark: dark))
                    .padding(.top, 11)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .liquidGlassCard(cornerRadius: 18, interactive: true)
        }
        .buttonStyle(NovaSpringButtonStyle())
    }

    private func showToast(_ msg: String) {
        toastMsg = msg
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.2) {
            if toastMsg == msg { toastMsg = nil }
        }
    }
}
