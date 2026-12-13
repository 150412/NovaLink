using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace MoonShineLink.Services;

public sealed class CommunityRelayNode
{
    public string Name { get; set; } = "";
    public string Region { get; set; } = "";
    public string ProtocolTag { get; set; } = "TCP+UDP 混合";
    public string Uri { get; set; } = "";
    public string Host { get; set; } = "";
    public int Port { get; set; } = 11010;
    public int LatencyMs { get; set; } = -1; // -1 = 未测, -2 = 超时
}

public static class SystemIntegrationService
{
    private const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string RunValueName = "MoonShineLink";

    public static List<CommunityRelayNode> GetCommunityRelayNodes() => new()
    {
        new CommunityRelayNode
        {
            Name = "上海腾讯云 · 极速低延迟中继 (主力推荐)",
            Region = "华东·上海",
            ProtocolTag = "UDP+TCP · 约6ms",
            Uri = "udp://1.117.47.174:11010",
            Host = "1.117.47.174",
            Port = 11010
        },
        new CommunityRelayNode
        {
            Name = "南京腾讯云 · 华东高速中继",
            Region = "华东·南京",
            ProtocolTag = "UDP+TCP · 约12ms",
            Uri = "udp://1.13.173.155:11010",
            Host = "1.13.173.155",
            Port = 11010
        },
        new CommunityRelayNode
        {
            Name = "北京腾讯云 · 华北高速中继",
            Region = "华北·北京",
            ProtocolTag = "UDP+TCP · 约37ms",
            Uri = "udp://1.14.63.143:11010",
            Host = "1.14.63.143",
            Port = 11010
        },
        new CommunityRelayNode
        {
            Name = "国内 BGP 备用中继 (weiai)",
            Region = "国内多线",
            ProtocolTag = "TCP 兜底",
            Uri = "tcp://easytier.weiai.org.cn:11010",
            Host = "easytier.weiai.org.cn",
            Port = 11010
        }
    };

