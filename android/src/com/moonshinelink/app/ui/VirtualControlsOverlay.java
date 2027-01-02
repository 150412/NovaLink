package com.moonshinelink.app.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.limelight.nvstream.jni.MoonBridge;
import com.moonshinelink.app.net.StreamInputRouter;
import com.moonshinelink.app.ui.VirtualButtonConfig.ControlItem;
import com.moonshinelink.app.ui.VirtualButtonConfig.FolderSubItem;
import com.moonshinelink.app.ui.VirtualButtonConfig.KeymapScheme;
import com.moonshinelink.app.ui.VirtualButtonConfig.MacroStep;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * UU-Remote-grade customizable multi-touch Virtual Controls Overlay:
 * - Unlimited schemes + Official Game Library + Share Codes (NLK1:...)
 * - Wheel Folder (<=6 radial sectors, hold-slide-release or tap-to-open) & List Folder (<=10 2x5 grid)
 * - Structured Visual Macro Engine (Click/Down/Up/Wait + Single/HoldLoop/ToggleLoop)
 * - 4 Trigger Modes (Normal Hold, Toggle Lock, Rapid-Fire 2..20Hz, Trigger-on-Release)
 * - UU Function Keys: Hide All, Magnifier 2x (hold+drag pan), Right-Click Mode, Soft Keyboard, Screen Tap
 * - Scroll Bar strip, Dynamic/Arrows WASD Wheel, Aim-on-Drag, 0% Single-Button Complete Transparency
 * - Auto-hide virtual keys smoothly when PC cursor unlocks in 3D Camera Control mode
 */
public class VirtualControlsOverlay extends FrameLayout {
    // Standard Moonlight / XInput button bitmasks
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

    public interface OnFunctionActionListener {
        void onOpenSoftKeyboard();
        void onMagnifierChanged(boolean active, float normX, float normY);
        void onRightClickModeChanged(boolean active);
        void onScreenTap(float normX, float normY, boolean rightClick, boolean down);
        default void onSchemeChanged(KeymapScheme scheme) {}
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService macroExec = Executors.newCachedThreadPool();

    private int currentProfile = VirtualButtonConfig.PROFILE_OFF;
    private KeymapScheme activeScheme = null;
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
    private OnFunctionActionListener functionListener;

    // Visibility states
    private boolean manualHideAll = false;
    private boolean autoHiddenByCursor = false;
    private boolean rightClickModeActive = false;

    // Alignment guides while dragging
    private float guideAlignX = -1f;
    private float guideAlignY = -1f;

    private final EditGridCanvas controlsCanvas;
    private final View bgTouchReceiver;
    private final FrameLayout folderPopupLayer;
    private View activeFolderPopup = null;
    private String activeListFolderId = null;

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
    private Button btnGridSnap;

    private static boolean isFullyInvisible(ControlItem item) {
        return item != null && item.opacity <= 0.005f;
    }

    // Live runtime pressed state for clean release
    private final Set<Short> heldKeys = new HashSet<>();
    private final Set<Byte> heldMouseButtons = new HashSet<>();
    private final Map<String, Boolean> toggledItems = new HashMap<>();
    private final Map<String, View> itemViews = new HashMap<>();
    private final Map<String, Runnable> activeRapidRunnables = new HashMap<>();
    private final Map<String, AtomicBoolean> activeMacroLoops = new ConcurrentHashMap<>();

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

