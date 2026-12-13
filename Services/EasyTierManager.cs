using System.Diagnostics;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

public sealed class AccountPeerHost
{
    public string DeviceId { get; set; } = "";
    public string HostName { get; set; } = "";
    public string VpnIp { get; set; } = "";
    public int CoordPort { get; set; } = 47991;
    public int LatencyMs { get; set; } = -1;
    public bool IsDirectP2p { get; set; }
    public string TunnelProto { get; set; } = "";
}

public sealed class EasyTierManager : IDisposable
{
    public const string HostVirtualIp = "10.144.88.1";

    private readonly SettingsStore _settings;
    private readonly EmbeddedRuntimeExtractor _extractor;
    private readonly ChildProcessJobObject _job;
    private readonly Action<string> _log;

    private Process? _hostProcess;
    private Process? _clientTunnelProcess;
    private volatile bool _disposed;

    public bool IsHostRunning => _hostProcess != null && !_hostProcess.HasExited;
    public bool IsClientTunnelRunning => _clientTunnelProcess != null && !_clientTunnelProcess.HasExited;
    public bool IsVirtualNicReady { get; private set; }
    public string VirtualNicStatusText { get; private set; } = "未创建";
    public bool IsRelayConnected { get; private set; }
    public int ConnectedPeerCount { get; private set; }
    public bool HasDirectP2pClient { get; private set; }
    public string BestRelayLatency { get; private set; } = "";
    public string DetectedPublicIpv4 { get; private set; } = "";
    public string DetectedNatType { get; private set; } = "检测中...";
    public string BoundPhysicalIp { get; private set; } = "";
    public bool ProxyBypassActive { get; private set; }
    public string ProxyAdapterName { get; private set; } = "";
    public string ActiveRelayEndpoint { get; private set; } = "";
    public string HostPeerSummary { get; private set; } = "未运行";
    public List<AccountPeerHost> AccountPeers { get; private set; } = new();

    public event Action? StateChanged;
    public event Action? AccountPeersUpdated;

