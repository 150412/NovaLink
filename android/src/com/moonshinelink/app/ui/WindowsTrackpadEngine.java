package com.moonshinelink.app.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;

/**
 * Full-featured Windows 10/11 Native Precision Touchpad state machine for Android touchscreens.
 *
 * Implements:
 *   - 1-finger cursor movement with Windows EPP-style nonlinear velocity acceleration & sub-pixel accumulation
 *   - 1-finger tap -> Left Click, Double-Tap -> Double-Click (0ms lag), Triple-Tap -> Triple-Click
 *   - Double-Tap & Drag + 320ms Windows Drag Lock continuation (reposition finger mid-drag without dropping)
 *   - Optional lower-right corner tap -> Right Click (exact laptop touchpad corner-click behavior)
 *   - 2-finger tap -> Right Click (independent per-pointer tracking so lifting either finger first works 100%)
 *   - 2-finger smooth 2D scrolling (vertical WHEEL + horizontal HWHEEL) with smart axis locking,
 *     Windows Natural/Classic direction toggle, and 60Hz+ exponential momentum inertia
 *   - 2-finger Pinch-to-Zoom (span vs centroid disambiguation -> atomic PC Ctrl + Wheel +/-120)
 *   - 3-finger swipes (Interactive visual App Switcher / Virtual Desktops / Volume & Media / Off) & taps (Search / Middle Click / Play-Pause / Off)
 *   - 4-finger swipes (Virtual Desktops / Interactive App Switcher / Volume & Media / Off) & taps (Notifications / Quick Settings / Middle Click / Play-Pause / Off)
 *   - Multi-finger arrival & lift-off cooldown (COOLDOWN_UNTIL_UP) to eliminate ghost cursor jumps
 */
public final class WindowsTrackpadEngine {

    // Gesture action codes (bit-exact with C# NativeInputInjector.cs)
    public static final byte GESTURE_PINCH_BEGIN      = 1;
    public static final byte GESTURE_PINCH_DELTA      = 2;
    public static final byte GESTURE_PINCH_END        = 3;
    public static final byte GESTURE_APP_SWITCH_BEGIN = 4;
    public static final byte GESTURE_APP_SWITCH_STEP  = 5;
    public static final byte GESTURE_APP_SWITCH_END   = 6;
    public static final byte GESTURE_APP_SWITCH_CANCEL= 7;
    public static final byte GESTURE_TASK_VIEW        = 10;
    public static final byte GESTURE_SHOW_DESKTOP     = 11;
    public static final byte GESTURE_DESKTOP_NEXT     = 12;
    public static final byte GESTURE_DESKTOP_PREV     = 13;
    public static final byte GESTURE_OPEN_SEARCH      = 14;
    public static final byte GESTURE_NOTIFICATIONS    = 15;
    public static final byte GESTURE_QUICK_SETTINGS   = 16;
    public static final byte GESTURE_VOLUME_UP        = 17;
    public static final byte GESTURE_VOLUME_DOWN      = 18;
    public static final byte GESTURE_MEDIA_PLAY_PAUSE = 19;
    public static final byte GESTURE_MEDIA_NEXT       = 20;
    public static final byte GESTURE_MEDIA_PREV       = 21;
    public static final byte GESTURE_BROWSER_BACK     = 22;
    public static final byte GESTURE_BROWSER_FWD      = 23;

    // Drag gesture modes
    public static final int DRAG_MODE_DOUBLE_TAP = 0; // 双击拖拽 (Windows Precision Touchpad native deferred-Tap-1)
    public static final int DRAG_MODE_LONG_PRESS = 1; // 长按拖拽 (320ms stationary press -> haptic lock, 0ms click lag)
    public static final int DRAG_MODE_OFF        = 2; // 关闭单指手势拖拽

    // Windows 11 Touchpad swipe presets
    public static final int SWIPE_NONE            = 0;
    public static final int SWIPE_SWITCH_APPS     = 1; // Up: TaskView, Down: Desktop, L/R: Switch Apps
    public static final int SWIPE_SWITCH_DESKTOPS = 2; // Up: TaskView, Down: Desktop, L/R: Switch Desktops
    public static final int SWIPE_MEDIA_VOLUME    = 3; // Up/Down: Volume, L/R: Prev/Next Track

    // Windows 11 Touchpad 3/4-finger tap actions
    public static final int TAP_NONE           = 0;
    public static final int TAP_SEARCH         = 1; // Win + S
    public static final int TAP_MIDDLE_CLICK   = 2; // Mouse Middle Button
    public static final int TAP_PLAY_PAUSE     = 3; // Media Play/Pause
    public static final int TAP_NOTIFICATIONS  = 4; // Win + N
    public static final int TAP_QUICK_SETTINGS = 5; // Win + A

    public interface Listener {
        void onMouseMove(short dx, short dy);
        void onMouseButton(boolean down, byte button);
        void onMouseScroll(short dy, short dx);
        void onTrackpadGesture(byte action, short param1, byte param2);
        void onGestureFeedback(String label, boolean strongHaptic);
    }

    public static final class TrackpadConfig {
        public float cursorSpeed = 1.5f;
        public boolean pointerAcceleration = true;
        public boolean singleFingerTap = true;
        public int dragMode = DRAG_MODE_DOUBLE_TAP;
        public boolean dragLock = true;
        public boolean twoFingerRightClick = true;
        public boolean bottomRightClick = false;
        public boolean twoFingerScroll = true;
        public boolean naturalScroll = true; // true = 向下滑动向上滚动 (Win11 default)
        public boolean scrollInertia = true;
        public boolean pinchZoom = true;
        public int threeFingerSwipe = SWIPE_SWITCH_APPS;
        public int threeFingerTap = TAP_SEARCH;
        public int fourFingerSwipe = SWIPE_SWITCH_DESKTOPS;
        public int fourFingerTap = TAP_NOTIFICATIONS;
        public boolean gestureHudEnabled = true;

        public void resetDefaults() {
            cursorSpeed = 1.5f;
            pointerAcceleration = true;
            singleFingerTap = true;
            dragMode = DRAG_MODE_DOUBLE_TAP;
            dragLock = true;
            twoFingerRightClick = true;
            bottomRightClick = false;
            twoFingerScroll = true;
            naturalScroll = true;
            scrollInertia = true;
            pinchZoom = true;
            threeFingerSwipe = SWIPE_SWITCH_APPS;
            threeFingerTap = TAP_SEARCH;
            fourFingerSwipe = SWIPE_SWITCH_DESKTOPS;
            fourFingerTap = TAP_NOTIFICATIONS;
            gestureHudEnabled = true;
        }

