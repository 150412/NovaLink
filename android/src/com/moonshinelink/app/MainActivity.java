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
import android.text.InputType;
import android.text.TextUtils;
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
import com.moonshinelink.app.net.UltraLinkProtocol;
import com.moonshinelink.app.net.WanDirectClient;
import com.moonshinelink.app.net.WolSender;
import com.moonshinelink.app.ui.DisplayScaleHelper;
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
    private int currentTab = 0;

    private boolean onlineSectionExpanded = true;
    private boolean offlineSectionExpanded = true;

    private int phoneNativeW = 2400;
    private int phoneNativeH = 1088;
    private float builtWithDensity = 0f;

    private final List<HostEndpoint> discoveredHosts = new ArrayList<>();
    private final Map<String, ImageView> deviceThumbViews = new HashMap<>();
    private final Map<String, Bitmap> customCoverCache = new HashMap<>();
    private String pendingCoverKey = null;
    private final List<String> recentTransferLogs = new ArrayList<>();
    private HostEndpoint activeTransferHost = null;
    private PullToRefreshLayout devicesPullRefresh;

    // Main Shell & 4 Tabs
    private FrameLayout rootStack;
    private LinearLayout mainShell;
    private View tabPage0, tabPage1, tabPage2, tabPage3;
    private final LinearLayout[] navItems = new LinearLayout[4];
    private final FrameLayout[] navIconCapsules = new FrameLayout[4];
    private final ImageView[] navIconViews = new ImageView[4];
    private final TextView[] navLabels = new TextView[4];
    private boolean uiReadyForAnim = false;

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
    private TogglePillView swP2pSmart, swHevc, swHaptic, swAudio, swHud, swReconnect, swDark;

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
        syncPreferencesFromStore();
        if (DisplayScaleHelper.sanitizeActivityMetrics(this) || hasDensityDrifted()) {
            buildUi();
        } else {
            refreshSettingsWidgets();
        }
        renderControllableDevices();
        refreshVpnCardUi();
        new Thread(() -> {
            cachedLocalIpv6 = WanDirectClient.detectLocalGlobalIpv6();
            runOnUiThread(this::refreshVpnCardUi);
        }, "MS7-Ipv6Check").start();
        vpnUiHandler.removeCallbacks(vpnUiTickRunnable);
        vpnUiHandler.post(vpnUiTickRunnable);
    }

    @Override
    protected void onPause() {
        vpnUiHandler.removeCallbacks(vpnUiTickRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        vpnUiHandler.removeCallbacks(vpnUiTickRunnable);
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
            Toast.makeText(this, "再按一次返回退出星驰远控", Toast.LENGTH_SHORT).show();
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
        darkTheme = sp.getBoolean("dark_theme", false);
        qualityLevel = Math.max(0, Math.min(3, sp.getInt("quality_level", 0)));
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
            cBg = 0xFF080D1A;
            cCard = 0xFF111B2E;
            cSubCard = 0xFF17243D;
            cPillBg = 0xFF1B2B48;
            cBorder = 0xFF223454;
            cText = 0xFFF8FAFC;
            cSubText = 0xFF94A3B8;
            cAccent = 0xFF3B82F6;
            cAccentDark = 0xFF06B6D4;
            cAccentSoft = 0xFF15294A;
            cInput = 0xFF0D1628;
            cNavBg = 0xFF0D1526;
        } else {
            cBg = 0xFFF2F5FA;
            cCard = 0xFFFFFFFF;
            cSubCard = 0xFFF6F9FE;
            cPillBg = 0xFFE6ECF6;
            cBorder = 0xFFE2E8F0;
            cText = 0xFF0F172A;
            cSubText = 0xFF64748B;
            cAccent = 0xFF2563EB;
            cAccentDark = 0xFF0EA5E9;
            cAccentSoft = 0xFFE8F1FF;
            cInput = 0xFFF5F8FD;
            cNavBg = 0xFFFFFFFF;
        }
    }

    private void attachPressSpring(View v, float pressedScale) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(pressedScale).scaleY(pressedScale).alpha(0.92f)
                        .setDuration(85).setInterpolator(new DecelerateInterpolator()).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(190).setInterpolator(new OvershootInterpolator(1.6f)).start();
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
        rootStack.setBackgroundColor(cBg);

        // Main 4-tab shell
        mainShell = new LinearLayout(this);
        mainShell.setOrientation(LinearLayout.VERTICAL);
        mainShell.setBackgroundColor(cBg);

        FrameLayout contentFrame = new FrameLayout(this);
        tabPage0 = buildMyDevicesTab();
        tabPage1 = buildRemoteVpnTab();
        tabPage2 = buildAssistAndTransferTab();
        tabPage3 = buildProfileSettingsTab();
        contentFrame.addView(tabPage0);
        contentFrame.addView(tabPage1);
        contentFrame.addView(tabPage2);
        contentFrame.addView(tabPage3);
        mainShell.addView(contentFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Elevated 4-Tab Bottom Navigation Bar with Animated Pill Capsule
        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setBackgroundColor(cNavBg);
        bottomWrap.setElevation(dp(10));

        View navTopLine = new View(this);
        navTopLine.setBackgroundColor(cBorder);
        bottomWrap.addView(navTopLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(0.7f)));

        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setPadding(dp(8), dp(6), dp(8), dp(8));

        final int[] navIconKinds = { StreamIcons.DEVICES_DUAL, StreamIcons.CLOUD, StreamIcons.WINDOWS, StreamIcons.USER_CHECK };
        final String[] labels = { "我的设备", "异地组网", "远程协助", "我的" };
        for (int i = 0; i < 4; i++) {
            final int tabIdx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(4), dp(2), dp(4), dp(2));
            attachPressSpring(item, 0.92f);
            item.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                switchTab(tabIdx);
            });

            FrameLayout capsule = new FrameLayout(this);
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(StreamIcons.create(navIconKinds[i], cSubText, dp(21)));
            capsule.addView(iv, new FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER));

            TextView lb = new TextView(this);
            lb.setText(labels[i]);
            lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
            lb.setGravity(Gravity.CENTER);
            lb.setPadding(0, dp(3), 0, 0);

            item.addView(capsule, new LinearLayout.LayoutParams(dp(52), dp(30)));
            item.addView(lb);
            navItems[i] = item;
            navIconCapsules[i] = capsule;
            navIconViews[i] = iv;
            navLabels[i] = lb;
            bottomBar.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        bottomWrap.addView(bottomBar);
        mainShell.addView(bottomWrap);

        rootStack.addView(mainShell, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Device Detail Overlay
        detailOverlay = buildDeviceDetailOverlay();
        detailOverlay.setVisibility(View.GONE);
        rootStack.addView(detailOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(rootStack);
        DisplayScaleHelper.applyEdgeToEdge(this, darkTheme, rootStack, mainShell, bottomWrap, detailOverlay);
        uiReadyForAnim = false;
        switchTab(currentTab);
        uiReadyForAnim = true;
    }

    private void switchTab(int idx) {
        int prevTab = currentTab;
        boolean animate = uiReadyForAnim && prevTab != idx;
        currentTab = idx;
        View[] pages = { tabPage0, tabPage1, tabPage2, tabPage3 };
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] == null) continue;
            pages[i].animate().cancel();
            if (i == idx) {
                pages[i].setVisibility(View.VISIBLE);
                if (animate) {
                    float startX = (idx > prevTab) ? dp(24) : -dp(24);
                    pages[i].setTranslationX(startX);
                    pages[i].setAlpha(0f);
                    pages[i].animate().withLayer().translationX(0f).alpha(1f)
                            .setDuration(210).setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)).start();
                } else {
                    pages[i].setTranslationX(0f);
                    pages[i].setAlpha(1f);
                }
            } else {
                pages[i].setVisibility(View.GONE);
                pages[i].setTranslationX(0f);
                pages[i].setAlpha(1f);
            }
        }
        final int[] navIconKinds = { StreamIcons.DEVICES_DUAL, StreamIcons.CLOUD, StreamIcons.WINDOWS, StreamIcons.USER_CHECK };
        for (int i = 0; i < 4; i++) {
            boolean active = (i == idx);
            int col = active ? cAccent : cSubText;
            if (navIconCapsules[i] != null) {
                navIconCapsules[i].setBackground(active ? roundedBg(cAccentSoft, 15) : null);
                if (active && animate) {
                    navIconCapsules[i].animate().cancel();
                    navIconCapsules[i].setScaleX(0.75f);
                    navIconCapsules[i].setScaleY(0.85f);
                    navIconCapsules[i].animate().scaleX(1f).scaleY(1f)
                            .setDuration(210).setInterpolator(new OvershootInterpolator(1.8f)).start();
                }
            }
            if (navIconViews[i] != null) navIconViews[i].setImageDrawable(StreamIcons.create(navIconKinds[i], col, dp(21)));
            if (navLabels[i] != null) {
                navLabels[i].setTextColor(col);
                navLabels[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
        if (idx == 0) renderControllableDevices();
        if (idx == 2) refreshTransferPcFiles();
        if (idx == 3) { refreshSettingsWidgets(); }
    }

    // ==================== TAB 0: 可控设备 (Exact UU Screenshot 3!) ====================

    private View buildMyDevicesTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(20));

        // Top Header: "可控设备" + subtitle + Pill "全部设备" + Scan
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.setPadding(dp(2), dp(4), dp(2), dp(14));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(this);
        tvTitle.setText("可控设备");
        tvTitle.setTextColor(cText);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        TextView tvSub = new TextView(this);
        tvSub.setText("星驰远控 · UltraLink v7 直连引擎");
        tvSub.setTextColor(cAccent);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        tvSub.setPadding(0, dp(2), 0, 0);
        titleCol.addView(tvTitle);
        titleCol.addView(tvSub);
        headRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Soft elevated pill button "全部设备"
        LinearLayout allPill = new LinearLayout(this);
        allPill.setOrientation(LinearLayout.HORIZONTAL);
        allPill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable pillBg = roundedBg(cCard, 18);
        pillBg.setStroke(dp(0.8f), cBorder);
        allPill.setBackground(pillBg);
        allPill.setElevation(darkTheme ? dp(1) : dp(2));
        allPill.setPadding(dp(12), dp(7), dp(13), dp(7));
        ImageView allIv = new ImageView(this);
        allIv.setImageDrawable(StreamIcons.create(StreamIcons.DEVICES_DUAL, cAccent, dp(16)));
        TextView allTv = new TextView(this);
        allTv.setText("全部设备");
        allTv.setTextColor(cText);
        allTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        allTv.setPadding(dp(6), 0, 0, 0);
        allPill.addView(allIv, new LinearLayout.LayoutParams(dp(16), dp(16)));
        allPill.addView(allTv);
        attachPressSpring(allPill, 0.94f);
        allPill.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            scanLanHosts();
            Toast.makeText(this, "正在刷新局域网设备...", Toast.LENGTH_SHORT).show();
        });
        headRow.addView(allPill);

        ImageView quickScanBtn = new ImageView(this);
        quickScanBtn.setImageDrawable(StreamIcons.create(StreamIcons.SCAN, cAccent, dp(20)));
        GradientDrawable scanBg = roundedBg(cCard, 18);
        scanBg.setStroke(dp(0.8f), cBorder);
        quickScanBtn.setBackground(scanBg);
        quickScanBtn.setElevation(darkTheme ? dp(1) : dp(2));
        quickScanBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
        attachPressSpring(quickScanBtn, 0.90f);
        quickScanBtn.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            startActivityForResult(new Intent(this, QrScanActivity.class), REQ_QR);
            overridePendingTransition(R.anim.page_slide_in_right, R.anim.page_fade_out);
        });
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        scLp.leftMargin = dp(8);
        headRow.addView(quickScanBtn, scLp);
        root.addView(headRow);

        // Collapsible Section 1: 在线设备 N ^
        LinearLayout onHeaderRow = new LinearLayout(this);
        onHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        onHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        onHeaderRow.setPadding(dp(2), dp(4), dp(2), dp(8));
        lblOnlineHeader = new TextView(this);
        lblOnlineHeader.setText("在线设备 0");
        lblOnlineHeader.setTextColor(cSubText);
        lblOnlineHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        ivOnlineChev = new ImageView(this);
        ivOnlineChev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON_UP, cSubText, dp(16)));
        LinearLayout.LayoutParams ocLp = new LinearLayout.LayoutParams(dp(16), dp(16));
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
                onlineDevicesContainer.animate().alpha(1f).translationY(0f).setDuration(200).start();
            } else {
                onlineDevicesContainer.setVisibility(View.GONE);
            }
        });
        root.addView(onHeaderRow);

        onlineDevicesContainer = new LinearLayout(this);
        onlineDevicesContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(onlineDevicesContainer);

        // Collapsible Section 2: 离线设备 N ^
        LinearLayout offHeaderRow = new LinearLayout(this);
        offHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        offHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        offHeaderRow.setPadding(dp(2), dp(18), dp(2), dp(8));
        lblOfflineHeader = new TextView(this);
        lblOfflineHeader.setText("离线设备 0");
        lblOfflineHeader.setTextColor(cSubText);
        lblOfflineHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        ivOfflineChev = new ImageView(this);
        ivOfflineChev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON_UP, cSubText, dp(16)));
        LinearLayout.LayoutParams fcLp = new LinearLayout.LayoutParams(dp(16), dp(16));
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
                offlineDevicesContainer.animate().alpha(1f).translationY(0f).setDuration(200).start();
            } else {
                offlineDevicesContainer.setVisibility(View.GONE);
            }
        });
        root.addView(offHeaderRow);

        offlineDevicesContainer = new LinearLayout(this);
        offlineDevicesContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(offlineDevicesContainer);

        lblEmptyDevicesHint = new TextView(this);
        lblEmptyDevicesHint.setText("暂无发现的电脑\n请确认电脑已运行星驰远控，或点击右上角扫码 / 切换「异地组网」输入 9 位识别码");
        lblEmptyDevicesHint.setTextColor(cSubText);
        lblEmptyDevicesHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lblEmptyDevicesHint.setGravity(Gravity.CENTER);
        lblEmptyDevicesHint.setPadding(dp(20), dp(36), dp(20), dp(20));
        lblEmptyDevicesHint.setVisibility(View.GONE);
        root.addView(lblEmptyDevicesHint);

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

        lblOnlineHeader.setText("在线设备 " + onlineList.size());
        lblOfflineHeader.setText("离线设备 " + offlineList.size());

        onlineDevicesContainer.removeAllViews();
        offlineDevicesContainer.removeAllViews();
        deviceThumbViews.clear();

        for (HostEndpoint ep : onlineList) {
            onlineDevicesContainer.addView(buildUuHorizontalDeviceCard(ep, true));
        }
        for (HostEndpoint ep : offlineList) {
            offlineDevicesContainer.addView(buildUuHorizontalDeviceCard(ep, false));
        }

        lblEmptyDevicesHint.setVisibility((onlineList.isEmpty() && offlineList.isEmpty()) ? View.VISIBLE : View.GONE);
    }

    /**
     * Exact UU Remote Screenshot 3 Horizontal Rounded White Device Card:
     * Left 40% 16:9 wallpaper/live preview + top-left dark translucent "● 在线" pill;
     * Right 60% bold device name + blue/gray Windows 4-pane badge + right chevron ">".
     */
    private View buildUuHorizontalDeviceCard(final HostEndpoint ep, final boolean isOnline) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = roundedBg(cCard, 16);
        bg.setStroke(dp(0.8f), cBorder);
        card.setBackground(bg);
        card.setClipToOutline(true);
        card.setElevation(darkTheme ? dp(2) : dp(3));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96));
        cLp.bottomMargin = dp(11);
        card.setLayoutParams(cLp);

        // Left Thumbnail Preview (138dp wide, full height)
        FrameLayout thumbBox = new FrameLayout(this);
        thumbBox.setBackground(new Win11WallpaperDrawable(!isOnline));

        ImageView thumbIv = new ImageView(this);
        thumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap customBmp = loadCustomCover(ep);
        if (customBmp != null) thumbIv.setImageBitmap(customBmp);
        thumbBox.addView(thumbIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        deviceThumbViews.put(ep.stableKey(), thumbIv);

        if (isOnline) {
            LinearLayout badge = new LinearLayout(this);
            badge.setOrientation(LinearLayout.HORIZONTAL);
            badge.setGravity(Gravity.CENTER_VERTICAL);
            badge.setBackground(roundedBg(0xB814181F, 10));
            badge.setPadding(dp(7), dp(2.5f), dp(8), dp(2.5f));
            View dot = new View(this);
            dot.setBackground(roundedBg(0xFF00D65B, 4));
            badge.addView(dot, new LinearLayout.LayoutParams(dp(6), dp(6)));
            TextView bt = new TextView(this);
            bt.setText("在线");
            bt.setTextColor(Color.WHITE);
            bt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            bt.setPadding(dp(4), 0, 0, 0);
            badge.addView(bt);
            FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            bLp.leftMargin = dp(7);
            bLp.topMargin = dp(7);
            thumbBox.addView(badge, bLp);
        }
        card.addView(thumbBox, new LinearLayout.LayoutParams(dp(142), ViewGroup.LayoutParams.MATCH_PARENT));

        // Right Info + Windows Badge + Chevron
        LinearLayout rightInfo = new LinearLayout(this);
        rightInfo.setOrientation(LinearLayout.VERTICAL);
        rightInfo.setGravity(Gravity.CENTER_VERTICAL);
        rightInfo.setPadding(dp(14), dp(10), dp(8), dp(10));

        TextView nameTv = new TextView(this);
        nameTv.setText(ep.hostName != null && !ep.hostName.isEmpty() ? ep.hostName : ("电脑 " + ep.displayCode()));
        nameTv.setTextColor(cText);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        nameTv.setTypeface(null, Typeface.BOLD);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        rightInfo.addView(nameTv);

        LinearLayout badgeRow = new LinearLayout(this);
        badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        badgeRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(7);
        ImageView winIv = new ImageView(this);
        winIv.setImageDrawable(StreamIcons.create(StreamIcons.WINDOWS_BADGE, isOnline ? cAccent : 0xFFA3AEB8, dp(20)));
        badgeRow.addView(winIv, new LinearLayout.LayoutParams(dp(20), dp(20)));

        if (isOnline && ep.liveRouteTag != null && !ep.liveRouteTag.isEmpty()) {
            TextView routeTv = new TextView(this);
            String lat = ep.liveLatencyMs > 0 ? (" " + ep.liveLatencyMs + "ms") : "";
            routeTv.setText(ep.liveRouteTag.replace("● ", "").replace("⚡", "").replace("☁", "") + lat);
            routeTv.setTextColor(cSubText);
            routeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            routeTv.setPadding(dp(7), 0, 0, 0);
            badgeRow.addView(routeTv);
        }
        rightInfo.addView(badgeRow, brLp);
        card.addView(rightInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON, cSubText, dp(16)));
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        chLp.rightMargin = dp(14);
        card.addView(chev, chLp);

        attachPressSpring(card, 0.975f);
        card.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            openDeviceDetail(ep, isOnline);
        });
        return card;
    }

    // ==================== DEVICE DETAIL OVERLAY (Exact UU Screenshot 4!) ====================

    private LinearLayout buildDeviceDetailOverlay() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(cBg);
        wrap.setClickable(true);

        // Top Bar: <   [● 在线] 云朵啊云朵   ⋮
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(10), dp(12), dp(12), dp(10));

        ImageView btnBack = new ImageView(this);
        btnBack.setImageDrawable(StreamIcons.create(StreamIcons.BACK, cText, dp(22)));
        btnBack.setPadding(dp(8), dp(8), dp(8), dp(8));
        attachPressSpring(btnBack, 0.88f);
        btnBack.setOnClickListener(v -> closeDeviceDetail());
        topBar.addView(btnBack, new LinearLayout.LayoutParams(dp(38), dp(38)));

        detailStatusPill = new LinearLayout(this);
        detailStatusPill.setOrientation(LinearLayout.HORIZONTAL);
        detailStatusPill.setGravity(Gravity.CENTER_VERTICAL);
        detailStatusPill.setBackground(roundedBg(0xFF1A1F29, 14));
        detailStatusPill.setPadding(dp(9), dp(4), dp(10), dp(4));
        detailStatusDot = new View(this);
        detailStatusDot.setBackground(roundedBg(0xFF00D65B, 4));
        detailStatusPill.addView(detailStatusDot, new LinearLayout.LayoutParams(dp(7), dp(7)));
        lblDetailStatusText = new TextView(this);
        lblDetailStatusText.setText("在线");
        lblDetailStatusText.setTextColor(Color.WHITE);
        lblDetailStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        lblDetailStatusText.setPadding(dp(5), 0, 0, 0);
        detailStatusPill.addView(lblDetailStatusText);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.leftMargin = dp(4);
        topBar.addView(detailStatusPill, spLp);

        lblDetailTitle = new TextView(this);
        lblDetailTitle.setText("电脑");
        lblDetailTitle.setTextColor(cText);
        lblDetailTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        lblDetailTitle.setTypeface(null, Typeface.BOLD);
        lblDetailTitle.setSingleLine(true);
        lblDetailTitle.setEllipsize(TextUtils.TruncateAt.END);
        lblDetailTitle.setPadding(dp(10), 0, dp(8), 0);
        topBar.addView(lblDetailTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView btnMore = new ImageView(this);
        btnMore.setImageDrawable(StreamIcons.create(StreamIcons.MORE_VERT, cText, dp(22)));
        btnMore.setPadding(dp(8), dp(8), dp(8), dp(8));
        btnMore.setOnClickListener(v -> {
            if (detailDevice != null) showSavedHostMenu(detailDevice);
        });
        topBar.addView(btnMore, new LinearLayout.LayoutParams(dp(38), dp(38)));
        wrap.addView(topBar);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(6), dp(16), dp(24));

        // Unified Hero Card (Preview + "进入桌面 >" + 4-Column Action Bar)
        LinearLayout heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable hcBg = roundedBg(cCard, 16);
        hcBg.setStroke(dp(0.8f), cBorder);
        heroCard.setBackground(hcBg);
        heroCard.setClipToOutline(true);
        heroCard.setElevation(darkTheme ? dp(2) : dp(3));

        FrameLayout heroPreviewFrame = new FrameLayout(this);
        heroPreviewFrame.setBackground(new Win11WallpaperDrawable(false));
        detailHeroImage = new ImageView(this);
        detailHeroImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroPreviewFrame.addView(detailHeroImage, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top-right translucent pill: "🖼 更换封面"
        TextView btnPickCover = new TextView(this);
        btnPickCover.setText("🖼 更换封面");
        btnPickCover.setTextColor(Color.WHITE);
        btnPickCover.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        btnPickCover.setTypeface(null, Typeface.BOLD);
        GradientDrawable covBg = roundedBg(0x88111827, 14);
        covBg.setStroke(dp(0.8f), 0x55FFFFFF);
        btnPickCover.setBackground(covBg);
        btnPickCover.setPadding(dp(10), dp(4.5f), dp(10), dp(4.5f));
        attachPressSpring(btnPickCover, 0.93f);
        btnPickCover.setOnClickListener(v -> {
            if (detailDevice != null) pickCustomCoverFor(detailDevice.stableKey());
        });
        FrameLayout.LayoutParams covLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        covLp.topMargin = dp(10);
        covLp.rightMargin = dp(10);
        heroPreviewFrame.addView(btnPickCover, covLp);

        // Bottom dark gradient scrim + centered "进入桌面 >"
        LinearLayout scrim = new LinearLayout(this);
        scrim.setOrientation(LinearLayout.HORIZONTAL);
        scrim.setGravity(Gravity.CENTER);
        GradientDrawable scrimBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xCC0D1117});
        scrim.setBackground(scrimBg);
        scrim.setPadding(dp(16), dp(22), dp(16), dp(14));
        TextView enterTv = new TextView(this);
        enterTv.setText("进入桌面  ›");
        enterTv.setTextColor(Color.WHITE);
        enterTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        enterTv.setTypeface(null, Typeface.BOLD);
        scrim.addView(enterTv);
        heroPreviewFrame.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(72), Gravity.BOTTOM));

        attachPressSpring(heroPreviewFrame, 0.985f);
        heroPreviewFrame.setOnClickListener(v -> {
            if (detailDevice == null) return;
            DisplayScaleHelper.vibrateTick(v, this, false);
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            String savedAuth = sp.getString("auth_" + detailDevice.deviceId, "");
            if ((detailDevice.auth == null || detailDevice.auth.isEmpty()) && !savedAuth.isEmpty()) {
                detailDevice.auth = savedAuth;
            }
            activeTransferHost = detailDevice;
            launchStream(detailDevice);
        });
        heroCard.addView(heroPreviewFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(206)));

        // 4-Column White Action Strip: 文件传输 | 观看模式 | 终端 | 更多
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setBackgroundColor(cCard);
        actionRow.setPadding(dp(4), dp(12), dp(4), dp(12));

        actionRow.addView(makeDetailActionCell(StreamIcons.FILE_XFER, "文件传输", null, v -> {
            if (detailDevice != null) activeTransferHost = detailDevice;
            closeDeviceDetail();
            switchTab(2);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        actionRow.addView(makeDetailActionCell(StreamIcons.PLAY_SCREEN, "观看模式", "低延迟", v -> {
            if (detailDevice == null) return;
            activeTransferHost = detailDevice;
            launchStream(detailDevice);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        actionRow.addView(makeDetailActionCell(StreamIcons.TERMINAL, "终端", null, v -> {
            if (detailDevice != null) showRemoteTerminalDialog(detailDevice);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        actionRow.addView(makeDetailActionCell(StreamIcons.WINDOWS, "更多", null, v -> {
            if (detailDevice != null) showDeviceQuickControlsDialog(detailDevice);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        heroCard.addView(actionRow);
        body.addView(heroCard);

        // 快速启动 Section (Exact UU Screenshot 4 Dashed Box!)
        TextView qlTitle = new TextView(this);
        qlTitle.setText("快速启动");
        qlTitle.setTextColor(cText);
        qlTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        qlTitle.setTypeface(null, Typeface.BOLD);
        qlTitle.setPadding(dp(2), dp(22), dp(2), dp(12));
        body.addView(qlTitle);

        detailQuickLaunchContainer = new LinearLayout(this);
        detailQuickLaunchContainer.setOrientation(LinearLayout.VERTICAL);
        detailQuickLaunchContainer.setGravity(Gravity.CENTER);
        detailQuickLaunchContainer.setMinimumHeight(dp(205));
        detailQuickLaunchContainer.setBackground(new DashedBoxDrawable(dp(14), darkTheme ? 0xFF334155 : 0xFFD0D7E2));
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
        if (isOnline) {
            detailStatusPill.setBackground(roundedBg(0xFF1A1F29, 14));
            detailStatusDot.setBackground(roundedBg(0xFF00D65B, 4));
            lblDetailStatusText.setText("在线");
            lblDetailStatusText.setTextColor(Color.WHITE);
        } else {
            detailStatusPill.setBackground(roundedBg(cPillBg, 14));
            detailStatusDot.setBackground(roundedBg(0xFF94A3B8, 4));
            lblDetailStatusText.setText("离线");
            lblDetailStatusText.setTextColor(cSubText);
        }

        Bitmap bmp = loadCustomCover(ep);
        detailHeroImage.setImageBitmap(bmp);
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
                    Toast.makeText(this, "在电脑端星驰远控首页「快速启动」添加常用程序后，将自动同步到此一键远程启动", Toast.LENGTH_LONG).show());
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
        final String host = !ep.lanIp.isEmpty() ? ep.lanIp : ep.publicIpv6;
        if (host == null || host.isEmpty()) return;
        final String acctAuth = "";
        final SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        final String auth = (ep.auth != null && !ep.auth.isEmpty()) ? ep.auth : sp.getString("auth_" + ep.deviceId, "");

        new Thread(() -> {
            try {
                String urlStr = "http://" + GameStreamHttp.formatUrlHost(host) + ":" + ep.coordPort
                        + "/api/v1/quicklaunch/list?auth=" + URLEncoder.encode(auth, "UTF-8")
                        + "&acctAuth=" + URLEncoder.encode(acctAuth, "UTF-8");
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
        String host = !ep.lanIp.isEmpty() ? ep.lanIp : ep.publicIpv6;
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
        new AlertDialog.Builder(this)
                .setTitle("远程终端 · " + ep.hostName)
                .setView(et)
                .setPositiveButton("执行", (d, w) -> {
                    String cmd = et.getText().toString().trim();
                    if (cmd.isEmpty()) return;
                    String host = !ep.lanIp.isEmpty() ? ep.lanIp : ep.publicIpv6;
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
                            runOnUiThread(() -> new AlertDialog.Builder(this)
                                    .setTitle("终端输出")
                                    .setMessage(out.isEmpty() ? "(执行完成，无输出)" : out)
                                    .setPositiveButton("确定", null)
                                    .show());
                        } catch (Throwable t) {
                            runOnUiThread(() -> Toast.makeText(this, "终端请求失败：" + t.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showDeviceQuickControlsDialog(HostEndpoint ep) {
        String[] actions = {
                "⚡ 远程开机 (Wake-on-LAN)",
                "🔒 锁定电脑屏幕",
                "🔇 被控端静音",
                "🔊 恢复电脑声音",
                "🙈 开启防窥黑屏",
                "🔑 重新输入密码并连接"
        };
        new AlertDialog.Builder(this)
                .setTitle(ep.hostName + " · 更多控制")
                .setItems(actions, (d, which) -> {
                    switch (which) {
                        case 0: triggerWakeOnLan(ep); break;
                        case 1: sendRemoteQuickAction(ep, "lock"); break;
                        case 2: sendRemoteQuickAction(ep, "mute"); break;
                        case 3: sendRemoteQuickAction(ep, "unmute"); break;
                        case 4: sendRemoteQuickAction(ep, "privacy_on"); break;
                        case 5: promptLanAuthAndConnect(ep); break;
                    }
                })
                .show();
    }

    private void sendRemoteQuickAction(HostEndpoint ep, String action) {
        String host = !ep.lanIp.isEmpty() ? ep.lanIp : ep.publicIpv6;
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

    // ==================== TAB 1: 异地组网 (VPN + 沪宁京低延迟节点) ====================

    private View buildRemoteVpnTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(20));

        TextView tvTitle = new TextView(this);
        tvTitle.setText("异地组网");
        tvTitle.setTextColor(cText);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setPadding(dp(2), dp(4), dp(2), dp(14));
        root.addView(tvTitle);

        LinearLayout tunnelCard = makeCard();
        tunnelCard.addView(makeSectionTitle("UltraLink v7 · 零VPN 异地直连"));
        tunnelCard.addView(makeHint("原生 IPv6 + IPv4 STUN/ICE 穿透，无需系统 VPN，支持 2K 120Hz 低延迟远控"));

        lblVpnCardStatus = new TextView(this);
        lblVpnCardStatus.setText("⚡ UltraLink v7 就绪 · 输入电脑 9 位设备码即可直连");
        lblVpnCardStatus.setTextColor(cAccentDark);
        lblVpnCardStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lblVpnCardStatus.setBackground(roundedBg(cAccentSoft, 10));
        lblVpnCardStatus.setPadding(dp(11), dp(8), dp(11), dp(8));
        tunnelCard.addView(lblVpnCardStatus, topLp(10));

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        inputTunnelHost = makeEditText("输入电脑 9 位设备识别码（如 236 732 516）", InputType.TYPE_CLASS_TEXT);
        inputTunnelHost.setText(sp.getString("last_tunnel_host", ""));
        inputAuthCode = makeEditText("访问密码（同账号免密可留空）", InputType.TYPE_CLASS_TEXT);
        inputAuthCode.setText(sp.getString("last_auth_code", ""));
        inputCustomRelay = makeEditText("自建 UDP 中继地址（可选，如 relay.xxx.com:47997）", InputType.TYPE_CLASS_TEXT);
        inputCustomRelay.setText(sp.getString("custom_udp_relay", ""));

        tunnelCard.addView(inputTunnelHost, topLp(10));
        tunnelCard.addView(inputAuthCode, topLp(9));
        tunnelCard.addView(inputCustomRelay, topLp(9));

        LinearLayout vpnBtnRow = new LinearLayout(this);
        vpnBtnRow.setOrientation(LinearLayout.HORIZONTAL);

        btnVpnToggle = new Button(this);
        btnVpnToggle.setText("保存中继/刷新");
        btnVpnToggle.setAllCaps(false);
        btnVpnToggle.setTextColor(cAccent);
        btnVpnToggle.setTypeface(null, Typeface.BOLD);
        btnVpnToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        GradientDrawable toggleBg = roundedBg(cAccentSoft, 11);
        toggleBg.setStroke(dp(1), cAccent);
        btnVpnToggle.setBackground(toggleBg);
        btnVpnToggle.setPadding(dp(10), dp(11), dp(10), dp(11));
        attachPressSpring(btnVpnToggle, 0.95f);
        btnVpnToggle.setOnClickListener(v -> toggleVpnFromCard());

        btnVpnConnectNow = new Button(this);
        btnVpnConnectNow.setText("立即异地直连");
        btnVpnConnectNow.setAllCaps(false);
        btnVpnConnectNow.setTextColor(Color.WHITE);
        btnVpnConnectNow.setTypeface(null, Typeface.BOLD);
        btnVpnConnectNow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btnVpnConnectNow.setBackground(makePrimaryGradient(11));
        btnVpnConnectNow.setElevation(dp(3));
        btnVpnConnectNow.setPadding(dp(10), dp(11), dp(10), dp(11));
        attachPressSpring(btnVpnConnectNow, 0.95f);
        btnVpnConnectNow.setOnClickListener(v -> connectByPenetrationHost());

        LinearLayout.LayoutParams vb1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams vb2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
        vb2.leftMargin = dp(10);
        vpnBtnRow.addView(btnVpnToggle, vb1);
        vpnBtnRow.addView(btnVpnConnectNow, vb2);
        tunnelCard.addView(vpnBtnRow, topLp(12));

        root.addView(tunnelCard);
        refreshVpnCardUi();

        scroll.addView(root);
        return scroll;
    }

    // ==================== TAB 2: 远程协助 & 双向文件传输 ====================

    private View buildAssistAndTransferTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(20));

        TextView tvTitle = new TextView(this);
        tvTitle.setText("远程协助");
        tvTitle.setTextColor(cText);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setPadding(dp(2), dp(4), dp(2), dp(14));
        root.addView(tvTitle);

        // Quick 2-column Scan & Link Connect tiles
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout tileScan = makeFeatureTile(StreamIcons.SCAN, cAccent, "扫码连接", "扫电脑二维码 >",
                v -> {
                    startActivityForResult(new Intent(this, QrScanActivity.class), REQ_QR);
                    overridePendingTransition(R.anim.page_slide_in_right, R.anim.page_fade_out);
                });
        LinearLayout tileLink = makeFeatureTile(StreamIcons.LINK, 0xFF0D9488, "口令接入", "粘贴连接链接 >",
                v -> showQuickLinkConnectDialog());
        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        q2.leftMargin = dp(10);
        quickRow.addView(tileScan, q1);
        quickRow.addView(tileLink, q2);
        root.addView(quickRow);

        // Bidirectional File Transfer Card
        LinearLayout topCard = makeCard();
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.addView(makeSectionTitle("文件传输"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnPickHost = new Button(this);
        btnPickHost.setText("切换电脑");
        btnPickHost.setAllCaps(false);
        btnPickHost.setTextColor(cAccent);
        btnPickHost.setTypeface(null, Typeface.BOLD);
        btnPickHost.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btnPickHost.setBackground(roundedBg(cAccentSoft, 10));
        btnPickHost.setPadding(dp(10), dp(5), dp(10), dp(5));
        btnPickHost.setMinHeight(0); btnPickHost.setMinimumHeight(0);
        btnPickHost.setOnClickListener(v -> showTransferTargetPicker());
        headRow.addView(btnPickHost);
        topCard.addView(headRow);

        lblTransferTarget = makeHint("目标电脑：自动选择当前在线电脑");
        topCard.addView(lblTransferTarget);
        lblTransferStatus = makeHint("支持多选批量发送 · 下载保存在「下载/MoonShineLink」");
        topCard.addView(lblTransferStatus);

        // Live Transfer Progress Card (hidden when idle)
        transferProgressCard = new LinearLayout(this);
        transferProgressCard.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable progBg = roundedBg(cSubCard, 12);
        progBg.setStroke(dp(0.8f), cBorder);
        transferProgressCard.setBackground(progBg);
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
        btnSend.setBackground(makePrimaryGradient(10));
        btnSend.setElevation(dp(3));
        btnSend.setPadding(dp(10), dp(10), dp(10), dp(10));
        attachPressSpring(btnSend, 0.95f);
        btnSend.setOnClickListener(v -> pickFileToUpload());

        Button btnRef = new Button(this);
        btnRef.setText("刷新电脑共享");
        btnRef.setAllCaps(false);
        btnRef.setTextColor(cAccent);
        btnRef.setTypeface(null, Typeface.BOLD);
        btnRef.setBackground(roundedBg(cAccentSoft, 10));
        btnRef.setPadding(dp(10), dp(10), dp(10), dp(10));
        attachPressSpring(btnRef, 0.95f);
        btnRef.setOnClickListener(v -> refreshTransferPcFiles());

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b2.leftMargin = dp(8);
        btnRow.addView(btnSend, b1);
        btnRow.addView(btnRef, b2);
        topCard.addView(btnRow, topLp(10));
        root.addView(topCard, cardLp());

        LinearLayout listCard = makeCard();
        listCard.addView(makeSectionTitle("电脑共享文件"));
        pcSharedFilesPanel = new LinearLayout(this);
        pcSharedFilesPanel.setOrientation(LinearLayout.VERTICAL);
        listCard.addView(pcSharedFilesPanel, topLp(4));
        root.addView(listCard, cardLp());

        LinearLayout logCard = makeCard();
        logCard.addView(makeSectionTitle("最近传输记录"));
        transferLogPanel = new LinearLayout(this);
        transferLogPanel.setOrientation(LinearLayout.VERTICAL);
        logCard.addView(transferLogPanel, topLp(4));
        renderTransferLogs();
        root.addView(logCard, cardLp());

        scroll.addView(root);
        return scroll;
    }

    // ==================== TAB 3: 我的 (账号 + 极简设置) ====================

    private View buildProfileSettingsTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(22));

        TextView tvTitle = new TextView(this);
        tvTitle.setText("我的");
        tvTitle.setTextColor(cText);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setPadding(dp(2), dp(4), dp(2), dp(12));
        root.addView(tvTitle);

        // NovaLink Brand Identity Hero Card
        LinearLayout brandCard = new LinearLayout(this);
        brandCard.setOrientation(LinearLayout.HORIZONTAL);
        brandCard.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bBg = roundedBg(cCard, 16);
        bBg.setStroke(dp(0.8f), cBorder);
        brandCard.setBackground(bBg);
        brandCard.setElevation(darkTheme ? dp(2) : dp(3));
        brandCard.setPadding(dp(16), dp(14), dp(16), dp(14));

        ImageView brandLogo = new ImageView(this);
        brandLogo.setImageResource(R.mipmap.ic_launcher);
        brandCard.addView(brandLogo, new LinearLayout.LayoutParams(dp(46), dp(46)));

        LinearLayout brandInfo = new LinearLayout(this);
        brandInfo.setOrientation(LinearLayout.VERTICAL);
        brandInfo.setPadding(dp(13), 0, 0, 0);
        TextView brandName = new TextView(this);
        brandName.setText("星驰远控 NovaLink");
        brandName.setTextColor(cText);
        brandName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        brandName.setTypeface(null, Typeface.BOLD);
        TextView brandTag = new TextView(this);
        brandTag.setText("v1.30.88 · 零VPN 2K 120Hz 超低延迟直连");
        brandTag.setTextColor(cAccent);
        brandTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        brandTag.setPadding(0, dp(3), 0, 0);
        brandInfo.addView(brandName);
        brandInfo.addView(brandTag);
        brandCard.addView(brandInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(brandCard);

        // Clean Settings List Card
        LinearLayout listCard = makeCard();
        listCard.setPadding(dp(16), dp(4), dp(14), dp(4));

        lblRowQualityVal = new TextView(this);
        lblRowTouchVal = new TextView(this);
        lblRowScaleVal = new TextView(this);

        swP2pSmart = new TogglePillView(this);
        swHevc = new TogglePillView(this);
        swAudio = new TogglePillView(this);
        swHud = new TogglePillView(this);
        swHaptic = new TogglePillView(this);
        swReconnect = new TogglePillView(this);
        swDark = new TogglePillView(this);

        listCard.addView(makeCleanNavListRow(StreamIcons.QUALITY, "默认画质", lblRowQualityVal, v -> showQualityPickerDialog()));
        listCard.addView(makeListDivider());
        listCard.addView(makeCleanNavListRow(StreamIcons.TOUCH, "触控方式", lblRowTouchVal, v -> showTouchModePickerDialog()));
        listCard.addView(makeListDivider());
        listCard.addView(makeCleanSwitchListRow(StreamIcons.BOOST, "异地弱网低延迟保护", swP2pSmart, () -> {
            p2pSmartOpt = !p2pSmartOpt;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("p2p_smart_opt", p2pSmartOpt).apply();
            refreshSettingsWidgets();
        }));
        listCard.addView(makeListDivider());
        listCard.addView(makeCleanSwitchListRow(StreamIcons.DISPLAY, "HEVC 硬解优先", swHevc, () -> {
            preferHevc = !preferHevc;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("prefer_hevc", preferHevc).apply();
            refreshSettingsWidgets();
        }));
        listCard.addView(makeListDivider());
        listCard.addView(makeCleanSwitchListRow(StreamIcons.SOUND_ON, "远程音频", swAudio, () -> {
            audioEnabled = !audioEnabled;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("audio_enabled", audioEnabled).apply();
            refreshSettingsWidgets();
        }));
        listCard.addView(makeListDivider());
        listCard.addView(makeCleanSwitchListRow(StreamIcons.NETWORK, "性能状态浮窗", swHud, () -> {
            showHud = !showHud;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("show_hud", showHud).apply();
            refreshSettingsWidgets();
        }));
        listCard.addView(makeListDivider());
        listCard.addView(makeCleanSwitchListRow(StreamIcons.GAMEPAD, "按键震动", swHaptic, () -> {
            boolean next = !DisplayScaleHelper.isHapticEnabled(this);
            DisplayScaleHelper.setHapticEnabled(this, next);
            if (next) DisplayScaleHelper.vibrateTick(swHaptic, this, true);
            refreshSettingsWidgets();
        }));
        listCard.addView(makeListDivider());
        listCard.addView(makeCleanSwitchListRow(StreamIcons.SHIELD, "断线自动重连", swReconnect, () -> {
            autoReconnect = !autoReconnect;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("auto_reconnect", autoReconnect).apply();
            refreshSettingsWidgets();
        }));
        listCard.addView(makeListDivider());
        listCard.addView(makeCleanNavListRow(StreamIcons.RULER, "界面缩放", lblRowScaleVal, v -> showUiScalePickerDialog()));
        listCard.addView(makeListDivider());
        listCard.addView(makeCleanSwitchListRow(StreamIcons.MOON, "深色外观", swDark, this::toggleTheme));

        root.addView(listCard, cardLp());
        refreshSettingsWidgets();

        TextView verTv = new TextView(this);
        verTv.setText("星驰远控 NovaLink v1.30.88 · 适配 " + phoneNativeW + "×" + phoneNativeH);
        verTv.setTextColor(cSubText);
        verTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        verTv.setGravity(Gravity.CENTER);
        verTv.setPadding(0, dp(16), 0, dp(6));
        root.addView(verTv);

        scroll.addView(root);
        return scroll;
    }

    private void toggleTheme() {
        darkTheme = !darkTheme;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("dark_theme", darkTheme).apply();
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
        if (rootStack != null) {
            rootStack.setAlpha(0.72f);
            rootStack.animate().alpha(1f).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    // ==================== CORE NETWORKING, DISCOVERY, VPN & FILE TRANSFER ====================

    private void scanLanHosts() {
        scanLanHosts(null);
    }

    private void scanLanHosts(final Runnable onDone) {
        new Thread(() -> {
            List<HostEndpoint> hosts = new ArrayList<>();
            try {
                List<HostEndpoint> scanned = LanScanner.scan(1000);
                if (scanned != null) hosts = scanned;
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
        }, "MoonShine-LanScan").start();
    }

    private List<HostEndpoint> collectOnlineEndpoints() {
        List<HostEndpoint> all = new ArrayList<>();
        for (HostEndpoint lan : discoveredHosts) {
            HostEndpoint copy = new HostEndpoint();
            copy.hostName = lan.hostName;
            copy.deviceId = lan.deviceId;
            copy.lanIp = lan.lanIp;
            copy.publicIpv6 = lan.publicIpv6;
            copy.udpPort = lan.udpPort > 0 ? lan.udpPort : UltraLinkProtocol.DEFAULT_UDP_PORT;
            copy.coordPort = lan.coordPort;
            copy.nativePort = lan.nativePort;
            copy.auth = lan.auth;
            copy.sunshineReady = lan.sunshineReady;
            copy.liveRouteTag = "局域网";
            all.add(copy);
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
        lblVpnCardStatus.setText("⚡ " + v6Info + " · 零VPN直连，无需系统VPN权限");
        btnVpnToggle.setText("保存中继/刷新");
    }

    private void toggleVpnFromCard() {
        String relay = inputCustomRelay != null ? inputCustomRelay.getText().toString().trim() : "";
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("custom_udp_relay", relay).apply();
        new Thread(() -> {
            cachedLocalIpv6 = WanDirectClient.detectLocalGlobalIpv6();
            runOnUiThread(() -> {
                refreshVpnCardUi();
                Toast.makeText(this, relay.isEmpty() ? "已刷新 UltraLink v7 状态" : "已保存自建 UDP 中继：" + relay, Toast.LENGTH_SHORT).show();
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
            switchTab(2);
        }
    }

    private void launchStream(HostEndpoint ep) {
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
        new AlertDialog.Builder(this)
                .setTitle(ep.hostName)
                .setItems(actions, (d, which) -> {
                    switch (which) {
                        case 0: SavedHostsStore.togglePin(this, ep.stableKey()); renderControllableDevices(); break;
                        case 1: pickCustomCoverFor(ep.stableKey()); break;
                        case 2: clearCustomCover(ep.stableKey()); break;
                        case 3: triggerWakeOnLan(ep); break;
                        case 4: showEditHostDialog(ep, null); break;
                        case 5: activeTransferHost = ep; closeDeviceDetail(); switchTab(2); break;
                        case 6: promptLanAuthAndConnect(ep); break;
                        case 7: SavedHostsStore.remove(this, ep.stableKey()); closeDeviceDetail(); renderControllableDevices(); break;
                    }
                })
                .show();
    }

    private void showEditHostDialog(HostEndpoint ep, String extraTip) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(6));
        if (extraTip != null) box.addView(makeHint(extraTip));
        EditText etName = makeEditText("电脑备注名称", InputType.TYPE_CLASS_TEXT);
        etName.setText(ep.hostName);
        EditText etMac = makeEditText("网卡 MAC（如 AA:BB:CC:DD:EE:FF）", InputType.TYPE_CLASS_TEXT);
        etMac.setText(ep.macAddress);
        box.addView(etName);
        box.addView(etMac, topLp(8));
        new AlertDialog.Builder(this)
                .setTitle("编辑设备信息")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    SavedHostsStore.updateMacAndName(this, ep.stableKey(), etName.getText().toString(), etMac.getText().toString());
                    ep.hostName = etName.getText().toString().trim();
                    ep.macAddress = etMac.getText().toString().trim().toUpperCase(Locale.US);
                    if (lblDetailTitle != null && detailDevice == ep) lblDetailTitle.setText(ep.hostName);
                    renderControllableDevices();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptLanAuthAndConnect(HostEndpoint ep) {
        EditText codeEt = makeEditText("输入临时或固定密码（免密可留空）", InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this)
                .setTitle("连接到 " + ep.hostName)
                .setView(codeEt)
                .setPositiveButton("连接", (d, w) -> {
                    String auth = codeEt.getText().toString().trim();
                    ep.auth = auth;
                    if (!auth.isEmpty() && !ep.deviceId.isEmpty()) {
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("auth_" + ep.deviceId, auth).apply();
                    }
                    launchStream(ep);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showQuickLinkConnectDialog() {
        EditText et = makeEditText("粘贴 moonshine://connect?... 链接", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this)
                .setTitle("通过连接口令接入")
                .setView(et)
                .setPositiveButton("立即连接", (d, w) -> {
                    HostEndpoint ep = HostEndpoint.parseQrOrUrl(et.getText().toString().trim());
                    if (ep == null) {
                        Toast.makeText(this, "未识别的连接链接格式", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    activeTransferHost = ep;
                    launchStream(ep);
                })
                .setNegativeButton("取消", null)
                .show();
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
        new AlertDialog.Builder(this)
                .setTitle("选择文件传输目标电脑")
                .setItems(labels, (d, which) -> {
                    activeTransferHost = candidates.get(which);
                    refreshTransferPcFiles();
                })
                .show();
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
        lblTransferStatus.setText("正在下载 " + name + " ...");
        updateTransferProgressUi(true, "⬇ 正在下载 " + name, expectedSize > 0 ? 0 : -1, "连接中...");
        new Thread(() -> {
            try {
                String urlStr = "http://" + GameStreamHttp.formatUrlHost(target.preferredFileTransferHost()) + ":" + target.coordPort
                        + "/api/v1/files/download/" + id + "?auth=" + URLEncoder.encode(auth, "UTF-8");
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
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MoonShineLink");
                    values.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (itemUri == null) throw new Exception("无法创建下载文件");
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
                                updateTransferProgressUi(true, "⬇ 正在下载 " + name, pct, det);
                            }
                        }
                    }
                    values.clear();
                    values.put(MediaStore.Downloads.IS_PENDING, 0);
                    resolver.update(itemUri, values, null, null);
                } else {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "MoonShineLink");
                    if (!dir.exists()) dir.mkdirs();
                    try (InputStream in = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(new File(dir, name))) {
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
                                updateTransferProgressUi(true, "⬇ 正在下载 " + name, pct, det);
                            }
                        }
                    }
                }
                final long dlBytes = got;
                runOnUiThread(() -> {
                    updateTransferProgressUi(false, "", 0, "");
                    lblTransferStatus.setText("✅ 已下载：" + name + " (" + formatBytesShort(dlBytes) + ")");
                    appendTransferLog("下载完成：" + name + " (" + formatBytesShort(dlBytes) + ")");
                    Toast.makeText(this, "下载完成：" + name, Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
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
        String[] items = { "原画 2K 120Hz（满屏原生高刷）", "高清 1080P 120Hz", "清晰 90Hz（均衡省流）", "流畅 60Hz（弱网极速低延迟）" };
        new AlertDialog.Builder(this)
                .setTitle("默认画质")
                .setSingleChoiceItems(items, qualityLevel, (d, which) -> {
                    qualityLevel = which;
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("quality_level", which).apply();
                    refreshSettingsWidgets();
                    d.dismiss();
                })
                .show();
    }

    private void showTouchModePickerDialog() {
        String[] items = { "触控板（单指滑控指针 / 双指滚轮与右键）", "原生多点（Windows 触屏直触）" };
        int checked = (inputMode == StreamActivity.INPUT_NATIVE_TOUCH) ? 1 : 0;
        new AlertDialog.Builder(this)
                .setTitle("默认触控方式")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    inputMode = (which == 1) ? StreamActivity.INPUT_NATIVE_TOUCH : StreamActivity.INPUT_TRACKPAD;
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("input_mode", inputMode).apply();
                    refreshSettingsWidgets();
                    d.dismiss();
                })
                .show();
    }

    private void showUiScalePickerDialog() {
        final float[] factors = {0.90f, 1.00f, 1.10f, 1.20f};
        String[] items = {"紧凑 90%", "标准 100%", "舒适 110%", "大字 120%"};
        float cur = DisplayScaleHelper.loadUserUiScale(this);
        int checked = 1;
        for (int i = 0; i < factors.length; i++) if (Math.abs(cur - factors[i]) < 0.04f) checked = i;
        new AlertDialog.Builder(this)
                .setTitle("界面缩放比例")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    DisplayScaleHelper.saveUserUiScale(this, factors[which]);
                    d.dismiss();
                    recreate();
                })
                .show();
    }

    private void refreshSettingsWidgets() {
        if (lblRowQualityVal != null) lblRowQualityVal.setText(qualityLevelName(qualityLevel));
        if (lblRowTouchVal != null) lblRowTouchVal.setText(getInputModeShortName(inputMode));
        if (lblRowScaleVal != null) lblRowScaleVal.setText(Math.round(DisplayScaleHelper.loadUserUiScale(this) * 100) + "%");
        if (swP2pSmart != null) { swP2pSmart.setDarkMode(darkTheme); swP2pSmart.setChecked(p2pSmartOpt); }
        if (swHevc != null) { swHevc.setDarkMode(darkTheme); swHevc.setChecked(preferHevc); }
        if (swHaptic != null) { swHaptic.setDarkMode(darkTheme); swHaptic.setChecked(DisplayScaleHelper.isHapticEnabled(this)); }
        if (swAudio != null) { swAudio.setDarkMode(darkTheme); swAudio.setChecked(audioEnabled); }
        if (swHud != null) { swHud.setDarkMode(darkTheme); swHud.setChecked(showHud); }
        if (swReconnect != null) { swReconnect.setDarkMode(darkTheme); swReconnect.setChecked(autoReconnect); }
        if (swDark != null) { swDark.setDarkMode(darkTheme); swDark.setChecked(darkTheme); }
    }

    // ==================== CUSTOM DRAWABLES & UI BUILDERS ====================

    /** Procedural Win11-style blue ribbon wallpaper fallback (crisp & offline-muted variant). */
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
                    : new int[]{0xFF0D1836, 0xFF16336C, 0xFF2563EB, 0xFF38BDF8};
            base.setShader(new LinearGradient(0, 0, w, h, bgCols, null, Shader.TileMode.CLAMP));
            canvas.drawRect(rect, base);

            wave1.setShader(new RadialGradient(w * 0.28f, h * 0.78f, Math.max(w, h) * 0.60f,
                    muted ? 0x664F46E5 : 0xAA6366F1, 0x004F46E5, Shader.TileMode.CLAMP));
            canvas.drawCircle(w * 0.28f, h * 0.78f, Math.max(w, h) * 0.60f, wave1);

            wave2.setShader(new RadialGradient(w * 0.78f, h * 0.22f, Math.max(w, h) * 0.50f,
                    muted ? 0x5538BDF8 : 0xBB38BDF8, 0x0038BDF8, Shader.TileMode.CLAMP));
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
        tile.setElevation(darkTheme ? dp(1.5f) : dp(2.5f));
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

    private LinearLayout makeCleanSwitchListRow(int iconKind, String title, TogglePillView sw, Runnable onToggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(11), 0, dp(11));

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
        lp.leftMargin = dp(31);
        d.setLayoutParams(lp);
        return d;
    }

    private GradientDrawable makePrimaryGradient(int radiusDp) {
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{cAccent, cAccentDark});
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
        GradientDrawable bg = roundedBg(cCard, 16);
        bg.setStroke(dp(0.8f), cBorder);
        card.setBackground(bg);
        card.setElevation(darkTheme ? dp(1.5f) : dp(2.5f));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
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
        GradientDrawable bg = roundedBg(cInput, 10);
        bg.setStroke(dp(0.9f), cBorder);
        et.setBackground(bg);
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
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
            GradientDrawable bg = roundedBg(cCard, 20);
            bg.setStroke(dp(0.8f), cBorder);
            headerPill.setBackground(bg);
            headerPill.setElevation(dp(4));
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
                        lblState.setText("释放立即刷新");
                        if (!thresholdTicked) {
                            thresholdTicked = true;
                            DisplayScaleHelper.vibrateTick(this, getContext(), false);
                        }
                    } else {
                        lblState.setText("下拉刷新设备");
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
            lblState.setText("正在扫描设备...");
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
