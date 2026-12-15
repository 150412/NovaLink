package com.moonshinelink.app.ui;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Customizable Virtual Button, Aim-on-Drag, Sprint-Lock & Macro configuration model
 * with JSON persistence for MoonShineLink Android v2.1.0.
 */
public class VirtualButtonConfig {
    public static final int PROFILE_OFF = 0;
    public static final int PROFILE_DESKTOP = 1;
    public static final int PROFILE_FPS = 2;
    public static final int PROFILE_RPG = 3;
    public static final int PROFILE_GAMEPAD = 4;
    public static final int PROFILE_CUSTOM = 5;
    public static final int PROFILE_COUNT = 6;

    // Legacy alias kept for source clarity
    public static final int PROFILE_GAMING = PROFILE_FPS;

    public static String profileShortName(int profile) {
        switch (profile) {
            case PROFILE_DESKTOP: return "办公快捷";
            case PROFILE_FPS: return "FPS 射击";
            case PROFILE_RPG: return "RPG 动作";
            case PROFILE_GAMEPAD: return "Xbox 手柄";
            case PROFILE_CUSTOM: return "自定义";
            default: return "已关闭";
        }
    }

    public static final String TYPE_KEY = "KEY";
    public static final String TYPE_MOUSE = "MOUSE";
    public static final String TYPE_MACRO = "MACRO";
    public static final String TYPE_COMBO = "COMBO";
    public static final String TYPE_WASD = "WASD";
    public static final String TYPE_LOOK_PAD = "LOOK_PAD";
    public static final String TYPE_JOYSTICK_L = "JOYSTICK_L";
    public static final String TYPE_JOYSTICK_R = "JOYSTICK_R";
    public static final String TYPE_GP_BTN = "GP_BTN";

