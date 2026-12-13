package com.moonshinelink.app;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowMetrics;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.limelight.nvstream.protocol.GameStreamHttp;
import com.moonshinelink.app.model.HostEndpoint;
import com.moonshinelink.app.net.AccountManager;
import com.moonshinelink.app.net.LanScanner;
import com.moonshinelink.app.net.MoonShineVpnService;
import com.moonshinelink.app.net.P2pTunnelManager;
import com.moonshinelink.app.net.SavedHostsStore;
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
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int REQ_QR = 2001;
    private static final int REQ_PICK_FILE = 2002;
    private static final int REQ_STREAM = 2003;
    private static final int REQ_VPN_PREPARE = 3003;
    private static final int REQ_VPN_PREPARE_ACCT = 3004;
    private static final String PREFS = DisplayScaleHelper.PREFS;

    // Flagship Theme Palette (Pearl-Mint Glass Light <-> Obsidian-Aurora Dark)
    private boolean darkTheme = false;
    private int cBgTop, cBgMid, cBgBot, cCard, cSubCard, cBorder, cText, cSubText, cAccent, cAccentDark, cAccentSoft, cInput, cNavBg;

    // Streaming & app preferences (synced bidirectionally with StreamActivity!)
    // Quality levels (ALL keep exact phone native aspect ratio for 100% fullscreen!):
    //   0 = 原画 (Native 120Hz), 1 = 高清 (~1080p 60Hz), 2 = 清晰 (~810p 60Hz), 3 = 流畅 (~600p 弱网极速)
    private int qualityLevel = 0;
    private boolean p2pSmartOpt = true;   // Smart WAN anti-lag protection
    private int p2pBitrateMbps = 16;
    private int scaleMode = StreamActivity.SCALE_STRETCH_FILL;
    private int inputMode = StreamActivity.INPUT_MOUSE_DIRECT;
    private boolean preferHevc = true;
    private boolean showHud = true;
    private boolean audioEnabled = true;
    private boolean autoReconnect = true;
    private int currentTab = 0;

    private int phoneNativeW = 2400;
    private int phoneNativeH = 1088;
    private float builtWithDensity = 0f;

    private final List<HostEndpoint> discoveredHosts = new ArrayList<>();
    private final List<HostEndpoint> accountMeshHosts = new ArrayList<>();
    private final Map<String, ImageView> screenWallImageViews = new HashMap<>();
    private final Map<String, TextView> screenWallBadgeViews = new HashMap<>();
    private final Map<String, String> accountPeerHostNameCache = new HashMap<>();
    private boolean screenWallEnabled = true;
    private volatile boolean screenWallPolling = false;
    private final List<String> recentTransferLogs = new ArrayList<>();
    private HostEndpoint activeTransferHost = null;

    // UI references
    private View tabPage0, tabPage1, tabPage2;
    private final LinearLayout[] navItems = new LinearLayout[3];
    private final ImageView[] navIconViews = new ImageView[3];
    private final TextView[] navLabels = new TextView[3];

    private TextView lblQuickQualityTile, lblQuickTouchTile;
    private TextView lblRowQualityVal, lblRowTouchVal, lblRowScaleVal;
    private TogglePillView swP2pSmart, swHevc, swHaptic, swAudio, swHud, swReconnect, swDark;

    private TextView btnAccountPill;
    private LinearLayout screenWallContainer;
    private TextView lblScreenWallStatus;
    private Button btnToggleScreenWall;
    private final Button[] relayRegionBtns = new Button[4];
    private LinearLayout lanListContainer;
    private TextView lanStatusLabel;
    private LinearLayout savedHostsContainer;
    private EditText inputTunnelHost, inputAuthCode;
    private TextView lblVpnCardStatus;
    private Button btnVpnToggle, btnVpnConnectNow;
    private String pendingVpnDevId = "", pendingVpnAuth = "";
    private boolean pendingVpnConnectStream = false;
    private final Handler vpnUiHandler = new Handler(Looper.getMainLooper());
    private final Runnable vpnUiTickRunnable = new Runnable() {
        @Override
        public void run() {
            refreshVpnCardUi();
            pollAccountMeshPeersAsync();
            refreshMobileScreenWallAsync();
            vpnUiHandler.postDelayed(this, 1800);
        }
    };

    private TextView lblTransferTarget;
    private TextView lblTransferStatus;
    private LinearLayout pcSharedFilesPanel;
    private LinearLayout transferLogPanel;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(DisplayScaleHelper.wrapContext(newBase));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (DisplayScaleHelper.sanitizeActivityMetrics(this) || hasDensityDrifted()) {
            buildUi();
            renderSavedHosts();
            renderLanHosts(new ArrayList<>(discoveredHosts));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncPreferencesFromStore();
        if (DisplayScaleHelper.sanitizeActivityMetrics(this) || hasDensityDrifted()) {
            buildUi();
            renderLanHosts(new ArrayList<>(discoveredHosts));
        } else {
            refreshSettingsWidgets();
        }
        renderSavedHosts();
        refreshAccountPillUi();
        refreshVpnCardUi();
        if (AccountManager.isLoggedIn(this) && !MoonShineVpnService.isAccountMode() && !MoonShineVpnService.isStarting()) {
            if (VpnService.prepare(this) == null) {
                MoonShineVpnService.startAccountVpn(this, AccountManager.getNetworkName(this), AccountManager.getNetworkSecret(this), "");
            }
        }
        vpnUiHandler.removeCallbacks(vpnUiTickRunnable);
        vpnUiHandler.post(vpnUiTickRunnable);
    }

    @Override
    protected void onPause() {
        vpnUiHandler.removeCallbacks(vpnUiTickRunnable);
        super.onPause();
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
        renderSavedHosts();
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
        inputMode = sp.getInt("input_mode", StreamActivity.INPUT_MOUSE_DIRECT);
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
        if (mode == StreamActivity.INPUT_CAMERA_SLIDE) return "鼠标指针";
        if (mode == StreamActivity.INPUT_NATIVE_TOUCH) return "原生多点";
        return "屏幕触控";
    }

    private void applyThemePalette() {
        if (darkTheme) {
            cBgTop = 0xFF0A0F18;
            cBgMid = 0xFF0D1420;
            cBgBot = 0xFF090E16;
            cCard = 0xFF141C2B;
            cSubCard = 0xFF101724;
            cBorder = 0xFF223047;
            cText = 0xFFF8FAFC;
            cSubText = 0xFF94A3B8;
            cAccent = 0xFF0EA5E9;
            cAccentDark = 0xFF10B981;
            cAccentSoft = 0xFF12283A;
            cInput = 0xFF0C121E;
            cNavBg = 0xF5121A28;
        } else {
            cBgTop = 0xFFF2F7FC;
            cBgMid = 0xFFF7FAFD;
            cBgBot = 0xFFF1F6FA;
            cCard = 0xFFFFFFFF;
            cSubCard = 0xFFF5F8FB;
            cBorder = 0xFFE2EBF2;
            cText = 0xFF0F172A;
            cSubText = 0xFF64748B;
            cAccent = 0xFF1677FF;
            cAccentDark = 0xFF0958D9;
            cAccentSoft = 0xFFE6F4FF;
            cInput = 0xFFF8FAFC;
            cNavBg = 0xFAFFFFFF;
        }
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

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable pageGrad = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{cBgTop, cBgMid, cBgBot});
        outer.setBackground(pageGrad);

        // Top Clean Minimal Header Bar (Inspired by Reference Image 2)
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(18), dp(12), dp(16), dp(10));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_brand_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        topBar.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(11), 0, 0, 0);
        TextView title = new TextView(this);
        title.setText("月光闪连");
        title.setTextColor(cText);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19.5f);
        title.setTypeface(null, Typeface.BOLD);
        TextView sub = new TextView(this);
        sub.setText("满屏适配 " + phoneNativeW + "×" + phoneNativeH);
        sub.setTextColor(cSubText);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        titleCol.addView(title);
        titleCol.addView(sub);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Top-right Account Login Pill + minimalist vector Scan button
        btnAccountPill = new TextView(this);
        btnAccountPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btnAccountPill.setTypeface(null, Typeface.BOLD);
        btnAccountPill.setPadding(dp(10), dp(6), dp(10), dp(6));
        btnAccountPill.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            showAccountDialog();
        });
        LinearLayout.LayoutParams acLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        acLp.rightMargin = dp(6);
        topBar.addView(btnAccountPill, acLp);
        refreshAccountPillUi();

        ImageView btnTopScan = new ImageView(this);
        btnTopScan.setImageDrawable(StreamIcons.create(StreamIcons.SCAN, cText, dp(22)));
        btnTopScan.setPadding(dp(8), dp(8), dp(8), dp(8));
        btnTopScan.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            startActivityForResult(new Intent(this, QrScanActivity.class), REQ_QR);
        });
        topBar.addView(btnTopScan, new LinearLayout.LayoutParams(dp(38), dp(38)));
        outer.addView(topBar);

        // Middle Content Frame (3 Tabs)
        FrameLayout contentFrame = new FrameLayout(this);
        tabPage0 = buildDevicesTab();
        tabPage1 = buildTransferTab();
        tabPage2 = buildSettingsTab();
        contentFrame.addView(tabPage0);
        contentFrame.addView(tabPage1);
        contentFrame.addView(tabPage2);
        outer.addView(contentFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Clean Flat Minimalist Bottom Navigation Bar (Reference Image 2 aesthetic with crisp vector icons!)
        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setBackgroundColor(cNavBg);

        View navTopLine = new View(this);
        navTopLine.setBackgroundColor(cBorder);
        bottomWrap.addView(navTopLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(0.7f)));

        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setPadding(dp(10), dp(7), dp(10), dp(8));

        final int[] navIconKinds = { StreamIcons.DESKTOP, StreamIcons.FILE_XFER, StreamIcons.SETTINGS };
        final String[] labels = { "设备", "传输", "我的设置" };
        for (int i = 0; i < 3; i++) {
            final int tabIdx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(4), dp(3), dp(4), dp(3));
            item.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                switchTab(tabIdx);
            });

            ImageView iv = new ImageView(this);
            iv.setImageDrawable(StreamIcons.create(navIconKinds[i], cSubText, dp(22)));

            TextView lb = new TextView(this);
            lb.setText(labels[i]);
            lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            lb.setGravity(Gravity.CENTER);
            lb.setPadding(0, dp(3), 0, 0);

            item.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));
            item.addView(lb);
            navItems[i] = item;
            navIconViews[i] = iv;
            navLabels[i] = lb;
            bottomBar.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        bottomWrap.addView(bottomBar);
        outer.addView(bottomWrap);

        setContentView(outer);
        DisplayScaleHelper.applyEdgeToEdge(this, darkTheme, outer, topBar, bottomWrap);
        switchTab(currentTab);
    }

    private void toggleTheme() {
        darkTheme = !darkTheme;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("dark_theme", darkTheme).apply();
        applyThemePalette();
        buildUi();
        renderSavedHosts();
        renderLanHosts(new ArrayList<>(discoveredHosts));
    }

    private void switchTab(int idx) {
        currentTab = idx;
        tabPage0.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        tabPage1.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        tabPage2.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        final int[] navIconKinds = { StreamIcons.DESKTOP, StreamIcons.FILE_XFER, StreamIcons.SETTINGS };
        for (int i = 0; i < 3; i++) {
            boolean active = (i == idx);
            int col = active ? cAccent : cSubText;
            if (navIconViews[i] != null) {
                navIconViews[i].setImageDrawable(StreamIcons.create(navIconKinds[i], col, dp(22)));
            }
            if (navLabels[i] != null) {
                navLabels[i].setTextColor(col);
                navLabels[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
        if (idx == 1) refreshTransferPcFiles();
    }

    // ==================== TAB 0: 设备与远控 ====================

    private View buildDevicesTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(16));

        // Clean Top 2-Column Quick Connect Tiles (Reference Image 2 crisp side-by-side white cards!)
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout tileScan = makeFeatureTile(StreamIcons.SCAN, 0xFF1677FF, "扫码连接", "扫电脑二维码 >",
                v -> startActivityForResult(new Intent(this, QrScanActivity.class), REQ_QR));
        LinearLayout tileLink = makeFeatureTile(StreamIcons.LINK, 0xFF0D9488, "口令接入", "粘贴连接链接 >",
                v -> showQuickLinkConnectDialog());
        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        q2.leftMargin = dp(10);
        quickRow.addView(tileScan, q1);
        quickRow.addView(tileLink, q2);
        root.addView(quickRow);

        // Live Screen Wall Card (📺 实时屏幕墙 — 直接在首页实时预览在线电脑桌面，点击即进 120Hz 全屏远控)
        LinearLayout wallCard = makeCard();
        LinearLayout wallTop = new LinearLayout(this);
        wallTop.setOrientation(LinearLayout.HORIZONTAL);
        wallTop.setGravity(Gravity.CENTER_VERTICAL);
        wallTop.addView(makeSectionTitle("📺 实时屏幕墙"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnToggleScreenWall = new Button(this);
        btnToggleScreenWall.setText(screenWallEnabled ? "暂停预览" : "开启预览");
        btnToggleScreenWall.setAllCaps(false);
        btnToggleScreenWall.setTextColor(cAccent);
        btnToggleScreenWall.setTypeface(null, Typeface.BOLD);
        btnToggleScreenWall.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btnToggleScreenWall.setBackground(roundedBg(cAccentSoft, 10));
        btnToggleScreenWall.setPadding(dp(10), dp(4), dp(10), dp(4));
        btnToggleScreenWall.setMinHeight(0); btnToggleScreenWall.setMinimumHeight(0);
        btnToggleScreenWall.setOnClickListener(v -> {
            screenWallEnabled = !screenWallEnabled;
            btnToggleScreenWall.setText(screenWallEnabled ? "暂停预览" : "开启预览");
            if (screenWallEnabled) refreshMobileScreenWallAsync();
        });
        wallTop.addView(btnToggleScreenWall);
        wallCard.addView(wallTop);

        lblScreenWallStatus = makeHint("登录后同账号电脑或同 Wi-Fi 电脑将在此实时显示桌面画面，点击即 120Hz 远控");
        wallCard.addView(lblScreenWallStatus);
        screenWallContainer = new LinearLayout(this);
        screenWallContainer.setOrientation(LinearLayout.VERTICAL);
        wallCard.addView(screenWallContainer, topLp(6));
        root.addView(wallCard, cardLp());

        // LAN Online PCs Card
        LinearLayout lanCard = makeCard();
        LinearLayout lanTop = new LinearLayout(this);
        lanTop.setOrientation(LinearLayout.HORIZONTAL);
        lanTop.setGravity(Gravity.CENTER_VERTICAL);
        lanTop.addView(makeSectionTitle("局域网设备"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnRefresh = new Button(this);
        btnRefresh.setText("刷新");
        btnRefresh.setAllCaps(false);
        btnRefresh.setTextColor(cAccent);
        btnRefresh.setTypeface(null, Typeface.BOLD);
        btnRefresh.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btnRefresh.setBackground(roundedBg(cAccentSoft, 10));
        btnRefresh.setPadding(dp(12), dp(5), dp(12), dp(5));
        btnRefresh.setMinHeight(0); btnRefresh.setMinimumHeight(0);
        btnRefresh.setOnClickListener(v -> scanLanHosts());
        lanTop.addView(btnRefresh);
        lanCard.addView(lanTop);

        lanStatusLabel = makeHint("正在搜索同一 Wi-Fi 下的电脑...");
        lanCard.addView(lanStatusLabel);
        lanListContainer = new LinearLayout(this);
        lanListContainer.setOrientation(LinearLayout.VERTICAL);
        lanCard.addView(lanListContainer);
        root.addView(lanCard, cardLp());

        // Saved & Recent Hosts Card
        LinearLayout savedCard = makeCard();
        savedCard.addView(makeSectionTitle("常用电脑"));
        savedHostsContainer = new LinearLayout(this);
        savedHostsContainer.setOrientation(LinearLayout.VERTICAL);
        savedCard.addView(savedHostsContainer, topLp(6));
        root.addView(savedCard, cardLp());

        // Built-in Virtual NIC VPN Card (Account Mesh /16 OR Guest 9-digit /24 + Shanghai/Nanjing/Beijing Relays!)
        LinearLayout tunnelCard = makeCard();
        tunnelCard.addView(makeSectionTitle("🛡 异地虚拟局域网 VPN · 沪宁京低延迟"));
        tunnelCard.addView(makeHint("支持同账号自动发现免密直连（全 120Hz），或输入 9 位识别码接入"));

        // Domestic Relay Region Selector (上海 6ms / 南京 12ms / 北京 37ms)
        LinearLayout regRow = new LinearLayout(this);
        regRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] regTags = { "auto", "shanghai", "nanjing", "beijing" };
        final String[] regTitles = { "自动优选", "上海 6ms", "南京 12ms", "北京 37ms" };
        for (int ri = 0; ri < 4; ri++) {
            final String rTag = regTags[ri];
            Button rb = new Button(this);
            rb.setText(regTitles[ri]);
            rb.setAllCaps(false);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            rb.setPadding(dp(4), dp(6), dp(4), dp(6));
            rb.setMinHeight(0); rb.setMinimumHeight(0);
            rb.setMinWidth(0); rb.setMinimumWidth(0);
            rb.setOnClickListener(v -> {
                AccountManager.setRelayRegion(this, rTag);
                refreshRelayRegionButtons();
                Toast.makeText(this, "已切换中继优选策略：" + rb.getText(), Toast.LENGTH_SHORT).show();
                if (MoonShineVpnService.isAccountMode() && AccountManager.isLoggedIn(this)) {
                    MoonShineVpnService.startAccountVpn(this, AccountManager.getNetworkName(this), AccountManager.getNetworkSecret(this), "");
                } else if (MoonShineVpnService.isRunning() && MoonShineVpnService.getActiveDeviceId().length() == 9) {
                    MoonShineVpnService.startVpn(this, MoonShineVpnService.getActiveDeviceId(), "");
                }
            });
            relayRegionBtns[ri] = rb;
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (ri > 0) rlp.leftMargin = dp(5);
            regRow.addView(rb, rlp);
        }
        tunnelCard.addView(regRow, topLp(8));
        refreshRelayRegionButtons();

        lblVpnCardStatus = new TextView(this);
        lblVpnCardStatus.setText("未连接 · 点击开启即可将手机接入电脑虚拟局域网");
        lblVpnCardStatus.setTextColor(cAccentDark);
        lblVpnCardStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lblVpnCardStatus.setBackground(roundedBg(cAccentSoft, 10));
        lblVpnCardStatus.setPadding(dp(11), dp(8), dp(11), dp(8));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(8);
        tunnelCard.addView(lblVpnCardStatus, stLp);

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        inputTunnelHost = makeEditText("输入电脑 9 位设备码（如 759 575 629）", InputType.TYPE_CLASS_TEXT);
        inputTunnelHost.setText(sp.getString("last_tunnel_host", ""));

        inputAuthCode = makeEditText("访问密码", InputType.TYPE_CLASS_TEXT);
        inputAuthCode.setText(sp.getString("last_auth_code", ""));

        tunnelCard.addView(inputTunnelHost, fieldLp());
        tunnelCard.addView(inputAuthCode, fieldLp());

        LinearLayout vpnBtnRow = new LinearLayout(this);
        vpnBtnRow.setOrientation(LinearLayout.HORIZONTAL);

        btnVpnToggle = new Button(this);
        btnVpnToggle.setText("开启 VPN 组网");
        btnVpnToggle.setAllCaps(false);
        btnVpnToggle.setTextColor(cAccent);
        btnVpnToggle.setTypeface(null, Typeface.BOLD);
        btnVpnToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        GradientDrawable toggleBg = roundedBg(cAccentSoft, 12);
        toggleBg.setStroke(dp(1), cAccent);
        btnVpnToggle.setBackground(toggleBg);
        btnVpnToggle.setPadding(dp(12), dp(11), dp(12), dp(11));
        btnVpnToggle.setOnClickListener(v -> toggleVpnFromCard());

        btnVpnConnectNow = new Button(this);
        btnVpnConnectNow.setText("立即异地连接");
        btnVpnConnectNow.setAllCaps(false);
        btnVpnConnectNow.setTextColor(Color.WHITE);
        btnVpnConnectNow.setTypeface(null, Typeface.BOLD);
        btnVpnConnectNow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btnVpnConnectNow.setBackground(makePrimaryGradient(12));
        btnVpnConnectNow.setPadding(dp(12), dp(11), dp(12), dp(11));
        btnVpnConnectNow.setOnClickListener(v -> connectByPenetrationHost());

        LinearLayout.LayoutParams vb1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams vb2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f);
        vb2.leftMargin = dp(10);
        vpnBtnRow.addView(btnVpnToggle, vb1);
        vpnBtnRow.addView(btnVpnConnectNow, vb2);

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(12);
        tunnelCard.addView(vpnBtnRow, rowLp);
        root.addView(tunnelCard, cardLp());
        refreshVpnCardUi();

        scroll.addView(root);
        return scroll;
    }

    private LinearLayout makeFeatureTile(int iconKind, int badgeColor, String title, String sub, View.OnClickListener click) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = roundedBg(cCard, 16);
        bg.setStroke(dp(0.8f), cBorder);
        tile.setBackground(bg);
        tile.setElevation(darkTheme ? dp(2) : dp(3));
        tile.setPadding(dp(14), dp(14), dp(14), dp(13));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout iconCircle = new FrameLayout(this);
        iconCircle.setBackground(roundedBg(badgeColor, 14));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, Color.WHITE, dp(16)));
        iconCircle.addView(iv, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        head.addView(iconCircle, new LinearLayout.LayoutParams(dp(28), dp(28)));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.8f);
        t.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.leftMargin = dp(9);
        head.addView(t, tLp);
        tile.addView(head);

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(cSubText);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        s.setPadding(0, dp(8), 0, 0);
        tile.addView(s);

        tile.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        });
        return tile;
    }

    private TextView makeHeroPill(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFECFEFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTypeface(null, Typeface.BOLD);
        GradientDrawable bg = roundedBg(0x2AFFFFFF, 10);
        bg.setStroke(dp(0.8f), 0x44FFFFFF);
        tv.setBackground(bg);
        tv.setPadding(dp(9), dp(3.5f), dp(9), dp(3.5f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void showQuickLinkConnectDialog() {
        EditText et = new EditText(this);
        et.setHint("粘贴 moonshine://connect?... 链接");
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this)
                .setTitle("通过连接口令秒连")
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

    private void renderSavedHosts() {
        if (savedHostsContainer == null) return;
        savedHostsContainer.removeAllViews();
        List<HostEndpoint> saved = SavedHostsStore.loadAll(this);
        if (saved.isEmpty()) {
            savedHostsContainer.addView(makeHint("暂无历史电脑记录，扫码或连接任意电脑后将自动保存于此"));
            return;
        }
        for (HostEndpoint ep : saved) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable rBg = roundedBg(cSubCard, 15);
            rBg.setStroke(dp(1), cBorder);
            row.setBackground(rBg);
            row.setPadding(dp(11), dp(11), dp(9), dp(11));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = dp(9);

            // Sleek circular device avatar
            TextView avatar = new TextView(this);
            avatar.setText(ep.pinned ? "📌" : "💻");
            avatar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            avatar.setGravity(Gravity.CENTER);
            avatar.setBackground(roundedBg(cAccentSoft, 19));
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            avLp.rightMargin = dp(10);
            row.addView(avatar, avLp);

            LinearLayout infoCol = new LinearLayout(this);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            TextView nameTv = new TextView(this);
            nameTv.setText(ep.hostName);
            nameTv.setTextColor(cText);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            nameTv.setTypeface(null, Typeface.BOLD);

            StringBuilder meta = new StringBuilder();
            if (ep.deviceId != null && ep.deviceId.length() == 9) meta.append(ep.displayCode());
            if (ep.lanIp != null && !ep.lanIp.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append("LAN ").append(ep.lanIp);
            }
            if (ep.p2pEnabled && ep.deviceId != null && ep.deviceId.length() == 9) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append("VPN 10.144.88.1");
            }
            if (ep.macAddress != null && !ep.macAddress.isEmpty()) meta.append(" · WoL");
            TextView metaTv = new TextView(this);
            metaTv.setText(meta.length() > 0 ? meta.toString() : "异地 VPN 主机");
            metaTv.setTextColor(cSubText);
            metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            infoCol.addView(nameTv);
            infoCol.addView(metaTv);

            Button btnWol = new Button(this);
            btnWol.setText("⚡");
            btnWol.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            btnWol.setTextColor(ep.macAddress != null && !ep.macAddress.isEmpty() ? 0xFFD97706 : cSubText);
            btnWol.setBackground(roundedBg(cAccentSoft, 10));
            btnWol.setPadding(dp(9), dp(7), dp(9), dp(7));
            btnWol.setMinWidth(0); btnWol.setMinimumWidth(0);
            btnWol.setMinHeight(0); btnWol.setMinimumHeight(0);
            btnWol.setOnClickListener(v -> triggerWakeOnLan(ep));

            Button btnConnect = new Button(this);
            btnConnect.setText("连接");
            btnConnect.setAllCaps(false);
            btnConnect.setTextColor(Color.WHITE);
            btnConnect.setTypeface(null, Typeface.BOLD);
            btnConnect.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            btnConnect.setBackground(makePrimaryGradient(10));
            btnConnect.setPadding(dp(13), dp(7), dp(13), dp(7));
            btnConnect.setMinWidth(0); btnConnect.setMinimumWidth(0);
            btnConnect.setMinHeight(0); btnConnect.setMinimumHeight(0);
            btnConnect.setOnClickListener(v -> {
                activeTransferHost = ep;
                launchStream(ep);
            });

            Button btnMore = new Button(this);
            btnMore.setText("⋯");
            btnMore.setTextColor(cSubText);
            btnMore.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            btnMore.setBackgroundColor(Color.TRANSPARENT);
            btnMore.setPadding(dp(6), dp(6), dp(6), dp(6));
            btnMore.setMinWidth(0); btnMore.setMinimumWidth(0);
            btnMore.setMinHeight(0); btnMore.setMinimumHeight(0);
            btnMore.setOnClickListener(v -> showSavedHostMenu(ep));

            LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wLp.rightMargin = dp(6);
            row.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(btnWol, wLp);
            row.addView(btnConnect);
            row.addView(btnMore);
            savedHostsContainer.addView(row, rLp);
        }
    }

    private void triggerWakeOnLan(HostEndpoint ep) {
        if (ep.macAddress == null || ep.macAddress.trim().isEmpty()) {
            showEditHostDialog(ep, "请先填入电脑网卡 MAC 地址以启用远程开机");
            return;
        }
        new Thread(() -> {
            try {
                WolSender.sendMagicPacket(ep.macAddress);
                runOnUiThread(() -> Toast.makeText(this, "⚡ 已向 " + ep.hostName + " (" + ep.macAddress + ") 发送局域网唤醒包！", Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "唤醒失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void showSavedHostMenu(HostEndpoint ep) {
        String[] actions = {
                ep.pinned ? "取消置顶" : "📌 置顶常用",
                "⚡ 发送 Wake-on-LAN 远程开机",
                "✏ 编辑备注名称 / 网卡 MAC",
                "📁 进入该电脑文件传输",
                "🔑 重新输入访问密码并连接",
                "🗑 删除此历史记录"
        };
        new AlertDialog.Builder(this)
                .setTitle(ep.hostName)
                .setItems(actions, (d, which) -> {
                    switch (which) {
                        case 0: SavedHostsStore.togglePin(this, ep.stableKey()); renderSavedHosts(); break;
                        case 1: triggerWakeOnLan(ep); break;
                        case 2: showEditHostDialog(ep, null); break;
                        case 3: activeTransferHost = ep; switchTab(1); break;
                        case 4: promptLanAuthAndConnect(ep); break;
                        case 5: SavedHostsStore.remove(this, ep.stableKey()); renderSavedHosts(); break;
                    }
                })
                .show();
    }

    private void showEditHostDialog(HostEndpoint ep, String extraTip) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(6));
        if (extraTip != null) {
            TextView tip = new TextView(this);
            tip.setText(extraTip);
            tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tip.setPadding(0, 0, 0, dp(8));
            box.addView(tip);
        }
        EditText etName = new EditText(this);
        etName.setHint("电脑备注名称");
        etName.setText(ep.hostName);
        EditText etMac = new EditText(this);
        etMac.setHint("网卡 MAC（例如 AA:BB:CC:DD:EE:FF）");
        etMac.setText(ep.macAddress);
        box.addView(etName);
        box.addView(etMac);
        new AlertDialog.Builder(this)
                .setTitle("编辑设备信息")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    SavedHostsStore.updateMacAndName(this, ep.stableKey(),
                            etName.getText().toString(), etMac.getText().toString());
                    renderSavedHosts();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ==================== TAB 1: 双向文件传输 ====================

    private View buildTransferTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(14));

        LinearLayout topCard = makeCard();
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.addView(makeSectionTitle("⇅ 手机 ↔ 电脑 极速文件传输"),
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

        lblTransferTarget = makeHint("当前目标电脑：请先扫描局域网在线电脑");
        topCard.addView(lblTransferTarget);
        lblTransferStatus = makeHint("下载的文件直接保存至系统「下载/MoonShineLink」，文件管理立即可见");
        topCard.addView(lblTransferStatus);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(10);

        Button btnSend = new Button(this);
        btnSend.setText("📤 选择文件发给电脑");
        btnSend.setAllCaps(false);
        btnSend.setTextColor(Color.WHITE);
        btnSend.setTypeface(null, Typeface.BOLD);
        btnSend.setBackground(makePrimaryGradient(12));
        btnSend.setPadding(dp(10), dp(11), dp(10), dp(11));
        btnSend.setOnClickListener(v -> pickFileToUpload());

        Button btnRef = new Button(this);
        btnRef.setText("↻ 刷新电脑共享");
        btnRef.setAllCaps(false);
        btnRef.setTextColor(cAccent);
        btnRef.setTypeface(null, Typeface.BOLD);
        btnRef.setBackground(roundedBg(cAccentSoft, 12));
        btnRef.setPadding(dp(10), dp(11), dp(10), dp(11));
        btnRef.setOnClickListener(v -> refreshTransferPcFiles());

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b2.leftMargin = dp(8);
        btnRow.addView(btnSend, b1);
        btnRow.addView(btnRef, b2);
        topCard.addView(btnRow, brLp);
        root.addView(topCard);

        LinearLayout listCard = makeCard();
        listCard.addView(makeSectionTitle("📥 电脑端共享的文件列表"));
        listCard.addView(makeHint("将任意文件拖入电脑端「传输」页即可显示在此处一键下载"));
        pcSharedFilesPanel = new LinearLayout(this);
        pcSharedFilesPanel.setOrientation(LinearLayout.VERTICAL);
        listCard.addView(pcSharedFilesPanel);
        root.addView(listCard, cardLp());

        LinearLayout logCard = makeCard();
        logCard.addView(makeSectionTitle("🧾 本次传输记录"));
        transferLogPanel = new LinearLayout(this);
        transferLogPanel.setOrientation(LinearLayout.VERTICAL);
        logCard.addView(transferLogPanel);
        renderTransferLogs();
        root.addView(logCard, cardLp());

        scroll.addView(root);
        return scroll;
    }

    private void showTransferTargetPicker() {
        List<HostEndpoint> candidates = new ArrayList<>();
        for (HostEndpoint h : discoveredHosts) {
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
            Toast.makeText(this, "暂无可用目标电脑，请先扫描局域网或扫码连接", Toast.LENGTH_SHORT).show();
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
            transferLogPanel.addView(makeHint("暂无本次会话的上传或下载记录"));
            return;
        }
        for (String line : recentTransferLogs) {
            TextView tv = new TextView(this);
            tv.setText(line);
            tv.setTextColor(cText);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tv.setPadding(0, dp(4), 0, dp(4));
            transferLogPanel.addView(tv);
        }
    }

    private void pickFileToUpload() {
        HostEndpoint target = resolveActiveTransferHost();
        if (target == null || target.preferredFileTransferHost().isEmpty()) {
            Toast.makeText(this, "请先在「设备远控」页扫描电脑或填写内网穿透地址", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_PICK_FILE);
    }

    private HostEndpoint resolveActiveTransferHost() {
        if (activeTransferHost != null && !activeTransferHost.preferredFileTransferHost().isEmpty()) {
            return activeTransferHost;
        }
        if (!discoveredHosts.isEmpty()) {
            activeTransferHost = discoveredHosts.get(0);
            return activeTransferHost;
        }
        for (HostEndpoint s : SavedHostsStore.loadAll(this)) {
            if (!s.preferredFileTransferHost().isEmpty()) {
                activeTransferHost = s;
                return s;
            }
        }
        return null;
    }

    private void uploadUriToPc(Uri uri) {
        HostEndpoint target = resolveActiveTransferHost();
        if (target == null) return;
        String targetHost = target.preferredFileTransferHost();
        String fileName = queryFileName(uri);
        lblTransferStatus.setText("正在上传 " + fileName + " 到 " + target.hostName + " ...");

        new Thread(() -> {
            try {
                String auth = target.auth != null && !target.auth.isEmpty()
                        ? target.auth
                        : getSharedPreferences(PREFS, MODE_PRIVATE).getString("auth_" + target.deviceId, "");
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

                long total = 0;
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = conn.getOutputStream()) {
                    if (in == null) throw new Exception("无法读取所选文件");
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                        total += n;
                    }
                }

                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) throw new Exception("电脑返回 HTTP " + code);
                final long sentBytes = total;
                runOnUiThread(() -> {
                    String summary = "📤 上传完成：" + fileName + " (" + Math.max(1, sentBytes / 1024) + " KB)";
                    lblTransferStatus.setText("✅ " + summary + " 已保存到电脑接收文件夹");
                    appendTransferLog(summary);
                    Toast.makeText(this, "已发送 " + fileName + " 到电脑！", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    lblTransferStatus.setText("❌ 发送失败：" + e.getMessage());
                    Toast.makeText(this, "发送失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }

    private void refreshTransferPcFiles() {
        HostEndpoint target = resolveActiveTransferHost();
        if (target == null || target.preferredFileTransferHost().isEmpty()) {
            lblTransferTarget.setText("当前目标电脑：未连接（请先在「设备远控」页扫描或填写穿透地址）");
            pcSharedFilesPanel.removeAllViews();
            return;
        }
        final String targetHost = target.preferredFileTransferHost();
        lblTransferTarget.setText("当前目标电脑：" + target.hostName + " (" + targetHost + ")");

        new Thread(() -> {
            try {
                String auth = target.auth != null && !target.auth.isEmpty()
                        ? target.auth
                        : getSharedPreferences(PREFS, MODE_PRIVATE).getString("auth_" + target.deviceId, "");
                String urlStr = "http://" + GameStreamHttp.formatUrlHost(targetHost) + ":" + target.coordPort
                        + "/api/v1/files/list?auth=" + URLEncoder.encode(auth, "UTF-8");
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(6000);
                if (conn.getResponseCode() != 200) throw new Exception("HTTP " + conn.getResponseCode());
                String json = readAllString(conn.getInputStream());
                JSONObject obj = new JSONObject(json);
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
            pcSharedFilesPanel.addView(makeHint("电脑端暂无共享文件。可将文件拖入电脑「传输」页后点击刷新。"));
            return;
        }
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.optJSONObject(i);
            if (f == null) continue;
            final String id = f.optString("id", "");
            final String name = f.optString("name", "file");
            final String sizeText = f.optString("sizeText", "");

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable rBg = roundedBg(cSubCard, 12);
            rBg.setStroke(dp(1), cBorder);
            row.setBackground(rBg);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = dp(8);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView nTv = new TextView(this);
            nTv.setText("📄 " + name);
            nTv.setTextColor(cText);
            nTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            nTv.setTypeface(null, Typeface.BOLD);
            TextView sTv = new TextView(this);
            sTv.setText(sizeText + " · " + f.optString("timestamp", ""));
            sTv.setTextColor(cSubText);
            sTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            info.addView(nTv);
            info.addView(sTv);

            Button btnDl = new Button(this);
            btnDl.setText("下载");
            btnDl.setAllCaps(false);
            btnDl.setTextColor(Color.WHITE);
            btnDl.setTypeface(null, Typeface.BOLD);
            btnDl.setBackground(makePrimaryGradient(9));
            btnDl.setPadding(dp(14), dp(6), dp(14), dp(6));
            btnDl.setMinHeight(0); btnDl.setMinimumHeight(0);
            btnDl.setOnClickListener(v -> downloadFileFromPc(target, auth, id, name));

            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(btnDl);
            pcSharedFilesPanel.addView(row, rLp);
        }
    }

    private void downloadFileFromPc(HostEndpoint target, String auth, String id, String name) {
        lblTransferStatus.setText("正在下载 " + name + " ...");
        new Thread(() -> {
            try {
                String urlStr = "http://" + GameStreamHttp.formatUrlHost(target.preferredFileTransferHost()) + ":" + target.coordPort
                        + "/api/v1/files/download/" + id + "?auth=" + URLEncoder.encode(auth, "UTF-8");
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(120000);
                if (conn.getResponseCode() != 200) throw new Exception("HTTP " + conn.getResponseCode());

                String savedHint;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentResolver resolver = getContentResolver();
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MoonShineLink");
                    values.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (itemUri == null) throw new Exception("无法创建系统下载文件");
                    try (InputStream in = conn.getInputStream(); OutputStream out = resolver.openOutputStream(itemUri)) {
                        if (out == null) throw new Exception("无法写入输出流");
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    }
                    values.clear();
                    values.put(MediaStore.Downloads.IS_PENDING, 0);
                    resolver.update(itemUri, values, null, null);
                    savedHint = "手机系统「下载/MoonShineLink/" + name + "」";
                } else {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "MoonShineLink");
                    if (!dir.exists()) dir.mkdirs();
                    File outFile = new File(dir, name);
                    try (InputStream in = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(outFile)) {
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
                    }
                    savedHint = outFile.getAbsolutePath();
                }

                final String finalPath = savedHint;
                runOnUiThread(() -> {
                    lblTransferStatus.setText("✅ 已保存到 " + finalPath);
                    appendTransferLog("📥 下载完成：" + name);
                    Toast.makeText(this, "下载完成：" + name, Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> lblTransferStatus.setText("❌ 下载失败：" + e.getMessage()));
            }
        }).start();
    }

    // ==================== TAB 2: 极简设置中心（参考清爽列表卡片设计） ====================

    private View buildSettingsTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(20));

        // 1. Clean Top Highlight Banner (auto full-screen virtual display adaptation)
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(new HeroAuroraDrawable(dp(16), darkTheme));
        banner.setElevation(dp(4));
        banner.setPadding(dp(16), dp(14), dp(16), dp(14));

        LinearLayout bCol = new LinearLayout(this);
        bCol.setOrientation(LinearLayout.VERTICAL);
        TextView bTitle = new TextView(this);
        bTitle.setText("满屏虚拟屏自适应");
        bTitle.setTextColor(Color.WHITE);
        bTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        bTitle.setTypeface(null, Typeface.BOLD);
        TextView bSub = new TextView(this);
        bSub.setText("已识别本机 " + phoneNativeW + "×" + phoneNativeH + " · 连接后自动匹配全屏");
        bSub.setTextColor(0xFFE0F2FE);
        bSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        bSub.setPadding(0, dp(3), 0, 0);
        bCol.addView(bTitle);
        bCol.addView(bSub);
        banner.addView(bCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(banner);

        // 2. Two Crisp Side-by-Side Quick Cards (画质档位 & 触控方式 — Image 2 aesthetic!)
        LinearLayout twoRow = new LinearLayout(this);
        twoRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tLp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams tLp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp2.leftMargin = dp(10);

        lblQuickQualityTile = new TextView(this);
        lblQuickTouchTile = new TextView(this);
        twoRow.addView(makeQuickValueTile(StreamIcons.QUALITY, 0xFF0284C7, "当前画质", lblQuickQualityTile, v -> showQualityPickerDialog()), tLp1);
        twoRow.addView(makeQuickValueTile(StreamIcons.TOUCH, 0xFF0D9488, "触控方式", lblQuickTouchTile, v -> showTouchModePickerDialog()), tLp2);
        root.addView(twoRow, cardLp());

        // 3. Single Unified Clean White List Card (exact visual cleanliness of Image 2!)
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
        listCard.addView(makeCleanSwitchListRow(StreamIcons.BOOST, "弱网低延迟保护", swP2pSmart, () -> {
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
        listCard.addView(makeCleanSwitchListRow(StreamIcons.NETWORK, "状态监控", swHud, () -> {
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

        scroll.addView(root);
        return scroll;
    }

    private LinearLayout makeQuickValueTile(int iconKind, int badgeColor, String label, TextView valTv, View.OnClickListener click) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = roundedBg(cCard, 16);
        bg.setStroke(dp(0.8f), cBorder);
        tile.setBackground(bg);
        tile.setElevation(darkTheme ? dp(2) : dp(3));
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

        valTv.setTextColor(cText);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        valTv.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.leftMargin = dp(9);
        head.addView(valTv, vLp);
        tile.addView(head);

        TextView sub = new TextView(this);
        sub.setText(label + " · 点击切换 >");
        sub.setTextColor(cSubText);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        sub.setPadding(0, dp(7), 0, 0);
        tile.addView(sub);

        tile.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        });
        return tile;
    }

    private LinearLayout makeCleanNavListRow(int iconKind, String title, TextView rightValTv, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(15), 0, dp(15));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, cText, dp(20)));
        row.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(13);
        row.addView(t, tLp);

        if (rightValTv != null) {
            rightValTv.setTextColor(cSubText);
            rightValTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            vLp.rightMargin = dp(4);
            row.addView(rightValTv, vLp);
        }

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON, cSubText, dp(15)));
        row.addView(chev, new LinearLayout.LayoutParams(dp(15), dp(15)));

        row.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        });
        return row;
    }

    private LinearLayout makeCleanSwitchListRow(int iconKind, String title, TogglePillView sw, Runnable onToggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, cText, dp(20)));
        row.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(13);
        row.addView(t, tLp);

        row.addView(sw);
        View.OnClickListener click = v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            onToggle.run();
        };
        row.setOnClickListener(click);
        sw.setOnClickListener(click);
        return row;
    }

    private View makeListDivider() {
        View d = new View(this);
        d.setBackgroundColor(cBorder);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(0.65f));
        lp.leftMargin = dp(33);
        d.setLayoutParams(lp);
        return d;
    }

    private void showQualityPickerDialog() {
        String[] items = {
                "原画（满屏原生高刷，局域网推荐）",
                "高清（满屏 1080P 清晰流畅）",
                "清晰（满屏均衡省流）",
                "流畅（弱网极速低延迟）"
        };
        new AlertDialog.Builder(this)
                .setTitle("选择默认画质（均保持全屏显示）")
                .setSingleChoiceItems(items, qualityLevel, (d, which) -> {
                    qualityLevel = which;
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("quality_level", which).apply();
                    refreshSettingsWidgets();
                    d.dismiss();
                })
                .show();
    }

    private void showTouchModePickerDialog() {
        String[] items = {
                "屏幕触控（指哪点哪）",
                "鼠标指针（滑动移指针 / 3D 视角）",
                "原生多点（Windows 触屏手势）"
        };
        new AlertDialog.Builder(this)
                .setTitle("选择默认触控方式")
                .setSingleChoiceItems(items, inputMode, (d, which) -> {
                    inputMode = which;
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("input_mode", which).apply();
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
        for (int i = 0; i < factors.length; i++) {
            if (Math.abs(cur - factors[i]) < 0.04f) checked = i;
        }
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
        String qName = qualityLevelName(qualityLevel);
        String tName = getInputModeShortName(inputMode);
        if (lblQuickQualityTile != null) lblQuickQualityTile.setText(qName);
        if (lblQuickTouchTile != null) lblQuickTouchTile.setText(tName);
        if (lblRowQualityVal != null) lblRowQualityVal.setText(qName);
        if (lblRowTouchVal != null) lblRowTouchVal.setText(tName);
        if (lblRowScaleVal != null) {
            lblRowScaleVal.setText(Math.round(DisplayScaleHelper.loadUserUiScale(this) * 100) + "%");
        }
        if (swP2pSmart != null) { swP2pSmart.setDarkMode(darkTheme); swP2pSmart.setChecked(p2pSmartOpt); }
        if (swHevc != null) { swHevc.setDarkMode(darkTheme); swHevc.setChecked(preferHevc); }
        if (swHaptic != null) { swHaptic.setDarkMode(darkTheme); swHaptic.setChecked(DisplayScaleHelper.isHapticEnabled(this)); }
        if (swAudio != null) { swAudio.setDarkMode(darkTheme); swAudio.setChecked(audioEnabled); }
        if (swHud != null) { swHud.setDarkMode(darkTheme); swHud.setChecked(showHud); }
        if (swReconnect != null) { swReconnect.setDarkMode(darkTheme); swReconnect.setChecked(autoReconnect); }
        if (swDark != null) { swDark.setDarkMode(darkTheme); swDark.setChecked(darkTheme); }
    }

    // ==================== LAN SCAN & STREAM LAUNCH ====================

    private void scanLanHosts() {
        lanStatusLabel.setText("正在广播扫描局域网主机...");
        lanListContainer.removeAllViews();
        new Thread(() -> {
            List<HostEndpoint> hosts = LanScanner.scan(1000);
            runOnUiThread(() -> renderLanHosts(hosts));
        }, "MoonShine-LanScan").start();
    }

    private void renderLanHosts(List<HostEndpoint> hosts) {
        discoveredHosts.clear();
        discoveredHosts.addAll(hosts);
        if (!hosts.isEmpty() && activeTransferHost == null) {
            activeTransferHost = hosts.get(0);
        }

        lanListContainer.removeAllViews();
        if (hosts.isEmpty()) {
            lanStatusLabel.setText("暂未发现局域网在线电脑，请确认电脑已启动月光闪连 v5.0 并处于同一 Wi-Fi");
            return;
        }
        lanStatusLabel.setText("发现 " + hosts.size() + " 台局域网在线电脑：");
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);

        for (HostEndpoint ep : hosts) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable rBg = roundedBg(cSubCard, 15);
            rBg.setStroke(dp(1), cBorder);
            row.setBackground(rBg);
            row.setPadding(dp(11), dp(11), dp(11), dp(11));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = dp(9);

            TextView avatar = new TextView(this);
            avatar.setText("🖥");
            avatar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            avatar.setGravity(Gravity.CENTER);
            avatar.setBackground(roundedBg(cAccentSoft, 19));
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            avLp.rightMargin = dp(10);
            row.addView(avatar, avLp);

            LinearLayout infoCol = new LinearLayout(this);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            TextView nameTv = new TextView(this);
            nameTv.setText(ep.hostName + (ep.sunshineReady ? "  ● 在线" : "  ○ 准备中"));
            nameTv.setTextColor(cText);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            nameTv.setTypeface(null, Typeface.BOLD);

            TextView ipTv = new TextView(this);
            ipTv.setText(ep.lanIp + (ep.deviceId.isEmpty() ? "" : " · " + ep.displayCode()));
            ipTv.setTextColor(cSubText);
            ipTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            infoCol.addView(nameTv);
            infoCol.addView(ipTv);

            Button btnFile = new Button(this);
            btnFile.setText("📁");
            btnFile.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            btnFile.setBackground(roundedBg(cAccentSoft, 10));
            btnFile.setPadding(dp(10), dp(7), dp(10), dp(7));
            btnFile.setMinWidth(0); btnFile.setMinimumWidth(0);
            btnFile.setMinHeight(0); btnFile.setMinimumHeight(0);
            btnFile.setOnClickListener(v -> {
                activeTransferHost = ep;
                switchTab(1);
            });

            Button btnGo = new Button(this);
            btnGo.setText("秒连");
            btnGo.setAllCaps(false);
            btnGo.setTextColor(Color.WHITE);
            btnGo.setTypeface(null, Typeface.BOLD);
            btnGo.setBackground(makePrimaryGradient(10));
            btnGo.setPadding(dp(15), dp(7), dp(15), dp(7));
            btnGo.setMinHeight(0); btnGo.setMinimumHeight(0);
            btnGo.setOnClickListener(v -> {
                activeTransferHost = ep;
                String savedAuth = sp.getString("auth_" + ep.deviceId, "");
                if (!savedAuth.isEmpty()) ep.auth = savedAuth;
                launchStream(ep);
            });
            btnGo.setOnLongClickListener(v -> {
                promptLanAuthAndConnect(ep);
                return true;
            });

            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.rightMargin = dp(6);
            row.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(btnFile, fLp);
            row.addView(btnGo);
            lanListContainer.addView(row, rLp);
        }
        renderScreenWallCards();
        refreshMobileScreenWallAsync();
    }

    private void promptLanAuthAndConnect(HostEndpoint ep) {
        EditText codeEt = new EditText(this);
        codeEt.setHint("输入临时或固定密码（局域网免密可留空）");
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

    private void refreshVpnCardUi() {
        if (lblVpnCardStatus == null || btnVpnToggle == null) return;
        String err = MoonShineVpnService.getLastError();
        if (MoonShineVpnService.isRunning()) {
            String myIp = MoonShineVpnService.getClientVirtualIp();
            if (MoonShineVpnService.isAccountMode()) {
                int cnt = accountMeshHosts.size();
                lblVpnCardStatus.setText("✅ 同账号专网在线 (" + AccountManager.getAccountName(this) + ") · " + myIp + " · 已发现 " + cnt + " 台在线电脑");
            } else {
                P2pTunnelManager.ProgressInfo pi = P2pTunnelManager.inspectProgress();
                String stateStr = pi.hostFound
                        ? (pi.isDirectP2p ? "⚡P2P 直连" : "☁沪宁京中继")
                        : (pi.relayConnected ? "正在寻址 10.144.88.1..." : "连接信令中...");
                lblVpnCardStatus.setText("✅ 已组网 · 本机 " + myIp + " ↔ 电脑 10.144.88.1 (" + stateStr + ")");
            }
            btnVpnToggle.setText("断开 VPN");
        } else if (MoonShineVpnService.isStarting()) {
            lblVpnCardStatus.setText("⏳ 正在创建手机系统 VPN 虚拟网卡...");
            btnVpnToggle.setText("连接中...");
        } else if (err != null && !err.isEmpty()) {
            lblVpnCardStatus.setText("⚠ " + err);
            btnVpnToggle.setText("开启 VPN 组网");
        } else if (AccountManager.isLoggedIn(this)) {
            lblVpnCardStatus.setText("账号「" + AccountManager.getAccountName(this) + "」已登录 · 点击开启 VPN 自动发现同账号电脑");
            btnVpnToggle.setText("开启账号专网");
        } else {
            lblVpnCardStatus.setText("未连接 · 登录同账号或输入 9 位识别码即可异地 120Hz 直连");
            btnVpnToggle.setText("开启 VPN 组网");
        }
    }

    private void toggleVpnFromCard() {
        if (MoonShineVpnService.isRunning() || MoonShineVpnService.isStarting()) {
            MoonShineVpnService.stopVpn(this);
            accountMeshHosts.clear();
            refreshVpnCardUi();
            renderScreenWallCards();
            Toast.makeText(this, "已断开异地 VPN 虚拟网卡", Toast.LENGTH_SHORT).show();
            return;
        }
        if (AccountManager.isLoggedIn(this)) {
            startAccountVpnWithPermCheck();
            return;
        }
        String raw = inputTunnelHost.getText().toString().trim();
        String digits = raw.replaceAll("[^0-9]", "");
        String auth = inputAuthCode.getText().toString().trim();
        if (digits.length() != 9) {
            Toast.makeText(this, "请先登录账号，或输入电脑 9 位设备码", Toast.LENGTH_SHORT).show();
            return;
        }
        requestVpnAndRun(digits, auth, false);
    }

    private void connectByPenetrationHost() {
        String raw = inputTunnelHost.getText().toString().trim();
        String digits = raw.replaceAll("[^0-9]", "");
        String auth = inputAuthCode.getText().toString().trim();
        if (digits.length() != 9) {
            Toast.makeText(this, "请输入 9 位电脑识别码（内置 VPN 同网段直连）", Toast.LENGTH_SHORT).show();
            return;
        }
        requestVpnAndRun(digits, auth, true);
    }

    private void requestVpnAndRun(String digits, String auth, boolean connectStream) {
        HostEndpoint ep = new HostEndpoint();
        ep.deviceId = digits;
        ep.hostName = "远程电脑 " + ep.displayCode();
        ep.vpnHost = MoonShineVpnService.HOST_VPN_IP;
        ep.p2pEnabled = true;
        ep.httpPort = 47989;
        ep.httpsPort = 47984;
        ep.coordPort = 47991;
        ep.rtspPort = 48010;
        ep.auth = auth;
        ep.isP2p = true;

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("last_tunnel_host", ep.displayCode())
                .putString("last_auth_code", auth)
                .apply();

        pendingVpnDevId = digits;
        pendingVpnAuth = auth;
        pendingVpnConnectStream = connectStream;

        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, REQ_VPN_PREPARE);
            return;
        }
        proceedWithPreparedVpn(ep, connectStream);
    }

    private void proceedWithPreparedVpn(HostEndpoint ep, boolean connectStream) {
        MoonShineVpnService.startVpn(this, ep.deviceId, ep.customRelays);
        refreshVpnCardUi();
        if (connectStream) {
            activeTransferHost = ep;
            launchStream(ep);
        } else {
            Toast.makeText(this, "正在建立虚拟局域网 (10.144.88.x ↔ 10.144.88.1)...", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN_PREPARE_ACCT) {
            if (resultCode == RESULT_OK && AccountManager.isLoggedIn(this)) {
                MoonShineVpnService.startAccountVpn(this, AccountManager.getNetworkName(this), AccountManager.getNetworkSecret(this), "");
                refreshVpnCardUi();
                Toast.makeText(this, "正在加入同账号加密专网并搜索在线电脑...", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "需要授予 VPN 权限以启用同账号异地自动发现", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (requestCode == REQ_VPN_PREPARE) {
            if (resultCode == RESULT_OK && pendingVpnDevId.length() == 9) {
                HostEndpoint ep = new HostEndpoint();
                ep.deviceId = pendingVpnDevId;
                ep.hostName = "远程电脑 " + ep.displayCode();
                ep.vpnHost = MoonShineVpnService.HOST_VPN_IP;
                ep.p2pEnabled = true;
                ep.httpPort = 47989;
                ep.httpsPort = 47984;
                ep.coordPort = 47991;
                ep.rtspPort = 48010;
                ep.auth = pendingVpnAuth;
                ep.isP2p = true;
                proceedWithPreparedVpn(ep, pendingVpnConnectStream);
            } else {
                Toast.makeText(this, "需要授予 VPN 权限才能让手机与电脑处于同一虚拟网段", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (requestCode == REQ_QR && resultCode == RESULT_OK && data != null) {
            String raw = data.getStringExtra("qr_text");
            HostEndpoint ep = HostEndpoint.parseQrOrUrl(raw);
            if (ep == null) {
                Toast.makeText(this, "未识别的二维码内容", Toast.LENGTH_LONG).show();
                return;
            }
            SharedPreferences.Editor ed = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
            if (!ep.deviceId.isEmpty()) ed.putString("last_tunnel_host", ep.displayCode());
            if (!ep.deviceId.isEmpty() && !ep.auth.isEmpty()) {
                ed.putString("auth_" + ep.deviceId, ep.auth);
            }
            ed.apply();
            activeTransferHost = ep;
            launchStream(ep);
        } else if (requestCode == REQ_PICK_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            uploadUriToPc(data.getData());
        } else if (requestCode == REQ_STREAM && resultCode == RESULT_OK && data != null
                && data.getBooleanExtra(StreamActivity.RESULT_OPEN_TRANSFER, false)) {
            switchTab(1);
        }
    }

    private void launchStream(HostEndpoint ep) {
        syncPreferencesFromStore();
        SavedHostsStore.saveOrUpdate(this, ep);
        renderSavedHosts();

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
    }

    // ==================== ACCOUNT LOGIN, RELAY REGION & LIVE SCREEN WALL (v6.0) ====================

    private void refreshAccountPillUi() {
        if (btnAccountPill == null) return;
        if (AccountManager.isLoggedIn(this)) {
            btnAccountPill.setText("👤 " + AccountManager.getAccountName(this));
            btnAccountPill.setTextColor(cAccent);
            GradientDrawable bg = roundedBg(cAccentSoft, 14);
            bg.setStroke(dp(1), cAccent);
            btnAccountPill.setBackground(bg);
        } else {
            btnAccountPill.setText("👤 登录账号");
            btnAccountPill.setTextColor(cText);
            GradientDrawable bg = roundedBg(cCard, 14);
            bg.setStroke(dp(1), cBorder);
            btnAccountPill.setBackground(bg);
        }
    }

    private void refreshRelayRegionButtons() {
        String cur = AccountManager.getRelayRegion(this);
        String[] tags = { "auto", "shanghai", "nanjing", "beijing" };
        for (int i = 0; i < 4; i++) {
            Button b = relayRegionBtns[i];
            if (b == null) continue;
            boolean active = tags[i].equalsIgnoreCase(cur);
            b.setTextColor(active ? Color.WHITE : cSubText);
            b.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            b.setBackground(active ? makePrimaryGradient(9) : roundedBg(cSubCard, 9));
        }
    }

    private void startAccountVpnWithPermCheck() {
        if (!AccountManager.isLoggedIn(this)) return;
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, REQ_VPN_PREPARE_ACCT);
            return;
        }
        MoonShineVpnService.startAccountVpn(this, AccountManager.getNetworkName(this), AccountManager.getNetworkSecret(this), "");
        refreshVpnCardUi();
    }

    private void showAccountDialog() {
        if (AccountManager.isLoggedIn(this)) {
            String acct = AccountManager.getAccountName(this);
            String vpnState = MoonShineVpnService.isAccountMode()
                    ? ("在线 · " + MoonShineVpnService.getClientVirtualIp() + " (发现 " + accountMeshHosts.size() + " 台电脑)")
                    : "点击「开启账号专网」立即异地发现电脑";
            new AlertDialog.Builder(this)
                    .setTitle("账号中心 · " + acct)
                    .setMessage("同账号加密专网状态：\n" + vpnState + "\n\n在电脑端登录相同账号与密码后，手机会自动发现电脑并实时显示在「屏幕墙」，无需扫码或密码一键 120Hz 直连。")
                    .setPositiveButton("开启/刷新专网", (d, w) -> startAccountVpnWithPermCheck())
                    .setNeutralButton("退出登录", (d, w) -> {
                        AccountManager.logout(this);
                        if (MoonShineVpnService.isAccountMode()) MoonShineVpnService.stopVpn(this);
                        accountMeshHosts.clear();
                        refreshAccountPillUi();
                        refreshVpnCardUi();
                        renderScreenWallCards();
                        Toast.makeText(this, "已退出账号", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("关闭", null)
                    .show();
            return;
        }

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(6));

        TextView tip = new TextView(this);
        tip.setText("在电脑和手机输入相同的账号和密码，即可自动组成专属加密网络，异地免密一键直连并在首页查看实时屏幕墙。");
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tip.setTextColor(cSubText);
        tip.setPadding(0, 0, 0, dp(10));
        box.addView(tip);

        EditText etAcct = makeEditText("账号（手机号 / 用户名）", InputType.TYPE_CLASS_TEXT);
        EditText etPass = makeEditText("密码（至少 4 位，与电脑端一致）", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(etAcct);
        box.addView(etPass, fieldLp());

        new AlertDialog.Builder(this)
                .setTitle("登录 / 注册月光闪连账号")
                .setView(box)
                .setPositiveButton("登录并自动组网", (d, w) -> {
                    String acct = etAcct.getText().toString().trim();
                    String pass = etPass.getText().toString();
                    if (acct.length() < 2 || pass.length() < 4) {
                        Toast.makeText(this, "请输入至少 2 位账号和至少 4 位密码", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    AccountManager.login(this, acct, pass);
                    refreshAccountPillUi();
                    refreshVpnCardUi();
                    startAccountVpnWithPermCheck();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pollAccountMeshPeersAsync() {
        if (!AccountManager.isLoggedIn(this) || !MoonShineVpnService.isAccountMode()) {
            if (!accountMeshHosts.isEmpty()) {
                accountMeshHosts.clear();
                renderScreenWallCards();
            }
            return;
        }
        new Thread(() -> {
            List<P2pTunnelManager.AccountPcPeer> peers = P2pTunnelManager.discoverAccountPcPeers();
            List<HostEndpoint> nextList = new ArrayList<>();
            String acctAuth = AccountManager.getAuthToken(this);
            for (P2pTunnelManager.AccountPcPeer p : peers) {
                HostEndpoint ep = new HostEndpoint();
                ep.deviceId = p.deviceId;
                ep.vpnHost = p.vpnIp;
                ep.coordPort = p.coordPort;
                ep.fromAccountMesh = true;
                ep.isP2p = true;
                ep.p2pEnabled = true;
                ep.acctAuth = acctAuth;
                ep.sunshineReady = true;
                ep.liveLatencyMs = p.latencyMs;
                ep.liveRouteTag = p.isDirectP2p ? "⚡同账号 P2P" : "☁同账号中继";

                String cachedName = accountPeerHostNameCache.get(p.vpnIp);
                if (cachedName == null) {
                    try {
                        HttpURLConnection conn = (HttpURLConnection) new URL("http://" + p.vpnIp + ":" + p.coordPort + "/api/v1/ping").openConnection();
                        conn.setConnectTimeout(900);
                        conn.setReadTimeout(900);
                        if (conn.getResponseCode() == 200) {
                            JSONObject j = new JSONObject(readAllString(conn.getInputStream()));
                            String hn = j.optString("hostName", "");
                            if (!hn.isEmpty()) {
                                cachedName = hn;
                                accountPeerHostNameCache.put(p.vpnIp, hn);
                            }
                            ep.nativePort = j.optInt("nativePort", 47995);
                        }
                    } catch (Throwable ignored) {}
                }
                ep.hostName = cachedName != null ? cachedName : ("同账号电脑 " + ep.displayCode());
                nextList.add(ep);
            }
            runOnUiThread(() -> {
                accountMeshHosts.clear();
                accountMeshHosts.addAll(nextList);
                renderScreenWallCards();
            });
        }, "MoonShine-AcctPeers").start();
    }

    private List<HostEndpoint> collectScreenWallEndpoints() {
        List<HostEndpoint> all = new ArrayList<>();
        for (HostEndpoint a : accountMeshHosts) {
            all.add(a);
        }
        for (HostEndpoint lan : discoveredHosts) {
            boolean dup = false;
            for (HostEndpoint ex : all) {
                if (!lan.deviceId.isEmpty() && lan.deviceId.equals(ex.deviceId)) {
                    // Prefer LAN IP when on same Wi-Fi!
                    ex.lanIp = lan.lanIp;
                    ex.isP2p = false;
                    ex.liveRouteTag = "● 局域网极速";
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                HostEndpoint copy = new HostEndpoint();
                copy.hostName = lan.hostName;
                copy.deviceId = lan.deviceId;
                copy.lanIp = lan.lanIp;
                copy.coordPort = lan.coordPort;
                copy.nativePort = lan.nativePort;
                copy.auth = lan.auth;
                copy.sunshineReady = lan.sunshineReady;
                copy.liveRouteTag = "● 局域网实时";
                all.add(copy);
            }
        }
        return all;
    }

    private void renderScreenWallCards() {
        if (screenWallContainer == null) return;
        List<HostEndpoint> targets = collectScreenWallEndpoints();
        if (targets.isEmpty()) {
            screenWallContainer.removeAllViews();
            screenWallImageViews.clear();
            screenWallBadgeViews.clear();
            if (lblScreenWallStatus != null) {
                lblScreenWallStatus.setText(AccountManager.isLoggedIn(this)
                        ? "已登录「" + AccountManager.getAccountName(this) + "」· 正在搜索同账号在线电脑或局域网电脑..."
                        : "登录同一账号或连接同一 Wi-Fi 后，电脑桌面画面将实时显示在此");
            }
            return;
        }

        if (lblScreenWallStatus != null) {
            lblScreenWallStatus.setText("实时监控 " + targets.size() + " 台在线电脑 · 点击任意屏幕直接进入 120Hz 全屏远控");
        }

        boolean needRebuild = (screenWallImageViews.size() != targets.size());
        if (!needRebuild) {
            for (HostEndpoint ep : targets) {
                if (!screenWallImageViews.containsKey(ep.stableKey())) { needRebuild = true; break; }
            }
        }

        if (!needRebuild) {
            for (HostEndpoint ep : targets) {
                TextView badge = screenWallBadgeViews.get(ep.stableKey());
                if (badge != null) {
                    String lat = ep.liveLatencyMs > 0 ? (" · " + ep.liveLatencyMs + "ms") : "";
                    badge.setText((ep.liveRouteTag.isEmpty() ? "● 实时画面" : ep.liveRouteTag) + lat);
                }
            }
            return;
        }

        screenWallContainer.removeAllViews();
        screenWallImageViews.clear();
        screenWallBadgeViews.clear();
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);

        for (final HostEndpoint ep : targets) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = roundedBg(cSubCard, 14);
            bg.setStroke(dp(1), cBorder);
            card.setBackground(bg);
            card.setPadding(dp(8), dp(8), dp(8), dp(9));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.topMargin = dp(8);

            FrameLayout screenFrame = new FrameLayout(this);
            screenFrame.setBackground(roundedBg(0xFF0F172A, 10));
            screenFrame.setClipToOutline(true);

            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            screenFrame.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(168)));

            TextView badge = new TextView(this);
            String lat = ep.liveLatencyMs > 0 ? (" · " + ep.liveLatencyMs + "ms") : "";
            badge.setText((ep.liveRouteTag.isEmpty() ? "● 实时画面" : ep.liveRouteTag) + lat);
            badge.setTextColor(Color.WHITE);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            badge.setTypeface(null, Typeface.BOLD);
            badge.setBackground(roundedBg(0xAA0F172A, 8));
            badge.setPadding(dp(8), dp(3), dp(8), dp(3));
            FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            bLp.leftMargin = dp(8); bLp.topMargin = dp(8);
            screenFrame.addView(badge, bLp);

            View.OnClickListener openStream = v -> {
                String savedAuth = sp.getString("auth_" + ep.deviceId, "");
                if (ep.auth.isEmpty() && !savedAuth.isEmpty()) ep.auth = savedAuth;
                activeTransferHost = ep;
                launchStream(ep);
            };
            screenFrame.setOnClickListener(openStream);
            card.addView(screenFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(168)));

            LinearLayout foot = new LinearLayout(this);
            foot.setOrientation(LinearLayout.HORIZONTAL);
            foot.setGravity(Gravity.CENTER_VERTICAL);
            foot.setPadding(dp(4), dp(8), dp(2), 0);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView tvTitle = new TextView(this);
            tvTitle.setText(ep.hostName);
            tvTitle.setTextColor(cText);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            tvTitle.setTypeface(null, Typeface.BOLD);

            TextView tvSub = new TextView(this);
            String addr = !ep.lanIp.isEmpty() ? ep.lanIp : ep.vpnHost;
            tvSub.setText(addr + (ep.deviceId.isEmpty() ? "" : " · " + ep.displayCode()));
            tvSub.setTextColor(cSubText);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            info.addView(tvTitle);
            info.addView(tvSub);

            Button btnCtrl = new Button(this);
            btnCtrl.setText("120Hz 远控");
            btnCtrl.setAllCaps(false);
            btnCtrl.setTextColor(Color.WHITE);
            btnCtrl.setTypeface(null, Typeface.BOLD);
            btnCtrl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            btnCtrl.setBackground(makePrimaryGradient(10));
            btnCtrl.setPadding(dp(12), dp(6), dp(12), dp(6));
            btnCtrl.setMinHeight(0); btnCtrl.setMinimumHeight(0);
            btnCtrl.setOnClickListener(openStream);

            foot.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            foot.addView(btnCtrl);
            card.addView(foot);

            screenWallContainer.addView(card, cLp);
            screenWallImageViews.put(ep.stableKey(), iv);
            screenWallBadgeViews.put(ep.stableKey(), badge);
        }
    }

    private void refreshMobileScreenWallAsync() {
        if (!screenWallEnabled || screenWallPolling || currentTab != 0) return;
        final List<HostEndpoint> targets = collectScreenWallEndpoints();
        renderScreenWallCards();
        if (targets.isEmpty()) return;

        screenWallPolling = true;
        final String acctAuth = AccountManager.getAuthToken(this);
        final SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        new Thread(() -> {
            try {
                for (HostEndpoint ep : targets) {
                    String host = !ep.lanIp.isEmpty() ? ep.lanIp : ep.vpnHost;
                    if (host == null || host.isEmpty()) continue;
                    String auth = (ep.auth != null && !ep.auth.isEmpty()) ? ep.auth : sp.getString("auth_" + ep.deviceId, "");
                    try {
                        String urlStr = "http://" + GameStreamHttp.formatUrlHost(host) + ":" + ep.coordPort
                                + "/api/v1/screen/preview?w=480&q=54&auth=" + URLEncoder.encode(auth, "UTF-8")
                                + "&acctAuth=" + URLEncoder.encode(acctAuth, "UTF-8");
                        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                        conn.setConnectTimeout(1300);
                        conn.setReadTimeout(1600);
                        if (conn.getResponseCode() == 200) {
                            byte[] jpg;
                            try (InputStream is = conn.getInputStream()) {
                                ByteArrayOutputStream bos = new ByteArrayOutputStream(24576);
                                byte[] buf = new byte[4096];
                                int n;
                                while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                                jpg = bos.toByteArray();
                            }
                            final Bitmap bmp = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
                            final String key = ep.stableKey();
                            if (bmp != null) {
                                runOnUiThread(() -> {
                                    ImageView iv = screenWallImageViews.get(key);
                                    if (iv != null) iv.setImageBitmap(bmp);
                                });
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            } finally {
                screenWallPolling = false;
            }
        }, "MoonShine-ScreenWall").start();
    }

    // ==================== FLAGSHIP DRAWABLES & HELPERS ====================

    /**
     * Multi-layered aurora gradient card backdrop with subtle glowing light orbs & glass rim.
     */
    private static class HeroAuroraDrawable extends Drawable {
        private final float radius;
        private final boolean dark;
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint orb1Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint orb2Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        HeroAuroraDrawable(float radiusPx, boolean dark) {
            this.radius = radiusPx;
            this.dark = dark;
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(2f);
            rimPaint.setColor(0x4499F6E4);
        }

        @Override
        public void draw(Canvas canvas) {
            rect.set(getBounds());
            float w = rect.width();
            float h = rect.height();
            if (w <= 0 || h <= 0) return;

            int[] colors = dark
                    ? new int[]{0xFF0C3B5E, 0xFF0B4F6C, 0xFF0A3D47}
                    : new int[]{0xFF0284C7, 0xFF0EA5E9, 0xFF0D9488};
            basePaint.setShader(new LinearGradient(0, 0, w, h, colors, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, radius, radius, basePaint);

            canvas.save();
            android.graphics.Path clip = new android.graphics.Path();
            clip.addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW);
            canvas.clipPath(clip);

            orb1Paint.setShader(new RadialGradient(w * 0.88f, h * 0.14f, w * 0.45f,
                    0x555EEAD4, 0x005EEAD4, Shader.TileMode.CLAMP));
            canvas.drawCircle(w * 0.88f, h * 0.14f, w * 0.45f, orb1Paint);

            orb2Paint.setShader(new RadialGradient(w * 0.12f, h * 0.92f, w * 0.40f,
                    0x4438BDF8, 0x0038BDF8, Shader.TileMode.CLAMP));
            canvas.drawCircle(w * 0.12f, h * 0.92f, w * 0.40f, orb2Paint);
            canvas.restore();

            canvas.drawRoundRect(rect, radius, radius, rimPaint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private GradientDrawable makePrimaryGradient(int radiusDp) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{cAccent, cAccentDark});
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
        GradientDrawable bg = roundedBg(cCard, 20);
        bg.setStroke(dp(1), cBorder);
        card.setBackground(bg);
        card.setElevation(darkTheme ? dp(3) : dp(4));
        card.setPadding(dp(17), dp(16), dp(17), dp(16));
        return card;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(13);
        return lp;
    }

    private LinearLayout.LayoutParams fieldLp() {
        return topLp(9);
    }

    private LinearLayout.LayoutParams topLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(cText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.8f);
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
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        et.setInputType(inputType);
        GradientDrawable bg = roundedBg(cInput, 12);
        bg.setStroke(dp(1), cBorder);
        et.setBackground(bg);
        et.setPadding(dp(13), dp(11), dp(13), dp(11));
        return et;
    }

    private GradientDrawable roundedBg(int color, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private int dp(float v) {
        return DisplayScaleHelper.dp(this, v);
    }
}
