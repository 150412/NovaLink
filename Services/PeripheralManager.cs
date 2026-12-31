using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using Microsoft.Win32;
using NAudio.CoreAudioApi;

namespace MoonShineLink.Services;

public enum PeripheralCategory
{
    Mouse,
    Keyboard,
    Gamepad,
    Digitizer,
    AudioOutput
}

public sealed class PeripheralDeviceInfo
{
    public string Id { get; init; } = "";
    public PeripheralCategory Category { get; init; }
    public string Name { get; init; } = "";
    public string Vendor { get; init; } = "";
    public string VidPid { get; init; } = "";
    public string Detail { get; init; } = "";
    public bool IsExternal { get; init; } = true;
    public int XInputSlot { get; init; } = -1;
    public string AudioDeviceId { get; init; } = "";

    public string CategoryIcon => Category switch
    {
        PeripheralCategory.Mouse => "🖱",
        PeripheralCategory.Keyboard => "⌨",
        PeripheralCategory.Gamepad => "🎮",
        PeripheralCategory.Digitizer => "✏",
        PeripheralCategory.AudioOutput => "🎧",
        _ => "🔌"
    };

    public string CategoryLabel => Category switch
    {
        PeripheralCategory.Mouse => "鼠标",
        PeripheralCategory.Keyboard => "键盘",
        PeripheralCategory.Gamepad => "手柄/摇杆",
        PeripheralCategory.Digitizer => "数位板/手写笔",
        PeripheralCategory.AudioOutput => "音频输出",
        _ => "外设"
    };

    public string PassTag => Category switch
    {
        PeripheralCategory.Mouse => "Raw Input",
        PeripheralCategory.Keyboard => "扫描码透传",
        PeripheralCategory.Gamepad => XInputSlot >= 0 ? $"XInput #{XInputSlot + 1}" : "HID 识别",
        PeripheralCategory.Digitizer => "压感/笔控",
        PeripheralCategory.AudioOutput => "48kHz WASAPI",
        _ => "已就绪"
    };
}

/// <summary>
/// Real-time Windows Hardware Peripheral Auto-Detection &amp; Hot-Plug Service:
/// - Enumerates connected USB / Bluetooth / 2.4G mice, keyboards, gamepads (XInput + HID),
///   drawing tablets / digitizers, and WASAPI audio output devices.
/// - Resolves real human-readable device names from Windows Setup/Enum Registry + known hardware Vendor IDs.
/// - Registers Win32 Raw Input RIDEV_DEVNOTIFY so plugging/unplugging ANY external mouse, keyboard,
///   or controller triggers instant hot-plug detection without polling.
/// </summary>
public static class PeripheralManager
{
    public const int WM_INPUT_DEVICE_CHANGE = 0x00FE;
    public const int WM_INPUT = 0x00FF;
    public const int WM_DEVICECHANGE = 0x0219;
    public const int DBT_DEVNODES_CHANGED = 0x0007;

    private const uint RIM_TYPEMOUSE = 0;
    private const uint RIM_TYPEKEYBOARD = 1;
    private const uint RIM_TYPEHID = 2;

    private const uint RIDI_DEVICENAME = 0x20000007;
    private const uint RIDI_DEVICEINFO = 0x2000000B;

    private const uint RIDEV_DEVNOTIFY = 0x00002000;
    private const uint RIDEV_INPUTSINK = 0x00000100;
    private const uint RID_INPUT = 0x10000003;

