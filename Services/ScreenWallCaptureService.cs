using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace MoonShineLink.Services;

/// <summary>
/// Demand-driven 30fps live Screen Wall capture engine (Zero CPU/GPU when 0 viewers are connected).
/// - Uses Win32 GDI StretchBlt(COLORONCOLOR) directly into a reusable 640x360 offscreen bitmap
///   so it NEVER conflicts with DXGI Desktop Duplication (NativeStreamHost) and costs <2.5ms/frame.
/// - Attaches cleanly to the active input desktop (DesktopSwitcher) so even Windows Lock Screen previews work.
/// - Shares one single encoded JPEG frame across ALL concurrent Android & PC Screen Wall viewers.
/// </summary>
public sealed class ScreenWallCaptureService : IDisposable
{
    private const int TargetWidth = 640;
    private const int TargetHeight = 360;
    private const int CaptureFps = 30;
    private const long JpegQuality = 62L;
    private const int SRCCOPY = 0x00CC0020;
    private const int COLORONCOLOR = 3;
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
    private static extern bool StretchBlt(
        IntPtr hdcDest, int xDest, int yDest, int wDest, int hDest,
        IntPtr hdcSrc, int xSrc, int ySrc, int wSrc, int hSrc, int rop);

    private readonly object _lock = new();
    private readonly ManualResetEventSlim _wakeEvent = new(false);
    private volatile bool _disposed;
    private int _activeViewers;
    private long _lastDemandUtcMs;
    private long _topologyGraceUntilMs;
    private int _lastSrcW;
    private int _lastSrcH;

    private long _frameSeq;
    private byte[] _latestJpeg = Array.Empty<byte>();
    private TaskCompletionSource<long> _nextFrameTcs = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private Thread? _captureThread;

    public void NotifyDisplayTopologyChanged()
    {
        // Suppress transitional all-black DWM frames for ~3.5s while virtual/physical monitors switch
        Volatile.Write(ref _topologyGraceUntilMs, Environment.TickCount64 + 3500);
        lock (_lock)
        {
            _latestJpeg = Array.Empty<byte>();
        }
    }

    public void AddViewer()
    {
        if (_disposed) return;
        lock (_lock)
        {
            _activeViewers++;
            _lastDemandUtcMs = Environment.TickCount64;
            EnsureCaptureThreadStartedLocked();
        }
        _wakeEvent.Set();
    }

    public void RemoveViewer()
    {
        lock (_lock)
        {
            if (_activeViewers > 0) _activeViewers--;
            _lastDemandUtcMs = Environment.TickCount64;
        }
    }

    public async Task<byte[]> GetSingleFrameAsync(CancellationToken ct = default)
    {
        if (_disposed) return Array.Empty<byte>();
        lock (_lock)
        {
            _lastDemandUtcMs = Environment.TickCount64;
            EnsureCaptureThreadStartedLocked();
            if (_latestJpeg.Length > 0 && Environment.TickCount64 - _lastDemandUtcMs < 150)
            {
                // Still trigger wake to keep fresh
            }
        }
        _wakeEvent.Set();

        long curSeq;
        byte[] curBytes;
        lock (_lock)
        {
            curSeq = _frameSeq;
            curBytes = _latestJpeg;
        }
        if (curBytes.Length > 0) return curBytes;

        var res = await WaitForFrameAsync(curSeq, 1500, ct).ConfigureAwait(false);
        return res.Jpeg;
    }

    public async Task<(long Seq, byte[] Jpeg)> WaitForFrameAsync(long lastSeenSeq, int timeoutMs, CancellationToken ct)
    {
        Task<long> waiter;
        lock (_lock)
        {
            _lastDemandUtcMs = Environment.TickCount64;
            if (_frameSeq > lastSeenSeq && _latestJpeg.Length > 0)
            {
                return (_frameSeq, _latestJpeg);
            }
            waiter = _nextFrameTcs.Task;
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
            return (_frameSeq, _latestJpeg);
        }
    }

    private void EnsureCaptureThreadStartedLocked()
    {
        if (_captureThread != null || _disposed) return;
        _captureThread = new Thread(CaptureLoop)
        {
            IsBackground = true,
            Name = "NovaLink-ScreenWall30fps",
            Priority = ThreadPriority.BelowNormal
        };
        _captureThread.Start();
    }

