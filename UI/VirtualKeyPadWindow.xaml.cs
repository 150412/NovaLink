using System.Globalization;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using MoonShineLink.Config;

namespace MoonShineLink.UI;

public partial class VirtualKeyPadWindow : Window
{
    private const int GWL_EXSTYLE = -20;
    private const int WS_EX_NOACTIVATE = 0x08000000;

    private readonly SettingsStore? _settings;
    private bool _ctrlHeld;
    private bool _altHeld;
    private bool _shiftHeld;
    private bool _winHeld;
    private double _scale = 1.0;
    private double _opacity = 0.90;

    public VirtualKeyPadWindow(SettingsStore? settings = null)
    {
        _settings = settings;
        InitializeComponent();

        if (_settings != null)
        {
            _scale = Math.Clamp(_settings.Current.VirtualKeypadScale, 0.75, 1.6);
            _opacity = Math.Clamp(_settings.Current.VirtualKeypadOpacity, 0.45, 1.0);
        }
        ApplyScaleAndOpacity(persist: false);
        RebuildCustomMacros();

        Left = Math.Max(40, (SystemParameters.WorkArea.Width - Width) / 2);
        Top = Math.Max(40, SystemParameters.WorkArea.Height - 280);
    }

    protected override void OnClosing(System.ComponentModel.CancelEventArgs e)
    {
        ReleaseAllModifiers();
        base.OnClosing(e);
    }

    protected override void OnSourceInitialized(EventArgs e)
    {
        base.OnSourceInitialized(e);
        IntPtr hwnd = new WindowInteropHelper(this).Handle;
        int exStyle = GetWindowLong(hwnd, GWL_EXSTYLE);
        SetWindowLong(hwnd, GWL_EXSTYLE, exStyle | WS_EX_NOACTIVATE);
    }

    private void ApplyScaleAndOpacity(bool persist = true)
    {
        KeypadScale.ScaleX = _scale;
        KeypadScale.ScaleY = _scale;
        Width = Math.Round(588 * _scale);
        RootBorder.Opacity = _opacity;
        if (persist && _settings != null)
        {
            _settings.Current.VirtualKeypadScale = _scale;
            _settings.Current.VirtualKeypadOpacity = _opacity;
            _settings.Save();
        }
    }

    private void ScaleDown_Click(object sender, RoutedEventArgs e)
    {
        _scale = Math.Max(0.75, Math.Round(_scale - 0.1, 2));
        ApplyScaleAndOpacity();
    }

    private void ScaleUp_Click(object sender, RoutedEventArgs e)
    {
        _scale = Math.Min(1.6, Math.Round(_scale + 0.1, 2));
        ApplyScaleAndOpacity();
    }

    private void CycleOpacity_Click(object sender, RoutedEventArgs e)
    {
        _opacity = _opacity > 0.85 ? 0.55 : (_opacity < 0.65 ? 0.75 : 0.95);
        ApplyScaleAndOpacity();
    }

    private void TitleBar_Drag(object sender, MouseButtonEventArgs e)
    {
        if (e.LeftButton == MouseButtonState.Pressed)
        {
            DragMove();
        }
    }

    private void ToggleFnRow_Click(object sender, RoutedEventArgs e)
    {
        FnRow.Visibility = FnRow.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible;
    }

    private void ToggleMacroEditor_Click(object sender, RoutedEventArgs e)
    {
        bool show = MacroEditorPanel.Visibility != Visibility.Visible;
        MacroEditorPanel.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
        // Temporarily allow focus when typing into macro editor
        IntPtr hwnd = new WindowInteropHelper(this).Handle;
        if (hwnd != IntPtr.Zero)
        {
            int exStyle = GetWindowLong(hwnd, GWL_EXSTYLE);
            SetWindowLong(hwnd, GWL_EXSTYLE, show ? (exStyle & ~WS_EX_NOACTIVATE) : (exStyle | WS_EX_NOACTIVATE));
        }
    }

    private void AddMacro_Click(object sender, RoutedEventArgs e)
    {
        string name = TxtMacroName.Text.Trim();
        string seq = TxtMacroSeq.Text.Trim();
        if (string.IsNullOrWhiteSpace(name) || string.IsNullOrWhiteSpace(seq)) return;
        if (_settings != null)
        {
            _settings.Current.CustomMacros.Add(new CustomMacroItem { Name = name, Sequence = seq });
            _settings.Save();
        }
        RebuildCustomMacros();
        ToggleMacroEditor_Click(sender, e);
    }

