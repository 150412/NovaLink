using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Threading;
using Microsoft.Win32;
using MoonShineLink.Localization;

namespace MoonShineLink.Services;

/// <summary>
/// Full-Coverage Hardware Privacy Screen (防窥黑屏) for PerMonitorV2 High-DPI &amp; Multi-Monitor Windows:
/// - Enumerates every attached display monitor in exact raw Win32 physical pixels via EnumDisplayMonitors,
///   creating one topmost click-through curtain per monitor and pinning it via Win32 SetWindowPos so
///   125%/150%/175%/200%/250% DPI scaling NEVER shrinks the black curtain to a corner box!
/// - Marks every curtain HWND with WDA_EXCLUDEFROMCAPTURE (0x11) so remote DXGI / GDI capture sees
///   the completely unobstructed desktop while physical bystanders see only a pitch-black privacy screen.
/// - Automatically re-covers all monitors on DisplaySettingsChanged (e.g. virtual display creation/resize).
/// </summary>
public static class PrivacyCurtainOverlay
{
    private const uint WDA_NONE = 0x00000000;
    private const uint WDA_EXCLUDEFROMCAPTURE = 0x00000011;
    private const int GWL_EXSTYLE = -20;
    private const int WS_EX_TRANSPARENT = 0x00000020;
    private const int WS_EX_TOOLWINDOW = 0x00000080;
    private const int WS_EX_NOACTIVATE = 0x08000000;
    private const int WS_EX_TOPMOST = 0x00000008;
    private static readonly IntPtr HWND_TOPMOST = new(-1);
    private const uint SWP_NOACTIVATE = 0x0010;
    private const uint SWP_SHOWWINDOW = 0x0040;
    private const uint SWP_FRAMECHANGED = 0x0020;
    private const int SM_XVIRTUALSCREEN = 76;
    private const int SM_YVIRTUALSCREEN = 77;
    private const int SM_CXVIRTUALSCREEN = 78;
    private const int SM_CYVIRTUALSCREEN = 79;

    private static readonly object _lock = new();
    private static readonly List<Window> _curtainWindows = new();
    private static bool _displayEventsHooked;
    public static volatile bool IsActive;

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT
    {
        public int Left, Top, Right, Bottom;
        public int Width => Math.Max(1, Right - Left);
        public int Height => Math.Max(1, Bottom - Top);
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct MONITORINFOEX
    {
        public int cbSize;
        public RECT rcMonitor;
        public RECT rcWork;
        public uint dwFlags;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
        public string szDevice;
    }

    private delegate bool MonitorEnumProc(IntPtr hMonitor, IntPtr hdcMonitor, ref RECT lprcMonitor, IntPtr dwData);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool EnumDisplayMonitors(IntPtr hdc, IntPtr lprcClip, MonitorEnumProc lpfnEnum, IntPtr dwData);

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool GetMonitorInfo(IntPtr hMonitor, ref MONITORINFOEX lpmi);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowDisplayAffinity(IntPtr hwnd, uint dwAffinity);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern int GetWindowLong(IntPtr hWnd, int nIndex);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);

    [DllImport("user32.dll")]
    private static extern int GetSystemMetrics(int nIndex);

    private static List<RECT> EnumeratePhysicalMonitors()
    {
        var list = new List<RECT>();
        HashSet<string> virtualDevs = new(StringComparer.OrdinalIgnoreCase);
        try
        {
            var vdd = VirtualDisplayManager.InspectStatus();
            foreach (var o in vdd.AllOutputs.Where(x => x.IsVirtual && !string.IsNullOrWhiteSpace(x.DeviceName)))
            {
                virtualDevs.Add(o.DeviceName.Trim());
            }
        }
        catch { }

        try
        {
            EnumDisplayMonitors(IntPtr.Zero, IntPtr.Zero, (IntPtr hMon, IntPtr _, ref RECT rcMon, IntPtr _) =>
            {
                var mi = new MONITORINFOEX { cbSize = Marshal.SizeOf<MONITORINFOEX>() };
                if (GetMonitorInfo(hMon, ref mi) && mi.rcMonitor.Width > 0 && mi.rcMonitor.Height > 0)
                {
                    if (!string.IsNullOrWhiteSpace(mi.szDevice) && virtualDevs.Contains(mi.szDevice.Trim()))
                    {
                        return true;
                    }
                    list.Add(mi.rcMonitor);
                }
                else if (rcMon.Width > 0 && rcMon.Height > 0)
                {
                    list.Add(rcMon);
                }
                return true;
            }, IntPtr.Zero);
        }
        catch { }

        if (list.Count == 0)
        {
            int vx = GetSystemMetrics(SM_XVIRTUALSCREEN);
            int vy = GetSystemMetrics(SM_YVIRTUALSCREEN);
            int vw = Math.Max(1920, GetSystemMetrics(SM_CXVIRTUALSCREEN));
            int vh = Math.Max(1080, GetSystemMetrics(SM_CYVIRTUALSCREEN));
            list.Add(new RECT { Left = vx, Top = vy, Right = vx + vw, Bottom = vy + vh });
        }
        return list;
    }

