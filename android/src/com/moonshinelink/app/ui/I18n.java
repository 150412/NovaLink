package com.moonshinelink.app.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Full-coverage runtime multi-language engine for NovaLink Android.
 * Supports: auto (Follow System), zh-CN (简体中文), en (English), zh-TW (繁體中文), ja (日本語).
 * Works cleanly across MainActivity, StreamActivity, QrScanActivity, dialogs, and Toasts with zero restart.
 */
public final class I18n {
    public static final String PREFS = "moonshine_mobile_prefs";
    public static final String KEY_LANGUAGE = "app_language";

    public static final String LANG_AUTO = "auto";
    public static final String LANG_ZH_CN = "zh-CN";
    public static final String LANG_EN = "en";
    public static final String LANG_ZH_TW = "zh-TW";
    public static final String LANG_JA = "ja";

    private static volatile String currentSetting = LANG_AUTO;
    private static volatile String activeLang = resolveSystemLang();

    private I18n() {}

    public static String resolveSystemLang() {
        try {
            Locale loc = Locale.getDefault();
            String lang = loc.getLanguage();
            String country = loc.getCountry();
            String script = loc.getScript();
            if ("zh".equalsIgnoreCase(lang)) {
                if ("TW".equalsIgnoreCase(country) || "HK".equalsIgnoreCase(country)
                        || "MO".equalsIgnoreCase(country) || "Hant".equalsIgnoreCase(script)) {
                    return LANG_ZH_TW;
                }
                return LANG_ZH_CN;
            }
            if ("ja".equalsIgnoreCase(lang)) return LANG_JA;
            return LANG_EN;
        } catch (Throwable ignored) {
            return LANG_EN;
        }
    }

