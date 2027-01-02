package com.moonshinelink.app.net;

import com.limelight.nvstream.jni.MoonBridge;

/**
 * Unified low-latency input router dispatching directly to NovaLink UltraLink v8 NativeStreamClient.
 */
public final class StreamInputRouter {
    public static volatile NativeStreamClient activeNative = null;

    private StreamInputRouter() {}

    public static void sendMouseMove(short dx, short dy) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendMouseMove(dx, dy);
        }
    }

    public static void sendTrackpadMove(short dx, short dy) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendTrackpadMove(dx, dy);
        }
    }

    public static void sendMousePosition(short x, short y, short refW, short refH) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendMousePosition(x, y, refW, refH);
        }
    }

    public static void sendMouseButton(byte buttonEvent, byte mouseButton) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            boolean down = (buttonEvent == 0x07);
            nc.sendMouseButton(down, mouseButton);
        }
    }

    public static void sendMouseHighResScroll(short scrollAmount) {
        sendMouseScroll2D(scrollAmount, (short) 0);
    }

    public static void sendMouseScroll2D(short dy, short dx) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendMouseScroll(dy, dx);
        }
    }

    public static void sendTrackpadGesture(byte action, short param1, byte param2) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendTrackpadGesture(action, param1, param2);
        }
    }

    /**
     * Dispatches a keyboard event. When {@code modifier != 0}, this represents a one-shot
     * shortcut chord (press modifiers before key DOWN, release after key UP). Regular held
     * virtual modifier keys pass {@code modifier == 0} so releasing a non-modifier key never
     * cancels a held Shift/Ctrl/Alt/Win modifier.
     */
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
        }
    }

    public static void sendUtf8Text(String text) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendUnicodeText(text);
        }
    }

    public static int sendTouchEvent(byte type, int pointerId, float x, float y, float pressure, float major, float minor, short rotation) {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendTouchEvent(type, pointerId, x, y, pressure);
            return 0;
        }
        return MoonBridge.LI_ERR_UNSUPPORTED;
    }

    public static void sendReleaseAll() {
        NativeStreamClient nc = activeNative;
        if (nc != null && nc.isConnected()) {
            nc.sendReleaseAll();
        }
    }
}
