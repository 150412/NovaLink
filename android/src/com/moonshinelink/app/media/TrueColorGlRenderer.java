package com.moonshinelink.app.media;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import com.limelight.LimeLog;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * UltraLink v8.2 100% Zero-Copy Hardware Dual-SurfaceTexture True Color (YUV 4:4:4) & 4K Retina Supersampling Renderer.
 * Architecture:
 * - Main hardware MediaCodec decodes ZERO-COPY into GPU SurfaceTexture #0 (uMainOes, GL_TEXTURE_EXTERNAL_OES).
 * - Optional Aux 4:4:4 chroma MediaCodec ALSO decodes ZERO-COPY into GPU SurfaceTexture #1 (uAuxOes).
 * - 4K -> 1080p/2K Retina Anti-Aliased Downscaling (ZERO jaggies, ZERO font blur!):
 *   * In 4:4:4 mode (uHasAux == 1): computes exact analytical pixel-area coverage over the screen pixel's
 *     footprint in 4K space (3x3 footprint for 1.02x..2.0x downscale, 4-tap bilinear for upscale) with
 *     zero-ringing micro-contrast sharpening (strictly clamped to local [min, max]).
 *   * In 4:2:0 mode (uHasAux == 0): uses 4-tap bilinear-accelerated area supersampling (covering up to 16
 *     4K source texels per screen pixel) + zero-ringing CAS sharpening, completely eliminating HWC 1-tap aliasing!
 */
public final class TrueColorGlRenderer {
    // Fullscreen quad (x, y, u, v): top-left is vUv=(0,0), bottom-right is vUv=(1,1)
    private static final float[] QUAD_VERTS = {
            -1f, -1f, 0f, 1f,
             1f, -1f, 1f, 1f,
            -1f,  1f, 0f, 0f,
             1f,  1f, 1f, 0f
    };

    private static final String VS_MAIN =
            "attribute vec2 aPos;\n" +
            "attribute vec2 aUv;\n" +
            "varying vec2 vUv;\n" +
            "void main() {\n" +
            "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "  vUv = aUv;\n" +
            "}\n";

