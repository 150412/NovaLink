import Foundation
import AVFoundation
import CoreMedia
import VideoToolbox
import QuartzCore

/// Hardware-accelerated 120Hz H.264 / HEVC (8-bit & 10-bit HDR10 PQ) / AV1 Video Renderer for iOS.
/// - Direct AVSampleBufferDisplayLayer zero-copy path for SDR & native Apple XDR HDR10 PQ (BT.2020 + ST.2084).
/// - Zero-copy Metal + VTDecompressionSession dual-plane combiner (TrueColorMetalRenderer) for True Color 4:4:4!
public final class HardwareVideoDecoder {
    public private(set) var codecName: String = "hevc"
    public private(set) var isHevc: Bool = true
    public private(set) var isAv1: Bool = false
    public private(set) var isHdr10: Bool = false
    public private(set) var isChroma444: Bool = false
    public var onRequestKeyframe: (() -> Void)?
    private weak var displayLayer: AVSampleBufferDisplayLayer?
    private var metalRenderer: TrueColorMetalRenderer?
    private var formatDesc: CMVideoFormatDescription?
    private var auxFormatDesc: CMVideoFormatDescription?
    private var cachedAv1FormatDesc: CMVideoFormatDescription?
    private var streamWidth: Int32 = 2560
    private var streamHeight: Int32 = 1440

    private var cachedVps: Data?
    private var cachedSps: Data?
    private var cachedPps: Data?
    private var auxCachedVps: Data?
    private var auxCachedSps: Data?
    private var auxCachedPps: Data?
    private var needsSyncFrame: Bool = true
    private var pendingEnqueueCount: Int = 0
    private var lastFormatDescId: ObjectIdentifier?
    private let enqueueQueue = DispatchQueue(label: "com.novalink.videodisplay", qos: .userInteractive)
    private let lock = NSLock()

