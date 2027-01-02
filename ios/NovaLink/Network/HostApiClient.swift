import Foundation
import UIKit

/// Local persistent custom cover image store matching Android's `cover_<stableKey>.jpg`.
public enum CoverImageStore {
    private static let memCache = NSCache<NSString, UIImage>()

    private static var coversDir: URL {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let dir = docs.appendingPathComponent("Covers", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private static func sanitizedKey(_ key: String) -> String {
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "_-"))
        return String(key.unicodeScalars.map { allowed.contains($0) ? Character($0) : "_" })
    }

    public static func loadCover(for stableKey: String) -> UIImage? {
        let key = sanitizedKey(stableKey) as NSString
        if let cached = memCache.object(forKey: key) { return cached }
        let specific = coversDir.appendingPathComponent("cover_\(sanitizedKey(stableKey)).jpg")
        if let data = try? Data(contentsOf: specific), let img = UIImage(data: data) {
            memCache.setObject(img, forKey: key)
            return img
        }
        let fallback = coversDir.appendingPathComponent("cover_default.jpg")
        if let data = try? Data(contentsOf: fallback), let img = UIImage(data: data) {
            memCache.setObject(img, forKey: key)
            return img
        }
        return nil
    }

    @discardableResult
    public static func saveCover(_ image: UIImage, for stableKey: String) -> Bool {
        let resized = downsample(image, maxDim: 1280)
        guard let jpg = resized.jpegData(compressionQuality: 0.88) else { return false }
        let sk = sanitizedKey(stableKey)
        let dst = coversDir.appendingPathComponent("cover_\(sk).jpg")
        do {
            try jpg.write(to: dst, options: .atomic)
            memCache.setObject(resized, forKey: sk as NSString)
            return true
        } catch {
            return false
        }
    }

    public static func removeCover(for stableKey: String) {
        let sk = sanitizedKey(stableKey)
        memCache.removeObject(forKey: sk as NSString)
        let dst = coversDir.appendingPathComponent("cover_\(sk).jpg")
        try? FileManager.default.removeItem(at: dst)
    }

    private static func downsample(_ image: UIImage, maxDim: CGFloat) -> UIImage {
        let w = image.size.width, h = image.size.height
        let longest = max(w, h)
        guard longest > maxDim else { return image }
        let ratio = maxDim / longest
        let target = CGSize(width: round(w * ratio), height: round(h * ratio))
        let renderer = UIGraphicsImageRenderer(size: target)
        return renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: target))
        }
    }
}

public struct TransferProgressInfo {
    public let percent: Int
    public let doneBytes: Int64
    public let totalBytes: Int64
    public let bytesPerSec: Double

    public var detailText: String {
        let doneStr = ByteCountFormatter.string(fromByteCount: doneBytes, countStyle: .file)
        let totStr = totalBytes > 0 ? ByteCountFormatter.string(fromByteCount: totalBytes, countStyle: .file) : "未知"
        let speedMb = bytesPerSec / (1024.0 * 1024.0)
        let speedStr = speedMb >= 1.0 ? String(format: "%.1f MB/s", speedMb) : String(format: "%.0f KB/s", bytesPerSec / 1024.0)
        return "\(percent)% · \(doneStr) / \(totStr) · \(speedStr)"
    }
}

/// HTTP & Wake-on-LAN API client for NovaLink PC PairingCoordinatorService (port 47991).
public enum HostApiClient {
    private static let queryValueAllowed: CharacterSet = {
        var cs = CharacterSet.urlQueryAllowed
        cs.remove(charactersIn: "+&=#;/?:@")
        return cs
    }()

