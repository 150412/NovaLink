using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;

namespace MoonShineLink.Services;

public sealed class DisplayOutputInfo
{
    public string DeviceName { get; set; } = "";
    public string AdapterName { get; set; } = "";
    public string MonitorName { get; set; } = "";
    public string MonitorHardwareId { get; set; } = "";
    public bool IsAttached { get; set; }
    public bool IsPrimary { get; set; }
    public bool IsVirtual { get; set; }
    public bool IsMttVdd { get; set; }
    public int Width { get; set; }
    public int Height { get; set; }
    public int RefreshRate { get; set; }
    public bool Supports2k120 { get; set; }

    public string Summary =>
        $"{DeviceName} ({AdapterName}{(string.IsNullOrEmpty(MonitorName) ? "" : " / " + MonitorName)}) {(IsAttached ? $"{Width}x{Height}@{RefreshRate}Hz" : "未激活")}{(IsPrimary ? " [主屏]" : "")}{(IsVirtual ? " [虚拟屏]" : "")}";
}

public sealed class VirtualDisplayStatus
{
    public bool DriverNodeInstalled { get; set; }
    public bool DriverNodeDisabled { get; set; }
    public uint DriverProblemCode { get; set; }
    public string DriverInstanceId { get; set; } = "";
    public bool HasActiveMttVdd { get; set; }
    public bool HasActiveVirtualDisplay { get; set; }
    public string ActiveVirtualDisplayName { get; set; } = "";
    public string ActiveVirtualMode { get; set; } = "";
    public bool Supports2k120 { get; set; }
    public string PrimaryHardwareGpu { get; set; } = "";
    public List<DisplayOutputInfo> AllOutputs { get; set; } = new();

    public string StatusSummary
    {
        get
        {
            if (HasActiveVirtualDisplay)
            {
                string tag2k = Supports2k120 ? " · 支持 2K 120Hz" : "";
                return $"虚拟显示器已就绪 ({ActiveVirtualDisplayName} · {ActiveVirtualMode}{tag2k})";
            }
            if (DriverNodeInstalled && DriverNodeDisabled)
            {
                return "已检测到虚拟显示器驱动（当前未启用，点一键开启即可启用 2K 120Hz 虚拟屏）";
            }
            if (DriverNodeInstalled && DriverProblemCode != 0)
            {
                return $"虚拟显示器驱动状态异常 (Code {DriverProblemCode})，请点一键修复/开启";
            }
            if (DriverNodeInstalled)
            {
                return "虚拟显示器驱动已启动，等待扩展输出（请点一键开启自动扩展）";
            }
            return "未安装虚拟显示器（建议一键开启 2K 120Hz 虚拟屏，完美匹配手机满屏与高刷）";
        }
    }
}

public static class VirtualDisplayManager
{
    public const string VddConfigDir = @"C:\VirtualDisplayDriver";
    public const string VddConfigFile = @"C:\VirtualDisplayDriver\vdd_settings.xml";
    public const string VddHardwareId = @"Root\MttVDD";

    private static readonly Guid GuidDevClassDisplay = new("4D36E968-E325-11CE-BFC1-08002BE10318");

    public static string SetupLogPath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MoonShineLink", "vdd-setup.log");

    public static string DetectPrimaryHardwareGpuName()
    {
        uint devNum = 0;
        var dd = new DISPLAY_DEVICEW { cb = Marshal.SizeOf<DISPLAY_DEVICEW>() };
        string fallback = "default";
        while (EnumDisplayDevicesW(null, devNum, ref dd, 0))
        {
            devNum++;
            if ((dd.StateFlags & DISPLAY_DEVICE_MIRRORING_DRIVER) != 0)
            {
                dd = new DISPLAY_DEVICEW { cb = Marshal.SizeOf<DISPLAY_DEVICEW>() };
                continue;
            }
            string name = (dd.DeviceString ?? "").Trim();
            if (!string.IsNullOrEmpty(name) && !IsVirtualAdapterString(name)
                && !name.Contains("Basic Render", StringComparison.OrdinalIgnoreCase)
                && !name.Contains("Basic Display", StringComparison.OrdinalIgnoreCase))
            {
                if ((dd.StateFlags & DISPLAY_DEVICE_PRIMARY_DEVICE) != 0)
                {
                    return name;
                }
                fallback = name;
            }
            dd = new DISPLAY_DEVICEW { cb = Marshal.SizeOf<DISPLAY_DEVICEW>() };
        }
        return fallback;
    }

    private static bool IsVirtualAdapterString(string text)
    {
        if (string.IsNullOrWhiteSpace(text)) return false;
        return text.Contains("Virtual Display", StringComparison.OrdinalIgnoreCase)
               || text.Contains("MttVDD", StringComparison.OrdinalIgnoreCase)
               || text.Contains("SudoMaker", StringComparison.OrdinalIgnoreCase)
               || text.Contains("GameViewer", StringComparison.OrdinalIgnoreCase)
               || text.Contains("IddSample", StringComparison.OrdinalIgnoreCase)
               || text.Contains("Parsec", StringComparison.OrdinalIgnoreCase)
               || text.Contains("Indirect Display", StringComparison.OrdinalIgnoreCase);
    }

    private static bool IsMttVddMonitorId(string monitorId, string monitorString, string adapter)
    {
        string combined = (monitorId ?? "") + " " + (monitorString ?? "") + " " + (adapter ?? "");
        return combined.Contains("MTT", StringComparison.OrdinalIgnoreCase)
               || combined.Contains("LNX", StringComparison.OrdinalIgnoreCase)
               || combined.Contains("MttVDD", StringComparison.OrdinalIgnoreCase)
               || combined.Contains("Virtual Display Driver", StringComparison.OrdinalIgnoreCase);
    }

    private static bool IsVirtualMonitorId(string monitorId, string monitorString)
    {
        string combined = (monitorId ?? "") + " " + (monitorString ?? "");
        return combined.Contains("MTT", StringComparison.OrdinalIgnoreCase)
               || combined.Contains("VDD", StringComparison.OrdinalIgnoreCase)
               || combined.Contains("LNX", StringComparison.OrdinalIgnoreCase)
               || combined.Contains("Virtual", StringComparison.OrdinalIgnoreCase)
               || combined.Contains("IDD", StringComparison.OrdinalIgnoreCase)
               || combined.Contains("SUDO", StringComparison.OrdinalIgnoreCase);
    }

