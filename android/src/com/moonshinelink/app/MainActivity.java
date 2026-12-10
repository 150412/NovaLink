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
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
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
import com.moonshinelink.app.net.LanScanner;
import com.moonshinelink.app.net.SavedHostsStore;
import com.moonshinelink.app.net.WolSender;
import com.moonshinelink.app.ui.DisplayScaleHelper;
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
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ_QR = 2001;
    private static final int REQ_PICK_FILE = 2002;
    private static final int REQ_STREAM = 2003;
    private static final String PREFS = DisplayScaleHelper.PREFS;

    // Flagship Theme Palette (Pearl-Mint Glass Light <-> Obsidian-Aurora Dark)
    private boolean darkTheme = false;
    private int cBgTop, cBgMid, cBgBot, cCard, cSubCard, cBorder, cText, cSubText, cAccent, cAccentDark, cAccentSoft, cInput, cNavBg;

    // Streaming & app preferences (synced bidirectionally with StreamActivity!)
    private int selectedPreset = 1;
    private int customBitrateMbps = 65;   // LAN bitrate (5 .. 150 Mbps)
    private boolean p2pSmartOpt = true;   // Smart WAN anti-lag protection
    private int p2pBitrateMbps = 16;      // WAN penetration bitrate cap (4 .. 50 Mbps)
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
    private final List<String> recentTransferLogs = new ArrayList<>();
    private HostEndpoint activeTransferHost = null;

    // UI references
    private View tabPage0, tabPage1, tabPage2;
    private final LinearLayout[] navItems = new LinearLayout[3];
    private final TextView[] navIcons = new TextView[3];
    private final TextView[] navLabels = new TextView[3];
    private final Button[] presetButtons = new Button[6];
    private final Button[] inputSegBtns = new Button[3];
    private final Button[] scaleSegBtns = new Button[3];
    private final Button[] uiScaleButtons = new Button[4];

    private TextView heroTouchBadge;
    private TextView lblBitrateValue;
    private SeekBar sbBitrate;
    private TextView lblP2pBitrateValue;
    private SeekBar sbP2pBitrate;
    private TogglePillView swP2pSmart, swHevc, swHaptic, swAudio, swHud, swReconnect, swDark;

    private LinearLayout lanListContainer;
    private TextView lanStatusLabel;
    private LinearLayout savedHostsContainer;
    private EditText inputTunnelHost, inputTunnelHttpPort, inputTunnelCoordPort, inputAuthCode;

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
        selectedPreset = sp.getInt("quality_preset", 1);
        if (selectedPreset < 0 || selectedPreset >= 6) selectedPreset = 1;
        customBitrateMbps = Math.max(5, Math.min(150, sp.getInt("bitrate_mbps", defaultBitrateForPreset(selectedPreset))));
        p2pSmartOpt = sp.getBoolean("p2p_smart_opt", true);
        p2pBitrateMbps = Math.max(4, Math.min(50, sp.getInt("p2p_bitrate_mbps", 16)));
        scaleMode = sp.getInt("scale_mode", StreamActivity.SCALE_STRETCH_FILL);
        inputMode = sp.getInt("input_mode", StreamActivity.INPUT_MOUSE_DIRECT);
        preferHevc = sp.getBoolean("prefer_hevc", true);
        showHud = sp.getBoolean("show_hud", true);
        audioEnabled = sp.getBoolean("audio_enabled", true);
        autoReconnect = sp.getBoolean("auto_reconnect", true);
    }

    private static int defaultBitrateForPreset(int preset) {
        switch (preset) {
            case 0: return 65;
            case 1: return 65;
            case 2: return 45;
            case 3: return 35;
            case 4: return 22;
            default: return 12;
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
            cAccent = 0xFF0284C7;
            cAccentDark = 0xFF0D9488;
            cAccentSoft = 0xFFE6F4FA;
            cInput = 0xFFF8FAFC;
            cNavBg = 0xFAFFFFFF;
        }
    }

    @SuppressWarnings("deprecation")
    private void detectPhoneNativeLandscapeResolution() {
        int rawW = 2400;
        int rawH = 1088;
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

        int[][] vddAlignedPhoneModes = {
                {3120, 1440}, {3200, 1440}, {2880, 1440}, {2800, 1264},
                {2720, 1216}, {2560, 1200}, {2560, 1152}, {2400, 1088}, {2336, 1088}
        };
        double targetAspect = (double) rawW / Math.max(1, rawH);
        int cappedH = Math.min(rawH, 1440);
        int bestH = (cappedH / 16) * 16;
        int bestW = ((int) Math.round(bestH * targetAspect) / 16) * 16;

        double bestDiff = 0.04;
        for (int[] m : vddAlignedPhoneModes) {
            double diff = Math.abs(((double) m[0] / m[1]) - targetAspect);
            if (diff < bestDiff && m[1] <= Math.max(rawH, 1440)) {
                bestDiff = diff;
                bestW = m[0];
                bestH = m[1];
            }
        }
        phoneNativeW = Math.max(1280, bestW);
        phoneNativeH = Math.max(720, bestH);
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

        // Top Brand Header Bar (Glassmorphic minimal)
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(18), dp(12), dp(16), dp(10));

        // Luxury Sculpted Brand Logo (matches Windows EXE & Android Launcher!)
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_brand_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setElevation(dp(4));
        topBar.addView(logo, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(11), 0, 0, 0);
        TextView title = new TextView(this);
        title.setText("月光闪连");
        title.setTextColor(cText);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        title.setTypeface(null, Typeface.BOLD);
        TextView sub = new TextView(this);
        sub.setText("高刷直连 · 内网穿透 · 极简远程桌面");
        sub.setTextColor(cSubText);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        titleCol.addView(title);
        titleCol.addView(sub);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnQuickTheme = new Button(this);
        btnQuickTheme.setText(darkTheme ? "☀" : "🌙");
        btnQuickTheme.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btnQuickTheme.setTextColor(cAccent);
        GradientDrawable thBg = roundedBg(cCard, 18);
        thBg.setStroke(dp(1), cBorder);
        btnQuickTheme.setBackground(thBg);
        btnQuickTheme.setPadding(0, 0, 0, 0);
        btnQuickTheme.setMinWidth(0); btnQuickTheme.setMinimumWidth(0);
        btnQuickTheme.setMinHeight(0); btnQuickTheme.setMinimumHeight(0);
        btnQuickTheme.setOnClickListener(v -> toggleTheme());
        LinearLayout.LayoutParams thLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        thLp.rightMargin = dp(8);
        topBar.addView(btnQuickTheme, thLp);

        TextView badge = new TextView(this);
        badge.setText("v3.1");
        badge.setTextColor(cAccent);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        GradientDrawable bdBg = roundedBg(cAccentSoft, 12);
        bdBg.setStroke(dp(1), darkTheme ? 0xFF1F585E : 0xFFB8E8DC);
        badge.setBackground(bdBg);
        badge.setPadding(dp(9), dp(5), dp(9), dp(5));
        topBar.addView(badge);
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

        // Floating Capsule Bottom Navigation Bar Container (Edge-to-Edge Inset Aware)
        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setPadding(dp(14), dp(6), dp(14), dp(10));

        LinearLayout bottomCapsule = new LinearLayout(this);
        bottomCapsule.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable navBg = roundedBg(cNavBg, 22);
        navBg.setStroke(dp(1), cBorder);
        bottomCapsule.setBackground(navBg);
        bottomCapsule.setElevation(dp(8));
        bottomCapsule.setPadding(dp(8), dp(6), dp(8), dp(6));

        String[] icons = {"🖥", "⇅", "⚙"};
        String[] labels = {"设备远控", "文件传输", "设置中心"};
        for (int i = 0; i < 3; i++) {
            final int tabIdx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(6), dp(6), dp(6), dp(6));
            item.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                switchTab(tabIdx);
            });

            TextView ic = new TextView(this);
            ic.setText(icons[i]);
            ic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
            ic.setGravity(Gravity.CENTER);

            TextView lb = new TextView(this);
            lb.setText(labels[i]);
            lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
            lb.setGravity(Gravity.CENTER);
            lb.setPadding(0, dp(2), 0, 0);

            item.addView(ic);
            item.addView(lb);
            navItems[i] = item;
            navIcons[i] = ic;
            navLabels[i] = lb;
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) ilp.leftMargin = dp(6);
            bottomCapsule.addView(item, ilp);
        }
        bottomWrap.addView(bottomCapsule);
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
        for (int i = 0; i < 3; i++) {
            boolean active = (i == idx);
            navItems[i].setBackground(active ? roundedBg(cAccentSoft, 16) : null);
            navIcons[i].setTextColor(active ? cAccent : cSubText);
            navLabels[i].setTextColor(active ? cAccent : cSubText);
            navLabels[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (idx == 1) refreshTransferPcFiles();
    }

    // ==================== TAB 0: 设备与远控 ====================

    private View buildDevicesTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(14));

        // Flagship Aurora Hero Card (custom radial light orbs + glass rim)
        LinearLayout qrCard = new LinearLayout(this);
        qrCard.setOrientation(LinearLayout.VERTICAL);
        qrCard.setBackground(new HeroAuroraDrawable(dp(22), darkTheme));
        qrCard.setElevation(dp(8));
        qrCard.setPadding(dp(19), dp(17), dp(19), dp(17));

        LinearLayout pills = new LinearLayout(this);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        pills.addView(makeHeroPill("多路由极速并发"));
        heroTouchBadge = makeHeroPill(getInputModeShortName(inputMode));
        pills.addView(heroTouchBadge);
        pills.addView(makeHeroPill(preferHevc ? "HEVC" : "H264"));
        qrCard.addView(pills);

        TextView qrTitle = new TextView(this);
        qrTitle.setText("随时随地，清晰流畅控电脑");
        qrTitle.setTextColor(Color.WHITE);
        qrTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        qrTitle.setTypeface(null, Typeface.BOLD);
        qrTitle.setPadding(0, dp(10), 0, 0);

        TextView qrDesc = new TextView(this);
        qrDesc.setText("扫码一次自动同步局域网、FRP 穿透与公网 IPv6 通道，外网直连免配置");
        qrDesc.setTextColor(0xFFE0F2FE);
        qrDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        qrDesc.setPadding(0, dp(4), 0, dp(14));

        LinearLayout heroBtns = new LinearLayout(this);
        heroBtns.setOrientation(LinearLayout.HORIZONTAL);

        Button btnScan = new Button(this);
        btnScan.setText("扫码秒连");
        btnScan.setAllCaps(false);
        btnScan.setTextColor(0xFF0369A1);
        btnScan.setTypeface(null, Typeface.BOLD);
        btnScan.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        btnScan.setBackground(roundedBg(Color.WHITE, 14));
        btnScan.setElevation(dp(2));
        btnScan.setPadding(dp(14), dp(12), dp(14), dp(12));
        btnScan.setOnClickListener(v -> startActivityForResult(new Intent(this, QrScanActivity.class), REQ_QR));

        Button btnLink = new Button(this);
        btnLink.setText("口令接入");
        btnLink.setAllCaps(false);
        btnLink.setTextColor(Color.WHITE);
        btnLink.setTypeface(null, Typeface.BOLD);
        btnLink.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        GradientDrawable lkBg = roundedBg(0x2EFFFFFF, 14);
        lkBg.setStroke(dp(1), 0x55FFFFFF);
        btnLink.setBackground(lkBg);
        btnLink.setPadding(dp(12), dp(12), dp(12), dp(12));
        btnLink.setOnClickListener(v -> showQuickLinkConnectDialog());

        LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f);
        LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s2.leftMargin = dp(9);
        heroBtns.addView(btnScan, s1);
        heroBtns.addView(btnLink, s2);

        qrCard.addView(qrTitle);
        qrCard.addView(qrDesc);
        qrCard.addView(heroBtns);
        root.addView(qrCard);

        // LAN Online PCs Card
        LinearLayout lanCard = makeCard();
        LinearLayout lanTop = new LinearLayout(this);
        lanTop.setOrientation(LinearLayout.HORIZONTAL);
        lanTop.setGravity(Gravity.CENTER_VERTICAL);
        lanTop.addView(makeSectionTitle("⚡ 局域网在线电脑"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnRefresh = new Button(this);
        btnRefresh.setText("↻ 扫描");
        btnRefresh.setAllCaps(false);
        btnRefresh.setTextColor(cAccent);
        btnRefresh.setTypeface(null, Typeface.BOLD);
        btnRefresh.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btnRefresh.setBackground(roundedBg(cAccentSoft, 11));
        btnRefresh.setPadding(dp(12), dp(6), dp(12), dp(6));
        btnRefresh.setMinHeight(0); btnRefresh.setMinimumHeight(0);
        btnRefresh.setOnClickListener(v -> scanLanHosts());
        lanTop.addView(btnRefresh);
        lanCard.addView(lanTop);

        lanStatusLabel = makeHint("正在发现同 Wi-Fi 下的在线电脑...");
        lanCard.addView(lanStatusLabel);
        lanListContainer = new LinearLayout(this);
        lanListContainer.setOrientation(LinearLayout.VERTICAL);
        lanCard.addView(lanListContainer);
        root.addView(lanCard, cardLp());

        // Saved & Recent Hosts Card
        LinearLayout savedCard = makeCard();
        savedCard.addView(makeSectionTitle("⭐ 最近与常用电脑"));
        savedCard.addView(makeHint("自动记忆设备、支持置顶及 Wake-on-LAN 远程开机"));
        savedHostsContainer = new LinearLayout(this);
        savedHostsContainer.setOrientation(LinearLayout.VERTICAL);
        savedCard.addView(savedHostsContainer);
        root.addView(savedCard, cardLp());

        // Direct Intranet Penetration Card (FRP / Public IPv6 / DDNS / UPnP)
        LinearLayout tunnelCard = makeCard();
        tunnelCard.addView(makeSectionTitle("🚇 内网穿透直连（FRP / 公网 IPv6 / DDNS）"));
        tunnelCard.addView(makeHint("输入电脑端「内网穿透中心」的 FRP 服务器域名/IP、公网 IPv6 或 DDNS 地址，满速直连不卡顿"));

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        inputTunnelHost = makeEditText("穿透地址（例: frp.xxx.com 或 2408:820c:...）", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        inputTunnelHost.setText(sp.getString("last_tunnel_host", ""));

        LinearLayout portRow = new LinearLayout(this);
        portRow.setOrientation(LinearLayout.HORIZONTAL);
        inputTunnelHttpPort = makeEditText("串流端口 47989", InputType.TYPE_CLASS_NUMBER);
        inputTunnelHttpPort.setText(sp.getString("last_tunnel_hp", "47989"));
        inputTunnelCoordPort = makeEditText("配对端口 47991", InputType.TYPE_CLASS_NUMBER);
        inputTunnelCoordPort.setText(sp.getString("last_tunnel_cp", "47991"));
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p2.leftMargin = dp(8);
        portRow.addView(inputTunnelHttpPort, p1);
        portRow.addView(inputTunnelCoordPort, p2);

        inputAuthCode = makeEditText("访问密码（电脑端 6 位临时密码或固定密码）", InputType.TYPE_CLASS_TEXT);
        inputAuthCode.setText(sp.getString("last_auth_code", ""));

        tunnelCard.addView(inputTunnelHost, fieldLp());
        tunnelCard.addView(portRow, fieldLp());
        tunnelCard.addView(inputAuthCode, fieldLp());

        Button btnTunnelConnect = new Button(this);
        btnTunnelConnect.setText("🚀 发起公网内网穿透直连");
        btnTunnelConnect.setAllCaps(false);
        btnTunnelConnect.setTextColor(Color.WHITE);
        btnTunnelConnect.setTypeface(null, Typeface.BOLD);
        btnTunnelConnect.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        btnTunnelConnect.setBackground(makePrimaryGradient(13));
        btnTunnelConnect.setPadding(dp(16), dp(12), dp(16), dp(12));
        btnTunnelConnect.setOnClickListener(v -> connectByPenetrationHost());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = dp(12);
        tunnelCard.addView(btnTunnelConnect, btnLp);
        root.addView(tunnelCard, cardLp());

        scroll.addView(root);
        return scroll;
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
            if (ep.lanIp != null && !ep.lanIp.isEmpty()) meta.append("LAN ").append(ep.lanIp);
            if (ep.tunnelHost != null && !ep.tunnelHost.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append("穿透 ").append(ep.tunnelHost);
            }
            if (ep.publicIpv6 != null && !ep.publicIpv6.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append("IPv6");
            }
            if (ep.macAddress != null && !ep.macAddress.isEmpty()) meta.append(" · WoL");
            TextView metaTv = new TextView(this);
            metaTv.setText(meta.length() > 0 ? meta.toString() : "公网穿透主机");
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

    // ==================== TAB 2: 旗舰设置中心（带真实滑动开关 + P2P 极速防卡引擎） ====================

    private View buildSettingsTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(18));

        // Card 1: Resolution & LAN Bitrate
        LinearLayout resCard = makeCard();
        resCard.addView(makeSectionTitle("📺 分辨率、高刷与码率"));
        resCard.addView(makeHint("手机满屏自动 16 像素硬解对齐 (" + phoneNativeW + "×" + phoneNativeH + ")"));

        String[] labels = {
                "📱 手机满屏\n" + phoneNativeW + "×" + phoneNativeH,
                "2K 120帧\n2560×1440",
                "2K 60帧\n2560×1440",
                "1080P 120帧\n高刷电竞",
                "1080P 60帧\n高清均衡",
                "720P 60帧\n极致省流"
        };
        for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
            LinearLayout presetRow = new LinearLayout(this);
            presetRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = dp(8);
            for (int c = 0; c < 3; c++) {
                final int idx = rowIdx * 3 + c;
                Button b = new Button(this);
                b.setText(labels[idx]);
                b.setAllCaps(false);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
                b.setPadding(dp(4), dp(9), dp(4), dp(9));
                b.setMinWidth(0); b.setMinimumWidth(0);
                b.setOnClickListener(v -> selectPreset(idx, true));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) lp.leftMargin = dp(6);
                presetButtons[idx] = b;
                presetRow.addView(b, lp);
            }
            resCard.addView(presetRow, rLp);
        }

        lblBitrateValue = new TextView(this);
        lblBitrateValue.setTextColor(cText);
        lblBitrateValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        lblBitrateValue.setTypeface(null, Typeface.BOLD);
        lblBitrateValue.setPadding(0, dp(14), 0, dp(4));
        resCard.addView(lblBitrateValue);

        sbBitrate = new SeekBar(this);
        sbBitrate.setMax(145);
        sbBitrate.setProgress(Math.max(0, Math.min(145, customBitrateMbps - 5)));
        sbBitrate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                customBitrateMbps = 5 + p;
                updateBitrateLabel();
                if (fromUser) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("bitrate_mbps", customBitrateMbps).apply();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        resCard.addView(sbBitrate);
        selectPreset(selectedPreset, false);
        updateBitrateLabel();
        root.addView(resCard);

        // Card 2: Dedicated Intranet Penetration Optimization Card (FRP / IPv6 / DDNS)
        LinearLayout p2pOptCard = makeCard();
        p2pOptCard.addView(makeSectionTitle("外网穿透流畅度优化"));
        p2pOptCard.addView(makeHint("使用 4G/5G 或异地穿透连接时自动平衡码率与延迟，防止画面卡顿"));

        swP2pSmart = new TogglePillView(this);
        p2pOptCard.addView(makeToggleRow("外网低延迟智能保护", "自动适配外网带宽上限，优先保障操作跟手度", swP2pSmart, () -> {
            p2pSmartOpt = !p2pSmartOpt;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("p2p_smart_opt", p2pSmartOpt).apply();
            refreshSettingsWidgets();
        }), fieldLp());

        lblP2pBitrateValue = new TextView(this);
        lblP2pBitrateValue.setTextColor(cText);
        lblP2pBitrateValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        lblP2pBitrateValue.setTypeface(null, Typeface.BOLD);
        lblP2pBitrateValue.setPadding(0, dp(10), 0, dp(4));
        p2pOptCard.addView(lblP2pBitrateValue);

        sbP2pBitrate = new SeekBar(this);
        sbP2pBitrate.setMax(46); // 4 .. 50 Mbps
        sbP2pBitrate.setProgress(Math.max(0, Math.min(46, p2pBitrateMbps - 4)));
        sbP2pBitrate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                p2pBitrateMbps = 4 + p;
                updateP2pBitrateLabel();
                if (fromUser) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("p2p_bitrate_mbps", p2pBitrateMbps).apply();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        p2pOptCard.addView(sbP2pBitrate);
        updateP2pBitrateLabel();
        root.addView(p2pOptCard, cardLp());

        // Card 3: Touch Mode Memory & Display Scale Segmented Controls + Real Sliding Toggles
        LinearLayout optCard = makeCard();
        optCard.addView(makeSectionTitle("操控与画面偏好"));

        optCard.addView(makeSubHeader("默认触控方式（与远控页实时同步并自动记忆）"));
        LinearLayout inSeg = new LinearLayout(this);
        inSeg.setOrientation(LinearLayout.HORIZONTAL);
        String[] inNames = {"屏幕触控", "鼠标指针", "原生多点"};
        for (int i = 0; i < 3; i++) {
            final int m = i;
            Button b = makeSegmentBtn(inNames[i], v -> {
                inputMode = m;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("input_mode", m).apply();
                refreshSettingsWidgets();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(6);
            inputSegBtns[i] = b;
            inSeg.addView(b, lp);
        }
        optCard.addView(inSeg, topLp(5));

        optCard.addView(makeSubHeader("画面满屏比例"));
        LinearLayout scSeg = new LinearLayout(this);
        scSeg.setOrientation(LinearLayout.HORIZONTAL);
        String[] scNames = {"全屏铺满", "裁剪满屏", "等比适配"};
        for (int i = 0; i < 3; i++) {
            final int m = i;
            Button b = makeSegmentBtn(scNames[i], v -> {
                scaleMode = m;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("scale_mode", m).apply();
                refreshSettingsWidgets();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(6);
            scaleSegBtns[i] = b;
            scSeg.addView(b, lp);
        }
        optCard.addView(scSeg, topLp(5));

        swHevc = new TogglePillView(this);
        swHaptic = new TogglePillView(this);
        swAudio = new TogglePillView(this);
        swHud = new TogglePillView(this);
        swReconnect = new TogglePillView(this);
        swDark = new TogglePillView(this);

        optCard.addView(makeToggleRow("HEVC (H.265) 硬件解码优先", "同等清晰度下节省约 40% 流量与带宽", swHevc, () -> {
            preferHevc = !preferHevc;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("prefer_hevc", preferHevc).apply();
            refreshSettingsWidgets();
        }), topLp(10));
        optCard.addView(makeToggleRow("虚拟按键震动反馈", "按压虚拟按键与摇杆时提供轻柔微震动", swHaptic, () -> {
            boolean next = !DisplayScaleHelper.isHapticEnabled(this);
            DisplayScaleHelper.setHapticEnabled(this, next);
            if (next) DisplayScaleHelper.vibrateTick(swHaptic, this, true);
            refreshSettingsWidgets();
        }), topLp(8));
        optCard.addView(makeToggleRow("远程音频同步输出", "将电脑游戏与系统声音低延迟传至手机", swAudio, () -> {
            audioEnabled = !audioEnabled;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("audio_enabled", audioEnabled).apply();
            refreshSettingsWidgets();
        }), topLp(8));
        optCard.addView(makeToggleRow("左上角网络与帧率监控", "简洁显示连接耗时、帧率、码率与网络延迟", swHud, () -> {
            showHud = !showHud;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("show_hud", showHud).apply();
            refreshSettingsWidgets();
        }), topLp(8));
        optCard.addView(makeToggleRow("网络波动自动重连", "切网或信号波动时自动尝试无缝恢复连接", swReconnect, () -> {
            autoReconnect = !autoReconnect;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("auto_reconnect", autoReconnect).apply();
            refreshSettingsWidgets();
        }), topLp(8));
        optCard.addView(makeToggleRow("深色外观模式", "切换极简清透浅色 / 深邃暗夜界面主题", swDark, this::toggleTheme), topLp(8));

        refreshSettingsWidgets();
        root.addView(optCard, cardLp());

        // Card 4: DPI Protection & Manual UI Scale
        LinearLayout dpiCard = makeCard();
        dpiCard.addView(makeSectionTitle("📐 显示 DPI 保护与界面缩放"));
        dpiCard.addView(makeHint("当前屏幕参数：" + DisplayScaleHelper.describeDisplayMetrics(this)));

        LinearLayout scaleRow = new LinearLayout(this);
        scaleRow.setOrientation(LinearLayout.HORIZONTAL);
        final float[] factors = {0.90f, 1.00f, 1.10f, 1.20f};
        String[] sNames = {"紧凑 90%", "标准 100%", "舒适 110%", "大字 120%"};
        float curScale = DisplayScaleHelper.loadUserUiScale(this);
        for (int i = 0; i < 4; i++) {
            final float f = factors[i];
            Button sb = new Button(this);
            sb.setText(sNames[i]);
            sb.setAllCaps(false);
            sb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
            boolean active = Math.abs(curScale - f) < 0.04f;
            sb.setBackground(active ? makePrimaryGradient(10) : roundedBg(cSubCard, 10));
            sb.setTextColor(active ? Color.WHITE : cSubText);
            sb.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            sb.setPadding(dp(4), dp(9), dp(4), dp(9));
            sb.setMinWidth(0); sb.setMinimumWidth(0);
            sb.setOnClickListener(v -> {
                DisplayScaleHelper.saveUserUiScale(this, f);
                Toast.makeText(this, "界面缩放已设为 " + Math.round(f * 100) + "%", Toast.LENGTH_SHORT).show();
                recreate();
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) slp.leftMargin = dp(6);
            uiScaleButtons[i] = sb;
            scaleRow.addView(sb, slp);
        }
        dpiCard.addView(scaleRow, topLp(8));
        root.addView(dpiCard, cardLp());

        scroll.addView(root);
        return scroll;
    }

    private TextView makeSubHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(cSubText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(10), 0, dp(2));
        return tv;
    }

    private Button makeSegmentBtn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setPadding(dp(4), dp(9), dp(4), dp(9));
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            l.onClick(v);
        });
        return b;
    }

    private LinearLayout makeToggleRow(String title, String desc, TogglePillView sw, Runnable onToggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = roundedBg(cSubCard, 13);
        bg.setStroke(dp(1), cBorder);
        row.setBackground(bg);
        row.setPadding(dp(13), dp(11), dp(12), dp(11));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        t.setTypeface(null, Typeface.BOLD);
        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextColor(cSubText);
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        d.setPadding(0, dp(2), 0, 0);
        col.addView(t);
        col.addView(d);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.leftMargin = dp(10);
        row.addView(sw, swLp);

        View.OnClickListener click = v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            onToggle.run();
        };
        row.setOnClickListener(click);
        sw.setOnClickListener(click);
        return row;
    }

    private void refreshSettingsWidgets() {
        if (heroTouchBadge != null) heroTouchBadge.setText(getInputModeShortName(inputMode));
        for (int i = 0; i < 3; i++) {
            if (inputSegBtns[i] != null) {
                boolean on = (i == inputMode);
                inputSegBtns[i].setBackground(on ? makePrimaryGradient(10) : roundedBg(cSubCard, 10));
                inputSegBtns[i].setTextColor(on ? Color.WHITE : cSubText);
                inputSegBtns[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            }
            if (scaleSegBtns[i] != null) {
                boolean on = (i == scaleMode);
                scaleSegBtns[i].setBackground(on ? makePrimaryGradient(10) : roundedBg(cSubCard, 10));
                scaleSegBtns[i].setTextColor(on ? Color.WHITE : cSubText);
                scaleSegBtns[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
        if (swP2pSmart != null) { swP2pSmart.setDarkMode(darkTheme); swP2pSmart.setChecked(p2pSmartOpt); }
        if (swHevc != null) { swHevc.setDarkMode(darkTheme); swHevc.setChecked(preferHevc); }
        if (swHaptic != null) { swHaptic.setDarkMode(darkTheme); swHaptic.setChecked(DisplayScaleHelper.isHapticEnabled(this)); }
        if (swAudio != null) { swAudio.setDarkMode(darkTheme); swAudio.setChecked(audioEnabled); }
        if (swHud != null) { swHud.setDarkMode(darkTheme); swHud.setChecked(showHud); }
        if (swReconnect != null) { swReconnect.setDarkMode(darkTheme); swReconnect.setChecked(autoReconnect); }
        if (swDark != null) { swDark.setDarkMode(darkTheme); swDark.setChecked(darkTheme); }
    }

    private void updateBitrateLabel() {
        if (lblBitrateValue == null) return;
        String desc = customBitrateMbps >= 60 ? "超清高刷 (局域网推荐)"
                : customBitrateMbps >= 25 ? "高清流畅 (Wi-Fi)"
                : "轻快省流";
        lblBitrateValue.setText("⚡ 局域网串流码率：" + customBitrateMbps + " Mbps · " + desc);
    }

    private void updateP2pBitrateLabel() {
        if (lblP2pBitrateValue == null) return;
        String desc = p2pBitrateMbps <= 10 ? "极速省流 (弱网/小水管最稳)"
                : p2pBitrateMbps <= 22 ? "高清流畅 (1080P 60Hz 推荐)"
                : "超清直连 (IPv6 / 独享宽带)";
        lblP2pBitrateValue.setText("🚇 外网穿透码率上限：" + p2pBitrateMbps + " Mbps · " + desc);
    }

    private void selectPreset(int idx, boolean updateSuggestedBitrate) {
        selectedPreset = idx;
        SharedPreferences.Editor ed = getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("quality_preset", idx);
        if (updateSuggestedBitrate) {
            customBitrateMbps = defaultBitrateForPreset(idx);
            ed.putInt("bitrate_mbps", customBitrateMbps);
            if (sbBitrate != null) sbBitrate.setProgress(Math.max(0, Math.min(145, customBitrateMbps - 5)));
            updateBitrateLabel();
        }
        ed.apply();
        for (int i = 0; i < 6; i++) {
            boolean active = (i == idx);
            presetButtons[i].setBackground(active ? makePrimaryGradient(11) : roundedBg(cSubCard, 11));
            presetButtons[i].setTextColor(active ? Color.WHITE : cSubText);
            presetButtons[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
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
            lanStatusLabel.setText("暂未发现局域网在线电脑，请确认电脑已启动月光闪连 v3.0 并处于同一 Wi-Fi");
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

    private void connectByPenetrationHost() {
        String rawHost = inputTunnelHost.getText().toString().trim()
                .replaceFirst("^https?://", "")
                .replace("[", "").replace("]", "");
        int hp = parsePortOr(inputTunnelHttpPort.getText().toString().trim(), 47989);
        int cp = parsePortOr(inputTunnelCoordPort.getText().toString().trim(), 47991);
        String auth = inputAuthCode.getText().toString().trim();
        if (rawHost.length() < 3) {
            Toast.makeText(this, "请输入 FRP 穿透域名/IP、公网 IPv6 或 DDNS 地址", Toast.LENGTH_SHORT).show();
            return;
        }

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("last_tunnel_host", rawHost)
                .putString("last_tunnel_hp", String.valueOf(hp))
                .putString("last_tunnel_cp", String.valueOf(cp))
                .putString("last_auth_code", auth)
                .apply();

        HostEndpoint ep = new HostEndpoint();
        boolean isIpv6 = rawHost.contains(":");
        ep.hostName = (isIpv6 ? "IPv6 穿透电脑" : "穿透主机 ") + (rawHost.length() > 18 ? rawHost.substring(0, 18) : rawHost);
        if (isIpv6) ep.publicIpv6 = rawHost;
        else ep.tunnelHost = rawHost;
        ep.httpPort = hp;
        ep.httpsPort = Math.max(1, hp - 5);
        ep.coordPort = cp;
        ep.rtspPort = (hp == 47989) ? 48010 : Math.min(65535, hp + 21);
        ep.auth = auth;
        ep.isP2p = true;
        activeTransferHost = ep;
        launchStream(ep);
    }

    private static int parsePortOr(String s, int def) {
        try {
            int v = Integer.parseInt(s);
            return (v >= 1 && v <= 65535) ? v : def;
        } catch (Exception e) {
            return def;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_QR && resultCode == RESULT_OK && data != null) {
            String raw = data.getStringExtra("qr_text");
            HostEndpoint ep = HostEndpoint.parseQrOrUrl(raw);
            if (ep == null) {
                Toast.makeText(this, "未识别的二维码内容", Toast.LENGTH_LONG).show();
                return;
            }
            SharedPreferences.Editor ed = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
            if (!ep.tunnelHost.isEmpty()) ed.putString("last_tunnel_host", ep.tunnelHost);
            else if (!ep.publicIpv6.isEmpty()) ed.putString("last_tunnel_host", ep.publicIpv6);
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

        int w = 2560, h = 1440, fps = 120;
        switch (selectedPreset) {
            case 0: w = phoneNativeW; h = phoneNativeH; fps = 120; break;
            case 1: w = 2560; h = 1440; fps = 120; break;
            case 2: w = 2560; h = 1440; fps = 60; break;
            case 3: w = 1920; h = 1080; fps = 120; break;
            case 4: w = 1920; h = 1080; fps = 60; break;
            case 5: w = 1280; h = 720; fps = 60; break;
        }
        int bitrateKbps = Math.max(5000, Math.min(150000, customBitrateMbps * 1000));

        Intent intent = new Intent(this, StreamActivity.class);
        intent.putExtra(StreamActivity.EXTRA_ENDPOINT, ep);
        intent.putExtra(StreamActivity.EXTRA_WIDTH, w);
        intent.putExtra(StreamActivity.EXTRA_HEIGHT, h);
        intent.putExtra(StreamActivity.EXTRA_FPS, fps);
        intent.putExtra(StreamActivity.EXTRA_BITRATE, bitrateKbps);
        intent.putExtra(StreamActivity.EXTRA_HEVC, preferHevc);
        intent.putExtra(StreamActivity.EXTRA_SCALE_MODE, scaleMode);
        intent.putExtra(StreamActivity.EXTRA_INPUT_MODE, inputMode);
        intent.putExtra(StreamActivity.EXTRA_SHOW_HUD, showHud);
        intent.putExtra(StreamActivity.EXTRA_AUDIO_ENABLED, audioEnabled);
        intent.putExtra(StreamActivity.EXTRA_AUTO_RECONNECT, autoReconnect);
        intent.putExtra(StreamActivity.EXTRA_P2P_SMART_OPT, p2pSmartOpt);
        intent.putExtra(StreamActivity.EXTRA_P2P_BITRATE_MBPS, p2pBitrateMbps);
        startActivityForResult(intent, REQ_STREAM);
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
