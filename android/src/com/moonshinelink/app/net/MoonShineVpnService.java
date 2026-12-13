package com.moonshinelink.app.net;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;

import com.easytier.jni.EasyTierJNI;
import com.limelight.LimeLog;
import com.moonshinelink.app.MainActivity;

/**
 * Integrated Split-Tunnel L3 Virtual NIC VPN Service for MoonShineLink v6.0:
 * Supports BOTH:
 *   1. Account Mesh Mode (10.144.0.0/16): all PCs & phones logged into the same account auto-discover & connect!
 *   2. Guest 9-digit DeviceId Mode (10.144.88.0/24): direct 1:1 tunnel to a specific PC (10.144.88.1).
 */
public class MoonShineVpnService extends VpnService {
    public static final String ACTION_START = "com.moonshinelink.app.vpn.START";
    public static final String ACTION_START_ACCOUNT = "com.moonshinelink.app.vpn.START_ACCOUNT";
    public static final String ACTION_STOP = "com.moonshinelink.app.vpn.STOP";
    public static final String EXTRA_DEVICE_ID = "device_id";
    public static final String EXTRA_CUSTOM_RELAYS = "custom_relays";
    public static final String EXTRA_NET_NAME = "net_name";
    public static final String EXTRA_NET_SECRET = "net_secret";

    public static final String HOST_VPN_IP = "10.144.88.1";
    public static final String INSTANCE_NAME = P2pTunnelManager.INSTANCE_NAME;

    private static final String CHANNEL_ID = "moonshine_vpn_channel";
    private static final int NOTIF_ID = 5001;
    private static final Object LOCK = new Object();

    private static volatile boolean running = false;
    private static volatile boolean starting = false;
    private static volatile boolean accountMode = false;
    private static volatile String activeDeviceId = "";
    private static volatile String activeNetName = "";
    private static volatile String activeRelaysKey = "";
    private static volatile String clientVirtualIp = "";
    private static volatile String lastError = "";
    private static ParcelFileDescriptor tunInterface = null;

    public static boolean isRunning() {
        return running && tunInterface != null;
    }

    public static boolean isStarting() {
        return starting;
    }

    public static boolean isAccountMode() {
        return running && tunInterface != null && accountMode;
    }

    public static boolean isRunningForAccount(String netName) {
        return running && tunInterface != null && accountMode && netName != null && netName.equals(activeNetName);
    }

    public static boolean isRunningFor(String deviceId) {
        if (!running || tunInterface == null || deviceId == null) return false;
        if (accountMode) return true;
        String clean = deviceId.replaceAll("[^0-9]", "");
        return !clean.isEmpty() && clean.equals(activeDeviceId);
    }

    public static String getActiveDeviceId() { return activeDeviceId; }
    public static String getClientVirtualIp() { return clientVirtualIp; }
    public static String getLastError() { return lastError; }

    public static void startVpn(Context ctx, String deviceId, String customRelays) {
        if (ctx == null || deviceId == null) return;
        String cleanId = deviceId.replaceAll("[^0-9]", "");
        if (cleanId.length() != 9) {
            lastError = "电脑识别码必须为 9 位数字";
            return;
        }
        String effectiveRelays = (customRelays != null && !customRelays.trim().isEmpty())
                ? customRelays
                : P2pTunnelManager.getRelaysForRegion(AccountManager.getRelayRegion(ctx));
        String relaysKey = String.join(",", P2pTunnelManager.parseRelayList(effectiveRelays));
        synchronized (LOCK) {
            if (running && tunInterface != null && !accountMode && cleanId.equals(activeDeviceId) && relaysKey.equals(activeRelaysKey)) {
                return;
            }
            lastError = "";
            starting = true;
        }
        Intent i = new Intent(ctx.getApplicationContext(), MoonShineVpnService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_DEVICE_ID, cleanId);
        i.putExtra(EXTRA_CUSTOM_RELAYS, effectiveRelays);
        if (Build.VERSION.SDK_INT >= 26) ctx.getApplicationContext().startForegroundService(i);
        else ctx.getApplicationContext().startService(i);
    }

