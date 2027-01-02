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
using Vortice.Direct3D;
using Vortice.Direct3D11;
using Vortice.DXGI;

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
            return RunServiceHost(customDataDir);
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
        using var sunshine = new SunshineHostManager(settings, _ => { });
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
        var extractor = new EmbeddedRuntimeExtractor(settings, Log);
        extractor.EnsureExtracted();

        using var sunshine = new SunshineHostManager(settings, Log);
        using var wan = new WanDirectEngine(settings, Log);
        sunshine.NativeHost.AttachUdpTransport(wan);
        using var discovery = new LanDiscoveryService(settings, sunshine, Log);
        var transfers = new FileTransferService(settings, Log);
        await using var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, wan, transfers, Log, isPreLoginServiceHost: false);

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
    private static Mutex CreatePermissiveGlobalHostMutex(out bool createdNew)
    {
        var security = new System.Security.AccessControl.MutexSecurity();
        security.AddAccessRule(new System.Security.AccessControl.MutexAccessRule(
            new System.Security.Principal.SecurityIdentifier(System.Security.Principal.WellKnownSidType.LocalSystemSid, null),
            System.Security.AccessControl.MutexRights.FullControl,
            System.Security.AccessControl.AccessControlType.Allow));
        security.AddAccessRule(new System.Security.AccessControl.MutexAccessRule(
            new System.Security.Principal.SecurityIdentifier(System.Security.Principal.WellKnownSidType.BuiltinAdministratorsSid, null),
            System.Security.AccessControl.MutexRights.FullControl,
            System.Security.AccessControl.AccessControlType.Allow));
        security.AddAccessRule(new System.Security.AccessControl.MutexAccessRule(
            new System.Security.Principal.SecurityIdentifier(System.Security.Principal.WellKnownSidType.WorldSid, null),
            System.Security.AccessControl.MutexRights.Synchronize | System.Security.AccessControl.MutexRights.Modify,
            System.Security.AccessControl.AccessControlType.Allow));
        return System.Threading.MutexAcl.Create(false, PreLoginWindowsService.GlobalHostOwnerMutex, out createdNew, security);
    }

    private static EventWaitHandle CreatePermissiveGlobalYieldEvent()
    {
        var security = new System.Security.AccessControl.EventWaitHandleSecurity();
        security.AddAccessRule(new System.Security.AccessControl.EventWaitHandleAccessRule(
            new System.Security.Principal.SecurityIdentifier(System.Security.Principal.WellKnownSidType.LocalSystemSid, null),
            System.Security.AccessControl.EventWaitHandleRights.FullControl,
            System.Security.AccessControl.AccessControlType.Allow));
        security.AddAccessRule(new System.Security.AccessControl.EventWaitHandleAccessRule(
            new System.Security.Principal.SecurityIdentifier(System.Security.Principal.WellKnownSidType.BuiltinAdministratorsSid, null),
            System.Security.AccessControl.EventWaitHandleRights.FullControl,
            System.Security.AccessControl.AccessControlType.Allow));
        security.AddAccessRule(new System.Security.AccessControl.EventWaitHandleAccessRule(
            new System.Security.Principal.SecurityIdentifier(System.Security.Principal.WellKnownSidType.WorldSid, null),
            System.Security.AccessControl.EventWaitHandleRights.Synchronize | System.Security.AccessControl.EventWaitHandleRights.Modify,
            System.Security.AccessControl.AccessControlType.Allow));
        return System.Threading.EventWaitHandleAcl.Create(
            initialState: false,
            EventResetMode.ManualReset,
            PreLoginWindowsService.GlobalYieldServiceHostEvent,
            out _,
            security);
    }

    /// <summary>
    /// Synchronous outer wrapper so WaitOne(0) and ReleaseMutex() ALWAYS execute on the exact same OS thread
    /// (never crossing await continuations onto ThreadPool threads).
    /// </summary>
    private static int RunServiceHost(string? customDataDir)
    {
        ServiceConfigBridge.EnsureLockedSharedDir();
        try { if (File.Exists(YieldFlagPath)) File.Delete(YieldFlagPath); } catch { }

        using var yieldEvent = CreatePermissiveGlobalYieldEvent();
        try { yieldEvent.Reset(); } catch { }

        using var hostOwnerMutex = CreatePermissiveGlobalHostMutex(out _);
        bool ownsHost = false;
        try { ownsHost = hostOwnerMutex.WaitOne(0); }
        catch (AbandonedMutexException) { ownsHost = true; }
        if (!ownsHost) return 0;

        try
        {
            return RunServiceHostBodyAsync(customDataDir, yieldEvent).GetAwaiter().GetResult();
        }
        finally
        {
            // Runs on the exact main thread that acquired hostOwnerMutex after all listeners are disposed!
            try { hostOwnerMutex.ReleaseMutex(); } catch { }
        }
    }

    private static async Task<int> RunServiceHostBodyAsync(string? customDataDir, EventWaitHandle yieldEvent)
    {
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

        // In LocalSystem service-host mode, extract runtime payloads strictly into ACL-locked ProgramData\NovaLink\runtime
        var extractor = new EmbeddedRuntimeExtractor(settings, Log, isServiceHost: true);
        try { extractor.EnsureExtracted(); } catch { }

        using var sunshine = new SunshineHostManager(settings, Log);
        using var wan = new WanDirectEngine(settings, Log);
        sunshine.NativeHost.AttachUdpTransport(wan);
        using var discovery = new LanDiscoveryService(settings, sunshine, Log);
        var transfers = new FileTransferService(settings, Log);
        await using var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, wan, transfers, Log, isPreLoginServiceHost: true);

        try
        {
            await sunshine.StartAsync();
            wan.StartHost();
            discovery.Start();
            await coordinator.StartAsync();
            Log($"锁屏前后台守护宿主就绪: 设备码={settings.Current.FormattedDeviceId}");

            bool yieldedToGui = false;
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

                // Yield smoothly to interactive user UI (both elevated via file and non-elevated via Global yieldEvent)!
                bool yieldRequested = yieldEvent.WaitOne(0) || File.Exists(YieldFlagPath);
                if (!active && yieldRequested)
                {
                    yieldedToGui = true;
                    Log("检测到用户会话接管请求，正在平滑交接端口给托盘主程序...");
                    break;
                }
                await Task.Delay(150);
            }
            if (yieldedToGui)
            {
                // Immediately release UDP 47996/47992 WITHOUT publishing a bogus "offline" MQTT retained message!
                try { wan.StopHost(publishOffline: false); } catch { }
                try { discovery.Stop(); } catch { }
            }
        }
        catch (Exception ex)
        {
            Log($"服务宿主异常: {ex.Message}");
        }
        finally
        {
            try { if (File.Exists(StreamingLockPath)) File.Delete(StreamingLockPath); } catch { }
            try { yieldEvent.Reset(); } catch { }
        }
        return 0;
    }

    private static Mutex? AcquireHostOwnerFromServiceHost(bool startInTray)
    {
        EventWaitHandle? yieldEvent = null;
        try
        {
            try { Directory.CreateDirectory(ServiceConfigBridge.SharedDir); } catch { }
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

            // Signal any idle --service-host via permissive Global EventWaitHandle (works even when non-elevated!)
            try
            {
                yieldEvent = CreatePermissiveGlobalYieldEvent();
                yieldEvent.Set();
            }
            catch { }
            try { File.WriteAllText(YieldFlagPath, Environment.ProcessId.ToString()); } catch { }

            for (int i = 0; i < 60; i++)
            {
                var m = CreatePermissiveGlobalHostMutex(out _);
                bool acquired = false;
                try { acquired = m.WaitOne(120); }
                catch (AbandonedMutexException) { acquired = true; }
                if (acquired)
                {
                    try { yieldEvent?.Reset(); } catch { }
                    try { if (File.Exists(YieldFlagPath)) File.Delete(YieldFlagPath); } catch { }
                    return m;
                }
                m.Dispose();
            }
            try { yieldEvent?.Reset(); } catch { }
            try { if (File.Exists(YieldFlagPath)) File.Delete(YieldFlagPath); } catch { }
        }
        catch { }
        finally
        {
            try { yieldEvent?.Dispose(); } catch { }
        }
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
        using var sunshine = new SunshineHostManager(settings, Log);
        using var wan = new WanDirectEngine(settings, Log);
        sunshine.NativeHost.AttachUdpTransport(wan);
        using var discovery = new LanDiscoveryService(settings, sunshine, Log);
        var transfers = new FileTransferService(settings, Log);
        var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, wan, transfers, Log);

        using var cts = new CancellationTokenSource();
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
            try { globalHostOwnerMutex?.ReleaseMutex(); } catch { }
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

            Log($"NovaLink v{AppSettings.AppVersionString} 就绪！{wan.StatusBadgeText}");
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
            // Terminate only leftover legacy MoonShineLink-owned easytier-core / sunshine / frpc processes
            foreach (string childName in new[] { "sunshine", "easytier-core", "frpc" })
            {
                foreach (var proc in Process.GetProcessesByName(childName))
                {
                    try
                    {
                        string? p = null;
                        try { p = proc.MainModule?.FileName; } catch { }
                        if (!string.IsNullOrEmpty(p)
                            && (p.Contains("MoonShineLink", StringComparison.OrdinalIgnoreCase)
                                || p.Contains("NovaLink", StringComparison.OrdinalIgnoreCase)))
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
        string tempSettingsDir = Path.Combine(Path.GetTempPath(), $"novalink_selftest_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempSettingsDir);
        try
        {
            var realSettings = new SettingsStore();
            string srcSettingsFile = Path.Combine(realSettings.DataDirectory, "settings.json");
            if (File.Exists(srcSettingsFile))
            {
                File.Copy(srcSettingsFile, Path.Combine(tempSettingsDir, "settings.json"), overwrite: true);
            }
            var settings = new SettingsStore(tempSettingsDir);
            int testUdpPort = 48796;
            int testTcpPort = 48795;

        var extractor = new EmbeddedRuntimeExtractor(settings, Log);
        using var wan = new WanDirectEngine(settings, Log, overrideUdpPort: testUdpPort);
        using var nativeHost = new NativeStreamHost(settings, Log, overrideTcpPort: testTcpPort);
        using var selfTestWall = new ScreenWallCaptureService();
        nativeHost.AttachUdpTransport(wan);

        // Register lightweight RPC handler for self-test
        nativeHost.WanRpcHandler = async (path, auth, acctAuth, body, remoteIp) =>
        {
            if (path.StartsWith("/api/v1/ping", StringComparison.OrdinalIgnoreCase))
            {
                byte[] b = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new { ok = true, version = AppSettings.AppVersionString, engine = "MoonShineUltraLink-v7" }));
                return (200, "application/json", b);
            }
            if (path.StartsWith("/api/v1/screen-wall/frame", StringComparison.OrdinalIgnoreCase))
            {
                byte[] jpg = await selfTestWall.GetSingleFrameAsync("standard", CancellationToken.None, wanMode: true);
                return (jpg.Length > 0 ? 200 : 503, "image/jpeg", jpg);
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
                return (jpg.Length > 0 ? 200 : 503, "image/jpeg", jpg);
            }
            return (404, "application/json", Encoding.UTF8.GetBytes("{\"ok\":false}"));
        };

        await nativeHost.StartAsync();
        wan.StartHost();
        await wan.ProbeHostStunAsync();

        // CHECK 1: Physical NIC proxy bypass (IP_UNICAST_IF + IPV6_UNICAST_IF) + domestic STUN
        if (string.IsNullOrWhiteSpace(wan.BoundPhysicalIpv4) || string.IsNullOrWhiteSpace(wan.StunPublicIpv4))
            throw new InvalidOperationException($"CHECK 1 FAIL: physV4={wan.BoundPhysicalIpv4}, stunV4={wan.StunPublicIpv4}");
        if (wan.StunPublicIpv4.StartsWith("36.231.", StringComparison.Ordinal) || wan.StunPublicIpv4.StartsWith("198.18.", StringComparison.Ordinal))
            throw new InvalidOperationException($"CHECK 1 FAIL: STUN hijacked by proxy! stunV4={wan.StunPublicIpv4}");
        Log($"CHECK 1 PASS: Physical NIC bypass OK | physV4={wan.BoundPhysicalIpv4} | stunV4={wan.StunPublicIpv4}:{wan.StunPublicPort} ({wan.DetectedNatType}, {wan.StunLatencyMs}ms) | IPv6={wan.PublicIpv6} (total={wan.PublicIpv6List.Count}) | proxyBypass={wan.ProxyBypassActive}({wan.ProxyAdapterName})");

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
            settings.Current.DeviceId, "127.0.0.1", null, targetUdpPort: testUdpPort, authSecret: settings.Current.ConnectPasscode);

        uint connId = (uint)Random.Shared.Next(100000, int.MaxValue);
        var rpcPingTcs = new TaskCompletionSource<(int Status, byte[] Body)>(TaskCreationOptions.RunContinuationsAsynchronously);
        var rpcPrevTcs = new TaskCompletionSource<(int Status, byte[] Body)>(TaskCreationOptions.RunContinuationsAsynchronously);
        var rpcWallTcs = new TaskCompletionSource<(int Status, byte[] Body)>(TaskCreationOptions.RunContinuationsAsynchronously);
        var kexTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        var welcomeTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        SecureEnvelopeCipher? m7Cipher = null;
        bool encOut = false;

        void SendProtected(ReadOnlySpan<byte> inner)
        {
            if (encOut && m7Cipher != null) clientTransport.Send(m7Cipher.Encrypt(inner));
            else clientTransport.Send(inner);
        }

        var rel = new ReliableUdpChannel(connId, raw => SendProtected(raw), (msgType, data) =>
        {
            if (msgType == UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP) kexTcs.TrySetResult(Encoding.UTF8.GetString(data));
            else if (msgType == UltraLinkProtocol.MSG_WELCOME) welcomeTcs.TrySetResult(Encoding.UTF8.GetString(data));
            else if (msgType == UltraLinkProtocol.MSG_RPC_RESP && data.Length >= 7)
            {
                uint rid = BinaryPrimitives.ReadUInt32BigEndian(data.AsSpan(0, 4));
                int st = BinaryPrimitives.ReadUInt16BigEndian(data.AsSpan(4, 2));
                byte[] b = data[7..];
                if (rid == 1) rpcPingTcs.TrySetResult((st, b));
                else if (rid == 2) rpcPrevTcs.TrySetResult((st, b));
                else if (rid == 3) rpcWallTcs.TrySetResult((st, b));
            }
        });

        using var rxCts = new CancellationTokenSource();
        int udpVideoPkts = 0;
        int udpFecPkts = 0;
        int completedFrames = 0;
        long curFid = -1;
        bool curIsKey = false;
        int curTotal = 0, curGot = 0;
        byte[]?[]? curChunks = null;
        var capturedSamples = new List<(byte[] AnnexB, bool IsKey)>();
        bool capturedKeyOnce = false;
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
                    byte[] pktBuf = buf;
                    uint outerM = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(0, 4));
                    if (outerM == UltraLinkProtocol.MAGIC_SECURE && m7Cipher != null)
                    {
                        byte[]? plain = m7Cipher.Decrypt(buf.AsSpan(0, len));
                        if (plain == null || plain.Length < 8) continue;
                        pktBuf = plain;
                        len = plain.Length;
                    }
                    else if (encOut) continue;

                    uint m = BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(0, 4));
                    if (m == UltraLinkProtocol.MAGIC_REL_CTRL) rel.HandleIncomingCtrl(pktBuf.AsSpan(0, len));
                    else if (m == UltraLinkProtocol.MAGIC_REL_ACK) rel.HandleIncomingAck(pktBuf.AsSpan(0, len));
                    else if (m == UltraLinkProtocol.MAGIC_FEC) Interlocked.Increment(ref udpFecPkts);
                    else if (m == UltraLinkProtocol.MAGIC_VIDEO && len >= 29)
                    {
                        firstVideoPktTcs.TrySetResult(true);
                        Interlocked.Increment(ref udpVideoPkts);
                        long fid = BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(8, 4));
                        bool isKey = (pktBuf[20] & 1) != 0;
                        ushort pi = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(21, 2));
                        ushort pt = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(23, 2));
                        ushort pl = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(27, 2));
                        if (fid > curFid) { curFid = fid; curIsKey = isKey; curTotal = pt; curGot = 0; curChunks = new byte[pt][]; }
                        if (fid == curFid && curChunks != null && pi < curTotal && curChunks[pi] == null && 29 + pl <= len)
                        {
                            byte[] sl = new byte[pl];
                            Buffer.BlockCopy(pktBuf, 29, sl, 0, pl);
                            curChunks[pi] = sl;
                            curGot++;
                            if (curGot == curTotal)
                            {
                                Interlocked.Increment(ref completedFrames);
                                if (capturedSamples.Count < 16 && (capturedKeyOnce || curIsKey))
                                {
                                    capturedKeyOnce = true;
                                    int sum = 0;
                                    for (int ci = 0; ci < curTotal; ci++) sum += curChunks[ci]!.Length;
                                    byte[] au = new byte[sum];
                                    int pos = 0;
                                    for (int ci = 0; ci < curTotal; ci++)
                                    {
                                        Buffer.BlockCopy(curChunks[ci]!, 0, au, pos, curChunks[ci]!.Length);
                                        pos += curChunks[ci]!.Length;
                                    }
                                    lock (capturedSamples) { if (capturedSamples.Count < 16) capturedSamples.Add((au, curIsKey)); }
                                }
                                curChunks = null;
                            }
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

        // CHECK 3A: Mandatory UltraLink v7.2 ECDH P-256 + HKDF-SHA256 M7SE key exchange + tamper & 256-bit replay tests
        var (testAKey, testAPub) = SignalingCrypto.CreateEphemeralP256KeyPair();
        var (testBKey, testBPub) = SignalingCrypto.CreateEphemeralP256KeyPair();
        using (testAKey)
        using (testBKey)
        {
            byte[]? sA = SignalingCrypto.DeriveP256SharedSecret(testAKey, testBPub);
            byte[]? sB = SignalingCrypto.DeriveP256SharedSecret(testBKey, testAPub);
            if (sA == null || sB == null || !sA.SequenceEqual(sB))
                throw new InvalidOperationException("CHECK 3A FAIL: P-256 ECDH shared secret mismatch");
            byte[] kTest = SignalingCrypto.DerivePfsSessionKey(sA, "sec", 42, "aa", "bb", testAPub, testBPub);
            using var encT = new SecureEnvelopeCipher(kTest, 42, isHost: false);
            using var decT = new SecureEnvelopeCipher(kTest, 42, isHost: true);
            byte[] pt0 = Encoding.UTF8.GetBytes("hello-pfs");
            var pkts = new List<byte[]>();
            for (int i = 0; i < 210; i++) pkts.Add(encT.Encrypt(pt0));
            // Deliver packet 209 first, then tampered, then packet 10 (within 256-bit window), then replay packet 10!
            if (decT.Decrypt(pkts[209]) == null) throw new InvalidOperationException("CHECK 3A FAIL: Valid pkt 209 failed");
            byte[] bad = (byte[])pkts[200].Clone();
            bad[^1] ^= 0x55;
            if (decT.Decrypt(bad) != null) throw new InvalidOperationException("CHECK 3A FAIL: Tampered M7SE accepted");
            if (decT.Decrypt(pkts[10]) == null) throw new InvalidOperationException("CHECK 3A FAIL: Out-of-order pkt 10 within 256-bit window rejected");
            if (decT.Decrypt(pkts[10]) != null) throw new InvalidOperationException("CHECK 3A FAIL: Replayed pkt 10 accepted");
            if (decT.Decrypt(pkts[0]) != null && decT.Decrypt(pkts[0]) != null) throw new InvalidOperationException("CHECK 3A FAIL: Replayed pkt 0 accepted");
        }

        string cNonceHex = Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
        long kexTs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var (cliEc, cliPubHex) = SignalingCrypto.CreateEphemeralP256KeyPair();
        using var _cliEcDispose = cliEc;
        string kexProof = SignalingCrypto.ComputeKex3AuthProofHex(settings.Current.ConnectPasscode, connId, cNonceHex, cliPubHex, kexTs);
        rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_REQ, Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new
        {
            proto = 3,
            clientId = "selftest-v72",
            clientNonce = cNonceHex,
            clientPub = cliPubHex,
            authProof = kexProof,
            ts = kexTs
        })));
        using var kexCts = new CancellationTokenSource(5000);
        string kexRespStr = await kexTcs.Task.WaitAsync(kexCts.Token);
        using var kexDoc = JsonDocument.Parse(kexRespStr);
        var kr = kexDoc.RootElement;
        if (!kr.GetProperty("ok").GetBoolean() || kr.GetProperty("proto").GetInt32() != 3)
            throw new InvalidOperationException($"CHECK 3A FAIL: KEX resp={kexRespStr}");
        string hNonce = kr.GetProperty("hostNonce").GetString()!;
        string hPub = kr.GetProperty("hostPub").GetString()!;
        string hProof = kr.GetProperty("hostProof").GetString()!;
        byte[]? shared = SignalingCrypto.DeriveP256SharedSecret(cliEc, hPub);
        if (shared == null) throw new InvalidOperationException("CHECK 3A FAIL: Invalid host P-256 key");
        byte[] sessKey = SignalingCrypto.DerivePfsSessionKey(shared, settings.Current.ConnectPasscode, connId, cNonceHex, hNonce, cliPubHex, hPub);
        string expHostProof = SignalingCrypto.ComputeHost3ProofHex(sessKey, cNonceHex, hNonce, cliPubHex, hPub);
        if (!string.Equals(hProof, expHostProof, StringComparison.OrdinalIgnoreCase))
            throw new InvalidOperationException("CHECK 3A FAIL: hostProof mismatch");
        m7Cipher = new SecureEnvelopeCipher(sessKey, connId, isHost: false);
        encOut = true;
        Log("CHECK 3A PASS: Mandatory UltraLink v7.2 ECDH P-256 + HKDF-SHA256 + 256-bit anti-replay OK!");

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
        SendRpc(3, "/api/v1/screen-wall/frame?quality=standard&wan=1");
        using var rpcCts = new CancellationTokenSource(6000);
        var pingRes = await rpcPingTcs.Task.WaitAsync(rpcCts.Token);
        var prevRes = await rpcPrevTcs.Task.WaitAsync(rpcCts.Token);
        var wallRes = await rpcWallTcs.Task.WaitAsync(rpcCts.Token);
        if (pingRes.Status != 200 || prevRes.Status != 200 || prevRes.Body.Length < 1000 || prevRes.Body[0] != 0xFF || prevRes.Body[1] != 0xD8)
            throw new InvalidOperationException($"CHECK 3 FAIL: ping={pingRes.Status}, preview={prevRes.Status} ({prevRes.Body.Length}B)");
        if (wallRes.Status != 200 || wallRes.Body.Length < 1000 || wallRes.Body.Length > 160 * 1024 || wallRes.Body[0] != 0xFF || wallRes.Body[1] != 0xD8)
            throw new InvalidOperationException($"CHECK 3 FAIL: WAN ScreenWall RPC status={wallRes.Status} size={wallRes.Body.Length}B");
        Log($"CHECK 3 PASS: UDP Punch ({clientTransport.RouteTag}, {clientTransport.InitialRttMs}ms) + XOR-FEC + Encrypted M7RC RPC ping, preview ({prevRes.Body.Length}B) & WAN ScreenWall JPEG ({wallRes.Body.Length}B) OK!");

        // Yield ScreenWall DXGI before launching 2K 120Hz NativeStreamHost (verifies real-world ScreenWall -> Stream handoff!)
        selfTestWall.SetYieldDxgiToStream(true);
        await Task.Delay(120);

        // CHECK 4: Real 2K 120Hz (2560x1440 @ 120Hz HEVC 45Mbps) Encrypted Hardware Encode + UDP M7SE/M7VD + M7FC XOR-FEC delivery!
        string helloJson = JsonSerializer.Serialize(new
        {
            auth = settings.Current.ConnectPasscode,
            acctAuth = "",
            clientName = "SelfTestV72-2K120",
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

        byte[] wakeMousePkt = new byte[12 + 5];
        BinaryPrimitives.WriteUInt32BigEndian(wakeMousePkt.AsSpan(0, 4), UltraLinkProtocol.MAGIC_INPUT);
        BinaryPrimitives.WriteUInt32BigEndian(wakeMousePkt.AsSpan(4, 4), connId);
        wakeMousePkt[12] = 2; // IN_REL_MOUSE (dx=0, dy=0)
        uint wakeSeq = 1;
        void SendZeroDeltaMouseWake()
        {
            BinaryPrimitives.WriteUInt32BigEndian(wakeMousePkt.AsSpan(8, 4), wakeSeq++);
            SendProtected(wakeMousePkt);
        }

        SendZeroDeltaMouseWake();
        using (var firstCts = new CancellationTokenSource(4000))
        {
            await firstVideoPktTcs.Task.WaitAsync(firstCts.Token);
        }
        Interlocked.Exchange(ref completedFrames, 0);
        Interlocked.Exchange(ref udpVideoPkts, 0);
        Interlocked.Exchange(ref udpFecPkts, 0);
        var swStream = Stopwatch.StartNew();
        for (int tick = 0; tick < 15; tick++)
        {
            if (tick == 4 || tick == 10)
                rel.SendMessage(UltraLinkProtocol.MSG_REQ_IDR, Array.Empty<byte>());
            SendZeroDeltaMouseWake();
            await Task.Delay(100);
        }
        swStream.Stop();
        rel.SendMessage(UltraLinkProtocol.MSG_CLOSE, Array.Empty<byte>());
        await Task.Delay(120);
        rxCts.Cancel();
        try { await rxTask.WaitAsync(TimeSpan.FromMilliseconds(500)); } catch { }
        try { await pumpTask.WaitAsync(TimeSpan.FromMilliseconds(500)); } catch { }
        m7Cipher?.Dispose();

        int frames = Volatile.Read(ref completedFrames);
        int vPkts = Volatile.Read(ref udpVideoPkts);
        int fPkts = Volatile.Read(ref udpFecPkts);
        double measuredFps = frames / swStream.Elapsed.TotalSeconds;
        if (frames < 60 || vPkts < 100 || fPkts < 10)
            throw new InvalidOperationException($"CHECK 4 FAIL: Low 2K120Hz UDP output (frames={frames}, fps={measuredFps:F1}, M7VD={vPkts}, M7FC={fPkts})");
        Log($"CHECK 4 PASS: Real 2K 120Hz Encrypted HEVC UDP stream verified! ({wDoc.RootElement.GetProperty("encoder").GetString()} · {frames} frames in {swStream.Elapsed.TotalSeconds:F2}s = {measuredFps:F1} FPS · M7VD={vPkts} pkts · XOR-FEC M7FC={fPkts} pkts)");

        // CHECK 5: ScreenWallCaptureService true 60Hz throughput check (DXGI + D3D11 GPU downscale)
        using (var wall = new ScreenWallCaptureService())
        using (var reg = wall.RegisterViewer("standard", 60))
        {
            var (firstSeq, _, _, _) = await wall.WaitForFrameAsync("standard", 0, 2000, CancellationToken.None);
            long wallSeq = firstSeq;
            int wallFrames = 0;
            var swWall = Stopwatch.StartNew();
            var wallEnd = DateTime.UtcNow.AddMilliseconds(1200);
            while (DateTime.UtcNow < wallEnd)
            {
                var (seq, jpg, _, _) = await wall.WaitForFrameAsync("standard", wallSeq, 250, CancellationToken.None);
                if (seq > wallSeq && jpg.Length > 256)
                {
                    wallFrames++;
                    wallSeq = seq;
                }
            }
            swWall.Stop();
            double wallFps = wallFrames / swWall.Elapsed.TotalSeconds;
            string backend = wall.CaptureBackendLabel;
            string dxgiErr = string.IsNullOrEmpty(wall.LastDxgiError) ? "" : $" | dxgiErr={wall.LastDxgiError}";
            if (wallFps < 50.0)
                throw new InvalidOperationException($"CHECK 5 FAIL: ScreenWall 60Hz capture too slow ({wallFrames} frames in {swWall.Elapsed.TotalSeconds:F2}s = {wallFps:F1} FPS, backend={backend}{dxgiErr})");
            Log($"CHECK 5 PASS: ScreenWall 60Hz capture verified! ({wallFrames} frames in {swWall.Elapsed.TotalSeconds:F2}s = {wallFps:F1} FPS · backend={backend}{dxgiErr})");
        }

        // CHECK 6: Real D3D11 DXVA Hardware Decode + D3D11 VideoProcessor (NV12->BGRA) + D3D9Ex Shared Surface verification!
        string negCodec = wDoc.RootElement.TryGetProperty("codec", out var cEl6) ? (cEl6.GetString() ?? "hevc") : "hevc";
        List<(byte[] AnnexB, bool IsKey)> testFrames;
        lock (capturedSamples) { testFrames = capturedSamples.ToList(); }
        if (testFrames.Count == 0)
            throw new InvalidOperationException("CHECK 6 FAIL: No assembled keyframes captured from CHECK 4");
        if (!D3D11HardwareVideoRenderer.TryCreate(negCodec, 2560, 1440, out var d3dRenderer, out string d3dInitMsg) || d3dRenderer == null)
            throw new InvalidOperationException($"CHECK 6 FAIL: D3D11HardwareVideoRenderer init failed ({d3dInitMsg})");
        using (d3dRenderer)
        {
            int decCount = 0;
            int decW = 0, decH = 0;
            IntPtr lastSurf = IntPtr.Zero;
            foreach (var f in testFrames)
            {
                if (d3dRenderer.DecodeAndRenderFrame(f.AnnexB, out int rw, out int rh, out IntPtr surf, out _))
                {
                    decCount++;
                    decW = rw;
                    decH = rh;
                    if (surf != IntPtr.Zero) lastSurf = surf;
                }
            }
            if (decCount < 1 || decW < 640 || decH < 480)
                throw new InvalidOperationException($"CHECK 6 FAIL: D3D11 decoder produced {decCount} frames ({decW}x{decH}) from {testFrames.Count} {negCodec} frames");
            byte[]? verifyBgra = null;
            if (!d3dRenderer.TryCopyLatestBgraToBuffer(ref verifyBgra, out int vw, out int vh) || verifyBgra == null || verifyBgra.Length < vw * vh * 4)
                throw new InvalidOperationException("CHECK 6 FAIL: D3D11 VideoProcessor output readback failed");
            int nonZero = 0;
            for (int p = 0; p < verifyBgra.Length; p += 1024)
            {
                if (verifyBgra[p] != 0 || verifyBgra[p + 1] != 0 || verifyBgra[p + 2] != 0) nonZero++;
            }
            if (nonZero == 0)
                throw new InvalidOperationException("CHECK 6 FAIL: D3D11 decoded frame pixels are all zero (black)");
            Log($"CHECK 6 PASS: D3D11 Viewer hardware pipeline verified! ({d3dRenderer.BackendSummary} · GPU={d3dRenderer.AdapterName} · {decCount}/{testFrames.Count} {negCodec.ToUpperInvariant()} frames @ {decW}x{decH} · D3D9Surf=0x{lastSurf.ToInt64():X} · nonZeroSamples={nonZero})");
        }

        // CHECK 7A: UltraLink v8.0 GF(2^8) Reed-Solomon FEC multi-loss burst recovery (3 simultaneous erasures including short tail packet)
        {
            const int rsMaxPkt = 1160;
            byte[] rsFrame = new byte[7 * rsMaxPkt + 379];
            Random.Shared.NextBytes(rsFrame);
            var origPkts = new byte[8][];
            for (int i = 0; i < 8; i++)
            {
                int off = i * rsMaxPkt;
                int len = Math.Min(rsMaxPkt, rsFrame.Length - off);
                origPkts[i] = new byte[len];
                Buffer.BlockCopy(rsFrame, off, origPkts[i], 0, len);
            }
            var rsParities = new Dictionary<int, byte[]>();
            for (int p = 0; p < 3; p++)
            {
                byte[] pBuf = new byte[2 + rsMaxPkt];
                int pLen = ReedSolomonFecCodec.BuildParitySpan(rsFrame, 0, 8, p, rsMaxPkt, pBuf);
                rsParities[p] = pBuf[..pLen];
            }
            var damaged = new byte[]?[] { origPkts[0], null, origPkts[2], origPkts[3], null, origPkts[5], origPkts[6], null };
            var recovered = ReedSolomonFecCodec.RecoverMissing(damaged, rsParities);
            if (recovered == null || recovered.Count != 3
                || !recovered[1].SequenceEqual(origPkts[1])
                || !recovered[4].SequenceEqual(origPkts[4])
                || !recovered[7].SequenceEqual(origPkts[7]))
            {
                throw new InvalidOperationException("CHECK 7A FAIL: Reed-Solomon 3-packet simultaneous burst recovery mismatch");
            }
            Log("CHECK 7A PASS: GF(2^8) Reed-Solomon FEC 3-packet simultaneous burst recovery bit-exact OK!");
        }

        // CHECK 7B: UltraLink v8.0 GpuColorPipeline HLSL compile + 4K HDR10 P010 + Universal Dual-Plane 4:4:4 + ACES SDR tone-map
        {
            D3D11.D3D11CreateDevice(null, DriverType.Hardware, DeviceCreationFlags.VideoSupport | DeviceCreationFlags.BgraSupport,
                new[] { FeatureLevel.Level_11_1, FeatureLevel.Level_11_0 }, out ID3D11Device? gpuDev, out ID3D11DeviceContext? gpuCtx);
            if (gpuDev == null || gpuCtx == null)
                throw new InvalidOperationException("CHECK 7B FAIL: Failed to create D3D11 hardware device");
            using (gpuDev)
            using (gpuCtx)
            using (var gpuPipe = new GpuColorPipeline(gpuDev))
            using (var srcHdr = gpuDev.CreateTexture2D(new Texture2DDescription
            {
                Width = 3840, Height = 2160, MipLevels = 1, ArraySize = 1,
                Format = Format.R16G16B16A16_Float, SampleDescription = new SampleDescription(1, 0),
                Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource | BindFlags.RenderTarget
            }))
            using (var srcSrv = gpuDev.CreateShaderResourceView(srcHdr))
            using (var mainP010 = gpuDev.CreateTexture2D(new Texture2DDescription
            {
                Width = 3840, Height = 2160, MipLevels = 1, ArraySize = 1,
                Format = Format.P010, SampleDescription = new SampleDescription(1, 0),
                Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource
            }))
            using (var auxP010 = gpuDev.CreateTexture2D(new Texture2DDescription
            {
                Width = 3840, Height = 2160, MipLevels = 1, ArraySize = 1,
                Format = Format.P010, SampleDescription = new SampleDescription(1, 0),
                Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource
            }))
            using (var mainYRtv = gpuDev.CreateRenderTargetView(mainP010, new RenderTargetViewDescription { Format = Format.R16_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D }))
            using (var mainUvRtv = gpuDev.CreateRenderTargetView(mainP010, new RenderTargetViewDescription { Format = Format.R16G16_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D }))
            using (var auxYRtv = gpuDev.CreateRenderTargetView(auxP010, new RenderTargetViewDescription { Format = Format.R16_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D }))
            using (var auxUvRtv = gpuDev.CreateRenderTargetView(auxP010, new RenderTargetViewDescription { Format = Format.R16G16_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D }))
            using (var mainYSrv = gpuDev.CreateShaderResourceView(mainP010, new ShaderResourceViewDescription { Format = Format.R16_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } }))
            using (var mainUvSrv = gpuDev.CreateShaderResourceView(mainP010, new ShaderResourceViewDescription { Format = Format.R16G16_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } }))
            using (var auxYSrv = gpuDev.CreateShaderResourceView(auxP010, new ShaderResourceViewDescription { Format = Format.R16_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } }))
            using (var auxUvSrv = gpuDev.CreateShaderResourceView(auxP010, new ShaderResourceViewDescription { Format = Format.R16G16_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } }))
            using (var outHdr = gpuDev.CreateTexture2D(new Texture2DDescription
            {
                Width = 3840, Height = 2160, MipLevels = 1, ArraySize = 1,
                Format = Format.R10G10B10A2_UNorm, SampleDescription = new SampleDescription(1, 0),
                Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget
            }))
            using (var outRtv = gpuDev.CreateRenderTargetView(outHdr))
            {
                gpuPipe.EncodeConvert(gpuCtx, srcSrv, srcMode: 1, dstHdrP010: true, chroma444: true, 3840, 2160, mainYRtv, mainUvRtv, auxYRtv, auxUvRtv);
                gpuPipe.Present(gpuCtx, mainYSrv, mainUvSrv, auxYSrv, auxUvSrv, outRtv, 3840, 2160, 3840, 2160, 3840, 2160, srcHdrP010: true, dstHdrPq: true, chroma444: true);
                gpuPipe.Present(gpuCtx, mainYSrv, mainUvSrv, auxYSrv, auxUvSrv, outRtv, 3840, 2160, 3840, 2160, 3840, 2160, srcHdrP010: true, dstHdrPq: false, chroma444: true);
                gpuCtx.Flush();
            }
            Log("CHECK 7B PASS: GpuColorPipeline HLSL shaders compiled & executed 4K scRGB FP16 -> Dual-Plane P010 4:4:4 -> HDR10 PQ + ACES SDR OK!");
        }

        // CHECK 7C: Live UltraLink v8.0 4K 120Hz HDR10 + True Color 4:4:4 + RS-FEC M7RF + Decoupled MSG_RECONFIG + P010 Dual-Plane Decode
        {
            using var v8Transport = await wan.PunchToRemoteDeviceAsync(
                settings.Current.DeviceId, "127.0.0.1", null, targetUdpPort: testUdpPort, authSecret: settings.Current.ConnectPasscode);
            uint v8ConnId = (uint)Random.Shared.Next(100000, int.MaxValue);
            var v8KexTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
            var v8WelcomeTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
            var v8ReconfigAckTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
            SecureEnvelopeCipher? v8Cipher = null;
            bool v8Enc = false;

            void SendV8(ReadOnlySpan<byte> inner)
            {
                if (v8Enc && v8Cipher != null) v8Transport.Send(v8Cipher.Encrypt(inner));
                else v8Transport.Send(inner);
            }

            var v8Rel = new ReliableUdpChannel(v8ConnId, raw => SendV8(raw), (msgType, data) =>
            {
                if (msgType == UltraLinkProtocol.MSG_KEY_EXCHANGE_RESP) v8KexTcs.TrySetResult(Encoding.UTF8.GetString(data));
                else if (msgType == UltraLinkProtocol.MSG_WELCOME) v8WelcomeTcs.TrySetResult(Encoding.UTF8.GetString(data));
                else if (msgType == UltraLinkProtocol.MSG_RECONFIG_ACK) v8ReconfigAckTcs.TrySetResult(Encoding.UTF8.GetString(data));
            });

            using var v8RxCts = new CancellationTokenSource();
            int v8MainPkts = 0, v8AuxPkts = 0, v8RsFecPkts = 0;
            var v8MainKeyTcs = new TaskCompletionSource<(byte[] Data, byte Flags)>(TaskCreationOptions.RunContinuationsAsynchronously);
            var v8AuxKeyTcs = new TaskCompletionSource<byte[]>(TaskCreationOptions.RunContinuationsAsynchronously);
            var v8Pending = new Dictionary<ulong, (byte Flags, int Total, int Got, byte[]?[] Chunks)>();

            var v8RxTask = Task.Run(async () =>
            {
                byte[] buf = new byte[65536];
                EndPoint any = new IPEndPoint(IPAddress.Any, 0);
                while (!v8RxCts.IsCancellationRequested)
                {
                    try
                    {
                        var r = await v8Transport.Socket.ReceiveFromAsync(buf, SocketFlags.None, any, v8RxCts.Token);
                        int len = r.ReceivedBytes;
                        if (len < 8) continue;
                        byte[] pktBuf = buf;
                        uint outerM = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(0, 4));
                        if (outerM == UltraLinkProtocol.MAGIC_SECURE && v8Cipher != null)
                        {
                            byte[]? plain = v8Cipher.Decrypt(buf.AsSpan(0, len));
                            if (plain == null || plain.Length < 8) continue;
                            pktBuf = plain;
                            len = plain.Length;
                        }
                        else if (v8Enc) continue;

                        uint m = BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(0, 4));
                        if (m == UltraLinkProtocol.MAGIC_REL_CTRL) v8Rel.HandleIncomingCtrl(pktBuf.AsSpan(0, len));
                        else if (m == UltraLinkProtocol.MAGIC_REL_ACK) v8Rel.HandleIncomingAck(pktBuf.AsSpan(0, len));
                        else if (m == UltraLinkProtocol.MAGIC_RS_FEC) Interlocked.Increment(ref v8RsFecPkts);
                        else if (m == UltraLinkProtocol.MAGIC_VIDEO && len >= 29)
                        {
                            uint fid = BinaryPrimitives.ReadUInt32BigEndian(pktBuf.AsSpan(8, 4));
                            byte fl = pktBuf[20];
                            bool isAux = (fl & UltraLinkProtocol.VIDEO_FLAG_CHROMA_AUX) != 0;
                            if (isAux) Interlocked.Increment(ref v8AuxPkts);
                            else Interlocked.Increment(ref v8MainPkts);

                            ushort pi = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(21, 2));
                            ushort pt = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(23, 2));
                            ushort pl = BinaryPrimitives.ReadUInt16BigEndian(pktBuf.AsSpan(27, 2));
                            if (pt == 0 || pt > UltraLinkProtocol.MaxVideoPacketsPerFrame || pi >= pt || 29 + pl > len) continue;
                            ulong key = ((ulong)fid << 1) | (isAux ? 1UL : 0UL);
                            if (!v8Pending.TryGetValue(key, out var ent))
                            {
                                if (v8Pending.Count > 24) v8Pending.Clear();
                                ent = (fl, pt, 0, new byte[pt][]);
                            }
                            if (ent.Chunks[pi] == null)
                            {
                                byte[] sl = new byte[pl];
                                Buffer.BlockCopy(pktBuf, 29, sl, 0, pl);
                                ent.Chunks[pi] = sl;
                                ent.Got++;
                                if (ent.Got == ent.Total)
                                {
                                    v8Pending.Remove(key);
                                    int sum = 0;
                                    for (int ci = 0; ci < ent.Total; ci++) sum += ent.Chunks[ci]!.Length;
                                    byte[] au = new byte[sum];
                                    int pos = 0;
                                    for (int ci = 0; ci < ent.Total; ci++)
                                    {
                                        Buffer.BlockCopy(ent.Chunks[ci]!, 0, au, pos, ent.Chunks[ci]!.Length);
                                        pos += ent.Chunks[ci]!.Length;
                                    }
                                    bool isKey = (ent.Flags & UltraLinkProtocol.VIDEO_FLAG_KEYFRAME) != 0;
                                    if (isKey && !isAux) v8MainKeyTcs.TrySetResult((au, ent.Flags));
                                    else if (isKey && isAux) v8AuxKeyTcs.TrySetResult(au);
                                }
                                else v8Pending[key] = ent;
                            }
                        }
                    }
                    catch { break; }
                }
            });

            var v8Pump = Task.Run(async () =>
            {
                while (!v8RxCts.IsCancellationRequested) { await Task.Delay(15); v8Rel.PumpRetransmits(); }
            });

            string cNonce = Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
            long ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var (ec, pubHex) = SignalingCrypto.CreateEphemeralP256KeyPair();
            using var _ecDisp = ec;
            string proof = SignalingCrypto.ComputeKex3AuthProofHex(settings.Current.ConnectPasscode, v8ConnId, cNonce, pubHex, ts);
            v8Rel.SendMessage(UltraLinkProtocol.MSG_KEY_EXCHANGE_REQ, Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new
            {
                proto = 3, clientId = "selftest-v80", clientNonce = cNonce, clientPub = pubHex, authProof = proof, ts
            })));
            using var kCts = new CancellationTokenSource(5000);
            using var kDoc = JsonDocument.Parse(await v8KexTcs.Task.WaitAsync(kCts.Token));
            byte[] sharedV8 = SignalingCrypto.DeriveP256SharedSecret(ec, kDoc.RootElement.GetProperty("hostPub").GetString()!)!;
            byte[] skV8 = SignalingCrypto.DerivePfsSessionKey(sharedV8, settings.Current.ConnectPasscode, v8ConnId,
                cNonce, kDoc.RootElement.GetProperty("hostNonce").GetString()!, pubHex, kDoc.RootElement.GetProperty("hostPub").GetString()!);
            v8Cipher = new SecureEnvelopeCipher(skV8, v8ConnId, isHost: false);
            v8Enc = true;

            v8Rel.SendMessage(UltraLinkProtocol.MSG_HELLO, Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new
            {
                auth = settings.Current.ConnectPasscode,
                acctAuth = "",
                clientName = "SelfTestV80-4K120-HDR-444",
                width = 3840,
                height = 2160,
                fps = 120,
                bitrateKbps = 100000,
                codec = "hevc",
                hdr = true,
                chroma444 = true,
                support444 = true,
                supportRsFec = true,
                isWan = true,
                audio = false
            })));
            using var w8Cts = new CancellationTokenSource(6000);
            string w8Str = await v8WelcomeTcs.Task.WaitAsync(w8Cts.Token);
            using var w8Doc = JsonDocument.Parse(w8Str);
            bool w8Hdr = w8Doc.RootElement.TryGetProperty("hdr", out var h8El) && h8El.GetBoolean();
            bool w8444 = w8Doc.RootElement.TryGetProperty("chroma444", out var c8El) && c8El.GetBoolean();
            bool w8Rs = w8Doc.RootElement.TryGetProperty("supportsRsFec", out var r8El) && r8El.GetBoolean();
            if (!w8Doc.RootElement.GetProperty("ok").GetBoolean()
                || w8Doc.RootElement.GetProperty("width").GetInt32() != 3840
                || w8Doc.RootElement.GetProperty("height").GetInt32() != 2160
                || !w8Hdr || !w8444 || !w8Rs)
            {
                throw new InvalidOperationException($"CHECK 7C FAIL: Unexpected v8 WELCOME: {w8Str}");
            }

            // Wake frames & await both Main 4K HDR10 P010 keyframe and Aux 4:4:4 keyframe
            byte[] wakeV8 = new byte[17];
            BinaryPrimitives.WriteUInt32BigEndian(wakeV8.AsSpan(0, 4), UltraLinkProtocol.MAGIC_INPUT);
            BinaryPrimitives.WriteUInt32BigEndian(wakeV8.AsSpan(4, 4), v8ConnId);
            wakeV8[12] = 2;
            for (uint s = 1; s <= 4; s++)
            {
                BinaryPrimitives.WriteUInt32BigEndian(wakeV8.AsSpan(8, 4), s);
                SendV8(wakeV8);
                await Task.Delay(50);
            }
            using var kfCts = new CancellationTokenSource(6000);
            var mainKey = await v8MainKeyTcs.Task.WaitAsync(kfCts.Token);
            var auxKey = await v8AuxKeyTcs.Task.WaitAsync(kfCts.Token);
            if ((mainKey.Flags & UltraLinkProtocol.VIDEO_FLAG_HDR10) == 0 || (mainKey.Flags & UltraLinkProtocol.VIDEO_FLAG_CHROMA_444) == 0)
                throw new InvalidOperationException($"CHECK 7C FAIL: Main keyframe missing v8 flags (0x{mainKey.Flags:X2})");
            if (Volatile.Read(ref v8RsFecPkts) < 1)
                throw new InvalidOperationException("CHECK 7C FAIL: No RS-FEC M7RF packets received");

            // Hardware decode both 4K HDR10 P010 Main + Aux 4:4:4 keyframes!
            string v8Codec = w8Doc.RootElement.TryGetProperty("codec", out var v8c) ? (v8c.GetString() ?? "hevc") : "hevc";
            if (!D3D11HardwareVideoRenderer.TryCreate(v8Codec, 3840, 2160, out var v8Dec, out string v8DecErr, hdr10: true, chroma444: true) || v8Dec == null)
                throw new InvalidOperationException($"CHECK 7C FAIL: v8 D3D11 P010+444 decoder init failed ({v8DecErr})");
            using (v8Dec)
            {
                v8Dec.DecodeAuxChromaFrame(auxKey);
                if (!v8Dec.DecodeAndRenderFrame(mainKey.Data, out int dw, out int dh, out _, out _) || dw != 3840 || dh != 2160)
                    throw new InvalidOperationException($"CHECK 7C FAIL: v8 4K HDR10+444 decode failed (got {dw}x{dh})");
            }

            // Live decoupled MSG_RECONFIG (3840x2160 -> 1920x1080 @ 60Hz, HDR off, 4:4:4 off) + verify MSG_RECONFIG_ACK!
            v8Rel.SendMessage(UltraLinkProtocol.MSG_RECONFIG, Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new
            {
                width = 1920, height = 1080, fps = 60, bitrateKbps = 25000, codec = "hevc", hdr = false, chroma444 = false, support444 = true
            })));
            using var rcCts = new CancellationTokenSource(5000);
            string rcAckStr = await v8ReconfigAckTcs.Task.WaitAsync(rcCts.Token);
            using var rcDoc = JsonDocument.Parse(rcAckStr);
            if (rcDoc.RootElement.GetProperty("width").GetInt32() != 1920
                || rcDoc.RootElement.GetProperty("height").GetInt32() != 1080
                || rcDoc.RootElement.GetProperty("fps").GetInt32() != 60
                || rcDoc.RootElement.GetProperty("monitorWidth").GetInt32() != w8Doc.RootElement.GetProperty("monitorWidth").GetInt32())
            {
                throw new InvalidOperationException($"CHECK 7C FAIL: Unexpected MSG_RECONFIG_ACK: {rcAckStr}");
            }

            v8Rel.SendMessage(UltraLinkProtocol.MSG_CLOSE, Array.Empty<byte>());
            await Task.Delay(120);
            v8RxCts.Cancel();
            try { await v8RxTask.WaitAsync(TimeSpan.FromMilliseconds(500)); } catch { }
            try { await v8Pump.WaitAsync(TimeSpan.FromMilliseconds(500)); } catch { }
            v8Cipher?.Dispose();

            Log($"CHECK 7C PASS: UltraLink v8.0 4K 120Hz HDR10 P010 + True Color 4:4:4 (Dual-Lane Staggered Aux) + RS-FEC M7RF ({v8RsFecPkts} pkts) + Dual-Plane HW Decode (3840x2160) + Live Decoupled MSG_RECONFIG (3840x2160->1920x1080 ACK OK)!");
        }

        // CHECK 7D: Phone / Tablet / Ultrawide Aspect-Matched 4K Virtual Display Calculation Verification
        {
            var r209 = VirtualDisplayManager.ComputeAspectMatchedResolution(2400.0 / 1080.0, 3840, 2160);
            var r195 = VirtualDisplayManager.ComputeAspectMatchedResolution(2556.0 / 1179.0, 3840, 2160);
            var r43 = VirtualDisplayManager.ComputeAspectMatchedResolution(2732.0 / 2048.0, 3840, 2160);
            var r169 = VirtualDisplayManager.ComputeAspectMatchedResolution(1920.0 / 1080.0, 3840, 2160);
            if (r209 != (3840, 1728) || r195 != (3840, 1768) || r43 != (2880, 2160) || r169 != (3840, 2160))
                throw new InvalidOperationException($"CHECK 7D FAIL: Aspect-4K mismatch (20:9={r209}, 19.5:9={r195}, 4:3={r43}, 16:9={r169})");
            Log($"CHECK 7D PASS: Aspect-Matched 4K Virtual Display math verified! (20:9={r209.W}x{r209.H}, 19.5:9={r195.W}x{r195.H}, 4:3={r43.W}x{r43.H}, 16:9={r169.W}x{r169.H})");
        }

        // CHECK 7E: True Color 4:4:4 Pixel-Exact Color Accuracy (Windows PresentPS + Android Zero-Copy Dual-SurfaceTexture OES!)
        {
            D3D11.D3D11CreateDevice(null, DriverType.Hardware, DeviceCreationFlags.BgraSupport | DeviceCreationFlags.VideoSupport,
                new[] { FeatureLevel.Level_11_1, FeatureLevel.Level_11_0 }, out var cDev, out _, out var cCtx).CheckError();
            using (cDev!) using (cCtx!) using (var cPipe = new GpuColorPipeline(cDev!))
            {
                const int cw = 256, ch = 256;
                var palette = new (string Name, byte R, byte G, byte B, int Bx, int By)[]
                {
                    ("White",  255, 255, 255, 16, 16),
                    ("Red",    234,  67,  53, 80, 16),
                    ("Green",   52, 168,  83, 16, 80),
                    ("Blue",    66, 133, 244, 80, 80)
                };
                byte[] srcBgra = new byte[cw * ch * 4];
                for (int y = 0; y < ch; y++)
                {
                    for (int x = 0; x < cw; x++)
                    {
                        var p = (x < cw / 2 && y < ch / 2) ? palette[0]
                              : (x >= cw / 2 && y < ch / 2) ? palette[1]
                              : (x < cw / 2 && y >= ch / 2) ? palette[2] : palette[3];
                        int o = (y * cw + x) * 4;
                        srcBgra[o] = p.B; srcBgra[o + 1] = p.G; srcBgra[o + 2] = p.R; srcBgra[o + 3] = 255;
                    }
                }
                // Paint 1px sharp Pure Red (255,0,0) next to Pure White (255,255,255) & Pure Black (0,0,0) at block (4,4) & (4,8)
                // to verify Android Dual-OES unclamped Y edge recovery!
                void SetPx(int px, int py, byte r, byte g, byte b)
                {
                    int o = (py * cw + px) * 4;
                    srcBgra[o] = b; srcBgra[o + 1] = g; srcBgra[o + 2] = r; srcBgra[o + 3] = 255;
                }
                SetPx(8, 8, 255, 0, 0); SetPx(9, 8, 255, 255, 255); SetPx(8, 9, 0, 0, 0); SetPx(9, 9, 0, 0, 255);

                using var sTex = cDev!.CreateTexture2D(new Texture2DDescription { Width = cw, Height = ch, MipLevels = 1, ArraySize = 1, Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource });
                cCtx!.UpdateSubresource(srcBgra, sTex, 0, cw * 4);
                using var sSrv = cDev.CreateShaderResourceView(sTex);
                using var mTex = cDev.CreateTexture2D(new Texture2DDescription { Width = cw, Height = ch, MipLevels = 1, ArraySize = 1, Format = Format.NV12, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource });
                using var aTex = cDev.CreateTexture2D(new Texture2DDescription { Width = cw, Height = ch, MipLevels = 1, ArraySize = 1, Format = Format.NV12, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource });
                using var mYRtv = cDev.CreateRenderTargetView(mTex, new RenderTargetViewDescription { Format = Format.R8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });
                using var mUvRtv = cDev.CreateRenderTargetView(mTex, new RenderTargetViewDescription { Format = Format.R8G8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });
                using var aYRtv = cDev.CreateRenderTargetView(aTex, new RenderTargetViewDescription { Format = Format.R8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });
                using var aUvRtv = cDev.CreateRenderTargetView(aTex, new RenderTargetViewDescription { Format = Format.R8G8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });

                cPipe.EncodeConvert(cCtx, sSrv, 0, false, true, cw, ch, mYRtv, mUvRtv, aYRtv, aUvRtv);

                using var mYSrv = cDev.CreateShaderResourceView(mTex, new ShaderResourceViewDescription { Format = Format.R8_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } });
                using var mUvSrv = cDev.CreateShaderResourceView(mTex, new ShaderResourceViewDescription { Format = Format.R8G8_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } });
                using var aYSrv = cDev.CreateShaderResourceView(aTex, new ShaderResourceViewDescription { Format = Format.R8_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } });
                using var aUvSrv = cDev.CreateShaderResourceView(aTex, new ShaderResourceViewDescription { Format = Format.R8G8_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } });
                using var outTex = cDev.CreateTexture2D(new Texture2DDescription { Width = cw, Height = ch, MipLevels = 1, ArraySize = 1, Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget });
                using var outRtv = cDev.CreateRenderTargetView(outTex);
                cPipe.Present(cCtx, mYSrv, mUvSrv, aYSrv, aUvSrv, outRtv, cw, ch, cw, ch, cw, ch, false, false, true, "fill");

                using var stgOut = cDev.CreateTexture2D(new Texture2DDescription { Width = cw, Height = ch, MipLevels = 1, ArraySize = 1, Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Staging, CPUAccessFlags = CpuAccessFlags.Read });
                cCtx.CopyResource(stgOut, outTex);
                var map = cCtx.Map(stgOut, 0, MapMode.Read);
                int maxErr = 0;
                try
                {
                    foreach (var p in palette)
                    {
                        for (int dy = 0; dy < 2; dy++) for (int dx = 0; dx < 2; dx++)
                        {
                            int off = (p.By * 2 + dy) * (int)map.RowPitch + (p.Bx * 2 + dx) * 4;
                            int eb = Math.Abs(Marshal.ReadByte(map.DataPointer, off) - p.B);
                            int eg = Math.Abs(Marshal.ReadByte(map.DataPointer, off + 1) - p.G);
                            int er = Math.Abs(Marshal.ReadByte(map.DataPointer, off + 2) - p.R);
                            int err = Math.Max(er, Math.Max(eg, eb));
                            if (err > maxErr) maxErr = err;
                            if (err > 8)
                                throw new InvalidOperationException($"CHECK 7E FAIL: Win PresentPS {p.Name} sub({dx},{dy}) RGB drift={err}");
                        }
                    }
                }
                finally { cCtx.Unmap(stgOut, 0); }

                // Also read raw GPU-generated NV12 Main + Aux surfaces and simulate Android Dual-SurfaceTexture (8-bit RGB8 OES)!
                (byte[] Y, byte[] U, byte[] V) ReadNv12(ID3D11Texture2D t)
                {
                    using var stg = cDev.CreateTexture2D(new Texture2DDescription { Width = cw, Height = ch, MipLevels = 1, ArraySize = 1, Format = Format.NV12, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Staging, CPUAccessFlags = CpuAccessFlags.Read });
                    cCtx.CopyResource(stg, t);
                    var mm = cCtx.Map(stg, 0, MapMode.Read);
                    try
                    {
                        int pitch = (int)mm.RowPitch;
                        int hw = cw / 2, hh = ch / 2;
                        byte[] yp = new byte[cw * ch];
                        byte[] up = new byte[hw * hh];
                        byte[] vp = new byte[hw * hh];
                        for (int y = 0; y < ch; y++) Marshal.Copy(IntPtr.Add(mm.DataPointer, y * pitch), yp, y * cw, cw);
                        byte[] uvRow = new byte[hw * 2];
                        for (int by = 0; by < hh; by++)
                        {
                            Marshal.Copy(IntPtr.Add(mm.DataPointer, ch * pitch + by * pitch), uvRow, 0, hw * 2);
                            for (int bx = 0; bx < hw; bx++) { up[by * hw + bx] = uvRow[bx * 2]; vp[by * hw + bx] = uvRow[bx * 2 + 1]; }
                        }
                        return (yp, up, vp);
                    }
                    finally { cCtx.Unmap(stg, 0); }
                }

                var mP = ReadNv12(mTex);
                var aP = ReadNv12(aTex);
                (float R, float G, float B) SimOes((byte[] Y, byte[] U, byte[] V) p, int x, int y)
                {
                    int hw = cw / 2;
                    float yv = (p.Y[y * cw + x] - 16f) / 219f;
                    float cb = (p.U[(y / 2) * hw + (x / 2)] - 128f) / 224f;
                    float cr = (p.V[(y / 2) * hw + (x / 2)] - 128f) / 224f;
                    float r = Math.Clamp((float)Math.Round((yv + 1.5748f * cr) * 255f), 0f, 255f) / 255f;
                    float g = Math.Clamp((float)Math.Round((yv - 0.187324f * cb - 0.468124f * cr) * 255f), 0f, 255f) / 255f;
                    float b = Math.Clamp((float)Math.Round((yv + 1.8556f * cb) * 255f), 0f, 255f) / 255f;
                    return (r, g, b);
                }

                int maxOesErr = 0;
                void VerifyOesPixel(string label, int px, int py, byte expR, byte expG, byte expB)
                {
                    int bx = px >> 1, by = py >> 1, hw = cw / 2, hh = ch / 2;
                    int rx = px & 1, ry = py & 1;
                    var mRgb = SimOes(mP, px, py);
                    float outR, outG, outB;
                    if (rx == 0 && ry == 0)
                    {
                        outR = mRgb.R; outG = mRgb.G; outB = mRgb.B;
                    }
                    else
                    {
                        float y = 0.2126f * mRgb.R + 0.7152f * mRgb.G + 0.0722f * mRgb.B;
                        if (mRgb.R <= 0.008f || mRgb.R >= 0.992f || mRgb.G <= 0.008f || mRgb.G >= 0.992f || mRgb.B <= 0.008f || mRgb.B >= 0.992f)
                        {
                            var rgb00 = SimOes(mP, bx * 2, by * 2);
                            float y00 = 0.2126f * rgb00.R + 0.7152f * rgb00.G + 0.0722f * rgb00.B;
                            float cb00 = (rgb00.B - y00) / 1.8556f;
                            float cr00 = (rgb00.R - y00) / 1.5748f;
                            float oR = 1.5748f * cr00, oG = -0.187324f * cb00 - 0.468124f * cr00, oB = 1.8556f * cb00;
                            float sy = 0f, sw = 0f;
                            if (mRgb.R > 0.008f && mRgb.R < 0.992f) { sy += 0.2126f * (mRgb.R - oR); sw += 0.2126f; }
                            if (mRgb.G > 0.008f && mRgb.G < 0.992f) { sy += 0.7152f * (mRgb.G - oG); sw += 0.7152f; }
                            if (mRgb.B > 0.008f && mRgb.B < 0.992f) { sy += 0.0722f * (mRgb.B - oB); sw += 0.0722f; }
                            if (sw > 0.01f) y = Math.Clamp(sy / sw, 0f, 1f);
                        }
                        float DecodeAuxY((float R, float G, float B) rgb) => Math.Clamp(((0.2126f * rgb.R + 0.7152f * rgb.G + 0.0722f * rgb.B) - 0.5f) / 0.44f, -0.5f, 0.5f);
                        float cb, cr;
                        if (rx == 1 && ry == 0)
                        {
                            cb = DecodeAuxY(SimOes(aP, bx, by));
                            cr = DecodeAuxY(SimOes(aP, bx + hw, by + hh));
                        }
                        else if (rx == 0 && ry == 1)
                        {
                            cb = DecodeAuxY(SimOes(aP, bx + hw, by));
                            var cRgb = SimOes(aP, bx * 2, by * 2);
                            float yC = 0.2126f * cRgb.R + 0.7152f * cRgb.G + 0.0722f * cRgb.B;
                            cr = Math.Clamp(((cRgb.B - yC) / 1.8556f) / 0.29f, -0.5f, 0.5f);
                        }
                        else
                        {
                            cb = DecodeAuxY(SimOes(aP, bx, by + hh));
                            var cRgb = SimOes(aP, bx * 2, by * 2);
                            float yC = 0.2126f * cRgb.R + 0.7152f * cRgb.G + 0.0722f * cRgb.B;
                            cr = Math.Clamp(((cRgb.R - yC) / 1.5748f) / 0.34f, -0.5f, 0.5f);
                        }
                        outR = Math.Clamp(y + 1.5748f * cr, 0f, 1f);
                        outG = Math.Clamp(y - 0.187324f * cb - 0.468124f * cr, 0f, 1f);
                        outB = Math.Clamp(y + 1.8556f * cb, 0f, 1f);
                    }
                    int er = Math.Abs((int)Math.Round(outR * 255f) - expR);
                    int eg = Math.Abs((int)Math.Round(outG * 255f) - expG);
                    int eb = Math.Abs((int)Math.Round(outB * 255f) - expB);
                    int err = Math.Max(er, Math.Max(eg, eb));
                    if (err > maxOesErr) maxOesErr = err;
                    if (err > 10)
                        throw new InvalidOperationException($"CHECK 7E FAIL: Android Dual-OES {label} ({px},{py}) drift={err} (got {(int)Math.Round(outR*255)},{(int)Math.Round(outG*255)},{(int)Math.Round(outB*255)} vs {expR},{expG},{expB})");
                }
                foreach (var p in palette)
                    for (int dy = 0; dy < 2; dy++) for (int dx = 0; dx < 2; dx++)
                        VerifyOesPixel($"{p.Name}({dx},{dy})", p.Bx * 2 + dx, p.By * 2 + dy, p.R, p.G, p.B);
                VerifyOesPixel("1pxEdge-Red", 8, 8, 255, 0, 0);
                VerifyOesPixel("1pxEdge-White", 9, 8, 255, 255, 255);
                VerifyOesPixel("1pxEdge-Black", 8, 9, 0, 0, 0);
                VerifyOesPixel("1pxEdge-Blue", 9, 9, 0, 0, 255);

                Log($"CHECK 7E PASS: True Color 4:4:4 RGB accuracy verified (Win PresentPS maxErr={maxErr}/255, Android Zero-Copy Dual-OES + 1px Red/White/Black/Blue Edge maxErr={maxOesErr}/255)!");
            }
        }

        // CHECK 7F: 4K Retina Auto-DPI + Host Multi-Tap Area Downscale (4K->2K/720P) + Client 4K->1080p Area Supersampling
        {
            int dpiPhone4k = VirtualDisplayManager.ComputeRecommendedVirtualDpiPercent(3840, 1760, 2352, 1080);
            int dpiPc4k = VirtualDisplayManager.ComputeRecommendedVirtualDpiPercent(3840, 2160, 3840, 2160);
            int dpi2k = VirtualDisplayManager.ComputeRecommendedVirtualDpiPercent(2560, 1176, 2352, 1080);
            int dpiFhd = VirtualDisplayManager.ComputeRecommendedVirtualDpiPercent(2352, 1080, 2352, 1080);
            if (dpiPhone4k != 200 || dpiPc4k != 150 || dpi2k != 125 || dpiFhd != 100)
                throw new InvalidOperationException($"CHECK 7F FAIL: Unexpected DPI recommendations ({dpiPhone4k},{dpiPc4k},{dpi2k},{dpiFhd})");

            D3D11.D3D11CreateDevice(null, DriverType.Hardware, DeviceCreationFlags.BgraSupport | DeviceCreationFlags.VideoSupport,
                new[] { FeatureLevel.Level_11_1, FeatureLevel.Level_11_0 }, out var sDev, out _, out var sCtx).CheckError();
            using (sDev!) using (sCtx!) using (var sPipe = new GpuColorPipeline(sDev!))
            {
                // Paint crisp 1px alternating black/white vertical text-like stripes on a 4K-width strip (768x64 -> 256x64 3.0x downscale & 470x40 1.63x Present)
                const int sw = 768, sh = 64, encW = 256, encH = 64, dstW = 470, dstH = 40;
                byte[] src = new byte[sw * sh * 4];
                for (int y = 0; y < sh; y++)
                {
                    for (int x = 0; x < sw; x++)
                    {
                        // 1px vertical bar every 3 pixels (x % 3 == 0 is black, others white) -> single bilinear tap skips bars, 3x3 area preserves every bar!
                        byte v = (x % 3 == 0) ? (byte)0 : (byte)255;
                        int o = (y * sw + x) * 4;
                        src[o] = v; src[o + 1] = v; src[o + 2] = v; src[o + 3] = 255;
                    }
                }
                using var sTex = sDev!.CreateTexture2D(new Texture2DDescription { Width = sw, Height = sh, MipLevels = 1, ArraySize = 1, Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Default, BindFlags = BindFlags.ShaderResource });
                sCtx!.UpdateSubresource(src, sTex, 0, sw * 4);
                using var sSrv = sDev.CreateShaderResourceView(sTex);

                // 1) Verify Host 3.0x multi-tap area downscale (768 -> 256) averages every 3px period uniformly (~170) instead of Moire 0/255!
                using var dTex = sDev.CreateTexture2D(new Texture2DDescription { Width = encW, Height = encH, MipLevels = 1, ArraySize = 1, Format = Format.NV12, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource });
                using var dYRtv = sDev.CreateRenderTargetView(dTex, new RenderTargetViewDescription { Format = Format.R8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });
                using var dUvRtv = sDev.CreateRenderTargetView(dTex, new RenderTargetViewDescription { Format = Format.R8G8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });
                sPipe.EncodeConvert(sCtx, sSrv, 0, false, false, encW, encH, dYRtv, dUvRtv, srcW: sw, srcH: sh);

                using var dStg = sDev.CreateTexture2D(new Texture2DDescription { Width = encW, Height = encH, MipLevels = 1, ArraySize = 1, Format = Format.NV12, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Staging, CPUAccessFlags = CpuAccessFlags.Read });
                sCtx.CopyResource(dStg, dTex);
                var dm = sCtx.Map(dStg, 0, MapMode.Read);
                int minY = 255, maxY = 0;
                try
                {
                    for (int x = 16; x < encW - 16; x++)
                    {
                        int yv = Marshal.ReadByte(dm.DataPointer, 32 * (int)dm.RowPitch + x);
                        if (yv < minY) minY = yv;
                        if (yv > maxY) maxY = yv;
                    }
                }
                finally { sCtx.Unmap(dStg, 0); }
                if (maxY - minY > 24 || minY < 100 || maxY > 215)
                    throw new InvalidOperationException($"CHECK 7F FAIL: Host 3x area downscale aliased! Y range=[{minY}..{maxY}]");

                // 2) Verify Client 1.63x 4:4:4 Exact-Area PresentPS (768x64 -> 470x40) produces anti-aliased gray transitions (not pure 0/255 binary jaggies!)
                using var mTex = sDev.CreateTexture2D(new Texture2DDescription { Width = sw, Height = sh, MipLevels = 1, ArraySize = 1, Format = Format.NV12, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource });
                using var aTex = sDev.CreateTexture2D(new Texture2DDescription { Width = sw, Height = sh, MipLevels = 1, ArraySize = 1, Format = Format.NV12, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource });
                using var mYRtv = sDev.CreateRenderTargetView(mTex, new RenderTargetViewDescription { Format = Format.R8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });
                using var mUvRtv = sDev.CreateRenderTargetView(mTex, new RenderTargetViewDescription { Format = Format.R8G8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });
                using var aYRtv = sDev.CreateRenderTargetView(aTex, new RenderTargetViewDescription { Format = Format.R8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });
                using var aUvRtv = sDev.CreateRenderTargetView(aTex, new RenderTargetViewDescription { Format = Format.R8G8_UNorm, ViewDimension = RenderTargetViewDimension.Texture2D });
                sPipe.EncodeConvert(sCtx, sSrv, 0, false, true, sw, sh, mYRtv, mUvRtv, aYRtv, aUvRtv, srcW: sw, srcH: sh);

                using var mYSrv = sDev.CreateShaderResourceView(mTex, new ShaderResourceViewDescription { Format = Format.R8_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } });
                using var mUvSrv = sDev.CreateShaderResourceView(mTex, new ShaderResourceViewDescription { Format = Format.R8G8_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } });
                using var aYSrv = sDev.CreateShaderResourceView(aTex, new ShaderResourceViewDescription { Format = Format.R8_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } });
                using var aUvSrv = sDev.CreateShaderResourceView(aTex, new ShaderResourceViewDescription { Format = Format.R8G8_UNorm, ViewDimension = ShaderResourceViewDimension.Texture2D, Texture2D = new Texture2DShaderResourceView { MipLevels = 1 } });
                using var oTex = sDev.CreateTexture2D(new Texture2DDescription { Width = dstW, Height = dstH, MipLevels = 1, ArraySize = 1, Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Default, BindFlags = BindFlags.RenderTarget });
                using var oRtv = sDev.CreateRenderTargetView(oTex);
                sPipe.Present(sCtx, mYSrv, mUvSrv, aYSrv, aUvSrv, oRtv, dstW, dstH, sw, sh, sw, sh, false, false, true, "fill");

                using var oStg = sDev.CreateTexture2D(new Texture2DDescription { Width = dstW, Height = dstH, MipLevels = 1, ArraySize = 1, Format = Format.B8G8R8A8_UNorm, SampleDescription = new SampleDescription(1, 0), Usage = ResourceUsage.Staging, CPUAccessFlags = CpuAccessFlags.Read });
                sCtx.CopyResource(oStg, oTex);
                var om = sCtx.Map(oStg, 0, MapMode.Read);
                int smoothMidCount = 0;
                try
                {
                    for (int x = 16; x < dstW - 16; x++)
                    {
                        byte g = Marshal.ReadByte(om.DataPointer, 20 * (int)om.RowPitch + x * 4 + 1);
                        if (g > 30 && g < 225) smoothMidCount++;
                    }
                }
                finally { sCtx.Unmap(oStg, 0); }
                if (smoothMidCount < (dstW - 32) / 2)
                    throw new InvalidOperationException($"CHECK 7F FAIL: Client 1.63x 4:4:4 downscale looks point-sampled (smoothMid={smoothMidCount})!");
                Log($"CHECK 7F PASS: 4K Retina Auto-DPI (phone4K={dpiPhone4k}%, pc4K={dpiPc4k}%) + Host 3x Area Downscale (Y=[{minY}..{maxY}]) + Client 1.63x 4:4:4 Area Supersampling (smoothMid={smoothMidCount}/{dstW - 32}) OK!");
            }
        }

        // CHECK 7G: Host DisplayConfig DPI Query + DPI Preference Persistence verification
        {
            var dispSt = VirtualDisplayManager.InspectStatus();
            var primary = dispSt.AllOutputs.FirstOrDefault(o => o.IsAttached && o.IsPrimary)
                       ?? dispSt.AllOutputs.FirstOrDefault(o => o.IsAttached);
            if (primary != null)
            {
                bool dpiOk = VirtualDisplayManager.TryGetDisplayDpiScale(primary.DeviceName, out int curDpi);
                if (!dpiOk || curDpi < 100 || curDpi > 500)
                    throw new InvalidOperationException($"CHECK 7G FAIL: TryGetDisplayDpiScale({primary.DeviceName}) returned ok={dpiOk}, dpi={curDpi}");
                settings.Current.PreferredVirtualDpiScale = 175;
                settings.Current.RemoteViewerPreferredDpiScale = 125;
                settings.Current.RemoteViewerScaleMode = "crop";
                settings.Save();
                var reloadedStore = new SettingsStore(tempSettingsDir);
                if (reloadedStore.Current.PreferredVirtualDpiScale != 175
                    || reloadedStore.Current.RemoteViewerPreferredDpiScale != 125
                    || reloadedStore.Current.RemoteViewerScaleMode != "crop")
                    throw new InvalidOperationException("CHECK 7G FAIL: DPI/ScaleMode settings persistence round-trip failed!");
                Log($"CHECK 7G PASS: DisplayConfig live DPI query ({primary.DeviceName}={curDpi}%) + DPI/ScaleMode persistence round-trip OK");
            }
        }

        Console.WriteLine("SELFTEST_V7_PASS");
        return 0;
        }
        finally
        {
            try { if (Directory.Exists(tempSettingsDir)) Directory.Delete(tempSettingsDir, recursive: true); } catch { }
        }
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetProcessDpiAwarenessContext(IntPtr dpiContext);
}
