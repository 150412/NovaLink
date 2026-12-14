using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

public sealed class DiscoveredLanHost
{
    public string HostName { get; set; } = "";
    public string DeviceId { get; set; } = "";
    public string LanIp { get; set; } = "";
    public int HttpPort { get; set; } = 47989;
    public int HttpsPort { get; set; } = 47984;
    public int CoordPort { get; set; } = 47991;
    public bool SunshineReady { get; set; }
    public bool IsSelf { get; set; }

    public string FormattedDeviceId =>
        DeviceId.Length == 9 ? $"{DeviceId[..3]} {DeviceId[3..6]} {DeviceId[6..9]}" : DeviceId;
}

public sealed class LanDiscoveryService : IDisposable
{
    private const string Magic = "MOONSHINE_DISCOVER_V1";

    private readonly SettingsStore _settings;
    private readonly SunshineHostManager _sunshine;
    private readonly Action<string> _log;

    private UdpClient? _listener;
    private CancellationTokenSource? _cts;
    private Task? _listenTask;

    public LanDiscoveryService(SettingsStore settings, SunshineHostManager sunshine, Action<string> log)
    {
        _settings = settings;
        _sunshine = sunshine;
        _log = log;
    }

    public void Start()
    {
        Stop();
        if (!_settings.Current.EnableLanDiscovery)
        {
            _log("局域网自动发现已按设置关闭");
            return;
        }
        _cts = new CancellationTokenSource();
        _listener = new UdpClient();
        _listener.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
        _listener.Client.Bind(new IPEndPoint(IPAddress.Any, _settings.Current.DiscoveryPort));
        _listener.EnableBroadcast = true;
        _listenTask = Task.Run(() => ListenLoopAsync(_cts.Token));
        _log($"局域网 UDP 发现服务已监听端口 {_settings.Current.DiscoveryPort}");
    }

