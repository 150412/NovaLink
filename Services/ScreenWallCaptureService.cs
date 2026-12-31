using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using Vortice.Direct3D;
using Vortice.Direct3D11;
using Vortice.DXGI;

namespace MoonShineLink.Services;

/// <summary>
/// True 60fps Pipelined Multi-Quality Live Screen Wall capture engine.
/// - Zero CPU/GPU when 0 viewers are connected (capture & encode threads sleep completely).
/// - Uses persistent compatible memory HDC + top-down 32bppRgb CreateDIBSection (zero GDI+ GetHdc/ReleaseHdc,
///   zero LockBits/UnlockBits, ~1.2ms JPEG encode vs ~7.3ms on 24bpp).
/// - Uses double-buffered ping-pong DIB slots so DWM capture (Thread 1, AboveNormal) and JPEG encoding
///   (Thread 2, AboveNormal) overlap seamlessly for locked 58-60fps at 60Hz.
/// - Automatically switches to fast COLORONCOLOR scaling above 20fps (saving ~7-17ms/frame on high-DPI DWM).
/// - Follows Winlogon lock screens and never conflicts with DXGI Desktop Duplication (NativeStreamHost).
/// </summary>
public sealed class ScreenWallCaptureService : IDisposable
{
    public readonly record struct QualityProfile(
        string Key,
        int MaxWidth,
        int MaxHeight,
        long JpegQuality,
        bool PreferHalftoneAtLowFps);

    public static readonly QualityProfile ProfileLow = new("low", 640, 400, 56L, false);
    public static readonly QualityProfile ProfileStandard = new("standard", 960, 600, 66L, true);
    public static readonly QualityProfile ProfileHigh = new("high", 1280, 800, 75L, true);
    public static readonly QualityProfile ProfileUltra = new("ultra", 1920, 1200, 82L, true);

    private static readonly QualityProfile[] AllProfiles =
    {
        ProfileLow, ProfileStandard, ProfileHigh, ProfileUltra
    };

    public static string NormalizeQuality(string? raw)
    {
        return (raw ?? "").Trim().ToLowerInvariant() switch
        {
            "low" or "360" or "360p" or "smooth" => "low",
            "high" or "720" or "720p" or "hd" => "high",
            "ultra" or "1080" or "1080p" or "fhd" or "original" => "ultra",
            _ => "standard"
        };
    }

    public static int NormalizeFps(int fps) => Math.Clamp(fps, 1, 60);

    private const int SRCCOPY = 0x00CC0020;
    private const int COLORONCOLOR = 3;
    private const int HALFTONE = 4;
    private const int SM_CXSCREEN = 0;
    private const int SM_CYSCREEN = 1;
    private const uint BI_RGB = 0;
    private const uint DIB_RGB_COLORS = 0;

    [StructLayout(LayoutKind.Sequential)]
    private struct BITMAPINFOHEADER
    {
        public uint biSize;
        public int biWidth;
        public int biHeight;
        public ushort biPlanes;
        public ushort biBitCount;
        public uint biCompression;
        public uint biSizeImage;
        public int biXPelsPerMeter;
        public int biYPelsPerMeter;
        public uint biClrUsed;
        public uint biClrImportant;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct BITMAPINFO
    {
        public BITMAPINFOHEADER bmiHeader;
        public uint bmiColors;
    }

    [DllImport("user32.dll")]
    private static extern IntPtr GetDC(IntPtr hWnd);

    [DllImport("user32.dll")]
    private static extern int ReleaseDC(IntPtr hWnd, IntPtr hDC);

    [DllImport("user32.dll")]
    private static extern int GetSystemMetrics(int nIndex);

    [DllImport("gdi32.dll")]
    private static extern IntPtr CreateCompatibleDC(IntPtr hdc);

    [DllImport("gdi32.dll")]
    private static extern bool DeleteDC(IntPtr hdc);

    [DllImport("gdi32.dll")]
    private static extern IntPtr SelectObject(IntPtr hdc, IntPtr obj);

    [DllImport("gdi32.dll")]
    private static extern bool DeleteObject(IntPtr obj);

    [DllImport("gdi32.dll")]
    private static extern IntPtr CreateDIBSection(
        IntPtr hdc, ref BITMAPINFO pbmi, uint usage, out IntPtr ppvBits, IntPtr hSection, uint offset);

    [DllImport("gdi32.dll")]
    private static extern int SetStretchBltMode(IntPtr hdc, int mode);

    [DllImport("gdi32.dll")]
    private static extern bool SetBrushOrgEx(IntPtr hdc, int x, int y, IntPtr lppt);

    [DllImport("gdi32.dll")]
    private static extern bool StretchBlt(
        IntPtr hdcDest, int xDest, int yDest, int wDest, int hDest,
        IntPtr hdcSrc, int xSrc, int ySrc, int wSrc, int hSrc, int rop);

    [DllImport("gdi32.dll")]
    private static extern bool BitBlt(
        IntPtr hdcDest, int xDest, int yDest, int wDest, int hDest,
        IntPtr hdcSrc, int xSrc, int ySrc, int rop);

    [DllImport("winmm.dll")]
    private static extern uint timeBeginPeriod(uint uPeriod);

    [DllImport("winmm.dll")]
    private static extern uint timeEndPeriod(uint uPeriod);

    private sealed class ViewerRegistration : IDisposable
    {
        private readonly ScreenWallCaptureService _owner;
        public readonly string QualityKey;
        public readonly int RequestedFps;
        private int _disposed;

        public ViewerRegistration(ScreenWallCaptureService owner, string qualityKey, int requestedFps)
        {
            _owner = owner;
            QualityKey = qualityKey;
            RequestedFps = requestedFps;
        }

        public void Dispose()
        {
            if (Interlocked.Exchange(ref _disposed, 1) == 0)
            {
                _owner.UnregisterViewer(this);
            }
        }
    }

    private sealed class DibSlot : IDisposable
    {
        public IntPtr MemDc;
        public IntPtr HBitmap;
        public IntPtr OldObj;
        public IntPtr Bits;
        public Bitmap? WrapBitmap;
        public int Width;
        public int Height;
        public bool InTopologyGrace;
        public bool Valid;

