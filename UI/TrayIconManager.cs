using System.Drawing;
using System.Drawing.Drawing2D;
using MoonShineLink.Config;
using MoonShineLink.Localization;

namespace MoonShineLink.UI;

public sealed class TrayIconManager : IDisposable
{
    private readonly SettingsStore _settings;
    private readonly Action _showWindow;
    private readonly Action _copyInvite;
    private readonly Action _exitApp;

    private System.Windows.Forms.NotifyIcon? _notifyIcon;
    private System.Windows.Forms.ContextMenuStrip? _menu;
    private System.Windows.Forms.ToolStripMenuItem? _openItem;
    private System.Windows.Forms.ToolStripMenuItem? _copyItem;
    private System.Windows.Forms.ToolStripMenuItem? _exitItem;
    private Font? _openFont;
    private Icon? _icon;
    private bool _disposed;

    public TrayIconManager(SettingsStore settings, Action showWindow, Action copyInvite, Action exitApp)
    {
        _settings = settings;
        _showWindow = showWindow;
        _copyInvite = copyInvite;
        _exitApp = exitApp;
    }

    public void Initialize()
    {
        _icon = CreateBrandIcon();
        _menu = new System.Windows.Forms.ContextMenuStrip();
        _openFont = new Font("Microsoft YaHei UI", 9F, System.Drawing.FontStyle.Bold);

        _openItem = new System.Windows.Forms.ToolStripMenuItem(AppI18n.T("打开 NovaLink 主界面"))
        {
            Font = _openFont
        };
        _openItem.Click += (_, _) => _showWindow();

        _copyItem = new System.Windows.Forms.ToolStripMenuItem(AppI18n.T($"复制连接口令 ({_settings.Current.FormattedDeviceId})"));
        _copyItem.Click += (_, _) => _copyInvite();

        _exitItem = new System.Windows.Forms.ToolStripMenuItem(AppI18n.T("完全退出 (停止被控服务)"));
        _exitItem.Click += (_, _) => _exitApp();

        _menu.Items.Add(_openItem);
        _menu.Items.Add(_copyItem);
        _menu.Items.Add(new System.Windows.Forms.ToolStripSeparator());
        _menu.Items.Add(_exitItem);

        _notifyIcon = new System.Windows.Forms.NotifyIcon
        {
            Icon = _icon,
            Text = $"NovaLink v{AppSettings.AppVersionString} ({_settings.Current.FormattedDeviceId})",
            ContextMenuStrip = _menu,
            Visible = true
        };
        _notifyIcon.DoubleClick += (_, _) => _showWindow();
    }

    public void RefreshLocalizedText()
    {
        if (_disposed) return;
        try
        {
            if (_openItem != null) _openItem.Text = AppI18n.T("打开 NovaLink 主界面");
            if (_copyItem != null) _copyItem.Text = AppI18n.T($"复制连接口令 ({_settings.Current.FormattedDeviceId})");
            if (_exitItem != null) _exitItem.Text = AppI18n.T("完全退出 (停止被控服务)");
            if (_notifyIcon != null) _notifyIcon.Text = $"NovaLink v{AppSettings.AppVersionString} ({_settings.Current.FormattedDeviceId})";
        }
        catch { }
    }

    public void ShowMinimizedBalloon()
    {
        try
        {
            _notifyIcon?.ShowBalloonTip(2000, "NovaLink", AppI18n.T("已最小化到系统托盘，被控串流服务继续运行中"), System.Windows.Forms.ToolTipIcon.Info);
        }
        catch { }
    }

    private static Icon CreateBrandIcon()
    {
        try
        {
            var asm = System.Reflection.Assembly.GetExecutingAssembly();
            string? res = asm.GetManifestResourceNames()
                .FirstOrDefault(n => n.EndsWith("app.ico", StringComparison.OrdinalIgnoreCase));
            if (res != null)
            {
                using var stream = asm.GetManifestResourceStream(res);
                if (stream != null) return new Icon(stream);
            }
            string? exe = Environment.ProcessPath;
            if (!string.IsNullOrEmpty(exe) && File.Exists(exe))
            {
                var extracted = Icon.ExtractAssociatedIcon(exe);
                if (extracted != null) return extracted;
            }
        }
        catch { }

        using var bmp = new Bitmap(32, 32);
        using (var g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Color.Transparent);
            using var bgBrush = new SolidBrush(Color.FromArgb(10, 32, 42));
            g.FillEllipse(bgBrush, 1, 1, 30, 30);
            using var moonBrush = new SolidBrush(Color.FromArgb(94, 234, 212));
            g.FillEllipse(moonBrush, 6, 6, 16, 20);
        }
        IntPtr hIcon = bmp.GetHicon();
        try
        {
            using var wrapped = Icon.FromHandle(hIcon);
            return (Icon)wrapped.Clone();
        }
        finally
        {
            DestroyIcon(hIcon);
        }
    }

    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    private static extern bool DestroyIcon(IntPtr hIcon);

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        if (_notifyIcon != null)
        {
            _notifyIcon.Visible = false;
            _notifyIcon.Dispose();
        }
        _menu?.Dispose();
        _openFont?.Dispose();
        _icon?.Dispose();
    }
}