        // Unclipped overlay layer for Wheel Folder radial menus & List Folder 2x5 panels
        folderPopupLayer = new FrameLayout(context);
        folderPopupLayer.setClipChildren(false);
        folderPopupLayer.setClipToPadding(false);
        addView(folderPopupLayer, new FrameLayout.LayoutParams(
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

    public void setOnFunctionActionListener(OnFunctionActionListener l) {
        this.functionListener = l;
    }

    public void setBackgroundTouchListener(View.OnTouchListener l) {
        this.backgroundTouchListener = l;
    }

    public void setStreamActive(boolean active) {
        this.streamActive = active;
        if (active && hasGamepadControl()) {
            ensureGamepadArrival();
        }
    }

    public int getProfile() {
        return currentProfile;
    }

    public String getActiveSchemeName() {
        if (currentProfile == VirtualButtonConfig.PROFILE_OFF) return "已关闭";
        if (activeScheme != null && activeScheme.name != null && !activeScheme.name.isEmpty()) {
            return activeScheme.name;
        }
        return VirtualButtonConfig.loadProfileCustomName(getContext(), currentProfile);
    }

    public KeymapScheme getActiveScheme() {
        return activeScheme;
    }

    public String getProfileLabel() {
        if (activeScheme != null && currentProfile != VirtualButtonConfig.PROFILE_OFF) {
            return "⌨ " + activeScheme.name;
        }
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

    /**
     * Applies a UU-style KeymapScheme (from My Schemes or Official Library) immediately!
     */
    public void applyScheme(KeymapScheme scheme) {
        if (scheme == null) return;
        releaseAll();
        dismissFolderPopup();
        manualHideAll = false;
        autoHiddenByCursor = false;
        activeScheme = scheme;
        activeScheme.official = false;
        currentProfile = VirtualButtonConfig.PROFILE_CUSTOM;
        items = VirtualButtonConfig.deepCopyList(scheme.items);
        if (scheme.cam3d != null) {
            cam3dConfig = scheme.cam3d.copy();
            VirtualButtonConfig.saveCam3dConfig(getContext(), cam3dConfig);
            cameraSensitivity = (cam3dConfig.sensX + cam3dConfig.sensY) * 0.5f;
            VirtualButtonConfig.saveCameraSensitivity(getContext(), cameraSensitivity);
            if (stateListener != null) stateListener.onCam3dConfigChanged(cam3dConfig);
        }
        VirtualButtonConfig.upsertUserScheme(getContext(), activeScheme);
        VirtualButtonConfig.saveActiveSchemeId(getContext(), activeScheme.id);
        if (hasGamepadControl() && streamActive) ensureGamepadArrival();
        selectedItem = null;
        rebuildViews();
        updateEditorLabels();
        if (stateListener != null) {
            stateListener.onProfileChanged(currentProfile, hasGamingMovementControl());
        }
        if (functionListener != null) {
            functionListener.onSchemeChanged(scheme);
        }
    }

    public void setProfile(int profile) {
        // CRITICAL: If turning OFF or switching profiles while still editing, flush current edits BEFORE clearing items!
        if (editMode && currentProfile != VirtualButtonConfig.PROFILE_OFF) {
            persistCurrentLayout();
        }
        releaseAll();
        dismissFolderPopup();
        manualHideAll = false;
        autoHiddenByCursor = false;
        currentProfile = Math.max(0, Math.min(VirtualButtonConfig.PROFILE_COUNT - 1, profile));
        selectedItem = null;
        if (currentProfile == VirtualButtonConfig.PROFILE_OFF) {
            // CRITICAL BUG FIX: MUST clear activeScheme BEFORE clearing items & exiting editMode!
            // Previously activeScheme stayed non-null, items became [], and setEditMode(false) called
            // persistCurrentLayout() which OVERWROTE the user's saved scheme on disk with 0 buttons!
            activeScheme = null;
            items = new ArrayList<>();
            if (editMode) {
                editMode = false;
                editSnapshot = null;
                guideAlignX = -1f;
                guideAlignY = -1f;
                editorTopWrap.setVisibility(GONE);
                editorDock.setVisibility(GONE);
                controlsCanvas.invalidate();
                if (stateListener != null) stateListener.onEditModeChanged(false);
            }
        } else {
            // If user had an active UU scheme and turned keymap back ON via PROFILE_CUSTOM, restore it durably!
            String savedSchemeId = VirtualButtonConfig.loadActiveSchemeId(getContext());
            KeymapScheme saved = (currentProfile == VirtualButtonConfig.PROFILE_CUSTOM && !savedSchemeId.isEmpty())
                    ? VirtualButtonConfig.findSchemeById(getContext(), savedSchemeId) : null;
            if (saved == null && currentProfile == VirtualButtonConfig.PROFILE_CUSTOM) {
                List<KeymapScheme> mine = VirtualButtonConfig.loadUserSchemes(getContext());
                if (!mine.isEmpty()) {
                    saved = mine.get(0);
                    VirtualButtonConfig.saveActiveSchemeId(getContext(), saved.id);
                }
            }
            if (saved != null) {
                activeScheme = saved;
                items = VirtualButtonConfig.deepCopyList(saved.items);
                if (saved.cam3d != null) {
                    cam3dConfig = saved.cam3d.copy();
                    VirtualButtonConfig.saveCam3dConfig(getContext(), cam3dConfig);
                    if (stateListener != null) stateListener.onCam3dConfigChanged(cam3dConfig);
                }
            } else {
                activeScheme = null;
                items = VirtualButtonConfig.loadProfile(getContext(), currentProfile);
            }
            if (hasGamepadControl() && streamActive) {
                ensureGamepadArrival();
            }
        }
        rebuildViews();
        updateEditorLabels();
        if (stateListener != null) {
            stateListener.onProfileChanged(currentProfile, hasGamingMovementControl());
        }
    }

    /**
     * Smoothly auto-hides virtual keys when PC cursor is unlocked (e.g. inventory/menu open in 3D game).
     * Leaves bgTouchReceiver completely intact so pointer/trackpad interaction works immediately!
     */
    public void setAutoHiddenByCursor(boolean hidden) {
        if (this.autoHiddenByCursor == hidden) return;
        this.autoHiddenByCursor = hidden;
        if (editMode) return;
        if (hidden) {
            releaseAll();
            dismissFolderPopup();
        }
        applyControlVisibilityState();
    }

    private void applyControlVisibilityState() {
        for (ControlItem it : items) {
            View v = itemViews.get(it.id);
            if (v == null) continue;
            boolean isHideKey = VirtualButtonConfig.TYPE_FUNC.equals(it.type)
                    && VirtualButtonConfig.FUNC_HIDE_ALL.equals(it.action);
            if (autoHiddenByCursor) {
                v.setVisibility(GONE);
            } else if (manualHideAll && !isHideKey) {
                v.setVisibility(GONE);
            } else {
                v.setVisibility(VISIBLE);
                if (manualHideAll && isHideKey) {
                    v.setAlpha(0.35f);
                } else {
                    float eff = editMode
                            ? (isFullyInvisible(it) ? 0.68f : Math.max(0.85f, globalAlpha * it.opacity))
                            : (isFullyInvisible(it) ? 0.0f : Math.max(0.0f, Math.min(1.0f, globalAlpha * it.opacity)));
                    v.setAlpha(eff);
                }
            }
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

    private boolean hasGamepadControl() {
        if (currentProfile == VirtualButtonConfig.PROFILE_GAMEPAD) return true;
        for (ControlItem it : items) {
            if (VirtualButtonConfig.TYPE_GP_BTN.equals(it.type)
                    || VirtualButtonConfig.TYPE_JOYSTICK_L.equals(it.type)
                    || VirtualButtonConfig.TYPE_JOYSTICK_R.equals(it.type)) {
                return true;
            }
        }
        return false;
    }

    public VirtualButtonConfig.Cam3dConfig getCam3dConfig() {
        return cam3dConfig;
    }

    public void openSchemeManager() {
        String curId = activeScheme != null ? activeScheme.id : VirtualButtonConfig.loadActiveSchemeId(getContext());
        showStudioModal(VirtualKeySchemeModal.buildSchemeManager(getContext(), curId, new VirtualKeySchemeModal.OnSchemeSelected() {
            @Override
            public void onApply(KeymapScheme scheme) {
                dismissStudioModal();
                applyScheme(scheme);
                Toast.makeText(getContext(), "已应用方案：" + scheme.name, Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onEdit(KeymapScheme scheme) {
                dismissStudioModal();
                applyScheme(scheme);
                setEditMode(true);
            }
        }, this::dismissStudioModal));
    }

    public void openCam3dSettings() {
        showStudioModal(VirtualKeyStudioModal.buildCam3dSettings(getContext(), cam3dConfig, cfg -> {
            VirtualButtonConfig.saveCam3dConfig(getContext(), cfg);
            if (activeScheme != null) {
                activeScheme.cam3d = cfg.copy();
                VirtualButtonConfig.upsertUserScheme(getContext(), activeScheme);
            }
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
        if (activeFolderPopup != null) {
            dismissFolderPopup();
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
        modal.setTranslationY(dp(20));
        modal.animate().withLayer().alpha(1f).translationY(0f).setDuration(200)
                .setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)).start();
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
            closing.animate().withLayer().alpha(0f).translationY(dp(16)).setDuration(145)
                    .setInterpolator(new android.view.animation.PathInterpolator(0.4f, 0.0f, 1.0f, 1.0f))
                    .withEndAction(() -> removeView(closing)).start();
        }
    }

    private void dismissFolderPopup() {
        if (activeFolderPopup != null) {
            folderPopupLayer.removeView(activeFolderPopup);
            activeFolderPopup = null;
        }
        activeListFolderId = null;
    }

    public void persistCurrentLayout() {
        // Hard safety guard: NEVER persist when virtual controls are turned OFF!
        if (currentProfile == VirtualButtonConfig.PROFILE_OFF) return;
        if (activeScheme != null) {
            activeScheme.items = VirtualButtonConfig.deepCopyList(items);
            if (cam3dConfig != null) activeScheme.cam3d = cam3dConfig.copy();
            VirtualButtonConfig.upsertUserScheme(getContext(), activeScheme);
            VirtualButtonConfig.saveActiveSchemeId(getContext(), activeScheme.id);
        } else {
            VirtualButtonConfig.saveProfile(getContext(), currentProfile, items);
        }
    }

    public void refreshLayoutPositions() {
        post(this::repositionViewsInPlace);
    }

    public void setEditMode(boolean editing) {
        if (editing && currentProfile == VirtualButtonConfig.PROFILE_OFF) {
            String savedId = VirtualButtonConfig.loadActiveSchemeId(getContext());
            KeymapScheme saved = !savedId.isEmpty() ? VirtualButtonConfig.findSchemeById(getContext(), savedId) : null;
            if (saved != null) {
                applyScheme(saved);
            } else {
                List<KeymapScheme> mine = VirtualButtonConfig.loadUserSchemes(getContext());
                if (!mine.isEmpty()) {
                    applyScheme(mine.get(0));
                } else {
                    setProfile(VirtualButtonConfig.PROFILE_FPS);
                }
            }
        }
        dismissStudioModal();
        dismissFolderPopup();
        releaseAll();
        manualHideAll = false;
        autoHiddenByCursor = false;
        boolean wasEditing = this.editMode;
        this.editMode = editing;
        guideAlignX = -1f;
        guideAlignY = -1f;
        if (!editing) {
            selectedItem = null;
            editSnapshot = null;
            if (wasEditing && currentProfile != VirtualButtonConfig.PROFILE_OFF) {
                persistCurrentLayout();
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

    public void destroy() {
        releaseAll();
        mainHandler.removeCallbacksAndMessages(null);
        try { macroExec.shutdownNow(); } catch (Throwable ignored) {}
    }

    public void releaseAll() {
        // Cancel all pending delayed tap-ups and rapid-fire timers
        mainHandler.removeCallbacksAndMessages(null);
        activeRapidRunnables.clear();

        // Cancel all running macro loops
        for (AtomicBoolean flag : activeMacroLoops.values()) {
            flag.set(false);
        }
        activeMacroLoops.clear();

        // Reset function modes
        if (rightClickModeActive) {
            rightClickModeActive = false;
            if (functionListener != null) functionListener.onRightClickModeChanged(false);
        }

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

        // Render LOOK_PAD first (bottom z-order)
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
        if (!editMode) {
            applyControlVisibilityState();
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
        if (VirtualButtonConfig.TYPE_SCROLL_BAR.equals(item.type)) {
            return new ScrollBarView(ctx, item, isSelected);
        }
        if (VirtualButtonConfig.TYPE_WHEEL_FOLDER.equals(item.type)) {
            return new WheelFolderView(ctx, item, isSelected);
        }
        if (VirtualButtonConfig.TYPE_LIST_FOLDER.equals(item.type)) {
            return new ListFolderView(ctx, item, isSelected);
        }
        if (VirtualButtonConfig.TYPE_JOYSTICK_L.equals(item.type) || VirtualButtonConfig.TYPE_JOYSTICK_R.equals(item.type)) {
            boolean isLeft = VirtualButtonConfig.TYPE_JOYSTICK_L.equals(item.type);
            return new VirtualJoystickView(ctx, item, isSelected, (x, y) -> {
                if (isLeft) { gpLeftX = x; gpLeftY = y; } else { gpRightX = x; gpRightY = y; }
                pushGamepadState();
            });
        }

        // Standard button view for KEY / MOUSE / COMBO / MACRO / GP_BTN / FUNC / SCREEN_TAP
        TextView tv = new TextView(ctx);
        String display = item.label;
        if (editMode) {
            StringBuilder badge = new StringBuilder();
            if (isFullyInvisible(item)) badge.append("隐形 ");
            if (item.aimOnDrag) badge.append("⌖ ");
            int tm = item.effectiveTriggerMode();
            if (tm == VirtualButtonConfig.TRIGGER_RAPID_FIRE) badge.append("连发");
            else if (tm == VirtualButtonConfig.TRIGGER_TOGGLE) badge.append("锁");
            else if (tm == VirtualButtonConfig.TRIGGER_ON_RELEASE) badge.append("抬");
            if (badge.length() > 0) display = item.label + "\n" + badge.toString().trim();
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
        String iconHint = (item.label != null ? item.label : "") + " " + (item.action != null ? item.action : "");
        boolean showIcon = item.round && !editMode && LiquidDropletBar.CrystalDropletDrawable.hasVectorIcon(item.label)
                || (item.round && !editMode && LiquidDropletBar.CrystalDropletDrawable.hasVectorIcon(item.action));
        String resolvedIconKey = LiquidDropletBar.CrystalDropletDrawable.hasVectorIcon(item.label)
                ? item.label
                : (LiquidDropletBar.CrystalDropletDrawable.hasVectorIcon(item.action) ? item.action : "");

        tv.setBackground(new LiquidDropletBar.CrystalDropletDrawable(
                item.round, active && !ghost, selected, ghost, item.color, showIcon ? resolvedIconKey : ""));
        if (showIcon) {
            tv.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            tv.setPadding(dp(4), dp(2), dp(4), dp(7));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(8.5f, Math.min(12.2f, 9.8f * item.scale * globalScale)));
        } else {
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(4), dp(2), dp(4), dp(2));
        }
        tv.setShadowLayer(dp(2f), 0f, dp(1f), active ? 0x00000000 : 0xAA000000);
        tv.setTextColor(active && !ghost ? 0xFF042F2E : 0xF5FFFFFF);
    }

    // ==================== Play-Mode Multi-Touch, 4 Trigger Modes, Macro & UU Function Keys ====================

    private void attachPlayTouchHandler(TextView tv, ControlItem item) {
        final int[] activePid = { MotionEvent.INVALID_POINTER_ID };
        final float[] aimState = new float[4]; // lastX, lastY, remX, remY
        final boolean isMagnifier = VirtualButtonConfig.TYPE_FUNC.equals(item.type)
                && VirtualButtonConfig.FUNC_MAGNIFIER.equals(item.action);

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
                            // Water-droplet elastic jelly squash on press!
                            v.animate().cancel();
                            v.animate().scaleX(1.08f).scaleY(0.88f).setDuration(55).start();
                        }
                        if (isMagnifier && functionListener != null) {
                            applyButtonVisual(tv, item, true, false);
                            float nx = Math.max(0.05f, Math.min(0.95f, ev.getRawX() / Math.max(1f, getWidth())));
                            float ny = Math.max(0.05f, Math.min(0.95f, ev.getRawY() / Math.max(1f, getHeight())));
                            functionListener.onMagnifierChanged(true, nx, ny);
                        } else {
                            onControlDown(tv, item);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (activePid[0] != MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.findPointerIndex(activePid[0]);
                        if (idx < 0) {
                            activePid[0] = MotionEvent.INVALID_POINTER_ID;
                            if (!isFullyInvisible(item)) {
                                v.animate().cancel();
                                v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(190)
                                        .setInterpolator(new android.view.animation.OvershootInterpolator(2.1f)).start();
                            }
                            if (isMagnifier && functionListener != null) {
                                applyButtonVisual(tv, item, false, false);
                                functionListener.onMagnifierChanged(false, 0.5f, 0.5f);
                            } else {
                                onControlUp(tv, item);
                            }
                        } else if (isMagnifier && functionListener != null) {
                            float nx = Math.max(0.05f, Math.min(0.95f, ev.getRawX() / Math.max(1f, getWidth())));
                            float ny = Math.max(0.05f, Math.min(0.95f, ev.getRawY() / Math.max(1f, getHeight())));
                            functionListener.onMagnifierChanged(true, nx, ny);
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
                            v.animate().cancel();
                            v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(190)
                                    .setInterpolator(new android.view.animation.OvershootInterpolator(2.1f)).start();
                        }
                        if (isMagnifier && functionListener != null) {
                            applyButtonVisual(tv, item, false, false);
                            functionListener.onMagnifierChanged(false, 0.5f, 0.5f);
                        } else {
                            onControlUp(tv, item);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (activePid[0] != MotionEvent.INVALID_POINTER_ID) {
                        activePid[0] = MotionEvent.INVALID_POINTER_ID;
                        if (!isFullyInvisible(item)) {
                            v.animate().cancel();
                            v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(190)
                                    .setInterpolator(new android.view.animation.OvershootInterpolator(2.1f)).start();
                        }
                        if (isMagnifier && functionListener != null) {
                            applyButtonVisual(tv, item, false, false);
                            functionListener.onMagnifierChanged(false, 0.5f, 0.5f);
                        } else {
                            onControlUp(tv, item);
                        }
                    }
                    return true;
                }
            }
            return true;
        });
    }

    private void onControlDown(TextView tv, ControlItem item) {
        // 1. UU Function Keys
        if (VirtualButtonConfig.TYPE_FUNC.equals(item.type)) {
            String fa = item.action != null ? item.action : "";
            if (VirtualButtonConfig.FUNC_HIDE_ALL.equals(fa)) {
                manualHideAll = !manualHideAll;
                dismissFolderPopup();
                applyControlVisibilityState();
                Toast.makeText(getContext(), manualHideAll ? "已一键隐藏虚拟按键（点击 👁 恢复）" : "已恢复显示虚拟按键", Toast.LENGTH_SHORT).show();
            } else if (VirtualButtonConfig.FUNC_RIGHT_CLICK.equals(fa)) {
                if (item.effectiveTriggerMode() == VirtualButtonConfig.TRIGGER_TOGGLE) {
                    rightClickModeActive = !rightClickModeActive;
                    toggledItems.put(item.id, rightClickModeActive);
                    applyButtonVisual(tv, item, rightClickModeActive, false);
                    if (functionListener != null) functionListener.onRightClickModeChanged(rightClickModeActive);
                } else {
                    rightClickModeActive = true;
                    applyButtonVisual(tv, item, true, false);
                    if (functionListener != null) functionListener.onRightClickModeChanged(true);
                }
            } else if (VirtualButtonConfig.FUNC_KEYBOARD.equals(fa)) {
                applyButtonVisual(tv, item, true, false);
                if (functionListener != null) functionListener.onOpenSoftKeyboard();
            }
            return;
        }

        // 2. Macro Engine (Single / HoldLoop / ToggleLoop)
        if (VirtualButtonConfig.TYPE_MACRO.equals(item.type)) {
            if (item.macroLoopMode == VirtualButtonConfig.MACRO_TOGGLE_LOOP) {
                AtomicBoolean existing = activeMacroLoops.remove(item.id);
                if (existing != null) {
                    existing.set(false);
                    toggledItems.put(item.id, false);
                    applyButtonVisual(tv, item, false, false);
                    return;
                }
                AtomicBoolean runFlag = new AtomicBoolean(true);
                activeMacroLoops.put(item.id, runFlag);
                toggledItems.put(item.id, true);
                applyButtonVisual(tv, item, true, false);
                executeMacroControlAsync(item, runFlag, true, () -> mainHandler.post(() -> {
                    if (activeMacroLoops.remove(item.id, runFlag)) {
                        toggledItems.put(item.id, false);
                        applyButtonVisual(tv, item, false, false);
                    }
                }));
            } else if (item.macroLoopMode == VirtualButtonConfig.MACRO_HOLD_LOOP) {
                AtomicBoolean prev = activeMacroLoops.remove(item.id);
                if (prev != null) prev.set(false);
                AtomicBoolean runFlag = new AtomicBoolean(true);
                activeMacroLoops.put(item.id, runFlag);
                applyButtonVisual(tv, item, true, false);
                executeMacroControlAsync(item, runFlag, true, () -> mainHandler.post(() -> applyButtonVisual(tv, item, false, false)));
            } else {
                applyButtonVisual(tv, item, true, false);
                executeMacroControlAsync(item, new AtomicBoolean(true), false, () -> mainHandler.post(() -> applyButtonVisual(tv, item, false, false)));
            }
            return;
        }

        // 3. Standard Button-Like Types (KEY / MOUSE / COMBO / GP_BTN / SCREEN_TAP) with 4 Trigger Modes
        int tm = item.effectiveTriggerMode();
        if (tm == VirtualButtonConfig.TRIGGER_ON_RELEASE) {
            applyButtonVisual(tv, item, true, false);
            return; // Fires on finger UP!
        }
        if (tm == VirtualButtonConfig.TRIGGER_TOGGLE) {
            boolean nowOn = !Boolean.TRUE.equals(toggledItems.get(item.id));
            toggledItems.put(item.id, nowOn);
            dispatchSimpleControlAction(item, nowOn);
            applyButtonVisual(tv, item, nowOn, false);
            return;
        }
        if (tm == VirtualButtonConfig.TRIGGER_RAPID_FIRE) {
            applyButtonVisual(tv, item, true, false);
            startRapidFire(item);
            return;
        }
        // Default: TRIGGER_NORMAL
        applyButtonVisual(tv, item, true, false);
        dispatchSimpleControlAction(item, true);
    }

    private void onControlUp(TextView tv, ControlItem item) {
        if (VirtualButtonConfig.TYPE_FUNC.equals(item.type)) {
            String fa = item.action != null ? item.action : "";
            if (VirtualButtonConfig.FUNC_RIGHT_CLICK.equals(fa)) {
                if (item.effectiveTriggerMode() != VirtualButtonConfig.TRIGGER_TOGGLE) {
                    rightClickModeActive = false;
                    applyButtonVisual(tv, item, false, false);
                    if (functionListener != null) functionListener.onRightClickModeChanged(false);
                }
            } else if (VirtualButtonConfig.FUNC_KEYBOARD.equals(fa)) {
                applyButtonVisual(tv, item, false, false);
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_MACRO.equals(item.type)) {
            if (item.macroLoopMode == VirtualButtonConfig.MACRO_HOLD_LOOP) {
                AtomicBoolean flag = activeMacroLoops.remove(item.id);
                if (flag != null) flag.set(false);
                applyButtonVisual(tv, item, false, false);
            }
            return;
        }

        int tm = item.effectiveTriggerMode();
        if (tm == VirtualButtonConfig.TRIGGER_TOGGLE) {
            return;
        }
        if (tm == VirtualButtonConfig.TRIGGER_RAPID_FIRE) {
            stopRapidFire(item.id);
            applyButtonVisual(tv, item, false, false);
            return;
        }
        if (tm == VirtualButtonConfig.TRIGGER_ON_RELEASE) {
            applyButtonVisual(tv, item, false, false);
            fireQuickTapControl(item);
            return;
        }
        // TRIGGER_NORMAL
        applyButtonVisual(tv, item, false, false);
        dispatchSimpleControlAction(item, false);
    }

    private void startRapidFire(final ControlItem item) {
        stopRapidFire(item.id);
        final int periodMs = Math.max(45, Math.min(500, 1000 / Math.max(2, item.rapidRateHz)));
        final Runnable ticker = new Runnable() {
            @Override
            public void run() {
                if (!activeRapidRunnables.containsKey(item.id)) return;
                fireQuickTapControl(item);
                mainHandler.postDelayed(this, periodMs);
            }
        };
        activeRapidRunnables.put(item.id, ticker);
        ticker.run();
    }

    private void stopRapidFire(String itemId) {
        Runnable r = activeRapidRunnables.remove(itemId);
        if (r != null) mainHandler.removeCallbacks(r);
    }

    private void fireQuickTapControl(final ControlItem item) {
        dispatchSimpleControlAction(item, true);
        mainHandler.postDelayed(() -> dispatchSimpleControlAction(item, false), 38);
    }

    private void dispatchSimpleControlAction(ControlItem item, boolean down) {
        if (VirtualButtonConfig.TYPE_SCREEN_TAP.equals(item.type)) {
            if (functionListener != null) {
                boolean isRight = "MOUSE_R".equalsIgnoreCase(item.action);
                functionListener.onScreenTap(item.xPct, item.yPct, isRight, down);
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_COMBO.equals(item.type)) {
            if (item.action == null || item.action.trim().isEmpty()) return;
            String[] toks = item.action.split("[,+]+");
            if (down) {
                for (String raw : toks) dispatchSingleToken(raw.trim().toUpperCase(Locale.US), true);
            } else {
                for (int i = toks.length - 1; i >= 0; i--) dispatchSingleToken(toks[i].trim().toUpperCase(Locale.US), false);
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_KEY.equals(item.type)) {
            short vk = VirtualButtonConfig.resolveVk(item.action);
            if (vk == 0) return;
            if (down) {
                heldKeys.add(vk);
                sendKeyWithActiveModifiers(vk, true);
            } else {
                heldKeys.remove(vk);
                sendKeyRaw(vk, false, collectActiveModifierMask());
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_MOUSE.equals(item.type)) {
            String a = item.action != null ? item.action.toUpperCase(Locale.US) : "MOUSE_L";
            if ("MOUSE_L_DBL".equals(a)) {
                if (down && streamActive) {
                    macroExec.execute(() -> {
                        try {
                            StreamInputRouter.sendMouseButton((byte) 0x07, (byte) 0x01);
                            Thread.sleep(36);
                            StreamInputRouter.sendMouseButton((byte) 0x08, (byte) 0x01);
                            Thread.sleep(52);
                            StreamInputRouter.sendMouseButton((byte) 0x07, (byte) 0x01);
                            Thread.sleep(36);
                            StreamInputRouter.sendMouseButton((byte) 0x08, (byte) 0x01);
                        } catch (InterruptedException ignored) {}
                    });
                }
                return;
            }
            if ("WHEEL_UP".equals(a)) {
                if (down && streamActive) StreamInputRouter.sendMouseHighResScroll((short) 120);
                return;
            }
            if ("WHEEL_DOWN".equals(a)) {
                if (down && streamActive) StreamInputRouter.sendMouseHighResScroll((short) -120);
                return;
            }
            byte mb = VirtualButtonConfig.resolveMouseButton(a);
            if (mb == 0) mb = 0x01;
            if (streamActive) {
                if (down) {
                    heldMouseButtons.add(mb);
                    StreamInputRouter.sendMouseButton((byte) 0x07, mb);
                } else {
                    heldMouseButtons.remove(mb);
                    StreamInputRouter.sendMouseButton((byte) 0x08, mb);
                }
            }
            return;
        }
        if (VirtualButtonConfig.TYPE_GP_BTN.equals(item.type)) {
            setGamepadAction(item.action, down);
        }
    }

    private void dispatchSingleToken(String t, boolean down) {
        if (t == null || t.isEmpty()) return;
        byte mb = VirtualButtonConfig.resolveMouseButton(t);
        if (mb != 0) {
            if (streamActive) {
                if (down) { heldMouseButtons.add(mb); StreamInputRouter.sendMouseButton((byte) 0x07, mb); }
                else { heldMouseButtons.remove(mb); StreamInputRouter.sendMouseButton((byte) 0x08, mb); }
            }
        } else if ("WHEEL_UP".equals(t)) {
            if (down && streamActive) StreamInputRouter.sendMouseHighResScroll((short) 120);
        } else if ("WHEEL_DOWN".equals(t)) {
            if (down && streamActive) StreamInputRouter.sendMouseHighResScroll((short) -120);
        } else {
            short vk = VirtualButtonConfig.resolveVk(t);
            if (vk != 0) {
                if (down) { heldKeys.add(vk); sendKeyWithActiveModifiers(vk, true); }
                else { heldKeys.remove(vk); sendKeyRaw(vk, false, collectActiveModifierMask()); }
            }
        }
    }

    private void dispatchFolderSubItem(FolderSubItem sub, boolean down) {
        if (sub == null) return;
        if (VirtualButtonConfig.TYPE_COMBO.equals(sub.type)) {
            String[] toks = sub.action.split("[,+]+");
            if (down) {
                for (String raw : toks) dispatchSingleToken(raw.trim().toUpperCase(Locale.US), true);
            } else {
                for (int i = toks.length - 1; i >= 0; i--) dispatchSingleToken(toks[i].trim().toUpperCase(Locale.US), false);
            }
        } else if (VirtualButtonConfig.TYPE_MACRO.equals(sub.type)) {
            if (down) {
                ControlItem tmp = new ControlItem(VirtualButtonConfig.TYPE_MACRO, sub.label, sub.action, 0.5f, 0.5f, 40, 40, 0, false, false, 1f);
                if (sub.macroSteps != null) tmp.macroSteps.addAll(sub.macroSteps);
                executeMacroControlAsync(tmp, new AtomicBoolean(true), false, null);
            }
        } else {
            dispatchSingleToken(sub.action != null ? sub.action.trim().toUpperCase(Locale.US) : "", down);
        }
    }

    private byte collectActiveModifierMask() {
        byte mask = 0;
        if (heldKeys.contains((short) 0x10)) mask |= 0x01;
        if (heldKeys.contains((short) 0x11)) mask |= 0x02;
        if (heldKeys.contains((short) 0x12)) mask |= 0x04;
        if (heldKeys.contains((short) 0x5B)) mask |= 0x08;
        return mask;
    }

    private void sendKeyWithActiveModifiers(short vk, boolean down) {
        // Active virtual modifiers (Shift/Ctrl/Alt/Win) are already held down via sendKeyRaw(modVk, true, 0),
        // so pass modifier=0 here to prevent releasing a non-modifier key from cancelling held modifiers!
        sendKeyRaw(vk, down, (byte) 0);
    }

    private void sendKeyRaw(short vk, boolean down, byte modifier) {
        if (!streamActive || vk == 0) return;
        short keyMap = (short) (0x8000 | (vk & 0xFF));
        StreamInputRouter.sendKeyboardInput(keyMap, down ? (byte) 0x03 : (byte) 0x04, modifier, (byte) 0);
    }

    private void executeMacroControlAsync(final ControlItem item, final AtomicBoolean runFlag, final boolean loop, final Runnable onDone) {
        final List<MacroStep> stepsSnapshot = new ArrayList<>();
        if (item.macroSteps != null) {
            for (MacroStep s : item.macroSteps) stepsSnapshot.add(s.copy());
        }
        final String legacyExpr = item.action;

        macroExec.execute(() -> {
            Set<Short> localHeldVks = new HashSet<>();
            Set<Byte> localHeldMbs = new HashSet<>();
            try {
                do {
                    if (!streamActive || !runFlag.get()) break;
                    if (!stepsSnapshot.isEmpty()) {
                        for (MacroStep st : stepsSnapshot) {
                            if (!streamActive || !runFlag.get()) break;
                            if (VirtualButtonConfig.STEP_WAIT.equals(st.kind)) {
                                sleepInterruptible(st.durationMs, runFlag);
                                continue;
                            }
                            String tok = st.token != null ? st.token.trim().toUpperCase(Locale.US) : "";
                            if (tok.isEmpty()) continue;
                            byte mb = VirtualButtonConfig.resolveMouseButton(tok);
                            short vk = mb == 0 ? VirtualButtonConfig.resolveVk(tok) : 0;

                            if (VirtualButtonConfig.STEP_DOWN.equals(st.kind)) {
                                if (mb != 0) { localHeldMbs.add(mb); StreamInputRouter.sendMouseButton((byte) 0x07, mb); }
                                else if (vk != 0) { localHeldVks.add(vk); sendKeyRaw(vk, true, (byte) 0); }
                            } else if (VirtualButtonConfig.STEP_UP.equals(st.kind)) {
                                if (mb != 0) { localHeldMbs.remove(mb); StreamInputRouter.sendMouseButton((byte) 0x08, mb); }
                                else if (vk != 0) { localHeldVks.remove(vk); sendKeyRaw(vk, false, (byte) 0); }
                            } else { // STEP_CLICK
                                if ("WHEEL_UP".equals(tok)) {
                                    StreamInputRouter.sendMouseHighResScroll((short) 120);
                                } else if ("WHEEL_DOWN".equals(tok)) {
                                    StreamInputRouter.sendMouseHighResScroll((short) -120);
                                } else if (mb != 0) {
                                    localHeldMbs.add(mb);
                                    StreamInputRouter.sendMouseButton((byte) 0x07, mb);
                                    sleepInterruptible(st.durationMs, runFlag);
                                    localHeldMbs.remove(mb);
                                    StreamInputRouter.sendMouseButton((byte) 0x08, mb);
                                } else if (vk != 0) {
                                    localHeldVks.add(vk);
                                    sendKeyRaw(vk, true, (byte) 0);
                                    sleepInterruptible(st.durationMs, runFlag);
                                    localHeldVks.remove(vk);
                                    sendKeyRaw(vk, false, (byte) 0);
                                }
                            }
                            sleepInterruptible(16, runFlag);
                        }
                    } else if (legacyExpr != null && !legacyExpr.trim().isEmpty()) {
                        runLegacyMacroString(legacyExpr, runFlag);
                    }
                    if (loop && runFlag.get()) {
                        sleepInterruptible(50, runFlag);
                    }
                } while (loop && streamActive && runFlag.get());
            } finally {
                // Cleanly release any keys left held if cancelled mid-macro!
                for (Short vk : localHeldVks) sendKeyRaw(vk, false, (byte) 0);
                for (Byte mb : localHeldMbs) if (streamActive) StreamInputRouter.sendMouseButton((byte) 0x08, mb);
                if (onDone != null) onDone.run();
            }
        });
    }

    private void runLegacyMacroString(String expr, AtomicBoolean runFlag) {
        String[] steps = expr.split("[,;>]+");
        for (String rawStep : steps) {
            if (!streamActive || !runFlag.get()) break;
            String step = rawStep.trim().toUpperCase(Locale.US);
            if (step.isEmpty()) continue;
            if (step.startsWith("WAIT:")) {
                int ms = 80;
                try { ms = Integer.parseInt(step.substring(5).trim()); } catch (Exception ignored) {}
                sleepInterruptible(Math.max(15, Math.min(3000, ms)), runFlag);
                continue;
            }
            byte mb = VirtualButtonConfig.resolveMouseButton(step);
            if (mb != 0) {
                StreamInputRouter.sendMouseButton((byte) 0x07, mb);
                sleepInterruptible(55, runFlag);
                StreamInputRouter.sendMouseButton((byte) 0x08, mb);
                sleepInterruptible(20, runFlag);
                continue;
            }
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
            for (short vk : chordVks) { sendKeyRaw(vk, true, chordMods); sleepInterruptible(10, runFlag); }
            sleepInterruptible(48, runFlag);
            for (int i = chordVks.size() - 1; i >= 0; i--) { sendKeyRaw(chordVks.get(i), false, (byte) 0); sleepInterruptible(10, runFlag); }
            sleepInterruptible(25, runFlag);
        }
    }

    private static void sleepInterruptible(int ms, AtomicBoolean runFlag) {
        int remaining = Math.max(0, ms);
        while (remaining > 0 && runFlag.get()) {
            int chunk = Math.min(25, remaining);
            try { Thread.sleep(chunk); } catch (InterruptedException e) { break; }
            remaining -= chunk;
        }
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
                persistCurrentLayout();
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
                if (editorDock != null) editorDock.setAlpha(0.22f);
                if (editorTopWrap != null) editorTopWrap.setAlpha(0.22f);
                int cw = Math.max(1, getWidth());
                int ch = Math.max(1, getHeight());
                int rawLeft = Math.max(0, Math.min(cw - lp.width, startMargins[0] + Math.round(ev.getRawX() - startRaw[0])));
                int rawTop = Math.max(0, Math.min(ch - lp.height, startMargins[1] + Math.round(ev.getRawY() - startRaw[1])));
                float cxPct = (rawLeft + lp.width * 0.5f) / cw;
                float cyPct = (rawTop + lp.height * 0.5f) / ch;

                // Pure pixel-free placement by default! Only snap to grid / magnetic guides when snapToGrid is explicitly enabled.
                guideAlignX = -1f;
                guideAlignY = -1f;
                if (snapToGrid) {
                    if (Math.abs(cxPct - 0.5f) < 0.012f) { cxPct = 0.5f; guideAlignX = 0.5f; }
                    if (Math.abs(cyPct - 0.5f) < 0.015f) { cyPct = 0.5f; guideAlignY = 0.5f; }
                    for (ControlItem other : items) {
                        if (other == item) continue;
                        if (guideAlignX < 0 && Math.abs(cxPct - other.xPct) < 0.010f) { cxPct = other.xPct; guideAlignX = other.xPct; }
                        if (guideAlignY < 0 && Math.abs(cyPct - other.yPct) < 0.012f) { cyPct = other.yPct; guideAlignY = other.yPct; }
                    }
                    if (guideAlignX < 0) cxPct = Math.round(cxPct * 40f) / 40f;
                    if (guideAlignY < 0) cyPct = Math.round(cyPct * 40f) / 40f;
                    rawLeft = Math.max(0, Math.min(cw - lp.width, Math.round(cxPct * cw - lp.width * 0.5f)));
                    rawTop = Math.max(0, Math.min(ch - lp.height, Math.round(cyPct * ch - lp.height * 0.5f)));
                } else {
                    // Show subtle visual alignment guide when passing within 3px WITHOUT pulling or restricting finger coordinates!
                    float tolX = 3f / cw;
                    float tolY = 3f / ch;
                    if (Math.abs(cxPct - 0.5f) < tolX) guideAlignX = 0.5f;
                    if (Math.abs(cyPct - 0.5f) < tolY) guideAlignY = 0.5f;
                    for (ControlItem other : items) {
                        if (other == item) continue;
                        if (guideAlignX < 0 && Math.abs(cxPct - other.xPct) < tolX) guideAlignX = other.xPct;
                        if (guideAlignY < 0 && Math.abs(cyPct - other.yPct) < tolY) guideAlignY = other.yPct;
                    }
                }

                lp.leftMargin = rawLeft;
                lp.topMargin = rawTop;
                view.setLayoutParams(lp);
                item.xPct = cxPct;
                item.yPct = cyPct;
                controlsCanvas.invalidate();
                positionResizeHandle();
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (editorDock != null) editorDock.setAlpha(1.0f);
                if (editorTopWrap != null) editorTopWrap.setAlpha(1.0f);
                guideAlignX = -1f;
                guideAlignY = -1f;
                controlsCanvas.invalidate();
                persistCurrentLayout();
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
     * UU-Remote Pro Top Editor Bar:
     * [方案名 ▾] | [+ 单个按键] [+ 组合键] [+ 功能夹] [◎ 3D视角控制] | [清空] [取消] [保存]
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

        btnSchemeNamePill = makeTopBarPill(ctx, getActiveSchemeName() + " ▾", 0xFF2B303D, Color.WHITE, v -> openSchemeManager());
        editorTopBarRow.addView(btnSchemeNamePill);

        HorizontalScrollView centerScroll = new HorizontalScrollView(ctx);
        centerScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout centerRow = new LinearLayout(ctx);
        centerRow.setOrientation(LinearLayout.HORIZONTAL);
        centerRow.setGravity(Gravity.CENTER_VERTICAL);

        centerRow.addView(makeTopBarPill(ctx, "+ 单个按键", 0xFF2B303D, Color.WHITE, v ->
                showStudioModal(VirtualKeyStudioModal.buildSingleKeyPicker(ctx, 0, this::addPickedControlItem, this::dismissStudioModal))));

        centerRow.addView(makeTopBarPill(ctx, "+ 组合键", 0xFF2B303D, Color.WHITE, v ->
                showStudioModal(VirtualKeyStudioModal.buildComboKeyBuilder(ctx, (lbl, act) -> {
                    ControlItem ci = new ControlItem(VirtualButtonConfig.TYPE_COMBO, lbl, act,
                            0.5f, 0.5f, Math.max(58, Math.min(96, lbl.length() * 9 + 18)), 42, 0xCCE5A93C, false, false, 1f);
                    addPickedControlItem(ci);
                }, this::dismissStudioModal))));

        centerRow.addView(makeTopBarPill(ctx, "+ 功能夹/宏", 0xFF2B303D, 0xFFFFE099, v ->
                showStudioModal(VirtualKeyStudioModal.buildSingleKeyPicker(ctx, 2, this::addPickedControlItem, this::dismissStudioModal))));

        centerRow.addView(makeTopBarPill(ctx, "◎ 3D视角控制", 0xFF2B303D, Color.WHITE, v -> openCam3dSettings()));

        View div = new View(ctx);
        div.setBackgroundColor(0xFF475569);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(1), dp(20));
        dlp.setMargins(dp(4), 0, dp(9), 0);
        centerRow.addView(div, dlp);

        centerRow.addView(makeTopBarPill(ctx, "清空", 0xFF2B303D, 0xFFFCA5A5, v -> {
            LiquidGlassDialog.showConfirm(ctx, true, "清空当前布局",
                    "确定清空屏幕上的所有虚拟按键吗？清空后可通过「取消」撤销。",
                    "清空", "保留", true, () -> {
                        items.clear();
                        selectedItem = null;
                        persistCurrentLayout();
                        rebuildViews();
                        updateEditorLabels();
                    });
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

        TextView btnSave = makeTopBarPill(ctx, "保存", 0xFFF5C76B, Color.WHITE, v -> {
            setEditMode(false);
            Toast.makeText(ctx, "已保存虚拟按键布局", Toast.LENGTH_SHORT).show();
        });
        btnSave.setPadding(dp(18), dp(7), dp(18), dp(7));
        editorTopBarRow.addView(btnSave);

        wrap.addView(editorTopBarRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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
        tv.setBackground(roundedBg(bgColor, 8, bgColor == 0xFFF5C76B ? 0xFFFFE099 : 0xFF474E5E));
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
        float offsetX = ((addStaggerCounter % 5) - 2) * 0.045f;
        float offsetY = ((addStaggerCounter / 5) % 3 - 1) * 0.06f;
        addStaggerCounter++;
        if (Math.abs(item.xPct - 0.5f) < 0.01f && Math.abs(item.yPct - 0.5f) < 0.01f) {
            item.xPct = Math.max(0.12f, Math.min(0.88f, 0.5f + offsetX));
            item.yPct = Math.max(0.24f, Math.min(0.82f, 0.52f + offsetY));
        }
        items.add(item);
        selectedItem = item;
        persistCurrentLayout();
        dismissStudioModal();
        rebuildViews();
        updateEditorLabels();
        Toast.makeText(getContext(), "已添加「" + item.label + "」，拖动调整位置", Toast.LENGTH_SHORT).show();
    }

    private LinearLayout buildEditorDock(Context ctx) {
        LinearLayout dock = new LinearLayout(ctx);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setBackground(roundedBg(0xE8161922, 14, 0xFFF5C76B));
        dock.setPadding(dp(10), dp(6), dp(10), dp(6));

        HorizontalScrollView hsv1 = new HorizontalScrollView(ctx);
        hsv1.setHorizontalScrollBarEnabled(false);
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        lblSelectedInfo = new TextView(ctx);
        lblSelectedInfo.setTextColor(0xFFFFE099);
        lblSelectedInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        lblSelectedInfo.setTypeface(null, Typeface.BOLD);
        lblSelectedInfo.setPadding(0, 0, dp(8), 0);
        row1.addView(lblSelectedInfo);

        row1.addView(makeEditorBtn(ctx, "缩小", 0xFF282D38, v -> resizeSelected(-0.15f)));
        row1.addView(makeEditorBtn(ctx, "放大", 0xFF282D38, v -> resizeSelected(+0.15f)));
        btnItemInvisible = makeEditorBtn(ctx, "👻 隐形:关", 0xFF282D38, v -> toggleSelectedInvisible());
        row1.addView(btnItemInvisible);
        row1.addView(makeEditorBtn(ctx, "⚙ 属性", 0xFFE5A93C, v -> {
            if (selectedItem != null) openPropertyInspector(selectedItem);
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

    private void openPropertyInspector(final ControlItem item) {
        showStudioModal(VirtualKeyStudioModal.buildPropertyInspector(
                getContext(),
                item,
                () -> {
                    persistCurrentLayout();
                    rebuildViews();
                    updateEditorLabels();
                },
                () -> showStudioModal(VirtualKeyStudioModal.buildMacroBuilder(
                        getContext(), item.label, item.macroSteps, item.macroLoopMode,
                        (newLbl, newSteps, newLoop) -> {
                            item.label = newLbl;
                            item.macroSteps = newSteps;
                            item.macroLoopMode = newLoop;
                            persistCurrentLayout();
                            dismissStudioModal();
                            rebuildViews();
                            updateEditorLabels();
                        },
                        () -> openPropertyInspector(item))),
                () -> showStudioModal(VirtualKeyStudioModal.buildFolderEditor(
                        getContext(), VirtualButtonConfig.TYPE_WHEEL_FOLDER.equals(item.type),
                        item.label, item.subItems,
                        (newLbl, newSubs) -> {
                            item.label = newLbl;
                            item.subItems = newSubs;
                            persistCurrentLayout();
                            dismissStudioModal();
                            rebuildViews();
                            updateEditorLabels();
                        },
                        () -> openPropertyInspector(item))),
                () -> showStudioModal(VirtualKeyStudioModal.buildTokenPicker(
                        getContext(), "重新绑定按键",
                        (newType, newLbl, newTok) -> {
                            item.type = newType;
                            item.label = newLbl;
                            item.action = newTok;
                            persistCurrentLayout();
                            openPropertyInspector(item);
                            rebuildViews();
                            updateEditorLabels();
                        },
                        () -> openPropertyInspector(item))),
                () -> {
                    dismissStudioModal();
                    duplicateSelected();
                },
                () -> {
                    dismissStudioModal();
                    deleteSelected();
                },
                () -> {
                    persistCurrentLayout();
                    dismissStudioModal();
                    rebuildViews();
                    updateEditorLabels();
                }
        ));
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
        if (selectedItem == null) return;
        boolean makeInvisible = !isFullyInvisible(selectedItem);
        selectedItem.opacity = makeInvisible ? 0.0f : 1.0f;
        persistCurrentLayout();
        rebuildViews();
        updateEditorLabels();
        Toast.makeText(getContext(),
                "已将「" + selectedItem.label + "」设为" + (makeInvisible ? "完全透明（游玩时隐形仍可触控）" : "可见 (100%)"),
                Toast.LENGTH_SHORT).show();
    }

    private void updateEditorLabels() {
        if (btnSchemeNamePill != null) {
            btnSchemeNamePill.setText(getActiveSchemeName() + " ▾");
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
                btnItemInvisible.setBackground(roundedBg(inv ? 0xFF0284C7 : 0xFF1E293B, 8, inv ? 0xFF6CF7D4 : 0xFF475569));
            }
        } else {
            lblSelectedInfo.setText("拖动调整位置 · 点击选中按键");
        }
        if (btnGridSnap != null) btnGridSnap.setText(snapToGrid ? "⊞ 吸附:开" : "⊞ 吸附:关");
    }

    private void resizeSelected(float delta) {
        if (selectedItem == null) return;
        selectedItem.scale = Math.max(0.50f, Math.min(2.20f, selectedItem.scale + delta));
        persistCurrentLayout();
        rebuildViews();
        updateEditorLabels();
    }

    private void duplicateSelected() {
        if (selectedItem == null) return;
        ControlItem clone = selectedItem.duplicate();
        items.add(clone);
        selectedItem = clone;
        persistCurrentLayout();
        rebuildViews();
        updateEditorLabels();
        Toast.makeText(getContext(), "已复制按键 [" + clone.label + "]", Toast.LENGTH_SHORT).show();
    }

    private void deleteSelected() {
        if (selectedItem == null) return;
        items.remove(selectedItem);
        selectedItem = items.isEmpty() ? null : items.get(0);
        persistCurrentLayout();
        rebuildViews();
        updateEditorLabels();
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

    // ==================== Edit Grid & Smart Alignment Guides ====================

    private class EditGridCanvas extends FrameLayout {
        private final Paint gridPaint = new Paint();
        private final Paint guidePaint = new Paint();

        EditGridCanvas(Context ctx) {
            super(ctx);
            setWillNotDraw(false);
            gridPaint.setColor(0x282DD4BF);
            gridPaint.setStrokeWidth(1.5f);
            guidePaint.setColor(0xDDF5C76B);
            guidePaint.setStrokeWidth(2.4f);
            guidePaint.setPathEffect(new DashPathEffect(new float[]{10f, 6f}, 0f));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!editMode) return;
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (snapToGrid) {
                for (int i = 1; i < 10; i++) {
                    float x = (w * i) / 10f;
                    canvas.drawLine(x, 0, x, h, gridPaint);
                }
                for (int j = 1; j < 8; j++) {
                    float y = (h * j) / 8f;
                    canvas.drawLine(0, y, w, y, gridPaint);
                }
            }
            if (guideAlignX >= 0f) {
                float gx = guideAlignX * w;
                canvas.drawLine(gx, 0, gx, h, guidePaint);
            }
            if (guideAlignY >= 0f) {
                float gy = guideAlignY * h;
                canvas.drawLine(0, gy, w, gy, guidePaint);
            }
        }
    }

    // ==================== Custom Multi-Touch Sub-Views ====================

    private interface SelectableControlView {
        void setSelectedHighlight(boolean selected);
    }

    /**
     * UU-Style Wheel Folder Hub (<=6 radial sectors):
     * - Hold & drag outward to highlight a sector, release to fire (drag back to center to cancel)
     * - Quick tap (<180ms) keeps radial menu open for direct tapping!
     */
    private class WheelFolderView extends View implements SelectableControlView {
        private final ControlItem item;
        private boolean selected;
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtP = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int activePid = MotionEvent.INVALID_POINTER_ID;
        private long downMs = 0L;
        private RadialWheelOverlayView activeWheel = null;

        WheelFolderView(Context ctx, ControlItem item, boolean selected) {
            super(ctx);
            this.item = item;
            this.selected = selected;
            txtP.setTextAlign(Paint.Align.CENTER);
            txtP.setTypeface(Typeface.DEFAULT_BOLD);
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
            float r = Math.min(cx, cy) - 4f;

            fillP.setStyle(Paint.Style.FILL);
            fillP.setColor(activeWheel != null ? 0xEE33E6B8 : item.color);
            canvas.drawCircle(cx, cy, r, fillP);

            strokeP.setStyle(Paint.Style.STROKE);
            strokeP.setStrokeWidth(selected ? 5.5f : 2.5f);
            strokeP.setColor(selected ? 0xFFF5C76B : 0xCCFFE099);
            canvas.drawCircle(cx, cy, r, strokeP);

            txtP.setColor(Color.WHITE);
            txtP.setTextSize(r * 0.42f);
            canvas.drawText("☸", cx, cy - r * 0.05f, txtP);
            txtP.setTextSize(r * 0.30f);
            canvas.drawText(item.label, cx, cy + r * 0.46f, txtP);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (editMode) return false;
            int act = ev.getActionMasked();
            switch (act) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    ViewParent vp = getParent();
                    if (vp != null) vp.requestDisallowInterceptTouchEvent(true);
                    if (activePid == MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.getActionIndex();
                        activePid = ev.getPointerId(idx);
                        downMs = System.currentTimeMillis();
                        DisplayScaleHelper.vibrateTick(this, getContext(), false);
                        openRadialWheel();
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (activePid != MotionEvent.INVALID_POINTER_ID && activeWheel != null) {
                        int idx = ev.findPointerIndex(activePid);
                        if (idx >= 0) {
                            float overlayX = getLeft() + ev.getX(idx);
                            float overlayY = getTop() + ev.getY(idx);
                            activeWheel.updatePointer(overlayX, overlayY);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP:
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (act == MotionEvent.ACTION_POINTER_UP && ev.getPointerId(ev.getActionIndex()) != activePid) {
                        return true;
                    }
                    activePid = MotionEvent.INVALID_POINTER_ID;
                    if (activeWheel != null) {
                        int selIdx = activeWheel.getHighlightedIndex();
                        long dt = System.currentTimeMillis() - downMs;
                        if (selIdx >= 0 && selIdx < item.subItems.size()) {
                            FolderSubItem picked = item.subItems.get(selIdx);
                            fireFolderSubTap(picked);
                            dismissFolderPopup();
                            activeWheel = null;
                        } else if (dt < 200 && act != MotionEvent.ACTION_CANCEL) {
                            // Keep radial menu open for direct tap selection!
                            activeWheel.enableTapSelectionMode();
                            activeWheel = null;
                        } else {
                            dismissFolderPopup();
                            activeWheel = null;
                        }
                    }
                    invalidate();
                    return true;
                }
            }
            return true;
        }

        private void openRadialWheel() {
            dismissFolderPopup();
            float hubCx = getLeft() + getWidth() * 0.5f;
            float hubCy = getTop() + getHeight() * 0.5f;
            int radius = dp(105);
            // Keep wheel cleanly inside overlay bounds
            float clampedCx = Math.max(radius + dp(12), Math.min(getRootWidth() - radius - dp(12), hubCx));
            float clampedCy = Math.max(radius + dp(12), Math.min(getRootHeight() - radius - dp(12), hubCy));
            activeWheel = new RadialWheelOverlayView(getContext(), item, clampedCx, clampedCy, radius);
            activeFolderPopup = activeWheel;
            folderPopupLayer.addView(activeWheel, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        private int getRootWidth() { return Math.max(1, VirtualControlsOverlay.this.getWidth()); }
        private int getRootHeight() { return Math.max(1, VirtualControlsOverlay.this.getHeight()); }
    }

    private void fireFolderSubTap(final FolderSubItem sub) {
        if (sub == null) return;
        dispatchFolderSubItem(sub, true);
        if (!VirtualButtonConfig.TYPE_MACRO.equals(sub.type)) {
            mainHandler.postDelayed(() -> dispatchFolderSubItem(sub, false), 55);
        }
    }

    /** Full-overlay 6-sector radial wheel popup for WheelFolderView */
    private class RadialWheelOverlayView extends View {
        private final ControlItem item;
        private final float cx, cy, outerR, innerR;
        private int highlighted = -1;
        private boolean tapMode = false;
        private final Paint sectorP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval;

        RadialWheelOverlayView(Context ctx, ControlItem item, float cx, float cy, float outerR) {
            super(ctx);
            this.item = item;
            this.cx = cx;
            this.cy = cy;
            this.outerR = outerR;
            this.innerR = outerR * 0.34f;
            this.oval = new RectF(cx - outerR, cy - outerR, cx + outerR, cy + outerR);
            textP.setTextAlign(Paint.Align.CENTER);
            textP.setTypeface(Typeface.DEFAULT_BOLD);
            textP.setTextSize(dpf(12.5f));
        }

        void enableTapSelectionMode() {
            this.tapMode = true;
            setClickable(true);
            invalidate();
        }

        int getHighlightedIndex() { return highlighted; }

        void updatePointer(float x, float y) {
            int count = item.subItems != null ? item.subItems.size() : 0;
            if (count <= 0) { highlighted = -1; return; }
            float dx = x - cx;
            float dy = y - cy;
            float dist = (float) Math.hypot(dx, dy);
            int next;
            if (dist < innerR) {
                next = -1;
            } else {
                double deg = Math.toDegrees(Math.atan2(dy, dx)); // -180..180
                deg = (deg + 90.0 + 360.0) % 360.0; // 0 = top
                float sweep = 360f / count;
                deg = (deg + sweep * 0.5f) % 360.0;
                next = Math.min(count - 1, (int) (deg / sweep));
            }
            if (next != highlighted) {
                highlighted = next;
                if (next >= 0) DisplayScaleHelper.vibrateTick(this, getContext(), false);
                invalidate();
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!tapMode) return false;
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                updatePointer(ev.getX(), ev.getY());
                return true;
            } else if (ev.getActionMasked() == MotionEvent.ACTION_MOVE) {
                updatePointer(ev.getX(), ev.getY());
                return true;
            } else if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                if (highlighted >= 0 && highlighted < item.subItems.size()) {
                    fireFolderSubTap(item.subItems.get(highlighted));
                }
                dismissFolderPopup();
                return true;
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int count = item.subItems != null ? item.subItems.size() : 0;
            if (count <= 0) return;
            float sweep = 360f / count;
            for (int i = 0; i < count; i++) {
                float startAngle = -90f + i * sweep - sweep * 0.5f;
                boolean hi = i == highlighted;
                sectorP.setStyle(Paint.Style.FILL);
                sectorP.setColor(hi ? 0xEEF5C76B : 0xDD1A202E);
                canvas.drawArc(oval, startAngle, sweep, true, sectorP);

                strokeP.setStyle(Paint.Style.STROKE);
                strokeP.setStrokeWidth(2.5f);
                strokeP.setColor(hi ? Color.WHITE : 0x99475569);
                canvas.drawArc(oval, startAngle, sweep, true, strokeP);

                double midRad = Math.toRadians(startAngle + sweep * 0.5f);
                float labelR = (innerR + outerR) * 0.52f;
                float lx = cx + (float) Math.cos(midRad) * labelR;
                float ly = cy + (float) Math.sin(midRad) * labelR + dpf(4.5f);
                textP.setColor(Color.WHITE);
                canvas.drawText(item.subItems.get(i).label, lx, ly, textP);
            }

            // Center cancel circle
            sectorP.setColor(highlighted == -1 ? 0xEE0D1017 : 0xDD1E293B);
            canvas.drawCircle(cx, cy, innerR, sectorP);
            strokeP.setColor(0xCC94A3B8);
            canvas.drawCircle(cx, cy, innerR, strokeP);
            textP.setColor(0xFF94A3B8);
            textP.setTextSize(dpf(11f));
            canvas.drawText(highlighted == -1 ? "取消" : item.subItems.get(highlighted).label, cx, cy + dpf(4f), textP);
            textP.setTextSize(dpf(12.5f));
        }
    }

    /**
     * UU-Style List Folder Hub (<=10 items in edge-safe 2-column floating panel).
     */
    private class ListFolderView extends TextView implements SelectableControlView {
        private final ControlItem item;
        private boolean selected;

        ListFolderView(Context ctx, ControlItem item, boolean selected) {
            super(ctx);
            this.item = item;
            this.selected = selected;
            setText("☰ " + item.label);
            setTextColor(Color.WHITE);
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            setTypeface(null, Typeface.BOLD);
            setGravity(Gravity.CENTER);
            setPadding(dp(4), dp(2), dp(4), dp(2));
            refreshBg();
            if (!editMode) {
                setOnClickListener(v -> {
                    DisplayScaleHelper.vibrateTick(v, ctx, false);
                    toggleListPanel();
                });
            }
        }

        private void refreshBg() {
            boolean open = item.id.equals(activeListFolderId);
            setBackground(roundedBg(open ? 0xEEF5C76B : item.color, 10, selected ? 0xFFF5C76B : 0xAAFFE099));
        }

        @Override
        public void setSelectedHighlight(boolean sel) {
            this.selected = sel;
            refreshBg();
        }

        private void toggleListPanel() {
            if (item.id.equals(activeListFolderId)) {
                dismissFolderPopup();
                refreshBg();
                return;
            }
            dismissFolderPopup();
            activeListFolderId = item.id;
            refreshBg();

            Context ctx = getContext();
            LinearLayout panel = new LinearLayout(ctx);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setBackground(roundedBg(0xEB151A25, 12, 0xFFF5C76B));
            panel.setPadding(dp(8), dp(8), dp(8), dp(8));

            int count = item.subItems != null ? item.subItems.size() : 0;
            LinearLayout row = null;
            for (int i = 0; i < count; i++) {
                if (i % 2 == 0) {
                    row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    panel.addView(row);
                }
                final FolderSubItem sub = item.subItems.get(i);
                final TextView btn = new TextView(ctx);
                btn.setText(sub.label);
                btn.setTextColor(Color.WHITE);
                btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                btn.setTypeface(null, Typeface.BOLD);
                btn.setGravity(Gravity.CENTER);
                btn.setBackground(roundedBg(0xFF283042, 8, 0xFF475569));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(74), dp(36));
                blp.setMargins(dp(3), dp(3), dp(3), dp(3));

                btn.setOnTouchListener((v, ev) -> {
                    int act = ev.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN) {
                        DisplayScaleHelper.vibrateTick(v, ctx, false);
                        if (sub.triggerMode == VirtualButtonConfig.TRIGGER_TOGGLE) {
                            String tid = item.id + "_" + sub.id;
                            boolean on = !Boolean.TRUE.equals(toggledItems.get(tid));
                            toggledItems.put(tid, on);
                            btn.setBackground(roundedBg(on ? 0xEE33E6B8 : 0xFF283042, 8, on ? Color.WHITE : 0xFF475569));
                            dispatchFolderSubItem(sub, on);
                        } else {
                            btn.setBackground(roundedBg(0xEE33E6B8, 8, Color.WHITE));
                            dispatchFolderSubItem(sub, true);
                        }
                        return true;
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        if (sub.triggerMode != VirtualButtonConfig.TRIGGER_TOGGLE) {
                            btn.setBackground(roundedBg(0xFF283042, 8, 0xFF475569));
                            if (!VirtualButtonConfig.TYPE_MACRO.equals(sub.type)) {
                                dispatchFolderSubItem(sub, false);
                            }
                        }
                        return true;
                    }
                    return true;
                });
                row.addView(btn, blp);
            }

            // Smart edge-safe positioning beside the hub
            int panelW = dp(176);
            int rows = Math.max(1, (count + 1) / 2);
            int panelH = rows * dp(42) + dp(18);
            int rootW = Math.max(1, VirtualControlsOverlay.this.getWidth());
            int rootH = Math.max(1, VirtualControlsOverlay.this.getHeight());
            int px = getLeft() + getWidth() + dp(8);
            if (px + panelW > rootW - dp(8)) px = Math.max(dp(8), getLeft() - panelW - dp(8));
            int py = Math.max(dp(8), Math.min(rootH - panelH - dp(8), getTop()));

            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            plp.leftMargin = px;
            plp.topMargin = py;
            activeFolderPopup = panel;
            folderPopupLayer.addView(panel, plp);
        }
    }

    /**
     * UU-Style Continuous Vertical Scroll Bar Strip (smooth mouse wheel slider).
     */
    private class ScrollBarView extends View implements SelectableControlView {
        private final ControlItem item;
        private boolean selected;
        private final Paint bgP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int activePid = MotionEvent.INVALID_POINTER_ID;
        private float lastY = 0f, accum = 0f;

        ScrollBarView(Context ctx, ControlItem item, boolean selected) {
            super(ctx);
            this.item = item;
            this.selected = selected;
            txtP.setTextAlign(Paint.Align.CENTER);
            txtP.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override
        public void setSelectedHighlight(boolean sel) {
            this.selected = sel;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float rad = getWidth() * 0.45f;
            bgP.setColor(activePid != MotionEvent.INVALID_POINTER_ID ? 0xDD33E6B8 : item.color);
            canvas.drawRoundRect(2, 2, getWidth() - 2, getHeight() - 2, rad, rad, bgP);

            strokeP.setStyle(Paint.Style.STROKE);
            strokeP.setStrokeWidth(selected ? 5f : 2f);
            strokeP.setColor(selected ? 0xFFF5C76B : 0x9994A3B8);
            canvas.drawRoundRect(2, 2, getWidth() - 2, getHeight() - 2, rad, rad, strokeP);

            txtP.setColor(0xEEFFFFFF);
            txtP.setTextSize(dpf(11f));
            float cx = getWidth() * 0.5f;
            canvas.drawText("▲", cx, dp(16), txtP);
            canvas.drawText("≡", cx, getHeight() * 0.5f + dp(4), txtP);
            canvas.drawText("▼", cx, getHeight() - dp(8), txtP);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (editMode) return false;
            int act = ev.getActionMasked();
            switch (act) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    ViewParent vp = getParent();
                    if (vp != null) vp.requestDisallowInterceptTouchEvent(true);
                    if (activePid == MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.getActionIndex();
                        activePid = ev.getPointerId(idx);
                        lastY = ev.getY(idx);
                        accum = 0f;
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (activePid != MotionEvent.INVALID_POINTER_ID && streamActive) {
                        int idx = ev.findPointerIndex(activePid);
                        if (idx >= 0) {
                            float y = ev.getY(idx);
                            float dy = lastY - y; // slide up = scroll up (+), slide down = scroll down (-)
                            lastY = y;
                            accum += dy * Math.max(0.5f, item.sensitivity) * 3.8f;
                            int send = Math.round(accum);
                            if (Math.abs(send) >= 16) {
                                accum -= send;
                                StreamInputRouter.sendMouseHighResScroll((short) Math.max(-480, Math.min(480, send)));
                            }
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP:
                    if (ev.getPointerId(ev.getActionIndex()) != activePid) return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    activePid = MotionEvent.INVALID_POINTER_ID;
                    invalidate();
                    return true;
            }
            return true;
        }
    }

    /**
     * Smooth 8-direction WASD / Arrows slide wheel with:
     * - True multi-touch activePointerId tracking
     * - Optional Push-Top Sprint Lock (Shift)
     * - Optional Dynamic Stick Origin (follows touch-down point!)
     */
    private class WasdWheelView extends View implements SelectableControlView {
        private final ControlItem item;
        private boolean selected;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int activePointerId = MotionEvent.INVALID_POINTER_ID;
        private float originX = -1f, originY = -1f;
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

        private boolean isArrowsMode() {
            return "ARROWS".equalsIgnoreCase(item.action);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(cx, cy) - 5f;
            float innerR = r * 0.91f;
            float knobR = r * 0.30f;
            float travel = r * 0.54f;
            float drawCx = (item.dynamicStick && originX >= 0) ? originX : cx;
            float drawCy = (item.dynamicStick && originY >= 0) ? originY : cy;
            boolean anyDir = wDown || aDown || sDown || dDown;
            boolean ghost = editMode && isFullyInvisible(item);

            // 1. Frosted translucent glass circular housing (Image 4 exact depth gradient)
            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setShader(new android.graphics.RadialGradient(cx, cy, r,
                    new int[]{ ghost ? 0x301E293B : 0x4A161E29, ghost ? 0x241E293B : 0x6E1F2836, ghost ? 0x281E293B : 0x42FFFFFF },
                    new float[]{ 0f, 0.78f, 1f }, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, bgPaint);
            bgPaint.setShader(null);

            // Top curved glass gloss sheen across housing
            if (!ghost) {
                bgPaint.setShader(new android.graphics.LinearGradient(cx, cy - r, cx, cy - r * 0.25f,
                        0x36FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
                canvas.drawOval(new android.graphics.RectF(cx - r * 0.74f, cy - r * 0.92f, cx + r * 0.74f, cy - r * 0.24f), bgPaint);
                bgPaint.setShader(null);
            }

            // 2. Subtle 45-degree diagonal sector dividers (Image 4 signature detail)
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setPathEffect(null);
            ringPaint.setStrokeWidth(1.25f);
            ringPaint.setColor(0x3CFFFFFF);
            float d0 = r * 0.36f;
            float d1 = innerR * 0.95f;
            float c45 = 0.70710678f;
            canvas.drawLine(cx - d1 * c45, cy - d1 * c45, cx - d0 * c45, cy - d0 * c45, ringPaint);
            canvas.drawLine(cx + d0 * c45, cy - d0 * c45, cx + d1 * c45, cy - d1 * c45, ringPaint);
            canvas.drawLine(cx - d1 * c45, cy + d1 * c45, cx - d0 * c45, cy + d0 * c45, ringPaint);
            canvas.drawLine(cx + d0 * c45, cy + d0 * c45, cx + d1 * c45, cy + d1 * c45, ringPaint);

            // 3. Double-Ring Crystal Bezel (inner hairline + crisp white-silver outer ring)
            ringPaint.setStrokeWidth(1.3f);
            ringPaint.setColor(sprintAutoDown ? 0xBBF5C76B : (anyDir ? 0xAA3FE3C5 : 0x62FFFFFF));
            canvas.drawCircle(cx, cy, innerR, ringPaint);

            ringPaint.setPathEffect(ghost ? new DashPathEffect(new float[]{12f, 8f}, 0f) : null);
            ringPaint.setStrokeWidth(selected ? 5.5f : (sprintAutoDown ? 4.2f : 2.6f));
            ringPaint.setColor(selected ? 0xFFF5C76B : (sprintAutoDown ? 0xFFFFE099 : (anyDir ? 0xDD6CF7D4 : 0xD8F4F7FA)));
            canvas.drawCircle(cx, cy, r, ringPaint);
            ringPaint.setPathEffect(null);

            if (ghost) {
                txtPaint.setTextSize(r * 0.18f);
                txtPaint.setColor(0xFF6CF7D4);
                canvas.drawText("隐形", cx, cy + r * 0.07f, txtPaint);
            }

            // 4. Crisp W / A / S / D Labels + Directional Triangles (▲ ◀ ▶ ▼) matching Image 4
            boolean arrows = isArrowsMode();
            txtPaint.setTextSize(r * 0.19f);
            int cTop = sprintAutoDown ? 0xFFFFE099 : (wDown ? 0xFF3FE3C5 : 0xE6F4F7FA);
            int cBot = sDown ? 0xFF3FE3C5 : 0xE6F4F7FA;
            int cLft = aDown ? 0xFF3FE3C5 : 0xE6F4F7FA;
            int cRgt = dDown ? 0xFF3FE3C5 : 0xE6F4F7FA;

            txtPaint.setColor(cTop);
            canvas.drawText(sprintAutoDown ? (arrows ? "⚡↑" : "⚡W") : (arrows ? "↑" : "W"), cx, cy - r * 0.68f, txtPaint);
            txtPaint.setColor(cBot);
            canvas.drawText(arrows ? "↓" : "S", cx, cy + r * 0.80f, txtPaint);
            txtPaint.setColor(cLft);
            canvas.drawText(arrows ? "←" : "A", cx - r * 0.72f, cy + r * 0.065f, txtPaint);
            txtPaint.setColor(cRgt);
            canvas.drawText(arrows ? "→" : "D", cx + r * 0.72f, cy + r * 0.065f, txtPaint);

            // Crisp small outward directional triangles between thumb & edge letters
            float triDist = r * 0.50f;
            float triSz = Math.max(3.5f, r * 0.055f);
            drawDirTriangle(canvas, cx, cy - triDist, triSz, 0, cTop);
            drawDirTriangle(canvas, cx, cy + triDist, triSz, 1, cBot);
            drawDirTriangle(canvas, cx - triDist, cy, triSz, 2, cLft);
            drawDirTriangle(canvas, cx + triDist, cy, triSz, 3, cRgt);

            // 5. 3D Glossy Translucent Water-Droplet Glass Sphere Thumb (Image 4 exact center sphere!)
            float kx = drawCx + normX * travel;
            float ky = drawCy + normY * travel;

            // Soft drop shadow beneath water-droplet sphere
            knobPaint.setStyle(Paint.Style.FILL);
            knobPaint.setShader(new android.graphics.RadialGradient(kx, ky + knobR * 0.16f, knobR * 1.28f,
                    0x62000000, 0x00000000, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawCircle(kx, ky + knobR * 0.14f, knobR * 1.25f, knobPaint);

            // 3D translucent frosted crystal water-droplet body
            int[] sphereCols = sprintAutoDown
                    ? new int[]{ 0xF5FFF6D6, 0xD8F5C76B, 0xDE8F6318 }
                    : (anyDir
                        ? new int[]{ 0xF0C4FFF3, 0xCC3FE3C5, 0xD8115E59 }
                        : new int[]{ 0xDCEAF0F6, 0x9C98A3B0, 0xCC414B59 });
            knobPaint.setShader(new android.graphics.RadialGradient(
                    kx - knobR * 0.28f, ky - knobR * 0.30f, knobR * 1.32f,
                    sphereCols, new float[]{ 0f, 0.56f, 1f }, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawCircle(kx, ky, knobR, knobPaint);

            // Bright top-left curved specular meniscus crescent on sphere
            knobPaint.setShader(new android.graphics.LinearGradient(kx, ky - knobR, kx, ky - knobR * 0.08f,
                    0xA6FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawOval(new android.graphics.RectF(
                    kx - knobR * 0.66f, ky - knobR * 0.86f, kx + knobR * 0.66f, ky - knobR * 0.12f), knobPaint);
            knobPaint.setShader(null);

            // Luminous sphere rim
            ringPaint.setStrokeWidth(2.0f);
            ringPaint.setColor(sprintAutoDown ? 0xFFFFE5A8 : (anyDir ? 0xEE9DFCE8 : 0xCCFFFFFF));
            canvas.drawCircle(kx, ky, knobR, ringPaint);
        }

        private void drawDirTriangle(Canvas canvas, float cx, float cy, float s, int dir, int color) {
            android.graphics.Path p = new android.graphics.Path();
            if (dir == 0) { // up
                p.moveTo(cx, cy - s); p.lineTo(cx - s * 0.85f, cy + s * 0.7f); p.lineTo(cx + s * 0.85f, cy + s * 0.7f);
            } else if (dir == 1) { // down
                p.moveTo(cx, cy + s); p.lineTo(cx - s * 0.85f, cy - s * 0.7f); p.lineTo(cx + s * 0.85f, cy - s * 0.7f);
            } else if (dir == 2) { // left
                p.moveTo(cx - s, cy); p.lineTo(cx + s * 0.7f, cy - s * 0.85f); p.lineTo(cx + s * 0.7f, cy + s * 0.85f);
            } else { // right
                p.moveTo(cx + s, cy); p.lineTo(cx - s * 0.7f, cy - s * 0.85f); p.lineTo(cx - s * 0.7f, cy + s * 0.85f);
            }
            p.close();
            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setShader(null);
            bgPaint.setColor(color);
            canvas.drawPath(p, bgPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (editMode) return false;
            int act = ev.getActionMasked();
            switch (act) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    ViewParent vp = getParent();
                    if (vp != null) vp.requestDisallowInterceptTouchEvent(true);
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
                        int idx = ev.getActionIndex();
                        activePointerId = ev.getPointerId(idx);
                        if (item.dynamicStick) {
                            originX = ev.getX(idx);
                            originY = ev.getY(idx);
                        } else {
                            originX = -1f;
                            originY = -1f;
                        }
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
            float cx = (item.dynamicStick && originX >= 0) ? originX : getWidth() * 0.5f;
            float cy = (item.dynamicStick && originY >= 0) ? originY : getHeight() * 0.5f;
            float maxR = Math.max(1f, Math.min(getWidth(), getHeight()) * 0.33f);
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
            originX = -1f; originY = -1f;
            normX = 0f; normY = 0f;
            updateDirKeys(false, false, false, false, false);
            invalidate();
        }

        private void updateDirKeys(boolean w, boolean a, boolean s, boolean d, boolean sprint) {
            boolean arrows = isArrowsMode();
            short vkUp = arrows ? (short) 0x26 : (short) 0x57;
            short vkLeft = arrows ? (short) 0x25 : (short) 0x41;
            short vkDown = arrows ? (short) 0x28 : (short) 0x53;
            short vkRight = arrows ? (short) 0x27 : (short) 0x44;
            if (sprint != sprintAutoDown) {
                sprintAutoDown = sprint;
                if (sprint) DisplayScaleHelper.vibrateTick(this, getContext(), false);
                syncKey((short) 0x10, sprint);
            }
            if (w != wDown) { wDown = w; syncKey(vkUp, w); }
            if (a != aDown) { aDown = a; syncKey(vkLeft, a); }
            if (s != sDown) { sDown = s; syncKey(vkDown, s); }
            if (d != dDown) { dDown = d; syncKey(vkRight, d); }
        }

        private void syncKey(short vk, boolean down) {
            if (down) { heldKeys.add(vk); sendKeyWithActiveModifiers(vk, true); }
            else { heldKeys.remove(vk); sendKeyRaw(vk, false, collectActiveModifierMask()); }
        }
    }

    /**
     * Dedicated ultra-clean Camera Look-Slide Pad.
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
                fillPaint.setStyle(Paint.Style.FILL);
                fillPaint.setColor(item.color);
                canvas.drawRoundRect(2, 2, getWidth() - 2, getHeight() - 2, rad, rad, fillPaint);
                return;
            }
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(0x4433E6B8);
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
            knobPaint.setColor(0xDD33E6B8);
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
            float innerRingR = outerR * 0.90f;
            float knobR = outerR * 0.34f;
            float maxTravel = outerR * 0.56f;
            boolean active = (activePointerId != MotionEvent.INVALID_POINTER_ID);
            boolean ghost = editMode && isFullyInvisible(item);

            // 1. Frosted translucent glass base disc
            ringPaint.setStyle(Paint.Style.FILL);
            ringPaint.setShader(new android.graphics.RadialGradient(cx, cy, outerR,
                    new int[]{ ghost ? 0x301E293B : 0x5218202B, ghost ? 0x201E293B : 0x70222C3A, ghost ? 0x201E293B : 0x3AFFFFFF },
                    new float[]{ 0f, 0.78f, 1f }, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, outerR, ringPaint);
            ringPaint.setShader(null);

            // 2. Subtle 45-degree diagonal glass dividers (Image 4 detail)
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setPathEffect(null);
            ringPaint.setStrokeWidth(1.2f);
            ringPaint.setColor(0x36FFFFFF);
            float d0 = innerRingR * 0.38f;
            float d1 = innerRingR * 0.94f;
            float c45 = 0.70710678f;
            canvas.drawLine(cx - d1 * c45, cy - d1 * c45, cx - d0 * c45, cy - d0 * c45, ringPaint);
            canvas.drawLine(cx + d0 * c45, cy - d0 * c45, cx + d1 * c45, cy - d1 * c45, ringPaint);
            canvas.drawLine(cx - d1 * c45, cy + d1 * c45, cx - d0 * c45, cy + d0 * c45, ringPaint);
            canvas.drawLine(cx + d0 * c45, cy + d0 * c45, cx + d1 * c45, cy + d1 * c45, ringPaint);

            // 3. Inner & Outer Crisp Double-Ring Crystal Bezel
            ringPaint.setStrokeWidth(1.3f);
            ringPaint.setColor(active ? 0x993FE3C5 : 0x62FFFFFF);
            canvas.drawCircle(cx, cy, innerRingR, ringPaint);

            ringPaint.setPathEffect(ghost ? new DashPathEffect(new float[]{12f, 8f}, 0f) : null);
            ringPaint.setStrokeWidth(selected ? 5.5f : (active ? 3.4f : 2.5f));
            ringPaint.setColor(selected ? 0xFFF5C76B : (active ? 0xDD3FE3C5 : 0xD4F4F7FA));
            canvas.drawCircle(cx, cy, outerR, ringPaint);
            ringPaint.setPathEffect(null);

            // 4. 3D Glossy Translucent Water-Droplet Glass Sphere Thumb
            float kx = cx + normX * maxTravel;
            float ky = cy + normY * maxTravel;
            // Soft contact shadow
            knobPaint.setStyle(Paint.Style.FILL);
            knobPaint.setShader(new android.graphics.RadialGradient(kx, ky + knobR * 0.14f, knobR * 1.25f,
                    0x55000000, 0x00000000, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawCircle(kx, ky + knobR * 0.12f, knobR * 1.22f, knobPaint);

            // Translucent water-droplet sphere body
            knobPaint.setShader(new android.graphics.RadialGradient(kx - knobR * 0.28f, ky - knobR * 0.30f, knobR * 1.35f,
                    active ? new int[]{ 0xEEB6FFF1, 0xCC3FE3C5, 0xCC115E59 }
                           : new int[]{ 0xD8E8EEF4, 0x9698A4B2, 0xC83A4452 },
                    new float[]{ 0f, 0.56f, 1f }, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawCircle(kx, ky, knobR, knobPaint);

            // Top-left curved specular crescent highlight on thumb sphere
            knobPaint.setShader(new android.graphics.LinearGradient(kx, ky - knobR, kx, ky - knobR * 0.1f,
                    0x98FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawOval(new android.graphics.RectF(
                    kx - knobR * 0.65f, ky - knobR * 0.85f, kx + knobR * 0.65f, ky - knobR * 0.15f), knobPaint);
            knobPaint.setShader(null);

            // Crisp glowing rim on thumb sphere
            ringPaint.setStrokeWidth(1.8f);
            ringPaint.setColor(active ? 0xEEFFFFFF : 0xB8FFFFFF);
            canvas.drawCircle(kx, ky, knobR, ringPaint);

            textPaint.setColor(active ? 0xFF042F2E : 0xEEFFFFFF);
            textPaint.setTextSize(knobR * 0.55f);
            canvas.drawText(ghost ? (item.label + "·隐") : item.label, kx, ky + knobR * 0.20f, textPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (editMode) return false;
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
