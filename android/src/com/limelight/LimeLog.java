package com.limelight;

import android.util.Log;

public class LimeLog {
    private static final String TAG = "MoonShineLink";

    public static void info(String msg) {
        Log.i(TAG, msg != null ? msg : "");
    }

    public static void warning(String msg) {
        Log.w(TAG, msg != null ? msg : "");
    }

    public static void severe(String msg) {
        Log.e(TAG, msg != null ? msg : "");
    }
}
