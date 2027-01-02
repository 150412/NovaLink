package com.moonshinelink.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowMetrics;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.limelight.nvstream.protocol.GameStreamHttp;
import com.moonshinelink.app.model.HostEndpoint;
import com.moonshinelink.app.net.LanScanner;
import com.moonshinelink.app.net.SavedHostsStore;
import com.moonshinelink.app.net.ScreenWallStreamClient;
import com.moonshinelink.app.net.UltraLinkProtocol;
import com.moonshinelink.app.net.WanDirectClient;
import com.moonshinelink.app.net.WanPresenceMonitor;
import com.moonshinelink.app.net.WolSender;
import com.moonshinelink.app.ui.DisplayScaleHelper;
import com.moonshinelink.app.ui.I18n;
import com.moonshinelink.app.ui.LiquidDropletBar;
import com.moonshinelink.app.ui.LiquidGlassDialog;
import com.moonshinelink.app.ui.StreamIcons;
import com.moonshinelink.app.ui.TogglePillView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * MoonShineLink v6.0.6 Android MainActivity
 * Clean NetEase UU Remote Minimalist Style:
 *   - 4-Tab Bottom Nav: 我的设备 / 异地组网 / 远程协助 / 我的
 *   - Tab 0 ("可控设备"): Collapsible 在线设备 & 离线设备 horizontal preview cards
 *   - Device Detail Overlay: 16:9 Live Preview with "进入桌面 >", 4-action strip (文件传输 | 观看模式 | 终端 | 更多), and dashed "快速启动" panel
 */
public class MainActivity extends Activity {
    private static final int REQ_QR = 2001;
    private static final int REQ_PICK_FILE = 2002;
    private static final int REQ_STREAM = 2003;
    private static final int REQ_PICK_COVER = 2004;
    private static final String PREFS = DisplayScaleHelper.PREFS;

    private boolean darkTheme = false;
    private int cBg, cCard, cSubCard, cPillBg, cBorder, cText, cSubText, cAccent, cAccentDark, cAccentSoft, cInput, cNavBg;

    private int qualityLevel = 0;
    private int defaultStreamFps = 120;
    private boolean p2pSmartOpt = true;
    private int p2pBitrateMbps = 16;
    private int scaleMode = StreamActivity.SCALE_STRETCH_FILL;
    private int inputMode = StreamActivity.INPUT_TRACKPAD;
    private android.window.OnBackInvokedCallback backInvokedCallback;
    private long lastBackExitMs = 0L;
    private boolean closingApp = false;
    private boolean preferHevc = true;
    private boolean showHud = true;
    private boolean audioEnabled = true;
    private boolean autoReconnect = true;
    private boolean screenWallEnabled = true;
    private boolean activityForeground = false;
    private int currentTab = 0;

    private boolean onlineSectionExpanded = true;
    private boolean offlineSectionExpanded = true;

    private int phoneNativeW = 2400;
    private int phoneNativeH = 1088;
    private float builtWithDensity = 0f;

    private final List<HostEndpoint> discoveredHosts = new ArrayList<>();
    private final WanPresenceMonitor wanPresenceMonitor = new WanPresenceMonitor(() -> runOnUiThread(this::onWanPresenceUpdated));
    private final Map<String, ImageView> deviceThumbViews = new HashMap<>();
    private final Map<String, TextView> deviceLiveBadgeViews = new HashMap<>();
    private final Map<String, ImageView> wallThumbViews = new HashMap<>();
    private final Map<String, TextView> wallBadgeViews = new HashMap<>();
    private final Map<String, String> deviceRouteLabelMap = new HashMap<>();
    private final ScreenWallStreamClient screenWallClient = new ScreenWallStreamClient(new ScreenWallStreamClient.FrameListener() {
        @Override
        public void onFrame(String stableKey, Bitmap frame, int liveFps, int kbps, int width, int height) {
            if (closingApp || !activityForeground || frame == null) return;
            ImageView iv = deviceThumbViews.get(stableKey);
            if (iv != null) iv.setImageBitmap(frame);
            ImageView wiv = wallThumbViews.get(stableKey);
            if (wiv != null) wiv.setImageBitmap(frame);
            if (detailOverlay != null && detailOverlay.getVisibility() == View.VISIBLE
                    && detailDevice != null && detailHeroImage != null
                    && stableKey.equals(detailDevice.stableKey())) {
                detailHeroImage.setImageBitmap(frame);
            }
            String resTag = ScreenWallStreamClient.formatResolutionTag(width, height);
            String bw = ScreenWallStreamClient.formatThroughput(kbps);
            String activeRoute = screenWallClient.getActiveRouteHint(stableKey);
            String route = (activeRoute != null && !activeRoute.isEmpty()) ? activeRoute : deviceRouteLabelMap.get(stableKey);
            String rt = (route != null && !route.isEmpty()) ? (" · " + route) : "";
            TextView badge = deviceLiveBadgeViews.get(stableKey);
            if (badge != null) {
                String nextBadge = "LIVE " + liveFps + "fps · " + resTag + rt;
                if (!nextBadge.contentEquals(badge.getText())) badge.setText(nextBadge);
            }
            TextView wBadge = wallBadgeViews.get(stableKey);
            if (wBadge != null) {
                String nextWBadge = ("grid2".equals(wallLayoutMode) || bw.isEmpty())
                        ? ("LIVE " + liveFps + "fps · " + resTag + rt)
                        : ("LIVE " + liveFps + "fps · " + resTag + " · " + bw + rt);
                if (!nextWBadge.contentEquals(wBadge.getText())) wBadge.setText(nextWBadge);
            }
        }

        @Override
        public void onStateChanged(String stableKey, boolean live) {
            if (closingApp || !activityForeground) return;
            String route = deviceRouteLabelMap.get(stableKey);
            TextView badge = deviceLiveBadgeViews.get(stableKey);
            if (badge != null && !live && route != null && !route.isEmpty()) {
                badge.setText(route);
            }
            TextView wBadge = wallBadgeViews.get(stableKey);
            if (wBadge != null && !live) {
                if (wallPaused) {
                    wBadge.setText(I18n.t("已暂停"));
                } else {
                    wBadge.setText(route != null && !route.isEmpty() ? route : I18n.t("在线"));
                }
            }
        }
    });
    private final Map<String, Bitmap> customCoverCache = new HashMap<>();
    private String pendingCoverKey = null;
    private final List<String> recentTransferLogs = new ArrayList<>();
    private HostEndpoint activeTransferHost = null;
    private PullToRefreshLayout devicesPullRefresh;
    private PullToRefreshLayout wallPullRefresh;

    // Main Shell & 5 Tabs (设备 / 屏幕墙 / 直连 / 文件 / 设置)
    private FrameLayout rootStack;
    private LinearLayout mainShell;
    private View tabPage0, tabPage1, tabPage2, tabPage3, tabPage4;
    private final LinearLayout[] navItems = new LinearLayout[5];
    private final FrameLayout[] navIconCapsules = new FrameLayout[5];
    private final ImageView[] navIconViews = new ImageView[5];
    private final TextView[] navLabels = new TextView[5];
    private LiquidDropletBar bottomNavFlowBar;
    private TextView lblDirectIdBigDisplay;
    private View directIdCursorView;
    private final Handler uiBlinkHandler = new Handler(Looper.getMainLooper());
    private Runnable cursorBlinkRunnable;
    private boolean uiReadyForAnim = false;

    // Tab 1 (Dedicated Multi-Quality & Multi-FPS Live Screen Wall with 3 Switchable Layouts)
    private String wallLayoutMode = "grid2"; // single | grid2 | list
    private String wallQualityMode = ScreenWallStreamClient.QUALITY_STANDARD; // low | standard | high | ultra
    private int wallTargetFps = 30; // 5 | 15 | 30 | 60
    private boolean wallPaused = false;
    private LinearLayout wallContentContainer;
    private TextView lblWallEyebrow, lblWallCountBadge, lblWallEmptyHint;
    private TextView lblWallQualPillVal, lblWallFpsPillVal, btnWallPauseOrb;
    private final TextView[] wallLayoutBtns = new TextView[3];

    // Tab 0 (可控设备)
    private TextView lblOnlineHeader, lblOfflineHeader;
    private ImageView ivOnlineChev, ivOfflineChev;
    private LinearLayout onlineDevicesContainer, offlineDevicesContainer;
    private TextView lblEmptyDevicesHint;

    // Device Detail Overlay (Screenshot 4)
    private LinearLayout detailOverlay;
    private HostEndpoint detailDevice = null;
    private boolean detailDeviceOnline = false;
    private TextView lblDetailStatusText, lblDetailTitle;
    private View detailStatusDot;
    private LinearLayout detailStatusPill;
    private ImageView detailHeroImage;
    private LinearLayout detailQuickLaunchContainer;

    // Tab 1 (UltraLink v7 零VPN 异地直连)
    private EditText inputTunnelHost, inputAuthCode, inputCustomRelay;
    private TextView lblVpnCardStatus;
    private Button btnVpnToggle, btnVpnConnectNow;
    private volatile String cachedLocalIpv6 = "";

    // Tab 2 (远程协助 & 文件传输)
    private TextView lblTransferTarget, lblTransferStatus;
    private LinearLayout transferProgressCard;
    private TextView lblTransferProgTitle, lblTransferProgDetail;
    private ProgressBar pbTransferProgress;
    private LinearLayout pcSharedFilesPanel, transferLogPanel;

    // Tab 3 (我的)
    private TextView lblRowQualityVal, lblRowTouchVal, lblRowScaleVal;
    private TextView lblRowStreamFpsVal, lblRowWallQualityVal, lblRowWallFpsVal;
    private TogglePillView swP2pSmart, swScreenWall, swHevc, swHaptic, swAudio, swHud, swReconnect, swDark;

    private final Handler vpnUiHandler = new Handler(Looper.getMainLooper());
    private final Runnable vpnUiTickRunnable = new Runnable() {
        @Override
        public void run() {
            refreshVpnCardUi();
            vpnUiHandler.postDelayed(this, 3000);
        }
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(DisplayScaleHelper.wrapContext(newBase));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (DisplayScaleHelper.sanitizeActivityMetrics(this) || hasDensityDrifted()) {
            buildUi();
            renderControllableDevices();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityForeground = true;
        I18n.init(this);
        syncPreferencesFromStore();
        if (DisplayScaleHelper.sanitizeActivityMetrics(this) || hasDensityDrifted()) {
            buildUi();
        } else {
            refreshSettingsWidgets();
        }
        renderControllableDevices();
        refreshVpnCardUi();
        wanPresenceMonitor.start(SavedHostsStore.loadAll(this));
        syncScreenWallStreams();
        new Thread(() -> {
            cachedLocalIpv6 = WanDirectClient.detectLocalGlobalIpv6();
            runOnUiThread(this::refreshVpnCardUi);
        }, "MS7-Ipv6Check").start();
        vpnUiHandler.removeCallbacks(vpnUiTickRunnable);
        vpnUiHandler.post(vpnUiTickRunnable);
    }

    @Override
    protected void onPause() {
        activityForeground = false;
        vpnUiHandler.removeCallbacks(vpnUiTickRunnable);
        wanPresenceMonitor.stop();
        screenWallClient.stopAll();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        activityForeground = false;
        vpnUiHandler.removeCallbacks(vpnUiTickRunnable);
        uiBlinkHandler.removeCallbacksAndMessages(null);
        wanPresenceMonitor.stop();
        screenWallClient.stopAll();
        if (Build.VERSION.SDK_INT >= 33 && backInvokedCallback != null) {
            try { getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback); } catch (Throwable ignored) {}
            backInvokedCallback = null;
        }
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBackNavigation();
    }

    private void handleBackNavigation() {
        if (closingApp) return;
        if (detailOverlay != null && detailOverlay.getVisibility() == View.VISIBLE) {
            closeDeviceDetail();
            return;
        }
        if (currentTab != 0) {
            switchTab(0);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackExitMs < 1800) {
            finishWithCloseAnimation();
        } else {
            lastBackExitMs = now;
            Toast.makeText(this, I18n.t("再按一次返回退出 NovaLink"), Toast.LENGTH_SHORT).show();
        }
    }

    @SuppressWarnings("deprecation")
    private void finishWithCloseAnimation() {
        if (closingApp) return;
        closingApp = true;
        if (rootStack != null) {
            rootStack.animate().cancel();
            rootStack.animate().withLayer()
                    .scaleX(0.95f).scaleY(0.95f).alpha(0f)
                    .setDuration(160)
                    .setInterpolator(new android.view.animation.PathInterpolator(0.4f, 0f, 1f, 1f))
                    .withEndAction(() -> {
                        finish();
                        overridePendingTransition(0, R.anim.app_close_exit);
                    }).start();
        } else {
            finish();
            overridePendingTransition(0, R.anim.app_close_exit);
        }
    }

