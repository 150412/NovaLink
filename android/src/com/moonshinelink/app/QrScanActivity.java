package com.moonshinelink.app;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.text.InputType;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.moonshinelink.app.ui.DisplayScaleHelper;
import com.moonshinelink.app.ui.I18n;
import com.moonshinelink.app.ui.NovaTheme;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class QrScanActivity extends Activity {
    private static final int REQ_CAMERA = 1001;

    private TextureView textureView;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private CaptureRequest.Builder previewRequestBuilder;
    private ImageReader imageReader;
    private Surface previewSurface;
    private volatile boolean cameraResumed = false;
    private HandlerThread bgThread;
    private Handler bgHandler;
    private MultiFormatReader qrReader;
    private final AtomicBoolean decoded = new AtomicBoolean(false);

    private Size previewSize = new Size(1280, 720);
    private boolean flashAvailable = false;
    private boolean torchOn = false;
    private Button btnTorch;
    private Button btnClipDetected;
    private String detectedClipLink = null;
    private android.window.OnBackInvokedCallback backInvokedCallback;

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        finishWithAnim();
    }

    @SuppressWarnings("deprecation")
    private void finishWithAnim() {
        finish();
        overridePendingTransition(R.anim.page_fade_in, R.anim.page_slide_out_right);
    }

    @Override
    protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && backInvokedCallback != null) {
            try { getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback); } catch (Throwable ignored) {}
            backInvokedCallback = null;
        }
        super.onDestroy();
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(DisplayScaleHelper.wrapContext(newBase));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        DisplayScaleHelper.sanitizeActivityMetrics(this);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DisplayScaleHelper.sanitizeActivityMetrics(this);

        qrReader = new MultiFormatReader();
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        qrReader.setHints(hints);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        textureView = new TextureView(this);
        root.addView(textureView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top Obsidian Kinetic overlay bar (edge-to-edge WindowInsets aware)
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xCC0A0C11);
        topBar.setPadding(dp(14), dp(12), dp(14), dp(12));

        Button btnBack = new Button(this);
        btnBack.setText("← 返回");
        btnBack.setAllCaps(false);
        btnBack.setTextColor(NovaTheme.CHAMPAGNE_GOLD_BRIGHT);
        btnBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnBack.setTypeface(null, Typeface.BOLD);
        btnBack.setBackground(NovaTheme.makeStreamOptionChip(this, false, 12));
        btnBack.setPadding(dp(13), dp(6.5f), dp(13), dp(6.5f));
        btnBack.setMinWidth(0); btnBack.setMinimumWidth(0);
        NovaTheme.attachSpring(btnBack, 0.92f);
        btnBack.setOnClickListener(v -> finishWithAnim());

        if (Build.VERSION.SDK_INT >= 33) {
            backInvokedCallback = this::finishWithAnim;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCallback);
        }

        TextView title = new TextView(this);
        title.setText("扫描电脑端二维码");
        title.setTextColor(NovaTheme.CHAMPAGNE_GOLD_BRIGHT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(12), 0, dp(8), 0);

        btnTorch = new Button(this);
        btnTorch.setText("🔦 补光");
        btnTorch.setAllCaps(false);
        btnTorch.setTextColor(Color.WHITE);
        btnTorch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnTorch.setTypeface(null, Typeface.BOLD);
        btnTorch.setBackground(NovaTheme.makeStreamOptionChip(this, false, 12));
        btnTorch.setPadding(dp(13), dp(6.5f), dp(13), dp(6.5f));
        btnTorch.setMinWidth(0); btnTorch.setMinimumWidth(0);
        NovaTheme.attachSpring(btnTorch, 0.92f);
        btnTorch.setOnClickListener(v -> toggleTorch());

        topBar.addView(btnBack);
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(btnTorch);
        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Center Obsidian Kinetic Luminous Scan Frame + Caption
        LinearLayout centerGuide = new LinearLayout(this);
        centerGuide.setOrientation(LinearLayout.VERTICAL);
        centerGuide.setGravity(Gravity.CENTER_HORIZONTAL);

        View frame = new View(this);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0x0DE8C684);
        gd.setStroke(dp(2.8f), NovaTheme.KINETIC_CYAN);
        gd.setCornerRadius(dp(22));
        frame.setBackground(gd);
        centerGuide.addView(frame, new LinearLayout.LayoutParams(dp(252), dp(252)));

        TextView tip = new TextView(this);
        tip.setText("将电脑端「NovaLink」二维码放入框内即可自动配对秒连");
        tip.setTextColor(NovaTheme.CHAMPAGNE_GOLD_BRIGHT);
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tip.setTypeface(null, Typeface.BOLD);
        tip.setBackground(NovaTheme.makeStreamIsland(this, 14));
        tip.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(18);
        centerGuide.addView(tip, tipLp);

        root.addView(centerGuide, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Bottom Obsidian Kinetic Actions Box (edge-to-edge aware)
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomBar.setPadding(dp(18), dp(10), dp(18), dp(18));

        btnClipDetected = new Button(this);
        btnClipDetected.setText("⚡ 检测到剪贴板连接口令 · 一键连接");
        btnClipDetected.setAllCaps(false);
        btnClipDetected.setTextColor(NovaTheme.onAccentText(true));
        btnClipDetected.setTypeface(null, Typeface.BOLD);
        btnClipDetected.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f);
        btnClipDetected.setBackground(NovaTheme.makePrimaryGoldButton(this, true, 15));
        btnClipDetected.setPadding(dp(18), dp(11), dp(18), dp(11));
        btnClipDetected.setVisibility(View.GONE);
        NovaTheme.attachSpring(btnClipDetected, 0.96f);
        btnClipDetected.setOnClickListener(v -> {
            if (detectedClipLink != null) finishWithResult(detectedClipLink);
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = dp(10);
        bottomBar.addView(btnClipDetected, cLp);

        Button btnPaste = new Button(this);
        btnPaste.setText("📋 手动粘贴连接口令 / 链接");
        btnPaste.setAllCaps(false);
        btnPaste.setTextColor(NovaTheme.CHAMPAGNE_GOLD_BRIGHT);
        btnPaste.setTypeface(null, Typeface.BOLD);
        btnPaste.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btnPaste.setBackground(NovaTheme.makeStreamIsland(this, 15));
        btnPaste.setPadding(dp(20), dp(12), dp(20), dp(12));
        NovaTheme.attachSpring(btnPaste, 0.96f);
        btnPaste.setOnClickListener(v -> showManualLinkDialog());
        bottomBar.addView(btnPaste, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(bottomBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        setContentView(root);
        I18n.init(this);
        I18n.localizeViewTree(root);
        DisplayScaleHelper.applyEdgeToEdge(this, true, root, topBar, bottomBar);
    }

    private void checkClipboardLink() {
        detectedClipLink = null;
        if (btnClipDetected != null) btnClipDetected.setVisibility(View.GONE);
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence cs = clip.getItemAt(0).coerceToText(this);
                    if (cs != null) {
                        String txt = cs.toString().trim();
                        if (txt.startsWith("moonshine://") || txt.contains("/connect?")) {
                            detectedClipLink = txt;
                            if (btnClipDetected != null) btnClipDetected.setVisibility(View.VISIBLE);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private void toggleTorch() {
        if (!flashAvailable || previewRequestBuilder == null || captureSession == null) {
            Toast.makeText(this, "当前设备不支持补光灯", Toast.LENGTH_SHORT).show();
            return;
        }
        torchOn = !torchOn;
        try {
            previewRequestBuilder.set(CaptureRequest.FLASH_MODE,
                    torchOn ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            captureSession.setRepeatingRequest(previewRequestBuilder.build(), null, bgHandler);
            btnTorch.setText(torchOn ? "🔦 关灯" : "🔦 补光");
            btnTorch.setTextColor(torchOn ? NovaTheme.onAccentText(true) : Color.WHITE);
            btnTorch.setBackground(NovaTheme.makeStreamOptionChip(this, torchOn, 12));
        } catch (Exception e) {
            torchOn = false;
        }
    }

    private void showManualLinkDialog() {
        EditText input = new EditText(this);
        input.setHint("moonshine://connect?...");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        com.moonshinelink.app.ui.LiquidGlassDialog.styleGlassInput(this, true, input);
        if (detectedClipLink != null) input.setText(detectedClipLink);
        com.moonshinelink.app.ui.LiquidGlassDialog.showCustom(
                this, true, "粘贴电脑连接链接", null, input, "连接", "取消", false, () -> {
                    String txt = input.getText().toString().trim();
                    if (!txt.isEmpty()) finishWithResult(txt);
                });
    }

    @Override
    protected void onResume() {
        super.onResume();
        cameraResumed = true;
        DisplayScaleHelper.sanitizeActivityMetrics(this);
        checkClipboardLink();
        startBgThread();
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (cameraResumed && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    openCamera(width, height);
                }
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                applyCenterCropTransform(width, height);
            }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) { return true; }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
        });
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{ Manifest.permission.CAMERA }, REQ_CAMERA);
            return;
        }
        if (textureView.isAvailable()) {
            openCamera(textureView.getWidth(), textureView.getHeight());
        }
    }

    @Override
    protected void onPause() {
        cameraResumed = false;
        torchOn = false;
        closeCamera();
        stopBgThread();
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_CAMERA && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (textureView.isAvailable()) openCamera(textureView.getWidth(), textureView.getHeight());
        } else {
            Toast.makeText(this, "未授予相机权限，可使用底部手动粘贴连接", Toast.LENGTH_SHORT).show();
        }
    }

    private void startBgThread() {
        bgThread = new HandlerThread("MoonShine-QR");
        bgThread.start();
        bgHandler = new Handler(bgThread.getLooper());
    }

    private void stopBgThread() {
        if (bgThread != null) {
            bgThread.quitSafely();
            try { bgThread.join(500); } catch (InterruptedException ignored) {}
            bgThread = null;
            bgHandler = null;
        }
    }

    private final Object cameraLock = new Object();

    private void openCamera(int viewW, int viewH) {
        synchronized (cameraLock) {
            if (!cameraResumed || cameraDevice != null) return;
            try {
                CameraManager mgr = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
                String backCam = null;
                CameraCharacteristics chosenChars = null;
                for (String id : mgr.getCameraIdList()) {
                    CameraCharacteristics ch = mgr.getCameraCharacteristics(id);
                    Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                    if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                        backCam = id;
                        chosenChars = ch;
                        break;
                    }
                    if (backCam == null) {
                        backCam = id;
                        chosenChars = ch;
                    }
                }
                if (backCam == null) return;

                Size yuvSize = new Size(960, 720);
                if (chosenChars != null) {
                    Boolean hasFlash = chosenChars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                    flashAvailable = Boolean.TRUE.equals(hasFlash);
                    StreamConfigurationMap map = chosenChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                    if (map != null) {
                        Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
                        if (sizes != null && sizes.length > 0) {
                            previewSize = pickBestPreviewSize(sizes);
                        }
                        Size[] yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888);
                        if (yuvSizes != null && yuvSizes.length > 0) {
                            yuvSize = pickBestYuvSize(yuvSizes);
                        }
                    }
                }
                runOnUiThread(() -> applyCenterCropTransform(viewW, viewH));

                if (imageReader != null) {
                    try { imageReader.close(); } catch (Throwable ignored) {}
                    imageReader = null;
                }
                imageReader = ImageReader.newInstance(yuvSize.getWidth(), yuvSize.getHeight(), ImageFormat.YUV_420_888, 2);
                imageReader.setOnImageAvailableListener(reader -> {
                    Image img = reader.acquireLatestImage();
                    if (img == null) return;
                    try {
                        if (!decoded.get()) tryDecodeImage(img);
                    } finally {
                        img.close();
                    }
                }, bgHandler);

                mgr.openCamera(backCam, new CameraDevice.StateCallback() {
                    @Override public void onOpened(CameraDevice camera) {
                        synchronized (cameraLock) {
                            if (!cameraResumed || isFinishing() || isDestroyed() || bgHandler == null) {
                                camera.close();
                                return;
                            }
                            cameraDevice = camera;
                            startPreview();
                        }
                    }
                    @Override public void onDisconnected(CameraDevice camera) {
                        synchronized (cameraLock) {
                            camera.close();
                            if (cameraDevice == camera) cameraDevice = null;
                        }
                    }
                    @Override public void onError(CameraDevice camera, int error) {
                        synchronized (cameraLock) {
                            camera.close();
                            if (cameraDevice == camera) cameraDevice = null;
                        }
                    }
                }, bgHandler);
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "打开相机失败: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }
    }

    private static Size pickBestYuvSize(Size[] sizes) {
        Size best = sizes[0];
        int bestScore = Integer.MAX_VALUE;
        for (Size s : sizes) {
            if (s.getWidth() > 1280 || s.getHeight() > 960) continue;
            if (s.getWidth() < 480 || s.getHeight() < 360) continue;
            int score = Math.abs(s.getWidth() - 960) + Math.abs(s.getHeight() - 720);
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private static Size pickBestPreviewSize(Size[] sizes) {
        Size best = sizes[0];
        int bestScore = Integer.MAX_VALUE;
        for (Size s : sizes) {
            if (s.getWidth() > 1920 || s.getHeight() > 1440) continue;
            if (s.getWidth() < 640 || s.getHeight() < 480) continue;
            int score = Math.abs(s.getWidth() - 1280) + Math.abs(s.getHeight() - 720);
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private void applyCenterCropTransform(int viewW, int viewH) {
        if (textureView == null || viewW <= 0 || viewH <= 0) return;
        // Portrait activity: sensor buffer is landscape (previewSize.getWidth() x previewSize.getHeight())
        float bufW = previewSize.getHeight();
        float bufH = previewSize.getWidth();
        float scaleX = 1f;
        float scaleY = 1f;
        float viewAspect = (float) viewW / (float) viewH;
        float bufAspect = bufW / bufH;
        if (viewAspect > bufAspect) {
            scaleY = viewAspect / bufAspect;
        } else {
            scaleX = bufAspect / viewAspect;
        }
        Matrix m = new Matrix();
        m.setScale(scaleX, scaleY, viewW * 0.5f, viewH * 0.5f);
        textureView.setTransform(m);
    }

    @SuppressWarnings("deprecation")
    private void startPreview() {
        try {
            SurfaceTexture st = textureView.getSurfaceTexture();
            if (st == null || cameraDevice == null || imageReader == null) return;
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            if (previewSurface != null) {
                try { previewSurface.release(); } catch (Throwable ignored) {}
                previewSurface = null;
            }
            previewSurface = new Surface(st);
            Surface readerSurface = imageReader.getSurface();

            previewRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewRequestBuilder.addTarget(previewSurface);
            previewRequestBuilder.addTarget(readerSurface);
            previewRequestBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);

            CameraCaptureSession.StateCallback cb = new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession session) {
                    synchronized (cameraLock) {
                        if (cameraDevice == null || !cameraResumed) {
                            try { session.close(); } catch (Throwable ignored) {}
                            return;
                        }
                        captureSession = session;
                        try {
                            session.setRepeatingRequest(previewRequestBuilder.build(), null, bgHandler);
                        } catch (Exception ignored) {}
                    }
                }
                @Override
                public void onConfigureFailed(CameraCaptureSession session) {
                    runOnUiThread(() -> Toast.makeText(QrScanActivity.this, "相机预览初始化失败，可使用底部手动粘贴连接", Toast.LENGTH_SHORT).show());
                }
            };

            if (Build.VERSION.SDK_INT >= 28) {
                SessionConfiguration cfg = new SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        Arrays.asList(new OutputConfiguration(previewSurface), new OutputConfiguration(readerSurface)),
                        command -> { if (bgHandler != null) bgHandler.post(command); },
                        cb);
                cameraDevice.createCaptureSession(cfg);
            } else {
                cameraDevice.createCaptureSession(Arrays.asList(previewSurface, readerSurface), cb, bgHandler);
            }
        } catch (Exception ignored) {}
    }

    private void tryDecodeImage(Image img) {
        try {
            int w = img.getWidth();
            int h = img.getHeight();
            Image.Plane yPlane = img.getPlanes()[0];
            ByteBuffer buf = yPlane.getBuffer();
            int rowStride = yPlane.getRowStride();
            byte[] yBytes = new byte[w * h];
            if (rowStride == w) {
                buf.get(yBytes, 0, Math.min(buf.remaining(), yBytes.length));
            } else {
                byte[] rowBuf = new byte[rowStride];
                for (int r = 0; r < h; r++) {
                    int rem = buf.remaining();
                    if (rem <= 0) break;
                    int readLen = Math.min(rowStride, rem);
                    buf.get(rowBuf, 0, readLen);
                    System.arraycopy(rowBuf, 0, yBytes, r * w, Math.min(w, readLen));
                }
            }
            PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(yBytes, w, h, 0, 0, w, h, false);
            BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
            Result res = qrReader.decodeWithState(bitmap);
            if (res != null && res.getText() != null && !res.getText().isEmpty()) {
                if (decoded.compareAndSet(false, true)) {
                    runOnUiThread(() -> {
                        DisplayScaleHelper.vibrateTick(textureView, this, true);
                        finishWithResult(res.getText());
                    });
                }
            }
        } catch (Exception ignored) {
            qrReader.reset();
        }
    }

    private void finishWithResult(String text) {
        Intent data = new Intent();
        data.putExtra("qr_text", text);
        setResult(RESULT_OK, data);
        finish();
    }

    private void closeCamera() {
        synchronized (cameraLock) {
            if (captureSession != null) { try { captureSession.close(); } catch (Throwable ignored) {} captureSession = null; }
            if (cameraDevice != null) { try { cameraDevice.close(); } catch (Throwable ignored) {} cameraDevice = null; }
            if (previewSurface != null) { try { previewSurface.release(); } catch (Throwable ignored) {} previewSurface = null; }
            if (imageReader != null) { try { imageReader.close(); } catch (Throwable ignored) {} imageReader = null; }
        }
    }

    private int dp(float v) {
        return DisplayScaleHelper.dp(this, v);
    }
}
