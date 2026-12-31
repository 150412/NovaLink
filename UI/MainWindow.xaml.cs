using System.Diagnostics;
using System.Net.Http;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using MoonShineLink.Config;
using MoonShineLink.Localization;
using MoonShineLink.Services;

namespace MoonShineLink.UI;

public partial class MainWindow : Window
{
    private readonly SettingsStore _settings;
    private readonly EmbeddedRuntimeExtractor _extractor;
    private readonly SunshineHostManager _sunshine;
    private readonly WanDirectEngine _wan;
    private readonly PairingCoordinatorService _coordinator;
    private readonly LanDiscoveryService _discovery;
    private readonly FileTransferService _transfers;
    private readonly Action _exitAction;

    private readonly DispatcherTimer _statusTimer;
    private readonly DispatcherTimer _p2pPollTimer;

    private List<DiscoveredLanHost> _lanHosts = new();
    private List<PairedSunshineClient> _pairedClients = new();
    private DeviceCardModel? _selectedDevice;
    private DeviceCardModel? _heroDevice;
    private string _deviceFilter = "all";
    private int _currentPage = 0;
    private int _currentSettingsTab = 0;
    private bool _passcodeVisible = false;
    private bool _hostMutedUi = false;
    private bool _initializing = true;
    private bool _allowClose = false;
    private bool _pollingP2p = false;
    private bool _termBusy = false;
    private TrayIconManager? _tray;
    private VirtualKeyPadWindow? _virtualKeyPad;
    private string _cachedControlledVddLabel = "";
    private static readonly bool _isAdminCached = SystemIntegrationService.IsRunningAsAdministrator();
    private static readonly SolidColorBrush _dotGreen = CreateFrozenBrush(0, 180, 42);
    private static readonly SolidColorBrush _dotAmber = CreateFrozenBrush(245, 158, 11);
    private static readonly SolidColorBrush _dotRed = CreateFrozenBrush(239, 68, 68);
    private static readonly SolidColorBrush _dotSlate = CreateFrozenBrush(148, 163, 184);

    private static SolidColorBrush CreateFrozenBrush(byte r, byte g, byte b)
    {
        var br = new SolidColorBrush(System.Windows.Media.Color.FromRgb(r, g, b));
        br.Freeze();
        return br;
    }

    private sealed class DeviceCardModel
    {
        public string Id { get; set; } = "";
        public string Name { get; set; } = "";
        public string Remark { get; set; } = "";
        public string OsType { get; set; } = "Windows";
        public string Version { get; set; } = AppSettings.AppVersionString;
        public string Address { get; set; } = "";
        public string DeviceCode { get; set; } = "";
        public string SunshineCertUuid { get; set; } = "";
        public bool IsOnline { get; set; }
        public bool IsStreamingNow { get; set; }
        public bool IsSelf { get; set; }
        public bool IsPc => !SettingsStore.IsMobileOsType(OsType)
                            && (OsType.Contains("Win", StringComparison.OrdinalIgnoreCase)
                                || OsType.Contains("Mac", StringComparison.OrdinalIgnoreCase)
                                || OsType.Contains("Linux", StringComparison.OrdinalIgnoreCase)
                                || string.Equals(OsType.Trim(), "PC", StringComparison.OrdinalIgnoreCase));
        public DateTime LastSeenUtc { get; set; } = DateTime.UtcNow;
    }

    public MainWindow(
        SettingsStore settings,
        EmbeddedRuntimeExtractor extractor,
        SunshineHostManager sunshine,
        WanDirectEngine wan,
        PairingCoordinatorService coordinator,
        LanDiscoveryService discovery,
        FileTransferService transfers,
        Action exitAction)
    {
        _settings = settings;
        _extractor = extractor;
        _sunshine = sunshine;
        _wan = wan;
        _coordinator = coordinator;
        _discovery = discovery;
        _transfers = transfers;
        _exitAction = exitAction;

        InitializeComponent();
        string appVerTag = $"v{AppSettings.AppVersionString}";
        Title = $"NovaLink {appVerTag}";
        TxtSidebarVersion.Text = appVerTag;
        TxtAboutVersion.Text = $"NovaLink {appVerTag}";
        TxtTermOutput.Text = $"NovaLink Terminal Console {appVerTag} — 输入命令或点击上方快捷排障按钮。\n";
        AppI18n.SetLanguage(_settings.Current.Language);
        SourceInitialized += (_, _) =>
        {
            ApplyNativeDwmRoundedCorners();
            InitMainPeripheralHotPlugWatcher();
        };
        Loaded += (_, _) =>
        {
            AppI18n.ApplyToWindow(this);
            HighlightLanguagePills();
            RefreshMainPeripheralsUi(announceToLog: false);
            Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Render, new Action(PlayWindowOpenAnimation));
        };
        StateChanged += MainWindow_StateChanged;

        _tray = new TrayIconManager(
            _settings,
            showWindow: () => Dispatcher.Invoke(ShowWithAnimation),
            copyInvite: () => Dispatcher.Invoke(CopyInviteToClipboard),
            exitApp: () => Dispatcher.Invoke(ForceExit)
        );
        _tray.Initialize();

        _transfers.RecordsChanged += () => Dispatcher.BeginInvoke(RefreshTransfersUi);
        _coordinator.DevicesUpdated += () => Dispatcher.BeginInvoke(() => _ = RefreshAllDevicesAsync());
        _coordinator.PasscodeAutoRotated += () => Dispatcher.BeginInvoke(RefreshAssistPasscodeDisplay);
        _coordinator.VirtualDisplayStateChanged += () => Dispatcher.BeginInvoke(RefreshDisplayUi);
        _sunshine.StateChanged += () => Dispatcher.BeginInvoke(() => { UpdateStatusPills(); RefreshDisplayUi(); UpdateControlledHeroUi(); if (_currentPage == 1) RenderDevicesAndHomeUi(); });
        _sunshine.ClientConnected += () => Dispatcher.BeginInvoke(() => { UpdateControlledHeroUi(); RenderDevicesAndHomeUi(); });
        _sunshine.ClientDisconnected += () => Dispatcher.BeginInvoke(() => { UpdateControlledHeroUi(); RenderDevicesAndHomeUi(); });
        _wan.StateChanged += () => Dispatcher.BeginInvoke(() => { UpdateStatusPills(); RefreshTunnelUi(); RefreshQrVisual(); });

        ApplyTheme(string.Equals(_settings.Current.ThemeMode, "dark", StringComparison.OrdinalIgnoreCase));
        LoadAllSettingsToUi();
        AppI18n.ApplyToWindow(this);
        HighlightLanguagePills();
        SwitchPage(1);
        SwitchSettingsTab(0);
        _initializing = false;

        _statusTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _statusTimer.Tick += (_, _) =>
        {
            if (!IsVisible || WindowState == WindowState.Minimized) return;
            UpdateStatusPills();
            UpdateControlledHeroUi();
        };
        _statusTimer.Start();