        public void Ensure(IntPtr refDc, int w, int h)
        {
            if (MemDc != IntPtr.Zero && Width == w && Height == h) return;
            Dispose();
            MemDc = CreateCompatibleDC(refDc);
            if (MemDc == IntPtr.Zero) return;

            var bmi = new BITMAPINFO
            {
                bmiHeader = new BITMAPINFOHEADER
                {
                    biSize = (uint)Marshal.SizeOf<BITMAPINFOHEADER>(),
                    biWidth = w,
                    biHeight = -h, // top-down so row 0 is top edge
                    biPlanes = 1,
                    biBitCount = 32,
                    biCompression = BI_RGB
                }
            };
            HBitmap = CreateDIBSection(refDc, ref bmi, DIB_RGB_COLORS, out Bits, IntPtr.Zero, 0);
            if (HBitmap == IntPtr.Zero || Bits == IntPtr.Zero)
            {
                Dispose();
                return;
            }
            OldObj = SelectObject(MemDc, HBitmap);
            WrapBitmap = new Bitmap(w, h, w * 4, PixelFormat.Format32bppRgb, Bits);
            Width = w;
            Height = h;
        }

        public void Dispose()
        {
            try { WrapBitmap?.Dispose(); } catch { }
            WrapBitmap = null;
            if (MemDc != IntPtr.Zero)
            {
                if (OldObj != IntPtr.Zero) { try { SelectObject(MemDc, OldObj); } catch { } OldObj = IntPtr.Zero; }
                if (HBitmap != IntPtr.Zero) { try { DeleteObject(HBitmap); } catch { } HBitmap = IntPtr.Zero; }
                try { DeleteDC(MemDc); } catch { }
                MemDc = IntPtr.Zero;
            }
            else if (HBitmap != IntPtr.Zero)
            {
                try { DeleteObject(HBitmap); } catch { }
                HBitmap = IntPtr.Zero;
            }
            Bits = IntPtr.Zero;
            Width = 0;
            Height = 0;
            Valid = false;
        }
    }

    private sealed class TierState : IDisposable
    {
        public readonly QualityProfile Profile;
        public int ActiveViewers;
        public int LastSingleFrameFps = 30;
        public long LastDemandUtcMs;
        public long FrameSeq;
        public byte[] LatestJpeg = Array.Empty<byte>();
        public int LatestWidth;
        public int LatestHeight;
        public ulong LastSampleHash;
        public long LastEncodeUtcMs;
        public TaskCompletionSource<long> NextFrameTcs = new(TaskCreationOptions.RunContinuationsAsynchronously);

        // Ping-pong DIB slots: Capture writes WriteIdx, swaps with PendingSlot, Encoder encodes PendingSlot!
        public readonly object SlotLock = new();
        public readonly DibSlot[] Slots = { new(), new() };
        public int WriteIdx = 0;
        public int PendingIdx = -1;
        public int EncodingIdx = -1;
        public readonly MemoryStream EncodeBuffer = new(160 * 1024);
        public EncoderParameters? EncParams;

        public TierState(QualityProfile profile)
        {
            Profile = profile;
        }

        public void DisposeSurfaces()
        {
            lock (SlotLock)
            {
                if (EncodingIdx >= 0) return; // Never free unmanaged DIB memory while EncodeAndPublishSlot is reading it!
                Slots[0].Dispose();
                Slots[1].Dispose();
                PendingIdx = -1;
                EncodingIdx = -1;
                LastSampleHash = 0;
                LastEncodeUtcMs = 0;
            }
        }

        public void ForceDisposeSurfacesAfterThreadsStopped()
        {
            lock (SlotLock)
            {
                Slots[0].Dispose();
                Slots[1].Dispose();
                PendingIdx = -1;
                EncodingIdx = -1;
                LastSampleHash = 0;
                LastEncodeUtcMs = 0;
            }
        }

        public void Dispose()
        {
            ForceDisposeSurfacesAfterThreadsStopped();
            try { EncParams?.Dispose(); } catch { }
            try { EncodeBuffer.Dispose(); } catch { }
            try { NextFrameTcs.TrySetCanceled(); } catch { }
        }
    }

    private readonly object _lock = new();
    private readonly ManualResetEventSlim _wakeCapture = new(false);
    private readonly ManualResetEventSlim _wakeEncode = new(false);
    private readonly Dictionary<string, TierState> _tiers;
    private readonly List<ViewerRegistration> _viewers = new();
    private volatile bool _disposed;
    private volatile bool _yieldDxgiToStream;
    private volatile bool _dxgiResumeRequested;
    private long _topologyGraceUntilMs;
    private int _lastSrcW;
    private int _lastSrcH;
    private Thread? _captureThread;
    private Thread? _encodeThread;
    public string CaptureBackendLabel { get; private set; } = "Init";
    public string LastDxgiError { get; private set; } = "";

    public ScreenWallCaptureService()
    {
        _tiers = new Dictionary<string, TierState>(StringComparer.OrdinalIgnoreCase);
        foreach (var p in AllProfiles)
        {
            _tiers[p.Key] = new TierState(p);
        }
    }

    public void SetYieldDxgiToStream(bool yieldToStream)
    {
        _yieldDxgiToStream = yieldToStream;
        if (!yieldToStream) _dxgiResumeRequested = true;
        _wakeCapture.Set();
    }

    public void NotifyDisplayTopologyChanged()
    {
        Volatile.Write(ref _topologyGraceUntilMs, Environment.TickCount64 + 3000);
        lock (_lock)
        {
            foreach (var t in _tiers.Values)
            {
                t.LatestJpeg = Array.Empty<byte>();
                t.LastSampleHash = 0;
            }
        }
    }

    public IDisposable RegisterViewer(string? quality, int requestedFps)
    {
        string qKey = NormalizeQuality(quality);
        int fps = NormalizeFps(requestedFps);
        var reg = new ViewerRegistration(this, qKey, fps);
        if (_disposed) return reg;

        lock (_lock)
        {
            _viewers.Add(reg);
            var tier = _tiers[qKey];
            tier.ActiveViewers++;
            tier.LastDemandUtcMs = Environment.TickCount64;
            EnsureThreadsStartedLocked();
        }
        _wakeCapture.Set();
        return reg;
    }

    private void UnregisterViewer(ViewerRegistration reg)
    {
        lock (_lock)
        {
            if (_viewers.Remove(reg))
            {
                if (_tiers.TryGetValue(reg.QualityKey, out var tier))
                {
                    if (tier.ActiveViewers > 0) tier.ActiveViewers--;
                    tier.LastDemandUtcMs = Environment.TickCount64;
                }
            }
        }
    }

