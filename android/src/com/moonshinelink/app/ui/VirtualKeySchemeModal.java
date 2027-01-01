package com.moonshinelink.app.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.moonshinelink.app.ui.VirtualButtonConfig.KeymapScheme;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Obsidian Kinetic Virtual Key Scheme Manager Modal:
 * - Searchable [我的方案 | 官方方案库]
 * - Category filter chips (全部 / 动作RPG / FPS射击 / MMO网游 / 办公与手柄)
 * - Create blank scheme, duplicate, rename, delete
 * - Export & Import Share Codes (NLK1:...) via clipboard or manual paste
 */
public final class VirtualKeySchemeModal {
    private static final int C_BG          = 0xF70A0C11;
    private static final int C_TOPBAR      = 0xFF0E121B;
    private static final int C_SURFACE     = 0xFF121621;
    private static final int C_CARD        = 0xFF161B28;
    private static final int C_CARD_ON     = 0xFF1E2231;
    private static final int C_STROKE      = 0x36E8C684;
    private static final int C_GOLD        = NovaTheme.CHAMPAGNE_GOLD;
    private static final int C_GOLD_BRIGHT = NovaTheme.CHAMPAGNE_GOLD_BRIGHT;
    private static final int C_ON_GOLD     = 0xFF0B0E15;
    private static final int C_CYAN        = NovaTheme.KINETIC_CYAN;
    private static final int C_PURPLE      = NovaTheme.VIOLET;
    private static final int C_DANGER      = NovaTheme.DANGER_DARK;
    private static final int C_TEXT        = 0xFFF4F5F8;
    private static final int C_SUB         = 0xFF8E96A4;

    public interface OnSchemeSelected {
        void onApply(KeymapScheme scheme);
        void onEdit(KeymapScheme scheme);
    }

    private VirtualKeySchemeModal() {}