    private void CaptureLoop()
    {
        ImageCodecInfo? jpegCodec = ImageCodecInfo.GetImageEncoders()
            .FirstOrDefault(c => c.FormatID == ImageFormat.Jpeg.Guid);
        if (jpegCodec == null) return;

        using var encParams = new EncoderParameters(1);
        encParams.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, JpegQuality);

        using var targetBmp = new Bitmap(TargetWidth, TargetHeight, PixelFormat.Format24bppRgb);
        using var targetG = Graphics.FromImage(targetBmp);
        using var ms = new MemoryStream(48 * 1024);

        long framePeriodTicks = TimeSpan.TicksPerSecond / CaptureFps; // 33.33ms for 30fps
        var sw = System.Diagnostics.Stopwatch.StartNew();

        while (!_disposed)
        {
            bool hasDemand;
            lock (_lock)
            {
                hasDemand = _activeViewers > 0 || (Environment.TickCount64 - _lastDemandUtcMs < 2500);
            }
            if (!hasDemand)
            {
                _wakeEvent.Reset();
                // Sleep completely with 0% CPU until a viewer connects
                _wakeEvent.Wait(1000);
                continue;
            }

            long frameStart = sw.ElapsedTicks;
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
                    bool bltOk = false;
                    try
                    {
                        IntPtr destDc = targetG.GetHdc();
                        try
                        {
                            SetStretchBltMode(destDc, COLORONCOLOR);
                            bltOk = StretchBlt(destDc, 0, 0, TargetWidth, TargetHeight, desktopDc, 0, 0, srcW, srcH, SRCCOPY);
                        }
                        finally
                        {
                            targetG.ReleaseHdc(destDc);
                        }
                    }
                    finally
                    {
                        ReleaseDC(IntPtr.Zero, desktopDc);
                    }

                    if (!bltOk)
                    {
                        Thread.Sleep(50);
                        continue;
                    }

                    // During virtual-display teardown/switch, DWM briefly outputs pure-black 0x000000 frames;
                    // skip publishing them until real desktop content is repainted!
                    if (Environment.TickCount64 < Volatile.Read(ref _topologyGraceUntilMs) && IsAllBlackSample(targetBmp))
                    {
                        Thread.Sleep(50);
                        continue;
                    }

                    ms.SetLength(0);
                    targetBmp.Save(ms, jpegCodec, encParams);
                    byte[] jpegCopy = ms.ToArray();

                    if (jpegCopy.Length > 256)
                    {
                        TaskCompletionSource<long> toSignal;
                        long newSeq;
                        lock (_lock)
                        {
                            _latestJpeg = jpegCopy;
                            newSeq = ++_frameSeq;
                            toSignal = _nextFrameTcs;
                            _nextFrameTcs = new TaskCompletionSource<long>(TaskCreationOptions.RunContinuationsAsynchronously);
                        }
                        toSignal.TrySetResult(newSeq);
                    }
                }
            }
            catch
            {
                Thread.Sleep(60);
            }

            long elapsed = sw.ElapsedTicks - frameStart;
            long remainTicks = framePeriodTicks - elapsed;
            if (remainTicks > TimeSpan.TicksPerMillisecond)
            {
                int sleepMs = (int)(remainTicks / TimeSpan.TicksPerMillisecond);
                if (sleepMs > 0) Thread.Sleep(sleepMs);
            }
        }
    }

    private static bool IsAllBlackSample(Bitmap bmp)
    {
        try
        {
            int w = bmp.Width;
            int h = bmp.Height;
            for (int yi = 1; yi <= 3; yi++)
            {
                int y = (h * yi) / 4;
                for (int xi = 1; xi <= 3; xi++)
                {
                    int x = (w * xi) / 4;
                    Color c = bmp.GetPixel(x, y);
                    if (c.R > 4 || c.G > 4 || c.B > 4) return false;
                }
            }
            return true;
        }
        catch { return false; }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _wakeEvent.Set();
        try { _nextFrameTcs.TrySetCanceled(); } catch { }
        try { _wakeEvent.Dispose(); } catch { }
    }
}