        public static TrackpadConfig load(SharedPreferences sp) {
            TrackpadConfig c = new TrackpadConfig();
            if (sp == null) return c;
            c.cursorSpeed = Math.max(0.5f, Math.min(3.5f, sp.getFloat("tp_cursor_speed", 1.5f)));
            c.pointerAcceleration = sp.getBoolean("tp_pointer_accel", true);
            c.singleFingerTap = sp.getBoolean("tp_single_tap", true);
            if (sp.contains("tp_drag_mode")) {
                int dm = sp.getInt("tp_drag_mode", DRAG_MODE_DOUBLE_TAP);
                c.dragMode = (dm >= 0 && dm <= 2) ? dm : DRAG_MODE_DOUBLE_TAP;
            } else {
                c.dragMode = sp.getBoolean("tp_double_tap_drag", true) ? DRAG_MODE_DOUBLE_TAP : DRAG_MODE_OFF;
            }
            c.dragLock = sp.getBoolean("tp_drag_lock", true);
            c.twoFingerRightClick = sp.getBoolean("tp_two_right_click", true);
            c.bottomRightClick = sp.getBoolean("tp_bottom_right_click", false);
            c.twoFingerScroll = sp.getBoolean("tp_two_scroll", true);
            c.naturalScroll = sp.getBoolean("tp_natural_scroll", true);
            c.scrollInertia = sp.getBoolean("tp_scroll_inertia", true);
            c.pinchZoom = sp.getBoolean("tp_pinch_zoom", true);
            c.threeFingerSwipe = sp.getInt("tp_3f_swipe", SWIPE_SWITCH_APPS);
            c.threeFingerTap = sp.getInt("tp_3f_tap", TAP_SEARCH);
            c.fourFingerSwipe = sp.getInt("tp_4f_swipe", SWIPE_SWITCH_DESKTOPS);
            c.fourFingerTap = sp.getInt("tp_4f_tap", TAP_NOTIFICATIONS);
            c.gestureHudEnabled = sp.getBoolean("tp_gesture_hud", true);
            return c;
        }

        public void save(SharedPreferences sp) {
            if (sp == null) return;
            sp.edit()
                    .putFloat("tp_cursor_speed", cursorSpeed)
                    .putBoolean("tp_pointer_accel", pointerAcceleration)
                    .putBoolean("tp_single_tap", singleFingerTap)
                    .putInt("tp_drag_mode", dragMode)
                    .putBoolean("tp_double_tap_drag", dragMode == DRAG_MODE_DOUBLE_TAP)
                    .putBoolean("tp_drag_lock", dragLock)
                    .putBoolean("tp_two_right_click", twoFingerRightClick)
                    .putBoolean("tp_bottom_right_click", bottomRightClick)
                    .putBoolean("tp_two_scroll", twoFingerScroll)
                    .putBoolean("tp_natural_scroll", naturalScroll)
                    .putBoolean("tp_scroll_inertia", scrollInertia)
                    .putBoolean("tp_pinch_zoom", pinchZoom)
                    .putInt("tp_3f_swipe", threeFingerSwipe)
                    .putInt("tp_3f_tap", threeFingerTap)
                    .putInt("tp_4f_swipe", fourFingerSwipe)
                    .putInt("tp_4f_tap", fourFingerTap)
                    .putBoolean("tp_gesture_hud", gestureHudEnabled)
                    .apply();
        }

        public static String dragModeLabel(int mode) {
            switch (mode) {
                case DRAG_MODE_LONG_PRESS: return "长按拖拽";
                case DRAG_MODE_OFF: return "关闭";
                default: return "双击拖拽";
            }
        }

        public static String dragModeDesc(int mode) {
            switch (mode) {
                case DRAG_MODE_LONG_PRESS:
                    return "单指原地按住约 0.32 秒震动后即可拖动窗口或框选，单击零延迟";
                case DRAG_MODE_OFF:
                    return "关闭单指手势拖拽，仅保留点击与双指/三指/四指手势";
                default:
                    return "轻触两下且第二下不松手即可拖动窗口或框选（不会误触发双击打开）";
            }
        }

        public static String swipePresetLabel(int preset) {
            switch (preset) {
                case SWIPE_SWITCH_APPS: return "切换应用并显示桌面";
                case SWIPE_SWITCH_DESKTOPS: return "切换桌面并显示桌面";
                case SWIPE_MEDIA_VOLUME: return "更改音频和音量";
                default: return "无";
            }
        }

        public static String tapActionLabel(int action) {
            switch (action) {
                case TAP_SEARCH: return "打开搜索 (Win+S)";
                case TAP_MIDDLE_CLICK: return "鼠标中键";
                case TAP_PLAY_PAUSE: return "播放 / 暂停";
                case TAP_NOTIFICATIONS: return "通知中心 (Win+N)";
                case TAP_QUICK_SETTINGS: return "快速设置 (Win+A)";
                default: return "无";
            }
        }
    }

    private enum State {
        IDLE,
        UNDECIDED,
        CURSOR_MOVE,
        TWO_SCROLL,
        TWO_PINCH,
        THREE_PENDING,
        THREE_SWIPE_H,
        THREE_SWIPE_V_CONT,
        THREE_SWIPE_LATCHED,
        FOUR_PENDING,
        FOUR_SWIPE_H,
        FOUR_SWIPE_V_CONT,
        FOUR_SWIPE_LATCHED,
        COOLDOWN_UNTIL_UP
    }

    private static final int MAX_PTRS = 8;

    private final float density;
    private final Handler handler;
    private final TrackpadConfig config;
    private final Listener listener;

    private State state = State.IDLE;

    // Zero-allocation per-pointer tracking
    private final int[] ptrId = new int[MAX_PTRS];
    private final float[] ptrDownX = new float[MAX_PTRS];
    private final float[] ptrDownY = new float[MAX_PTRS];
    private final float[] ptrLastX = new float[MAX_PTRS];
    private final float[] ptrLastY = new float[MAX_PTRS];
    private int ptrCount = 0;

    private int primaryPointerId = MotionEvent.INVALID_POINTER_ID;
    private float primaryDownX = 0f, primaryDownY = 0f;
    private long downTimeMs = 0L;
    private int maxFingers = 0;
    private float maxDisp = 0f;

    // Sub-pixel cursor remainder & time-normalized velocity smoothing
    private float remX = 0f, remY = 0f;
    private long lastMoveEventTimeMs = 0L;
    private float smoothVelDpMs = 0f;

    // Click / Double-tap / Triple-tap / Long-Press / Drag Lock state
    private long lastSingleTapUpMs = 0L;
    private float lastSingleTapX = 0f, lastSingleTapY = 0f;
    private long lastDoubleClickUpMs = 0L;
    private boolean deferredTap1Pending = false;
    private long deferredTap1TimeMs = 0L;
    private float deferredTap1X = 0f, deferredTap1Y = 0f;
    private Runnable deferredTap1Runnable = null;
    private Runnable pendingSecondClickRunnable = null;
    private Runnable longPressDragRunnable = null;
    private boolean dragActive = false;
    private boolean dragMoved = false;
    private boolean dragFromDeferredTap1 = false;
    private boolean dragFromLongPress = false;
    private float longPressLockX = 0f, longPressLockY = 0f;
    private boolean dragContinuation = false;
    private boolean dragContinuationMoved = false;
    private boolean dragLockPending = false;
    private byte pendingTapUpBtn = 0;
    private Runnable pendingTapUpRunnable = null;
    private Runnable dragLockReleaseRunnable = null;