    private void RebuildCustomMacros()
    {
        CustomMacrosPanel.Children.Clear();
        if (_settings == null || _settings.Current.CustomMacros.Count == 0) return;
        var style = (Style)FindResource("MacroBtn");
        foreach (var item in _settings.Current.CustomMacros.ToList())
        {
            var btn = new System.Windows.Controls.Button
            {
                Content = "⚡ " + item.Name,
                ToolTip = $"宏序列: {item.Sequence}（右键删除）",
                Style = style
            };
            btn.Click += (_, _) => _ = Task.Run(() => ExecuteMacroSequence(item.Sequence));
            btn.MouseRightButtonUp += (_, _) =>
            {
                _settings.Current.CustomMacros.Remove(item);
                _settings.Save();
                RebuildCustomMacros();
            };
            CustomMacrosPanel.Children.Add(btn);
        }
    }

    private void ExecuteMacroSequence(string sequence)
    {
        if (string.IsNullOrWhiteSpace(sequence)) return;
        string[] steps = sequence.Split(new[] { ',', ';', '>' }, StringSplitOptions.RemoveEmptyEntries);
        foreach (string rawStep in steps)
        {
            string step = rawStep.Trim().ToUpperInvariant();
            if (step.StartsWith("WAIT:") && int.TryParse(step[5..], out int ms))
            {
                Thread.Sleep(Math.Clamp(ms, 10, 3000));
                continue;
            }
            string[] chord = step.Split('+', StringSplitOptions.RemoveEmptyEntries);
            var vks = new List<ushort>();
            foreach (string k in chord)
            {
                ushort vk = ResolveVkName(k.Trim());
                if (vk != 0) vks.Add(vk);
            }
            if (vks.Count == 0) continue;
            foreach (ushort vk in vks) SendKeyEvent(vk, keyUp: false);
            Thread.Sleep(30);
            for (int i = vks.Count - 1; i >= 0; i--) SendKeyEvent(vks[i], keyUp: true);
            Thread.Sleep(25);
        }
    }

    private static ushort ResolveVkName(string name)
    {
        if (name.Length == 1)
        {
            char c = name[0];
            if (c is >= 'A' and <= 'Z' or >= '0' and <= '9') return (ushort)c;
        }
        return name switch
        {
            "CTRL" or "CONTROL" => 0x11,
            "ALT" => 0x12,
            "SHIFT" => 0x10,
            "WIN" or "META" => 0x5B,
            "ESC" or "ESCAPE" => 0x1B,
            "TAB" => 0x09,
            "ENTER" or "RETURN" => 0x0D,
            "SPACE" => 0x20,
            "BACK" or "BACKSPACE" => 0x08,
            "DEL" or "DELETE" => 0x2E,
            "LEFT" => 0x25,
            "UP" => 0x26,
            "RIGHT" => 0x27,
            "DOWN" => 0x28,
            "PRTSC" => 0x2C,
            "F1" => 0x70, "F2" => 0x71, "F3" => 0x72, "F4" => 0x73,
            "F5" => 0x74, "F6" => 0x75, "F7" => 0x76, "F8" => 0x77,
            "F9" => 0x78, "F10" => 0x79, "F11" => 0x7A, "F12" => 0x7B,
            _ => 0
        };
    }

    private void Close_Click(object sender, RoutedEventArgs e)
    {
        ReleaseAllModifiers();
        Hide();
    }

