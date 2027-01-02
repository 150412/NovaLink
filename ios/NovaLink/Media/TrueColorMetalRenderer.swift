import Foundation
import Metal
import QuartzCore
import CoreGraphics
import CoreVideo
import CoreMedia
import VideoToolbox

/// UltraLink v8.0 Zero-Copy Async Apple Metal + VideoToolbox Universal True Color (YUV 4:4:4) & 10-bit HDR10 PQ Renderer.
/// - Runs VideoToolbox decode + Metal render on a dedicated `.userInteractive` queue (NEVER blocks MS7-iOS-UdpRx!).
/// - Pre-compiles both SDR (.bgra8Unorm) and HDR10 (.bgr10a2Unorm) pipelines to eliminate layer-switch race conditions & green frames.
/// - Configures CAEDRMetadata.hdr10 (1000 nits mastering / 10000 nits PQ optical scale) so Apple XDR displays render bright, accurate HDR!
public final class TrueColorMetalRenderer {
    public var onRequestKeyframe: (() -> Void)?

    private struct Uniforms {
        var srcHdr: Int32
        var dstHdr: Int32
        var hasAux: Int32
        var videoW: Int32
        var videoH: Int32
        var dstW: Int32 = 1
        var dstH: Int32 = 1
        var pad2: Int32 = 0
    }

