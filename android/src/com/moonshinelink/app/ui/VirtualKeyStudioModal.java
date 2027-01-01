package com.moonshinelink.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.moonshinelink.app.ui.VirtualButtonConfig.Cam3dConfig;
import com.moonshinelink.app.ui.VirtualButtonConfig.ControlItem;
import com.moonshinelink.app.ui.VirtualButtonConfig.FolderSubItem;
import com.moonshinelink.app.ui.VirtualButtonConfig.MacroStep;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen Obsidian Kinetic Pro Studio modals:
 *  1) Single Key / Mouse / Wheel / ScrollBar / Folder / Function Key Visual Picker
 *  2) 2~4 Key Simultaneous Combo Builder
 *  3) 3D Camera Control (视角控制) Settings Page
 *  4) Visual Macro Step Builder (点击 / 按下 / 松开 / 停顿 + 单次/长按循环/开关循环)
 *  5) Wheel Folder (<=6) & List Folder (<=10) Editor
 *  6) Obsidian Kinetic Single-Button Property Inspector (live preview, 0% transparency, 4 trigger modes, aimOnDrag, nudge)
 */
public final class VirtualKeyStudioModal {
    private static final int C_BG          = 0xF70A0C11;
    private static final int C_TOPBAR      = 0xFF0E121B;
    private static final int C_CARD        = 0xFF161B28;
    private static final int C_SURFACE     = 0xFF121621;
    private static final int C_KEY         = 0xFF1C2230;
    private static final int C_KEY_STR     = 0x36E8C684;
    private static final int C_BLUE        = NovaTheme.CHAMPAGNE_GOLD;
    private static final int C_GOLD_BRIGHT = NovaTheme.CHAMPAGNE_GOLD_BRIGHT;
    private static final int C_ON_GOLD     = 0xFF0B0E15;
    private static final int C_CYAN        = NovaTheme.KINETIC_CYAN;
    private static final int C_PURPLE      = NovaTheme.VIOLET;
    private static final int C_DANGER      = NovaTheme.DANGER_DARK;
    private static final int C_TEXT        = 0xFFF4F5F8;
    private static final int C_SUB         = 0xFF8E96A4;
    private static final int C_DIV         = 0x2AE8C684;

    public interface OnControlPicked {
        void onPicked(ControlItem item);
    }

    public interface OnComboPicked {
        void onComboPicked(String label, String commaTokens);
    }

    public interface OnCam3dChanged {
        void onChanged(Cam3dConfig cfg);
    }

    public interface OnMacroSaved {
        void onSaved(String label, List<MacroStep> steps, int loopMode);
    }

    public interface OnFolderSaved {
        void onSaved(String label, List<FolderSubItem> subItems);
    }

    public interface OnTokenSelected {
        void onSelected(String type, String label, String token);
    }

    private interface OnTokenTap {
        void onTap(String label, String token);
    }

    private VirtualKeyStudioModal() {}

    // ==================== 1. SINGLE KEY / FUNCTION / FOLDER PICKER ====================

    public static View buildSingleKeyPicker(Context ctx, OnControlPicked onPick, Runnable onClose) {
        return buildSingleKeyPicker(ctx, 0, onPick, onClose);
    }

    public static View buildSingleKeyPicker(Context ctx, int initialTab, OnControlPicked onPick, Runnable onClose) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setClickable(true);