    [StructLayout(LayoutKind.Sequential)]
    private struct RAWINPUTDEVICELIST
    {
        public IntPtr hDevice;
        public uint dwType;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct RAWINPUTDEVICE
    {
        public ushort usUsagePage;
        public ushort usUsage;
        public uint dwFlags;
        public IntPtr hwndTarget;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct RID_DEVICE_INFO_MOUSE
    {
        public uint dwId;
        public uint dwNumberOfButtons;
        public uint dwSampleRate;
        public uint fHasHorizontalWheel;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct RID_DEVICE_INFO_KEYBOARD
    {
        public uint dwType;
        public uint dwSubType;
        public uint dwKeyboardMode;
        public uint dwNumberOfFunctionKeys;
        public uint dwNumberOfIndicators;
        public uint dwNumberOfKeysTotal;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct RID_DEVICE_INFO_HID
    {
        public uint dwVendorId;
        public uint dwProductId;
        public uint dwVersionNumber;
        public ushort usUsagePage;
        public ushort usUsage;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct RID_DEVICE_INFO
    {
        [FieldOffset(0)] public uint cbSize;
        [FieldOffset(4)] public uint dwType;
        [FieldOffset(8)] public RID_DEVICE_INFO_MOUSE mouse;
        [FieldOffset(8)] public RID_DEVICE_INFO_KEYBOARD keyboard;
        [FieldOffset(8)] public RID_DEVICE_INFO_HID hid;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct RAWINPUTHEADER
    {
        public uint dwType;
        public uint dwSize;
        public IntPtr hDevice;
        public IntPtr wParam;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct XINPUT_GAMEPAD
    {
        public ushort wButtons;
        public byte bLeftTrigger;
        public byte bRightTrigger;
        public short sThumbLX;
        public short sThumbLY;
        public short sThumbRX;
        public short sThumbRY;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct XINPUT_STATE
    {
        public uint dwPacketNumber;
        public XINPUT_GAMEPAD Gamepad;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint GetRawInputDeviceList(
        [Out] RAWINPUTDEVICELIST[]? pRawInputDeviceList,
        ref uint puiNumDevices,
        uint cbSize);

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern uint GetRawInputDeviceInfo(
        IntPtr hDevice,
        uint uiCommand,
        IntPtr pData,
        ref uint pcbSize);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool RegisterRawInputDevices(
        [In] RAWINPUTDEVICE[] pRawInputDevices,
        uint uiNumDevices,
        uint cbSize);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint GetRawInputData(
        IntPtr hRawInput,
        uint uiCommand,
        [Out] byte[]? pData,
        ref uint pcbSize,
        uint cbSizeHeader);

    [DllImport("xinput1_4.dll", EntryPoint = "XInputGetState")]
    private static extern uint XInputGetState14(uint dwUserIndex, out XINPUT_STATE pState);

    private static readonly Regex VidPidRegex = new(@"VID_([0-9A-Fa-f]{4})&PID_([0-9A-Fa-f]{4})", RegexOptions.Compiled);

    private static readonly Dictionary<string, string> KnownVendors = new(StringComparer.OrdinalIgnoreCase)
    {
        ["046D"] = "Logitech",
        ["1532"] = "Razer",
        ["1038"] = "SteelSeries",
        ["1B1C"] = "Corsair",
        ["045E"] = "Microsoft",
        ["05AC"] = "Apple",
        ["054C"] = "Sony",
        ["057E"] = "Nintendo",
        ["056A"] = "Wacom",
        ["256C"] = "Huion",
        ["28BD"] = "XP-Pen",
        ["0B05"] = "ASUS ROG",
        ["0951"] = "HyperX",
        ["03F0"] = "HP / HyperX",
        ["17EF"] = "Lenovo",
        ["413C"] = "Dell",
        ["3434"] = "Keychron",
        ["24AE"] = "Rapoo 雷柏",
        ["260D"] = "Dareu 达尔优",
        ["3554"] = "VGN / ATK",
        ["046A"] = "Cherry",
        ["0853"] = "Topre / HHKB",
        ["2DC8"] = "8BitDo 八位堂",
        ["20BC"] = "Beitong 北通",
        ["04B4"] = "Flydigi / Cypress",
        ["1EA7"] = "SHARKOON / 2.4G",
        ["258A"] = "SINO WEALTH",
        ["320F"] = "Wooting / NuPhy",
        ["31E3"] = "Wooting",
        ["04F3"] = "ELAN",
        ["06CB"] = "Synaptics",
        ["1462"] = "MSI",
        ["1044"] = "Gigabyte",
        ["25A7"] = "Areson / 2.4G",
        ["0C45"] = "Microdia",
        ["1A2C"] = "China Resource / 机械键盘",
        ["2EA8"] = "ROG / 2.4G",
        ["373B"] = "Finalmouse / 电竞外设"
    };

    /// <summary>
    /// Registers a window handle to receive instant USB/Bluetooth hot-plug notifications (WM_INPUT_DEVICE_CHANGE)
    /// and optionally high-precision raw mouse input (WM_INPUT).
    /// </summary>
    public static bool RegisterForHotPlugAndRawMouse(IntPtr hwnd, bool captureRawMouse)
    {
        if (hwnd == IntPtr.Zero) return false;
        try
        {
            uint mouseFlags = RIDEV_DEVNOTIFY; // When captureRawMouse is true, WM_INPUT delivers while window focused
            _ = captureRawMouse;
            var devices = new[]
            {
                new RAWINPUTDEVICE { usUsagePage = 0x01, usUsage = 0x02, dwFlags = mouseFlags, hwndTarget = hwnd },       // Mouse
                new RAWINPUTDEVICE { usUsagePage = 0x01, usUsage = 0x06, dwFlags = RIDEV_DEVNOTIFY, hwndTarget = hwnd },  // Keyboard
                new RAWINPUTDEVICE { usUsagePage = 0x01, usUsage = 0x04, dwFlags = RIDEV_DEVNOTIFY, hwndTarget = hwnd },  // Joystick
                new RAWINPUTDEVICE { usUsagePage = 0x01, usUsage = 0x05, dwFlags = RIDEV_DEVNOTIFY, hwndTarget = hwnd },  // Gamepad
                new RAWINPUTDEVICE { usUsagePage = 0x0D, usUsage = 0x02, dwFlags = RIDEV_DEVNOTIFY, hwndTarget = hwnd }   // Pen / Digitizer
            };
            return RegisterRawInputDevices(devices, (uint)devices.Length, (uint)Marshal.SizeOf<RAWINPUTDEVICE>());
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// Extracts raw relative mouse deltas (lLastX, lLastY) directly from a Win32 WM_INPUT message,
    /// completely bypassing Windows pointer acceleration and DPI scaling for 1:1 gaming mouse tracking.
    /// </summary>
    public static bool TryExtractRawMouseDelta(IntPtr lParam, out int dx, out int dy)
    {
        dx = 0; dy = 0;
        try
        {
            uint hdrSize = (uint)Marshal.SizeOf<RAWINPUTHEADER>();
            uint size = 0;
            if (GetRawInputData(lParam, RID_INPUT, null, ref size, hdrSize) != 0 || size < hdrSize + 20 || size > 256)
                return false;

            byte[] buf = new byte[size];
            if (GetRawInputData(lParam, RID_INPUT, buf, ref size, hdrSize) != size)
                return false;

            uint dwType = BitConverter.ToUInt32(buf, 0);
            if (dwType != RIM_TYPEMOUSE) return false;

            int mOff = (int)hdrSize;
            ushort usFlags = BitConverter.ToUInt16(buf, mOff);
            // Only accept relative mouse packets (bit 0 == 0 -> MOUSE_MOVE_RELATIVE)
            if ((usFlags & 0x01) != 0) return false;

            dx = BitConverter.ToInt32(buf, mOff + 12);
            dy = BitConverter.ToInt32(buf, mOff + 16);
            return dx != 0 || dy != 0;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// Safely reads live XInput gamepad state for slots 0..3 (returns false if slot disconnected or DLL unavailable).
    /// </summary>
    public static bool TryGetXInputState(uint slot, out XINPUT_STATE state)
    {
        state = default;
        try
        {
            return XInputGetState14(slot, out state) == 0;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// Enumerates all currently connected mice, keyboards, gamepads (XInput + HID),
    /// drawing tablets / digitizers, and active WASAPI audio playback devices.
    /// </summary>
    public static List<PeripheralDeviceInfo> EnumerateAllPeripherals(bool includeAudio = true)
    {
        var results = new List<PeripheralDeviceInfo>();
        var dedupKeys = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        // 1. Enumerate Raw Input Hardware Devices (Mice, Keyboards, HID Gamepads, Digitizers)
        try
        {
            uint count = 0;
            uint itemSize = (uint)Marshal.SizeOf<RAWINPUTDEVICELIST>();
            if (GetRawInputDeviceList(null, ref count, itemSize) == 0 && count > 0 && count < 512)
            {
                var list = new RAWINPUTDEVICELIST[count];
                if (GetRawInputDeviceList(list, ref count, itemSize) != uint.MaxValue)
                {
                    foreach (var dev in list)
                    {
                        string path = GetDevicePath(dev.hDevice);
                        if (string.IsNullOrWhiteSpace(path)) continue;

                        // Filter out virtual RDP / Terminal Server / Root pseudo-devices
                        string upperPath = path.ToUpperInvariant();
                        if (upperPath.Contains("RDP_MOU") || upperPath.Contains("RDP_KBD")
                            || upperPath.Contains("ROOT#RDP") || upperPath.Contains("VID_0000&PID_0000"))
                            continue;

                        if (!TryGetDeviceInfo(dev.hDevice, out var info)) continue;

                        var (vid, pid, vendor) = ParseVidPidVendor(path);
                        string vidPid = (!string.IsNullOrEmpty(vid) && !string.IsNullOrEmpty(pid)) ? $"{vid}:{pid}" : "";
                        string regName = ResolveFriendlyNameFromRegistry(path);
                        bool isBluetooth = upperPath.Contains("BTHLE") || upperPath.Contains("BTHENUM") || upperPath.Contains("{00001812");
                        bool isPs2 = upperPath.Contains("ACPI#");

                        if (dev.dwType == RIM_TYPEMOUSE)
                        {
                            uint btns = info.mouse.dwNumberOfButtons;
                            bool hasHWheel = info.mouse.fHasHorizontalWheel != 0;
                            string displayName = BuildReadableName(regName, vendor, "鼠标", isBluetooth, isPs2);
                            string key = $"M|{vidPid}|{displayName}";
                            if (!dedupKeys.Add(key)) continue;

                            var parts = new List<string>();
                            if (btns > 0) parts.Add($"{btns}键");
                            if (btns >= 5) parts.Add("含侧键");
                            if (hasHWheel) parts.Add("水平滚轮");
                            if (isBluetooth) parts.Add("蓝牙");
                            else if (!isPs2) parts.Add("USB/无线");
                            if (!string.IsNullOrEmpty(vidPid)) parts.Add(vidPid);

                            results.Add(new PeripheralDeviceInfo
                            {
                                Id = path,
                                Category = PeripheralCategory.Mouse,
                                Name = displayName,
                                Vendor = vendor,
                                VidPid = vidPid,
                                Detail = string.Join(" · ", parts),
                                IsExternal = !isPs2
                            });
                        }
                        else if (dev.dwType == RIM_TYPEKEYBOARD)
                        {
                            uint totalKeys = info.keyboard.dwNumberOfKeysTotal;
                            string displayName = BuildReadableName(regName, vendor, "键盘", isBluetooth, isPs2);
                            string key = $"K|{vidPid}|{displayName}";
                            if (!dedupKeys.Add(key)) continue;

                            var parts = new List<string>();
                            if (totalKeys > 0) parts.Add($"{totalKeys}键");
                            if (isBluetooth) parts.Add("蓝牙");
                            else if (isPs2) parts.Add("内置键盘");
                            else parts.Add("USB/无线");
                            if (!string.IsNullOrEmpty(vidPid)) parts.Add(vidPid);

                            results.Add(new PeripheralDeviceInfo
                            {
                                Id = path,
                                Category = PeripheralCategory.Keyboard,
                                Name = displayName,
                                Vendor = vendor,
                                VidPid = vidPid,
                                Detail = string.Join(" · ", parts),
                                IsExternal = !isPs2
                            });
                        }
                        else if (dev.dwType == RIM_TYPEHID)
                        {
                            ushort up = info.hid.usUsagePage;
                            ushort u = info.hid.usUsage;
                            bool isGamepad = up == 0x01 && (u == 0x04 || u == 0x05);
                            bool isDigitizer = up == 0x0D && (u == 0x01 || u == 0x02);
                            if (!isGamepad && !isDigitizer) continue;

                            var cat = isGamepad ? PeripheralCategory.Gamepad : PeripheralCategory.Digitizer;
                            string fallback = isGamepad ? "游戏手柄" : "数位板/触控笔";
                            string displayName = BuildReadableName(regName, vendor, fallback, isBluetooth, isPs2);
                            string key = $"{cat}|{vidPid}|{displayName}";
                            if (!dedupKeys.Add(key)) continue;

                            var parts = new List<string>();
                            parts.Add(isBluetooth ? "蓝牙" : "USB/HID");
                            if (!string.IsNullOrEmpty(vidPid)) parts.Add(vidPid);

                            results.Add(new PeripheralDeviceInfo
                            {
                                Id = path,
                                Category = cat,
                                Name = displayName,
                                Vendor = vendor,
                                VidPid = vidPid,
                                Detail = string.Join(" · ", parts),
                                IsExternal = true
                            });
                        }
                    }
                }
            }
        }
        catch { }

        // 2. Active XInput Controllers (Slots 0..3)
        for (uint slot = 0; slot < 4; slot++)
        {
            if (TryGetXInputState(slot, out _))
            {
                results.Add(new PeripheralDeviceInfo
                {
                    Id = $"xinput_{slot}",
                    Category = PeripheralCategory.Gamepad,
                    Name = $"XInput 游戏手柄 (通道 {slot + 1})",
                    Vendor = "XInput",
                    Detail = "即插即用 · 支持手柄转键鼠控远端",
                    IsExternal = true,
                    XInputSlot = (int)slot
                });
            }
        }

        // 3. Active Audio Output Devices (USB Headsets / DACs / Speakers)
        if (includeAudio)
        {
            try
            {
                using var enumerator = new MMDeviceEnumerator();
                string defaultId = "";
                try
                {
                    using var def = enumerator.GetDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia);
                    defaultId = def.ID;
                }
                catch { }

                foreach (var dev in enumerator.EnumerateAudioEndPoints(DataFlow.Render, DeviceState.Active))
                {
                    using (dev)
                    {
                        bool isDef = string.Equals(dev.ID, defaultId, StringComparison.OrdinalIgnoreCase);
                        results.Add(new PeripheralDeviceInfo
                        {
                            Id = $"audio_{dev.ID}",
                            Category = PeripheralCategory.AudioOutput,
                            Name = dev.FriendlyName,
                            Vendor = "WASAPI",
                            Detail = isDef ? "系统默认输出设备" : "外接音频输出设备",
                            IsExternal = true,
                            AudioDeviceId = dev.ID
                        });
                    }
                }
            }
            catch { }
        }

        // Sort: Mice -> Keyboards -> Gamepads -> Digitizers -> Audio (external devices first within each category)
        return results
            .OrderBy(d => (int)d.Category)
            .ThenByDescending(d => d.IsExternal)
            .ThenBy(d => d.Name, StringComparer.OrdinalIgnoreCase)
            .ToList();
    }

    private static string GetDevicePath(IntPtr hDevice)
    {
        uint charCount = 0;
        if (GetRawInputDeviceInfo(hDevice, RIDI_DEVICENAME, IntPtr.Zero, ref charCount) != 0 || charCount == 0 || charCount > 1024)
            return "";
        IntPtr ptr = Marshal.AllocHGlobal((int)(charCount * 2 + 4));
        try
        {
            if (GetRawInputDeviceInfo(hDevice, RIDI_DEVICENAME, ptr, ref charCount) == uint.MaxValue)
                return "";
            return Marshal.PtrToStringUni(ptr) ?? "";
        }
        finally
        {
            Marshal.FreeHGlobal(ptr);
        }
    }

    private static bool TryGetDeviceInfo(IntPtr hDevice, out RID_DEVICE_INFO info)
    {
        info = new RID_DEVICE_INFO { cbSize = (uint)Marshal.SizeOf<RID_DEVICE_INFO>() };
        uint size = info.cbSize;
        IntPtr ptr = Marshal.AllocHGlobal((int)size);
        try
        {
            Marshal.StructureToPtr(info, ptr, false);
            if (GetRawInputDeviceInfo(hDevice, RIDI_DEVICEINFO, ptr, ref size) == uint.MaxValue)
                return false;
            info = Marshal.PtrToStructure<RID_DEVICE_INFO>(ptr);
            return true;
        }
        finally
        {
            Marshal.FreeHGlobal(ptr);
        }
    }

    private static (string Vid, string Pid, string Vendor) ParseVidPidVendor(string path)
    {
        var m = VidPidRegex.Match(path);
        if (!m.Success) return ("", "", "");
        string vid = m.Groups[1].Value.ToUpperInvariant();
        string pid = m.Groups[2].Value.ToUpperInvariant();
        string vendor = KnownVendors.TryGetValue(vid, out var v) ? v : "";
        return (vid, pid, vendor);
    }

    private static string ResolveFriendlyNameFromRegistry(string rawDevicePath)
    {
        try
        {
            // Raw Input path format: \\?\HID#VID_046D&PID_C547&MI_00#7&1234&0&0000#{guid}
            string cleaned = rawDevicePath;
            if (cleaned.StartsWith(@"\\?\", StringComparison.Ordinal)) cleaned = cleaned[4..];
            int guidIdx = cleaned.LastIndexOf("#{", StringComparison.Ordinal);
            if (guidIdx > 0) cleaned = cleaned[..guidIdx];
            string[] segs = cleaned.Split('#');
            if (segs.Length < 3) return "";

            string subKey = $@"SYSTEM\CurrentControlSet\Enum\{segs[0]}\{segs[1]}\{segs[2]}";
            using var key = Registry.LocalMachine.OpenSubKey(subKey);
            if (key == null) return "";

            string? friendly = key.GetValue("FriendlyName") as string;
            if (!string.IsNullOrWhiteSpace(friendly)) return CleanInfPrefix(friendly);

            string? desc = key.GetValue("DeviceDesc") as string;
            if (!string.IsNullOrWhiteSpace(desc)) return CleanInfPrefix(desc);
        }
        catch { }
        return "";
    }

    private static string CleanInfPrefix(string raw)
    {
        int semi = raw.LastIndexOf(';');
        string s = semi >= 0 && semi + 1 < raw.Length ? raw[(semi + 1)..] : raw;
        return s.Trim();
    }

    private static string BuildReadableName(string regName, string vendor, string fallbackCategory, bool isBluetooth, bool isPs2)
    {
        bool isGeneric = string.IsNullOrWhiteSpace(regName)
            || regName.Contains("HID-compliant", StringComparison.OrdinalIgnoreCase)
            || regName.Contains("HID Keyboard Device", StringComparison.OrdinalIgnoreCase)
            || regName.Contains("符合 HID 标准", StringComparison.OrdinalIgnoreCase)
            || regName.Contains("HID 键盘设备", StringComparison.OrdinalIgnoreCase);

        if (!isGeneric)
        {
            if (!string.IsNullOrEmpty(vendor) && !regName.Contains(vendor, StringComparison.OrdinalIgnoreCase))
                return $"{vendor} {regName}";
            return regName;
        }

        if (!string.IsNullOrEmpty(vendor))
        {
            string link = isBluetooth ? "蓝牙" : "外接";
            return $"{vendor} {link}{fallbackCategory}";
        }
        if (isPs2) return $"内置/PS2 {fallbackCategory}";
        return isBluetooth ? $"蓝牙 {fallbackCategory}" : $"USB 外接{fallbackCategory}";
    }
}