    private static let mslSource = """
    #include <metal_stdlib>
    using namespace metal;

    struct Uniforms {
        int srcHdr;
        int dstHdr;
        int hasAux;
        int videoW;
        int videoH;
        int dstW;
        int dstH;
        int pad2;
    };

    struct VSOut {
        float4 pos [[position]];
        float2 uv;
    };

    vertex VSOut tcVertex(uint vid [[vertex_id]]) {
        VSOut o;
        float2 p = float2((vid == 1) ? 3.0 : -1.0, (vid == 2) ? -3.0 : 1.0);
        o.pos = float4(p, 0.0, 1.0);
        o.uv = float2((p.x + 1.0) * 0.5, (1.0 - p.y) * 0.5);
        return o;
    }

    static float3 srgbToLinear(float3 c) {
        c = clamp(c, 0.0, 1.0);
        float3 lo = c / 12.92;
        float3 hi = pow((c + 0.055) / 1.055, 2.4);
        return select(hi, lo, c <= 0.04045);
    }

    static float3 linearToSrgb(float3 c) {
        c = clamp(c, 0.0, 1.0);
        float3 lo = c * 12.92;
        float3 hi = 1.055 * pow(c, 1.0 / 2.4) - 0.055;
        return select(hi, lo, c <= 0.0031308);
    }

    static float3 linearToPq(float3 L) {
        L = max(L, 0.0);
        const float m1 = 0.1593017578125;
        const float m2 = 78.84375;
        const float c1 = 0.8359375;
        const float c2 = 18.8515625;
        const float c3 = 18.6875;
        float3 Lm = pow(L, m1);
        return clamp(pow((c1 + c2 * Lm) / (1.0 + c3 * Lm), m2), 0.0, 1.0);
    }

    static float3 pqToLinear(float3 N) {
        N = clamp(N, 0.0, 1.0);
        const float m1 = 0.1593017578125;
        const float m2 = 78.84375;
        const float c1 = 0.8359375;
        const float c2 = 18.8515625;
        const float c3 = 18.6875;
        float3 Np = pow(N, 1.0 / m2);
        float3 num = max(Np - c1, 0.0);
        float3 den = max(c2 - c3 * Np, 1e-6);
        return pow(num / den, 1.0 / m1);
    }

    static float3 rec709ToRec2020(float3 c) {
        return float3(
            0.6274040 * c.r + 0.3292820 * c.g + 0.0433136 * c.b,
            0.0690970 * c.r + 0.9195400 * c.g + 0.0113612 * c.b,
            0.0163916 * c.r + 0.0880132 * c.g + 0.8955950 * c.b
        );
    }

    static float3 rec2020ToRec709(float3 c) {
        return float3(
             1.6604910 * c.r - 0.5876411 * c.g - 0.0728499 * c.b,
            -0.1245505 * c.r + 1.1328999 * c.g - 0.0083494 * c.b,
            -0.0181508 * c.r - 0.1005789 * c.g + 1.1187297 * c.b
        );
    }

    static float3 acesToneMap(float3 x) {
        x = max(x, 0.0);
        return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);
    }

    static float3 yuv709ToRgb(float yS, float cbS, float crS) {
        float y  = (yS  * 255.0 - 16.0) / 219.0;
        float cb = (cbS * 255.0 - 128.0) / 224.0;
        float cr = (crS * 255.0 - 128.0) / 224.0;
        return clamp(float3(
            y + 1.5748 * cr,
            y - 0.187324 * cb - 0.468124 * cr,
            y + 1.8556 * cb
        ), 0.0, 1.0);
    }

    static float3 yuv2020P010ToPqRgb(float yRaw, float cbRaw, float crRaw) {
        float s10 = 65535.0 / 64.0;
        float y  = (yRaw  * s10 - 64.0)  / 876.0;
        float cb = (cbRaw * s10 - 512.0) / 896.0;
        float cr = (crRaw * s10 - 512.0) / 896.0;
        return clamp(float3(
            y + 1.4746 * cr,
            y - 0.164553 * cb - 0.571353 * cr,
            y + 1.8814 * cb
        ), 0.0, 1.0);
    }

    static float3 convertDecodedYuv(float yVal, float2 cbcr, int srcHdr, int dstHdr) {
        if (srcHdr != 0) {
            float3 pq2020 = yuv2020P010ToPqRgb(yVal, cbcr.x, cbcr.y);
            if (dstHdr != 0) return pq2020;
            float3 lin2020 = pqToLinear(pq2020) * (10000.0 / 280.0) * 1.35;
            float3 lin709 = max(rec2020ToRec709(lin2020), 0.0);
            return linearToSrgb(acesToneMap(lin709));
        }
        float3 srgb = yuv709ToRgb(yVal, cbcr.x, cbcr.y);
        if (dstHdr != 0) {
            float3 lin709 = srgbToLinear(srgb);
            float3 lin2020 = max(rec709ToRec2020(lin709), 0.0) * (320.0 / 10000.0);
            return linearToPq(lin2020);
        }
        return srgb;
    }

    static float unscaleAuxY8(float yAux) {
        float cNorm = clamp((yAux * 255.0 - 125.5) / 96.36, -0.5, 0.5);
        return (128.0 + 224.0 * cNorm) / 255.0;
    }

    static float unscaleAuxU8(float uAux) {
        float cr01 = clamp((uAux * 255.0 - 128.0) / 64.96, -0.5, 0.5);
        return (128.0 + 224.0 * cr01) / 255.0;
    }

    static float unscaleAuxV8(float vAux) {
        float cr11 = clamp((vAux * 255.0 - 128.0) / 76.16, -0.5, 0.5);
        return (128.0 + 224.0 * cr11) / 255.0;
    }

    static float3 fetch444Rgb(
        int px, int py, int w, int h, int srcHdr, int dstHdr,
        texture2d<float> mainY, texture2d<float> mainUV,
        texture2d<float> auxY, texture2d<float> auxUV
    ) {
        px = clamp(px, 0, w - 1);
        py = clamp(py, 0, h - 1);
        int bx = px >> 1;
        int by = py >> 1;
        int halfW = w >> 1;
        int halfH = h >> 1;
        float yVal = mainY.read(uint2(px, py)).r;
        int sub = ((py & 1) << 1) | (px & 1);
        float2 cbcr;
        if (sub == 0) {
            cbcr = mainUV.read(uint2(bx, by)).rg;
        } else if (sub == 1) {
            float uV = auxY.read(uint2(bx, by)).r;
            float vV = auxY.read(uint2(bx + halfW, by + halfH)).r;
            cbcr = (srcHdr == 0) ? float2(unscaleAuxY8(uV), unscaleAuxY8(vV)) : float2(uV, vV);
        } else if (sub == 2) {
            float uV = auxY.read(uint2(bx + halfW, by)).r;
            float vV = auxUV.read(uint2(bx, by)).r;
            cbcr = (srcHdr == 0) ? float2(unscaleAuxY8(uV), unscaleAuxU8(vV)) : float2(uV, vV);
        } else {
            float uV = auxY.read(uint2(bx, by + halfH)).r;
            float vV = auxUV.read(uint2(bx, by)).g;
            cbcr = (srcHdr == 0) ? float2(unscaleAuxY8(uV), unscaleAuxV8(vV)) : float2(uV, vV);
        }
        return convertDecodedYuv(yVal, cbcr, srcHdr, dstHdr);
    }

    static float3 sample420Rgb(
        float2 uv, int srcHdr, int dstHdr, sampler linSamp,
        texture2d<float> mainY, texture2d<float> mainUV
    ) {
        float2 cuv = clamp(uv, 0.0, 1.0);
        float yVal = mainY.sample(linSamp, cuv).r;
        float2 cbcr = mainUV.sample(linSamp, cuv).rg;
        return convertDecodedYuv(yVal, cbcr, srcHdr, dstHdr);
    }

    fragment float4 tcFragment(
        VSOut in [[stage_in]],
        constant Uniforms& u [[buffer(0)]],
        texture2d<float> mainY  [[texture(0)]],
        texture2d<float> mainUV [[texture(1)]],
        texture2d<float> auxY   [[texture(2)]],
        texture2d<float> auxUV  [[texture(3)]]
    ) {
        constexpr sampler linSamp(mag_filter::linear, min_filter::linear, address::clamp_to_edge);
        int w = max(2, u.videoW);
        int h = max(2, u.videoH);
        float2 vs = float2(float(w), float(h));
        float2 ds = max(float2(1.0), float2(float(max(1, u.dstW)), float(max(1, u.dstH))));
        float2 scale = vs / ds;

        if (u.hasAux != 0) {
            float2 vPos = in.uv * vs;
            if (abs(scale.x - 1.0) <= 0.02 && abs(scale.y - 1.0) <= 0.02) {
                return float4(fetch444Rgb(int(floor(vPos.x)), int(floor(vPos.y)), w, h, u.srcHdr, u.dstHdr, mainY, mainUV, auxY, auxUV), 1.0);
            }
            if (scale.x > 1.02 || scale.y > 1.02) {
                // Exact analytical pixel-area coverage integration for crisp 4K Retina downscale
                float2 fp = min(scale, float2(2.0));
                float2 pMin = vPos - 0.5 * fp;
                float2 pMax = vPos + 0.5 * fp;
                float2 i0 = floor(pMin);
                float3 wx = float3(
                    clamp(min(pMax.x, i0.x + 1.0) - pMin.x, 0.0, 1.0),
                    clamp(min(pMax.x, i0.x + 2.0) - max(pMin.x, i0.x + 1.0), 0.0, 1.0),
                    clamp(pMax.x - max(pMin.x, i0.x + 2.0), 0.0, 1.0)
                ) / max(fp.x, 1e-4);
                float3 wy = float3(
                    clamp(min(pMax.y, i0.y + 1.0) - pMin.y, 0.0, 1.0),
                    clamp(min(pMax.y, i0.y + 2.0) - max(pMin.y, i0.y + 1.0), 0.0, 1.0),
                    clamp(pMax.y - max(pMin.y, i0.y + 2.0), 0.0, 1.0)
                ) / max(fp.y, 1e-4);
                float3 acc = float3(0.0);
                float3 mn = float3(1.0);
                float3 mx = float3(0.0);
                float wSum = 0.0;
                int bx0 = int(i0.x);
                int by0 = int(i0.y);
                for (int ry = 0; ry < 3; ry++) {
                    float wyv = (ry == 0) ? wy.x : ((ry == 1) ? wy.y : wy.z);
                    if (wyv <= 0.002) continue;
                    for (int rx = 0; rx < 3; rx++) {
                        float wxv = (rx == 0) ? wx.x : ((rx == 1) ? wx.y : wx.z);
                        float wt = wxv * wyv;
                        if (wt <= 0.002) continue;
                        float3 c = fetch444Rgb(bx0 + rx, by0 + ry, w, h, u.srcHdr, u.dstHdr, mainY, mainUV, auxY, auxUV);
                        acc += c * wt;
                        wSum += wt;
                        mn = min(mn, c);
                        mx = max(mx, c);
                    }
                }
                float3 areaRgb = acc / max(wSum, 1e-4);
                float3 centerRgb = fetch444Rgb(int(floor(vPos.x)), int(floor(vPos.y)), w, h, u.srcHdr, u.dstHdr, mainY, mainUV, auxY, auxUV);
                return float4(clamp(areaRgb + 0.22 * (centerRgb - areaRgb), mn, mx), 1.0);
            }
            float2 fPos = vPos - 0.5;
            int x0 = int(floor(fPos.x));
            int y0 = int(floor(fPos.y));
            float2 f = fract(fPos);
            float3 c00 = fetch444Rgb(x0, y0, w, h, u.srcHdr, u.dstHdr, mainY, mainUV, auxY, auxUV);
            float3 c10 = fetch444Rgb(x0 + 1, y0, w, h, u.srcHdr, u.dstHdr, mainY, mainUV, auxY, auxUV);
            float3 c01 = fetch444Rgb(x0, y0 + 1, w, h, u.srcHdr, u.dstHdr, mainY, mainUV, auxY, auxUV);
            float3 c11 = fetch444Rgb(x0 + 1, y0 + 1, w, h, u.srcHdr, u.dstHdr, mainY, mainUV, auxY, auxUV);
            return float4(mix(mix(c00, c10, f.x), mix(c01, c11, f.x), f.y), 1.0);
        }

        if (scale.x > 1.05 || scale.y > 1.05) {
            float2 d = (scale * 0.25) / vs;
            float3 c00 = sample420Rgb(in.uv + float2(-d.x, -d.y), u.srcHdr, u.dstHdr, linSamp, mainY, mainUV);
            float3 c10 = sample420Rgb(in.uv + float2( d.x, -d.y), u.srcHdr, u.dstHdr, linSamp, mainY, mainUV);
            float3 c01 = sample420Rgb(in.uv + float2(-d.x,  d.y), u.srcHdr, u.dstHdr, linSamp, mainY, mainUV);
            float3 c11 = sample420Rgb(in.uv + float2( d.x,  d.y), u.srcHdr, u.dstHdr, linSamp, mainY, mainUV);
            float3 cMid = sample420Rgb(in.uv, u.srcHdr, u.dstHdr, linSamp, mainY, mainUV);
            float3 avg = 0.25 * (c00 + c10 + c01 + c11);
            float3 mn = min(min(c00, c10), min(c01, min(c11, cMid)));
            float3 mx = max(max(c00, c10), max(c01, max(c11, cMid)));
            return float4(clamp(avg + 0.26 * (cMid - avg), mn, mx), 1.0);
        }
        return float4(sample420Rgb(in.uv, u.srcHdr, u.dstHdr, linSamp, mainY, mainUV), 1.0);
    }
    """

