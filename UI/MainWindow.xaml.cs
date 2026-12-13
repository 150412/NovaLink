using System.Diagnostics;
using System.Net.Http;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using MoonShineLink.Config;
using MoonShineLink.Services;

namespace MoonShineLink.UI;

public partial class MainWindow : Window
{
    private readonly SettingsStore _settings;
    private readonly EmbeddedRuntimeExtractor _extractor;
    private readonly SunshineHostManager _sunshine;
    private readonly EasyTierManager _easyTier;
    private readonly IntranetTunnelService _tunnel;
    private readonly PairingCoordinatorService _coordinator;
    private readonly LanDiscoveryService _discovery;
    private readonly MoonlightDesktopClient _client;
    private readonly FileTransferService _transfers;
    private readonly Action _exitAction;

    private readonly DispatcherTimer _statusTimer;
    private readonly DispatcherTimer _p2pPollTimer;
    private readonly DispatcherTimer _screenWallTimer;
    private readonly HttpClient _previewHttp = new() { Timeout = TimeSpan.FromMilliseconds(1600) };
    private readonly Dictionary<string, System.Windows.Controls.Image> _screenWallImgMap = new();
    private readonly Dictionary<string, TextBlock> _screenWallMetaMap = new();
    private readonly List<CommunityRelayNode> _communityRelays;
    private bool _screenWallEnabled = true;
    private bool _screenWallBusy = false;