        // Top Bar
        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));

        topBar.addView(makeBackButton(ctx, onClose),
                new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        SpannableString titleSp = new SpannableString("点击下方按键 添加对应按键 到主屏");
        titleSp.setSpan(new ForegroundColorSpan(C_GOLD_BRIGHT), 7, 13, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(titleSp);
        tvTitle.setTextColor(C_TEXT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topBar.addView(tvTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)));

        // Tabs: 主键盘 | 鼠标按键与轮盘 | 功能键与功能夹
        LinearLayout tabRow = new LinearLayout(ctx);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setBackgroundColor(C_SURFACE);
        tabRow.setPadding(dp(ctx, 18), dp(ctx, 4), dp(ctx, 18), 0);

        final FrameLayout contentHost = new FrameLayout(ctx);
        final String[] tabTitles = { "主键盘", "鼠标按键与轮盘", "功能键与功能夹" };
        final TextView[] tabLabels = new TextView[3];
        final View[] tabLines = new View[3];

        final View pageKeyboard = buildFullPcKeyboard(ctx, (lbl, tok) -> {
            ControlItem it = new ControlItem(VirtualButtonConfig.TYPE_KEY, lbl, tok,
                    0.5f, 0.5f, lbl.length() > 3 ? 62 : 48, 44, 0xCC1E293B, false, false, 1f);
            onPick.onPicked(it);
        });
        final View pageMouseWheel = buildMouseAndWheelTab(ctx, onPick, true);
        final View pageFunc = buildFunctionKeysTab(ctx, onPick);
        final View[] pages = { pageKeyboard, pageMouseWheel, pageFunc };

        for (View p : pages) {
            contentHost.addView(p, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout tabItem = new LinearLayout(ctx);
            tabItem.setOrientation(LinearLayout.VERTICAL);
            tabItem.setGravity(Gravity.CENTER_HORIZONTAL);
            tabItem.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), 0);

            TextView tl = new TextView(ctx);
            tl.setText(tabTitles[i]);
            tl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tl.setTypeface(null, Typeface.BOLD);
            tabLabels[i] = tl;
            tabItem.addView(tl);

            View line = new View(ctx);
            line.setBackgroundColor(C_BLUE);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(ctx, 32), dp(ctx, 2.5f));
            llp.topMargin = dp(ctx, 6);
            tabLines[i] = line;
            tabItem.addView(line, llp);

            tabItem.setOnClickListener(v -> selectUnderlineTab(idx, tabLabels, tabLines, pages));
            tabRow.addView(tabItem);
        }
        selectUnderlineTab(Math.max(0, Math.min(2, initialTab)), tabLabels, tabLines, pages);

        root.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    /** Lightweight key/mouse token picker used by Macro Builder, Folder Editor & Rebind */
    public static View buildTokenPicker(Context ctx, String title, final OnTokenSelected onSelected, Runnable onClose) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setClickable(true);

        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        topBar.addView(makeBackButton(ctx, onClose),
                new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));
        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(title);
        tvTitle.setTextColor(C_GOLD_BRIGHT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topBar.addView(tvTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)));

        LinearLayout tabRow = new LinearLayout(ctx);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setBackgroundColor(C_SURFACE);
        tabRow.setPadding(dp(ctx, 18), dp(ctx, 4), dp(ctx, 18), 0);

        final FrameLayout contentHost = new FrameLayout(ctx);
        final TextView[] tabLabels = new TextView[2];
        final View[] tabLines = new View[2];
        final View[] pages = {
                buildFullPcKeyboard(ctx, (lbl, tok) -> onSelected.onSelected(VirtualButtonConfig.TYPE_KEY, lbl, tok)),
                buildComboMouseTab(ctx, (lbl, tok) -> onSelected.onSelected(VirtualButtonConfig.TYPE_MOUSE, lbl, tok))
        };
        for (View p : pages) {
            contentHost.addView(p, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        String[] names = { "主键盘", "鼠标按键" };
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            LinearLayout tabItem = new LinearLayout(ctx);
            tabItem.setOrientation(LinearLayout.VERTICAL);
            tabItem.setGravity(Gravity.CENTER_HORIZONTAL);
            tabItem.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), 0);
            TextView tl = new TextView(ctx);
            tl.setText(names[i]);
            tl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tl.setTypeface(null, Typeface.BOLD);
            tabLabels[i] = tl;
            tabItem.addView(tl);
            View line = new View(ctx);
            line.setBackgroundColor(C_BLUE);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(ctx, 32), dp(ctx, 2.5f));
            llp.topMargin = dp(ctx, 5);
            tabLines[i] = line;
            tabItem.addView(line, llp);
            tabItem.setOnClickListener(v -> selectUnderlineTab(idx, tabLabels, tabLines, pages));
            tabRow.addView(tabItem);
        }
        selectUnderlineTab(0, tabLabels, tabLines, pages);

        root.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    // ==================== 2. COMBO KEY BUILDER ====================

    public static View buildComboKeyBuilder(Context ctx, OnComboPicked onSave, Runnable onClose) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setClickable(true);

        final List<String> comboTokens = new ArrayList<>();
        final List<String> comboLabels = new ArrayList<>();

        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 12), dp(ctx, 5));

        topBar.addView(makeBackButton(ctx, onClose),
                new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        SpannableString titleSp = new SpannableString("点击下方按键 添加2~4个对应按键 添加组合键");
        titleSp.setSpan(new ForegroundColorSpan(C_GOLD_BRIGHT), 7, 17, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(titleSp);
        tvTitle.setTextColor(C_TEXT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topBar.addView(tvTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout rightBtns = new LinearLayout(ctx);
        rightBtns.setOrientation(LinearLayout.HORIZONTAL);
        rightBtns.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnClear = makePillAction(ctx, "清空", C_KEY, C_TEXT);
        TextView btnSave = makePillAction(ctx, "保存", C_SURFACE, C_SUB);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svLp.leftMargin = dp(ctx, 8);
        rightBtns.addView(btnClear);
        rightBtns.addView(btnSave, svLp);
        topBar.addView(rightBtns, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)));

        final LinearLayout slotRow = new LinearLayout(ctx);
        slotRow.setOrientation(LinearLayout.HORIZONTAL);
        slotRow.setGravity(Gravity.CENTER);
        slotRow.setBackgroundColor(C_SURFACE);
        slotRow.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        root.addView(slotRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 64)));

        final Runnable[] refreshSlots = new Runnable[1];
        refreshSlots[0] = () -> {
            slotRow.removeAllViews();
            int displayCount = Math.max(2, Math.min(4, comboTokens.size() + 1));
            for (int i = 0; i < displayCount; i++) {
                if (i > 0) {
                    TextView plus = new TextView(ctx);
                    plus.setText("+");
                    plus.setTextColor(C_BLUE);
                    plus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
                    plus.setTypeface(null, Typeface.BOLD);
                    plus.setPadding(dp(ctx, 10), 0, dp(ctx, 10), 0);
                    slotRow.addView(plus);
                }
                final int slotIdx = i;
                boolean filled = i < comboTokens.size();
                TextView box = new TextView(ctx);
                box.setText(filled ? comboLabels.get(i) : "请添加");
                box.setTextColor(filled ? C_ON_GOLD : C_SUB);
                box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                box.setTypeface(null, Typeface.BOLD);
                box.setGravity(Gravity.CENTER);
                if (filled) {
                    box.setBackground(NovaTheme.makePrimaryGoldButton(ctx, true, 9));
                    box.setOnClickListener(v -> {
                        comboTokens.remove(slotIdx);
                        comboLabels.remove(slotIdx);
                        refreshSlots[0].run();
                    });
                } else {
                    GradientDrawable gd = new GradientDrawable();
                    gd.setCornerRadius(dp(ctx, 9));
                    gd.setColor(C_KEY);
                    gd.setStroke(dp(ctx, 1.2f), i == comboTokens.size() ? C_CYAN : C_KEY_STR, dp(ctx, 4), dp(ctx, 3));
                    box.setBackground(gd);
                }
                slotRow.addView(box, new LinearLayout.LayoutParams(dp(ctx, 76), dp(ctx, 40)));
            }
            boolean canSave = comboTokens.size() >= 2;
            btnSave.setBackground(canSave
                    ? NovaTheme.makePrimaryGoldButton(ctx, true, 9)
                    : rounded(ctx, C_KEY, 9, C_KEY_STR));
            btnSave.setTextColor(canSave ? C_ON_GOLD : C_SUB);
        };
        refreshSlots[0].run();

        btnClear.setOnClickListener(v -> {
            comboTokens.clear();
            comboLabels.clear();
            refreshSlots[0].run();
        });
        btnSave.setOnClickListener(v -> {
            if (comboTokens.size() < 2) {
                Toast.makeText(ctx, "请至少添加 2 个按键组成组合键", Toast.LENGTH_SHORT).show();
                return;
            }
            StringBuilder lbl = new StringBuilder();
            StringBuilder act = new StringBuilder();
            for (int i = 0; i < comboTokens.size(); i++) {
                if (i > 0) { lbl.append("+"); act.append(","); }
                lbl.append(comboLabels.get(i));
                act.append(comboTokens.get(i));
            }
            onSave.onComboPicked(lbl.toString(), act.toString());
        });

        OnTokenTap addToken = (lbl, tok) -> {
            if (comboTokens.size() >= 4) {
                Toast.makeText(ctx, "最多支持 4 个组合键（点击上方已添加按键可移除）", Toast.LENGTH_SHORT).show();
                return;
            }
            comboTokens.add(tok);
            comboLabels.add(lbl);
            refreshSlots[0].run();
        };

        LinearLayout tabRow = new LinearLayout(ctx);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setBackgroundColor(C_BG);
        tabRow.setPadding(dp(ctx, 18), dp(ctx, 2), dp(ctx, 18), 0);

        final FrameLayout contentHost = new FrameLayout(ctx);
        final TextView[] tabLabels = new TextView[2];
        final View[] tabLines = new View[2];
        final View[] pages = {
                buildFullPcKeyboard(ctx, addToken),
                buildComboMouseTab(ctx, addToken)
        };
        for (View p : pages) {
            contentHost.addView(p, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        String[] names = { "主键盘", "鼠标按键" };
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            LinearLayout tabItem = new LinearLayout(ctx);
            tabItem.setOrientation(LinearLayout.VERTICAL);
            tabItem.setGravity(Gravity.CENTER_HORIZONTAL);
            tabItem.setPadding(dp(ctx, 12), dp(ctx, 4), dp(ctx, 12), 0);

            TextView tl = new TextView(ctx);
            tl.setText(names[i]);
            tl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tl.setTypeface(null, Typeface.BOLD);
            tabLabels[i] = tl;
            tabItem.addView(tl);

            View line = new View(ctx);
            line.setBackgroundColor(C_BLUE);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(ctx, 30), dp(ctx, 2.5f));
            llp.topMargin = dp(ctx, 4);
            tabLines[i] = line;
            tabItem.addView(line, llp);

            tabItem.setOnClickListener(v -> selectUnderlineTab(idx, tabLabels, tabLines, pages));
            tabRow.addView(tabItem);
        }
        selectUnderlineTab(0, tabLabels, tabLines, pages);

        root.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    // ==================== 3. 3D CAMERA CONTROL SETTINGS ====================

    public static View buildCam3dSettings(Context ctx, final Cam3dConfig cfg, final OnCam3dChanged onChanged, Runnable onClose) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setClickable(true);

        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
        topBar.addView(makeBackButton(ctx, onClose),
                new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText("视角控制");
        tvTitle.setTextColor(C_GOLD_BRIGHT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topBar.addView(tvTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 46)));

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 36), dp(ctx, 14), dp(ctx, 36), dp(ctx, 26));

        LinearLayout cardMaster = makeDarkCard(ctx);
        LinearLayout masterRow = new LinearLayout(ctx);
        masterRow.setOrientation(LinearLayout.HORIZONTAL);
        masterRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView masterTitle = new TextView(ctx);
        masterTitle.setText("◎  开启3D视角控制");
        masterTitle.setTextColor(C_TEXT);
        masterTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        masterTitle.setTypeface(null, Typeface.BOLD);
        masterRow.addView(masterTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch swEnable = new Switch(ctx);
        swEnable.setChecked(cfg.enabled);
        swEnable.setOnCheckedChangeListener((b, isChecked) -> {
            cfg.enabled = isChecked;
            onChanged.onChanged(cfg);
        });
        masterRow.addView(swEnable);
        cardMaster.addView(masterRow);
        body.addView(cardMaster);

        body.addView(makeSectionLabel(ctx, "基础设置"));
        LinearLayout cardBasic = makeDarkCard(ctx);

        String[] trigNames = { "跟随鼠标移动", "左键按住拖拽", "右键按住拖拽", "中键按住拖拽" };
        LinearLayout trigWrap = new LinearLayout(ctx);
        trigWrap.setOrientation(LinearLayout.HORIZONTAL);
        trigWrap.setBackground(rounded(ctx, C_SURFACE, 10, C_DIV));
        trigWrap.setPadding(dp(ctx, 3), dp(ctx, 3), dp(ctx, 3), dp(ctx, 3));
        final TextView[] trigBtns = new TextView[4];
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView tb = new TextView(ctx);
            tb.setText(trigNames[i]);
            tb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tb.setTypeface(null, Typeface.BOLD);
            tb.setGravity(Gravity.CENTER);
            tb.setPadding(dp(ctx, 6), dp(ctx, 10), dp(ctx, 6), dp(ctx, 10));
            trigBtns[i] = tb;
            tb.setOnClickListener(v -> {
                cfg.triggerMode = idx;
                highlightSegment(ctx, trigBtns, idx);
                onChanged.onChanged(cfg);
            });
            trigWrap.addView(tb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        highlightSegment(ctx, trigBtns, cfg.triggerMode);
        cardBasic.addView(trigWrap);

        cardBasic.addView(makeDivider(ctx));

        LinearLayout regionRow = new LinearLayout(ctx);
        regionRow.setOrientation(LinearLayout.HORIZONTAL);
        regionRow.setGravity(Gravity.CENTER_VERTICAL);
        regionRow.setPadding(0, dp(ctx, 4), 0, dp(ctx, 4));
        TextView regLbl = new TextView(ctx);
        regLbl.setText("▣  控制区域");
        regLbl.setTextColor(C_TEXT);
        regLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        regionRow.addView(regLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout regSeg = new LinearLayout(ctx);
        regSeg.setOrientation(LinearLayout.HORIZONTAL);
        regSeg.setBackground(rounded(ctx, C_SURFACE, 9, C_DIV));
        regSeg.setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
        final TextView[] regBtns = new TextView[2];
        String[] regNames = { "全屏", "右半屏" };
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            TextView rb = new TextView(ctx);
            rb.setText(regNames[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            rb.setTypeface(null, Typeface.BOLD);
            rb.setGravity(Gravity.CENTER);
            rb.setPadding(dp(ctx, 28), dp(ctx, 8), dp(ctx, 28), dp(ctx, 8));
            regBtns[i] = rb;
            rb.setOnClickListener(v -> {
                cfg.region = idx;
                highlightSegment(ctx, regBtns, idx);
                onChanged.onChanged(cfg);
            });
            regSeg.addView(rb);
        }
        highlightSegment(ctx, regBtns, cfg.region);
        regionRow.addView(regSeg);
        cardBasic.addView(regionRow);

        cardBasic.addView(makeDivider(ctx));
        cardBasic.addView(buildAxisSliderRow(ctx, "↔  X轴灵敏度", cfg.sensX, val -> {
            cfg.sensX = val;
            onChanged.onChanged(cfg);
        }));
        cardBasic.addView(makeDivider(ctx));
        cardBasic.addView(buildAxisSliderRow(ctx, "↕  Y轴灵敏度", cfg.sensY, val -> {
            cfg.sensY = val;
            onChanged.onChanged(cfg);
        }));
        body.addView(cardBasic);

        body.addView(makeSectionLabel(ctx, "按键隐藏"));
        body.addView(buildToggleDescCard(ctx,
                "⊕  自动隐藏虚拟按键",
                "游戏唤出鼠标（如打开背包/地图/菜单）时自动隐藏虚拟按键并切换原生多点触控；锁定视角时自动恢复。",
                cfg.autoHideKeys, checked -> {
                    cfg.autoHideKeys = checked;
                    onChanged.onChanged(cfg);
                }));

        body.addView(makeSectionLabel(ctx, "其他设置"));
        body.addView(buildToggleDescCard(ctx,
                "⊘  禁用游戏画面点击",
                "游戏锁定鼠标时，禁用虚拟按键以外的区域点击效果，此功能可避免误操作。",
                cfg.disableBgClick, checked -> {
                    cfg.disableBgClick = checked;
                    onChanged.onChanged(cfg);
                }));

        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    // ==================== 4. VISUAL MACRO STEP BUILDER ====================

    public static View buildMacroBuilder(
            final Context ctx,
            String initLabel,
            List<MacroStep> initSteps,
            int initLoopMode,
            final OnMacroSaved onSave,
            final Runnable onClose) {

        final FrameLayout overlayWrap = new FrameLayout(ctx);
        overlayWrap.setClickable(true);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        overlayWrap.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final List<MacroStep> steps = new ArrayList<>();
        if (initSteps != null) {
            for (MacroStep s : initSteps) steps.add(s.copy());
        }
        final int[] loopMode = { Math.max(0, Math.min(2, initLoopMode)) };

        // Top Bar
        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 12), dp(ctx, 5));
        topBar.addView(makeBackButton(ctx, onClose),
                new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText("⚡ 可视化宏按键编排");
        tvTitle.setTextColor(C_GOLD_BRIGHT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topBar.addView(tvTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout topRight = new LinearLayout(ctx);
        topRight.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnClear = makePillAction(ctx, "清空", C_KEY, C_TEXT);
        TextView btnSave = makeGoldAction(ctx, "保存宏");
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svLp.leftMargin = dp(ctx, 8);
        topRight.addView(btnClear);
        topRight.addView(btnSave, svLp);
        topBar.addView(topRight, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)));

        // Main Split: Left Config & Step List, Right Quick Add & Templates
        LinearLayout split = new LinearLayout(ctx);
        split.setOrientation(LinearLayout.HORIZONTAL);
        split.setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10));

        // Left Column (weight 1.6)
        LinearLayout leftCol = new LinearLayout(ctx);
        leftCol.setOrientation(LinearLayout.VERTICAL);

        // Name + Loop Mode Bar
        LinearLayout metaRow = new LinearLayout(ctx);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText etName = new EditText(ctx);
        etName.setText(initLabel != null && !initLabel.isEmpty() ? initLabel : "⚡连招宏");
        etName.setHint("宏名称");
        etName.setHintTextColor(C_SUB);
        etName.setTextColor(C_TEXT);
        etName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        etName.setSingleLine(true);
        etName.setBackground(NovaTheme.makeInputBox(ctx, true, 9));
        etName.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        metaRow.addView(etName, new LinearLayout.LayoutParams(dp(ctx, 135), dp(ctx, 36)));

        LinearLayout loopSeg = new LinearLayout(ctx);
        loopSeg.setOrientation(LinearLayout.HORIZONTAL);
        loopSeg.setBackground(rounded(ctx, C_SURFACE, 9, C_KEY_STR));
        loopSeg.setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
        final TextView[] loopBtns = new TextView[3];
        String[] loopNames = { "单次执行", "长按循环", "开关循环" };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView lb = new TextView(ctx);
            lb.setText(loopNames[i]);
            lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            lb.setTypeface(null, Typeface.BOLD);
            lb.setGravity(Gravity.CENTER);
            lb.setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6));
            loopBtns[i] = lb;
            lb.setOnClickListener(v -> {
                loopMode[0] = idx;
                highlightSegment(ctx, loopBtns, idx);
            });
            loopSeg.addView(lb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        highlightSegment(ctx, loopBtns, loopMode[0]);
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lsLp.leftMargin = dp(ctx, 10);
        metaRow.addView(loopSeg, lsLp);
        leftCol.addView(metaRow);

        ScrollView stepScroll = new ScrollView(ctx);
        stepScroll.setBackground(rounded(ctx, C_SURFACE, 12, C_DIV));
        final LinearLayout stepList = new LinearLayout(ctx);
        stepList.setOrientation(LinearLayout.VERTICAL);
        stepList.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        stepScroll.addView(stepList);
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        ssLp.topMargin = dp(ctx, 8);
        leftCol.addView(stepScroll, ssLp);

        final Runnable[] refreshSteps = new Runnable[1];
        refreshSteps[0] = () -> {
            stepList.removeAllViews();
            if (steps.isEmpty()) {
                TextView empty = new TextView(ctx);
                empty.setText("还没有步骤，点击右侧「添加按键」或「添加停顿」编排连招");
                empty.setTextColor(C_SUB);
                empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(ctx, 12), dp(ctx, 36), dp(ctx, 12), dp(ctx, 36));
                stepList.addView(empty);
                return;
            }
            for (int i = 0; i < steps.size(); i++) {
                final int idx = i;
                final MacroStep st = steps.get(i);
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(rounded(ctx, C_CARD, 9, C_KEY_STR));
                row.setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(ctx, 6);

                TextView idxTv = new TextView(ctx);
                idxTv.setText(String.valueOf(i + 1));
                idxTv.setTextColor(C_BLUE);
                idxTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                idxTv.setGravity(Gravity.CENTER);
                row.addView(idxTv, new LinearLayout.LayoutParams(dp(ctx, 20), ViewGroup.LayoutParams.WRAP_CONTENT));

                String kindTxt;
                int kindCol;
                int kindFg = Color.WHITE;
                if (VirtualButtonConfig.STEP_WAIT.equals(st.kind)) {
                    kindTxt = "⏱ 停顿"; kindCol = 0x263FE3C5; kindFg = C_CYAN;
                } else if (VirtualButtonConfig.STEP_DOWN.equals(st.kind)) {
                    kindTxt = "⬇ 按下"; kindCol = 0x2EA58BF5; kindFg = C_PURPLE;
                } else if (VirtualButtonConfig.STEP_UP.equals(st.kind)) {
                    kindTxt = "⬆ 松开"; kindCol = 0xFF283042; kindFg = C_TEXT;
                } else {
                    kindTxt = "◉ 点击"; kindCol = C_BLUE; kindFg = C_ON_GOLD;
                }
                TextView kindBtn = makePillAction(ctx, kindTxt, kindCol, kindFg);
                if (!VirtualButtonConfig.STEP_WAIT.equals(st.kind)) {
                    kindBtn.setOnClickListener(v -> {
                        if (VirtualButtonConfig.STEP_CLICK.equals(st.kind)) st.kind = VirtualButtonConfig.STEP_DOWN;
                        else if (VirtualButtonConfig.STEP_DOWN.equals(st.kind)) st.kind = VirtualButtonConfig.STEP_UP;
                        else st.kind = VirtualButtonConfig.STEP_CLICK;
                        refreshSteps[0].run();
                    });
                }
                row.addView(kindBtn);

                TextView lblTv = new TextView(ctx);
                lblTv.setText(VirtualButtonConfig.STEP_WAIT.equals(st.kind)
                        ? (st.durationMs + " ms")
                        : (st.label + (VirtualButtonConfig.STEP_CLICK.equals(st.kind) ? " (" + st.durationMs + "ms)" : "")));
                lblTv.setTextColor(C_TEXT);
                lblTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                lblTv.setTypeface(null, Typeface.BOLD);
                lblTv.setPadding(dp(ctx, 10), 0, dp(ctx, 6), 0);
                row.addView(lblTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (VirtualButtonConfig.STEP_WAIT.equals(st.kind) || VirtualButtonConfig.STEP_CLICK.equals(st.kind)) {
                    TextView bMinus = makeMiniStepBtn(ctx, "-50", C_KEY, C_TEXT);
                    bMinus.setOnClickListener(v -> {
                        st.durationMs = Math.max(20, st.durationMs - 50);
                        refreshSteps[0].run();
                    });
                    TextView bPlus = makeMiniStepBtn(ctx, "+50", C_KEY, C_TEXT);
                    bPlus.setOnClickListener(v -> {
                        st.durationMs = Math.min(3000, st.durationMs + 50);
                        refreshSteps[0].run();
                    });
                    row.addView(bMinus);
                    addLeftMargin(row, bPlus, dp(ctx, 4));
                }

                if (i > 0) {
                    TextView bUp = makeMiniStepBtn(ctx, "↑", C_KEY, C_SUB);
                    bUp.setOnClickListener(v -> {
                        MacroStep tmp = steps.remove(idx);
                        steps.add(idx - 1, tmp);
                        refreshSteps[0].run();
                    });
                    addLeftMargin(row, bUp, dp(ctx, 4));
                }
                TextView bDel = makeMiniStepBtn(ctx, "✕", 0x36FF453A, C_DANGER);
                bDel.setOnClickListener(v -> {
                    steps.remove(idx);
                    refreshSteps[0].run();
                });
                addLeftMargin(row, bDel, dp(ctx, 4));

                stepList.addView(row, rlp);
            }
        };
        refreshSteps[0].run();

        // Right Column: Add Actions & Preset Templates (weight 1.0)
        ScrollView rightScroll = new ScrollView(ctx);
        LinearLayout rightCol = new LinearLayout(ctx);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setPadding(dp(ctx, 12), 0, 0, 0);

        rightCol.addView(makeSectionLabel(ctx, "添加步骤"));

        TextView btnAddKey = makeTileCard(ctx, "+ 添加键盘/鼠标按键", v -> {
            final View[] sub = new View[1];
            sub[0] = buildTokenPicker(ctx, "选择宏步骤按键", (type, lbl, tok) -> {
                steps.add(new MacroStep(VirtualButtonConfig.STEP_CLICK, tok, lbl, 80));
                overlayWrap.removeView(sub[0]);
                refreshSteps[0].run();
            }, () -> overlayWrap.removeView(sub[0]));
            overlayWrap.addView(sub[0], new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        });
        addBottomMargin(rightCol, btnAddKey, dp(ctx, 42), dp(ctx, 6));

        LinearLayout waitRow = new LinearLayout(ctx);
        waitRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] waits = { 50, 100, 200, 500 };
        for (int ms : waits) {
            TextView wb = makeTileCard(ctx, "+" + ms + "ms", v -> {
                steps.add(new MacroStep(VirtualButtonConfig.STEP_WAIT, "", "停顿", ms));
                refreshSteps[0].run();
            });
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, dp(ctx, 38), 1f);
            wlp.setMargins(dp(ctx, 2), 0, dp(ctx, 2), dp(ctx, 6));
            waitRow.addView(wb, wlp);
        }
        rightCol.addView(waitRow);

        rightCol.addView(makeSectionLabel(ctx, "一键填入热门宏模板"));
        TextView tpl1 = makeTileCard(ctx, "⚡ 原神切2号开大 (2→停顿→Q)", v -> {
            etName.setText("2号大招");
            steps.clear();
            steps.add(new MacroStep(VirtualButtonConfig.STEP_CLICK, "2", "2", 60));
            steps.add(new MacroStep(VirtualButtonConfig.STEP_WAIT, "", "停顿", 180));
            steps.add(new MacroStep(VirtualButtonConfig.STEP_CLICK, "Q", "Q", 80));
            refreshSteps[0].run();
        });
        TextView tpl2 = makeTileCard(ctx, "⚔ 永劫一键升龙 (C按下→右键→C松开)", v -> {
            etName.setText("一键升龙");
            steps.clear();
            steps.add(new MacroStep(VirtualButtonConfig.STEP_DOWN, "C", "C", 60));
            steps.add(new MacroStep(VirtualButtonConfig.STEP_WAIT, "", "停顿", 40));
            steps.add(new MacroStep(VirtualButtonConfig.STEP_CLICK, "MOUSE_R", "右键", 90));
            steps.add(new MacroStep(VirtualButtonConfig.STEP_UP, "C", "C", 40));
            refreshSteps[0].run();
        });
        TextView tpl3 = makeTileCard(ctx, "🎯 FPS 瞬镜射击 (右键→60ms→左键)", v -> {
            etName.setText("瞬镜");
            steps.clear();
            steps.add(new MacroStep(VirtualButtonConfig.STEP_DOWN, "MOUSE_R", "右键", 60));
            steps.add(new MacroStep(VirtualButtonConfig.STEP_WAIT, "", "停顿", 60));
            steps.add(new MacroStep(VirtualButtonConfig.STEP_CLICK, "MOUSE_L", "左键", 70));
            steps.add(new MacroStep(VirtualButtonConfig.STEP_UP, "MOUSE_R", "右键", 40));
            refreshSteps[0].run();
        });
        TextView tpl4 = makeTileCard(ctx, "🔁 左键自动连点 (长按循环)", v -> {
            etName.setText("左键连点");
            loopMode[0] = VirtualButtonConfig.MACRO_HOLD_LOOP;
            highlightSegment(ctx, loopBtns, loopMode[0]);
            steps.clear();
            steps.add(new MacroStep(VirtualButtonConfig.STEP_CLICK, "MOUSE_L", "左键", 50));
            steps.add(new MacroStep(VirtualButtonConfig.STEP_WAIT, "", "停顿", 80));
            refreshSteps[0].run();
        });
        for (TextView t : new TextView[]{ tpl1, tpl2, tpl3, tpl4 }) {
            addBottomMargin(rightCol, t, dp(ctx, 40), dp(ctx, 6));
        }

        rightScroll.addView(rightCol);

        split.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.55f));
        split.addView(rightScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));
        root.addView(split, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        btnClear.setOnClickListener(v -> {
            steps.clear();
            refreshSteps[0].run();
        });
        btnSave.setOnClickListener(v -> {
            if (steps.isEmpty()) {
                Toast.makeText(ctx, "请至少添加 1 个宏步骤", Toast.LENGTH_SHORT).show();
                return;
            }
            String name = etName.getText().toString().trim();
            if (name.isEmpty()) name = "⚡连招宏";
            onSave.onSaved(name, steps, loopMode[0]);
        });

        return overlayWrap;
    }

    // ==================== 5. WHEEL / LIST FOLDER EDITOR ====================

    public static View buildFolderEditor(
            final Context ctx,
            final boolean isWheel,
            String initLabel,
            List<FolderSubItem> initItems,
            final OnFolderSaved onSave,
            final Runnable onClose) {

        final int maxItems = isWheel ? 6 : 10;
        final FrameLayout overlayWrap = new FrameLayout(ctx);
        overlayWrap.setClickable(true);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        overlayWrap.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final List<FolderSubItem> list = new ArrayList<>();
        if (initItems != null) {
            for (FolderSubItem s : initItems) list.add(s.copy());
        }

        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 12), dp(ctx, 5));
        topBar.addView(makeBackButton(ctx, onClose),
                new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(isWheel ? "☸ 轮盘功能夹配置 (最多6键 · 按住滑动触发)" : "☰ 列表功能夹配置 (最多10键 · 展开2×5面板)");
        tvTitle.setTextColor(C_GOLD_BRIGHT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topBar.addView(tvTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        TextView btnSave = makeGoldAction(ctx, "保存功能夹");
        topBar.addView(btnSave, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)));

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 18), dp(ctx, 10), dp(ctx, 18), dp(ctx, 12));

        // Name + Add Buttons row
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        final EditText etName = new EditText(ctx);
        etName.setText(initLabel != null && !initLabel.isEmpty() ? initLabel : (isWheel ? "轮盘夹" : "功能夹"));
        etName.setHint("功能夹名称");
        etName.setHintTextColor(C_SUB);
        etName.setTextColor(C_TEXT);
        etName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        etName.setSingleLine(true);
        etName.setBackground(NovaTheme.makeInputBox(ctx, true, 9));
        etName.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        bar.addView(etName, new LinearLayout.LayoutParams(dp(ctx, 150), dp(ctx, 36)));

        final TextView tvCount = new TextView(ctx);
        tvCount.setTextColor(C_SUB);
        tvCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvCount.setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0);
        bar.addView(tvCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnAddKey = makeGoldAction(ctx, "+ 添加单键");
        TextView btnAddCombo = makePillAction(ctx, "+ 添加组合键", 0x2EA58BF5, C_PURPLE);
        bar.addView(btnAddKey);
        addLeftMargin(bar, btnAddCombo, dp(ctx, 8));
        body.addView(bar);

        ScrollView sv = new ScrollView(ctx);
        sv.setBackground(rounded(ctx, C_SURFACE, 12, C_DIV));
        final LinearLayout listBox = new LinearLayout(ctx);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        sv.addView(listBox);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        svLp.topMargin = dp(ctx, 10);
        body.addView(sv, svLp);
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> {
            tvCount.setText("已添加 " + list.size() + " / " + maxItems + " 个子按键");
            listBox.removeAllViews();
            if (list.isEmpty()) {
                TextView empty = new TextView(ctx);
                empty.setText("点击右上角「+ 添加单键」或「+ 添加组合键」收纳常用功能键");
                empty.setTextColor(C_SUB);
                empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(ctx, 12), dp(ctx, 36), dp(ctx, 12), dp(ctx, 36));
                listBox.addView(empty);
                return;
            }
            for (int i = 0; i < list.size(); i++) {
                final int idx = i;
                final FolderSubItem si = list.get(i);
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(rounded(ctx, C_CARD, 9, C_KEY_STR));
                row.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(ctx, 6);

                TextView num = new TextView(ctx);
                num.setText((i + 1) + ".");
                num.setTextColor(C_BLUE);
                num.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                row.addView(num, new LinearLayout.LayoutParams(dp(ctx, 24), ViewGroup.LayoutParams.WRAP_CONTENT));

                EditText etLbl = new EditText(ctx);
                etLbl.setText(si.label);
                etLbl.setTextColor(C_TEXT);
                etLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                etLbl.setSingleLine(true);
                etLbl.setBackground(NovaTheme.makeInputBox(ctx, true, 7));
                etLbl.setPadding(dp(ctx, 8), dp(ctx, 4), dp(ctx, 8), dp(ctx, 4));
                etLbl.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                    @Override public void onTextChanged(CharSequence s, int a, int b, int c) { si.label = s.toString(); }
                    @Override public void afterTextChanged(Editable s) {}
                });
                row.addView(etLbl, new LinearLayout.LayoutParams(dp(ctx, 110), dp(ctx, 32)));

                TextView tvAct = new TextView(ctx);
                tvAct.setText(si.type + " · " + si.action);
                tvAct.setTextColor(C_CYAN);
                tvAct.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                tvAct.setPadding(dp(ctx, 10), 0, dp(ctx, 8), 0);
                row.addView(tvAct, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (!isWheel) {
                    boolean isToggle = si.triggerMode == VirtualButtonConfig.TRIGGER_TOGGLE;
                    TextView btnMode = makeMiniStepBtn(ctx,
                            isToggle ? "锁定模式" : "按住模式",
                            isToggle ? 0x283FE3C5 : C_KEY,
                            isToggle ? C_CYAN : C_TEXT);
                    btnMode.setOnClickListener(v -> {
                        si.triggerMode = si.triggerMode == VirtualButtonConfig.TRIGGER_TOGGLE
                                ? VirtualButtonConfig.TRIGGER_NORMAL : VirtualButtonConfig.TRIGGER_TOGGLE;
                        refresh[0].run();
                    });
                    row.addView(btnMode);
                }

                TextView bDel = makeMiniStepBtn(ctx, "删除", 0x36FF453A, C_DANGER);
                bDel.setOnClickListener(v -> {
                    list.remove(idx);
                    refresh[0].run();
                });
                addLeftMargin(row, bDel, dp(ctx, 6));
                listBox.addView(row, rlp);
            }
        };
        refresh[0].run();

        btnAddKey.setOnClickListener(v -> {
            if (list.size() >= maxItems) {
                Toast.makeText(ctx, "最多只能添加 " + maxItems + " 个子按键", Toast.LENGTH_SHORT).show();
                return;
            }
            final View[] sub = new View[1];
            sub[0] = buildTokenPicker(ctx, "选择子按键", (type, lbl, tok) -> {
                list.add(new FolderSubItem(type, lbl, tok));
                overlayWrap.removeView(sub[0]);
                refresh[0].run();
            }, () -> overlayWrap.removeView(sub[0]));
            overlayWrap.addView(sub[0], new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        });

        btnAddCombo.setOnClickListener(v -> {
            if (list.size() >= maxItems) {
                Toast.makeText(ctx, "最多只能添加 " + maxItems + " 个子按键", Toast.LENGTH_SHORT).show();
                return;
            }
            final View[] sub = new View[1];
            sub[0] = buildComboKeyBuilder(ctx, (lbl, tokens) -> {
                list.add(new FolderSubItem(VirtualButtonConfig.TYPE_COMBO, lbl, tokens));
                overlayWrap.removeView(sub[0]);
                refresh[0].run();
            }, () -> overlayWrap.removeView(sub[0]));
            overlayWrap.addView(sub[0], new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        });

        btnSave.setOnClickListener(v -> {
            if (list.isEmpty()) {
                Toast.makeText(ctx, "请至少添加 1 个子按键", Toast.LENGTH_SHORT).show();
                return;
            }
            String nm = etName.getText().toString().trim();
            if (nm.isEmpty()) nm = isWheel ? "轮盘夹" : "功能夹";
            onSave.onSaved(nm, list);
        });

        return overlayWrap;
    }

    // ==================== 6. OBSIDIAN KINETIC SINGLE-BUTTON PROPERTY INSPECTOR ====================

    public static View buildPropertyInspector(
            final Context ctx,
            final ControlItem item,
            final Runnable onLiveUpdate,
            final Runnable onOpenMacroEditor,
            final Runnable onOpenFolderEditor,
            final Runnable onOpenKeyRebind,
            final Runnable onDuplicate,
            final Runnable onDelete,
            final Runnable onClose) {

        FrameLayout backdrop = new FrameLayout(ctx);
        backdrop.setBackgroundColor(0x70000000);
        backdrop.setClickable(true);
        backdrop.setOnClickListener(v -> onClose.run());

        // Right-docked sleek inspector sheet (360dp wide) so user sees live button preview on the left
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(NovaTheme.makeStreamDrawer(ctx, 18));
        sheet.setClickable(true);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(dp(ctx, 360), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        slp.setMargins(dp(ctx, 10), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10));
        backdrop.addView(sheet, slp);

        // Header
        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        hdr.setBackgroundColor(C_TOPBAR);
        TextView title = new TextView(ctx);
        title.setText("⚙ 按键属性 · " + item.label);
        title.setTextColor(C_GOLD_BRIGHT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        title.setTypeface(null, Typeface.BOLD);
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView btnDone = makeGoldAction(ctx, "完成");
        btnDone.setOnClickListener(v -> onClose.run());
        hdr.addView(btnDone);
        sheet.addView(hdr);

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 18));

        // 1. Name & Action/Editor Entry
        body.addView(makeMiniLabel(ctx, "显示名称与绑定"));
        LinearLayout nameRow = new LinearLayout(ctx);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);

        EditText etLabel = new EditText(ctx);
        etLabel.setText(item.label);
        etLabel.setTextColor(C_TEXT);
        etLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        etLabel.setSingleLine(true);
        etLabel.setBackground(NovaTheme.makeInputBox(ctx, true, 9));
        etLabel.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        etLabel.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                item.label = s.toString();
                title.setText("⚙ 按键属性 · " + item.label);
                onLiveUpdate.run();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        nameRow.addView(etLabel, new LinearLayout.LayoutParams(0, dp(ctx, 36), 1f));

        if (VirtualButtonConfig.TYPE_MACRO.equals(item.type)) {
            TextView bMacro = makePillAction(ctx, "编排宏步骤", 0x2EA58BF5, C_PURPLE);
            bMacro.setOnClickListener(v -> onOpenMacroEditor.run());
            addLeftMargin(nameRow, bMacro, dp(ctx, 8));
        } else if (VirtualButtonConfig.TYPE_WHEEL_FOLDER.equals(item.type) || VirtualButtonConfig.TYPE_LIST_FOLDER.equals(item.type)) {
            TextView bFolder = makePillAction(ctx, "编辑子按键", 0x283FE3C5, C_CYAN);
            bFolder.setOnClickListener(v -> onOpenFolderEditor.run());
            addLeftMargin(nameRow, bFolder, dp(ctx, 8));
        } else if (VirtualButtonConfig.TYPE_KEY.equals(item.type) || VirtualButtonConfig.TYPE_MOUSE.equals(item.type)) {
            TextView bBind = makePillAction(ctx, "重绑按键", 0x24E8C684, C_GOLD_BRIGHT);
            bBind.setOnClickListener(v -> onOpenKeyRebind.run());
            addLeftMargin(nameRow, bBind, dp(ctx, 8));
        }
        body.addView(nameRow);

        // 2. Individual Scale Slider (50% .. 220%)
        final TextView tvScale = makeMiniLabel(ctx, "按键大小：" + Math.round(item.scale * 100) + "%");
        body.addView(tvScale);
        SeekBar sbScale = new SeekBar(ctx);
        sbScale.setMax(170);
        sbScale.setProgress(Math.max(0, Math.min(170, Math.round(item.scale * 100) - 50)));
        sbScale.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                if (!fromUser) return;
                item.scale = (50 + p) / 100f;
                tvScale.setText("按键大小：" + (50 + p) + "%");
                onLiveUpdate.run();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        body.addView(sbScale);

        // 3. Individual Opacity Slider (0% .. 100% + Complete Transparency 0% preset)
        final TextView tvOp = makeMiniLabel(ctx, "单键透明度：" + Math.round(item.opacity * 100) + "%"
                + (item.opacity <= 0.01f ? "（完全透明）" : ""));
        body.addView(tvOp);
        final SeekBar sbOp = new SeekBar(ctx);
        sbOp.setMax(100);
        sbOp.setProgress(Math.max(0, Math.min(100, Math.round(item.opacity * 100))));
        sbOp.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                item.opacity = p / 100f;
                tvOp.setText("单键透明度：" + p + "%" + (p == 0 ? "（完全透明）" : ""));
                if (fromUser) onLiveUpdate.run();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        body.addView(sbOp);

        LinearLayout opRow = new LinearLayout(ctx);
        opRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] opVals = { 0, 25, 50, 100 };
        String[] opNames = { "完全透明 0%", "25%", "50%", "100%" };
        for (int i = 0; i < opVals.length; i++) {
            final int ov = opVals[i];
            TextView ob = makeMiniStepBtn(ctx, opNames[i], ov == 0 ? 0x243FE3C5 : C_KEY, ov == 0 ? C_CYAN : C_TEXT);
            ob.setOnClickListener(v -> {
                item.opacity = ov / 100f;
                sbOp.setProgress(ov);
                onLiveUpdate.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, ov == 0 ? 1.5f : 1f);
            lp.setMargins(dp(ctx, 2), dp(ctx, 4), dp(ctx, 2), dp(ctx, 4));
            opRow.addView(ob, lp);
        }
        body.addView(opRow);

        // 4. Trigger Mode (for standard keys/mouse/combo/gamepad/screen_tap)
        boolean isButtonLike = VirtualButtonConfig.TYPE_KEY.equals(item.type)
                || VirtualButtonConfig.TYPE_MOUSE.equals(item.type)
                || VirtualButtonConfig.TYPE_COMBO.equals(item.type)
                || VirtualButtonConfig.TYPE_GP_BTN.equals(item.type)
                || VirtualButtonConfig.TYPE_SCREEN_TAP.equals(item.type);

        if (isButtonLike) {
            body.addView(makeMiniLabel(ctx, "触发方式"));
            LinearLayout trigSeg = new LinearLayout(ctx);
            trigSeg.setOrientation(LinearLayout.HORIZONTAL);
            trigSeg.setBackground(rounded(ctx, C_SURFACE, 9, C_KEY_STR));
            trigSeg.setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
            final TextView[] trigBtns = new TextView[4];
            String[] tNames = { "按住", "锁定", "连发", "抬起" };
            final LinearLayout rapidRow = new LinearLayout(ctx);
            rapidRow.setOrientation(LinearLayout.VERTICAL);

            for (int i = 0; i < 4; i++) {
                final int idx = i;
                TextView tb = new TextView(ctx);
                tb.setText(tNames[i]);
                tb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                tb.setTypeface(null, Typeface.BOLD);
                tb.setGravity(Gravity.CENTER);
                tb.setPadding(dp(ctx, 4), dp(ctx, 7), dp(ctx, 4), dp(ctx, 7));
                trigBtns[i] = tb;
                tb.setOnClickListener(v -> {
                    item.setTriggerMode(idx);
                    highlightSegment(ctx, trigBtns, idx);
                    rapidRow.setVisibility(idx == VirtualButtonConfig.TRIGGER_RAPID_FIRE ? View.VISIBLE : View.GONE);
                    onLiveUpdate.run();
                });
                trigSeg.addView(tb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            highlightSegment(ctx, trigBtns, item.effectiveTriggerMode());
            body.addView(trigSeg);

            // Rapid-fire frequency slider
            final TextView tvHz = makeMiniLabel(ctx, "连发频率：" + item.rapidRateHz + " 次/秒");
            SeekBar sbHz = new SeekBar(ctx);
            sbHz.setMax(18); // 2..20
            sbHz.setProgress(Math.max(0, Math.min(18, item.rapidRateHz - 2)));
            sbHz.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                    if (!fromUser) return;
                    item.rapidRateHz = 2 + p;
                    tvHz.setText("连发频率：" + item.rapidRateHz + " 次/秒");
                    onLiveUpdate.run();
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            rapidRow.addView(tvHz);
            rapidRow.addView(sbHz);
            rapidRow.setVisibility(item.effectiveTriggerMode() == VirtualButtonConfig.TRIGGER_RAPID_FIRE ? View.VISIBLE : View.GONE);
            body.addView(rapidRow);

            // Aim on drag toggle (press & slide to aim)
            body.addView(makeInlineSwitch(ctx, "按住移动鼠标视角 (边按边瞄准)", item.aimOnDrag, checked -> {
                item.aimOnDrag = checked;
                onLiveUpdate.run();
            }));
        }

        // 5. WASD Wheel specific toggles
        if (VirtualButtonConfig.TYPE_WASD.equals(item.type)) {
            body.addView(makeInlineSwitch(ctx, "上推轮盘边缘自动疾跑 (Shift)", item.sprintLock, checked -> {
                item.sprintLock = checked;
                onLiveUpdate.run();
            }));
            body.addView(makeInlineSwitch(ctx, "动态摇杆中心 (随手指落点定位)", item.dynamicStick, checked -> {
                item.dynamicStick = checked;
                onLiveUpdate.run();
            }));
            body.addView(makeInlineSwitch(ctx, "绑定方向键 (↑↓←→ 替代 WASD)", "ARROWS".equalsIgnoreCase(item.action), checked -> {
                item.action = checked ? "ARROWS" : "WASD";
                item.label = checked ? "↑↓←→" : "WASD";
                etLabel.setText(item.label);
                onLiveUpdate.run();
            }));
        }

        // 6. Sensitivity (for LOOK_PAD / SCROLL_BAR / aimOnDrag)
        if (VirtualButtonConfig.TYPE_LOOK_PAD.equals(item.type)
                || VirtualButtonConfig.TYPE_SCROLL_BAR.equals(item.type)
                || isButtonLike) {
            final TextView tvSens = makeMiniLabel(ctx, "滑动灵敏度：" + String.format(Locale.US, "%.1fx", item.sensitivity));
            body.addView(tvSens);
            SeekBar sbSens = new SeekBar(ctx);
            sbSens.setMax(31); // 0.4 .. 3.5
            sbSens.setProgress(Math.max(0, Math.min(31, Math.round((item.sensitivity - 0.4f) * 10f))));
            sbSens.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                    if (!fromUser) return;
                    item.sensitivity = (4 + p) / 10f;
                    tvSens.setText("滑动灵敏度：" + String.format(Locale.US, "%.1fx", item.sensitivity));
                    onLiveUpdate.run();
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            body.addView(sbSens);
        }

        // 7. Shape & Color Palette
        body.addView(makeInlineSwitch(ctx, "圆形外观", item.round, checked -> {
            item.round = checked;
            onLiveUpdate.run();
        }));

        body.addView(makeMiniLabel(ctx, "按键配色"));
        LinearLayout colorRow = new LinearLayout(ctx);
        colorRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] palette = {
                0xCC1E293B, 0xCC0D9488, 0xCC2563EB, 0xCC7C3AED,
                0xCCB91C1C, 0xCCD97706, 0xCC15803D, 0xCC0F172A
        };
        for (int col : palette) {
            View sw = new View(ctx);
            sw.setBackground(rounded(ctx, col, 14, col == item.color ? C_GOLD_BRIGHT : C_KEY_STR));
            sw.setOnClickListener(v -> {
                item.color = col;
                onLiveUpdate.run();
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(ctx, 28), dp(ctx, 28));
            clp.setMargins(dp(ctx, 3), dp(ctx, 4), dp(ctx, 3), dp(ctx, 4));
            colorRow.addView(sw, clp);
        }
        body.addView(colorRow);

        // 8. 1% Precision Position Nudge
        body.addView(makeMiniLabel(ctx, "精准位置微调 (1%)"));
        LinearLayout nudgeRow = new LinearLayout(ctx);
        nudgeRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] dirs = { "← 左", "→ 右", "↑ 上", "↓ 下" };
        float[][] deltas = { {-0.01f, 0}, {0.01f, 0}, {0, -0.01f}, {0, 0.01f} };
        for (int i = 0; i < 4; i++) {
            final float dx = deltas[i][0], dy = deltas[i][1];
            TextView nb = makeMiniStepBtn(ctx, dirs[i], C_KEY, C_TEXT);
            nb.setOnClickListener(v -> {
                item.xPct = Math.max(0.0f, Math.min(1.0f, item.xPct + dx));
                item.yPct = Math.max(0.0f, Math.min(1.0f, item.yPct + dy));
                onLiveUpdate.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(ctx, 2), dp(ctx, 4), dp(ctx, 2), dp(ctx, 4));
            nudgeRow.addView(nb, lp);
        }
        body.addView(nudgeRow);

        // 9. Duplicate & Delete Footer
        LinearLayout footRow = new LinearLayout(ctx);
        footRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.topMargin = dp(ctx, 12);

        TextView btnDup = makePillAction(ctx, "❐ 复制按键", 0x24E8C684, C_GOLD_BRIGHT);
        btnDup.setGravity(Gravity.CENTER);
        btnDup.setOnClickListener(v -> onDuplicate.run());

        TextView btnDel = makePillAction(ctx, "🗑 删除按键", 0x36FF453A, C_DANGER);
        btnDel.setGravity(Gravity.CENTER);
        btnDel.setOnClickListener(v -> onDelete.run());

        LinearLayout.LayoutParams d1 = new LinearLayout.LayoutParams(0, dp(ctx, 38), 1f);
        d1.rightMargin = dp(ctx, 6);
        LinearLayout.LayoutParams d2 = new LinearLayout.LayoutParams(0, dp(ctx, 38), 1f);
        d2.leftMargin = dp(ctx, 6);
        footRow.addView(btnDup, d1);
        footRow.addView(btnDel, d2);
        body.addView(footRow, fLp);

        scroll.addView(body);
        sheet.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return backdrop;
    }

    // ==================== VISUAL FULL PC KEYBOARD GRID ====================

    private static View buildFullPcKeyboard(Context ctx, final OnTokenTap onTap) {
        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 10));

        LinearLayout leftBlock = new LinearLayout(ctx);
        leftBlock.setOrientation(LinearLayout.VERTICAL);

        String[][][] mainRows = {
                {{"Esc","ESC","1.0"}, {"","","0.5"}, {"F1","F1","1.0"}, {"F2","F2","1.0"}, {"F3","F3","1.0"}, {"F4","F4","1.0"},
                 {"","","0.4"}, {"F5","F5","1.0"}, {"F6","F6","1.0"}, {"F7","F7","1.0"}, {"F8","F8","1.0"},
                 {"","","0.4"}, {"F9","F9","1.0"}, {"F10","F10","1.0"}, {"F11","F11","1.0"}, {"F12","F12","1.0"}},
                {{"`","`","1.0"}, {"1","1","1.0"}, {"2","2","1.0"}, {"3","3","1.0"}, {"4","4","1.0"}, {"5","5","1.0"},
                 {"6","6","1.0"}, {"7","7","1.0"}, {"8","8","1.0"}, {"9","9","1.0"}, {"0","0","1.0"}, {"-","-","1.0"}, {"=","=","1.0"}, {"⌫","BACKSPACE","1.9"}},
                {{"Tab","TAB","1.45"}, {"Q","Q","1.0"}, {"W","W","1.0"}, {"E","E","1.0"}, {"R","R","1.0"}, {"T","T","1.0"},
                 {"Y","Y","1.0"}, {"U","U","1.0"}, {"I","I","1.0"}, {"O","O","1.0"}, {"P","P","1.0"}, {"[","[","1.0"}, {"]","]","1.0"}, {"\\","\\","1.45"}},
                {{"Caps","CAPS","1.75"}, {"A","A","1.0"}, {"S","S","1.0"}, {"D","D","1.0"}, {"F","F","1.0"}, {"G","G","1.0"},
                 {"H","H","1.0"}, {"J","J","1.0"}, {"K","K","1.0"}, {"L","L","1.0"}, {";",";","1.0"}, {"'","'","1.0"}, {"Enter","ENTER","2.15"}},
                {{"Shift","SHIFT","2.25"}, {"Z","Z","1.0"}, {"X","X","1.0"}, {"C","C","1.0"}, {"V","V","1.0"}, {"B","B","1.0"},
                 {"N","N","1.0"}, {"M","M","1.0"}, {",",",","1.0"}, {".",".","1.0"}, {"/","/","1.0"}, {"Shift","RSHIFT","2.65"}},
                {{"Ctrl","CTRL","1.35"}, {"Win","WIN","1.25"}, {"Alt","ALT","1.25"}, {"Space","SPACE","6.0"},
                 {"Alt","RALT","1.25"}, {"Win","RWIN","1.25"}, {"Menu","MENU","1.25"}, {"Ctrl","RCTRL","1.3"}}
        };

        for (String[][] rowSpec : mainRows) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (String[] k : rowSpec) {
                float w = Float.parseFloat(k[2]);
                if (k[0].isEmpty()) {
                    row.addView(new View(ctx), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w));
                } else {
                    TextView keyBtn = makeKeyCap(ctx, k[0], () -> onTap.onTap(k[0], k[1]));
                    LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w);
                    klp.setMargins(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
                    row.addView(keyBtn, klp);
                }
            }
            leftBlock.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        LinearLayout rightBlock = new LinearLayout(ctx);
        rightBlock.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f);
        rLp.leftMargin = dp(ctx, 8);

        LinearLayout modeSeg = new LinearLayout(ctx);
        modeSeg.setOrientation(LinearLayout.HORIZONTAL);
        modeSeg.setBackground(rounded(ctx, C_SURFACE, 9, C_KEY_STR));
        modeSeg.setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
        final TextView[] rightTabs = new TextView[2];
        final FrameLayout rightBody = new FrameLayout(ctx);

        final View ctrlCluster = buildControlCluster(ctx, onTap);
        final View numpadCluster = buildNumpadCluster(ctx, onTap);
        rightBody.addView(ctrlCluster, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rightBody.addView(numpadCluster, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        numpadCluster.setVisibility(View.GONE);

        String[] rNames = { "控制键", "数字键" };
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            TextView rt = new TextView(ctx);
            rt.setText(rNames[i]);
            rt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            rt.setTypeface(null, Typeface.BOLD);
            rt.setGravity(Gravity.CENTER);
            rightTabs[i] = rt;
            rt.setOnClickListener(v -> {
                highlightSegment(ctx, rightTabs, idx);
                ctrlCluster.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
                numpadCluster.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
            });
            modeSeg.addView(rt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        highlightSegment(ctx, rightTabs, 0);

        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        segLp.setMargins(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 3));
        rightBlock.addView(modeSeg, segLp);
        rightBlock.addView(rightBody, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 5f));

        container.addView(leftBlock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3.45f));
        container.addView(rightBlock, rLp);
        return container;
    }

    private static View buildControlCluster(Context ctx, OnTokenTap onTap) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        String[][][] rows = {
                {{"Prtsc","PRTSC"}, {"Scroll","SCROLL"}, {"Pause","PAUSE"}},
                {{"Ins","INS"}, {"Home","HOME"}, {"PgUp","PGUP"}},
                {{"Del","DEL"}, {"End","END"}, {"PgDn","PGDN"}},
                {{"",""}, {"↑","UP"}, {"",""}},
                {{"←","LEFT"}, {"↓","DOWN"}, {"→","RIGHT"}}
        };
        for (String[][] r : rows) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (String[] k : r) {
                if (k[0].isEmpty()) {
                    row.addView(new View(ctx), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                } else {
                    TextView b = makeKeyCap(ctx, k[0], () -> onTap.onTap(k[0], k[1]));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    lp.setMargins(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
                    row.addView(b, lp);
                }
            }
            col.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        return col;
    }

    private static View buildNumpadCluster(Context ctx, OnTokenTap onTap) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        String[][][] rows = {
                {{"Num","NUMLOCK"}, {"/","NUM_DIV"}, {"*","NUM_MUL"}, {"-","NUM_SUB"}},
                {{"7","NUM7"}, {"8","NUM8"}, {"9","NUM9"}, {"+","NUM_ADD"}},
                {{"4","NUM4"}, {"5","NUM5"}, {"6","NUM6"}, {"+","NUM_ADD"}},
                {{"1","NUM1"}, {"2","NUM2"}, {"3","NUM3"}, {"Ent","NUM_ENTER"}},
                {{"0","NUM0"}, {"0","NUM0"}, {".","NUM_DOT"}, {"Ent","NUM_ENTER"}}
        };
        for (String[][] r : rows) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (String[] k : r) {
                TextView b = makeKeyCap(ctx, k[0], () -> onTap.onTap(k[0], k[1]));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lp.setMargins(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
                row.addView(b, lp);
            }
            col.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        return col;
    }

    private static View buildMouseAndWheelTab(Context ctx, OnControlPicked onPick, boolean includeWheels) {
        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 20), dp(ctx, 12), dp(ctx, 20), dp(ctx, 16));

        body.addView(makeSectionLabel(ctx, "鼠标按键与滚轮"));
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        String[][] mouseSpecs = {
                {"左键", "MOUSE_L"}, {"双击左键", "MOUSE_L_DBL"}, {"右键", "MOUSE_R"}, {"中键", "MOUSE_M"},
                {"侧键 X1", "MOUSE_X1"}, {"侧键 X2", "MOUSE_X2"},
                {"滚轮↑", "WHEEL_UP"}, {"滚轮↓", "WHEEL_DOWN"}
        };
        for (String[] m : mouseSpecs) {
            TextView tile = makeTileCard(ctx, m[0], v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_MOUSE, m[0], m[1], 0.5f, 0.5f, 56, 56, 0xCC0D9488, true, false, true, false, 1.0f)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 52), 1f);
            lp.setMargins(dp(ctx, 3), dp(ctx, 4), dp(ctx, 3), dp(ctx, 4));
            row1.addView(tile, lp);
        }
        body.addView(row1);

        if (includeWheels) {
            body.addView(makeSectionLabel(ctx, "方向轮盘、滚轮滑条与视角区"));
            LinearLayout row2 = new LinearLayout(ctx);
            row2.setOrientation(LinearLayout.HORIZONTAL);

            TextView tWasd = makeTileCard(ctx, "🕹 WASD 轮盘", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_WASD, "WASD", "WASD", 0.16f, 0.68f, 144, 144, 0x990D1824, true, false, false, true, 1f)));
            TextView tArrows = makeTileCard(ctx, "🕹 方向键轮盘", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_WASD, "↑↓←→", "ARROWS", 0.16f, 0.68f, 140, 140, 0x990D1824, true, false, false, false, 1f)));
            TextView tScroll = makeTileCard(ctx, "↕ 滚轮滑条", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_SCROLL_BAR, "滚轮", "SCROLL", 0.94f, 0.45f, 38, 128, 0xCC1E293B, false, false, 1.0f)));
            TextView tLook = makeTileCard(ctx, "🎥 视角滑动区", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_LOOK_PAD, "视角滑动区", "CAMERA_MOUSE", 0.70f, 0.48f, 230, 160, 0x1814B8A6, false, false, 1.0f)));
            TextView tStickL = makeTileCard(ctx, "🎮 左摇杆", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_JOYSTICK_L, "L", "STICK_L", 0.16f, 0.68f, 134, 134, 0x990D1824, true, false, 1f)));
            TextView tStickR = makeTileCard(ctx, "🎮 右摇杆", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_JOYSTICK_R, "R", "STICK_R", 0.72f, 0.68f, 120, 120, 0x990D1824, true, false, 1f)));

            for (TextView t : new TextView[]{tWasd, tArrows, tScroll, tLook, tStickL, tStickR}) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 60), 1f);
                lp.setMargins(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
                row2.addView(t, lp);
            }
            body.addView(row2);
        }
        sv.addView(body);
        return sv;
    }

    private static View buildComboMouseTab(Context ctx, OnTokenTap onTap) {
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.setPadding(dp(ctx, 24), dp(ctx, 18), dp(ctx, 24), dp(ctx, 18));
        String[][] mouseSpecs = {
                {"左键", "MOUSE_L"}, {"双击左键", "MOUSE_L_DBL"}, {"右键", "MOUSE_R"}, {"中键", "MOUSE_M"},
                {"侧键1", "MOUSE_X1"}, {"侧键2", "MOUSE_X2"}, {"滚↑", "WHEEL_UP"}, {"滚↓", "WHEEL_DOWN"}
        };
        for (String[] m : mouseSpecs) {
            TextView tile = makeTileCard(ctx, m[0], v -> onTap.onTap(m[0], m[1]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 64), 1f);
            lp.setMargins(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
            body.addView(tile, lp);
        }
        return body;
    }

    private static View buildFunctionKeysTab(Context ctx, OnControlPicked onPick) {
        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 20), dp(ctx, 10), dp(ctx, 20), dp(ctx, 16));

        body.addView(makeSectionLabel(ctx, "特色功能夹与宏按键"));
        LinearLayout row0 = new LinearLayout(ctx);
        row0.setOrientation(LinearLayout.HORIZONTAL);

        TextView tWheel = makeTileCard(ctx, "☸ 轮盘功能夹\n(按住滑动选6键)", v -> {
            ControlItem it = new ControlItem(VirtualButtonConfig.TYPE_WHEEL_FOLDER, "轮盘夹", "",
                    0.5f, 0.5f, 56, 56, 0xCC1E3A5F, true, false, 1f);
            it.subItems.add(new FolderSubItem(VirtualButtonConfig.TYPE_KEY, "地图", "M"));
            it.subItems.add(new FolderSubItem(VirtualButtonConfig.TYPE_KEY, "背包", "B"));
            it.subItems.add(new FolderSubItem(VirtualButtonConfig.TYPE_KEY, "任务", "J"));
            it.subItems.add(new FolderSubItem(VirtualButtonConfig.TYPE_KEY, "菜单", "ESC"));
            onPick.onPicked(it);
        });
        TextView tList = makeTileCard(ctx, "☰ 列表功能夹\n(展开10键面板)", v -> {
            ControlItem it = new ControlItem(VirtualButtonConfig.TYPE_LIST_FOLDER, "功能夹", "",
                    0.5f, 0.5f, 54, 46, 0xCC1E3A5F, false, false, 1f);
            it.subItems.add(new FolderSubItem(VirtualButtonConfig.TYPE_KEY, "F1", "F1"));
            it.subItems.add(new FolderSubItem(VirtualButtonConfig.TYPE_KEY, "F2", "F2"));
            it.subItems.add(new FolderSubItem(VirtualButtonConfig.TYPE_KEY, "F3", "F3"));
            it.subItems.add(new FolderSubItem(VirtualButtonConfig.TYPE_KEY, "F4", "F4"));
            onPick.onPicked(it);
        });
        TextView tMacro = makeTileCard(ctx, "⚡ 宏按键\n(可视化连招)", v -> {
            ControlItem it = new ControlItem(VirtualButtonConfig.TYPE_MACRO, "⚡宏", "",
                    0.5f, 0.5f, 64, 44, 0xCC6D28D9, false, false, 1f);
            it.macroSteps.add(new MacroStep(VirtualButtonConfig.STEP_CLICK, "E", "E", 80));
            it.macroSteps.add(new MacroStep(VirtualButtonConfig.STEP_WAIT, "", "停顿", 150));
            it.macroSteps.add(new MacroStep(VirtualButtonConfig.STEP_CLICK, "Q", "Q", 80));
            onPick.onPicked(it);
        });
        TextView tTap = makeTileCard(ctx, "🎯 屏幕定点点击\n(点击所在坐标)", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_SCREEN_TAP, "定点", "MOUSE_L", 0.5f, 0.5f, 52, 52, 0xCC0D9488, true, false, 1f)));

        for (TextView t : new TextView[]{ tWheel, tList, tMacro, tTap }) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 60), 1f);
            lp.setMargins(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
            row0.addView(t, lp);
        }
        body.addView(row0);

        body.addView(makeSectionLabel(ctx, "实用系统功能键"));
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        TextView tHide = makeTileCard(ctx, "👁 一键隐藏", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_FUNC, "👁", VirtualButtonConfig.FUNC_HIDE_ALL, 0.94f, 0.14f, 44, 44, 0xAA1E293B, true, false, 1f)));
        TextView tMag = makeTileCard(ctx, "🔍 界面放大(2x)", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_FUNC, "🔍", VirtualButtonConfig.FUNC_MAGNIFIER, 0.08f, 0.22f, 46, 46, 0xCC0F766E, true, false, 1f)));
        TextView tRClick = makeTileCard(ctx, "🖱 右键模式", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_FUNC, "右键", VirtualButtonConfig.FUNC_RIGHT_CLICK, 0.14f, 0.22f, 54, 42, 0xCC1E3A5F, false, true, 1f)));
        TextView tKb = makeTileCard(ctx, "⌨ 键盘输入", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_FUNC, "⌨", VirtualButtonConfig.FUNC_KEYBOARD, 0.21f, 0.22f, 46, 42, 0xCC334155, false, false, 1f)));
        TextView tAltTab = makeTileCard(ctx, "⇄ Alt+Tab", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_COMBO, "Alt+Tab", "ALT,TAB", 0.5f, 0.5f, 66, 40, 0xCC0F766E, false, false, 1f)));

        for (TextView t : new TextView[]{ tHide, tMag, tRClick, tKb, tAltTab }) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 52), 1f);
            lp.setMargins(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
            row1.addView(t, lp);
        }
        body.addView(row1);

        body.addView(makeSectionLabel(ctx, "Xbox 手柄按键"));
        LinearLayout row2 = new LinearLayout(ctx);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        String[] gpKeys = { "A", "B", "X", "Y", "LB", "RB", "LT", "RT", "START", "BACK" };
        for (String gk : gpKeys) {
            TextView t = makeTileCard(ctx, gk, v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_GP_BTN, gk, gk, 0.5f, 0.5f, 48, 48, 0xCC1E293B, true, false, 1f)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 48), 1f);
            lp.setMargins(dp(ctx, 3), dp(ctx, 4), dp(ctx, 3), dp(ctx, 4));
            row2.addView(t, lp);
        }
        body.addView(row2);

        sv.addView(body);
        return sv;
    }

    // ==================== SHARED UI HELPERS ====================

    private static View makeInlineSwitch(Context ctx, String label, boolean checked, OnBoolChange cb) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(ctx, 6), 0, dp(ctx, 6));
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(C_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(ctx);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((b, c) -> cb.onChange(c));
        row.addView(sw);
        return row;
    }

    private static TextView makeMiniLabel(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(C_BLUE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(ctx, 8), 0, dp(ctx, 4));
        return tv;
    }

    private static TextView makeMiniStepBtn(Context ctx, String text, int bg, int fg) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        b.setTypeface(null, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(ctx, 8), dp(ctx, 5), dp(ctx, 8), dp(ctx, 5));
        b.setBackground(rounded(ctx, bg, 7, 0));
        NovaTheme.attachSpring(b, 0.94f);
        return b;
    }

    private static void addLeftMargin(LinearLayout row, View child, int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = px;
        row.addView(child, lp);
    }

    private static void addBottomMargin(LinearLayout col, View child, int heightPx, int bottomPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx);
        lp.bottomMargin = bottomPx;
        col.addView(child, lp);
    }

    private static View buildAxisSliderRow(Context ctx, String title, float initVal, final OnFloatChange cb) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));

        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextColor(C_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        row.addView(tv, new LinearLayout.LayoutParams(dp(ctx, 130), ViewGroup.LayoutParams.WRAP_CONTENT));

        SeekBar sb = new SeekBar(ctx);
        sb.setMax(33);
        sb.setProgress(Math.max(0, Math.min(33, Math.round((initVal - 0.2f) * 10f))));
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView valTv = new TextView(ctx);
        valTv.setText(String.format(Locale.US, "%.1fx", initVal));
        valTv.setTextColor(C_CYAN);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        valTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        valTv.setGravity(Gravity.END);
        row.addView(valTv, new LinearLayout.LayoutParams(dp(ctx, 46), ViewGroup.LayoutParams.WRAP_CONTENT));

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                float v = (2 + p) / 10f;
                valTv.setText(String.format(Locale.US, "%.1fx", v));
                if (fromUser) cb.onChange(v);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        return row;
    }

    private interface OnFloatChange { void onChange(float v); }
    private interface OnBoolChange { void onChange(boolean v); }

    private static LinearLayout buildToggleDescCard(Context ctx, String title, String desc, boolean initChecked, OnBoolChange cb) {
        LinearLayout card = makeDarkCard(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextColor(C_TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        t.setTypeface(null, Typeface.BOLD);
        TextView d = new TextView(ctx);
        d.setText(desc);
        d.setTextColor(C_SUB);
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        d.setPadding(0, dp(ctx, 4), dp(ctx, 10), 0);
        col.addView(t);
        col.addView(d);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(ctx);
        sw.setChecked(initChecked);
        sw.setOnCheckedChangeListener((b, isChecked) -> cb.onChange(isChecked));
        row.addView(sw);
        card.addView(row);
        return card;
    }

    private static LinearLayout makeDarkCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(ctx, C_CARD, 14, C_DIV));
        card.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 10);
        card.setLayoutParams(lp);
        return card;
    }

    private static TextView makeSectionLabel(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(C_BLUE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(dp(ctx, 4), dp(ctx, 6), 0, dp(ctx, 6));
        return tv;
    }

    private static View makeDivider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(C_DIV);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 0.8f));
        lp.topMargin = dp(ctx, 8);
        lp.bottomMargin = dp(ctx, 8);
        v.setLayoutParams(lp);
        return v;
    }

    private static TextView makeBackButton(Context ctx, Runnable onClose) {
        TextView b = new TextView(ctx);
        b.setText("‹");
        b.setTextColor(C_GOLD_BRIGHT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f);
        b.setGravity(Gravity.CENTER);
        NovaTheme.attachSpring(b, 0.90f);
        b.setOnClickListener(v -> onClose.run());
        return b;
    }

    private static TextView makePillAction(Context ctx, String label, int bg, int fg) {
        TextView b = new TextView(ctx);
        b.setText(label);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
        b.setBackground(rounded(ctx, bg, 9, 0));
        NovaTheme.attachSpring(b, 0.94f);
        return b;
    }

    private static TextView makeGoldAction(Context ctx, String label) {
        TextView b = new TextView(ctx);
        b.setText(label);
        b.setTextColor(C_ON_GOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(ctx, 13), dp(ctx, 6), dp(ctx, 13), dp(ctx, 6));
        b.setBackground(NovaTheme.makePrimaryGoldButton(ctx, true, 9));
        NovaTheme.attachSpring(b, 0.94f);
        return b;
    }

    private static TextView makeKeyCap(Context ctx, String label, Runnable onTap) {
        TextView b = new TextView(ctx);
        b.setText(label);
        b.setTextColor(C_TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, label.length() > 3 ? 10.5f : 12f);
        b.setTypeface(null, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(rounded(ctx, C_KEY, 8, C_KEY_STR));
        NovaTheme.attachSpring(b, 0.94f);
        b.setOnClickListener(v -> onTap.run());
        return b;
    }

    private static TextView makeTileCard(Context ctx, String label, View.OnClickListener click) {
        TextView b = new TextView(ctx);
        b.setText(label);
        b.setTextColor(C_TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(rounded(ctx, C_KEY, 10, C_KEY_STR));
        b.setPadding(dp(ctx, 6), dp(ctx, 4), dp(ctx, 6), dp(ctx, 4));
        NovaTheme.attachSpring(b, 0.95f);
        b.setOnClickListener(click);
        return b;
    }

    private static void selectUnderlineTab(int idx, TextView[] labels, View[] lines, View[] pages) {
        for (int i = 0; i < labels.length; i++) {
            boolean on = i == idx;
            labels[i].setTextColor(on ? C_GOLD_BRIGHT : C_SUB);
            lines[i].setVisibility(on ? View.VISIBLE : View.INVISIBLE);
            pages[i].setVisibility(on ? View.VISIBLE : View.GONE);
        }
    }

    private static void highlightSegment(Context ctx, TextView[] btns, int activeIdx) {
        for (int i = 0; i < btns.length; i++) {
            boolean on = i == activeIdx;
            btns[i].setTextColor(on ? C_ON_GOLD : C_SUB);
            btns[i].setBackground(on ? NovaTheme.makePrimaryGoldButton(ctx, true, 8) : null);
        }
    }

    private static GradientDrawable rounded(Context ctx, int fill, int radiusDp, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (stroke != 0) gd.setStroke(dp(ctx, 1), stroke);
        return gd;
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