    private weak var metalLayer: CAMetalLayer?
    private let device: MTLDevice?
    private let commandQueue: MTLCommandQueue?
    private var sdrPipelineState: MTLRenderPipelineState?
    private var hdrPipelineState: MTLRenderPipelineState?
    private var textureCache: CVMetalTextureCache?

    private let lock = NSLock()
    private let decodeQueue = DispatchQueue(label: "com.novalink.metal444.decode", qos: .userInteractive)
    private let renderQueue = DispatchQueue(label: "com.novalink.metal444.render", qos: .userInteractive)
    private var mainSession: VTDecompressionSession?
    private var auxSession: VTDecompressionSession?
    private var mainFormatDesc: CMVideoFormatDescription?
    private var auxFormatDesc: CMVideoFormatDescription?
    private var latestAuxBuffer: CVPixelBuffer?
    private var pendingMainCount: Int = 0
    private var pendingRenderBusy: Bool = false
    private var currentHdr10: Bool = false
    private var needsMainSyncFrame: Bool = true
    private var needsAuxSyncFrame: Bool = true
    private var sessionEpoch: UInt64 = 0

    public var isReady: Bool {
        lock.lock()
        let ok = (device != nil && commandQueue != nil && sdrPipelineState != nil && textureCache != nil)
        lock.unlock()
        return ok
    }

