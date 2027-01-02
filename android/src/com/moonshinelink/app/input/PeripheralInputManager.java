package com.moonshinelink.app.input;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import com.moonshinelink.app.net.StreamInputRouter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Native Android External Hardware Peripheral Manager (USB-C OTG &amp; Bluetooth):
 * - Auto-detects connected external Mice, Physical Keyboards, Gamepads/Joysticks, and Styluses
 *   with live InputManager.InputDeviceListener hot-plug callbacks.
 * - Translates full physical Keyboard events (A-Z, 0-9, F1-F12, Arrows, Numpad, Left/Right Modifiers,
 *   Win/Meta, Esc, Media keys) into Windows VK codes without triggering Android system Back.
 * - Forwards external Mouse hover, 5-button clicks (incl. side Back/Forward), 2D vertical + horizontal scroll,
 *   and API 26+ Pointer Capture 1:1 raw relative gaming deltas.
 * - Forwards Bluetooth/USB Gamepad sticks, D-Pad, triggers, and buttons to remote PC.
 */
public final class PeripheralInputManager {
    public static final int CAT_MOUSE = 0;
    public static final int CAT_KEYBOARD = 1;
    public static final int CAT_GAMEPAD = 2;
    public static final int CAT_STYLUS = 3;

    public static final class DeviceInfo {
        public final int deviceId;
        public final int category;
        public final String name;
        public final String detail;
        public final String badge;

        public DeviceInfo(int deviceId, int category, String name, String detail, String badge) {
            this.deviceId = deviceId;
            this.category = category;
            this.name = name;
            this.detail = detail;
            this.badge = badge;
        }

        public String icon() {
            switch (category) {
                case CAT_MOUSE: return "🖱";
                case CAT_KEYBOARD: return "⌨";
                case CAT_GAMEPAD: return "🎮";
                case CAT_STYLUS: return "✏";
                default: return "🔌";
            }
        }

        public String categoryLabel() {
            switch (category) {
                case CAT_MOUSE: return "外接鼠标";
                case CAT_KEYBOARD: return "外接键盘";
                case CAT_GAMEPAD: return "游戏手柄";
                case CAT_STYLUS: return "手写笔";
                default: return "外设";
            }
        }
    }

    public interface Listener {
        void onPeripheralsChanged(List<DeviceInfo> devices, DeviceInfo added, DeviceInfo removed);
    }

    private final Context appContext;
    private final InputManager inputManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Listener listener;
    private boolean registered = false;
    private List<DeviceInfo> lastSnapshot = Collections.emptyList();

    // Live Gamepad right-stick smooth 60Hz camera/mouse velocity state
    private volatile float gpRightX = 0f;
    private volatile float gpRightY = 0f;
    private volatile boolean gpLoopActive = false;
    private int gpHeldMask = 0;
    private boolean gpLeftDown = false;
    private boolean gpRightDown = false;
    private int lastHoverButtons = 0;

    private final Runnable gpMouseLoop = new Runnable() {
        @Override
        public void run() {
            if (!gpLoopActive) return;
            float rx = gpRightX;
            float ry = gpRightY;
            if (Math.abs(rx) > 0.18f || Math.abs(ry) > 0.18f) {
                short dx = (short) Math.max(-45, Math.min(45, Math.round(rx * 18f)));
                short dy = (short) Math.max(-45, Math.min(45, Math.round(ry * 18f)));
                if (dx != 0 || dy != 0) {
                    StreamInputRouter.sendMouseMove(dx, dy);
                }
            }
            mainHandler.postDelayed(this, 16);
        }
    };