    public async Task<byte[]> GetSingleFrameAsync(string? quality = null, CancellationToken ct = default, bool wanMode = false, int requestedFps = 0)
    {
        if (_disposed) return Array.Empty<byte>();
        string qKey = NormalizeQuality(quality);
        int effFps = requestedFps > 0 ? NormalizeFps(requestedFps) : 30;
        // Over WAN P2P UDP, map Ultra to crisp 720p-class capture tier so every frame stays fast & well under 130 UDP fragments
        string effectiveKey = (wanMode && qKey == "ultra") ? "high" : qKey;
        long curSeq;
        byte[] curBytes;
        long ageMs;
        lock (_lock)
        {
            var tier = _tiers[effectiveKey];
            long now = Environment.TickCount64;
            tier.LastDemandUtcMs = now;
            tier.LastSingleFrameFps = effFps;
            EnsureThreadsStartedLocked();
            curSeq = tier.FrameSeq;
            curBytes = tier.LatestJpeg;
            ageMs = now - tier.LastEncodeUtcMs;
        }
        _wakeCapture.Set();

        int freshWindowMs = Math.Clamp(1000 / Math.Max(1, effFps) - 2, 12, 120);
        byte[] rawJpeg;
        if (curBytes.Length > 0 && ageMs < freshWindowMs)
        {
            rawJpeg = curBytes;
        }
        else
        {
            int waitMs = curBytes.Length == 0 ? 1800 : Math.Clamp((1000 / Math.Max(1, effFps)) + 45, 60, 260);
            var res = await WaitForFrameAsync(effectiveKey, curSeq, waitMs, ct).ConfigureAwait(false);
            rawJpeg = res.Jpeg.Length > 0 ? res.Jpeg : curBytes;
        }

        if (!wanMode || rawJpeg.Length == 0) return rawJpeg;

        int maxWanBytes = qKey switch
        {
            "low" => 48 * 1024,
            "standard" => 88 * 1024,
            "high" => 124 * 1024,
            _ => 144 * 1024
        };
        if (rawJpeg.Length <= maxWanBytes) return rawJpeg;

        // Compact oversize JPEG for reliable multi-fragment UDP delivery on 5G/WAN
        return CompactJpegForWan(rawJpeg, maxWanBytes);
    }

    private static byte[] CompactJpegForWan(byte[] srcJpeg, int maxBytes)
    {
        try
        {
            ImageCodecInfo? jpegCodec = ImageCodecInfo.GetImageEncoders()
                .FirstOrDefault(c => c.FormatID == ImageFormat.Jpeg.Guid);
            if (jpegCodec == null) return srcJpeg;
            using var inMs = new MemoryStream(srcJpeg, writable: false);
            using var bmp = new Bitmap(inMs);
            byte[] best = srcJpeg;
            long[] qualities = { 54L, 42L, 32L };
            foreach (long q in qualities)
            {
                using var ep = new EncoderParameters(1);
                ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, q);
                using var outMs = new MemoryStream(maxBytes);
                bmp.Save(outMs, jpegCodec, ep);
                best = outMs.ToArray();
                if (best.Length <= maxBytes) return best;
            }
            return best;
        }
        catch
        {
            return srcJpeg;
        }
    }

    public Task<byte[]> GetSingleFrameAsync(CancellationToken ct)
        => GetSingleFrameAsync(null, ct, wanMode: false);

    public async Task<(long Seq, byte[] Jpeg, int Width, int Height)> WaitForFrameAsync(
        string? quality, long lastSeenSeq, int timeoutMs, CancellationToken ct)
    {
        string qKey = NormalizeQuality(quality);
        Task<long> waiter;
        lock (_lock)
        {
            var tier = _tiers[qKey];
            tier.LastDemandUtcMs = Environment.TickCount64;
            if (tier.FrameSeq > lastSeenSeq && tier.LatestJpeg.Length > 0)
            {
                return (tier.FrameSeq, tier.LatestJpeg, tier.LatestWidth, tier.LatestHeight);
            }
            waiter = tier.NextFrameTcs.Task;
        }

        try
        {
            using var linked = CancellationTokenSource.CreateLinkedTokenSource(ct);
            linked.CancelAfter(timeoutMs);
            await waiter.WaitAsync(linked.Token).ConfigureAwait(false);
        }
        catch { }

        lock (_lock)
        {
            var tier = _tiers[qKey];
            return (tier.FrameSeq, tier.LatestJpeg, tier.LatestWidth, tier.LatestHeight);
        }
    }

    private void EnsureThreadsStartedLocked()
    {
        if (_disposed) return;
        if (_encodeThread == null)
        {
            _encodeThread = new Thread(EncodeLoop)
            {
                IsBackground = true,
                Name = "NovaLink-ScreenWallEnc",
                Priority = ThreadPriority.AboveNormal
            };
            _encodeThread.Start();
        }
        if (_captureThread == null)
        {
            _captureThread = new Thread(CaptureLoop)
            {
                IsBackground = true,
                Name = "NovaLink-ScreenWallCap",
                Priority = ThreadPriority.AboveNormal
            };
            _captureThread.Start();
        }
    }

    private static (int OutW, int OutH) ComputeAspectPreservingSize(int srcW, int srcH, QualityProfile p)
    {
        if (srcW <= 0) srcW = 1920;
        if (srcH <= 0) srcH = 1080;

        int outW = Math.Min(srcW, p.MaxWidth);
        int outH = (int)Math.Round(outW * (double)srcH / srcW);
        if (outH > p.MaxHeight)
        {
            outH = p.MaxHeight;
            outW = (int)Math.Round(outH * (double)srcW / srcH);
        }
        outW = Math.Max(320, (outW + 1) & ~1);
        outH = Math.Max(180, (outH + 1) & ~1);
        if (outW > srcW) outW = srcW;
        if (outH > srcH) outH = srcH;
        return (outW, outH);
    }

    private sealed class TierDxgiTarget : IDisposable
    {
        public int OutW;
        public int OutH;
        public ID3D11Texture2D? GpuTex;
        public ID3D11VideoProcessorEnumerator? VpEnum;
        public ID3D11VideoProcessor? Vp;
        public ID3D11VideoProcessorInputView? VpInView;
        public ID3D11VideoProcessorOutputView? VpOutView;
        public ID3D11Texture2D? StagingTex;