    // Two-finger scroll & pinch state
    private float twoStartAvgX = 0f, twoStartAvgY = 0f, twoStartSpan = 0f;
    private float scrollLastX = 0f, scrollLastY = 0f;
    private float scrollTotalAbsX = 0f, scrollTotalAbsY = 0f;
    private int scrollAxisLock = 0; // 0=none, 1=vertical, 2=horizontal, 3=free 2D
    private float scrollRemX = 0f, scrollRemY = 0f;
    private float velWheelX = 0f, velWheelY = 0f;
    private long lastScrollMoveMs = 0L;
    private boolean inertiaRunning = false;

    private float lastPinchSpan = 0f;
    private float pinchAccumDp = 0f;
    private boolean pinchSessionOpen = false;

    // Three/Four-finger swipe state
    private float multiStartX = 0f, multiStartY = 0f;
    private float swipeAnchorX = 0f, swipeAnchorY = 0f;
    private int activeSwipePreset = SWIPE_NONE;
    private boolean appSwitchSessionOpen = false;

    private final Runnable inertiaRunnable = new Runnable() {
        @Override
        public void run() {
            if (!inertiaRunning) return;
            velWheelX *= 0.89f;
            velWheelY *= 0.89f;
            if (Math.abs(velWheelX) < 2.2f) velWheelX = 0f;
            if (Math.abs(velWheelY) < 2.2f) velWheelY = 0f;
            if (velWheelX == 0f && velWheelY == 0f) {
                inertiaRunning = false;
                return;
            }
            scrollRemX += velWheelX;
            scrollRemY += velWheelY;
            int iy = Math.round(scrollRemY);
            int ix = Math.round(scrollRemX);
            if (Math.abs(iy) >= 6 || Math.abs(ix) >= 6) {
                scrollRemY -= iy;
                scrollRemX -= ix;
                listener.onMouseScroll(clampShort(iy), clampShort(ix));
            }
            handler.postDelayed(this, 16);
        }
    };

    public WindowsTrackpadEngine(Context context, Handler handler, TrackpadConfig config, Listener listener) {
        this.density = Math.max(1f, context.getResources().getDisplayMetrics().density);
        this.handler = handler != null ? handler : new Handler(Looper.getMainLooper());
        this.config = config;
        this.listener = listener;
    }

    public TrackpadConfig getConfig() {
        return config;
    }

    public boolean onTouchEvent(MotionEvent ev, int viewW, int viewH) {
        int action = ev.getActionMasked();
        long now = System.currentTimeMillis();

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                stopInertia();
                cancelLongPressTimer();
                flushPendingSecondClick();
                clearPointers();
                int pid = ev.getPointerId(0);
                float x = ev.getX(0);
                float y = ev.getY(0);
                addOrUpdatePointerDown(pid, x, y);
                primaryPointerId = pid;
                primaryDownX = x;
                primaryDownY = y;
                downTimeMs = now;
                maxFingers = 1;
                maxDisp = 0f;
                remX = 0f;
                remY = 0f;
                lastMoveEventTimeMs = ev.getEventTime();
                smoothVelDpMs = 0f;

                if (dragLockPending) {
                    cancelDragLockTimer();
                    dragActive = true;
                    dragContinuation = true;
                    dragContinuationMoved = false;
                    dragFromDeferredTap1 = false;
                    dragFromLongPress = false;
                } else if (config.dragMode == DRAG_MODE_DOUBLE_TAP) {
                    if (deferredTap1Pending) {
                        cancelDeferredTap1NoFire();
                        if ((now - deferredTap1TimeMs) < 360
                                && Math.hypot(x - deferredTap1X, y - deferredTap1Y) < dp(68)) {
                            // Genuine Windows PTP Double-Tap-and-Drag: send ONLY ONE LEFT DOWN (zero premature WM_LBUTTONDBLCLK!)
                            flushPendingTapUp();
                            listener.onMouseButton(true, (byte) 0x01);
                            dragActive = true;
                            dragMoved = false;
                            dragFromDeferredTap1 = true;
                            dragFromLongPress = false;
                            dragContinuation = false;
                            dragContinuationMoved = false;
                        } else {
                            // User tapped once then immediately touched far away -> flush Tap 1 click before moving
                            fireClick((byte) 0x01, 35);
                        }
                    } else if ((now - lastSingleTapUpMs) < 380
                            && (now - lastDoubleClickUpMs) > 320
                            && Math.hypot(x - lastSingleTapX, y - lastSingleTapY) < dp(68)) {
                        // Fallback for slightly slower double-tap-drag (235ms-380ms)
                        flushPendingTapUp();
                        listener.onMouseButton(true, (byte) 0x01);
                        dragActive = true;
                        dragMoved = false;
                        dragFromDeferredTap1 = false;
                        dragFromLongPress = false;
                        dragContinuation = false;
                        dragContinuationMoved = false;
                    }
                } else if (config.dragMode == DRAG_MODE_LONG_PRESS) {
                    startLongPressTimer();
                }
                state = State.UNDECIDED;
                return true;
            }

