package com.moonshinelink.app.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Full-featured UU-Remote-grade Virtual Controls configuration model:
 * - Unlimited custom schemes + Official Game & Productivity Preset Library (Genshin, WuWa, Naraka, Black Myth, WoW, NSH, FPS, Desktop, Xbox)
 * - Share code (NLK1:...) GZIP+Base64 import/export
 * - Trigger modes: Normal Hold, Toggle Lock, Rapid-Fire (2~20/s), Trigger-on-Release
 * - Wheel Folder (<=6 radial sectors, hold-slide-release) & List Folder (<=10 2x5 keys, hold/lock supported)
 * - Structured Visual Macro Steps (Click/Down/Up/Wait) with 3 trigger modes (Single, HoldLoop, ToggleLoop)
 * - UU Function Keys: Hide All, Magnifier 2x, Right-Click Mode, Keyboard Input, Screen Tap
 * - Scroll Bar, Dynamic/Custom-Keys WASD Wheel, Look Pad, Xbox Joysticks & Buttons
 * - Per-scheme 3D Camera Control config + full backward compatibility with legacy profiles 0..5.
 */
public class VirtualButtonConfig {
    public static final int PROFILE_OFF = 0;
    public static final int PROFILE_DESKTOP = 1;
    public static final int PROFILE_FPS = 2;
    public static final int PROFILE_RPG = 3;
    public static final int PROFILE_GAMEPAD = 4;
    public static final int PROFILE_CUSTOM = 5;
    public static final int PROFILE_COUNT = 6;
    public static final int PROFILE_GAMING = PROFILE_FPS;

    // Control Types
    public static final String TYPE_KEY          = "KEY";
    public static final String TYPE_MOUSE        = "MOUSE";
    public static final String TYPE_MACRO        = "MACRO";
    public static final String TYPE_COMBO        = "COMBO";
    public static final String TYPE_WASD         = "WASD";
    public static final String TYPE_LOOK_PAD     = "LOOK_PAD";
    public static final String TYPE_JOYSTICK_L   = "JOYSTICK_L";
    public static final String TYPE_JOYSTICK_R   = "JOYSTICK_R";
    public static final String TYPE_GP_BTN       = "GP_BTN";
    public static final String TYPE_WHEEL_FOLDER = "WHEEL_FOLDER";
    public static final String TYPE_LIST_FOLDER  = "LIST_FOLDER";
    public static final String TYPE_SCROLL_BAR   = "SCROLL_BAR";
    public static final String TYPE_FUNC         = "FUNC";
    public static final String TYPE_SCREEN_TAP   = "SCREEN_TAP";

    // Function Key Actions (for TYPE_FUNC)
    public static final String FUNC_HIDE_ALL        = "FUNC_HIDE_ALL";
    public static final String FUNC_MAGNIFIER       = "FUNC_MAGNIFIER";
    public static final String FUNC_RIGHT_CLICK     = "FUNC_RIGHT_CLICK";
    public static final String FUNC_KEYBOARD        = "FUNC_KEYBOARD";

    // Trigger Modes for KEY / MOUSE / COMBO / GP_BTN / SCREEN_TAP
    public static final int TRIGGER_NORMAL     = 0; // Hold while pressed
    public static final int TRIGGER_TOGGLE     = 1; // Tap to lock/unlock
    public static final int TRIGGER_RAPID_FIRE = 2; // Hold to rapid-fire repeat
    public static final int TRIGGER_ON_RELEASE = 3; // Fire tap on finger up

    // Macro Loop Modes for TYPE_MACRO
    public static final int MACRO_SINGLE      = 0; // Run once on tap
    public static final int MACRO_HOLD_LOOP   = 1; // Loop while held
    public static final int MACRO_TOGGLE_LOOP = 2; // Tap to start/stop loop

    // Macro Step Kinds
    public static final String STEP_CLICK = "CLICK"; // Down + holdMs + Up
    public static final String STEP_DOWN  = "DOWN";  // Press & hold
    public static final String STEP_UP    = "UP";    // Release
    public static final String STEP_WAIT  = "WAIT";  // Pause durationMs

    private static final String PREFS = "moonshine_vcontrols_v3";
    private static final String KEY_SCHEMES_JSON = "uu_schemes_v1";
    private static final String KEY_SCHEMES_BACKUP_JSON = "uu_schemes_v1_bak";
    private static final String KEY_ACTIVE_SCHEME_ID = "uu_active_scheme_id";
    private static final String SHARE_PREFIX = "NLK1:";

    public static String profileShortName(int profile) {
        switch (profile) {
            case PROFILE_DESKTOP: return "办公快捷";
            case PROFILE_FPS:     return "FPS 射击";
            case PROFILE_RPG:     return "RPG 动作";
            case PROFILE_GAMEPAD: return "Xbox 手柄";
            case PROFILE_CUSTOM:  return "自定义";
            default:              return "已关闭";
        }
    }

    public static String getProfileLabel(int profile) {
        switch (profile) {
            case PROFILE_DESKTOP: return "⌨ 桌面办公";
            case PROFILE_FPS:     return "🔫 FPS 射击";
            case PROFILE_RPG:     return "⚔ 动作 RPG";
            case PROFILE_GAMEPAD: return "🎮 Xbox 手柄";
            case PROFILE_CUSTOM:  return "⭐ 自定义方案";
            default:              return "虚拟键: 关";
        }
    }

    public static String getProfileShortName(int profile) {
        switch (profile) {
            case PROFILE_DESKTOP: return "桌面";
            case PROFILE_FPS:     return "FPS";
            case PROFILE_RPG:     return "RPG";
            case PROFILE_GAMEPAD: return "手柄";
            case PROFILE_CUSTOM:  return "自定义";
            default:              return "关闭";
        }
    }

    public static String triggerModeLabel(int mode) {
        switch (mode) {
            case TRIGGER_TOGGLE:     return "点击锁定";
            case TRIGGER_RAPID_FIRE: return "长按连发";
            case TRIGGER_ON_RELEASE: return "抬起触发";
            default:                 return "常规按住";
        }
    }

    public static String macroLoopLabel(int mode) {
        switch (mode) {
            case MACRO_HOLD_LOOP:   return "长按循环";
            case MACRO_TOGGLE_LOOP: return "开关循环";
            default:                return "单次执行";
        }
    }

    // ==================== 3D CAMERA CONFIG ====================

    public static class Cam3dConfig {
        public boolean enabled = false;
        /** 0=跟随鼠标移动, 1=左键按住拖拽, 2=右键按住拖拽, 3=中键按住拖拽 */
        public int triggerMode = 0;
        /** 0=全屏, 1=右半屏 */
        public int region = 0;
        public float sensX = 1.0f;
        public float sensY = 1.0f;
        public boolean autoHideKeys = false;
        public boolean disableBgClick = false;

        public Cam3dConfig copy() {
            Cam3dConfig c = new Cam3dConfig();
            c.enabled = enabled;
            c.triggerMode = triggerMode;
            c.region = region;
            c.sensX = sensX;
            c.sensY = sensY;
            c.autoHideKeys = autoHideKeys;
            c.disableBgClick = disableBgClick;
            return c;
        }

        private static float safeFloat(float v, float fallback, float min, float max) {
            if (Float.isNaN(v) || Float.isInfinite(v)) return fallback;
            return Math.max(min, Math.min(max, v));
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            o.put("triggerMode", triggerMode);
            o.put("region", region);
            o.put("sensX", safeFloat(sensX, 1.0f, 0.2f, 3.5f));
            o.put("sensY", safeFloat(sensY, 1.0f, 0.2f, 3.5f));
            o.put("autoHideKeys", autoHideKeys);
            o.put("disableBgClick", disableBgClick);
            return o;
        }