    private final InputManager.InputDeviceListener deviceListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int deviceId) { refreshAndNotify(); }
        @Override public void onInputDeviceRemoved(int deviceId) { refreshAndNotify(); }
        @Override public void onInputDeviceChanged(int deviceId) { refreshAndNotify(); }
    };

    public PeripheralInputManager(Context ctx) {
        this.appContext = ctx.getApplicationContext();
        this.inputManager = (InputManager) appContext.getSystemService(Context.INPUT_SERVICE);
    }

    public void startListening(Listener l) {
        this.listener = l;
        lastSnapshot = enumerateDevices(appContext);
        if (inputManager != null && !registered) {
            inputManager.registerInputDeviceListener(deviceListener, mainHandler);
            registered = true;
        }
        if (l != null) l.onPeripheralsChanged(lastSnapshot, null, null);
    }

    public void stopListening() {
        gpLoopActive = false;
        mainHandler.removeCallbacks(gpMouseLoop);
        releaseGamepadInputs();
        if (inputManager != null && registered) {
            try { inputManager.unregisterInputDeviceListener(deviceListener); } catch (Throwable ignored) {}
            registered = false;
        }
        this.listener = null;
    }

    public List<DeviceInfo> getCurrentDevices() {
        lastSnapshot = enumerateDevices(appContext);
        return lastSnapshot;
    }

    private void refreshAndNotify() {
        List<DeviceInfo> prev = lastSnapshot;
        List<DeviceInfo> cur = enumerateDevices(appContext);
        lastSnapshot = cur;
        if (listener == null) return;

        Set<Integer> prevIds = new HashSet<>();
        for (DeviceInfo d : prev) prevIds.add(d.deviceId);
        Set<Integer> curIds = new HashSet<>();
        for (DeviceInfo d : cur) curIds.add(d.deviceId);

        DeviceInfo added = null;
        for (DeviceInfo d : cur) {
            if (!prevIds.contains(d.deviceId)) { added = d; break; }
        }
        DeviceInfo removed = null;
        for (DeviceInfo d : prev) {
            if (!curIds.contains(d.deviceId)) { removed = d; break; }
        }
        listener.onPeripheralsChanged(cur, added, removed);
    }

    public static List<DeviceInfo> enumerateDevices(Context ctx) {
        Map<String, DeviceInfo> unique = new LinkedHashMap<>();
        try {
            int[] ids = InputDevice.getDeviceIds();
            if (ids == null) return Collections.emptyList();
            for (int id : ids) {
                if (id <= 0) continue;
                InputDevice dev = InputDevice.getDevice(id);
                if (dev == null || dev.isVirtual()) continue;

                int src = dev.getSources();
                String rawName = dev.getName() != null ? dev.getName().trim() : "";
                String lower = rawName.toLowerCase(Locale.US);
                if (rawName.isEmpty() || lower.contains("uinput") || lower.contains("gpio-keys")
                        || lower.contains("qpnp") || lower.contains("pwrkey") || lower.contains("headset jack")) {
                    continue;
                }

                String vidPid = "";
                if (dev.getVendorId() > 0 || dev.getProductId() > 0) {
                    vidPid = String.format(Locale.US, "%04X:%04X", dev.getVendorId(), dev.getProductId());
                }
                boolean external = Build.VERSION.SDK_INT >= 29 ? dev.isExternal() : true;

                // 1. Gamepad / Joystick
                if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                        || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
                    String det = "USB/蓝牙手柄" + (vidPid.isEmpty() ? "" : " · " + vidPid);
                    unique.putIfAbsent("G|" + rawName, new DeviceInfo(id, CAT_GAMEPAD, rawName, det, "手柄已识别"));
                    continue;
                }
                // 2. Physical Mouse
                if ((src & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
                        || (src & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE) {
                    if (lower.contains("touchscreen") && !external) continue;
                    String det = (external ? "USB/蓝牙鼠标" : "指针设备") + (vidPid.isEmpty() ? "" : " · " + vidPid);
                    unique.putIfAbsent("M|" + rawName, new DeviceInfo(id, CAT_MOUSE, rawName, det, "Raw 透传"));
                    continue;
                }
                // 3. Full Physical Alphabetic Keyboard
                if ((src & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
                        && dev.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
                    String det = (external ? "USB/蓝牙键盘" : "实体键盘") + (vidPid.isEmpty() ? "" : " · " + vidPid);
                    unique.putIfAbsent("K|" + rawName, new DeviceInfo(id, CAT_KEYBOARD, rawName, det, "完整键位"));
                    continue;
                }
                // 4. Active Stylus / Pen
                if ((src & InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS
                        || (src & InputDevice.SOURCE_BLUETOOTH_STYLUS) == InputDevice.SOURCE_BLUETOOTH_STYLUS) {
                    String det = "主动压感手写笔" + (vidPid.isEmpty() ? "" : " · " + vidPid);
                    unique.putIfAbsent("S|" + rawName, new DeviceInfo(id, CAT_STYLUS, rawName, det, "精准笔控"));
                }
            }
        } catch (Throwable ignored) {}

        List<DeviceInfo> out = new ArrayList<>(unique.values());
        Collections.sort(out, (a, b) -> {
            int c = Integer.compare(a.category, b.category);
            return c != 0 ? c : a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    public static boolean isFromExternalKeyboard(KeyEvent event) {
        if (event == null || event.getDeviceId() <= 0) return false;
        InputDevice dev = event.getDevice();
        return dev != null && !dev.isVirtual()
                && (dev.getSources() & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
                && dev.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC;
    }

    public static boolean isFromGamepad(KeyEvent event) {
        if (event == null) return false;
        int src = event.getSource();
        return (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    public static boolean isFromMouseOrStylus(MotionEvent event) {
        if (event == null) return false;
        int src = event.getSource();
        return (src & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
                || (src & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
                || (src & InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS;
    }

    /**
     * Handles physical Bluetooth/USB keyboard events and forwards exact Windows VK codes.
     */
    public boolean handlePhysicalKeyEvent(KeyEvent event, boolean keyboardEnabled, boolean gamepadEnabled) {
        if (event == null) return false;
        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;
        boolean down = (action == KeyEvent.ACTION_DOWN);

        if (gamepadEnabled && isFromGamepad(event)) {
            return handleGamepadKey(event.getKeyCode(), down);
        }
        if (!keyboardEnabled || !isFromExternalKeyboard(event)) return false;

        // Ignore auto-repeat KEY_UP noise; allow smooth key hold repeat on down
        int vk = mapAndroidKeyCodeToWindowsVk(event.getKeyCode());
        if (vk <= 0) return false;
        short keyMap = (short) (0x8000 | (vk & 0xFF));
        StreamInputRouter.sendKeyboardInput(keyMap, (byte) (down ? 0x03 : 0x04), (byte) 0, (byte) 0);
        return true;
    }

    private boolean handleGamepadKey(int keyCode, boolean down) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A:
                StreamInputRouter.sendMouseButton((byte) (down ? 0x07 : 0x08), (byte) 1);
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
                StreamInputRouter.sendMouseButton((byte) (down ? 0x07 : 0x08), (byte) 3);
                return true;
            case KeyEvent.KEYCODE_BUTTON_X:
                sendVk(0x20, down); // Space
                return true;
            case KeyEvent.KEYCODE_BUTTON_Y:
                sendVk(0x45, down); // E
                return true;
            case KeyEvent.KEYCODE_BUTTON_L1:
                sendVk(0xA0, down); // LShift
                return true;
            case KeyEvent.KEYCODE_BUTTON_R1:
                sendVk(0xA2, down); // LCtrl
                return true;
            case KeyEvent.KEYCODE_BUTTON_START:
                sendVk(0x1B, down); // Esc
                return true;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                sendVk(0x09, down); // Tab
                return true;
            default:
                return false;
        }
    }

    /**
     * Handles physical mouse hover, 2D scroll wheel, side buttons, and gamepad sticks/triggers.
     */
    public boolean handleGenericMotionEvent(MotionEvent event, View targetView, int hostW, int hostH,
                                            boolean mouseEnabled, boolean gamepadEnabled) {
        if (event == null) return false;
        int src = event.getSource();

        if (gamepadEnabled && ((src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD)) {
            if (event.getAction() == MotionEvent.ACTION_MOVE) {
                handleGamepadMotion(event);
                return true;
            }
        }

        if (!mouseEnabled || !isFromMouseOrStylus(event)) return false;

        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_HOVER_ENTER) {
            if (targetView != null && targetView.getWidth() > 0 && targetView.getHeight() > 0 && hostW > 0 && hostH > 0) {
                int[] loc = new int[2];
                targetView.getLocationOnScreen(loc);
                float lx = event.getRawX() - loc[0];
                float ly = event.getRawY() - loc[1];
                short mx = (short) Math.max(0, Math.min(hostW - 1, Math.round(lx / targetView.getWidth() * hostW)));
                short my = (short) Math.max(0, Math.min(hostH - 1, Math.round(ly / targetView.getHeight() * hostH)));
                StreamInputRouter.sendMousePosition(mx, my, (short) hostW, (short) hostH);
                return true;
            }
        } else if (action == MotionEvent.ACTION_SCROLL) {
            float vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
            short dy = (short) Math.max(-2400, Math.min(2400, Math.round(vScroll * 120f)));
            short dx = (short) Math.max(-2400, Math.min(2400, Math.round(hScroll * 120f)));
            if (dy != 0 || dx != 0) {
                StreamInputRouter.sendMouseScroll2D(dy, dx);
                return true;
            }
        } else if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            int btnState = event.getButtonState();
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_PRIMARY, (byte) 1);
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_TERTIARY, (byte) 2);
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_SECONDARY, (byte) 3);
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_BACK, (byte) 4);
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_FORWARD, (byte) 5);
            lastHoverButtons = btnState;
            return true;
        }
        return false;
    }

    /**
     * Handles Android API 26+ View.onCapturedPointerEvent (1:1 Raw Gaming Mouse Relative Deltas).
     */
    public boolean handleCapturedPointerEvent(MotionEvent event) {
        if (event == null) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE) {
            short dx = (short) Math.max(-1500, Math.min(1500, Math.round(event.getX())));
            short dy = (short) Math.max(-1500, Math.min(1500, Math.round(event.getY())));
            if (dx != 0 || dy != 0) {
                StreamInputRouter.sendMouseMove(dx, dy);
            }
            return true;
        } else if (action == MotionEvent.ACTION_SCROLL) {
            short dy = (short) Math.max(-2400, Math.min(2400, Math.round(event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 120f)));
            short dx = (short) Math.max(-2400, Math.min(2400, Math.round(event.getAxisValue(MotionEvent.AXIS_HSCROLL) * 120f)));
            if (dy != 0 || dx != 0) StreamInputRouter.sendMouseScroll2D(dy, dx);
            return true;
        } else if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            int btnState = event.getButtonState();
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_PRIMARY, (byte) 1);
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_TERTIARY, (byte) 2);
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_SECONDARY, (byte) 3);
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_BACK, (byte) 4);
            syncMouseButtonBit(btnState, MotionEvent.BUTTON_FORWARD, (byte) 5);
            lastHoverButtons = btnState;
            return true;
        }
        return false;
    }

    /** Handles physical mouse press/drag/release when arriving on normal touch listener (SOURCE_MOUSE). */
    public boolean handleMouseTouchEvent(MotionEvent event, View targetView, int hostW, int hostH) {
        if (event == null || !isFromMouseOrStylus(event)) return false;
        int action = event.getActionMasked();
        if (targetView != null && targetView.getWidth() > 0 && targetView.getHeight() > 0 && hostW > 0 && hostH > 0) {
            int[] loc = new int[2];
            targetView.getLocationOnScreen(loc);
            float lx = event.getRawX() - loc[0];
            float ly = event.getRawY() - loc[1];
            short mx = (short) Math.max(0, Math.min(hostW - 1, Math.round(lx / targetView.getWidth() * hostW)));
            short my = (short) Math.max(0, Math.min(hostH - 1, Math.round(ly / targetView.getHeight() * hostH)));
            StreamInputRouter.sendMousePosition(mx, my, (short) hostW, (short) hostH);
        }
        int btnState = event.getButtonState();
        if (action == MotionEvent.ACTION_DOWN && btnState == 0) {
            btnState = MotionEvent.BUTTON_PRIMARY;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            btnState = 0;
        }
        syncMouseButtonBit(btnState, MotionEvent.BUTTON_PRIMARY, (byte) 1);
        syncMouseButtonBit(btnState, MotionEvent.BUTTON_TERTIARY, (byte) 2);
        syncMouseButtonBit(btnState, MotionEvent.BUTTON_SECONDARY, (byte) 3);
        syncMouseButtonBit(btnState, MotionEvent.BUTTON_BACK, (byte) 4);
        syncMouseButtonBit(btnState, MotionEvent.BUTTON_FORWARD, (byte) 5);
        lastHoverButtons = btnState;
        return true;
    }

    private void syncMouseButtonBit(int newState, int androidMask, byte protoBtn) {
        boolean was = (lastHoverButtons & androidMask) != 0;
        boolean now = (newState & androidMask) != 0;
        if (was != now) {
            StreamInputRouter.sendMouseButton((byte) (now ? 0x07 : 0x08), protoBtn);
        }
    }

    private void handleGamepadMotion(MotionEvent event) {
        float lx = event.getAxisValue(MotionEvent.AXIS_X);
        float ly = event.getAxisValue(MotionEvent.AXIS_Y);
        float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
        float hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        int mask = 0;
        if (ly < -0.35f || hatY < -0.5f) mask |= 1; // W
        if (ly > 0.35f || hatY > 0.5f) mask |= 2;   // S
        if (lx < -0.35f || hatX < -0.5f) mask |= 4; // A
        if (lx > 0.35f || hatX > 0.5f) mask |= 8;   // D

        if (mask != gpHeldMask) {
            syncGpKey(mask, 1, 0x57);
            syncGpKey(mask, 2, 0x53);
            syncGpKey(mask, 4, 0x41);
            syncGpKey(mask, 8, 0x44);
            gpHeldMask = mask;
        }

        float rx = event.getAxisValue(MotionEvent.AXIS_Z);
        float ry = event.getAxisValue(MotionEvent.AXIS_RZ);
        if (Math.abs(rx) < 0.05f && Math.abs(ry) < 0.05f) {
            rx = event.getAxisValue(MotionEvent.AXIS_RX);
            ry = event.getAxisValue(MotionEvent.AXIS_RY);
        }
        gpRightX = Math.abs(rx) > 0.18f ? rx : 0f;
        gpRightY = Math.abs(ry) > 0.18f ? ry : 0f;
        if ((gpRightX != 0f || gpRightY != 0f) && !gpLoopActive) {
            gpLoopActive = true;
            mainHandler.post(gpMouseLoop);
        } else if (gpRightX == 0f && gpRightY == 0f && gpLoopActive) {
            gpLoopActive = false;
            mainHandler.removeCallbacks(gpMouseLoop);
        }

        float rt = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS));
        float lt = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE));
        boolean rPress = rt > 0.35f;
        boolean lPress = lt > 0.35f;
        if (rPress != gpLeftDown) {
            gpLeftDown = rPress;
            StreamInputRouter.sendMouseButton((byte) (rPress ? 0x07 : 0x08), (byte) 1);
        }
        if (lPress != gpRightDown) {
            gpRightDown = lPress;
            StreamInputRouter.sendMouseButton((byte) (lPress ? 0x07 : 0x08), (byte) 3);
        }
    }

    private void syncGpKey(int newMask, int bit, int vk) {
        boolean was = (gpHeldMask & bit) != 0;
        boolean now = (newMask & bit) != 0;
        if (was != now) sendVk(vk, now);
    }

    public void releaseGamepadInputs() {
        gpRightX = 0f; gpRightY = 0f;
        gpLoopActive = false;
        mainHandler.removeCallbacks(gpMouseLoop);
        if (gpHeldMask != 0) {
            if ((gpHeldMask & 1) != 0) sendVk(0x57, false);
            if ((gpHeldMask & 2) != 0) sendVk(0x53, false);
            if ((gpHeldMask & 4) != 0) sendVk(0x41, false);
            if ((gpHeldMask & 8) != 0) sendVk(0x44, false);
            gpHeldMask = 0;
        }
        if (gpLeftDown) { gpLeftDown = false; StreamInputRouter.sendMouseButton((byte) 0x08, (byte) 1); }
        if (gpRightDown) { gpRightDown = false; StreamInputRouter.sendMouseButton((byte) 0x08, (byte) 3); }
    }

    private static void sendVk(int vk, boolean down) {
        StreamInputRouter.sendKeyboardInput((short) (0x8000 | (vk & 0xFF)), (byte) (down ? 0x03 : 0x04), (byte) 0, (byte) 0);
    }

    public static int mapAndroidKeyCodeToWindowsVk(int kc) {
        if (kc >= KeyEvent.KEYCODE_A && kc <= KeyEvent.KEYCODE_Z) return 0x41 + (kc - KeyEvent.KEYCODE_A);
        if (kc >= KeyEvent.KEYCODE_0 && kc <= KeyEvent.KEYCODE_9) return 0x30 + (kc - KeyEvent.KEYCODE_0);
        if (kc >= KeyEvent.KEYCODE_F1 && kc <= KeyEvent.KEYCODE_F12) return 0x70 + (kc - KeyEvent.KEYCODE_F1);
        if (kc >= KeyEvent.KEYCODE_NUMPAD_0 && kc <= KeyEvent.KEYCODE_NUMPAD_9) return 0x60 + (kc - KeyEvent.KEYCODE_NUMPAD_0);

        switch (kc) {
            case KeyEvent.KEYCODE_DEL: return 0x08;           // Backspace
            case KeyEvent.KEYCODE_TAB: return 0x09;           // Tab
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return 0x0D;  // Enter
            case KeyEvent.KEYCODE_ESCAPE: return 0x1B;        // Esc
            case KeyEvent.KEYCODE_SPACE: return 0x20;         // Space
            case KeyEvent.KEYCODE_PAGE_UP: return 0x21;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 0x22;
            case KeyEvent.KEYCODE_MOVE_END: return 0x23;
            case KeyEvent.KEYCODE_MOVE_HOME: return 0x24;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0x25;
            case KeyEvent.KEYCODE_DPAD_UP: return 0x26;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0x27;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0x28;
            case KeyEvent.KEYCODE_SYSRQ: return 0x2C;         // PrintScreen
            case KeyEvent.KEYCODE_INSERT: return 0x2D;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 0x2E;   // Delete
            case KeyEvent.KEYCODE_CAPS_LOCK: return 0x14;
            case KeyEvent.KEYCODE_NUM_LOCK: return 0x90;
            case KeyEvent.KEYCODE_SCROLL_LOCK: return 0x91;
            case KeyEvent.KEYCODE_BREAK: return 0x13;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 0xA0;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return 0xA1;
            case KeyEvent.KEYCODE_CTRL_LEFT: return 0xA2;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return 0xA3;
            case KeyEvent.KEYCODE_ALT_LEFT: return 0xA4;
            case KeyEvent.KEYCODE_ALT_RIGHT: return 0xA5;
            case KeyEvent.KEYCODE_META_LEFT: return 0x5B;     // LWin
            case KeyEvent.KEYCODE_META_RIGHT: return 0x5C;    // RWin
            case KeyEvent.KEYCODE_MENU: return 0x5D;          // Apps
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY: return 0x6A;
            case KeyEvent.KEYCODE_NUMPAD_ADD: return 0x6B;
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return 0x6D;
            case KeyEvent.KEYCODE_NUMPAD_DOT: return 0x6E;
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE: return 0x6F;
            case KeyEvent.KEYCODE_SEMICOLON: return 0xBA;
            case KeyEvent.KEYCODE_EQUALS: return 0xBB;
            case KeyEvent.KEYCODE_COMMA: return 0xBC;
            case KeyEvent.KEYCODE_MINUS: return 0xBD;
            case KeyEvent.KEYCODE_PERIOD: return 0xBE;
            case KeyEvent.KEYCODE_SLASH: return 0xBF;
            case KeyEvent.KEYCODE_GRAVE: return 0xC0;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return 0xDB;
            case KeyEvent.KEYCODE_BACKSLASH: return 0xDC;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return 0xDD;
            case KeyEvent.KEYCODE_APOSTROPHE: return 0xDE;
            case KeyEvent.KEYCODE_VOLUME_MUTE: return 0xAD;
            case KeyEvent.KEYCODE_VOLUME_DOWN: return 0xAE;
            case KeyEvent.KEYCODE_VOLUME_UP: return 0xAF;
            case KeyEvent.KEYCODE_MEDIA_NEXT: return 0xB0;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: return 0xB1;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: return 0xB3;
            default: return 0;
        }
    }
}
