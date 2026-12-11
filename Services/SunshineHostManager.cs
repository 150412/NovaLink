using System.Diagnostics;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

public sealed class PairedSunshineClient
{
    public string Uuid { get; set; } = "";
    public string Name { get; set; } = "";
    public bool Enabled { get; set; } = true;
}

public sealed class SunshineHostManager : IDisposable
{
    private readonly SettingsStore _settings;
    private readonly EmbeddedRuntimeExtractor _extractor;
    private readonly ChildProcessJobObject _job;
    private readonly Action<string> _log;
    private readonly HttpClient _httpClient;
    private readonly HttpClient _httpsInsecureClient;
    private readonly SemaphoreSlim _pinLock = new(1, 1);
    private readonly SemaphoreSlim _lifecycleLock = new(1, 1);

    private Process? _process;
    private CancellationTokenSource? _cts;
    private Task? _sessionWatchTask;
    private volatile bool _disposed;
    private bool _wasSessionBusy;
    private long _sunshineLogReadOffset;
    private readonly object _streamStateLock = new();

    public bool IsRunning => _process != null && !_process.HasExited;
    public bool IsReady { get; private set; }
    public bool IsSessionActive { get; private set; }
    public bool IsClientStreaming { get; private set; }
    public bool IsBoundToVirtualDisplay { get; private set; }
    public string BoundVirtualDisplayName { get; private set; } = "";
    public DateTime? SessionStartedUtc { get; private set; }
    public string ActiveClientLabel { get; set; } = "";
    public string LastError { get; private set; } = "";
    public string DetectedEncoderSummary { get; private set; } = "检测中...";

    public event Action? StateChanged;
    public event Action? ClientConnected;
    public event Action? ClientDisconnected;