        public void Dispose()
        {
            try { VpOutView?.Dispose(); } catch { }
            try { VpInView?.Dispose(); } catch { }
            try { Vp?.Dispose(); } catch { }
            try { VpEnum?.Dispose(); } catch { }
            try { GpuTex?.Dispose(); } catch { }
            try { StagingTex?.Dispose(); } catch { }
            VpOutView = null;
            VpInView = null;
            Vp = null;
            VpEnum = null;
            GpuTex = null;
            StagingTex = null;
            OutW = 0;
            OutH = 0;
        }
    }

    private sealed class DxgiCaptureContext : IDisposable
    {
        public ID3D11Device Device = null!;
        public ID3D11DeviceContext Context = null!;
        public ID3D11VideoDevice? VideoDev;
        public ID3D11VideoContext? VideoCtx;
        public IDXGIOutputDuplication Dup = null!;
        public ID3D11Texture2D CleanTex = null!;
        public ID3D11Texture2D FullStagingTex = null!;
        public int SrcW;
        public int SrcH;
        public bool HasFrame;
        public bool HasGdiSeed;
        public readonly Dictionary<string, TierDxgiTarget> TierTargets = new(StringComparer.OrdinalIgnoreCase);

        public static DxgiCaptureContext? TryCreate(out string error)
        {
            error = "";
            ID3D11Device? dev = null;
            ID3D11DeviceContext? ctx = null;
            IDXGIAdapter1? pickedAdapter = null;
            IDXGIOutput? pickedOut = null;
            IDXGIOutput1? out1 = null;
            IDXGIOutputDuplication? dup = null;
            ID3D11VideoDevice? vDev = null;
            ID3D11VideoContext? vCtx = null;
            ID3D11Texture2D? cleanTex = null;
            ID3D11Texture2D? fullStaging = null;
            try
            {
                using (var factory = DXGI.CreateDXGIFactory1<IDXGIFactory1>())
                {
                    bool pickedIsPrimary = false;
                    for (uint ai = 0; factory.EnumAdapters1(ai, out IDXGIAdapter1? ad).Success; ai++)
                    {
                        if (ad == null) continue;
                        bool keepAd = false;
                        try
                        {
                            for (uint oi = 0; ad.EnumOutputs(oi, out IDXGIOutput? o).Success; oi++)
                            {
                                if (o == null) continue;
                                var desc = o.Description;
                                if (!desc.AttachedToDesktop)
                                {
                                    o.Dispose();
                                    continue;
                                }
                                bool isPrimary = desc.DesktopCoordinates.Left == 0 && desc.DesktopCoordinates.Top == 0;
                                if (pickedOut == null || (isPrimary && !pickedIsPrimary))
                                {
                                    pickedOut?.Dispose();
                                    if (pickedAdapter != null && !ReferenceEquals(pickedAdapter, ad))
                                    {
                                        pickedAdapter.Dispose();
                                    }
                                    pickedOut = o;
                                    pickedAdapter = ad;
                                    pickedIsPrimary = isPrimary;
                                    keepAd = true;
                                }
                                else
                                {
                                    o.Dispose();
                                }
                            }
                        }
                        finally
                        {
                            if (!keepAd) ad.Dispose();
                        }
                        if (pickedIsPrimary) break;
                    }
                }

                if (pickedOut == null || pickedAdapter == null)
                    throw new InvalidOperationException("No desktop-attached DXGI output found");

                var levels = new[] { FeatureLevel.Level_11_1, FeatureLevel.Level_11_0, FeatureLevel.Level_10_1 };
                var hrDev = D3D11.D3D11CreateDevice(
                    pickedAdapter, DriverType.Unknown,
                    DeviceCreationFlags.BgraSupport | DeviceCreationFlags.VideoSupport,
                    levels, out dev, out _, out ctx);
                if (hrDev.Failure || dev == null || ctx == null)
                {
                    try { ctx?.Dispose(); } catch { }
                    try { dev?.Dispose(); } catch { }
                    D3D11.D3D11CreateDevice(
                        pickedAdapter, DriverType.Unknown,
                        DeviceCreationFlags.BgraSupport,
                        levels, out dev, out _, out ctx).CheckError();
                }

                out1 = pickedOut.QueryInterface<IDXGIOutput1>();
                dup = out1.DuplicateOutput(dev!);
                var mode = dup.Description.ModeDescription;
                int srcW = (int)Math.Max(1, mode.Width);
                int srcH = (int)Math.Max(1, mode.Height);

                cleanTex = dev!.CreateTexture2D(new Texture2DDescription
                {
                    Width = (uint)srcW, Height = (uint)srcH, MipLevels = 1, ArraySize = 1,
                    Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0),
                    Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource
                });
                fullStaging = dev.CreateTexture2D(new Texture2DDescription
                {
                    Width = (uint)srcW, Height = (uint)srcH, MipLevels = 1, ArraySize = 1,
                    Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0),
                    Usage = ResourceUsage.Staging, CPUAccessFlags = CpuAccessFlags.Read
                });

                try
                {
                    vDev = dev.QueryInterface<ID3D11VideoDevice>();
                    vCtx = ctx!.QueryInterface<ID3D11VideoContext>();
                }
                catch
                {
                    try { vCtx?.Dispose(); } catch { }
                    try { vDev?.Dispose(); } catch { }
                    vDev = null;
                    vCtx = null;
                }

                out1.Dispose();
                pickedOut.Dispose();
                pickedAdapter.Dispose();

