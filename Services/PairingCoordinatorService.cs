using System.Diagnostics;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Web;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

public sealed class PairingCoordinatorService : IAsyncDisposable, IDisposable
{
    private readonly SettingsStore _settings;
    private readonly EmbeddedRuntimeExtractor _extractor;
    private readonly SunshineHostManager _sunshine;
    private readonly WanDirectEngine _wan;
    private readonly FileTransferService _transfers;
    private readonly Action<string> _log;
    private readonly bool _isPreLoginServiceHost;
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, (int Count, long WindowStartMs, long BlockedUntilMs)> _authFailures = new(StringComparer.OrdinalIgnoreCase);

    private WebApplication? _app;
    private readonly object _vddLifecycleLock = new();
    private CancellationTokenSource? _vddAutoCloseCts;
    private long _vddAutoCloseDeadlineTickMs;
    private CancellationTokenSource? _vddOrphanWatchCts;
    private volatile bool _vddOpenedForRemoteSession;
    private long _dpiChangeGeneration;

    // Two-way clipboard sync state (lock-free Win32 sequence fast-path; zero UI-thread stall while gaming!)
    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern uint GetClipboardSequenceNumber();

    private readonly object _clipLock = new();
    private long _clipSeq = 0;
    private uint _lastWin32ClipSeq = uint.MaxValue;
    private string _lastClipSnapshot = "";

    // Cached static cover JPEG (replaces live screen-wall polling while keeping /api/v1/screen/preview valid)
    private readonly object _coverCacheLock = new();
    private string _cachedCoverKey = "";
    private byte[] _cachedCoverJpeg = Array.Empty<byte>();

    // Demand-driven 30fps Live Screen Wall capture service (0% CPU when idle)
    private static readonly byte[] MjpegCrLfBytes = "\r\n"u8.ToArray();
    private readonly ScreenWallCaptureService _screenWall = new();

    public string CurrentQrToken => EnsurePersistedQrToken();
    public event Action? DevicesUpdated;
    public event Action? PasscodeAutoRotated;
    public event Action? VirtualDisplayStateChanged;

    private readonly object _vddStatusCacheLock = new();
    private long _vddStatusCacheTickMs;
    private bool _vddStatusCacheActive;

    private bool GetCachedVddActive()
    {
        long now = Environment.TickCount64;
        lock (_vddStatusCacheLock)
        {
            if (now - _vddStatusCacheTickMs < 3000 && _vddStatusCacheTickMs != 0)
                return _vddStatusCacheActive;
        }
        bool active = false;
        try { active = VirtualDisplayManager.InspectStatus().HasActiveMttVdd; } catch { }
        lock (_vddStatusCacheLock)
        {
            _vddStatusCacheActive = active;
            _vddStatusCacheTickMs = now;
        }
        return active;
    }

    private void InvalidateVddStatusCache()
    {
        lock (_vddStatusCacheLock) { _vddStatusCacheTickMs = 0; }
    }

    public PairingCoordinatorService(
        SettingsStore settings,
        EmbeddedRuntimeExtractor extractor,
        SunshineHostManager sunshine,
        WanDirectEngine wan,
        FileTransferService transfers,
        Action<string> log,
        bool isPreLoginServiceHost = false)
    {
        _settings = settings;
        _extractor = extractor;
        _sunshine = sunshine;
        _wan = wan;
        _transfers = transfers;
        _log = log;
        _isPreLoginServiceHost = isPreLoginServiceHost;

        _sunshine.ClientConnected += OnSunshineClientConnected;
        _sunshine.ClientDisconnected += OnSunshineClientDisconnected;
        _sunshine.NativeHost.PasscodeAutoRotated += () => PasscodeAutoRotated?.Invoke();
        _sunshine.NativeHost.WanRpcHandler = HandleWanRpcAsync;
    }

    /// <summary>
    /// Handles WAN RPC requests delivered over UltraLink v7 Reliable UDP (M7RC MSG_RPC_REQ)
    /// without needing any VPN or port-forwarding for HTTP 47991!
    /// </summary>
    private void RecordClientDevice(string? clientId, string? clientName, string? os, string? version, IPAddress? remoteIp, string? deviceCode = null)
    {
        try
        {
            string cleanName = (clientName ?? "").Trim();
            if (cleanName.StartsWith("MoonShine-", StringComparison.OrdinalIgnoreCase))
                cleanName = cleanName["MoonShine-".Length..].Trim();
            if (string.IsNullOrWhiteSpace(cleanName) || string.Equals(cleanName, "Mobile", StringComparison.OrdinalIgnoreCase))
            {
                if (string.IsNullOrWhiteSpace(clientId)) return;
                cleanName = "Android 手机";
            }

            string inferredOs = !string.IsNullOrWhiteSpace(os)
                ? os.Trim()
                : (cleanName.Contains("Windows", StringComparison.OrdinalIgnoreCase) || cleanName.Contains("PC", StringComparison.OrdinalIgnoreCase)
                    ? "Windows"
                    : (cleanName.Contains("iPhone", StringComparison.OrdinalIgnoreCase) || cleanName.Contains("iPad", StringComparison.OrdinalIgnoreCase) || cleanName.Contains("iOS", StringComparison.OrdinalIgnoreCase)
                        ? "iOS" : "Android"));

            string ipStr = "";
            if (remoteIp != null)
            {
                ipStr = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4().ToString() : remoteIp.ToString();
            }

            string stableId = (clientId ?? "").Trim();
            if (string.IsNullOrEmpty(stableId))
            {
                stableId = $"dev_{inferredOs.ToLowerInvariant()}_{cleanName.ToLowerInvariant().Replace(' ', '_')}";
            }

            _settings.UpsertKnownDevice(new KnownDeviceRecord
            {
                Id = stableId,
                Name = cleanName,
                OsType = inferredOs,
                ClientVersion = string.IsNullOrWhiteSpace(version) ? AppSettings.AppVersionString : version.Trim(),
                LastIp = ipStr,
                DeviceCode = deviceCode ?? ""
            });
            DevicesUpdated?.Invoke();
        }
        catch { }
    }