    private static func runOnMainSync(_ block: () -> Void) {
        if Thread.isMainThread {
            block()
        } else {
            DispatchQueue.main.sync(execute: block)
        }
    }

    public init(metalLayer: CAMetalLayer) {
        self.metalLayer = metalLayer
        self.device = MTLCreateSystemDefaultDevice()
        self.commandQueue = self.device?.makeCommandQueue()
        if let dev = self.device {
            var cache: CVMetalTextureCache?
            _ = CVMetalTextureCacheCreate(kCFAllocatorDefault, nil, dev, nil, &cache)
            self.textureCache = cache
            buildPipelines(device: dev)
            renderQueue.async { [weak metalLayer] in
                guard let layer = metalLayer else { return }
                Self.runOnMainSync {
                    layer.device = dev
                    layer.framebufferOnly = true
                    layer.maximumDrawableCount = 3
                    layer.presentsWithTransaction = false
                    layer.pixelFormat = .bgra8Unorm
                    layer.colorspace = CGColorSpace(name: CGColorSpace.sRGB)
                    layer.wantsExtendedDynamicRangeContent = false
                    layer.edrMetadata = nil
                }
            }
        }
    }

    deinit {
        invalidate()
    }

    public func invalidateAux() {
        lock.lock()
        latestAuxBuffer = nil
        needsAuxSyncFrame = true
        lock.unlock()
    }

