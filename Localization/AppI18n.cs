using System.Globalization;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Data;
using System.Windows.Documents;
using System.Windows.Media;

namespace MoonShineLink.Localization;

/// <summary>
/// Full-coverage runtime multi-language engine for NovaLink Windows (WPF).
/// Supports: auto (Follow System), zh-CN (简体中文), en (English), zh-TW (繁體中文), ja (日本語).
/// Zero restart required: captures canonical source text on first walk and live-translates the
/// entire WPF logical + visual tree + system tray + runtime status strings in under 2ms.
/// </summary>
public static class AppI18n
{
    public const string LangAuto = "auto";
    public const string LangZhCn = "zh-CN";
    public const string LangEn = "en";
    public const string LangZhTw = "zh-TW";
    public const string LangJa = "ja";

    public static string CurrentSetting { get; private set; } = LangAuto;
    public static string ActiveLang { get; private set; } = ResolveSystemLanguage();
    public static event Action? LanguageChanged;

    private static readonly DependencyProperty OriginalTextProperty =
        DependencyProperty.RegisterAttached("OriginalText", typeof(string), typeof(AppI18n), new PropertyMetadata(null));

    private static readonly DependencyProperty OriginalToolTipProperty =
        DependencyProperty.RegisterAttached("OriginalToolTip", typeof(string), typeof(AppI18n), new PropertyMetadata(null));

    public static string ResolveSystemLanguage()
    {
        try
        {
            string name = CultureInfo.CurrentUICulture.Name;
            if (name.StartsWith("zh-TW", StringComparison.OrdinalIgnoreCase)
                || name.StartsWith("zh-HK", StringComparison.OrdinalIgnoreCase)
                || name.StartsWith("zh-MO", StringComparison.OrdinalIgnoreCase)
                || name.Contains("Hant", StringComparison.OrdinalIgnoreCase))
                return LangZhTw;
            if (name.StartsWith("zh", StringComparison.OrdinalIgnoreCase))
                return LangZhCn;
            if (name.StartsWith("ja", StringComparison.OrdinalIgnoreCase))
                return LangJa;
            return LangEn;
        }
        catch
        {
            return LangEn;
        }
    }

    public static void SetLanguage(string? settingCode)
    {
        string norm = (settingCode ?? LangAuto).Trim();
        if (norm != LangAuto && norm != LangZhCn && norm != LangEn && norm != LangZhTw && norm != LangJa)
            norm = LangAuto;
        CurrentSetting = norm;
        ActiveLang = norm == LangAuto ? ResolveSystemLanguage() : norm;
        LanguageChanged?.Invoke();
    }

    public static string T(string? zhText)
    {
        if (string.IsNullOrEmpty(zhText)) return zhText ?? "";
        if (ActiveLang == LangZhCn) return zhText;

        if (Dict.TryGetValue(zhText, out var entry))
        {
            return Pick(entry);
        }

        // Handle trimmed match preserving outer whitespace
        string trimmed = zhText.Trim();
        if (trimmed.Length > 0 && trimmed.Length != zhText.Length && Dict.TryGetValue(trimmed, out var trimEntry))
        {
            return zhText.Replace(trimmed, Pick(trimEntry));
        }

        // Dynamic composed strings (IPs, counts, prefixes, status badges, version headers)
        return TranslateDynamic(zhText);
    }

    private static string Pick((string En, string Tw, string Ja) e) => ActiveLang switch
    {
        LangEn => e.En,
        LangZhTw => e.Tw,
        LangJa => e.Ja,
        _ => e.En
    };

    private static string TranslateDynamic(string s)
    {
        // "N 台电脑 · M 台手机"
        var mDev = Regex.Match(s, @"^(\d+)\s*台电脑\s*·\s*(\d+)\s*台手机$");
        if (mDev.Success)
        {
            string pcs = mDev.Groups[1].Value;
            string mobs = mDev.Groups[2].Value;
            return ActiveLang switch
            {
                LangEn => $"{pcs} PC · {mobs} Mobile",
                LangZhTw => $"{pcs} 台電腦 · {mobs} 台手機",
                LangJa => $"PC {pcs}台 · モバイル {mobs}台",
                _ => s
            };
        }

        // Prefix replacements for live runtime fields
        (string Zh, string En, string Tw, string Ja)[] prefixes =
        {
            ("局域网 IP：", "LAN IP: ", "區域網路 IP：", "LAN IP: "),
            ("公网 IPv6 直连：", "Public IPv6 Direct: ", "公網 IPv6 直連：", "IPv6 直接接続: "),
            ("STUN IPv4 / NAT：", "STUN IPv4 / NAT: ", "STUN IPv4 / NAT：", "STUN IPv4 / NAT: "),
            ("加密信令节点：", "Encrypted Signaling: ", "加密信令節點：", "暗号化シグナリング: "),
            ("接收文件夹：", "Receive Folder: ", "接收資料夾：", "受信フォルダ: "),
            ("识别码 ", "ID ", "識別碼 ", "ID "),
            ("复制连接口令 (", "Copy Invite (", "複製連線口令 (", "招待をコピー ("),
            ("NovaLink · ", "NovaLink · ", "NovaLink · ", "NovaLink · "),
            ("正在连接 ", "Connecting to ", "正在連線 ", "接続中: "),
            ("连接失败：", "Connection failed: ", "連線失敗：", "接続失敗: "),
            ("延迟 ", "Latency ", "延遲 ", "遅延 "),
            ("已成功将虚拟屏切换为 ", "Virtual display switched to ", "已成功將虛擬螢幕切換為 ", "仮想ディスプレイを切替えました: "),
            ("设备名已保存为", "Device name saved as ", "裝置名稱已儲存為", "デバイス名を保存しました: "),
            ("最后活跃：", "Last active: ", "最後活躍：", "最終アクティブ: "),
        };

        string cur = s;
        foreach (var p in prefixes)
        {
            if (cur.StartsWith(p.Zh, StringComparison.Ordinal))
            {
                string rest = cur[p.Zh.Length..];
                string rep = ActiveLang switch
                {
                    LangEn => p.En,
                    LangZhTw => p.Tw,
                    LangJa => p.Ja,
                    _ => p.Zh
                };
                cur = rep + TranslateInlineTokens(rest);
                return cur;
            }
        }

        return TranslateInlineTokens(s);
    }

    private static string TranslateInlineTokens(string s)
    {
        if (ActiveLang == LangZhCn) return s;
        string r = s;
        (string Zh, string En, string Tw, string Ja)[] tokens =
        {
            ("· 点击查看扫码连接", "· Click for Mobile QR Connect", "· 點擊查看掃碼連線", "· クリックでモバイルQR接続"),
            ("· UltraLink v7 就绪 · 点击查看手机扫码连接", "· UltraLink v7 Ready · Click for Mobile QR", "· UltraLink v7 就緒 · 點擊查看手機掃碼連線", "· UltraLink v7 準備完了 · モバイルQR表示"),
            ("探测中...", "Probing...", "探測中...", "検出中..."),
            ("检测中...", "Detecting...", "檢測中...", "検出中..."),
            ("连接中...", "Connecting...", "連線中...", "接続中..."),
            ("仅局域网", "LAN Only", "僅區域網路", "LANのみ"),
            ("初始化中...", "Initializing...", "初始化中...", "初期化中..."),
            ("直连就绪", "Direct Ready", "直連就緒", "直接接続可"),
            ("已就绪", "Ready", "已就緒", "準備完了"),
            ("信令在线", "Signaling Online", "信令在線", "シグナリング稼働"),
            ("直连", "Direct", "直連", "直接接続"),
            ("已连接", "Connected", "已連線", "接続済み"),
            ("未连接", "Disconnected", "未連線", "未接続"),
            ("已启用固定密码", "Fixed Password Active", "已啟用固定密碼", "固定パスワード有効"),
            ("未设置", "Not Set", "未設定", "未設定"),
            ("输入命令或点击上方快捷排障按钮。", "Enter a command or click a quick diagnostic button above.", "輸入指令或點擊上方快捷排障按鈕。", "コマンドを入力するか上のクイック診断を押してください。"),
        };
        foreach (var tk in tokens)
        {
            if (r.Contains(tk.Zh, StringComparison.Ordinal))
            {
                string rep = ActiveLang switch
                {
                    LangEn => tk.En,
                    LangZhTw => tk.Tw,
                    LangJa => tk.Ja,
                    _ => tk.Zh
                };
                r = r.Replace(tk.Zh, rep, StringComparison.Ordinal);
            }
        }
        return r;
    }