        public static Cam3dConfig fromJson(JSONObject o) {
            Cam3dConfig c = new Cam3dConfig();
            if (o == null) return c;
            c.enabled = o.optBoolean("enabled", false);
            c.triggerMode = Math.max(0, Math.min(3, o.optInt("triggerMode", 0)));
            c.region = Math.max(0, Math.min(1, o.optInt("region", 0)));
            c.sensX = Math.max(0.2f, Math.min(3.5f, (float) o.optDouble("sensX", 1.0)));
            c.sensY = Math.max(0.2f, Math.min(3.5f, (float) o.optDouble("sensY", 1.0)));
            c.autoHideKeys = o.optBoolean("autoHideKeys", false);
            c.disableBgClick = o.optBoolean("disableBgClick", false);
            return c;
        }
    }

    public static Cam3dConfig loadCam3dConfig(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Cam3dConfig c = new Cam3dConfig();
        c.enabled = sp.getBoolean("cam3d_enabled", false);
        c.triggerMode = Math.max(0, Math.min(3, sp.getInt("cam3d_trigger", 0)));
        c.region = Math.max(0, Math.min(1, sp.getInt("cam3d_region", 0)));
        c.sensX = Math.max(0.2f, Math.min(3.5f, sp.getFloat("cam3d_sens_x", 1.0f)));
        c.sensY = Math.max(0.2f, Math.min(3.5f, sp.getFloat("cam3d_sens_y", 1.0f)));
        c.autoHideKeys = sp.getBoolean("cam3d_auto_hide", false);
        c.disableBgClick = sp.getBoolean("cam3d_disable_bg_click", false);
        return c;
    }

    public static void saveCam3dConfig(Context ctx, Cam3dConfig c) {
        if (c == null) return;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("cam3d_enabled", c.enabled)
                .putInt("cam3d_trigger", c.triggerMode)
                .putInt("cam3d_region", c.region)
                .putFloat("cam3d_sens_x", Float.isNaN(c.sensX) || Float.isInfinite(c.sensX) ? 1.0f : c.sensX)
                .putFloat("cam3d_sens_y", Float.isNaN(c.sensY) || Float.isInfinite(c.sensY) ? 1.0f : c.sensY)
                .putBoolean("cam3d_auto_hide", c.autoHideKeys)
                .putBoolean("cam3d_disable_bg_click", c.disableBgClick)
                .commit();
    }

    // ==================== MACRO STEP & FOLDER SUB-ITEM ====================

    public static class MacroStep {
        public String kind;    // CLICK, DOWN, UP, WAIT
        public String token;   // Key/Mouse/Combo token (empty for WAIT)
        public String label;   // Display label
        public int durationMs; // Hold time for CLICK (default 80ms) or pause time for WAIT (default 200ms)

        public MacroStep(String kind, String token, String label, int durationMs) {
            this.kind = kind != null ? kind : STEP_CLICK;
            this.token = token != null ? token : "";
            this.label = label != null ? label : formatTokenLabel(this.token);
            this.durationMs = Math.max(10, Math.min(5000, durationMs));
        }

        public MacroStep copy() {
            return new MacroStep(kind, token, label, durationMs);
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("kind", kind);
            o.put("token", token);
            o.put("label", label);
            o.put("ms", durationMs);
            return o;
        }

        public static MacroStep fromJson(JSONObject o) {
            String k = o.optString("kind", STEP_CLICK);
            String tok = o.optString("token", "");
            String lbl = o.optString("label", formatTokenLabel(tok));
            int ms = o.optInt("ms", STEP_WAIT.equals(k) ? 200 : 80);
            return new MacroStep(k, tok, lbl, ms);
        }
    }

    public static class FolderSubItem {
        public String id;
        public String type;      // KEY, MOUSE, COMBO, MACRO
        public String label;
        public String action;
        public int triggerMode;  // TRIGGER_NORMAL, TRIGGER_TOGGLE, TRIGGER_RAPID_FIRE
        public int rapidRateHz;  // 2..20
        public List<MacroStep> macroSteps;

        public FolderSubItem(String type, String label, String action) {
            this(type, label, action, TRIGGER_NORMAL);
        }

        public FolderSubItem(String type, String label, String action, int triggerMode) {
            this.id = UUID.randomUUID().toString().substring(0, 6);
            this.type = type != null ? type : TYPE_KEY;
            this.label = label != null ? label : "Key";
            this.action = action != null ? action : "";
            this.triggerMode = triggerMode;
            this.rapidRateHz = 8;
            this.macroSteps = new ArrayList<>();
        }

        public FolderSubItem copy() {
            FolderSubItem c = new FolderSubItem(type, label, action, triggerMode);
            c.rapidRateHz = rapidRateHz;
            if (macroSteps != null) {
                for (MacroStep ms : macroSteps) c.macroSteps.add(ms.copy());
            }
            return c;
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("type", type);
            o.put("label", label);
            o.put("action", action);
            o.put("triggerMode", triggerMode);
            o.put("rapidRateHz", rapidRateHz);
            if (macroSteps != null && !macroSteps.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (MacroStep ms : macroSteps) arr.put(ms.toJson());
                o.put("macroSteps", arr);
            }
            return o;
        }

        public static FolderSubItem fromJson(JSONObject o) {
            FolderSubItem s = new FolderSubItem(
                    o.optString("type", TYPE_KEY),
                    o.optString("label", "Key"),
                    o.optString("action", ""),
                    o.optInt("triggerMode", TRIGGER_NORMAL)
            );
            String sid = o.optString("id", "");
            if (!sid.isEmpty()) s.id = sid;
            s.rapidRateHz = Math.max(2, Math.min(20, o.optInt("rapidRateHz", 8)));
            JSONArray msArr = o.optJSONArray("macroSteps");
            if (msArr != null) {
                for (int i = 0; i < msArr.length(); i++) {
                    JSONObject mo = msArr.optJSONObject(i);
                    if (mo != null) s.macroSteps.add(MacroStep.fromJson(mo));
                }
            }
            return s;
        }
    }

    // ==================== CONTROL ITEM MODEL ====================

    public static class ControlItem {
        public String id;
        public String type;
        public String label;
        public String action;
        public float xPct;        // 0.0 .. 1.0 (center X ratio)
        public float yPct;        // 0.0 .. 1.0 (center Y ratio)
        public float widthDp;
        public float heightDp;
        public float scale;       // 0.5 .. 2.2 individual size multiplier
        public float opacity;     // 0.0 .. 1.0 per-button opacity multiplier (0.0 = fully invisible)
        public int color;         // ARGB
        public boolean round;
        public boolean toggleMode; // Legacy mirror for triggerMode == TRIGGER_TOGGLE
        public int triggerMode;   // 0=Normal, 1=Toggle, 2=RapidFire, 3=OnRelease
        public int rapidRateHz;   // 2..20 clicks/sec for TRIGGER_RAPID_FIRE
        public boolean aimOnDrag; // Hold & slide finger on button to simultaneously rotate 3D camera!
        public boolean sprintLock; // On WASD wheel: push top edge (>88%) to auto-hold Shift sprint!
        public boolean dynamicStick; // On WASD wheel: center follows finger touch-down point!
        public float sensitivity; // For LOOK_PAD, aimOnDrag, or SCROLL_BAR (0.4 .. 3.5)
        public int macroLoopMode; // 0=Single, 1=HoldLoop, 2=ToggleLoop
        public List<MacroStep> macroSteps;   // Structured macro sequence (for TYPE_MACRO)
        public List<FolderSubItem> subItems; // For TYPE_WHEEL_FOLDER (<=6) & TYPE_LIST_FOLDER (<=10)

        public ControlItem(String type, String label, String action,
                           float xPct, float yPct, float widthDp, float heightDp,
                           int color, boolean round, boolean toggleMode, float sensitivity) {
            this(type, label, action, xPct, yPct, widthDp, heightDp, color, round, toggleMode, false, false, sensitivity);
        }