    private void Modifier_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button btn || btn.Tag is not string tag) return;
        ushort vk = ParseHexVk(tag);
        if (vk == 0x11) { _ctrlHeld = !_ctrlHeld; SendKeyEvent(vk, !_ctrlHeld); UpdateModBtn(BtnCtrl, _ctrlHeld); }
        else if (vk == 0x12) { _altHeld = !_altHeld; SendKeyEvent(vk, !_altHeld); UpdateModBtn(BtnAlt, _altHeld); }
        else if (vk == 0x10) { _shiftHeld = !_shiftHeld; SendKeyEvent(vk, !_shiftHeld); UpdateModBtn(BtnShift, _shiftHeld); }
        else if (vk == 0x5B) { _winHeld = !_winHeld; SendKeyEvent(vk, !_winHeld); UpdateModBtn(BtnWin, _winHeld); }
    }

    private void SingleKey_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button btn || btn.Tag is not string tag) return;
        ushort vk = ParseHexVk(tag);
        TapKey(vk);
        ReleaseAllModifiers();
    }

    private void Combo_AltTab(object sender, RoutedEventArgs e) => SendCombo(new ushort[] { 0x12 }, 0x09);
    private void Combo_WinD(object sender, RoutedEventArgs e) => SendCombo(new ushort[] { 0x5B }, 0x44);
    private void Combo_Copy(object sender, RoutedEventArgs e) => SendCombo(new ushort[] { 0x11 }, 0x43);
    private void Combo_Paste(object sender, RoutedEventArgs e) => SendCombo(new ushort[] { 0x11 }, 0x56);
    private void Combo_SelectAll(object sender, RoutedEventArgs e) => SendCombo(new ushort[] { 0x11 }, 0x41);
    private void Combo_TaskMgr(object sender, RoutedEventArgs e) => SendCombo(new ushort[] { 0x11, 0x10 }, 0x1B);
    private void Combo_AltF4(object sender, RoutedEventArgs e) => SendCombo(new ushort[] { 0x12 }, 0x73);

    private void SendCombo(ushort[] mods, ushort key)
    {
        ReleaseAllModifiers();
        _ = Task.Run(() =>
        {
            foreach (ushort m in mods) SendKeyEvent(m, keyUp: false);
            Thread.Sleep(25);
            TapKey(key);
            Thread.Sleep(25);
            for (int i = mods.Length - 1; i >= 0; i--) SendKeyEvent(mods[i], keyUp: true);
        });
    }

    private void ReleaseAllModifiers()
    {
        if (_ctrlHeld) { _ctrlHeld = false; SendKeyEvent(0x11, true); UpdateModBtn(BtnCtrl, false); }
        if (_altHeld) { _altHeld = false; SendKeyEvent(0x12, true); UpdateModBtn(BtnAlt, false); }
        if (_shiftHeld) { _shiftHeld = false; SendKeyEvent(0x10, true); UpdateModBtn(BtnShift, false); }
        if (_winHeld) { _winHeld = false; SendKeyEvent(0x5B, true); UpdateModBtn(BtnWin, false); }
    }

    private static void UpdateModBtn(System.Windows.Controls.Button btn, bool active)
    {
        btn.Background = new SolidColorBrush(active
            ? System.Windows.Media.Color.FromRgb(232, 198, 132)
            : System.Windows.Media.Color.FromArgb(0xCC, 20, 24, 34));
        btn.Foreground = new SolidColorBrush(active
            ? System.Windows.Media.Color.FromRgb(11, 14, 21)
            : System.Windows.Media.Color.FromRgb(244, 245, 248));
    }

    private static ushort ParseHexVk(string hex)
    {
        string clean = hex.StartsWith("0x", StringComparison.OrdinalIgnoreCase) ? hex[2..] : hex;
        return ushort.Parse(clean, NumberStyles.HexNumber, CultureInfo.InvariantCulture);
    }

    private static void TapKey(ushort vk)
    {
        SendKeyEvent(vk, keyUp: false);
        Thread.Sleep(20);
        SendKeyEvent(vk, keyUp: true);
    }

    private static void SendKeyEvent(ushort vk, bool keyUp)
    {
        uint flags = keyUp ? KEYEVENTF_KEYUP : 0u;
        if (vk is 0x25 or 0x26 or 0x27 or 0x28 or 0x2E or 0x5B or 0x5C or 0x2C)
        {
            flags |= KEYEVENTF_EXTENDEDKEY;
        }
        ushort scan = (ushort)MapVirtualKeyW(vk, 0);
        var input = new INPUT
        {
            type = INPUT_KEYBOARD,
            U = new InputUnion
            {
                ki = new KEYBDINPUT
                {
                    wVk = vk,
                    wScan = scan,
                    dwFlags = flags,
                    time = 0,
                    dwExtraInfo = IntPtr.Zero
                }
            }
        };
        SendInput(1, new[] { input }, Marshal.SizeOf<INPUT>());
    }

    private const uint INPUT_KEYBOARD = 1;
    private const uint KEYEVENTF_EXTENDEDKEY = 0x0001;
    private const uint KEYEVENTF_KEYUP = 0x0002;

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT { public uint type; public InputUnion U; }

    [StructLayout(LayoutKind.Explicit)]
    private struct InputUnion { [FieldOffset(0)] public KEYBDINPUT ki; [FieldOffset(0)] public MOUSEINPUT mi; }

    [StructLayout(LayoutKind.Sequential)]
    private struct MOUSEINPUT { public int dx, dy; public uint mouseData, dwFlags, time; public IntPtr dwExtraInfo; }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT { public ushort wVk; public ushort wScan; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }

    [DllImport("user32.dll")] private static extern int GetWindowLong(IntPtr hwnd, int index);
    [DllImport("user32.dll")] private static extern int SetWindowLong(IntPtr hwnd, int index, int newStyle);
    [DllImport("user32.dll", SetLastError = true)] private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);
    [DllImport("user32.dll")] private static extern uint MapVirtualKeyW(uint uCode, uint uMapType);
}