    private static func qEsc(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: queryValueAllowed) ?? ""
    }

    private static let session: URLSession = {
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 8
        cfg.timeoutIntervalForResource = 120
        return URLSession(configuration: cfg)
    }()

    public static func clientDeviceId() -> String {
        let key = "novalink_ios_device_uuid"
        if let existing = UserDefaults.standard.string(forKey: key), !existing.isEmpty {
            return existing
        }
        let created = "ios_" + UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(12).lowercased()
        UserDefaults.standard.set(created, forKey: key)
        return created
    }

    private static let nameLock = NSLock()
    private static var cachedDeviceName: String = "iPhone"

    @MainActor
    public static func captureDeviceName() {
        let name = UIDevice.current.name
        nameLock.lock()
        cachedDeviceName = name.isEmpty ? "iPhone" : name
        nameLock.unlock()
    }

    public static func clientDeviceName() -> String {
        nameLock.lock()
        let v = cachedDeviceName
        nameLock.unlock()
        return v
    }

    private static func formatUrlHost(_ host: String) -> String {
        let h = host.trimmingCharacters(in: CharacterSet(charactersIn: " []\r\n\t"))
        if h.contains(":") { return "[\(h)]" }
        return h
    }

    public static func baseUrl(for ep: HostEndpoint) -> String? {
        let h = ep.preferredHttpHost
        guard !h.isEmpty else { return nil }
        let port = ep.coordPort > 0 ? ep.coordPort : AppConstants.defaultCoordPort
        return "http://\(formatUrlHost(h)):\(port)"
    }

    // MARK: - Device Presence Heartbeat

    public static func sendHeartbeat(to ep: HostEndpoint, auth: String) async {
        guard let base = baseUrl(for: ep), let url = URL(string: "\(base)/api/v1/devices/heartbeat") else { return }
        let body: [String: Any] = [
            "deviceId": clientDeviceId(),
            "name": clientDeviceName(),
            "os": AppConstants.osName,
            "version": AppConstants.appVersion,
            "auth": auth.isEmpty ? ep.auth : auth
        ]
        guard let json = try? JSONSerialization.data(withJSONObject: body) else { return }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = json
        _ = try? await session.data(for: req)
    }

    // MARK: - Generic JSON GET / POST Helpers (LAN HTTP Fallback for Stream RPCs)

    private static func pathWithAuthQuery(_ path: String, auth: String) -> String {
        guard !auth.isEmpty else { return path }
        let lower = path.lowercased()
        if lower.contains("?auth=") || lower.contains("&auth=") { return path }
        let sep = path.contains("?") ? "&" : "?"
        return "\(path)\(sep)auth=\(qEsc(auth))"
    }

    public static func getJson(to ep: HostEndpoint, path: String, auth: String = "", timeoutSec: TimeInterval = 5.0) async -> (status: Int, data: Data)? {
        guard let base = baseUrl(for: ep) else { return nil }
        let effectiveAuth = auth.isEmpty ? ep.auth : auth
        let fullPath = pathWithAuthQuery(path, auth: effectiveAuth)
        guard let url = URL(string: "\(base)\(fullPath)") else { return nil }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.timeoutInterval = timeoutSec
        if !effectiveAuth.isEmpty {
            req.setValue(effectiveAuth, forHTTPHeaderField: "X-MoonShine-Auth")
        }
        do {
            let (data, resp) = try await session.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            return (code, data)
        } catch {
            return nil
        }
    }

    public static func postJson(to ep: HostEndpoint, path: String, body: [String: Any], auth: String = "", timeoutSec: TimeInterval = 5.0) async -> (status: Int, data: Data)? {
        guard let base = baseUrl(for: ep) else { return nil }
        let bodyAuth = (body["auth"] as? String) ?? ""
        let effectiveAuth = !auth.isEmpty ? auth : (!bodyAuth.isEmpty ? bodyAuth : ep.auth)
        let fullPath = pathWithAuthQuery(path, auth: effectiveAuth)
        guard let url = URL(string: "\(base)\(fullPath)") else { return nil }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = timeoutSec
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        if !effectiveAuth.isEmpty {
            req.setValue(effectiveAuth, forHTTPHeaderField: "X-MoonShine-Auth")
        }
        req.httpBody = try? JSONSerialization.data(withJSONObject: body)
        do {
            let (data, resp) = try await session.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            return (code, data)
        } catch {
            return nil
        }
    }

    // MARK: - Screen Wall Single Frame (also used for Remote Screenshot to Photos)

    public static func fetchScreenWallFrame(from ep: HostEndpoint, auth: String, quality: String = "ultra") async -> UIImage? {
        guard let base = baseUrl(for: ep) else { return nil }
        let effectiveAuth = qEsc(auth.isEmpty ? ep.auth : auth)
        guard let url = URL(string: "\(base)/api/v1/screen-wall/frame?quality=\(quality)&auth=\(effectiveAuth)") else { return nil }
        do {
            let (data, resp) = try await session.data(from: url)
            if let http = resp as? HTTPURLResponse, http.statusCode == 200 {
                return UIImage(data: data)
            }
        } catch {}
        return nil
    }

    // MARK: - Remote Actions (lock / sleep / reboot / shutdown / mute / unmute / privacy_on / privacy_off / cad)

    public static func sendRemoteAction(to ep: HostEndpoint, auth: String, action: String) async -> (ok: Bool, message: String) {
        let body: [String: Any] = [
            "action": action,
            "auth": auth.isEmpty ? ep.auth : auth
        ]
        guard let res = await postJson(to: ep, path: "/api/v1/remote-action", body: body, timeoutSec: 4.5) else {
            return (false, "主机地址不可达")
        }
        if let obj = try? JSONSerialization.jsonObject(with: res.data) as? [String: Any] {
            let ok = (obj["ok"] as? Bool) ?? (res.status == 200)
            let msg = (obj["message"] as? String) ?? (obj["error"] as? String) ?? (ok ? "指令已发送" : "请求失败(\(res.status))")
            return (ok, msg)
        }
        return (res.status == 200, res.status == 200 ? "指令已发送" : "HTTP \(res.status)")
    }

    // MARK: - Quick Launch Apps

    public static func fetchQuickLaunchApps(from ep: HostEndpoint, auth: String) async -> [QuickLaunchApp] {
        guard let base = baseUrl(for: ep) else { return [] }
        let a = qEsc(auth.isEmpty ? ep.auth : auth)
        guard let url = URL(string: "\(base)/api/v1/quicklaunch/list?auth=\(a)") else { return [] }
        do {
            let (data, _) = try await session.data(from: url)
            guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let arr = obj["apps"] as? [[String: Any]] else { return [] }
            return arr.compactMap { item in
                guard let id = item["id"] as? String, let name = item["name"] as? String else { return nil }
                return QuickLaunchApp(id: id, name: name, iconEmoji: (item["iconEmoji"] as? String) ?? "🚀")
            }
        } catch { return [] }
    }

    public static func runQuickLaunchApp(on ep: HostEndpoint, auth: String, appId: String) async -> Bool {
        guard let res = await postJson(to: ep, path: "/api/v1/quicklaunch/run", body: ["id": appId, "auth": auth.isEmpty ? ep.auth : auth], timeoutSec: 4.0) else {
            return false
        }
        return res.status == 200
    }

    // MARK: - Remote PowerShell Terminal

    public static func execRemoteCommand(on ep: HostEndpoint, auth: String, command: String) async -> String {
        guard let res = await postJson(to: ep, path: "/api/v1/terminal/exec", body: ["command": command, "auth": auth.isEmpty ? ep.auth : auth], timeoutSec: 12.0) else {
            return "无法连接主机 HTTP 坐标服务"
        }
        if let obj = try? JSONSerialization.jsonObject(with: res.data) as? [String: Any] {
            if (obj["ok"] as? Bool) == true {
                let out = (obj["stdout"] as? String) ?? ""
                let err = (obj["stderr"] as? String) ?? ""
                let combined = (out + "\n" + err).trimmingCharacters(in: .whitespacesAndNewlines)
                return combined.isEmpty ? "(执行完成，无输出)" : combined
            }
            return (obj["error"] as? String) ?? "执行失败"
        }
        return "响应解析失败"
    }

    // MARK: - Bidirectional File Transfer (with Live Progress & Remove)

    public static func listSharedFiles(from ep: HostEndpoint, auth: String) async throws -> [RemoteSharedFile] {
        guard let base = baseUrl(for: ep) else { throw URLError(.badURL) }
        let a = qEsc(auth.isEmpty ? ep.auth : auth)
        guard let url = URL(string: "\(base)/api/v1/files/list?auth=\(a)") else { throw URLError(.badURL) }
        let (data, resp) = try await session.data(from: url)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw NSError(domain: "NovaLink", code: code, userInfo: [NSLocalizedDescriptionKey: "HTTP \(code)"])
        }
        if (obj["ok"] as? Bool) != true {
            let err = (obj["error"] as? String) ?? "访问被拒绝 (HTTP \(code))"
            throw NSError(domain: "NovaLink", code: code, userInfo: [NSLocalizedDescriptionKey: err])
        }
        let arr = (obj["files"] as? [[String: Any]]) ?? []
        return arr.compactMap { f in
            guard let id = f["id"] as? String, let name = f["name"] as? String else { return nil }
            let size = (f["size"] as? NSNumber)?.int64Value ?? 0
            let sizeText = (f["sizeText"] as? String) ?? ByteCountFormatter.string(fromByteCount: size, countStyle: .file)
            let ts = (f["timestamp"] as? String) ?? ""
            return RemoteSharedFile(id: id, name: name, size: size, sizeText: sizeText, timestamp: ts)
        }
    }

    public static func removeSharedFile(from ep: HostEndpoint, auth: String, fileId: String) async -> Bool {
        guard let base = baseUrl(for: ep) else { return false }
        let a = qEsc(auth.isEmpty ? ep.auth : auth)
        let fid = qEsc(fileId)
        guard let url = URL(string: "\(base)/api/v1/files/remove?id=\(fid)&auth=\(a)") else { return false }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        do {
            let (_, resp) = try await session.data(for: req)
            return (resp as? HTTPURLResponse)?.statusCode == 200
        } catch { return false }
    }

    public static func downloadSharedFile(
        from ep: HostEndpoint,
        auth: String,
        file: RemoteSharedFile,
        onProgress: @escaping @Sendable (TransferProgressInfo) -> Void
    ) async throws -> URL {
        guard let base = baseUrl(for: ep) else { throw URLError(.badURL) }
        let a = qEsc(auth.isEmpty ? ep.auth : auth)
        let safeId = file.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? file.id
        guard let url = URL(string: "\(base)/api/v1/files/download/\(safeId)?auth=\(a)") else { throw URLError(.badURL) }

        let delegate = ProgressTransferDelegate(totalHint: file.size, onProgress: onProgress)
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 12
        cfg.timeoutIntervalForResource = 600
        let dlSession = URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)
        defer { dlSession.finishTasksAndInvalidate() }

        let (tmpUrl, resp) = try await dlSession.download(from: url)
        if let http = resp as? HTTPURLResponse, http.statusCode != 200 {
            throw NSError(domain: "NovaLink", code: http.statusCode, userInfo: [NSLocalizedDescriptionKey: "下载失败 HTTP \(http.statusCode)"])
        }
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let dstDir = docs.appendingPathComponent("Downloads", isDirectory: true)
        try? FileManager.default.createDirectory(at: dstDir, withIntermediateDirectories: true)
        let rawName = (file.name as NSString).lastPathComponent
        let cleanName = rawName.isEmpty || rawName == "." || rawName == ".." ? "download.bin" : rawName
        let dst = dstDir.appendingPathComponent(cleanName)
        try? FileManager.default.removeItem(at: dst)
        try FileManager.default.moveItem(at: tmpUrl, to: dst)
        return dst
    }

    public static func uploadFile(
        to ep: HostEndpoint,
        auth: String,
        fileName: String,
        fileUrl: URL,
        fileSize: Int64,
        onProgress: @escaping @Sendable (TransferProgressInfo) -> Void
    ) async throws {
        guard let base = baseUrl(for: ep) else { throw URLError(.badURL) }
        let a = qEsc(auth.isEmpty ? ep.auth : auth)
        let n = qEsc(fileName).isEmpty ? "upload.bin" : qEsc(fileName)
        let p = qEsc(clientDeviceName()).isEmpty ? "iPhone" : qEsc(clientDeviceName())
        guard let url = URL(string: "\(base)/api/v1/files/upload?name=\(n)&peer=\(p)&auth=\(a)") else { throw URLError(.badURL) }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")

        let delegate = ProgressTransferDelegate(totalHint: fileSize, onProgress: onProgress)
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 15
        cfg.timeoutIntervalForResource = 600
        let upSession = URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)
        defer { upSession.finishTasksAndInvalidate() }

        let (data, resp) = try await upSession.upload(for: req, fromFile: fileUrl)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code != 200 {
            let err = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String
            throw NSError(domain: "NovaLink", code: code, userInfo: [NSLocalizedDescriptionKey: err ?? "上传失败 HTTP \(code)"])
        }
    }

    // MARK: - Wake-on-LAN (Magic Packet UDP 9 & 7)

    public static func sendWakeOnLan(macAddress: String) -> Bool {
        let hex = macAddress.filter { $0.isHexDigit }
        guard hex.count == 12 else { return false }
        var macBytes: [UInt8] = []
        var idx = hex.startIndex
        for _ in 0..<6 {
            let next = hex.index(idx, offsetBy: 2)
            guard let b = UInt8(hex[idx..<next], radix: 16) else { return false }
            macBytes.append(b)
            idx = next
        }
        var pkt = Data(repeating: 0xFF, count: 6)
        for _ in 0..<16 { pkt.append(contentsOf: macBytes) }
        guard let sock = PosixUdpSocket(isIPv6: false, bindAddress: nil, port: 0, enableBroadcast: true) else { return false }
        defer { sock.close() }
        for bcast in PosixUdpSocket.detectLocalBroadcastAddresses() {
            sock.send(pkt, to: UdpEndpoint(host: bcast, port: 9, isIPv6: false))
            sock.send(pkt, to: UdpEndpoint(host: bcast, port: 7, isIPv6: false))
        }
        return true
    }
}

