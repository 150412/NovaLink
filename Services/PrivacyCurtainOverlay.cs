using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Media;

namespace MoonShineLink.Services;

/// <summary>
/// UU-Remote-grade Hardware Privacy Screen (防窥黑屏):
/// Covers every physical PC monitor with a pitch-black topmost click-through curtain marked with
/// Windows 10 2004+ / Windows 11 WDA_EXCLUDEFROMCAPTURE (0x11) so:
///   - Anyone looking at the physical PC monitor sees ONLY a sleek black privacy lock screen!
///   - Remote DXGI Desktop Duplication / GDI capture EXCLUDES this curtain completely, so the phone
///     continues seeing the crystal-clear 2K 120Hz desktop with ZERO display reset or flicker!
/// </summary>
public static class PrivacyCurtainOverlay
{
    private const uint WDA_NONE = 0x00000000;
    private const uint WDA_EXCLUDEFROMCAPTURE = 0x00000011;
    private const int GWL_EXSTYLE = -20;
    private const int WS_EX_TRANSPARENT = 0x00000020;
    private const int WS_EX_TOOLWINDOW = 0x00000080;
    private const int WS_EX_NOACTIVATE = 0x08000000;

    private static readonly object _lock = new();
    private static Window? _curtainWindow;
    public static volatile bool IsActive;

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowDisplayAffinity(IntPtr hwnd, uint dwAffinity);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern int GetWindowLong(IntPtr hWnd, int nIndex);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);

    public static bool SetEnabled(bool enable)
    {
        var app = System.Windows.Application.Current;
        if (app == null) return false;
        try
        {
            return app.Dispatcher.Invoke(() =>
            {
                lock (_lock)
                {
                    if (enable)
                    {
                        if (_curtainWindow != null && _curtainWindow.IsVisible)
                        {
                            IsActive = true;
                            return true;
                        }
                        var w = new Window
                        {
                            Title = "NovaLink Privacy Screen",
                            WindowStyle = WindowStyle.None,
                            ResizeMode = ResizeMode.NoResize,
                            Topmost = true,
                            ShowInTaskbar = false,
                            ShowActivated = false,
                            Left = SystemParameters.VirtualScreenLeft,
                            Top = SystemParameters.VirtualScreenTop,
                            Width = SystemParameters.VirtualScreenWidth,
                            Height = SystemParameters.VirtualScreenHeight,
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
                                                Text = "🔒 隐私屏防窥保护中",
                                                Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(148, 163, 184)),
                                                FontSize = 22,
                                                FontWeight = FontWeights.SemiBold,
                                                HorizontalAlignment = System.Windows.HorizontalAlignment.Center
                                            },
                                            new TextBlock
                                            {
                                                Text = "NovaLink 正在远程操作本机 · 本地物理屏幕已防窥遮蔽",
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

                        w.SourceInitialized += (_, _) =>
                        {
                            IntPtr hwnd = new WindowInteropHelper(w).Handle;
                            int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
                            SetWindowLong(hwnd, GWL_EXSTYLE, ex | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
                            // Critical: exclude curtain from DXGI / GDI screen capture so remote phone sees normal desktop!
                            SetWindowDisplayAffinity(hwnd, WDA_EXCLUDEFROMCAPTURE);
                        };
                        w.Show();
                        _curtainWindow = w;
                        IsActive = true;
                        return true;
                    }
                    else
                    {
                        if (_curtainWindow != null)
                        {
                            try
                            {
                                IntPtr hwnd = new WindowInteropHelper(_curtainWindow).Handle;
                                if (hwnd != IntPtr.Zero) SetWindowDisplayAffinity(hwnd, WDA_NONE);
                                _curtainWindow.Close();
                            }
                            catch { }
                            _curtainWindow = null;
                        }
                        IsActive = false;
                        return true;
                    }
                }
            });
        }
        catch
        {
            return false;
        }
    }
}
