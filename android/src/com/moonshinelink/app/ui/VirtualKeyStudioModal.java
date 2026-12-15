package com.moonshinelink.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.moonshinelink.app.ui.VirtualButtonConfig.Cam3dConfig;
import com.moonshinelink.app.ui.VirtualButtonConfig.ControlItem;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen dark Pro Studio modals matching Screenshots 3, 4, 6 & 7:
 *  1) Single Key / Mouse / Wheel / Function Key Visual Picker
 *  2) 2~4 Key Simultaneous Combo Builder
 *  3) 3D Camera Control (视角控制) Settings Page
 */
public final class VirtualKeyStudioModal {
    private static final int C_BG       = 0xF514161D;
    private static final int C_TOPBAR   = 0xFF0E1016;
    private static final int C_CARD     = 0xFF282C36;
    private static final int C_SURFACE  = 0xFF1E222B;
    private static final int C_KEY      = 0xFF343946;
    private static final int C_KEY_STR  = 0xFF474E5E;
    private static final int C_BLUE     = 0xFF3B82F6;
    private static final int C_TEXT     = 0xFFF1F5F9;
    private static final int C_SUB      = 0xFF94A3B8;
    private static final int C_DIV      = 0xFF3B404E;

    public interface OnControlPicked {
        void onPicked(ControlItem item);
    }

    public interface OnComboPicked {
        void onComboPicked(String label, String commaTokens);
    }

    public interface OnCam3dChanged {
        void onChanged(Cam3dConfig cfg);
    }

    private interface OnTokenTap {
        void onTap(String label, String token);
    }

    private VirtualKeyStudioModal() {}

    // ==================== 1. SINGLE KEY VISUAL PICKER (Screenshot 7) ====================

    public static View buildSingleKeyPicker(Context ctx, OnControlPicked onPick, Runnable onClose) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setClickable(true);

