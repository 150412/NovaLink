package com.moonshinelink.app.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.limelight.nvstream.jni.MoonBridge;
import com.moonshinelink.app.net.StreamInputRouter;
import com.moonshinelink.app.ui.VirtualButtonConfig.ControlItem;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pro-grade customizable multi-touch Virtual Controls Overlay (v2.1.0):
 * - True multi-touch activePointerId isolation on every button, WASD wheel, LookPad & Xbox joystick
 * - Aim-on-Drag ("边按边滑瞄准"): hold Fire/Skill button and drag thumb simultaneously to aim 3D camera
 * - WASD Push-Top Sprint Lock ("上推疾跑"): push WASD stick past top edge to auto-hold Shift
 * - Crisp tactile haptic feedback + smooth micro-scale press animation
 * - Visual Edit Mode with magnetic alignment grid, corner drag-to-resize handle, duplicate & macro presets
 */
public class VirtualControlsOverlay extends FrameLayout {
    // Standard Moonlight / XInput button bitmasks (Limelight.h)
    private static final int GP_UP    = 0x0001;
    private static final int GP_DOWN  = 0x0002;
    private static final int GP_LEFT  = 0x0004;
    private static final int GP_RIGHT = 0x0008;
    private static final int GP_START = 0x0010;
    private static final int GP_BACK  = 0x0020;
    private static final int GP_LS    = 0x0040;
    private static final int GP_RS    = 0x0080;
    private static final int GP_LB    = 0x0100;
    private static final int GP_RB    = 0x0200;
    private static final int GP_A     = 0x1000;
    private static final int GP_B     = 0x2000;
    private static final int GP_X     = 0x4000;
    private static final int GP_Y     = 0x8000;

    public interface OnProfileStateListener {
        void onProfileChanged(int profile, boolean prefersCameraSlide);
        void onEditModeChanged(boolean editing);
        default void onCam3dConfigChanged(VirtualButtonConfig.Cam3dConfig cfg) {}
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService macroExec = Executors.newCachedThreadPool();

    private int currentProfile = VirtualButtonConfig.PROFILE_OFF;
    private List<ControlItem> items = new ArrayList<>();
    private List<ControlItem> editSnapshot = null;
    private VirtualButtonConfig.Cam3dConfig cam3dConfig;
    private float globalScale;
    private float globalAlpha;
    private float cameraSensitivity;
    private boolean snapToGrid;
    private volatile boolean streamActive = false;
    private boolean editMode = false;
    private boolean topBarCollapsed = false;
    private int addStaggerCounter = 0;
    private ControlItem selectedItem = null;
    private OnProfileStateListener stateListener;

    private final EditGridCanvas controlsCanvas;
    private final View bgTouchReceiver;
    private View.OnTouchListener backgroundTouchListener;
    private final View resizeHandle;
    private final LinearLayout editorTopWrap;
    private LinearLayout editorTopBarRow;
    private TextView btnCollapseTopBar;
    private TextView btnSchemeNamePill;
    private final LinearLayout editorDock;
    private View activeStudioModal = null;
    private TextView lblSelectedInfo;
    private Button btnItemInvisible;
    private Button btnGlobalScale;
    private Button btnGlobalAlpha;
    private Button btnCamSens;
    private Button btnGridSnap;

    private static boolean isFullyInvisible(ControlItem item) {
        return item != null && item.opacity <= 0.005f;
    }

    // Live runtime pressed state for clean release
    private final Set<Short> heldKeys = new HashSet<>();
    private final Set<Byte> heldMouseButtons = new HashSet<>();
    private final Map<String, Boolean> toggledItems = new HashMap<>();
    private final Map<String, View> itemViews = new HashMap<>();

    // Gamepad state
    private boolean gamepadRegistered = false;
    private int gpButtons = 0;
    private byte gpLeftTrigger = 0;
    private byte gpRightTrigger = 0;
    private short gpLeftX = 0, gpLeftY = 0;
    private short gpRightX = 0, gpRightY = 0;