    public func prepareForReconfig(hdr10: Bool) {
        lock.lock()
        latestAuxBuffer = nil
        needsMainSyncFrame = true
        needsAuxSyncFrame = true
        lock.unlock()
        configureColorSpace(hdr10: hdr10)
    }

    public func configureColorSpace(hdr10: Bool, force: Bool = false) {
        lock.lock()
        let effectiveHdr = hdr10 && (hdrPipelineState != nil)
        let changed = force || (currentHdr10 != effectiveHdr)
        currentHdr10 = effectiveHdr
        lock.unlock()
        guard changed else { return }
        renderQueue.async { [weak self] in
            guard let self = self, let layer = self.metalLayer else { return }
            Self.runOnMainSync {
                if effectiveHdr {
                    layer.pixelFormat = .bgr10a2Unorm
                    layer.colorspace = CGColorSpace(name: CGColorSpace.itur_2100_PQ)
                    layer.wantsExtendedDynamicRangeContent = true
                    layer.edrMetadata = CAEDRMetadata.hdr10(minLuminance: 0.005, maxLuminance: 1000.0, opticalOutputScale: 10000.0)
                } else {
                    layer.pixelFormat = .bgra8Unorm
                    layer.colorspace = CGColorSpace(name: CGColorSpace.sRGB)
                    layer.wantsExtendedDynamicRangeContent = false
                    layer.edrMetadata = nil
                }
            }
        }
    }

