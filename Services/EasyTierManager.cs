using System.Diagnostics;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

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
    public bool IsRelayConnected { get; private set; }
    public int ConnectedPeerCount { get; private set; }
    public string BestRelayLatency { get; private set; } = "";
    public string HostPeerSummary { get; private set; } = "未运行";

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

    public void StartHostNode()
    {
        if (!_settings.Current.EnableP2pHost)
        {
            StopHostNode();
            _log("EasyTier 异地 P2P 被控端已关闭");
            return;
        }
        StopHostNode();

        string netName = DeriveNetworkName(_settings.Current.DeviceId);
        string netSecret = DeriveNetworkSecret(_settings.Current.DeviceId);
        string tomlPath = Path.Combine(_settings.DataDirectory, "easytier-host.toml");
        var relays = _settings.Current.GetRelayServerList();

        string listeners = _settings.Current.TransportProtocol switch
        {
            "tcp" => "[\"tcp://0.0.0.0:11015\"]",
            "udp" => "[\"udp://0.0.0.0:11015\"]",
            _ => "[\"udp://0.0.0.0:11015\", \"tcp://0.0.0.0:11015\"]"
        };
        string defaultProto = string.Equals(_settings.Current.TransportProtocol, "tcp", StringComparison.OrdinalIgnoreCase)
            ? "tcp" : "udp";

        SystemIntegrationService.EnsureP2pFirewallRulesSilent();

        var sb = new StringBuilder();
        sb.AppendLine("instance_name = \"moonshine-host\"");
        sb.AppendLine($"ipv4 = \"{HostVirtualIp}\"");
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
        sb.AppendLine($"default_protocol = \"{defaultProto}\"");
        sb.AppendLine("no_tun = true");
        sb.AppendLine("bind_device = false");
        sb.AppendLine("enable_encryption = true");
        sb.AppendLine("latency_first = true");
        sb.AppendLine("multi_thread = true");
        sb.AppendLine("multi_thread_count = 4");
        sb.AppendLine("disable_udp_hole_punching = false");
        sb.AppendLine("disable_tcp_hole_punching = false");
        sb.AppendLine("disable_sym_hole_punching = false");
        sb.AppendLine("mtu = 1360");

        File.WriteAllText(tomlPath, sb.ToString(), new UTF8Encoding(false));

        var psi = new ProcessStartInfo
        {
            FileName = _extractor.EasyTierExePath,
            Arguments = $"-c \"{tomlPath}\" --rpc-portal 127.0.0.1:15889",
            WorkingDirectory = _extractor.EasyTierDir,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        _hostProcess = Process.Start(psi) ?? throw new InvalidOperationException("无法启动 easytier-core.exe");
        _job.AddProcess(_hostProcess);
        IsRelayConnected = false;
        ConnectedPeerCount = 0;
        BestRelayLatency = "";

        _hostProcess.OutputDataReceived += (_, e) =>
        {
            if (string.IsNullOrWhiteSpace(e.Data)) return;
            if (e.Data.Contains("new peer added", StringComparison.OrdinalIgnoreCase)
                || e.Data.Contains("new peer connection added", StringComparison.OrdinalIgnoreCase))
            {
                IsRelayConnected = true;
                _log($"[EasyTier-Host] P2P 节点已连通: {e.Data}");
            }
            else if (e.Data.Contains("error", StringComparison.OrdinalIgnoreCase)
                     && !e.Data.Contains("connect to peer error", StringComparison.OrdinalIgnoreCase))
            {
                _log($"[EasyTier-Host] {e.Data}");
            }
        };
        _hostProcess.ErrorDataReceived += (_, e) =>
        {
            if (!string.IsNullOrWhiteSpace(e.Data))
            {
                _log($"[EasyTier-Host-Err] {e.Data}");
            }
        };
        _hostProcess.BeginOutputReadLine();
        _hostProcess.BeginErrorReadLine();
        _log($"EasyTier 无驱动被控 P2P 节点已启动 (房间={netName}, 中继={string.Join(", ", relays)})");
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

        string netName = DeriveNetworkName(cleanId);
        string netSecret = DeriveNetworkSecret(cleanId);
        string clientIp = $"10.144.88.{RandomNumberGenerator.GetInt32(10, 245)}";
        const string localTunnelIp = "127.0.0.1";
        string tomlPath = Path.Combine(_settings.DataDirectory, "easytier-client.toml");

        var relays = new List<string>(_settings.Current.GetRelayServerList());
        if (!string.IsNullOrWhiteSpace(extraRelays))
        {
            foreach (string part in extraRelays.Split(new[] { ',', ';', ' ' }, StringSplitOptions.RemoveEmptyEntries))
            {
                string u = part.Trim();
                if (!u.Contains("://")) u = "tcp://" + u;
                if (!relays.Contains(u, StringComparer.OrdinalIgnoreCase))
                {
                    relays.Insert(0, u);
                }
            }
        }

        var sb = new StringBuilder();
        sb.AppendLine("instance_name = \"moonshine-pc-client\"");
        sb.AppendLine($"ipv4 = \"{clientIp}\"");
        sb.AppendLine("dhcp = false");
        sb.AppendLine("listeners = [\"udp://0.0.0.0:0\", \"tcp://0.0.0.0:0\"]");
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

        foreach (int p in new[] { 47984, 47989, 47991, 48010 })
        {
            sb.AppendLine("[[port_forward]]");
            sb.AppendLine("proto = \"tcp\"");
            sb.AppendLine($"bind_addr = \"{localTunnelIp}:{p}\"");
            sb.AppendLine($"dst_addr = \"{HostVirtualIp}:{p}\"");
            sb.AppendLine();
        }
        foreach (int p in new[] { 47998, 47999, 48000, 48002, 48010 })
        {
            sb.AppendLine("[[port_forward]]");
            sb.AppendLine("proto = \"udp\"");
            sb.AppendLine($"bind_addr = \"{localTunnelIp}:{p}\"");
            sb.AppendLine($"dst_addr = \"{HostVirtualIp}:{p}\"");
            sb.AppendLine();
        }
        sb.AppendLine("[flags]");
        sb.AppendLine("default_protocol = \"udp\"");
        sb.AppendLine("no_tun = true");
        sb.AppendLine("bind_device = false");
        sb.AppendLine("enable_encryption = true");
        sb.AppendLine("latency_first = true");
        sb.AppendLine("multi_thread = true");
        sb.AppendLine("multi_thread_count = 4");
        sb.AppendLine("disable_udp_hole_punching = false");
        sb.AppendLine("disable_tcp_hole_punching = false");
        sb.AppendLine("disable_sym_hole_punching = false");
        sb.AppendLine("mtu = 1360");

        await File.WriteAllTextAsync(tomlPath, sb.ToString(), new UTF8Encoding(false), ct);

        var psi = new ProcessStartInfo
        {
            FileName = _extractor.EasyTierExePath,
            Arguments = $"-c \"{tomlPath}\" --rpc-portal 127.0.0.1:15890",
            WorkingDirectory = _extractor.EasyTierDir,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        _clientTunnelProcess = Process.Start(psi) ?? throw new InvalidOperationException("无法启动客户端 EasyTier 隧道");
        _job.AddProcess(_clientTunnelProcess);

        string lastTunnelErr = "";
        _clientTunnelProcess.OutputDataReceived += (_, e) =>
        {
            if (string.IsNullOrWhiteSpace(e.Data)) return;
            if (e.Data.Contains("new peer added", StringComparison.OrdinalIgnoreCase))
            {
                _log($"[EasyTier-Client] 已连接节点: {e.Data}");
            }
            else if (e.Data.Contains("AddrInUse", StringComparison.OrdinalIgnoreCase) || e.Data.Contains("fail", StringComparison.OrdinalIgnoreCase))
            {
                lastTunnelErr = e.Data;
                _log($"[EasyTier-Client] {e.Data}");
            }
        };
        _clientTunnelProcess.ErrorDataReceived += (_, e) =>
        {
            if (!string.IsNullOrWhiteSpace(e.Data))
            {
                lastTunnelErr = e.Data;
                _log($"[EasyTier-Client-Err] {e.Data}");
            }
        };
        _clientTunnelProcess.BeginOutputReadLine();
        _clientTunnelProcess.BeginErrorReadLine();

        _log($"已启动 PC 主控异地 P2P 隧道 -> 目标房间 {netName}");

        using var http = new HttpClient { Timeout = TimeSpan.FromMilliseconds(1200) };
        DateTime deadline = DateTime.UtcNow.AddSeconds(28);
        bool loggedHostFound = false;
        while (DateTime.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            if (_clientTunnelProcess.HasExited)
            {
                throw new InvalidOperationException($"客户端 EasyTier 隧道意外退出: {lastTunnelErr}");
            }
            try
            {
                using var resp = await http.GetAsync($"http://{localTunnelIp}:47991/api/v1/ping", ct);
                if (resp.IsSuccessStatusCode)
                {
                    _log("异地 P2P 隧道握手连通，准备自动配对...");
                    return localTunnelIp;
                }
            }
            catch { }

            if (!loggedHostFound)
            {
                string peers = await RunCliQueryAsync("127.0.0.1:15890", "peer", ct);
                if (peers.Contains(HostVirtualIp, StringComparison.Ordinal))
                {
                    loggedHostFound = true;
                    _log("EasyTier 已发现远端被控主机 10.144.88.1，正在建立端口映射通道...");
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
        if (!IsHostRunning || !File.Exists(_extractor.EasyTierCliPath))
        {
            IsRelayConnected = false;
            ConnectedPeerCount = 0;
            BestRelayLatency = "";
            HostPeerSummary = "未运行";
            return HostPeerSummary;
        }

        string outStr = await RunCliQueryAsync("127.0.0.1:15889", "peer", ct);
        if (string.IsNullOrWhiteSpace(outStr))
        {
            HostPeerSummary = "运行中（连接中继中...）";
            return HostPeerSummary;
        }

        int remotePeers = 0;
        double bestLat = double.MaxValue;
        foreach (string line in outStr.Split('\n'))
        {
            if (!line.StartsWith('|')) continue;
            if (line.Contains("hostname") || line.Contains("----") || line.Contains("| Local |")) continue;
            var cols = line.Split('|', StringSplitOptions.TrimEntries);
            if (cols.Length >= 6)
            {
                remotePeers++;
                if (double.TryParse(cols[4], System.Globalization.NumberStyles.Any, System.Globalization.CultureInfo.InvariantCulture, out double ms) && ms > 0 && ms < bestLat)
                {
                    bestLat = ms;
                }
            }
        }

        ConnectedPeerCount = remotePeers;
        IsRelayConnected = remotePeers > 0;
        BestRelayLatency = bestLat < double.MaxValue ? $"{Math.Round(bestLat)}ms" : "";
        HostPeerSummary = outStr.Trim();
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
        ConnectedPeerCount = 0;
        BestRelayLatency = "";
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