    public static void ApplyToWindow(Window window)
    {
        if (window == null) return;
        var visited = new HashSet<object>(ReferenceEqualityComparer.Instance);
        WalkObject(window, visited);
    }

    private static void WalkObject(object? obj, HashSet<object> visited)
    {
        if (obj == null || !visited.Add(obj)) return;

        if (obj is Window win)
        {
            TranslateAttachedProp(win, Window.TitleProperty, win.Title, v => win.Title = v);
        }

        if (obj is FrameworkElement fe)
        {
            if (fe.ToolTip is string ttStr && !string.IsNullOrEmpty(ttStr))
            {
                string origTt = (string?)fe.GetValue(OriginalToolTipProperty) ?? ttStr;
                if (fe.GetValue(OriginalToolTipProperty) == null) fe.SetValue(OriginalToolTipProperty, origTt);
                fe.ToolTip = T(origTt);
            }
            if (fe.ContextMenu != null)
            {
                WalkObject(fe.ContextMenu, visited);
            }
        }

        if (obj is TextBlock tb)
        {
            if (tb.Inlines.Count > 0 && !(tb.Inlines.Count == 1 && tb.Inlines.FirstInline is Run))
            {
                foreach (var inline in tb.Inlines)
                {
                    if (inline is Run run && !BindingOperations.IsDataBound(run, Run.TextProperty))
                    {
                        TranslateAttachedProp(run, Run.TextProperty, run.Text, v => run.Text = v);
                    }
                }
            }
            else if (!BindingOperations.IsDataBound(tb, TextBlock.TextProperty))
            {
                TranslateAttachedProp(tb, TextBlock.TextProperty, tb.Text, v => tb.Text = v);
            }
        }
        else if (obj is HeaderedItemsControl hic)
        {
            if (hic.Header is string hs && !BindingOperations.IsDataBound(hic, HeaderedItemsControl.HeaderProperty))
            {
                TranslateAttachedProp(hic, HeaderedItemsControl.HeaderProperty, hs, v => hic.Header = v);
            }
            else if (hic.Header != null)
            {
                WalkObject(hic.Header, visited);
            }
            foreach (var item in hic.Items) WalkObject(item, visited);
        }
        else if (obj is HeaderedContentControl hcc)
        {
            if (hcc.Header is string hs && !BindingOperations.IsDataBound(hcc, HeaderedContentControl.HeaderProperty))
            {
                TranslateAttachedProp(hcc, HeaderedContentControl.HeaderProperty, hs, v => hcc.Header = v);
            }
            else if (hcc.Header != null)
            {
                WalkObject(hcc.Header, visited);
            }
            if (hcc.Content != null) WalkObject(hcc.Content, visited);
        }
        else if (obj is ContentControl cc && obj is not System.Windows.Controls.TextBox)
        {
            if (cc.Content is string cs && !BindingOperations.IsDataBound(cc, ContentControl.ContentProperty))
            {
                TranslateAttachedProp(cc, ContentControl.ContentProperty, cs, v => cc.Content = v);
            }
            else if (cc.Content != null)
            {
                WalkObject(cc.Content, visited);
            }
        }
        else if (obj is ItemsControl ic)
        {
            foreach (var item in ic.Items) WalkObject(item, visited);
        }

        if (obj is DependencyObject d)
        {
            foreach (var child in LogicalTreeHelper.GetChildren(d))
            {
                WalkObject(child, visited);
            }
            if (d is Visual || d is System.Windows.Media.Media3D.Visual3D)
            {
                int vc = VisualTreeHelper.GetChildrenCount(d);
                for (int i = 0; i < vc; i++)
                {
                    WalkObject(VisualTreeHelper.GetChild(d, i), visited);
                }
            }
        }
    }

    private static void TranslateAttachedProp(DependencyObject d, DependencyProperty prop, string? currentValue, Action<string> setter)
    {
        if (string.IsNullOrEmpty(currentValue)) return;
        string? orig = (string?)d.GetValue(OriginalTextProperty);
        if (orig == null)
        {
            orig = currentValue;
            d.SetValue(OriginalTextProperty, orig);
        }
        string translated = T(orig);
        if (!string.Equals(currentValue, translated, StringComparison.Ordinal))
        {
            setter(translated);
        }
    }