    private func buildPipelines(device: MTLDevice) {
        guard let lib = try? device.makeLibrary(source: Self.mslSource, options: nil),
              let vs = lib.makeFunction(name: "tcVertex"),
              let fs = lib.makeFunction(name: "tcFragment") else { return }

        let sdrDesc = MTLRenderPipelineDescriptor()
        sdrDesc.vertexFunction = vs
        sdrDesc.fragmentFunction = fs
        sdrDesc.colorAttachments[0].pixelFormat = .bgra8Unorm
        let sdrPso = try? device.makeRenderPipelineState(descriptor: sdrDesc)

        let hdrDesc = MTLRenderPipelineDescriptor()
        hdrDesc.vertexFunction = vs
        hdrDesc.fragmentFunction = fs
        hdrDesc.colorAttachments[0].pixelFormat = .bgr10a2Unorm
        let hdrPso = try? device.makeRenderPipelineState(descriptor: hdrDesc)

        lock.lock()
        sdrPipelineState = sdrPso
        hdrPipelineState = hdrPso
        lock.unlock()
    }

    /// Non-blocking async submission so MS7-iOS-UdpRx NEVER stalls on VideoToolbox or Metal drawables!
    public func decodeSampleBuffer(
        _ sampleBuffer: CMSampleBuffer,
        formatDesc: CMVideoFormatDescription,
        isAux: Bool,
        isHdr10: Bool,
        isKey: Bool = false
    ) {
        configureColorSpace(hdr10: isHdr10)
        if isAux {
            lock.lock()
            if needsAuxSyncFrame && !isKey {
                lock.unlock()
                return
            }
            if isKey { needsAuxSyncFrame = false }
            lock.unlock()
        } else {
            lock.lock()
            if needsMainSyncFrame && !isKey {
                lock.unlock()
                onRequestKeyframe?()
                return
            }
            if !isKey && pendingMainCount >= 2 {
                // Never silently skip a P-frame mid-GOP (causes massive macroblock mosaic): gate on next IDR!
                needsMainSyncFrame = true
                lock.unlock()
                onRequestKeyframe?()
                return
            }
            if isKey { needsMainSyncFrame = false }
            pendingMainCount += 1
            lock.unlock()
        }

        decodeQueue.async { [weak self] in
            guard let self = self else { return }
            defer {
                if !isAux {
                    self.lock.lock()
                    if self.pendingMainCount > 0 { self.pendingMainCount -= 1 }
                    self.lock.unlock()
                }
            }
            let session = self.ensureSession(formatDesc: formatDesc, isAux: isAux, isHdr10: isHdr10)
            guard let vt = session else { return }

            var flagsOut: VTDecodeInfoFlags = []
            let decodeFlags: VTDecodeFrameFlags = [._EnableAsynchronousDecompression, ._1xRealTimePlayback]
            let submitStatus = VTDecompressionSessionDecodeFrame(vt, sampleBuffer: sampleBuffer, flags: decodeFlags, infoFlagsOut: &flagsOut) { [weak self] status, _, imageBuffer, _, _ in
                guard let self = self else { return }
                guard status == noErr, let pb = imageBuffer else {
                    self.lock.lock()
                    if isAux { self.needsAuxSyncFrame = true } else { self.needsMainSyncFrame = true }
                    self.lock.unlock()
                    if !isAux { self.onRequestKeyframe?() }
                    return
                }
                if isAux {
                    self.lock.lock()
                    self.latestAuxBuffer = pb
                    self.lock.unlock()
                } else {
                    self.scheduleRenderMainPixelBuffer(pb)
                }
            }
            if submitStatus != noErr {
                self.lock.lock()
                if isAux { self.needsAuxSyncFrame = true } else { self.needsMainSyncFrame = true }
                self.lock.unlock()
                if !isAux { self.onRequestKeyframe?() }
            }
        }
    }

    private func scheduleRenderMainPixelBuffer(_ pb: CVPixelBuffer) {
        lock.lock()
        if pendingRenderBusy {
            lock.unlock()
            return
        }
        pendingRenderBusy = true
        lock.unlock()

        renderQueue.async { [weak self] in
            guard let self = self else { return }
            defer {
                self.lock.lock()
                self.pendingRenderBusy = false
                self.lock.unlock()
            }
            self.renderMainPixelBuffer(pb)
        }
    }