    private async Task<(int Status, string ContentType, byte[] Body)> HandleWanRpcAsync(
        string path, string auth, string acctAuth, string bodyJson, IPAddress? remoteIp)
    {
        string effectiveAuth = !string.IsNullOrWhiteSpace(acctAuth) ? acctAuth : auth;
        string cleanPath = (path ?? "").Trim().ToLowerInvariant();
        int qIdx = cleanPath.IndexOf('?');
        string routeOnly = qIdx >= 0 ? cleanPath[..qIdx] : cleanPath;

        static (int, string, byte[]) JsonResp(int status, object obj) =>
            (status, "application/json", Encoding.UTF8.GetBytes(JsonSerializer.Serialize(obj)));

        if (routeOnly == "/api/v1/ping")
        {
            return JsonResp(200, new
            {
                ok = true,
                version = AppSettings.AppVersionString,
                engine = "MoonShineUltraLink-v7",
                deviceId = _settings.Current.DeviceId,
                hostName = _settings.Current.EffectiveDeviceName,
                sunshineReady = _sunshine.IsReady,
                encoder = _sunshine.DetectedEncoderSummary,
                udpPort = _wan.ListenUdpPort,
                nativePort = NativeStreamHost.ControlTcpPort,
                publicIpv6 = _wan.PublicIpv6,
                stunIpv4 = _wan.StunPublicIpv4,
                natType = _wan.DetectedNatType,
                wanReady = _wan.IsHostRunning && _settings.Current.EnableWanDirect,
                allowIncoming = _settings.Current.AllowIncomingRemote,
                allowFileTransfer = _settings.Current.AllowFileTransfer,
                virtualDisplayActive = GetCachedVddActive()
            });
        }

        if (!IsAuthorized(effectiveAuth, remoteIp, out _, allowStaleTokenFallback: true))
        {
            return JsonResp(401, new { ok = false, error = "未授权访问" });
        }

        if (routeOnly == "/api/v1/screen/preview")
        {
            byte[] jpeg = GetStaticCoverPreviewJpeg();
            if (jpeg.Length == 0) return JsonResp(503, new { ok = false, error = "封面暂不可用" });
            return (200, "image/jpeg", jpeg);
        }

        if (routeOnly == "/api/v1/screen-wall/frame")
        {
            if (!_settings.Current.AllowIncomingRemote)
            {
                return JsonResp(403, new { ok = false, error = "电脑端已关闭远程连接权限" });
            }
            string? qParam = null;
            int reqFps = 30;
            if (qIdx >= 0 && qIdx + 1 < cleanPath.Length)
            {
                var qv = HttpUtility.ParseQueryString(cleanPath[(qIdx + 1)..]);
                qParam = qv["quality"];
                if (int.TryParse(qv["fps"], out int parsedFps) && parsedFps > 0) reqFps = parsedFps;
                string swClientId = qv["clientId"] ?? "";
                string swClientName = qv["clientName"] ?? "";
                string swClientOs = qv["clientOs"] ?? "";
                string swClientVer = qv["clientVer"] ?? "";
                if (!string.IsNullOrWhiteSpace(swClientId) || !string.IsNullOrWhiteSpace(swClientName))
                {
                    RecordClientDevice(swClientId, swClientName, swClientOs, swClientVer, remoteIp);
                }
            }
            byte[] jpeg = await _screenWall.GetSingleFrameAsync(qParam, default, wanMode: true, requestedFps: reqFps).ConfigureAwait(false);
            if (jpeg.Length == 0) return JsonResp(503, new { ok = false, error = "屏幕画面暂不可用" });
            return (200, "image/jpeg", jpeg);
        }

        if (routeOnly == "/api/v1/devices/heartbeat")
        {
            try
            {
                if (!string.IsNullOrWhiteSpace(bodyJson))
                {
                    var hb = JsonSerializer.Deserialize<DeviceHeartbeatRequest>(bodyJson,
                        new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
                    if (hb != null)
                    {
                        RecordClientDevice(hb.DeviceId, hb.Name, hb.Os, hb.Version, remoteIp, hb.DeviceCode);
                    }
                }
            }
            catch { }
            return JsonResp(200, new { ok = true });
        }

        if (routeOnly == "/api/v1/prepare-display")
        {
            if (!_settings.Current.AllowIncomingRemote)
            {
                return JsonResp(403, new { ok = false, error = "电脑端已关闭远程连接权限" });
            }
            _screenWall.SetYieldDxgiToStream(true);
            if (_isPreLoginServiceHost)
            {
                return JsonResp(200, new { ok = true, virtualDisplayActive = false, freshlyActivated = false, deviceName = "", width = 1920, height = 1080, fps = 60 });
            }
            CancelPendingVddAutoClose();
            CancelVddOrphanWatch();
            int w = 2560, h = 1440, hz = 120, pw = 2560, ph = 1440, reqDpi = 0;
            bool enableHdr = false;
            string clientName = "Mobile";
            string clientId = "";
            string clientOs = "";
            string clientVer = "";
            try
            {
                if (!string.IsNullOrWhiteSpace(bodyJson))
                {
                    using var doc = JsonDocument.Parse(bodyJson);
                    var r = doc.RootElement;
                    if (r.TryGetProperty("width", out var wEl) && wEl.GetInt32() >= 640) w = Math.Clamp((wEl.GetInt32() / 8) * 8, 640, 4096);
                    if (r.TryGetProperty("height", out var hEl) && hEl.GetInt32() >= 360) h = Math.Clamp((hEl.GetInt32() / 8) * 8, 360, 2160);
                    if (r.TryGetProperty("fps", out var fEl) && fEl.GetInt32() >= 30) hz = Math.Clamp(fEl.GetInt32(), 30, 120);
                    if (r.TryGetProperty("phoneW", out var pwEl) && pwEl.GetInt32() >= 640) pw = pwEl.GetInt32(); else pw = w;
                    if (r.TryGetProperty("phoneH", out var phEl) && phEl.GetInt32() >= 360) ph = phEl.GetInt32(); else ph = h;
                    if (r.TryGetProperty("dpiScale", out var dpiEl) && dpiEl.TryGetInt32(out int dv) && dv >= 100)
                        reqDpi = Math.Clamp(dv, 100, 250);
                    bool autoAspect4k = r.TryGetProperty("autoAspect4k", out var a4El) && a4El.ValueKind == JsonValueKind.True;
                    if (autoAspect4k && pw >= 640 && ph >= 360)
                    {
                        var (k4w, k4h) = VirtualDisplayManager.ComputeAspectMatchedResolution((double)pw / ph, 3840, 2160);
                        w = k4w; h = k4h;
                    }
                    if (r.TryGetProperty("hdr", out var hdrEl)) enableHdr = hdrEl.ValueKind == JsonValueKind.True;
                    if (r.TryGetProperty("clientName", out var cnEl)) clientName = cnEl.GetString() ?? "Mobile";
                    if (r.TryGetProperty("clientId", out var cidEl)) clientId = cidEl.GetString() ?? "";
                    if (r.TryGetProperty("os", out var osEl)) clientOs = osEl.GetString() ?? "";
                    if (r.TryGetProperty("version", out var verEl)) clientVer = verEl.GetString() ?? "";
                }
            }
            catch { }

            if (reqDpi >= 100 && _settings.Current.PreferredVirtualDpiScale != reqDpi)
            {
                _settings.Current.PreferredVirtualDpiScale = reqDpi;
                _settings.Save();
            }
            int effDpi = reqDpi >= 100
                ? reqDpi
                : (_settings.Current.PreferredVirtualDpiScale >= 100 ? Math.Clamp(_settings.Current.PreferredVirtualDpiScale, 100, 250) : 0);
            long dpiGen = Interlocked.Increment(ref _dpiChangeGeneration);

            _sunshine.ActiveClientLabel = clientName;
            RecordClientDevice(clientId, clientName, clientOs, clientVer, remoteIp);
            var (active, freshlyActivated, devName) = await VirtualDisplayManager.EnsurePhoneFullscreenVirtualDisplayAsync(
                _extractor.VddDir, w, h, hz, pw, ph, _log, default, enableHdr, effDpi).ConfigureAwait(false);
            if (active)
            {
                _vddOpenedForRemoteSession = true;
                if (freshlyActivated || !_sunshine.IsBoundToVirtualDisplay)
                {
                    _settings.Current.UseVirtualDisplay = true;
                    _settings.Current.AutoMatchClientResolution = true;
                    _settings.Save();
                    await _sunshine.RestartAsync().ConfigureAwait(false);
                }
                if (effDpi >= 100 && !string.IsNullOrEmpty(devName))
                    SchedulePostSettleDpiGuard(devName, effDpi, dpiGen);
                ArmVddOrphanWatch(TimeSpan.FromSeconds(50));
                VirtualDisplayStateChanged?.Invoke();
            }
            else if (effDpi >= 100)
            {
                string physDev = ResolveTargetDpiDevice(VirtualDisplayManager.InspectStatus(), "");
                if (!string.IsNullOrEmpty(physDev))
                    VirtualDisplayManager.TrySetDisplayDpiScale(physDev, effDpi, _log);
            }
            int appliedDpi = (!string.IsNullOrEmpty(devName) && VirtualDisplayManager.TryGetDisplayDpiScale(devName, out int adp)) ? adp : (effDpi >= 100 ? effDpi : 100);
            return JsonResp(200, new { ok = true, virtualDisplayActive = active, freshlyActivated, deviceName = devName, width = w, height = h, fps = hz, dpiScale = appliedDpi });
        }

        if (routeOnly == "/api/v1/release-display")
        {
            if (!_settings.Current.AllowIncomingRemote)
            {
                return JsonResp(403, new { ok = false, error = "电脑端已关闭远程连接权限" });
            }
            if (_settings.Current.AutoCloseVirtualDisplayOnDisconnect)
            {
                ScheduleVddAutoClose(TimeSpan.FromSeconds(0.3), "收到异地客户端主动断开通知", explicitRelease: true);
            }
            else
            {
                _ = Task.Run(async () =>
                {
                    try { await _sunshine.CloseActiveAppAsync().ConfigureAwait(false); } catch { }
                    if (!_sunshine.IsClientStreaming) _screenWall.SetYieldDxgiToStream(false);
                });
            }
            return JsonResp(200, new { ok = true });
        }

        if (routeOnly == "/api/v1/displays")
        {
            var vdd = VirtualDisplayManager.InspectStatus();
            var list = vdd.AllOutputs.Where(d => d.IsAttached).Select(d => new
            {
                name = d.DeviceName,
                friendly = string.IsNullOrWhiteSpace(d.MonitorName) ? d.AdapterName : d.MonitorName,
                isVirtual = d.IsVirtual,
                isPrimary = d.IsPrimary,
                width = d.Width,
                height = d.Height,
                hz = d.RefreshRate,
                dpiScale = VirtualDisplayManager.TryGetDisplayDpiScale(d.DeviceName, out int dp) ? dp : 100
            }).ToList();
            string curActiveDev = !string.IsNullOrWhiteSpace(_sunshine.ActiveDisplayDeviceName)
                ? _sunshine.ActiveDisplayDeviceName
                : (vdd.AllOutputs.FirstOrDefault(o => o.IsAttached && o.IsVirtual)?.DeviceName
                   ?? vdd.AllOutputs.FirstOrDefault(o => o.IsAttached && o.IsPrimary)?.DeviceName ?? "");
            int activeDpiScale = VirtualDisplayManager.TryGetDisplayDpiScale(curActiveDev, out int adp) ? adp : 100;
            return JsonResp(200, new
            {
                ok = true,
                hasVirtual = vdd.HasActiveMttVdd,
                activeDisplay = _sunshine.ActiveDisplayDeviceName,
                activeDpiScale,
                privacyMode = _settings.Current.PrivacyBlackScreen,
                displays = list
            });
        }

        if (routeOnly == "/api/v1/set-dpi")
        {
            if (!_settings.Current.AllowIncomingRemote)
            {
                return JsonResp(403, new { ok = false, error = "电脑端已关闭远程连接权限" });
            }
            int reqScale = 100;
            string reqDev = "";
            try
            {
                if (!string.IsNullOrWhiteSpace(bodyJson))
                {
                    using var doc = JsonDocument.Parse(bodyJson);
                    if (doc.RootElement.TryGetProperty("scale", out var sEl) && sEl.TryGetInt32(out int sv))
                        reqScale = sv;
                    if (doc.RootElement.TryGetProperty("deviceName", out var dEl))
                        reqDev = (dEl.GetString() ?? "").Trim();
                }
            }
            catch { }
            reqScale = Math.Clamp(reqScale, 100, 250);
            var vdd = VirtualDisplayManager.InspectStatus();
            string targetDev = ResolveTargetDpiDevice(vdd, reqDev);
            if (string.IsNullOrEmpty(targetDev))
            {
                return JsonResp(404, new { ok = false, error = "未找到活动显示器" });
            }
            Interlocked.Increment(ref _dpiChangeGeneration);
            bool ok = VirtualDisplayManager.TrySetDisplayDpiScale(targetDev, reqScale, out int appliedPct, _log);
            if (ok)
            {
                _settings.Current.PreferredVirtualDpiScale = appliedPct;
                _settings.Save();
            }
            return JsonResp(ok ? 200 : 500, new { ok, scale = appliedPct, deviceName = targetDev });
        }

        if (routeOnly == "/api/v1/switch-display")
        {
            if (!_settings.Current.AllowIncomingRemote)
            {
                return JsonResp(403, new { ok = false, error = "电脑端已关闭远程连接权限" });
            }
            string targetDev = "";
            try
            {
                if (!string.IsNullOrWhiteSpace(bodyJson))
                {
                    using var doc = JsonDocument.Parse(bodyJson);
                    if (doc.RootElement.TryGetProperty("deviceName", out var dEl))
                        targetDev = (dEl.GetString() ?? "").Trim();
                }
            }
            catch { }
            var vdd = VirtualDisplayManager.InspectStatus();
            var matched = string.IsNullOrEmpty(targetDev)
                ? null
                : vdd.AllOutputs.FirstOrDefault(o => o.IsAttached && string.Equals(o.DeviceName, targetDev, StringComparison.OrdinalIgnoreCase));
            if (!string.IsNullOrEmpty(targetDev) && matched == null)
            {
                return JsonResp(404, new { ok = false, error = $"未找到显示器 {targetDev}" });
            }
            _sunshine.SelectCaptureDisplay(matched?.DeviceName ?? "");
            return JsonResp(200, new
            {
                ok = true,
                deviceName = matched?.DeviceName ?? "",
                friendly = matched == null ? "自动（虚拟屏优先）" : (string.IsNullOrWhiteSpace(matched.MonitorName) ? matched.AdapterName : matched.MonitorName),
                width = matched?.Width ?? 0,
                height = matched?.Height ?? 0,
                hz = matched?.RefreshRate ?? 0
            });
        }

        if (routeOnly == "/api/v1/remote-action")
        {
            if (!_settings.Current.AllowIncomingRemote)
            {
                return JsonResp(403, new { ok = false, error = "电脑端已关闭远程连接权限" });
            }
            string act = "";
            try
            {
                using var doc = JsonDocument.Parse(bodyJson);
                if (doc.RootElement.TryGetProperty("action", out var aEl)) act = (aEl.GetString() ?? "").Trim().ToLowerInvariant();
            }
            catch { }
            if (act is "lock" or "sleep" or "reboot" or "shutdown" && !_settings.Current.AllowRemotePower)
            {
                return JsonResp(403, new { ok = false, error = "电脑端安全设置中尚未开启「允许远程锁屏 / 电源指令」" });
            }
            switch (act)
            {
                case "lock": SystemIntegrationService.LockLocalWorkstation(); return JsonResp(200, new { ok = true, message = "已锁定被控端屏幕" });
                case "cad": return JsonResp(200, new { ok = DesktopSwitcher.TrySendCtrlAltDel(), message = "已发送 Ctrl+Alt+Del 安全解锁指令" });
                case "mute": return JsonResp(200, new { ok = SystemIntegrationService.SetHostSpeakerMute(true), message = "被控端已静音" });
                case "unmute": return JsonResp(200, new { ok = SystemIntegrationService.SetHostSpeakerMute(false), message = "被控端声音已恢复" });
                case "privacy_on":
                case "privacy_off":
                    bool en = act == "privacy_on";
                    bool curtainOk = PrivacyCurtainOverlay.SetEnabled(en);
                    if (!curtainOk && en)
                    {
                        return JsonResp(503, new { ok = false, error = "当前锁屏/系统服务环境或系统版本不支持硬件防窥遮蔽（WDA_EXCLUDEFROMCAPTURE），未遮蔽本地屏幕" });
                    }
                    _settings.Current.PrivacyBlackScreen = en;
                    _settings.Save();
                    return JsonResp(200, new { ok = true, message = en ? "已开启 UU 级硬件防窥隐私屏（本地黑屏、远控清晰）" : "已关闭隐私屏，恢复本地显示" });
                case "sleep":
                    _ = Task.Run(async () => { await Task.Delay(350); SystemIntegrationService.SuspendLocalWorkstation(); });
                    return JsonResp(200, new { ok = true, message = "被控端即将进入休眠" });
                case "reboot":
                    _ = Task.Run(async () => { await Task.Delay(350); SystemIntegrationService.RebootOrShutdown(reboot: true); });
                    return JsonResp(200, new { ok = true, message = "被控端将在 3 秒后重启" });
                case "shutdown":
                    _ = Task.Run(async () => { await Task.Delay(350); SystemIntegrationService.RebootOrShutdown(reboot: false); });
                    return JsonResp(200, new { ok = true, message = "被控端将在 3 秒后关机" });
                default: return JsonResp(400, new { ok = false, error = "不支持的操作" });
            }
        }

        if (routeOnly == "/api/v1/quicklaunch/list")
        {
            var apps = _settings.Current.QuickLaunchApps.Select(a => new { id = a.Id, name = a.Name, exePath = a.ExePath, iconEmoji = a.IconEmoji });
            return JsonResp(200, new { ok = true, apps });
        }

        if (routeOnly == "/api/v1/quicklaunch/run")
        {
            if (_isPreLoginServiceHost || !_settings.Current.AllowIncomingRemote)
            {
                return JsonResp(403, new { ok = false, error = "当前状态下禁止启动本地应用" });
            }
            string id = "";
            try { using var doc = JsonDocument.Parse(bodyJson); if (doc.RootElement.TryGetProperty("id", out var iEl)) id = iEl.GetString() ?? ""; } catch { }
            var item = _settings.Current.QuickLaunchApps.FirstOrDefault(a => string.Equals(a.Id, id.Trim(), StringComparison.OrdinalIgnoreCase));
            if (item == null || string.IsNullOrWhiteSpace(item.ExePath)) return JsonResp(404, new { ok = false, error = "未找到该快速启动应用" });
            Process.Start(new ProcessStartInfo { FileName = item.ExePath, Arguments = item.Args ?? "", UseShellExecute = true });
            _log($"[快速启动] 应异地客户端请求启动应用: {item.Name}");
            return JsonResp(200, new { ok = true, name = item.Name });
        }

        if (routeOnly == "/api/v1/files/list")
        {
            if (_isPreLoginServiceHost || !_settings.Current.AllowFileTransfer) return JsonResp(403, new { ok = false, error = "电脑端已禁止文件传输" });
            var shared = _transfers.GetSharedOutgoingFiles().Select(f => new { id = f.Id, name = f.FileName, size = f.SizeBytes, sizeText = f.FormattedSize, timestamp = f.TimestampUtc.ToLocalTime().ToString("MM-dd HH:mm") });
            return JsonResp(200, new { ok = true, files = shared });
        }

        if (routeOnly == "/api/v1/files/remove")
        {
            if (_isPreLoginServiceHost || !_settings.Current.AllowFileTransfer) return JsonResp(403, new { ok = false, error = "电脑端已禁止文件传输" });
            string id = "";
            try { using var doc = JsonDocument.Parse(bodyJson); if (doc.RootElement.TryGetProperty("id", out var iEl)) id = iEl.GetString() ?? ""; } catch { }
            bool removed = _transfers.RemoveRecord(id);
            return JsonResp(200, new { ok = removed });
        }

        if (routeOnly == "/api/v1/clipboard")
        {
            if (!_settings.Current.AllowClipboard)
            {
                return JsonResp(403, new { ok = false, disabled = true, error = "电脑端已关闭双向剪贴板同步", seq = 0, text = "" });
            }
            string? incomingText = null;
            bool alsoPaste = false;
            try
            {
                if (!string.IsNullOrWhiteSpace(bodyJson))
                {
                    using var doc = JsonDocument.Parse(bodyJson);
                    if (doc.RootElement.TryGetProperty("text", out var tEl) && tEl.ValueKind == JsonValueKind.String)
                    {
                        incomingText = tEl.GetString();
                    }
                    if (doc.RootElement.TryGetProperty("paste", out var pEl) && pEl.ValueKind == JsonValueKind.True)
                    {
                        alsoPaste = true;
                    }
                }
            }
            catch { }

            if (incomingText != null)
            {
                if (incomingText.Length > 65536) incomingText = incomingText[..65536];
                long seq = SetClipboardTextSafe(incomingText);
                if (alsoPaste)
                {
                    TriggerHostCtrlV();
                }
                return JsonResp(200, new { ok = true, seq });
            }
            else
            {
                var (text, seq) = GetClipboardTextSafe();
                return JsonResp(200, new { ok = true, seq, text });
            }
        }

        return JsonResp(404, new { ok = false, error = $"未知 RPC 路径: {routeOnly}" });
    }

    private void CancelPendingVddAutoClose()
    {
        lock (_vddLifecycleLock)
        {
            try { _vddAutoCloseCts?.Cancel(); } catch { }
            try { _vddAutoCloseCts?.Dispose(); } catch { }
            _vddAutoCloseCts = null;
            _vddAutoCloseDeadlineTickMs = 0;
        }
    }

    private void CancelVddOrphanWatch()
    {
        lock (_vddLifecycleLock)
        {
            try { _vddOrphanWatchCts?.Cancel(); } catch { }
            try { _vddOrphanWatchCts?.Dispose(); } catch { }
            _vddOrphanWatchCts = null;
        }
    }

    private void ArmVddOrphanWatch(TimeSpan timeout)
    {
        CancellationTokenSource cts;
        lock (_vddLifecycleLock)
        {
            try { _vddOrphanWatchCts?.Cancel(); } catch { }
            try { _vddOrphanWatchCts?.Dispose(); } catch { }
            cts = new CancellationTokenSource();
            _vddOrphanWatchCts = cts;
        }
        _ = Task.Run(async () =>
        {
            try
            {
                await Task.Delay(timeout, cts.Token).ConfigureAwait(false);
                if (cts.IsCancellationRequested || _sunshine.IsClientStreaming) return;
                if (_settings.Current.AutoCloseVirtualDisplayOnDisconnect && _vddOpenedForRemoteSession)
                {
                    _log("[自动虚拟屏] 客户端准备后长时间未进入串流，自动关闭虚拟屏以恢复实体显示器");
                    await ExecuteAutoCloseVirtualDisplayAsync(cts.Token).ConfigureAwait(false);
                }
            }
            catch (OperationCanceledException) { }
            catch (Exception ex) { _log($"[自动虚拟屏] 闲置回收异常: {ex.Message}"); }
        });
    }

    private void ScheduleVddAutoClose(TimeSpan delay, string reason, bool explicitRelease = false)
    {
        if (!_settings.Current.AutoCloseVirtualDisplayOnDisconnect) return;
        CancelVddOrphanWatch();

        long newDeadline = Environment.TickCount64 + (long)delay.TotalMilliseconds;
        CancellationTokenSource cts;
        lock (_vddLifecycleLock)
        {
            if (_vddAutoCloseCts != null && !_vddAutoCloseCts.IsCancellationRequested && _vddAutoCloseDeadlineTickMs > 0 && _vddAutoCloseDeadlineTickMs <= newDeadline) { return; }
            try { _vddAutoCloseCts?.Cancel(); } catch { }
            try { _vddAutoCloseCts?.Dispose(); } catch { }
            cts = new CancellationTokenSource();
            _vddAutoCloseCts = cts;
            _vddAutoCloseDeadlineTickMs = newDeadline;
        }

        _log($"[自动虚拟屏] {reason}，将在 {delay.TotalSeconds:0.0} 秒后自动关闭虚拟屏幕（若切画质重连则自动取消）");
        _ = Task.Run(async () =>
        {
            try
            {
                if (explicitRelease) { try { await _sunshine.CloseActiveAppAsync(cts.Token).ConfigureAwait(false); } catch { } }
                await Task.Delay(delay, cts.Token).ConfigureAwait(false);
                if (cts.IsCancellationRequested) return;
                if (_sunshine.IsClientStreaming)
                {
                    _log("[自动虚拟屏] 检测到客户端已重新接入，取消关闭虚拟屏");
                    return;
                }
                await ExecuteAutoCloseVirtualDisplayAsync(cts.Token).ConfigureAwait(false);
            }
            catch (OperationCanceledException) { }
            catch (Exception ex) { _log($"[自动虚拟屏] 自动关闭异常: {ex.Message}"); }
            finally { lock (_vddLifecycleLock) { if (ReferenceEquals(_vddAutoCloseCts, cts)) _vddAutoCloseDeadlineTickMs = 0; } }
        });
    }

    private async Task ExecuteAutoCloseVirtualDisplayAsync(CancellationToken ct)
    {
        if (!_settings.Current.AutoCloseVirtualDisplayOnDisconnect) return;
        var st = VirtualDisplayManager.InspectStatus();
        if (!st.HasActiveMttVdd && st.DriverNodeDisabled)
        {
            _vddOpenedForRemoteSession = false;
            return;
        }

        _vddOpenedForRemoteSession = false;
        _screenWall.NotifyDisplayTopologyChanged();
        try
        {
            try { await _sunshine.CloseActiveAppAsync(ct).ConfigureAwait(false); } catch { }
            await Task.Delay(100, ct).ConfigureAwait(false);

            bool closed = await VirtualDisplayManager.DisableVirtualDisplaySilentAsync(_log, restoreInternal: false, ct).ConfigureAwait(false);
            if (closed)
            {
                _screenWall.NotifyDisplayTopologyChanged();
                if (_settings.Current.PrivacyBlackScreen)
                {
                    _settings.Current.PrivacyBlackScreen = false;
                    if (_settings.Current.DisplayMode == "virtual_only")
                    {
                        _settings.Current.DisplayMode = "virtual_primary";
                    }
                    _settings.Save();
                }
                try { await _sunshine.RestartAsync(ct).ConfigureAwait(false); } catch { }
                _screenWall.NotifyDisplayTopologyChanged();
                VirtualDisplayStateChanged?.Invoke();
            }
        }
        finally
        {
            if (!_sunshine.IsClientStreaming)
            {
                _screenWall.SetYieldDxgiToStream(false);
            }
        }
    }

    private void OnSunshineClientConnected()
    {
        CancelPendingVddAutoClose();
        CancelVddOrphanWatch();
        _screenWall.SetYieldDxgiToStream(true);
        _screenWall.NotifyDisplayTopologyChanged();
    }

    private void OnSunshineClientDisconnected()
    {
        _screenWall.SetYieldDxgiToStream(false);
        _screenWall.NotifyDisplayTopologyChanged();
        if (!_settings.Current.AutoCloseVirtualDisplayOnDisconnect) return;
        var st = VirtualDisplayManager.InspectStatus();
        if (_vddOpenedForRemoteSession || st.HasActiveMttVdd)
        {
            // 4.8s debounce: quality switching (原画<->高清<->清晰<->流畅) calls /prepare-display within ~1.5s and cancels this cleanly
            ScheduleVddAutoClose(TimeSpan.FromSeconds(2.5), "检测到远程客户端断开连接");
        }
    }

    private string EnsurePersistedQrToken()
    {
        if (string.IsNullOrWhiteSpace(_settings.Current.QrAuthToken))
        {
            _settings.Current.QrAuthToken = SettingsStore.GenerateSecretToken(16);
            _settings.Save();
        }
        return _settings.Current.QrAuthToken;
    }

    public string RefreshQrToken()
    {
        _settings.Current.QrAuthToken = SettingsStore.GenerateSecretToken(16);
        _settings.Save();
        return _settings.Current.QrAuthToken;
    }

    public string BuildConnectUrl(string? preferredLanIp = null)
    {
        string ip = !string.IsNullOrWhiteSpace(preferredLanIp)
            ? preferredLanIp
            : (LanDiscoveryService.GetActiveLanIPv4Addresses().FirstOrDefault() ?? "127.0.0.1");
        string encName = Uri.EscapeDataString(_settings.Current.EffectiveDeviceName);
        string qrToken = EnsurePersistedQrToken();
        string mac = SystemIntegrationService.GetPrimaryMacAddress();
        if (!mac.Contains(':')) mac = "";

        var sb = new StringBuilder();
        sb.Append($"http://{ip}:{_settings.Current.CoordinatorPort}/connect");
        sb.Append($"?id={_settings.Current.DeviceId}");
        sb.Append($"&name={encName}");
        sb.Append($"&auth={Uri.EscapeDataString(qrToken)}");
        if (_settings.Current.SunshineHttpPort != 47989)
            sb.Append($"&hp={_settings.Current.SunshineHttpPort}");
        if (_settings.Current.SunshineHttpsPort != 47984)
            sb.Append($"&hsp={_settings.Current.SunshineHttpsPort}");
        if (_settings.Current.CoordinatorPort != 47991)
            sb.Append($"&cp={_settings.Current.CoordinatorPort}");
        sb.Append($"&v7=1&up={_wan.ListenUdpPort}&np={NativeStreamHost.ControlTcpPort}");
        if (!string.IsNullOrWhiteSpace(_wan.PublicIpv6))
            sb.Append($"&ipv6={Uri.EscapeDataString(_wan.PublicIpv6)}");
        if (_settings.Current.UseCustomUdpRelay && !string.IsNullOrWhiteSpace(_settings.Current.CustomUdpRelayAddr))
        {
            sb.Append($"&r={Uri.EscapeDataString(_settings.Current.CustomUdpRelayAddr.Trim())}");
            if (!string.IsNullOrWhiteSpace(_settings.Current.CustomUdpRelayToken))
                sb.Append($"&rt={Uri.EscapeDataString(_settings.Current.CustomUdpRelayToken.Trim())}");
        }
        if (!string.IsNullOrWhiteSpace(mac))
            sb.Append($"&mac={mac}");
        return sb.ToString();
    }

    private bool IsPairedSunshineClientCert(string? clientCertSha256)
    {
        if (string.IsNullOrWhiteSpace(clientCertSha256)) return false;
        string needle = clientCertSha256.Trim();
        string statePath = Path.Combine(_settings.SunshineConfigDirectory, "sunshine_state.json");
        if (!File.Exists(statePath)) return false;
        try
        {
            string raw = File.ReadAllText(statePath, Encoding.UTF8);
            using var doc = JsonDocument.Parse(raw);
            if (!doc.RootElement.TryGetProperty("root", out var rootEl)
                || !rootEl.TryGetProperty("named_devices", out var devsEl)
                || devsEl.ValueKind != JsonValueKind.Array)
            {
                return false;
            }
            foreach (var item in devsEl.EnumerateArray())
            {
                if (!item.TryGetProperty("cert", out var cEl)) continue;
                string pem = cEl.GetString() ?? "";
                string b64 = pem.Replace("-----BEGIN CERTIFICATE-----", "", StringComparison.Ordinal)
                                .Replace("-----END CERTIFICATE-----", "", StringComparison.Ordinal)
                                .Replace("\r", "").Replace("\n", "").Replace(" ", "").Trim();
                if (string.IsNullOrEmpty(b64)) continue;
                try
                {
                    byte[] der = Convert.FromBase64String(b64);
                    string hex = Convert.ToHexString(SHA256.HashData(der));
                    if (string.Equals(hex, needle, StringComparison.OrdinalIgnoreCase))
                    {
                        return true;
                    }
                }
                catch { }
            }
        }
        catch { }
        return false;
    }

    private static bool FixedTimeSecretEquals(string candidate, string? expected)
    {
        if (string.IsNullOrEmpty(candidate) || string.IsNullOrEmpty(expected)) return false;
        byte[] a = Encoding.UTF8.GetBytes(candidate);
        byte[] b = Encoding.UTF8.GetBytes(expected);
        return CryptographicOperations.FixedTimeEquals(a, b);
    }

    private bool CheckAuthRateLimit(IPAddress? remoteIp)
    {
        if (remoteIp == null || IPAddress.IsLoopback(remoteIp)) return true;
        string ipKey = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4().ToString() : remoteIp.ToString();
        long now = Environment.TickCount64;
        if (_authFailures.TryGetValue(ipKey, out var st) && now < st.BlockedUntilMs)
        {
            return false;
        }
        return true;
    }

    private void RecordAuthFailure(IPAddress? remoteIp)
    {
        if (remoteIp == null || IPAddress.IsLoopback(remoteIp)) return;
        string ipKey = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4().ToString() : remoteIp.ToString();
        long now = Environment.TickCount64;
        if (_authFailures.Count > 256)
        {
            foreach (var kv in _authFailures)
            {
                if (now - kv.Value.WindowStartMs > 60_000 && now >= kv.Value.BlockedUntilMs)
                    _authFailures.TryRemove(kv.Key, out _);
            }
        }
        _authFailures.AddOrUpdate(ipKey,
            _ => (1, now, 0L),
            (_, cur) =>
            {
                if (now - cur.WindowStartMs > 60_000) return (1, now, 0L);
                int next = cur.Count + 1;
                long block = next >= 10 ? now + 20_000 : cur.BlockedUntilMs;
                return (next, cur.WindowStartMs, block);
            });
    }

    private void ClearAuthFailure(IPAddress? remoteIp)
    {
        if (remoteIp == null) return;
        string ipKey = remoteIp.IsIPv4MappedToIPv6 ? remoteIp.MapToIPv4().ToString() : remoteIp.ToString();
        _authFailures.TryRemove(ipKey, out _);
    }

    private bool IsAuthorized(string? rawAuth, IPAddress? remoteIp, out bool usedTempPasscode, string? clientCertSha256 = null, bool allowStaleTokenFallback = false)
    {
        usedTempPasscode = false;
        if (!CheckAuthRateLimit(remoteIp)) return false;

        string auth = rawAuth?.Trim() ?? "";
        string qrToken = EnsurePersistedQrToken();

        if (!string.IsNullOrEmpty(auth))
        {
            if (FixedTimeSecretEquals(auth, qrToken))
            {
                ClearAuthFailure(remoteIp);
                return true;
            }
            if (!string.IsNullOrWhiteSpace(_settings.Current.FixedPassword)
                && FixedTimeSecretEquals(auth, _settings.Current.FixedPassword))
            {
                ClearAuthFailure(remoteIp);
                return true;
            }
            if (_settings.ValidateDeviceToken(auth, out _))
            {
                ClearAuthFailure(remoteIp);
                return true;
            }
            if (FixedTimeSecretEquals(auth, _settings.Current.ConnectPasscode))
            {
                if (_settings.Current.IsTempPasscodeExpired())
                {
                    _log("[安全] 临时密码已超过设定有效期，已自动轮换新密码");
                    _settings.RefreshPasscode();
                    PasscodeAutoRotated?.Invoke();
                    return false;
                }
                ClearAuthFailure(remoteIp);
                usedTempPasscode = true;
                return true;
            }
            if (!IsPairedSunshineClientCert(clientCertSha256))
            {
                // Allow stale rotated temporary passcode fallback ONLY on direct LAN when LAN passwordless is enabled
                if (allowStaleTokenFallback && _settings.Current.AllowLanPasswordless && IsDirectNonLoopbackPrivateLan(remoteIp))
                {
                    return true;
                }
                RecordAuthFailure(remoteIp);
                return false;
            }
            return true;
        }

        if (IsPairedSunshineClientCert(clientCertSha256))
        {
            return true;
        }

        return _settings.Current.AllowLanPasswordless && IsDirectNonLoopbackPrivateLan(remoteIp);
    }

    public async Task StartAsync(CancellationToken ct = default)
    {
        var builder = WebApplication.CreateSlimBuilder();
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(opts =>
        {
            opts.Limits.MaxRequestBodySize = 2L * 1024 * 1024 * 1024; // 2 GB file transfer limit
            opts.ListenAnyIP(_settings.Current.CoordinatorPort);
        });

        _app = builder.Build();

        // Block cross-site browser CSRF requests on state-changing HTTP endpoints
        _app.Use(async (ctx, next) =>
        {
            if (HttpMethods.IsPost(ctx.Request.Method))
            {
                string secFetch = ctx.Request.Headers["Sec-Fetch-Site"].FirstOrDefault() ?? "";
                string origin = ctx.Request.Headers["Origin"].FirstOrDefault() ?? "";
                if (string.Equals(secFetch, "cross-site", StringComparison.OrdinalIgnoreCase))
                {
                    ctx.Response.StatusCode = 403;
                    await ctx.Response.WriteAsync("{\"ok\":false,\"error\":\"Cross-site request blocked\"}");
                    return;
                }
                if (!string.IsNullOrEmpty(origin))
                {
                    if (Uri.TryCreate(origin, UriKind.Absolute, out var oriUri))
                    {
                        string hostHdr = ctx.Request.Host.Host;
                        if (!string.Equals(oriUri.Host, hostHdr, StringComparison.OrdinalIgnoreCase))
                        {
                            ctx.Response.StatusCode = 403;
                            await ctx.Response.WriteAsync("{\"ok\":false,\"error\":\"Origin mismatch blocked\"}");
                            return;
                        }
                    }
                }
            }
            await next();
        });

        _app.MapGet("/api/v1/ping", (HttpContext ctx) =>
        {
            bool isLoopback = ctx.Connection.RemoteIpAddress != null && IPAddress.IsLoopback(ctx.Connection.RemoteIpAddress);
            string auth = ctx.Request.Query["auth"].FirstOrDefault()
                          ?? ctx.Request.Headers["X-MoonShine-Auth"].FirstOrDefault() ?? "";
            bool isAuthed = IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true);
            bool discloseFull = isLoopback || isAuthed;
            return Results.Json(new
            {
                ok = true,
                requiresPairing = !discloseFull,
                version = discloseFull ? AppSettings.AppVersionString : "",
                engine = discloseFull ? "MoonShineUltraLink-v7.2" : "",
                deviceId = discloseFull ? _settings.Current.DeviceId : "",
                hostName = discloseFull ? _settings.Current.EffectiveDeviceName : "",
                sunshineReady = discloseFull && _sunshine.IsReady,
                encoder = discloseFull ? _sunshine.DetectedEncoderSummary : "",
                nativePort = discloseFull ? NativeStreamHost.ControlTcpPort : 0,
                udpPort = discloseFull ? _wan.ListenUdpPort : 0,
                wanReady = discloseFull && _wan.IsHostRunning && _settings.Current.EnableWanDirect,
                signalingOnline = discloseFull && _wan.IsSignalingConnected,
                publicIpv6 = isAuthed ? _wan.PublicIpv6 : "",
                stunIpv4 = isAuthed ? _wan.StunPublicIpv4 : "",
                natType = discloseFull ? _wan.DetectedNatType : "",
                stunLatencyMs = discloseFull ? _wan.StunLatencyMs : 0,
                allowIncoming = discloseFull && _settings.Current.AllowIncomingRemote,
                allowFileTransfer = discloseFull && _settings.Current.AllowFileTransfer,
                virtualDisplayActive = discloseFull && GetCachedVddActive(),
                coordPort = discloseFull ? _settings.Current.CoordinatorPort : 0
            });
        });

        // === Static Custom Cover Preview JPEG (/api/v1/screen/preview) ===
        _app.MapGet("/api/v1/screen/preview", (HttpContext ctx) =>
        {
            string auth = ctx.Request.Query["acctAuth"].FirstOrDefault()
                          ?? ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权访问封面" }, statusCode: 401);
            }
            byte[] jpeg = GetStaticCoverPreviewJpeg();
            if (jpeg.Length == 0)
            {
                return Results.StatusCode(503);
            }
            ctx.Response.Headers["Cache-Control"] = "private, max-age=10";
            return Results.Bytes(jpeg, "image/jpeg");
        });