        // Top Bar: <   点击下方按键 添加对应按键 到主屏
        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));

        TextView btnBack = makeBackButton(ctx, onClose);
        topBar.addView(btnBack, new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        SpannableString titleSp = new SpannableString("点击下方按键 添加对应按键 到主屏");
        titleSp.setSpan(new ForegroundColorSpan(C_BLUE), 7, 13, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(titleSp);
        tvTitle.setTextColor(C_TEXT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topBar.addView(tvTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)));

        // Tabs: 主键盘 | 鼠标按键与轮盘 | 功能键
        LinearLayout tabRow = new LinearLayout(ctx);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setBackgroundColor(C_SURFACE);
        tabRow.setPadding(dp(ctx, 18), dp(ctx, 4), dp(ctx, 18), 0);

        final FrameLayout contentHost = new FrameLayout(ctx);
        final String[] tabTitles = { "主键盘", "鼠标按键与轮盘", "功能键" };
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

        Runnable selectTab0 = () -> selectUnderlineTab(0, tabLabels, tabLines, pages);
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
        selectTab0.run();

        root.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    // ==================== 2. COMBO KEY BUILDER (Screenshot 6) ====================

    public static View buildComboKeyBuilder(Context ctx, OnComboPicked onSave, Runnable onClose) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setClickable(true);

        final List<String> comboTokens = new ArrayList<>();
        final List<String> comboLabels = new ArrayList<>();

        // Top Bar: <   点击下方按键 添加2~4个对应按键 添加组合键   [清空] [保存]
        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 12), dp(ctx, 5));

        topBar.addView(makeBackButton(ctx, onClose),
                new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        SpannableString titleSp = new SpannableString("点击下方按键 添加2~4个对应按键 添加组合键");
        titleSp.setSpan(new ForegroundColorSpan(C_BLUE), 7, 17, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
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
        TextView btnSave = makePillAction(ctx, "保存", 0xFF2B2F3A, C_SUB);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svLp.leftMargin = dp(ctx, 8);
        rightBtns.addView(btnClear);
        rightBtns.addView(btnSave, svLp);
        topBar.addView(rightBtns, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)));

        // Combo Slot Preview Strip: [请添加] + [请添加] (up to 4)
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
                    plus.setTextColor(C_SUB);
                    plus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
                    plus.setTypeface(null, Typeface.BOLD);
                    plus.setPadding(dp(ctx, 10), 0, dp(ctx, 10), 0);
                    slotRow.addView(plus);
                }
                final int slotIdx = i;
                boolean filled = i < comboTokens.size();
                TextView box = new TextView(ctx);
                box.setText(filled ? comboLabels.get(i) : "请添加");
                box.setTextColor(filled ? Color.WHITE : C_SUB);
                box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                box.setTypeface(null, Typeface.BOLD);
                box.setGravity(Gravity.CENTER);
                GradientDrawable gd = new GradientDrawable();
                gd.setCornerRadius(dp(ctx, 8));
                if (filled) {
                    gd.setColor(C_BLUE);
                    gd.setStroke(dp(ctx, 1), 0xFF93C5FD);
                } else {
                    gd.setColor(0xFF282D38);
                    gd.setStroke(dp(ctx, 1.2f), i == comboTokens.size() ? C_BLUE : C_KEY_STR, dp(ctx, 4), dp(ctx, 3));
                }
                box.setBackground(gd);
                if (filled) {
                    box.setOnClickListener(v -> {
                        comboTokens.remove(slotIdx);
                        comboLabels.remove(slotIdx);
                        refreshSlots[0].run();
                    });
                }
                slotRow.addView(box, new LinearLayout.LayoutParams(dp(ctx, 76), dp(ctx, 40)));
            }
            boolean canSave = comboTokens.size() >= 2;
            btnSave.setBackground(rounded(ctx, canSave ? C_BLUE : 0xFF2B2F3A, 8, canSave ? 0xFF60A5FA : C_KEY_STR));
            btnSave.setTextColor(canSave ? Color.WHITE : C_SUB);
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

        // Tabs: 主键盘 | 鼠标按键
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

    // ==================== 3. 3D CAMERA CONTROL SETTINGS (Screenshots 3 & 4) ====================

    public static View buildCam3dSettings(Context ctx, final Cam3dConfig cfg, final OnCam3dChanged onChanged, Runnable onClose) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xF51A1D24);
        root.setClickable(true);

        // Top Bar: <   视角控制
        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
        topBar.addView(makeBackButton(ctx, onClose),
                new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText("视角控制");
        tvTitle.setTextColor(C_TEXT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topBar.addView(tvTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 46)));

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 36), dp(ctx, 14), dp(ctx, 36), dp(ctx, 26));

        // Card 1: 开启3D视角控制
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

        // Section: 基础设置
        body.addView(makeSectionLabel(ctx, "基础设置"));
        LinearLayout cardBasic = makeDarkCard(ctx);

        // 4-Segment Trigger Mode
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

        // 控制区域: 全屏 | 右半屏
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

        // X轴灵敏度 & Y轴灵敏度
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

        // Section: 按键隐藏
        body.addView(makeSectionLabel(ctx, "按键隐藏"));
        body.addView(buildToggleDescCard(ctx,
                "⊕  自动隐藏虚拟按键",
                "游戏解锁鼠标时，自动隐藏虚拟按键，恢复触控/指针操作模式。",
                cfg.autoHideKeys, checked -> {
                    cfg.autoHideKeys = checked;
                    onChanged.onChanged(cfg);
                }));

        // Section: 其他设置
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

    // ==================== VISUAL FULL PC KEYBOARD GRID ====================

    private static View buildFullPcKeyboard(Context ctx, final OnTokenTap onTap) {
        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 10));

        // Left: 6-Row Main QWERTY Keyboard (weight 3.4)
        LinearLayout leftBlock = new LinearLayout(ctx);
        leftBlock.setOrientation(LinearLayout.VERTICAL);

        String[][][] mainRows = {
                // Row 0: Esc + F1..F12 (with subtle gaps)
                {{"Esc","ESC","1.0"}, {"","","0.5"}, {"F1","F1","1.0"}, {"F2","F2","1.0"}, {"F3","F3","1.0"}, {"F4","F4","1.0"},
                 {"","","0.4"}, {"F5","F5","1.0"}, {"F6","F6","1.0"}, {"F7","F7","1.0"}, {"F8","F8","1.0"},
                 {"","","0.4"}, {"F9","F9","1.0"}, {"F10","F10","1.0"}, {"F11","F11","1.0"}, {"F12","F12","1.0"}},
                // Row 1: ` 1..0 - = Backspace
                {{"`","`","1.0"}, {"1","1","1.0"}, {"2","2","1.0"}, {"3","3","1.0"}, {"4","4","1.0"}, {"5","5","1.0"},
                 {"6","6","1.0"}, {"7","7","1.0"}, {"8","8","1.0"}, {"9","9","1.0"}, {"0","0","1.0"}, {"-","-","1.0"}, {"=","=","1.0"}, {"⌫","BACKSPACE","1.9"}},
                // Row 2: Tab Q..P [ ] \
                {{"Tab","TAB","1.45"}, {"Q","Q","1.0"}, {"W","W","1.0"}, {"E","E","1.0"}, {"R","R","1.0"}, {"T","T","1.0"},
                 {"Y","Y","1.0"}, {"U","U","1.0"}, {"I","I","1.0"}, {"O","O","1.0"}, {"P","P","1.0"}, {"[","[","1.0"}, {"]","]","1.0"}, {"\\","\\","1.45"}},
                // Row 3: Caps A..L ; ' Enter
                {{"Caps","CAPS","1.75"}, {"A","A","1.0"}, {"S","S","1.0"}, {"D","D","1.0"}, {"F","F","1.0"}, {"G","G","1.0"},
                 {"H","H","1.0"}, {"J","J","1.0"}, {"K","K","1.0"}, {"L","L","1.0"}, {";",";","1.0"}, {"'","'","1.0"}, {"Enter","ENTER","2.15"}},
                // Row 4: Shift Z../ Shift
                {{"Shift","SHIFT","2.25"}, {"Z","Z","1.0"}, {"X","X","1.0"}, {"C","C","1.0"}, {"V","V","1.0"}, {"B","B","1.0"},
                 {"N","N","1.0"}, {"M","M","1.0"}, {",",",","1.0"}, {".",".","1.0"}, {"/","/","1.0"}, {"Shift","RSHIFT","2.65"}},
                // Row 5: Ctrl Win Alt Space Alt Win Menu Ctrl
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

        // Right: [控制键 | 数字键] Toggle + Control/Arrow Cluster OR Numpad (weight 1.0)
        LinearLayout rightBlock = new LinearLayout(ctx);
        rightBlock.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f);
        rLp.leftMargin = dp(ctx, 8);

        LinearLayout modeSeg = new LinearLayout(ctx);
        modeSeg.setOrientation(LinearLayout.HORIZONTAL);
        modeSeg.setBackground(rounded(ctx, C_SURFACE, 8, C_KEY_STR));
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
        body.setPadding(dp(ctx, 20), dp(ctx, 14), dp(ctx, 20), dp(ctx, 16));

        body.addView(makeSectionLabel(ctx, "鼠标按键"));
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        String[][] mouseSpecs = {
                {"左键", "MOUSE_L"}, {"右键", "MOUSE_R"}, {"中键", "MOUSE_M"},
                {"侧键 X1", "MOUSE_X1"}, {"侧键 X2", "MOUSE_X2"},
                {"滚轮↑", "WHEEL_UP"}, {"滚轮↓", "WHEEL_DOWN"}
        };
        for (String[] m : mouseSpecs) {
            TextView tile = makeTileCard(ctx, m[0], v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_MOUSE, m[0], m[1], 0.5f, 0.5f, 58, 58, 0xCC0D9488, true, false, true, false, 1.0f)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 56), 1f);
            lp.setMargins(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
            row1.addView(tile, lp);
        }
        body.addView(row1);

        if (includeWheels) {
            body.addView(makeSectionLabel(ctx, "方向轮盘与视角区"));
            LinearLayout row2 = new LinearLayout(ctx);
            row2.setOrientation(LinearLayout.HORIZONTAL);

            TextView tWasd = makeTileCard(ctx, "🕹 WASD 移动轮盘", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_WASD, "WASD", "WASD", 0.16f, 0.68f, 144, 144, 0x990D1824, true, false, false, true, 1f)));
            TextView tLook = makeTileCard(ctx, "🎥 视角滑动区", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_LOOK_PAD, "视角滑动区", "CAMERA_MOUSE", 0.70f, 0.48f, 230, 160, 0x1814B8A6, false, false, 1.0f)));
            TextView tStickL = makeTileCard(ctx, "🎮 手柄左摇杆", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_JOYSTICK_L, "L", "STICK_L", 0.16f, 0.68f, 134, 134, 0x990D1824, true, false, 1f)));
            TextView tStickR = makeTileCard(ctx, "🎮 手柄右摇杆", v -> onPick.onPicked(new ControlItem(
                    VirtualButtonConfig.TYPE_JOYSTICK_R, "R", "STICK_R", 0.72f, 0.68f, 120, 120, 0x990D1824, true, false, 1f)));

            for (TextView t : new TextView[]{tWasd, tLook, tStickL, tStickR}) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 64), 1f);
                lp.setMargins(dp(ctx, 5), dp(ctx, 4), dp(ctx, 5), dp(ctx, 4));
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
                {"左键", "MOUSE_L"}, {"右键", "MOUSE_R"}, {"中键", "MOUSE_M"},
                {"侧键1", "MOUSE_X1"}, {"侧键2", "MOUSE_X2"}, {"滚↑", "WHEEL_UP"}, {"滚↓", "WHEEL_DOWN"}
        };
        for (String[] m : mouseSpecs) {
            TextView tile = makeTileCard(ctx, m[0], v -> onTap.onTap(m[0], m[1]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 64), 1f);
            lp.setMargins(dp(ctx, 5), dp(ctx, 4), dp(ctx, 5), dp(ctx, 4));
            body.addView(tile, lp);
        }
        return body;
    }

    private static View buildFunctionKeysTab(Context ctx, OnControlPicked onPick) {
        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 20), dp(ctx, 12), dp(ctx, 20), dp(ctx, 16));

        body.addView(makeSectionLabel(ctx, "快捷功能与宏模板"));
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        TextView tSprint = makeTileCard(ctx, "⚡ 疾跑锁定(Shift)", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_KEY, "疾跑", "SHIFT", 0.5f, 0.5f, 58, 42, 0xCC0F2942, false, true, 1f)));
        TextView tAltTab = makeTileCard(ctx, "⇄ 切换窗口", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_COMBO, "Alt+Tab", "ALT,TAB", 0.5f, 0.5f, 66, 40, 0xCC0F766E, false, false, 1f)));
        TextView tTask = makeTileCard(ctx, "⚙ 任务管理器", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_COMBO, "任务管理", "CTRL,SHIFT,ESC", 0.5f, 0.5f, 72, 40, 0xCC991B1B, false, false, 1f)));
        TextView tQuickScope = makeTileCard(ctx, "🎯 瞬镜连招宏", v -> onPick.onPicked(new ControlItem(
                VirtualButtonConfig.TYPE_MACRO, "⚡瞬镜", "MOUSE_R,WAIT:60,MOUSE_L", 0.5f, 0.5f, 68, 40, 0xCC6D28D9, false, false, 1f)));
        for (TextView t : new TextView[]{tSprint, tAltTab, tTask, tQuickScope}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 56), 1f);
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
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 50), 1f);
            lp.setMargins(dp(ctx, 3), dp(ctx, 4), dp(ctx, 3), dp(ctx, 4));
            row2.addView(t, lp);
        }
        body.addView(row2);

        sv.addView(body);
        return sv;
    }

    // ==================== SHARED UI HELPERS ====================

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
        sb.setMax(33); // 0.2 .. 3.5 step 0.1
        sb.setProgress(Math.max(0, Math.min(33, Math.round((initVal - 0.2f) * 10f))));
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView valTv = new TextView(ctx);
        valTv.setText(String.format(Locale.US, "%.1fx", initVal));
        valTv.setTextColor(0xFF93C5FD);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        valTv.setTypeface(null, Typeface.BOLD);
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
        card.setBackground(rounded(ctx, C_CARD, 12, C_DIV));
        card.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        return card;
    }

    private static TextView makeSectionLabel(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(C_SUB);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setPadding(dp(ctx, 2), dp(ctx, 14), dp(ctx, 2), dp(ctx, 6));
        return tv;
    }

    private static View makeDivider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(C_DIV);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(ctx, 8);
        lp.bottomMargin = dp(ctx, 8);
        v.setLayoutParams(lp);
        return v;
    }

    private static TextView makeKeyCap(Context ctx, String text, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(C_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, text.length() > 4 ? 10.5f : 11.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(rounded(ctx, C_KEY, 6, C_KEY_STR));
        tv.setSingleLine(true);
        tv.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, ctx, false);
            onClick.run();
        });
        return tv;
    }

    private static TextView makeTileCard(Context ctx, String text, View.OnClickListener l) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(C_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(rounded(ctx, C_KEY, 10, C_KEY_STR));
        tv.setPadding(dp(ctx, 6), dp(ctx, 6), dp(ctx, 6), dp(ctx, 6));
        tv.setOnClickListener(v -> {
            DisplayScaleHelper.vibrateTick(v, ctx, false);
            l.onClick(v);
        });
        return tv;
    }

    private static TextView makeBackButton(Context ctx, Runnable onClose) {
        TextView b = new TextView(ctx);
        b.setText("‹");
        b.setTextColor(C_TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(v -> onClose.run());
        return b;
    }

    private static TextView makePillAction(Context ctx, String text, int bg, int fg) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(rounded(ctx, bg, 8, C_KEY_STR));
        tv.setPadding(dp(ctx, 14), dp(ctx, 6), dp(ctx, 14), dp(ctx, 6));
        return tv;
    }

    private static void selectUnderlineTab(int activeIdx, TextView[] labels, View[] lines, View[] pages) {
        for (int i = 0; i < labels.length; i++) {
            boolean act = (i == activeIdx);
            labels[i].setTextColor(act ? C_BLUE : C_SUB);
            lines[i].setVisibility(act ? View.VISIBLE : View.INVISIBLE);
            pages[i].setVisibility(act ? View.VISIBLE : View.GONE);
        }
    }

    private static void highlightSegment(Context ctx, TextView[] btns, int activeIdx) {
        for (int i = 0; i < btns.length; i++) {
            boolean act = (i == activeIdx);
            btns[i].setBackground(act ? rounded(ctx, C_BLUE, 7, 0x00000000) : null);
            btns[i].setTextColor(act ? Color.WHITE : C_SUB);
        }
    }

    private static GradientDrawable rounded(Context ctx, int fill, int radiusDp, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (stroke != 0) gd.setStroke(Math.max(1, dp(ctx, 0.8f)), stroke);
        return gd;
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