    public static VirtualDisplayStatus InspectStatus()
    {
        var status = new VirtualDisplayStatus
        {
            PrimaryHardwareGpu = DetectPrimaryHardwareGpuName(),
            AllOutputs = EnumerateDisplayOutputs()
        };

        InspectPnpDisplayNodes(status);

        // Strictly match our own MttVDD output first; ignore third-party adapters (GameViewer/SudoMaker) when MttVDD is installed!
        var mttOut = status.AllOutputs.FirstOrDefault(o => o.IsMttVdd && o.IsAttached)
                     ?? status.AllOutputs.FirstOrDefault(o => o.IsMttVdd);
        status.HasActiveMttVdd = mttOut != null && mttOut.IsAttached;

        var vOut = mttOut
                   ?? (status.DriverNodeInstalled
                       ? null
                       : (status.AllOutputs.FirstOrDefault(o => o.IsVirtual && o.IsAttached)
                          ?? status.AllOutputs.FirstOrDefault(o => o.IsVirtual)));

        if (vOut != null)
        {
            status.DriverNodeInstalled = true;
            if (vOut.IsAttached)
            {
                status.HasActiveVirtualDisplay = true;
                status.ActiveVirtualDisplayName = vOut.DeviceName;
                status.ActiveVirtualMode = $"{vOut.Width}x{vOut.Height}@{vOut.RefreshRate}Hz";
                status.Supports2k120 = vOut.Supports2k120;
            }
        }

        return status;
    }

    public static List<DisplayOutputInfo> EnumerateDisplayOutputs()
    {
        var list = new List<DisplayOutputInfo>();
        uint devNum = 0;
        var dd = new DISPLAY_DEVICEW { cb = Marshal.SizeOf<DISPLAY_DEVICEW>() };
        while (EnumDisplayDevicesW(null, devNum, ref dd, 0))
        {
            devNum++;
            if (string.IsNullOrWhiteSpace(dd.DeviceName))
            {
                dd = new DISPLAY_DEVICEW { cb = Marshal.SizeOf<DISPLAY_DEVICEW>() };
                continue;
            }
            bool attached = (dd.StateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP) != 0;
            bool primary = (dd.StateFlags & DISPLAY_DEVICE_PRIMARY_DEVICE) != 0;
            bool mirroring = (dd.StateFlags & DISPLAY_DEVICE_MIRRORING_DRIVER) != 0;
            if (mirroring)
            {
                dd = new DISPLAY_DEVICEW { cb = Marshal.SizeOf<DISPLAY_DEVICEW>() };
                continue;
            }

            string adapter = (dd.DeviceString ?? "").Trim();
            string monName = "";
            string monId = "";

            var monDd = new DISPLAY_DEVICEW { cb = Marshal.SizeOf<DISPLAY_DEVICEW>() };
            if (EnumDisplayDevicesW(dd.DeviceName, 0, ref monDd, 0))
            {
                monName = (monDd.DeviceString ?? "").Trim();
                monId = (monDd.DeviceID ?? "").Trim();
            }

            bool isMtt = IsMttVddMonitorId(monId, monName, adapter);
            bool isVirtual = isMtt || IsVirtualAdapterString(adapter) || IsVirtualMonitorId(monId, monName);

            var info = new DisplayOutputInfo
            {
                DeviceName = dd.DeviceName,
                AdapterName = adapter,
                MonitorName = monName,
                MonitorHardwareId = monId,
                IsAttached = attached,
                IsPrimary = primary,
                IsVirtual = isVirtual,
                IsMttVdd = isMtt
            };

            if (attached)
            {
                var dm = new DEVMODEW { dmSize = (short)Marshal.SizeOf<DEVMODEW>() };
                if (EnumDisplaySettingsW(dd.DeviceName, ENUM_CURRENT_SETTINGS, ref dm))
                {
                    info.Width = dm.dmPelsWidth;
                    info.Height = dm.dmPelsHeight;
                    info.RefreshRate = dm.dmDisplayFrequency;
                }
                info.Supports2k120 = CheckSupportsMode(dd.DeviceName, 2560, 1440, 119);
            }

            // Only show displays actually attached to the Windows desktop!
            // Third-party IDD drivers (SudoMaker, GameViewer, etc.) expose 8~16 detached ghost slots
            // that would otherwise spam the display list.
            if (attached)
            {
                list.Add(info);
            }
            dd = new DISPLAY_DEVICEW { cb = Marshal.SizeOf<DISPLAY_DEVICEW>() };
        }
        return list;
    }

    public static bool CheckSupportsMode(string deviceName, int width, int height, int minHz)
    {
        int modeIdx = 0;
        var dm = new DEVMODEW { dmSize = (short)Marshal.SizeOf<DEVMODEW>() };
        while (EnumDisplaySettingsW(deviceName, modeIdx++, ref dm))
        {
            if (dm.dmPelsWidth == width && dm.dmPelsHeight == height && dm.dmDisplayFrequency >= minHz)
            {
                return true;
            }
            dm = new DEVMODEW { dmSize = (short)Marshal.SizeOf<DEVMODEW>() };
        }
        return false;
    }

    public static bool ApplyDisplayMode(string deviceName, int width, int height, int refreshRateHz)
    {
        var dm = new DEVMODEW { dmSize = (short)Marshal.SizeOf<DEVMODEW>() };
        if (!EnumDisplaySettingsW(deviceName, ENUM_CURRENT_SETTINGS, ref dm))
        {
            return false;
        }
        dm.dmPelsWidth = width;
        dm.dmPelsHeight = height;
        dm.dmDisplayFrequency = refreshRateHz;
        dm.dmFields = DM_PELSWIDTH | DM_PELSHEIGHT | DM_DISPLAYFREQUENCY;
        int res = ChangeDisplaySettingsExW(deviceName, ref dm, IntPtr.Zero, CDS_UPDATEREGISTRY, IntPtr.Zero);
        return res == DISP_CHANGE_SUCCESSFUL;
    }

    /// <summary>
    /// Returns true physical pixel coordinates &amp; dimensions from Win32 EnumDisplaySettingsW,
    /// completely immune to Windows System-DPI virtualization across mixed-DPI monitors / MttVDD.
    /// </summary>
    public static bool TryGetPhysicalDisplayBounds(string deviceName, out System.Drawing.Rectangle bounds)
    {
        bounds = default;
        if (string.IsNullOrWhiteSpace(deviceName)) return false;
        var dm = new DEVMODEW { dmSize = (short)Marshal.SizeOf<DEVMODEW>() };
        if (EnumDisplaySettingsW(deviceName, ENUM_CURRENT_SETTINGS, ref dm) && dm.dmPelsWidth > 0 && dm.dmPelsHeight > 0)
        {
            bounds = new System.Drawing.Rectangle(dm.dmPositionX, dm.dmPositionY, dm.dmPelsWidth, dm.dmPelsHeight);
            return true;
        }
        return false;
    }

