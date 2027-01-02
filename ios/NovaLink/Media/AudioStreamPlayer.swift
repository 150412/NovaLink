import Foundation
import AVFoundation

/// Ultra-low-latency 48kHz stereo PCM audio engine for iOS.
/// Supports both NovaLink Hi-Fi lossless PCM (0x01 header) and 4:1 IMA-ADPCM blocks.
public final class AudioStreamPlayer {
    private let engine = AVAudioEngine()
    private let playerNode = AVAudioPlayerNode()
    private let format: AVAudioFormat
    private let audioQueue = DispatchQueue(label: "com.novalink.audio", qos: .userInteractive)
    private let lock = NSLock()
    private var running = false
    private var nodeAttached = false
    private var sessionConfigured = false
    private var pendingBuffers = 0
    private var generation: UInt64 = 0
    private var lastAudioSeq: Int64 = -1
    private var observersRegistered = false
    private var observerTokens: [NSObjectProtocol] = []

    public init() {
        self.format = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 48_000, channels: 2, interleaved: false)!
    }

    deinit {
        for tok in observerTokens {
            NotificationCenter.default.removeObserver(tok)
        }
        observerTokens.removeAll()
    }

    private func registerObserversIfNeeded() {
        guard !observersRegistered else { return }
        observersRegistered = true
        let nc = NotificationCenter.default
        let t1 = nc.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: nil) { [weak self] note in
            guard let self = self else { return }
            guard let info = note.userInfo,
                  let typeVal = info[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: typeVal),
                  type == .ended else { return }
            self.restartIfRunning()
        }
        let t2 = nc.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: nil) { [weak self] _ in
            self?.restartIfRunning()
        }
        observerTokens = [t1, t2]
    }

    private func restartIfRunning() {
        audioQueue.async { [weak self] in
            guard let self = self else { return }
            self.lock.lock()
            let wantRun = self.running
            self.pendingBuffers = 0
            self.generation &+= 1
            self.lock.unlock()
            guard wantRun else { return }
            try? AVAudioSession.sharedInstance().setActive(true)
            if self.nodeAttached { self.playerNode.stop() }
            if self.engine.isRunning { self.engine.stop() }
            try? self.engine.start()
            if self.nodeAttached && !self.playerNode.isPlaying { self.playerNode.play() }
        }
    }

    public func start() {
        lock.lock()
        if running {
            lock.unlock()
            return
        }
        running = true
        lastAudioSeq = -1
        lock.unlock()

        audioQueue.async { [weak self] in
            guard let self = self else { return }
            self.lock.lock()
            let wantRun = self.running
            self.lock.unlock()
            guard wantRun else { return }

            do {
                self.registerObserversIfNeeded()
                if !self.sessionConfigured {
                    let session = AVAudioSession.sharedInstance()
                    try session.setCategory(.playback, mode: .default, options: [.mixWithOthers])
                    try session.setPreferredSampleRate(48_000)
                    try session.setPreferredIOBufferDuration(0.005)
                    self.sessionConfigured = true
                }
                try AVAudioSession.sharedInstance().setActive(true)

                if !self.nodeAttached {
                    self.engine.attach(self.playerNode)
                    self.engine.connect(self.playerNode, to: self.engine.mainMixerNode, format: self.format)
                    self.nodeAttached = true
                }
                if !self.engine.isRunning {
                    try self.engine.start()
                }
                if !self.playerNode.isPlaying {
                    self.playerNode.play()
                }
            } catch {
                self.lock.lock()
                self.running = false
                self.lock.unlock()
            }
        }
    }

    public func enqueueAudioPayload(_ payload: Data, seq: UInt32? = nil) {
        guard payload.count >= 5 else { return }
        lock.lock()
        let isLive = running
        let queued = pendingBuffers
        if let s = seq {
            let s64 = Int64(s)
            if lastAudioSeq >= 0 && s64 <= lastAudioSeq && (lastAudioSeq - s64) < 50_000 {
                lock.unlock()
                return
            }
            lastAudioSeq = s64
        }
        lock.unlock()
        guard isLive, queued < 10 else { return }

        let pcmInt16: [Int16]
        if payload[payload.startIndex] == 0x01 {
            // Hi-Fi 48kHz 16-bit LE stereo lossless PCM
            let raw = payload.dropFirst()
            let sampleCount = raw.count / 2
            guard sampleCount >= 2 else { return }
            var arr = [Int16](repeating: 0, count: sampleCount)
            raw.withUnsafeBytes { ptr in
                guard let base = ptr.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return }
                for i in 0..<sampleCount {
                    let lo = UInt16(base[i * 2])
                    let hi = UInt16(base[i * 2 + 1])
                    arr[i] = Int16(bitPattern: lo | (hi << 8))
                }
            }
            pcmInt16 = arr
        } else {
            pcmInt16 = ImaAdpcmCodec.decodeStereoBlock(payload)
        }

        let frames = pcmInt16.count / 2
        guard frames > 0, let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(frames)) else { return }
        buffer.frameLength = AVAudioFrameCount(frames)
        guard let chL = buffer.floatChannelData?[0], let chR = buffer.floatChannelData?[1] else { return }

        let scale: Float = 1.0 / 32768.0
        for i in 0..<frames {
            chL[i] = Float(pcmInt16[i * 2]) * scale
            chR[i] = Float(pcmInt16[i * 2 + 1]) * scale
        }

        audioQueue.async { [weak self] in
            guard let self = self else { return }
            self.lock.lock()
            guard self.running, self.nodeAttached, self.engine.isRunning else {
                self.lock.unlock()
                return
            }
            self.pendingBuffers += 1
            let myGen = self.generation
            self.lock.unlock()

            self.playerNode.scheduleBuffer(buffer) { [weak self] in
                guard let self = self else { return }
                self.lock.lock()
                if self.generation == myGen {
                    self.pendingBuffers = max(0, self.pendingBuffers - 1)
                }
                self.lock.unlock()
            }
        }
    }

    public func stop(deactivateSession: Bool = false) {
        lock.lock()
        let wasRunning = running
        running = false
        pendingBuffers = 0
        generation &+= 1
        lock.unlock()
        guard wasRunning || deactivateSession else { return }

        audioQueue.async { [weak self] in
            guard let self = self else { return }
            if wasRunning {
                if self.nodeAttached {
                    self.playerNode.stop()
                }
                if self.engine.isRunning {
                    self.engine.stop()
                }
            }
            if deactivateSession {
                self.lock.lock()
                let stillStopped = !self.running
                self.lock.unlock()
                if stillStopped {
                    try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
                }
            }
        }
    }
}