    public static void startAccountVpn(Context ctx, String netName, String netSecret, String customRelays) {
        if (ctx == null || netName == null || netName.isEmpty() || netSecret == null || netSecret.isEmpty()) return;
        String effectiveRelays = (customRelays != null && !customRelays.trim().isEmpty())
                ? customRelays
                : P2pTunnelManager.getRelaysForRegion(AccountManager.getRelayRegion(ctx));
        String relaysKey = String.join(",", P2pTunnelManager.parseRelayList(effectiveRelays));
        synchronized (LOCK) {
            if (running && tunInterface != null && accountMode && netName.equals(activeNetName) && relaysKey.equals(activeRelaysKey)) {
                return;
            }
            lastError = "";
            starting = true;
        }
        Intent i = new Intent(ctx.getApplicationContext(), MoonShineVpnService.class);
        i.setAction(ACTION_START_ACCOUNT);
        i.putExtra(EXTRA_NET_NAME, netName);
        i.putExtra(EXTRA_NET_SECRET, netSecret);
        i.putExtra(EXTRA_CUSTOM_RELAYS, effectiveRelays);
        if (Build.VERSION.SDK_INT >= 26) ctx.getApplicationContext().startForegroundService(i);
        else ctx.getApplicationContext().startService(i);
    }

    public static void stopVpn(Context ctx) {
        synchronized (LOCK) {
            running = false;
            starting = false;
            accountMode = false;
            activeDeviceId = "";
            activeNetName = "";
            activeRelaysKey = "";
            clientVirtualIp = "";
            lastError = "";
            teardownCoreLocked();
        }
        if (ctx != null) {
            try {
                ctx.getApplicationContext().stopService(new Intent(ctx.getApplicationContext(), MoonShineVpnService.class));
            } catch (Throwable ignored) {}
        }
    }

    private static String computeStableGuestClientIp(Context ctx) {
        String seed = null;
        try {
            seed = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Throwable ignored) {}
        if (seed == null || seed.isEmpty()) seed = Build.MODEL + Build.DEVICE;
        int hostOctet = 10 + (Math.abs(seed.hashCode()) % 220);
        return "10.144.88." + hostOctet;
    }