    /// <summary>
    /// Builds Virtual Display Driver 26.12.3 XML bound to the real hardware GPU.
    /// IMPORTANT: Windows IddCx hard-caps TargetModes at 100 (Status -1073741637 / STATUS_NOT_SUPPORTED if >100!).
    /// MttVDD generates (entries + unique(W,H) * globalRefreshRates) modes, so we strictly deduplicate by (W,H),
    /// use 3 global rates (60/90/120Hz), and cap unique resolutions to <= 14 (<= 56 total modes — NEVER overflows!).
    /// Connected phone fullscreen tiers are always inserted FIRST so they are guaranteed present.
    /// </summary>
    public static string BuildOptimized2k120VddXml(
        string? gpuFriendlyName = null,
        (int W, int H, int Hz)? extraCustomMode = null,
        IEnumerable<(int W, int H, int Hz)>? additionalModes = null)
    {
        string gpu = !string.IsNullOrWhiteSpace(gpuFriendlyName)
            ? gpuFriendlyName.Trim()
            : DetectPrimaryHardwareGpuName();
        if (string.IsNullOrWhiteSpace(gpu)) gpu = "default";

        var uniqueModes = new List<(int W, int H, int Hz)>();
        var seenWh = new HashSet<(int W, int H)>();

        void AddUnique((int W, int H, int Hz) m)
        {
            if (uniqueModes.Count >= 14) return;
            if (m.W < 640 || m.H < 480) return;
            int hz = Math.Clamp(m.Hz, 60, 120);
            if (seenWh.Add((m.W, m.H)))
            {
                uniqueModes.Add((m.W, m.H, hz));
            }
        }

        // 1. Connected phone's exact target & 4 quality-tier fullscreen resolutions ALWAYS go first!
        if (extraCustomMode.HasValue)
        {
            AddUnique(extraCustomMode.Value);
        }
        if (additionalModes != null)
        {
            foreach (var m in additionalModes) AddUnique(m);
        }

        // 2. Compact standard & flagship phone presets (unique (W,H) only; global rates add 60/90/120Hz automatically!)
        var defaults = new (int W, int H, int Hz)[]
        {
            (2560, 1440, 120), // 2K 16:9
            (1920, 1080, 120), // 1080P 16:9
            (3120, 1440, 120), // 旗舰 2K 手机满屏
            (2400, 1080, 120), // 主流 20:9 手机满屏
            (2352, 1080, 120), // 旗舰 21.7:9 手机满屏 (GT8 Pro 等)
            (3840, 2160, 60),  // 4K 16:9
            (1760, 808, 60),   // 手机清晰满屏
            (1312, 600, 60),   // 手机流畅满屏
            (1280, 720, 60)    // 720P 兜底
        };
        foreach (var d in defaults) AddUnique(d);

        var resSb = new StringBuilder();
        foreach (var m in uniqueModes)
        {
            resSb.AppendLine("        <resolution>");
            resSb.AppendLine($"            <width>{m.W}</width>");
            resSb.AppendLine($"            <height>{m.H}</height>");
            resSb.AppendLine($"            <refresh_rate>{m.Hz}</refresh_rate>");
            resSb.AppendLine("        </resolution>");
        }

        string safeGpu = gpu.Replace("&", "&amp;").Replace("<", "&lt;").Replace(">", "&gt;");
        return $"""
<?xml version='1.0' encoding='utf-8'?>
<vdd_settings>
    <monitors>
        <count>1</count>
    </monitors>

    <gpu>
        <friendlyname>{safeGpu}</friendlyname>
    </gpu>

    <global>
        <g_refresh_rate>60</g_refresh_rate>
        <g_refresh_rate>90</g_refresh_rate>
        <g_refresh_rate>120</g_refresh_rate>
    </global>

    <resolutions>
{resSb.ToString().TrimEnd()}
    </resolutions>

    <logging>
        <SendLogsThroughPipe>false</SendLogsThroughPipe>
        <logging>false</logging>
        <debuglogging>false</debuglogging>
    </logging>

    <colour>
        <SDR10bit>false</SDR10bit>
        <HDRPlus>false</HDRPlus>
        <ColourFormat>RGB</ColourFormat>
    </colour>

    <cursor>
        <HardwareCursor>true</HardwareCursor>
        <CursorMaxX>128</CursorMaxX>
        <CursorMaxY>128</CursorMaxY>
        <AlphaCursorSupport>true</AlphaCursorSupport>
        <XorCursorSupportLevel>2</XorCursorSupportLevel>
    </cursor>

    <edid>
        <CustomEdid>false</CustomEdid>
        <CustomDisplayId>false</CustomDisplayId>
        <PreventSpoof>false</PreventSpoof>
        <EdidCeaOverride>false</EdidCeaOverride>
    </edid>

    <iddcx>
        <D3D12SwapChain>true</D3D12SwapChain>
        <VirtualI2c>false</VirtualI2c>
        <StaticDesktopReencodeFrameCount>0</StaticDesktopReencodeFrameCount>
    </iddcx>

    <hdr_advanced>
        <hdr10_static_metadata>
            <enabled>false</enabled>
            <max_display_mastering_luminance>1000.0</max_display_mastering_luminance>
            <min_display_mastering_luminance>0.05</min_display_mastering_luminance>
            <max_content_light_level>1000</max_content_light_level>
            <max_frame_avg_light_level>400</max_frame_avg_light_level>
        </hdr10_static_metadata>
        <color_primaries>
            <enabled>false</enabled>
            <red_x>0.640</red_x>
            <red_y>0.330</red_y>
            <green_x>0.300</green_x>
            <green_y>0.600</green_y>
            <blue_x>0.150</blue_x>
            <blue_y>0.060</blue_y>
            <white_x>0.3127</white_x>
            <white_y>0.3290</white_y>
        </color_primaries>
        <color_space>
            <enabled>false</enabled>
            <gamma_correction>2.2</gamma_correction>
            <primary_color_space>sRGB</primary_color_space>
            <enable_matrix_transform>false</enable_matrix_transform>
        </color_space>
    </hdr_advanced>

    <auto_resolutions>
        <enabled>false</enabled>
        <source_priority>manual</source_priority>
        <edid_mode_filtering>
            <min_refresh_rate>24</min_refresh_rate>
            <max_refresh_rate>240</max_refresh_rate>
            <exclude_fractional_rates>false</exclude_fractional_rates>
            <min_resolution_width>640</min_resolution_width>
            <min_resolution_height>480</min_resolution_height>
            <max_resolution_width>7680</max_resolution_width>
            <max_resolution_height>4320</max_resolution_height>
        </edid_mode_filtering>
        <preferred_mode>
            <use_edid_preferred>false</use_edid_preferred>
            <fallback_width>2560</fallback_width>
            <fallback_height>1440</fallback_height>
            <fallback_refresh>120</fallback_refresh>
        </preferred_mode>
    </auto_resolutions>

    <color_advanced>
        <bit_depth_management>
            <auto_select_from_color_space>false</auto_select_from_color_space>
            <force_bit_depth>8</force_bit_depth>
            <fp16_surface_support>true</fp16_surface_support>
        </bit_depth_management>
        <color_format_extended>
            <sdr_white_level>80.0</sdr_white_level>
        </color_format_extended>
    </color_advanced>
</vdd_settings>
""";
    }