        _p2pPollTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(6) };
        _p2pPollTimer.Tick += async (_, _) =>
        {
            if (!IsVisible || WindowState == WindowState.Minimized || _sunshine.IsClientStreaming) return;
            await PollWanStatusAsync();
        };
        _p2pPollTimer.Start();

        UpdateStatusPills();
        UpdateControlledHeroUi();
        RefreshDisplayUi();
        RefreshTransfersUi();
        RenderPortForwardRulesUi();
        RenderQuickLaunchUi();
        LoadCustomCoverImage();
        _ = RefreshAllDevicesAsync();
        _ = PollWanStatusAsync();
    }

    // ==================== THEME ENGINE (COSMIC-SAPPHIRE LIGHT <-> DEEP OBSIDIAN DARK) ====================

    private static LinearGradientBrush MakeGrad(System.Windows.Media.Color c0, System.Windows.Media.Color c1, System.Windows.Media.Color c2)
    {
        var g = new LinearGradientBrush { StartPoint = new System.Windows.Point(0, 0), EndPoint = new System.Windows.Point(1, 1) };
        g.GradientStops.Add(new GradientStop(c0, 0.0));
        g.GradientStops.Add(new GradientStop(c1, 0.55));
        g.GradientStops.Add(new GradientStop(c2, 1.0));
        g.Freeze();
        return g;
    }

    private static LinearGradientBrush MakeVerticalGrad(System.Windows.Media.Color top, System.Windows.Media.Color bottom)
    {
        var g = new LinearGradientBrush { StartPoint = new System.Windows.Point(0, 0), EndPoint = new System.Windows.Point(0, 1) };
        g.GradientStops.Add(new GradientStop(top, 0.0));
        g.GradientStops.Add(new GradientStop(bottom, 1.0));
        g.Freeze();
        return g;
    }

    private static LinearGradientBrush MakeGlassBody(
        System.Windows.Media.Color topSheen,
        System.Windows.Media.Color upperMid,
        System.Windows.Media.Color lowerMid,
        System.Windows.Media.Color bottomBounce)
    {
        var g = new LinearGradientBrush { StartPoint = new System.Windows.Point(0, 0), EndPoint = new System.Windows.Point(0, 1) };
        g.GradientStops.Add(new GradientStop(topSheen, 0.0));
        g.GradientStops.Add(new GradientStop(upperMid, 0.18));
        g.GradientStops.Add(new GradientStop(lowerMid, 0.82));
        g.GradientStops.Add(new GradientStop(bottomBounce, 1.0));
        g.Freeze();
        return g;
    }

    private static LinearGradientBrush MakeGlassRim(System.Windows.Media.Color top, System.Windows.Media.Color mid, System.Windows.Media.Color bottom)
    {
        var g = new LinearGradientBrush { StartPoint = new System.Windows.Point(0, 0), EndPoint = new System.Windows.Point(0, 1) };
        g.GradientStops.Add(new GradientStop(top, 0.0));
        g.GradientStops.Add(new GradientStop(mid, 0.45));
        g.GradientStops.Add(new GradientStop(bottom, 1.0));
        g.Freeze();
        return g;
    }

    private static RadialGradientBrush MakeAuroraOrb(System.Windows.Media.Color inner, System.Windows.Media.Color mid)
    {
        var r = new RadialGradientBrush
        {
            Center = new System.Windows.Point(0.5, 0.5),
            GradientOrigin = new System.Windows.Point(0.5, 0.5),
            RadiusX = 0.5,
            RadiusY = 0.5
        };
        r.GradientStops.Add(new GradientStop(inner, 0.0));
        r.GradientStops.Add(new GradientStop(mid, 0.54));
        r.GradientStops.Add(new GradientStop(System.Windows.Media.Color.FromArgb(0, mid.R, mid.G, mid.B), 1.0));
        r.Freeze();
        return r;
    }

    private const int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
    private const int DWMWA_WINDOW_CORNER_PREFERENCE = 33;
    private const int DWMWA_BORDER_COLOR = 34;
    private const int DWMWCP_ROUND = 2;
    private const int GWL_EXSTYLE = -20;
    private const int WS_EX_LAYERED = 0x00080000;
    private const uint LWA_ALPHA = 0x00000002;
    private const uint SWP_NOSIZE = 0x0001;
    private const uint SWP_NOZORDER = 0x0004;
    private const uint SWP_NOACTIVATE = 0x0010;

    [System.Runtime.InteropServices.DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    private static extern int GetWindowLong(IntPtr hWnd, int nIndex);

    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    private static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);

    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetLayeredWindowAttributes(IntPtr hwnd, uint crKey, byte bAlpha, uint dwFlags);

    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    private static extern bool GetWindowRect(IntPtr hWnd, out WIN32_RECT lpRect);

    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    private struct WIN32_RECT { public int Left, Top, Right, Bottom; }

    private bool _closingAnimated;
    private EventHandler? _activeDwmRenderHandler;
    private int _dwmAnimGen;
    private bool _hasSavedRestRect;
    private int _savedRestX, _savedRestY;

    private void ApplyNativeDwmRoundedCorners()
    {
        try
        {
            IntPtr hwnd = new System.Windows.Interop.WindowInteropHelper(this).Handle;
            if (hwnd == IntPtr.Zero) return;
            int pref = DWMWCP_ROUND;
            DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, ref pref, sizeof(int));
            bool dark = string.Equals(_settings.Current.ThemeMode, "dark", StringComparison.OrdinalIgnoreCase);
            int darkVal = dark ? 1 : 0;
            DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, ref darkVal, sizeof(int));
            int borderColor = dark ? 0x00663F24 : 0x00F0DFCE; // COLORREF BGR subtle specular rim
            DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR, ref borderColor, sizeof(int));
        }
        catch { }
    }

    private void CancelDwmWindowTransition(bool restoreRestPos)
    {
        _dwmAnimGen++;
        if (_activeDwmRenderHandler != null)
        {
            CompositionTarget.Rendering -= _activeDwmRenderHandler;
            _activeDwmRenderHandler = null;
        }
        try
        {
            IntPtr hwnd = new System.Windows.Interop.WindowInteropHelper(this).Handle;
            if (hwnd != IntPtr.Zero)
            {
                if (restoreRestPos && _hasSavedRestRect)
                {
                    SetWindowPos(hwnd, IntPtr.Zero, _savedRestX, _savedRestY, 0, 0, SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
                }
                int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
                if ((ex & WS_EX_LAYERED) != 0)
                {
                    SetLayeredWindowAttributes(hwnd, 0, 255, LWA_ALPHA);
                    SetWindowLong(hwnd, GWL_EXSTYLE, ex & ~WS_EX_LAYERED);
                }
            }
        }
        catch { }
        _hasSavedRestRect = false;
    }

    /// <summary>
    /// VSync-locked 120Hz/144Hz GPU-composited DWM window transition using temporary WS_EX_LAYERED (LWA_ALPHA)
    /// + SetWindowPos glide + GPU BitmapCache on RootBorder — ZERO CPU UpdateLayeredWindow stutter!
    /// </summary>
    private void RunDwmWindowTransition(
        double fromAlpha, double toAlpha,
        int startOffsetX, int startOffsetY,
        int endOffsetX, int endOffsetY,
        double fromScale, double toScale,
        int durationMs, bool easeOut,
        bool restoreRestPosAtEnd,
        Action? onCompleted)
    {
        CancelDwmWindowTransition(restoreRestPos: true);
        IntPtr hwnd = new System.Windows.Interop.WindowInteropHelper(this).Handle;
        if (hwnd == IntPtr.Zero || RootBorder == null || WindowState == WindowState.Maximized)
        {
            onCompleted?.Invoke();
            return;
        }

        if (!GetWindowRect(hwnd, out var rect))
        {
            onCompleted?.Invoke();
            return;
        }
        _savedRestX = rect.Left;
        _savedRestY = rect.Top;
        _hasSavedRestRect = true;

        int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
        if ((ex & WS_EX_LAYERED) == 0)
        {
            SetWindowLong(hwnd, GWL_EXSTYLE, ex | WS_EX_LAYERED);
        }
        SetLayeredWindowAttributes(hwnd, 0, (byte)Math.Clamp((int)Math.Round(fromAlpha * 255.0), 0, 255), LWA_ALPHA);
        if (startOffsetX != 0 || startOffsetY != 0)
        {
            SetWindowPos(hwnd, IntPtr.Zero, _savedRestX + startOffsetX, _savedRestY + startOffsetY, 0, 0, SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
        }

        var sc = new ScaleTransform(fromScale, fromScale);
        RootBorder.CacheMode = new BitmapCache { EnableClearType = true, SnapsToDevicePixels = false };
        RootBorder.RenderTransformOrigin = new System.Windows.Point(endOffsetX > 0 ? 0.92 : 0.5, endOffsetY > 0 ? 0.95 : 0.5);
        RootBorder.RenderTransform = sc;

        int myGen = ++_dwmAnimGen;
        var sw = System.Diagnostics.Stopwatch.StartNew();

        EventHandler? handler = null;
        handler = (_, _) =>
        {
            if (myGen != _dwmAnimGen) return;
            double rawT = Math.Clamp(sw.Elapsed.TotalMilliseconds / Math.Max(1, durationMs), 0.0, 1.0);
            double eased = easeOut
                ? 1.0 - Math.Pow(1.0 - rawT, 4.0)   // Quartic EaseOut (silky deceleration)
                : Math.Pow(rawT, 2.6);              // Crisp Power EaseIn

            double a = fromAlpha + (toAlpha - fromAlpha) * eased;
            int curX = _savedRestX + (int)Math.Round(startOffsetX + (endOffsetX - startOffsetX) * eased);
            int curY = _savedRestY + (int)Math.Round(startOffsetY + (endOffsetY - startOffsetY) * eased);
            double curS = fromScale + (toScale - fromScale) * eased;

            SetLayeredWindowAttributes(hwnd, 0, (byte)Math.Clamp((int)Math.Round(a * 255.0), 0, 255), LWA_ALPHA);
            SetWindowPos(hwnd, IntPtr.Zero, curX, curY, 0, 0, SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
            sc.ScaleX = curS;
            sc.ScaleY = curS;

            if (rawT >= 1.0)
            {
                if (handler != null) CompositionTarget.Rendering -= handler;
                _activeDwmRenderHandler = null;
                RootBorder.CacheMode = null;
                RootBorder.RenderTransform = Transform.Identity;
                if (restoreRestPosAtEnd && _hasSavedRestRect)
                {
                    SetWindowPos(hwnd, IntPtr.Zero, _savedRestX, _savedRestY, 0, 0, SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
                }
                _hasSavedRestRect = false;
                if (toAlpha >= 0.99)
                {
                    int curEx = GetWindowLong(hwnd, GWL_EXSTYLE);
                    if ((curEx & WS_EX_LAYERED) != 0)
                    {
                        SetLayeredWindowAttributes(hwnd, 0, 255, LWA_ALPHA);
                        SetWindowLong(hwnd, GWL_EXSTYLE, curEx & ~WS_EX_LAYERED);
                    }
                }
                onCompleted?.Invoke();
            }
        };

        _activeDwmRenderHandler = handler;
        CompositionTarget.Rendering += handler;
    }

    public void ShowWithAnimation()
    {
        CancelDwmWindowTransition(restoreRestPos: true);
        _closingAnimated = false;
        ShowInTaskbar = true;
        Show();
        WindowState = WindowState.Normal;
        Activate();
        Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Render, new Action(PlayWindowOpenAnimation));
        if (_currentPage == 8) RebuildPcScreenWall();
    }

    private WindowState _prevWindowState = WindowState.Normal;

    private void MainWindow_StateChanged(object? sender, EventArgs e)
    {
        if (WindowState == WindowState.Minimized)
        {
            StopAllPcScreenWallStreams();
        }
        else if (_prevWindowState == WindowState.Minimized && WindowState != WindowState.Minimized)
        {
            Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Render, new Action(PlayWindowOpenAnimation));
            if (_currentPage == 8) RebuildPcScreenWall();
        }
        _prevWindowState = WindowState;
    }

    public void PlayWindowOpenAnimation()
    {
        if (RootBorder == null || !IsVisible) return;
        _closingAnimated = false;
        RunDwmWindowTransition(
            fromAlpha: 0.0, toAlpha: 1.0,
            startOffsetX: 0, startOffsetY: 16,
            endOffsetX: 0, endOffsetY: 0,
            fromScale: 0.965, toScale: 1.0,
            durationMs: 210, easeOut: true,
            restoreRestPosAtEnd: true,
            onCompleted: null);
    }

    private void ResetRootTransform()
    {
        CancelDwmWindowTransition(restoreRestPos: true);
        if (RootBorder == null) return;
        RootBorder.CacheMode = null;
        RootBorder.BeginAnimation(OpacityProperty, null);
        RootBorder.Opacity = 1;
        RootBorder.RenderTransformOrigin = new System.Windows.Point(0.5, 0.5);
        RootBorder.RenderTransform = Transform.Identity;
    }

    private void PlayMinimizeToTrayAnimation(Action onCompleted)
    {
        if (RootBorder == null || !IsVisible || WindowState == WindowState.Minimized)
        {
            onCompleted();
            return;
        }
        if (_closingAnimated) return;
        _closingAnimated = true;

        RunDwmWindowTransition(
            fromAlpha: 1.0, toAlpha: 0.0,
            startOffsetX: 0, startOffsetY: 0,
            endOffsetX: 34, endOffsetY: 42,
            fromScale: 1.0, toScale: 0.88,
            durationMs: 185, easeOut: false,
            restoreRestPosAtEnd: true,
            onCompleted: onCompleted);
    }

    private void PlayMinimizeToTaskbarAnimation(Action onCompleted)
    {
        if (RootBorder == null || !IsVisible || WindowState == WindowState.Minimized)
        {
            onCompleted();
            return;
        }
        if (_closingAnimated) return;
        _closingAnimated = true;

        RunDwmWindowTransition(
            fromAlpha: 1.0, toAlpha: 0.0,
            startOffsetX: 0, startOffsetY: 0,
            endOffsetX: 0, endOffsetY: 46,
            fromScale: 1.0, toScale: 0.92,
            durationMs: 165, easeOut: false,
            restoreRestPosAtEnd: true,
            onCompleted: onCompleted);
    }

    private void PlayWindowCloseAnimation(Action onCompleted)
    {
        if (RootBorder == null || !IsVisible || WindowState == WindowState.Minimized)
        {
            onCompleted();
            return;
        }
        if (_closingAnimated) return;
        _closingAnimated = true;

        RunDwmWindowTransition(
            fromAlpha: 1.0, toAlpha: 0.0,
            startOffsetX: 0, startOffsetY: 0,
            endOffsetX: 0, endOffsetY: 16,
            fromScale: 1.0, toScale: 0.96,
            durationMs: 155, easeOut: false,
            restoreRestPosAtEnd: false,
            onCompleted: onCompleted);
    }

    private void AnimateEntrance(UIElement? target, double offsetX, double offsetY, int durationMs = 220)
    {
        if (target == null) return;
        if (!SystemParameters.ClientAreaAnimation)
        {
            target.BeginAnimation(OpacityProperty, null);
            target.Opacity = 1;
            target.RenderTransform = Transform.Identity;
            return;
        }
        var ease = new QuinticEase { EasingMode = EasingMode.EaseOut };
        var dur = TimeSpan.FromMilliseconds(durationMs);

        target.CacheMode = new BitmapCache { EnableClearType = true, SnapsToDevicePixels = false };
        var scale = new ScaleTransform(0.985, 0.985);
        var tt = new TranslateTransform(offsetX, offsetY);
        var tg = new TransformGroup();
        tg.Children.Add(scale);
        tg.Children.Add(tt);
        target.RenderTransformOrigin = new System.Windows.Point(0.5, 0.5);
        target.RenderTransform = tg;
        target.BeginAnimation(OpacityProperty, null);
        target.Opacity = 0;

        var fadeIn = new DoubleAnimation(0, 1, dur) { EasingFunction = ease };
        fadeIn.Completed += (_, _) => { target.CacheMode = null; };
        target.BeginAnimation(OpacityProperty, fadeIn);
        scale.BeginAnimation(ScaleTransform.ScaleXProperty, new DoubleAnimation(0.985, 1.0, dur) { EasingFunction = ease });
        scale.BeginAnimation(ScaleTransform.ScaleYProperty, new DoubleAnimation(0.985, 1.0, dur) { EasingFunction = ease });
        if (Math.Abs(offsetX) > 0.1)
            tt.BeginAnimation(TranslateTransform.XProperty, new DoubleAnimation(offsetX, 0, dur) { EasingFunction = ease });
        if (Math.Abs(offsetY) > 0.1)
            tt.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(offsetY, 0, dur) { EasingFunction = ease });
    }

    private void ApplyTheme(bool dark)
    {
        if (dark)
        {
            // Apple HIG Dark Palette (Neutral graphite content surfaces + frosted Liquid Glass sidebar/chrome)
            Resources["BgWindowBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(24, 24, 26));
            Resources["BgContentBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(20, 20, 22));
            Resources["BgCardBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(28, 28, 30));
            Resources["BgSubCardBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(36, 36, 38));
            Resources["RailBgBrush"] = MakeVerticalGrad(
                System.Windows.Media.Color.FromRgb(30, 30, 34),
                System.Windows.Media.Color.FromRgb(24, 24, 27));
            Resources["SidebarActiveBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromArgb(46, 10, 132, 255));
            Resources["SidebarHoverBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromArgb(20, 255, 255, 255));
            Resources["PillBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(44, 44, 46));
            Resources["BorderSubtleBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(48, 48, 52));
            Resources["DividerBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromArgb(48, 255, 255, 255));
            Resources["TextPrimaryBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(245, 245, 247));
            Resources["TextSecondaryBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(152, 152, 157));
            Resources["InputBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(36, 36, 39));
            Resources["AccentBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(10, 132, 255));
            Resources["AccentHoverBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(64, 156, 255));
            Resources["AccentSoftBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromArgb(44, 10, 132, 255));
            Resources["AccentSoftTextBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(100, 181, 255));
            Resources["DangerSoftBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromArgb(46, 255, 69, 58));
            Resources["DangerTextBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(255, 105, 97));
            Resources["SwitchOnBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(48, 209, 88));
            Resources["SwitchOffBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(58, 58, 62));
            Resources["AuroraOrb1Brush"] = System.Windows.Media.Brushes.Transparent;
            Resources["AuroraOrb2Brush"] = System.Windows.Media.Brushes.Transparent;
            Resources["AuroraOrb3Brush"] = System.Windows.Media.Brushes.Transparent;
            Resources["AccentGradientBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(10, 132, 255));
            Resources["AccentHoverGradientBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(64, 156, 255));
            if (MenuToggleTheme != null) MenuToggleTheme.Header = AppI18n.T("切换浅色外观");
        }
        else
        {
            // Apple HIG Light Palette (Clean macOS grouped canvas + crisp white cards + frosted Liquid Glass sidebar)
            Resources["BgWindowBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(236, 238, 242));
            Resources["BgContentBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(245, 245, 247));
            Resources["BgCardBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(255, 255, 255));
            Resources["BgSubCardBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(242, 242, 247));
            Resources["RailBgBrush"] = MakeVerticalGrad(
                System.Windows.Media.Color.FromRgb(243, 244, 248),
                System.Windows.Media.Color.FromRgb(236, 238, 243));
            Resources["SidebarActiveBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromArgb(31, 0, 122, 255));
            Resources["SidebarHoverBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromArgb(14, 0, 0, 0));
            Resources["PillBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(255, 255, 255));
            Resources["BorderSubtleBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(229, 229, 234));
            Resources["DividerBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(229, 229, 234));
            Resources["TextPrimaryBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(29, 29, 31));
            Resources["TextSecondaryBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(110, 110, 115));
            Resources["InputBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(255, 255, 255));
            Resources["AccentBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(0, 122, 255));
            Resources["AccentHoverBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(0, 102, 214));
            Resources["AccentSoftBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromArgb(26, 0, 122, 255));
            Resources["AccentSoftTextBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(0, 102, 214));
            Resources["DangerSoftBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromArgb(26, 255, 59, 48));
            Resources["DangerTextBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(215, 0, 21));
            Resources["SwitchOnBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(52, 199, 89));
            Resources["SwitchOffBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(209, 209, 214));
            Resources["AuroraOrb1Brush"] = System.Windows.Media.Brushes.Transparent;
            Resources["AuroraOrb2Brush"] = System.Windows.Media.Brushes.Transparent;
            Resources["AuroraOrb3Brush"] = System.Windows.Media.Brushes.Transparent;
            Resources["AccentGradientBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(0, 122, 255));
            Resources["AccentHoverGradientBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(0, 102, 214));
            if (MenuToggleTheme != null) MenuToggleTheme.Header = AppI18n.T("切换深色外观");
        }
        ApplyNativeDwmRoundedCorners();
        HighlightThemePills();
        HighlightLanguagePills();
        HighlightRailButtons();
        HighlightSettingsTabButtons();
        RenderSidebarMyDevices();
        if (_currentPage == 8) RebuildPcScreenWall();
        if (!_initializing && RootBorder != null && SystemParameters.ClientAreaAnimation)
        {
            RootBorder.BeginAnimation(OpacityProperty, new DoubleAnimation(0.92, 1.0, TimeSpan.FromMilliseconds(165))
            {
                EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
            });
        }
    }

    // ==================== INITIALIZATION & SETTINGS SYNC ====================

    private void LoadAllSettingsToUi()
    {
        var c = _settings.Current;

        // Assist page
        SwAllowIncoming.IsChecked = c.AllowIncomingRemote;
        TxtDeviceId.Text = c.FormattedDeviceId;
        RefreshAssistPasscodeDisplay();
        LblFixedPassState.Text = string.IsNullOrWhiteSpace(c.FixedPassword) ? "未设置" : "已启用固定密码";
        CmbQuality.SelectedIndex = Math.Clamp(c.DefaultQualityIndex, 0, 3);
        TxtCustomVddWidth.Text = Math.Clamp(c.CustomVirtualWidth, 640, 4096).ToString();
        TxtCustomVddHeight.Text = Math.Clamp(c.CustomVirtualHeight, 360, 2160).ToString();
        if (c.DefaultFps > 120) c.DefaultFps = 120;
        HighlightExpiryPills();
        RefreshQrVisual();

        var ips = LanDiscoveryService.GetActiveLanIPv4Addresses();
        TxtLanInfo.Text = ips.Count == 0
            ? $"局域网 IP：暂未检测到（本机调试页 http://127.0.0.1:{c.CoordinatorPort}/connect）"
            : $"局域网 IP：{string.Join(" / ", ips)}  ·  手机浏览器落地页：http://{ips[0]}:{c.CoordinatorPort}/connect";

        // Virtual Display page
        CmbDisplayMode.SelectedIndex = c.PrivacyBlackScreen ? 2 : c.DisplayMode switch
        {
            "virtual_primary" => 1,
            "virtual_only" => 2,
            "physical" => 3,
            _ => 0
        };
        SwAutoCloseVdd.IsChecked = c.AutoCloseVirtualDisplayOnDisconnect;
        ChkAutoRes.IsChecked = c.AutoMatchClientResolution;
        ChkPreferHevc.IsChecked = c.PreferHevc;
        ChkDefaultHdr.IsChecked = c.EnableHdr;
        ChkDefaultTrueColor444.IsChecked = c.EnableTrueColor444;
        UpdateHomeFeatureCardsUi();

        // Terminal page
        SwTermAllowMobile.IsChecked = c.AllowRemoteTerminal;

        // Settings -> Tab 0 (常规)
        SwGenPreventSleep.IsChecked = c.PreventSleep;
        SwGenLanNoPass.IsChecked = c.AllowLanPasswordless;
        TxtSetDeviceName.Text = c.EffectiveDeviceName;
        SwLaunchOnStartup.IsChecked = SystemIntegrationService.IsLaunchOnStartupEnabled();
        LblSetReceiveFolder.Text = c.EffectiveReceiveFolder;
        LblTransferFolderHint.Text = $"接收文件夹：{c.EffectiveReceiveFolder}";
        SwMinimizeToTray.IsChecked = c.MinimizeToTrayOnClose;
        CmbCloseBehavior.SelectedIndex = c.MinimizeToTrayOnClose ? 0 : 1;

        // Settings -> Tab 1 (外观画面)
        HighlightFpsPills();
        SwAutoFullscreen.IsChecked = c.AutoFullscreenOnConnect;
        HighlightThemePills();
        SwPrivacyBlackScreen.IsChecked = c.PrivacyBlackScreen;

        // Settings -> Tab 2 (键盘与外设)
        SwRunAsAdmin.IsChecked = c.RunAsAdminForGameInput;
        UpdateAdminPrivilegeUi();
        SliderMouseSens.Value = Math.Clamp(c.MouseSensitivityPercent, 50, 200);
        LblMouseSensVal.Text = $"{(int)SliderMouseSens.Value}%";
        SwHideLocalCursor.IsChecked = c.HideLocalCursorInRemote;
        SwRawMouseInput.IsChecked = c.EnableRawMouseInput;
        SwSideAndHWheel.IsChecked = c.EnableMouseSideAndHWheel;
        _sunshine.NativeHost.MouseSensitivityPercent = c.MouseSensitivityPercent;
        HighlightHotkeyPrefixPills();

        // Settings -> Tab 3 (安全)
        TxtFixedPassword.Text = c.FixedPassword;
        SwSecAllowIncoming.IsChecked = c.AllowIncomingRemote;
        SwSecLanNoPass.IsChecked = c.AllowLanPasswordless;
        SwSecAutoLock.IsChecked = c.AutoLockOnDisconnect;
        SwSecAllowFiles.IsChecked = c.AllowFileTransfer;
        SwSecAllowClipboard.IsChecked = c.AllowClipboard;
        SwSecAllowAudio.IsChecked = c.AllowAudio;
        SwSecAllowPower.IsChecked = c.AllowRemotePower;
        SwSecAllowTerm.IsChecked = c.AllowRemoteTerminal;

        // Settings -> Tab 4 (网络)
        SwNetLanDiscover.IsChecked = c.EnableLanDiscovery;
        SwNetP2pHost.IsChecked = c.EnableWanDirect;
        HighlightProtoPills();
        SwNetPreventSleep.IsChecked = c.PreventSleep;
        SwNetLidClose.IsChecked = c.PreventSleepOnLidClose;

        // Settings -> Tab 5 (UltraLink v7 异地直连)
        RefreshTunnelUi();

        SwUseCustomRelay.IsChecked = c.UseCustomUdpRelay;
        TxtCustomRelayAddr.Text = c.CustomUdpRelayAddr;
        TxtRelayServers.Text = c.SignalingBrokers;
    }

    public void AppendLog(string line)
    {
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(() => AppendLog(line));
            return;
        }
        TxtLogBox.AppendText(line + Environment.NewLine);
        if (TxtLogBox.LineCount > 450)
        {
            TxtLogBox.Text = string.Join(Environment.NewLine, TxtLogBox.Text.Split(Environment.NewLine).TakeLast(280));
        }
        TxtLogBox.ScrollToEnd();
    }

    private void RefreshAssistPasscodeDisplay()
    {
        string txt = _passcodeVisible ? _settings.Current.ConnectPasscode : "••••••";
        TxtPasscode.Text = txt;
    }

    private void RefreshQrVisual()
    {
        try
        {
            string url = _coordinator.BuildConnectUrl();
            var bmp = QrMatrixGenerator.RenderWpfBitmap(url, pixelsPerModule: 8, quietModules: 4);
            QrImage.Source = bmp;
        }
        catch (Exception ex)
        {
            AppendLog("二维码生成异常: " + ex.Message);
        }
    }

    // ==================== NAVIGATION & COLLAPSIBLE SIDEBAR ====================

    private void ToggleGroupMyDevices_Click(object sender, RoutedEventArgs e)
    {
        bool vis = GroupMyDevicesBody.Visibility == Visibility.Visible;
        GroupMyDevicesBody.Visibility = vis ? Visibility.Collapsed : Visibility.Visible;
        ChevMyDevices.Text = vis ? "˅" : "˄";
        if (!vis) AnimateEntrance(GroupMyDevicesBody, 0, -6, 170);
    }

    private void ToggleGroupAssist_Click(object sender, RoutedEventArgs e)
    {
        bool vis = GroupAssistBody.Visibility == Visibility.Visible;
        GroupAssistBody.Visibility = vis ? Visibility.Collapsed : Visibility.Visible;
        ChevAssist.Text = vis ? "˅" : "˄";
        if (!vis) AnimateEntrance(GroupAssistBody, 0, -6, 170);
    }

    private void TopMenu_Click(object sender, RoutedEventArgs e)
    {
        if (BtnTopMenu.ContextMenu != null)
        {
            BtnTopMenu.ContextMenu.PlacementTarget = BtnTopMenu;
            BtnTopMenu.ContextMenu.IsOpen = true;
        }
    }

    private void TopStatusBell_Click(object sender, RoutedEventArgs e)
    {
        SwitchPage(7);
        SwitchSettingsTab(7);
    }

    private void HeroMoreMenu_Click(object sender, RoutedEventArgs e)
    {
        if (BtnHeroMore.ContextMenu != null)
        {
            BtnHeroMore.ContextMenu.PlacementTarget = BtnHeroMore;
            BtnHeroMore.ContextMenu.IsOpen = true;
        }
    }

    private void HeroGridMore_Click(object sender, RoutedEventArgs e)
    {
        if (BtnHeroGridMore.ContextMenu != null)
        {
            BtnHeroGridMore.ContextMenu.PlacementTarget = BtnHeroGridMore;
            BtnHeroGridMore.ContextMenu.IsOpen = true;
        }
    }

    private void HeroCopyCode_Click(object sender, MouseButtonEventArgs e)
    {
        var dev = _heroDevice;
        if (dev != null && !dev.IsSelf)
        {
            string val = !string.IsNullOrWhiteSpace(dev.DeviceCode) ? dev.DeviceCode : dev.Address;
            if (!string.IsNullOrWhiteSpace(val))
            {
                try { System.Windows.Clipboard.SetText(val); } catch { }
                AppendLog($"已复制远程电脑标识：{val}");
            }
            return;
        }
        CopyInviteToClipboard();
    }

    private void HeroCopyCodeMenu_Click(object sender, RoutedEventArgs e) => HeroCopyCode_Click(sender, null!);

    private async void HeroConnectRemote_Click(object sender, RoutedEventArgs e)
    {
        var dev = _heroDevice;
        if (dev != null && !dev.IsSelf && dev.IsPc)
        {
            string savedPwd = "";
            if (!string.IsNullOrWhiteSpace(dev.DeviceCode) && _settings.Current.RememberedPasswords.TryGetValue(dev.DeviceCode, out var p1)) savedPwd = p1;
            else if (!string.IsNullOrWhiteSpace(dev.Address) && _settings.Current.RememberedPasswords.TryGetValue(dev.Address, out var p2)) savedPwd = p2;
            await StartDesktopStreamAsync(dev.Address, dev.DeviceCode, savedPwd);
        }
        else
        {
            SwitchPage(2);
        }
    }

    private void QuickGoAssist_Click(object sender, RoutedEventArgs e) => SwitchPage(2);

    private async void HeroPreview_Click(object sender, MouseButtonEventArgs e)
    {
        var dev = _heroDevice;
        if (dev != null && !dev.IsSelf && dev.IsPc)
        {
            string savedPwd = "";
            if (!string.IsNullOrWhiteSpace(dev.DeviceCode) && _settings.Current.RememberedPasswords.TryGetValue(dev.DeviceCode, out var p1)) savedPwd = p1;
            else if (!string.IsNullOrWhiteSpace(dev.Address) && _settings.Current.RememberedPasswords.TryGetValue(dev.Address, out var p2)) savedPwd = p2;
            await StartDesktopStreamAsync(dev.Address, dev.DeviceCode, savedPwd);
        }
        else
        {
            SwitchPage(2);
        }
    }

    private void SwitchPage(int idx)
    {
        bool changed = !_initializing && idx != _currentPage;
        _currentPage = idx;
        UIElement?[] pages = { PageHome, PageDevices, PageAssist, PageTransfer, PageVirtualDisplay, null, PageTerminal, PageSettings, PageScreenWall };
        for (int i = 0; i < pages.Length; i++)
        {
            if (pages[i] != null)
                pages[i]!.Visibility = i == idx ? Visibility.Visible : Visibility.Collapsed;
        }
        if (changed && idx >= 0 && idx < pages.Length && pages[idx] != null)
        {
            AnimateEntrance(pages[idx], 0, 14, 220);
        }

        HighlightRailButtons();
        RenderSidebarMyDevices();

        if (idx == 0 || idx == 1) _ = RefreshAllDevicesAsync();
        if (idx == 4 || idx == 7) RefreshDisplayUi();
        if (idx == 3) RefreshTransfersUi();
        if (idx == 8)
        {
            _ = RefreshScreenWallAsync();
        }
        else
        {
            StopAllPcScreenWallStreams();
        }
    }

    private void HighlightRailButtons()
    {
        var activeBg = (System.Windows.Media.Brush)Resources["SidebarActiveBrush"];
        var primaryFg = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"];

        void StyleNav(System.Windows.Controls.Button? btn, Border? bar, bool active)
        {
            if (btn != null)
            {
                btn.Background = active ? activeBg : System.Windows.Media.Brushes.Transparent;
                btn.Foreground = primaryFg;
                btn.FontWeight = active ? FontWeights.SemiBold : FontWeights.Normal;
            }
            if (bar != null) bar.Visibility = active ? Visibility.Visible : Visibility.Collapsed;
        }

        StyleNav(RailBtn1, AccentBarDevices, _currentPage == 1);
        StyleNav(RailBtn8, AccentBarScreenWall, _currentPage == 8);
        StyleNav(RailBtn2, AccentBarAssist, _currentPage == 2);
        StyleNav(RailBtn3, AccentBarTransfer, _currentPage == 3);
        StyleNav(RailBtn4, AccentBarVdd, _currentPage == 4);
        StyleNav(RailBtn7, AccentBarSettings, _currentPage == 7);
    }

    private void SwitchSettingsTab(int tabIdx)
    {
        int prev = _currentSettingsTab;
        bool changed = !_initializing && tabIdx != prev;
        _currentSettingsTab = tabIdx;
        UIElement[] panels = { SetPanel0, SetPanel1, SetPanel2, SetPanel3, SetPanel4, SetPanel5, SetPanel6, SetPanel7 };
        for (int i = 0; i < panels.Length; i++)
        {
            panels[i].Visibility = i == tabIdx ? Visibility.Visible : Visibility.Collapsed;
        }
        if (changed && tabIdx >= 0 && tabIdx < panels.Length)
        {
            AnimateEntrance(panels[tabIdx], tabIdx >= prev ? 18 : -18, 0, 190);
        }
        HighlightSettingsTabButtons();

        if (tabIdx == 1) RefreshDisplayUi();
        if (tabIdx == 3) _ = RefreshPairedCountAsync();
        if (tabIdx == 5) RefreshTunnelUi();
        if (tabIdx == 6) RenderPortForwardRulesUi();
    }

    private void HighlightSettingsTabButtons()
    {
        var accent = (System.Windows.Media.Brush)Resources["AccentBrush"];
        var activeFg = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"];
        var idleFg = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"];
        System.Windows.Controls.Button[] btns = { BtnSetTab0, BtnSetTab1, BtnSetTab2, BtnSetTab3, BtnSetTab4, BtnSetTab5, BtnSetTab6, BtnSetTab7 };
        for (int i = 0; i < btns.Length; i++)
        {
            bool active = i == _currentSettingsTab;
            btns[i].Foreground = active ? activeFg : idleFg;
            btns[i].BorderBrush = active ? accent : System.Windows.Media.Brushes.Transparent;
            btns[i].FontWeight = active ? FontWeights.SemiBold : FontWeights.Normal;
        }
    }

    private void NavRail_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && int.TryParse(b.Tag?.ToString(), out int idx))
            SwitchPage(idx);
    }

    private void SetTab_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && int.TryParse(b.Tag?.ToString(), out int idx))
            SwitchSettingsTab(idx);
    }

    private void QuickGoDevices_Click(object sender, RoutedEventArgs e) => SwitchPage(1);
    private void QuickGoScreenWall_Click(object sender, RoutedEventArgs e) => SwitchPage(8);
    private void QuickGoAssistQr_Click(object sender, RoutedEventArgs e) { SwitchPage(2); QrAssistCard.Visibility = Visibility.Visible; }
    private void QuickGoTransfer_Click(object sender, RoutedEventArgs e) => SwitchPage(3);
    private void QuickGoVdd_Click(object sender, RoutedEventArgs e) => SwitchPage(4);
    private void QuickGoVddBorder_Click(object sender, MouseButtonEventArgs e) => SwitchPage(4);
    private void QuickGoTerminal_Click(object sender, RoutedEventArgs e) => SwitchPage(6);
    private void QuickGoPortForward_Click(object sender, RoutedEventArgs e) { SwitchPage(7); SwitchSettingsTab(6); }
    private void QuickGoSettings_Click(object sender, RoutedEventArgs e) => SwitchPage(7);
    private void QuickGoSecurity_Click(object sender, RoutedEventArgs e) { SwitchPage(7); SwitchSettingsTab(3); }

    // ==================== LIVE STATUS & ULTRALINK v7 POLLING ====================

    private Task PollWanStatusAsync()
    {
        if (_pollingP2p) return Task.CompletedTask;
        _pollingP2p = true;
        try
        {
            Dispatcher.Invoke(() => { UpdateStatusPills(); RefreshTunnelUi(); });
        }
        catch { }
        finally { _pollingP2p = false; }
        return Task.CompletedTask;
    }

    private void UpdateStatusPills()
    {
        if (_sunshine.IsReady)
        {
            TopDotStatus.Fill = _dotGreen;
            string privTag = _isAdminCached ? "高权限" : "普通权限";
            BtnTopStatusBell.ToolTip = $"UltraLink v7 就绪 ({privTag}) · {_wan.StatusBadgeText} · 点击查看日志";
        }
        else if (_sunshine.IsRunning)
        {
            TopDotStatus.Fill = _dotAmber;
            BtnTopStatusBell.ToolTip = "串流内核初始化中...";
        }
        else
        {
            TopDotStatus.Fill = _dotRed;
            BtnTopStatusBell.ToolTip = "串流内核未运行";
        }

        LblSetEncoderBadge.Text = $"● {_sunshine.DetectedEncoderSummary}";
        TxtVddGpuEncoder.Text = $"硬件编码器：{_sunshine.DetectedEncoderSummary}";
        UpdateHomeP2pSummaryUi();
    }

    private void UpdateControlledHeroUi()
    {
        if (HeroControlledBanner == null) return;
        bool controlled = _sunshine.IsClientStreaming;
        HeroControlledBanner.Visibility = controlled ? Visibility.Visible : Visibility.Collapsed;

        if (controlled)
        {
            var elapsed = _sunshine.SessionStartedUtc.HasValue
                ? DateTime.UtcNow - _sunshine.SessionStartedUtc.Value
                : TimeSpan.Zero;
            if (elapsed < TimeSpan.Zero) elapsed = TimeSpan.Zero;
            string ts = elapsed.ToString(@"hh\:mm\:ss");
            LblControlledTimer.Text = ts;
            string client = string.IsNullOrWhiteSpace(_sunshine.ActiveClientLabel) ? "远程控制端" : _sunshine.ActiveClientLabel;

            LblControlledSub.Text = !string.IsNullOrEmpty(_cachedControlledVddLabel)
                ? $"当前设备 {client} 正在远控 · 虚拟屏 {_cachedControlledVddLabel}"
                : $"当前设备 {client} 正在控制此电脑";
        }
    }

    private void UpdateHomeP2pSummaryUi()
    {
        var dev = _heroDevice;
        if (LblHeroQuickCode != null)
        {
            if (dev != null && !dev.IsSelf)
            {
                if (!string.IsNullOrWhiteSpace(dev.DeviceCode))
                {
                    string c = dev.DeviceCode.Length == 9
                        ? $"{dev.DeviceCode[..3]} {dev.DeviceCode[3..6]} {dev.DeviceCode[6..9]}"
                        : dev.DeviceCode;
                    LblHeroQuickCode.Text = $"{AppI18n.T("识别码")} {c}";
                }
                else
                {
                    LblHeroQuickCode.Text = string.IsNullOrWhiteSpace(dev.Address) ? "—" : dev.Address;
                }
            }
            else
            {
                LblHeroQuickCode.Text = "—";
            }
        }
        if (LblHeroVpnTag != null)
        {
            if (dev != null && !dev.IsSelf)
            {
                LblHeroVpnTag.Text = !string.IsNullOrWhiteSpace(dev.Address) ? $" · {dev.Address}" : "";
            }
            else
            {
                LblHeroVpnTag.Text = "";
            }
        }
    }

    private void UpdateHomeFeatureCardsUi()
    {
        if (MenuHeroPrivacy != null)
        {
            MenuHeroPrivacy.Header = _settings.Current.PrivacyBlackScreen ? "🙈 关闭防窥黑屏（当前已开启）" : "🙈 开启防窥黑屏";
        }
        if (MenuHeroMute != null)
        {
            MenuHeroMute.Header = _hostMutedUi ? "🔊 恢复本机声音（当前已静音）" : "🔇 被控端静音";
        }
        if (LblHeroVddPill != null)
        {
            LblHeroVddPill.Text = _settings.Current.AutoCloseVirtualDisplayOnDisconnect ? "自动" : "手动";
        }
    }

    private void QuickTogglePrivacyMenu_Click(object sender, RoutedEventArgs e) => QuickTogglePrivacy_Click(sender, null!);
    private void QuickToggleMuteMenu_Click(object sender, RoutedEventArgs e) => QuickToggleMute_Click(sender, null!);

    private async void DisconnectAllRemote_Click(object sender, RoutedEventArgs e)
    {
        await _sunshine.ForceDisconnectAllAsync();
        UpdateControlledHeroUi();
        UpdateStatusPills();
        if (_settings.Current.AutoCloseVirtualDisplayOnDisconnect && SystemIntegrationService.IsRunningAsAdministrator())
        {
            await VirtualDisplayManager.DisableVirtualDisplaySilentAsync(AppendLog, restoreInternal: false);
            await _sunshine.RestartAsync();
        }
        RefreshDisplayUi();
    }

    private async void QuickTogglePrivacy_Click(object sender, MouseButtonEventArgs e)
    {
        bool on = !_settings.Current.PrivacyBlackScreen;
        _settings.Current.PrivacyBlackScreen = on;
        if (on) _settings.Current.DisplayMode = "virtual_only";
        else if (_settings.Current.DisplayMode == "virtual_only") _settings.Current.DisplayMode = "virtual_primary";
        CmbDisplayMode.SelectedIndex = on ? 2 : 1;
        SwPrivacyBlackScreen.IsChecked = on;
        _settings.Save();
        UpdateHomeFeatureCardsUi();
        await _sunshine.RestartAsync();
    }

    private void QuickToggleMute_Click(object sender, MouseButtonEventArgs e)
    {
        bool nextMute = !_hostMutedUi;
        if (SystemIntegrationService.SetHostSpeakerMute(nextMute))
        {
            _hostMutedUi = nextMute;
            UpdateHomeFeatureCardsUi();
            AppendLog(nextMute ? "[快捷控制] 已开启本机被控静音" : "[快捷控制] 已恢复本机声音");
        }
    }

    private void SwAutoCloseVdd_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        _settings.Current.AutoCloseVirtualDisplayOnDisconnect = SwAutoCloseVdd.IsChecked == true;
        _settings.Save();
        UpdateHomeFeatureCardsUi();
        AppendLog(_settings.Current.AutoCloseVirtualDisplayOnDisconnect
            ? "[自动虚拟屏] 已开启：手机连接自动创建，断开自动关闭"
            : "[自动虚拟屏] 已切回手动控制");
    }

    // ==================== DEVICES & HOME CONSOLE ====================

    private void RefreshAllDevices_Click(object sender, RoutedEventArgs e) => _ = RefreshAllDevicesAsync();

    private async Task RefreshAllDevicesAsync()
    {
        try
        {
            var lanTask = _discovery.ScanAsync(800);
            var pairedTask = _sunshine.GetPairedClientsAsync();
            await Task.WhenAll(lanTask, pairedTask);
            _lanHosts = lanTask.Result;
            _pairedClients = pairedTask.Result;
            Dispatcher.Invoke(RenderDevicesAndHomeUi);
        }
        catch { }
    }

    private List<DeviceCardModel> BuildUnifiedDeviceList()
    {
        var list = new List<DeviceCardModel>();
        var localIps = CollectLocalHostAddresses();
        string primaryIp = LanDiscoveryService.GetActiveLanIPv4Addresses().FirstOrDefault() ?? "127.0.0.1";

        // 1. Self PC (shown in All Devices management, strictly excluded from PageHome & Screen Wall)
        list.Add(new DeviceCardModel
        {
            Id = "self",
            Name = _settings.Current.EffectiveDeviceName,
            Remark = "当前本机",
            OsType = "Windows",
            Version = $"v{AppSettings.AppVersionString}",
            Address = primaryIp,
            DeviceCode = _settings.Current.DeviceId,
            IsOnline = _sunshine.IsReady || _sunshine.IsRunning,
            IsSelf = true,
            LastSeenUtc = DateTime.UtcNow
        });

        // 2. Other discovered LAN PCs (strictly excluding this local PC)
        foreach (var h in _lanHosts.Where(x => !x.IsSelf && !IsLocalMachineTarget(x.LanIp, x.DeviceId, localIps)))
        {
            if (list.Any(x => !string.IsNullOrEmpty(h.DeviceId) && x.DeviceCode == h.DeviceId)) continue;
            list.Add(new DeviceCardModel
            {
                Id = "lan_" + (string.IsNullOrEmpty(h.DeviceId) ? h.LanIp : h.DeviceId),
                Name = string.IsNullOrWhiteSpace(h.HostName) ? h.LanIp : h.HostName,
                OsType = "Windows",
                Version = "局域网",
                Address = h.LanIp,
                DeviceCode = h.DeviceId,
                IsOnline = true,
                LastSeenUtc = DateTime.UtcNow
            });
        }

        // 2b. Manually added other PCs from Screen Wall hosts (excluding local PC)
        foreach (var sw in _settings.Current.ScreenWallHosts)
        {
            if (sw == null || string.IsNullOrWhiteSpace(sw.Host)) continue;
            if (IsLocalMachineTarget(sw.Host, sw.DeviceId, localIps)) continue;
            if (list.Any(x => string.Equals(x.Address, sw.Host, StringComparison.OrdinalIgnoreCase)
                              || (!string.IsNullOrEmpty(sw.DeviceId) && x.DeviceCode == sw.DeviceId))) continue;
            list.Add(new DeviceCardModel
            {
                Id = "wall_" + sw.Host,
                Name = string.IsNullOrWhiteSpace(sw.Name) ? sw.Host : sw.Name,
                OsType = "Windows",
                Version = "已添加",
                Address = sw.Host,
                DeviceCode = sw.DeviceId ?? "",
                IsOnline = false,
                LastSeenUtc = DateTime.UtcNow.AddMinutes(-10)
            });
        }

        // 3. Persisted KnownDevices (paired/connected phones, tablets & previously connected remote PCs)
        bool activeStreaming = _sunshine.IsClientStreaming;
        string activeCid = _sunshine.ActiveClientId ?? "";
        string activeCname = _sunshine.ActiveClientName ?? "";

        var usedUuids = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var kd in _settings.Current.KnownDevices)
        {
            if (kd == null || string.IsNullOrWhiteSpace(kd.Name)) continue;
            bool kdIsPc = (kd.OsType ?? "").Contains("Win", StringComparison.OrdinalIgnoreCase)
                          || (kd.OsType ?? "").Contains("PC", StringComparison.OrdinalIgnoreCase)
                          || (kd.OsType ?? "").Contains("Mac", StringComparison.OrdinalIgnoreCase)
                          || (kd.OsType ?? "").Contains("Linux", StringComparison.OrdinalIgnoreCase);
            if (kdIsPc && IsLocalMachineTarget(kd.LastIp, kd.DeviceCode, localIps)) continue;
            if (!string.IsNullOrEmpty(kd.DeviceCode) && list.Any(x => x.DeviceCode == kd.DeviceCode)) continue;
            if (kdIsPc && !string.IsNullOrEmpty(kd.LastIp) && list.Any(x => x.IsPc && string.Equals(x.Address, kd.LastIp, StringComparison.OrdinalIgnoreCase))) continue;
            if (!string.IsNullOrEmpty(kd.SunshineCertUuid)) usedUuids.Add(kd.SunshineCertUuid);

            bool streamingMatch = activeStreaming && (
                (!string.IsNullOrEmpty(activeCid) && string.Equals(kd.Id, activeCid, StringComparison.OrdinalIgnoreCase))
                || (!string.IsNullOrEmpty(activeCname) && string.Equals(kd.Name, activeCname, StringComparison.OrdinalIgnoreCase)));
            bool recentlyActive = (DateTime.UtcNow - kd.LastSeenUtc) < TimeSpan.FromMinutes(3);

            list.Add(new DeviceCardModel
            {
                Id = kd.Id,
                Name = kd.Name,
                Remark = kd.Remark,
                OsType = string.IsNullOrWhiteSpace(kd.OsType) ? "Android" : kd.OsType,
                Version = string.IsNullOrWhiteSpace(kd.ClientVersion)
                    ? $"v{AppSettings.AppVersionString}"
                    : (kd.ClientVersion.StartsWith('v') ? kd.ClientVersion : "v" + kd.ClientVersion),
                Address = kd.LastIp,
                DeviceCode = kd.DeviceCode,
                SunshineCertUuid = kd.SunshineCertUuid,
                IsOnline = streamingMatch || recentlyActive,
                IsStreamingNow = streamingMatch,
                LastSeenUtc = streamingMatch ? DateTime.UtcNow : kd.LastSeenUtc
            });
        }

        // 4. Any paired clients not yet in KnownDevices
        foreach (var pc in _pairedClients)
        {
            if (usedUuids.Contains(pc.Uuid)) continue;
            if (list.Any(x => string.Equals(x.Id, pc.Uuid, StringComparison.OrdinalIgnoreCase))) continue;
            string cleanName = pc.Name.StartsWith("MoonShine-", StringComparison.OrdinalIgnoreCase)
                ? pc.Name["MoonShine-".Length..]
                : pc.Name;
            if (cleanName.Equals("SelfTest", StringComparison.OrdinalIgnoreCase)
                || cleanName.Equals("JavaMtls", StringComparison.OrdinalIgnoreCase)) continue;
            if (list.Any(x => string.Equals(x.Name, cleanName, StringComparison.OrdinalIgnoreCase))) continue;

            list.Add(new DeviceCardModel
            {
                Id = "sun_" + pc.Uuid,
                Name = cleanName,
                OsType = cleanName.Contains("PC", StringComparison.OrdinalIgnoreCase) ? "Windows" : "Android",
                Version = "已配对",
                SunshineCertUuid = pc.Uuid,
                IsOnline = false,
                LastSeenUtc = DateTime.UtcNow.AddMinutes(-30)
            });
        }

        return list;
    }

    private void RenderDevicesAndHomeUi()
    {
        var all = BuildUnifiedDeviceList();
        int total = all.Count;
        int online = all.Count(d => d.IsOnline);
        int pcs = all.Count(d => d.IsPc);
        int mobiles = total - pcs;

        // KPI Updates
        KpiAllDevices.Text = total.ToString();
        KpiAllDevicesSub.Text = AppI18n.ActiveLang switch
        {
            AppI18n.LangEn => $"{pcs} PCs · {mobiles} Phones",
            AppI18n.LangZhTw => $"{pcs} 台電腦 · {mobiles} 台手機",
            AppI18n.LangJa => $"PC {pcs}台 · モバイル {mobiles}台",
            _ => $"{pcs} 台电脑 · {mobiles} 台手机"
        };
        KpiOnlineDevices.Text = online.ToString();
        KpiPcDevices.Text = pcs.ToString();
        KpiMobileDevices.Text = mobiles.ToString();

        // PageHome & Sidebar「我的设备」ONLY show OTHER PCs (strictly excluding this local PC!)
        var remotePcList = all.Where(d => d.IsPc && !d.IsSelf).ToList();
        _heroDevice = (_heroDevice != null ? remotePcList.FirstOrDefault(d => d.Id == _heroDevice.Id) : null)
                      ?? remotePcList.FirstOrDefault();
        RenderSidebarMyDevices(remotePcList);
        RenderSelectedDeviceHero();

        // Device Management filtered list
        string q = (TxtDevSearch.Text ?? "").Trim();
        var filtered = all.Where(d =>
        {
            if (_deviceFilter == "pc" && !d.IsPc) return false;
            if (_deviceFilter == "mobile" && d.IsPc) return false;
            if (!string.IsNullOrEmpty(q)
                && !d.Name.Contains(q, StringComparison.OrdinalIgnoreCase)
                && !d.Remark.Contains(q, StringComparison.OrdinalIgnoreCase)
                && !d.Address.Contains(q, StringComparison.OrdinalIgnoreCase))
                return false;
            return true;
        }).ToList();

        // Always refresh _selectedDevice from fresh `all` list so online status & LastSeenUtc never go stale!
        _selectedDevice = (_selectedDevice != null ? all.FirstOrDefault(d => d.Id == _selectedDevice.Id) : null)
                          ?? all.FirstOrDefault();

        DeviceCardsWrap.Children.Clear();
        foreach (var dev in filtered)
        {
            DeviceCardsWrap.Children.Add(BuildDeviceCardElement(dev, width: 242));
        }

        HighlightFilterPills();
        RenderDeviceDetailDrawer();
    }

    private void RenderSidebarMyDevices(List<DeviceCardModel>? remotePcs = null)
    {
        if (SidebarMyDevicesPanel == null) return;
        remotePcs ??= BuildUnifiedDeviceList().Where(d => d.IsPc && !d.IsSelf).ToList();
        _heroDevice = (_heroDevice != null ? remotePcs.FirstOrDefault(d => d.Id == _heroDevice.Id) : null)
                      ?? remotePcs.FirstOrDefault();

        SidebarMyDevicesPanel.Children.Clear();
        var activeBg = (System.Windows.Media.Brush)Resources["SidebarActiveBrush"];
        var accent = (System.Windows.Media.Brush)Resources["AccentBrush"];
        var textPrimary = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"];
        var textSecondary = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"];
        var onlineIconBrush = new SolidColorBrush(System.Windows.Media.Color.FromRgb(22, 119, 255));
        var offlineIconBrush = new SolidColorBrush(System.Windows.Media.Color.FromRgb(168, 178, 193));

        // When no other PC is connected/discovered, show a clean "其他电脑" nav item leading to empty PageHome
        if (remotePcs.Count == 0)
        {
            bool isSelected = _currentPage == 0;
            var wrapper = new Grid { Margin = new Thickness(0, 1.5, 0, 1.5) };
            if (isSelected)
            {
                wrapper.Children.Add(new Border
                {
                    Width = 3, Height = 18, CornerRadius = new CornerRadius(1.5), Background = accent,
                    HorizontalAlignment = System.Windows.HorizontalAlignment.Left, VerticalAlignment = VerticalAlignment.Center,
                    Margin = new Thickness(-10, 0, 0, 0)
                });
            }
            var row = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            row.Children.Add(new Border
            {
                Width = 15, Height = 15, CornerRadius = new CornerRadius(3), Background = offlineIconBrush, Margin = new Thickness(0, 0, 10, 0),
                Child = new System.Windows.Shapes.Path
                {
                    Data = Geometry.Parse("M3,3 L7,3 L7,7 L3,7 Z M9,3 L13,3 L13,7 L9,7 Z M3,9 L7,9 L7,13 L3,13 Z M9,9 L13,9 L13,13 L9,13 Z"),
                    Fill = System.Windows.Media.Brushes.White, Width = 9, Height = 9, Stretch = Stretch.Uniform,
                    HorizontalAlignment = System.Windows.HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center
                }
            });
            row.Children.Add(new TextBlock
            {
                Text = AppI18n.T("其他电脑"),
                FontSize = 13,
                FontWeight = isSelected ? FontWeights.SemiBold : FontWeights.Normal,
                Foreground = isSelected ? textPrimary : textSecondary,
                VerticalAlignment = VerticalAlignment.Center
            });
            var btn = new System.Windows.Controls.Button
            {
                Style = (Style)FindResource("UuNavBtn"),
                Background = isSelected ? activeBg : System.Windows.Media.Brushes.Transparent,
                Content = row
            };
            btn.Click += (_, _) => { SwitchPage(0); RenderSelectedDeviceHero(); };
            wrapper.Children.Add(btn);
            SidebarMyDevicesPanel.Children.Add(wrapper);
            return;
        }

        foreach (var pc in remotePcs)
        {
            bool isSelected = _currentPage == 0 && _heroDevice != null && _heroDevice.Id == pc.Id;
            var wrapper = new Grid { Margin = new Thickness(0, 1.5, 0, 1.5) };

            if (isSelected)
            {
                wrapper.Children.Add(new Border
                {
                    Width = 3,
                    Height = 18,
                    CornerRadius = new CornerRadius(1.5),
                    Background = accent,
                    HorizontalAlignment = System.Windows.HorizontalAlignment.Left,
                    VerticalAlignment = VerticalAlignment.Center,
                    Margin = new Thickness(-10, 0, 0, 0)
                });
            }

            var row = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            var winBadge = new Border
            {
                Width = 15,
                Height = 15,
                CornerRadius = new CornerRadius(3),
                Background = pc.IsOnline ? onlineIconBrush : offlineIconBrush,
                Margin = new Thickness(0, 0, 10, 0),
                Child = new System.Windows.Shapes.Path
                {
                    Data = Geometry.Parse("M3,3 L7,3 L7,7 L3,7 Z M9,3 L13,3 L13,7 L9,7 Z M3,9 L7,9 L7,13 L3,13 Z M9,9 L13,9 L13,13 L9,13 Z"),
                    Fill = System.Windows.Media.Brushes.White,
                    Width = 9,
                    Height = 9,
                    Stretch = Stretch.Uniform,
                    HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center
                }
            };
            row.Children.Add(winBadge);
            row.Children.Add(new TextBlock
            {
                Text = pc.Name,
                FontSize = 13,
                FontWeight = isSelected ? FontWeights.SemiBold : FontWeights.Normal,
                Foreground = textPrimary,
                TextTrimming = TextTrimming.CharacterEllipsis,
                MaxWidth = 130,
                VerticalAlignment = VerticalAlignment.Center
            });

            var btn = new System.Windows.Controls.Button
            {
                Style = (Style)FindResource("UuNavBtn"),
                Background = isSelected ? activeBg : System.Windows.Media.Brushes.Transparent,
                Content = row
            };
            var captured = pc;
            btn.Click += (_, _) =>
            {
                _heroDevice = captured;
                SwitchPage(0);
                RenderSelectedDeviceHero();
            };
            wrapper.Children.Add(btn);
            SidebarMyDevicesPanel.Children.Add(wrapper);
        }
    }

    private void RenderSelectedDeviceHero()
    {
        var dev = _heroDevice;
        bool hasRemotePc = dev != null && !dev.IsSelf && dev.IsPc;
        if (HomeEmptyRemoteState != null)
            HomeEmptyRemoteState.Visibility = hasRemotePc ? Visibility.Collapsed : Visibility.Visible;
        if (HomeRemoteDevicePanel != null)
            HomeRemoteDevicePanel.Visibility = hasRemotePc ? Visibility.Visible : Visibility.Collapsed;
        if (!hasRemotePc || dev == null || LblHeroDeviceName == null) return;

        LblHeroDeviceName.Text = dev.Name;
        if (dev.IsOnline)
        {
            BadgeHeroStatus.Background = new SolidColorBrush(System.Windows.Media.Color.FromRgb(232, 255, 234));
            LblHeroStatus.Text = AppI18n.T("在线");
            LblHeroStatus.Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(0, 180, 42));
        }
        else
        {
            BadgeHeroStatus.Background = new SolidColorBrush(System.Windows.Media.Color.FromRgb(236, 239, 243));
            LblHeroStatus.Text = AppI18n.T("离线");
            LblHeroStatus.Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(134, 144, 156));
        }

        // Never leak local PC's custom wallpaper onto another PC's card
        if (HeroPreviewImage != null) HeroPreviewImage.Source = null;
        if (HeroDefaultWatermark != null) HeroDefaultWatermark.Visibility = Visibility.Visible;
        if (BtnPickCover != null) BtnPickCover.Visibility = Visibility.Collapsed;
        if (BtnResetCover != null) BtnResetCover.Visibility = Visibility.Collapsed;

        BtnHeroEnterDesktop.Visibility = Visibility.Visible;
        string addrInfo = !string.IsNullOrWhiteSpace(dev.Address) ? dev.Address : dev.DeviceCode;
        LblHeroPreviewHint.Text = string.IsNullOrEmpty(dev.Remark)
            ? $"{addrInfo} · {AppI18n.T("点击封面进入 120Hz 远控")}"
            : $"{addrInfo} · {dev.Remark}";
        UpdateHomeP2pSummaryUi();
    }

    private void RenderQuickLaunchUi()
    {
        if (QuickLaunchEmptyState == null || QuickLaunchWrapPanel == null) return;
        var apps = _settings.Current.QuickLaunchApps;
        if (apps.Count == 0)
        {
            QuickLaunchEmptyState.Visibility = Visibility.Visible;
            QuickLaunchWrapPanel.Visibility = Visibility.Collapsed;
            return;
        }

        QuickLaunchEmptyState.Visibility = Visibility.Collapsed;
        QuickLaunchWrapPanel.Visibility = Visibility.Visible;
        QuickLaunchWrapPanel.Children.Clear();

        var cardBg = (System.Windows.Media.Brush)Resources["BgSubCardBrush"];
        var border = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"];
        var textPrimary = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"];
        var textSub = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"];

        foreach (var app in apps.ToList())
        {
            var tile = new Border
            {
                Width = 96,
                Height = 96,
                Background = cardBg,
                BorderBrush = border,
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(10),
                Margin = new Thickness(0, 0, 12, 12),
                Padding = new Thickness(8),
                Cursor = System.Windows.Input.Cursors.Hand,
                ToolTip = $"{app.Name}\n左键启动 · 右键移除"
            };
            var sp = new StackPanel { VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = System.Windows.HorizontalAlignment.Center };
            sp.Children.Add(new Border
            {
                Width = 38, Height = 38, CornerRadius = new CornerRadius(10),
                Background = (System.Windows.Media.Brush)Resources["AccentSoftBrush"],
                HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                Child = new TextBlock
                {
                    Text = string.IsNullOrWhiteSpace(app.IconEmoji) ? "🚀" : app.IconEmoji,
                    FontSize = 18,
                    HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center
                }
            });
            sp.Children.Add(new TextBlock
            {
                Text = app.Name,
                FontSize = 11.5,
                Foreground = textPrimary,
                TextTrimming = TextTrimming.CharacterEllipsis,
                MaxWidth = 80,
                HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                Margin = new Thickness(0, 8, 0, 0)
            });
            tile.Child = sp;

            var captured = app;
            tile.MouseLeftButtonUp += (_, _) =>
            {
                try
                {
                    Process.Start(new ProcessStartInfo { FileName = captured.ExePath, Arguments = captured.Args ?? "", UseShellExecute = true });
                    AppendLog($"[快速启动] 已启动 {captured.Name}");
                }
                catch (Exception ex)
                {
                    System.Windows.MessageBox.Show($"启动 {captured.Name} 失败：{ex.Message}", "快速启动", MessageBoxButton.OK, MessageBoxImage.Warning);
                }
            };
            var ctx = new ContextMenu();
            var delItem = new MenuItem { Header = $"移除「{captured.Name}」" };
            delItem.Click += (_, _) =>
            {
                _settings.Current.QuickLaunchApps.RemoveAll(x => x.Id == captured.Id);
                _settings.Save();
                RenderQuickLaunchUi();
            };
            ctx.Items.Add(delItem);
            tile.ContextMenu = ctx;
            QuickLaunchWrapPanel.Children.Add(tile);
        }

        // Trailing compact "+ 添加" tile
        var addTile = new Border
        {
            Width = 96,
            Height = 96,
            Background = System.Windows.Media.Brushes.Transparent,
            BorderBrush = border,
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(10),
            Margin = new Thickness(0, 0, 12, 12),
            Cursor = System.Windows.Input.Cursors.Hand
        };
        var addSp = new StackPanel { VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = System.Windows.HorizontalAlignment.Center };
        addSp.Children.Add(new TextBlock { Text = "+", FontSize = 22, Foreground = textSub, HorizontalAlignment = System.Windows.HorizontalAlignment.Center });
        addSp.Children.Add(new TextBlock { Text = "添加", FontSize = 11.5, Foreground = textSub, HorizontalAlignment = System.Windows.HorizontalAlignment.Center, Margin = new Thickness(0, 4, 0, 0) });
        addTile.Child = addSp;
        addTile.MouseLeftButtonUp += AddQuickLaunchApp_Click;
        QuickLaunchWrapPanel.Children.Add(addTile);
    }

    private void AddQuickLaunchApp_Click(object sender, MouseButtonEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "选择要添加到快速启动的程序或快捷方式",
            Filter = "应用程序与快捷方式 (*.exe;*.lnk;*.bat;*.url)|*.exe;*.lnk;*.bat;*.url|所有文件 (*.*)|*.*"
        };
        if (dlg.ShowDialog() == true && !string.IsNullOrWhiteSpace(dlg.FileName))
        {
            string name = Path.GetFileNameWithoutExtension(dlg.FileName);
            _settings.Current.QuickLaunchApps.Add(new QuickLaunchAppItem
            {
                Name = string.IsNullOrWhiteSpace(name) ? "应用" : name,
                ExePath = dlg.FileName,
                IconEmoji = "🚀"
            });
            _settings.Save();
            RenderQuickLaunchUi();
        }
    }

    private Border BuildDeviceCardElement(DeviceCardModel dev, double width)
    {
        bool isSelected = _selectedDevice != null && _selectedDevice.Id == dev.Id;
        var card = new Border
        {
            Width = width,
            Background = (System.Windows.Media.Brush)Resources["BgCardBrush"],
            BorderBrush = (System.Windows.Media.Brush)Resources[isSelected ? "AccentBrush" : "BorderSubtleBrush"],
            BorderThickness = new Thickness(isSelected ? 1.8 : 1),
            CornerRadius = new CornerRadius(14),
            Padding = new Thickness(14),
            Margin = new Thickness(0, 0, 10, 10),
            Cursor = System.Windows.Input.Cursors.Hand
        };

        var sp = new StackPanel();
        var topRow = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal };
        topRow.Children.Add(new Border
        {
            Width = 36, Height = 36, CornerRadius = new CornerRadius(10),
            Background = (System.Windows.Media.Brush)Resources["AccentSoftBrush"],
            Child = new TextBlock
            {
                Text = dev.IsPc ? "🖥" : "📱", FontSize = 17,
                HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center
            }
        });

        var titleCol = new StackPanel { Margin = new Thickness(10, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
        titleCol.Children.Add(new TextBlock
        {
            Text = dev.Name, FontSize = 13.5, FontWeight = FontWeights.Bold,
            Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"],
            TextTrimming = TextTrimming.CharacterEllipsis, MaxWidth = width - 85
        });
        string cardStatus = dev.IsStreamingNow ? "● 远控中" : (dev.IsOnline ? "● 在线" : "○ 离线");
        titleCol.Children.Add(new TextBlock
        {
            Text = $"{cardStatus}  ·  {(dev.IsSelf ? "本机" : (dev.IsPc ? "电脑" : "手机"))}",
            FontSize = 11.5,
            Foreground = dev.IsOnline
                ? (System.Windows.Media.Brush)Resources["AccentSoftTextBrush"]
                : (System.Windows.Media.Brush)Resources["TextSecondaryBrush"]
        });
        topRow.Children.Add(titleCol);
        sp.Children.Add(topRow);

        var tagRow = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, Margin = new Thickness(0, 10, 0, 0) };
        tagRow.Children.Add(MakeChip(dev.OsType));
        tagRow.Children.Add(MakeChip(dev.Version));
        if (!string.IsNullOrEmpty(dev.Address)) tagRow.Children.Add(MakeChip(dev.Address));
        sp.Children.Add(tagRow);

        sp.Children.Add(new TextBlock
        {
            Text = string.IsNullOrEmpty(dev.Remark) ? (dev.IsSelf ? "当前正在使用本机作为串流节点" : "点击查看详情、传输或发起远控") : $"备注：{dev.Remark}",
            FontSize = 11.5,
            Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
            Margin = new Thickness(0, 8, 0, 0),
            TextTrimming = TextTrimming.CharacterEllipsis
        });

        card.Child = sp;
        card.MouseLeftButtonUp += (_, _) =>
        {
            _selectedDevice = dev;
            RenderDevicesAndHomeUi();
        };
        return card;
    }

    private Border MakeChip(string text) => new()
    {
        Background = (System.Windows.Media.Brush)Resources["BgSubCardBrush"],
        CornerRadius = new CornerRadius(6),
        Padding = new Thickness(7, 2, 7, 2),
        Margin = new Thickness(0, 0, 5, 0),
        Child = new TextBlock
        {
            Text = text, FontSize = 10.5,
            Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"]
        }
    };

    private void RenderDeviceDetailDrawer()
    {
        var d = _selectedDevice;
        if (d == null) return;
        LblDetailIcon.Text = d.IsPc ? "🖥" : "📱";
        LblDetailName.Text = d.Name;
        string detailStatus = d.IsStreamingNow ? "● 远控中" : (d.IsOnline ? "● 在线" : "○ 离线");
        LblDetailBadges.Text = $"{detailStatus}  ·  {(d.IsSelf ? "当前本机" : (d.IsPc ? "电脑端" : "移动端"))}";
        LblDetailRemarkVal.Text = string.IsNullOrEmpty(d.Remark) ? "未设置" : d.Remark;
        LblDetailOsVal.Text = d.OsType;
        LblDetailVerVal.Text = d.Version;
        LblDetailAddrVal.Text = !string.IsNullOrEmpty(d.DeviceCode) ? $"{d.DeviceCode} ({d.Address})" : (string.IsNullOrEmpty(d.Address) ? "本地配对记录" : d.Address);
        var ago = DateTime.UtcNow - d.LastSeenUtc;
        LblDetailSeenVal.Text = ago.TotalMinutes < 2 ? "刚刚活跃"
            : ago.TotalHours < 1 ? $"{(int)ago.TotalMinutes} 分钟前"
            : ago.TotalDays < 1 ? $"{(int)ago.TotalHours} 小时前"
            : d.LastSeenUtc.ToLocalTime().ToString("MM-dd HH:mm");

        BtnDetailRemote.Content = d.IsSelf ? "📱 显示扫码" : (d.IsPc ? "⚡ 发起远控" : "📱 扫码重连");
        BtnDetailRemove.IsEnabled = !d.IsSelf;
    }

    private void DevFilter_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string f)
        {
            _deviceFilter = f;
            RenderDevicesAndHomeUi();
        }
    }

    private void TxtDevSearch_TextChanged(object sender, TextChangedEventArgs e) => RenderDevicesAndHomeUi();

    private async void DetailRemote_Click(object sender, RoutedEventArgs e)
    {
        if (_selectedDevice == null) return;
        if (_selectedDevice.IsSelf || !_selectedDevice.IsPc)
        {
            SwitchPage(2);
            QrAssistCard.Visibility = Visibility.Visible;
            return;
        }
        await StartDesktopStreamAsync(_selectedDevice.Address, _selectedDevice.DeviceCode, "");
    }

    private void DetailTransfer_Click(object sender, RoutedEventArgs e) => SwitchPage(3);

    private void DetailRemark_Click(object sender, RoutedEventArgs e)
    {
        if (_selectedDevice == null || _selectedDevice.IsSelf)
        {
            SwitchPage(7);
            SwitchSettingsTab(0);
            return;
        }
        string? newRemark = PromptTextDialog("修改设备备注", $"为「{_selectedDevice.Name}」设置备注名：", _selectedDevice.Remark);
        if (newRemark == null) return;
        _selectedDevice.Remark = newRemark.Trim();
        var rec = _settings.Current.KnownDevices.FirstOrDefault(x => x.Id == _selectedDevice.Id);
        if (rec != null)
        {
            rec.Remark = _selectedDevice.Remark;
            _settings.Save();
        }
        RenderDevicesAndHomeUi();
    }

    private async void DetailRemove_Click(object sender, RoutedEventArgs e)
    {
        if (_selectedDevice == null || _selectedDevice.IsSelf) return;
        var res = System.Windows.MessageBox.Show(
            $"确定移除并解绑设备「{_selectedDevice.Name}」吗？\n如已配对 Sunshine 证书也将同步撤销，下次连接会自动重新安全配对。",
            "解绑设备", MessageBoxButton.YesNo, MessageBoxImage.Question);
        if (res != MessageBoxResult.Yes) return;

        if (!string.IsNullOrEmpty(_selectedDevice.SunshineCertUuid))
        {
            await _sunshine.UnpairClientAsync(_selectedDevice.SunshineCertUuid);
        }
        if (_selectedDevice.Id.StartsWith("wall_", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrEmpty(_selectedDevice.Address))
        {
            _settings.Current.ScreenWallHosts.RemoveAll(x => string.Equals(x.Host, _selectedDevice.Address, StringComparison.OrdinalIgnoreCase));
            _settings.Save();
        }
        _settings.RemoveKnownDevice(_selectedDevice.Id);
        _selectedDevice = null;
        await RefreshAllDevicesAsync();
    }

    private async void UnpairAllClients_Click(object sender, RoutedEventArgs e)
    {
        var res = System.Windows.MessageBox.Show(
            "确定清空所有 Sunshine 已配对客户端证书吗？\n清空后可彻底解决历史证书冲突，所有手机/电脑下次点连接会自动无感重新配对。",
            "清空全部已配对设备", MessageBoxButton.YesNo, MessageBoxImage.Warning);
        if (res != MessageBoxResult.Yes) return;

        await _sunshine.UnpairAllClientsAsync();
        _settings.Current.KnownDevices.Clear();
        _settings.Save();
        await RefreshAllDevicesAsync();
        await RefreshPairedCountAsync();
        System.Windows.MessageBox.Show("已清空所有历史配对证书！现在用手机直接点击连接即可重新秒连。", "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
    }

    // ==================== VIRTUAL DISPLAY ====================

    private void RefreshDisplayUi()
    {
        try
        {
            var st = VirtualDisplayManager.InspectStatus();
            TxtVddDetailStatus.Text = st.StatusSummary;
            _cachedControlledVddLabel = st.HasActiveMttVdd ? $"{st.ActiveVirtualDisplayName} ({st.ActiveVirtualMode})" : "";

            if (st.HasActiveVirtualDisplay)
            {
                LblSetVddBadge.Text = $"● 已开启 ({st.ActiveVirtualMode})";
            }
            else if (st.DriverNodeInstalled)
            {
                LblSetVddBadge.Text = "○ 待机中 (连接自动开启)";
            }
            else
            {
                LblSetVddBadge.Text = "○ 未安装";
            }

            DisplayOutputsPanel.Children.Clear();
            foreach (var o in st.AllOutputs)
            {
                var card = new Border
                {
                    Background = (System.Windows.Media.Brush)Resources["BgSubCardBrush"],
                    BorderBrush = (System.Windows.Media.Brush)Resources[o.IsVirtual ? "AccentBrush" : "BorderSubtleBrush"],
                    BorderThickness = new Thickness(1),
                    CornerRadius = new CornerRadius(10),
                    Padding = new Thickness(14, 10, 14, 10),
                    Margin = new Thickness(0, 0, 0, 8)
                };
                var sp = new StackPanel();
                sp.Children.Add(new TextBlock
                {
                    Text = $"{o.DeviceName}  ·  {o.AdapterName}" + (o.IsMttVdd ? "  [MttVDD 虚拟屏]" : (o.IsVirtual ? "  [虚拟屏]" : "  [物理屏]")) + (o.IsPrimary ? "  [主屏]" : ""),
                    Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"],
                    FontWeight = FontWeights.SemiBold,
                    FontSize = 13
                });
                sp.Children.Add(new TextBlock
                {
                    Text = o.IsAttached
                        ? $"当前模式：{o.Width}×{o.Height} @ {o.RefreshRate}Hz   |   2K 120Hz 支持：{(o.Supports2k120 ? "✅ 已就绪" : "⚪ 未列出")}"
                        : "状态：未附加到桌面",
                    Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                    FontSize = 12,
                    Margin = new Thickness(0, 3, 0, 0)
                });
                card.Child = sp;
                DisplayOutputsPanel.Children.Add(card);
            }
        }
        catch (Exception ex)
        {
            AppendLog("刷新虚拟显示器状态异常: " + ex.Message);
        }
    }

    private async void QuickSetupVdd_Click(object sender, RoutedEventArgs e)
    {
        BtnVddSetup.IsEnabled = false;
        try
        {
            bool ok;
            if (SystemIntegrationService.IsRunningAsAdministrator())
            {
                AppendLog("正在配置并启用 2K 120Hz / 手机满屏虚拟显示器...");
                ok = await Task.Run(() => VirtualDisplayManager.RunElevatedSetup(_extractor.VddDir, AppendLog) == 0);
            }
            else
            {
                AppendLog("正在请求管理员权限以创建/启用 2K 120Hz 虚拟显示器...");
                ok = await VirtualDisplayManager.LaunchElevatedActionAsync($"--vdd-setup \"{_extractor.VddDir}\"", AppendLog);
            }
            await Task.Delay(1000);
            RefreshDisplayUi();
            var st = VirtualDisplayManager.InspectStatus();
            if (st.HasActiveVirtualDisplay)
            {
                _settings.Current.UseVirtualDisplay = true;
                // Keep saved GUID if we already have one; SunshineHostManager will cleanly bind on single reload
                if (_settings.Current.DisplayMode == "physical")
                {
                    _settings.Current.DisplayMode = "virtual_active";
                    CmbDisplayMode.SelectedIndex = 0;
                }
                _settings.Save();
                await _sunshine.RestartAsync();
                RefreshDisplayUi();
                System.Windows.MessageBox.Show(
                    $"虚拟显示器已激活并绑定成功！\n输出端口：{st.ActiveVirtualDisplayName}\n当前分辨率：{st.ActiveVirtualMode}\n\n现在手机直接点击秒连即可享受 2K 120Hz / 手机满屏！",
                    "虚拟屏就绪", MessageBoxButton.OK, MessageBoxImage.Information);
            }
            else if (ok)
            {
                System.Windows.MessageBox.Show("虚拟屏驱动与 2K 120Hz 配置已写入，若未立即出现请在 Windows 显示设置中确认。", "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
            }
        }
        catch (Exception ex)
        {
            AppendLog("配置虚拟屏失败或被取消: " + ex.Message);
            System.Windows.MessageBox.Show("配置虚拟显示器失败或已取消：\n" + ex.Message, "提示", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
        finally
        {
            BtnVddSetup.IsEnabled = true;
            RefreshDisplayUi();
        }
    }

    private void ApplyVddMode_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button b || b.Tag is not string modeStr) return;
        var parts = modeStr.Split('x');
        if (parts.Length != 3 || !int.TryParse(parts[0], out int w) || !int.TryParse(parts[1], out int h) || !int.TryParse(parts[2], out int hz)) return;

        var st = VirtualDisplayManager.InspectStatus();
        if (!st.HasActiveVirtualDisplay || string.IsNullOrEmpty(st.ActiveVirtualDisplayName))
        {
            System.Windows.MessageBox.Show("请先点击「一键创建 / 启用 2K 120Hz 虚拟屏」激活虚拟显示器。", "提示", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }
        bool ok = VirtualDisplayManager.ApplyDisplayMode(st.ActiveVirtualDisplayName, w, h, hz);
        if (!ok)
        {
            _ = Task.Run(async () =>
            {
                await VirtualDisplayManager.EnsurePhoneFullscreenVirtualDisplayAsync(
                    _extractor.VddDir, w, h, Math.Min(120, hz), w, h, AppendLog, default, _settings.Current.EnableHdr);
                Dispatcher.Invoke(RefreshDisplayUi);
            });
        }
        else
        {
            RefreshDisplayUi();
            AppendLog($"已将虚拟屏 {st.ActiveVirtualDisplayName} 切换为 {w}×{h} @ {hz}Hz");
            System.Windows.MessageBox.Show($"已成功将虚拟屏切换为 {w}×{h} @ {hz}Hz！", "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
        }
    }

    private async void ApplyCustomVddRes_Click(object sender, RoutedEventArgs e)
    {
        if (!int.TryParse(TxtCustomVddWidth.Text?.Trim(), out int w) || !int.TryParse(TxtCustomVddHeight.Text?.Trim(), out int h))
        {
            System.Windows.MessageBox.Show("请输入有效的整数宽和高（如 3840 × 1728 或 3440 × 1440）。", "提示", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }
        w = Math.Clamp((w / 8) * 8, 640, 4096);
        h = Math.Clamp((h / 8) * 8, 360, 2160);
        TxtCustomVddWidth.Text = w.ToString();
        TxtCustomVddHeight.Text = h.ToString();
        _settings.Current.CustomVirtualWidth = w;
        _settings.Current.CustomVirtualHeight = h;
        _settings.Current.LockedVirtualDisplayPreset = "custom";
        _settings.Save();

        int hz = Math.Clamp(_settings.Current.DefaultFps, 60, 120);
        AppendLog($"[虚拟屏] 正在应用自定义虚拟屏分辨率 {w}×{h} @{hz}Hz...");
        var (active, _, devName) = await VirtualDisplayManager.EnsurePhoneFullscreenVirtualDisplayAsync(
            _extractor.VddDir, w, h, hz, w, h, AppendLog, default, _settings.Current.EnableHdr);
        RefreshDisplayUi();
        if (active)
        {
            System.Windows.MessageBox.Show($"自定义虚拟屏分辨率已生效：{w}×{h} @{hz}Hz ({devName})", "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        else
        {
            System.Windows.MessageBox.Show("虚拟屏尚未启用或未以管理员权限运行，请先开启虚拟屏后重试。", "提示", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private async void DisableVdd_Click(object sender, RoutedEventArgs e)
    {
        BtnVddDisable.IsEnabled = false;
        try
        {
            if (SystemIntegrationService.IsRunningAsAdministrator())
            {
                await VirtualDisplayManager.DisableVirtualDisplaySilentAsync(AppendLog, restoreInternal: false);
            }
            else
            {
                await VirtualDisplayManager.LaunchElevatedActionAsync("--vdd-disable", AppendLog);
            }
            await Task.Delay(700);
            _settings.Current.VirtualDisplayOutputName = "";
            _settings.Current.PrivacyBlackScreen = false;
            SwPrivacyBlackScreen.IsChecked = false;
            _settings.Save();
            RefreshDisplayUi();
            UpdateHomeFeatureCardsUi();
            await _sunshine.RestartAsync();
            AppendLog("已关闭虚拟显示器并重载 Sunshine");
        }
        catch (Exception ex) { AppendLog("关闭虚拟屏失败或取消: " + ex.Message); }
        finally { BtnVddDisable.IsEnabled = true; }
    }

    private async void RestorePhysical_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            AppendLog("正在执行紧急恢复：切换回单物理屏并关闭虚拟显示器...");
            if (SystemIntegrationService.IsRunningAsAdministrator())
            {
                await VirtualDisplayManager.DisableVirtualDisplaySilentAsync(AppendLog, restoreInternal: true);
            }
            else
            {
                await VirtualDisplayManager.LaunchElevatedActionAsync("--vdd-restore-physical", AppendLog);
            }
            await Task.Delay(700);
            _settings.Current.VirtualDisplayOutputName = "";
            _settings.Current.PrivacyBlackScreen = false;
            SwPrivacyBlackScreen.IsChecked = false;
            _settings.Save();
            RefreshDisplayUi();
            UpdateHomeFeatureCardsUi();
            await _sunshine.RestartAsync();
            System.Windows.MessageBox.Show("已恢复为本机单物理显示器模式！", "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch (Exception ex) { AppendLog("恢复单物理屏异常: " + ex.Message); }
    }

    private void RefreshDisplayList_Click(object sender, RoutedEventArgs e) => RefreshDisplayUi();

    private async void SaveDisplayPolicy_Click(object sender, RoutedEventArgs e)
    {
        BtnSaveDisplayPolicy.IsEnabled = false;
        try
        {
            _settings.Current.DisplayMode = CmbDisplayMode.SelectedIndex switch
            {
                1 => "virtual_primary",
                2 => "virtual_only",
                3 => "physical",
                _ => "virtual_active"
            };
            _settings.Current.PrivacyBlackScreen = CmbDisplayMode.SelectedIndex == 2;
            SwPrivacyBlackScreen.IsChecked = _settings.Current.PrivacyBlackScreen;
            _settings.Current.UseVirtualDisplay = CmbDisplayMode.SelectedIndex != 3;
            _settings.Current.AutoMatchClientResolution = ChkAutoRes.IsChecked == true;
            _settings.Current.PreferHevc = ChkPreferHevc.IsChecked == true;
            _settings.Current.EnableHdr = ChkDefaultHdr.IsChecked == true;
            _settings.Current.EnableTrueColor444 = ChkDefaultTrueColor444.IsChecked == true;
            _settings.Save();
            await _sunshine.RestartAsync();
            RefreshDisplayUi();
            System.Windows.MessageBox.Show("显示策略已保存，Sunshine 串流内核已重载生效！", "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch (Exception ex)
        {
            AppendLog("重载 Sunshine 失败: " + ex.Message);
            System.Windows.MessageBox.Show("保存或重载失败：\n" + ex.Message, "错误", MessageBoxButton.OK, MessageBoxImage.Error);
        }
        finally { BtnSaveDisplayPolicy.IsEnabled = true; }
    }

    // ==================== FILE TRANSFER ====================

    private void RefreshTransfersUi()
    {
        var recs = _transfers.GetRecordsSnapshot();
        TransferListPanel.Children.Clear();
        if (recs.Count == 0)
        {
            TransferListPanel.Children.Add(new TextBlock
            {
                Text = "暂无传输记录。将文件拖入上方区域即可共享给手机，或在手机端「传输」页发送文件到本机。",
                FontSize = 12.5,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                Margin = new Thickness(4, 16, 4, 16),
                HorizontalAlignment = System.Windows.HorizontalAlignment.Center
            });
            return;
        }

        foreach (var r in recs)
        {
            bool isRecv = r.Direction == "receive";
            string ext = (Path.GetExtension(r.FileName) ?? "").ToLowerInvariant();
            string iconGlyph = ext is ".jpg" or ".jpeg" or ".png" or ".webp" or ".gif" or ".bmp" ? "🖼"
                : ext is ".mp4" or ".mkv" or ".mov" or ".avi" or ".webm" ? "🎬"
                : ext is ".mp3" or ".wav" or ".flac" or ".aac" or ".ogg" ? "🎵"
                : ext is ".zip" or ".rar" or ".7z" or ".tar" or ".gz" ? "📦"
                : "📄";

            var card = new Border
            {
                Background = (System.Windows.Media.Brush)Resources["BgSubCardBrush"],
                BorderBrush = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"],
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(12, 10, 12, 10),
                Margin = new Thickness(0, 0, 0, 8)
            };
            var g = new Grid();
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var iconBox = new Border
            {
                Width = 38,
                Height = 38,
                CornerRadius = new CornerRadius(10),
                Background = isRecv
                    ? new SolidColorBrush(System.Windows.Media.Color.FromArgb(30, 16, 185, 129))
                    : (System.Windows.Media.Brush)Resources["AccentSoftBrush"],
                Margin = new Thickness(0, 0, 11, 0),
                VerticalAlignment = VerticalAlignment.Center,
                Child = new TextBlock
                {
                    Text = iconGlyph,
                    FontSize = 18,
                    HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center
                }
            };
            g.Children.Add(iconBox);

            var sp = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            var titleRow = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal };
            titleRow.Children.Add(new TextBlock
            {
                Text = r.FileName,
                FontSize = 13,
                FontWeight = FontWeights.SemiBold,
                Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"],
                TextTrimming = TextTrimming.CharacterEllipsis,
                MaxWidth = 340
            });
            var dirPill = new Border
            {
                CornerRadius = new CornerRadius(6),
                Padding = new Thickness(6, 1, 6, 1),
                Margin = new Thickness(8, 0, 0, 0),
                VerticalAlignment = VerticalAlignment.Center,
                Background = isRecv
                    ? new SolidColorBrush(System.Windows.Media.Color.FromArgb(34, 16, 185, 129))
                    : new SolidColorBrush(System.Windows.Media.Color.FromArgb(34, 37, 99, 235)),
                Child = new TextBlock
                {
                    Text = isRecv ? "已接收" : "共享中",
                    FontSize = 10.5,
                    FontWeight = FontWeights.SemiBold,
                    Foreground = isRecv
                        ? new SolidColorBrush(System.Windows.Media.Color.FromRgb(5, 150, 105))
                        : (System.Windows.Media.Brush)Resources["AccentBrush"]
                }
            };
            titleRow.Children.Add(dirPill);
            sp.Children.Add(titleRow);

            sp.Children.Add(new TextBlock
            {
                Text = $"{r.FormattedSize} · {r.Status} · {r.PeerName} · {r.TimestampUtc.ToLocalTime():MM-dd HH:mm}",
                FontSize = 11.5,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                Margin = new Thickness(0, 3, 0, 0)
            });
            Grid.SetColumn(sp, 1);
            g.Children.Add(sp);

            var actions = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            var btnOpen = new System.Windows.Controls.Button
            {
                Content = "定位文件",
                Style = (Style)FindResource("GtGhostBtn"),
                Padding = new Thickness(10, 4, 10, 4),
                FontSize = 11.5,
                Margin = new Thickness(0, 0, 6, 0)
            };
            btnOpen.Click += (_, _) =>
            {
                try
                {
                    if (File.Exists(r.FullPath))
                        Process.Start("explorer.exe", $"/select,\"{r.FullPath}\"");
                    else
                        Process.Start("explorer.exe", _settings.Current.EffectiveReceiveFolder);
                }
                catch { }
            };
            actions.Children.Add(btnOpen);

            var capturedId = r.Id;
            var btnRemove = new System.Windows.Controls.Button
            {
                Content = "移除",
                Style = (Style)FindResource("GtGhostBtn"),
                Padding = new Thickness(9, 4, 9, 4),
                FontSize = 11.5
            };
            btnRemove.Click += (_, _) => _transfers.RemoveRecord(capturedId);
            actions.Children.Add(btnRemove);

            Grid.SetColumn(actions, 2);
            g.Children.Add(actions);
            card.Child = g;
            TransferListPanel.Children.Add(card);
        }
    }

    private void TransferDropZone_DragOver(object sender, System.Windows.DragEventArgs e)
    {
        e.Effects = e.Data.GetDataPresent(System.Windows.DataFormats.FileDrop)
            ? System.Windows.DragDropEffects.Copy
            : System.Windows.DragDropEffects.None;
        e.Handled = true;
    }

    private void TransferDropZone_Drop(object sender, System.Windows.DragEventArgs e)
    {
        if (e.Data.GetDataPresent(System.Windows.DataFormats.FileDrop)
            && e.Data.GetData(System.Windows.DataFormats.FileDrop) is string[] files)
        {
            foreach (string f in files)
            {
                if (File.Exists(f)) _transfers.StageOutgoingFile(f);
            }
        }
    }

    private void TransferDropZone_Click(object sender, MouseButtonEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "选择要共享/发送的文件",
            Multiselect = true
        };
        if (dlg.ShowDialog() == true)
        {
            foreach (string f in dlg.FileNames)
            {
                _transfers.StageOutgoingFile(f);
            }
        }
    }

    private void OpenReceiveFolder_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            string dir = _settings.Current.EffectiveReceiveFolder;
            Directory.CreateDirectory(dir);
            Process.Start(new ProcessStartInfo { FileName = "explorer.exe", Arguments = dir, UseShellExecute = true });
        }
        catch { }
    }

    private void ClearTransferHistory_Click(object sender, RoutedEventArgs e) => _transfers.ClearHistory();

    // ==================== REMOTE ASSISTANCE & STREAMING ====================

    private void SwAllowIncoming_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        _settings.Current.AllowIncomingRemote = SwAllowIncoming.IsChecked == true;
        SwSecAllowIncoming.IsChecked = _settings.Current.AllowIncomingRemote;
        _settings.Save();
    }

    private void TogglePassEye_Click(object sender, RoutedEventArgs e)
    {
        _passcodeVisible = !_passcodeVisible;
        RefreshAssistPasscodeDisplay();
    }

    private void RefreshPasscode_Click(object sender, RoutedEventArgs e)
    {
        _settings.RefreshPasscode();
        _passcodeVisible = true;
        RefreshAssistPasscodeDisplay();
        AppendLog("已更新 6 位临时访问密码");
    }

    private void PassExpiry_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string policy)
        {
            _settings.Current.PasscodePolicy = policy;
            _settings.Current.PasscodeCreatedUtc = DateTime.UtcNow;
            _settings.Save();
            HighlightExpiryPills();
        }
    }

    private void ToggleQrPanel_Click(object sender, RoutedEventArgs e)
    {
        QrAssistCard.Visibility = QrAssistCard.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible;
    }

    private void RefreshQr_Click(object sender, RoutedEventArgs e)
    {
        _coordinator.RefreshQrToken();
        RefreshQrVisual();
        AppendLog("已刷新扫码连接安全令牌");
    }

    private void CopyInvite_Click(object sender, RoutedEventArgs e) => CopyInviteToClipboard();

    private void CopyInviteToClipboard()
    {
        string text = $"【NovaLink v{AppSettings.AppVersionString}】\nID: {_settings.Current.FormattedDeviceId}\nPasscode: {_settings.Current.ConnectPasscode}\nLink: {_coordinator.BuildConnectUrl()}";
        try
        {
            System.Windows.Clipboard.SetText(text);
            System.Windows.MessageBox.Show("已复制本机识别码、密码与连接链接到剪贴板！", "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch { }
    }

    private void TxtRemoteTarget_TextChanged(object sender, TextChangedEventArgs e)
    {
        string key = new string((TxtRemoteTarget.Text ?? "").Where(c => !char.IsWhiteSpace(c)).ToArray());
        if (_settings.Current.RememberedPasswords.TryGetValue(key, out string? savedPass) && !string.IsNullOrEmpty(savedPass))
        {
            TxtRemoteAuth.Text = savedPass;
        }
    }

    private async void ConnectRemote_Click(object sender, RoutedEventArgs e)
    {
        string target = (TxtRemoteTarget.Text ?? "").Trim();
        string auth = (TxtRemoteAuth.Text ?? "").Trim();
        if (string.IsNullOrWhiteSpace(target))
        {
            System.Windows.MessageBox.Show("请输入对方的 9 位识别码或局域网 IP 地址", "提示", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }

        if (ChkRememberPass.IsChecked == true && !string.IsNullOrEmpty(auth))
        {
            string key = new string(target.Where(c => !char.IsWhiteSpace(c)).ToArray());
            _settings.Current.RememberedPasswords[key] = auth;
            _settings.Save();
        }

        BtnConnectRemote.IsEnabled = false;
        try
        {
            bool looksLikeIp = target.Contains('.');
            await StartDesktopStreamAsync(looksLikeIp ? target : null, looksLikeIp ? null : target, auth);
        }
        finally { BtnConnectRemote.IsEnabled = true; }
    }

    private async Task StartDesktopStreamAsync(string? lanIp, string? deviceId, string? auth)
    {
        int qualIdx = CmbQuality.SelectedIndex >= 0 ? CmbQuality.SelectedIndex : 0;
        _settings.Current.DefaultQualityIndex = qualIdx;
        _settings.Save();

        try
        {
            string targetIp = (lanIp ?? "").Trim();
            string cleanDevId = new string((deviceId ?? "").Where(char.IsDigit).ToArray());
            string? knownIpv6 = null;
            int udpPort = UltraLinkProtocol.DefaultUdpPort;

            if (string.IsNullOrWhiteSpace(targetIp) && cleanDevId.Length != 9)
            {
                throw new InvalidOperationException("请先输入对方电脑 IP 或 9 位识别码");
            }

            AppendLog($"[UltraLink v7] 正在建立直连通道 ({(cleanDevId.Length == 9 ? cleanDevId : targetIp)})...");
            var transport = await _wan.PunchToRemoteDeviceAsync(cleanDevId, targetIp, knownIpv6, udpPort, authSecret: auth);
            AppendLog($"[UltraLink v7] 直连成功 ({transport.RouteTag}, RTT={transport.InitialRttMs}ms)，启动 2K 120Hz 画面...");

            string title = !string.IsNullOrEmpty(cleanDevId) ? $"电脑 {cleanDevId}" : targetIp;
            // Record this remote PC so it shows up cleanly in PageHome (我的设备) and All Devices (excluding local PC)
            var localIps = CollectLocalHostAddresses();
            if (!IsLocalMachineTarget(targetIp, cleanDevId, localIps))
            {
                _settings.UpsertKnownDevice(new KnownDeviceRecord
                {
                    Id = !string.IsNullOrEmpty(cleanDevId) ? $"pc_{cleanDevId}" : $"pc_{targetIp}",
                    Name = title,
                    OsType = "Windows",
                    ClientVersion = AppSettings.AppVersionString,
                    LastIp = targetIp,
                    DeviceCode = cleanDevId
                });
                RenderDevicesAndHomeUi();
            }
            // Independent top-level window (Owner = null) so Windows DWM gives true 100% taskbar-covering Fullscreen!
            var viewer = new RemoteViewerWindow(transport, auth ?? "", "", title, qualIdx, _settings.Current.AutoFullscreenOnConnect, _settings);
            viewer.Show();
        }
        catch (Exception ex)
        {
            AppendLog("发起远控失败: " + ex.Message);
            System.Windows.MessageBox.Show("连接失败：\n" + ex.Message, "NovaLink", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    // ==================== SETTINGS HANDLERS (ALL 8 TABS) ====================

    private void SaveDeviceName_Click(object sender, RoutedEventArgs e)
    {
        string name = (TxtSetDeviceName.Text ?? "").Trim();
        if (string.IsNullOrWhiteSpace(name)) return;
        _settings.Current.DeviceName = name;
        _settings.Save();
        RenderDevicesAndHomeUi();
        RefreshQrVisual();
        UpdateStatusPills();
        AppendLog($"设备名已更新为：{name}");
        System.Windows.MessageBox.Show($"设备名已保存为「{name}」！", "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
    }

    private void SwGenPreventSleep_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwGenPreventSleep.IsChecked == true;
        _settings.Current.PreventSleep = on;
        SwNetPreventSleep.IsChecked = on;
        _settings.Save();
        SystemIntegrationService.ApplyPreventSleep(on);
    }

    private void SwGenLanNoPass_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwGenLanNoPass.IsChecked == true;
        _settings.Current.AllowLanPasswordless = on;
        SwSecLanNoPass.IsChecked = on;
        _settings.Save();
    }

    private void CmbCloseBehavior_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_initializing || CmbCloseBehavior == null) return;
        bool toTray = CmbCloseBehavior.SelectedIndex == 0;
        _settings.Current.MinimizeToTrayOnClose = toTray;
        SwMinimizeToTray.IsChecked = toTray;
        _settings.Save();
    }

    private void SwLaunchOnStartup_Click(object sender, RoutedEventArgs e)
    {
        bool on = SwLaunchOnStartup.IsChecked == true;
        bool ok = SystemIntegrationService.SetLaunchOnStartup(on);
        _settings.Current.LaunchOnStartup = on && ok;
        _settings.Save();
        if (!ok)
        {
            SwLaunchOnStartup.IsChecked = !on;
            System.Windows.MessageBox.Show("写入 Windows 开机自启注册表失败，请检查安全软件拦截。", "提示", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private void ChooseReceiveFolder_Click(object sender, RoutedEventArgs e)
    {
        using var dlg = new System.Windows.Forms.FolderBrowserDialog
        {
            Description = "选择文件传输接收文件夹",
            SelectedPath = _settings.Current.EffectiveReceiveFolder
        };
        if (dlg.ShowDialog() == System.Windows.Forms.DialogResult.OK && !string.IsNullOrWhiteSpace(dlg.SelectedPath))
        {
            _settings.Current.ReceiveFolder = dlg.SelectedPath;
            _settings.Save();
            LblSetReceiveFolder.Text = dlg.SelectedPath;
            LblTransferFolderHint.Text = $"接收文件夹：{dlg.SelectedPath}";
        }
    }

    private void SettingSwitch_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        var c = _settings.Current;
        c.MinimizeToTrayOnClose = SwMinimizeToTray.IsChecked == true;
        c.AutoFullscreenOnConnect = SwAutoFullscreen.IsChecked == true;
        c.AllowIncomingRemote = SwSecAllowIncoming.IsChecked == true;
        SwAllowIncoming.IsChecked = c.AllowIncomingRemote;
        c.AllowLanPasswordless = SwSecLanNoPass.IsChecked == true;
        SwGenLanNoPass.IsChecked = c.AllowLanPasswordless;
        c.AutoLockOnDisconnect = SwSecAutoLock.IsChecked == true;
        c.AllowFileTransfer = SwSecAllowFiles.IsChecked == true;
        c.AllowClipboard = SwSecAllowClipboard.IsChecked == true;
        c.AllowRemotePower = SwSecAllowPower.IsChecked == true;
        c.AllowRemoteTerminal = SwSecAllowTerm.IsChecked == true;
        SwTermAllowMobile.IsChecked = c.AllowRemoteTerminal;
        c.UseCustomUdpRelay = SwUseCustomRelay.IsChecked == true;
        c.RunAsAdminForGameInput = SwRunAsAdmin.IsChecked == true;
        c.HideLocalCursorInRemote = SwHideLocalCursor.IsChecked == true;
        c.EnableRawMouseInput = SwRawMouseInput.IsChecked == true;
        c.EnableMouseSideAndHWheel = SwSideAndHWheel.IsChecked == true;
        _settings.Save();
    }

    private System.Windows.Interop.HwndSource? _mainHwndSource;
    private System.Windows.Threading.DispatcherTimer? _mainPeripheralTimer;
    private List<PeripheralDeviceInfo> _mainLastPeripherals = new();

    private void InitMainPeripheralHotPlugWatcher()
    {
        try
        {
            IntPtr hwnd = new System.Windows.Interop.WindowInteropHelper(this).Handle;
            if (hwnd == IntPtr.Zero) return;
            _mainHwndSource = System.Windows.Interop.HwndSource.FromHwnd(hwnd);
            _mainHwndSource?.AddHook(MainPeripheralWndProc);
            PeripheralManager.RegisterForHotPlugAndRawMouse(hwnd, captureRawMouse: false);
            _mainPeripheralTimer = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromMilliseconds(320) };
            _mainPeripheralTimer.Tick += (_, _) =>
            {
                _mainPeripheralTimer?.Stop();
                RefreshMainPeripheralsUi(announceToLog: true);
            };
        }
        catch { }
    }

    private IntPtr MainPeripheralWndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (msg == PeripheralManager.WM_INPUT_DEVICE_CHANGE
            || (msg == PeripheralManager.WM_DEVICECHANGE && wParam.ToInt32() == PeripheralManager.DBT_DEVNODES_CHANGED))
        {
            _mainPeripheralTimer?.Stop();
            _mainPeripheralTimer?.Start();
        }
        return IntPtr.Zero;
    }

    private void BtnRefreshMainPeripherals_Click(object sender, RoutedEventArgs e)
    {
        RefreshMainPeripheralsUi(announceToLog: false);
    }

    private void RefreshMainPeripheralsUi(bool announceToLog)
    {
        _ = Task.Run(() =>
        {
            var latest = PeripheralManager.EnumerateAllPeripherals(includeAudio: true);
            Dispatcher.BeginInvoke(() =>
            {
                var prev = _mainLastPeripherals;
                _mainLastPeripherals = latest;

                int mice = latest.Count(d => d.Category == PeripheralCategory.Mouse);
                int kbds = latest.Count(d => d.Category == PeripheralCategory.Keyboard);
                int pads = latest.Count(d => d.Category == PeripheralCategory.Gamepad);
                int pens = latest.Count(d => d.Category == PeripheralCategory.Digitizer);
                int auds = latest.Count(d => d.Category == PeripheralCategory.AudioOutput);

                var parts = new List<string>();
                if (mice > 0) parts.Add($"{mice} 鼠标");
                if (kbds > 0) parts.Add($"{kbds} 键盘");
                if (pads > 0) parts.Add($"{pads} 手柄");
                if (pens > 0) parts.Add($"{pens} 数位板");
                if (auds > 0) parts.Add($"{auds} 音频设备");
                LblMainPeripheralsSummary.Text = parts.Count > 0
                    ? $"已识别 {latest.Count} 台设备：{string.Join(" · ", parts)}"
                    : "暂未检测到外接设备，插入 USB / 蓝牙外设后将自动识别";

                PanelMainPeripherals.Children.Clear();
                foreach (var d in latest)
                {
                    var row = new Border
                    {
                        CornerRadius = new CornerRadius(10),
                        Padding = new Thickness(12, 8, 12, 8),
                        Margin = new Thickness(0, 0, 0, 6),
                        BorderThickness = new Thickness(1)
                    };
                    row.SetResourceReference(Border.BackgroundProperty, "SidebarHoverBrush");
                    row.SetResourceReference(Border.BorderBrushProperty, "BorderSubtleBrush");

                    var g = new Grid();
                    g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(30) });
                    g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                    g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

                    var ico = new TextBlock { Text = d.CategoryIcon, FontSize = 15, VerticalAlignment = VerticalAlignment.Center };
                    Grid.SetColumn(ico, 0);
                    g.Children.Add(ico);

                    var sp = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
                    var nameTb = new TextBlock { Text = d.Name, FontSize = 12.5, FontWeight = FontWeights.SemiBold, TextTrimming = TextTrimming.CharacterEllipsis };
                    nameTb.SetResourceReference(TextBlock.ForegroundProperty, "TextPrimaryBrush");
                    var detTb = new TextBlock
                    {
                        Text = string.IsNullOrEmpty(d.Detail) ? d.CategoryLabel : $"{d.CategoryLabel} · {d.Detail}",
                        FontSize = 11,
                        Margin = new Thickness(0, 1.5, 0, 0),
                        TextTrimming = TextTrimming.CharacterEllipsis
                    };
                    detTb.SetResourceReference(TextBlock.ForegroundProperty, "TextSecondaryBrush");
                    sp.Children.Add(nameTb);
                    sp.Children.Add(detTb);
                    Grid.SetColumn(sp, 1);
                    g.Children.Add(sp);

                    var badge = new Border
                    {
                        CornerRadius = new CornerRadius(7),
                        Padding = new Thickness(8, 3, 8, 3),
                        Margin = new Thickness(10, 0, 0, 0),
                        VerticalAlignment = VerticalAlignment.Center
                    };
                    badge.SetResourceReference(Border.BackgroundProperty, "AccentSoftBrush");
                    var badgeTb = new TextBlock { Text = d.PassTag, FontSize = 10.5, FontWeight = FontWeights.SemiBold };
                    badgeTb.SetResourceReference(TextBlock.ForegroundProperty, "AccentSoftTextBrush");
                    badge.Child = badgeTb;
                    Grid.SetColumn(badge, 2);
                    g.Children.Add(badge);

                    row.Child = g;
                    PanelMainPeripherals.Children.Add(row);
                }

                if (announceToLog && prev.Count > 0)
                {
                    var prevIds = new HashSet<string>(prev.Select(x => x.Id), StringComparer.OrdinalIgnoreCase);
                    var curIds = new HashSet<string>(latest.Select(x => x.Id), StringComparer.OrdinalIgnoreCase);
                    foreach (var a in latest.Where(x => !prevIds.Contains(x.Id)))
                        AppendLog($"[外设] 自动识别接入：{a.CategoryLabel} · {a.Name} ({a.Detail})");
                    foreach (var r in prev.Where(x => !curIds.Contains(x.Id)))
                        AppendLog($"[外设] 外接设备已断开：{r.CategoryLabel} · {r.Name}");
                }
            });
        });
    }

    private void UpdateAdminPrivilegeUi()
    {
        bool isAdmin = SystemIntegrationService.IsRunningAsAdministrator();
        if (isAdmin)
        {
            LblAdminInputState.Text = "● 高权限已就绪";
            BtnRelaunchAdmin.Visibility = Visibility.Collapsed;
        }
        else
        {
            LblAdminInputState.Text = "⚠ 普通权限";
            BtnRelaunchAdmin.Visibility = Visibility.Visible;
        }
    }

    private void RelaunchAdmin_Click(object sender, RoutedEventArgs e)
    {
        if (SystemIntegrationService.IsRunningAsAdministrator())
        {
            System.Windows.MessageBox.Show("当前已处于管理员高权限模式，可正常穿透所有全屏游戏输入。", "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }
        _settings.Current.RunAsAdminForGameInput = true;
        _settings.Save();
        // Release single-instance ports & relaunch elevated cleanly
        if (SystemIntegrationService.TryRelaunchAsAdministrator("--elevated"))
        {
            ForceExit();
        }
        else
        {
            System.Windows.MessageBox.Show("管理员提权请求已被取消。", "提示", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private void FpsChoice_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && int.TryParse(b.Tag?.ToString(), out int fps))
        {
            _settings.Current.DefaultFps = Math.Clamp(fps, 30, 120);
            _settings.Save();
            HighlightFpsPills();
        }
    }

    private void SetThemeChoice_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string theme)
        {
            _settings.Current.ThemeMode = theme;
            _settings.Save();
            ApplyTheme(theme == "dark");
        }
    }

    private void SetLanguageChoice_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string lang)
        {
            _settings.Current.Language = lang;
            _settings.Save();
            AppI18n.SetLanguage(lang);
            AppI18n.ApplyToWindow(this);
            HighlightLanguagePills();
            _tray?.RefreshLocalizedText();
            UpdateStatusPills();
            UpdateControlledHeroUi();
            RefreshDisplayUi();
            RefreshTunnelUi();
            RefreshTransfersUi();
            if (RootBorder != null)
            {
                RootBorder.BeginAnimation(OpacityProperty, new DoubleAnimation(0.88, 1.0, TimeSpan.FromMilliseconds(160))
                {
                    EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
                });
            }
        }
    }

    private void ToggleTheme_Click(object sender, RoutedEventArgs e)
    {
        bool nextDark = !string.Equals(_settings.Current.ThemeMode, "dark", StringComparison.OrdinalIgnoreCase);
        _settings.Current.ThemeMode = nextDark ? "dark" : "light";
        _settings.Save();
        ApplyTheme(nextDark);
    }

    private void SwPrivacyBlackScreen_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwPrivacyBlackScreen.IsChecked == true;
        _settings.Current.PrivacyBlackScreen = on;
        _settings.Save();
        UpdateHomeFeatureCardsUi();
        if (_sunshine.IsClientStreaming)
        {
            if (!PrivacyCurtainOverlay.SetEnabled(on))
            {
                _settings.Current.PrivacyBlackScreen = false;
                SwPrivacyBlackScreen.IsChecked = false;
                _settings.Save();
                UpdateHomeFeatureCardsUi();
                System.Windows.MessageBox.Show(
                    "无法启用隐私黑屏保护（系统拒绝 WDA_EXCLUDEFROMCAPTURE 保护窗口标志，可能与当前显示驱动或录屏策略冲突）。",
                    "隐私黑屏未开启", MessageBoxButton.OK, MessageBoxImage.Warning);
            }
        }
    }

    private void SliderMouseSens_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (LblMouseSensVal == null) return;
        int val = (int)Math.Round(e.NewValue);
        LblMouseSensVal.Text = $"{val}%";
        if (!_initializing)
        {
            _settings.Current.MouseSensitivityPercent = val;
            _sunshine.NativeHost.MouseSensitivityPercent = val;
            _settings.Save();
        }
    }

    private void HotkeyPrefix_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string hk)
        {
            _settings.Current.HotkeyPrefix = hk;
            _settings.Save();
            HighlightHotkeyPrefixPills();
        }
    }

    private void SaveFixedPassword_Click(object sender, RoutedEventArgs e)
    {
        _settings.Current.FixedPassword = (TxtFixedPassword.Text ?? "").Trim();
        _settings.Save();
        LblFixedPassState.Text = string.IsNullOrWhiteSpace(_settings.Current.FixedPassword) ? "未设置" : "已启用固定密码";
        System.Windows.MessageBox.Show(
            string.IsNullOrWhiteSpace(_settings.Current.FixedPassword) ? "已清除固定密码。" : "固定访问密码已保存！",
            "安全设置", MessageBoxButton.OK, MessageBoxImage.Information);
    }

    private async void SwSecAllowAudio_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        _settings.Current.AllowAudio = SwSecAllowAudio.IsChecked == true;
        _settings.Save();
        await _sunshine.RestartAsync();
    }

    private async Task RefreshPairedCountAsync()
    {
        var clients = await _sunshine.GetPairedClientsAsync();
        Dispatcher.Invoke(() => LblSecPairedCount.Text = $"当前已授权 {clients.Count} 条客户端证书记录");
    }

    private void SwNetLanDiscover_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        _settings.Current.EnableLanDiscovery = SwNetLanDiscover.IsChecked == true;
        _settings.Save();
        if (_settings.Current.EnableLanDiscovery) _discovery.Start();
        else _discovery.Stop();
    }

    private void SwNetP2pHost_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        _settings.Current.EnableWanDirect = SwNetP2pHost.IsChecked == true;
        _settings.Save();
        _wan.StartHost();
        UpdateStatusPills();
        RefreshTunnelUi();
    }

    private void ProtoChoice_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string proto)
        {
            _settings.Current.TransportProtocol = proto;
            _settings.Save();
            HighlightProtoPills();
        }
    }

    private void SwNetPreventSleep_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwNetPreventSleep.IsChecked == true;
        _settings.Current.PreventSleep = on;
        SwGenPreventSleep.IsChecked = on;
        _settings.Save();
        SystemIntegrationService.ApplyPreventSleep(on);
    }

    private void SwNetLidClose_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwNetLidClose.IsChecked == true;
        _settings.Current.PreventSleepOnLidClose = on;
        _settings.Save();
        SystemIntegrationService.ConfigureLidCloseNoSleep(on);
    }

    // ==================== ULTRALINK v7 ZERO-VPN DIRECT WAN CENTER ====================

    private async void TunnelMode_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string mode)
        {
            bool enableWan = !string.Equals(mode, "disabled", StringComparison.OrdinalIgnoreCase);
            _settings.Current.EnableWanDirect = enableWan;
            SwNetP2pHost.IsChecked = enableWan;
            _settings.Save();
            _wan.StartHost();
            if (enableWan) await _wan.ProbeHostStunAsync();
            RefreshTunnelUi();
            RefreshQrVisual();
            UpdateStatusPills();
        }
    }

    private void RefreshTunnelUi()
    {
        if (LblTunnelHeroState == null) return;
        bool wanOn = _settings.Current.EnableWanDirect;
        LblTunnelHeroState.Text = _wan.StatusBadgeText;

        if (LblVpnNicInfo != null)
        {
            LblVpnNicInfo.Text = !string.IsNullOrWhiteSpace(_wan.PublicIpv6)
                ? $"公网 IPv6 直连：[{_wan.PublicIpv6}]:{_wan.ListenUdpPort} (零NAT直通 ✅)"
                : "公网 IPv6 直连：未分配（自动使用 IPv4 STUN 打洞直连）";
        }
        string bypass = _wan.ProxyBypassActive ? $" · 已自动绕过 {_wan.ProxyAdapterName}" : "";
        string stunStr = !string.IsNullOrWhiteSpace(_wan.StunPublicIpv4)
            ? $"{_wan.StunPublicIpv4}:{_wan.StunPublicPort} · NAT={_wan.DetectedNatType} · {_wan.StunLatencyMs}ms"
            : "探测中...";
        LblP2pNatInfo.Text = wanOn
            ? $"STUN IPv4 打洞：物理网卡={_wan.BoundPhysicalIpv4}{bypass} · {stunStr}"
            : "异地直连引擎已关闭（当前仅局域网 UDP 47996 直连）";

        if (LblVpnClientCountInfo != null)
        {
            LblVpnClientCountInfo.Text = wanOn
                ? $"加密信令节点：{_wan.SignalingSummary} · 输入 9 位识别码或扫码即可 2K 120Hz 直连"
                : "点击上方「开启 UltraLink v7 异地直连」即可免 VPN 跨网 2K 120Hz 直连";
        }

        var accent = (System.Windows.Media.Brush)Resources["AccentBrush"];
        var subBg = (System.Windows.Media.Brush)Resources["BgSubCardBrush"];
        var subFg = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"];
        var border = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"];

        (System.Windows.Controls.Button Btn, bool On)[] modeBtns =
        {
            (BtnTunModeP2p, wanOn),
            (BtnTunModeOff, !wanOn)
        };
        foreach (var (btn, on) in modeBtns)
        {
            btn.Background = on ? accent : subBg;
            btn.Foreground = on ? System.Windows.Media.Brushes.White : subFg;
            btn.BorderBrush = on ? accent : border;
        }
        UpdateHomeP2pSummaryUi();
    }

    private async void RefreshTunnelDiag_Click(object sender, RoutedEventArgs e)
    {
        await _wan.ProbeHostStunAsync();
        RefreshTunnelUi();
        RefreshQrVisual();
        UpdateStatusPills();
    }

    private async void RestartVpn_Click(object sender, RoutedEventArgs e)
    {
        _settings.Current.EnableWanDirect = true;
        SwNetP2pHost.IsChecked = true;
        _settings.Save();
        _wan.StartHost();
        await _wan.ProbeHostStunAsync();
        RefreshTunnelUi();
        UpdateStatusPills();
        AppendLog("[UltraLink v7] 已重建零VPN双栈直连套接字并刷新 STUN 映射");
    }

    private async void BenchmarkRelays_Click(object sender, RoutedEventArgs e)
    {
        BtnPingRelays.IsEnabled = false;
        BtnPingRelays.Content = "诊断中...";
        try
        {
            string report = await _wan.RunNetworkDiagnosticAsync();
            RefreshTunnelUi();
            AppendLog("[UltraLink v7 网络诊断]\n" + report);
            System.Windows.MessageBox.Show(report, "UltraLink v7 异地直连网络诊断", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        finally
        {
            BtnPingRelays.Content = "↻ 网络诊断测速";
            BtnPingRelays.IsEnabled = true;
        }
    }

    private async void SaveRelays_Click(object sender, RoutedEventArgs e)
    {
        _settings.Current.UseCustomUdpRelay = SwUseCustomRelay.IsChecked == true;
        _settings.Current.CustomUdpRelayAddr = (TxtCustomRelayAddr.Text ?? "").Trim();
        string raw = (TxtRelayServers.Text ?? "").Trim();
        _settings.Current.SignalingBrokers = string.IsNullOrWhiteSpace(raw) ? AppSettings.DefaultSignalingBrokers : raw;
        _settings.Save();
        TxtRelayServers.Text = _settings.Current.SignalingBrokers;
        _wan.StartHost();
        await _wan.ProbeHostStunAsync();
        RefreshQrVisual();
        RefreshTunnelUi();
        AppendLog("[UltraLink v7] 已保存信令与中继配置并重载直连引擎");
    }

    private void ResetRelays_Click(object sender, RoutedEventArgs e)
    {
        SwUseCustomRelay.IsChecked = false;
        TxtCustomRelayAddr.Text = "";
        TxtRelayServers.Text = AppSettings.DefaultSignalingBrokers;
        SaveRelays_Click(sender, e);
    }

    private void CopySelfHostDocker_Click(object sender, RoutedEventArgs e)
    {
        string script = WanDirectEngine.BuildOneClickRelayScript();
        try
        {
            System.Windows.Clipboard.SetText(script);
            System.Windows.MessageBox.Show("已复制 UltraRelay v7 极速纯 UDP 中继部署脚本到剪贴板！\n\n（95% 场景走 IPv6/IPv4 直连打洞无需中继，仅双方严格对称内网时使用）", "自建 UDP 中继指引", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch { }
    }

    private void ToggleAddPortRule_Click(object sender, RoutedEventArgs e)
    {
        AddPortRuleBox.Visibility = AddPortRuleBox.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible;
    }

    private void ConfirmAddPortRule_Click(object sender, RoutedEventArgs e)
    {
        string bind = (TxtPrBind.Text ?? "").Trim();
        string target = (TxtPrTarget.Text ?? "").Trim();
        if (!bind.Contains(':') || !target.Contains(':'))
        {
            System.Windows.MessageBox.Show("监听地址和目标地址均需包含端口（格式如 127.0.0.1:8080）", "提示", MessageBoxButton.OK, MessageBoxImage.Warning);
            return;
        }
        _settings.Current.PortForwardRules.Add(new PortForwardRule
        {
            Name = string.IsNullOrWhiteSpace(TxtPrName.Text) ? "自定义映射" : TxtPrName.Text.Trim(),
            Protocol = CmbPrProto.SelectedIndex == 1 ? "udp" : "tcp",
            BindAddr = bind,
            TargetAddr = target,
            Enabled = true
        });
        _settings.Save();
        AddPortRuleBox.Visibility = Visibility.Collapsed;
        RenderPortForwardRulesUi();
    }

    private void RenderPortForwardRulesUi()
    {
        PortForwardRulesPanel.Children.Clear();
        if (_settings.Current.PortForwardRules.Count == 0)
        {
            PortForwardRulesPanel.Children.Add(new TextBlock
            {
                Text = "暂无自定义端口映射规则（串流必需的 47984/47989/47991/48010 等端口已内置自动映射）。",
                FontSize = 12.5,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                Margin = new Thickness(0, 8, 0, 8)
            });
            return;
        }

        foreach (var rule in _settings.Current.PortForwardRules.ToList())
        {
            var card = new Border
            {
                Background = (System.Windows.Media.Brush)Resources["BgSubCardBrush"],
                BorderBrush = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"],
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(12, 9, 12, 9),
                Margin = new Thickness(0, 0, 0, 7)
            };
            var g = new Grid();
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var sp = new StackPanel();
            sp.Children.Add(new TextBlock
            {
                Text = $"{rule.Name}  [{rule.Protocol.ToUpperInvariant()}]",
                FontWeight = FontWeights.SemiBold, FontSize = 13,
                Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"]
            });
            sp.Children.Add(new TextBlock
            {
                Text = $"{rule.BindAddr}  →  {rule.TargetAddr}",
                FontFamily = new System.Windows.Media.FontFamily("Consolas"), FontSize = 11.5,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"]
            });
            g.Children.Add(sp);

            var btnDel = new System.Windows.Controls.Button
            {
                Content = "删除", Style = (Style)FindResource("GtDangerBtn"),
                Padding = new Thickness(10, 4, 10, 4), FontSize = 11.5,
                VerticalAlignment = VerticalAlignment.Center
            };
            btnDel.Click += (_, _) =>
            {
                _settings.Current.PortForwardRules.RemoveAll(x => x.Id == rule.Id);
                _settings.Save();
                RenderPortForwardRulesUi();
            };
            Grid.SetColumn(btnDel, 1);
            g.Children.Add(btnDel);
            card.Child = g;
            PortForwardRulesPanel.Children.Add(card);
        }
    }

    // ==================== PILL HIGHLIGHT HELPERS ====================

    private void StylePillGroup(System.Windows.Controls.Button[] btns, Func<System.Windows.Controls.Button, bool> isSelected)
    {
        var accent = (System.Windows.Media.Brush)Resources["AccentBrush"];
        var subBg = (System.Windows.Media.Brush)Resources["BgSubCardBrush"];
        var idleFg = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"];
        var borderIdle = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"];
        foreach (var b in btns)
        {
            bool active = isSelected(b);
            b.Background = active ? accent : subBg;
            b.Foreground = active ? System.Windows.Media.Brushes.White : idleFg;
            b.BorderBrush = active ? accent : borderIdle;
            b.FontWeight = active ? FontWeights.SemiBold : FontWeights.Normal;
        }
    }

    private void HighlightExpiryPills() =>
        StylePillGroup(new[] { BtnExpOnce, BtnExp1h, BtnExp1d, BtnExpForever }, b => string.Equals(b.Tag?.ToString(), _settings.Current.PasscodePolicy, StringComparison.OrdinalIgnoreCase));

    private void HighlightFpsPills() =>
        StylePillGroup(new[] { BtnFps30, BtnFps60, BtnFps90, BtnFps120 }, b => b.Tag?.ToString() == Math.Min(120, _settings.Current.DefaultFps).ToString());

    private void HighlightThemePills() =>
        StylePillGroup(new[] { BtnThemeLight, BtnThemeDark }, b => string.Equals(b.Tag?.ToString(), _settings.Current.ThemeMode, StringComparison.OrdinalIgnoreCase));

    private void HighlightLanguagePills() =>
        StylePillGroup(
            new[] { BtnLangAuto, BtnLangZhCn, BtnLangEn, BtnLangZhTw, BtnLangJa },
            b => string.Equals(b.Tag?.ToString(), string.IsNullOrWhiteSpace(_settings.Current.Language) ? AppI18n.LangAuto : _settings.Current.Language, StringComparison.OrdinalIgnoreCase));

    private void HighlightHotkeyPrefixPills() =>
        StylePillGroup(new[] { BtnHk1, BtnHk2, BtnHk3, BtnHk4 }, b => string.Equals(b.Tag?.ToString(), _settings.Current.HotkeyPrefix, StringComparison.OrdinalIgnoreCase));

    private void HighlightProtoPills() =>
        StylePillGroup(new[] { BtnProtoAuto, BtnProtoTcp, BtnProtoMixed, BtnProtoUdp }, b => string.Equals(b.Tag?.ToString(), _settings.Current.TransportProtocol, StringComparison.OrdinalIgnoreCase));

    private void HighlightFilterPills() =>
        StylePillGroup(new[] { BtnDevFilterAll, BtnDevFilterPc, BtnDevFilterMobile }, b => string.Equals(b.Tag?.ToString(), _deviceFilter, StringComparison.OrdinalIgnoreCase));

    // ==================== UTILITIES & CHROME ====================

    private void OpenVirtualKeypad_Click(object sender, RoutedEventArgs e)
    {
        if (_virtualKeyPad == null || !_virtualKeyPad.IsLoaded)
            _virtualKeyPad = new VirtualKeyPadWindow(_settings);
        if (_virtualKeyPad.IsVisible) _virtualKeyPad.Hide();
        else _virtualKeyPad.Show();
    }

    private void Firewall_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            SystemIntegrationService.LaunchFirewallAllowScript();
            AppendLog("已发起 Windows 防火墙全端口放行命令 (TCP/UDP)");
        }
        catch (Exception ex)
        {
            System.Windows.MessageBox.Show("放行防火墙失败或取消: " + ex.Message, "提示", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private void OpenLanding_Click(object sender, RoutedEventArgs e)
    {
        try { Process.Start(new ProcessStartInfo { FileName = _coordinator.BuildConnectUrl(), UseShellExecute = true }); } catch { }
    }

    // ==================== REMOTE TERMINAL CONSOLE ====================

    private void SwAllowRemoteTerm_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwTermAllowMobile.IsChecked == true;
        _settings.Current.AllowRemoteTerminal = on;
        SwSecAllowTerm.IsChecked = on;
        _settings.Save();
        AppendLog(on ? "[安全] 已允许已认证手机端调用远程终端 API" : "[安全] 已关闭手机端远程终端 API");
    }

    private void TermClear_Click(object sender, RoutedEventArgs e) => TxtTermOutput.Clear();

    private void TxtTermCmd_KeyDown(object sender, System.Windows.Input.KeyEventArgs e)
    {
        if (e.Key == Key.Enter)
        {
            e.Handled = true;
            _ = RunTerminalCommandAsync(TxtTermCmd.Text);
        }
    }

    private async void TermRun_Click(object sender, RoutedEventArgs e) => await RunTerminalCommandAsync(TxtTermCmd.Text);

    private async void TermPreset_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button b || b.Tag is not string preset) return;
        string cmd = preset switch
        {
            "net" => "Get-NetConnectionProfile | Select-Object InterfaceAlias,NetworkCategory,IPv4Connectivity,IPv6Connectivity | Format-Table -AutoSize; Get-NetIPAddress -AddressFamily IPv4 | Where-Object {$_.IPAddress -notlike '127*'} | Select-Object InterfaceAlias,IPAddress | Format-Table -AutoSize",
            "p2p" => "Get-NetUDPEndpoint -LocalPort 47996 -ErrorAction SilentlyContinue | Format-Table -AutoSize; Get-NetIPAddress -AddressFamily IPv6 | Where-Object { $_.IPAddress -like '2*' } | Select-Object InterfaceAlias,IPAddress | Format-Table -AutoSize",
            "ports" => "Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue | Where-Object { $_.LocalPort -in @(11015,47984,47989,47990,47991,48010) } | Select-Object LocalAddress,LocalPort,OwningProcess | Format-Table -AutoSize; Get-PnpDevice -Class Display | Select-Object Status,FriendlyName,InstanceId | Format-Table -AutoSize",
            "ping" => "Test-NetConnection -ComputerName 101.251.179.30 -Port 11010 | Select-Object ComputerName,RemoteAddress,RemotePort,TcpTestSucceeded,PingSucceeded,PingReplyDetails",
            _ => "Get-Date"
        };
        TxtTermCmd.Text = cmd;
        await RunTerminalCommandAsync(cmd);
    }

    private async Task RunTerminalCommandAsync(string? command)
    {
        if (_termBusy || string.IsNullOrWhiteSpace(command)) return;
        _termBusy = true;
        BtnTermRun.IsEnabled = false;
        TxtTermOutput.AppendText($"\nPS> {command.Trim()}\n");
        TxtTermOutput.ScrollToEnd();
        try
        {
            string encoded = Convert.ToBase64String(System.Text.Encoding.Unicode.GetBytes(command.Trim()));
            string result = await Task.Run(async () =>
            {
                using var p = Process.Start(new ProcessStartInfo
                {
                    FileName = "powershell.exe",
                    Arguments = $"-NoProfile -NonInteractive -EncodedCommand {encoded}",
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true
                });
                if (p == null) return "无法启动 PowerShell";
                using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(12));
                try
                {
                    var outTask = p.StandardOutput.ReadToEndAsync(cts.Token);
                    var errTask = p.StandardError.ReadToEndAsync(cts.Token);
                    await p.WaitForExitAsync(cts.Token);
                    string o = await outTask;
                    string err = await errTask;
                    return (string.IsNullOrEmpty(o) ? "" : o) + (string.IsNullOrEmpty(err) ? "" : $"\n[STDERR]\n{err}");
                }
                catch (OperationCanceledException)
                {
                    try { if (!p.HasExited) p.Kill(entireProcessTree: true); } catch { }
                    return "[TIMEOUT] 命令执行超时 (12s)";
                }
            });
            TxtTermOutput.AppendText(string.IsNullOrWhiteSpace(result) ? "(执行完成，无输出)\n" : result.TrimEnd() + "\n");
        }
        catch (Exception ex)
        {
            TxtTermOutput.AppendText($"[ERROR] {ex.Message}\n");
        }
        finally
        {
            TxtTermOutput.ScrollToEnd();
            BtnTermRun.IsEnabled = true;
            _termBusy = false;
        }
    }

    private async void DiagCheck_Click(object sender, RoutedEventArgs e)
    {
        bool sunOk = await _sunshine.CheckServerInfoAsync();
        string wanReport = await _wan.RunNetworkDiagnosticAsync();
        var vdd = VirtualDisplayManager.InspectStatus();
        UpdateStatusPills();
        RefreshDisplayUi();
        RefreshTunnelUi();
        string msg =
            $"UltraLink v7 串流内核：{(sunOk ? "✅ 就绪" : "❌ 未就绪")}\n" +
            $"硬件编码器：{_sunshine.DetectedEncoderSummary}\n" +
            $"{wanReport}\n" +
            $"虚拟显示器：{vdd.StatusSummary}";
        AppendLog($"[自检 v{AppSettings.AppVersionString}]\n{msg}");
        System.Windows.MessageBox.Show(msg, "网络与引擎自检", MessageBoxButton.OK, MessageBoxImage.Information);
    }

    private void OpenDataDir_Click(object sender, RoutedEventArgs e)
    {
        try { Process.Start(new ProcessStartInfo { FileName = "explorer.exe", Arguments = _settings.DataDirectory, UseShellExecute = true }); } catch { }
    }

    private static string? PromptTextDialog(string title, string label, string initial)
    {
        var win = new Window
        {
            Title = title, Width = 380, Height = 175, WindowStartupLocation = WindowStartupLocation.CenterOwner,
            ResizeMode = ResizeMode.NoResize, Background = System.Windows.Media.Brushes.White
        };
        var sp = new StackPanel { Margin = new Thickness(18) };
        sp.Children.Add(new TextBlock { Text = label, FontSize = 13, Margin = new Thickness(0, 0, 0, 8) });
        var tb = new System.Windows.Controls.TextBox { Text = initial, Padding = new Thickness(8, 6, 8, 6), FontSize = 13 };
        sp.Children.Add(tb);
        var row = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, HorizontalAlignment = System.Windows.HorizontalAlignment.Right, Margin = new Thickness(0, 14, 0, 0) };
        var ok = new System.Windows.Controls.Button { Content = "确定", Width = 76, Height = 30, IsDefault = true };
        var cancel = new System.Windows.Controls.Button { Content = "取消", Width = 76, Height = 30, Margin = new Thickness(8, 0, 0, 0), IsCancel = true };
        ok.Click += (_, _) => { win.DialogResult = true; win.Close(); };
        row.Children.Add(ok); row.Children.Add(cancel);
        sp.Children.Add(row);
        win.Content = sp;
        return win.ShowDialog() == true ? tb.Text : null;
    }

    // ==================== CUSTOM COVER IMAGE (REPLACES SCREEN WALL) ====================

    private void LoadCustomCoverImage()
    {
        if (HeroPreviewImage == null) return;
        string path = _settings.Current.CustomCoverImagePath ?? "";
        if (!string.IsNullOrWhiteSpace(path) && File.Exists(path))
        {
            try
            {
                var bi = new BitmapImage();
                bi.BeginInit();
                bi.CacheOption = BitmapCacheOption.OnLoad;
                bi.UriSource = new Uri(path, UriKind.Absolute);
                bi.DecodePixelWidth = 1280;
                bi.EndInit();
                bi.Freeze();
                HeroPreviewImage.Source = bi;
                if (HeroDefaultWatermark != null) HeroDefaultWatermark.Visibility = Visibility.Collapsed;
                if (BtnResetCover != null) BtnResetCover.Visibility = Visibility.Visible;
                return;
            }
            catch { }
        }
        HeroPreviewImage.Source = null;
        if (HeroDefaultWatermark != null) HeroDefaultWatermark.Visibility = Visibility.Visible;
        if (BtnResetCover != null) BtnResetCover.Visibility = Visibility.Collapsed;
    }

    private void BtnPickCover_Click(object sender, RoutedEventArgs e)
    {
        e.Handled = true;
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "选择自定义封面图片",
            Filter = "图片文件 (*.jpg;*.jpeg;*.png;*.bmp;*.webp)|*.jpg;*.jpeg;*.png;*.bmp;*.webp|所有文件|*.*",
            Multiselect = false
        };
        if (dlg.ShowDialog() == true && File.Exists(dlg.FileName))
        {
            try
            {
                string ext = Path.GetExtension(dlg.FileName);
                if (string.IsNullOrWhiteSpace(ext)) ext = ".jpg";
                Directory.CreateDirectory(_settings.DataDirectory);
                string dest = Path.Combine(_settings.DataDirectory, $"custom_cover_{DateTimeOffset.UtcNow.ToUnixTimeSeconds()}{ext}");
                File.Copy(dlg.FileName, dest, overwrite: true);
                string oldPath = _settings.Current.CustomCoverImagePath ?? "";
                _settings.Current.CustomCoverImagePath = dest;
                _settings.Save();
                LoadCustomCoverImage();
                if (!string.IsNullOrWhiteSpace(oldPath) && oldPath != dest && oldPath.StartsWith(_settings.DataDirectory, StringComparison.OrdinalIgnoreCase))
                {
                    try { File.Delete(oldPath); } catch { }
                }
            }
            catch (Exception ex)
            {
                System.Windows.MessageBox.Show($"设置自定义封面失败：{ex.Message}", "提示", MessageBoxButton.OK, MessageBoxImage.Warning);
            }
        }
    }

    private void BtnResetCover_Click(object sender, RoutedEventArgs e)
    {
        e.Handled = true;
        string oldPath = _settings.Current.CustomCoverImagePath ?? "";
        _settings.Current.CustomCoverImagePath = "";
        _settings.Save();
        LoadCustomCoverImage();
        if (!string.IsNullOrWhiteSpace(oldPath) && oldPath.StartsWith(_settings.DataDirectory, StringComparison.OrdinalIgnoreCase))
        {
            try { File.Delete(oldPath); } catch { }
        }
    }

    private void MinWindow_Click(object sender, RoutedEventArgs e)
    {
        PlayMinimizeToTaskbarAnimation(() =>
        {
            WindowState = WindowState.Minimized;
            ResetRootTransform();
            _closingAnimated = false;
        });
    }

    private void MaxWindow_Click(object sender, RoutedEventArgs e)
    {
        WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;
    }

    private void CloseWindow_Click(object sender, RoutedEventArgs e)
    {
        if (_settings.Current.MinimizeToTrayOnClose)
        {
            StopAllPcScreenWallStreams();
            PlayMinimizeToTrayAnimation(() =>
            {
                Hide();
                ResetRootTransform();
                _closingAnimated = false;
                _tray?.ShowMinimizedBalloon();
            });
        }
        else
        {
            ForceExit();
        }
    }

    private void ExitApp_Click(object sender, RoutedEventArgs e) => ForceExit();

    private bool _isExiting;

    public void ForceExit()
    {
        if (_isExiting) return;
        _isExiting = true;
        _allowClose = true;
        if (IsVisible && WindowState != WindowState.Minimized && !_closingAnimated)
        {
            PlayWindowCloseAnimation(FinishForceExit);
        }
        else
        {
            FinishForceExit();
        }
    }

    private void FinishForceExit()
    {
        StopAllPcScreenWallStreams();
        try { Hide(); } catch { }
        try { _statusTimer.Stop(); } catch { }
        try { _p2pPollTimer.Stop(); } catch { }
        try { _virtualKeyPad?.Close(); } catch { }
        try { _tray?.Dispose(); } catch { }

        // Hard-exit watchdog so a slow network/Kestrel socket can NEVER leave a zombie process behind
        _ = Task.Run(async () =>
        {
            await Task.Delay(2500).ConfigureAwait(false);
            Environment.Exit(0);
        });

        try { _exitAction(); } catch { }
        try { Close(); } catch { }
        try { System.Windows.Application.Current?.Shutdown(); } catch { }
        Environment.Exit(0);
    }

    protected override void OnClosing(System.ComponentModel.CancelEventArgs e)
    {
        if (!_allowClose && _settings.Current.MinimizeToTrayOnClose)
        {
            e.Cancel = true;
            StopAllPcScreenWallStreams();
            PlayMinimizeToTrayAnimation(() =>
            {
                Hide();
                ResetRootTransform();
                _closingAnimated = false;
                _tray?.ShowMinimizedBalloon();
            });
            return;
        }
        StopAllPcScreenWallStreams();
        base.OnClosing(e);
    }

    // ==================== PC SCREEN WALL (OTHER PCs ONLY, MULTI-QUALITY & 5~60FPS LIVE, EXCLUDES LOCAL PC) ====================

    private static readonly HttpClient _wallHttpClient = new(new SocketsHttpHandler
    {
        MaxConnectionsPerServer = 16,
        PooledConnectionLifetime = TimeSpan.FromMinutes(2),
        ConnectTimeout = TimeSpan.FromSeconds(4)
    })
    {
        Timeout = Timeout.InfiniteTimeSpan
    };

    private sealed class WallTileHandle
    {
        public required string Host;
        public required int Port;
        public required string DeviceId;
        public required string Auth;
        public required System.Windows.Controls.Image Img;
        public required System.Windows.Shapes.Ellipse Dot;
        public required TextBlock StatusTxt;
        public required bool CompactBadge;
        public CancellationTokenSource? StreamCts;
    }

    private readonly List<WallTileHandle> _activeWallTiles = new();
    private string _screenWallLayout = "grid2"; // single | grid2 | grid3 | list
    private string _screenWallQuality = "standard"; // low | standard | high | ultra
    private int _screenWallFps = 30; // 5 | 15 | 30 | 60
    private bool _screenWallPaused = false;

    private static string FormatWallQualityDisplay(string q) => q switch
    {
        "low" => AppI18n.T("流畅 360P"),
        "high" => AppI18n.T("高清 720P"),
        "ultra" => AppI18n.T("超清 1080P"),
        _ => AppI18n.T("标清 540P")
    };

    private static string FormatResolutionTag(int w, int h)
    {
        int maxDim = Math.Max(w, h);
        if (maxDim >= 1700) return "1080P";
        if (maxDim >= 1150) return "720P";
        if (maxDim >= 840) return "540P";
        return "360P";
    }

    private static string FormatWallThroughput(double bytesPerSec)
    {
        if (bytesPerSec >= 1024.0 * 1024.0)
            return $"{bytesPerSec / (1024.0 * 1024.0):0.0} MB/s";
        if (bytesPerSec >= 1024.0)
            return $"{bytesPerSec / 1024.0:0} KB/s";
        return "";
    }

    private void UpdateScreenWallControlBarsUi()
    {
        StylePillGroup(
            new[] { BtnWallLayoutSingle, BtnWallLayoutGrid2, BtnWallLayoutGrid3, BtnWallLayoutList },
            btn => string.Equals(btn.Tag?.ToString(), _screenWallLayout, StringComparison.OrdinalIgnoreCase));

        StylePillGroup(
            new[] { BtnWallQualLow, BtnWallQualStd, BtnWallQualHigh, BtnWallQualUltra },
            btn => string.Equals(btn.Tag?.ToString(), _screenWallQuality, StringComparison.OrdinalIgnoreCase));

        StylePillGroup(
            new[] { BtnWallFps5, BtnWallFps15, BtnWallFps30, BtnWallFps60 },
            btn => string.Equals(btn.Tag?.ToString(), _screenWallFps.ToString(), StringComparison.OrdinalIgnoreCase));

        if (BtnWallPause != null)
        {
            BtnWallPause.Content = _screenWallPaused ? AppI18n.T("恢复") : AppI18n.T("暂停");
        }
        if (LblScreenWallSubtitle != null)
        {
            string qLabel = FormatWallQualityDisplay(_screenWallQuality);
            string baseHint = AppI18n.T("实时监控其他电脑的桌面状态（仅显示其他电脑，不显示本机屏幕）");
            LblScreenWallSubtitle.Text = _screenWallPaused
                ? $"{AppI18n.T("已暂停预览")} · {qLabel} · {_screenWallFps} FPS"
                : $"{qLabel} · {_screenWallFps} FPS · {baseHint}";
        }
    }

    private static HashSet<string> CollectLocalHostAddresses()
    {
        var set = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "127.0.0.1", "::1", "localhost", "0.0.0.0"
        };
        try
        {
            foreach (var ni in System.Net.NetworkInformation.NetworkInterface.GetAllNetworkInterfaces())
            {
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address != null)
                    {
                        string ip = ua.Address.ToString();
                        int pct = ip.IndexOf('%');
                        if (pct > 0) ip = ip[..pct];
                        set.Add(ip);
                    }
                }
            }
        }
        catch { }
        return set;
    }

    private bool IsLocalMachineTarget(string? hostIp, string? deviceId, HashSet<string> localIps)
    {
        string cleanId = new string((deviceId ?? "").Where(char.IsDigit).ToArray());
        string myId = new string((_settings.Current.DeviceId ?? "").Where(char.IsDigit).ToArray());
        if (!string.IsNullOrEmpty(cleanId) && !string.IsNullOrEmpty(myId)
            && string.Equals(cleanId, myId, StringComparison.Ordinal))
        {
            return true;
        }
        string cleanHost = (hostIp ?? "").Trim().Trim('[', ']');
        int pct = cleanHost.IndexOf('%');
        if (pct > 0) cleanHost = cleanHost[..pct];
        if (string.IsNullOrEmpty(cleanHost)) return false;
        if (localIps.Contains(cleanHost)) return true;
        if (System.Net.IPAddress.TryParse(cleanHost, out var ip) && System.Net.IPAddress.IsLoopback(ip))
            return true;
        return false;
    }

    private void StopAllPcScreenWallStreams()
    {
        foreach (var tile in _activeWallTiles)
        {
            var cts = tile.StreamCts;
            tile.StreamCts = null;
            if (cts != null)
            {
                try { cts.Cancel(); } catch { }
                try { cts.Dispose(); } catch { }
            }
        }
    }

    private void RestartActiveWallTileStreamsInPlace()
    {
        StopAllPcScreenWallStreams();
        var scaling = (_screenWallQuality is "high" or "ultra")
            ? BitmapScalingMode.Fant
            : BitmapScalingMode.Linear;

        foreach (var tile in _activeWallTiles)
        {
            RenderOptions.SetBitmapScalingMode(tile.Img, scaling);
            if (_screenWallPaused)
            {
                tile.Dot.Fill = _dotAmber;
                tile.StatusTxt.Text = AppI18n.T("已暂停预览");
                continue;
            }
            var cts = new CancellationTokenSource();
            tile.StreamCts = cts;
            _ = RunPcScreenWallTileStreamAsync(
                tile.Host, tile.Port, tile.DeviceId, tile.Auth, _screenWallQuality, _screenWallFps,
                tile.CompactBadge, tile.Img, tile.Dot, tile.StatusTxt, cts.Token);
        }
    }

    private async Task RefreshScreenWallAsync()
    {
        try { await RefreshAllDevicesAsync(); } catch { }
        if (_currentPage == 8 && IsVisible && WindowState != WindowState.Minimized)
        {
            RebuildPcScreenWall();
        }
    }

    private void RefreshScreenWall_Click(object sender, RoutedEventArgs e)
    {
        _screenWallPaused = false;
        _ = RefreshScreenWallAsync();
    }

    private void ToggleScreenWallPause_Click(object sender, RoutedEventArgs e)
    {
        _screenWallPaused = !_screenWallPaused;
        UpdateScreenWallControlBarsUi();
        RestartActiveWallTileStreamsInPlace();
    }

    private void ScreenWallLayout_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string mode)
        {
            mode = mode.Trim().ToLowerInvariant();
            if (mode is not ("single" or "grid2" or "grid3" or "list")) mode = "grid2";
            _screenWallLayout = mode;
            _settings.Current.ScreenWallLayout = mode;
            _settings.Save();
            RebuildPcScreenWall();
            AnimateEntrance(ScreenWallGrid, 0, 10, 185);
        }
    }

    private void ScreenWallQuality_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string q)
        {
            string norm = ScreenWallCaptureService.NormalizeQuality(q);
            if (string.Equals(_screenWallQuality, norm, StringComparison.OrdinalIgnoreCase) && !_screenWallPaused) return;
            _screenWallQuality = norm;
            _screenWallPaused = false;
            _settings.Current.ScreenWallQuality = norm;
            _settings.Save();
            UpdateScreenWallControlBarsUi();
            RestartActiveWallTileStreamsInPlace();
        }
    }

    private void ScreenWallFps_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string fStr && int.TryParse(fStr, out int fps))
        {
            fps = fps switch { 5 => 5, 15 => 15, 60 => 60, _ => 30 };
            if (_screenWallFps == fps && !_screenWallPaused) return;
            _screenWallFps = fps;
            _screenWallPaused = false;
            _settings.Current.ScreenWallFps = fps;
            _settings.Save();
            UpdateScreenWallControlBarsUi();
            RestartActiveWallTileStreamsInPlace();
        }
    }

    private void AddScreenWallHost_Click(object sender, RoutedEventArgs e)
    {
        string rawHost = (TxtWallHostIp?.Text ?? "").Trim();
        string rawName = (TxtWallHostName?.Text ?? "").Trim();
        string rawAuth = (TxtWallHostAuth?.Text ?? "").Trim();
        if (string.IsNullOrWhiteSpace(rawHost))
        {
            System.Windows.MessageBox.Show(AppI18n.T("请先输入对方电脑 IP 或 9 位识别码"), "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }

        string hostPart = rawHost;
        string deviceIdPart = "";
        int port = 47991;

        // Detect pure 9-digit UltraLink Device ID (with optional spaces/dashes, no IPv4/IPv6 separators)
        string digitsOnly = new string(rawHost.Where(char.IsDigit).ToArray());
        if (!rawHost.Contains('.') && !rawHost.Contains(':') && digitsOnly.Length == 9)
        {
            deviceIdPart = digitsOnly;
            hostPart = "";
        }
        else if (hostPart.StartsWith('['))
        {
            int endB = hostPart.IndexOf(']');
            if (endB > 1)
            {
                string after = hostPart[(endB + 1)..];
                hostPart = hostPart[1..endB];
                if (after.StartsWith(':') && int.TryParse(after[1..], out int p) && p > 0 && p <= 65535) port = p;
            }
        }
        else if (hostPart.Count(c => c == ':') == 1)
        {
            int cIdx = hostPart.IndexOf(':');
            if (int.TryParse(hostPart[(cIdx + 1)..], out int p) && p > 0 && p <= 65535)
            {
                port = p;
                hostPart = hostPart[..cIdx];
            }
        }

        var localIps = CollectLocalHostAddresses();
        if (IsLocalMachineTarget(hostPart, deviceIdPart, localIps))
        {
            System.Windows.MessageBox.Show(AppI18n.T("屏幕墙仅显示其他电脑，不显示本机屏幕"), "NovaLink", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }

        var list = _settings.Current.ScreenWallHosts;
        var existing = list.FirstOrDefault(x =>
            (!string.IsNullOrEmpty(deviceIdPart) && string.Equals(new string((x.DeviceId ?? "").Where(char.IsDigit).ToArray()), deviceIdPart, StringComparison.Ordinal))
            || (!string.IsNullOrEmpty(hostPart) && string.Equals(x.Host, hostPart, StringComparison.OrdinalIgnoreCase)));
        string defaultLabel = !string.IsNullOrEmpty(deviceIdPart)
            ? $"PC {deviceIdPart[..3]} {deviceIdPart[3..6]} {deviceIdPart[6..9]}"
            : hostPart;
        if (existing != null)
        {
            if (!string.IsNullOrEmpty(rawName)) existing.Name = rawName;
            if (!string.IsNullOrEmpty(hostPart)) existing.Host = hostPart;
            if (!string.IsNullOrEmpty(deviceIdPart)) existing.DeviceId = deviceIdPart;
            existing.CoordPort = port;
            if (!string.IsNullOrEmpty(rawAuth)) existing.Auth = rawAuth;
        }
        else
        {
            list.Add(new ScreenWallHostItem
            {
                Name = string.IsNullOrEmpty(rawName) ? defaultLabel : rawName,
                Host = hostPart,
                DeviceId = deviceIdPart,
                CoordPort = port,
                Auth = rawAuth
            });
        }
        if (!string.IsNullOrEmpty(rawAuth))
        {
            if (!string.IsNullOrEmpty(deviceIdPart)) _settings.Current.RememberedPasswords[deviceIdPart] = rawAuth;
            if (!string.IsNullOrEmpty(hostPart)) _settings.Current.RememberedPasswords[hostPart] = rawAuth;
        }
        _settings.Save();
        if (TxtWallHostIp != null) TxtWallHostIp.Text = "";
        if (TxtWallHostName != null) TxtWallHostName.Text = "";
        if (TxtWallHostAuth != null) TxtWallHostAuth.Text = "";
        RebuildPcScreenWall();
    }

    private void RebuildPcScreenWall()
    {
        if (ScreenWallGrid == null || ScreenWallEmptyCard == null) return;
        StopAllPcScreenWallStreams();
        _activeWallTiles.Clear();
        ScreenWallGrid.Children.Clear();

        string savedLayout = (_settings.Current.ScreenWallLayout ?? "grid2").Trim().ToLowerInvariant();
        if (savedLayout is "single" or "grid2" or "grid3" or "list") _screenWallLayout = savedLayout;
        _screenWallQuality = ScreenWallCaptureService.NormalizeQuality(_settings.Current.ScreenWallQuality);
        _screenWallFps = _settings.Current.ScreenWallFps switch { 5 => 5, 15 => 15, 60 => 60, _ => 30 };

        ScreenWallGrid.Columns = _screenWallLayout switch
        {
            "single" => 1,
            "grid3" => 3,
            "list" => 1,
            _ => 2
        };
        UpdateScreenWallControlBarsUi();

        var localIps = CollectLocalHostAddresses();
        var targets = new List<(string Name, string Host, int Port, string DeviceId, string Auth, bool Removable)>();
        var seenKeys = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        // 1. Auto-discovered LAN PCs (strictly excluding this local PC!)
        foreach (var lan in _lanHosts)
        {
            if (lan.IsSelf || IsLocalMachineTarget(lan.LanIp, lan.DeviceId, localIps)) continue;
            string cleanId = new string((lan.DeviceId ?? "").Where(char.IsDigit).ToArray());
            string dedupeKey = !string.IsNullOrEmpty(cleanId) ? $"id:{cleanId}" : $"ip:{lan.LanIp}";
            if (string.IsNullOrWhiteSpace(lan.LanIp) && cleanId.Length != 9) continue;
            if (!seenKeys.Add(dedupeKey)) continue;
            if (!string.IsNullOrWhiteSpace(lan.LanIp)) seenKeys.Add($"ip:{lan.LanIp}");
            string savedPwd = "";
            if (!string.IsNullOrWhiteSpace(cleanId) && _settings.Current.RememberedPasswords.TryGetValue(cleanId, out var p1)) savedPwd = p1;
            else if (!string.IsNullOrWhiteSpace(lan.LanIp) && _settings.Current.RememberedPasswords.TryGetValue(lan.LanIp, out var p2)) savedPwd = p2;
            targets.Add((
                string.IsNullOrWhiteSpace(lan.HostName) ? (lan.LanIp ?? cleanId) : lan.HostName!,
                lan.LanIp ?? "",
                lan.CoordPort > 0 ? lan.CoordPort : 47991,
                cleanId,
                savedPwd,
                false
            ));
        }

        // 2. User-added remote PCs for Screen Wall (supports LAN IP, IPv6, and WAN 9-digit DeviceId!)
        foreach (var item in _settings.Current.ScreenWallHosts)
        {
            if (item == null) continue;
            string cleanHost = (item.Host ?? "").Trim();
            string cleanId = new string((item.DeviceId ?? "").Where(char.IsDigit).ToArray());
            // Auto-migrate legacy entries where a 9-digit DeviceId was stored in Host
            if (cleanId.Length != 9 && !cleanHost.Contains('.') && !cleanHost.Contains(':'))
            {
                string hostDigits = new string(cleanHost.Where(char.IsDigit).ToArray());
                if (hostDigits.Length == 9)
                {
                    cleanId = hostDigits;
                    cleanHost = "";
                }
            }
            if (string.IsNullOrWhiteSpace(cleanHost) && cleanId.Length != 9) continue;
            if (IsLocalMachineTarget(cleanHost, cleanId, localIps)) continue;
            string dedupeKey = cleanId.Length == 9 ? $"id:{cleanId}" : $"ip:{cleanHost}";
            if (!seenKeys.Add(dedupeKey)) continue;
            if (!string.IsNullOrWhiteSpace(cleanHost)) seenKeys.Add($"ip:{cleanHost}");

            string resolvedAuth = (item.Auth ?? "").Trim();
            if (string.IsNullOrEmpty(resolvedAuth) && cleanId.Length == 9
                && _settings.Current.RememberedPasswords.TryGetValue(cleanId, out var rp1))
            {
                resolvedAuth = rp1;
            }
            if (string.IsNullOrEmpty(resolvedAuth) && !string.IsNullOrEmpty(cleanHost)
                && _settings.Current.RememberedPasswords.TryGetValue(cleanHost, out var rp2))
            {
                resolvedAuth = rp2;
            }
            string displayName = !string.IsNullOrWhiteSpace(item.Name)
                ? item.Name.Trim()
                : (cleanId.Length == 9 ? $"PC {cleanId[..3]} {cleanId[3..6]} {cleanId[6..9]}" : cleanHost);
            targets.Add((
                displayName,
                cleanHost,
                item.CoordPort > 0 ? item.CoordPort : 47991,
                cleanId,
                resolvedAuth,
                true
            ));
        }

        if (LblScreenWallCount != null)
        {
            LblScreenWallCount.Text = AppI18n.ActiveLang switch
            {
                AppI18n.LangEn => $"{targets.Count} Remote PCs",
                AppI18n.LangZhTw => $"{targets.Count} 台其他電腦",
                AppI18n.LangJa => $"他PC {targets.Count}台",
                _ => $"{targets.Count} 台其他电脑"
            };
        }

        ScreenWallEmptyCard.Visibility = targets.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        if (targets.Count == 0) return;

        bool compactBadge = _screenWallLayout == "grid3";
        foreach (var t in targets)
        {
            var (tile, img, dot, statusTxt) = BuildPcScreenWallTile(t.Name, t.Host, t.Port, t.DeviceId, t.Auth, t.Removable, _screenWallLayout);
            ScreenWallGrid.Children.Add(tile);
            _activeWallTiles.Add(new WallTileHandle
            {
                Host = t.Host,
                Port = t.Port,
                DeviceId = t.DeviceId,
                Auth = t.Auth,
                Img = img,
                Dot = dot,
                StatusTxt = statusTxt,
                CompactBadge = compactBadge
            });
        }
        RestartActiveWallTileStreamsInPlace();
    }

    private (Border Tile, System.Windows.Controls.Image Img, System.Windows.Shapes.Ellipse Dot, TextBlock StatusTxt) BuildPcScreenWallTile(
        string name, string host, int port, string deviceId, string auth, bool removable, string layoutMode)
    {
        bool isList = layoutMode == "list";
        bool isSingle = layoutMode == "single";
        bool isGrid3 = layoutMode == "grid3";

        var card = new Border
        {
            CornerRadius = new CornerRadius(16),
            Background = (System.Windows.Media.Brush)Resources["BgCardBrush"],
            BorderBrush = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"],
            BorderThickness = new Thickness(1),
            Margin = isList || isSingle ? new Thickness(0, 0, 0, 12) : new Thickness(0, 0, 12, 12),
            ClipToBounds = true
        };
        card.MouseEnter += (_, _) => card.BorderBrush = (System.Windows.Media.Brush)Resources["AccentBrush"];
        card.MouseLeave += (_, _) => card.BorderBrush = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"];

        // Shared Live Preview Canvas
        var previewWrap = new Grid
        {
            Background = new SolidColorBrush(System.Windows.Media.Color.FromRgb(8, 13, 26)),
            ClipToBounds = true,
            Cursor = System.Windows.Input.Cursors.Hand
        };
        var img = new System.Windows.Controls.Image
        {
            // Single Cinema mode shows 100% of the remote screen including taskbar; compact tiles fill cleanly
            Stretch = isSingle ? Stretch.Uniform : Stretch.UniformToFill
        };
        RenderOptions.SetBitmapScalingMode(img,
            (_screenWallQuality is "high" or "ultra") ? BitmapScalingMode.Fant : BitmapScalingMode.Linear);
        previewWrap.Children.Add(img);

        // Specular Frosted Live Telemetry Pill (FPS · Resolution · Bitrate)
        var pill = new Border
        {
            Background = new SolidColorBrush(System.Windows.Media.Color.FromArgb(182, 8, 14, 28)),
            BorderBrush = new SolidColorBrush(System.Windows.Media.Color.FromArgb(88, 255, 255, 255)),
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(10),
            Padding = new Thickness(9, 3.5, 10, 3.5),
            HorizontalAlignment = System.Windows.HorizontalAlignment.Left,
            VerticalAlignment = VerticalAlignment.Top,
            Margin = new Thickness(10, 10, 0, 0)
        };
        var pillRow = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal };
        var dot = new System.Windows.Shapes.Ellipse
        {
            Width = 7,
            Height = 7,
            Fill = _dotAmber,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(0, 0, 6, 0)
        };
        var statusTxt = new TextBlock
        {
            Text = AppI18n.T("连接画面中..."),
            Foreground = System.Windows.Media.Brushes.White,
            FontSize = isGrid3 ? 10.5 : 11,
            FontWeight = FontWeights.SemiBold,
            VerticalAlignment = VerticalAlignment.Center
        };
        pillRow.Children.Add(dot);
        pillRow.Children.Add(statusTxt);
        pill.Child = pillRow;
        previewWrap.Children.Add(pill);

        previewWrap.MouseLeftButtonDown += async (_, _) =>
        {
            await StartDesktopStreamAsync(host, string.IsNullOrWhiteSpace(deviceId) ? null : deviceId, auth);
        };

        var actions = new StackPanel
        {
            Orientation = System.Windows.Controls.Orientation.Horizontal,
            HorizontalAlignment = System.Windows.HorizontalAlignment.Right,
            VerticalAlignment = VerticalAlignment.Center
        };
        var btnConn = new System.Windows.Controls.Button
        {
            Content = AppI18n.T("发起远控"),
            Style = (Style)Resources["GtPrimaryBtn"],
            Padding = isGrid3 ? new Thickness(10, 5, 10, 5) : new Thickness(14, 6, 14, 6),
            FontSize = isGrid3 ? 11.5 : 12
        };
        btnConn.Click += async (_, _) =>
        {
            await StartDesktopStreamAsync(host, string.IsNullOrWhiteSpace(deviceId) ? null : deviceId, auth);
        };
        actions.Children.Add(btnConn);

        if (removable)
        {
            var btnDel = new System.Windows.Controls.Button
            {
                Content = AppI18n.T("移除"),
                Style = (Style)Resources["GtGhostBtn"],
                Padding = new Thickness(10, 5, 10, 5),
                Margin = new Thickness(6, 0, 0, 0),
                FontSize = 11.5
            };
            btnDel.Click += (_, _) =>
            {
                _settings.Current.ScreenWallHosts.RemoveAll(x =>
                    (!string.IsNullOrEmpty(deviceId) && string.Equals(new string((x.DeviceId ?? "").Where(char.IsDigit).ToArray()), deviceId, StringComparison.Ordinal))
                    || (!string.IsNullOrEmpty(host) && string.Equals(x.Host, host, StringComparison.OrdinalIgnoreCase)));
                _settings.Save();
                RebuildPcScreenWall();
            };
            actions.Children.Add(btnDel);
        }

        if (isList)
        {
            var rowGrid = new Grid { Margin = new Thickness(12) };
            rowGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(224) });
            rowGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(16) });
            rowGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            rowGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var thumbFrame = new Border
            {
                Height = 126,
                CornerRadius = new CornerRadius(12),
                BorderBrush = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"],
                BorderThickness = new Thickness(1),
                ClipToBounds = true,
                Child = previewWrap
            };
            Grid.SetColumn(thumbFrame, 0);
            rowGrid.Children.Add(thumbFrame);

            var infoStack = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            infoStack.Children.Add(new TextBlock
            {
                Text = name,
                FontSize = 15.5,
                FontWeight = FontWeights.Bold,
                Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"],
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            infoStack.Children.Add(new TextBlock
            {
                Text = string.IsNullOrWhiteSpace(host)
                    ? $"ID {deviceId} · UltraLink P2P"
                    : (string.IsNullOrWhiteSpace(deviceId) ? $"{host}:{port}" : $"{host}:{port} · ID {deviceId}"),
                FontSize = 12,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                Margin = new Thickness(0, 4, 0, 0)
            });
            infoStack.Children.Add(new TextBlock
            {
                Text = AppI18n.T("点击预览画面即可一键发起 2K 120Hz 远控"),
                FontSize = 11.5,
                Foreground = (System.Windows.Media.Brush)Resources["AccentSoftTextBrush"],
                Margin = new Thickness(0, 8, 0, 0)
            });
            Grid.SetColumn(infoStack, 2);
            rowGrid.Children.Add(infoStack);

            Grid.SetColumn(actions, 3);
            rowGrid.Children.Add(actions);
            card.Child = rowGrid;
            return (card, img, dot, statusTxt);
        }

        // Cinema (single) / Grid-2 / Grid-3 Card Layout
        var rootGrid = new Grid();
        double previewHeight = isSingle ? 420 : (isGrid3 ? 156 : 220);
        rootGrid.RowDefinitions.Add(new RowDefinition { Height = new GridLength(previewHeight) });
        rootGrid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

        Grid.SetRow(previewWrap, 0);
        rootGrid.Children.Add(previewWrap);

        var footer = new Grid { Margin = new Thickness(14, 11, 14, 11) };
        var cardInfo = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 12, 0) };
        cardInfo.Children.Add(new TextBlock
        {
            Text = name,
            FontSize = isSingle ? 15.5 : (isGrid3 ? 13 : 14),
            FontWeight = FontWeights.Bold,
            Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"],
            TextTrimming = TextTrimming.CharacterEllipsis
        });
        cardInfo.Children.Add(new TextBlock
        {
            Text = string.IsNullOrWhiteSpace(host)
                ? $"ID {deviceId} · P2P"
                : (string.IsNullOrWhiteSpace(deviceId) ? $"{host}:{port}" : $"{host} · ID {deviceId}"),
            FontSize = isGrid3 ? 11 : 11.5,
            Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
            Margin = new Thickness(0, 2, 0, 0)
        });
        footer.Children.Add(cardInfo);
        footer.Children.Add(actions);

        Grid.SetRow(footer, 1);
        rootGrid.Children.Add(footer);

        card.Child = rootGrid;
        return (card, img, dot, statusTxt);
    }

    private async Task RunPcScreenWallTileStreamAsync(
        string host, int port, string deviceId, string auth, string quality, int targetFps, bool compactBadge,
        System.Windows.Controls.Image imgControl,
        System.Windows.Shapes.Ellipse dot,
        TextBlock statusTxt,
        CancellationToken ct)
    {
        string cleanId = new string((deviceId ?? "").Where(char.IsDigit).ToArray());
        bool hasDirectHost = !string.IsNullOrWhiteSpace(host);
        string urlHost = hasDirectHost && host.Contains(':') && !host.StartsWith('[') ? $"[{host}]" : host;
        string url = hasDirectHost
            ? $"http://{urlHost}:{port}/api/v1/screen-wall/stream?fps={targetFps}&quality={Uri.EscapeDataString(quality)}"
              + (!string.IsNullOrWhiteSpace(auth) ? "&auth=" + Uri.EscapeDataString(auth) : "")
            : "";

        int uiBusy = 0;

        while (!ct.IsCancellationRequested)
        {
            bool httpSucceeded = false;

            // Tier 1: Direct LAN / IPv6 HTTP MJPEG stream (up to 60Hz)
            if (hasDirectHost)
            {
                try
                {
                    using var reqCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                    reqCts.CancelAfter(cleanId.Length == 9 ? 2200 : 4000);
                    using var resp = await _wallHttpClient.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, reqCts.Token).ConfigureAwait(false);
                    if (resp.StatusCode is System.Net.HttpStatusCode.Unauthorized or System.Net.HttpStatusCode.Forbidden)
                    {
                        await Dispatcher.InvokeAsync(() =>
                        {
                            dot.Fill = _dotRed;
                            statusTxt.Text = resp.StatusCode == System.Net.HttpStatusCode.Unauthorized
                                ? AppI18n.T("需要访问密码")
                                : AppI18n.T("电脑已关闭远程权限");
                        });
                        return;
                    }
                    if (resp.IsSuccessStatusCode)
                    {
                        using var stream = await resp.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
                        var mjpeg = new FastMjpegReader(stream);
                        byte[] frameBuf = new byte[256 * 1024];
                        var swStats = Stopwatch.StartNew();
                        int fpsCount = 0;
                        long bytesWindow = 0;
                        int liveFps = targetFps;
                        double liveBps = 0;
                        bool markedLive = false;

                        while (!ct.IsCancellationRequested)
                        {
                            int contentLen = await mjpeg.ReadPartContentLengthAsync(ct).ConfigureAwait(false);
                            if (contentLen < 0) break;
                            if (contentLen == 0 || contentLen > 4 * 1024 * 1024) continue;
                            if (frameBuf.Length < contentLen) frameBuf = new byte[Math.Max(contentLen, frameBuf.Length * 2)];
                            if (!await mjpeg.ReadExactAsync(frameBuf, contentLen, ct).ConfigureAwait(false)) break;

                            BitmapImage? bmp = DecodeFrozenJpeg(frameBuf, contentLen, out int pixW, out int pixH);
                            if (bmp == null) continue;

                            httpSucceeded = true;
                            fpsCount++;
                            bytesWindow += contentLen;
                            long elapsedMs = swStats.ElapsedMilliseconds;
                            if (elapsedMs >= 1000)
                            {
                                liveFps = Math.Clamp((int)Math.Round(fpsCount * 1000.0 / elapsedMs), 1, 60);
                                liveBps = bytesWindow * 1000.0 / elapsedMs;
                                fpsCount = 0;
                                bytesWindow = 0;
                                swStats.Restart();
                            }

                            if (Interlocked.CompareExchange(ref uiBusy, 1, 0) == 0)
                            {
                                var frameToShow = bmp;
                                int showFps = liveFps;
                                string resTag = FormatResolutionTag(pixW, pixH);
                                string bwTag = !compactBadge ? FormatWallThroughput(liveBps) : "";
                                string label = string.IsNullOrEmpty(bwTag)
                                    ? $"LIVE {showFps} FPS · {resTag}"
                                    : $"LIVE {showFps} FPS · {resTag} · {bwTag}";
                                bool firstLive = !markedLive;
                                markedLive = true;
                                _ = Dispatcher.BeginInvoke(DispatcherPriority.Render, () =>
                                {
                                    try
                                    {
                                        imgControl.Source = frameToShow;
                                        if (firstLive) dot.Fill = _dotGreen;
                                        statusTxt.Text = label;
                                    }
                                    finally
                                    {
                                        Volatile.Write(ref uiBusy, 0);
                                    }
                                });
                            }
                        }
                    }
                }
                catch (OperationCanceledException) { break; }
                catch { }
            }

            if (ct.IsCancellationRequested) break;

            // Tier 2: UltraLink v7.2 Encrypted P2P UDP fallback for WAN Screen Wall (works across NAT/5G/remote PCs!)
            if (!httpSucceeded && cleanId.Length == 9)
            {
                bool authBlocked = await RunPcScreenWallWanUdpLoopAsync(
                    cleanId, host, auth, quality, targetFps, compactBadge, imgControl, dot, statusTxt, ct).ConfigureAwait(false);
                if (authBlocked || ct.IsCancellationRequested) break;
                try { await Task.Delay(3000, ct).ConfigureAwait(false); } catch { break; }
                continue;
            }

            try
            {
                await Dispatcher.InvokeAsync(() =>
                {
                    dot.Fill = _dotSlate;
                    statusTxt.Text = AppI18n.T("画面离线 / 需授权");
                });
                await Task.Delay(2500, ct).ConfigureAwait(false);
            }
            catch { break; }
        }
    }

    private static BitmapImage? DecodeFrozenJpeg(byte[] buf, int len, out int pixW, out int pixH)
    {
        pixW = 0;
        pixH = 0;
        try
        {
            using var ms = new MemoryStream(buf, 0, len, writable: false);
            var bi = new BitmapImage();
            bi.BeginInit();
            bi.CacheOption = BitmapCacheOption.OnLoad;
            bi.StreamSource = ms;
            bi.EndInit();
            bi.Freeze();
            pixW = bi.PixelWidth;
            pixH = bi.PixelHeight;
            return bi;
        }
        catch { return null; }
    }

    private async Task<bool> RunPcScreenWallWanUdpLoopAsync(
        string cleanId,
        string lanHint,
        string auth,
        string quality,
        int targetFps,
        bool compactBadge,
        System.Windows.Controls.Image imgControl,
        System.Windows.Shapes.Ellipse dot,
        TextBlock statusTxt,
        CancellationToken ct)
    {
        try
        {
            await Dispatcher.InvokeAsync(() =>
            {
                dot.Fill = _dotAmber;
                statusTxt.Text = AppI18n.T("P2P 穿透中...");
            });
        }
        catch { return false; }

        UltraLinkClientTransport? transport = null;
        try
        {
            transport = await _wan.PunchToRemoteDeviceAsync(
                cleanId,
                string.IsNullOrWhiteSpace(lanHint) ? null : lanHint,
                null,
                authSecret: auth,
                ct: ct).ConfigureAwait(false);
        }
        catch (OperationCanceledException) { return false; }
        catch
        {
            try
            {
                await Dispatcher.InvokeAsync(() =>
                {
                    dot.Fill = _dotSlate;
                    statusTxt.Text = AppI18n.T("异地 P2P 暂不可达");
                });
            }
            catch { }
            return false;
        }

        using var transportGuard = transport;
        uint connId = (uint)Random.Shared.Next(100000, int.MaxValue);
        SecureEnvelopeCipher? cipher = null;
        bool encryptOut = false;
        var kexTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        var pendingRpc = new System.Collections.Concurrent.ConcurrentDictionary<uint, TaskCompletionSource<(int Status, byte[] Body)>>();
        uint nextReqId = 1;

        void SendProtected(ReadOnlySpan<byte> inner)
        {
            var c = Volatile.Read(ref cipher);
            if (Volatile.Read(ref encryptOut) && c != null)
            {
                transportGuard.Send(c.Encrypt(inner));
            }
            else
            {
                transportGuard.Send(inner);
            }
        }

        var rel = new ReliableUdpChannel(connId, raw => SendProtected(raw), (msgType, data) =>
        {
            if (msgType == UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP)
            {
                kexTcs.TrySetResult(Encoding.UTF8.GetString(data));
                return;
            }
            if (msgType == UltraLinkProtocol.MSG_RPC_RESP && data.Length >= 7)
            {
                uint rid = System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(data.AsSpan(0, 4));
                int st = System.Buffers.Binary.BinaryPrimitives.ReadUInt16BigEndian(data.AsSpan(4, 2));
                byte[] body = data[7..];
                if (pendingRpc.TryRemove(rid, out var tcs))
                {
                    tcs.TrySetResult((st, body));
                }
            }
        });
        rel.UpdateRtt(transportGuard.InitialRttMs);

        using var loopCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        var lct = loopCts.Token;

        var rxTask = Task.Run(async () =>
        {
            byte[] buf = new byte[65536];
            System.Net.EndPoint any = transportGuard.Socket.AddressFamily == System.Net.Sockets.AddressFamily.InterNetworkV6
                ? new System.Net.IPEndPoint(System.Net.IPAddress.IPv6Any, 0)
                : new System.Net.IPEndPoint(System.Net.IPAddress.Any, 0);
            while (!lct.IsCancellationRequested)
            {
                try
                {
                    var r = await transportGuard.Socket.ReceiveFromAsync(buf, System.Net.Sockets.SocketFlags.None, any, lct).ConfigureAwait(false);
                    int off = 0, len = r.ReceivedBytes;
                    byte[] pktBuf = buf;
                    if (transportGuard.RelayRoomHash != null)
                    {
                        if (len < 24 || System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(0, 4)) != UltraLinkProtocol.MAGIC_RELAY) continue;
                        if (!pktBuf.AsSpan(4, 16).SequenceEqual(transportGuard.RelayRoomHash)) continue;
                        off = 20;
                        len -= 20;
                    }
                    else if (len >= 24 && System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(0, 4)) == UltraLinkProtocol.MAGIC_RELAY)
                    {
                        off = 20;
                        len -= 20;
                    }
                    if (len < 8) continue;

                    uint outerMagic = System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(off, 4));
                    var curCipher = Volatile.Read(ref cipher);
                    if (outerMagic == UltraLinkProtocol.MAGIC_SECURE)
                    {
                        if (curCipher == null) continue;
                        byte[]? plain = curCipher.Decrypt(pktBuf.AsSpan(off, len));
                        if (plain == null || plain.Length < 8) continue;
                        pktBuf = plain;
                        off = 0;
                        len = plain.Length;
                    }
                    else if (Volatile.Read(ref encryptOut))
                    {
                        continue;
                    }

                    uint magic = System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(off, 4));
                    uint pktConn = System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(off + 4, 4));
                    if (pktConn != connId) continue;

                    if (magic == UltraLinkProtocol.MAGIC_REL_CTRL) rel.HandleIncomingCtrl(pktBuf.AsSpan(off, len));
                    else if (magic == UltraLinkProtocol.MAGIC_REL_ACK) rel.HandleIncomingAck(pktBuf.AsSpan(off, len));
                }
                catch { break; }
            }
        });

        var pumpTask = Task.Run(async () =>
        {
            long lastKaMs = Environment.TickCount64;
            while (!lct.IsCancellationRequested)
            {
                try { await Task.Delay(20, lct).ConfigureAwait(false); } catch { break; }
                rel.PumpRetransmits();
                long now = Environment.TickCount64;
                if (now - lastKaMs >= 3800)
                {
                    lastKaMs = now;
                    SendProtected(UltraLinkProtocol.BuildKeepalivePacket(false, connId, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()));
                }
            }
        });

        try
        {
            // Mandatory UltraLink v7.2 ECDH P-256 + HKDF-SHA256 M7SE Key Exchange (KEX3)
            var (cliEc, cliPubHex) = SignalingCrypto.CreateEphemeralP256KeyPair();
            using var _ecDispose = cliEc;
            string cNonceHex = Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
            long kexTs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            string effSecret = (auth ?? "").Trim();
            string kexProof = string.IsNullOrEmpty(effSecret)
                ? ""
                : SignalingCrypto.ComputeKex3AuthProofHex(effSecret, connId, cNonceHex, cliPubHex, kexTs);

            rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_REQ, Encoding.UTF8.GetBytes(System.Text.Json.JsonSerializer.Serialize(new
            {
                proto = 3,
                clientId = _settings.Current.DeviceId,
                clientNonce = cNonceHex,
                clientPub = cliPubHex,
                authProof = kexProof,
                ts = kexTs
            })));

            string kexRespStr;
            using (var kexCts = CancellationTokenSource.CreateLinkedTokenSource(ct))
            {
                kexCts.CancelAfter(3500);
                kexRespStr = await kexTcs.Task.WaitAsync(kexCts.Token).ConfigureAwait(false);
            }

            using var kexDoc = System.Text.Json.JsonDocument.Parse(kexRespStr);
            var kr = kexDoc.RootElement;
            if (!kr.TryGetProperty("ok", out var okEl) || !okEl.GetBoolean())
            {
                await Dispatcher.InvokeAsync(() => { dot.Fill = _dotRed; statusTxt.Text = AppI18n.T("需要访问密码"); });
                return true;
            }
            if (!kr.TryGetProperty("proto", out var pEl) || pEl.GetInt32() != 3) return false;
            string hNonce = kr.GetProperty("hostNonce").GetString() ?? "";
            string hPub = kr.GetProperty("hostPub").GetString() ?? "";
            string hProof = kr.GetProperty("hostProof").GetString() ?? "";
            byte[]? shared32 = SignalingCrypto.DeriveP256SharedSecret(cliEc, hPub);
            if (shared32 == null) return false;

            string matchedSecret = string.IsNullOrEmpty(effSecret) ? "lan-open" : effSecret;
            byte[] sessKey = SignalingCrypto.DerivePfsSessionKey(shared32, matchedSecret, connId, cNonceHex, hNonce, cliPubHex, hPub);
            string expHostProof = SignalingCrypto.ComputeHost3ProofHex(sessKey, cNonceHex, hNonce, cliPubHex, hPub);
            if (!string.Equals(hProof, expHostProof, StringComparison.OrdinalIgnoreCase))
            {
                await Dispatcher.InvokeAsync(() => { dot.Fill = _dotRed; statusTxt.Text = AppI18n.T("需要访问密码"); });
                return true;
            }

            string liveAuth = kr.TryGetProperty("authToken", out var tokEl) && !string.IsNullOrWhiteSpace(tokEl.GetString())
                ? tokEl.GetString()!
                : effSecret;

            Volatile.Write(ref cipher, new SecureEnvelopeCipher(sessKey, connId, isHost: false));
            Volatile.Write(ref encryptOut, true);

            int uiBusy = 0;
            bool markedLive = false;
            int consecutiveFails = 0;
            var swStats = Stopwatch.StartNew();
            int fpsCount = 0;
            long bytesWindow = 0;
            int liveFps = Math.Min(targetFps, 15);
            double liveBps = 0;
            string routeLabel = transportGuard.RouteTag.Contains("IPv6", StringComparison.OrdinalIgnoreCase) ? "IPv6 P2P" : "P2P";

            while (!ct.IsCancellationRequested)
            {
                long frameStart = Environment.TickCount64;
                uint rid = nextReqId++;
                var tcs = new TaskCompletionSource<(int Status, byte[] Body)>(TaskCreationOptions.RunContinuationsAsynchronously);
                pendingRpc[rid] = tcs;

                string reqPath = $"/api/v1/screen-wall/frame?quality={Uri.EscapeDataString(quality)}&wan=1&fps={Math.Clamp(targetFps, 1, 60)}";
                byte[] jBytes = Encoding.UTF8.GetBytes(System.Text.Json.JsonSerializer.Serialize(new
                {
                    path = reqPath,
                    auth = liveAuth,
                    acctAuth = "",
                    body = ""
                }));
                byte[] wire = new byte[4 + jBytes.Length];
                System.Buffers.Binary.BinaryPrimitives.WriteUInt32BigEndian(wire.AsSpan(0, 4), rid);
                Buffer.BlockCopy(jBytes, 0, wire, 4, jBytes.Length);
                rel.SendMessage(UltraLinkProtocol.MSG_RPC_REQ, wire);

                (int Status, byte[] Body) rpcRes;
                try
                {
                    using var rpcCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                    rpcCts.CancelAfter(4800);
                    rpcRes = await tcs.Task.WaitAsync(rpcCts.Token).ConfigureAwait(false);
                }
                catch (OperationCanceledException)
                {
                    pendingRpc.TryRemove(rid, out _);
                    if (ct.IsCancellationRequested) break;
                    consecutiveFails++;
                    if (consecutiveFails >= 3) break;
                    continue;
                }

                if (rpcRes.Status == 401)
                {
                    await Dispatcher.InvokeAsync(() => { dot.Fill = _dotRed; statusTxt.Text = AppI18n.T("需要访问密码"); });
                    return true;
                }
                if (rpcRes.Status == 403)
                {
                    await Dispatcher.InvokeAsync(() => { dot.Fill = _dotRed; statusTxt.Text = AppI18n.T("电脑已关闭远程权限"); });
                    return true;
                }

                if (rpcRes.Status == 200 && rpcRes.Body.Length > 128)
                {
                    BitmapImage? bmp = DecodeFrozenJpeg(rpcRes.Body, rpcRes.Body.Length, out int pixW, out int pixH);
                    if (bmp != null)
                    {
                        consecutiveFails = 0;
                        fpsCount++;
                        bytesWindow += rpcRes.Body.Length;
                        long elapsedMs = swStats.ElapsedMilliseconds;
                        if (elapsedMs >= 800)
                        {
                            liveFps = Math.Clamp((int)Math.Round(fpsCount * 1000.0 / elapsedMs), 1, 60);
                            liveBps = bytesWindow * 1000.0 / elapsedMs;
                            fpsCount = 0;
                            bytesWindow = 0;
                            swStats.Restart();
                        }

                        if (Interlocked.CompareExchange(ref uiBusy, 1, 0) == 0)
                        {
                            var frameToShow = bmp;
                            int showFps = liveFps;
                            string resTag = FormatResolutionTag(pixW, pixH);
                            string bwTag = !compactBadge ? FormatWallThroughput(liveBps) : "";
                            string label = string.IsNullOrEmpty(bwTag)
                                ? $"LIVE {showFps} FPS · {resTag} · {routeLabel}"
                                : $"LIVE {showFps} FPS · {resTag} · {bwTag} · {routeLabel}";
                            bool firstLive = !markedLive;
                            markedLive = true;
                            _ = Dispatcher.BeginInvoke(DispatcherPriority.Render, () =>
                            {
                                try
                                {
                                    imgControl.Source = frameToShow;
                                    if (firstLive) dot.Fill = _dotGreen;
                                    statusTxt.Text = label;
                                }
                                finally
                                {
                                    Volatile.Write(ref uiBusy, 0);
                                }
                            });
                        }
                    }
                    else
                    {
                        consecutiveFails++;
                    }
                }
                else
                {
                    consecutiveFails++;
                    if (consecutiveFails >= 4) break;
                }

                int cappedFps = Math.Clamp(targetFps, 1, 60);
                int waitMs = Math.Max(0, (1000 / cappedFps) - (int)(Environment.TickCount64 - frameStart));
                if (waitMs > 0) { try { await Task.Delay(waitMs, ct).ConfigureAwait(false); } catch { break; } }
            }
            return false;
        }
        catch { return false; }
        finally
        {
            try { rel.SendMessage(UltraLinkProtocol.MSG_CLOSE, Array.Empty<byte>()); } catch { }
            loopCts.Cancel();
            try { await rxTask.WaitAsync(TimeSpan.FromMilliseconds(350)).ConfigureAwait(false); } catch { }
            try { await pumpTask.WaitAsync(TimeSpan.FromMilliseconds(350)).ConfigureAwait(false); } catch { }
            Volatile.Read(ref cipher)?.Dispose();
        }
    }

    /// <summary>
    /// High-throughput buffered MJPEG parser (eliminates per-byte async ReadAsync state-machine overhead at 60fps).
    /// </summary>
    private sealed class FastMjpegReader
    {
        private readonly Stream _stream;
        private readonly byte[] _buf = new byte[65536];
        private readonly byte[] _line = new byte[256];
        private int _pos;
        private int _len;

        public FastMjpegReader(Stream stream) => _stream = stream;

        private async ValueTask<bool> RefillAsync(CancellationToken ct)
        {
            _pos = 0;
            _len = await _stream.ReadAsync(_buf.AsMemory(0, _buf.Length), ct).ConfigureAwait(false);
            return _len > 0;
        }

        public async ValueTask<int> ReadPartContentLengthAsync(CancellationToken ct)
        {
            int contentLength = 0;
            bool sawHeader = false;
            while (true)
            {
                int lineLen = 0;
                while (true)
                {
                    if (_pos >= _len && !await RefillAsync(ct).ConfigureAwait(false))
                        return -1;
                    byte b = _buf[_pos++];
                    if (b == (byte)'\n') break;
                    if (b != (byte)'\r' && lineLen < _line.Length) _line[lineLen++] = b;
                }
                if (lineLen == 0)
                {
                    if (sawHeader && contentLength > 0) return contentLength;
                    continue;
                }
                sawHeader = true;
                if (lineLen > 15
                    && (_line[0] == (byte)'C' || _line[0] == (byte)'c')
                    && (_line[8] == (byte)'L' || _line[8] == (byte)'l'))
                {
                    string s = Encoding.ASCII.GetString(_line, 0, lineLen).Trim();
                    if (s.StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase))
                    {
                        int.TryParse(s[15..].Trim(), out contentLength);
                    }
                }
            }
        }

        public async ValueTask<bool> ReadExactAsync(byte[] dst, int count, CancellationToken ct)
        {
            int off = 0;
            while (off < count)
            {
                int avail = _len - _pos;
                if (avail > 0)
                {
                    int take = Math.Min(avail, count - off);
                    Buffer.BlockCopy(_buf, _pos, dst, off, take);
                    _pos += take;
                    off += take;
                    continue;
                }
                if (count - off >= _buf.Length)
                {
                    int r = await _stream.ReadAsync(dst.AsMemory(off, count - off), ct).ConfigureAwait(false);
                    if (r <= 0) return false;
                    off += r;
                }
                else
                {
                    if (!await RefillAsync(ct).ConfigureAwait(false)) return false;
                }
            }
            return true;
        }
    }
}
