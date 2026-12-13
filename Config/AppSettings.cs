using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace MoonShineLink.Config;

public sealed class CustomMacroItem
{
    public string Name { get; set; } = "";
    public string Sequence { get; set; } = "";
}

public sealed class PortForwardRule
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N")[..8];
    public string Name { get; set; } = "自定义转发";
    public string Protocol { get; set; } = "tcp"; // tcp | udp
    public string BindAddr { get; set; } = "127.0.0.1:8080";
    public string TargetAddr { get; set; } = "10.144.88.1:8080";
    public bool Enabled { get; set; } = true;
}

public sealed class WolDeviceItem
{
    public string Name { get; set; } = "";
    public string Mac { get; set; } = "";
    public string Note { get; set; } = "";
}

public sealed class KnownDeviceRecord
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Remark { get; set; } = "";
    public string OsType { get; set; } = "Android"; // Windows | Android | iOS | Unknown
    public string ClientVersion { get; set; } = "2.0.0";
    public string LastIp { get; set; } = "";
    public string DeviceCode { get; set; } = "";
    public string SunshineCertUuid { get; set; } = "";
    public DateTime LastSeenUtc { get; set; } = DateTime.UtcNow;
}

public sealed class AppSettings
{
    public const string AppVersionString = "6.0.5";
    // Verified ultra-low-latency domestic relays: Shanghai (6ms) -> Nanjing (12ms) -> Beijing (37ms) -> Weiai backup (25ms)
    public const string RelayShanghai = "udp://1.117.47.174:11010,tcp://1.117.47.174:11010";
    public const string RelayNanjing  = "udp://1.13.173.155:11010,tcp://1.13.173.155:11010,tcp://1.13.18.126:11010";
    public const string RelayBeijing  = "udp://1.14.63.143:11010,tcp://1.14.63.143:11010";
    public const string DefaultP2pRelays = "udp://1.117.47.174:11010,tcp://1.117.47.174:11010,udp://1.13.173.155:11010,tcp://1.13.173.155:11010,udp://1.14.63.143:11010,tcp://1.14.63.143:11010,tcp://easytier.weiai.org.cn:11010";
    public int ConfigSchemaVersion { get; set; } = 0;

    // Account Login (Zero-Server Encrypted Account Mesh: same account auto-discovers & 1-tap connects!)
    public bool AccountLoggedIn { get; set; } = false;
    public string AccountName { get; set; } = "";
    public string AccountSecretHash { get; set; } = "";

    // Relay region selector: auto | shanghai | nanjing | beijing | custom
    public string RelayRegionPreset { get; set; } = "auto";

    // Core identity & ports
    public string DeviceId { get; set; } = "";
    public string DeviceName { get; set; } = "";
    public string ConnectPasscode { get; set; } = "";
    public string QrAuthToken { get; set; } = "";
    public string PasscodePolicy { get; set; } = "1day"; // once | 1hour | 1day | forever
    public DateTime PasscodeCreatedUtc { get; set; } = DateTime.UtcNow;
    public string FixedPassword { get; set; } = "";

    public string SunshineAdminUser { get; set; } = "moonshine";
    public string SunshineAdminPass { get; set; } = "";
    public int CoordinatorPort { get; set; } = 47991;
    public int DiscoveryPort { get; set; } = 47992;
    public int SunshineHttpPort { get; set; } = 47989;
    public int SunshineHttpsPort { get; set; } = 47984;
    public int SunshineWebPort { get; set; } = 47990;

    // General (常规)
    public bool LaunchOnStartup { get; set; } = false;
    public string ReceiveFolder { get; set; } = "";
    public bool MinimizeToTrayOnClose { get; set; } = true;

    // Appearance & Display (外观画面)
    public string ThemeMode { get; set; } = "light"; // light | dark
    public int DefaultFps { get; set; } = 120;
    public int DefaultQualityIndex { get; set; } = 0; // 0: 2K120, 1: 2K60, 2: 1080P120, 3: 1080P60, 4: 720P60
    public bool AutoFullscreenOnConnect { get; set; } = false;
    public bool PreferHevc { get; set; } = true;
    public bool UseVirtualDisplay { get; set; } = true;
    /// <summary>
    /// "virtual_active" (ensure_active — keeps physical screen lit, recommended!),
    /// "virtual_primary" (ensure_primary),
    /// "virtual_only" (ensure_only_display — privacy black screen),
    /// "physical" (disabled)
    /// </summary>
    public string DisplayMode { get; set; } = "virtual_primary";
    public bool PrivacyBlackScreen { get; set; } = false;
    public string VirtualDisplayOutputName { get; set; } = "";
    public bool AutoMatchClientResolution { get; set; } = true;
    public bool AutoCloseVirtualDisplayOnDisconnect { get; set; } = true;