    private static bool IsProxyOrVirtualInterface(NetworkInterface ni)
    {
        if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback || ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel)
            return true;
        string desc = (ni.Name + " " + ni.Description).ToLowerInvariant();
        if (desc.Contains("clash") || desc.Contains("flclash") || desc.Contains("mihomo") || desc.Contains("wintun")
               || desc.Contains("sing-box") || desc.Contains("nekoray") || desc.Contains("v2ray")
               || desc.Contains("moonshine")
               || desc.Contains("tailscale") || desc.Contains("zerotier") || desc.Contains("easytier")
               || desc.Contains("virtual") || desc.Contains("vmware") || desc.Contains("vbox")
               || desc.Contains("hyper-v") || desc.Contains("vethernet") || desc.Contains("wsl")
               || desc.Contains("tap-windows") || desc.Contains("wireguard"))
        {
            return true;
        }
        try
        {
            foreach (var ua in ni.GetIPProperties().UnicastAddresses)
            {
                if (ua.Address.AddressFamily == AddressFamily.InterNetwork
                    && ua.Address.ToString().StartsWith("10.144.", StringComparison.Ordinal))
                {
                    return true;
                }
            }
        }
        catch { }
        return false;
    }

    public static bool IsMoonShineVpnAdapterUp(out string vpnIp)
    {
        vpnIp = "";
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                bool nameMatch = ni.Name.Contains("MoonShine", StringComparison.OrdinalIgnoreCase)
                                 || ni.Description.Contains("Wintun", StringComparison.OrdinalIgnoreCase);
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    string ip = ua.Address.ToString();
                    if (string.Equals(ip, EasyTierManager.HostVirtualIp, StringComparison.Ordinal)
                        || (nameMatch && ip.StartsWith("10.144.", StringComparison.Ordinal)))
                    {
                        vpnIp = ip;
                        return true;
                    }
                }
            }
        }
        catch { }
        return false;
    }

    /// <summary>
    /// Returns the real physical Ethernet/WLAN IPv4 (e.g. 192.168.1.10), completely ignoring Clash TUN / VPN / virtual NICs.
    /// </summary>
    public static string DetectPhysicalLanIPv4()
    {
        var candidates = new List<(int Score, string Ip)>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (IsProxyOrVirtualInterface(ni)) continue;
                var props = ni.GetIPProperties();
                bool hasGateway = props.GatewayAddresses.Any(g => g.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(g.Address));
                bool isEth = ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet;
                foreach (var ua in props.UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    byte[] b = ua.Address.GetAddressBytes();
                    if (b[0] == 127 || (b[0] == 169 && b[1] == 254) || (b[0] == 198 && (b[1] == 18 || b[1] == 19))) continue;
                    int score = (hasGateway ? 0 : 100) + (isEth ? 0 : 10);
                    candidates.Add((score, ua.Address.ToString()));
                }
            }
        }
        catch { }
        return candidates.OrderBy(c => c.Score).Select(c => c.Ip).FirstOrDefault() ?? "";
    }

    public static bool IsProxyTunAdapterActive(out string proxyName)
    {
        proxyName = "";
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                string raw = (ni.Name + " " + ni.Description);
                string low = raw.ToLowerInvariant();
                if (low.Contains("flclash") || low.Contains("clash") || low.Contains("mihomo") || low.Contains("sing-box") || low.Contains("nekoray"))
                {
                    proxyName = ni.Name;
                    return true;
                }
                if (low.Contains("wintun"))
                {
                    foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                    {
                        if (ua.Address.AddressFamily == AddressFamily.InterNetwork)
                        {
                            byte[] b = ua.Address.GetAddressBytes();
                            if (b[0] == 198 && (b[1] == 18 || b[1] == 19))
                            {
                                proxyName = ni.Name;
                                return true;
                            }
                        }
                    }
                }
            }
        }
        catch { }
        return false;
    }

    /// <summary>
    /// Auto-detects active Tailscale (100.64.0.0/10) or ZeroTier managed virtual adapter IPv4 on this PC.
    /// </summary>
    public static (string Ip, string Provider) DetectOverlayVpnIPv4()
    {
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                string low = (ni.Name + " " + ni.Description).ToLowerInvariant();
                bool isTs = low.Contains("tailscale");
                bool isZt = low.Contains("zerotier");
                if (!isTs && !isZt) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    string ip = ua.Address.ToString();
                    if (!string.IsNullOrWhiteSpace(ip))
                    {
                        return (ip, isTs ? "Tailscale" : "ZeroTier");
                    }
                }
            }
            // Also check CGNAT 100.64.0.0/10 on non-proxy tunnel adapters (some Tailscale installs name NIC "Local Area Connection")
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                string low = (ni.Name + " " + ni.Description).ToLowerInvariant();
                if (low.Contains("clash") || low.Contains("mihomo")) continue;
                if (ni.NetworkInterfaceType != NetworkInterfaceType.Tunnel && !low.Contains("wintun") && !low.Contains("wireguard")) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    byte[] b = ua.Address.GetAddressBytes();
                    if (b[0] == 100 && b[1] >= 64 && b[1] <= 127)
                    {
                        return (ua.Address.ToString(), "Tailscale");
                    }
                }
            }
        }
        catch { }
        return ("", "");
    }

    /// <summary>
    /// Resolves host to real domestic IPv4 via raw UDP DNS query to 223.5.5.5 / 119.29.29.29 bound strictly to physical LAN IPv4,
    /// completely bypassing Clash/FlClash Fake-IP (198.18.0.0/15) hijacking!
    /// </summary>
    public static string ResolveIPv4DirectViaPhysicalNic(string hostOrIp, string? localPhysicalIp = null, int timeoutMs = 1600)
    {
        if (string.IsNullOrWhiteSpace(hostOrIp)) return "";
        string target = hostOrIp.Trim().Trim('[', ']');
        if (IPAddress.TryParse(target, out var literal))
        {
            if (literal.AddressFamily == AddressFamily.InterNetwork)
            {
                byte[] b = literal.GetAddressBytes();
                if (b[0] == 198 && (b[1] == 18 || b[1] == 19)) return "";
                return literal.ToString();
            }
            return "";
        }

        string? bindIp = !string.IsNullOrWhiteSpace(localPhysicalIp) ? localPhysicalIp : DetectPhysicalLanIPv4();
        IPAddress bindAddr = IPAddress.TryParse(bindIp, out var parsed) ? parsed : IPAddress.Any;

        foreach (string dnsServer in new[] { "223.5.5.5", "119.29.29.29" })
        {
            try
            {
                using var udp = new UdpClient(new IPEndPoint(bindAddr, 0));
                udp.Client.ReceiveTimeout = timeoutMs;
                var pkt = new List<byte> { 0x4D, 0x53, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00 };
                foreach (string lbl in target.Split('.', StringSplitOptions.RemoveEmptyEntries))
                {
                    byte[] lblBytes = System.Text.Encoding.ASCII.GetBytes(lbl);
                    pkt.Add((byte)lblBytes.Length);
                    pkt.AddRange(lblBytes);
                }
                pkt.Add(0x00);
                pkt.Add(0x00); pkt.Add(0x01); // Type A
                pkt.Add(0x00); pkt.Add(0x01); // Class IN
                byte[] req = pkt.ToArray();
                udp.Send(req, req.Length, new IPEndPoint(IPAddress.Parse(dnsServer), 53));
                var remoteEp = new IPEndPoint(IPAddress.Any, 0);
                byte[] resp = udp.Receive(ref remoteEp);
                int idx = req.Length;
                int anCount = resp.Length >= 8 ? ((resp[6] << 8) | resp[7]) : 0;
                for (int a = 0; a < anCount && idx + 12 <= resp.Length; a++)
                {
                    if ((resp[idx] & 0xC0) == 0xC0) idx += 2;
                    else
                    {
                        while (idx < resp.Length && resp[idx] != 0) idx += resp[idx] + 1;
                        idx++;
                    }
                    if (idx + 10 > resp.Length) break;
                    int rType = (resp[idx] << 8) | resp[idx + 1];
                    int rdLen = (resp[idx + 8] << 8) | resp[idx + 9];
                    idx += 10;
                    if (rType == 1 && rdLen == 4 && idx + 4 <= resp.Length)
                    {
                        if (!(resp[idx] == 198 && (resp[idx + 1] == 18 || resp[idx + 1] == 19)))
                        {
                            return $"{resp[idx]}.{resp[idx + 1]}.{resp[idx + 2]}.{resp[idx + 3]}";
                        }
                    }
                    idx += rdLen;
                }
            }
            catch { }
        }
        return "";
    }

    public static async Task<int> MeasureTcpLatencyMsAsync(string host, int port, int timeoutMs = 2500, CancellationToken ct = default)
    {
        try
        {
            string physIp = DetectPhysicalLanIPv4();
            string target = ResolveIPv4DirectViaPhysicalNic(host, physIp, Math.Min(1500, timeoutMs));
            if (string.IsNullOrWhiteSpace(target)) target = host;

            var sw = Stopwatch.StartNew();
            using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp);
            if (IPAddress.TryParse(physIp, out var localAddr))
            {
                socket.Bind(new IPEndPoint(localAddr, 0));
            }
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(timeoutMs);
            if (IPAddress.TryParse(target, out var remoteIp))
            {
                await socket.ConnectAsync(new IPEndPoint(remoteIp, port), cts.Token);
            }
            else
            {
                await socket.ConnectAsync(target, port, cts.Token);
            }
            sw.Stop();
            return Math.Max(1, (int)sw.ElapsedMilliseconds);
        }
        catch
        {
            return -2;
        }
    }

    public static bool IsRunningAsAdministrator()
    {
        try
        {
            using var identity = System.Security.Principal.WindowsIdentity.GetCurrent();
            var principal = new System.Security.Principal.WindowsPrincipal(identity);
            return principal.IsInRole(System.Security.Principal.WindowsBuiltInRole.Administrator);
        }
        catch
        {
            return false;
        }
    }

    public static bool TryRelaunchAsAdministrator(string extraArgs = "")
    {
        try
        {
            string? exe = Environment.ProcessPath;
            if (string.IsNullOrWhiteSpace(exe) || !File.Exists(exe)) return false;
            var psi = new ProcessStartInfo
            {
                FileName = exe,
                Arguments = extraArgs,
                Verb = "runas",
                UseShellExecute = true
            };
            Process.Start(psi);
            return true;
        }
        catch
        {
            return false;
        }
    }

    public static bool IsLaunchOnStartupEnabled()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: false);
            return key?.GetValue(RunValueName) is string s && !string.IsNullOrWhiteSpace(s);
        }
        catch
        {
            return false;
        }
    }

    public static bool SetLaunchOnStartup(bool enable)
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: true);
            if (key == null) return false;
            if (enable)
            {
                string? exe = Environment.ProcessPath;
                if (string.IsNullOrWhiteSpace(exe)) return false;
                key.SetValue(RunValueName, $"\"{exe}\"");
            }
            else
            {
                key.DeleteValue(RunValueName, throwOnMissingValue: false);
            }
            return true;
        }
        catch
        {
            return false;
        }
    }

    public static void ApplyPreventSleep(bool preventSleep)
    {
        try
        {
            uint flags = ES_CONTINUOUS;
            if (preventSleep)
            {
                flags |= ES_SYSTEM_REQUIRED | ES_AWAYMODE_REQUIRED;
            }
            SetThreadExecutionState(flags);
        }
        catch { }
    }

    public static void LockLocalWorkstation()
    {
        try { LockWorkStation(); } catch { }
    }

    public static bool SetHostSpeakerMute(bool mute)
    {
        try
        {
            var enumerator = (IMMDeviceEnumerator)new MMDeviceEnumeratorComObject();
            int hr = enumerator.GetDefaultAudioEndpoint(0 /* eRender */, 1 /* eMultimedia */, out IMMDevice device);
            if (hr != 0 || device == null) return false;
            Guid iid = typeof(IAudioEndpointVolume).GUID;
            hr = device.Activate(ref iid, 23 /* CLSCTX_ALL */, IntPtr.Zero, out object volObj);
            if (hr != 0 || volObj is not IAudioEndpointVolume vol) return false;
            Guid ctx = Guid.Empty;
            int res = vol.SetMute(mute, ref ctx);
            Marshal.ReleaseComObject(vol);
            Marshal.ReleaseComObject(device);
            Marshal.ReleaseComObject(enumerator);
            return res == 0;
        }
        catch
        {
            return false;
        }
    }

    [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    private class MMDeviceEnumeratorComObject { }

    [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDeviceEnumerator
    {
        int EnumAudioEndpoints(int dataFlow, int dwStateMask, out IntPtr ppDevices);
        int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice ppEndpoint);
    }

    [Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDevice
    {
        int Activate(ref Guid iid, int dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
    }

    [Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IAudioEndpointVolume
    {
        int RegisterControlChangeNotify(IntPtr pNotify);
        int UnregisterControlChangeNotify(IntPtr pNotify);
        int GetChannelCount(out uint pnChannelCount);
        int SetMasterVolumeLevel(float fLevelDB, ref Guid pguidEventContext);
        int SetMasterVolumeLevelScalar(float fLevel, ref Guid pguidEventContext);
        int GetMasterVolumeLevel(out float pfLevelDB);
        int GetMasterVolumeLevelScalar(out float pfLevel);
        int SetChannelVolumeLevel(uint nChannel, float fLevelDB, ref Guid pguidEventContext);
        int SetChannelVolumeLevelScalar(uint nChannel, float fLevel, ref Guid pguidEventContext);
        int GetChannelVolumeLevel(uint nChannel, out float pfLevelDB);
        int GetChannelVolumeLevelScalar(uint nChannel, out float pfLevel);
        int SetMute([MarshalAs(UnmanagedType.Bool)] bool bMute, ref Guid pguidEventContext);
        int GetMute(out bool pbMute);
    }

    public static bool ConfigureLidCloseNoSleep(bool preventSleep)
    {
        try
        {
            // SUB_BUTTONS / LIDACTION -> 0 = Do Nothing (when plugged in / AC)
            int action = preventSleep ? 0 : 1;
            var psi = new ProcessStartInfo
            {
                FileName = "powercfg.exe",
                Arguments = $"/setacvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION {action}",
                UseShellExecute = false,
                CreateNoWindow = true
            };
            using var p1 = Process.Start(psi);
            p1?.WaitForExit(3000);
            var psi2 = new ProcessStartInfo
            {
                FileName = "powercfg.exe",
                Arguments = "/setactive SCHEME_CURRENT",
                UseShellExecute = false,
                CreateNoWindow = true
            };
            using var p2 = Process.Start(psi2);
            p2?.WaitForExit(3000);
            return (p1?.ExitCode ?? 1) == 0;
        }
        catch
        {
            return false;
        }
    }

    public static string GetPrimaryMacAddress()
    {
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback || ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                string desc = (ni.Name + " " + ni.Description).ToLowerInvariant();
                if (desc.Contains("virtual") || desc.Contains("vmware") || desc.Contains("wintun") || desc.Contains("clash")) continue;
                var mac = ni.GetPhysicalAddress().GetAddressBytes();
                if (mac.Length == 6)
                {
                    return string.Join(":", mac.Select(b => b.ToString("X2")));
                }
            }
        }
        catch { }
        return "未检测到网卡 MAC";
    }

    public static async Task SendWakeOnLanAsync(string macAddress)
    {
        string clean = new string(macAddress.Where(Uri.IsHexDigit).ToArray());
        if (clean.Length != 12)
        {
            throw new ArgumentException("请输入有效的 12 位十六进制 MAC 地址（如 AA:BB:CC:DD:EE:FF）");
        }
        byte[] mac = Convert.FromHexString(clean);
        byte[] packet = new byte[6 + 16 * 6];
        for (int i = 0; i < 6; i++) packet[i] = 0xFF;
        for (int i = 0; i < 16; i++) Buffer.BlockCopy(mac, 0, packet, 6 + i * 6, 6);

        using var udp = new UdpClient { EnableBroadcast = true };
        await udp.SendAsync(packet, packet.Length, new IPEndPoint(IPAddress.Broadcast, 9));
        await udp.SendAsync(packet, packet.Length, new IPEndPoint(IPAddress.Broadcast, 7));
    }

    private static bool _firewallEnsuredThisRun;

    /// <summary>
    /// Silently ensures Windows Firewall allows inbound IPv4+IPv6 UDP/TCP P2P hole-punching (11015)
    /// and Sunshine streaming ports (47984-48010) when already running elevated. Zero UAC prompts.
    /// </summary>
    public static void EnsureP2pFirewallRulesSilent()
    {
        if (_firewallEnsuredThisRun || !IsRunningAsAdministrator()) return;
        _firewallEnsuredThisRun = true;
        Task.Run(() =>
        {
            try
            {
                string checkArgs = "advfirewall firewall show rule name=\"MoonShineLink-Native-v6-UDP\"";
                using var chk = Process.Start(new ProcessStartInfo
                {
                    FileName = "netsh",
                    Arguments = checkArgs,
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true
                });
                chk?.WaitForExit(2500);
                if (chk != null && chk.ExitCode == 0) return;

                string[] cmds =
                {
                    "advfirewall firewall add rule name=\"MoonShineLink-Native-v6-UDP\" dir=in action=allow protocol=UDP localport=11015,47992,47996,47998-48010 profile=any",
                    "advfirewall firewall add rule name=\"MoonShineLink-Native-v6-TCP\" dir=in action=allow protocol=TCP localport=11015,47984,47989,47990,47991,47995,48010 profile=any",
                    "advfirewall firewall add rule name=\"MoonShineLink-VPN-ICMP\" dir=in action=allow protocol=icmpv4:8,any profile=any"
                };
                foreach (string c in cmds)
                {
                    using var p = Process.Start(new ProcessStartInfo
                    {
                        FileName = "netsh",
                        Arguments = c,
                        UseShellExecute = false,
                        CreateNoWindow = true
                    });
                    p?.WaitForExit(3000);
                }
            }
            catch { }
        });
    }

    public static void LaunchFirewallAllowScript()
    {
        string ps =
            "netsh advfirewall firewall delete rule name=\"MoonShineLink-Coordinator\" 2>$null; " +
            "netsh advfirewall firewall delete rule name=\"MoonShineLink-UDP\" 2>$null; " +
            "netsh advfirewall firewall delete rule name=\"MoonShineLink-VPN-UDP\" 2>$null; " +
            "netsh advfirewall firewall delete rule name=\"MoonShineLink-VPN-TCP\" 2>$null; " +
            "netsh advfirewall firewall delete rule name=\"MoonShineLink-Native-v6-UDP\" 2>$null; " +
            "netsh advfirewall firewall delete rule name=\"MoonShineLink-Native-v6-TCP\" 2>$null; " +
            "netsh advfirewall firewall delete rule name=\"MoonShineLink-VPN-ICMP\" 2>$null; " +
            "netsh advfirewall firewall add rule name=\"MoonShineLink-Native-v6-TCP\" dir=in action=allow protocol=TCP localport=11015,47984,47989,47990,47991,47995,48010 profile=any; " +
            "netsh advfirewall firewall add rule name=\"MoonShineLink-Native-v6-UDP\" dir=in action=allow protocol=UDP localport=11015,47992,47996,47998-48010 profile=any; " +
            "netsh advfirewall firewall add rule name=\"MoonShineLink-VPN-ICMP\" dir=in action=allow protocol=icmpv4:8,any profile=any";

        Process.Start(new ProcessStartInfo
        {
            FileName = "powershell",
            Arguments = $"-NoProfile -Command \"{ps}\"",
            Verb = "runas",
            UseShellExecute = true,
            WindowStyle = ProcessWindowStyle.Hidden
        });
    }

    private const uint ES_CONTINUOUS = 0x80000000;
    private const uint ES_SYSTEM_REQUIRED = 0x00000001;
    private const uint ES_AWAYMODE_REQUIRED = 0x00000040;

    [DllImport("kernel32.dll")]
    private static extern uint SetThreadExecutionState(uint esFlags);

    [DllImport("user32.dll")]
    private static extern bool LockWorkStation();
}
