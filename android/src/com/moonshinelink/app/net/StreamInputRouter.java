package com.moonshinelink.app.net;

import com.limelight.nvstream.jni.MoonBridge;

/**
 * Unified low-latency input router: dispatches directly to MoonShineLink v6.0 in-process NativeStreamClient
 * when active, or falls back to legacy MoonBridge.
 */
public final class StreamInputRouter {
    public static volatile NativeStreamClient activeNative = null;

    private StreamInputRouter() {}

    public static void sendMouseMove(short dx, short dy) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendMouseMove(dx, dy);
        } else {
            try { MoonBridge.sendMouseMove(dx, dy); } catch (Throwable ignored) {}
        }
    }

    public static void sendTrackpadMove(short dx, short dy) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendTrackpadMove(dx, dy);
        } else {
            try { MoonBridge.sendMouseMove(dx, dy); } catch (Throwable ignored) {}
        }
    }

    public static void sendMousePosition(short x, short y, short refW, short refH) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendMousePosition(x, y, refW, refH);
        } else {
            try { MoonBridge.sendMousePosition(x, y, refW, refH); } catch (Throwable ignored) {}
        }
    }

    public static void sendMouseButton(byte buttonEvent, byte mouseButton) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            boolean down = (buttonEvent == 0x07);
            nc.sendMouseButton(down, mouseButton);
        } else {
            try { MoonBridge.sendMouseButton(buttonEvent, mouseButton); } catch (Throwable ignored) {}
        }
    }

    public static void sendMouseHighResScroll(short scrollAmount) {
        sendMouseScroll2D(scrollAmount, (short) 0);
    }

    public static void sendMouseScroll2D(short dy, short dx) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendMouseScroll(dy, dx);
        } else if (dy != 0) {
            try { MoonBridge.sendMouseHighResScroll(dy); } catch (Throwable ignored) {}
        }
    }

    public static void sendTrackpadGesture(byte action, short param1, byte param2) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendTrackpadGesture(action, param1, param2);
            return;
        }
        // Fallback for legacy MoonBridge
        try {
            switch (action) {
                case 10: // Win + Tab
                    sendFallbackShortcut((short) 0x09, (byte) 0x08);
                    break;
                case 11: // Win + D
                    sendFallbackShortcut((short) 0x44, (byte) 0x08);
                    break;
                case 12: // Ctrl + Win + Right
                    sendFallbackShortcut((short) 0x27, (byte) 0x0A);
                    break;
                case 13: // Ctrl + Win + Left
                    sendFallbackShortcut((short) 0x25, (byte) 0x0A);
                    break;
                case 14: // Win + S
                    sendFallbackShortcut((short) 0x53, (byte) 0x08);
                    break;
                case 15: // Win + N
                    sendFallbackShortcut((short) 0x4E, (byte) 0x08);
                    break;
                case 16: // Win + A
                    sendFallbackShortcut((short) 0x41, (byte) 0x08);
                    break;
            }
        } catch (Throwable ignored) {}
    }

    private static void sendFallbackShortcut(short vk, byte modifier) {
        short keyMap = (short) (0x8000 | (vk & 0xFF));
        MoonBridge.sendKeyboardInput(keyMap, (byte) 0x03, modifier, (byte) 0);
        MoonBridge.sendKeyboardInput(keyMap, (byte) 0x04, modifier, (byte) 0);
    }

    public static void sendKeyboardInput(short keyMap, byte keyDirection, byte modifier, byte flags) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            boolean down = (keyDirection == 0x03);
            if (down && modifier != 0) {
                if ((modifier & 0x01) != 0) nc.sendKeyboard((short) 0x10, true);
                if ((modifier & 0x02) != 0) nc.sendKeyboard((short) 0x11, true);
                if ((modifier & 0x04) != 0) nc.sendKeyboard((short) 0x12, true);
                if ((modifier & 0x08) != 0) nc.sendKeyboard((short) 0x5B, true);
            }
            nc.sendKeyboard(keyMap, down);
            if (!down && modifier != 0) {
                if ((modifier & 0x08) != 0) nc.sendKeyboard((short) 0x5B, false);
                if ((modifier & 0x04) != 0) nc.sendKeyboard((short) 0x12, false);
                if ((modifier & 0x02) != 0) nc.sendKeyboard((short) 0x11, false);
                if ((modifier & 0x01) != 0) nc.sendKeyboard((short) 0x10, false);
            }
        } else {
            try { MoonBridge.sendKeyboardInput(keyMap, keyDirection, modifier, flags); } catch (Throwable ignored) {}
        }
    }

    public static void sendUtf8Text(String text) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendUnicodeText(text);
        } else {
            try { MoonBridge.sendUtf8Text(text); } catch (Throwable ignored) {}
        }
    }

    public static int sendTouchEvent(byte type, int pointerId, float x, float y, float pressure, float major, float minor, short rotation) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendTouchEvent(type, pointerId, x, y, pressure);
            return 0;
        }
        try {
            return MoonBridge.sendTouchEvent(type, pointerId, x, y, pressure, major, minor, rotation);
        } catch (Throwable ignored) {
            return MoonBridge.LI_ERR_UNSUPPORTED;
        }
    }

    public static void sendReleaseAll() {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendReleaseAll();
        }
    }
}