    private static final String FS_MAIN =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision highp float;\n" +
            "varying vec2 vUv;\n" +
            "uniform samplerExternalOES uMainOes;\n" +
            "uniform mat4 uMainTexMatrix;\n" +
            "uniform samplerExternalOES uAuxOes;\n" +
            "uniform mat4 uAuxTexMatrix;\n" +
            "uniform int uHasAux;\n" +
            "uniform vec2 uVideoSizeF;\n" +
            "uniform vec2 uSurfaceSizeF;\n" +
            "vec3 sampleMainUv(vec2 uv) {\n" +
            "  vec2 cUv = clamp(uv, vec2(0.0), vec2(1.0));\n" +
            "  vec2 mUv = (uMainTexMatrix * vec4(cUv.x, 1.0 - cUv.y, 0.0, 1.0)).xy;\n" +
            "  return texture2D(uMainOes, mUv).rgb;\n" +
            "}\n" +
            "vec3 sampleMainPx(vec2 px, vec2 vs) {\n" +
            "  vec2 cp = clamp(px, vec2(0.0), vs - vec2(1.0));\n" +
            "  vec2 nUv = (cp + vec2(0.5)) / vs;\n" +
            "  vec2 mUv = (uMainTexMatrix * vec4(nUv.x, 1.0 - nUv.y, 0.0, 1.0)).xy;\n" +
            "  return texture2D(uMainOes, mUv).rgb;\n" +
            "}\n" +
            "vec3 sampleAuxCoord(vec2 pxCoord, vec2 vs) {\n" +
            "  vec2 nUv = clamp(pxCoord / vs, vec2(0.0), vec2(1.0));\n" +
            "  vec2 aUv = (uAuxTexMatrix * vec4(nUv.x, 1.0 - nUv.y, 0.0, 1.0)).xy;\n" +
            "  return texture2D(uAuxOes, aUv).rgb;\n" +
            "}\n" +
            "float decodeAuxYChroma(vec3 auxRgb) {\n" +
            "  float yA = dot(auxRgb, vec3(0.2126, 0.7152, 0.0722));\n" +
            "  return clamp((yA - 0.5) / 0.44, -0.5, 0.5);\n" +
            "}\n" +
            "vec3 fetch444(vec2 px, vec2 vs) {\n" +
            "  vec2 p = clamp(px, vec2(0.0), vs - vec2(1.0));\n" +
            "  vec3 mainRgb = sampleMainPx(p, vs);\n" +
            "  float rx = mod(p.x, 2.0);\n" +
            "  float ry = mod(p.y, 2.0);\n" +
            "  if (rx < 0.5 && ry < 0.5) {\n" +
            "    return mainRgb;\n" +
            "  }\n" +
            "  vec2 halfS = vs * 0.5;\n" +
            "  vec2 b = floor(p * 0.5);\n" +
            "  float y = dot(mainRgb, vec3(0.2126, 0.7152, 0.0722));\n" +
            "  if (mainRgb.r <= 0.008 || mainRgb.r >= 0.992 ||\n" +
            "      mainRgb.g <= 0.008 || mainRgb.g >= 0.992 ||\n" +
            "      mainRgb.b <= 0.008 || mainRgb.b >= 0.992) {\n" +
            "    vec3 rgb00 = sampleMainPx(b * 2.0, vs);\n" +
            "    float y00 = dot(rgb00, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    float cb00 = (rgb00.b - y00) / 1.8556;\n" +
            "    float cr00 = (rgb00.r - y00) / 1.5748;\n" +
            "    float oR = 1.5748 * cr00;\n" +
            "    float oG = -0.187324 * cb00 - 0.468124 * cr00;\n" +
            "    float oB = 1.8556 * cb00;\n" +
            "    float sumY = 0.0;\n" +
            "    float sumW = 0.0;\n" +
            "    if (mainRgb.r > 0.008 && mainRgb.r < 0.992) { sumY += 0.2126 * (mainRgb.r - oR); sumW += 0.2126; }\n" +
            "    if (mainRgb.g > 0.008 && mainRgb.g < 0.992) { sumY += 0.7152 * (mainRgb.g - oG); sumW += 0.7152; }\n" +
            "    if (mainRgb.b > 0.008 && mainRgb.b < 0.992) { sumY += 0.0722 * (mainRgb.b - oB); sumW += 0.0722; }\n" +
            "    if (sumW > 0.01) {\n" +
            "      y = clamp(sumY / sumW, 0.0, 1.0);\n" +
            "    }\n" +
            "  }\n" +
            "  float cb;\n" +
            "  float cr;\n" +
            "  if (rx >= 0.5 && ry < 0.5) {\n" +
            "    cb = decodeAuxYChroma(sampleAuxCoord(b + vec2(0.5), vs));\n" +
            "    cr = decodeAuxYChroma(sampleAuxCoord(b + halfS + vec2(0.5), vs));\n" +
            "  } else if (rx < 0.5 && ry >= 0.5) {\n" +
            "    cb = decodeAuxYChroma(sampleAuxCoord(vec2(b.x + halfS.x + 0.5, b.y + 0.5), vs));\n" +
            "    vec3 cRgb = sampleAuxCoord(b * 2.0 + vec2(0.5), vs);\n" +
            "    float yC = dot(cRgb, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    cr = clamp(((cRgb.b - yC) / 1.8556) / 0.29, -0.5, 0.5);\n" +
            "  } else {\n" +
            "    cb = decodeAuxYChroma(sampleAuxCoord(vec2(b.x + 0.5, b.y + halfS.y + 0.5), vs));\n" +
            "    vec3 cRgb = sampleAuxCoord(b * 2.0 + vec2(0.5), vs);\n" +
            "    float yC = dot(cRgb, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    cr = clamp(((cRgb.r - yC) / 1.5748) / 0.34, -0.5, 0.5);\n" +
            "  }\n" +
            "  return clamp(vec3(y + 1.5748 * cr, y - 0.187324 * cb - 0.468124 * cr, y + 1.8556 * cb), 0.0, 1.0);\n" +
            "}\n" +
            "vec4 accum444Row(float py, float wy, float bx0, vec3 wx, vec2 vs, inout vec3 mn, inout vec3 mx) {\n" +
            "  vec3 sum = vec3(0.0);\n" +
            "  float wSum = 0.0;\n" +
            "  if (wx.x > 0.002) { float w = wx.x * wy; vec3 c = fetch444(vec2(bx0, py), vs); sum += c * w; wSum += w; mn = min(mn, c); mx = max(mx, c); }\n" +
            "  if (wx.y > 0.002) { float w = wx.y * wy; vec3 c = fetch444(vec2(bx0 + 1.0, py), vs); sum += c * w; wSum += w; mn = min(mn, c); mx = max(mx, c); }\n" +
            "  if (wx.z > 0.002) { float w = wx.z * wy; vec3 c = fetch444(vec2(bx0 + 2.0, py), vs); sum += c * w; wSum += w; mn = min(mn, c); mx = max(mx, c); }\n" +
            "  return vec4(sum, wSum);\n" +
            "}\n" +
            "void main() {\n" +
            "  vec2 vs = max(vec2(2.0), uVideoSizeF);\n" +
            "  vec2 ss = max(vec2(1.0), uSurfaceSizeF);\n" +
            "  vec2 scale = vs / ss;\n" +
            "  if (uHasAux == 0) {\n" +
            "    if (scale.x > 1.05 || scale.y > 1.05) {\n" +
            "      // 4-tap bilinear supersampled 4K -> 1080p/2K area filter + zero-ringing CAS text sharpening\n" +
            "      vec2 d = (scale * 0.25) / vs;\n" +
            "      vec3 c00 = sampleMainUv(vUv + vec2(-d.x, -d.y));\n" +
            "      vec3 c10 = sampleMainUv(vUv + vec2( d.x, -d.y));\n" +
            "      vec3 c01 = sampleMainUv(vUv + vec2(-d.x,  d.y));\n" +
            "      vec3 c11 = sampleMainUv(vUv + vec2( d.x,  d.y));\n" +
            "      vec3 cMid = sampleMainUv(vUv);\n" +
            "      vec3 avg = 0.25 * (c00 + c10 + c01 + c11);\n" +
            "      vec3 mn = min(min(c00, c10), min(c01, min(c11, cMid)));\n" +
            "      vec3 mx = max(max(c00, c10), max(c01, max(c11, cMid)));\n" +
            "      gl_FragColor = vec4(clamp(avg + 0.28 * (cMid - avg), mn, mx), 1.0);\n" +
            "      return;\n" +
            "    }\n" +
            "    vec3 cMid = sampleMainUv(vUv);\n" +
            "    vec2 t = vec2(1.0) / vs;\n" +
            "    vec3 n0 = sampleMainUv(vUv + vec2(-t.x, 0.0));\n" +
            "    vec3 n1 = sampleMainUv(vUv + vec2( t.x, 0.0));\n" +
            "    vec3 n2 = sampleMainUv(vUv + vec2(0.0, -t.y));\n" +
            "    vec3 n3 = sampleMainUv(vUv + vec2(0.0,  t.y));\n" +
            "    vec3 avgN = 0.25 * (n0 + n1 + n2 + n3);\n" +
            "    vec3 mn = min(cMid, min(min(n0, n1), min(n2, n3)));\n" +
            "    vec3 mx = max(cMid, max(max(n0, n1), max(n2, n3)));\n" +
            "    gl_FragColor = vec4(clamp(cMid + 0.18 * (cMid - avgN), mn, mx), 1.0);\n" +
            "    return;\n" +
            "  }\n" +
            "  vec2 vPos = vUv * vs;\n" +
            "  if (abs(scale.x - 1.0) <= 0.02 && abs(scale.y - 1.0) <= 0.02) {\n" +
            "    gl_FragColor = vec4(fetch444(floor(vPos), vs), 1.0);\n" +
            "    return;\n" +
            "  }\n" +
            "  if (scale.x > 1.02 || scale.y > 1.02) {\n" +
            "    // Exact analytical pixel-area coverage integration (zero jaggies on 4K -> 2352x1080/1080p!)\n" +
            "    vec2 fp = min(scale, vec2(2.0));\n" +
            "    vec2 pMin = vPos - 0.5 * fp;\n" +
            "    vec2 pMax = vPos + 0.5 * fp;\n" +
            "    vec2 i0 = floor(pMin);\n" +
            "    vec3 wx = vec3(\n" +
            "      clamp(min(pMax.x, i0.x + 1.0) - pMin.x, 0.0, 1.0),\n" +
            "      clamp(min(pMax.x, i0.x + 2.0) - max(pMin.x, i0.x + 1.0), 0.0, 1.0),\n" +
            "      clamp(pMax.x - max(pMin.x, i0.x + 2.0), 0.0, 1.0)\n" +
            "    ) / max(fp.x, 0.0001);\n" +
            "    vec3 wy = vec3(\n" +
            "      clamp(min(pMax.y, i0.y + 1.0) - pMin.y, 0.0, 1.0),\n" +
            "      clamp(min(pMax.y, i0.y + 2.0) - max(pMin.y, i0.y + 1.0), 0.0, 1.0),\n" +
            "      clamp(pMax.y - max(pMin.y, i0.y + 2.0), 0.0, 1.0)\n" +
            "    ) / max(fp.y, 0.0001);\n" +
            "    vec3 mn = vec3(1.0);\n" +
            "    vec3 mx = vec3(0.0);\n" +
            "    vec4 acc = vec4(0.0);\n" +
            "    if (wy.x > 0.002) acc += accum444Row(i0.y, wy.x, i0.x, wx, vs, mn, mx);\n" +
            "    if (wy.y > 0.002) acc += accum444Row(i0.y + 1.0, wy.y, i0.x, wx, vs, mn, mx);\n" +
            "    if (wy.z > 0.002) acc += accum444Row(i0.y + 2.0, wy.z, i0.x, wx, vs, mn, mx);\n" +
            "    vec3 areaRgb = acc.rgb / max(acc.a, 0.0001);\n" +
            "    vec3 centerRgb = fetch444(floor(vPos), vs);\n" +
            "    gl_FragColor = vec4(clamp(areaRgb + 0.22 * (centerRgb - areaRgb), mn, mx), 1.0);\n" +
            "    return;\n" +
            "  }\n" +
            "  // Smooth 4:4:4 bilinear upscaling (eliminates blocky nearest-neighbor pixels on 720p/1080p!)\n" +
            "  vec2 fPos = vPos - vec2(0.5);\n" +
            "  vec2 p0 = floor(fPos);\n" +
            "  vec2 f = fract(fPos);\n" +
            "  vec3 c00 = fetch444(p0, vs);\n" +
            "  vec3 c10 = fetch444(p0 + vec2(1.0, 0.0), vs);\n" +
            "  vec3 c01 = fetch444(p0 + vec2(0.0, 1.0), vs);\n" +
            "  vec3 c11 = fetch444(p0 + vec2(1.0, 1.0), vs);\n" +
            "  gl_FragColor = vec4(mix(mix(c00, c10, f.x), mix(c01, c11, f.x), f.y), 1.0);\n" +
            "}\n";