            case MotionEvent.ACTION_POINTER_DOWN: {
                cancelLongPressTimer();
                if (deferredTap1Pending) {
                    flushDeferredTap1Now();
                }
                int idx = ev.getActionIndex();
                int pid = ev.getPointerId(idx);
                addOrUpdatePointerDown(pid, ev.getX(idx), ev.getY(idx));
                int count = ev.getPointerCount();
                if (count > maxFingers) maxFingers = count;

                boolean canUpgrade = (state == State.UNDECIDED)
                        || (state == State.CURSOR_MOVE && (now - downTimeMs) < 125 && maxDisp < dp(14))
                        || (state == State.TWO_SCROLL && count >= 3 && (now - downTimeMs) < 160)
                        || (state == State.TWO_PINCH && count >= 3)
                        || (state == State.THREE_PENDING && count >= 4);

                if (canUpgrade) {
                    if (dragActive) {
                        releaseDragNow();
                    }
                    if (count == 2) {
                        twoStartAvgX = (ev.getX(0) + ev.getX(1)) * 0.5f;
                        twoStartAvgY = (ev.getY(0) + ev.getY(1)) * 0.5f;
                        twoStartSpan = (float) Math.hypot(ev.getX(1) - ev.getX(0), ev.getY(1) - ev.getY(0));
                        scrollAxisLock = 0;
                        scrollTotalAbsX = 0f;
                        scrollTotalAbsY = 0f;
                        scrollRemX = 0f;
                        scrollRemY = 0f;
                        pinchAccumDp = 0f;
                        state = State.UNDECIDED;
                    } else if (count == 3) {
                        endPinchIfOpen();
                        computeCentroid(ev, 3);
                        multiStartX = centroidX;
                        multiStartY = centroidY;
                        state = State.THREE_PENDING;
                    } else if (count >= 4) {
                        endPinchIfOpen();
                        cancelAppSwitchIfOpen();
                        computeCentroid(ev, 4);
                        multiStartX = centroidX;
                        multiStartY = centroidY;
                        state = State.FOUR_PENDING;
                    }
                }
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                updateAllPointersMove(ev);
                if (!dragActive && maxDisp > dp(8)) {
                    cancelLongPressTimer();
                }

                if (state == State.COOLDOWN_UNTIL_UP
                        || state == State.THREE_SWIPE_LATCHED
                        || state == State.FOUR_SWIPE_LATCHED) {
                    return true;
                }

                int count = ev.getPointerCount();

                if (state == State.UNDECIDED) {
                    if (count == 1 && maxFingers == 1) {
                        if (dragActive && !dragContinuation && !dragFromLongPress) {
                            // Tap 2 of Double-Tap-and-Drag: hold cursor steady for 8dp so quick double-clicks never slip,
                            // then immediately start smooth drag!
                            if (maxDisp > dp(8)) {
                                dragMoved = true;
                                dragContinuationMoved = true;
                                state = State.CURSOR_MOVE;
                                notifyFeedback("双击拖拽中", false);
                                int pIdx = ev.findPointerIndex(primaryPointerId);
                                if (pIdx >= 0) {
                                    lastMoveEventTimeMs = ev.getEventTime();
                                    smoothVelDpMs = 0f;
                                    emitAcceleratedCursorDelta(ev.getX(pIdx) - primaryDownX, ev.getY(pIdx) - primaryDownY, ev.getEventTime());
                                }
                            }
                        } else if (dragActive && dragContinuation) {
                            if (maxDisp > dp(5)) dragContinuationMoved = true;
                            if (maxDisp > dp(3)) {
                                state = State.CURSOR_MOVE;
                                int pIdx = ev.findPointerIndex(primaryPointerId);
                                if (pIdx >= 0) {
                                    lastMoveEventTimeMs = ev.getEventTime();
                                    smoothVelDpMs = 0f;
                                    emitAcceleratedCursorDelta(ev.getX(pIdx) - primaryDownX, ev.getY(pIdx) - primaryDownY, ev.getEventTime());
                                }
                            }
                        } else {
                            float moveSlop = (config.dragMode == DRAG_MODE_LONG_PRESS) ? dp(3.5f) : dp(2.2f);
                            if (maxDisp > moveSlop) {
                                if (maxDisp > dp(6)) cancelLongPressTimer();
                                state = State.CURSOR_MOVE;
                                int pIdx = ev.findPointerIndex(primaryPointerId);
                                if (pIdx >= 0) {
                                    lastMoveEventTimeMs = ev.getEventTime();
                                    smoothVelDpMs = 0f;
                                    // Emit smooth incremental delta (zero deadzone jump!)
                                    float currX = ev.getX(pIdx);
                                    float currY = ev.getY(pIdx);
                                    float prevX = getPrevLastX(primaryPointerId, currX);
                                    float prevY = getPrevLastY(primaryPointerId, currY);
                                    accumulateCursorSample(currX - prevX, currY - prevY, ev.getEventTime());
                                    flushCoalescedCursorMove();
                                }
                            }
                        }
                    } else if (count == 2 && maxFingers == 2) {
                        float avgX = (ev.getX(0) + ev.getX(1)) * 0.5f;
                        float avgY = (ev.getY(0) + ev.getY(1)) * 0.5f;
                        float span = (float) Math.hypot(ev.getX(1) - ev.getX(0), ev.getY(1) - ev.getY(0));
                        float moveDist = (float) Math.hypot(avgX - twoStartAvgX, avgY - twoStartAvgY);
                        float spanDelta = Math.abs(span - twoStartSpan);

                        if (config.pinchZoom && spanDelta > dp(16) && spanDelta > moveDist * 1.15f) {
                            state = State.TWO_PINCH;
                            lastPinchSpan = span;
                            pinchAccumDp = 0f;
                            pinchSessionOpen = true;
                            listener.onTrackpadGesture(GESTURE_PINCH_BEGIN, (short) 0, (byte) 0);
                            notifyFeedback("双指缩放", false);
                        } else if (config.twoFingerScroll && moveDist > dp(10)) {
                            state = State.TWO_SCROLL;
                            scrollLastX = avgX;
                            scrollLastY = avgY;
                            lastScrollMoveMs = now;
                            velWheelX = 0f;
                            velWheelY = 0f;
                        }
                    }
                    return true;
                }

                if (state == State.CURSOR_MOVE) {
                    int pIdx = ev.findPointerIndex(primaryPointerId);
                    if (pIdx < 0 && count > 0) {
                        pIdx = 0;
                        primaryPointerId = ev.getPointerId(0);
                        setPointerLast(primaryPointerId, ev.getX(0), ev.getY(0));
                    }
                    if (pIdx >= 0) {
                        float prevX = getPrevLastX(primaryPointerId, ev.getX(pIdx));
                        float prevY = getPrevLastY(primaryPointerId, ev.getY(pIdx));
                        int hCount = ev.getHistorySize();
                        for (int h = 0; h < hCount; h++) {
                            float hx = ev.getHistoricalX(pIdx, h);
                            float hy = ev.getHistoricalY(pIdx, h);
                            accumulateCursorSample(hx - prevX, hy - prevY, ev.getHistoricalEventTime(h));
                            prevX = hx;
                            prevY = hy;
                        }
                        float currX = ev.getX(pIdx);
                        float currY = ev.getY(pIdx);
                        accumulateCursorSample(currX - prevX, currY - prevY, ev.getEventTime());
                        flushCoalescedCursorMove();
                        if (dragFromLongPress && !dragContinuationMoved
                                && Math.hypot(currX - longPressLockX, currY - longPressLockY) > dp(6)) {
                            dragContinuationMoved = true;
                        } else if (dragContinuation && !dragContinuationMoved && maxDisp > dp(5)) {
                            dragContinuationMoved = true;
                        } else if (dragActive && !dragMoved && maxDisp > dp(8)) {
                            dragMoved = true;
                            dragContinuationMoved = true;
                            notifyFeedback("双击拖拽中", false);
                        }
                    }
                    return true;
                }

                if (state == State.TWO_SCROLL && count >= 2) {
                    float avgX = (ev.getX(0) + ev.getX(1)) * 0.5f;
                    float avgY = (ev.getY(0) + ev.getY(1)) * 0.5f;
                    float dx = avgX - scrollLastX;
                    float dy = avgY - scrollLastY;
                    scrollLastX = avgX;
                    scrollLastY = avgY;

                    scrollTotalAbsX += Math.abs(dx);
                    scrollTotalAbsY += Math.abs(dy);
                    if (scrollAxisLock == 0 && (scrollTotalAbsX + scrollTotalAbsY) > dp(14)) {
                        if (scrollTotalAbsY > scrollTotalAbsX * 2.2f) scrollAxisLock = 1;
                        else if (scrollTotalAbsX > scrollTotalAbsY * 2.2f) scrollAxisLock = 2;
                        else scrollAxisLock = 3;
                    } else if (scrollAxisLock == 1 && Math.abs(dx) > dp(36)) {
                        scrollAxisLock = 3;
                    } else if (scrollAxisLock == 2 && Math.abs(dy) > dp(36)) {
                        scrollAxisLock = 3;
                    }

                    float effDx = (scrollAxisLock == 1) ? 0f : dx;
                    float effDy = (scrollAxisLock == 2) ? 0f : dy;

                    float signY = config.naturalScroll ? 1f : -1f;
                    float signX = config.naturalScroll ? -1f : 1f;
                    float wheelPerPx = 5.2f / density;
                    float wY = effDy * wheelPerPx * signY;
                    float wX = effDx * wheelPerPx * signX;

                    scrollRemY += wY;
                    scrollRemX += wX;

                    long dtMs = Math.max(4L, Math.min(50L, now - lastScrollMoveMs));
                    lastScrollMoveMs = now;
                    float normFactor = 16f / (float) dtMs;
                    velWheelY = velWheelY * 0.55f + (wY * normFactor) * 0.45f;
                    velWheelX = velWheelX * 0.55f + (wX * normFactor) * 0.45f;

                    if (Math.abs(scrollRemY) >= 12f || Math.abs(scrollRemX) >= 12f) {
                        int iy = Math.round(scrollRemY);
                        int ix = Math.round(scrollRemX);
                        scrollRemY -= iy;
                        scrollRemX -= ix;
                        listener.onMouseScroll(clampShort(iy), clampShort(ix));
                    }
                    return true;
                }

                if (state == State.TWO_PINCH && count >= 2) {
                    float span = (float) Math.hypot(ev.getX(1) - ev.getX(0), ev.getY(1) - ev.getY(0));
                    float dSpanDp = (span - lastPinchSpan) / density;
                    lastPinchSpan = span;
                    pinchAccumDp += dSpanDp;
                    final float stepDp = 22f;
                    while (pinchAccumDp >= stepDp) {
                        pinchAccumDp -= stepDp;
                        listener.onTrackpadGesture(GESTURE_PINCH_DELTA, (short) 120, (byte) 0);
                        notifyFeedback("放大", false);
                    }
                    while (pinchAccumDp <= -stepDp) {
                        pinchAccumDp += stepDp;
                        listener.onTrackpadGesture(GESTURE_PINCH_DELTA, (short) -120, (byte) 0);
                        notifyFeedback("缩小", false);
                    }
                    return true;
                }

                if (state == State.THREE_PENDING && count >= 3) {
                    handleMultiPendingMove(ev, 3, config.threeFingerSwipe);
                    return true;
                }
                if (state == State.FOUR_PENDING && count >= 4) {
                    handleMultiPendingMove(ev, 4, config.fourFingerSwipe);
                    return true;
                }
                if (state == State.THREE_SWIPE_H && count >= 3) {
                    handleMultiHorizontalStep(ev, 3);
                    return true;
                }
                if (state == State.FOUR_SWIPE_H && count >= 4) {
                    handleMultiHorizontalStep(ev, 4);
                    return true;
                }
                if (state == State.THREE_SWIPE_V_CONT && count >= 3) {
                    handleMultiVerticalVolumeStep(ev, 3);
                    return true;
                }
                if (state == State.FOUR_SWIPE_V_CONT && count >= 4) {
                    handleMultiVerticalVolumeStep(ev, 4);
                    return true;
                }
                return true;
            }