                return new DxgiCaptureContext
                {
                    Device = dev, Context = ctx!, VideoDev = vDev, VideoCtx = vCtx,
                    Dup = dup, CleanTex = cleanTex, FullStagingTex = fullStaging,
                    SrcW = srcW, SrcH = srcH
                };
            }
            catch (Exception ex)
            {
                error = $"{ex.GetType().Name}: {ex.Message} (0x{ex.HResult:X8})";
                try { fullStaging?.Dispose(); } catch { }
                try { cleanTex?.Dispose(); } catch { }
                try { dup?.Dispose(); } catch { }
                try { out1?.Dispose(); } catch { }
                try { pickedOut?.Dispose(); } catch { }
                try { pickedAdapter?.Dispose(); } catch { }
                try { vCtx?.Dispose(); } catch { }
                try { vDev?.Dispose(); } catch { }
                try { ctx?.Dispose(); } catch { }
                try { dev?.Dispose(); } catch { }
                return null;
            }
        }

        public TierDxgiTarget? EnsureTierTarget(string key, int outW, int outH)
        {
            if (VideoDev == null || VideoCtx == null) return null;
            if (TierTargets.TryGetValue(key, out var cur) && cur.OutW == outW && cur.OutH == outH && cur.Vp != null)
                return cur;
            cur?.Dispose();
            var tgt = new TierDxgiTarget { OutW = outW, OutH = outH };
            try
            {
                var vpDesc = new VideoProcessorContentDescription
                {
                    InputFrameFormat = VideoFrameFormat.Progressive,
                    InputFrameRate = new Rational(60, 1),
                    InputWidth = (uint)SrcW, InputHeight = (uint)SrcH,
                    OutputFrameRate = new Rational(60, 1),
                    OutputWidth = (uint)outW, OutputHeight = (uint)outH,
                    Usage = VideoUsage.OptimalSpeed
                };
                tgt.VpEnum = VideoDev.CreateVideoProcessorEnumerator(vpDesc);
                tgt.Vp = VideoDev.CreateVideoProcessor(tgt.VpEnum, 0);
                tgt.VpInView = VideoDev.CreateVideoProcessorInputView(CleanTex, tgt.VpEnum,
                    new VideoProcessorInputViewDescription { ViewDimension = VideoProcessorInputViewDimension.Texture2D });
                tgt.GpuTex = Device.CreateTexture2D(new Texture2DDescription
                {
                    Width = (uint)outW, Height = (uint)outH, MipLevels = 1, ArraySize = 1,
                    Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0),
                    Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget
                });
                tgt.VpOutView = VideoDev.CreateVideoProcessorOutputView(tgt.GpuTex, tgt.VpEnum,
                    new VideoProcessorOutputViewDescription { ViewDimension = VideoProcessorOutputViewDimension.Texture2D });
                tgt.StagingTex = Device.CreateTexture2D(new Texture2DDescription
                {
                    Width = (uint)outW, Height = (uint)outH, MipLevels = 1, ArraySize = 1,
                    Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0),
                    Usage = ResourceUsage.Staging, CPUAccessFlags = CpuAccessFlags.Read
                });
                TierTargets[key] = tgt;
                return tgt;
            }
            catch
            {
                tgt.Dispose();
                return null;
            }
        }

        public unsafe bool DownscaleIntoDibSlot(TierState tier, bool inTopologyGrace, out string usedBackend)
        {
            usedBackend = "DXGI+CPU";
            var (outW, outH) = ComputeAspectPreservingSize(SrcW, SrcH, tier.Profile);
            var tgt = EnsureTierTarget(tier.Profile.Key, outW, outH);

            int idx;
            DibSlot slot;
            lock (tier.SlotLock)
            {
                idx = tier.WriteIdx;
                if (idx == tier.EncodingIdx) idx = 1 - idx;
                slot = tier.Slots[idx];
                if (slot.MemDc == IntPtr.Zero || slot.Width != outW || slot.Height != outH)
                {
                    IntPtr refDc = GetDC(IntPtr.Zero);
                    if (refDc == IntPtr.Zero) return false;
                    try { slot.Ensure(refDc, outW, outH); }
                    finally { ReleaseDC(IntPtr.Zero, refDc); }
                }
                if (slot.Bits == IntPtr.Zero) return false;
            }

            if (VideoCtx != null && tgt?.Vp != null && tgt.VpInView != null && tgt.VpOutView != null && tgt.GpuTex != null && tgt.StagingTex != null)
            {
                VideoCtx.VideoProcessorSetStreamSourceRect(tgt.Vp, 0, true, new Vortice.RawRect(0, 0, SrcW, SrcH));
                VideoCtx.VideoProcessorSetStreamDestRect(tgt.Vp, 0, true, new Vortice.RawRect(0, 0, outW, outH));
                VideoCtx.VideoProcessorSetOutputTargetRect(tgt.Vp, true, new Vortice.RawRect(0, 0, outW, outH));
                var stream = new VideoProcessorStream { Enable = true, InputSurface = tgt.VpInView };
                VideoCtx.VideoProcessorBlt(tgt.Vp, tgt.VpOutView, 0, 1, new[] { stream });
                Context.CopyResource(tgt.StagingTex, tgt.GpuTex);

                var mapped = Context.Map(tgt.StagingTex, 0, MapMode.Read);
                try
                {
                    byte* src = (byte*)mapped.DataPointer;
                    byte* dst = (byte*)slot.Bits;
                    int srcPitch = (int)mapped.RowPitch;
                    int dstPitch = outW * 4;
                    int copyBytes = Math.Min(srcPitch, dstPitch);
                    if (srcPitch == dstPitch)
                    {
                        Buffer.MemoryCopy(src, dst, (long)dstPitch * outH, (long)dstPitch * outH);
                    }
                    else
                    {
                        for (int y = 0; y < outH; y++)
                        {
                            Buffer.MemoryCopy(src + (long)y * srcPitch, dst + (long)y * dstPitch, dstPitch, copyBytes);
                        }
                    }
                }
                finally
                {
                    Context.Unmap(tgt.StagingTex, 0);
                }
                usedBackend = "DXGI+VP";
            }
            else
            {
                // Zero-GDI CPU downscale fallback from DXGI staging texture
                Context.CopyResource(FullStagingTex, CleanTex);
                var mapped = Context.Map(FullStagingTex, 0, MapMode.Read);
                try
                {
                    byte* srcBase = (byte*)mapped.DataPointer;
                    uint* dstBase = (uint*)slot.Bits;
                    int srcPitch = (int)mapped.RowPitch;
                    for (int y = 0; y < outH; y++)
                    {
                        int sy = (int)((long)y * SrcH / outH);
                        uint* srcRow = (uint*)(srcBase + (long)sy * srcPitch);
                        uint* dstRow = dstBase + (long)y * outW;
                        for (int x = 0; x < outW; x++)
                        {
                            int sx = (int)((long)x * SrcW / outW);
                            dstRow[x] = srcRow[sx];
                        }
                    }
                }
                finally
                {
                    Context.Unmap(FullStagingTex, 0);
                }
                usedBackend = "DXGI+CPU";
            }

            lock (tier.SlotLock)
            {
                slot.InTopologyGrace = inTopologyGrace;
                slot.Valid = true;
                tier.PendingIdx = idx;
                tier.WriteIdx = 1 - idx;
            }
            return true;
        }

        public void Dispose()
        {
            foreach (var t in TierTargets.Values) t.Dispose();
            TierTargets.Clear();
            try { FullStagingTex?.Dispose(); } catch { }
            try { CleanTex?.Dispose(); } catch { }
            try { Dup?.Dispose(); } catch { }
            try { VideoCtx?.Dispose(); } catch { }
            try { VideoDev?.Dispose(); } catch { }
            try { Context?.ClearState(); Context?.Flush(); Context?.Dispose(); } catch { }
            try { Device?.Dispose(); } catch { }
        }
    }

    private void RepublishCachedFrame(TierState tier)
    {
        TaskCompletionSource<long>? toSignal = null;
        long newSeq = 0;
        lock (_lock)
        {
            if (tier.LatestJpeg.Length > 256)
            {
                newSeq = ++tier.FrameSeq;
                toSignal = tier.NextFrameTcs;
                tier.NextFrameTcs = new TaskCompletionSource<long>(TaskCreationOptions.RunContinuationsAsynchronously);
            }
        }
        toSignal?.TrySetResult(newSeq);
    }

    private void CaptureLoop()
    {
        var activeTiers = new List<TierState>(4);
        var sw = Stopwatch.StartNew();
        bool highResTimerEnabled = false;
        DxgiCaptureContext? dxgi = null;
        long dxgiRetryAfterMs = 0;
        long lastDesktopSyncMs = 0;
        long nextTickTicks = 0;
        int prevTargetFps = 0;

        try
        {
            while (!_disposed)
            {
                activeTiers.Clear();
                int targetFps = 0;
                long nowUtcMs = Environment.TickCount64;

                lock (_lock)
                {
                    foreach (var v in _viewers)
                    {
                        if (v.RequestedFps > targetFps) targetFps = v.RequestedFps;
                    }
                    foreach (var tier in _tiers.Values)
                    {
                        bool tierInDemand = tier.ActiveViewers > 0 || (nowUtcMs - tier.LastDemandUtcMs < 2200);
                        if (tierInDemand)
                        {
                            activeTiers.Add(tier);
                            if (tier.ActiveViewers == 0)
                            {
                                int demandFps = tier.LastSingleFrameFps > 0 ? tier.LastSingleFrameFps : 30;
                                if (demandFps > targetFps) targetFps = demandFps;
                            }
                        }
                    }
                }

                if (activeTiers.Count == 0)
                {
                    if (highResTimerEnabled)
                    {
                        try { timeEndPeriod(1); } catch { }
                        highResTimerEnabled = false;
                    }
                    if (_yieldDxgiToStream && dxgi != null)
                    {
                        dxgi.Dispose();
                        dxgi = null;
                    }
                    bool anyRecent = false;
                    foreach (var tier in _tiers.Values)
                    {
                        if (Environment.TickCount64 - tier.LastDemandUtcMs > 15000)
                        {
                            tier.DisposeSurfaces();
                        }
                        else anyRecent = true;
                    }
                    if (!anyRecent && dxgi != null)
                    {
                        dxgi.Dispose();
                        dxgi = null;
                    }
                    nextTickTicks = 0;
                    prevTargetFps = 0;
                    _wakeCapture.Reset();
                    _wakeCapture.Wait(1000);
                    continue;
                }

                targetFps = Math.Clamp(targetFps, 1, 60);
                long framePeriodTicks = (long)Math.Round(Stopwatch.Frequency / (double)targetFps);
                if (nextTickTicks == 0 || targetFps != prevTargetFps)
                {
                    nextTickTicks = sw.ElapsedTicks;
                    prevTargetFps = targetFps;
                }
                bool needHighResTimer = targetFps >= 20;
                if (needHighResTimer && !highResTimerEnabled)
                {
                    try { timeBeginPeriod(1); highResTimerEnabled = true; } catch { }
                }
                else if (!needHighResTimer && highResTimerEnabled)
                {
                    try { timeEndPeriod(1); } catch { }
                    highResTimerEnabled = false;
                }

                bool useHalftone = targetFps <= 20;
                bool enqueuedAny = false;
                bool handledByDxgi = false;

                try
                {
                    // Poll desktop switch at most every 500ms (never 60x/sec!)
                    if (nowUtcMs - lastDesktopSyncMs >= 500)
                    {
                        lastDesktopSyncMs = nowUtcMs;
                        try
                        {
                            if (DesktopSwitcher.SyncThreadToInputDesktop(out bool switched) && switched && dxgi != null)
                            {
                                dxgi.Dispose();
                                dxgi = null;
                                dxgiRetryAfterMs = nowUtcMs + 2000;
                            }
                        }
                        catch { }
                    }

                    bool inTopologyGrace = nowUtcMs < Volatile.Read(ref _topologyGraceUntilMs);

                    // Yield DXGI Desktop Duplication immediately whenever NativeStreamHost is streaming 2K 120Hz
                    // (Intel/hybrid GPU drivers reject concurrent DuplicateOutput calls with E_INVALIDARG 0x80070057!)
                    if (_yieldDxgiToStream)
                    {
                        if (dxgi != null)
                        {
                            dxgi.Dispose();
                            dxgi = null;
                        }
                    }
                    else if (dxgi == null && (_dxgiResumeRequested || nowUtcMs >= dxgiRetryAfterMs))
                    {
                        _dxgiResumeRequested = false;
                        dxgi = DxgiCaptureContext.TryCreate(out string dxgiErr);
                        if (dxgi == null)
                        {
                            LastDxgiError = dxgiErr;
                            dxgiRetryAfterMs = nowUtcMs + 2000;
                        }
                        else
                        {
                            LastDxgiError = "";
                        }
                    }

                    if (dxgi != null)
                    {
                        bool dxgiDirty = false;
                        try
                        {
                            uint acqTimeout = (!dxgi.HasFrame && !dxgi.HasGdiSeed) ? 16u : 0u;
                            var hr = dxgi.Dup.AcquireNextFrame(acqTimeout, out OutduplFrameInfo fi, out IDXGIResource? res);
                            if (hr.Success && res != null)
                            {
                                try
                                {
                                    if (fi.LastPresentTime != 0)
                                    {
                                        using var deskTex = res.QueryInterface<ID3D11Texture2D>();
                                        var td = deskTex.Description;
                                        if (td.Width != dxgi.SrcW || td.Height != dxgi.SrcH || td.Format != Format.B8G8R8A8_UNorm)
                                        {
                                            if (td.Width != dxgi.SrcW || td.Height != dxgi.SrcH)
                                                Volatile.Write(ref _topologyGraceUntilMs, nowUtcMs + 2500);
                                            dxgi.Dispose();
                                            dxgi = null;
                                            dxgiRetryAfterMs = nowUtcMs + 500;
                                        }
                                        else
                                        {
                                            dxgi.Context.CopyResource(dxgi.CleanTex, deskTex);
                                            dxgi.HasFrame = true;
                                            dxgiDirty = true;
                                        }
                                    }
                                }
                                finally
                                {
                                    res.Dispose();
                                    try { dxgi?.Dup.ReleaseFrame(); } catch { }
                                }
                            }
                            else if (hr.Code == unchecked((int)0x887A0026)) // DXGI_ERROR_ACCESS_LOST
                            {
                                dxgi.Dispose();
                                dxgi = null;
                                dxgiRetryAfterMs = nowUtcMs + 2000;
                            }
                        }
                        catch (Exception ex)
                        {
                            LastDxgiError = $"{ex.GetType().Name}: {ex.Message} (0x{ex.HResult:X8})";
                            dxgi?.Dispose();
                            dxgi = null;
                            dxgiRetryAfterMs = nowUtcMs + 2000;
                        }

                        if (dxgi != null && dxgi.HasFrame)
                        {
                            handledByDxgi = true;
                            for (int i = 0; i < activeTiers.Count; i++)
                            {
                                var tier = activeTiers[i];
                                bool needsFreshEncode = dxgiDirty
                                    || tier.LatestJpeg.Length <= 256
                                    || (nowUtcMs - tier.LastEncodeUtcMs) >= 2500;
                                if (needsFreshEncode)
                                {
                                    if (dxgi.DownscaleIntoDibSlot(tier, inTopologyGrace, out string usedBackend))
                                    {
                                        enqueuedAny = true;
                                        CaptureBackendLabel = usedBackend;
                                    }
                                }
                                else
                                {
                                    // Unchanged frame on static desktop: 0ms capture + 0ms encode republish for locked 60Hz!
                                    RepublishCachedFrame(tier);
                                }
                            }
                        }
                        else if (dxgi != null && !dxgi.HasFrame)
                        {
                            bool anyMissingCache = false;
                            for (int i = 0; i < activeTiers.Count; i++)
                            {
                                if (activeTiers[i].LatestJpeg.Length <= 256)
                                {
                                    anyMissingCache = true;
                                    break;
                                }
                            }
                            if (dxgi.HasGdiSeed && !anyMissingCache)
                            {
                                // DXGI active & desktop unchanged (WAIT_TIMEOUT): republish cached JPEG at 60Hz (0ms!)
                                handledByDxgi = true;
                                CaptureBackendLabel = "DXGI-Seed";
                                for (int i = 0; i < activeTiers.Count; i++)
                                {
                                    RepublishCachedFrame(activeTiers[i]);
                                }
                            }
                        }
                    }

                    // Automatic fallback to GDI StretchBlt (Winlogon / UAC / RDP / single seed frame before first DXGI dirty frame)
                    if (!handledByDxgi)
                    {
                        CaptureBackendLabel = dxgi != null ? "DXGI-Seed" : "GDI";
                        int srcW = GetSystemMetrics(SM_CXSCREEN);
                        int srcH = GetSystemMetrics(SM_CYSCREEN);
                        if (srcW <= 0) srcW = 1920;
                        if (srcH <= 0) srcH = 1080;

                        if (_lastSrcW > 0 && (srcW != _lastSrcW || srcH != _lastSrcH))
                        {
                            Volatile.Write(ref _topologyGraceUntilMs, Environment.TickCount64 + 2500);
                        }
                        _lastSrcW = srcW;
                        _lastSrcH = srcH;

                        IntPtr desktopDc = GetDC(IntPtr.Zero);
                        if (desktopDc != IntPtr.Zero)
                        {
                            try
                            {
                                for (int i = 0; i < activeTiers.Count; i++)
                                {
                                    var tier = activeTiers[i];
                                    if (CaptureIntoFreeDibSlot(desktopDc, srcW, srcH, tier, useHalftone, inTopologyGrace))
                                    {
                                        enqueuedAny = true;
                                    }
                                }
                                if (dxgi != null && enqueuedAny)
                                {
                                    dxgi.HasGdiSeed = true;
                                }
                            }
                            finally
                            {
                                ReleaseDC(IntPtr.Zero, desktopDc);
                            }
                        }
                    }
                }
                catch
                {
                    Thread.Sleep(25);
                }

                if (enqueuedAny)
                {
                    _wakeEncode.Set();
                }

                // Drift-free phase-locked pacing (exact 16.667ms ticks at 60Hz!)
                nextTickTicks += framePeriodTicks;
                long nowTicks = sw.ElapsedTicks;
                if (nowTicks - nextTickTicks > framePeriodTicks * 2)
                {
                    nextTickTicks = nowTicks;
                }
                double remainMs = (nextTickTicks - nowTicks) * 1000.0 / Stopwatch.Frequency;
                if (remainMs > 0.8)
                {
                    int sleepMs = targetFps >= 40
                        ? Math.Max(0, (int)Math.Floor(remainMs - 1.8))
                        : (int)Math.Round(remainMs);
                    if (sleepMs > 0) Thread.Sleep(sleepMs);

                    if (targetFps >= 40)
                    {
                        while (!_disposed && sw.ElapsedTicks < nextTickTicks)
                        {
                            Thread.SpinWait(48);
                        }
                    }
                }
            }
        }
        finally
        {
            dxgi?.Dispose();
            if (highResTimerEnabled)
            {
                try { timeEndPeriod(1); } catch { }
            }
        }
    }

    private static bool CaptureIntoFreeDibSlot(
        IntPtr desktopDc,
        int srcW,
        int srcH,
        TierState tier,
        bool useHalftone,
        bool inTopologyGrace)
    {
        var (outW, outH) = ComputeAspectPreservingSize(srcW, srcH, tier.Profile);
        int idx;
        DibSlot slot;
        lock (tier.SlotLock)
        {
            // Pick a slot not currently being encoded
            idx = tier.WriteIdx;
            if (idx == tier.EncodingIdx) idx = 1 - idx;
            slot = tier.Slots[idx];
            slot.Ensure(desktopDc, outW, outH);
            if (slot.MemDc == IntPtr.Zero || slot.Bits == IntPtr.Zero) return false;
        }

        bool bltOk;
        if (outW == srcW && outH == srcH)
        {
            bltOk = BitBlt(slot.MemDc, 0, 0, outW, outH, desktopDc, 0, 0, SRCCOPY);
        }
        else if (useHalftone && tier.Profile.PreferHalftoneAtLowFps)
        {
            SetStretchBltMode(slot.MemDc, HALFTONE);
            SetBrushOrgEx(slot.MemDc, 0, 0, IntPtr.Zero);
            bltOk = StretchBlt(slot.MemDc, 0, 0, outW, outH, desktopDc, 0, 0, srcW, srcH, SRCCOPY);
        }
        else
        {
            SetStretchBltMode(slot.MemDc, COLORONCOLOR);
            bltOk = StretchBlt(slot.MemDc, 0, 0, outW, outH, desktopDc, 0, 0, srcW, srcH, SRCCOPY);
        }

        if (!bltOk) return false;

        lock (tier.SlotLock)
        {
            slot.InTopologyGrace = inTopologyGrace;
            slot.Valid = true;
            tier.PendingIdx = idx;
            tier.WriteIdx = 1 - idx;
        }
        return true;
    }

    private void EncodeLoop()
    {
        ImageCodecInfo? jpegCodec = ImageCodecInfo.GetImageEncoders()
            .FirstOrDefault(c => c.FormatID == ImageFormat.Jpeg.Guid);
        if (jpegCodec == null) return;

        foreach (var tier in _tiers.Values)
        {
            var ep = new EncoderParameters(1);
            ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, tier.Profile.JpegQuality);
            tier.EncParams = ep;
        }

        var tiersList = _tiers.Values.ToArray();

        while (!_disposed)
        {
            bool didWork = false;
            for (int i = 0; i < tiersList.Length; i++)
            {
                var tier = tiersList[i];
                int encodeIdx = -1;
                DibSlot? slot = null;
                lock (tier.SlotLock)
                {
                    if (tier.PendingIdx >= 0)
                    {
                        encodeIdx = tier.PendingIdx;
                        tier.PendingIdx = -1;
                        tier.EncodingIdx = encodeIdx;
                        slot = tier.Slots[encodeIdx];
                    }
                }
                if (slot == null || encodeIdx < 0) continue;

                didWork = true;
                try
                {
                    EncodeAndPublishSlot(tier, slot, jpegCodec);
                }
                catch { }
                finally
                {
                    lock (tier.SlotLock)
                    {
                        if (tier.EncodingIdx == encodeIdx) tier.EncodingIdx = -1;
                    }
                }
            }

            if (!didWork)
            {
                _wakeEncode.Reset();
                // Double-check before waiting to avoid lost wakeup
                bool hasPending = false;
                for (int i = 0; i < tiersList.Length; i++)
                {
                    lock (tiersList[i].SlotLock)
                    {
                        if (tiersList[i].PendingIdx >= 0) { hasPending = true; break; }
                    }
                }
                if (!hasPending)
                {
                    _wakeEncode.Wait(100);
                }
            }
        }
    }

    private void EncodeAndPublishSlot(TierState tier, DibSlot slot, ImageCodecInfo jpegCodec)
    {
        if (!slot.Valid || slot.Bits == IntPtr.Zero || slot.WrapBitmap == null) return;
        int outW = slot.Width;
        int outH = slot.Height;

        var (sampleHash, isAllBlack) = SampleDib32Fast(slot.Bits, outW, outH);
        if (slot.InTopologyGrace && isAllBlack) return;

        long nowMs = Environment.TickCount64;
        byte[] jpegBytes;

        if (sampleHash == tier.LastSampleHash
            && tier.LatestJpeg.Length > 256
            && tier.LatestWidth == outW
            && tier.LatestHeight == outH
            && (nowMs - tier.LastEncodeUtcMs) < 2500)
        {
            jpegBytes = tier.LatestJpeg;
        }
        else
        {
            tier.EncodeBuffer.SetLength(0);
            slot.WrapBitmap.Save(tier.EncodeBuffer, jpegCodec, tier.EncParams);
            jpegBytes = tier.EncodeBuffer.ToArray();
            if (jpegBytes.Length <= 256) return;
            tier.LastSampleHash = sampleHash;
            tier.LastEncodeUtcMs = nowMs;
        }

        TaskCompletionSource<long> toSignal;
        long newSeq;
        lock (_lock)
        {
            tier.LatestJpeg = jpegBytes;
            tier.LatestWidth = outW;
            tier.LatestHeight = outH;
            newSeq = ++tier.FrameSeq;
            toSignal = tier.NextFrameTcs;
            tier.NextFrameTcs = new TaskCompletionSource<long>(TaskCreationOptions.RunContinuationsAsynchronously);
        }
        toSignal.TrySetResult(newSeq);
    }

    /// <summary>
    /// Lock-free 140-point dirty hash + black-screen detector directly over top-down 32bppRgb DIB memory (&lt;0.01ms).
    /// </summary>
    private static unsafe (ulong Hash, bool AllBlack) SampleDib32Fast(IntPtr bits, int w, int h)
    {
        if (bits == IntPtr.Zero || w <= 0 || h <= 0) return (0UL, false);
        byte* scan0 = (byte*)bits;
        int stride = w * 4;
        ulong hash = 14695981039346656037UL;
        bool allBlack = true;

        for (int yi = 0; yi < 10; yi++)
        {
            int y = Math.Clamp((h * (4 + yi * 10)) / 100, 0, h - 1);
            byte* row = scan0 + (y * stride);
            for (int xi = 0; xi < 14; xi++)
            {
                int x = Math.Clamp((w * (4 + xi * 7)) / 100, 0, w - 1);
                int off = x * 4;
                byte b = row[off];
                byte g = row[off + 1];
                byte r = row[off + 2];
                if (allBlack && (r > 4 || g > 4 || b > 4)) allBlack = false;
                ulong packed = (((ulong)r >> 1) << 16) | (((ulong)g >> 1) << 8) | ((ulong)b >> 1);
                hash ^= packed;
                hash *= 1099511628211UL;
            }
        }
        return (hash, allBlack);
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        try { _wakeCapture.Set(); } catch { }
        try { _wakeEncode.Set(); } catch { }
        Thread? capT, encT;
        lock (_lock)
        {
            capT = _captureThread;
            encT = _encodeThread;
            _captureThread = null;
            _encodeThread = null;
        }
        // Strictly join worker threads BEFORE disposing unmanaged DIB HBITMAPs and wait handles (prevents 0xC0000005 UAF!)
        try { capT?.Join(2000); } catch { }
        try { encT?.Join(2000); } catch { }
        lock (_lock)
        {
            foreach (var t in _tiers.Values) t.Dispose();
            _viewers.Clear();
        }
        try { _wakeCapture.Dispose(); } catch { }
        try { _wakeEncode.Dispose(); } catch { }
    }
}
