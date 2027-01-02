import Foundation
import CryptoKit

public struct WanHostStatus {
    public let deviceId: String
    public let hostName: String
    public let lanIp: String
    public let publicIpv6: String
    public let udpPort: Int
    public let locked: Bool
    public let rttMs: Int
    public let lastSeenMs: Int64
}

/// Monitors retained MQTT online presence + live ping/pong for saved remote PCs (zero video wakeup).
public final class WanPresenceMonitor {
    private let lock = NSLock()
    private var signaling: MqttSignalingClient?
    private var topicToDevId: [String: String] = [:]
    private var devKeys: [String: SymmetricKey] = [:]
    private var statuses: [String: WanHostStatus] = [:]
    private let clientId = "iosp-\(Int.random(in: 100000...999999))"
    private var onChange: (([String: WanHostStatus]) -> Void)?

    public func start(hosts: [HostEndpoint], onChange: @escaping ([String: WanHostStatus]) -> Void) {
        stop()
        let ids = hosts.map { $0.deviceId.filter(\.isNumber) }.filter { $0.count == 9 }
        let idSet = Set(ids)
        guard !ids.isEmpty else {
            lock.lock()
            statuses.removeAll()
            lock.unlock()
            DispatchQueue.main.async {
                onChange([:])
            }
            return
        }

        lock.lock()
        self.onChange = onChange
        topicToDevId.removeAll()
        devKeys.removeAll()
        statuses = statuses.filter { idSet.contains($0.key) }
        for id in ids {
            let t = SignalingCrypto.deriveDeviceTopic(id)
            topicToDevId["\(t)/presence"] = id
            topicToDevId["\(t)/pong/\(clientId)"] = id
            devKeys[id] = SignalingCrypto.deriveDeviceKey(id)
        }
        let subTopics = Array(topicToDevId.keys)
        lock.unlock()

        let sig = MqttSignalingClient(clientIdPrefix: "ms7pr-\(clientId)", callback: { [weak self] topic, payload in
            self?.handleMessage(topic: topic, payload: payload)
        }, onConnected: { [weak self] in
            self?.sendPings(deviceIds: ids)
        })
        for t in subTopics { sig.addSubscription(t) }
        lock.lock()
        self.signaling = sig
        lock.unlock()
        sig.start()
    }

    public func stop() {
        lock.lock()
        let sig = signaling
        signaling = nil
        onChange = nil
        lock.unlock()
        sig?.close()
    }

    private func sendPings(deviceIds: [String]) {
        lock.lock()
        let sig = signaling
        let keys = devKeys
        lock.unlock()
        guard let sig = sig else { return }

        let now = UltraLinkProtocol.nowEpochMs()
        for id in deviceIds {
            guard let key = keys[id] else { continue }
            let topic = SignalingCrypto.deriveDeviceTopic(id)
            let pingObj: [String: Any] = ["clientId": clientId, "ts": now]
            if let data = try? JSONSerialization.data(withJSONObject: pingObj),
               let str = String(data: data, encoding: .utf8),
               let enc = SignalingCrypto.encryptBase64(key: key, plaintextJson: str) {
                sig.publish(topic: "\(topic)/ping", payload: enc, retain: false)
            }
        }
    }

    private func handleMessage(topic: String, payload: String) {
        lock.lock()
        guard let devId = topicToDevId[topic], let key = devKeys[devId] else {
            lock.unlock()
            return
        }
        lock.unlock()

        guard let plain = SignalingCrypto.decryptBase64(key: key, base64Payload: payload),
              let data = plain.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }

        let st = (obj["st"] as? String) ?? ""
        let ts = (obj["ts"] as? Int64) ?? Int64((obj["ts"] as? NSNumber)?.int64Value ?? 0)
        let now = UltraLinkProtocol.nowEpochMs()

        let pingTs = Int64((obj["pingTs"] as? NSNumber)?.int64Value ?? 0)
        let freshPong = pingTs > 0 && abs(now - pingTs) < 30_000
        lock.lock()
        if st == "online" && (freshPong || ts == 0 || (now - ts) < 120_000) {
            let rtt = pingTs > 0 ? max(1, min(999, Int(now - pingTs))) : -1
            statuses[devId] = WanHostStatus(
                deviceId: devId,
                hostName: (obj["hostName"] as? String) ?? "",
                lanIp: (obj["lanIp"] as? String) ?? "",
                publicIpv6: (obj["ipv6"] as? String) ?? "",
                udpPort: (obj["udpPort"] as? Int) ?? AppConstants.defaultUdpPort,
                locked: (obj["locked"] as? Bool) ?? false,
                rttMs: rtt,
                lastSeenMs: now
            )
        } else {
            statuses.removeValue(forKey: devId)
        }
        let snapshot = statuses
        let cb = onChange
        lock.unlock()

        DispatchQueue.main.async {
            cb?(snapshot)
        }
    }
}