    public VirtualControlsOverlay(Context context) {
        super(context);
        setClipChildren(false);
        setClipToPadding(false);
        setMotionEventSplittingEnabled(true);

        globalScale = VirtualButtonConfig.loadGlobalScale(context);
        globalAlpha = VirtualButtonConfig.loadGlobalAlpha(context);
        cameraSensitivity = VirtualButtonConfig.loadCameraSensitivity(context);
        snapToGrid = VirtualButtonConfig.loadSnapToGrid(context);
        cam3dConfig = VirtualButtonConfig.loadCam3dConfig(context);

        controlsCanvas = new EditGridCanvas(context);
        controlsCanvas.setClipChildren(false);
        controlsCanvas.setClipToPadding(false);
        controlsCanvas.setMotionEventSplittingEnabled(true);

        // Persistent Child 0 inside controlsCanvas: receives background 3D camera / trackpad / touch gestures
        // as a direct peer of virtual buttons so splitMotionEvents splits fingers cleanly in ANY order!
        bgTouchReceiver = new View(context);
        bgTouchReceiver.setClickable(false);
        bgTouchReceiver.setOnTouchListener((v, ev) -> {
            if (editMode || backgroundTouchListener == null) return false;
            return backgroundTouchListener.onTouch(v, ev);
        });
        controlsCanvas.addView(bgTouchReceiver, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        addView(controlsCanvas, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Visual bottom-right drag-to-resize handle shown on selected control in Edit Mode
        resizeHandle = buildResizeHandle(context);
        resizeHandle.setVisibility(GONE);
        addView(resizeHandle, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP | Gravity.START));

        editorTopWrap = buildProTopEditorBar(context);
        editorTopWrap.setVisibility(GONE);
        addView(editorTopWrap);

        editorDock = buildEditorDock(context);
        editorDock.setVisibility(GONE);
        addView(editorDock);

        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                // Reposition existing views in-place instead of removeAllViews() so active touches NEVER cancel mid-gesture!
                repositionViewsInPlace();
            }
        });
    }

    private void repositionViewsInPlace() {
        if (items.isEmpty()) return;
        if (itemViews.isEmpty()) {
            rebuildViews();
            return;
        }
        int cw = getWidth();
        int ch = getHeight();
        if (cw <= 0 || ch <= 0) return;
        for (ControlItem item : items) {
            View v = itemViews.get(item.id);
            if (v == null) continue;
            int wPx = Math.max(dp(28), Math.round(dpf(item.widthDp) * item.scale * globalScale));
            int hPx = Math.max(dp(28), Math.round(dpf(item.heightDp) * item.scale * globalScale));
            int left = Math.max(0, Math.min(cw - wPx, Math.round(item.xPct * cw - wPx * 0.5f)));
            int top = Math.max(0, Math.min(ch - hPx, Math.round(item.yPct * ch - hPx * 0.5f)));
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
            if (lp != null && (lp.width != wPx || lp.height != hPx || lp.leftMargin != left || lp.topMargin != top)) {
                lp.width = wPx;
                lp.height = hPx;
                lp.leftMargin = left;
                lp.topMargin = top;
                v.setLayoutParams(lp);
            }
        }
        positionResizeHandle();
    }

    public void setOnProfileStateListener(OnProfileStateListener l) {
        this.stateListener = l;
    }

    public void setBackgroundTouchListener(View.OnTouchListener l) {
        this.backgroundTouchListener = l;
    }

    public void setStreamActive(boolean active) {
        this.streamActive = active;
        if (active && currentProfile == VirtualButtonConfig.PROFILE_GAMEPAD) {
            ensureGamepadArrival();
        }
    }

    public int getProfile() {
        return currentProfile;
    }

    public String getProfileLabel() {
        return VirtualButtonConfig.getProfileLabel(currentProfile);
    }

    public boolean isEditMode() {
        return editMode;
    }

    public float getCameraSensitivity() {
        return cameraSensitivity;
    }

    public void setCameraSensitivity(float sens) {
        cameraSensitivity = Math.max(0.4f, Math.min(3.5f, sens));
        VirtualButtonConfig.saveCameraSensitivity(getContext(), cameraSensitivity);
        updateEditorLabels();
    }

    public int cycleProfile() {
        int next = (currentProfile + 1) % VirtualButtonConfig.PROFILE_COUNT;
        setProfile(next);
        return next;
    }

    public void setProfile(int profile) {
        releaseAll();
        currentProfile = Math.max(0, Math.min(VirtualButtonConfig.PROFILE_COUNT - 1, profile));
        selectedItem = null;
        if (currentProfile == VirtualButtonConfig.PROFILE_OFF) {
            items = new ArrayList<>();
            setEditMode(false);
        } else {
            items = VirtualButtonConfig.loadProfile(getContext(), currentProfile);
            if (currentProfile == VirtualButtonConfig.PROFILE_GAMEPAD && streamActive) {
                ensureGamepadArrival();
            }
        }
        rebuildViews();
        if (stateListener != null) {
            stateListener.onProfileChanged(currentProfile, hasGamingMovementControl());
        }
    }

    public boolean hasGamingMovementControl() {
        for (ControlItem it : items) {
            if (VirtualButtonConfig.TYPE_WASD.equals(it.type)
                    || VirtualButtonConfig.TYPE_LOOK_PAD.equals(it.type)
                    || VirtualButtonConfig.TYPE_JOYSTICK_L.equals(it.type)) {
                return true;
            }
        }
        return false;
    }

    public VirtualButtonConfig.Cam3dConfig getCam3dConfig() {
        return cam3dConfig;
    }

    public void openCam3dSettings() {
        showStudioModal(VirtualKeyStudioModal.buildCam3dSettings(getContext(), cam3dConfig, cfg -> {
            VirtualButtonConfig.saveCam3dConfig(getContext(), cfg);
            cameraSensitivity = (cfg.sensX + cfg.sensY) * 0.5f;
            VirtualButtonConfig.saveCameraSensitivity(getContext(), cameraSensitivity);
            if (stateListener != null) stateListener.onCam3dConfigChanged(cfg);
        }, this::dismissStudioModal));
    }

    public boolean dismissStudioModalIfOpen() {
        if (activeStudioModal != null) {
            dismissStudioModal();
            return true;
        }
        return false;
    }

    private void showStudioModal(View modal) {
        dismissStudioModalImmediate();
        activeStudioModal = modal;
        addView(modal, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        modal.bringToFront();
        modal.setAlpha(0f);
        modal.setTranslationY(dp(22));
        modal.animate().alpha(1f).translationY(0f).setDuration(200)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
    }

    private void dismissStudioModalImmediate() {
        if (activeStudioModal != null) {
            activeStudioModal.animate().cancel();
            removeView(activeStudioModal);
            activeStudioModal = null;
        }
    }

    private void dismissStudioModal() {
        if (activeStudioModal != null) {
            final View closing = activeStudioModal;
            activeStudioModal = null;
            closing.animate().cancel();
            closing.animate().alpha(0f).translationY(dp(18)).setDuration(150)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator())
                    .withEndAction(() -> removeView(closing)).start();
        }
    }

    public void setEditMode(boolean editing) {
        if (editing && currentProfile == VirtualButtonConfig.PROFILE_OFF) {
            setProfile(VirtualButtonConfig.PROFILE_FPS);
        }
        dismissStudioModal();
        releaseAll();
        this.editMode = editing;
        if (!editing) {
            selectedItem = null;
            editSnapshot = null;
            if (currentProfile != VirtualButtonConfig.PROFILE_OFF) {
                VirtualButtonConfig.saveProfile(getContext(), currentProfile, items);
            }
        } else {
            editSnapshot = VirtualButtonConfig.deepCopyList(items);
            topBarCollapsed = false;
            if (editorTopBarRow != null) editorTopBarRow.setVisibility(VISIBLE);
            if (btnCollapseTopBar != null) btnCollapseTopBar.setText("⌃");
            if (!items.isEmpty() && selectedItem == null) {
                selectedItem = items.get(0);
            }
        }
        editorTopWrap.setVisibility(editing ? VISIBLE : GONE);
        editorDock.setVisibility((editing && selectedItem != null) ? VISIBLE : GONE);
        controlsCanvas.invalidate();
        updateEditorLabels();
        rebuildViews();
        if (stateListener != null) {
            stateListener.onEditModeChanged(editing);
        }
    }

    public float cycleGlobalAlpha() {
        if (globalAlpha > 0.90f) globalAlpha = 0.35f;
        else if (globalAlpha < 0.45f) globalAlpha = 0.60f;
        else if (globalAlpha < 0.72f) globalAlpha = 0.80f;
        else globalAlpha = 1.0f;
        VirtualButtonConfig.saveGlobalAlpha(getContext(), globalAlpha);
        rebuildViews();
        updateEditorLabels();
        return globalAlpha;
    }

    public float cycleGlobalScale() {
        if (globalScale > 1.40f) globalScale = 0.75f;
        else if (globalScale < 0.85f) globalScale = 1.0f;
        else if (globalScale < 1.15f) globalScale = 1.25f;
        else globalScale = 1.45f;
        VirtualButtonConfig.saveGlobalScale(getContext(), globalScale);
        rebuildViews();
        updateEditorLabels();
        return globalScale;
    }

    public float cycleCameraSensitivity() {
        if (cameraSensitivity > 2.6f) cameraSensitivity = 0.8f;
        else if (cameraSensitivity < 1.1f) cameraSensitivity = 1.4f;
        else if (cameraSensitivity < 1.8f) cameraSensitivity = 2.0f;
        else cameraSensitivity = 2.8f;
        VirtualButtonConfig.saveCameraSensitivity(getContext(), cameraSensitivity);
        updateEditorLabels();
        return cameraSensitivity;
    }

    public void releaseAll() {
        toggledItems.clear();
        if (streamActive) {
            for (Short vk : new HashSet<>(heldKeys)) {
                sendKeyRaw(vk, false, (byte) 0);
            }
            for (Byte mb : new HashSet<>(heldMouseButtons)) {
                StreamInputRouter.sendMouseButton((byte) 0x08, mb);
            }
            if (gamepadRegistered && (gpButtons != 0 || gpLeftTrigger != 0 || gpRightTrigger != 0
                    || gpLeftX != 0 || gpLeftY != 0 || gpRightX != 0 || gpRightY != 0)) {
                gpButtons = 0; gpLeftTrigger = 0; gpRightTrigger = 0;
                gpLeftX = 0; gpLeftY = 0; gpRightX = 0; gpRightY = 0;
                pushGamepadState();
            }
        }
        heldKeys.clear();
        heldMouseButtons.clear();
    }

    // ==================== Rendering & Positioning ====================

    private void rebuildViews() {
        controlsCanvas.removeAllViews();
        // Always keep bgTouchReceiver at index 0 so 3D camera / trackpad works even when virtual controls are OFF!
        controlsCanvas.addView(bgTouchReceiver, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        itemViews.clear();
        controlsCanvas.setAlpha(1.0f);

        int cw = getWidth();
        int ch = getHeight();
        if (cw <= 0 || ch <= 0) {
            cw = getResources().getDisplayMetrics().widthPixels;
            ch = getResources().getDisplayMetrics().heightPixels;
        }
        if (cw <= 0 || ch <= 0 || items.isEmpty()) {
            resizeHandle.setVisibility(GONE);
            return;
        }

        // Render LOOK_PAD first (bottom z-order) so action buttons placed above a look pad stay clickable!
        List<ControlItem> ordered = new ArrayList<>();
        for (ControlItem it : items) {
            if (VirtualButtonConfig.TYPE_LOOK_PAD.equals(it.type)) ordered.add(it);
        }
        for (ControlItem it : items) {
            if (!VirtualButtonConfig.TYPE_LOOK_PAD.equals(it.type)) ordered.add(it);
        }

        for (ControlItem item : ordered) {
            View v = createControlView(item);
            float effectiveAlpha;
            if (editMode) {
                effectiveAlpha = isFullyInvisible(item) ? 0.68f : Math.max(0.85f, globalAlpha * item.opacity);
            } else {
                effectiveAlpha = isFullyInvisible(item) ? 0.0f : Math.max(0.0f, Math.min(1.0f, globalAlpha * item.opacity));
            }
            v.setAlpha(effectiveAlpha);

            int wPx = Math.max(dp(28), Math.round(dpf(item.widthDp) * item.scale * globalScale));
            int hPx = Math.max(dp(28), Math.round(dpf(item.heightDp) * item.scale * globalScale));
            int left = Math.max(0, Math.min(cw - wPx, Math.round(item.xPct * cw - wPx * 0.5f)));
            int top = Math.max(0, Math.min(ch - hPx, Math.round(item.yPct * ch - hPx * 0.5f)));

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(wPx, hPx, Gravity.TOP | Gravity.START);
            lp.leftMargin = left;
            lp.topMargin = top;

            if (editMode) {
                attachEditDragHandler(v, item);
            }
            controlsCanvas.addView(v, lp);
            itemViews.put(item.id, v);
        }
        positionResizeHandle();
    }

    private View createControlView(ControlItem item) {
        Context ctx = getContext();
        boolean isSelected = editMode && selectedItem != null && item.id.equals(selectedItem.id);

        if (VirtualButtonConfig.TYPE_WASD.equals(item.type)) {
            return new WasdWheelView(ctx, item, isSelected);
        }
        if (VirtualButtonConfig.TYPE_LOOK_PAD.equals(item.type)) {
            return new CameraLookPadView(ctx, item, isSelected);
        }
        if (VirtualButtonConfig.TYPE_JOYSTICK_L.equals(item.type) || VirtualButtonConfig.TYPE_JOYSTICK_R.equals(item.type)) {
            boolean isLeft = VirtualButtonConfig.TYPE_JOYSTICK_L.equals(item.type);
            return new VirtualJoystickView(ctx, item, isSelected, (x, y) -> {
                if (isLeft) { gpLeftX = x; gpLeftY = y; } else { gpRightX = x; gpRightY = y; }
                pushGamepadState();
            });
        }

        // Standard button view for KEY / MOUSE / MACRO / GP_BTN
        TextView tv = new TextView(ctx);
        String display = item.label;
        if (editMode) {
            if (item.aimOnDrag && isFullyInvisible(item)) display = item.label + "\n⌖ 隐形";
            else if (isFullyInvisible(item)) display = item.label + "\n隐形";
            else if (item.aimOnDrag) display = item.label + "\n⌖";
        }
        tv.setText(display);
        tv.setTextColor(Color.WHITE);
        float textSp = Math.max(9.5f, Math.min(17.5f, 11.8f * item.scale * globalScale));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(2);
        tv.setLineSpacing(0f, 0.92f);
        tv.setPadding(dp(4), dp(2), dp(4), dp(2));
        applyButtonVisual(tv, item, false, isSelected);

        if (!editMode) {
            attachPlayTouchHandler(tv, item);
        }
        return tv;
    }

    private void applyButtonVisual(TextView tv, ControlItem item, boolean pressed, boolean selected) {
        boolean toggled = Boolean.TRUE.equals(toggledItems.get(item.id));
        boolean active = pressed || toggled;
        boolean ghost = editMode && isFullyInvisible(item);
        int bg = ghost ? 0x551E293B : (active ? 0xEE14B8A6 : item.color);
        int stroke = selected ? 0xFF38BDF8 : (ghost ? 0xCC94A3B8 : (active ? 0xFFFFFFFF : (item.aimOnDrag ? 0xBB5EEAD4 : 0x9994A3B8)));
        int strokePx = selected ? dp(2.5f) : (active ? dp(2f) : dp(1.2f));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        if (item.round) {
            gd.setShape(GradientDrawable.OVAL);
        } else {
            gd.setCornerRadius(dp(11));
        }
        if (ghost) {
            gd.setStroke(strokePx, stroke, dp(5), dp(4));
        } else {
            gd.setStroke(strokePx, stroke);
        }
        tv.setBackground(gd);
        tv.setTextColor(active && !ghost ? 0xFF042F2E : Color.WHITE);
    }

    // ==================== Play-Mode Multi-Touch & Aim-on-Drag Input ====================

    private void attachPlayTouchHandler(TextView tv, ControlItem item) {
        final int[] activePid = { MotionEvent.INVALID_POINTER_ID };
        final float[] aimState = new float[4]; // lastX, lastY, remX, remY

        tv.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            switch (act) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    ViewParent vp = v.getParent();
                    if (vp != null) vp.requestDisallowInterceptTouchEvent(true);
                    if (activePid[0] == MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.getActionIndex();
                        activePid[0] = ev.getPointerId(idx);
                        aimState[0] = ev.getX(idx);
                        aimState[1] = ev.getY(idx);
                        aimState[2] = 0f;
                        aimState[3] = 0f;
                        DisplayScaleHelper.vibrateTick(v, getContext(), false);
                        if (!isFullyInvisible(item)) {
                            v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(40).start();
                        }
                        onControlDown(tv, item);
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (activePid[0] != MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.findPointerIndex(activePid[0]);
                        if (idx < 0) {
                            activePid[0] = MotionEvent.INVALID_POINTER_ID;
                            if (!isFullyInvisible(item)) {
                                v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(60).start();
                            }
                            onControlUp(tv, item);
                        } else if (item.aimOnDrag && streamActive) {
                            float x = ev.getX(idx);
                            float y = ev.getY(idx);
                            float sens = Math.max(0.4f, item.sensitivity) * cameraSensitivity;
                            aimState[2] += (x - aimState[0]) * sens;
                            aimState[3] += (y - aimState[1]) * sens;
                            aimState[0] = x;
                            aimState[1] = y;
                            int ix = Math.round(aimState[2]);
                            int iy = Math.round(aimState[3]);
                            if (ix != 0 || iy != 0) {
                                aimState[2] -= ix;
                                aimState[3] -= iy;
                                StreamInputRouter.sendMouseMove(
                                        (short) Math.max(-32000, Math.min(32000, ix)),
                                        (short) Math.max(-32000, Math.min(32000, iy)));
                            }
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    int upIdx = ev.getActionIndex();
                    if (ev.getPointerId(upIdx) == activePid[0]) {
                        activePid[0] = MotionEvent.INVALID_POINTER_ID;
                        if (!isFullyInvisible(item)) {
                            v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(60).start();
                        }
                        onControlUp(tv, item);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (activePid[0] != MotionEvent.INVALID_POINTER_ID) {
                        activePid[0] = MotionEvent.INVALID_POINTER_ID;
                        if (!isFullyInvisible(item)) {
                            v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(60).start();
                        }
                        onControlUp(tv, item);
                    }
                    return true;
                }
            }
            return true;
        });
    }

    private void onControlDown(TextView tv, ControlItem item) {
        if (VirtualButtonConfig.TYPE_COMBO.equals(item.type)) {
            applyButtonVisual(tv, item, true, false);
            if (item.action != null && !item.action.trim().isEmpty()) {
                String[] toks = item.action.split("[,+]+");
                for (String raw : toks) {
                    String t = raw.trim().toUpperCase(Locale.US);
                    if (t.isEmpty()) continue;
                    byte mb = VirtualButtonConfig.resolveMouseButton(t);
                    if (mb != 0) {
                        if (streamActive) {
                            heldMouseButtons.add(mb);
                            StreamInputRouter.sendMouseButton((byte) 0x07, mb);
                        }
                    } else if ("WHEEL_UP".equals(t)) {
                        if (streamActive) StreamInputRouter.sendMouseHighResScroll((short) 120);
                    } else if ("WHEEL_DOWN".equals(t)) {
                        if (streamActive) StreamInputRouter.sendMouseHighResScroll((short) -120);
                    } else {
                        short vk = VirtualButtonConfig.resolveVk(t);
                        if (vk != 0) {
                            heldKeys.add(vk);
                            sendKeyWithActiveModifiers(vk, true);
                        }
                    }
                }
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_MACRO.equals(item.type)) {
            applyButtonVisual(tv, item, true, false);
            executeMacroAsync(item.action, () -> mainHandler.post(() -> applyButtonVisual(tv, item, false, false)));
            return;
        }
        if (VirtualButtonConfig.TYPE_KEY.equals(item.type)) {
            short vk = VirtualButtonConfig.resolveVk(item.action);
            if (vk == 0) return;
            if (item.toggleMode) {
                boolean nowOn = !Boolean.TRUE.equals(toggledItems.get(item.id));
                toggledItems.put(item.id, nowOn);
                if (nowOn) {
                    heldKeys.add(vk);
                    sendKeyWithActiveModifiers(vk, true);
                } else {
                    heldKeys.remove(vk);
                    sendKeyRaw(vk, false, (byte) 0);
                }
                applyButtonVisual(tv, item, nowOn, false);
            } else {
                heldKeys.add(vk);
                sendKeyWithActiveModifiers(vk, true);
                applyButtonVisual(tv, item, true, false);
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_MOUSE.equals(item.type)) {
            String a = item.action != null ? item.action.toUpperCase(Locale.US) : "MOUSE_L";
            applyButtonVisual(tv, item, true, false);
            if ("WHEEL_UP".equals(a)) {
                if (streamActive) StreamInputRouter.sendMouseHighResScroll((short) 120);
            } else if ("WHEEL_DOWN".equals(a)) {
                if (streamActive) StreamInputRouter.sendMouseHighResScroll((short) -120);
            } else {
                byte mb = VirtualButtonConfig.resolveMouseButton(a);
                if (mb == 0) mb = 0x01;
                if (item.toggleMode) {
                    boolean nowOn = !Boolean.TRUE.equals(toggledItems.get(item.id));
                    toggledItems.put(item.id, nowOn);
                    if (streamActive) {
                        if (nowOn) { heldMouseButtons.add(mb); StreamInputRouter.sendMouseButton((byte) 0x07, mb); }
                        else { heldMouseButtons.remove(mb); StreamInputRouter.sendMouseButton((byte) 0x08, mb); }
                    }
                    applyButtonVisual(tv, item, nowOn, false);
                } else if (streamActive) {
                    heldMouseButtons.add(mb);
                    StreamInputRouter.sendMouseButton((byte) 0x07, mb);
                }
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_GP_BTN.equals(item.type)) {
            applyButtonVisual(tv, item, true, false);
            setGamepadAction(item.action, true);
        }
    }

    private void onControlUp(TextView tv, ControlItem item) {
        if (VirtualButtonConfig.TYPE_COMBO.equals(item.type)) {
            applyButtonVisual(tv, item, false, false);
            if (item.action != null && !item.action.trim().isEmpty()) {
                String[] toks = item.action.split("[,+]+");
                for (int i = toks.length - 1; i >= 0; i--) {
                    String t = toks[i].trim().toUpperCase(Locale.US);
                    if (t.isEmpty()) continue;
                    byte mb = VirtualButtonConfig.resolveMouseButton(t);
                    if (mb != 0) {
                        if (streamActive) {
                            heldMouseButtons.remove(mb);
                            StreamInputRouter.sendMouseButton((byte) 0x08, mb);
                        }
                    } else if (!"WHEEL_UP".equals(t) && !"WHEEL_DOWN".equals(t)) {
                        short vk = VirtualButtonConfig.resolveVk(t);
                        if (vk != 0) {
                            heldKeys.remove(vk);
                            sendKeyRaw(vk, false, collectActiveModifierMask());
                        }
                    }
                }
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_MACRO.equals(item.type)) {
            return;
        }
        if (VirtualButtonConfig.TYPE_KEY.equals(item.type)) {
            if (item.toggleMode) return;
            short vk = VirtualButtonConfig.resolveVk(item.action);
            if (vk != 0) {
                heldKeys.remove(vk);
                sendKeyRaw(vk, false, collectActiveModifierMask());
            }
            applyButtonVisual(tv, item, false, false);
            return;
        }
        if (VirtualButtonConfig.TYPE_MOUSE.equals(item.type)) {
            applyButtonVisual(tv, item, false, false);
            if (item.toggleMode) return;
            String a = item.action != null ? item.action.toUpperCase(Locale.US) : "MOUSE_L";
            if ("WHEEL_UP".equals(a) || "WHEEL_DOWN".equals(a)) return;
            byte mb = VirtualButtonConfig.resolveMouseButton(a);
            if (mb == 0) mb = 0x01;
            if (streamActive) {
                heldMouseButtons.remove(mb);
                StreamInputRouter.sendMouseButton((byte) 0x08, mb);
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_GP_BTN.equals(item.type)) {
            applyButtonVisual(tv, item, false, false);
            setGamepadAction(item.action, false);
        }
    }

    private byte collectActiveModifierMask() {
        byte mask = 0;
        if (heldKeys.contains((short) 0x10)) mask |= 0x01; // Shift
        if (heldKeys.contains((short) 0x11)) mask |= 0x02; // Ctrl
        if (heldKeys.contains((short) 0x12)) mask |= 0x04; // Alt
        if (heldKeys.contains((short) 0x5B)) mask |= 0x08; // Win
        return mask;
    }

    private void sendKeyWithActiveModifiers(short vk, boolean down) {
        sendKeyRaw(vk, down, collectActiveModifierMask());
    }

    private void sendKeyRaw(short vk, boolean down, byte modifier) {
        if (!streamActive || vk == 0) return;
        short keyMap = (short) (0x8000 | (vk & 0xFF));
        StreamInputRouter.sendKeyboardInput(keyMap, down ? (byte) 0x03 : (byte) 0x04, modifier, (byte) 0);
    }

    private void executeMacroAsync(String expr, Runnable onDone) {
        macroExec.execute(() -> {
            try {
                if (streamActive && expr != null && !expr.trim().isEmpty()) {
                    String[] steps = expr.split("[,;>]+");
                    for (String rawStep : steps) {
                        if (!streamActive) break;
                        String step = rawStep.trim().toUpperCase(Locale.US);
                        if (step.isEmpty()) continue;

                        if (step.startsWith("WAIT:")) {
                            int ms = 80;
                            try { ms = Integer.parseInt(step.substring(5).trim()); } catch (Exception ignored) {}
                            Thread.sleep(Math.max(15, Math.min(3000, ms)));
                            continue;
                        }
                        if ("MOUSE_L".equals(step) || "MOUSE_R".equals(step) || "MOUSE_M".equals(step)) {
                            byte mb = "MOUSE_R".equals(step) ? (byte) 0x03 : ("MOUSE_M".equals(step) ? (byte) 0x02 : (byte) 0x01);
                            StreamInputRouter.sendMouseButton((byte) 0x07, mb);
                            Thread.sleep(60);
                            StreamInputRouter.sendMouseButton((byte) 0x08, mb);
                            Thread.sleep(20);
                            continue;
                        }
                        if ("WHEEL_UP".equals(step)) {
                            StreamInputRouter.sendMouseHighResScroll((short) 120);
                            Thread.sleep(20);
                            continue;
                        }
                        if ("WHEEL_DOWN".equals(step)) {
                            StreamInputRouter.sendMouseHighResScroll((short) -120);
                            Thread.sleep(20);
                            continue;
                        }

                        // Simultaneous chord (e.g. CTRL+SHIFT+ESC or SHIFT+SPACE)
                        String[] tokens = step.split("\\+");
                        List<Short> chordVks = new ArrayList<>();
                        byte chordMods = 0;
                        for (String tok : tokens) {
                            String t = tok.trim();
                            chordMods |= VirtualButtonConfig.resolveModifierMask(t);
                            short vk = VirtualButtonConfig.resolveVk(t);
                            if (vk != 0) chordVks.add(vk);
                        }
                        if (chordVks.isEmpty()) continue;

                        for (short vk : chordVks) {
                            sendKeyRaw(vk, true, chordMods);
                            Thread.sleep(10);
                        }
                        Thread.sleep(48);
                        for (int i = chordVks.size() - 1; i >= 0; i--) {
                            sendKeyRaw(chordVks.get(i), false, (byte) 0);
                            Thread.sleep(10);
                        }
                        Thread.sleep(25);
                    }
                }
            } catch (InterruptedException ignored) {
            } finally {
                if (onDone != null) onDone.run();
            }
        });
    }

    private void setGamepadAction(String action, boolean down) {
        if (action == null) return;
        String a = action.trim().toUpperCase(Locale.US);
        if ("LT".equals(a)) { gpLeftTrigger = down ? (byte) 0xFF : 0; pushGamepadState(); return; }
        if ("RT".equals(a)) { gpRightTrigger = down ? (byte) 0xFF : 0; pushGamepadState(); return; }
        int flag = 0;
        switch (a) {
            case "UP": flag = GP_UP; break;
            case "DOWN": flag = GP_DOWN; break;
            case "LEFT": flag = GP_LEFT; break;
            case "RIGHT": flag = GP_RIGHT; break;
            case "START": flag = GP_START; break;
            case "BACK": flag = GP_BACK; break;
            case "L3": flag = GP_LS; break;
            case "R3": flag = GP_RS; break;
            case "LB": flag = GP_LB; break;
            case "RB": flag = GP_RB; break;
            case "A": flag = GP_A; break;
            case "B": flag = GP_B; break;
            case "X": flag = GP_X; break;
            case "Y": flag = GP_Y; break;
        }
        if (flag != 0) {
            if (down) gpButtons |= flag; else gpButtons &= ~flag;
            pushGamepadState();
        }
    }

    private void ensureGamepadArrival() {
        if (!streamActive || gamepadRegistered) return;
        gamepadRegistered = true;
        MoonBridge.sendControllerArrivalEvent(
                (byte) 0, (short) 1, MoonBridge.LI_CTYPE_XBOX, 0xFFFF, MoonBridge.LI_CCAP_ANALOG_TRIGGERS);
        pushGamepadState();
    }

    private void pushGamepadState() {
        if (!streamActive) return;
        if (!gamepadRegistered) ensureGamepadArrival();
        MoonBridge.sendMultiControllerInput(
                (short) 0, (short) 1, gpButtons, gpLeftTrigger, gpRightTrigger,
                gpLeftX, gpLeftY, gpRightX, gpRightY);
    }

    // ==================== Visual Layout & Corner-Resize Customizer ====================

    private View buildResizeHandle(Context ctx) {
        TextView handle = new TextView(ctx);
        handle.setText("⤡");
        handle.setTextColor(0xFF042F2E);
        handle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        handle.setTypeface(null, Typeface.BOLD);
        handle.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(0xFF2DD4BF);
        gd.setStroke(dp(2), Color.WHITE);
        handle.setBackground(gd);

        final float[] startRaw = new float[2];
        final float[] startScale = new float[1];
        handle.setOnTouchListener((v, ev) -> {
            if (!editMode || selectedItem == null) return false;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                startRaw[0] = ev.getRawX();
                startRaw[1] = ev.getRawY();
                startScale[0] = selectedItem.scale;
                DisplayScaleHelper.vibrateTick(v, ctx, false);
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                float deltaPx = ((ev.getRawX() - startRaw[0]) + (ev.getRawY() - startRaw[1])) * 0.5f;
                float baseRef = Math.max(dpf(40), dpf((selectedItem.widthDp + selectedItem.heightDp) * 0.5f));
                float nextScale = Math.max(0.50f, Math.min(2.20f, startScale[0] + (deltaPx / baseRef)));
                if (Math.abs(nextScale - selectedItem.scale) >= 0.02f) {
                    selectedItem.scale = Math.round(nextScale * 20f) / 20f;
                    applyLiveScaleToSelected();
                    updateEditorLabels();
                }
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                VirtualButtonConfig.saveProfile(getContext(), currentProfile, items);
                rebuildViews();
                return true;
            }
            return true;
        });
        return handle;
    }

    private void applyLiveScaleToSelected() {
        if (selectedItem == null) return;
        View v = itemViews.get(selectedItem.id);
        if (v == null) return;
        int cw = Math.max(1, getWidth());
        int ch = Math.max(1, getHeight());
        int wPx = Math.max(dp(28), Math.round(dpf(selectedItem.widthDp) * selectedItem.scale * globalScale));
        int hPx = Math.max(dp(28), Math.round(dpf(selectedItem.heightDp) * selectedItem.scale * globalScale));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
        lp.width = wPx;
        lp.height = hPx;
        lp.leftMargin = Math.max(0, Math.min(cw - wPx, Math.round(selectedItem.xPct * cw - wPx * 0.5f)));
        lp.topMargin = Math.max(0, Math.min(ch - hPx, Math.round(selectedItem.yPct * ch - hPx * 0.5f)));
        v.setLayoutParams(lp);
        positionResizeHandle();
    }

    private void positionResizeHandle() {
        if (!editMode || selectedItem == null) {
            resizeHandle.setVisibility(GONE);
            return;
        }
        View v = itemViews.get(selectedItem.id);
        if (v == null) {
            resizeHandle.setVisibility(GONE);
            return;
        }
        FrameLayout.LayoutParams vlp = (FrameLayout.LayoutParams) v.getLayoutParams();
        FrameLayout.LayoutParams hlp = (FrameLayout.LayoutParams) resizeHandle.getLayoutParams();
        int cw = Math.max(1, getWidth());
        int ch = Math.max(1, getHeight());
        hlp.leftMargin = Math.max(0, Math.min(cw - hlp.width, vlp.leftMargin + vlp.width - hlp.width / 2));
        hlp.topMargin = Math.max(0, Math.min(ch - hlp.height, vlp.topMargin + vlp.height - hlp.height / 2));
        resizeHandle.setLayoutParams(hlp);
        resizeHandle.setVisibility(VISIBLE);
        resizeHandle.bringToFront();
        editorTopWrap.bringToFront();
        editorDock.bringToFront();
        if (activeStudioModal != null) activeStudioModal.bringToFront();
    }

    private void attachEditDragHandler(View v, ControlItem item) {
        final float[] startRaw = new float[2];
        final int[] startMargins = new int[2];
        v.setOnTouchListener((view, ev) -> {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                selectedItem = item;
                startRaw[0] = ev.getRawX();
                startRaw[1] = ev.getRawY();
                startMargins[0] = lp.leftMargin;
                startMargins[1] = lp.topMargin;
                DisplayScaleHelper.vibrateTick(view, getContext(), false);
                updateEditorLabels();
                highlightSelectedItem();
                positionResizeHandle();
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                int cw = Math.max(1, getWidth());
                int ch = Math.max(1, getHeight());
                int rawLeft = Math.max(0, Math.min(cw - lp.width, startMargins[0] + Math.round(ev.getRawX() - startRaw[0])));
                int rawTop = Math.max(0, Math.min(ch - lp.height, startMargins[1] + Math.round(ev.getRawY() - startRaw[1])));
                float cxPct = (rawLeft + lp.width * 0.5f) / cw;
                float cyPct = (rawTop + lp.height * 0.5f) / ch;
                if (snapToGrid) {
                    cxPct = Math.round(cxPct * 40f) / 40f; // 2.5% crisp magnetic grid
                    cyPct = Math.round(cyPct * 40f) / 40f;
                    rawLeft = Math.max(0, Math.min(cw - lp.width, Math.round(cxPct * cw - lp.width * 0.5f)));
                    rawTop = Math.max(0, Math.min(ch - lp.height, Math.round(cyPct * ch - lp.height * 0.5f)));
                }
                lp.leftMargin = rawLeft;
                lp.topMargin = rawTop;
                view.setLayoutParams(lp);
                item.xPct = cxPct;
                item.yPct = cyPct;
                positionResizeHandle();
                return true;
            } else if (act == MotionEvent.ACTION_UP) {
                VirtualButtonConfig.saveProfile(getContext(), currentProfile, items);
                return true;
            }
            return true;
        });
    }

    private void highlightSelectedItem() {
        for (ControlItem it : items) {
            View v = itemViews.get(it.id);
            boolean sel = selectedItem != null && it.id.equals(selectedItem.id);
            if (v instanceof TextView) {
                applyButtonVisual((TextView) v, it, false, sel);
            } else if (v instanceof SelectableControlView) {
                ((SelectableControlView) v).setSelectedHighlight(sel);
            }
        }
    }

    /**
     * Exact Screenshot 5 Collapsible Top Pro Editor Bar:
     * [方案名 ✎]  |  [+ 单个按键] [+ 组合键] [◎ 3D视角控制] | [清空] [取消]  [保存]
     * with centered bottom collapse tongue (^ / v).
     */
    private LinearLayout buildProTopEditorBar(Context ctx) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);

        editorTopBarRow = new LinearLayout(ctx);
        editorTopBarRow.setOrientation(LinearLayout.HORIZONTAL);
        editorTopBarRow.setGravity(Gravity.CENTER_VERTICAL);
        editorTopBarRow.setBackgroundColor(0xDD1A1D26);
        editorTopBarRow.setPadding(dp(12), dp(7), dp(12), dp(7));

        // Left: Scheme name pill [方案名 ✎]
        btnSchemeNamePill = makeTopBarPill(ctx, VirtualButtonConfig.loadProfileCustomName(ctx, currentProfile) + "  ✎", 0xFF2B303D, Color.WHITE, v -> showSchemeNameOrSwitchDialog());
        editorTopBarRow.addView(btnSchemeNamePill);

        // Center scrollable action pills
        HorizontalScrollView centerScroll = new HorizontalScrollView(ctx);
        centerScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout centerRow = new LinearLayout(ctx);
        centerRow.setOrientation(LinearLayout.HORIZONTAL);
        centerRow.setGravity(Gravity.CENTER_VERTICAL);

        centerRow.addView(makeTopBarPill(ctx, "+ 单个按键", 0xFF2B303D, Color.WHITE, v ->
                showStudioModal(VirtualKeyStudioModal.buildSingleKeyPicker(ctx, this::addPickedControlItem, this::dismissStudioModal))));

        centerRow.addView(makeTopBarPill(ctx, "+ 组合键", 0xFF2B303D, Color.WHITE, v ->
                showStudioModal(VirtualKeyStudioModal.buildComboKeyBuilder(ctx, (lbl, act) -> {
                    ControlItem ci = new ControlItem(VirtualButtonConfig.TYPE_COMBO, lbl, act,
                            0.5f, 0.5f, Math.max(58, Math.min(96, lbl.length() * 9 + 18)), 42, 0xCC2563EB, false, false, 1f);
                    addPickedControlItem(ci);
                }, this::dismissStudioModal))));

        centerRow.addView(makeTopBarPill(ctx, "◎ 3D视角控制", 0xFF2B303D, Color.WHITE, v -> openCam3dSettings()));

        View div = new View(ctx);
        div.setBackgroundColor(0xFF475569);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(1), dp(20));
        dlp.setMargins(dp(4), 0, dp(9), 0);
        centerRow.addView(div, dlp);

        centerRow.addView(makeTopBarPill(ctx, "清空", 0xFF2B303D, 0xFFFCA5A5, v -> {
            new AlertDialog.Builder(ctx)
                    .setTitle("清空当前布局")
                    .setMessage("确定清空屏幕上的所有虚拟按键吗？清空后可通过「取消」撤销。")
                    .setPositiveButton("清空", (d, w) -> {
                        items.clear();
                        selectedItem = null;
                        rebuildViews();
                        updateEditorLabels();
                    })
                    .setNegativeButton("保留", null)
                    .show();
        }));

        centerRow.addView(makeTopBarPill(ctx, "取消", 0xFF2B303D, Color.WHITE, v -> {
            if (editSnapshot != null) {
                items = VirtualButtonConfig.deepCopyList(editSnapshot);
            }
            setEditMode(false);
            Toast.makeText(ctx, "已取消本次修改", Toast.LENGTH_SHORT).show();
        }));

        centerScroll.addView(centerRow);
        LinearLayout.LayoutParams csLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        csLp.leftMargin = dp(8);
        csLp.rightMargin = dp(6);
        editorTopBarRow.addView(centerScroll, csLp);

        // Right: Cobalt Blue primary "保存"
        TextView btnSave = makeTopBarPill(ctx, "保存", 0xFF3B82F6, Color.WHITE, v -> {
            setEditMode(false);
            Toast.makeText(ctx, "已保存虚拟按键布局", Toast.LENGTH_SHORT).show();
        });
        btnSave.setPadding(dp(18), dp(7), dp(18), dp(7));
        editorTopBarRow.addView(btnSave);

        wrap.addView(editorTopBarRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Centered bottom collapse tongue (^ / v)
        btnCollapseTopBar = new TextView(ctx);
        btnCollapseTopBar.setText("⌃");
        btnCollapseTopBar.setTextColor(Color.WHITE);
        btnCollapseTopBar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        btnCollapseTopBar.setGravity(Gravity.CENTER);
        GradientDrawable tabBg = new GradientDrawable();
        tabBg.setColor(0xCC525763);
        tabBg.setCornerRadii(new float[]{0, 0, 0, 0, dp(10), dp(10), dp(10), dp(10)});
        btnCollapseTopBar.setBackground(tabBg);
        btnCollapseTopBar.setOnClickListener(v -> {
            topBarCollapsed = !topBarCollapsed;
            editorTopBarRow.setVisibility(topBarCollapsed ? GONE : VISIBLE);
            btnCollapseTopBar.setText(topBarCollapsed ? "⌄" : "⌃");
        });
        wrap.addView(btnCollapseTopBar, new LinearLayout.LayoutParams(dp(56), dp(22)));

        wrap.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        return wrap;
    }

    private TextView makeTopBarPill(Context ctx, String text, int bgColor, int fgColor, View.OnClickListener l) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fgColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedBg(bgColor, 8, bgColor == 0xFF3B82F6 ? 0xFF60A5FA : 0xFF474E5E));
        tv.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, ctx, false);
            l.onClick(v);
        });
        return tv;
    }

    private void addPickedControlItem(ControlItem item) {
        // Stagger position gently so multiple added keys don't stack on top of each other
        float offsetX = ((addStaggerCounter % 5) - 2) * 0.045f;
        float offsetY = ((addStaggerCounter / 5) % 3 - 1) * 0.06f;
        addStaggerCounter++;
        if (Math.abs(item.xPct - 0.5f) < 0.01f && Math.abs(item.yPct - 0.5f) < 0.01f) {
            item.xPct = Math.max(0.12f, Math.min(0.88f, 0.5f + offsetX));
            item.yPct = Math.max(0.24f, Math.min(0.82f, 0.52f + offsetY));
        }
        items.add(item);
        selectedItem = item;
        dismissStudioModal();
        rebuildViews();
        updateEditorLabels();
        Toast.makeText(getContext(), "已添加「" + item.label + "」，拖动调整位置", Toast.LENGTH_SHORT).show();
    }

    private void showSchemeNameOrSwitchDialog() {
        Context ctx = getContext();
        String[] opts = {
                "✎ 重命名当前方案",
                "🔫 切换：FPS 射击",
                "⚔ 切换：动作 RPG",
                "⌨ 切换：桌面办公",
                "🎮 切换：Xbox 手柄",
                "⭐ 切换：自定义方案",
                "↺ 恢复当前方案默认布局"
        };
        new AlertDialog.Builder(ctx)
                .setTitle("按键方案管理")
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        EditText et = new EditText(ctx);
                        et.setText(VirtualButtonConfig.loadProfileCustomName(ctx, currentProfile));
                        et.setSelection(et.getText().length());
                        new AlertDialog.Builder(ctx)
                                .setTitle("方案名称")
                                .setView(et)
                                .setPositiveButton("确定", (d2, w2) -> {
                                    VirtualButtonConfig.saveProfileCustomName(ctx, currentProfile, et.getText().toString());
                                    updateEditorLabels();
                                })
                                .setNegativeButton("取消", null)
                                .show();
                    } else if (which == 6) {
                        items = VirtualButtonConfig.resetProfile(ctx, currentProfile);
                        selectedItem = items.isEmpty() ? null : items.get(0);
                        rebuildViews();
                        updateEditorLabels();
                    } else {
                        int[] profs = { VirtualButtonConfig.PROFILE_FPS, VirtualButtonConfig.PROFILE_RPG,
                                VirtualButtonConfig.PROFILE_DESKTOP, VirtualButtonConfig.PROFILE_GAMEPAD, VirtualButtonConfig.PROFILE_CUSTOM };
                        currentProfile = profs[which - 1];
                        items = VirtualButtonConfig.loadProfile(ctx, currentProfile);
                        editSnapshot = VirtualButtonConfig.deepCopyList(items);
                        selectedItem = items.isEmpty() ? null : items.get(0);
                        rebuildViews();
                        updateEditorLabels();
                    }
                })
                .show();
    }

    /**
     * Compact Floating Bottom Quick Dock for the currently selected key in Edit Mode
     * (preserves 1-tap 0% complete transparency + scale + attribute editor + duplicate + delete).
     */
    private LinearLayout buildEditorDock(Context ctx) {
        LinearLayout dock = new LinearLayout(ctx);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setBackground(roundedBg(0xE8161922, 14, 0xFF3B82F6));
        dock.setPadding(dp(10), dp(6), dp(10), dp(6));

        HorizontalScrollView hsv1 = new HorizontalScrollView(ctx);
        hsv1.setHorizontalScrollBarEnabled(false);
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        lblSelectedInfo = new TextView(ctx);
        lblSelectedInfo.setTextColor(0xFF93C5FD);
        lblSelectedInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        lblSelectedInfo.setTypeface(null, Typeface.BOLD);
        lblSelectedInfo.setPadding(0, 0, dp(8), 0);
        row1.addView(lblSelectedInfo);

        row1.addView(makeEditorBtn(ctx, "缩小", 0xFF282D38, v -> resizeSelected(-0.15f)));
        row1.addView(makeEditorBtn(ctx, "放大", 0xFF282D38, v -> resizeSelected(+0.15f)));
        btnItemInvisible = makeEditorBtn(ctx, "👻 隐形:关", 0xFF282D38, v -> toggleSelectedInvisible());
        row1.addView(btnItemInvisible);
        row1.addView(makeEditorBtn(ctx, "⚙ 属性", 0xFF2563EB, v -> {
            if (selectedItem != null) showEditControlDialog(selectedItem, false);
        }));
        row1.addView(makeEditorBtn(ctx, "⧉ 复制", 0xFF0F766E, v -> duplicateSelected()));
        row1.addView(makeEditorBtn(ctx, "🗑 删除", 0xFF991B1B, v -> deleteSelected()));
        btnGridSnap = makeEditorBtn(ctx, "吸附:开", 0xFF282D38, v -> {
            snapToGrid = !snapToGrid;
            VirtualButtonConfig.saveSnapToGrid(getContext(), snapToGrid);
            controlsCanvas.invalidate();
            updateEditorLabels();
        });
        row1.addView(btnGridSnap);
        hsv1.addView(row1);
        dock.addView(hsv1);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(10);
        lp.leftMargin = dp(10);
        lp.rightMargin = dp(10);
        dock.setLayoutParams(lp);
        return dock;
    }

    private Button makeEditorBtn(Context ctx, String text, int bg, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(bg == 0xFF2DD4BF ? 0xFF042F2E : Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        b.setTypeface(null, Typeface.BOLD);
        b.setBackground(roundedBg(bg, 8, 0xFF475569));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(9), dp(5.5f), dp(9), dp(5.5f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(5);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    private void toggleSelectedInvisible() {
        if (selectedItem == null) {
            Toast.makeText(getContext(), "请先点击选中一个虚拟按键", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean makeInvisible = !isFullyInvisible(selectedItem);
        selectedItem.opacity = makeInvisible ? 0.0f : 1.0f;
        VirtualButtonConfig.saveProfile(getContext(), currentProfile, items);
        rebuildViews();
        updateEditorLabels();
        Toast.makeText(getContext(),
                "已将「" + selectedItem.label + "」设为" + (makeInvisible ? "完全透明（游玩时隐形但仍可正常触发）" : "可见 (100%)"),
                Toast.LENGTH_SHORT).show();
    }

    private void updateEditorLabels() {
        if (btnSchemeNamePill != null) {
            btnSchemeNamePill.setText(VirtualButtonConfig.loadProfileCustomName(getContext(), currentProfile) + "  ✎");
        }
        if (editorDock != null) {
            editorDock.setVisibility((editMode && selectedItem != null) ? VISIBLE : GONE);
        }
        if (lblSelectedInfo == null) return;
        if (selectedItem != null) {
            String opText = isFullyInvisible(selectedItem)
                    ? "隐形(0%)"
                    : ("不透明" + Math.round(selectedItem.opacity * 100) + "%");
            lblSelectedInfo.setText(String.format(Locale.US, "已选:[%s] %d%% · %s",
                    selectedItem.label, Math.round(selectedItem.scale * 100), opText));
            if (btnItemInvisible != null) {
                boolean inv = isFullyInvisible(selectedItem);
                btnItemInvisible.setText(inv ? "👻 隐形:开" : "👻 隐形:关");
                btnItemInvisible.setBackground(roundedBg(inv ? 0xFF0284C7 : 0xFF1E293B, 8, inv ? 0xFF7DD3FC : 0xFF475569));
            }
        } else {
            lblSelectedInfo.setText("拖动调整位置 · 点击选中按键");
            if (btnItemInvisible != null) {
                btnItemInvisible.setText("👻 隐形:关");
                btnItemInvisible.setBackground(roundedBg(0xFF1E293B, 8, 0xFF475569));
            }
        }
        if (btnGridSnap != null) btnGridSnap.setText(snapToGrid ? "⊞ 吸附:开" : "⊞ 吸附:关");
        if (btnGlobalScale != null) btnGlobalScale.setText(String.format(Locale.US, "全局:%d%%", Math.round(globalScale * 100)));
        if (btnGlobalAlpha != null) btnGlobalAlpha.setText(String.format(Locale.US, "透明:%d%%", Math.round(globalAlpha * 100)));
        if (btnCamSens != null) btnCamSens.setText(String.format(Locale.US, "视角:%.1fx", cameraSensitivity));
    }

    private void resizeSelected(float delta) {
        if (selectedItem == null) {
            Toast.makeText(getContext(), "请先点击选中一个虚拟按键", Toast.LENGTH_SHORT).show();
            return;
        }
        selectedItem.scale = Math.max(0.50f, Math.min(2.20f, selectedItem.scale + delta));
        VirtualButtonConfig.saveProfile(getContext(), currentProfile, items);
        rebuildViews();
        updateEditorLabels();
    }

    private void duplicateSelected() {
        if (selectedItem == null) {
            Toast.makeText(getContext(), "请先点击选中要复制的按键", Toast.LENGTH_SHORT).show();
            return;
        }
        ControlItem clone = selectedItem.duplicate();
        items.add(clone);
        selectedItem = clone;
        VirtualButtonConfig.saveProfile(getContext(), currentProfile, items);
        rebuildViews();
        updateEditorLabels();
        Toast.makeText(getContext(), "已复制按键 [" + clone.label + "]", Toast.LENGTH_SHORT).show();
    }

    private void deleteSelected() {
        if (selectedItem == null) return;
        items.remove(selectedItem);
        selectedItem = items.isEmpty() ? null : items.get(0);
        VirtualButtonConfig.saveProfile(getContext(), currentProfile, items);
        rebuildViews();
        updateEditorLabels();
    }

    private void showQuickAddDialog() {
        String[] choices = {
                "⌨ 键盘单键（支持长按 / 切换锁定 / 边按边瞄）",
                "⚡ 宏按键 / 组合键（支持连招延时 & 预设模板）",
                "🖱 鼠标按键（开火左键 / 开镜右键 / 滚轮 / 边按边瞄）",
                "🎥 独立视角滑动区（3D / FPS 丝滑滑屏转向）",
                "🕹 WASD 方向滑盘（支持上推自动疾跑 Shift）",
                "🎮 Xbox 手柄按键 / 模拟摇杆"
        };
        new AlertDialog.Builder(getContext())
                .setTitle("新增自定义虚拟控件")
                .setItems(choices, (d, which) -> {
                    ControlItem item;
                    switch (which) {
                        case 1:
                            item = new ControlItem(VirtualButtonConfig.TYPE_MACRO, "⚡新宏键", "CTRL+SHIFT+ESC",
                                    0.5f, 0.5f, 76, 40, 0xCC6D28D9, false, false, 1f);
                            break;
                        case 2:
                            item = new ControlItem(VirtualButtonConfig.TYPE_MOUSE, "开火", "MOUSE_L",
                                    0.5f, 0.5f, 62, 62, 0xCC0D9488, true, false, true, false, 1.0f);
                            break;
                        case 3:
                            item = new ControlItem(VirtualButtonConfig.TYPE_LOOK_PAD, "视角滑动区", "CAMERA_MOUSE",
                                    0.65f, 0.50f, 220, 150, 0x1814B8A6, false, false, 1.0f);
                            break;
                        case 4:
                            item = new ControlItem(VirtualButtonConfig.TYPE_WASD, "WASD", "WASD",
                                    0.20f, 0.65f, 144, 144, 0x990D1824, true, false, false, true, 1f);
                            break;
                        case 5:
                            item = new ControlItem(VirtualButtonConfig.TYPE_GP_BTN, "A", "A",
                                    0.5f, 0.5f, 50, 50, 0xCC16A34A, true, false, 1f);
                            break;
                        default:
                            item = new ControlItem(VirtualButtonConfig.TYPE_KEY, "Space", "SPACE",
                                    0.5f, 0.5f, 64, 44, 0xCC111C28, false, false, 1f);
                            break;
                    }
                    showEditControlDialog(item, true);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showEditControlDialog(ControlItem item, boolean isNew) {
        Context ctx = getContext();
        ScrollView sv = new ScrollView(ctx);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), dp(10));

        box.addView(makeDialogLabel(ctx, "按钮显示名称："));
        EditText etLabel = new EditText(ctx);
        etLabel.setText(item.label);
        box.addView(etLabel);

        box.addView(makeDialogLabel(ctx, "控件类型："));
        final String[] types = {
                VirtualButtonConfig.TYPE_KEY,
                VirtualButtonConfig.TYPE_MACRO,
                VirtualButtonConfig.TYPE_MOUSE,
                VirtualButtonConfig.TYPE_LOOK_PAD,
                VirtualButtonConfig.TYPE_WASD,
                VirtualButtonConfig.TYPE_GP_BTN,
                VirtualButtonConfig.TYPE_JOYSTICK_L,
                VirtualButtonConfig.TYPE_JOYSTICK_R
        };
        String[] typeNames = {
                "键盘单键 (KEY)",
                "宏按键 / 组合键 (MACRO)",
                "鼠标按键 (MOUSE)",
                "独立视角滑动区 (LOOK_PAD)",
                "WASD 顺滑方向盘 (WASD)",
                "Xbox 手柄按键 (GP_BTN)",
                "Xbox 左摇杆 (JOYSTICK_L)",
                "Xbox 右摇杆 (JOYSTICK_R)"
        };
        Spinner spType = new Spinner(ctx);
        spType.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, typeNames));
        for (int i = 0; i < types.length; i++) {
            if (types[i].equals(item.type)) { spType.setSelection(i); break; }
        }
        box.addView(spType);

        // Built-in Macro Quick Templates
        box.addView(makeDialogLabel(ctx, "快捷宏模板（点击一键填入）："));
        HorizontalScrollView tplScroll = new HorizontalScrollView(ctx);
        LinearLayout tplRow = new LinearLayout(ctx);
        tplRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] templates = {
                {"任务管理", "CTRL+SHIFT+ESC"},
                {"切窗 Alt+Tab", "ALT+TAB"},
                {"回桌面 Win+D", "WIN+D"},
                {"疾跑跳", "SHIFT+SPACE"},
                {"瞬镜开火", "MOUSE_R,WAIT:60,MOUSE_L"},
                {"技能连招", "E,WAIT:90,MOUSE_L,WAIT:110,MOUSE_L"},
                {"复制", "CTRL+C"},
                {"粘贴", "CTRL+V"}
        };
        EditText etAction = new EditText(ctx);
        etAction.setText(item.action);
        etAction.setInputType(InputType.TYPE_CLASS_TEXT);

        for (String[] t : templates) {
            Button tb = new Button(ctx);
            tb.setText(t[0]);
            tb.setAllCaps(false);
            tb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            tb.setMinWidth(0); tb.setMinimumWidth(0);
            tb.setPadding(dp(8), dp(4), dp(8), dp(4));
            tb.setOnClickListener(v -> {
                etLabel.setText(t[0]);
                etAction.setText(t[1]);
                spType.setSelection(1); // MACRO
            });
            tplRow.addView(tb);
        }
        tplScroll.addView(tplRow);
        box.addView(tplScroll);

        box.addView(makeDialogLabel(ctx, "按键值 / 宏序列（组合用 +，顺序用逗号，延时 WAIT:毫秒）："));
        box.addView(etAction);

        HorizontalScrollView chipScroll = new HorizontalScrollView(ctx);
        LinearLayout chipRow = new LinearLayout(ctx);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] helpers = {
                {"Ctrl+", "CTRL+"}, {"Alt+", "ALT+"}, {"Shift+", "SHIFT+"}, {"Win+", "WIN+"},
                {"Esc", "ESC"}, {"Tab", "TAB"}, {"Space", "SPACE"}, {"Enter", "ENTER"},
                {"E", "E"}, {"F", "F"}, {"Q", "Q"}, {"R", "R"}, {"C", "C"},
                {"左键", "MOUSE_L"}, {"右键", "MOUSE_R"}, {"延时80ms", ",WAIT:80,"}, {"清空", "__CLEAR__"}
        };
        for (String[] h : helpers) {
            Button cb = new Button(ctx);
            cb.setText(h[0]);
            cb.setAllCaps(false);
            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            cb.setMinWidth(0); cb.setMinimumWidth(0);
            cb.setPadding(dp(8), dp(4), dp(8), dp(4));
            cb.setOnClickListener(v -> {
                if ("__CLEAR__".equals(h[1])) {
                    etAction.setText("");
                } else {
                    String cur = etAction.getText().toString();
                    String tok = h[1];
                    if (tok.startsWith(",")) etAction.setText(cur + tok);
                    else if (cur.isEmpty() || cur.endsWith("+") || cur.endsWith(",")) etAction.setText(cur + tok);
                    else etAction.setText(cur + "," + tok);
                    etAction.setSelection(etAction.getText().length());
                }
            });
            chipRow.addView(cb);
        }
        chipScroll.addView(chipRow);
        box.addView(chipScroll);

        // Size scale slider (50% - 220%)
        TextView lblScale = makeDialogLabel(ctx, "按钮缩放：" + Math.round(item.scale * 100) + "%");
        box.addView(lblScale);
        SeekBar sbScale = new SeekBar(ctx);
        sbScale.setMax(170);
        sbScale.setProgress(Math.max(0, Math.min(170, Math.round((item.scale - 0.5f) * 100))));
        sbScale.setOnSeekBarChangeListener(new SimpleSeekListener(p -> lblScale.setText("按钮缩放：" + (50 + p) + "%")));
        box.addView(sbScale);

        // Independent per-button opacity slider (0% - 100%, supports complete invisibility)
        int initOpPct = Math.max(0, Math.min(100, Math.round(item.opacity * 100)));
        TextView lblOp = makeDialogLabel(ctx, initOpPct == 0
                ? "单独不透明度：0%（完全透明 · 游玩时隐形仍可触控）"
                : ("单独不透明度：" + initOpPct + "%"));
        box.addView(lblOp);
        SeekBar sbOp = new SeekBar(ctx);
        sbOp.setMax(100);
        sbOp.setProgress(initOpPct);
        sbOp.setOnSeekBarChangeListener(new SimpleSeekListener(p -> lblOp.setText(p == 0
                ? "单独不透明度：0%（完全透明 · 游玩时隐形仍可触控）"
                : ("单独不透明度：" + p + "%"))));
        box.addView(sbOp);

        LinearLayout opPresetRow = new LinearLayout(ctx);
        opPresetRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] opVals = { 0, 25, 50, 100 };
        String[] opLabels = { "完全透明 0%", "极淡 25%", "半透 50%", "清晰 100%" };
        for (int i = 0; i < opVals.length; i++) {
            final int val = opVals[i];
            Button pb = new Button(ctx);
            pb.setText(opLabels[i]);
            pb.setAllCaps(false);
            pb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            pb.setTextColor(val == 0 ? 0xFF0284C7 : 0xFF1E293B);
            pb.setMinWidth(0); pb.setMinimumWidth(0);
            pb.setMinHeight(0); pb.setMinimumHeight(0);
            pb.setPadding(dp(8), dp(5), dp(8), dp(5));
            pb.setOnClickListener(v -> sbOp.setProgress(val));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.rightMargin = dp(5);
            opPresetRow.addView(pb, plp);
        }
        box.addView(opPresetRow);

        // Sensitivity slider (for LOOK_PAD & aimOnDrag)
        TextView lblSens = makeDialogLabel(ctx, String.format(Locale.US, "滑动视角倍率（视角区 / 边按边瞄生效）：%.1fx", item.sensitivity));
        box.addView(lblSens);
        SeekBar sbSens = new SeekBar(ctx);
        sbSens.setMax(26);
        sbSens.setProgress(Math.max(0, Math.min(26, Math.round((item.sensitivity - 0.4f) * 10))));
        sbSens.setOnSeekBarChangeListener(new SimpleSeekListener(p ->
                lblSens.setText(String.format(Locale.US, "滑动视角倍率（视角区 / 边按边瞄生效）：%.1fx", (4 + p) / 10f))));
        box.addView(sbSens);

        CheckBox chkAimDrag = new CheckBox(ctx);
        chkAimDrag.setText("⌖ 边按边滑瞄准（按住开火/技能键时拖动拇指同步转视角）");
        chkAimDrag.setChecked(item.aimOnDrag);
        box.addView(chkAimDrag);

        CheckBox chkSprintLock = new CheckBox(ctx);
        chkSprintLock.setText("⚡ WASD 上推自动疾跑（滑盘推到顶部自动按住 Shift）");
        chkSprintLock.setChecked(item.sprintLock);
        box.addView(chkSprintLock);

        CheckBox chkToggle = new CheckBox(ctx);
        chkToggle.setText("🔒 点击切换锁定长按（例如一键自动疾跑 / 锁定修饰键）");
        chkToggle.setChecked(item.toggleMode);
        box.addView(chkToggle);

        CheckBox chkRound = new CheckBox(ctx);
        chkRound.setText("⭕ 使用圆形按钮外观");
        chkRound.setChecked(item.round);
        box.addView(chkRound);

        box.addView(makeDialogLabel(ctx, "按钮主题色："));
        final int[] chosenColor = { item.color };
        int[] palette = { 0xCC111C28, 0xCC0D9488, 0xCC0284C7, 0xCC6D28D9, 0xCCD97706, 0xCCDC2626, 0x1814B8A6 };
        String[] palNames = { "深墨", "青绿", "天蓝", "紫罗兰", "琥珀", "赤红", "隐透" };
        HorizontalScrollView colScroll = new HorizontalScrollView(ctx);
        LinearLayout colRow = new LinearLayout(ctx);
        colRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < palette.length; i++) {
            final int col = palette[i];
            Button cb = new Button(ctx);
            cb.setText(palNames[i]);
            cb.setTextColor(Color.WHITE);
            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            cb.setBackground(roundedBg(col, 8, 0xFFFFFFFF));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
            clp.rightMargin = dp(6);
            cb.setLayoutParams(clp);
            cb.setOnClickListener(v -> {
                chosenColor[0] = col;
                Toast.makeText(ctx, "已选择颜色", Toast.LENGTH_SHORT).show();
            });
            colRow.addView(cb);
        }
        colScroll.addView(colRow);
        box.addView(colScroll);

        sv.addView(box);
        new AlertDialog.Builder(ctx)
                .setTitle(isNew ? "配置新增虚拟控件" : "自定义按键 / 宏属性")
                .setView(sv)
                .setPositiveButton("确定", (d, w) -> {
                    item.label = etLabel.getText().toString().trim();
                    if (item.label.isEmpty()) item.label = "Key";
                    item.type = types[spType.getSelectedItemPosition()];
                    item.action = etAction.getText().toString().trim();
                    item.scale = (50 + sbScale.getProgress()) / 100f;
                    item.opacity = sbOp.getProgress() / 100f;
                    item.sensitivity = (4 + sbSens.getProgress()) / 10f;
                    item.aimOnDrag = chkAimDrag.isChecked();
                    item.sprintLock = chkSprintLock.isChecked();
                    item.toggleMode = chkToggle.isChecked();
                    item.round = chkRound.isChecked();
                    item.color = chosenColor[0];
                    if (isNew) items.add(item);
                    selectedItem = item;
                    VirtualButtonConfig.saveProfile(ctx, currentProfile, items);
                    rebuildViews();
                    updateEditorLabels();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        interface OnChange { void onChange(int p); }
        private final OnChange cb;
        SimpleSeekListener(OnChange cb) { this.cb = cb; }
        @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) { cb.onChange(p); }
        @Override public void onStartTrackingTouch(SeekBar seekBar) {}
        @Override public void onStopTrackingTouch(SeekBar seekBar) {}
    }

    private TextView makeDialogLabel(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(0, dp(8), 0, dp(2));
        return tv;
    }

    private GradientDrawable roundedBg(int color, int radiusDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        gd.setStroke(dp(1), strokeColor);
        return gd;
    }

    private int dp(float v) {
        return DisplayScaleHelper.dp(getContext(), v);
    }

    private float dpf(float v) {
        return DisplayScaleHelper.dpf(getContext(), v);
    }

    // ==================== Edit Grid Background ====================

    private class EditGridCanvas extends FrameLayout {
        private final Paint gridPaint = new Paint();

        EditGridCanvas(Context ctx) {
            super(ctx);
            setWillNotDraw(false);
            gridPaint.setColor(0x282DD4BF);
            gridPaint.setStrokeWidth(1.5f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!editMode || !snapToGrid) return;
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            int cols = 10;
            int rows = 8;
            for (int i = 1; i < cols; i++) {
                float x = (w * i) / (float) cols;
                canvas.drawLine(x, 0, x, h, gridPaint);
            }
            for (int j = 1; j < rows; j++) {
                float y = (h * j) / (float) rows;
                canvas.drawLine(0, y, w, y, gridPaint);
            }
        }
    }

    // ==================== Custom Multi-Touch Sub-Views ====================

    private interface SelectableControlView {
        void setSelectedHighlight(boolean selected);
    }

    /**
     * Smooth 8-direction WASD slide wheel with true multi-touch activePointerId tracking
     * + optional Push-Top Sprint Lock (auto-holds Shift when dragged to top rim!).
     */
    private class WasdWheelView extends View implements SelectableControlView {
        private final ControlItem item;
        private boolean selected;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int activePointerId = MotionEvent.INVALID_POINTER_ID;
        private float normX = 0f, normY = 0f;
        private boolean wDown, aDown, sDown, dDown, sprintAutoDown;

        WasdWheelView(Context ctx, ControlItem item, boolean selected) {
            super(ctx);
            this.item = item;
            this.selected = selected;
            txtPaint.setTextAlign(Paint.Align.CENTER);
            txtPaint.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override
        public void setSelectedHighlight(boolean sel) {
            this.selected = sel;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(cx, cy) - 5f;
            float knobR = r * 0.34f;
            float travel = r - knobR;

            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setColor(item.color);
            canvas.drawCircle(cx, cy, r, bgPaint);

            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setPathEffect(editMode && isFullyInvisible(item) ? new DashPathEffect(new float[]{12f, 8f}, 0f) : null);
            ringPaint.setStrokeWidth(selected ? 6f : (sprintAutoDown ? 5f : 2.8f));
            ringPaint.setColor(selected ? 0xFF38BDF8 : (sprintAutoDown ? 0xFFFACC15 : 0xAA94A3B8));
            canvas.drawCircle(cx, cy, r, ringPaint);
            if (editMode && isFullyInvisible(item)) {
                txtPaint.setTextSize(r * 0.20f);
                txtPaint.setColor(0xFF7DD3FC);
                canvas.drawText("隐形", cx, cy + r * 0.08f, txtPaint);
            }

            txtPaint.setTextSize(r * 0.22f);
            txtPaint.setColor(sprintAutoDown ? 0xFFFACC15 : (wDown ? 0xFF2DD4BF : 0xCCFFFFFF));
            canvas.drawText(sprintAutoDown ? "⚡W" : "W", cx, cy - r * 0.58f, txtPaint);
            txtPaint.setColor(sDown ? 0xFF2DD4BF : 0xCCFFFFFF);
            canvas.drawText("S", cx, cy + r * 0.76f, txtPaint);
            txtPaint.setColor(aDown ? 0xFF2DD4BF : 0xCCFFFFFF);
            canvas.drawText("A", cx - r * 0.66f, cy + r * 0.08f, txtPaint);
            txtPaint.setColor(dDown ? 0xFF2DD4BF : 0xCCFFFFFF);
            canvas.drawText("D", cx + r * 0.66f, cy + r * 0.08f, txtPaint);

            knobPaint.setStyle(Paint.Style.FILL);
            knobPaint.setColor(sprintAutoDown ? 0xEEFACC15 : ((wDown || aDown || sDown || dDown) ? 0xEE14B8A6 : 0xAA64748B));
            canvas.drawCircle(cx + normX * travel, cy + normY * travel, knobR, knobPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            // Pass through cleanly to bgTouchReceiver when 3D Camera Control is enabled so both never conflict!
            if (editMode || (cam3dConfig != null && cam3dConfig.enabled)) return false;
            int act = ev.getActionMasked();
            switch (act) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    ViewParent vp = getParent();
                    if (vp != null) vp.requestDisallowInterceptTouchEvent(true);
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.getActionIndex();
                        activePointerId = ev.getPointerId(idx);
                        DisplayScaleHelper.vibrateTick(this, getContext(), false);
                        updateFromPointer(ev.getX(idx), ev.getY(idx));
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.findPointerIndex(activePointerId);
                        if (idx >= 0) updateFromPointer(ev.getX(idx), ev.getY(idx));
                        else resetWheel();
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    int upIdx = ev.getActionIndex();
                    if (ev.getPointerId(upIdx) == activePointerId) {
                        resetWheel();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    resetWheel();
                    return true;
                }
            }
            return true;
        }

        private void updateFromPointer(float px, float py) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float maxR = Math.max(1f, Math.min(cx, cy) * 0.66f);
            float dx = px - cx;
            float dy = py - cy;
            float dist = (float) Math.hypot(dx, dy);
            float rawRatio = dist / maxR;
            if (dist > maxR) { dx = dx / dist * maxR; dy = dy / dist * maxR; }
            normX = dx / maxR;
            normY = dy / maxR;
            float dead = 0.20f;
            boolean wantW = normY < -dead;
            boolean wantA = normX < -dead;
            boolean wantS = normY > dead;
            boolean wantD = normX > dead;
            boolean wantSprint = item.sprintLock && wantW && rawRatio > 0.90f && Math.abs(normX) < 0.65f;
            updateDirKeys(wantW, wantA, wantS, wantD, wantSprint);
            invalidate();
        }

        private void resetWheel() {
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            normX = 0f; normY = 0f;
            updateDirKeys(false, false, false, false, false);
            invalidate();
        }

        private void updateDirKeys(boolean w, boolean a, boolean s, boolean d, boolean sprint) {
            if (sprint != sprintAutoDown) {
                sprintAutoDown = sprint;
                if (sprint) DisplayScaleHelper.vibrateTick(this, getContext(), false);
                syncKey((short) 0x10, sprint);
            }
            if (w != wDown) { wDown = w; syncKey((short) 0x57, w); }
            if (a != aDown) { aDown = a; syncKey((short) 0x41, a); }
            if (s != sDown) { sDown = s; syncKey((short) 0x53, s); }
            if (d != dDown) { dDown = d; syncKey((short) 0x44, d); }
        }

        private void syncKey(short vk, boolean down) {
            if (down) { heldKeys.add(vk); sendKeyWithActiveModifiers(vk, true); }
            else { heldKeys.remove(vk); sendKeyRaw(vk, false, collectActiveModifierMask()); }
        }
    }

    /**
     * Dedicated ultra-clean Camera Look-Slide Pad (invisible clutter-free in play mode, clear dashed guide in edit mode).
     */
    private class CameraLookPadView extends View implements SelectableControlView {
        private final ControlItem item;
        private boolean selected;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int activePointerId = MotionEvent.INVALID_POINTER_ID;
        private float lastX, lastY, downX, downY;
        private float remX = 0f, remY = 0f;
        private long downTimeMs = 0L;
        private Runnable pendingTapUp = null;

        CameraLookPadView(Context ctx, ControlItem item, boolean selected) {
            super(ctx);
            this.item = item;
            this.selected = selected;
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setPathEffect(new DashPathEffect(new float[]{12f, 8f}, 0f));
            txtPaint.setTextAlign(Paint.Align.CENTER);
            txtPaint.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override
        public void setSelectedHighlight(boolean sel) {
            this.selected = sel;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float rad = dp(14);
            if (!editMode) {
                // Ultra-clean faint corner hint in gameplay so crosshair & game visuals stay crystal clear
                fillPaint.setStyle(Paint.Style.FILL);
                fillPaint.setColor(item.color);
                canvas.drawRoundRect(2, 2, getWidth() - 2, getHeight() - 2, rad, rad, fillPaint);
                return;
            }
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(0x4414B8A6);
            canvas.drawRoundRect(2, 2, getWidth() - 2, getHeight() - 2, rad, rad, fillPaint);

            borderPaint.setStrokeWidth(selected ? 6f : 2.5f);
            borderPaint.setColor(selected ? 0xFF2DD4BF : 0xCC5EEAD4);
            canvas.drawRoundRect(3, 3, getWidth() - 3, getHeight() - 3, rad, rad, borderPaint);

            txtPaint.setColor(0xEEFFFFFF);
            txtPaint.setTextSize(dpf(12));
            String caption = item.label + String.format(Locale.US, " (%.1fx)", item.sensitivity * cameraSensitivity)
                    + (isFullyInvisible(item) ? " · 隐形" : "");
            canvas.drawText(caption, getWidth() * 0.5f, getHeight() * 0.5f + dpf(4), txtPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            // Pass through cleanly to bgTouchReceiver when 3D Camera Control is enabled so both never conflict!
            if (editMode || (cam3dConfig != null && cam3dConfig.enabled)) return false;
            int act = ev.getActionMasked();
            switch (act) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    ViewParent vp = getParent();
                    if (vp != null) vp.requestDisallowInterceptTouchEvent(true);
                    if (pendingTapUp != null) {
                        mainHandler.removeCallbacks(pendingTapUp);
                        pendingTapUp = null;
                        if (streamActive) StreamInputRouter.sendMouseButton((byte) 0x08, (byte) 0x01);
                    }
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.getActionIndex();
                        activePointerId = ev.getPointerId(idx);
                        lastX = ev.getX(idx);
                        lastY = ev.getY(idx);
                        downX = lastX;
                        downY = lastY;
                        remX = 0f; remY = 0f;
                        downTimeMs = System.currentTimeMillis();
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.findPointerIndex(activePointerId);
                        if (idx >= 0 && streamActive) {
                            float x = ev.getX(idx);
                            float y = ev.getY(idx);
                            float sens = Math.max(0.4f, item.sensitivity) * cameraSensitivity;
                            remX += (x - lastX) * sens;
                            remY += (y - lastY) * sens;
                            lastX = x;
                            lastY = y;
                            int ix = Math.round(remX);
                            int iy = Math.round(remY);
                            if (ix != 0 || iy != 0) {
                                remX -= ix;
                                remY -= iy;
                                StreamInputRouter.sendMouseMove(
                                        (short) Math.max(-32000, Math.min(32000, ix)),
                                        (short) Math.max(-32000, Math.min(32000, iy)));
                            }
                        } else if (idx < 0) {
                            activePointerId = MotionEvent.INVALID_POINTER_ID;
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    int upIdx = ev.getActionIndex();
                    if (ev.getPointerId(upIdx) == activePointerId) {
                        handleTapIfQuick(ev.getX(upIdx), ev.getY(upIdx));
                        activePointerId = MotionEvent.INVALID_POINTER_ID;
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    int idx = ev.findPointerIndex(activePointerId);
                    if (act == MotionEvent.ACTION_UP && idx >= 0) {
                        handleTapIfQuick(ev.getX(idx), ev.getY(idx));
                    }
                    activePointerId = MotionEvent.INVALID_POINTER_ID;
                    return true;
                }
            }
            return true;
        }

        private void handleTapIfQuick(float ex, float ey) {
            if (!streamActive) return;
            long dt = System.currentTimeMillis() - downTimeMs;
            float dist = (float) Math.hypot(ex - downX, ey - downY);
            if (dt < 180 && dist < dp(10)) {
                if (pendingTapUp != null) {
                    mainHandler.removeCallbacks(pendingTapUp);
                    pendingTapUp = null;
                }
                StreamInputRouter.sendMouseButton((byte) 0x07, (byte) 0x01);
                pendingTapUp = () -> {
                    pendingTapUp = null;
                    if (streamActive) StreamInputRouter.sendMouseButton((byte) 0x08, (byte) 0x01);
                };
                mainHandler.postDelayed(pendingTapUp, 55);
            }
        }
    }

    private interface StickListener {
        void onMove(short x, short y);
    }

    /**
     * True multi-touch analog Xbox virtual joystick with activePointerId isolation.
     */
    private class VirtualJoystickView extends View implements SelectableControlView {
        private final ControlItem item;
        private boolean selected;
        private final StickListener listener;
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int activePointerId = MotionEvent.INVALID_POINTER_ID;
        private float normX = 0f, normY = 0f;

        VirtualJoystickView(Context ctx, ControlItem item, boolean selected, StickListener listener) {
            super(ctx);
            this.item = item;
            this.selected = selected;
            this.listener = listener;
            knobPaint.setColor(0xDD14B8A6);
            knobPaint.setStyle(Paint.Style.FILL);
            textPaint.setColor(0xEEFFFFFF);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override
        public void setSelectedHighlight(boolean sel) {
            this.selected = sel;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float outerR = Math.min(cx, cy) - 4f;
            float knobR = outerR * 0.36f;
            float maxTravel = outerR - knobR;

            ringPaint.setStyle(Paint.Style.FILL);
            ringPaint.setColor(item.color);
            canvas.drawCircle(cx, cy, outerR, ringPaint);

            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setPathEffect(editMode && isFullyInvisible(item) ? new DashPathEffect(new float[]{12f, 8f}, 0f) : null);
            ringPaint.setStrokeWidth(selected ? 6f : 3f);
            ringPaint.setColor(selected ? 0xFF38BDF8 : 0xAA64748B);
            canvas.drawCircle(cx, cy, outerR, ringPaint);

            float kx = cx + normX * maxTravel;
            float ky = cy + normY * maxTravel;
            canvas.drawCircle(kx, ky, knobR, knobPaint);

            textPaint.setTextSize(knobR * 0.7f);
            canvas.drawText(editMode && isFullyInvisible(item) ? (item.label + "·隐") : item.label, kx, ky + knobR * 0.25f, textPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            // Pass through cleanly to bgTouchReceiver when 3D Camera Control is enabled so both never conflict!
            if (editMode || (cam3dConfig != null && cam3dConfig.enabled)) return false;
            int act = ev.getActionMasked();
            switch (act) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    ViewParent vp = getParent();
                    if (vp != null) vp.requestDisallowInterceptTouchEvent(true);
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.getActionIndex();
                        activePointerId = ev.getPointerId(idx);
                        DisplayScaleHelper.vibrateTick(this, getContext(), false);
                        updateStick(ev.getX(idx), ev.getY(idx));
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.findPointerIndex(activePointerId);
                        if (idx >= 0) updateStick(ev.getX(idx), ev.getY(idx));
                        else resetStick();
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    int upIdx = ev.getActionIndex();
                    if (ev.getPointerId(upIdx) == activePointerId) {
                        resetStick();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    resetStick();
                    return true;
                }
            }
            return true;
        }

        private void updateStick(float px, float py) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float maxR = Math.max(1f, Math.min(cx, cy) * 0.64f);
            float dx = px - cx;
            float dy = py - cy;
            float dist = (float) Math.hypot(dx, dy);
            if (dist > maxR) { dx = dx / dist * maxR; dy = dy / dist * maxR; }
            normX = dx / maxR;
            normY = dy / maxR;
            short sx = (short) Math.max(-32767, Math.min(32767, Math.round(normX * 32767f)));
            short sy = (short) Math.max(-32767, Math.min(32767, Math.round(-normY * 32767f)));
            listener.onMove(sx, sy);
            invalidate();
        }

        private void resetStick() {
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            normX = 0f; normY = 0f;
            listener.onMove((short) 0, (short) 0);
            invalidate();
        }
    }
}
