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

public sealed class ScreenWallHostItem
{
    public string Name { get; set; } = "";
    public string Host { get; set; } = ""; // LAN IP or Public IPv6 of another PC
    public int CoordPort { get; set; } = 47991;
    public string DeviceId { get; set; } = "";
    public string Auth { get; set; } = "";
}

public sealed class QuickLaunchAppItem
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N")[..8];
    public string Name { get; set; } = "";
    public string ExePath { get; set; } = "";
    public string Args { get; set; } = "";
    public string IconEmoji { get; set; } = "🚀";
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
    public const string AppVersionString = "2.2.159";
    public const string DefaultSignalingBrokers = "broker.emqx.io:1883,test.mosquitto.org:1883";
    public int ConfigSchemaVersion { get; set; } = 0;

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
    public string Language { get; set; } = "auto"; // auto | zh-CN | en | zh-TW | ja
    public bool LaunchOnStartup { get; set; } = false;
    public string ReceiveFolder { get; set; } = "";
    public bool MinimizeToTrayOnClose { get; set; } = true;

    // Appearance & Display (外观画面)
    public string ThemeMode { get; set; } = "dark"; // dark (Liquid Glass Obsidian) | light (Liquid Glass Silk)
    public string ScreenWallLayout { get; set; } = "grid2"; // single | grid2 | grid3 | list
    public string ScreenWallQuality { get; set; } = "standard"; // low | standard | high | ultra
    public int ScreenWallFps { get; set; } = 30; // 5 | 15 | 30 | 60
    public string CustomCoverImagePath { get; set; } = "";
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

    // UltraLink v7 Zero-VPN Direct P2P Cross-Network Engine (IPv6 + IPv4 STUN/ICE + Optional Custom UDP Relay)
    public bool EnableWanDirect { get; set; } = true;
    public bool EnableIpv6P2p { get; set; } = true;
    public bool EnableUpnpMapping { get; set; } = true;
    public string SignalingBrokers { get; set; } = DefaultSignalingBrokers;
    public bool UseCustomUdpRelay { get; set; } = false;
    public string CustomUdpRelayAddr { get; set; } = "";
    public string CustomUdpRelayToken { get; set; } = "";

    // Saved Wake-on-LAN targets (远程开机)
    public List<WolDeviceItem> SavedWolDevices { get; set; } = new();

    // Saved remote PCs for PC Screen Wall (屏幕墙 - excludes local PC)
    public List<ScreenWallHostItem> ScreenWallHosts { get; set; } = new();

    // Port forwarding rules (端口映射)
    public List<PortForwardRule> PortForwardRules { get; set; } = new();

    // Quick launch apps (快速启动)
    public List<QuickLaunchAppItem> QuickLaunchApps { get; set; } = new();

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

    public List<string> GetSignalingBrokerList()
    {
        var list = new List<string>();
        string raw = string.IsNullOrWhiteSpace(SignalingBrokers) ? DefaultSignalingBrokers : SignalingBrokers;
        foreach (string part in raw.Split(new[] { ',', ';', '\r', '\n', ' ' }, StringSplitOptions.RemoveEmptyEntries))
        {
            string u = part.Trim();
            if (u.Length >= 4 && !list.Contains(u, StringComparer.OrdinalIgnoreCase))
            {
                list.Add(u);
            }
        }
        if (list.Count == 0)
        {
            list.Add("broker.emqx.io:1883");
            list.Add("test.mosquitto.org:1883");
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

    public SettingsStore(string? customDataDir = null)
    {
        if (!string.IsNullOrWhiteSpace(customDataDir))
        {
            DataDirectory = customDataDir;
        }
        else
        {
            string localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            DataDirectory = Path.Combine(localAppData, "MoonShineLink");
        }
        RuntimeDirectory = Path.Combine(DataDirectory, "runtime", "v2");
        SunshineConfigDirectory = Path.Combine(DataDirectory, "sunshine-config");
        SettingsFilePath = Path.Combine(DataDirectory, "settings.json");

        Directory.CreateDirectory(DataDirectory);
        Directory.CreateDirectory(RuntimeDirectory);
        Directory.CreateDirectory(SunshineConfigDirectory);

        Current = LoadOrCreate();
        try { Directory.CreateDirectory(Current.EffectiveReceiveFolder); } catch { }
        MoonShineLink.Services.ServiceConfigBridge.SaveCurrentUserDataDirectory(DataDirectory);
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
            if (loaded.ConfigSchemaVersion < 7)
            {
                // Upgrade to v7.0: UltraLink v7 Zero-VPN Direct P2P + 2K 120Hz UDP Streaming
                loaded.EnableWanDirect = true;
                loaded.EnableIpv6P2p = true;
                loaded.EnableUpnpMapping = true;
                loaded.UseVirtualDisplay = true;
                loaded.AutoMatchClientResolution = true;
                loaded.AutoCloseVirtualDisplayOnDisconnect = true;
                loaded.DefaultQualityIndex = 0; // 2K 120Hz
                loaded.DefaultFps = 120;
                loaded.PreferHevc = true;
                if (string.IsNullOrWhiteSpace(loaded.SignalingBrokers))
                    loaded.SignalingBrokers = AppSettings.DefaultSignalingBrokers;
                loaded.ConfigSchemaVersion = 7;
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
            loaded.QuickLaunchApps ??= new();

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
                if (!string.IsNullOrWhiteSpace(rec.Id) && (string.IsNullOrWhiteSpace(existing.Id) || existing.Id.StartsWith("dev_", StringComparison.OrdinalIgnoreCase)))
                    existing.Id = rec.Id;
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