    public static void WriteVddConfigFile(
        string? gpuFriendlyName = null,
        (int W, int H, int Hz)? extraCustomMode = null,
        IEnumerable<(int W, int H, int Hz)>? additionalModes = null)
    {
        Directory.CreateDirectory(VddConfigDir);
        File.WriteAllText(VddConfigFile, BuildOptimized2k120VddXml(gpuFriendlyName, extraCustomMode, additionalModes), new UTF8Encoding(false));
    }

    private static readonly SemaphoreSlim AutoVddLock = new(1, 1);

    /// <summary>
    /// Automatically creates/enables the virtual display and matches the connected phone's exact aspect-ratio
    /// fullscreen resolutions (原画/高清/清晰/流畅) before streaming starts.
    /// </summary>
    public static async Task<(bool Active, bool FreshlyActivated, string DeviceName)> EnsurePhoneFullscreenVirtualDisplayAsync(
        string vddDriverDir,
        int targetW,
        int targetH,
        int targetHz,
        int phoneNativeW,
        int phoneNativeH,
        Action<string> log,
        CancellationToken ct = default)
    {
        await AutoVddLock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            static int Align8(int v, int minVal) => Math.Max(minVal, (v / 8) * 8);

            targetW = Align8(targetW, 640);
            targetH = Align8(targetH, 480);
            targetHz = Math.Clamp(targetHz, 30, 120);
            int baseW = phoneNativeW >= 640 ? Align8(phoneNativeW, 640) : targetW;
            int baseH = phoneNativeH >= 480 ? Align8(phoneNativeH, 480) : targetH;
            double aspect = (double)baseW / Math.Max(1, baseH);

            // Pre-build all 4 phone-ratio quality tier resolutions (align8 -> exact 2352x1080 / 3120x1440 match!)
            static (int W, int H) ScaleTier(int hCap, double asp)
            {
                int h = Align8(hCap, 480);
                int w = Align8((int)Math.Round(h * asp), 640);
                return (w, h);
            }
            var hd = ScaleTier(Math.Min(baseH, 1080), aspect);
            var clear = ScaleTier(Math.Min(baseH, 808), aspect);
            var smooth = ScaleTier(Math.Min(baseH, 600), aspect);
            var phoneModes = new List<(int W, int H, int Hz)>
            {
                (targetW, targetH, targetHz),
                (baseW, baseH, 120),
                (hd.W, hd.H, 60),
                (clear.W, clear.H, 60),
                (smooth.W, smooth.H, 60)
            };

            var status = InspectStatus();
            if (status.HasActiveMttVdd && !string.IsNullOrEmpty(status.ActiveVirtualDisplayName))
            {
                string dev = status.ActiveVirtualDisplayName;
                if (CheckSupportsMode(dev, targetW, targetH, Math.Min(60, targetHz)))
                {
                    bool applied = ApplyDisplayMode(dev, targetW, targetH, targetHz)
                                   || ApplyDisplayMode(dev, targetW, targetH, 60);
                    log($"[自动虚拟屏] 已瞬时匹配手机全屏分辨率 {targetW}×{targetH}@{targetHz}Hz ({dev}, applied={applied})");
                    return (true, false, dev);
                }

                // Active virtual display lacks this exact phone aspect-ratio mode: inject & reload cleanly when elevated
                if (SystemIntegrationService.IsRunningAsAdministrator())
                {
                    log($"[自动虚拟屏] 正在为新手机屏幕 ({baseW}×{baseH}) 注入满屏分辨率并刷新虚拟屏...");
                    string gpu = DetectPrimaryHardwareGpuName();
                    WriteVddConfigFile(gpu, (targetW, targetH, targetHz), phoneModes);
                    await Task.Run(() => RunElevatedSetup(vddDriverDir, log, (targetW, targetH, targetHz), phoneModes, fastEnableOnly: false), ct).ConfigureAwait(false);
                    var after = InspectStatus();
                    return (after.HasActiveMttVdd, true, after.ActiveVirtualDisplayName);
                }
                return (true, false, dev);
            }

            // MttVDD virtual display is NOT active yet — auto-create/enable & match phone fullscreen right now!
            if (SystemIntegrationService.IsRunningAsAdministrator() && Directory.Exists(vddDriverDir))
            {
                bool fastEnable = status.DriverNodeInstalled && status.DriverNodeDisabled;
                log($"[自动虚拟屏] 检测到手机接入 ({baseW}×{baseH})，正在自动{(fastEnable ? "快速唤醒" : "初始化并开启")}虚拟屏 {targetW}×{targetH}@{targetHz}Hz...");
                string gpu = DetectPrimaryHardwareGpuName();
                WriteVddConfigFile(gpu, (targetW, targetH, targetHz), phoneModes);
                await Task.Run(() => RunElevatedSetup(vddDriverDir, log, (targetW, targetH, targetHz), phoneModes, fastEnableOnly: fastEnable), ct).ConfigureAwait(false);
                var after = InspectStatus();
                if (after.HasActiveMttVdd)
                {
                    log($"[自动虚拟屏] 虚拟屏开启成功并已满屏匹配手机: {after.ActiveVirtualDisplayName} ({after.ActiveVirtualMode})");
                    return (true, true, after.ActiveVirtualDisplayName);
                }
            }
            return (false, false, "");
        }
        finally
        {
            AutoVddLock.Release();
        }
    }

    /// <summary>
    /// Cleanly disables ONLY MttVDD (Virtual Display Driver) when remote streaming disconnects,
    /// immediately restoring the PC to its native physical screen(s) with zero flicker or stray monitors.
    /// </summary>
    public static async Task<bool> DisableVirtualDisplaySilentAsync(Action<string> log, bool restoreInternal = false, CancellationToken ct = default)
    {
        await AutoVddLock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            var before = InspectStatus();
            if (!before.HasActiveMttVdd && before.DriverNodeDisabled && before.DriverProblemCode == CM_PROB_DISABLED)
            {
                return true; // Already cleanly disabled!
            }
            if (!SystemIntegrationService.IsRunningAsAdministrator())
            {
                log("[自动虚拟屏] 当前非管理员权限，跳过自动关闭虚拟屏");
                return false;
            }

            int rc = await Task.Run(() => RunElevatedDisable(log, restoreInternal), ct).ConfigureAwait(false);
            for (int i = 0; i < 10; i++)
            {
                var st = InspectStatus();
                if (!st.HasActiveMttVdd)
                {
                    log("[自动虚拟屏] 已自动关闭虚拟屏幕，本机已恢复原生实体显示器");
                    return true;
                }
                await Task.Delay(300, ct).ConfigureAwait(false);
            }
            return rc == 0;
        }
        finally
        {
            AutoVddLock.Release();
        }
    }

    public static int RunElevatedSetup(
        string vddDriverDir,
        Action<string> log,
        (int W, int H, int Hz)? customMode = null,
        IEnumerable<(int W, int H, int Hz)>? additionalModes = null,
        bool fastEnableOnly = false)
    {
        var fileLog = new StringBuilder();
        void LogBoth(string m)
        {
            string line = $"[{DateTime.Now:HH:mm:ss}] {m}";
            fileLog.AppendLine(line);
            log(line);
        }

        try
        {
            string gpu = DetectPrimaryHardwareGpuName();
            LogBoth($"检测到主硬件 GPU: {gpu}");
            LogBoth("正在写入 26.12.3 格式 2K 120Hz + 16对齐手机满屏配置 C:\\VirtualDisplayDriver\\vdd_settings.xml ...");
            WriteVddConfigFile(gpu, customMode, additionalModes);

            var cur = InspectStatus();
            string infPath = Path.Combine(vddDriverDir, "MttVDD.inf");
            if (!fastEnableOnly || !cur.DriverNodeInstalled)
            {
                if (File.Exists(infPath))
                {
                    LogBoth("正在注册 MttVDD 驱动到 Windows 驱动存储...");
                    RunProcess("pnputil.exe", $"/add-driver \"{infPath}\" /install", LogBoth);
                }

                cur = InspectStatus();
                if (!cur.DriverNodeInstalled && File.Exists(infPath))
                {
                    LogBoth("未检测到现有 Root\\MttVDD 节点，正在创建虚拟显示器硬件节点...");
                    CreateRootVddDeviceNode(infPath, LogBoth);
                    Thread.Sleep(1000);
                    cur = InspectStatus();
                }
            }

            var instIds = FindMttVddInstanceIds();
            if (instIds.Count == 0 && !string.IsNullOrWhiteSpace(cur.DriverInstanceId))
            {
                instIds.Add(cur.DriverInstanceId);
            }
            LogBoth($"发现 Virtual Display Driver 实例: {(instIds.Count > 0 ? string.Join(", ", instIds) : "无")}");

            foreach (string instId in instIds)
            {
                if (!fastEnableOnly)
                {
                    LogBoth($"正在通过 pnputil 重载并启用设备 {instId} ...");
                    RunProcess("pnputil.exe", $"/disable-device \"{instId}\"", LogBoth);
                    Thread.Sleep(700);
                }
                else
                {
                    LogBoth($"正在快速唤醒虚拟显示器设备 {instId} ...");
                }
                int enCode = RunProcess("pnputil.exe", $"/enable-device \"{instId}\"", LogBoth);
                if (enCode != 0)
                {
                    LogBoth($"pnputil /enable-device 返回 {enCode}，尝试 Enable-PnpDevice 备用启用...");
                    RunPowerShell($"Enable-PnpDevice -InstanceId '{instId}' -Confirm:$false", LogBoth);
                }
            }

            VirtualDisplayStatus after = InspectStatus();
            for (int i = 0; i < 12 && !after.HasActiveMttVdd; i++)
            {
                Thread.Sleep(350);
                after = InspectStatus();
                if (i == 3 && !after.HasActiveMttVdd && after.DriverNodeInstalled && !after.DriverNodeDisabled && after.DriverProblemCode == 0)
                {
                    LogBoth("虚拟显示器驱动已启动但尚未扩展到桌面，正在自动触发扩展输出...");
                    try { SetDisplayConfig(0, IntPtr.Zero, 0, IntPtr.Zero, SDC_APPLY | SDC_TOPOLOGY_EXTEND); } catch { }
                    RunProcess("DisplaySwitch.exe", "/extend", LogBoth);
                }
            }

            if (after.HasActiveMttVdd && !string.IsNullOrEmpty(after.ActiveVirtualDisplayName))
            {
                LogBoth($"成功激活虚拟显示器: {after.ActiveVirtualDisplayName} ({after.ActiveVirtualMode})");
                int targetW = customMode?.W ?? 2560;
                int targetH = customMode?.H ?? 1440;
                int targetHz = customMode?.Hz ?? 120;

                if (ApplyDisplayMode(after.ActiveVirtualDisplayName, targetW, targetH, targetHz))
                {
                    LogBoth($"已将虚拟显示器 {after.ActiveVirtualDisplayName} 设为 {targetW}x{targetH} @ {targetHz}Hz！");
                }
                else if (ApplyDisplayMode(after.ActiveVirtualDisplayName, targetW, targetH, 60))
                {
                    LogBoth($"已将虚拟显示器 {after.ActiveVirtualDisplayName} 设为 {targetW}x{targetH} @ 60Hz！");
                }
                else if (ApplyDisplayMode(after.ActiveVirtualDisplayName, 2560, 1440, 120))
                {
                    LogBoth($"已将虚拟显示器 {after.ActiveVirtualDisplayName} 设为 2560x1440 @ 120Hz！");
                }
                else if (ApplyDisplayMode(after.ActiveVirtualDisplayName, 2560, 1440, 60))
                {
                    LogBoth($"已将虚拟显示器 {after.ActiveVirtualDisplayName} 设为 2560x1440 @ 60Hz");
                }
                SaveSetupLog(fileLog.ToString());
                return 0;
            }

            LogBoth($"提示：虚拟显示器驱动状态 = {after.StatusSummary} (ProblemCode={after.DriverProblemCode})");
            SaveSetupLog(fileLog.ToString());
            return 0;
        }
        catch (Exception ex)
        {
            LogBoth($"虚拟显示器配置异常: {ex.Message}");
            SaveSetupLog(fileLog.ToString());
            return 1;
        }
    }

    public static int RunElevatedDisable(Action<string> log, bool restoreInternal = false)
    {
        var fileLog = new StringBuilder();
        void LogBoth(string m) { fileLog.AppendLine($"[{DateTime.Now:HH:mm:ss}] {m}"); log(m); }
        try
        {
            if (restoreInternal)
            {
                LogBoth("正在恢复本机单物理屏显示模式 (DisplaySwitch /internal)...");
                RunProcess("DisplaySwitch.exe", "/internal", LogBoth);
                Thread.Sleep(700);
            }
            var instIds = FindMttVddInstanceIds();
            foreach (string instId in instIds)
            {
                LogBoth($"正在通过 pnputil 禁用虚拟显示器 {instId} ...");
                int rc = RunProcess("pnputil.exe", $"/disable-device \"{instId}\"", LogBoth);
                if (rc != 0)
                {
                    RunPowerShell($"Disable-PnpDevice -InstanceId '{instId}' -Confirm:$false", LogBoth);
                }
            }
            SaveSetupLog(fileLog.ToString());
            return 0;
        }
        catch (Exception ex)
        {
            LogBoth($"禁用虚拟显示器失败: {ex.Message}");
            SaveSetupLog(fileLog.ToString());
            return 1;
        }
    }

    private static void SaveSetupLog(string text)
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(SetupLogPath)!);
            File.WriteAllText(SetupLogPath, text, new UTF8Encoding(false));
        }
        catch { }
    }

    public static string ReadLastSetupLog()
    {
        try { return File.Exists(SetupLogPath) ? File.ReadAllText(SetupLogPath, Encoding.UTF8) : ""; }
        catch { return ""; }
    }

    public static async Task<bool> LaunchElevatedActionAsync(string args, Action<string> log)
    {
        string? exe = Environment.ProcessPath;
        if (string.IsNullOrWhiteSpace(exe) || !File.Exists(exe))
        {
            throw new InvalidOperationException("无法定位当前可执行文件路径");
        }

        var psi = new ProcessStartInfo
        {
            FileName = exe,
            Arguments = args,
            Verb = "runas",
            UseShellExecute = true,
            WindowStyle = ProcessWindowStyle.Hidden
        };
        using var proc = Process.Start(psi);
        if (proc == null) return false;
        await proc.WaitForExitAsync();
        string setupLog = ReadLastSetupLog();
        if (!string.IsNullOrWhiteSpace(setupLog))
        {
            foreach (string line in setupLog.Split('\n', StringSplitOptions.RemoveEmptyEntries))
            {
                log("[VDD] " + line.Trim());
            }
        }
        log($"管理员虚拟显示器操作完成 (exit={proc.ExitCode})");
        return proc.ExitCode == 0;
    }

    /// <summary>
    /// Reads ONLY the active sunshine.log to find the live device_id GUID for targetDisplayName in the current run.
    /// </summary>
    public static string? TryFindCurrentRunSunshineDeviceId(string sunshineLogPath, string? targetDisplayName)
    {
        return File.Exists(sunshineLogPath) ? ParseSunshineDeviceIdFromSingleLog(sunshineLogPath, targetDisplayName) : null;
    }

    /// <summary>
    /// Searches sunshine.log (and rotated logs in confDir) for Sunshine's stable {device_id} GUID matching targetDisplayName.
    /// </summary>
    public static string? TryFindSunshineDeviceIdForDisplay(string sunshineConfDirOrLogPath, string? targetDisplayName)
    {
        var candidateFiles = new List<string>();
        if (Directory.Exists(sunshineConfDirOrLogPath))
        {
            foreach (string name in new[] { "sunshine.log", "sunshine.log.1", "sunshine.log.2", "sunshine.log.3" })
            {
                string p = Path.Combine(sunshineConfDirOrLogPath, name);
                if (File.Exists(p)) candidateFiles.Add(p);
            }
        }
        else if (File.Exists(sunshineConfDirOrLogPath))
        {
            candidateFiles.Add(sunshineConfDirOrLogPath);
        }

        foreach (string logPath in candidateFiles)
        {
            string? found = ParseSunshineDeviceIdFromSingleLog(logPath, targetDisplayName);
            if (!string.IsNullOrWhiteSpace(found)) return found;
        }
        return null;
    }

    private static string? ParseSunshineDeviceIdFromSingleLog(string sunshineLogPath, string? targetDisplayName)
    {
        try
        {
            using var fs = new FileStream(sunshineLogPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            using var sr = new StreamReader(fs, Encoding.UTF8);
            string content = sr.ReadToEnd();

            const string marker = "Currently available display devices:";
            int idx = content.LastIndexOf(marker, StringComparison.Ordinal);
            if (idx < 0) return null;
            int arrStart = content.IndexOf('[', idx);
            if (arrStart < 0) return null;

            int depth = 0;
            int arrEnd = -1;
            for (int i = arrStart; i < content.Length && i < arrStart + 20000; i++)
            {
                char ch = content[i];
                if (ch == '[') depth++;
                else if (ch == ']')
                {
                    depth--;
                    if (depth == 0) { arrEnd = i; break; }
                }
            }
            if (arrEnd <= arrStart) return null;

            string jsonArr = content.Substring(arrStart, arrEnd - arrStart + 1);
            using var doc = JsonDocument.Parse(jsonArr);
            string? fallbackVirtualGuid = null;
            foreach (var item in doc.RootElement.EnumerateArray())
            {
                string devId = item.TryGetProperty("device_id", out var dEl) ? (dEl.GetString() ?? "") : "";
                string dispName = item.TryGetProperty("display_name", out var nEl) ? (nEl.GetString() ?? "") : "";
                string friendly = item.TryGetProperty("friendly_name", out var fEl) ? (fEl.GetString() ?? "") : "";
                string mfg = "";
                if (item.TryGetProperty("edid", out var edidEl) && edidEl.ValueKind == JsonValueKind.Object)
                {
                    mfg = edidEl.TryGetProperty("manufacturer_id", out var mEl) ? (mEl.GetString() ?? "") : "";
                }

                if (string.IsNullOrWhiteSpace(devId)) continue;

                if (!string.IsNullOrWhiteSpace(targetDisplayName)
                    && string.Equals(dispName, targetDisplayName, StringComparison.OrdinalIgnoreCase))
                {
                    return devId;
                }

                if (IsVirtualMonitorId(mfg, friendly))
                {
                    fallbackVirtualGuid = devId;
                }
            }
            return fallbackVirtualGuid;
        }
        catch
        {
            return null;
        }
    }

    private static List<string> FindMttVddInstanceIds()
    {
        var ids = new List<string>();
        Guid classGuid = GuidDevClassDisplay;
        IntPtr devInfoSet = SetupDiGetClassDevsW(ref classGuid, null, IntPtr.Zero, DIGCF_PRESENT);
        if (devInfoSet == IntPtr.Zero || devInfoSet == new IntPtr(-1)) return ids;

        try
        {
            uint idx = 0;
            var devInfo = new SP_DEVINFO_DATA { cbSize = Marshal.SizeOf<SP_DEVINFO_DATA>() };
            while (SetupDiEnumDeviceInfo(devInfoSet, idx++, ref devInfo))
            {
                string friendly = GetDevicePropertyString(devInfoSet, ref devInfo, SPDRP_DEVICEDESC);
                string hwId = GetDevicePropertyString(devInfoSet, ref devInfo, SPDRP_HARDWAREID);
                if (friendly.Contains("Virtual Display Driver", StringComparison.OrdinalIgnoreCase)
                    || hwId.Contains("MttVDD", StringComparison.OrdinalIgnoreCase))
                {
                    var idBuf = new StringBuilder(256);
                    if (CM_Get_Device_IDW(devInfo.DevInst, idBuf, idBuf.Capacity, 0) == 0)
                    {
                        string id = idBuf.ToString();
                        if (!string.IsNullOrWhiteSpace(id) && !ids.Contains(id, StringComparer.OrdinalIgnoreCase))
                        {
                            ids.Add(id);
                        }
                    }
                }
            }
        }
        finally
        {
            SetupDiDestroyDeviceInfoList(devInfoSet);
        }
        return ids;
    }

    private static bool CreateRootVddDeviceNode(string infPath, Action<string> log)
    {
        Guid classGuid = GuidDevClassDisplay;
        IntPtr devInfoSet = SetupDiCreateDeviceInfoList(ref classGuid, IntPtr.Zero);
        if (devInfoSet == IntPtr.Zero || devInfoSet == new IntPtr(-1))
        {
            log($"SetupDiCreateDeviceInfoList failed: {Marshal.GetLastWin32Error()}");
            return false;
        }

        try
        {
            var devInfoData = new SP_DEVINFO_DATA { cbSize = Marshal.SizeOf<SP_DEVINFO_DATA>() };
            if (!SetupDiCreateDeviceInfoW(devInfoSet, "Display", ref classGuid, "Virtual Display Driver", IntPtr.Zero, DICD_GENERATE_ID, ref devInfoData))
            {
                log($"SetupDiCreateDeviceInfoW failed: {Marshal.GetLastWin32Error()}");
                return false;
            }

            byte[] hwIdBytes = Encoding.Unicode.GetBytes(VddHardwareId + "\0\0");
            if (!SetupDiSetDeviceRegistryPropertyW(devInfoSet, ref devInfoData, SPDRP_HARDWAREID, hwIdBytes, hwIdBytes.Length))
            {
                log($"SetupDiSetDeviceRegistryPropertyW failed: {Marshal.GetLastWin32Error()}");
                return false;
            }

            if (!SetupDiCallClassInstaller(DIF_REGISTERDEVICE, devInfoSet, ref devInfoData))
            {
                log($"SetupDiCallClassInstaller(DIF_REGISTERDEVICE) failed: {Marshal.GetLastWin32Error()}");
                return false;
            }

            bool ok = UpdateDriverForPlugAndPlayDevicesW(IntPtr.Zero, VddHardwareId, infPath, INSTALLFLAG_FORCE, out bool reboot);
            if (!ok) log($"UpdateDriverForPlugAndPlayDevicesW returned false (err={Marshal.GetLastWin32Error()})");
            if (reboot) log("Windows 提示重启后完全生效");
            return ok;
        }
        finally
        {
            SetupDiDestroyDeviceInfoList(devInfoSet);
        }
    }

    private static void InspectPnpDisplayNodes(VirtualDisplayStatus status)
    {
        Guid classGuid = GuidDevClassDisplay;
        IntPtr devInfoSet = SetupDiGetClassDevsW(ref classGuid, null, IntPtr.Zero, DIGCF_PRESENT);
        if (devInfoSet == IntPtr.Zero || devInfoSet == new IntPtr(-1)) return;

        try
        {
            uint idx = 0;
            var devInfo = new SP_DEVINFO_DATA { cbSize = Marshal.SizeOf<SP_DEVINFO_DATA>() };
            while (SetupDiEnumDeviceInfo(devInfoSet, idx++, ref devInfo))
            {
                string friendly = GetDevicePropertyString(devInfoSet, ref devInfo, SPDRP_DEVICEDESC);
                string hwId = GetDevicePropertyString(devInfoSet, ref devInfo, SPDRP_HARDWAREID);

                bool isMtt = friendly.Contains("Virtual Display Driver", StringComparison.OrdinalIgnoreCase)
                             || hwId.Contains("MttVDD", StringComparison.OrdinalIgnoreCase);
                if (!isMtt) continue;

                status.DriverNodeInstalled = true;
                var idBuf = new StringBuilder(256);
                if (CM_Get_Device_IDW(devInfo.DevInst, idBuf, idBuf.Capacity, 0) == 0)
                {
                    status.DriverInstanceId = idBuf.ToString();
                }

                if (CM_Get_DevNode_Status(out uint devStatus, out uint problemNum, devInfo.DevInst, 0) == 0)
                {
                    status.DriverProblemCode = (devStatus & DN_HAS_PROBLEM) != 0 ? problemNum : 0;
                    status.DriverNodeDisabled = status.DriverProblemCode == CM_PROB_DISABLED;
                }
                break;
            }
        }
        finally
        {
            SetupDiDestroyDeviceInfoList(devInfoSet);
        }
    }

    private static string GetDevicePropertyString(IntPtr devInfoSet, ref SP_DEVINFO_DATA devInfo, uint prop)
    {
        byte[] buf = new byte[512];
        if (SetupDiGetDeviceRegistryPropertyW(devInfoSet, ref devInfo, prop, out _, buf, buf.Length, out int reqSize) && reqSize > 2)
        {
            return Encoding.Unicode.GetString(buf, 0, Math.Min(reqSize, buf.Length)).TrimEnd('\0').Replace('\0', ' ');
        }
        return "";
    }

    private static int RunProcess(string file, string args, Action<string> log)
    {
        try
        {
            using var p = Process.Start(new ProcessStartInfo
            {
                FileName = file,
                Arguments = args,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            });
            if (p == null) return -1;
            string o = p.StandardOutput.ReadToEnd();
            string err = p.StandardError.ReadToEnd();
            p.WaitForExit(15000);
            if (!string.IsNullOrWhiteSpace(o)) log(o.Trim());
            if (!string.IsNullOrWhiteSpace(err)) log(err.Trim());
            return p.ExitCode;
        }
        catch (Exception ex)
        {
            log($"{file} 执行异常: {ex.Message}");
            return -1;
        }
    }

    private static void RunPowerShell(string script, Action<string> log)
    {
        string encoded = Convert.ToBase64String(Encoding.Unicode.GetBytes(script));
        RunProcess("powershell.exe", $"-NoProfile -ExecutionPolicy Bypass -EncodedCommand {encoded}", log);
    }

    #region Win32 Display & SetupAPI P/Invoke

    private const int ENUM_CURRENT_SETTINGS = -1;
    private const int DISPLAY_DEVICE_ATTACHED_TO_DESKTOP = 0x1;
    private const int DISPLAY_DEVICE_PRIMARY_DEVICE = 0x4;
    private const int DISPLAY_DEVICE_MIRRORING_DRIVER = 0x8;
    private const int DM_PELSWIDTH = 0x00080000;
    private const int DM_PELSHEIGHT = 0x00100000;
    private const int DM_DISPLAYFREQUENCY = 0x00400000;
    private const int CDS_UPDATEREGISTRY = 0x01;
    private const int DISP_CHANGE_SUCCESSFUL = 0;
    private const uint SDC_TOPOLOGY_EXTEND = 0x00000004;
    private const uint SDC_APPLY = 0x00000080;

    private const uint DIGCF_PRESENT = 0x02;
    private const uint DICD_GENERATE_ID = 0x01;
    private const uint SPDRP_DEVICEDESC = 0x00;
    private const uint SPDRP_HARDWAREID = 0x01;
    private const uint DIF_REGISTERDEVICE = 0x19;
    private const uint INSTALLFLAG_FORCE = 0x01;
    private const uint DN_HAS_PROBLEM = 0x00000400;
    private const uint CM_PROB_DISABLED = 22;

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct DISPLAY_DEVICEW
    {
        public int cb;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
        public string DeviceName;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)]
        public string DeviceString;
        public int StateFlags;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)]
        public string DeviceID;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)]
        public string DeviceKey;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct DEVMODEW
    {
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
        public string dmDeviceName;
        public short dmSpecVersion;
        public short dmDriverVersion;
        public short dmSize;
        public short dmDriverExtra;
        public int dmFields;
        public int dmPositionX;
        public int dmPositionY;
        public int dmDisplayOrientation;
        public int dmDisplayFixedOutput;
        public short dmColor;
        public short dmDuplex;
        public short dmYResolution;
        public short dmTTOption;
        public short dmCollate;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
        public string dmFormName;
        public short dmLogPixels;
        public int dmBitsPerPel;
        public int dmPelsWidth;
        public int dmPelsHeight;
        public int dmDisplayFlags;
        public int dmDisplayFrequency;
        public int dmICMMethod;
        public int dmICMIntent;
        public int dmMediaType;
        public int dmDitherType;
        public int dmReserved1;
        public int dmReserved2;
        public int dmPanningWidth;
        public int dmPanningHeight;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct SP_DEVINFO_DATA
    {
        public int cbSize;
        public Guid ClassGuid;
        public uint DevInst;
        public IntPtr Reserved;
    }

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool EnumDisplayDevicesW(string? lpDevice, uint iDevNum, ref DISPLAY_DEVICEW lpDisplayDevice, uint dwFlags);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool EnumDisplaySettingsW(string lpszDeviceName, int iModeNum, ref DEVMODEW lpDevMode);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern int ChangeDisplaySettingsExW(string lpszDeviceName, ref DEVMODEW lpDevMode, IntPtr hwnd, int dwflags, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern int SetDisplayConfig(uint numPathArrayElements, IntPtr pathArray, uint numModeInfoArrayElements, IntPtr modeInfoArray, uint flags);

    [DllImport("setupapi.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr SetupDiGetClassDevsW(ref Guid classGuid, string? enumerator, IntPtr hwndParent, uint flags);

    [DllImport("setupapi.dll", SetLastError = true)]
    private static extern bool SetupDiEnumDeviceInfo(IntPtr deviceInfoSet, uint memberIndex, ref SP_DEVINFO_DATA deviceInfoData);

    [DllImport("setupapi.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool SetupDiGetDeviceRegistryPropertyW(IntPtr deviceInfoSet, ref SP_DEVINFO_DATA deviceInfoData, uint property, out uint propertyRegDataType, byte[] propertyBuffer, int propertyBufferSize, out int requiredSize);

    [DllImport("setupapi.dll", SetLastError = true)]
    private static extern IntPtr SetupDiCreateDeviceInfoList(ref Guid classGuid, IntPtr hwndParent);

    [DllImport("setupapi.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool SetupDiCreateDeviceInfoW(IntPtr deviceInfoSet, string deviceName, ref Guid classGuid, string? deviceDescription, IntPtr hwndParent, uint creationFlags, ref SP_DEVINFO_DATA deviceInfoData);

    [DllImport("setupapi.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool SetupDiSetDeviceRegistryPropertyW(IntPtr deviceInfoSet, ref SP_DEVINFO_DATA deviceInfoData, uint property, byte[] propertyBuffer, int propertyBufferSize);

    [DllImport("setupapi.dll", SetLastError = true)]
    private static extern bool SetupDiCallClassInstaller(uint installFunction, IntPtr deviceInfoSet, ref SP_DEVINFO_DATA deviceInfoData);

    [DllImport("setupapi.dll", SetLastError = true)]
    private static extern bool SetupDiDestroyDeviceInfoList(IntPtr deviceInfoSet);

    [DllImport("newdev.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool UpdateDriverForPlugAndPlayDevicesW(IntPtr hwndParent, string hardwareId, string fullInfPath, uint installFlags, out bool bRebootRequired);

    [DllImport("cfgmgr32.dll", CharSet = CharSet.Unicode)]
    private static extern uint CM_Get_DevNode_Status(out uint pulStatus, out uint pulProblemNumber, uint dnDevInst, uint ulFlags);

    [DllImport("cfgmgr32.dll", CharSet = CharSet.Unicode)]
    private static extern uint CM_Get_Device_IDW(uint dnDevInst, StringBuilder buffer, int bufferLen, uint ulFlags);

    #endregion
}