    private static void teardownCoreLocked() {
        if (EasyTierJNI.isAvailable()) {
            try { EasyTierJNI.retainNetworkInstance(new String[0]); } catch (Throwable ignored) {}
        }
        if (tunInterface != null) {
            try { Thread.sleep(80); } catch (InterruptedException ignored) {}
            try { tunInterface.close(); } catch (Throwable ignored) {}
            tunInterface = null;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : "";
        if (ACTION_STOP.equals(action)) {
            stopVpn(this);
            stopSelfSafe();
            return START_NOT_STICKY;
        }

        promoteToForeground("正在创建异地低延迟虚拟局域网...");
        final String relays = intent != null ? intent.getStringExtra(EXTRA_CUSTOM_RELAYS) : "";

        if (ACTION_START_ACCOUNT.equals(action)) {
            final String netName = intent != null ? intent.getStringExtra(EXTRA_NET_NAME) : "";
            final String netSecret = intent != null ? intent.getStringExtra(EXTRA_NET_SECRET) : "";
            new Thread(() -> startMeshWorker(true, "", netName, netSecret, relays), "MoonShine-AcctVpnStart").start();
            return START_NOT_STICKY;
        }

        final String devId = intent != null ? intent.getStringExtra(EXTRA_DEVICE_ID) : "";
        if (devId == null || devId.replaceAll("[^0-9]", "").length() != 9) {
            synchronized (LOCK) {
                starting = false;
                running = false;
                lastError = "缺少有效 9 位电脑识别码";
            }
            stopSelfSafe();
            return START_NOT_STICKY;
        }

        new Thread(() -> startMeshWorker(false, devId, "", "", relays), "MoonShine-VpnStart").start();
        return START_NOT_STICKY;
    }

    private void startMeshWorker(boolean isAcct, String rawDevId, String netName, String netSecret, String customRelays) {
        String cleanId = rawDevId != null ? rawDevId.replaceAll("[^0-9]", "") : "";
        String relaysKey = String.join(",", P2pTunnelManager.parseRelayList(customRelays));
        synchronized (LOCK) {
            if (!EasyTierJNI.isAvailable()) {
                lastError = "当前设备架构缺少 EasyTier VPN 内核 (" + EasyTierJNI.getLoadError() + ")";
                running = false;
                starting = false;
                stopSelfSafe();
                return;
            }

            try {
                teardownCoreLocked();
                String clientIp = isAcct ? AccountManager.computeMobileAccountIp(this) : computeStableGuestClientIp(this);
                int prefixLen = isAcct ? 16 : 24;
                String routeNet = isAcct ? "10.144.0.0" : "10.144.88.0";
                String toml = isAcct
                        ? P2pTunnelManager.buildAccountVpnToml(netName, netSecret, clientIp, customRelays)
                        : P2pTunnelManager.buildVpnToml(cleanId, clientIp, customRelays);

                if (EasyTierJNI.parseConfig(toml) != 0) {
                    throw new IllegalStateException("VPN 配置解析失败: " + EasyTierJNI.getLastError());
                }
                if (EasyTierJNI.runNetworkInstance(toml) != 0) {
                    throw new IllegalStateException("VPN 内核启动失败: " + EasyTierJNI.getLastError());
                }

                VpnService.Builder b = new VpnService.Builder();
                b.setSession("月光闪连 VPN (" + clientIp + ")")
                        .addAddress(clientIp, prefixLen)
                        .addRoute(routeNet, prefixLen)
                        .setMtu(1360)
                        .setBlocking(false);
                if (Build.VERSION.SDK_INT >= 29) {
                    b.setMetered(false);
                }

                ParcelFileDescriptor pfd = b.establish();
                if (pfd == null) {
                    throw new IllegalStateException("系统未能建立 VPN 虚拟网卡（请确认已授予 VPN 权限且无其他冲突）");
                }

                int fd = pfd.getFd();
                int fdRes = -1;
                for (int attempt = 0; attempt < 6; attempt++) {
                    fdRes = EasyTierJNI.setTunFd(INSTANCE_NAME, fd);
                    if (fdRes == 0) break;
                    try { Thread.sleep(120); } catch (InterruptedException ignored) { break; }
                }
                if (fdRes != 0) {
                    String errDetail = EasyTierJNI.getLastError();
                    try { pfd.close(); } catch (Throwable ignored) {}
                    throw new IllegalStateException("VPN TUN 网卡句柄注入失败 (" + fdRes + "): " + errDetail);
                }

                tunInterface = pfd;
                clientVirtualIp = clientIp;
                accountMode = isAcct;
                activeDeviceId = isAcct ? "" : cleanId;
                activeNetName = isAcct ? netName : P2pTunnelManager.deriveNetworkName(cleanId);
                activeRelaysKey = relaysKey;
                running = true;
                starting = false;
                lastError = "";

                String note = isAcct
                        ? ("同账号专网在线 · " + clientIp + "/16")
                        : ("VPN 已连接 · " + clientIp + " ↔ " + HOST_VPN_IP);
                LimeLog.info("MoonShineVpnService active: " + note);
                promoteToForeground(note);
            } catch (Throwable t) {
                LimeLog.warning("MoonShineVpnService start failed: " + t.getMessage());
                lastError = t.getMessage() != null ? t.getMessage() : "VPN 启动失败";
                running = false;
                starting = false;
                accountMode = false;
                activeDeviceId = "";
                activeNetName = "";
                activeRelaysKey = "";
                clientVirtualIp = "";
                teardownCoreLocked();
                stopSelfSafe();
            }
        }
    }

    private void stopSelfSafe() {
        try { stopForeground(true); } catch (Throwable ignored) {}
        try { stopSelf(); } catch (Throwable ignored) {}
    }

    private void promoteToForeground(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && nm != null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "月光闪连 VPN 虚拟局域网", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("维持手机与电脑同网段加密连接");
                nm.createNotificationChannel(ch);
            }

            Intent openMain = new Intent(this, MainActivity.class);
            int piFlags = Build.VERSION.SDK_INT >= 23
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, 0, openMain, piFlags);

            Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            nb.setContentTitle("月光闪连 · 异地虚拟局域网 VPN")
                    .setContentText(text)
                    .setSmallIcon(getApplicationInfo().icon)
                    .setOngoing(true)
                    .setContentIntent(pi);

            Notification n = nb.build();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onRevoke() {
        stopVpn(this);
        stopSelfSafe();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        synchronized (LOCK) {
            running = false;
            starting = false;
            accountMode = false;
            activeDeviceId = "";
            activeNetName = "";
            activeRelaysKey = "";
            clientVirtualIp = "";
            teardownCoreLocked();
        }
        super.onDestroy();
    }
}