    private Surface outputSurface;
    private final AtomicBoolean released = new AtomicBoolean(false);
    private final Object releaseLock = new Object();
    private final Runnable onFramePresented;

    private HandlerThread glThread;
    private Handler glHandler;

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLConfig eglConfig = null;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private volatile boolean eglReady = false;

    private int program;
    private int mainOesTexId;
    private int auxOesTexId;
    private int locPos = 0, locUv = 1;
    private int locMainTexMatrix, locAuxTexMatrix, locHasAux, locVideoSize, locSurfaceSize;
    private int locMainOes, locAuxOes;
    private FloatBuffer quadBuffer;

    private SurfaceTexture mainSurfaceTexture;
    private Surface mainInputSurface;
    private SurfaceTexture auxSurfaceTexture;
    private Surface auxInputSurface;
    private final float[] mainTexMatrix = new float[16];
    private final float[] auxTexMatrix = new float[16];

    private volatile int videoW;
    private volatile int videoH;
    private volatile boolean auxEnabled = false;
    private boolean mainFramePending = false;
    private boolean auxFramePending = false;
    private boolean hasMainFrame = false;
    private boolean hasAuxFrame = false;
    private boolean mainFilterNearest = false;

    public TrueColorGlRenderer(Surface outputSurface, int width, int height, Runnable onFramePresented) {
        if (outputSurface == null || !outputSurface.isValid()) {
            throw new IllegalArgumentException("Output Surface is null or invalid");
        }
        this.outputSurface = outputSurface;
        this.videoW = Math.max(64, width);
        this.videoH = Math.max(64, height);
        this.onFramePresented = onFramePresented;
        Matrix.setIdentityM(mainTexMatrix, 0);
        Matrix.setIdentityM(auxTexMatrix, 0);

        quadBuffer = ByteBuffer.allocateDirect(QUAD_VERTS.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        quadBuffer.put(QUAD_VERTS).position(0);

        glThread = new HandlerThread("MS8-TrueColorGL");
        glThread.start();
        glHandler = new Handler(glThread.getLooper());

        final CountDownLatch initLatch = new CountDownLatch(1);
        final Throwable[] initErr = new Throwable[1];
        glHandler.post(() -> {
            try {
                initEglAndGl();
            } catch (Throwable t) {
                initErr[0] = t;
                destroyEglLocked();
            } finally {
                initLatch.countDown();
            }
        });
        try { initLatch.await(3000, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}

        if (!eglReady || mainInputSurface == null || auxInputSurface == null || initErr[0] != null) {
            release();
            throw new IllegalStateException("TrueColor EGL init failed: " + (initErr[0] != null ? initErr[0].getMessage() : "timeout"));
        }
    }

    public Surface getMainInputSurface() {
        return mainInputSurface;
    }

    public Surface getAuxInputSurface() {
        return auxInputSurface;
    }

    public void setAuxEnabled(boolean enabled) {
        this.auxEnabled = enabled;
        Handler lh = glHandler;
        if (lh != null && !released.get()) {
            lh.post(() -> {
                if (!enabled) {
                    hasAuxFrame = false;
                    auxFramePending = false;
                    if (hasMainFrame) {
                        drawFrame(false);
                    }
                }
            });
        }
    }

    public void updateStreamDimensions(int w, int h) {
        if (w >= 64 && h >= 64) {
            boolean changed = (this.videoW != w || this.videoH != h);
            this.videoW = w;
            this.videoH = h;
            Handler lh = glHandler;
            if (lh != null && !released.get()) {
                lh.post(() -> {
                    try {
                        if (changed) {
                            hasAuxFrame = false;
                            auxFramePending = false;
                        }
                        if (mainSurfaceTexture != null) mainSurfaceTexture.setDefaultBufferSize(w, h);
                        if (auxSurfaceTexture != null) auxSurfaceTexture.setDefaultBufferSize(w, h);
                    } catch (Throwable ignored) {}
                });
            }
        }
    }

    public void invalidateAux() {
        Handler lh = glHandler;
        if (lh != null && !released.get()) {
            lh.post(() -> {
                hasAuxFrame = false;
                auxFramePending = false;
                if (hasMainFrame) {
                    drawFrame(false);
                }
            });
        }
    }

    public boolean isEglReady() {
        return eglReady && !released.get() && eglSurface != EGL14.EGL_NO_SURFACE;
    }

    /**
     * Synchronously releases the current EGL window surface when SurfaceView is destroyed (background/lockscreen),
     * while preserving the EGLContext and SurfaceTextures so MediaCodec does not crash on a dead ANativeWindow.
     */
    public void detachOutputSurface() {
        if (released.get()) return;
        synchronized (releaseLock) {
            Handler h = glHandler;
            HandlerThread t = glThread;
            if (h != null && t != null && t.isAlive()) {
                final CountDownLatch done = new CountDownLatch(1);
                boolean posted = h.post(() -> {
                    try {
                        eglReady = false;
                        outputSurface = null;
                        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                                EGL14.eglDestroySurface(eglDisplay, eglSurface);
                                eglSurface = EGL14.EGL_NO_SURFACE;
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        done.countDown();
                    }
                });
                if (posted && Thread.currentThread() != t) {
                    try { done.await(600, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
                }
            }
        }
    }

    /**
     * Rebinds the EGL window surface onto a newly created SurfaceView Surface after resume/unlock.
     * Returns true if the EGL window surface was successfully attached, false if full renderer recreation is needed.
     */
    public boolean attachOutputSurface(final Surface newSurface) {
        if (released.get() || newSurface == null || !newSurface.isValid()) return false;
        synchronized (releaseLock) {
            Handler h = glHandler;
            HandlerThread t = glThread;
            if (h == null || t == null || !t.isAlive() || released.get()) return false;
            final CountDownLatch done = new CountDownLatch(1);
            final boolean[] ok = new boolean[]{ false };
            boolean posted = h.post(() -> {
                try {
                    if (released.get() || !newSurface.isValid()
                            || eglDisplay == EGL14.EGL_NO_DISPLAY
                            || eglContext == EGL14.EGL_NO_CONTEXT
                            || eglConfig == null) {
                        return;
                    }
                    eglReady = false;
                    EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                    if (eglSurface != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(eglDisplay, eglSurface);
                        eglSurface = EGL14.EGL_NO_SURFACE;
                    }
                    int[] surfAttribs = { EGL14.EGL_NONE };
                    EGLSurface created = EGL14.EGL_NO_SURFACE;
                    for (int attempt = 0; attempt < 4; attempt++) {
                        if (!newSurface.isValid() || released.get()) break;
                        created = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, newSurface, surfAttribs, 0);
                        if (created != null && created != EGL14.EGL_NO_SURFACE) break;
                        if (attempt < 3) {
                            try { Thread.sleep(45); } catch (InterruptedException ignored) {}
                        }
                    }
                    if (created == null || created == EGL14.EGL_NO_SURFACE) {
                        return;
                    }
                    if (!EGL14.eglMakeCurrent(eglDisplay, created, created, eglContext)) {
                        try { EGL14.eglDestroySurface(eglDisplay, created); } catch (Throwable ignored) {}
                        return;
                    }
                    EGL14.eglSwapInterval(eglDisplay, 0);
                    eglSurface = created;
                    outputSurface = newSurface;
                    eglReady = true;
                    ok[0] = true;
                    if (mainFramePending || hasMainFrame) {
                        drawFrame(false);
                    }
                } catch (Throwable ignored) {
                    eglReady = false;
                    ok[0] = false;
                } finally {
                    done.countDown();
                }
            });
            if (posted && Thread.currentThread() != t) {
                try { done.await(1500, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
            }
            return ok[0];
        }
    }

    private void initEglAndGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) throw new IllegalStateException("eglGetDisplay failed");
        int[] ver = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) throw new IllegalStateException("eglInitialize failed");

        EGLConfig chosenConfig = chooseEglConfig(EGL14.EGL_OPENGL_ES2_BIT);
        if (chosenConfig == null) throw new IllegalStateException("eglChooseConfig failed");
        eglConfig = chosenConfig;

        int[] ctx2 = { EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE };
        eglContext = EGL14.eglCreateContext(eglDisplay, chosenConfig, EGL14.EGL_NO_CONTEXT, ctx2, 0);
        if (eglContext == null || eglContext == EGL14.EGL_NO_CONTEXT) {
            throw new IllegalStateException("eglCreateContext failed");
        }

        // Retry eglCreateWindowSurface up to 4x (handles SurfaceFlinger producer release lag after mid-stream HDR toggle)
        int[] surfAttribs = { EGL14.EGL_NONE };
        for (int attempt = 0; attempt < 4; attempt++) {
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, chosenConfig, outputSurface, surfAttribs, 0);
            if (eglSurface != null && eglSurface != EGL14.EGL_NO_SURFACE) break;
            if (attempt < 3) {
                try { Thread.sleep(50); } catch (InterruptedException ignored) {}
            }
        }
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
            throw new IllegalStateException("eglCreateWindowSurface failed (err=0x" + Integer.toHexString(EGL14.eglGetError()) + ")");
        }

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw new IllegalStateException("eglMakeCurrent failed");
        }
        EGL14.eglSwapInterval(eglDisplay, 0);

