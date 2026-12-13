using System.Collections.Concurrent;
using System.Runtime.InteropServices;

namespace MoonShineLink.Services;

/// <summary>
/// Elevated in-process Win32 SendInput injector for fullscreen games, desktop apps, and Chinese IME text.
/// Accurately maps absolute pointer coordinates into the exact captured monitor bounds on multi-monitor desktops.
/// </summary>
public sealed class NativeInputInjector
{
    private const uint INPUT_MOUSE = 0;
    private const uint INPUT_KEYBOARD = 1;

    private const uint MOUSEEVENTF_MOVE = 0x0001;
    private const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
    private const uint MOUSEEVENTF_LEFTUP = 0x0004;
    private const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
    private const uint MOUSEEVENTF_RIGHTUP = 0x0010;
    private const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
    private const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
    private const uint MOUSEEVENTF_XDOWN = 0x0080;
    private const uint MOUSEEVENTF_XUP = 0x0100;
    private const uint MOUSEEVENTF_WHEEL = 0x0800;
    private const uint MOUSEEVENTF_HWHEEL = 0x1000;
    private const uint MOUSEEVENTF_VIRTUALDESK = 0x4000;
    private const uint MOUSEEVENTF_ABSOLUTE = 0x8000;

    private const uint KEYEVENTF_EXTENDEDKEY = 0x0001;
    private const uint KEYEVENTF_KEYUP = 0x0002;
    private const uint KEYEVENTF_UNICODE = 0x0004;
    private const uint KEYEVENTF_SCANCODE = 0x0008;

    private const int SM_XVIRTUALSCREEN = 76;
    private const int SM_YVIRTUALSCREEN = 77;
    private const int SM_CXVIRTUALSCREEN = 78;
    private const int SM_CYVIRTUALSCREEN = 79;

    private readonly ConcurrentDictionary<ushort, byte> _heldVks = new();
    private readonly ConcurrentDictionary<byte, byte> _heldMouseButtons = new();

    public void SendAbsoluteMouse(int x, int y, int refW, int refH, int monLeft, int monTop, int monWidth, int monHeight)
    {
        if (refW <= 0 || refH <= 0 || monWidth <= 0 || monHeight <= 0) return;

        int vLeft = GetSystemMetrics(SM_XVIRTUALSCREEN);
        int vTop = GetSystemMetrics(SM_YVIRTUALSCREEN);
        int vWidth = Math.Max(1, GetSystemMetrics(SM_CXVIRTUALSCREEN));
        int vHeight = Math.Max(1, GetSystemMetrics(SM_CYVIRTUALSCREEN));

        double px = monLeft + Math.Clamp((double)x / refW, 0.0, 1.0) * (monWidth - 1);
        double py = monTop + Math.Clamp((double)y / refH, 0.0, 1.0) * (monHeight - 1);

        int absX = (int)Math.Round(((px - vLeft) * 65535.0) / Math.Max(1, vWidth - 1));
        int absY = (int)Math.Round(((py - vTop) * 65535.0) / Math.Max(1, vHeight - 1));

        var input = new INPUT
        {
            type = INPUT_MOUSE,
            U = new InputUnion
            {
                mi = new MOUSEINPUT
                {
                    dx = Math.Clamp(absX, 0, 65535),
                    dy = Math.Clamp(absY, 0, 65535),
                    dwFlags = MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK
                }
            }
        };
        SendInput(1, new[] { input }, Marshal.SizeOf<INPUT>());
    }

    public void SendRelativeMouse(int dx, int dy)
    {
        if (dx == 0 && dy == 0) return;
        var input = new INPUT
        {
            type = INPUT_MOUSE,
            U = new InputUnion
            {
                mi = new MOUSEINPUT
                {
                    dx = dx,
                    dy = dy,
                    dwFlags = MOUSEEVENTF_MOVE
                }
            }
        };
        SendInput(1, new[] { input }, Marshal.SizeOf<INPUT>());
    }

    public void SendMouseButton(byte button, bool down)
    {
        uint flag = 0;
        uint mouseData = 0;
        switch (button)
        {
            case 1: flag = down ? MOUSEEVENTF_LEFTDOWN : MOUSEEVENTF_LEFTUP; break;
            case 2: flag = down ? MOUSEEVENTF_MIDDLEDOWN : MOUSEEVENTF_MIDDLEUP; break;
            case 3: flag = down ? MOUSEEVENTF_RIGHTDOWN : MOUSEEVENTF_RIGHTUP; break;
            case 4: flag = down ? MOUSEEVENTF_XDOWN : MOUSEEVENTF_XUP; mouseData = 1; break;
            case 5: flag = down ? MOUSEEVENTF_XDOWN : MOUSEEVENTF_XUP; mouseData = 2; break;
            default: return;
        }
        if (down) _heldMouseButtons[button] = 1;
        else _heldMouseButtons.TryRemove(button, out _);

        var input = new INPUT
        {
            type = INPUT_MOUSE,
            U = new InputUnion
            {
                mi = new MOUSEINPUT
                {
                    mouseData = mouseData,
                    dwFlags = flag
                }
            }
        };
        SendInput(1, new[] { input }, Marshal.SizeOf<INPUT>());
    }

