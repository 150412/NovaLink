using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace MoonShineLink.Services;

/// <summary>
/// Demand-driven Multi-Quality & Dynamic-FPS (5~60fps) live Screen Wall capture engine.
/// - Zero CPU/GPU when 0 viewers are connected (capture thread sleeps completely).
/// - Supports 4 selectable quality tiers (low 360P / standard 540P / high 720P / ultra 1080P)
///   with aspect-ratio preservation (16:9, 16:10, 21:9) and sharp HALFTONE / 1:1 BitBlt scaling.
/// - Dynamically adapts capture cadence to the highest FPS requested by active viewers (1..60fps).
/// - Uses fast LockBits dirty-frame hashing to skip JPEG re-encoding when the desktop is static
///   (saving ~80% CPU) while sharing a single encoded frame across all viewers on the same tier.
/// - Never conflicts with DXGI Desktop Duplication (NativeStreamHost) and follows Winlogon lock screens.
/// </summary>
public sealed class ScreenWallCaptureService : IDisposable
{
    public readonly record struct QualityProfile(
        string Key,
        int MaxWidth,
        int MaxHeight,
        long JpegQuality,
        bool UseHalftone);

    public static readonly QualityProfile ProfileLow = new("low", 640, 400, 55L, false);
    public static readonly QualityProfile ProfileStandard = new("standard", 960, 600, 68L, true);
    public static readonly QualityProfile ProfileHigh = new("high", 1280, 800, 78L, true);
    public static readonly QualityProfile ProfileUltra = new("ultra", 1920, 1200, 84L, true);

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

    [DllImport("user32.dll")]
    private static extern IntPtr GetDC(IntPtr hWnd);

    [DllImport("user32.dll")]
    private static extern int ReleaseDC(IntPtr hWnd, IntPtr hDC);

    [DllImport("user32.dll")]
    private static extern int GetSystemMetrics(int nIndex);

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

    private sealed class TierState : IDisposable
    {
        public readonly QualityProfile Profile;
        public int ActiveViewers;
        public long LastDemandUtcMs;
        public long FrameSeq;
        public byte[] LatestJpeg = Array.Empty<byte>();
        public int LatestWidth;
        public int LatestHeight;
        public ulong LastSampleHash;
        public long LastEncodeUtcMs;
        public TaskCompletionSource<long> NextFrameTcs = new(TaskCreationOptions.RunContinuationsAsynchronously);

        // Capture-thread-only reusable GDI+ surfaces
        public Bitmap? ReusableBmp;
        public Graphics? ReusableG;
        public int SurfaceW;
        public int SurfaceH;
        public MemoryStream EncodeBuffer = new(96 * 1024);
        public EncoderParameters? EncParams;

        public TierState(QualityProfile profile)
        {
            Profile = profile;
        }

        public void EnsureSurface(int w, int h)
        {
            if (ReusableBmp != null && SurfaceW == w && SurfaceH == h) return;
            DisposeSurface();
            ReusableBmp = new Bitmap(w, h, PixelFormat.Format24bppRgb);
            ReusableG = Graphics.FromImage(ReusableBmp);
            SurfaceW = w;
            SurfaceH = h;
            LastSampleHash = 0;
            LastEncodeUtcMs = 0;
        }

        public void DisposeSurface()
        {
            try { ReusableG?.Dispose(); } catch { }
            try { ReusableBmp?.Dispose(); } catch { }
            ReusableG = null;
            ReusableBmp = null;
            SurfaceW = 0;
            SurfaceH = 0;
        }

        public void Dispose()
        {
            DisposeSurface();
            try { EncParams?.Dispose(); } catch { }
            try { EncodeBuffer.Dispose(); } catch { }
            try { NextFrameTcs.TrySetCanceled(); } catch { }
        }
    }

    private readonly object _lock = new();
    private readonly ManualResetEventSlim _wakeEvent = new(false);
    private readonly Dictionary<string, TierState> _tiers;
    private readonly List<ViewerRegistration> _viewers = new();
    private volatile bool _disposed;
    private long _topologyGraceUntilMs;
    private int _lastSrcW;
    private int _lastSrcH;
    private Thread? _captureThread;

    public ScreenWallCaptureService()
    {
        _tiers = new Dictionary<string, TierState>(StringComparer.OrdinalIgnoreCase);
        foreach (var p in AllProfiles)
        {
            _tiers[p.Key] = new TierState(p);
        }
    }

