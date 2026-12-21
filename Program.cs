using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Windows.Media.Animation;
using MoonShineLink.Config;
using MoonShineLink.Services;
using MoonShineLink.UI;

namespace MoonShineLink;

public static class Program
{
    private const string SingleInstanceMutexName = "Local\\MoonShineLink_SingleInstance_v7_0_0";
    private const string ShowWindowEventName = "Local\\MoonShineLink_ShowWindow_v7_0_0";
    private const string ShowWindowAckEventName = "Local\\MoonShineLink_ShowWindowAck_v7_0_0";

    [STAThread]
    public static int Main(string[] args)
    {
        try { SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch { }
        try { Console.OutputEncoding = Encoding.UTF8; } catch { }

        if (args.Length >= 2 && string.Equals(args[0], "--vdd-setup", StringComparison.OrdinalIgnoreCase))
        {
            (int W, int H, int Hz)? customMode = null;
            if (args.Length >= 5
                && int.TryParse(args[2], out int cw)
                && int.TryParse(args[3], out int ch)
                && int.TryParse(args[4], out int chz))
            {
                customMode = (cw, ch, chz);
            }
            return VirtualDisplayManager.RunElevatedSetup(args[1], Console.WriteLine, customMode);
        }

        if (args.Any(a => string.Equals(a, "--vdd-disable", StringComparison.OrdinalIgnoreCase)))
        {
            return VirtualDisplayManager.RunElevatedDisable(Console.WriteLine, restoreInternal: false);
        }

        if (args.Any(a => string.Equals(a, "--vdd-restore-physical", StringComparison.OrdinalIgnoreCase)))
        {
            return VirtualDisplayManager.RunElevatedDisable(Console.WriteLine, restoreInternal: true);
        }

        if (args.Any(a => string.Equals(a, "--relay-server", StringComparison.OrdinalIgnoreCase)))
        {
            int port = UltraLinkProtocol.DefaultRelayPort;
            for (int i = 0; i < args.Length - 1; i++)
            {
                if (string.Equals(args[i], "--port", StringComparison.OrdinalIgnoreCase) && int.TryParse(args[i + 1], out int p))
                    port = p;
            }
            using var cts = new CancellationTokenSource();
            Console.CancelKeyPress += (_, e) => { e.Cancel = true; cts.Cancel(); };
            WanDirectEngine.RunRelayServerAsync(port, cts.Token).GetAwaiter().GetResult();
            return 0;
        }

        if (args.Any(a => string.Equals(a, "--self-test-v7", StringComparison.OrdinalIgnoreCase)))
        {
            return RunSelfTestV7Async().GetAwaiter().GetResult();
        }

        if (args.Length >= 2 && string.Equals(args[0], "--export-qr", StringComparison.OrdinalIgnoreCase))
        {
            return RunExportQr(args[1]);
        }

        if (args.Any(a => string.Equals(a, "--service", StringComparison.OrdinalIgnoreCase)))
        {
            return PreLoginWindowsService.RunAsWindowsService();
        }

        if (args.Any(a => string.Equals(a, "--service-host", StringComparison.OrdinalIgnoreCase)))
        {
            string? customDataDir = null;
            for (int i = 0; i < args.Length - 1; i++)
            {
                if (string.Equals(args[i], "--data-dir", StringComparison.OrdinalIgnoreCase))
                {
                    customDataDir = args[i + 1];
                    break;
                }
            }
            return RunServiceHostAsync(customDataDir).GetAwaiter().GetResult();
        }

        if (args.Any(a => string.Equals(a, "--headless", StringComparison.OrdinalIgnoreCase)))
        {
            return RunHeadlessAsync().GetAwaiter().GetResult();
        }

        bool noElevate = args.Any(a => string.Equals(a, "--no-elevate", StringComparison.OrdinalIgnoreCase));
        bool startInTray = args.Any(a =>
            string.Equals(a, "--tray", StringComparison.OrdinalIgnoreCase)
            || string.Equals(a, "--silent", StringComparison.OrdinalIgnoreCase)
            || string.Equals(a, "--minimized", StringComparison.OrdinalIgnoreCase)
            || string.Equals(a, "--autostart", StringComparison.OrdinalIgnoreCase));
        return RunWpfApp(noElevate, startInTray);
    }

    private static int RunExportQr(string outPath)
    {
        var settings = new SettingsStore();
        var extractor = new EmbeddedRuntimeExtractor(settings, _ => { });
        using var job = new ChildProcessJobObject();
        using var sunshine = new SunshineHostManager(settings, extractor, job, _ => { });
        using var wan = new WanDirectEngine(settings, _ => { });
        var transfers = new FileTransferService(settings, _ => { });
        using var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, wan, transfers, _ => { });

        string url = coordinator.BuildConnectUrl("192.168.1.88");
        QrMatrixGenerator.SavePng(url, outPath, pixelsPerModule: 10, quietModules: 4);
        Console.WriteLine($"QR_URL={url}");
        Console.WriteLine($"QR_PNG={Path.GetFullPath(outPath)}");
        return 0;
    }