    public SunshineHostManager(
        SettingsStore settings,
        EmbeddedRuntimeExtractor extractor,
        ChildProcessJobObject job,
        Action<string> log)
    {
        _settings = settings;
        _extractor = extractor;
        _job = job;
        _log = log;

        _httpClient = new HttpClient { Timeout = TimeSpan.FromSeconds(3) };

        var handler = new HttpClientHandler
        {
            ServerCertificateCustomValidationCallback = (_, _, _, _) => true
        };
        _httpsInsecureClient = new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(25) };
    }

    public async Task StartAsync(CancellationToken ct = default)
    {
        await _lifecycleLock.WaitAsync(ct);
        try
        {
            await StartInternalAsync(allowGuidUpgradeRestart: true, ct);
        }
        finally
        {
            _lifecycleLock.Release();
        }
    }

    public async Task RestartAsync(CancellationToken ct = default)
    {
        await _lifecycleLock.WaitAsync(ct);
        try
        {
            _log("正在重载 Sunshine 串流内核以应用最新显示/虚拟屏配置...");
            StopInternal();
            await Task.Delay(450, ct);
            await StartInternalAsync(allowGuidUpgradeRestart: true, ct);
        }
        finally
        {
            _lifecycleLock.Release();
        }
    }

    public void Stop()
    {
        _lifecycleLock.Wait();
        try
        {
            StopInternal();
        }
        finally
        {
            _lifecycleLock.Release();
        }
    }

    private void StopInternal()
    {
        IsReady = false;
        IsSessionActive = false;
        IsClientStreaming = false;
        IsBoundToVirtualDisplay = false;
        SessionStartedUtc = null;
        _wasSessionBusy = false;
        try { _cts?.Cancel(); } catch { }
        try
        {
            if (_process != null && !_process.HasExited)
            {
                _process.Kill(entireProcessTree: true);
                _process.WaitForExit(1800);
            }
        }
        catch { }
        _process?.Dispose();
        _process = null;
        StateChanged?.Invoke();
    }

    /// <summary>
    /// Self-healing safeguard against Sunshine Issue #5696 ("Client certificate identity is not enabled"):
    /// Deduplicates any repeated client certificates in sunshine_state.json before Sunshine boots
    /// and ensures every remaining paired entry has enabled="true".
    /// </summary>
    public int DeduplicateStateFile()
    {
        string statePath = Path.Combine(_settings.SunshineConfigDirectory, "sunshine_state.json");
        if (!File.Exists(statePath)) return 0;

        try
        {
            string raw = File.ReadAllText(statePath, Encoding.UTF8);
            var rootNode = JsonNode.Parse(raw);
            var namedDevices = rootNode?["root"]?["named_devices"]?.AsArray();
            if (namedDevices == null || namedDevices.Count == 0) return 0;

            var seenCerts = new HashSet<string>(StringComparer.Ordinal);
            var kept = new List<JsonNode>();
            int removed = 0;

            // Keep the newest occurrence of each distinct client certificate
            for (int i = namedDevices.Count - 1; i >= 0; i--)
            {
                var item = namedDevices[i];
                if (item == null) continue;
                string cert = (item["cert"]?.GetValue<string>() ?? "").Replace("\r", "").Trim();
                string key = string.IsNullOrEmpty(cert)
                    ? (item["uuid"]?.GetValue<string>() ?? Guid.NewGuid().ToString())
                    : Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(cert)));

                if (seenCerts.Add(key))
                {
                    item["enabled"] = "true";
                    kept.Add(item.DeepClone());
                }
                else
                {
                    removed++;
                }
            }

            if (removed > 0)
            {
                kept.Reverse();
                var newArr = new JsonArray();
                foreach (var n in kept) newArr.Add(n);
                rootNode!["root"]!["named_devices"] = newArr;
                File.WriteAllText(statePath, rootNode.ToJsonString(new JsonSerializerOptions { WriteIndented = true }), new UTF8Encoding(false));
                _log($"[安全自愈] 自动清理了 sunshine_state.json 中 {removed} 条重复客户端证书记录（防止 SSL 认证冲突）");
            }
            return removed;
        }
        catch (Exception ex)
        {
            _log($"[安全自愈] 检查 sunshine_state.json 时忽略异常: {ex.Message}");
            return 0;
        }
    }

    private async Task StartInternalAsync(bool allowGuidUpgradeRestart, CancellationToken ct)
    {
        StopInternal();
        DeduplicateStateFile();

        string confDir = _settings.SunshineConfigDirectory;
        string confPath = Path.Combine(confDir, "sunshine.conf");
        string appsPath = Path.Combine(confDir, "apps.json");
        string credsPath = Path.Combine(confDir, "credentials.json");
        string pkeyPath = Path.Combine(confDir, "cakey.pem");
        string certPath = Path.Combine(confDir, "cacert.pem");
        string statePath = Path.Combine(confDir, "sunshine_state.json");
        string logPath = Path.Combine(confDir, "sunshine.log");

        if (!File.Exists(appsPath))
        {
            string appsJson = "{\n  \"env\": {},\n  \"apps\": [\n    {\n      \"name\": \"Desktop\",\n      \"image-path\": \"desktop.png\"\n    }\n  ]\n}\n";
            await File.WriteAllTextAsync(appsPath, appsJson, new UTF8Encoding(false), ct);
        }

        static string ToUnixPath(string p) => p.Replace('\\', '/');
        // Keep sunshine_name strictly ASCII so Sunshine never suffers Windows ANSI/UTF-8 mojibake!
        // Friendly Chinese DeviceName is still served over Coordinator API & LAN UDP discovery.
        string asciiName = Regex.Replace(_settings.Current.EffectiveDeviceName, @"[^A-Za-z0-9_\- ]", "").Trim();
        if (string.IsNullOrEmpty(asciiName)) asciiName = $"MoonShine-{_settings.Current.DeviceId[^4..]}";

        var confSb = new StringBuilder();
        confSb.AppendLine($"sunshine_name = {asciiName}");
        confSb.AppendLine("address_family = both");
        confSb.AppendLine("upnp = disabled");
        confSb.AppendLine("origin_web_ui_allowed = pc");
        confSb.AppendLine($"port = {_settings.Current.SunshineHttpPort}");
        confSb.AppendLine($"credentials_file = {ToUnixPath(credsPath)}");
        confSb.AppendLine($"file_apps = {ToUnixPath(appsPath)}");
        confSb.AppendLine($"pkey = {ToUnixPath(pkeyPath)}");
        confSb.AppendLine($"cert = {ToUnixPath(certPath)}");
        confSb.AppendLine($"file_state = {ToUnixPath(statePath)}");
        confSb.AppendLine($"log_path = {ToUnixPath(logPath)}");

        // Resolve Display Target & Safe Sunshine Display Automation
        var vddStatus = VirtualDisplayManager.InspectStatus();
        string targetDisplayName = "";
        string targetOutputId = "";

        string effectiveMode = _settings.Current.PrivacyBlackScreen
            ? "virtual_only"
            : _settings.Current.DisplayMode;

        if (_settings.Current.UseVirtualDisplay && effectiveMode != "physical" && vddStatus.HasActiveMttVdd)
        {
            targetDisplayName = vddStatus.ActiveVirtualDisplayName;
            // Search current + rotated sunshine logs for the stable Windows display GUID so we avoid double-restarts!
            string? sunshineGuid = VirtualDisplayManager.TryFindSunshineDeviceIdForDisplay(confDir, targetDisplayName);
            if (string.IsNullOrWhiteSpace(sunshineGuid)
                && _settings.Current.VirtualDisplayOutputName.StartsWith('{')
                && _settings.Current.VirtualDisplayOutputName.EndsWith('}'))
            {
                // Verify saved GUID still exists or fall back to display name
                sunshineGuid = _settings.Current.VirtualDisplayOutputName;
            }

            targetOutputId = !string.IsNullOrWhiteSpace(sunshineGuid) ? sunshineGuid : targetDisplayName;
            if (_settings.Current.VirtualDisplayOutputName != targetOutputId)
            {
                _settings.Current.VirtualDisplayOutputName = targetOutputId;
                _settings.Save();
            }
        }

        if (!string.IsNullOrWhiteSpace(targetOutputId))
        {
            IsBoundToVirtualDisplay = true;
            BoundVirtualDisplayName = targetDisplayName;
            confSb.AppendLine($"output_name = {targetOutputId}");
            string ddMode = effectiveMode switch
            {
                "virtual_only" => "ensure_only_display",
                "virtual_primary" => "ensure_primary",
                "virtual_active" => "ensure_active",
                _ => "ensure_primary"
            };
            confSb.AppendLine($"dd_configuration_option = {ddMode}");
            if (_settings.Current.AutoMatchClientResolution)
            {
                confSb.AppendLine("dd_resolution_option = auto");
                confSb.AppendLine("dd_refresh_rate_option = auto");
                confSb.AppendLine("dd_config_revert_on_disconnect = enabled");
                confSb.AppendLine("dd_config_revert_delay = 500");
            }
            else
            {
                confSb.AppendLine("dd_resolution_option = disabled");
                confSb.AppendLine("dd_refresh_rate_option = disabled");
            }
            _log($"Sunshine 串流目标已绑定虚拟屏: {targetOutputId} (端口={targetDisplayName}, 策略={ddMode})");
        }
        else
        {
            IsBoundToVirtualDisplay = false;
            BoundVirtualDisplayName = "";
            // When streaming physical display without VDD, disable dd resolution forcing to prevent Error 1610 DisplayModePrepFailed
            confSb.AppendLine("dd_configuration_option = disabled");
            confSb.AppendLine("dd_resolution_option = disabled");
            confSb.AppendLine("dd_refresh_rate_option = disabled");
            _log("Sunshine 串流目标: 本机主物理显示器（待机状态，手机连接时自动开启虚拟屏）");
        }

        if (!_settings.Current.AllowAudio)
        {
            confSb.AppendLine("audio_sink = disabled");
        }

        // Fullscreen game input compatibility (scancodes + native multi-touch + high-res mouse/gamepad)
        confSb.AppendLine("mouse = enabled");
        confSb.AppendLine("keyboard = enabled");
        confSb.AppendLine("controller = enabled");
        confSb.AppendLine("always_send_scancodes = enabled");
        confSb.AppendLine("native_pen_touch = enabled");
        confSb.AppendLine("high_resolution_scrolling = enabled");

        // Ultra-low latency encoder & capture tuning (DDX + Intel QSV CAVLC + NVENC P1 + AMD Speed + LAN zero-overhead)
        confSb.AppendLine("capture = ddx");
        confSb.AppendLine(_settings.Current.PreferHevc ? "hevc_mode = 2" : "hevc_mode = 0");
        confSb.AppendLine("min_threads = 2");
        confSb.AppendLine("fec_percentage = 10");
        confSb.AppendLine("qp = 24");
        confSb.AppendLine("lan_encryption_mode = 0");
        confSb.AppendLine("wan_encryption_mode = 1");
        confSb.AppendLine("nvenc_preset = 1");
        confSb.AppendLine("nvenc_twopass = quarter_res");
        confSb.AppendLine("nvenc_spatial_aq = disabled");
        confSb.AppendLine("nvenc_latency_over_power = enabled");
        confSb.AppendLine("qsv_preset = veryfast");
        confSb.AppendLine("qsv_coder = cavlc");
        confSb.AppendLine("amd_quality = speed");
        confSb.AppendLine("amd_rc = cbr");
        await File.WriteAllTextAsync(confPath, confSb.ToString(), new UTF8Encoding(false), ct);

        if (!File.Exists(credsPath))
        {
            _log("正在静默初始化 Sunshine 本地凭据（免网页建号）...");
            var psiCreds = new ProcessStartInfo
            {
                FileName = _extractor.SunshineExePath,
                Arguments = $"\"{confPath}\" --creds \"{_settings.Current.SunshineAdminUser}\" \"{_settings.Current.SunshineAdminPass}\"",
                WorkingDirectory = _extractor.SunshineDir,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };
            using var initProc = Process.Start(psiCreds)
                ?? throw new InvalidOperationException("无法启动 sunshine.exe --creds");
            string outStr = await initProc.StandardOutput.ReadToEndAsync(ct);
            string errStr = await initProc.StandardError.ReadToEndAsync(ct);
            await initProc.WaitForExitAsync(ct);
            if (initProc.ExitCode != 0)
            {
                throw new InvalidOperationException($"Sunshine 凭据初始化失败 (code={initProc.ExitCode}): {outStr} {errStr}");
            }
            _log("Sunshine 凭据初始化完成");
        }

        _cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        LaunchProcess(confPath);

        string checkUrl = $"http://127.0.0.1:{_settings.Current.SunshineHttpPort}/serverinfo";
        DateTime deadline = DateTime.UtcNow.AddSeconds(50);
        while (DateTime.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            if (_process == null || _process.HasExited)
            {
                LastError = "Sunshine 进程提前退出";
                break;
            }
            try
            {
                using var resp = await _httpClient.GetAsync(checkUrl, ct);
                if (resp.IsSuccessStatusCode)
                {
                    IsReady = true;
                    LastError = "";
                    DetectedEncoderSummary = ParseDetectedEncoders(logPath, vddStatus.PrimaryHardwareGpu);
                    _log($"Sunshine 核心已就绪 (HTTP {_settings.Current.SunshineHttpPort} / HTTPS {_settings.Current.SunshineHttpsPort} · {DetectedEncoderSummary})");
                    StateChanged?.Invoke();

                    // Verify & upgrade virtual display GUID against the freshly enumerated display list in sunshine.log
                    if (allowGuidUpgradeRestart && !string.IsNullOrEmpty(targetDisplayName))
                    {
                        string? resolvedGuid = VirtualDisplayManager.TryFindCurrentRunSunshineDeviceId(logPath, targetDisplayName);
                        if (!string.IsNullOrWhiteSpace(resolvedGuid)
                            && resolvedGuid.StartsWith('{')
                            && !string.Equals(resolvedGuid, targetOutputId, StringComparison.OrdinalIgnoreCase))
                        {
                            _settings.Current.VirtualDisplayOutputName = resolvedGuid;
                            _settings.Save();
                            _log($"识别虚拟屏稳定 GUID={resolvedGuid}，执行单次热重载以精确锁定虚拟屏...");
                            StopInternal();
                            await Task.Delay(350, ct);
                            await StartInternalAsync(allowGuidUpgradeRestart: false, ct);
                            return;
                        }
                    }

                    // Position log tail offset at current end of sunshine.log so we only react to NEW connect/disconnect events
                    try { _sunshineLogReadOffset = File.Exists(logPath) ? new FileInfo(logPath).Length : 0; } catch { _sunshineLogReadOffset = 0; }
                    StartSessionWatcher(logPath, _cts.Token);
                    return;
                }
            }
            catch { }
            await Task.Delay(350, ct);
        }

        if (!IsReady)
        {
            _log("警告: Sunshine 暂未在预期时间内返回 serverinfo，后台将继续等待");
        }
    }

    private void NotifyClientConnected()
    {
        bool changed = false;
        lock (_streamStateLock)
        {
            if (!IsClientStreaming)
            {
                IsClientStreaming = true;
                IsSessionActive = true;
                SessionStartedUtc = DateTime.UtcNow;
                if (string.IsNullOrWhiteSpace(ActiveClientLabel))
                {
                    var latest = _settings.Current.KnownDevices
                        .Where(d => !string.Equals(d.OsType, "Windows", StringComparison.OrdinalIgnoreCase)
                                    || !string.Equals(d.Name, _settings.Current.EffectiveDeviceName, StringComparison.OrdinalIgnoreCase))
                        .OrderByDescending(d => d.LastSeenUtc)
                        .FirstOrDefault();
                    ActiveClientLabel = latest != null ? latest.Name : "远程控制端设备";
                }
                changed = true;
            }
        }
        if (changed)
        {
            _log($"[串流会话] 检测到远程客户端 ({ActiveClientLabel}) 已接入开始串流");
            StateChanged?.Invoke();
            ClientConnected?.Invoke();
        }
    }

    private void NotifyClientDisconnected()
    {
        bool changed = false;
        lock (_streamStateLock)
        {
            if (IsClientStreaming || IsSessionActive)
            {
                IsClientStreaming = false;
                IsSessionActive = false;
                SessionStartedUtc = null;
                changed = true;
            }
        }
        if (changed)
        {
            _log("[串流会话] 检测到远程客户端已断开连接");
            StateChanged?.Invoke();
            if (_settings.Current.AutoLockOnDisconnect)
            {
                _log("[安全策略] 已开启「断开后自动锁屏」，正在锁定本机 Windows 屏幕...");
                SystemIntegrationService.LockLocalWorkstation();
            }
            ClientDisconnected?.Invoke();
        }
    }

    /// <summary>
    /// Forcefully disconnects any active remote control stream and restores standby state.
    /// </summary>
    public async Task ForceDisconnectAllAsync(CancellationToken ct = default)
    {
        _log("[串流会话] 正在应本机请求强制断开当前所有远程控制...");
        try { await CloseActiveAppAsync(ct).ConfigureAwait(false); } catch { }
        await Task.Delay(300, ct).ConfigureAwait(false);

        bool stillBusy = false;
        try
        {
            string xml = await _httpClient.GetStringAsync($"http://127.0.0.1:{_settings.Current.SunshineHttpPort}/serverinfo", ct).ConfigureAwait(false);
            stillBusy = xml.Contains("_SERVER_BUSY", StringComparison.OrdinalIgnoreCase);
        }
        catch { }

        NotifyClientDisconnected();
        if (stillBusy)
        {
            await RestartAsync(ct).ConfigureAwait(false);
        }
    }

    private void StartSessionWatcher(string logPath, CancellationToken ct)
    {
        _sessionWatchTask = Task.Run(async () =>
        {
            int pollTick = 0;
            while (!ct.IsCancellationRequested && !_disposed)
            {
                try
                {
                    await Task.Delay(900, ct);
                    if (!IsReady) continue;

                    // 1. Primary instant signal: incrementally tail sunshine.log for CLIENT CONNECTED / CLIENT DISCONNECTED
                    // (Reliable even when Moonlight disconnects without calling /cancel and /serverinfo stays _SERVER_BUSY!)
                    if (File.Exists(logPath))
                    {
                        try
                        {
                            using var fs = new FileStream(logPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
                            if (fs.Length < _sunshineLogReadOffset) _sunshineLogReadOffset = 0;
                            if (fs.Length > _sunshineLogReadOffset)
                            {
                                fs.Seek(_sunshineLogReadOffset, SeekOrigin.Begin);
                                using var sr = new StreamReader(fs, Encoding.UTF8, detectEncodingFromByteOrderMarks: false, bufferSize: 4096, leaveOpen: true);
                                string? line;
                                while ((line = sr.ReadLine()) != null)
                                {
                                    if (line.Contains("CLIENT CONNECTED", StringComparison.OrdinalIgnoreCase))
                                    {
                                        NotifyClientConnected();
                                    }
                                    else if (line.Contains("CLIENT DISCONNECTED", StringComparison.OrdinalIgnoreCase))
                                    {
                                        NotifyClientDisconnected();
                                    }
                                }
                                _sunshineLogReadOffset = fs.Position;
                            }
                        }
                        catch { }
                    }

                    // 2. Secondary fallback check every ~2.7s via /serverinfo
                    pollTick++;
                    if (pollTick % 3 == 0)
                    {
                        string xml = await _httpClient.GetStringAsync($"http://127.0.0.1:{_settings.Current.SunshineHttpPort}/serverinfo", ct);
                        bool busy = xml.Contains("_SERVER_BUSY", StringComparison.OrdinalIgnoreCase);
                        if (_wasSessionBusy && !busy)
                        {
                            NotifyClientDisconnected();
                        }
                        _wasSessionBusy = busy;
                    }
                }
                catch (OperationCanceledException)
                {
                    break;
                }
                catch { }
            }
        }, ct);
    }

    /// <summary>
    /// Cleanly closes any active/paused Sunshine desktop app so /serverinfo returns to SUNSHINE_SERVER_FREE.
    /// </summary>
    public async Task<bool> CloseActiveAppAsync(CancellationToken ct = default)
    {
        if (!IsReady) return false;
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Post, $"https://127.0.0.1:{_settings.Current.SunshineWebPort}/api/apps/close");
            req.Headers.Authorization = new AuthenticationHeaderValue("Basic", GetBasicAuthToken());
            req.Content = new StringContent("{}", Encoding.UTF8, "application/json");
            using var resp = await _httpsInsecureClient.SendAsync(req, ct);
            return resp.IsSuccessStatusCode;
        }
        catch
        {
            return false;
        }
    }

    private static string ParseDetectedEncoders(string logPath, string fallbackGpu)
    {
        try
        {
            if (!File.Exists(logPath)) return fallbackGpu;
            using var fs = new FileStream(logPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            using var sr = new StreamReader(fs, Encoding.UTF8);
            string text = sr.ReadToEnd();
            var codecs = new List<string>();
            if (text.Contains("Found H.264 encoder:", StringComparison.OrdinalIgnoreCase)) codecs.Add("H.264");
            if (text.Contains("Found HEVC encoder:", StringComparison.OrdinalIgnoreCase)) codecs.Add("HEVC");
            if (text.Contains("Found AV1 encoder:", StringComparison.OrdinalIgnoreCase)) codecs.Add("AV1");

            string encKind = "硬件编码";
            if (Regex.IsMatch(text, @"Found\s+(H\.264|HEVC|AV1)\s+encoder:.*\[nvenc\]", RegexOptions.IgnoreCase)) encKind = "NVENC";
            else if (Regex.IsMatch(text, @"Found\s+(H\.264|HEVC|AV1)\s+encoder:.*\[quicksync\]", RegexOptions.IgnoreCase)) encKind = "Intel QSV";
            else if (Regex.IsMatch(text, @"Found\s+(H\.264|HEVC|AV1)\s+encoder:.*\[amdvce\]", RegexOptions.IgnoreCase)) encKind = "AMD AMF";
            else if (Regex.IsMatch(text, @"Found\s+(H\.264|HEVC|AV1)\s+encoder:.*\[software\]", RegexOptions.IgnoreCase)) encKind = "软件编码";

            string gpuPart = string.IsNullOrWhiteSpace(fallbackGpu) ? encKind : $"{fallbackGpu} ({encKind})";
            return codecs.Count > 0 ? $"{gpuPart} · {string.Join("/", codecs)}" : gpuPart;
        }
        catch
        {
            return string.IsNullOrWhiteSpace(fallbackGpu) ? "硬件编码就绪" : fallbackGpu;
        }
    }

    private void LaunchProcess(string confPath)
    {
        var psi = new ProcessStartInfo
        {
            FileName = _extractor.SunshineExePath,
            Arguments = $"\"{confPath}\"",
            WorkingDirectory = _extractor.SunshineDir,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        _process = Process.Start(psi) ?? throw new InvalidOperationException("无法启动 sunshine.exe");
        _job.AddProcess(_process);

        _process.OutputDataReceived += (_, e) =>
        {
            if (string.IsNullOrWhiteSpace(e.Data)) return;
            if (e.Data.Contains("CLIENT CONNECTED", StringComparison.OrdinalIgnoreCase))
            {
                _log($"[Sunshine] {e.Data}");
                NotifyClientConnected();
            }
            else if (e.Data.Contains("CLIENT DISCONNECTED", StringComparison.OrdinalIgnoreCase))
            {
                _log($"[Sunshine] {e.Data}");
                NotifyClientDisconnected();
            }
            else if (e.Data.Contains("Error", StringComparison.OrdinalIgnoreCase)
                     || e.Data.Contains("SSL Verification", StringComparison.OrdinalIgnoreCase))
            {
                _log($"[Sunshine] {e.Data}");
            }
        };
        _process.ErrorDataReceived += (_, e) =>
        {
            if (!string.IsNullOrWhiteSpace(e.Data))
            {
                _log($"[Sunshine-Err] {e.Data}");
            }
        };
        _process.BeginOutputReadLine();
        _process.BeginErrorReadLine();
    }

    private string GetBasicAuthToken() =>
        Convert.ToBase64String(Encoding.UTF8.GetBytes($"{_settings.Current.SunshineAdminUser}:{_settings.Current.SunshineAdminPass}"));

    public async Task<List<PairedSunshineClient>> GetPairedClientsAsync(CancellationToken ct = default)
    {
        var list = new List<PairedSunshineClient>();
        if (!IsReady) return list;
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, $"https://127.0.0.1:{_settings.Current.SunshineWebPort}/api/clients/list");
            req.Headers.Authorization = new AuthenticationHeaderValue("Basic", GetBasicAuthToken());
            using var resp = await _httpsInsecureClient.SendAsync(req, ct);
            if (!resp.IsSuccessStatusCode) return list;
            string body = await resp.Content.ReadAsStringAsync(ct);
            using var doc = JsonDocument.Parse(body);
            if (doc.RootElement.TryGetProperty("named_certs", out var arr) && arr.ValueKind == JsonValueKind.Array)
            {
                foreach (var item in arr.EnumerateArray())
                {
                    list.Add(new PairedSunshineClient
                    {
                        Uuid = item.TryGetProperty("uuid", out var u) ? (u.GetString() ?? "") : "",
                        Name = item.TryGetProperty("name", out var n) ? (n.GetString() ?? "") : "未知设备",
                        Enabled = !item.TryGetProperty("enabled", out var en) || en.ValueKind != JsonValueKind.False
                    });
                }
            }
        }
        catch { }
        return list;
    }

    public async Task<bool> UnpairClientAsync(string uuid, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(uuid) || !IsReady) return false;
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Post, $"https://127.0.0.1:{_settings.Current.SunshineWebPort}/api/clients/unpair");
            req.Headers.Authorization = new AuthenticationHeaderValue("Basic", GetBasicAuthToken());
            req.Content = new StringContent(JsonSerializer.Serialize(new { uuid }), Encoding.UTF8, "application/json");
            using var resp = await _httpsInsecureClient.SendAsync(req, ct);
            if (resp.IsSuccessStatusCode)
            {
                _log($"[安全管理] 已从 Sunshine 解绑客户端证书 UUID={uuid}");
                return true;
            }
        }
        catch { }
        return false;
    }

    public async Task<bool> UnpairAllClientsAsync(CancellationToken ct = default)
    {
        if (!IsReady) return false;
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Post, $"https://127.0.0.1:{_settings.Current.SunshineWebPort}/api/clients/unpair-all");
            req.Headers.Authorization = new AuthenticationHeaderValue("Basic", GetBasicAuthToken());
            req.Content = new StringContent("{}", Encoding.UTF8, "application/json");
            using var resp = await _httpsInsecureClient.SendAsync(req, ct);
            if (resp.IsSuccessStatusCode)
            {
                _log("[安全管理] 已清空所有 Sunshine 已配对客户端证书");
                return true;
            }
        }
        catch { }
        return false;
    }

    public async Task<(bool Success, string Message)> SubmitPinAsync(string pin, string clientName, string? requesterIp = null, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(pin) || pin.Length != 4 || !pin.All(char.IsDigit))
        {
            return (false, "PIN 必须为 4 位数字");
        }

        string safeName = string.IsNullOrWhiteSpace(clientName) ? "MoonShine-Client" : clientName.Trim();
        if (safeName.Length > 64) safeName = safeName[..64];

        await _pinLock.WaitAsync(ct);
        try
        {
            // Proactive cleanup of any stale duplicate entries sharing the exact same clientName before completing pairing
            try
            {
                var existingClients = await GetPairedClientsAsync(ct);
                var sameNamed = existingClients.Where(c => string.Equals(c.Name, safeName, StringComparison.OrdinalIgnoreCase)).ToList();
                if (sameNamed.Count > 1)
                {
                    foreach (var dup in sameNamed)
                    {
                        await UnpairClientAsync(dup.Uuid, ct);
                    }
                }
            }
            catch { }

            string url = $"https://127.0.0.1:{_settings.Current.SunshineWebPort}/api/pin";
            string basicToken = GetBasicAuthToken();

            string? pairingId = null;
            string lastMsg = "未检测到等待配对的客户端会话";

            for (int attempt = 1; attempt <= 32; attempt++)
            {
                try
                {
                    using var getReq = new HttpRequestMessage(HttpMethod.Get, url);
                    getReq.Headers.Authorization = new AuthenticationHeaderValue("Basic", basicToken);

                    using var getResp = await _httpsInsecureClient.SendAsync(getReq, ct);
                    string getBody = await getResp.Content.ReadAsStringAsync(ct);
                    if (getResp.IsSuccessStatusCode)
                    {
                        using var doc = JsonDocument.Parse(getBody);
                        if (doc.RootElement.TryGetProperty("pairings", out var arr) && arr.ValueKind == JsonValueKind.Array && arr.GetArrayLength() > 0)
                        {
                            string? fallbackId = null;
                            foreach (var item in arr.EnumerateArray())
                            {
                                string? id = item.TryGetProperty("id", out var idEl) ? idEl.GetString() : null;
                                string? addr = item.TryGetProperty("address", out var addrEl) ? addrEl.GetString() : null;
                                if (!string.IsNullOrEmpty(id))
                                {
                                    fallbackId = id;
                                    if (!string.IsNullOrEmpty(requesterIp) && string.Equals(addr, requesterIp, StringComparison.OrdinalIgnoreCase))
                                    {
                                        pairingId = id;
                                    }
                                }
                            }
                            pairingId ??= fallbackId;
                            if (!string.IsNullOrEmpty(pairingId)) break;
                        }
                    }
                    else
                    {
                        lastMsg = $"GET /api/pin HTTP {(int)getResp.StatusCode}: {getBody}";
                    }
                }
                catch (Exception ex)
                {
                    lastMsg = ex.Message;
                }

                if (attempt < 32)
                {
                    await Task.Delay(250, ct);
                }
            }

            if (string.IsNullOrEmpty(pairingId))
            {
                _log($"[AutoPair] 获取 pairing_id 超时: {lastMsg}");
                return (false, lastMsg);
            }

            string jsonBody = JsonSerializer.Serialize(new
            {
                pairing_id = pairingId,
                pin,
                name = safeName
            });

            using var postReq = new HttpRequestMessage(HttpMethod.Post, url);
            postReq.Headers.Authorization = new AuthenticationHeaderValue("Basic", basicToken);
            postReq.Content = new StringContent(jsonBody, Encoding.UTF8, "application/json");

            using var postResp = await _httpsInsecureClient.SendAsync(postReq, ct);
            string postBody = await postResp.Content.ReadAsStringAsync(ct);
            if (postResp.IsSuccessStatusCode)
            {
                bool accepted = true;
                try
                {
                    using var doc = JsonDocument.Parse(postBody);
                    if (doc.RootElement.TryGetProperty("status", out var statusEl))
                    {
                        if (statusEl.ValueKind == JsonValueKind.False) accepted = false;
                        else if (statusEl.ValueKind == JsonValueKind.String && string.Equals(statusEl.GetString(), "false", StringComparison.OrdinalIgnoreCase)) accepted = false;
                    }
                }
                catch { }

                if (accepted)
                {
                    _log($"[AutoPair] 已自动向 Sunshine 完成配对 (id={pairingId[..Math.Min(8, pairingId.Length)]}..., 客户端={safeName})");
                    return (true, "PIN 自动配对已确认");
                }
                lastMsg = $"Sunshine 返回配对未通过: {postBody}";
            }
            else
            {
                lastMsg = $"HTTP {(int)postResp.StatusCode}: {postBody}";
            }

            _log($"[AutoPair] 回填 PIN 失败: {lastMsg}");
            return (false, lastMsg);
        }
        finally
        {
            _pinLock.Release();
        }
    }

    public async Task<bool> CheckServerInfoAsync(CancellationToken ct = default)
    {
        try
        {
            using var resp = await _httpClient.GetAsync($"http://127.0.0.1:{_settings.Current.SunshineHttpPort}/serverinfo", ct);
            IsReady = resp.IsSuccessStatusCode;
            return IsReady;
        }
        catch
        {
            IsReady = false;
            return false;
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        StopInternal();
        _httpClient.Dispose();
        _httpsInsecureClient.Dispose();
        _pinLock.Dispose();
        _lifecycleLock.Dispose();
    }
}
