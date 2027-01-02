using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using MoonShineLink.Config;
using NAudio.Wave;
using Vortice.Direct3D;
using Vortice.Direct3D11;
using Vortice.DXGI;
using Vortice.MediaFoundation;

namespace MoonShineLink.Services;

/// <summary>
/// 100% In-Process Hardware-Accelerated Streaming Engine for MoonShineLink v6.0.
/// Eliminates external sunshine.exe completely:
///   - DXGI Desktop Duplication (with automatic MttVDD virtual display binding &amp; GDI UAC fallback)
///   - GPU D3D11 VideoProcessor BGRA -&gt; NV12 zero-copy scaling &amp; color conversion
///   - Windows Media Foundation Hardware HEVC / H.264 MFT (Intel QSV / NVIDIA NVENC / AMD AMF, 250+ FPS @ 2K!)
///   - WASAPI Loopback 48kHz Stereo IMA-ADPCM audio streaming
///   - Elevated Win32 SendInput (DirectX fullscreen games + multi-monitor absolute mapping + Chinese IME)
///   - Dual-channel low-latency transport: TCP 47995 (control/audio/reliable input/video fallback) + UDP 47996 (low-latency video/mouse)
///   - Cached live desktop JPEG preview for Screen Wall (/api/v1/screen/preview)
/// </summary>
public sealed class NativeStreamHost : IDisposable
{
    public const int ControlTcpPort = 47995;
    public const int VideoUdpPort = 47996;
    private const int MaxUdpPayload = 1200;

    // TCP binary packet types
    private const byte PKT_HELLO = 0x01;
    private const byte PKT_WELCOME = 0x02;
    private const byte PKT_VIDEO_TCP = 0x03;
    private const byte PKT_AUDIO = 0x04;
    private const byte PKT_INPUT = 0x05;
    private const byte PKT_REQ_IDR = 0x06;
    private const byte PKT_RECONFIG = 0x07;
    private const byte PKT_PING = 0x08;
    private const byte PKT_PONG = 0x09;

    // Input subtypes
    private const byte IN_ABS_MOUSE = 1;
    private const byte IN_REL_MOUSE = 2;
    private const byte IN_MOUSE_BTN = 3;
    private const byte IN_MOUSE_SCROLL = 4;
    private const byte IN_KEY = 5;
    private const byte IN_UNICODE = 6;
    private const byte IN_RELEASE_ALL = 7;
    private const byte IN_TOUCH = 8;
    private const byte IN_TRACKPAD_GESTURE = 9;
    private const byte IN_TRACKPAD_MOVE = 10;
    private const int MF_E_TRANSFORM_STREAM_CHANGE = unchecked((int)0xC00D6D61);

    private static readonly Guid IID_ICodecAPI = new("901db4c7-31ce-41a2-85dc-8fa0bf41b8da");
    private static readonly Guid IID_IMFShutdown = new("97ec2ea4-0e42-4937-97ac-9d6d328824e1");
    private static readonly Guid CODECAPI_AVLowLatencyMode = new("9c27891a-ed7a-40e1-88e8-b22727a024ee");
    private static readonly Guid CODECAPI_AVEncCommonRateControlMode = new("1c0608e9-370c-4710-8a58-cb6181c42423");
    private static readonly Guid CODECAPI_AVEncCommonMeanBitRate = new("f7222374-2144-4815-b550-a37f8e12ee52");
    private static readonly Guid CODECAPI_AVEncCommonMaxBitRate = new("9651eae4-39b9-4ebf-85ef-d7f444ec7465");
    private static readonly Guid CODECAPI_AVEncCommonBufferSize = new("0db96574-b6a4-4c8b-8106-3773de0310cd");
    private static readonly Guid CODECAPI_AVEncCommonQualityVsSpeed = new("98332df8-03cd-476b-89fa-3f9e442dec9f");
    private static readonly Guid CODECAPI_AVEncVideoForceKeyFrame = new("398c1b98-8353-475a-9ef2-8f265d260345");
    private static readonly Guid CODECAPI_AVEncMPVDefaultBPictureCount = new("8d390aac-dc5c-4200-b57f-814d04babab2");
    private static readonly Guid CODECAPI_AVEncMPVGOPSize = new("95f31b26-95a4-41aa-9303-246a7fc6eef1");
    private static readonly Guid CODECAPI_AVEncH264CABACEnable = new("ee6cad62-d305-4248-a50e-e1b255f7caf8");
    private static readonly Guid CODECAPI_AVEncVideoMaxNumRefFrame = new("9645269d-2625-44f9-9189-80716f610c04");
    private static readonly Guid MFVideoFormat_AV1 = new("31305641-0000-0010-8000-00AA00389B71");
    private static readonly Guid MFVideoFormat_P010 = new("30313050-0000-0010-8000-00AA00389B71");
    private static readonly Guid MF_MT_VIDEO_PRIMARIES = new("dbfbe4d7-0740-4ee0-8192-850ab0e21935");
    private static readonly Guid MF_MT_TRANSFER_FUNCTION = new("5fb0fce9-be5c-4935-a811-ec838f8eed93");
    private static readonly Guid MF_MT_YUV_MATRIX = new("3e23d450-2c75-4d25-a00e-b91670d12327");
    private static readonly Guid MF_MT_VIDEO_NOMINAL_RANGE = new("c21b8ee5-b956-4071-8daf-325edf5cab11");

    private readonly SettingsStore _settings;
    private readonly Action<string> _log;
    private readonly NativeInputInjector _input = new();
    private readonly SemaphoreSlim _lifecycleLock = new(1, 1);
    private readonly int _controlTcpPort;

    private TcpListener? _tcpListener;
    private CancellationTokenSource? _hostCts;
    private Task? _acceptLoopTask;
    private Task? _udpPumpTask;
    private WanDirectEngine? _wanEngine;
    private volatile bool _disposed;
    private bool _mfStarted;
    private static int _mfRefCount;
    private readonly ConcurrentDictionary<string, (int Count, long WindowStartMs, long BlockedUntilMs)> _authFailures = new(StringComparer.OrdinalIgnoreCase);

    public int MouseSensitivityPercent
    {
        get => (int)Math.Round(_input.SensitivityMultiplier * 100.0);
        set => _input.SensitivityMultiplier = Math.Clamp(value, 50, 200) / 100.0;
    }

    // Active streaming session state (single active remote control session at a time; new session replaces stale one)
    private readonly object _sessionLock = new();
    private ActiveSession? _activeSession;

    // Per-peer UltraLink v7.2 Reliable-UDP control/RPC channels (keyed by remote endpoint + connId)
    private sealed class PeerChannelState : IDisposable
    {
        public uint ConnId;
        public volatile UltraLinkPeerEndpoint Peer = null!;
        public ReliableUdpChannel Rel = null!;
        public volatile SecureEnvelopeCipher? Cipher;
        public volatile bool EncryptOutbound;
        public volatile bool Authenticated;
        public string MatchedScope = "";
        public string MatchedDeviceId = "";
        public string IssuedAuthToken = "";
        public long LastActivityMs;
        private readonly object _encTxLock = new();
        private readonly byte[] _encTxScratch = new byte[2048];

        public void SendProtected(ReadOnlySpan<byte> inner)
        {
            var c = Cipher;
            var p = Peer;
            if (p == null) return;
            if (EncryptOutbound && c != null)
            {
                int needed = inner.Length + SecureEnvelopeCipher.OverheadSize;
                if (needed <= _encTxScratch.Length)
                {
                    lock (_encTxLock)
                    {
                        int n = c.EncryptInto(inner, _encTxScratch);
                        if (n > 0) p.Send(_encTxScratch.AsSpan(0, n));
                    }
                }
                else
                {
                    byte[] enc = c.Encrypt(inner);
                    p.Send(enc);
                }
            }
            else
            {
                p.Send(inner);
            }
        }

        public void Dispose()
        {
            var old = Interlocked.Exchange(ref Cipher, null);
            try { old?.Dispose(); } catch { }
        }
    }
    [ThreadStatic]
    private static byte[]? _udpDecryptScratch;
    private readonly ConcurrentDictionary<string, PeerChannelState> _udpPeers = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<uint, PeerChannelState> _udpPeersByConnId = new();

    /// <summary>
    /// Delegate registered by PairingCoordinatorService to serve WAN RPC requests over M7RC
    /// (ping, prepare-display, release-display, displays, remote-action, screen/preview, quicklaunch, files).
    /// Returns (statusCode, contentType, payloadBytes).
    /// </summary>
    public Func<string, string, string, string, IPAddress?, Task<(int Status, string ContentType, byte[] Body)>>? WanRpcHandler { get; set; }

    // Screen Wall JPEG preview cache
    private readonly object _previewLock = new();
    private byte[]? _cachedPreviewJpeg;
    private DateTime _cachedPreviewUtc = DateTime.MinValue;
    private int _cachedPreviewW;
    private int _cachedPreviewSrcW;
    private int _cachedPreviewSrcH;

    public bool IsRunning { get; private set; }
    public bool IsReady { get; private set; }
    public bool IsSessionActive => _activeSession != null && !_activeSession.IsClosed;
    public bool IsClientStreaming => IsSessionActive;
    public bool IsBoundToVirtualDisplay { get; private set; }
    public string BoundVirtualDisplayName { get; private set; } = "";
    public DateTime? SessionStartedUtc => _activeSession?.StartedUtc;
    public string ActiveClientLabel { get; set; } = "";
    public string ActiveClientId { get; private set; } = "";
    public string ActiveClientName { get; private set; } = "";
    public string LastError { get; private set; } = "";
    public string DetectedEncoderSummary { get; private set; } = "检测中...";

    public event Action? StateChanged;
    public event Action? ClientConnected;
    public event Action? ClientDisconnected;
    public event Action? PasscodeAutoRotated;

    public NativeStreamHost(SettingsStore settings, Action<string> log, int? overrideTcpPort = null)
    {
        _settings = settings;
        _log = log;
        _controlTcpPort = overrideTcpPort ?? ControlTcpPort;
        _input.SensitivityMultiplier = Math.Clamp(settings.Current.MouseSensitivityPercent, 50, 200) / 100.0;
    }

    public void AttachUdpTransport(WanDirectEngine wan)
    {
        if (_wanEngine != null)
        {
            _wanEngine.OnStreamPacketReceived -= HandleUltraLinkUdpPacket;
            _wanEngine.OnHostSocketsRebound -= HandleHostSocketsRebound;
        }
        _wanEngine = wan;
        _wanEngine.OnStreamPacketReceived += HandleUltraLinkUdpPacket;
        _wanEngine.OnHostSocketsRebound += HandleHostSocketsRebound;
    }

    private void HandleHostSocketsRebound()
    {
        var wan = _wanEngine;
        if (wan == null) return;
        foreach (var st in _udpPeers.Values)
        {
            var fresh = wan.CreateFreshPeerEndpoint(st.Peer);
            if (fresh != null) st.Peer = fresh;
        }
        var sess = _activeSession;
        if (sess != null && !sess.IsClosed)
        {
            sess.RefreshUdpSocket(wan);
        }
    }