    private func ensureSession(formatDesc: CMVideoFormatDescription, isAux: Bool, isHdr10: Bool) -> VTDecompressionSession? {
        lock.lock()
        let curDesc = isAux ? auxFormatDesc : mainFormatDesc
        let curSess = isAux ? auxSession : mainSession
        if let s = curSess, let d = curDesc, CMFormatDescriptionEqual(d, otherFormatDescription: formatDesc) {
            lock.unlock()
            return s
        }
        let oldSession = curSess
        let myEpoch = sessionEpoch
        if isAux {
            auxSession = nil
            auxFormatDesc = nil
        } else {
            mainSession = nil
            mainFormatDesc = nil
            latestAuxBuffer = nil
            needsAuxSyncFrame = true
        }
        lock.unlock()

        // Invalidate outside self.lock to prevent AB-BA deadlock with async VT callbacks that acquire self.lock.
        if let old = oldSession {
            VTDecompressionSessionInvalidate(old)
        }

        let pixFmt: OSType = isHdr10
            ? kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
            : kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        let attrs: [CFString: Any] = [
            kCVPixelBufferPixelFormatTypeKey: pixFmt,
            kCVPixelBufferMetalCompatibilityKey: true
        ]
        var newSess: VTDecompressionSession?
        let status = VTDecompressionSessionCreate(
            allocator: kCFAllocatorDefault,
            formatDescription: formatDesc,
            decoderSpecification: nil,
            imageBufferAttributes: attrs as CFDictionary,
            outputCallback: nil,
            decompressionSessionOut: &newSess
        )
        guard status == noErr, let created = newSess else { return nil }
        _ = VTSessionSetProperty(created, key: kVTDecompressionPropertyKey_RealTime, value: kCFBooleanTrue)

        lock.lock()
        if sessionEpoch != myEpoch {
            lock.unlock()
            VTDecompressionSessionInvalidate(created)
            return nil
        }
        let displaced: VTDecompressionSession?
        if isAux {
            displaced = auxSession
            auxFormatDesc = formatDesc
            auxSession = created
        } else {
            displaced = mainSession
            mainFormatDesc = formatDesc
            mainSession = created
        }
        lock.unlock()

        if let extra = displaced {
            VTDecompressionSessionInvalidate(extra)
        }
        return created
    }

    private static func isPixelBuffer10Bit(_ pb: CVPixelBuffer) -> Bool {
        let ft = CVPixelBufferGetPixelFormatType(pb)
        return ft == kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
            || ft == kCVPixelFormatType_420YpCbCr10BiPlanarFullRange
    }

    private func makePlaneTexture(_ pb: CVPixelBuffer, plane: Int, is10Bit: Bool) -> (MTLTexture, CVMetalTexture)? {
        guard let cache = textureCache else { return nil }
        let w = CVPixelBufferGetWidthOfPlane(pb, plane)
        let h = CVPixelBufferGetHeightOfPlane(pb, plane)
        guard w > 0, h > 0 else { return nil }
        let fmt: MTLPixelFormat = (plane == 0)
            ? (is10Bit ? .r16Unorm : .r8Unorm)
            : (is10Bit ? .rg16Unorm : .rg8Unorm)
        var cvTex: CVMetalTexture?
        let status = CVMetalTextureCacheCreateTextureFromImage(
            kCFAllocatorDefault, cache, pb, nil, fmt, w, h, plane, &cvTex
        )
        guard status == kCVReturnSuccess, let t = cvTex, let mtlTex = CVMetalTextureGetTexture(t) else { return nil }
        return (mtlTex, t)
    }

