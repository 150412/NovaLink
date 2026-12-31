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

    private const uint CURSOR_SHOWING = 0x00000001;

    private const uint KEYEVENTF_EXTENDEDKEY = 0x0001;
    private const uint KEYEVENTF_KEYUP = 0x0002;
    private const uint KEYEVENTF_UNICODE = 0x0004;
    private const uint KEYEVENTF_SCANCODE = 0x0008;

    private const int SM_XVIRTUALSCREEN = 76;
    private const int SM_YVIRTUALSCREEN = 77;
    private const int SM_CXVIRTUALSCREEN = 78;
    private const int SM_CYVIRTUALSCREEN = 79;

    // Windows 10/11 Native Multi-Touch Injection constants (user32.dll)
    private const uint MAX_TOUCH_CONTACTS = 10;
    private const uint TOUCH_FEEDBACK_DEFAULT = 0x1;
    private const uint PT_TOUCH = 0x00000002;
    private const uint TOUCH_MASK_CONTACTAREA = 0x00000001;
    private const uint TOUCH_MASK_ORIENTATION = 0x00000002;
    private const uint TOUCH_MASK_PRESSURE = 0x00000004;
    private const uint POINTER_FLAG_INRANGE = 0x00000002;
    private const uint POINTER_FLAG_INCONTACT = 0x00000004;
    private const uint POINTER_FLAG_CANCELED = 0x00008000;
    private const uint POINTER_FLAG_DOWN = 0x00010000;
    private const uint POINTER_FLAG_UPDATE = 0x00020000;
    private const uint POINTER_FLAG_UP = 0x00040000;

    // Windows Precision Touchpad gesture action codes (bit-exact with Android WindowsTrackpadEngine.java)
    public const byte GESTURE_PINCH_BEGIN = 1;
    public const byte GESTURE_PINCH_DELTA = 2;
    public const byte GESTURE_PINCH_END = 3;
    public const byte GESTURE_APP_SWITCH_BEGIN = 4;
    public const byte GESTURE_APP_SWITCH_STEP = 5;
    public const byte GESTURE_APP_SWITCH_END = 6;
    public const byte GESTURE_APP_SWITCH_CANCEL = 7;
    public const byte GESTURE_TASK_VIEW = 10;
    public const byte GESTURE_SHOW_DESKTOP = 11;
    public const byte GESTURE_DESKTOP_NEXT = 12;
    public const byte GESTURE_DESKTOP_PREV = 13;
    public const byte GESTURE_OPEN_SEARCH = 14;
    public const byte GESTURE_NOTIFICATIONS = 15;
    public const byte GESTURE_QUICK_SETTINGS = 16;
    public const byte GESTURE_VOLUME_UP = 17;
    public const byte GESTURE_VOLUME_DOWN = 18;
    public const byte GESTURE_MEDIA_PLAY_PAUSE = 19;
    public const byte GESTURE_MEDIA_NEXT = 20;
    public const byte GESTURE_MEDIA_PREV = 21;
    public const byte GESTURE_BROWSER_BACK = 22;
    public const byte GESTURE_BROWSER_FWD = 23;

    private readonly ConcurrentDictionary<ushort, byte> _heldVks = new();
    private readonly ConcurrentDictionary<byte, byte> _heldMouseButtons = new();
    private readonly object _touchLock = new();
    private bool _touchInitialized;
    private readonly Dictionary<int, TouchContact> _activeTouches = new();
    private long _lastTouchInjectTickMs;

    public long LastTouchInjectTickMs => Volatile.Read(ref _lastTouchInjectTickMs);
    public bool HasActiveTouchContacts
    {
        get { lock (_touchLock) return _activeTouches.Count > 0; }
    }

    /// <summary>
    /// Injects a zero-net-displacement relative mouse move (+1 then -1) to clear Windows'
    /// touch-cursor-suppression flag after multi-touch ends, revealing whether a 3D game
    /// genuinely locked/hid the cursor or is still in unlocked UI/menu mode.
    /// </summary>
    public void SendCursorWakeProbe()
    {
        DesktopSwitcher.SyncThreadToInputDesktop(out _);
        var inputs = new INPUT[2];
        inputs[0] = new INPUT
        {
            type = INPUT_MOUSE,
            U = new InputUnion { mi = new MOUSEINPUT { dx = 1, dy = 0, dwFlags = MOUSEEVENTF_MOVE } }
        };
        inputs[1] = new INPUT
        {
            type = INPUT_MOUSE,
            U = new InputUnion { mi = new MOUSEINPUT { dx = -1, dy = 0, dwFlags = MOUSEEVENTF_MOVE } }
        };
        SendInput(2, inputs, Marshal.SizeOf<INPUT>());
    }

    private readonly object _gestureLock = new();
    private readonly object _tpCursorLock = new();
    private double _sensitivityMultiplier = 1.0;
    private double _remDx;
    private double _remDy;
    public double SensitivityMultiplier
    {
        get => Volatile.Read(ref _sensitivityMultiplier);
        set => Volatile.Write(ref _sensitivityMultiplier, Math.Clamp(value, 0.5, 2.0));
    }

    private (int Dx, int Dy) ScaleDelta(int rawDx, int rawDy)
    {
        double mult = SensitivityMultiplier;
        if (Math.Abs(mult - 1.0) < 0.001) return (rawDx, rawDy);
        double fx = rawDx * mult + _remDx;
        double fy = rawDy * mult + _remDy;
        int ix = (int)Math.Truncate(fx);
        int iy = (int)Math.Truncate(fy);
        _remDx = fx - ix;
        _remDy = fy - iy;
        return (ix, iy);
    }

    private bool _tpTracking;
    private int _tpCurX;
    private int _tpCurY;
    private int _tpLastObsX;
    private int _tpLastObsY;
    private long _tpLastTickMs;
    private bool _pinchActive;
    private long _pinchLastTickMs;
    private int _pinchGen;
    private bool _appSwitchActive;
    private bool _appSwitchOpenDone;
    private bool _appSwitchEndPending;
    private int _appSwitchPendingSteps;
    private int _appSwitchGen;
    private long _appSwitchLastTickMs;

    private sealed class TouchContact
    {
        public uint WinPointerId;
        public int PixelX;
        public int PixelY;
        public uint Pressure;
        public long LastUpdateMs;
    }

    public void SendAbsoluteMouse(int x, int y, int refW, int refH, int monLeft, int monTop, int monWidth, int monHeight)
    {
        if (refW <= 0 || refH <= 0 || monWidth <= 0 || monHeight <= 0) return;
        DesktopSwitcher.SyncThreadToInputDesktop(out _);
        lock (_tpCursorLock) { _tpTracking = false; }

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

    private void SendAbsolutePixel(int px, int py)
    {
        int vLeft = GetSystemMetrics(SM_XVIRTUALSCREEN);
        int vTop = GetSystemMetrics(SM_YVIRTUALSCREEN);
        int vWidth = Math.Max(1, GetSystemMetrics(SM_CXVIRTUALSCREEN));
        int vHeight = Math.Max(1, GetSystemMetrics(SM_CYVIRTUALSCREEN));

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

    public void SendTrackpadMove(int dx, int dy, int monLeft, int monTop, int monWidth, int monHeight)
    {
        if (dx == 0 && dy == 0) return;
        DesktopSwitcher.SyncThreadToInputDesktop(out _);

        // Trackpad desktop movement uses an atomic lock-protected pixel accumulator (_tpCurX, _tpCurY)
        // so back-to-back 120Hz UDP packets NEVER overwrite each other due to Win32 RIT async GetCursorInfo lag,
        // while still completely bypassing Windows OS Enhance Pointer Precision double-acceleration!
        // Automatically re-syncs if the user moves their physical PC mouse, or falls back to raw relative
        // MOUSEEVENTF_MOVE when the cursor is hidden inside a fullscreen 3D game.
        if (monWidth > 0 && monHeight > 0)
        {
            lock (_tpCursorLock)
            {
                var scaled = ScaleDelta(dx, dy);
                if (scaled.Dx == 0 && scaled.Dy == 0) return;
                dx = scaled.Dx;
                dy = scaled.Dy;

                var ci = new CURSORINFO { cbSize = Marshal.SizeOf<CURSORINFO>() };
                if (!GetCursorInfo(ref ci) || (ci.flags & CURSOR_SHOWING) == 0)
                {
                    _tpTracking = false;
                    SendRelativeMouseRaw(dx, dy);
                    return;
                }

                long now = Environment.TickCount64;
                bool externalMove = !_tpTracking
                    || (now - _tpLastTickMs) > 120
                    || (ci.ptScreenPos.x != _tpLastObsX && ci.ptScreenPos.x != _tpCurX)
                    || (ci.ptScreenPos.y != _tpLastObsY && ci.ptScreenPos.y != _tpCurY)
                    || _tpCurX < monLeft || _tpCurX >= monLeft + monWidth
                    || _tpCurY < monTop || _tpCurY >= monTop + monHeight;

                if (externalMove)
                {
                    _tpCurX = ci.ptScreenPos.x;
                    _tpCurY = ci.ptScreenPos.y;
                    if (_tpCurX < monLeft || _tpCurX >= monLeft + monWidth || _tpCurY < monTop || _tpCurY >= monTop + monHeight)
                    {
                        _tpCurX = monLeft + monWidth / 2;
                        _tpCurY = monTop + monHeight / 2;
                    }
                }

                _tpLastObsX = ci.ptScreenPos.x;
                _tpLastObsY = ci.ptScreenPos.y;
                _tpCurX = Math.Clamp(_tpCurX + dx, monLeft, monLeft + monWidth - 1);
                _tpCurY = Math.Clamp(_tpCurY + dy, monTop, monTop + monHeight - 1);
                _tpTracking = true;
                _tpLastTickMs = now;
                SendAbsolutePixel(_tpCurX, _tpCurY);
                return;
            }
        }
        SendRelativeMouse(dx, dy);
    }

    public void SendRelativeMouseOnMonitor(int dx, int dy, int monLeft, int monTop, int monWidth, int monHeight)
    {
        SendTrackpadMove(dx, dy, monLeft, monTop, monWidth, monHeight);
    }

    public void SendRelativeMouse(int dx, int dy)
    {
        if (dx == 0 && dy == 0) return;
        DesktopSwitcher.SyncThreadToInputDesktop(out _);
        int sdx, sdy;
        lock (_tpCursorLock)
        {
            (sdx, sdy) = ScaleDelta(dx, dy);
        }
        if (sdx == 0 && sdy == 0) return;
        SendRelativeMouseRaw(sdx, sdy);
    }

    private static void SendRelativeMouseRaw(int dx, int dy)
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
        DesktopSwitcher.SyncThreadToInputDesktop(out _);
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
        DesktopSwitcher.SyncThreadToInputDesktop(out _);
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
        DesktopSwitcher.SyncThreadToInputDesktop(out _);
        // Moonlight Android sends 0x8000 | vk sometimes; strip high bit cleanly
        ushort vk = (ushort)(vkCode & 0x00FF);
        if (vk == 0) return;

        if (down) _heldVks[vk] = 1;
        else _heldVks.TryRemove(vk, out _);

        uint flags = 0;
        if (!down) flags |= KEYEVENTF_KEYUP;
        if (IsExtendedVk(vk)) flags |= KEYEVENTF_EXTENDEDKEY;

        // Keep VK mode for Pause/Break and browser/media/volume keys so MapVirtualKeyW never maps them wrongly
        bool forceVkMode = vk == 0x13 || (vk >= 0xA6 && vk <= 0xB7);
        uint scan = forceVkMode ? 0 : MapVirtualKeyW(vk, 0);
        ushort wVk = vk;
        ushort wScan = (ushort)(scan & 0xFF);
        if (!forceVkMode && wScan != 0)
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
        DesktopSwitcher.SyncThreadToInputDesktop(out _);
        var inputs = new List<INPUT>(text.Length * 2);
        foreach (char ch in text)
        {
            if (ch == '\r') continue;
            if (ch == '\n')
            {
                if (inputs.Count > 0)
                {
                    SendInput((uint)inputs.Count, inputs.ToArray(), Marshal.SizeOf<INPUT>());
                    inputs.Clear();
                }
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

    /// <summary>
    /// Genuine Windows 10/11 Native Multi-Touch Injection (up to 10 simultaneous fingers).
    /// Maps normalized (0..1) coordinates onto the exact captured monitor (primary or MttVDD virtual display).
    /// eventType: 1=DOWN, 2=UP, 3=MOVE, 4=CANCEL, 7=CANCEL_ALL
    /// </summary>
    public void SendNativeTouch(byte eventType, int androidPointerId, float nx, float ny, float pressure, int monLeft, int monTop, int monWidth, int monHeight)
    {
        if (monWidth <= 0 || monHeight <= 0) return;
        lock (_touchLock)
        {
            DesktopSwitcher.SyncThreadToInputDesktop(out _);
            Volatile.Write(ref _lastTouchInjectTickMs, Environment.TickCount64);
            if (!_touchInitialized)
            {
                _touchInitialized = InitializeTouchInjection(MAX_TOUCH_CONTACTS, TOUCH_FEEDBACK_DEFAULT);
                if (!_touchInitialized) return;
            }

            if (eventType == 7) // CANCEL_ALL
            {
                CancelAllTouchesLocked();
                return;
            }

            int px = monLeft + (int)Math.Round(Math.Clamp(nx, 0f, 1f) * (monWidth - 1));
            int py = monTop + (int)Math.Round(Math.Clamp(ny, 0f, 1f) * (monHeight - 1));
            uint pres = (uint)Math.Clamp((int)Math.Round(pressure * 1024f), 1, 1024);

            bool isDown = eventType == 1;
            bool isUp = eventType == 2;
            bool isMove = eventType == 3;
            bool isCancel = eventType == 4;

            if (isUp || isCancel)
            {
                if (!_activeTouches.TryGetValue(androidPointerId, out var ending))
                {
                    return;
                }
                ending.PixelX = px;
                ending.PixelY = py;
                ending.Pressure = pres;

                var batch = new List<POINTER_TOUCH_INFO>(_activeTouches.Count);
                foreach (var kv in _activeTouches)
                {
                    uint flags = kv.Key == androidPointerId
                        ? (isCancel ? (POINTER_FLAG_UP | POINTER_FLAG_CANCELED) : POINTER_FLAG_UP)
                        : (POINTER_FLAG_UPDATE | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT);
                    batch.Add(BuildTouchInfo(kv.Value, flags));
                }
                InjectTouchInput((uint)batch.Count, batch.ToArray());
                _activeTouches.Remove(androidPointerId);
                return;
            }

            long nowMs = Environment.TickCount64;
            // Prune any phantom stale contacts idle > 10s so Windows InjectTouchInput never rejects fresh touches
            if (_activeTouches.Count > 0)
            {
                List<int>? staleIds = null;
                foreach (var kv in _activeTouches)
                {
                    if (kv.Key != androidPointerId && (nowMs - kv.Value.LastUpdateMs) > 10000)
                    {
                        staleIds ??= new List<int>();
                        staleIds.Add(kv.Key);
                    }
                }
                if (staleIds != null)
                {
                    var cancelBatch = new List<POINTER_TOUCH_INFO>(staleIds.Count);
                    foreach (int sid in staleIds)
                    {
                        if (_activeTouches.TryGetValue(sid, out var stale))
                        {
                            cancelBatch.Add(BuildTouchInfo(stale, POINTER_FLAG_UP | POINTER_FLAG_CANCELED));
                            _activeTouches.Remove(sid);
                        }
                    }
                    if (cancelBatch.Count > 0)
                    {
                        try { InjectTouchInput((uint)cancelBatch.Count, cancelBatch.ToArray()); } catch { }
                    }
                }
            }

            bool newlyAdded = false;
            if (!_activeTouches.TryGetValue(androidPointerId, out var contact))
            {
                if (_activeTouches.Count >= MAX_TOUCH_CONTACTS) return;
                uint freeId = FindFreeWinPointerIdLocked();
                contact = new TouchContact { WinPointerId = freeId, PixelX = px, PixelY = py, Pressure = pres, LastUpdateMs = nowMs };
                _activeTouches[androidPointerId] = contact;
                newlyAdded = true;
            }
            else
            {
                contact.PixelX = px;
                contact.PixelY = py;
                contact.Pressure = pres;
                contact.LastUpdateMs = nowMs;
            }

            if (isDown || isMove)
            {
                var batch = new List<POINTER_TOUCH_INFO>(_activeTouches.Count);
                foreach (var kv in _activeTouches)
                {
                    uint flags = (kv.Key == androidPointerId && newlyAdded)
                        ? (POINTER_FLAG_DOWN | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT)
                        : (POINTER_FLAG_UPDATE | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT);
                    batch.Add(BuildTouchInfo(kv.Value, flags));
                }
                if (!InjectTouchInput((uint)batch.Count, batch.ToArray()))
                {
                    // Re-sync if Windows invalidated a stale contact state (e.g. UAC transition) and retry fresh DOWN once!
                    CancelAllTouchesLocked();
                    if (isDown)
                    {
                        var fresh = new TouchContact { WinPointerId = 0, PixelX = px, PixelY = py, Pressure = pres, LastUpdateMs = nowMs };
                        _activeTouches[androidPointerId] = fresh;
                        InjectTouchInput(1, new[] { BuildTouchInfo(fresh, POINTER_FLAG_DOWN | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT) });
                    }
                }
            }
        }
    }

    private uint FindFreeWinPointerIdLocked()
    {
        for (uint id = 0; id < MAX_TOUCH_CONTACTS; id++)
        {
            bool used = false;
            foreach (var c in _activeTouches.Values)
            {
                if (c.WinPointerId == id) { used = true; break; }
            }
            if (!used) return id;
        }
        return 0;
    }

    private static POINTER_TOUCH_INFO BuildTouchInfo(TouchContact c, uint flags)
    {
        var info = new POINTER_TOUCH_INFO();
        info.pointerInfo.pointerType = PT_TOUCH;
        info.pointerInfo.pointerId = c.WinPointerId;
        info.pointerInfo.pointerFlags = flags;
        info.pointerInfo.ptPixelLocation = new POINT { x = c.PixelX, y = c.PixelY };
        info.touchMask = TOUCH_MASK_CONTACTAREA | TOUCH_MASK_ORIENTATION | TOUCH_MASK_PRESSURE;
        info.orientation = 90;
        info.pressure = c.Pressure;
        info.rcContact = new RECT
        {
            left = c.PixelX - 4,
            top = c.PixelY - 4,
            right = c.PixelX + 4,
            bottom = c.PixelY + 4
        };
        return info;
    }

    private void CancelAllTouchesLocked()
    {
        if (_activeTouches.Count == 0) return;
        try
        {
            var batch = new List<POINTER_TOUCH_INFO>(_activeTouches.Count);
            foreach (var c in _activeTouches.Values)
            {
                batch.Add(BuildTouchInfo(c, POINTER_FLAG_UP | POINTER_FLAG_CANCELED));
            }
            InjectTouchInput((uint)batch.Count, batch.ToArray());
        }
        catch { }
        _activeTouches.Clear();
    }

    public void HandleTrackpadGesture(byte action, short param1, byte param2)
    {
        DesktopSwitcher.SyncThreadToInputDesktop(out _);
        switch (action)
        {
            case GESTURE_PINCH_BEGIN:
                lock (_gestureLock) { BeginPinchLocked(); }
                break;
            case GESTURE_PINCH_DELTA:
                if (param1 != 0)
                {
                    lock (_gestureLock)
                    {
                        BeginPinchLocked();
                        _pinchLastTickMs = Environment.TickCount64;
                    }
                    SendMouseScroll(param1, 0);
                }
                break;
            case GESTURE_PINCH_END:
                lock (_gestureLock) { EndPinchLocked(); }
                break;
            case GESTURE_APP_SWITCH_BEGIN:
                lock (_gestureLock) { BeginAppSwitchLocked(param1); }
                break;
            case GESTURE_APP_SWITCH_STEP:
            {
                bool tapNow = false;
                ushort arrowVk = param1 >= 0 ? (ushort)0x27 : (ushort)0x25;
                lock (_gestureLock)
                {
                    if (!_appSwitchActive)
                    {
                        BeginAppSwitchLocked(param1);
                    }
                    else
                    {
                        _appSwitchLastTickMs = Environment.TickCount64;
                        if (_appSwitchOpenDone) tapNow = true;
                        else _appSwitchPendingSteps += (param1 >= 0 ? 1 : -1);
                    }
                }
                if (tapNow) TapVirtualKey(arrowVk);
                break;
            }
            case GESTURE_APP_SWITCH_END:
            {
                bool tapEnter = false;
                lock (_gestureLock)
                {
                    if (_appSwitchActive)
                    {
                        if (_appSwitchOpenDone)
                        {
                            _appSwitchActive = false;
                            _appSwitchGen++;
                            tapEnter = true;
                        }
                        else
                        {
                            _appSwitchEndPending = true;
                        }
                    }
                }
                if (tapEnter) TapVirtualKey(0x0D); // VK_RETURN
                break;
            }
            case GESTURE_APP_SWITCH_CANCEL:
            {
                bool tapEsc = false;
                lock (_gestureLock)
                {
                    if (_appSwitchActive)
                    {
                        tapEsc = _appSwitchOpenDone;
                        _appSwitchActive = false;
                        _appSwitchGen++;
                    }
                }
                if (tapEsc) TapVirtualKey(0x1B); // VK_ESCAPE
                break;
            }
            case GESTURE_TASK_VIEW:
                SendVirtualKeyCombo(new ushort[] { 0x5B }, 0x09); // Win + Tab
                break;
            case GESTURE_SHOW_DESKTOP:
                SendVirtualKeyCombo(new ushort[] { 0x5B }, 0x44); // Win + D
                break;
            case GESTURE_DESKTOP_NEXT:
                SendVirtualKeyCombo(new ushort[] { 0x11, 0x5B }, 0x27); // Ctrl + Win + Right
                break;
            case GESTURE_DESKTOP_PREV:
                SendVirtualKeyCombo(new ushort[] { 0x11, 0x5B }, 0x25); // Ctrl + Win + Left
                break;
            case GESTURE_OPEN_SEARCH:
                SendVirtualKeyCombo(new ushort[] { 0x5B }, 0x53); // Win + S
                break;
            case GESTURE_NOTIFICATIONS:
                SendVirtualKeyCombo(new ushort[] { 0x5B }, 0x4E); // Win + N
                break;
            case GESTURE_QUICK_SETTINGS:
                SendVirtualKeyCombo(new ushort[] { 0x5B }, 0x41); // Win + A
                break;
            case GESTURE_VOLUME_UP:
                TapVirtualKey(0xAF); // VK_VOLUME_UP
                break;
            case GESTURE_VOLUME_DOWN:
                TapVirtualKey(0xAE); // VK_VOLUME_DOWN
                break;
            case GESTURE_MEDIA_PLAY_PAUSE:
                TapVirtualKey(0xB3); // VK_MEDIA_PLAY_PAUSE
                break;
            case GESTURE_MEDIA_NEXT:
                TapVirtualKey(0xB0); // VK_MEDIA_NEXT_TRACK
                break;
            case GESTURE_MEDIA_PREV:
                TapVirtualKey(0xB1); // VK_MEDIA_PREV_TRACK
                break;
            case GESTURE_BROWSER_BACK:
                SendMouseButton(4, true);
                SendMouseButton(4, false);
                break;
            case GESTURE_BROWSER_FWD:
                SendMouseButton(5, true);
                SendMouseButton(5, false);
                break;
        }
    }

    private void BeginPinchLocked()
    {
        _pinchLastTickMs = Environment.TickCount64;
        if (_pinchActive) return;
        _pinchActive = true;
        int gen = ++_pinchGen;
        SendVirtualKey(0x11, true); // VK_CONTROL DOWN
        _ = Task.Run(async () =>
        {
            while (true)
            {
                await Task.Delay(250).ConfigureAwait(false);
                lock (_gestureLock)
                {
                    if (!_pinchActive || gen != _pinchGen) return;
                    if (Environment.TickCount64 - _pinchLastTickMs > 800)
                    {
                        EndPinchLocked();
                        return;
                    }
                }
            }
        });
    }

    private void EndPinchLocked()
    {
        if (!_pinchActive) return;
        _pinchActive = false;
        _pinchGen++;
        SendVirtualKey(0x11, false); // VK_CONTROL UP
    }

    private void BeginAppSwitchLocked(int dir)
    {
        int gen = ++_appSwitchGen;
        _appSwitchActive = true;
        _appSwitchOpenDone = false;
        _appSwitchEndPending = false;
        _appSwitchPendingSteps = dir >= 0 ? 1 : -1;
        _appSwitchLastTickMs = Environment.TickCount64;

        // Win + Tab opens Windows 10/11 visual Task View without UIPI Alt+Tab block
        SendVirtualKeyCombo(new ushort[] { 0x5B }, 0x09);

        _ = Task.Run(async () =>
        {
            await Task.Delay(190).ConfigureAwait(false);
            int steps;
            lock (_gestureLock)
            {
                if (!_appSwitchActive || gen != _appSwitchGen) return;
                steps = _appSwitchPendingSteps;
                _appSwitchPendingSteps = 0;
            }

            int absSteps = Math.Min(12, Math.Abs(steps));
            ushort arrowVk = steps >= 0 ? (ushort)0x27 : (ushort)0x25;
            for (int i = 0; i < absSteps; i++)
            {
                TapVirtualKey(arrowVk);
                if (i + 1 < absSteps) await Task.Delay(20).ConfigureAwait(false);
            }

            bool finishNow = false;
            lock (_gestureLock)
            {
                if (!_appSwitchActive || gen != _appSwitchGen) return;
                _appSwitchOpenDone = true;
                if (_appSwitchEndPending)
                {
                    finishNow = true;
                    _appSwitchActive = false;
                    _appSwitchGen++;
                }
            }

            if (finishNow)
            {
                await Task.Delay(45).ConfigureAwait(false);
                TapVirtualKey(0x0D); // VK_RETURN
                return;
            }

            // Safety watchdog if user disconnects while holding 3-finger swipe
            while (true)
            {
                await Task.Delay(400).ConfigureAwait(false);
                bool cancelNow = false;
                lock (_gestureLock)
                {
                    if (!_appSwitchActive || gen != _appSwitchGen) return;
                    if (Environment.TickCount64 - _appSwitchLastTickMs > 6000)
                    {
                        _appSwitchActive = false;
                        _appSwitchGen++;
                        cancelNow = true;
                    }
                }
                if (cancelNow)
                {
                    TapVirtualKey(0x1B); // VK_ESCAPE
                    return;
                }
            }
        });
    }

    private INPUT BuildVirtualKeyInput(ushort vk, bool down)
    {
        uint flags = down ? 0u : KEYEVENTF_KEYUP;
        if (IsExtendedVk(vk)) flags |= KEYEVENTF_EXTENDEDKEY;
        ushort scan = (ushort)(MapVirtualKeyW(vk, 0) & 0xFF);
        return new INPUT
        {
            type = INPUT_KEYBOARD,
            U = new InputUnion
            {
                ki = new KEYBDINPUT
                {
                    wVk = vk,
                    wScan = scan,
                    dwFlags = flags
                }
            }
        };
    }

    private void SendVirtualKey(ushort vk, bool down)
    {
        var input = BuildVirtualKeyInput(vk, down);
        SendInput(1, new[] { input }, Marshal.SizeOf<INPUT>());
    }

    private void TapVirtualKey(ushort vk)
    {
        var inputs = new[]
        {
            BuildVirtualKeyInput(vk, true),
            BuildVirtualKeyInput(vk, false)
        };
        SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());
    }

    private void SendVirtualKeyCombo(ushort[] modifiers, ushort mainKey)
    {
        var inputs = new INPUT[modifiers.Length * 2 + 2];
        int idx = 0;
        for (int i = 0; i < modifiers.Length; i++)
            inputs[idx++] = BuildVirtualKeyInput(modifiers[i], true);
        inputs[idx++] = BuildVirtualKeyInput(mainKey, true);
        inputs[idx++] = BuildVirtualKeyInput(mainKey, false);
        for (int i = modifiers.Length - 1; i >= 0; i--)
            inputs[idx++] = BuildVirtualKeyInput(modifiers[i], false);
        SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());
    }

    public void ReleaseAll()
    {
        lock (_gestureLock)
        {
            EndPinchLocked();
            if (_appSwitchActive)
            {
                _appSwitchActive = false;
                _appSwitchGen++;
            }
        }
        lock (_touchLock)
        {
            CancelAllTouchesLocked();
        }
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
        0x2C or                         // PrintScreen
        0x2D or 0x2E or                 // Insert, Delete
        0x5B or 0x5C or 0x5D or         // LWin, RWin, Apps
        0x6F or                         // Numpad Divide
        0x90 or                         // NumLock
        0xA3 or 0xA5;                   // RControl, RMenu (RAlt)

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool InitializeTouchInjection(uint maxCount, uint dwMode);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool InjectTouchInput(uint count, [In] POINTER_TOUCH_INFO[] contacts);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

    [DllImport("user32.dll")]
    private static extern uint MapVirtualKeyW(uint uCode, uint uMapType);

    [DllImport("user32.dll")]
    private static extern bool GetCursorPos(out POINT lpPoint);

    [DllImport("user32.dll")]
    private static extern bool GetCursorInfo(ref CURSORINFO pci);

    [DllImport("user32.dll")]
    private static extern int GetSystemMetrics(int nIndex);

    [StructLayout(LayoutKind.Sequential)]
    private struct CURSORINFO
    {
        public int cbSize;
        public uint flags;
        public IntPtr hCursor;
        public POINT ptScreenPos;
    }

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
    private struct POINT
    {
        public int x;
        public int y;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT
    {
        public int left;
        public int top;
        public int right;
        public int bottom;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct POINTER_INFO
    {
        public uint pointerType;
        public uint pointerId;
        public uint frameId;
        public uint pointerFlags;
        public IntPtr sourceDevice;
        public IntPtr hwndTarget;
        public POINT ptPixelLocation;
        public POINT ptHimetricLocation;
        public POINT ptPixelLocationRaw;
        public POINT ptHimetricLocationRaw;
        public uint dwTime;
        public uint historyCount;
        public int InputData;
        public uint dwKeyStates;
        public ulong PerformanceCount;
        public int ButtonChangeType;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct POINTER_TOUCH_INFO
    {
        public POINTER_INFO pointerInfo;
        public uint touchFlags;
        public uint touchMask;
        public RECT rcContact;
        public RECT rcContactRaw;
        public uint orientation;
        public uint pressure;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct HARDWAREINPUT
    {
        public uint uMsg;
        public ushort wParamL;
        public ushort wParamH;
    }
}