    // Controls (操控)
    public bool RunAsAdminForGameInput { get; set; } = true;
    public int MouseSensitivityPercent { get; set; } = 100;
    public string HotkeyPrefix { get; set; } = "Ctrl+Alt";
    public double VirtualKeypadScale { get; set; } = 1.0;
    public double VirtualKeypadOpacity { get; set; } = 0.92;
    public List<CustomMacroItem> CustomMacros { get; set; } = new();

    // Security (安全)
    public bool AllowIncomingRemote { get; set; } = true;
    public bool AllowLanPasswordless { get; set; } = true;
    public bool AutoLockOnDisconnect { get; set; } = false;
    public bool AllowFileTransfer { get; set; } = true;
    public bool AllowAudio { get; set; } = true;
    public bool AllowClipboard { get; set; } = true;
    public bool AllowRemotePower { get; set; } = true;
    public bool AllowRemoteTerminal { get; set; } = false;

    // Network (网络)
    public bool EnableLanDiscovery { get; set; } = true;
    public bool AllowIpDirectConnect { get; set; } = true;
    public string TransportProtocol { get; set; } = "auto"; // auto | tcp | mixed | udp
    public bool EnableWakeOnLan { get; set; } = true;
    public bool PreventSleep { get; set; } = true;
    public bool PreventSleepOnLidClose { get; set; } = false;

    // Dual-End Virtual NIC VPN Engine (vpn | disabled)
    public string TunnelMode { get; set; } = "vpn";
    public bool EnableIpv6Direct { get; set; } = false;
    public bool AutoEnableUpnp { get; set; } = false;

    // Built-in FRP v0.72 client settings (支持自建 VPS frps / SakuraFrp / OpenFrp / ChmlFrp)
    public string FrpServerAddr { get; set; } = "";
    public int FrpServerPort { get; set; } = 7000;
    public string FrpAuthToken { get; set; } = "";
    public string FrpTransportProtocol { get; set; } = "quic"; // quic | kcp | tcp
    public int FrpRemotePortOffset { get; set; } = 0;
    public string FrpPublicHost { get; set; } = "";
    public bool FrpUseRawConfig { get; set; } = false;
    public string FrpRawConfigText { get; set; } = "";

    // Custom DDNS / External Public Tunnel Address
    public string CustomPublicHost { get; set; } = "";
    public int CustomHttpPort { get; set; } = 47989;
    public int CustomHttpsPort { get; set; } = 47984;
    public int CustomCoordPort { get; set; } = 47991;
    public int CustomRtspPort { get; set; } = 48010;

    // Primary Zero-Config Cross-Network P2P Engine (Anti-Proxy Direct UDP Hole-Punching, ON by default in v4.0)
    public bool EnableP2pHost { get; set; } = true;
    public bool UseCustomRelay { get; set; } = false;
    public string CustomRelayAddress { get; set; } = "";
    public string CustomRelayProtocol { get; set; } = "mixed"; // mixed | tcp | udp
    public string P2pRelayServers { get; set; } = DefaultP2pRelays;

    // Saved Wake-on-LAN targets (远程开机)
    public List<WolDeviceItem> SavedWolDevices { get; set; } = new();

    // Port forwarding rules (端口映射)
    public List<PortForwardRule> PortForwardRules { get; set; } = new();

    // Persisted known devices & remembered remote passwords
    public List<KnownDeviceRecord> KnownDevices { get; set; } = new();
    public Dictionary<string, string> RememberedPasswords { get; set; } = new();

    public string FormattedDeviceId =>
        DeviceId.Length == 9
            ? $"{DeviceId[..3]} {DeviceId[3..6]} {DeviceId[6..9]}"
            : DeviceId;

    public string EffectiveDeviceName =>
        string.IsNullOrWhiteSpace(DeviceName) ? Environment.MachineName : DeviceName.Trim();

    public string EffectiveReceiveFolder
    {
        get
        {
            if (!string.IsNullOrWhiteSpace(ReceiveFolder)) return ReceiveFolder;
            string userProfile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            return Path.Combine(userProfile, "Downloads", "MoonShineLink");
        }
    }