        public ControlItem(String type, String label, String action,
                           float xPct, float yPct, float widthDp, float heightDp,
                           int color, boolean round, boolean toggleMode,
                           boolean aimOnDrag, boolean sprintLock, float sensitivity) {
            this.id = UUID.randomUUID().toString().substring(0, 8);
            this.type = type;
            this.label = label;
            this.action = action;
            this.xPct = xPct;
            this.yPct = yPct;
            this.widthDp = widthDp;
            this.heightDp = heightDp;
            this.scale = 1.0f;
            this.opacity = 1.0f;
            this.color = color;
            this.round = round;
            this.toggleMode = toggleMode;
            this.triggerMode = toggleMode ? TRIGGER_TOGGLE : TRIGGER_NORMAL;
            this.rapidRateHz = 8;
            this.aimOnDrag = aimOnDrag;
            this.sprintLock = sprintLock;
            this.dynamicStick = false;
            this.sensitivity = sensitivity;
            this.macroLoopMode = MACRO_SINGLE;
            this.macroSteps = new ArrayList<>();
            this.subItems = new ArrayList<>();
        }

        public int effectiveTriggerMode() {
            if (triggerMode != TRIGGER_NORMAL) return triggerMode;
            return toggleMode ? TRIGGER_TOGGLE : TRIGGER_NORMAL;
        }

        public void setTriggerMode(int mode) {
            this.triggerMode = Math.max(0, Math.min(3, mode));
            this.toggleMode = (this.triggerMode == TRIGGER_TOGGLE);
        }

        public ControlItem duplicate() {
            try {
                ControlItem c = fromJson(toJson());
                c.id = UUID.randomUUID().toString().substring(0, 8);
                c.xPct = Math.min(0.92f, xPct + 0.05f);
                c.yPct = Math.min(0.90f, yPct + 0.06f);
                return c;
            } catch (Exception e) {
                ControlItem c = new ControlItem(type, label, action,
                        Math.min(0.92f, xPct + 0.05f), Math.min(0.90f, yPct + 0.06f),
                        widthDp, heightDp, color, round, toggleMode, aimOnDrag, sprintLock, sensitivity);
                c.scale = scale;
                c.opacity = opacity;
                return c;
            }
        }

        private static float cleanFloat(float v, float def, float min, float max) {
            if (Float.isNaN(v) || Float.isInfinite(v)) return def;
            return Math.max(min, Math.min(max, v));
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id != null ? id : UUID.randomUUID().toString().substring(0, 8));
            o.put("type", type != null ? type : TYPE_KEY);
            o.put("label", label != null ? label : "Key");
            o.put("action", action != null ? action : "");
            o.put("xPct", cleanFloat(xPct, 0.5f, 0.0f, 1.0f));
            o.put("yPct", cleanFloat(yPct, 0.5f, 0.0f, 1.0f));
            o.put("widthDp", cleanFloat(widthDp, 54f, 20f, 500f));
            o.put("heightDp", cleanFloat(heightDp, 44f, 20f, 500f));
            o.put("scale", cleanFloat(scale, 1.0f, 0.50f, 2.20f));
            o.put("opacity", cleanFloat(opacity, 1.0f, 0.0f, 1.0f));
            o.put("color", color);
            o.put("round", round);
            o.put("toggleMode", toggleMode);
            o.put("triggerMode", effectiveTriggerMode());
            o.put("rapidRateHz", rapidRateHz);
            o.put("aimOnDrag", aimOnDrag);
            o.put("sprintLock", sprintLock);
            o.put("dynamicStick", dynamicStick);
            o.put("sensitivity", cleanFloat(sensitivity, 1.2f, 0.2f, 4.0f));
            o.put("macroLoopMode", macroLoopMode);
            if (macroSteps != null && !macroSteps.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (MacroStep ms : macroSteps) arr.put(ms.toJson());
                o.put("macroSteps", arr);
            }
            if (subItems != null && !subItems.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (FolderSubItem si : subItems) arr.put(si.toJson());
                o.put("subItems", arr);
            }
            return o;
        }

