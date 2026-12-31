import SwiftUI
import UniformTypeIdentifiers

/// 1:1 SwiftUI port of Android Tab 3 (跨端文件):
/// Target PC selector, Live Transfer Progress Card (% · done / total · MB/s),
/// Multi-file upload, Shared Files list with Emoji badges + Remove + Download, and Session Transfer Log.
public struct FileTransferTabView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.colorScheme) private var scheme

    @State private var sharedFiles: [RemoteSharedFile] = []
    @State private var statusText: String = "不限速批量互传 · 下载保存在「文件」App 或系统分享"
    @State private var isBusy: Bool = false
    @State private var transferTitle: String = ""
    @State private var transferProgress: TransferProgressInfo? = nil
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
            VStack(alignment: .leading, spacing: 12) {
                EditorialHeaderView(title: "文件")
                    .padding(.top, 4)

                // Card 1: 高速文件互传
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Text("高速文件互传")
                            .font(.system(size: 15.2, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: dark))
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
                                    .foregroundColor(NovaTheme.eyebrow(dark: dark))
                                    .padding(.horizontal, 12).padding(.vertical, 6.5)
                                    .contentShape(Capsule())
                                    .liquidGlassCapsule(interactive: true, tint: NovaTheme.accent(dark: dark).opacity(0.16))
                            }
                        }
                    }

                    Text(targetHost != nil ? "目标电脑：\(targetHost!.displayTitle) (\(targetHost!.preferredHttpHost))" : "目标电脑：未连接")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(NovaTheme.textPrimary(dark: dark))
                    Text(statusText)
                        .font(.system(size: 11.5))
                        .foregroundColor(NovaTheme.textSecondary(dark: dark))

                    // Live Transfer Progress Card
                    if let prog = transferProgress {
                        VStack(alignment: .leading, spacing: 6) {
                            Text(transferTitle)
                                .font(.system(size: 12.5, weight: .bold))
                                .foregroundColor(NovaTheme.textPrimary(dark: dark))
                                .lineLimit(1)
                            ProgressView(value: Double(prog.percent), total: 100.0)
                                .tint(NovaTheme.accent(dark: dark))
                            Text(prog.detailText)
                                .font(.system(size: 11))
                                .foregroundColor(NovaTheme.textSecondary(dark: dark))
                        }
                        .padding(.horizontal, 12).padding(.vertical, 10)
                        .liquidGlassCard(cornerRadius: 14, isSubCard: true)
                    }

                    HStack(spacing: 10) {
                        Button { showFileImporter = true } label: {
                            Label("发送文件", systemImage: "square.and.arrow.up")
                                .font(.system(size: 14.5, weight: .semibold))
                                .foregroundColor(.white)
                                .frame(maxWidth: .infinity, minHeight: 46)
                                .background(RoundedRectangle(cornerRadius: 13, style: .continuous).fill(Color(uiColor: .systemBlue)))
                                .contentShape(RoundedRectangle(cornerRadius: 13, style: .continuous))
                        }
                        .buttonStyle(NovaSpringButtonStyle())
                        .disabled(targetHost == nil || isBusy)
                        .opacity(targetHost == nil || isBusy ? 0.50 : 1.0)

                        Button { Task { await refreshFiles() } } label: {
                            Label("刷新", systemImage: "arrow.clockwise")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundColor(Color(uiColor: .label))
                                .padding(.horizontal, 16)
                                .frame(minHeight: 46)
                                .contentShape(RoundedRectangle(cornerRadius: 13, style: .continuous))
                                .liquidGlassCard(cornerRadius: 13, isSubCard: true)
                        }
                        .buttonStyle(NovaSpringButtonStyle())
                        .disabled(targetHost == nil || isBusy)
                        .opacity(targetHost == nil || isBusy ? 0.50 : 1.0)
                    }
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 20)

                // Card 2: 电脑共享文件
                VStack(alignment: .leading, spacing: 8) {
                    Text("电脑共享文件（\(sharedFiles.count)）")
                        .font(.system(size: 15.2, weight: .bold))
                        .foregroundColor(NovaTheme.textPrimary(dark: dark))

                    if sharedFiles.isEmpty {
                        Text("电脑端暂无共享文件")
                            .font(.system(size: 12.5))
                            .foregroundColor(NovaTheme.textSecondary(dark: dark))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 22)
                    } else {
                        ForEach(sharedFiles) { file in
                            HStack(spacing: 11) {
                                Image(systemName: fileSymbolName(for: file.name))
                                    .font(.system(size: 17, weight: .medium))
                                    .foregroundColor(Color(uiColor: .systemBlue))
                                    .frame(width: 38, height: 38)
                                    .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(NovaTheme.accentSoft(dark: dark)))

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(file.name)
                                        .font(.system(size: 14.5, weight: .semibold))
                                        .foregroundColor(Color(uiColor: .label))
                                        .lineLimit(1)
                                    Text("\(file.sizeText) · \(file.timestamp)")
                                        .font(.system(size: 12).monospacedDigit())
                                        .foregroundColor(Color(uiColor: .secondaryLabel))
                                }
                                Spacer(minLength: 4)

                                Button("移除") {
                                    Task { await removeRemoteFile(file) }
                                }
                                .font(.system(size: 12.5, weight: .medium))
                                .foregroundColor(Color(uiColor: .secondaryLabel))
                                .padding(.horizontal, 10).frame(minHeight: 34)
                                .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(Color(uiColor: .tertiarySystemFill)))

                                Button("下载") {
                                    Task { await download(file) }
                                }
                                .font(.system(size: 12.5, weight: .semibold))
                                .foregroundColor(.white)
                                .padding(.horizontal, 12).frame(minHeight: 34)
                                .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(Color(uiColor: .systemBlue)))
                            }
                            .padding(.horizontal, 12).padding(.vertical, 10)
                            .liquidGlassCard(cornerRadius: 12, isSubCard: true)
                        }
                    }
                }
                .padding(16)
                .liquidGlassCard(cornerRadius: 20)

                // Card 3: 最近传输记录
                VStack(alignment: .leading, spacing: 6) {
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
                .liquidGlassCard(cornerRadius: 20)
            }
            .padding(.horizontal, 18)
            .padding(.top, 12)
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
        guard let ep = targetHost else { return }
        if await HostApiClient.removeSharedFile(from: ep, auth: ep.auth, fileId: file.id) {
            sharedFiles.removeAll { $0.id == file.id }
            store.appendTransferLog("已移除共享：\(file.name)")
        }
    }

    private func download(_ file: RemoteSharedFile) async {
        guard let ep = targetHost else { return }
        isBusy = true
        transferTitle = "正在下载 \(file.name)"
        transferProgress = TransferProgressInfo(percent: 0, doneBytes: 0, totalBytes: file.size, bytesPerSec: 0)
        defer { isBusy = false; transferProgress = nil }
        do {
            let localUrl = try await HostApiClient.downloadSharedFile(from: ep, auth: ep.auth, file: file) { info in
                Task { @MainActor in transferProgress = info }
            }
            statusText = "下载完成：\(file.name)"
            store.appendTransferLog("下载完成：\(file.name) (\(file.sizeText))")
            shareFileUrl = localUrl
        } catch {
            statusText = "下载失败：\(error.localizedDescription)"
        }
    }

    private func upload(urls: [URL]) async {
        guard let ep = targetHost else { return }
        isBusy = true
        defer { isBusy = false; transferProgress = nil }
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
                    Task { @MainActor in transferProgress = info }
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
        case "mp4", "mov", "mkv", "avi": return "film.fill"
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