    private boolean hasDensityDrifted() {
        float cur = getResources().getDisplayMetrics().density;
        return builtWithDensity > 0.1f && Math.abs(cur - builtWithDensity) > 0.12f;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DisplayScaleHelper.sanitizeActivityMetrics(this);
        I18n.init(this);
        detectPhoneNativeLandscapeResolution();
        syncPreferencesFromStore();

        applyThemePalette();
        buildUi();
        if (rootStack != null) {
            rootStack.setAlpha(0f);
            rootStack.setScaleX(0.965f);
            rootStack.setScaleY(0.965f);
            rootStack.post(() -> rootStack.animate().withLayer().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(220).setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)).start());
        }
        if (Build.VERSION.SDK_INT >= 33) {
            backInvokedCallback = this::handleBackNavigation;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCallback);
        }
        renderControllableDevices();
        handleDeepLink(getIntent());
        scanLanHosts();
    }

    private void syncPreferencesFromStore() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        darkTheme = sp.getBoolean("dark_theme_v2", true);
        qualityLevel = Math.max(0, Math.min(3, sp.getInt("quality_level", 0)));
        defaultStreamFps = Math.max(30, Math.min(120, sp.getInt("stream_fps", 120)));
        p2pSmartOpt = sp.getBoolean("p2p_smart_opt", true);
        p2pBitrateMbps = Math.max(4, Math.min(50, sp.getInt("p2p_bitrate_mbps", 16)));
        scaleMode = sp.getInt("scale_mode", StreamActivity.SCALE_STRETCH_FILL);
        int rawInputMode = sp.getInt("input_mode", StreamActivity.INPUT_TRACKPAD);
        inputMode = (rawInputMode == StreamActivity.INPUT_NATIVE_TOUCH)
                ? StreamActivity.INPUT_NATIVE_TOUCH : StreamActivity.INPUT_TRACKPAD;
        preferHevc = sp.getBoolean("prefer_hevc", true);
        showHud = sp.getBoolean("show_hud", true);
        audioEnabled = sp.getBoolean("audio_enabled", true);
        autoReconnect = sp.getBoolean("auto_reconnect", true);
        screenWallEnabled = sp.getBoolean("screen_wall_enabled", true);
        String savedWallLayout = sp.getString("android_wall_layout", "grid2");
        if ("single".equals(savedWallLayout) || "grid2".equals(savedWallLayout) || "list".equals(savedWallLayout)) {
            wallLayoutMode = savedWallLayout;
        } else {
            wallLayoutMode = "grid2";
        }
        wallQualityMode = ScreenWallStreamClient.normalizeQuality(
                sp.getString("android_wall_quality", ScreenWallStreamClient.QUALITY_STANDARD));
        int savedWallFps = sp.getInt("android_wall_fps", 30);
        wallTargetFps = (savedWallFps == 5 || savedWallFps == 15 || savedWallFps == 60) ? savedWallFps : 30;
    }

    private static String wallQualityShortName(String q) {
        String norm = ScreenWallStreamClient.normalizeQuality(q);
        if (ScreenWallStreamClient.QUALITY_LOW.equals(norm)) return I18n.t("流畅 360P");
        if (ScreenWallStreamClient.QUALITY_HIGH.equals(norm)) return I18n.t("高清 720P");
        if (ScreenWallStreamClient.QUALITY_ULTRA.equals(norm)) return I18n.t("超清 1080P");
        return I18n.t("标清 540P");
    }

    private static String wallQualityResCode(String q) {
        String norm = ScreenWallStreamClient.normalizeQuality(q);
        if (ScreenWallStreamClient.QUALITY_LOW.equals(norm)) return "360P";
        if (ScreenWallStreamClient.QUALITY_HIGH.equals(norm)) return "720P";
        if (ScreenWallStreamClient.QUALITY_ULTRA.equals(norm)) return "1080P";
        return "540P";
    }

    private static String qualityLevelName(int level) {
        switch (level) {
            case 0: return "原画";
            case 1: return "高清";
            case 2: return "清晰";
            default: return "流畅";
        }
    }

    private String getInputModeShortName(int mode) {
        if (mode == StreamActivity.INPUT_NATIVE_TOUCH) return "原生多点";
        return "触控板";
    }

    private void applyThemePalette() {
        if (darkTheme) {
            // Apple HIG Dark Semantic Palette (True black canvas + elevated graphite cards + System Blue Dark)
            cBg = 0xFF0A0C11;
            cCard = 0xFF121621;
            cSubCard = 0xFF0E121B;
            cPillBg = 0x1AFFFFFF;
            cBorder = 0x30E8C684;
            cText = 0xFFF4F5F8;
            cSubText = 0xFF8E96A4;
            cAccent = 0xFFE8C684;
            cAccentDark = 0xFFF5DAA2;
            cAccentSoft = 0x26E8C684;
            cInput = 0xFF0E121B;
            cNavBg = 0xE6141824;
        } else {
            // Apple HIG Light Semantic Palette (System Grouped #F2F2F7 + Pure White Cards + System Blue #007AFF)
            cBg = 0xFFF5F3EE;
            cCard = 0xFFFFFFFF;
            cSubCard = 0xFFF0ECE4;
            cPillBg = 0x121E2028;
            cBorder = 0x2CB8862E;
            cText = 0xFF161A22;
            cSubText = 0xFF5E6472;
            cAccent = 0xFFB8862E;
            cAccentDark = 0xFF986B20;
            cAccentSoft = 0x1DB8862E;
            cInput = 0xFFF1EDE5;
            cNavBg = 0xF0FCFBF8;
        }
    }

    private void attachPressSpring(View v, float pressedScale) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return false;
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(pressedScale).scaleY(pressedScale).alpha(0.92f)
                        .setDuration(80).setInterpolator(new DecelerateInterpolator()).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(180).setInterpolator(new OvershootInterpolator(1.35f)).start();
            }
            return false;
        });
    }

    @SuppressWarnings("deprecation")
    private void detectPhoneNativeLandscapeResolution() {
        int rawW = 2400;
        int rawH = 1080;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                WindowMetrics wm = getWindowManager().getMaximumWindowMetrics();
                rawW = Math.max(wm.getBounds().width(), wm.getBounds().height());
                rawH = Math.min(wm.getBounds().width(), wm.getBounds().height());
            } else {
                Display d = getWindowManager().getDefaultDisplay();
                Point p = new Point();
                d.getRealSize(p);
                rawW = Math.max(p.x, p.y);
                rawH = Math.min(p.x, p.y);
            }
        } catch (Throwable ignored) {}

        double targetAspect = (double) rawW / Math.max(1, rawH);
        int cappedH = Math.min(rawH, 1440);
        int bestH = Math.max(480, (cappedH / 8) * 8);
        int bestW = Math.max(640, ((int) Math.round(bestH * targetAspect) / 8) * 8);
        phoneNativeW = bestW;
        phoneNativeH = bestH;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDeepLink(intent);
    }

    private void handleDeepLink(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data != null && "moonshine".equalsIgnoreCase(data.getScheme())) {
            HostEndpoint ep = HostEndpoint.parseQrOrUrl(data.toString());
            if (ep != null) {
                activeTransferHost = ep;
                launchStream(ep);
            }
        }
    }

    private void buildUi() {
        builtWithDensity = getResources().getDisplayMetrics().density;

        rootStack = new FrameLayout(this);
        rootStack.setBackground(new AmbientSurfaceDrawable(darkTheme));

        // Floating-Dock Spatial Shell (content glides cleanly behind the floating liquid-glass capsule!)
        FrameLayout spatialShell = new FrameLayout(this);
        spatialShell.setBackgroundColor(Color.TRANSPARENT);
        mainShell = new LinearLayout(this);
        mainShell.setOrientation(LinearLayout.VERTICAL);
        mainShell.setBackgroundColor(Color.TRANSPARENT);

        FrameLayout contentFrame = new FrameLayout(this);
        tabPage0 = buildMyDevicesTab();
        tabPage1 = buildScreenWallTab();
        tabPage2 = buildRemoteVpnTab();
        tabPage3 = buildAssistAndTransferTab();
        tabPage4 = buildProfileSettingsTab();
        contentFrame.addView(tabPage0);
        contentFrame.addView(tabPage1);
        contentFrame.addView(tabPage2);
        contentFrame.addView(tabPage3);
        contentFrame.addView(tabPage4);
        mainShell.addView(contentFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        spatialShell.addView(mainShell, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating Liquid-Glass Capsule Navigation Dock (Image 1 Exact Style + Flowing Cyan Water-Droplet Bridge!)
        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setBackgroundColor(Color.TRANSPARENT);
        bottomWrap.setClipChildren(false);
        bottomWrap.setClipToPadding(false);
        bottomWrap.setPadding(dp(12), dp(4), dp(12), dp(12));

        bottomNavFlowBar = new LiquidDropletBar(this, true, darkTheme);
        bottomNavFlowBar.setBackground(new FloatingGlassDrawable(cNavBg, darkTheme, dp(32)));
        bottomNavFlowBar.setElevation(0f);
        bottomNavFlowBar.setPadding(dp(5), dp(5.5f), dp(5), dp(5.5f));

        final int[] navIconKinds = { StreamIcons.DEVICES_DUAL, StreamIcons.WINDOWS, StreamIcons.CLOUD, StreamIcons.FILE_XFER, StreamIcons.USER_CHECK };
        final String[] labels = { "设备", "屏幕墙", "直连", "文件", "设置" };
        for (int i = 0; i < 5; i++) {
            final int tabIdx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(2), dp(6f), dp(2), dp(6f));
            attachPressSpring(item, 0.92f);
            item.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                switchTab(tabIdx);
            });

            FrameLayout capsule = new FrameLayout(this);
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(StreamIcons.create(navIconKinds[i], cSubText, dp(19)));
            capsule.addView(iv, new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER));

            TextView lb = new TextView(this);
            lb.setText(labels[i]);
            lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
            lb.setSingleLine(true);
            lb.setEllipsize(TextUtils.TruncateAt.END);
            lb.setLetterSpacing(0.01f);
            lb.setGravity(Gravity.CENTER);
            lb.setPadding(0, dp(2), 0, 0);

            item.addView(capsule, new LinearLayout.LayoutParams(dp(36), dp(22)));
            item.addView(lb);
            navItems[i] = item;
            navIconCapsules[i] = capsule;
            navIconViews[i] = iv;
            navLabels[i] = lb;
            bottomNavFlowBar.addItem(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        bottomWrap.addView(bottomNavFlowBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        spatialShell.addView(bottomWrap, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        rootStack.addView(spatialShell, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Luxury Device Control Sheet Overlay
        detailOverlay = buildDeviceDetailOverlay();
        detailOverlay.setVisibility(View.GONE);
        rootStack.addView(detailOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(rootStack);
        DisplayScaleHelper.applyEdgeToEdge(this, darkTheme, rootStack, mainShell, bottomWrap, detailOverlay);
        uiReadyForAnim = false;
        switchTab(currentTab);
        uiReadyForAnim = true;
        I18n.localizeViewTree(rootStack);
    }

    private void switchTab(int idx) {
        if (idx < 0 || idx > 4) idx = 0;
        int prevTab = currentTab;
        boolean animate = uiReadyForAnim && prevTab != idx;
        currentTab = idx;
        View[] pages = { tabPage0, tabPage1, tabPage2, tabPage3, tabPage4 };
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] == null) continue;
            pages[i].animate().cancel();
            if (i == idx) {
                pages[i].setVisibility(View.VISIBLE);
                if (animate) {
                    float startX = (idx > prevTab) ? dp(18) : -dp(18);
                    pages[i].setTranslationX(startX);
                    pages[i].setScaleX(0.985f);
                    pages[i].setScaleY(0.985f);
                    pages[i].setAlpha(0f);
                    pages[i].animate().withLayer().translationX(0f).scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(230).setInterpolator(new android.view.animation.PathInterpolator(0.16f, 1f, 0.3f, 1f)).start();
                } else {
                    pages[i].setTranslationX(0f);
                    pages[i].setScaleX(1f);
                    pages[i].setScaleY(1f);
                    pages[i].setAlpha(1f);
                }
            } else {
                pages[i].setVisibility(View.GONE);
                pages[i].setTranslationX(0f);
                pages[i].setScaleX(1f);
                pages[i].setScaleY(1f);
                pages[i].setAlpha(1f);
            }
        }
        if (bottomNavFlowBar != null) {
            bottomNavFlowBar.selectIndex(idx, animate);
        }
        final int[] navIconKinds = { StreamIcons.DEVICES_DUAL, StreamIcons.WINDOWS, StreamIcons.CLOUD, StreamIcons.FILE_XFER, StreamIcons.USER_CHECK };
        for (int i = 0; i < 5; i++) {
            boolean active = (i == idx);
            int iconCol = active ? (darkTheme ? 0xFFF0FDFA : Color.WHITE) : cSubText;
            int lblCol = active ? (darkTheme ? 0xFFF0FDFA : Color.WHITE) : cSubText;
            if (navItems[i] != null) {
                navItems[i].setBackground(null);
            }
            if (navIconCapsules[i] != null) {
                navIconCapsules[i].setBackground(null);
                if (active && animate) {
                    navIconCapsules[i].animate().cancel();
                    navIconCapsules[i].setScaleX(0.84f);
                    navIconCapsules[i].setScaleY(1.12f);
                    navIconCapsules[i].animate().withLayer().scaleX(1f).scaleY(1f)
                            .setDuration(280).setInterpolator(new OvershootInterpolator(2.0f)).start();
                }
            }
            if (navIconViews[i] != null) navIconViews[i].setImageDrawable(StreamIcons.create(navIconKinds[i], iconCol, dp(18)));
            if (navLabels[i] != null) {
                navLabels[i].setTextColor(lblCol);
                navLabels[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
        if (idx == 0) {
            renderControllableDevices();
        } else if (idx == 1) {
            renderScreenWallPage(false);
        } else {
            screenWallClient.stopAll();
        }
        if (idx == 3) refreshTransferPcFiles();
        if (idx == 4) refreshSettingsWidgets();
    }

    // ==================== TAB 0: 星驰工作台 (Flagship Hero Spotlight + 1-Tap Direct Connect) ====================

    private View buildMyDevicesTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(104));

        // Image 1 Left Phone Header: Bold Champagne-Gold "NovaLink" + Glass Orbs
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.setPadding(dp(2), dp(6), dp(2), dp(12));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("NovaLink");
        tvTitle.setTextColor(darkTheme ? 0xFFE8C684 : 0xFFB8862E);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setLetterSpacing(-0.02f);
        titleCol.addView(tvTitle);
        headRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 44dp Circular Liquid Glass Refresh Button (HIG §12.2 minimum touch target)
        final FrameLayout refreshOrb = makeGlassIconOrb(StreamIcons.DEVICES_DUAL, cText);
        refreshOrb.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                v.animate().rotationBy(360f).setDuration(420)
                        .setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)).start();
            }
            scanLanHosts();
            Toast.makeText(this, "正在扫描在线电脑...", Toast.LENGTH_SHORT).show();
        });
        headRow.addView(refreshOrb, new LinearLayout.LayoutParams(dp(44), dp(44)));

        // 44dp Circular Liquid Glass QR Scan Button
        FrameLayout scanOrb = makeGlassIconOrb(StreamIcons.SCAN, cAccent);
        scanOrb.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            startActivityForResult(new Intent(this, QrScanActivity.class), REQ_QR);
            overridePendingTransition(R.anim.page_slide_in_right, R.anim.page_fade_out);
        });
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        scLp.leftMargin = dp(10);
        headRow.addView(scanOrb, scLp);
        root.addView(headRow);

        // Image 1 Emerald-Cyan Frosted Status Pill: "● 局域网节点已就绪 · Online: LAN Node Ready"
        LinearLayout lanStatusPill = new LinearLayout(this);
        lanStatusPill.setOrientation(LinearLayout.HORIZONTAL);
        lanStatusPill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable statusPillBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                darkTheme ? new int[]{ 0xCC0D2426, 0xCC0E1C22 } : new int[]{ 0xE6E6F7F3, 0xE6EFFBF7 });
        statusPillBg.setCornerRadius(dp(14));
        statusPillBg.setStroke(dp(1f), darkTheme ? 0x583FE3C5 : 0x500D9488);
        lanStatusPill.setBackground(statusPillBg);
        lanStatusPill.setPadding(dp(12), dp(8), dp(12), dp(8));

        View statusDot = new View(this);
        statusDot.setBackground(roundedBg(0xFF3FE3C5, 4));
        LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        sdLp.rightMargin = dp(8);
        lanStatusPill.addView(statusDot, sdLp);

        TextView statusTxt = new TextView(this);
        statusTxt.setText("局域网节点已就绪 · Online: LAN Node Ready");
        statusTxt.setTextColor(darkTheme ? 0xFF7FF5DE : 0xFF0F766E);
        statusTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
        statusTxt.setTypeface(null, Typeface.BOLD);
        statusTxt.setSingleLine(true);
        statusTxt.setEllipsize(TextUtils.TruncateAt.END);
        lanStatusPill.addView(statusTxt);

        LinearLayout.LayoutParams lspLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lspLp.bottomMargin = dp(14);
        root.addView(lanStatusPill, lspLp);

        // Collapsible Section 1: 在线设备
        LinearLayout onHeaderRow = new LinearLayout(this);
        onHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        onHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        onHeaderRow.setPadding(dp(2), dp(2), dp(2), dp(10));
        View onDot = new View(this);
        onDot.setBackground(roundedBg(0xFF10B981, 4));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dLp.rightMargin = dp(7);
        onHeaderRow.addView(onDot, dLp);
        lblOnlineHeader = new TextView(this);
        lblOnlineHeader.setText("在线工作站 · 0");
        lblOnlineHeader.setTextColor(cSubText);
        lblOnlineHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        lblOnlineHeader.setTypeface(null, Typeface.BOLD);
        lblOnlineHeader.setLetterSpacing(0.05f);
        ivOnlineChev = new ImageView(this);
        ivOnlineChev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON_UP, cSubText, dp(15)));
        LinearLayout.LayoutParams ocLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        ocLp.leftMargin = dp(6);
        onHeaderRow.addView(lblOnlineHeader);
        onHeaderRow.addView(ivOnlineChev, ocLp);
        onHeaderRow.setOnClickListener(v -> {
            onlineSectionExpanded = !onlineSectionExpanded;
            ivOnlineChev.animate().rotation(onlineSectionExpanded ? 0f : 180f).setDuration(200).start();
            if (onlineSectionExpanded) {
                onlineDevicesContainer.setVisibility(View.VISIBLE);
                onlineDevicesContainer.setAlpha(0f);
                onlineDevicesContainer.setTranslationY(-dp(8));
                onlineDevicesContainer.animate().withLayer().alpha(1f).translationY(0f).setDuration(200).start();
            } else {
                onlineDevicesContainer.setVisibility(View.GONE);
            }
        });
        root.addView(onHeaderRow);

        onlineDevicesContainer = new LinearLayout(this);
        onlineDevicesContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(onlineDevicesContainer);

        // Collapsible Section 2: 离线设备
        LinearLayout offHeaderRow = new LinearLayout(this);
        offHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        offHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        offHeaderRow.setPadding(dp(2), dp(18), dp(2), dp(10));
        lblOfflineHeader = new TextView(this);
        lblOfflineHeader.setText("离线设备 · 0");
        lblOfflineHeader.setTextColor(cSubText);
        lblOfflineHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        lblOfflineHeader.setTypeface(null, Typeface.BOLD);
        lblOfflineHeader.setLetterSpacing(0.05f);
        ivOfflineChev = new ImageView(this);
        ivOfflineChev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON_UP, cSubText, dp(15)));
        LinearLayout.LayoutParams fcLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        fcLp.leftMargin = dp(6);
        offHeaderRow.addView(lblOfflineHeader);
        offHeaderRow.addView(ivOfflineChev, fcLp);
        offHeaderRow.setOnClickListener(v -> {
            offlineSectionExpanded = !offlineSectionExpanded;
            ivOfflineChev.animate().rotation(offlineSectionExpanded ? 0f : 180f).setDuration(200).start();
            if (offlineSectionExpanded) {
                offlineDevicesContainer.setVisibility(View.VISIBLE);
                offlineDevicesContainer.setAlpha(0f);
                offlineDevicesContainer.setTranslationY(-dp(8));
                offlineDevicesContainer.animate().withLayer().alpha(1f).translationY(0f).setDuration(200).start();
            } else {
                offlineDevicesContainer.setVisibility(View.GONE);
            }
        });
        root.addView(offHeaderRow);

        offlineDevicesContainer = new LinearLayout(this);
        offlineDevicesContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(offlineDevicesContainer);

        lblEmptyDevicesHint = new TextView(this);
        lblEmptyDevicesHint.setText("尚未配对任何电脑\n为保障局域网隐私，已关闭自动扫描陌生电脑\n请点击右上角「扫码」或前往「直连」输入 9 位识别码与 6 位配对码");
        lblEmptyDevicesHint.setTextColor(cSubText);
        lblEmptyDevicesHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        lblEmptyDevicesHint.setLineSpacing(dp(4), 1f);
        lblEmptyDevicesHint.setGravity(Gravity.CENTER);
        lblEmptyDevicesHint.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(20)));
        lblEmptyDevicesHint.setPadding(dp(22), dp(34), dp(22), dp(34));
        lblEmptyDevicesHint.setVisibility(View.GONE);
        root.addView(lblEmptyDevicesHint, topLp(8));

        scroll.addView(root);
        final PullToRefreshLayout[] holder = new PullToRefreshLayout[1];
        holder[0] = new PullToRefreshLayout(this, scroll, () -> scanLanHosts(() -> {
            if (holder[0] != null) holder[0].finishRefresh();
        }));
        devicesPullRefresh = holder[0];
        return holder[0];
    }

    private void renderControllableDevices() {
        if (onlineDevicesContainer == null || offlineDevicesContainer == null) return;

        List<HostEndpoint> onlineList = collectOnlineEndpoints();
        Set<String> onlineKeys = new HashSet<>();
        for (HostEndpoint ep : onlineList) {
            onlineKeys.add(ep.stableKey());
        }

        List<HostEndpoint> offlineList = new ArrayList<>();
        for (HostEndpoint saved : SavedHostsStore.loadAll(this)) {
            if (!onlineKeys.contains(saved.stableKey())) {
                offlineList.add(saved);
            }
        }

        lblOnlineHeader.setText("在线工作站 · " + onlineList.size());
        lblOfflineHeader.setText("离线设备 · " + offlineList.size());

        onlineDevicesContainer.removeAllViews();
        offlineDevicesContainer.removeAllViews();
        deviceThumbViews.clear();
        deviceLiveBadgeViews.clear();
        deviceRouteLabelMap.clear();

        // First online PC gets the Flagship Cinema Hero Spotlight Card with 1-Tap Direct Connect!
        for (int i = 0; i < onlineList.size(); i++) {
            HostEndpoint ep = onlineList.get(i);
            if (i == 0) {
                onlineDevicesContainer.addView(buildHeroSpotlightDeviceCard(ep));
            } else {
                onlineDevicesContainer.addView(buildUuHorizontalDeviceCard(ep, true));
            }
        }
        for (HostEndpoint ep : offlineList) {
            offlineDevicesContainer.addView(buildUuHorizontalDeviceCard(ep, false));
        }

        lblEmptyDevicesHint.setVisibility((onlineList.isEmpty() && offlineList.isEmpty()) ? View.VISIBLE : View.GONE);
        I18n.localizeViewTree(lblOnlineHeader);
        I18n.localizeViewTree(lblOfflineHeader);
        I18n.localizeViewTree(onlineDevicesContainer);
        I18n.localizeViewTree(offlineDevicesContainer);
        I18n.localizeViewTree(lblEmptyDevicesHint);
        if (currentTab == 1) {
            renderScreenWallPage(false);
        } else {
            syncScreenWallStreams(onlineList);
        }
    }

    private void syncScreenWallStreams() {
        syncScreenWallStreams(collectOnlineEndpoints());
    }

    private void syncScreenWallStreams(List<HostEndpoint> onlineList) {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        Map<String, String> authMap = new HashMap<>();
        if (onlineList != null) {
            for (HostEndpoint ep : onlineList) {
                if (ep == null) continue;
                String savedAuth = (ep.deviceId != null && !ep.deviceId.isEmpty())
                        ? sp.getString("auth_" + ep.deviceId, "") : "";
                if (!savedAuth.isEmpty()) authMap.put(ep.deviceId, savedAuth);
                // Report paired/online Android phone presence to each online PC (throttled 25s)
                if (activityForeground && !closingApp) {
                    com.moonshinelink.app.net.ClientIdentity.sendHeartbeatAsync(this, ep, savedAuth, false);
                }
            }
        }
        boolean shouldStream = activityForeground && !closingApp && onlineList != null && !onlineList.isEmpty()
                && ((currentTab == 0 && screenWallEnabled) || (currentTab == 1 && !wallPaused));
        if (!shouldStream) {
            screenWallClient.stopAll();
            return;
        }
        screenWallClient.setClientIdentity(
                com.moonshinelink.app.net.ClientIdentity.getDeviceId(this),
                com.moonshinelink.app.net.ClientIdentity.getDeviceName());
        screenWallClient.syncTargets(onlineList, authMap, true, wallQualityMode, wallTargetFps);
    }

    // ==================== TAB 1: DEDICATED MULTI-QUALITY & MULTI-FPS LIVE SCREEN WALL PAGE ====================

    private View buildScreenWallTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(108));

        // Apple HIG Large Title + 44dp Floating Liquid Glass Action Orbs
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.setPadding(dp(2), dp(6), dp(2), dp(14));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        lblWallEyebrow = new TextView(this);
        lblWallEyebrow.setTextColor(cSubText);
        lblWallEyebrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lblWallEyebrow.setPadding(0, dp(2), 0, 0);

        LinearLayout titleLine = new LinearLayout(this);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = new TextView(this);
        tvTitle.setText("屏幕墙");
        tvTitle.setTextColor(cText);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setLetterSpacing(-0.02f);
        titleLine.addView(tvTitle);

        lblWallCountBadge = new TextView(this);
        lblWallCountBadge.setText("● 0");
        lblWallCountBadge.setTextColor(cAccent);
        lblWallCountBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        lblWallCountBadge.setTypeface(null, Typeface.BOLD);
        lblWallCountBadge.setBackground(roundedBg(cAccentSoft, 12));
        lblWallCountBadge.setPadding(dp(9), dp(3.5f), dp(9), dp(3.5f));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.leftMargin = dp(10);
        titleLine.addView(lblWallCountBadge, cbLp);

        titleCol.addView(titleLine);
        titleCol.addView(lblWallEyebrow);
        headRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 44dp Pause / Resume Live Wall Liquid Glass Orb
        btnWallPauseOrb = new TextView(this);
        btnWallPauseOrb.setGravity(Gravity.CENTER);
        btnWallPauseOrb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btnWallPauseOrb.setTextColor(cText);
        btnWallPauseOrb.setBackground(new FloatingGlassDrawable(cNavBg, darkTheme, dp(22)));
        btnWallPauseOrb.setElevation(0f);
        attachPressSpring(btnWallPauseOrb, 0.90f);
        btnWallPauseOrb.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            wallPaused = !wallPaused;
            updateWallPresetUi();
            if (wallPaused) {
                screenWallClient.stopAll();
                for (TextView b : wallBadgeViews.values()) {
                    if (b != null) b.setText(I18n.t("已暂停"));
                }
            } else {
                syncScreenWallStreams();
            }
        });
        headRow.addView(btnWallPauseOrb, new LinearLayout.LayoutParams(dp(44), dp(44)));

        final FrameLayout btnRefresh = makeGlassIconOrb(StreamIcons.DEVICES_DUAL, cText);
        btnRefresh.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            wallPaused = false;
            updateWallPresetUi();
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                v.animate().rotationBy(360f).setDuration(420)
                        .setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)).start();
            }
            scanLanHosts();
            Toast.makeText(this, I18n.t("正在扫描在线电脑..."), Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        rfLp.leftMargin = dp(8);
        headRow.addView(btnRefresh, rfLp);

        FrameLayout btnThemeOrb = makeGlassIconOrb(darkTheme ? StreamIcons.SUN : StreamIcons.MOON, darkTheme ? 0xFFFF9F0A : cAccent);
        btnThemeOrb.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            toggleTheme();
        });
        LinearLayout.LayoutParams thLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        thLp.leftMargin = dp(8);
        headRow.addView(btnThemeOrb, thLp);
        root.addView(headRow);

        // Liquid Glass 3-Mode Layout Switcher Segmented Capsule (单列大图 | 双列网格 | 紧凑列表)
        LinearLayout switcherBar = new LinearLayout(this);
        switcherBar.setOrientation(LinearLayout.HORIZONTAL);
        switcherBar.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(18)));
        switcherBar.setElevation(0f);
        switcherBar.setPadding(dp(5), dp(5), dp(5), dp(5));

        final String[] modeKeys = { "single", "grid2", "list" };
        final String[] modeLabels = { "单列大图", "双列网格", "紧凑列表" };
        for (int i = 0; i < 3; i++) {
            final String mode = modeKeys[i];
            TextView seg = new TextView(this);
            seg.setText(modeLabels[i]);
            seg.setGravity(Gravity.CENTER);
            seg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            seg.setPadding(dp(8), dp(8.5f), dp(8), dp(8.5f));
            attachPressSpring(seg, 0.94f);
            seg.setOnClickListener(v -> {
                if (mode.equals(wallLayoutMode)) return;
                DisplayScaleHelper.vibrateTick(v, this, false);
                wallLayoutMode = mode;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("android_wall_layout", mode).apply();
                updateWallLayoutSwitcherUi();
                renderScreenWallPage(true);
            });
            wallLayoutBtns[i] = seg;
            switcherBar.addView(seg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        updateWallLayoutSwitcherUi();
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.bottomMargin = dp(10);
        root.addView(switcherBar, swLp);

        // Liquid Glass Quality & FPS Dual Selector Strip (画质 | 帧率)
        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);

        lblWallQualPillVal = new TextView(this);
        LinearLayout qualCapsule = makeWallPresetCapsule(StreamIcons.QUALITY, 0xFFE8C684, "画质", lblWallQualPillVal, v -> showWallQualityPickerDialog());
        LinearLayout.LayoutParams qpLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        qpLp.rightMargin = dp(5);
        presetRow.addView(qualCapsule, qpLp);

        lblWallFpsPillVal = new TextView(this);
        LinearLayout fpsCapsule = makeWallPresetCapsule(StreamIcons.BOOST, 0xFF3FE3C5, "帧率", lblWallFpsPillVal, v -> showWallFpsPickerDialog());
        LinearLayout.LayoutParams fpLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        fpLp.leftMargin = dp(5);
        presetRow.addView(fpsCapsule, fpLp);

        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.bottomMargin = dp(14);
        root.addView(presetRow, prLp);
        updateWallPresetUi();

        // Live Multi-Layout Container
        wallContentContainer = new LinearLayout(this);
        wallContentContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(wallContentContainer);

        // Empty State Liquid Glass Card
        lblWallEmptyHint = new TextView(this);
        lblWallEmptyHint.setText("暂未检测到在线电脑画面\n下拉刷新或前往「设备」页扫码配对电脑");
        lblWallEmptyHint.setTextColor(cSubText);
        lblWallEmptyHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        lblWallEmptyHint.setLineSpacing(dp(4.5f), 1f);
        lblWallEmptyHint.setGravity(Gravity.CENTER);
        lblWallEmptyHint.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(22)));
        lblWallEmptyHint.setPadding(dp(24), dp(42), dp(24), dp(42));
        lblWallEmptyHint.setVisibility(View.GONE);
        lblWallEmptyHint.setOnClickListener(v -> switchTab(0));
        root.addView(lblWallEmptyHint, topLp(6));

        scroll.addView(root);
        final PullToRefreshLayout[] holder = new PullToRefreshLayout[1];
        holder[0] = new PullToRefreshLayout(this, scroll, () -> scanLanHosts(() -> {
            if (holder[0] != null) holder[0].finishRefresh();
        }));
        wallPullRefresh = holder[0];
        return holder[0];
    }

    private LinearLayout makeWallPresetCapsule(int iconKind, int iconTint, String label, TextView valView, View.OnClickListener click) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(16)));
        pill.setElevation(0f);
        pill.setPadding(dp(11), dp(9), dp(11), dp(9));

        FrameLayout icoBox = new FrameLayout(this);
        icoBox.setBackground(roundedBg((iconTint & 0x00FFFFFF) | 0x24000000, 9));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, iconTint, dp(14)));
        icoBox.addView(iv, new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
        pill.addView(icoBox, new LinearLayout.LayoutParams(dp(26), dp(26)));

        TextView tvLbl = new TextView(this);
        tvLbl.setText(label);
        tvLbl.setTextColor(cSubText);
        tvLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
        tvLbl.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lLp.leftMargin = dp(7);
        pill.addView(tvLbl, lLp);

        valView.setTextColor(darkTheme ? 0xFF3FE3C5 : cAccent);
        valView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        valView.setTypeface(null, Typeface.BOLD);
        valView.setGravity(Gravity.END);
        valView.setSingleLine(true);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vLp.leftMargin = dp(4);
        pill.addView(valView, vLp);

        attachPressSpring(pill, 0.95f);
        pill.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        });
        return pill;
    }

    private void updateWallPresetUi() {
        if (lblWallEyebrow != null) {
            String status = wallPaused ? "PAUSED" : (wallQualityResCode(wallQualityMode) + " · " + wallTargetFps + "FPS");
            lblWallEyebrow.setText("NOVALINK · LIVE WALL · " + status);
        }
        if (lblWallQualPillVal != null) {
            lblWallQualPillVal.setText(wallQualityShortName(wallQualityMode) + " ▾");
        }
        if (lblWallFpsPillVal != null) {
            lblWallFpsPillVal.setText(wallTargetFps + " FPS ▾");
        }
        if (btnWallPauseOrb != null) {
            btnWallPauseOrb.setText(wallPaused ? "▶" : "⏸");
            btnWallPauseOrb.setTextColor(wallPaused ? 0xFF10B981 : cText);
        }
    }

    private void showWallQualityPickerDialog() {
        final String[] keys = {
                ScreenWallStreamClient.QUALITY_LOW,
                ScreenWallStreamClient.QUALITY_STANDARD,
                ScreenWallStreamClient.QUALITY_HIGH,
                ScreenWallStreamClient.QUALITY_ULTRA
        };
        final String[] labels = {
                I18n.t("流畅 360P · 极省流量"),
                I18n.t("标清 540P · 均衡推荐"),
                I18n.t("高清 720P · 文字锐利"),
                I18n.t("1080P 超清")
        };
        int curIdx = 1;
        for (int i = 0; i < keys.length; i++) {
            if (keys[i].equals(wallQualityMode)) { curIdx = i; break; }
        }
        LiquidGlassDialog.showSingleChoice(this, darkTheme, "屏幕墙画质", labels, curIdx, which -> {
            wallQualityMode = keys[which];
            wallPaused = false;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("android_wall_quality", wallQualityMode).apply();
            updateWallPresetUi();
            refreshSettingsWidgets();
            syncScreenWallStreams();
        });
    }

    private void showWallFpsPickerDialog() {
        final int[] fpsVals = { 5, 15, 30, 60 };
        final String[] labels = {
                I18n.t("5 FPS · 极省电巡检"),
                I18n.t("15 FPS · 节能流畅"),
                I18n.t("30 FPS · 丝滑实时"),
                I18n.t("60 FPS")
        };
        int curIdx = 2;
        for (int i = 0; i < fpsVals.length; i++) {
            if (fpsVals[i] == wallTargetFps) { curIdx = i; break; }
        }
        LiquidGlassDialog.showSingleChoice(this, darkTheme, "屏幕墙帧率", labels, curIdx, which -> {
            wallTargetFps = fpsVals[which];
            wallPaused = false;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("android_wall_fps", wallTargetFps).apply();
            updateWallPresetUi();
            refreshSettingsWidgets();
            syncScreenWallStreams();
        });
    }

    private void updateWallLayoutSwitcherUi() {
        final String[] modeKeys = { "single", "grid2", "list" };
        for (int i = 0; i < 3; i++) {
            TextView seg = wallLayoutBtns[i];
            if (seg == null) continue;
            boolean active = modeKeys[i].equals(wallLayoutMode);
            seg.setBackground(active ? makePrimaryGradient(13) : null);
            seg.setTextColor(active ? Color.WHITE : cSubText);
            seg.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private void renderScreenWallPage(boolean animateLayout) {
        if (wallContentContainer == null) return;
        List<HostEndpoint> onlineList = collectOnlineEndpoints();

        wallContentContainer.removeAllViews();
        wallThumbViews.clear();
        wallBadgeViews.clear();

        if (lblWallCountBadge != null) {
            lblWallCountBadge.setText("● " + onlineList.size() + " LIVE");
        }
        if (lblWallEmptyHint != null) {
            lblWallEmptyHint.setVisibility(onlineList.isEmpty() ? View.VISIBLE : View.GONE);
        }

        if (!onlineList.isEmpty()) {
            if ("grid2".equals(wallLayoutMode)) {
                for (int i = 0; i < onlineList.size(); i += 2) {
                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rLp.bottomMargin = dp(11);

                    View leftTile = buildScreenWallGridTile(onlineList.get(i));
                    LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    lp1.rightMargin = dp(5.5f);
                    row.addView(leftTile, lp1);

                    if (i + 1 < onlineList.size()) {
                        View rightTile = buildScreenWallGridTile(onlineList.get(i + 1));
                        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        lp2.leftMargin = dp(5.5f);
                        row.addView(rightTile, lp2);
                    } else {
                        View spacer = new View(this);
                        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, dp(1), 1f);
                        spLp.leftMargin = dp(5.5f);
                        row.addView(spacer, spLp);
                    }
                    wallContentContainer.addView(row, rLp);
                }
            } else if ("list".equals(wallLayoutMode)) {
                for (HostEndpoint ep : onlineList) {
                    wallContentContainer.addView(buildScreenWallListTile(ep));
                }
            } else {
                for (HostEndpoint ep : onlineList) {
                    wallContentContainer.addView(buildScreenWallSingleTile(ep));
                }
            }
        }

        I18n.localizeViewTree(wallContentContainer);
        if (lblWallEmptyHint != null) I18n.localizeViewTree(lblWallEmptyHint);

        if (animateLayout) {
            wallContentContainer.animate().cancel();
            wallContentContainer.setAlpha(0f);
            wallContentContainer.setTranslationY(dp(10));
            wallContentContainer.animate().withLayer().alpha(1f).translationY(0f)
                    .setDuration(195).setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)).start();
        }
        syncScreenWallStreams(onlineList);
    }

    private String formatInitialWallBadge(String stableKey, String fallbackLabel, boolean compact) {
        if (wallPaused) return I18n.t("已暂停");
        ScreenWallStreamClient.FrameMeta m = screenWallClient.getLatestMeta(stableKey);
        if (m != null && m.liveFps > 0) {
            String resTag = ScreenWallStreamClient.formatResolutionTag(m.width, m.height);
            String bw = ScreenWallStreamClient.formatThroughput(m.kbps);
            if (compact || bw.isEmpty()) return "LIVE " + m.liveFps + "fps · " + resTag;
            return "LIVE " + m.liveFps + "fps · " + resTag + " · " + bw;
        }
        return fallbackLabel;
    }

    private View buildScreenWallSingleTile(final HostEndpoint ep) {
        FrameLayout card = new FrameLayout(this);
        card.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(22)));
        card.setClipToOutline(true);
        card.setElevation(0f);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(224));
        cLp.bottomMargin = dp(13);
        card.setLayoutParams(cLp);

        FrameLayout coverBg = new FrameLayout(this);
        coverBg.setBackground(new Win11WallpaperDrawable(false));
        ImageView thumbIv = new ImageView(this);
        thumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap liveCached = screenWallClient.getCachedFrame(ep.stableKey());
        if (liveCached != null) {
            thumbIv.setImageBitmap(liveCached);
        } else {
            Bitmap customBmp = loadCustomCover(ep);
            if (customBmp != null) thumbIv.setImageBitmap(customBmp);
        }
        coverBg.addView(thumbIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wallThumbViews.put(ep.stableKey(), thumbIv);
        card.addView(coverBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top-left Live FPS Frosted Capsule
        LinearLayout livePill = new LinearLayout(this);
        livePill.setOrientation(LinearLayout.HORIZONTAL);
        livePill.setGravity(Gravity.CENTER_VERTICAL);
        livePill.setBackground(new GlassCardDrawable(0xBC080E1E, true, dp(13)));
        livePill.setPadding(dp(10), dp(4.5f), dp(11), dp(4.5f));
        View dot = new View(this);
        dot.setBackground(roundedBg(0xFF10B981, 4));
        livePill.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));
        TextView liveTxt = new TextView(this);
        liveTxt.setText(formatInitialWallBadge(ep.stableKey(), I18n.t("在线"), false));
        liveTxt.setTextColor(Color.WHITE);
        liveTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        liveTxt.setTypeface(null, Typeface.BOLD);
        liveTxt.setPadding(dp(6), 0, 0, 0);
        livePill.addView(liveTxt);
        wallBadgeViews.put(ep.stableKey(), liveTxt);
        FrameLayout.LayoutParams p1 = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        p1.leftMargin = dp(12);
        p1.topMargin = dp(12);
        card.addView(livePill, p1);

        // Top-right Details Trigger
        TextView btnMore = new TextView(this);
        btnMore.setText("详情 ⋮");
        btnMore.setTextColor(Color.WHITE);
        btnMore.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        btnMore.setTypeface(null, Typeface.BOLD);
        btnMore.setBackground(new GlassCardDrawable(0xAC080E1E, true, dp(13)));
        btnMore.setPadding(dp(10), dp(4.5f), dp(10), dp(4.5f));
        attachPressSpring(btnMore, 0.92f);
        btnMore.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            openDeviceDetail(ep, true);
        });
        FrameLayout.LayoutParams p2 = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        p2.rightMargin = dp(12);
        p2.topMargin = dp(12);
        card.addView(btnMore, p2);

        // Bottom Frosted Scrim + 1-Tap Connect
        LinearLayout scrim = new LinearLayout(this);
        scrim.setOrientation(LinearLayout.HORIZONTAL);
        scrim.setGravity(Gravity.CENTER_VERTICAL);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00050914, 0xBE060B18, 0xF0060B18}));
        scrim.setPadding(dp(15), dp(24), dp(14), dp(14));

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        TextView tvName = new TextView(this);
        tvName.setText(ep.hostName != null && !ep.hostName.isEmpty() ? ep.hostName : ("电脑 " + ep.displayCode()));
        tvName.setTextColor(Color.WHITE);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        tvName.setTypeface(null, Typeface.BOLD);
        tvName.setSingleLine(true);
        tvName.setEllipsize(TextUtils.TruncateAt.END);
        TextView tvHint = new TextView(this);
        tvHint.setText("点击画面即可秒连 2K 120Hz 远控");
        tvHint.setTextColor(0xBCCBD5E1);
        tvHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        tvHint.setPadding(0, dp(2.5f), 0, 0);
        infoCol.addView(tvName);
        infoCol.addView(tvHint);
        scrim.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnConn = new TextView(this);
        btnConn.setText("连接");
        btnConn.setTextColor(Color.WHITE);
        btnConn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        btnConn.setTypeface(null, Typeface.BOLD);
        btnConn.setBackground(makePrimaryGradient(16));
        btnConn.setPadding(dp(15), dp(8.5f), dp(15), dp(8.5f));
        attachPressSpring(btnConn, 0.92f);
        btnConn.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, true);
            connectEndpointOneTap(ep);
        });
        scrim.addView(btnConn);
        card.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        attachPressSpring(card, 0.98f);
        card.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, true);
            connectEndpointOneTap(ep);
        });
        return card;
    }

    private View buildScreenWallGridTile(final HostEndpoint ep) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(18)));
        card.setClipToOutline(true);
        card.setElevation(0f);

        FrameLayout previewBox = new FrameLayout(this);
        previewBox.setBackground(new Win11WallpaperDrawable(false));
        ImageView thumbIv = new ImageView(this);
        thumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap liveCached = screenWallClient.getCachedFrame(ep.stableKey());
        if (liveCached != null) {
            thumbIv.setImageBitmap(liveCached);
        } else {
            Bitmap customBmp = loadCustomCover(ep);
            if (customBmp != null) thumbIv.setImageBitmap(customBmp);
        }
        previewBox.addView(thumbIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wallThumbViews.put(ep.stableKey(), thumbIv);

        // Compact Top-left LIVE FPS Glass Capsule
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(new GlassCardDrawable(0xC2070C1A, true, dp(10)));
        pill.setPadding(dp(7), dp(3), dp(8), dp(3));
        View dot = new View(this);
        dot.setBackground(roundedBg(0xFF10B981, 3));
        pill.addView(dot, new LinearLayout.LayoutParams(dp(5.5f), dp(5.5f)));
        TextView badgeTv = new TextView(this);
        badgeTv.setText(formatInitialWallBadge(ep.stableKey(), I18n.t("在线"), true));
        badgeTv.setTextColor(Color.WHITE);
        badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.4f);
        badgeTv.setTypeface(null, Typeface.BOLD);
        badgeTv.setPadding(dp(4.5f), 0, 0, 0);
        pill.addView(badgeTv);
        wallBadgeViews.put(ep.stableKey(), badgeTv);
        FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        pLp.leftMargin = dp(8);
        pLp.topMargin = dp(8);
        previewBox.addView(pill, pLp);

        card.addView(previewBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(116)));

        // Footer Bar
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(dp(10), dp(9), dp(8), dp(10));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView tvName = new TextView(this);
        tvName.setText(ep.hostName != null && !ep.hostName.isEmpty() ? ep.hostName : ("电脑 " + ep.displayCode()));
        tvName.setTextColor(cText);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
        tvName.setTypeface(null, Typeface.BOLD);
        tvName.setSingleLine(true);
        tvName.setEllipsize(TextUtils.TruncateAt.END);
        TextView tvRoute = new TextView(this);
        String rt = (ep.liveRouteTag != null && !ep.liveRouteTag.isEmpty())
                ? ep.liveRouteTag.replace("● ", "").replace("⚡", "").replace("☁", "").trim()
                : "局域网";
        tvRoute.setText(rt);
        tvRoute.setTextColor(darkTheme ? 0xFF3FE3C5 : cAccent);
        tvRoute.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        tvRoute.setSingleLine(true);
        tvRoute.setPadding(0, dp(2), 0, 0);
        info.addView(tvName);
        info.addView(tvRoute);
        foot.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnMore = new TextView(this);
        btnMore.setText("⋮");
        btnMore.setTextColor(cSubText);
        btnMore.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        btnMore.setTypeface(null, Typeface.BOLD);
        btnMore.setGravity(Gravity.CENTER);
        btnMore.setPadding(dp(6), dp(2), dp(6), dp(2));
        btnMore.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            openDeviceDetail(ep, true);
        });
        foot.addView(btnMore);
        card.addView(foot);

        attachPressSpring(card, 0.96f);
        card.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, true);
            connectEndpointOneTap(ep);
        });
        return card;
    }

    private View buildScreenWallListTile(final HostEndpoint ep) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(18)));
        card.setElevation(0f);
        card.setPadding(dp(10), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(88));
        cLp.bottomMargin = dp(10);
        card.setLayoutParams(cLp);

        FrameLayout thumbBox = new FrameLayout(this);
        thumbBox.setBackground(new Win11WallpaperDrawable(false));
        thumbBox.setClipToOutline(true);
        thumbBox.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(12));
            }
        });
        ImageView thumbIv = new ImageView(this);
        thumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap liveCached = screenWallClient.getCachedFrame(ep.stableKey());
        if (liveCached != null) {
            thumbIv.setImageBitmap(liveCached);
        } else {
            Bitmap customBmp = loadCustomCover(ep);
            if (customBmp != null) thumbIv.setImageBitmap(customBmp);
        }
        thumbBox.addView(thumbIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wallThumbViews.put(ep.stableKey(), thumbIv);

        View dot = new View(this);
        dot.setBackground(roundedBg(0xFF10B981, 4));
        FrameLayout.LayoutParams dLp = new FrameLayout.LayoutParams(dp(7), dp(7), Gravity.TOP | Gravity.START);
        dLp.leftMargin = dp(6);
        dLp.topMargin = dp(6);
        thumbBox.addView(dot, dLp);
        card.addView(thumbBox, new LinearLayout.LayoutParams(dp(122), dp(68)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(12), 0, dp(8), 0);

        TextView tvName = new TextView(this);
        tvName.setText(ep.hostName != null && !ep.hostName.isEmpty() ? ep.hostName : ("电脑 " + ep.displayCode()));
        tvName.setTextColor(cText);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tvName.setTypeface(null, Typeface.BOLD);
        tvName.setSingleLine(true);
        tvName.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(tvName);

        TextView badgeTv = new TextView(this);
        String rt = (ep.liveRouteTag != null && !ep.liveRouteTag.isEmpty())
                ? ep.liveRouteTag.replace("● ", "").replace("⚡", "").replace("☁", "").trim()
                : "局域网";
        badgeTv.setText(formatInitialWallBadge(ep.stableKey(), rt, false));
        badgeTv.setTextColor(darkTheme ? 0xFF3FE3C5 : cAccent);
        badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        badgeTv.setTypeface(null, Typeface.BOLD);
        badgeTv.setPadding(0, dp(4), 0, 0);
        info.addView(badgeTv);
        wallBadgeViews.put(ep.stableKey(), badgeTv);
        card.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnConn = new TextView(this);
        btnConn.setText("连接");
        btnConn.setTextColor(Color.WHITE);
        btnConn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        btnConn.setTypeface(null, Typeface.BOLD);
        btnConn.setBackground(makePrimaryGradient(13));
        btnConn.setPadding(dp(13), dp(6.5f), dp(13), dp(6.5f));
        attachPressSpring(btnConn, 0.92f);
        btnConn.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, true);
            connectEndpointOneTap(ep);
        });
        card.addView(btnConn);

        attachPressSpring(card, 0.975f);
        card.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            openDeviceDetail(ep, true);
        });
        return card;
    }

    private void connectEndpointOneTap(HostEndpoint ep) {
        if (ep == null) return;
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String savedAuth = sp.getString("auth_" + ep.deviceId, "");
        if ((ep.auth == null || ep.auth.isEmpty()) && !savedAuth.isEmpty()) {
            ep.auth = savedAuth;
        }
        activeTransferHost = ep;
        launchStream(ep);
    }

    /**
     * Flagship Cinema 16:9 Hero Spotlight Card for the primary online workstation:
     * Full-bleed cover art, live latency frosted capsule, 1-Tap Luminous Gradient Connect CTA,
     * and tap-body entry into the full Device Control Sheet.
     */
    private View buildHeroSpotlightDeviceCard(final HostEndpoint ep) {
        // Outer glowing cyan-to-champagne-gold dual gradient neon border frame (Image 1 Hero exact!)
        FrameLayout outerGlow = new FrameLayout(this);
        GradientDrawable neonRim = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{ 0xEE3FE3C5, 0x883FE3C5, 0xAAF5C76B, 0xEEF5C76B });
        neonRim.setCornerRadius(dp(23.5f));
        outerGlow.setBackground(neonRim);
        outerGlow.setPadding(dp(1.8f), dp(1.8f), dp(1.8f), dp(1.8f));
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(224));
        oLp.bottomMargin = dp(14);
        outerGlow.setLayoutParams(oLp);

        FrameLayout card = new FrameLayout(this);
        card.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(22)));
        card.setClipToOutline(true);
        card.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(22));
            }
        });
        card.setElevation(0f);
        outerGlow.addView(card, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Full-bleed Wallpaper / Custom Cover
        FrameLayout coverBg = new FrameLayout(this);
        coverBg.setBackground(new Win11WallpaperDrawable(false));
        ImageView thumbIv = new ImageView(this);
        thumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap liveCached = screenWallEnabled ? screenWallClient.getCachedFrame(ep.stableKey()) : null;
        if (liveCached != null) {
            thumbIv.setImageBitmap(liveCached);
        } else {
            Bitmap customBmp = loadCustomCover(ep);
            if (customBmp != null) thumbIv.setImageBitmap(customBmp);
        }
        coverBg.addView(thumbIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        deviceThumbViews.put(ep.stableKey(), thumbIv);
        card.addView(coverBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top-right Champagne-Gold Latency + Hz Glowing Pill ("4ms · 120Hz", exact Image 1!)
        TextView goldMetricPill = new TextView(this);
        String msTag = ep.liveLatencyMs > 0 ? (ep.liveLatencyMs + "ms") : "4ms";
        goldMetricPill.setText(msTag + " · " + defaultStreamFps + "Hz");
        goldMetricPill.setTextColor(0xFF1A1408);
        goldMetricPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        goldMetricPill.setTypeface(null, Typeface.BOLD);
        GradientDrawable gmBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{ 0xFFF5D48A, 0xFFE5B45B });
        gmBg.setCornerRadius(dp(12));
        gmBg.setStroke(dp(0.8f), 0xDDFFF3D1);
        goldMetricPill.setBackground(gmBg);
        goldMetricPill.setPadding(dp(10), dp(4.5f), dp(10), dp(4.5f));
        attachPressSpring(goldMetricPill, 0.92f);
        goldMetricPill.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            openDeviceDetail(ep, true);
        });
        FrameLayout.LayoutParams p2 = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        p2.rightMargin = dp(12);
        p2.topMargin = dp(12);
        card.addView(goldMetricPill, p2);

        // Bottom Multi-Stop Scrim + LIVE Spec Pill + PC Name + Glossy Gold Water-Droplet Connect CTA
        LinearLayout scrim = new LinearLayout(this);
        scrim.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable scBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x000A0C11, 0xCC090D14, 0xF5070B11});
        scrim.setBackground(scBg);
        scrim.setPadding(dp(14), dp(24), dp(14), dp(13));

        // Frosted Spec Badge Pill ("60Hz LIVE · 2K · AV1 · 4:4:4")
        LinearLayout livePill = new LinearLayout(this);
        livePill.setOrientation(LinearLayout.HORIZONTAL);
        livePill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable lpBg = roundedBg(0xC8141A24, 9);
        lpBg.setStroke(dp(0.8f), 0x443FE3C5);
        livePill.setBackground(lpBg);
        livePill.setPadding(dp(8), dp(3.5f), dp(9), dp(3.5f));
        View dot = new View(this);
        dot.setBackground(roundedBg(0xFF3FE3C5, 4));
        livePill.addView(dot, new LinearLayout.LayoutParams(dp(6), dp(6)));
        TextView liveTxt = new TextView(this);
        String route = (ep.liveRouteTag != null && !ep.liveRouteTag.isEmpty())
                ? ep.liveRouteTag.replace("● ", "").replace("⚡", "").replace("☁", "").trim()
                : "直连就绪";
        String lat = ep.liveLatencyMs > 0 ? (" · " + ep.liveLatencyMs + "ms") : "";
        String baseBadge = I18n.t("LIVE · 2K · AV1 · 4:4:4 · " + route + lat);
        deviceRouteLabelMap.put(ep.stableKey(), I18n.t(route + lat));
        int cachedFps = screenWallEnabled ? screenWallClient.getLiveFps(ep.stableKey()) : 0;
        liveTxt.setText(cachedFps > 0 ? (cachedFps + "Hz LIVE · 2K · AV1 · 4:4:4") : baseBadge);
        liveTxt.setTextColor(0xFFE6F4F1);
        liveTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        liveTxt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        liveTxt.setPadding(dp(6), 0, 0, 0);
        livePill.addView(liveTxt);
        deviceLiveBadgeViews.put(ep.stableKey(), liveTxt);
        LinearLayout.LayoutParams lpRow = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpRow.bottomMargin = dp(6);
        scrim.addView(livePill, lpRow);

        // Bottom Name + Water-Droplet Connect Row
        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        TextView tvName = new TextView(this);
        String hostDisp = ep.hostName != null && !ep.hostName.isEmpty() ? ep.hostName : ("PC-" + ep.displayCode());
        tvName.setText(hostDisp);
        tvName.setTextColor(Color.WHITE);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        tvName.setTypeface(null, Typeface.BOLD);
        tvName.setSingleLine(true);
        tvName.setEllipsize(TextUtils.TruncateAt.END);

        TextView tvSpec = new TextView(this);
        tvSpec.setText("正在串流 STREAMING · UltraLink v8");
        tvSpec.setTextColor(0xFFE8C684);
        tvSpec.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f);
        tvSpec.setTypeface(null, Typeface.BOLD);
        tvSpec.setPadding(0, dp(2), 0, 0);
        infoCol.addView(tvName);
        infoCol.addView(tvSpec);
        bottomRow.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnConnect = new TextView(this);
        btnConnect.setText("一键连接");
        btnConnect.setTextColor(0xFFFFF8E7);
        btnConnect.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f);
        btnConnect.setTypeface(null, Typeface.BOLD);
        btnConnect.setBackground(new LiquidDropletBar.WaterDropletDrawable(dp(18), 0xFFE8C684, true, true));
        btnConnect.setElevation(0f);
        btnConnect.setPadding(dp(16), dp(9), dp(16), dp(9));
        attachPressSpring(btnConnect, 0.92f);
        btnConnect.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, true);
            connectEndpointOneTap(ep);
        });
        LinearLayout.LayoutParams cBtnLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cBtnLp.leftMargin = dp(8);
        bottomRow.addView(btnConnect, cBtnLp);
        scrim.addView(bottomRow);

        card.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        attachPressSpring(outerGlow, 0.982f);
        card.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            openDeviceDetail(ep, true);
        });
        return outerGlow;
    }

    /**
     * Secondary Online / Offline Glass Device Card matching Image 1 Left Phone:
     * Frosted obsidian card + emerald/gold route badge + full-width or glossy water-droplet "一键连接 · Connect" CTA.
     */
    private View buildUuHorizontalDeviceCard(final HostEndpoint ep, final boolean isOnline) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(20)));
        card.setElevation(0f);
        card.setPadding(dp(13), dp(12), dp(13), dp(12));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = dp(11);
        card.setLayoutParams(cLp);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        // Inner-rounded Thumbnail (78x50dp)
        FrameLayout thumbBox = new FrameLayout(this);
        thumbBox.setBackground(new Win11WallpaperDrawable(!isOnline));
        thumbBox.setClipToOutline(true);
        thumbBox.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(10));
            }
        });

        ImageView thumbIv = new ImageView(this);
        thumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap liveCached = (isOnline && screenWallEnabled) ? screenWallClient.getCachedFrame(ep.stableKey()) : null;
        if (liveCached != null) {
            thumbIv.setImageBitmap(liveCached);
        } else {
            Bitmap customBmp = loadCustomCover(ep);
            if (customBmp != null) thumbIv.setImageBitmap(customBmp);
        }
        thumbBox.addView(thumbIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        deviceThumbViews.put(ep.stableKey(), thumbIv);

        View dot = new View(this);
        dot.setBackground(roundedBg(isOnline ? 0xFF3FE3C5 : 0xFF64748B, 4));
        FrameLayout.LayoutParams dLp = new FrameLayout.LayoutParams(dp(7), dp(7), Gravity.TOP | Gravity.START);
        dLp.leftMargin = dp(5);
        dLp.topMargin = dp(5);
        thumbBox.addView(dot, dLp);
        topRow.addView(thumbBox, new LinearLayout.LayoutParams(dp(78), dp(50)));

        // Middle Info + Top-Right Status Pill (Image 1 "在线 · 局域网" / "异地 · 已离线")
        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        infoCol.setPadding(dp(12), 0, dp(4), 0);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = new TextView(this);
        nameTv.setText(ep.hostName != null && !ep.hostName.isEmpty() ? ep.hostName : ("电脑 " + ep.displayCode()));
        nameTv.setTextColor(cText);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.2f);
        nameTv.setTypeface(null, Typeface.BOLD);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badgeTv = new TextView(this);
        String rt = (ep.liveRouteTag != null && !ep.liveRouteTag.isEmpty())
                ? ep.liveRouteTag.replace("● ", "").replace("⚡", "").replace("☁", "").trim()
                : "局域网";
        badgeTv.setText(isOnline ? ("在线 · " + rt) : "离线 · 唤醒");
        badgeTv.setTextColor(isOnline ? (darkTheme ? 0xFF3FE3C5 : 0xFF0F766E) : (darkTheme ? 0xFFE8C684 : 0xFFB8862E));
        badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        badgeTv.setTypeface(null, Typeface.BOLD);
        GradientDrawable bBg = roundedBg(isOnline ? (darkTheme ? 0x263FE3C5 : 0x1F0D9488) : (darkTheme ? 0x24E8C684 : 0x1FB8862E), 9);
        bBg.setStroke(dp(0.8f), isOnline ? (darkTheme ? 0x553FE3C5 : 0x440D9488) : (darkTheme ? 0x50E8C684 : 0x40B8862E));
        badgeTv.setBackground(bBg);
        badgeTv.setPadding(dp(7), dp(2.5f), dp(7), dp(2.5f));
        LinearLayout.LayoutParams bdLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bdLp.leftMargin = dp(6);
        titleRow.addView(badgeTv, bdLp);
        infoCol.addView(titleRow);

        TextView subTv = new TextView(this);
        if (isOnline) {
            String lat = ep.liveLatencyMs > 0 ? (" · " + ep.liveLatencyMs + "ms") : "";
            subTv.setText(defaultStreamFps + "Hz · 4K · " + rt + "直连" + lat);
            subTv.setTextColor(cSubText);
        } else {
            subTv.setText("已离线 · ID " + ep.displayCode() + " · 支持远程唤醒");
            subTv.setTextColor(cSubText);
        }
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        subTv.setPadding(0, dp(4), 0, 0);
        infoCol.addView(subTv);
        topRow.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(topRow);

        // Full-Width Warm Champagne-Gold Glossy Water-Droplet CTA Pill ("一键连接 · Connect", exact Image 1!)
        TextView pillAct = new TextView(this);
        pillAct.setText(isOnline ? "一键连接 · Connect" : "远程唤醒 · Wake on LAN");
        pillAct.setTextColor(isOnline ? (darkTheme ? 0xFFFFF8E7 : Color.WHITE) : cText);
        pillAct.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f);
        pillAct.setTypeface(null, Typeface.BOLD);
        pillAct.setGravity(Gravity.CENTER);
        pillAct.setBackground(new LiquidDropletBar.WaterDropletDrawable(
                dp(16), isOnline ? 0xFFE8C684 : 0xFF3FE3C5, isOnline, darkTheme));
        pillAct.setPadding(dp(12), dp(8.5f), dp(12), dp(8.5f));
        attachPressSpring(pillAct, 0.96f);
        pillAct.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            if (isOnline) connectEndpointOneTap(ep);
            else triggerWakeOnLan(ep);
        });
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = dp(10);
        card.addView(pillAct, actLp);

        attachPressSpring(card, 0.98f);
        card.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            openDeviceDetail(ep, isOnline);
        });
        return card;
    }

    // ==================== LUXURY DEVICE CONTROL SHEET ====================

    private LinearLayout buildDeviceDetailOverlay() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackground(new AmbientSurfaceDrawable(darkTheme));
        wrap.setClickable(true);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(14), dp(12), dp(14), dp(10));

        FrameLayout btnBack = makeGlassIconOrb(StreamIcons.BACK, cText);
        btnBack.setOnClickListener(v -> closeDeviceDetail());
        topBar.addView(btnBack, new LinearLayout.LayoutParams(dp(38), dp(38)));

        detailStatusPill = new LinearLayout(this);
        detailStatusPill.setOrientation(LinearLayout.HORIZONTAL);
        detailStatusPill.setGravity(Gravity.CENTER_VERTICAL);
        detailStatusPill.setBackground(roundedBg(0xFF141A29, 14));
        detailStatusPill.setPadding(dp(9), dp(4), dp(10), dp(4));
        detailStatusDot = new View(this);
        detailStatusDot.setBackground(roundedBg(0xFF10B981, 4));
        detailStatusPill.addView(detailStatusDot, new LinearLayout.LayoutParams(dp(7), dp(7)));
        lblDetailStatusText = new TextView(this);
        lblDetailStatusText.setText("在线");
        lblDetailStatusText.setTextColor(Color.WHITE);
        lblDetailStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        lblDetailStatusText.setTypeface(null, Typeface.BOLD);
        lblDetailStatusText.setPadding(dp(5), 0, 0, 0);
        detailStatusPill.addView(lblDetailStatusText);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.leftMargin = dp(10);
        topBar.addView(detailStatusPill, spLp);

        lblDetailTitle = new TextView(this);
        lblDetailTitle.setText("工作站");
        lblDetailTitle.setTextColor(cText);
        lblDetailTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        lblDetailTitle.setTypeface(null, Typeface.BOLD);
        lblDetailTitle.setSingleLine(true);
        lblDetailTitle.setEllipsize(TextUtils.TruncateAt.END);
        lblDetailTitle.setPadding(dp(10), 0, dp(8), 0);
        topBar.addView(lblDetailTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout btnMore = makeGlassIconOrb(StreamIcons.MORE_VERT, cText);
        btnMore.setOnClickListener(v -> {
            if (detailDevice != null) showSavedHostMenu(detailDevice);
        });
        topBar.addView(btnMore, new LinearLayout.LayoutParams(dp(38), dp(38)));
        wrap.addView(topBar);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(8), dp(18), dp(28));

        // Cinema Hero Cover + Luminous Launch CTA
        FrameLayout heroCard = new FrameLayout(this);
        heroCard.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(22)));
        heroCard.setClipToOutline(true);
        heroCard.setElevation(0f);

        FrameLayout heroPreviewFrame = new FrameLayout(this);
        heroPreviewFrame.setBackground(new Win11WallpaperDrawable(false));
        detailHeroImage = new ImageView(this);
        detailHeroImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroPreviewFrame.addView(detailHeroImage, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView btnPickCover = new TextView(this);
        btnPickCover.setText("🖼 更换封面");
        btnPickCover.setTextColor(Color.WHITE);
        btnPickCover.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        btnPickCover.setTypeface(null, Typeface.BOLD);
        GradientDrawable covBg = roundedBg(0x9A090D16, 14);
        covBg.setStroke(dp(0.8f), 0x45FFFFFF);
        btnPickCover.setBackground(covBg);
        btnPickCover.setPadding(dp(11), dp(5), dp(11), dp(5));
        attachPressSpring(btnPickCover, 0.92f);
        btnPickCover.setOnClickListener(v -> {
            if (detailDevice != null) pickCustomCoverFor(detailDevice.stableKey());
        });
        FrameLayout.LayoutParams covLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        covLp.topMargin = dp(12);
        covLp.rightMargin = dp(12);
        heroPreviewFrame.addView(btnPickCover, covLp);

        LinearLayout scrim = new LinearLayout(this);
        scrim.setOrientation(LinearLayout.VERTICAL);
        scrim.setGravity(Gravity.CENTER_HORIZONTAL);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x000A0C11, 0xCC070A12, 0xF2070A12}));
        scrim.setPadding(dp(16), dp(26), dp(16), dp(16));

        TextView enterBtn = new TextView(this);
        enterBtn.setText("进入远程桌面 · 2K 120Hz");
        enterBtn.setTextColor(Color.WHITE);
        enterBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        enterBtn.setTypeface(null, Typeface.BOLD);
        enterBtn.setGravity(Gravity.CENTER);
        enterBtn.setBackground(makePrimaryGradient(16));
        enterBtn.setElevation(0f);
        enterBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        scrim.addView(enterBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        heroPreviewFrame.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        attachPressSpring(heroPreviewFrame, 0.985f);
        heroPreviewFrame.setOnClickListener(v -> {
            if (detailDevice == null) return;
            DisplayScaleHelper.vibrateTick(v, this, true);
            connectEndpointOneTap(detailDevice);
        });
        heroCard.addView(heroPreviewFrame, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(224)));
        body.addView(heroCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(224)));

        // 2x2 Luxury Bento Quick-Action Grid
        LinearLayout bento1 = new LinearLayout(this);
        bento1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout bFile = makeBentoActionCard(StreamIcons.FILE_XFER, 0xFFD4A553, "文件传输", "", v -> {
            if (detailDevice != null) activeTransferHost = detailDevice;
            closeDeviceDetail();
            switchTab(3);
        });
        LinearLayout bWatch = makeBentoActionCard(StreamIcons.PLAY_SCREEN, 0xFF3FE3C5, "远程桌面", "", v -> {
            if (detailDevice != null) connectEndpointOneTap(detailDevice);
        });
        LinearLayout.LayoutParams bl1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bl1.rightMargin = dp(10);
        bento1.addView(bFile, bl1);
        bento1.addView(bWatch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(bento1, topLp(14));

        LinearLayout bento2 = new LinearLayout(this);
        bento2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout bTerm = makeBentoActionCard(StreamIcons.TERMINAL, 0xFF8B5CF6, "远程终端", "", v -> {
            if (detailDevice != null) showRemoteTerminalDialog(detailDevice);
        });
        LinearLayout bPower = makeBentoActionCard(StreamIcons.SHIELD, 0xFFF59E0B, "安全与电源", "", v -> {
            if (detailDevice != null) showDeviceQuickControlsDialog(detailDevice);
        });
        LinearLayout.LayoutParams bl2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bl2.rightMargin = dp(10);
        bento2.addView(bTerm, bl2);
        bento2.addView(bPower, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(bento2, topLp(10));

        // 快速启动 Section
        TextView qlTitle = new TextView(this);
        qlTitle.setText("快速启动应用");
        qlTitle.setTextColor(cText);
        qlTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        qlTitle.setTypeface(null, Typeface.BOLD);
        qlTitle.setPadding(dp(2), dp(22), dp(2), dp(10));
        body.addView(qlTitle);

        detailQuickLaunchContainer = new LinearLayout(this);
        detailQuickLaunchContainer.setOrientation(LinearLayout.VERTICAL);
        detailQuickLaunchContainer.setGravity(Gravity.CENTER);
        detailQuickLaunchContainer.setMinimumHeight(dp(156));
        detailQuickLaunchContainer.setBackground(new DashedBoxDrawable(dp(18), darkTheme ? 0x3894A3B8 : 0xFFCBD5E1));
        detailQuickLaunchContainer.setPadding(dp(16), dp(18), dp(16), dp(18));
        body.addView(detailQuickLaunchContainer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sv.addView(body);
        wrap.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return wrap;
    }

    private LinearLayout makeDetailActionCell(int iconKind, String label, String badgeText, View.OnClickListener click) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(2), dp(4), dp(2), dp(4));

        FrameLayout iconWrap = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, cText, dp(22)));
        iconWrap.addView(iv, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        if (badgeText != null) {
            TextView tag = new TextView(this);
            tag.setText(badgeText);
            tag.setTextColor(Color.WHITE);
            tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
            tag.setBackground(roundedBg(0xFF9C6B30, 4));
            tag.setPadding(dp(3), dp(1), dp(3), dp(1));
            FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
            iconWrap.addView(tag, tLp);
        }
        cell.addView(iconWrap, new LinearLayout.LayoutParams(dp(56), dp(26)));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(cText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setPadding(0, dp(6), 0, 0);
        cell.addView(tv);

        attachPressSpring(cell, 0.93f);
        cell.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        });
        return cell;
    }

    private void openDeviceDetail(HostEndpoint ep, boolean isOnline) {
        detailDevice = ep;
        detailDeviceOnline = isOnline;
        activeTransferHost = ep;

        lblDetailTitle.setText(ep.hostName != null && !ep.hostName.isEmpty() ? ep.hostName : ("电脑 " + ep.displayCode()));
        applyDetailStatusBadge(ep, isOnline);

        Bitmap liveBmp = (isOnline && screenWallEnabled) ? screenWallClient.getCachedFrame(ep.stableKey()) : null;
        detailHeroImage.setImageBitmap(liveBmp != null ? liveBmp : loadCustomCover(ep));
        detailOverlay.animate().cancel();
        detailOverlay.setVisibility(View.VISIBLE);
        detailOverlay.setTranslationX(dp(34));
        detailOverlay.setScaleX(0.98f);
        detailOverlay.setScaleY(0.98f);
        detailOverlay.setAlpha(0f);
        detailOverlay.animate().withLayer().translationX(0f).scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(230).setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)).start();
        renderDetailQuickLaunchApps(null);
        fetchPcQuickLaunchAppsAsync(ep);
    }

    private void applyDetailStatusBadge(HostEndpoint ep, boolean isOnline) {
        if (detailStatusPill == null || detailStatusDot == null || lblDetailStatusText == null) return;
        if (isOnline) {
            detailStatusPill.setBackground(roundedBg(0xFF141A29, 14));
            detailStatusDot.setBackground(roundedBg(0xFF10B981, 4));
            String rt = (ep != null && ep.liveRouteTag != null && !ep.liveRouteTag.isEmpty())
                    ? ep.liveRouteTag.replace("● ", "").replace("⚡", "").replace("☁", "").trim()
                    : "在线";
            lblDetailStatusText.setText(I18n.t(rt.contains("在线") ? rt : ("在线 · " + rt)));
            lblDetailStatusText.setTextColor(Color.WHITE);
        } else {
            detailStatusPill.setBackground(roundedBg(cPillBg, 14));
            detailStatusDot.setBackground(roundedBg(0xFF94A3B8, 4));
            lblDetailStatusText.setText(I18n.t("离线"));
            lblDetailStatusText.setTextColor(cSubText);
        }
    }

    private void onWanPresenceUpdated() {
        renderControllableDevices();
        if (detailOverlay != null && detailOverlay.getVisibility() == View.VISIBLE && detailDevice != null) {
            String key = detailDevice.stableKey();
            HostEndpoint matchedOnline = null;
            for (HostEndpoint ep : collectOnlineEndpoints()) {
                if (key.equals(ep.stableKey())) {
                    matchedOnline = ep;
                    break;
                }
            }
            if (matchedOnline != null) {
                detailDevice = matchedOnline;
                detailDeviceOnline = true;
                if (lblDetailTitle != null) {
                    lblDetailTitle.setText(matchedOnline.hostName != null && !matchedOnline.hostName.isEmpty()
                            ? matchedOnline.hostName : ("电脑 " + matchedOnline.displayCode()));
                }
                applyDetailStatusBadge(matchedOnline, true);
            } else {
                detailDeviceOnline = false;
                applyDetailStatusBadge(detailDevice, false);
            }
        }
    }

    private void closeDeviceDetail() {
        detailDevice = null;
        detailOverlay.animate().cancel();
        detailOverlay.animate().withLayer().translationX(dp(30)).alpha(0f)
                .setDuration(165).setInterpolator(new android.view.animation.PathInterpolator(0.4f, 0f, 1f, 1f))
                .withEndAction(() -> {
                    if (detailDevice == null) {
                        detailOverlay.setVisibility(View.GONE);
                        detailOverlay.setTranslationX(0f);
                        detailOverlay.setAlpha(1f);
                    }
                }).start();
    }

    private void renderDetailQuickLaunchApps(JSONArray apps) {
        if (detailQuickLaunchContainer == null) return;
        detailQuickLaunchContainer.removeAllViews();

        if (apps == null || apps.length() == 0) {
            detailQuickLaunchContainer.setGravity(Gravity.CENTER);
            FrameLayout plusCircle = new FrameLayout(this);
            plusCircle.setBackground(roundedBg(cPillBg, 24));
            ImageView plusIv = new ImageView(this);
            plusIv.setImageDrawable(StreamIcons.create(StreamIcons.PLUS, cSubText, dp(20)));
            plusCircle.addView(plusIv, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
            detailQuickLaunchContainer.addView(plusCircle, new LinearLayout.LayoutParams(dp(46), dp(46)));

            TextView tv = new TextView(this);
            tv.setText("添加应用");
            tv.setTextColor(cSubText);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(10), 0, 0);
            LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tvLp.gravity = Gravity.CENTER_HORIZONTAL;
            detailQuickLaunchContainer.addView(tv, tvLp);

            detailQuickLaunchContainer.setOnClickListener(v ->
                    Toast.makeText(this, I18n.t("在电脑端 NovaLink 首页「快速启动」添加常用程序后，将自动同步到此一键远程启动"), Toast.LENGTH_LONG).show());
            return;
        }

        detailQuickLaunchContainer.setGravity(Gravity.TOP | Gravity.START);
        detailQuickLaunchContainer.setOnClickListener(null);
        for (int i = 0; i < apps.length(); i++) {
            JSONObject a = apps.optJSONObject(i);
            if (a == null) continue;
            final String id = a.optString("id", "");
            final String name = a.optString("name", "应用");
            final String emoji = a.optString("iconEmoji", "🚀");

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable bg = roundedBg(cCard, 12);
            bg.setStroke(dp(0.8f), cBorder);
            row.setBackground(bg);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rLp.topMargin = dp(8);

            TextView ic = new TextView(this);
            ic.setText(emoji);
            ic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            row.addView(ic);

            TextView tv = new TextView(this);
            tv.setText(name);
            tv.setTextColor(cText);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setPadding(dp(10), 0, 0, 0);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView run = new TextView(this);
            run.setText("启动 ›");
            run.setTextColor(cAccent);
            run.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            run.setTypeface(null, Typeface.BOLD);
            row.addView(run);

            row.setOnClickListener(v -> triggerRemoteQuickLaunch(detailDevice, id, name));
            detailQuickLaunchContainer.addView(row, rLp);
        }
    }

    private void fetchPcQuickLaunchAppsAsync(final HostEndpoint ep) {
        if (ep == null) return;
        final String host = ep.preferredFileTransferHost();
        if (host == null || host.isEmpty()) return;
        final SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        final String auth = (ep.auth != null && !ep.auth.isEmpty()) ? ep.auth : sp.getString("auth_" + ep.deviceId, "");

        new Thread(() -> {
            try {
                String urlStr = "http://" + GameStreamHttp.formatUrlHost(host) + ":" + ep.coordPort
                        + "/api/v1/quicklaunch/list?auth=" + URLEncoder.encode(auth, "UTF-8");
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(2000);
                if (conn.getResponseCode() == 200) {
                    JSONObject obj = new JSONObject(readAllString(conn.getInputStream()));
                    final JSONArray apps = obj.optJSONArray("apps");
                    runOnUiThread(() -> {
                        if (detailDevice != null && detailDevice.stableKey().equals(ep.stableKey())) {
                            renderDetailQuickLaunchApps(apps);
                        }
                    });
                }
            } catch (Throwable ignored) {}
        }, "MoonShine-QuickLaunch").start();
    }

    private void triggerRemoteQuickLaunch(HostEndpoint ep, String appId, String appName) {
        if (ep == null) return;
        String host = ep.preferredFileTransferHost();
        if (host == null || host.isEmpty()) return;
        String auth = (ep.auth != null && !ep.auth.isEmpty()) ? ep.auth : getSharedPreferences(PREFS, MODE_PRIVATE).getString("auth_" + ep.deviceId, "");
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("id", appId);
                body.put("auth", auth);
                String url = "http://" + GameStreamHttp.formatUrlHost(host) + ":" + ep.coordPort + "/api/v1/quicklaunch/run";
                GameStreamHttp.postJson(url, body.toString(), 4000);
                runOnUiThread(() -> Toast.makeText(this, "已在电脑启动「" + appName + "」", Toast.LENGTH_SHORT).show());
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this, "启动失败：" + t.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void showRemoteTerminalDialog(HostEndpoint ep) {
        EditText et = makeEditText("输入 PowerShell 命令，如 hostname", InputType.TYPE_CLASS_TEXT);
        et.setText("hostname; Get-Date");
        LiquidGlassDialog.showCustom(this, darkTheme, "远程终端 · " + ep.hostName, null, et, "执行", "取消", false, () -> {
            String cmd = et.getText().toString().trim();
            if (cmd.isEmpty()) return;
            String host = ep.preferredFileTransferHost();
            String auth = (ep.auth != null && !ep.auth.isEmpty()) ? ep.auth : getSharedPreferences(PREFS, MODE_PRIVATE).getString("auth_" + ep.deviceId, "");
            new Thread(() -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("command", cmd);
                    body.put("auth", auth);
                    String url = "http://" + GameStreamHttp.formatUrlHost(host) + ":" + ep.coordPort + "/api/v1/terminal/exec";
                    String resp = GameStreamHttp.postJson(url, body.toString(), 10000);
                    JSONObject j = new JSONObject(resp);
                    String out = j.optBoolean("ok", false)
                            ? (j.optString("stdout", "") + "\n" + j.optString("stderr", "")).trim()
                            : j.optString("error", "执行失败");
                    runOnUiThread(() -> LiquidGlassDialog.showMessage(
                            this, darkTheme, "终端输出", out.isEmpty() ? "(执行完成，无输出)" : out, "确定", true));
                } catch (Throwable t) {
                    runOnUiThread(() -> Toast.makeText(this, "终端请求失败：" + t.getMessage(), Toast.LENGTH_LONG).show());
                }
            }).start();
        });
    }

    private void showDeviceQuickControlsDialog(HostEndpoint ep) {
        String[] actions = {
                "远程开机 (Wake-on-LAN)",
                "锁定电脑屏幕",
                "🔇 被控端静音",
                "🔊 恢复电脑声音",
                "🙈 开启防窥黑屏",
                "🔑 重新输入密码并连接"
        };
        LiquidGlassDialog.showActionList(this, darkTheme, ep.hostName + " · 更多控制", actions, which -> {
            switch (which) {
                case 0: triggerWakeOnLan(ep); break;
                case 1: sendRemoteQuickAction(ep, "lock"); break;
                case 2: sendRemoteQuickAction(ep, "mute"); break;
                case 3: sendRemoteQuickAction(ep, "unmute"); break;
                case 4: sendRemoteQuickAction(ep, "privacy_on"); break;
                case 5: promptLanAuthAndConnect(ep); break;
            }
        });
    }

    private void sendRemoteQuickAction(HostEndpoint ep, String action) {
        String host = ep.preferredFileTransferHost();
        if (host == null || host.isEmpty()) return;
        String auth = (ep.auth != null && !ep.auth.isEmpty()) ? ep.auth : getSharedPreferences(PREFS, MODE_PRIVATE).getString("auth_" + ep.deviceId, "");
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("action", action);
                body.put("auth", auth);
                String url = "http://" + GameStreamHttp.formatUrlHost(host) + ":" + ep.coordPort + "/api/v1/remote-action";
                String resp = GameStreamHttp.postJson(url, body.toString(), 4000);
                JSONObject j = new JSONObject(resp);
                String msg = j.optString("message", j.optString("error", "已完成"));
                runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this, "操作失败：" + t.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    // ==================== TAB 2: 直连与控制 (Image 1 Right Phone: Direct Connect & Control Hub) ====================

    private View buildRemoteVpnTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(106));

        // Image 1 Right Phone Title Header
        TextView tvHead = new TextView(this);
        tvHead.setText("直连与控制 · Direct Connect &\nControl Hub");
        tvHead.setTextColor(cText);
        tvHead.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
        tvHead.setTypeface(null, Typeface.BOLD);
        tvHead.setLineSpacing(dp(3), 1f);
        root.addView(tvHead);

        TextView tvSub = new TextView(this);
        tvSub.setText("快速连接受控端设备 · Device Connection");
        tvSub.setTextColor(cSubText);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        tvSub.setPadding(0, dp(4), 0, dp(14));
        root.addView(tvSub);

        // Device ID Label + Big Champagne-Gold 9-Digit Readout with Blinking Cyan Cursor (Image 1 Exact!)
        TextView tvIdCaption = new TextView(this);
        tvIdCaption.setText("设备标识码 · Device ID");
        tvIdCaption.setTextColor(cSubText);
        tvIdCaption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvIdCaption.setTypeface(null, Typeface.BOLD);
        root.addView(tvIdCaption);

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String savedHost = sp.getString("last_tunnel_host", "");

        LinearLayout bigIdRow = new LinearLayout(this);
        bigIdRow.setOrientation(LinearLayout.HORIZONTAL);
        bigIdRow.setGravity(Gravity.CENTER_VERTICAL);
        bigIdRow.setPadding(0, dp(6), 0, dp(14));

        lblDirectIdBigDisplay = new TextView(this);
        lblDirectIdBigDisplay.setText(formatBigDirectId(savedHost));
        lblDirectIdBigDisplay.setTextColor(darkTheme ? 0xFFF2D494 : 0xFFB8862E);
        lblDirectIdBigDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f);
        lblDirectIdBigDisplay.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        lblDirectIdBigDisplay.setLetterSpacing(0.08f);
        lblDirectIdBigDisplay.setSingleLine(true);
        lblDirectIdBigDisplay.setEllipsize(TextUtils.TruncateAt.START);
        bigIdRow.addView(lblDirectIdBigDisplay);

        directIdCursorView = new View(this);
        directIdCursorView.setBackground(roundedBg(0xFF3FE3C5, 2));
        LinearLayout.LayoutParams curLp = new LinearLayout.LayoutParams(dp(2.5f), dp(28));
        curLp.leftMargin = dp(4);
        bigIdRow.addView(directIdCursorView, curLp);
        root.addView(bigIdRow);

        // Start smooth blinking cyan cursor animation
        uiBlinkHandler.removeCallbacksAndMessages(null);
        cursorBlinkRunnable = new Runnable() {
            boolean vis = true;
            @Override
            public void run() {
                if (directIdCursorView != null) {
                    vis = !vis;
                    directIdCursorView.animate().alpha(vis ? 1f : 0.15f).setDuration(260).start();
                }
                uiBlinkHandler.postDelayed(this, 620);
            }
        };
        uiBlinkHandler.postDelayed(cursorBlinkRunnable, 620);

        // Split Middle Section: Left = 3x4 Tactile Glass Water-Droplet Keypad | Right = Glowing Cyan QR Viewfinder Card
        LinearLayout splitRow = new LinearLayout(this);
        splitRow.setOrientation(LinearLayout.HORIZONTAL);
        splitRow.setBaselineAligned(false);

        LinearLayout keypadCol = new LinearLayout(this);
        keypadCol.setOrientation(LinearLayout.VERTICAL);
        final String[][] padKeys = {
                { "1", "2", "3" },
                { "4", "5", "6" },
                { "7", "8", "9" },
                { "·", "0", "⌫" }
        };
        for (int r = 0; r < 4; r++) {
            LinearLayout keyRow = new LinearLayout(this);
            keyRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                final String key = padKeys[r][c];
                TextView btn = new TextView(this);
                btn.setText(key);
                btn.setTextColor(darkTheme ? 0xFFF2D494 : cText);
                btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, "⌫".equals(key) ? 16.5f : 18f);
                btn.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                btn.setGravity(Gravity.CENTER);
                btn.setBackground(new LiquidDropletBar.WaterDropletDrawable(dp(12), 0xFFE8C684, false, darkTheme));
                attachPressSpring(btn, 0.90f);
                btn.setOnClickListener(v -> {
                    DisplayScaleHelper.vibrateTick(v, this, false);
                    if (inputTunnelHost == null) return;
                    String cur = inputTunnelHost.getText() != null ? inputTunnelHost.getText().toString() : "";
                    if ("⌫".equals(key)) {
                        if (!cur.isEmpty()) {
                            cur = cur.substring(0, cur.length() - 1);
                            inputTunnelHost.setText(cur);
                        }
                    } else if ("·".equals(key)) {
                        if (!cur.isEmpty() && !cur.endsWith(".")) {
                            inputTunnelHost.setText(cur + ".");
                        }
                    } else {
                        if (cur.length() < 32) {
                            inputTunnelHost.setText(cur + key);
                        }
                    }
                    inputTunnelHost.setSelection(inputTunnelHost.getText().length());
                });
                LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(0, dp(45), 1f);
                if (c < 2) kLp.rightMargin = dp(7);
                keyRow.addView(btn, kLp);
            }
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r < 3) rLp.bottomMargin = dp(7);
            keypadCol.addView(keyRow, rLp);
        }

        LinearLayout.LayoutParams kpColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.12f);
        kpColLp.rightMargin = dp(10);
        splitRow.addView(keypadCol, kpColLp);

        LiquidDropletBar.QrViewfinderCardView qrCard = new LiquidDropletBar.QrViewfinderCardView(this, darkTheme);
        attachPressSpring(qrCard, 0.95f);
        qrCard.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            startActivityForResult(new Intent(this, QrScanActivity.class), REQ_QR);
            overridePendingTransition(R.anim.page_slide_in_right, R.anim.page_fade_out);
        });
        splitRow.addView(qrCard, new LinearLayout.LayoutParams(0, dp(201), 0.96f));
        root.addView(splitRow);

        // Quick Actions 2x2 Glass Water-Droplet Grid (Image 1 Exact!)
        TextView qaTitle = new TextView(this);
        qaTitle.setText("快捷操作 · Quick Actions");
        qaTitle.setTextColor(cSubText);
        qaTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        qaTitle.setTypeface(null, Typeface.BOLD);
        qaTitle.setPadding(0, dp(16), 0, dp(9));
        root.addView(qaTitle);

        LinearLayout qaRow1 = new LinearLayout(this);
        qaRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout qaWol = makeDirectQuickTile(StreamIcons.BOOST, 0xFFE8C684, "远程唤醒", "Wake on LAN", v -> {
            HostEndpoint ep = pickDefaultQuickActionHost();
            if (ep != null) triggerWakeOnLan(ep);
            else Toast.makeText(this, "请先配对至少一台主机", Toast.LENGTH_SHORT).show();
        });
        LinearLayout qaFile = makeDirectQuickTile(StreamIcons.FILE_XFER, 0xFFE8C684, "文件互传", "File Transfer", v -> switchTab(3));
        LinearLayout.LayoutParams q1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        q1Lp.rightMargin = dp(9);
        qaRow1.addView(qaWol, q1Lp);
        qaRow1.addView(qaFile, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(qaRow1);

        LinearLayout qaRow2 = new LinearLayout(this);
        qaRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout qaTerm = makeDirectQuickTile(StreamIcons.TERMINAL, 0xFFE8C684, "远程终端", "Terminal", v -> {
            HostEndpoint ep = pickDefaultQuickActionHost();
            if (ep != null) showRemoteTerminalDialog(ep);
            else Toast.makeText(this, "请先配对至少一台主机", Toast.LENGTH_SHORT).show();
        });
        LinearLayout qaVdd = makeDirectQuickTile(StreamIcons.DISPLAY, 0xFFE8C684, "虚拟屏设置", "Virtual Display", v -> switchTab(4));
        LinearLayout.LayoutParams q2Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        q2Lp.rightMargin = dp(9);
        qaRow2.addView(qaTerm, q2Lp);
        qaRow2.addView(qaVdd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(qaRow2, topLp(9));

        // Direct Connect Details & Action Card (Preserves full WAN ID / Pairing Code / Relay / Quick Link support!)
        LinearLayout tunnelCard = makeCard();
        LinearLayout tcHead = new LinearLayout(this);
        tcHead.setOrientation(LinearLayout.HORIZONTAL);
        tcHead.setGravity(Gravity.CENTER_VERTICAL);
        tcHead.addView(makeSectionTitle("直连凭证与连接"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnLinkCode = new TextView(this);
        btnLinkCode.setText("口令直连 ↗");
        btnLinkCode.setTextColor(darkTheme ? 0xFF3FE3C5 : 0xFF0F766E);
        btnLinkCode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        btnLinkCode.setTypeface(null, Typeface.BOLD);
        btnLinkCode.setBackground(new LiquidDropletBar.WaterDropletDrawable(dp(12), 0xFF3FE3C5, false, darkTheme));
        btnLinkCode.setPadding(dp(10), dp(5), dp(10), dp(5));
        attachPressSpring(btnLinkCode, 0.93f);
        btnLinkCode.setOnClickListener(v -> showQuickLinkConnectDialog());
        tcHead.addView(btnLinkCode);
        tunnelCard.addView(tcHead);

        lblVpnCardStatus = new TextView(this);
        lblVpnCardStatus.setText("直连已就绪");
        lblVpnCardStatus.setTextColor(darkTheme ? 0xFF3FE3C5 : cAccent);
        lblVpnCardStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        lblVpnCardStatus.setTypeface(null, Typeface.BOLD);
        GradientDrawable stBg = roundedBg(cAccentSoft, 12);
        stBg.setStroke(dp(0.8f), darkTheme ? 0x353FE3C5 : 0x30D4A553);
        lblVpnCardStatus.setBackground(stBg);
        lblVpnCardStatus.setPadding(dp(12), dp(8), dp(12), dp(8));
        tunnelCard.addView(lblVpnCardStatus, topLp(10));

        TextView lblIdField = makeHint("识别码 / 域名 / IP");
        inputTunnelHost = makeEditText("", InputType.TYPE_CLASS_TEXT);
        inputTunnelHost.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        inputTunnelHost.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        inputTunnelHost.setLetterSpacing(0.06f);
        inputTunnelHost.setText(savedHost);
        inputTunnelHost.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (lblDirectIdBigDisplay != null) {
                    lblDirectIdBigDisplay.setText(formatBigDirectId(s != null ? s.toString() : ""));
                }
            }
        });

        TextView lblAuthField = makeHint("配对码 / 访问密码");
        inputAuthCode = makeEditText("", InputType.TYPE_CLASS_TEXT);
        inputAuthCode.setText(sp.getString("last_auth_code", ""));

        TextView lblRelayField = makeHint("自定义中继 (可选)");
        inputCustomRelay = makeEditText("", InputType.TYPE_CLASS_TEXT);
        inputCustomRelay.setText(sp.getString("custom_udp_relay", ""));

        tunnelCard.addView(lblIdField, topLp(10));
        tunnelCard.addView(inputTunnelHost, topLp(4));
        tunnelCard.addView(lblAuthField, topLp(10));
        tunnelCard.addView(inputAuthCode, topLp(4));
        tunnelCard.addView(lblRelayField, topLp(10));
        tunnelCard.addView(inputCustomRelay, topLp(4));

        LinearLayout vpnBtnRow = new LinearLayout(this);
        vpnBtnRow.setOrientation(LinearLayout.HORIZONTAL);

        btnVpnToggle = new Button(this);
        btnVpnToggle.setText("保存配置");
        btnVpnToggle.setAllCaps(false);
        btnVpnToggle.setTextColor(darkTheme ? 0xFFE2E8F0 : cAccent);
        btnVpnToggle.setTypeface(null, Typeface.BOLD);
        btnVpnToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
        btnVpnToggle.setBackground(new LiquidDropletBar.WaterDropletDrawable(dp(16), 0xFF3FE3C5, false, darkTheme));
        btnVpnToggle.setElevation(0f);
        btnVpnToggle.setStateListAnimator(null);
        btnVpnToggle.setPadding(dp(10), dp(12), dp(10), dp(12));
        attachPressSpring(btnVpnToggle, 0.95f);
        btnVpnToggle.setOnClickListener(v -> toggleVpnFromCard());

        btnVpnConnectNow = new Button(this);
        btnVpnConnectNow.setText("立即异地直连");
        btnVpnConnectNow.setAllCaps(false);
        btnVpnConnectNow.setTextColor(darkTheme ? 0xFFFFF8E7 : Color.WHITE);
        btnVpnConnectNow.setTypeface(null, Typeface.BOLD);
        btnVpnConnectNow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f);
        btnVpnConnectNow.setBackground(new LiquidDropletBar.WaterDropletDrawable(dp(16), 0xFFE8C684, true, darkTheme));
        btnVpnConnectNow.setElevation(0f);
        btnVpnConnectNow.setStateListAnimator(null);
        btnVpnConnectNow.setPadding(dp(10), dp(12), dp(10), dp(12));
        attachPressSpring(btnVpnConnectNow, 0.95f);
        btnVpnConnectNow.setOnClickListener(v -> connectByPenetrationHost());

        LinearLayout.LayoutParams vb1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f);
        LinearLayout.LayoutParams vb2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.45f);
        vb2.leftMargin = dp(10);
        vpnBtnRow.addView(btnVpnToggle, vb1);
        vpnBtnRow.addView(btnVpnConnectNow, vb2);
        tunnelCard.addView(vpnBtnRow, topLp(14));

        root.addView(tunnelCard, topLp(14));
        refreshVpnCardUi();

        scroll.addView(root);
        return scroll;
    }

    private String formatBigDirectId(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "000 000 000";
        String clean = raw.trim();
        String digits = clean.replaceAll("\\D", "");
        if (digits.length() == clean.length() && digits.length() <= 12) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < digits.length(); i++) {
                if (i > 0 && i % 3 == 0) sb.append(' ');
                sb.append(digits.charAt(i));
            }
            return sb.toString();
        }
        return clean;
    }

    private LinearLayout makeDirectQuickTile(int iconKind, int iconColor, String titleCn, String subEn, View.OnClickListener click) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setBackground(new LiquidDropletBar.WaterDropletDrawable(dp(16), 0xFFE8C684, false, darkTheme));
        tile.setPadding(dp(13), dp(12), dp(11), dp(12));
        attachPressSpring(tile, 0.94f);
        tile.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            if (click != null) click.onClick(v);
        });

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, darkTheme ? iconColor : 0xFFB8862E, dp(20)));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        iLp.rightMargin = dp(10);
        tile.addView(iv, iLp);

        LinearLayout txtCol = new LinearLayout(this);
        txtCol.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(titleCn);
        t1.setTextColor(cText);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f);
        t1.setTypeface(null, Typeface.BOLD);
        t1.setSingleLine(true);
        TextView t2 = new TextView(this);
        t2.setText(subEn);
        t2.setTextColor(cSubText);
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        t2.setSingleLine(true);
        txtCol.addView(t1);
        txtCol.addView(t2);
        tile.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return tile;
    }

    private HostEndpoint pickDefaultQuickActionHost() {
        if (activeTransferHost != null) return activeTransferHost;
        List<HostEndpoint> saved = SavedHostsStore.loadAll(this);
        if (saved != null && !saved.isEmpty()) return saved.get(0);
        if (!discoveredHosts.isEmpty()) return discoveredHosts.get(0);
        return null;
    }

    // ==================== TAB 2: 跨端文件传输 ====================

    private View buildAssistAndTransferTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(104));

        root.addView(makeEditorialHeader("NOVALINK · TRANSFER", "跨端文件"));

        // Spatial File Transfer Hero Card
        LinearLayout topCard = makeCard();
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.addView(makeSectionTitle("高速文件互传"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnPickHost = new Button(this);
        btnPickHost.setText("切换电脑 ▾");
        btnPickHost.setAllCaps(false);
        btnPickHost.setTextColor(darkTheme ? 0xFF3FE3C5 : cAccent);
        btnPickHost.setTypeface(null, Typeface.BOLD);
        btnPickHost.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btnPickHost.setBackground(roundedBg(cAccentSoft, 12));
        btnPickHost.setElevation(0f);
        btnPickHost.setStateListAnimator(null);
        btnPickHost.setPadding(dp(11), dp(6), dp(11), dp(6));
        btnPickHost.setMinHeight(0); btnPickHost.setMinimumHeight(0);
        btnPickHost.setOnClickListener(v -> showTransferTargetPicker());
        headRow.addView(btnPickHost);
        topCard.addView(headRow);

        lblTransferTarget = makeHint("目标电脑：自动选择当前在线电脑");
        topCard.addView(lblTransferTarget);
        lblTransferStatus = makeHint("不限速批量互传 · 下载保存在「下载/MoonShineLink」");
        topCard.addView(lblTransferStatus);

        transferProgressCard = new LinearLayout(this);
        transferProgressCard.setOrientation(LinearLayout.VERTICAL);
        transferProgressCard.setBackground(new GlassCardDrawable(cSubCard, darkTheme, dp(14)));
        transferProgressCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        transferProgressCard.setVisibility(View.GONE);

        lblTransferProgTitle = new TextView(this);
        lblTransferProgTitle.setTextColor(cText);
        lblTransferProgTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lblTransferProgTitle.setTypeface(null, Typeface.BOLD);
        lblTransferProgTitle.setSingleLine(true);
        lblTransferProgTitle.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        transferProgressCard.addView(lblTransferProgTitle);

        pbTransferProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pbTransferProgress.setMax(100);
        pbTransferProgress.setProgress(0);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        pbLp.topMargin = dp(6);
        pbLp.bottomMargin = dp(5);
        transferProgressCard.addView(pbTransferProgress, pbLp);

        lblTransferProgDetail = new TextView(this);
        lblTransferProgDetail.setTextColor(cSubText);
        lblTransferProgDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        transferProgressCard.addView(lblTransferProgDetail);
        topCard.addView(transferProgressCard, topLp(8));

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnSend = new Button(this);
        btnSend.setText("发送文件到电脑");
        btnSend.setAllCaps(false);
        btnSend.setTextColor(Color.WHITE);
        btnSend.setTypeface(null, Typeface.BOLD);
        btnSend.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btnSend.setBackground(makePrimaryGradient(14));
        btnSend.setElevation(0f);
        btnSend.setStateListAnimator(null);
        btnSend.setPadding(dp(10), dp(11), dp(10), dp(11));
        attachPressSpring(btnSend, 0.95f);
        btnSend.setOnClickListener(v -> pickFileToUpload());

        Button btnRef = new Button(this);
        btnRef.setText("↻ 刷新共享");
        btnRef.setAllCaps(false);
        btnRef.setTextColor(darkTheme ? 0xFFCBD5E1 : cAccent);
        btnRef.setTypeface(null, Typeface.BOLD);
        btnRef.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        GradientDrawable refBg = roundedBg(cPillBg, 14);
        refBg.setStroke(dp(0.8f), cBorder);
        btnRef.setBackground(refBg);
        btnRef.setElevation(0f);
        btnRef.setStateListAnimator(null);
        btnRef.setPadding(dp(10), dp(11), dp(10), dp(11));
        attachPressSpring(btnRef, 0.95f);
        btnRef.setOnClickListener(v -> refreshTransferPcFiles());

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f);
        b2.leftMargin = dp(10);
        btnRow.addView(btnSend, b1);
        btnRow.addView(btnRef, b2);
        topCard.addView(btnRow, topLp(12));
        root.addView(topCard);

        LinearLayout listCard = makeCard();
        listCard.addView(makeSectionTitle("电脑共享文件"));
        pcSharedFilesPanel = new LinearLayout(this);
        pcSharedFilesPanel.setOrientation(LinearLayout.VERTICAL);
        listCard.addView(pcSharedFilesPanel, topLp(6));
        root.addView(listCard, cardLp());

        LinearLayout logCard = makeCard();
        logCard.addView(makeSectionTitle("最近传输记录"));
        transferLogPanel = new LinearLayout(this);
        transferLogPanel.setOrientation(LinearLayout.VERTICAL);
        logCard.addView(transferLogPanel, topLp(6));
        renderTransferLogs();
        root.addView(logCard, cardLp());

        scroll.addView(root);
        return scroll;
    }

    // ==================== TAB 3: 偏好设置 (Luxury Bento Studio Control Center) ====================

    private View buildProfileSettingsTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(108));

        root.addView(makeEditorialHeader("NOVALINK · STUDIO", "偏好设置"));

        // Flagship Identity Banner Card
        LinearLayout brandCard = new LinearLayout(this);
        brandCard.setOrientation(LinearLayout.HORIZONTAL);
        brandCard.setGravity(Gravity.CENTER_VERTICAL);
        brandCard.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(22)));
        brandCard.setElevation(0f);
        brandCard.setPadding(dp(16), dp(16), dp(16), dp(16));

        FrameLayout logoHalo = new FrameLayout(this);
        logoHalo.setBackground(makePrimaryGradient(15));
        logoHalo.setPadding(dp(2), dp(2), dp(2), dp(2));
        ImageView brandLogo = new ImageView(this);
        brandLogo.setImageResource(R.mipmap.ic_launcher);
        logoHalo.addView(brandLogo, new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER));
        brandCard.addView(logoHalo, new LinearLayout.LayoutParams(dp(50), dp(50)));

        LinearLayout brandInfo = new LinearLayout(this);
        brandInfo.setOrientation(LinearLayout.VERTICAL);
        brandInfo.setPadding(dp(14), 0, 0, 0);

        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView brandName = new TextView(this);
        brandName.setText("NovaLink");
        brandName.setTextColor(cText);
        brandName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.8f);
        brandName.setTypeface(null, Typeface.BOLD);
        nameRow.addView(brandName);

        TextView proBadge = new TextView(this);
        proBadge.setText("v" + com.moonshinelink.app.net.ClientIdentity.APP_VERSION);
        proBadge.setTextColor(0xFF0A0F1A);
        proBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        proBadge.setTypeface(null, Typeface.BOLD);
        GradientDrawable goldBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFFFDE68A, 0xFFF59E0B});
        goldBg.setCornerRadius(dp(8));
        proBadge.setBackground(goldBg);
        proBadge.setPadding(dp(6.5f), dp(2), dp(6.5f), dp(2));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.leftMargin = dp(8);
        nameRow.addView(proBadge, pbLp);

        TextView brandTag = new TextView(this);
        brandTag.setText("UltraLink v7.2 · 适配 " + phoneNativeW + "×" + phoneNativeH + " 120Hz");
        brandTag.setTextColor(cSubText);
        brandTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        brandTag.setPadding(0, dp(4), 0, 0);

        brandInfo.addView(nameRow);
        brandInfo.addView(brandTag);
        brandCard.addView(brandInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(brandCard);

        // 2x2 Visual Bento Quick Selector Grid
        lblRowQualityVal = new TextView(this);
        lblRowTouchVal = new TextView(this);
        lblRowScaleVal = new TextView(this);
        TextView lblThemeVal = new TextView(this);
        lblThemeVal.setText(darkTheme ? "深色" : "浅色");

        LinearLayout bentoR1 = new LinearLayout(this);
        bentoR1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout btQual = makeBentoSelectorTile(StreamIcons.QUALITY, 0xFFE8C684, "默认画质", lblRowQualityVal, v -> showQualityPickerDialog());
        LinearLayout btTouch = makeBentoSelectorTile(StreamIcons.TOUCH, 0xFF3FE3C5, "默认触控", lblRowTouchVal, v -> showTouchModePickerDialog());
        LinearLayout.LayoutParams br1a = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        br1a.rightMargin = dp(10);
        bentoR1.addView(btQual, br1a);
        bentoR1.addView(btTouch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(bentoR1, topLp(14));

        LinearLayout bentoR2 = new LinearLayout(this);
        bentoR2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout btScale = makeBentoSelectorTile(StreamIcons.RULER, 0xFF8B5CF6, "界面缩放", lblRowScaleVal, v -> showUiScalePickerDialog());
        LinearLayout btTheme = makeBentoSelectorTile(StreamIcons.MOON, 0xFFF59E0B, "外观主题", lblThemeVal, v -> toggleTheme());
        LinearLayout.LayoutParams br2a = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        br2a.rightMargin = dp(10);
        bentoR2.addView(btScale, br2a);
        bentoR2.addView(btTheme, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(bentoR2, topLp(10));

        // Prominent Language Selector Card (Auto / 简体中文 / English / 繁體中文 / 日本語)
        LinearLayout langCard = new LinearLayout(this);
        langCard.setOrientation(LinearLayout.HORIZONTAL);
        langCard.setGravity(Gravity.CENTER_VERTICAL);
        langCard.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(18)));
        langCard.setElevation(0f);
        langCard.setPadding(dp(16), dp(14), dp(14), dp(14));
        FrameLayout langIconBox = new FrameLayout(this);
        langIconBox.setBackground(roundedBg(0x223FE3C5, 10));
        ImageView langIv = new ImageView(this);
        langIv.setImageDrawable(StreamIcons.create(StreamIcons.NETWORK, 0xFF3FE3C5, dp(18)));
        langIconBox.addView(langIv, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        langCard.addView(langIconBox, new LinearLayout.LayoutParams(dp(34), dp(34)));

        TextView langTitle = new TextView(this);
        langTitle.setText("界面语言");
        langTitle.setTextColor(cText);
        langTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f);
        langTitle.setTypeface(null, Typeface.BOLD);
        langTitle.setPadding(dp(12), 0, dp(8), 0);
        langCard.addView(langTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView langVal = new TextView(this);
        langVal.setText(I18n.getSettingDisplayLabel() + "  ›");
        langVal.setTextColor(darkTheme ? 0xFF3FE3C5 : cAccent);
        langVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f);
        langVal.setTypeface(null, Typeface.BOLD);
        langCard.addView(langVal);
        attachPressSpring(langCard, 0.97f);
        langCard.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            showLanguagePickerDialog();
        });
        root.addView(langCard, topLp(10));

        // Grouped Card 1: 串流与网络性能
        swP2pSmart = new TogglePillView(this);
        swScreenWall = new TogglePillView(this);
        swHevc = new TogglePillView(this);
        swAudio = new TogglePillView(this);
        swHud = new TogglePillView(this);
        swHaptic = new TogglePillView(this);
        swReconnect = new TogglePillView(this);
        swDark = new TogglePillView(this);

        TextView grp1Lbl = makeMicroGroupLabel("串流与网络性能");
        root.addView(grp1Lbl);
        LinearLayout perfCard = makeCard();
        perfCard.setPadding(dp(16), dp(4), dp(14), dp(4));
        lblRowStreamFpsVal = new TextView(this);
        lblRowWallQualityVal = new TextView(this);
        lblRowWallFpsVal = new TextView(this);
        perfCard.addView(makeCleanActionListRow(StreamIcons.BOOST, "默认帧率", lblRowStreamFpsVal, v -> showStreamFpsPickerDialog()));
        perfCard.addView(makeListDivider());
        perfCard.addView(makeCleanSwitchListRow(StreamIcons.WINDOWS, "首页屏幕墙", swScreenWall, () -> {
            screenWallEnabled = !screenWallEnabled;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("screen_wall_enabled", screenWallEnabled).apply();
            refreshSettingsWidgets();
            if (!screenWallEnabled && currentTab == 0) screenWallClient.stopAll();
        }));
        perfCard.addView(makeListDivider());
        perfCard.addView(makeCleanActionListRow(StreamIcons.QUALITY, "屏幕墙画质", lblRowWallQualityVal, v -> showWallQualityPickerDialog()));
        perfCard.addView(makeListDivider());
        perfCard.addView(makeCleanActionListRow(StreamIcons.BOOST, "屏幕墙帧率", lblRowWallFpsVal, v -> showWallFpsPickerDialog()));
        perfCard.addView(makeListDivider());
        perfCard.addView(makeCleanSwitchListRow(StreamIcons.DISPLAY, "HEVC 硬解优先", swHevc, () -> {
            preferHevc = !preferHevc;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("prefer_hevc", preferHevc).apply();
            refreshSettingsWidgets();
        }));
        perfCard.addView(makeListDivider());
        perfCard.addView(makeCleanSwitchListRow(StreamIcons.BOOST, "弱网低延迟保护", swP2pSmart, () -> {
            p2pSmartOpt = !p2pSmartOpt;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("p2p_smart_opt", p2pSmartOpt).apply();
            refreshSettingsWidgets();
        }));
        perfCard.addView(makeListDivider());
        perfCard.addView(makeCleanSwitchListRow(StreamIcons.SHIELD, "断线自动重连", swReconnect, () -> {
            autoReconnect = !autoReconnect;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("auto_reconnect", autoReconnect).apply();
            refreshSettingsWidgets();
        }));
        root.addView(perfCard);

        // Grouped Card 2: 交互与影音体验
        TextView grp2Lbl = makeMicroGroupLabel("交互与影音体验");
        root.addView(grp2Lbl);
        LinearLayout expCard = makeCard();
        expCard.setPadding(dp(16), dp(4), dp(14), dp(4));
        expCard.addView(makeCleanSwitchListRow(StreamIcons.SOUND_ON, "远程音频", swAudio, () -> {
            audioEnabled = !audioEnabled;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("audio_enabled", audioEnabled).apply();
            refreshSettingsWidgets();
        }));
        expCard.addView(makeListDivider());
        expCard.addView(makeCleanSwitchListRow(StreamIcons.NETWORK, "性能状态浮窗", swHud, () -> {
            showHud = !showHud;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("show_hud", showHud).apply();
            refreshSettingsWidgets();
        }));
        expCard.addView(makeListDivider());
        expCard.addView(makeCleanSwitchListRow(StreamIcons.GAMEPAD, "触觉反馈", swHaptic, () -> {
            boolean next = !DisplayScaleHelper.isHapticEnabled(this);
            DisplayScaleHelper.setHapticEnabled(this, next);
            if (next) DisplayScaleHelper.vibrateTick(swHaptic, this, true);
            refreshSettingsWidgets();
        }));
        expCard.addView(makeListDivider());
        expCard.addView(makeCleanSwitchListRow(StreamIcons.MOON, "深色模式", swDark, this::toggleTheme));
        root.addView(expCard);

        // Grouped Card 3: 外接外设
        TextView grp3Lbl = makeMicroGroupLabel("外接外设");
        root.addView(grp3Lbl);
        LinearLayout periphCard = makeCard();
        periphCard.setPadding(dp(16), dp(12), dp(16), dp(12));
        List<com.moonshinelink.app.input.PeripheralInputManager.DeviceInfo> detectedPeriphs =
                com.moonshinelink.app.input.PeripheralInputManager.enumerateDevices(this);
        TextView tvPeriphTitle = new TextView(this);
        tvPeriphTitle.setText(detectedPeriphs.isEmpty()
                ? "未检测到外接设备"
                : "已识别 " + detectedPeriphs.size() + " 台外接设备");
        tvPeriphTitle.setTextColor(cText);
        tvPeriphTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvPeriphTitle.setTypeface(null, Typeface.BOLD);
        periphCard.addView(tvPeriphTitle);

        if (!detectedPeriphs.isEmpty()) {
            TextView tvPeriphSub = new TextView(this);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < detectedPeriphs.size(); i++) {
                com.moonshinelink.app.input.PeripheralInputManager.DeviceInfo d = detectedPeriphs.get(i);
                if (i > 0) sb.append("\n");
                sb.append(d.icon()).append(" ").append(d.name).append(" · ").append(d.badge);
            }
            tvPeriphSub.setText(sb.toString());
            tvPeriphSub.setTextColor(cSubText);
            tvPeriphSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
            tvPeriphSub.setLineSpacing(dp(3), 1f);
            periphCard.addView(tvPeriphSub, topLp(6));
        }
        root.addView(periphCard);

        refreshSettingsWidgets();

        TextView verTv = new TextView(this);
        verTv.setText("NovaLink v" + com.moonshinelink.app.net.ClientIdentity.APP_VERSION + " · UltraLink v7.2 Engine");
        verTv.setTextColor(cSubText);
        verTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        verTv.setGravity(Gravity.CENTER);
        verTv.setPadding(0, dp(18), 0, dp(6));
        root.addView(verTv);

        scroll.addView(root);
        return scroll;
    }

    private void showLanguagePickerDialog() {
        final String[] codes = { I18n.LANG_AUTO, I18n.LANG_ZH_CN, I18n.LANG_EN, I18n.LANG_ZH_TW, I18n.LANG_JA };
        final String[] labels = {
                I18n.t("跟随系统") + " (Auto)",
                "简体中文",
                "English",
                "繁體中文",
                "日本語"
        };
        int curIdx = 0;
        String cur = I18n.getCurrentSetting();
        for (int i = 0; i < codes.length; i++) {
            if (codes[i].equals(cur)) { curIdx = i; break; }
        }
        LiquidGlassDialog.showSingleChoice(this, darkTheme, "选择界面语言", labels, curIdx, which -> {
            I18n.setLanguage(this, codes[which]);
            rebuildUiAnimated();
        });
    }

    private void rebuildUiAnimated() {
        applyThemePalette();
        buildUi();
        if (rootStack != null) {
            rootStack.setAlpha(0f);
            rootStack.setScaleX(0.97f);
            rootStack.setScaleY(0.97f);
            rootStack.post(() -> rootStack.animate().withLayer().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(220).setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)).start());
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (backInvokedCallback != null) {
                try { getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback); } catch (Throwable ignored) {}
            }
            backInvokedCallback = this::handleBackNavigation;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCallback);
        }
        renderControllableDevices();
        refreshVpnCardUi();
    }

    private void toggleTheme() {
        darkTheme = !darkTheme;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("dark_theme", darkTheme)
                .putBoolean("dark_theme_v2", darkTheme)
                .apply();
        rebuildUiAnimated();
    }

    // ==================== CORE NETWORKING, DISCOVERY, VPN & FILE TRANSFER ====================

    private void scanLanHosts() {
        scanLanHosts(null);
    }

    private void scanLanHosts(final Runnable onDone) {
        // Privacy-first: ONLY check online status of PCs already explicitly paired via QR or pairing code!
        // NEVER broadcasts or discovers un-paired stranger PCs on the local Wi-Fi.
        final List<HostEndpoint> pairedHosts = SavedHostsStore.loadAll(this);
        wanPresenceMonitor.refreshNow(pairedHosts);
        new Thread(() -> {
            List<HostEndpoint> hosts = new ArrayList<>();
            try {
                List<HostEndpoint> probed = LanScanner.probePairedHosts(pairedHosts, 900);
                if (probed != null) hosts = probed;
            } catch (Throwable ignored) {}
            final List<HostEndpoint> finalHosts = hosts;
            runOnUiThread(() -> {
                try {
                    discoveredHosts.clear();
                    discoveredHosts.addAll(finalHosts);
                    if (!finalHosts.isEmpty() && activeTransferHost == null) {
                        activeTransferHost = finalHosts.get(0);
                    }
                    renderControllableDevices();
                } finally {
                    if (onDone != null) onDone.run();
                }
            });
        }, "NovaLink-PairedProbe").start();
    }

    private List<HostEndpoint> collectOnlineEndpoints() {
        List<HostEndpoint> all = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        for (HostEndpoint lan : discoveredHosts) {
            HostEndpoint copy = new HostEndpoint();
            copy.hostName = lan.hostName;
            copy.deviceId = lan.deviceId;
            copy.lanIp = lan.lanIp;
            copy.publicIpv6 = lan.publicIpv6;
            copy.macAddress = lan.macAddress;
            copy.customRelays = lan.customRelays;
            copy.relayToken = lan.relayToken;
            copy.pinned = lan.pinned;
            copy.lastConnectedMs = lan.lastConnectedMs;
            copy.udpPort = lan.udpPort > 0 ? lan.udpPort : UltraLinkProtocol.DEFAULT_UDP_PORT;
            copy.coordPort = lan.coordPort;
            copy.nativePort = lan.nativePort;
            copy.auth = lan.auth;
            copy.sunshineReady = lan.sunshineReady;
            WanPresenceMonitor.PresenceState wanSt = wanPresenceMonitor.getOnlineState(lan.deviceId);
            copy.liveRouteTag = (wanSt != null && wanSt.locked) ? "局域网 · 锁屏中" : "局域网";
            all.add(copy);
            seenKeys.add(copy.stableKey());
        }
        // Merge saved PCs confirmed online over WAN via MQTT Retained + Ping/Pong (zero remote connect needed!)
        for (HostEndpoint saved : SavedHostsStore.loadAll(this)) {
            if (saved == null || seenKeys.contains(saved.stableKey())) continue;
            WanPresenceMonitor.PresenceState st = wanPresenceMonitor.getOnlineState(saved.deviceId);
            if (st == null || !st.online) continue;

            HostEndpoint copy = new HostEndpoint();
            copy.hostName = !st.hostName.isEmpty() ? st.hostName : saved.hostName;
            copy.deviceId = saved.deviceId;
            copy.lanIp = !st.lanIp.isEmpty() ? st.lanIp : saved.lanIp;
            copy.tunnelHost = saved.tunnelHost;
            copy.publicIpv6 = !st.publicIpv6.isEmpty() ? st.publicIpv6 : saved.publicIpv6;
            copy.stunIpv4 = saved.stunIpv4;
            copy.macAddress = saved.macAddress;
            copy.httpPort = saved.httpPort;
            copy.httpsPort = saved.httpsPort;
            copy.coordPort = saved.coordPort;
            copy.rtspPort = saved.rtspPort;
            copy.nativePort = saved.nativePort;
            copy.udpPort = st.udpPort > 0 ? st.udpPort : (saved.udpPort > 0 ? saved.udpPort : UltraLinkProtocol.DEFAULT_UDP_PORT);
            copy.auth = saved.auth;
            copy.customRelays = saved.customRelays;
            copy.relayToken = saved.relayToken;
            copy.p2pEnabled = true;
            copy.isP2p = true;
            copy.pinned = saved.pinned;
            copy.lastConnectedMs = saved.lastConnectedMs;
            copy.liveLatencyMs = st.rttMs;
            if (st.locked) {
                copy.liveRouteTag = "异地在线 · 锁屏中";
            } else if (!copy.publicIpv6.isEmpty()) {
                copy.liveRouteTag = "异地在线 · IPv6";
            } else {
                copy.liveRouteTag = "异地在线";
            }
            all.add(copy);
            seenKeys.add(copy.stableKey());
        }
        return all;
    }

    // ==================== CUSTOM COVER IMAGE (REPLACES SCREEN WALL) ====================

    private File getCoverFile(String key) {
        String safe = (key == null || key.isEmpty()) ? "default" : key.replaceAll("[^a-zA-Z0-9_]", "_");
        return new File(getFilesDir(), "cover_" + safe + ".jpg");
    }

    private Bitmap loadCustomCover(HostEndpoint ep) {
        String key = ep != null ? ep.stableKey() : "default";
        if (customCoverCache.containsKey(key)) return customCoverCache.get(key);
        File f = getCoverFile(key);
        if (!f.exists()) f = getCoverFile("default");
        if (!f.exists()) return null;
        try {
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bmp != null) customCoverCache.put(key, bmp);
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void pickCustomCoverFor(String key) {
        pendingCoverKey = (key == null || key.isEmpty()) ? "default" : key;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        startActivityForResult(intent, REQ_PICK_COVER);
    }

    private void clearCustomCover(String key) {
        String k = (key == null || key.isEmpty()) ? "default" : key;
        try {
            File f = getCoverFile(k);
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {}
        customCoverCache.remove(k);
        if (detailDevice != null && detailHeroImage != null && detailDevice.stableKey().equals(k)) {
            detailHeroImage.setImageBitmap(loadCustomCover(detailDevice));
        }
        renderControllableDevices();
        Toast.makeText(this, "已恢复默认封面", Toast.LENGTH_SHORT).show();
    }

    private void saveCustomCoverFromUri(final String key, final Uri uri) {
        new Thread(() -> {
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    BitmapFactory.decodeStream(is, null, bounds);
                }
                int sample = 1;
                while (bounds.outWidth / sample > 1280 || bounds.outHeight / sample > 1280) {
                    sample *= 2;
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                Bitmap bmp;
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    bmp = BitmapFactory.decodeStream(is, null, opts);
                }
                if (bmp == null) throw new Exception("无法解析所选图片");
                File outFile = getCoverFile(key);
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, fos);
                }
                final Bitmap finalBmp = bmp;
                runOnUiThread(() -> {
                    customCoverCache.put(key, finalBmp);
                    if (detailDevice != null && detailHeroImage != null && detailDevice.stableKey().equals(key)) {
                        detailHeroImage.setImageBitmap(finalBmp);
                    }
                    renderControllableDevices();
                    Toast.makeText(this, "已更新自定义封面", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "设置封面失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }, "NovaLink-Cover").start();
    }

    private void refreshVpnCardUi() {
        if (lblVpnCardStatus == null || btnVpnToggle == null) return;
        String v6Info = !cachedLocalIpv6.isEmpty() ? "✅ 本机公网 IPv6 就绪" : "IPv4 STUN 打洞模式";
        lblVpnCardStatus.setText(I18n.t(v6Info + " · 零VPN加密直连"));
        btnVpnToggle.setText(I18n.t("保存中继/刷新"));
    }

    private void toggleVpnFromCard() {
        String relay = inputCustomRelay != null ? inputCustomRelay.getText().toString().trim() : "";
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("custom_udp_relay", relay).apply();
        new Thread(() -> {
            cachedLocalIpv6 = WanDirectClient.detectLocalGlobalIpv6();
            runOnUiThread(() -> {
                refreshVpnCardUi();
                Toast.makeText(this, relay.isEmpty() ? "已刷新 UltraLink v7.1 状态" : "已保存自建 UDP 中继：" + relay, Toast.LENGTH_SHORT).show();
            });
        }, "MS7-Refresh").start();
    }

    private void connectByPenetrationHost() {
        String digits = inputTunnelHost.getText().toString().trim().replaceAll("[^0-9]", "");
        String auth = inputAuthCode.getText().toString().trim();
        String relay = inputCustomRelay != null ? inputCustomRelay.getText().toString().trim() : "";
        if (digits.length() != 9) {
            Toast.makeText(this, "请输入 9 位电脑识别码", Toast.LENGTH_SHORT).show();
            return;
        }
        if (auth.isEmpty()) {
            Toast.makeText(this, "首次连接必须输入电脑端 6 位配对码 / 访问密码", Toast.LENGTH_LONG).show();
            return;
        }
        HostEndpoint ep = new HostEndpoint();
        ep.deviceId = digits;
        ep.hostName = "远程电脑 " + ep.displayCode();
        ep.udpPort = UltraLinkProtocol.DEFAULT_UDP_PORT;
        ep.coordPort = 47991;
        ep.nativePort = 47995;
        ep.p2pEnabled = true;
        ep.isP2p = true;
        ep.auth = auth;
        ep.customRelays = relay;

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("last_tunnel_host", ep.displayCode())
                .putString("last_auth_code", auth)
                .putString("custom_udp_relay", relay)
                .apply();
        SavedHostsStore.saveOrUpdate(this, ep);

        activeTransferHost = ep;
        launchStream(ep);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_QR && resultCode == RESULT_OK && data != null) {
            HostEndpoint ep = HostEndpoint.parseQrOrUrl(data.getStringExtra("qr_text"));
            if (ep == null) {
                Toast.makeText(this, "未识别的二维码内容", Toast.LENGTH_LONG).show();
                return;
            }
            SharedPreferences.Editor ed = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
            if (!ep.deviceId.isEmpty()) ed.putString("last_tunnel_host", ep.displayCode());
            if (!ep.deviceId.isEmpty() && !ep.auth.isEmpty()) ed.putString("auth_" + ep.deviceId, ep.auth);
            ed.apply();
            com.moonshinelink.app.net.ClientIdentity.sendHeartbeatAsync(this, ep, ep.auth, true);
            activeTransferHost = ep;
            launchStream(ep);
        } else if (requestCode == REQ_PICK_FILE && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) uploadUrisToPc(uris);
        } else if (requestCode == REQ_PICK_COVER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            saveCustomCoverFromUri(pendingCoverKey != null ? pendingCoverKey : "default", data.getData());
        } else if (requestCode == REQ_STREAM && resultCode == RESULT_OK && data != null
                && data.getBooleanExtra(StreamActivity.RESULT_OPEN_TRANSFER, false)) {
            closeDeviceDetail();
            switchTab(3);
        }
    }

    private void launchStream(HostEndpoint ep) {
        screenWallClient.stopAll();
        screenWallClient.clearCache();
        syncPreferencesFromStore();
        SavedHostsStore.saveOrUpdate(this, ep);
        renderControllableDevices();

        Intent intent = new Intent(this, StreamActivity.class);
        intent.putExtra(StreamActivity.EXTRA_ENDPOINT, ep);
        intent.putExtra(StreamActivity.EXTRA_QUALITY_LEVEL, qualityLevel);
        intent.putExtra(StreamActivity.EXTRA_WIDTH, phoneNativeW);
        intent.putExtra(StreamActivity.EXTRA_HEIGHT, phoneNativeH);
        intent.putExtra(StreamActivity.EXTRA_HEVC, preferHevc);
        intent.putExtra(StreamActivity.EXTRA_SCALE_MODE, StreamActivity.SCALE_STRETCH_FILL);
        intent.putExtra(StreamActivity.EXTRA_INPUT_MODE, inputMode);
        intent.putExtra(StreamActivity.EXTRA_SHOW_HUD, showHud);
        intent.putExtra(StreamActivity.EXTRA_AUDIO_ENABLED, audioEnabled);
        intent.putExtra(StreamActivity.EXTRA_AUTO_RECONNECT, autoReconnect);
        intent.putExtra(StreamActivity.EXTRA_P2P_SMART_OPT, p2pSmartOpt);
        intent.putExtra(StreamActivity.EXTRA_P2P_BITRATE_MBPS, p2pBitrateMbps);
        startActivityForResult(intent, REQ_STREAM);
        overridePendingTransition(R.anim.page_slide_in_right, R.anim.page_fade_out);
    }

    private void triggerWakeOnLan(HostEndpoint ep) {
        if (ep.macAddress == null || ep.macAddress.trim().isEmpty()) {
            showEditHostDialog(ep, "请先填入电脑网卡 MAC 地址以启用远程开机");
            return;
        }
        new Thread(() -> {
            try {
                WolSender.sendMagicPacket(ep.macAddress);
                runOnUiThread(() -> Toast.makeText(this, "已向 " + ep.hostName + " 发送局域网唤醒包", Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "唤醒失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void showSavedHostMenu(HostEndpoint ep) {
        String[] actions = {
                ep.pinned ? "取消置顶" : "置顶常用",
                "🖼 自定义封面图片",
                "🔄 恢复默认封面",
                "发送 Wake-on-LAN 远程开机",
                "编辑备注名称 / 网卡 MAC",
                "进入文件传输",
                "重新输入访问密码并连接",
                "删除此历史记录"
        };
        LiquidGlassDialog.showActionList(this, darkTheme, ep.hostName, actions, which -> {
            switch (which) {
                case 0: SavedHostsStore.togglePin(this, ep.stableKey()); renderControllableDevices(); break;
                case 1: pickCustomCoverFor(ep.stableKey()); break;
                case 2: clearCustomCover(ep.stableKey()); break;
                case 3: triggerWakeOnLan(ep); break;
                case 4: showEditHostDialog(ep, null); break;
                case 5: activeTransferHost = ep; closeDeviceDetail(); switchTab(3); break;
                case 6: promptLanAuthAndConnect(ep); break;
                case 7:
                    String delKey = ep.stableKey();
                    SavedHostsStore.remove(this, delKey);
                    for (int di = discoveredHosts.size() - 1; di >= 0; di--) {
                        if (discoveredHosts.get(di).stableKey().equals(delKey)) {
                            discoveredHosts.remove(di);
                        }
                    }
                    if (wanPresenceMonitor != null) {
                        wanPresenceMonitor.updateHosts(SavedHostsStore.loadAll(this));
                    }
                    closeDeviceDetail();
                    renderControllableDevices();
                    break;
            }
        });
    }

    private void showEditHostDialog(HostEndpoint ep, String extraTip) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        if (extraTip != null) box.addView(makeHint(extraTip));
        EditText etName = makeEditText("电脑备注名称", InputType.TYPE_CLASS_TEXT);
        etName.setText(ep.hostName);
        EditText etMac = makeEditText("网卡 MAC（如 AA:BB:CC:DD:EE:FF）", InputType.TYPE_CLASS_TEXT);
        etMac.setText(ep.macAddress);
        box.addView(etName);
        box.addView(etMac, topLp(10));
        LiquidGlassDialog.showCustom(this, darkTheme, "编辑设备信息", null, box, "保存", "取消", false, () -> {
            SavedHostsStore.updateMacAndName(this, ep.stableKey(), etName.getText().toString(), etMac.getText().toString());
            ep.hostName = etName.getText().toString().trim();
            ep.macAddress = etMac.getText().toString().trim().toUpperCase(Locale.US);
            if (lblDetailTitle != null && detailDevice == ep) lblDetailTitle.setText(ep.hostName);
            renderControllableDevices();
        });
    }

    private void promptLanAuthAndConnect(HostEndpoint ep) {
        EditText codeEt = makeEditText("", InputType.TYPE_CLASS_TEXT);
        LiquidGlassDialog.showCustom(this, darkTheme, "连接到 " + ep.hostName, null, codeEt, "连接", "取消", false, () -> {
            String auth = codeEt.getText().toString().trim();
            ep.auth = auth;
            if (!auth.isEmpty() && !ep.deviceId.isEmpty()) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("auth_" + ep.deviceId, auth).apply();
            }
            launchStream(ep);
        });
    }

    private void showQuickLinkConnectDialog() {
        EditText et = makeEditText("粘贴 moonshine://connect?... 链接", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LiquidGlassDialog.showCustom(this, darkTheme, "通过连接口令接入", null, et, "立即连接", "取消", false, () -> {
            HostEndpoint ep = HostEndpoint.parseQrOrUrl(et.getText().toString().trim());
            if (ep == null) {
                Toast.makeText(this, "未识别的连接链接格式", Toast.LENGTH_SHORT).show();
                return;
            }
            activeTransferHost = ep;
            launchStream(ep);
        });
    }

    // ==================== FILE TRANSFER HELPERS ====================

    private void showTransferTargetPicker() {
        List<HostEndpoint> candidates = new ArrayList<>();
        for (HostEndpoint h : collectOnlineEndpoints()) {
            if (!h.preferredFileTransferHost().isEmpty()) candidates.add(h);
        }
        for (HostEndpoint s : SavedHostsStore.loadAll(this)) {
            String host = s.preferredFileTransferHost();
            if (host.isEmpty()) continue;
            boolean dup = false;
            for (HostEndpoint c : candidates) {
                if (c.preferredFileTransferHost().equals(host)) { dup = true; break; }
            }
            if (!dup) candidates.add(s);
        }
        if (candidates.isEmpty()) {
            Toast.makeText(this, "暂无可用目标电脑", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            labels[i] = candidates.get(i).hostName + " (" + candidates.get(i).preferredFileTransferHost() + ")";
        }
        LiquidGlassDialog.showActionList(this, darkTheme, "选择文件传输目标电脑", labels, which -> {
            activeTransferHost = candidates.get(which);
            refreshTransferPcFiles();
        });
    }

    private HostEndpoint resolveActiveTransferHost() {
        if (activeTransferHost != null && !activeTransferHost.preferredFileTransferHost().isEmpty()) return activeTransferHost;
        List<HostEndpoint> online = collectOnlineEndpoints();
        if (!online.isEmpty()) { activeTransferHost = online.get(0); return activeTransferHost; }
        for (HostEndpoint s : SavedHostsStore.loadAll(this)) {
            if (!s.preferredFileTransferHost().isEmpty()) { activeTransferHost = s; return s; }
        }
        return null;
    }

    private void pickFileToUpload() {
        HostEndpoint target = resolveActiveTransferHost();
        if (target == null || target.preferredFileTransferHost().isEmpty()) {
            Toast.makeText(this, "请先发现电脑或连接目标主机", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_PICK_FILE);
    }

    private long queryFileSize(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0) return c.getLong(idx);
            }
        } catch (Exception ignored) {}
        return -1L;
    }

    private static String formatBytesShort(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0));
    }

    private static String fileTypeIcon(String name) {
        if (name == null) return "📄";
        String low = name.toLowerCase(Locale.US);
        if (low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp") || low.endsWith(".gif") || low.endsWith(".bmp")) return "🖼";
        if (low.endsWith(".mp4") || low.endsWith(".mkv") || low.endsWith(".mov") || low.endsWith(".avi") || low.endsWith(".webm")) return "🎬";
        if (low.endsWith(".mp3") || low.endsWith(".wav") || low.endsWith(".flac") || low.endsWith(".aac") || low.endsWith(".ogg")) return "🎵";
        if (low.endsWith(".zip") || low.endsWith(".rar") || low.endsWith(".7z") || low.endsWith(".tar") || low.endsWith(".gz") || low.endsWith(".apk")) return "📦";
        return "📄";
    }

    private void updateTransferProgressUi(final boolean visible, final String title, final int pct, final String detail) {
        runOnUiThread(() -> {
            if (transferProgressCard == null) return;
            transferProgressCard.setVisibility(visible ? View.VISIBLE : View.GONE);
            if (visible) {
                if (lblTransferProgTitle != null) lblTransferProgTitle.setText(title);
                if (pbTransferProgress != null) {
                    pbTransferProgress.setIndeterminate(pct < 0);
                    if (pct >= 0) pbTransferProgress.setProgress(Math.max(0, Math.min(100, pct)));
                }
                if (lblTransferProgDetail != null) lblTransferProgDetail.setText(detail);
            }
        });
    }

    private void uploadUrisToPc(final List<Uri> uris) {
        final HostEndpoint target = resolveActiveTransferHost();
        if (target == null || uris.isEmpty()) return;
        final String targetHost = target.preferredFileTransferHost();
        final String auth = target.auth != null && !target.auth.isEmpty()
                ? target.auth : getSharedPreferences(PREFS, MODE_PRIVATE).getString("auth_" + target.deviceId, "");
        new Thread(() -> {
            int okCount = 0;
            int totalFiles = uris.size();
            for (int idx = 0; idx < totalFiles; idx++) {
                Uri uri = uris.get(idx);
                String fileName = queryFileName(uri);
                long fileSize = queryFileSize(uri);
                String prefix = totalFiles > 1 ? ("(" + (idx + 1) + "/" + totalFiles + ") ") : "";
                updateTransferProgressUi(true, "⬆ 正在上传 " + prefix + fileName, fileSize > 0 ? 0 : -1, "准备连接...");
                try {
                    String urlStr = "http://" + GameStreamHttp.formatUrlHost(targetHost) + ":" + target.coordPort
                            + "/api/v1/files/upload?name=" + URLEncoder.encode(fileName, "UTF-8")
                            + "&peer=" + URLEncoder.encode(Build.MODEL, "UTF-8")
                            + "&auth=" + URLEncoder.encode(auth, "UTF-8");
                    HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setChunkedStreamingMode(65536);
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(120000);
                    conn.setRequestProperty("Content-Type", "application/octet-stream");
                    long sent = 0;
                    long startMs = System.currentTimeMillis();
                    long lastUiMs = 0;
                    try (InputStream in = getContentResolver().openInputStream(uri); OutputStream out = conn.getOutputStream()) {
                        if (in == null) throw new Exception("无法读取所选文件");
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            sent += n;
                            long now = System.currentTimeMillis();
                            if (now - lastUiMs >= 140) {
                                lastUiMs = now;
                                double secs = Math.max(0.05, (now - startMs) / 1000.0);
                                double mbps = (sent / (1024.0 * 1024.0)) / secs;
                                int pct = fileSize > 0 ? (int) Math.min(100, (sent * 100L) / fileSize) : -1;
                                String det = (pct >= 0 ? (pct + "% · ") : "")
                                        + formatBytesShort(sent) + (fileSize > 0 ? (" / " + formatBytesShort(fileSize)) : "")
                                        + String.format(Locale.US, " · %.1f MB/s", mbps);
                                updateTransferProgressUi(true, "⬆ 正在上传 " + prefix + fileName, pct, det);
                            }
                        }
                    }
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
                    okCount++;
                    final long sentBytes = sent;
                    runOnUiThread(() -> appendTransferLog("上传完成：" + fileName + " (" + formatBytesShort(sentBytes) + ")"));
                } catch (Exception e) {
                    final String err = e.getMessage();
                    runOnUiThread(() -> lblTransferStatus.setText("❌ 发送失败：" + fileName + " (" + err + ")"));
                }
            }
            final int finished = okCount;
            runOnUiThread(() -> {
                updateTransferProgressUi(false, "", 0, "");
                if (finished > 0) {
                    lblTransferStatus.setText("✅ 已完成 " + finished + "/" + totalFiles + " 个文件发送");
                    Toast.makeText(this, "已发送 " + finished + " 个文件到电脑", Toast.LENGTH_SHORT).show();
                }
            });
        }, "NovaLink-Upload").start();
    }

    private void refreshTransferPcFiles() {
        if (lblTransferTarget == null || pcSharedFilesPanel == null) return;
        HostEndpoint target = resolveActiveTransferHost();
        if (target == null || target.preferredFileTransferHost().isEmpty()) {
            lblTransferTarget.setText("目标电脑：未连接");
            pcSharedFilesPanel.removeAllViews();
            return;
        }
        final String targetHost = target.preferredFileTransferHost();
        lblTransferTarget.setText("目标电脑：" + target.hostName + " (" + targetHost + ")");
        new Thread(() -> {
            try {
                String auth = target.auth != null && !target.auth.isEmpty()
                        ? target.auth : getSharedPreferences(PREFS, MODE_PRIVATE).getString("auth_" + target.deviceId, "");
                String urlStr = "http://" + GameStreamHttp.formatUrlHost(targetHost) + ":" + target.coordPort
                        + "/api/v1/files/list?auth=" + URLEncoder.encode(auth, "UTF-8");
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(6000);
                if (conn.getResponseCode() != 200) throw new Exception("HTTP " + conn.getResponseCode());
                JSONObject obj = new JSONObject(readAllString(conn.getInputStream()));
                JSONArray files = obj.optJSONArray("files");
                runOnUiThread(() -> renderPcSharedFiles(target, auth, files));
            } catch (Exception e) {
                runOnUiThread(() -> {
                    pcSharedFilesPanel.removeAllViews();
                    pcSharedFilesPanel.addView(makeHint("暂未拉取到电脑共享文件（" + e.getMessage() + "）"));
                });
            }
        }).start();
    }

    private void renderPcSharedFiles(HostEndpoint target, String auth, JSONArray files) {
        pcSharedFilesPanel.removeAllViews();
        if (files == null || files.length() == 0) {
            pcSharedFilesPanel.addView(makeHint("电脑端暂无共享文件"));
            return;
        }
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.optJSONObject(i);
            if (f == null) continue;
            final String id = f.optString("id", "");
            final String name = f.optString("name", "file");
            final long expectedSize = f.optLong("size", -1L);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable rBg = roundedBg(cSubCard, 12);
            rBg.setStroke(dp(0.8f), cBorder);
            row.setBackground(rBg);
            row.setPadding(dp(11), dp(10), dp(11), dp(10));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = dp(8);

            TextView iconTv = new TextView(this);
            iconTv.setText(fileTypeIcon(name));
            iconTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
            iconTv.setGravity(Gravity.CENTER);
            iconTv.setBackground(roundedBg(cAccentSoft, 10));
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            icLp.rightMargin = dp(10);
            row.addView(iconTv, icLp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView nTv = new TextView(this);
            nTv.setText(name);
            nTv.setTextColor(cText);
            nTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            nTv.setTypeface(null, Typeface.BOLD);
            nTv.setSingleLine(true);
            nTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            TextView sTv = new TextView(this);
            sTv.setText(f.optString("sizeText", "") + " · " + f.optString("timestamp", ""));
            sTv.setTextColor(cSubText);
            sTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            info.addView(nTv);
            info.addView(sTv);

            Button btnDel = new Button(this);
            btnDel.setText("移除");
            btnDel.setAllCaps(false);
            btnDel.setTextColor(cSubText);
            btnDel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            btnDel.setBackground(roundedBg(cPillBg, 8));
            btnDel.setElevation(0f);
            btnDel.setStateListAnimator(null);
            btnDel.setPadding(dp(9), dp(6), dp(9), dp(6));
            btnDel.setMinHeight(0); btnDel.setMinimumHeight(0);
            btnDel.setMinWidth(0); btnDel.setMinimumWidth(0);
            btnDel.setOnClickListener(v -> removePcSharedFile(target, auth, id));

            Button btnDl = new Button(this);
            btnDl.setText("下载");
            btnDl.setAllCaps(false);
            btnDl.setTextColor(Color.WHITE);
            btnDl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            btnDl.setBackground(makePrimaryGradient(8));
            btnDl.setElevation(0f);
            btnDl.setStateListAnimator(null);
            btnDl.setPadding(dp(12), dp(6), dp(12), dp(6));
            btnDl.setMinHeight(0); btnDl.setMinimumHeight(0);
            btnDl.setMinWidth(0); btnDl.setMinimumWidth(0);
            btnDl.setOnClickListener(v -> downloadFileFromPc(target, auth, id, name, expectedSize));

            LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlLp.leftMargin = dp(6);

            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(btnDel);
            row.addView(btnDl, dlLp);
            pcSharedFilesPanel.addView(row, rLp);
        }
    }

    private void removePcSharedFile(HostEndpoint target, String auth, String id) {
        new Thread(() -> {
            try {
                String urlStr = "http://" + GameStreamHttp.formatUrlHost(target.preferredFileTransferHost()) + ":" + target.coordPort
                        + "/api/v1/files/remove?id=" + URLEncoder.encode(id, "UTF-8")
                        + "&auth=" + URLEncoder.encode(auth, "UTF-8");
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(5000);
                conn.getResponseCode();
                runOnUiThread(this::refreshTransferPcFiles);
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "移除失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void downloadFileFromPc(HostEndpoint target, String auth, String id, String name, long expectedSize) {
        final String safeName = (name == null || name.trim().isEmpty())
                ? "novalink_download"
                : new File(name.replace('\\', '/')).getName();
        lblTransferStatus.setText("正在下载 " + safeName + " ...");
        updateTransferProgressUi(true, "⬇ 正在下载 " + safeName, expectedSize > 0 ? 0 : -1, "连接中...");
        new Thread(() -> {
            Uri pendingUri = null;
            try {
                String urlStr = "http://" + GameStreamHttp.formatUrlHost(target.preferredFileTransferHost()) + ":" + target.coordPort
                        + "/api/v1/files/download/" + URLEncoder.encode(id, "UTF-8")
                        + "?auth=" + URLEncoder.encode(auth, "UTF-8");
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(120000);
                if (conn.getResponseCode() != 200) throw new Exception("HTTP " + conn.getResponseCode());
                long totalLen = conn.getContentLengthLong() > 0 ? conn.getContentLengthLong() : expectedSize;
                long got = 0;
                long startMs = System.currentTimeMillis();
                long lastUiMs = 0;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentResolver resolver = getContentResolver();
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MoonShineLink");
                    values.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (itemUri == null) throw new Exception("无法创建下载文件");
                    pendingUri = itemUri;
                    try (InputStream in = conn.getInputStream(); OutputStream out = resolver.openOutputStream(itemUri)) {
                        if (out == null) throw new Exception("无法写入文件");
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            got += n;
                            long now = System.currentTimeMillis();
                            if (now - lastUiMs >= 140) {
                                lastUiMs = now;
                                double secs = Math.max(0.05, (now - startMs) / 1000.0);
                                double mbps = (got / (1024.0 * 1024.0)) / secs;
                                int pct = totalLen > 0 ? (int) Math.min(100, (got * 100L) / totalLen) : -1;
                                String det = (pct >= 0 ? (pct + "% · ") : "")
                                        + formatBytesShort(got) + (totalLen > 0 ? (" / " + formatBytesShort(totalLen)) : "")
                                        + String.format(Locale.US, " · %.1f MB/s", mbps);
                                updateTransferProgressUi(true, "⬇ 正在下载 " + safeName, pct, det);
                            }
                        }
                    }
                    values.clear();
                    values.put(MediaStore.Downloads.IS_PENDING, 0);
                    resolver.update(itemUri, values, null, null);
                    pendingUri = null;
                } else {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "MoonShineLink");
                    if (!dir.exists()) dir.mkdirs();
                    try (InputStream in = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(new File(dir, safeName))) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            fos.write(buf, 0, n);
                            got += n;
                            long now = System.currentTimeMillis();
                            if (now - lastUiMs >= 140) {
                                lastUiMs = now;
                                double secs = Math.max(0.05, (now - startMs) / 1000.0);
                                double mbps = (got / (1024.0 * 1024.0)) / secs;
                                int pct = totalLen > 0 ? (int) Math.min(100, (got * 100L) / totalLen) : -1;
                                String det = (pct >= 0 ? (pct + "% · ") : "")
                                        + formatBytesShort(got) + (totalLen > 0 ? (" / " + formatBytesShort(totalLen)) : "")
                                        + String.format(Locale.US, " · %.1f MB/s", mbps);
                                updateTransferProgressUi(true, "⬇ 正在下载 " + safeName, pct, det);
                            }
                        }
                    }
                }
                final long dlBytes = got;
                runOnUiThread(() -> {
                    updateTransferProgressUi(false, "", 0, "");
                    lblTransferStatus.setText("✅ 已下载：" + safeName + " (" + formatBytesShort(dlBytes) + ")");
                    appendTransferLog("下载完成：" + safeName + " (" + formatBytesShort(dlBytes) + ")");
                    Toast.makeText(this, "下载完成：" + safeName, Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                if (pendingUri != null && Build.VERSION.SDK_INT >= 29) {
                    try { getContentResolver().delete(pendingUri, null, null); } catch (Throwable ignored) {}
                }
                runOnUiThread(() -> {
                    updateTransferProgressUi(false, "", 0, "");
                    lblTransferStatus.setText("❌ 下载失败：" + e.getMessage());
                });
            }
        }, "NovaLink-Download").start();
    }

    private void appendTransferLog(String line) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        recentTransferLogs.add(0, "[" + ts + "] " + line);
        while (recentTransferLogs.size() > 8) recentTransferLogs.remove(recentTransferLogs.size() - 1);
        renderTransferLogs();
    }

    private void renderTransferLogs() {
        if (transferLogPanel == null) return;
        transferLogPanel.removeAllViews();
        if (recentTransferLogs.isEmpty()) {
            transferLogPanel.addView(makeHint("暂无本次会话传输记录"));
            return;
        }
        for (String line : recentTransferLogs) {
            TextView tv = new TextView(this);
            tv.setText(line);
            tv.setTextColor(cText);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tv.setPadding(0, dp(3), 0, dp(3));
            transferLogPanel.addView(tv);
        }
    }

    // ==================== SETTINGS DIALOGS & WIDGETS ====================

    private void showQualityPickerDialog() {
        String[] items = { "原画 (4K)", "高清 (2K)", "清晰 (1080P)", "流畅 (720P)" };
        LiquidGlassDialog.showSingleChoice(this, darkTheme, "默认画质", items, qualityLevel, which -> {
            qualityLevel = which;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("quality_level", which).apply();
            refreshSettingsWidgets();
        });
    }

    private void showStreamFpsPickerDialog() {
        final int[] vals = { 30, 60, 90, 120 };
        final String[] items = { "30 Hz", "60 Hz", "90 Hz", "120 Hz" };
        int checked = 3;
        for (int i = 0; i < vals.length; i++) {
            if (vals[i] == defaultStreamFps) { checked = i; break; }
        }
        LiquidGlassDialog.showSingleChoice(this, darkTheme, "默认帧率", items, checked, which -> {
            defaultStreamFps = vals[which];
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("stream_fps", defaultStreamFps).apply();
            refreshSettingsWidgets();
        });
    }

    private void showTouchModePickerDialog() {
        String[] items = { "触控板", "原生多点" };
        int checked = (inputMode == StreamActivity.INPUT_NATIVE_TOUCH) ? 1 : 0;
        LiquidGlassDialog.showSingleChoice(this, darkTheme, "默认触控", items, checked, which -> {
            inputMode = (which == 1) ? StreamActivity.INPUT_NATIVE_TOUCH : StreamActivity.INPUT_TRACKPAD;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("input_mode", inputMode).apply();
            refreshSettingsWidgets();
        });
    }

    private void showUiScalePickerDialog() {
        final float[] factors = {0.90f, 1.00f, 1.10f, 1.20f};
        String[] items = {"紧凑 90%", "标准 100%", "舒适 110%", "大字 120%"};
        float cur = DisplayScaleHelper.loadUserUiScale(this);
        int checked = 1;
        for (int i = 0; i < factors.length; i++) if (Math.abs(cur - factors[i]) < 0.04f) checked = i;
        LiquidGlassDialog.showSingleChoice(this, darkTheme, "界面缩放比例", items, checked, which -> {
            DisplayScaleHelper.saveUserUiScale(this, factors[which]);
            recreate();
        });
    }

    private void refreshSettingsWidgets() {
        if (lblRowQualityVal != null) lblRowQualityVal.setText(I18n.t(qualityLevelName(qualityLevel)));
        if (lblRowStreamFpsVal != null) lblRowStreamFpsVal.setText(defaultStreamFps + " Hz");
        if (lblRowTouchVal != null) lblRowTouchVal.setText(I18n.t(getInputModeShortName(inputMode)));
        if (lblRowScaleVal != null) lblRowScaleVal.setText(Math.round(DisplayScaleHelper.loadUserUiScale(this) * 100) + "%");
        if (lblRowWallQualityVal != null) lblRowWallQualityVal.setText(wallQualityShortName(wallQualityMode));
        if (lblRowWallFpsVal != null) lblRowWallFpsVal.setText(wallTargetFps + " FPS");
        updateWallPresetUi();
        if (swP2pSmart != null) { swP2pSmart.setDarkMode(darkTheme); swP2pSmart.setChecked(p2pSmartOpt); }
        if (swScreenWall != null) { swScreenWall.setDarkMode(darkTheme); swScreenWall.setChecked(screenWallEnabled); }
        if (swHevc != null) { swHevc.setDarkMode(darkTheme); swHevc.setChecked(preferHevc); }
        if (swHaptic != null) { swHaptic.setDarkMode(darkTheme); swHaptic.setChecked(DisplayScaleHelper.isHapticEnabled(this)); }
        if (swAudio != null) { swAudio.setDarkMode(darkTheme); swAudio.setChecked(audioEnabled); }
        if (swHud != null) { swHud.setDarkMode(darkTheme); swHud.setChecked(showHud); }
        if (swReconnect != null) { swReconnect.setDarkMode(darkTheme); swReconnect.setChecked(autoReconnect); }
        if (swDark != null) { swDark.setDarkMode(darkTheme); swDark.setChecked(darkTheme); }
    }

    // ==================== APPLE HIG SURFACES & FLOATING LIQUID GLASS CHROME ====================

    /** Clean Apple System Grouped canvas (#F2F2F7 light / #000000 dark) per HIG §6.1 (no decorative orbs behind content). */
    private static class AmbientSurfaceDrawable extends Drawable {
        private final boolean dark;
        private final Paint baseP = new Paint(Paint.ANTI_ALIAS_FLAG);

        AmbientSurfaceDrawable(boolean dark) { this.dark = dark; }

        @Override
        public void draw(Canvas canvas) {
            baseP.setColor(dark ? 0xFF000000 : 0xFFF5F3EE);
            canvas.drawRect(getBounds(), baseP);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** Crisp Apple Inset-Grouped content card (HIG §6.1: clean standard material in content layer, hairline separator). */
    private static class GlassCardDrawable extends Drawable {
        private final int fillColor;
        private final boolean dark;
        private final float radiusPx;
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();

        GlassCardDrawable(int fillColor, boolean dark, float radiusPx) {
            this.fillColor = fillColor;
            this.dark = dark;
            this.radiusPx = radiusPx;
            fillP.setStyle(Paint.Style.FILL);
            borderP.setStyle(Paint.Style.STROKE);
            borderP.setStrokeWidth(dark ? 1.5f : 1.2f);
        }

        @Override
        public void draw(Canvas canvas) {
            rf.set(getBounds());
            if (rf.width() <= 0 || rf.height() <= 0) return;
            rf.inset(0.8f, 0.8f);
            fillP.setColor(fillColor);
            canvas.drawRoundRect(rf, radiusPx, radiusPx, fillP);
            borderP.setColor(dark ? 0x1EFFFFFF : 0x12000000);
            canvas.drawRoundRect(rf, radiusPx, radiusPx, borderP);
        }

        @Override
        public void getOutline(android.graphics.Outline outline) {
            android.graphics.Rect b = getBounds();
            if (b != null && !b.isEmpty()) {
                outline.setRoundRect(b, radiusPx);
                outline.setAlpha(0f);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** True Liquid Glass floating chrome reserved strictly for Navigation Dock & floating circular controls (HIG §6.1). */
    private static class FloatingGlassDrawable extends Drawable {
        private final int fillColor;
        private final boolean dark;
        private final float radiusPx;
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final android.graphics.Path clipPath = new android.graphics.Path();

        FloatingGlassDrawable(int fillColor, boolean dark, float radiusPx) {
            this.fillColor = fillColor;
            this.dark = dark;
            this.radiusPx = radiusPx;
            fillP.setStyle(Paint.Style.FILL);
            sheenP.setStyle(Paint.Style.FILL);
            borderP.setStyle(Paint.Style.STROKE);
            borderP.setStrokeWidth(dark ? 1.8f : 1.5f);
        }

        @Override
        public void draw(Canvas canvas) {
            rf.set(getBounds());
            if (rf.width() <= 0 || rf.height() <= 0) return;
            rf.inset(1f, 1f);
            fillP.setColor(fillColor);
            canvas.drawRoundRect(rf, radiusPx, radiusPx, fillP);

            clipPath.reset();
            clipPath.addRoundRect(rf, radiusPx, radiusPx, android.graphics.Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clipPath);
            float sheenH = Math.min(rf.height() * 0.45f, 44f);
            sheenP.setShader(new LinearGradient(0, rf.top, 0, rf.top + sheenH,
                    dark ? new int[]{0x22FFFFFF, 0x00FFFFFF} : new int[]{0x88FFFFFF, 0x00FFFFFF},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRect(rf.left, rf.top, rf.right, rf.top + sheenH, sheenP);
            canvas.restore();

            borderP.setColor(dark ? 0x30FFFFFF : 0x22000000);
            canvas.drawRoundRect(rf, radiusPx, radiusPx, borderP);
        }

        @Override
        public void getOutline(android.graphics.Outline outline) {
            android.graphics.Rect b = getBounds();
            if (b != null && !b.isEmpty()) {
                outline.setRoundRect(b, radiusPx);
                outline.setAlpha(0f);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private LinearLayout makeEditorialHeader(String eyebrow, String title) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(2), dp(6), dp(2), dp(14));
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(cText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setLetterSpacing(-0.02f);
        col.addView(tv);
        return col;
    }

    private TextView makeMicroGroupLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(cSubText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setLetterSpacing(0.01f);
        tv.setPadding(dp(6), dp(18), dp(6), dp(8));
        return tv;
    }

    private FrameLayout makeGlassIconOrb(int iconKind, int iconColor) {
        FrameLayout orb = new FrameLayout(this);
        orb.setBackground(new FloatingGlassDrawable(cNavBg, darkTheme, dp(22)));
        orb.setElevation(0f);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, iconColor, dp(20)));
        orb.addView(iv, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        attachPressSpring(orb, 0.92f);
        return orb;
    }

    private LinearLayout makeBentoActionCard(int iconKind, int tintColor, String title, String sub, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(18)));
        card.setElevation(0f);
        card.setPadding(dp(14), dp(14), dp(14), dp(13));

        FrameLayout medallion = new FrameLayout(this);
        int softTint = (tintColor & 0x00FFFFFF) | (darkTheme ? 0x2E000000 : 0x1A000000);
        medallion.setBackground(roundedBg(softTint, 12));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, tintColor, dp(18)));
        medallion.addView(iv, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        card.addView(medallion, new LinearLayout.LayoutParams(dp(36), dp(36)));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        t.setTypeface(null, Typeface.BOLD);
        t.setPadding(0, dp(10), 0, 0);
        card.addView(t);

        if (sub != null && !sub.isEmpty()) {
            TextView s = new TextView(this);
            s.setText(sub);
            s.setTextColor(cSubText);
            s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            s.setPadding(0, dp(3), 0, 0);
            card.addView(s);
        }

        attachPressSpring(card, 0.955f);
        card.setOnClickListener(v -> { DisplayScaleHelper.vibrateTick(v, this, false); click.onClick(v); });
        return card;
    }

    private LinearLayout makeBentoSelectorTile(int iconKind, int tintColor, String label, TextView valueTv, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(18)));
        card.setElevation(0f);
        card.setPadding(dp(14), dp(13), dp(14), dp(13));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout med = new FrameLayout(this);
        int softTint = (tintColor & 0x00FFFFFF) | (darkTheme ? 0x2E000000 : 0x1A000000);
        med.setBackground(roundedBg(softTint, 10));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, tintColor, dp(16)));
        med.addView(iv, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        top.addView(med, new LinearLayout.LayoutParams(dp(30), dp(30)));

        TextView lb = new TextView(this);
        lb.setText(label);
        lb.setTextColor(cSubText);
        lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        lb.setPadding(dp(9), 0, 0, 0);
        top.addView(lb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(top);

        valueTv.setTextColor(cText);
        valueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        valueTv.setTypeface(null, Typeface.BOLD);
        valueTv.setPadding(0, dp(10), 0, 0);
        card.addView(valueTv);

        attachPressSpring(card, 0.955f);
        card.setOnClickListener(v -> { DisplayScaleHelper.vibrateTick(v, this, false); click.onClick(v); });
        return card;
    }

    /** Procedural Obsidian-Sapphire ribbon wallpaper fallback. */
    private static class Win11WallpaperDrawable extends Drawable {
        private final boolean muted;
        private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint wave1 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint wave2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        Win11WallpaperDrawable(boolean muted) {
            this.muted = muted;
        }

        @Override
        public void draw(Canvas canvas) {
            rect.set(getBounds());
            float w = rect.width(), h = rect.height();
            if (w <= 0 || h <= 0) return;
            int[] bgCols = muted
                    ? new int[]{0xFF1E293B, 0xFF334155, 0xFF475569}
                    : new int[]{0xFF0D1836, 0xFF16336C, 0xFFD4A553, 0xFF3FE3C5};
            base.setShader(new LinearGradient(0, 0, w, h, bgCols, null, Shader.TileMode.CLAMP));
            canvas.drawRect(rect, base);

            wave1.setShader(new RadialGradient(w * 0.28f, h * 0.78f, Math.max(w, h) * 0.60f,
                    muted ? 0x664F46E5 : 0xAA6366F1, 0x004F46E5, Shader.TileMode.CLAMP));
            canvas.drawCircle(w * 0.28f, h * 0.78f, Math.max(w, h) * 0.60f, wave1);

            wave2.setShader(new RadialGradient(w * 0.78f, h * 0.22f, Math.max(w, h) * 0.50f,
                    muted ? 0x553FE3C5 : 0xBB3FE3C5, 0x003FE3C5, Shader.TileMode.CLAMP));
            canvas.drawCircle(w * 0.78f, h * 0.22f, Math.max(w, h) * 0.50f, wave2);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** Crisp rounded dashed-border box for "快速启动" (Exact UU Screenshot 4!). */
    private static class DashedBoxDrawable extends Drawable {
        private final float radius;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();

        DashedBoxDrawable(float radiusPx, int strokeColor) {
            this.radius = radiusPx;
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(strokeColor);
            paint.setStrokeWidth(3f);
            paint.setPathEffect(new DashPathEffect(new float[]{14f, 10f}, 0f));
        }

        @Override
        public void draw(Canvas canvas) {
            rf.set(getBounds());
            rf.inset(2f, 2f);
            canvas.drawRoundRect(rf, radius, radius, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private LinearLayout makeFeatureTile(int iconKind, int badgeColor, String title, String sub, View.OnClickListener click) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = roundedBg(cCard, 16);
        bg.setStroke(dp(0.8f), cBorder);
        tile.setBackground(bg);
        tile.setElevation(0f);
        tile.setPadding(dp(14), dp(13), dp(14), dp(12));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout iconCircle = new FrameLayout(this);
        iconCircle.setBackground(roundedBg(badgeColor, 13));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, Color.WHITE, dp(15)));
        iconCircle.addView(iv, new FrameLayout.LayoutParams(dp(15), dp(15), Gravity.CENTER));
        head.addView(iconCircle, new LinearLayout.LayoutParams(dp(26), dp(26)));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        t.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.leftMargin = dp(8);
        head.addView(t, tLp);
        tile.addView(head);

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(cSubText);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        s.setPadding(0, dp(7), 0, 0);
        tile.addView(s);

        attachPressSpring(tile, 0.96f);
        tile.setOnClickListener(v -> { DisplayScaleHelper.vibrateTick(v, this, false); click.onClick(v); });
        return tile;
    }

    private LinearLayout makeCleanNavListRow(int iconKind, String title, TextView rightValTv, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(14), 0, dp(14));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, cText, dp(19)));
        row.addView(iv, new LinearLayout.LayoutParams(dp(19), dp(19)));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(12);
        row.addView(t, tLp);

        if (rightValTv != null) {
            rightValTv.setTextColor(cSubText);
            rightValTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            vLp.rightMargin = dp(4);
            row.addView(rightValTv, vLp);
        }

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON, cSubText, dp(14)));
        row.addView(chev, new LinearLayout.LayoutParams(dp(14), dp(14)));

        attachPressSpring(row, 0.985f);
        row.setOnClickListener(v -> { DisplayScaleHelper.vibrateTick(v, this, false); click.onClick(v); });
        return row;
    }

    private LinearLayout makeCleanActionListRow(int iconKind, String title, TextView valTv, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        FrameLayout med = new FrameLayout(this);
        med.setBackground(roundedBg(cAccentSoft, 10));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, darkTheme ? 0xFFF5DAA2 : cAccent, dp(16)));
        med.addView(iv, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        row.addView(med, new LinearLayout.LayoutParams(dp(32), dp(32)));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(12);
        row.addView(t, tLp);

        if (valTv != null) {
            valTv.setTextColor(cSubText);
            valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            vLp.rightMargin = dp(6);
            row.addView(valTv, vLp);
        }

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON, cSubText, dp(13)));
        row.addView(chev, new LinearLayout.LayoutParams(dp(13), dp(13)));

        attachPressSpring(row, 0.985f);
        row.setOnClickListener(v -> { DisplayScaleHelper.vibrateTick(v, this, false); click.onClick(v); });
        return row;
    }

    private LinearLayout makeCleanSwitchListRow(int iconKind, String title, TogglePillView sw, Runnable onToggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        FrameLayout med = new FrameLayout(this);
        med.setBackground(roundedBg(cAccentSoft, 10));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, darkTheme ? 0xFFF5DAA2 : cAccent, dp(16)));
        med.addView(iv, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        row.addView(med, new LinearLayout.LayoutParams(dp(32), dp(32)));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(12);
        row.addView(t, tLp);

        row.addView(sw);
        attachPressSpring(row, 0.985f);
        View.OnClickListener click = v -> { DisplayScaleHelper.vibrateTick(v, this, false); onToggle.run(); };
        row.setOnClickListener(click);
        sw.setOnClickListener(click);
        return row;
    }

    private View makeListDivider() {
        View d = new View(this);
        d.setBackgroundColor(cBorder);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(0.65f));
        lp.leftMargin = dp(44);
        d.setLayoutParams(lp);
        return d;
    }

    private GradientDrawable makePrimaryGradient(int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(cAccent);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private String queryFileName(Uri uri) {
        String name = "file_" + System.currentTimeMillis();
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String n = c.getString(idx);
                    if (n != null && !n.trim().isEmpty()) name = n.trim();
                }
            }
        } catch (Exception ignored) {}
        return name;
    }

    private static String readAllString(InputStream is) throws Exception {
        try (InputStream in = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(20)));
        card.setElevation(0f);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        return card;
    }

    private LinearLayout.LayoutParams cardLp() { return topLp(12); }

    private LinearLayout.LayoutParams topLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(cText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.2f);
        tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private TextView makeHint(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(cSubText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setPadding(0, dp(4), 0, dp(4));
        return tv;
    }

    private EditText makeEditText(String hint, int inputType) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(cSubText);
        et.setTextColor(cText);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        et.setInputType(inputType);
        GradientDrawable bg = roundedBg(cInput, 14);
        bg.setStroke(dp(1.0f), cBorder);
        et.setBackground(bg);
        et.setPadding(dp(14), dp(12), dp(14), dp(12));
        return et;
    }

    private GradientDrawable roundedBg(int color, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /**
     * Zero-dependency smooth Pull-to-Refresh wrapper for Tab 0 (可控设备).
     */
    private class PullToRefreshLayout extends FrameLayout {
        private final ScrollView childScroll;
        private final Runnable onRefresh;
        private final LinearLayout headerPill;
        private final TextView lblIcon;
        private final TextView lblState;
        private final int triggerPx;
        private final int maxPullPx;
        private float startY = 0f;
        private float startX = 0f;
        private boolean pulling = false;
        private boolean refreshing = false;
        private boolean thresholdTicked = false;
        private long refreshStartMs = 0L;

        PullToRefreshLayout(Context ctx, ScrollView scroll, Runnable onRefresh) {
            super(ctx);
            this.childScroll = scroll;
            this.onRefresh = onRefresh;
            this.triggerPx = dp(64);
            this.maxPullPx = dp(112);

            addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            headerPill = new LinearLayout(ctx);
            headerPill.setOrientation(LinearLayout.HORIZONTAL);
            headerPill.setGravity(Gravity.CENTER_VERTICAL);
            headerPill.setBackground(new GlassCardDrawable(cCard, darkTheme, dp(20)));
            headerPill.setElevation(0f);
            headerPill.setPadding(dp(14), dp(7), dp(16), dp(7));
            headerPill.setAlpha(0f);
            headerPill.setTranslationY(-dp(48));

            lblIcon = new TextView(ctx);
            lblIcon.setText("↓");
            lblIcon.setTextColor(cAccent);
            lblIcon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            lblIcon.setTypeface(null, Typeface.BOLD);

            lblState = new TextView(ctx);
            lblState.setText("下拉刷新设备");
            lblState.setTextColor(cText);
            lblState.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            lblState.setTypeface(null, Typeface.BOLD);
            lblState.setPadding(dp(7), 0, 0, 0);

            headerPill.addView(lblIcon);
            headerPill.addView(lblState);

            FrameLayout.LayoutParams hpLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            hpLp.topMargin = dp(8);
            addView(headerPill, hpLp);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (refreshing || childScroll.getScrollY() > 0) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startY = ev.getY();
                    startX = ev.getX();
                    pulling = false;
                    thresholdTicked = false;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    float dy = ev.getY() - startY;
                    float dx = Math.abs(ev.getX() - startX);
                    if (dy > dp(8) && dy > dx * 1.4f && childScroll.getScrollY() == 0) {
                        pulling = true;
                        startY = ev.getY();
                        return true;
                    }
                    return false;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!pulling || refreshing) return super.onTouchEvent(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    float pull = Math.max(0f, Math.min(maxPullPx, (ev.getY() - startY) * 0.48f));
                    childScroll.setTranslationY(pull);
                    float ratio = Math.min(1f, pull / triggerPx);
                    headerPill.setAlpha(ratio);
                    headerPill.setTranslationY(-dp(42) + pull * 0.78f);
                    lblIcon.setRotation(pull >= triggerPx ? 180f : ratio * 180f);
                    if (pull >= triggerPx) {
                        lblState.setText(I18n.t("释放立即刷新"));
                        if (!thresholdTicked) {
                            thresholdTicked = true;
                            DisplayScaleHelper.vibrateTick(this, getContext(), false);
                        }
                    } else {
                        lblState.setText(I18n.t("下拉刷新设备"));
                        thresholdTicked = false;
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    pulling = false;
                    if (childScroll.getTranslationY() >= triggerPx) {
                        startRefresh();
                    } else {
                        resetHeader();
                    }
                    return true;
            }
            return super.onTouchEvent(ev);
        }

        private final Runnable safetyTimeoutRunnable = this::finishRefresh;

        private void startRefresh() {
            refreshing = true;
            refreshStartMs = System.currentTimeMillis();
            removeCallbacks(safetyTimeoutRunnable);
            postDelayed(safetyTimeoutRunnable, 4000L);
            lblIcon.animate().cancel();
            lblIcon.setRotation(0f);
            lblIcon.setText("↻");
            lblState.setText(I18n.t("正在扫描设备..."));
            childScroll.animate().cancel();
            headerPill.animate().cancel();
            childScroll.animate().translationY(dp(54)).setDuration(180).setInterpolator(new DecelerateInterpolator()).start();
            headerPill.animate().alpha(1f).translationY(dp(6)).setDuration(180).start();
            lblIcon.animate().rotationBy(720f).setDuration(1200).start();
            if (onRefresh != null) onRefresh.run();
        }

        public void finishRefresh() {
            if (!refreshing) return;
            removeCallbacks(safetyTimeoutRunnable);
            long elapsed = System.currentTimeMillis() - refreshStartMs;
            long delay = Math.max(0L, 500L - elapsed);
            postDelayed(() -> {
                if (!refreshing) return;
                lblIcon.animate().cancel();
                lblIcon.setText("✓");
                lblIcon.setRotation(0f);
                lblState.setText("设备列表已刷新");
                postDelayed(() -> {
                    refreshing = false;
                    resetHeader();
                }, 380L);
            }, delay);
        }

        private void resetHeader() {
            removeCallbacks(safetyTimeoutRunnable);
            refreshing = false;
            lblIcon.animate().cancel();
            childScroll.animate().cancel();
            headerPill.animate().cancel();
            childScroll.animate().translationY(0f).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
            headerPill.animate().alpha(0f).translationY(-dp(48)).setDuration(200)
                    .withEndAction(() -> {
                        lblIcon.setText("↓");
                        lblIcon.setRotation(0f);
                        lblState.setText("下拉刷新设备");
                    }).start();
        }
    }
}
