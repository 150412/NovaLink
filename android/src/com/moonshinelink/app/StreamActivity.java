package com.moonshinelink.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import com.limelight.LimeLog;
import com.limelight.nvstream.NvConnectionListener;
import com.limelight.nvstream.av.audio.AudioRenderer;
import com.limelight.nvstream.av.video.VideoDecoderRenderer;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.nvstream.protocol.CertKeyStore;
import com.limelight.nvstream.protocol.GameStreamAutoPairer;
import com.limelight.nvstream.protocol.GameStreamHttp;
import com.moonshinelink.app.model.HostEndpoint;
import com.moonshinelink.app.ui.DisplayScaleHelper;
import com.moonshinelink.app.ui.VirtualButtonConfig;
import com.moonshinelink.app.ui.VirtualControlsOverlay;

import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class StreamActivity extends Activity {
    public static final String EXTRA_ENDPOINT = "endpoint";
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

    // Display scale modes
    public static final int SCALE_STRETCH_FILL = 0; // Edge-to-edge fill (zero black bars, 100% HUD visible)
    public static final int SCALE_CROP_FILL = 1;    // Uniform center-crop fill (zero black bars, zero stretch)
    public static final int SCALE_FIT = 2;          // Aspect-ratio fit

    // Touch / Game input modes
    public static final int INPUT_MOUSE_DIRECT = 0; // Hardware absolute Mouse + 2-stage sync click
    public static final int INPUT_CAMERA_SLIDE = 1; // Relative hardware mouse camera rotation (FPS / 3D games)
    public static final int INPUT_NATIVE_TOUCH = 2; // Windows native WM_TOUCH

    private HostEndpoint endpoint;
    private String activeResolvedHost = "";
    private int requestedWidth = 2560;
    private int requestedHeight = 1440;
    private int requestedFps = 120;
    private int requestedBitrateKbps = 65000;

    // Effective runtime stream dimensions (may adapt cleanly on P2P WAN/Relay!)
    private int width = 2560;
    private int height = 1440;
    private int fps = 120;
    private int bitrateKbps = 65000;
    private boolean useHevc = true;
    private int scaleMode = SCALE_STRETCH_FILL;
    private int inputMode = INPUT_MOUSE_DIRECT;
    private boolean showHud = true;
    private volatile boolean audioEnabled = true;
    private boolean autoReconnect = true;
    private boolean p2pSmartOpt = true;
    private int p2pBitrateMbps = 12;
    private int reconnectAttempts = 0;
    private boolean restoringProfile = false;

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private VirtualControlsOverlay virtualControls;
    private LinearLayout statusBox;
    private TextView statusOverlay;
    private LinearLayout errorActionsRow;
    private LinearLayout hudPill;
    private View hudDot;
    private TextView hudText;
    private EditText hiddenImeInput;

    // Auto-dimming draggable floating ball + flagship glassmorphic right-side control drawer
    private Button btnFloatBall;
    private FrameLayout drawerBackdrop;
    private LinearLayout controlDrawer;
    private TextView drawerStatsTitle;
    private TextView drawerStatsSub;
    private TextView drawerLinkBadge;
    private final Button[] profileBtns = new Button[VirtualButtonConfig.PROFILE_COUNT];
    private final Button[] inputModeBtns = new Button[3];
    private final Button[] scaleModeBtns = new Button[3];
    private TextView lblDrawerSens;
    private Button btnToggleHaptic, btnToggleAudio, btnToggleHud, btnDrawerEdit;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean destroyed = new AtomicBoolean(false);
    private final AtomicBoolean streamStarted = new AtomicBoolean(false);
    private final AtomicInteger decodedFrameCounter = new AtomicInteger(0);
    private volatile boolean isWanPenetration = false;
    private volatile String activeRouteTag = "LAN直连";
    private volatile String activeRouteDetail = "⚡ 局域网极速直连";
    private volatile int activeHttpPort = 47989;
    private volatile int activeHttpsPort = 47984;
    private volatile int activeCoordPort = 47991;
    private volatile int activeRtspPort = 48010;
    private long lastBackPressMs = 0L;
    private OnBackInvokedCallback backInvokedCallback;
    private final Runnable dimFloatBallRunnable = () -> {
        if (btnFloatBall != null && !isDrawerOpen()) {
            btnFloatBall.animate().alpha(0.36f).setDuration(300).start();
        }
    };

    private final CountDownLatch surfaceReadyLatch = new CountDownLatch(1);
    private MediaCodecVideoRenderer videoRenderer;
    private AudioTrackRenderer audioRenderer;

    // Background touch / camera-slide / direct-mouse state
    private int bgPointerId = MotionEvent.INVALID_POINTER_ID;
    private float lastTouchX = 0f;
    private float lastTouchY = 0f;
    private float downX = 0f;
    private float downY = 0f;
    private float camRemX = 0f;
    private float camRemY = 0f;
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
        DisplayScaleHelper.sanitizeActivityMetrics(this);
        updateSurfaceLayout();
    }

    @Override
    @SuppressWarnings("deprecation")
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

        if (Build.VERSION.SDK_INT >= 33) {
            endpoint = getIntent().getSerializableExtra(EXTRA_ENDPOINT, HostEndpoint.class);
        } else {
            endpoint = (HostEndpoint) getIntent().getSerializableExtra(EXTRA_ENDPOINT);
        }

        SharedPreferences sp = getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE);
        requestedWidth = align16(getIntent().getIntExtra(EXTRA_WIDTH, 2560));
        requestedHeight = align16(getIntent().getIntExtra(EXTRA_HEIGHT, 1440));
        requestedFps = getIntent().getIntExtra(EXTRA_FPS, 120);
        requestedBitrateKbps = getIntent().getIntExtra(EXTRA_BITRATE, 65000);
        width = requestedWidth;
        height = requestedHeight;
        fps = requestedFps;
        bitrateKbps = requestedBitrateKbps;

        useHevc = getIntent().getBooleanExtra(EXTRA_HEVC, sp.getBoolean("prefer_hevc", true));
        // Always honor the exact last-saved touch/scale/HUD/audio preference from previous exit!
        scaleMode = sp.getInt("scale_mode", getIntent().getIntExtra(EXTRA_SCALE_MODE, SCALE_STRETCH_FILL));
        inputMode = sp.getInt("input_mode", getIntent().getIntExtra(EXTRA_INPUT_MODE, INPUT_MOUSE_DIRECT));
        showHud = sp.getBoolean("show_hud", getIntent().getBooleanExtra(EXTRA_SHOW_HUD, true));
        audioEnabled = sp.getBoolean("audio_enabled", getIntent().getBooleanExtra(EXTRA_AUDIO_ENABLED, true));
        autoReconnect = getIntent().getBooleanExtra(EXTRA_AUTO_RECONNECT, sp.getBoolean("auto_reconnect", true));
        p2pSmartOpt = getIntent().getBooleanExtra(EXTRA_P2P_SMART_OPT, sp.getBoolean("p2p_smart_opt", true));
        p2pBitrateMbps = Math.max(4, Math.min(50,
                getIntent().getIntExtra(EXTRA_P2P_BITRATE_MBPS, sp.getInt("p2p_bitrate_mbps", 16))));

        if (endpoint == null) {
            finish();
            return;
        }

        registerPredictiveBackGuard();
        requestDisplayRefreshRate(fps);
        buildUi();

        // Restore last used virtual controls profile silently WITHOUT clobbering the remembered inputMode!
        int savedProfile = sp.getInt(KEY_LAST_VCONTROL_PROFILE, VirtualButtonConfig.PROFILE_OFF);
        if (savedProfile > VirtualButtonConfig.PROFILE_OFF && savedProfile < VirtualButtonConfig.PROFILE_COUNT) {
            restoringProfile = true;
            virtualControls.setProfile(savedProfile);
            restoringProfile = false;
            refreshDrawerSelections();
        }

        applyTrueFullscreen();
        startConnectionWorker();
    }

    private void persistStreamPreferences() {
        try {
            SharedPreferences.Editor ed = getSharedPreferences(DisplayScaleHelper.PREFS, MODE_PRIVATE).edit();
            ed.putInt("input_mode", inputMode);
            ed.putInt("scale_mode", scaleMode);
            ed.putBoolean("show_hud", showHud);
            ed.putBoolean("audio_enabled", audioEnabled);
            if (virtualControls != null) {
                ed.putInt(KEY_LAST_VCONTROL_PROFILE, virtualControls.getProfile());
            }
            ed.apply();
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
        if (virtualControls != null && virtualControls.isEditMode()) {
            virtualControls.setEditMode(false);
            Toast.makeText(this, "已保存虚拟按键布局", Toast.LENGTH_SHORT).show();
            return;
        }
        if (isDrawerOpen()) {
            setDrawerOpen(false);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackPressMs < 1800) {
            persistStreamPreferences();
            finish();
        } else {
            lastBackPressMs = now;
            Toast.makeText(this, "再滑一次返回将退出远程桌面", Toast.LENGTH_SHORT).show();
        }
    }

    private static int align16(int v) {
        int clamped = Math.max(640, v);
        return (clamped / 16) * 16;
    }

    @Override
    protected void onResume() {
        super.onResume();
        DisplayScaleHelper.sanitizeActivityMetrics(this);
        applyTrueFullscreen();
    }

    @Override
    protected void onPause() {
        persistStreamPreferences();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyTrueFullscreen();
            updateSurfaceLayout();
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
        int rw = rootLayout.getWidth();
        int rh = rootLayout.getHeight();
        if (rw <= 0 || rh <= 0) return;

        int targetW;
        int targetH;
        if (scaleMode == SCALE_STRETCH_FILL || width <= 0 || height <= 0) {
            targetW = rw;
            targetH = rh;
        } else if (scaleMode == SCALE_CROP_FILL) {
            double streamAspect = (double) width / (double) height;
            double screenAspect = (double) rw / (double) rh;
            if (screenAspect > streamAspect) {
                targetW = rw;
                targetH = (int) Math.round(rw / streamAspect);
            } else {
                targetH = rh;
                targetW = (int) Math.round(rh * streamAspect);
            }
        } else {
            double streamAspect = (double) width / (double) height;
            double screenAspect = (double) rw / (double) rh;
            if (screenAspect > streamAspect) {
                targetH = rh;
                targetW = (int) Math.round(rh * streamAspect);
            } else {
                targetW = rw;
                targetH = (int) Math.round(rw / streamAspect);
            }
        }

        FrameLayout.LayoutParams cur = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (cur == null || cur.width != targetW || cur.height != targetH) {
            surfaceView.setLayoutParams(new FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER));
        }
    }

    private void buildUi() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);
        rootLayout.setFitsSystemWindows(false);
        rootLayout.setOnApplyWindowInsetsListener((v, insets) -> insets);
        rootLayout.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                updateSurfaceLayout();
            }
        });

        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                applySurfaceFrameRate(holder.getSurface());
                surfaceReadyLatch.countDown();
            }
            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                applySurfaceFrameRate(holder.getSurface());
                surfaceReadyLatch.countDown();
            }
            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {}
        });
        rootLayout.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        rootLayout.setOnTouchListener((v, event) -> handleRootTouch(event));

        // Pro Virtual Controls Overlay
        virtualControls = new VirtualControlsOverlay(this);
        virtualControls.setOnProfileStateListener(new VirtualControlsOverlay.OnProfileStateListener() {
            @Override
            public void onProfileChanged(int profile, boolean prefersCameraSlide) {
                if (!restoringProfile) {
                    persistStreamPreferences();
                }
                refreshDrawerSelections();
            }

            @Override
            public void onEditModeChanged(boolean editing) {
                if (editing) setDrawerOpen(false);
                if (btnFloatBall != null) btnFloatBall.setVisibility(editing ? View.GONE : View.VISIBLE);
                refreshDrawerSelections();
            }
        });
        rootLayout.addView(virtualControls, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Hidden IME EditText for soft keyboard input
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
                    MoonBridge.sendUtf8Text(txt);
                    s.clear();
                    clearing = false;
                }
            }
        });
        rootLayout.addView(hiddenImeInput, new FrameLayout.LayoutParams(1, 1));

        // Centered Glassmorphic Status & Retry Box
        statusBox = new LinearLayout(this);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        statusBox.setGravity(Gravity.CENTER_HORIZONTAL);
        statusBox.setBackground(roundedBg(0xF007151C, 18, 0xFF14B8A6));
        statusBox.setPadding(dp(24), dp(18), dp(24), dp(18));

        statusOverlay = new TextView(this);
        statusOverlay.setText("正在初始化连接...");
        statusOverlay.setTextColor(Color.WHITE);
        statusOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusOverlay.setGravity(Gravity.CENTER);
        statusBox.addView(statusOverlay);

        errorActionsRow = new LinearLayout(this);
        errorActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        errorActionsRow.setGravity(Gravity.CENTER);
        errorActionsRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errLp.topMargin = dp(12);

        Button btnRetry = new Button(this);
        btnRetry.setText("🔄 重新连接");
        btnRetry.setAllCaps(false);
        btnRetry.setTextColor(Color.WHITE);
        btnRetry.setBackground(roundedBg(0xFF0D9488, 10, 0xFF2DD4BF));
        btnRetry.setPadding(dp(16), dp(8), dp(16), dp(8));
        btnRetry.setOnClickListener(v -> {
            reconnectAttempts = 0;
            errorActionsRow.setVisibility(View.GONE);
            setStatus("正在重新建立连接...");
            startConnectionWorker();
        });
        Button btnBack = new Button(this);
        btnBack.setText("返回列表");
        btnBack.setAllCaps(false);
        btnBack.setTextColor(0xFFE2E8F0);
        btnBack.setBackground(roundedBg(0xFF1E293B, 10, 0xFF334155));
        btnBack.setPadding(dp(16), dp(8), dp(16), dp(8));
        btnBack.setOnClickListener(v -> { persistStreamPreferences(); finish(); });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = dp(10);
        errorActionsRow.addView(btnRetry);
        errorActionsRow.addView(btnBack, bLp);
        statusBox.addView(errorActionsRow, errLp);

        rootLayout.addView(statusBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Top-left Sleek Telemetry Pill with live quality indicator dot
        hudPill = new LinearLayout(this);
        hudPill.setOrientation(LinearLayout.HORIZONTAL);
        hudPill.setGravity(Gravity.CENTER_VERTICAL);
        hudPill.setBackground(roundedBg(0x8A06131A, 12, 0x442DD4BF));
        hudPill.setPadding(dp(9), dp(4), dp(10), dp(4));
        hudPill.setVisibility(showHud ? View.VISIBLE : View.GONE);

        hudDot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(0xFF10B981);
        hudDot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotLp.rightMargin = dp(6);
        hudPill.addView(hudDot, dotLp);

        hudText = new TextView(this);
        hudText.setText("连接中...");
        hudText.setTextColor(0xFFF1F5F9);
        hudText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        hudText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        hudPill.addView(hudText);

        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        hudLp.setMargins(dp(14), dp(10), 0, 0);
        rootLayout.addView(hudPill, hudLp);

        // Auto-dimming draggable right-edge Floating Control Ball (gradient glass orb)
        btnFloatBall = new Button(this);
        btnFloatBall.setText("⚙");
        btnFloatBall.setTextColor(Color.WHITE);
        btnFloatBall.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        GradientDrawable orbBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{0xEE14B8A6, 0xEE0F766E});
        orbBg.setShape(GradientDrawable.OVAL);
        orbBg.setStroke(dp(1.5f), 0xCC99F6E4);
        btnFloatBall.setBackground(orbBg);
        btnFloatBall.setPadding(0, 0, 0, 0);
        FrameLayout.LayoutParams ballLp = new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.TOP | Gravity.END);
        ballLp.setMargins(0, dp(16), dp(14), 0);
        attachDraggableFloatBallHandler(btnFloatBall, ballLp);
        rootLayout.addView(btnFloatBall, ballLp);

        // Flagship Glassmorphic Slide-Out Right Control Drawer
        buildControlDrawer();
        rootLayout.addView(drawerBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(rootLayout);
        rootLayout.post(this::updateSurfaceLayout);
        scheduleFloatBallDim();
        startHudUpdater();
    }

    private void attachDraggableFloatBallHandler(Button ball, FrameLayout.LayoutParams lp) {
        final float[] downPos = new float[2];
        final int[] startTop = new int[1];
        final boolean[] dragging = { false };

        ball.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                mainHandler.removeCallbacks(dimFloatBallRunnable);
                v.animate().alpha(1.0f).setDuration(80).start();
                downPos[0] = ev.getRawX();
                downPos[1] = ev.getRawY();
                startTop[0] = lp.topMargin;
                dragging[0] = false;
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                float dy = ev.getRawY() - downPos[1];
                if (Math.abs(dy) > dp(8)) dragging[0] = true;
                if (dragging[0]) {
                    int maxTop = Math.max(dp(12), rootLayout.getHeight() - lp.height - dp(12));
                    lp.topMargin = Math.max(dp(10), Math.min(maxTop, startTop[0] + Math.round(dy)));
                    v.setLayoutParams(lp);
                }
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (!dragging[0] && act == MotionEvent.ACTION_UP) {
                    DisplayScaleHelper.vibrateTick(v, this, false);
                    setDrawerOpen(!isDrawerOpen());
                } else {
                    scheduleFloatBallDim();
                }
                return true;
            }
            return true;
        });
    }

    private void scheduleFloatBallDim() {
        mainHandler.removeCallbacks(dimFloatBallRunnable);
        mainHandler.postDelayed(dimFloatBallRunnable, 3500);
    }

    private void buildControlDrawer() {
        drawerBackdrop = new FrameLayout(this);
        drawerBackdrop.setBackgroundColor(0x66000000);
        drawerBackdrop.setVisibility(View.GONE);
        drawerBackdrop.setOnClickListener(v -> setDrawerOpen(false));

        controlDrawer = new LinearLayout(this);
        controlDrawer.setOrientation(LinearLayout.VERTICAL);
        controlDrawer.setBackground(roundedBg(0xF507131B, 20, 0xFF1B3F4A));
        controlDrawer.setPadding(dp(14), dp(10), dp(14), dp(12));
        controlDrawer.setClickable(true);

        // Glowing top emerald accent bar
        View accentLine = new View(this);
        GradientDrawable accGrad = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFF0D9488, 0xFF2DD4BF, 0xFF38BDF8});
        accGrad.setCornerRadius(dp(2));
        accentLine.setBackground(accGrad);
        LinearLayout.LayoutParams alLp = new LinearLayout.LayoutParams(dp(56), dp(3));
        alLp.gravity = Gravity.CENTER_HORIZONTAL;
        alLp.bottomMargin = dp(8);
        controlDrawer.addView(accentLine, alLp);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Header Telemetry Card
        LinearLayout headCard = new LinearLayout(this);
        headCard.setOrientation(LinearLayout.VERTICAL);
        headCard.setBackground(roundedBg(0xFF0D202C, 13, 0xFF1F4250));
        headCard.setPadding(dp(11), dp(9), dp(11), dp(9));

        LinearLayout headTop = new LinearLayout(this);
        headTop.setOrientation(LinearLayout.HORIZONTAL);
        headTop.setGravity(Gravity.CENTER_VERTICAL);
        drawerStatsTitle = new TextView(this);
        drawerStatsTitle.setText(endpoint.hostName);
        drawerStatsTitle.setTextColor(Color.WHITE);
        drawerStatsTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        drawerStatsTitle.setTypeface(null, Typeface.BOLD);
        headTop.addView(drawerStatsTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnClose = makeDrawerChip("✕", 0xFF18313F, Color.WHITE, v -> setDrawerOpen(false));
        headTop.addView(btnClose);
        headCard.addView(headTop);

        drawerLinkBadge = new TextView(this);
        drawerLinkBadge.setText("正在监测链路通道...");
        drawerLinkBadge.setTextColor(0xFF5EEAD4);
        drawerLinkBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        drawerLinkBadge.setPadding(0, dp(3), 0, 0);
        headCard.addView(drawerLinkBadge);

        drawerStatsSub = new TextView(this);
        drawerStatsSub.setText(width + "×" + height + "@" + fps + "Hz · " + (bitrateKbps / 1000) + "Mbps");
        drawerStatsSub.setTextColor(0xFF94A3B8);
        drawerStatsSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        drawerStatsSub.setTypeface(Typeface.MONOSPACE);
        headCard.addView(drawerStatsSub);
        col.addView(headCard);

        // Section 1: Touch / Input Mode (with memory indicator!)
        col.addView(makeDrawerSectionTitle("🖐 触控方式（自动记忆上次退出设置）"));
        LinearLayout inRow = new LinearLayout(this);
        inRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] inNames = {"🎯 鼠标直点", "🎥 视角滑动", "👆 原生触屏"};
        for (int i = 0; i < 3; i++) {
            final int mode = i;
            Button b = makeDrawerChip(inNames[i], 0xFF10222E, 0xFFCBD5E1, v -> {
                inputMode = mode;
                persistStreamPreferences();
                refreshDrawerSelections();
                Toast.makeText(this, "已切换并记忆：" + inNames[mode], Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) blp.leftMargin = dp(5);
            inputModeBtns[i] = b;
            inRow.addView(b, blp);
        }
        col.addView(inRow, topMarginLp(5));

        // Section 2: Virtual Controls Profiles
        col.addView(makeDrawerSectionTitle("🎮 虚拟按键方案"));
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = dp(5);
            for (int c = 0; c < 3; c++) {
                final int idx = r * 3 + c;
                Button b = makeDrawerChip(VirtualButtonConfig.getProfileShortName(idx), 0xFF10222E, 0xFFCBD5E1, v -> {
                    virtualControls.setProfile(idx);
                    persistStreamPreferences();
                    refreshDrawerSelections();
                    Toast.makeText(this, "已切换：" + VirtualButtonConfig.getProfileLabel(idx), Toast.LENGTH_SHORT).show();
                });
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) blp.leftMargin = dp(5);
                profileBtns[idx] = b;
                row.addView(b, blp);
            }
            col.addView(row, rLp);
        }

        btnDrawerEdit = makeDrawerChip("✏ 自定义布局 / 宏按键 / 边按边瞄", 0xFF0F766E, Color.WHITE, v -> {
            setDrawerOpen(false);
            virtualControls.setEditMode(true);
        });
        col.addView(btnDrawerEdit, topMarginLp(6));

        // Section 3: Display Scale Mode
        col.addView(makeDrawerSectionTitle("📺 画面比例与满屏"));
        LinearLayout scRow = new LinearLayout(this);
        scRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] scNames = {"全屏铺满", "裁剪满屏", "等比居中"};
        for (int i = 0; i < 3; i++) {
            final int mode = i;
            Button b = makeDrawerChip(scNames[i], 0xFF10222E, 0xFFCBD5E1, v -> {
                scaleMode = mode;
                persistStreamPreferences();
                updateSurfaceLayout();
                refreshDrawerSelections();
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) blp.leftMargin = dp(5);
            scaleModeBtns[i] = b;
            scRow.addView(b, blp);
        }
        col.addView(scRow, topMarginLp(5));

        // Section 4: Instant WAN / Stream Smoothness Switcher
        col.addView(makeDrawerSectionTitle("⚡ 实时切流畅度（一键无缝切换画质与码率）"));
        LinearLayout qualRow = new LinearLayout(this);
        qualRow.setOrientation(LinearLayout.HORIZONTAL);
        Button qSmooth = makeDrawerChip("省流 720P·8M", 0xFF10222E, 0xFF5EEAD4, v -> applyLiveQualityReconnect(1280, 720, 60, 8000));
        Button qBal = makeDrawerChip("高清 1080P·16M", 0xFF10222E, 0xFF93C5FD, v -> applyLiveQualityReconnect(1920, 1080, 60, 16000));
        Button qMax = makeDrawerChip("原画不限速", 0xFF10222E, 0xFFFDE047, v -> applyLiveQualityReconnect(requestedWidth, requestedHeight, requestedFps, requestedBitrateKbps));
        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); q2.leftMargin = dp(4);
        LinearLayout.LayoutParams q3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); q3.leftMargin = dp(4);
        qualRow.addView(qSmooth, q1);
        qualRow.addView(qBal, q2);
        qualRow.addView(qMax, q3);
        col.addView(qualRow, topMarginLp(5));

        // Section 5: Live Camera Sensitivity + Toggles
        lblDrawerSens = makeDrawerSectionTitle(String.format(Locale.US, "🎯 视角灵敏度：%.1fx", virtualControls.getCameraSensitivity()));
        col.addView(lblDrawerSens);
        SeekBar sbSens = new SeekBar(this);
        sbSens.setMax(30);
        sbSens.setProgress(Math.max(0, Math.min(30, Math.round((virtualControls.getCameraSensitivity() - 0.5f) * 10))));
        sbSens.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                float s = (5 + p) / 10f;
                virtualControls.setCameraSensitivity(s);
                lblDrawerSens.setText(String.format(Locale.US, "🎯 视角灵敏度：%.1fx", s));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        col.addView(sbSens, topMarginLp(2));

        LinearLayout togRow = new LinearLayout(this);
        togRow.setOrientation(LinearLayout.HORIZONTAL);
        btnToggleHaptic = makeDrawerChip("📳 震动", 0xFF10222E, Color.WHITE, v -> {
            boolean next = !DisplayScaleHelper.isHapticEnabled(this);
            DisplayScaleHelper.setHapticEnabled(this, next);
            refreshDrawerSelections();
        });
        btnToggleAudio = makeDrawerChip("🔊 音频", 0xFF10222E, Color.WHITE, v -> {
            audioEnabled = !audioEnabled;
            persistStreamPreferences();
            refreshDrawerSelections();
        });
        btnToggleHud = makeDrawerChip("📊 HUD", 0xFF10222E, Color.WHITE, v -> {
            showHud = !showHud;
            persistStreamPreferences();
            hudPill.setVisibility(showHud ? View.VISIBLE : View.GONE);
            refreshDrawerSelections();
        });
        LinearLayout.LayoutParams t1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams t2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); t2.leftMargin = dp(5);
        LinearLayout.LayoutParams t3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); t3.leftMargin = dp(5);
        togRow.addView(btnToggleHaptic, t1);
        togRow.addView(btnToggleAudio, t2);
        togRow.addView(btnToggleHud, t3);
        col.addView(togRow, topMarginLp(8));

        // Section 6: Quick Tools & Shortcuts
        col.addView(makeDrawerSectionTitle("⚡ 快捷工具与系统键"));
        LinearLayout utilRow1 = new LinearLayout(this);
        utilRow1.setOrientation(LinearLayout.HORIZONTAL);
        Button btnIme = makeDrawerChip("⌨ 软键盘", 0xFF132A38, Color.WHITE, v -> { setDrawerOpen(false); toggleSoftKeyboard(); });
        Button btnClip = makeDrawerChip("📋 粘贴剪贴板到电脑", 0xFF132A38, 0xFF5EEAD4, v -> sendClipboardToPc());
        LinearLayout.LayoutParams u1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams u2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f); u2.leftMargin = dp(5);
        utilRow1.addView(btnIme, u1);
        utilRow1.addView(btnClip, u2);
        col.addView(utilRow1, topMarginLp(5));

        LinearLayout keyRow = new LinearLayout(this);
        keyRow.setOrientation(LinearLayout.HORIZONTAL);
        Button kWin = makeDrawerChip("Win", 0xFF10222E, Color.WHITE, v -> sendShortcut((short) 0x5B, (byte) 0));
        Button kEsc = makeDrawerChip("Esc", 0xFF10222E, Color.WHITE, v -> sendShortcut((short) 0x1B, (byte) 0));
        Button kAltTab = makeDrawerChip("Alt+Tab", 0xFF10222E, Color.WHITE, v -> sendShortcut((short) 0x09, (byte) 0x04));
        Button kWinD = makeDrawerChip("Win+D", 0xFF10222E, Color.WHITE, v -> sendShortcut((short) 0x44, (byte) 0x08));
        for (int i = 0; i < 4; i++) {
            Button kb = i == 0 ? kWin : i == 1 ? kEsc : i == 2 ? kAltTab : kWinD;
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) klp.leftMargin = dp(4);
            keyRow.addView(kb, klp);
        }
        col.addView(keyRow, topMarginLp(5));

        LinearLayout sysRow = new LinearLayout(this);
        sysRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnTaskMgr = makeDrawerChip("任务管理器", 0xFF1A2B38, Color.WHITE, v -> {
            sendShortcut((short) 0x1B, (byte) (0x02 | 0x01));
            setDrawerOpen(false);
        });
        Button btnLock = makeDrawerChip("🔒 锁屏电脑", 0xFF1A2B38, 0xFFFDE047, v -> sendRemoteLock());
        LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); s2.leftMargin = dp(5);
        sysRow.addView(btnTaskMgr, s1);
        sysRow.addView(btnLock, s2);
        col.addView(sysRow, topMarginLp(5));

        Button btnQuit = makeDrawerChip("✕ 断开远程连接", 0xFF991B1B, Color.WHITE, v -> { persistStreamPreferences(); finish(); });
        col.addView(btnQuit, topMarginLp(10));

        sv.addView(col);
        controlDrawer.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams dLp = new FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        dLp.setMargins(0, dp(10), dp(10), dp(10));
        drawerBackdrop.addView(controlDrawer, dLp);
        refreshDrawerSelections();
    }

    private void applyLiveQualityReconnect(int targetW, int targetH, int targetFps, int targetBitrateKbps) {
        setDrawerOpen(false);
        p2pSmartOpt = false; // Honor manual override cleanly
        width = align16(targetW);
        height = align16(targetH);
        fps = targetFps;
        bitrateKbps = targetBitrateKbps;
        setStatus("正在无缝切换至 " + width + "×" + height + "@" + fps + "Hz (" + (bitrateKbps / 1000) + "Mbps)...");
        new Thread(() -> {
            streamStarted.set(false);
            try { MoonBridge.interruptConnection(); } catch (Throwable ignored) {}
            synchronized (MoonBridge.class) {
                try { MoonBridge.stopConnection(); } catch (Throwable ignored) {}
                try { MoonBridge.cleanupBridge(); } catch (Throwable ignored) {}
            }
            if (!destroyed.get()) startConnectionWorker();
        }, "MoonShine-QualitySwitch").start();
    }

    private boolean isDrawerOpen() {
        return drawerBackdrop != null && drawerBackdrop.getVisibility() == View.VISIBLE;
    }

    private void setDrawerOpen(boolean open) {
        if (drawerBackdrop == null) return;
        if (open) {
            refreshDrawerSelections();
            drawerBackdrop.setVisibility(View.VISIBLE);
            drawerBackdrop.bringToFront();
            mainHandler.removeCallbacks(dimFloatBallRunnable);
            if (btnFloatBall != null) btnFloatBall.setAlpha(1.0f);
        } else {
            drawerBackdrop.setVisibility(View.GONE);
            scheduleFloatBallDim();
        }
    }

    private void refreshDrawerSelections() {
        int curProf = virtualControls != null ? virtualControls.getProfile() : 0;
        for (int i = 0; i < profileBtns.length; i++) {
            if (profileBtns[i] == null) continue;
            boolean on = (i == curProf);
            profileBtns[i].setBackground(roundedBg(on ? 0xFF0D9488 : 0xFF10222E, 9, on ? 0xFF5EEAD4 : 0xFF234150));
            profileBtns[i].setTextColor(on ? Color.WHITE : 0xFFCBD5E1);
        }
        for (int i = 0; i < 3; i++) {
            if (inputModeBtns[i] != null) {
                boolean on = (i == inputMode);
                inputModeBtns[i].setBackground(roundedBg(on ? 0xFF0D9488 : 0xFF10222E, 9, on ? 0xFF5EEAD4 : 0xFF234150));
                inputModeBtns[i].setTextColor(on ? Color.WHITE : 0xFFCBD5E1);
            }
            if (scaleModeBtns[i] != null) {
                boolean on = (i == scaleMode);
                scaleModeBtns[i].setBackground(roundedBg(on ? 0xFF0D9488 : 0xFF10222E, 9, on ? 0xFF5EEAD4 : 0xFF234150));
                scaleModeBtns[i].setTextColor(on ? Color.WHITE : 0xFFCBD5E1);
            }
        }
        boolean hap = DisplayScaleHelper.isHapticEnabled(this);
        if (btnToggleHaptic != null) {
            btnToggleHaptic.setText(hap ? "📳 震动:开" : "📳 震动:关");
            btnToggleHaptic.setBackground(roundedBg(hap ? 0xFF115E59 : 0xFF1A2B38, 9, hap ? 0xFF2DD4BF : 0xFF334155));
        }
        if (btnToggleAudio != null) {
            btnToggleAudio.setText(audioEnabled ? "🔊 音频:开" : "🔇 已静音");
            btnToggleAudio.setBackground(roundedBg(audioEnabled ? 0xFF115E59 : 0xFF1A2B38, 9, audioEnabled ? 0xFF2DD4BF : 0xFF334155));
        }
        if (btnToggleHud != null) {
            btnToggleHud.setText(showHud ? "📊 HUD:开" : "📊 HUD:关");
            btnToggleHud.setBackground(roundedBg(showHud ? 0xFF115E59 : 0xFF1A2B38, 9, showHud ? 0xFF2DD4BF : 0xFF334155));
        }
    }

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
                        String text = cs.toString();
                        if (text.length() > 1500) text = text.substring(0, 1500);
                        MoonBridge.sendUtf8Text(text);
                        Toast.makeText(this, "已发送剪贴板文本 (" + text.length() + " 字) 到电脑", Toast.LENGTH_SHORT).show();
                        setDrawerOpen(false);
                        return;
                    }
                }
            }
            Toast.makeText(this, "手机剪贴板为空", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "读取剪贴板失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private TextView makeDrawerSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF94A3B8);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(9), 0, dp(2));
        return tv;
    }

    private Button makeDrawerChip(String text, int bg, int fg, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        b.setTypeface(null, Typeface.BOLD);
        b.setBackground(roundedBg(bg, 9, 0xFF234150));
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setPadding(dp(7), dp(8), dp(7), dp(8));
        b.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, this, false);
            l.onClick(v);
        });
        return b;
    }

    private LinearLayout.LayoutParams topMarginLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private void sendRemoteLock() {
        if (activeResolvedHost.isEmpty()) return;
        new Thread(() -> {
            try {
                String url = "http://" + GameStreamHttp.formatUrlHost(activeResolvedHost) + ":" + endpoint.coordPort
                        + "/api/v1/power/lock?auth=" + URLEncoder.encode(endpoint.auth != null ? endpoint.auth : "", "UTF-8");
                GameStreamHttp.postJson(url, "{}", 4000);
                mainHandler.post(() -> Toast.makeText(this, "已发送远程锁屏指令", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(this, "远程锁屏失败: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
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
        MoonBridge.sendKeyboardInput(keyMap, (byte) 0x03, modifier, (byte) 0);
        mainHandler.postDelayed(() -> {
            if (streamStarted.get()) MoonBridge.sendKeyboardInput(keyMap, (byte) 0x04, modifier, (byte) 0);
        }, 50);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (streamStarted.get()) {
            int code = event.getKeyCode();
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (code == KeyEvent.KEYCODE_DEL) { sendShortcut((short) 0x08, (byte) 0); return true; }
                else if (code == KeyEvent.KEYCODE_ENTER) { sendShortcut((short) 0x0D, (byte) 0); return true; }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean handleRootTouch(MotionEvent event) {
        if (!streamStarted.get() || (virtualControls != null && virtualControls.isEditMode())) return true;
        int svW = surfaceView.getWidth();
        int svH = surfaceView.getHeight();
        if (svW <= 0 || svH <= 0) return true;
        float svLeft = surfaceView.getX();
        float svTop = surfaceView.getY();

        int action = event.getActionMasked();

        if (inputMode == INPUT_NATIVE_TOUCH) {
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
                MoonBridge.sendTouchEvent(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f, 0f, 0f, (short) 0);
            }
            return true;
        }

        if (inputMode == INPUT_MOUSE_DIRECT) {
            switch (action) {
                case MotionEvent.ACTION_DOWN: {
                    cancelPendingMouseDown();
                    bgPointerId = event.getPointerId(0);
                    downX = event.getX(0) - svLeft;
                    downY = event.getY(0) - svTop;
                    lastTouchX = downX;
                    lastTouchY = downY;
                    downTimeMs = System.currentTimeMillis();
                    maxPointerCount = 1;
                    sendAbsoluteMousePos(downX, downY, svW, svH);
                    MoonBridge.sendMouseMove((short) 1, (short) 0);
                    MoonBridge.sendMouseMove((short) -1, (short) 0);
                    pendingMouseDownRunnable = () -> {
                        if (streamStarted.get() && bgPointerId != MotionEvent.INVALID_POINTER_ID && maxPointerCount == 1) {
                            sendAbsoluteMousePos(downX, downY, svW, svH);
                            MoonBridge.sendMouseButton((byte) 0x07, (byte) 0x01);
                            directMouseLeftHeld = true;
                        }
                    };
                    mainHandler.postDelayed(pendingMouseDownRunnable, 22);
                    break;
                }
                case MotionEvent.ACTION_POINTER_DOWN: {
                    maxPointerCount = Math.max(maxPointerCount, event.getPointerCount());
                    cancelPendingMouseDown();
                    if (directMouseLeftHeld) {
                        MoonBridge.sendMouseButton((byte) 0x08, (byte) 0x01);
                        directMouseLeftHeld = false;
                    }
                    if (event.getPointerCount() >= 2) {
                        twoFingerLastY = (event.getY(0) + event.getY(1)) * 0.5f;
                    }
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (event.getPointerCount() >= 2) {
                        float avgY = (event.getY(0) + event.getY(1)) * 0.5f;
                        float dyScroll = avgY - twoFingerLastY;
                        twoFingerLastY = avgY;
                        if (Math.abs(dyScroll) > 1.5f) {
                            MoonBridge.sendMouseHighResScroll((short) (dyScroll * 4f));
                        }
                    } else {
                        int idx = event.findPointerIndex(bgPointerId);
                        if (idx >= 0) {
                            float mx = event.getX(idx) - svLeft;
                            float my = event.getY(idx) - svTop;
                            downX = mx;
                            downY = my;
                            lastTouchX = mx;
                            lastTouchY = my;
                            sendAbsoluteMousePos(mx, my, svW, svH);
                        }
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean wasPending = pendingMouseDownRunnable != null;
                    cancelPendingMouseDown();
                    int idx = event.findPointerIndex(bgPointerId);
                    if (idx >= 0) sendAbsoluteMousePos(event.getX(idx) - svLeft, event.getY(idx) - svTop, svW, svH);

                    if (directMouseLeftHeld) {
                        long heldMs = System.currentTimeMillis() - downTimeMs;
                        long extraReleaseDelay = heldMs < 60 ? (60 - heldMs) : 0;
                        directMouseLeftHeld = false;
                        if (extraReleaseDelay > 0) {
                            mainHandler.postDelayed(() -> {
                                if (streamStarted.get()) MoonBridge.sendMouseButton((byte) 0x08, (byte) 0x01);
                            }, extraReleaseDelay);
                        } else {
                            MoonBridge.sendMouseButton((byte) 0x08, (byte) 0x01);
                        }
                    } else if (action == MotionEvent.ACTION_UP && maxPointerCount == 1 && wasPending) {
                        MoonBridge.sendMouseButton((byte) 0x07, (byte) 0x01);
                        mainHandler.postDelayed(() -> {
                            if (streamStarted.get()) MoonBridge.sendMouseButton((byte) 0x08, (byte) 0x01);
                        }, 60);
                    } else if (action == MotionEvent.ACTION_UP && maxPointerCount >= 2) {
                        long dt = System.currentTimeMillis() - downTimeMs;
                        if (dt < 320) {
                            MoonBridge.sendMouseButton((byte) 0x07, (byte) 0x03);
                            mainHandler.postDelayed(() -> {
                                if (streamStarted.get()) MoonBridge.sendMouseButton((byte) 0x08, (byte) 0x03);
                            }, 60);
                        }
                    }
                    bgPointerId = MotionEvent.INVALID_POINTER_ID;
                    break;
                }
            }
            return true;
        }

        // Mode 1: Camera Look-Slide / Trackpad Relative Raw Mouse
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                bgPointerId = event.getPointerId(0);
                lastTouchX = event.getX(0);
                lastTouchY = event.getY(0);
                downX = lastTouchX;
                downY = lastTouchY;
                camRemX = 0f;
                camRemY = 0f;
                downTimeMs = System.currentTimeMillis();
                maxPointerCount = 1;
                if ((downTimeMs - lastTapUpTimeMs) < 260) {
                    MoonBridge.sendMouseButton((byte) 0x07, (byte) 0x01);
                    trackpadDragHeld = true;
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                maxPointerCount = Math.max(maxPointerCount, event.getPointerCount());
                if (trackpadDragHeld) {
                    MoonBridge.sendMouseButton((byte) 0x08, (byte) 0x01);
                    trackpadDragHeld = false;
                }
                if (event.getPointerCount() >= 2) {
                    twoFingerLastY = (event.getY(0) + event.getY(1)) * 0.5f;
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() >= 2) {
                    float avgY = (event.getY(0) + event.getY(1)) * 0.5f;
                    float dyScroll = avgY - twoFingerLastY;
                    twoFingerLastY = avgY;
                    if (Math.abs(dyScroll) > 1.5f) {
                        MoonBridge.sendMouseHighResScroll((short) (dyScroll * 4f));
                    }
                } else {
                    int idx = event.findPointerIndex(bgPointerId);
                    if (idx >= 0) {
                        float x = event.getX(idx);
                        float y = event.getY(idx);
                        float sens = virtualControls != null ? virtualControls.getCameraSensitivity() : 1.5f;
                        camRemX += (x - lastTouchX) * sens;
                        camRemY += (y - lastTouchY) * sens;
                        lastTouchX = x;
                        lastTouchY = y;
                        int ix = Math.round(camRemX);
                        int iy = Math.round(camRemY);
                        if (ix != 0 || iy != 0) {
                            camRemX -= ix;
                            camRemY -= iy;
                            MoonBridge.sendMouseMove(
                                    (short) Math.max(-32000, Math.min(32000, ix)),
                                    (short) Math.max(-32000, Math.min(32000, iy)));
                        }
                    }
                }
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int upIdx = event.getActionIndex();
                if (event.getPointerId(upIdx) == bgPointerId) {
                    int newIdx = upIdx == 0 ? 1 : 0;
                    if (newIdx < event.getPointerCount()) {
                        bgPointerId = event.getPointerId(newIdx);
                        lastTouchX = event.getX(newIdx);
                        lastTouchY = event.getY(newIdx);
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (trackpadDragHeld) {
                    MoonBridge.sendMouseButton((byte) 0x08, (byte) 0x01);
                    trackpadDragHeld = false;
                } else if (action == MotionEvent.ACTION_UP) {
                    long now = System.currentTimeMillis();
                    long dt = now - downTimeMs;
                    int idx = event.findPointerIndex(bgPointerId);
                    float endX = idx >= 0 ? event.getX(idx) : downX;
                    float endY = idx >= 0 ? event.getY(idx) : downY;
                    float dist = (float) Math.hypot(endX - downX, endY - downY);
                    if (dt < 250 && dist < dp(14)) {
                        byte btn = maxPointerCount >= 2 ? (byte) 0x03 : (byte) 0x01;
                        MoonBridge.sendMouseButton((byte) 0x07, btn);
                        mainHandler.postDelayed(() -> {
                            if (streamStarted.get()) MoonBridge.sendMouseButton((byte) 0x08, btn);
                        }, 60);
                        if (maxPointerCount == 1) lastTapUpTimeMs = now;
                    }
                }
                bgPointerId = MotionEvent.INVALID_POINTER_ID;
                break;
        }
        return true;
    }

    private void cancelPendingMouseDown() {
        if (pendingMouseDownRunnable != null) {
            mainHandler.removeCallbacks(pendingMouseDownRunnable);
            pendingMouseDownRunnable = null;
        }
    }

    private void sendAbsoluteMousePos(float x, float y, int viewW, int viewH) {
        short refW = (short) Math.max(1, Math.min(32767, width));
        short refH = (short) Math.max(1, Math.min(32767, height));
        int mx = Math.max(0, Math.min(refW - 1, Math.round((x / (float) viewW) * refW)));
        int my = Math.max(0, Math.min(refH - 1, Math.round((y / (float) viewH) * refH)));
        MoonBridge.sendMousePosition((short) mx, (short) my, refW, refH);
    }

    private void sendNormalizedTouch(byte type, MotionEvent ev, int idx, float svLeft, float svTop, int w, int h) {
        float nx = Math.max(0f, Math.min(1f, (ev.getX(idx) - svLeft) / (float) w));
        float ny = Math.max(0f, Math.min(1f, (ev.getY(idx) - svTop) / (float) h));
        float rawPressure = ev.getPressure(idx);
        float pressure = rawPressure > 0.05f ? Math.min(1f, rawPressure) : 0.7f;
        float major = Math.max(0.015f, ev.getTouchMajor(idx) / (float) Math.max(w, h));
        float minor = Math.max(0.015f, ev.getTouchMinor(idx) / (float) Math.max(w, h));
        int res = MoonBridge.sendTouchEvent(type, ev.getPointerId(idx), nx, ny, pressure, major, minor, (short) 0);
        if (res == MoonBridge.LI_ERR_UNSUPPORTED && inputMode == INPUT_NATIVE_TOUCH) {
            inputMode = INPUT_MOUSE_DIRECT;
            persistStreamPreferences();
            mainHandler.post(() -> {
                refreshDrawerSelections();
                Toast.makeText(this, "当前主机未启用原生触屏，已自动切回「🎯 鼠标直点」模式", Toast.LENGTH_SHORT).show();
            });
        }
    }

    /**
     * Smart WAN adaptive bitrate & resolution guard for FRP / IPv6 / DDNS Intranet Penetration:
     * Prevents saturating residential broadband upload while preserving razor-sharp 1080P/2K HEVC fluidity!
     */
    private void applyAdaptiveWanParameters() {
        if (!isWanPenetration || !p2pSmartOpt) return;
        double aspect = (double) requestedWidth / Math.max(1, requestedHeight);
        int capLong = 1920;
        if (requestedWidth > capLong) {
            width = align16(capLong);
            height = align16((int) Math.round(width / aspect));
        }
        fps = Math.min(requestedFps, 60);
        bitrateKbps = Math.min(requestedBitrateKbps, Math.max(4000, p2pBitrateMbps * 1000));
        mainHandler.post(() -> Toast.makeText(this,
                activeRouteTag + " · 智能外网低延迟档 (" + width + "×" + height + "@" + fps + " · " + (bitrateKbps / 1000) + "Mbps)",
                Toast.LENGTH_SHORT).show());
    }

    private void startConnectionWorker() {
        new Thread(() -> {
            try {
                String activeHost = resolveTargetHost();
                activeResolvedHost = activeHost;
                if (destroyed.get()) return;

                if (isWanPenetration) {
                    applyAdaptiveWanParameters();
                }

                CertKeyStore keyStore = new CertKeyStore(this);
                GameStreamAutoPairer pairer = new GameStreamAutoPairer(this, keyStore);
                String hostKey = !endpoint.deviceId.isEmpty() ? endpoint.deviceId : activeHost;

                X509Certificate serverCert = pairer.ensurePaired(
                        activeHost,
                        activeHttpPort,
                        activeHttpsPort,
                        activeCoordPort,
                        endpoint.auth,
                        hostKey,
                        this::setStatus
                );
                if (destroyed.get()) return;

                setStatus("正在启动 " + width + "×" + height + " @" + fps + "Hz (" + (bitrateKbps / 1000) + "Mbps)...");
                GameStreamHttp http = new GameStreamHttp(activeHost, activeHttpPort, activeHttpsPort, keyStore, serverCert);
                GameStreamHttp.ServerInfo info = http.getServerInfo(true);
                List<GameStreamHttp.AppInfo> apps = http.getAppList();
                if (apps.isEmpty()) {
                    throw new IllegalStateException("被控端未配置可串流应用");
                }
                GameStreamHttp.AppInfo targetApp = apps.get(0);
                for (GameStreamHttp.AppInfo a : apps) {
                    if (a.title != null && a.title.equalsIgnoreCase("Desktop")) {
                        targetApp = a;
                        break;
                    }
                }

                byte[] riKey = new byte[16];
                new SecureRandom().nextBytes(riKey);
                int riKeyId = new SecureRandom().nextInt();
                ByteBuffer ivBuf = ByteBuffer.allocate(16);
                ivBuf.putInt(riKeyId);

                int audioCfg = MoonBridge.AUDIO_CONFIGURATION_STEREO.toInt();
                int surroundInfo = MoonBridge.AUDIO_CONFIGURATION_STEREO.getSurroundAudioInfo();
                String verb = "launch";
                if (info.currentGame != 0) {
                    if (info.currentGame == targetApp.id) {
                        verb = "resume";
                    } else {
                        http.cancelCurrentApp();
                    }
                }

                String rtspUrl = http.launchOrResume(verb, targetApp.id, width, height, fps, riKey, riKeyId, surroundInfo);
                if (isWanPenetration && rtspUrl != null && !rtspUrl.isEmpty()) {
                    // Rewrite private LAN IP returned by Sunshine to the penetrated public FRP/DDNS/IPv6 host & mapped RTSP port!
                    rtspUrl = rewriteRtspTarget(rtspUrl, activeHost, activeRtspPort);
                }

                surfaceReadyLatch.await(3, TimeUnit.SECONDS);
                if (destroyed.get()) return;

                videoRenderer = new MediaCodecVideoRenderer();
                audioRenderer = new AudioTrackRenderer();
                NvConnectionListener listener = createListener();

                int supportedFormats = (useHevc || isWanPenetration)
                        ? (MoonBridge.VIDEO_FORMAT_H265 | MoonBridge.VIDEO_FORMAT_H264)
                        : MoonBridge.VIDEO_FORMAT_H264;
                int packetSize = isWanPenetration ? 1024 : 1392;
                int remoteFlag = isWanPenetration ? 1 : 0;

                synchronized (MoonBridge.class) {
                    MoonBridge.setupBridge(videoRenderer, audioRenderer, listener);
                    int ret = MoonBridge.startConnection(
                            activeHost,
                            info.appVersion,
                            info.gfeVersion,
                            rtspUrl,
                            info.serverCodecModeSupport,
                            width,
                            height,
                            fps,
                            bitrateKbps,
                            packetSize,
                            remoteFlag,
                            audioCfg,
                            supportedFormats,
                            fps * 100,
                            riKey,
                            ivBuf.array(),
                            videoRenderer.getCapabilities(),
                            MoonBridge.COLORSPACE_REC_709,
                            MoonBridge.COLOR_RANGE_LIMITED
                    );
                    if (ret != 0) {
                        throw new IllegalStateException("MoonBridge 启动失败 (code=" + ret + ")");
                    }
                }
            } catch (Exception e) {
                LimeLog.severe("Stream connection failed: " + e.getMessage());
                showFatalError("连接失败：" + e.getMessage());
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

    /**
     * Multi-Route Direct Intranet Penetration Resolver (zero bloated relay/VPN overhead):
     *   1. LAN IPv4 direct (850ms fast probe)
     *   2. FRP / UPnP / DDNS Public Penetration Host (direct TCP+UDP!)
     *   3. Native Public IPv6 Direct Penetration ([2408:...], zero server, zero bandwidth cap!)
     */
    private String resolveTargetHost() throws Exception {
        activeHttpPort = endpoint.httpPort;
        activeHttpsPort = endpoint.httpsPort;
        activeCoordPort = endpoint.coordPort;
        activeRtspPort = endpoint.rtspPort;

        // Route 1: Fast LAN IPv4 probe (checks both configured port and local default 47991 in case FRP port offset is active)
        if (!endpoint.isP2p && endpoint.lanIp != null && !endpoint.lanIp.isEmpty()) {
            setStatus("正在尝试局域网直连 " + endpoint.lanIp + " ...");
            if (pingCoordinator(endpoint.lanIp, endpoint.coordPort, 900)) {
                isWanPenetration = false;
                activeRouteTag = "⚡LAN直连";
                activeRouteDetail = "⚡ 局域网极速直连 (" + endpoint.lanIp + ")";
                return endpoint.lanIp;
            }
            if (endpoint.coordPort != 47991 && pingCoordinator(endpoint.lanIp, 47991, 900)) {
                activeHttpPort = 47989;
                activeHttpsPort = 47984;
                activeCoordPort = 47991;
                activeRtspPort = 48010;
                isWanPenetration = false;
                activeRouteTag = "⚡LAN直连";
                activeRouteDetail = "⚡ 局域网极速直连 (" + endpoint.lanIp + ")";
                return endpoint.lanIp;
            }
        }

        // Route 2: FRP / UPnP / DDNS Public Tunnel Host (always uses mapped external ports)
        if (endpoint.tunnelHost != null && !endpoint.tunnelHost.trim().isEmpty()) {
            String th = endpoint.tunnelHost.trim().replace("[", "").replace("]", "");
            boolean isV6 = th.contains(":");
            setStatus("正在通过内网穿透直连 " + th + " ...");
            if (pingCoordinator(th, endpoint.coordPort, 3000) || pingSunshineHttp(th, endpoint.httpPort, 2500)) {
                isWanPenetration = true;
                activeRouteTag = isV6 ? "🌐IPv6直连" : "🚇穿透直连";
                activeRouteDetail = (isV6 ? "🌐 公网 IPv6 直连穿透 (" : "🚇 FRP/公网内网穿透直连 (") + th + ")";
                return th;
            }
        }

        // Route 3: Native Public IPv6 Direct Penetration (4G/5G/IPv6 Wi-Fi zero-relay full speed!)
        if (endpoint.publicIpv6 != null && !endpoint.publicIpv6.trim().isEmpty()) {
            String v6 = endpoint.publicIpv6.trim().replace("[", "").replace("]", "");
            setStatus("正在尝试公网 IPv6 零中继直连 [" + v6 + "] ...");
            if (pingCoordinator(v6, endpoint.coordPort, 3000) || pingSunshineHttp(v6, endpoint.httpPort, 2500)) {
                isWanPenetration = true;
                activeRouteTag = "🌐IPv6直连";
                activeRouteDetail = "🌐 公网 IPv6 零中继直连穿透";
                return v6;
            }
            if (endpoint.coordPort != 47991 && (pingCoordinator(v6, 47991, 2500) || pingSunshineHttp(v6, 47989, 2200))) {
                activeHttpPort = 47989;
                activeHttpsPort = 47984;
                activeCoordPort = 47991;
                activeRtspPort = 48010;
                isWanPenetration = true;
                activeRouteTag = "🌐IPv6直连";
                activeRouteDetail = "🌐 公网 IPv6 零中继直连穿透";
                return v6;
            }
        }

        // Fallback: if user explicitly entered a tunnel host or LAN IP, try directly before failing
        if (endpoint.tunnelHost != null && !endpoint.tunnelHost.trim().isEmpty()) {
            throw new IllegalStateException("无法连接内网穿透地址 " + endpoint.tunnelHost + "（请检查电脑端 FRP 穿透是否在线、端口映射是否放行）");
        }
        if (endpoint.publicIpv6 != null && !endpoint.publicIpv6.trim().isEmpty()) {
            throw new IllegalStateException("无法连接公网 IPv6（请确认手机当前 4G/5G/Wi-Fi 支持 IPv6，或在电脑端「内网穿透中心」启用 FRP 穿透）");
        }
        if (endpoint.lanIp != null && !endpoint.lanIp.isEmpty()) {
            isWanPenetration = false;
            activeRouteTag = "⚡LAN直连";
            activeRouteDetail = "⚡ 局域网直连 (" + endpoint.lanIp + ")";
            return endpoint.lanIp;
        }
        throw new IllegalStateException("缺少有效的局域网 IP、FRP 穿透地址或公网 IPv6");
    }

    private static boolean pingCoordinator(String host, int port, int timeoutMs) {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(
                    "http://" + GameStreamHttp.formatUrlHost(host) + ":" + port + "/api/v1/ping").openConnection();
            conn.setRequestProperty("Connection", "close");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            return conn.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean pingSunshineHttp(String host, int httpPort, int timeoutMs) {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(
                    "http://" + GameStreamHttp.formatUrlHost(host) + ":" + httpPort + "/serverinfo?uniqueid=0123456789ABCDEF").openConnection();
            conn.setRequestProperty("Connection", "close");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            return conn.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    private static String rewriteRtspTarget(String rtspUrl, String targetHost, int mappedRtspPort) {
        String hostPart = GameStreamHttp.formatUrlHost(targetHost);
        try {
            URI u = URI.create(rtspUrl);
            int p = mappedRtspPort > 0 ? mappedRtspPort : (u.getPort() > 0 ? u.getPort() : 48010);
            String scheme = u.getScheme() != null ? u.getScheme() : "rtsp";
            String path = u.getRawPath() != null ? u.getRawPath() : "";
            return scheme + "://" + hostPart + ":" + p + path;
        } catch (Exception e) {
            return rtspUrl.replaceFirst("://[^/]+", "://" + hostPart + ":" + (mappedRtspPort > 0 ? mappedRtspPort : 48010));
        }
    }

    private NvConnectionListener createListener() {
        return new NvConnectionListener() {
            @Override public void stageStarting(String stage) { setStatus("正在准备：" + stage); }
            @Override public void stageComplete(String stage) {}
            @Override public void stageFailed(String stage, int portFlags, int errorCode) {
                showFatalError("阶段失败 [" + stage + "] 错误码: " + errorCode);
            }
            @Override public void connectionStarted() {
                reconnectAttempts = 0;
                streamStarted.set(true);
                mainHandler.post(() -> {
                    statusBox.setVisibility(View.GONE);
                    errorActionsRow.setVisibility(View.GONE);
                    applyTrueFullscreen();
                    updateSurfaceLayout();
                    if (virtualControls != null) virtualControls.setStreamActive(true);
                });
            }
            @Override public void connectionTerminated(int errorCode) {
                streamStarted.set(false);
                mainHandler.post(() -> {
                    if (virtualControls != null) {
                        virtualControls.setStreamActive(false);
                        virtualControls.releaseAll();
                    }
                    if (!destroyed.get()) {
                        if (errorCode == 0) {
                            persistStreamPreferences();
                            finish();
                        } else if (autoReconnect && reconnectAttempts < 2) {
                            reconnectAttempts++;
                            setStatus("网络抖动中断，正在自动重连 (" + reconnectAttempts + "/2)...");
                            mainHandler.postDelayed(() -> {
                                if (!destroyed.get()) {
                                    new Thread(() -> {
                                        synchronized (MoonBridge.class) {
                                            try { MoonBridge.stopConnection(); } catch (Throwable ignored) {}
                                            try { MoonBridge.cleanupBridge(); } catch (Throwable ignored) {}
                                        }
                                        startConnectionWorker();
                                    }, "MoonShine-AutoReconnect").start();
                                }
                            }, 1800);
                        } else {
                            showFatalError("串流中断 (code=" + errorCode + ")");
                        }
                    }
                });
            }
            @Override public void connectionStatusUpdate(int connectionStatus) {}
            @Override public void displayMessage(String message) { setStatus(message); }
            @Override public void displayTransientMessage(String message) {
                mainHandler.post(() -> Toast.makeText(StreamActivity.this, message, Toast.LENGTH_SHORT).show());
            }
            @Override public void rumble(short controllerNumber, short lowFreqMotor, short highFreqMotor) {}
            @Override public void rumbleTriggers(short controllerNumber, short leftTrigger, short rightTrigger) {}
            @Override public void setHdrMode(boolean enabled, byte[] hdrMetadata) {}
            @Override public void setMotionEventState(short controllerNumber, byte motionType, short reportRateHz) {}
            @Override public void setControllerLED(short controllerNumber, byte r, byte g, byte b) {}
        };
    }

    private void startHudUpdater() {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (destroyed.get()) return;
                int actualFps = decodedFrameCounter.getAndSet(0);
                if (streamStarted.get()) {
                    long rttInfo = MoonBridge.getEstimatedRttInfo();
                    long rttMs = (rttInfo >>> 32) & 0xFFFFFFFFL;
                    String summary = String.format(Locale.US, "%s · %dx%d · %dfps · %dms",
                            activeRouteTag, width, height, actualFps, rttMs);
                    hudText.setText(summary);

                    int dotColor = rttMs <= 30 ? 0xFF10B981 : (rttMs <= 75 ? 0xFFF59E0B : 0xFFEF4444);
                    if (hudDot != null && hudDot.getBackground() instanceof GradientDrawable) {
                        ((GradientDrawable) hudDot.getBackground()).setColor(dotColor);
                    }
                    if (drawerLinkBadge != null) {
                        drawerLinkBadge.setText(activeRouteDetail + " · " + rttMs + "ms");
                        drawerLinkBadge.setTextColor(dotColor);
                    }
                    if (drawerStatsSub != null) {
                        drawerStatsSub.setText(String.format(Locale.US, "%dx%d@%dHz · 实测 %dfps · %dMbps",
                                width, height, fps, actualFps, bitrateKbps / 1000));
                    }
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
        persistStreamPreferences();
        destroyed.set(true);
        streamStarted.set(false);
        mainHandler.removeCallbacks(dimFloatBallRunnable);
        cancelPendingMouseDown();
        if (Build.VERSION.SDK_INT >= 33 && backInvokedCallback != null) {
            try { getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback); } catch (Throwable ignored) {}
        }
        if (virtualControls != null) {
            virtualControls.setStreamActive(false);
            virtualControls.releaseAll();
        }
        new Thread(() -> {
            try { MoonBridge.interruptConnection(); } catch (Throwable ignored) {}
            synchronized (MoonBridge.class) {
                try { MoonBridge.stopConnection(); } catch (Throwable ignored) {}
                try { MoonBridge.cleanupBridge(); } catch (Throwable ignored) {}
            }
        }, "MoonShine-Teardown").start();
        super.onDestroy();
    }

    /**
     * Zero-Queue Low-Latency MediaCodec Renderer:
     * Drains any queued burst frames immediately and renders the freshest frame with System.nanoTime()
     * timestamp so P2P network jitter never builds a 100ms+ display backlog!
     */
    private class MediaCodecVideoRenderer extends VideoDecoderRenderer {
        private MediaCodec codec;
        private Thread outputThread;
        private volatile boolean running = false;
        private final ByteArrayOutputStream csdBuffer = new ByteArrayOutputStream();

        @Override
        public int setup(int format, int w, int h, int redrawRate) {
            try {
                width = w;
                height = h;
                mainHandler.post(StreamActivity.this::updateSurfaceLayout);

                String mime = (format & MoonBridge.VIDEO_FORMAT_MASK_H265) != 0
                        ? MediaFormat.MIMETYPE_VIDEO_HEVC
                        : MediaFormat.MIMETYPE_VIDEO_AVC;

                Surface surface = surfaceView.getHolder().getSurface();
                if (surface == null || !surface.isValid()) {
                    surfaceReadyLatch.await(3, TimeUnit.SECONDS);
                    surface = surfaceView.getHolder().getSurface();
                }
                applySurfaceFrameRate(surface);

                codec = MediaCodec.createDecoderByType(mime);
                MediaFormat mediaFormat = MediaFormat.createVideoFormat(mime, w, h);
                mediaFormat.setInteger(MediaFormat.KEY_FRAME_RATE, Math.max(30, redrawRate));
                mediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(w * h * 3 / 2, 2 * 1024 * 1024));
                try { mediaFormat.setInteger(MediaFormat.KEY_PRIORITY, 0); } catch (Throwable ignored) {}
                try { mediaFormat.setInteger(MediaFormat.KEY_OPERATING_RATE, Math.max(120, redrawRate)); } catch (Throwable ignored) {}
                if (Build.VERSION.SDK_INT >= 30) {
                    try { mediaFormat.setInteger(MediaFormat.KEY_LOW_LATENCY, 1); } catch (Throwable ignored) {}
                }

                try {
                    codec.configure(mediaFormat, surface, null, 0);
                } catch (Exception firstEx) {
                    LimeLog.warning("Primary MediaCodec configure failed, retrying minimal format: " + firstEx.getMessage());
                    MediaFormat fallback = MediaFormat.createVideoFormat(mime, w, h);
                    fallback.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(w * h, 1024 * 1024));
                    codec.reset();
                    codec.configure(fallback, surface, null, 0);
                }
                return 0;
            } catch (Exception e) {
                LimeLog.severe("MediaCodec setup failed: " + e.getMessage());
                return -1;
            }
        }

        @Override
        public void start() {
            if (codec == null) return;
            running = true;
            codec.start();
            outputThread = new Thread(() -> {
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                while (running) {
                    try {
                        int latestIdx = codec.dequeueOutputBuffer(info, 8000);
                        if (latestIdx >= 0) {
                            // Drain any burst frames immediately so we NEVER lag behind during P2P jitter!
                            int nextIdx;
                            while ((nextIdx = codec.dequeueOutputBuffer(info, 0)) >= 0) {
                                codec.releaseOutputBuffer(latestIdx, false);
                                latestIdx = nextIdx;
                            }
                            codec.releaseOutputBuffer(latestIdx, System.nanoTime());
                            decodedFrameCounter.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        if (!running) break;
                    }
                }
            }, "MoonShine-VideoOut");
            outputThread.setPriority(Thread.MAX_PRIORITY);
            outputThread.start();
        }

        @Override
        public void stop() {
            running = false;
            if (outputThread != null) {
                try { outputThread.join(400); } catch (InterruptedException ignored) {}
            }
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) {}
            }
        }

        @Override
        public int submitDecodeUnit(byte[] decodeUnitData, int decodeUnitLength, int decodeUnitType,
                                    int frameNumber, int frameType, char frameHostProcessingLatency,
                                    long receiveTimeUs, long enqueueTimeUs) {
            if (!running || codec == null) return MoonBridge.DR_OK;
            try {
                if (decodeUnitType != MoonBridge.BUFFER_TYPE_PICDATA) {
                    csdBuffer.write(decodeUnitData, 0, decodeUnitLength);
                    return MoonBridge.DR_OK;
                }

                int inIdx = codec.dequeueInputBuffer(12000);
                if (inIdx < 0) return MoonBridge.DR_NEED_IDR;
                ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                if (inBuf == null) return MoonBridge.DR_NEED_IDR;
                inBuf.clear();
                byte[] csd = csdBuffer.toByteArray();
                int totalLen = csd.length + decodeUnitLength;
                if (totalLen > inBuf.capacity()) {
                    csdBuffer.reset();
                    return MoonBridge.DR_NEED_IDR;
                }
                if (csd.length > 0) {
                    inBuf.put(csd);
                    csdBuffer.reset();
                }
                inBuf.put(decodeUnitData, 0, decodeUnitLength);
                int flags = frameType == MoonBridge.FRAME_TYPE_IDR ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                long ptsUs = System.nanoTime() / 1000L;
                codec.queueInputBuffer(inIdx, 0, totalLen, ptsUs, flags);
                return MoonBridge.DR_OK;
            } catch (Throwable t) {
                csdBuffer.reset();
                return MoonBridge.DR_NEED_IDR;
            }
        }

        @Override
        public void cleanup() {
            running = false;
            if (codec != null) {
                try { codec.release(); } catch (Throwable ignored) {}
                codec = null;
            }
        }

        @Override
        public int getCapabilities() {
            return MoonBridge.CAPABILITY_DIRECT_SUBMIT;
        }

        @Override
        public void setHdrMode(boolean enabled, byte[] hdrMetadata) {}
    }

    private class AudioTrackRenderer implements AudioRenderer {
        private AudioTrack track;
        private volatile boolean active = false;

        @Override
        public int setup(MoonBridge.AudioConfiguration audioConfiguration, int sampleRate, int samplesPerFrame) {
            try {
                int chMask = audioConfiguration.channelCount > 2
                        ? AudioFormat.CHANNEL_OUT_5POINT1
                        : AudioFormat.CHANNEL_OUT_STEREO;
                int minBuf = AudioTrack.getMinBufferSize(sampleRate, chMask, AudioFormat.ENCODING_PCM_16BIT);
                int bufSize = Math.max(minBuf, samplesPerFrame * audioConfiguration.channelCount * 2 * 4);
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
                AudioFormat fmt = new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(chMask)
                        .build();
                AudioTrack.Builder builder = new AudioTrack.Builder()
                        .setAudioAttributes(attrs)
                        .setAudioFormat(fmt)
                        .setBufferSizeInBytes(bufSize)
                        .setTransferMode(AudioTrack.MODE_STREAM);
                if (Build.VERSION.SDK_INT >= 26) {
                    builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
                }
                track = builder.build();
                return 0;
            } catch (Exception e) {
                LimeLog.warning("AudioTrack setup failed: " + e.getMessage());
                return -1;
            }
        }

        @Override
        public void start() {
            if (track != null) { active = true; track.play(); }
        }

        @Override
        public void stop() {
            active = false;
            if (track != null) {
                try { track.pause(); track.flush(); } catch (Throwable ignored) {}
            }
        }

        @Override
        public void playDecodedAudio(short[] audioData) {
            if (active && audioEnabled && track != null && audioData != null && audioData.length > 0) {
                try { track.write(audioData, 0, audioData.length, AudioTrack.WRITE_NON_BLOCKING); } catch (Throwable ignored) {}
            }
        }

        @Override
        public void cleanup() {
            active = false;
            if (track != null) {
                try { track.release(); } catch (Throwable ignored) {}
                track = null;
            }
        }
    }

    private GradientDrawable roundedBg(int color, int radiusDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) gd.setStroke(dp(1), strokeColor);
        return gd;
    }

    private int dp(float v) {
        return DisplayScaleHelper.dp(this, v);
    }
}