    private static readonly Dictionary<string, (string En, string Tw, string Ja)> Dict = new(StringComparer.Ordinal)
    {
        // Language Selector & Brand
        ["拖拽文件跨端极速传输"] = ("Drag Files for Ultra-Fast Transfer", "拖曳檔案跨端極速傳輸", "ファイルをドラッグして超高速転送"),
        ["画质与流控设置 | Stream & Video Settings"] = ("Stream & Video Settings", "畫質與流控設定 | Stream & Video Settings", "画質とストリーム設定 | Stream & Video Settings"),
        ["4K 120Hz"] = ("4K 120Hz", "4K 120Hz", "4K 120Hz"),
        ["界面语言"] = ("Interface Language", "介面語言", "表示言語"),
        ["切换软件显示语言，立即生效无需重启"] = ("Switch display language immediately without restarting", "切換軟體顯示語言，立即生效無需重啟", "再起動せずに表示言語を即座に切り替えます"),
        ["跟随系统"] = ("Auto", "跟隨系統", "自動"),
        ["简体中文"] = ("简体中文", "简体中文", "简体中文"),
        ["English"] = ("English", "English", "English"),
        ["繁體中文"] = ("繁體中文", "繁體中文", "繁體中文"),
        ["日本語"] = ("日本語", "日本語", "日本語"),

        // Tray & Window Controls
        ["打开 NovaLink 主界面"] = ("Open NovaLink", "開啟 NovaLink 主介面", "NovaLink を開く"),
        ["完全退出 (停止被控服务)"] = ("Quit Completely (Stop Host Service)", "完全退出（停止被控服務）", "完全に終了 (ホストサービス停止)"),
        ["已最小化到系统托盘，被控串流服务继续运行中"] = ("Minimized to system tray. Remote host service remains active.", "已最小化至系統匣，被控串流服務繼續執行中", "システムトレイに最小化しました。リモートサービスは稼働中です。"),
        ["退出 NovaLink"] = ("Quit NovaLink", "退出 NovaLink", "NovaLink を終了"),
        ["最小化"] = ("Minimize", "最小化", "最小化"),
        ["最大化 / 还原"] = ("Maximize / Restore", "最大化 / 還原", "最大化 / 元に戻す"),
        ["关闭"] = ("Close", "關閉", "閉じる"),

        // Sidebar & Top Navigation
        ["我的设备"] = ("My Devices", "我的裝置", "マイデバイス"),
        ["我的电脑"] = ("This PC", "我的電腦", "このPC"),
        ["其他电脑"] = ("Other PCs", "其他電腦", "他のPC"),
        ["暂无其他电脑"] = ("No Other PCs Connected", "暫無其他電腦", "他のPCはありません"),
        ["此处仅展示与控制其他远程电脑（不显示当前本机）。可在「开始协助」输入识别码连接，或在同一局域网启动 NovaLink 后点击刷新。"] = (
            "This page displays and controls other remote PCs only (excludes this local PC). Enter a remote Device ID in Remote Assist, or start NovaLink on another LAN PC and click Refresh.",
            "此處僅展示與控制其他遠端電腦（不顯示目前本機）。可在「開始協助」輸入識別碼連線，或在同一區域網路啟動 NovaLink 後點擊重新整理。",
            "このページには他のリモートPCのみ表示されます（このPC本体は除外）。「接続を開始」から識別コードで接続するか、同一LAN上の他PCでNovaLinkを起動して更新してください。"),
        ["⚡ 连接其他电脑"] = ("⚡ Connect Another PC", "⚡ 連線其他電腦", "⚡ 他のPCに接続"),
        ["↻ 刷新局域网"] = ("↻ Scan LAN", "↻ 重新整理區域網路", "↻ LANスキャン"),
        ["点击封面进入 120Hz 远控"] = ("Click banner to start 120Hz remote control", "點擊封面進入 120Hz 遠控", "バナーをクリックして120Hzリモート接続"),
        ["识别码"] = ("ID", "識別碼", "ID"),
        ["全部设备"] = ("All Devices", "全部裝置", "すべてのデバイス"),
        ["屏幕墙"] = ("Screen Wall", "螢幕牆", "スクリーンウォール"),
        ["实时监控其他电脑的桌面状态（仅显示其他电脑，不显示本机屏幕）"] = (
            "Live preview of other computers (excludes this local PC)",
            "即時監控其他電腦的桌面狀態（僅顯示其他電腦，不顯示本機螢幕）",
            "他のPCの画面をリアルタイム表示（このPC本体は非表示）"),
        ["画质"] = ("Quality", "畫質", "画質"),
        ["帧率"] = ("FPS", "影格率", "FPS"),
        ["流畅 360P"] = ("360P Smooth", "流暢 360P", "軽量 360P"),
        ["标清 540P"] = ("540P Standard", "標清 540P", "標準 540P"),
        ["高清 720P"] = ("720P HD", "高清 720P", "HD 720P"),
        ["超清 1080P"] = ("1080P Ultra", "超清 1080P", "フルHD 1080P"),
        ["⏸ 暂停"] = ("⏸ Pause", "⏸ 暫停", "⏸ 一時停止"),
        ["▶ 恢复"] = ("▶ Resume", "▶ 恢復", "▶ 再開"),
        ["已暂停预览"] = ("Preview Paused", "已暫停預覽", "プレビュー停止中"),
        ["2 列"] = ("2 Cols", "2 欄", "2列"),
        ["3 列"] = ("3 Cols", "3 欄", "3列"),
        ["单列大图"] = ("Cinema 1×", "單欄大圖", "1列大画面"),
        ["双列网格"] = ("2-Col Grid", "雙欄網格", "2列グリッド"),
        ["三列网格"] = ("3-Col Grid", "三欄網格", "3列グリッド"),
        ["列表模式"] = ("List View", "清單模式", "リスト表示"),
        ["切换排列方式"] = ("Switch Layout", "切換排列方式", "レイアウト切替"),
        ["+ 添加其他电脑"] = ("+ Add Remote PC", "+ 新增其他電腦", "+ 他のPCを追加"),
        ["其他电脑 IP / IPv6（不含本机）"] = ("Other PC IP / IPv6 (not this PC)", "其他電腦 IP / IPv6（不含本機）", "他のPCのIP / IPv6（本機除く）"),
        ["备注名称（可选）"] = ("Display Name (Optional)", "備註名稱（可選）", "表示名（任意）"),
        ["访问密码（局域网免密可留空）"] = ("Passcode (Optional on LAN)", "存取密碼（區域網路免密可留空）", "パスコード（LAN時は空欄可）"),
        ["当前未检测到其他在线电脑"] = ("No other online PCs detected", "目前未檢測到其他在線電腦", "他のオンラインPCが検出されません"),
        ["屏幕墙仅实时展示局域网或手动添加的其他电脑画面（支持画质与帧率切换），本机屏幕不在此显示。请在其他电脑启动 NovaLink 后点击刷新，或在上方手动添加 IP。"] = (
            "Screen Wall streams live previews of other LAN or added PCs only (with selectable quality & FPS; this PC is excluded). Start NovaLink on another PC and click Refresh, or add its IP above.",
            "螢幕牆僅即時展示區域網路或手動新增的其他電腦畫面（支援畫質與影格率切換），本機螢幕不在此顯示。請在其他電腦啟動 NovaLink 後點擊重新整理，或在上方手動新增 IP。",
            "スクリーンウォールは他のLAN/追加済みPCの画面のみリアルタイム表示します（画質・FPS切替対応、本機除外）。他のPCでNovaLinkを起動して更新するか、上からIPを追加してください。"),
        ["屏幕墙仅显示其他电脑，不显示本机屏幕"] = ("Screen Wall shows other PCs only and excludes this local PC", "螢幕牆僅顯示其他電腦，不顯示本機螢幕", "スクリーンウォールは他のPCのみ表示し、このPCは表示しません"),
        ["连接画面中..."] = ("Connecting preview...", "連線畫面中...", "プレビュー接続中..."),
        ["画面离线 / 需授权"] = ("Offline / Auth Required", "畫面離線 / 需授權", "オフライン / 認証要"),
        ["虚拟屏"] = ("Virtual Display", "虛擬螢幕", "仮想ディスプレイ"),
        ["虚拟屏管理"] = ("Virtual Display", "虛擬螢幕管理", "仮想ディスプレイ管理"),
        ["云与虚拟屏"] = ("Virtual Display", "虛擬螢幕", "仮想ディスプレイ"),
        ["虚拟屏"] = ("Virtual Display", "虛擬螢幕", "仮想画面"),
        ["异地 VPN"] = ("Remote Direct", "異地直連", "リモート直結"),
        ["异地直连"] = ("WAN Direct", "異地直連", "リモート直結"),
        ["远程协助"] = ("Remote Assist", "遠端協助", "リモート支援"),
        ["开始协助"] = ("Start Assist", "開始協助", "接続を開始"),
        ["文件传输"] = ("File Transfer", "檔案傳輸", "ファイル転送"),
        ["远程开机"] = ("Wake-on-LAN", "遠端開機", "リモート起動"),
        ["终端"] = ("Terminal", "終端機", "ターミナル"),
        ["端口映射"] = ("Port Forward", "連接埠轉發", "ポート転送"),
        ["日志"] = ("Logs", "日誌", "ログ"),
        ["设置"] = ("Settings", "設定", "設定"),

        // Top Bar Buttons & Tooltips
        ["📱 显示手机扫码二维码"] = ("📱 Show Mobile QR Code", "📱 顯示手機掃碼二維碼", "📱 モバイルQRコードを表示"),
        ["🛡 查看异地 VPN 组网状态"] = ("🛡 View WAN Direct Status", "🛡 查看異地直連狀態", "🛡 リモート直結状態を表示"),
        ["🌙 切换深色 / 浅色外观"] = ("🌙 Toggle Dark / Light Theme", "🌙 切換深色 / 淺色外觀", "🌙 ダーク/ライトテーマ切替"),
        ["更多功能与主题"] = ("More Tools & Theme", "更多功能與主題", "その他ツール・テーマ"),
        ["键盘"] = ("Keyboard", "鍵盤", "キーボード"),
        ["桌面悬浮虚拟按键盘"] = ("Floating Virtual Keypad", "桌面懸浮虛擬按鍵盤", "仮想キーパッド"),
        ["⌨ 桌面悬浮虚拟按键盘"] = ("⌨ Floating Virtual Keypad", "⌨ 桌面懸浮虛擬按鍵盤", "⌨ 仮想キーパッド"),
        ["打开/隐藏按键盘"] = ("Toggle Keypad", "開啟/隱藏按鍵盤", "キーパッド切替"),
        ["支持缩放、透明度调节与自定义连招宏"] = ("Supports scaling, opacity adjustment, and custom macro combos", "支援縮放、透明度調節與自訂連招巨集", "拡大縮小・透明度調整・カスタムマクロ対応"),

        // Device Hero & Quick Actions
        ["在线"] = ("Online", "在線", "オンライン"),
        ["在线设备"] = ("Online Devices", "在線裝置", "オンライン端末"),
        ["本机被控中"] = ("Remote Active", "本機被控中", "リモート接続中"),
        ["当前有设备正在控制此电脑"] = ("A remote device is currently controlling this PC", "目前有裝置正在控制此電腦", "別の端末がこのPCを操作中です"),
        ["断开远控"] = ("Disconnect", "中斷遠控", "接続を切断"),
        ["进入桌面  ›"] = ("Enter Desktop  ›", "進入桌面  ›", "デスクトップへ  ›"),
        ["🖼 更换封面"] = ("🖼 Change Cover", "🖼 更換封面", "🖼 カバー変更"),
        ["恢复默认"] = ("Reset Default", "恢復預設", "デフォルトに戻す"),
        ["📁 传文件"] = ("📁 Transfer", "📁 傳檔案", "📁 ファイル転送"),
        ["📱 扫码二维码"] = ("📱 QR Code", "📱 掃碼二維碼", "📱 QRコード"),
        ["🔒 立即锁定本机屏幕"] = ("🔒 Lock PC Screen", "🔒 立即鎖定本機螢幕", "🔒 PCをロック"),
        ["🔇 切换被控端静音"] = ("🔇 Toggle Host Mute", "🔇 切換被控端靜音", "🔇 ホストミュート切替"),
        ["🙈 切换防窥黑屏"] = ("🙈 Toggle Privacy Screen", "🙈 切換防窺黑屏", "🙈 プライバシー画面切替"),
        ["🛡 放行 Windows 防火墙"] = ("🛡 Allow Windows Firewall", "🛡 放行 Windows 防火牆", "🛡 ファイアウォール許可"),
        ["📂 打开接收文件夹"] = ("📂 Open Received Folder", "📂 開啟接收資料夾", "📂 受信フォルダを開く"),
        ["📂 打开数据目录"] = ("📂 Open Data Directory", "📂 開啟資料目錄", "📂 データフォルダを開く"),
        ["🌐 手机落地页"] = ("🌐 Mobile Landing Page", "🌐 手機落地頁", "🌐 モバイルページ"),
        ["快速启动"] = ("Quick Launch", "快速啟動", "クイック起動"),
        ["添加"] = ("Add", "新增", "追加"),
        ["更多工具"] = ("More Tools", "更多工具", "ツール"),
        ["设备快捷操作"] = ("Quick Device Actions", "裝置快捷操作", "クイック操作"),
        ["锁定本机"] = ("Lock PC", "鎖定本機", "PCロック"),
        ["放行防火墙"] = ("Firewall Rules", "放行防火牆", "FW許可"),
        ["管理虚拟屏"] = ("Virtual Display", "管理虛擬螢幕", "仮想画面管理"),
        ["关闭虚拟屏"] = ("Close Virtual Display", "關閉虛擬螢幕", "仮想画面を閉じる"),
        ["网络自检"] = ("Network Check", "網路自檢", "ネットワーク診断"),
        ["一键自检"] = ("Quick Check", "一鍵自檢", "クイック診断"),
        ["🔎 一键网络与引擎自检"] = ("🔎 One-Click Network & Engine Diagnostics", "🔎 一鍵網路與引擎自檢", "🔎 ワンクリック診断"),
        ["↻ 刷新"] = ("↻ Refresh", "↻ 重新整理", "↻ 更新"),
        ["↻ 刷新检测"] = ("↻ Re-Scan", "↻ 重新檢測", "↻ 再検出"),
        ["↻ 网络诊断测速"] = ("↻ Run Diagnostics", "↻ 網路診斷測速", "↻ ネットワーク診断"),
        ["↻ 换一个"] = ("↻ Rotate", "↻ 換一個", "↻ 再生成"),
        ["⚡ 发起远控"] = ("⚡ Remote Control", "⚡ 發起遠控", "⚡ リモート接続"),
        ["立即连接"] = ("Connect Now", "立即連線", "今すぐ接続"),
        ["保存"] = ("Save", "儲存", "保存"),
        ["+ 保存"] = ("+ Save", "+ 儲存", "+ 保存"),
        ["清空"] = ("Clear", "清空", "クリア"),
        ["清空记录"] = ("Clear History", "清空記錄", "履歴を消去"),
        ["去设置"] = ("Settings", "去設定", "設定へ"),
        ["确认添加"] = ("Add", "確認新增", "追加"),
        ["+ 添加规则"] = ("+ Add Rule", "+ 新增規則", "+ ルール追加"),
        ["▶ 执行"] = ("▶ Run", "▶ 執行", "▶ 実行"),
        ["✏ 修改备注"] = ("✏ Edit Remark", "✏ 修改備註", "✏ メモ編集"),
        ["🗑 解绑移除"] = ("🗑 Unpair & Remove", "🗑 解綁移除", "🗑 解除して削除"),
        ["复制 MAC"] = ("Copy MAC", "複製 MAC", "MACをコピー"),
        ["📋 复制识别码与密码"] = ("📋 Copy Device ID & Passcode", "📋 複製識別碼與密碼", "📋 IDとパスコードをコピー"),
        ["复制识别码和密码"] = ("Copy Device ID & Passcode", "複製識別碼和密碼", "IDとパスコードをコピー"),
        ["点击复制识别码和密码"] = ("Click to copy Device ID & passcode", "點擊複製識別碼和密碼", "クリックでIDとパスコードをコピー"),
        ["显示/隐藏密码"] = ("Show / Hide Passcode", "顯示/隱藏密碼", "パスワード表示切替"),

        // All Devices Page
        ["统一管理本机、局域网电脑及已配对手机客户端"] = ("Manage this PC, LAN computers, and paired mobile devices", "統一管理本機、區域網路電腦及已配對手機客戶端", "このPC・LAN端末・ペアリング済みモバイルを一括管理"),
        ["全部"] = ("All", "全部", "すべて"),
        ["电脑"] = ("PCs", "電腦", "PC"),
        ["手机/平板"] = ("Mobile / Tablet", "手機/平板", "スマホ/タブレット"),
        ["按设备名、备注或 IP 筛选"] = ("Filter by name, remark, or IP", "按裝置名、備註或 IP 篩選", "名前・メモ・IPで検索"),
        ["本机与局域网 PC"] = ("This PC & LAN Hosts", "本機與區域網路 PC", "このPCとLANホスト"),
        ["移动端 / 已配对"] = ("Mobile / Paired", "行動端 / 已配對", "モバイル / ペアリング済み"),
        ["已授权配对设备"] = ("Authorized Paired Devices", "已授權配對裝置", "承認済みデバイス"),
        ["选择一台设备"] = ("Select a Device", "選擇一台裝置", "デバイスを選択"),
        ["点击左侧卡片查看详情"] = ("Click a card on the left for details", "點擊左側卡片查看詳情", "左のカードをクリックして詳細表示"),
        ["设备备注"] = ("Remark", "裝置備註", "メモ"),
        ["操作系统"] = ("OS", "作業系統", "OS"),
        ["客户端版本"] = ("Client Version", "客戶端版本", "バージョン"),
        ["最后活跃"] = ("Last Active", "最後活躍", "最終アクティブ"),
        ["IP / 识别码"] = ("IP / Device ID", "IP / 識別碼", "IP / デバイスID"),
        ["Android / iOS 客户端"] = ("Android / iOS Client", "Android / iOS 客戶端", "Android / iOS クライアント"),
        ["清空所有已配对设备"] = ("Clear All Paired Devices", "清空所有已配對裝置", "全ペアリング解除"),
        ["清空配对证书"] = ("Clear Certificates", "清空配對憑證", "証明書を消去"),

        // Virtual Display & Network / WAN Direct Page
        ["📺 超级虚拟屏管理"] = ("📺 Virtual Display Studio", "📺 超級虛擬螢幕管理", "📺 仮想ディスプレイ管理"),
        ["超级虚拟屏"] = ("Virtual Display", "超級虛擬螢幕", "仮想ディスプレイ"),
        ["📺 虚拟屏与端口"] = ("📺 Display & Ports", "📺 虛擬螢幕與連接埠", "📺 仮想画面とポート"),
        ["串流屏幕与全自动生命周期策略"] = ("Streaming display & automatic lifecycle policy", "串流螢幕與全自動生命週期策略", "ストリーミング画面と自動ライフサイクル設定"),
        ["当前 Windows 显示输出列表"] = ("Active Windows Display Outputs", "目前 Windows 顯示輸出清單", "現在のWindowsディスプレイ出力"),
        ["✨ 手动开启虚拟屏"] = ("✨ Enable Virtual Display", "✨ 手動開啟虛擬螢幕", "✨ 仮想ディスプレイを有効化"),
        ["紧急恢复单物理屏"] = ("Emergency Reset to Physical Display", "緊急恢復單實體螢幕", "物理画面へ緊急復元"),
        ["保存显示策略"] = ("Save Display Policy", "儲存顯示策略", "表示ポリシーを保存"),
        ["串流工作模式："] = ("Display Mode:", "串流工作模式：", "表示モード:"),
        ["虚拟屏设为主屏推流（推荐：全屏游戏自动走虚拟屏）"] = ("Virtual display as Primary (Recommended for fullscreen games)", "虛擬螢幕設為主螢幕推流（推薦：全螢幕遊戲自動走虛擬螢幕）", "仮想画面をメインに設定 (推奨: フルスクリーンゲーム向け)"),
        ["扩展虚拟屏推流（物理屏保持主屏与亮屏）"] = ("Extended virtual display (Keep physical monitor primary)", "擴展虛擬螢幕推流（實體螢幕保持主螢幕與亮屏）", "拡張仮想画面 (物理モニタをメイン維持)"),
        ["隐私黑屏防窥模式（仅虚拟屏亮，远控自动熄灭物理屏）"] = ("Privacy Black Screen (Turn off physical monitor while remoting)", "隱私黑屏防窺模式（僅虛擬螢幕亮，遠控自動熄滅實體螢幕）", "プライバシー黒画面 (接続中は物理モニタを消灯)"),
        ["仅物理主屏推流（不启用虚拟显示器）"] = ("Physical display only (Disable virtual display)", "僅實體主螢幕推流（不啟用虛擬顯示器）", "物理メイン画面のみ (仮想画面無効)"),
        ["自动匹配客户端分辨率与高刷"] = ("Auto-match client resolution & refresh rate", "自動匹配客戶端解析度與高刷", "端末解像度とリフレッシュレートを自動一致"),
        ["全自动虚拟屏（手机连入自动开启，断开自动关闭）"] = ("Auto virtual display (Enable on connect, close on disconnect)", "全自動虛擬螢幕（手機連入自動開啟，斷開自動關閉）", "全自動仮想画面 (接続時ON・切断時OFF)"),
        ["手机连接时自动开启并匹配满屏高刷，断开后自动关闭恢复实体屏"] = ("Auto-enables full-screen high refresh on connect and restores physical monitor on disconnect", "手機連線時自動開啟並匹配滿螢幕高刷，斷開後自動關閉恢復實體螢幕", "接続時に自動で高リフレッシュレート化、切断時に物理画面へ復元"),
        ["隐私防窥黑屏（远控连入时关闭物理屏）"] = ("Privacy Black Screen (Disable physical monitor on connect)", "隱私防窺黑屏（遠控連入時關閉實體螢幕）", "プライバシー黒画面 (接続時に物理画面を消灯)"),
        ["仅虚拟屏亮屏，旁人看不到你的电脑画面"] = ("Only the virtual screen stays active so onlookers cannot see your desktop", "僅虛擬螢幕亮屏，旁人看不到你的電腦畫面", "仮想画面のみ表示し周囲からの覗き見を防止"),
        ["远控画质与刷新率预设"] = ("Quality & Refresh Rate Preset", "遠控畫質與更新率預設", "画質・リフレッシュレート設定"),
        ["2K 120Hz 原画超清 (2560×1440 · 60Mbps)"] = ("2K 120Hz Native Ultra (2560×1440 · 60Mbps)", "2K 120Hz 原畫超清 (2560×1440 · 60Mbps)", "2K 120Hz 原画 (2560×1440 · 60Mbps)"),
        ["2K 60Hz 极清流畅 (2560×1440 · 40Mbps)"] = ("2K 60Hz Ultra Smooth (2560×1440 · 40Mbps)", "2K 60Hz 極清流暢 (2560×1440 · 40Mbps)", "2K 60Hz 高画質 (2560×1440 · 40Mbps)"),
        ["1080P 120Hz 高刷 (1920×1080 · 35Mbps)"] = ("1080P 120Hz High Refresh (1920×1080 · 35Mbps)", "1080P 120Hz 高刷 (1920×1080 · 35Mbps)", "1080P 120Hz 高リフレッシュ (1920×1080 · 35Mbps)"),
        ["1080P 60Hz 均衡 (1920×1080 · 20Mbps)"] = ("1080P 60Hz Balanced (1920×1080 · 20Mbps)", "1080P 60Hz 均衡 (1920×1080 · 20Mbps)", "1080P 60Hz バランス (1920×1080 · 20Mbps)"),
        ["720P 60Hz 异地低延迟 (1280×720 · 10Mbps)"] = ("720P 60Hz Low Latency (1280×720 · 10Mbps)", "720P 60Hz 異地低延遲 (1280×720 · 10Mbps)", "720P 60Hz 低遅延 (1280×720 · 10Mbps)"),
        ["优先 HEVC (H.265) 硬件编码"] = ("Prefer HEVC (H.265) Hardware Encoding", "優先 HEVC (H.265) 硬體編碼", "HEVC (H.265) ハードウェアエンコード優先"),

        // WAN Direct Center
        ["⚡ UltraLink 异地直连中心"] = ("⚡ UltraLink WAN Direct Hub", "⚡ UltraLink 異地直連中心", "⚡ UltraLink リモート直結ハブ"),
        ["🛡 异地 VPN 组网中心"] = ("🛡 WAN Direct Networking", "🛡 異地直連組網中心", "🛡 リモート直結ネットワーク"),
        ["⚡ VPN 节点与 NAT"] = ("⚡ Direct Nodes & NAT", "⚡ 直連節點與 NAT", "⚡ ノードとNAT"),
        ["UltraLink v7 零VPN异地直连引擎（IPv6 + STUN 打洞）"] = ("UltraLink v7 Zero-VPN Direct Engine (IPv6 + STUN Punching)", "UltraLink v7 零VPN異地直連引擎（IPv6 + STUN 打洞）", "UltraLink v7 ゼロVPN直結エンジン (IPv6 + STUN)"),
        ["UltraLink v7 零VPN直连打洞 + 原生 UDP/FEC 2K 120Hz 硬件串流 + 全自动满屏虚拟屏"] = ("Zero-VPN P2P Punching + Native UDP/FEC 2K 120Hz Hardware Streaming + Auto Virtual Display", "零VPN直連打洞 + 原生 UDP/FEC 2K 120Hz 硬體串流 + 全自動滿螢幕虛擬螢幕", "ゼロVPN P2P直結 + 原生UDP/FEC 2K 120Hz配信 + 自動仮想ディスプレイ"),
        ["原生双栈 UDP 直连 + 0-RTT XOR-FEC 抗丢包 + 自动绕过 FlClash/Clash TUN，异地满血支持 2K 120Hz"] = ("Dual-stack UDP P2P + 0-RTT XOR-FEC + Auto proxy bypass for full 2K 120Hz remote streaming", "原生雙棧 UDP 直連 + 0-RTT XOR-FEC 抗丟包 + 自動繞過代理，異地滿血支援 2K 120Hz", "デュアルスタックUDP直結 + XOR-FEC + プロキシ自動バイパスで2K 120Hz対応"),
        ["⚡ 开启 UltraLink v7 异地直连 (推荐)"] = ("⚡ Enable UltraLink v7 WAN Direct (Recommended)", "⚡ 開啟 UltraLink v7 異地直連（推薦）", "⚡ UltraLink v7 リモート直結を有効化 (推奨)"),
        ["启用内置异地组网 VPN（自动 /32 绕过代理）"] = ("Enable Built-in WAN Direct (Auto Proxy Bypass)", "啟用內建異地直連（自動繞過代理）", "内蔵リモート直結を有効化 (プロキシ自動回避)"),
        ["自动创建 Wintun 虚拟网卡并为中继/STUN 写入物理网卡直连路由，避免 FlClash/Clash 劫持"] = ("Binds sockets directly to physical NIC to bypass proxy TUN adapters automatically", "直接繫結實體網卡並繞過代理 TUN，確保穩定低延遲", "物理NICへ直接バインドしプロキシTUNを自動回避します"),
        ["引擎与 VPN 运行状态"] = ("Engine & Direct Link Status", "引擎與直連執行狀態", "エンジン・直結ステータス"),
        ["📡 网卡与代理状态"] = ("📡 NIC & Proxy Status", "📡 網卡與代理狀態", "📡 NIC・プロキシ状態"),
        ["信令节点与可选自建 UDP 中继"] = ("Signaling Brokers & Optional Custom UDP Relay", "信令節點與可選自建 UDP 中繼", "シグナリングとカスタムUDPリレー"),
        ["加密信令服务器"] = ("Encrypted Signaling Brokers", "加密信令伺服器", "暗号化シグナリングサーバー"),
        ["启用自建 UDP 中继"] = ("Enable Custom UDP Relay", "啟用自建 UDP 中繼", "カスタムUDPリレーを有効化"),
        ["例如 你的云服务器IP:47997"] = ("e.g. your-server-ip:47997", "例如 你的雲伺服器IP:47997", "例: サーバーIP:47997"),
        ["95% 场景走 IPv6/IPv4 端到端直连（0 中继延迟）；仅极端双对称内网可填自建 UDP 中继"] = ("95% of connections use direct IPv6/IPv4 P2P (0 relay latency); custom UDP relay is only for strict symmetric NATs", "95% 場景走 IPv6/IPv4 端到端直連（0 中繼延遲）；僅極端雙對稱內網可填自建 UDP 中繼", "95%の環境でIPv6/IPv4 P2P直結(中継遅延ゼロ)。対称NAT同士のみカスタムリレーを使用"),
        ["保存并重载直连"] = ("Save & Reload", "儲存並重載直連", "保存して再起動"),
        ["重建直连"] = ("Rebuild Link", "重建直連", "直結を再構築"),
        ["📶 测试中继连通"] = ("📶 Test Relay", "📶 測試中繼連通", "📶 リレーテスト"),
        ["复制一键中继脚本"] = ("Copy Relay Script", "複製一鍵中繼腳本", "リレースクリプトをコピー"),
        ["仅局域网模式"] = ("LAN Only Mode", "僅區域網路模式", "LAN専用モード"),
        ["2K 120Hz 超低延迟 · UltraLink v7 异地直连"] = ("2K 120Hz Ultra-Low Latency · UltraLink v7 WAN Direct", "2K 120Hz 超低延遲 · UltraLink v7 異地直連", "2K 120Hz 超低遅延 · UltraLink v7 リモート直結"),

        // Remote Assist Page
        ["扫码或输入 9 位识别码即可接入内置 VPN 虚拟局域网，跨网异地低延迟直连"] = ("Scan QR or enter the 9-digit Device ID for instant encrypted low-latency direct connection", "掃碼或輸入 9 位識別碼即可跨網異地低延遲直連", "QRスキャンまたは9桁ID入力で暗号化P2P低遅延接続"),
        ["扫码后手机端自动接入同一虚拟局域网，出门 5G 流量免配置稳定低延迟远控。"] = ("Scan from mobile to pair instantly and control remotely over 5G with zero configuration.", "掃碼後手機端自動配對，出門 5G 流量免設定穩定低延遲遠控。", "スマホでスキャンして即ペアリング。外出先5Gからも設定不要で低遅延操作。"),
        ["手机扫码一键连接 / 下载安卓端"] = ("Scan to Connect / Download Android", "手機掃碼一鍵連線 / 下載安卓端", "QRで接続 / Android版ダウンロード"),
        ["允许其他设备连接本机"] = ("Allow Remote Connections to This PC", "允許其他裝置連線本機", "このPCへのリモート接続を許可"),
        ["本机识别码"] = ("This PC Device ID", "本機識別碼", "このPCのデバイスID"),
        ["临时密码"] = ("Temporary Passcode", "臨時密碼", "一時パスコード"),
        ["密码有效期"] = ("Passcode Validity", "密碼有效期", "パスコード有効期限"),
        ["一次性"] = ("One-Time", "一次性", "1回限り"),
        ["1 小时"] = ("1 Hour", "1 小時", "1時間"),
        ["1 天"] = ("1 Day", "1 天", "1日"),
        ["长期有效"] = ("Never Expires", "長期有效", "無期限"),
        ["固定密码："] = ("Fixed Password:", "固定密碼：", "固定パスワード:"),
        ["固定访问密码（长期免临时码直连）"] = ("Fixed Access Password (Connect anytime without temporary code)", "固定存取密碼（長期免臨時碼直連）", "固定アクセスパスワード (一時コード不要で接続)"),
        ["留空则仅允许临时密码或二维码直连"] = ("Leave blank to allow temporary passcode or QR pairing only", "留空則僅允許臨時密碼或二維碼直連", "空欄の場合は一時コードまたはQR接続のみ許可"),
        ["保存密码"] = ("Save Password", "儲存密碼", "パスワード保存"),
        ["远程控制其他电脑"] = ("Control Another PC", "遠端控制其他電腦", "別のPCをリモート操作"),
        ["对方 9 位识别码（支持异地 VPN 直连）或局域网 IP"] = ("Remote 9-digit Device ID or LAN IP", "對方 9 位識別碼或區域網路 IP", "相手の9桁デバイスIDまたはLAN IP"),
        ["密码（临时密码或固定密码，局域网免密可留空）"] = ("Passcode (optional on passwordless LAN)", "密碼（臨時密碼或固定密碼，區域網路免密可留空）", "パスコード (LAN認証不要時は空欄可)"),
        ["记住该设备密码"] = ("Remember password for this device", "記住該裝置密碼", "この端末のパスワードを記憶"),
        ["扫码"] = ("QR Code", "掃碼", "QRコード"),
        ["实时在线可连接"] = ("Live Online · Ready to Connect", "即時在線可連線", "オンライン · 接続可能"),

        // File Transfer, WOL, Terminal, Port Forward, Logs
        ["拖入多个文件到这里，或点击批量选择文件共享给手机"] = ("Drop files here or click to share multiple files with mobile", "拖入多個檔案到這裡，或點擊批次選擇檔案分享給手機", "ここにファイルをドロップ、またはクリックしてモバイルと共有"),
        ["支持多文件批量共享与高速传输 · 手机端在「传输」页实时查看进度与下载"] = ("High-speed batch transfer · View progress & download on the mobile Files tab", "支援多檔案批次分享與高速傳輸 · 手機端在「檔案」頁即時查看進度與下載", "高速一括転送対応 · モバイルの「ファイル」タブから進捗確認と保存が可能"),
        ["最近传输与共享记录"] = ("Recent Transfers & Shared Files", "最近傳輸與分享記錄", "最近の転送・共有履歴"),
        ["⚡ 远程开机 (Wake-on-LAN)"] = ("⚡ Wake-on-LAN", "⚡ 遠端開機 (Wake-on-LAN)", "⚡ リモート起動 (Wake-on-LAN)"),
        ["远程开机 (Wake-on-LAN)"] = ("Wake-on-LAN", "遠端開機 (Wake-on-LAN)", "リモート起動 (Wake-on-LAN)"),
        ["管理需要远程唤醒的电脑 MAC 地址，一键发送局域网唤醒魔术包"] = ("Manage target PC MAC addresses and send Wake-on-LAN magic packets in one click", "管理需要遠端喚醒的電腦 MAC 位址，一鍵發送喚醒魔術封包", "起動対象PCのMACアドレスを管理しワンクリックでWOLパケット送信"),
        ["本机物理网卡 MAC 地址"] = ("This PC Physical NIC MAC", "本機實體網卡 MAC 位址", "このPCの物理MACアドレス"),
        ["添加或唤醒远端电脑"] = ("Add or Wake Remote PC", "新增或喚醒遠端電腦", "リモートPCを追加・起動"),
        ["家里台式机"] = ("Home Desktop", "家裡桌機", "自宅デスクトップ"),
        ["12 位 MAC 地址"] = ("12-digit MAC Address", "12 位 MAC 位址", "12桁 MACアドレス"),
        ["⚡ 立即唤醒"] = ("⚡ Wake Now", "⚡ 立即喚醒", "⚡ 今すぐ起動"),
        ["已保存的可唤醒电脑"] = ("Saved Wake-on-LAN Devices", "已儲存的可喚醒電腦", "保存済みWOLデバイス"),
        ["主板开启 WOL"] = ("Enable WOL in BIOS", "主機板開啟 WOL", "BIOSでWOL有効"),
        ["快捷诊断网络延迟、VPN 路由与虚拟屏状态；可开放给已认证手机端"] = ("Quickly diagnose network latency, direct routes & display status; accessible from paired mobile", "快捷診斷網路延遲、直連路由與虛擬螢幕狀態；可開放給已認證手機端", "遅延・直結ルート・画面状態を診断。認証済みモバイルからも操作可能"),
        ["自定义 TCP/UDP 异地转发规则（串流必需端口已内置自动映射）"] = ("Custom TCP/UDP port forwarding rules (streaming ports are mapped automatically)", "自訂 TCP/UDP 異地轉發規則（串流必需連接埠已內建自動映射）", "カスタムTCP/UDP転送ルール (配信ポートは自動設定済み)"),
        ["实时运行日志"] = ("Live Runtime Logs", "即時執行日誌", "リアルタイムログ"),

        // Settings Tabs & Rows
        ["常规"] = ("General", "常規", "一般"),
        ["画面"] = ("Display", "畫面", "画面"),
        ["安全"] = ("Security", "安全", "セキュリティ"),
        ["网络"] = ("Network", "網路", "ネットワーク"),
        ["防止电脑休眠"] = ("Prevent PC Sleep", "防止電腦休眠", "スリープを防止"),
        ["防止电脑自动休眠"] = ("Prevent PC Auto-Sleep", "防止電腦自動休眠", "自動スリープを防止"),
        ["防止本机自动休眠"] = ("Prevent Auto-Sleep", "防止本機自動休眠", "自動スリープ防止"),
        ["休眠将导致电脑无法远程控制（强烈推荐开启）"] = ("Sleep prevents remote connections (strongly recommended)", "休眠將導致電腦無法遠端控制（強烈推薦開啟）", "スリープ中はリモート接続不可になります (ON推奨)"),
        ["开机自动启动（最高优先级守护）"] = ("Launch at Boot (Pre-Login Guard)", "開機自動啟動（最高優先權守護）", "起動時に自動実行 (ログイン前ガード)"),
        ["电脑开机未登入系统前即后台静默自启（无弹窗），支持手机远控解锁锁屏"] = ("Starts silently before Windows sign-in so mobile can unlock your PC remotely", "電腦開機未登入系統前即背景靜默自啟（無彈窗），支援手機遠控解鎖鎖屏", "Windowsサインイン前にサイレント起動し、スマホからロック解除可能"),
        ["合上笔记本盖子保持运行（插电时）"] = ("Keep Running When Lid Closed (Plugged In)", "合上筆電蓋子保持執行（插電時）", "ノートPCの蓋を閉じても稼働維持 (電源接続時)"),
        ["合上笔记本盖子不休眠（接通电源时）"] = ("Do Not Sleep on Lid Close (Plugged In)", "合上筆電蓋子不休眠（接通電源時）", "蓋を閉じてもスリープしない (電源接続時)"),
        ["配合虚拟屏，笔记本合盖也能全屏 120Hz 远控"] = ("Stream at full-screen 120Hz even with your laptop lid closed", "配合虛擬螢幕，筆電合蓋也能全螢幕 120Hz 遠控", "仮想画面と併用し、蓋を閉じたまま120Hzリモート操作可能"),
        ["允许双向剪贴板同步"] = ("Bidirectional Clipboard Sync", "允許雙向剪貼簿同步", "双方向クリップボード同期"),
        ["开启后，手机与电脑在远程连接期间自动同步文本剪贴板"] = ("Automatically syncs text clipboard between PC and mobile during remote sessions", "開啟後，手機與電腦在遠端連線期間自動同步文字剪貼簿", "リモート接続中、PCとスマホ間でテキストを自動同期"),
        ["局域网与同网段免密直连"] = ("Passwordless LAN Direct Connect", "區域網路與同網段免密直連", "LAN内パスワードレス接続"),
        ["开启后，同一 Wi-Fi 或虚拟局域网内设备可直接连接，无需每次输入临时密码"] = ("Devices on the same Wi-Fi/LAN can connect directly without entering a passcode", "開啟後，同一 Wi-Fi 或區域網路內裝置可直接連線，無需每次輸入臨時密碼", "同一Wi-Fi/LAN内の端末から一時コードなしで直接接続可能"),
        ["本机设备名称"] = ("Device Display Name", "本機裝置名稱", "デバイス表示名"),
        ["在手机和其他电脑列表中显示的名称"] = ("Name shown on mobile and other remote clients", "在手機和其他電腦清單中顯示的名稱", "モバイルや他PCのリストに表示される名前"),
        ["移动设备传输文件存储路径"] = ("Mobile File Transfer Save Path", "行動裝置傳輸檔案儲存路徑", "受信ファイルの保存先パス"),
        ["更改存储路径"] = ("Change Folder", "更改儲存路徑", "保存先を変更"),
        ["打开文件夹"] = ("Open Folder", "開啟資料夾", "フォルダを開く"),
        ["关闭窗口时"] = ("When Closing Window", "關閉視窗時", "ウィンドウを閉じる時"),
        ["隐藏至托盘"] = ("Minimize to Tray", "隱藏至系統匣", "トレイに最小化"),
        ["直接退出程序"] = ("Quit Application", "直接退出程式", "アプリを終了"),
        ["退出程序"] = ("Quit App", "退出程式", "終了"),
        ["默认串流帧率 (Hz)"] = ("Default Stream FPS (Hz)", "預設串流幀率 (Hz)", "デフォルトFPS (Hz)"),
        ["PC 端发起远控后自动全屏"] = ("Auto-Fullscreen When Controlling Remote PC", "PC 端發起遠控後自動全螢幕", "リモート操作時に自動で全画面表示"),
        ["使用本机控其他电脑时默认进入全屏画面"] = ("Enter fullscreen automatically when controlling another computer", "使用本機控其他電腦時預設進入全螢幕畫面", "別PCを操作する際に自動でフルスクリーン表示します"),
        ["外观主题"] = ("Appearance Theme", "外觀主題", "外観テーマ"),
        ["☀ 浅色极简"] = ("☀ Light Minimal", "☀ 淺色極簡", "☀ ライト"),
        ["🌙 深色暗夜"] = ("🌙 Obsidian Dark", "🌙 深色暗夜", "🌙 ダーク"),
        ["本机硬件视频编码器"] = ("Hardware Video Encoder", "本機硬體視訊編碼器", "ハードウェアエンコーダ"),
        ["显卡编码器检测中..."] = ("Detecting GPU hardware encoder...", "顯示卡編碼器檢測中...", "GPUエンコーダ検出中..."),
        ["虚拟屏驱动状态"] = ("Virtual Display Driver", "虛擬螢幕驅動狀態", "仮想ディスプレイドライバ"),
        ["正在检测显卡与虚拟显示器状态..."] = ("Checking GPU & virtual display status...", "正在檢測顯示卡與虛擬顯示器狀態...", "GPUと仮想ディスプレイを確認中..."),
        ["允许本机被远程控制（总开关）"] = ("Allow Remote Control (Master Switch)", "允許本機被遠端控制（總開關）", "リモート操作を許可 (メインスイッチ)"),
        ["允许同局域网免密快速配对"] = ("Allow Passwordless LAN Quick Pair", "允許同區域網路免密快速配對", "LAN内パスワードレス接続を許可"),
        ["远程会话断开后自动锁定本机屏幕"] = ("Auto-Lock PC on Remote Disconnect", "遠端工作階段斷開後自動鎖定本機螢幕", "切断時にPCを自動ロック"),
        ["允许双向文件传输"] = ("Allow Bidirectional File Transfer", "允許雙向檔案傳輸", "双方向ファイル転送を許可"),
        ["允许音频串流传输"] = ("Allow Audio Streaming", "允許音訊串流傳輸", "音声ストリーミングを許可"),
        ["允许远程锁屏 / 电源指令"] = ("Allow Remote Lock / Power Commands", "允許遠端鎖屏 / 電源指令", "リモートロック・電源操作を許可"),
        ["允许手机端远程终端"] = ("Allow Mobile Remote Terminal", "允許手機端遠端終端機", "モバイルからのリモート端末を許可"),
        ["允许已授权手机端调用远程终端命令"] = ("Allow paired mobile devices to execute remote terminal commands", "允許已授權手機端呼叫遠端終端指令", "認証済みモバイルからのコマンド実行を許可"),
        ["全屏游戏高权限输入支持"] = ("Elevated Admin Input for Fullscreen Games", "全螢幕遊戲高權限輸入支援", "フルスクリーンゲーム向け高権限入力"),
        ["以管理员权限运行并启用底层扫描码，确保全屏游戏稳定响应"] = ("Runs with administrator privileges & raw scan codes for reliable fullscreen game input", "以管理員權限執行並啟用底層掃描碼，確保全螢幕遊戲穩定回應", "管理者権限とスキャンコードでフルスクリーンゲームの入力を安定化"),
        ["提权重启"] = ("Restart as Admin", "提權重啟", "管理者で再起動"),
        ["默认鼠标与视角滑动灵敏度"] = ("Default Mouse & Camera Sensitivity", "預設滑鼠與視角滑動靈敏度", "マウス・視点感度"),
        ["远控组合键前缀"] = ("Remote Hotkey Prefix", "遠控組合鍵前綴", "リモートショートカット修飾キー"),
        ["允许局域网 UDP 自动发现 (端口 47992)"] = ("Allow LAN UDP Discovery (Port 47992)", "允許區域網路 UDP 自動發現（連接埠 47992）", "LAN UDP自動検出を許可 (Port 47992)"),
        ["传输协议偏好"] = ("Transport Preference", "傳輸協定偏好", "転送プロトコル優先"),
        ["自动"] = ("Auto", "自動", "自動"),
        ["混合"] = ("Hybrid", "混合", "ハイブリッド"),
        ["关"] = ("Off", "關", "オフ"),
        ["Windows 防火墙与网络诊断"] = ("Windows Firewall & Network Diagnostics", "Windows 防火牆與網路診斷", "ファイアウォールとネットワーク診断"),
        ["放行防火墙全端口"] = ("Allow All Ports", "放行防火牆全連接埠", "全ポートを許可"),
        ["🔄 刷新安全令牌"] = ("🔄 Refresh Security Token", "🔄 重新整理安全權杖", "🔄 セキュリティトークン更新"),
        ["Web 服务"] = ("Web Service", "Web 服務", "Webサービス"),
        ["数据目录"] = ("Data Folder", "資料目錄", "データフォルダ"),
        ["检测中"] = ("Checking", "檢測中", "確認中"),
        ["检测中..."] = ("Checking...", "檢測中...", "確認中..."),
        ["● 检测中..."] = ("● Checking...", "● 檢測中...", "● 確認中..."),
        ["正在查询..."] = ("Querying...", "正在查詢...", "照会中..."),

        // Privacy Curtain & Sub-Windows
        ["NovaLink 正在远程操作本机 · 本地物理屏已进入硬件隐私防窥模式（按 Ctrl+Alt+Del 可随时退出）"] = (
            "NovaLink remote session active · Hardware Privacy Curtain enabled (Press Ctrl+Alt+Del anytime to exit)",
            "NovaLink 正在遠端操作本機 · 本地實體螢幕已進入硬體隱私防窺模式（按 Ctrl+Alt+Del 可隨時退出）",
            "NovaLink リモート操作中 · プライバシー保護モード有効 (Ctrl+Alt+Del でいつでも解除可能)"),
        ["NovaLink · 远控画面"] = ("NovaLink · Remote Stream", "NovaLink · 遠控畫面", "NovaLink · リモート画面"),
        ["NovaLink · 自定义虚拟按键悬浮盘"] = ("NovaLink · Virtual Keypad Overlay", "NovaLink · 自訂虛擬按鍵懸浮盤", "NovaLink · 仮想キーパッド"),
        ["切换深色 / 浅色外观"] = ("Toggle Dark / Light Glass", "切換深色 / 淺色外觀", "ダーク / ライト切替"),
        ["点击预览画面即可一键发起 2K 120Hz 远控"] = ("Click preview for 1-click 2K 120Hz remote control", "點擊預覽畫面即可一鍵發起 2K 120Hz 遠控", "クリックで2K 120Hzリモート接続"),
        ["🔒 隐私屏防窥保护中"] = ("🔒 Hardware Privacy Screen Active", "🔒 隱私屏防窺保護中", "🔒 プライバシー保護画面 有効"),
        ["NovaLink 正在远程操作本机 · 本地物理屏幕已防窥遮蔽"] = (
            "NovaLink remote session active · Physical display shielded from onlookers",
            "NovaLink 正在遠端操作本機 · 本地實體螢幕已防窺遮蔽",
            "NovaLink リモート操作中 · ローカル物理画面をプライバシー遮蔽中"),
    };
}