            case MotionEvent.ACTION_POINTER_UP: {
                int upIdx = ev.getActionIndex();
                int upId = ev.getPointerId(upIdx);
                removePointer(upId);
                int remaining = ev.getPointerCount() - 1;

                if (state == State.CURSOR_MOVE && upId == primaryPointerId && remaining >= 1) {
                    int newIdx = (upIdx == 0) ? 1 : 0;
                    primaryPointerId = ev.getPointerId(newIdx);
                    setPointerLast(primaryPointerId, ev.getX(newIdx), ev.getY(newIdx));
                    return true;
                }

                if (state == State.TWO_SCROLL && remaining < 2) {
                    if (config.scrollInertia && (now - lastScrollMoveMs) < 90
                            && Math.hypot(velWheelX, velWheelY) > 6f) {
                        inertiaRunning = true;
                        handler.postDelayed(inertiaRunnable, 16);
                    }
                    state = State.COOLDOWN_UNTIL_UP;
                } else if (state == State.TWO_PINCH && remaining < 2) {
                    endPinchIfOpen();
                    state = State.COOLDOWN_UNTIL_UP;
                } else if (state == State.THREE_SWIPE_H && remaining < 3) {
                    endAppSwitchIfOpen();
                    state = State.COOLDOWN_UNTIL_UP;
                } else if (state == State.FOUR_SWIPE_H && remaining < 4) {
                    endAppSwitchIfOpen();
                    state = State.COOLDOWN_UNTIL_UP;
                } else if (state == State.THREE_SWIPE_V_CONT || state == State.FOUR_SWIPE_V_CONT
                        || state == State.THREE_SWIPE_LATCHED || state == State.FOUR_SWIPE_LATCHED) {
                    state = State.COOLDOWN_UNTIL_UP;
                }
                // Note: If state is UNDECIDED (maxFingers==2), THREE_PENDING, or FOUR_PENDING,
                // keep waiting for ACTION_UP so multi-finger taps fire cleanly without cursor jitter!
                return true;
            }

            case MotionEvent.ACTION_UP: {
                cancelLongPressTimer();
                endPinchIfOpen();
                endAppSwitchIfOpen();

                if (dragActive) {
                    if (dragContinuation && !dragContinuationMoved && (now - downTimeMs) < 210) {
                        releaseDragNow();
                    } else if (dragFromLongPress) {
                        if (config.dragLock && dragContinuationMoved) {
                            startDragLockTimer();
                            notifyFeedback("拖拽锁定", false);
                        } else {
                            releaseDragNow();
                        }
                    } else if (!dragMoved) {
                        boolean wasDeferred = dragFromDeferredTap1;
                        long holdDt = now - downTimeMs;
                        releaseDragNow();
                        if (wasDeferred && holdDt < 250) {
                            // Genuine Double-Click: Tap 2 down/up completed Click 1, now fire Click 2!
                            lastDoubleClickUpMs = now;
                            scheduleSecondClickForDoubleClick();
                        } else if (holdDt < 250) {
                            lastSingleTapUpMs = now;
                            lastSingleTapX = primaryDownX;
                            lastSingleTapY = primaryDownY;
                        }
                    } else if (config.dragLock) {
                        startDragLockTimer();
                        notifyFeedback("拖拽锁定", false);
                    } else {
                        releaseDragNow();
                    }
                } else if (state == State.UNDECIDED || state == State.THREE_PENDING || state == State.FOUR_PENDING
                        || (state == State.CURSOR_MOVE && maxFingers == 1 && (now - downTimeMs) < 160 && maxDisp < dp(11))) {
                    long dt = now - downTimeMs;
                    if (maxFingers == 1 && dt < 260 && maxDisp < dp(12)) {
                        if (config.bottomRightClick && viewW > 0 && viewH > 0
                                && primaryDownX >= viewW * 0.78f && primaryDownY >= viewH * 0.76f) {
                            fireClick((byte) 0x03, 45);
                            notifyFeedback("右下角右键", false);
                        } else if (config.singleFingerTap) {
                            if (config.dragMode == DRAG_MODE_DOUBLE_TAP && (now - lastDoubleClickUpMs) > 320) {
                                // Defer Tap 1 by 235ms so Tap 2 can start a pure Drag without triggering WM_LBUTTONDBLCLK
                                scheduleDeferredTap1(now, primaryDownX, primaryDownY);
                            } else {
                                fireClick((byte) 0x01, 42);
                                lastSingleTapUpMs = now;
                                lastSingleTapX = primaryDownX;
                                lastSingleTapY = primaryDownY;
                            }
                        }
                    } else if (maxFingers == 2 && dt < 280 && maxDisp < dp(18)) {
                        if (config.twoFingerRightClick) {
                            fireClick((byte) 0x03, 45);
                            notifyFeedback("右键", false);
                        }
                    } else if (maxFingers == 3 && dt < 300 && maxDisp < dp(22)) {
                        dispatchMultiTap(config.threeFingerTap);
                    } else if (maxFingers >= 4 && dt < 320 && maxDisp < dp(26)) {
                        dispatchMultiTap(config.fourFingerTap);
                    }
                }

                state = State.IDLE;
                clearPointers();
                primaryPointerId = MotionEvent.INVALID_POINTER_ID;
                return true;
            }