    private func renderMainPixelBuffer(_ mainPb: CVPixelBuffer) {
        lock.lock()
        let sdrPso = sdrPipelineState
        let hdrPso = hdrPipelineState
        let auxPb = latestAuxBuffer
        lock.unlock()
        guard let layer = metalLayer, let queue = commandQueue else { return }
        defer {
            if let cache = textureCache {
                CVMetalTextureCacheFlush(cache, 0)
            }
        }

        // Strictly use the actual CVPixelBuffer format so 8-bit buffers are NEVER bound as .r16Unorm (green screen!)
        let mainIs10 = Self.isPixelBuffer10Bit(mainPb)
        guard let (mY, mYCv) = makePlaneTexture(mainPb, plane: 0, is10Bit: mainIs10),
              let (mUV, mUVCv) = makePlaneTexture(mainPb, plane: 1, is10Bit: mainIs10) else { return }

        var aY: MTLTexture? = nil
        var aUV: MTLTexture? = nil
        var aYCv: CVMetalTexture? = nil
        var aUVCv: CVMetalTexture? = nil
        if let ap = auxPb, Self.isPixelBuffer10Bit(ap) == mainIs10 {
            if let pairY = makePlaneTexture(ap, plane: 0, is10Bit: mainIs10),
               let pairUV = makePlaneTexture(ap, plane: 1, is10Bit: mainIs10) {
                aY = pairY.0
                aYCv = pairY.1
                aUV = pairUV.0
                aUVCv = pairUV.1
            }
        }
        let hasAux = (aY != nil && aUV != nil && aY!.width == mY.width && aY!.height == mY.height)

        guard let drawable = layer.nextDrawable(),
              let cmdBuf = queue.makeCommandBuffer() else { return }

        let dstIsHdr = (drawable.texture.pixelFormat == .bgr10a2Unorm)
        guard let pso = dstIsHdr ? hdrPso : sdrPso else {
            if dstIsHdr {
                configureColorSpace(hdr10: false, force: true)
            }
            return
        }

        let rpd = MTLRenderPassDescriptor()
        rpd.colorAttachments[0].texture = drawable.texture
        rpd.colorAttachments[0].loadAction = .dontCare
        rpd.colorAttachments[0].storeAction = .store

        guard let enc = cmdBuf.makeRenderCommandEncoder(descriptor: rpd) else { return }
        enc.setRenderPipelineState(pso)
        var u = Uniforms(
            srcHdr: mainIs10 ? 1 : 0,
            dstHdr: dstIsHdr ? 1 : 0,
            hasAux: hasAux ? 1 : 0,
            videoW: Int32(mY.width),
            videoH: Int32(mY.height),
            dstW: Int32(drawable.texture.width),
            dstH: Int32(drawable.texture.height)
        )
        enc.setFragmentBytes(&u, length: MemoryLayout<Uniforms>.stride, index: 0)
        enc.setFragmentTexture(mY, index: 0)
        enc.setFragmentTexture(mUV, index: 1)
        enc.setFragmentTexture(hasAux ? aY : mY, index: 2)
        enc.setFragmentTexture(hasAux ? aUV : mUV, index: 3)
        enc.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        enc.endEncoding()

        cmdBuf.present(drawable)
        cmdBuf.commit()
        withExtendedLifetime((mYCv, mUVCv, aYCv, aUVCv)) {}
    }

    public func invalidate() {
        lock.lock()
        sessionEpoch &+= 1
        let oldMain = mainSession
        let oldAux = auxSession
        mainSession = nil
        auxSession = nil
        mainFormatDesc = nil
        auxFormatDesc = nil
        latestAuxBuffer = nil
        pendingMainCount = 0
        pendingRenderBusy = false
        needsMainSyncFrame = true
        needsAuxSyncFrame = true
        let cache = textureCache
        lock.unlock()

        // Invalidate outside self.lock to prevent AB-BA deadlock with in-flight VT callbacks.
        if let s = oldMain { VTDecompressionSessionInvalidate(s) }
        if let s = oldAux { VTDecompressionSessionInvalidate(s) }
        if let c = cache {
            renderQueue.async {
                CVMetalTextureCacheFlush(c, 0)
            }
        }
    }
}