        program = buildProgram(VS_MAIN, FS_MAIN);
        if (program == 0) {
            throw new IllegalStateException("GLSL program link failed");
        }

        GLES20.glUseProgram(program);
        locPos = GLES20.glGetAttribLocation(program, "aPos");
        locUv = GLES20.glGetAttribLocation(program, "aUv");
        locMainTexMatrix = GLES20.glGetUniformLocation(program, "uMainTexMatrix");
        locAuxTexMatrix = GLES20.glGetUniformLocation(program, "uAuxTexMatrix");
        locHasAux = GLES20.glGetUniformLocation(program, "uHasAux");
        locVideoSize = GLES20.glGetUniformLocation(program, "uVideoSizeF");
        locSurfaceSize = GLES20.glGetUniformLocation(program, "uSurfaceSizeF");
        locMainOes = GLES20.glGetUniformLocation(program, "uMainOes");
        locAuxOes = GLES20.glGetUniformLocation(program, "uAuxOes");

        int[] oesArr = new int[2];
        GLES20.glGenTextures(2, oesArr, 0);
        mainOesTexId = oesArr[0];
        auxOesTexId = oesArr[1];

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, mainOesTexId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glUniform1i(locMainOes, 0);
        mainFilterNearest = false;

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, auxOesTexId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glUniform1i(locAuxOes, 1);