    public EasyTierManager(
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

    public static string DeriveNetworkName(string deviceId)
    {
        string clean = new string(deviceId.Where(char.IsDigit).ToArray());
        return $"moonshine-{clean}";
    }

    public static string DeriveNetworkSecret(string deviceId)
    {
        string clean = new string(deviceId.Where(char.IsDigit).ToArray());
        byte[] hash = SHA256.HashData(Encoding.UTF8.GetBytes($"moonshine-secret-v1-{clean}"));
        var sb = new StringBuilder(24);
        for (int i = 0; i < 12; i++)
        {
            sb.Append(hash[i].ToString("x2"));
        }
        return sb.ToString();
    }

    private static List<string> ResolveRelaysBypassingProxy(IEnumerable<string> rawRelays, string physicalIp, out string resolvedNote)
    {
        var list = new List<string>();
        var notes = new List<string>();
        foreach (string r in rawRelays)
        {
            string trimmed = r.Trim();
            if (Uri.TryCreate(trimmed, UriKind.Absolute, out var u) && !string.IsNullOrWhiteSpace(u.Host))
            {
                string directIp = SystemIntegrationService.ResolveIPv4DirectViaPhysicalNic(u.Host, physicalIp, 1500);
                int port = u.Port > 0 ? u.Port : 11010;
                if (!string.IsNullOrWhiteSpace(directIp))
                {
                    string mapped = $"{u.Scheme}://{directIp}:{port}";
                    if (!list.Contains(mapped, StringComparer.OrdinalIgnoreCase)) list.Add(mapped);
                    string tag = $"{u.Host}->{directIp}:{port}";
                    if (!notes.Contains(tag, StringComparer.OrdinalIgnoreCase)) notes.Add(tag);
                    continue;
                }
            }
            if (!list.Contains(trimmed, StringComparer.OrdinalIgnoreCase)) list.Add(trimmed);
        }
        resolvedNote = notes.Count > 0 ? string.Join(", ", notes) : string.Join(", ", list);
        return list;
    }

    private static string BuildDomesticStunArgs(string physicalIp)
    {
        var stunEndpoints = new List<string>();
        foreach (string sHost in new[] { "stun.miwifi.com", "stun.chat.bilibili.com", "stun.hitv.com" })
        {
            string resolved = SystemIntegrationService.ResolveIPv4DirectViaPhysicalNic(sHost, physicalIp, 1200);
            if (!string.IsNullOrWhiteSpace(resolved))
            {
                string ep = $"{resolved}:3478";
                if (!stunEndpoints.Contains(ep, StringComparer.OrdinalIgnoreCase)) stunEndpoints.Add(ep);
            }
        }
        if (stunEndpoints.Count == 0)
        {
            stunEndpoints.Add("stun.miwifi.com:3478");
            stunEndpoints.Add("stun.chat.bilibili.com:3478");
        }
        return "--stun-servers " + string.Join(" ", stunEndpoints);
    }

    public void StartHostNode()
    {
        if (!_settings.Current.EnableP2pHost)
        {
            StopHostNode();
            _log("EasyTier 异地 P2P 打洞引擎已关闭");
            StateChanged?.Invoke();
            return;
        }
        StopHostNode();

        bool acctMode = _settings.Current.AccountLoggedIn && !string.IsNullOrEmpty(_settings.Current.AccountNetworkName);
        string netName = acctMode ? _settings.Current.AccountNetworkName : DeriveNetworkName(_settings.Current.DeviceId);
        string netSecret = acctMode ? _settings.Current.AccountNetworkSecret : DeriveNetworkSecret(_settings.Current.DeviceId);
        string myVpnIp = _settings.Current.EffectiveVpnIp;
        string myVpnCidr = acctMode ? $"{myVpnIp}/16" : $"{HostVirtualIp}/24";
        string advertisedHost = $"MSPC-{_settings.Current.DeviceId}-{_settings.Current.CoordinatorPort}";
        string tomlPath = Path.Combine(_settings.DataDirectory, "easytier-host.toml");
        string physIp = SystemIntegrationService.DetectPhysicalLanIPv4();
        BoundPhysicalIp = physIp;
        ProxyBypassActive = SystemIntegrationService.IsProxyTunAdapterActive(out string proxyAdapter);
        ProxyAdapterName = proxyAdapter;

        var rawRelays = _settings.Current.GetRelayServerList();
        var relays = ResolveRelaysBypassingProxy(rawRelays, physIp, out string resolvedNote);
        ActiveRelayEndpoint = resolvedNote;

        string listenHost = !string.IsNullOrWhiteSpace(physIp) ? physIp : "0.0.0.0";
        string listeners = _settings.Current.TransportProtocol switch
        {
            "tcp" => $"[\"tcp://{listenHost}:11015\"]",
            "udp" => $"[\"udp://{listenHost}:11015\"]",
            _ => $"[\"udp://{listenHost}:11015\", \"tcp://{listenHost}:11015\"]"
        };
        string defaultProto = string.Equals(_settings.Current.TransportProtocol, "tcp", StringComparison.OrdinalIgnoreCase)
            ? "tcp" : "udp";

        SystemIntegrationService.EnsureP2pFirewallRulesSilent();

        var sb = new StringBuilder();
        sb.AppendLine("instance_name = \"moonshine-vpn\"");
        sb.AppendLine($"hostname = \"{advertisedHost}\"");
        sb.AppendLine($"ipv4 = \"{myVpnCidr}\"");
        sb.AppendLine("dhcp = false");
        sb.AppendLine($"listeners = {listeners}");
        sb.AppendLine();
        sb.AppendLine("[network_identity]");
        sb.AppendLine($"network_name = \"{netName}\"");
        sb.AppendLine($"network_secret = \"{netSecret}\"");
        sb.AppendLine();
        foreach (string relay in relays)
        {
            sb.AppendLine("[[peer]]");
            sb.AppendLine($"uri = \"{relay}\"");
            sb.AppendLine();
        }

        // Custom user port-forward rules (端口映射)
        foreach (var rule in _settings.Current.PortForwardRules.Where(r => r.Enabled && !string.IsNullOrWhiteSpace(r.BindAddr) && !string.IsNullOrWhiteSpace(r.TargetAddr)))
        {
            string proto = string.Equals(rule.Protocol, "udp", StringComparison.OrdinalIgnoreCase) ? "udp" : "tcp";
            sb.AppendLine("[[port_forward]]");
            sb.AppendLine($"proto = \"{proto}\"");
            sb.AppendLine($"bind_addr = \"{rule.BindAddr.Trim()}\"");
            sb.AppendLine($"dst_addr = \"{rule.TargetAddr.Trim()}\"");
            sb.AppendLine();
        }

        sb.AppendLine("[flags]");
        sb.AppendLine("dev_name = \"MoonShineVPN\"");
        sb.AppendLine($"default_protocol = \"{defaultProto}\"");
        sb.AppendLine("no_tun = false");
        sb.AppendLine("bind_device = true");
        sb.AppendLine("enable_ipv6 = false");
        sb.AppendLine("enable_encryption = true");
        sb.AppendLine("latency_first = true");
        sb.AppendLine("multi_thread = true");
        sb.AppendLine("multi_thread_count = 4");
        sb.AppendLine("disable_udp_hole_punching = false");
        sb.AppendLine("disable_tcp_hole_punching = false");
        sb.AppendLine("disable_sym_hole_punching = false");
        sb.AppendLine("mtu = 1360");

        File.WriteAllText(tomlPath, sb.ToString(), new UTF8Encoding(false));

        string stunArgs = BuildDomesticStunArgs(physIp);
        var psi = new ProcessStartInfo
        {
            FileName = _extractor.EasyTierExePath,
            Arguments = $"-c \"{tomlPath}\" --rpc-portal 127.0.0.1:15889 {stunArgs}",
            WorkingDirectory = _extractor.EasyTierDir,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        _hostProcess = Process.Start(psi) ?? throw new InvalidOperationException("无法启动 easytier-core.exe");
        _job.AddProcess(_hostProcess);
        IsRelayConnected = false;
        IsVirtualNicReady = false;
        VirtualNicStatusText = SystemIntegrationService.IsRunningAsAdministrator() ? "正在创建虚拟网卡 MoonShineVPN (10.144.88.1)..." : "⚠ 请以管理员身份运行以创建虚拟网卡";
        ConnectedPeerCount = 0;
        HasDirectP2pClient = false;
        BestRelayLatency = "";
        DetectedNatType = "探测中...";

        _hostProcess.OutputDataReceived += (_, e) =>
        {
            if (string.IsNullOrWhiteSpace(e.Data)) return;
            if (e.Data.Contains("new peer added", StringComparison.OrdinalIgnoreCase)
                || e.Data.Contains("new peer connection added", StringComparison.OrdinalIgnoreCase))
            {
                IsRelayConnected = true;
                _log($"[P2P 引擎] 节点已连通: {e.Data}");
                StateChanged?.Invoke();
            }
            else if (e.Data.Contains("error", StringComparison.OrdinalIgnoreCase)
                     && !e.Data.Contains("connect to peer error", StringComparison.OrdinalIgnoreCase))
            {
                _log($"[P2P 引擎] {e.Data}");
            }
        };
        _hostProcess.ErrorDataReceived += (_, e) =>
        {
            if (!string.IsNullOrWhiteSpace(e.Data))
            {
                _log($"[P2P-Err] {e.Data}");
            }
        };
        _hostProcess.BeginOutputReadLine();
        _hostProcess.BeginErrorReadLine();
        string bypassMsg = ProxyBypassActive ? $" · 已自动绕过 {ProxyAdapterName}" : "";
        string modeTag = acctMode ? $"账号专属网 [{_settings.Current.AccountName}]" : "设备识别码专网";
        _log($"[内置 VPN 引擎] 已启动 Wintun 虚拟网卡 MoonShineVPN ({myVpnCidr} · {modeTag}) · 监听 {listenHost}:11015{bypassMsg} · 中继={resolvedNote}");
        StateChanged?.Invoke();
    }

    public async Task<string> StartClientTunnelToRemoteAsync(
        string remoteDeviceId,
        string? extraRelays = null,
        CancellationToken ct = default)
    {
        StopClientTunnel();

        string cleanId = new string(remoteDeviceId.Where(char.IsDigit).ToArray());
        if (cleanId.Length != 9)
        {
            throw new ArgumentException("远端设备码必须为 9 位数字");
        }

        // Fast-path: if target PC is already online inside our same Account Mesh VPN, return its virtual IP directly!
        var sameAcct = AccountPeers.FirstOrDefault(p => string.Equals(p.DeviceId, cleanId, StringComparison.Ordinal));
        if (sameAcct != null && !string.IsNullOrWhiteSpace(sameAcct.VpnIp))
        {
            _log($"[账号同网直连] 命中同账号在线电脑 {cleanId} -> {sameAcct.VpnIp}，无需额外隧道");
            return sameAcct.VpnIp;
        }

        string netName = DeriveNetworkName(cleanId);
        string netSecret = DeriveNetworkSecret(cleanId);
        string clientIp = $"10.144.88.{RandomNumberGenerator.GetInt32(10, 245)}";
        string tomlPath = Path.Combine(_settings.DataDirectory, "easytier-client.toml");

        string physIp = SystemIntegrationService.DetectPhysicalLanIPv4();
        var rawRelays = new List<string>(_settings.Current.GetRelayServerList());
        if (!string.IsNullOrWhiteSpace(extraRelays))
        {
            foreach (string part in extraRelays.Split(new[] { ',', ';', ' ' }, StringSplitOptions.RemoveEmptyEntries))
            {
                string u = part.Trim();
                if (!u.Contains("://")) u = "tcp://" + u;
                if (!rawRelays.Contains(u, StringComparer.OrdinalIgnoreCase))
                {
                    rawRelays.Insert(0, u);
                }
            }
        }
        var relays = ResolveRelaysBypassingProxy(rawRelays, physIp, out _);
        string listenHost = !string.IsNullOrWhiteSpace(physIp) ? physIp : "0.0.0.0";

        var sb = new StringBuilder();
        sb.AppendLine("instance_name = \"moonshine-pc-vpn\"");
        sb.AppendLine($"ipv4 = \"{clientIp}\"");
        sb.AppendLine("dhcp = false");
        sb.AppendLine($"listeners = [\"udp://{listenHost}:0\", \"tcp://{listenHost}:0\"]");
        sb.AppendLine();
        sb.AppendLine("[network_identity]");
        sb.AppendLine($"network_name = \"{netName}\"");
        sb.AppendLine($"network_secret = \"{netSecret}\"");
        sb.AppendLine();
        foreach (string relay in relays)
        {
            sb.AppendLine("[[peer]]");
            sb.AppendLine($"uri = \"{relay}\"");
            sb.AppendLine();
        }

        sb.AppendLine("[flags]");
        sb.AppendLine("dev_name = \"MoonShineClientVPN\"");
        sb.AppendLine("default_protocol = \"udp\"");
        sb.AppendLine("no_tun = false");
        sb.AppendLine("bind_device = true");
        sb.AppendLine("enable_ipv6 = false");
        sb.AppendLine("enable_encryption = true");
        sb.AppendLine("latency_first = true");
        sb.AppendLine("multi_thread = true");
        sb.AppendLine("multi_thread_count = 4");
        sb.AppendLine("disable_udp_hole_punching = false");
        sb.AppendLine("disable_tcp_hole_punching = false");
        sb.AppendLine("disable_sym_hole_punching = false");
        sb.AppendLine("mtu = 1360");

        await File.WriteAllTextAsync(tomlPath, sb.ToString(), new UTF8Encoding(false), ct);

        string stunArgs = BuildDomesticStunArgs(physIp);
        var psi = new ProcessStartInfo
        {
            FileName = _extractor.EasyTierExePath,
            Arguments = $"-c \"{tomlPath}\" --rpc-portal 127.0.0.1:15890 {stunArgs}",
            WorkingDirectory = _extractor.EasyTierDir,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        _clientTunnelProcess = Process.Start(psi) ?? throw new InvalidOperationException("无法启动客户端 EasyTier VPN 隧道");
        _job.AddProcess(_clientTunnelProcess);

        string lastTunnelErr = "";
        _clientTunnelProcess.OutputDataReceived += (_, e) =>
        {
            if (string.IsNullOrWhiteSpace(e.Data)) return;
            if (e.Data.Contains("new peer added", StringComparison.OrdinalIgnoreCase))
            {
                _log($"[VPN-Client] 已连接节点: {e.Data}");
            }
            else if (e.Data.Contains("AddrInUse", StringComparison.OrdinalIgnoreCase) || e.Data.Contains("fail", StringComparison.OrdinalIgnoreCase))
            {
                lastTunnelErr = e.Data;
                _log($"[VPN-Client] {e.Data}");
            }
        };
        _clientTunnelProcess.ErrorDataReceived += (_, e) =>
        {
            if (!string.IsNullOrWhiteSpace(e.Data))
            {
                lastTunnelErr = e.Data;
                _log($"[VPN-Client-Err] {e.Data}");
            }
        };
        _clientTunnelProcess.BeginOutputReadLine();
        _clientTunnelProcess.BeginErrorReadLine();

        _log($"已启动 PC 主控 VPN 虚拟网卡 ({clientIp}) -> 目标虚拟局域网 {netName}");

        using var http = new HttpClient { Timeout = TimeSpan.FromMilliseconds(1200) };
        DateTime deadline = DateTime.UtcNow.AddSeconds(28);
        bool loggedHostFound = false;
        while (DateTime.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            if (_clientTunnelProcess.HasExited)
            {
                throw new InvalidOperationException($"客户端 VPN 隧道意外退出: {lastTunnelErr}");
            }
            try
            {
                using var resp = await http.GetAsync($"http://{HostVirtualIp}:{_settings.Current.CoordinatorPort}/api/v1/ping", ct);
                if (resp.IsSuccessStatusCode)
                {
                    _log($"VPN 虚拟局域网同网段已互通 ({clientIp} <-> {HostVirtualIp})！");
                    return HostVirtualIp;
                }
            }
            catch { }

            if (!loggedHostFound)
            {
                string peers = await RunCliQueryAsync("127.0.0.1:15890", "peer", ct);
                if (peers.Contains(HostVirtualIp, StringComparison.Ordinal))
                {
                    loggedHostFound = true;
                    _log("VPN 已发现远端被控主机 10.144.88.1，正在同步路由...");
                }
            }
            await Task.Delay(500, ct);
        }

        string diagPeers = await RunCliQueryAsync("127.0.0.1:15890", "peer", ct);
        StopClientTunnel();
        bool relayReachable = diagPeers.Contains("PublicServer", StringComparison.OrdinalIgnoreCase) || CountRemotePeerRows(diagPeers) > 0;
        if (!relayReachable)
        {
            throw new TimeoutException("无法连接到 P2P 公共中继服务器，请在「设置 -> 自建中继」中测速并切换可用中继节点");
        }
        throw new TimeoutException("已接入公网中继，但未发现目标被控主机（请确认对方电脑已运行月光闪连且开启被控，核对 9 位识别码）");
    }

    public async Task<string> QueryHostPeersSummaryAsync(CancellationToken ct = default)
    {
        bool nicUp = SystemIntegrationService.IsMoonShineVpnAdapterUp(out string nicIp);
        IsVirtualNicReady = nicUp;
        string mask = _settings.Current.AccountLoggedIn ? "/16" : "/24";
        VirtualNicStatusText = nicUp
            ? $"虚拟网卡 MoonShineVPN 已就绪 ({nicIp}{mask})"
            : (SystemIntegrationService.IsRunningAsAdministrator()
                ? "正在初始化 Wintun 虚拟网卡..."
                : "⚠ 需要管理员权限创建 Wintun 虚拟网卡");

        if (!IsHostRunning || !File.Exists(_extractor.EasyTierCliPath))
        {
            IsRelayConnected = false;
            ConnectedPeerCount = 0;
            HasDirectP2pClient = false;
            BestRelayLatency = "";
            DetectedNatType = _settings.Current.EnableP2pHost ? "未启动" : "已关闭";
            HostPeerSummary = "未运行";
            StateChanged?.Invoke();
            return HostPeerSummary;
        }

        string nodeStr = await RunCliQueryAsync("127.0.0.1:15889", "node", ct);
        if (!string.IsNullOrWhiteSpace(nodeStr))
        {
            foreach (string line in nodeStr.Split('\n'))
            {
                if (line.Contains("UDP Stun Type", StringComparison.OrdinalIgnoreCase))
                {
                    var parts = line.Split('|', StringSplitOptions.TrimEntries);
                    if (parts.Length >= 3 && !string.IsNullOrWhiteSpace(parts[2]))
                    {
                        DetectedNatType = parts[2];
                    }
                }
                else if (line.Contains("Public IPv4", StringComparison.OrdinalIgnoreCase))
                {
                    var parts = line.Split('|', StringSplitOptions.TrimEntries);
                    if (parts.Length >= 3 && !string.IsNullOrWhiteSpace(parts[2]))
                    {
                        // Prefer first non-empty public IPv4 reported by domestic STUN/listener
                        if (string.IsNullOrWhiteSpace(DetectedPublicIpv4) || line.Contains("stun", StringComparison.OrdinalIgnoreCase))
                        {
                            DetectedPublicIpv4 = parts[2];
                        }
                    }
                }
            }
        }

        string outStr = await RunCliQueryAsync("127.0.0.1:15889", "peer", ct);
        if (string.IsNullOrWhiteSpace(outStr))
        {
            HostPeerSummary = "运行中（连接信令节点中...）";
            return HostPeerSummary;
        }

        int remotePeers = 0;
        bool hasDirect = false;
        double bestLat = double.MaxValue;
        var discoveredAccountPcs = new List<AccountPeerHost>();
        foreach (string line in outStr.Split('\n'))
        {
            if (!line.StartsWith('|')) continue;
            if (line.Contains("hostname") || line.Contains("----") || line.Contains("| Local |")) continue;
            var cols = line.Split('|', StringSplitOptions.TrimEntries);
            if (cols.Length >= 6)
            {
                remotePeers++;
                string colIp = cols[1].Split('/')[0].Trim();
                string colHost = cols[2].Trim();
                string colCost = cols[3].Trim();
                bool isDirect = string.Equals(colCost, "p2p", StringComparison.OrdinalIgnoreCase) && !colHost.Contains("PublicServer", StringComparison.OrdinalIgnoreCase);
                if (isDirect) hasDirect = true;

                int latMs = -1;
                if (double.TryParse(cols[4], System.Globalization.NumberStyles.Any, System.Globalization.CultureInfo.InvariantCulture, out double ms) && ms > 0)
                {
                    latMs = (int)Math.Round(ms);
                    if (ms < bestLat) bestLat = ms;
                }

                // Discover peer PCs logged into the same Account Mesh (hostname: MSPC-{9digit}-{coordPort})
                if (colHost.StartsWith("MSPC-", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(colIp))
                {
                    var hp = colHost.Split('-');
                    string peerDevId = hp.Length >= 2 ? hp[1] : "";
                    int peerCoord = (hp.Length >= 3 && int.TryParse(hp[2], out int cp)) ? cp : 47991;
                    if (!string.Equals(peerDevId, _settings.Current.DeviceId, StringComparison.Ordinal))
                    {
                        string proto = cols.Length >= 9 ? cols[8].Trim() : "";
                        discoveredAccountPcs.Add(new AccountPeerHost
                        {
                            DeviceId = peerDevId,
                            HostName = $"电脑 {peerDevId}",
                            VpnIp = colIp,
                            CoordPort = peerCoord,
                            LatencyMs = latMs,
                            IsDirectP2p = isDirect,
                            TunnelProto = proto
                        });
                    }
                }
            }
        }

        ConnectedPeerCount = remotePeers;
        HasDirectP2pClient = hasDirect;
        IsRelayConnected = remotePeers > 0;
        BestRelayLatency = bestLat < double.MaxValue ? $"{Math.Round(bestLat)}ms" : "";
        AccountPeers = discoveredAccountPcs;
        HostPeerSummary = outStr.Trim();
        AccountPeersUpdated?.Invoke();
        StateChanged?.Invoke();
        return HostPeerSummary;
    }

    private static int CountRemotePeerRows(string cliOut)
    {
        int count = 0;
        foreach (string line in cliOut.Split('\n'))
        {
            if (!line.StartsWith('|')) continue;
            if (line.Contains("hostname") || line.Contains("----") || line.Contains("| Local |")) continue;
            count++;
        }
        return count;
    }

    private async Task<string> RunCliQueryAsync(string rpcAddr, string subCmd, CancellationToken ct)
    {
        if (!File.Exists(_extractor.EasyTierCliPath)) return "";
        try
        {
            var psi = new ProcessStartInfo
            {
                FileName = _extractor.EasyTierCliPath,
                Arguments = $"-p {rpcAddr} {subCmd}",
                WorkingDirectory = _extractor.EasyTierDir,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };
            using var p = Process.Start(psi);
            if (p == null) return "";
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeoutCts.CancelAfter(2500);
            string outStr = await p.StandardOutput.ReadToEndAsync(timeoutCts.Token);
            await p.WaitForExitAsync(timeoutCts.Token);
            return outStr;
        }
        catch
        {
            return "";
        }
    }

    public void StopHostNode()
    {
        KillProcess(ref _hostProcess);
        IsRelayConnected = false;
        IsVirtualNicReady = false;
        VirtualNicStatusText = _settings.Current.EnableP2pHost ? "已停止" : "已关闭";
        ConnectedPeerCount = 0;
        HasDirectP2pClient = false;
        BestRelayLatency = "";
        DetectedNatType = _settings.Current.EnableP2pHost ? "已停止" : "已关闭";
        StateChanged?.Invoke();
    }

    public void StopClientTunnel()
    {
        KillProcess(ref _clientTunnelProcess);
    }

    private static void KillProcess(ref Process? proc)
    {
        try
        {
            if (proc != null && !proc.HasExited)
            {
                proc.Kill(entireProcessTree: true);
                proc.WaitForExit(1200);
            }
        }
        catch { }
        proc?.Dispose();
        proc = null;
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        StopClientTunnel();
        StopHostNode();
    }
}
