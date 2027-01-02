using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Brushes = System.Windows.Media.Brushes;
using Color = System.Windows.Media.Color;
using MoonShineLink.Config;
using MoonShineLink.Services;
using NAudio.CoreAudioApi;
using NAudio.Wave;
using Vortice.MediaFoundation;

namespace MoonShineLink.UI;

/// <summary>
/// Upgraded PC-to-PC UltraLink v7.2 Direct UDP Remote Control Viewer (UU-Remote Pro UX + True Zero-Black-Bar Fullscreen):
/// - True 100% edge-to-edge borderless fullscreen via Win32 MONITORINFO.rcMonitor (covers taskbar, 0px borders, mixed-DPI multi-monitor safe).
/// - Automatic physical monitor resolution &amp; refresh-rate detection + remote virtual display matching (16:9 / 16:10 / 21:9 / 4K @ up to 144Hz).
/// - Three zero-compromise display fill modes (Fill / UniformToFill / Uniform) with pixel-accurate mouse coordinate mapping.
/// - UU-Remote-inspired auto-hiding top-center pill &amp; flat Tier-1 Control Center bar (Display / Input / Audio / Privacy / Tools / Pin / Fullscreen).
/// - Multi-monitor live switching, WH_KEYBOARD_LL system hotkey passthrough (Alt+Tab / Win), 3D game relative mouse lock (Ctrl+Alt+G),
///   Mini-Window always-on-top mode (Alt+G), hardware Privacy Black Screen, bidirectional Clipboard sync, instant local PNG screenshot,
///   and real-time D3D11 DXVA · D3DImage Telemetry HUD.
/// </summary>
public partial class RemoteViewerWindow : Window
{
    // ==================== Win32 Exact Monitor Fullscreen & Low-Level Keyboard Hook ====================