private final class ProgressTransferDelegate: NSObject, URLSessionTaskDelegate, URLSessionDownloadDelegate {
    private let startTime = Date()
    private let totalHint: Int64
    private let onProgress: @Sendable (TransferProgressInfo) -> Void
    private var lastEmit = Date.distantPast

    init(totalHint: Int64, onProgress: @escaping @Sendable (TransferProgressInfo) -> Void) {
        self.totalHint = totalHint
        self.onProgress = onProgress
    }

    private func emit(done: Int64, total: Int64) {
        let now = Date()
        guard now.timeIntervalSince(lastEmit) >= 0.14 || (total > 0 && done >= total) else { return }
        lastEmit = now
        let effTotal = total > 0 ? total : totalHint
        let pct = effTotal > 0 ? min(100, Int((done * 100) / effTotal)) : 0
        let elapsed = max(0.05, now.timeIntervalSince(startTime))
        let bps = Double(done) / elapsed
        onProgress(TransferProgressInfo(percent: pct, doneBytes: done, totalBytes: effTotal, bytesPerSec: bps))
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64, totalBytesSent: Int64, totalBytesExpectedToSend: Int64) {
        emit(done: totalBytesSent, total: totalBytesExpectedToSend)
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64, totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        emit(done: totalBytesWritten, total: totalBytesExpectedToWrite)
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {}
}
