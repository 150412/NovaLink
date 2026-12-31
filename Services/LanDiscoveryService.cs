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
    private readonly Action<string> _log;

    public LanDiscoveryService(SettingsStore settings, SunshineHostManager sunshine, Action<string> log)
    {
        _ = settings;
        _ = sunshine;
        _log = log;
    }

    public void Start()
    {
        // Security hardening: NEVER reply to unauthenticated open UDP 47992 broadcasts on the LAN.
        // First-time connections MUST scan QR code or enter 9-digit ID + 6-digit pairing code.
        _log("[安全] 已启用局域网防扫描保护（不响应未配对的局域网广播发现，首次连接必须扫码或输入配对码）");
    }

    public Task<List<DiscoveredLanHost>> ScanAsync(int timeoutMs = 1000, CancellationToken ct = default)
    {
        // Unauthenticated LAN broadcast scanning is disabled for privacy/security.
        _ = timeoutMs;
        _ = ct;
        return Task.FromResult(new List<DiscoveredLanHost>());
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

    public void Stop() { }

    public void Dispose()
    {
        Stop();
    }
}
