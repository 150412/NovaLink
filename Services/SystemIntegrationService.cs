using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace MoonShineLink.Services;

public static class SystemIntegrationService
{
    private const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string RunValueName = "NovaLink";
    private const string LegacyRunValueName = "MoonShineLink";
    private const string AutoStartTaskName = "NovaLinkAutoStart";
    private const int IpUnicastIfOption = 31;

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

    /// <summary>
    /// Returns the real physical Ethernet/WLAN IPv4 (e.g. 192.168.1.10), completely ignoring Clash TUN / VPN / virtual NICs.
    /// </summary>
    public static string DetectPhysicalLanIPv4()
    {
        return DetectPhysicalNetworkInfo(out string localIp, out _, out _, out _) ? localIp : "";
    }

    /// <summary>
    /// Detects the active physical Ethernet/WLAN adapter's local IPv4, IPv4 interface index,
    /// Global Unicast IPv6 (2000::/3), and IPv6 interface index — ignoring Clash/FlClash TUN and virtual adapters.
    /// </summary>
    public static bool DetectPhysicalNetworkInfo(
        out string localIpv4,
        out int ipv4IfIndex,
        out string publicIpv6,
        out int ipv6IfIndex)
    {
        localIpv4 = "";
        ipv4IfIndex = -1;
        publicIpv6 = "";
        ipv6IfIndex = -1;

        var v4Candidates = new List<(int Score, string Ip, int IfIdx, NetworkInterface Nic)>();
        var v6Candidates = new List<(int Score, string Ip, int IfIdx)>();

        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (IsProxyOrVirtualInterface(ni)) continue;
                var props = ni.GetIPProperties();
                bool hasV4Gw = props.GatewayAddresses.Any(g =>
                    g.Address.AddressFamily == AddressFamily.InterNetwork
                    && !IPAddress.IsLoopback(g.Address)
                    && !g.Address.Equals(IPAddress.Any));
                bool isEth = ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet;

                int if4 = -1;
                try { if4 = props.GetIPv4Properties()?.Index ?? -1; } catch { }
                int if6 = -1;
                try { if6 = props.GetIPv6Properties()?.Index ?? -1; } catch { }

                foreach (var ua in props.UnicastAddresses)
                {
                    if (ua.Address.AddressFamily == AddressFamily.InterNetwork)
                    {
                        byte[] b = ua.Address.GetAddressBytes();
                        if (b[0] == 127 || (b[0] == 169 && b[1] == 254) || (b[0] == 198 && (b[1] == 18 || b[1] == 19)) || (b[0] == 28 && b[1] == 0))
                            continue;
                        int score = (hasV4Gw ? 0 : 100) + (isEth ? 0 : 10);
                        v4Candidates.Add((score, ua.Address.ToString(), if4, ni));
                    }
                    else if (ua.Address.AddressFamily == AddressFamily.InterNetworkV6)
                    {
                        var ip6 = ua.Address;
                        if (ip6.IsIPv6LinkLocal || ip6.IsIPv6SiteLocal || ip6.IsIPv6Multicast || IPAddress.IsLoopback(ip6))
                            continue;
                        if (ua.DuplicateAddressDetectionState != DuplicateAddressDetectionState.Preferred)
                            continue;
                        byte[] b = ip6.GetAddressBytes();
                        // Global Unicast IPv6 is 2000::/3 (first byte 0x20..0x3F); excludes fc00::/7 (ULA / FlClash fdfe::)
                        if ((b[0] & 0xE0) != 0x20) continue;
                        string s = ip6.ToString();
                        int zone = s.IndexOf('%');
                        if (zone > 0) s = s[..zone];
                        int score = (isEth ? 0 : 10) + (ua.SuffixOrigin == SuffixOrigin.Random ? 2 : 0);
                        v6Candidates.Add((score, s, if6));
                    }
                }
            }
        }
        catch { }

        // Fallback if no Preferred IPv6 was found (e.g. NIC just reconnected)
        if (v6Candidates.Count == 0)
        {
            try
            {
                foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (ni.OperationalStatus != OperationalStatus.Up || IsProxyOrVirtualInterface(ni)) continue;
                    var props = ni.GetIPProperties();
                    bool isEth = ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet;
                    int if6 = -1;
                    try { if6 = props.GetIPv6Properties()?.Index ?? -1; } catch { }
                    foreach (var ua in props.UnicastAddresses)
                    {
                        if (ua.Address.AddressFamily != AddressFamily.InterNetworkV6) continue;
                        var ip6 = ua.Address;
                        if (ip6.IsIPv6LinkLocal || ip6.IsIPv6SiteLocal || ip6.IsIPv6Multicast || IPAddress.IsLoopback(ip6)) continue;
                        byte[] b = ip6.GetAddressBytes();
                        if ((b[0] & 0xE0) != 0x20) continue;
                        string s = ip6.ToString();
                        int zone = s.IndexOf('%');
                        if (zone > 0) s = s[..zone];
                        int score = (isEth ? 0 : 10) + (ua.SuffixOrigin == SuffixOrigin.Random ? 2 : 0);
                        v6Candidates.Add((score, s, if6));
                    }
                }
            }
            catch { }
        }

        var bestV4 = v4Candidates.OrderBy(c => c.Score).FirstOrDefault();
        if (!string.IsNullOrEmpty(bestV4.Ip))
        {
            localIpv4 = bestV4.Ip;
            ipv4IfIndex = bestV4.IfIdx;
        }

        var bestV6 = v6Candidates.OrderBy(c => c.Score).FirstOrDefault();
        if (!string.IsNullOrEmpty(bestV6.Ip))
        {
            publicIpv6 = bestV6.Ip;
            ipv6IfIndex = bestV6.IfIdx;
        }

        return !string.IsNullOrEmpty(localIpv4) || !string.IsNullOrEmpty(publicIpv6);
    }

    public static List<string> DetectAllPhysicalGlobalIPv6(int maxCount = 4)
    {
        var list = new List<(int Score, string Ip)>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up || IsProxyOrVirtualInterface(ni)) continue;
                var props = ni.GetIPProperties();
                bool isEth = ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet;
                foreach (var ua in props.UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetworkV6) continue;
                    var ip6 = ua.Address;
                    if (ip6.IsIPv6LinkLocal || ip6.IsIPv6SiteLocal || ip6.IsIPv6Multicast || IPAddress.IsLoopback(ip6)) continue;
                    if (ua.DuplicateAddressDetectionState != DuplicateAddressDetectionState.Preferred) continue;
                    byte[] b = ip6.GetAddressBytes();
                    if ((b[0] & 0xE0) != 0x20) continue;
                    string s = ip6.ToString();
                    int zone = s.IndexOf('%');
                    if (zone > 0) s = s[..zone];
                    int score = (isEth ? 0 : 10) + (ua.SuffixOrigin == SuffixOrigin.Random ? 2 : 0);
                    list.Add((score, s));
                }
            }
        }
        catch { }
        return list.OrderBy(x => x.Score).Select(x => x.Ip).Distinct(StringComparer.OrdinalIgnoreCase).Take(Math.Max(1, maxCount)).ToList();
    }

    /// <summary>
    /// Binds a socket directly to the physical Ethernet/WLAN interface using Windows IP_UNICAST_IF / IPV6_UNICAST_IF.
    /// Completely bypasses FlClash / Clash / Mihomo / sing-box TUN split-CIDR routes WITHOUT touching the Windows routing table!
    /// CRITICAL: IP_UNICAST_IF (IPv4) requires NETWORK byte order; IPV6_UNICAST_IF (IPv6) requires HOST byte order!
    /// </summary>
    public static void BindSocketToPhysicalInterface(Socket sock, bool isIpv6, int ifIndex)
    {
        if (ifIndex <= 0) return;
        try
        {
            if (isIpv6)
            {
                sock.SetSocketOption(SocketOptionLevel.IPv6, (SocketOptionName)IpUnicastIfOption, ifIndex);
            }
            else
            {
                sock.SetSocketOption(SocketOptionLevel.IP, (SocketOptionName)IpUnicastIfOption, IPAddress.HostToNetworkOrder(ifIndex));
            }
        }
        catch { }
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
                            if ((b[0] == 198 && (b[1] == 18 || b[1] == 19)) || (b[0] == 28 && b[1] == 0))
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
    /// Resolves host to real domestic IPv4 via raw UDP DNS query to 223.5.5.5 / 119.29.29.29 bound strictly to physical NIC via IP_UNICAST_IF,
    /// completely bypassing Clash/FlClash Fake-IP (198.18.0.0/15) and TUN split-CIDR hijacking!
    /// </summary>
    public static string ResolveIPv4DirectViaPhysicalNic(string hostOrIp, string? localPhysicalIp = null, int timeoutMs = 1600)
    {
        return ResolveDnsDirectViaPhysicalNic(hostOrIp, queryAaaa: false, localPhysicalIp, timeoutMs);
    }

    public static string ResolveIPv6DirectViaPhysicalNic(string hostOrIp, string? localPhysicalIp = null, int timeoutMs = 1600)
    {
        return ResolveDnsDirectViaPhysicalNic(hostOrIp, queryAaaa: true, localPhysicalIp, timeoutMs);
    }

    private static string ResolveDnsDirectViaPhysicalNic(string hostOrIp, bool queryAaaa, string? localPhysicalIp, int timeoutMs)
    {
        if (string.IsNullOrWhiteSpace(hostOrIp)) return "";
        string target = hostOrIp.Trim().Trim('[', ']');
        if (IPAddress.TryParse(target, out var literal))
        {
            if (!queryAaaa && literal.AddressFamily == AddressFamily.InterNetwork)
            {
                byte[] b = literal.GetAddressBytes();
                if (b[0] == 198 && (b[1] == 18 || b[1] == 19)) return "";
                return literal.ToString();
            }
            if (queryAaaa && literal.AddressFamily == AddressFamily.InterNetworkV6)
            {
                return literal.ToString();
            }
            return "";
        }

        DetectPhysicalNetworkInfo(out string detectedV4, out int if4, out _, out _);
        string bindIp = !string.IsNullOrWhiteSpace(localPhysicalIp) ? localPhysicalIp : detectedV4;
        IPAddress bindAddr = IPAddress.TryParse(bindIp, out var parsed) ? parsed : IPAddress.Any;

        foreach (string dnsServer in new[] { "223.5.5.5", "119.29.29.29" })
        {
            try
            {
                using var sock = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
                BindSocketToPhysicalInterface(sock, isIpv6: false, if4);
                sock.Bind(new IPEndPoint(bindAddr, 0));
                sock.ReceiveTimeout = timeoutMs;
                byte[] tx = System.Security.Cryptography.RandomNumberGenerator.GetBytes(2);
                var pkt = new List<byte> { tx[0], tx[1], 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00 };
                foreach (string lbl in target.Split('.', StringSplitOptions.RemoveEmptyEntries))
                {
                    byte[] lblBytes = System.Text.Encoding.ASCII.GetBytes(lbl);
                    pkt.Add((byte)lblBytes.Length);
                    pkt.AddRange(lblBytes);
                }
                pkt.Add(0x00);
                pkt.Add(0x00); pkt.Add(queryAaaa ? (byte)0x1C : (byte)0x01); // Type AAAA(28) or A(1)
                pkt.Add(0x00); pkt.Add(0x01); // Class IN
                byte[] req = pkt.ToArray();
                var dnsEp = new IPEndPoint(IPAddress.Parse(dnsServer), 53);
                sock.SendTo(req, dnsEp);
                byte[] resp = new byte[512];
                EndPoint remoteEp = new IPEndPoint(IPAddress.Any, 0);
                int respLen = sock.ReceiveFrom(resp, ref remoteEp);
                if (respLen < 12 || remoteEp is not IPEndPoint rIp || !rIp.Address.Equals(dnsEp.Address) || rIp.Port != 53)
                    continue;
                if (resp[0] != tx[0] || resp[1] != tx[1] || (resp[3] & 0x0F) != 0)
                    continue;
                int idx = req.Length;
                int anCount = (resp[6] << 8) | resp[7];
                for (int a = 0; a < anCount && idx + 12 <= respLen; a++)
                {
                    if ((resp[idx] & 0xC0) == 0xC0) idx += 2;
                    else
                    {
                        while (idx < respLen && resp[idx] != 0) idx += resp[idx] + 1;
                        idx++;
                    }
                    if (idx + 10 > respLen) break;
                    int rType = (resp[idx] << 8) | resp[idx + 1];
                    int rdLen = (resp[idx + 8] << 8) | resp[idx + 9];
                    idx += 10;
                    if (!queryAaaa && rType == 1 && rdLen == 4 && idx + 4 <= respLen)
                    {
                        if (!(resp[idx] == 198 && (resp[idx + 1] == 18 || resp[idx + 1] == 19)))
                        {
                            return $"{resp[idx]}.{resp[idx + 1]}.{resp[idx + 2]}.{resp[idx + 3]}";
                        }
                    }
                    else if (queryAaaa && rType == 28 && rdLen == 16 && idx + 16 <= respLen)
                    {
                        byte[] b16 = new byte[16];
                        Buffer.BlockCopy(resp, idx, b16, 0, 16);
                        return new IPAddress(b16).ToString();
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
            DetectPhysicalNetworkInfo(out string physIp, out int if4, out _, out _);
            string target = ResolveIPv4DirectViaPhysicalNic(host, physIp, Math.Min(1500, timeoutMs));
            if (string.IsNullOrWhiteSpace(target)) target = host;

            var sw = Stopwatch.StartNew();
            using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp);
            BindSocketToPhysicalInterface(socket, isIpv6: false, if4);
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

    private static bool RunHiddenCommand(string fileName, string arguments, int timeoutMs = 4000)
    {
        try
        {
            using var p = Process.Start(new ProcessStartInfo
            {
                FileName = fileName,
                Arguments = arguments,
                UseShellExecute = false,
                CreateNoWindow = true,
                WindowStyle = ProcessWindowStyle.Hidden,
                RedirectStandardOutput = false,
                RedirectStandardError = false
            });
            if (p == null) return false;
            if (!p.WaitForExit(timeoutMs))
            {
                try { p.Kill(); } catch { }
                return false;
            }
            return p.ExitCode == 0;
        }
        catch
        {
            return false;
        }
    }

    private static bool HasAutoStartScheduledTask()
    {
        return RunHiddenCommand("schtasks.exe", $"/Query /TN \"{AutoStartTaskName}\"", 2500);
    }

    private static bool HasPreLoginWindowsService()
    {
        return RunHiddenCommand("sc.exe", $"query \"{PreLoginWindowsService.ServiceName}\"", 2500);
    }

    public static bool IsLaunchOnStartupEnabled()
    {
        try
        {
            if (HasPreLoginWindowsService()) return true;
            if (HasAutoStartScheduledTask()) return true;
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: false);
            if (key == null) return false;
            if (key.GetValue(RunValueName) is string s1 && !string.IsNullOrWhiteSpace(s1)) return true;
            if (key.GetValue(LegacyRunValueName) is string s2 && !string.IsNullOrWhiteSpace(s2)) return true;
            return false;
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
            // Clean up old/duplicate entries first so Windows never double-launches
            RunHiddenCommand("schtasks.exe", $"/Delete /TN \"{AutoStartTaskName}\" /F", 3000);
            using (var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: true))
            {
                key?.DeleteValue(RunValueName, throwOnMissingValue: false);
                key?.DeleteValue(LegacyRunValueName, throwOnMissingValue: false);
            }

            if (!enable)
            {
                if (IsRunningAsAdministrator())
                {
                    RunHiddenCommand("sc.exe", $"stop \"{PreLoginWindowsService.ServiceName}\"", 4000);
                    RunHiddenCommand("sc.exe", $"delete \"{PreLoginWindowsService.ServiceName}\"", 4000);
                    try
                    {
                        using var pol = Registry.LocalMachine.OpenSubKey(@"SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System", writable: true);
                        pol?.DeleteValue("SoftwareSASGeneration", throwOnMissingValue: false);
                    }
                    catch { }
                }
                return true;
            }

            string? exe = Environment.ProcessPath;
            if (string.IsNullOrWhiteSpace(exe)) return false;

            // Maximum-Priority Pre-Login Auto-Start:
            // 1) LocalSystem Windows Service (starts BEFORE Windows login so phone can remotely unlock the PC!)
            // 2) Elevated silent logon Scheduled Task (--tray) so tray UI starts cleanly after login with zero window/UAC popup!
            if (IsRunningAsAdministrator())
            {
                InstallOrStartPreLoginService(exe);
                string tr = $"\\\"{exe}\\\" --tray";
                if (RunHiddenCommand("schtasks.exe", $"/Create /TN \"{AutoStartTaskName}\" /SC ONLOGON /RL HIGHEST /TR \"{tr}\" /F", 4000))
                {
                    return true;
                }
            }

            // Fallback (standard user): HKCU Run with --tray for completely silent tray launch
            using var runKey = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: true);
            if (runKey == null) return false;
            runKey.SetValue(RunValueName, $"\"{exe}\" --tray");
            return true;
        }
        catch
        {
            return false;
        }
    }

    public static void InstallOrStartPreLoginService(string exePath)
    {
        if (string.IsNullOrWhiteSpace(exePath) || !IsRunningAsAdministrator()) return;
        try
        {
            // Enable Windows SoftwareSASGeneration = 1 (Services only) so LocalSystem NovaLinkService can SendSAS (Ctrl+Alt+Del)!
            using (var pol = Registry.LocalMachine.CreateSubKey(@"SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System", writable: true))
            {
                pol?.SetValue("SoftwareSASGeneration", 1, RegistryValueKind.DWord);
            }
        }
        catch { }

        string binPath = $"\\\"{exePath}\\\" --service";
        if (HasPreLoginWindowsService())
        {
            RunHiddenCommand("sc.exe", $"config \"{PreLoginWindowsService.ServiceName}\" binPath= \"{binPath}\" start= auto obj= LocalSystem", 4000);
        }
        else
        {
            RunHiddenCommand("sc.exe", $"create \"{PreLoginWindowsService.ServiceName}\" binPath= \"{binPath}\" start= auto obj= LocalSystem DisplayName= \"NovaLink Pre-Login Guard Service\"", 4000);
        }
        RunHiddenCommand("sc.exe", $"description \"{PreLoginWindowsService.ServiceName}\" \"NovaLink high-priority pre-login guard service for remote unlock before Windows sign-in.\"", 3000);
        RunHiddenCommand("sc.exe", $"failure \"{PreLoginWindowsService.ServiceName}\" reset= 0 actions= restart/3000/restart/5000/restart/10000", 3000);
        RunHiddenCommand("sc.exe", $"start \"{PreLoginWindowsService.ServiceName}\"", 4000);
    }

    /// <summary>
    /// Automatically upgrades any legacy non-silent startup entry (or existing admin autostart missing NovaLinkService)
    /// to maximum-priority pre-login silent service + tray autostart.
    /// </summary>
    public static void MigrateLegacyStartupToSilent()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: false);
            string? vNew = key?.GetValue(RunValueName) as string;
            string? vOld = key?.GetValue(LegacyRunValueName) as string;
            bool hasLegacy = !string.IsNullOrWhiteSpace(vOld);
            bool hasNonSilent = !string.IsNullOrWhiteSpace(vNew) && !vNew.Contains("--tray", StringComparison.OrdinalIgnoreCase);
            bool hasTaskWithoutService = IsRunningAsAdministrator() && HasAutoStartScheduledTask() && !HasPreLoginWindowsService();
            bool canUpgradeToAdminTask = IsRunningAsAdministrator() && (!string.IsNullOrWhiteSpace(vNew) || hasLegacy || hasTaskWithoutService);
            if (hasLegacy || hasNonSilent || canUpgradeToAdminTask)
            {
                SetLaunchOnStartup(true);
            }
        }
        catch { }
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

    public static void SuspendLocalWorkstation()
    {
        try { SetSuspendState(false, false, false); } catch { }
    }

    public static void RebootOrShutdown(bool reboot)
    {
        try
        {
            RunHiddenCommand("shutdown.exe", reboot ? "/r /t 3 /f" : "/s /t 3 /f", 3000);
        }
        catch { }
    }

    [DllImport("powrprof.dll", SetLastError = true)]
    private static extern bool SetSuspendState(bool hibernate, bool forceCritical, bool disableWakeEvent);

    public static bool SetHostSpeakerMute(bool mute)
    {
        IMMDeviceEnumerator? enumerator = null;
        IMMDevice? device = null;
        IAudioEndpointVolume? vol = null;
        try
        {
            enumerator = (IMMDeviceEnumerator)new MMDeviceEnumeratorComObject();
            int hr = enumerator.GetDefaultAudioEndpoint(0 /* eRender */, 1 /* eMultimedia */, out device);
            if (hr != 0 || device == null) return false;
            Guid iid = typeof(IAudioEndpointVolume).GUID;
            hr = device.Activate(ref iid, 23 /* CLSCTX_ALL */, IntPtr.Zero, out object volObj);
            if (hr != 0 || volObj is not IAudioEndpointVolume v) return false;
            vol = v;
            Guid ctx = Guid.Empty;
            return vol.SetMute(mute, ref ctx) == 0;
        }
        catch
        {
            return false;
        }
        finally
        {
            if (vol != null) { try { Marshal.ReleaseComObject(vol); } catch { } }
            if (device != null) { try { Marshal.ReleaseComObject(device); } catch { } }
            if (enumerator != null) { try { Marshal.ReleaseComObject(enumerator); } catch { } }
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
            bool p1Done = p1?.WaitForExit(3000) ?? false;
            var psi2 = new ProcessStartInfo
            {
                FileName = "powercfg.exe",
                Arguments = "/setactive SCHEME_CURRENT",
                UseShellExecute = false,
                CreateNoWindow = true
            };
            using var p2 = Process.Start(psi2);
            p2?.WaitForExit(3000);
            return p1Done && p1!.ExitCode == 0;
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
                static int RunNetsh(string args)
                {
                    using var p = Process.Start(new ProcessStartInfo
                    {
                        FileName = "netsh",
                        Arguments = args,
                        UseShellExecute = false,
                        CreateNoWindow = true,
                        RedirectStandardOutput = false,
                        RedirectStandardError = false
                    });
                    if (p == null) return -1;
                    if (!p.WaitForExit(3000))
                    {
                        try { p.Kill(); } catch { }
                        return -1;
                    }
                    return p.ExitCode;
                }

                // Clear any stale Windows Query-User Public Block rules for this executable & add an explicit Allow rule
                string? exePath = Environment.ProcessPath;
                if (!string.IsNullOrWhiteSpace(exePath) && RunNetsh("advfirewall firewall show rule name=\"NovaLink-App-Allow\"") != 0)
                {
                    RunNetsh($"advfirewall firewall delete rule name=all program=\"{exePath}\"");
                    RunNetsh($"advfirewall firewall add rule name=\"NovaLink-App-Allow\" dir=in action=allow program=\"{exePath}\" profile=any");
                }

                if (RunNetsh("advfirewall firewall show rule name=\"NovaLink-UltraLink-UDP\"") != 0)
                {
                    RunNetsh("advfirewall firewall delete rule name=\"MoonShineLink-UltraLink-v7-UDP\"");
                    RunNetsh("advfirewall firewall add rule name=\"NovaLink-UltraLink-UDP\" dir=in action=allow protocol=UDP localport=47992,47996,47997 profile=any");
                }
                if (RunNetsh("advfirewall firewall show rule name=\"NovaLink-UltraLink-TCP\"") != 0)
                {
                    RunNetsh("advfirewall firewall delete rule name=\"MoonShineLink-UltraLink-v7-TCP\"");
                    RunNetsh("advfirewall firewall add rule name=\"NovaLink-UltraLink-TCP\" dir=in action=allow protocol=TCP localport=47991,47995 profile=any");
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
            "netsh advfirewall firewall delete rule name=\"MoonShineLink-UltraLink-v7-UDP\" 2>$null; " +
            "netsh advfirewall firewall delete rule name=\"MoonShineLink-UltraLink-v7-TCP\" 2>$null; " +
            "netsh advfirewall firewall delete rule name=\"NovaLink-UltraLink-UDP\" 2>$null; " +
            "netsh advfirewall firewall delete rule name=\"NovaLink-UltraLink-TCP\" 2>$null; " +
            "netsh advfirewall firewall add rule name=\"NovaLink-UltraLink-TCP\" dir=in action=allow protocol=TCP localport=47991,47995 profile=any; " +
            "netsh advfirewall firewall add rule name=\"NovaLink-UltraLink-UDP\" dir=in action=allow protocol=UDP localport=47992,47996,47997 profile=any";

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
