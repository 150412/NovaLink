import SwiftUI
import UIKit

/// Redesigned Direct Connect & Control Hub (matching Obsidian Kinetic / Porcelain Silk mockup):
/// - Oversized precision monospace 9-digit Device ID display
/// - Precision tactile numeric keypad paired side-by-side with luminous QR Scan lens tile
/// - Collapsible IP / Passcode / Custom UDP Relay inputs + 2x2 quick action tiles
public struct DirectConnectTabView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.colorScheme) private var scheme

    @State private var showQrScanner = false
    @State private var showLinkDialog = false
    @State private var showManualIpInput = false
    @State private var pasteLinkText = ""
    @State private var alertMessage: String? = nil

    public init() {}

    private var formattedIdDisplay: String {
        let raw = store.lastTunnelId.trimmingCharacters(in: .whitespacesAndNewlines)
        if raw.contains(".") || raw.contains(":") { return raw }
        let d = raw.filter(\.isNumber)
        if d.isEmpty { return "000 000 000" }
        var out = ""
        for (i, ch) in d.prefix(9).enumerated() {
            if i == 3 || i == 6 { out.append(" ") }
            out.append(ch)
        }
        return out
    }

    private var hasInputId: Bool {
        !store.lastTunnelId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    public var body: some View {
        let dark = (scheme == .dark)
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .bottom) {
                    EditorialHeaderView(eyebrow: "Direct Connect & Control Hub", title: "直连与控制")
                    Spacer()
                    HStack(spacing: 6) {
                        KineticPulseDot(color: store.localIPv6.isEmpty ? NovaTheme.accent(dark: dark) : NovaTheme.secondaryAccent(dark: dark), size: 6.5, active: true)
                        Text(store.localIPv6.isEmpty ? "IPv4 STUN" : "IPv6 直连")
                            .font(.system(size: 11, weight: .bold, design: .monospaced))
                            .foregroundColor(store.localIPv6.isEmpty ? NovaTheme.accent(dark: dark) : NovaTheme.secondaryAccent(dark: dark))
                    }
                    .padding(.horizontal, 10).padding(.vertical, 6)
                    .liquidGlassCapsule()
                }
                .padding(.top, 4)

                // Hero Device ID + Tactile Numeric Keypad + Luminous QR Scan Lens
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("设备识别码 · DEVICE ID")
                            .font(.system(size: 11, weight: .bold, design: .monospaced))
                            .tracking(1.1)
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                        Spacer()
                        Button {
                            withAnimation(.spring(response: 0.28, dampingFraction: 0.82)) {
                                showManualIpInput.toggle()
                            }
                        } label: {
                            Text(showManualIpInput ? "数字键盘" : "输入 IP / 域名")
                                .font(.system(size: 11.2, weight: .semibold))
                                .foregroundColor(NovaTheme.accent(dark: dark))
                        }
                        .buttonStyle(.plain)
                    }

                    if showManualIpInput {
                        TextField("输入 9 位识别码或局域网 IP / IPv6", text: $store.lastTunnelId)
                            .font(.system(size: 18, weight: .bold, design: .monospaced))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                            .keyboardType(.numbersAndPunctuation)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .padding(.horizontal, 14).padding(.vertical, 12)
                            .background(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .fill(NovaTheme.inputBg(dark: dark))
                                    .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(NovaTheme.borderColor(dark: dark), lineWidth: 1))
                            )
                    } else {
                        // Oversized Precision Monospace Display
                        HStack(spacing: 4) {
                            Text(formattedIdDisplay)
                                .font(.system(size: 29, weight: .bold, design: .monospaced))
                                .tracking(1.6)
                                .foregroundColor(hasInputId ? NovaTheme.accent(dark: dark) : NovaTheme.textSecondary(dark: dark).opacity(0.45))
                                .lineLimit(1)
                                .minimumScaleFactor(0.7)
                            Rectangle()
                                .fill(NovaTheme.secondaryAccent(dark: dark))
                                .frame(width: 2.5, height: 26)
                                .cornerRadius(2)
                                .opacity(hasInputId ? 0.9 : 0.4)
                            Spacer()
                            if hasInputId {
                                Button {
                                    store.lastTunnelId = ""
                                } label: {
                                    Image(systemName: "xmark.circle.fill")
                                        .font(.system(size: 17))
                                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.horizontal, 14).padding(.vertical, 10)
                        .background(
                            RoundedRectangle(cornerRadius: 15, style: .continuous)
                                .fill(NovaTheme.inputBg(dark: dark))
                                .overlay(RoundedRectangle(cornerRadius: 15, style: .continuous).stroke(NovaTheme.borderColor(dark: dark), lineWidth: 0.9))
                        )

                        // Keypad (Left) + Luminous QR Scan Lens Tile (Right)
                        HStack(alignment: .center, spacing: 10) {
                            VStack(spacing: 8) {
                                keypadRow(["1", "2", "3"], dark: dark)
                                keypadRow(["4", "5", "6"], dark: dark)
                                keypadRow(["7", "8", "9"], dark: dark)
                                HStack(spacing: 8) {
                                    keypadActionButton(label: "清空", dark: dark) {
                                        store.lastTunnelId = ""
                                    }
                                    keypadDigitButton("0", dark: dark)
                                    keypadActionButton(systemImage: "delete.left", dark: dark) {
                                        let digits = store.lastTunnelId.filter(\.isNumber)
                                        if !digits.isEmpty {
                                            store.lastTunnelId = String(digits.dropLast())
                                        }
                                    }
                                }
                            }
                            .frame(maxWidth: .infinity)

                            // Luminous QR Scan Lens Tile
                            Button {
                                if store.hapticEnabled { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
                                showQrScanner = true
                            } label: {
                                VStack(spacing: 12) {
                                    Spacer()
                                    ZStack {
                                        Circle()
                                            .fill(NovaTheme.cyanSoft(dark: dark))
                                            .frame(width: 68, height: 68)
                                        Circle()
                                            .strokeBorder(NovaTheme.secondaryAccent(dark: dark).opacity(0.65), lineWidth: 1.4)
                                            .frame(width: 58, height: 58)
                                        Image(systemName: "qrcode.viewfinder")
                                            .font(.system(size: 28, weight: .medium))
                                            .foregroundColor(NovaTheme.secondaryAccent(dark: dark))
                                    }
                                    .shadow(color: NovaTheme.secondaryAccent(dark: dark).opacity(dark ? 0.45 : 0.20), radius: 14)

                                    VStack(spacing: 2) {
                                        Text("扫码连接 · QR Scan")
                                            .font(.system(size: 13.5, weight: .bold))
                                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                        Text("QR SCAN")
                                            .font(.system(size: 9.5, weight: .bold, design: .monospaced))
                                            .tracking(1.0)
                                            .foregroundColor(NovaTheme.secondaryAccent(dark: dark))
                                    }
                                    Spacer()
                                }
                                .frame(width: 118, height: 200)
                                .background(
                                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                                        .fill(NovaTheme.inputBg(dark: dark))
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 18, style: .continuous)
                                                .strokeBorder(
                                                    LinearGradient(
                                                        colors: [NovaTheme.secondaryAccent(dark: dark).opacity(0.55), NovaTheme.accent(dark: dark).opacity(0.25)],
                                                        startPoint: .topLeading,
                                                        endPoint: .bottomTrailing
                                                    ),
                                                    lineWidth: 1.0
                                                )
                                        )
                                )
                            }
                            .buttonStyle(NovaSpringButtonStyle())
                        }
                    }

                    // Passcode & Custom Relay Row
                    HStack(spacing: 10) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("6 位配对码")
                                .font(.system(size: 11, weight: .semibold))
                                .foregroundColor(NovaTheme.textSecondary(dark: dark))
                            TextField("必填", text: $store.lastAuthCode)
                                .font(.system(size: 15, weight: .bold, design: .monospaced))
                                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .padding(.horizontal, 12).padding(.vertical, 10)
                                .background(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .fill(NovaTheme.inputBg(dark: dark))
                                        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(NovaTheme.borderColor(dark: dark), lineWidth: 0.9))
                                )
                        }

                        VStack(alignment: .leading, spacing: 4) {
                            Text("自定义中继（可选）")
                                .font(.system(size: 11, weight: .semibold))
                                .foregroundColor(NovaTheme.textSecondary(dark: dark))
                            TextField("host:port", text: $store.customRelay)
                                .font(.system(size: 13.5, design: .monospaced))
                                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .padding(.horizontal, 12).padding(.vertical, 10.5)
                                .background(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .fill(NovaTheme.inputBg(dark: dark))
                                        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(NovaTheme.borderColor(dark: dark), lineWidth: 0.9))
                                )
                        }
                    }
                    .padding(.top, 2)

                    // Primary Gold Connect CTA
                    Button(action: startDirectConnect) {
                        Label("立即直连 · 4K 120Hz", systemImage: "bolt.horizontal.fill")
                            .font(.system(size: 15.5, weight: .bold))
                            .foregroundColor(NovaTheme.onAccentText(dark: dark))
                            .frame(maxWidth: .infinity, minHeight: 50)
                            .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(NovaTheme.buttonGradient(dark: dark)))
                            .shadow(color: NovaTheme.accent(dark: dark).opacity(dark ? 0.36 : 0.24), radius: 12, x: 0, y: 4)
                    }
                    .buttonStyle(NovaSpringButtonStyle())
                    .padding(.top, 4)
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 24)

                // 2x2 Quick Action Magnetic Tiles (matching mockup bottom grid)
                Text("快捷操作 · QUICK ACTIONS")
                    .font(.system(size: 11, weight: .bold, design: .monospaced))
                    .tracking(1.1)
                    .foregroundColor(NovaTheme.textSecondary(dark: dark))
                    .padding(.top, 2)

                LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
                    quickBento(icon: "link", color: NovaTheme.accent(dark: dark), title: "口令直连", sub: "Invite Link") {
                        let clip = UIPasteboard.general.string ?? ""
                        pasteLinkText = (clip.lowercased().contains("moonshine://") || clip.lowercased().contains("/connect?")) ? clip : ""
                        showLinkDialog = true
                    }
                    quickBento(icon: "arrow.up.arrow.down", color: NovaTheme.secondaryAccent(dark: dark), title: "文件互传", sub: "File Transfer") {
                        store.selectedTab = 3
                    }
                    quickBento(icon: "network", color: NovaTheme.sky, title: "刷新网络", sub: "Probe IPv6/STUN") {
                        store.refreshNetworkInfo()
                        alertMessage = store.localIPv6.isEmpty ? "已保存中继并刷新网络（当前 IPv4 STUN 模式）" : "已保存中继并刷新（公网 IPv6：\(store.localIPv6)）"
                    }
                    quickBento(icon: "slider.horizontal.3", color: NovaTheme.amber, title: "画质与外观", sub: "Display & Theme") {
                        store.selectedTab = 4
                    }
                }
            }
            .padding(.horizontal, 18)
            .padding(.top, 10)
            .novaTabScrollBottomPadding()
        }
        .novaSoftScrollEdges()
        .onAppear { store.refreshNetworkInfo() }
        .sheet(isPresented: $showQrScanner) {
            QrScannerView { code in
                showQrScanner = false
                if let ep = HostEndpoint.parseQrOrUrl(code) {
                    store.connect(to: ep)
                } else {
                    alertMessage = "无法识别的 NovaLink 二维码"
                }
            }
        }
        .alert("通过连接口令接入", isPresented: $showLinkDialog) {
            TextField("粘贴 moonshine://connect?... 链接", text: $pasteLinkText)
            Button("取消", role: .cancel) {}
            Button("立即连接") {
                if let ep = HostEndpoint.parseQrOrUrl(pasteLinkText) {
                    store.connect(to: ep)
                } else {
                    alertMessage = "无效的连接口令或链接"
                }
            }
        }
        .alert("提示", isPresented: Binding(get: { alertMessage != nil }, set: { if !$0 { alertMessage = nil } })) {
            Button("确定", role: .cancel) {}
        } message: {
            Text(alertMessage ?? "")
        }
    }

    private func keypadRow(_ digits: [String], dark: Bool) -> some View {
        HStack(spacing: 8) {
            ForEach(digits, id: \.self) { d in
                keypadDigitButton(d, dark: dark)
            }
        }
    }

    private func keypadDigitButton(_ digit: String, dark: Bool) -> some View {
        Button {
            if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
            let cur = store.lastTunnelId.filter(\.isNumber)
            if cur.count < 9 {
                store.lastTunnelId = cur + digit
            }
        } label: {
            Text(digit)
                .font(.system(size: 19, weight: .semibold, design: .monospaced))
                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                .frame(maxWidth: .infinity, minHeight: 44)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(NovaTheme.inputBg(dark: dark))
                        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(NovaTheme.borderColor(dark: dark), lineWidth: 0.8))
                )
        }
        .buttonStyle(NovaSpringButtonStyle(scale: 0.92))
    }

    private func keypadActionButton(label: String? = nil, systemImage: String? = nil, dark: Bool, action: @escaping () -> Void) -> some View {
        Button {
            if store.hapticEnabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
            action()
        } label: {
            Group {
                if let img = systemImage {
                    Image(systemName: img).font(.system(size: 15, weight: .semibold))
                } else {
                    Text(label ?? "").font(.system(size: 12, weight: .bold))
                }
            }
            .foregroundColor(NovaTheme.textSecondary(dark: dark))
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(NovaTheme.inputBg(dark: dark))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(NovaTheme.borderColor(dark: dark), lineWidth: 0.8))
            )
        }
        .buttonStyle(NovaSpringButtonStyle(scale: 0.92))
    }

    private func quickBento(icon: String, color: Color, title: String, sub: String, action: @escaping () -> Void) -> some View {
        let dark = (scheme == .dark)
        return Button(action: action) {
            HStack(spacing: 10) {
                Image(systemName: icon)
                    .font(.system(size: 15.5, weight: .semibold))
                    .foregroundColor(color)
                    .frame(width: 36, height: 36)
                    .background(RoundedRectangle(cornerRadius: 11, style: .continuous).fill(color.opacity(dark ? 0.15 : 0.11)))
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 13.5, weight: .bold))
                        .foregroundColor(NovaTheme.textPrimary(dark: dark))
                        .lineLimit(1)
                    Text(sub)
                        .font(.system(size: 10, design: .monospaced))
                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                        .lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .padding(12)
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .liquidGlassCard(cornerRadius: 16, interactive: true)
        }
        .buttonStyle(NovaSpringButtonStyle())
    }

    private func startDirectConnect() {
        let raw = store.lastTunnelId.trimmingCharacters(in: .whitespacesAndNewlines)
        let digits = raw.filter(\.isNumber)
        let isIp = raw.contains(".") || raw.contains(":")
        var ep = HostEndpoint()
        if isIp {
            if raw.contains(":") { ep.publicIpv6 = raw } else { ep.lanIp = raw }
            ep.hostName = "电脑 \(raw)"
        } else {
            guard digits.count == 9 else {
                alertMessage = "请输入完整的 9 位电脑设备识别码（或局域网 IP）"
                return
            }
            ep.deviceId = digits
            ep.hostName = "远程电脑 \(ep.formattedCode)"
            ep.isP2p = true
        }
        let trimmedAuth = store.lastAuthCode.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmedAuth.isEmpty {
            alertMessage = "首次连接必须输入电脑端 6 位配对码 / 访问密码（或使用扫码配对）"
            return
        }
        ep.auth = trimmedAuth
        ep.customRelay = store.customRelay.trimmingCharacters(in: .whitespacesAndNewlines)
        store.connect(to: ep)
    }
}