        // === Live Dynamic-Quality & Multi-FPS (5~60fps) Screen Wall MJPEG Stream (/api/v1/screen-wall/stream) ===
        _app.MapGet("/api/v1/screen-wall/stream", async (HttpContext ctx) =>
        {
            string auth = ctx.Request.Query["acctAuth"].FirstOrDefault()
                          ?? ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                ctx.Response.StatusCode = 401;
                await ctx.Response.WriteAsync("{\"ok\":false,\"error\":\"Unauthorized\"}", ctx.RequestAborted);
                return;
            }
            if (!_settings.Current.AllowIncomingRemote)
            {
                ctx.Response.StatusCode = 403;
                return;
            }

            string swClientName = ctx.Request.Query["clientName"].FirstOrDefault() ?? "";
            string swClientId = ctx.Request.Query["clientId"].FirstOrDefault() ?? "";
            string swClientOs = ctx.Request.Query["clientOs"].FirstOrDefault() ?? "";
            string swClientVer = ctx.Request.Query["clientVer"].FirstOrDefault() ?? "";
            if (!string.IsNullOrWhiteSpace(swClientName) || !string.IsNullOrWhiteSpace(swClientId))
            {
                RecordClientDevice(swClientId, swClientName, swClientOs, swClientVer, ctx.Connection.RemoteIpAddress);
            }

            int reqFps = 30;
            if (int.TryParse(ctx.Request.Query["fps"].FirstOrDefault(), out int parsedFps))
                reqFps = ScreenWallCaptureService.NormalizeFps(parsedFps);
            string quality = ScreenWallCaptureService.NormalizeQuality(ctx.Request.Query["quality"].FirstOrDefault());
            double minIntervalMs = 1000.0 / reqFps;

            ctx.Features.Get<Microsoft.AspNetCore.Http.Features.IHttpResponseBodyFeature>()?.DisableBuffering();
            ctx.Response.StatusCode = 200;
            ctx.Response.ContentType = "multipart/x-mixed-replace; boundary=novalinkframe";
            ctx.Response.Headers["Cache-Control"] = "no-store, no-cache, must-revalidate";
            ctx.Response.Headers["Pragma"] = "no-cache";
            ctx.Response.Headers["X-Accel-Buffering"] = "no";

            using var viewerReg = _screenWall.RegisterViewer(quality, reqFps);
            try
            {
                using var linkedStop = CancellationTokenSource.CreateLinkedTokenSource(ctx.RequestAborted, _app.Lifetime.ApplicationStopping);
                var ct = linkedStop.Token;
                long lastSeq = 0;
                var pacingSw = Stopwatch.StartNew();
                double lastSendMs = -1000.0;
                byte[] headerBuf = new byte[256];
                byte[] sendBuf = new byte[256 * 1024];

                while (!ct.IsCancellationRequested)
                {
                    var (seq, jpeg, fw, fh) = await _screenWall.WaitForFrameAsync(quality, lastSeq, 1000, ct).ConfigureAwait(false);
                    if (ct.IsCancellationRequested) break;
                    if (jpeg.Length == 0) continue;

                    double nowMs = pacingSw.Elapsed.TotalMilliseconds;
                    if (seq == lastSeq && (nowMs - lastSendMs) < Math.Max(450.0, minIntervalMs)) continue;

                    double sinceLast = nowMs - lastSendMs;
                    if (lastSendMs >= 0 && reqFps < 55 && sinceLast < (minIntervalMs - 2.0))
                    {
                        int waitMs = (int)Math.Floor(minIntervalMs - sinceLast);
                        if (waitMs >= 2)
                        {
                            await Task.Delay(waitMs, ct).ConfigureAwait(false);
                            (seq, jpeg, fw, fh) = await _screenWall.WaitForFrameAsync(quality, seq, 1, ct).ConfigureAwait(false);
                            if (jpeg.Length == 0) continue;
                        }
                    }

                    lastSeq = seq;
                    lastSendMs = pacingSw.Elapsed.TotalMilliseconds;

                    int hdrLen = Encoding.ASCII.GetBytes(
                        $"--novalinkframe\r\nContent-Type: image/jpeg\r\nContent-Length: {jpeg.Length}\r\nX-Frame-Width: {fw}\r\nX-Frame-Height: {fh}\r\n\r\n",
                        headerBuf);
                    int totalLen = hdrLen + jpeg.Length + MjpegCrLfBytes.Length;
                    if (sendBuf.Length < totalLen)
                        sendBuf = new byte[Math.Max(totalLen, sendBuf.Length * 2)];
                    Buffer.BlockCopy(headerBuf, 0, sendBuf, 0, hdrLen);
                    Buffer.BlockCopy(jpeg, 0, sendBuf, hdrLen, jpeg.Length);
                    Buffer.BlockCopy(MjpegCrLfBytes, 0, sendBuf, hdrLen + jpeg.Length, MjpegCrLfBytes.Length);
                    await ctx.Response.Body.WriteAsync(sendBuf.AsMemory(0, totalLen), ct).ConfigureAwait(false);
                    await ctx.Response.Body.FlushAsync(ct).ConfigureAwait(false);
                }
            }
            catch (OperationCanceledException) { }
            catch { }
        });

        // === Live Screen Wall Single JPEG Frame (/api/v1/screen-wall/frame) ===
        _app.MapGet("/api/v1/screen-wall/frame", async (HttpContext ctx) =>
        {
            string auth = ctx.Request.Query["acctAuth"].FirstOrDefault()
                          ?? ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "Unauthorized" }, statusCode: 401);
            }
            if (!_settings.Current.AllowIncomingRemote)
            {
                return Results.StatusCode(403);
            }
            string quality = ScreenWallCaptureService.NormalizeQuality(ctx.Request.Query["quality"].FirstOrDefault());
            bool wanFlag = string.Equals(ctx.Request.Query["wan"].FirstOrDefault(), "1", StringComparison.Ordinal);
            int reqFps = int.TryParse(ctx.Request.Query["fps"].FirstOrDefault(), out int parsedFps) && parsedFps > 0 ? parsedFps : 30;
            byte[] jpeg = await _screenWall.GetSingleFrameAsync(quality, ctx.RequestAborted, wanMode: wanFlag, requestedFps: reqFps);
            if (jpeg.Length == 0) return Results.StatusCode(503);
            ctx.Response.Headers["Cache-Control"] = "no-store, no-cache";
            return Results.Bytes(jpeg, "image/jpeg");
        });

        // === Two-Way Clipboard Sync (/api/v1/clipboard) ===
        _app.MapGet("/api/v1/clipboard", (HttpContext ctx) =>
        {
            string auth = ctx.Request.Query["auth"].FirstOrDefault()
                          ?? ctx.Request.Headers["X-MoonShine-Auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权访问剪贴板" }, statusCode: 401);
            }
            if (!_settings.Current.AllowClipboard)
            {
                return Results.Json(new { ok = false, disabled = true, seq = 0, text = "" }, statusCode: 403);
            }
            var (text, seq) = GetClipboardTextSafe();
            return Results.Json(new { ok = true, seq, text });
        });

        _app.MapPost("/api/v1/clipboard", async (HttpContext ctx) =>
        {
            string auth = ctx.Request.Query["auth"].FirstOrDefault()
                          ?? ctx.Request.Headers["X-MoonShine-Auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权写入剪贴板" }, statusCode: 401);
            }
            if (!_settings.Current.AllowClipboard)
            {
                return Results.Json(new { ok = false, disabled = true, error = "电脑端已关闭双向剪贴板同步" }, statusCode: 403);
            }
            using var reader = new StreamReader(ctx.Request.Body, Encoding.UTF8);
            string body = await reader.ReadToEndAsync(ctx.RequestAborted);
            string? text = null;
            bool alsoPaste = false;
            try
            {
                using var doc = JsonDocument.Parse(body);
                if (doc.RootElement.TryGetProperty("text", out var tEl) && tEl.ValueKind == JsonValueKind.String)
                    text = tEl.GetString();
                if (doc.RootElement.TryGetProperty("paste", out var pEl) && pEl.ValueKind == JsonValueKind.True)
                    alsoPaste = true;
            }
            catch { }

            if (text == null)
            {
                var (curText, curSeq) = GetClipboardTextSafe();
                return Results.Json(new { ok = true, seq = curSeq, text = curText });
            }
            if (text.Length > 65536) text = text[..65536];
            long seq = SetClipboardTextSafe(text);
            if (alsoPaste) TriggerHostCtrlV();
            return Results.Json(new { ok = true, seq });
        });

        // Security hardening: require valid pairing/auth token on /api/v1/info & /api/v1/status
        // so unauthenticated LAN scanners cannot enumerate this PC's hostname, deviceId, or IPv6!
        _app.MapGet("/api/v1/info", (HttpContext ctx) =>
        {
            string auth = ctx.Request.Query["auth"].FirstOrDefault()
                          ?? ctx.Request.Headers["X-MoonShine-Auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, requiresPairing = true, error = "首次连接请扫码或输入配对码" }, statusCode: 401);
            }
            return Results.Json(new
            {
                ok = true,
                version = AppSettings.AppVersionString,
                deviceId = _settings.Current.DeviceId,
                hostName = _settings.Current.EffectiveDeviceName,
                sunshineRunning = _sunshine.IsRunning,
                sunshineReady = _sunshine.IsReady,
                encoder = _sunshine.DetectedEncoderSummary,
                wanReady = _wan.IsHostRunning && _settings.Current.EnableWanDirect,
                publicIpv6 = _wan.PublicIpv6,
                natType = _wan.DetectedNatType,
                coordPort = _settings.Current.CoordinatorPort,
                udpPort = _wan.ListenUdpPort,
                lanIps = LanDiscoveryService.GetActiveLanIPv4Addresses()
            });
        });

        _app.MapGet("/api/v1/status", (HttpContext ctx) =>
        {
            string auth = ctx.Request.Query["auth"].FirstOrDefault()
                          ?? ctx.Request.Headers["X-MoonShine-Auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, requiresPairing = true, error = "未配对设备禁止探测状态" }, statusCode: 401);
            }
            return Results.Json(new
            {
                ok = true,
                version = AppSettings.AppVersionString,
                deviceId = _settings.Current.DeviceId,
                hostName = _settings.Current.EffectiveDeviceName,
                sunshineRunning = _sunshine.IsRunning,
                sunshineReady = _sunshine.IsReady,
                wanReady = _wan.IsHostRunning && _settings.Current.EnableWanDirect,
                lanIps = LanDiscoveryService.GetActiveLanIPv4Addresses()
            });
        });

        _app.MapPost("/api/v1/devices/heartbeat", async (HttpContext ctx) =>
        {
            try
            {
                var hb = await JsonSerializer.DeserializeAsync<DeviceHeartbeatRequest>(ctx.Request.Body,
                    new JsonSerializerOptions { PropertyNameCaseInsensitive = true }, ctx.RequestAborted);
                if (hb != null)
                {
                    string auth = hb.Auth ?? ctx.Request.Query["auth"].FirstOrDefault() ?? "";
                    if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
                    {
                        return Results.Json(new { ok = false, error = "Unauthorized" }, statusCode: 401);
                    }
                    RecordClientDevice(hb.DeviceId, hb.Name, hb.Os, hb.Version, ctx.Connection.RemoteIpAddress, hb.DeviceCode);
                }
                return Results.Json(new { ok = true });
            }
            catch
            {
                return Results.BadRequest(new { ok = false });
            }
        });

        _app.MapPost("/api/v1/autopair", async (HttpContext ctx) =>
        {
            if (!_settings.Current.AllowIncomingRemote)
            {
                return Results.Json(new { ok = false, error = "本机已关闭「允许被控」开关" }, statusCode: 403);
            }

            AutoPairRequest? req;
            try
            {
                req = await JsonSerializer.DeserializeAsync<AutoPairRequest>(ctx.Request.Body, new JsonSerializerOptions
                {
                    PropertyNameCaseInsensitive = true
                }, ctx.RequestAborted);
            }
            catch
            {
                return Results.BadRequest(new { ok = false, error = "Invalid JSON payload" });
            }

            if (req == null || string.IsNullOrWhiteSpace(req.Pin) || req.Pin.Length != 4 || !req.Pin.All(char.IsDigit))
            {
                return Results.BadRequest(new { ok = false, error = "PIN 必须为 4 位数字" });
            }

            if (!IsAuthorized(req.Auth, ctx.Connection.RemoteIpAddress, out bool usedTempPasscode))
            {
                _log($"[AutoPair] 拒绝未授权配对请求 (来源={ctx.Connection.RemoteIpAddress}, 客户端={req.ClientName})");
                return Results.Json(new { ok = false, error = "连接密码不正确或已过期" }, statusCode: 401);
            }

            if (!await _sunshine.CheckServerInfoAsync(ctx.RequestAborted))
            {
                return Results.Json(new { ok = false, error = "Sunshine 串流内核正在初始化，请稍候 3 秒重试" }, statusCode: 503);
            }

            string? reqIp = ctx.Connection.RemoteIpAddress?.MapToIPv4().ToString();
            string clientName = string.IsNullOrWhiteSpace(req.ClientName) ? "MoonShine-Client" : req.ClientName.Trim();
            var (ok, msg) = await _sunshine.SubmitPinAsync(req.Pin, clientName, reqIp, ctx.RequestAborted);
            if (!ok)
            {
                return Results.Json(new { ok = false, error = msg }, statusCode: 502);
            }

            // Record paired device in Device Management registry!
            string inferredOs = string.IsNullOrWhiteSpace(req.Os)
                ? (clientName.Contains("PC", StringComparison.OrdinalIgnoreCase) ? "Windows"
                   : clientName.Contains("iOS", StringComparison.OrdinalIgnoreCase) ? "iOS" : "Android")
                : req.Os.Trim();
            string cleanDisplayName = clientName.StartsWith("MoonShine-", StringComparison.OrdinalIgnoreCase)
                ? clientName["MoonShine-".Length..]
                : clientName;

            string matchedUuid = "";
            try
            {
                var paired = await _sunshine.GetPairedClientsAsync(ctx.RequestAborted);
                matchedUuid = paired.LastOrDefault(c => string.Equals(c.Name, clientName, StringComparison.OrdinalIgnoreCase))?.Uuid ?? "";
            }
            catch { }

            _settings.UpsertKnownDevice(new KnownDeviceRecord
            {
                Name = cleanDisplayName,
                OsType = inferredOs,
                ClientVersion = string.IsNullOrWhiteSpace(req.Version) ? AppSettings.AppVersionString : req.Version.Trim(),
                LastIp = reqIp ?? "",
                SunshineCertUuid = matchedUuid
            });
            DevicesUpdated?.Invoke();

            if (usedTempPasscode && string.Equals(_settings.Current.PasscodePolicy, "once", StringComparison.OrdinalIgnoreCase))
            {
                _settings.RefreshPasscode();
                PasscodeAutoRotated?.Invoke();
                _log("[安全] 一次性临时密码已使用，已自动刷新新密码");
            }

            return Results.Json(new { ok = true, message = msg });
        });

        // === Auto-Create Virtual Display & Match Connected Phone Resolution (Fullscreen) ===
        _app.MapPost("/api/v1/prepare-display", async (HttpContext ctx) =>
        {
            var req = await JsonSerializer.DeserializeAsync<PrepareDisplayRequest>(ctx.Request.Body,
                new JsonSerializerOptions { PropertyNameCaseInsensitive = true }, ctx.RequestAborted);
            if (req == null)
            {
                return Results.Json(new { ok = false, error = "参数无效" }, statusCode: 400);
            }
            if (!_settings.Current.AllowIncomingRemote)
            {
                return Results.Json(new { ok = false, error = "电脑端已关闭远程连接权限" }, statusCode: 403);
            }
            if (_isPreLoginServiceHost)
            {
                return Results.Json(new { ok = true, virtualDisplayActive = false, freshlyActivated = false, reloadedSunshine = false, deviceName = "", width = req.Width, height = req.Height, fps = req.Fps });
            }
            if (!IsAuthorized(req.Auth, ctx.Connection.RemoteIpAddress, out _, req.ClientCertSha256, allowStaleTokenFallback: true))
            {
                _log($"[自动虚拟屏] 拒绝未授权 prepare-display 请求 (来源={ctx.Connection.RemoteIpAddress}, 客户端={req.ClientName})");
                return Results.Json(new { ok = false, error = "未授权操作" }, statusCode: 401);
            }

            // Immediately cancel any pending auto-close timer (e.g. quality switch or quick reconnect)
            CancelPendingVddAutoClose();
            CancelVddOrphanWatch();

            if (!string.IsNullOrWhiteSpace(req.ClientName) || !string.IsNullOrWhiteSpace(req.ClientId))
            {
                if (!string.IsNullOrWhiteSpace(req.ClientName))
                    _sunshine.ActiveClientLabel = req.ClientName.Trim();
                RecordClientDevice(req.ClientId, req.ClientName, req.Os, req.Version, ctx.Connection.RemoteIpAddress);
            }

            int w = req.Width >= 640 ? req.Width : 2352;
            int h = req.Height >= 480 ? req.Height : 1080;
            int hz = req.Fps >= 30 ? req.Fps : 60;
            int pw = req.PhoneW >= 640 ? req.PhoneW : w;
            int ph = req.PhoneH >= 480 ? req.PhoneH : h;
            int reqDpi = req.DpiScale >= 100 ? Math.Clamp(req.DpiScale, 100, 250) : 0;
            if (reqDpi >= 100 && _settings.Current.PreferredVirtualDpiScale != reqDpi)
            {
                _settings.Current.PreferredVirtualDpiScale = reqDpi;
                _settings.Save();
            }
            int effDpi = reqDpi >= 100
                ? reqDpi
                : (_settings.Current.PreferredVirtualDpiScale >= 100 ? Math.Clamp(_settings.Current.PreferredVirtualDpiScale, 100, 250) : 0);
            long dpiGen = Interlocked.Increment(ref _dpiChangeGeneration);

            _log($"[自动虚拟屏] 收到客户端 ({req.ClientName ?? "Mobile"} @ {ctx.Connection.RemoteIpAddress}) 虚拟屏锁定请求: {w}×{h}@{hz}Hz (HDR={req.Hdr}, DPI={(effDpi >= 100 ? effDpi + "%" : "auto")})");

            var (active, freshlyActivated, devName) = await VirtualDisplayManager.EnsurePhoneFullscreenVirtualDisplayAsync(
                _extractor.VddDir, w, h, hz, pw, ph, _log, ctx.RequestAborted, req.Hdr, effDpi);

            bool reloadedSunshine = false;
            if (active)
            {
                _vddOpenedForRemoteSession = true;
                bool needRestart = freshlyActivated
                                   || !_sunshine.IsBoundToVirtualDisplay
                                   || !string.Equals(_sunshine.BoundVirtualDisplayName, devName, StringComparison.OrdinalIgnoreCase)
                                   || !_settings.Current.UseVirtualDisplay
                                   || string.IsNullOrWhiteSpace(_settings.Current.VirtualDisplayOutputName);
                if (needRestart)
                {
                    _settings.Current.UseVirtualDisplay = true;
                    _settings.Current.AutoMatchClientResolution = true;
                    if (string.Equals(_settings.Current.DisplayMode, "physical", StringComparison.OrdinalIgnoreCase))
                    {
                        _settings.Current.DisplayMode = "virtual_primary";
                    }
                    _settings.Save();
                    await _sunshine.RestartAsync(ctx.RequestAborted);
                    reloadedSunshine = true;
                }
                if (effDpi >= 100 && !string.IsNullOrEmpty(devName))
                    SchedulePostSettleDpiGuard(devName, effDpi, dpiGen);
                ArmVddOrphanWatch(TimeSpan.FromSeconds(50));
                VirtualDisplayStateChanged?.Invoke();
            }
            else if (effDpi >= 100)
            {
                string physDev = ResolveTargetDpiDevice(VirtualDisplayManager.InspectStatus(), "");
                if (!string.IsNullOrEmpty(physDev))
                    VirtualDisplayManager.TrySetDisplayDpiScale(physDev, effDpi, _log);
            }

            int appliedDpi = (!string.IsNullOrEmpty(devName) && VirtualDisplayManager.TryGetDisplayDpiScale(devName, out int adp)) ? adp : (effDpi >= 100 ? effDpi : 100);
            return Results.Json(new
            {
                ok = true,
                virtualDisplayActive = active,
                freshlyActivated,
                reloadedSunshine,
                deviceName = devName,
                width = w,
                height = h,
                fps = hz,
                dpiScale = appliedDpi
            });
        });

        // === Auto-Close Virtual Display on Client Explicit Disconnect ===
        _app.MapPost("/api/v1/release-display", async (HttpContext ctx) =>
        {
            ReleaseDisplayRequest? req = null;
            try
            {
                req = await JsonSerializer.DeserializeAsync<ReleaseDisplayRequest>(ctx.Request.Body,
                    new JsonSerializerOptions { PropertyNameCaseInsensitive = true }, ctx.RequestAborted);
            }
            catch { }

            if (!_settings.Current.AllowIncomingRemote)
            {
                return Results.Json(new { ok = false, error = "电脑端已关闭远程连接权限" }, statusCode: 403);
            }
            if (_isPreLoginServiceHost)
            {
                return Results.Json(new { ok = true, scheduledClose = false });
            }
            string auth = req?.Auth ?? ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, req?.ClientCertSha256, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权操作" }, statusCode: 401);
            }

            bool scheduled = false;
            if (_settings.Current.AutoCloseVirtualDisplayOnDisconnect)
            {
                ScheduleVddAutoClose(TimeSpan.FromSeconds(0.3), "收到客户端主动断开通知", explicitRelease: true);
                scheduled = true;
            }
            else
            {
                _ = Task.Run(async () =>
                {
                    try { await _sunshine.CloseActiveAppAsync().ConfigureAwait(false); } catch { }
                    if (!_sunshine.IsClientStreaming) _screenWall.SetYieldDxgiToStream(false);
                });
            }
            return Results.Json(new { ok = true, scheduledClose = scheduled });
        });

        // === Remote Control Quick Actions (Lock / Host Mute / Privacy Black Screen / Displays) ===
        _app.MapGet("/api/v1/displays", (HttpContext ctx) =>
        {
            string auth = ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权访问显示器列表" }, statusCode: 401);
            }
            var vdd = VirtualDisplayManager.InspectStatus();
            var list = vdd.AllOutputs.Where(d => d.IsAttached).Select(d => new
            {
                name = d.DeviceName,
                friendly = string.IsNullOrWhiteSpace(d.MonitorName) ? d.AdapterName : d.MonitorName,
                isVirtual = d.IsVirtual,
                isPrimary = d.IsPrimary,
                width = d.Width,
                height = d.Height,
                hz = d.RefreshRate,
                dpiScale = VirtualDisplayManager.TryGetDisplayDpiScale(d.DeviceName, out int dp) ? dp : 100
            }).ToList();
            string curActiveDev = !string.IsNullOrWhiteSpace(_sunshine.ActiveDisplayDeviceName)
                ? _sunshine.ActiveDisplayDeviceName
                : (vdd.AllOutputs.FirstOrDefault(o => o.IsAttached && o.IsVirtual)?.DeviceName
                   ?? vdd.AllOutputs.FirstOrDefault(o => o.IsAttached && o.IsPrimary)?.DeviceName ?? "");
            int activeDpiScale = VirtualDisplayManager.TryGetDisplayDpiScale(curActiveDev, out int adp) ? adp : 100;
            return Results.Json(new
            {
                ok = true,
                hasVirtual = vdd.HasActiveMttVdd,
                activeDisplay = _sunshine.ActiveDisplayDeviceName,
                activeDpiScale,
                privacyMode = _settings.Current.PrivacyBlackScreen,
                displayMode = _settings.Current.DisplayMode,
                displays = list
            });
        });

        _app.MapPost("/api/v1/set-dpi", async (HttpContext ctx) =>
        {
            if (!_settings.Current.AllowIncomingRemote)
            {
                return Results.Json(new { ok = false, error = "电脑端已关闭远程连接权限" }, statusCode: 403);
            }
            string auth = ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            int reqScale = 100;
            string reqDev = "";
            try
            {
                using var doc = await JsonDocument.ParseAsync(ctx.Request.Body, cancellationToken: ctx.RequestAborted);
                if (string.IsNullOrEmpty(auth) && doc.RootElement.TryGetProperty("auth", out var aEl))
                    auth = aEl.GetString() ?? "";
                if (doc.RootElement.TryGetProperty("scale", out var sEl) && sEl.TryGetInt32(out int sv))
                    reqScale = sv;
                if (doc.RootElement.TryGetProperty("deviceName", out var dEl))
                    reqDev = (dEl.GetString() ?? "").Trim();
            }
            catch { }
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权调整缩放" }, statusCode: 401);
            }
            reqScale = Math.Clamp(reqScale, 100, 250);
            var vdd = VirtualDisplayManager.InspectStatus();
            string targetDev = ResolveTargetDpiDevice(vdd, reqDev);
            if (string.IsNullOrEmpty(targetDev))
            {
                return Results.Json(new { ok = false, error = "未找到活动显示器" }, statusCode: 404);
            }
            Interlocked.Increment(ref _dpiChangeGeneration);
            bool ok = VirtualDisplayManager.TrySetDisplayDpiScale(targetDev, reqScale, out int appliedPct, _log);
            if (ok)
            {
                _settings.Current.PreferredVirtualDpiScale = appliedPct;
                _settings.Save();
            }
            return Results.Json(new { ok, scale = appliedPct, deviceName = targetDev }, statusCode: ok ? 200 : 500);
        });

        _app.MapPost("/api/v1/switch-display", async (HttpContext ctx) =>
        {
            if (!_settings.Current.AllowIncomingRemote)
            {
                return Results.Json(new { ok = false, error = "电脑端已关闭远程连接权限" }, statusCode: 403);
            }
            string auth = ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            string targetDev = "";
            try
            {
                using var doc = await JsonDocument.ParseAsync(ctx.Request.Body, cancellationToken: ctx.RequestAborted);
                if (string.IsNullOrEmpty(auth) && doc.RootElement.TryGetProperty("auth", out var aEl))
                    auth = aEl.GetString() ?? "";
                if (doc.RootElement.TryGetProperty("deviceName", out var dEl))
                    targetDev = (dEl.GetString() ?? "").Trim();
            }
            catch { }
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权切换显示器" }, statusCode: 401);
            }
            var vdd = VirtualDisplayManager.InspectStatus();
            var matched = string.IsNullOrEmpty(targetDev)
                ? null
                : vdd.AllOutputs.FirstOrDefault(o => o.IsAttached && string.Equals(o.DeviceName, targetDev, StringComparison.OrdinalIgnoreCase));
            if (!string.IsNullOrEmpty(targetDev) && matched == null)
            {
                return Results.Json(new { ok = false, error = $"未找到显示器 {targetDev}" }, statusCode: 404);
            }
            _sunshine.SelectCaptureDisplay(matched?.DeviceName ?? "");
            return Results.Json(new
            {
                ok = true,
                deviceName = matched?.DeviceName ?? "",
                width = matched?.Width ?? 0,
                height = matched?.Height ?? 0,
                hz = matched?.RefreshRate ?? 0
            });
        });

        _app.MapPost("/api/v1/remote-action", async (HttpContext ctx) =>
        {
            var req = await JsonSerializer.DeserializeAsync<RemoteActionRequest>(ctx.Request.Body,
                new JsonSerializerOptions { PropertyNameCaseInsensitive = true }, ctx.RequestAborted);
            if (req == null || string.IsNullOrWhiteSpace(req.Action))
            {
                return Results.Json(new { ok = false, error = "缺少操作指令" }, statusCode: 400);
            }
            if (!_settings.Current.AllowIncomingRemote)
            {
                return Results.Json(new { ok = false, error = "电脑端已关闭远程连接权限" }, statusCode: 403);
            }
            if (_isPreLoginServiceHost)
            {
                return Results.Json(new { ok = false, error = "预登录服务模式暂不支持桌面快捷操作" }, statusCode: 409);
            }
            if (!IsAuthorized(req.Auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权操作" }, statusCode: 401);
            }

            string act = req.Action.Trim().ToLowerInvariant();
            if (act is "lock" or "sleep" or "reboot" or "shutdown" && !_settings.Current.AllowRemotePower)
            {
                return Results.Json(new { ok = false, error = "电脑端安全设置中尚未开启「允许远程锁屏 / 电源指令」" }, statusCode: 403);
            }
            switch (act)
            {
                case "lock":
                    _log("[远程安全] 应客户端请求，立即锁定本机 Windows 屏幕");
                    SystemIntegrationService.LockLocalWorkstation();
                    return Results.Json(new { ok = true, message = "已锁定被控端屏幕" });
                case "cad":
                    bool cadOk = DesktopSwitcher.TrySendCtrlAltDel();
                    _log($"[远程安全] 发送 Ctrl+Alt+Del 安全解锁指令: {(cadOk ? "已发送" : "需要后台服务权限")}");
                    return Results.Json(new { ok = cadOk, message = cadOk ? "已发送 Ctrl+Alt+Del 指令" : "请在电脑端开启开机自启守护服务" });
                case "mute":
                    bool muted = SystemIntegrationService.SetHostSpeakerMute(true);
                    _log($"[远程安全] 被控端扬声器静音: {(muted ? "已静音" : "尝试失败")}");
                    return Results.Json(new { ok = muted, message = muted ? "被控端已静音" : "无法控制本机音量" });
                case "unmute":
                    bool unmuted = SystemIntegrationService.SetHostSpeakerMute(false);
                    _log($"[远程安全] 被控端扬声器声音恢复: {(unmuted ? "已恢复" : "尝试失败")}");
                    return Results.Json(new { ok = unmuted, message = unmuted ? "被控端声音已恢复" : "无法控制本机音量" });
                case "privacy_on":
                case "privacy_off":
                    bool enablePriv = act == "privacy_on";
                    bool curtainOk = PrivacyCurtainOverlay.SetEnabled(enablePriv);
                    if (!curtainOk && enablePriv)
                    {
                        return Results.Json(new { ok = false, error = "当前锁屏/系统服务环境或系统版本不支持硬件防窥遮蔽（WDA_EXCLUDEFROMCAPTURE），未遮蔽本地屏幕" }, statusCode: 503);
                    }
                    _settings.Current.PrivacyBlackScreen = enablePriv;
                    _settings.Save();
                    _log($"[远程安全] UU 级硬件隐私防窥屏: {(enablePriv ? "已开启" : "已关闭")}");
                    return Results.Json(new { ok = true, message = enablePriv ? "已开启防窥隐私屏（本地黑屏、远控清晰）" : "已关闭隐私屏，恢复本地显示" });
                case "sleep":
                    _log("[远程电源] 应客户端请求，进入休眠状态");
                    _ = Task.Run(async () => { await Task.Delay(350); SystemIntegrationService.SuspendLocalWorkstation(); });
                    return Results.Json(new { ok = true, message = "被控端即将进入休眠" });
                case "reboot":
                    _log("[远程电源] 应客户端请求，3 秒后重启电脑");
                    _ = Task.Run(async () => { await Task.Delay(350); SystemIntegrationService.RebootOrShutdown(reboot: true); });
                    return Results.Json(new { ok = true, message = "被控端将在 3 秒后重启" });
                case "shutdown":
                    _log("[远程电源] 应客户端请求，3 秒后关闭电脑");
                    _ = Task.Run(async () => { await Task.Delay(350); SystemIntegrationService.RebootOrShutdown(reboot: false); });
                    return Results.Json(new { ok = true, message = "被控端将在 3 秒后关机" });
                default:
                    return Results.Json(new { ok = false, error = $"不支持的操作: {act}" }, statusCode: 400);
            }
        });

        // === Bidirectional File Transfer API ===
        _app.MapGet("/api/v1/files/list", (HttpContext ctx) =>
        {
            if (_isPreLoginServiceHost || !_settings.Current.AllowFileTransfer)
            {
                return Results.Json(new { ok = false, error = "电脑端已禁止文件传输" }, statusCode: 403);
            }
            string auth = ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权访问文件列表" }, statusCode: 401);
            }
            var shared = _transfers.GetSharedOutgoingFiles().Select(f => new
            {
                id = f.Id,
                name = f.FileName,
                size = f.SizeBytes,
                sizeText = f.FormattedSize,
                timestamp = f.TimestampUtc.ToLocalTime().ToString("MM-dd HH:mm")
            });
            return Results.Json(new { ok = true, files = shared });
        });

        _app.MapPost("/api/v1/files/upload", async (HttpContext ctx) =>
        {
            if (_isPreLoginServiceHost || !_settings.Current.AllowFileTransfer)
            {
                return Results.Json(new { ok = false, error = "电脑端已禁止文件传输" }, statusCode: 403);
            }
            string auth = ctx.Request.Query["auth"].FirstOrDefault()
                          ?? ctx.Request.Headers["X-MoonShine-Auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权上传文件" }, statusCode: 401);
            }

            string rawName = ctx.Request.Query["name"].FirstOrDefault() ?? "upload.bin";
            string peer = ctx.Request.Query["peer"].FirstOrDefault()
                          ?? ctx.Connection.RemoteIpAddress?.MapToIPv4().ToString() ?? "远程设备";

            var rec = await _transfers.SaveIncomingStreamAsync(rawName, ctx.Request.Body, peer, ctx.RequestAborted);
            return Results.Json(new
            {
                ok = true,
                id = rec.Id,
                fileName = rec.FileName,
                size = rec.SizeBytes
            });
        });

        _app.MapGet("/api/v1/files/download/{id}", (string id, HttpContext ctx) =>
        {
            if (_isPreLoginServiceHost || !_settings.Current.AllowFileTransfer)
            {
                return Results.Json(new { ok = false, error = "电脑端已禁止文件传输" }, statusCode: 403);
            }
            string auth = ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权下载" }, statusCode: 401);
            }
            var rec = _transfers.FindById(id);
            if (rec == null || rec.Direction != "send" || !File.Exists(rec.FullPath))
            {
                return Results.NotFound(new { ok = false, error = "文件不存在或已被移除" });
            }
            return Results.File(rec.FullPath, "application/octet-stream", rec.FileName, enableRangeProcessing: true);
        });

        _app.MapPost("/api/v1/files/remove", async (HttpContext ctx) =>
        {
            if (_isPreLoginServiceHost || !_settings.Current.AllowFileTransfer)
            {
                return Results.Json(new { ok = false, error = "电脑端已禁止文件传输" }, statusCode: 403);
            }
            string auth = ctx.Request.Query["auth"].FirstOrDefault()
                          ?? ctx.Request.Headers["X-MoonShine-Auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权移除文件" }, statusCode: 401);
            }
            string id = ctx.Request.Query["id"].FirstOrDefault() ?? "";
            if (string.IsNullOrWhiteSpace(id))
            {
                try
                {
                    using var doc = await JsonDocument.ParseAsync(ctx.Request.Body, cancellationToken: ctx.RequestAborted);
                    if (doc.RootElement.TryGetProperty("id", out var iEl)) id = iEl.GetString() ?? "";
                }
                catch { }
            }
            bool removed = _transfers.RemoveRecord(id);
            return Results.Json(new { ok = removed });
        });

        _app.MapPost("/api/v1/power/lock", (HttpContext ctx) =>
        {
            if (!_settings.Current.AllowRemotePower)
            {
                return Results.Json(new { ok = false, error = "电脑端未开启远程电源/锁屏权限" }, statusCode: 403);
            }
            string auth = ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _))
            {
                return Results.Json(new { ok = false, error = "未授权" }, statusCode: 401);
            }
            _log("[远程操作] 收到合法远程锁屏指令");
            SystemIntegrationService.LockLocalWorkstation();
            return Results.Json(new { ok = true });
        });

        _app.MapPost("/api/v1/wol", async (HttpContext ctx) =>
        {
            if (!_settings.Current.EnableWakeOnLan)
            {
                return Results.Json(new { ok = false, error = "电脑端尚未开启远程开机唤醒 (WOL)" }, statusCode: 403);
            }
            var req = await JsonSerializer.DeserializeAsync<WolRequest>(ctx.Request.Body,
                new JsonSerializerOptions { PropertyNameCaseInsensitive = true }, ctx.RequestAborted);
            if (req == null || string.IsNullOrWhiteSpace(req.Mac))
            {
                return Results.Json(new { ok = false, error = "缺少 MAC 地址" }, statusCode: 400);
            }
            if (!IsAuthorized(req.Auth, ctx.Connection.RemoteIpAddress, out _))
            {
                return Results.Json(new { ok = false, error = "未授权操作" }, statusCode: 401);
            }
            try
            {
                await SystemIntegrationService.SendWakeOnLanAsync(req.Mac.Trim());
                _log($"[远程开机] 已发送 WOL 魔术包 -> {req.Mac.Trim()}");
                return Results.Json(new { ok = true, mac = req.Mac.Trim() });
            }
            catch (Exception ex)
            {
                return Results.Json(new { ok = false, error = ex.Message }, statusCode: 400);
            }
        });

        _app.MapPost("/api/v1/terminal/exec", async (HttpContext ctx) =>
        {
            if (_isPreLoginServiceHost || !_settings.Current.AllowRemoteTerminal)
            {
                return Results.Json(new { ok = false, error = "电脑端安全设置中尚未开启「允许远程终端执行」" }, statusCode: 403);
            }
            var req = await JsonSerializer.DeserializeAsync<TerminalExecRequest>(ctx.Request.Body,
                new JsonSerializerOptions { PropertyNameCaseInsensitive = true }, ctx.RequestAborted);
            if (req == null || string.IsNullOrWhiteSpace(req.Command))
            {
                return Results.Json(new { ok = false, error = "缺少执行命令" }, statusCode: 400);
            }
            if (!IsAuthorized(req.Auth, ctx.Connection.RemoteIpAddress, out _))
            {
                return Results.Json(new { ok = false, error = "未授权访问远程终端" }, statusCode: 401);
            }
            Process? proc = null;
            try
            {
                string encoded = Convert.ToBase64String(Encoding.Unicode.GetBytes(req.Command));
                proc = Process.Start(new ProcessStartInfo
                {
                    FileName = "powershell.exe",
                    Arguments = $"-NoProfile -NonInteractive -EncodedCommand {encoded}",
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true
                });
                if (proc == null) return Results.Json(new { ok = false, error = "无法启动 PowerShell" }, statusCode: 500);

                using var cts = CancellationTokenSource.CreateLinkedTokenSource(ctx.RequestAborted);
                cts.CancelAfter(TimeSpan.FromSeconds(10));
                var outTask = proc.StandardOutput.ReadToEndAsync(cts.Token);
                var errTask = proc.StandardError.ReadToEndAsync(cts.Token);
                await proc.WaitForExitAsync(cts.Token);
                string stdout = await outTask;
                string stderr = await errTask;
                if (stdout.Length > 16384) stdout = stdout[..16384] + "\n...[已截断]";
                if (stderr.Length > 8192) stderr = stderr[..8192] + "\n...[已截断]";
                _log($"[远程终端] 执行命令 (exit={proc.ExitCode}): {req.Command.Trim()}");
                return Results.Json(new { ok = true, exitCode = proc.ExitCode, stdout, stderr });
            }
            catch (OperationCanceledException)
            {
                try { if (proc is { HasExited: false }) proc.Kill(entireProcessTree: true); } catch { }
                return Results.Json(new { ok = false, error = "命令执行超时 (10s)" }, statusCode: 408);
            }
            catch (Exception ex)
            {
                try { if (proc is { HasExited: false }) proc.Kill(entireProcessTree: true); } catch { }
                return Results.Json(new { ok = false, error = ex.Message }, statusCode: 500);
            }
            finally
            {
                proc?.Dispose();
            }
        });

        // === Quick Launch Apps API (快速启动同步与远程拉起) ===
        _app.MapGet("/api/v1/quicklaunch/list", (HttpContext ctx) =>
        {
            string auth = ctx.Request.Query["acctAuth"].FirstOrDefault()
                          ?? ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            if (!IsAuthorized(auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权访问快速启动列表" }, statusCode: 401);
            }
            var apps = _settings.Current.QuickLaunchApps.Select(a => new
            {
                id = a.Id,
                name = a.Name,
                exePath = a.ExePath,
                iconEmoji = a.IconEmoji
            });
            return Results.Json(new { ok = true, apps });
        });

        _app.MapPost("/api/v1/quicklaunch/run", async (HttpContext ctx) =>
        {
            if (_isPreLoginServiceHost || !_settings.Current.AllowIncomingRemote)
            {
                return Results.Json(new { ok = false, error = "当前状态下禁止启动本地应用" }, statusCode: 403);
            }
            var req = await JsonSerializer.DeserializeAsync<QuickLaunchRunRequest>(ctx.Request.Body,
                new JsonSerializerOptions { PropertyNameCaseInsensitive = true }, ctx.RequestAborted);
            if (req == null || string.IsNullOrWhiteSpace(req.Id))
            {
                return Results.Json(new { ok = false, error = "缺少应用 ID" }, statusCode: 400);
            }
            if (!IsAuthorized(req.Auth, ctx.Connection.RemoteIpAddress, out _, allowStaleTokenFallback: true))
            {
                return Results.Json(new { ok = false, error = "未授权启动应用" }, statusCode: 401);
            }
            var item = _settings.Current.QuickLaunchApps.FirstOrDefault(a => string.Equals(a.Id, req.Id.Trim(), StringComparison.OrdinalIgnoreCase));
            if (item == null || string.IsNullOrWhiteSpace(item.ExePath))
            {
                return Results.Json(new { ok = false, error = "未找到该快速启动应用" }, statusCode: 404);
            }
            try
            {
                Process.Start(new ProcessStartInfo
                {
                    FileName = item.ExePath,
                    Arguments = item.Args ?? "",
                    UseShellExecute = true
                });
                _log($"[快速启动] 应远程请求启动应用: {item.Name}");
                return Results.Json(new { ok = true, name = item.Name });
            }
            catch (Exception ex)
            {
                return Results.Json(new { ok = false, error = ex.Message }, statusCode: 500);
            }
        });

        _app.MapGet("/download/apk", () =>
        {
            if (!File.Exists(_extractor.AndroidApkPath))
            {
                return Results.NotFound(new { error = "未找到安卓一体端 APK" });
            }
            return Results.File(_extractor.AndroidApkPath, "application/vnd.android.package-archive", "MoonShineLink-Android.apk", enableRangeProcessing: true);
        });

        _app.MapGet("/connect", (HttpContext ctx) =>
        {
            string id = ctx.Request.Query["id"].FirstOrDefault() ?? _settings.Current.DeviceId;
            string ip = ctx.Request.Query["ip"].FirstOrDefault()
                        ?? LanDiscoveryService.GetActiveLanIPv4Addresses().FirstOrDefault()
                        ?? ctx.Request.Host.Host;
            string name = ctx.Request.Query["name"].FirstOrDefault() ?? _settings.Current.EffectiveDeviceName;
            string auth = ctx.Request.Query["auth"].FirstOrDefault() ?? "";
            int hp = int.TryParse(ctx.Request.Query["hp"].FirstOrDefault(), out var hpv) ? hpv : _settings.Current.SunshineHttpPort;
            int hsp = int.TryParse(ctx.Request.Query["hsp"].FirstOrDefault(), out var hspv) ? hspv : _settings.Current.SunshineHttpsPort;
            int cp = int.TryParse(ctx.Request.Query["cp"].FirstOrDefault(), out var cpv) ? cpv : _settings.Current.CoordinatorPort;

            string relay = ctx.Request.Query["r"].FirstOrDefault() ?? ctx.Request.Query["relay"].FirstOrDefault() ?? "";
            string ipv6 = ctx.Request.Query["ipv6"].FirstOrDefault() ?? _wan.PublicIpv6;
            string relaySuffix = string.IsNullOrWhiteSpace(relay) ? "" : $"&r={Uri.EscapeDataString(relay)}";
            string v6Suffix = string.IsNullOrWhiteSpace(ipv6) ? "" : $"&ipv6={Uri.EscapeDataString(ipv6)}";
            string deepLink = $"moonshine://connect?id={Uri.EscapeDataString(id)}&ip={Uri.EscapeDataString(ip)}&name={Uri.EscapeDataString(name)}&auth={Uri.EscapeDataString(auth)}&hp={hp}&hsp={hsp}&cp={cp}&v7=1&up={_wan.ListenUdpPort}{v6Suffix}{relaySuffix}";
            string html = BuildMobileLandingHtml(name, id, ip, deepLink, auth);
            return Results.Content(html, "text/html; charset=utf-8");
        });

        await _app.StartAsync(ct);
        _log($"自动配对、设备协同与文件传输服务已启动: http://0.0.0.0:{_settings.Current.CoordinatorPort}");
    }

    private static readonly Lazy<HashSet<string>> CachedLocalIps = new(() =>
    {
        var set = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        try
        {
            foreach (var ni in System.Net.NetworkInformation.NetworkInterface.GetAllNetworkInterfaces())
            {
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address != null)
                        set.Add(ua.Address.IsIPv4MappedToIPv6 ? ua.Address.MapToIPv4().ToString() : ua.Address.ToString());
                }
            }
        }
        catch { }
        return set;
    });

    private static bool IsDirectNonLoopbackPrivateLan(IPAddress? addr)
    {
        if (addr == null) return false;
        if (addr.IsIPv4MappedToIPv6) addr = addr.MapToIPv4();
        if (IPAddress.IsLoopback(addr)) return false;
        // Block self-LAN-IP requests so host browser no-cors CSRF cannot masquerade as a LAN peer!
        if (CachedLocalIps.Value.Contains(addr.ToString())) return false;
        byte[] b = addr.GetAddressBytes();
        if (b.Length != 4) return false;
        return b[0] == 10
               || (b[0] == 172 && b[1] >= 16 && b[1] <= 31)
               || (b[0] == 192 && b[1] == 168);
    }

    private static string BuildMobileLandingHtml(string hostName, string deviceId, string lanIp, string deepLink, string auth)
    {
        string safeHost = HttpUtility.HtmlEncode(hostName);
        string safeIp = HttpUtility.HtmlEncode(lanIp);
        string digitsId = new string((deviceId ?? "").Where(char.IsDigit).ToArray());
        string safeId = digitsId.Length == 9 ? $"{digitsId[..3]} {digitsId[3..6]} {digitsId[6..9]}" : HttpUtility.HtmlEncode(deviceId ?? "");
        string safeDeep = HttpUtility.HtmlEncode(deepLink);

        return $$"""
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1" />
<title>NovaLink v{{AppSettings.AppVersionString}} · Zero-VPN 2K 120Hz Remote Control</title>
<style>
body { margin:0; font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif; background:linear-gradient(150deg,#EFFBF8,#E2F4F0); color:#0F172A; padding:22px; min-height:100vh; box-sizing:border-box; }
.wrap { max-width:460px; margin:0 auto; }
.card { background:#FFFFFF; border-radius:18px; padding:18px; margin-bottom:14px; border:1px solid #D5ECE6; box-shadow:0 6px 24px rgba(15,118,110,0.08); }
h1 { font-size:22px; margin:0 0 6px; color:#0F172A; }
.badge { display:inline-block; font-size:12px; background:#CCFBF1; color:#0F766E; padding:2px 8px; border-radius:99px; font-weight:700; vertical-align:middle; }
.sub { color:#475569; font-size:13px; margin:0 0 14px; line-height:1.5; }
.btn { display:block; width:100%; box-sizing:border-box; text-align:center; padding:13px; border-radius:12px; font-weight:700; text-decoration:none; font-size:15px; border:0; cursor:pointer; margin-top:10px; }
.btn-teal { background:#0F8B78; color:#FFFFFF; }
.btn-soft { background:#F0FDFA; color:#0F766E; border:1px solid #99F6E4; }
</style>
</head>
<body>
<div class="wrap">
  <h1>NovaLink <span class="badge">v{{AppSettings.AppVersionString}}</span></h1>
  <p class="sub">目标主机：<strong>{{safeHost}}</strong> · 识别码 <code>{{safeId}}</code> · IP <code>{{safeIp}}</code></p>

  <div class="card">
    <div style="font-weight:700;font-size:16px;">📱 Android 一体端 v2.2481</div>
    <p class="sub" style="margin:6px 0 10px;">UltraLink v7.2 端到端 ECDH P-256 + AES-256-GCM 加密直连 · 原生 UDP+FEC 极低延迟 · 异地畅开 2K 120Hz</p>
    <a class="btn btn-teal" href="{{safeDeep}}">🚀 一键唤醒 NovaLink 秒连</a>
    <a class="btn btn-soft" href="/download/apk">⬇ 极速下载 / 升级最新版安卓 APK</a>
  </div>

  <div class="card">
    <div style="font-weight:700;font-size:16px;">🍎 iPhone / iPad 一体端 v2.2481</div>
    <p class="sub" style="margin:6px 0 10px;">已安装 NovaLink iOS 客户端？点击下方按钮即可自动导入此电脑并完成加密直连配对：</p>
    <a class="btn btn-teal" href="{{safeDeep}}">🚀 一键唤醒 NovaLink iOS 秒连</a>
  </div>
</div>
</body>
</html>
""";
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);

    private static void TriggerHostCtrlV()
    {
        _ = Task.Run(() =>
        {
            try
            {
                const byte VK_CONTROL = 0x11;
                const byte VK_V = 0x56;
                const uint KEYEVENTF_KEYUP = 0x0002;
                Thread.Sleep(35);
                keybd_event(VK_CONTROL, 0, 0, UIntPtr.Zero);
                keybd_event(VK_V, 0, 0, UIntPtr.Zero);
                Thread.Sleep(25);
                keybd_event(VK_V, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
                keybd_event(VK_CONTROL, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
            }
            catch { }
        });
    }

    private (string Text, long Seq) GetClipboardTextSafe()
    {
        // Fast-path: 50ns Win32 kernel integer read! Avoids waking WPF UI thread or calling OpenClipboard
        // while a fullscreen game is running unless the PC clipboard actually changed.
        uint curWinSeq = 0;
        try { curWinSeq = GetClipboardSequenceNumber(); } catch { }
        lock (_clipLock)
        {
            if (curWinSeq != 0 && curWinSeq == _lastWin32ClipSeq)
            {
                return (_lastClipSnapshot, _clipSeq);
            }
        }

        string text = "";
        try
        {
            var disp = System.Windows.Application.Current?.Dispatcher;
            if (disp != null && !disp.HasShutdownStarted)
            {
                text = disp.Invoke(() =>
                {
                    try { return System.Windows.Clipboard.ContainsText() ? (System.Windows.Clipboard.GetText() ?? "") : ""; }
                    catch { return ""; }
                }, System.Windows.Threading.DispatcherPriority.Normal, CancellationToken.None, TimeSpan.FromMilliseconds(400));
            }
            else
            {
                string captured = "";
                var t = new Thread(() =>
                {
                    try { captured = System.Windows.Clipboard.ContainsText() ? (System.Windows.Clipboard.GetText() ?? "") : ""; }
                    catch { }
                });
                t.SetApartmentState(ApartmentState.STA);
                t.IsBackground = true;
                t.Start();
                t.Join(400);
                text = captured;
            }
        }
        catch { }

        if (text.Length > 65536) text = text[..65536];
        lock (_clipLock)
        {
            if (curWinSeq != 0) _lastWin32ClipSeq = curWinSeq;
            if (!string.Equals(text, _lastClipSnapshot, StringComparison.Ordinal))
            {
                _lastClipSnapshot = text;
                _clipSeq++;
            }
            return (_lastClipSnapshot, _clipSeq);
        }
    }

    private long SetClipboardTextSafe(string text)
    {
        text ??= "";
        try
        {
            var disp = System.Windows.Application.Current?.Dispatcher;
            if (disp != null && !disp.HasShutdownStarted)
            {
                disp.Invoke(() =>
                {
                    try { System.Windows.Clipboard.SetText(text); } catch { }
                }, System.Windows.Threading.DispatcherPriority.Normal, CancellationToken.None, TimeSpan.FromMilliseconds(400));
            }
            else
            {
                var t = new Thread(() =>
                {
                    try { System.Windows.Clipboard.SetText(text); } catch { }
                });
                t.SetApartmentState(ApartmentState.STA);
                t.IsBackground = true;
                t.Start();
                t.Join(400);
            }
        }
        catch { }

        uint afterSeq = 0;
        try { afterSeq = GetClipboardSequenceNumber(); } catch { }
        lock (_clipLock)
        {
            if (afterSeq != 0) _lastWin32ClipSeq = afterSeq;
            _lastClipSnapshot = text;
            _clipSeq++;
            return _clipSeq;
        }
    }

    private byte[] GetStaticCoverPreviewJpeg()
    {
        string customPath = _settings.Current.CustomCoverImagePath ?? "";
        string cacheKey = "default_aurora";
        if (!string.IsNullOrWhiteSpace(customPath) && File.Exists(customPath))
        {
            try
            {
                cacheKey = customPath + "|" + File.GetLastWriteTimeUtc(customPath).Ticks;
            }
            catch { }
        }

        lock (_coverCacheLock)
        {
            if (_cachedCoverKey == cacheKey && _cachedCoverJpeg.Length > 0)
            {
                return _cachedCoverJpeg;
            }
        }

        byte[] result = Array.Empty<byte>();
        try
        {
            if (!string.IsNullOrWhiteSpace(customPath) && File.Exists(customPath))
            {
                using var src = System.Drawing.Image.FromFile(customPath);
                int maxW = 640;
                int w = Math.Min(src.Width, maxW);
                int h = Math.Max(1, (int)Math.Round(src.Height * (w / (double)Math.Max(1, src.Width))));
                using var bmp = new System.Drawing.Bitmap(w, h);
                using (var g = System.Drawing.Graphics.FromImage(bmp))
                {
                    g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBicubic;
                    g.DrawImage(src, 0, 0, w, h);
                }
                using var ms = new MemoryStream();
                bmp.Save(ms, System.Drawing.Imaging.ImageFormat.Jpeg);
                result = ms.ToArray();
            }
        }
        catch { result = Array.Empty<byte>(); }

        if (result.Length == 0)
        {
            try
            {
                using var bmp = new System.Drawing.Bitmap(320, 180);
                using (var g = System.Drawing.Graphics.FromImage(bmp))
                {
                    using var brush = new System.Drawing.Drawing2D.LinearGradientBrush(
                        new System.Drawing.Rectangle(0, 0, 320, 180),
                        System.Drawing.Color.FromArgb(14, 24, 52),
                        System.Drawing.Color.FromArgb(37, 99, 235),
                        35f);
                    g.FillRectangle(brush, 0, 0, 320, 180);
                    using var glow = new System.Drawing.SolidBrush(System.Drawing.Color.FromArgb(65, 56, 189, 248));
                    g.FillEllipse(glow, 140, -30, 210, 180);
                }
                using var ms = new MemoryStream();
                bmp.Save(ms, System.Drawing.Imaging.ImageFormat.Jpeg);
                result = ms.ToArray();
            }
            catch { }
        }

        lock (_coverCacheLock)
        {
            _cachedCoverKey = cacheKey;
            _cachedCoverJpeg = result;
        }
        return result;
    }

    private void SchedulePostSettleDpiGuard(string devName, int targetDpi, long expectedGen)
    {
        _ = Task.Run(async () =>
        {
            foreach (int delayMs in new[] { 900, 1400 })
            {
                try { await Task.Delay(delayMs).ConfigureAwait(false); } catch { return; }
                if (Volatile.Read(ref _dpiChangeGeneration) != expectedGen) return;
                try
                {
                    if (VirtualDisplayManager.TryGetDisplayDpiScale(devName, out int curDpi) && Math.Abs(curDpi - targetDpi) > 5)
                    {
                        VirtualDisplayManager.TrySetDisplayDpiScale(devName, targetDpi, out _, _log);
                    }
                }
                catch { }
            }
        });
    }

    private string ResolveTargetDpiDevice(VirtualDisplayStatus vdd, string requestedDevice)
    {
        if (!string.IsNullOrWhiteSpace(requestedDevice))
        {
            var matched = vdd.AllOutputs.FirstOrDefault(o =>
                o.IsAttached && string.Equals(o.DeviceName, requestedDevice, StringComparison.OrdinalIgnoreCase));
            if (matched != null) return matched.DeviceName;
        }
        if (!string.IsNullOrWhiteSpace(_sunshine.ActiveDisplayDeviceName))
        {
            var active = vdd.AllOutputs.FirstOrDefault(o =>
                o.IsAttached && string.Equals(o.DeviceName, _sunshine.ActiveDisplayDeviceName, StringComparison.OrdinalIgnoreCase));
            if (active != null) return active.DeviceName;
        }
        return vdd.AllOutputs.FirstOrDefault(o => o.IsAttached && o.IsVirtual)?.DeviceName
            ?? vdd.AllOutputs.FirstOrDefault(o => o.IsAttached && o.IsPrimary)?.DeviceName
            ?? vdd.AllOutputs.FirstOrDefault(o => o.IsAttached)?.DeviceName
            ?? "";
    }

    private sealed record AutoPairRequest(string? Pin, string? ClientName, string? Auth, string? Os, string? Version);
    private sealed record DeviceHeartbeatRequest(string? DeviceId, string? Name, string? Os, string? Version, string? DeviceCode, string? Auth = null);
    private sealed record RemoteActionRequest(string? Action, string? Auth);
    private sealed record PrepareDisplayRequest(int Width, int Height, int Fps, int PhoneW, int PhoneH, string? Auth, string? ClientName = null, string? ClientCertSha256 = null, string? ClientId = null, string? Os = null, string? Version = null, bool Hdr = false, int DpiScale = 0);
    private sealed record ReleaseDisplayRequest(string? Auth, string? Reason, string? ClientCertSha256 = null);
    private sealed record WolRequest(string? Mac, string? Auth);
    private sealed record TerminalExecRequest(string? Command, string? Auth);
    private sealed record QuickLaunchRunRequest(string? Id, string? Auth);

    public void Dispose()
    {
        try { Task.Run(() => DisposeAsync().AsTask()).Wait(1500); } catch { }
    }

    public async ValueTask DisposeAsync()
    {
        _sunshine.ClientConnected -= OnSunshineClientConnected;
        _sunshine.ClientDisconnected -= OnSunshineClientDisconnected;
        CancelPendingVddAutoClose();
        CancelVddOrphanWatch();
        try { _screenWall.Dispose(); } catch { }

        var app = Interlocked.Exchange(ref _app, null);
        if (app != null)
        {
            using var stopCts = new CancellationTokenSource(TimeSpan.FromMilliseconds(1200));
            try { await app.StopAsync(stopCts.Token).ConfigureAwait(false); } catch { }
            try { await app.DisposeAsync().ConfigureAwait(false); } catch { }
        }
    }
}