    private async Task ListenLoopAsync(CancellationToken ct)
    {
        if (_listener == null) return;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                var res = await _listener.ReceiveAsync(ct);
                string msg = Encoding.UTF8.GetString(res.Buffer).Trim();
                if (!string.Equals(msg, Magic, StringComparison.Ordinal))
                {
                    continue;
                }

                string lanIp = PickMatchingLocalIp(res.RemoteEndPoint.Address);
                string macAddress = GetMacForLocalIp(lanIp);
                SystemIntegrationService.DetectPhysicalNetworkInfo(out _, out _, out string pubV6, out _);
                string json = JsonSerializer.Serialize(new
                {
                    hostName = _settings.Current.EffectiveDeviceName,
                    deviceId = _settings.Current.DeviceId,
                    lanIp,
                    publicIpv6 = pubV6,
                    macAddress,
                    httpPort = _settings.Current.SunshineHttpPort,
                    httpsPort = _settings.Current.SunshineHttpsPort,
                    coordPort = _settings.Current.CoordinatorPort,
                    nativePort = NativeStreamHost.ControlTcpPort,
                    udpPort = UltraLinkProtocol.DefaultUdpPort,
                    sunshineReady = _sunshine.IsReady,
                    version = AppSettings.AppVersionString
                });
                byte[] reply = Encoding.UTF8.GetBytes(json);
                await _listener.SendAsync(reply, res.RemoteEndPoint, ct);
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch { }
        }
    }

    public async Task<List<DiscoveredLanHost>> ScanAsync(int timeoutMs = 1000, CancellationToken ct = default)
    {
        var found = new Dictionary<string, DiscoveredLanHost>(StringComparer.OrdinalIgnoreCase);
        using var udp = new UdpClient();
        udp.EnableBroadcast = true;
        udp.Client.ReceiveTimeout = 300;

        byte[] probe = Encoding.UTF8.GetBytes(Magic);
        var targets = new HashSet<IPAddress> { IPAddress.Broadcast, IPAddress.Loopback };
        foreach (var bcast in GetSubnetBroadcastAddresses())
        {
            targets.Add(bcast);
        }

        foreach (var addr in targets)
        {
            try
            {
                await udp.SendAsync(probe, new IPEndPoint(addr, _settings.Current.DiscoveryPort), ct);
            }
            catch { }
        }

        DateTime deadline = DateTime.UtcNow.AddMilliseconds(timeoutMs);
        while (DateTime.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            try
            {
                using var waitCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                waitCts.CancelAfter(Math.Max(50, (int)(deadline - DateTime.UtcNow).TotalMilliseconds));
                var recv = await udp.ReceiveAsync(waitCts.Token);
                string text = Encoding.UTF8.GetString(recv.Buffer);
                using var doc = JsonDocument.Parse(text);
                var root = doc.RootElement;
                var host = new DiscoveredLanHost
                {
                    HostName = root.TryGetProperty("hostName", out var hn) ? (hn.GetString() ?? "") : recv.RemoteEndPoint.Address.ToString(),
                    DeviceId = root.TryGetProperty("deviceId", out var di) ? (di.GetString() ?? "") : "",
                    LanIp = root.TryGetProperty("lanIp", out var li) ? (li.GetString() ?? recv.RemoteEndPoint.Address.ToString()) : recv.RemoteEndPoint.Address.ToString(),
                    HttpPort = root.TryGetProperty("httpPort", out var hp) ? hp.GetInt32() : 47989,
                    HttpsPort = root.TryGetProperty("httpsPort", out var hsp) ? hsp.GetInt32() : 47984,
                    CoordPort = root.TryGetProperty("coordPort", out var cp) ? cp.GetInt32() : 47991,
                    SunshineReady = root.TryGetProperty("sunshineReady", out var sr) && sr.GetBoolean()
                };
                host.IsSelf = string.Equals(host.DeviceId, _settings.Current.DeviceId, StringComparison.Ordinal);
                string key = string.IsNullOrEmpty(host.DeviceId) ? host.LanIp : host.DeviceId;
                found[key] = host;
            }
            catch
            {
                break;
            }
        }

        return found.Values.OrderBy(h => h.IsSelf).ThenBy(h => h.HostName).ToList();
    }

    public static List<string> GetActiveLanIPv4Addresses()
    {
        var list = new List<(int Priority, string Ip)>();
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
                    desc.Contains("moonshine") ||
                    desc.Contains("tailscale") || desc.Contains("zerotier") || desc.Contains("easytier") ||
                    desc.Contains("clash") || desc.Contains("mihomo") || desc.Contains("wintun"))
                {
                    continue;
                }

                var props = ni.GetIPProperties();
                bool hasGateway = props.GatewayAddresses.Any(g => g.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(g.Address));
                int prio = ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet ? 0 : 1;
                if (!hasGateway) prio += 10;

                foreach (var ua in props.UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    string ip = ua.Address.ToString();
                    if (ip.StartsWith("169.254.") || ip.StartsWith("127.") || ip.StartsWith("10.144.")) continue;
                    list.Add((prio, ip));
                }
            }
        }
        catch { }

        return list.OrderBy(x => x.Priority).Select(x => x.Ip).Distinct().ToList();
    }

    private static string PickMatchingLocalIp(IPAddress remote)
    {
        if (IPAddress.IsLoopback(remote)) return "127.0.0.1";
        byte[] rBytes = remote.GetAddressBytes();
        var ips = GetActiveLanIPv4Addresses();
        foreach (string ip in ips)
        {
            if (IPAddress.TryParse(ip, out var local))
            {
                byte[] lBytes = local.GetAddressBytes();
                if (lBytes.Length == 4 && rBytes.Length == 4 &&
                    lBytes[0] == rBytes[0] && lBytes[1] == rBytes[1] && lBytes[2] == rBytes[2])
                {
                    return ip;
                }
            }
        }
        return ips.FirstOrDefault() ?? "127.0.0.1";
    }

    private static string GetMacForLocalIp(string ip)
    {
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                var macBytes = ni.GetPhysicalAddress().GetAddressBytes();
                if (macBytes.Length != 6) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily == AddressFamily.InterNetwork &&
                        string.Equals(ua.Address.ToString(), ip, StringComparison.OrdinalIgnoreCase))
                    {
                        return string.Join(":", macBytes.Select(b => b.ToString("X2")));
                    }
                }
            }
        }
        catch { }
        return "";
    }

    private static IEnumerable<IPAddress> GetSubnetBroadcastAddresses()
    {
        var results = new List<IPAddress>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork || ua.IPv4Mask == null) continue;
                    byte[] ipBytes = ua.Address.GetAddressBytes();
                    byte[] maskBytes = ua.IPv4Mask.GetAddressBytes();
                    byte[] bcast = new byte[4];
                    for (int i = 0; i < 4; i++)
                    {
                        bcast[i] = (byte)(ipBytes[i] | (byte)~maskBytes[i]);
                    }
                    results.Add(new IPAddress(bcast));
                }
            }
        }
        catch { }
        return results;
    }

    public void Stop()
    {
        try { _cts?.Cancel(); } catch { }
        try { _listener?.Close(); } catch { }
        _listener?.Dispose();
        _listener = null;
    }

    public void Dispose()
    {
        Stop();
        _cts?.Dispose();
    }
}