            case MotionEvent.ACTION_CANCEL: {
                reset(true);
                return true;
            }
        }
        return true;
    }

    public void reset(boolean sendReleases) {
        stopInertia();
        cancelLongPressTimer();
        cancelDeferredTap1NoFire();
        cancelPendingSecondClickNoFire();
        cancelDragLockTimer();
        if (sendReleases) {
            flushPendingTapUp();
            if (dragActive) releaseDragNow();
            endPinchIfOpen();
            cancelAppSwitchIfOpen();
        } else {
            cancelPendingTapUpNoFlush();
            dragActive = false;
            dragMoved = false;
            dragFromDeferredTap1 = false;
            dragFromLongPress = false;
            dragContinuation = false;
            dragContinuationMoved = false;
            pinchSessionOpen = false;
            appSwitchSessionOpen = false;
        }
        state = State.IDLE;
        clearPointers();
        primaryPointerId = MotionEvent.INVALID_POINTER_ID;
        lastMoveEventTimeMs = 0L;
        smoothVelDpMs = 0f;
    }

    private void emitAcceleratedCursorDelta(float dxRaw, float dyRaw, long eventTimeMs) {
        accumulateCursorSample(dxRaw, dyRaw, eventTimeMs);
        flushCoalescedCursorMove();
    }

    private void accumulateCursorSample(float dxRaw, float dyRaw, long eventTimeMs) {
        if (dxRaw == 0f && dyRaw == 0f) return;
        long dtMs = (lastMoveEventTimeMs > 0L)
                ? Math.max(2L, Math.min(32L, eventTimeMs - lastMoveEventTimeMs))
                : 8L;
        lastMoveEventTimeMs = eventTimeMs;

        float distDp = (float) Math.hypot(dxRaw, dyRaw) / density;
        float instVel = distDp / (float) dtMs; // physical finger speed in dp/ms

        // Asymmetric velocity filter: smooth ramp-up (zero jitter spikes), instant brake (zero target overshoot!)
        if (instVel >= smoothVelDpMs) {
            smoothVelDpMs = smoothVelDpMs * 0.55f + instVel * 0.45f;
        } else {
            smoothVelDpMs = Math.min(smoothVelDpMs * 0.15f + instVel * 0.85f, instVel * 1.10f);
        }

        float accel;
        if (!config.pointerAcceleration) {
            accel = 1.0f;
        } else if (smoothVelDpMs <= 0.16f) {
            accel = 0.62f; // sniper micro-aim precision on small UI targets
        } else if (smoothVelDpMs <= 0.85f) {
            accel = 0.62f + ((smoothVelDpMs - 0.16f) / 0.69f) * (1.12f - 0.62f);
        } else {
            // Soft sublinear cap at 1.75x: effortless cross-screen sweep without floaty drift
            accel = 1.12f + Math.min(0.63f, (float) Math.sqrt((smoothVelDpMs - 0.85f) * 0.40f) * 0.63f);
        }

        float densityScale = Math.max(0.65f, Math.min(1.45f, 2.50f / density));
        float gain = config.cursorSpeed * densityScale * accel;
        remX += dxRaw * gain;
        remY += dyRaw * gain;
    }

    private void flushCoalescedCursorMove() {
        int ix = Math.round(remX);
        int iy = Math.round(remY);
        if (ix != 0 || iy != 0) {
            remX -= ix;
            remY -= iy;
            listener.onMouseMove(clampShort(ix), clampShort(iy));
        }
    }

    private void handleMultiPendingMove(MotionEvent ev, int fingers, int preset) {
        computeCentroid(ev, fingers);
        float dx = centroidX - multiStartX;
        float dy = centroidY - multiStartY;
        if (Math.hypot(dx, dy) < dp(26)) return;

        activeSwipePreset = preset;
        if (preset == SWIPE_NONE) {
            state = (fingers == 3) ? State.THREE_SWIPE_LATCHED : State.FOUR_SWIPE_LATCHED;
            return;
        }

        if (Math.abs(dy) >= Math.abs(dx) * 1.15f) {
            if (preset == SWIPE_MEDIA_VOLUME) {
                state = (fingers == 3) ? State.THREE_SWIPE_V_CONT : State.FOUR_SWIPE_V_CONT;
                swipeAnchorY = centroidY;
                if (dy < 0) {
                    listener.onTrackpadGesture(GESTURE_VOLUME_UP, (short) 0, (byte) 0);
                    notifyFeedback("音量 +", false);
                } else {
                    listener.onTrackpadGesture(GESTURE_VOLUME_DOWN, (short) 0, (byte) 0);
                    notifyFeedback("音量 -", false);
                }
            } else {
                state = (fingers == 3) ? State.THREE_SWIPE_LATCHED : State.FOUR_SWIPE_LATCHED;
                if (dy < 0) {
                    listener.onTrackpadGesture(GESTURE_TASK_VIEW, (short) 0, (byte) 0);
                    notifyFeedback("任务视图", true);
                } else {
                    listener.onTrackpadGesture(GESTURE_SHOW_DESKTOP, (short) 0, (byte) 0);
                    notifyFeedback("显示桌面", true);
                }
            }
        } else {
            if (preset == SWIPE_SWITCH_APPS) {
                state = (fingers == 3) ? State.THREE_SWIPE_H : State.FOUR_SWIPE_H;
                swipeAnchorX = centroidX;
                appSwitchSessionOpen = true;
                listener.onTrackpadGesture(GESTURE_APP_SWITCH_BEGIN, (short) (dx > 0 ? 1 : -1), (byte) 0);
                notifyFeedback("切换窗口", true);
            } else if (preset == SWIPE_SWITCH_DESKTOPS) {
                state = (fingers == 3) ? State.THREE_SWIPE_H : State.FOUR_SWIPE_H;
                swipeAnchorX = centroidX;
                if (dx < 0) {
                    listener.onTrackpadGesture(GESTURE_DESKTOP_NEXT, (short) 0, (byte) 0);
                    notifyFeedback("下一虚拟桌面", true);
                } else {
                    listener.onTrackpadGesture(GESTURE_DESKTOP_PREV, (short) 0, (byte) 0);
                    notifyFeedback("上一虚拟桌面", true);
                }
            } else if (preset == SWIPE_MEDIA_VOLUME) {
                state = (fingers == 3) ? State.THREE_SWIPE_LATCHED : State.FOUR_SWIPE_LATCHED;
                if (dx > 0) {
                    listener.onTrackpadGesture(GESTURE_MEDIA_NEXT, (short) 0, (byte) 0);
                    notifyFeedback("下一曲", true);
                } else {
                    listener.onTrackpadGesture(GESTURE_MEDIA_PREV, (short) 0, (byte) 0);
                    notifyFeedback("上一曲", true);
                }
            }
        }
    }

    private void handleMultiHorizontalStep(MotionEvent ev, int fingers) {
        computeCentroid(ev, fingers);
        float dx = centroidX - swipeAnchorX;
        if (activeSwipePreset == SWIPE_SWITCH_APPS) {
            float step = dp(42);
            if (dx >= step) {
                swipeAnchorX += step;
                listener.onTrackpadGesture(GESTURE_APP_SWITCH_STEP, (short) 1, (byte) 0);
                notifyFeedback("切换窗口 →", false);
            } else if (dx <= -step) {
                swipeAnchorX -= step;
                listener.onTrackpadGesture(GESTURE_APP_SWITCH_STEP, (short) -1, (byte) 0);
                notifyFeedback("← 切换窗口", false);
            }
        } else if (activeSwipePreset == SWIPE_SWITCH_DESKTOPS) {
            float step = dp(58);
            if (dx <= -step) {
                swipeAnchorX -= step;
                listener.onTrackpadGesture(GESTURE_DESKTOP_NEXT, (short) 0, (byte) 0);
                notifyFeedback("下一虚拟桌面", true);
            } else if (dx >= step) {
                swipeAnchorX += step;
                listener.onTrackpadGesture(GESTURE_DESKTOP_PREV, (short) 0, (byte) 0);
                notifyFeedback("上一虚拟桌面", true);
            }
        }
    }

    private void handleMultiVerticalVolumeStep(MotionEvent ev, int fingers) {
        computeCentroid(ev, fingers);
        float dy = centroidY - swipeAnchorY;
        float step = dp(18);
        if (dy <= -step) {
            swipeAnchorY -= step;
            listener.onTrackpadGesture(GESTURE_VOLUME_UP, (short) 0, (byte) 0);
            notifyFeedback("音量 +", false);
        } else if (dy >= step) {
            swipeAnchorY += step;
            listener.onTrackpadGesture(GESTURE_VOLUME_DOWN, (short) 0, (byte) 0);
            notifyFeedback("音量 -", false);
        }
    }

    private void dispatchMultiTap(int tapAction) {
        switch (tapAction) {
            case TAP_SEARCH:
                listener.onTrackpadGesture(GESTURE_OPEN_SEARCH, (short) 0, (byte) 0);
                notifyFeedback("Windows 搜索", true);
                break;
            case TAP_MIDDLE_CLICK:
                fireClick((byte) 0x02, 45);
                notifyFeedback("鼠标中键", false);
                break;
            case TAP_PLAY_PAUSE:
                listener.onTrackpadGesture(GESTURE_MEDIA_PLAY_PAUSE, (short) 0, (byte) 0);
                notifyFeedback("播放 / 暂停", true);
                break;
            case TAP_NOTIFICATIONS:
                listener.onTrackpadGesture(GESTURE_NOTIFICATIONS, (short) 0, (byte) 0);
                notifyFeedback("通知中心", true);
                break;
            case TAP_QUICK_SETTINGS:
                listener.onTrackpadGesture(GESTURE_QUICK_SETTINGS, (short) 0, (byte) 0);
                notifyFeedback("快速设置", true);
                break;
            default:
                break;
        }
    }

    private void fireClick(final byte btn, long holdMs) {
        flushPendingTapUp();
        listener.onMouseButton(true, btn);
        pendingTapUpBtn = btn;
        pendingTapUpRunnable = () -> {
            pendingTapUpRunnable = null;
            byte b = pendingTapUpBtn;
            pendingTapUpBtn = 0;
            if (b != 0) listener.onMouseButton(false, b);
        };
        handler.postDelayed(pendingTapUpRunnable, holdMs);
    }

    private void flushPendingTapUp() {
        if (pendingTapUpRunnable != null) {
            handler.removeCallbacks(pendingTapUpRunnable);
            pendingTapUpRunnable = null;
            byte b = pendingTapUpBtn;
            pendingTapUpBtn = 0;
            if (b != 0) listener.onMouseButton(false, b);
        }
    }

    private void cancelPendingTapUpNoFlush() {
        if (pendingTapUpRunnable != null) {
            handler.removeCallbacks(pendingTapUpRunnable);
            pendingTapUpRunnable = null;
            pendingTapUpBtn = 0;
        }
    }

    private void scheduleDeferredTap1(long tapUpMs, float x, float y) {
        cancelDeferredTap1NoFire();
        deferredTap1Pending = true;
        deferredTap1TimeMs = tapUpMs;
        deferredTap1X = x;
        deferredTap1Y = y;
        deferredTap1Runnable = () -> {
            deferredTap1Runnable = null;
            if (!deferredTap1Pending) return;
            deferredTap1Pending = false;
            fireClick((byte) 0x01, 42);
            lastSingleTapUpMs = System.currentTimeMillis();
            lastSingleTapX = deferredTap1X;
            lastSingleTapY = deferredTap1Y;
        };
        handler.postDelayed(deferredTap1Runnable, 235);
    }

    private void flushDeferredTap1Now() {
        if (deferredTap1Runnable != null) {
            handler.removeCallbacks(deferredTap1Runnable);
            deferredTap1Runnable = null;
        }
        if (deferredTap1Pending) {
            deferredTap1Pending = false;
            fireClick((byte) 0x01, 35);
        }
    }

    private void cancelDeferredTap1NoFire() {
        if (deferredTap1Runnable != null) {
            handler.removeCallbacks(deferredTap1Runnable);
            deferredTap1Runnable = null;
        }
        deferredTap1Pending = false;
    }

    private void scheduleSecondClickForDoubleClick() {
        cancelPendingSecondClickNoFire();
        pendingSecondClickRunnable = () -> {
            pendingSecondClickRunnable = null;
            fireClick((byte) 0x01, 40);
        };
        handler.postDelayed(pendingSecondClickRunnable, 40);
    }

    private void flushPendingSecondClick() {
        if (pendingSecondClickRunnable != null) {
            handler.removeCallbacks(pendingSecondClickRunnable);
            pendingSecondClickRunnable = null;
            listener.onMouseButton(true, (byte) 0x01);
            listener.onMouseButton(false, (byte) 0x01);
        }
    }

    private void cancelPendingSecondClickNoFire() {
        if (pendingSecondClickRunnable != null) {
            handler.removeCallbacks(pendingSecondClickRunnable);
            pendingSecondClickRunnable = null;
        }
    }

    private void startLongPressTimer() {
        cancelLongPressTimer();
        longPressDragRunnable = () -> {
            longPressDragRunnable = null;
            if (state == State.UNDECIDED && maxFingers == 1 && !dragActive && maxDisp <= dp(10)) {
                flushPendingTapUp();
                listener.onMouseButton(true, (byte) 0x01);
                dragActive = true;
                dragMoved = true;
                dragFromLongPress = true;
                dragFromDeferredTap1 = false;
                dragContinuation = false;
                dragContinuationMoved = false;
                longPressLockX = getCurrentLastX(primaryPointerId, primaryDownX);
                longPressLockY = getCurrentLastY(primaryPointerId, primaryDownY);
                state = State.CURSOR_MOVE;
                notifyFeedback("长按拖拽中", true);
            }
        };
        handler.postDelayed(longPressDragRunnable, 320);
    }

    private void cancelLongPressTimer() {
        if (longPressDragRunnable != null) {
            handler.removeCallbacks(longPressDragRunnable);
            longPressDragRunnable = null;
        }
    }

    private float getCurrentLastX(int id, float fallback) {
        for (int j = 0; j < ptrCount; j++) {
            if (ptrId[j] == id) return ptrLastX[j];
        }
        return fallback;
    }

    private float getCurrentLastY(int id, float fallback) {
        for (int j = 0; j < ptrCount; j++) {
            if (ptrId[j] == id) return ptrLastY[j];
        }
        return fallback;
    }

    private void releaseDragNow() {
        cancelDragLockTimer();
        if (dragActive) {
            dragActive = false;
            dragMoved = false;
            dragFromDeferredTap1 = false;
            dragFromLongPress = false;
            dragContinuation = false;
            dragContinuationMoved = false;
            listener.onMouseButton(false, (byte) 0x01);
        }
    }

    private void startDragLockTimer() {
        cancelDragLockTimer();
        dragLockPending = true;
        dragLockReleaseRunnable = () -> {
            dragLockReleaseRunnable = null;
            dragLockPending = false;
            releaseDragNow();
        };
        handler.postDelayed(dragLockReleaseRunnable, 340);
    }

    private void cancelDragLockTimer() {
        if (dragLockReleaseRunnable != null) {
            handler.removeCallbacks(dragLockReleaseRunnable);
            dragLockReleaseRunnable = null;
        }
        dragLockPending = false;
    }

    private void endPinchIfOpen() {
        if (pinchSessionOpen) {
            pinchSessionOpen = false;
            listener.onTrackpadGesture(GESTURE_PINCH_END, (short) 0, (byte) 0);
        }
    }

    private void endAppSwitchIfOpen() {
        if (appSwitchSessionOpen) {
            appSwitchSessionOpen = false;
            listener.onTrackpadGesture(GESTURE_APP_SWITCH_END, (short) 0, (byte) 0);
        }
    }

    private void cancelAppSwitchIfOpen() {
        if (appSwitchSessionOpen) {
            appSwitchSessionOpen = false;
            listener.onTrackpadGesture(GESTURE_APP_SWITCH_CANCEL, (short) 0, (byte) 0);
        }
    }

    private void stopInertia() {
        if (inertiaRunning) {
            inertiaRunning = false;
            handler.removeCallbacks(inertiaRunnable);
            velWheelX = 0f;
            velWheelY = 0f;
        }
    }

    private void notifyFeedback(String label, boolean strongHaptic) {
        if (config.gestureHudEnabled || strongHaptic) {
            listener.onGestureFeedback(config.gestureHudEnabled ? label : null, strongHaptic);
        }
    }

    // ---- Zero-alloc pointer bookkeeping ----
    private float centroidX = 0f, centroidY = 0f;
    private float prevLastXCache = 0f, prevLastYCache = 0f;
    private int prevLastIdCache = MotionEvent.INVALID_POINTER_ID;

    private void computeCentroid(MotionEvent ev, int maxCount) {
        int n = Math.min(maxCount, ev.getPointerCount());
        if (n <= 0) { centroidX = 0f; centroidY = 0f; return; }
        float sx = 0f, sy = 0f;
        for (int i = 0; i < n; i++) {
            sx += ev.getX(i);
            sy += ev.getY(i);
        }
        centroidX = sx / n;
        centroidY = sy / n;
    }

    private void clearPointers() {
        ptrCount = 0;
        prevLastIdCache = MotionEvent.INVALID_POINTER_ID;
    }

    private void addOrUpdatePointerDown(int id, float x, float y) {
        for (int i = 0; i < ptrCount; i++) {
            if (ptrId[i] == id) {
                ptrDownX[i] = x; ptrDownY[i] = y;
                ptrLastX[i] = x; ptrLastY[i] = y;
                return;
            }
        }
        if (ptrCount < MAX_PTRS) {
            ptrId[ptrCount] = id;
            ptrDownX[ptrCount] = x; ptrDownY[ptrCount] = y;
            ptrLastX[ptrCount] = x; ptrLastY[ptrCount] = y;
            ptrCount++;
        }
    }

    private void updateAllPointersMove(MotionEvent ev) {
        prevLastIdCache = MotionEvent.INVALID_POINTER_ID;
        int n = ev.getPointerCount();
        for (int i = 0; i < n; i++) {
            int id = ev.getPointerId(i);
            float x = ev.getX(i);
            float y = ev.getY(i);
            for (int j = 0; j < ptrCount; j++) {
                if (ptrId[j] == id) {
                    if (id == primaryPointerId) {
                        prevLastIdCache = id;
                        prevLastXCache = ptrLastX[j];
                        prevLastYCache = ptrLastY[j];
                    }
                    float d = (float) Math.hypot(x - ptrDownX[j], y - ptrDownY[j]);
                    if (d > maxDisp) maxDisp = d;
                    ptrLastX[j] = x;
                    ptrLastY[j] = y;
                    break;
                }
            }
        }
    }

    private float getPrevLastX(int id, float fallback) {
        return (id == prevLastIdCache) ? prevLastXCache : fallback;
    }

    private float getPrevLastY(int id, float fallback) {
        return (id == prevLastIdCache) ? prevLastYCache : fallback;
    }

    private void setPointerLast(int id, float x, float y) {
        for (int j = 0; j < ptrCount; j++) {
            if (ptrId[j] == id) {
                ptrLastX[j] = x;
                ptrLastY[j] = y;
                return;
            }
        }
    }

    private void removePointer(int id) {
        for (int i = 0; i < ptrCount; i++) {
            if (ptrId[i] == id) {
                ptrCount--;
                if (i < ptrCount) {
                    ptrId[i] = ptrId[ptrCount];
                    ptrDownX[i] = ptrDownX[ptrCount];
                    ptrDownY[i] = ptrDownY[ptrCount];
                    ptrLastX[i] = ptrLastX[ptrCount];
                    ptrLastY[i] = ptrLastY[ptrCount];
                }
                return;
            }
        }
    }

    private float dp(float v) {
        return v * density;
    }

    private static short clampShort(int v) {
        return (short) Math.max(-32000, Math.min(32000, v));
    }
}