        mainSurfaceTexture = new SurfaceTexture(mainOesTexId);
        mainSurfaceTexture.setDefaultBufferSize(videoW, videoH);
        mainSurfaceTexture.setOnFrameAvailableListener(st -> {
            if (!released.get()) {
                mainFramePending = true;
                drawFrame(true);
            }
        }, glHandler);
        mainInputSurface = new Surface(mainSurfaceTexture);

        auxSurfaceTexture = new SurfaceTexture(auxOesTexId);
        auxSurfaceTexture.setDefaultBufferSize(videoW, videoH);
        auxSurfaceTexture.setOnFrameAvailableListener(st -> {
            if (!released.get()) {
                if (!auxEnabled) {
                    try {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                        auxSurfaceTexture.updateTexImage();
                    } catch (Throwable ignored) {}
                    return;
                }
                auxFramePending = true;
                if (hasMainFrame) {
                    drawFrame(false);
                }
            }
        }, glHandler);
        auxInputSurface = new Surface(auxSurfaceTexture);
        eglReady = true;
    }

    private EGLConfig chooseEglConfig(int renderableBit) {
        int[] cfgAttribs = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RENDERABLE_TYPE, renderableBit,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] numCfg = new int[1];
        if (EGL14.eglChooseConfig(eglDisplay, cfgAttribs, 0, configs, 0, 1, numCfg, 0) && numCfg[0] > 0) {
            return configs[0];
        }
        return null;
    }

    private static int compileShader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        if (s == 0) return 0;
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            LimeLog.warning("TrueColor shader compile err: " + GLES20.glGetShaderInfoLog(s));
            GLES20.glDeleteShader(s);
            return 0;
        }
        return s;
    }

    private static int buildProgram(String vsSrc, String fsSrc) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc);
        if (vs == 0) return 0;
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc);
        if (fs == 0) { GLES20.glDeleteShader(vs); return 0; }
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            LimeLog.warning("TrueColor program link err: " + GLES20.glGetProgramInfoLog(p));
            GLES20.glDeleteProgram(p);
            return 0;
        }
        return p;
    }

    private void drawFrame(boolean countAsMainFrame) {
        if (!eglReady || eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return;

        if (mainFramePending && mainSurfaceTexture != null) {
            mainFramePending = false;
            try {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                mainSurfaceTexture.updateTexImage();
                mainSurfaceTexture.getTransformMatrix(mainTexMatrix);
                hasMainFrame = true;
            } catch (Throwable ignored) {
                return;
            }
        }
        if (auxFramePending && auxSurfaceTexture != null) {
            auxFramePending = false;
            try {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                auxSurfaceTexture.updateTexImage();
                auxSurfaceTexture.getTransformMatrix(auxTexMatrix);
                if (auxEnabled) {
                    hasAuxFrame = true;
                }
            } catch (Throwable ignored) {
                hasAuxFrame = false;
            }
        }
        if (!hasMainFrame) return;

        int[] surfDims = new int[2];
        EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_WIDTH, surfDims, 0);
        EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_HEIGHT, surfDims, 1);
        int surfW = Math.max(1, surfDims[0]);
        int surfH = Math.max(1, surfDims[1]);
        GLES20.glViewport(0, 0, surfW, surfH);

        boolean useAux = auxEnabled && hasAuxFrame && videoW >= 64 && videoH >= 64;
        GLES20.glUseProgram(program);
        GLES20.glUniformMatrix4fv(locMainTexMatrix, 1, false, mainTexMatrix, 0);
        GLES20.glUniformMatrix4fv(locAuxTexMatrix, 1, false, auxTexMatrix, 0);
        GLES20.glUniform1i(locHasAux, useAux ? 1 : 0);
        GLES20.glUniform2f(locVideoSize, (float) videoW, (float) videoH);
        GLES20.glUniform2f(locSurfaceSize, (float) surfW, (float) surfH);

        // Explicitly re-bind BOTH OES texture units every frame so SurfaceTexture.updateTexImage() never clobbers unit state!
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, mainOesTexId);
        if (useAux != mainFilterNearest) {
            int f = useAux ? GLES20.GL_NEAREST : GLES20.GL_LINEAR;
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, f);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, f);
            mainFilterNearest = useAux;
        }
        GLES20.glUniform1i(locMainOes, 0);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, auxOesTexId);
        GLES20.glUniform1i(locAuxOes, 1);

        quadBuffer.position(0);
        GLES20.glEnableVertexAttribArray(locPos);
        GLES20.glVertexAttribPointer(locPos, 2, GLES20.GL_FLOAT, false, 16, quadBuffer);
        quadBuffer.position(2);
        GLES20.glEnableVertexAttribArray(locUv);
        GLES20.glVertexAttribPointer(locUv, 2, GLES20.GL_FLOAT, false, 16, quadBuffer);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        EGL14.eglSwapBuffers(eglDisplay, eglSurface);

        if (countAsMainFrame && onFramePresented != null) onFramePresented.run();
    }

    private void destroyEglLocked() {
        eglReady = false;
        hasMainFrame = false;
        hasAuxFrame = false;
        mainFramePending = false;
        auxFramePending = false;
        try { if (mainInputSurface != null) { mainInputSurface.release(); mainInputSurface = null; } } catch (Throwable ignored) {}
        try { if (mainSurfaceTexture != null) { mainSurfaceTexture.setOnFrameAvailableListener(null); mainSurfaceTexture.release(); mainSurfaceTexture = null; } } catch (Throwable ignored) {}
        try { if (auxInputSurface != null) { auxInputSurface.release(); auxInputSurface = null; } } catch (Throwable ignored) {}
        try { if (auxSurfaceTexture != null) { auxSurfaceTexture.setOnFrameAvailableListener(null); auxSurfaceTexture.release(); auxSurfaceTexture = null; } } catch (Throwable ignored) {}
        try {
            if (program != 0) { GLES20.glDeleteProgram(program); program = 0; }
            if (mainOesTexId != 0 || auxOesTexId != 0) {
                GLES20.glDeleteTextures(2, new int[] { mainOesTexId, auxOesTexId }, 0);
                mainOesTexId = 0;
                auxOesTexId = 0;
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface);
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext);
                EGL14.eglTerminate(eglDisplay);
            }
        } catch (Throwable ignored) {}
        eglDisplay = EGL14.EGL_NO_DISPLAY;
        eglConfig = null;
        eglContext = EGL14.EGL_NO_CONTEXT;
        eglSurface = EGL14.EGL_NO_SURFACE;
        outputSurface = null;
    }

    public void release() {
        if (!released.compareAndSet(false, true)) return;
        synchronized (releaseLock) {
            Handler h = glHandler;
            HandlerThread t = glThread;
            if (h != null && t != null && t.isAlive()) {
                final CountDownLatch done = new CountDownLatch(1);
                boolean posted = h.post(() -> {
                    destroyEglLocked();
                    done.countDown();
                });
                if (posted && Thread.currentThread() != t) {
                    try { done.await(1500, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
                }
                try { t.quitSafely(); } catch (Throwable ignored) {}
            } else {
                destroyEglLocked();
            }
            glHandler = null;
            glThread = null;
        }
    }
}
