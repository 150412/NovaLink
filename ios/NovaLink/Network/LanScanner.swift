import Foundation
import Darwin

public struct LanScanResult {
    public let hosts: [HostEndpoint]
    public let localNetworkDenied: Bool
}

/// Privacy-Hardened Paired-Host LAN Probe for iOS (Zero Unsolicited LAN Scanning!):
/// - NEVER broadcasts UDP 47992 packets or sweeps /24 subnets for unknown PCs on the local Wi-Fi.
/// - ONLY checks LAN reachability for PCs that the user explicitly paired via QR code
///   or 9-digit Device ID + 6-digit pairing code (authenticated GET /api/v1/info?auth=...).
/// - Already-paired PCs on the same Wi-Fi still enjoy instant 1ms LAN UDP direct streaming!
public enum LanScanner {
    private static let queryValueAllowed: CharacterSet = {
        var cs = CharacterSet.urlQueryAllowed
        cs.remove(charactersIn: "+&=#;/?:@")
        return cs
    }()

    /// Checks LAN online status ONLY for explicitly paired hosts carrying a valid auth token/passcode.
    public static func probePairedHosts(savedHosts: [HostEndpoint], timeoutMs: Int = 1100) async -> LanScanResult {
        let candidates = savedHosts.filter { ep in
            let ip = ep.lanIp.trimmingCharacters(in: .whitespacesAndNewlines)
            let auth = ep.auth.trimmingCharacters(in: .whitespacesAndNewlines)
            return !ip.isEmpty && !ip.contains(":") && !auth.isEmpty
        }
        guard !candidates.isEmpty else {
            return LanScanResult(hosts: [], localNetworkDenied: false)
        }

        return await withCheckedContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async {
                let res = probePairedHostsSync(candidates: candidates, timeoutMs: timeoutMs)
                continuation.resume(returning: res)
            }
        }
    }

    private static func probePairedHostsSync(candidates: [HostEndpoint], timeoutMs: Int) -> LanScanResult {
        let group = DispatchGroup()
        let lock = NSLock()
        var found: [String: HostEndpoint] = [:]
        var permDeniedCount = 0

        let secTimeout = max(0.55, min(Double(timeoutMs) / 1000.0, 1.4))

        for saved in candidates {
            group.enter()
            DispatchQueue.global(qos: .userInitiated).async {
                defer { group.leave() }
                let (ep, denied) = probeSinglePairedHostSync(saved: saved, timeoutSec: secTimeout)
                lock.lock()
                if let ep = ep {
                    found[ep.stableKey] = ep
                } else if denied {
                    permDeniedCount += 1
                }
                lock.unlock()
            }
        }

        _ = group.wait(timeout: .now() + secTimeout + 0.35)
        lock.lock()
        let list = Array(found.values).sorted { $0.hostName.localizedCaseInsensitiveCompare($1.hostName) == .orderedAscending }
        let onWifi = !PosixUdpSocket.detectLocalLanInterfaces().isEmpty
        let localDenied = list.isEmpty && onWifi && permDeniedCount > 0 && checkLanUdpPermissionDenied(sampleIp: candidates[0].lanIp)
        lock.unlock()
        return LanScanResult(hosts: list, localNetworkDenied: localDenied)
    }

    /// Lightweight single-packet permission check against an already-paired host IP (never sweeps subnet).
    private static func checkLanUdpPermissionDenied(sampleIp: String) -> Bool {
        let cleanIp = sampleIp.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanIp.isEmpty, let primaryIf = PosixUdpSocket.detectLocalLanInterfaces().first else { return false }
        guard let sock = PosixUdpSocket(isIPv6: false, bindAddress: primaryIf.ipv4, port: 0, boundInterfaceIndex: primaryIf.interfaceIndex) else {
            return false
        }
        defer { sock.close() }
        let err = sock.sendWithErrno(Data([0]), to: UdpEndpoint(host: cleanIp, port: UInt16(AppConstants.defaultUdpPort), isIPv6: false))
        return err == EPERM || err == EHOSTUNREACH || err == EACCES
    }

    private static func probeSinglePairedHostSync(saved: HostEndpoint, timeoutSec: TimeInterval) -> (HostEndpoint?, Bool) {
        let ip = saved.lanIp.trimmingCharacters(in: .whitespacesAndNewlines)
        let auth = saved.auth.trimmingCharacters(in: .whitespacesAndNewlines)
        let port = saved.coordPort > 0 ? saved.coordPort : AppConstants.defaultCoordPort
        let encAuth = auth.addingPercentEncoding(withAllowedCharacters: Self.queryValueAllowed) ?? auth
        guard let url = URL(string: "http://\(ip):\(port)/api/v1/info?auth=\(encAuth)") else {
            return (nil, false)
        }

        let sem = DispatchSemaphore(value: 0)
        let stateLock = NSLock()
        var result: HostEndpoint? = nil
        var maybeDenied = false

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = timeoutSec
        cfg.timeoutIntervalForResource = timeoutSec
        let session = URLSession(configuration: cfg)
        let task = session.dataTask(with: url) { data, resp, err in
            defer { sem.signal() }
            if let nsErr = err as NSError? {
                if nsErr.domain == NSURLErrorDomain && (nsErr.code == NSURLErrorCannotConnectToHost || nsErr.code == NSURLErrorNetworkConnectionLost || nsErr.code == NSURLErrorNotConnectedToInternet) {
                    stateLock.lock()
                    maybeDenied = true
                    stateLock.unlock()
                }
                return
            }
            guard let http = resp as? HTTPURLResponse, http.statusCode == 200,
                  let data = data,
                  let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  (obj["ok"] as? Bool) == true else { return }

            // Verify responding host matches the paired deviceId if known (prevents DHCP IP-reuse mismatch!)
            let respDevId = ((obj["deviceId"] as? String) ?? "").filter(\.isNumber)
            let savedDevId = saved.deviceId.filter(\.isNumber)
            if !savedDevId.isEmpty && !respDevId.isEmpty && savedDevId != respDevId {
                return
            }

            var ep = saved
            let hostName = ((obj["hostName"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if !hostName.isEmpty { ep.hostName = hostName }
            if !respDevId.isEmpty { ep.deviceId = respDevId }
            ep.lanIp = ip
            let pubV6 = ((obj["publicIpv6"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if !pubV6.isEmpty { ep.publicIpv6 = pubV6 }
            ep.coordPort = (obj["coordPort"] as? Int) ?? port
            ep.udpPort = (obj["udpPort"] as? Int) ?? (saved.udpPort > 0 ? saved.udpPort : AppConstants.defaultUdpPort)
            ep.sunshineReady = (obj["sunshineReady"] as? Bool) ?? true
            ep.isP2p = false
            ep.isOnline = true
            ep.liveRouteTag = "局域网"
            stateLock.lock()
            result = ep
            stateLock.unlock()
        }
        task.resume()
        _ = sem.wait(timeout: .now() + timeoutSec + 0.15)
        session.invalidateAndCancel()
        stateLock.lock()
        let outRes = result
        let outDenied = maybeDenied
        stateLock.unlock()
        return (outRes, outDenied)
    }
}