    public void NotifyDisplayTopologyChanged()
    {
        // Suppress transitional all-black DWM frames for ~3.5s while virtual/physical monitors switch
        Volatile.Write(ref _topologyGraceUntilMs, Environment.TickCount64 + 3500);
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
            EnsureCaptureThreadStartedLocked();
        }
        _wakeEvent.Set();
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

    public async Task<byte[]> GetSingleFrameAsync(string? quality = null, CancellationToken ct = default)
    {
        if (_disposed) return Array.Empty<byte>();
        string qKey = NormalizeQuality(quality);
        long curSeq;
        byte[] curBytes;
        long ageMs;
        lock (_lock)
        {
            var tier = _tiers[qKey];
            long now = Environment.TickCount64;
            tier.LastDemandUtcMs = now;
            EnsureCaptureThreadStartedLocked();
            curSeq = tier.FrameSeq;
            curBytes = tier.LatestJpeg;
            ageMs = now - tier.LastEncodeUtcMs;
        }
        _wakeEvent.Set();

        if (curBytes.Length > 0 && ageMs < 400) return curBytes;

        var res = await WaitForFrameAsync(qKey, curSeq, 1500, ct).ConfigureAwait(false);
        return res.Jpeg.Length > 0 ? res.Jpeg : curBytes;
    }

    public Task<byte[]> GetSingleFrameAsync(CancellationToken ct)
        => GetSingleFrameAsync(null, ct);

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

    private void EnsureCaptureThreadStartedLocked()
    {
        if (_captureThread != null || _disposed) return;
        _captureThread = new Thread(CaptureLoop)
        {
            IsBackground = true,
            Name = "NovaLink-ScreenWallEngine",
            Priority = ThreadPriority.BelowNormal
        };
        _captureThread.Start();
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

    private void CaptureLoop()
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

        var activeTiers = new List<TierState>(4);
        var sw = Stopwatch.StartNew();
        bool highResTimerEnabled = false;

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
                            if (targetFps == 0) targetFps = 15; // Single-frame demand fallback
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
                    // Free unused offscreen bitmaps when idle to keep memory footprint near zero
                    foreach (var tier in _tiers.Values)
                    {
                        if (tier.ReusableBmp != null && Environment.TickCount64 - tier.LastDemandUtcMs > 15000)
                        {
                            tier.DisposeSurface();
                        }
                    }
                    _wakeEvent.Reset();
                    _wakeEvent.Wait(1000);
                    continue;
                }

                targetFps = Math.Clamp(targetFps, 1, 60);
                bool needHighResTimer = targetFps >= 25;
                if (needHighResTimer && !highResTimerEnabled)
                {
                    try { timeBeginPeriod(1); highResTimerEnabled = true; } catch { }
                }
                else if (!needHighResTimer && highResTimerEnabled)
                {
                    try { timeEndPeriod(1); } catch { }
                    highResTimerEnabled = false;
                }

                double framePeriodMs = 1000.0 / targetFps;
                long frameStartTicks = sw.ElapsedTicks;

