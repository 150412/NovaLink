using System.Runtime.InteropServices;
using System.Text;
using SharpGen.Runtime;
using Vortice;
using Vortice.Direct3D;
using Vortice.Direct3D11;
using Vortice.DXGI;
using Vortice.MediaFoundation;

namespace MoonShineLink.Services;

/// <summary>
/// UltraLink v8.0 Hardware-Accelerated D3D11 DXVA Video Decoder + HDR10 + True Color 4:4:4 Renderer:
/// - Decodes AV1, HEVC (Main 8-bit &amp; Main10 10-bit HDR10), and H.264 directly into GPU textures via IMFDXGIDeviceManager.
/// - Optional second DXVA decoder instance decodes Dual-Plane True Color 4:4:4 auxiliary chroma surfaces in parallel.
/// - Primary presentation: Native DXGI Flip-Model SwapChain (IDXGISwapChain3/4 FlipDiscard + AllowTearing) for
///   zero-overhead 4K 120Hz/144Hz output and true 10-bit HDR10 (R10G10B10A2_UNorm + RGB_FULL_G2084_NONE_P2020) when local
///   monitor has HDR enabled, OR GPU ACES Filmic HDR->SDR tone-mapping when local monitor is SDR.
/// - Seamless fallback presentation: Zero-copy D3D9Ex Shared Surface for WPF D3DImage (and CPU staging readback for screenshots).
/// </summary>
public sealed class D3D11HardwareVideoRenderer : IDisposable
{
    private static readonly Guid MF_SA_D3D11_AWARE = new("206b4fc8-fcf9-4c51-afe3-9764369e33a0");
    private static readonly Guid MF_LOW_LATENCY = new("9c27891a-ed7a-40e1-88e8-b22727a024ee");
    private static readonly Guid CODECAPI_AVLowLatencyMode = new("9c27891a-ed7a-40e1-88e8-b22727a024ee");
    private static readonly Guid MF_MT_MINIMUM_DISPLAY_APERTURE = new("d7388766-18fe-48c6-a177-ee894867c8c4");
    private static readonly Guid MFVideoFormat_AV1 = new("31305641-0000-0010-8000-00AA00389B71");
    private static readonly Guid MFVideoFormat_P010 = new("30313050-0000-0010-8000-00AA00389B71");
    private static readonly Guid IID_ICodecAPI = new("901db4c7-31ce-41a2-85dc-8fa0bf41b8da");
    private static readonly Guid IID_IMFShutdown = new("97ec2ea4-0e42-4937-97ac-9d6d328824e1");
    private const int MF_E_TRANSFORM_STREAM_CHANGE = unchecked((int)0xC00D6D61);