    public static string ComputeAccountSecretHash(string account, string password)
    {
        string normAcct = (account ?? "").Trim().ToLowerInvariant();
        string raw = $"moonshine-acct-v6:{normAcct}:{password ?? ""}";
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(raw))).ToLowerInvariant();
    }

    public string AccountNetworkName =>
        AccountLoggedIn && AccountSecretHash.Length >= 60 ? $"msacc-{AccountSecretHash[..12]}" : "";

    public string AccountNetworkSecret =>
        AccountLoggedIn && AccountSecretHash.Length >= 60 ? AccountSecretHash[12..36] : "";

    public string AccountAuthToken =>
        AccountLoggedIn && AccountSecretHash.Length >= 60 ? AccountSecretHash[36..60] : "";

    /// <summary>
    /// Deterministic virtual IP on 10.144.0.0/16 when logged into an account (allows multiple PCs + phones
    /// under the same account with zero IP collision!), or 10.144.88.1 in guest DeviceId mode.
    /// </summary>
    public string EffectiveVpnIp
    {
        get
        {
            if (!AccountLoggedIn || string.IsNullOrWhiteSpace(AccountSecretHash))
                return "10.144.88.1";
            string clean = new string(DeviceId.Where(char.IsDigit).ToArray());
            byte[] h = SHA256.HashData(Encoding.UTF8.GetBytes($"ms-pc-ip-v6:{clean}"));
            int oct3 = 1 + (h[0] % 180);  // 1..180 reserved for PCs
            int oct4 = 2 + (h[1] % 250);  // 2..251
            return $"10.144.{oct3}.{oct4}";
        }
    }

    public List<string> GetRelayServerList()
    {
        var list = new List<string>();

        if (UseCustomRelay && !string.IsNullOrWhiteSpace(CustomRelayAddress))
        {
            foreach (string rawPart in CustomRelayAddress.Split(new[] { ',', ';', '\r', '\n', ' ' }, StringSplitOptions.RemoveEmptyEntries))
            {
                string addr = rawPart.Trim();
                if (addr.Length < 4) continue;
                if (addr.Contains("://"))
                {
                    if (!list.Contains(addr, StringComparer.OrdinalIgnoreCase)) list.Add(addr);
                }
                else
                {
                    string hostPort = addr.Contains(':') ? addr : $"{addr}:11010";
                    if (CustomRelayProtocol == "tcp")
                    {
                        list.Add("tcp://" + hostPort);
                    }
                    else if (CustomRelayProtocol == "udp")
                    {
                        list.Add("udp://" + hostPort);
                    }
                    else
                    {
                        list.Add("udp://" + hostPort);
                        list.Add("tcp://" + hostPort);
                    }
                }
            }
        }

        string presetRaw = (RelayRegionPreset ?? "auto").ToLowerInvariant() switch
        {
            "shanghai" => $"{RelayShanghai},{RelayNanjing}",
            "nanjing" => $"{RelayNanjing},{RelayShanghai}",
            "beijing" => $"{RelayBeijing},{RelayShanghai}",
            _ => string.IsNullOrWhiteSpace(P2pRelayServers) ? DefaultP2pRelays : P2pRelayServers
        };

        foreach (string part in presetRaw.Split(new[] { ',', ';', '\r', '\n', ' ' }, StringSplitOptions.RemoveEmptyEntries))
        {
            string u = part.Trim();
            if (u.Length < 8) continue;
            if (!u.Contains("://")) u = "tcp://" + u;
            if (u.Contains("public.easytier.top", StringComparison.OrdinalIgnoreCase)
                || u.Contains("public.easytier.cn", StringComparison.OrdinalIgnoreCase)
                || u.Contains("225284.xyz", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }
            if (!list.Contains(u, StringComparer.OrdinalIgnoreCase))
            {
                list.Add(u);
            }
        }

        if (list.Count == 0)
        {
            foreach (string def in DefaultP2pRelays.Split(','))
            {
                list.Add(def);
            }
        }
        return list;
    }

    public bool IsTempPasscodeExpired()
    {
        return PasscodePolicy switch
        {
            "1hour" => (DateTime.UtcNow - PasscodeCreatedUtc) > TimeSpan.FromHours(1),
            "1day" => (DateTime.UtcNow - PasscodeCreatedUtc) > TimeSpan.FromDays(1),
            _ => false
        };
    }
}