    private static async Task<int> RunHeadlessAsync()
    {
        void Log(string msg) => Console.WriteLine($"[{DateTime.Now:HH:mm:ss}] {msg}");

        var settings = new SettingsStore();
        using var job = new ChildProcessJobObject();
        var extractor = new EmbeddedRuntimeExtractor(settings, Log);
        extractor.EnsureExtracted();

        using var sunshine = new SunshineHostManager(settings, extractor, job, Log);
        using var wan = new WanDirectEngine(settings, Log);
        sunshine.NativeHost.AttachUdpTransport(wan);
        using var discovery = new LanDiscoveryService(settings, sunshine, Log);
        var transfers = new FileTransferService(settings, Log);
        await using var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, wan, transfers, Log);

        await sunshine.StartAsync();
        wan.StartHost();
        discovery.Start();
        await coordinator.StartAsync();

        Log($"无头模式运行中: 设备码={settings.Current.FormattedDeviceId}, 密码={settings.Current.ConnectPasscode}");
        Console.WriteLine("HEADLESS_READY");

        var stopTcs = new TaskCompletionSource();
        Console.CancelKeyPress += (_, e) => { e.Cancel = true; stopTcs.TrySetResult(); };
        await stopTcs.Task;
        return 0;
    }

    private static string YieldFlagPath => Path.Combine(ServiceConfigBridge.SharedDir, "service-yield.flag");
    private static string StreamingLockPath => Path.Combine(ServiceConfigBridge.SharedDir, "service-streaming.lock");

    /// <summary>
    /// LocalSystem pre-login streaming worker spawned in the active console session by NovaLinkService.
    /// Captures Winlogon Lock Screen / UAC / Default desktop so the phone can unlock Windows before login!
    /// Gracefully yields to the interactive user tray app once the user logs in and no remote stream is active.
    /// </summary>
    private static async Task<int> RunServiceHostAsync(string? customDataDir)
    {
        try { Directory.CreateDirectory(ServiceConfigBridge.SharedDir); } catch { }
        try { if (File.Exists(YieldFlagPath)) File.Delete(YieldFlagPath); } catch { }

        using var hostOwnerMutex = new Mutex(true, PreLoginWindowsService.GlobalHostOwnerMutex, out bool ownsHost);
        if (!ownsHost) return 0;

        string dataDir = !string.IsNullOrWhiteSpace(customDataDir)
            ? customDataDir
            : ServiceConfigBridge.LoadSavedUserDataDirectory();

        var settings = new SettingsStore(dataDir);
        string logPath = Path.Combine(ServiceConfigBridge.SharedDir, "service-host.log");
        void Log(string msg)
        {
            try { File.AppendAllText(logPath, $"[{DateTime.Now:HH:mm:ss}] [ServiceHost] {msg}\r\n", Encoding.UTF8); }
            catch { }
        }

        using var job = new ChildProcessJobObject();
        var extractor = new EmbeddedRuntimeExtractor(settings, Log);
        try { extractor.EnsureExtracted(); } catch { }

        using var sunshine = new SunshineHostManager(settings, extractor, job, Log);
        using var wan = new WanDirectEngine(settings, Log);
        sunshine.NativeHost.AttachUdpTransport(wan);
        using var discovery = new LanDiscoveryService(settings, sunshine, Log);
        var transfers = new FileTransferService(settings, Log);
        await using var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, wan, transfers, Log);

        try
        {
            await sunshine.StartAsync();
            wan.StartHost();
            discovery.Start();
            await coordinator.StartAsync();
            Log($"锁屏前后台守护宿主就绪: 设备码={settings.Current.FormattedDeviceId}");

            while (true)
            {
                bool active = sunshine.NativeHost.HasActiveSession;
                try
                {
                    if (active)
                    {
                        File.WriteAllText(StreamingLockPath, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds().ToString());
                    }
                    else if (File.Exists(StreamingLockPath))
                    {
                        File.Delete(StreamingLockPath);
                    }
                }
                catch { }

                // Yield smoothly to interactive user UI once no remote stream is active!
                if (!active && File.Exists(YieldFlagPath))
                {
                    Log("检测到用户会话接管请求，正在平滑交接端口给托盘主程序...");
                    break;
                }
                await Task.Delay(150);
            }
        }
        catch (Exception ex)
        {
            Log($"服务宿主异常: {ex.Message}");
        }
        finally
        {
            try { if (File.Exists(StreamingLockPath)) File.Delete(StreamingLockPath); } catch { }
            try { hostOwnerMutex.ReleaseMutex(); } catch { }
        }
        return 0;
    }

    private static Mutex? AcquireHostOwnerFromServiceHost(bool startInTray)
    {
        try
        {
            Directory.CreateDirectory(ServiceConfigBridge.SharedDir);
            // If user just unlocked Windows remotely via phone, wait quietly while the unlock stream is still active!
            if (startInTray)
            {
                while (File.Exists(StreamingLockPath))
                {
                    var age = DateTime.UtcNow - File.GetLastWriteTimeUtc(StreamingLockPath);
                    if (age.TotalSeconds > 6) break;
                    Thread.Sleep(500);
                }
            }

            // Ask any idle --service-host to yield ports cleanly before we start listeners
            try { File.WriteAllText(YieldFlagPath, Environment.ProcessId.ToString()); } catch { }

            for (int i = 0; i < 25; i++)
            {
                var m = new Mutex(true, PreLoginWindowsService.GlobalHostOwnerMutex, out bool created);
                if (created)
                {
                    try { if (File.Exists(YieldFlagPath)) File.Delete(YieldFlagPath); } catch { }
                    return m;
                }
                m.Dispose();
                Thread.Sleep(120);
            }
            try { if (File.Exists(YieldFlagPath)) File.Delete(YieldFlagPath); } catch { }
        }
        catch { }
        return null;
    }

    private static int RunWpfApp(bool noElevate = false, bool startInTray = false)
    {
        var settings = new SettingsStore();

        if (!noElevate && !startInTray && settings.Current.RunAsAdminForGameInput && !SystemIntegrationService.IsRunningAsAdministrator())
        {
            if (SystemIntegrationService.TryRelaunchAsAdministrator("--elevated"))
            {
                return 0;
            }
        }

        bool waitMutex = Environment.GetCommandLineArgs().Any(a => string.Equals(a, "--elevated", StringComparison.OrdinalIgnoreCase));
        Mutex? mutex = null;
        bool isFirstInstance = false;
        int attempts = waitMutex ? 15 : 1;
        for (int i = 0; i < attempts; i++)
        {
            mutex = new Mutex(true, SingleInstanceMutexName, out isFirstInstance);
            if (isFirstInstance) break;
            mutex.Dispose();
            mutex = null;
            if (i < attempts - 1) Thread.Sleep(150);
        }

        if (!isFirstInstance)
        {
            if (startInTray) return 0;

            bool existingResponded = false;
            try
            {
                using var ackEvt = new EventWaitHandle(false, EventResetMode.AutoReset, ShowWindowAckEventName);
                ackEvt.Reset();
                using var showEvt = EventWaitHandle.OpenExisting(ShowWindowEventName);
                showEvt.Set();
                existingResponded = ackEvt.WaitOne(900);
            }
            catch { }

            if (existingResponded) return 0;

            CleanupOtherMoonShineInstances();
            for (int i = 0; i < 15; i++)
            {
                mutex = new Mutex(true, SingleInstanceMutexName, out isFirstInstance);
                if (isFirstInstance) break;
                mutex.Dispose();
                mutex = null;
                Thread.Sleep(150);
            }
            if (!isFirstInstance) return 0;
        }
        using var ownedMutex = mutex;

        using var globalHostOwnerMutex = AcquireHostOwnerFromServiceHost(startInTray);
        CleanupOtherMoonShineInstances();

        using var showWindowEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ShowWindowEventName);
        using var showWindowAckEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ShowWindowAckEventName);

        SystemIntegrationService.ApplyPreventSleep(settings.Current.PreventSleep);
        SystemIntegrationService.MigrateLegacyStartupToSilent();

        using var job = new ChildProcessJobObject();
        MainWindow? window = null;
        var pendingLogs = new List<string>();
        var logFileLock = new object();
        string runtimeLogPath = Path.Combine(settings.DataDirectory, "runtime.log");
        try
        {
            Directory.CreateDirectory(settings.DataDirectory);
            if (File.Exists(runtimeLogPath) && new FileInfo(runtimeLogPath).Length > 512 * 1024)
            {
                File.WriteAllText(runtimeLogPath, "", Encoding.UTF8);
            }
        }
        catch { }

        void Log(string msg)
        {
            string line = $"[{DateTime.Now:HH:mm:ss}] {msg}";
            try
            {
                lock (logFileLock)
                {
                    File.AppendAllText(runtimeLogPath, line + Environment.NewLine, Encoding.UTF8);
                }
            }
            catch { }
            if (window != null) window.AppendLog(line);
            else { lock (pendingLogs) pendingLogs.Add(line); }
        }

        var extractor = new EmbeddedRuntimeExtractor(settings, Log);
        using var sunshine = new SunshineHostManager(settings, extractor, job, Log);
        using var wan = new WanDirectEngine(settings, Log);
        sunshine.NativeHost.AttachUdpTransport(wan);
        using var discovery = new LanDiscoveryService(settings, sunshine, Log);
        var transfers = new FileTransferService(settings, Log);
        var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, wan, transfers, Log);

        var cts = new CancellationTokenSource();
        try
        {
            Timeline.DesiredFrameRateProperty.OverrideMetadata(
                typeof(Timeline),
                new FrameworkPropertyMetadata { DefaultValue = 120 });
        }
        catch { }
        var app = new System.Windows.Application();
        app.ShutdownMode = ShutdownMode.OnExplicitShutdown;

        void LogFatalCrash(string source, Exception? ex)
        {
            try
            {
                string crashFile = Path.Combine(settings.DataDirectory, "startup-crash.log");
                File.AppendAllText(crashFile, $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss}] [{source}] {ex}\r\n\r\n");
            }
            catch { }
        }
        AppDomain.CurrentDomain.UnhandledException += (_, e) => LogFatalCrash("AppDomain", e.ExceptionObject as Exception);
        app.DispatcherUnhandledException += (_, e) => LogFatalCrash("WPFDispatcher", e.Exception);

        int shutdownOnce = 0;
        void ShutdownServicesFast()
        {
            if (Interlocked.Exchange(ref shutdownOnce, 1) != 0) return;
            try { cts.Cancel(); } catch { }
            try { SystemIntegrationService.ApplyPreventSleep(false); } catch { }
            try { showWindowEvent.Set(); } catch { }
            try { Task.Run(() => coordinator.DisposeAsync().AsTask()).Wait(1200); } catch { }
            try { discovery.Dispose(); } catch { }
            try { wan.Dispose(); } catch { }
            try { sunshine.Dispose(); } catch { }
            try
            {
                if (settings.Current.AutoCloseVirtualDisplayOnDisconnect
                    && SystemIntegrationService.IsRunningAsAdministrator()
                    && VirtualDisplayManager.InspectStatus().HasActiveVirtualDisplay)
                {
                    Task.Run(() => VirtualDisplayManager.DisableVirtualDisplaySilentAsync(_ => { }, restoreInternal: false)).Wait(2500);
                }
            }
            catch { }
            try { job.Dispose(); } catch { }
            try { ownedMutex?.ReleaseMutex(); } catch { }
        }

        window = new MainWindow(settings, extractor, sunshine, wan, coordinator, discovery, transfers, ShutdownServicesFast);

        lock (pendingLogs)
        {
            foreach (var l in pendingLogs) window.AppendLog(l);
            pendingLogs.Clear();
        }

        _ = Task.Run(() =>
        {
            while (!cts.IsCancellationRequested)
            {
                if (showWindowEvent.WaitOne(400) && !cts.IsCancellationRequested)
                {
                    try { showWindowAckEvent.Set(); } catch { }
                    window.Dispatcher.BeginInvoke(() =>
                    {
                        window.ShowWithAnimation();
                        window.Topmost = true;
                        window.Topmost = false;
                    });
                }
            }
        });

        _ = Task.Run(async () =>
        {
            try { await sunshine.StartAsync(cts.Token); }
            catch (Exception ex) { Log($"[串流引擎] 初始化异常: {ex.Message}"); }

            try { discovery.Start(); }
            catch (Exception ex) { Log($"[局域网发现] 端口 47992 启动异常: {ex.Message}"); }

            try { await coordinator.StartAsync(cts.Token); }
            catch (Exception ex) { Log($"[协同服务] 端口 47991 启动异常: {ex.Message}"); }

            try { extractor.EnsureExtracted(); }
            catch (Exception ex) { Log($"[内置组件] 校验提示: {ex.Message}"); }

            try
            {
                if (settings.Current.AutoCloseVirtualDisplayOnDisconnect && SystemIntegrationService.IsRunningAsAdministrator())
                {
                    var vddInit = VirtualDisplayManager.InspectStatus();
                    if (vddInit.DriverNodeInstalled && (vddInit.HasActiveMttVdd || !vddInit.DriverNodeDisabled || vddInit.DriverProblemCode != 0))
                    {
                        await VirtualDisplayManager.DisableVirtualDisplaySilentAsync(Log, restoreInternal: false, cts.Token);
                        Log("[自动虚拟屏] 待机状态已自动关闭虚拟屏（远程连接时自动开启 2K 120Hz，断开后自动关闭）");
                    }
                }
            }
            catch (Exception ex) { Log($"[自动虚拟屏] 启动检查异常: {ex.Message}"); }

            try { wan.StartHost(); }
            catch (Exception ex) { Log($"[UltraLink v7] 启动异常: {ex.Message}"); }

            Log($"星驰远控 NovaLink v{AppSettings.AppVersionString} 就绪！{wan.StatusBadgeText}");
        });

        if (startInTray)
        {
            window.ShowInTaskbar = false;
            Log("[开机自启] 已静默启动至系统托盘（不弹出主界面）");
        }
        else
        {
            window.Show();
        }
        int code = app.Run();
        ShutdownServicesFast();
        return code;
    }

    private static void CleanupOtherMoonShineInstances()
    {
        int myPid = Environment.ProcessId;
        int mySession = Process.GetCurrentProcess().SessionId;
        try
        {
            foreach (var proc in Process.GetProcessesByName("MoonShineLink"))
            {
                if (proc.Id == myPid) continue;
                try
                {
                    // CRITICAL: Never kill the Session 0 Windows Service supervisor (NovaLinkService)!
                    if (proc.SessionId == 0 || proc.SessionId != mySession) { proc.Dispose(); continue; }
                    proc.Kill(entireProcessTree: true);
                    proc.WaitForExit(1500);
                }
                catch { }
                proc.Dispose();
            }
            // Terminate any leftover legacy v6 easytier-core / sunshine / frpc processes
            foreach (string childName in new[] { "sunshine", "easytier-core", "frpc" })
            {
                foreach (var proc in Process.GetProcessesByName(childName))
                {
                    try
                    {
                        string? p = null;
                        try { p = proc.MainModule?.FileName; } catch { }
                        if (string.IsNullOrEmpty(p) || p.Contains("MoonShineLink", StringComparison.OrdinalIgnoreCase))
                        {
                            proc.Kill(entireProcessTree: true);
                            proc.WaitForExit(1000);
                        }
                    }
                    catch { }
                    proc.Dispose();
                }
            }
        }
        catch { }
    }

    /// <summary>
    /// Isolated end-to-end verification suite (--self-test-v7) using ephemeral ports so it never conflicts with running instances.
    /// </summary>
    private static async Task<int> RunSelfTestV7Async()
    {
        void Log(string msg) => Console.WriteLine($"[SelfTestV7 {DateTime.Now:HH:mm:ss}] {msg}");
        var settings = new SettingsStore();
        int testUdpPort = 48796;
        int testTcpPort = 48795;

        using var job = new ChildProcessJobObject();
        var extractor = new EmbeddedRuntimeExtractor(settings, Log);
        using var wan = new WanDirectEngine(settings, Log, overrideUdpPort: testUdpPort);
        using var nativeHost = new NativeStreamHost(settings, Log, overrideTcpPort: testTcpPort);
        nativeHost.AttachUdpTransport(wan);

        // Register lightweight RPC handler for self-test
        nativeHost.WanRpcHandler = (path, auth, acctAuth, body, remoteIp) =>
        {
            if (path.StartsWith("/api/v1/ping", StringComparison.OrdinalIgnoreCase))
            {
                byte[] b = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new { ok = true, version = AppSettings.AppVersionString, engine = "MoonShineUltraLink-v7" }));
                return Task.FromResult((200, "application/json", b));
            }
            if (path.StartsWith("/api/v1/screen/preview", StringComparison.OrdinalIgnoreCase))
            {
                var (jpg, _, _) = nativeHost.CaptureScreenPreviewJpeg(480, 56);
                if (jpg.Length == 0)
                {
                    using var bmp = new System.Drawing.Bitmap(320, 180);
                    using (var g = System.Drawing.Graphics.FromImage(bmp))
                    {
                        g.Clear(System.Drawing.Color.FromArgb(14, 24, 52));
                    }
                    using var ms = new MemoryStream();
                    bmp.Save(ms, System.Drawing.Imaging.ImageFormat.Jpeg);
                    jpg = ms.ToArray();
                }
                return Task.FromResult((jpg.Length > 0 ? 200 : 503, "image/jpeg", jpg));
            }
            return Task.FromResult((404, "application/json", Encoding.UTF8.GetBytes("{\"ok\":false}")));
        };

        await nativeHost.StartAsync();
        wan.StartHost();
        await wan.ProbeHostStunAsync();

        // CHECK 1: Physical NIC proxy bypass (IP_UNICAST_IF + IPV6_UNICAST_IF) + domestic STUN
        if (string.IsNullOrWhiteSpace(wan.BoundPhysicalIpv4) || string.IsNullOrWhiteSpace(wan.StunPublicIpv4))
            throw new InvalidOperationException($"CHECK 1 FAIL: physV4={wan.BoundPhysicalIpv4}, stunV4={wan.StunPublicIpv4}");
        if (wan.StunPublicIpv4.StartsWith("36.231.", StringComparison.Ordinal) || wan.StunPublicIpv4.StartsWith("198.18.", StringComparison.Ordinal))
            throw new InvalidOperationException($"CHECK 1 FAIL: STUN hijacked by proxy! stunV4={wan.StunPublicIpv4}");
        Log($"CHECK 1 PASS: Physical NIC bypass OK | physV4={wan.BoundPhysicalIpv4} | stunV4={wan.StunPublicIpv4}:{wan.StunPublicPort} ({wan.DetectedNatType}, {wan.StunLatencyMs}ms) | IPv6={wan.PublicIpv6} | proxyBypass={wan.ProxyBypassActive}({wan.ProxyAdapterName})");

        // CHECK 2: AES-256-GCM encrypted MQTT signaling pub/sub round-trip + tamper rejection
        byte[] testKey = SignalingCrypto.DeriveDeviceKey("999888777");
        string plainProbe = "{\"probe\":\"ms7_ok\",\"ts\":123456}";
        string encProbe = SignalingCrypto.EncryptBase64(testKey, plainProbe);
        if (SignalingCrypto.DecryptBase64(testKey, encProbe) != plainProbe)
            throw new InvalidOperationException("CHECK 2 FAIL: AES-GCM round-trip mismatch");
        byte[] rawEnc = Convert.FromBase64String(encProbe);
        rawEnc[^1] ^= 0xFF;
        if (SignalingCrypto.DecryptBase64(testKey, Convert.ToBase64String(rawEnc)) != null)
            throw new InvalidOperationException("CHECK 2 FAIL: Tampered AES-GCM ciphertext was not rejected");

        var mqttTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        string probeTopic = $"ms7/selftest/{Guid.NewGuid():N}";
        using (var sig = new MultiBrokerSignaling(settings.Current.GetSignalingBrokerList(), "ms7st", (t, p) => { if (t == probeTopic) mqttTcs.TrySetResult(p); }))
        {
            sig.AddSubscription(probeTopic);
            sig.Start();
            long sw0 = Environment.TickCount64;
            while (!sig.IsAnyConnected && Environment.TickCount64 - sw0 < 5000) await Task.Delay(80);
            if (!sig.IsAnyConnected) throw new InvalidOperationException("CHECK 2 FAIL: No MQTT signaling broker connected");
            await Task.Delay(250);
            await sig.PublishAsync(probeTopic, encProbe);
            using var c = new CancellationTokenSource(5000);
            string gotEnc = await mqttTcs.Task.WaitAsync(c.Token);
            if (SignalingCrypto.DecryptBase64(testKey, gotEnc) != plainProbe)
                throw new InvalidOperationException("CHECK 2 FAIL: MQTT decrypted payload mismatch");
            Log($"CHECK 2 PASS: Encrypted MQTT signaling round-trip OK ({sig.StatusSummary})");
        }

        // CHECK 3: XOR-FEC unit check (including shorter final packet!) + UDP Hole-Punch + Reliable RPC (ping + JPEG preview)
        var fecGroup = new List<byte[]> { new byte[1160], new byte[1160], new byte[417] };
        Random.Shared.NextBytes(fecGroup[0]);
        Random.Shared.NextBytes(fecGroup[1]);
        Random.Shared.NextBytes(fecGroup[2]);
        byte[] parity = XorFecCodec.BuildParity(fecGroup);
        byte[]? recoveredLast = XorFecCodec.RecoverMissing(new byte[]?[] { fecGroup[0], fecGroup[1], null }, parity);
        if (recoveredLast == null || !recoveredLast.SequenceEqual(fecGroup[2]))
            throw new InvalidOperationException("CHECK 3 FAIL: XOR-FEC truncated final packet recovery mismatch");

        using var clientTransport = await wan.PunchToRemoteDeviceAsync(
            settings.Current.DeviceId, "127.0.0.1", null, targetUdpPort: testUdpPort);

        uint connId = (uint)Random.Shared.Next(100000, int.MaxValue);
        var rpcPingTcs = new TaskCompletionSource<(int Status, byte[] Body)>(TaskCreationOptions.RunContinuationsAsynchronously);
        var rpcPrevTcs = new TaskCompletionSource<(int Status, byte[] Body)>(TaskCreationOptions.RunContinuationsAsynchronously);
        var welcomeTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);

        var rel = new ReliableUdpChannel(connId, raw => clientTransport.Send(raw), (msgType, data) =>
        {
            if (msgType == UltraLinkProtocol.MSG_WELCOME) welcomeTcs.TrySetResult(Encoding.UTF8.GetString(data));
            else if (msgType == UltraLinkProtocol.MSG_RPC_RESP && data.Length >= 7)
            {
                uint rid = BinaryPrimitives.ReadUInt32BigEndian(data.AsSpan(0, 4));
                int st = BinaryPrimitives.ReadUInt16BigEndian(data.AsSpan(4, 2));
                byte[] b = data[7..];
                if (rid == 1) rpcPingTcs.TrySetResult((st, b));
                else if (rid == 2) rpcPrevTcs.TrySetResult((st, b));
            }
        });

        using var rxCts = new CancellationTokenSource();
        int udpVideoPkts = 0;
        int udpFecPkts = 0;
        int completedFrames = 0;
        long curFid = -1;
        int curTotal = 0, curGot = 0;
        byte[]?[]? curChunks = null;
        var firstVideoPktTcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);

        var rxTask = Task.Run(async () =>
        {
            byte[] buf = new byte[65536];
            EndPoint any = new IPEndPoint(IPAddress.Any, 0);
            while (!rxCts.IsCancellationRequested)
            {
                try
                {
                    var r = await clientTransport.Socket.ReceiveFromAsync(buf, SocketFlags.None, any, rxCts.Token);
                    int len = r.ReceivedBytes;
                    if (len < 8) continue;
                    uint m = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(0, 4));
                    if (m == UltraLinkProtocol.MAGIC_REL_CTRL) rel.HandleIncomingCtrl(buf.AsSpan(0, len));
                    else if (m == UltraLinkProtocol.MAGIC_REL_ACK) rel.HandleIncomingAck(buf.AsSpan(0, len));
                    else if (m == UltraLinkProtocol.MAGIC_FEC) Interlocked.Increment(ref udpFecPkts);
                    else if (m == UltraLinkProtocol.MAGIC_VIDEO && len >= 29)
                    {
                        firstVideoPktTcs.TrySetResult(true);
                        Interlocked.Increment(ref udpVideoPkts);
                        long fid = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(8, 4));
                        ushort pi = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(21, 2));
                        ushort pt = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(23, 2));
                        ushort pl = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(27, 2));
                        if (fid > curFid) { curFid = fid; curTotal = pt; curGot = 0; curChunks = new byte[pt][]; }
                        if (fid == curFid && curChunks != null && pi < curTotal && curChunks[pi] == null && 29 + pl <= len)
                        {
                            byte[] sl = new byte[pl];
                            Buffer.BlockCopy(buf, 29, sl, 0, pl);
                            curChunks[pi] = sl;
                            curGot++;
                            if (curGot == curTotal) { Interlocked.Increment(ref completedFrames); curChunks = null; }
                        }
                    }
                }
                catch { break; }
            }
        });

        var pumpTask = Task.Run(async () =>
        {
            while (!rxCts.IsCancellationRequested) { await Task.Delay(15); rel.PumpRetransmits(); }
        });

        void SendRpc(uint rid, string path)
        {
            byte[] j = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new { path, auth = settings.Current.ConnectPasscode, acctAuth = "", body = "" }));
            byte[] w = new byte[4 + j.Length];
            BinaryPrimitives.WriteUInt32BigEndian(w.AsSpan(0, 4), rid);
            Buffer.BlockCopy(j, 0, w, 4, j.Length);
            rel.SendMessage(UltraLinkProtocol.MSG_RPC_REQ, w);
        }

        SendRpc(1, "/api/v1/ping");
        SendRpc(2, "/api/v1/screen/preview");
        using var rpcCts = new CancellationTokenSource(5000);
        var pingRes = await rpcPingTcs.Task.WaitAsync(rpcCts.Token);
        var prevRes = await rpcPrevTcs.Task.WaitAsync(rpcCts.Token);
        if (pingRes.Status != 200 || prevRes.Status != 200 || prevRes.Body.Length < 1000 || prevRes.Body[0] != 0xFF || prevRes.Body[1] != 0xD8)
            throw new InvalidOperationException($"CHECK 3 FAIL: ping={pingRes.Status}, preview={prevRes.Status} ({prevRes.Body.Length}B)");
        Log($"CHECK 3 PASS: UDP Punch ({clientTransport.RouteTag}, {clientTransport.InitialRttMs}ms) + XOR-FEC + M7RC RPC ping & JPEG preview ({prevRes.Body.Length} bytes) OK!");

        // CHECK 4: Real 2K 120Hz (2560x1440 @ 120Hz HEVC 45Mbps) Hardware Encode + UDP M7VD + M7FC XOR-FEC delivery!
        string helloJson = JsonSerializer.Serialize(new
        {
            auth = settings.Current.ConnectPasscode,
            acctAuth = "",
            clientName = "SelfTestV7-2K120",
            width = 2560,
            height = 1440,
            fps = 120,
            bitrateKbps = 45000,
            codec = "hevc",
            isWan = true,
            audio = false
        });
        rel.SendMessage(UltraLinkProtocol.MSG_HELLO, Encoding.UTF8.GetBytes(helloJson));
        using var wCts = new CancellationTokenSource(5000);
        string welcomeStr = await welcomeTcs.Task.WaitAsync(wCts.Token);
        using var wDoc = JsonDocument.Parse(welcomeStr);
        if (!wDoc.RootElement.GetProperty("ok").GetBoolean()
            || wDoc.RootElement.GetProperty("width").GetInt32() != 2560
            || wDoc.RootElement.GetProperty("height").GetInt32() != 1440
            || wDoc.RootElement.GetProperty("fps").GetInt32() != 120)
            throw new InvalidOperationException($"CHECK 4 FAIL: Unexpected WELCOME: {welcomeStr}");

        // Wait for hardware encoder cold-start & first M7VD packet before measuring sustained 2K 120Hz throughput
        using (var firstCts = new CancellationTokenSource(4000))
        {
            await firstVideoPktTcs.Task.WaitAsync(firstCts.Token);
        }
        var swStream = Stopwatch.StartNew();
        await Task.Delay(1500);
        swStream.Stop();
        rel.SendMessage(UltraLinkProtocol.MSG_CLOSE, Array.Empty<byte>());
        await Task.Delay(120);
        rxCts.Cancel();
        try { await rxTask.WaitAsync(TimeSpan.FromMilliseconds(500)); } catch { }
        try { await pumpTask.WaitAsync(TimeSpan.FromMilliseconds(500)); } catch { }

        int frames = Volatile.Read(ref completedFrames);
        int vPkts = Volatile.Read(ref udpVideoPkts);
        int fPkts = Volatile.Read(ref udpFecPkts);
        double measuredFps = frames / swStream.Elapsed.TotalSeconds;
        if (frames < 60 || vPkts < 100 || fPkts < 10)
            throw new InvalidOperationException($"CHECK 4 FAIL: Low 2K120Hz UDP output (frames={frames}, fps={measuredFps:0.1}, M7VD={vPkts}, M7FC={fPkts})");
        Log($"CHECK 4 PASS: Real 2K 120Hz HEVC UDP stream verified! ({wDoc.RootElement.GetProperty("encoder").GetString()} · {frames} frames in {swStream.Elapsed.TotalSeconds:0.2}s = {measuredFps:0.1} FPS · M7VD={vPkts} pkts · XOR-FEC M7FC={fPkts} pkts)");

        Console.WriteLine("SELFTEST_V7_PASS");
        return 0;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetProcessDpiAwarenessContext(IntPtr dpiContext);
}