    public static void init(Context ctx) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String saved = sp.getString(KEY_LANGUAGE, LANG_AUTO);
        applySetting(saved);
    }

    public static void setLanguage(Context ctx, String code) {
        String norm = normalize(code);
        if (ctx != null) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LANGUAGE, norm).apply();
        }
        applySetting(norm);
    }

    private static String normalize(String code) {
        if (LANG_ZH_CN.equals(code) || LANG_EN.equals(code) || LANG_ZH_TW.equals(code) || LANG_JA.equals(code)) {
            return code;
        }
        return LANG_AUTO;
    }

    private static void applySetting(String code) {
        currentSetting = normalize(code);
        activeLang = LANG_AUTO.equals(currentSetting) ? resolveSystemLang() : currentSetting;
    }

    public static String getCurrentSetting() {
        return currentSetting;
    }

    public static String getActiveLang() {
        return activeLang;
    }

    public static String getSettingDisplayLabel() {
        if (LANG_AUTO.equals(currentSetting)) return t("跟随系统");
        if (LANG_ZH_CN.equals(currentSetting)) return "简体中文";
        if (LANG_EN.equals(currentSetting)) return "English";
        if (LANG_ZH_TW.equals(currentSetting)) return "繁體中文";
        if (LANG_JA.equals(currentSetting)) return "日本語";
        return t("跟随系统");
    }

    public static String t(String zh) {
        if (zh == null || zh.isEmpty()) return "";
        if (LANG_ZH_CN.equals(activeLang)) return zh;

        String[] row = DICT.get(zh);
        if (row != null) return pick(row);

        String trimmed = zh.trim();
        if (!trimmed.isEmpty() && trimmed.length() != zh.length()) {
            String[] trimRow = DICT.get(trimmed);
            if (trimRow != null) return zh.replace(trimmed, pick(trimRow));
        }

        return translateDynamic(zh);
    }

    public static void localizeViewTree(View root) {
        if (root == null || LANG_ZH_CN.equals(activeLang)) return;
        if (root instanceof EditText) {
            EditText et = (EditText) root;
            CharSequence hint = et.getHint();
            if (hint != null && hint.length() > 0) {
                String hs = hint.toString();
                String th = t(hs);
                if (!hs.equals(th)) et.setHint(th);
            }
            return;
        }
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            CharSequence txt = tv.getText();
            if (txt != null && txt.length() > 0) {
                String s = txt.toString();
                String ts = t(s);
                if (!s.equals(ts)) tv.setText(ts);
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                localizeViewTree(vg.getChildAt(i));
            }
        }
    }

    private static String pick(String[] row) {
        if (LANG_EN.equals(activeLang)) return row[0];
        if (LANG_ZH_TW.equals(activeLang)) return row[1];
        if (LANG_JA.equals(activeLang)) return row[2];
        return row[0];
    }

    private static String translateDynamic(String s) {
        // Structured prefixes
        String[][] prefixes = {
                {"在线工作站 · ", "Online Workstations · ", "在線工作站 · ", "オンラインPC · "},
                {"离线设备 · ", "Offline Devices · ", "離線裝置 · ", "オフライン · "},
                {"已离线 · ", "Offline · ", "已離線 · ", "オフライン · "},
                {"目标电脑：", "Target PC: ", "目標電腦：", "対象PC: "},
                {"当前方案：", "Current Profile: ", "目前方案：", "現在の配置: "},
                {"光标移动速度：", "Cursor Speed: ", "游標移動速度：", "カーソル速度: "},
                {"视角滑动 / 指针灵敏度：", "Camera / Pointer Sensitivity: ", "視角滑動 / 指標靈敏度：", "視点 / ポインター感度: "},
                {"自定义串流码率：", "Custom Bitrate: ", "自訂串流碼率：", "カスタムビットレート: "},
                {"按键大小：", "Button Size: ", "按鍵大小：", "ボタンサイズ: "},
                {"远程终端 · ", "Remote Terminal · ", "遠端終端 · ", "リモート端末 · "},
                {"电脑 ", "PC ", "電腦 ", "PC "},
                {"远程电脑 ", "Remote PC ", "遠端電腦 ", "リモートPC "},
                {"正在连接：", "Connecting: ", "正在連線：", "接続中: "},
                {"连接到 ", "Connected to ", "連線到 ", "接続先: "},
                {"连接失败：", "Connection failed: ", "連線失敗：", "接続失敗: "},
                {"发送失败：", "Send failed: ", "發送失敗：", "送信失敗: "},
                {"下载失败：", "Download failed: ", "下載失敗：", "ダウンロード失敗: "},
                {"下载完成：", "Downloaded: ", "下載完成：", "ダウンロード完了: "},
                {"上传完成：", "Uploaded: ", "上傳完成：", "アップロード完了: "},
                {"已下载：", "Saved: ", "已下載：", "保存完了: "},
                {"正在上传 ", "Uploading ", "正在上傳 ", "アップロード中: "},
                {"正在下载 ", "Downloading ", "正在下載 ", "ダウンロード中: "},
                {"已发送 ", "Sent ", "已發送 ", "送信済み: "},
                {"唤醒失败：", "Wake failed: ", "喚醒失敗：", "起動失敗: "},
                {"启动失败：", "Launch failed: ", "啟動失敗：", "起動失敗: "},
                {"操作失败：", "Action failed: ", "操作失敗：", "操作失敗: "},
                {"移除失败：", "Remove failed: ", "移除失敗：", "削除失敗: "},
                {"设置封面失败：", "Cover failed: ", "設定封面失敗：", "カバー設定失敗: "},
                {"主显示器 (", "Primary Display (", "主顯示器 (", "メイン画面 ("},
                {"虚拟屏 1 (", "Virtual Display 1 (", "虛擬螢幕 1 (", "仮想ディスプレイ 1 ("},
                {"跟随手机屏幕 (", "Match Phone Screen (", "跟隨手機螢幕 (", "スマホ画面に一致 ("},
                {"UltraLink v7 · 适配 ", "UltraLink v7 · Display ", "UltraLink v7 · 適配 ", "UltraLink v7 · 対応 "},
                {"使用移动流量时，预估消耗：约 ", "Estimated mobile data: ~", "使用行動網路時，預估消耗：約 ", "モバイルデータ目安: 約 "},
                {"当前：", "Current: ", "目前：", "現在: "},
        };

        for (String[] p : prefixes) {
            if (s.startsWith(p[0])) {
                String rest = s.substring(p[0].length());
                String rep = pick(new String[]{p[1], p[2], p[3]});
                return rep + replaceInlineTokens(rest);
            }
        }
        return replaceInlineTokens(s);
    }

    private static String replaceInlineTokens(String s) {
        String r = s;
        String[][] tokens = {
                {"异地在线 · 锁屏中", "Remote Online · Locked", "異地在線 · 鎖屏中", "リモート稼働 · ロック中"},
                {"异地在线 · IPv6", "Remote Online · IPv6", "異地在線 · IPv6", "リモート稼働 · IPv6"},
                {"异地在线", "Remote Online", "異地在線", "リモート稼働"},
                {"局域网 · 锁屏中", "LAN · Locked", "區域網路 · 鎖屏中", "LAN · ロック中"},
                {"在线 · 局域网", "Online · LAN", "在線 · 區域網路", "オンライン · LAN"},
                {"在线 · 直连就绪", "Online · Ready", "在線 · 直連就緒", "オンライン · 接続可"},
                {"在线 · ", "Online · ", "在線 · ", "オンライン · "},
                {"局域网", "LAN", "區域網路", "LAN"},
                {"直连就绪", "Ready", "直連就緒", "接続可"},
                {"✅ 本机公网 IPv6 就绪", "✅ Public IPv6 Ready", "✅ 本機公網 IPv6 就緒", "✅ パブリックIPv6対応"},
                {"IPv4 STUN 打洞模式", "IPv4 STUN P2P Mode", "IPv4 STUN 打洞模式", "IPv4 STUN P2Pモード"},
                {" · 零VPN直连，无需系统VPN权限", " · Zero-VPN Direct, No VPN Permission", " · 零VPN直連，無需系統VPN權限", " · ゼロVPN直結・権限不要"},
                {"原画 · ", "Original · ", "原畫 · ", "原画 · "},
                {"高清 · ", "HD · ", "高清 · ", "高画質 · "},
                {"清晰 · ", "Balanced · ", "清晰 · ", "標準 · "},
                {"流畅 · ", "Smooth · ", "流暢 · ", "省通信 · "},
                {"帧", "fps", "幀", "fps"},
                {"已开启", "On", "已開啟", "オン"},
                {"已关闭", "Off", "已關閉", "オフ"},
                {"显示中", "Visible", "顯示中", "表示中"},
                {"已隐藏", "Hidden", "已隱藏", "非表示"},
                {" MB/分钟", " MB/min", " MB/分鐘", " MB/分"},
                {" · 适配 ", " · Display ", " · 適配 ", " · 対応 "},
        };
        for (String[] tk : tokens) {
            if (r.contains(tk[0])) {
                r = r.replace(tk[0], pick(new String[]{tk[1], tk[2], tk[3]}));
            }
        }
        return r;
    }

    private static final Map<String, String[]> DICT = new HashMap<>(420);

    private static void put(String zh, String en, String tw, String ja) {
        DICT.put(zh, new String[]{en, tw, ja});
    }

    static {
        // Language Selector & Navigation
        put("界面语言", "Language", "介面語言", "表示言語");
        put("选择界面语言", "Choose Language", "選擇介面語言", "表示言語を選択");
        put("跟随系统", "Follow System", "跟隨系統", "システムに従う");
        put("设备", "Devices", "裝置", "デバイス");
        put("直连", "Direct", "直連", "直結");
        put("文件", "Files", "檔案", "ファイル");
        put("设置", "Settings", "設定", "設定");

        // Tab 0: NovaLink Workspace / Devices
        put("星驰工作台", "NovaLink", "NovaLink 工作台", "NovaLink ワークスペース");
        put("可控设备", "Devices", "可控裝置", "デバイス");
        put("在线工作站 · 0", "Online Workstations · 0", "在線工作站 · 0", "オンラインPC · 0");
        put("离线设备 · 0", "Offline Devices · 0", "離線裝置 · 0", "オフライン · 0");
        put("详情 ⋮", "Details ⋮", "詳情 ⋮", "詳細 ⋮");
        put("⚡ 连接", "⚡ Connect", "⚡ 連線", "⚡ 接続");
        put("连接", "Connect", "連線", "接続");
        put("唤醒", "Wake", "喚醒", "起動");
        put("在线", "Online", "在線", "オンライン");
        put("离线", "Offline", "離線", "オフライン");
        put("下拉刷新设备", "Pull to refresh", "下拉重新整理裝置", "下に引いて更新");
        put("释放立即刷新", "Release to refresh", "釋放立即重新整理", "離して更新");
        put("正在扫描设备...", "Scanning devices...", "正在掃描裝置...", "デバイスを検索中...");
        put("正在扫描在线电脑...", "Scanning online PCs...", "正在掃描在線電腦...", "オンラインPCを検索中...");
        put("设备列表已刷新", "Device list refreshed", "裝置清單已重新整理", "デバイス一覧を更新しました");
        put("2K 120Hz · HEVC · UltraLink v7", "2K 120Hz · HEVC · UltraLink v7", "2K 120Hz · HEVC · UltraLink v7", "2K 120Hz · HEVC · UltraLink v7");
        put("暂未发现在线工作站\n请确认电脑已启动 NovaLink · 下拉刷新或点击右上角扫码秒连",
                "No online workstations yet\nStart NovaLink on your PC, pull to refresh, or tap Scan above",
                "暫未發現在線工作站\n請確認電腦已啟動 NovaLink · 下拉重新整理或點擊右上角掃碼秒連",
                "オンラインPCが見つかりません\nPCでNovaLinkを起動し、下に引いて更新またはQRスキャンしてください");
        put("暂无已发现设备，请确保电脑已启动 NovaLink，或点击右上角扫码 / 切换「直连」输入 9 位识别码。",
                "No devices found yet. Make sure NovaLink is running on your PC, tap Scan above, or enter the 9-digit Device ID in Direct.",
                "暫無已發現裝置，請確保電腦已啟動 NovaLink，或點擊右上角掃碼 / 切換「直連」輸入 9 位識別碼。",
                "デバイスが見つかりません。PCでNovaLinkを起動するか、右上のQRスキャンまたは「直結」から9桁IDを入力してください。");

        // Device Detail Sheet
        put("工作站", "Workstation", "工作站", "ワークステーション");
        put("🖼 更换封面", "🖼 Change Cover", "🖼 更換封面", "🖼 カバー変更");
        put("🔄 恢复默认封面", "🔄 Reset Cover", "🔄 恢復預設封面", "🔄 デフォルトに戻す");
        put("⚡ 进入远程桌面  ·  2K 120Hz", "⚡ Enter Remote Desktop  ·  2K 120Hz", "⚡ 進入遠端桌面  ·  2K 120Hz", "⚡ リモート接続  ·  2K 120Hz");
        put("进入桌面 >", "Enter Desktop >", "進入桌面 >", "デスクトップへ >");
        put("文件传输", "File Transfer", "檔案傳輸", "ファイル転送");
        put("跨端不限速互传", "High-speed transfer", "跨端不限速互傳", "高速ファイル送受信");
        put("极速串流", "Fast Stream", "極速串流", "高速配信");
        put("2K 120Hz 原画直连", "2K 120Hz Native", "2K 120Hz 原畫直連", "2K 120Hz 原画直結");
        put("远程终端", "Terminal", "遠端終端", "リモート端末");
        put("安全与电源", "Security & Power", "安全與電源", "安全と電源");
        put("锁屏 · 解锁 · 唤醒", "Lock · Unlock · Wake", "鎖屏 · 解鎖 · 喚醒", "ロック・解除・起動");
        put("快速启动", "Quick Launch", "快速啟動", "クイック起動");
        put("快速启动应用", "Quick Launch Apps", "快速啟動應用", "クイック起動アプリ");
        put("添加应用", "Add App", "新增應用", "アプリを追加");
        put("启动 ›", "Launch ›", "啟動 ›", "起動 ›");
        put("在电脑端 NovaLink 首页「快速启动」添加常用程序后，将自动同步到此一键远程启动",
                "Apps added to Quick Launch on NovaLink PC will sync here for 1-tap remote launch",
                "在電腦端 NovaLink 首頁「快速啟動」新增常用程式後，將自動同步到此一鍵遠端啟動",
                "PC版NovaLinkのクイック起動に追加したアプリがここに同期されます");
        put("编辑设备信息", "Edit Device Info", "編輯裝置資訊", "デバイス情報を編集");
        put("编辑备注名称 / 网卡 MAC", "Edit Name / MAC", "編輯備註名稱 / 網卡 MAC", "名前・MACを編集");
        put("电脑备注名称", "Device Name", "電腦備註名稱", "デバイス名");
        put("网卡 MAC（如 AA:BB:CC:DD:EE:FF）", "NIC MAC (e.g. AA:BB:CC:DD:EE:FF)", "網卡 MAC（如 AA:BB:CC:DD:EE:FF）", "MACアドレス (例: AA:BB:CC:DD:EE:FF)");
        put("🖼 自定义封面图片", "🖼 Custom Cover Image", "🖼 自訂封面圖片", "🖼 カバー画像を設定");
        put("⚡ 远程开机 (Wake-on-LAN)", "⚡ Wake-on-LAN", "⚡ 遠端開機 (Wake-on-LAN)", "⚡ リモート起動 (WOL)");
        put("发送 Wake-on-LAN 远程开机", "Send Wake-on-LAN Packet", "發送 Wake-on-LAN 遠端開機", "Wake-on-LAN パケット送信");
        put("置顶常用", "Pin to Top", "置頂常用", "上に固定");
        put("取消置顶", "Unpin", "取消置頂", "固定を解除");
        put("删除此历史记录", "Remove from History", "刪除此歷史記錄", "履歴から削除");
        put("重新输入访问密码并连接", "Re-enter Passcode & Connect", "重新輸入存取密碼並連線", "パスコード再入力して接続");
        put("🔑 重新输入密码并连接", "🔑 Re-enter Passcode & Connect", "🔑 重新輸入密碼並連線", "🔑 パスコード再入力");

        // Tab 1: Direct Connect
        put("异地直连", "Direct Connect", "異地直連", "リモート直結");
        put("原生 IPv6 + IPv4 STUN/ICE 穿透 · 无需系统 VPN · 最高 2K 120Hz",
                "Native IPv6 + IPv4 STUN/ICE P2P · Zero VPN · Up to 2K 120Hz",
                "原生 IPv6 + IPv4 STUN/ICE 穿透 · 無需系統 VPN · 最高 2K 120Hz",
                "ネイティブIPv6 + IPv4 STUN/ICE直結 · VPN不要 · 最大2K 120Hz");
        put("扫码秒连", "Scan QR", "掃碼秒連", "QRスキャン");
        put("扫描电脑端二维码", "Scan PC QR code", "掃描電腦端二維碼", "PCのQRをスキャン");
        put("口令直连", "Invite Link", "口令直連", "招待リンク");
        put("自动读取邀请链接", "Paste invite link", "自動讀取邀請連結", "招待リンクから接続");
        put("9 位设备识别码直连", "9-Digit Device ID Connect", "9 位裝置識別碼直連", "9桁デバイスID接続");
        put("输入电脑 9 位设备识别码（如 236 732 516）", "Enter 9-digit PC Device ID (e.g. 236 732 516)", "輸入電腦 9 位裝置識別碼（如 236 732 516）", "9桁のデバイスIDを入力 (例: 236 732 516)");
        put("6 位访问密码（可留空使用免密）", "6-digit passcode (optional on LAN)", "6 位存取密碼（可留空使用免密）", "6桁パスコード (LAN時は空欄可)");
        put("输入临时或固定密码（免密可留空）", "Temporary or fixed passcode (optional)", "輸入臨時或固定密碼（免密可留空）", "一時/固定パスコード (空欄可)");
        put("自定义 UDP 中继服务器（可选）", "Custom UDP Relay Server (Optional)", "自訂 UDP 中繼伺服器（可選）", "カスタムUDPリレー (任意)");
        put("⚡ 立即异地直连", "⚡ Connect Directly", "⚡ 立即異地直連", "⚡ 今すぐ直結");
        put("立即连接", "Connect Now", "立即連線", "今すぐ接続");
        put("保存中继/刷新", "Save / Refresh", "儲存中繼/重整", "保存/更新");
        put("⚡ UltraLink v7 引擎已就绪", "⚡ UltraLink v7 Ready", "⚡ UltraLink v7 引擎已就緒", "⚡ UltraLink v7 準備完了");
        put("请输入 9 位电脑识别码", "Please enter a 9-digit Device ID", "請輸入 9 位電腦識別碼", "9桁のデバイスIDを入力してください");
        put("通过连接口令接入", "Connect via Invite Link", "透過連線口令接入", "招待リンクで接続");
        put("粘贴 moonshine://connect?... 链接", "Paste moonshine://connect?... link", "貼上 moonshine://connect?... 連結", "moonshine://connect?... を貼り付け");
        put("粘贴电脑连接链接", "Paste PC connection link", "貼上電腦連線連結", "PC接続リンクを貼り付け");
        put("📋 手动粘贴连接口令 / 链接", "📋 Paste Invite Link", "📋 手動貼上連線口令 / 連結", "📋 招待リンクを貼り付け");

        // Tab 2: Files
        put("跨端文件", "Cross-Device Files", "跨端檔案", "ファイル転送");
        put("高速文件互传", "High-Speed Transfer", "高速檔案互傳", "高速ファイル転送");
        put("不限速批量互传 · 下载保存在「下载/MoonShineLink」",
                "Unlimited batch transfer · Downloads saved to Downloads/MoonShineLink",
                "不限速批次互傳 · 下載儲存在「下載/MoonShineLink」",
                "無制限の一括送受信 · 保存先: Downloads/MoonShineLink");
        put("目标电脑：未连接", "Target PC: Not connected", "目標電腦：未連線", "対象PC: 未接続");
        put("目标电脑：自动选择当前在线电脑", "Target PC: Auto-select online PC", "目標電腦：自動選擇目前在線電腦", "対象PC: オンラインPCを自動選択");
        put("切换电脑 ▾", "Switch PC ▾", "切換電腦 ▾", "PC切替 ▾");
        put("📤 发送文件到电脑", "📤 Send Files to PC", "📤 發送檔案到電腦", "📤 PCへファイル送信");
        put("↻ 刷新共享", "↻ Refresh Shared", "↻ 重新整理分享", "↻ 共有一覧更新");
        put("电脑共享文件", "Shared Files on PC", "電腦分享檔案", "PCの共有ファイル");
        put("电脑端暂无共享文件", "No shared files on PC yet", "電腦端暫無分享檔案", "PCに共有ファイルがありません");
        put("最近传输记录", "Recent Transfers", "最近傳輸記錄", "最近の転送履歴");
        put("暂无本次会话传输记录", "No transfers in this session", "暫無本次工作階段傳輸記錄", "このセッションの転送履歴はありません");
        put("下载", "Download", "下載", "保存");
        put("选择文件传输目标电脑", "Select Target PC", "選擇檔案傳輸目標電腦", "転送先PCを選択");
        put("暂无可用目标电脑", "No target PC available", "暫無可用目標電腦", "利用可能なPCがありません");

        // Tab 3: Settings
        put("偏好设置", "Preferences", "偏好設定", "環境設定");
        put("默认画质", "Quality", "預設畫質", "デフォルト画質");
        put("默认触控", "Input Mode", "預設觸控", "入力方式");
        put("界面缩放", "UI Scale", "介面縮放", "UIスケール");
        put("界面缩放比例", "UI Scale", "介面縮放比例", "UIスケール");
        put("外观主题", "Theme", "外觀主題", "テーマ");
        put("暗夜钛金", "Obsidian Dark", "暗夜鈦金", "オブシディアン");
        put("暗夜钛金外观", "Obsidian Dark Theme", "暗夜鈦金外觀", "オブシディアンダーク");
        put("凝脂白玉", "Alabaster Light", "凝脂白玉", "アラバスター");
        put("串流与网络性能", "Streaming & Network", "串流與網路效能", "配信とネットワーク");
        put("交互与影音体验", "Interaction & Audio", "互動與影音體驗", "操作とオーディオ");
        put("异地弱网低延迟保护", "WAN Low-Latency Protection", "異地弱網低延遲保護", "リモート低遅延保護");
        put("实时屏幕墙 (30fps)", "Live Screen Wall (30fps)", "即時螢幕牆 (30fps)", "ライブスクリーンウォール (30fps)");
        put("首页实时屏幕墙预览", "Home Card Live Screen Wall", "首頁即時螢幕牆預覽", "ホームカードライブ画面壁");
        put("屏幕墙画质", "Screen Wall Quality", "螢幕牆畫質", "画面壁の画質");
        put("屏幕墙帧率", "Screen Wall Frame Rate", "螢幕牆影格率", "画面壁のフレームレート");
        put("画质", "Quality", "畫質", "画質");
        put("帧率", "FPS", "影格率", "FPS");
        put("已暂停", "Paused", "已暫停", "一時停止");
        put("流畅 360P", "360P Smooth", "流暢 360P", "軽量 360P");
        put("标清 540P", "540P Standard", "標清 540P", "標準 540P");
        put("高清 720P", "720P HD", "高清 720P", "HD 720P");
        put("超清 1080P", "1080P Ultra", "超清 1080P", "フルHD 1080P");
        put("流畅 360P · 极省流量", "360P Smooth · Ultra Data Saver", "流暢 360P · 極省流量", "軽量 360P · 超省データ");
        put("标清 540P · 均衡推荐", "540P Standard · Balanced", "標清 540P · 均衡推薦", "標準 540P · バランス推奨");
        put("高清 720P · 文字锐利", "720P HD · Sharp Text", "高清 720P · 文字銳利", "HD 720P · 文字くっきり");
        put("超清 1080P · 影院原画", "1080P Ultra · Native Cinema", "超清 1080P · 影院原畫", "フルHD 1080P · 高精細");
        put("5 FPS · 极省电巡检", "5 FPS · Ultra Battery Saver", "5 FPS · 極省電巡檢", "5 FPS · 超省電力監視");
        put("15 FPS · 节能流畅", "15 FPS · Eco Smooth", "15 FPS · 節能流暢", "15 FPS · 省エネ滑らか");
        put("30 FPS · 丝滑实时", "30 FPS · Live Real-Time", "30 FPS · 絲滑即時", "30 FPS · 滑らかリアルタイム");
        put("60 FPS · 电竞高刷", "60 FPS · Esports High-Refresh", "60 FPS · 電競高刷", "60 FPS · 60fps高リフレッシュ");
        put("HEVC 硬解优先", "Prefer HEVC Hardware Decode", "HEVC 硬解優先", "HEVCハードウェア復号優先");
        put("断线自动重连", "Auto-Reconnect", "斷線自動重連", "自動再接続");
        put("远程高保真音频", "48kHz Hi-Fi Audio", "遠端高保真音訊", "高音質リモート音声");
        put("性能状态浮窗", "Performance HUD", "效能狀態浮窗", "パフォーマンスHUD");
        put("细腻触觉震动", "Haptic Feedback", "細膩觸覺震動", "ハプティック振動");
        put("原画", "Original", "原畫", "原画");
        put("高清", "HD", "高清", "高画質");
        put("清晰", "Balanced", "清晰", "標準");
        put("流畅", "Smooth", "流暢", "省通信");
        put("原画 2K 120Hz（满屏原生高刷）", "Original 2K 120Hz (Native High-FPS)", "原畫 2K 120Hz（滿螢幕原生高刷）", "原画 2K 120Hz (ネイティブ高FPS)");
        put("高清 1080P 120Hz", "HD 1080P 120Hz", "高清 1080P 120Hz", "高画質 1080P 120Hz");
        put("清晰 90Hz（均衡省流）", "Balanced 90Hz", "清晰 90Hz（均衡省流）", "標準 90Hz (バランス)");
        put("流畅 60Hz（弱网极速低延迟）", "Smooth 60Hz (Low Latency)", "流暢 60Hz（弱網極速低延遲）", "省通信 60Hz (低遅延)");
        put("触控板", "Trackpad", "觸控板", "トラックパッド");
        put("原生多点", "Multi-Touch", "原生多點", "マルチタッチ");
        put("默认触控方式", "Default Input Mode", "預設觸控方式", "デフォルト入力方式");
        put("触控板（单指滑控指针 / 双指滚轮与右键）", "Trackpad (Cursor / 2-Finger Scroll & Right Click)", "觸控板（單指滑控指標 / 雙指滾輪與右鍵）", "トラックパッド (カーソル・2本指スクロール/右クリック)");
        put("原生多点（Windows 触屏直触）", "Native Multi-Touch (Windows Direct Touch)", "原生多點（Windows 觸屏直觸）", "ネイティブマルチタッチ (Windows直接タッチ)");
        put("紧凑 90%", "Compact 90%", "緊湊 90%", "コンパクト 90%");
        put("标准 100%", "Standard 100%", "標準 100%", "標準 100%");
        put("舒适 110%", "Comfort 110%", "舒適 110%", "快適 110%");
        put("大字 120%", "Large 120%", "大字 120%", "大きめ 120%");

        // Common Dialog Buttons & Actions
        put("保存", "Save", "儲存", "保存");
        put("取消", "Cancel", "取消", "キャンセル");
        put("确定", "OK", "確定", "OK");
        put("关闭", "Close", "關閉", "閉じる");
        put("移除", "Remove", "移除", "削除");
        put("应用", "Apply", "套用", "適用");
        put("执行", "Run", "執行", "実行");
        put("复制", "Copy", "複製", "コピー");
        put("粘贴", "Paste", "貼上", "貼り付け");
        put("撤销", "Undo", "復原", "元に戻す");
        put("无", "None", "無", "なし");
        put("再按一次返回退出 NovaLink", "Press back again to exit NovaLink", "再按一次返回退出 NovaLink", "もう一度戻ると NovaLink を終了します");
        put("再滑一次返回将退出远程桌面", "Swipe back again to leave remote desktop", "再滑一次返回將退出遠端桌面", "もう一度戻るとリモート接続を終了します");

        // StreamActivity In-Stream Control Drawer & Rail
        put("操作", "Controls", "操作", "操作");
        put("键盘", "Keyboard", "鍵盤", "キーボード");
        put("显示桌面", "Desktop", "顯示桌面", "デスクトップ");
        put("所有窗口", "Windows", "所有視窗", "ウィンドウ");
        put("启用按键映射", "Virtual Key Mapping", "啟用按鍵映射", "仮想キーマッピング");
        put("开启后显示游戏 / 办公虚拟键位", "Show virtual gaming / desktop controls", "開啟後顯示遊戲 / 辦公虛擬鍵位", "ゲーム・オフィス用仮想キーを表示");
        put("✎ 编辑键位", "✎ Edit Layout", "✎ 編輯鍵位", "✎ レイアウト編集");
        put("📚 方案库 / 分享码", "📚 Presets / Share Code", "📚 方案庫 / 分享碼", "📚 プリセット / 共有コード");
        put("显示鼠标按键", "Show Mouse Buttons", "顯示滑鼠按鍵", "マウスボタン表示");
        put("显示", "Display", "顯示", "ディスプレイ");
        put("安全", "Security", "安全", "セキュリティ");
        put("外设与按键", "Peripherals & Keys", "週邊與按鍵", "周辺機器・キー");
        put("触控板设置", "Trackpad Settings", "觸控板設定", "トラックパッド設定");
        put("触控板手势与设置", "Trackpad & Gestures", "觸控板手勢與設定", "トラックパッドとジェスチャー");
        put("系统快捷操作", "System Shortcuts", "系統快捷操作", "システムショートカット");
        put("更多", "More", "更多", "その他");
        put("声音", "Audio", "聲音", "音声");
        put("退出远控", "Disconnect", "退出遠控", "切断");
        put("返回首页", "Back to Home", "返回首頁", "ホームへ戻る");
        put("重新连接", "Reconnect", "重新連線", "再接続");
        put("← 返回", "← Back", "← 返回", "← 戻る");

        // StreamActivity Display Page
        put("画质切换（始终满屏 · 弱网可降画质降延迟）", "Quality Preset (Always Fullscreen)", "畫質切換（始終滿螢幕 · 弱網可降畫質降延遲）", "画質切替 (常に全画面)");
        put("分辨率", "Resolution", "解析度", "解像度");
        put("帧率与画面", "FPS & Scaling", "幀率與畫面", "FPSと画面設定");
        put("画面缩放", "Scale Mode", "畫面縮放", "画面スケーリング");
        put("画面缩放模式", "Display Scaling", "畫面縮放模式", "画面スケーリング");
        put("全屏铺满", "Stretch Fill", "全螢幕鋪滿", "全画面引き伸ばし");
        put("全屏铺满（无黑边）", "Stretch Fill (No Bars)", "全螢幕鋪滿（無黑邊）", "全画面 (黒帯なし)");
        put("裁剪满屏", "Crop Fill", "裁剪滿螢幕", "クロップ全画面");
        put("裁剪满屏（等比无拉伸）", "Crop Fill (Aspect Safe)", "裁剪滿螢幕（等比無拉伸）", "クロップ (比率維持)");
        put("等比适配", "Aspect Fit", "等比適配", "比率フィット");
        put("等比适配（完整画面）", "Aspect Fit (Full Frame)", "等比適配（完整畫面）", "フィット (全体表示)");
        put("多显示屏管理", "Multi-Display Manager", "多顯示螢幕管理", "マルチディスプレイ");
        put("主物理显示器", "Primary Physical Monitor", "主實體顯示器", "メイン物理モニタ");
        put("虚拟屏 1", "Virtual Display 1", "虛擬螢幕 1", "仮想ディスプレイ 1");
        put("虚拟屏 1 (2K 120Hz)", "Virtual Display 1 (2K 120Hz)", "虛擬螢幕 1 (2K 120Hz)", "仮想ディスプレイ 1 (2K 120Hz)");
        put("自适应防遮挡", "Notch / Safe Area", "自適應防遮擋", "ノッチ回避表示");
        put("开启后，画面将自动避开挖孔摄像头与系统手势栏区域", "Avoids camera cutout and system gesture bar", "開啟後，畫面將自動避開挖孔鏡頭與系統手勢列區域", "カメラホールやジェスチャーバーを避けて表示");
        put("旋转屏幕", "Rotate Screen", "旋轉螢幕", "画面回転");
        put("应用新画质 / 帧率并刷新画面", "Apply Quality / FPS & Refresh", "套用新畫質 / 幀率並重整畫面", "画質・FPSを適用して再読込");
        put("自定义码率", "Custom Bitrate", "自訂碼率", "カスタムビットレート");
        put("外网低延迟智能优化", "WAN Smart Low-Latency", "外網低延遲智慧最佳化", "リモート低遅延最適化");
        put("异地或移动流量卡顿时自动优化码率与帧率，降低操作延迟", "Automatically adapts bitrate/FPS on mobile networks to cut lag", "異地或行動網路卡頓時自動最佳化碼率與幀率，降低操作延遲", "モバイル回線時の遅延を抑えるため自動最適化");
        put("弱网低延迟", "Low Latency", "弱網低延遲", "低遅延");
        put("原生满屏", "Native Full", "原生滿螢幕", "ネイティブ");
        put("1080P满屏", "1080P Full", "1080P滿螢幕", "1080P全画面");
        put("省流满屏", "Data Saver", "省流滿螢幕", "省通信");
        put("选择串流分辨率", "Select Stream Resolution", "選擇串流解析度", "配信解像度を選択");
        put("2K 超清 (2560×1440)", "2K QHD (2560×1440)", "2K 超清 (2560×1440)", "2K QHD (2560×1440)");
        put("1080P 高清 (1920×1080)", "1080P FHD (1920×1080)", "1080P 高清 (1920×1080)", "1080P FHD (1920×1080)");
        put("720P 省流 (1280×720)", "720P Saver (1280×720)", "720P 省流 (1280×720)", "720P 省通信 (1280×720)");

        // StreamActivity Security, Power, Peripherals & More
        put("被控端防窥隐私屏", "Host Privacy Curtain", "被控端防窺隱私屏", "ホストプライバシー画面");
        put("关闭实体屏", "Blackout Monitor", "關閉實體螢幕", "物理画面消灯");
        put("🙈 开启防窥黑屏", "🙈 Enable Privacy Screen", "🙈 開啟防窺黑屏", "🙈 プライバシー画面ON");
        put("被控端静音运行", "Mute Host Speakers", "被控端靜音執行", "ホスト側をミュート");
        put("🔇 被控端静音", "🔇 Mute Host", "🔇 被控端靜音", "🔇 ホストミュート");
        put("🔊 恢复电脑声音", "🔊 Unmute Host", "🔊 恢復電腦聲音", "🔊 ホストミュート解除");
        put("远程期间静音电脑本地扬声器，避免声音外放", "Mutes local PC speakers during remote control", "遠端期間靜音電腦本地揚聲器，避免聲音外放", "接続中にPC本体から音が出るのを防ぎます");
        put("远程结束后，被控端锁屏", "Lock PC on Disconnect", "遠端結束後，被控端鎖屏", "切断時にPCをロック");
        put("断开远程桌面时自动锁定电脑，保护个人隐私", "Automatically locks Windows when disconnecting", "中斷遠端桌面時自動鎖定電腦，保護個人隱私", "リモート切断時に自動でWindowsをロック");
        put("远程结束后，恢复被控端声音", "Restore Host Audio on Exit", "遠端結束後，恢復被控端聲音", "終了時にPC音声を復元");
        put("锁屏解锁与远程电源", "Lock Screen & Power", "鎖屏解鎖與遠端電源", "ロック解除と電源");
        put("锁屏安全解锁", "Unlock Lock Screen", "鎖屏安全解鎖", "ロック画面解除");
        put("🔒 锁定电脑屏幕", "🔒 Lock PC Screen", "🔒 鎖定電腦螢幕", "🔒 PCをロック");
        put("锁定电脑", "Lock PC", "鎖定電腦", "PCをロック");
        put("立即锁屏", "Lock Now", "立即鎖屏", "今すぐロック");
        put("🔓 发送 Ctrl+Alt+Del", "🔓 Send Ctrl+Alt+Del", "🔓 發送 Ctrl+Alt+Del", "🔓 Ctrl+Alt+Del 送信");
        put("🌙 休眠", "🌙 Sleep", "🌙 休眠", "🌙 スリープ");
        put("休眠", "Sleep", "休眠", "スリープ");
        put("🔄 重启", "🔄 Restart", "🔄 重啟", "🔄 再起動");
        put("重启电脑", "Restart PC", "重啟電腦", "PCを再起動");
        put("⏻ 关机", "⏻ Shut Down", "⏻ 關機", "⏻ シャットダウン");
        put("关闭电脑", "Shut Down PC", "關閉電腦", "PCをシャットダウン");
        put("📸 远程截屏", "📸 Screenshot", "📸 遠端截屏", "📸 スクリーンショット");
        put("远程截屏存相册", "Save Screenshot to Gallery", "遠端截屏存相簿", "スクショをアルバム保存");
        put("保存到手机图片", "Save to Photos", "儲存到手機圖片", "写真に保存");
        put("剪贴板自动同步", "Auto Clipboard Sync", "剪貼簿自動同步", "クリップボード自動同期");
        put("发送剪贴板并粘贴", "Send & Paste Clipboard", "發送剪貼簿並貼上", "クリップボード送信&貼付");
        put("拉取电脑剪贴板", "Pull PC Clipboard", "拉取電腦剪貼簿", "PCクリップボード取得");
        put("同步到手机", "Sync to Phone", "同步到手機", "スマホへ同期");
        put("同步中文+Ctrl+V", "Paste Text (Ctrl+V)", "同步文字+Ctrl+V", "テキスト貼付(Ctrl+V)");
        put("进入文件传输", "Open File Transfer", "進入檔案傳輸", "ファイル転送を開く");
        put("小窗模式", "Picture-in-Picture", "小窗模式", "ピクチャインピクチャ");
        put("网络状态监控", "Network Stats HUD", "網路狀態監控", "ネットワーク統計HUD");
        put("自动隐藏工具栏", "Auto-Hide Floating Orb", "自動隱藏工具列", "フローティング球自動非表示");
        put("悬浮开关显示模式", "Floating Orb Mode", "懸浮開關顯示模式", "フローティング球モード");
        put("悬浮开关（常亮显示）", "Always Visible Orb", "懸浮開關（常亮顯示）", "常に表示");
        put("悬浮开关（3 秒淡出半透明）", "Fade after 3s (Recommended)", "懸浮開關（3 秒淡出半透明）", "3秒後に半透明 (推奨)");
        put("极简边缘小条", "Minimal Edge Tab", "極簡邊緣小條", "極小エッジバー");
        put("永不隐藏", "Always On", "永不隱藏", "常に表示");
        put("3秒淡出", "Fade 3s", "3秒淡出", "3秒フェード");
        put("边缘小条", "Edge Tab", "邊緣小條", "エッジバー");
        put("边缘胶囊", "Edge Pill", "邊緣膠囊", "エッジカプセル");
        put("按键触感震动反馈", "Key Haptic Feedback", "按鍵觸感震動回饋", "キー振動フィードバック");
        put("按下虚拟按键或摇杆时提供轻柔微震动反馈", "Subtle haptic feedback when pressing virtual keys", "按下虛擬按鍵或搖桿時提供輕柔微震動回饋", "仮想キー操作時に軽い振動を返します");
        put("虚拟按键预设方案", "Virtual Key Presets", "虛擬按鍵預設方案", "仮想キープリセット");
        put("点击切换虚拟键鼠 / 游戏按键方案", "Switch gaming or desktop key layouts", "點擊切換虛擬鍵鼠 / 遊戲按鍵方案", "ゲーム・オフィス用キー配置を切替");
        put("自由编辑按键布局 / 功能夹与可视化宏", "Edit key layouts, folders, and visual macros", "自由編輯按鍵佈局 / 功能夾與視覺化巨集", "配置・フォルダ・ビジュアルマクロを編集");
        put("3D 视角控制", "3D Camera Control", "3D 視角控制", "3D視点コントロール");
        put("任务管理器", "Task Manager", "工作管理員", "タスクマネージャ");
        put("任务视图", "Task View", "工作檢視", "タスクビュー");
        put("切换窗口", "Switch Window", "切換視窗", "ウィンドウ切替");
        put("关闭窗口", "Close Window", "關閉視窗", "ウィンドウを閉じる");
        put("区域截图", "Snipping Tool", "區域截圖", "範囲スクショ");
        put("播放 / 暂停", "Play / Pause", "播放 / 暫停", "再生 / 一時停止");
        put("左键", "Left Click", "左鍵", "左クリック");
        put("右键", "Right Click", "右鍵", "右クリック");
        put("中键", "Middle Click", "中鍵", "中クリック");
        put("滚轮↑", "Scroll Up", "滾輪↑", "スクロール↑");
        put("滚轮↓", "Scroll Down", "滾輪↓", "スクロール↓");

        // Trackpad Settings Page
        put("光标与速度", "Cursor & Speed", "游標與速度", "カーソルと速度");
        put("灵敏度与拖拽模式", "Sensitivity & Drag Mode", "靈敏度與拖曳模式", "感度とドラッグ方式");
        put("提高指针精确度（速度加速度）", "Enhance Pointer Precision", "提高指標精確度（速度加速度）", "ポインター精度を高める");
        put("慢滑精细微调，快滑横跨全屏", "Fine precision on slow slides, fast sweep across screen", "慢滑精細微調，快滑橫跨全螢幕", "ゆっくり微調整、素早く全画面移動");
        put("拖拽方式", "Drag Gesture", "拖曳方式", "ドラッグ方式");
        put("拖拽手势方式", "Drag Mode", "拖曳手勢方式", "ドラッグ操作方式");
        put("长按拖拽", "Long-Press Drag", "長按拖曳", "長押しドラッグ");
        put("双击拖拽", "Double-Tap Drag", "雙擊拖曳", "ダブルタップドラッグ");
        put("拖拽锁定（边沿续拖）", "Drag Lock (Edge Continue)", "拖曳鎖定（邊沿續拖）", "ドラッグロック");
        put("拖动到屏幕边缘松手 0.3 秒内可继续拖动", "Lift and resume dragging within 0.3s at screen edges", "拖動到螢幕邊緣鬆手 0.3 秒內可繼續拖動", "画面端で離しても0.3秒以内に継続ドラッグ可能");
        put("单指轻触左键", "1-Finger Tap to Click", "單指輕觸左鍵", "1本指タップで左クリック");
        put("轻触单击，双击/三击原生支持", "Native single, double, and triple tap support", "輕觸單擊，雙擊/三擊原生支援", "シングル・ダブル・トリプルタップ対応");
        put("双指轻触右键", "2-Finger Tap for Right Click", "雙指輕觸右鍵", "2本指タップで右クリック");
        put("双指同时轻触弹出右键菜单", "Tap with two fingers to open context menu", "雙指同時輕觸彈出右鍵選單", "2本指同時タップで右クリックメニュー表示");
        put("按触控板右下角右键", "Bottom-Right Corner Right Click", "按觸控板右下角右鍵", "右下タップで右クリック");
        put("单指轻触屏幕右下区域触发右键", "Tap bottom-right area to right click", "單指輕觸螢幕右下區域觸發右鍵", "右下エリアのタップで右クリック");
        put("滚动和缩放", "Scroll & Zoom", "捲動和縮放", "スクロールとズーム");
        put("滚动方向", "Scroll Direction", "捲動方向", "スクロール方向");
        put("选择双指滚动方向", "Two-Finger Scroll Direction", "選擇雙指捲動方向", "2本指スクロール方向");
        put("向下滑动向上滚动（Win 默认）", "Natural (Windows Default)", "向下滑動向上捲動（Win 預設）", "ナチュラル (Windows標準)");
        put("向下滑动向下滚动（传统）", "Classic Direction", "向下滑動向下捲動（傳統）", "クラシック方向");
        put("向下滑向上滚", "Natural", "向下滑向上捲", "ナチュラル");
        put("传统方向", "Classic", "傳統方向", "クラシック");
        put("双指拖动滚动（上下 / 左右）", "2-Finger Scroll (Vertical & Horizontal)", "雙指拖動捲動（上下 / 左右）", "2本指スクロール (上下/左右)");
        put("支持高精度 2D 平滑滚轮与智能轴锁", "Smooth 2D precision scrolling with axis lock", "支援高精度 2D 平滑滾輪與智慧軸鎖", "高精度2Dスムーズスクロールと軸ロック対応");
        put("惯性阻尼滚动", "Inertial Scroll", "慣性阻尼捲動", "慣性スクロール");
        put("双指轻甩后自然滑行，轻触即停", "Natural momentum glide after flick, tap to stop", "雙指輕甩後自然滑行，輕觸即停", "フリック後に滑らかに慣性スクロール");
        put("双指捏合缩放", "Pinch to Zoom", "雙指捏合縮放", "ピンチズーム");
        put("双指张开/捏合缩放网页、文档与图片", "Pinch in/out to zoom pages, docs & images", "雙指張開/捏合縮放網頁、文件與圖片", "Web・文書・画像をピンチ操作で拡大縮小");
        put("三指手势", "3-Finger Gestures", "三指手勢", "3本指ジェスチャー");
        put("三指滑动", "3-Finger Swipe", "三指滑動", "3本指スワイプ");
        put("三指滑动手势", "3-Finger Swipe Action", "三指滑動手勢", "3本指スワイプ動作");
        put("三指轻触", "3-Finger Tap", "三指輕觸", "3本指タップ");
        put("三指轻触手势", "3-Finger Tap Action", "三指輕觸手勢", "3本指タップ動作");
        put("四指手势", "4-Finger Gestures", "四指手勢", "4本指ジェスチャー");
        put("四指滑动", "4-Finger Swipe", "四指滑動", "4本指スワイプ");
        put("四指滑动手势", "4-Finger Swipe Action", "四指滑動手勢", "4本指スワイプ動作");
        put("四指轻触", "4-Finger Tap", "四指輕觸", "4本指タップ");
        put("四指轻触手势", "4-Finger Tap Action", "四指輕觸手勢", "4本指タップ動作");
        put("切换应用并显示桌面", "Switch Apps & Desktop", "切換應用並顯示桌面", "アプリ切替・デスクトップ");
        put("切换桌面并显示桌面", "Switch Virtual Desktops", "切換桌面並顯示桌面", "仮想デスクトップ切替");
        put("更改音频和音量", "Media & Volume", "更改音訊和音量", "メディアと音量");
        put("打开搜索 (Win+S)", "Open Search (Win+S)", "開啟搜尋 (Win+S)", "検索を開く (Win+S)");
        put("通知中心 (Win+N)", "Notifications (Win+N)", "通知中心 (Win+N)", "通知センター (Win+N)");
        put("快速设置 (Win+A)", "Quick Settings (Win+A)", "快速設定 (Win+A)", "クイック設定 (Win+A)");
        put("鼠标中键", "Middle Mouse Button", "滑鼠中鍵", "マウス中ボタン");
        put("顶部手势提示胶囊", "Gesture Toast Pill", "頂部手勢提示膠囊", "ジェスチャー表示ピル");
        put("触发多指手势或缩放时短暂显示名称", "Briefly shows gesture name when triggered", "觸發多指手勢或縮放時短暫顯示名稱", "マルチ指ジェスチャー発動時に名前を表示");
        put("恢复 Windows 默认设置", "Reset to Windows Defaults", "恢復 Windows 預設設定", "Windowsデフォルトに戻す");

        // Bottom Dock & Screen Wall Dedicated Page
        put("屏幕墙", "Wall", "螢幕牆", "画面壁");
        put("实时屏幕墙", "Live Screen Wall", "即時螢幕牆", "ライブ画面壁");
        put("单列大图", "Cinema", "單列大圖", "単列大");
        put("双列网格", "2-Col Grid", "雙列網格", "2列表示");
        put("紧凑列表", "Compact", "緊湊列表", "リスト");
        put("点击画面即可秒连 2K 120Hz 远控", "Tap any live feed for 1-tap 2K 120Hz control", "點擊畫面即可秒連 2K 120Hz 遠控", "タップで即座に2K 120Hzリモート接続");
        put("暂未检测到在线电脑画面\n下拉刷新或前往「设备」页扫码配对电脑",
                "No live PC screens detected yet\nPull to refresh or scan QR in Devices tab",
                "暫未檢測到在線電腦畫面\n下拉重新整理或前往「裝置」頁掃碼配對電腦",
                "オンラインPC画面がありません\n下に引いて更新または「デバイス」でQRスキャン");
        put("前往设备页", "Open Devices", "前往裝置頁", "デバイスへ");
        put("深色液态玻璃", "Obsidian Glass", "深色液態玻璃", "ダークガラス");
        put("浅色液态玻璃", "Crystal Glass", "淺色液態玻璃", "ライトガラス");
        put("液态玻璃深色外观", "Obsidian Liquid Glass", "液態玻璃深色外觀", "ダークリキッドガラス");
        put("实时预览流已暂停（点击下方切换排列或刷新）",
                "Live preview stream paused",
                "即時預覽串流已暫停",
                "ライブプレビュー一時停止");

        // QR Scan Activity
        put("扫描电脑二维码配对", "Scan PC QR Code", "掃描電腦二維碼配對", "PCのQRコードをスキャン");
        put("将电脑端「NovaLink」二维码放入框内即可自动配对秒连",
                "Align the NovaLink PC QR code inside the frame to pair & connect instantly",
                "將電腦端「NovaLink」二維碼放入框內即可自動配對秒連",
                "PC版 NovaLink のQRコードを枠内に合わせると自動で接続します");
        put("🔦 补光", "🔦 Flash", "🔦 補光", "🔦 ライト");
        put("🔦 关灯", "🔦 Off", "🔦 關燈", "🔦 消灯");
    }
}
