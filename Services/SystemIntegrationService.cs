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
            Name = "唯爱公益高速中继 (主力)",
            Region = "国内高速 BGP",
            ProtocolTag = "TCP+UDP 混合",
            Uri = "tcp://easytier.weiai.org.cn:11010",
            Host = "easytier.weiai.org.cn",
            Port = 11010
        },
        new CommunityRelayNode
        {
            Name = "EasyTier 社区双线节点",
            Region = "国内多线",
            ProtocolTag = "TCP+UDP 混合",
            Uri = "tcp://225284.xyz:11010",
            Host = "225284.xyz",
            Port = 11010
        },
        new CommunityRelayNode
        {
            Name = "EasyTier 官方社区节点",
            Region = "全球加速",
            ProtocolTag = "TCP 稳定",
            Uri = "tcp://public.easytier.net:11010",
            Host = "public.easytier.net",
            Port = 11010
        },
        new CommunityRelayNode
        {
            Name = "社区备用节点 (广州/华南)",
            Region = "华南电信/联通",
            ProtocolTag = "TCP+UDP 混合",
            Uri = "tcp://et.ie12vps.xyz:11010",
            Host = "et.ie12vps.xyz",
            Port = 11010
        }
    };

    public static async Task<int> MeasureTcpLatencyMsAsync(string host, int port, int timeoutMs = 2500, CancellationToken ct = default)
    {
        try
        {
            var sw = Stopwatch.StartNew();
            using var client = new TcpClient();
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(timeoutMs);
            await client.ConnectAsync(host, port, cts.Token);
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
                string checkArgs = "advfirewall firewall show rule name=\"MoonShineLink-P2P-UDP\"";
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
                    "advfirewall firewall add rule name=\"MoonShineLink-P2P-UDP\" dir=in action=allow protocol=UDP localport=11015,47992,47998,47999,48000,48002,48010 profile=any",
                    "advfirewall firewall add rule name=\"MoonShineLink-P2P-TCP\" dir=in action=allow protocol=TCP localport=11015,47984,47989,47990,47991,48010 profile=any"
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
            "netsh advfirewall firewall add rule name=\"MoonShineLink-Coordinator\" dir=in action=allow protocol=TCP localport=47984,47989,47990,47991,48010,11015; " +
            "netsh advfirewall firewall add rule name=\"MoonShineLink-UDP\" dir=in action=allow protocol=UDP localport=47992,47998,47999,48000,48002,48010,11015";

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