    public void SendMouseScroll(short deltaY, short deltaX = 0)
    {
        if (deltaY != 0)
        {
            var input = new INPUT
            {
                type = INPUT_MOUSE,
                U = new InputUnion
                {
                    mi = new MOUSEINPUT
                    {
                        mouseData = unchecked((uint)(int)deltaY),
                        dwFlags = MOUSEEVENTF_WHEEL
                    }
                }
            };
            SendInput(1, new[] { input }, Marshal.SizeOf<INPUT>());
        }
        if (deltaX != 0)
        {
            var input = new INPUT
            {
                type = INPUT_MOUSE,
                U = new InputUnion
                {
                    mi = new MOUSEINPUT
                    {
                        mouseData = unchecked((uint)(int)deltaX),
                        dwFlags = MOUSEEVENTF_HWHEEL
                    }
                }
            };
            SendInput(1, new[] { input }, Marshal.SizeOf<INPUT>());
        }
    }

    public void SendKey(ushort vkCode, bool down)
    {
        // Moonlight Android sends 0x8000 | vk sometimes; strip high bit cleanly
        ushort vk = (ushort)(vkCode & 0x00FF);
        if (vk == 0) return;

        if (down) _heldVks[vk] = 1;
        else _heldVks.TryRemove(vk, out _);

        uint scan = MapVirtualKeyW(vk, 0);
        uint flags = 0;
        if (!down) flags |= KEYEVENTF_KEYUP;
        if (IsExtendedVk(vk)) flags |= KEYEVENTF_EXTENDEDKEY;

        ushort wVk = vk;
        ushort wScan = (ushort)(scan & 0xFF);
        if (wScan != 0)
        {
            // Hardware scan code mode works inside DirectX/Unreal/Unity fullscreen games!
            flags |= KEYEVENTF_SCANCODE;
            wVk = 0;
        }

        var input = new INPUT
        {
            type = INPUT_KEYBOARD,
            U = new InputUnion
            {
                ki = new KEYBDINPUT
                {
                    wVk = wVk,
                    wScan = wScan,
                    dwFlags = flags
                }
            }
        };
        SendInput(1, new[] { input }, Marshal.SizeOf<INPUT>());
    }

    public void SendUnicodeText(string text)
    {
        if (string.IsNullOrEmpty(text)) return;
        var inputs = new List<INPUT>(text.Length * 2);
        foreach (char ch in text)
        {
            if (ch == '\r') continue;
            if (ch == '\n')
            {
                SendKey(0x0D, true);
                SendKey(0x0D, false);
                continue;
            }
            inputs.Add(new INPUT
            {
                type = INPUT_KEYBOARD,
                U = new InputUnion { ki = new KEYBDINPUT { wVk = 0, wScan = ch, dwFlags = KEYEVENTF_UNICODE } }
            });
            inputs.Add(new INPUT
            {
                type = INPUT_KEYBOARD,
                U = new InputUnion { ki = new KEYBDINPUT { wVk = 0, wScan = ch, dwFlags = KEYEVENTF_UNICODE | KEYEVENTF_KEYUP } }
            });
        }
        if (inputs.Count > 0)
        {
            SendInput((uint)inputs.Count, inputs.ToArray(), Marshal.SizeOf<INPUT>());
        }
    }

    public void ReleaseAll()
    {
        foreach (var vk in _heldVks.Keys.ToArray())
        {
            SendKey(vk, false);
        }
        foreach (var btn in _heldMouseButtons.Keys.ToArray())
        {
            SendMouseButton(btn, false);
        }
    }

    private static bool IsExtendedVk(ushort vk) => vk is
        0x21 or 0x22 or 0x23 or 0x24 or // PgUp, PgDn, End, Home
        0x25 or 0x26 or 0x27 or 0x28 or // Arrows
        0x2D or 0x2E or                 // Insert, Delete
        0x5B or 0x5C or 0x5D or         // LWin, RWin, Apps
        0x6F or                         // Numpad Divide
        0xA3 or 0xA5;                   // RControl, RMenu (RAlt)

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

    [DllImport("user32.dll")]
    private static extern uint MapVirtualKeyW(uint uCode, uint uMapType);

    [DllImport("user32.dll")]
    private static extern int GetSystemMetrics(int nIndex);

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT
    {
        public uint type;
        public InputUnion U;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct InputUnion
    {
        [FieldOffset(0)] public MOUSEINPUT mi;
        [FieldOffset(0)] public KEYBDINPUT ki;
        [FieldOffset(0)] public HARDWAREINPUT hi;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MOUSEINPUT
    {
        public int dx;
        public int dy;
        public uint mouseData;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT
    {
        public ushort wVk;
        public ushort wScan;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct HARDWAREINPUT
    {
        public uint uMsg;
        public ushort wParamL;
        public ushort wParamH;
    }
}
