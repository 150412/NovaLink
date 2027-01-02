package com.limelight.nvstream.jni;

/**
 * Compile-time protocol constants shared by NovaLink input/video layers.
 * Legacy libmoonlight-core.so JNI bindings were removed in UltraLink v7.1.
 */
public final class MoonBridge {
    private MoonBridge() {}

    public static final int VIDEO_FORMAT_H264 = 0x0001;
    public static final int VIDEO_FORMAT_H265 = 0x0100;
    public static final int VIDEO_FORMAT_H265_MAIN10 = 0x0200;
    public static final int VIDEO_FORMAT_AV1_MAIN8 = 0x1000;
    public static final int VIDEO_FORMAT_AV1_MAIN10 = 0x2000;

    public static final int LI_ERR_UNSUPPORTED = -5501;

    public static final byte LI_TOUCH_EVENT_HOVER       = 0x00;
    public static final byte LI_TOUCH_EVENT_DOWN        = 0x01;
    public static final byte LI_TOUCH_EVENT_UP          = 0x02;
    public static final byte LI_TOUCH_EVENT_MOVE        = 0x03;
    public static final byte LI_TOUCH_EVENT_CANCEL      = 0x04;
    public static final byte LI_TOUCH_EVENT_BUTTON_ONLY = 0x05;
    public static final byte LI_TOUCH_EVENT_HOVER_LEAVE = 0x06;
    public static final byte LI_TOUCH_EVENT_CANCEL_ALL  = 0x07;

    public static final byte LI_CTYPE_XBOX = 0x01;
    public static final short LI_CCAP_ANALOG_TRIGGERS = 0x01;

    public static void sendControllerArrivalEvent(byte controllerNumber, short activeGamepadMask, byte type, int supportedButtonFlags, short capabilities) {}

    public static void sendMultiControllerInput(short controllerNumber, short activeGamepadMask, int buttonFlags,
                                                byte leftTrigger, byte rightTrigger,
                                                short leftStickX, short leftStickY,
                                                short rightStickX, short rightStickY) {}
}