    private const uint MONITOR_DEFAULTTONEAREST = 2;
    private const int ENUM_CURRENT_SETTINGS = -1;
    private const uint SWP_FRAMECHANGED = 0x0020;
    private const uint SWP_SHOWWINDOW = 0x0040;
    private const uint SWP_NOOWNERZORDER = 0x0200;
    private const int WH_KEYBOARD_LL = 13;
    private const int WM_KEYDOWN = 0x0100;
    private const int WM_KEYUP = 0x0101;
    private const int WM_SYSKEYDOWN = 0x0104;
    private const int WM_SYSKEYUP = 0x0105;
    private const int WM_MOUSEHWHEEL = 0x020E;

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT
    {
        public int Left, Top, Right, Bottom;
        public int Width => Right - Left;
        public int Height => Bottom - Top;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct MONITORINFOEX
    {
        public int cbSize;
        public RECT rcMonitor;
        public RECT rcWork;
        public uint dwFlags;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
        public string szDevice;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct DEVMODE
    {
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
        public string dmDeviceName;
        public short dmSpecVersion, dmDriverVersion, dmSize, dmDriverExtra;
        public int dmFields;
        public int dmPositionX, dmPositionY, dmDisplayOrientation, dmDisplayFixedOutput;
        public short dmColor, dmDuplex, dmYResolution, dmTTOption, dmCollate;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
        public string dmFormName;
        public short dmLogPixels;
        public int dmBitsPerPel, dmPelsWidth, dmPelsHeight, dmDisplayFlags, dmDisplayFrequency;
        public int dmICMMethod, dmICMIntent, dmMediaType, dmDitherType, dmReserved1, dmReserved2;
        public int dmPanningWidth, dmPanningHeight;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KBDLLHOOKSTRUCT
    {
        public uint vkCode;
        public uint scanCode;
        public uint flags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct POINT { public int X, Y; }

    private delegate IntPtr LowLevelKeyboardProc(int nCode, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern IntPtr MonitorFromWindow(IntPtr hwnd, uint dwFlags);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool GetMonitorInfo(IntPtr hMonitor, ref MONITORINFOEX lpmi);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool EnumDisplaySettings(string lpszDeviceName, int iModeNum, ref DEVMODE lpDevMode);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr SetWindowsHookEx(int idHook, LowLevelKeyboardProc lpfn, IntPtr hMod, uint dwThreadId);

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool UnhookWindowsHookEx(IntPtr hhk);

    [DllImport("user32.dll")]
    private static extern IntPtr CallNextHookEx(IntPtr hhk, int nCode, IntPtr wParam, IntPtr lParam);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr GetModuleHandle(string? lpModuleName);

    [DllImport("user32.dll")]
    private static extern short GetAsyncKeyState(int vKey);

    [DllImport("user32.dll")]
    private static extern bool SetCursorPos(int X, int Y);

    [DllImport("user32.dll")]
    private static extern bool GetCursorPos(out POINT lpPoint);

    // ==================== Session & Stream State ====================

    private sealed class RemoteDisplayInfo
    {
        public string Name { get; set; } = "";
        public string Friendly { get; set; } = "";
        public bool IsVirtual { get; set; }
        public bool IsPrimary { get; set; }
        public int Width { get; set; }
        public int Height { get; set; }
        public int Hz { get; set; }
    }

    private sealed class FrameAssembly
    {
        public uint FrameId;
        public byte Flags;
        public bool IsKey;
        public bool IsAux;
        public int PktTotal;
        public int FecGroup;
        public byte[]?[] Chunks = Array.Empty<byte[]?>();
        public int GotCount;
        public readonly Dictionary<int, (int GroupCount, byte[] Parity)> FecParities = new();
        public readonly Dictionary<int, (int GroupCount, Dictionary<int, byte[]> Shards)> RsParities = new();
        public long FirstSeenMs;
        public long LastNackMs;
        public int MaxPktIdx = -1;
    }

    private static readonly Guid MFVideoFormat_AV1 = new("31305641-0000-0010-8000-00AA00389B71");

    private readonly UltraLinkClientTransport _transport;
    private readonly SettingsStore? _settings;
    private readonly string _auth;
    private readonly string _acctAuth;
    private readonly string _displayTitle;
    private readonly uint _connId = (uint)Random.Shared.Next(100000, int.MaxValue);

    private readonly CancellationTokenSource _cts = new();
    private ReliableUdpChannel? _rel;
    private int _videoW = 2560, _videoH = 1440, _alignedW = 2560, _alignedH = 1440;
    private int _hostMonitorW, _hostMonitorH;
    private int _localMonW = 1920, _localMonH = 1080, _localMonHz = 120;
    private int _targetFps = 120, _targetBitrateKbps = 50000;
    private readonly int _initialQualityIndex;
    private volatile bool _connected;
    private bool _preparedDisplayOnHost;
    private int _decodedFpsCount;
    private long _rxBytesThisSec;
    private double _liveMbps;
    private int _renderBusy;
    private long _lastRttMs;
    private uint _inputSeq;
    private string _activeCodec = "HEVC";
    private string _requestedCodec = "auto"; // auto | av1 | hevc | h264
    private bool _hdrEnabled;
    private bool _chroma444Enabled;
    private bool _localSupportsAv1;
    private volatile string _rendererTag = "";

    // Window Modes & Saved Restore Bounds
    private bool _isFullscreen;
    private bool _isMiniWindow;
    private readonly bool _autoFullscreen;
    private double _restoreLeft = 100, _restoreTop = 80, _restoreWidth = 1360, _restoreHeight = 820;
    private WindowState _restoreState = WindowState.Normal;
    private bool _hasSavedRestoreRect;

    // UU-Remote UI State
    private bool _barExpanded;
    private bool _barPinned;
    private bool _stealthFullscreenBar;
    private bool _hudVisible;
    private string _resMode = "auto";      // auto | 4k | 2k | 1080p | 720p
    private string _scaleMode = "fill";    // fill | crop | fit
    private int _hostDpiScale = 100;       // 100 | 125 | 150 | 175 | 200 | 250
    private int _preferredDpiScale = 0;    // 0 = auto, 100..250 = persisted preference
    private bool _localAudioEnabled = true;
    private bool _hostMuted;
    private bool _privacyEnabled;
    private bool _systemKeyCaptureEnabled = true;
    private bool _hideLocalCursor = true;
    private bool _rawMouseInputEnabled = true;
    private bool _mouseSideAndHWheelEnabled = true;
    private bool _gamepadControlEnabled;
    private bool _relativeMouseMode;
    private bool _clipboardSyncEnabled = true;
    private bool _isWindowActive;
    private bool _suppressUiEvents;
    private string _activeDisplayName = "";
    private List<RemoteDisplayInfo> _remoteDisplays = new();
    private List<PeripheralDeviceInfo> _detectedPeripherals = new();
    private List<(string DeviceId, string Name)> _audioOutputs = new();
    private string _selectedAudioDeviceId = "";
    private string _lastSyncedClipText = "";

    // Renderers & Audio
    private volatile D3D11HardwareVideoRenderer? _activeRenderer;
    private WriteableBitmap? _bitmap;
    private D3DImage? _d3dImage;
    private IntPtr _boundD3d9Surface;
    private volatile bool _d3dFrontBufferReady = true;
    private WasapiOut? _waveOut;
    private MMDevice? _activeAudioDevice;
    private BufferedWaveProvider? _audioBuf;
    private readonly object _audioSwitchLock = new();
    private volatile bool _cleanedUp;
    private Task? _decodeTask;
    private readonly HashSet<uint> _swallowedHotkeyVks = new();

    // Timers & Hooks
    private readonly DispatcherTimer _statsTimer;
    private readonly DispatcherTimer _barAutoHideTimer;
    private readonly DispatcherTimer _toastHideTimer;
    private readonly DispatcherTimer _bitrateDebounceTimer;
    private readonly DispatcherTimer _peripheralRescanTimer;
    private readonly DispatcherTimer _gamepadPollTimer;
    private HwndSource? _hwndSource;
    private IntPtr _kbHookHandle = IntPtr.Zero;
    private LowLevelKeyboardProc? _kbHookProc;
    private bool _suppressCenterWarpEvent;
    private POINT _lockCenterScreen;
    private long _lastRawMouseTickMs;
    private ushort _gpHeldMask;
    private bool _gpLeftClickDown, _gpRightClickDown;

    // Decode & Protocol Sync (Main & Aux strictly separated, ordered Aux FIFO so Aux P-frames are NEVER dropped mid-GOP!)
    private readonly ConcurrentQueue<(byte[] Payload, byte Flags)> _decodeQueue = new();
    private readonly object _auxDecodeLock = new();
    private readonly Queue<(byte[] Payload, byte Flags)> _auxDecodeQueue = new();
    private volatile bool _auxNeedCleanKey = true;
    private readonly AutoResetEvent _decodeSignal = new(false);
    private readonly TaskCompletionSource<JsonDocument> _welcomeTcs = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly ConcurrentDictionary<uint, TaskCompletionSource<(int Status, byte[] Body)>> _rpcWaiters = new();
    private int _nextRpcId = 1;
    private static int _viewerMfRefCount;
    private bool _viewerMfStarted;
    private volatile SecureEnvelopeCipher? _cipher;
    private volatile bool _encryptOutbound;
    private readonly string _clientNonceHex = Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
    private readonly TaskCompletionSource<JsonDocument> _kexTcs = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private string _activeAuth;

    public RemoteViewerWindow(
        UltraLinkClientTransport transport,
        string auth,
        string acctAuth,
        string displayTitle,
        int qualityIndex = 0,
        bool autoFullscreen = false,
        SettingsStore? settings = null)
    {
        InitializeComponent();
        _transport = transport;
        _settings = settings;
        _auth = auth ?? "";
        _activeAuth = _auth;
        _acctAuth = acctAuth ?? "";
        _displayTitle = displayTitle;
        _initialQualityIndex = Math.Clamp(qualityIndex, 0, 3);
        _autoFullscreen = autoFullscreen;
        _lastRttMs = Math.Max(1, transport.InitialRttMs);

        if (_settings != null)
        {
            _hideLocalCursor = _settings.Current.HideLocalCursorInRemote;
            _rawMouseInputEnabled = _settings.Current.EnableRawMouseInput;
            _mouseSideAndHWheelEnabled = _settings.Current.EnableMouseSideAndHWheel;
            _requestedCodec = string.IsNullOrWhiteSpace(_settings.Current.PreferredCodec) ? "auto" : _settings.Current.PreferredCodec;
            _hdrEnabled = _settings.Current.EnableHdr;
            _chroma444Enabled = _settings.Current.EnableTrueColor444;
            _targetFps = Math.Clamp(_settings.Current.DefaultFps, 30, 120);
            if (_settings.Current.RemoteViewerPreferredDpiScale >= 100 && _settings.Current.RemoteViewerPreferredDpiScale <= 250)
            {
                _preferredDpiScale = _settings.Current.RemoteViewerPreferredDpiScale;
                _hostDpiScale = _preferredDpiScale;
            }
            if (_settings.Current.RemoteViewerScaleMode is "fill" or "crop" or "fit")
            {
                _scaleMode = _settings.Current.RemoteViewerScaleMode;
            }
            TxtCustomVddW.Text = Math.Clamp(_settings.Current.CustomVirtualWidth, 640, 4096).ToString();
            TxtCustomVddH.Text = Math.Clamp(_settings.Current.CustomVirtualHeight, 360, 2160).ToString();
        }
        ChkHideLocalCursor.IsChecked = _hideLocalCursor;
        ChkRawMouseInput.IsChecked = _rawMouseInputEnabled;
        ChkSideAndHWheel.IsChecked = _mouseSideAndHWheelEnabled;
        ChkHdrMode.IsChecked = _hdrEnabled;
        ChkTrueColor444.IsChecked = _chroma444Enabled;

        // Wire Native DXGI Flip-Model SwapChain child HWND events
        SwapChainHost.SwapChainSurfaceReady += (hwnd, pw, ph) =>
        {
            _activeRenderer?.AttachSwapChain(hwnd, pw, ph);
            SyncDxgiSwapChainVisibility();
        };
        SwapChainHost.SwapChainResized += (pw, ph) => _activeRenderer?.ResizeSwapChain(pw, ph);
        SwapChainHost.NativeTopEdgeHovered += () =>
        {
            if (!_relativeMouseMode) Dispatcher.BeginInvoke(() => ExpandTopBar(autoCollapseAfter: true));
        };
        SwapChainHost.NativeMouseMove += (px, py, pw, ph) =>
        {
            if (!_connected || IsAnyPopoverOpen()) return;
            if (_relativeMouseMode)
            {
                if (_suppressCenterWarpEvent) return;
                if (GetCursorPos(out POINT cur))
                {
                    int dx = cur.X - _lockCenterScreen.X;
                    int dy = cur.Y - _lockCenterScreen.Y;
                    if (dx != 0 || dy != 0)
                    {
                        bool rawActive = _rawMouseInputEnabled && (Environment.TickCount64 - Volatile.Read(ref _lastRawMouseTickMs)) < 500;
                        if (!rawActive)
                        {
                            byte[] rp = new byte[5];
                            rp[0] = 2; // IN_REL_MOUSE
                            BinaryPrimitives.WriteInt16BigEndian(rp.AsSpan(1, 2), (short)Math.Clamp(dx, -2000, 2000));
                            BinaryPrimitives.WriteInt16BigEndian(rp.AsSpan(3, 2), (short)Math.Clamp(dy, -2000, 2000));
                            SendInputPacket(rp, reliable: false);
                        }
                        RecenterLockedCursor();
                    }
                }
                return;
            }
            if (!TryMapPixelPointToRemote(px, py, pw, ph, out short mx, out short my)) return;
            byte[] p = new byte[9];
            p[0] = 1; // IN_ABS_MOUSE
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), mx);
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), my);
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(5, 2), (short)_videoW);
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(7, 2), (short)_videoH);
            SendInputPacket(p, reliable: false);
        };
        SwapChainHost.NativeMouseButton += (btnCode, down) =>
        {
            if (!_connected || IsAnyPopoverOpen()) return;
            if ((btnCode == 4 || btnCode == 5) && !_mouseSideAndHWheelEnabled) return;
            SendInputPacket(new byte[] { 3, (byte)btnCode, (byte)(down ? 1 : 0) }, reliable: true);
        };
        SwapChainHost.NativeMouseWheel += (delta, isHoriz) =>
        {
            if (!_connected || IsAnyPopoverOpen()) return;
            if (isHoriz && !_mouseSideAndHWheelEnabled) return;
            byte[] p = new byte[5];
            p[0] = 4;
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), (short)(isHoriz ? 0 : delta));
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), (short)(isHoriz ? delta : 0));
            SendInputPacket(p, reliable: false);
        };

        Title = $"NovaLink · {displayTitle}";
        LblBarTitle.Text = displayTitle;
        LblMiniTitle.Text = displayTitle;

        _statsTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _statsTimer.Tick += StatsTimer_Tick;
        _statsTimer.Start();

        _barAutoHideTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(2400) };
        _barAutoHideTimer.Tick += (_, _) =>
        {
            _barAutoHideTimer.Stop();
            if (!_barPinned && !IsAnyPopoverOpen() && !TopControlBar.IsMouseOver)
            {
                CollapseTopBar();
            }
        };

        _toastHideTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(2400) };
        _toastHideTimer.Tick += (_, _) =>
        {
            _toastHideTimer.Stop();
            ToastBanner.Visibility = Visibility.Collapsed;
            SyncDxgiSwapChainVisibility();
        };

        _bitrateDebounceTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(260) };
        _bitrateDebounceTimer.Tick += (_, _) =>
        {
            _bitrateDebounceTimer.Stop();
            SendStreamReconfig();
        };

        _peripheralRescanTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(280) };
        _peripheralRescanTimer.Tick += (_, _) =>
        {
            _peripheralRescanTimer.Stop();
            RefreshPeripherals(announceChanges: true);
        };

        _gamepadPollTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(16) };
        _gamepadPollTimer.Tick += GamepadPollTimer_Tick;

        Loaded += Window_Loaded;
        Closed += (_, _) => Cleanup();
    }

    private void Window_Loaded(object sender, RoutedEventArgs e)
    {
        _isWindowActive = IsActive;
        DetectCurrentMonitorMode(out _localMonW, out _localMonH, out _localMonHz);
        InitializeInitialStreamTargets(_initialQualityIndex);
        ApplyScaleMode(_scaleMode, showToast: false);
        RefreshOptionChipVisuals();
        InstallLowLevelKeyboardHook();

        // Register Win32 Raw Input hot-plug + WM_INPUT raw mouse + WM_MOUSEHWHEEL horizontal scroll
        IntPtr hwnd = new WindowInteropHelper(this).Handle;
        _hwndSource = HwndSource.FromHwnd(hwnd);
        _hwndSource?.AddHook(ViewerWndProc);
        PeripheralManager.RegisterForHotPlugAndRawMouse(hwnd, _rawMouseInputEnabled);
        RefreshPeripherals(announceChanges: false);

        // Briefly show expanded top bar for 2.6s on connect so users immediately see UU-style controls
        ExpandTopBar(autoCollapseAfter: true);

        if (_autoFullscreen && !_isFullscreen)
        {
            EnterFullscreen();
        }
        else
        {
            // Size windowed viewport comfortably to local monitor aspect ratio (80% of work area)
            SizeWindowedComfortably();
        }

        _ = Task.Run(() => ConnectAndRunAsync(_cts.Token));
    }

    private void SizeWindowedComfortably()
    {
        try
        {
            var wa = SystemParameters.WorkArea;
            double aspect = (double)Math.Max(640, _localMonW) / Math.Max(480, _localMonH);
            double h = Math.Clamp(wa.Height * 0.80, 560, 960);
            double w = Math.Min(wa.Width * 0.86, h * aspect);
            h = w / aspect;
            Width = Math.Round(w);
            Height = Math.Round(h);
            Left = wa.Left + (wa.Width - Width) / 2;
            Top = wa.Top + (wa.Height - Height) / 2;
        }
        catch { }
    }

    private void DetectCurrentMonitorMode(out int physW, out int physH, out int physHz)
    {
        physW = 1920;
        physH = 1080;
        physHz = 120;
        try
        {
            IntPtr hwnd = new WindowInteropHelper(this).Handle;
            IntPtr hMon = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
            if (hMon != IntPtr.Zero)
            {
                var mi = new MONITORINFOEX { cbSize = Marshal.SizeOf<MONITORINFOEX>() };
                if (GetMonitorInfo(hMon, ref mi))
                {
                    if (mi.rcMonitor.Width >= 640 && mi.rcMonitor.Height >= 480)
                    {
                        physW = mi.rcMonitor.Width;
                        physH = mi.rcMonitor.Height;
                    }
                    var dm = new DEVMODE { dmSize = (short)Marshal.SizeOf<DEVMODE>() };
                    if (!string.IsNullOrEmpty(mi.szDevice) && EnumDisplaySettings(mi.szDevice, ENUM_CURRENT_SETTINGS, ref dm))
                    {
                        if (dm.dmPelsWidth >= 640 && dm.dmPelsHeight >= 480)
                        {
                            physW = dm.dmPelsWidth;
                            physH = dm.dmPelsHeight;
                        }
                        if (dm.dmDisplayFrequency >= 30 && dm.dmDisplayFrequency <= 360)
                        {
                            physHz = dm.dmDisplayFrequency;
                        }
                    }
                }
            }
        }
        catch { }
        LblLocalMonitorHint.Text = $"本机 {physW}×{physH} @{physHz}Hz";
    }

    private static int Align8(int val, int min, int max) => Math.Clamp((val / 8) * 8, min, max);

    private void InitializeInitialStreamTargets(int qualityIndex)
    {
        // Aspect-matched 4K/2K/1080P/720P presets preserving exact client/locked virtual screen aspect ratio.
        // FPS is configured independently (DefaultFps, max 120Hz) and is NEVER overwritten by quality presets!
        double aspect = (double)Math.Max(640, _localMonW) / Math.Max(360, _localMonH);
        if (_settings != null && string.Equals(_settings.Current.LockedVirtualDisplayPreset, "custom", StringComparison.OrdinalIgnoreCase)
            && _settings.Current.CustomVirtualWidth >= 640 && _settings.Current.CustomVirtualHeight >= 360)
        {
            aspect = (double)_settings.Current.CustomVirtualWidth / _settings.Current.CustomVirtualHeight;
        }
        _targetFps = Math.Clamp(_settings != null ? _settings.Current.DefaultFps : Math.Min(120, _localMonHz), 30, 120);

        switch (qualityIndex)
        {
            case 0: // 原画 (4K 等比)
                _resMode = "4k";
                (_videoW, _videoH) = VirtualDisplayManager.ComputeAspectMatchedResolution(aspect, 3840, 2160);
                _targetBitrateKbps = 80000;
                break;
            case 1: // 高清 (2K 等比)
                _resMode = "2k";
                (_videoW, _videoH) = VirtualDisplayManager.ComputeAspectMatchedResolution(aspect, 2560, 1440);
                _targetBitrateKbps = 35000;
                break;
            case 2: // 清晰 (1080P 等比)
                _resMode = "1080p";
                (_videoW, _videoH) = VirtualDisplayManager.ComputeAspectMatchedResolution(aspect, 1920, 1080);
                _targetBitrateKbps = 18000;
                break;
            default: // 流畅 (720P 等比)
                _resMode = "720p";
                (_videoW, _videoH) = VirtualDisplayManager.ComputeAspectMatchedResolution(aspect, 1280, 720);
                _targetBitrateKbps = 8000;
                break;
        }

        if (_transport.IsWan && _targetBitrateKbps > 35000)
        {
            _targetBitrateKbps = 30000;
        }

        _suppressUiEvents = true;
        SldBitrate.Value = Math.Clamp(_targetBitrateKbps / 1000, (int)SldBitrate.Minimum, (int)SldBitrate.Maximum);
        LblBitrateVal.Text = $"{(int)SldBitrate.Value} Mbps";
        _suppressUiEvents = false;
    }

    // ==================== Stats & Telemetry Timer ====================

    private static string FormatResolutionTierLabel(int w, int h)
    {
        if (w >= 3200 || h >= 1900) return "4K";
        if (w >= 2200 || h >= 1300) return "2K";
        if (w >= 1600 || h >= 960) return "1080P";
        return "720P";
    }

    private void StatsTimer_Tick(object? sender, EventArgs e)
    {
        int fps = Interlocked.Exchange(ref _decodedFpsCount, 0);
        long bytes = Interlocked.Exchange(ref _rxBytesThisSec, 0);
        _liveMbps = (bytes * 8.0) / 1_000_000.0;

        string rttStr = _lastRttMs > 0 ? $"{_lastRttMs}ms" : "--ms";
        var dotColor = _lastRttMs <= 25 ? Color.FromRgb(0x3F, 0xE3, 0xC5)
            : (_lastRttMs <= 70 ? Color.FromRgb(255, 214, 10) : Color.FromRgb(255, 69, 58));
        var dotBrush = new SolidColorBrush(dotColor);

        PillStatusDot.Fill = dotBrush;
        BarStatusDot.Fill = dotBrush;
        HudDot.Fill = dotBrush;

        LblPillMetrics.Text = _connected ? $"{rttStr} · {fps}FPS" : "连接中...";
        LblBarStats.Text = $"{fps} FPS · {rttStr} · {_transport.RouteTag} · 🔒";
        LblMiniStats.Text = $"{fps}fps · {rttStr}";

        if (_hudVisible)
        {
            string rTag = string.IsNullOrEmpty(_rendererTag) ? "D3D11" : _rendererTag;
            string scaleTag = _scaleMode == "fill" ? "满屏" : (_scaleMode == "crop" ? "裁切" : "原比例");
            string hdrTag = _hdrEnabled ? " · HDR10" : "";
            string c444Tag = _chroma444Enabled ? " · 4:4:4" : "";
            string resTier = FormatResolutionTierLabel(_videoW, _videoH);
            string hostLock = (_hostMonitorW > 0 && _hostMonitorH > 0 && (_hostMonitorW != _videoW || _hostMonitorH != _videoH))
                ? $" [屏锁{_hostMonitorW}×{_hostMonitorH}]" : "";
            LblTelemetryHud.Text = $"{fps} FPS | {rttStr} | {_liveMbps:0.1} Mbps | {resTier} ({_videoW}×{_videoH}){hostLock} ({scaleTag}) | {_activeCodec}{hdrTag}{c444Tag} | {rTag} | 🔒";
        }
    }

    // ==================== Core Connection & UltraLink v7.2 Handshake ====================

    private static bool HasMediaFoundationDecoder(Guid subtype)
    {
        bool started = false;
        try
        {
            if (Interlocked.Increment(ref _viewerMfRefCount) == 1) MediaFactory.MFStartup(true);
            started = true;
            var inInfo = new RegisterTypeInfo { GuidMajorType = MediaTypeGuids.Video, GuidSubtype = subtype };
            MediaFactory.MFTEnumEx(
                TransformCategoryGuids.VideoDecoder,
                (uint)(EnumFlag.EnumFlagHardware | EnumFlag.EnumFlagSyncmft | EnumFlag.EnumFlagLocalmft | EnumFlag.EnumFlagSortandfilter),
                inInfo, null, out IntPtr ptrArr, out uint count);
            if (ptrArr != IntPtr.Zero)
            {
                for (int i = 0; i < count; i++) try { new IMFActivate(Marshal.ReadIntPtr(ptrArr, i * IntPtr.Size)).Dispose(); } catch { }
                Marshal.FreeCoTaskMem(ptrArr);
            }
            return count > 0;
        }
        catch { return false; }
        finally
        {
            if (started && Interlocked.Decrement(ref _viewerMfRefCount) == 0)
            {
                try { MediaFactory.MFShutdown(); } catch { }
            }
        }
    }

    private async Task ConnectAndRunAsync(CancellationToken ct)
    {
        try
        {
            SetOverlay($"已建立 {_transport.RouteTag} ({_lastRttMs}ms)，正在完成 ECDH P-256 加密握手...",
                       $"目标自适应分辨率 {_videoW}×{_videoH} @{_targetFps}Hz · 无黑边满屏");
            _rel = new ReliableUdpChannel(_connId, SendProtected, OnReliableMessage);

            _ = Task.Run(() => UdpReceiveLoopAsync(ct), ct);
            _ = Task.Run(() => RetransmitAndKeepaliveLoopAsync(ct), ct);

            // 1. Mandatory UltraLink v7.2 ECDH P-256 + HKDF-SHA256 M7SE key exchange
            long kexTs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            string effSecret = !string.IsNullOrWhiteSpace(_activeAuth) ? _activeAuth : _acctAuth;
            var (clientEc, clientPubHex) = SignalingCrypto.CreateEphemeralP256KeyPair();
            using var _ecDispose = clientEc;
            string proof = !string.IsNullOrWhiteSpace(effSecret)
                ? SignalingCrypto.ComputeKex3AuthProofHex(effSecret, _connId, _clientNonceHex, clientPubHex, kexTs)
                : "";
            string kexReq = JsonSerializer.Serialize(new
            {
                proto = 3,
                clientId = $"pc-{Environment.MachineName}",
                clientNonce = _clientNonceHex,
                clientPub = clientPubHex,
                authProof = proof,
                ts = kexTs
            });
            _rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_REQ, Encoding.UTF8.GetBytes(kexReq));

            using var kexCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            kexCts.CancelAfter(3000);
            JsonDocument kexDoc;
            try
            {
                kexDoc = await _kexTcs.Task.WaitAsync(kexCts.Token).ConfigureAwait(false);
            }
            catch
            {
                throw new InvalidOperationException("加密握手超时（请确认对端已升级至 NovaLink v2.2481+）");
            }

            using (kexDoc)
            {
                var kr = kexDoc.RootElement;
                if (!kr.TryGetProperty("ok", out var kok) || !kok.GetBoolean())
                {
                    string err = kr.TryGetProperty("error", out var ke) ? (ke.GetString() ?? "加密握手被拒绝") : "加密握手被拒绝";
                    throw new InvalidOperationException(err);
                }
                string hNonce = kr.TryGetProperty("hostNonce", out var hn) ? (hn.GetString() ?? "") : "";
                string hPub = kr.TryGetProperty("hostPub", out var hpk) ? (hpk.GetString() ?? "") : "";
                string hProof = kr.TryGetProperty("hostProof", out var hp) ? (hp.GetString() ?? "") : "";
                byte[]? shared32 = SignalingCrypto.DeriveP256SharedSecret(clientEc, hPub);
                if (shared32 == null || hNonce.Length < 16 || hProof.Length != 64)
                    throw new InvalidOperationException("主机加密响应无效");
                string matched = !string.IsNullOrWhiteSpace(effSecret) ? effSecret : "lan-open";
                byte[] key = SignalingCrypto.DerivePfsSessionKey(shared32, matched, _connId, _clientNonceHex, hNonce, clientPubHex, hPub);
                string expProof = SignalingCrypto.ComputeHost3ProofHex(key, _clientNonceHex, hNonce, clientPubHex, hPub);
                if (!string.Equals(hProof, expProof, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException("主机加密身份校验失败（密码不匹配或中间人风险）");
                _cipher = new SecureEnvelopeCipher(key, _connId, isHost: false);
                _encryptOutbound = true;
                if (kr.TryGetProperty("authToken", out var at) && !string.IsNullOrWhiteSpace(at.GetString()))
                    _activeAuth = at.GetString()!;
            }

            // 2. Lock Remote Virtual Display ONCE at connect time (Auto Aspect-4K / Native / Custom W×H, max 120Hz)
            int lockDispW, lockDispH;
            string vddPreset = _settings?.Current.LockedVirtualDisplayPreset ?? "auto_4k";
            if (string.Equals(vddPreset, "custom", StringComparison.OrdinalIgnoreCase)
                && _settings != null && _settings.Current.CustomVirtualWidth >= 640 && _settings.Current.CustomVirtualHeight >= 360)
            {
                lockDispW = Align8(_settings.Current.CustomVirtualWidth, 640, 4096);
                lockDispH = Align8(_settings.Current.CustomVirtualHeight, 360, 2160);
            }
            else if (string.Equals(vddPreset, "native", StringComparison.OrdinalIgnoreCase))
            {
                lockDispW = Align8(_localMonW, 640, 4096);
                lockDispH = Align8(_localMonH, 360, 2160);
            }
            else
            {
                // Auto aspect-matched 4K virtual screen matching local screen aspect ratio (ZERO black bars, ZERO stretching!)
                double localAsp = (double)Math.Max(640, _localMonW) / Math.Max(360, _localMonH);
                (lockDispW, lockDispH) = VirtualDisplayManager.ComputeAspectMatchedResolution(localAsp, 3840, 2160);
            }
            int lockDispHz = Math.Clamp(Math.Max(_targetFps, Math.Min(120, _localMonHz)), 60, 120);
            SetOverlay($"正在连接 ({lockDispW}×{lockDispH} @{lockDispHz}Hz)...", "");
            try
            {
                var prep = await CallRpcAsync("/api/v1/prepare-display", JsonSerializer.Serialize(new
                {
                    width = lockDispW,
                    height = lockDispH,
                    fps = lockDispHz,
                    phoneW = lockDispW,
                    phoneH = lockDispH,
                    hdr = _hdrEnabled,
                    dpiScale = _preferredDpiScale,
                    clientName = $"PC-{Environment.MachineName}",
                    clientId = $"pc_{Environment.MachineName.ToLowerInvariant()}",
                    os = "Windows",
                    version = AppSettings.AppVersionString
                }), 7500, ct).ConfigureAwait(false);
                if (prep.Status == 200) _preparedDisplayOnHost = true;
            }
            catch { }

            // 3. Negotiate UltraLink v8.0 Stream (AV1 / HEVC Main10 / H.264 + HDR10 + True Color 4:4:4 + RS-FEC)
            _localSupportsAv1 = HasMediaFoundationDecoder(MFVideoFormat_AV1);
            bool canHevc = HasMediaFoundationDecoder(VideoFormatGuids.Hevc);
            string reqCodec = _requestedCodec;
            if (reqCodec == "av1" && !_localSupportsAv1) reqCodec = canHevc ? "hevc" : "h264";
            if (reqCodec == "hevc" && !canHevc) reqCodec = "h264";
            string hello = JsonSerializer.Serialize(new
            {
                auth = _activeAuth,
                acctAuth = _acctAuth,
                clientName = $"PC-{Environment.MachineName}",
                clientId = $"pc_{Environment.MachineName.ToLowerInvariant()}",
                os = "Windows",
                version = AppSettings.AppVersionString,
                width = _videoW,
                height = _videoH,
                fps = _targetFps,
                bitrateKbps = _targetBitrateKbps,
                codec = reqCodec,
                supportAv1 = _localSupportsAv1,
                hdr = _hdrEnabled,
                chroma444 = _chroma444Enabled,
                support444 = true,
                supportRsFec = true,
                isWan = _transport.IsWan,
                audio = true
            });
            _rel.SendMessage(UltraLinkProtocol.MSG_HELLO, Encoding.UTF8.GetBytes(hello));

            using var waitCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            waitCts.CancelAfter(6500);
            using var welcomeDoc = await _welcomeTcs.Task.WaitAsync(waitCts.Token).ConfigureAwait(false);
            var root = welcomeDoc.RootElement;
            if (!root.TryGetProperty("ok", out var okEl) || !okEl.GetBoolean())
            {
                string err = root.TryGetProperty("error", out var eEl) ? (eEl.GetString() ?? "拒绝连接") : "拒绝连接";
                throw new InvalidOperationException(err);
            }

            _videoW = root.TryGetProperty("width", out var wEl) ? wEl.GetInt32() : _videoW;
            _videoH = root.TryGetProperty("height", out var hEl) ? hEl.GetInt32() : _videoH;
            _hostMonitorW = root.TryGetProperty("monitorWidth", out var mwEl) ? mwEl.GetInt32() : _videoW;
            _hostMonitorH = root.TryGetProperty("monitorHeight", out var mhEl) ? mhEl.GetInt32() : _videoH;
            string codec = root.TryGetProperty("codec", out var cEl) ? (cEl.GetString() ?? "h264") : "h264";
            _hdrEnabled = root.TryGetProperty("hdr", out var hOut) && hOut.GetBoolean();
            _chroma444Enabled = root.TryGetProperty("chroma444", out var c444Out) && c444Out.GetBoolean();
            _activeCodec = codec.Contains("av1", StringComparison.OrdinalIgnoreCase) ? "AV1"
                         : (codec.Contains("hevc", StringComparison.OrdinalIgnoreCase) ? "HEVC" : "H.264");
            _connected = true;

            InitAudioPlayback();
            _decodeTask = Task.Run(() => DecodeWorkerLoop(codec, ct), ct);
            _ = Task.Run(() => RefreshRemoteDisplaysAsync(ct), ct);

            Dispatcher.Invoke(() =>
            {
                var fade = new DoubleAnimation(1, 0, TimeSpan.FromMilliseconds(220))
                {
                    EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
                };
                fade.Completed += (_, _) =>
                {
                    OverlayStatusBox.Visibility = Visibility.Collapsed;
                    SyncDxgiSwapChainVisibility();
                };
                OverlayStatusBox.BeginAnimation(OpacityProperty, fade);
                ChkHdrMode.IsChecked = _hdrEnabled;
                ChkTrueColor444.IsChecked = _chroma444Enabled;
                UpdateLockedHostDisplayHint();
                RefreshOptionChipVisuals();
                UpdateLocalCursorVisibility();
            });
        }
        catch (Exception ex)
        {
            if (!ct.IsCancellationRequested)
            {
                SetOverlay($"连接失败: {ex.Message}", "请检查电脑端密码与网络状态", showCloseBtn: true);
            }
        }
    }

    // ==================== UU-Remote Floating Control Center & Popovers ====================

    private bool IsAnyPopoverOpen() =>
        PopoverDisplay.Visibility == Visibility.Visible
        || PopoverInput.Visibility == Visibility.Visible
        || PopoverPeripherals.Visibility == Visibility.Visible
        || PopoverAudio.Visibility == Visibility.Visible
        || PopoverTools.Visibility == Visibility.Visible;

    private void CloseAllPopovers()
    {
        PopoverBackdrop.Visibility = Visibility.Collapsed;
        PopoverDisplay.Visibility = Visibility.Collapsed;
        PopoverInput.Visibility = Visibility.Collapsed;
        PopoverPeripherals.Visibility = Visibility.Collapsed;
        PopoverAudio.Visibility = Visibility.Collapsed;
        PopoverTools.Visibility = Visibility.Collapsed;
        UpdateBarButtonHighlights(null);
        UpdateLocalCursorVisibility();
        SyncDxgiSwapChainVisibility();
        if (!_barPinned && !TopControlBar.IsMouseOver)
        {
            _barAutoHideTimer.Stop();
            _barAutoHideTimer.Start();
        }
    }

    private void TogglePopover(Border target, System.Windows.Controls.Button sourceBtn)
    {
        bool alreadyOpen = target.Visibility == Visibility.Visible;
        CloseAllPopovers();
        if (alreadyOpen) return;

        ExpandTopBar(autoCollapseAfter: false);
        _barAutoHideTimer.Stop();
        PopoverBackdrop.Visibility = Visibility.Visible;
        target.Visibility = Visibility.Visible;
        target.Opacity = 0;
        target.BeginAnimation(OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(150))
        {
            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
        });
        UpdateBarButtonHighlights(sourceBtn);
        if (ReferenceEquals(target, PopoverDisplay))
        {
            Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Loaded, new Action(RefreshOptionChipVisuals));
        }
        UpdateLocalCursorVisibility();
        SyncDxgiSwapChainVisibility();
    }

    private void UpdateBarButtonHighlights(System.Windows.Controls.Button? activeBtn)
    {
        var activeFg = new SolidColorBrush(Color.FromRgb(0xFF, 0xFF, 0xFF));
        var normalFg = new SolidColorBrush(Color.FromRgb(0xF4, 0xF5, 0xF8));
        BtnMenuDisplay.Background = Brushes.Transparent;
        BtnMenuInput.Background = Brushes.Transparent;
        BtnMenuPeripherals.Background = Brushes.Transparent;
        BtnMenuAudio.Background = Brushes.Transparent;
        BtnMenuTools.Background = Brushes.Transparent;
        BtnMenuDisplay.Foreground = ReferenceEquals(activeBtn, BtnMenuDisplay) ? activeFg : normalFg;
        BtnMenuInput.Foreground = ReferenceEquals(activeBtn, BtnMenuInput) ? activeFg : normalFg;
        BtnMenuPeripherals.Foreground = ReferenceEquals(activeBtn, BtnMenuPeripherals) ? activeFg : normalFg;
        BtnMenuAudio.Foreground = ReferenceEquals(activeBtn, BtnMenuAudio) ? activeFg : normalFg;
        BtnMenuTools.Foreground = ReferenceEquals(activeBtn, BtnMenuTools) ? activeFg : normalFg;
        if (activeBtn != null)
        {
            TopBarFlowIndicator.Visibility = Visibility.Visible;
            TopBarFlowIndicator.MoveTo(activeBtn, animate: true);
        }
        else
        {
            TopBarFlowIndicator.Visibility = Visibility.Collapsed;
        }
    }

    private void ExpandTopBar(bool autoCollapseAfter = true)
    {
        if (_isMiniWindow) return;
        _barExpanded = true;
        TopPillCollapsed.Visibility = Visibility.Collapsed;
        TopPillStealthHandle.Visibility = Visibility.Collapsed;
        TopControlBar.Visibility = Visibility.Visible;
        SyncDxgiSwapChainVisibility();

        TopBarSlideTransform.BeginAnimation(TranslateTransform.YProperty,
            new DoubleAnimation(0, TimeSpan.FromMilliseconds(200))
            {
                EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
            });

        _barAutoHideTimer.Stop();
        if (autoCollapseAfter && !_barPinned && !IsAnyPopoverOpen())
        {
            _barAutoHideTimer.Start();
        }
    }

    private void CollapseTopBar()
    {
        if (_isMiniWindow || _barPinned || IsAnyPopoverOpen()) return;
        _barExpanded = false;
        _barAutoHideTimer.Stop();

        var anim = new DoubleAnimation(-64, TimeSpan.FromMilliseconds(180))
        {
            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseIn }
        };
        anim.Completed += (_, _) =>
        {
            if (!_barExpanded)
            {
                TopControlBar.Visibility = Visibility.Collapsed;
                UpdateCollapsedPillVisibility();
                SyncDxgiSwapChainVisibility();
            }
        };
        TopBarSlideTransform.BeginAnimation(TranslateTransform.YProperty, anim);
    }

    private void UpdateCollapsedPillVisibility()
    {
        if (_isMiniWindow || _barExpanded)
        {
            TopPillCollapsed.Visibility = Visibility.Collapsed;
            TopPillStealthHandle.Visibility = Visibility.Collapsed;
            return;
        }
        if (_isFullscreen && _stealthFullscreenBar)
        {
            TopPillCollapsed.Visibility = Visibility.Collapsed;
            TopPillStealthHandle.Visibility = Visibility.Visible;
        }
        else
        {
            TopPillStealthHandle.Visibility = Visibility.Collapsed;
            TopPillCollapsed.Visibility = Visibility.Visible;
        }
    }

    private void TopEdgeSensor_MouseEnter(object sender, System.Windows.Input.MouseEventArgs e)
    {
        if (!_relativeMouseMode) ExpandTopBar(autoCollapseAfter: true);
    }

    private void TopPillCollapsed_MouseEnter(object sender, System.Windows.Input.MouseEventArgs e)
    {
        if (!_relativeMouseMode) ExpandTopBar(autoCollapseAfter: true);
    }

    private void TopPillCollapsed_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        ExpandTopBar(autoCollapseAfter: true);
        e.Handled = true;
    }

    private void TopControlBar_MouseEnter(object sender, System.Windows.Input.MouseEventArgs e)
    {
        _barAutoHideTimer.Stop();
    }

    private void TopControlBar_MouseLeave(object sender, System.Windows.Input.MouseEventArgs e)
    {
        if (!_barPinned && !IsAnyPopoverOpen())
        {
            _barAutoHideTimer.Stop();
            _barAutoHideTimer.Start();
        }
    }

    private void PopoverBackdrop_MouseDown(object sender, MouseButtonEventArgs e)
    {
        CloseAllPopovers();
        e.Handled = true;
    }

    private void BtnMenuDisplay_Click(object sender, RoutedEventArgs e)
    {
        TogglePopover(PopoverDisplay, BtnMenuDisplay);
        if (PopoverDisplay.Visibility == Visibility.Visible)
        {
            DetectCurrentMonitorMode(out _localMonW, out _localMonH, out _localMonHz);
            RefreshOptionChipVisuals();
            _ = Task.Run(() => RefreshRemoteDisplaysAsync(_cts.Token));
        }
    }

    private void BtnMenuInput_Click(object sender, RoutedEventArgs e) => TogglePopover(PopoverInput, BtnMenuInput);

    private void BtnMenuPeripherals_Click(object sender, RoutedEventArgs e)
    {
        TogglePopover(PopoverPeripherals, BtnMenuPeripherals);
        if (PopoverPeripherals.Visibility == Visibility.Visible)
        {
            RefreshPeripherals(announceChanges: false);
        }
    }

    private void BtnMenuAudio_Click(object sender, RoutedEventArgs e) => TogglePopover(PopoverAudio, BtnMenuAudio);
    private void BtnMenuTools_Click(object sender, RoutedEventArgs e) => TogglePopover(PopoverTools, BtnMenuTools);

    private void BtnPinBar_Click(object sender, RoutedEventArgs e)
    {
        _barPinned = !_barPinned;
        BtnPinBar.Background = _barPinned
            ? new SolidColorBrush(Color.FromArgb(0x45, 0xE8, 0xC6, 0x84))
            : Brushes.Transparent;
        if (_barPinned)
        {
            _barAutoHideTimer.Stop();
            ExpandTopBar(autoCollapseAfter: false);
        }
        else
        {
            _barAutoHideTimer.Start();
        }
    }

    // ==================== True 100% Zero-Black-Bar Borderless Fullscreen & Mini-Window ====================

    private void BtnFullscreen_Click(object sender, RoutedEventArgs e) => ToggleFullscreen();

    private void ToggleFullscreen()
    {
        if (_isMiniWindow) ExitMiniWindow();
        if (_isFullscreen) ExitFullscreen();
        else EnterFullscreen();
    }

    private void EnterFullscreen()
    {
        if (_isFullscreen) return;
        CloseAllPopovers();
        SaveWindowedRect();

        _isFullscreen = true;
        IntPtr hwnd = new WindowInteropHelper(this).Handle;
        IntPtr hMon = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
        var mi = new MONITORINFOEX { cbSize = Marshal.SizeOf<MONITORINFOEX>() };
        bool gotMon = hMon != IntPtr.Zero && GetMonitorInfo(hMon, ref mi);

        // Critical WPF fix: ALWAYS return to Normal before stripping chrome so Windows covers the Taskbar 100%
        WindowState = WindowState.Normal;
        WindowStyle = WindowStyle.None;
        ResizeMode = ResizeMode.NoResize;

        if (gotMon && mi.rcMonitor.Width > 0 && mi.rcMonitor.Height > 0)
        {
            // Cover exact physical monitor rectangle pixel-for-pixel (0px gap, multi-monitor & mixed-DPI safe!)
            SetWindowPos(hwnd, IntPtr.Zero,
                mi.rcMonitor.Left, mi.rcMonitor.Top,
                mi.rcMonitor.Width, mi.rcMonitor.Height,
                SWP_FRAMECHANGED | SWP_SHOWWINDOW | SWP_NOOWNERZORDER);
        }
        else
        {
            WindowState = WindowState.Maximized;
        }

        TxtFullscreenLabel.Text = "退出全屏";
        DetectCurrentMonitorMode(out int newW, out int newH, out int newHz);
        bool monChanged = (newW != _localMonW || newH != _localMonH);
        _localMonW = newW; _localMonH = newH; _localMonHz = newHz;

        // Auto-collapse top bar cleanly after 1.6s so user immediately enjoys 100% unobstructed full screen
        if (!_barPinned)
        {
            CollapseTopBar();
        }
        UpdateCollapsedPillVisibility();

        if (monChanged && _connected && _resMode == "auto")
        {
            _ = RematchVirtualDisplayToLocalAsync();
        }
    }

    private void ExitFullscreen()
    {
        if (!_isFullscreen) return;
        CloseAllPopovers();
        if (_relativeMouseMode) SetRelativeMouseLock(false);

        _isFullscreen = false;
        WindowStyle = WindowStyle.SingleBorderWindow;
        ResizeMode = ResizeMode.CanResize;
        if (_hasSavedRestoreRect)
        {
            WindowState = WindowState.Normal;
            Left = _restoreLeft;
            Top = _restoreTop;
            Width = _restoreWidth;
            Height = _restoreHeight;
            if (_restoreState == WindowState.Maximized)
            {
                WindowState = WindowState.Maximized;
            }
        }
        else
        {
            WindowState = WindowState.Normal;
            SizeWindowedComfortably();
        }

        TxtFullscreenLabel.Text = "全屏 (F11)";
        UpdateCollapsedPillVisibility();
    }

    private void SaveWindowedRect()
    {
        if (_isFullscreen || _isMiniWindow) return;
        _restoreState = WindowState;
        if (WindowState == WindowState.Normal)
        {
            _restoreLeft = Left;
            _restoreTop = Top;
            _restoreWidth = Width;
            _restoreHeight = Height;
        }
        else
        {
            _restoreLeft = RestoreBounds.Left;
            _restoreTop = RestoreBounds.Top;
            _restoreWidth = RestoreBounds.Width;
            _restoreHeight = RestoreBounds.Height;
        }
        _hasSavedRestoreRect = true;
    }

    private void BtnToggleMiniWindow_Click(object sender, RoutedEventArgs e)
    {
        CloseAllPopovers();
        if (_isMiniWindow) ExitMiniWindow();
        else EnterMiniWindow();
    }

    private void EnterMiniWindow()
    {
        if (_isMiniWindow) return;
        if (_isFullscreen) ExitFullscreen();
        if (_relativeMouseMode) SetRelativeMouseLock(false);
        SaveWindowedRect();

        _isMiniWindow = true;
        TopControlBar.Visibility = Visibility.Collapsed;
        TopPillCollapsed.Visibility = Visibility.Collapsed;
        TopPillStealthHandle.Visibility = Visibility.Collapsed;
        TelemetryHud.Visibility = Visibility.Collapsed;
        MiniWindowChrome.Visibility = Visibility.Visible;

        WindowState = WindowState.Normal;
        WindowStyle = WindowStyle.None;
        ResizeMode = ResizeMode.CanResize;
        Topmost = true;

        var wa = SystemParameters.WorkArea;
        Width = 480;
        Height = 290;
        Left = wa.Right - Width - 22;
        Top = wa.Bottom - Height - 22;
        SyncDxgiSwapChainVisibility();
        ShowToast("已进入小窗置顶监控模式（按 Alt+G 还原）");
    }

    private void ExitMiniWindow()
    {
        if (!_isMiniWindow) return;
        _isMiniWindow = false;
        MiniWindowChrome.Visibility = Visibility.Collapsed;
        Topmost = false;
        WindowStyle = WindowStyle.SingleBorderWindow;
        ResizeMode = ResizeMode.CanResize;
        if (_hasSavedRestoreRect)
        {
            Left = _restoreLeft;
            Top = _restoreTop;
            Width = _restoreWidth;
            Height = _restoreHeight;
            WindowState = _restoreState;
        }
        TelemetryHud.Visibility = _hudVisible ? Visibility.Visible : Visibility.Collapsed;
        UpdateCollapsedPillVisibility();
        SyncDxgiSwapChainVisibility();
        ShowToast("已退出小窗模式");
    }

    private void MiniWindowChrome_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ClickCount == 2)
        {
            ExitMiniWindow();
            return;
        }
        try { DragMove(); } catch { }
    }

    private void Window_SizeChanged(object sender, SizeChangedEventArgs e)
    {
        // Keep exact monitor bounds if DPI/display scales while in fullscreen
        if (_isFullscreen && WindowState == WindowState.Maximized)
        {
            WindowState = WindowState.Normal;
            IntPtr hwnd = new WindowInteropHelper(this).Handle;
            IntPtr hMon = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
            var mi = new MONITORINFOEX { cbSize = Marshal.SizeOf<MONITORINFOEX>() };
            if (hMon != IntPtr.Zero && GetMonitorInfo(hMon, ref mi) && mi.rcMonitor.Width > 0)
            {
                SetWindowPos(hwnd, IntPtr.Zero, mi.rcMonitor.Left, mi.rcMonitor.Top,
                    mi.rcMonitor.Width, mi.rcMonitor.Height, SWP_FRAMECHANGED | SWP_SHOWWINDOW | SWP_NOOWNERZORDER);
            }
        }
    }

    // ==================== Display Scaling, Resolution, FPS, Bitrate & Multi-Monitor Switching ====================

    private void ApplyScaleMode(string mode, bool showToast)
    {
        _scaleMode = mode;
        switch (mode)
        {
            case "fit":
                ImgVideo.Stretch = Stretch.Uniform;
                ImgVideo.HorizontalAlignment = System.Windows.HorizontalAlignment.Center;
                ImgVideo.VerticalAlignment = VerticalAlignment.Center;
                break;
            case "crop":
                ImgVideo.Stretch = Stretch.UniformToFill;
                ImgVideo.HorizontalAlignment = System.Windows.HorizontalAlignment.Center;
                ImgVideo.VerticalAlignment = VerticalAlignment.Center;
                break;
            default:
                _scaleMode = "fill";
                ImgVideo.Stretch = Stretch.Fill;
                ImgVideo.HorizontalAlignment = System.Windows.HorizontalAlignment.Stretch;
                ImgVideo.VerticalAlignment = VerticalAlignment.Stretch;
                break;
        }
        _activeRenderer?.SetScaleMode(_scaleMode);
        RefreshOptionChipVisuals();
    }

    private void BtnScaleMode_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string tag)
        {
            ApplyScaleMode(tag, showToast: false);
            if (_settings != null)
            {
                _settings.Current.RemoteViewerScaleMode = _scaleMode;
                _settings.Save();
            }
        }
    }

    private void BtnResPreset_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button b || b.Tag is not string tag) return;
        _resMode = tag;
        double hostAspect = (_hostMonitorW > 0 && _hostMonitorH > 0)
            ? (double)_hostMonitorW / _hostMonitorH
            : (double)_localMonW / Math.Max(1, _localMonH);

        int recBitrateKbps;
        switch (tag)
        {
            case "4k":
                (_videoW, _videoH) = VirtualDisplayManager.ComputeAspectMatchedResolution(hostAspect, 3840, 2160);
                recBitrateKbps = _transport.IsWan ? 30000 : 80000;
                break;
            case "2k":
                (_videoW, _videoH) = VirtualDisplayManager.ComputeAspectMatchedResolution(hostAspect, 2560, 1440);
                recBitrateKbps = _transport.IsWan ? 18000 : 35000;
                break;
            case "1080p":
                (_videoW, _videoH) = VirtualDisplayManager.ComputeAspectMatchedResolution(hostAspect, 1920, 1080);
                recBitrateKbps = _transport.IsWan ? 12000 : 18000;
                break;
            default:
                (_videoW, _videoH) = VirtualDisplayManager.ComputeAspectMatchedResolution(hostAspect, 1280, 720);
                recBitrateKbps = _transport.IsWan ? 6000 : 8000;
                break;
        }

        _targetBitrateKbps = recBitrateKbps;
        _suppressUiEvents = true;
        SldBitrate.Value = Math.Clamp(_targetBitrateKbps / 1000, (int)SldBitrate.Minimum, (int)SldBitrate.Maximum);
        LblBitrateVal.Text = $"{(int)SldBitrate.Value} Mbps";
        _suppressUiEvents = false;

        RefreshOptionChipVisuals();
        SendStreamReconfig();
    }

    private void BtnFpsPreset_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string s && int.TryParse(s, out int hz))
        {
            _targetFps = Math.Clamp(hz, 30, 120);
            if (_settings != null)
            {
                _settings.Current.DefaultFps = _targetFps;
                _settings.Save();
            }
            RefreshOptionChipVisuals();
            SendStreamReconfig();
        }
    }

    private void BtnDpiScale_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button b || b.Tag is not string s || !int.TryParse(s, out int scale)) return;
        _hostDpiScale = Math.Clamp(scale, 100, 250);
        _preferredDpiScale = _hostDpiScale;
        if (_settings != null)
        {
            _settings.Current.RemoteViewerPreferredDpiScale = _preferredDpiScale;
            _settings.Save();
        }
        RefreshOptionChipVisuals();
        if (!_connected) return;
        _ = Task.Run(async () =>
        {
            try
            {
                var resp = await CallRpcAsync("/api/v1/set-dpi",
                    JsonSerializer.Serialize(new { scale = _hostDpiScale, deviceName = _activeDisplayName }), 4000, _cts.Token).ConfigureAwait(false);
                if (resp.Status == 200 && resp.Body.Length > 0)
                {
                    using var doc = JsonDocument.Parse(resp.Body);
                    if (doc.RootElement.TryGetProperty("scale", out var scEl) && scEl.TryGetInt32(out int applied))
                    {
                        _ = Dispatcher.BeginInvoke(() =>
                        {
                            _hostDpiScale = applied;
                            _preferredDpiScale = applied;
                            if (_settings != null)
                            {
                                _settings.Current.RemoteViewerPreferredDpiScale = applied;
                                _settings.Save();
                            }
                            RefreshOptionChipVisuals();
                        });
                    }
                }
            }
            catch { }
        });
    }

    private void BtnCodecPreset_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button b || b.Tag is not string tag) return;
        if (tag == "av1" && !_localSupportsAv1) return;
        _requestedCodec = tag;
        if (_settings != null)
        {
            _settings.Current.PreferredCodec = tag;
            _settings.Save();
        }
        RefreshOptionChipVisuals();
        SendStreamReconfig();
    }

    private void ChkHdrMode_Click(object sender, RoutedEventArgs e)
    {
        _hdrEnabled = ChkHdrMode.IsChecked == true;
        if (_settings != null)
        {
            _settings.Current.EnableHdr = _hdrEnabled;
            _settings.Save();
        }
        SendStreamReconfig();
    }

    private void ChkTrueColor444_Click(object sender, RoutedEventArgs e)
    {
        _chroma444Enabled = ChkTrueColor444.IsChecked == true;
        if (_settings != null)
        {
            _settings.Current.EnableTrueColor444 = _chroma444Enabled;
            _settings.Save();
        }
        SendStreamReconfig();
    }

    private void SldBitrate_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (_suppressUiEvents || !IsLoaded) return;
        int mbps = (int)Math.Round(e.NewValue);
        LblBitrateVal.Text = $"{mbps} Mbps";
        _targetBitrateKbps = mbps * 1000;
        _bitrateDebounceTimer.Stop();
        _bitrateDebounceTimer.Start();
    }

    private void SendStreamReconfig()
    {
        if (!_connected || _rel == null) return;
        string json = JsonSerializer.Serialize(new
        {
            width = _videoW,
            height = _videoH,
            fps = _targetFps,
            bitrateKbps = _targetBitrateKbps,
            codec = _requestedCodec,
            supportAv1 = _localSupportsAv1,
            hdr = _hdrEnabled,
            chroma444 = _chroma444Enabled,
            support444 = true
        });
        _rel.SendMessage(UltraLinkProtocol.MSG_RECONFIG, Encoding.UTF8.GetBytes(json));
    }

    private void BtnLockVdd4k120_Click(object sender, RoutedEventArgs e)
    {
        DetectCurrentMonitorMode(out _localMonW, out _localMonH, out _localMonHz);
        double localAsp = (double)Math.Max(640, _localMonW) / Math.Max(360, _localMonH);
        var (k4w, k4h) = VirtualDisplayManager.ComputeAspectMatchedResolution(localAsp, 3840, 2160);
        if (_settings != null)
        {
            _settings.Current.LockedVirtualDisplayPreset = "auto_4k";
            _settings.Save();
        }
        TxtCustomVddW.Text = k4w.ToString();
        TxtCustomVddH.Text = k4h.ToString();
        _ = LockHostVirtualDisplayAsync(k4w, k4h, 120);
    }

    private void BtnMatchVirtualDisplay_Click(object sender, RoutedEventArgs e)
    {
        DetectCurrentMonitorMode(out _localMonW, out _localMonH, out _localMonHz);
        int nw = Align8(_localMonW, 640, 4096);
        int nh = Align8(_localMonH, 360, 2160);
        int nhz = Math.Clamp(_localMonHz, 60, 120);
        if (_settings != null)
        {
            _settings.Current.LockedVirtualDisplayPreset = "native";
            _settings.Save();
        }
        TxtCustomVddW.Text = nw.ToString();
        TxtCustomVddH.Text = nh.ToString();
        _ = LockHostVirtualDisplayAsync(nw, nh, nhz);
    }

    private void BtnApplyCustomVdd_Click(object sender, RoutedEventArgs e)
    {
        if (!int.TryParse(TxtCustomVddW.Text?.Trim(), out int cw) || !int.TryParse(TxtCustomVddH.Text?.Trim(), out int ch))
        {
            ShowToast("请输入有效的自定义虚拟屏宽高（如 3840 × 1728）");
            return;
        }
        cw = Align8(cw, 640, 4096);
        ch = Align8(ch, 360, 2160);
        TxtCustomVddW.Text = cw.ToString();
        TxtCustomVddH.Text = ch.ToString();
        if (_settings != null)
        {
            _settings.Current.CustomVirtualWidth = cw;
            _settings.Current.CustomVirtualHeight = ch;
            _settings.Current.LockedVirtualDisplayPreset = "custom";
            _settings.Save();
        }
        _ = LockHostVirtualDisplayAsync(cw, ch, 120);
    }

    private Task RematchVirtualDisplayToLocalAsync() => LockHostVirtualDisplayAsync(_videoW, _videoH, _targetFps);

    private async Task LockHostVirtualDisplayAsync(int dispW, int dispH, int dispHz)
    {
        if (!_connected) return;
        try
        {
            var resp = await CallRpcAsync("/api/v1/prepare-display", JsonSerializer.Serialize(new
            {
                width = dispW,
                height = dispH,
                fps = dispHz,
                phoneW = dispW,
                phoneH = dispH,
                hdr = _hdrEnabled,
                dpiScale = _preferredDpiScale,
                clientName = $"PC-{Environment.MachineName}",
                os = "Windows",
                version = AppSettings.AppVersionString
            }), 8000, _cts.Token).ConfigureAwait(false);

            if (resp.Status == 200)
            {
                _preparedDisplayOnHost = true;
                _hostMonitorW = dispW;
                _hostMonitorH = dispH;
                await CallRpcAsync("/api/v1/switch-display", JsonSerializer.Serialize(new { deviceName = "" }), 3000, _cts.Token).ConfigureAwait(false);
                Dispatcher.Invoke(() =>
                {
                    UpdateLockedHostDisplayHint();
                    SendStreamReconfig();
                });
                await RefreshRemoteDisplaysAsync(_cts.Token).ConfigureAwait(false);
            }
            else
            {
                Dispatcher.Invoke(() => SendStreamReconfig());
            }
        }
        catch
        {
            Dispatcher.Invoke(() => SendStreamReconfig());
        }
    }

    private void UpdateLockedHostDisplayHint()
    {
        if (_hostMonitorW > 0 && _hostMonitorH > 0)
            LblLockedHostDisplay.Text = $"虚拟屏分辨率 · {_hostMonitorW}×{_hostMonitorH}";
        else
            LblLockedHostDisplay.Text = "虚拟屏分辨率";
    }

    private void BtnRefreshDisplays_Click(object sender, RoutedEventArgs e)
    {
        _ = Task.Run(() => RefreshRemoteDisplaysAsync(_cts.Token));
    }

    private async Task RefreshRemoteDisplaysAsync(CancellationToken ct)
    {
        try
        {
            var resp = await CallRpcAsync("/api/v1/displays", "", 4000, ct).ConfigureAwait(false);
            if (resp.Status != 200 || resp.Body.Length == 0) return;

            using var doc = JsonDocument.Parse(resp.Body);
            var root = doc.RootElement;
            bool priv = root.TryGetProperty("privacyMode", out var pm) && pm.GetBoolean();
            string activeDisp = root.TryGetProperty("activeDisplay", out var ad) ? (ad.GetString() ?? "") : "";
            int activeDpi = root.TryGetProperty("activeDpiScale", out var dpiEl) && dpiEl.TryGetInt32(out int dv) ? dv : _hostDpiScale;

            var list = new List<RemoteDisplayInfo>();
            if (root.TryGetProperty("displays", out var arr) && arr.ValueKind == JsonValueKind.Array)
            {
                foreach (var item in arr.EnumerateArray())
                {
                    list.Add(new RemoteDisplayInfo
                    {
                        Name = item.TryGetProperty("name", out var n) ? (n.GetString() ?? "") : "",
                        Friendly = item.TryGetProperty("friendly", out var f) ? (f.GetString() ?? "") : "",
                        IsVirtual = item.TryGetProperty("isVirtual", out var v) && v.GetBoolean(),
                        IsPrimary = item.TryGetProperty("isPrimary", out var p) && p.GetBoolean(),
                        Width = item.TryGetProperty("width", out var w) ? w.GetInt32() : 0,
                        Height = item.TryGetProperty("height", out var h) ? h.GetInt32() : 0,
                        Hz = item.TryGetProperty("hz", out var hz) ? hz.GetInt32() : 60
                    });
                }
            }

            Dispatcher.Invoke(() =>
            {
                _privacyEnabled = priv;
                UpdatePrivacyButtonVisual();
                _activeDisplayName = activeDisp;
                if (activeDpi >= 100 && activeDpi <= 250) _hostDpiScale = activeDpi;
                _remoteDisplays = list;
                RenderDisplaysChips();
                RefreshOptionChipVisuals();
            });
        }
        catch { }
    }

    private void RenderDisplaysChips()
    {
        PanelDisplaysList.Children.Clear();
        if (_remoteDisplays.Count == 0)
        {
            PanelDisplaysList.Children.Add(new TextBlock
            {
                Text = "当前捕获默认显示器",
                Foreground = new SolidColorBrush(Color.FromRgb(148, 163, 184)),
                FontSize = 11.5,
                Margin = new Thickness(0, 2, 0, 2)
            });
            return;
        }

        for (int i = 0; i < _remoteDisplays.Count; i++)
        {
            var d = _remoteDisplays[i];
            bool isSelected = (!string.IsNullOrEmpty(_activeDisplayName)
                               && string.Equals(_activeDisplayName, d.Name, StringComparison.OrdinalIgnoreCase))
                              || (string.IsNullOrEmpty(_activeDisplayName)
                                  && (d.IsVirtual || (i == 0 && !_remoteDisplays.Any(x => x.IsVirtual))));
            string shortTag = d.IsVirtual ? "虚拟超级屏" : $"屏幕 {i + 1}{(d.IsPrimary ? " (主)" : "")}";
            string sizeInfo = (d.Width > 0 && d.Height > 0) ? $" · {d.Width}×{d.Height}" : "";

            var btn = new System.Windows.Controls.Button
            {
                Content = $"{shortTag}{sizeInfo}",
                Style = (Style)FindResource("OptionChipBtn"),
                Margin = new Thickness(0, 0, 6, 6),
                Tag = d.Name
            };
            ApplyChipActiveStyle(btn, isSelected);
            btn.Click += (_, _) => _ = SwitchRemoteDisplayAsync(d);
            PanelDisplaysList.Children.Add(btn);
        }
    }

    private async Task SwitchRemoteDisplayAsync(RemoteDisplayInfo disp)
    {
        if (!_connected) return;
        try
        {
            var resp = await CallRpcAsync("/api/v1/switch-display",
                JsonSerializer.Serialize(new { deviceName = disp.Name }), 4000, _cts.Token).ConfigureAwait(false);
            if (resp.Status == 200)
            {
                Dispatcher.Invoke(() =>
                {
                    _activeDisplayName = disp.Name;
                    RenderDisplaysChips();
                    SendFastIdr();
                });
                _ = Task.Run(() => RefreshRemoteDisplaysAsync(_cts.Token));
            }
        }
        catch { }
    }

    private void CycleRemoteDisplay()
    {
        if (_remoteDisplays.Count < 2)
        {
            _ = Task.Run(() => RefreshRemoteDisplaysAsync(_cts.Token));
            ShowToast("被控端当前仅有 1 个可用屏幕");
            return;
        }
        int curIdx = _remoteDisplays.FindIndex(d => string.Equals(d.Name, _activeDisplayName, StringComparison.OrdinalIgnoreCase));
        int nextIdx = (curIdx + 1) % _remoteDisplays.Count;
        _ = SwitchRemoteDisplayAsync(_remoteDisplays[nextIdx]);
    }

    private void RefreshOptionChipVisuals()
    {
        void StyleFlowBtn(System.Windows.Controls.Button btn, bool active, bool goldText)
        {
            btn.Background = Brushes.Transparent;
            btn.BorderBrush = Brushes.Transparent;
            btn.Foreground = active
                ? (goldText ? new SolidColorBrush(Color.FromRgb(0x0B, 0x0E, 0x15)) : Brushes.White)
                : new SolidColorBrush(Color.FromRgb(0xB8, 0xC4, 0xD6));
            btn.FontWeight = active ? FontWeights.Bold : FontWeights.SemiBold;
        }

        StyleFlowBtn(BtnRes4K, _resMode == "4k", goldText: true);
        StyleFlowBtn(BtnRes2K, _resMode == "2k", goldText: true);
        StyleFlowBtn(BtnRes1080, _resMode == "1080p", goldText: true);
        StyleFlowBtn(BtnRes720, _resMode == "720p", goldText: true);
        ResFlowIndicator?.MoveTo(_resMode switch
        {
            "4k" => BtnRes4K,
            "2k" => BtnRes2K,
            "1080p" => BtnRes1080,
            _ => BtnRes720
        }, animate: PopoverDisplay.Visibility == Visibility.Visible);

        StyleFlowBtn(BtnFps120, _targetFps >= 105, goldText: false);
        StyleFlowBtn(BtnFps90, _targetFps >= 75 && _targetFps < 105, goldText: false);
        StyleFlowBtn(BtnFps60, _targetFps >= 50 && _targetFps < 75, goldText: false);
        StyleFlowBtn(BtnFps30, _targetFps < 50, goldText: false);
        FpsFlowIndicator?.MoveTo(_targetFps >= 105 ? BtnFps120 : (_targetFps >= 75 ? BtnFps90 : (_targetFps >= 50 ? BtnFps60 : BtnFps30)),
            animate: PopoverDisplay.Visibility == Visibility.Visible);

        ApplyChipActiveStyle(BtnDpi100, _hostDpiScale <= 112);
        ApplyChipActiveStyle(BtnDpi125, _hostDpiScale > 112 && _hostDpiScale <= 137);
        ApplyChipActiveStyle(BtnDpi150, _hostDpiScale > 137 && _hostDpiScale <= 162);
        ApplyChipActiveStyle(BtnDpi175, _hostDpiScale > 162 && _hostDpiScale <= 187);
        ApplyChipActiveStyle(BtnDpi200, _hostDpiScale > 187 && _hostDpiScale <= 225);
        ApplyChipActiveStyle(BtnDpi250, _hostDpiScale > 225);

        StyleFlowBtn(BtnCodecAuto, _requestedCodec == "auto", goldText: false);
        StyleFlowBtn(BtnCodecAv1, _requestedCodec == "av1", goldText: false);
        StyleFlowBtn(BtnCodecHevc, _requestedCodec == "hevc", goldText: false);
        StyleFlowBtn(BtnCodecH264, _requestedCodec == "h264", goldText: false);
        CodecFlowIndicator?.MoveTo(_requestedCodec switch
        {
            "av1" => BtnCodecAv1,
            "hevc" => BtnCodecHevc,
            "h264" => BtnCodecH264,
            _ => BtnCodecAuto
        }, animate: PopoverDisplay.Visibility == Visibility.Visible);

        StyleFlowBtn(BtnScaleFill, _scaleMode == "fill", goldText: true);
        StyleFlowBtn(BtnScaleCrop, _scaleMode == "crop", goldText: true);
        StyleFlowBtn(BtnScaleFit, _scaleMode == "fit", goldText: true);
        ScaleFlowIndicator?.MoveTo(_scaleMode switch
        {
            "crop" => BtnScaleCrop,
            "fit" => BtnScaleFit,
            _ => BtnScaleFill
        }, animate: PopoverDisplay.Visibility == Visibility.Visible);
    }

    private static void ApplyChipActiveStyle(System.Windows.Controls.Button btn, bool active)
    {
        if (active)
        {
            btn.Background = new SolidColorBrush(Color.FromArgb(0x46, 0x3F, 0xE3, 0xC5));
            btn.BorderBrush = new SolidColorBrush(Color.FromRgb(0x3F, 0xE3, 0xC5));
            btn.Foreground = Brushes.White;
        }
        else
        {
            btn.Background = new SolidColorBrush(Color.FromArgb(0x22, 0x1E, 0x26, 0x32));
            btn.BorderBrush = new SolidColorBrush(Color.FromArgb(0x32, 0xFF, 0xFF, 0xFF));
            btn.Foreground = new SolidColorBrush(Color.FromRgb(203, 213, 225));
        }
    }

    // ==================== Privacy Screen, Audio, Clipboard, Screenshot, Shortcuts & Power ====================

    private void BtnPrivacyToggle_Click(object sender, RoutedEventArgs e)
    {
        CloseAllPopovers();
        bool next = !_privacyEnabled;
        _ = Task.Run(async () =>
        {
            var resp = await CallRpcAsync("/api/v1/remote-action",
                JsonSerializer.Serialize(new { action = next ? "privacy_on" : "privacy_off" }), 4000, _cts.Token).ConfigureAwait(false);
            string msg = next ? "已开启防窥隐私屏（本地黑屏）" : "已关闭防窥隐私屏";
            bool ok = resp.Status == 200;
            try
            {
                if (resp.Body.Length > 0)
                {
                    using var doc = JsonDocument.Parse(resp.Body);
                    if (doc.RootElement.TryGetProperty("message", out var m)) msg = m.GetString() ?? msg;
                    else if (doc.RootElement.TryGetProperty("error", out var err)) msg = err.GetString() ?? msg;
                }
            }
            catch { }

            Dispatcher.Invoke(() =>
            {
                if (ok) _privacyEnabled = next;
                UpdatePrivacyButtonVisual();
                ShowToast(msg);
            });
        });
    }

    private void UpdatePrivacyButtonVisual()
    {
        if (_privacyEnabled)
        {
            BtnPrivacyToggle.Background = new SolidColorBrush(Color.FromArgb(0x4D, 0x8B, 0x5C, 0xF6));
            TxtPrivacyLabel.Text = "隐私屏·开";
            TxtPrivacyLabel.Foreground = new SolidColorBrush(Color.FromRgb(221, 214, 254));
        }
        else
        {
            BtnPrivacyToggle.Background = Brushes.Transparent;
            TxtPrivacyLabel.Text = "隐私屏";
            TxtPrivacyLabel.Foreground = new SolidColorBrush(Color.FromRgb(241, 245, 249));
        }
    }

    private void ChkLocalAudio_Click(object sender, RoutedEventArgs e)
    {
        _localAudioEnabled = ChkLocalAudio.IsChecked == true;
        TxtAudioIcon.Text = _localAudioEnabled ? "🔊" : "🔇";
        try
        {
            if (_localAudioEnabled) _waveOut?.Play();
            else _waveOut?.Pause();
        }
        catch { }
    }

    private void ChkHostMute_Click(object sender, RoutedEventArgs e)
    {
        _hostMuted = ChkHostMute.IsChecked == true;
        _ = SendRemoteActionAsync(_hostMuted ? "mute" : "unmute");
    }

    private void ChkSystemKeyCapture_Click(object sender, RoutedEventArgs e)
    {
        _systemKeyCaptureEnabled = ChkSystemKeyCapture.IsChecked == true;
    }

    private void ChkRelativeMouse_Click(object sender, RoutedEventArgs e)
    {
        SetRelativeMouseLock(ChkRelativeMouse.IsChecked == true);
    }

    private void UpdateLocalCursorVisibility()
    {
        bool shouldHide = _connected && _isWindowActive && (_hideLocalCursor || _relativeMouseMode) && !IsAnyPopoverOpen();
        VideoHostGrid.Cursor = shouldHide ? System.Windows.Input.Cursors.None : System.Windows.Input.Cursors.Arrow;
        SwapChainHost.HideLocalCursor = shouldHide;
        Mouse.UpdateCursor();
    }

    private void SyncDxgiSwapChainVisibility()
    {
        bool canDirect = _connected
                         && _activeRenderer != null
                         && !_barExpanded
                         && !IsAnyPopoverOpen()
                         && !_hudVisible
                         && !_isMiniWindow
                         && OverlayStatusBox.Visibility != Visibility.Visible
                         && ToastBanner.Visibility != Visibility.Visible;

        if (canDirect)
        {
            if (SwapChainHost.Visibility != Visibility.Visible)
                SwapChainHost.Visibility = Visibility.Visible;
            if (SwapChainHost.NativeHwnd != IntPtr.Zero)
            {
                if (!_activeRenderer!.HasActiveSwapChain)
                    _activeRenderer.AttachSwapChain(SwapChainHost.NativeHwnd, Math.Max(64, SwapChainHost.PixelWidth), Math.Max(64, SwapChainHost.PixelHeight));
                _activeRenderer.SetScaleMode(_scaleMode);
                _activeRenderer.SetSwapChainEnabled(true);
            }
        }
        else
        {
            _activeRenderer?.SetSwapChainEnabled(false);
            if (SwapChainHost.Visibility != Visibility.Collapsed)
                SwapChainHost.Visibility = Visibility.Collapsed;
        }
    }

    private bool TryMapPixelPointToRemote(int px, int py, int pw, int ph, out short mx, out short my)
    {
        mx = 0; my = 0;
        if (pw <= 0 || ph <= 0 || _videoW <= 0 || _videoH <= 0) return false;
        double u = (double)px / pw;
        double v = (double)py / ph;
        double vidAsp = (double)_videoW / _videoH;
        double dstAsp = (double)pw / ph;
        if (_scaleMode == "fit")
        {
            if (dstAsp > vidAsp) { double sx = dstAsp / vidAsp; u = u * sx + (1.0 - sx) * 0.5; }
            else { double sy = vidAsp / dstAsp; v = v * sy + (1.0 - sy) * 0.5; }
        }
        else if (_scaleMode == "crop")
        {
            if (dstAsp > vidAsp) { double sy = vidAsp / dstAsp; v = v * sy + (1.0 - sy) * 0.5; }
            else { double sx = dstAsp / vidAsp; u = u * sx + (1.0 - sx) * 0.5; }
        }
        u = Math.Clamp(u, 0.0, 1.0);
        v = Math.Clamp(v, 0.0, 1.0);
        mx = (short)Math.Clamp((int)Math.Round(u * _videoW), 0, Math.Max(0, _videoW - 1));
        my = (short)Math.Clamp((int)Math.Round(v * _videoH), 0, Math.Max(0, _videoH - 1));
        return true;
    }

    private void ChkHideLocalCursor_Click(object sender, RoutedEventArgs e)
    {
        _hideLocalCursor = ChkHideLocalCursor.IsChecked == true;
        if (_settings != null)
        {
            _settings.Current.HideLocalCursorInRemote = _hideLocalCursor;
            _settings.Save();
        }
        UpdateLocalCursorVisibility();
    }

    private void ChkRawMouseInput_Click(object sender, RoutedEventArgs e)
    {
        _rawMouseInputEnabled = ChkRawMouseInput.IsChecked == true;
        if (_settings != null)
        {
            _settings.Current.EnableRawMouseInput = _rawMouseInputEnabled;
            _settings.Save();
        }
    }

    private void ChkSideAndHWheel_Click(object sender, RoutedEventArgs e)
    {
        _mouseSideAndHWheelEnabled = ChkSideAndHWheel.IsChecked == true;
        if (_settings != null)
        {
            _settings.Current.EnableMouseSideAndHWheel = _mouseSideAndHWheelEnabled;
            _settings.Save();
        }
    }

    private void ChkGamepadControl_Click(object sender, RoutedEventArgs e)
    {
        _gamepadControlEnabled = ChkGamepadControl.IsChecked == true;
        if (_gamepadControlEnabled)
        {
            _gamepadPollTimer.Start();
        }
        else
        {
            _gamepadPollTimer.Stop();
            ReleaseGamepadVirtualKeys();
        }
    }

    private void BtnRescanPeripherals_Click(object sender, RoutedEventArgs e)
    {
        RefreshPeripherals(announceChanges: false, showManualToast: true);
    }

    private void RefreshPeripherals(bool announceChanges, bool showManualToast = false)
    {
        if (_cleanedUp) return;
        _ = Task.Run(() =>
        {
            if (_cleanedUp) return;
            var latest = PeripheralManager.EnumerateAllPeripherals(includeAudio: true);
            if (_cleanedUp || Dispatcher.HasShutdownStarted || Dispatcher.HasShutdownFinished) return;
            try
            {
                Dispatcher.BeginInvoke(() =>
                {
                    if (_cleanedUp) return;
                    var prev = _detectedPeripherals;
                _detectedPeripherals = latest;

                var inputDevs = latest.Where(d => d.Category != PeripheralCategory.AudioOutput).ToList();
                var audioDevs = latest.Where(d => d.Category == PeripheralCategory.AudioOutput).ToList();
                int mice = inputDevs.Count(d => d.Category == PeripheralCategory.Mouse);
                int kbds = inputDevs.Count(d => d.Category == PeripheralCategory.Keyboard);
                int pads = inputDevs.Count(d => d.Category == PeripheralCategory.Gamepad);
                int pens = inputDevs.Count(d => d.Category == PeripheralCategory.Digitizer);

                LblPeripheralCount.Text = inputDevs.Count.ToString();
                var summaryParts = new List<string>();
                if (mice > 0) summaryParts.Add($"{mice} 鼠标");
                if (kbds > 0) summaryParts.Add($"{kbds} 键盘");
                if (pads > 0) summaryParts.Add($"{pads} 手柄");
                if (pens > 0) summaryParts.Add($"{pens} 数位板");
                summaryParts.Add($"{audioDevs.Count} 音频");
                LblPeripheralsSummary.Text = $"实时热插拔监控中 · 已识别：{string.Join(" / ", summaryParts)}";

                RenderPeripheralsUi(latest, audioDevs);

                if (announceChanges && prev.Count > 0)
                {
                    var prevIds = new HashSet<string>(prev.Select(x => x.Id), StringComparer.OrdinalIgnoreCase);
                    var curIds = new HashSet<string>(latest.Select(x => x.Id), StringComparer.OrdinalIgnoreCase);
                    var added = latest.FirstOrDefault(x => !prevIds.Contains(x.Id) && x.Category != PeripheralCategory.AudioOutput);
                    var removed = prev.FirstOrDefault(x => !curIds.Contains(x.Id) && x.Category != PeripheralCategory.AudioOutput);
                    if (added != null)
                    {
                        ShowToast($"🔌 自动识别新外设：{added.CategoryIcon} {added.Name}（已启用透传）");
                    }
                    else if (removed != null)
                    {
                        ShowToast($"🔌 外设已拔出：{removed.CategoryIcon} {removed.Name}");
                    }
                }
                else if (showManualToast)
                {
                    ShowToast($"已扫描到 {inputDevs.Count} 个输入外设、{audioDevs.Count} 个音频输出设备");
                }
                });
            }
            catch { }
        });
    }

    private void RenderPeripheralsUi(List<PeripheralDeviceInfo> all, List<PeripheralDeviceInfo> audioDevs)
    {
        PanelPeripheralsList.Children.Clear();
        var shown = all.Where(d => d.Category != PeripheralCategory.AudioOutput).ToList();
        if (shown.Count == 0)
        {
            PanelPeripheralsList.Children.Add(new TextBlock
            {
                Text = "暂未检测到外接鼠标/键盘/手柄，接入 USB 或蓝牙设备后将自动识别",
                Foreground = new SolidColorBrush(Color.FromRgb(148, 163, 184)),
                FontSize = 11.5,
                TextWrapping = TextWrapping.Wrap,
                Margin = new Thickness(0, 4, 0, 4)
            });
        }
        else
        {
            foreach (var d in shown)
            {
                var card = new Border
                {
                    Background = new SolidColorBrush(Color.FromArgb(0x14, 0xFF, 0xFF, 0xFF)),
                    BorderBrush = new SolidColorBrush(Color.FromArgb(0x1E, 0xFF, 0xFF, 0xFF)),
                    BorderThickness = new Thickness(1),
                    CornerRadius = new CornerRadius(10),
                    Padding = new Thickness(10, 7, 10, 7),
                    Margin = new Thickness(0, 0, 0, 6)
                };
                var g = new Grid();
                g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(28) });
                g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

                var ico = new TextBlock { Text = d.CategoryIcon, FontSize = 15, VerticalAlignment = VerticalAlignment.Center };
                Grid.SetColumn(ico, 0);
                g.Children.Add(ico);

                var infoStack = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
                infoStack.Children.Add(new TextBlock
                {
                    Text = d.Name,
                    Foreground = new SolidColorBrush(Color.FromRgb(241, 245, 249)),
                    FontSize = 11.8,
                    FontWeight = FontWeights.SemiBold,
                    TextTrimming = TextTrimming.CharacterEllipsis
                });
                infoStack.Children.Add(new TextBlock
                {
                    Text = string.IsNullOrEmpty(d.Detail) ? d.CategoryLabel : d.Detail,
                    Foreground = new SolidColorBrush(Color.FromRgb(148, 163, 184)),
                    FontSize = 10.3,
                    Margin = new Thickness(0, 1.5, 0, 0),
                    TextTrimming = TextTrimming.CharacterEllipsis
                });
                Grid.SetColumn(infoStack, 1);
                g.Children.Add(infoStack);

                var badge = new Border
                {
                    Background = new SolidColorBrush(Color.FromArgb(0x28, 0x30, 0xD1, 0x58)),
                    BorderBrush = new SolidColorBrush(Color.FromArgb(0x48, 0x30, 0xD1, 0x58)),
                    BorderThickness = new Thickness(0.8),
                    CornerRadius = new CornerRadius(6),
                    Padding = new Thickness(7, 2, 7, 2),
                    Margin = new Thickness(8, 0, 0, 0),
                    VerticalAlignment = VerticalAlignment.Center,
                    Child = new TextBlock
                    {
                        Text = d.PassTag,
                        Foreground = new SolidColorBrush(Color.FromRgb(134, 239, 172)),
                        FontSize = 10,
                        FontWeight = FontWeights.SemiBold
                    }
                };
                Grid.SetColumn(badge, 2);
                g.Children.Add(badge);

                card.Child = g;
                PanelPeripheralsList.Children.Add(card);
            }
        }

        // Refresh audio output ComboBox without re-triggering switch event
        _suppressUiEvents = true;
        _audioOutputs.Clear();
        CmbAudioOutput.Items.Clear();
        _audioOutputs.Add(("", "系统默认音频设备"));
        CmbAudioOutput.Items.Add("系统默认音频设备");
        int selIdx = 0;
        foreach (var a in audioDevs)
        {
            _audioOutputs.Add((a.AudioDeviceId, a.Name));
            CmbAudioOutput.Items.Add(a.Name);
            if (!string.IsNullOrEmpty(_selectedAudioDeviceId)
                && string.Equals(_selectedAudioDeviceId, a.AudioDeviceId, StringComparison.OrdinalIgnoreCase))
            {
                selIdx = CmbAudioOutput.Items.Count - 1;
            }
        }
        CmbAudioOutput.SelectedIndex = selIdx;
        _suppressUiEvents = false;
    }

    private void CmbAudioOutput_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressUiEvents || !IsLoaded) return;
        int idx = CmbAudioOutput.SelectedIndex;
        if (idx < 0 || idx >= _audioOutputs.Count) return;
        var chosen = _audioOutputs[idx];
        _selectedAudioDeviceId = chosen.DeviceId;
        if (_connected)
        {
            InitAudioPlayback(_selectedAudioDeviceId);
            ShowToast($"🎧 远程声音已切换输出至：{chosen.Name}");
        }
    }

    private IntPtr ViewerWndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (msg == PeripheralManager.WM_INPUT_DEVICE_CHANGE
            || (msg == PeripheralManager.WM_DEVICECHANGE && wParam.ToInt32() == PeripheralManager.DBT_DEVNODES_CHANGED))
        {
            _peripheralRescanTimer.Stop();
            _peripheralRescanTimer.Start();
            return IntPtr.Zero;
        }

        if (msg == PeripheralManager.WM_INPUT && _connected && _relativeMouseMode && _rawMouseInputEnabled && _isWindowActive && !IsAnyPopoverOpen())
        {
            if (PeripheralManager.TryExtractRawMouseDelta(lParam, out int rdx, out int rdy))
            {
                Volatile.Write(ref _lastRawMouseTickMs, Environment.TickCount64);
                byte[] rp = new byte[5];
                rp[0] = 2; // IN_REL_MOUSE
                BinaryPrimitives.WriteInt16BigEndian(rp.AsSpan(1, 2), (short)Math.Clamp(rdx, -2000, 2000));
                BinaryPrimitives.WriteInt16BigEndian(rp.AsSpan(3, 2), (short)Math.Clamp(rdy, -2000, 2000));
                SendInputPacket(rp, reliable: false);
            }
            return IntPtr.Zero;
        }

        if (msg == WM_MOUSEHWHEEL && _connected && _mouseSideAndHWheelEnabled && !IsAnyPopoverOpen())
        {
            short hDelta = (short)((wParam.ToInt64() >> 16) & 0xFFFF);
            if (hDelta != 0)
            {
                byte[] p = new byte[5];
                p[0] = 4; // IN_MOUSE_SCROLL
                BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), 0);
                BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), hDelta);
                SendInputPacket(p, reliable: false);
                handled = true;
            }
        }
        return IntPtr.Zero;
    }

    private void GamepadPollTimer_Tick(object? sender, EventArgs e)
    {
        if (!_gamepadControlEnabled || !_connected || !_isWindowActive || IsAnyPopoverOpen()) return;
        for (uint slot = 0; slot < 4; slot++)
        {
            if (!PeripheralManager.TryGetXInputState(slot, out var st)) continue;
            var gp = st.Gamepad;

            // Left stick -> W/A/S/D
            ushort newMask = 0;
            if (gp.sThumbLY > 10000) newMask |= 1;  // W
            if (gp.sThumbLY < -10000) newMask |= 2; // S
            if (gp.sThumbLX < -10000) newMask |= 4; // A
            if (gp.sThumbLX > 10000) newMask |= 8;  // D
            if ((gp.wButtons & 0x0010) != 0) newMask |= 16; // Start -> Esc
            if ((gp.wButtons & 0x4000) != 0) newMask |= 32; // X -> Space

            if (newMask != _gpHeldMask)
            {
                void SyncBit(ushort bit, ushort vk)
                {
                    bool was = (_gpHeldMask & bit) != 0;
                    bool now = (newMask & bit) != 0;
                    if (was != now) SendKeyPacket(vk, now);
                }
                SyncBit(1, 0x57);  // W
                SyncBit(2, 0x53);  // S
                SyncBit(4, 0x41);  // A
                SyncBit(8, 0x44);  // D
                SyncBit(16, 0x1B); // Esc
                SyncBit(32, 0x20); // Space
                _gpHeldMask = newMask;
            }

            // Right stick -> smooth relative mouse/camera move
            if (Math.Abs(gp.sThumbRX) > 7500 || Math.Abs(gp.sThumbRY) > 7500)
            {
                int dx = Math.Abs(gp.sThumbRX) > 7500 ? (int)Math.Round(gp.sThumbRX / 1800.0) : 0;
                int dy = Math.Abs(gp.sThumbRY) > 7500 ? (int)Math.Round(-gp.sThumbRY / 1800.0) : 0;
                if (dx != 0 || dy != 0)
                {
                    byte[] rp = new byte[5];
                    rp[0] = 2; // IN_REL_MOUSE
                    BinaryPrimitives.WriteInt16BigEndian(rp.AsSpan(1, 2), (short)Math.Clamp(dx, -100, 100));
                    BinaryPrimitives.WriteInt16BigEndian(rp.AsSpan(3, 2), (short)Math.Clamp(dy, -100, 100));
                    SendInputPacket(rp, reliable: false);
                }
            }

            // RT / A -> Left Mouse, LT / B -> Right Mouse
            bool lDown = gp.bRightTrigger > 80 || (gp.wButtons & 0x1000) != 0;
            bool rDown = gp.bLeftTrigger > 80 || (gp.wButtons & 0x2000) != 0;
            if (lDown != _gpLeftClickDown) { _gpLeftClickDown = lDown; SendMouseBtn(MouseButton.Left, lDown); }
            if (rDown != _gpRightClickDown) { _gpRightClickDown = rDown; SendMouseBtn(MouseButton.Right, rDown); }
            break;
        }
    }

    private void ReleaseGamepadVirtualKeys()
    {
        if (_gpHeldMask != 0)
        {
            if ((_gpHeldMask & 1) != 0) SendKeyPacket(0x57, false);
            if ((_gpHeldMask & 2) != 0) SendKeyPacket(0x53, false);
            if ((_gpHeldMask & 4) != 0) SendKeyPacket(0x41, false);
            if ((_gpHeldMask & 8) != 0) SendKeyPacket(0x44, false);
            if ((_gpHeldMask & 16) != 0) SendKeyPacket(0x1B, false);
            if ((_gpHeldMask & 32) != 0) SendKeyPacket(0x20, false);
            _gpHeldMask = 0;
        }
        if (_gpLeftClickDown) { _gpLeftClickDown = false; SendMouseBtn(MouseButton.Left, false); }
        if (_gpRightClickDown) { _gpRightClickDown = false; SendMouseBtn(MouseButton.Right, false); }
    }

    private void SetRelativeMouseLock(bool enable)
    {
        _relativeMouseMode = enable;
        ChkRelativeMouse.IsChecked = enable;
        if (enable)
        {
            CloseAllPopovers();
            CollapseTopBar();
            UpdateLocalCursorVisibility();
            RecenterLockedCursor();
        }
        else
        {
            UpdateLocalCursorVisibility();
        }
    }

    private void RecenterLockedCursor()
    {
        try
        {
            var centerScreen = PointToScreen(new System.Windows.Point(ActualWidth * 0.5, ActualHeight * 0.5));
            _lockCenterScreen = new POINT { X = (int)Math.Round(centerScreen.X), Y = (int)Math.Round(centerScreen.Y) };
            _suppressCenterWarpEvent = true;
            SetCursorPos(_lockCenterScreen.X, _lockCenterScreen.Y);
            _suppressCenterWarpEvent = false;
        }
        catch { }
    }

    private void ChkClipboardSync_Click(object sender, RoutedEventArgs e)
    {
        _clipboardSyncEnabled = ChkClipboardSync.IsChecked == true;
    }

    private void BtnPushClipboard_Click(object sender, RoutedEventArgs e)
    {
        CloseAllPopovers();
        _ = PushLocalClipboardToHostAsync(showToast: true);
    }

    private void BtnPullClipboard_Click(object sender, RoutedEventArgs e)
    {
        CloseAllPopovers();
        _ = PullRemoteClipboardAsync(showToast: true);
    }

    private async Task PushLocalClipboardToHostAsync(bool showToast)
    {
        if (!_connected) return;
        string text = "";
        Dispatcher.Invoke(() =>
        {
            try { if (System.Windows.Clipboard.ContainsText()) text = System.Windows.Clipboard.GetText() ?? ""; }
            catch { }
        });
        if (string.IsNullOrEmpty(text))
        {
            if (showToast) Dispatcher.Invoke(() => ShowToast("本机剪贴板为空"));
            return;
        }
        if (!showToast && string.Equals(text, _lastSyncedClipText, StringComparison.Ordinal)) return;
        _lastSyncedClipText = text;
        try
        {
            var resp = await CallRpcAsync("/api/v1/clipboard",
                JsonSerializer.Serialize(new { text }), 3500, _cts.Token).ConfigureAwait(false);
            if (showToast)
            {
                Dispatcher.Invoke(() => ShowToast(resp.Status == 200 ? "已发送本机剪贴板到远端电脑" : "远端未开启剪贴板同步"));
            }
        }
        catch { }
    }

    private async Task PullRemoteClipboardAsync(bool showToast)
    {
        if (!_connected) return;
        try
        {
            var resp = await CallRpcAsync("/api/v1/clipboard", "", 3500, _cts.Token).ConfigureAwait(false);
            if (resp.Status != 200 || resp.Body.Length == 0)
            {
                if (showToast) Dispatcher.Invoke(() => ShowToast("获取远端剪贴板失败"));
                return;
            }
            using var doc = JsonDocument.Parse(resp.Body);
            string remoteText = doc.RootElement.TryGetProperty("text", out var t) ? (t.GetString() ?? "") : "";
            if (!string.IsNullOrEmpty(remoteText))
            {
                _lastSyncedClipText = remoteText;
                Dispatcher.Invoke(() =>
                {
                    try { System.Windows.Clipboard.SetText(remoteText); } catch { }
                    if (showToast) ShowToast("已同步远端文字到本机剪贴板");
                });
            }
            else if (showToast)
            {
                Dispatcher.Invoke(() => ShowToast("远端剪贴板为空"));
            }
        }
        catch { }
    }

    private void BtnSendShortcut_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button b || b.Tag is not string tag) return;
        CloseAllPopovers();
        switch (tag)
        {
            case "cad":
                _ = SendRemoteActionAsync("cad");
                break;
            case "win_d":
                SendKeyChord(0x5B, 0x44); // LWin + D
                ShowToast("已发送 Win+D 显示桌面");
                break;
            case "alt_tab":
                SendKeyChord(0x12, 0x09); // Alt + Tab
                ShowToast("已发送 Alt+Tab 切换窗口");
                break;
            case "taskmgr":
                SendKeyChord(0x11, 0x10, 0x1B); // Ctrl + Shift + Esc
                ShowToast("已发送 Ctrl+Shift+Esc 任务管理器");
                break;
            case "win_e":
                SendKeyChord(0x5B, 0x45); // LWin + E
                ShowToast("已发送 Win+E 资源管理器");
                break;
            case "win_l":
                _ = SendRemoteActionAsync("lock");
                break;
        }
    }

    private void SendKeyChord(params ushort[] vks)
    {
        if (!_connected || vks.Length == 0) return;
        foreach (ushort vk in vks) SendKeyPacket(vk, down: true);
        for (int i = vks.Length - 1; i >= 0; i--) SendKeyPacket(vks[i], down: false);
    }

    private void BtnScreenshot_Click(object sender, RoutedEventArgs e)
    {
        CloseAllPopovers();
        CaptureLocalScreenshot();
    }

    private void CaptureLocalScreenshot()
    {
        try
        {
            BitmapSource? src = null;
            var renderer = _activeRenderer;
            byte[]? bgra = null;
            if (renderer != null && renderer.TryCopyLatestBgraToBuffer(ref bgra, out int bw, out int bh) && bgra != null && bw > 0 && bh > 0)
            {
                src = BitmapSource.Create(bw, bh, 96, 96, PixelFormats.Bgra32, null, bgra, bw * 4);
                src.Freeze();
            }
            else if (_bitmap != null)
            {
                src = _bitmap.Clone();
                src.Freeze();
            }

            if (src == null)
            {
                ShowToast("尚未收到远端视频帧，无法截屏");
                return;
            }

            string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "NovaLink");
            Directory.CreateDirectory(dir);
            string file = Path.Combine(dir, $"NovaLink_{DateTime.Now:yyyyMMdd_HHmmss}.png");
            var enc = new PngBitmapEncoder();
            enc.Frames.Add(BitmapFrame.Create(src));
            using (var fs = File.Create(file))
            {
                enc.Save(fs);
            }
            try { System.Windows.Clipboard.SetImage(src); } catch { }
            ShowToast($"📸 截屏已保存至「图片\\NovaLink」并复制到剪贴板");
        }
        catch (Exception ex)
        {
            ShowToast($"截屏失败：{ex.Message}");
        }
    }

    private void ChkShowHud_Click(object sender, RoutedEventArgs e)
    {
        _hudVisible = ChkShowHud.IsChecked == true;
        TelemetryHud.Visibility = (_hudVisible && !_isMiniWindow) ? Visibility.Visible : Visibility.Collapsed;
        SyncDxgiSwapChainVisibility();
    }

    private void ChkStealthFullscreenBar_Click(object sender, RoutedEventArgs e)
    {
        _stealthFullscreenBar = ChkStealthFullscreenBar.IsChecked == true;
        UpdateCollapsedPillVisibility();
    }

    private void BtnRemotePower_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button b || b.Tag is not string act) return;
        CloseAllPopovers();
        if (act is "reboot" or "shutdown")
        {
            string title = act == "reboot" ? "重启被控端电脑" : "关闭被控端电脑";
            var res = System.Windows.MessageBox.Show(this, $"确认要立即{title}吗？未保存的工作可能丢失。", "NovaLink 远程电源",
                MessageBoxButton.YesNo, MessageBoxImage.Warning);
            if (res != MessageBoxResult.Yes) return;
        }
        _ = SendRemoteActionAsync(act);
    }

    private async Task SendRemoteActionAsync(string action)
    {
        if (!_connected) return;
        try
        {
            var resp = await CallRpcAsync("/api/v1/remote-action",
                JsonSerializer.Serialize(new { action }), 4000, _cts.Token).ConfigureAwait(false);
            string msg = resp.Status == 200 ? "操作已发送" : "操作被拒绝";
            try
            {
                if (resp.Body.Length > 0)
                {
                    using var doc = JsonDocument.Parse(resp.Body);
                    if (doc.RootElement.TryGetProperty("message", out var m)) msg = m.GetString() ?? msg;
                    else if (doc.RootElement.TryGetProperty("error", out var err)) msg = err.GetString() ?? msg;
                }
            }
            catch { }
            Dispatcher.Invoke(() => ShowToast(msg));
        }
        catch { }
    }

    private void ShowToast(string message)
    {
        Dispatcher.BeginInvoke(() =>
        {
            LblToastText.Text = message;
            ToastBanner.Visibility = Visibility.Visible;
            SyncDxgiSwapChainVisibility();
            ToastBanner.Opacity = 0;
            ToastBanner.BeginAnimation(OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(140)));
            _toastHideTimer.Stop();
            _toastHideTimer.Start();
        });
    }

    // ==================== Low-Level Keyboard Hook (UU-Style System Key Passthrough + Local Hotkeys) ====================

    private void InstallLowLevelKeyboardHook()
    {
        if (_kbHookHandle != IntPtr.Zero) return;
        try
        {
            _kbHookProc = KeyboardHookCallback;
            using var curProc = Process.GetCurrentProcess();
            using var curMod = curProc.MainModule;
            _kbHookHandle = SetWindowsHookEx(WH_KEYBOARD_LL, _kbHookProc, GetModuleHandle(curMod?.ModuleName), 0);
        }
        catch { _kbHookHandle = IntPtr.Zero; }
    }

    private void UninstallLowLevelKeyboardHook()
    {
        if (_kbHookHandle != IntPtr.Zero)
        {
            try { UnhookWindowsHookEx(_kbHookHandle); } catch { }
            _kbHookHandle = IntPtr.Zero;
        }
        _kbHookProc = null;
    }

    private static bool IsKeyDownAsync(int vk) => (GetAsyncKeyState(vk) & 0x8000) != 0;

    private IntPtr KeyboardHookCallback(int nCode, IntPtr wParam, IntPtr lParam)
    {
        if (nCode >= 0 && _isWindowActive && !_cleanedUp)
        {
            int msg = wParam.ToInt32();
            bool isDown = msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN;
            bool isUp = msg == WM_KEYUP || msg == WM_SYSKEYUP;
            if (isDown || isUp)
            {
                var info = Marshal.PtrToStructure<KBDLLHOOKSTRUCT>(lParam);
                uint vk = info.vkCode;
                if (isUp && _swallowedHotkeyVks.Remove(vk))
                {
                    return (IntPtr)1;
                }
                bool ctrl = IsKeyDownAsync(0x11);
                bool alt = IsKeyDownAsync(0x12);

                // Local Viewer Pro Hotkeys (always handled locally on keydown!)
                if (isDown)
                {
                    if (vk == 0x7A /* F11 */ || (ctrl && alt && vk == 0x46 /* F */))
                    {
                        _swallowedHotkeyVks.Add(vk);
                        Dispatcher.BeginInvoke(ToggleFullscreen);
                        return (IntPtr)1;
                    }
                    if (alt && !ctrl && vk == 0x47 /* Alt+G */)
                    {
                        _swallowedHotkeyVks.Add(vk);
                        Dispatcher.BeginInvoke(() => { if (_isMiniWindow) ExitMiniWindow(); else EnterMiniWindow(); });
                        return (IntPtr)1;
                    }
                    if (ctrl && alt && vk == 0x47 /* Ctrl+Alt+G */)
                    {
                        _swallowedHotkeyVks.Add(vk);
                        Dispatcher.BeginInvoke(() => SetRelativeMouseLock(!_relativeMouseMode));
                        return (IntPtr)1;
                    }
                    if (ctrl && alt && vk == 0x4D /* Ctrl+Alt+M */)
                    {
                        _swallowedHotkeyVks.Add(vk);
                        Dispatcher.BeginInvoke(() => { if (_barExpanded) CollapseTopBar(); else ExpandTopBar(autoCollapseAfter: false); });
                        return (IntPtr)1;
                    }
                    if (ctrl && alt && vk == 0x50 /* Ctrl+Alt+P */)
                    {
                        _swallowedHotkeyVks.Add(vk);
                        Dispatcher.BeginInvoke(() => { ChkShowHud.IsChecked = !_hudVisible; ChkShowHud_Click(ChkShowHud, new RoutedEventArgs()); });
                        return (IntPtr)1;
                    }
                    if (ctrl && alt && vk == 0x53 /* Ctrl+Alt+S */)
                    {
                        _swallowedHotkeyVks.Add(vk);
                        Dispatcher.BeginInvoke(CaptureLocalScreenshot);
                        return (IntPtr)1;
                    }
                    if (ctrl && alt && vk == 0x27 /* Ctrl+Alt+Right */)
                    {
                        _swallowedHotkeyVks.Add(vk);
                        Dispatcher.BeginInvoke(CycleRemoteDisplay);
                        return (IntPtr)1;
                    }
                    if (ctrl && alt && vk == 0x24 /* Ctrl+Alt+Home emergency escape */)
                    {
                        _swallowedHotkeyVks.Add(vk);
                        Dispatcher.BeginInvoke(() =>
                        {
                            if (_relativeMouseMode) SetRelativeMouseLock(false);
                            ExpandTopBar(autoCollapseAfter: false);
                        });
                        return (IntPtr)1;
                    }
                }

                // Forward Windows system shortcuts (Win, Alt+Tab, Alt+Esc, Ctrl+Esc) directly to remote PC!
                if (_connected && _systemKeyCaptureEnabled && !_isMiniWindow && !IsAnyPopoverOpen())
                {
                    bool isSystemIntercept =
                        vk == 0x5B || vk == 0x5C // LWin / RWin
                        || (vk == 0x09 && alt)   // Alt+Tab
                        || (vk == 0x1B && (alt || ctrl)); // Alt+Esc / Ctrl+Esc
                    if (isSystemIntercept)
                    {
                        SendKeyPacket((ushort)vk, isDown);
                        return (IntPtr)1;
                    }
                }
            }
        }
        return CallNextHookEx(_kbHookHandle, nCode, wParam, lParam);
    }

    private void Window_Activated(object? sender, EventArgs e)
    {
        _isWindowActive = true;
        UpdateLocalCursorVisibility();
        if (_connected && _clipboardSyncEnabled)
        {
            _ = PushLocalClipboardToHostAsync(showToast: false);
        }
    }

    private void Window_Deactivated(object? sender, EventArgs e)
    {
        _isWindowActive = false;
        _swallowedHotkeyVks.Clear();
        if (_relativeMouseMode) SetRelativeMouseLock(false);
        ReleaseGamepadVirtualKeys();
        UpdateLocalCursorVisibility();
        if (_connected)
        {
            // Release all held keys/buttons on remote host so Ctrl/Alt/Win NEVER stick when switching local apps
            SendInputPacket(new byte[] { 7 }, reliable: true);
            if (_clipboardSyncEnabled)
            {
                _ = PullRemoteClipboardAsync(showToast: false);
            }
        }
    }

    private void Window_PreviewKeyDown(object sender, System.Windows.Input.KeyEventArgs e)
    {
        if (IsAnyPopoverOpen() && e.Key == Key.Escape)
        {
            CloseAllPopovers();
            e.Handled = true;
            return;
        }
        if (e.Key == Key.F11)
        {
            ToggleFullscreen();
            e.Handled = true;
            return;
        }
        if (!_connected || IsAnyPopoverOpen()) return;
        int vk = KeyInterop.VirtualKeyFromKey(e.Key == Key.System ? e.SystemKey : e.Key);
        if (vk <= 0) return;
        SendKeyPacket((ushort)vk, down: true);
        e.Handled = true;
    }

    private void Window_PreviewKeyUp(object sender, System.Windows.Input.KeyEventArgs e)
    {
        if (!_connected || IsAnyPopoverOpen()) return;
        int vk = KeyInterop.VirtualKeyFromKey(e.Key == Key.System ? e.SystemKey : e.Key);
        if (vk <= 0) return;
        SendKeyPacket((ushort)vk, down: false);
        e.Handled = true;
    }

    private void SendKeyPacket(ushort vk, bool down)
    {
        byte[] p = new byte[4];
        p[0] = 5;
        BinaryPrimitives.WriteUInt16BigEndian(p.AsSpan(1, 2), vk);
        p[3] = (byte)(down ? 1 : 0);
        SendInputPacket(p, reliable: true);
    }

    // ==================== Pixel-Accurate Mouse Input Across Fill / Crop / Fit + 3D Relative Lock ====================

    private bool TryMapGridPointToRemote(System.Windows.Point gridPos, out short rx, out short ry)
    {
        rx = 0; ry = 0;
        double gw = VideoHostGrid.ActualWidth;
        double gh = VideoHostGrid.ActualHeight;
        int vw = _videoW, vh = _videoH;
        if (gw <= 1 || gh <= 1 || vw <= 1 || vh <= 1) return false;

        double normX, normY;
        if (_scaleMode == "fit")
        {
            double scale = Math.Min(gw / vw, gh / vh);
            double rw = vw * scale, rh = vh * scale;
            double ox = (gw - rw) * 0.5, oy = (gh - rh) * 0.5;
            normX = (gridPos.X - ox) / Math.Max(1.0, rw);
            normY = (gridPos.Y - oy) / Math.Max(1.0, rh);
        }
        else if (_scaleMode == "crop")
        {
            double scale = Math.Max(gw / vw, gh / vh);
            double rw = vw * scale, rh = vh * scale;
            double ox = (gw - rw) * 0.5, oy = (gh - rh) * 0.5;
            normX = (gridPos.X - ox) / Math.Max(1.0, rw);
            normY = (gridPos.Y - oy) / Math.Max(1.0, rh);
        }
        else
        {
            normX = gridPos.X / gw;
            normY = gridPos.Y / gh;
        }

        rx = (short)Math.Clamp(Math.Round(normX * vw), 0, vw - 1);
        ry = (short)Math.Clamp(Math.Round(normY * vh), 0, vh - 1);
        return true;
    }

    private void Video_MouseEnter(object sender, System.Windows.Input.MouseEventArgs e)
    {
        UpdateLocalCursorVisibility();
        if (!_connected || IsAnyPopoverOpen() || _relativeMouseMode) return;
        // Immediately sync remote cursor to the exact entry coordinate so single remote cursor appears seamlessly
        var pos = e.GetPosition(VideoHostGrid);
        if (TryMapGridPointToRemote(pos, out short mx, out short my))
        {
            byte[] p = new byte[9];
            p[0] = 1;
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), mx);
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), my);
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(5, 2), (short)_videoW);
            BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(7, 2), (short)_videoH);
            SendInputPacket(p, reliable: false);
        }
    }

    private void Video_MouseLeave(object sender, System.Windows.Input.MouseEventArgs e)
    {
        // Local UI chrome / outside window naturally restores normal OS cursor
    }

    private void Video_MouseMove(object sender, System.Windows.Input.MouseEventArgs e)
    {
        if (!_connected || IsAnyPopoverOpen()) return;

        if (_relativeMouseMode)
        {
            if (_suppressCenterWarpEvent) return;
            if (GetCursorPos(out POINT cur))
            {
                int dx = cur.X - _lockCenterScreen.X;
                int dy = cur.Y - _lockCenterScreen.Y;
                if (dx != 0 || dy != 0)
                {
                    // Avoid double-sending if WM_INPUT Raw Mouse already delivered hardware sensor delta!
                    bool rawActive = _rawMouseInputEnabled && (Environment.TickCount64 - Volatile.Read(ref _lastRawMouseTickMs)) < 500;
                    if (!rawActive)
                    {
                        byte[] rp = new byte[5];
                        rp[0] = 2; // IN_REL_MOUSE
                        BinaryPrimitives.WriteInt16BigEndian(rp.AsSpan(1, 2), (short)Math.Clamp(dx, -2000, 2000));
                        BinaryPrimitives.WriteInt16BigEndian(rp.AsSpan(3, 2), (short)Math.Clamp(dy, -2000, 2000));
                        SendInputPacket(rp, reliable: false);
                    }
                    RecenterLockedCursor();
                }
            }
            return;
        }

        var pos = e.GetPosition(VideoHostGrid);
        if (!TryMapGridPointToRemote(pos, out short mx, out short my)) return;
        byte[] p = new byte[9];
        p[0] = 1; // IN_ABS_MOUSE
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), mx);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), my);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(5, 2), (short)_videoW);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(7, 2), (short)_videoH);
        SendInputPacket(p, reliable: false);
    }

    private void Video_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (IsAnyPopoverOpen())
        {
            CloseAllPopovers();
            e.Handled = true;
            return;
        }
        if (_barExpanded && !_barPinned)
        {
            CollapseTopBar();
        }
    }

    private void Video_MouseDown(object sender, MouseButtonEventArgs e)
    {
        if (IsAnyPopoverOpen()) return;
        SendMouseBtn(e.ChangedButton, true);
    }

    private void Video_MouseUp(object sender, MouseButtonEventArgs e)
    {
        if (IsAnyPopoverOpen()) return;
        SendMouseBtn(e.ChangedButton, false);
    }

    private void SendMouseBtn(MouseButton btn, bool down)
    {
        byte b = btn switch
        {
            MouseButton.Left => 1,
            MouseButton.Middle => 2,
            MouseButton.Right => 3,
            MouseButton.XButton1 => (byte)(_mouseSideAndHWheelEnabled ? 4 : 0),
            MouseButton.XButton2 => (byte)(_mouseSideAndHWheelEnabled ? 5 : 0),
            _ => 0
        };
        if (b == 0) return;
        SendInputPacket(new byte[] { 3, b, (byte)(down ? 1 : 0) }, reliable: true);
    }

    private void Video_MouseWheel(object sender, MouseWheelEventArgs e)
    {
        if (IsAnyPopoverOpen()) return;
        byte[] p = new byte[5];
        p[0] = 4;
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), (short)e.Delta);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), 0);
        SendInputPacket(p, reliable: false);
    }

    private void SendInputPacket(byte[] payload, bool reliable)
    {
        if (!_connected) return;
        if (reliable)
        {
            _rel?.SendMessage(UltraLinkProtocol.MSG_INPUT_REL, payload);
        }
        else
        {
            byte[] pkt = new byte[12 + payload.Length];
            BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), UltraLinkProtocol.MAGIC_INPUT);
            BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(4, 4), _connId);
            BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(8, 4), Interlocked.Increment(ref _inputSeq));
            Buffer.BlockCopy(payload, 0, pkt, 12, payload.Length);
            SendProtected(pkt);
        }
    }

    // ==================== UDP Transport, Reliable Channel, FEC & Hardware D3D11 DXVA Decode ====================

    private void SendProtected(byte[] inner)
    {
        var c = _cipher;
        if (_encryptOutbound && c != null) _transport.Send(c.Encrypt(inner));
        else _transport.Send(inner);
    }

    private void OnReliableMessage(byte msgType, byte[] data)
    {
        if (msgType == UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP)
        {
            try { _kexTcs.TrySetResult(JsonDocument.Parse(data)); } catch { }
        }
        else if (msgType == UltraLinkProtocol.MSG_WELCOME)
        {
            try { _welcomeTcs.TrySetResult(JsonDocument.Parse(data)); } catch { }
        }
        else if (msgType == UltraLinkProtocol.MSG_RECONFIG_ACK)
        {
            try
            {
                using var doc = JsonDocument.Parse(data);
                var r = doc.RootElement;
                if (r.TryGetProperty("width", out var w)) _videoW = w.GetInt32();
                if (r.TryGetProperty("height", out var h)) _videoH = h.GetInt32();
                if (r.TryGetProperty("monitorWidth", out var mw) && mw.GetInt32() > 0) _hostMonitorW = mw.GetInt32();
                if (r.TryGetProperty("monitorHeight", out var mh) && mh.GetInt32() > 0) _hostMonitorH = mh.GetInt32();
                string rendererCodec = _activeCodec.Equals("AV1", StringComparison.OrdinalIgnoreCase) ? "av1"
                    : (_activeCodec.Equals("HEVC", StringComparison.OrdinalIgnoreCase) ? "hevc" : "h264");
                if (r.TryGetProperty("codec", out var cEl))
                {
                    string c = cEl.GetString() ?? "";
                    rendererCodec = c.Contains("av1", StringComparison.OrdinalIgnoreCase) ? "av1"
                                  : (c.Contains("hevc", StringComparison.OrdinalIgnoreCase) ? "hevc" : "h264");
                    _activeCodec = rendererCodec == "av1" ? "AV1"
                                 : (rendererCodec == "hevc" ? "HEVC" : "H.264");
                }
                if (r.TryGetProperty("hdr", out var hEl)) _hdrEnabled = hEl.GetBoolean();
                if (r.TryGetProperty("chroma444", out var c4El)) _chroma444Enabled = c4El.GetBoolean();
                _activeRenderer?.ReconfigureStreamIfNeeded(rendererCodec, _hdrEnabled, _chroma444Enabled);
                Dispatcher.BeginInvoke(() =>
                {
                    ChkHdrMode.IsChecked = _hdrEnabled;
                    ChkTrueColor444.IsChecked = _chroma444Enabled;
                    UpdateLockedHostDisplayHint();
                });
            }
            catch { }
        }
        else if (msgType == UltraLinkProtocol.MSG_RPC_RESP && data.Length >= 7)
        {
            uint reqId = BinaryPrimitives.ReadUInt32BigEndian(data.AsSpan(0, 4));
            int status = BinaryPrimitives.ReadUInt16BigEndian(data.AsSpan(4, 2));
            byte[] body = data.Length > 7 ? data[7..] : Array.Empty<byte>();
            if (_rpcWaiters.TryRemove(reqId, out var tcs))
            {
                tcs.TrySetResult((status, body));
            }
        }
    }

    private async Task<(int Status, byte[] Body)> CallRpcAsync(string path, string bodyJson, int timeoutMs, CancellationToken ct)
    {
        if (_rel == null) return (0, Array.Empty<byte>());
        uint id = (uint)Interlocked.Increment(ref _nextRpcId);
        var tcs = new TaskCompletionSource<(int, byte[])>(TaskCreationOptions.RunContinuationsAsynchronously);
        _rpcWaiters[id] = tcs;
        try
        {
            string reqJson = JsonSerializer.Serialize(new { path, auth = _activeAuth, acctAuth = _acctAuth, body = bodyJson });
            byte[] utf8 = Encoding.UTF8.GetBytes(reqJson);
            byte[] wire = new byte[4 + utf8.Length];
            BinaryPrimitives.WriteUInt32BigEndian(wire.AsSpan(0, 4), id);
            Buffer.BlockCopy(utf8, 0, wire, 4, utf8.Length);
            _rel.SendMessage(UltraLinkProtocol.MSG_RPC_REQ, wire);

            using var c = CancellationTokenSource.CreateLinkedTokenSource(ct);
            c.CancelAfter(timeoutMs);
            return await tcs.Task.WaitAsync(c.Token).ConfigureAwait(false);
        }
        finally
        {
            _rpcWaiters.TryRemove(id, out _);
        }
    }

    private async Task RetransmitAndKeepaliveLoopAsync(CancellationToken ct)
    {
        long lastKa = 0;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                await Task.Delay(15, ct).ConfigureAwait(false);
                _rel?.PumpRetransmits();
                long now = Environment.TickCount64;
                if (now - lastKa >= 500)
                {
                    lastKa = now;
                    byte[] ka = new byte[20];
                    BinaryPrimitives.WriteUInt32BigEndian(ka.AsSpan(0, 4), UltraLinkProtocol.MAGIC_KEEPALIVE);
                    BinaryPrimitives.WriteUInt32BigEndian(ka.AsSpan(4, 4), _connId);
                    BinaryPrimitives.WriteInt64BigEndian(ka.AsSpan(8, 8), now);
                    BinaryPrimitives.WriteInt32BigEndian(ka.AsSpan(16, 4), (int)Math.Clamp(_lastRttMs, 1, 4999));
                    SendProtected(ka);
                }
            }
            catch (OperationCanceledException) { break; }
            catch { }
        }
    }

    private async Task UdpReceiveLoopAsync(CancellationToken ct)
    {
        byte[] buf = new byte[65536];
        EndPoint any = _transport.Socket.AddressFamily == AddressFamily.InterNetworkV6
            ? new IPEndPoint(IPAddress.IPv6Any, 0) : new IPEndPoint(IPAddress.Any, 0);

        var pending = new SortedDictionary<ulong, FrameAssembly>();
        long lastDeliveredMainFid = -1;
        long lastDeliveredAuxFid = -1;
        bool awaitingKey = false;
        bool awaitingAuxKey = true;
        long lastIdrReqMs = 0;

        static ulong MakeKey(uint fid, bool isAux) => ((ulong)(isAux ? 1 : 0) << 32) | fid;

        void DeliverFrame(FrameAssembly fa)
        {
            int total = 0;
            for (int i = 0; i < fa.PktTotal; i++) total += fa.Chunks[i]!.Length;
            byte[] full = new byte[total];
            int pos = 0;
            for (int i = 0; i < fa.PktTotal; i++)
            {
                Buffer.BlockCopy(fa.Chunks[i]!, 0, full, pos, fa.Chunks[i]!.Length);
                pos += fa.Chunks[i]!.Length;
            }
            if (fa.IsAux) lastDeliveredAuxFid = fa.FrameId;
            else
            {
                lastDeliveredMainFid = fa.FrameId;
                awaitingKey = false;
            }
            EnqueueVideoFrame(full, fa.Flags);
        }

        void TryFecRecover(FrameAssembly fa)
        {
            if (fa.RsParities.Count > 0)
            {
                foreach (var kv in fa.RsParities)
                {
                    int gStart = kv.Key;
                    int gCount = kv.Value.GroupCount;
                    if (gStart + gCount > fa.PktTotal) continue;
                    int missingCount = 0;
                    for (int k = 0; k < gCount; k++)
                        if (fa.Chunks[gStart + k] == null) missingCount++;
                    if (missingCount > 0 && missingCount <= kv.Value.Shards.Count)
                    {
                        var slice = new byte[]?[gCount];
                        for (int k = 0; k < gCount; k++) slice[k] = fa.Chunks[gStart + k];
                        var rec = ReedSolomonFecCodec.RecoverMissing(slice, kv.Value.Shards);
                        if (rec != null)
                        {
                            foreach (var rk in rec)
                            {
                                if (fa.Chunks[gStart + rk.Key] == null)
                                {
                                    fa.Chunks[gStart + rk.Key] = rk.Value;
                                    fa.GotCount++;
                                }
                            }
                        }
                    }
                }
            }
            if (fa.FecParities.Count > 0)
            {
                foreach (var kv in fa.FecParities)
                {
                    int gStart = kv.Key;
                    int gCount = kv.Value.GroupCount;
                    if (gStart + gCount > fa.PktTotal) continue;
                    int missing = -1, missingCount = 0;
                    for (int k = 0; k < gCount; k++)
                    {
                        if (fa.Chunks[gStart + k] == null) { missing = gStart + k; missingCount++; }
                    }
                    if (missingCount == 1 && missing >= 0)
                    {
                        var groupSlice = new byte[]?[gCount];
                        for (int k = 0; k < gCount; k++) groupSlice[k] = fa.Chunks[gStart + k];
                        byte[]? recovered = XorFecCodec.RecoverMissing(groupSlice, kv.Value.Parity);
                        if (recovered != null)
                        {
                            fa.Chunks[missing] = recovered;
                            fa.GotCount++;
                        }
                    }
                }
            }
        }

        void DrainPending(long nowMs)
        {
            // 0. Strictly ordered Aux 4:4:4 delivery: keyframe fast-jump + consecutive P-frames only!
            ulong bestAuxKey = 0;
            FrameAssembly? bestAuxKeyFa = null;
            foreach (var kv in pending)
            {
                if (kv.Value.IsAux && kv.Value.IsKey && kv.Value.GotCount == kv.Value.PktTotal)
                {
                    bestAuxKey = kv.Key;
                    bestAuxKeyFa = kv.Value;
                }
            }
            if (bestAuxKeyFa != null)
            {
                var toRemoveAux = new List<ulong>();
                foreach (var kv in pending) if (kv.Value.IsAux && kv.Key <= bestAuxKey) toRemoveAux.Add(kv.Key);
                foreach (var k in toRemoveAux) pending.Remove(k);
                awaitingAuxKey = false;
                DeliverFrame(bestAuxKeyFa);
            }

            if (!awaitingAuxKey)
            {
                while (true)
                {
                    ulong firstAuxKey = 0;
                    FrameAssembly? firstAuxVal = null;
                    foreach (var kv in pending) { if (kv.Value.IsAux) { firstAuxKey = kv.Key; firstAuxVal = kv.Value; break; } }
                    if (firstAuxVal == null) break;
                    if (lastDeliveredAuxFid >= 0 && firstAuxVal.FrameId != (uint)(lastDeliveredAuxFid + 1)) break;
                    if (firstAuxVal.GotCount != firstAuxVal.PktTotal) break;
                    pending.Remove(firstAuxKey);
                    DeliverFrame(firstAuxVal);
                }
            }

            long auxMaxWaitMs = Math.Clamp(_lastRttMs * 2 + 45, 55, 130);
            FrameAssembly? oldestAux = null;
            int auxCount = 0;
            foreach (var kv in pending)
            {
                if (kv.Value.IsAux) { if (oldestAux == null) oldestAux = kv.Value; auxCount++; }
            }
            if (oldestAux != null && (nowMs - oldestAux.FirstSeenMs > (oldestAux.IsKey ? auxMaxWaitMs + 60 : auxMaxWaitMs) || auxCount > 12))
            {
                var staleAux = new List<ulong>();
                foreach (var kv in pending) if (kv.Value.IsAux) staleAux.Add(kv.Key);
                foreach (var k in staleAux) pending.Remove(k);
                awaitingAuxKey = true;
            }

            ulong bestKey = 0;
            FrameAssembly? bestKeyFa = null;
            foreach (var kv in pending)
            {
                if (!kv.Value.IsAux && kv.Value.IsKey && kv.Value.GotCount == kv.Value.PktTotal)
                {
                    bestKey = kv.Key;
                    bestKeyFa = kv.Value;
                }
            }
            if (bestKeyFa != null)
            {
                var toRemove = new List<ulong>();
                foreach (var kv in pending) if (!kv.Value.IsAux && kv.Key <= bestKey) toRemove.Add(kv.Key);
                foreach (var k in toRemove) pending.Remove(k);
                DeliverFrame(bestKeyFa);
            }

            if (!awaitingKey)
            {
                while (true)
                {
                    ulong firstKey = 0;
                    FrameAssembly? firstVal = null;
                    foreach (var kv in pending) { if (!kv.Value.IsAux) { firstKey = kv.Key; firstVal = kv.Value; break; } }
                    if (firstVal == null) break;
                    if (lastDeliveredMainFid >= 0 && firstVal.FrameId != (uint)(lastDeliveredMainFid + 1)) break;
                    if (firstVal.GotCount != firstVal.PktTotal) break;
                    pending.Remove(firstKey);
                    DeliverFrame(firstVal);
                }
            }

            long maxWaitMs = Math.Clamp(_lastRttMs + 34, 40, 95);
            FrameAssembly? oldestMain = null;
            int mainCount = 0;
            foreach (var kv in pending)
            {
                if (!kv.Value.IsAux) { if (oldestMain == null) oldestMain = kv.Value; mainCount++; }
            }
            if (oldestMain != null && (nowMs - oldestMain.FirstSeenMs > maxWaitMs || mainCount > 12))
            {
                var staleMain = new List<ulong>();
                foreach (var kv in pending) if (!kv.Value.IsAux) staleMain.Add(kv.Key);
                foreach (var k in staleMain) pending.Remove(k);
                awaitingKey = true;
                if (nowMs - lastIdrReqMs > 350)
                {
                    lastIdrReqMs = nowMs;
                    SendFastIdr();
                }
            }
        }

        while (!ct.IsCancellationRequested)
        {
            try
            {
                var res = await _transport.Socket.ReceiveFromAsync(buf, SocketFlags.None, any, ct).ConfigureAwait(false);
                int off = 0, len = res.ReceivedBytes;
                Interlocked.Add(ref _rxBytesThisSec, len);

                if (len >= 24 && BinaryPrimitives.ReadUInt32BigEndian(buf) == UltraLinkProtocol.MAGIC_RELAY)
                {
                    off = 20; len -= 20;
                }
                if (len < 8) continue;

                uint outerMagic = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(off, 4));
                byte[] pktBuf = buf;
                int pktOff = off;
                int pktLen = len;
                if (outerMagic == UltraLinkProtocol.MAGIC_SECURE && _cipher != null)
                {
                    byte[]? plain = _cipher.Decrypt(buf.AsSpan(off, len));
                    if (plain == null || plain.Length < 8) continue;
                    pktBuf = plain;
                    pktOff = 0;
                    pktLen = plain.Length;
                }
                else if (_encryptOutbound)
                {
                    continue;
                }

                uint magic = BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(pktOff, 4));
                uint cid = BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(pktOff + 4, 4));
                if (cid != _connId && magic != UltraLinkProtocol.MAGIC_PUNCH_ACK) continue;

                switch (magic)
                {
                    case UltraLinkProtocol.MAGIC_REL_CTRL:
                        _rel?.HandleIncomingCtrl(pktBuf.AsSpan(pktOff, pktLen));
                        break;
                    case UltraLinkProtocol.MAGIC_REL_ACK:
                        _rel?.HandleIncomingAck(pktBuf.AsSpan(pktOff, pktLen));
                        break;
                    case UltraLinkProtocol.MAGIC_KA_ACK when pktLen >= 16:
                    {
                        long sent = BinaryPrimitives.ReadInt64BigEndian(pktBuf.AsSpan(pktOff + 8, 8));
                        long rtt = Math.Max(1, Environment.TickCount64 - sent);
                        _lastRttMs = rtt;
                        _rel?.UpdateRtt((int)rtt);
                        break;
                    }
                    case UltraLinkProtocol.MAGIC_AUDIO when pktLen > 20:
                        if (_localAudioEnabled)
                        {
                            PlayAdpcmAudio(pktBuf.AsSpan(pktOff + 20, pktLen - 20));
                        }
                        break;
                    case UltraLinkProtocol.MAGIC_VIDEO when pktLen >= 29:
                    {
                        uint fid = BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(pktOff + 8, 4));
                        byte flags = pktBuf[pktOff + 20];
                        bool isAux = (flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;
                        ushort pktIdx = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 21, 2));
                        ushort pktTotal = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 23, 2));
                        ushort fecGroup = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 25, 2));
                        ushort pLen = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 27, 2));
                        if (pktTotal == 0 || pktIdx >= pktTotal || pktTotal > UltraLinkProtocol.MaxVideoPacketsPerFrame || 29 + pLen > pktLen) break;
                        long lastDelivered = isAux ? lastDeliveredAuxFid : lastDeliveredMainFid;
                        if (lastDelivered >= 0 && fid <= (uint)lastDelivered) break;

                        long nowMs = Environment.TickCount64;
                        ulong key = MakeKey(fid, isAux);
                        if (!pending.TryGetValue(key, out var fa))
                        {
                            if (!isAux)
                            {
                                foreach (var older in pending.Values)
                                {
                                    if (!older.IsAux && older.FrameId < fid && older.GotCount < older.PktTotal
                                        && (nowMs - older.FirstSeenMs) >= 6
                                        && (nowMs - older.LastNackMs) >= Math.Max(14, _lastRttMs / 2))
                                    {
                                        older.LastNackMs = nowMs;
                                        SendNackForMissing(older);
                                    }
                                }
                            }
                            fa = new FrameAssembly
                            {
                                FrameId = fid,
                                Flags = flags,
                                IsKey = (flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0,
                                IsAux = isAux,
                                PktTotal = pktTotal,
                                FecGroup = fecGroup,
                                Chunks = new byte[pktTotal][],
                                FirstSeenMs = nowMs
                            };
                            pending[key] = fa;
                        }

                        if (fa.Chunks[pktIdx] == null)
                        {
                            byte[] slice = new byte[pLen];
                            Buffer.BlockCopy(pktBuf, pktOff + 29, slice, 0, pLen);
                            fa.Chunks[pktIdx] = slice;
                            fa.GotCount++;
                            if (pktIdx > fa.MaxPktIdx) fa.MaxPktIdx = pktIdx;
                            if (fa.FecParities.Count > 0 || fa.RsParities.Count > 0) TryFecRecover(fa);

                            if (!isAux && fa.GotCount < fa.PktTotal && (nowMs - fa.FirstSeenMs) >= 6)
                            {
                                bool gapDetected = (fa.MaxPktIdx + 1 - fa.GotCount) >= 2;
                                bool atEnd = pktIdx == fa.PktTotal - 1;
                                if ((atEnd || gapDetected) && (nowMs - fa.LastNackMs) >= Math.Max(14, _lastRttMs / 2))
                                {
                                    fa.LastNackMs = nowMs;
                                    SendNackForMissing(fa);
                                }
                            }
                        }
                        DrainPending(nowMs);
                        break;
                    }
                    case UltraLinkProtocol.MAGIC_RS_FEC when pktLen >= 22:
                    {
                        uint fid = BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(pktOff + 8, 4));
                        ushort gStart = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 12, 2));
                        ushort gCount = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 14, 2));
                        int pIdx = pktBuf[pktOff + 16];
                        bool isAux = (pktBuf[pktOff + 18] & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;
                        ushort pLen = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 20, 2));
                        ulong key = MakeKey(fid, isAux);
                        if (!pending.TryGetValue(key, out var fa) || 22 + pLen > pktLen) break;
                        byte[] parity = new byte[pLen];
                        Buffer.BlockCopy(pktBuf, pktOff + 22, parity, 0, pLen);
                        if (!fa.RsParities.TryGetValue(gStart, out var entry))
                        {
                            entry = (gCount, new Dictionary<int, byte[]>());
                            fa.RsParities[gStart] = entry;
                        }
                        entry.Shards[pIdx] = parity;
                        TryFecRecover(fa);
                        DrainPending(Environment.TickCount64);
                        break;
                    }
                    case UltraLinkProtocol.MAGIC_FEC when pktLen >= 22:
                    {
                        uint fid = BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(pktOff + 8, 4));
                        ushort gStart = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 12, 2));
                        ushort gCount = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 14, 2));
                        ushort pLen = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(pktOff + 20, 2));
                        ulong key = MakeKey(fid, isAux: false);
                        if (!pending.TryGetValue(key, out var fa) || 22 + pLen > pktLen) break;
                        byte[] parity = new byte[pLen];
                        Buffer.BlockCopy(pktBuf, pktOff + 22, parity, 0, pLen);
                        fa.FecParities[gStart] = (gCount, parity);
                        TryFecRecover(fa);
                        DrainPending(Environment.TickCount64);
                        break;
                    }
                }
            }
            catch (OperationCanceledException) { break; }
            catch (ObjectDisposedException) { break; }
            catch { }
        }
    }

    private void SendNackForMissing(FrameAssembly fa)
    {
        var missing = new List<ushort>();
        for (ushort i = 0; i < fa.PktTotal && missing.Count < 24; i++)
        {
            if (fa.Chunks[i] == null) missing.Add(i);
        }
        if (missing.Count == 0) return;
        byte[] pkt = new byte[14 + missing.Count * 2];
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), UltraLinkProtocol.MAGIC_NACK);
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(4, 4), _connId);
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(8, 4), fa.FrameId);
        BinaryPrimitives.WriteUInt16BigEndian(pkt.AsSpan(12, 2), (ushort)missing.Count);
        for (int i = 0; i < missing.Count; i++)
            BinaryPrimitives.WriteUInt16BigEndian(pkt.AsSpan(14 + i * 2, 2), missing[i]);
        SendProtected(pkt);
    }

    private void SendFastIdr()
    {
        byte[] pkt = new byte[8];
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), UltraLinkProtocol.MAGIC_IDR);
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(4, 4), _connId);
        SendProtected(pkt);
    }

    private void EnqueueVideoFrame(byte[] payload, byte flags)
    {
        bool isAux = (flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;
        if (isAux)
        {
            // Ordered Aux FIFO (cap 6): NEVER overwrites an in-flight P-frame mid-GOP (preserves reference chain!).
            bool isKey = (flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
            lock (_auxDecodeLock)
            {
                if (isKey)
                {
                    _auxDecodeQueue.Clear();
                    _auxNeedCleanKey = false;
                }
                else if (_auxNeedCleanKey)
                {
                    return;
                }
                else if (_auxDecodeQueue.Count >= 6)
                {
                    _auxDecodeQueue.Clear();
                    _auxNeedCleanKey = true;
                    return;
                }
                _auxDecodeQueue.Enqueue((payload, flags));
            }
            _decodeSignal.Set();
            return;
        }
        while (_decodeQueue.Count >= 3 && _decodeQueue.TryDequeue(out _)) { }
        _decodeQueue.Enqueue((payload, flags));
        _decodeSignal.Set();
    }

    private void DecodeWorkerLoop(string codecName, CancellationToken ct)
    {
        try
        {
            if (!_viewerMfStarted)
            {
                _viewerMfStarted = true;
                if (Interlocked.Increment(ref _viewerMfRefCount) == 1) MediaFactory.MFStartup(true);
            }

            if (D3D11HardwareVideoRenderer.TryCreate(codecName, _videoW, _videoH, out var d3dRenderer, out _, _hdrEnabled, _chroma444Enabled))
            {
                _activeRenderer = d3dRenderer;
                Dispatcher.BeginInvoke(SyncDxgiSwapChainVisibility);
                try
                {
                    _rendererTag = d3dRenderer!.BackendSummary;
                    bool gotKeyD3d = false;
                    bool gotKeyAux = false;
                    byte[]? fallbackBgraA = null;
                    byte[]? fallbackBgraB = null;
                    bool useFallbackA = true;
                    while (!ct.IsCancellationRequested)
                    {
                        bool gotMain = _decodeQueue.TryDequeue(out var item);
                        if (!gotMain)
                        {
                            // Decode next ordered Aux 4:4:4 frame ONLY when Main queue is completely drained (0ms added latency!)
                            (byte[] Payload, byte Flags)? auxItem = null;
                            lock (_auxDecodeLock)
                            {
                                if (_auxDecodeQueue.Count > 0) auxItem = _auxDecodeQueue.Dequeue();
                            }
                            if (auxItem.HasValue)
                            {
                                bool auxKey = (auxItem.Value.Flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
                                if (gotKeyAux || auxKey)
                                {
                                    gotKeyAux = true;
                                    try { d3dRenderer.DecodeAuxChromaFrame(auxItem.Value.Payload); } catch { }
                                }
                                continue;
                            }
                            _decodeSignal.WaitOne(12);
                            continue;
                        }
                        bool isKey = (item.Flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
                        string frameCodec = (item.Flags & UltraLinkProtocol.VIDEO_FLAG_CODEC_AV1) != 0 ? "av1"
                                          : ((item.Flags & UltraLinkProtocol.VIDEO_FLAG_CODEC_HEVC) != 0 ? "hevc" : "h264");
                        bool frameHdr = (item.Flags & UltraLinkProtocol.VIDEO_FLAG_HDR10) != 0;
                        bool frame444 = (item.Flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_444) != 0;

                        if (!string.Equals(frameCodec, d3dRenderer.ActiveCodec, StringComparison.OrdinalIgnoreCase)
                            || frameHdr != d3dRenderer.IsStreamHdr10
                            || frame444 != d3dRenderer.IsStreamChroma444)
                        {
                            d3dRenderer.ReconfigureStreamIfNeeded(frameCodec, frameHdr, frame444);
                            _activeCodec = frameCodec.ToUpperInvariant();
                            _hdrEnabled = frameHdr;
                            _chroma444Enabled = frame444;
                            gotKeyD3d = false;
                            gotKeyAux = false;
                        }

                        // If an Aux frame is waiting and Main queue is empty, update Aux chroma right before Main presents!
                        if (_decodeQueue.IsEmpty)
                        {
                            (byte[] Payload, byte Flags)? preAux = null;
                            lock (_auxDecodeLock)
                            {
                                if (_auxDecodeQueue.Count > 0) preAux = _auxDecodeQueue.Dequeue();
                            }
                            if (preAux.HasValue)
                            {
                                bool auxKey = (preAux.Value.Flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
                                if (gotKeyAux || auxKey)
                                {
                                    gotKeyAux = true;
                                    try { d3dRenderer.DecodeAuxChromaFrame(preAux.Value.Payload); } catch { }
                                }
                            }
                        }

                        if (!gotKeyD3d && !isKey) continue;
                        gotKeyD3d = true;

                        if (d3dRenderer.DecodeAndRenderFrame(item.Payload, out int rw, out int rh, out IntPtr surfPtr, out bool surfChanged))
                        {
                            if (rw > 0 && rh > 0) { _videoW = rw; _videoH = rh; }
                            _rendererTag = d3dRenderer.BackendSummary;
                            Interlocked.Increment(ref _decodedFpsCount);

                            if (d3dRenderer.HasActiveSwapChain) continue;

                            if (Interlocked.CompareExchange(ref _renderBusy, 1, 0) == 0)
                            {
                                if (d3dRenderer.HasD3D9SharedSurface && surfPtr != IntPtr.Zero && _d3dFrontBufferReady)
                                {
                                    RenderD3D9Surface(surfPtr, rw, rh, surfChanged);
                                }
                                else
                                {
                                    byte[]? target = useFallbackA ? fallbackBgraA : fallbackBgraB;
                                    if (d3dRenderer.TryCopyLatestBgraToBuffer(ref target, out int bw, out int bh) && target != null)
                                    {
                                        if (useFallbackA) fallbackBgraA = target;
                                        else fallbackBgraB = target;
                                        useFallbackA = !useFallbackA;
                                        RenderBgraFrame(target, bw, bh);
                                    }
                                    else
                                    {
                                        Volatile.Write(ref _renderBusy, 0);
                                    }
                                }
                            }
                        }
                    }
                    return;
                }
                finally
                {
                    _activeRenderer = null;
                    DetachD3DImageSafe();
                    try { d3dRenderer?.Dispose(); } catch { }
                }
            }

            // Software fallback path when hardware D3D11 / DXVA is unavailable
            _rendererTag = "CPU";
            Guid inSub = string.Equals(codecName, "av1", StringComparison.OrdinalIgnoreCase)
                ? MFVideoFormat_AV1
                : (string.Equals(codecName, "hevc", StringComparison.OrdinalIgnoreCase)
                    ? VideoFormatGuids.Hevc : VideoFormatGuids.H264);
            var inInfo = new RegisterTypeInfo { GuidMajorType = MediaTypeGuids.Video, GuidSubtype = inSub };
            MediaFactory.MFTEnumEx(
                TransformCategoryGuids.VideoDecoder,
                (uint)(EnumFlag.EnumFlagSyncmft | EnumFlag.EnumFlagLocalmft | EnumFlag.EnumFlagSortandfilter),
                inInfo, null, out IntPtr ptrArr, out uint count);
            if (count == 0 || ptrArr == IntPtr.Zero) return;

            using var act = new IMFActivate(Marshal.ReadIntPtr(ptrArr, 0));
            for (int i = 1; i < count; i++) try { new IMFActivate(Marshal.ReadIntPtr(ptrArr, i * IntPtr.Size)).Dispose(); } catch { }
            Marshal.FreeCoTaskMem(ptrArr);

            using var dec = act.ActivateObject<IMFTransform>();
            ulong Pack(uint hi, uint lo) => ((ulong)hi << 32) | lo;

            using var inMt = MediaFactory.MFCreateMediaType();
            inMt.Set(MediaTypeAttributeKeys.MajorType, MediaTypeGuids.Video);
            inMt.Set(MediaTypeAttributeKeys.Subtype, inSub);
            inMt.Set(MediaTypeAttributeKeys.FrameSize, Pack((uint)_videoW, (uint)_videoH));
            dec.SetInputType(0, inMt, 0);

            void ConfigureNv12Output()
            {
                for (int i = 0; i < 16; i++)
                {
                    try
                    {
                        using var avail = dec.GetOutputAvailableType(0, i);
                        if (avail.GetGUID(MediaTypeAttributeKeys.Subtype) == VideoFormatGuids.NV12)
                        {
                            dec.SetOutputType(0, avail, 0);
                            ulong fs = avail.GetUInt64(MediaTypeAttributeKeys.FrameSize);
                            _alignedW = Math.Max(_videoW, (int)(fs >> 32));
                            _alignedH = Math.Max(_videoH, (int)(fs & 0xFFFFFFFF));
                            return;
                        }
                    }
                    catch { break; }
                }
            }
            ConfigureNv12Output();
            dec.ProcessMessage(TMessageType.MessageNotifyBeginStreaming, UIntPtr.Zero);
            dec.ProcessMessage(TMessageType.MessageNotifyStartOfStream, UIntPtr.Zero);

            bool gotKey = false;
            byte[]? bgraA = null;
            byte[]? bgraB = null;
            bool useSlotA = true;
            while (!ct.IsCancellationRequested)
            {
                if (!_decodeQueue.TryDequeue(out var item))
                {
                    _decodeSignal.WaitOne(15);
                    continue;
                }
                if ((item.Flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0) continue;
                bool itemIsKey = (item.Flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
                if (!gotKey && !itemIsKey) continue;
                gotKey = true;

                using var inSample = MediaFactory.MFCreateSample();
                using var inBuf = MediaFactory.MFCreateMemoryBuffer(item.Payload.Length);
                inBuf.Lock(out IntPtr pIn, out _, out _);
                Marshal.Copy(item.Payload, 0, pIn, item.Payload.Length);
                inBuf.Unlock();
                inBuf.CurrentLength = item.Payload.Length;
                inSample.AddBuffer(inBuf);
                try { dec.ProcessInput(0, inSample, 0); } catch { continue; }

                for (int drain = 0; drain < 4; drain++)
                {
                    int aw = Math.Max(_videoW, _alignedW);
                    int ah = Math.Max(_videoH, _alignedH);
                    var outInfo = dec.GetOutputStreamInfo(0);
                    using var outSample = MediaFactory.MFCreateSample();
                    using var outBuf = MediaFactory.MFCreateMemoryBuffer(Math.Max(outInfo.Size, aw * ah * 3 / 2));
                    outSample.AddBuffer(outBuf);
                    var odb = new OutputDataBuffer { StreamID = 0, Sample = outSample };
                    var hr = dec.ProcessOutput(ProcessOutputFlags.None, 1, ref odb, out _);
                    if (hr.Code == unchecked((int)0xC00D6D61))
                    {
                        ConfigureNv12Output();
                        continue;
                    }
                    if (!hr.Success) break;

                    using var contig = odb.Sample.ConvertToContiguousBuffer();
                    contig.Lock(out IntPtr pNv12, out _, out int len);
                    try
                    {
                        int w = _videoW, h = _videoH;
                        int stride = Math.Max(w, _alignedW);
                        int planeH = Math.Max(h, _alignedH);
                        if (w > 0 && h > 0 && len >= stride * planeH + stride * ((h + 1) / 2))
                        {
                            Interlocked.Increment(ref _decodedFpsCount);
                            if (Interlocked.CompareExchange(ref _renderBusy, 1, 0) == 0)
                            {
                                int needed = w * h * 4;
                                byte[] targetBuf;
                                if (useSlotA)
                                {
                                    if (bgraA == null || bgraA.Length != needed) bgraA = new byte[needed];
                                    targetBuf = bgraA;
                                }
                                else
                                {
                                    if (bgraB == null || bgraB.Length != needed) bgraB = new byte[needed];
                                    targetBuf = bgraB;
                                }
                                useSlotA = !useSlotA;
                                ConvertNv12ToBgra(pNv12, w, h, stride, planeH, targetBuf);
                                RenderBgraFrame(targetBuf, w, h);
                            }
                        }
                    }
                    finally { contig.Unlock(); }
                }
            }
        }
        catch { }
    }

    private static unsafe void ConvertNv12ToBgra(IntPtr nv12Ptr, int w, int h, int stride, int planeH, byte[] dstBgra)
    {
        byte* srcY = (byte*)nv12Ptr;
        byte* srcUV = srcY + stride * planeH;
        fixed (byte* dstBase = dstBgra)
        {
            byte* dstPtr = dstBase;
            Parallel.For(0, h, y =>
            {
                byte* yRow = srcY + y * stride;
                byte* uvRow = srcUV + (y >> 1) * stride;
                byte* outRow = dstPtr + y * w * 4;
                for (int x = 0; x < w; x++)
                {
                    int Y = yRow[x] - 16;
                    int uvOff = x & ~1;
                    int U = uvRow[uvOff] - 128;
                    int V = uvRow[uvOff + 1] - 128;
                    int c = 298 * (Y < 0 ? 0 : Y);
                    int r = (c + 459 * V + 128) >> 8;
                    int g = (c - 55 * U - 136 * V + 128) >> 8;
                    int b = (c + 541 * U + 128) >> 8;
                    outRow[x * 4]     = (byte)(b < 0 ? 0 : (b > 255 ? 255 : b));
                    outRow[x * 4 + 1] = (byte)(g < 0 ? 0 : (g > 255 ? 255 : g));
                    outRow[x * 4 + 2] = (byte)(r < 0 ? 0 : (r > 255 ? 255 : r));
                    outRow[x * 4 + 3] = 255;
                }
            });
        }
    }

    private void RenderD3D9Surface(IntPtr surfacePtr, int w, int h, bool surfaceChanged)
    {
        Dispatcher.BeginInvoke(DispatcherPriority.Render, () =>
        {
            try
            {
                if (_cts.IsCancellationRequested || surfacePtr == IntPtr.Zero) return;
                if (_d3dImage == null)
                {
                    _d3dImage = new D3DImage();
                    _d3dImage.IsFrontBufferAvailableChanged += (_, _) =>
                    {
                        bool avail = _d3dImage?.IsFrontBufferAvailable == true;
                        _d3dFrontBufferReady = avail;
                        if (avail && _boundD3d9Surface != IntPtr.Zero && _d3dImage != null)
                        {
                            try
                            {
                                _d3dImage.Lock();
                                _d3dImage.SetBackBuffer(D3DResourceType.IDirect3DSurface9, _boundD3d9Surface, true);
                                _d3dImage.Unlock();
                            }
                            catch { }
                        }
                    };
                }

                if (!_d3dImage.IsFrontBufferAvailable)
                {
                    _d3dFrontBufferReady = false;
                    return;
                }

                _d3dImage.Lock();
                try
                {
                    if (surfaceChanged || _boundD3d9Surface != surfacePtr)
                    {
                        _d3dImage.SetBackBuffer(D3DResourceType.IDirect3DSurface9, surfacePtr, true);
                        _boundD3d9Surface = surfacePtr;
                    }
                    int dirtyW = Math.Min(w, _d3dImage.PixelWidth);
                    int dirtyH = Math.Min(h, _d3dImage.PixelHeight);
                    if (dirtyW > 0 && dirtyH > 0)
                    {
                        _d3dImage.AddDirtyRect(new Int32Rect(0, 0, dirtyW, dirtyH));
                    }
                }
                finally
                {
                    _d3dImage.Unlock();
                }

                if (!ReferenceEquals(ImgVideo.Source, _d3dImage))
                {
                    ImgVideo.Source = _d3dImage;
                }
            }
            catch
            {
                _d3dFrontBufferReady = false;
            }
            finally
            {
                Volatile.Write(ref _renderBusy, 0);
            }
        });
    }

    private void DetachD3DImageSafe()
    {
        try
        {
            if (Dispatcher.HasShutdownStarted || Dispatcher.HasShutdownFinished) return;
            Dispatcher.Invoke(() =>
            {
                if (_d3dImage != null)
                {
                    try
                    {
                        _d3dImage.Lock();
                        _d3dImage.SetBackBuffer(D3DResourceType.IDirect3DSurface9, IntPtr.Zero);
                        _d3dImage.Unlock();
                    }
                    catch { }
                    _boundD3d9Surface = IntPtr.Zero;
                    if (ReferenceEquals(ImgVideo.Source, _d3dImage))
                    {
                        ImgVideo.Source = null;
                    }
                }
            }, DispatcherPriority.Send, CancellationToken.None, TimeSpan.FromMilliseconds(400));
        }
        catch { }
    }

    private void RenderBgraFrame(byte[] bgra, int w, int h)
    {
        Dispatcher.BeginInvoke(DispatcherPriority.Render, () =>
        {
            try
            {
                if (_bitmap == null || _bitmap.PixelWidth != w || _bitmap.PixelHeight != h)
                {
                    _bitmap = new WriteableBitmap(w, h, 96, 96, PixelFormats.Bgra32, null);
                    ImgVideo.Source = _bitmap;
                }
                _bitmap.WritePixels(new Int32Rect(0, 0, w, h), bgra, w * 4, 0);
            }
            finally
            {
                Volatile.Write(ref _renderBusy, 0);
            }
        });
    }

    private void InitAudioPlayback(string? deviceId = null)
    {
        lock (_audioSwitchLock)
        {
            if (_cleanedUp) return;
            try
            {
                try { _waveOut?.Stop(); _waveOut?.Dispose(); } catch { }
                _waveOut = null;
                try { _activeAudioDevice?.Dispose(); } catch { }
                _activeAudioDevice = null;

                _audioBuf ??= new BufferedWaveProvider(new WaveFormat(48000, 16, 2))
                {
                    BufferDuration = TimeSpan.FromMilliseconds(200),
                    DiscardOnBufferOverflow = true
                };

                MMDevice? targetDev = null;
                if (!string.IsNullOrWhiteSpace(deviceId))
                {
                    try
                    {
                        using var enumerator = new MMDeviceEnumerator();
                        targetDev = enumerator.GetDevice(deviceId);
                    }
                    catch { targetDev = null; }
                }

                _activeAudioDevice = targetDev;
                _waveOut = targetDev != null
                    ? new WasapiOut(targetDev, AudioClientShareMode.Shared, true, 25)
                    : new WasapiOut(AudioClientShareMode.Shared, 25);
                _waveOut.Init(_audioBuf);
                if (_localAudioEnabled) _waveOut.Play();
            }
            catch
            {
                try { _activeAudioDevice?.Dispose(); } catch { }
                _activeAudioDevice = null;
            }
        }
    }

    private void PlayAdpcmAudio(ReadOnlySpan<byte> payload)
    {
        if (_audioBuf == null || payload.Length < 2) return;
        try
        {
            if (payload[0] == 0x01 && payload.Length >= 5)
            {
                byte[] raw = payload.Slice(1).ToArray();
                _audioBuf.AddSamples(raw, 0, raw.Length);
                return;
            }
            short[] pcm = ImaAdpcmCodec.DecodeStereoBlock(payload);
            if (pcm.Length == 0) return;
            byte[] legacyRaw = new byte[pcm.Length * 2];
            Buffer.BlockCopy(pcm, 0, legacyRaw, 0, legacyRaw.Length);
            _audioBuf.AddSamples(legacyRaw, 0, legacyRaw.Length);
        }
        catch { }
    }

    private void BtnReqIdr_Click(object sender, RoutedEventArgs e)
    {
        CloseAllPopovers();
        SendFastIdr();
        ShowToast("已请求刷新画面关键帧 (IDR)");
    }

    private void BtnClose_Click(object sender, RoutedEventArgs e) => Close();

    private void SetOverlay(string text, string? subText = null, bool showCloseBtn = false)
    {
        Dispatcher.BeginInvoke(() =>
        {
            OverlayStatusBox.Visibility = Visibility.Visible;
            OverlayStatusBox.Opacity = 1;
            LblOverlayStatus.Text = text;
            if (subText != null) LblOverlaySub.Text = subText;
            BtnOverlayClose.Visibility = showCloseBtn ? Visibility.Visible : Visibility.Collapsed;
        });
    }

    private void Cleanup()
    {
        if (_cleanedUp) return;
        _cleanedUp = true;
        bool wasConnected = _connected;
        _statsTimer.Stop();
        _barAutoHideTimer.Stop();
        _toastHideTimer.Stop();
        _bitrateDebounceTimer.Stop();
        _peripheralRescanTimer.Stop();
        _gamepadPollTimer.Stop();
        ReleaseGamepadVirtualKeys();
        _connected = false;
        if (_hwndSource != null)
        {
            try { _hwndSource.RemoveHook(ViewerWndProc); } catch { }
            _hwndSource = null;
        }
        UninstallLowLevelKeyboardHook();

        // Gracefully release remote virtual display + unmute host if we muted it + close stream
        if (wasConnected && _rel != null)
        {
            try
            {
                if (_hostMuted)
                {
                    _ = CallRpcAsync("/api/v1/remote-action", JsonSerializer.Serialize(new { action = "unmute" }), 400, CancellationToken.None);
                }
                if (_preparedDisplayOnHost)
                {
                    _ = CallRpcAsync("/api/v1/release-display",
                        JsonSerializer.Serialize(new { reason = "pc_viewer_exit", auth = _activeAuth }), 450, CancellationToken.None);
                }
                Thread.Sleep(60);
                _rel.SendMessage(UltraLinkProtocol.MSG_CLOSE, Array.Empty<byte>());
            }
            catch { }
        }

        try { _activeRenderer?.DetachSwapChain(); } catch { }
        try { _cts.Cancel(); } catch { }
        try { _decodeSignal.Set(); } catch { }
        try { _decodeTask?.Wait(500); } catch { }
        DetachD3DImageSafe();
        lock (_audioSwitchLock)
        {
            try { _waveOut?.Stop(); _waveOut?.Dispose(); } catch { }
            _waveOut = null;
            try { _activeAudioDevice?.Dispose(); } catch { }
            _activeAudioDevice = null;
        }
        try { _transport.Dispose(); } catch { }
        try { _cipher?.Dispose(); _cipher = null; } catch { }
        if (_viewerMfStarted)
        {
            _viewerMfStarted = false;
            if (Interlocked.Decrement(ref _viewerMfRefCount) == 0)
            {
                try { MediaFactory.MFShutdown(); } catch { }
            }
        }
        try { _decodeSignal.Dispose(); } catch { }
        try { _cts.Dispose(); } catch { }
    }
}
