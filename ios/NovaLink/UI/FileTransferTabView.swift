import SwiftUI
import UniformTypeIdentifiers

/// Redesigned Cross-Device High-Speed File Transfer Hub (Obsidian Kinetic Dark / Porcelain Silk Light):
/// - Kinetic luminous transfer progress ring with live MB/s readout
/// - Champagne-gold primary upload CTA + shared files cards + monospace session transfer log
public struct FileTransferTabView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.colorScheme) private var scheme

    @State private var sharedFiles: [RemoteSharedFile] = []
    @State private var statusText: String = "不限速批量互传 · 下载保存在「文件」App 或系统分享"
    @State private var isBusy: Bool = false
    @State private var transferTitle: String = ""
    @State private var transferProgress: TransferProgressInfo? = nil
    @State private var activeTransferId: UUID? = nil
    @State private var showFileImporter: Bool = false
    @State private var shareFileUrl: URL? = nil

    public init() {}

    private var availableHosts: [HostEndpoint] {
        var all: [HostEndpoint] = []
        var seen = Set<String>()
        for ep in (store.onlineHosts + store.savedHosts) where !ep.preferredHttpHost.isEmpty {
            if seen.insert(ep.stableKey).inserted { all.append(ep) }
        }
        return all
    }

    private var targetHost: HostEndpoint? {
        store.selectedTransferHost ?? availableHosts.first
    }

    public var body: some View {
        let dark = (scheme == .dark)
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 14) {
                EditorialHeaderView(eyebrow: "High-Speed Transfer", title: "跨端传输")
                    .padding(.top, 4)

                // Card 1: 高速文件互传 + Kinetic Progress Ring
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        HStack(spacing: 7) {
                            KineticPulseDot(color: targetHost != nil ? NovaTheme.secondaryAccent(dark: dark) : NovaTheme.amber, size: 6.5, active: targetHost != nil)
                            Text("高速文件通道")
                                .font(.system(size: 15.2, weight: .bold))
                                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                        }
                        Spacer()
                        if !availableHosts.isEmpty {
                            Menu {
                                ForEach(availableHosts) { ep in
                                    Button("\(ep.displayTitle) (\(ep.preferredHttpHost))") {
                                        store.selectedTransferHost = ep
                                        Task { await refreshFiles() }
                                    }
                                }
                            } label: {
                                Text("切换电脑 ▾")
                                    .font(.system(size: 11.5, weight: .bold))
                                    .foregroundColor(NovaTheme.accent(dark: dark))
                                    .padding(.horizontal, 12).padding(.vertical, 6.5)
                                    .contentShape(Capsule())
                                    .liquidGlassCapsule(interactive: true, tint: NovaTheme.accentSoft(dark: dark))
                            }
                        }
                    }

                    Text(targetHost != nil ? "目标主机：\(targetHost!.displayTitle) (\(targetHost!.preferredHttpHost))" : "目标主机：未连接")
                        .font(.system(size: 13, weight: .semibold, design: .monospaced))
                        .foregroundColor(NovaTheme.textPrimary(dark: dark))
                    Text(statusText)
                        .font(.system(size: 11.8))
                        .foregroundColor(NovaTheme.textSecondary(dark: dark))

                    // Live Kinetic Circular Ring + Linear Transfer Progress
                    if let prog = transferProgress {
                        HStack(spacing: 14) {
                            ZStack {
                                Circle()
                                    .stroke(NovaTheme.borderColor(dark: dark), lineWidth: 5)
                                    .frame(width: 54, height: 54)
                                Circle()
                                    .trim(from: 0, to: CGFloat(max(0, min(100, prog.percent))) / 100.0)
                                    .stroke(NovaTheme.kineticAuraGradient(dark: dark), style: StrokeStyle(lineWidth: 5, lineCap: .round))
                                    .rotationEffect(.degrees(-90))
                                    .frame(width: 54, height: 54)
                                    .animation(.easeOut(duration: 0.18), value: prog.percent)
                                Text("\(prog.percent)%")
                                    .font(.system(size: 12, weight: .bold, design: .monospaced))
                                    .foregroundColor(NovaTheme.secondaryAccent(dark: dark))
                            }

                            VStack(alignment: .leading, spacing: 5) {
                                Text(transferTitle)
                                    .font(.system(size: 13, weight: .bold))
                                    .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                    .lineLimit(1)
                                Text(prog.detailText)
                                    .font(.system(size: 11.2, design: .monospaced))
                                    .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                    .lineLimit(1)
                            }
                            Spacer(minLength: 0)
                        }
                        .padding(12)
                        .liquidGlassCard(cornerRadius: 16, isSubCard: true)
                    }

                    HStack(spacing: 10) {
                        Button { showFileImporter = true } label: {
                            Label("发送文件到电脑", systemImage: "square.and.arrow.up")
                                .font(.system(size: 14.5, weight: .bold))
                                .foregroundColor(NovaTheme.onAccentText(dark: dark))
                                .frame(maxWidth: .infinity, minHeight: 48)
                                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(NovaTheme.buttonGradient(dark: dark)))
                                .shadow(color: NovaTheme.accent(dark: dark).opacity(dark ? 0.30 : 0.20), radius: 10, x: 0, y: 3)
                                .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }
                        .buttonStyle(NovaSpringButtonStyle())
                        .disabled(targetHost == nil || isBusy)
                        .opacity(targetHost == nil || isBusy ? 0.48 : 1.0)

                        Button { Task { await refreshFiles() } } label: {
                            Label("刷新", systemImage: "arrow.clockwise")
                                .font(.system(size: 13.8, weight: .semibold))
                                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                .padding(.horizontal, 16)
                                .frame(minHeight: 48)
                                .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .liquidGlassCard(cornerRadius: 14, isSubCard: true)
                        }
                        .buttonStyle(NovaSpringButtonStyle())
                        .disabled(targetHost == nil || isBusy)
                        .opacity(targetHost == nil || isBusy ? 0.48 : 1.0)
                    }
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 22)

                // Card 2: 电脑共享文件
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Text("电脑共享文件")
                            .font(.system(size: 15.2, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
                        Spacer()
                        Text("\(sharedFiles.count)")
                            .font(.system(size: 11.5, weight: .bold, design: .monospaced))
                            .foregroundColor(NovaTheme.accent(dark: dark))
                            .padding(.horizontal, 8).padding(.vertical, 2.5)
                            .background(Capsule().fill(NovaTheme.accentSoft(dark: dark)))
                    }

                    if sharedFiles.isEmpty {
                        Text("电脑端暂无共享文件")
                            .font(.system(size: 12.5))
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 24)
                    } else {
                        ForEach(sharedFiles) { file in
                            HStack(spacing: 11) {
                                Image(systemName: fileSymbolName(for: file.name))
                                    .font(.system(size: 16.5, weight: .semibold))
                                    .foregroundColor(NovaTheme.accent(dark: dark))
                                    .frame(width: 38, height: 38)
                                    .background(RoundedRectangle(cornerRadius: 11, style: .continuous).fill(NovaTheme.accentSoft(dark: dark)))

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(file.name)
                                        .font(.system(size: 14, weight: .semibold))
                                        .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                        .lineLimit(1)
                                    Text("\(file.sizeText) · \(file.timestamp)")
                                        .font(.system(size: 11.2, design: .monospaced))
                                        .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                }
                                Spacer(minLength: 4)

                                Button("移除") {
                                    Task { await removeRemoteFile(file) }
                                }
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(NovaTheme.textSecondary(dark: dark))
                                .padding(.horizontal, 10).frame(minHeight: 34)
                                .background(RoundedRectangle(cornerRadius: 9, style: .continuous).fill(NovaTheme.pillBg(dark: dark)))
                                .disabled(isBusy)
                                .opacity(isBusy ? 0.45 : 1.0)

                                Button("下载") {
                                    Task { await download(file) }
                                }
                                .font(.system(size: 12, weight: .bold))
                                .foregroundColor(NovaTheme.onAccentText(dark: dark))
                                .padding(.horizontal, 12).frame(minHeight: 34)
                                .background(RoundedRectangle(cornerRadius: 9, style: .continuous).fill(NovaTheme.buttonGradient(dark: dark)))
                                .disabled(isBusy)
                                .opacity(isBusy ? 0.45 : 1.0)
                            }
                            .padding(.horizontal, 12).padding(.vertical, 10)
                            .liquidGlassCard(cornerRadius: 14, isSubCard: true)
                        }
                    }
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 22)

                // Card 3: 最近传输记录
                VStack(alignment: .leading, spacing: 8) {
                    Text("最近传输记录")
                        .font(.system(size: 15.2, weight: .bold))
                        .foregroundColor(NovaTheme.textPrimary(dark: dark))

                    if store.transferLogs.isEmpty {
                        Text("暂无本次会话传输记录")
                            .font(.system(size: 12))
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                            .padding(.vertical, 8)
                    } else {
                        ForEach(store.transferLogs) { log in
                            Text(log.text)
                                .font(.system(size: 11.5, design: .monospaced))
                                .foregroundColor(NovaTheme.textSecondary(dark: dark))
                        }
                    }
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 22)
            }
            .padding(.horizontal, 18)
            .padding(.top, 10)
            .novaTabScrollBottomPadding()
        }
        .novaSoftScrollEdges()
        .refreshable { await refreshFiles() }
        .task { await refreshFiles() }
        .fileImporter(isPresented: $showFileImporter, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
            if case .success(let urls) = result {
                Task { await upload(urls: urls) }
            }
        }
        .sheet(isPresented: Binding(get: { shareFileUrl != nil }, set: { if !$0 { shareFileUrl = nil } })) {
            if let url = shareFileUrl {
                ActivityShareSheet(activityItems: [url])
            }
        }
    }

    private func refreshFiles() async {
        guard let ep = targetHost else {
            statusText = "请先在「设备」页连接或发现一台在线电脑"
            return
        }
        isBusy = true
        defer { isBusy = false }
        do {
            sharedFiles = try await HostApiClient.listSharedFiles(from: ep, auth: ep.auth)
            statusText = "已同步 \(ep.displayTitle) 共享列表（\(sharedFiles.count) 个文件）"
        } catch {
            statusText = "拉取失败：\(error.localizedDescription)"
        }
    }

    private func removeRemoteFile(_ file: RemoteSharedFile) async {
        guard !isBusy, let ep = targetHost else { return }
        isBusy = true
        defer { isBusy = false }
        if await HostApiClient.removeSharedFile(from: ep, auth: ep.auth, fileId: file.id) {
            sharedFiles.removeAll { $0.id == file.id }
            store.appendTransferLog("已移除共享：\(file.name)")
        }
    }

    private func download(_ file: RemoteSharedFile) async {
        guard !isBusy, let ep = targetHost else { return }
        isBusy = true
        let activeId = UUID()
        activeTransferId = activeId
        transferTitle = "正在下载 \(file.name)"
        transferProgress = TransferProgressInfo(percent: 0, doneBytes: 0, totalBytes: file.size, bytesPerSec: 0)
        defer {
            if activeTransferId == activeId { activeTransferId = nil }
            isBusy = false
            transferProgress = nil
        }
        do {
            let localUrl = try await HostApiClient.downloadSharedFile(from: ep, auth: ep.auth, file: file) { info in
                Task { @MainActor in
                    if activeTransferId == activeId { transferProgress = info }
                }
            }
            statusText = "下载完成：\(file.name)"
            store.appendTransferLog("下载完成：\(file.name) (\(file.sizeText))")
            shareFileUrl = localUrl
        } catch {
            statusText = "下载失败：\(error.localizedDescription)"
        }
    }

    private func upload(urls: [URL]) async {
        guard !isBusy, let ep = targetHost else { return }
        isBusy = true
        let activeId = UUID()
        activeTransferId = activeId
        defer {
            if activeTransferId == activeId { activeTransferId = nil }
            isBusy = false
            transferProgress = nil
        }
        var okCount = 0
        for (idx, url) in urls.enumerated() {
            let accessed = url.startAccessingSecurityScopedResource()
            defer { if accessed { url.stopAccessingSecurityScopedResource() } }
            do {
                let attrs = try FileManager.default.attributesOfItem(atPath: url.path)
                let fSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0
                transferTitle = "正在上传 (\(idx + 1)/\(urls.count)) \(url.lastPathComponent)"
                transferProgress = TransferProgressInfo(percent: 0, doneBytes: 0, totalBytes: fSize, bytesPerSec: 0)
                try await HostApiClient.uploadFile(to: ep, auth: ep.auth, fileName: url.lastPathComponent, fileUrl: url, fileSize: fSize) { info in
                    Task { @MainActor in
                        if activeTransferId == activeId { transferProgress = info }
                    }
                }
                okCount += 1
                let szText = ByteCountFormatter.string(fromByteCount: fSize, countStyle: .file)
                store.appendTransferLog("上传完成：\(url.lastPathComponent) (\(szText))")
            } catch {
                statusText = "上传 \(url.lastPathComponent) 失败：\(error.localizedDescription)"
            }
        }
        if okCount > 0 {
            statusText = "已成功发送 \(okCount) 个文件至电脑接收目录！"
        }
    }

    private func fileSymbolName(for name: String) -> String {
        let ext = (name as NSString).pathExtension.lowercased()
        switch ext {
        case "png", "jpg", "jpeg", "heic", "webp", "gif": return "photo.fill"
        case "mp4", "mov", "mkv", "avi", "webm": return "film.fill"
        case "mp3", "wav", "flac", "aac", "m4a": return "waveform"
        case "zip", "rar", "7z", "tar", "gz": return "archivebox.fill"
        case "pdf": return "doc.richtext.fill"
        default: return "doc.fill"
        }
    }
}

private struct ActivityShareSheet: UIViewControllerRepresentable {
    let activityItems: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: activityItems, applicationActivities: nil)
    }
    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
