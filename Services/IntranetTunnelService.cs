using System.Diagnostics;
using System.Net;
using System.Net.Http;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.RegularExpressions;
using System.Xml.Linq;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

/// <summary>
/// Unified Intranet Penetration Engine for MoonShineLink PRO v3.0:
///   1. Native Public IPv6 Direct Penetration (zero server, zero speed limit, 10-25ms!)
///   2. Pure-C# Router UPnP IGD Automatic Port Mapping (zero server, auto public IPv4 check!)
///   3. Bundled Official FRP v0.72 (frpc.exe) Intranet Penetration (VPS frps / SakuraFrp / OpenFrp / ChmlFrp)
///   4. Custom DDNS / Public Host / Tailscale / ZeroTier Direct Mapping
/// </summary>
public sealed class IntranetTunnelService : IDisposable
{
    private readonly SettingsStore _settings;
    private readonly EmbeddedRuntimeExtractor _extractor;
    private readonly ChildProcessJobObject _job;
    private readonly Action<string> _log;

    private Process? _frpProcess;
    private volatile bool _disposed;
    private readonly object _lock = new();

    public string PublicIpv6 { get; private set; } = "";
    public string DetectedOverlayVpnIp { get; private set; } = "";
    public string DetectedOverlayVpnName { get; private set; } = "";
    public bool Ipv6ReachableLocally { get; private set; }
    public string UpnpExternalIpv4 { get; private set; } = "";
    public bool UpnpExternalIsPublic { get; private set; }
    public int UpnpMappedPortCount { get; private set; }
    public string UpnpStatusText { get; private set; } = "未探测";

    public bool IsFrpRunning => _frpProcess != null && !_frpProcess.HasExited;
    public bool IsFrpConnected { get; private set; }
    public string FrpStatusText { get; private set; } = "未启用";
    public string LastFrpError { get; private set; } = "";

    public event Action? StateChanged;

    public IntranetTunnelService(
        SettingsStore settings,
        EmbeddedRuntimeExtractor extractor,
        ChildProcessJobObject job,
        Action<string> log)
    {
        _settings = settings;
        _extractor = extractor;
        _job = job;
        _log = log;
    }

