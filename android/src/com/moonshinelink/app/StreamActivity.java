package com.moonshinelink.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import com.limelight.LimeLog;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.nvstream.protocol.GameStreamHttp;
import com.moonshinelink.app.model.HostEndpoint;
import com.moonshinelink.app.net.NativeStreamClient;
import com.moonshinelink.app.net.StreamInputRouter;
import com.moonshinelink.app.net.WanDirectClient;
import com.moonshinelink.app.ui.DisplayScaleHelper;
import com.moonshinelink.app.ui.I18n;
import com.moonshinelink.app.ui.LiquidDropletBar;
import com.moonshinelink.app.ui.LiquidGlassDialog;
import com.moonshinelink.app.ui.StreamIcons;
import com.moonshinelink.app.ui.TogglePillView;
import com.moonshinelink.app.ui.VirtualButtonConfig;
import com.moonshinelink.app.ui.VirtualControlsOverlay;
import com.moonshinelink.app.ui.WindowsTrackpadEngine;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class StreamActivity extends Activity {
    public static final String EXTRA_ENDPOINT = "endpoint";
    public static final String EXTRA_QUALITY_LEVEL = "quality_level";
    public static final String EXTRA_WIDTH = "width";
    public static final String EXTRA_HEIGHT = "height";
    public static final String EXTRA_FPS = "fps";
    public static final String EXTRA_BITRATE = "bitrate";
    public static final String EXTRA_HEVC = "hevc";
    public static final String EXTRA_SCALE_MODE = "scale_mode";
    public static final String EXTRA_INPUT_MODE = "input_mode";
    public static final String EXTRA_SHOW_HUD = "show_hud";
    public static final String EXTRA_AUDIO_ENABLED = "audio_enabled";
    public static final String EXTRA_AUTO_RECONNECT = "auto_reconnect";
    public static final String EXTRA_P2P_SMART_OPT = "p2p_smart_opt";
    public static final String EXTRA_P2P_BITRATE_MBPS = "p2p_bitrate_mbps";

    public static final String KEY_LAST_VCONTROL_PROFILE = "last_vcontrol_profile";
    public static final String RESULT_OPEN_TRANSFER = "open_transfer_tab";

    // Display scale modes
    public static final int SCALE_STRETCH_FILL = 0; // 全屏铺满
    public static final int SCALE_CROP_FILL = 1;    // 裁剪满屏
    public static final int SCALE_FIT = 2;          // 等比适配

    // Touch / Trackpad input modes (触控板 | 原生多点)
    public static final int INPUT_TRACKPAD = 1;     // 触控板 (单指滑控指针 / 点击左键 / 双指滚轮与右键)
    public static final int INPUT_NATIVE_TOUCH = 2; // 原生多点触屏

    // Control panel pages
    private static final int PAGE_MAIN = 0;
    private static final int PAGE_DISPLAY = 1;
    private static final int PAGE_SECURITY = 2;
    private static final int PAGE_PERIPHERALS = 3;
    private static final int PAGE_MORE = 4;
    private static final int PAGE_SHORTCUTS = 5;
    private static final int PAGE_TRACKPAD = 6;

    // Toolbar display modes
    private static final int HIDE_NEVER = 0;      // 悬浮开关（常亮）
    private static final int HIDE_FADE_3S = 1;    // 悬浮开关（3秒淡出，默认）
    private static final int HIDE_COLLAPSE = 2;   // 极简边缘小条

    // Signature NovaLink Obsidian Titanium & Liquid Glass Palette (matches MainActivity v2.1.08d)
    private static final int COL_PANEL_BG       = 0xF2080C16;
    private static final int COL_RAIL_BG        = 0xEE060912;
    private static final int COL_CARD_BG        = 0xDC111829;
    private static final int COL_CARD_SUB       = 0xFF0D1424;
    private static final int COL_CARD_STROKE    = 0x36E8C684;
    private static final int COL_ACCENT_BLUE    = 0xFFE8C684;
    private static final int COL_ACCENT_TEAL    = 0xFF3FE3C5;
    private static final int COL_TEXT_PRIMARY   = 0xFFF8FAFC;
    private static final int COL_TEXT_SECONDARY = 0xFF94A3B8;
    private static final int COL_DIVIDER        = 0x16FFFFFF;

    private HostEndpoint endpoint;
    private String activeResolvedHost = "";
    private int requestedWidth = 2560;
    private int requestedHeight = 1440;
    private int requestedFps = 120;
    private int requestedBitrateKbps = 60000;
    private int phoneNativeW = 2400;
    private int phoneNativeH = 1080;

    // Effective runtime stream parameters
    private int width = 2560;
    private int height = 1440;
    private int fps = 120;
    private int bitrateKbps = 60000;
    private boolean useHevc = true;
    private int scaleMode = SCALE_STRETCH_FILL;
    private int inputMode = INPUT_TRACKPAD;
    private boolean exitingStream = false;
    private boolean showHud = true;
    private volatile boolean audioEnabled = true;
    private boolean autoReconnect = true;
    private boolean p2pSmartOpt = true;
    private int p2pBitrateMbps = 16;

    // New v3.1 remote control preferences (all persisted!)
    private boolean showMouseButtonsPad = false;
    private boolean customBitrateMode = false;
    private int qualityTier = 0; // 0=原画(4K), 1=高清(2K), 2=清晰(1080P), 3=流畅(720P)
    private int vddLockMode = 0; // 0=自动等比4K(推荐), 1=手机原生分辨率, 2=自定义虚拟屏分辨率
    private int customVddWidth = 3840;
    private int customVddHeight = 1728;
    private int phoneRawW = 2400;
    private int phoneRawH = 1080;
    private boolean hdrEnabled = false;
    private boolean trueColor444Enabled = false;
    private String preferredCodec = "auto"; // auto | av1 | hevc | h264
    private TextView lblVddModeVal;
    private TogglePillView swHdr10;
    private TogglePillView swTrueColor444;
    private TextView lblCodecVal;
    private TextView lblDisplayDpiVal;
    private int hostDpiScale = 100;
    private int preferredHostDpiScale = 0; // 0 = auto, 100..250 = persisted preference
    private boolean avoidCutout = false;
    private boolean lockHostOnExit = false;
    private boolean muteHostDuringStream = false;
    private boolean restoreHostAudioOnExit = true;
    private boolean privacyBlackScreen = false;
    private int toolbarHideMode = HIDE_FADE_3S;
    private boolean isPortraitMode = false;
    private int lastNonOffProfile = VirtualButtonConfig.PROFILE_FPS;
    private String pcDisplayName = "虚拟屏 1";

    private int reconnectAttempts = 0;
    private boolean restoringProfile = false;
    private long streamStartElapsedMs = 0L;
    private volatile long lastMeasuredRttMs = 0L;

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private VirtualControlsOverlay virtualControls;
    private TextView uuModeHudPill;
    private boolean rightClickModeOverride = false;
    private boolean rightClickPointerHeld = false;
    private volatile int lastHostCursorVisState = -1; // -1=unknown, 0=hidden/locked, 1=visible/unlocked
    private volatile boolean cursorUnlockedDebounced = false;
    private Runnable pendingAutoHideRunnable = null;
    private LinearLayout statusBox;
    private TextView statusOverlay;
    private LinearLayout errorActionsRow;
    private TextView hudTelemetryText;
    private EditText hiddenImeInput;

    // Right vertical quick dock (shown with panel) + compact draggable mini floating toggle + mouse pad
    private LinearLayout rightDockRail;
    private FrameLayout miniFloatToggle;
    private View dockHandleTab;
    private View dockOpTile;
    private LinearLayout mouseButtonsPad;
    private boolean dockCollapsed = false;
    private int qualityLevel = 0; // 0=原画, 1=高清, 2=清晰, 3=流畅
    private final LinearLayout[] mainQualTabs = new LinearLayout[4];
    private final TextView[] mainQualTvs = new TextView[4];
    private final View[] mainQualBars = new View[4];

    // Multi-level semi-transparent control panel (sits directly left of rightDockRail)
    private FrameLayout panelBackdrop;
    private FrameLayout panelContainer;
    private final View[] panelPages = new View[7];
    private int currentPanelPage = PAGE_MAIN;
    private boolean panelOpen = false;

    // Image 4 Replica: Subtle Top Status Strips + Dynamic Island + Attached Notched Frosted Drop-Down Panel
    private TextView topLeftConnStrip;
    private TextView topRightStatusStrip;
    private LinearLayout dynamicIslandPill;
    private TextView islandSpecLine;
    private FrameLayout islandDropdownBackdrop;
    private LinearLayout islandDropdownPanel;
    private boolean islandPanelOpen = false;
    private LiquidDropletBar.GoldResolutionSliderView islandResSlider;
    private LiquidDropletBar islandFpsFlowBar;
    private final TextView[] islandFpsBtns = new TextView[3];
    private TextView islandBtnHdr10;
    private TextView islandBtn444;
    private LiquidDropletBar islandInputFlowBar;
    private final TextView[] islandInputBtns = new TextView[2];
    private TextView islandBtnKeyStudio;
    private TextView islandBtnMore;
    private TextView islandFooterTelemetry;

    // Pro 3D Camera Control + Bidirectional Clipboard Sync
    private VirtualButtonConfig.Cam3dConfig cam3dConfig;
    private byte cam3dHeldMouseBtn = 0;
    private boolean cam3dDragActive = false;
    private boolean cam3dMoved = false;
    private boolean clipboardSyncEnabled = true;
    private TextView lblClipSyncSub;
    private volatile long lastRemoteClipSeq = -1L;
    private volatile String lastSyncedClipText = "";
    private volatile boolean isApplyingRemoteClip = false;
    private ClipboardManager.OnPrimaryClipChangedListener clipChangedListener;
    private android.net.wifi.WifiManager.WifiLock lowLatencyWifiLock;
    private final java.util.concurrent.ExecutorService clipExec = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "NovaLink-ClipSync");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final Runnable clipPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed.get()) return;
            // Skip periodic background clipboard RPC while actively playing in 3D/keymap game mode
            // so reliable game inputs and Wi-Fi latency NEVER contend with background polling!
            boolean gamingActive = virtualControls != null && virtualControls.getProfile() != VirtualButtonConfig.PROFILE_OFF;
            if (streamStarted.get() && clipboardSyncEnabled && !gamingActive) {
                pullClipboardFromPc(false);
            }
            mainHandler.postDelayed(this, 12000);
        }
    };
    private Runnable pendingMouseUpRunnable = null;
    private byte pendingMouseUpBtn = 0;

    // Live-bound widgets inside control panel
    private TextView lblMainStatusBanner;
    private LinearLayout tileSound;
    private ImageView ivSoundIcon;
    private TogglePillView swKeymap;
    private TextView lblKeymapSub;
    private final LinearLayout[] segInputTabs = new LinearLayout[2];
    private final TextView[] segInputTexts = new TextView[2];
    private final View[] segInputBars = new View[2];
    private TogglePillView swMouseButtons;
    private TextView lblRowDisplayHint;
    private TextView lblRowMoreHint;
    private TextView lblRowTrackpadHint;

    // Trackpad settings page widgets + engine + top-center gesture HUD
    private WindowsTrackpadEngine.TrackpadConfig trackpadConfig;
    private WindowsTrackpadEngine trackpadEngine;
    private TextView trackpadGestureHud;
    private Runnable hideGestureHudRunnable;
    private TextView lblTpSpeedVal;
    private SeekBar sbTpSpeed;
    private TogglePillView swTpAccel;
    private TogglePillView swTpTapClick;
    private LinearLayout trackpadDragQuickRow;
    private View trackpadDragQuickDivider;
    private final TextView[] mainDragModeBtns = new TextView[2];
    private TextView lblTpDragModeDesc;
    private final TextView[] tpDragModeBtns = new TextView[3];
    private TogglePillView swTpDragLock;
    private TogglePillView swTpTwoRight;
    private TogglePillView swTpBottomRight;
    private TogglePillView swTpScroll;
    private TextView lblTpScrollDir;
    private TogglePillView swTpInertia;
    private TogglePillView swTpPinch;
    private TextView lblTp3Swipe;
    private TextView lblTp3Tap;
    private TextView lblTp4Swipe;
    private TextView lblTp4Tap;
    private TogglePillView swTpHud;

    // Display page widgets
    private final LinearLayout[] fpsTabs = new LinearLayout[4];
    private final TextView[] fpsTexts = new TextView[4];
    private final View[] fpsBars = new View[4];
    private LinearLayout tabModePreset, tabModeCustom;
    private View barModePreset, barModeCustom;
    private LinearLayout presetTierRow;
    private LinearLayout customBitrateBox;
    private final LinearLayout[] tierTabs = new LinearLayout[4];
    private final TextView[] tierTitleTvs = new TextView[4];
    private final TextView[] tierSubTvs = new TextView[4];
    private final View[] tierBars = new View[4];
    private SeekBar sbCustomBitrate;
    private TextView lblCustomBitrateVal;
    private TextView lblTrafficEstimate;
    private TextView lblPcDisplayTitle;
    private TextView lblDisplayResVal;
    private TextView lblDisplayScaleVal;
    private TogglePillView swAvoidCutout;
    private Button btnApplyDisplayNow;
    private boolean displayConfigDirty = false;

    // Security page widgets
    private TogglePillView swLockOnExit;
    private TogglePillView swMuteHost;
    private TogglePillView swRestoreAudio;
    private TextView lblPrivacyState;

    // Peripherals page widgets
    private final Button[] profileBtns = new Button[VirtualButtonConfig.PROFILE_COUNT];
    private TextView lblDrawerSens;
    private TogglePillView swHapticFeedback;

    // More page widgets
    private TextView lblMoreNetRtt;
    private TogglePillView swSmartWanOpt;
    private TextView lblAutoHideVal;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean destroyed = new AtomicBoolean(false);
    private final AtomicBoolean streamStarted = new AtomicBoolean(false);
    private final AtomicBoolean releaseDisplaySent = new AtomicBoolean(false);
    private final AtomicInteger connectionGen = new AtomicInteger(0);
    private volatile AtomicBoolean activeConnectCancel = new AtomicBoolean(false);
    private volatile boolean isSwitchingStream = false;
    private volatile boolean displayPreparedOnce = false;
    private volatile android.net.ConnectivityManager.NetworkCallback networkHandoverCallback = null;
    private volatile String activeNetworkSignature = null;
    private volatile boolean networkCallbackPrimed = false;
    private Runnable pendingHandoverRunnable = null;
    private volatile NativeStreamClient nativeClient = null;
    private volatile WanDirectClient.UltraLinkSession activeUdpSession = null;
    private final AtomicInteger decodedFrameCounter = new AtomicInteger(0);
    private volatile boolean isWanPenetration = false;
    private volatile boolean isDirectP2pRoute = true;
    private volatile Thread releaseDisplayThread = null;
    private volatile String activeRouteTag = "⚡ LAN UDP";
    private volatile String activeRouteDetail = "局域网极速直连";
    private volatile int activeHttpPort = 47989;
    private volatile int activeHttpsPort = 47984;
    private volatile int activeCoordPort = 47991;
    private volatile int activeRtspPort = 48010;
    private volatile int activeCodecFlag = MoonBridge.VIDEO_FORMAT_H265;
    private volatile String activeCodecLabel = "HEVC";
    private volatile boolean activeHdrState = false;
    private volatile boolean active444State = false;
    private long lastBackPressMs = 0L;
    private OnBackInvokedCallback backInvokedCallback;
    private int cutoutSafeLeft = 0, cutoutSafeTop = 0, cutoutSafeRight = 0, cutoutSafeBottom = 0;
    private int monitorWidth = 0, monitorHeight = 0;
    private boolean orbDockedLeft = false;
    private int lastViewportW = 0, lastViewportH = 0;

    private final Runnable autoFadeDockRunnable = () -> {
        if (destroyed.get() || panelOpen) return;
        if (toolbarHideMode == HIDE_FADE_3S && miniFloatToggle != null) {
            miniFloatToggle.animate().alpha(0.38f).setDuration(300).start();
        } else if (toolbarHideMode == HIDE_COLLAPSE) {
            setDockCollapsed(true);
        }
    };

    private final CountDownLatch surfaceReadyLatch = new CountDownLatch(1);

    // Touch state
    private int bgPointerId = MotionEvent.INVALID_POINTER_ID;
    private float lastTouchX = 0f, lastTouchY = 0f;
    private float downX = 0f, downY = 0f;
    private float camRemX = 0f, camRemY = 0f;
    private long downTimeMs = 0L;
    private long lastTapUpTimeMs = 0L;
    private int maxPointerCount = 0;
    private float twoFingerLastY = 0f;
    private boolean directMouseLeftHeld = false;
    private boolean trackpadDragHeld = false;
    private Runnable pendingMouseDownRunnable = null;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(DisplayScaleHelper.wrapContext(newBase));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        isPortraitMode = (newConfig.orientation == Configuration.ORIENTATION_PORTRAIT);
        DisplayScaleHelper.sanitizeActivityMetrics(this);
        applyTrueFullscreen();
        if (rootLayout != null) {
            rootLayout.requestApplyInsets();
        }
        mainHandler.post(() -> {
            updateSurfaceLayout();
            updateOverlayLayoutsForViewport();
        });
    }

    // Native Android External Hardware Peripheral Support (USB-C / Bluetooth Mouse, Keyboard, Gamepad, Stylus)
    private com.moonshinelink.app.input.PeripheralInputManager peripheralManager;
    private boolean extMouseKeyboardEnabled = true;
    private boolean extGamepadEnabled = true;
    private boolean pointerCaptureLocked = false;
    private TextView tvPeripheralsSummary;
    private LinearLayout peripheralsDeviceListBox;
    private TogglePillView swExtKbMouse, swExtGamepad, swPointerCapture;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DisplayScaleHelper.sanitizeActivityMetrics(this);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            getWindow().setAttributes(lp);
            getWindow().setDecorFitsSystemWindows(false);
        } else if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        detectPhoneLandscapeResolution();
        I18n.init(this);

        if (Build.VERSION.SDK_INT >= 33) {
            endpoint = getIntent().getSerializableExtra(EXTRA_ENDPOINT, HostEndpoint.class);
        } else {
            endpoint = (HostEndpoint) getIntent().getSerializableExtra(EXTRA_ENDPOINT);
        }

        SharedPreferences sp = getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE);
        vddLockMode = Math.max(0, Math.min(2, sp.getInt("vdd_lock_mode", 0)));
        int[] def4k = computeAspectMatchedRes((double) phoneRawW / Math.max(1, phoneRawH), 3840, 2160);
        customVddWidth = align8Width(sp.getInt("custom_vdd_w", def4k[0]));
        customVddHeight = align8Height(sp.getInt("custom_vdd_h", def4k[1]));
        requestedFps = Math.max(30, Math.min(120, sp.getInt("stream_fps", 120)));
        fps = requestedFps;
        qualityLevel = Math.max(0, Math.min(3, getIntent().getIntExtra(EXTRA_QUALITY_LEVEL, sp.getInt("quality_level", 0))));
        qualityTier = qualityLevel;
        applyQualityLevelParams(qualityLevel);

        useHevc = getIntent().getBooleanExtra(EXTRA_HEVC, sp.getBoolean("prefer_hevc", true));
        scaleMode = Math.max(0, Math.min(2, sp.getInt("scale_mode", SCALE_STRETCH_FILL)));
        preferredHostDpiScale = sp.getInt("preferred_host_dpi", 0);
        if (preferredHostDpiScale >= 100 && preferredHostDpiScale <= 250) {
            hostDpiScale = preferredHostDpiScale;
        } else {
            preferredHostDpiScale = 0;
        }
        int rawInput = sp.getInt("input_mode", getIntent().getIntExtra(EXTRA_INPUT_MODE, INPUT_TRACKPAD));
        inputMode = (rawInput == INPUT_NATIVE_TOUCH) ? INPUT_NATIVE_TOUCH : INPUT_TRACKPAD;
        showHud = sp.getBoolean("show_hud", getIntent().getBooleanExtra(EXTRA_SHOW_HUD, true));
        audioEnabled = sp.getBoolean("audio_enabled", getIntent().getBooleanExtra(EXTRA_AUDIO_ENABLED, true));
        autoReconnect = getIntent().getBooleanExtra(EXTRA_AUTO_RECONNECT, sp.getBoolean("auto_reconnect", true));
        p2pSmartOpt = getIntent().getBooleanExtra(EXTRA_P2P_SMART_OPT, sp.getBoolean("p2p_smart_opt", true));
        extMouseKeyboardEnabled = sp.getBoolean("ext_kb_mouse_enabled", true);
        extGamepadEnabled = sp.getBoolean("ext_gamepad_enabled", true);
        p2pBitrateMbps = Math.max(4, Math.min(80,
                getIntent().getIntExtra(EXTRA_P2P_BITRATE_MBPS, sp.getInt("p2p_bitrate_mbps", 26))));

        showMouseButtonsPad = sp.getBoolean("show_mouse_buttons_pad", false);
        hdrEnabled = sp.getBoolean("stream_hdr10", false);
        trueColor444Enabled = sp.getBoolean("stream_truecolor_444", false);
        preferredCodec = sp.getString("stream_codec", "auto");
        customBitrateMode = sp.getBoolean("custom_bitrate_mode", false);
        if (customBitrateMode) {
            int savedKbps = sp.getInt("stream_bitrate_kbps", requestedBitrateKbps);
            requestedBitrateKbps = Math.max(4000, Math.min(250000, savedKbps));
            bitrateKbps = requestedBitrateKbps;
        }
        avoidCutout = sp.getBoolean("avoid_cutout", false);
        lockHostOnExit = sp.getBoolean("lock_host_on_exit", false);
        muteHostDuringStream = sp.getBoolean("mute_host_during_stream", false);
        restoreHostAudioOnExit = sp.getBoolean("restore_host_audio_on_exit", true);
        toolbarHideMode = sp.getInt("toolbar_hide_mode", HIDE_FADE_3S);
        String savedActiveSchemeId = VirtualButtonConfig.loadActiveSchemeId(this);
        int defaultLastNonOff = !savedActiveSchemeId.isEmpty()
                ? VirtualButtonConfig.PROFILE_CUSTOM : VirtualButtonConfig.PROFILE_FPS;
        lastNonOffProfile = sp.getInt("last_non_off_profile", defaultLastNonOff);
        if (lastNonOffProfile <= VirtualButtonConfig.PROFILE_OFF || lastNonOffProfile >= VirtualButtonConfig.PROFILE_COUNT) {
            lastNonOffProfile = defaultLastNonOff;
        }
        trackpadConfig = WindowsTrackpadEngine.TrackpadConfig.load(sp);
        initTrackpadEngine();

        if (endpoint == null) {
            finish();
            return;
        }

        registerPredictiveBackGuard();
        requestDisplayRefreshRate(fps);
        buildUi();
        I18n.localizeViewTree(rootLayout);

        // Restore last used virtual controls profile silently without overwriting remembered inputMode
        if (virtualControls != null && trackpadConfig != null) {
            virtualControls.setCameraSensitivity(trackpadConfig.cursorSpeed);
        }
        int savedProfile = sp.getInt(KEY_LAST_VCONTROL_PROFILE, VirtualButtonConfig.PROFILE_OFF);
        if (savedProfile > VirtualButtonConfig.PROFILE_OFF && savedProfile < VirtualButtonConfig.PROFILE_COUNT) {
            lastNonOffProfile = savedProfile;
            restoringProfile = true;
            virtualControls.setProfile(savedProfile);
            virtualControls.refreshLayoutPositions();
            if (virtualControls.getCam3dConfig() != null) {
                cam3dConfig = virtualControls.getCam3dConfig().copy();
            }
            restoringProfile = false;
        }

        refreshAllPanelWidgets();
        applyTrueFullscreen();
        scheduleDockAutoHide();
        startConnectionWorker();
    }

    private void detectPhoneLandscapeResolution() {
        try {
            int rw, rh;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Rect b = getWindowManager().getMaximumWindowMetrics().getBounds();
                rw = b.width(); rh = b.height();
            } else {
                android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                getWindowManager().getDefaultDisplay().getRealMetrics(dm);
                rw = dm.widthPixels; rh = dm.heightPixels;
            }
            int rawW = Math.max(rw, rh);
            int rawH = Math.min(rw, rh);
            if (rawW >= 640 && rawH >= 360) {
                phoneRawW = rawW;
                phoneRawH = rawH;
            }
            double aspect = (double) phoneRawW / Math.max(1, phoneRawH);
            int cappedH = Math.min(phoneRawH, 1440);
            phoneNativeH = align8Height(cappedH);
            phoneNativeW = align8Width((int) Math.round(phoneNativeH * aspect));
        } catch (Throwable ignored) {}
    }

    /**
     * Computes exact 8-aligned dimensions fitting inside (maxW x maxH) while strictly preserving aspect ratio.
     * Example: 20:9 phone (2400x1080) -> 4K=3840x1728, 2K=2560x1152, 1080P=1920x864, 720P=1280x576 (ZERO stretch, ZERO black bars!).
     */
    private static int[] computeAspectMatchedRes(double aspect, int maxW, int maxH) {
        if (Double.isNaN(aspect) || Double.isInfinite(aspect) || aspect < 0.5 || aspect > 4.0) {
            aspect = 16.0 / 9.0;
        }
        double boxAsp = (double) maxW / Math.max(1, maxH);
        int w, h;
        if (aspect >= boxAsp) {
            w = Math.max(640, Math.min(maxW, (maxW / 8) * 8));
            h = Math.max(360, Math.min(maxH, ((int) Math.round(w / aspect) / 8) * 8));
        } else {
            h = Math.max(360, Math.min(maxH, (maxH / 8) * 8));
            w = Math.max(640, Math.min(maxW, ((int) Math.round(h * aspect) / 8) * 8));
        }
        return new int[] { w, h };
    }

    private int[] resolveLockedVirtualDisplayRes() {
        double phoneAsp = (double) Math.max(640, phoneRawW) / Math.max(360, phoneRawH);
        if (vddLockMode == 2 && customVddWidth >= 640 && customVddHeight >= 360) {
            return new int[] { align8Width(customVddWidth), align8Height(customVddHeight) };
        }
        if (vddLockMode == 1) {
            return new int[] { align8Width(phoneNativeW), align8Height(phoneNativeH) };
        }
        // Default Mode 0: Auto Phone Aspect-Matched 4K Virtual Display (ZERO black bars & ZERO stretching!)
        return computeAspectMatchedRes(phoneAsp, 3840, 2160);
    }

    private double getActiveDisplayAspect() {
        if (vddLockMode == 2 && customVddWidth >= 640 && customVddHeight >= 360) {
            return (double) customVddWidth / customVddHeight;
        }
        if (monitorWidth >= 640 && monitorHeight >= 360) {
            return (double) monitorWidth / monitorHeight;
        }
        return (double) Math.max(640, phoneRawW) / Math.max(360, phoneRawH);
    }

    /**
     * 4 Standardized Quality Presets (Resolution + Bitrate ONLY — NEVER overwrites independent FPS!):
     *   0 = 原画 (4K 等比满屏 · 80 Mbps)
     *   1 = 高清 (2K 等比满屏 · 35 Mbps)
     *   2 = 清晰 (1080P 等比满屏 · 18 Mbps)
     *   3 = 流畅 (720P 等比低延迟 · 8 Mbps)
     */
    private void applyQualityLevelParams(int level) {
        qualityLevel = Math.max(0, Math.min(3, level));
        qualityTier = qualityLevel;
        double aspect = getActiveDisplayAspect();
        int[] dims;
        int targetKbps;
        switch (qualityLevel) {
            case 0: // 原画 (4K)
                dims = computeAspectMatchedRes(aspect, 3840, 2160);
                targetKbps = 80000;
                break;
            case 1: // 高清 (2K)
                dims = computeAspectMatchedRes(aspect, 2560, 1440);
                targetKbps = 35000;
                break;
            case 2: // 清晰 (1080P)
                dims = computeAspectMatchedRes(aspect, 1920, 1080);
                targetKbps = 18000;
                break;
            default: // 流畅 (720P)
                dims = computeAspectMatchedRes(aspect, 1280, 720);
                targetKbps = 8000;
                break;
        }
        requestedWidth = align8Width(dims[0]);
        requestedHeight = align8Height(dims[1]);
        if (!customBitrateMode) {
            requestedBitrateKbps = targetKbps;
        }
        width = requestedWidth;
        height = requestedHeight;
        requestedFps = Math.max(30, Math.min(120, requestedFps));
        fps = requestedFps;
        bitrateKbps = requestedBitrateKbps;
    }

    private static String qualityLevelLabel(int level) {
        switch (level) {
            case 0: return "原画";
            case 1: return "高清";
            case 2: return "清晰";
            default: return "流畅";
        }
    }

    private void persistStreamPreferences() {
        persistStreamPreferences(false);
    }

    private void persistStreamPreferences(boolean syncCommit) {
        try {
            if (virtualControls != null && virtualControls.getProfile() > VirtualButtonConfig.PROFILE_OFF) {
                lastNonOffProfile = virtualControls.getProfile();
            }
            SharedPreferences.Editor ed = getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE).edit();
            ed.putInt("input_mode", inputMode);
            ed.putInt("scale_mode", scaleMode);
            ed.putBoolean("show_hud", showHud);
            ed.putBoolean("audio_enabled", audioEnabled);
            ed.putBoolean("p2p_smart_opt", p2pSmartOpt);
            ed.putBoolean("show_mouse_buttons_pad", showMouseButtonsPad);
            ed.putBoolean("custom_bitrate_mode", customBitrateMode);
            ed.putInt("quality_level", qualityLevel);
            ed.putInt("quality_tier", qualityTier);
            ed.putInt("stream_fps", requestedFps);
            ed.putInt("stream_bitrate_kbps", requestedBitrateKbps);
            ed.putBoolean("avoid_cutout", avoidCutout);
            ed.putInt("vdd_lock_mode", vddLockMode);
            ed.putInt("custom_vdd_w", customVddWidth);
            ed.putInt("custom_vdd_h", customVddHeight);
            ed.putInt("preferred_host_dpi", preferredHostDpiScale);
            ed.putBoolean("stream_hdr10", hdrEnabled);
            ed.putBoolean("stream_truecolor_444", trueColor444Enabled);
            ed.putString("stream_codec", preferredCodec);
            ed.putBoolean("lock_host_on_exit", lockHostOnExit);
            ed.putBoolean("mute_host_during_stream", muteHostDuringStream);
            ed.putBoolean("restore_host_audio_on_exit", restoreHostAudioOnExit);
            ed.putInt("toolbar_hide_mode", toolbarHideMode);
            ed.putInt("last_non_off_profile", lastNonOffProfile);
            if (virtualControls != null) {
                ed.putInt(KEY_LAST_VCONTROL_PROFILE, virtualControls.getProfile());
            }
            if (syncCommit) ed.commit(); else ed.apply();
            if (trackpadConfig != null) {
                trackpadConfig.save(getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE));
            }
        } catch (Throwable ignored) {}
    }

    private void registerPredictiveBackGuard() {
        if (Build.VERSION.SDK_INT >= 33) {
            backInvokedCallback = this::handleBackAction;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCallback);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBackAction();
    }

    private void handleBackAction() {
        if (virtualControls != null && virtualControls.dismissStudioModalIfOpen()) {
            return;
        }
        if (virtualControls != null && virtualControls.isEditMode()) {
            virtualControls.setEditMode(false);
            Toast.makeText(this, "已保存虚拟按键布局", Toast.LENGTH_SHORT).show();
            return;
        }
        if (islandPanelOpen) {
            setIslandPanelOpen(false);
            return;
        }
        if (panelOpen) {
            if (currentPanelPage != PAGE_MAIN) {
                showPanelPage(PAGE_MAIN);
            } else {
                setPanelOpen(false);
            }
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackPressMs < 1800) {
            exitStreamGracefully(false);
        } else {
            lastBackPressMs = now;
            Toast.makeText(this, "再滑一次返回将退出远程桌面", Toast.LENGTH_SHORT).show();
        }
    }

    @SuppressWarnings("deprecation")
    private void exitStreamGracefully(boolean openTransferTab) {
        if (exitingStream) return;
        exitingStream = true;
        isSwitchingStream = false;
        if (virtualControls != null) virtualControls.persistCurrentLayout();
        persistStreamPreferences(true);
        if (!activeResolvedHost.isEmpty()) {
            if (streamStarted.get()) {
                if (muteHostDuringStream && restoreHostAudioOnExit) {
                    sendHostRemoteAction("unmute", false);
                }
                if (lockHostOnExit) {
                    sendHostRemoteAction("lock", false);
                }
            }
            notifyPcReleaseDisplayOnce("user_exit");
        }
        if (openTransferTab) {
            Intent res = new Intent();
            res.putExtra(RESULT_OPEN_TRANSFER, true);
            setResult(RESULT_OK, res);
        }
        if (rootLayout != null) {
            rootLayout.animate().cancel();
            rootLayout.animate()
                    .alpha(0f).scaleX(0.96f).scaleY(0.96f)
                    .setDuration(150)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator())
                    .withEndAction(() -> {
                        finish();
                        overridePendingTransition(R.anim.page_fade_in, R.anim.page_slide_out_right);
                    }).start();
        } else {
            finish();
            overridePendingTransition(R.anim.page_fade_in, R.anim.page_slide_out_right);
        }
    }

    private void notifyPcReleaseDisplayOnce(final String reason) {
        if (!releaseDisplaySent.compareAndSet(false, true)) return;
        final NativeStreamClient ncRef = nativeClient;
        final String host = activeResolvedHost;
        final int cPort = activeCoordPort;
        final boolean isWan = isWanPenetration;
        final String auth = (endpoint != null && endpoint.auth != null) ? endpoint.auth : "";
        Thread t = new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("auth", auth);
                body.put("reason", reason);
                if (ncRef != null) {
                    NativeStreamClient.RpcResult res = ncRef.callRpc("/api/v1/release-display", body, 1800);
                    if (res != null && res.status == 200) return;
                }
                if (!isWan && !host.isEmpty()) {
                    String url = "http://" + GameStreamHttp.formatUrlHost(host) + ":" + cPort + "/api/v1/release-display";
                    GameStreamHttp.postJson(url, body.toString(), 2500);
                }
            } catch (Throwable ignored) {}
        }, "MoonShine-ReleaseVdd");
        releaseDisplayThread = t;
        t.start();
    }

    private static int align8Width(int v) {
        int clamped = Math.max(640, v);
        return (clamped / 8) * 8;
    }

    private static int align8Height(int v) {
        int clamped = Math.max(480, v);
        return (clamped / 8) * 8;
    }

    private void acquireLowLatencyWifiLock() {
        try {
            if (lowLatencyWifiLock == null) {
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = (Build.VERSION.SDK_INT >= 29)
                            ? android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    lowLatencyWifiLock = wm.createWifiLock(mode, "NovaLink:LowLatencyStream");
                    lowLatencyWifiLock.setReferenceCounted(false);
                }
            }
            if (lowLatencyWifiLock != null && !lowLatencyWifiLock.isHeld()) {
                lowLatencyWifiLock.acquire();
            }
        } catch (Throwable ignored) {}
    }

    private void releaseLowLatencyWifiLock() {
        try {
            if (lowLatencyWifiLock != null && lowLatencyWifiLock.isHeld()) {
                lowLatencyWifiLock.release();
            }
        } catch (Throwable ignored) {}
    }

    private void registerLiveNetworkHandoverCallback() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null || networkHandoverCallback != null) return;
            activeNetworkSignature = buildNetworkSignature(cm, cm.getActiveNetwork());
            networkCallbackPrimed = false;

            android.net.ConnectivityManager.NetworkCallback cb = new android.net.ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(android.net.Network network) {
                    handleDefaultNetworkChange(cm, network, true);
                }

                @Override
                public void onCapabilitiesChanged(android.net.Network network, android.net.NetworkCapabilities caps) {
                    handleDefaultNetworkChange(cm, network, false);
                }

                @Override
                public void onLost(android.net.Network network) {
                    if (destroyed.get()) return;
                    mainHandler.post(() -> {
                        if (destroyed.get()) return;
                        android.net.Network cur = cm.getActiveNetwork();
                        if (cur == null) {
                            setStatus("网络已断开，等待 Wi-Fi / 移动网络恢复后自动重连...");
                        } else {
                            handleDefaultNetworkChange(cm, cur, true);
                        }
                    });
                }
            };
            networkHandoverCallback = cb;
            cm.registerDefaultNetworkCallback(cb);
        } catch (Throwable ignored) {}
    }

    private void unregisterLiveNetworkHandoverCallback() {
        try {
            if (pendingHandoverRunnable != null) {
                mainHandler.removeCallbacks(pendingHandoverRunnable);
                pendingHandoverRunnable = null;
            }
            android.net.ConnectivityManager.NetworkCallback cb = networkHandoverCallback;
            networkHandoverCallback = null;
            if (cb != null) {
                android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(cb);
            }
        } catch (Throwable ignored) {}
    }

    private static String buildNetworkSignature(android.net.ConnectivityManager cm, android.net.Network net) {
        if (cm == null || net == null) return "none";
        try {
            android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            String transport = "other";
            if (caps != null) {
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) transport = "wifi";
                else if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) transport = "cell";
                else if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) transport = "eth";
            }
            return net.getNetworkHandle() + ":" + transport;
        } catch (Throwable ignored) {
            return String.valueOf(net.hashCode());
        }
    }

    private void handleDefaultNetworkChange(android.net.ConnectivityManager cm, android.net.Network net, boolean forceCheck) {
        if (destroyed.get() || net == null) return;
        final String newSig = buildNetworkSignature(cm, net);
        if (!networkCallbackPrimed) {
            networkCallbackPrimed = true;
            if (activeNetworkSignature == null || "none".equals(activeNetworkSignature)) {
                activeNetworkSignature = newSig;
            }
            if (newSig.equals(activeNetworkSignature)) return;
        }
        if (newSig.equals(activeNetworkSignature) && !forceCheck) return;
        if (newSig.equals(activeNetworkSignature) && streamStarted.get()) return;

        activeNetworkSignature = newSig;
        final boolean toWifi = newSig.endsWith(":wifi");
        final boolean toCell = newSig.endsWith(":cell");
        final String netName = toWifi ? "Wi-Fi" : (toCell ? "移动网络" : "新网络");

        mainHandler.post(() -> {
            if (destroyed.get()) return;
            if (pendingHandoverRunnable != null) {
                mainHandler.removeCallbacks(pendingHandoverRunnable);
            }
            setStatus("检测到切换至 " + netName + "，正在无缝迁移串流...");
            pendingHandoverRunnable = () -> {
                pendingHandoverRunnable = null;
                if (!destroyed.get()) {
                    reconnectAttempts = 0;
                    restartStreamNow(true, "已切换至 " + netName + "，正在无缝重连...");
                }
            };
            // Brief 450ms settle window so Android finishes updating default route / IPv4 / IPv6 addresses
            mainHandler.postDelayed(pendingHandoverRunnable, 450);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        acquireLowLatencyWifiLock();
        registerLiveNetworkHandoverCallback();
        DisplayScaleHelper.sanitizeActivityMetrics(this);
        applyTrueFullscreen();
    }

    @Override
    protected void onPause() {
        unregisterLiveNetworkHandoverCallback();
        releaseLowLatencyWifiLock();
        if (trackpadEngine != null) trackpadEngine.reset(true);
        if (virtualControls != null) {
            virtualControls.releaseAll();
            virtualControls.persistCurrentLayout();
        }
        persistStreamPreferences(true);
        super.onPause();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        int vis = isInPictureInPictureMode ? View.GONE : View.VISIBLE;
        if (rightDockRail != null) rightDockRail.setVisibility(panelOpen && !isInPictureInPictureMode ? View.VISIBLE : View.GONE);
        if (miniFloatToggle != null) miniFloatToggle.setVisibility(!panelOpen && !dockCollapsed && !isInPictureInPictureMode ? View.VISIBLE : View.GONE);
        if (dockHandleTab != null) dockHandleTab.setVisibility(!panelOpen && dockCollapsed && !isInPictureInPictureMode ? View.VISIBLE : View.GONE);
        if (hudTelemetryText != null) hudTelemetryText.setVisibility(View.GONE);
        if (topLeftConnStrip != null) topLeftConnStrip.setVisibility(showHud && !isInPictureInPictureMode ? View.VISIBLE : View.GONE);
        if (topRightStatusStrip != null) topRightStatusStrip.setVisibility(showHud && !isInPictureInPictureMode ? View.VISIBLE : View.GONE);
        if (dynamicIslandPill != null) dynamicIslandPill.setVisibility(!isInPictureInPictureMode && (virtualControls == null || !virtualControls.isEditMode()) ? View.VISIBLE : View.GONE);
        if (mouseButtonsPad != null) mouseButtonsPad.setVisibility(showMouseButtonsPad && !isInPictureInPictureMode ? View.VISIBLE : View.GONE);
        if (virtualControls != null) virtualControls.setVisibility(vis);
        if (isInPictureInPictureMode) {
            if (trackpadEngine != null) trackpadEngine.reset(true);
            setIslandPanelOpen(false);
            setPanelOpen(false);
        }
        mainHandler.post(this::updateSurfaceLayout);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyTrueFullscreen();
            updateSurfaceLayout();
        }
    }

    @Override
    public void onPointerCaptureChanged(boolean hasCapture) {
        super.onPointerCaptureChanged(hasCapture);
        pointerCaptureLocked = hasCapture;
        if (!hasCapture && peripheralManager != null) {
            peripheralManager.releaseGamepadInputs();
        }
    }

    @SuppressWarnings("deprecation")
    private void applyTrueFullscreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                getWindow().setDecorFitsSystemWindows(false);
                WindowInsetsController ctrl = getWindow().getInsetsController();
                if (ctrl != null) {
                    ctrl.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } catch (Throwable ignored) {}
        } else {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @SuppressWarnings("deprecation")
    private void requestDisplayRefreshRate(int targetFps) {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.preferredRefreshRate = (float) targetFps;
            Display display = Build.VERSION.SDK_INT >= 30 ? getDisplay() : getWindowManager().getDefaultDisplay();
            if (display != null) {
                Display.Mode current = display.getMode();
                Display.Mode best = current;
                float bestDiff = Math.abs(current.getRefreshRate() - targetFps);
                for (Display.Mode m : display.getSupportedModes()) {
                    if (m.getPhysicalWidth() == current.getPhysicalWidth()
                            && m.getPhysicalHeight() == current.getPhysicalHeight()) {
                        float diff = Math.abs(m.getRefreshRate() - targetFps);
                        if (diff < bestDiff || (m.getRefreshRate() >= targetFps && best.getRefreshRate() < targetFps)) {
                            best = m;
                            bestDiff = diff;
                        }
                    }
                }
                lp.preferredDisplayModeId = best.getModeId();
            }
            getWindow().setAttributes(lp);
        } catch (Throwable ignored) {}
    }

    private void applySurfaceFrameRate(Surface surface) {
        if (surface == null || !surface.isValid()) return;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                surface.setFrameRate((float) fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
            } catch (Throwable ignored) {}
        }
    }

    private void updateSurfaceLayout() {
        if (rootLayout == null || surfaceView == null) return;
        int fullW = rootLayout.getWidth();
        int fullH = rootLayout.getHeight();
        if (fullW <= 0 || fullH <= 0) return;

        int padL = avoidCutout ? cutoutSafeLeft : 0;
        int padT = avoidCutout ? cutoutSafeTop : 0;
        int padR = avoidCutout ? cutoutSafeRight : 0;
        int padB = avoidCutout ? cutoutSafeBottom : 0;
        int rw = Math.max(100, fullW - padL - padR);
        int rh = Math.max(100, fullH - padT - padB);

        int aspectW = (monitorWidth > 0 && monitorHeight > 0) ? monitorWidth : width;
        int aspectH = (monitorWidth > 0 && monitorHeight > 0) ? monitorHeight : height;
        boolean hasValidAspect = aspectW > 0 && aspectH > 0;
        boolean orientationMismatch = hasValidAspect && ((aspectW > aspectH) != (rw > rh));
        // Auto-protect aspect ratio when rotating to portrait while streaming a landscape desktop (or vice versa)
        int effectiveScaleMode = (scaleMode == SCALE_STRETCH_FILL && orientationMismatch)
                ? SCALE_FIT
                : scaleMode;

        int targetW;
        int targetH;
        if (effectiveScaleMode == SCALE_STRETCH_FILL || !hasValidAspect) {
            targetW = rw;
            targetH = rh;
        } else if (effectiveScaleMode == SCALE_CROP_FILL) {
            double streamAspect = (double) aspectW / (double) aspectH;
            double screenAspect = (double) rw / (double) rh;
            if (screenAspect > streamAspect) {
                targetW = rw;
                targetH = (int) Math.round(rw / streamAspect);
            } else {
                targetH = rh;
                targetW = (int) Math.round(rh * streamAspect);
            }
        } else {
            double streamAspect = (double) aspectW / (double) aspectH;
            double screenAspect = (double) rw / (double) rh;
            if (screenAspect > streamAspect) {
                targetH = rh;
                targetW = (int) Math.round(rh * streamAspect);
            } else {
                targetW = rw;
                targetH = (int) Math.round(rw / streamAspect);
            }
        }

        boolean useMatchParent = !avoidCutout && effectiveScaleMode == SCALE_STRETCH_FILL;
        int desiredW = useMatchParent ? ViewGroup.LayoutParams.MATCH_PARENT : Math.max(1, targetW);
        int desiredH = useMatchParent ? ViewGroup.LayoutParams.MATCH_PARENT : Math.max(1, targetH);
        int desiredL = avoidCutout ? padL : 0;
        int desiredT = avoidCutout ? padT : 0;
        int desiredR = avoidCutout ? padR : 0;
        int desiredB = avoidCutout ? padB : 0;

        ViewGroup.LayoutParams rawLp = surfaceView.getLayoutParams();
        if (rawLp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams cur = (FrameLayout.LayoutParams) rawLp;
            if (cur.width == desiredW && cur.height == desiredH
                    && cur.gravity == Gravity.CENTER
                    && cur.leftMargin == desiredL && cur.topMargin == desiredT
                    && cur.rightMargin == desiredR && cur.bottomMargin == desiredB) {
                return;
            }
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(desiredW, desiredH, Gravity.CENTER);
        lp.leftMargin = desiredL;
        lp.topMargin = desiredT;
        lp.rightMargin = desiredR;
        lp.bottomMargin = desiredB;
        surfaceView.setLayoutParams(lp);
    }

    /**
     * Keeps HUD, control drawer, right dock rail, floating orb, and mouse pad cleanly inside
     * safe viewport bounds whenever rotating between landscape and portrait or receiving new cutout insets.
     */
    private void updateOverlayLayoutsForViewport() {
        if (rootLayout == null) return;
        int fullW = rootLayout.getWidth();
        int fullH = rootLayout.getHeight();
        if (fullW <= 0 || fullH <= 0) return;

        boolean sizeChanged = (fullW != lastViewportW || fullH != lastViewportH);
        lastViewportW = fullW;
        lastViewportH = fullH;

        if (hudTelemetryText != null && hudTelemetryText.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) hudTelemetryText.getLayoutParams();
            int wantL = dp(12) + cutoutSafeLeft;
            int wantT = dp(10) + cutoutSafeTop;
            if (lp.leftMargin != wantL || lp.topMargin != wantT) {
                lp.leftMargin = wantL;
                lp.topMargin = wantT;
                hudTelemetryText.setLayoutParams(lp);
            }
        }
        if (topLeftConnStrip != null && topLeftConnStrip.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) topLeftConnStrip.getLayoutParams();
            int wantL = dp(14) + cutoutSafeLeft;
            int wantT = dp(10) + cutoutSafeTop;
            if (lp.leftMargin != wantL || lp.topMargin != wantT) {
                lp.leftMargin = wantL;
                lp.topMargin = wantT;
                topLeftConnStrip.setLayoutParams(lp);
            }
        }
        if (topRightStatusStrip != null && topRightStatusStrip.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) topRightStatusStrip.getLayoutParams();
            int wantR = dp(14) + cutoutSafeRight;
            int wantT = dp(10) + cutoutSafeTop;
            if (lp.rightMargin != wantR || lp.topMargin != wantT) {
                lp.rightMargin = wantR;
                lp.topMargin = wantT;
                topRightStatusStrip.setLayoutParams(lp);
            }
        }
        if (dynamicIslandPill != null && dynamicIslandPill.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) dynamicIslandPill.getLayoutParams();
            int wantT = dp(8) + cutoutSafeTop;
            if (lp.topMargin != wantT) {
                lp.topMargin = wantT;
                dynamicIslandPill.setLayoutParams(lp);
            }
        }
        if (islandDropdownPanel != null && islandDropdownPanel.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) islandDropdownPanel.getLayoutParams();
            int wantW = Math.min(dp(356), Math.max(dp(260), fullW - cutoutSafeLeft - cutoutSafeRight - dp(24)));
            int wantT = dp(58) + cutoutSafeTop;
            if (lp.width != wantW || lp.topMargin != wantT) {
                lp.width = wantW;
                lp.topMargin = wantT;
                islandDropdownPanel.setLayoutParams(lp);
            }
        }

        if (trackpadGestureHud != null && trackpadGestureHud.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) trackpadGestureHud.getLayoutParams();
            int wantT = dp(18) + cutoutSafeTop;
            if (lp.topMargin != wantT) {
                lp.topMargin = wantT;
                trackpadGestureHud.setLayoutParams(lp);
            }
        }

        if (uuModeHudPill != null && uuModeHudPill.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) uuModeHudPill.getLayoutParams();
            int wantT = dp(12) + cutoutSafeTop;
            if (lp.topMargin != wantT) {
                lp.topMargin = wantT;
                uuModeHudPill.setLayoutParams(lp);
            }
        }

        int railW = dp(58);
        if (rightDockRail != null) {
            int padTop = dp(10) + cutoutSafeTop;
            int padBot = dp(10) + cutoutSafeBottom;
            if (rightDockRail.getPaddingTop() != padTop || rightDockRail.getPaddingBottom() != padBot) {
                rightDockRail.setPadding(dp(2), padTop, dp(2), padBot);
            }
            if (rightDockRail.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) rightDockRail.getLayoutParams();
                if (lp.width != railW || lp.rightMargin != cutoutSafeRight) {
                    lp.width = railW;
                    lp.rightMargin = cutoutSafeRight;
                    rightDockRail.setLayoutParams(lp);
                }
            }
        }

        if (panelContainer != null) {
            if (panelContainer.getPaddingTop() != cutoutSafeTop || panelContainer.getPaddingBottom() != cutoutSafeBottom) {
                panelContainer.setPadding(0, cutoutSafeTop, 0, cutoutSafeBottom);
            }
            if (panelContainer.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panelContainer.getLayoutParams();
                int wantW = Math.min(dp(316), Math.max(dp(220), fullW - railW - cutoutSafeRight - dp(20)));
                int wantR = railW + cutoutSafeRight;
                if (lp.width != wantW || lp.rightMargin != wantR) {
                    lp.width = wantW;
                    lp.rightMargin = wantR;
                    panelContainer.setLayoutParams(lp);
                }
            }
        }

        if (miniFloatToggle != null) {
            int orbW = miniFloatToggle.getWidth() > 0 ? miniFloatToggle.getWidth() : dp(40);
            int orbH = miniFloatToggle.getHeight() > 0 ? miniFloatToggle.getHeight() : dp(40);
            float minTx = -Math.max(0f, fullW - orbW - dp(20) - cutoutSafeLeft - cutoutSafeRight);
            float targetTx = orbDockedLeft ? minTx : 0f;
            float curTx = miniFloatToggle.getTranslationX();
            if (sizeChanged || curTx < minTx || curTx > 0f) {
                miniFloatToggle.animate().cancel();
                miniFloatToggle.setTranslationX(targetTx);
            }
            float maxTy = Math.max(0f, fullH * 0.5f - orbH * 0.5f - Math.max(cutoutSafeTop, cutoutSafeBottom) - dp(12));
            float curTy = miniFloatToggle.getTranslationY();
            float clampedTy = Math.max(-maxTy, Math.min(maxTy, curTy));
            if (Math.abs(clampedTy - curTy) > 0.5f) {
                miniFloatToggle.setTranslationY(clampedTy);
            }
        }

        if (mouseButtonsPad != null && sizeChanged) {
            mouseButtonsPad.setTranslationX(0f);
            mouseButtonsPad.setTranslationY(0f);
        }

        if (virtualControls != null && sizeChanged) {
            virtualControls.refreshLayoutPositions();
        }
    }

    // ==================== BUILD FLAGSHIP STREAMING UI ====================

    private void buildUi() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);
        rootLayout.setFitsSystemWindows(false);
        rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 28) {
                DisplayCutout dc = insets.getDisplayCutout();
                int newL = dc != null ? dc.getSafeInsetLeft() : 0;
                int newT = dc != null ? dc.getSafeInsetTop() : 0;
                int newR = dc != null ? dc.getSafeInsetRight() : 0;
                int newB = dc != null ? dc.getSafeInsetBottom() : 0;
                if (newL != cutoutSafeLeft || newT != cutoutSafeTop
                        || newR != cutoutSafeRight || newB != cutoutSafeBottom) {
                    cutoutSafeLeft = newL;
                    cutoutSafeTop = newT;
                    cutoutSafeRight = newR;
                    cutoutSafeBottom = newB;
                    mainHandler.post(() -> {
                        updateSurfaceLayout();
                        updateOverlayLayoutsForViewport();
                    });
                }
            }
            return Build.VERSION.SDK_INT >= 30 ? WindowInsets.CONSUMED : insets;
        });
        rootLayout.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                mainHandler.post(() -> {
                    updateSurfaceLayout();
                    updateOverlayLayoutsForViewport();
                });
            }
        });

        // 1. Hardware Video Surface
        surfaceView = new SurfaceView(this);
        surfaceView.setFocusable(true);
        surfaceView.setFocusableInTouchMode(true);
        if (Build.VERSION.SDK_INT >= 24) {
            surfaceView.setPointerIcon(android.view.PointerIcon.getSystemIcon(this, android.view.PointerIcon.TYPE_NULL));
        }
        if (Build.VERSION.SDK_INT >= 26) {
            surfaceView.setOnCapturedPointerListener((v, ev) ->
                    streamStarted.get() && peripheralManager != null && peripheralManager.handleCapturedPointerEvent(ev));
        }
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                applySurfaceFrameRate(holder.getSurface());
                surfaceReadyLatch.countDown();
                NativeStreamClient nc = nativeClient;
                if (nc != null && nc.isConnected()) {
                    nc.onSurfaceAvailable(holder.getSurface());
                }
            }
            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                applySurfaceFrameRate(holder.getSurface());
                surfaceReadyLatch.countDown();
                NativeStreamClient nc = nativeClient;
                if (nc != null && nc.isConnected()) {
                    nc.onSurfaceAvailable(holder.getSurface());
                }
            }
            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                NativeStreamClient nc = nativeClient;
                if (nc != null) {
                    nc.onSurfaceDestroyed();
                }
            }
        });
        rootLayout.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        rootLayout.setMotionEventSplittingEnabled(true);

        // 2. Pro Multi-Touch Virtual Controls Overlay (hosts bgTouchReceiver at Child 0 so 3D camera + virtual buttons work simultaneously!)
        cam3dConfig = VirtualButtonConfig.loadCam3dConfig(this);
        clipboardSyncEnabled = getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE).getBoolean("clipboard_auto_sync", true);
        setupTwoWayClipboardSync();

        virtualControls = new VirtualControlsOverlay(this);
        if (Build.VERSION.SDK_INT >= 24) {
            virtualControls.setPointerIcon(android.view.PointerIcon.getSystemIcon(this, android.view.PointerIcon.TYPE_NULL));
        }
        virtualControls.setBackgroundTouchListener((v, event) -> handleRootTouch(event));
        setupExternalPeripherals();
        virtualControls.setOnProfileStateListener(new VirtualControlsOverlay.OnProfileStateListener() {
            @Override
            public void onProfileChanged(int profile, boolean prefersCameraSlide) {
                if (profile > VirtualButtonConfig.PROFILE_OFF) {
                    lastNonOffProfile = profile;
                } else {
                    if (pendingAutoHideRunnable != null) {
                        mainHandler.removeCallbacks(pendingAutoHideRunnable);
                        pendingAutoHideRunnable = null;
                    }
                    if (cam3dDragActive) {
                        if (cam3dHeldMouseBtn != 0 && streamStarted.get()) {
                            StreamInputRouter.sendMouseButton((byte) 0x08, cam3dHeldMouseBtn);
                        }
                        cam3dHeldMouseBtn = 0;
                        cam3dDragActive = false;
                        bgPointerId = MotionEvent.INVALID_POINTER_ID;
                    }
                    rightClickModeOverride = false;
                    cursorUnlockedDebounced = false;
                    if (virtualControls != null) virtualControls.setAutoHiddenByCursor(false);
                }
                sync3dCursorProbeState();
                if (!restoringProfile) {
                    persistStreamPreferences(true);
                }
                refreshAllPanelWidgets();
            }

            @Override
            public void onEditModeChanged(boolean editing) {
                if (editing) {
                    if (pendingAutoHideRunnable != null) {
                        mainHandler.removeCallbacks(pendingAutoHideRunnable);
                        pendingAutoHideRunnable = null;
                    }
                    cursorUnlockedDebounced = false;
                    setIslandPanelOpen(false);
                    setPanelOpen(false);
                }
                if (dynamicIslandPill != null) dynamicIslandPill.setVisibility(editing ? View.GONE : View.VISIBLE);
                if (miniFloatToggle != null) miniFloatToggle.setVisibility(!editing && !panelOpen && !dockCollapsed ? View.VISIBLE : View.GONE);
                if (dockHandleTab != null) dockHandleTab.setVisibility(!editing && !panelOpen && dockCollapsed ? View.VISIBLE : View.GONE);
                refreshAllPanelWidgets();
            }

            @Override
            public void onCam3dConfigChanged(VirtualButtonConfig.Cam3dConfig cfg) {
                cam3dConfig = cfg;
                if (cfg != null && (!cfg.enabled || !cfg.autoHideKeys)) {
                    if (pendingAutoHideRunnable != null) {
                        mainHandler.removeCallbacks(pendingAutoHideRunnable);
                        pendingAutoHideRunnable = null;
                    }
                    cursorUnlockedDebounced = false;
                    if (virtualControls != null) virtualControls.setAutoHiddenByCursor(false);
                }
                sync3dCursorProbeState();
            }
        });
        virtualControls.setOnFunctionActionListener(new VirtualControlsOverlay.OnFunctionActionListener() {
            @Override
            public void onOpenSoftKeyboard() {
                toggleSoftKeyboard();
            }

            @Override
            public void onMagnifierChanged(boolean active, float normX, float normY) {
                if (surfaceView == null) return;
                if (active) {
                    float px = Math.max(0f, Math.min(surfaceView.getWidth(), normX * surfaceView.getWidth()));
                    float py = Math.max(0f, Math.min(surfaceView.getHeight(), normY * surfaceView.getHeight()));
                    surfaceView.setPivotX(px);
                    surfaceView.setPivotY(py);
                    surfaceView.animate().scaleX(2.0f).scaleY(2.0f).setDuration(90).start();
                } else {
                    surfaceView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(120).start();
                }
            }

            @Override
            public void onRightClickModeChanged(boolean active) {
                rightClickModeOverride = active;
                if (!active && rightClickPointerHeld && streamStarted.get()) {
                    rightClickPointerHeld = false;
                    StreamInputRouter.sendMouseButton((byte) 0x08, (byte) 0x03);
                }
            }

            @Override
            public void onScreenTap(float normX, float normY, boolean rightClick, boolean down) {
                if (!streamStarted.get() || surfaceView == null) return;
                int svW = Math.max(1, surfaceView.getWidth());
                int svH = Math.max(1, surfaceView.getHeight());
                int rx = Math.max(0, Math.min(svW, Math.round(normX * svW)));
                int ry = Math.max(0, Math.min(svH, Math.round(normY * svH)));
                if (down) {
                    StreamInputRouter.sendMousePosition((short) rx, (short) ry, (short) svW, (short) svH);
                }
                StreamInputRouter.sendMouseButton(down ? (byte) 0x07 : (byte) 0x08, rightClick ? (byte) 0x03 : (byte) 0x01);
            }

            @Override
            public void onSchemeChanged(VirtualButtonConfig.KeymapScheme scheme) {
                if (scheme != null) {
                    lastNonOffProfile = VirtualButtonConfig.PROFILE_CUSTOM;
                    if (scheme.cam3d != null) {
                        cam3dConfig = scheme.cam3d.copy();
                    }
                }
                if (pendingAutoHideRunnable != null) {
                    mainHandler.removeCallbacks(pendingAutoHideRunnable);
                    pendingAutoHideRunnable = null;
                }
                cursorUnlockedDebounced = false;
                if (virtualControls != null) virtualControls.setAutoHiddenByCursor(false);
                sync3dCursorProbeState();
                persistStreamPreferences(true);
                refreshAllPanelWidgets();
            }
        });
        rootLayout.addView(virtualControls, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Compact HUD pill for UU Function Keys (Magnifier / Right-Click Mode)
        uuModeHudPill = new TextView(this);
        uuModeHudPill.setTextColor(Color.WHITE);
        uuModeHudPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        uuModeHudPill.setTypeface(null, Typeface.BOLD);
        uuModeHudPill.setPadding(dp(14), dp(6), dp(14), dp(6));
        GradientDrawable hudBg = new GradientDrawable();
        hudBg.setColor(0xDD1E2231);
        hudBg.setCornerRadius(dp(16));
        hudBg.setStroke(dp(1), 0xFFF5DAA2);
        uuModeHudPill.setBackground(hudBg);
        uuModeHudPill.setVisibility(View.GONE);
        uuModeHudPill.setOnClickListener(v -> {
            if (lastHostCursorVisState == 1 && cam3dConfig != null && cam3dConfig.enabled
                    && virtualControls != null && virtualControls.getProfile() != VirtualButtonConfig.PROFILE_OFF) {
                DisplayScaleHelper.vibrateTick(v, this, false);
                if (pendingAutoHideRunnable != null) {
                    mainHandler.removeCallbacks(pendingAutoHideRunnable);
                    pendingAutoHideRunnable = null;
                }
                lastHostCursorVisState = 0;
                cursorUnlockedDebounced = false;
                StreamInputRouter.sendTouchEvent(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f, 0f, 0f, (short) 0);
                virtualControls.setAutoHiddenByCursor(false);
                showUuModeHud(rightClickModeOverride ? "🖱 右键模式已开启" : null);
                showTrackpadGesturePill("◎ 已手动恢复 3D 视角与虚拟按键");
            }
        });
        FrameLayout.LayoutParams uuHudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        uuHudLp.topMargin = dp(12);
        rootLayout.addView(uuModeHudPill, uuHudLp);

        // 3. Hidden IME EditText for soft keyboard input
        hiddenImeInput = new EditText(this);
        hiddenImeInput.setAlpha(0f);
        hiddenImeInput.setBackgroundColor(Color.TRANSPARENT);
        hiddenImeInput.setTextColor(Color.TRANSPARENT);
        hiddenImeInput.setCursorVisible(false);
        hiddenImeInput.addTextChangedListener(new TextWatcher() {
            private boolean clearing = false;
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (clearing || !streamStarted.get()) return;
                String txt = s.toString();
                if (!txt.isEmpty()) {
                    clearing = true;
                    StreamInputRouter.sendUtf8Text(txt);
                    s.clear();
                    clearing = false;
                }
            }
        });
        rootLayout.addView(hiddenImeInput, new FrameLayout.LayoutParams(1, 1));

        // 4. Minimal Top-Left Monospace Telemetry HUD (Original First Version — clean, zero clutter box)
        hudTelemetryText = new TextView(this);
        hudTelemetryText.setTypeface(Typeface.MONOSPACE);
        hudTelemetryText.setTextColor(0xDDF8FAFC);
        hudTelemetryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        hudTelemetryText.setLineSpacing(dp(1.5f), 1f);
        hudTelemetryText.setShadowLayer(dp(2.5f), 0f, dp(1f), 0xCC000000);
        hudTelemetryText.setText("00:00:00\n连接中...");
        hudTelemetryText.setClickable(false);
        hudTelemetryText.setFocusable(false);
        hudTelemetryText.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        hudLp.leftMargin = dp(12);
        hudLp.topMargin = dp(10);
        rootLayout.addView(hudTelemetryText, hudLp);

        // 4b. Translucent Top-Center Windows Trackpad Gesture Feedback Pill (non-interactive)
        trackpadGestureHud = new TextView(this);
        trackpadGestureHud.setTextColor(Color.WHITE);
        trackpadGestureHud.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        trackpadGestureHud.setTypeface(null, Typeface.BOLD);
        trackpadGestureHud.setBackground(roundedBg(0xDD0D1017, 18, 0x663FE3C5));
        trackpadGestureHud.setPadding(dp(14), dp(6), dp(14), dp(6));
        trackpadGestureHud.setClickable(false);
        trackpadGestureHud.setFocusable(false);
        trackpadGestureHud.setVisibility(View.GONE);
        FrameLayout.LayoutParams ghLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        ghLp.topMargin = dp(18);
        rootLayout.addView(trackpadGestureHud, ghLp);

        // 5. Floating Draggable Mouse Quick Buttons Pad ("显示鼠标按键")
        buildFloatingMousePad();

        // 6. Centered Clean Frosted Status & Retry Box
        statusBox = new LinearLayout(this);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        statusBox.setGravity(Gravity.CENTER_HORIZONTAL);
        statusBox.setBackground(roundedBg(0xEB131823, 18, 0x443FE3C5));
        statusBox.setPadding(dp(24), dp(18), dp(24), dp(18));

        statusOverlay = new TextView(this);
        statusOverlay.setText("正在极速并发探测最佳连接通道...");
        statusOverlay.setTextColor(COL_TEXT_PRIMARY);
        statusOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        statusOverlay.setGravity(Gravity.CENTER);
        statusBox.addView(statusOverlay);

        errorActionsRow = new LinearLayout(this);
        errorActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        errorActionsRow.setGravity(Gravity.CENTER);
        errorActionsRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams erLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        erLp.topMargin = dp(14);
        Button btnRetry = makeCompactPillBtn("重新连接", true, v -> restartStreamNow());
        Button btnBack = makeCompactPillBtn("返回首页", false, v -> exitStreamGracefully(false));
        LinearLayout.LayoutParams bGap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bGap.leftMargin = dp(10);
        errorActionsRow.addView(btnRetry);
        errorActionsRow.addView(btnBack, bGap);
        statusBox.addView(errorActionsRow, erLp);

        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        stLp.leftMargin = dp(32);
        stLp.rightMargin = dp(32);
        rootLayout.addView(statusBox, stLp);

        // 6b. Image 4 Replica: Subtle Top Status Strips + Frosted Dynamic Island + Notched Drop-Down Panel
        buildDynamicIslandOverlay();

        // 7. Multi-Level Translucent Control Panel + Right Edge Quick Dock Rail
        buildControlPanelSystem();
        buildRightQuickDockRail();

        setContentView(rootLayout);
        rootLayout.setAlpha(0f);
        rootLayout.animate().alpha(1f).setDuration(200)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        startHudAndRttLoop();
    }

    private void buildFloatingMousePad() {
        mouseButtonsPad = new LinearLayout(this);
        mouseButtonsPad.setOrientation(LinearLayout.HORIZONTAL);
        mouseButtonsPad.setGravity(Gravity.CENTER_VERTICAL);
        mouseButtonsPad.setBackground(roundedBg(0xD0161C27, 14, 0x2EFFFFFF));
        mouseButtonsPad.setPadding(dp(6), dp(6), dp(6), dp(6));
        mouseButtonsPad.setVisibility(showMouseButtonsPad ? View.VISIBLE : View.GONE);

        // Subtle drag handle on the left
        View dragGrip = new View(this);
        dragGrip.setBackground(roundedBg(0x6694A3B8, 3, 0));
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(dp(4), dp(22));
        gLp.leftMargin = dp(3);
        gLp.rightMargin = dp(6);
        mouseButtonsPad.addView(dragGrip, gLp);

        mouseButtonsPad.addView(makeHoldMouseBtn("左键", (byte) 0x01));
        mouseButtonsPad.addView(makeHoldMouseBtn("中键", (byte) 0x02));
        mouseButtonsPad.addView(makeHoldMouseBtn("右键", (byte) 0x03));
        mouseButtonsPad.addView(makeScrollMouseBtn("滚轮↑", (short) 120));
        mouseButtonsPad.addView(makeScrollMouseBtn("滚轮↓", (short) -120));

        // Allow dragging the mouse button bar freely
        dragGrip.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy, ox, oy;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    sx = e.getRawX(); sy = e.getRawY();
                    ox = mouseButtonsPad.getTranslationX(); oy = mouseButtonsPad.getTranslationY();
                    return true;
                } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    mouseButtonsPad.setTranslationX(ox + (e.getRawX() - sx));
                    mouseButtonsPad.setTranslationY(oy + (e.getRawY() - sy));
                    return true;
                }
                return true;
            }
        });

        FrameLayout.LayoutParams mpLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        mpLp.leftMargin = dp(18);
        mpLp.bottomMargin = dp(18);
        rootLayout.addView(mouseButtonsPad, mpLp);
    }

    private TextView makeHoldMouseBtn(String label, final byte mouseBtn) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(COL_TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedBg(0xFF283040, 10, 0x22FFFFFF));
        tv.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(5);
        tv.setLayoutParams(lp);
        tv.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                DisplayScaleHelper.vibrateTick(v, this, false);
                tv.setBackground(makeAccentGradient(10));
                if (streamStarted.get()) StreamInputRouter.sendMouseButton((byte) 0x07, mouseBtn);
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                tv.setBackground(roundedBg(0xFF283040, 10, 0x22FFFFFF));
                if (streamStarted.get()) StreamInputRouter.sendMouseButton((byte) 0x08, mouseBtn);
                return true;
            }
            return true;
        });
        return tv;
    }

    private TextView makeScrollMouseBtn(String label, final short delta) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(0xFFCBD5E1);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedBg(0xFF212734, 10, 0x1EFFFFFF));
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(4);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            if (streamStarted.get()) StreamInputRouter.sendMouseHighResScroll(delta);
        });
        return tv;
    }

    // ==================== RIGHT VERTICAL QUICK DOCK RAIL ====================

    private void buildRightQuickDockRail() {
        rightDockRail = new LinearLayout(this);
        rightDockRail.setOrientation(LinearLayout.VERTICAL);
        rightDockRail.setGravity(Gravity.CENTER);
        GradientDrawable railBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xDA101B33, 0xE2080E1E});
        rightDockRail.setBackground(railBg);
        rightDockRail.setPadding(dp(2), dp(10), dp(2), dp(10));

        // Left luminous liquid-glass specular divider on the dock rail
        LinearLayout railWrapper = new LinearLayout(this);
        railWrapper.setOrientation(LinearLayout.HORIZONTAL);
        View hairline = new View(this);
        hairline.setBackgroundColor(0x46FFFFFF);
        railWrapper.addView(hairline, new LinearLayout.LayoutParams(dp(1f), ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout btnCol = new LinearLayout(this);
        btnCol.setOrientation(LinearLayout.VERTICAL);
        btnCol.setGravity(Gravity.CENTER);

        dockOpTile = makeDockRailItem(StreamIcons.SLIDERS, "操作", v -> {
            wakeDockRail();
            if (panelOpen) {
                setPanelOpen(false);
            } else {
                showPanelPage(PAGE_MAIN);
                setPanelOpen(true);
            }
        });
        View dockKb = makeDockRailItem(StreamIcons.KEYBOARD, "键盘", v -> {
            wakeDockRail();
            toggleSoftKeyboard();
        });
        View dockDesk = makeDockRailItem(StreamIcons.DESKTOP, "显示桌面", v -> {
            wakeDockRail();
            sendShortcut((short) 0x44, (byte) 0x08); // Win + D
            Toast.makeText(this, "已发送 显示桌面 (Win+D)", Toast.LENGTH_SHORT).show();
        });
        View dockWins = makeDockRailItem(StreamIcons.WINDOWS, "所有窗口", v -> {
            wakeDockRail();
            sendShortcut((short) 0x09, (byte) 0x08); // Win + Tab
            Toast.makeText(this, "已打开 任务视图 (Win+Tab)", Toast.LENGTH_SHORT).show();
        });

        LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        btnCol.addView(dockOpTile, itemLp);
        btnCol.addView(dockKb, itemLp);
        btnCol.addView(dockDesk, itemLp);
        btnCol.addView(dockWins, itemLp);

        railWrapper.addView(btnCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        rightDockRail.addView(railWrapper, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams railLp = new FrameLayout.LayoutParams(
                dp(58), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        // Hidden by default so the stream is 100% unobstructed fullscreen; revealed smoothly with the Control Panel!
        rightDockRail.setVisibility(View.GONE);
        rootLayout.addView(rightDockRail, railLp);

        // Compact Draggable Liquid-Glass Floating Orb (tap to open Control Panel + Quick Dock; drag & snap to edge)
        miniFloatToggle = new FrameLayout(this);
        GradientDrawable ftBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xD81B2E52, 0xDC0B1428});
        ftBg.setShape(GradientDrawable.OVAL);
        ftBg.setStroke(dp(1.4f), 0x993FE3C5);
        miniFloatToggle.setBackground(ftBg);
        miniFloatToggle.setElevation(0f);

        ImageView ftIv = new ImageView(this);
        ftIv.setImageDrawable(StreamIcons.create(StreamIcons.SLIDERS, 0xFFF8FAFC, dp(19)));
        miniFloatToggle.addView(ftIv, new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER));

        miniFloatToggle.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY, startTx, startTy;
            boolean dragging = false;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        wakeDockRail();
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startTx = v.getTranslationX();
                        startTy = v.getTranslationY();
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downRawX;
                        float dy = e.getRawY() - downRawY;
                        if (Math.hypot(dx, dy) > dp(7)) dragging = true;
                        if (dragging) {
                            v.setTranslationX(startTx + dx);
                            v.setTranslationY(startTy + dy);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (!dragging && e.getActionMasked() == MotionEvent.ACTION_UP) {
                            DisplayScaleHelper.vibrateTick(v, StreamActivity.this, false);
                            showPanelPage(PAGE_MAIN);
                            setPanelOpen(true);
                        } else if (dragging && rootLayout != null) {
                            // Snap smoothly to nearest left/right edge
                            int rw = rootLayout.getWidth();
                            int rh = rootLayout.getHeight();
                            float cx = v.getX() + v.getWidth() * 0.5f;
                            orbDockedLeft = (cx < rw * 0.5f);
                            float minTx = -Math.max(0f, rw - v.getWidth() - dp(20) - cutoutSafeLeft - cutoutSafeRight);
                            float targetTx = orbDockedLeft ? minTx : 0f;
                            float maxTy = Math.max(0f, rh * 0.5f - v.getHeight() * 0.5f - Math.max(cutoutSafeTop, cutoutSafeBottom) - dp(12));
                            float clampedTy = Math.max(-maxTy, Math.min(maxTy, v.getTranslationY()));
                            v.animate().translationX(targetTx).translationY(clampedTy).setDuration(180).start();
                            scheduleDockAutoHide();
                        }
                        return true;
                }
                return true;
            }
        });
        FrameLayout.LayoutParams ftLp = new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END | Gravity.CENTER_VERTICAL);
        ftLp.rightMargin = dp(10);
        rootLayout.addView(miniFloatToggle, ftLp);

        // Ultra-slim edge capsule tab when user explicitly chooses "边缘小条" mode
        dockHandleTab = new View(this);
        GradientDrawable tabBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xCCE8C684, 0xCC3FE3C5});
        tabBg.setCornerRadii(new float[]{dp(6), dp(6), 0, 0, 0, 0, dp(6), dp(6)});
        dockHandleTab.setBackground(tabBg);
        dockHandleTab.setVisibility(View.GONE);
        dockHandleTab.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            setDockCollapsed(false);
            showPanelPage(PAGE_MAIN);
            setPanelOpen(true);
        });
        FrameLayout.LayoutParams tabLp = new FrameLayout.LayoutParams(dp(6), dp(54), Gravity.END | Gravity.CENTER_VERTICAL);
        rootLayout.addView(dockHandleTab, tabLp);
    }

    private LinearLayout makeDockRailItem(int iconKind, String label, View.OnClickListener listener) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(dp(2), dp(6), dp(2), dp(6));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, 0xFFE2E8F0, dp(22)));
        col.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(0xFFCBD5E1);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(4);
        col.addView(tv, tLp);

        col.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            listener.onClick(v);
        });
        return col;
    }

    private void wakeDockRail() {
        mainHandler.removeCallbacks(autoFadeDockRunnable);
        if (dockCollapsed) setDockCollapsed(false);
        if (miniFloatToggle != null) miniFloatToggle.animate().alpha(1f).setDuration(140).start();
        scheduleDockAutoHide();
    }

    private void scheduleDockAutoHide() {
        mainHandler.removeCallbacks(autoFadeDockRunnable);
        if (!panelOpen && toolbarHideMode != HIDE_NEVER) {
            mainHandler.postDelayed(autoFadeDockRunnable, 3200);
        }
    }

    private void setDockCollapsed(boolean collapsed) {
        dockCollapsed = collapsed;
        if (!panelOpen) {
            if (miniFloatToggle != null) miniFloatToggle.setVisibility(collapsed ? View.GONE : View.VISIBLE);
            if (dockHandleTab != null) dockHandleTab.setVisibility(collapsed ? View.VISIBLE : View.GONE);
        }
    }

    // ==================== IMAGE 4 DYNAMIC ISLAND & NOTCHED FROSTED DROP-DOWN ====================

    private void buildDynamicIslandOverlay() {
        String hostTitle = (endpoint != null && endpoint.hostName != null && !endpoint.hostName.trim().isEmpty())
                ? endpoint.hostName.trim()
                : (endpoint != null ? endpoint.displayCode() : "Workstation-Pro");

        // 1. Subtle Top-Left Connection Strip (Image 4 exact style)
        topLeftConnStrip = new TextView(this);
        topLeftConnStrip.setText("✦ NovaLink  |  已连接 (主机: " + hostTitle + ")");
        topLeftConnStrip.setTextColor(0xECF8FAFC);
        topLeftConnStrip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        topLeftConnStrip.setTypeface(null, Typeface.BOLD);
        topLeftConnStrip.setShadowLayer(dp(3f), 0f, dp(1f), 0xCC000000);
        topLeftConnStrip.setClickable(false);
        topLeftConnStrip.setFocusable(false);
        topLeftConnStrip.setVisibility(showHud ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams tlLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tlLp.leftMargin = dp(14);
        tlLp.topMargin = dp(10);
        rootLayout.addView(topLeftConnStrip, tlLp);

        // 2. Subtle Top-Right Battery + Signal + Latency Strip (Image 4 exact style)
        topRightStatusStrip = new TextView(this);
        topRightStatusStrip.setText("🔋 " + readDeviceBatteryPct() + "%   📶 -- ms");
        topRightStatusStrip.setTextColor(0xECF8FAFC);
        topRightStatusStrip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        topRightStatusStrip.setTypeface(null, Typeface.BOLD);
        topRightStatusStrip.setShadowLayer(dp(3f), 0f, dp(1f), 0xCC000000);
        topRightStatusStrip.setClickable(false);
        topRightStatusStrip.setFocusable(false);
        topRightStatusStrip.setVisibility(showHud ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams trLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        trLp.rightMargin = dp(14);
        trLp.topMargin = dp(10);
        rootLayout.addView(topRightStatusStrip, trLp);

        // 3. Backdrop for tapping outside Notched Panel to close
        islandDropdownBackdrop = new FrameLayout(this);
        islandDropdownBackdrop.setBackgroundColor(0x28000000);
        islandDropdownBackdrop.setVisibility(View.GONE);
        islandDropdownBackdrop.setOnClickListener(v -> setIslandPanelOpen(false));
        rootLayout.addView(islandDropdownBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 4. Attached Notched Frosted Glass Drop-Down Panel ("画质与流控设置 | Stream & Video Settings")
        islandDropdownPanel = new LinearLayout(this);
        islandDropdownPanel.setOrientation(LinearLayout.VERTICAL);
        islandDropdownPanel.setBackground(new LiquidDropletBar.NotchedFrostedPanelDrawable(this));
        islandDropdownPanel.setPadding(dp(16), dp(20), dp(16), dp(14));
        islandDropdownPanel.setClickable(true);
        islandDropdownPanel.setVisibility(View.GONE);
        islandDropdownPanel.setClipChildren(false);
        islandDropdownPanel.setClipToPadding(false);

        // Panel Header Row
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleCn = new TextView(this);
        titleCn.setText("画质与流控设置");
        titleCn.setTextColor(0xFFF8FAFC);
        titleCn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        titleCn.setTypeface(null, Typeface.BOLD);
        TextView titleEn = new TextView(this);
        titleEn.setText("  |  Stream & Video Settings");
        titleEn.setTextColor(0xB8CBD5E1);
        titleEn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        headRow.addView(titleCn);
        headRow.addView(titleEn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnCollapse = new TextView(this);
        btnCollapse.setText("⌃");
        btnCollapse.setTextColor(0xD8E2E8F0);
        btnCollapse.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        btnCollapse.setPadding(dp(8), dp(2), dp(2), dp(2));
        btnCollapse.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            setIslandPanelOpen(false);
        });
        headRow.addView(btnCollapse);
        islandDropdownPanel.addView(headRow);

        // Glowing Champagne-Gold Discrete Resolution Slider (720P — 1080P — 2K — 4K 原画)
        islandResSlider = new LiquidDropletBar.GoldResolutionSliderView(this);
        islandResSlider.setSelectedStop(Math.max(0, Math.min(3, 3 - qualityLevel)), false);
        islandResSlider.setOnStopSelectedListener(stopIdx -> {
            int targetLevel = Math.max(0, Math.min(3, 3 - stopIdx));
            if (qualityLevel != targetLevel || displayConfigDirty) {
                applyQualityLevelParams(targetLevel);
                displayConfigDirty = false;
                persistStreamPreferences();
                refreshAllPanelWidgets();
                applyLiveReconfig(null);
            }
        });
        LinearLayout.LayoutParams sliderLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        sliderLp.topMargin = dp(8);
        islandDropdownPanel.addView(islandResSlider, sliderLp);

        // Recessed Dark Capsule FPS Flow Bar (60Hz | 90Hz | 120Hz) with Cyan Liquid Water-Droplet Flow
        islandFpsFlowBar = new LiquidDropletBar(this, true, true);
        islandFpsFlowBar.setBackground(roundedBg(0x8A1A202A, 20, 0x3AFFFFFF));
        islandFpsFlowBar.setPadding(dp(3), dp(3), dp(3), dp(3));
        final int[] islandFpsVals = { 60, 90, 120 };
        final String[] islandFpsLabels = { "60Hz", "90Hz", "↻ 120Hz" };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            final int targetFps = islandFpsVals[i];
            TextView tv = new TextView(this);
            tv.setText(islandFpsLabels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(6), dp(8), dp(6), dp(8));
            tv.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                animateDropletPress(v);
                islandFpsFlowBar.selectIndex(idx, true);
                if (requestedFps != targetFps) {
                    requestedFps = targetFps;
                    fps = targetFps;
                    displayConfigDirty = false;
                    requestDisplayRefreshRate(requestedFps);
                    persistStreamPreferences();
                    refreshAllPanelWidgets();
                    applyLiveReconfig(null);
                }
            });
            islandFpsBtns[i] = tv;
            islandFpsFlowBar.addItem(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        LinearLayout.LayoutParams fpsBarLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fpsBarLp.topMargin = dp(8);
        islandDropdownPanel.addView(islandFpsFlowBar, fpsBarLp);

        // Row 1: HDR10 (Gold Water Droplet) | 真彩 4:4:4 (Cyan Water Droplet)
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        islandBtnHdr10 = makeIslandDropletPill("☀  HDR10", v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            animateDropletPress(v);
            hdrEnabled = !hdrEnabled;
            if (hdrEnabled && trueColor444Enabled) trueColor444Enabled = false;
            persistStreamPreferences();
            refreshAllPanelWidgets();
            applyLiveReconfig(null);
        });
        islandBtn444 = makeIslandDropletPill("◐  真彩 4:4:4", v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            animateDropletPress(v);
            trueColor444Enabled = !trueColor444Enabled;
            if (trueColor444Enabled && hdrEnabled) hdrEnabled = false;
            persistStreamPreferences();
            refreshAllPanelWidgets();
            applyLiveReconfig(null);
        });
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        c1.rightMargin = dp(8);
        row1.addView(islandBtnHdr10, c1);
        row1.addView(islandBtn444, new LinearLayout.LayoutParams(0, dp(40), 1f));
        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1Lp.topMargin = dp(10);
        islandDropdownPanel.addView(row1, r1Lp);

        // Row 2: 精密触控板 | 原生多点 (LiquidDropletBar with flowing cyan water-droplet bridge!)
        islandInputFlowBar = new LiquidDropletBar(this, true, true);
        islandInputFlowBar.setBackground(roundedBg(0x881A202A, 20, 0x35FFFFFF));
        islandInputFlowBar.setPadding(dp(3), dp(3), dp(3), dp(3));
        final String[] inpLabels = { "👆 精密触控板", "👆 原生多点" };
        final int[] inpModes = { INPUT_TRACKPAD, INPUT_NATIVE_TOUCH };
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            final int targetMode = inpModes[i];
            TextView tv = new TextView(this);
            tv.setText(inpLabels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(6), dp(9), dp(6), dp(9));
            tv.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                animateDropletPress(v);
                islandInputFlowBar.selectIndex(idx, true);
                if (trackpadEngine != null) trackpadEngine.reset(true);
                inputMode = targetMode;
                persistStreamPreferences();
                refreshAllPanelWidgets();
                if (targetMode == INPUT_TRACKPAD && streamStarted.get()) {
                    StreamInputRouter.sendTrackpadMove((short) 1, (short) 0);
                    StreamInputRouter.sendTrackpadMove((short) -1, (short) 0);
                }
            });
            islandInputBtns[i] = tv;
            islandInputFlowBar.addItem(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = dp(8);
        islandDropdownPanel.addView(islandInputFlowBar, r2Lp);

        // Row 3: 虚拟按键工作室 (Cyan Water Droplet) | 更多高级面板 (Gold Water Droplet)
        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        islandBtnKeyStudio = makeIslandDropletPill("⌨  虚拟按键工作室", v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            animateDropletPress(v);
            setIslandPanelOpen(false);
            if (virtualControls != null) {
                if (virtualControls.getProfile() == VirtualButtonConfig.PROFILE_OFF) {
                    virtualControls.setProfile(lastNonOffProfile);
                }
                virtualControls.setEditMode(true);
            }
        });
        islandBtnMore = makeIslandDropletPill("⚙  全部控制面板", v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            animateDropletPress(v);
            setIslandPanelOpen(false);
            setPanelOpen(true);
        });
        LinearLayout.LayoutParams c3 = new LinearLayout.LayoutParams(0, dp(40), 1.12f);
        c3.rightMargin = dp(8);
        row3.addView(islandBtnKeyStudio, c3);
        row3.addView(islandBtnMore, new LinearLayout.LayoutParams(0, dp(40), 0.88f));
        LinearLayout.LayoutParams r3Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r3Lp.topMargin = dp(8);
        islandDropdownPanel.addView(row3, r3Lp);

        // Footer Telemetry Line (Image 4 exact style)
        islandFooterTelemetry = new TextView(this);
        islandFooterTelemetry.setText("LAN UDP · 0.0 Mbps · 0% 丢包 · UltraLink v8.0");
        islandFooterTelemetry.setTextColor(0x9ECBD5E1);
        islandFooterTelemetry.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        islandFooterTelemetry.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ftLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ftLp.topMargin = dp(11);
        islandDropdownPanel.addView(islandFooterTelemetry, ftLp);

        FrameLayout.LayoutParams dropLp = new FrameLayout.LayoutParams(
                dp(352), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        dropLp.topMargin = dp(58);
        rootLayout.addView(islandDropdownPanel, dropLp);

        // 5. Top-Center Frosted Dynamic Island Capsule (Image 4 exact 2-line floating pill)
        dynamicIslandPill = new LinearLayout(this);
        dynamicIslandPill.setOrientation(LinearLayout.VERTICAL);
        dynamicIslandPill.setGravity(Gravity.CENTER);
        GradientDrawable islandBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{ 0xE0282E38, 0xEC161B23 });
        islandBg.setCornerRadius(dp(26));
        islandBg.setStroke(dp(1.4f), 0x82FFFFFF);
        dynamicIslandPill.setBackground(islandBg);
        dynamicIslandPill.setPadding(dp(22), dp(6), dp(22), dp(7));
        dynamicIslandPill.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            animateDropletPress(v);
            setIslandPanelOpen(!islandPanelOpen);
        });

        TextView islandTitle = new TextView(this);
        islandTitle.setText("✦ NovaLink");
        islandTitle.setTextColor(0xFFF8FAFC);
        islandTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        islandTitle.setTypeface(null, Typeface.BOLD);
        islandTitle.setGravity(Gravity.CENTER);
        dynamicIslandPill.addView(islandTitle);

        islandSpecLine = new TextView(this);
        islandSpecLine.setText("4K · 120fps · --ms · HEVC");
        islandSpecLine.setTextColor(0xDCE8EEF7);
        islandSpecLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        islandSpecLine.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        islandSpecLine.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slLp.topMargin = dp(1);
        dynamicIslandPill.addView(islandSpecLine, slLp);

        FrameLayout.LayoutParams diLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        diLp.topMargin = dp(8);
        rootLayout.addView(dynamicIslandPill, diLp);

        refreshDynamicIslandWidgets(false);
    }

    private TextView makeIslandDropletPill(String label, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(0xFFF8FAFC);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        tv.setOnClickListener(listener);
        return tv;
    }

    private void animateDropletPress(View v) {
        if (v == null) return;
        v.animate().cancel();
        v.setScaleX(1.06f);
        v.setScaleY(0.90f);
        v.animate().scaleX(1f).scaleY(1f).setDuration(260)
                .setInterpolator(new OvershootInterpolator(2.0f)).start();
    }

    private void setIslandPanelOpen(boolean open) {
        if (islandDropdownPanel == null || islandDropdownBackdrop == null) return;
        islandPanelOpen = open;
        if (open) {
            if (panelOpen) setPanelOpen(false);
            if (trackpadEngine != null) trackpadEngine.reset(true);
            refreshDynamicIslandWidgets(false);
            islandDropdownBackdrop.animate().cancel();
            islandDropdownBackdrop.setVisibility(View.VISIBLE);
            islandDropdownBackdrop.setAlpha(0f);
            islandDropdownBackdrop.animate().alpha(1f).setDuration(180).start();

            islandDropdownPanel.animate().cancel();
            islandDropdownPanel.setVisibility(View.VISIBLE);
            islandDropdownPanel.setPivotY(0f);
            islandDropdownPanel.setAlpha(0f);
            islandDropdownPanel.setScaleX(0.93f);
            islandDropdownPanel.setScaleY(0.88f);
            islandDropdownPanel.setTranslationY(-dp(8));
            islandDropdownPanel.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                    .setDuration(250).setInterpolator(new OvershootInterpolator(1.25f)).start();
        } else {
            islandDropdownBackdrop.animate().cancel();
            islandDropdownBackdrop.animate().alpha(0f).setDuration(140).withEndAction(() -> {
                if (!islandPanelOpen) islandDropdownBackdrop.setVisibility(View.GONE);
            }).start();

            islandDropdownPanel.animate().cancel();
            islandDropdownPanel.animate().alpha(0f).scaleX(0.95f).scaleY(0.92f).translationY(-dp(6))
                    .setDuration(155).withEndAction(() -> {
                        if (!islandPanelOpen) {
                            islandDropdownPanel.setVisibility(View.GONE);
                            islandDropdownPanel.setTranslationY(0f);
                            islandDropdownPanel.setScaleX(1f);
                            islandDropdownPanel.setScaleY(1f);
                        }
                    }).start();
        }
    }

    private void refreshDynamicIslandWidgets(boolean animate) {
        if (islandResSlider != null) {
            islandResSlider.setSelectedStop(Math.max(0, Math.min(3, 3 - qualityLevel)), animate);
        }
        if (islandFpsFlowBar != null) {
            int fpsIdx = requestedFps <= 60 ? 0 : (requestedFps <= 90 ? 1 : 2);
            islandFpsFlowBar.selectIndex(fpsIdx, animate);
            for (int i = 0; i < 3; i++) {
                if (islandFpsBtns[i] != null) {
                    islandFpsBtns[i].setTextColor(i == fpsIdx ? 0xFFF0FDFA : 0xB8CBD5E1);
                }
            }
        }
        if (islandBtnHdr10 != null) {
            islandBtnHdr10.setBackground(new LiquidDropletBar.WaterDropletDrawable(
                    dp(20), 0xFFF5C76B, hdrEnabled, true));
            islandBtnHdr10.setTextColor(hdrEnabled ? 0xFFFFF8E1 : 0xCCD5DCE8);
        }
        if (islandBtn444 != null) {
            islandBtn444.setBackground(new LiquidDropletBar.WaterDropletDrawable(
                    dp(20), 0xFF3FE3C5, trueColor444Enabled, true));
            islandBtn444.setTextColor(trueColor444Enabled ? 0xFFF0FDFA : 0xCCD5DCE8);
        }
        if (islandInputFlowBar != null) {
            int inpIdx = (inputMode == INPUT_NATIVE_TOUCH) ? 1 : 0;
            islandInputFlowBar.selectIndex(inpIdx, animate);
            for (int i = 0; i < 2; i++) {
                if (islandInputBtns[i] != null) {
                    islandInputBtns[i].setTextColor(i == inpIdx ? 0xFFF0FDFA : 0xB8CBD5E1);
                }
            }
        }
        if (islandBtnKeyStudio != null) {
            boolean keysOn = virtualControls != null && virtualControls.getProfile() != VirtualButtonConfig.PROFILE_OFF;
            islandBtnKeyStudio.setBackground(new LiquidDropletBar.WaterDropletDrawable(
                    dp(20), 0xFF3FE3C5, keysOn, true));
            islandBtnKeyStudio.setTextColor(keysOn ? 0xFFF0FDFA : 0xD8E2E8F0);
        }
        if (islandBtnMore != null) {
            islandBtnMore.setBackground(new LiquidDropletBar.WaterDropletDrawable(
                    dp(20), 0xFFE8C684, false, true));
            islandBtnMore.setTextColor(0xFFE8C684);
        }
    }

    private int readDeviceBatteryPct() {
        try {
            BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (pct >= 0 && pct <= 100) return pct;
            }
        } catch (Throwable ignored) {}
        return 100;
    }

    // ==================== MULTI-LEVEL TRANSLUCENT CONTROL PANEL ====================

    private void buildControlPanelSystem() {
        panelBackdrop = new FrameLayout(this);
        panelBackdrop.setBackgroundColor(0x48000000);
        panelBackdrop.setVisibility(View.GONE);
        panelBackdrop.setOnClickListener(v -> setPanelOpen(false));
        rootLayout.addView(panelBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        panelContainer = new FrameLayout(this);
        GradientDrawable panelBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xDC111C34, 0xE4091022});
        panelBg.setCornerRadii(new float[]{dp(24), dp(24), 0, 0, 0, 0, dp(24), dp(24)});
        panelBg.setStroke(dp(1.2f), 0x48FFFFFF);
        panelContainer.setBackground(panelBg);
        panelContainer.setElevation(0f);
        panelContainer.setClipToOutline(true);
        panelContainer.setClickable(true);
        panelContainer.setVisibility(View.GONE);

        // Build all 7 sub-pages
        panelPages[PAGE_MAIN] = buildMainPanelPage();
        panelPages[PAGE_DISPLAY] = buildDisplayPanelPage();
        panelPages[PAGE_SECURITY] = buildSecurityPanelPage();
        panelPages[PAGE_PERIPHERALS] = buildPeripheralsPanelPage();
        panelPages[PAGE_MORE] = buildMorePanelPage();
        panelPages[PAGE_SHORTCUTS] = buildShortcutsPanelPage();
        panelPages[PAGE_TRACKPAD] = buildTrackpadPanelPage();

        for (int i = 0; i < panelPages.length; i++) {
            panelPages[i].setVisibility(i == PAGE_MAIN ? View.VISIBLE : View.GONE);
            panelContainer.addView(panelPages[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        // Dock directly to the LEFT of the 58dp right quick rail (exact screenshot ergonomics!)
        FrameLayout.LayoutParams pcLp = new FrameLayout.LayoutParams(
                dp(316), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        pcLp.rightMargin = dp(58);
        rootLayout.addView(panelContainer, pcLp);
    }

    private void setPanelOpen(boolean open) {
        panelOpen = open;
        if (open) {
            if (islandPanelOpen) setIslandPanelOpen(false);
            if (trackpadEngine != null) trackpadEngine.reset(true);
            mainHandler.removeCallbacks(autoFadeDockRunnable);
            if (miniFloatToggle != null) miniFloatToggle.setVisibility(View.GONE);
            if (dockHandleTab != null) dockHandleTab.setVisibility(View.GONE);
            if (rightDockRail != null) {
                rightDockRail.animate().cancel();
                rightDockRail.setVisibility(View.VISIBLE);
                rightDockRail.setAlpha(0f);
                rightDockRail.animate().withLayer().alpha(1f).setDuration(190)
                        .setInterpolator(new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)).start();
            }
            panelBackdrop.animate().cancel();
            panelBackdrop.setVisibility(View.VISIBLE);
            panelBackdrop.setAlpha(0f);
            panelBackdrop.animate().withLayer().alpha(1f).setDuration(190).start();

            panelContainer.animate().cancel();
            panelContainer.setVisibility(View.VISIBLE);
            panelContainer.setAlpha(0f);
            panelContainer.setTranslationX(dp(34));
            panelContainer.setScaleX(0.96f);
            panelContainer.setScaleY(0.96f);
            panelContainer.animate().withLayer().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f)
                    .setDuration(240).setInterpolator(new PathInterpolator(0.16f, 1.0f, 0.3f, 1.0f)).start();
            refreshAllPanelWidgets();
            fetchPcDisplaysAsync();
        } else {
            panelBackdrop.animate().cancel();
            panelBackdrop.animate().withLayer().alpha(0f).setDuration(155).withEndAction(() -> {
                if (!panelOpen) panelBackdrop.setVisibility(View.GONE);
            }).start();

            panelContainer.animate().cancel();
            panelContainer.animate().withLayer().alpha(0f).translationX(dp(28)).scaleX(0.96f).scaleY(0.96f)
                    .setDuration(165).setInterpolator(new PathInterpolator(0.4f, 0.0f, 1.0f, 1.0f))
                    .withEndAction(() -> {
                        if (!panelOpen) {
                            panelContainer.setVisibility(View.GONE);
                            panelContainer.setTranslationX(0f);
                            panelContainer.setScaleX(1f);
                            panelContainer.setScaleY(1f);
                        }
                    }).start();

            if (rightDockRail != null) {
                rightDockRail.animate().cancel();
                rightDockRail.animate().withLayer().alpha(0f).setDuration(145).withEndAction(() -> {
                    if (!panelOpen) rightDockRail.setVisibility(View.GONE);
                }).start();
            }
            boolean editing = virtualControls != null && virtualControls.isEditMode();
            if (!editing) {
                if (miniFloatToggle != null) {
                    miniFloatToggle.setVisibility(dockCollapsed ? View.GONE : View.VISIBLE);
                    miniFloatToggle.setAlpha(1f);
                }
                if (dockHandleTab != null) dockHandleTab.setVisibility(dockCollapsed ? View.VISIBLE : View.GONE);
            }
            scheduleDockAutoHide();
        }
        if (dockOpTile != null) {
            dockOpTile.setBackground(open ? roundedBg(0x333FE3C5, 10, 0) : null);
        }
    }

    private void showPanelPage(int pageIdx) {
        int prevPage = currentPanelPage;
        boolean changed = (prevPage != pageIdx);
        boolean goingBack = (pageIdx == PAGE_MAIN && prevPage != PAGE_MAIN);
        currentPanelPage = pageIdx;
        for (int i = 0; i < panelPages.length; i++) {
            panelPages[i].animate().cancel();
            if (i == pageIdx) {
                panelPages[i].setVisibility(View.VISIBLE);
                if (changed) {
                    panelPages[i].setTranslationX(goingBack ? -dp(18) : dp(18));
                    panelPages[i].setAlpha(0f);
                    panelPages[i].animate().withLayer().translationX(0f).alpha(1f)
                            .setDuration(200).setInterpolator(new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)).start();
                } else {
                    panelPages[i].setTranslationX(0f);
                    panelPages[i].setAlpha(1f);
                }
            } else {
                panelPages[i].setVisibility(View.GONE);
                panelPages[i].setTranslationX(0f);
                panelPages[i].setAlpha(1f);
            }
        }
        refreshAllPanelWidgets();
    }

    // --- PAGE 0: 主操作面板 ---
    private View buildMainPanelPage() {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(16));

        // Top live connection status bar
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(2), dp(2), dp(2), dp(10));
        ImageView shieldIv = new ImageView(this);
        shieldIv.setImageDrawable(StreamIcons.create(StreamIcons.SHIELD, COL_ACCENT_TEAL, dp(16)));
        lblMainStatusBanner = new TextView(this);
        lblMainStatusBanner.setText("直连加密通道就绪");
        lblMainStatusBanner.setTextColor(0xFF5EEAD4);
        lblMainStatusBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lblMainStatusBanner.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lbLp.leftMargin = dp(6);
        statusRow.addView(shieldIv, new LinearLayout.LayoutParams(dp(16), dp(16)));
        statusRow.addView(lblMainStatusBanner, lbLp);
        root.addView(statusRow);

        // Top 4 Square-Rounded Quick Action Tiles (退出远控 / 旋转屏幕 / 声音 / 按键编辑)
        LinearLayout tileRow = new LinearLayout(this);
        tileRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout tileExit = makeTopActionTile(StreamIcons.EXIT, "退出远控", false, v -> exitStreamGracefully(false));
        LinearLayout tileRotate = makeTopActionTile(StreamIcons.ROTATE, "旋转屏幕", false, v -> toggleScreenOrientation());
        tileSound = makeTopActionTile(StreamIcons.SOUND_ON, "声音", audioEnabled, v -> {
            audioEnabled = !audioEnabled;
            NativeStreamClient nc = nativeClient;
            if (nc != null) nc.setAudioEnabled(audioEnabled);
            persistStreamPreferences();
            refreshAllPanelWidgets();
        });
        ivSoundIcon = (ImageView) tileSound.getChildAt(0);
        LinearLayout tileEdit = makeTopActionTile(StreamIcons.EDIT_KEYS, "按键编辑", false, v -> {
            if (virtualControls.getProfile() == VirtualButtonConfig.PROFILE_OFF) {
                virtualControls.setProfile(lastNonOffProfile);
            }
            setPanelOpen(false);
            virtualControls.setEditMode(true);
        });

        LinearLayout.LayoutParams tLp1 = new LinearLayout.LayoutParams(0, dp(68), 1f);
        LinearLayout.LayoutParams tLpN = new LinearLayout.LayoutParams(0, dp(68), 1f);
        tLpN.leftMargin = dp(7);
        tileRow.addView(tileExit, tLp1);
        tileRow.addView(tileRotate, tLpN);
        tileRow.addView(tileSound, tLpN);
        tileRow.addView(tileEdit, tLpN);
        root.addView(tileRow);

        // Quick 1-Tap Fullscreen Quality Bar right on Main Panel: 原画 / 高清 / 清晰 / 流畅 (weak-network instant switch!)
        root.addView(makePanelSectionLabel("画质切换（始终满屏 · 弱网可降画质降延迟）"));
        LinearLayout mainQualCard = makeSurfaceCard();
        mainQualCard.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout mqRow = new LinearLayout(this);
        mqRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] mqNames = { "原画", "高清", "清晰", "流畅" };
        for (int i = 0; i < 4; i++) {
            final int qIdx = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(dp(4), dp(9), dp(4), dp(7));
            TextView tv = new TextView(this);
            tv.setText(mqNames[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            tv.setGravity(Gravity.CENTER);
            View bar = new View(this);
            bar.setBackground(roundedBg(Color.WHITE, 2, 0));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(14), dp(2.2f));
            bLp.topMargin = dp(3);
            cell.addView(tv);
            cell.addView(bar, bLp);
            cell.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                switchQualityLevelLive(qIdx);
            });
            mainQualTabs[i] = cell;
            mainQualTvs[i] = tv;
            mainQualBars[i] = bar;
            mqRow.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        mainQualCard.addView(mqRow);
        root.addView(mainQualCard, marginTopLp(6));

        // Section: 操作
        root.addView(makePanelSectionLabel("操作"));

        // Card 1: 启用按键映射
        LinearLayout keymapCard = makeSurfaceCard();
        LinearLayout kmRow = new LinearLayout(this);
        kmRow.setOrientation(LinearLayout.HORIZONTAL);
        kmRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView kmIv = new ImageView(this);
        kmIv.setImageDrawable(StreamIcons.create(StreamIcons.KEYMAP, COL_TEXT_PRIMARY, dp(20)));
        LinearLayout kmCol = new LinearLayout(this);
        kmCol.setOrientation(LinearLayout.VERTICAL);
        TextView kmTitle = new TextView(this);
        kmTitle.setText("启用按键映射");
        kmTitle.setTextColor(COL_TEXT_PRIMARY);
        kmTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        kmTitle.setTypeface(null, Typeface.BOLD);
        lblKeymapSub = new TextView(this);
        lblKeymapSub.setText("点击切换虚拟键鼠 / 游戏按键方案");
        lblKeymapSub.setTextColor(COL_TEXT_SECONDARY);
        lblKeymapSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        kmCol.addView(kmTitle);
        kmCol.addView(lblKeymapSub);
        LinearLayout.LayoutParams kcLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        kcLp.leftMargin = dp(10);

        swKeymap = new TogglePillView(this);
        swKeymap.setDarkMode(true);
        View.OnClickListener toggleKeymap = v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            if (virtualControls.getProfile() == VirtualButtonConfig.PROFILE_OFF) {
                virtualControls.setProfile(lastNonOffProfile);
            } else {
                virtualControls.setProfile(VirtualButtonConfig.PROFILE_OFF);
            }
            persistStreamPreferences();
            refreshAllPanelWidgets();
        };
        swKeymap.setOnClickListener(toggleKeymap);
        kmRow.setOnClickListener(toggleKeymap);
        kmRow.addView(kmIv, new LinearLayout.LayoutParams(dp(20), dp(20)));
        kmRow.addView(kmCol, kcLp);
        kmRow.addView(swKeymap);
        keymapCard.addView(kmRow);

        // UU-style inline quick actions: [📚 方案库 / 分享码] [✎ 编辑键位]
        LinearLayout kmQuickRow = new LinearLayout(this);
        kmQuickRow.setOrientation(LinearLayout.HORIZONTAL);
        kmQuickRow.setPadding(0, dp(8), 0, 0);

        Button btnOpenSchemes = new Button(this);
        btnOpenSchemes.setText("📚 方案库 / 分享码");
        btnOpenSchemes.setAllCaps(false);
        btnOpenSchemes.setTextColor(0xFFF5DAA2);
        btnOpenSchemes.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btnOpenSchemes.setTypeface(null, Typeface.BOLD);
        btnOpenSchemes.setMinHeight(0); btnOpenSchemes.setMinimumHeight(0);
        btnOpenSchemes.setPadding(dp(8), dp(6), dp(8), dp(6));
        btnOpenSchemes.setBackground(makeUuPillBg(0xFF1E293B, 8, 0xFF334155));
        btnOpenSchemes.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            setPanelOpen(false);
            virtualControls.openSchemeManager();
        });

        Button btnQuickEdit = new Button(this);
        btnQuickEdit.setText("✎ 编辑键位");
        btnQuickEdit.setAllCaps(false);
        btnQuickEdit.setTextColor(Color.WHITE);
        btnQuickEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btnQuickEdit.setTypeface(null, Typeface.BOLD);
        btnQuickEdit.setMinHeight(0); btnQuickEdit.setMinimumHeight(0);
        btnQuickEdit.setPadding(dp(8), dp(6), dp(8), dp(6));
        btnQuickEdit.setBackground(makeUuPillBg(0xFFD4A553, 8, 0xFFF5DAA2));
        btnQuickEdit.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            if (virtualControls.getProfile() == VirtualButtonConfig.PROFILE_OFF) {
                virtualControls.setProfile(lastNonOffProfile);
            }
            setPanelOpen(false);
            virtualControls.setEditMode(true);
        });

        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f);
        q1.rightMargin = dp(6);
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        kmQuickRow.addView(btnOpenSchemes, q1);
        kmQuickRow.addView(btnQuickEdit, q2);
        keymapCard.addView(kmQuickRow);
        root.addView(keymapCard, marginTopLp(6));

        // Card 2: 触控板 / 原生多点 + 显示鼠标按键
        LinearLayout touchCard = makeSurfaceCard();
        touchCard.setPadding(dp(10), dp(10), dp(10), dp(10));

        LinearLayout segBar = new LinearLayout(this);
        segBar.setOrientation(LinearLayout.HORIZONTAL);
        segBar.setBackground(roundedBg(COL_CARD_SUB, 12, 0));
        segBar.setPadding(dp(3), dp(3), dp(3), dp(3));

        String[] modeNames = { "触控板", "原生多点" };
        final int[] modeValues = { INPUT_TRACKPAD, INPUT_NATIVE_TOUCH };
        for (int i = 0; i < 2; i++) {
            final int targetMode = modeValues[i];
            LinearLayout tab = new LinearLayout(this);
            tab.setOrientation(LinearLayout.VERTICAL);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(dp(4), dp(10), dp(4), dp(8));

            TextView tv = new TextView(this);
            tv.setText(modeNames[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);

            View bar = new View(this);
            bar.setBackground(roundedBg(Color.WHITE, 2, 0));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(18), dp(2.5f));
            bLp.topMargin = dp(4);

            tab.addView(tv);
            tab.addView(bar, bLp);
            tab.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                if (trackpadEngine != null) trackpadEngine.reset(true);
                inputMode = targetMode;
                persistStreamPreferences();
                refreshAllPanelWidgets();
                if (targetMode == INPUT_TRACKPAD && streamStarted.get()) {
                    StreamInputRouter.sendTrackpadMove((short) 1, (short) 0);
                    StreamInputRouter.sendTrackpadMove((short) -1, (short) 0);
                }
            });
            segInputTabs[i] = tab;
            segInputTexts[i] = tv;
            segInputBars[i] = bar;
            segBar.addView(tab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        touchCard.addView(segBar);

        // Quick 1-tap switcher between Double-Tap Drag and Long-Press Drag (visible in Trackpad mode)
        trackpadDragQuickDivider = makeHairlineDivider(8);
        touchCard.addView(trackpadDragQuickDivider);

        trackpadDragQuickRow = new LinearLayout(this);
        trackpadDragQuickRow.setOrientation(LinearLayout.HORIZONTAL);
        trackpadDragQuickRow.setGravity(Gravity.CENTER_VERTICAL);
        trackpadDragQuickRow.setPadding(dp(4), dp(8), dp(4), dp(2));
        TextView dmLabel = new TextView(this);
        dmLabel.setText("拖拽方式");
        dmLabel.setTextColor(COL_TEXT_PRIMARY);
        dmLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        trackpadDragQuickRow.addView(dmLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout dmSeg = new LinearLayout(this);
        dmSeg.setOrientation(LinearLayout.HORIZONTAL);
        dmSeg.setBackground(roundedBg(COL_CARD_SUB, 9, 0));
        dmSeg.setPadding(dp(2), dp(2), dp(2), dp(2));
        final String[] dmNames = { "双击拖拽", "长按拖拽" };
        final int[] dmVals = {
                WindowsTrackpadEngine.DRAG_MODE_DOUBLE_TAP,
                WindowsTrackpadEngine.DRAG_MODE_LONG_PRESS
        };
        for (int i = 0; i < 2; i++) {
            final int targetDm = dmVals[i];
            TextView btn = new TextView(this);
            btn.setText(dmNames[i]);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
            btn.setGravity(Gravity.CENTER);
            btn.setSingleLine(true);
            btn.setPadding(dp(10), dp(5), dp(10), dp(5));
            btn.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                if (trackpadEngine != null) trackpadEngine.reset(true);
                trackpadConfig.dragMode = targetDm;
                persistStreamPreferences();
                refreshAllPanelWidgets();
            });
            mainDragModeBtns[i] = btn;
            dmSeg.addView(btn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        trackpadDragQuickRow.addView(dmSeg);
        touchCard.addView(trackpadDragQuickRow);

        touchCard.addView(makeHairlineDivider(8));

        LinearLayout mbRow = new LinearLayout(this);
        mbRow.setOrientation(LinearLayout.HORIZONTAL);
        mbRow.setGravity(Gravity.CENTER_VERTICAL);
        mbRow.setPadding(dp(4), dp(8), dp(4), dp(4));
        TextView mbLabel = new TextView(this);
        mbLabel.setText("显示鼠标按键");
        mbLabel.setTextColor(COL_TEXT_PRIMARY);
        mbLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        swMouseButtons = new TogglePillView(this);
        swMouseButtons.setDarkMode(true);
        View.OnClickListener toggleMousePad = v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            showMouseButtonsPad = !showMouseButtonsPad;
            if (mouseButtonsPad != null) mouseButtonsPad.setVisibility(showMouseButtonsPad ? View.VISIBLE : View.GONE);
            persistStreamPreferences();
            refreshAllPanelWidgets();
        };
        swMouseButtons.setOnClickListener(toggleMousePad);
        mbRow.setOnClickListener(toggleMousePad);
        mbRow.addView(mbLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mbRow.addView(swMouseButtons);
        touchCard.addView(mbRow);

        touchCard.addView(makeHairlineDivider(6));
        lblRowTrackpadHint = new TextView(this);
        touchCard.addView(makeNavRow(StreamIcons.TOUCH, "触控板手势与设置", lblRowTrackpadHint, v -> showPanelPage(PAGE_TRACKPAD)));
        root.addView(touchCard, marginTopLp(10));

        // Grouped Navigation Menu Card: 显示 / 安全 / 外设与按键 / 更多
        LinearLayout navCard = makeSurfaceCard();
        navCard.setPadding(dp(14), dp(4), dp(14), dp(4));

        lblRowDisplayHint = new TextView(this);
        lblRowMoreHint = new TextView(this);
        navCard.addView(makeNavRow(StreamIcons.DISPLAY, "显示", lblRowDisplayHint, v -> showPanelPage(PAGE_DISPLAY)));
        navCard.addView(makeHairlineDivider(0));
        navCard.addView(makeNavRow(StreamIcons.SHIELD, "安全", null, v -> showPanelPage(PAGE_SECURITY)));
        navCard.addView(makeHairlineDivider(0));
        navCard.addView(makeNavRow(StreamIcons.GAMEPAD, "外设与按键", null, v -> showPanelPage(PAGE_PERIPHERALS)));
        navCard.addView(makeHairlineDivider(0));
        navCard.addView(makeNavRow(StreamIcons.MORE, "更多", lblRowMoreHint, v -> showPanelPage(PAGE_MORE)));
        root.addView(navCard, marginTopLp(12));

        // Bottom Standalone Card: 系统快捷操作
        LinearLayout sysCard = makeSurfaceCard();
        sysCard.setPadding(dp(14), dp(4), dp(14), dp(4));
        sysCard.addView(makeNavRow(StreamIcons.SYSTEM, "系统快捷操作", null, v -> showPanelPage(PAGE_SHORTCUTS)));
        root.addView(sysCard, marginTopLp(10));

        sv.addView(root);
        return sv;
    }

    // --- PAGE 1: < 显示 ---
    private View buildDisplayPanelPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(makeSubPageHeader("显示"));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(4), dp(14), dp(18));

        root.addView(makePanelSectionLabel("帧率与画面"));

        // 4-Option FPS Bar (30 / 60 / 90 / 120 帧 - 全部免费无 VIP 限制!)
        LinearLayout fpsCard = makeSurfaceCard();
        fpsCard.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout fpsRow = new LinearLayout(this);
        fpsRow.setOrientation(LinearLayout.HORIZONTAL);
        final int[] fpsChoices = { 30, 60, 90, 120 };
        for (int i = 0; i < 4; i++) {
            final int targetFps = fpsChoices[i];
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(dp(4), dp(10), dp(4), dp(8));

            TextView tv = new TextView(this);
            tv.setText(targetFps + " 帧");
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);

            View bar = new View(this);
            bar.setBackground(roundedBg(Color.WHITE, 2, 0));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(14), dp(2.5f));
            bLp.topMargin = dp(4);

            cell.addView(tv);
            cell.addView(bar, bLp);
            cell.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                if (requestedFps != targetFps) {
                    requestedFps = targetFps;
                    fps = targetFps;
                    displayConfigDirty = false;
                    requestDisplayRefreshRate(requestedFps);
                    persistStreamPreferences();
                    refreshAllPanelWidgets();
                    applyLiveReconfig(null);
                }
            });
            fpsTabs[i] = cell;
            fpsTexts[i] = tv;
            fpsBars[i] = bar;
            fpsRow.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        fpsCard.addView(fpsRow);
        root.addView(fpsCard, marginTopLp(6));

        // Quality Mode Card: 预设画质 / 自定义码率
        LinearLayout qualCard = makeSurfaceCard();
        qualCard.setPadding(dp(6), dp(6), dp(6), dp(8));

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setBackground(roundedBg(COL_CARD_SUB, 11, 0));
        modeRow.setPadding(dp(3), dp(3), dp(3), dp(3));

        tabModePreset = makeSimpleTab("预设画质", v -> {
            customBitrateMode = false;
            persistStreamPreferences();
            refreshAllPanelWidgets();
        });
        barModePreset = tabModePreset.getChildAt(1);
        tabModeCustom = makeSimpleTab("自定义码率", v -> {
            customBitrateMode = true;
            persistStreamPreferences();
            refreshAllPanelWidgets();
        });
        barModeCustom = tabModeCustom.getChildAt(1);
        modeRow.addView(tabModePreset, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        modeRow.addView(tabModeCustom, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        qualCard.addView(modeRow);

        // Preset Tiers: 原画(4K) / 高清(2K) / 清晰(1080P) / 流畅(720P) — ALL preserve locked virtual display aspect ratio & keep FPS independent!
        presetTierRow = new LinearLayout(this);
        presetTierRow.setOrientation(LinearLayout.HORIZONTAL);
        presetTierRow.setPadding(0, dp(8), 0, dp(2));
        final String[] tierTitles = { "原画", "高清", "清晰", "流畅" };
        final String[] tierSubs = { "4K", "2K", "1080P", "720P" };
        for (int i = 0; i < 4; i++) {
            final int ti = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(dp(4), dp(8), dp(4), dp(6));

            TextView t1 = new TextView(this);
            t1.setText(tierTitles[i]);
            t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            t1.setGravity(Gravity.CENTER);

            TextView t2 = new TextView(this);
            t2.setText(tierSubs[i]);
            t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            t2.setGravity(Gravity.CENTER);

            View bar = new View(this);
            bar.setBackground(roundedBg(Color.WHITE, 2, 0));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(12), dp(2.2f));
            bLp.topMargin = dp(3);

            cell.addView(t1);
            cell.addView(t2);
            cell.addView(bar, bLp);
            cell.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                switchQualityLevelLive(ti);
            });
            tierTabs[i] = cell;
            tierTitleTvs[i] = t1;
            tierSubTvs[i] = t2;
            tierBars[i] = bar;
            presetTierRow.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        qualCard.addView(presetTierRow);

        // Custom Bitrate Slider Box
        customBitrateBox = new LinearLayout(this);
        customBitrateBox.setOrientation(LinearLayout.VERTICAL);
        customBitrateBox.setPadding(dp(8), dp(10), dp(8), dp(4));
        lblCustomBitrateVal = new TextView(this);
        lblCustomBitrateVal.setTextColor(COL_TEXT_PRIMARY);
        lblCustomBitrateVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lblCustomBitrateVal.setTypeface(null, Typeface.BOLD);
        sbCustomBitrate = new SeekBar(this);
        sbCustomBitrate.setMax(246); // 4..250 Mbps (4K 120Hz HDR10 + 4:4:4)
        sbCustomBitrate.setProgress(Math.max(0, Math.min(246, requestedBitrateKbps / 1000 - 4)));
        sbCustomBitrate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    int mbps = progress + 4;
                    requestedBitrateKbps = mbps * 1000;
                    bitrateKbps = requestedBitrateKbps;
                    displayConfigDirty = true;
                    updateTrafficEstimateUi();
                    if (btnApplyDisplayNow != null) btnApplyDisplayNow.setVisibility(View.VISIBLE);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) { persistStreamPreferences(); }
        });
        customBitrateBox.addView(lblCustomBitrateVal);
        customBitrateBox.addView(sbCustomBitrate, marginTopLp(6));
        qualCard.addView(customBitrateBox);

        root.addView(qualCard, marginTopLp(10));

        // Data traffic estimate footnote (hidden to keep display controls concise)
        lblTrafficEstimate = new TextView(this);
        lblTrafficEstimate.setVisibility(View.GONE);
        root.addView(lblTrafficEstimate);

        // Apply button (hot-reconfigures stream quality silently)
        btnApplyDisplayNow = new Button(this);
        btnApplyDisplayNow.setText("应用");
        btnApplyDisplayNow.setAllCaps(false);
        btnApplyDisplayNow.setTextColor(Color.WHITE);
        btnApplyDisplayNow.setTypeface(null, Typeface.BOLD);
        btnApplyDisplayNow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnApplyDisplayNow.setBackground(makeAccentGradient(11));
        btnApplyDisplayNow.setPadding(dp(12), dp(9), dp(12), dp(9));
        btnApplyDisplayNow.setVisibility(View.GONE);
        btnApplyDisplayNow.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            displayConfigDirty = false;
            btnApplyDisplayNow.setVisibility(View.GONE);
            setPanelOpen(false);
            applyLiveReconfig(null);
        });
        root.addView(btnApplyDisplayNow, marginTopLp(8));

        // Section: 虚拟屏与编码
        root.addView(makePanelSectionLabel("虚拟屏与编码"));
        LinearLayout proCard = makeSurfaceCard();
        lblVddModeVal = new TextView(this);
        proCard.addView(makeKeyValueRow("虚拟屏分辨率", lblVddModeVal, v -> showVddModePickerDialog()));
        proCard.addView(makeHairlineDivider(0));

        swHdr10 = new TogglePillView(this);
        swHdr10.setDarkMode(true);
        proCard.addView(makeSwitchCardRow(StreamIcons.DISPLAY, "HDR", null, swHdr10, v -> {
            hdrEnabled = !hdrEnabled;
            if (hdrEnabled && trueColor444Enabled) {
                trueColor444Enabled = false;
            }
            persistStreamPreferences();
            refreshAllPanelWidgets();
            applyLiveReconfig(null);
        }));
        proCard.addView(makeHairlineDivider(0));

        swTrueColor444 = new TogglePillView(this);
        swTrueColor444.setDarkMode(true);
        proCard.addView(makeSwitchCardRow(StreamIcons.DISPLAY, "真彩显示", null, swTrueColor444, v -> {
            trueColor444Enabled = !trueColor444Enabled;
            if (trueColor444Enabled && hdrEnabled) {
                hdrEnabled = false;
            }
            persistStreamPreferences();
            refreshAllPanelWidgets();
            applyLiveReconfig(null);
        }));
        proCard.addView(makeHairlineDivider(0));

        lblCodecVal = new TextView(this);
        proCard.addView(makeKeyValueRow("编码格式", lblCodecVal, v -> showCodecPickerDialog()));
        root.addView(proCard, marginTopLp(6));

        // Section: 显示
        root.addView(makePanelSectionLabel("显示"));

        LinearLayout dispCard = makeSurfaceCard();
        dispCard.setPadding(dp(14), dp(12), dp(14), dp(6));

        // Active display radio header
        LinearLayout dispHead = new LinearLayout(this);
        dispHead.setOrientation(LinearLayout.HORIZONTAL);
        dispHead.setGravity(Gravity.CENTER_VERTICAL);
        View radioDot = new View(this);
        GradientDrawable rd = new GradientDrawable();
        rd.setShape(GradientDrawable.OVAL);
        rd.setColor(COL_ACCENT_BLUE);
        rd.setStroke(dp(3.5f), 0x443FE3C5);
        radioDot.setBackground(rd);
        lblPcDisplayTitle = new TextView(this);
        lblPcDisplayTitle.setText(pcDisplayName);
        lblPcDisplayTitle.setTextColor(COL_TEXT_PRIMARY);
        lblPcDisplayTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        lblPcDisplayTitle.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams dtLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dtLp.leftMargin = dp(10);
        dispHead.addView(radioDot, new LinearLayout.LayoutParams(dp(16), dp(16)));
        dispHead.addView(lblPcDisplayTitle, dtLp);
        dispCard.addView(dispHead);

        dispCard.addView(makeHairlineDivider(10));

        // Row: 分辨率
        lblDisplayResVal = new TextView(this);
        dispCard.addView(makeKeyValueRow("分辨率", lblDisplayResVal, v -> showResolutionPickerDialog()));
        dispCard.addView(makeHairlineDivider(0));

        // Row: 系统缩放 (Windows DPI Scaling: 100%..250%)
        lblDisplayDpiVal = new TextView(this);
        dispCard.addView(makeKeyValueRow("系统缩放", lblDisplayDpiVal, v -> showDpiScalePickerDialog()));
        dispCard.addView(makeHairlineDivider(0));

        // Row: 画面比例
        lblDisplayScaleVal = new TextView(this);
        dispCard.addView(makeKeyValueRow("画面比例", lblDisplayScaleVal, v -> showScaleModePickerDialog()));
        root.addView(dispCard, marginTopLp(6));

        // Card: 自适应防遮挡
        LinearLayout cutoutCard = makeSurfaceCard();
        swAvoidCutout = new TogglePillView(this);
        swAvoidCutout.setDarkMode(true);
        cutoutCard.addView(makeSwitchCardRow(StreamIcons.CUTOUT, "自适应防遮挡", null, swAvoidCutout, v -> {
            avoidCutout = !avoidCutout;
            persistStreamPreferences();
            updateSurfaceLayout();
            refreshAllPanelWidgets();
        }));
        root.addView(cutoutCard, marginTopLp(10));

        sv.addView(root);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    // --- PAGE 2: < 安全 ---
    private View buildSecurityPanelPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(makeSubPageHeader("安全"));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8), dp(14), dp(18));

        // Card 1: 断开后锁屏
        LinearLayout lockCard = makeSurfaceCard();
        swLockOnExit = new TogglePillView(this);
        swLockOnExit.setDarkMode(true);
        lockCard.addView(makeSwitchCardRow(StreamIcons.LOCK, "断开后锁屏", null, swLockOnExit, v -> {
            lockHostOnExit = !lockHostOnExit;
            persistStreamPreferences();
            refreshAllPanelWidgets();
        }));
        root.addView(lockCard);

        // Card 2: 被控端静音 + 断开后恢复声音
        LinearLayout audioCard = makeSurfaceCard();
        swMuteHost = new TogglePillView(this);
        swMuteHost.setDarkMode(true);
        audioCard.addView(makeSwitchCardRow(StreamIcons.MUTE_HOST, "被控端静音", null, swMuteHost, v -> {
            muteHostDuringStream = !muteHostDuringStream;
            persistStreamPreferences();
            refreshAllPanelWidgets();
            sendHostRemoteAction(muteHostDuringStream ? "mute" : "unmute", false);
        }));
        audioCard.addView(makeHairlineDivider(10));

        LinearLayout restoreRow = new LinearLayout(this);
        restoreRow.setOrientation(LinearLayout.HORIZONTAL);
        restoreRow.setGravity(Gravity.CENTER_VERTICAL);
        restoreRow.setPadding(dp(2), dp(8), dp(2), dp(2));
        TextView rTv = new TextView(this);
        rTv.setText("断开后恢复声音");
        rTv.setTextColor(COL_TEXT_PRIMARY);
        rTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        swRestoreAudio = new TogglePillView(this);
        swRestoreAudio.setDarkMode(true);
        View.OnClickListener toggleRestore = v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            restoreHostAudioOnExit = !restoreHostAudioOnExit;
            persistStreamPreferences();
            refreshAllPanelWidgets();
        };
        swRestoreAudio.setOnClickListener(toggleRestore);
        restoreRow.setOnClickListener(toggleRestore);
        restoreRow.addView(rTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        restoreRow.addView(swRestoreAudio);
        audioCard.addView(restoreRow);
        root.addView(audioCard, marginTopLp(10));

        // Card 3: 防窥隐私屏
        LinearLayout privCard = makeSurfaceCard();
        privCard.setPadding(dp(14), dp(4), dp(14), dp(4));
        lblPrivacyState = new TextView(this);
        privCard.addView(makeNavRow(StreamIcons.PRIVACY, "防窥隐私屏", lblPrivacyState, v -> {
            privacyBlackScreen = !privacyBlackScreen;
            refreshAllPanelWidgets();
            sendHostRemoteAction(privacyBlackScreen ? "privacy_on" : "privacy_off", false);
        }));
        root.addView(privCard, marginTopLp(10));

        // Card 4: 远程电源
        root.addView(makePanelSectionLabel("电源"));
        LinearLayout powerCard = makeSurfaceCard();
        LinearLayout pRow1 = new LinearLayout(this);
        pRow1.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCad = makeCompactPillBtn("Ctrl+Alt+Del", true, v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            sendHostRemoteAction("cad", false);
            setPanelOpen(false);
        });
        Button btnShot = makeCompactPillBtn("远程截屏", false, v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            setPanelOpen(false);
            mainHandler.postDelayed(this::captureRemoteScreenshot, 220);
        });
        LinearLayout.LayoutParams pr1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f);
        pr1.rightMargin = dp(6);
        pRow1.addView(btnCad, pr1);
        pRow1.addView(btnShot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        powerCard.addView(pRow1);

        LinearLayout pRow2 = new LinearLayout(this);
        pRow2.setOrientation(LinearLayout.HORIZONTAL);
        Button btnSleep = makeCompactPillBtn("休眠", false, v -> confirmPowerAction("休眠", "sleep"));
        Button btnReboot = makeCompactPillBtn("重启", false, v -> confirmPowerAction("重启电脑", "reboot"));
        Button btnShut = makeCompactPillBtn("关机", false, v -> confirmPowerAction("关闭电脑", "shutdown"));
        LinearLayout.LayoutParams p2a = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p2a.rightMargin = dp(6);
        LinearLayout.LayoutParams p2b = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p2b.rightMargin = dp(6);
        pRow2.addView(btnSleep, p2a);
        pRow2.addView(btnReboot, p2b);
        pRow2.addView(btnShut, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        powerCard.addView(pRow2, marginTopLp(8));
        root.addView(powerCard, marginTopLp(6));

        sv.addView(root);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    // --- PAGE 3: < 外设与按键 ---
    private View buildPeripheralsPanelPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(makeSubPageHeader("外设与按键"));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(4), dp(14), dp(18));

        // External Hardware Peripherals Card (USB-C / Bluetooth Mice, Keyboards, Gamepads, Styluses)
        root.addView(makePanelSectionLabel("外接硬件外设（USB-C / 蓝牙自动识别）"));
        LinearLayout hwCard = makeSurfaceCard();
        tvPeripheralsSummary = new TextView(this);
        tvPeripheralsSummary.setTextColor(COL_TEXT_PRIMARY);
        tvPeripheralsSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tvPeripheralsSummary.setTypeface(null, Typeface.BOLD);
        tvPeripheralsSummary.setText("正在监测外接键鼠与手柄...");
        hwCard.addView(tvPeripheralsSummary);

        peripheralsDeviceListBox = new LinearLayout(this);
        peripheralsDeviceListBox.setOrientation(LinearLayout.VERTICAL);
        hwCard.addView(peripheralsDeviceListBox, marginTopLp(6));

        hwCard.addView(makeHairlineDivider(8));
        swExtKbMouse = new TogglePillView(this);
        swExtKbMouse.setDarkMode(true);
        swExtKbMouse.setChecked(extMouseKeyboardEnabled);
        hwCard.addView(makeSwitchCardRow(StreamIcons.KEYBOARD, "外接键鼠透传", null, swExtKbMouse, v -> {
            extMouseKeyboardEnabled = !extMouseKeyboardEnabled;
            swExtKbMouse.setChecked(extMouseKeyboardEnabled);
            getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE).edit()
                    .putBoolean("ext_kb_mouse_enabled", extMouseKeyboardEnabled).apply();
        }));

        hwCard.addView(makeHairlineDivider(0));
        swPointerCapture = new TogglePillView(this);
        swPointerCapture.setDarkMode(true);
        swPointerCapture.setChecked(pointerCaptureLocked);
        hwCard.addView(makeSwitchCardRow(StreamIcons.TOUCH, "3D 锁鼠", null, swPointerCapture, v -> {
            toggleAndroidPointerCapture(!pointerCaptureLocked);
        }));

        hwCard.addView(makeHairlineDivider(0));
        swExtGamepad = new TogglePillView(this);
        swExtGamepad.setDarkMode(true);
        swExtGamepad.setChecked(extGamepadEnabled);
        hwCard.addView(makeSwitchCardRow(StreamIcons.GAMEPAD, "手柄控制", null, swExtGamepad, v -> {
            extGamepadEnabled = !extGamepadEnabled;
            swExtGamepad.setChecked(extGamepadEnabled);
            getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE).edit()
                    .putBoolean("ext_gamepad_enabled", extGamepadEnabled).apply();
            if (!extGamepadEnabled && peripheralManager != null) peripheralManager.releaseGamepadInputs();
        }));
        root.addView(hwCard, marginTopLp(6));
        refreshStreamPeripheralsUi(peripheralManager != null ? peripheralManager.getCurrentDevices() : null);

        root.addView(makePanelSectionLabel("虚拟按键预设方案"));
        LinearLayout presetCard = makeSurfaceCard();
        for (int row = 0; row < 2; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 3; col++) {
                final int idx = row * 3 + col;
                Button b = new Button(this);
                b.setText(VirtualButtonConfig.profileShortName(idx));
                b.setAllCaps(false);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                b.setTypeface(null, Typeface.BOLD);
                b.setMinWidth(0); b.setMinimumWidth(0);
                b.setMinHeight(0); b.setMinimumHeight(0);
                b.setPadding(dp(4), dp(9), dp(4), dp(9));
                b.setOnClickListener(v -> {
                    DisplayScaleHelper.vibrateTick(v, this, false);
                    if (idx > VirtualButtonConfig.PROFILE_OFF) lastNonOffProfile = idx;
                    virtualControls.setProfile(idx);
                    persistStreamPreferences();
                    refreshAllPanelWidgets();
                });
                profileBtns[idx] = b;
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col > 0) bp.leftMargin = dp(6);
                r.addView(b, bp);
            }
            presetCard.addView(r, row == 0 ? new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) : marginTopLp(6));
        }

        Button btnSchemeLib = new Button(this);
        btnSchemeLib.setText("📚 官方游戏方案库（原神/永劫/鸣潮/黑神话）与分享码导入");
        btnSchemeLib.setAllCaps(false);
        btnSchemeLib.setTextColor(0xFFF5DAA2);
        btnSchemeLib.setTypeface(null, Typeface.BOLD);
        btnSchemeLib.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        btnSchemeLib.setBackground(makeUuPillBg(0xFF1E293B, 11, 0xFFE8C684));
        btnSchemeLib.setPadding(dp(12), dp(9), dp(12), dp(9));
        btnSchemeLib.setOnClickListener(v -> {
            setPanelOpen(false);
            virtualControls.openSchemeManager();
        });
        presetCard.addView(btnSchemeLib, marginTopLp(10));

        Button btnEditLayout = new Button(this);
        btnEditLayout.setText("自由编辑按键布局 / 功能夹与可视化宏");
        btnEditLayout.setAllCaps(false);
        btnEditLayout.setTextColor(Color.WHITE);
        btnEditLayout.setTypeface(null, Typeface.BOLD);
        btnEditLayout.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        btnEditLayout.setBackground(makeAccentGradient(11));
        btnEditLayout.setPadding(dp(12), dp(9), dp(12), dp(9));
        btnEditLayout.setOnClickListener(v -> {
            if (virtualControls.getProfile() == VirtualButtonConfig.PROFILE_OFF) {
                virtualControls.setProfile(lastNonOffProfile);
            }
            setPanelOpen(false);
            virtualControls.setEditMode(true);
        });
        presetCard.addView(btnEditLayout, marginTopLp(10));
        root.addView(presetCard, marginTopLp(6));

        // Sensitivity slider card
        LinearLayout sensCard = makeSurfaceCard();
        lblDrawerSens = new TextView(this);
        lblDrawerSens.setTextColor(COL_TEXT_PRIMARY);
        lblDrawerSens.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lblDrawerSens.setTypeface(null, Typeface.BOLD);
        SeekBar sbSens = new SeekBar(this);
        sbSens.setMax(30);
        sbSens.setProgress(Math.max(0, Math.min(30, Math.round((virtualControls.getCameraSensitivity() - 0.5f) * 10f))));
        sbSens.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    float val = 0.5f + p * 0.1f;
                    virtualControls.setCameraSensitivity(val);
                    if (trackpadConfig != null) trackpadConfig.cursorSpeed = val;
                    lblDrawerSens.setText(String.format(Locale.US, "视角滑动 / 指针灵敏度：%.1fx", val));
                    if (lblTpSpeedVal != null) lblTpSpeedVal.setText(String.format(Locale.US, "光标移动速度：%.1fx", val));
                    if (sbTpSpeed != null) sbTpSpeed.setProgress(p);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { persistStreamPreferences(); }
        });
        sensCard.addView(lblDrawerSens);
        sensCard.addView(sbSens, marginTopLp(6));
        root.addView(sensCard, marginTopLp(10));

        // Haptic switch card
        LinearLayout hapCard = makeSurfaceCard();
        swHapticFeedback = new TogglePillView(this);
        swHapticFeedback.setDarkMode(true);
        hapCard.addView(makeSwitchCardRow(StreamIcons.GAMEPAD, "按键触感震动反馈",
                "按下虚拟按键或摇杆时提供轻柔微震动反馈", swHapticFeedback, v -> {
                    boolean next = !DisplayScaleHelper.isHapticEnabled(this);
                    DisplayScaleHelper.setHapticEnabled(this, next);
                    refreshAllPanelWidgets();
                }));
        root.addView(hapCard, marginTopLp(10));

        sv.addView(root);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    // --- PAGE 4: < 更多 ---
    private View buildMorePanelPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(makeSubPageHeader("更多"));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8), dp(14), dp(18));

        // Card 1: 文件传输
        LinearLayout fileCard = makeSurfaceCard();
        fileCard.setPadding(dp(14), dp(4), dp(14), dp(4));
        fileCard.addView(makeNavRow(StreamIcons.FILE_XFER, "文件传输", null, v -> exitStreamGracefully(true)));
        root.addView(fileCard);

        // Card 2: 网络状态
        LinearLayout netCard = makeSurfaceCard();
        netCard.setPadding(dp(14), dp(4), dp(14), dp(4));
        lblMoreNetRtt = new TextView(this);
        netCard.addView(makeNavRow(StreamIcons.NETWORK, "性能监控", lblMoreNetRtt, v -> {
            showHud = !showHud;
            if (hudTelemetryText != null) hudTelemetryText.setVisibility(View.GONE);
            if (topLeftConnStrip != null) topLeftConnStrip.setVisibility(showHud ? View.VISIBLE : View.GONE);
            if (topRightStatusStrip != null) topRightStatusStrip.setVisibility(showHud ? View.VISIBLE : View.GONE);
            persistStreamPreferences();
            refreshAllPanelWidgets();
        }));
        root.addView(netCard, marginTopLp(10));

        // Card 3: 外网低延迟优化
        LinearLayout boostCard = makeSurfaceCard();
        swSmartWanOpt = new TogglePillView(this);
        swSmartWanOpt.setDarkMode(true);
        boostCard.addView(makeSwitchCardRow(StreamIcons.BOOST, "外网低延迟优化", null, swSmartWanOpt, v -> {
            p2pSmartOpt = !p2pSmartOpt;
            persistStreamPreferences();
            refreshAllPanelWidgets();
        }));
        root.addView(boostCard, marginTopLp(10));

        // Card 4: 小窗模式 (Picture-in-Picture)
        LinearLayout pipCard = makeSurfaceCard();
        pipCard.setPadding(dp(14), dp(4), dp(14), dp(4));
        pipCard.addView(makeNavRow(StreamIcons.PIP, "小窗模式", null, v -> enterPipWindowMode()));
        root.addView(pipCard, marginTopLp(10));

        // Card 5: 自动隐藏工具栏
        LinearLayout hideCard = makeSurfaceCard();
        hideCard.setPadding(dp(14), dp(4), dp(14), dp(4));
        lblAutoHideVal = new TextView(this);
        hideCard.addView(makeNavRow(StreamIcons.AUTOHIDE, "自动隐藏工具栏", lblAutoHideVal, v -> showAutoHidePickerDialog()));
        root.addView(hideCard, marginTopLp(10));

        sv.addView(root);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

        // --- PAGE 6: < 触控板设置 (Windows 11 原生精确式触控板完整设置) ---
    private View buildTrackpadPanelPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(makeSubPageHeader("触控板设置"));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(4), dp(14), dp(22));

        // 1. 光标与速度
        root.addView(makePanelSectionLabel("光标与速度"));
        LinearLayout speedCard = makeSurfaceCard();
        lblTpSpeedVal = new TextView(this);
        lblTpSpeedVal.setTextColor(COL_TEXT_PRIMARY);
        lblTpSpeedVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        lblTpSpeedVal.setTypeface(null, Typeface.BOLD);
        sbTpSpeed = new SeekBar(this);
        sbTpSpeed.setMax(30);
        sbTpSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser && trackpadConfig != null) {
                    float val = 0.5f + p * 0.1f;
                    trackpadConfig.cursorSpeed = val;
                    if (virtualControls != null) virtualControls.setCameraSensitivity(val);
                    lblTpSpeedVal.setText(String.format(Locale.US, "光标移动速度：%.1fx", val));
                    if (lblRowTrackpadHint != null) {
                        lblRowTrackpadHint.setText(String.format(Locale.US, "Win 原生 · %.1fx", val));
                    }
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { persistStreamPreferences(); }
        });
        speedCard.addView(lblTpSpeedVal);
        speedCard.addView(sbTpSpeed, marginTopLp(6));
        speedCard.addView(makeHairlineDivider(8));
        swTpAccel = new TogglePillView(this);
        swTpAccel.setDarkMode(true);
        speedCard.addView(makeCompactToggleRow("提高指针精确度（速度加速度）", "慢滑精细微调，快滑横跨全屏", swTpAccel, v -> {
            trackpadConfig.pointerAcceleration = !trackpadConfig.pointerAcceleration;
            persistStreamPreferences();
            refreshAllPanelWidgets();
        }));
        root.addView(speedCard, marginTopLp(6));

        // 2. 点击与拖拽
        root.addView(makePanelSectionLabel("点击"));
        LinearLayout tapCard = makeSurfaceCard();
        swTpTapClick = new TogglePillView(this); swTpTapClick.setDarkMode(true);
        tapCard.addView(makeCompactToggleRow("单指轻触左键", "轻触单击，双击/三击原生支持", swTpTapClick, v -> {
            trackpadConfig.singleFingerTap = !trackpadConfig.singleFingerTap;
            persistStreamPreferences(); refreshAllPanelWidgets();
        }));
        tapCard.addView(makeHairlineDivider(6));
        swTpTwoRight = new TogglePillView(this); swTpTwoRight.setDarkMode(true);
        tapCard.addView(makeCompactToggleRow("双指轻触右键", "双指同时轻触弹出右键菜单", swTpTwoRight, v -> {
            trackpadConfig.twoFingerRightClick = !trackpadConfig.twoFingerRightClick;
            persistStreamPreferences(); refreshAllPanelWidgets();
        }));
        tapCard.addView(makeHairlineDivider(6));
        LinearLayout dragModeBox = new LinearLayout(this);
        dragModeBox.setOrientation(LinearLayout.VERTICAL);
        dragModeBox.setPadding(dp(2), dp(6), dp(2), dp(4));
        TextView dmTitle = new TextView(this);
        dmTitle.setText("拖拽手势方式");
        dmTitle.setTextColor(COL_TEXT_PRIMARY);
        dmTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        dmTitle.setTypeface(null, Typeface.BOLD);
        lblTpDragModeDesc = new TextView(this);
        lblTpDragModeDesc.setTextColor(COL_TEXT_SECONDARY);
        lblTpDragModeDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f);
        dragModeBox.addView(dmTitle);
        dragModeBox.addView(lblTpDragModeDesc, marginTopLp(2));

        LinearLayout tpDmSeg = new LinearLayout(this);
        tpDmSeg.setOrientation(LinearLayout.HORIZONTAL);
        tpDmSeg.setBackground(roundedBg(COL_CARD_SUB, 10, 0));
        tpDmSeg.setPadding(dp(3), dp(3), dp(3), dp(3));
        final String[] tpDmLabels = { "双击拖拽", "长按拖拽", "关闭" };
        final int[] tpDmVals = {
                WindowsTrackpadEngine.DRAG_MODE_DOUBLE_TAP,
                WindowsTrackpadEngine.DRAG_MODE_LONG_PRESS,
                WindowsTrackpadEngine.DRAG_MODE_OFF
        };
        for (int i = 0; i < 3; i++) {
            final int targetDm = tpDmVals[i];
            TextView b = new TextView(this);
            b.setText(tpDmLabels[i]);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.6f);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setPadding(dp(4), dp(7), dp(4), dp(7));
            b.setOnClickListener(v -> {
                DisplayScaleHelper.vibrateTick(v, this, false);
                if (trackpadEngine != null) trackpadEngine.reset(true);
                trackpadConfig.dragMode = targetDm;
                persistStreamPreferences();
                refreshAllPanelWidgets();
            });
            tpDragModeBtns[i] = b;
            tpDmSeg.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        dragModeBox.addView(tpDmSeg, marginTopLp(8));
        tapCard.addView(dragModeBox);
        tapCard.addView(makeHairlineDivider(6));
        swTpDragLock = new TogglePillView(this); swTpDragLock.setDarkMode(true);
        tapCard.addView(makeCompactToggleRow("拖拽锁定（边沿续拖）", "拖动到屏幕边缘松手 0.3 秒内可继续拖动", swTpDragLock, v -> {
            trackpadConfig.dragLock = !trackpadConfig.dragLock;
            persistStreamPreferences(); refreshAllPanelWidgets();
        }));
        tapCard.addView(makeHairlineDivider(6));
        swTpBottomRight = new TogglePillView(this); swTpBottomRight.setDarkMode(true);
        tapCard.addView(makeCompactToggleRow("按触控板右下角右键", "单指轻触屏幕右下区域触发右键", swTpBottomRight, v -> {
            trackpadConfig.bottomRightClick = !trackpadConfig.bottomRightClick;
            persistStreamPreferences(); refreshAllPanelWidgets();
        }));
        root.addView(tapCard, marginTopLp(6));

        // 3. 滚动和缩放
        root.addView(makePanelSectionLabel("滚动和缩放"));
        LinearLayout scrollCard = makeSurfaceCard();
        swTpScroll = new TogglePillView(this); swTpScroll.setDarkMode(true);
        scrollCard.addView(makeCompactToggleRow("双指拖动滚动（上下 / 左右）", "支持高精度 2D 平滑滚轮与智能轴锁", swTpScroll, v -> {
            trackpadConfig.twoFingerScroll = !trackpadConfig.twoFingerScroll;
            persistStreamPreferences(); refreshAllPanelWidgets();
        }));
        scrollCard.addView(makeHairlineDivider(6));
        lblTpScrollDir = new TextView(this);
        scrollCard.addView(makeKeyValueRow("滚动方向", lblTpScrollDir, v -> showTrackpadScrollDirDialog()));
        scrollCard.addView(makeHairlineDivider(2));
        swTpInertia = new TogglePillView(this); swTpInertia.setDarkMode(true);
        scrollCard.addView(makeCompactToggleRow("惯性阻尼滚动", "双指轻甩后自然滑行，轻触即停", swTpInertia, v -> {
            trackpadConfig.scrollInertia = !trackpadConfig.scrollInertia;
            persistStreamPreferences(); refreshAllPanelWidgets();
        }));
        scrollCard.addView(makeHairlineDivider(6));
        swTpPinch = new TogglePillView(this); swTpPinch.setDarkMode(true);
        scrollCard.addView(makeCompactToggleRow("双指捏合缩放", "双指张开/捏合缩放网页、文档与图片", swTpPinch, v -> {
            trackpadConfig.pinchZoom = !trackpadConfig.pinchZoom;
            persistStreamPreferences(); refreshAllPanelWidgets();
        }));
        root.addView(scrollCard, marginTopLp(6));

        // 4. 三指手势
        root.addView(makePanelSectionLabel("三指手势"));
        LinearLayout g3Card = makeSurfaceCard();
        g3Card.setPadding(dp(14), dp(4), dp(14), dp(4));
        lblTp3Swipe = new TextView(this);
        g3Card.addView(makeKeyValueRow("三指滑动", lblTp3Swipe, v -> showTrackpadSwipeDialog(true)));
        g3Card.addView(makeHairlineDivider(0));
        lblTp3Tap = new TextView(this);
        g3Card.addView(makeKeyValueRow("三指轻触", lblTp3Tap, v -> showTrackpadTapDialog(true)));
        root.addView(g3Card, marginTopLp(6));

        // 5. 四指手势
        root.addView(makePanelSectionLabel("四指手势"));
        LinearLayout g4Card = makeSurfaceCard();
        g4Card.setPadding(dp(14), dp(4), dp(14), dp(4));
        lblTp4Swipe = new TextView(this);
        g4Card.addView(makeKeyValueRow("四指滑动", lblTp4Swipe, v -> showTrackpadSwipeDialog(false)));
        g4Card.addView(makeHairlineDivider(0));
        lblTp4Tap = new TextView(this);
        g4Card.addView(makeKeyValueRow("四指轻触", lblTp4Tap, v -> showTrackpadTapDialog(false)));
        root.addView(g4Card, marginTopLp(6));

        // 6. 反馈与手势速查
        root.addView(makePanelSectionLabel("提示与手势速查"));
        LinearLayout refCard = makeSurfaceCard();
        swTpHud = new TogglePillView(this); swTpHud.setDarkMode(true);
        refCard.addView(makeCompactToggleRow("顶部手势提示胶囊", "触发多指手势或缩放时短暂显示名称", swTpHud, v -> {
            trackpadConfig.gestureHudEnabled = !trackpadConfig.gestureHudEnabled;
            persistStreamPreferences(); refreshAllPanelWidgets();
        }));
        refCard.addView(makeHairlineDivider(8));
        TextView guide = new TextView(this);
        guide.setText(
                "• 单指：滑动指针 / 轻触左键 / 双击不松手或长按 0.3 秒拖拽（支持续拖）\n"
              + "• 双指：轻触右键 / 上下左右滚轮 / 捏合缩放\n"
              + "• 三指：上滑任务视图 / 下滑显示桌面 / 左右切换窗口 / 轻触搜索\n"
              + "• 四指：左右切换虚拟桌面 / 上下任务视图与桌面 / 轻触通知中心");
        guide.setTextColor(COL_TEXT_SECONDARY);
        guide.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        guide.setLineSpacing(dp(3), 1f);
        guide.setPadding(dp(2), dp(8), dp(2), dp(6));
        refCard.addView(guide);

        Button btnResetTp = makeCompactPillBtn("恢复 Windows 默认设置", false, v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            trackpadConfig.resetDefaults();
            if (virtualControls != null) virtualControls.setCameraSensitivity(trackpadConfig.cursorSpeed);
            persistStreamPreferences();
            refreshAllPanelWidgets();
            Toast.makeText(this, "已恢复 Windows 原生触控板默认配置", Toast.LENGTH_SHORT).show();
        });
        refCard.addView(btnResetTp, marginTopLp(8));
        root.addView(refCard, marginTopLp(6));

        sv.addView(root);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private LinearLayout makeCompactToggleRow(String title, String desc, TogglePillView toggle, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(6), dp(2), dp(4));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(COL_TEXT_PRIMARY);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        t1.setTypeface(null, Typeface.BOLD);
        col.addView(t1);

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.rightMargin = dp(8);
        row.addView(col, colLp);
        row.addView(toggle);

        View.OnClickListener wrapped = v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        };
        toggle.setOnClickListener(wrapped);
        row.setOnClickListener(wrapped);
        return row;
    }

    private void showTrackpadScrollDirDialog() {
        final String[] labels = { "向下滑动向上滚动（Win 默认）", "向下滑动向下滚动（传统）" };
        LiquidGlassDialog.showSingleChoice(this, true, "选择双指滚动方向", labels,
                trackpadConfig.naturalScroll ? 0 : 1, which -> {
                    trackpadConfig.naturalScroll = (which == 0);
                    persistStreamPreferences();
                    refreshAllPanelWidgets();
                });
    }

    private void showTrackpadSwipeDialog(final boolean isThreeFinger) {
        final String[] labels = {
                "切换应用并显示桌面",
                "切换桌面并显示桌面",
                "更改音频和音量",
                "无"
        };
        final int[] vals = {
                WindowsTrackpadEngine.SWIPE_SWITCH_APPS,
                WindowsTrackpadEngine.SWIPE_SWITCH_DESKTOPS,
                WindowsTrackpadEngine.SWIPE_MEDIA_VOLUME,
                WindowsTrackpadEngine.SWIPE_NONE
        };
        int cur = isThreeFinger ? trackpadConfig.threeFingerSwipe : trackpadConfig.fourFingerSwipe;
        int checked = 0;
        for (int i = 0; i < vals.length; i++) if (vals[i] == cur) checked = i;
        LiquidGlassDialog.showSingleChoice(this, true, isThreeFinger ? "三指滑动手势" : "四指滑动手势",
                labels, checked, which -> {
                    if (isThreeFinger) trackpadConfig.threeFingerSwipe = vals[which];
                    else trackpadConfig.fourFingerSwipe = vals[which];
                    persistStreamPreferences();
                    refreshAllPanelWidgets();
                });
    }

    private void showTrackpadTapDialog(final boolean isThreeFinger) {
        final String[] labels = isThreeFinger
                ? new String[]{ "打开搜索 (Win+S)", "鼠标中键", "播放 / 暂停", "无" }
                : new String[]{ "通知中心 (Win+N)", "快速设置 (Win+A)", "鼠标中键", "播放 / 暂停", "无" };
        final int[] vals = isThreeFinger
                ? new int[]{ WindowsTrackpadEngine.TAP_SEARCH, WindowsTrackpadEngine.TAP_MIDDLE_CLICK,
                        WindowsTrackpadEngine.TAP_PLAY_PAUSE, WindowsTrackpadEngine.TAP_NONE }
                : new int[]{ WindowsTrackpadEngine.TAP_NOTIFICATIONS, WindowsTrackpadEngine.TAP_QUICK_SETTINGS,
                        WindowsTrackpadEngine.TAP_MIDDLE_CLICK, WindowsTrackpadEngine.TAP_PLAY_PAUSE,
                        WindowsTrackpadEngine.TAP_NONE };
        int cur = isThreeFinger ? trackpadConfig.threeFingerTap : trackpadConfig.fourFingerTap;
        int checked = 0;
        for (int i = 0; i < vals.length; i++) if (vals[i] == cur) checked = i;
        LiquidGlassDialog.showSingleChoice(this, true, isThreeFinger ? "三指轻触手势" : "四指轻触手势",
                labels, checked, which -> {
                    if (isThreeFinger) trackpadConfig.threeFingerTap = vals[which];
                    else trackpadConfig.fourFingerTap = vals[which];
                    persistStreamPreferences();
                    refreshAllPanelWidgets();
                });
    }

    // --- PAGE 5: < 系统快捷操作 ---
    private View buildShortcutsPanelPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(makeSubPageHeader("系统快捷操作"));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8), dp(14), dp(18));

        Object[][] actions = {
                { "显示桌面", "Win + D", (Runnable) () -> sendShortcut((short) 0x44, (byte) 0x08) },
                { "任务视图", "Win + Tab", (Runnable) () -> sendShortcut((short) 0x09, (byte) 0x08) },
                { "切换窗口", "Alt + Tab", (Runnable) () -> sendShortcut((short) 0x09, (byte) 0x04) },
                { "任务管理器", "Ctrl+Shift+Esc", (Runnable) () -> sendShortcut((short) 0x1B, (byte) 0x03) },
                { "关闭窗口", "Alt + F4", (Runnable) () -> sendShortcut((short) 0x73, (byte) 0x04) },
                { "立即锁屏", "锁定电脑", (Runnable) () -> sendHostRemoteAction("lock", true) },
                { "远程截屏存相册", "保存到手机图片", (Runnable) () -> mainHandler.postDelayed(this::captureRemoteScreenshot, 220) },
                { "区域截图", "Win+Shift+S", (Runnable) () -> sendShortcut((short) 0x53, (byte) 0x09) },
                { "发送剪贴板并粘贴", "同步中文+Ctrl+V", (Runnable) this::sendClipboardToPc },
                { "拉取电脑剪贴板", "同步到手机", (Runnable) () -> pullClipboardFromPc(true) },
                { "剪贴板自动同步", clipboardSyncEnabled ? "当前：已开启" : "当前：已关闭", (Runnable) this::toggleClipboardAutoSync },
                { "3D 视角控制", "灵敏度与拖拽模式", (Runnable) () -> { if (virtualControls != null) virtualControls.openCam3dSettings(); } },
                { "复制", "Ctrl + C", (Runnable) () -> sendShortcut((short) 0x43, (byte) 0x02) },
                { "粘贴", "Ctrl + V", (Runnable) () -> sendShortcut((short) 0x56, (byte) 0x02) },
                { "撤销", "Ctrl + Z", (Runnable) () -> sendShortcut((short) 0x5A, (byte) 0x02) },
                { "锁屏安全解锁", "Ctrl+Alt+Del", (Runnable) () -> sendHostRemoteAction("cad", true) }
        };

        for (int i = 0; i < actions.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = 0; j < 2 && (i + j) < actions.length; j++) {
                final String title = (String) actions[i + j][0];
                final String sub = (String) actions[i + j][1];
                final Runnable act = (Runnable) actions[i + j][2];
                LinearLayout tile = makeSurfaceCard();
                tile.setPadding(dp(12), dp(11), dp(12), dp(11));
                TextView t1 = new TextView(this);
                t1.setText(title);
                t1.setTextColor(COL_TEXT_PRIMARY);
                t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
                t1.setTypeface(null, Typeface.BOLD);
                TextView t2 = new TextView(this);
                t2.setText(sub);
                t2.setTextColor(COL_TEXT_SECONDARY);
                t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
                if ("剪贴板自动同步".equals(title)) lblClipSyncSub = t2;
                tile.addView(t1);
                tile.addView(t2, marginTopLp(2));
                tile.setOnClickListener(v -> {
                    DisplayScaleHelper.vibrateTick(v, this, false);
                    act.run();
                    setPanelOpen(false);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (j > 0) lp.leftMargin = dp(8);
                row.addView(tile, lp);
            }
            root.addView(row, i == 0 ? new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) : marginTopLp(8));
        }

        sv.addView(root);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    // ==================== CONTROL PANEL UI FACTORIES & PICKERS ====================

    private LinearLayout makeSubPageHeader(String title) {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(10), dp(12), dp(14), dp(10));

        ImageView backIv = new ImageView(this);
        backIv.setImageDrawable(StreamIcons.create(StreamIcons.BACK, COL_TEXT_PRIMARY, dp(22)));
        backIv.setPadding(dp(6), dp(6), dp(10), dp(6));
        backIv.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            showPanelPage(PAGE_MAIN);
        });

        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextColor(COL_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setGravity(Gravity.CENTER);

        View spacer = new View(this);
        head.addView(backIv, new LinearLayout.LayoutParams(dp(38), dp(34)));
        head.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(spacer, new LinearLayout.LayoutParams(dp(38), dp(1)));
        return head;
    }

    private LinearLayout makeTopActionTile(int iconKind, String label, boolean active, View.OnClickListener click) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(active ? makeAccentGradient(14) : roundedBg(COL_CARD_BG, 14, COL_CARD_STROKE));
        tile.setPadding(dp(4), dp(10), dp(4), dp(8));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, Color.WHITE, dp(22)));
        tile.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(COL_TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setSingleLine(true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(5);
        tile.addView(tv, tLp);

        tile.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        });
        return tile;
    }

    private LinearLayout makeSimpleTab(String title, View.OnClickListener click) {
        LinearLayout tab = new LinearLayout(this);
        tab.setOrientation(LinearLayout.VERTICAL);
        tab.setGravity(Gravity.CENTER);
        tab.setPadding(dp(6), dp(9), dp(6), dp(7));

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(COL_TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);

        View bar = new View(this);
        bar.setBackground(roundedBg(Color.WHITE, 2, 0));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(16), dp(2.2f));
        bLp.topMargin = dp(4);

        tab.addView(tv);
        tab.addView(bar, bLp);
        tab.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        });
        return tab;
    }

    private LinearLayout makeSurfaceCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedBg(COL_CARD_BG, 16, COL_CARD_STROKE));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        return card;
    }

    private LinearLayout makeNavRow(int iconKind, String title, TextView rightHintTv, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(13), 0, dp(13));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, COL_TEXT_PRIMARY, dp(20)));
        row.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(COL_TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(11);
        row.addView(tv, tLp);

        if (rightHintTv != null) {
            rightHintTv.setTextColor(COL_TEXT_SECONDARY);
            rightHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hLp.rightMargin = dp(4);
            row.addView(rightHintTv, hLp);
        }

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON, COL_TEXT_SECONDARY, dp(15)));
        row.addView(chev, new LinearLayout.LayoutParams(dp(15), dp(15)));

        row.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        });
        return row;
    }

    private LinearLayout makeKeyValueRow(String key, TextView valTv, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(11), 0, dp(11));

        TextView kTv = new TextView(this);
        kTv.setText(key);
        kTv.setTextColor(COL_TEXT_PRIMARY);
        kTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        row.addView(kTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        valTv.setTextColor(COL_TEXT_SECONDARY);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.rightMargin = dp(4);
        row.addView(valTv, vLp);

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(StreamIcons.create(StreamIcons.CHEVRON, COL_TEXT_SECONDARY, dp(14)));
        row.addView(chev, new LinearLayout.LayoutParams(dp(14), dp(14)));

        row.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        });
        return row;
    }

    private LinearLayout makeSwitchCardRow(int iconKind, String title, String desc,
                                           TogglePillView toggle, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(StreamIcons.create(iconKind, COL_TEXT_PRIMARY, dp(21)));
        row.addView(iv, new LinearLayout.LayoutParams(dp(21), dp(21)));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(COL_TEXT_PRIMARY);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.3f);
        t1.setTypeface(null, Typeface.BOLD);
        textCol.addView(t1);

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = dp(10);
        colLp.rightMargin = dp(10);
        row.addView(textCol, colLp);
        row.addView(toggle);

        View.OnClickListener wrapped = v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            click.onClick(v);
        };
        toggle.setOnClickListener(wrapped);
        row.setOnClickListener(wrapped);
        return row;
    }

    private TextView makePanelSectionLabel(String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(COL_TEXT_SECONDARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setPadding(dp(4), dp(12), dp(4), dp(2));
        return tv;
    }

    private View makeHairlineDivider(int topDp) {
        View d = new View(this);
        d.setBackgroundColor(COL_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(0.8f));
        lp.topMargin = dp(topDp);
        d.setLayoutParams(lp);
        return d;
    }

    private Button makeCompactPillBtn(String text, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setBackground(primary ? makeAccentGradient(11) : roundedBg(0xFF283040, 11, COL_CARD_STROKE));
        b.setPadding(dp(16), dp(9), dp(16), dp(9));
        b.setOnClickListener(l);
        return b;
    }

    private void showVddModePickerDialog() {
        double phoneAsp = (double) Math.max(640, phoneRawW) / Math.max(360, phoneRawH);
        int[] k4 = computeAspectMatchedRes(phoneAsp, 3840, 2160);
        final String[] labels = {
                "等比 4K (" + k4[0] + "×" + k4[1] + ")",
                "手机原生 (" + phoneNativeW + "×" + phoneNativeH + ")",
                "自定义 (" + customVddWidth + "×" + customVddHeight + ")"
        };
        LiquidGlassDialog.showSingleChoice(this, true, "虚拟屏分辨率", labels, vddLockMode, which -> {
            if (which == 2) {
                showCustomVddInputDialog();
                return;
            }
            vddLockMode = which;
            int[] lock = resolveLockedVirtualDisplayRes();
            persistStreamPreferences();
            applyQualityLevelParams(qualityLevel);
            refreshAllPanelWidgets();
            applyLockedVddNow(lock[0], lock[1]);
        });
    }

    private void showCustomVddInputDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(8));

        android.widget.EditText etW = new android.widget.EditText(this);
        etW.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etW.setText(String.valueOf(customVddWidth));
        etW.setTextColor(Color.WHITE);
        etW.setHint("宽 (640-4096)");
        etW.setHintTextColor(0xFF94A3B8);
        etW.setBackground(roundedBg(0xFF1E293B, 10, COL_CARD_STROKE));
        etW.setPadding(dp(10), dp(8), dp(10), dp(8));

        TextView mul = new TextView(this);
        mul.setText("  ×  ");
        mul.setTextColor(Color.WHITE);
        mul.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);

        android.widget.EditText etH = new android.widget.EditText(this);
        etH.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etH.setText(String.valueOf(customVddHeight));
        etH.setTextColor(Color.WHITE);
        etH.setHint("高 (360-2160)");
        etH.setHintTextColor(0xFF94A3B8);
        etH.setBackground(roundedBg(0xFF1E293B, 10, COL_CARD_STROKE));
        etH.setPadding(dp(10), dp(8), dp(10), dp(8));

        box.addView(etW, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(mul);
        box.addView(etH, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("自定义虚拟屏分辨率 (宽 × 高)")
                .setMessage("输入任意目标虚拟屏像素（将自动 8 像素对齐并锁定在被控端）：")
                .setView(box)
                .setPositiveButton("应用并锁定", (d, w) -> {
                    try {
                        int cw = Integer.parseInt(etW.getText().toString().trim());
                        int ch = Integer.parseInt(etH.getText().toString().trim());
                        customVddWidth = Math.max(640, Math.min(4096, (cw / 8) * 8));
                        customVddHeight = Math.max(360, Math.min(2160, (ch / 8) * 8));
                        vddLockMode = 2;
                        persistStreamPreferences();
                        applyQualityLevelParams(qualityLevel);
                        refreshAllPanelWidgets();
                        applyLockedVddNow(customVddWidth, customVddHeight);
                    } catch (Throwable ex) {
                        Toast.makeText(this, "请输入有效的整数分辨率", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void applyLockedVddNow(int lockW, int lockH) {
        NativeStreamClient nc = nativeClient;
        if (nc != null && nc.isConnected()) {
            new Thread(() -> {
                preparePcVirtualDisplayForPhone(nc, activeResolvedHost, lockW, lockH, 120);
                monitorWidth = lockW;
                monitorHeight = lockH;
                mainHandler.post(() -> {
                    applyQualityLevelParams(qualityLevel);
                    refreshAllPanelWidgets();
                    applyLiveReconfig(null);
                });
            }, "MS8-LockVdd").start();
        }
    }

    private void showDpiScalePickerDialog() {
        final int[] scales = { 100, 125, 150, 175, 200, 250 };
        final String[] labels = { "100%", "125%", "150%", "175%", "200%", "250%" };
        int checked = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < scales.length; i++) {
            int diff = Math.abs(scales[i] - hostDpiScale);
            if (diff < bestDiff) { bestDiff = diff; checked = i; }
        }
        LiquidGlassDialog.showSingleChoice(this, true, "系统缩放", labels, checked, which -> {
            int targetScale = scales[which];
            preferredHostDpiScale = targetScale;
            hostDpiScale = targetScale;
            persistStreamPreferences(true);
            refreshAllPanelWidgets();
            applyHostDpiScaleAsync(targetScale);
        });
    }

    private void applyHostDpiScaleAsync(final int scale) {
        final NativeStreamClient ncRef = nativeClient;
        if (ncRef == null && activeResolvedHost.isEmpty()) return;
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("scale", scale);
                String effectiveAuth = endpoint.auth != null ? endpoint.auth : "";
                body.put("auth", effectiveAuth);
                String resp = null;
                if (ncRef != null) {
                    NativeStreamClient.RpcResult r = ncRef.callRpc("/api/v1/set-dpi", body, 4000);
                    if (r != null && r.status == 200) resp = r.bodyUtf8();
                }
                if (resp == null && !isWanPenetration && !activeResolvedHost.isEmpty()) {
                    String url = "http://" + GameStreamHttp.formatUrlHost(activeResolvedHost) + ":" + activeCoordPort + "/api/v1/set-dpi";
                    resp = GameStreamHttp.postJson(url, body.toString(), 4000);
                }
                if (resp != null && !resp.isEmpty()) {
                    JSONObject obj = new JSONObject(resp);
                    int applied = obj.optInt("scale", scale);
                    if (applied >= 100 && applied <= 250) {
                        mainHandler.post(() -> {
                            preferredHostDpiScale = applied;
                            hostDpiScale = applied;
                            persistStreamPreferences();
                            refreshAllPanelWidgets();
                        });
                    }
                }
            } catch (Throwable ignored) {}
        }, "NovaLink-SetDpi").start();
    }

    private void showResolutionPickerDialog() {
        double aspect = getActiveDisplayAspect();
        int[] k4 = computeAspectMatchedRes(aspect, 3840, 2160);
        int[] k2 = computeAspectMatchedRes(aspect, 2560, 1440);
        int[] fhd = computeAspectMatchedRes(aspect, 1920, 1080);
        int[] hd = computeAspectMatchedRes(aspect, 1280, 720);
        final String[] labels = {
                "原画 4K (" + k4[0] + "×" + k4[1] + ")",
                "高清 2K (" + k2[0] + "×" + k2[1] + ")",
                "清晰 1080P (" + fhd[0] + "×" + fhd[1] + ")",
                "流畅 720P (" + hd[0] + "×" + hd[1] + ")"
        };
        LiquidGlassDialog.showSingleChoice(this, true, "分辨率", labels, qualityLevel, which -> {
            switchQualityLevelLive(which);
        });
    }

    private void showCodecPickerDialog() {
        final String[] labels = { "自动", "AV1", "HEVC", "H.264" };
        final String[] values = { "auto", "av1", "hevc", "h264" };
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equalsIgnoreCase(preferredCodec)) { checked = i; break; }
        }
        LiquidGlassDialog.showSingleChoice(this, true, "编码格式", labels, checked, which -> {
            preferredCodec = values[which];
            persistStreamPreferences();
            refreshAllPanelWidgets();
            applyLiveReconfig(null);
        });
    }

    private void applyLiveReconfig(String toastMsg) {
        NativeStreamClient nc = nativeClient;
        if (nc != null && nc.isConnected()) {
            nc.sendReconfig(requestedWidth, requestedHeight, requestedFps, requestedBitrateKbps,
                    preferredCodec, hdrEnabled, trueColor444Enabled);
        }
    }

    private void showScaleModePickerDialog() {
        final String[] labels = { "铺满全屏", "无黑边裁切", "保持原比例" };
        LiquidGlassDialog.showSingleChoice(this, true, "画面比例", labels, scaleMode, which -> {
            scaleMode = which;
            persistStreamPreferences();
            updateSurfaceLayout();
            refreshAllPanelWidgets();
        });
    }

    private void showAutoHidePickerDialog() {
        final String[] labels = { "悬浮开关（常亮显示）", "悬浮开关（3 秒淡出半透明）", "极简边缘小条" };
        LiquidGlassDialog.showSingleChoice(this, true, "悬浮开关显示模式", labels, toolbarHideMode, which -> {
            toolbarHideMode = which;
            persistStreamPreferences();
            if (which == HIDE_NEVER) {
                setDockCollapsed(false);
                if (miniFloatToggle != null) miniFloatToggle.animate().alpha(1f).setDuration(150).start();
            }
            refreshAllPanelWidgets();
        });
    }

    private void toggleScreenOrientation() {
        isPortraitMode = !isPortraitMode;
        if (panelOpen) {
            setPanelOpen(false);
        }
        setRequestedOrientation(isPortraitMode
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        mainHandler.post(() -> {
            applyTrueFullscreen();
            if (rootLayout != null) rootLayout.requestApplyInsets();
            updateSurfaceLayout();
            updateOverlayLayoutsForViewport();
        });
    }

    private void enterPipWindowMode() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                setPanelOpen(false);
                int rw = Math.max(16, width);
                int rh = Math.max(9, height);
                // Android PiP requires aspect ratio between 1:2.39 and 2.39:1
                double r = (double) rw / rh;
                if (r > 2.35) { rw = 235; rh = 100; }
                else if (r < 0.43) { rw = 100; rh = 235; }
                PictureInPictureParams params = new PictureInPictureParams.Builder()
                        .setAspectRatio(new Rational(rw, rh))
                        .build();
                enterPictureInPictureMode(params);
            } catch (Throwable t) {
                Toast.makeText(this, "当前系统不支持小窗模式：" + t.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(this, "小窗模式需要 Android 8.0 及以上系统", Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshAllPanelWidgets() {
        refreshDynamicIslandWidgets(true);
        if (tileSound != null) {
            tileSound.setBackground(audioEnabled ? makeAccentGradient(14) : roundedBg(COL_CARD_BG, 14, COL_CARD_STROKE));
        }
        if (ivSoundIcon != null) {
            ivSoundIcon.setImageDrawable(StreamIcons.create(
                    audioEnabled ? StreamIcons.SOUND_ON : StreamIcons.SOUND_OFF, Color.WHITE, dp(22)));
        }

        int curProf = virtualControls != null ? virtualControls.getProfile() : VirtualButtonConfig.PROFILE_OFF;
        if (swKeymap != null) swKeymap.setChecked(curProf != VirtualButtonConfig.PROFILE_OFF);
        if (lblKeymapSub != null) {
            lblKeymapSub.setText(curProf == VirtualButtonConfig.PROFILE_OFF
                    ? "开启后显示游戏 / 办公虚拟键位"
                    : "当前方案：" + (virtualControls != null ? virtualControls.getActiveSchemeName() : VirtualButtonConfig.profileShortName(curProf)));
        }
        if (swMouseButtons != null) swMouseButtons.setChecked(showMouseButtonsPad);

        final int[] segModes = { INPUT_TRACKPAD, INPUT_NATIVE_TOUCH };
        for (int i = 0; i < 2; i++) {
            boolean on = (segModes[i] == inputMode);
            if (segInputTabs[i] != null) segInputTabs[i].setBackground(on ? makeAccentGradient(10) : null);
            if (segInputTexts[i] != null) {
                segInputTexts[i].setTextColor(on ? Color.WHITE : COL_TEXT_SECONDARY);
                segInputTexts[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            }
            if (segInputBars[i] != null) segInputBars[i].setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        }

        // Display page
        final int[] fpsChoices = { 30, 60, 90, 120 };
        for (int i = 0; i < 4; i++) {
            boolean on = (requestedFps == fpsChoices[i]);
            if (fpsTabs[i] != null) fpsTabs[i].setBackground(on ? makeAccentGradient(12) : null);
            if (fpsTexts[i] != null) {
                fpsTexts[i].setTextColor(on ? Color.WHITE : COL_TEXT_SECONDARY);
                fpsTexts[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            }
            if (fpsBars[i] != null) fpsBars[i].setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        }
        if (tabModePreset != null && tabModeCustom != null) {
            tabModePreset.setBackground(!customBitrateMode ? makeAccentGradient(9) : null);
            tabModeCustom.setBackground(customBitrateMode ? makeAccentGradient(9) : null);
            barModePreset.setVisibility(!customBitrateMode ? View.VISIBLE : View.INVISIBLE);
            barModeCustom.setVisibility(customBitrateMode ? View.VISIBLE : View.INVISIBLE);
            presetTierRow.setVisibility(!customBitrateMode ? View.VISIBLE : View.GONE);
            customBitrateBox.setVisibility(customBitrateMode ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < 4; i++) {
            boolean on = (i == qualityLevel);
            if (mainQualTabs[i] != null) mainQualTabs[i].setBackground(on ? makeAccentGradient(10) : null);
            if (mainQualTvs[i] != null) {
                mainQualTvs[i].setTextColor(on ? Color.WHITE : COL_TEXT_SECONDARY);
                mainQualTvs[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            }
            if (mainQualBars[i] != null) mainQualBars[i].setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        }
        for (int i = 0; i < 4; i++) {
            boolean on = (i == qualityLevel);
            if (tierTabs[i] != null) tierTabs[i].setBackground(on ? makeAccentGradient(10) : null);
            if (tierTitleTvs[i] != null) {
                tierTitleTvs[i].setTextColor(on ? Color.WHITE : COL_TEXT_PRIMARY);
                tierTitleTvs[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            }
            if (tierSubTvs[i] != null) tierSubTvs[i].setTextColor(on ? 0xFFE0F2FE : COL_TEXT_SECONDARY);
            if (tierBars[i] != null) tierBars[i].setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        }
        updateTrafficEstimateUi();
        if (btnApplyDisplayNow != null) btnApplyDisplayNow.setVisibility(displayConfigDirty ? View.VISIBLE : View.GONE);
        if (lblPcDisplayTitle != null) lblPcDisplayTitle.setText(pcDisplayName);
        if (lblDisplayResVal != null) lblDisplayResVal.setText(requestedWidth + "×" + requestedHeight);
        if (lblDisplayDpiVal != null) lblDisplayDpiVal.setText(hostDpiScale + "%");
        if (lblDisplayScaleVal != null) {
            lblDisplayScaleVal.setText(scaleMode == SCALE_STRETCH_FILL ? "铺满全屏"
                    : scaleMode == SCALE_CROP_FILL ? "无黑边裁切" : "保持原比例");
        }
        if (swAvoidCutout != null) swAvoidCutout.setChecked(avoidCutout);
        if (lblVddModeVal != null) {
            int[] lock = resolveLockedVirtualDisplayRes();
            String prefix = vddLockMode == 0 ? "等比4K " : (vddLockMode == 1 ? "原生 " : "自定义 ");
            lblVddModeVal.setText(prefix + lock[0] + "×" + lock[1]);
        }
        if (swHdr10 != null) swHdr10.setChecked(hdrEnabled);
        if (swTrueColor444 != null) swTrueColor444.setChecked(trueColor444Enabled);
        if (lblCodecVal != null) {
            lblCodecVal.setText("auto".equalsIgnoreCase(preferredCodec) ? "自动 (AV1/HEVC)"
                    : preferredCodec.toUpperCase(java.util.Locale.US));
        }

        if (lblRowDisplayHint != null) {
            lblRowDisplayHint.setText(qualityLevelLabel(qualityLevel) + " · " + requestedFps + "帧");
        }

        // Security page
        if (swLockOnExit != null) swLockOnExit.setChecked(lockHostOnExit);
        if (swMuteHost != null) swMuteHost.setChecked(muteHostDuringStream);
        if (swRestoreAudio != null) swRestoreAudio.setChecked(restoreHostAudioOnExit);
        if (lblPrivacyState != null) lblPrivacyState.setText(privacyBlackScreen ? "已开启黑屏" : "关闭实体屏");

        // Peripherals page
        for (int i = 0; i < profileBtns.length; i++) {
            if (profileBtns[i] == null) continue;
            boolean on = (i == curProf);
            profileBtns[i].setBackground(on ? makeAccentGradient(10) : roundedBg(COL_CARD_SUB, 10, COL_CARD_STROKE));
            profileBtns[i].setTextColor(on ? Color.WHITE : COL_TEXT_SECONDARY);
        }
        if (lblDrawerSens != null && virtualControls != null) {
            lblDrawerSens.setText(String.format(Locale.US, "视角滑动 / 指针灵敏度：%.1fx", virtualControls.getCameraSensitivity()));
        }
        if (swHapticFeedback != null) swHapticFeedback.setChecked(DisplayScaleHelper.isHapticEnabled(this));

        // More page
        String rttStr = lastMeasuredRttMs > 0 ? (lastMeasuredRttMs + " ms") : (showHud ? "已开启" : "已隐藏");
        if (lblRowMoreHint != null) lblRowMoreHint.setText(rttStr);
        if (lblMoreNetRtt != null) lblMoreNetRtt.setText(rttStr + (showHud ? " · 显示中" : " · 已隐藏"));
        if (swSmartWanOpt != null) swSmartWanOpt.setChecked(p2pSmartOpt);
        if (lblAutoHideVal != null) {
            lblAutoHideVal.setText(toolbarHideMode == HIDE_NEVER ? "永不隐藏"
                    : toolbarHideMode == HIDE_FADE_3S ? "3秒淡出" : "边缘胶囊");
        }

        // Trackpad settings page + main panel quick drag switcher
        boolean isTrackpad = (inputMode == INPUT_TRACKPAD);
        if (trackpadDragQuickRow != null) trackpadDragQuickRow.setVisibility(isTrackpad ? View.VISIBLE : View.GONE);
        if (trackpadDragQuickDivider != null) trackpadDragQuickDivider.setVisibility(isTrackpad ? View.VISIBLE : View.GONE);
        if (trackpadConfig != null) {
            final int[] quickDmVals = {
                    WindowsTrackpadEngine.DRAG_MODE_DOUBLE_TAP,
                    WindowsTrackpadEngine.DRAG_MODE_LONG_PRESS
            };
            for (int i = 0; i < 2; i++) {
                boolean on = (trackpadConfig.dragMode == quickDmVals[i]);
                if (mainDragModeBtns[i] != null) {
                    mainDragModeBtns[i].setBackground(on ? makeAccentGradient(7) : null);
                    mainDragModeBtns[i].setTextColor(on ? Color.WHITE : COL_TEXT_SECONDARY);
                    mainDragModeBtns[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
                }
            }
            for (int i = 0; i < 3; i++) {
                boolean on = (trackpadConfig.dragMode == i);
                if (tpDragModeBtns[i] != null) {
                    tpDragModeBtns[i].setBackground(on ? makeAccentGradient(8) : null);
                    tpDragModeBtns[i].setTextColor(on ? Color.WHITE : COL_TEXT_SECONDARY);
                    tpDragModeBtns[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
                }
            }
            if (lblTpDragModeDesc != null) {
                lblTpDragModeDesc.setText(WindowsTrackpadEngine.TrackpadConfig.dragModeDesc(trackpadConfig.dragMode));
            }
            if (lblRowTrackpadHint != null) {
                lblRowTrackpadHint.setText(WindowsTrackpadEngine.TrackpadConfig.dragModeLabel(trackpadConfig.dragMode)
                        + String.format(Locale.US, " · %.1fx", trackpadConfig.cursorSpeed));
            }
            if (lblTpSpeedVal != null) {
                lblTpSpeedVal.setText(String.format(Locale.US, "光标移动速度：%.1fx", trackpadConfig.cursorSpeed));
            }
            if (sbTpSpeed != null) {
                sbTpSpeed.setProgress(Math.max(0, Math.min(30, Math.round((trackpadConfig.cursorSpeed - 0.5f) * 10f))));
            }
            if (swTpAccel != null) swTpAccel.setChecked(trackpadConfig.pointerAcceleration);
            if (swTpTapClick != null) swTpTapClick.setChecked(trackpadConfig.singleFingerTap);
            if (swTpTwoRight != null) swTpTwoRight.setChecked(trackpadConfig.twoFingerRightClick);
            if (swTpDragLock != null) swTpDragLock.setChecked(trackpadConfig.dragLock);
            if (swTpBottomRight != null) swTpBottomRight.setChecked(trackpadConfig.bottomRightClick);
            if (swTpScroll != null) swTpScroll.setChecked(trackpadConfig.twoFingerScroll);
            if (lblTpScrollDir != null) {
                lblTpScrollDir.setText(trackpadConfig.naturalScroll ? "向下滑向上滚" : "传统方向");
            }
            if (swTpInertia != null) swTpInertia.setChecked(trackpadConfig.scrollInertia);
            if (swTpPinch != null) swTpPinch.setChecked(trackpadConfig.pinchZoom);
            if (lblTp3Swipe != null) lblTp3Swipe.setText(WindowsTrackpadEngine.TrackpadConfig.swipePresetLabel(trackpadConfig.threeFingerSwipe));
            if (lblTp3Tap != null) lblTp3Tap.setText(WindowsTrackpadEngine.TrackpadConfig.tapActionLabel(trackpadConfig.threeFingerTap));
            if (lblTp4Swipe != null) lblTp4Swipe.setText(WindowsTrackpadEngine.TrackpadConfig.swipePresetLabel(trackpadConfig.fourFingerSwipe));
            if (lblTp4Tap != null) lblTp4Tap.setText(WindowsTrackpadEngine.TrackpadConfig.tapActionLabel(trackpadConfig.fourFingerTap));
            if (swTpHud != null) swTpHud.setChecked(trackpadConfig.gestureHudEnabled);
        }
        I18n.localizeViewTree(panelContainer);
    }

    private void updateTrafficEstimateUi() {
        int mbps = Math.max(4, requestedBitrateKbps / 1000);
        int mbPerMin = Math.round(mbps * 7.5f);
        if (lblCustomBitrateVal != null) {
            lblCustomBitrateVal.setText(I18n.t("自定义串流码率：" + mbps + " Mbps"));
        }
        if (lblTrafficEstimate != null) {
            lblTrafficEstimate.setText(I18n.t("使用移动流量时，预估消耗：约 " + mbPerMin + " MB/分钟"));
        }
    }

    // ==================== PC REMOTE ACTIONS & DISPLAY QUERY ====================

    private void sendHostRemoteAction(final String action, final boolean showToast) {
        final NativeStreamClient ncRef = nativeClient;
        if (ncRef == null && activeResolvedHost.isEmpty()) return;
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("action", action);
                String effectiveAuth = endpoint.auth != null ? endpoint.auth : "";
                body.put("auth", effectiveAuth);

                String resp = null;
                if (ncRef != null) {
                    NativeStreamClient.RpcResult r = ncRef.callRpc("/api/v1/remote-action", body, 4000);
                    if (r != null && r.status == 200) resp = r.bodyUtf8();
                }
                if (resp == null && !isWanPenetration && !activeResolvedHost.isEmpty()) {
                    String url = "http://" + GameStreamHttp.formatUrlHost(activeResolvedHost) + ":" + activeCoordPort
                            + "/api/v1/remote-action";
                    resp = GameStreamHttp.postJson(url, body.toString(), 4000);
                }
                if (showToast && resp != null) {
                    JSONObject obj = new JSONObject(resp);
                    String msg = obj.optString("message", "已执行远程指令");
                    mainHandler.post(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
                }
            } catch (Exception e) {
                if (showToast) {
                    mainHandler.post(() -> Toast.makeText(this, "远程操作失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
                }
            }
        }, "MoonShine-RemoteAction").start();
    }

    private void fetchPcDisplaysAsync() {
        final NativeStreamClient ncRef = nativeClient;
        if (ncRef == null && activeResolvedHost.isEmpty()) return;
        new Thread(() -> {
            try {
                String body = null;
                if (ncRef != null) {
                    NativeStreamClient.RpcResult r = ncRef.callRpc("/api/v1/displays", new JSONObject(), 3000);
                    if (r != null && r.status == 200) body = r.bodyUtf8();
                }
                if (body == null && !isWanPenetration && !activeResolvedHost.isEmpty()) {
                    String url = "http://" + GameStreamHttp.formatUrlHost(activeResolvedHost) + ":" + activeCoordPort
                            + "/api/v1/displays?auth=" + URLEncoder.encode(endpoint.auth != null ? endpoint.auth : "", "UTF-8");
                    HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setConnectTimeout(2000);
                    conn.setReadTimeout(2500);
                    if (conn.getResponseCode() == 200) {
                        body = readStreamUtf8(conn.getInputStream());
                    }
                }
                if (body != null && !body.isEmpty()) {
                    JSONObject j = new JSONObject(body);
                    boolean priv = j.optBoolean("privacyMode", false);
                    boolean hasVdd = j.optBoolean("hasVirtual", false);
                    int activeDpi = j.optInt("activeDpiScale", hostDpiScale);
                    JSONArray arr = j.optJSONArray("displays");
                    String picked = hasVdd ? "虚拟屏 1 (2K 120Hz)" : "主物理显示器";
                    if (arr != null && arr.length() > 0) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject d = arr.getJSONObject(i);
                            if (d.optBoolean("isVirtual")) {
                                picked = "虚拟屏 1 (" + d.optInt("width") + "×" + d.optInt("height") + "@" + d.optInt("hz") + "Hz)";
                                break;
                            } else if (d.optBoolean("isPrimary")) {
                                picked = "主显示器 (" + d.optInt("width") + "×" + d.optInt("height") + ")";
                            }
                        }
                    }
                    final String finalName = picked;
                    final int finalDpi = (activeDpi >= 100 && activeDpi <= 250) ? activeDpi : hostDpiScale;
                    mainHandler.post(() -> {
                        pcDisplayName = finalName;
                        privacyBlackScreen = priv;
                        hostDpiScale = finalDpi;
                        if (lblPcDisplayTitle != null) lblPcDisplayTitle.setText(pcDisplayName);
                        if (lblDisplayDpiVal != null) lblDisplayDpiVal.setText(hostDpiScale + "%");
                        if (lblPrivacyState != null) lblPrivacyState.setText(privacyBlackScreen ? "已开启" : "已关闭");
                    });
                }
            } catch (Throwable ignored) {}
        }, "MoonShine-Displays").start();
    }

    private static String readStreamUtf8(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int n;
        while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
        is.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    // ==================== TWO-WAY CLIPBOARD SYNC ====================

    private void setupTwoWayClipboardSync() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                clipChangedListener = () -> {
                    if (!clipboardSyncEnabled || isApplyingRemoteClip || !streamStarted.get()) return;
                    try {
                        if (cm.hasPrimaryClip()) {
                            ClipData clip = cm.getPrimaryClip();
                            if (clip != null && clip.getItemCount() > 0) {
                                CharSequence cs = clip.getItemAt(0).coerceToText(this);
                                if (cs != null && cs.length() > 0) {
                                    String txt = cs.toString();
                                    if (!txt.equals(lastSyncedClipText)) {
                                        pushClipboardToPc(txt, false, false);
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                };
                cm.addPrimaryClipChangedListener(clipChangedListener);
            }
        } catch (Throwable ignored) {}
        mainHandler.removeCallbacks(clipPollRunnable);
        mainHandler.postDelayed(clipPollRunnable, 12000);
    }

    private void toggleClipboardAutoSync() {
        clipboardSyncEnabled = !clipboardSyncEnabled;
        getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE).edit().putBoolean("clipboard_auto_sync", clipboardSyncEnabled).apply();
        if (lblClipSyncSub != null) {
            lblClipSyncSub.setText(clipboardSyncEnabled ? "当前：已开启" : "当前：已关闭");
        }
        Toast.makeText(this, clipboardSyncEnabled ? "📋 已开启双向剪贴板自动同步" : "已关闭剪贴板自动同步", Toast.LENGTH_SHORT).show();
    }

    private void pushClipboardToPc(final String rawText, final boolean alsoPaste, final boolean showToast) {
        if (!streamStarted.get() || rawText == null) return;
        final String text = rawText.length() > 32768 ? rawText.substring(0, 32768) : rawText;
        lastSyncedClipText = text;
        final NativeStreamClient ncRef = nativeClient;
        clipExec.execute(() -> {
            try {
                if (ncRef != null) {
                    JSONObject body = new JSONObject();
                    body.put("text", text);
                    body.put("paste", alsoPaste);
                    NativeStreamClient.RpcResult r = ncRef.callRpc("/api/v1/clipboard", body, 2500);
                    if (r != null && r.status == 200 && r.body != null) {
                        JSONObject resp = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
                        long seq = resp.optLong("seq", -1);
                        if (seq > 0) lastRemoteClipSeq = seq;
                        if (showToast) {
                            runOnUiThread(() -> Toast.makeText(this,
                                    alsoPaste ? ("📋 已同步并粘贴 (" + text.length() + " 字)") : ("📋 已同步到电脑剪贴板"),
                                    Toast.LENGTH_SHORT).show());
                        }
                        return;
                    }
                }
                if (alsoPaste) {
                    StreamInputRouter.sendUtf8Text(text.length() > 1500 ? text.substring(0, 1500) : text);
                    if (showToast) {
                        runOnUiThread(() -> Toast.makeText(this, "已发送剪贴板文本 (" + text.length() + " 字)", Toast.LENGTH_SHORT).show());
                    }
                }
            } catch (Throwable t) {
                if (showToast) {
                    runOnUiThread(() -> Toast.makeText(this, "剪贴板同步失败: " + t.getMessage(), Toast.LENGTH_SHORT).show());
                }
            }
        });
    }

    private void pullClipboardFromPc(final boolean manual) {
        final NativeStreamClient ncRef = nativeClient;
        if (ncRef == null || !streamStarted.get()) {
            if (manual) Toast.makeText(this, "尚未建立串流连接", Toast.LENGTH_SHORT).show();
            return;
        }
        clipExec.execute(() -> {
            try {
                NativeStreamClient.RpcResult r = ncRef.callRpc("/api/v1/clipboard", new JSONObject(), 2000);
                if (r == null || r.status != 200 || r.body == null) {
                    if (manual) runOnUiThread(() -> Toast.makeText(this, "未能拉取电脑剪贴板（请确认电脑端已开启同步）", Toast.LENGTH_SHORT).show());
                    return;
                }
                JSONObject resp = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
                if (!resp.optBoolean("ok", false)) return;
                long seq = resp.optLong("seq", -1);
                String text = resp.optString("text", "");
                if (!manual && (seq == lastRemoteClipSeq || text.isEmpty() || text.equals(lastSyncedClipText))) {
                    return;
                }
                lastRemoteClipSeq = seq;
                if (text.isEmpty()) {
                    if (manual) runOnUiThread(() -> Toast.makeText(this, "电脑剪贴板当前为空", Toast.LENGTH_SHORT).show());
                    return;
                }
                lastSyncedClipText = text;
                runOnUiThread(() -> {
                    try {
                        isApplyingRemoteClip = true;
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("NovaLink", text));
                        }
                        Toast.makeText(this, "📋 已同步电脑剪贴板 (" + text.length() + " 字)", Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {
                    } finally {
                        mainHandler.postDelayed(() -> isApplyingRemoteClip = false, 350);
                    }
                });
            } catch (Throwable ignored) {}
        });
    }

    // ==================== INPUT HANDLING (DIRECT MOUSE / TRACKPAD / NATIVE TOUCH) ====================

    private void sendClipboardToPc() {
        if (!streamStarted.get()) {
            Toast.makeText(this, "尚未建立串流连接", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence cs = clip.getItemAt(0).coerceToText(this);
                    if (cs != null && cs.length() > 0) {
                        pushClipboardToPc(cs.toString(), true, true);
                        return;
                    }
                }
            }
            Toast.makeText(this, "手机剪贴板为空", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "读取剪贴板失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @SuppressWarnings("deprecation")
    private void toggleSoftKeyboard() {
        hiddenImeInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(hiddenImeInput, InputMethodManager.SHOW_IMPLICIT);
    }

    private void sendShortcut(short vkCode, byte modifier) {
        if (!streamStarted.get()) return;
        short keyMap = (short) (0x8000 | (vkCode & 0xFF));
        StreamInputRouter.sendKeyboardInput(keyMap, (byte) 0x03, modifier, (byte) 0);
        mainHandler.postDelayed(() -> {
            if (streamStarted.get()) StreamInputRouter.sendKeyboardInput(keyMap, (byte) 0x04, modifier, (byte) 0);
        }, 50);
    }

    private void setupExternalPeripherals() {
        peripheralManager = new com.moonshinelink.app.input.PeripheralInputManager(this);
        peripheralManager.startListening((devices, added, removed) -> {
            refreshStreamPeripheralsUi(devices);
            if (added != null) {
                Toast.makeText(this, "🔌 已自动识别外设：" + added.icon() + " " + added.name, Toast.LENGTH_SHORT).show();
            } else if (removed != null) {
                Toast.makeText(this, "🔌 外设已断开：" + removed.name, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void refreshStreamPeripheralsUi(java.util.List<com.moonshinelink.app.input.PeripheralInputManager.DeviceInfo> devices) {
        if (tvPeripheralsSummary == null || peripheralsDeviceListBox == null) return;
        peripheralsDeviceListBox.removeAllViews();
        if (devices == null || devices.isEmpty()) {
            tvPeripheralsSummary.setText("未接入外接设备（插拔 USB-C / 蓝牙键鼠与手柄将自动识别）");
            return;
        }
        tvPeripheralsSummary.setText("已自动识别 " + devices.size() + " 台外接外设 · 实时透传就绪");
        for (com.moonshinelink.app.input.PeripheralInputManager.DeviceInfo d : devices) {
            TextView row = new TextView(this);
            row.setText(d.icon() + " " + d.name + "  [" + d.badge + "]");
            row.setTextColor(0xFFF5DAA2);
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.3f);
            row.setPadding(dp(2), dp(2), dp(2), dp(2));
            peripheralsDeviceListBox.addView(row);
        }
    }

    private void toggleAndroidPointerCapture(boolean enable) {
        pointerCaptureLocked = enable;
        if (swPointerCapture != null) swPointerCapture.setChecked(enable);
        if (Build.VERSION.SDK_INT >= 26 && surfaceView != null) {
            try {
                if (enable) {
                    setPanelOpen(false);
                    surfaceView.requestFocus();
                    surfaceView.requestPointerCapture();
                    Toast.makeText(this, "已开启外接鼠标 3D 锁鼠（按 Esc 或点悬浮球退出）", Toast.LENGTH_SHORT).show();
                } else {
                    surfaceView.releasePointerCapture();
                    Toast.makeText(this, "已退出外接鼠标 3D 锁鼠", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable ignored) {}
        }
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (streamStarted.get() && peripheralManager != null && !panelOpen) {
            if (peripheralManager.handleGenericMotionEvent(event, surfaceView, width, height,
                    extMouseKeyboardEnabled, extGamepadEnabled)) {
                return true;
            }
        }
        return super.onGenericMotionEvent(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (streamStarted.get() && !panelOpen) {
            if (peripheralManager != null && peripheralManager.handlePhysicalKeyEvent(event, extMouseKeyboardEnabled, extGamepadEnabled)) {
                return true;
            }
            int code = event.getKeyCode();
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (code == KeyEvent.KEYCODE_DEL) { sendShortcut((short) 0x08, (byte) 0); return true; }
                else if (code == KeyEvent.KEYCODE_ENTER) { sendShortcut((short) 0x0D, (byte) 0); return true; }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void confirmPowerAction(String label, String actionCode) {
        LiquidGlassDialog.showConfirm(this, true, "确认远程" + label + "？",
                "该操作将立即发送到被控电脑执行，请确认已保存重要文件。",
                "确定" + label, "取消", true, () -> {
                    sendHostRemoteAction(actionCode, true);
                    setPanelOpen(false);
                });
    }

    private void captureRemoteScreenshot() {
        if (surfaceView == null || surfaceView.getWidth() <= 0 || surfaceView.getHeight() <= 0) {
            Toast.makeText(this, "当前暂无可截取画面", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            final Bitmap bmp = Bitmap.createBitmap(surfaceView.getWidth(), surfaceView.getHeight(), Bitmap.Config.ARGB_8888);
            PixelCopy.request(surfaceView, bmp, copyResult -> {
                if (copyResult != PixelCopy.SUCCESS) {
                    bmp.recycle();
                    runOnUiThread(() -> Toast.makeText(this, "截屏失败，请稍后重试", Toast.LENGTH_SHORT).show());
                    return;
                }
                new Thread(() -> {
                    boolean saved = false;
                    try {
                        String fileName = "NovaLink_" + System.currentTimeMillis() + ".png";
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NovaLink");
                        }
                        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                        if (uri != null) {
                            try (java.io.OutputStream os = getContentResolver().openOutputStream(uri)) {
                                if (os != null) {
                                    bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                                    saved = true;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        bmp.recycle();
                    }
                    final boolean ok = saved;
                    runOnUiThread(() -> Toast.makeText(this,
                            ok ? "📸 远程截屏已保存到手机相册 (Pictures/NovaLink)" : "保存截屏失败，请检查相册权限",
                            Toast.LENGTH_SHORT).show());
                }, "NovaLink-Shot").start();
            }, mainHandler);
        } catch (Throwable t) {
            Toast.makeText(this, "截屏异常: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private GradientDrawable makeUuPillBg(int fillColor, int radiusDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        gd.setStroke(dp(1), strokeColor);
        return gd;
    }

    private void sync3dCursorProbeState() {
        NativeStreamClient nc = nativeClient;
        if (nc == null) return;
        boolean wantProbe = cam3dConfig != null && cam3dConfig.enabled
                && virtualControls != null
                && virtualControls.getProfile() != VirtualButtonConfig.PROFILE_OFF;
        nc.setNeed3dCursorProbe(wantProbe);
    }

    private void showUuModeHud(String text) {
        if (uuModeHudPill != null) uuModeHudPill.setVisibility(View.GONE);
    }

    private boolean handleRootTouch(MotionEvent event) {
        if (!streamStarted.get() || (virtualControls != null && virtualControls.isEditMode())) return true;
        int svW = surfaceView.getWidth();
        int svH = surfaceView.getHeight();
        if (svW <= 0 || svH <= 0) return true;
        float svLeft = surfaceView.getX();
        float svTop = surfaceView.getY();

        int action = event.getActionMasked();

        // Physical External Mouse / Active Stylus direct pass-through (avoids touch-emulation lag & double cursor!)
        if (extMouseKeyboardEnabled && peripheralManager != null
                && com.moonshinelink.app.input.PeripheralInputManager.isFromMouseOrStylus(event)) {
            return peripheralManager.handleMouseTouchEvent(event, surfaceView, width, height);
        }

        // UU Mouse Right-Click Mode override: tapping/holding screen triggers mouse right-click down/up!
        if (rightClickModeOverride) {
            if (action == MotionEvent.ACTION_DOWN) {
                int rx = Math.max(0, Math.min(svW, Math.round(event.getX() - svLeft)));
                int ry = Math.max(0, Math.min(svH, Math.round(event.getY() - svTop)));
                StreamInputRouter.sendMousePosition((short) rx, (short) ry, (short) svW, (short) svH);
                rightClickPointerHeld = true;
                StreamInputRouter.sendMouseButton((byte) 0x07, (byte) 0x03);
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (rightClickPointerHeld) {
                    rightClickPointerHeld = false;
                    StreamInputRouter.sendMouseButton((byte) 0x08, (byte) 0x03);
                }
                return true;
            }
            return true;
        }

        // Pro 3D Camera Control override (active ONLY when cursor is locked; debounced unlock prevents mid-swipe cursor glitches)
        boolean is3dModeOn = cam3dConfig != null && cam3dConfig.enabled
                && virtualControls != null && virtualControls.getProfile() != VirtualButtonConfig.PROFILE_OFF;
        boolean cursorUnlockedMultiTouch = is3dModeOn
                && cursorUnlockedDebounced
                && cam3dConfig.autoHideKeys;

        if (is3dModeOn && !cursorUnlockedMultiTouch) {
            int rootW = Math.max(1, rootLayout.getWidth());
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    int idx = event.getActionIndex();
                    float x0 = event.getX(idx);
                    float y0 = event.getY(idx);
                    boolean inRegion = (cam3dConfig.region == 0) || (x0 >= rootW * 0.5f);
                    if (!cam3dDragActive && inRegion) {
                        cancelPendingMouseUp(true);
                        bgPointerId = event.getPointerId(idx);
                        lastTouchX = x0;
                        lastTouchY = y0;
                        downX = x0;
                        downY = y0;
                        camRemX = 0f;
                        camRemY = 0f;
                        downTimeMs = System.currentTimeMillis();
                        cam3dDragActive = true;
                        cam3dMoved = false;
                        cam3dHeldMouseBtn = 0;
                        return true;
                    } else if (cam3dDragActive || cam3dConfig.disableBgClick) {
                        return true;
                    }
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (cam3dDragActive) {
                        int idx = event.findPointerIndex(bgPointerId);
                        if (idx < 0 && event.getPointerCount() > 0) {
                            // Self-heal if tracked pointer disappeared unexpectedly
                            for (int i = 0; i < event.getPointerCount(); i++) {
                                float cx = event.getX(i);
                                if (cam3dConfig.region == 0 || cx >= rootW * 0.5f) {
                                    bgPointerId = event.getPointerId(i);
                                    lastTouchX = cx;
                                    lastTouchY = event.getY(i);
                                    idx = i;
                                    break;
                                }
                            }
                        }
                        if (idx >= 0) {
                            float x = event.getX(idx);
                            float y = event.getY(idx);
                            if (!cam3dMoved && (Math.abs(x - downX) > 4f || Math.abs(y - downY) > 4f)) {
                                cam3dMoved = true;
                                byte btn = cam3dConfig.triggerMode == 1 ? (byte) 0x01
                                        : (cam3dConfig.triggerMode == 2 ? (byte) 0x03
                                        : (cam3dConfig.triggerMode == 3 ? (byte) 0x02 : 0));
                                if (btn != 0) {
                                    cancelPendingMouseUp(true);
                                    cam3dHeldMouseBtn = btn;
                                    StreamInputRouter.sendMouseButton((byte) 0x07, btn);
                                }
                            }
                            camRemX += (x - lastTouchX) * 1.45f * cam3dConfig.sensX;
                            camRemY += (y - lastTouchY) * 1.45f * cam3dConfig.sensY;
                            lastTouchX = x;
                            lastTouchY = y;
                            int ix = Math.round(camRemX);
                            int iy = Math.round(camRemY);
                            if (ix != 0 || iy != 0) {
                                camRemX -= ix;
                                camRemY -= iy;
                                StreamInputRouter.sendMouseMove(
                                        (short) Math.max(-32000, Math.min(32000, ix)),
                                        (short) Math.max(-32000, Math.min(32000, iy)));
                            }
                        }
                        return true;
                    }
                    break;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    if (cam3dDragActive) {
                        int upIdx = event.getActionIndex();
                        if (event.getPointerId(upIdx) == bgPointerId) {
                            // Try handing off to another pointer still inside the 3D region
                            int handoff = -1;
                            for (int i = 0; i < event.getPointerCount(); i++) {
                                if (i == upIdx) continue;
                                if (cam3dConfig.region == 0 || event.getX(i) >= rootW * 0.5f) {
                                    handoff = i;
                                    break;
                                }
                            }
                            if (handoff >= 0) {
                                bgPointerId = event.getPointerId(handoff);
                                lastTouchX = event.getX(handoff);
                                lastTouchY = event.getY(handoff);
                            } else {
                                if (cam3dHeldMouseBtn != 0) {
                                    StreamInputRouter.sendMouseButton((byte) 0x08, cam3dHeldMouseBtn);
                                    cam3dHeldMouseBtn = 0;
                                }
                                cam3dDragActive = false;
                                bgPointerId = MotionEvent.INVALID_POINTER_ID;
                            }
                        }
                        return true;
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (cam3dDragActive) {
                        if (cam3dHeldMouseBtn != 0) {
                            StreamInputRouter.sendMouseButton((byte) 0x08, cam3dHeldMouseBtn);
                            cam3dHeldMouseBtn = 0;
                        } else if (action == MotionEvent.ACTION_UP && !cam3dMoved && !cam3dConfig.disableBgClick) {
                            cancelPendingMouseUp(true);
                            StreamInputRouter.sendMouseButton((byte) 0x07, (byte) 0x01);
                            scheduleDelayedMouseUp((byte) 0x01, 55);
                        }
                        cam3dDragActive = false;
                        bgPointerId = MotionEvent.INVALID_POINTER_ID;
                        return true;
                    } else if (cam3dConfig.disableBgClick) {
                        return true;
                    }
                    break;
                }
            }
        }

        if (inputMode == INPUT_NATIVE_TOUCH || cursorUnlockedMultiTouch) {
            int idx = event.getActionIndex();
            if (action == MotionEvent.ACTION_MOVE) {
                for (int i = 0; i < event.getPointerCount(); i++) {
                    sendNormalizedTouch(MoonBridge.LI_TOUCH_EVENT_MOVE, event, i, svLeft, svTop, svW, svH);
                }
            } else if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                sendNormalizedTouch(MoonBridge.LI_TOUCH_EVENT_DOWN, event, idx, svLeft, svTop, svW, svH);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
                sendNormalizedTouch(MoonBridge.LI_TOUCH_EVENT_UP, event, idx, svLeft, svTop, svW, svH);
            } else if (action == MotionEvent.ACTION_CANCEL) {
                StreamInputRouter.sendTouchEvent(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f, 0f, 0f, (short) 0);
            }
            return true;
        }

        // Windows 10/11 Native Precision Touchpad Engine
        if (trackpadEngine != null) {
            return trackpadEngine.onTouchEvent(event, rootLayout.getWidth(), rootLayout.getHeight());
        }
        return true;
    }

    private void initTrackpadEngine() {
        trackpadEngine = new WindowsTrackpadEngine(this, mainHandler, trackpadConfig, new WindowsTrackpadEngine.Listener() {
            @Override
            public void onMouseMove(short dx, short dy) {
                if (streamStarted.get()) StreamInputRouter.sendTrackpadMove(dx, dy);
            }

            @Override
            public void onMouseButton(boolean down, byte button) {
                if (streamStarted.get()) {
                    StreamInputRouter.sendMouseButton(down ? (byte) 0x07 : (byte) 0x08, button);
                }
            }

            @Override
            public void onMouseScroll(short dy, short dx) {
                if (streamStarted.get()) StreamInputRouter.sendMouseScroll2D(dy, dx);
            }

            @Override
            public void onTrackpadGesture(byte action, short param1, byte param2) {
                if (streamStarted.get()) StreamInputRouter.sendTrackpadGesture(action, param1, param2);
            }

            @Override
            public void onGestureFeedback(String label, boolean strongHaptic) {
                if (rootLayout != null) {
                    DisplayScaleHelper.vibrateTick(rootLayout, StreamActivity.this, strongHaptic);
                }
                if (label != null && !label.isEmpty()) {
                    showTrackpadGesturePill(label);
                }
            }
        });
    }

    private void showTrackpadGesturePill(String label) {
        if (trackpadGestureHud == null || destroyed.get()) return;
        trackpadGestureHud.setText(label);
        if (hideGestureHudRunnable != null) {
            mainHandler.removeCallbacks(hideGestureHudRunnable);
        }
        trackpadGestureHud.animate().cancel();
        if (trackpadGestureHud.getVisibility() != View.VISIBLE) {
            trackpadGestureHud.setVisibility(View.VISIBLE);
            trackpadGestureHud.setAlpha(0f);
            trackpadGestureHud.setScaleX(0.92f);
            trackpadGestureHud.setScaleY(0.92f);
        }
        trackpadGestureHud.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120).start();
        hideGestureHudRunnable = () -> {
            if (trackpadGestureHud == null || destroyed.get()) return;
            trackpadGestureHud.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(180)
                    .withEndAction(() -> {
                        if (trackpadGestureHud != null) trackpadGestureHud.setVisibility(View.GONE);
                    }).start();
        };
        mainHandler.postDelayed(hideGestureHudRunnable, 750);
    }

    private void cancelPendingMouseDown() {
        if (pendingMouseDownRunnable != null) {
            mainHandler.removeCallbacks(pendingMouseDownRunnable);
            pendingMouseDownRunnable = null;
        }
    }

    private void scheduleDelayedMouseUp(final byte btn, long delayMs) {
        cancelPendingMouseUp(false);
        pendingMouseUpBtn = btn;
        pendingMouseUpRunnable = () -> {
            pendingMouseUpRunnable = null;
            pendingMouseUpBtn = 0;
            if (streamStarted.get()) StreamInputRouter.sendMouseButton((byte) 0x08, btn);
        };
        mainHandler.postDelayed(pendingMouseUpRunnable, delayMs);
    }

    private void cancelPendingMouseUp(boolean flushRelease) {
        if (pendingMouseUpRunnable != null) {
            mainHandler.removeCallbacks(pendingMouseUpRunnable);
            pendingMouseUpRunnable = null;
            byte btn = pendingMouseUpBtn;
            pendingMouseUpBtn = 0;
            if (flushRelease && btn != 0 && streamStarted.get()) {
                StreamInputRouter.sendMouseButton((byte) 0x08, btn);
            }
        }
    }

    private void sendAbsoluteMousePos(float x, float y, int viewW, int viewH) {
        short refW = (short) Math.max(1, Math.min(32767, width));
        short refH = (short) Math.max(1, Math.min(32767, height));
        int mx = Math.max(0, Math.min(refW - 1, Math.round((x / (float) viewW) * refW)));
        int my = Math.max(0, Math.min(refH - 1, Math.round((y / (float) viewH) * refH)));
        StreamInputRouter.sendMousePosition((short) mx, (short) my, refW, refH);
    }

    private void sendNormalizedTouch(byte type, MotionEvent ev, int idx, float svLeft, float svTop, int w, int h) {
        float nx = Math.max(0f, Math.min(1f, (ev.getX(idx) - svLeft) / (float) w));
        float ny = Math.max(0f, Math.min(1f, (ev.getY(idx) - svTop) / (float) h));
        float rawPressure = ev.getPressure(idx);
        float pressure = rawPressure > 0.05f ? Math.min(1f, rawPressure) : 0.7f;
        float major = Math.max(0.015f, ev.getTouchMajor(idx) / (float) Math.max(w, h));
        float minor = Math.max(0.015f, ev.getTouchMinor(idx) / (float) Math.max(w, h));
        int res = StreamInputRouter.sendTouchEvent(type, ev.getPointerId(idx), nx, ny, pressure, major, minor, (short) 0);
        if (res == MoonBridge.LI_ERR_UNSUPPORTED && inputMode == INPUT_NATIVE_TOUCH) {
            inputMode = INPUT_TRACKPAD;
            persistStreamPreferences();
            mainHandler.post(() -> {
                refreshAllPanelWidgets();
                Toast.makeText(this, "主机未开启原生触屏，已自动切回「触控板」", Toast.LENGTH_SHORT).show();
            });
        }
    }

    // ==================== PARALLEL MULTI-ROUTE RACING & CONNECTION WORKER ====================

    private void restartStreamNow() {
        restartStreamNow(false, "正在按新参数重新建立串流...");
    }

    private void restartStreamNow(final boolean isNetworkHandover, final String bannerMsg) {
        if (virtualControls != null) virtualControls.persistCurrentLayout();
        persistStreamPreferences(true);
        isSwitchingStream = true;
        releaseDisplaySent.set(false);
        streamStarted.set(false);
        // Cancel any in-flight older connect/punch worker immediately!
        final int myGen = connectionGen.incrementAndGet();
        final AtomicBoolean prevCancel = activeConnectCancel;
        if (prevCancel != null) prevCancel.set(true);
        final AtomicBoolean myCancel = new AtomicBoolean(false);
        activeConnectCancel = myCancel;

        mainHandler.post(() -> {
            errorActionsRow.setVisibility(View.GONE);
            statusBox.setVisibility(View.VISIBLE);
            statusOverlay.setText(bannerMsg != null ? bannerMsg : "正在重新建立串流...");
        });
        new Thread(() -> {
            NativeStreamClient oldNc = nativeClient;
            nativeClient = null;
            StreamInputRouter.activeNative = null;
            if (oldNc != null) {
                try { oldNc.stop(); } catch (Throwable ignored) {}
            }
            if (destroyed.get() || myGen != connectionGen.get()) return;
            width = requestedWidth;
            height = requestedHeight;
            monitorWidth = 0;
            monitorHeight = 0;
            fps = requestedFps;
            bitrateKbps = requestedBitrateKbps;
            mainHandler.post(() -> requestDisplayRefreshRate(fps));
            startConnectionWorker(myGen, myCancel, isNetworkHandover);
        }, "MoonShine-Restart").start();
    }

    private void switchQualityLevelLive(int newLevel) {
        if (qualityLevel == newLevel && !displayConfigDirty) {
            return;
        }
        applyQualityLevelParams(newLevel);
        displayConfigDirty = false;
        persistStreamPreferences();
        refreshAllPanelWidgets();
        setPanelOpen(false);
        NativeStreamClient nc = nativeClient;
        if (nc != null && nc.isConnected()) {
            nc.sendReconfig(requestedWidth, requestedHeight, requestedFps, requestedBitrateKbps,
                    preferredCodec, hdrEnabled, trueColor444Enabled);
        } else {
            restartStreamNow();
        }
    }

    private void applyAdaptiveWanParameters() {
        // UltraLink v7.1: NEVER cap resolution or FPS on WAN! Full 2K 120Hz unlocked on both LAN & WAN!
        width = requestedWidth;
        height = requestedHeight;
        fps = requestedFps;
        bitrateKbps = requestedBitrateKbps;
        if (!isWanPenetration || !p2pSmartOpt) return;
        // Start bufferbloat-free inside typical home broadband upload; PC 500ms delay-gradient ABR ramps smoothly up to 55Mbps!
        int wanStartKbps = qualityLevel == 0 ? 16000 : (qualityLevel == 1 ? 11000 : (qualityLevel == 2 ? 7500 : 4500));
        bitrateKbps = Math.min(requestedBitrateKbps, wanStartKbps);
    }

    private boolean preparePcVirtualDisplayForPhone(NativeStreamClient nc, String host, int targetW, int targetH, int targetFps) {
        setStatus("正在开启电脑虚拟屏并匹配全屏 (" + targetW + "×" + targetH + " @" + targetFps + "Hz)...");
        for (int attempt = 0; attempt < 2 && !destroyed.get(); attempt++) {
            try {
                JSONObject body = new JSONObject();
                body.put("width", targetW);
                body.put("height", targetH);
                body.put("fps", targetFps);
                body.put("phoneW", phoneNativeW);
                body.put("phoneH", phoneNativeH);
                body.put("hdr", hdrEnabled);
                if (preferredHostDpiScale >= 100 && preferredHostDpiScale <= 250) {
                    body.put("dpiScale", preferredHostDpiScale);
                }
                String clientName = com.moonshinelink.app.net.ClientIdentity.getDeviceName();
                String clientId = com.moonshinelink.app.net.ClientIdentity.getDeviceId(this);
                body.put("clientName", clientName);
                body.put("clientId", clientId);
                body.put("os", com.moonshinelink.app.net.ClientIdentity.OS_NAME);
                body.put("version", com.moonshinelink.app.net.ClientIdentity.APP_VERSION);
                String effectiveAuth = endpoint.auth != null ? endpoint.auth : "";
                body.put("auth", effectiveAuth);

                String resp = null;
                if (nc != null) {
                    NativeStreamClient.RpcResult rpcRes = nc.callRpc("/api/v1/prepare-display", body, 12000);
                    if (rpcRes != null && rpcRes.status == 200) {
                        resp = rpcRes.bodyUtf8();
                    }
                }
                if (resp == null && !isWanPenetration && host != null && !host.isEmpty()) {
                    String url = "http://" + GameStreamHttp.formatUrlHost(host) + ":" + activeCoordPort + "/api/v1/prepare-display";
                    resp = GameStreamHttp.postJson(url, body.toString(), 12000);
                }
                if (resp != null && !resp.isEmpty()) {
                    JSONObject j = new JSONObject(resp);
                    boolean active = j.optBoolean("virtualDisplayActive", false);
                    boolean reloaded = j.optBoolean("reloadedSunshine", false);
                    if (active) {
                        setStatus("虚拟屏已开启 (" + targetW + "×" + targetH + " @" + targetFps + "Hz)，正在建立串流...");
                    } else {
                        LimeLog.warning("prepare-display returned active=false: " + resp);
                    }
                    if (reloaded) {
                        try { Thread.sleep(450); } catch (InterruptedException ignored) {}
                    }
                    return active;
                }
            } catch (Throwable t) {
                LimeLog.warning("prepare-display attempt " + (attempt + 1) + " failed: " + t.getMessage());
                if (attempt == 0) {
                    try { Thread.sleep(400); } catch (InterruptedException ignored) {}
                }
            }
        }
        return false;
    }

    private void startConnectionWorker() {
        final int myGen = connectionGen.incrementAndGet();
        final AtomicBoolean prevCancel = activeConnectCancel;
        if (prevCancel != null) prevCancel.set(true);
        final AtomicBoolean myCancel = new AtomicBoolean(false);
        activeConnectCancel = myCancel;
        startConnectionWorker(myGen, myCancel, false);
    }

    private void startConnectionWorker(final int myGen, final AtomicBoolean myCancel, final boolean isNetworkHandover) {
        new Thread(() -> {
            try {
                isSwitchingStream = false;
                releaseDisplaySent.set(false);
                SharedPreferences sp = getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE);
                String customRelay = sp.getString("custom_udp_relay", "").trim();
                // Always hydrate latest saved auth token for this PC so LAN -> 5G handover NEVER fails auth!
                if ((endpoint.auth == null || endpoint.auth.isEmpty()) && endpoint.deviceId != null && !endpoint.deviceId.isEmpty()) {
                    String savedAuth = sp.getString("auth_" + endpoint.deviceId, "");
                    if (!savedAuth.isEmpty()) endpoint.auth = savedAuth;
                }

                // Multi-attempt resilient handover loop: handles 1-4s Android Wi-Fi <-> 5G interface bringup seamlessly!
                WanDirectClient.UltraLinkSession sess = null;
                Exception lastErr = null;
                int maxTries = isNetworkHandover ? 5 : 2;
                for (int attempt = 0; attempt < maxTries; attempt++) {
                    if (destroyed.get() || myCancel.get() || myGen != connectionGen.get()) return;
                    if (attempt > 0) {
                        int waitMs = Math.min(2400, 700 + attempt * 450);
                        setStatus("正在等待新网络就绪并自动重试 (" + (attempt + 1) + "/" + maxTries + ")...");
                        long until = System.currentTimeMillis() + waitMs;
                        while (System.currentTimeMillis() < until) {
                            if (destroyed.get() || myCancel.get() || myGen != connectionGen.get()) return;
                            try { Thread.sleep(100); } catch (InterruptedException ignored) { return; }
                        }
                    }
                    try {
                        sess = WanDirectClient.connectToHost(endpoint, customRelay, this::setStatus, myCancel);
                        if (sess != null) break;
                    } catch (Exception ex) {
                        lastErr = ex;
                        if (destroyed.get() || myCancel.get() || myGen != connectionGen.get()) return;
                        LimeLog.warning("Connect attempt " + (attempt + 1) + " failed: " + ex.getMessage());
                    }
                }
                if (sess == null) {
                    if (destroyed.get() || myCancel.get() || myGen != connectionGen.get()) return;
                    throw (lastErr != null ? lastErr : new java.io.IOException("无法建立网络连接"));
                }
                if (destroyed.get() || myCancel.get() || myGen != connectionGen.get()) {
                    sess.close();
                    return;
                }
                activeUdpSession = sess;
                isWanPenetration = sess.isWan;
                isDirectP2pRoute = sess.relayRoomHash == null;
                activeRouteTag = sess.routeTag;
                activeRouteDetail = sess.routeDetail;
                lastMeasuredRttMs = Math.max(1, sess.initialRttMs);
                activeResolvedHost = sess.remoteAddress.getAddress().getHostAddress();

                if (isWanPenetration) {
                    applyAdaptiveWanParameters();
                } else {
                    width = requestedWidth;
                    height = requestedHeight;
                    fps = requestedFps;
                    bitrateKbps = requestedBitrateKbps;
                }

                String clientName = com.moonshinelink.app.net.ClientIdentity.getDeviceName();
                String clientId = com.moonshinelink.app.net.ClientIdentity.getDeviceId(this);
                final NativeStreamClient nc = new NativeStreamClient();
                nativeClient = nc;
                StreamInputRouter.activeNative = nc;
                try {
                    nc.attachSession(sess, endpoint.auth, clientId);

                    // Lock PC virtual display ONCE on connect (Auto Aspect-Matched 4K / Native / Custom W×H — ZERO black bars, ZERO stretching!)
                    if (!isNetworkHandover || !displayPreparedOnce) {
                        int[] lock = resolveLockedVirtualDisplayRes();
                        int lockHz = 120;
                        preparePcVirtualDisplayForPhone(nc, activeResolvedHost, lock[0], lock[1], lockHz);
                        monitorWidth = lock[0];
                        monitorHeight = lock[1];
                        displayPreparedOnce = true;
                    }
                    if (destroyed.get() || myCancel.get() || myGen != connectionGen.get()) {
                        nc.stop();
                        return;
                    }

                    setStatus("正在启动「" + qualityLevelLabel(qualityLevel) + "」(" + width + "×" + height + " @" + fps + "Hz)...");
                    surfaceReadyLatch.await(3, TimeUnit.SECONDS);
                    if (destroyed.get() || myCancel.get() || myGen != connectionGen.get()) {
                        nc.stop();
                        return;
                    }

                    String startCodec = ("auto".equalsIgnoreCase(preferredCodec) && !useHevc && !isWanPenetration) ? "h264" : preferredCodec;
                    nc.startStream(
                            clientName,
                            clientId,
                            width,
                            height,
                            fps,
                            bitrateKbps,
                            startCodec,
                            hdrEnabled,
                            trueColor444Enabled,
                            audioEnabled,
                            surfaceView.getHolder().getSurface(),
                            new NativeStreamClient.Listener() {
                                @Override public void onStatus(String msg) {
                                    if (myGen == connectionGen.get()) setStatus(msg);
                                }
                                @Override public void onAuthTokenReceived(String token) {
                                    if (token == null || token.isEmpty()) return;
                                    endpoint.auth = token;
                                    if (endpoint.deviceId != null && !endpoint.deviceId.isEmpty()) {
                                        getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE)
                                                .edit().putString("auth_" + endpoint.deviceId, token).apply();
                                    }
                                }
                                @Override public void onMonitorDimensions(int mw, int mh) {
                                    if (myGen != connectionGen.get()) return;
                                    if (mw > 0 && mh > 0) {
                                        monitorWidth = mw;
                                        monitorHeight = mh;
                                    }
                                }
                                @Override public void onConnected(int w, int h, int negotiatedFps, String codec, String encoder) {
                                    if (myGen != connectionGen.get()) return;
                                    width = w;
                                    height = h;
                                    fps = negotiatedFps;
                                    activeCodecLabel = formatCodecLabel(codec);
                                    activeCodecFlag = "hevc".equalsIgnoreCase(codec)
                                            ? MoonBridge.VIDEO_FORMAT_H265
                                            : MoonBridge.VIDEO_FORMAT_H264;
                                    activeHdrState = nc.isActiveHdr10();
                                    active444State = nc.isActiveChroma444();
                                    reconnectAttempts = 0;
                                    streamStartElapsedMs = System.currentTimeMillis();
                                    streamStarted.set(true);
                                    if (inputMode == INPUT_TRACKPAD) {
                                        mainHandler.postDelayed(() -> {
                                            if (streamStarted.get() && inputMode == INPUT_TRACKPAD) {
                                                StreamInputRouter.sendTrackpadMove((short) 1, (short) 0);
                                                StreamInputRouter.sendTrackpadMove((short) -1, (short) 0);
                                            }
                                        }, 180);
                                    }
                                    if (muteHostDuringStream) {
                                        sendHostRemoteAction("mute", false);
                                    }
                                    fetchPcDisplaysAsync();
                                    mainHandler.post(() -> {
                                        requestDisplayRefreshRate(fps);
                                        statusBox.setVisibility(View.GONE);
                                        errorActionsRow.setVisibility(View.GONE);
                                        applyTrueFullscreen();
                                        updateSurfaceLayout();
                                        updateOverlayLayoutsForViewport();
                                        if (virtualControls != null) virtualControls.setStreamActive(true);
                                        sync3dCursorProbeState();
                                        scheduleDockAutoHide();
                                        if (isNetworkHandover) {
                                            Toast.makeText(StreamActivity.this, "已无缝切换至 " + activeRouteTag, Toast.LENGTH_SHORT).show();
                                        }
                                    });
                                }
                                @Override public void onFrameDecoded() {
                                    decodedFrameCounter.incrementAndGet();
                                }
                                @Override public void onRttMeasured(long rttMs) {
                                    if (rttMs > 0) lastMeasuredRttMs = rttMs;
                                }
                                @Override public void onReconfigApplied(int rw, int rh, int rfps, String rcodec, boolean rhdr, boolean r444) {
                                    if (myGen != connectionGen.get()) return;
                                    if (rw >= 640 && rh >= 360) {
                                        width = rw;
                                        height = rh;
                                    }
                                    if (rfps >= 15 && rfps <= 144) fps = rfps;
                                    if (rcodec != null && !rcodec.isEmpty()) {
                                        activeCodecLabel = formatCodecLabel(rcodec);
                                        activeCodecFlag = "hevc".equalsIgnoreCase(rcodec)
                                                ? MoonBridge.VIDEO_FORMAT_H265
                                                : MoonBridge.VIDEO_FORMAT_H264;
                                    }
                                    activeHdrState = rhdr;
                                    active444State = r444;
                                    mainHandler.post(() -> {
                                        if (!destroyed.get()) {
                                            requestDisplayRefreshRate(fps);
                                            updateSurfaceLayout();
                                        }
                                    });
                                }
                                @Override public void onHostCursorVisibility(boolean visible) {
                                    int nextState = visible ? 1 : 0;
                                    int prevState = lastHostCursorVisState;
                                    if (nextState == prevState) return;
                                    lastHostCursorVisState = nextState;
                                    mainHandler.post(() -> {
                                        if (pendingAutoHideRunnable != null) {
                                            mainHandler.removeCallbacks(pendingAutoHideRunnable);
                                            pendingAutoHideRunnable = null;
                                        }
                                        boolean is3dActive = cam3dConfig != null && cam3dConfig.enabled
                                                && virtualControls != null && virtualControls.getProfile() != VirtualButtonConfig.PROFILE_OFF;
                                        if (!is3dActive) {
                                            cursorUnlockedDebounced = false;
                                            return;
                                        }

                                        boolean autoSwitchMode = (cam3dConfig.triggerMode == 0 || cam3dConfig.autoHideKeys);
                                        if (!visible) {
                                            cursorUnlockedDebounced = false;
                                            if (autoSwitchMode && prevState == 1) {
                                                StreamInputRouter.sendTouchEvent(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f, 0f, 0f, (short) 0);
                                            }
                                            if (virtualControls != null) virtualControls.setAutoHiddenByCursor(false);
                                        } else {
                                            final Runnable[] checkUnlock = new Runnable[1];
                                            checkUnlock[0] = () -> {
                                                pendingAutoHideRunnable = null;
                                                if (destroyed.get() || lastHostCursorVisState != 1) return;
                                                if (cam3dConfig == null || !cam3dConfig.enabled
                                                        || virtualControls == null
                                                        || virtualControls.getProfile() == VirtualButtonConfig.PROFILE_OFF) {
                                                    cursorUnlockedDebounced = false;
                                                    return;
                                                }
                                                if (cam3dDragActive) {
                                                    pendingAutoHideRunnable = checkUnlock[0];
                                                    mainHandler.postDelayed(checkUnlock[0], 120);
                                                    return;
                                                }
                                                cursorUnlockedDebounced = true;
                                                if (cam3dConfig.autoHideKeys) {
                                                    virtualControls.setAutoHiddenByCursor(true);
                                                }
                                            };
                                            pendingAutoHideRunnable = checkUnlock[0];
                                            mainHandler.postDelayed(checkUnlock[0], 180);
                                        }
                                    });
                                }
                                @Override public void onDisconnected(int errorCode, String reason) {
                                    if (myGen != connectionGen.get()) return;
                                    streamStarted.set(false);
                                    lastHostCursorVisState = -1;
                                    cursorUnlockedDebounced = false;
                                    mainHandler.post(() -> {
                                        if (pendingAutoHideRunnable != null) {
                                            mainHandler.removeCallbacks(pendingAutoHideRunnable);
                                            pendingAutoHideRunnable = null;
                                        }
                                        if (myGen != connectionGen.get()) return;
                                        if (virtualControls != null) {
                                            virtualControls.setStreamActive(false);
                                            virtualControls.releaseAll();
                                        }
                                        if (!destroyed.get() && !isSwitchingStream) {
                                            if (errorCode == 0) {
                                                exitStreamGracefully(false);
                                            } else if (autoReconnect && reconnectAttempts < 5) {
                                                reconnectAttempts++;
                                                setStatus("网络切换或波动，正在自动重连 (" + reconnectAttempts + "/5)...");
                                                mainHandler.postDelayed(() -> {
                                                    if (!destroyed.get() && myGen == connectionGen.get()) {
                                                        restartStreamNow(true, "正在自动重连 (" + reconnectAttempts + "/5)...");
                                                    }
                                                }, 900);
                                            } else {
                                                showFatalError("串流已断开：" + reason);
                                            }
                                        }
                                    });
                                }
                            }
                    );
                    if (destroyed.get() || myCancel.get() || myGen != connectionGen.get()) {
                        nc.stop();
                        return;
                    }
                } catch (Exception streamErr) {
                    try { nc.stop(); } catch (Throwable ignored) {}
                    if (nativeClient == nc) {
                        nativeClient = null;
                        StreamInputRouter.activeNative = null;
                    }
                    throw streamErr;
                }
            } catch (Exception e) {
                if (destroyed.get() || myCancel.get() || myGen != connectionGen.get()) return;
                LimeLog.severe("Stream connection failed: " + e.getMessage());
                if (autoReconnect && reconnectAttempts < 4) {
                    reconnectAttempts++;
                    setStatus("连接暂未就绪，正在自动重试 (" + reconnectAttempts + "/4)...");
                    mainHandler.postDelayed(() -> {
                        if (!destroyed.get() && myGen == connectionGen.get()) {
                            restartStreamNow(isNetworkHandover, "正在自动重试 (" + reconnectAttempts + "/4)...");
                        }
                    }, 1300);
                } else {
                    showFatalError("连接失败：" + e.getMessage());
                }
            }
        }, "MoonShine-Connect").start();
    }

    private void showFatalError(String msg) {
        mainHandler.post(() -> {
            if (!destroyed.get()) {
                statusBox.setVisibility(View.VISIBLE);
                statusOverlay.setText(msg);
                errorActionsRow.setVisibility(View.VISIBLE);
            }
        });
    }

    private static String formatResolutionTierLabel(int w, int h) {
        if (w >= 3200 || h >= 1900) return "4K";
        if (w >= 2200 || h >= 1300) return "2K";
        if (w >= 1600 || h >= 960) return "1080P";
        return "720P";
    }

    private static String formatCodecLabel(String codec) {
        if (codec == null) return "HEVC";
        String c = codec.trim().toLowerCase(Locale.US);
        if (c.contains("av1")) return "AV1";
        if (c.contains("hevc") || c.contains("265")) return "HEVC";
        return "H.264";
    }

    private void startHudAndRttLoop() {
        // UltraLink v7 measures live RTT via M7KA/M7KR keepalives inside NativeStreamClient -> onRttMeasured()
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (destroyed.get()) return;
                int actualFps = decodedFrameCounter.getAndSet(0);
                if (streamStarted.get()) {
                    long displayRtt = lastMeasuredRttMs > 0 ? lastMeasuredRttMs : 1;

                    long sec = Math.max(0, (System.currentTimeMillis() - streamStartElapsedMs) / 1000L);
                    String timerStr = String.format(Locale.US, "%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60);
                    String resLabel = formatResolutionTierLabel(width, height);
                    NativeStreamClient nc = nativeClient;
                    String cBase = (nc != null && nc.getActiveCodecName() != null && !nc.getActiveCodecName().isEmpty())
                            ? formatCodecLabel(nc.getActiveCodecName())
                            : activeCodecLabel;
                    boolean liveHdr = nc != null ? nc.isActiveHdr10() : activeHdrState;
                    boolean live444 = nc != null ? nc.isActiveChroma444() : active444State;
                    String codecLabel = cBase + (liveHdr ? "·HDR" : "") + (live444 ? "·4:4:4" : "");
                    int rttColor = displayRtt <= 25 ? 0xFF34D399 : (displayRtt <= 65 ? 0xFFFBBF24 : 0xFFF87171);

                    int liveKbps = (nc != null && nc.getLiveBitrateKbps() > 0) ? nc.getLiveBitrateKbps() : bitrateKbps;
                    if (hudTelemetryText != null) {
                        hudTelemetryText.setText(String.format(Locale.US,
                                "%s\n%s\n%dfps\n%.1f Mbps\n%dms\n%s · %s",
                                timerStr, activeRouteTag, actualFps, liveKbps / 1000.0, displayRtt, resLabel, codecLabel));
                    }
                    if (islandSpecLine != null) {
                        int shownFps = actualFps > 0 ? actualFps : requestedFps;
                        String extra = liveHdr ? " · ☀ HDR10" : (live444 ? " · ◐ 4:4:4" : "");
                        islandSpecLine.setText(String.format(Locale.US,
                                "🖥 %s · %dfps · %dms · %s%s",
                                resLabel, shownFps, displayRtt, cBase, extra));
                    }
                    if (topRightStatusStrip != null) {
                        topRightStatusStrip.setText(String.format(Locale.US,
                                "🔋 %d%%   📶 %d ms", readDeviceBatteryPct(), displayRtt));
                    }
                    if (islandFooterTelemetry != null) {
                        String protoLabel = activeRouteTag != null && !activeRouteTag.isEmpty() ? activeRouteTag : "LAN UDP";
                        islandFooterTelemetry.setText(String.format(Locale.US,
                                "%s · %.1f Mbps · 0%% 丢包 · UltraLink v8.0",
                                protoLabel, liveKbps / 1000.0));
                    }
                    if (lblMainStatusBanner != null) {
                        lblMainStatusBanner.setText(activeRouteDetail + " · " + displayRtt + "ms · " + width + "×" + height);
                        lblMainStatusBanner.setTextColor(rttColor);
                    }
                    if (lblRowMoreHint != null) lblRowMoreHint.setText(displayRtt + " ms");
                    if (lblMoreNetRtt != null) lblMoreNetRtt.setText(displayRtt + " ms · " + (showHud ? "显示中" : "已隐藏"));
                }
                mainHandler.postDelayed(this, 1000);
            }
        }, 1000);
    }

    private void setStatus(String text) {
        mainHandler.post(() -> {
            if (!destroyed.get()) {
                statusBox.setVisibility(View.VISIBLE);
                statusOverlay.setText(text);
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (virtualControls != null) virtualControls.persistCurrentLayout();
        persistStreamPreferences(true);
        destroyed.set(true);
        streamStarted.set(false);
        connectionGen.incrementAndGet();
        if (activeConnectCancel != null) activeConnectCancel.set(true);
        unregisterLiveNetworkHandoverCallback();
        releaseLowLatencyWifiLock();
        try { clipExec.shutdownNow(); } catch (Throwable ignored) {}
        if (clipChangedListener != null) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.removePrimaryClipChangedListener(clipChangedListener);
            } catch (Throwable ignored) {}
            clipChangedListener = null;
        }
        cancelPendingMouseDown();
        cancelPendingMouseUp(false);
        if (trackpadEngine != null) trackpadEngine.reset(false);
        mainHandler.removeCallbacksAndMessages(null);
        if (Build.VERSION.SDK_INT >= 33 && backInvokedCallback != null) {
            try { getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback); } catch (Throwable ignored) {}
        }
        if (peripheralManager != null) {
            peripheralManager.stopListening();
        }
        if (Build.VERSION.SDK_INT >= 26 && surfaceView != null && pointerCaptureLocked) {
            try { surfaceView.releasePointerCapture(); } catch (Throwable ignored) {}
            pointerCaptureLocked = false;
        }
        if (virtualControls != null) {
            virtualControls.setStreamActive(false);
            virtualControls.destroy();
        }
        if (!isSwitchingStream) {
            notifyPcReleaseDisplayOnce("activity_destroy");
        }
        final Thread relThread = releaseDisplayThread;
        final NativeStreamClient ncRef = nativeClient;
        nativeClient = null;
        activeUdpSession = null;
        StreamInputRouter.activeNative = null;
        new Thread(() -> {
            if (relThread != null) {
                try { relThread.join(1500); } catch (InterruptedException ignored) {}
            }
            if (ncRef != null) {
                try { ncRef.stop(); } catch (Throwable ignored) {}
            }
        }, "MoonShine-Teardown").start();
        super.onDestroy();
    }

    private GradientDrawable roundedBg(int color, int radiusDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) gd.setStroke(dp(0.9f), strokeColor);
        return gd;
    }

    private GradientDrawable makeAccentGradient(int radiusDp) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{ COL_ACCENT_BLUE, COL_ACCENT_TEAL });
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private LinearLayout.LayoutParams marginTopLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private int dp(float v) {
        return DisplayScaleHelper.dp(this, v);
    }
}
