package com.easytier.jni;

import com.limelight.LimeLog;

public class EasyTierJNI {
    private static boolean available = false;
    private static String loadError = "";

    static {
        try {
            System.loadLibrary("easytier_android_jni");
            available = true;
        } catch (Throwable t) {
            available = false;
            loadError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            LimeLog.warning("EasyTier JNI unavailable on this ABI: " + loadError);
        }
    }

    public static boolean isAvailable() {
        return available;
    }

    public static String getLoadError() {
        return loadError;
    }

    public static native int setTunFd(String instName, int fd);

    public static native int parseConfig(String config);

    public static native int runNetworkInstance(String config);

    public static native int retainNetworkInstance(String[] instanceNames);

    public static native String collectNetworkInfos();

    public static native String getLastError();
}