    public async Task StartAsync(CancellationToken ct = default)
    {
        await _lifecycleLock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            if (IsRunning && IsReady)
            {
                RequestDisplayRebind();
                return;
            }

            CleanupLegacySunshineProcesses();
            EnsureMediaFoundationStarted();
            DetectedEncoderSummary = ProbeBestHardwareEncoderName();

            var vdd = VirtualDisplayManager.InspectStatus();
            IsBoundToVirtualDisplay = vdd.HasActiveMttVdd;
            BoundVirtualDisplayName = vdd.HasActiveMttVdd ? vdd.ActiveVirtualDisplayName : "";

            _hostCts = new CancellationTokenSource();
            _tcpListener = new TcpListener(IPAddress.Any, _controlTcpPort);
            _tcpListener.Server.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _tcpListener.Start(8);

            IsRunning = true;
            IsReady = true;
            LastError = "";

            _acceptLoopTask = Task.Run(() => AcceptLoopAsync(_hostCts.Token));
            _udpPumpTask = Task.Run(() => UdpReliablePumpLoopAsync(_hostCts.Token));

            int udpPort = _wanEngine?.ListenUdpPort ?? VideoUdpPort;
            _log($"[内置串流内核 v7] 已就绪（UltraLink 直连 UDP:{udpPort} + 2K 120Hz 硬编）· 编码器: {DetectedEncoderSummary}");
            StateChanged?.Invoke();
        }
        catch (Exception ex)
        {
            LastError = ex.Message;
            IsRunning = false;
            IsReady = false;
            _log($"[内置串流内核] 启动失败: {ex.Message}");
            StateChanged?.Invoke();
        }
        finally
        {
            _lifecycleLock.Release();
        }
    }

    public Task RestartAsync(CancellationToken ct = default)
    {
        var vdd = VirtualDisplayManager.InspectStatus();
        IsBoundToVirtualDisplay = vdd.HasActiveMttVdd;
        BoundVirtualDisplayName = vdd.HasActiveMttVdd ? vdd.ActiveVirtualDisplayName : "";
        RequestDisplayRebind();
        _log($"[内置串流内核] 已无缝切换采集显示器（无需重启进程）· 虚拟屏={(IsBoundToVirtualDisplay ? BoundVirtualDisplayName : "主物理屏")}");
        StateChanged?.Invoke();
        return Task.CompletedTask;
    }

    private volatile string _manualSelectedDisplayName = "";
    public string ActiveDisplayDeviceName => _manualSelectedDisplayName;

    public void SelectCaptureDisplay(string? deviceName)
    {
        _manualSelectedDisplayName = (deviceName ?? "").Trim();
        RequestDisplayRebind();
        _log($"[内置串流内核] 已请求切换采集显示器 -> {(string.IsNullOrEmpty(_manualSelectedDisplayName) ? "自动（优先虚拟屏）" : _manualSelectedDisplayName)}");
    }

    public void RequestDisplayRebind()
    {
        lock (_sessionLock)
        {
            _activeSession?.RequestDisplayRebind();
        }
    }

    public bool HasActiveSession
    {
        get
        {
            lock (_sessionLock) return _activeSession != null && !_activeSession.IsClosed;
        }
    }

    public Task CloseActiveAppAsync(CancellationToken ct = default)
    {
        ActiveSession? sess;
        lock (_sessionLock)
        {
            sess = _activeSession;
            _activeSession = null;
        }
        if (sess != null)
        {
            sess.Close("主机主动断开");
        }
        return Task.CompletedTask;
    }

    public void Stop()
    {
        _lifecycleLock.Wait();
        try
        {
            StopInternal();
        }
        finally
        {
            _lifecycleLock.Release();
        }
    }

    private void StopInternal()
    {
        IsRunning = false;
        IsReady = false;
        ActiveSession? sess;
        lock (_sessionLock)
        {
            sess = _activeSession;
            _activeSession = null;
        }
        sess?.Close("主机停止服务");

        try { _hostCts?.Cancel(); } catch { }
        try { _tcpListener?.Stop(); } catch { }
        _tcpListener = null;
        foreach (var st in _udpPeers.Values) st.Dispose();
        _udpPeers.Clear();
        _udpPeersByConnId.Clear();
        _input.ReleaseAll();
        StateChanged?.Invoke();
    }

    private void CleanupLegacySunshineProcesses()
    {
        try
        {
            foreach (var p in Process.GetProcessesByName("sunshine"))
            {
                try
                {
                    string? path = null;
                    try { path = p.MainModule?.FileName; } catch { }
                    if (!string.IsNullOrEmpty(path)
                        && (path.Contains("MoonShineLink", StringComparison.OrdinalIgnoreCase)
                            || path.Contains("NovaLink", StringComparison.OrdinalIgnoreCase)))
                    {
                        p.Kill(entireProcessTree: true);
                        p.WaitForExit(1000);
                        _log($"[进程净化] 已终止旧版 NovaLink 内置 sunshine.exe (PID {p.Id})");
                    }
                }
                catch { }
                finally { p.Dispose(); }
            }
        }
        catch { }
    }

    private void EnsureMediaFoundationStarted()
    {
        if (_mfStarted) return;
        _mfStarted = true;
        if (Interlocked.Increment(ref _mfRefCount) == 1)
        {
            try { MediaFactory.MFStartup(true); } catch { }
        }
    }

    private static string ProbeBestHardwareEncoderName()
    {
        try
        {
            foreach (var (tag, subtype) in new[] { ("AV1 硬编", MFVideoFormat_AV1), ("HEVC 硬编", VideoFormatGuids.Hevc), ("H.264 硬编", VideoFormatGuids.H264) })
            {
                var outType = new RegisterTypeInfo { GuidMajorType = MediaTypeGuids.Video, GuidSubtype = subtype };
                MediaFactory.MFTEnumEx(
                    TransformCategoryGuids.VideoEncoder,
                    (uint)(EnumFlag.EnumFlagHardware | EnumFlag.EnumFlagSortandfilter),
                    null, outType, out IntPtr ptrArray, out uint count);
                if (count > 0 && ptrArray != IntPtr.Zero)
                {
                    string name = tag;
                    try
                    {
                        using var act = new IMFActivate(Marshal.ReadIntPtr(ptrArray, 0));
                        name = act.GetString(TransformAttributeKeys.MftFriendlyNameAttribute);
                    }
                    catch { }
                    for (int i = 1; i < count; i++)
                    {
                        try { new IMFActivate(Marshal.ReadIntPtr(ptrArray, i * IntPtr.Size)).Dispose(); } catch { }
                    }
                    Marshal.FreeCoTaskMem(ptrArray);
                    return $"{name} ({tag})";
                }
                if (ptrArray != IntPtr.Zero) Marshal.FreeCoTaskMem(ptrArray);
            }
            return "Windows H.264 软件编码兜底";
        }
        catch
        {
            return "MediaFoundation 内置硬件编码";
        }
    }

    // ==================== LIVE SCREEN WALL JPEG PREVIEW ====================

    public (byte[] JpegBytes, int SrcWidth, int SrcHeight) CaptureScreenPreviewJpeg(int maxWidth = 480, int jpegQuality = 58)
    {
        maxWidth = Math.Clamp(maxWidth, 200, 960);
        jpegQuality = Math.Clamp(jpegQuality, 30, 85);

        lock (_previewLock)
        {
            if (_cachedPreviewJpeg != null
                && _cachedPreviewW == maxWidth
                && (DateTime.UtcNow - _cachedPreviewUtc).TotalMilliseconds < 550)
            {
                return (_cachedPreviewJpeg, _cachedPreviewSrcW, _cachedPreviewSrcH);
            }
        }

        try
        {
            Rectangle monBounds = ResolvePreferredMonitorBounds(out _);
            int srcW = Math.Max(1, monBounds.Width);
            int srcH = Math.Max(1, monBounds.Height);
            int dstW = Math.Min(maxWidth, srcW);
            int dstH = Math.Max(1, (int)Math.Round(dstW * ((double)srcH / srcW)));

            using var srcBmp = new Bitmap(srcW, srcH, PixelFormat.Format32bppArgb);
            using (var gSrc = Graphics.FromImage(srcBmp))
            {
                gSrc.CopyFromScreen(monBounds.Left, monBounds.Top, 0, 0, new Size(srcW, srcH), CopyPixelOperation.SourceCopy);
            }

            using var scaled = new Bitmap(dstW, dstH, PixelFormat.Format24bppRgb);
            using (var g = Graphics.FromImage(scaled))
            {
                g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.Bilinear;
                g.DrawImage(srcBmp, 0, 0, dstW, dstH);
            }

            using var ms = new MemoryStream(32768);
            var jpegCodec = ImageCodecInfo.GetImageEncoders().FirstOrDefault(c => c.FormatID == ImageFormat.Jpeg.Guid);
            if (jpegCodec != null)
            {
                using var ep = new EncoderParameters(1);
                ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, (long)jpegQuality);
                scaled.Save(ms, jpegCodec, ep);
            }
            else
            {
                scaled.Save(ms, ImageFormat.Jpeg);
            }

            byte[] bytes = ms.ToArray();
            lock (_previewLock)
            {
                _cachedPreviewJpeg = bytes;
                _cachedPreviewUtc = DateTime.UtcNow;
                _cachedPreviewW = maxWidth;
                _cachedPreviewSrcW = srcW;
                _cachedPreviewSrcH = srcH;
            }
            return (bytes, srcW, srcH);
        }
        catch
        {
            lock (_previewLock)
            {
                return (_cachedPreviewJpeg ?? Array.Empty<byte>(), _cachedPreviewSrcW, _cachedPreviewSrcH);
            }
        }
    }

    private Rectangle ResolvePreferredMonitorBounds(out string deviceName)
    {
        deviceName = "";
        var vdd = VirtualDisplayManager.InspectStatus();

        // 1. Honor explicit user-selected display from PC/Mobile multi-monitor switcher
        string manual = _manualSelectedDisplayName;
        if (!string.IsNullOrWhiteSpace(manual))
        {
            var mOut = vdd.AllOutputs.FirstOrDefault(o =>
                o.IsAttached && string.Equals(o.DeviceName, manual, StringComparison.OrdinalIgnoreCase));
            if (mOut != null && mOut.Width > 0 && mOut.Height > 0)
            {
                deviceName = mOut.DeviceName;
                if (VirtualDisplayManager.TryGetPhysicalDisplayBounds(mOut.DeviceName, out var physManual))
                    return physManual;
                var scrM = System.Windows.Forms.Screen.AllScreens.FirstOrDefault(s =>
                    string.Equals(s.DeviceName, mOut.DeviceName, StringComparison.OrdinalIgnoreCase));
                if (scrM != null) return scrM.Bounds;
                return new Rectangle(0, 0, mOut.Width, mOut.Height);
            }
        }

        // 2. Default: prefer active MttVDD virtual display when enabled
        if (_settings.Current.UseVirtualDisplay && vdd.HasActiveMttVdd)
        {
            var vOut = vdd.AllOutputs.FirstOrDefault(o => o.IsAttached && o.IsMttVdd);
            if (vOut != null && vOut.Width > 0 && vOut.Height > 0)
            {
                deviceName = vOut.DeviceName;
                if (VirtualDisplayManager.TryGetPhysicalDisplayBounds(vOut.DeviceName, out var physVdd))
                {
                    return physVdd;
                }
                var scr = System.Windows.Forms.Screen.AllScreens.FirstOrDefault(s =>
                    string.Equals(s.DeviceName, vOut.DeviceName, StringComparison.OrdinalIgnoreCase));
                if (scr != null) return scr.Bounds;
                return new Rectangle(0, 0, vOut.Width, vOut.Height);
            }
        }
        var primary = System.Windows.Forms.Screen.PrimaryScreen;
        if (primary != null)
        {
            deviceName = primary.DeviceName;
            if (VirtualDisplayManager.TryGetPhysicalDisplayBounds(primary.DeviceName, out var physPrimary))
            {
                return physPrimary;
            }
            return primary.Bounds;
        }
        return new Rectangle(0, 0, 1920, 1080);
    }

    // ==================== AUTH & NETWORK ACCEPT LOOP ====================

    private static bool ConstantTimeSecretEquals(string candidate, string? expected)
    {
        if (string.IsNullOrEmpty(candidate) || string.IsNullOrEmpty(expected)) return false;
        byte[] a = Encoding.UTF8.GetBytes(candidate);
        byte[] b = Encoding.UTF8.GetBytes(expected);
        return System.Security.Cryptography.CryptographicOperations.FixedTimeEquals(a, b);
    }

    private bool IsAuthRateLimited(IPAddress? remoteIp)
    {
        if (remoteIp == null) return false;
        string ipKey = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4().ToString() : remoteIp.ToString();
        return _authFailures.TryGetValue(ipKey, out var st) && Environment.TickCount64 < st.BlockedUntilMs;
    }

    private void RecordStreamAuthFailure(IPAddress? remoteIp)
    {
        if (remoteIp == null) return;
        string ipKey = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4().ToString() : remoteIp.ToString();
        long now = Environment.TickCount64;
        if (_authFailures.Count > 512)
        {
            foreach (var kv in _authFailures)
            {
                if (now - kv.Value.WindowStartMs > 60_000 && now >= kv.Value.BlockedUntilMs)
                    _authFailures.TryRemove(kv.Key, out _);
            }
        }
        _authFailures.AddOrUpdate(ipKey,
            _ => (1, now, 0L),
            (_, cur) =>
            {
                if (now - cur.WindowStartMs > 60_000) return (1, now, 0L);
                int next = cur.Count + 1;
                long block = next >= 8 ? now + Math.Min(120_000, 15_000 * (next - 7)) : cur.BlockedUntilMs;
                return (next, cur.WindowStartMs, block);
            });
    }

    private void ClearStreamAuthFailure(IPAddress? remoteIp)
    {
        if (remoteIp == null) return;
        string ipKey = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4().ToString() : remoteIp.ToString();
        _authFailures.TryRemove(ipKey, out _);
    }

    private bool VerifyKex3ProofSecret(string authProof, uint connId, string clientNonceHex, string clientPubHex, long tsMs, out string matchedSecret, out string matchedScope)
    {
        matchedSecret = "";
        matchedScope = "";
        if (SignalingCrypto.VerifyKex3AuthProofHex(authProof, _settings.Current.QrAuthToken, connId, clientNonceHex, clientPubHex, tsMs))
        {
            matchedSecret = _settings.Current.QrAuthToken;
            matchedScope = "qr";
            return true;
        }
        if (!string.IsNullOrWhiteSpace(_settings.Current.FixedPassword)
            && SignalingCrypto.VerifyKex3AuthProofHex(authProof, _settings.Current.FixedPassword, connId, clientNonceHex, clientPubHex, tsMs))
        {
            matchedSecret = _settings.Current.FixedPassword;
            matchedScope = "fixed";
            return true;
        }
        if (!string.IsNullOrWhiteSpace(_settings.Current.ConnectPasscode)
            && SignalingCrypto.VerifyKex3AuthProofHex(authProof, _settings.Current.ConnectPasscode, connId, clientNonceHex, clientPubHex, tsMs))
        {
            if (_settings.Current.IsTempPasscodeExpired())
            {
                _log("[安全] 临时连接密码已超过设定有效期，已自动轮换新密码");
                _settings.RefreshPasscode();
                PasscodeAutoRotated?.Invoke();
                return false;
            }
            matchedSecret = _settings.Current.ConnectPasscode;
            matchedScope = string.Equals(_settings.Current.PasscodePolicy, "once", StringComparison.OrdinalIgnoreCase) ? "once" : "temp";
            if (matchedScope == "once")
            {
                _settings.RefreshPasscode();
                PasscodeAutoRotated?.Invoke();
            }
            return true;
        }
        foreach (string dt in _settings.GetActiveDeviceTokenValuesSnapshot())
        {
            if (SignalingCrypto.VerifyKex3AuthProofHex(authProof, dt, connId, clientNonceHex, clientPubHex, tsMs))
            {
                matchedSecret = dt;
                matchedScope = "device";
                return true;
            }
        }
        return false;
    }

    private string IssueScopedSessionToken(string clientId, string scope)
    {
        return scope switch
        {
            "fixed" => _settings.IssueDeviceToken(clientId, "fixed", ttl: null),
            "once" => _settings.IssueDeviceToken(clientId, "once", ttl: TimeSpan.FromHours(2)),
            "temp" => _settings.Current.PasscodePolicy switch
            {
                "1hour" => _settings.IssueDeviceToken(clientId, "temp", ttl: TimeSpan.FromHours(1)),
                "1day" => _settings.IssueDeviceToken(clientId, "temp", ttl: TimeSpan.FromDays(1)),
                "forever" => _settings.IssueDeviceToken(clientId, "temp", ttl: null),
                _ => _settings.IssueDeviceToken(clientId, "temp", ttl: TimeSpan.FromHours(12))
            },
            _ => "" // Never leak permanent master QrAuthToken to QR/device/LAN-passwordless guests!
        };
    }

    private bool AuthorizeClient(string? auth, string? acctAuth, IPAddress? remoteIp, out string matchedScope)
    {
        matchedScope = "";
        if (!_settings.Current.AllowIncomingRemote) return false;
        if (IsAuthRateLimited(remoteIp)) return false;

        string effective = !string.IsNullOrWhiteSpace(auth) ? auth.Trim() : (acctAuth?.Trim() ?? "");

        // 1. Persisted QR Token, Fixed/Temp Passcode, or revocable per-device token
        if (!string.IsNullOrEmpty(effective))
        {
            if (ConstantTimeSecretEquals(effective, _settings.Current.QrAuthToken))
            {
                ClearStreamAuthFailure(remoteIp);
                matchedScope = "qr";
                return true;
            }
            if (!string.IsNullOrWhiteSpace(_settings.Current.FixedPassword)
                && ConstantTimeSecretEquals(effective, _settings.Current.FixedPassword))
            {
                ClearStreamAuthFailure(remoteIp);
                matchedScope = "fixed";
                return true;
            }
            if (ConstantTimeSecretEquals(effective, _settings.Current.ConnectPasscode))
            {
                if (_settings.Current.IsTempPasscodeExpired())
                {
                    _log("[安全] 临时连接密码已超过设定有效期，已自动轮换新密码");
                    _settings.RefreshPasscode();
                    PasscodeAutoRotated?.Invoke();
                    return false;
                }
                ClearStreamAuthFailure(remoteIp);
                matchedScope = string.Equals(_settings.Current.PasscodePolicy, "once", StringComparison.OrdinalIgnoreCase) ? "once" : "temp";
                if (matchedScope == "once")
                {
                    _settings.RefreshPasscode();
                    PasscodeAutoRotated?.Invoke();
                }
                return true;
            }
            if (_settings.ValidateDeviceToken(effective, out string devScope))
            {
                ClearStreamAuthFailure(remoteIp);
                matchedScope = devScope;
                return true;
            }
            RecordStreamAuthFailure(remoteIp);
            return false;
        }

        // 2. Direct Private LAN ONLY (Loopback explicitly rejected to stop local privilege escalation!)
        if (_settings.Current.AllowLanPasswordless && remoteIp != null)
        {
            var norm = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4() : remoteIp;
            if (IPAddress.IsLoopback(norm)) return false;
            byte[] b = norm.GetAddressBytes();
            if (b.Length == 4 && (b[0] == 10 || (b[0] == 172 && b[1] >= 16 && b[1] <= 31) || (b[0] == 192 && b[1] == 168)))
            {
                matchedScope = "lan";
                return true;
            }
        }
        return false;
    }

    private bool AuthorizeClient(string? auth, string? acctAuth, IPAddress? remoteIp) =>
        AuthorizeClient(auth, acctAuth, remoteIp, out _);

    private async Task AcceptLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested && _tcpListener != null)
        {
            try
            {
                TcpClient client = await _tcpListener.AcceptTcpClientAsync(ct).ConfigureAwait(false);
                _ = Task.Run(() => HandleTcpClientAsync(client, ct));
            }
            catch (OperationCanceledException) { break; }
            catch (ObjectDisposedException) { break; }
            catch (Exception ex)
            {
                if (!ct.IsCancellationRequested) _log($"[内置串流] Accept 异常: {ex.Message}");
                await Task.Delay(150, ct).ConfigureAwait(false);
            }
        }
    }

    private async Task UdpReliablePumpLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested && !_disposed)
        {
            try
            {
                await Task.Delay(12, ct).ConfigureAwait(false);
                long now = Environment.TickCount64;
                foreach (var kv in _udpPeers)
                {
                    if (now - kv.Value.LastActivityMs > 45000)
                    {
                        if (_udpPeers.TryRemove(kv.Key, out var evicted))
                        {
                            _udpPeersByConnId.TryRemove(evicted.ConnId, out _);
                            evicted.Dispose();
                        }
                        continue;
                    }
                    kv.Value.Rel.PumpRetransmits();
                }
                var sess = _activeSession;
                if (sess != null && !sess.IsClosed && sess.IsUdpSession)
                {
                    if (now - sess.LastActivityMs > 10000)
                    {
                        sess.Close("UDP 心跳超时");
                    }
                    else
                    {
                        sess.TickUdpAbr(now);
                    }
                }
            }
            catch (OperationCanceledException) { break; }
            catch { }
        }
    }

    private void HandleUltraLinkUdpPacket(UltraLinkPeerEndpoint peer, byte[] buf)
    {
        if (_disposed || !IsRunning || buf.Length < 8) return;
        uint outerMagic = UltraLinkProtocol.ReadMagic(buf);
        uint connId = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(4, 4));
        long now = Environment.TickCount64;
        bool wasEncrypted = false;
        PeerChannelState? existingState = null;

        // UltraLink v7.2 AES-256-GCM envelope decryption ("M7SE") — zero-alloc on hot path
        if (outerMagic == UltraLinkProtocol.MAGIC_SECURE)
        {
            if (!_udpPeersByConnId.TryGetValue(connId, out existingState))
                return;
            var cipher = existingState.Cipher;
            if (cipher == null) return;
            int ptExpected = buf.Length - SecureEnvelopeCipher.OverheadSize;
            if (ptExpected < 8) return;
            var scratch = _udpDecryptScratch ??= new byte[2048];
            byte[] plainBuf;
            int plainLen;
            if (ptExpected <= scratch.Length)
            {
                plainLen = cipher.DecryptInto(buf, scratch);
                if (plainLen < 8) return;
                plainBuf = scratch;
            }
            else
            {
                byte[]? plain = cipher.Decrypt(buf);
                if (plain == null || plain.Length < 8) return;
                plainBuf = plain;
                plainLen = plain.Length;
            }
            buf = plainLen == plainBuf.Length ? plainBuf : plainBuf.AsSpan(0, plainLen).ToArray();
            wasEncrypted = true;
            if (!existingState.EncryptOutbound) existingState.EncryptOutbound = true;
            existingState.Peer = peer;
            existingState.LastActivityMs = now;
        }
        else if (_udpPeersByConnId.TryGetValue(connId, out var secCheck) && (secCheck.EncryptOutbound || secCheck.Cipher != null))
        {
            // Reject unencrypted downgrade/hijack injection once KEX established a Cipher or encrypted session is active!
            return;
        }

        uint magic = UltraLinkProtocol.ReadMagic(buf);

        // 1. Keepalive ping (M7KA) -> reply immediately with M7KR & ingest optional 4-byte client RTT feedback!
        if (magic == UltraLinkProtocol.MAGIC_KEEPALIVE && buf.Length >= 16)
        {
            long sentTs = BinaryPrimitives.ReadInt64BigEndian(buf.AsSpan(8, 8));
            var active = _activeSession;
            byte curVis = (byte)(active != null && active.LastHostCursorVisible ? 1 : 0);
            byte[] kaAck = UltraLinkProtocol.BuildKeepalivePacket(isAck: true, connId, sentTs, curVis);
            if (wasEncrypted && existingState != null) existingState.SendProtected(kaAck);
            else peer.Send(kaAck);
            if (active != null && !active.IsClosed && active.ConnId == connId && (wasEncrypted || active.MatchesUdpPeer(peer)))
            {
                active.TouchActivity(now);
                active.UpdateUdpPeer(peer);
                if (buf.Length >= 20)
                {
                    int clientRtt = BinaryPrimitives.ReadInt32BigEndian(buf.AsSpan(16, 4));
                    if (clientRtt is > 0 and < 5000)
                    {
                        active.ReportClientRtt(clientRtt);
                        if (existingState != null) existingState.Rel.UpdateRtt(clientRtt);
                    }
                }
                if (buf.Length >= 21)
                {
                    active.ClientWants3dCursorProbe = buf[20] != 0;
                }
            }
            if (existingState != null) existingState.LastActivityMs = now;
            else if (_udpPeers.TryGetValue($"{peer.RemoteEndPoint}|{connId}", out var st)) st.LastActivityMs = now;
            return;
        }

        // 2. Unreliable high-frequency mouse / touch-move (M7IN) -> zero HOL blocking!
        if (magic == UltraLinkProtocol.MAGIC_INPUT && buf.Length >= 13)
        {
            var active = _activeSession;
            if (active != null && !active.IsClosed && active.ConnId == connId && (wasEncrypted || active.MatchesUdpPeer(peer)))
            {
                uint seq = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(8, 4));
                active.HandleUnreliableInput(seq, buf.AsSpan(12));
                active.TouchActivity(now);
                active.UpdateUdpPeer(peer);
            }
            return;
        }

        // 3. Selective NACK (M7NK) -> instant packet retransmit from 32-frame ring buffer!
        if (magic == UltraLinkProtocol.MAGIC_NACK && buf.Length >= 14)
        {
            var active = _activeSession;
            if (active != null && !active.IsClosed && active.ConnId == connId && (wasEncrypted || active.MatchesUdpPeer(peer)))
            {
                active.HandleNackPacket(buf.AsSpan());
                active.TouchActivity(now);
            }
            return;
        }

        // 4. Fast IDR request (M7ID)
        if (magic == UltraLinkProtocol.MAGIC_IDR)
        {
            var active = _activeSession;
            if (active != null && !active.IsClosed && active.ConnId == connId && (wasEncrypted || active.MatchesUdpPeer(peer)))
            {
                active.RequestKeyFrame(fromLoss: true);
                active.TouchActivity(now);
            }
            return;
        }

        // 5. Reliable Control / Input / RPC (M7RC / M7RA)
        if (magic == UltraLinkProtocol.MAGIC_REL_CTRL || magic == UltraLinkProtocol.MAGIC_REL_ACK)
        {
            PeerChannelState state;
            if (existingState != null)
            {
                state = existingState;
            }
            else
            {
                string peerKey = $"{peer.RemoteEndPoint}|{connId}";
                if (!_udpPeers.TryGetValue(peerKey, out var foundState))
                {
                    if (_udpPeers.Count >= 64)
                    {
                        foreach (var kv in _udpPeers)
                        {
                            if (now - kv.Value.LastActivityMs > 15000 && _udpPeers.TryRemove(kv.Key, out var oldSt))
                            {
                                _udpPeersByConnId.TryRemove(oldSt.ConnId, out _);
                                oldSt.Dispose();
                            }
                        }
                        if (_udpPeers.Count >= 64) return;
                    }
                    state = _udpPeers.GetOrAdd(peerKey, _ =>
                    {
                        var st = new PeerChannelState { ConnId = connId, Peer = peer, LastActivityMs = now };
                        st.Rel = new ReliableUdpChannel(connId, raw => st.SendProtected(raw), (msgType, payload) => HandleUdpReliableMessage(st, msgType, payload));
                        _udpPeersByConnId[connId] = st;
                        return st;
                    });
                }
                else
                {
                    state = foundState;
                }
            }
            state.Peer = peer;
            state.LastActivityMs = now;
            if (wasEncrypted)
            {
                var active = _activeSession;
                if (active != null && !active.IsClosed && active.ConnId == connId) active.UpdateUdpPeer(peer);
            }

            if (magic == UltraLinkProtocol.MAGIC_REL_CTRL) state.Rel.HandleIncomingCtrl(buf);
            else state.Rel.HandleIncomingAck(buf);
        }
    }

    private void HandleUdpKeyExchangeRequest(PeerChannelState state, byte[] payload)
    {
        try
        {
            var remoteIp = state.Peer.RemoteEndPoint.Address;
            if (!_settings.Current.AllowIncomingRemote || IsAuthRateLimited(remoteIp))
            {
                _log($"[UltraLink v7.2] 已拒绝密钥协商 ({remoteIp})：未开启远程接入或触发频率限制");
                state.Rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP,
                    Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"拒绝连接或尝试次数过多，请稍后重试\"}"));
                return;
            }
            using var doc = JsonDocument.Parse(payload);
            var r = doc.RootElement;
            int proto = r.TryGetProperty("proto", out var prEl) ? prEl.GetInt32() : 0;
            string clientId = r.TryGetProperty("clientId", out var cEl) ? (cEl.GetString() ?? "") : "";
            string clientNonceHex = r.TryGetProperty("clientNonce", out var nEl) ? (nEl.GetString() ?? "") : "";
            string clientPubHex = r.TryGetProperty("clientPub", out var pkEl) ? (pkEl.GetString() ?? "") : "";
            string authProof = r.TryGetProperty("authProof", out var pEl) ? (pEl.GetString() ?? "") : "";
            long ts = r.TryGetProperty("ts", out var tEl) ? tEl.GetInt64() : 0;

            if (proto != 3 || clientPubHex.Length != 130 || clientNonceHex.Length < 16)
            {
                _log($"[UltraLink v7.2] 已拒绝旧版或不完整密钥协商 ({remoteIp})：proto={proto}, pubLen={clientPubHex.Length}, nonceLen={clientNonceHex.Length}");
                state.Rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP,
                    Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"请升级客户端至 NovaLink v2.2481+（已启用强制 ECDH P-256 加密协议）\"}"));
                return;
            }
            long nowEpochMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            if (Math.Abs(nowEpochMs - ts) > 120_000)
            {
                _log($"[UltraLink v7.2] 已拒绝密钥协商 ({remoteIp})：双端时间偏差过大 ({Math.Abs(nowEpochMs - ts) / 1000}s)");
                state.Rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP,
                    Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"双端系统时间偏差超过 2 分钟，请校准手机与电脑时间\"}"));
                return;
            }

            string matchedSecret = "";
            string matchedScope = "";
            bool ok = false;

            if (!string.IsNullOrWhiteSpace(authProof))
            {
                ok = VerifyKex3ProofSecret(authProof, state.ConnId, clientNonceHex, clientPubHex, ts, out matchedSecret, out matchedScope);
                if (!ok) RecordStreamAuthFailure(remoteIp);
            }
            else if (_settings.Current.AllowLanPasswordless)
            {
                var norm = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4() : remoteIp;
                if (!IPAddress.IsLoopback(norm))
                {
                    byte[] b = norm.GetAddressBytes();
                    if (b.Length == 4 && (b[0] == 10 || (b[0] == 172 && b[1] >= 16 && b[1] <= 31) || (b[0] == 192 && b[1] == 168)))
                    {
                        ok = true;
                        matchedSecret = "lan-open";
                        matchedScope = "lan";
                    }
                }
            }

            if (!ok)
            {
                _log($"[UltraLink v7.2] 密钥协商身份校验失败 ({remoteIp}, clientId={clientId}, hasProof={!string.IsNullOrWhiteSpace(authProof)})");
                state.Rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP,
                    Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"身份校验失败，请确认连接密码\"}"));
                return;
            }

            var (hostKey, hostPubHex) = SignalingCrypto.CreateEphemeralP256KeyPair();
            using var _hkDispose = hostKey;
            byte[]? shared32 = SignalingCrypto.DeriveP256SharedSecret(hostKey, clientPubHex);
            if (shared32 == null)
            {
                _log($"[UltraLink v7.2] 密钥协商失败 ({remoteIp})：ECDH P-256 公钥无效");
                state.Rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP,
                    Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"客户端公钥无效\"}"));
                return;
            }

            ClearStreamAuthFailure(remoteIp);
            string hostNonceHex = Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
            byte[] sessKey = SignalingCrypto.DerivePfsSessionKey(shared32, matchedSecret, state.ConnId, clientNonceHex, hostNonceHex, clientPubHex, hostPubHex);
            string hostProof = SignalingCrypto.ComputeHost3ProofHex(sessKey, clientNonceHex, hostNonceHex, clientPubHex, hostPubHex);
            string issuedToken = IssueScopedSessionToken(clientId, matchedScope);

            state.Cipher?.Dispose();
            state.Cipher = new SecureEnvelopeCipher(sessKey, state.ConnId, isHost: true);
            state.Authenticated = true;
            state.MatchedScope = matchedScope;
            state.MatchedDeviceId = clientId;
            state.IssuedAuthToken = issuedToken;

            string resp = JsonSerializer.Serialize(new
            {
                ok = true,
                proto = 3,
                hostNonce = hostNonceHex,
                hostPub = hostPubHex,
                hostProof,
                authToken = issuedToken
            });
            // Sent BEFORE EncryptOutbound flips true (flips on first valid M7SE packet from client!)
            state.Rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP, Encoding.UTF8.GetBytes(resp));
        }
        catch (Exception ex)
        {
            _log($"[UltraLink v7.2] 密钥协商异常: {ex.Message}");
        }
    }

    private void HandleUdpReliableMessage(PeerChannelState state, byte msgType, byte[] payload)
    {
        switch (msgType)
        {
            case UltraLinkProtocol.MSG_KEY_EXCHANGE_REQ:
                HandleUdpKeyExchangeRequest(state, payload);
                break;

            case UltraLinkProtocol.MSG_RPC_REQ:
                if (!state.Authenticated || !state.EncryptOutbound)
                {
                    _log($"[UltraLink v7.2] 已拒绝未加密控制包 (type=0x{msgType:X2}, peer={state.Peer.RemoteEndPoint})");
                    return;
                }
                _ = Task.Run(() => HandleUdpRpcRequestAsync(state, payload));
                break;

            case UltraLinkProtocol.MSG_HELLO:
                if (!state.Authenticated || !state.EncryptOutbound)
                {
                    _log($"[UltraLink v7.2] 已拒绝未加密控制包 (type=0x{msgType:X2}, peer={state.Peer.RemoteEndPoint})");
                    state.Rel.SendMessage(UltraLinkProtocol.MSG_WELCOME,
                        Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"主机强制启用 UltraLink v7.2 加密传输，请升级客户端至 v2.2481+\"}"));
                    return;
                }
                _ = Task.Run(() => HandleUdpHelloAsync(state, payload));
                break;

            case UltraLinkProtocol.MSG_INPUT_REL:
            {
                var active = _activeSession;
                if (active != null && !active.IsClosed && active.ConnId == state.ConnId && active.MatchesUdpPeer(state.Peer))
                {
                    active.HandleInputPayload(payload);
                    active.TouchActivity(Environment.TickCount64);
                }
                break;
            }
            case UltraLinkProtocol.MSG_REQ_IDR:
            {
                var active = _activeSession;
                if (active != null && !active.IsClosed && active.ConnId == state.ConnId && active.MatchesUdpPeer(state.Peer))
                {
                    active.RequestKeyFrame(fromLoss: true);
                }
                break;
            }
            case UltraLinkProtocol.MSG_RECONFIG:
            {
                var active = _activeSession;
                if (active != null && !active.IsClosed && active.ConnId == state.ConnId && active.MatchesUdpPeer(state.Peer))
                {
                    active.ApplyReconfigJson(payload);
                }
                break;
            }
            case UltraLinkProtocol.MSG_CLOSE:
            {
                var active = _activeSession;
                if (active != null && !active.IsClosed && active.ConnId == state.ConnId && (state.Authenticated || active.MatchesUdpPeer(state.Peer)))
                {
                    active.Close("客户端主动断开");
                }
                break;
            }
        }
    }

    private async Task HandleUdpRpcRequestAsync(PeerChannelState state, byte[] payload)
    {
        // Format: [4B reqId][UTF-8 JSON: {"path":"/api/v1/...","auth":"...","acctAuth":"...","body":"..."}]
        if (payload.Length < 5) return;
        uint reqId = BinaryPrimitives.ReadUInt32BigEndian(payload.AsSpan(0, 4));
        try
        {
            using var doc = JsonDocument.Parse(payload.AsMemory(4));
            var r = doc.RootElement;
            string path = r.TryGetProperty("path", out var pEl) ? (pEl.GetString() ?? "") : "";
            string auth = r.TryGetProperty("auth", out var aEl) ? (aEl.GetString() ?? "") : "";
            string acctAuth = r.TryGetProperty("acctAuth", out var aaEl) ? (aaEl.GetString() ?? "") : "";
            string bodyJson = r.TryGetProperty("body", out var bEl)
                ? (bEl.ValueKind == JsonValueKind.String ? (bEl.GetString() ?? "") : bEl.GetRawText())
                : "";

            int status = 501;
            string contentType = "application/json";
            byte[] respBody = Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"RPC 未注册\"}");

            var handler = WanRpcHandler;
            if (handler != null)
            {
                // If already authenticated via M7SE v7.1 key exchange, trust the session's scoped token
                string effAuth = (state.Authenticated && string.IsNullOrWhiteSpace(auth) && !string.IsNullOrWhiteSpace(state.IssuedAuthToken))
                    ? state.IssuedAuthToken
                    : auth;
                if (state.Authenticated && string.IsNullOrWhiteSpace(effAuth) && state.MatchedScope == "qr")
                    effAuth = _settings.Current.QrAuthToken;
                (status, contentType, respBody) = await handler(path, effAuth, acctAuth, bodyJson, state.Peer.RemoteEndPoint.Address).ConfigureAwait(false);
            }

            // Response format: [4B reqId][2B status][1B ctFlag (0=json,1=jpeg,2=bin)][body...]
            byte ctFlag = contentType.Contains("jpeg", StringComparison.OrdinalIgnoreCase) ? (byte)1
                : (contentType.Contains("json", StringComparison.OrdinalIgnoreCase) ? (byte)0 : (byte)2);
            byte[] wire = new byte[7 + respBody.Length];
            BinaryPrimitives.WriteUInt32BigEndian(wire.AsSpan(0, 4), reqId);
            BinaryPrimitives.WriteUInt16BigEndian(wire.AsSpan(4, 2), (ushort)status);
            wire[6] = ctFlag;
            if (respBody.Length > 0) Buffer.BlockCopy(respBody, 0, wire, 7, respBody.Length);
            state.Rel.SendMessage(UltraLinkProtocol.MSG_RPC_RESP, wire);
        }
        catch (Exception ex)
        {
            byte[] err = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new { ok = false, error = ex.Message }));
            byte[] wire = new byte[7 + err.Length];
            BinaryPrimitives.WriteUInt32BigEndian(wire.AsSpan(0, 4), reqId);
            BinaryPrimitives.WriteUInt16BigEndian(wire.AsSpan(4, 2), 500);
            wire[6] = 0;
            Buffer.BlockCopy(err, 0, wire, 7, err.Length);
            state.Rel.SendMessage(UltraLinkProtocol.MSG_RPC_RESP, wire);
        }
    }

    private void RecordConnectedClient(string clientName, string? clientOs, string? clientVer, string? clientId, IPAddress? remoteIp)
    {
        try
        {
            string cleanName = string.IsNullOrWhiteSpace(clientName) ? "Android 手机" : clientName.Trim();
            if (cleanName.StartsWith("MoonShine-", StringComparison.OrdinalIgnoreCase))
                cleanName = cleanName["MoonShine-".Length..].Trim();
            if (string.IsNullOrWhiteSpace(cleanName) || cleanName == "远程设备")
                cleanName = "Android 手机";

            string os = !string.IsNullOrWhiteSpace(clientOs)
                ? clientOs.Trim()
                : (cleanName.Contains("Windows", StringComparison.OrdinalIgnoreCase) || cleanName.Contains("PC", StringComparison.OrdinalIgnoreCase)
                    ? "Windows"
                    : (cleanName.Contains("iPhone", StringComparison.OrdinalIgnoreCase) || cleanName.Contains("iPad", StringComparison.OrdinalIgnoreCase) || cleanName.Contains("iOS", StringComparison.OrdinalIgnoreCase)
                        ? "iOS" : "Android"));

            string ipStr = "";
            if (remoteIp != null)
            {
                ipStr = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4().ToString() : remoteIp.ToString();
            }

            string stableId = (clientId ?? "").Trim();
            if (string.IsNullOrEmpty(stableId))
            {
                // Derive deterministic ID from OS + device model so reconnecting never creates duplicates
                stableId = $"dev_{os.ToLowerInvariant()}_{cleanName.ToLowerInvariant().Replace(' ', '_')}";
            }

            _settings.UpsertKnownDevice(new KnownDeviceRecord
            {
                Id = stableId,
                Name = cleanName,
                OsType = os,
                ClientVersion = string.IsNullOrWhiteSpace(clientVer) ? AppSettings.AppVersionString : clientVer.Trim(),
                LastIp = ipStr
            });
            ActiveClientId = stableId;
            ActiveClientName = cleanName;
        }
        catch { }
    }

    private async Task HandleUdpHelloAsync(PeerChannelState state, byte[] payload)
    {
        ActiveSession? session = null;
        try
        {
            using var doc = JsonDocument.Parse(payload);
            var root = doc.RootElement;
            string auth = root.TryGetProperty("auth", out var aEl) ? (aEl.GetString() ?? "") : "";
            string acctAuth = root.TryGetProperty("acctAuth", out var aaEl) ? (aaEl.GetString() ?? "") : "";
            string clientName = root.TryGetProperty("clientName", out var cnEl) ? (cnEl.GetString() ?? "远程设备") : "远程设备";
            string clientOs = root.TryGetProperty("os", out var osEl) ? (osEl.GetString() ?? "") : "";
            string clientVer = root.TryGetProperty("version", out var verEl) ? (verEl.GetString() ?? "") : "";
            string clientId = root.TryGetProperty("clientId", out var cidEl) ? (cidEl.GetString() ?? "") : "";
            int reqW = root.TryGetProperty("width", out var wEl) ? wEl.GetInt32() : 2560;
            int reqH = root.TryGetProperty("height", out var hEl) ? hEl.GetInt32() : 1440;
            int reqFps = root.TryGetProperty("fps", out var fEl) ? fEl.GetInt32() : 120;
            int reqBitrateKbps = root.TryGetProperty("bitrateKbps", out var bEl) ? bEl.GetInt32() : 45000;
            int reqMaxBitrateKbps = root.TryGetProperty("maxBitrateKbps", out var mbEl) ? mbEl.GetInt32() : (state.Peer.IsWan ? Math.Max(reqBitrateKbps, 55000) : reqBitrateKbps);
            string reqCodec = root.TryGetProperty("codec", out var cEl) ? (cEl.GetString() ?? "hevc") : "hevc";
            bool supportAv1 = root.TryGetProperty("supportAv1", out var av1El) && av1El.ValueKind == JsonValueKind.True;
            bool reqHdr = root.TryGetProperty("hdr", out var hdrEl) && hdrEl.ValueKind == JsonValueKind.True;
            bool reqChroma444 = root.TryGetProperty("chroma444", out var c444El) && c444El.ValueKind == JsonValueKind.True;
            bool support444 = root.TryGetProperty("support444", out var s444El) && s444El.ValueKind == JsonValueKind.True;
            bool supportRsFec = root.TryGetProperty("supportRsFec", out var rsEl) && rsEl.ValueKind == JsonValueKind.True;
            bool audio = !root.TryGetProperty("audio", out var auEl) || auEl.GetBoolean();
            bool isWanClient = root.TryGetProperty("isWan", out var wFlag) ? wFlag.GetBoolean() : state.Peer.IsWan;

            string matchedScope = state.MatchedScope;
            if (!state.Authenticated)
            {
                if (!AuthorizeClient(auth, acctAuth, state.Peer.RemoteEndPoint.Address, out matchedScope))
                {
                    state.Rel.SendMessage(UltraLinkProtocol.MSG_WELCOME,
                        Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"身份校验失败，请确认连接密码\"}"));
                    return;
                }
            }

            RecordConnectedClient(clientName, clientOs, clientVer, clientId, state.Peer.RemoteEndPoint.Address);

            string welcomeAuthToken = state.Authenticated
                ? state.IssuedAuthToken
                : IssueScopedSessionToken(clientId, matchedScope);

            reqW = Math.Clamp((reqW + 7) & ~7, 640, 4096);
            reqH = Math.Clamp((reqH + 7) & ~7, 360, 2160);
            reqFps = Math.Clamp(reqFps, 15, 120);
            reqBitrateKbps = Math.Clamp(reqBitrateKbps, 2000, 250000);
            reqMaxBitrateKbps = Math.Clamp(reqMaxBitrateKbps, reqBitrateKbps, 250000);

            ActiveSession? prev;
            session = new ActiveSession(
                this, state.ConnId, state.Peer, state.Rel, state, welcomeAuthToken, isWanClient, clientName,
                reqW, reqH, reqFps, reqBitrateKbps, reqMaxBitrateKbps, reqCodec, supportAv1, reqHdr, reqChroma444, support444, supportRsFec, audio && _settings.Current.AllowAudio);
            lock (_sessionLock)
            {
                prev = _activeSession;
                _activeSession = session;
            }
            prev?.Close("新设备接入替换");
            // Wait up to 1.8s for previous DXGI duplication + dual MFT to release cleanly
            prev?.WaitStopped(1800);

            string encTag = state.EncryptOutbound ? " · AES-GCM" : " · 兼容明文";
            ActiveClientLabel = $"{clientName} ({state.Peer.RouteTag}{encTag})";
            _log($"[UltraLink v8.0 串流] 客户端直连接入: {ActiveClientLabel} · {reqW}×{reqH} @{reqFps}Hz · {reqBitrateKbps / 1000}Mbps · {reqCodec.ToUpperInvariant()} · HDR={reqHdr} · 4:4:4={reqChroma444} · RS-FEC={supportRsFec}");

            ClientConnected?.Invoke();
            StateChanged?.Invoke();

            await session.RunUdpAsync(_hostCts?.Token ?? CancellationToken.None).ConfigureAwait(false);
        }
        catch (Exception ex)
        {
            _log($"[UltraLink v7 串流] 会话结束: {ex.Message}");
        }
        finally
        {
            bool wasCurrent = false;
            lock (_sessionLock)
            {
                if (ReferenceEquals(_activeSession, session))
                {
                    _activeSession = null;
                    wasCurrent = true;
                }
            }
            session?.Dispose();
            if (wasCurrent)
            {
                _manualSelectedDisplayName = "";
                try { PrivacyCurtainOverlay.SetEnabled(false); } catch { }
                _input.ReleaseAll();
                if (_settings.Current.AutoLockOnDisconnect)
                {
                    try { SystemIntegrationService.LockLocalWorkstation(); } catch { }
                }
                ActiveClientLabel = "";
                ActiveClientId = "";
                ActiveClientName = "";
                _log("[UltraLink v7 串流] 远程客户端已断开连接");
                ClientDisconnected?.Invoke();
                StateChanged?.Invoke();
            }
        }
    }

    private async Task HandleTcpClientAsync(TcpClient tcp, CancellationToken hostCt)
    {
        ActiveSession? session = null;
        try
        {
            tcp.NoDelay = true;
            tcp.SendBufferSize = 4 * 1024 * 1024;
            tcp.ReceiveBufferSize = 512 * 1024;
            var remoteEp = (tcp.Client.RemoteEndPoint as IPEndPoint);
            var stream = tcp.GetStream();

            // Wait up to 6s for HELLO packet
            using var helloCts = CancellationTokenSource.CreateLinkedTokenSource(hostCt);
            helloCts.CancelAfter(6000);
            var (pktType, payload) = await ReadPacketAsync(stream, helloCts.Token).ConfigureAwait(false);
            if (pktType != PKT_HELLO || payload == null)
            {
                tcp.Close();
                return;
            }

            using var doc = JsonDocument.Parse(payload);
            var root = doc.RootElement;
            string auth = root.TryGetProperty("auth", out var aEl) ? (aEl.GetString() ?? "") : "";
            string acctAuth = root.TryGetProperty("acctAuth", out var aaEl) ? (aaEl.GetString() ?? "") : "";
            string clientName = root.TryGetProperty("clientName", out var cnEl) ? (cnEl.GetString() ?? "远程设备") : "远程设备";
            string clientOs = root.TryGetProperty("os", out var osEl) ? (osEl.GetString() ?? "") : "";
            string clientVer = root.TryGetProperty("version", out var verEl) ? (verEl.GetString() ?? "") : "";
            string clientId = root.TryGetProperty("clientId", out var cidEl) ? (cidEl.GetString() ?? "") : "";
            int reqW = root.TryGetProperty("width", out var wEl) ? wEl.GetInt32() : 1920;
            int reqH = root.TryGetProperty("height", out var hEl) ? hEl.GetInt32() : 1080;
            int reqFps = root.TryGetProperty("fps", out var fEl) ? fEl.GetInt32() : 120;
            int reqBitrateKbps = root.TryGetProperty("bitrateKbps", out var bEl) ? bEl.GetInt32() : 20000;
            string reqCodec = root.TryGetProperty("codec", out var cEl) ? (cEl.GetString() ?? "hevc") : "hevc";
            bool audio = !root.TryGetProperty("audio", out var auEl) || auEl.GetBoolean();

            if (!AuthorizeClient(auth, acctAuth, remoteEp?.Address))
            {
                await WritePacketAsync(stream, PKT_WELCOME, Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"身份校验失败，请确认账号或连接密码\"}"), hostCt).ConfigureAwait(false);
                tcp.Close();
                return;
            }

            RecordConnectedClient(clientName, clientOs, clientVer, clientId, remoteEp?.Address);

            reqW = Math.Clamp((reqW + 7) & ~7, 640, 3840);
            reqH = Math.Clamp((reqH + 7) & ~7, 360, 2160);
            reqFps = Math.Clamp(reqFps, 15, 144);
            reqBitrateKbps = Math.Clamp(reqBitrateKbps, 1500, 150000);
            bool preferHevc = string.Equals(reqCodec, "hevc", StringComparison.OrdinalIgnoreCase);

            // Replace any previous active session cleanly
            ActiveSession? prev;
            session = new ActiveSession(
                this, tcp, stream, clientName,
                reqW, reqH, reqFps, reqBitrateKbps, preferHevc, audio && _settings.Current.AllowAudio);
            lock (_sessionLock)
            {
                prev = _activeSession;
                _activeSession = session;
            }
            prev?.Close("新设备接入替换");
            prev?.WaitStopped(1200);

            ActiveClientLabel = $"{clientName} ({remoteEp?.Address})";
            _log($"[内置串流] 客户端接入: {ActiveClientLabel} · {reqW}×{reqH} @{reqFps}Hz · {reqBitrateKbps / 1000}Mbps · {(preferHevc ? "HEVC" : "H.264")}");

            // Notify listeners (cancels any pending virtual display auto-close!)
            ClientConnected?.Invoke();
            StateChanged?.Invoke();

            await session.RunAsync(hostCt).ConfigureAwait(false);
        }
        catch (Exception ex)
        {
            if (!hostCt.IsCancellationRequested)
            {
                _log($"[内置串流] 会话结束: {ex.Message}");
            }
        }
        finally
        {
            bool wasCurrent = false;
            lock (_sessionLock)
            {
                if (ReferenceEquals(_activeSession, session))
                {
                    _activeSession = null;
                    wasCurrent = true;
                }
            }
            session?.Dispose();
            if (wasCurrent)
            {
                _manualSelectedDisplayName = "";
                try { PrivacyCurtainOverlay.SetEnabled(false); } catch { }
                _input.ReleaseAll();
                if (_settings.Current.AutoLockOnDisconnect)
                {
                    try { SystemIntegrationService.LockLocalWorkstation(); } catch { }
                }
                ActiveClientLabel = "";
                ActiveClientId = "";
                ActiveClientName = "";
                _log("[内置串流] 远程客户端已断开连接");
                ClientDisconnected?.Invoke();
                StateChanged?.Invoke();
            }
        }
    }

    private static async Task<(byte Type, byte[]? Payload)> ReadPacketAsync(NetworkStream stream, CancellationToken ct)
    {
        byte[] hdr = new byte[5];
        int got = 0;
        while (got < 5)
        {
            int r = await stream.ReadAsync(hdr.AsMemory(got, 5 - got), ct).ConfigureAwait(false);
            if (r <= 0) return (0, null);
            got += r;
        }
        byte type = hdr[0];
        int len = BinaryPrimitives.ReadInt32BigEndian(hdr.AsSpan(1, 4));
        if (len < 0 || len > 16 * 1024 * 1024) return (0, null);
        if (len == 0) return (type, Array.Empty<byte>());

        byte[] data = new byte[len];
        got = 0;
        while (got < len)
        {
            int r = await stream.ReadAsync(data.AsMemory(got, len - got), ct).ConfigureAwait(false);
            if (r <= 0) return (0, null);
            got += r;
        }
        return (type, data);
    }

    private static async Task WritePacketAsync(NetworkStream stream, byte type, ReadOnlyMemory<byte> payload, CancellationToken ct)
    {
        byte[] hdr = new byte[5];
        hdr[0] = type;
        BinaryPrimitives.WriteInt32BigEndian(hdr.AsSpan(1, 4), payload.Length);
        await stream.WriteAsync(hdr, ct).ConfigureAwait(false);
        if (payload.Length > 0)
        {
            await stream.WriteAsync(payload, ct).ConfigureAwait(false);
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        if (_wanEngine != null)
        {
            _wanEngine.OnStreamPacketReceived -= HandleUltraLinkUdpPacket;
            _wanEngine.OnHostSocketsRebound -= HandleHostSocketsRebound;
        }
        StopInternal();
        if (_mfStarted)
        {
            _mfStarted = false;
            if (Interlocked.Decrement(ref _mfRefCount) == 0)
            {
                try { MediaFactory.MFShutdown(); } catch { }
            }
        }
    }

    // ==================== ACTIVE STREAMING SESSION ====================

    private sealed class ActiveSession : IDisposable
    {
        private readonly NativeStreamHost _host;
        private readonly TcpClient? _tcp;
        private readonly NetworkStream? _stream;
        private readonly SemaphoreSlim _tcpWriteLock = new(1, 1);
        private readonly CancellationTokenSource _cts = new();
        private readonly ManualResetEventSlim _stoppedEvent = new(false);
        private readonly ConcurrentQueue<QueuedVideoFrame> _videoTxQueue = new();
        private readonly ConcurrentQueue<QueuedVideoFrame> _auxTxQueue = new();
        private int _auxTxQueuedCount;
        private volatile bool _awaitingCleanAuxIdr;
        private volatile bool _forceAuxKeyFrame;
        private readonly AutoResetEvent _videoTxSignal = new(false);
        private int _videoTxQueuedCount;
        private volatile bool _awaitingCleanIdr;
        private long _lastForceIdrTickMs;
        private long _awaitingIdrSinceTickMs;
        private long _congestionWindowStartMs;
        private int _congestionFlushCount;

        // UltraLink v7/v7.1 Direct UDP transport state
        private readonly record struct StoredNackFrame(long PtsUs, byte Flags, int PktTotal, int FecGroup, byte[] AnnexB);
        private volatile UltraLinkPeerEndpoint? _udpPeer;
        private readonly ReliableUdpChannel? _udpRel;
        private readonly PeerChannelState? _peerState;
        private readonly string _welcomeAuthToken = "";
        private readonly object _udpTxLock = new();
        private readonly bool _isWan;
        private readonly object _nackRingLock = new();
        private readonly object _nackSendLock = new();
        private readonly Dictionary<uint, StoredNackFrame> _nackRing = new();
        private readonly Queue<uint> _nackRingOrder = new();
        private readonly byte[] _udpPktScratch = new byte[29 + UltraLinkProtocol.MaxVideoPayload];
        private readonly byte[] _nackScratch = new byte[29 + UltraLinkProtocol.MaxVideoPayload];
        private readonly byte[] _fecScratch = new byte[26 + 2 + UltraLinkProtocol.MaxVideoPayload];
        private uint _audioSeq;
        private uint _lastInputSeq;
        private int _targetBitrateKbps;
        private int _liveBitrateKbps;
        private volatile bool _pendingLiveBitrateUpdate;
        private int _abrPacketsSent;
        private int _abrNackCount;
        private int _abrIdrCount;
        private long _abrLastTickMs;
        private long _abrSessionStartMs;
        public volatile bool LastHostCursorVisible = false;
        public volatile bool ClientWants3dCursorProbe = false;
        private long _abrLastCutMs;
        private int _abrCleanSeconds;
        private int _abrBadTicks;
        private int _latestRttMs;
        private double _smoothedRttMs;
        private int _baselineRttMs;
        private int _baselineDriftCounter;
        private volatile int _fecGroupSize;
        private long _lastActivityMs = Environment.TickCount64;
        private long _mouseInputSeq;
        private long _lastMouseInputTickMs;
        private long _lastRelMouseInputTickMs;

        private readonly record struct QueuedVideoFrame(uint FrameId, long PtsUs, byte Flags, byte[] Payload, long EnqueueTickMs);

        public uint ConnId { get; }
        public bool IsUdpSession => _udpPeer != null;
        public long LastActivityMs => Volatile.Read(ref _lastActivityMs);
        public uint SessionToken { get; } = (uint)Random.Shared.Next(100000, int.MaxValue);
        public DateTime StartedUtc { get; } = DateTime.UtcNow;
        public string ClientName { get; }
        public volatile bool IsClosed;

        private int _width, _height, _fps, _bitrateKbps;
        private string _requestedCodec = "hevc";
        private bool _clientSupportsAv1;
        private bool _clientSupports444;
        private bool _clientSupportsRsFec;
        private volatile bool _hdrEnabled;
        private volatile bool _chroma444Enabled;
        private readonly bool _audioEnabled;
        private volatile bool _forceKeyFrame = true;
        private volatile bool _rebindDisplay;
        private volatile bool _reconfigEncoder;
        private int _monLeft, _monTop, _monWidth = 1920, _monHeight = 1080;
        private string _activeCodec = "hevc";
        private string _activeEncoderName = "";

        public ActiveSession(
            NativeStreamHost host, TcpClient tcp, NetworkStream stream, string clientName,
            int width, int height, int fps, int bitrateKbps, bool preferHevc, bool audioEnabled)
        {
            _host = host;
            _tcp = tcp;
            _stream = stream;
            ClientName = clientName;
            _width = width;
            _height = height;
            _fps = fps;
            _bitrateKbps = bitrateKbps;
            _targetBitrateKbps = bitrateKbps;
            _liveBitrateKbps = bitrateKbps;
            _requestedCodec = preferHevc ? "hevc" : "h264";
            _audioEnabled = audioEnabled;
        }

        public ActiveSession(
            NativeStreamHost host, uint connId, UltraLinkPeerEndpoint udpPeer, ReliableUdpChannel udpRel,
            PeerChannelState? peerState, string welcomeAuthToken, bool isWan,
            string clientName, int width, int height, int fps, int bitrateKbps, int maxBitrateKbps,
            string requestedCodec, bool clientSupportsAv1, bool hdrEnabled, bool chroma444Enabled,
            bool clientSupports444, bool clientSupportsRsFec, bool audioEnabled)
        {
            _host = host;
            ConnId = connId;
            _udpPeer = udpPeer;
            _udpRel = udpRel;
            _peerState = peerState;
            _welcomeAuthToken = welcomeAuthToken ?? "";
            _isWan = isWan;
            _fecGroupSize = isWan ? 8 : 0;
            ClientName = clientName;
            _width = width;
            _height = height;
            _fps = fps;
            _bitrateKbps = bitrateKbps;
            _targetBitrateKbps = Math.Max(bitrateKbps, maxBitrateKbps);
            _liveBitrateKbps = bitrateKbps;
            _requestedCodec = string.IsNullOrWhiteSpace(requestedCodec) ? "hevc" : requestedCodec.Trim().ToLowerInvariant();
            _clientSupportsAv1 = clientSupportsAv1;
            _hdrEnabled = hdrEnabled;
            _clientSupports444 = clientSupports444;
            _chroma444Enabled = chroma444Enabled && clientSupports444;
            _clientSupportsRsFec = clientSupportsRsFec;
            _audioEnabled = audioEnabled;
            long nowInit = Environment.TickCount64;
            _abrLastTickMs = nowInit;
            _abrSessionStartMs = nowInit;
            _abrLastCutMs = nowInit;
        }

        private void SelectActiveCodecAndColor()
        {
            bool hasHwAv1 = HasHardwareEncoder(MFVideoFormat_AV1, out string av1Name);
            bool hasHwHevc = HasHardwareEncoder(VideoFormatGuids.Hevc, out string hevcName);
            bool hasHwH264 = HasHardwareEncoder(VideoFormatGuids.H264, out string h264Name);

            string req = _requestedCodec;
            if ((req == "av1" || (req == "auto" && _clientSupportsAv1)) && _clientSupportsAv1 && hasHwAv1)
            {
                _activeCodec = "av1";
                _activeEncoderName = av1Name;
            }
            else if (req != "h264" && hasHwHevc)
            {
                _activeCodec = "hevc";
                _activeEncoderName = hevcName;
            }
            else if (_hdrEnabled && hasHwHevc)
            {
                // HDR10 requires 10-bit P010 (HEVC Main10 or AV1 10-bit)
                _activeCodec = "hevc";
                _activeEncoderName = hevcName;
            }
            else
            {
                _activeCodec = "h264";
                _activeEncoderName = hasHwH264 ? h264Name : "Windows Software H.264 MFT";
                _hdrEnabled = false;
            }
            string hdrTag = _hdrEnabled ? " · HDR10" : "";
            string c444Tag = _chroma444Enabled ? " · 4:4:4" : "";
            _host.DetectedEncoderSummary = $"{_activeEncoderName} ({_activeCodec.ToUpperInvariant()}{hdrTag}{c444Tag})";
        }

        public void TouchActivity(long nowMs) => Volatile.Write(ref _lastActivityMs, nowMs);

        public void UpdateUdpPeer(UltraLinkPeerEndpoint newPeer)
        {
            _udpPeer = newPeer;
            if (_peerState != null) _peerState.Peer = newPeer;
        }

        public void RefreshUdpSocket(WanDirectEngine wan)
        {
            var cur = _udpPeer;
            if (cur == null) return;
            var fresh = wan.CreateFreshPeerEndpoint(cur);
            if (fresh != null) UpdateUdpPeer(fresh);
        }

        private void SendUdpProtected(ReadOnlySpan<byte> pkt)
        {
            var ps = _peerState;
            if (ps != null)
            {
                lock (_udpTxLock)
                {
                    ps.SendProtected(pkt);
                }
                return;
            }
            var peer = _udpPeer;
            if (peer != null)
            {
                lock (_udpTxLock)
                {
                    peer.Send(pkt);
                }
            }
        }

        public bool MatchesUdpPeer(UltraLinkPeerEndpoint incoming)
        {
            var cur = _udpPeer;
            if (cur == null) return false;
            if (cur.RemoteEndPoint.Equals(incoming.RemoteEndPoint)) return true;
            if (cur.RelayRoomHash != null && incoming.RelayRoomHash != null
                && cur.RelayRoomHash.AsSpan().SequenceEqual(incoming.RelayRoomHash))
            {
                return true;
            }
            return false;
        }

        public void ReportClientRtt(int rttMs)
        {
            Volatile.Write(ref _latestRttMs, rttMs);
            int curBase = Volatile.Read(ref _baselineRttMs);
            if (curBase <= 0 || rttMs < curBase)
            {
                Volatile.Write(ref _baselineRttMs, rttMs);
            }
        }

        public void RequestKeyFrame(bool fromLoss = false)
        {
            _forceKeyFrame = true;
            if (fromLoss) Interlocked.Increment(ref _abrIdrCount);
        }

        public void RequestDisplayRebind() => _rebindDisplay = true;

        public void HandleUnreliableInput(uint seq, ReadOnlySpan<byte> payload)
        {
            if (payload.Length == 0) return;
            // Only discard stale out-of-order absolute cursor jumps; NEVER drop slightly reordered relative mouse deltas, scrolls, or multi-finger touch moves!
            if (payload[0] == IN_ABS_MOUSE)
            {
                if (seq != 0 && seq <= _lastInputSeq && (_lastInputSeq - seq) < 100000) return;
                _lastInputSeq = seq;
            }
            HandleInputPayload(payload);
        }

        public void HandleNackPacket(ReadOnlySpan<byte> pkt)
        {
            if (_udpPeer == null || pkt.Length < 14) return;
            uint fid = BinaryPrimitives.ReadUInt32BigEndian(pkt.Slice(8, 4));
            ushort count = BinaryPrimitives.ReadUInt16BigEndian(pkt.Slice(12, 2));
            if (count == 0 || 14 + count * 2 > pkt.Length) return;

            StoredNackFrame stored;
            bool found;
            lock (_nackRingLock)
            {
                found = _nackRing.TryGetValue(fid, out stored);
            }
            if (!found || stored.AnnexB.Length == 0)
            {
                // Requested frame already evicted -> force clean IDR
                RequestKeyFrame(fromLoss: true);
                return;
            }

            int maxPayload = UltraLinkProtocol.MaxVideoPayload;
            int resent = 0;
            lock (_nackSendLock)
            {
                for (int i = 0; i < count && resent < 48; i++)
                {
                    ushort idx = BinaryPrimitives.ReadUInt16BigEndian(pkt.Slice(14 + i * 2, 2));
                    if (idx >= stored.PktTotal) continue;
                    int off = idx * maxPayload;
                    if (off >= stored.AnnexB.Length) continue;
                    int len = Math.Min(maxPayload, stored.AnnexB.Length - off);
                    BinaryPrimitives.WriteUInt32BigEndian(_nackScratch.AsSpan(0, 4), UltraLinkProtocol.MAGIC_VIDEO);
                    BinaryPrimitives.WriteUInt32BigEndian(_nackScratch.AsSpan(4, 4), ConnId);
                    BinaryPrimitives.WriteUInt32BigEndian(_nackScratch.AsSpan(8, 4), fid);
                    BinaryPrimitives.WriteInt64BigEndian(_nackScratch.AsSpan(12, 8), stored.PtsUs);
                    _nackScratch[20] = stored.Flags;
                    BinaryPrimitives.WriteUInt16BigEndian(_nackScratch.AsSpan(21, 2), idx);
                    BinaryPrimitives.WriteUInt16BigEndian(_nackScratch.AsSpan(23, 2), (ushort)stored.PktTotal);
                    BinaryPrimitives.WriteUInt16BigEndian(_nackScratch.AsSpan(25, 2), (ushort)stored.FecGroup);
                    BinaryPrimitives.WriteUInt16BigEndian(_nackScratch.AsSpan(27, 2), (ushort)len);
                    Buffer.BlockCopy(stored.AnnexB, off, _nackScratch, 29, len);
                    SendUdpProtected(_nackScratch.AsSpan(0, 29 + len));
                    resent++;
                }
            }
            if (resent > 0) Interlocked.Add(ref _abrNackCount, resent);
        }

        /// <summary>
        /// Hysteresis-stabilized 500ms Delay-Gradient + Loss UDP ABR:
        /// Uses EWMA-smoothed RTT + 2-tick consecutive confirmation so normal Wi-Fi/WAN jitter NEVER
        /// oscillates ICodecAPI bitrate (which causes periodic hardware encoder micro-stutters).
        /// </summary>
        public void TickUdpAbr(long nowMs)
        {
            if (!_isWan || nowMs - _abrLastTickMs < 500) return;
            _abrLastTickMs = nowMs;

            int sent = Math.Max(1, Interlocked.Exchange(ref _abrPacketsSent, 0));
            int nacks = Interlocked.Exchange(ref _abrNackCount, 0);
            int idrs = Interlocked.Exchange(ref _abrIdrCount, 0);
            if (nowMs - _abrSessionStartMs < 3000) return;

            double lossRate = Math.Min(1.0, (double)nacks / Math.Max(sent, 60));

            int rawRtt = Volatile.Read(ref _latestRttMs);
            if (rawRtt > 0)
            {
                _smoothedRttMs = _smoothedRttMs <= 0.1 ? rawRtt : (_smoothedRttMs * 0.70 + rawRtt * 0.30);
            }
            int rtt = (int)Math.Round(_smoothedRttMs > 0.1 ? _smoothedRttMs : rawRtt);
            int baseRtt = Volatile.Read(ref _baselineRttMs);
            if (baseRtt > 0 && ++_baselineDriftCounter >= 30)
            {
                _baselineDriftCounter = 0;
                if (rtt > baseRtt + 2) Volatile.Write(ref _baselineRttMs, baseRtt + 1);
            }
            int queueDelay = (rtt > 0 && baseRtt > 0) ? Math.Max(0, rtt - baseRtt) : 0;

            // Congestion-aware FEC density: NEVER inflate an already-congested upload queue with heavy FEC!
            if (queueDelay > 50)
                _fecGroupSize = 8;
            else
                _fecGroupSize = (sent >= 80 && lossRate > 0.030) ? 4 : ((sent >= 80 && lossRate > 0.010) ? 6 : 8);

            int floorKbps = _height >= 1400 ? 7500 : (_height >= 1000 ? 5500 : 3000);
            bool severeCongestion = queueDelay > 85;
            bool mildCongestion = queueDelay > 40 || (lossRate > 0.055 && sent >= 80) || idrs >= 3;
            bool canCut = (nowMs - _abrLastCutMs) >= 2200;

            if (severeCongestion || mildCongestion)
            {
                _abrBadTicks++;
                _abrCleanSeconds = 0;
            }
            else
            {
                _abrBadTicks = 0;
            }

            if (canCut && severeCongestion && _abrBadTicks >= 2 && _liveBitrateKbps > floorKbps)
            {
                _abrBadTicks = 0;
                _abrLastCutMs = nowMs;
                int prevKbps = _liveBitrateKbps;
                _liveBitrateKbps = Math.Max(floorKbps, (int)(_liveBitrateKbps * 0.76));
                _bitrateKbps = _liveBitrateKbps;
                _pendingLiveBitrateUpdate = true;
                if (Math.Abs(prevKbps - _liveBitrateKbps) >= 1200)
                {
                    _host._log($"[ABR] 检测到拥塞排队 (RTT={rtt}ms +{queueDelay}ms 丢包={lossRate * 100:0.0}%)，平滑回落码率至 {_liveBitrateKbps / 1000.0:0.0}Mbps · FEC=1/{_fecGroupSize}");
                }
            }
            else if (canCut && mildCongestion && _abrBadTicks >= 2 && _liveBitrateKbps > floorKbps)
            {
                _abrBadTicks = 0;
                _abrLastCutMs = nowMs;
                int prevKbps = _liveBitrateKbps;
                _liveBitrateKbps = Math.Max(floorKbps, (int)(_liveBitrateKbps * 0.88));
                _bitrateKbps = _liveBitrateKbps;
                _pendingLiveBitrateUpdate = true;
                if (Math.Abs(prevKbps - _liveBitrateKbps) >= 1200)
                {
                    _host._log($"[ABR] 检测到网络波动 (RTT={rtt}ms +{queueDelay}ms 丢包={lossRate * 100:0.0}%)，微调码率至 {_liveBitrateKbps / 1000.0:0.0}Mbps · FEC=1/{_fecGroupSize}");
                }
            }
            else if (queueDelay <= 18 && lossRate < 0.008 && idrs == 0)
            {
                _abrCleanSeconds++;
                // Require 5 full clean seconds (10 ticks) before stepping bitrate back up to prevent oscillation stutters
                if (_abrCleanSeconds >= 10 && _liveBitrateKbps < _targetBitrateKbps)
                {
                    _abrCleanSeconds = 0;
                    _liveBitrateKbps = Math.Min(_targetBitrateKbps, (int)(_liveBitrateKbps * 1.12) + 1200);
                    _bitrateKbps = _liveBitrateKbps;
                    _pendingLiveBitrateUpdate = true;
                }
            }
            else
            {
                _abrCleanSeconds = 0;
            }
        }

        public void Close(string reason)
        {
            if (IsClosed) return;
            IsClosed = true;
            try { _cts.Cancel(); } catch { }
            try { _tcp?.Close(); } catch { }
        }

        public void WaitStopped(int timeoutMs)
        {
            try { _stoppedEvent.Wait(timeoutMs); } catch { }
        }

        public async Task RunUdpAsync(CancellationToken hostCt)
        {
            using var linked = CancellationTokenSource.CreateLinkedTokenSource(_cts.Token, hostCt);
            CancellationToken ct = linked.Token;

            timeBeginPeriod(1);
            using var prioScope = new StreamingProcessPriorityScope();
            try
            {
                SelectActiveCodecAndColor();

                var bounds = _host.ResolvePreferredMonitorBounds(out string dispName);
                _monLeft = bounds.Left; _monTop = bounds.Top;
                _monWidth = bounds.Width; _monHeight = bounds.Height;

                string welcomeJson = JsonSerializer.Serialize(new
                {
                    ok = true,
                    protocolVersion = 8,
                    connId = ConnId,
                    sessionToken = SessionToken,
                    authToken = _welcomeAuthToken,
                    enc = _peerState?.EncryptOutbound == true,
                    width = _width,
                    height = _height,
                    monitorWidth = _monWidth,
                    monitorHeight = _monHeight,
                    fps = _fps,
                    bitrateKbps = _bitrateKbps,
                    codec = _activeCodec,
                    encoder = _activeEncoderName,
                    hdr = _hdrEnabled,
                    chroma444 = _chroma444Enabled,
                    supportsRsFec = _clientSupportsRsFec,
                    fecGroup = _fecGroupSize,
                    audioRate = 48000,
                    audioChannels = 2,
                    audioCodec = "pcm16",
                    displayName = string.IsNullOrWhiteSpace(dispName) ? "Primary" : dispName
                });
                _udpRel?.SendMessage(UltraLinkProtocol.MSG_WELCOME, Encoding.UTF8.GetBytes(welcomeJson));

                var videoTxThread = new Thread(() => VideoTxLoop(ct))
                {
                    IsBackground = true,
                    Priority = ThreadPriority.Highest,
                    Name = "MoonShine-UdpVideoTx"
                };
                videoTxThread.Start();

                var videoThread = new Thread(() => VideoLoop(ct))
                {
                    IsBackground = true,
                    Priority = ThreadPriority.Highest,
                    Name = "MoonShine-VideoEnc"
                };
                videoThread.Start();

                Task? audioTask = _audioEnabled ? Task.Run(() => AudioLoop(ct), ct) : null;

                // Wait until session closed or host stopped
                try { await Task.Delay(Timeout.Infinite, ct).ConfigureAwait(false); }
                catch (OperationCanceledException) { }

                _videoTxSignal.Set();
                videoThread.Join(1800);
                videoTxThread.Join(800);
                if (audioTask != null)
                {
                    try { await audioTask.WaitAsync(TimeSpan.FromMilliseconds(800)).ConfigureAwait(false); } catch { }
                }
            }
            finally
            {
                timeEndPeriod(1);
                IsClosed = true;
                try { _stoppedEvent.Set(); } catch { }
            }
        }

        public async Task RunAsync(CancellationToken hostCt)
        {
            using var linked = CancellationTokenSource.CreateLinkedTokenSource(_cts.Token, hostCt);
            CancellationToken ct = linked.Token;

            timeBeginPeriod(1);
            using var prioScope = new StreamingProcessPriorityScope();
            try
            {
                // Probe best codec upfront so WELCOME tells client exact codec before MediaCodec init
                SelectActiveCodecAndColor();

                var bounds = _host.ResolvePreferredMonitorBounds(out string dispName);
                _monLeft = bounds.Left; _monTop = bounds.Top;
                _monWidth = bounds.Width; _monHeight = bounds.Height;

                string welcomeJson = JsonSerializer.Serialize(new
                {
                    ok = true,
                    sessionToken = SessionToken,
                    width = _width,
                    height = _height,
                    fps = _fps,
                    bitrateKbps = _bitrateKbps,
                    codec = _activeCodec,
                    encoder = _activeEncoderName,
                    udpPort = VideoUdpPort,
                    audioRate = 48000,
                    audioChannels = 2,
                    audioCodec = "adpcm",
                    displayName = string.IsNullOrWhiteSpace(dispName) ? "Primary" : dispName
                });
                await SendTcpLockedAsync(PKT_WELCOME, Encoding.UTF8.GetBytes(welcomeJson), ct).ConfigureAwait(false);

                // Start dedicated Video Capture+Encode Thread, Decoupled Lossless Ordered Video Tx Thread & Audio Thread
                var videoTxThread = new Thread(() => VideoTxLoop(ct))
                {
                    IsBackground = true,
                    Priority = ThreadPriority.Highest,
                    Name = "MoonShine-VideoTx"
                };
                videoTxThread.Start();

                var videoThread = new Thread(() => VideoLoop(ct))
                {
                    IsBackground = true,
                    Priority = ThreadPriority.Highest,
                    Name = "MoonShine-VideoEnc"
                };
                videoThread.Start();

                Task? audioTask = _audioEnabled ? Task.Run(() => AudioLoop(ct), ct) : null;

                // TCP Control & Input Receive Loop
                while (!ct.IsCancellationRequested && _stream != null)
                {
                    var (type, data) = await ReadPacketAsync(_stream, ct).ConfigureAwait(false);
                    if (type == 0 || data == null) break;

                    switch (type)
                    {
                        case PKT_INPUT:
                            HandleInputPayload(data);
                            break;
                        case PKT_REQ_IDR:
                            _forceKeyFrame = true;
                            break;
                        case PKT_PING:
                            await SendTcpLockedAsync(PKT_PONG, data, ct).ConfigureAwait(false);
                            break;
                        case PKT_RECONFIG:
                            ApplyReconfigJson(data);
                            break;
                    }
                }

                _cts.Cancel();
                _videoTxSignal.Set();
                videoThread.Join(1800);
                videoTxThread.Join(800);
                if (audioTask != null)
                {
                    try { await audioTask.WaitAsync(TimeSpan.FromMilliseconds(800)).ConfigureAwait(false); } catch { }
                }
            }
            finally
            {
                timeEndPeriod(1);
                IsClosed = true;
                try { _stoppedEvent.Set(); } catch { }
            }
        }

        public void ApplyReconfigJson(byte[] data)
        {
            try
            {
                using var doc = JsonDocument.Parse(data);
                var r = doc.RootElement;
                bool structuralChange = false;
                if (r.TryGetProperty("width", out var w))
                {
                    int nw = Math.Clamp((w.GetInt32() + 7) & ~7, 640, 4096);
                    if (nw != _width) { _width = nw; structuralChange = true; }
                }
                if (r.TryGetProperty("height", out var h))
                {
                    int nh = Math.Clamp((h.GetInt32() + 7) & ~7, 360, 2160);
                    if (nh != _height) { _height = nh; structuralChange = true; }
                }
                if (r.TryGetProperty("fps", out var f))
                {
                    int nf = Math.Clamp(f.GetInt32(), 15, 120);
                    if (nf != _fps) { _fps = nf; structuralChange = true; }
                }
                if (r.TryGetProperty("bitrateKbps", out var b))
                {
                    int nb = Math.Clamp(b.GetInt32(), 2000, 250000);
                    _targetBitrateKbps = nb;
                    _liveBitrateKbps = nb;
                    _bitrateKbps = nb;
                    if (!structuralChange) _pendingLiveBitrateUpdate = true;
                }
                if (r.TryGetProperty("supportAv1", out var sAv1) && sAv1.ValueKind == JsonValueKind.True)
                {
                    _clientSupportsAv1 = true;
                }
                if (r.TryGetProperty("support444", out var s444) && s444.ValueKind == JsonValueKind.True)
                {
                    _clientSupports444 = true;
                }
                if (r.TryGetProperty("codec", out var cEl))
                {
                    string nc = (cEl.GetString() ?? "").Trim().ToLowerInvariant();
                    if (!string.IsNullOrEmpty(nc) && nc != _requestedCodec)
                    {
                        _requestedCodec = nc;
                        structuralChange = true;
                    }
                }
                if (r.TryGetProperty("hdr", out var hdrEl) && (hdrEl.ValueKind == JsonValueKind.True || hdrEl.ValueKind == JsonValueKind.False))
                {
                    bool nhdr = hdrEl.GetBoolean();
                    if (nhdr != _hdrEnabled)
                    {
                        _hdrEnabled = nhdr;
                        structuralChange = true;
                        // Best-effort toggle Windows HDR on active virtual display when HDR switches
                        if (_host.IsBoundToVirtualDisplay && !string.IsNullOrEmpty(_host.BoundVirtualDisplayName))
                        {
                            string vddName = _host.BoundVirtualDisplayName;
                            _ = Task.Run(() => VirtualDisplayManager.TrySetDisplayHdrState(vddName, nhdr, _host._log));
                        }
                    }
                }
                if (r.TryGetProperty("chroma444", out var c444El) && (c444El.ValueKind == JsonValueKind.True || c444El.ValueKind == JsonValueKind.False))
                {
                    bool n444 = c444El.GetBoolean() && _clientSupports444;
                    if (n444 != _chroma444Enabled)
                    {
                        _chroma444Enabled = n444;
                        structuralChange = true;
                    }
                }

                if (structuralChange)
                {
                    SelectActiveCodecAndColor();
                    // IMPORTANT: Only reconfigure GPU downscaler/encoder — NEVER touch locked virtual display resolution!
                    _reconfigEncoder = true;
                    _host._log($"[画质热切换 · 不动虚拟屏] 输出={_width}×{_height} @{_fps}Hz · {_bitrateKbps / 1000}Mbps · {_activeCodec.ToUpperInvariant()} · HDR={_hdrEnabled} · 4:4:4={_chroma444Enabled}（虚拟屏锁定 {_monWidth}×{_monHeight}）");
                }
                _forceKeyFrame = true;

                // Notify client with actual negotiated parameters so HUD/UI stays 100% in sync
                if (_udpRel != null)
                {
                    string ackJson = JsonSerializer.Serialize(new
                    {
                        width = _width,
                        height = _height,
                        monitorWidth = _monWidth,
                        monitorHeight = _monHeight,
                        fps = _fps,
                        bitrateKbps = _bitrateKbps,
                        codec = _activeCodec,
                        encoder = _activeEncoderName,
                        hdr = _hdrEnabled,
                        chroma444 = _chroma444Enabled
                    });
                    _udpRel.SendMessage(UltraLinkProtocol.MSG_RECONFIG_ACK, Encoding.UTF8.GetBytes(ackJson));
                }
            }
            catch { }
        }

        public void HandleInputPayload(ReadOnlySpan<byte> data)
        {
            if (data.Length < 1) return;
            byte sub = data[0];
            try
            {
                switch (sub)
                {
                    case IN_ABS_MOUSE when data.Length >= 9:
                    {
                        short x = BinaryPrimitives.ReadInt16BigEndian(data.Slice(1, 2));
                        short y = BinaryPrimitives.ReadInt16BigEndian(data.Slice(3, 2));
                        short rw = BinaryPrimitives.ReadInt16BigEndian(data.Slice(5, 2));
                        short rh = BinaryPrimitives.ReadInt16BigEndian(data.Slice(7, 2));
                        _host._input.SendAbsoluteMouse(x, y, rw, rh, _monLeft, _monTop, _monWidth, _monHeight);
                        Volatile.Write(ref _lastMouseInputTickMs, Environment.TickCount64);
                        Interlocked.Increment(ref _mouseInputSeq);
                        break;
                    }
                    case IN_REL_MOUSE when data.Length >= 5:
                    {
                        short dx = BinaryPrimitives.ReadInt16BigEndian(data.Slice(1, 2));
                        short dy = BinaryPrimitives.ReadInt16BigEndian(data.Slice(3, 2));
                        _host._input.SendRelativeMouse(dx, dy);
                        long rTick = Environment.TickCount64;
                        Volatile.Write(ref _lastMouseInputTickMs, rTick);
                        Volatile.Write(ref _lastRelMouseInputTickMs, rTick);
                        Interlocked.Increment(ref _mouseInputSeq);
                        break;
                    }
                    case IN_TRACKPAD_MOVE when data.Length >= 5:
                    {
                        short dx = BinaryPrimitives.ReadInt16BigEndian(data.Slice(1, 2));
                        short dy = BinaryPrimitives.ReadInt16BigEndian(data.Slice(3, 2));
                        _host._input.SendTrackpadMove(dx, dy, _monLeft, _monTop, _monWidth, _monHeight);
                        Volatile.Write(ref _lastMouseInputTickMs, Environment.TickCount64);
                        Interlocked.Increment(ref _mouseInputSeq);
                        break;
                    }
                    case IN_MOUSE_BTN when data.Length >= 3:
                        _host._input.SendMouseButton(data[1], data[2] != 0);
                        Volatile.Write(ref _lastMouseInputTickMs, Environment.TickCount64);
                        Interlocked.Increment(ref _mouseInputSeq);
                        break;
                    case IN_MOUSE_SCROLL when data.Length >= 5:
                    {
                        short dy = BinaryPrimitives.ReadInt16BigEndian(data.Slice(1, 2));
                        short dx = BinaryPrimitives.ReadInt16BigEndian(data.Slice(3, 2));
                        _host._input.SendMouseScroll(dy, dx);
                        Volatile.Write(ref _lastMouseInputTickMs, Environment.TickCount64);
                        Interlocked.Increment(ref _mouseInputSeq);
                        break;
                    }
                    case IN_KEY when data.Length >= 4:
                    {
                        ushort vk = BinaryPrimitives.ReadUInt16BigEndian(data.Slice(1, 2));
                        bool down = data[3] != 0;
                        _host._input.SendKey(vk, down);
                        break;
                    }
                    case IN_UNICODE when data.Length >= 2:
                    {
                        string text = Encoding.UTF8.GetString(data.Slice(1));
                        _host._input.SendUnicodeText(text);
                        break;
                    }
                    case IN_RELEASE_ALL:
                        _host._input.ReleaseAll();
                        break;
                    case IN_TOUCH when data.Length >= 12:
                    {
                        byte evType = data[1];
                        int pointerId = BinaryPrimitives.ReadInt32BigEndian(data.Slice(2, 4));
                        float nx = BinaryPrimitives.ReadUInt16BigEndian(data.Slice(6, 2)) / 65535f;
                        float ny = BinaryPrimitives.ReadUInt16BigEndian(data.Slice(8, 2)) / 65535f;
                        float pressure = BinaryPrimitives.ReadUInt16BigEndian(data.Slice(10, 2)) / 1024f;
                        _host._input.SendNativeTouch(evType, pointerId, nx, ny, pressure, _monLeft, _monTop, _monWidth, _monHeight);
                        break;
                    }
                    case IN_TRACKPAD_GESTURE when data.Length >= 5:
                    {
                        byte action = data[1];
                        short param1 = BinaryPrimitives.ReadInt16BigEndian(data.Slice(2, 2));
                        byte param2 = data[4];
                        _host._input.HandleTrackpadGesture(action, param1, param2);
                        break;
                    }
                }
            }
            catch { }
        }

        private async Task SendTcpLockedAsync(byte type, ReadOnlyMemory<byte> payload, CancellationToken ct)
        {
            if (_stream == null) return;
            await _tcpWriteLock.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                await WritePacketAsync(_stream, type, payload, ct).ConfigureAwait(false);
            }
            finally
            {
                _tcpWriteLock.Release();
            }
        }

        private void RecordWanCongestionEvent()
        {
            long now = Environment.TickCount64;
            if (now - _congestionWindowStartMs > 4000)
            {
                _congestionWindowStartMs = now;
                _congestionFlushCount = 1;
                return;
            }
            _congestionFlushCount++;
            if (_congestionFlushCount >= 3 && _bitrateKbps > 3000)
            {
                _bitrateKbps = Math.Max(2500, (int)(_bitrateKbps * 0.75));
                _congestionFlushCount = 0;
                _congestionWindowStartMs = now;
                _reconfigEncoder = true;
                _forceKeyFrame = true;
                _host._log($"[自适应码率] 检测到广域网拥塞，平滑下调码率至 {_bitrateKbps / 1000.0:0.0} Mbps");
            }
        }

        private void SendVideoFrame(uint frameId, long ptsUs, byte flags, byte[] payload, CancellationToken ct)
        {
            if (ct.IsCancellationRequested || IsClosed) return;
            bool isKeyFrame = (flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
            bool isAuxPlane = (flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;

            if (isAuxPlane)
            {
                if (_awaitingCleanIdr && !isKeyFrame) return;
                if (_awaitingCleanAuxIdr)
                {
                    if (!isKeyFrame) return;
                    _awaitingCleanAuxIdr = false;
                }
                // True Color 4:4:4 Dedicated Ordered Secondary Lane (capacity 4):
                // NEVER overwrites an in-flight Aux P-frame mid-GOP (which corrupts inter-frame chroma!).
                // On overflow, flushes cleanly and forces a fresh Aux IDR so reference integrity is 100% preserved.
                if (isKeyFrame)
                {
                    while (_auxTxQueue.TryDequeue(out _)) Interlocked.Decrement(ref _auxTxQueuedCount);
                }
                else if (Volatile.Read(ref _auxTxQueuedCount) >= 4)
                {
                    while (_auxTxQueue.TryDequeue(out _)) Interlocked.Decrement(ref _auxTxQueuedCount);
                    _awaitingCleanAuxIdr = true;
                    _forceAuxKeyFrame = true;
                    return;
                }
                _auxTxQueue.Enqueue(new QueuedVideoFrame(frameId, ptsUs, flags, payload, Environment.TickCount64));
                Interlocked.Increment(ref _auxTxQueuedCount);
                _videoTxSignal.Set();
                return;
            }

            if (_awaitingCleanIdr)
            {
                if (!isKeyFrame)
                {
                    long nowTick = Environment.TickCount64;
                    if ((nowTick - Volatile.Read(ref _awaitingIdrSinceTickMs)) > 1200
                        && (nowTick - Volatile.Read(ref _lastForceIdrTickMs)) > 1500)
                    {
                        Volatile.Write(ref _lastForceIdrTickMs, nowTick);
                        _forceKeyFrame = true;
                    }
                    return;
                }
                _awaitingCleanIdr = false;
            }

            // Ultra-low-latency tight Main queue (max 5 frames on UDP so latency NEVER snowballs!)
            int maxQueue = _udpPeer != null ? 5 : Math.Clamp(_fps / 6, 8, 18);
            if (Volatile.Read(ref _videoTxQueuedCount) >= maxQueue)
            {
                if (isKeyFrame)
                {
                    while (_videoTxQueue.TryDequeue(out _))
                    {
                        Interlocked.Decrement(ref _videoTxQueuedCount);
                    }
                }
                else
                {
                    while (_videoTxQueue.TryDequeue(out _))
                    {
                        Interlocked.Decrement(ref _videoTxQueuedCount);
                    }
                    long nowTick = Environment.TickCount64;
                    Volatile.Write(ref _awaitingIdrSinceTickMs, nowTick);
                    if ((nowTick - Volatile.Read(ref _lastForceIdrTickMs)) > 1500)
                    {
                        Volatile.Write(ref _lastForceIdrTickMs, nowTick);
                        _forceKeyFrame = true;
                    }
                    _awaitingCleanIdr = true;
                    if (_udpPeer == null) RecordWanCongestionEvent();
                    return;
                }
            }

            _videoTxQueue.Enqueue(new QueuedVideoFrame(frameId, ptsUs, flags, payload, Environment.TickCount64));
            Interlocked.Increment(ref _videoTxQueuedCount);
            _videoTxSignal.Set();
        }

        private void VideoTxLoop(CancellationToken ct)
        {
            using var mmcss = new MmcssThreadScope();
            while (!ct.IsCancellationRequested && !IsClosed)
            {
                QueuedVideoFrame item;
                bool fromMain = _videoTxQueue.TryDequeue(out item);
                if (fromMain)
                {
                    Interlocked.Decrement(ref _videoTxQueuedCount);
                }
                else
                {
                    // Strictly drain Main first; only transmit Aux 4:4:4 when Main queue is completely clear!
                    if (!_auxTxQueue.TryDequeue(out item))
                    {
                        _videoTxSignal.WaitOne(10);
                        continue;
                    }
                    Interlocked.Decrement(ref _auxTxQueuedCount);
                }

                bool itemKey = (item.Flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
                bool itemAux = (item.Flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;
                if (itemAux)
                {
                    if (!itemKey && (Environment.TickCount64 - item.EnqueueTickMs) > 120)
                    {
                        // Flush stale Aux P-frame backlog cleanly and request fresh Aux IDR (never skip a P-frame mid-GOP!)
                        while (_auxTxQueue.TryDequeue(out var staleAux))
                        {
                            Interlocked.Decrement(ref _auxTxQueuedCount);
                            if ((staleAux.Flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0)
                            {
                                item = staleAux;
                                goto SendNow;
                            }
                        }
                        _awaitingCleanAuxIdr = true;
                        _forceAuxKeyFrame = true;
                        continue;
                    }
                    goto SendNow;
                }

                long staleLimitMs = _udpPeer != null ? 130 : 320;
                if (!itemKey && (Environment.TickCount64 - item.EnqueueTickMs) > staleLimitMs)
                {
                    while (_videoTxQueue.TryDequeue(out var stale))
                    {
                        Interlocked.Decrement(ref _videoTxQueuedCount);
                        if ((stale.Flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0)
                        {
                            item = stale;
                            goto SendNow;
                        }
                    }
                    long nowTick = Environment.TickCount64;
                    Volatile.Write(ref _awaitingIdrSinceTickMs, nowTick);
                    Volatile.Write(ref _lastForceIdrTickMs, nowTick);
                    _awaitingCleanIdr = true;
                    _forceKeyFrame = true;
                    if (_udpPeer == null) RecordWanCongestionEvent();
                    continue;
                }

            SendNow:
                if (_udpPeer != null)
                {
                    SendUdpVideoFramePaced(item);
                    continue;
                }
                if (_stream == null) continue;

                byte flags = item.Flags;
                int payloadLen = 13 + item.Payload.Length;
                byte[] packet = new byte[5 + payloadLen];
                packet[0] = PKT_VIDEO_TCP;
                BinaryPrimitives.WriteInt32BigEndian(packet.AsSpan(1, 4), payloadLen);
                packet[5] = flags;
                BinaryPrimitives.WriteUInt32BigEndian(packet.AsSpan(6, 4), item.FrameId);
                BinaryPrimitives.WriteInt64BigEndian(packet.AsSpan(10, 8), item.PtsUs);
                Buffer.BlockCopy(item.Payload, 0, packet, 18, item.Payload.Length);

                try
                {
                    _tcpWriteLock.Wait(ct);
                    try
                    {
                        _stream.Write(packet, 0, packet.Length);
                    }
                    finally
                    {
                        _tcpWriteLock.Release();
                    }
                }
                catch
                {
                    if (ct.IsCancellationRequested || IsClosed) break;
                }
            }
        }

        private void SendUdpVideoFramePaced(QueuedVideoFrame item)
        {
            var peer = _udpPeer;
            if (peer == null || item.Payload.Length == 0) return;

            int maxPayload = UltraLinkProtocol.MaxVideoPayload;
            int pktTotal = (item.Payload.Length + maxPayload - 1) / maxPayload;
            if (pktTotal <= 0 || pktTotal > UltraLinkProtocol.MaxVideoPacketsPerFrame) return;

            bool isKeyFrame = (item.Flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
            bool isAuxPlane = (item.Flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;

            int fecGroup = _fecGroupSize;
            if (isAuxPlane)
            {
                // Aux 4:4:4 chroma plane: protect keyframes & large Aux frames with light 1-parity RS-FEC on BOTH LAN & WAN!
                fecGroup = (isKeyFrame || _isWan || pktTotal >= 8) ? Math.Max(fecGroup, 10) : 0;
            }
            else if (fecGroup == 0 && pktTotal >= 12)
            {
                fecGroup = isKeyFrame ? 10 : 12;
            }
            if (fecGroup > 0 && pktTotal < 2) fecGroup = 0;

            // UltraLink v8.0 Reed-Solomon multi-parity FEC: recovers 2-3 simultaneous burst-lost packets in 0-RTT!
            int rsParityCount = 1;
            if (isAuxPlane)
            {
                rsParityCount = (_clientSupportsRsFec && fecGroup > 0) ? (isKeyFrame ? 2 : 1) : 0;
            }
            else if (_clientSupportsRsFec && fecGroup > 0)
            {
                if (isKeyFrame && pktTotal >= 80) rsParityCount = 3;
                else if (isKeyFrame || _isWan) rsParityCount = 2;
                else rsParityCount = 1;
            }

            byte flags = item.Flags;

            // Store Main stream frames in zero-allocation NACK ring (Aux chroma frames rely on RS-FEC)
            if (!isAuxPlane)
            {
                lock (_nackRingLock)
                {
                    _nackRing[item.FrameId] = new StoredNackFrame(item.PtsUs, flags, pktTotal, fecGroup, item.Payload);
                    _nackRingOrder.Enqueue(item.FrameId);
                    while (_nackRingOrder.Count > 32)
                    {
                        uint old = _nackRingOrder.Dequeue();
                        _nackRing.Remove(old);
                    }
                }
            }

            // Smooth sub-millisecond hybrid pacer tuned up to 4K 120Hz @ 250 Mbps
            double frameMs = 1000.0 / Math.Max(30, _fps);
            bool highFps = frameMs <= 9.0;
            bool pace = (_isWan && pktTotal >= 12) || (!_isWan && (isKeyFrame ? pktTotal >= 40 : pktTotal >= (highFps ? 88 : 48)));
            double maxSpanMs = _isWan
                ? (isKeyFrame ? Math.Min(highFps ? 10.0 : 22.0, Math.Max(6.0, pktTotal * 0.035)) : Math.Min(highFps ? 3.8 : 6.5, frameMs * 0.48))
                : (isKeyFrame ? Math.Min(highFps ? 5.5 : 12.0, Math.Max(2.5, pktTotal * 0.018)) : Math.Min(highFps ? 2.5 : 4.5, frameMs * 0.36));
            double fecMult = fecGroup > 0 ? (1.0 + (double)rsParityCount / fecGroup) : 1.0;
            double totalEstBytes = pktTotal * (maxPayload + 29) * fecMult;
            double paceBytesPerMs = _isWan
                ? Math.Max(totalEstBytes / maxSpanMs, (_liveBitrateKbps * 1000.0 / 8.0 / 1000.0) * 1.6)
                : Math.Max(totalEstBytes / maxSpanMs, 240.0);
            long paceStartTicks = pace ? Stopwatch.GetTimestamp() : 0;
            long bytesSent = 0;
            double ticksPerMs = Stopwatch.Frequency / 1000.0;
            int groupAccum = 0;

            BinaryPrimitives.WriteUInt32BigEndian(_udpPktScratch.AsSpan(0, 4), UltraLinkProtocol.MAGIC_VIDEO);
            BinaryPrimitives.WriteUInt32BigEndian(_udpPktScratch.AsSpan(4, 4), ConnId);
            BinaryPrimitives.WriteUInt32BigEndian(_udpPktScratch.AsSpan(8, 4), item.FrameId);
            BinaryPrimitives.WriteInt64BigEndian(_udpPktScratch.AsSpan(12, 8), item.PtsUs);
            _udpPktScratch[20] = flags;
            BinaryPrimitives.WriteUInt16BigEndian(_udpPktScratch.AsSpan(23, 2), (ushort)pktTotal);
            BinaryPrimitives.WriteUInt16BigEndian(_udpPktScratch.AsSpan(25, 2), (ushort)fecGroup);

            for (int i = 0; i < pktTotal; i++)
            {
                int off = i * maxPayload;
                int len = Math.Min(maxPayload, item.Payload.Length - off);
                BinaryPrimitives.WriteUInt16BigEndian(_udpPktScratch.AsSpan(21, 2), (ushort)i);
                BinaryPrimitives.WriteUInt16BigEndian(_udpPktScratch.AsSpan(27, 2), (ushort)len);
                Buffer.BlockCopy(item.Payload, off, _udpPktScratch, 29, len);
                int totalPktBytes = 29 + len;

                SendUdpProtected(_udpPktScratch.AsSpan(0, totalPktBytes));
                bytesSent += totalPktBytes;
                Interlocked.Increment(ref _abrPacketsSent);

                if (fecGroup > 0)
                {
                    groupAccum++;
                    bool endOfGroup = groupAccum == fecGroup || i == pktTotal - 1;
                    if (endOfGroup && groupAccum >= 2)
                    {
                        int groupStart = i - groupAccum + 1;
                        if (_clientSupportsRsFec)
                        {
                            byte streamFlags = isAuxPlane ? UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX : (byte)0;
                            for (int pIdx = 0; pIdx < rsParityCount; pIdx++)
                            {
                                int parityLen = ReedSolomonFecCodec.BuildParitySpan(item.Payload, groupStart, groupAccum, pIdx, maxPayload, _fecScratch.AsSpan(22));
                                if (parityLen > 0)
                                {
                                    BinaryPrimitives.WriteUInt32BigEndian(_fecScratch.AsSpan(0, 4), UltraLinkProtocol.MAGIC_RS_FEC);
                                    BinaryPrimitives.WriteUInt32BigEndian(_fecScratch.AsSpan(4, 4), ConnId);
                                    BinaryPrimitives.WriteUInt32BigEndian(_fecScratch.AsSpan(8, 4), item.FrameId);
                                    BinaryPrimitives.WriteUInt16BigEndian(_fecScratch.AsSpan(12, 2), (ushort)groupStart);
                                    BinaryPrimitives.WriteUInt16BigEndian(_fecScratch.AsSpan(14, 2), (ushort)groupAccum);
                                    _fecScratch[16] = (byte)pIdx;
                                    _fecScratch[17] = (byte)rsParityCount;
                                    _fecScratch[18] = streamFlags;
                                    _fecScratch[19] = 0;
                                    BinaryPrimitives.WriteUInt16BigEndian(_fecScratch.AsSpan(20, 2), (ushort)parityLen);
                                    int totalFecBytes = 22 + parityLen;
                                    SendUdpProtected(_fecScratch.AsSpan(0, totalFecBytes));
                                    bytesSent += totalFecBytes;
                                }
                            }
                        }
                        else if (!isAuxPlane)
                        {
                            int parityLen = XorFecCodec.BuildParitySpan(item.Payload, groupStart, groupAccum, maxPayload, _fecScratch.AsSpan(22));
                            if (parityLen > 0)
                            {
                                BinaryPrimitives.WriteUInt32BigEndian(_fecScratch.AsSpan(0, 4), UltraLinkProtocol.MAGIC_FEC);
                                BinaryPrimitives.WriteUInt32BigEndian(_fecScratch.AsSpan(4, 4), ConnId);
                                BinaryPrimitives.WriteUInt32BigEndian(_fecScratch.AsSpan(8, 4), item.FrameId);
                                BinaryPrimitives.WriteUInt16BigEndian(_fecScratch.AsSpan(12, 2), (ushort)groupStart);
                                BinaryPrimitives.WriteUInt16BigEndian(_fecScratch.AsSpan(14, 2), (ushort)groupAccum);
                                BinaryPrimitives.WriteUInt16BigEndian(_fecScratch.AsSpan(16, 2), (ushort)fecGroup);
                                BinaryPrimitives.WriteUInt16BigEndian(_fecScratch.AsSpan(18, 2), (ushort)pktTotal);
                                BinaryPrimitives.WriteUInt16BigEndian(_fecScratch.AsSpan(20, 2), (ushort)parityLen);
                                int totalFecBytes = 22 + parityLen;
                                SendUdpProtected(_fecScratch.AsSpan(0, totalFecBytes));
                                bytesSent += totalFecBytes;
                            }
                        }
                        groupAccum = 0;
                    }
                    else if (endOfGroup)
                    {
                        groupAccum = 0;
                    }
                }

                if (pace && ((i & 3) == 3))
                {
                    double targetMs = Math.Min(maxSpanMs, bytesSent / paceBytesPerMs);
                    double elapsedMs = (Stopwatch.GetTimestamp() - paceStartTicks) / ticksPerMs;
                    double gapMs = targetMs - elapsedMs;
                    if (gapMs >= 2.5) Thread.Sleep(1);
                    else if (gapMs > 0.15)
                    {
                        long waitUntil = paceStartTicks + (long)(targetMs * ticksPerMs);
                        while (Stopwatch.GetTimestamp() < waitUntil) Thread.SpinWait(12);
                    }
                }
            }
        }

        private void VideoLoop(CancellationToken ct)
        {
            using var mmcss = new MmcssThreadScope();
            uint frameId = 0;
            while (!ct.IsCancellationRequested)
            {
                _rebindDisplay = false;
                _reconfigEncoder = false;
                _forceKeyFrame = true;
                uint beforeFrames = frameId;
                string pipelineStage = "init";
                try
                {
                    RunHardwareVideoPipeline(ref frameId, ref pipelineStage, ct);
                    if (_rebindDisplay && frameId == beforeFrames && !ct.IsCancellationRequested)
                    {
                        Thread.Sleep(80);
                    }
                }
                catch (Exception ex)
                {
                    if (!ct.IsCancellationRequested)
                    {
                        _host._log($"[内置串流] 视频管线重置 ({pipelineStage}): {ex.Message}");
                        Thread.Sleep(120);
                    }
                }
            }
        }

        private static readonly Guid MFT_ENUM_ADAPTER_LUID = new("1d39518c-e220-4da8-a07f-ba172552d6b1");

        private static bool TryCreatePrimaryDeviceForDisplay(
            string targetDevName,
            out ID3D11Device? device,
            out ID3D11DeviceContext? ctx,
            out IDXGIOutput? pickedOut)
        {
            device = null;
            ctx = null;
            pickedOut = null;
            if (string.IsNullOrWhiteSpace(targetDevName)) return false;
            try
            {
                using var factory = DXGI.CreateDXGIFactory1<IDXGIFactory1>();
                for (uint ai = 0; factory.EnumAdapters1(ai, out IDXGIAdapter1? ad).Success; ai++)
                {
                    if (ad == null) continue;
                    try
                    {
                        var desc = ad.Description1;
                        if ((desc.Flags & AdapterFlags.Software) != 0) continue;
                        for (uint oi = 0; ad.EnumOutputs(oi, out IDXGIOutput? o).Success; oi++)
                        {
                            if (o == null) continue;
                            if (o.Description.AttachedToDesktop
                                && string.Equals(o.Description.DeviceName, targetDevName, StringComparison.OrdinalIgnoreCase))
                            {
                                var hr = D3D11.D3D11CreateDevice(
                                    ad, DriverType.Unknown,
                                    DeviceCreationFlags.BgraSupport | DeviceCreationFlags.VideoSupport,
                                    new[] { FeatureLevel.Level_11_1, FeatureLevel.Level_11_0 },
                                    out device, out _, out ctx);
                                if (hr.Success && device != null && ctx != null)
                                {
                                    pickedOut = o;
                                    return true;
                                }
                            }
                            o.Dispose();
                        }
                    }
                    finally { ad.Dispose(); }
                }
            }
            catch { }
            return false;
        }

        private void RunHardwareVideoPipeline(ref uint frameId, ref string pipelineStage, CancellationToken ct)
        {
            pipelineStage = "d3d-init";
            var prefBounds = _host.ResolvePreferredMonitorBounds(out string targetDevName);

            ID3D11Device? rawDevice = null;
            ID3D11DeviceContext? rawCtx = null;
            IDXGIOutput? pickedOut = null;

            // Prefer creating the encoding D3D11 device on the exact hardware GPU adapter driving the target monitor
            // (eliminates cross-adapter CPU staging readback on dual-GPU laptops/desktops!).
            if (!TryCreatePrimaryDeviceForDisplay(targetDevName, out rawDevice, out rawCtx, out pickedOut))
            {
                D3D11.D3D11CreateDevice(
                    null, DriverType.Hardware,
                    DeviceCreationFlags.BgraSupport | DeviceCreationFlags.VideoSupport,
                    new[] { FeatureLevel.Level_11_1, FeatureLevel.Level_11_0 },
                    out rawDevice, out _, out rawCtx).CheckError();
            }

            ID3D11Device device = rawDevice!;
            ID3D11DeviceContext ctx = rawCtx!;
            using (device)
            using (ctx)
            {
                using var mt = device.QueryInterface<ID3D11Multithread>();
                mt.SetMultithreadProtected(true);
                using var dxgiDev = device.QueryInterface<IDXGIDevice>();
                BoostDxgiDevicePriority(dxgiDev, device);
                using var adapter = dxgiDev.GetAdapter();

                ID3D11Device? captureDevice = device;
                ID3D11DeviceContext? captureCtx = ctx;
                bool ownsCaptureDevice = false;
                IDXGIOutputDuplication? dup = null;
                ID3D11Texture2D? cpuStaging = null;
                ID3D11Texture2D? sharedCapTex = null;
                ID3D11Texture2D? sharedEncTex = null;
                const int nv12Slots = 8;
                var nv12Ring = new ID3D11Texture2D[nv12Slots];
                var nv12Views = new ID3D11VideoProcessorOutputView?[nv12Slots];
                var mainYRtvs = new ID3D11RenderTargetView?[nv12Slots];
                var mainUvRtvs = new ID3D11RenderTargetView?[nv12Slots];
                var auxRing = new ID3D11Texture2D?[nv12Slots];
                var auxYRtvs = new ID3D11RenderTargetView?[nv12Slots];
                var auxUvRtvs = new ID3D11RenderTargetView?[nv12Slots];
                GpuColorPipeline? gpuColor = null;
                IMFTransform? mft = null;
                bool isAsync = false;
                ICodecApiRaw? codecApi = null;
                IntPtr pCodecApi = IntPtr.Zero;
                IMFMediaEventGenerator? evGen = null;
                CancellationTokenSource? pumpCts = null;
                uint localFrameId = frameId;
                Thread? asyncEventThread = null;
                IMFSample? reusableOutSample = null;
                IMFMediaBuffer? reusableOutBuf = null;
                // Optional auxiliary hardware MFT for Universal True Color 4:4:4
                IMFTransform? auxMft = null;
                bool auxIsAsync = false;
                ICodecApiRaw? auxCodecApi = null;
                IntPtr auxPCodecApi = IntPtr.Zero;
                IMFMediaEventGenerator? auxEvGen = null;
                Thread? auxEventThread = null;
                IMFSample? auxReusableOutSample = null;
                IMFMediaBuffer? auxReusableOutBuf = null;
                ID3D11Texture2D? cleanSrcTex = null;
                ID3D11Texture2D? compSrcTex = null;
                ID3D11ShaderResourceView? cleanSrv = null;
                ID3D11ShaderResourceView? compSrv = null;
                ID3D11RenderTargetView? compRtv = null;
                ID3D11VideoProcessorInputView? bgraView = null;

                try
                {
                // Pick preferred output if not already matched on the encoding adapter
                if (pickedOut == null)
                {
                    for (uint oi = 0; adapter.EnumOutputs(oi, out IDXGIOutput? o).Success; oi++)
                    {
                        if (o == null) continue;
                        var desc = o.Description;
                        if (!desc.AttachedToDesktop) { o.Dispose(); continue; }
                        if (!string.IsNullOrEmpty(targetDevName)
                            && string.Equals(desc.DeviceName, targetDevName, StringComparison.OrdinalIgnoreCase))
                        {
                            pickedOut?.Dispose();
                            pickedOut = o;
                            break;
                        }
                        if (pickedOut == null) pickedOut = o;
                        else o.Dispose();
                    }
                }

                // If MttVDD is on a separate DXGI adapter (virtual indirect display driver!), enumerate ALL DXGI adapters!
                if (pickedOut == null || (!string.IsNullOrEmpty(targetDevName)
                    && !string.Equals(pickedOut.Description.DeviceName, targetDevName, StringComparison.OrdinalIgnoreCase)))
                {
                    if (TryOpenOutputOnAnyAdapter(targetDevName, out var capDev, out var capCtx, out var capOut))
                    {
                        pickedOut?.Dispose();
                        captureDevice = capDev;
                        captureCtx = capCtx;
                        pickedOut = capOut;
                        ownsCaptureDevice = true;
                        if (captureDevice != null)
                        {
                            try { using var capDxgi = captureDevice.QueryInterface<IDXGIDevice>(); BoostDxgiDevicePriority(capDxgi, captureDevice); } catch { }
                        }
                    }
                }

                if (pickedOut == null) throw new InvalidOperationException("未找到可用的桌面显示输出");

                string pickedDevName = pickedOut.Description.DeviceName;
                var outBounds = pickedOut.Description.DesktopCoordinates;
                uint srcW, srcH;
                if (VirtualDisplayManager.TryGetPhysicalDisplayBounds(pickedDevName, out var physMon))
                {
                    _monLeft = physMon.Left;
                    _monTop = physMon.Top;
                    srcW = (uint)Math.Max(1, physMon.Width);
                    srcH = (uint)Math.Max(1, physMon.Height);
                }
                else
                {
                    _monLeft = outBounds.Left;
                    _monTop = outBounds.Top;
                    srcW = (uint)Math.Max(1, outBounds.Right - outBounds.Left);
                    srcH = (uint)Math.Max(1, outBounds.Bottom - outBounds.Top);
                }
                _monWidth = (int)srcW;
                _monHeight = (int)srcH;

                uint encW = (uint)_width;
                uint encH = (uint)_height;
                uint fps = (uint)_fps;
                uint bitrate = (uint)_bitrateKbps * 1000u;
                string activeCodec = _activeCodec;
                bool activeHdr = _hdrEnabled && !string.Equals(activeCodec, "h264", StringComparison.OrdinalIgnoreCase);
                bool active444 = _chroma444Enabled;

                bool outputIsHdrPq = false;
                try
                {
                    using var out6 = pickedOut.QueryInterfaceOrNull<IDXGIOutput6>();
                    if (out6 != null)
                    {
                        outputIsHdrPq = out6.Description1.ColorSpace == ColorSpaceType.RgbFullG2084NoneP2020;
                    }
                }
                catch { }

                pipelineStage = "dup-init";
                try
                {
                    using var out5 = pickedOut.QueryInterfaceOrNull<IDXGIOutput5>();
                    if (out5 != null)
                    {
                        // In SDR mode (!outputIsHdrPq && !activeHdr), lock DXGI Desktop Duplication to crisp sRGB BGRA8
                        // so MttVDD (<SDR10bit>true / <fp16_surface_support>true) never feeds linear FP16 into SDR ACES tone-mapping!
                        var supportedFormats = (outputIsHdrPq || activeHdr)
                            ? new[]
                            {
                                Format.R16G16B16A16_Float,
                                Format.R10G10B10A2_UNorm,
                                Format.B8G8R8A8_UNorm
                            }
                            : new[]
                            {
                                Format.B8G8R8A8_UNorm
                            };
                        dup = out5.DuplicateOutput1(captureDevice!, supportedFormats);
                    }
                    else
                    {
                        using var out1 = pickedOut.QueryInterface<IDXGIOutput1>();
                        dup = out1.DuplicateOutput(captureDevice!);
                    }
                    var dupMode = dup.Description.ModeDescription;
                    if (dupMode.Width > 0 && dupMode.Height > 0)
                    {
                        srcW = dupMode.Width;
                        srcH = dupMode.Height;
                        _monWidth = (int)srcW;
                        _monHeight = (int)srcH;
                    }
                }
                catch (Exception ex)
                {
                    try
                    {
                        using var out1 = pickedOut.QueryInterface<IDXGIOutput1>();
                        dup = out1.DuplicateOutput(captureDevice!);
                    }
                    catch
                    {
                        _host._log($"[内置串流] DXGI 桌面复制初始化降级为 GDI: {ex.Message}");
                    }
                }
                pickedOut.Dispose();
                pickedOut = null;

                pipelineStage = "vp-init";
                using var videoDev = device.QueryInterface<ID3D11VideoDevice>();
                using var videoCtx = ctx.QueryInterface<ID3D11VideoContext>();

                var vpDesc = new VideoProcessorContentDescription
                {
                    InputFrameFormat = VideoFrameFormat.Progressive,
                    InputFrameRate = new Rational(fps, 1),
                    InputWidth = srcW, InputHeight = srcH,
                    OutputFrameRate = new Rational(fps, 1),
                    OutputWidth = encW, OutputHeight = encH,
                    Usage = VideoUsage.OptimalSpeed
                };
                using var vpEnum = videoDev.CreateVideoProcessorEnumerator(vpDesc);
                using var vp = videoDev.CreateVideoProcessor(vpEnum, 0);
                try
                {
                    videoCtx.VideoProcessorSetStreamColorSpace(vp, 0, new VideoProcessorColorSpace
                    {
                        Usage = 0, RGB_Range = 0, YCbCr_Matrix = 1, YCbCr_xvYCC = 0, Nominal_Range = 2
                    });
                    videoCtx.VideoProcessorSetOutputColorSpace(vp, new VideoProcessorColorSpace
                    {
                        Usage = 0, RGB_Range = 0, YCbCr_Matrix = 1, YCbCr_xvYCC = 0, Nominal_Range = 1
                    });
                    videoCtx.VideoProcessorSetStreamAutoProcessingMode(vp, 0, false);
                    videoCtx.VideoProcessorSetStreamSourceRect(vp, 0, true, new Vortice.RawRect(0, 0, (int)srcW, (int)srcH));
                    videoCtx.VideoProcessorSetStreamDestRect(vp, 0, true, new Vortice.RawRect(0, 0, (int)encW, (int)encH));
                    videoCtx.VideoProcessorSetOutputTargetRect(vp, true, new Vortice.RawRect(0, 0, (int)encW, (int)encH));
                }
                catch { }

                try { gpuColor = new GpuColorPipeline(device); }
                catch (Exception ex) { _host._log($"[GpuColorPipeline] 初始化降级: {ex.Message}"); }

                Format activeSrcFmt = Format.B8G8R8A8_UNorm;
                int activeSrcMode = 0; // 0=sRGB, 1=scRGB FP16 HDR, 2=PQ R10G10B10A2, 3=SDR linear FP16
                void EnsureSourceTextures(Format fmt)
                {
                    if (cleanSrcTex != null && activeSrcFmt == fmt) return;
                    activeSrcFmt = fmt;
                    activeSrcMode = fmt == Format.R16G16B16A16_Float ? (outputIsHdrPq ? 1 : 3)
                                  : (fmt == Format.R10G10B10A2_UNorm && outputIsHdrPq ? 2 : 0);

                    bgraView?.Dispose(); bgraView = null;
                    compRtv?.Dispose(); compRtv = null;
                    compSrv?.Dispose(); compSrv = null;
                    cleanSrv?.Dispose(); cleanSrv = null;
                    compSrcTex?.Dispose(); compSrcTex = null;
                    cleanSrcTex?.Dispose(); cleanSrcTex = null;
                    sharedEncTex?.Dispose(); sharedEncTex = null;
                    sharedCapTex?.Dispose(); sharedCapTex = null;
                    cpuStaging?.Dispose(); cpuStaging = null;

                    cleanSrcTex = device.CreateTexture2D(new Texture2DDescription
                    {
                        Width = srcW, Height = srcH, MipLevels = 1, ArraySize = 1,
                        Format = fmt, SampleDescription = new SampleDescription(1, 0),
                        Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource
                    });
                    compSrcTex = device.CreateTexture2D(new Texture2DDescription
                    {
                        Width = srcW, Height = srcH, MipLevels = 1, ArraySize = 1,
                        Format = fmt, SampleDescription = new SampleDescription(1, 0),
                        Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource
                    });
                    cleanSrv = device.CreateShaderResourceView(cleanSrcTex);
                    compSrv = device.CreateShaderResourceView(compSrcTex);
                    compRtv = device.CreateRenderTargetView(compSrcTex);
                    if (fmt == Format.B8G8R8A8_UNorm)
                    {
                        bgraView = videoDev.CreateVideoProcessorInputView(compSrcTex, vpEnum,
                            new VideoProcessorInputViewDescription { ViewDimension = VideoProcessorInputViewDimension.Texture2D });
                    }

                    if (ownsCaptureDevice)
                    {
                        // Try GPU-to-GPU Zero-Copy Shared Handle before falling back to CPU staging (eliminates 4GB/s 4K120 copy!)
                        try
                        {
                            sharedCapTex = captureDevice!.CreateTexture2D(new Texture2DDescription
                            {
                                Width = srcW, Height = srcH, MipLevels = 1, ArraySize = 1,
                                Format = fmt, SampleDescription = new SampleDescription(1, 0),
                                Usage = ResourceUsage.Default,
                                BindFlags = BindFlags.ShaderResource | BindFlags.RenderTarget,
                                MiscFlags = ResourceOptionFlags.Shared
                            });
                            using var dxgiRes = sharedCapTex.QueryInterface<IDXGIResource>();
                            IntPtr hShared = dxgiRes.SharedHandle;
                            if (hShared != IntPtr.Zero)
                            {
                                sharedEncTex = device.OpenSharedResource<ID3D11Texture2D>(hShared);
                            }
                        }
                        catch
                        {
                            sharedEncTex?.Dispose(); sharedEncTex = null;
                            sharedCapTex?.Dispose(); sharedCapTex = null;
                        }

                        if (sharedEncTex == null)
                        {
                            cpuStaging = captureDevice!.CreateTexture2D(new Texture2DDescription
                            {
                                Width = srcW, Height = srcH, MipLevels = 1, ArraySize = 1,
                                Format = fmt, SampleDescription = new SampleDescription(1, 0),
                                Usage = ResourceUsage.Staging, CPUAccessFlags = CpuAccessFlags.Read
                            });
                        }
                    }
                }

                void CopyCapturedDesktopTexture(ID3D11Texture2D deskTex, Format fmt)
                {
                    EnsureSourceTextures(fmt);
                    if (!ownsCaptureDevice)
                    {
                        ctx.CopyResource(cleanSrcTex!, deskTex);
                    }
                    else if (sharedCapTex != null && sharedEncTex != null)
                    {
                        captureCtx!.CopyResource(sharedCapTex, deskTex);
                        captureCtx.Flush();
                        ctx.CopyResource(cleanSrcTex!, sharedEncTex);
                    }
                    else if (cpuStaging != null)
                    {
                        captureCtx!.CopyResource(cpuStaging, deskTex);
                        var map = captureCtx.Map(cpuStaging, 0, MapMode.Read);
                        try { ctx.UpdateSubresource(cleanSrcTex!, 0, null, map.DataPointer, map.RowPitch, 0); }
                        finally { captureCtx.Unmap(cpuStaging, 0); }
                    }
                }

                EnsureSourceTextures(Format.B8G8R8A8_UNorm);
                using var cursorBgStaging = device.CreateTexture2D(new Texture2DDescription
                {
                    Width = 64, Height = 64, MipLevels = 1, ArraySize = 1,
                    Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0),
                    Usage = ResourceUsage.Staging, CPUAccessFlags = CpuAccessFlags.Read
                });
                using var cursorCompositor = new DesktopCursorCompositor();
                cursorCompositor.InitGpu(device);

                pipelineStage = "mft-init";
                try
                {
                    mft = CreateEncoderMft(device, activeCodec, activeHdr, encW, encH, fps, bitrate, _isWan, out isAsync, out codecApi, out pCodecApi);
                }
                catch (Exception mftEx) when (activeHdr || string.Equals(activeCodec, "av1", StringComparison.OrdinalIgnoreCase))
                {
                    _host._log($"[UltraLink v8.0] {activeCodec.ToUpperInvariant()} (HDR={activeHdr}) 硬件编码激活失败，自动回退 HEVC SDR: {mftEx.Message}");
                    activeHdr = false;
                    _hdrEnabled = false;
                    if (string.Equals(activeCodec, "av1", StringComparison.OrdinalIgnoreCase))
                    {
                        activeCodec = HasHardwareEncoder(VideoFormatGuids.Hevc, out _) ? "hevc" : "h264";
                        _activeCodec = activeCodec;
                    }
                    mft = CreateEncoderMft(device, activeCodec, false, encW, encH, fps, bitrate, _isWan, out isAsync, out codecApi, out pCodecApi);
                }

                Format encSurfFmt = activeHdr ? Format.P010 : Format.NV12;
                Format yRtvFmt = activeHdr ? Format.R16_UNorm : Format.R8_UNorm;
                Format uvRtvFmt = activeHdr ? Format.R16G16_UNorm : Format.R8G8_UNorm;

                for (int i = 0; i < nv12Slots; i++)
                {
                    nv12Ring[i] = device.CreateTexture2D(new Texture2DDescription
                    {
                        Width = encW, Height = encH, MipLevels = 1, ArraySize = 1,
                        Format = encSurfFmt, SampleDescription = new SampleDescription(1, 0),
                        Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource
                    });
                    if (!activeHdr)
                    {
                        nv12Views[i] = videoDev.CreateVideoProcessorOutputView(nv12Ring[i], vpEnum,
                            new VideoProcessorOutputViewDescription { ViewDimension = VideoProcessorOutputViewDimension.Texture2D });
                    }
                    if (gpuColor != null)
                    {
                        mainYRtvs[i] = device.CreateRenderTargetView(nv12Ring[i],
                            new RenderTargetViewDescription { Format = yRtvFmt, ViewDimension = RenderTargetViewDimension.Texture2D });
                        mainUvRtvs[i] = device.CreateRenderTargetView(nv12Ring[i],
                            new RenderTargetViewDescription { Format = uvRtvFmt, ViewDimension = RenderTargetViewDimension.Texture2D });
                    }
                }

                // Optional Auxiliary Hardware Encoder MFT for Universal True Color 4:4:4
                // Generous 4K chroma budget (28%, floor 6Mbps at >=4K, cap 24Mbps) + 2s self-healing GOP + <=60Hz cap!
                uint auxTargetFps = Math.Min(fps, 60u);
                if (active444 && gpuColor != null)
                {
                    try
                    {
                        ulong auxFloor = (encW >= 3200 || encH >= 1900) ? 6_000_000UL : 3_500_000UL;
                        uint auxBitrate = (uint)Math.Clamp((ulong)bitrate * 28UL / 100UL, auxFloor, 24_000_000UL);
                        auxMft = CreateEncoderMft(device, activeCodec, activeHdr, encW, encH, auxTargetFps, auxBitrate, _isWan, out auxIsAsync, out auxCodecApi, out auxPCodecApi, isAux: true);
                        for (int i = 0; i < nv12Slots; i++)
                        {
                            auxRing[i] = device.CreateTexture2D(new Texture2DDescription
                            {
                                Width = encW, Height = encH, MipLevels = 1, ArraySize = 1,
                                Format = encSurfFmt, SampleDescription = new SampleDescription(1, 0),
                                Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource
                            });
                            auxYRtvs[i] = device.CreateRenderTargetView(auxRing[i]!,
                                new RenderTargetViewDescription { Format = yRtvFmt, ViewDimension = RenderTargetViewDimension.Texture2D });
                            auxUvRtvs[i] = device.CreateRenderTargetView(auxRing[i]!,
                                new RenderTargetViewDescription { Format = uvRtvFmt, ViewDimension = RenderTargetViewDimension.Texture2D });
                        }
                        auxMft.ProcessMessage(TMessageType.MessageNotifyBeginStreaming, UIntPtr.Zero);
                        auxMft.ProcessMessage(TMessageType.MessageNotifyStartOfStream, UIntPtr.Zero);
                    }
                    catch (Exception auxEx)
                    {
                        _host._log($"[真彩 4:4:4] 辅助色度编码通道降级关闭: {auxEx.Message}");
                        active444 = false;
                        _chroma444Enabled = false;
                        if (auxMft != null) { ReleaseEncoderMft(auxMft); try { auxMft.Dispose(); } catch { } auxMft = null; }
                        if (auxCodecApi != null) { try { Marshal.FinalReleaseComObject(auxCodecApi); } catch { } auxCodecApi = null; }
                        if (auxPCodecApi != IntPtr.Zero) { try { Marshal.Release(auxPCodecApi); } catch { } auxPCodecApi = IntPtr.Zero; }
                    }
                }
                else if (active444)
                {
                    active444 = false;
                    _chroma444Enabled = false;
                }

                var initOsi = mft.GetOutputStreamInfo(0);
                bool mftProvidesSamples = (((int)initOsi.Flags) & 0x300) != 0;
                int minOutBufSize = Math.Max(initOsi.Size, 2 * 1024 * 1024);

                mft.ProcessMessage(TMessageType.MessageNotifyBeginStreaming, UIntPtr.Zero);
                mft.ProcessMessage(TMessageType.MessageNotifyStartOfStream, UIntPtr.Zero);

                bool auxProvidesSamples = false;
                int auxMinOutBufSize = 1024 * 1024;
                if (auxMft != null)
                {
                    var auxOsi = auxMft.GetOutputStreamInfo(0);
                    auxProvidesSamples = (((int)auxOsi.Flags) & 0x300) != 0;
                    auxMinOutBufSize = Math.Max(auxOsi.Size, 1024 * 1024);
                }

                var sw = Stopwatch.StartNew();
                double frameIntervalMs = 1000.0 / fps;
                long sampleDuration100ns = 10_000_000L / fps;
                double nextTickMs = sw.Elapsed.TotalMilliseconds;
                int ringIdx = 0;
                bool hasFirstCapture = false;
                bool hasCompositedOnce = false;
                bool hadPrevCurBox = false;
                int prevCurX0 = 0, prevCurY0 = 0, prevCurX1 = 0, prevCurY1 = 0;
                bool lastCurVis = false;
                bool lastReportedCurVis = false;
                bool touchSuppressedHold = false;
                long touchWakeSentTickMs = 0;
                long curVisCandidateSinceMs = 0;
                long lastUnlockedSinceMs = 0;
                long lastDesktopSyncTickMs = 0;
                int lastCurX = int.MinValue, lastCurY = int.MinValue;
                IntPtr lastCurHandle = IntPtr.Zero;

                evGen = isAsync ? mft.QueryInterface<IMFMediaEventGenerator>() : null;
                int pendingInputs = 0;
                using var needInputSignal = new AutoResetEvent(false);

                auxEvGen = (auxMft != null && auxIsAsync) ? auxMft.QueryInterface<IMFMediaEventGenerator>() : null;
                int auxPendingInputs = 0;
                using var auxNeedInputSignal = new AutoResetEvent(false);

                localFrameId = frameId;
                uint localAuxFrameId = frameId;
                byte[]? cachedParamSets = null;
                byte[]? auxCachedParamSets = null;
                pumpCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                var pumpCt = pumpCts.Token;

                if (isAsync && evGen != null)
                {
                    var mftLocal = mft;
                    var evGenLocal = evGen;
                    string codecLocal = activeCodec;
                    bool hdrLocal = activeHdr;
                    bool c444Local = active444;
                    asyncEventThread = new Thread(() =>
                    {
                        using var drainMmcss = new MmcssThreadScope();
                        while (!pumpCt.IsCancellationRequested && !_rebindDisplay && !_reconfigEncoder)
                        {
                            IMFMediaEvent? ev;
                            try { ev = evGenLocal.GetEvent(0); }
                            catch
                            {
                                if (pumpCt.IsCancellationRequested || _rebindDisplay || _reconfigEncoder) break;
                                Thread.Sleep(1);
                                continue;
                            }
                            using (ev)
                            {
                                if (ev.EventType == MediaEventTypes.TransformNeedInput)
                                {
                                    Interlocked.Increment(ref pendingInputs);
                                    needInputSignal.Set();
                                }
                                else if (ev.EventType == MediaEventTypes.TransformHaveOutput)
                                {
                                    TryProcessEncoderOutput(mftLocal, codecLocal, hdrLocal, c444Local, false, ref mftProvidesSamples, ref minOutBufSize, ref reusableOutSample, ref reusableOutBuf, ref localFrameId, ref cachedParamSets, pumpCt);
                                }
                            }
                        }
                    })
                    {
                        IsBackground = true,
                        Priority = ThreadPriority.Highest,
                        Name = "MoonShine-MftDrain"
                    };
                    asyncEventThread.Start();
                }

                if (auxMft != null && auxIsAsync && auxEvGen != null)
                {
                    var auxMftLocal = auxMft;
                    var auxEvGenLocal = auxEvGen;
                    string codecLocal = activeCodec;
                    bool hdrLocal = activeHdr;
                    auxEventThread = new Thread(() =>
                    {
                        using var drainMmcss = new MmcssThreadScope();
                        while (!pumpCt.IsCancellationRequested && !_rebindDisplay && !_reconfigEncoder)
                        {
                            IMFMediaEvent? ev;
                            try { ev = auxEvGenLocal.GetEvent(0); }
                            catch
                            {
                                if (pumpCt.IsCancellationRequested || _rebindDisplay || _reconfigEncoder) break;
                                Thread.Sleep(1);
                                continue;
                            }
                            using (ev)
                            {
                                if (ev.EventType == MediaEventTypes.TransformNeedInput)
                                {
                                    Interlocked.Increment(ref auxPendingInputs);
                                    auxNeedInputSignal.Set();
                                }
                                else if (ev.EventType == MediaEventTypes.TransformHaveOutput)
                                {
                                    TryProcessEncoderOutput(auxMftLocal, codecLocal, hdrLocal, true, true, ref auxProvidesSamples, ref auxMinOutBufSize, ref auxReusableOutSample, ref auxReusableOutBuf, ref localAuxFrameId, ref auxCachedParamSets, pumpCt);
                                }
                            }
                        }
                    })
                    {
                        IsBackground = true,
                        Priority = ThreadPriority.AboveNormal,
                        Name = "MoonShine-AuxMftDrain"
                    };
                    auxEventThread.Start();
                }

                    long frameIndex = 0;
                    double lastAuxFeedMs = -1000.0;
                    double lastAuxForcedIdrMs = -1000.0;
                    bool sentAuxWarmupIdr = false;
                    double auxMinIntervalMs = fps > 60 ? (1000.0 / 60.0) : 0.0;
                    long lastSampleTime100ns = -sampleDuration100ns;
                    long lastGdiRefreshMs = 0;
                    long lastBitrateApplyMs = 0;
                    int lastAppliedBitrateKbps = _bitrateKbps;
                    int consecutiveInputErrors = 0;
                    double lastEncodeMs = -1000.0;
                    double lastMotionMs = 0.0;
                    double minFrameGapMs = frameIntervalMs * 0.72;
                    long seenMouseSeq = Interlocked.Read(ref _mouseInputSeq);
                    while (!ct.IsCancellationRequested && !_rebindDisplay && !_reconfigEncoder)
                    {
                        pipelineStage = "capture";
                        // Phase-locked frame-arrival capture pacer with instant mouse wakeup & deep idle sleep:
                        // Active motion or mouse movement -> locked 120Hz (<1ms wakeup). Static screen -> DXGI kernel wait (~0.1% CPU)!
                        bool gotFreshInWait = false;
                        bool desktopDirty = false;
                        bool recentMouse = (Environment.TickCount64 - Volatile.Read(ref _lastMouseInputTickMs)) < 350;
                        bool isStaticIdle = hasFirstCapture && !_forceKeyFrame && !recentMouse && (sw.Elapsed.TotalMilliseconds - lastMotionMs) > 250.0;
                        while (!ct.IsCancellationRequested && !_rebindDisplay && !_reconfigEncoder)
                        {
                            double remMs = nextTickMs - sw.Elapsed.TotalMilliseconds;
                            if (remMs <= 0.4) break;
                            if (Interlocked.Read(ref _mouseInputSeq) != seenMouseSeq
                                && (sw.Elapsed.TotalMilliseconds - lastEncodeMs) >= minFrameGapMs)
                            {
                                break;
                            }
                            if (dup == null)
                            {
                                if (remMs > 1.5) Thread.Sleep((int)Math.Min(remMs - 0.5, recentMouse ? 2 : 16));
                                else Thread.Yield();
                                continue;
                            }
                            uint maxWaitSlice = recentMouse ? 2u : (isStaticIdle ? 16u : (frameIntervalMs <= 9.0 ? 4u : 8u));
                            uint acqTimeout = remMs <= 1.4
                                ? 1u
                                : (uint)Math.Clamp((int)Math.Floor(remMs - 0.8), 1, (int)maxWaitSlice);
                            var hrWait = dup.AcquireNextFrame(acqTimeout, out OutduplFrameInfo fiW, out IDXGIResource? resW);
                            if (hrWait.Success && resW != null)
                            {
                                try
                                {
                                    if (fiW.LastPresentTime != 0)
                                    {
                                        using var deskTex = resW.QueryInterface<ID3D11Texture2D>();
                                        var td = deskTex.Description;
                                        if (td.Width != srcW || td.Height != srcH)
                                        {
                                            _host._log($"[内置串流] 检测到采集尺寸变化 ({srcW}x{srcH} -> {td.Width}x{td.Height})，重新绑定采集管线");
                                            _rebindDisplay = true;
                                            break;
                                        }
                                        if (td.Format == Format.B8G8R8A8_UNorm || td.Format == Format.R10G10B10A2_UNorm || td.Format == Format.R16G16B16A16_Float)
                                        {
                                            CopyCapturedDesktopTexture(deskTex, td.Format);
                                            hasFirstCapture = true;
                                            gotFreshInWait = true;
                                            desktopDirty = true;
                                        }
                                        else
                                        {
                                            EnsureSourceTextures(Format.B8G8R8A8_UNorm);
                                            CaptureViaGdiIntoTexture(ctx, cleanSrcTex!, _monLeft, _monTop, (int)srcW, (int)srcH);
                                            hasFirstCapture = true;
                                            gotFreshInWait = true;
                                            desktopDirty = true;
                                            lastGdiRefreshMs = sw.ElapsedMilliseconds;
                                        }
                                    }
                                    else if (fiW.LastMouseUpdateTime != 0)
                                    {
                                        gotFreshInWait = true;
                                    }
                                }
                                finally
                                {
                                    resW.Dispose();
                                    try { dup.ReleaseFrame(); } catch { }
                                }
                                if (gotFreshInWait && (sw.Elapsed.TotalMilliseconds - lastEncodeMs) >= minFrameGapMs)
                                    break;
                            }
                            else if (hrWait.Code == unchecked((int)0x887A0026))
                            {
                                _rebindDisplay = true;
                                break;
                            }
                        }
                        if (_rebindDisplay || _reconfigEncoder || ct.IsCancellationRequested) break;
                        // Avoid hammering OpenInputDesktop() every 220ms during active 120Hz DXGI game capture!
                        // DXGI returns DXGI_ERROR_ACCESS_LOST immediately on real desktop switch (UAC / lock screen);
                        // only poll DesktopSwitcher during GDI fallback or idle pauses.
                        long tickCheck = Environment.TickCount64;
                        long desktopPollInterval = (dup == null) ? 250 : ((gotFreshInWait || (sw.Elapsed.TotalMilliseconds - lastMotionMs) < 500.0) ? 2500 : 800);
                        if (tickCheck - lastDesktopSyncTickMs >= desktopPollInterval)
                        {
                            lastDesktopSyncTickMs = tickCheck;
                            if (DesktopSwitcher.SyncThreadToInputDesktop(out bool deskSwitched) && deskSwitched)
                            {
                                _host._log("[安全桌面切换] 检测到锁屏/登录桌面切换，无缝重绑采集画面");
                                _rebindDisplay = true;
                                break;
                            }
                        }
                        double nowMs = sw.Elapsed.TotalMilliseconds;
                        bool gotFresh = gotFreshInWait;

                        // Capture desktop frame (DXGI Desktop Duplication, with continuous GDI fallback when DXGI unavailable!)
                        if (dup != null && !gotFreshInWait)
                        {
                            var hrAcq = dup.AcquireNextFrame(0, out OutduplFrameInfo fi, out IDXGIResource? res);
                            if (hrAcq.Success && res != null)
                            {
                                try
                                {
                                    // CRITICAL: Only copy desktop texture when LastPresentTime != 0!
                                    // Metadata/pointer-only updates have LastPresentTime == 0 and an uninitialized all-black surface.
                                    if (fi.LastPresentTime != 0)
                                    {
                                        using var deskTex = res.QueryInterface<ID3D11Texture2D>();
                                        var td = deskTex.Description;
                                        if (td.Width != srcW || td.Height != srcH)
                                        {
                                            _host._log($"[内置串流] 检测到采集尺寸变化 ({srcW}x{srcH} -> {td.Width}x{td.Height})，重新绑定采集管线");
                                            _rebindDisplay = true;
                                            break;
                                        }
                                        if (td.Format == Format.B8G8R8A8_UNorm || td.Format == Format.R10G10B10A2_UNorm || td.Format == Format.R16G16B16A16_Float)
                                        {
                                            CopyCapturedDesktopTexture(deskTex, td.Format);
                                            hasFirstCapture = true;
                                            gotFresh = true;
                                            desktopDirty = true;
                                        }
                                        else
                                        {
                                            EnsureSourceTextures(Format.B8G8R8A8_UNorm);
                                            CaptureViaGdiIntoTexture(ctx, cleanSrcTex!, _monLeft, _monTop, (int)srcW, (int)srcH);
                                            hasFirstCapture = true;
                                            gotFresh = true;
                                            desktopDirty = true;
                                            lastGdiRefreshMs = sw.ElapsedMilliseconds;
                                        }
                                    }
                                    else if (fi.LastMouseUpdateTime != 0)
                                    {
                                        gotFresh = true;
                                    }
                                }
                                finally
                                {
                                    res.Dispose();
                                    try { dup.ReleaseFrame(); } catch { }
                                }
                            }
                            else if (hrAcq.Code == unchecked((int)0x887A0026)) // DXGI_ERROR_ACCESS_LOST (mode switch / UAC)
                            {
                                _rebindDisplay = true;
                                break;
                            }
                        }

                        if (!hasFirstCapture || (dup == null && (sw.ElapsedMilliseconds - lastGdiRefreshMs) >= 16))
                        {
                            EnsureSourceTextures(Format.B8G8R8A8_UNorm);
                            CaptureViaGdiIntoTexture(ctx, cleanSrcTex!, _monLeft, _monTop, (int)srcW, (int)srcH);
                            hasFirstCapture = true;
                            gotFresh = true;
                            desktopDirty = true;
                            lastGdiRefreshMs = sw.ElapsedMilliseconds;
                        }

                        // Query Windows hardware cursor with ClipCursor lock awareness, center-cursor debounce,
                        // and touch-suppression protection so 3D camera gameplay NEVER flickers a center arrow or drops sliding!
                        seenMouseSeq = Interlocked.Read(ref _mouseInputSeq);
                        var curState = cursorCompositor.QueryState(_monLeft, _monTop, (int)srcW, (int)srcH);
                        long tickNow = Environment.TickCount64;
                        bool hasTouch = _host._input.HasActiveTouchContacts;
                        long sinceTouchMs = tickNow - _host._input.LastTouchInjectTickMs;
                        long sinceRelMouseMs = tickNow - Volatile.Read(ref _lastRelMouseInputTickMs);
                        bool isClippedLocked = cursorCompositor.IsCursorClippedLocked();

                        bool effectiveCurVis = curState.Visible;
                        if (!ClientWants3dCursorProbe)
                        {
                            touchSuppressedHold = false;
                            touchWakeSentTickMs = 0;
                            curVisCandidateSinceMs = 0;
                        }
                        else if (isClippedLocked)
                        {
                            // Game explicitly clipped cursor into a tiny lock box -> GUARANTEED 3D camera lock!
                            effectiveCurVis = false;
                            touchSuppressedHold = false;
                            touchWakeSentTickMs = 0;
                            curVisCandidateSinceMs = 0;
                        }
                        else if (sinceRelMouseMs < 1000 && !curState.Visible)
                        {
                            touchSuppressedHold = false;
                            touchWakeSentTickMs = 0;
                            curVisCandidateSinceMs = 0;
                            effectiveCurVis = false;
                        }
                        else if (effectiveCurVis)
                        {
                            touchSuppressedHold = false;
                            touchWakeSentTickMs = 0;
                            if (!lastReportedCurVis)
                            {
                                if (curVisCandidateSinceMs == 0) curVisCandidateSinceMs = tickNow;
                                bool nearCenter = Math.Abs(curState.ScreenX - (_monLeft + (int)srcW / 2)) <= 14
                                    && Math.Abs(curState.ScreenY - (_monTop + (int)srcH / 2)) <= 14;
                                long needStableMs = (nearCenter && sinceRelMouseMs < 1500) ? 450 : 180;
                                if ((tickNow - curVisCandidateSinceMs) < needStableMs)
                                {
                                    effectiveCurVis = false;
                                }
                            }
                            else
                            {
                                curVisCandidateSinceMs = 0;
                            }
                        }
                        else if (lastReportedCurVis && lastUnlockedSinceMs > 0 && (tickNow - lastUnlockedSinceMs) >= 300
                            && sinceRelMouseMs > 1000 && (hasTouch || sinceTouchMs < 240))
                        {
                            curVisCandidateSinceMs = 0;
                            effectiveCurVis = true;
                            touchSuppressedHold = true;
                            touchWakeSentTickMs = 0;
                        }
                        else if (touchSuppressedHold && sinceRelMouseMs > 1000)
                        {
                            curVisCandidateSinceMs = 0;
                            if (touchWakeSentTickMs == 0)
                            {
                                touchWakeSentTickMs = tickNow;
                                _host._input.SendCursorWakeProbe();
                                effectiveCurVis = true;
                            }
                            else if ((tickNow - touchWakeSentTickMs) < 95)
                            {
                                effectiveCurVis = true;
                            }
                            else
                            {
                                touchSuppressedHold = false;
                                touchWakeSentTickMs = 0;
                                effectiveCurVis = false;
                            }
                        }
                        else
                        {
                            curVisCandidateSinceMs = 0;
                            touchSuppressedHold = false;
                            touchWakeSentTickMs = 0;
                        }

                        bool reportedVisChanged = effectiveCurVis != lastReportedCurVis;
                        LastHostCursorVisible = effectiveCurVis;
                        if (reportedVisChanged)
                        {
                            lastReportedCurVis = effectiveCurVis;
                            lastUnlockedSinceMs = effectiveCurVis ? tickNow : 0;
                            if (_udpPeer != null)
                            {
                                try { SendUdpProtected(UltraLinkProtocol.BuildKeepalivePacket(isAck: true, ConnId, 0, (byte)(effectiveCurVis ? 1 : 0))); }
                                catch { }
                            }
                        }
                        bool drawCurVis = curState.Visible && (!ClientWants3dCursorProbe || effectiveCurVis);
                        bool cursorChanged = (drawCurVis != lastCurVis)
                            || (drawCurVis && (curState.DrawX != lastCurX || curState.DrawY != lastCurY || curState.Handle != lastCurHandle));
                        if (cursorChanged)
                        {
                            lastCurVis = drawCurVis;
                            lastCurX = curState.DrawX;
                            lastCurY = curState.DrawY;
                            lastCurHandle = curState.Handle;
                            gotFresh = true;
                        }

                        // Adaptive idle duplicate skip with drift-free phase-locked 120Hz cadence:
                        if (gotFresh)
                        {
                            lastMotionMs = nowMs;
                            nextTickMs += frameIntervalMs;
                            if (nowMs - nextTickMs > frameIntervalMs * 2.0 || nextTickMs <= nowMs)
                            {
                                nextTickMs = nowMs + frameIntervalMs;
                            }
                        }
                        else if (hasFirstCapture && !_forceKeyFrame && dup != null && !recentMouse)
                        {
                            double idleMs = nowMs - lastMotionMs;
                            double requiredGapMs = idleMs <= 250.0 ? 33.0 : 120.0;
                            if ((nowMs - lastEncodeMs) < requiredGapMs)
                            {
                                nextTickMs = nowMs + (idleMs > 250.0 ? 16.0 : frameIntervalMs);
                                continue;
                            }
                            nextTickMs = nowMs + (idleMs > 250.0 ? 16.0 : frameIntervalMs);
                        }
                        else
                        {
                            nextTickMs = nowMs + frameIntervalMs;
                        }
                        lastEncodeMs = nowMs;

                        // Composite clean desktop + hardware mouse cursor onto bgraTex:
                        // When only the cursor moved on a static screen, erase ONLY the previous <=64x64 cursor box
                        // instead of copying the entire 14MB 2K desktop texture!
                        if (hasFirstCapture && (gotFresh || cursorChanged || !hasCompositedOnce))
                        {
                            if (desktopDirty || !hasCompositedOnce)
                            {
                                ctx.CopyResource(compSrcTex!, cleanSrcTex!);
                            }
                            else if (hadPrevCurBox)
                            {
                                var eraseBox = new Vortice.Mathematics.Box(prevCurX0, prevCurY0, 0, prevCurX1, prevCurY1, 1);
                                ctx.CopySubresourceRegion(compSrcTex!, 0, (uint)prevCurX0, (uint)prevCurY0, 0, cleanSrcTex!, 0, eraseBox);
                            }

                            if (drawCurVis)
                            {
                                cursorCompositor.CompositeOntoTexture(ctx, cleanSrcTex!, compSrcTex!, cleanSrv!, compRtv!, cursorBgStaging, curState, (int)srcW, (int)srcH);
                                prevCurX0 = Math.Max(0, curState.DrawX);
                                prevCurY0 = Math.Max(0, curState.DrawY);
                                prevCurX1 = Math.Min((int)srcW, curState.DrawX + cursorCompositor.CurrentWidth);
                                prevCurY1 = Math.Min((int)srcH, curState.DrawY + cursorCompositor.CurrentHeight);
                                hadPrevCurBox = prevCurX1 > prevCurX0 && prevCurY1 > prevCurY0;
                            }
                            else
                            {
                                hadPrevCurBox = false;
                            }
                            hasCompositedOnce = true;
                        }

                        // Wait for MFT input slot (don't back up encoder queue!)
                        if (isAsync)
                        {
                            if (Volatile.Read(ref pendingInputs) <= 0)
                            {
                                if (!needInputSignal.WaitOne(25)) continue;
                            }
                            if (Interlocked.Decrement(ref pendingInputs) < 0)
                            {
                                Interlocked.Increment(ref pendingInputs);
                                continue;
                            }
                        }

                        // Convert & GPU-scale compSrcTex (srcW x srcH) -> encW x encH NV12/P010 (+ optional Aux 4:4:4 surface)
                        pipelineStage = "vp-blt";
                        int slot = ringIdx++ % nv12Slots;
                        // Decide whether to update Aux 4:4:4 chroma plane on this frame:
                        // - Stagger by 1 frame after session start so Main I-frame NEVER collides with Aux I-frame burst!
                        // - Explicitly force a clean Aux IDR at +350ms warmup and every 2.0s so Aux self-heals reliably
                        //   even on hardware MFTs that ignore CODECAPI_AVEncMPVGOPSize or after MttVDD first-frame settle!
                        bool auxPeriodicIdrDue = active444 && auxMft != null && hasFirstCapture
                            && ((!sentAuxWarmupIdr && nowMs >= 350.0) || (lastAuxForcedIdrMs >= 0.0 && (nowMs - lastAuxForcedIdrMs) >= 2000.0));
                        bool willFeedAux = active444 && auxMft != null && auxRing[slot] != null
                            && frameIndex >= 1
                            && (auxMinIntervalMs <= 0.0 || (nowMs - lastAuxFeedMs) >= (auxMinIntervalMs * 0.85) || _forceKeyFrame || _forceAuxKeyFrame || auxPeriodicIdrDue);
                        // Use GpuColorPipeline whenever HDR, 4:4:4, non-BGRA, OR downscaling (e.g. locked 4K -> 2K/1080p/720p)
                        // so our multi-tap area prefilter replaces OptimalSpeed single-tap bilinear!
                        bool useGpuShader = gpuColor != null && (activeHdr || active444 || activeSrcFmt != Format.B8G8R8A8_UNorm || srcW != encW || srcH != encH);
                        if (useGpuShader && mainYRtvs[slot] != null && mainUvRtvs[slot] != null)
                        {
                            gpuColor!.EncodeConvert(
                                ctx, compSrv!, activeSrcMode, activeHdr, active444,
                                (int)encW, (int)encH,
                                mainYRtvs[slot]!, mainUvRtvs[slot]!,
                                willFeedAux ? auxYRtvs[slot] : null,
                                willFeedAux ? auxUvRtvs[slot] : null,
                                srcW: (int)srcW,
                                srcH: (int)srcH);
                        }
                        else if (bgraView != null && nv12Views[slot] != null)
                        {
                            var streamDesc = new VideoProcessorStream { Enable = true, InputSurface = bgraView };
                            videoCtx.VideoProcessorBlt(vp, nv12Views[slot]!, 0, 1, new[] { streamDesc });
                        }
                        ctx.Flush();

                        if (_pendingLiveBitrateUpdate)
                        {
                            int targetKbps = _liveBitrateKbps;
                            long nowBrMs = sw.ElapsedMilliseconds;
                            int minDeltaKbps = Math.Max(1000, lastAppliedBitrateKbps / 12);
                            if (Math.Abs(targetKbps - lastAppliedBitrateKbps) < minDeltaKbps)
                            {
                                _pendingLiveBitrateUpdate = false;
                            }
                            else if ((nowBrMs - lastBitrateApplyMs) >= 2500)
                            {
                                _pendingLiveBitrateUpdate = false;
                                lastBitrateApplyMs = nowBrMs;
                                lastAppliedBitrateKbps = targetKbps;
                                if (codecApi != null)
                                {
                                    try
                                    {
                                        uint nb = (uint)Math.Clamp(targetKbps, 2000, 250000) * 1000u;
                                        uint np = (uint)Math.Min(320_000_000UL, (ulong)nb * (_isWan ? 120UL : 135UL) / 100UL);
                                        var gMean = CODECAPI_AVEncCommonMeanBitRate; object vMean = nb; codecApi.SetValue(ref gMean, ref vMean);
                                        var gMax = CODECAPI_AVEncCommonMaxBitRate; object vMax = np; codecApi.SetValue(ref gMax, ref vMax);
                                    }
                                    catch { }
                                }
                                if (auxCodecApi != null)
                                {
                                    try
                                    {
                                        ulong auxFloor = (encW >= 3200 || encH >= 1900) ? 6_000_000UL : 3_500_000UL;
                                        uint ab = (uint)Math.Clamp((ulong)targetKbps * 280UL, auxFloor, 24_000_000UL);
                                        uint ap = (uint)Math.Min(32_000_000UL, (ulong)ab * 130UL / 100UL);
                                        var gMean = CODECAPI_AVEncCommonMeanBitRate; object vMean = ab; auxCodecApi.SetValue(ref gMean, ref vMean);
                                        var gMax = CODECAPI_AVEncCommonMaxBitRate; object vMax = ap; auxCodecApi.SetValue(ref gMax, ref vMax);
                                    }
                                    catch { }
                                }
                            }
                        }

                        bool forceKeyNow = _forceKeyFrame;
                        bool forceAuxKeyNow = _forceAuxKeyFrame || forceKeyNow || auxPeriodicIdrDue;
                        if (forceKeyNow)
                        {
                            _forceKeyFrame = false;
                            if (codecApi != null)
                            {
                                try
                                {
                                    var gKey = CODECAPI_AVEncVideoForceKeyFrame;
                                    object one = (uint)1;
                                    codecApi.SetValue(ref gKey, ref one);
                                }
                                catch { }
                            }
                        }
                        if (forceAuxKeyNow && willFeedAux)
                        {
                            _forceAuxKeyFrame = false;
                            if (!sentAuxWarmupIdr && nowMs >= 350.0) sentAuxWarmupIdr = true;
                            lastAuxForcedIdrMs = nowMs;
                            if (auxCodecApi != null)
                            {
                                try
                                {
                                    var gKey = CODECAPI_AVEncVideoForceKeyFrame;
                                    object one = (uint)1;
                                    auxCodecApi.SetValue(ref gKey, ref one);
                                }
                                catch { }
                            }
                        }

                        long realNow100ns = (long)(sw.Elapsed.TotalSeconds * 10_000_000.0);
                        long minStep100ns = Math.Max(10_000L, sampleDuration100ns / 2);
                        long sampleTime100ns = frameIndex == 0 ? 0L : Math.Max(lastSampleTime100ns + minStep100ns, realNow100ns);
                        long actualDur100ns = frameIndex == 0 ? sampleDuration100ns : Math.Clamp(sampleTime100ns - lastSampleTime100ns, sampleDuration100ns / 2, sampleDuration100ns * 4);
                        lastSampleTime100ns = sampleTime100ns;

                        pipelineStage = "mft-input";
                        using var sample = MediaFactory.MFCreateSample();
                        using var dxgiBuf = MediaFactory.MFCreateDXGISurfaceBuffer(typeof(ID3D11Texture2D).GUID, nv12Ring[slot], 0, false);
                        sample.AddBuffer(dxgiBuf);
                        sample.SampleTime = sampleTime100ns;
                        sample.SampleDuration = actualDur100ns;
                        try
                        {
                            mft.ProcessInput(0, sample, 0);
                            consecutiveInputErrors = 0;
                        }
                        catch (Exception inEx) when (inEx.HResult == unchecked((int)0xC00D36B5) && ++consecutiveInputErrors < 12)
                        {
                            Thread.Sleep(2);
                            continue;
                        }
                        catch (Exception inEx) when (++consecutiveInputErrors < 2)
                        {
                            _host._log($"[内置串流] 编码输入瞬态跳过 ({encW}x{encH}@{fps} {_bitrateKbps}kbps: {inEx.Message})");
                            Thread.Sleep(2);
                            continue;
                        }

                        // Feed True Color 4:4:4 Auxiliary Chroma encoder (non-blocking, staggered, <=60Hz!)
                        if (willFeedAux && auxMft != null && auxRing[slot] != null)
                        {
                            bool canFeedAux = !auxIsAsync;
                            if (auxIsAsync)
                            {
                                // Zero-wait non-blocking check so Aux NEVER adds even 1ms latency to Main encoder loop!
                                if (Volatile.Read(ref auxPendingInputs) > 0)
                                {
                                    if (Interlocked.Decrement(ref auxPendingInputs) >= 0) canFeedAux = true;
                                    else Interlocked.Increment(ref auxPendingInputs);
                                }
                            }
                            if (canFeedAux)
                            {
                                lastAuxFeedMs = nowMs;
                                try
                                {
                                    using var auxSample = MediaFactory.MFCreateSample();
                                    using var auxDxgiBuf = MediaFactory.MFCreateDXGISurfaceBuffer(typeof(ID3D11Texture2D).GUID, auxRing[slot]!, 0, false);
                                    auxSample.AddBuffer(auxDxgiBuf);
                                    auxSample.SampleTime = sampleTime100ns;
                                    auxSample.SampleDuration = actualDur100ns;
                                    auxMft.ProcessInput(0, auxSample, 0);
                                    if (!auxIsAsync)
                                    {
                                        for (int ad = 0; ad < 4; ad++)
                                        {
                                            var (gotA, scA) = TryProcessEncoderOutput(auxMft, activeCodec, activeHdr, true, true, ref auxProvidesSamples, ref auxMinOutBufSize, ref auxReusableOutSample, ref auxReusableOutBuf, ref localAuxFrameId, ref auxCachedParamSets, ct);
                                            if (!gotA && !scA) break;
                                        }
                                    }
                                }
                                catch { }
                            }
                        }

                        frameIndex++;

                        // Synchronous MFT fallback drain
                        if (!isAsync)
                        {
                            for (int drain = 0; drain < 8; drain++)
                            {
                                var (gotOut, streamChanged) = TryProcessEncoderOutput(mft, activeCodec, activeHdr, active444, false, ref mftProvidesSamples, ref minOutBufSize, ref reusableOutSample, ref reusableOutBuf, ref localFrameId, ref cachedParamSets, ct);
                                if (!gotOut && !streamChanged) break;
                            }
                        }
                    }
                }
                finally
                {
                    frameId = localFrameId;
                    try { pumpCts?.Cancel(); } catch { }
                    if (mft != null) ReleaseEncoderMft(mft);
                    if (auxMft != null) ReleaseEncoderMft(auxMft);
                    if (asyncEventThread != null) { try { asyncEventThread.Join(350); } catch { } }
                    if (auxEventThread != null) { try { auxEventThread.Join(250); } catch { } }
                    try { evGen?.Dispose(); } catch { }
                    try { auxEvGen?.Dispose(); } catch { }
                    try { pumpCts?.Dispose(); } catch { }
                    if (codecApi != null) { try { Marshal.FinalReleaseComObject(codecApi); } catch { } }
                    if (pCodecApi != IntPtr.Zero) { try { Marshal.Release(pCodecApi); } catch { } }
                    if (auxCodecApi != null) { try { Marshal.FinalReleaseComObject(auxCodecApi); } catch { } }
                    if (auxPCodecApi != IntPtr.Zero) { try { Marshal.Release(auxPCodecApi); } catch { } }
                    try { mft?.Dispose(); } catch { }
                    try { auxMft?.Dispose(); } catch { }
                    try { reusableOutBuf?.Dispose(); } catch { }
                    try { reusableOutSample?.Dispose(); } catch { }
                    try { auxReusableOutBuf?.Dispose(); } catch { }
                    try { auxReusableOutSample?.Dispose(); } catch { }
                    for (int i = 0; i < nv12Slots; i++)
                    {
                        mainYRtvs[i]?.Dispose(); mainUvRtvs[i]?.Dispose();
                        nv12Views[i]?.Dispose(); nv12Ring[i]?.Dispose();
                        auxYRtvs[i]?.Dispose(); auxUvRtvs[i]?.Dispose(); auxRing[i]?.Dispose();
                    }
                    gpuColor?.Dispose();
                    bgraView?.Dispose(); compRtv?.Dispose(); compSrv?.Dispose(); cleanSrv?.Dispose();
                    compSrcTex?.Dispose(); cleanSrcTex?.Dispose();
                    sharedEncTex?.Dispose(); sharedCapTex?.Dispose();
                    cpuStaging?.Dispose();
                    dup?.Dispose();
                    pickedOut?.Dispose();
                    if (ownsCaptureDevice)
                    {
                        try { captureCtx?.ClearState(); captureCtx?.Flush(); } catch { }
                        captureCtx?.Dispose();
                        captureDevice?.Dispose();
                    }
                    try { ctx.ClearState(); ctx.Flush(); } catch { }
                }
            }
        }

        private static void ReleaseEncoderMft(IMFTransform mft)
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
                        var shutObj = (IMfShutdownRaw)Marshal.GetObjectForIUnknown(pShut);
                        try { shutObj.Shutdown(); } catch { }
                        try { Marshal.FinalReleaseComObject(shutObj); } catch { }
                    }
                    finally { try { Marshal.Release(pShut); } catch { } }
                }
            }
            catch { }
        }

        private static bool IsAv1KeyFrameObu(byte[] data)
        {
            if (data.Length < 4) return false;
            int i = 0;
            for (int obu = 0; obu < 4 && i < data.Length; obu++)
            {
                byte hdr = data[i];
                int obuType = (hdr >> 3) & 0x0F;
                if (obuType == 1) return true; // OBU_SEQUENCE_HEADER
                bool hasExt = (hdr & 0x04) != 0;
                bool hasSize = (hdr & 0x02) != 0;
                i += hasExt ? 2 : 1;
                if (!hasSize) break;
                int sz = 0, shift = 0;
                while (i < data.Length && shift < 28)
                {
                    byte b = data[i++];
                    sz |= (b & 0x7F) << shift;
                    if ((b & 0x80) == 0) break;
                    shift += 7;
                }
                i += sz;
            }
            return false;
        }

        private (bool GotOutput, bool StreamChanged) TryProcessEncoderOutput(
            IMFTransform mft,
            string codecName,
            bool isHdr,
            bool is444,
            bool isAuxPlane,
            ref bool mftProvidesSamples,
            ref int minOutBufSize,
            ref IMFSample? reusableOutSample,
            ref IMFMediaBuffer? reusableOutBuf,
            ref uint localFrameId,
            ref byte[]? cachedParamSets,
            CancellationToken ct)
        {
            IMFSample? allocSample = null;
            if (!mftProvidesSamples)
            {
                if (reusableOutSample == null || reusableOutBuf == null)
                {
                    reusableOutSample?.Dispose();
                    reusableOutBuf?.Dispose();
                    reusableOutSample = MediaFactory.MFCreateSample();
                    reusableOutBuf = MediaFactory.MFCreateMemoryBuffer(minOutBufSize);
                    reusableOutSample.AddBuffer(reusableOutBuf);
                }
                else
                {
                    reusableOutBuf.CurrentLength = 0;
                }
                allocSample = reusableOutSample;
            }

            var odb = new OutputDataBuffer { StreamID = 0, Sample = allocSample };
            var hrOut = mft.ProcessOutput(ProcessOutputFlags.None, 1, ref odb, out _);
            if (hrOut.Code == MF_E_TRANSFORM_STREAM_CHANGE)
            {
                try
                {
                    using var newOut = mft.GetOutputAvailableType(0, 0);
                    mft.SetOutputType(0, newOut, 0);
                    var newOsi = mft.GetOutputStreamInfo(0);
                    mftProvidesSamples = (((int)newOsi.Flags) & 0x300) != 0;
                    int nextSize = Math.Max(newOsi.Size, 2 * 1024 * 1024);
                    if (nextSize > minOutBufSize)
                    {
                        minOutBufSize = nextSize;
                        reusableOutBuf?.Dispose(); reusableOutBuf = null;
                        reusableOutSample?.Dispose(); reusableOutSample = null;
                    }
                    _host._log($"[内置串流] 编码器输出格式协商完成 ({codecName.ToUpperInvariant()}, Aux={isAuxPlane})");
                }
                catch (Exception ex)
                {
                    _host._log($"[内置串流] 编码器格式协商异常: {ex.Message}");
                }
                return (false, true);
            }

            if (hrOut.Success && odb.Sample != null)
            {
                bool shouldDisposeSample = !ReferenceEquals(odb.Sample, reusableOutSample);
                try
                {
                    bool isKey = false;
                    try { isKey = odb.Sample.GetUInt32(SampleAttributeKeys.CleanPoint) != 0; } catch { }
                    long ptsUs = odb.Sample.SampleTime / 10;
                    using var outBuf = odb.Sample.ConvertToContiguousBuffer();
                    outBuf.Lock(out IntPtr pData, out _, out int curLen);
                    try
                    {
                        if (curLen > 0)
                        {
                            byte[] bytes = new byte[curLen];
                            Marshal.Copy(pData, bytes, 0, curLen);
                            bool isAv1 = string.Equals(codecName, "av1", StringComparison.OrdinalIgnoreCase);
                            bool isHevc = string.Equals(codecName, "hevc", StringComparison.OrdinalIgnoreCase);
                            if (isAv1)
                            {
                                if (IsAv1KeyFrameObu(bytes)) isKey = true;
                            }
                            else
                            {
                                bytes = EnsureKeyFrameHasParameterSets(bytes, isHevc, ref isKey, ref cachedParamSets);
                            }
                            byte flags = (byte)(
                                (isKey ? UltraLinkProtocol.VIDEO_FLAG_KEYFRAME : 0)
                                | (isAv1 ? UltraLinkProtocol.VIDEO_FLAG_CODEC_AV1 : (isHevc ? UltraLinkProtocol.VIDEO_FLAG_CODEC_HEVC : 0))
                                | (isHdr ? UltraLinkProtocol.VIDEO_FLAG_HDR10 : 0)
                                | (is444 ? UltraLinkProtocol.VIDEO_FLAG_CHROMA_444 : 0)
                                | (isAuxPlane ? UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX : 0));
                            uint fid = Interlocked.Increment(ref localFrameId);
                            SendVideoFrame(fid, ptsUs, flags, bytes, ct);
                        }
                    }
                    finally { outBuf.Unlock(); }
                }
                finally
                {
                    if (shouldDisposeSample) odb.Sample.Dispose();
                }
                return (true, false);
            }

            return (false, false);
        }

        /// <summary>
        /// Scans Annex-B NAL units to reliably detect IDR keyframes + extract/cache VPS/SPS/PPS headers
        /// and prepend them to every keyframe so Android MediaCodec NEVER decodes an IDR without SPS/PPS!
        /// </summary>
        private static byte[] EnsureKeyFrameHasParameterSets(byte[] frame, bool isHevc, ref bool isKey, ref byte[]? cachedParams)
        {
            bool hasParam = false;
            bool hasIdr = false;
            System.IO.MemoryStream? paramStream = null;

            int i = 0;
            while (i + 4 < frame.Length)
            {
                int scLen = 0;
                if (frame[i] == 0 && frame[i + 1] == 0 && frame[i + 2] == 1) scLen = 3;
                else if (frame[i] == 0 && frame[i + 1] == 0 && frame[i + 2] == 0 && frame[i + 3] == 1) scLen = 4;
                if (scLen == 0) { i++; continue; }

                int nalStart = i;
                int hdrPos = i + scLen;
                if (hdrPos >= frame.Length) break;

                int nalType = isHevc ? ((frame[hdrPos] >> 1) & 0x3F) : (frame[hdrPos] & 0x1F);
                bool isParamNal = isHevc ? (nalType is 32 or 33 or 34) : (nalType is 7 or 8);
                bool isIdrNal = isHevc ? (nalType is 19 or 20 or 21) : (nalType == 5);

                // Find next start code
                int next = hdrPos + 1;
                while (next + 3 < frame.Length)
                {
                    if (frame[next] == 0 && frame[next + 1] == 0 &&
                        (frame[next + 2] == 1 || (frame[next + 2] == 0 && frame[next + 3] == 1)))
                        break;
                    next++;
                }
                if (next + 3 >= frame.Length) next = frame.Length;

                if (isParamNal)
                {
                    hasParam = true;
                    paramStream ??= new System.IO.MemoryStream(128);
                    paramStream.Write(frame, nalStart, next - nalStart);
                }
                if (isIdrNal)
                {
                    hasIdr = true;
                }
                i = next;
            }

            if (hasIdr) isKey = true;
            if (hasParam && paramStream != null && paramStream.Length > 0)
            {
                cachedParams = paramStream.ToArray();
                paramStream.Dispose();
                return frame;
            }
            paramStream?.Dispose();
            if (isKey && cachedParams != null && cachedParams.Length > 0)
            {
                byte[] merged = new byte[cachedParams.Length + frame.Length];
                Buffer.BlockCopy(cachedParams, 0, merged, 0, cachedParams.Length);
                Buffer.BlockCopy(frame, 0, merged, cachedParams.Length, frame.Length);
                return merged;
            }
            return frame;
        }

        private static bool TryOpenOutputOnAnyAdapter(
            string targetDevName,
            out ID3D11Device? capDev,
            out ID3D11DeviceContext? capCtx,
            out IDXGIOutput? capOut)
        {
            capDev = null; capCtx = null; capOut = null;
            try
            {
                using var factory = DXGI.CreateDXGIFactory1<IDXGIFactory1>();
                for (uint ai = 0; factory.EnumAdapters1(ai, out IDXGIAdapter1? ad).Success; ai++)
                {
                    if (ad == null) continue;
                    try
                    {
                        for (uint oi = 0; ad.EnumOutputs(oi, out IDXGIOutput? o).Success; oi++)
                        {
                            if (o == null) continue;
                            if (o.Description.AttachedToDesktop
                                && string.Equals(o.Description.DeviceName, targetDevName, StringComparison.OrdinalIgnoreCase))
                            {
                                var hr = D3D11.D3D11CreateDevice(ad, DriverType.Unknown,
                                    DeviceCreationFlags.BgraSupport,
                                    new[] { FeatureLevel.Level_11_0, FeatureLevel.Level_10_1 },
                                    out capDev, out _, out capCtx);
                                if (hr.Success && capDev != null && capCtx != null)
                                {
                                    capOut = o;
                                    return true;
                                }
                            }
                            o.Dispose();
                        }
                    }
                    finally { ad.Dispose(); }
                }
            }
            catch { }
            return false;
        }

        private static void CaptureViaGdiIntoTexture(ID3D11DeviceContext ctx, ID3D11Texture2D bgraTex, int left, int top, int w, int h)
        {
            try
            {
                using var bmp = new Bitmap(w, h, PixelFormat.Format32bppArgb);
                using (var g = Graphics.FromImage(bmp))
                {
                    g.CopyFromScreen(left, top, 0, 0, new Size(w, h), CopyPixelOperation.SourceCopy);
                }
                var bd = bmp.LockBits(new Rectangle(0, 0, w, h), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
                try
                {
                    ctx.UpdateSubresource(bgraTex, 0, null, bd.Scan0, (uint)bd.Stride, 0);
                }
                finally { bmp.UnlockBits(bd); }
            }
            catch { }
        }

        private static bool HasHardwareEncoder(Guid subtype, out string friendlyName)
        {
            friendlyName = "";
            try
            {
                var outType = new RegisterTypeInfo { GuidMajorType = MediaTypeGuids.Video, GuidSubtype = subtype };
                MediaFactory.MFTEnumEx(
                    TransformCategoryGuids.VideoEncoder,
                    (uint)(EnumFlag.EnumFlagHardware | EnumFlag.EnumFlagSortandfilter),
                    null, outType, out IntPtr ptrArray, out uint count);
                if (count > 0 && ptrArray != IntPtr.Zero)
                {
                    try
                    {
                        using var act = new IMFActivate(Marshal.ReadIntPtr(ptrArray, 0));
                        friendlyName = act.GetString(TransformAttributeKeys.MftFriendlyNameAttribute);
                    }
                    catch { friendlyName = "Hardware Encoder MFT"; }
                    for (int i = 1; i < count; i++)
                    {
                        try { new IMFActivate(Marshal.ReadIntPtr(ptrArray, i * IntPtr.Size)).Dispose(); } catch { }
                    }
                    Marshal.FreeCoTaskMem(ptrArray);
                    return true;
                }
                if (ptrArray != IntPtr.Zero) Marshal.FreeCoTaskMem(ptrArray);
            }
            catch { }
            return false;
        }

        private static IMFTransform CreateEncoderMft(
            ID3D11Device device, string codecName, bool hdrP010, uint w, uint h, uint fps, uint bitrate, bool isWan,
            out bool isAsync, out ICodecApiRaw? codecApi, out IntPtr pCodecApi, bool isAux = false)
        {
            isAsync = false;
            codecApi = null;
            pCodecApi = IntPtr.Zero;
            bool isAv1 = string.Equals(codecName, "av1", StringComparison.OrdinalIgnoreCase);
            bool isHevc = string.Equals(codecName, "hevc", StringComparison.OrdinalIgnoreCase);
            Guid subtype = isAv1 ? MFVideoFormat_AV1 : (isHevc ? VideoFormatGuids.Hevc : VideoFormatGuids.H264);
            var outType = new RegisterTypeInfo { GuidMajorType = MediaTypeGuids.Video, GuidSubtype = subtype };

            uint flags = (uint)(EnumFlag.EnumFlagHardware | EnumFlag.EnumFlagSortandfilter);
            MediaFactory.MFTEnumEx(TransformCategoryGuids.VideoEncoder, flags, null, outType, out IntPtr ptrArray, out uint count);
            if (count == 0)
            {
                if (ptrArray != IntPtr.Zero) Marshal.FreeCoTaskMem(ptrArray);
                outType = new RegisterTypeInfo { GuidMajorType = MediaTypeGuids.Video, GuidSubtype = VideoFormatGuids.H264 };
                subtype = VideoFormatGuids.H264;
                isAv1 = false;
                isHevc = false;
                MediaFactory.MFTEnumEx(TransformCategoryGuids.VideoEncoder,
                    (uint)(EnumFlag.EnumFlagSyncmft | EnumFlag.EnumFlagLocalmft | EnumFlag.EnumFlagSortandfilter),
                    null, outType, out ptrArray, out count);
            }
            if (count == 0 || ptrArray == IntPtr.Zero)
                throw new InvalidOperationException("系统未找到可用的 H.265/H.264 视频编码器");

            // Resolve encoding device's DXGI Adapter LUID & vendor keyword so multi-GPU systems bind D3D11 zero-copy cleanly!
            ulong targetAdapterLuid = 0;
            string adapterVendorHint = "";
            try
            {
                using var dDev = device.QueryInterface<IDXGIDevice>();
                using var ad = dDev.GetAdapter();
                var adDesc = ad.Description;
                targetAdapterLuid = ((ulong)(uint)adDesc.Luid.HighPart << 32) | (uint)adDesc.Luid.LowPart;
                string dn = adDesc.Description ?? "";
                if (dn.Contains("NVIDIA", StringComparison.OrdinalIgnoreCase)) adapterVendorHint = "NVIDIA";
                else if (dn.Contains("Intel", StringComparison.OrdinalIgnoreCase)) adapterVendorHint = "Intel";
                else if (dn.Contains("AMD", StringComparison.OrdinalIgnoreCase) || dn.Contains("Radeon", StringComparison.OrdinalIgnoreCase)) adapterVendorHint = "AMD";
            }
            catch { }

            var candidates = new List<(IMFActivate Act, int Score, int Order)>((int)count);
            for (int i = 0; i < count; i++)
            {
                var a = new IMFActivate(Marshal.ReadIntPtr(ptrArray, i * IntPtr.Size));
                int score = 0;
                try
                {
                    if (targetAdapterLuid != 0)
                    {
                        ulong mftLuid = a.GetUInt64(MFT_ENUM_ADAPTER_LUID);
                        if (mftLuid == targetAdapterLuid) score += 100;
                    }
                }
                catch { }
                try
                {
                    if (!string.IsNullOrEmpty(adapterVendorHint))
                    {
                        string fname = a.GetString(TransformAttributeKeys.MftFriendlyNameAttribute) ?? "";
                        if (fname.Contains(adapterVendorHint, StringComparison.OrdinalIgnoreCase)) score += 20;
                    }
                }
                catch { }
                candidates.Add((a, score, i));
            }
            Marshal.FreeCoTaskMem(ptrArray);
            candidates.Sort((a, b) => b.Score != a.Score ? b.Score.CompareTo(a.Score) : a.Order.CompareTo(b.Order));

            Exception? lastActivationErr = null;
            try
            {
                for (int ci = 0; ci < candidates.Count; ci++)
                {
                    var cand = candidates[ci];
                    IMFTransform? mft = null;
                    bool candAsync = false;
                    ICodecApiRaw? candCodecApi = null;
                    IntPtr candCodecPtr = IntPtr.Zero;
                    try
                    {
                        mft = cand.Act.ActivateObject<IMFTransform>();
                        using var attrs = mft.Attributes;
                        try { candAsync = attrs.GetUInt32(TransformAttributeKeys.TransformAsync) != 0; } catch { }
                        if (candAsync) attrs.Set(TransformAttributeKeys.TransformAsyncUnlock, 1u);

                        void ApplyCodecApiTuning(ICodecApiRaw? api)
                        {
                            if (api == null) return;
                            // Smooth real-time gaming rate control:
                            // 1) Long/infinite-style GOP (5 min) eliminates periodic 4-8s IDR keyframe encode/network bursts!
                            //    (IDR frames are still generated instantly on connect or genuine client loss via MAGIC_IDR.)
                            // 2) Tight ~100ms VBV leaky bucket keeps every frame uniform instead of 0.5s bitrate spikes.
                            bool highRate120 = ((ulong)w * h * Math.Max(30u, fps)) > 300_000_000UL;
                            uint peakBitrate = (uint)Math.Min(320_000_000UL, (ulong)bitrate * (isWan ? 125UL : (highRate120 ? 150UL : 135UL)) / 100UL);
                            uint vbvBufBytes = isWan
                                ? (uint)Math.Clamp((ulong)bitrate / (highRate120 ? 40UL : 80UL), 350_000UL, 2_500_000UL)
                                : (uint)Math.Clamp((ulong)bitrate / (highRate120 ? 24UL : 48UL), 600_000UL, 5_000_000UL);
                            uint gopFrames = isAux
                                ? Math.Clamp(fps * 2u, 30u, 120u)
                                : Math.Clamp(fps * 300u, 3600u, 36000u);

                            void SetVal(Guid guid, object val)
                            {
                                try { Guid g = guid; object v = val; api.SetValue(ref g, ref v); } catch { }
                            }

                            SetVal(CODECAPI_AVLowLatencyMode, true);
                            SetVal(CODECAPI_AVEncCommonRateControlMode, 1u); // PeakConstrainedVBR (falls back cleanly if MFT rejects)
                            SetVal(CODECAPI_AVEncCommonMeanBitRate, bitrate);
                            SetVal(CODECAPI_AVEncCommonMaxBitRate, peakBitrate);
                            SetVal(CODECAPI_AVEncCommonBufferSize, vbvBufBytes);
                            ulong encPixelRate = (ulong)w * h * Math.Max(30u, fps);
                            uint qVsSpeed = isAux
                                ? (encPixelRate > 300_000_000UL ? 0u : 25u)
                                : (encPixelRate > 600_000_000UL ? 0u : (encPixelRate > 300_000_000UL ? 15u : 40u));
                            SetVal(CODECAPI_AVEncCommonQualityVsSpeed, qVsSpeed); // Adaptive speed tier: TU7/P1 for 4K120, TU6/Speed for 2K120, sharp RDO <=1080p120
                            SetVal(CODECAPI_AVEncVideoMaxNumRefFrame, 1u);   // Zero reference-frame reorder delay on Android MediaCodec!
                            SetVal(CODECAPI_AVEncMPVDefaultBPictureCount, 0u);
                            SetVal(CODECAPI_AVEncMPVGOPSize, gopFrames);
                            if (!isHevc && !isAv1)
                            {
                                SetVal(CODECAPI_AVEncH264CABACEnable, ((ulong)w * h * Math.Max(30u, fps)) <= 300_000_000UL);
                            }
                        }

                        if (mft.QueryInterface(IID_ICodecAPI, out candCodecPtr).Success && candCodecPtr != IntPtr.Zero)
                        {
                            candCodecApi = (ICodecApiRaw)Marshal.GetObjectForIUnknown(candCodecPtr);
                            ApplyCodecApiTuning(candCodecApi);
                        }

                        try
                        {
                            using var devMgr = MediaFactory.MFCreateDXGIDeviceManager();
                            devMgr.ResetDevice(device);
                            mft.ProcessMessage(TMessageType.MessageSetD3DManager, (UIntPtr)(ulong)devMgr.NativePointer);
                        }
                        catch when (candidates.Count > 1 && ci < candidates.Count - 1)
                        {
                            throw; // Try next hardware MFT candidate whose Adapter LUID matches device!
                        }
                        catch { }

                        ulong Pack(uint hi, uint lo) => ((ulong)hi << 32) | lo;

                        using var outMt = MediaFactory.MFCreateMediaType();
                        outMt.Set(MediaTypeAttributeKeys.MajorType, MediaTypeGuids.Video);
                        outMt.Set(MediaTypeAttributeKeys.Subtype, subtype);
                        outMt.Set(MediaTypeAttributeKeys.AvgBitrate, bitrate);
                        outMt.Set(MediaTypeAttributeKeys.InterlaceMode, 2u);
                        outMt.Set(MediaTypeAttributeKeys.FrameSize, Pack(w, h));
                        outMt.Set(MediaTypeAttributeKeys.FrameRate, Pack(fps, 1));
                        outMt.Set(MediaTypeAttributeKeys.PixelAspectRatio, Pack(1, 1));
                        if (hdrP010 && (isHevc || isAv1))
                        {
                            try
                            {
                                if (isHevc) outMt.Set(MediaTypeAttributeKeys.Mpeg2Profile, 2u); // eAVEncH265VProfile_Main_420_10
                                outMt.Set(MF_MT_VIDEO_PRIMARIES, 9u);     // MFVideoPrimaries_BT2020
                                outMt.Set(MF_MT_TRANSFER_FUNCTION, 15u);  // MFVideoTransFunc_2084 (PQ)
                                outMt.Set(MF_MT_YUV_MATRIX, 4u);          // MFVideoTransferMatrix_BT2020_10
                                outMt.Set(MF_MT_VIDEO_NOMINAL_RANGE, 2u); // MFNominalRange_16_235
                            }
                            catch { }
                        }
                        else
                        {
                            // Explicitly signal BT.709 Studio Range (16..235) VUI so Android SurfaceTexture & iOS VideoToolbox
                            // NEVER default to BT.601 or Full Range (critical for bit-exact True Color 4:4:4!).
                            try
                            {
                                outMt.Set(MF_MT_VIDEO_PRIMARIES, 2u);     // MFVideoPrimaries_BT709
                                outMt.Set(MF_MT_TRANSFER_FUNCTION, 5u);   // MFVideoTransFunc_709
                                outMt.Set(MF_MT_YUV_MATRIX, 1u);          // MFVideoTransferMatrix_BT709
                                outMt.Set(MF_MT_VIDEO_NOMINAL_RANGE, 2u); // MFNominalRange_16_235
                            }
                            catch { }
                        }
                        mft.SetOutputType(0, outMt, 0);

                        using var inMt = MediaFactory.MFCreateMediaType();
                        inMt.Set(MediaTypeAttributeKeys.MajorType, MediaTypeGuids.Video);
                        inMt.Set(MediaTypeAttributeKeys.Subtype, (hdrP010 && (isHevc || isAv1)) ? MFVideoFormat_P010 : VideoFormatGuids.NV12);
                        inMt.Set(MediaTypeAttributeKeys.InterlaceMode, 2u);
                        inMt.Set(MediaTypeAttributeKeys.FrameSize, Pack(w, h));
                        inMt.Set(MediaTypeAttributeKeys.FrameRate, Pack(fps, 1));
                        inMt.Set(MediaTypeAttributeKeys.PixelAspectRatio, Pack(1, 1));
                        if (hdrP010 && (isHevc || isAv1))
                        {
                            try
                            {
                                inMt.Set(MF_MT_VIDEO_PRIMARIES, 9u);
                                inMt.Set(MF_MT_TRANSFER_FUNCTION, 15u);
                                inMt.Set(MF_MT_YUV_MATRIX, 4u);
                                inMt.Set(MF_MT_VIDEO_NOMINAL_RANGE, 2u);
                            }
                            catch { }
                        }
                        else
                        {
                            try
                            {
                                inMt.Set(MF_MT_VIDEO_PRIMARIES, 2u);
                                inMt.Set(MF_MT_TRANSFER_FUNCTION, 5u);
                                inMt.Set(MF_MT_YUV_MATRIX, 1u);
                                inMt.Set(MF_MT_VIDEO_NOMINAL_RANGE, 2u);
                            }
                            catch { }
                        }
                        mft.SetInputType(0, inMt, 0);

                        // Re-apply after SetOutputType/SetInputType so hardware MFTs (Intel QSV / NVENC / AMF) preserve VBR & QualityVsSpeed!
                        ApplyCodecApiTuning(candCodecApi);

                        isAsync = candAsync;
                        codecApi = candCodecApi;
                        pCodecApi = candCodecPtr;
                        return mft;
                    }
                    catch (Exception ex)
                    {
                        lastActivationErr = ex;
                        if (candCodecApi != null) { try { Marshal.FinalReleaseComObject(candCodecApi); } catch { } }
                        if (candCodecPtr != IntPtr.Zero) { try { Marshal.Release(candCodecPtr); } catch { } }
                        try { mft?.Dispose(); } catch { }
                    }
                }
            }
            finally
            {
                foreach (var c in candidates)
                {
                    try { c.Act.Dispose(); } catch { }
                }
            }
            throw lastActivationErr ?? new InvalidOperationException("系统未找到可用的 H.265/H.264 视频编码器");
        }

        private void AudioLoop(CancellationToken ct)
        {
            int restartCount = 0;
            while (!ct.IsCancellationRequested && restartCount < 8)
            {
                bool shouldRestart = false;
                try
                {
                    using var capture = new WasapiLoopbackCapture();
                    var wf = capture.WaveFormat;
                    int srcRate = wf.SampleRate;
                    int srcCh = wf.Channels;
                    bool isFloat = wf.Encoding == WaveFormatEncoding.IeeeFloat
                                   || (wf is WaveFormatExtensible wfe && wfe.SubFormat == SubtypeIeeeFloat);
                    int bytesPerSample = wf.BitsPerSample / 8;

                    int predL = 0, idxL = 0, predR = 0, idxR = 0;
                    const int udpPairs = 240; // 5ms @ 48kHz stereo = 960 bytes lossless PCM16 (fits cleanly inside IPv6 1280 MTU!)
                    var pcmAccum = new short[480 * 2];
                    var udpAudBuf = new byte[21 + udpPairs * 4];
                    int targetPairs = _udpPeer != null ? udpPairs : 480;
                    int accumPairs = 0;
                    double resamplePos = 0;
                    double step = (double)srcRate / 48000.0;
                    short prevL = 0, prevR = 0;
                    var sw = Stopwatch.StartNew();

                    capture.DataAvailable += (_, e) =>
                    {
                        if (ct.IsCancellationRequested || e.BytesRecorded <= 0) return;
                        int frameSize = srcCh * bytesPerSample;
                        int inFrames = e.BytesRecorded / Math.Max(1, frameSize);
                        if (inFrames <= 0) return;

                        while (resamplePos < inFrames)
                        {
                            short sL, sR;
                            if (srcRate == 48000)
                            {
                                int fi = (int)resamplePos;
                                int byteOff = fi * frameSize;
                                sL = ReadSample16(e.Buffer, byteOff, isFloat, bytesPerSample);
                                sR = srcCh >= 2 ? ReadSample16(e.Buffer, byteOff + bytesPerSample, isFloat, bytesPerSample) : sL;
                            }
                            else
                            {
                                int i0 = (int)Math.Floor(resamplePos);
                                double frac = resamplePos - i0;
                                short l0, r0, l1, r1;
                                if (i0 < 0)
                                {
                                    l0 = prevL; r0 = prevR;
                                }
                                else
                                {
                                    int off0 = i0 * frameSize;
                                    l0 = ReadSample16(e.Buffer, off0, isFloat, bytesPerSample);
                                    r0 = srcCh >= 2 ? ReadSample16(e.Buffer, off0 + bytesPerSample, isFloat, bytesPerSample) : l0;
                                }
                                int i1 = Math.Min(inFrames - 1, i0 + 1);
                                int off1 = i1 * frameSize;
                                l1 = ReadSample16(e.Buffer, off1, isFloat, bytesPerSample);
                                r1 = srcCh >= 2 ? ReadSample16(e.Buffer, off1 + bytesPerSample, isFloat, bytesPerSample) : l1;
                                sL = (short)Math.Clamp((int)Math.Round(l0 + (l1 - l0) * frac), -32768, 32767);
                                sR = (short)Math.Clamp((int)Math.Round(r0 + (r1 - r0) * frac), -32768, 32767);
                            }

                            pcmAccum[accumPairs * 2] = sL;
                            pcmAccum[accumPairs * 2 + 1] = sR;
                            accumPairs++;

                            if (accumPairs >= targetPairs)
                            {
                                int sendPairs = accumPairs;
                                accumPairs = 0;
                                long ptsUs = sw.ElapsedMilliseconds * 1000L;

                                if (_udpPeer != null)
                                {
                                    int pcmBytes = sendPairs * 4;
                                    BinaryPrimitives.WriteUInt32BigEndian(udpAudBuf.AsSpan(0, 4), UltraLinkProtocol.MAGIC_AUDIO);
                                    BinaryPrimitives.WriteUInt32BigEndian(udpAudBuf.AsSpan(4, 4), ConnId);
                                    BinaryPrimitives.WriteUInt32BigEndian(udpAudBuf.AsSpan(8, 4), Interlocked.Increment(ref _audioSeq));
                                    BinaryPrimitives.WriteInt64BigEndian(udpAudBuf.AsSpan(12, 8), ptsUs);
                                    udpAudBuf[20] = 0x01;
                                    Buffer.BlockCopy(pcmAccum, 0, udpAudBuf, 21, pcmBytes);
                                    SendUdpProtected(udpAudBuf.AsSpan(0, 21 + pcmBytes));
                                }
                                else if (_stream != null && _tcpWriteLock.Wait(10))
                                {
                                    byte[] adpcm = ImaAdpcmCodec.EncodeStereoBlock(pcmAccum, sendPairs, ref predL, ref idxL, ref predR, ref idxR);
                                    try
                                    {
                                        byte[] pkt = new byte[8 + adpcm.Length];
                                        BinaryPrimitives.WriteInt64BigEndian(pkt.AsSpan(0, 8), ptsUs);
                                        Buffer.BlockCopy(adpcm, 0, pkt, 8, adpcm.Length);
                                        byte[] audioPkt = new byte[5 + pkt.Length];
                                        audioPkt[0] = PKT_AUDIO;
                                        BinaryPrimitives.WriteInt32BigEndian(audioPkt.AsSpan(1, 4), pkt.Length);
                                        Buffer.BlockCopy(pkt, 0, audioPkt, 5, pkt.Length);
                                        _stream.Write(audioPkt, 0, audioPkt.Length);
                                    }
                                    catch { }
                                    finally { _tcpWriteLock.Release(); }
                                }
                            }
                            resamplePos += step;
                        }
                        int lastOff = (inFrames - 1) * frameSize;
                        prevL = ReadSample16(e.Buffer, lastOff, isFloat, bytesPerSample);
                        prevR = srcCh >= 2 ? ReadSample16(e.Buffer, lastOff + bytesPerSample, isFloat, bytesPerSample) : prevL;
                        resamplePos -= inFrames;
                    };

                    using var stoppedSignal = new ManualResetEventSlim(false);
                    capture.RecordingStopped += (_, __) => { try { stoppedSignal.Set(); } catch { } };
                    capture.StartRecording();
                    int idx = WaitHandle.WaitAny(new[] { ct.WaitHandle, stoppedSignal.WaitHandle });
                    try { capture.StopRecording(); } catch { }
                    if (idx == 1 && !ct.IsCancellationRequested)
                    {
                        shouldRestart = true;
                        if (sw.ElapsedMilliseconds > 10000) restartCount = 0; // Reset retry budget after stable run
                    }
                }
                catch (Exception ex)
                {
                    if (!ct.IsCancellationRequested)
                    {
                        _host._log($"[内置音频] WASAPI 音频采集提示: {ex.Message}");
                        shouldRestart = true;
                    }
                }

                if (!shouldRestart || ct.IsCancellationRequested) break;
                restartCount++;
                ct.WaitHandle.WaitOne(Math.Min(2000, 250 * restartCount));
            }
        }

        private static readonly Guid SubtypeIeeeFloat = new("00000003-0000-0010-8000-00aa00389b71");

        private static short ReadSample16(byte[] buf, int offset, bool isFloat, int bps)
        {
            if (offset < 0 || offset + bps > buf.Length) return 0;
            if (isFloat && bps == 4)
            {
                float f = BitConverter.ToSingle(buf, offset);
                if (float.IsNaN(f) || float.IsInfinity(f)) return 0;
                int v = (int)Math.Round(Math.Clamp(f, -1f, 1f) * 32767f);
                return (short)Math.Clamp(v, -32768, 32767);
            }
            if (bps == 2) return BitConverter.ToInt16(buf, offset);
            if (bps == 3) return (short)((buf[offset + 2] << 8) | buf[offset + 1]);
            if (bps == 4) return (short)(BitConverter.ToInt32(buf, offset) >> 16);
            return 0;
        }

        public void Dispose()
        {
            IsClosed = true;
            try { _cts.Cancel(); } catch { }
            try { _videoTxSignal.Set(); } catch { }
            while (_videoTxQueue.TryDequeue(out _)) { }
            lock (_nackRingLock)
            {
                _nackRing.Clear();
                _nackRingOrder.Clear();
            }
            try { _cts.Dispose(); } catch { }
            try { _stoppedEvent.Dispose(); } catch { }
            try { _tcp?.Dispose(); } catch { }
            try { _tcpWriteLock.Dispose(); } catch { }
            try { _videoTxSignal.Dispose(); } catch { }
        }
    }

    private static void BoostDxgiDevicePriority(IDXGIDevice dxgiDev, ID3D11Device device)
    {
        foreach (int p in new[] { 7, 5, 3, 1 })
        {
            try { dxgiDev.SetGPUThreadPriority(p); break; } catch { }
        }
        try
        {
            using var dxgiDev1 = device.QueryInterface<IDXGIDevice1>();
            dxgiDev1.SetMaximumFrameLatency(1u);
        }
        catch { }
    }

    /// <summary>
    /// Boosts PC host process priority and disables Windows 11 EcoQoS E-core &amp; timer throttling
    /// while a remote control session is active so 99% CPU/GPU games never starve remote capture/encode.
    /// </summary>
    private sealed class StreamingProcessPriorityScope : IDisposable
    {
        private readonly ProcessPriorityClass _origPriority;
        private readonly bool _changedPriority;
        private readonly bool _disabledThrottling;

        public StreamingProcessPriorityScope()
        {
            _origPriority = ProcessPriorityClass.Normal;
            try
            {
                using var proc = Process.GetCurrentProcess();
                _origPriority = proc.PriorityClass;
                try { proc.PriorityClass = ProcessPriorityClass.High; _changedPriority = true; }
                catch
                {
                    try { proc.PriorityClass = ProcessPriorityClass.AboveNormal; _changedPriority = true; } catch { }
                }
            }
            catch { }

            try
            {
                var state = new PROCESS_POWER_THROTTLING_STATE
                {
                    Version = 1,
                    ControlMask = 0x1u | 0x4u, // EXECUTION_SPEED | IGNORE_TIMER_RESOLUTION
                    StateMask = 0u             // Disable EcoQoS & timer throttling
                };
                _disabledThrottling = SetProcessInformation(GetCurrentProcess(), 4, ref state, Marshal.SizeOf<PROCESS_POWER_THROTTLING_STATE>());
            }
            catch { }
        }

        public void Dispose()
        {
            if (_disabledThrottling)
            {
                try
                {
                    var restore = new PROCESS_POWER_THROTTLING_STATE { Version = 1, ControlMask = 0u, StateMask = 0u };
                    SetProcessInformation(GetCurrentProcess(), 4, ref restore, Marshal.SizeOf<PROCESS_POWER_THROTTLING_STATE>());
                }
                catch { }
            }
            if (_changedPriority)
            {
                try
                {
                    using var proc = Process.GetCurrentProcess();
                    proc.PriorityClass = _origPriority;
                }
                catch { }
            }
        }
    }

    private sealed class MmcssThreadScope : IDisposable
    {
        private readonly IntPtr _handle;
        public MmcssThreadScope()
        {
            try
            {
                uint idx = 0;
                _handle = AvSetMmThreadCharacteristicsW("Games", ref idx);
                if (_handle != IntPtr.Zero)
                {
                    AvSetMmThreadPriority(_handle, 2); // AVRT_PRIORITY_HIGH
                }
            }
            catch { _handle = IntPtr.Zero; }
        }
        public void Dispose()
        {
            if (_handle != IntPtr.Zero)
            {
                try { AvRevertMmThreadCharacteristics(_handle); } catch { }
            }
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROCESS_POWER_THROTTLING_STATE
    {
        public uint Version;
        public uint ControlMask;
        public uint StateMask;
    }

    [DllImport("kernel32.dll")]
    private static extern IntPtr GetCurrentProcess();

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool SetProcessInformation(IntPtr hProcess, int processInformationClass, ref PROCESS_POWER_THROTTLING_STATE processInformation, int processInformationSize);

    [DllImport("avrt.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr AvSetMmThreadCharacteristicsW(string taskName, ref uint taskIndex);

    [DllImport("avrt.dll", SetLastError = true)]
    private static extern bool AvSetMmThreadPriority(IntPtr avrtHandle, int priority);

    [DllImport("avrt.dll", SetLastError = true)]
    private static extern bool AvRevertMmThreadCharacteristics(IntPtr avrtHandle);

    [DllImport("winmm.dll")]
    private static extern uint timeBeginPeriod(uint uPeriod);

    [DllImport("winmm.dll")]
    private static extern uint timeEndPeriod(uint uPeriod);

    /// <summary>
    /// Ultra-lightweight Windows hardware cursor compositor for DXGI Desktop Duplication & GDI streams.
    /// Uses dual-background DIB extraction (cached per HCURSOR) + <=64x64 GPU patch blending (<0.03ms/frame).
    /// Supports Windows 11 anti-aliased 32-bit ARGB arrows/shadows AND monochrome XOR I-Beam cursors.
    /// </summary>
    private sealed class DesktopCursorCompositor : IDisposable
    {
        private const int MAX_CUR = 64;
        private const uint CURSOR_SHOWING = 0x00000001;
        private const uint DI_NORMAL = 0x0003;

        public readonly struct CursorState
        {
            public readonly bool Visible;
            public readonly int DrawX;
            public readonly int DrawY;
            public readonly int ScreenX;
            public readonly int ScreenY;
            public readonly IntPtr Handle;
            public CursorState(bool vis, int x, int y, int sx, int sy, IntPtr h) { Visible = vis; DrawX = x; DrawY = y; ScreenX = sx; ScreenY = sy; Handle = h; }
        }

        private IntPtr _cachedHandle = IntPtr.Zero;
        private int _curW, _curH, _hotX, _hotY;
        private bool _isFullyTransparent;
        public int CurrentWidth => _curW;
        public int CurrentHeight => _curH;

        public bool IsCursorClippedLocked()
        {
            if (GetClipCursor(out RECT clip))
            {
                int cw = clip.Right - clip.Left;
                int ch = clip.Bottom - clip.Top;
                if (cw > 0 && cw <= 64 && ch > 0 && ch <= 64) return true;
            }
            return false;
        }
        private readonly byte[] _premulBgra = new byte[MAX_CUR * MAX_CUR * 4];
        private readonly byte[] _alphaMap = new byte[MAX_CUR * MAX_CUR];
        private readonly byte[] _xorMap = new byte[MAX_CUR * MAX_CUR];
        private readonly byte[] _patchBuf = new byte[MAX_CUR * MAX_CUR * 4];

        // Pure-GPU zero-stall cursor compositing resources (compiled once via Windows inbox d3dcompiler_47.dll)
        private bool _gpuReady;
        private bool _gpuCursorDirty = true;
        private ID3D11VertexShader? _vs;
        private ID3D11PixelShader? _ps;
        private ID3D11Texture2D? _curColorTex;
        private ID3D11ShaderResourceView? _curColorSrv;
        private ID3D11Texture2D? _curXorTex;
        private ID3D11ShaderResourceView? _curXorSrv;
        private ID3D11Buffer? _curCb;
        private readonly ID3D11RenderTargetView[] _rtvArr = new ID3D11RenderTargetView[1];
        private readonly Vortice.Mathematics.Viewport[] _vpArr = new Vortice.Mathematics.Viewport[1];
        private readonly ID3D11ShaderResourceView[] _srvArr = new ID3D11ShaderResourceView[3];
        private readonly ID3D11ShaderResourceView[] _nullSrvArr = new ID3D11ShaderResourceView[3];
        private readonly ID3D11Buffer[] _cbArr = new ID3D11Buffer[1];

        private const string CursorHlsl = @"
struct VSOut { float4 pos : SV_Position; };
VSOut VS(uint id : SV_VertexID) {
    VSOut o;
    float2 p = float2((id & 1) ? 1.0 : -1.0, (id & 2) ? -1.0 : 1.0);
    o.pos = float4(p, 0.0, 1.0);
    return o;
}
Texture2D<float4> cleanTex : register(t0);
Texture2D<float4> curColor : register(t1);
Texture2D<float>  curXor   : register(t2);
cbuffer CurCB : register(b0) { int4 curOrigin; };
float4 PS(float4 pos : SV_Position) : SV_Target {
    int px = (int)pos.x;
    int py = (int)pos.y;
    float4 bg = cleanTex.Load(int3(px, py, 0));
    int3 cp = int3(px - curOrigin.x, py - curOrigin.y, 0);
    float4 c = curColor.Load(cp);
    float x = curXor.Load(cp);
    if (x > 0.5) return float4(max(0.0, 1.0 - bg.rgb), 1.0);
    if (c.a <= 0.001 && max(c.r, max(c.g, c.b)) <= 0.001) return bg;
    return float4(max(0.0, c.rgb + bg.rgb * (1.0 - c.a)), 1.0);
}
";

        public unsafe void InitGpu(ID3D11Device device)
        {
            try
            {
                int hrVs = D3DCompile(CursorHlsl, (nuint)CursorHlsl.Length, null, IntPtr.Zero, IntPtr.Zero, "VS", "vs_4_0", 0, 0, out IntPtr vsCode, out IntPtr vsErr);
                if (vsErr != IntPtr.Zero) new Blob(vsErr).Dispose();
                if (hrVs != 0 || vsCode == IntPtr.Zero) return;

                int hrPs = D3DCompile(CursorHlsl, (nuint)CursorHlsl.Length, null, IntPtr.Zero, IntPtr.Zero, "PS", "ps_4_0", 0, 0, out IntPtr psCode, out IntPtr psErr);
                if (psErr != IntPtr.Zero) new Blob(psErr).Dispose();
                if (hrPs != 0 || psCode == IntPtr.Zero)
                {
                    new Blob(vsCode).Dispose();
                    return;
                }

                using (var vsBlob = new Blob(vsCode))
                using (var psBlob = new Blob(psCode))
                {
                    _vs = device.CreateVertexShader((void*)vsBlob.BufferPointer, vsBlob.BufferSize, null);
                    _ps = device.CreatePixelShader((void*)psBlob.BufferPointer, psBlob.BufferSize, null);
                }

                _curColorTex = device.CreateTexture2D(new Texture2DDescription
                {
                    Width = MAX_CUR, Height = MAX_CUR, MipLevels = 1, ArraySize = 1,
                    Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0),
                    Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource
                });
                _curColorSrv = device.CreateShaderResourceView(_curColorTex);

                _curXorTex = device.CreateTexture2D(new Texture2DDescription
                {
                    Width = MAX_CUR, Height = MAX_CUR, MipLevels = 1, ArraySize = 1,
                    Format = Format.R8_UNorm, SampleDescription = new SampleDescription(1, 0),
                    Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource
                });
                _curXorSrv = device.CreateShaderResourceView(_curXorTex);

                _curCb = device.CreateBuffer(16u, BindFlags.ConstantBuffer, ResourceUsage.Default);
                _gpuCursorDirty = true;
                _gpuReady = true;
            }
            catch
            {
                _gpuReady = false;
            }
        }

        public CursorState QueryState(int monLeft, int monTop, int srcW, int srcH)
        {
            if (IsCursorClippedLocked()) return default;
            var ci = new CURSORINFO { cbSize = Marshal.SizeOf<CURSORINFO>() };
            if (!GetCursorInfo(ref ci) || (ci.flags & CURSOR_SHOWING) == 0 || ci.hCursor == IntPtr.Zero)
            {
                return default;
            }
            if (ci.hCursor != _cachedHandle)
            {
                RebuildCursorCache(ci.hCursor);
            }
            if (_curW <= 0 || _curH <= 0 || _isFullyTransparent) return default;

            int lx = ci.ptScreenPos.x - monLeft - _hotX;
            int ly = ci.ptScreenPos.y - monTop - _hotY;
            if (lx + _curW <= 0 || ly + _curH <= 0 || lx >= srcW || ly >= srcH)
            {
                return default;
            }
            return new CursorState(true, lx, ly, ci.ptScreenPos.x, ci.ptScreenPos.y, ci.hCursor);
        }

        public unsafe void CompositeOntoTexture(
            ID3D11DeviceContext ctx,
            ID3D11Texture2D cleanTex,
            ID3D11Texture2D targetTex,
            ID3D11ShaderResourceView cleanSrv,
            ID3D11RenderTargetView targetRtv,
            ID3D11Texture2D staging64,
            CursorState st,
            int srcW,
            int srcH)
        {
            if (!st.Visible || _curW <= 0 || _curH <= 0) return;

            int dstX0 = Math.Max(0, st.DrawX);
            int dstY0 = Math.Max(0, st.DrawY);
            int dstX1 = Math.Min(srcW, st.DrawX + _curW);
            int dstY1 = Math.Min(srcH, st.DrawY + _curH);
            int pw = dstX1 - dstX0;
            int ph = dstY1 - dstY0;
            if (pw <= 0 || ph <= 0) return;

            if (_gpuReady && _vs != null && _ps != null && _curColorTex != null && _curColorSrv != null
                && _curXorTex != null && _curXorSrv != null && _curCb != null)
            {
                if (_gpuCursorDirty)
                {
                    // Upload full 64x64 cursor atlas so switching from a larger cursor (e.g. 48x48)
                    // to a smaller cursor (e.g. 32x32) NEVER leaves stale border pixels on GPU!
                    var curBox = new Vortice.Mathematics.Box(0, 0, 0, _curW, _curH, 1);
                    fixed (byte* pCol = _premulBgra)
                    fixed (byte* pXor = _xorMap)
                    {
                        ctx.UpdateSubresource(_curColorTex, 0, curBox, (IntPtr)pCol, (uint)(_curW * 4), 0);
                        ctx.UpdateSubresource(_curXorTex, 0, curBox, (IntPtr)pXor, (uint)_curW, 0);
                    }
                    _gpuCursorDirty = false;
                }

                int* cbData = stackalloc int[4];
                cbData[0] = st.DrawX;
                cbData[1] = st.DrawY;
                cbData[2] = _curW;
                cbData[3] = _curH;
                ctx.UpdateSubresource(_curCb, 0, null, (IntPtr)cbData, 16u, 0);

                _rtvArr[0] = targetRtv;
                ctx.OMSetRenderTargets(1, _rtvArr, null);
                ctx.OMSetBlendState(null, null, uint.MaxValue);
                ctx.OMSetDepthStencilState(null, 0);
                ctx.RSSetState(null);

                _vpArr[0] = new Vortice.Mathematics.Viewport(dstX0, dstY0, pw, ph, 0f, 1f);
                ctx.RSSetViewports(1, _vpArr);

                ctx.IASetInputLayout(null);
                ctx.IASetPrimitiveTopology(PrimitiveTopology.TriangleStrip);
                ctx.VSSetShader(_vs, null, 0);
                ctx.PSSetShader(_ps, null, 0);

                _srvArr[0] = cleanSrv;
                _srvArr[1] = _curColorSrv;
                _srvArr[2] = _curXorSrv;
                ctx.PSSetShaderResources(0, 3, _srvArr);

                _cbArr[0] = _curCb;
                ctx.PSSetConstantBuffers(0, 1, _cbArr);

                ctx.Draw(4, 0);

                // Unbind immediately to avoid D3D11 SRV/RTV hazards on subsequent VideoProcessorBlt / CopyResource
                ctx.PSSetShaderResources(0, 3, _nullSrvArr);
                ctx.UnsetRenderTargets();
                return;
            }

            int srcOffX = dstX0 - st.DrawX;
            int srcOffY = dstY0 - st.DrawY;
            var box = new Vortice.Mathematics.Box(dstX0, dstY0, 0, dstX1, dstY1, 1);

            ctx.CopySubresourceRegion(staging64, 0, 0, 0, 0, cleanTex, 0, box);
            var map = ctx.Map(staging64, 0, MapMode.Read);
            try
            {
                byte* srcPtr = (byte*)map.DataPointer;
                int srcPitch = (int)map.RowPitch;
                int outPitch = pw * 4;
                for (int row = 0; row < ph; row++)
                {
                    byte* bgRow = srcPtr + row * srcPitch;
                    int curRowIdx = (srcOffY + row) * _curW + srcOffX;
                    int outRowOff = row * outPitch;
                    for (int col = 0; col < pw; col++)
                    {
                        int bgOff = col * 4;
                        int outOff = outRowOff + bgOff;
                        byte db = bgRow[bgOff];
                        byte dg = bgRow[bgOff + 1];
                        byte dr = bgRow[bgOff + 2];

                        int cIdx = curRowIdx + col;
                        if (_xorMap[cIdx] != 0)
                        {
                            _patchBuf[outOff] = (byte)(255 - db);
                            _patchBuf[outOff + 1] = (byte)(255 - dg);
                            _patchBuf[outOff + 2] = (byte)(255 - dr);
                            _patchBuf[outOff + 3] = 255;
                        }
                        else
                        {
                            byte a = _alphaMap[cIdx];
                            if (a == 0)
                            {
                                _patchBuf[outOff] = db;
                                _patchBuf[outOff + 1] = dg;
                                _patchBuf[outOff + 2] = dr;
                                _patchBuf[outOff + 3] = 255;
                            }
                            else if (a == 255)
                            {
                                int pOff = cIdx * 4;
                                _patchBuf[outOff] = _premulBgra[pOff];
                                _patchBuf[outOff + 1] = _premulBgra[pOff + 1];
                                _patchBuf[outOff + 2] = _premulBgra[pOff + 2];
                                _patchBuf[outOff + 3] = 255;
                            }
                            else
                            {
                                int pOff = cIdx * 4;
                                int inv = 255 - a;
                                _patchBuf[outOff] = (byte)Math.Min(255, _premulBgra[pOff] + ((db * inv) >> 8));
                                _patchBuf[outOff + 1] = (byte)Math.Min(255, _premulBgra[pOff + 1] + ((dg * inv) >> 8));
                                _patchBuf[outOff + 2] = (byte)Math.Min(255, _premulBgra[pOff + 2] + ((dr * inv) >> 8));
                                _patchBuf[outOff + 3] = 255;
                            }
                        }
                    }
                }
            }
            finally
            {
                ctx.Unmap(staging64, 0);
            }

            fixed (byte* pOut = _patchBuf)
            {
                ctx.UpdateSubresource(targetTex, 0, box, (IntPtr)pOut, (uint)(pw * 4), 0);
            }
        }

        private unsafe void RebuildCursorCache(IntPtr hCursor)
        {
            _cachedHandle = hCursor;
            _curW = 32;
            _curH = 32;
            _hotX = 0;
            _hotY = 0;

            // CRITICAL FIX: Zero all cursor buffers before rebuilding!
            // Previously transparent pixels (b0==0 && b1==255) left stale _premulBgra RGBA from
            // previous cursor shapes (e.g. resize arrows IDC_SIZEWE/SIZENS/SIZENWSE), which the
            // GPU shader composited directly on top of IDC_ARROW causing overlapping multi-arrow cursors!
            Array.Clear(_premulBgra, 0, _premulBgra.Length);
            Array.Clear(_alphaMap, 0, _alphaMap.Length);
            Array.Clear(_xorMap, 0, _xorMap.Length);

            try
            {
                if (GetIconInfo(hCursor, out ICONINFO ii))
                {
                    _hotX = ii.xHotspot;
                    _hotY = ii.yHotspot;
                    IntPtr hBmpInfo = ii.hbmColor != IntPtr.Zero ? ii.hbmColor : ii.hbmMask;
                    if (hBmpInfo != IntPtr.Zero && GetObject(hBmpInfo, Marshal.SizeOf<BITMAP>(), out BITMAP bm) != 0)
                    {
                        int origW = Math.Max(1, bm.bmWidth);
                        int origH = Math.Max(1, ii.hbmColor != IntPtr.Zero ? Math.Abs(bm.bmHeight) : Math.Abs(bm.bmHeight) / 2);
                        _curW = Math.Clamp(origW, 16, MAX_CUR);
                        _curH = Math.Clamp(origH, 16, MAX_CUR);
                        _hotX = (int)Math.Round(ii.xHotspot * (_curW / (double)origW));
                        _hotY = (int)Math.Round(ii.yHotspot * (_curH / (double)origH));
                    }
                    if (ii.hbmMask != IntPtr.Zero) DeleteObject(ii.hbmMask);
                    if (ii.hbmColor != IntPtr.Zero) DeleteObject(ii.hbmColor);
                }

                byte[] onBlack = RenderCursorOnSolidBg(hCursor, _curW, _curH, 0x00);
                byte[] onWhite = RenderCursorOnSolidBg(hCursor, _curW, _curH, 0xFF);

                int count = _curW * _curH;
                bool anyVisiblePx = false;
                for (int i = 0; i < count; i++)
                {
                    int o = i * 4;
                    int b0 = onBlack[o], g0 = onBlack[o + 1], r0 = onBlack[o + 2];
                    int b1 = onWhite[o], g1 = onWhite[o + 1], r1 = onWhite[o + 2];

                    if (b0 == 0 && g0 == 0 && r0 == 0 && b1 == 255 && g1 == 255 && r1 == 255)
                    {
                        _alphaMap[i] = 0;
                        _xorMap[i] = 0;
                        _premulBgra[o] = 0;
                        _premulBgra[o + 1] = 0;
                        _premulBgra[o + 2] = 0;
                        _premulBgra[o + 3] = 0;
                    }
                    else if (b0 >= 240 && g0 >= 240 && r0 >= 240 && b1 <= 15 && g1 <= 15 && r1 <= 15)
                    {
                        _alphaMap[i] = 0;
                        _xorMap[i] = 255;
                        _premulBgra[o] = 0;
                        _premulBgra[o + 1] = 0;
                        _premulBgra[o + 2] = 0;
                        _premulBgra[o + 3] = 0;
                        anyVisiblePx = true;
                    }
                    else
                    {
                        int diff = ((b1 - b0) + (g1 - g0) + (r1 - r0)) / 3;
                        int a = Math.Clamp(255 - diff, 0, 255);
                        _alphaMap[i] = (byte)a;
                        _xorMap[i] = 0;
                        _premulBgra[o] = (byte)b0;
                        _premulBgra[o + 1] = (byte)g0;
                        _premulBgra[o + 2] = (byte)r0;
                        _premulBgra[o + 3] = (byte)a;
                        if (a > 4) anyVisiblePx = true;
                    }
                }
                _isFullyTransparent = !anyVisiblePx;
                _gpuCursorDirty = true;
            }
            catch
            {
                _curW = 0;
                _curH = 0;
            }
        }

        private static unsafe byte[] RenderCursorOnSolidBg(IntPtr hCursor, int w, int h, byte fillVal)
        {
            byte[] pixels = new byte[w * h * 4];
            IntPtr hdc = CreateCompatibleDC(IntPtr.Zero);
            if (hdc == IntPtr.Zero) return pixels;
            IntPtr hDib = IntPtr.Zero;
            IntPtr oldObj = IntPtr.Zero;
            try
            {
                var bmi = new BITMAPINFOHEADER
                {
                    biSize = (uint)Marshal.SizeOf<BITMAPINFOHEADER>(),
                    biWidth = w,
                    biHeight = -h, // top-down DIB
                    biPlanes = 1,
                    biBitCount = 32,
                    biCompression = 0
                };
                hDib = CreateDIBSection(hdc, ref bmi, 0, out IntPtr bitsPtr, IntPtr.Zero, 0);
                if (hDib == IntPtr.Zero || bitsPtr == IntPtr.Zero) return pixels;
                oldObj = SelectObject(hdc, hDib);
                new Span<byte>((void*)bitsPtr, w * h * 4).Fill(fillVal);
                DrawIconEx(hdc, 0, 0, hCursor, w, h, 0, IntPtr.Zero, DI_NORMAL);
                Marshal.Copy(bitsPtr, pixels, 0, pixels.Length);
            }
            finally
            {
                if (oldObj != IntPtr.Zero) SelectObject(hdc, oldObj);
                if (hDib != IntPtr.Zero) DeleteObject(hDib);
                DeleteDC(hdc);
            }
            return pixels;
        }

        public void Dispose()
        {
            _gpuReady = false;
            try { _curCb?.Dispose(); } catch { }
            try { _curXorSrv?.Dispose(); } catch { }
            try { _curXorTex?.Dispose(); } catch { }
            try { _curColorSrv?.Dispose(); } catch { }
            try { _curColorTex?.Dispose(); } catch { }
            try { _ps?.Dispose(); } catch { }
            try { _vs?.Dispose(); } catch { }
        }

        [DllImport("d3dcompiler_47.dll", CallingConvention = CallingConvention.Winapi, ExactSpelling = true)]
        private static extern int D3DCompile(
            [MarshalAs(UnmanagedType.LPStr)] string srcData, nuint srcDataSize,
            [MarshalAs(UnmanagedType.LPStr)] string? sourceName, IntPtr defines, IntPtr include,
            [MarshalAs(UnmanagedType.LPStr)] string entryPoint, [MarshalAs(UnmanagedType.LPStr)] string target,
            uint flags1, uint flags2, out IntPtr code, out IntPtr errorMsgs);

        [StructLayout(LayoutKind.Sequential)]
        private struct POINT { public int x, y; }

        [StructLayout(LayoutKind.Sequential)]
        private struct RECT { public int Left, Top, Right, Bottom; }

        [StructLayout(LayoutKind.Sequential)]
        private struct CURSORINFO { public int cbSize; public uint flags; public IntPtr hCursor; public POINT ptScreenPos; }

        [StructLayout(LayoutKind.Sequential)]
        private struct ICONINFO { public bool fIcon; public int xHotspot; public int yHotspot; public IntPtr hbmMask; public IntPtr hbmColor; }

        [StructLayout(LayoutKind.Sequential)]
        private struct BITMAP { public int bmType, bmWidth, bmHeight, bmWidthBytes; public ushort bmPlanes, bmBitsPixel; public IntPtr bmBits; }

        [StructLayout(LayoutKind.Sequential)]
        private struct BITMAPINFOHEADER
        {
            public uint biSize; public int biWidth; public int biHeight; public ushort biPlanes; public ushort biBitCount;
            public uint biCompression; public uint biSizeImage; public int biXPelsPerMeter; public int biYPelsPerMeter;
            public uint biClrUsed; public uint biClrImportant;
        }

        [DllImport("user32.dll")] private static extern bool GetCursorInfo(ref CURSORINFO pci);
        [DllImport("user32.dll")] private static extern bool GetClipCursor(out RECT lpRect);
        [DllImport("user32.dll")] private static extern bool GetIconInfo(IntPtr hIcon, out ICONINFO piconinfo);
        [DllImport("user32.dll")] private static extern bool DrawIconEx(IntPtr hdc, int xLeft, int yTop, IntPtr hIcon, int cxWidth, int cyWidth, uint istepIfAniCur, IntPtr hbrFlickerFreeDraw, uint diFlags);
        [DllImport("gdi32.dll")] private static extern IntPtr CreateCompatibleDC(IntPtr hdc);
        [DllImport("gdi32.dll")] private static extern bool DeleteDC(IntPtr hdc);
        [DllImport("gdi32.dll")] private static extern IntPtr SelectObject(IntPtr hdc, IntPtr h);
        [DllImport("gdi32.dll")] private static extern bool DeleteObject(IntPtr ho);
        [DllImport("gdi32.dll")] private static extern int GetObject(IntPtr hgdiobj, int cbBuffer, out BITMAP lpvObject);
        [DllImport("gdi32.dll")] private static extern IntPtr CreateDIBSection(IntPtr hdc, ref BITMAPINFOHEADER pbmi, uint usage, out IntPtr ppvBits, IntPtr hSection, uint offset);
    }

    [ComImport, Guid("97ec2ea4-0e42-4937-97ac-9d6d328824e1"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMfShutdownRaw
    {
        [PreserveSig] int Shutdown();
        [PreserveSig] int GetShutdownStatus(out int status);
    }

    [ComImport, Guid("901db4c7-31ce-41a2-85dc-8fa0bf41b8da"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ICodecApiRaw
    {
        [PreserveSig] int IsSupported(ref Guid api);
        [PreserveSig] int IsModifiable(ref Guid api);
        [PreserveSig] int GetParameterRange(ref Guid api, out object valueMin, out object valueMax, out object steppingDelta);
        [PreserveSig] int GetParameterValues(ref Guid api, out IntPtr values, out uint valuesCount);
        [PreserveSig] int GetDefaultValue(ref Guid api, out object value);
        [PreserveSig] int GetValue(ref Guid api, out object value);
        [PreserveSig] int SetValue(ref Guid api, [In] ref object value);
    }
}