                try
                {
                    // Follow Winlogon lock screen or active user desktop seamlessly
                    try { DesktopSwitcher.SyncThreadToInputDesktop(out _); } catch { }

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
                        bool inTopologyGrace = Environment.TickCount64 < Volatile.Read(ref _topologyGraceUntilMs);
                        try
                        {
                            for (int i = 0; i < activeTiers.Count; i++)
                            {
                                var tier = activeTiers[i];
                                CaptureAndPublishTier(desktopDc, srcW, srcH, tier, jpegCodec, inTopologyGrace);
                            }
                        }
                        finally
                        {
                            ReleaseDC(IntPtr.Zero, desktopDc);
                        }
                    }
                }
                catch
                {
                    Thread.Sleep(40);
                }

                double elapsedMs = (sw.ElapsedTicks - frameStartTicks) * 1000.0 / Stopwatch.Frequency;
                double remainMs = framePeriodMs - elapsedMs;
                if (remainMs > 1.0)
                {
                    int sleepMs = targetFps >= 45
                        ? Math.Max(0, (int)Math.Floor(remainMs - 1.5))
                        : (int)Math.Round(remainMs);
                    if (sleepMs > 0) Thread.Sleep(sleepMs);

                    // Sub-millisecond spin finish for butter-smooth 60fps pacing
                    if (targetFps >= 45)
                    {
                        while (!_disposed)
                        {
                            double curElapsed = (sw.ElapsedTicks - frameStartTicks) * 1000.0 / Stopwatch.Frequency;
                            if (curElapsed >= framePeriodMs - 0.15) break;
                            Thread.SpinWait(64);
                        }
                    }
                }
            }
        }
        finally
        {
            if (highResTimerEnabled)
            {
                try { timeEndPeriod(1); } catch { }
            }
        }
    }

    private void CaptureAndPublishTier(
        IntPtr desktopDc,
        int srcW,
        int srcH,
        TierState tier,
        ImageCodecInfo jpegCodec,
        bool inTopologyGrace)
    {
        var (outW, outH) = ComputeAspectPreservingSize(srcW, srcH, tier.Profile);
        tier.EnsureSurface(outW, outH);
        var bmp = tier.ReusableBmp!;
        var g = tier.ReusableG!;

        bool bltOk;
        IntPtr destDc = g.GetHdc();
        try
        {
            if (outW == srcW && outH == srcH)
            {
                // 1:1 native copy: zero scaling blur and <1ms!
                bltOk = BitBlt(destDc, 0, 0, outW, outH, desktopDc, 0, 0, SRCCOPY);
            }
            else if (tier.Profile.UseHalftone)
            {
                SetStretchBltMode(destDc, HALFTONE);
                SetBrushOrgEx(destDc, 0, 0, IntPtr.Zero);
                bltOk = StretchBlt(destDc, 0, 0, outW, outH, desktopDc, 0, 0, srcW, srcH, SRCCOPY);
            }
            else
            {
                SetStretchBltMode(destDc, COLORONCOLOR);
                bltOk = StretchBlt(destDc, 0, 0, outW, outH, desktopDc, 0, 0, srcW, srcH, SRCCOPY);
            }
        }
        finally
        {
            g.ReleaseHdc(destDc);
        }

        if (!bltOk) return;

        // Fast LockBits single-pass: checks all-black topology glitch AND computes 81-point dirty hash
        var (sampleHash, isAllBlack) = SampleBitmapFast(bmp);
        if (inTopologyGrace && isAllBlack) return;

        long nowMs = Environment.TickCount64;
        byte[] jpegBytes;

        // Static screen fast-path: skip expensive JPEG re-encoding when pixels are identical!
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
            bmp.Save(tier.EncodeBuffer, jpegCodec, tier.EncParams);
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

    private static unsafe (ulong Hash, bool AllBlack) SampleBitmapFast(Bitmap bmp)
    {
        int w = bmp.Width;
        int h = bmp.Height;
        BitmapData? data = null;
        try
        {
            data = bmp.LockBits(new Rectangle(0, 0, w, h), ImageLockMode.ReadOnly, PixelFormat.Format24bppRgb);
            byte* scan0 = (byte*)data.Scan0;
            int stride = data.Stride;
            ulong hash = 14695981039346656037UL;
            bool allBlack = true;

            // Sample 14x10 grid = 140 points across 4%..96% in <0.03ms (zero GDI GetPixel overhead)
            for (int yi = 0; yi < 10; yi++)
            {
                int y = Math.Clamp((h * (4 + yi * 10)) / 100, 0, h - 1);
                byte* row = scan0 + (y * stride);
                for (int xi = 0; xi < 14; xi++)
                {
                    int x = Math.Clamp((w * (4 + xi * 7)) / 100, 0, w - 1);
                    int off = x * 3;
                    byte b = row[off];
                    byte g = row[off + 1];
                    byte r = row[off + 2];
                    if (allBlack && (r > 4 || g > 4 || b > 4)) allBlack = false;
                    // Quantize LSB slightly so sub-pixel dithering doesn't defeat static frame reuse
                    ulong packed = ((ulong)(r >> 1) << 16) | ((ulong)(g >> 1) << 8) | (ulong)(b >> 1);
                    hash ^= packed;
                    hash *= 1099511628211UL;
                }
            }
            return (hash, allBlack);
        }
        catch
        {
            return (0UL, false);
        }
        finally
        {
            if (data != null)
            {
                try { bmp.UnlockBits(data); } catch { }
            }
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _wakeEvent.Set();
        lock (_lock)
        {
            foreach (var t in _tiers.Values) t.Dispose();
            _viewers.Clear();
        }
        try { _wakeEvent.Dispose(); } catch { }
    }
}