        public static ControlItem fromJson(JSONObject o) {
            boolean legToggle = o.optBoolean("toggleMode", false);
            ControlItem c = new ControlItem(
                    o.optString("type", TYPE_KEY),
                    o.optString("label", "Key"),
                    o.optString("action", "SPACE"),
                    cleanFloat((float) o.optDouble("xPct", 0.5), 0.5f, 0.0f, 1.0f),
                    cleanFloat((float) o.optDouble("yPct", 0.5), 0.5f, 0.0f, 1.0f),
                    cleanFloat((float) o.optDouble("widthDp", 54), 54f, 20f, 500f),
                    cleanFloat((float) o.optDouble("heightDp", 44), 44f, 20f, 500f),
                    o.optInt("color", 0xCC1E2430),
                    o.optBoolean("round", false),
                    legToggle,
                    o.optBoolean("aimOnDrag", false),
                    o.optBoolean("sprintLock", false),
                    cleanFloat((float) o.optDouble("sensitivity", 1.2), 1.2f, 0.2f, 4.0f)
            );
            String sid = o.optString("id", "");
            if (!sid.isEmpty()) c.id = sid;
            c.scale = cleanFloat((float) o.optDouble("scale", 1.0), 1.0f, 0.50f, 2.20f);
            c.opacity = cleanFloat((float) o.optDouble("opacity", 1.0), 1.0f, 0.0f, 1.0f);
            if (o.has("triggerMode")) {
                c.setTriggerMode(o.optInt("triggerMode", legToggle ? TRIGGER_TOGGLE : TRIGGER_NORMAL));
            }
            c.rapidRateHz = Math.max(2, Math.min(20, o.optInt("rapidRateHz", 8)));
            c.dynamicStick = o.optBoolean("dynamicStick", false);
            c.macroLoopMode = Math.max(0, Math.min(2, o.optInt("macroLoopMode", MACRO_SINGLE)));
            JSONArray msArr = o.optJSONArray("macroSteps");
            if (msArr != null) {
                for (int i = 0; i < msArr.length(); i++) {
                    JSONObject mo = msArr.optJSONObject(i);
                    if (mo != null) c.macroSteps.add(MacroStep.fromJson(mo));
                }
            }
            JSONArray siArr = o.optJSONArray("subItems");
            if (siArr != null) {
                for (int i = 0; i < siArr.length(); i++) {
                    JSONObject so = siArr.optJSONObject(i);
                    if (so != null) c.subItems.add(FolderSubItem.fromJson(so));
                }
            }
            return c;
        }
    }

    // ==================== SCHEME MODEL (UNLIMITED SCHEMES + OFFICIAL LIBRARY + SHARE CODES) ====================

    public static class KeymapScheme {
        public String id;
        public String name;
        public String category;   // "动作RPG", "FPS射击", "MMO网游", "办公与手柄", "自定义"
        public String subtitle;
        public boolean official;  // Official preset template vs user-saved scheme
        public Cam3dConfig cam3d = new Cam3dConfig();
        public List<ControlItem> items = new ArrayList<>();

        public KeymapScheme(String id, String name, String category, String subtitle, boolean official) {
            this.id = id;
            this.name = name;
            this.category = category;
            this.subtitle = subtitle;
            this.official = official;
        }

        public KeymapScheme deepCopyWithNewId(String newName) {
            KeymapScheme copy = new KeymapScheme(
                    "usr_" + UUID.randomUUID().toString().substring(0, 8),
                    newName != null && !newName.trim().isEmpty() ? newName.trim() : name,
                    "自定义",
                    subtitle,
                    false
            );
            copy.cam3d = cam3d != null ? cam3d.copy() : new Cam3dConfig();
            copy.items = deepCopyList(items);
            return copy;
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("category", category);
            o.put("subtitle", subtitle);
            o.put("official", official);
            o.put("cam3d", (cam3d != null ? cam3d : new Cam3dConfig()).toJson());
            JSONArray arr = new JSONArray();
            for (ControlItem it : items) arr.put(it.toJson());
            o.put("items", arr);
            return o;
        }

        public static KeymapScheme fromJson(JSONObject o) {
            KeymapScheme s = new KeymapScheme(
                    o.optString("id", "usr_" + UUID.randomUUID().toString().substring(0, 8)),
                    o.optString("name", "未命名方案"),
                    o.optString("category", "自定义"),
                    o.optString("subtitle", ""),
                    o.optBoolean("official", false)
            );
            JSONObject c3 = o.optJSONObject("cam3d");
            if (c3 != null) s.cam3d = Cam3dConfig.fromJson(c3);
            JSONArray arr = o.optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject io = arr.optJSONObject(i);
                    if (io != null) s.items.add(ControlItem.fromJson(io));
                }
            }
            return s;
        }
    }

    /**
     * Loads all user-saved schemes (auto-seeding default starter schemes on first run).
     */
    public static List<KeymapScheme> loadUserSchemes(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String primaryRaw = sp.getString(KEY_SCHEMES_JSON, null);
        if (primaryRaw != null) {
            return parseSchemesJson(primaryRaw);
        }
        String backupRaw = sp.getString(KEY_SCHEMES_BACKUP_JSON, null);
        if (backupRaw != null) {
            List<KeymapScheme> backup = parseSchemesJson(backupRaw);
            if (!backup.isEmpty()) return backup;
        }
        List<KeymapScheme> list = new ArrayList<>();
        // First run only: seed with top official schemes so "我的方案" is immediately rich & ready to edit
        List<KeymapScheme> defaults = buildOfficialSchemes();
        for (int i = 0; i < Math.min(4, defaults.size()); i++) {
            KeymapScheme clone = defaults.get(i).deepCopyWithNewId(defaults.get(i).name);
            clone.id = "my_" + defaults.get(i).id;
            list.add(clone);
        }
        saveUserSchemes(ctx, list);
        return list;
    }

    private static List<KeymapScheme> parseSchemesJson(String raw) {
        List<KeymapScheme> list = new ArrayList<>();
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) list.add(KeymapScheme.fromJson(o));
                }
            } catch (Exception ignored) {}
        }
        return list;
    }

    public static void saveUserSchemes(Context ctx, List<KeymapScheme> schemes) {
        try {
            JSONArray arr = new JSONArray();
            if (schemes != null) {
                for (KeymapScheme s : schemes) arr.put(s.toJson());
            }
            String json = arr.toString();
            SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
            ed.putString(KEY_SCHEMES_JSON, json);
            ed.putString(KEY_SCHEMES_BACKUP_JSON, json);
            ed.commit();
        } catch (Exception ignored) {}
    }

    public static void upsertUserScheme(Context ctx, KeymapScheme scheme) {
        if (scheme == null) return;
        List<KeymapScheme> list = loadUserSchemes(ctx);
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(scheme.id)) {
                list.set(i, scheme);
                found = true;
                break;
            }
        }
        if (!found) list.add(0, scheme);
        saveUserSchemes(ctx, list);
    }

    public static void deleteUserScheme(Context ctx, String schemeId) {
        List<KeymapScheme> list = loadUserSchemes(ctx);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).id.equals(schemeId)) list.remove(i);
        }
        saveUserSchemes(ctx, list);
    }

    public static String loadActiveSchemeId(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ACTIVE_SCHEME_ID, "");
    }

    public static void saveActiveSchemeId(Context ctx, String schemeId) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_ACTIVE_SCHEME_ID, schemeId == null ? "" : schemeId)
                .commit();
    }

    public static KeymapScheme findSchemeById(Context ctx, String id) {
        if (id == null || id.isEmpty()) return null;
        for (KeymapScheme s : loadUserSchemes(ctx)) {
            if (id.equals(s.id)) return s;
        }
        for (KeymapScheme s : buildOfficialSchemes()) {
            if (id.equals(s.id)) return s;
        }
        return null;
    }

    /**
     * Exports a scheme into a compact UU-style share code (NLK1:<gzip+base64>).
     */
    public static String exportShareCode(KeymapScheme scheme) throws Exception {
        byte[] utf8 = scheme.toJson().toString().getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(baos)) {
            gz.write(utf8);
        }
        return SHARE_PREFIX + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
    }

    /**
     * Imports a scheme from an NLK1: share code (or raw JSON fallback).
     */
    public static KeymapScheme importShareCode(String rawCode) throws Exception {
        if (rawCode == null) throw new IllegalArgumentException("分享码为空");
        String trimmed = rawCode.trim();
        int prefixIdx = trimmed.indexOf(SHARE_PREFIX);
        if (prefixIdx > 0) {
            trimmed = trimmed.substring(prefixIdx).trim();
            int ws = 0;
            while (ws < trimmed.length() && !Character.isWhitespace(trimmed.charAt(ws))) ws++;
            trimmed = trimmed.substring(0, ws);
        }
        String jsonStr;
        if (trimmed.startsWith(SHARE_PREFIX)) {
            byte[] compressed = Base64.decode(trimmed.substring(SHARE_PREFIX.length()).trim(), Base64.DEFAULT);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            final int maxBytes = 256 * 1024;
            try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
                byte[] buf = new byte[2048];
                int n;
                while ((n = gz.read(buf)) > 0) {
                    if (baos.size() + n > maxBytes) {
                        throw new IllegalArgumentException("分享码数据过大");
                    }
                    baos.write(buf, 0, n);
                }
            }
            jsonStr = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } else if (trimmed.startsWith("{")) {
            jsonStr = trimmed;
        } else {
            throw new IllegalArgumentException("无效的方案分享码（需以 NLK1: 开头）");
        }
        KeymapScheme parsed = KeymapScheme.fromJson(new JSONObject(jsonStr));
        parsed.id = "imp_" + UUID.randomUUID().toString().substring(0, 8);
        parsed.official = false;
        return parsed;
    }

    // ==================== OFFICIAL UU-STYLE PRESET LIBRARY ====================

    public static List<KeymapScheme> buildOfficialSchemes() {
        List<KeymapScheme> out = new ArrayList<>();

        // 1. 原神 (Genshin Impact)
        {
            KeymapScheme s = new KeymapScheme("off_genshin", "原神", "动作RPG", "3D视角 + 轮盘功能夹 + 切人大招宏", true);
            s.cam3d.enabled = true; s.cam3d.triggerMode = 0; s.cam3d.region = 0; s.cam3d.autoHideKeys = true; s.cam3d.disableBgClick = true;
            s.items.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.72f, 148, 148, 0x99141923, true, false, false, true, 1f));
            s.items.add(new ControlItem(TYPE_MOUSE, "普攻", "MOUSE_L", 0.87f, 0.75f, 70, 70, 0xCC1E2634, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_MOUSE, "冲刺", "MOUSE_R", 0.75f, 0.84f, 56, 56, 0xCC1E2634, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "战技 E", "E", 0.77f, 0.63f, 56, 56, 0xCC2B3447, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "大招 Q", "Q", 0.88f, 0.52f, 56, 56, 0xCCD97706, true, false, false, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "跳跃", "SPACE", 0.94f, 0.63f, 48, 48, 0xCC1E2634, true, false, false, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "交互 F", "F", 0.66f, 0.71f, 48, 48, 0xCC1E2634, true, false, false, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "1", "1", 0.94f, 0.22f, 40, 36, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "2", "2", 0.94f, 0.32f, 40, 36, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "3", "3", 0.94f, 0.42f, 40, 36, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "4", "4", 0.86f, 0.22f, 40, 36, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "Alt", "ALT", 0.06f, 0.42f, 46, 36, 0xCC1E2634, false, false, 1f));
            // Wheel folder for Genshin UI shortcuts
            ControlItem wf = new ControlItem(TYPE_WHEEL_FOLDER, "菜单盘", "WHEEL_FOLDER", 0.07f, 0.24f, 54, 54, 0xCC2563EB, true, false, 1f);
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "地图 M", "M"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "背包 B", "B"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "角色 C", "C"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "任务 J", "J"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "派蒙", "ESC"));
            wf.subItems.add(new FolderSubItem(TYPE_MOUSE, "视野", "MOUSE_M"));
            s.items.add(wf);
            // Macro: Switch to Char 1 + Wait 280ms + Ult Q
            ControlItem mac = new ControlItem(TYPE_MACRO, "⚡切人大招", "1,WAIT:280,Q", 0.77f, 0.42f, 68, 38, 0xCC6D28D9, false, false, 1f);
            mac.macroSteps.add(new MacroStep(STEP_CLICK, "1", "1", 70));
            mac.macroSteps.add(new MacroStep(STEP_WAIT, "", "停顿", 280));
            mac.macroSteps.add(new MacroStep(STEP_CLICK, "Q", "Q", 80));
            s.items.add(mac);
            s.items.add(new ControlItem(TYPE_FUNC, "隐键", FUNC_HIDE_ALL, 0.16f, 0.24f, 44, 34, 0x991E2634, false, false, 1f));
            out.add(s);
        }

        // 2. 永劫无间 (Naraka: Bladepoint)
        {
            KeymapScheme s = new KeymapScheme("off_naraka", "永劫无间", "动作RPG", "一键振刀组合键 + 飞索 + 3D跟随视角", true);
            s.cam3d.enabled = true; s.cam3d.triggerMode = 0; s.cam3d.region = 0; s.cam3d.autoHideKeys = true; s.cam3d.disableBgClick = true;
            s.items.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.72f, 148, 148, 0x99141923, true, false, false, true, 1f));
            s.items.add(new ControlItem(TYPE_MOUSE, "左蓄", "MOUSE_L", 0.87f, 0.75f, 68, 68, 0xCCDC2626, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_MOUSE, "右蓄", "MOUSE_R", 0.94f, 0.57f, 60, 60, 0xCC0284C7, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_COMBO, "振刀", "MOUSE_L,MOUSE_R", 0.76f, 0.67f, 58, 58, 0xCCD97706, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "闪避", "SHIFT", 0.76f, 0.85f, 56, 46, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "跳跃", "SPACE", 0.65f, 0.85f, 56, 44, 0xCC1E2634, false, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "蹲 C", "C", 0.65f, 0.71f, 46, 46, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "飞索 Q", "Q", 0.85f, 0.45f, 54, 54, 0xCC0D9488, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "技能 F", "F", 0.75f, 0.48f, 52, 52, 0xCC6D28D9, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "奥义 V", "V", 0.93f, 0.36f, 52, 52, 0xCCB45309, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "交互 E", "E", 0.66f, 0.56f, 46, 46, 0xCC1E2634, true, false, 1f));
            ControlItem lf = new ControlItem(TYPE_LIST_FOLDER, "道具栏", "LIST_FOLDER", 0.08f, 0.26f, 58, 40, 0xCC2563EB, false, false, 1f);
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "武器 1", "1"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "武器 2", "2"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "吃药 4", "4"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "背包 Tab", "TAB"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "地图 M", "M"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "菜单 Esc", "ESC"));
            s.items.add(lf);
            out.add(s);
        }

        // 3. FPS 射击通用 (三角洲 / CS2 / APEX / PUBG)
        {
            KeymapScheme s = new KeymapScheme("off_fps", "FPS 射击通用", "FPS射击", "双开火键 + 边按边瞄 + 上推疾跑 + 瞬镜宏", true);
            s.cam3d.enabled = true; s.cam3d.triggerMode = 0; s.cam3d.region = 1; s.cam3d.autoHideKeys = true; s.cam3d.disableBgClick = true;
            s.items.addAll(buildDefaultProfile(PROFILE_FPS));
            out.add(s);
        }

        // 4. 鸣潮 (Wuthering Waves)
        {
            KeymapScheme s = new KeymapScheme("off_wuwa", "鸣潮", "动作RPG", "声骸 Q + 共鸣解放 R + 钩索 T + 轮切连招", true);
            s.cam3d.enabled = true; s.cam3d.triggerMode = 0; s.cam3d.region = 0; s.cam3d.autoHideKeys = true; s.cam3d.disableBgClick = true;
            s.items.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.72f, 148, 148, 0x99141923, true, false, false, true, 1f));
            s.items.add(new ControlItem(TYPE_MOUSE, "普攻", "MOUSE_L", 0.87f, 0.75f, 70, 70, 0xCC1E2634, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_MOUSE, "闪避", "MOUSE_R", 0.75f, 0.84f, 56, 56, 0xCC0284C7, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "共鸣 E", "E", 0.76f, 0.63f, 54, 54, 0xCC6D28D9, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "声骸 Q", "Q", 0.86f, 0.53f, 54, 54, 0xCC0D9488, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "大招 R", "R", 0.94f, 0.45f, 54, 54, 0xCCD97706, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "跳跃", "SPACE", 0.94f, 0.63f, 48, 48, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "探索 T", "T", 0.66f, 0.65f, 48, 48, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "交互 F", "F", 0.66f, 0.78f, 46, 46, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "1", "1", 0.94f, 0.20f, 38, 34, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "2", "2", 0.94f, 0.29f, 38, 34, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "3", "3", 0.94f, 0.37f, 38, 34, 0xCC1E2634, true, false, 1f));
            ControlItem wf = new ControlItem(TYPE_WHEEL_FOLDER, "功能盘", "WHEEL_FOLDER", 0.08f, 0.26f, 54, 54, 0xCC2563EB, true, false, 1f);
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "地图 M", "M"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "背包 B", "B"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "角色 C", "C"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "菜单", "ESC"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "切鼠标", "ALT"));
            s.items.add(wf);
            out.add(s);
        }

        // 5. 黑神话：悟空 (Black Myth: Wukong)
        {
            KeymapScheme s = new KeymapScheme("off_wukong", "黑神话：悟空", "动作RPG", "轻重棍 + 翻滚 + 葫芦 + 奇术1~4 + 锁定中键", true);
            s.cam3d.enabled = true; s.cam3d.triggerMode = 0; s.cam3d.region = 0; s.cam3d.autoHideKeys = true; s.cam3d.disableBgClick = true;
            s.items.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.72f, 148, 148, 0x99141923, true, false, false, true, 1f));
            s.items.add(new ControlItem(TYPE_MOUSE, "轻棍", "MOUSE_L", 0.87f, 0.75f, 70, 70, 0xCCD97706, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_MOUSE, "重棍", "MOUSE_R", 0.94f, 0.56f, 60, 60, 0xCCDC2626, true, false, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "翻滚", "SPACE", 0.75f, 0.84f, 60, 52, 0xCC0284C7, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "跳跃", "CTRL", 0.65f, 0.84f, 48, 44, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "葫芦 R", "R", 0.10f, 0.36f, 54, 46, 0xCC0D9488, true, false, 1f));
            s.items.add(new ControlItem(TYPE_MOUSE, "锁定", "MOUSE_M", 0.86f, 0.38f, 48, 42, 0xCC1E2634, false, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "1 定身", "1", 0.74f, 0.63f, 48, 44, 0xCC6D28D9, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "2 铜头", "2", 0.82f, 0.52f, 48, 44, 0xCC6D28D9, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "3 毫毛", "3", 0.74f, 0.45f, 48, 44, 0xCC6D28D9, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "4 变身", "4", 0.65f, 0.55f, 48, 44, 0xCCB45309, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "交互 E", "E", 0.65f, 0.69f, 46, 46, 0xCC1E2634, true, false, 1f));
            out.add(s);
        }

        // 6. 魔兽世界 / 逆水寒 MMO 通用 (Right-drag 3D + Wheel/List Folders + Scroll Bar)
        {
            KeymapScheme s = new KeymapScheme("off_mmo", "魔兽世界 / 逆水寒 MMO", "MMO网游", "右键3D视角 + 爆发轮盘夹 + 列表功能夹 + 视距滚轮条", true);
            s.cam3d.enabled = true; s.cam3d.triggerMode = 2; s.cam3d.region = 0; s.cam3d.autoHideKeys = false; s.cam3d.disableBgClick = false;
            s.items.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.72f, 146, 146, 0x99141923, true, false, false, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "1", "1", 0.66f, 0.84f, 48, 48, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "2", "2", 0.74f, 0.84f, 48, 48, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "3", "3", 0.82f, 0.84f, 48, 48, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "4", "4", 0.90f, 0.84f, 48, 48, 0xCC1E2634, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "5", "5", 0.74f, 0.68f, 48, 48, 0xCC2B3447, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "6", "6", 0.82f, 0.68f, 48, 48, 0xCC2B3447, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "跳", "SPACE", 0.92f, 0.68f, 52, 52, 0xCC0D9488, true, false, 1f));
            s.items.add(new ControlItem(TYPE_KEY, "切目标", "TAB", 0.66f, 0.68f, 50, 42, 0xCC0284C7, false, false, 1f));
            s.items.add(new ControlItem(TYPE_SCROLL_BAR, "视距", "SCROLL_BAR", 0.95f, 0.36f, 38, 126, 0xAA1E2634, false, false, 1.0f));
            ControlItem wf = new ControlItem(TYPE_WHEEL_FOLDER, "爆发盘", "WHEEL_FOLDER", 0.84f, 0.50f, 58, 58, 0xCC6D28D9, true, false, 1f);
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "技能 Q", "Q"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "技能 E", "E"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "技能 R", "R"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "保命 F", "F"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "打断 G", "G"));
            wf.subItems.add(new FolderSubItem(TYPE_KEY, "坐骑 Z", "Z"));
            s.items.add(wf);
            ControlItem lf = new ControlItem(TYPE_LIST_FOLDER, "常用菜单", "LIST_FOLDER", 0.08f, 0.25f, 68, 38, 0xCC2563EB, false, false, 1f);
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "背包 B", "B"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "地图 M", "M"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "任务 L", "L"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "角色 C", "C"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "天赋 N", "N"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "自动跑", "NUMLOCK"));
            lf.subItems.add(new FolderSubItem(TYPE_KEY, "菜单 Esc", "ESC"));
            s.items.add(lf);
            s.items.add(new ControlItem(TYPE_FUNC, "聊天", FUNC_KEYBOARD, 0.18f, 0.25f, 52, 38, 0xCC1E2634, false, false, 1f));
            out.add(s);
        }

        // 7. 桌面办公全能
        {
            KeymapScheme s = new KeymapScheme("off_desktop", "桌面办公全能", "办公与手柄", "修饰键锁定 + 滚轮条 + 右键模式 + 放大镜 + 常用快捷键", true);
            s.cam3d.enabled = false;
            s.items.addAll(buildDefaultProfile(PROFILE_DESKTOP));
            s.items.add(new ControlItem(TYPE_SCROLL_BAR, "滚轮", "SCROLL_BAR", 0.95f, 0.42f, 38, 130, 0xAA1E2634, false, false, 1.0f));
            s.items.add(new ControlItem(TYPE_FUNC, "右键模式", FUNC_RIGHT_CLICK, 0.08f, 0.56f, 66, 36, 0xCC0284C7, false, true, 1f));
            s.items.add(new ControlItem(TYPE_FUNC, "🔍放大", FUNC_MAGNIFIER, 0.18f, 0.56f, 60, 36, 0xCC0D9488, false, false, 1f));
            s.items.add(new ControlItem(TYPE_FUNC, "⌨输入法", FUNC_KEYBOARD, 0.28f, 0.56f, 62, 36, 0xCC1E2634, false, false, 1f));
            out.add(s);
        }

        // 8. Xbox 精英手柄
        {
            KeymapScheme s = new KeymapScheme("off_xbox", "Xbox 精英手柄", "办公与手柄", "双模拟摇杆 + 线性扳机 + ABXY + 十字键", true);
            s.cam3d.enabled = false;
            s.items.addAll(buildDefaultProfile(PROFILE_GAMEPAD));
            out.add(s);
        }

        return out;
    }

    // ==================== LEGACY PROFILE COMPATIBILITY ====================

    public static String loadProfileCustomName(Context ctx, int profile) {
        String custom = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("profile_name_" + profile, "");
        if (custom != null && !custom.trim().isEmpty()) return custom.trim();
        return profileShortName(profile);
    }

    public static void saveProfileCustomName(Context ctx, int profile, String name) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("profile_name_" + profile, name == null ? "" : name.trim())
                .apply();
    }

    public static List<ControlItem> deepCopyList(List<ControlItem> src) {
        List<ControlItem> out = new ArrayList<>();
        if (src == null) return out;
        for (ControlItem it : src) {
            try {
                out.add(ControlItem.fromJson(it.toJson()));
            } catch (Exception ignored) {}
        }
        return out;
    }

    public static float loadGlobalScale(Context ctx) {
        return Math.max(0.65f, Math.min(1.60f,
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat("global_scale", 1.0f)));
    }

    public static void saveGlobalScale(Context ctx, float scale) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat("global_scale", scale).apply();
    }

    public static float loadGlobalAlpha(Context ctx) {
        return Math.max(0.25f, Math.min(1.0f,
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat("global_alpha", 0.78f)));
    }

    public static void saveGlobalAlpha(Context ctx, float alpha) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat("global_alpha", alpha).apply();
    }

    public static float loadCameraSensitivity(Context ctx) {
        return Math.max(0.4f, Math.min(3.5f,
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat("cam_sens", 1.5f)));
    }

    public static void saveCameraSensitivity(Context ctx, float sens) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat("cam_sens", sens).apply();
    }

    public static boolean loadSnapToGrid(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("snap_grid_free_v2", false);
    }

    public static void saveSnapToGrid(Context ctx, boolean snap) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("snap_grid_free_v2", snap).apply();
    }

    public static List<ControlItem> loadProfile(Context ctx, int profile) {
        if (profile == PROFILE_OFF) return new ArrayList<>();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = sp.getString("profile_" + profile, null);
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                List<ControlItem> list = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    list.add(ControlItem.fromJson(arr.getJSONObject(i)));
                }
                return list;
            } catch (Exception ignored) {}
        }
        return buildDefaultProfile(profile);
    }

    public static void saveProfile(Context ctx, int profile, List<ControlItem> items) {
        if (profile == PROFILE_OFF) return;
        try {
            JSONArray arr = new JSONArray();
            for (ControlItem it : items) {
                arr.put(it.toJson());
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString("profile_" + profile, arr.toString())
                    .commit();
        } catch (Exception ignored) {}
    }

    public static List<ControlItem> resetProfile(Context ctx, int profile) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove("profile_" + profile)
                .apply();
        return buildDefaultProfile(profile);
    }

    public static List<ControlItem> buildDefaultProfile(int profile) {
        List<ControlItem> list = new ArrayList<>();
        if (profile == PROFILE_DESKTOP) {
            list.add(new ControlItem(TYPE_KEY, "Ctrl", "CTRL", 0.06f, 0.77f, 48, 36, 0xCC111C28, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "Alt", "ALT", 0.14f, 0.77f, 46, 36, 0xCC111C28, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "Shift", "SHIFT", 0.22f, 0.77f, 52, 36, 0xCC111C28, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "Win", "WIN", 0.30f, 0.77f, 46, 36, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_MOUSE, "左键", "MOUSE_L", 0.40f, 0.77f, 54, 36, 0xCC0D9488, false, false, 1f));
            list.add(new ControlItem(TYPE_MOUSE, "右键", "MOUSE_R", 0.49f, 0.77f, 54, 36, 0xCC0284C7, false, false, 1f));
            list.add(new ControlItem(TYPE_MOUSE, "滚↑", "WHEEL_UP", 0.58f, 0.77f, 46, 36, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_MOUSE, "滚↓", "WHEEL_DOWN", 0.66f, 0.77f, 46, 36, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_MACRO, "复制", "CTRL+C", 0.75f, 0.77f, 50, 36, 0xCC4338CA, false, false, 1f));
            list.add(new ControlItem(TYPE_MACRO, "粘贴", "CTRL+V", 0.83f, 0.77f, 50, 36, 0xCC4338CA, false, false, 1f));
            list.add(new ControlItem(TYPE_MACRO, "任务管理", "CTRL+SHIFT+ESC", 0.93f, 0.77f, 66, 36, 0xCC991B1B, false, false, 1f));

            list.add(new ControlItem(TYPE_KEY, "Esc", "ESC", 0.06f, 0.90f, 46, 36, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Tab", "TAB", 0.14f, 0.90f, 46, 36, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Space", "SPACE", 0.24f, 0.90f, 66, 36, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Enter", "ENTER", 0.35f, 0.90f, 54, 36, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Back", "BACK", 0.44f, 0.90f, 50, 36, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Del", "DEL", 0.52f, 0.90f, 46, 36, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "←", "LEFT", 0.61f, 0.90f, 42, 36, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "↑", "UP", 0.68f, 0.90f, 42, 36, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "↓", "DOWN", 0.75f, 0.90f, 42, 36, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "→", "RIGHT", 0.82f, 0.90f, 42, 36, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_MACRO, "切窗", "ALT+TAB", 0.92f, 0.90f, 58, 36, 0xCC0F766E, false, false, 1f));
        } else if (profile == PROFILE_FPS) {
            list.add(new ControlItem(TYPE_LOOK_PAD, "视角滑动区", "CAMERA_MOUSE", 0.72f, 0.48f, 260, 180, 0x1814B8A6, false, false, 1.0f));
            list.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.71f, 146, 146, 0x990D1824, true, false, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "疾跑", "SHIFT", 0.07f, 0.39f, 52, 36, 0xCC0F2942, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "静步", "CTRL", 0.16f, 0.39f, 52, 36, 0xCC0F2942, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "Tab", "TAB", 0.07f, 0.25f, 48, 34, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Esc", "ESC", 0.16f, 0.25f, 48, 34, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_MOUSE, "开火", "MOUSE_L", 0.26f, 0.44f, 54, 54, 0xCCDC2626, true, false, false, false, 1f));

            list.add(new ControlItem(TYPE_MOUSE, "开火", "MOUSE_L", 0.85f, 0.72f, 68, 68, 0xCCDC2626, true, false, true, false, 1.0f));
            list.add(new ControlItem(TYPE_MOUSE, "开镜", "MOUSE_R", 0.94f, 0.52f, 56, 56, 0xCC0D9488, true, false, true, false, 1.0f));
            list.add(new ControlItem(TYPE_KEY, "跳跃", "SPACE", 0.74f, 0.85f, 64, 42, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "蹲", "C", 0.64f, 0.85f, 46, 42, 0xCC1E293B, true, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "R换弹", "R", 0.84f, 0.48f, 52, 42, 0xCC0284C7, true, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "F拾取", "F", 0.74f, 0.65f, 50, 44, 0xCC111C28, true, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "1", "1", 0.65f, 0.56f, 38, 38, 0xCC111C28, true, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "2", "2", 0.72f, 0.50f, 38, 38, 0xCC111C28, true, false, 1f));
            list.add(new ControlItem(TYPE_MACRO, "⚡瞬镜", "MOUSE_R,WAIT:60,MOUSE_L", 0.91f, 0.32f, 66, 36, 0xCC6D28D9, false, false, 1f));
        } else if (profile == PROFILE_RPG) {
            list.add(new ControlItem(TYPE_LOOK_PAD, "视角区", "CAMERA_MOUSE", 0.68f, 0.45f, 250, 175, 0x1614B8A6, false, false, 1.0f));
            list.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.71f, 146, 146, 0x990D1824, true, false, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "地图M", "M", 0.07f, 0.28f, 50, 34, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Esc", "ESC", 0.16f, 0.28f, 48, 34, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Alt", "ALT", 0.07f, 0.42f, 48, 36, 0xCC0F2942, false, false, 1f));

            list.add(new ControlItem(TYPE_MOUSE, "普攻", "MOUSE_L", 0.87f, 0.75f, 70, 70, 0xCC0D9488, true, false, true, false, 1.0f));
            list.add(new ControlItem(TYPE_MOUSE, "闪避", "MOUSE_R", 0.75f, 0.84f, 56, 56, 0xCC0284C7, true, false, true, false, 1.0f));
            list.add(new ControlItem(TYPE_KEY, "战技 E", "E", 0.76f, 0.63f, 54, 54, 0xCC6D28D9, true, false, true, false, 1.0f));
            list.add(new ControlItem(TYPE_KEY, "大招 Q", "Q", 0.87f, 0.52f, 56, 56, 0xCCD97706, true, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "跳", "SPACE", 0.94f, 0.60f, 48, 48, 0xCC1E293B, true, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "交互 F", "F", 0.66f, 0.72f, 48, 48, 0xCC111C28, true, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "1", "1", 0.94f, 0.25f, 38, 36, 0xCC111C28, true, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "2", "2", 0.94f, 0.35f, 38, 36, 0xCC111C28, true, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "3", "3", 0.94f, 0.45f, 38, 36, 0xCC111C28, true, false, 1f));
            list.add(new ControlItem(TYPE_MACRO, "⚡连招", "E,WAIT:90,MOUSE_L,WAIT:110,MOUSE_L", 0.76f, 0.44f, 68, 36, 0xCC7C3AED, false, false, 1f));
        } else if (profile == PROFILE_GAMEPAD) {
            list.add(new ControlItem(TYPE_GP_BTN, "LT", "LT", 0.08f, 0.22f, 58, 38, 0xCC0F2942, false, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "LB", "LB", 0.17f, 0.22f, 58, 38, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "RB", "RB", 0.83f, 0.22f, 58, 38, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "RT", "RT", 0.92f, 0.22f, 58, 38, 0xCC0F2942, false, false, 1f));

            list.add(new ControlItem(TYPE_JOYSTICK_L, "L", "STICK_L", 0.14f, 0.71f, 134, 134, 0x990D1824, true, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "L3", "L3", 0.06f, 0.44f, 38, 34, 0xCC1E293B, true, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "↑", "UP", 0.30f, 0.66f, 38, 38, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "↓", "DOWN", 0.30f, 0.85f, 38, 38, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "←", "LEFT", 0.25f, 0.76f, 38, 38, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "→", "RIGHT", 0.35f, 0.76f, 38, 38, 0xCC1E293B, false, false, 1f));

            list.add(new ControlItem(TYPE_GP_BTN, "BACK", "BACK", 0.45f, 0.88f, 58, 32, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "START", "START", 0.55f, 0.88f, 58, 32, 0xCC1E293B, false, false, 1f));

            list.add(new ControlItem(TYPE_JOYSTICK_R, "R", "STICK_R", 0.69f, 0.74f, 114, 114, 0x990D1824, true, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "R3", "R3", 0.69f, 0.48f, 38, 34, 0xCC1E293B, true, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "Y", "Y", 0.88f, 0.55f, 48, 48, 0xCCEAB308, true, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "X", "X", 0.81f, 0.68f, 48, 48, 0xCC2563EB, true, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "B", "B", 0.95f, 0.68f, 48, 48, 0xCCDC2626, true, false, 1f));
            list.add(new ControlItem(TYPE_GP_BTN, "A", "A", 0.88f, 0.81f, 48, 48, 0xCC16A34A, true, false, 1f));
        } else if (profile == PROFILE_CUSTOM) {
            list.add(new ControlItem(TYPE_LOOK_PAD, "视角滑动区", "CAMERA_MOUSE", 0.70f, 0.45f, 240, 165, 0x1814B8A6, false, false, 1.0f));
            list.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.72f, 142, 142, 0x990D1824, true, false, false, true, 1f));
            list.add(new ControlItem(TYPE_MOUSE, "左键", "MOUSE_L", 0.86f, 0.74f, 66, 66, 0xCC0D9488, true, false, true, false, 1.0f));
            list.add(new ControlItem(TYPE_MOUSE, "右键", "MOUSE_R", 0.94f, 0.56f, 56, 56, 0xCC0284C7, true, false, true, false, 1.0f));
            list.add(new ControlItem(TYPE_KEY, "Space", "SPACE", 0.75f, 0.85f, 70, 42, 0xCC1E293B, false, false, 1f));
            list.add(new ControlItem(TYPE_MACRO, "⚡疾跑跳", "SHIFT+SPACE", 0.76f, 0.65f, 76, 38, 0xCC6D28D9, false, false, 1f));
            list.add(new ControlItem(TYPE_MACRO, "⚡切窗", "ALT+TAB", 0.14f, 0.30f, 72, 36, 0xCC0F2942, false, false, 1f));
        }
        return list;
    }

    // ==================== VK & MOUSE RESOLVERS ====================

    private static final Map<String, Short> VK_MAP = new HashMap<>();
    static {
        for (char c = 'A'; c <= 'Z'; c++) VK_MAP.put(String.valueOf(c), (short) c);
        for (char c = '0'; c <= '9'; c++) VK_MAP.put(String.valueOf(c), (short) c);
        for (int i = 1; i <= 12; i++) VK_MAP.put("F" + i, (short) (0x6F + i));
        for (int i = 0; i <= 9; i++) VK_MAP.put("NUM" + i, (short) (0x60 + i));
        VK_MAP.put("BACK", (short) 0x08);
        VK_MAP.put("BACKSPACE", (short) 0x08);
        VK_MAP.put("TAB", (short) 0x09);
        VK_MAP.put("ENTER", (short) 0x0D);
        VK_MAP.put("RETURN", (short) 0x0D);
        VK_MAP.put("SHIFT", (short) 0x10);
        VK_MAP.put("CTRL", (short) 0x11);
        VK_MAP.put("CONTROL", (short) 0x11);
        VK_MAP.put("ALT", (short) 0x12);
        VK_MAP.put("CAPS", (short) 0x14);
        VK_MAP.put("ESC", (short) 0x1B);
        VK_MAP.put("ESCAPE", (short) 0x1B);
        VK_MAP.put("SPACE", (short) 0x20);
        VK_MAP.put("PGUP", (short) 0x21);
        VK_MAP.put("PGDN", (short) 0x22);
        VK_MAP.put("END", (short) 0x23);
        VK_MAP.put("HOME", (short) 0x24);
        VK_MAP.put("LEFT", (short) 0x25);
        VK_MAP.put("UP", (short) 0x26);
        VK_MAP.put("RIGHT", (short) 0x27);
        VK_MAP.put("DOWN", (short) 0x28);
        VK_MAP.put("PRTSC", (short) 0x2C);
        VK_MAP.put("SCROLL", (short) 0x91);
        VK_MAP.put("PAUSE", (short) 0x13);
        VK_MAP.put("INS", (short) 0x2D);
        VK_MAP.put("INSERT", (short) 0x2D);
        VK_MAP.put("DEL", (short) 0x2E);
        VK_MAP.put("DELETE", (short) 0x2E);
        VK_MAP.put("WIN", (short) 0x5B);
        VK_MAP.put("LWIN", (short) 0x5B);
        VK_MAP.put("RWIN", (short) 0x5C);
        VK_MAP.put("META", (short) 0x5B);
        VK_MAP.put("MENU", (short) 0x5D);
        VK_MAP.put("LSHIFT", (short) 0xA0);
        VK_MAP.put("RSHIFT", (short) 0xA1);
        VK_MAP.put("LCTRL", (short) 0xA2);
        VK_MAP.put("RCTRL", (short) 0xA3);
        VK_MAP.put("LALT", (short) 0xA4);
        VK_MAP.put("RALT", (short) 0xA5);
        VK_MAP.put("NUMLOCK", (short) 0x90);
        VK_MAP.put("NUM_DIV", (short) 0x6F);
        VK_MAP.put("NUM_MUL", (short) 0x6A);
        VK_MAP.put("NUM_SUB", (short) 0x6D);
        VK_MAP.put("NUM_ADD", (short) 0x6B);
        VK_MAP.put("NUM_DOT", (short) 0x6E);
        VK_MAP.put("NUM_ENTER", (short) 0x0D);
        VK_MAP.put("MINUS", (short) 0xBD);
        VK_MAP.put("-", (short) 0xBD);
        VK_MAP.put("EQUAL", (short) 0xBB);
        VK_MAP.put("EQUALS", (short) 0xBB);
        VK_MAP.put("=", (short) 0xBB);
        VK_MAP.put("LBRACKET", (short) 0xDB);
        VK_MAP.put("[", (short) 0xDB);
        VK_MAP.put("RBRACKET", (short) 0xDD);
        VK_MAP.put("]", (short) 0xDD);
        VK_MAP.put("TILDE", (short) 0xC0);
        VK_MAP.put("`", (short) 0xC0);
        VK_MAP.put("COMMA", (short) 0xBC);
        VK_MAP.put(",", (short) 0xBC);
        VK_MAP.put("PERIOD", (short) 0xBE);
        VK_MAP.put(".", (short) 0xBE);
        VK_MAP.put("SLASH", (short) 0xBF);
        VK_MAP.put("/", (short) 0xBF);
        VK_MAP.put("SEMI", (short) 0xBA);
        VK_MAP.put(";", (short) 0xBA);
        VK_MAP.put("QUOTE", (short) 0xDE);
        VK_MAP.put("'", (short) 0xDE);
        VK_MAP.put("BSLASH", (short) 0xDC);
        VK_MAP.put("\\", (short) 0xDC);
    }

    public static short resolveVk(String token) {
        if (token == null) return 0;
        Short v = VK_MAP.get(token.trim().toUpperCase(Locale.US));
        return v != null ? v : 0;
    }

    public static byte resolveMouseButton(String token) {
        if (token == null) return 0;
        String t = token.trim().toUpperCase(Locale.US);
        if ("MOUSE_L".equals(t) || "MOUSE_L_DBL".equals(t)) return 0x01;
        if ("MOUSE_M".equals(t)) return 0x02;
        if ("MOUSE_R".equals(t)) return 0x03;
        if ("MOUSE_X1".equals(t)) return 0x04;
        if ("MOUSE_X2".equals(t)) return 0x05;
        return 0;
    }

    public static String formatTokenLabel(String token) {
        if (token == null) return "";
        String t = token.trim().toUpperCase(Locale.US);
        switch (t) {
            case "MOUSE_L": return "左键";
            case "MOUSE_L_DBL": return "双击";
            case "MOUSE_R": return "右键";
            case "MOUSE_M": return "中键";
            case "MOUSE_X1": return "侧键1";
            case "MOUSE_X2": return "侧键2";
            case "WHEEL_UP": return "滚↑";
            case "WHEEL_DOWN": return "滚↓";
            case "BACKSPACE":
            case "BACK": return "⌫";
            case "SPACE": return "Space";
            case "ENTER": return "Enter";
            case "SHIFT":
            case "LSHIFT":
            case "RSHIFT": return "Shift";
            case "CTRL":
            case "LCTRL":
            case "RCTRL": return "Ctrl";
            case "ALT":
            case "LALT":
            case "RALT": return "Alt";
            case "WIN":
            case "LWIN":
            case "RWIN": return "Win";
            case "ESC": return "Esc";
            case "TAB": return "Tab";
            case "CAPS": return "Caps";
            case "MENU": return "Menu";
            case "PRTSC": return "Prtsc";
            case "SCROLL": return "Scroll";
            case "PAUSE": return "Pause";
            case "INS": return "Ins";
            case "HOME": return "Home";
            case "PGUP": return "PgUp";
            case "DEL":
            case "DELETE": return "Del";
            case "END": return "End";
            case "PGDN": return "PgDn";
            case "UP": return "↑";
            case "DOWN": return "↓";
            case "LEFT": return "←";
            case "RIGHT": return "→";
            case "NUMLOCK": return "Num";
            case "NUM_DIV": return "/";
            case "NUM_MUL": return "*";
            case "NUM_SUB": return "-";
            case "NUM_ADD": return "+";
            case "NUM_DOT": return ".";
            case "NUM_ENTER": return "Ent";
            default:
                if (t.startsWith("NUM") && t.length() == 4) return "N" + t.substring(3);
                return token;
        }
    }

    public static byte resolveModifierMask(String token) {
        if (token == null) return 0;
        String t = token.trim().toUpperCase(Locale.US);
        if ("SHIFT".equals(t) || "LSHIFT".equals(t) || "RSHIFT".equals(t)) return 0x01;
        if ("CTRL".equals(t) || "CONTROL".equals(t) || "LCTRL".equals(t) || "RCTRL".equals(t)) return 0x02;
        if ("ALT".equals(t) || "LALT".equals(t) || "RALT".equals(t)) return 0x04;
        if ("WIN".equals(t) || "META".equals(t) || "LWIN".equals(t) || "RWIN".equals(t)) return 0x08;
        return 0;
    }
}
