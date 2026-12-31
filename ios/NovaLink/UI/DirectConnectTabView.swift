import SwiftUI
import UIKit

/// 1:1 SwiftUI port of Android Tab 2 (异地直连):
/// 2-Column Bento Quick Tiles (扫码秒连 + 口令直连), Hero 9-Digit Direct Connect Card with live IPv6/STUN badge,
/// 3 persisted inputs (9-digit ID, 6-digit auth, custom UDP relay), and 2-button action row.
public struct DirectConnectTabView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.colorScheme) private var scheme

    @State private var showQrScanner = false
    @State private var showLinkDialog = false
    @State private var pasteLinkText = ""
    @State private var alertMessage: String? = nil

    public init() {}

    public var body: some View {
        let dark = (scheme == .dark)
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 14) {
                EditorialHeaderView(title: "直连")
                    .padding(.top, 4)

                // 2-Column Bento Quick Tiles
                NovaGlassContainer(spacing: 10) {
                    HStack(spacing: 10) {
                        quickBento(icon: "qrcode.viewfinder", color: NovaTheme.accentDark, title: "扫码连接") {
                            showQrScanner = true
                        }
                        quickBento(icon: "link", color: NovaTheme.cyan, title: "口令直连") {
                            let clip = UIPasteboard.general.string ?? ""
                            pasteLinkText = (clip.lowercased().contains("moonshine://") || clip.lowercased().contains("/connect?")) ? clip : ""
                            showLinkDialog = true
                        }
                    }
                }

                // Direct Connect Card
                VStack(alignment: .leading, spacing: 0) {
                    Text("连接电脑")
                        .font(.system(size: 15.2, weight: .bold))
                        .foregroundColor(NovaTheme.textPrimary(dark: dark))

                    // Live IPv6 / STUN Status Badge
                    HStack(spacing: 8) {
                        Image(systemName: store.localIPv6.isEmpty ? "network" : "checkmark.shield.fill")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundColor(store.localIPv6.isEmpty ? Color(uiColor: .systemBlue) : Color(uiColor: .systemGreen))
                        Text(store.localIPv6.isEmpty ? "IPv4 直连" : "IPv6 直连")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(Color(uiColor: .label))
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 12).padding(.vertical, 10)
                    .background(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .fill(NovaTheme.accentSoft(dark: dark))
                    )
                    .padding(.top, 10)

                    // Input 1: Device ID (No placeholder hint inside input!)
                    Text("识别码")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                        .padding(.top, 12)
                    TextField("", text: $store.lastTunnelId)
                        .font(.system(size: 16, weight: .bold, design: .monospaced))
                        .keyboardType(.numbersAndPunctuation)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .padding(.horizontal, 14).padding(.vertical, 12)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(NovaTheme.inputBg(dark: dark)).overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(NovaTheme.borderColor(dark: dark), lineWidth: 1)))
                        .padding(.top, 4)

                    // Input 2: Passcode (No placeholder hint inside input!)
                    Text("配对码")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                        .padding(.top, 10)
                    TextField("", text: $store.lastAuthCode)
                        .font(.system(size: 14))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .padding(.horizontal, 14).padding(.vertical, 12)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(NovaTheme.inputBg(dark: dark)).overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(NovaTheme.borderColor(dark: dark), lineWidth: 1)))
                        .padding(.top, 4)

                    // Input 3: Custom UDP Relay (No placeholder hint inside input!)
                    Text("自定义中继")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                        .padding(.top, 10)
                    TextField("", text: $store.customRelay)
                        .font(.system(size: 14))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .padding(.horizontal, 14).padding(.vertical, 12)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(NovaTheme.inputBg(dark: dark)).overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(NovaTheme.borderColor(dark: dark), lineWidth: 1)))
                        .padding(.top, 4)

                    // 2-Button Action Row
                    HStack(spacing: 10) {
                        Button {
                            store.refreshNetworkInfo()
                            alertMessage = store.localIPv6.isEmpty ? "已保存中继并刷新网络（当前 IPv4 STUN 模式）" : "已保存中继并刷新（公网 IPv6：\(store.localIPv6)）"
                        } label: {
                            Text("保存中继/刷新")
                                .font(.system(size: 13.5, weight: .bold))
                                .foregroundColor(dark ? Color(red: 0.796, green: 0.835, blue: 0.882) : NovaTheme.accentLight)
                                .frame(maxWidth: .infinity, minHeight: 46)
                                .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .liquidGlassCard(cornerRadius: 14, isSubCard: true, interactive: true)
                        }
                        .buttonStyle(.plain)
                        .frame(maxWidth: .infinity)

                        Button(action: startDirectConnect) {
                            Label("立即直连", systemImage: "bolt.horizontal.fill")
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundColor(.white)
                                .frame(maxWidth: .infinity, minHeight: 48)
                                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(uiColor: .systemBlue)))
                                .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }
                        .buttonStyle(NovaSpringButtonStyle())
                        .frame(maxWidth: .infinity)
                    }
                    .padding(.top, 14)
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 20)
            }
            .padding(.horizontal, 18)
            .padding(.top, 12)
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

    private func quickBento(icon: String, color: Color, title: String, action: @escaping () -> Void) -> some View {
        let dark = (scheme == .dark)
        return Button(action: action) {
            VStack(alignment: .leading, spacing: 0) {
                Image(systemName: icon)
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundColor(color)
                    .frame(width: 36, height: 36)
                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(color.opacity(dark ? 0.18 : 0.11)))
                Text(title).font(.system(size: 14.5, weight: .bold)).foregroundColor(NovaTheme.textPrimary(dark: dark)).padding(.top, 10)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .liquidGlassCard(cornerRadius: 18, interactive: true)
        }
        .buttonStyle(.plain)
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