public sealed class SettingsStore
{
    private static readonly JsonSerializerOptions JsonOpts = new() { WriteIndented = true };
    private readonly object _lock = new();

    public string DataDirectory { get; }
    public string RuntimeDirectory { get; }
    public string SunshineConfigDirectory { get; }
    public string SettingsFilePath { get; }
    public AppSettings Current { get; private set; }

    public SettingsStore()
    {
        string localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        DataDirectory = Path.Combine(localAppData, "MoonShineLink");
        RuntimeDirectory = Path.Combine(DataDirectory, "runtime", "v2");
        SunshineConfigDirectory = Path.Combine(DataDirectory, "sunshine-config");
        SettingsFilePath = Path.Combine(DataDirectory, "settings.json");

        Directory.CreateDirectory(DataDirectory);
        Directory.CreateDirectory(RuntimeDirectory);
        Directory.CreateDirectory(SunshineConfigDirectory);

        Current = LoadOrCreate();
        try { Directory.CreateDirectory(Current.EffectiveReceiveFolder); } catch { }
    }

    private AppSettings LoadOrCreate()
    {
        lock (_lock)
        {
            AppSettings? loaded = null;
            if (File.Exists(SettingsFilePath))
            {
                try
                {
                    loaded = JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(SettingsFilePath, Encoding.UTF8));
                }
                catch { }
            }

            bool dirty = false;
            loaded ??= new AppSettings();

            if (string.IsNullOrWhiteSpace(loaded.DeviceId) || loaded.DeviceId.Length != 9 || !loaded.DeviceId.All(char.IsDigit))
            {
                loaded.DeviceId = GenerateDigits(9, noLeadingZero: true);
                dirty = true;
            }
            if (string.IsNullOrWhiteSpace(loaded.DeviceName))
            {
                loaded.DeviceName = Environment.MachineName;
                dirty = true;
            }
            if (string.IsNullOrWhiteSpace(loaded.ConnectPasscode) || loaded.ConnectPasscode.Length != 6)
            {
                loaded.ConnectPasscode = GenerateDigits(6, noLeadingZero: false);
                loaded.PasscodeCreatedUtc = DateTime.UtcNow;
                dirty = true;
            }
            if (string.IsNullOrWhiteSpace(loaded.ReceiveFolder))
            {
                loaded.ReceiveFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "MoonShineLink");
                dirty = true;
            }
            if (string.IsNullOrWhiteSpace(loaded.SunshineAdminUser))
            {
                loaded.SunshineAdminUser = "moonshine";
                dirty = true;
            }
            if (string.IsNullOrWhiteSpace(loaded.SunshineAdminPass))
            {
                loaded.SunshineAdminPass = GenerateSecretToken(20);
                dirty = true;
            }
            if (string.IsNullOrWhiteSpace(loaded.QrAuthToken))
            {
                loaded.QrAuthToken = GenerateSecretToken(16);
                dirty = true;
            }
            if (string.IsNullOrWhiteSpace(loaded.P2pRelayServers)
                || loaded.P2pRelayServers.Contains("public.easytier.top", StringComparison.OrdinalIgnoreCase)
                || loaded.P2pRelayServers.Contains("public.easytier.cn", StringComparison.OrdinalIgnoreCase)
                || string.Equals(loaded.P2pRelayServers.Trim(), "tcp://easytier.weiai.org.cn:11010,udp://easytier.weiai.org.cn:11010", StringComparison.OrdinalIgnoreCase))
            {
                loaded.P2pRelayServers = AppSettings.DefaultP2pRelays;
                dirty = true;
            }
            if (loaded.ConfigSchemaVersion < 6)
            {
                // Upgrade to v6.0: Beijing/Shanghai/Nanjing ultra-low-latency relays + in-process NativeStreamHost
                loaded.TunnelMode = "vpn";
                loaded.EnableP2pHost = true;
                loaded.UseVirtualDisplay = true;
                loaded.AutoMatchClientResolution = true;
                loaded.AutoCloseVirtualDisplayOnDisconnect = true;
                loaded.P2pRelayServers = AppSettings.DefaultP2pRelays;
                if (string.IsNullOrWhiteSpace(loaded.RelayRegionPreset)) loaded.RelayRegionPreset = "auto";
                loaded.ConfigSchemaVersion = 6;
                dirty = true;
            }
            // Migrate legacy virtual_only / virtual_active to virtual_primary (origin 0,0 avoids multi-monitor mixed-DPI fullscreen game touch offset!)
            if (string.IsNullOrWhiteSpace(loaded.DisplayMode) || (loaded.DisplayMode == "virtual_only" && !loaded.PrivacyBlackScreen))
            {
                loaded.DisplayMode = "virtual_primary";
                dirty = true;
            }
            loaded.CustomMacros ??= new();
            loaded.PortForwardRules ??= new();
            loaded.KnownDevices ??= new();
            loaded.RememberedPasswords ??= new();
            loaded.SavedWolDevices ??= new();