    public string EffectiveTunnelHost
    {
        get
        {
            var s = _settings.Current;
            if (string.Equals(s.TunnelMode, "frp", StringComparison.OrdinalIgnoreCase))
            {
                if (!string.IsNullOrWhiteSpace(s.FrpPublicHost)) return s.FrpPublicHost.Trim();
                if (!string.IsNullOrWhiteSpace(s.FrpServerAddr)) return s.FrpServerAddr.Trim();
            }
            else if (string.Equals(s.TunnelMode, "custom", StringComparison.OrdinalIgnoreCase))
            {
                if (!string.IsNullOrWhiteSpace(s.CustomPublicHost)) return s.CustomPublicHost.Trim();
            }
            else if (string.Equals(s.TunnelMode, "ipv6_upnp", StringComparison.OrdinalIgnoreCase))
            {
                if (UpnpExternalIsPublic && UpnpMappedPortCount > 0 && !string.IsNullOrWhiteSpace(UpnpExternalIpv4))
                {
                    return UpnpExternalIpv4;
                }
            }
            else if (string.Equals(s.TunnelMode, "p2p_smart", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(DetectedOverlayVpnIp))
        {
            return DetectedOverlayVpnIp;
        }
        return "";
    }
}

    public string EffectiveIpv6 =>
        _settings.Current.EnableIpv6Direct
        && string.Equals(_settings.Current.TunnelMode, "ipv6_upnp", StringComparison.OrdinalIgnoreCase)
            ? PublicIpv6
            : "";

    public int EffectiveHttpPort
    {
        get
        {
            var s = _settings.Current;
            if (string.Equals(s.TunnelMode, "custom", StringComparison.OrdinalIgnoreCase) && s.CustomHttpPort > 0)
                return s.CustomHttpPort;
            if (string.Equals(s.TunnelMode, "frp", StringComparison.OrdinalIgnoreCase) && !s.FrpUseRawConfig)
                return ClampPort(s.SunshineHttpPort + s.FrpRemotePortOffset, s.SunshineHttpPort);
            return s.SunshineHttpPort;
        }
    }

    public int EffectiveHttpsPort
    {
        get
        {
            var s = _settings.Current;
            if (string.Equals(s.TunnelMode, "custom", StringComparison.OrdinalIgnoreCase) && s.CustomHttpsPort > 0)
                return s.CustomHttpsPort;
            if (string.Equals(s.TunnelMode, "frp", StringComparison.OrdinalIgnoreCase) && !s.FrpUseRawConfig)
                return ClampPort(s.SunshineHttpsPort + s.FrpRemotePortOffset, s.SunshineHttpsPort);
            return s.SunshineHttpsPort;
        }
    }

    public int EffectiveCoordPort
    {
        get
        {
            var s = _settings.Current;
            if (string.Equals(s.TunnelMode, "custom", StringComparison.OrdinalIgnoreCase) && s.CustomCoordPort > 0)
                return s.CustomCoordPort;
            if (string.Equals(s.TunnelMode, "frp", StringComparison.OrdinalIgnoreCase) && !s.FrpUseRawConfig)
                return ClampPort(s.CoordinatorPort + s.FrpRemotePortOffset, s.CoordinatorPort);
            return s.CoordinatorPort;
        }
    }

    public int EffectiveRtspPort
    {
        get
        {
            var s = _settings.Current;
            if (string.Equals(s.TunnelMode, "custom", StringComparison.OrdinalIgnoreCase) && s.CustomRtspPort > 0)
                return s.CustomRtspPort;
            if (string.Equals(s.TunnelMode, "frp", StringComparison.OrdinalIgnoreCase) && !s.FrpUseRawConfig)
                return ClampPort(48010 + s.FrpRemotePortOffset, 48010);
            return 48010;
        }
    }

    public bool IsAnyPenetrationReady =>
        (string.Equals(_settings.Current.TunnelMode, "p2p_smart", StringComparison.OrdinalIgnoreCase) && (_settings.Current.EnableP2pHost || !string.IsNullOrWhiteSpace(DetectedOverlayVpnIp)))
        || (string.Equals(_settings.Current.TunnelMode, "frp", StringComparison.OrdinalIgnoreCase) && IsFrpConnected)
        || (string.Equals(_settings.Current.TunnelMode, "custom", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(_settings.Current.CustomPublicHost))
        || !string.IsNullOrWhiteSpace(EffectiveIpv6)
        || (UpnpExternalIsPublic && UpnpMappedPortCount > 0);

    public string GetTopStatusBadgeText()
    {
        var s = _settings.Current;
        if (string.Equals(s.TunnelMode, "disabled", StringComparison.OrdinalIgnoreCase))
            return "仅局域网直连";
        if (string.Equals(s.TunnelMode, "p2p_smart", StringComparison.OrdinalIgnoreCase))
        {
            if (!string.IsNullOrWhiteSpace(DetectedOverlayVpnIp))
                return $"智能 P2P 打洞 + {DetectedOverlayVpnName} ({DetectedOverlayVpnIp})";
            return s.EnableP2pHost ? "智能 P2P UDP 打洞就绪 (免 IPv6)" : "待开启 P2P 异地直连";
        }
        if (string.Equals(s.TunnelMode, "frp", StringComparison.OrdinalIgnoreCase))
        {
            if (IsFrpConnected) return $"FRP 穿透在线 ({EffectiveTunnelHost})";
            if (IsFrpRunning) return "FRP 正在连接穿透服...";
            return "FRP 未启动（请在穿透中心配置）";
        }
        if (string.Equals(s.TunnelMode, "custom", StringComparison.OrdinalIgnoreCase))
        {
            return !string.IsNullOrWhiteSpace(s.CustomPublicHost)
                ? $"自定义穿透 ({s.CustomPublicHost})"
                : "自定义穿透未填写地址";
        }
        if (!string.IsNullOrWhiteSpace(PublicIpv6) && UpnpExternalIsPublic && UpnpMappedPortCount > 0)
            return $"双栈穿透就绪 (IPv6 + UPnP)";
        if (!string.IsNullOrWhiteSpace(PublicIpv6))
            return $"公网 IPv6 直连穿透就绪";
        if (UpnpExternalIsPublic && UpnpMappedPortCount > 0)
            return $"UPnP 公网穿透 ({UpnpExternalIpv4})";
        return "内网穿透待配置 (可启 FRP)";
    }

    public async Task StartOrRefreshAsync(CancellationToken ct = default)
    {
        SystemIntegrationService.EnsureP2pFirewallRulesSilent();

        var s = _settings.Current;
        RefreshGlobalIpv6();

        if (string.Equals(s.TunnelMode, "disabled", StringComparison.OrdinalIgnoreCase))
        {
            StopFrp();
            UpnpStatusText = "已关闭外网穿透";
            StateChanged?.Invoke();
            return;
        }

        if (string.Equals(s.TunnelMode, "frp", StringComparison.OrdinalIgnoreCase))
        {
            StartFrpClient();
        }
        else
        {
            StopFrp();
        }

        if (s.AutoEnableUpnp && string.Equals(s.TunnelMode, "ipv6_upnp", StringComparison.OrdinalIgnoreCase))
        {
            await RunUpnpAutoMapAsync(ct);
        }

        await ProbeIpv6LocalReadinessAsync(ct);
        StateChanged?.Invoke();
    }

    public void RefreshGlobalIpv6()
    {
        var (ovIp, ovName) = SystemIntegrationService.DetectOverlayVpnIPv4();
        DetectedOverlayVpnIp = ovIp;
        DetectedOverlayVpnName = ovName;
        if (!string.IsNullOrEmpty(ovIp))
        {
            _log($"[异地直连] 自动识别到本机 {ovName} 组网 IP: {ovIp}（已自动写入扫码配置）");
        }

        PublicIpv6 = DetectBestGlobalIpv6();
        if (!string.IsNullOrEmpty(PublicIpv6) && string.Equals(_settings.Current.TunnelMode, "ipv6_upnp", StringComparison.OrdinalIgnoreCase))
        {
            _log($"[内网穿透] 检测到本机公网 IPv6 直连地址: {PublicIpv6}");
        }
    }

    public static string DetectBestGlobalIpv6()
    {
        var candidates = new List<(int Score, string Addr)>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback ||
                    ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;

                string desc = (ni.Name + " " + ni.Description).ToLowerInvariant();
                if (desc.Contains("virtual") || desc.Contains("vmware") || desc.Contains("vbox") ||
                    desc.Contains("hyper-v") || desc.Contains("vethernet") || desc.Contains("wsl") ||
                    desc.Contains("clash") || desc.Contains("mihomo") || desc.Contains("wintun") ||
                    desc.Contains("tailscale") || desc.Contains("zerotier") || desc.Contains("easytier"))
                {
                    continue;
                }

                var props = ni.GetIPProperties();
                bool isEth = ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet;
                foreach (var ua in props.UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetworkV6) continue;
                    var ip = ua.Address;
                    if (ip.IsIPv6LinkLocal || ip.IsIPv6SiteLocal || ip.IsIPv6Multicast || IPAddress.IsLoopback(ip))
                        continue;
                    byte[] b = ip.GetAddressBytes();
                    // Global unicast IPv6 starts with 2000::/3 (first byte 0x20..0x3F)
                    if ((b[0] & 0xE0) != 0x20) continue;

                    // Prefer non-temporary stable DHCPv6/SLAAC address if available, Ethernet over Wi-Fi
                    int score = isEth ? 0 : 10;
                    if (ua.SuffixOrigin == SuffixOrigin.Random) score += 2;
                    string s = ip.ToString();
                    int zoneIdx = s.IndexOf('%');
                    if (zoneIdx > 0) s = s[..zoneIdx];
                    candidates.Add((score, s));
                }
            }
        }
        catch { }
        return candidates.OrderBy(c => c.Score).Select(c => c.Addr).FirstOrDefault() ?? "";
    }

    private async Task ProbeIpv6LocalReadinessAsync(CancellationToken ct)
    {
        Ipv6ReachableLocally = false;
        if (string.IsNullOrEmpty(PublicIpv6)) return;
        try
        {
            using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(2) };
            using var resp = await http.GetAsync($"http://[{PublicIpv6}]:{_settings.Current.CoordinatorPort}/api/v1/ping", ct);
            Ipv6ReachableLocally = resp.IsSuccessStatusCode;
        }
        catch
        {
            Ipv6ReachableLocally = false;
        }
    }

    // ==================== BUILT-IN FRP v0.72 CLIENT MANAGER ====================

    public void StartFrpClient()
    {
        lock (_lock)
        {
            StopFrpInternal();
            var s = _settings.Current;

            if (!File.Exists(_extractor.FrpcExePath))
            {
                FrpStatusText = "frpc.exe 未就绪";
                LastFrpError = "内置 frpc.exe 缺失";
                _log("[FRP 穿透] 错误: 未找到内置 frpc.exe");
                StateChanged?.Invoke();
                return;
            }

            string configPath;
            if (s.FrpUseRawConfig)
            {
                if (string.IsNullOrWhiteSpace(s.FrpRawConfigText))
                {
                    FrpStatusText = "请先粘贴 frpc.toml / frpc.ini 配置";
                    StateChanged?.Invoke();
                    return;
                }
                bool looksIni = s.FrpRawConfigText.Contains("[common]", StringComparison.OrdinalIgnoreCase);
                configPath = Path.Combine(_settings.DataDirectory, looksIni ? "frpc-custom.ini" : "frpc-custom.toml");
                File.WriteAllText(configPath, s.FrpRawConfigText, new UTF8Encoding(false));
            }
            else
            {
                if (string.IsNullOrWhiteSpace(s.FrpServerAddr))
                {
                    FrpStatusText = "请填写 FRP 穿透服务器地址";
                    StateChanged?.Invoke();
                    return;
                }
                configPath = Path.Combine(_settings.DataDirectory, "frpc.toml");
                string toml = BuildGeneratedFrpcToml();
                File.WriteAllText(configPath, toml, new UTF8Encoding(false));
            }

            var psi = new ProcessStartInfo
            {
                FileName = _extractor.FrpcExePath,
                Arguments = $"-c \"{configPath}\"",
                WorkingDirectory = _extractor.FrpDir,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };

            _frpProcess = Process.Start(psi);
            if (_frpProcess == null)
            {
                FrpStatusText = "启动 frpc 失败";
                LastFrpError = "无法创建 frpc.exe 进程";
                StateChanged?.Invoke();
                return;
            }
            _job.AddProcess(_frpProcess);
            IsFrpConnected = false;
            LastFrpError = "";
            FrpStatusText = "正在连接穿透服务器...";

            void HandleFrpLine(string? line)
            {
                if (string.IsNullOrWhiteSpace(line)) return;
                if (line.Contains("start proxy success", StringComparison.OrdinalIgnoreCase)
                    || line.Contains("login to server success", StringComparison.OrdinalIgnoreCase))
                {
                    if (!IsFrpConnected)
                    {
                        IsFrpConnected = true;
                        FrpStatusText = $"穿透已连通 ({EffectiveTunnelHost})";
                        _log($"[FRP 穿透] 隧道上线成功: {line}");
                        StateChanged?.Invoke();
                    }
                }
                else if (line.Contains("error", StringComparison.OrdinalIgnoreCase)
                         || line.Contains("failed", StringComparison.OrdinalIgnoreCase)
                         || line.Contains("invalid", StringComparison.OrdinalIgnoreCase))
                {
                    LastFrpError = line.Trim();
                    FrpStatusText = "连接异常: " + (LastFrpError.Length > 48 ? LastFrpError[..48] + "..." : LastFrpError);
                    _log($"[FRP 穿透] {line}");
                    StateChanged?.Invoke();
                }
            }

            _frpProcess.OutputDataReceived += (_, e) => HandleFrpLine(e.Data);
            _frpProcess.ErrorDataReceived += (_, e) => HandleFrpLine(e.Data);
            _frpProcess.Exited += (_, _) =>
            {
                IsFrpConnected = false;
                if (!_disposed && string.IsNullOrEmpty(LastFrpError))
                {
                    FrpStatusText = "frpc 已停止";
                }
                StateChanged?.Invoke();
            };
            _frpProcess.EnableRaisingEvents = true;
            _frpProcess.BeginOutputReadLine();
            _frpProcess.BeginErrorReadLine();
            _log($"[FRP 穿透] 已启动内置 frpc v0.72 ({(s.FrpUseRawConfig ? "自定义配置模式" : $"{s.FrpServerAddr}:{s.FrpServerPort} · {s.FrpTransportProtocol.ToUpperInvariant()}")})");
            StateChanged?.Invoke();
        }
    }

    public string BuildGeneratedFrpcToml()
    {
        var s = _settings.Current;
        string proto = s.FrpTransportProtocol?.ToLowerInvariant() switch
        {
            "kcp" => "kcp",
            "tcp" => "tcp",
            _ => "quic"
        };
        int offset = s.FrpRemotePortOffset;
        string prefix = "ms-" + (s.DeviceId.Length >= 4 ? s.DeviceId[^4..] : "host");

        var sb = new StringBuilder();
        sb.AppendLine($"serverAddr = \"{s.FrpServerAddr.Trim()}\"");
        sb.AppendLine($"serverPort = {s.FrpServerPort}");
        sb.AppendLine($"transport.protocol = \"{proto}\"");
        sb.AppendLine("loginFailExit = false");
        if (!string.IsNullOrWhiteSpace(s.FrpAuthToken))
        {
            sb.AppendLine("auth.method = \"token\"");
            sb.AppendLine($"auth.token = \"{s.FrpAuthToken.Trim()}\"");
        }
        sb.AppendLine();

        // Full Sunshine + Coordinator TCP & UDP port mappings
        (string Name, string Type, int LocalPort)[] proxies =
        {
            ("http",  "tcp", s.SunshineHttpPort),
            ("https", "tcp", s.SunshineHttpsPort),
            ("coord", "tcp", s.CoordinatorPort),
            ("rtsp",  "tcp", 48010),
            ("video", "udp", 47998),
            ("ctrl",  "udp", 47999),
            ("audio", "udp", 48000),
            ("mic",   "udp", 48002),
            ("ping",  "udp", 48010)
        };

        foreach (var p in proxies)
        {
            int remotePort = ClampPort(p.LocalPort + offset, p.LocalPort);
            sb.AppendLine("[[proxies]]");
            sb.AppendLine($"name = \"{prefix}-{p.Name}-{p.Type}\"");
            sb.AppendLine($"type = \"{p.Type}\"");
            sb.AppendLine("localIP = \"127.0.0.1\"");
            sb.AppendLine($"localPort = {p.LocalPort}");
            sb.AppendLine($"remotePort = {remotePort}");
            sb.AppendLine();
        }
        return sb.ToString();
    }

    public string BuildOneClickFrpsServerScript()
    {
        var s = _settings.Current;
        int port = s.FrpServerPort > 0 ? s.FrpServerPort : 7000;
        string proto = (s.FrpTransportProtocol ?? "quic").ToLowerInvariant();
        string udpBindLine = proto == "kcp"
            ? $"kcpBindPort = {port}"
            : $"quicBindPort = {port}";
        string token = string.IsNullOrWhiteSpace(s.FrpAuthToken)
            ? "MoonShine_" + (s.DeviceId.Length >= 6 ? s.DeviceId[^6..] : "202688")
            : s.FrpAuthToken.Trim();
        return
            $"# 在阿里云 / 腾讯云 / 轻量云服务器 (Linux x64) 执行以下命令即可 10 秒搭好专属 0 限速穿透服：\n" +
            $"mkdir -p ~/frps && cd ~/frps\n" +
            $"curl -L -o frp.tar.gz https://github.com/fatedier/frp/releases/download/v0.72.0/frp_0.72.0_linux_amd64.tar.gz\n" +
            $"tar -xzf frp.tar.gz --strip-components=1\n" +
            $"cat > frps.toml << 'EOF'\n" +
            $"bindPort = {port}\n" +
            $"{udpBindLine}\n" +
            $"auth.method = \"token\"\n" +
            $"auth.token = \"{token}\"\n" +
            $"EOF\n" +
            $"nohup ./frps -c frps.toml > frps.log 2>&1 &\n" +
            $"# 提示：请同时在云服务器安全组放行 TCP/UDP {port} 与 TCP/UDP 47984-48010";
    }

    public void StopFrp()
    {
        lock (_lock)
        {
            StopFrpInternal();
            FrpStatusText = "未启动";
            StateChanged?.Invoke();
        }
    }

    private void StopFrpInternal()
    {
        IsFrpConnected = false;
        try
        {
            if (_frpProcess != null && !_frpProcess.HasExited)
            {
                _frpProcess.Kill(entireProcessTree: true);
                _frpProcess.WaitForExit(1500);
            }
        }
        catch { }
        _frpProcess?.Dispose();
        _frpProcess = null;
    }

    // ==================== PURE-C# UPNP IGD AUTO PORT MAPPER ====================

    public async Task RunUpnpAutoMapAsync(CancellationToken ct = default)
    {
        UpnpMappedPortCount = 0;
        UpnpExternalIpv4 = "";
        UpnpExternalIsPublic = false;
        UpnpStatusText = "正在发现路由器 UPnP IGD...";
        StateChanged?.Invoke();

        try
        {
            string? location = await DiscoverUpnpIgdLocationAsync(ct);
            if (string.IsNullOrEmpty(location))
            {
                UpnpStatusText = "未发现开启 UPnP 的路由器（建议使用公网 IPv6 或 FRP 穿透）";
                StateChanged?.Invoke();
                return;
            }

            var (controlUrl, serviceType) = await ParseUpnpControlUrlAsync(location, ct);
            if (string.IsNullOrEmpty(controlUrl) || string.IsNullOrEmpty(serviceType))
            {
                UpnpStatusText = "路由器未暴露 WANIPConnection 端口映射服务";
                StateChanged?.Invoke();
                return;
            }

            string extIp = await QueryUpnpExternalIpAsync(controlUrl, serviceType, ct);
            UpnpExternalIpv4 = extIp;
            UpnpExternalIsPublic = !string.IsNullOrEmpty(extIp) && IsPublicIpv4(extIp);

            string localIp = LanDiscoveryService.GetActiveLanIPv4Addresses().FirstOrDefault() ?? "";
            if (string.IsNullOrEmpty(localIp))
            {
                UpnpStatusText = "无法确定本机局域网 IP";
                StateChanged?.Invoke();
                return;
            }

            var s = _settings.Current;
            (string Proto, int Port)[] mappings =
            {
                ("TCP", s.SunshineHttpPort),
                ("TCP", s.SunshineHttpsPort),
                ("TCP", s.CoordinatorPort),
                ("TCP", 48010),
                ("UDP", 47998),
                ("UDP", 47999),
                ("UDP", 48000),
                ("UDP", 48002),
                ("UDP", 48010)
            };

            int ok = 0;
            foreach (var m in mappings)
            {
                if (await AddUpnpPortMappingAsync(controlUrl, serviceType, m.Proto, m.Port, localIp, ct))
                    ok++;
            }
            UpnpMappedPortCount = ok;

            if (UpnpExternalIsPublic && ok > 0)
            {
                UpnpStatusText = $"✅ UPnP 已自动映射 {ok}/{mappings.Length} 端口 · 公网 IPv4: {extIp}";
                _log($"[内网穿透] {UpnpStatusText}");
            }
            else if (ok > 0)
            {
                UpnpStatusText = $"⚠ 路由器已映射 {ok} 端口，但外网 IP ({extIp}) 属运营商内网 CGNAT，外网请用公网 IPv6 或 FRP";
                _log($"[内网穿透] {UpnpStatusText}");
            }
            else
            {
                UpnpStatusText = "路由器拒绝了 UPnP 端口映射请求";
            }
        }
        catch (Exception ex)
        {
            UpnpStatusText = $"UPnP 探测异常: {ex.Message}";
        }
        StateChanged?.Invoke();
    }

    private static async Task<string?> DiscoverUpnpIgdLocationAsync(CancellationToken ct)
    {
        string[] searchTargets =
        {
            "urn:schemas-upnp-org:device:InternetGatewayDevice:1",
            "urn:schemas-upnp-org:service:WANIPConnection:1",
            "urn:schemas-upnp-org:service:WANPPPConnection:1"
        };

        using var udp = new UdpClient();
        udp.Client.ReceiveTimeout = 1200;
        var mcast = new IPEndPoint(IPAddress.Parse("239.255.255.250"), 1900);

        foreach (string st in searchTargets)
        {
            string req = $"M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: {st}\r\n\r\n";
            byte[] bytes = Encoding.ASCII.GetBytes(req);
            try { await udp.SendAsync(bytes, mcast, ct); } catch { }
        }

        DateTime deadline = DateTime.UtcNow.AddMilliseconds(1800);
        while (DateTime.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            try
            {
                using var waitCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                waitCts.CancelAfter(Math.Max(100, (int)(deadline - DateTime.UtcNow).TotalMilliseconds));
                var res = await udp.ReceiveAsync(waitCts.Token);
                string text = Encoding.ASCII.GetString(res.Buffer);
                var m = Regex.Match(text, @"LOCATION:\s*(http[^\r\n]+)", RegexOptions.IgnoreCase);
                if (m.Success) return m.Groups[1].Value.Trim();
            }
            catch { break; }
        }
        return null;
    }

    private static async Task<(string ControlUrl, string ServiceType)> ParseUpnpControlUrlAsync(string location, CancellationToken ct)
    {
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(3) };
        string xml = await http.GetStringAsync(location, ct);
        var doc = XDocument.Parse(xml);
        var baseUri = new Uri(location);

        foreach (var svc in doc.Descendants().Where(e => e.Name.LocalName == "service"))
        {
            string st = svc.Elements().FirstOrDefault(e => e.Name.LocalName == "serviceType")?.Value ?? "";
            if (st.Contains("WANIPConnection", StringComparison.OrdinalIgnoreCase)
                || st.Contains("WANPPPConnection", StringComparison.OrdinalIgnoreCase))
            {
                string ctrl = svc.Elements().FirstOrDefault(e => e.Name.LocalName == "controlURL")?.Value ?? "";
                if (!string.IsNullOrEmpty(ctrl))
                {
                    var resolved = new Uri(baseUri, ctrl);
                    return (resolved.ToString(), st);
                }
            }
        }
        return ("", "");
    }

    private static async Task<string> QueryUpnpExternalIpAsync(string controlUrl, string serviceType, CancellationToken ct)
    {
        string body =
            "<?xml version=\"1.0\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            $"<s:Body><u:GetExternalIPAddress xmlns:u=\"{serviceType}\"/></s:Body></s:Envelope>";
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(3) };
        using var req = new HttpRequestMessage(HttpMethod.Post, controlUrl);
        req.Headers.Add("SOAPACTION", $"\"{serviceType}#GetExternalIPAddress\"");
        req.Content = new StringContent(body, Encoding.UTF8, "text/xml");
        using var resp = await http.SendAsync(req, ct);
        if (!resp.IsSuccessStatusCode) return "";
        string xml = await resp.Content.ReadAsStringAsync(ct);
        var m = Regex.Match(xml, @"<NewExternalIPAddress>([^<]+)</NewExternalIPAddress>", RegexOptions.IgnoreCase);
        return m.Success ? m.Groups[1].Value.Trim() : "";
    }

    private static async Task<bool> AddUpnpPortMappingAsync(string controlUrl, string serviceType, string proto, int port, string localIp, CancellationToken ct)
    {
        string body =
            "<?xml version=\"1.0\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            $"<s:Body><u:AddPortMapping xmlns:u=\"{serviceType}\">" +
            "<NewRemoteHost></NewRemoteHost>" +
            $"<NewExternalPort>{port}</NewExternalPort>" +
            $"<NewProtocol>{proto}</NewProtocol>" +
            $"<NewInternalPort>{port}</NewInternalPort>" +
            $"<NewInternalClient>{localIp}</NewInternalClient>" +
            "<NewEnabled>1</NewEnabled>" +
            "<NewPortMappingDescription>MoonShineLink</NewPortMappingDescription>" +
            "<NewLeaseDuration>0</NewLeaseDuration>" +
            "</u:AddPortMapping></s:Body></s:Envelope>";
        try
        {
            using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(2) };
            using var req = new HttpRequestMessage(HttpMethod.Post, controlUrl);
            req.Headers.Add("SOAPACTION", $"\"{serviceType}#AddPortMapping\"");
            req.Content = new StringContent(body, Encoding.UTF8, "text/xml");
            using var resp = await http.SendAsync(req, ct);
            return resp.IsSuccessStatusCode;
        }
        catch
        {
            return false;
        }
    }

    public static bool IsPublicIpv4(string ipStr)
    {
        if (!IPAddress.TryParse(ipStr, out var ip) || ip.AddressFamily != AddressFamily.InterNetwork) return false;
        byte[] b = ip.GetAddressBytes();
        if (b[0] == 10 || b[0] == 127 || b[0] == 0) return false;
        if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return false;
        if (b[0] == 192 && b[1] == 168) return false;
        if (b[0] == 100 && b[1] >= 64 && b[1] <= 127) return false; // CGNAT 100.64.0.0/10
        if (b[0] == 169 && b[1] == 254) return false;
        return true;
    }

    private static int ClampPort(int candidate, int fallback) =>
        candidate >= 1 && candidate <= 65535 ? candidate : fallback;

    public void Dispose()
    {
        _disposed = true;
        StopFrpInternal();
    }
}