    public static View buildSchemeManager(
            final Context ctx,
            final String activeSchemeId,
            final OnSchemeSelected callback,
            final Runnable onClose) {

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setClickable(true);

        // ── Top Bar ──
        FrameLayout topBar = new FrameLayout(ctx);
        topBar.setBackgroundColor(C_TOPBAR);
        topBar.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));

        TextView btnBack = new TextView(ctx);
        btnBack.setText("‹");
        btnBack.setTextColor(C_GOLD_BRIGHT);
        btnBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f);
        btnBack.setGravity(Gravity.CENTER);
        NovaTheme.attachSpring(btnBack, 0.90f);
        btnBack.setOnClickListener(v -> onClose.run());
        topBar.addView(btnBack, new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText("按键方案库");
        tvTitle.setTextColor(C_GOLD_BRIGHT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topBar.addView(tvTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout topRight = new LinearLayout(ctx);
        topRight.setOrientation(LinearLayout.HORIZONTAL);
        topRight.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnImport = makePill(ctx, "📥 导入分享码", C_SURFACE, C_CYAN, 0x553FE3C5);
        TextView btnCreate = makeGoldPill(ctx, "+ 新建空白");
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crLp.leftMargin = dp(ctx, 8);
        topRight.addView(btnImport);
        topRight.addView(btnCreate, crLp);
        topBar.addView(topRight, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));

        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 46)));

        // ── Tabs + Search Bar Row ──
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(C_SURFACE);
        bar.setPadding(dp(ctx, 16), dp(ctx, 8), dp(ctx, 16), dp(ctx, 8));

        LinearLayout tabSeg = new LinearLayout(ctx);
        tabSeg.setOrientation(LinearLayout.HORIZONTAL);
        tabSeg.setBackground(rounded(ctx, C_BG, 11, C_STROKE));
        tabSeg.setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));

        final TextView tabMine = makeSegTab(ctx, "我的方案");
        final TextView tabOfficial = makeSegTab(ctx, "官方方案库");
        tabSeg.addView(tabMine);
        tabSeg.addView(tabOfficial);
        bar.addView(tabSeg);

        EditText etSearch = new EditText(ctx);
        etSearch.setHint("🔍 搜索游戏或方案名称...");
        etSearch.setHintTextColor(C_SUB);
        etSearch.setTextColor(C_TEXT);
        etSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        etSearch.setSingleLine(true);
        etSearch.setBackground(NovaTheme.makeInputBox(ctx, true, 11));
        etSearch.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, dp(ctx, 34), 1f);
        sLp.leftMargin = dp(ctx, 14);
        bar.addView(etSearch, sLp);

        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ── Category Filter Chips (Official Tab) ──
        final HorizontalScrollView chipScroll = new HorizontalScrollView(ctx);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setBackgroundColor(C_SURFACE);
        chipScroll.setPadding(dp(ctx, 16), 0, dp(ctx, 16), dp(ctx, 8));
        LinearLayout chipRow = new LinearLayout(ctx);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] categories = { "全部", "动作RPG", "FPS射击", "MMO网游", "办公与手柄" };
        final TextView[] chipViews = new TextView[categories.length];
        final String[] selectedCategory = { "全部" };
        final int[] activeTab = { 0 }; // 0=Mine, 1=Official
        final String[] searchQuery = { "" };

        // ── Scrollable Card List ──
        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        final LinearLayout listContainer = new LinearLayout(ctx);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(dp(ctx, 18), dp(ctx, 12), dp(ctx, 18), dp(ctx, 24));
        scroll.addView(listContainer);

        final Runnable[] refreshList = new Runnable[1];

        for (int i = 0; i < categories.length; i++) {
            final int idx = i;
            TextView ch = new TextView(ctx);
            ch.setText(categories[i]);
            ch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            ch.setTypeface(null, Typeface.BOLD);
            ch.setPadding(dp(ctx, 13), dp(ctx, 5.5f), dp(ctx, 13), dp(ctx, 5.5f));
            NovaTheme.attachSpring(ch, 0.94f);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.rightMargin = dp(ctx, 8);
            chipViews[i] = ch;
            ch.setOnClickListener(v -> {
                selectedCategory[0] = categories[idx];
                styleChips(ctx, chipViews, idx);
                refreshList[0].run();
            });
            chipRow.addView(ch, clp);
        }
        styleChips(ctx, chipViews, 0);
        chipScroll.addView(chipRow);
        chipScroll.setVisibility(View.GONE);
        root.addView(chipScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        refreshList[0] = () -> {
            listContainer.removeAllViews();
            List<KeymapScheme> source = activeTab[0] == 0
                    ? VirtualButtonConfig.loadUserSchemes(ctx)
                    : VirtualButtonConfig.buildOfficialSchemes();

            String q = searchQuery[0].trim().toLowerCase(Locale.ROOT);
            List<KeymapScheme> filtered = new ArrayList<>();
            for (KeymapScheme s : source) {
                if (activeTab[0] == 1 && !"全部".equals(selectedCategory[0]) && !selectedCategory[0].equals(s.category)) {
                    continue;
                }
                if (!q.isEmpty()) {
                    String hay = (s.name + " " + s.category + " " + s.subtitle).toLowerCase(Locale.ROOT);
                    if (!hay.contains(q)) continue;
                }
                filtered.add(s);
            }

            if (filtered.isEmpty()) {
                TextView empty = new TextView(ctx);
                empty.setText(activeTab[0] == 0 ? "暂无匹配的自定义方案，点击右上角「+ 新建空白」或从官方库复制" : "未找到匹配的官方游戏方案");
                empty.setTextColor(C_SUB);
                empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(ctx, 16), dp(ctx, 48), dp(ctx, 16), dp(ctx, 48));
                listContainer.addView(empty);
                return;
            }

            // 2-column responsive grid on landscape
            LinearLayout currentRow = null;
            for (int i = 0; i < filtered.size(); i++) {
                if (i % 2 == 0) {
                    currentRow = new LinearLayout(ctx);
                    currentRow.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = dp(ctx, 10);
                    listContainer.addView(currentRow, rlp);
                }
                View card = buildSchemeCard(ctx, filtered.get(i), activeSchemeId, activeTab[0] == 0, callback, refreshList[0]);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i % 2 == 0) clp.rightMargin = dp(ctx, 5); else clp.leftMargin = dp(ctx, 5);
                currentRow.addView(card, clp);
            }
            if (filtered.size() % 2 == 1 && currentRow != null) {
                LinearLayout.LayoutParams spacerLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                spacerLp.leftMargin = dp(ctx, 5);
                currentRow.addView(new View(ctx), spacerLp);
            }
        };

        // Tab switch logic
        Runnable syncTabs = () -> {
            styleSeg(ctx, tabMine, activeTab[0] == 0);
            styleSeg(ctx, tabOfficial, activeTab[0] == 1);
            chipScroll.setVisibility(activeTab[0] == 1 ? View.VISIBLE : View.GONE);
            refreshList[0].run();
        };
        tabMine.setOnClickListener(v -> { activeTab[0] = 0; syncTabs.run(); });
        tabOfficial.setOnClickListener(v -> { activeTab[0] = 1; syncTabs.run(); });

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery[0] = s != null ? s.toString() : "";
                refreshList[0].run();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        // Create blank scheme
        btnCreate.setOnClickListener(v -> {
            EditText input = new EditText(ctx);
            input.setHint("例如：我的原神深渊方案");
            input.setSingleLine(true);
            LiquidGlassDialog.styleGlassInput(ctx, true, input);
            LiquidGlassDialog.showCustom(ctx, true, "新建空白按键方案", null, input, "创建并编辑", "取消", false, () -> {
                String name = input.getText().toString().trim();
                if (name.isEmpty()) name = "自定义方案 " + (VirtualButtonConfig.loadUserSchemes(ctx).size() + 1);
                KeymapScheme blank = new KeymapScheme(
                        "usr_" + java.util.UUID.randomUUID().toString().substring(0, 8),
                        name, "自定义", "空白自定义键位方案", false);
                VirtualButtonConfig.upsertUserScheme(ctx, blank);
                callback.onEdit(blank);
            });
        });

        // Import Share Code (NLK1:...)
        btnImport.setOnClickListener(v -> {
            EditText input = new EditText(ctx);
            input.setHint("粘贴分享码 (以 NLK1: 开头)");
            input.setMaxLines(4);
            LiquidGlassDialog.styleGlassInput(ctx, true, input);
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(ctx);
                    if (clip != null && clip.toString().trim().startsWith("NLK1:")) {
                        input.setText(clip.toString().trim());
                    }
                }
            } catch (Exception ignored) {}

            LiquidGlassDialog.showCustom(ctx, true, "导入按键方案分享码", null, input, "导入并应用", "取消", false, () -> {
                try {
                    KeymapScheme imported = VirtualButtonConfig.importShareCode(input.getText().toString());
                    VirtualButtonConfig.upsertUserScheme(ctx, imported);
                    Toast.makeText(ctx, "已导入方案：" + imported.name, Toast.LENGTH_SHORT).show();
                    callback.onApply(imported);
                } catch (Exception ex) {
                    Toast.makeText(ctx, "导入失败：" + ex.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        });

        syncTabs.run();
        return root;
    }

    private static View buildSchemeCard(
            final Context ctx,
            final KeymapScheme scheme,
            final String activeSchemeId,
            final boolean isMine,
            final OnSchemeSelected callback,
            final Runnable onListChanged) {

        boolean isActive = scheme.id != null && scheme.id.equals(activeSchemeId);
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(ctx, isActive ? C_CARD_ON : C_CARD, 14, isActive ? C_GOLD : C_STROKE));
        card.setPadding(dp(ctx, 13), dp(ctx, 11), dp(ctx, 13), dp(ctx, 11));

        // Header Row: Name + Badges
        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvName = new TextView(ctx);
        tvName.setText(scheme.name);
        tvName.setTextColor(isActive ? C_GOLD_BRIGHT : C_TEXT);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvName.setTypeface(null, Typeface.BOLD);
        hdr.addView(tvName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (isActive) {
            hdr.addView(makeBadge(ctx, "使用中", C_GOLD, C_ON_GOLD));
        } else if (scheme.official) {
            hdr.addView(makeBadge(ctx, "官方", 0x283FE3C5, C_CYAN));
        }
        if (scheme.cam3d != null && scheme.cam3d.enabled) {
            TextView b3d = makeBadge(ctx, "3D视角", 0x2EA58BF5, C_PURPLE);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.leftMargin = dp(ctx, 5);
            hdr.addView(b3d, bLp);
        }
        card.addView(hdr);

        // Subtitle + stats
        TextView tvSub = new TextView(ctx);
        int count = scheme.items != null ? scheme.items.size() : 0;
        tvSub.setText((scheme.subtitle != null && !scheme.subtitle.isEmpty() ? scheme.subtitle + " · " : "") + count + " 个按键");
        tvSub.setTextColor(C_SUB);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvSub.setPadding(0, dp(ctx, 4), 0, dp(ctx, 9));
        card.addView(tvSub);

        // Action Buttons Row
        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnApply = isActive
                ? makeSmallBtn(ctx, "已启用", 0x243FE3C5, C_CYAN)
                : makeGoldSmallBtn(ctx, "应用");
        btnApply.setOnClickListener(v -> {
            if (!isMine) {
                KeymapScheme clone = scheme.deepCopyWithNewId(scheme.name);
                VirtualButtonConfig.upsertUserScheme(ctx, clone);
                callback.onApply(clone);
            } else {
                callback.onApply(scheme);
            }
        });
        actions.addView(btnApply);

        TextView btnEdit = makeSmallBtn(ctx, "编辑", 0xFF1F2636, C_TEXT);
        btnEdit.setOnClickListener(v -> {
            if (!isMine) {
                KeymapScheme clone = scheme.deepCopyWithNewId(scheme.name + " (自定义)");
                VirtualButtonConfig.upsertUserScheme(ctx, clone);
                callback.onEdit(clone);
            } else {
                callback.onEdit(scheme);
            }
        });
        addWithMargin(actions, btnEdit, dp(ctx, 6));

        TextView btnShare = makeSmallBtn(ctx, "分享码", 0x20E8C684, C_GOLD_BRIGHT);
        btnShare.setOnClickListener(v -> {
            try {
                String code = VirtualButtonConfig.exportShareCode(scheme);
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("NovaLink Keymap", code));
                }
                Toast.makeText(ctx, "分享码已复制到剪贴板，发送给好友即可导入！", Toast.LENGTH_SHORT).show();
            } catch (Exception ex) {
                Toast.makeText(ctx, "生成分享码失败", Toast.LENGTH_SHORT).show();
            }
        });
        addWithMargin(actions, btnShare, dp(ctx, 6));

        TextView btnCopy = makeSmallBtn(ctx, "复制", 0xFF1C2230, C_SUB);
        btnCopy.setOnClickListener(v -> {
            KeymapScheme copy = scheme.deepCopyWithNewId(scheme.name + " 副本");
            VirtualButtonConfig.upsertUserScheme(ctx, copy);
            Toast.makeText(ctx, "已复制到「我的方案」：" + copy.name, Toast.LENGTH_SHORT).show();
            onListChanged.run();
        });
        addWithMargin(actions, btnCopy, dp(ctx, 6));

        if (isMine) {
            TextView btnRename = makeSmallBtn(ctx, "改名", 0xFF1C2230, C_SUB);
            btnRename.setOnClickListener(v -> {
                EditText et = new EditText(ctx);
                et.setText(scheme.name);
                et.setSingleLine(true);
                LiquidGlassDialog.styleGlassInput(ctx, true, et);
                LiquidGlassDialog.showCustom(ctx, true, "重命名方案", null, et, "确定", "取消", false, () -> {
                    String nn = et.getText().toString().trim();
                    if (!nn.isEmpty()) {
                        scheme.name = nn;
                        VirtualButtonConfig.upsertUserScheme(ctx, scheme);
                        onListChanged.run();
                    }
                });
            });
            addWithMargin(actions, btnRename, dp(ctx, 6));

            TextView btnDel = makeSmallBtn(ctx, "删除", 0x36FF453A, C_DANGER);
            btnDel.setOnClickListener(v -> LiquidGlassDialog.showConfirm(
                    ctx, true, "删除方案「" + scheme.name + "」？", null, "删除", "取消", true, () -> {
                        VirtualButtonConfig.deleteUserScheme(ctx, scheme.id);
                        onListChanged.run();
                    }));
            addWithMargin(actions, btnDel, dp(ctx, 6));
        }

        card.addView(actions);
        return card;
    }

    private static void addWithMargin(LinearLayout row, View child, int leftPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = leftPx;
        row.addView(child, lp);
    }

    private static TextView makeBadge(Context ctx, String text, int bgColor, int fgColor) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextColor(fgColor);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(ctx, 7), dp(ctx, 2.5f), dp(ctx, 7), dp(ctx, 2.5f));
        b.setBackground(rounded(ctx, bgColor, 7, 0));
        return b;
    }

    private static TextView makeSmallBtn(Context ctx, String text, int bg, int fg) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(ctx, 10), dp(ctx, 5.5f), dp(ctx, 10), dp(ctx, 5.5f));
        b.setBackground(rounded(ctx, bg, 8, 0));
        NovaTheme.attachSpring(b, 0.94f);
        return b;
    }

    private static TextView makeGoldSmallBtn(Context ctx, String text) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextColor(C_ON_GOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(ctx, 11), dp(ctx, 5.5f), dp(ctx, 11), dp(ctx, 5.5f));
        b.setBackground(NovaTheme.makePrimaryGoldButton(ctx, true, 8));
        NovaTheme.attachSpring(b, 0.94f);
        return b;
    }

    private static TextView makePill(Context ctx, String text, int bg, int fg, int stroke) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(ctx, 12), dp(ctx, 5.5f), dp(ctx, 12), dp(ctx, 5.5f));
        b.setBackground(rounded(ctx, bg, 10, stroke));
        NovaTheme.attachSpring(b, 0.94f);
        return b;
    }

    private static TextView makeGoldPill(Context ctx, String text) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextColor(C_ON_GOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(ctx, 13), dp(ctx, 5.5f), dp(ctx, 13), dp(ctx, 5.5f));
        b.setBackground(NovaTheme.makePrimaryGoldButton(ctx, true, 10));
        NovaTheme.attachSpring(b, 0.94f);
        return b;
    }

    private static TextView makeSegTab(Context ctx, String text) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        t.setTypeface(null, Typeface.BOLD);
        t.setPadding(dp(ctx, 16), dp(ctx, 6), dp(ctx, 16), dp(ctx, 6));
        NovaTheme.attachSpring(t, 0.95f);
        return t;
    }

    private static void styleSeg(Context ctx, TextView t, boolean active) {
        t.setTextColor(active ? C_ON_GOLD : C_SUB);
        t.setBackground(active ? NovaTheme.makePrimaryGoldButton(ctx, true, 9) : null);
    }

    private static void styleChips(Context ctx, TextView[] chips, int activeIdx) {
        for (int i = 0; i < chips.length; i++) {
            boolean on = i == activeIdx;
            chips[i].setTextColor(on ? C_ON_GOLD : C_SUB);
            chips[i].setBackground(on
                    ? NovaTheme.makePrimaryGoldButton(ctx, true, 14)
                    : rounded(ctx, C_CARD, 14, C_STROKE));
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