    public static func supportsHardwareAv1() -> Bool {
        if #available(iOS 17.0, *) {
            return VTIsHardwareDecodeSupported(kCMVideoCodecType_AV1)
        }
        return false
    }

    public init(displayLayer: AVSampleBufferDisplayLayer, metalLayer: CAMetalLayer? = nil) {
        self.displayLayer = displayLayer
        if let ml = metalLayer {
            let mr = TrueColorMetalRenderer(metalLayer: ml)
            mr.onRequestKeyframe = { [weak self] in
                self?.onRequestKeyframe?()
            }
            self.metalRenderer = mr
        }
    }

    public func updateStreamDimensions(width: Int, height: Int) {
        guard width >= 64, height >= 64 else { return }
        lock.lock()
        let w32 = Int32(width)
        let h32 = Int32(height)
        if streamWidth != w32 || streamHeight != h32 {
            streamWidth = w32
            streamHeight = h32
            cachedAv1FormatDesc = nil
        }
        lock.unlock()
    }

    public func prepareForReconfig(width: Int, height: Int, codec: String, hdr10: Bool, chroma444: Bool) {
        updateStreamDimensions(width: width, height: height)
        configure(codec: codec, hdr10: hdr10, chroma444: chroma444)
    }

    public func configure(codec: String, hdr10: Bool = false, chroma444: Bool = false) {
        let low = codec.lowercased()
        lock.lock()
        codecName = low.contains("av1") ? "av1" : ((low.contains("hevc") || low.contains("265")) ? "hevc" : "h264")
        isAv1 = (codecName == "av1")
        isHevc = (codecName == "hevc")
        isHdr10 = hdr10
        isChroma444 = chroma444 && (metalRenderer != nil)
        formatDesc = nil
        auxFormatDesc = nil
        cachedAv1FormatDesc = nil
        lastFormatDescId = nil
        cachedVps = nil
        cachedSps = nil
        cachedPps = nil
        auxCachedVps = nil
        auxCachedSps = nil
        auxCachedPps = nil
        needsSyncFrame = true
        lock.unlock()

        metalRenderer?.prepareForReconfig(hdr10: hdr10)
        enqueueQueue.async { [weak self] in
            self?.displayLayer?.flush()
        }
    }

    public func decodeFrame(_ data: Data, ptsUs: Int64, flags: UInt8) {
        let isKey = (flags & UltraLinkProtocol.videoFlagKeyframe) != 0
        let isAux = (flags & UltraLinkProtocol.videoFlagChromaAux) != 0
        let fCodec = (flags & UltraLinkProtocol.videoFlagCodecAv1) != 0 ? "av1"
            : ((flags & UltraLinkProtocol.videoFlagCodecHevc) != 0 ? "hevc" : "h264")
        let fHdr = (flags & UltraLinkProtocol.videoFlagHdr10) != 0
        let f444 = (flags & UltraLinkProtocol.videoFlagChroma444) != 0

        lock.lock()
        let needReconf = (fCodec != codecName) || (fHdr != isHdr10) || (f444 != isChroma444 && metalRenderer != nil)
        lock.unlock()
        if needReconf {
            configure(codec: fCodec, hdr10: fHdr, chroma444: f444)
            if !isKey && !isAux {
                onRequestKeyframe?()
                return
            }
        }

        decodeAnnexBFrame(data, ptsUs: ptsUs, isKey: isKey, isAux: isAux)
    }

    private static func trimTrailingZeroPadding(_ nalu: Data) -> Data {
        var end = nalu.endIndex
        let minEnd = nalu.index(after: nalu.startIndex)
        while end > minEnd && nalu[nalu.index(before: end)] == 0 {
            end = nalu.index(before: end)
        }
        return end == nalu.endIndex ? nalu : Data(nalu[nalu.startIndex..<end])
    }

    public func decodeAnnexBFrame(_ annexB: Data, ptsUs: Int64, isKey: Bool, isAux: Bool = false) {
        lock.lock()
        let hevc = isHevc
        let hdr = isHdr10
        let use444 = isChroma444 && (metalRenderer?.isReady == true)
        let av1 = isAv1
        let curW = streamWidth
        let curH = streamHeight
        lock.unlock()

        if av1 {
            // AV1 OBU frame (iOS 17+ hardware VideoToolbox)
            if #available(iOS 17.0, *) {
                lock.lock()
                var desc = cachedAv1FormatDesc
                var av1FmtChanged = false
                if desc == nil {
                    var exts: [CFString: Any] = [:]
                    if hdr {
                        exts[kCMFormatDescriptionExtension_ColorPrimaries] = kCMFormatDescriptionColorPrimaries_ITU_R_2020
                        exts[kCMFormatDescriptionExtension_TransferFunction] = kCMFormatDescriptionTransferFunction_SMPTE_ST_2084_PQ
                        exts[kCMFormatDescriptionExtension_YCbCrMatrix] = kCMFormatDescriptionYCbCrMatrix_ITU_R_2020
                    } else {
                        exts[kCMFormatDescriptionExtension_ColorPrimaries] = kCMFormatDescriptionColorPrimaries_ITU_R_709_2
                        exts[kCMFormatDescriptionExtension_TransferFunction] = kCMFormatDescriptionTransferFunction_ITU_R_709_2
                        exts[kCMFormatDescriptionExtension_YCbCrMatrix] = kCMFormatDescriptionYCbCrMatrix_ITU_R_709_2
                    }
                    CMVideoFormatDescriptionCreate(
                        allocator: kCFAllocatorDefault,
                        codecType: kCMVideoCodecType_AV1,
                        width: max(64, curW), height: max(64, curH),
                        extensions: exts as CFDictionary,
                        formatDescriptionOut: &desc
                    )
                    cachedAv1FormatDesc = desc
                    av1FmtChanged = true
                }
                lock.unlock()
                if let fmt = desc {
                    if use444 || isAux {
                        if let mr = metalRenderer, mr.isReady, let sb = buildSampleBuffer(payload: annexB, formatDesc: fmt, ptsUs: ptsUs, isKey: isKey) {
                            mr.decodeSampleBuffer(sb, formatDesc: fmt, isAux: isAux, isHdr10: hdr, isKey: isKey)
                        } else if !isAux {
                            enqueueToDisplayLayer(avccData: annexB, formatDesc: fmt, formatChanged: av1FmtChanged, ptsUs: ptsUs, isKey: isKey)
                        }
                    } else {
                        enqueueToDisplayLayer(avccData: annexB, formatDesc: fmt, formatChanged: av1FmtChanged, ptsUs: ptsUs, isKey: isKey)
                    }
                }
            }
            return
        }

        let nalus = splitAnnexBNalus(annexB)
        guard !nalus.isEmpty else { return }

        lock.lock()
        var paramsUpdated = false
        var sliceNalus: [Data] = []
        sliceNalus.reserveCapacity(nalus.count)

        for nalu in nalus where !nalu.isEmpty {
            let firstByte = nalu[nalu.startIndex]
            if hevc {
                let nalType = (firstByte >> 1) & 0x3F
                switch nalType {
                case 32: // VPS
                    let clean = Self.trimTrailingZeroPadding(nalu)
                    if isAux {
                        if auxCachedVps != clean { auxCachedVps = clean; paramsUpdated = true }
                    } else if cachedVps != clean { cachedVps = clean; paramsUpdated = true }
                case 33: // SPS
                    let clean = Self.trimTrailingZeroPadding(nalu)
                    if isAux {
                        if auxCachedSps != clean { auxCachedSps = clean; paramsUpdated = true }
                    } else if cachedSps != clean { cachedSps = clean; paramsUpdated = true }
                case 34: // PPS
                    let clean = Self.trimTrailingZeroPadding(nalu)
                    if isAux {
                        if auxCachedPps != clean { auxCachedPps = clean; paramsUpdated = true }
                    } else if cachedPps != clean { cachedPps = clean; paramsUpdated = true }
                case 35, 38, 39, 40: // AUD, Filler, Prefix/Suffix SEI
                    break
                default:
                    sliceNalus.append(nalu)
                }
            } else {
                let nalType = firstByte & 0x1F
                switch nalType {
                case 7: // SPS
                    let clean = Self.trimTrailingZeroPadding(nalu)
                    if isAux {
                        if auxCachedSps != clean { auxCachedSps = clean; paramsUpdated = true }
                    } else if cachedSps != clean { cachedSps = clean; paramsUpdated = true }
                case 8: // PPS
                    let clean = Self.trimTrailingZeroPadding(nalu)
                    if isAux {
                        if auxCachedPps != clean { auxCachedPps = clean; paramsUpdated = true }
                    } else if cachedPps != clean { cachedPps = clean; paramsUpdated = true }
                case 6, 9, 12: // SEI, AUD, Filler
                    break
                default:
                    sliceNalus.append(nalu)
                }
            }
        }

        if paramsUpdated || (isAux ? auxFormatDesc == nil : formatDesc == nil) {
            rebuildFormatDescriptionLocked(hevc: hevc, isAux: isAux, hdr10: hdr)
        }
        guard let fmt = (isAux ? auxFormatDesc : formatDesc), !sliceNalus.isEmpty else {
            lock.unlock()
            if !isAux { onRequestKeyframe?() }
            return
        }
        let fmtChanged = !isAux && (lastFormatDescId != ObjectIdentifier(fmt))
        if fmtChanged { lastFormatDescId = ObjectIdentifier(fmt) }
        lock.unlock()

        var totalLen = 0
        for n in sliceNalus { totalLen += 4 + n.count }
        var avcc = Data(capacity: totalLen)
        for n in sliceNalus {
            UltraLinkProtocol.appendUInt32BE(&avcc, UInt32(n.count))
            avcc.append(n)
        }

        if use444 || isAux {
            if let mr = metalRenderer, mr.isReady, let sb = buildSampleBuffer(payload: avcc, formatDesc: fmt, ptsUs: ptsUs, isKey: isKey) {
                mr.decodeSampleBuffer(sb, formatDesc: fmt, isAux: isAux, isHdr10: hdr, isKey: isKey)
            } else if !isAux {
                enqueueToDisplayLayer(avccData: avcc, formatDesc: fmt, formatChanged: fmtChanged, ptsUs: ptsUs, isKey: isKey)
            }
            return
        }

        enqueueToDisplayLayer(avccData: avcc, formatDesc: fmt, formatChanged: fmtChanged, ptsUs: ptsUs, isKey: isKey)
    }

    public func flush() {
        lock.lock()
        needsSyncFrame = true
        lock.unlock()
        metalRenderer?.invalidate()
        enqueueQueue.async { [weak self] in
            self?.displayLayer?.flushAndRemoveImage()
        }
    }

    private func rebuildFormatDescriptionLocked(hevc: Bool, isAux: Bool, hdr10: Bool) {
        var hdrExts: CFDictionary? = nil
        if hdr10 && !isAux {
            let dict: [CFString: Any] = [
                kCMFormatDescriptionExtension_ColorPrimaries: kCMFormatDescriptionColorPrimaries_ITU_R_2020,
                kCMFormatDescriptionExtension_TransferFunction: kCMFormatDescriptionTransferFunction_SMPTE_ST_2084_PQ,
                kCMFormatDescriptionExtension_YCbCrMatrix: kCMFormatDescriptionYCbCrMatrix_ITU_R_2020
            ]
            hdrExts = dict as CFDictionary
        }
        if hevc {
            guard let vps = (isAux ? auxCachedVps : cachedVps),
                  let sps = (isAux ? auxCachedSps : cachedSps),
                  let pps = (isAux ? auxCachedPps : cachedPps) else { return }
            let paramSets = [vps, sps, pps]
            var desc: CMVideoFormatDescription?
            let status: OSStatus = vps.withUnsafeBytes { vPtr in
                sps.withUnsafeBytes { sPtr in
                    pps.withUnsafeBytes { pPtr in
                        guard let vb = vPtr.baseAddress?.assumingMemoryBound(to: UInt8.self),
                              let sb = sPtr.baseAddress?.assumingMemoryBound(to: UInt8.self),
                              let pb = pPtr.baseAddress?.assumingMemoryBound(to: UInt8.self) else {
                            return OSStatus(-1)
                        }
                        let pointers: [UnsafePointer<UInt8>] = [vb, sb, pb]
                        let sizes: [Int] = [paramSets[0].count, paramSets[1].count, paramSets[2].count]
                        return CMVideoFormatDescriptionCreateFromHEVCParameterSets(
                            allocator: kCFAllocatorDefault,
                            parameterSetCount: 3,
                            parameterSetPointers: pointers,
                            parameterSetSizes: sizes,
                            nalUnitHeaderLength: 4,
                            extensions: hdrExts,
                            formatDescriptionOut: &desc
                        )
                    }
                }
            }
            if status == noErr, let created = desc {
                if isAux { auxFormatDesc = created } else { formatDesc = created }
            }
        } else {
            guard let sps = (isAux ? auxCachedSps : cachedSps),
                  let pps = (isAux ? auxCachedPps : cachedPps) else { return }
            var desc: CMVideoFormatDescription?
            let status: OSStatus = sps.withUnsafeBytes { sPtr in
                pps.withUnsafeBytes { pPtr in
                    guard let sb = sPtr.baseAddress?.assumingMemoryBound(to: UInt8.self),
                          let pb = pPtr.baseAddress?.assumingMemoryBound(to: UInt8.self) else {
                        return OSStatus(-1)
                    }
                    let pointers: [UnsafePointer<UInt8>] = [sb, pb]
                    let sizes: [Int] = [sps.count, pps.count]
                    return CMVideoFormatDescriptionCreateFromH264ParameterSets(
                        allocator: kCFAllocatorDefault,
                        parameterSetCount: 2,
                        parameterSetPointers: pointers,
                        parameterSetSizes: sizes,
                        nalUnitHeaderLength: 4,
                        formatDescriptionOut: &desc
                    )
                }
            }
            if status == noErr, let created = desc {
                if isAux { auxFormatDesc = created } else { formatDesc = created }
            }
        }
    }

    private func buildSampleBuffer(payload: Data, formatDesc: CMVideoFormatDescription, ptsUs: Int64, isKey: Bool) -> CMSampleBuffer? {
        var blockBuffer: CMBlockBuffer?
        let len = payload.count
        var status = CMBlockBufferCreateWithMemoryBlock(
            allocator: kCFAllocatorDefault, memoryBlock: nil, blockLength: len,
            blockAllocator: kCFAllocatorDefault, customBlockSource: nil,
            offsetToData: 0, dataLength: len, flags: 0, blockBufferOut: &blockBuffer
        )
        guard status == kCMBlockBufferNoErr, let bb = blockBuffer else { return nil }
        status = payload.withUnsafeBytes { raw in
            guard let ptr = raw.baseAddress else { return OSStatus(-1) }
            return CMBlockBufferReplaceDataBytes(with: ptr, blockBuffer: bb, offsetIntoDestination: 0, dataLength: len)
        }
        guard status == kCMBlockBufferNoErr else { return nil }
        var sampleBuffer: CMSampleBuffer?
        var sampleSize = len
        var timing = CMSampleTimingInfo(
            duration: CMTime.invalid,
            presentationTimeStamp: CMTime(value: ptsUs, timescale: 1_000_000),
            decodeTimeStamp: CMTime.invalid
        )
        status = CMSampleBufferCreateReady(
            allocator: kCFAllocatorDefault, dataBuffer: bb, formatDescription: formatDesc,
            sampleCount: 1, sampleTimingEntryCount: 1, sampleTimingArray: &timing,
            sampleSizeEntryCount: 1, sampleSizeArray: &sampleSize, sampleBufferOut: &sampleBuffer
        )
        guard status == noErr else { return nil }
        return sampleBuffer
    }

    private func enqueueToDisplayLayer(avccData: Data, formatDesc: CMVideoFormatDescription, formatChanged: Bool, ptsUs: Int64, isKey: Bool) {
        var blockBuffer: CMBlockBuffer?
        let len = avccData.count
        var status = CMBlockBufferCreateWithMemoryBlock(
            allocator: kCFAllocatorDefault,
            memoryBlock: nil,
            blockLength: len,
            blockAllocator: kCFAllocatorDefault,
            customBlockSource: nil,
            offsetToData: 0,
            dataLength: len,
            flags: 0,
            blockBufferOut: &blockBuffer
        )
        guard status == kCMBlockBufferNoErr, let bb = blockBuffer else { return }

        status = avccData.withUnsafeBytes { raw in
            guard let ptr = raw.baseAddress else { return OSStatus(-1) }
            return CMBlockBufferReplaceDataBytes(with: ptr, blockBuffer: bb, offsetIntoDestination: 0, dataLength: len)
        }
        guard status == kCMBlockBufferNoErr else { return }

        var sampleBuffer: CMSampleBuffer?
        var sampleSize = len
        var timing = CMSampleTimingInfo(
            duration: CMTime.invalid,
            presentationTimeStamp: CMTime(value: ptsUs, timescale: 1_000_000),
            decodeTimeStamp: CMTime.invalid
        )
        status = CMSampleBufferCreateReady(
            allocator: kCFAllocatorDefault,
            dataBuffer: bb,
            formatDescription: formatDesc,
            sampleCount: 1,
            sampleTimingEntryCount: 1,
            sampleTimingArray: &timing,
            sampleSizeEntryCount: 1,
            sampleSizeArray: &sampleSize,
            sampleBufferOut: &sampleBuffer
        )
        guard status == noErr, let sb = sampleBuffer else { return }

        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sb, createIfNecessary: true) {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
            // Render immediately with ZERO artificial CoreMedia buffering for ultra-low-latency 120Hz gaming!
            CFDictionarySetValue(
                dict,
                Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                Unmanaged.passUnretained(kCFBooleanTrue).toOpaque()
            )
            if !isKey {
                CFDictionarySetValue(
                    dict,
                    Unmanaged.passUnretained(kCMSampleAttachmentKey_NotSync).toOpaque(),
                    Unmanaged.passUnretained(kCFBooleanTrue).toOpaque()
                )
            }
        }

        lock.lock()
        if !isKey && pendingEnqueueCount >= 3 {
            needsSyncFrame = true
            lock.unlock()
            onRequestKeyframe?()
            return
        }
        pendingEnqueueCount += 1
        lock.unlock()

        enqueueQueue.async { [weak self] in
            guard let self = self else { return }
            defer {
                self.lock.lock()
                if self.pendingEnqueueCount > 0 { self.pendingEnqueueCount -= 1 }
                self.lock.unlock()
            }
            guard let layer = self.displayLayer else { return }
            self.lock.lock()
            let gating = self.needsSyncFrame
            if gating && isKey { self.needsSyncFrame = false }
            self.lock.unlock()
            if gating && !isKey {
                self.onRequestKeyframe?()
                return
            }
            if formatChanged {
                layer.flush()
                if !isKey {
                    self.lock.lock()
                    self.needsSyncFrame = true
                    self.lock.unlock()
                    self.onRequestKeyframe?()
                    return
                }
            }
            if layer.status == .failed || layer.requiresFlushToResumeDecoding {
                layer.flush()
                if !isKey {
                    self.lock.lock()
                    self.needsSyncFrame = true
                    self.lock.unlock()
                    self.onRequestKeyframe?()
                    return
                }
            }
            if layer.isReadyForMoreMediaData {
                layer.enqueue(sb)
            } else if isKey {
                layer.flush()
                layer.enqueue(sb)
            } else {
                self.lock.lock()
                self.needsSyncFrame = true
                self.lock.unlock()
                self.onRequestKeyframe?()
            }
        }
    }

    private func splitAnnexBNalus(_ data: Data) -> [Data] {
        let count = data.count
        guard count >= 4 else { return [] }
        var nalus: [Data] = []
        data.withUnsafeBytes { raw in
            guard let bytes = raw.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return }
            var i = 0
            var naluStart = -1

            while i < count {
                var scLen = 0
                if i + 3 < count && bytes[i] == 0 && bytes[i + 1] == 0 && bytes[i + 2] == 0 && bytes[i + 3] == 1 {
                    scLen = 4
                } else if i + 2 < count && bytes[i] == 0 && bytes[i + 1] == 0 && bytes[i + 2] == 1 {
                    scLen = 3
                }

                if scLen > 0 {
                    if naluStart >= 0 && i > naluStart {
                        nalus.append(Data(bytes: bytes.advanced(by: naluStart), count: i - naluStart))
                    }
                    i += scLen
                    naluStart = i
                } else {
                    i += 1
                }
            }
            if naluStart >= 0 && naluStart < count {
                nalus.append(Data(bytes: bytes.advanced(by: naluStart), count: count - naluStart))
            }
        }
        return nalus
    }
}