    [ComImport, Guid("901db4c7-31ce-41a2-85dc-8fa0bf41b8da"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ICodecApiRaw
    {
        [PreserveSig] int IsSupported([In] ref Guid api);
        [PreserveSig] int IsModifiable([In] ref Guid api);
        [PreserveSig] int GetParameterRange([In] ref Guid api, [Out] out object valueMin, [Out] out object valueMax, [Out] out object steppingDelta);
        [PreserveSig] int GetParameterValues([In] ref Guid api, [Out] out IntPtr values, [Out] out uint valuesCount);
        [PreserveSig] int GetDefaultValue([In] ref Guid api, [Out] out object value);
        [PreserveSig] int GetValue([In] ref Guid api, [Out] out object value);
        [PreserveSig] int SetValue([In] ref Guid api, [In] ref object value);
    }

    [ComImport, Guid("97ec2ea4-0e42-4937-97ac-9d6d328824e1"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMfShutdownRaw
    {
        [PreserveSig] int Shutdown();
        [PreserveSig] int GetShutdownStatus(out uint status);
    }

    private readonly object _renderLock = new();
    private ID3D11Device? _device;
    private ID3D11DeviceContext? _ctx;
    private ID3D11VideoDevice? _videoDev;
    private ID3D11VideoContext? _videoCtx;
    private IMFDXGIDeviceManager? _devMgr;
    private ID3D11Query? _gpuSyncQuery;
    private GpuColorPipeline? _gpuColor;

    // Main DXVA decoder
    private IMFTransform? _decoder;
    private bool _decoderProvidesSamples;
    private bool _dxvaAttached;
    private bool _seenDxgiBuffer;
    private string _codecName = "hevc";
    private bool _streamHdr10;
    private bool _streamChroma444;
    private Format _mainDecodedFmt = Format.NV12;

    // Optional Auxiliary True Color 4:4:4 DXVA decoder
    private IMFTransform? _chromaDecoder;
    private bool _chromaDecoderProvidesSamples;
    private Format _auxDecodedFmt = Format.NV12;
    private ID3D11Texture2D? _auxYuvTex;
    private ID3D11ShaderResourceView? _auxYSrv;
    private ID3D11ShaderResourceView? _auxUvSrv;
    private bool _hasValidAuxFrame;
    private int _auxVideoW, _auxVideoH;

    // Single-slice copy of main decoded NV12/P010 texture for GPU shader SRVs
    private ID3D11Texture2D? _mainYuvTex;
    private ID3D11ShaderResourceView? _mainYSrv;
    private ID3D11ShaderResourceView? _mainUvSrv;

    // Native DXGI Flip-Model SwapChain (for 4K 120Hz/144Hz + Real Windows HDR10!)
    private IDXGISwapChain1? _swapChain;
    private ID3D11RenderTargetView? _swapChainRtv;
    private IntPtr _swapChainHwnd;
    private int _swapChainW, _swapChainH;
    private bool _swapChainAllowTearing;
    private bool _swapChainHdrActive;
    private bool _localMonitorSupportsHdr;
    private volatile bool _useSwapChainOutput;
    private volatile string _scaleMode = "fill";

    // WPF D3DImage / fallback BGRA target
    private ID3D11VideoProcessorEnumerator? _vpEnum;
    private ID3D11VideoProcessor? _vp;
    private ID3D11Texture2D? _uploadNv12Tex;
    private ID3D11Texture2D? _sharedBgraTex;
    private ID3D11RenderTargetView? _sharedBgraRtv;
    private ID3D11VideoProcessorOutputView? _sharedBgraOutView;
    private ID3D11Texture2D? _stagingBgraTex;
    private int _vpInW, _vpInH, _vpOutW, _vpOutH;

    private D3D9SharedSurfaceBridge? _d3d9;
    private long _adapterLuid;
    private string _adapterName = "";
    private int _videoW, _videoH, _alignedW, _alignedH;
    private bool _disposed;

    public bool IsHardwareDecode => _dxvaAttached && _seenDxgiBuffer;
    public bool IsDxvaConfigured => _dxvaAttached;
    public bool HasD3D9SharedSurface => _d3d9 != null && _d3d9.SurfacePtr != IntPtr.Zero;
    public bool HasActiveSwapChain => _swapChain != null && _useSwapChainOutput;
    public bool IsSwapChainHdrActive => _swapChainHdrActive;
    public bool IsStreamHdr10 => _streamHdr10;
    public bool IsStreamChroma444 => _streamChroma444;
    public IntPtr D3D9SurfacePointer => _d3d9?.SurfacePtr ?? IntPtr.Zero;
    public int VideoWidth => _videoW;
    public int VideoHeight => _videoH;
    public string AdapterName => _adapterName;
    public string ActiveCodec => _codecName;

    public string BackendSummary
    {
        get
        {
            string decTag = IsHardwareDecode ? "D3D11 DXVA" : (_dxvaAttached ? "D3D11 MFT" : "D3D11 VP");
            string outTag = HasActiveSwapChain
                ? (_swapChainHdrActive ? "DXGI Flip HDR10" : "DXGI Flip")
                : (HasD3D9SharedSurface ? "D3DImage" : "GPU");
            string colorTag = (_streamHdr10 ? (_swapChainHdrActive ? " · 10-bit PQ" : " · HDR→SDR") : "")
                            + (_streamChroma444 && _hasValidAuxFrame ? " · 4:4:4真彩" : "");
            return $"{decTag} · {outTag}{colorTag}";
        }
    }

    private D3D11HardwareVideoRenderer() { }

    public static bool TryCreate(
        string codecName,
        int width,
        int height,
        out D3D11HardwareVideoRenderer? renderer,
        out string statusMessage,
        bool hdr10 = false,
        bool chroma444 = false)
    {
        renderer = null;
        statusMessage = "";
        var inst = new D3D11HardwareVideoRenderer();
        try
        {
            inst.Initialize(codecName, Math.Max(64, width), Math.Max(64, height), hdr10, chroma444);
            renderer = inst;
            statusMessage = $"{inst.BackendSummary} ({inst._adapterName})";
            return true;
        }
        catch (Exception ex)
        {
            statusMessage = ex.Message;
            try { inst.Dispose(); } catch { }
            return false;
        }
    }

    public void SetScaleMode(string mode) => _scaleMode = string.IsNullOrWhiteSpace(mode) ? "fill" : mode;
    public void SetSwapChainEnabled(bool enabled) => _useSwapChainOutput = enabled;

    private static Guid CodecNameToGuid(string codecName)
    {
        if (string.Equals(codecName, "av1", StringComparison.OrdinalIgnoreCase)) return MFVideoFormat_AV1;
        if (string.Equals(codecName, "hevc", StringComparison.OrdinalIgnoreCase) || codecName.Contains("265")) return VideoFormatGuids.Hevc;
        return VideoFormatGuids.H264;
    }

    private void Initialize(string codecName, int width, int height, bool hdr10, bool chroma444)
    {
        _codecName = string.IsNullOrWhiteSpace(codecName) ? "hevc" : codecName.Trim().ToLowerInvariant();
        _streamHdr10 = hdr10;
        _streamChroma444 = chroma444;
        _videoW = width;
        _videoH = height;
        _alignedW = width;
        _alignedH = height;

        D3D11.D3D11CreateDevice(
            null,
            DriverType.Hardware,
            DeviceCreationFlags.BgraSupport | DeviceCreationFlags.VideoSupport,
            new[] { FeatureLevel.Level_11_1, FeatureLevel.Level_11_0 },
            out _device,
            out _,
            out _ctx).CheckError();

        using (var mt = _device!.QueryInterface<ID3D11Multithread>())
        {
            mt.SetMultithreadProtected(true);
        }

        using (var dxgiDev = _device.QueryInterface<IDXGIDevice>())
        using (var adapter = dxgiDev.GetAdapter())
        {
            var desc = adapter.Description;
            _adapterName = (desc.Description ?? "GPU").Trim();
            _adapterLuid = PackLuid(desc.Luid);
        }

        _videoDev = _device.QueryInterface<ID3D11VideoDevice>();
        _videoCtx = _ctx!.QueryInterface<ID3D11VideoContext>();
        _gpuSyncQuery = _device.CreateQuery(new QueryDescription(QueryType.Event));
        try { _gpuColor = new GpuColorPipeline(_device); } catch { _gpuColor = null; }

        _devMgr = MediaFactory.MFCreateDXGIDeviceManager();
        _devMgr.ResetDevice(_device);

        try { _d3d9 = D3D9SharedSurfaceBridge.TryCreate(_adapterLuid); }
        catch { _d3d9 = null; }

        Guid inSub = CodecNameToGuid(_codecName);
        _decoder = CreateDecoderMft(inSub, out _dxvaAttached);
        ConfigureDecoderTypes(_decoder, inSub, width, height, _streamHdr10, out _mainDecodedFmt, out _decoderProvidesSamples, updateVideoDims: true);
        _decoder.ProcessMessage(TMessageType.MessageNotifyBeginStreaming, UIntPtr.Zero);
        _decoder.ProcessMessage(TMessageType.MessageNotifyStartOfStream, UIntPtr.Zero);

        if (_streamChroma444)
        {
            TryInitChromaDecoderLocked(inSub, width, height, _streamHdr10);
        }

        EnsureVideoProcessorAndTargets(_alignedW, _alignedH, _videoW, _videoH, out _);
    }

    private void TryInitChromaDecoderLocked(Guid inSub, int width, int height, bool hdr10)
    {
        if (_chromaDecoder != null) { ReleaseDecoderMft(_chromaDecoder); _chromaDecoder = null; }
        _hasValidAuxFrame = false;
        _auxVideoW = 0;
        _auxVideoH = 0;
        try
        {
            _chromaDecoder = CreateDecoderMft(inSub, out _);
            ConfigureDecoderTypes(_chromaDecoder, inSub, width, height, hdr10, out _auxDecodedFmt, out _chromaDecoderProvidesSamples, updateVideoDims: false);
            _chromaDecoder.ProcessMessage(TMessageType.MessageNotifyBeginStreaming, UIntPtr.Zero);
            _chromaDecoder.ProcessMessage(TMessageType.MessageNotifyStartOfStream, UIntPtr.Zero);
        }
        catch
        {
            if (_chromaDecoder != null) { ReleaseDecoderMft(_chromaDecoder); _chromaDecoder = null; }
        }
    }

    /// <summary>
    /// Live mid-stream reconfiguration when remote host switches codec (AV1/HEVC/H.264), HDR10, or True Color 4:4:4
    /// via MSG_RECONFIG — ZERO reconnect required!
    /// </summary>
    public void ReconfigureStreamIfNeeded(string codecName, bool hdr10, bool chroma444)
    {
        string normCodec = string.IsNullOrWhiteSpace(codecName) ? _codecName : codecName.Trim().ToLowerInvariant();
        lock (_renderLock)
        {
            if (_disposed || _device == null) return;
            bool codecChanged = !string.Equals(normCodec, _codecName, StringComparison.OrdinalIgnoreCase);
            bool hdrChanged = hdr10 != _streamHdr10;
            bool c444Changed = chroma444 != _streamChroma444;
            if (!codecChanged && !hdrChanged && !c444Changed) return;

            _codecName = normCodec;
            _streamHdr10 = hdr10;
            _streamChroma444 = chroma444;
            Guid inSub = CodecNameToGuid(_codecName);

            if (codecChanged || hdrChanged)
            {
                if (_decoder != null) { ReleaseDecoderMft(_decoder); _decoder = null; }
                _decoder = CreateDecoderMft(inSub, out _dxvaAttached);
                ConfigureDecoderTypes(_decoder, inSub, _videoW, _videoH, _streamHdr10, out _mainDecodedFmt, out _decoderProvidesSamples, updateVideoDims: true);
                _decoder.ProcessMessage(TMessageType.MessageNotifyBeginStreaming, UIntPtr.Zero);
                _decoder.ProcessMessage(TMessageType.MessageNotifyStartOfStream, UIntPtr.Zero);
                ReleaseMainYuvTexLocked();
                _hasValidAuxFrame = false;
                _auxVideoW = 0;
                _auxVideoH = 0;
            }

            if (_streamChroma444)
            {
                if (codecChanged || hdrChanged || _chromaDecoder == null)
                {
                    TryInitChromaDecoderLocked(inSub, _videoW, _videoH, _streamHdr10);
                    ReleaseAuxYuvTexLocked();
                }
            }
            else
            {
                if (_chromaDecoder != null) { ReleaseDecoderMft(_chromaDecoder); _chromaDecoder = null; }
                ReleaseAuxYuvTexLocked();
                _hasValidAuxFrame = false;
                _auxVideoW = 0;
                _auxVideoH = 0;
            }

            if (hdrChanged && _swapChainHwnd != IntPtr.Zero && _swapChainW > 0 && _swapChainH > 0)
            {
                RecreateSwapChainLocked(_swapChainHwnd, _swapChainW, _swapChainH);
            }
        }
    }

    public bool AttachSwapChain(IntPtr hwnd, int width, int height)
    {
        lock (_renderLock)
        {
            if (_disposed || _device == null || hwnd == IntPtr.Zero) return false;
            return RecreateSwapChainLocked(hwnd, Math.Max(64, width), Math.Max(64, height));
        }
    }

    public void ResizeSwapChain(int width, int height)
    {
        lock (_renderLock)
        {
            if (_disposed || _swapChain == null || width < 16 || height < 16) return;
            if (width == _swapChainW && height == _swapChainH) return;
            try
            {
                _ctx?.UnsetRenderTargets();
                _swapChainRtv?.Dispose(); _swapChainRtv = null;
                var scFlags = _swapChainAllowTearing ? SwapChainFlags.AllowTearing : SwapChainFlags.None;
                Format fmt = _swapChainHdrActive ? Format.R10G10B10A2_UNorm : Format.B8G8R8A8_UNorm;
                _swapChain.ResizeBuffers(3, (uint)width, (uint)height, fmt, scFlags);
                using var backBuf = _swapChain.GetBuffer<ID3D11Texture2D>(0);
                _swapChainRtv = _device!.CreateRenderTargetView(backBuf);
                _swapChainW = width;
                _swapChainH = height;
            }
            catch
            {
                if (_swapChainHwnd != IntPtr.Zero)
                    RecreateSwapChainLocked(_swapChainHwnd, width, height);
            }
        }
    }

    public void DetachSwapChain()
    {
        lock (_renderLock)
        {
            ReleaseSwapChainLocked();
            _swapChainHwnd = IntPtr.Zero;
        }
    }

    private bool RecreateSwapChainLocked(IntPtr hwnd, int width, int height)
    {
        ReleaseSwapChainLocked();
        if (_device == null || hwnd == IntPtr.Zero) return false;

        try
        {
            using var dxgiDev = _device.QueryInterface<IDXGIDevice>();
            using var adapter = dxgiDev.GetAdapter();
            using var factory2 = adapter.GetParent<IDXGIFactory2>();

            bool allowTearing = false;
            try
            {
                using var factory5 = factory2.QueryInterfaceOrNull<IDXGIFactory5>();
                if (factory5 != null) allowTearing = factory5.PresentAllowTearing;
            }
            catch { }

            // Probe if the target monitor has Windows HDR active
            bool monHdr = false;
            try
            {
                for (uint oi = 0; adapter.EnumOutputs(oi, out IDXGIOutput? o).Success; oi++)
                {
                    if (o == null) continue;
                    using (o)
                    {
                        using var o6 = o.QueryInterfaceOrNull<IDXGIOutput6>();
                        if (o6 != null && o6.Description1.ColorSpace == ColorSpaceType.RgbFullG2084NoneP2020)
                        {
                            monHdr = true;
                            break;
                        }
                    }
                }
            }
            catch { }
            _localMonitorSupportsHdr = monHdr;

            bool wantHdrSc = _streamHdr10 && monHdr;
            Format scFmt = wantHdrSc ? Format.R10G10B10A2_UNorm : Format.B8G8R8A8_UNorm;

            var scDesc = new SwapChainDescription1
            {
                Width = (uint)width,
                Height = (uint)height,
                Format = scFmt,
                Stereo = false,
                SampleDescription = new SampleDescription(1, 0),
                BufferUsage = Usage.RenderTargetOutput,
                BufferCount = 3,
                Scaling = Scaling.Stretch,
                SwapEffect = SwapEffect.FlipDiscard,
                AlphaMode = AlphaMode.Ignore,
                Flags = allowTearing ? SwapChainFlags.AllowTearing : SwapChainFlags.None
            };

            _swapChain = factory2.CreateSwapChainForHwnd(_device, hwnd, scDesc);
            try { factory2.MakeWindowAssociation(hwnd, WindowAssociationFlags.IgnoreAltEnter); } catch { }

            bool hdrConfigured = false;
            if (wantHdrSc)
            {
                try
                {
                    using var sc3 = _swapChain.QueryInterfaceOrNull<IDXGISwapChain3>();
                    if (sc3 != null && (sc3.CheckColorSpaceSupport(ColorSpaceType.RgbFullG2084NoneP2020) & SwapChainColorSpaceSupportFlags.Present) != 0)
                    {
                        sc3.SetColorSpace1(ColorSpaceType.RgbFullG2084NoneP2020);
                        hdrConfigured = true;
                    }
                    using var sc4 = _swapChain.QueryInterfaceOrNull<IDXGISwapChain4>();
                    if (sc4 != null && hdrConfigured)
                    {
                        var meta = new HdrMetadataHdr10
                        {
                            RedPrimary = new ushort[] { 35400, 14600 },     // Rec.2020
                            GreenPrimary = new ushort[] { 8500, 39850 },
                            BluePrimary = new ushort[] { 6550, 2300 },
                            WhitePoint = new ushort[] { 15635, 16450 },     // D65
                            MaxMasteringLuminance = 1000,
                            MinMasteringLuminance = 50,                     // 0.005 nits
                            MaxContentLightLevel = 1000,
                            MaxFrameAverageLightLevel = 400
                        };
                        sc4.SetHDRMetaData(HdrMetadataType.Hdr10, meta);
                    }
                }
                catch { hdrConfigured = false; }
            }

            using var backBuf = _swapChain.GetBuffer<ID3D11Texture2D>(0);
            _swapChainRtv = _device.CreateRenderTargetView(backBuf);
            _swapChainHwnd = hwnd;
            _swapChainW = width;
            _swapChainH = height;
            _swapChainAllowTearing = allowTearing;
            _swapChainHdrActive = hdrConfigured;
            return true;
        }
        catch
        {
            ReleaseSwapChainLocked();
            return false;
        }
    }

    private void ReleaseSwapChainLocked()
    {
        try { _ctx?.UnsetRenderTargets(); } catch { }
        try { _swapChainRtv?.Dispose(); } catch { } _swapChainRtv = null;
        try { _swapChain?.Dispose(); } catch { } _swapChain = null;
        _swapChainW = 0; _swapChainH = 0;
        _swapChainHdrActive = false;
    }

    private IMFTransform CreateDecoderMft(Guid subtype, out bool dxvaAttached)
    {
        dxvaAttached = false;
        var inInfo = new RegisterTypeInfo { GuidMajorType = MediaTypeGuids.Video, GuidSubtype = subtype };

        uint flags = (uint)(EnumFlag.EnumFlagSyncmft | EnumFlag.EnumFlagAsyncmft | EnumFlag.EnumFlagHardware | EnumFlag.EnumFlagLocalmft | EnumFlag.EnumFlagSortandfilter);
        MediaFactory.MFTEnumEx(TransformCategoryGuids.VideoDecoder, flags, inInfo, null, out IntPtr ptrArr, out uint count);
        if (count == 0 || ptrArr == IntPtr.Zero)
        {
            if (ptrArr != IntPtr.Zero) Marshal.FreeCoTaskMem(ptrArr);
            throw new InvalidOperationException($"未找到可用的 {subtype} 解码器");
        }

        var activates = new List<IMFActivate>((int)count);
        for (int i = 0; i < count; i++)
        {
            activates.Add(new IMFActivate(Marshal.ReadIntPtr(ptrArr, i * IntPtr.Size)));
        }
        Marshal.FreeCoTaskMem(ptrArr);

        IMFTransform? chosen = null;
        Exception? lastErr = null;
        try
        {
            for (int pass = 0; pass < 2 && chosen == null; pass++)
            {
                foreach (var act in activates)
                {
                    IMFTransform? mft = null;
                    try
                    {
                        mft = act.ActivateObject<IMFTransform>();
                        bool d3d11Aware = false;
                        try
                        {
                            using var attrs = mft.Attributes;
                            try { d3d11Aware = attrs.GetUInt32(MF_SA_D3D11_AWARE) != 0; } catch { }
                            try { attrs.Set(MF_LOW_LATENCY, 1u); } catch { }
                        }
                        catch { }

                        if (pass == 0 && !d3d11Aware)
                        {
                            ReleaseDecoderMft(mft);
                            mft = null;
                            continue;
                        }

                        bool bound = false;
                        if (_devMgr != null && (d3d11Aware || pass == 0))
                        {
                            try
                            {
                                mft.ProcessMessage(TMessageType.MessageSetD3DManager, (UIntPtr)(ulong)_devMgr.NativePointer);
                                bound = true;
                            }
                            catch { bound = false; }
                        }

                        if (pass == 0 && !bound)
                        {
                            ReleaseDecoderMft(mft);
                            mft = null;
                            continue;
                        }

                        try
                        {
                            if (mft.QueryInterface(IID_ICodecAPI, out IntPtr pApi).Success && pApi != IntPtr.Zero)
                            {
                                try
                                {
                                    var api = (ICodecApiRaw)Marshal.GetObjectForIUnknown(pApi);
                                    try
                                    {
                                        Guid gLow = CODECAPI_AVLowLatencyMode;
                                        object vTrue = true;
                                        api.SetValue(ref gLow, ref vTrue);
                                    }
                                    catch { }
                                    finally { try { Marshal.FinalReleaseComObject(api); } catch { } }
                                }
                                finally { try { Marshal.Release(pApi); } catch { } }
                            }
                        }
                        catch { }

                        dxvaAttached = bound;
                        chosen = mft;
                        break;
                    }
                    catch (Exception ex)
                    {
                        lastErr = ex;
                        if (mft != null) ReleaseDecoderMft(mft);
                    }
                }
            }
        }
        finally
        {
            foreach (var act in activates) try { act.Dispose(); } catch { }
        }

        if (chosen == null)
            throw new InvalidOperationException($"激活 MediaFoundation 解码器失败: {lastErr?.Message ?? "unknown"}");
        return chosen;
    }

    private void ConfigureDecoderTypes(
        IMFTransform decoder,
        Guid inSub,
        int width,
        int height,
        bool preferP010,
        out Format outFmt,
        out bool providesSamples,
        bool updateVideoDims)
    {
        ulong Pack(uint hi, uint lo) => ((ulong)hi << 32) | lo;

        using var inMt = MediaFactory.MFCreateMediaType();
        inMt.Set(MediaTypeAttributeKeys.MajorType, MediaTypeGuids.Video);
        inMt.Set(MediaTypeAttributeKeys.Subtype, inSub);
        inMt.Set(MediaTypeAttributeKeys.FrameSize, Pack((uint)width, (uint)height));
        decoder.SetInputType(0, inMt, 0);

        ConfigureDecoderOutput(decoder, preferP010, out outFmt, out providesSamples, updateVideoDims);
    }

    private void ConfigureDecoderOutput(
        IMFTransform decoder,
        bool preferP010,
        out Format outFmt,
        out bool providesSamples,
        bool updateVideoDims)
    {
        outFmt = Format.NV12;
        providesSamples = false;
        Guid firstChoice = preferP010 ? MFVideoFormat_P010 : VideoFormatGuids.NV12;
        Guid secondChoice = preferP010 ? VideoFormatGuids.NV12 : MFVideoFormat_P010;

        foreach (Guid target in new[] { firstChoice, secondChoice })
        {
            for (uint i = 0; i < 24; i++)
            {
                try
                {
                    using var avail = decoder.GetOutputAvailableType(0, (int)i);
                    if (avail.GetGUID(MediaTypeAttributeKeys.Subtype) != target) continue;
                    decoder.SetOutputType(0, avail, 0);
                    outFmt = target == MFVideoFormat_P010 ? Format.P010 : Format.NV12;

                    ulong fs = avail.GetUInt64(MediaTypeAttributeKeys.FrameSize);
                    int fw = (int)(fs >> 32);
                    int fh = (int)(fs & 0xFFFFFFFF);
                    if (fw > 0 && fh > 0)
                    {
                        int visW = fw, visH = fh;
                        try
                        {
                            byte[] ap = avail.GetBlob(MF_MT_MINIMUM_DISPLAY_APERTURE);
                            if (ap != null && ap.Length >= 16)
                            {
                                int apW = BitConverter.ToInt32(ap, 8);
                                int apH = BitConverter.ToInt32(ap, 12);
                                if (apW > 0 && apW <= fw && apH > 0 && apH <= fh) { visW = apW; visH = apH; }
                            }
                        }
                        catch { }

                        if (updateVideoDims)
                        {
                            _alignedW = fw;
                            _alignedH = fh;
                            _videoW = visW;
                            _videoH = visH;
                        }
                        else
                        {
                            _auxVideoW = visW;
                            _auxVideoH = visH;
                        }
                    }

                    var osi = decoder.GetOutputStreamInfo(0);
                    providesSamples = (((int)osi.Flags) & 0x300) != 0;
                    return;
                }
                catch { break; }
            }
        }
    }

    private void EnsureMainYuvTexLocked(int w, int h, Format fmt)
    {
        if (_mainYuvTex != null && _mainYuvTex.Description.Width == (uint)w && _mainYuvTex.Description.Height == (uint)h && _mainYuvTex.Description.Format == fmt)
            return;
        ReleaseMainYuvTexLocked();
        _mainYuvTex = _device!.CreateTexture2D(new Texture2DDescription
        {
            Width = (uint)w, Height = (uint)h, MipLevels = 1, ArraySize = 1,
            Format = fmt, SampleDescription = new SampleDescription(1, 0),
            Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource
        });
        Format yFmt = fmt == Format.P010 ? Format.R16_UNorm : Format.R8_UNorm;
        Format uvFmt = fmt == Format.P010 ? Format.R16G16_UNorm : Format.R8G8_UNorm;
        _mainYSrv = _device.CreateShaderResourceView(_mainYuvTex, new ShaderResourceViewDescription
        {
            Format = yFmt, ViewDimension = ShaderResourceViewDimension.Texture2D,
            Texture2D = new Texture2DShaderResourceView { MipLevels = 1 }
        });
        _mainUvSrv = _device.CreateShaderResourceView(_mainYuvTex, new ShaderResourceViewDescription
        {
            Format = uvFmt, ViewDimension = ShaderResourceViewDimension.Texture2D,
            Texture2D = new Texture2DShaderResourceView { MipLevels = 1 }
        });
    }

    private void EnsureAuxYuvTexLocked(int w, int h, Format fmt)
    {
        if (_auxYuvTex != null && _auxYuvTex.Description.Width == (uint)w && _auxYuvTex.Description.Height == (uint)h && _auxYuvTex.Description.Format == fmt)
            return;
        ReleaseAuxYuvTexLocked();
        _auxYuvTex = _device!.CreateTexture2D(new Texture2DDescription
        {
            Width = (uint)w, Height = (uint)h, MipLevels = 1, ArraySize = 1,
            Format = fmt, SampleDescription = new SampleDescription(1, 0),
            Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource
        });
        Format yFmt = fmt == Format.P010 ? Format.R16_UNorm : Format.R8_UNorm;
        Format uvFmt = fmt == Format.P010 ? Format.R16G16_UNorm : Format.R8G8_UNorm;
        _auxYSrv = _device.CreateShaderResourceView(_auxYuvTex, new ShaderResourceViewDescription
        {
            Format = yFmt, ViewDimension = ShaderResourceViewDimension.Texture2D,
            Texture2D = new Texture2DShaderResourceView { MipLevels = 1 }
        });
        _auxUvSrv = _device.CreateShaderResourceView(_auxYuvTex, new ShaderResourceViewDescription
        {
            Format = uvFmt, ViewDimension = ShaderResourceViewDimension.Texture2D,
            Texture2D = new Texture2DShaderResourceView { MipLevels = 1 }
        });
    }

    private void ReleaseMainYuvTexLocked()
    {
        try { _mainYSrv?.Dispose(); } catch { } _mainYSrv = null;
        try { _mainUvSrv?.Dispose(); } catch { } _mainUvSrv = null;
        try { _mainYuvTex?.Dispose(); } catch { } _mainYuvTex = null;
    }

    private void ReleaseAuxYuvTexLocked()
    {
        try { _auxYSrv?.Dispose(); } catch { } _auxYSrv = null;
        try { _auxUvSrv?.Dispose(); } catch { } _auxUvSrv = null;
        try { _auxYuvTex?.Dispose(); } catch { } _auxYuvTex = null;
    }

    private void EnsureVideoProcessorAndTargets(int inW, int inH, int outW, int outH, out bool surfaceChanged)
    {
        surfaceChanged = false;
        inW = Math.Max(16, inW); inH = Math.Max(16, inH);
        outW = Math.Max(16, outW); outH = Math.Max(16, outH);

        if (_vp != null && _sharedBgraTex != null && _vpInW == inW && _vpInH == inH && _vpOutW == outW && _vpOutH == outH)
            return;

        _sharedBgraRtv?.Dispose(); _sharedBgraRtv = null;
        _sharedBgraOutView?.Dispose(); _sharedBgraOutView = null;
        _vp?.Dispose(); _vp = null;
        _vpEnum?.Dispose(); _vpEnum = null;
        _uploadNv12Tex?.Dispose(); _uploadNv12Tex = null;
        _stagingBgraTex?.Dispose(); _stagingBgraTex = null;
        _d3d9?.ReleaseSurface();
        _sharedBgraTex?.Dispose(); _sharedBgraTex = null;

        var vpDesc = new VideoProcessorContentDescription
        {
            InputFrameFormat = VideoFrameFormat.Progressive,
            InputFrameRate = new Rational(120, 1),
            InputWidth = (uint)inW, InputHeight = (uint)inH,
            OutputFrameRate = new Rational(120, 1),
            OutputWidth = (uint)outW, OutputHeight = (uint)outH,
            Usage = VideoUsage.OptimalSpeed
        };
        _vpEnum = _videoDev!.CreateVideoProcessorEnumerator(vpDesc);
        _vp = _videoDev.CreateVideoProcessor(_vpEnum, 0);

        try
        {
            _videoCtx!.VideoProcessorSetStreamColorSpace(_vp, 0, new VideoProcessorColorSpace
            {
                Usage = 0, RGB_Range = 0, YCbCr_Matrix = 1, YCbCr_xvYCC = 0, Nominal_Range = 1
            });
            _videoCtx.VideoProcessorSetOutputColorSpace(_vp, new VideoProcessorColorSpace
            {
                Usage = 0, RGB_Range = 0, YCbCr_Matrix = 1, YCbCr_xvYCC = 0, Nominal_Range = 2
            });
            _videoCtx.VideoProcessorSetStreamAutoProcessingMode(_vp, 0, false);
            _videoCtx.VideoProcessorSetStreamSourceRect(_vp, 0, true, new RawRect(0, 0, outW, outH));
            _videoCtx.VideoProcessorSetStreamDestRect(_vp, 0, true, new RawRect(0, 0, outW, outH));
        }
        catch { }

        var miscFlags = _d3d9 != null ? ResourceOptionFlags.Shared : ResourceOptionFlags.None;
        _sharedBgraTex = _device!.CreateTexture2D(new Texture2DDescription
        {
            Width = (uint)outW, Height = (uint)outH, MipLevels = 1, ArraySize = 1,
            Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0),
            Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource,
            MiscFlags = miscFlags
        });

        _sharedBgraRtv = _device.CreateRenderTargetView(_sharedBgraTex);
        _sharedBgraOutView = _videoDev.CreateVideoProcessorOutputView(
            _sharedBgraTex, _vpEnum,
            new VideoProcessorOutputViewDescription { ViewDimension = VideoProcessorOutputViewDimension.Texture2D });

        if (_d3d9 != null)
        {
            try
            {
                using var dxgiRes = _sharedBgraTex.QueryInterface<IDXGIResource>();
                IntPtr sharedHandle = dxgiRes.SharedHandle;
                if (sharedHandle != IntPtr.Zero && _d3d9.OpenSharedTexture((uint)outW, (uint)outH, sharedHandle))
                {
                    surfaceChanged = true;
                }
                else
                {
                    _d3d9.Dispose();
                    _d3d9 = null;
                }
            }
            catch
            {
                try { _d3d9?.Dispose(); } catch { }
                _d3d9 = null;
            }
        }

        _vpInW = inW; _vpInH = inH; _vpOutW = outW; _vpOutH = outH;
    }

    private bool DrainAuxDecoderOutputsLocked()
    {
        if (_chromaDecoder == null) return false;
        bool decodedAny = false;
        for (int drain = 0; drain < 4; drain++)
        {
            IMFSample? allocSample = null;
            IMFMediaBuffer? allocBuf = null;
            if (!_chromaDecoderProvidesSamples)
            {
                int aw = Math.Max(_videoW, _alignedW);
                int ah = Math.Max(_videoH, _alignedH);
                var osi = _chromaDecoder.GetOutputStreamInfo(0);
                allocSample = MediaFactory.MFCreateSample();
                allocBuf = MediaFactory.MFCreateMemoryBuffer(Math.Max(osi.Size, aw * ah * 3));
                allocSample.AddBuffer(allocBuf);
            }

            var odb = new OutputDataBuffer { StreamID = 0, Sample = allocSample };
            var hr = _chromaDecoder.ProcessOutput(ProcessOutputFlags.None, 1, ref odb, out _);
            if (hr.Code == MF_E_TRANSFORM_STREAM_CHANGE)
            {
                allocBuf?.Dispose(); allocSample?.Dispose();
                ConfigureDecoderOutput(_chromaDecoder, _streamHdr10, out _auxDecodedFmt, out _chromaDecoderProvidesSamples, updateVideoDims: false);
                continue;
            }
            if (!hr.Success || odb.Sample == null)
            {
                allocBuf?.Dispose(); allocSample?.Dispose();
                break;
            }

            try
            {
                if (CopySampleIntoYuvTextureLocked(odb.Sample, _auxDecodedFmt, isAux: true, out int auxTexW, out int auxTexH))
                {
                    if (_auxVideoW <= 0 || _auxVideoH <= 0)
                    {
                        _auxVideoW = auxTexW;
                        _auxVideoH = auxTexH;
                    }
                    _hasValidAuxFrame = true;
                    decodedAny = true;
                }
            }
            finally
            {
                if (!ReferenceEquals(odb.Sample, allocSample)) try { odb.Sample.Dispose(); } catch { }
                allocBuf?.Dispose(); allocSample?.Dispose();
            }
        }
        return decodedAny;
    }

    private bool DrainMainDecoderOutputsLocked(ref bool surfaceChanged)
    {
        if (_decoder == null) return false;
        bool renderedAny = false;
        for (int drain = 0; drain < 6; drain++)
        {
            IMFSample? allocSample = null;
            IMFMediaBuffer? allocBuf = null;
            if (!_decoderProvidesSamples)
            {
                int aw = Math.Max(_videoW, _alignedW);
                int ah = Math.Max(_videoH, _alignedH);
                var osi = _decoder.GetOutputStreamInfo(0);
                allocSample = MediaFactory.MFCreateSample();
                allocBuf = MediaFactory.MFCreateMemoryBuffer(Math.Max(osi.Size, aw * ah * 3));
                allocSample.AddBuffer(allocBuf);
            }

            var odb = new OutputDataBuffer { StreamID = 0, Sample = allocSample };
            var hr = _decoder.ProcessOutput(ProcessOutputFlags.None, 1, ref odb, out _);
            if (hr.Code == MF_E_TRANSFORM_STREAM_CHANGE)
            {
                allocBuf?.Dispose(); allocSample?.Dispose();
                int prevW = _videoW, prevH = _videoH;
                ConfigureDecoderOutput(_decoder, _streamHdr10, out _mainDecodedFmt, out _decoderProvidesSamples, updateVideoDims: true);
                if (_videoW != prevW || _videoH != prevH)
                {
                    // Resolution changed mid-stream: invalidate stale Aux 4:4:4 chroma so old-res UV is NEVER blended!
                    _hasValidAuxFrame = false;
                    _auxVideoW = 0;
                    _auxVideoH = 0;
                    if (_chromaDecoder != null)
                    {
                        try { _chromaDecoder.ProcessMessage(TMessageType.MessageCommandFlush, UIntPtr.Zero); } catch { }
                    }
                }
                continue;
            }
            if (!hr.Success || odb.Sample == null)
            {
                allocBuf?.Dispose(); allocSample?.Dispose();
                break;
            }

            try
            {
                if (RenderDecodedSampleLocked(odb.Sample, out bool changedThisFrame))
                {
                    renderedAny = true;
                    if (changedThisFrame) surfaceChanged = true;
                }
            }
            finally
            {
                if (!ReferenceEquals(odb.Sample, allocSample)) try { odb.Sample.Dispose(); } catch { }
                allocBuf?.Dispose(); allocSample?.Dispose();
            }
        }
        return renderedAny;
    }

    /// <summary>
    /// Decodes an auxiliary True Color 4:4:4 chroma-detail frame into GPU VRAM (_auxYuvTex)
    /// so the subsequent/current Main frame combines with pixel-exact 4:4:4 chroma!
    /// </summary>
    public bool DecodeAuxChromaFrame(byte[] payload)
    {
        lock (_renderLock)
        {
            if (_disposed || _device == null || _ctx == null) return false;
            if (_chromaDecoder == null)
            {
                if (!_streamChroma444) _streamChroma444 = true;
                TryInitChromaDecoderLocked(CodecNameToGuid(_codecName), _videoW, _videoH, _streamHdr10);
                if (_chromaDecoder == null) return false;
            }

            using var inSample = MediaFactory.MFCreateSample();
            using var inBuf = MediaFactory.MFCreateMemoryBuffer(payload.Length);
            inBuf.Lock(out IntPtr pIn, out _, out _);
            Marshal.Copy(payload, 0, pIn, payload.Length);
            inBuf.Unlock();
            inBuf.CurrentLength = payload.Length;
            inSample.AddBuffer(inBuf);

            bool fed = false;
            try
            {
                _chromaDecoder.ProcessInput(0, inSample, 0);
                fed = true;
            }
            catch
            {
                // Drain output first in case MFT returned MF_E_NOTACCEPTING, then retry once
                DrainAuxDecoderOutputsLocked();
                try
                {
                    _chromaDecoder.ProcessInput(0, inSample, 0);
                    fed = true;
                }
                catch { return false; }
            }
            if (!fed) return false;

            return DrainAuxDecoderOutputsLocked();
        }
    }

    public bool DecodeAndRenderFrame(byte[] annexB, out int outWidth, out int outHeight, out IntPtr d3d9Surface, out bool surfaceChanged)
    {
        outWidth = _videoW;
        outHeight = _videoH;
        d3d9Surface = IntPtr.Zero;
        surfaceChanged = false;

        lock (_renderLock)
        {
            if (_disposed || _decoder == null || _device == null || _ctx == null || _videoDev == null || _videoCtx == null)
                return false;

            using var inSample = MediaFactory.MFCreateSample();
            using var inBuf = MediaFactory.MFCreateMemoryBuffer(annexB.Length);
            inBuf.Lock(out IntPtr pIn, out _, out _);
            Marshal.Copy(annexB, 0, pIn, annexB.Length);
            inBuf.Unlock();
            inBuf.CurrentLength = annexB.Length;
            inSample.AddBuffer(inBuf);

            bool preRendered = false;
            try
            {
                _decoder.ProcessInput(0, inSample, 0);
            }
            catch
            {
                // Drain pending DXVA output buffers (e.g. MF_E_NOTACCEPTING) and retry so P-frames are never dropped!
                preRendered = DrainMainDecoderOutputsLocked(ref surfaceChanged);
                try
                {
                    _decoder.ProcessInput(0, inSample, 0);
                }
                catch { return preRendered; }
            }

            bool renderedAny = DrainMainDecoderOutputsLocked(ref surfaceChanged) || preRendered;

            if (renderedAny)
            {
                outWidth = _videoW;
                outHeight = _videoH;
                d3d9Surface = _d3d9?.SurfacePtr ?? IntPtr.Zero;
            }
            return renderedAny;
        }
    }

    private bool CopySampleIntoYuvTextureLocked(IMFSample sample, Format expectedFmt, bool isAux, out int texW, out int texH)
    {
        texW = 0; texH = 0;
        if (_device == null || _ctx == null) return false;

        using var buf = sample.GetBufferByIndex(0);
        IMFDXGIBuffer? dxgiBuf = null;
        try { dxgiBuf = buf.QueryInterfaceOrNull<IMFDXGIBuffer>(); } catch { }

        if (dxgiBuf != null)
        {
            using (dxgiBuf)
            {
                IntPtr pTex = dxgiBuf.GetResource(typeof(ID3D11Texture2D).GUID);
                if (pTex == IntPtr.Zero) return false;
                using var srcTex = new ID3D11Texture2D(pTex);
                uint subIdx = (uint)dxgiBuf.SubresourceIndex;
                var td = srcTex.Description;
                texW = (int)td.Width;
                texH = (int)td.Height;
                if (!isAux) _seenDxgiBuffer = true;

                Format fmt = td.Format == Format.P010 ? Format.P010 : Format.NV12;
                if (isAux)
                {
                    EnsureAuxYuvTexLocked(texW, texH, fmt);
                    _ctx.CopySubresourceRegion(_auxYuvTex!, 0, 0, 0, 0, srcTex, subIdx);
                }
                else
                {
                    _mainDecodedFmt = fmt;
                    EnsureMainYuvTexLocked(texW, texH, fmt);
                    _ctx.CopySubresourceRegion(_mainYuvTex!, 0, 0, 0, 0, srcTex, subIdx);
                }
                return true;
            }
        }

        // CPU buffer upload fallback (NV12 or P010)
        using var contig = sample.ConvertToContiguousBuffer();
        contig.Lock(out IntPtr pRaw, out _, out int curLen);
        try
        {
            int w = Math.Max(_videoW, _alignedW);
            int h = Math.Max(_videoH, _alignedH);
            int bpp = expectedFmt == Format.P010 ? 2 : 1;
            int rowPitch = w * bpp;
            if (w <= 0 || h <= 0 || curLen < rowPitch * h + rowPitch * ((h + 1) / 2)) return false;

            texW = w; texH = h;
            if (isAux)
            {
                EnsureAuxYuvTexLocked(w, h, expectedFmt);
                _ctx.UpdateSubresource(_auxYuvTex!, 0, null, pRaw, (uint)rowPitch, 0);
            }
            else
            {
                EnsureMainYuvTexLocked(w, h, expectedFmt);
                _ctx.UpdateSubresource(_mainYuvTex!, 0, null, pRaw, (uint)rowPitch, 0);
            }
            return true;
        }
        finally { contig.Unlock(); }
    }

    private bool IsAuxMatchingMainLocked(int outW, int outH, int texW, int texH)
    {
        if (!_streamChroma444 || !_hasValidAuxFrame || _auxYSrv == null || _auxUvSrv == null || _auxYuvTex == null)
            return false;
        if (_auxYuvTex.Description.Width < (uint)outW || _auxYuvTex.Description.Height < (uint)outH)
            return false;
        if (_auxVideoW > 0 && _auxVideoH > 0)
            return _auxVideoW == outW && _auxVideoH == outH;
        return Math.Abs((int)_auxYuvTex.Description.Width - texW) <= 64
            && Math.Abs((int)_auxYuvTex.Description.Height - texH) <= 64;
    }

    private bool RenderDecodedSampleLocked(IMFSample sample, out bool surfaceChanged)
    {
        surfaceChanged = false;
        if (_device == null || _ctx == null || _videoDev == null || _videoCtx == null) return false;

        bool needShader = _gpuColor != null && (_useSwapChainOutput || _streamHdr10 || _mainDecodedFmt == Format.P010 || (_streamChroma444 && _hasValidAuxFrame));

        if (needShader)
        {
            if (!CopySampleIntoYuvTextureLocked(sample, _mainDecodedFmt, isAux: false, out int texW, out int texH))
                return false;

            int outW = Math.Min(_videoW > 0 ? _videoW : texW, texW);
            int outH = Math.Min(_videoH > 0 ? _videoH : texH, texH);
            _videoW = outW;
            _videoH = outH;

            bool srcHdrP010 = _streamHdr10 || _mainDecodedFmt == Format.P010;
            bool use444 = IsAuxMatchingMainLocked(outW, outH, texW, texH);

            // Path A: Direct Native DXGI Flip-Model SwapChain (4K 120Hz/144Hz AllowTearing + Real HDR10!)
            if (_useSwapChainOutput && _swapChain != null && _swapChainRtv != null)
            {
                _gpuColor!.Present(
                    _ctx, _mainYSrv!, _mainUvSrv!,
                    use444 ? _auxYSrv : null, use444 ? _auxUvSrv : null,
                    _swapChainRtv, _swapChainW, _swapChainH,
                    outW, outH, texW, texH,
                    srcHdrP010, _swapChainHdrActive, use444, _scaleMode);
                _swapChain.Present(0, _swapChainAllowTearing ? PresentFlags.AllowTearing : PresentFlags.None);
                return true;
            }

            // Path B: WPF D3DImage Shared BGRA Surface (with ACES HDR->SDR tone-map & True Color 4:4:4!)
            EnsureVideoProcessorAndTargets(texW, texH, outW, outH, out surfaceChanged);
            if (_sharedBgraRtv != null)
            {
                _gpuColor!.Present(
                    _ctx, _mainYSrv!, _mainUvSrv!,
                    use444 ? _auxYSrv : null, use444 ? _auxUvSrv : null,
                    _sharedBgraRtv, outW, outH,
                    outW, outH, texW, texH,
                    srcHdrP010, dstHdrPq: false, use444, scaleMode: "fill");
                FlushAndSyncGpuLocked();
                return true;
            }
        }

        // Fast classic SDR 4:2:0 VideoProcessor path when WPF D3DImage is active
        using var buf = sample.GetBufferByIndex(0);
        IMFDXGIBuffer? dxgiBuf = null;
        try { dxgiBuf = buf.QueryInterfaceOrNull<IMFDXGIBuffer>(); } catch { }

        if (dxgiBuf != null)
        {
            using (dxgiBuf)
            {
                IntPtr pTex = dxgiBuf.GetResource(typeof(ID3D11Texture2D).GUID);
                if (pTex == IntPtr.Zero) return false;
                using var srcTex = new ID3D11Texture2D(pTex);
                uint subIdx = (uint)dxgiBuf.SubresourceIndex;
                var td = srcTex.Description;
                int inW = (int)td.Width;
                int inH = (int)td.Height;
                int outW = Math.Min(_videoW > 0 ? _videoW : inW, inW);
                int outH = Math.Min(_videoH > 0 ? _videoH : inH, inH);
                _videoW = outW;
                _videoH = outH;
                _seenDxgiBuffer = true;

                EnsureVideoProcessorAndTargets(inW, inH, outW, outH, out surfaceChanged);
                using var inView = _videoDev.CreateVideoProcessorInputView(
                    srcTex, _vpEnum!,
                    new VideoProcessorInputViewDescription
                    {
                        ViewDimension = VideoProcessorInputViewDimension.Texture2D,
                        Texture2D = new Texture2DVideoProcessorInputView { MipSlice = 0, ArraySlice = subIdx }
                    });
                var stream = new VideoProcessorStream { Enable = true, InputSurface = inView };
                _videoCtx.VideoProcessorBlt(_vp!, _sharedBgraOutView!, 0, 1, new[] { stream });
                FlushAndSyncGpuLocked();
                return true;
            }
        }

        using var contig = sample.ConvertToContiguousBuffer();
        contig.Lock(out IntPtr pNv12, out _, out int curLen);
        try
        {
            int stride = Math.Max(_videoW, _alignedW);
            int planeH = Math.Max(_videoH, _alignedH);
            int outW = Math.Min(_videoW, stride);
            int outH = Math.Min(_videoH, planeH);
            if (outW <= 0 || outH <= 0 || curLen < stride * planeH + stride * ((outH + 1) / 2))
                return false;

            EnsureVideoProcessorAndTargets(stride, planeH, outW, outH, out surfaceChanged);
            if (_uploadNv12Tex == null || _uploadNv12Tex.Description.Width != (uint)stride || _uploadNv12Tex.Description.Height != (uint)planeH)
            {
                _uploadNv12Tex?.Dispose();
                _uploadNv12Tex = _device.CreateTexture2D(new Texture2DDescription
                {
                    Width = (uint)stride, Height = (uint)planeH, MipLevels = 1, ArraySize = 1,
                    Format = Format.NV12, SampleDescription = new SampleDescription(1, 0),
                    Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource
                });
            }

            _ctx.UpdateSubresource(_uploadNv12Tex, 0, null, pNv12, (uint)stride, 0);
            using var inView = _videoDev.CreateVideoProcessorInputView(
                _uploadNv12Tex, _vpEnum!,
                new VideoProcessorInputViewDescription
                {
                    ViewDimension = VideoProcessorInputViewDimension.Texture2D,
                    Texture2D = new Texture2DVideoProcessorInputView { MipSlice = 0, ArraySlice = 0 }
                });
            var stream = new VideoProcessorStream { Enable = true, InputSurface = inView };
            _videoCtx.VideoProcessorBlt(_vp!, _sharedBgraOutView!, 0, 1, new[] { stream });
            FlushAndSyncGpuLocked();
            return true;
        }
        finally { contig.Unlock(); }
    }

    private void FlushAndSyncGpuLocked()
    {
        if (_ctx == null) return;
        if (_gpuSyncQuery != null && _d3d9 != null)
        {
            _ctx.End(_gpuSyncQuery);
            _ctx.Flush();
            for (int spin = 0; spin < 80; spin++)
            {
                if (_ctx.GetData(_gpuSyncQuery, IntPtr.Zero, 0, AsyncGetDataFlags.DoNotFlush) == Result.Ok)
                    break;
                if (spin >= 20) Thread.Yield();
            }
        }
        else
        {
            _ctx.Flush();
        }
    }

    public bool TryCopyLatestBgraToBuffer(ref byte[]? buffer, out int width, out int height)
    {
        width = 0;
        height = 0;
        lock (_renderLock)
        {
            if (_disposed || _device == null || _ctx == null) return false;
            // If SwapChain mode was active, render latest _mainYuvTex into _sharedBgraTex first for instant PNG screenshots!
            if (_useSwapChainOutput && _gpuColor != null && _mainYSrv != null && _mainUvSrv != null && _videoW > 0 && _videoH > 0)
            {
                int mainTexW = _mainYuvTex != null ? (int)_mainYuvTex.Description.Width : _videoW;
                int mainTexH = _mainYuvTex != null ? (int)_mainYuvTex.Description.Height : _videoH;
                EnsureVideoProcessorAndTargets(mainTexW, mainTexH, _videoW, _videoH, out _);
                if (_sharedBgraRtv != null)
                {
                    bool srcHdr = _streamHdr10 || _mainDecodedFmt == Format.P010;
                    bool use444 = IsAuxMatchingMainLocked(_videoW, _videoH, mainTexW, mainTexH);
                    _gpuColor.Present(_ctx, _mainYSrv, _mainUvSrv, use444 ? _auxYSrv : null, use444 ? _auxUvSrv : null,
                        _sharedBgraRtv, _videoW, _videoH, _videoW, _videoH,
                        mainTexW, mainTexH,
                        srcHdr, dstHdrPq: false, use444, scaleMode: "fill");
                    _ctx.Flush();
                }
            }
            if (_sharedBgraTex == null) return false;
            var td = _sharedBgraTex.Description;
            width = (int)td.Width;
            height = (int)td.Height;
            if (width <= 0 || height <= 0) return false;

            if (_stagingBgraTex == null || _stagingBgraTex.Description.Width != td.Width || _stagingBgraTex.Description.Height != td.Height)
            {
                _stagingBgraTex?.Dispose();
                _stagingBgraTex = _device.CreateTexture2D(new Texture2DDescription
                {
                    Width = td.Width, Height = td.Height, MipLevels = 1, ArraySize = 1,
                    Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0),
                    Usage = ResourceUsage.Staging, CPUAccessFlags = CpuAccessFlags.Read
                });
            }

            _ctx.CopyResource(_stagingBgraTex, _sharedBgraTex);
            var map = _ctx.Map(_stagingBgraTex, 0, MapMode.Read);
            try
            {
                int rowBytes = width * 4;
                int needed = rowBytes * height;
                if (buffer == null || buffer.Length != needed) buffer = new byte[needed];
                if (map.RowPitch == rowBytes)
                {
                    Marshal.Copy(map.DataPointer, buffer, 0, needed);
                }
                else
                {
                    for (int y = 0; y < height; y++)
                        Marshal.Copy(IntPtr.Add(map.DataPointer, y * (int)map.RowPitch), buffer, y * rowBytes, rowBytes);
                }
                return true;
            }
            finally { _ctx.Unmap(_stagingBgraTex, 0); }
        }
    }

    private static void ReleaseDecoderMft(IMFTransform mft)
    {
        try { mft.ProcessMessage(TMessageType.MessageNotifyEndOfStream, UIntPtr.Zero); } catch { }
        try { mft.ProcessMessage(TMessageType.MessageCommandFlush, UIntPtr.Zero); } catch { }
        try { mft.ProcessMessage(TMessageType.MessageNotifyEndStreaming, UIntPtr.Zero); } catch { }
        try { mft.ProcessMessage(TMessageType.MessageSetD3DManager, UIntPtr.Zero); } catch { }
        try
        {
            if (mft.QueryInterface(IID_IMFShutdown, out IntPtr pShut).Success && pShut != IntPtr.Zero)
            {
                try
                {
                    var shut = (IMfShutdownRaw)Marshal.GetObjectForIUnknown(pShut);
                    try { shut.Shutdown(); } catch { }
                    try { Marshal.FinalReleaseComObject(shut); } catch { }
                }
                finally { try { Marshal.Release(pShut); } catch { } }
            }
        }
        catch { }
        try { mft.Dispose(); } catch { }
    }

    private static long PackLuid(Luid luid) => ((long)luid.HighPart << 32) | (uint)luid.LowPart;

    public void Dispose()
    {
        lock (_renderLock)
        {
            if (_disposed) return;
            _disposed = true;

            ReleaseSwapChainLocked();
            if (_chromaDecoder != null) { ReleaseDecoderMft(_chromaDecoder); _chromaDecoder = null; }
            if (_decoder != null) { ReleaseDecoderMft(_decoder); _decoder = null; }
            ReleaseAuxYuvTexLocked();
            ReleaseMainYuvTexLocked();
            try { _gpuColor?.Dispose(); } catch { } _gpuColor = null;
            try { _d3d9?.Dispose(); } catch { } _d3d9 = null;
            try { _sharedBgraRtv?.Dispose(); } catch { } _sharedBgraRtv = null;
            try { _sharedBgraOutView?.Dispose(); } catch { } _sharedBgraOutView = null;
            try { _vp?.Dispose(); } catch { } _vp = null;
            try { _vpEnum?.Dispose(); } catch { } _vpEnum = null;
            try { _uploadNv12Tex?.Dispose(); } catch { } _uploadNv12Tex = null;
            try { _stagingBgraTex?.Dispose(); } catch { } _stagingBgraTex = null;
            try { _sharedBgraTex?.Dispose(); } catch { } _sharedBgraTex = null;
            try { _gpuSyncQuery?.Dispose(); } catch { } _gpuSyncQuery = null;
            try { _devMgr?.Dispose(); } catch { } _devMgr = null;
            try { _videoCtx?.Dispose(); } catch { } _videoCtx = null;
            try { _videoDev?.Dispose(); } catch { } _videoDev = null;
            try { _ctx?.ClearState(); _ctx?.Flush(); _ctx?.Dispose(); } catch { } _ctx = null;
            try { _device?.Dispose(); } catch { } _device = null;
        }
    }

    private sealed unsafe class D3D9SharedSurfaceBridge : IDisposable
    {
        private const uint D3D_SDK_VERSION = 32;
        private const uint D3DDEVTYPE_HAL = 1;
        private const uint D3DCREATE_FPU_PRESERVE = 0x00000002;
        private const uint D3DCREATE_MULTITHREADED = 0x00000004;
        private const uint D3DCREATE_HARDWARE_VERTEXPROCESSING = 0x00000040;
        private const uint D3DUSAGE_RENDERTARGET = 0x00000001;
        private const uint D3DFMT_A8R8G8B8 = 21;
        private const uint D3DPOOL_DEFAULT = 0;
        private const uint D3DSWAPEFFECT_DISCARD = 1;
        private const uint D3DPRESENT_INTERVAL_IMMEDIATE = 0x80000000;

        [StructLayout(LayoutKind.Sequential)]
        private struct D3DPRESENT_PARAMETERS
        {
            public uint BackBufferWidth, BackBufferHeight, BackBufferFormat, BackBufferCount;
            public uint MultiSampleType, MultiSampleQuality, SwapEffect;
            public IntPtr hDeviceWindow;
            public int Windowed, EnableAutoDepthStencil;
            public uint AutoDepthStencilFormat, Flags, FullScreen_RefreshRateInHz, PresentationInterval;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct NativeLuid { public uint LowPart; public int HighPart; }

        [DllImport("d3d9.dll")]
        private static extern int Direct3DCreate9Ex(uint sdkVersion, out IntPtr ppD3D);

        [DllImport("user32.dll")]
        private static extern IntPtr GetDesktopWindow();

        private IntPtr _pD3D9Ex, _pDevice9Ex, _pTexture9, _pSurface9;
        public IntPtr SurfacePtr => _pSurface9;

        public static D3D9SharedSurfaceBridge? TryCreate(long targetAdapterLuid)
        {
            int hr = Direct3DCreate9Ex(D3D_SDK_VERSION, out IntPtr pD3D);
            if (hr < 0 || pD3D == IntPtr.Zero) return null;

            var bridge = new D3D9SharedSurfaceBridge { _pD3D9Ex = pD3D };
            try
            {
                void** d3dVt = *(void***)pD3D;
                var getAdapterCount = (delegate* unmanaged[Stdcall]<IntPtr, uint>)d3dVt[4];
                var getAdapterLuid = (delegate* unmanaged[Stdcall]<IntPtr, uint, NativeLuid*, int>)d3dVt[21];
                var createDeviceEx = (delegate* unmanaged[Stdcall]<IntPtr, uint, uint, IntPtr, uint, D3DPRESENT_PARAMETERS*, IntPtr, IntPtr*, int>)d3dVt[20];

                uint adapterIdx = 0;
                uint count = getAdapterCount(pD3D);
                if (targetAdapterLuid != 0)
                {
                    for (uint i = 0; i < count; i++)
                    {
                        NativeLuid luid;
                        if (getAdapterLuid(pD3D, i, &luid) >= 0 && (((long)luid.HighPart << 32) | luid.LowPart) == targetAdapterLuid)
                        {
                            adapterIdx = i;
                            break;
                        }
                    }
                }

                var pp = new D3DPRESENT_PARAMETERS
                {
                    BackBufferWidth = 1, BackBufferHeight = 1, BackBufferFormat = D3DFMT_A8R8G8B8,
                    BackBufferCount = 1, SwapEffect = D3DSWAPEFFECT_DISCARD, hDeviceWindow = GetDesktopWindow(),
                    Windowed = 1, PresentationInterval = D3DPRESENT_INTERVAL_IMMEDIATE
                };

                IntPtr pDev = IntPtr.Zero;
                hr = createDeviceEx(pD3D, adapterIdx, D3DDEVTYPE_HAL, pp.hDeviceWindow,
                    D3DCREATE_HARDWARE_VERTEXPROCESSING | D3DCREATE_MULTITHREADED | D3DCREATE_FPU_PRESERVE, &pp, IntPtr.Zero, &pDev);
                if (hr < 0 || pDev == IntPtr.Zero) { bridge.Dispose(); return null; }

                bridge._pDevice9Ex = pDev;
                return bridge;
            }
            catch { bridge.Dispose(); return null; }
        }

        public bool OpenSharedTexture(uint width, uint height, IntPtr sharedHandle)
        {
            ReleaseSurface();
            if (_pDevice9Ex == IntPtr.Zero || sharedHandle == IntPtr.Zero) return false;
            void** devVt = *(void***)_pDevice9Ex;
            var createTexture = (delegate* unmanaged[Stdcall]<IntPtr, uint, uint, uint, uint, uint, uint, IntPtr*, IntPtr*, int>)devVt[23];
            IntPtr pTex = IntPtr.Zero;
            IntPtr handle = sharedHandle;
            int hr = createTexture(_pDevice9Ex, width, height, 1, D3DUSAGE_RENDERTARGET, D3DFMT_A8R8G8B8, D3DPOOL_DEFAULT, &pTex, &handle);
            if (hr < 0 || pTex == IntPtr.Zero) return false;

            void** texVt = *(void***)pTex;
            var getSurfaceLevel = (delegate* unmanaged[Stdcall]<IntPtr, uint, IntPtr*, int>)texVt[18];
            IntPtr pSurf = IntPtr.Zero;
            hr = getSurfaceLevel(pTex, 0, &pSurf);
            if (hr < 0 || pSurf == IntPtr.Zero) { ComRelease(pTex); return false; }

            _pTexture9 = pTex;
            _pSurface9 = pSurf;
            return true;
        }

        public void ReleaseSurface()
        {
            if (_pSurface9 != IntPtr.Zero) { ComRelease(_pSurface9); _pSurface9 = IntPtr.Zero; }
            if (_pTexture9 != IntPtr.Zero) { ComRelease(_pTexture9); _pTexture9 = IntPtr.Zero; }
        }

        private static void ComRelease(IntPtr pUnk)
        {
            if (pUnk == IntPtr.Zero) return;
            try { void** vt = *(void***)pUnk; ((delegate* unmanaged[Stdcall]<IntPtr, uint>)vt[2])(pUnk); } catch { }
        }

        public void Dispose()
        {
            ReleaseSurface();
            if (_pDevice9Ex != IntPtr.Zero) { ComRelease(_pDevice9Ex); _pDevice9Ex = IntPtr.Zero; }
            if (_pD3D9Ex != IntPtr.Zero) { ComRelease(_pD3D9Ex); _pD3D9Ex = IntPtr.Zero; }
        }
    }
}