    private List<DiscoveredLanHost> _lanHosts = new();
    private List<PairedSunshineClient> _pairedClients = new();
    private DeviceCardModel? _selectedDevice;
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
        public bool IsSelf { get; set; }
        public bool IsPc => OsType.Contains("Win", StringComparison.OrdinalIgnoreCase)
                            || OsType.Contains("PC", StringComparison.OrdinalIgnoreCase)
                            || OsType.Contains("Mac", StringComparison.OrdinalIgnoreCase)
                            || OsType.Contains("Linux", StringComparison.OrdinalIgnoreCase);
        public DateTime LastSeenUtc { get; set; } = DateTime.UtcNow;
    }

    public MainWindow(
        SettingsStore settings,
        EmbeddedRuntimeExtractor extractor,
        SunshineHostManager sunshine,
        EasyTierManager easyTier,
        IntranetTunnelService tunnel,
        PairingCoordinatorService coordinator,
        LanDiscoveryService discovery,
        MoonlightDesktopClient client,
        FileTransferService transfers,
        Action exitAction)
    {
        _settings = settings;
        _extractor = extractor;
        _sunshine = sunshine;
        _easyTier = easyTier;
        _tunnel = tunnel;
        _coordinator = coordinator;
        _discovery = discovery;
        _client = client;
        _transfers = transfers;
        _exitAction = exitAction;
        _communityRelays = SystemIntegrationService.GetCommunityRelayNodes();

        InitializeComponent();

        _tray = new TrayIconManager(
            _settings,
            showWindow: () => Dispatcher.Invoke(() =>
            {
                Show();
                WindowState = WindowState.Normal;
                Activate();
            }),
            copyInvite: () => Dispatcher.Invoke(CopyInviteToClipboard),
            exitApp: () => Dispatcher.Invoke(ForceExit)
        );
        _tray.Initialize();

        _transfers.RecordsChanged += () => Dispatcher.BeginInvoke(RefreshTransfersUi);
        _coordinator.DevicesUpdated += () => Dispatcher.BeginInvoke(() => _ = RefreshAllDevicesAsync());
        _coordinator.PasscodeAutoRotated += () => Dispatcher.BeginInvoke(RefreshAssistPasscodeDisplay);
        _coordinator.VirtualDisplayStateChanged += () => Dispatcher.BeginInvoke(RefreshDisplayUi);
        _sunshine.StateChanged += () => Dispatcher.BeginInvoke(() => { UpdateStatusPills(); RefreshDisplayUi(); UpdateControlledHeroUi(); });
        _easyTier.StateChanged += () => Dispatcher.BeginInvoke(() => { UpdateStatusPills(); RefreshTunnelUi(); });
        _easyTier.AccountPeersUpdated += () => Dispatcher.BeginInvoke(() => { RenderDevicesAndHomeUi(); _ = RefreshScreenWallAsync(); });
        _tunnel.StateChanged += () => Dispatcher.BeginInvoke(() => { UpdateStatusPills(); RefreshTunnelUi(); RefreshQrVisual(); });

        ApplyTheme(string.Equals(_settings.Current.ThemeMode, "dark", StringComparison.OrdinalIgnoreCase));
        LoadAllSettingsToUi();
        RefreshAccountUi();
        HighlightRelayRegionPills();
        SwitchPage(0);
        SwitchSettingsTab(0);
        _initializing = false;

        _statusTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _statusTimer.Tick += (_, _) => { UpdateStatusPills(); UpdateControlledHeroUi(); };
        _statusTimer.Start();

        _p2pPollTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(4) };
        _p2pPollTimer.Tick += async (_, _) => await PollEasyTierStatusAsync();
        _p2pPollTimer.Start();

        _screenWallTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(1800) };
        _screenWallTimer.Tick += async (_, _) => await RefreshScreenWallAsync();
        _screenWallTimer.Start();

        UpdateStatusPills();
        UpdateControlledHeroUi();
        RefreshDisplayUi();
        RefreshTransfersUi();
        RenderCommunityRelaysUi();
        RenderPortForwardRulesUi();
        RenderWolDevicesUi();
        _ = RefreshAllDevicesAsync();
        _ = PollEasyTierStatusAsync();
        _ = RefreshScreenWallAsync();
    }

    // ==================== THEME ENGINE (NETEASE UU BLUE-WHITE <-> OBSIDIAN BLUE DARK) ====================

    private void ApplyTheme(bool dark)
    {
        if (dark)
        {
            Resources["BgWindowBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(11, 17, 30));
            Resources["BgCardBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(20, 29, 47));
            Resources["BgSubCardBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(15, 23, 38));
            Resources["RailBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(16, 24, 40));
            Resources["PillBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(22, 33, 54));
            Resources["BorderSubtleBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(38, 53, 82));
            Resources["DividerBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(30, 42, 66));
            Resources["TextPrimaryBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(241, 245, 249));
            Resources["TextSecondaryBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(148, 163, 184));
            Resources["InputBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(13, 20, 34));
            Resources["AccentBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(36, 134, 255));
            Resources["AccentHoverBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(22, 119, 255));
            Resources["AccentSoftBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(23, 44, 79));
            Resources["AccentSoftTextBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(110, 179, 255));
            Resources["DangerSoftBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(69, 24, 28));
            Resources["DangerTextBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(252, 165, 165));
            BtnTopTheme.Content = "☀";
        }
        else
        {
            Resources["BgWindowBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(245, 247, 250));
            Resources["BgCardBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(255, 255, 255));
            Resources["BgSubCardBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(247, 249, 252));
            Resources["RailBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(255, 255, 255));
            Resources["PillBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(255, 255, 255));
            Resources["BorderSubtleBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(229, 233, 242));
            Resources["DividerBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(238, 241, 246));
            Resources["TextPrimaryBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(29, 33, 41));
            Resources["TextSecondaryBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(134, 144, 156));
            Resources["InputBgBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(247, 248, 250));
            Resources["AccentBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(22, 119, 255));
            Resources["AccentHoverBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(9, 88, 217));
            Resources["AccentSoftBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(237, 244, 255));
            Resources["AccentSoftTextBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(22, 119, 255));
            Resources["DangerSoftBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(255, 241, 240));
            Resources["DangerTextBrush"] = new SolidColorBrush(System.Windows.Media.Color.FromRgb(245, 63, 63));
            BtnTopTheme.Content = "🌙";
        }
        HighlightThemePills();
        HighlightRailButtons();
        HighlightSettingsTabButtons();
    }

    // ==================== INITIALIZATION & SETTINGS SYNC ====================

    private void LoadAllSettingsToUi()
    {
        var c = _settings.Current;

        // Sidebar + Hero identity
        LblSidebarHostName.Text = c.EffectiveDeviceName;
        LblSidebarDeviceId.Text = $"识别码 {c.FormattedDeviceId}";
        LblHomeDeviceId.Text = c.FormattedDeviceId;

        // Assist page
        SwAllowIncoming.IsChecked = c.AllowIncomingRemote;
        TxtDeviceId.Text = c.FormattedDeviceId;
        RefreshAssistPasscodeDisplay();
        LblFixedPassState.Text = string.IsNullOrWhiteSpace(c.FixedPassword) ? "未设置" : "已启用固定密码";
        CmbQuality.SelectedIndex = Math.Clamp(c.DefaultQualityIndex, 0, 4);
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
        UpdateHomeFeatureCardsUi();

        // WOL & Terminal pages
        string primaryMac = SystemIntegrationService.GetPrimaryMacAddress();
        LblWolPageLocalMac.Text = primaryMac;
        SwWolPreventSleep.IsChecked = c.PreventSleep;
        SwWolLidClose.IsChecked = c.PreventSleepOnLidClose;
        SwTermAllowMobile.IsChecked = c.AllowRemoteTerminal;

        // Settings -> Tab 0 (常规)
        TxtSetDeviceName.Text = c.EffectiveDeviceName;
        SwLaunchOnStartup.IsChecked = SystemIntegrationService.IsLaunchOnStartupEnabled();
        LblSetReceiveFolder.Text = c.EffectiveReceiveFolder;
        LblTransferFolderHint.Text = $"接收文件夹：{c.EffectiveReceiveFolder}";
        SwMinimizeToTray.IsChecked = c.MinimizeToTrayOnClose;

        // Settings -> Tab 1 (外观画面)
        HighlightFpsPills();
        SwAutoFullscreen.IsChecked = c.AutoFullscreenOnConnect;
        HighlightThemePills();
        SwPrivacyBlackScreen.IsChecked = c.PrivacyBlackScreen;

        // Settings -> Tab 2 (操控)
        SwRunAsAdmin.IsChecked = c.RunAsAdminForGameInput;
        UpdateAdminPrivilegeUi();
        SliderMouseSens.Value = Math.Clamp(c.MouseSensitivityPercent, 50, 200);
        LblMouseSensVal.Text = $"{(int)SliderMouseSens.Value}%";
        HighlightHotkeyPrefixPills();

        // Settings -> Tab 3 (安全)
        TxtFixedPassword.Text = c.FixedPassword;
        SwSecAllowIncoming.IsChecked = c.AllowIncomingRemote;
        SwSecLanNoPass.IsChecked = c.AllowLanPasswordless;
        SwSecAutoLock.IsChecked = c.AutoLockOnDisconnect;
        SwSecAllowFiles.IsChecked = c.AllowFileTransfer;
        SwSecAllowAudio.IsChecked = c.AllowAudio;
        SwSecAllowPower.IsChecked = c.AllowRemotePower;
        SwSecAllowTerm.IsChecked = c.AllowRemoteTerminal;

        // Settings -> Tab 4 (网络)
        SwNetLanDiscover.IsChecked = c.EnableLanDiscovery;
        SwNetP2pHost.IsChecked = c.EnableP2pHost;
        HighlightProtoPills();
        SwNetPreventSleep.IsChecked = c.PreventSleep;
        SwNetLidClose.IsChecked = c.PreventSleepOnLidClose;

        // Settings -> Tab 5 (内置双端虚拟网卡 VPN 中心)
        RefreshTunnelUi();

        SwUseCustomRelay.IsChecked = c.UseCustomRelay;
        TxtCustomRelayAddr.Text = c.CustomRelayAddress;
        TxtRelayServers.Text = c.P2pRelayServers;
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
        if (LblHomePasscode != null) LblHomePasscode.Text = txt;
    }

    private void RefreshQrVisual()
    {
        try
        {
            string url = _coordinator.BuildConnectUrl();
            var bmp = QrMatrixGenerator.RenderWpfBitmap(url, pixelsPerModule: 8, quietModules: 4);
            QrImage.Source = bmp;
            if (HomeQrImage != null) HomeQrImage.Source = bmp;
        }
        catch (Exception ex)
        {
            AppendLog("二维码生成异常: " + ex.Message);
        }
    }

    // ==================== NAVIGATION ====================

    private void SwitchPage(int idx)
    {
        _currentPage = idx;
        PageHome.Visibility = idx == 0 ? Visibility.Visible : Visibility.Collapsed;
        PageDevices.Visibility = idx == 1 ? Visibility.Visible : Visibility.Collapsed;
        PageAssist.Visibility = idx == 2 ? Visibility.Visible : Visibility.Collapsed;
        PageTransfer.Visibility = idx == 3 ? Visibility.Visible : Visibility.Collapsed;
        PageVirtualDisplay.Visibility = idx == 4 ? Visibility.Visible : Visibility.Collapsed;
        PageWol.Visibility = idx == 5 ? Visibility.Visible : Visibility.Collapsed;
        PageTerminal.Visibility = idx == 6 ? Visibility.Visible : Visibility.Collapsed;
        PageSettings.Visibility = idx == 7 ? Visibility.Visible : Visibility.Collapsed;

        // Top center shows live status pill normally, or 8-tab Settings bar on Settings page
        TopStatusPill.Visibility = idx == 7 ? Visibility.Collapsed : Visibility.Visible;
        TopSettingsBar.Visibility = idx == 7 ? Visibility.Visible : Visibility.Collapsed;

        HighlightRailButtons();

        if (idx == 0 || idx == 1) _ = RefreshAllDevicesAsync();
        if (idx == 4 || idx == 7) RefreshDisplayUi();
        if (idx == 3) RefreshTransfersUi();
        if (idx == 5) RenderWolDevicesUi();
    }

    private void HighlightRailButtons()
    {
        var softBg = (System.Windows.Media.Brush)Resources["AccentSoftBrush"];
        var activeFg = (System.Windows.Media.Brush)Resources["AccentSoftTextBrush"];
        var idleFg = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"];
        System.Windows.Controls.Button[] btns = { RailBtn0, RailBtn1, RailBtn2, RailBtn3, RailBtn4, RailBtn5, RailBtn6, RailBtn7 };
        for (int i = 0; i < btns.Length; i++)
        {
            bool active = i == _currentPage;
            btns[i].Background = active ? softBg : System.Windows.Media.Brushes.Transparent;
            btns[i].Foreground = active ? activeFg : idleFg;
            btns[i].FontWeight = active ? FontWeights.Bold : FontWeights.Normal;
        }
    }

    private void SwitchSettingsTab(int tabIdx)
    {
        _currentSettingsTab = tabIdx;
        UIElement[] panels = { SetPanel0, SetPanel1, SetPanel2, SetPanel3, SetPanel4, SetPanel5, SetPanel6, SetPanel7 };
        for (int i = 0; i < panels.Length; i++)
        {
            panels[i].Visibility = i == tabIdx ? Visibility.Visible : Visibility.Collapsed;
        }
        string[] subs =
        {
            "常规基础配置：设备名、开机自启与接收目录",
            "画质帧率、主题外观、显卡硬编与虚拟屏隐私策略",
            "虚拟按键盘、鼠标灵敏度与快捷键映射",
            "访问密码、自动锁屏、传输权限与已配对设备安全管控",
            "局域网发现、传输协议、远程开机 WoL 与防休眠",
            "内置双端同网段虚拟网卡 VPN（电脑 Wintun + 手机 VpnService 10.144.88.0/24 直连）",
            "自定义 TCP / UDP 端口转发规则",
            "月光闪连内核版本信息与实时运行日志"
        };
        LblSettingsSubtitle.Text = subs[Math.Clamp(tabIdx, 0, subs.Length - 1)];
        HighlightSettingsTabButtons();

        if (tabIdx == 1) RefreshDisplayUi();
        if (tabIdx == 3) _ = RefreshPairedCountAsync();
        if (tabIdx == 5) RefreshTunnelUi();
        if (tabIdx == 6) RenderPortForwardRulesUi();
    }

    private void HighlightSettingsTabButtons()
    {
        var accent = (System.Windows.Media.Brush)Resources["AccentBrush"];
        var idleFg = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"];
        System.Windows.Controls.Button[] btns = { BtnSetTab0, BtnSetTab1, BtnSetTab2, BtnSetTab3, BtnSetTab4, BtnSetTab5, BtnSetTab6, BtnSetTab7 };
        for (int i = 0; i < btns.Length; i++)
        {
            bool active = i == _currentSettingsTab;
            btns[i].Background = active ? accent : System.Windows.Media.Brushes.Transparent;
            btns[i].Foreground = active ? System.Windows.Media.Brushes.White : idleFg;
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
    private void QuickGoAssistQr_Click(object sender, RoutedEventArgs e) { SwitchPage(2); QrAssistCard.Visibility = Visibility.Visible; }
    private void QuickGoTransfer_Click(object sender, RoutedEventArgs e) => SwitchPage(3);
    private void QuickGoVdd_Click(object sender, RoutedEventArgs e) => SwitchPage(4);
    private void QuickGoVddBorder_Click(object sender, MouseButtonEventArgs e) => SwitchPage(4);
    private void QuickGoWol_Click(object sender, RoutedEventArgs e) => SwitchPage(5);
    private void QuickGoTerminal_Click(object sender, RoutedEventArgs e) => SwitchPage(6);
    private void QuickGoTunnel_Click(object sender, RoutedEventArgs e) { SwitchPage(7); SwitchSettingsTab(5); }
    private void SidebarQuickP2p_Click(object sender, MouseButtonEventArgs e) { SwitchPage(7); SwitchSettingsTab(5); }
    private void QuickGoSettings_Click(object sender, RoutedEventArgs e) => SwitchPage(7);
    private void QuickGoSecurity_Click(object sender, RoutedEventArgs e) { SwitchPage(7); SwitchSettingsTab(3); }

    // ==================== LIVE STATUS & EASYTIER POLLING ====================

    private async Task PollEasyTierStatusAsync()
    {
        if (_pollingP2p) return;
        _pollingP2p = true;
        try
        {
            if (_easyTier.IsHostRunning)
            {
                await _easyTier.QueryHostPeersSummaryAsync();
                Dispatcher.Invoke(UpdateStatusPills);
            }
        }
        catch { }
        finally { _pollingP2p = false; }
    }

    private void UpdateStatusPills()
    {
        if (_sunshine.IsReady)
        {
            TopDotStatus.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(16, 185, 129));
            string privTag = SystemIntegrationService.IsRunningAsAdministrator() ? " · 🛡高权限" : " · ⚠普通权限";
            LblTopStatus.Text = _sunshine.IsSessionActive ? $"远程串流中{privTag}" : $"在线 · {_settings.Current.EffectiveDeviceName}{privTag}";
        }
        else if (_sunshine.IsRunning)
        {
            TopDotStatus.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(245, 158, 11));
            LblTopStatus.Text = "串流内核初始化中...";
        }
        else
        {
            TopDotStatus.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(239, 68, 68));
            LblTopStatus.Text = "串流内核未运行";
        }

        if (_easyTier.IsVirtualNicReady && _easyTier.IsHostRunning)
        {
            TopDotP2p.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(16, 185, 129));
            LblTopP2p.Text = _easyTier.HasDirectP2pClient
                ? $"VPN 同网段 P2P ({_easyTier.BestRelayLatency})"
                : $"VPN 就绪 (10.144.88.1)";
        }
        else if (_easyTier.IsHostRunning)
        {
            TopDotP2p.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(245, 158, 11));
            LblTopP2p.Text = "VPN 虚拟网卡初始化中...";
        }
        else
        {
            TopDotP2p.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(148, 163, 184));
            LblTopP2p.Text = _tunnel.GetTopStatusBadgeText();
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
        ActiveControlledCard.Visibility = controlled ? Visibility.Visible : Visibility.Collapsed;
        HeroStandbyBanner.Visibility = controlled ? Visibility.Collapsed : Visibility.Visible;

        if (controlled)
        {
            var elapsed = _sunshine.SessionStartedUtc.HasValue
                ? DateTime.UtcNow - _sunshine.SessionStartedUtc.Value
                : TimeSpan.Zero;
            if (elapsed < TimeSpan.Zero) elapsed = TimeSpan.Zero;
            string ts = elapsed.ToString(@"hh\:mm\:ss");
            LblControlledTimer.Text = ts;
            string client = string.IsNullOrWhiteSpace(_sunshine.ActiveClientLabel) ? "远程控制端" : _sunshine.ActiveClientLabel;
            LblActiveClientName.Text = client;
            LblActiveClientDuration.Text = $"远程控制 · 连接时长 {ts}";

            var vdd = VirtualDisplayManager.InspectStatus();
            LblControlledSub.Text = vdd.HasActiveMttVdd
                ? $"当前设备 {client} 正在远控 · 虚拟屏 {vdd.ActiveVirtualDisplayName} ({vdd.ActiveVirtualMode})"
                : $"当前有 1 台设备 ({client}) 正在控制此电脑";
        }
    }

    private void UpdateHomeP2pSummaryUi()
    {
        if (LblHomeP2pSummary == null) return;
        string bypass = _easyTier.ProxyBypassActive ? $"已绕过 {_easyTier.ProxyAdapterName}" : "物理网卡直连";
        string nat = string.IsNullOrWhiteSpace(_easyTier.DetectedNatType) ? "探测中" : _easyTier.DetectedNatType;
        string lat = string.IsNullOrWhiteSpace(_easyTier.BestRelayLatency) ? "" : $" · 信令 {_easyTier.BestRelayLatency}";
        string nicTag = _easyTier.IsVirtualNicReady ? "MoonShineVPN 10.144.88.1 已就绪" : _easyTier.VirtualNicStatusText;

        LblHomeP2pSummary.Text = _easyTier.IsHostRunning
            ? $"🛡 {nicTag} · NAT={nat}{lat} · {bypass}"
            : _tunnel.GetTopStatusBadgeText();

        LblHomeQuickP2p.Text = _easyTier.IsVirtualNicReady
            ? $"10.144.88.1{(string.IsNullOrEmpty(_easyTier.BestRelayLatency) ? "" : " · " + _easyTier.BestRelayLatency)}"
            : (_easyTier.IsHostRunning ? "初始化虚拟网卡..." : "点击开启 VPN");

        if (LblSidebarP2pBadge != null)
        {
            LblSidebarP2pBadge.Text = _easyTier.IsVirtualNicReady
                ? $"10.144.88.1 · {nat}{(string.IsNullOrEmpty(_easyTier.BestRelayLatency) ? "" : " " + _easyTier.BestRelayLatency)}"
                : (_easyTier.IsHostRunning ? "虚拟网卡启动中..." : _tunnel.GetTopStatusBadgeText());
        }
    }

    private void UpdateHomeFeatureCardsUi()
    {
        if (LblHomeQuickPrivacy != null)
        {
            LblHomeQuickPrivacy.Text = _settings.Current.PrivacyBlackScreen ? "● 已开启防窥黑屏" : "未开启 · 点击切换";
        }
        if (LblHomeQuickMute != null)
        {
            LblHomeQuickMute.Text = _hostMutedUi ? "● 本机已静音" : "点击静音电脑";
        }
        if (LblHomeQuickVdd != null)
        {
            LblHomeQuickVdd.Text = _settings.Current.AutoCloseVirtualDisplayOnDisconnect
                ? "● 连接自启 / 断开自关"
                : "常驻手动模式";
        }
    }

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
        string primaryIp = LanDiscoveryService.GetActiveLanIPv4Addresses().FirstOrDefault() ?? "127.0.0.1";

        // 1. Self PC
        list.Add(new DeviceCardModel
        {
            Id = "self",
            Name = _settings.Current.EffectiveDeviceName,
            Remark = "当前本机",
            OsType = "Windows",
            Version = $"v{AppSettings.AppVersionString}",
            Address = primaryIp,
            DeviceCode = _settings.Current.DeviceId,
            IsOnline = _sunshine.IsReady,
            IsSelf = true,
            LastSeenUtc = DateTime.UtcNow
        });

        // 2. Same-Account Online PCs discovered via Encrypted Account Mesh VPN
        foreach (var peer in _easyTier.AccountPeers)
        {
            if (list.Any(x => !string.IsNullOrEmpty(peer.DeviceId) && x.DeviceCode == peer.DeviceId)) continue;
            string routeNote = peer.IsDirectP2p
                ? $"同账号 P2P{(peer.LatencyMs > 0 ? $" · {peer.LatencyMs}ms" : "")}"
                : $"同账号中继{(peer.LatencyMs > 0 ? $" · {peer.LatencyMs}ms" : "")}";
            list.Add(new DeviceCardModel
            {
                Id = "acct_" + peer.DeviceId,
                Name = string.IsNullOrWhiteSpace(peer.HostName) ? $"同账号电脑 {peer.DeviceId}" : peer.HostName,
                Remark = routeNote,
                OsType = "Windows",
                Version = "同账号直连",
                Address = peer.VpnIp,
                DeviceCode = peer.DeviceId,
                IsOnline = true,
                LastSeenUtc = DateTime.UtcNow
            });
        }

        // 3. Other discovered LAN PCs
        foreach (var h in _lanHosts.Where(x => !x.IsSelf))
        {
            if (list.Any(x => !string.IsNullOrEmpty(h.DeviceId) && x.DeviceCode == h.DeviceId)) continue;
            list.Add(new DeviceCardModel
            {
                Id = "lan_" + h.DeviceId,
                Name = h.HostName,
                OsType = "Windows",
                Version = "局域网",
                Address = h.LanIp,
                DeviceCode = h.DeviceId,
                IsOnline = h.SunshineReady,
                LastSeenUtc = DateTime.UtcNow
            });
        }

        // 3. Persisted KnownDevices (phones & previously paired clients)
        var usedUuids = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var kd in _settings.Current.KnownDevices)
        {
            if (list.Any(x => !string.IsNullOrEmpty(kd.DeviceCode) && x.DeviceCode == kd.DeviceCode)) continue;
            if (!string.IsNullOrEmpty(kd.SunshineCertUuid)) usedUuids.Add(kd.SunshineCertUuid);
            list.Add(new DeviceCardModel
            {
                Id = kd.Id,
                Name = kd.Name,
                Remark = kd.Remark,
                OsType = kd.OsType,
                Version = kd.ClientVersion.StartsWith('v') ? kd.ClientVersion : "v" + kd.ClientVersion,
                Address = kd.LastIp,
                DeviceCode = kd.DeviceCode,
                SunshineCertUuid = kd.SunshineCertUuid,
                IsOnline = (DateTime.UtcNow - kd.LastSeenUtc) < TimeSpan.FromMinutes(15),
                LastSeenUtc = kd.LastSeenUtc
            });
        }

        // 4. Any Sunshine paired clients not yet in KnownDevices
        foreach (var pc in _pairedClients)
        {
            if (usedUuids.Contains(pc.Uuid)) continue;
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
        KpiAllDevicesSub.Text = $"{pcs} 台电脑 · {mobiles} 台手机";
        KpiOnlineDevices.Text = online.ToString();
        KpiPcDevices.Text = pcs.ToString();
        KpiMobileDevices.Text = mobiles.ToString();
        LblConsoleOnlineCount.Text = $"{online} 台在线 · 共 {total} 台设备";
        LblTileOnline.Text = online.ToString();
        LblHomeSummaryPill.Text = $"{total} 台设备 · {online} 台在线 · 识别码 {_settings.Current.FormattedDeviceId}";

        // Home Console mini list
        ConsoleDeviceListPanel.Children.Clear();
        foreach (var dev in all.Take(6))
        {
            var rowBorder = new Border
            {
                Background = (System.Windows.Media.Brush)Resources["BgSubCardBrush"],
                BorderBrush = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"],
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(10, 8, 10, 8),
                Margin = new Thickness(0, 0, 0, 7),
                Cursor = System.Windows.Input.Cursors.Hand
            };
            var grid = new Grid();
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var sp = new StackPanel();
            sp.Children.Add(new TextBlock
            {
                Text = $"{(dev.IsPc ? "🖥" : "📱")} {dev.Name}" + (dev.IsSelf ? " (本机)" : ""),
                FontSize = 12.5,
                FontWeight = FontWeights.SemiBold,
                Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"],
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            sp.Children.Add(new TextBlock
            {
                Text = $"{(dev.IsOnline ? "● 在线" : "○ 离线")} · {dev.OsType}" + (string.IsNullOrEmpty(dev.Address) ? "" : $" · {dev.Address}"),
                FontSize = 11,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                Margin = new Thickness(0, 2, 0, 0)
            });
            grid.Children.Add(sp);

            if (!dev.IsSelf && dev.IsPc)
            {
                var btnGo = new System.Windows.Controls.Button
                {
                    Content = "远控",
                    Style = (Style)FindResource("GtPrimaryBtn"),
                    Padding = new Thickness(10, 4, 10, 4),
                    FontSize = 11,
                    VerticalAlignment = VerticalAlignment.Center
                };
                btnGo.Click += async (_, _) => await StartDesktopStreamAsync(dev.Address, dev.DeviceCode, "");
                Grid.SetColumn(btnGo, 1);
                grid.Children.Add(btnGo);
            }

            rowBorder.Child = grid;
            rowBorder.MouseLeftButtonUp += (_, _) => { _selectedDevice = dev; SwitchPage(1); RenderDeviceDetailDrawer(); };
            ConsoleDeviceListPanel.Children.Add(rowBorder);
        }

        // Home Main Canvas (show other devices if present, else clean GT empty state)
        var others = all.Where(d => !d.IsSelf).ToList();
        HomeDevicesWrap.Children.Clear();
        if (others.Count == 0)
        {
            HomeEmptyCanvas.Visibility = Visibility.Visible;
            HomeDeviceScroll.Visibility = Visibility.Collapsed;
        }
        else
        {
            HomeEmptyCanvas.Visibility = Visibility.Collapsed;
            HomeDeviceScroll.Visibility = Visibility.Visible;
            foreach (var dev in others)
            {
                HomeDevicesWrap.Children.Add(BuildDeviceCardElement(dev, width: 250));
            }
        }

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

        DeviceCardsWrap.Children.Clear();
        foreach (var dev in filtered)
        {
            DeviceCardsWrap.Children.Add(BuildDeviceCardElement(dev, width: 256));
        }

        if (_selectedDevice == null || !all.Any(d => d.Id == _selectedDevice.Id))
        {
            _selectedDevice = all.FirstOrDefault();
        }
        HighlightFilterPills();
        RenderDeviceDetailDrawer();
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
        titleCol.Children.Add(new TextBlock
        {
            Text = $"{(dev.IsOnline ? "● 在线" : "○ 离线")}  ·  {(dev.IsSelf ? "本机" : (dev.IsPc ? "电脑" : "手机"))}",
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
        LblDetailBadges.Text = $"{(d.IsOnline ? "● 在线" : "○ 离线")}  ·  {(d.IsSelf ? "当前本机" : (d.IsPc ? "电脑端" : "移动端"))}";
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
        System.Windows.MessageBox.Show("已清空所有历史配对证书！现在用手机直接点击连接即可重新秒连。", "月光闪连", MessageBoxButton.OK, MessageBoxImage.Information);
    }

    // ==================== VIRTUAL DISPLAY ====================

    private void RefreshDisplayUi()
    {
        try
        {
            var st = VirtualDisplayManager.InspectStatus();
            TxtVddDetailStatus.Text = st.StatusSummary;

            if (st.HasActiveVirtualDisplay)
            {
                LblTileVdd.Text = "已就绪";
                LblHomeVddBadge.Text = st.Supports2k120 ? "2K 120Hz" : "已开启";
                LblHomeVddDesc.Text = $"当前虚拟屏 {st.ActiveVirtualDisplayName} ({st.ActiveVirtualMode}) 已就绪并绑定至 Sunshine。";
                LblSetVddBadge.Text = $"● 已开启 ({st.ActiveVirtualMode})";
            }
            else if (st.DriverNodeInstalled)
            {
                LblTileVdd.Text = "自动待机";
                LblHomeVddBadge.Text = "连接自启";
                LblHomeVddDesc.Text = "虚拟屏驱动已就绪：手机连接时将自动开启并匹配手机全屏分辨率，断开连接后自动关闭恢复实体屏。";
                LblSetVddBadge.Text = "○ 待机中 (连接自动开启)";
            }
            else
            {
                LblTileVdd.Text = "未安装";
                LblHomeVddBadge.Text = "推荐";
                LblHomeVddDesc.Text = "完美适配手机原生满屏无黑边与 2K 120Hz 高刷，支持独立隐私黑屏，稳定不掉线。";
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
                System.Windows.MessageBox.Show("虚拟屏驱动与 2K 120Hz 配置已写入，若未立即出现请在 Windows 显示设置中确认。", "月光闪连", MessageBoxButton.OK, MessageBoxImage.Information);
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
        RefreshDisplayUi();
        if (ok)
        {
            AppendLog($"已将虚拟屏 {st.ActiveVirtualDisplayName} 切换为 {w}×{h} @ {hz}Hz");
            System.Windows.MessageBox.Show($"已成功将虚拟屏切换为 {w}×{h} @ {hz}Hz！", "月光闪连", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        else
        {
            System.Windows.MessageBox.Show($"当前驱动模式列表未包含 {w}×{h}@{hz}Hz，请点击「一键创建 / 启用 2K 120Hz 虚拟屏」重载配置文件。", "提示", MessageBoxButton.OK, MessageBoxImage.Warning);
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
            System.Windows.MessageBox.Show("已恢复为本机单物理显示器模式！", "月光闪连", MessageBoxButton.OK, MessageBoxImage.Information);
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
            _settings.Save();
            await _sunshine.RestartAsync();
            RefreshDisplayUi();
            System.Windows.MessageBox.Show("显示策略已保存，Sunshine 串流内核已重载生效！", "月光闪连", MessageBoxButton.OK, MessageBoxImage.Information);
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
        LblTileTransfers.Text = recs.Count.ToString();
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
                Text = $"{(r.Direction == "receive" ? "📥" : "📤")} {r.FileName}   ({r.FormattedSize})",
                FontSize = 13,
                FontWeight = FontWeights.SemiBold,
                Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"]
            });
            sp.Children.Add(new TextBlock
            {
                Text = $"{r.Status} · {r.PeerName} · {r.TimestampUtc.ToLocalTime():MM-dd HH:mm:ss}",
                FontSize = 11.5,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                Margin = new Thickness(0, 2, 0, 0)
            });
            g.Children.Add(sp);

            var btnOpen = new System.Windows.Controls.Button
            {
                Content = "定位文件",
                Style = (Style)FindResource("GtGhostBtn"),
                Padding = new Thickness(10, 4, 10, 4),
                FontSize = 11.5,
                VerticalAlignment = VerticalAlignment.Center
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
            Grid.SetColumn(btnOpen, 1);
            g.Children.Add(btnOpen);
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
        string text = $"【月光闪连 MoonShineLink v2.0】\n识别码: {_settings.Current.FormattedDeviceId}\n临时密码: {_settings.Current.ConnectPasscode}\n扫码链接: {_coordinator.BuildConnectUrl()}";
        try
        {
            System.Windows.Clipboard.SetText(text);
            System.Windows.MessageBox.Show("已复制本机识别码、密码与连接链接到剪贴板！", "月光闪连", MessageBoxButton.OK, MessageBoxImage.Information);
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
        _settings.Current.DefaultQualityIndex = CmbQuality.SelectedIndex;
        _settings.Save();

        try
        {
            string targetHost = (lanIp ?? "").Trim();
            string cleanDevId = new string((deviceId ?? "").Where(char.IsDigit).ToArray());
            string acctAuth = _settings.Current.AccountLoggedIn ? _settings.Current.AccountAuthToken : "";

            // Resolve remote PC via Account Mesh or on-demand EasyTier VPN tunnel if IP isn't provided
            if (string.IsNullOrWhiteSpace(targetHost) && cleanDevId.Length == 9)
            {
                var acctPeer = _easyTier.AccountPeers.FirstOrDefault(p => string.Equals(p.DeviceId, cleanDevId, StringComparison.Ordinal));
                if (acctPeer != null && !string.IsNullOrWhiteSpace(acctPeer.VpnIp))
                {
                    targetHost = acctPeer.VpnIp;
                }
                else
                {
                    AppendLog($"正在通过内置 VPN 组网连接远端电脑 {cleanDevId}...");
                    targetHost = await _easyTier.StartClientTunnelToRemoteAsync(cleanDevId);
                }
            }

            if (string.IsNullOrWhiteSpace(targetHost))
            {
                throw new InvalidOperationException("请先输入对方电脑 IP 或 9 位识别码");
            }

            string title = !string.IsNullOrEmpty(cleanDevId) ? $"电脑 {cleanDevId}" : targetHost;
            var viewer = new RemoteViewerWindow(targetHost, NativeStreamHost.ControlTcpPort, auth ?? "", acctAuth, title)
            {
                Owner = this
            };
            viewer.Show();
        }
        catch (Exception ex)
        {
            AppendLog("发起远控失败: " + ex.Message);
            System.Windows.MessageBox.Show("连接失败：\n" + ex.Message, "月光闪连", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    // ==================== SETTINGS HANDLERS (ALL 8 TABS) ====================

    private void SaveDeviceName_Click(object sender, RoutedEventArgs e)
    {
        string name = (TxtSetDeviceName.Text ?? "").Trim();
        if (string.IsNullOrWhiteSpace(name)) return;
        _settings.Current.DeviceName = name;
        _settings.Save();
        LblSidebarHostName.Text = name;
        RefreshQrVisual();
        UpdateStatusPills();
        AppendLog($"设备名已更新为：{name}");
        System.Windows.MessageBox.Show($"设备名已保存为「{name}」！", "月光闪连", MessageBoxButton.OK, MessageBoxImage.Information);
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
        c.AutoLockOnDisconnect = SwSecAutoLock.IsChecked == true;
        c.AllowFileTransfer = SwSecAllowFiles.IsChecked == true;
        c.AllowRemotePower = SwSecAllowPower.IsChecked == true;
        c.AllowRemoteTerminal = SwSecAllowTerm.IsChecked == true;
        SwTermAllowMobile.IsChecked = c.AllowRemoteTerminal;
        c.UseCustomRelay = SwUseCustomRelay.IsChecked == true;
        c.RunAsAdminForGameInput = SwRunAsAdmin.IsChecked == true;
        _settings.Save();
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
            System.Windows.MessageBox.Show("当前已处于管理员高权限模式，可正常穿透所有全屏游戏输入。", "月光闪连", MessageBoxButton.OK, MessageBoxImage.Information);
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
            _settings.Current.DefaultFps = fps;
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

    private void ToggleTheme_Click(object sender, RoutedEventArgs e)
    {
        bool nextDark = !string.Equals(_settings.Current.ThemeMode, "dark", StringComparison.OrdinalIgnoreCase);
        _settings.Current.ThemeMode = nextDark ? "dark" : "light";
        _settings.Save();
        ApplyTheme(nextDark);
    }

    private async void SwPrivacyBlackScreen_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwPrivacyBlackScreen.IsChecked == true;
        _settings.Current.PrivacyBlackScreen = on;
        if (on) _settings.Current.DisplayMode = "virtual_only";
        else if (_settings.Current.DisplayMode == "virtual_only") _settings.Current.DisplayMode = "virtual_primary";
        CmbDisplayMode.SelectedIndex = on ? 2 : 1;
        _settings.Save();
        UpdateHomeFeatureCardsUi();
        await _sunshine.RestartAsync();
    }

    private void SliderMouseSens_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (LblMouseSensVal == null) return;
        int val = (int)Math.Round(e.NewValue);
        LblMouseSensVal.Text = $"{val}%";
        if (!_initializing)
        {
            _settings.Current.MouseSensitivityPercent = val;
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
        _settings.Current.EnableP2pHost = SwNetP2pHost.IsChecked == true;
        _settings.Save();
        if (_settings.Current.EnableP2pHost) { _easyTier.StartHostNode(); _ = PollEasyTierStatusAsync(); }
        else _easyTier.StopHostNode();
        UpdateStatusPills();
    }

    private void ProtoChoice_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string proto)
        {
            _settings.Current.TransportProtocol = proto;
            _settings.Save();
            HighlightProtoPills();
            if (_settings.Current.EnableP2pHost) _easyTier.StartHostNode();
        }
    }

    private async void SendWol_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            await SystemIntegrationService.SendWakeOnLanAsync((TxtWolMac.Text ?? "").Trim());
            System.Windows.MessageBox.Show("已向局域网发送 Wake-on-LAN 魔术唤醒包！", "远程开机", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch (Exception ex)
        {
            System.Windows.MessageBox.Show(ex.Message, "远程开机", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private void SwNetPreventSleep_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwNetPreventSleep.IsChecked == true;
        _settings.Current.PreventSleep = on;
        SwWolPreventSleep.IsChecked = on;
        _settings.Save();
        SystemIntegrationService.ApplyPreventSleep(on);
    }

    private void SwNetLidClose_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwNetLidClose.IsChecked == true;
        _settings.Current.PreventSleepOnLidClose = on;
        SwWolLidClose.IsChecked = on;
        _settings.Save();
        SystemIntegrationService.ConfigureLidCloseNoSleep(on);
    }

    // ==================== DUAL-END VIRTUAL NIC VPN CENTER ====================

    private async void TunnelMode_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string mode)
        {
            _settings.Current.TunnelMode = mode;
            if (string.Equals(mode, "vpn", StringComparison.OrdinalIgnoreCase))
            {
                _settings.Current.EnableP2pHost = true;
                SwNetP2pHost.IsChecked = true;
                if (!_easyTier.IsHostRunning) _easyTier.StartHostNode();
            }
            else
            {
                _settings.Current.EnableP2pHost = false;
                SwNetP2pHost.IsChecked = false;
                _easyTier.StopHostNode();
            }
            _settings.Save();
            await _tunnel.StartOrRefreshAsync();
            await PollEasyTierStatusAsync();
            RefreshTunnelUi();
            RefreshQrVisual();
            UpdateStatusPills();
        }
    }

    private void RefreshTunnelUi()
    {
        if (LblTunnelHeroState == null) return;
        var c = _settings.Current;
        string mode = string.Equals(c.TunnelMode, "disabled", StringComparison.OrdinalIgnoreCase) || !c.EnableP2pHost
            ? "disabled"
            : "vpn";

        LblTunnelHeroState.Text = _easyTier.IsVirtualNicReady ? "虚拟网卡 VPN 运行中" : _tunnel.GetTopStatusBadgeText();
        if (LblVpnNicInfo != null)
        {
            LblVpnNicInfo.Text = $"电脑虚拟网卡：{_easyTier.VirtualNicStatusText}";
        }
        string bypass = _easyTier.ProxyBypassActive ? $" · 已绕过 {_easyTier.ProxyAdapterName}" : "";
        string pubIp = string.IsNullOrEmpty(_easyTier.DetectedPublicIpv4) ? "" : $" · 外网IP {_easyTier.DetectedPublicIpv4}";
        string rtt = string.IsNullOrEmpty(_easyTier.BestRelayLatency) ? "" : $" · 国内信令 {_easyTier.BestRelayLatency}";
        LblP2pNatInfo.Text = _easyTier.IsHostRunning
            ? $"组网传输：物理网卡={_easyTier.BoundPhysicalIp}{bypass} · NAT={_easyTier.DetectedNatType}{pubIp}{rtt}"
            : "组网传输：未启用（点击上方「开启内置双端 VPN 组网」立即启用）";

        if (LblVpnClientCountInfo != null)
        {
            LblVpnClientCountInfo.Text = _easyTier.ConnectedPeerCount > 0
                ? $"同网段互连：已在线 {_easyTier.ConnectedPeerCount} 个节点 ({(_easyTier.HasDirectP2pClient ? "⚡已建立 P2P 直连" : "☁经国内低延迟中继")})"
                : "同网段互连：手机端接入后将自动分配 10.144.88.x 并直连本机 10.144.88.1";
        }

        var accent = (System.Windows.Media.Brush)Resources["AccentBrush"];
        var subBg = (System.Windows.Media.Brush)Resources["BgSubCardBrush"];
        var subFg = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"];
        var border = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"];

        (System.Windows.Controls.Button Btn, string Tag)[] modeBtns =
        {
            (BtnTunModeP2p, "vpn"),
            (BtnTunModeOff, "disabled")
        };
        foreach (var (btn, tag) in modeBtns)
        {
            bool on = string.Equals(mode, tag, StringComparison.OrdinalIgnoreCase);
            btn.Background = on ? accent : subBg;
            btn.Foreground = on ? System.Windows.Media.Brushes.White : subFg;
            btn.BorderBrush = on ? accent : border;
        }
        UpdateHomeP2pSummaryUi();
    }

    private async void RefreshTunnelDiag_Click(object sender, RoutedEventArgs e)
    {
        await _tunnel.StartOrRefreshAsync();
        await PollEasyTierStatusAsync();
        RefreshTunnelUi();
        RefreshQrVisual();
        UpdateStatusPills();
    }

    private async void RestartVpn_Click(object sender, RoutedEventArgs e)
    {
        _settings.Current.TunnelMode = "vpn";
        _settings.Current.EnableP2pHost = true;
        SwNetP2pHost.IsChecked = true;
        _settings.Save();
        _easyTier.StartHostNode();
        await Task.Delay(1800);
        await PollEasyTierStatusAsync();
        RefreshTunnelUi();
        UpdateStatusPills();
        AppendLog("[VPN 引擎] 已重建 Wintun 虚拟网卡 MoonShineVPN (10.144.88.1/24)");
    }

    // ==================== COMMUNITY RELAYS & PORT FORWARDING ====================

    private void RenderCommunityRelaysUi()
    {
        CommunityRelaysPanel.Children.Clear();
        var activeRelays = _settings.Current.GetRelayServerList();

        foreach (var node in _communityRelays)
        {
            bool isUsed = activeRelays.Contains(node.Uri, StringComparer.OrdinalIgnoreCase);
            var card = new Border
            {
                Background = (System.Windows.Media.Brush)Resources["BgSubCardBrush"],
                BorderBrush = (System.Windows.Media.Brush)Resources[isUsed ? "AccentBrush" : "BorderSubtleBrush"],
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(14, 10, 14, 10),
                Margin = new Thickness(0, 0, 0, 8)
            };
            var g = new Grid();
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var left = new StackPanel();
            var titleRow = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal };
            titleRow.Children.Add(new TextBlock
            {
                Text = node.Name, FontSize = 13.5, FontWeight = FontWeights.SemiBold,
                Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"]
            });
            titleRow.Children.Add(MakeChip(node.Region));
            titleRow.Children.Add(MakeChip(node.ProtocolTag));

            string latStr = node.LatencyMs == -1 ? "待测速" : (node.LatencyMs == -2 ? "超时" : $"{node.LatencyMs}ms");
            var latChip = new Border
            {
                Background = node.LatencyMs > 0 && node.LatencyMs < 80
                    ? (System.Windows.Media.Brush)Resources["AccentSoftBrush"]
                    : (System.Windows.Media.Brush)Resources["BgCardBrush"],
                CornerRadius = new CornerRadius(6),
                Padding = new Thickness(7, 2, 7, 2),
                Margin = new Thickness(4, 0, 0, 0),
                Child = new TextBlock
                {
                    Text = latStr, FontSize = 11, FontWeight = FontWeights.Bold,
                    Foreground = node.LatencyMs == -2
                        ? (System.Windows.Media.Brush)Resources["DangerTextBrush"]
                        : (System.Windows.Media.Brush)Resources["AccentSoftTextBrush"]
                }
            };
            titleRow.Children.Add(latChip);
            left.Children.Add(titleRow);
            left.Children.Add(new TextBlock
            {
                Text = node.Uri, FontFamily = new System.Windows.Media.FontFamily("Consolas"), FontSize = 11.5,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                Margin = new Thickness(0, 3, 0, 0)
            });
            g.Children.Add(left);

            var btnUse = new System.Windows.Controls.Button
            {
                Content = isUsed ? "✓ 已启用" : "选用",
                Style = (Style)FindResource(isUsed ? "GtGhostBtn" : "GtPrimaryBtn"),
                Padding = new Thickness(14, 6, 14, 6),
                FontSize = 12,
                VerticalAlignment = VerticalAlignment.Center
            };
            btnUse.Click += async (_, _) =>
            {
                var list = _settings.Current.GetRelayServerList();
                list.RemoveAll(u => string.Equals(u, node.Uri, StringComparison.OrdinalIgnoreCase));
                list.Insert(0, node.Uri);
                _settings.Current.P2pRelayServers = string.Join(",", list);
                _settings.Save();
                TxtRelayServers.Text = _settings.Current.P2pRelayServers;
                RefreshQrVisual();
                RenderCommunityRelaysUi();
                if (_settings.Current.EnableP2pHost)
                {
                    _easyTier.StartHostNode();
                    await Task.Delay(2000);
                    await PollEasyTierStatusAsync();
                }
            };
            Grid.SetColumn(btnUse, 1);
            g.Children.Add(btnUse);
            card.Child = g;
            CommunityRelaysPanel.Children.Add(card);
        }
    }

    private async void BenchmarkRelays_Click(object sender, RoutedEventArgs e)
    {
        BtnPingRelays.IsEnabled = false;
        BtnPingRelays.Content = "测速中...";
        try
        {
            var tasks = _communityRelays.Select(async n =>
            {
                n.LatencyMs = await SystemIntegrationService.MeasureTcpLatencyMsAsync(n.Host, n.Port);
            });
            await Task.WhenAll(tasks);
            RenderCommunityRelaysUi();
        }
        finally
        {
            BtnPingRelays.Content = "↻ 测速";
            BtnPingRelays.IsEnabled = true;
        }
    }

    private async void SaveRelays_Click(object sender, RoutedEventArgs e)
    {
        _settings.Current.UseCustomRelay = SwUseCustomRelay.IsChecked == true;
        _settings.Current.CustomRelayAddress = (TxtCustomRelayAddr.Text ?? "").Trim();
        string raw = (TxtRelayServers.Text ?? "").Trim();
        _settings.Current.P2pRelayServers = string.IsNullOrWhiteSpace(raw) ? AppSettings.DefaultP2pRelays : raw;
        _settings.Save();
        TxtRelayServers.Text = _settings.Current.P2pRelayServers;
        RefreshQrVisual();
        RenderCommunityRelaysUi();
        if (_settings.Current.EnableP2pHost)
        {
            _easyTier.StartHostNode();
            await Task.Delay(2200);
            await PollEasyTierStatusAsync();
        }
        AppendLog("已保存中继服务器配置并重新建立 P2P 隧道");
    }

    private void ResetRelays_Click(object sender, RoutedEventArgs e)
    {
        SwUseCustomRelay.IsChecked = false;
        TxtCustomRelayAddr.Text = "";
        TxtRelayServers.Text = AppSettings.DefaultP2pRelays;
        SaveRelays_Click(sender, e);
    }

    private void CopySelfHostDocker_Click(object sender, RoutedEventArgs e)
    {
        const string cmd = "docker run -d --name easytier-relay --restart always --network host easytier/easytier:latest --listeners tcp://0.0.0.0:11010 udp://0.0.0.0:11010";
        try
        {
            System.Windows.Clipboard.SetText(cmd);
            System.Windows.MessageBox.Show($"已复制一键自建 EasyTier 中继 Docker 部署命令：\n\n{cmd}", "自建中继指引", MessageBoxButton.OK, MessageBoxImage.Information);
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
        if (_settings.Current.EnableP2pHost) _easyTier.StartHostNode();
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
                if (_settings.Current.EnableP2pHost) _easyTier.StartHostNode();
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
        StylePillGroup(new[] { BtnFps30, BtnFps60, BtnFps90, BtnFps120, BtnFps144 }, b => b.Tag?.ToString() == _settings.Current.DefaultFps.ToString());

    private void HighlightThemePills() =>
        StylePillGroup(new[] { BtnThemeLight, BtnThemeDark }, b => string.Equals(b.Tag?.ToString(), _settings.Current.ThemeMode, StringComparison.OrdinalIgnoreCase));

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

    // ==================== WOL PAGE & REMOTE TERMINAL CONSOLE (UU REMOTE PARITY) ====================

    private void RenderWolDevicesUi()
    {
        if (WolDevicesPanel == null) return;
        WolDevicesPanel.Children.Clear();
        if (_settings.Current.SavedWolDevices.Count == 0)
        {
            WolDevicesPanel.Children.Add(new TextBlock
            {
                Text = "暂未保存其他可唤醒电脑。在上方输入目标主机名与网卡 MAC 地址即可永久保存，随时一键唤醒开机。",
                FontSize = 12,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                Margin = new Thickness(0, 6, 0, 6)
            });
            return;
        }

        foreach (var item in _settings.Current.SavedWolDevices.ToList())
        {
            var card = new Border
            {
                Background = (System.Windows.Media.Brush)Resources["BgSubCardBrush"],
                BorderBrush = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"],
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(12, 9, 12, 9),
                Margin = new Thickness(0, 0, 0, 8)
            };
            var g = new Grid();
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var left = new StackPanel();
            left.Children.Add(new TextBlock
            {
                Text = $"⚡ {item.Name}   [{item.Mac}]",
                FontSize = 13,
                FontWeight = FontWeights.SemiBold,
                Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"]
            });
            if (!string.IsNullOrWhiteSpace(item.Note))
            {
                left.Children.Add(new TextBlock
                {
                    Text = item.Note,
                    FontSize = 11.5,
                    Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                    Margin = new Thickness(0, 2, 0, 0)
                });
            }
            g.Children.Add(left);

            var acts = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            var btnWake = new System.Windows.Controls.Button
            {
                Content = "⚡ 一键唤醒",
                Style = (Style)FindResource("GtPrimaryBtn"),
                Padding = new Thickness(12, 5, 12, 5),
                FontSize = 11.5,
                Margin = new Thickness(0, 0, 6, 0)
            };
            btnWake.Click += async (_, _) =>
            {
                try
                {
                    await SystemIntegrationService.SendWakeOnLanAsync(item.Mac);
                    AppendLog($"[远程开机] 已发送 WOL 唤醒包 -> {item.Name} ({item.Mac})");
                    System.Windows.MessageBox.Show($"已向 {item.Name} ({item.Mac}) 发送唤醒魔术包！", "远程开机", MessageBoxButton.OK, MessageBoxImage.Information);
                }
                catch (Exception ex)
                {
                    System.Windows.MessageBox.Show(ex.Message, "远程开机", MessageBoxButton.OK, MessageBoxImage.Warning);
                }
            };
            var btnDel = new System.Windows.Controls.Button
            {
                Content = "移除",
                Style = (Style)FindResource("GtDangerBtn"),
                Padding = new Thickness(10, 5, 10, 5),
                FontSize = 11.5
            };
            btnDel.Click += (_, _) =>
            {
                _settings.Current.SavedWolDevices.Remove(item);
                _settings.Save();
                RenderWolDevicesUi();
            };
            acts.Children.Add(btnWake);
            acts.Children.Add(btnDel);
            Grid.SetColumn(acts, 1);
            g.Children.Add(acts);
            card.Child = g;
            WolDevicesPanel.Children.Add(card);
        }
    }

    private void CopyLocalMac_Click(object sender, RoutedEventArgs e)
    {
        string mac = SystemIntegrationService.GetPrimaryMacAddress();
        try
        {
            System.Windows.Clipboard.SetText(mac);
            System.Windows.MessageBox.Show($"已复制本机 MAC 地址：{mac}", "远程开机", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch { }
    }

    private void LockWorkstation_Click(object sender, RoutedEventArgs e) => SystemIntegrationService.LockLocalWorkstation();

    private void WolAddDevice_Click(object sender, RoutedEventArgs e)
    {
        string mac = (TxtWolMac.Text ?? "").Trim();
        string clean = new string(mac.Where(Uri.IsHexDigit).ToArray());
        if (clean.Length != 12)
        {
            System.Windows.MessageBox.Show("请输入有效的 12 位十六进制 MAC 地址（例如 AA:BB:CC:DD:EE:FF）", "远程开机", MessageBoxButton.OK, MessageBoxImage.Warning);
            return;
        }
        string formatted = string.Join(":", Enumerable.Range(0, 6).Select(i => clean.Substring(i * 2, 2).ToUpperInvariant()));
        _settings.Current.SavedWolDevices.Add(new WolDeviceItem
        {
            Name = string.IsNullOrWhiteSpace(TxtWolNewName.Text) ? "远程主机" : TxtWolNewName.Text.Trim(),
            Mac = formatted,
            Note = (TxtWolNewNote.Text ?? "").Trim()
        });
        _settings.Save();
        RenderWolDevicesUi();
    }

    private void SwWolSleepToggle_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwWolPreventSleep.IsChecked == true;
        _settings.Current.PreventSleep = on;
        SwNetPreventSleep.IsChecked = on;
        _settings.Save();
        SystemIntegrationService.ApplyPreventSleep(on);
    }

    private void SwWolLidToggle_Click(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        bool on = SwWolLidClose.IsChecked == true;
        _settings.Current.PreventSleepOnLidClose = on;
        SwNetLidClose.IsChecked = on;
        _settings.Save();
        SystemIntegrationService.ConfigureLidCloseNoSleep(on);
    }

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
            "p2p" => "& \"$env:LOCALAPPDATA\\MoonShineLink\\runtime\\easytier\\easytier-cli.exe\" -p 127.0.0.1:15889 node; & \"$env:LOCALAPPDATA\\MoonShineLink\\runtime\\easytier\\easytier-cli.exe\" -p 127.0.0.1:15889 peer",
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
            string result = await Task.Run(() =>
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
                string o = p.StandardOutput.ReadToEnd();
                string err = p.StandardError.ReadToEnd();
                p.WaitForExit(12000);
                return (string.IsNullOrEmpty(o) ? "" : o) + (string.IsNullOrEmpty(err) ? "" : $"\n[STDERR]\n{err}");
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
        await _tunnel.StartOrRefreshAsync();
        if (_easyTier.IsHostRunning) await _easyTier.QueryHostPeersSummaryAsync();
        var vdd = VirtualDisplayManager.InspectStatus();
        UpdateStatusPills();
        RefreshDisplayUi();
        RefreshTunnelUi();
        string bypass = _easyTier.ProxyBypassActive ? $"已绕过 {_easyTier.ProxyAdapterName}" : "未检测到 TUN 代理";
        string msg =
            $"Sunshine 串流内核：{(sunOk ? "✅ 就绪" : "❌ 未就绪")}\n" +
            $"硬件编码器：{_sunshine.DetectedEncoderSummary}\n" +
            $"电脑虚拟网卡 VPN：{_easyTier.VirtualNicStatusText}\n" +
            $"VPN 组网引擎：{(_easyTier.IsHostRunning ? $"✅ 运行中 (物理网卡={_easyTier.BoundPhysicalIp} · NAT={_easyTier.DetectedNatType} · 信令={_easyTier.BestRelayLatency})" : "未运行")}\n" +
            $"代理旁路保护：{bypass}\n" +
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

    // ==================== ACCOUNT LOGIN (SAME-ACCOUNT AUTO MESH) ====================

    private void RefreshAccountUi()
    {
        var c = _settings.Current;
        if (BtnTopAccount == null) return;
        if (c.AccountLoggedIn && !string.IsNullOrWhiteSpace(c.AccountName))
        {
            BtnTopAccount.Content = $"👤 {c.AccountName} · 已登录";
            BtnTopAccount.Background = (System.Windows.Media.Brush)Resources["AccentSoftBrush"];
            BtnTopAccount.Foreground = (System.Windows.Media.Brush)Resources["AccentSoftTextBrush"];
        }
        else
        {
            BtnTopAccount.Content = "👤 登录账号";
            BtnTopAccount.Background = (System.Windows.Media.Brush)Resources["BgCardBrush"];
            BtnTopAccount.Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"];
        }
    }

    private void AccountPill_Click(object sender, RoutedEventArgs e)
    {
        var c = _settings.Current;
        if (c.AccountLoggedIn)
        {
            var r = System.Windows.MessageBox.Show(
                $"当前已登录账号：{c.AccountName}\n" +
                $"专属虚拟网 IP：{c.EffectiveVpnIp}/16\n" +
                $"同账号在线远端电脑：{_easyTier.AccountPeers.Count} 台\n\n" +
                "在手机端或其他电脑登录同一个账号与密码，即可自动发现并免密一键直连。\n\n是否退出当前账号？",
                "账号中心 · 月光闪连",
                MessageBoxButton.YesNo,
                MessageBoxImage.Information);
            if (r == MessageBoxResult.Yes)
            {
                c.AccountLoggedIn = false;
                c.AccountName = "";
                c.AccountSecretHash = "";
                _settings.Save();
                RefreshAccountUi();
                _easyTier.StartHostNode();
                RefreshQrVisual();
                RenderDevicesAndHomeUi();
                AppendLog("[账号中心] 已退出账号，切回单机设备识别码模式");
            }
            return;
        }

        // Clean modal login/register dialog (same Account + Password auto-joins the same encrypted VPN mesh!)
        var dlg = new Window
        {
            Title = "登录 / 注册月光闪连账号",
            Width = 410,
            Height = 290,
            Owner = this,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            ResizeMode = ResizeMode.NoResize,
            Background = System.Windows.Media.Brushes.White
        };
        var sp = new StackPanel { Margin = new Thickness(22, 18, 22, 18) };
        sp.Children.Add(new TextBlock
        {
            Text = "账号一键免密异地直连",
            FontSize = 16,
            FontWeight = FontWeights.Bold,
            Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(29, 33, 41))
        });
        sp.Children.Add(new TextBlock
        {
            Text = "首次输入任意账号与密码即自动创建专属加密组网；手机和其他电脑登录相同账号密码后自动发现、免输识别码直连。",
            FontSize = 11.5,
            TextWrapping = TextWrapping.Wrap,
            Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(100, 116, 139)),
            Margin = new Thickness(0, 4, 0, 14)
        });
        sp.Children.Add(new TextBlock { Text = "账号（手机号 / 用户名）", FontSize = 12, Margin = new Thickness(0, 0, 0, 4) });
        var tbAcct = new System.Windows.Controls.TextBox { Padding = new Thickness(9, 6, 9, 6), FontSize = 13, Text = c.AccountName };
        sp.Children.Add(tbAcct);
        sp.Children.Add(new TextBlock { Text = "密码（至少 4 位，双端需一致）", FontSize = 12, Margin = new Thickness(0, 10, 0, 4) });
        var tbPass = new PasswordBox { Padding = new Thickness(9, 6, 9, 6), FontSize = 13 };
        sp.Children.Add(tbPass);

        var btnRow = new StackPanel
        {
            Orientation = System.Windows.Controls.Orientation.Horizontal,
            HorizontalAlignment = System.Windows.HorizontalAlignment.Right,
            Margin = new Thickness(0, 16, 0, 0)
        };
        var btnCancel = new System.Windows.Controls.Button { Content = "取消", Width = 78, Height = 32, IsCancel = true };
        var btnOk = new System.Windows.Controls.Button
        {
            Content = "登录并组网",
            Width = 108,
            Height = 32,
            Margin = new Thickness(8, 0, 0, 0),
            IsDefault = true,
            Background = new SolidColorBrush(System.Windows.Media.Color.FromRgb(22, 119, 255)),
            Foreground = System.Windows.Media.Brushes.White,
            BorderThickness = new Thickness(0)
        };
        btnOk.Click += (_, _) =>
        {
            string acct = (tbAcct.Text ?? "").Trim();
            string pass = tbPass.Password ?? "";
            if (acct.Length < 2 || pass.Length < 4)
            {
                System.Windows.MessageBox.Show("请输入至少 2 位账号和至少 4 位密码", "提示", MessageBoxButton.OK, MessageBoxImage.Warning);
                return;
            }
            c.AccountName = acct;
            c.AccountSecretHash = AppSettings.ComputeAccountSecretHash(acct, pass);
            c.AccountLoggedIn = true;
            _settings.Save();
            dlg.DialogResult = true;
            dlg.Close();
        };
        btnRow.Children.Add(btnCancel);
        btnRow.Children.Add(btnOk);
        sp.Children.Add(btnRow);
        dlg.Content = sp;

        if (dlg.ShowDialog() == true)
        {
            RefreshAccountUi();
            _easyTier.StartHostNode();
            RefreshQrVisual();
            AppendLog($"[账号中心] 已登录账号「{c.AccountName}」，正在加入专属账号加密网 ({c.EffectiveVpnIp}/16)...");
            _ = PollEasyTierStatusAsync();
        }
    }

    // ==================== REGIONAL RELAY PRESETS (上海/南京/北京) ====================

    private void RelayRegion_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button btn || btn.Tag is not string region) return;
        _settings.Current.RelayRegionPreset = region;
        _settings.Current.P2pRelayServers = region switch
        {
            "shanghai" => $"{AppSettings.RelayShanghai},{AppSettings.RelayNanjing}",
            "nanjing" => $"{AppSettings.RelayNanjing},{AppSettings.RelayShanghai}",
            "beijing" => $"{AppSettings.RelayBeijing},{AppSettings.RelayShanghai}",
            _ => AppSettings.DefaultP2pRelays
        };
        _settings.Save();
        TxtRelayServers.Text = _settings.Current.P2pRelayServers;
        HighlightRelayRegionPills();
        _easyTier.StartHostNode();
        AppendLog($"[中继优化] 已切换国内中继地域策略为: {region}，正在重连低延迟节点...");
    }

    private void HighlightRelayRegionPills()
    {
        string cur = (_settings.Current.RelayRegionPreset ?? "auto").ToLowerInvariant();
        var map = new (System.Windows.Controls.Button? Btn, string Tag)[]
        {
            (BtnRegionAuto, "auto"),
            (BtnRegionSh, "shanghai"),
            (BtnRegionNj, "nanjing"),
            (BtnRegionBj, "beijing")
        };
        foreach (var (btn, tag) in map)
        {
            if (btn == null) continue;
            bool active = cur == tag;
            btn.Background = (System.Windows.Media.Brush)Resources[active ? "AccentSoftBrush" : "BgSubCardBrush"];
            btn.Foreground = (System.Windows.Media.Brush)Resources[active ? "AccentSoftTextBrush" : "TextSecondaryBrush"];
            btn.BorderBrush = (System.Windows.Media.Brush)Resources[active ? "AccentBrush" : "BorderSubtleBrush"];
        }
    }

    // ==================== REAL-TIME SCREEN WALL (屏幕墙) ====================

    private void ToggleScreenWall_Click(object sender, RoutedEventArgs e)
    {
        _screenWallEnabled = !_screenWallEnabled;
        BtnToggleScreenWall.Content = _screenWallEnabled ? "⏸ 暂停预览" : "▶ 开启实时墙";
        LblScreenWallBadge.Text = _screenWallEnabled ? "实时刷新中" : "已暂停";
        if (_screenWallEnabled) _ = RefreshScreenWallAsync();
    }

    private void RefreshScreenWallNow_Click(object sender, RoutedEventArgs e) => _ = RefreshScreenWallAsync();

    private sealed class ScreenWallTarget
    {
        public string Key { get; set; } = "";
        public string Title { get; set; } = "";
        public string Subtitle { get; set; } = "";
        public string HostIp { get; set; } = "";
        public int CoordPort { get; set; } = 47991;
        public string DeviceId { get; set; } = "";
        public bool IsSelf { get; set; }
    }

    private List<ScreenWallTarget> CollectScreenWallTargets()
    {
        var list = new List<ScreenWallTarget>
        {
            new()
            {
                Key = "self",
                Title = $"{_settings.Current.EffectiveDeviceName} (本机)",
                Subtitle = $"● 实时画面 · {_sunshine.DetectedEncoderSummary}",
                IsSelf = true
            }
        };

        foreach (var peer in _easyTier.AccountPeers)
        {
            string lat = peer.LatencyMs > 0 ? $" · {peer.LatencyMs}ms" : "";
            list.Add(new ScreenWallTarget
            {
                Key = "acct_" + peer.DeviceId,
                Title = string.IsNullOrWhiteSpace(peer.HostName) ? $"同账号电脑 {peer.DeviceId}" : peer.HostName,
                Subtitle = (peer.IsDirectP2p ? "⚡ 同账号 P2P" : "☁ 同账号中继") + lat + $" · {peer.VpnIp}",
                HostIp = peer.VpnIp,
                CoordPort = peer.CoordPort,
                DeviceId = peer.DeviceId,
                IsSelf = false
            });
        }

        foreach (var lan in _lanHosts.Where(h => !h.IsSelf && h.SunshineReady))
        {
            if (list.Any(x => !string.IsNullOrEmpty(lan.DeviceId) && x.DeviceId == lan.DeviceId)) continue;
            list.Add(new ScreenWallTarget
            {
                Key = "lan_" + lan.DeviceId,
                Title = lan.HostName,
                Subtitle = $"● 局域网实时 · {lan.LanIp}",
                HostIp = lan.LanIp,
                CoordPort = lan.CoordPort,
                DeviceId = lan.DeviceId,
                IsSelf = false
            });
        }
        return list;
    }

    private void EnsureScreenWallCards(List<ScreenWallTarget> targets)
    {
        var currentKeys = new HashSet<string>(targets.Select(t => t.Key));
        bool needRebuild = _screenWallImgMap.Count != targets.Count || !_screenWallImgMap.Keys.All(currentKeys.Contains);
        if (!needRebuild)
        {
            foreach (var t in targets)
            {
                if (_screenWallMetaMap.TryGetValue(t.Key, out var tb)) tb.Text = t.Subtitle;
            }
            return;
        }

        ScreenWallWrap.Children.Clear();
        _screenWallImgMap.Clear();
        _screenWallMetaMap.Clear();

        foreach (var t in targets)
        {
            var card = new Border
            {
                Width = 252,
                Background = (System.Windows.Media.Brush)Resources["BgSubCardBrush"],
                BorderBrush = (System.Windows.Media.Brush)Resources["BorderSubtleBrush"],
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(8),
                Margin = new Thickness(0, 0, 10, 8),
                Cursor = t.IsSelf ? System.Windows.Input.Cursors.Arrow : System.Windows.Input.Cursors.Hand
            };

            var sp = new StackPanel();
            var imgFrame = new Border
            {
                Height = 132,
                CornerRadius = new CornerRadius(8),
                Background = new SolidColorBrush(System.Windows.Media.Color.FromRgb(15, 23, 42)),
                ClipToBounds = true
            };
            var img = new System.Windows.Controls.Image
            {
                Stretch = Stretch.UniformToFill
            };
            RenderOptions.SetBitmapScalingMode(img, BitmapScalingMode.Linear);
            imgFrame.Child = img;
            sp.Children.Add(imgFrame);

            var footer = new Grid { Margin = new Thickness(2, 7, 2, 0) };
            footer.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            footer.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var textCol = new StackPanel();
            textCol.Children.Add(new TextBlock
            {
                Text = t.Title,
                FontSize = 12.5,
                FontWeight = FontWeights.SemiBold,
                Foreground = (System.Windows.Media.Brush)Resources["TextPrimaryBrush"],
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            var metaTb = new TextBlock
            {
                Text = t.Subtitle,
                FontSize = 10.5,
                Foreground = (System.Windows.Media.Brush)Resources["TextSecondaryBrush"],
                TextTrimming = TextTrimming.CharacterEllipsis,
                Margin = new Thickness(0, 2, 0, 0)
            };
            textCol.Children.Add(metaTb);
            footer.Children.Add(textCol);

            if (!t.IsSelf)
            {
                var btnCtrl = new System.Windows.Controls.Button
                {
                    Content = "远控",
                    Style = (Style)FindResource("GtPrimaryBtn"),
                    Padding = new Thickness(9, 4, 9, 4),
                    FontSize = 11,
                    VerticalAlignment = VerticalAlignment.Center
                };
                btnCtrl.Click += async (_, _) => await StartDesktopStreamAsync(t.HostIp, t.DeviceId, "");
                Grid.SetColumn(btnCtrl, 1);
                footer.Children.Add(btnCtrl);
                imgFrame.MouseLeftButtonUp += async (_, _) => await StartDesktopStreamAsync(t.HostIp, t.DeviceId, "");
            }

            sp.Children.Add(footer);
            card.Child = sp;
            ScreenWallWrap.Children.Add(card);
            _screenWallImgMap[t.Key] = img;
            _screenWallMetaMap[t.Key] = metaTb;
        }
    }

    private async Task RefreshScreenWallAsync()
    {
        if (!_screenWallEnabled || _screenWallBusy || _isExiting) return;
        if (_currentPage != 0 || !IsVisible || WindowState == WindowState.Minimized) return;

        _screenWallBusy = true;
        try
        {
            var targets = CollectScreenWallTargets();
            EnsureScreenWallCards(targets);
            string acctAuth = _settings.Current.AccountLoggedIn ? _settings.Current.AccountAuthToken : "";

            foreach (var t in targets)
            {
                byte[]? jpeg = null;
                if (t.IsSelf)
                {
                    jpeg = await Task.Run(() => _sunshine.CaptureScreenPreviewJpeg(384, 52).JpegBytes);
                }
                else if (!string.IsNullOrWhiteSpace(t.HostIp))
                {
                    try
                    {
                        string url = $"http://{t.HostIp}:{t.CoordPort}/api/v1/screen/preview?w=384&q=52&acctAuth={Uri.EscapeDataString(acctAuth)}";
                        jpeg = await _previewHttp.GetByteArrayAsync(url);
                    }
                    catch { }
                }

                if (jpeg != null && jpeg.Length > 100 && _screenWallImgMap.TryGetValue(t.Key, out var imgCtrl))
                {
                    var bmp = DecodeFrozenBitmap(jpeg);
                    if (bmp != null) imgCtrl.Source = bmp;
                }
            }
        }
        catch { }
        finally { _screenWallBusy = false; }
    }

    private static BitmapImage? DecodeFrozenBitmap(byte[] jpeg)
    {
        try
        {
            using var ms = new MemoryStream(jpeg);
            var bi = new BitmapImage();
            bi.BeginInit();
            bi.CacheOption = BitmapCacheOption.OnLoad;
            bi.StreamSource = ms;
            bi.EndInit();
            bi.Freeze();
            return bi;
        }
        catch { return null; }
    }

    private void MinWindow_Click(object sender, RoutedEventArgs e) => WindowState = WindowState.Minimized;

    private void MaxWindow_Click(object sender, RoutedEventArgs e)
    {
        WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;
        BtnMaxRestore.Content = WindowState == WindowState.Maximized ? "❐" : "□";
    }

    private void CloseWindow_Click(object sender, RoutedEventArgs e)
    {
        if (_settings.Current.MinimizeToTrayOnClose)
        {
            Hide();
            _tray?.ShowMinimizedBalloon();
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
        try { Hide(); } catch { }
        try { _statusTimer.Stop(); } catch { }
        try { _p2pPollTimer.Stop(); } catch { }
        try { _screenWallTimer.Stop(); } catch { }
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
            Hide();
            _tray?.ShowMinimizedBalloon();
            return;
        }
        base.OnClosing(e);
    }
}