    /**
     * 3D Camera Control settings (matches Pro 视角控制 page).
     */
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
                .putFloat("cam3d_sens_x", c.sensX)
                .putFloat("cam3d_sens_y", c.sensY)
                .putBoolean("cam3d_auto_hide", c.autoHideKeys)
                .putBoolean("cam3d_disable_bg_click", c.disableBgClick)
                .apply();
    }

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

    private static final String PREFS = "moonshine_vcontrols_v3";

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
        public float opacity;     // 0.25 .. 1.0 per-button opacity multiplier
        public int color;         // ARGB
        public boolean round;
        public boolean toggleMode;
        public boolean aimOnDrag; // Hold & slide finger on button to simultaneously rotate 3D camera!
        public boolean sprintLock; // On WASD wheel: push top edge (>88%) to auto-hold Shift sprint!
        public float sensitivity; // For LOOK_PAD or aimOnDrag (0.4 .. 3.5)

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
            this.aimOnDrag = aimOnDrag;
            this.sprintLock = sprintLock;
            this.sensitivity = sensitivity;
        }

        public ControlItem duplicate() {
            ControlItem c = new ControlItem(type, label, action,
                    Math.min(0.92f, xPct + 0.05f), Math.min(0.90f, yPct + 0.06f),
                    widthDp, heightDp, color, round, toggleMode, aimOnDrag, sprintLock, sensitivity);
            c.scale = scale;
            c.opacity = opacity;
            return c;
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("type", type);
            o.put("label", label);
            o.put("action", action);
            o.put("xPct", xPct);
            o.put("yPct", yPct);
            o.put("widthDp", widthDp);
            o.put("heightDp", heightDp);
            o.put("scale", scale);
            o.put("opacity", opacity);
            o.put("color", color);
            o.put("round", round);
            o.put("toggleMode", toggleMode);
            o.put("aimOnDrag", aimOnDrag);
            o.put("sprintLock", sprintLock);
            o.put("sensitivity", sensitivity);
            return o;
        }

        public static ControlItem fromJson(JSONObject o) {
            ControlItem c = new ControlItem(
                    o.optString("type", TYPE_KEY),
                    o.optString("label", "Key"),
                    o.optString("action", "SPACE"),
                    (float) o.optDouble("xPct", 0.5),
                    (float) o.optDouble("yPct", 0.5),
                    (float) o.optDouble("widthDp", 54),
                    (float) o.optDouble("heightDp", 44),
                    o.optInt("color", 0xCC111C28),
                    o.optBoolean("round", false),
                    o.optBoolean("toggleMode", false),
                    o.optBoolean("aimOnDrag", false),
                    o.optBoolean("sprintLock", false),
                    (float) o.optDouble("sensitivity", 1.2)
            );
            String sid = o.optString("id", "");
            if (!sid.isEmpty()) c.id = sid;
            c.scale = Math.max(0.50f, Math.min(2.20f, (float) o.optDouble("scale", 1.0)));
            c.opacity = Math.max(0.0f, Math.min(1.0f, (float) o.optDouble("opacity", 1.0)));
            return c;
        }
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
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("snap_grid", true);
    }

    public static void saveSnapToGrid(Context ctx, boolean snap) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("snap_grid", snap).apply();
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
                if (!list.isEmpty()) return list;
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
                    .apply();
        } catch (Exception ignored) {}
    }

    public static List<ControlItem> resetProfile(Context ctx, int profile) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove("profile_" + profile)
                .apply();
        return buildDefaultProfile(profile);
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

    public static List<ControlItem> buildDefaultProfile(int profile) {
        List<ControlItem> list = new ArrayList<>();
        if (profile == PROFILE_DESKTOP) {
            // Compact non-overlapping desktop productivity dock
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
            // Pro FPS Layout: Right half subtle camera look pad + WASD w/ Sprint-Lock + Aim-on-Drag Fire & ADS!
            list.add(new ControlItem(TYPE_LOOK_PAD, "视角滑动区", "CAMERA_MOUSE", 0.72f, 0.48f, 260, 180, 0x1814B8A6, false, false, 1.0f));
            list.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.71f, 146, 146, 0x990D1824, true, false, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "疾跑", "SHIFT", 0.07f, 0.39f, 52, 36, 0xCC0F2942, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "静步", "CTRL", 0.16f, 0.39f, 52, 36, 0xCC0F2942, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "Tab", "TAB", 0.07f, 0.25f, 48, 34, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Esc", "ESC", 0.16f, 0.25f, 48, 34, 0xCC111C28, false, false, 1f));
            // Left fire auxiliary trigger (claw-friendly)
            list.add(new ControlItem(TYPE_MOUSE, "开火", "MOUSE_L", 0.26f, 0.44f, 54, 54, 0xCCDC2626, true, false, false, false, 1f));

            // Right thumb cluster: Primary Fire (Aim-on-Drag!) + ADS (Aim-on-Drag!) + Jump/Crouch/Reload/Use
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
            // Action RPG Layout (Genshin / Wuthering Waves / Black Myth / Naraka)
            list.add(new ControlItem(TYPE_LOOK_PAD, "视角区", "CAMERA_MOUSE", 0.68f, 0.45f, 250, 175, 0x1614B8A6, false, false, 1.0f));
            list.add(new ControlItem(TYPE_WASD, "WASD", "WASD", 0.14f, 0.71f, 146, 146, 0x990D1824, true, false, false, true, 1f));
            list.add(new ControlItem(TYPE_KEY, "地图M", "M", 0.07f, 0.28f, 50, 34, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Esc", "ESC", 0.16f, 0.28f, 48, 34, 0xCC111C28, false, false, 1f));
            list.add(new ControlItem(TYPE_KEY, "Alt", "ALT", 0.07f, 0.42f, 48, 36, 0xCC0F2942, false, false, 1f));

            // Right ARPG wheel: Attack (Aim-on-Drag!) + Dodge + Skill E + Ult Q + Jump + Interact F + Party 1/2/3 + Combo Macro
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
        if ("MOUSE_L".equals(t)) return 0x01;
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