    private static bool SnapWindowToPhysicalRect(Window w, RECT rc)
    {
        try
        {
            IntPtr hwnd = new WindowInteropHelper(w).Handle;
            if (hwnd == IntPtr.Zero) return false;
            int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
            SetWindowLong(hwnd, GWL_EXSTYLE, ex | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_TOPMOST);
            if (!SetWindowDisplayAffinity(hwnd, WDA_EXCLUDEFROMCAPTURE))
            {
                return false;
            }
            // Pin exact raw physical pixels (1px overscan guarantees zero hairline border leak at any DPI!)
            SetWindowPos(hwnd, HWND_TOPMOST,
                rc.Left - 1, rc.Top - 1, rc.Width + 2, rc.Height + 2,
                SWP_NOACTIVATE | SWP_SHOWWINDOW | SWP_FRAMECHANGED);
            return true;
        }
        catch
        {
            return false;
        }
    }

    private static void OnDisplaySettingsChanged(object? sender, EventArgs e)
    {
        if (!IsActive) return;
        var app = System.Windows.Application.Current;
        if (app == null) return;
        app.Dispatcher.BeginInvoke(DispatcherPriority.Background, new Action(() =>
        {
            if (!IsActive) return;
            RebuildCurtainsOnUiThread();
        }));
    }

    private static void CloseAllCurtainsLocked()
    {
        foreach (var w in _curtainWindows)
        {
            try
            {
                IntPtr hwnd = new WindowInteropHelper(w).Handle;
                if (hwnd != IntPtr.Zero) SetWindowDisplayAffinity(hwnd, WDA_NONE);
                w.Close();
            }
            catch { }
        }
        _curtainWindows.Clear();
    }

    private static bool RebuildCurtainsOnUiThread()
    {
        lock (_lock)
        {
            CloseAllCurtainsLocked();
            var monitors = EnumeratePhysicalMonitors();
            foreach (var mon in monitors)
            {
                var targetRect = mon;
                var w = new Window
                {
                    Title = "NovaLink Privacy Screen",
                    WindowStyle = WindowStyle.None,
                    ResizeMode = ResizeMode.NoResize,
                    WindowState = WindowState.Normal,
                    WindowStartupLocation = WindowStartupLocation.Manual,
                    AllowsTransparency = false,
                    Topmost = true,
                    ShowInTaskbar = false,
                    ShowActivated = false,
                    MinWidth = 0,
                    MinHeight = 0,
                    MaxWidth = double.PositiveInfinity,
                    MaxHeight = double.PositiveInfinity,
                    Left = targetRect.Left,
                    Top = targetRect.Top,
                    Width = targetRect.Width,
                    Height = targetRect.Height,
                    Background = System.Windows.Media.Brushes.Black,
                    Content = new Grid
                    {
                        Background = System.Windows.Media.Brushes.Black,
                        Children =
                        {
                            new StackPanel
                            {
                                HorizontalAlignment = System.Windows.HorizontalAlignment.Center,
                                VerticalAlignment = VerticalAlignment.Center,
                                Children =
                                {
                                    new TextBlock
                                    {
                                        Text = AppI18n.T("🔒 隐私屏防窥保护中"),
                                        Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(148, 163, 184)),
                                        FontSize = 22,
                                        FontWeight = FontWeights.SemiBold,
                                        HorizontalAlignment = System.Windows.HorizontalAlignment.Center
                                    },
                                    new TextBlock
                                    {
                                        Text = AppI18n.T("NovaLink 正在远程操作本机 · 本地物理屏幕已防窥遮蔽"),
                                        Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(100, 116, 139)),
                                        FontSize = 13,
                                        Margin = new Thickness(0, 10, 0, 0),
                                        HorizontalAlignment = System.Windows.HorizontalAlignment.Center
                                    }
                                }
                            }
                        }
                    }
                };

                w.SourceInitialized += (_, _) => SnapWindowToPhysicalRect(w, targetRect);
                w.DpiChanged += (_, _) => w.Dispatcher.BeginInvoke(DispatcherPriority.Render, () => SnapWindowToPhysicalRect(w, targetRect));
                w.Loaded += (_, _) => w.Dispatcher.BeginInvoke(DispatcherPriority.Render, () => SnapWindowToPhysicalRect(w, targetRect));
                w.Show();
                if (!SnapWindowToPhysicalRect(w, targetRect))
                {
                    try { w.Close(); } catch { }
                    CloseAllCurtainsLocked();
                    IsActive = false;
                    return false;
                }
                _curtainWindows.Add(w);
            }
            return _curtainWindows.Count > 0;
        }
    }

    public static bool SetEnabled(bool enable)
    {
        var app = System.Windows.Application.Current;
        if (app == null) return false;
        try
        {
            return app.Dispatcher.Invoke(() =>
            {
                if (enable)
                {
                    if (!_displayEventsHooked)
                    {
                        _displayEventsHooked = true;
                        try { SystemEvents.DisplaySettingsChanged += OnDisplaySettingsChanged; } catch { }
                    }
                    IsActive = true;
                    bool ok = RebuildCurtainsOnUiThread();
                    if (!ok)
                    {
                        IsActive = false;
                        _displayEventsHooked = false;
                        try { SystemEvents.DisplaySettingsChanged -= OnDisplaySettingsChanged; } catch { }
                    }
                    return ok;
                }
                else
                {
                    IsActive = false;
                    if (_displayEventsHooked)
                    {
                        _displayEventsHooked = false;
                        try { SystemEvents.DisplaySettingsChanged -= OnDisplaySettingsChanged; } catch { }
                    }
                    lock (_lock)
                    {
                        CloseAllCurtainsLocked();
                    }
                    return true;
                }
            });
        }
        catch
        {
            return false;
        }
    }
}