            if (dirty || !File.Exists(SettingsFilePath))
            {
                SaveInternal(loaded);
            }
            return loaded;
        }
    }

    public string RefreshPasscode()
    {
        lock (_lock)
        {
            Current.ConnectPasscode = GenerateDigits(6, noLeadingZero: false);
            Current.PasscodeCreatedUtc = DateTime.UtcNow;
            SaveInternal(Current);
            return Current.ConnectPasscode;
        }
    }

    public void UpsertKnownDevice(KnownDeviceRecord rec)
    {
        if (string.IsNullOrWhiteSpace(rec.Name) && string.IsNullOrWhiteSpace(rec.Id)) return;
        lock (_lock)
        {
            var existing = Current.KnownDevices.FirstOrDefault(d =>
                (!string.IsNullOrEmpty(rec.Id) && string.Equals(d.Id, rec.Id, StringComparison.OrdinalIgnoreCase))
                || (!string.IsNullOrEmpty(rec.SunshineCertUuid) && string.Equals(d.SunshineCertUuid, rec.SunshineCertUuid, StringComparison.OrdinalIgnoreCase))
                || (!string.IsNullOrEmpty(rec.Name) && string.Equals(d.Name, rec.Name, StringComparison.OrdinalIgnoreCase) && string.Equals(d.OsType, rec.OsType, StringComparison.OrdinalIgnoreCase)));

            if (existing == null)
            {
                if (string.IsNullOrEmpty(rec.Id)) rec.Id = Guid.NewGuid().ToString("N")[..10];
                rec.LastSeenUtc = DateTime.UtcNow;
                Current.KnownDevices.Insert(0, rec);
            }
            else
            {
                if (!string.IsNullOrWhiteSpace(rec.Name)) existing.Name = rec.Name;
                if (!string.IsNullOrWhiteSpace(rec.OsType)) existing.OsType = rec.OsType;
                if (!string.IsNullOrWhiteSpace(rec.ClientVersion)) existing.ClientVersion = rec.ClientVersion;
                if (!string.IsNullOrWhiteSpace(rec.LastIp)) existing.LastIp = rec.LastIp;
                if (!string.IsNullOrWhiteSpace(rec.DeviceCode)) existing.DeviceCode = rec.DeviceCode;
                if (!string.IsNullOrWhiteSpace(rec.SunshineCertUuid)) existing.SunshineCertUuid = rec.SunshineCertUuid;
                existing.LastSeenUtc = DateTime.UtcNow;
            }
            SaveInternal(Current);
        }
    }

    public void RemoveKnownDevice(string id)
    {
        lock (_lock)
        {
            Current.KnownDevices.RemoveAll(d => string.Equals(d.Id, id, StringComparison.OrdinalIgnoreCase));
            SaveInternal(Current);
        }
    }

    public void Save()
    {
        lock (_lock)
        {
            SaveInternal(Current);
        }
    }

    private void SaveInternal(AppSettings settings)
    {
        File.WriteAllText(SettingsFilePath, JsonSerializer.Serialize(settings, JsonOpts), new UTF8Encoding(false));
    }

    public static string GenerateDigits(int count, bool noLeadingZero)
    {
        var sb = new StringBuilder(count);
        for (int i = 0; i < count; i++)
        {
            int min = (i == 0 && noLeadingZero) ? 1 : 0;
            sb.Append(RandomNumberGenerator.GetInt32(min, 10));
        }
        return sb.ToString();
    }

    public static string GenerateSecretToken(int length)
    {
        const string chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
        var sb = new StringBuilder(length);
        for (int i = 0; i < length; i++)
        {
            sb.Append(chars[RandomNumberGenerator.GetInt32(0, chars.Length)]);
        }
        return sb.ToString();
    }
}
