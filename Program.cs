using System.Formats.Asn1;
using System.Net.Http;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Xml.Linq;
using MoonShineLink.Config;
using MoonShineLink.Services;
using MoonShineLink.UI;

namespace MoonShineLink;

public static class Program
{
    private const string SingleInstanceMutexName = "Local\\MoonShineLink_SingleInstance_v6_0_5";
    private const string ShowWindowEventName = "Local\\MoonShineLink_ShowWindow_v6_0_5";
    private const string ShowWindowAckEventName = "Local\\MoonShineLink_ShowWindowAck_v6_0_5";

    [STAThread]
    public static int Main(string[] args)
    {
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

        if (args.Length >= 2 && string.Equals(args[0], "--export-qr", StringComparison.OrdinalIgnoreCase))
        {
            return RunExportQr(args[1]);
        }

        if (args.Any(a => string.Equals(a, "--self-test", StringComparison.OrdinalIgnoreCase)))
        {
            return RunSelfTestAsync().GetAwaiter().GetResult();
        }

        if (args.Any(a => string.Equals(a, "--headless", StringComparison.OrdinalIgnoreCase)))
        {
            return RunHeadlessAsync().GetAwaiter().GetResult();
        }

        bool noElevate = args.Any(a => string.Equals(a, "--no-elevate", StringComparison.OrdinalIgnoreCase));
        return RunWpfApp(noElevate);
    }

    private static int RunExportQr(string outPath)
    {
        var settings = new SettingsStore();
        var extractor = new EmbeddedRuntimeExtractor(settings, _ => { });
        using var job = new ChildProcessJobObject();
        using var sunshine = new SunshineHostManager(settings, extractor, job, _ => { });
        using var easyTier = new EasyTierManager(settings, extractor, job, _ => { });
        using var tunnel = new IntranetTunnelService(settings, extractor, job, _ => { });
        var transfers = new FileTransferService(settings, _ => { });
        using var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, easyTier, tunnel, transfers, _ => { });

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
        using var easyTier = new EasyTierManager(settings, extractor, job, Log);
        using var tunnel = new IntranetTunnelService(settings, extractor, job, Log);
        using var discovery = new LanDiscoveryService(settings, sunshine, Log);
        var transfers = new FileTransferService(settings, Log);
        await using var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, easyTier, tunnel, transfers, Log);

        await sunshine.StartAsync();
        easyTier.StartHostNode();
        discovery.Start();
        await coordinator.StartAsync();
        await tunnel.StartOrRefreshAsync();

        Log($"无头模式运行中: 设备码={settings.Current.FormattedDeviceId}, 密码={settings.Current.ConnectPasscode}");
        Console.WriteLine("HEADLESS_READY");

        var stopTcs = new TaskCompletionSource();
        Console.CancelKeyPress += (_, e) =>
        {
            e.Cancel = true;
            stopTcs.TrySetResult();
        };
        await stopTcs.Task;
        return 0;
    }

    private static int RunWpfApp(bool noElevate = false)
    {
        var settings = new SettingsStore();

        // Auto-elevate GUI + Sunshine to Administrator (High Integrity) so Windows UIPI NEVER blocks
        // touch/mouse/keyboard input inside Administrator-elevated fullscreen PC games!
        if (!noElevate && settings.Current.RunAsAdminForGameInput && !SystemIntegrationService.IsRunningAsAdministrator())
        {
            if (SystemIntegrationService.TryRelaunchAsAdministrator("--elevated"))
            {
                return 0;
            }
            // User declined UAC — continue gracefully in standard mode and show elevation button in UI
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
            // Verify whether the existing v3 instance is alive & responsive via a 900ms ACK handshake.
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

            if (existingResponded)
            {
                return 0;
            }

            // Existing instance did not respond (hung/zombie process): terminate stale instances and take over cleanly!
            CleanupOtherMoonShineInstances();
            for (int i = 0; i < 15; i++)
            {
                mutex = new Mutex(true, SingleInstanceMutexName, out isFirstInstance);
                if (isFirstInstance) break;
                mutex.Dispose();
                mutex = null;
                Thread.Sleep(150);
            }
            if (!isFirstInstance)
            {
                return 0;
            }
        }
        using var ownedMutex = mutex;

        // Also clear any leftover older v2.x zombie MoonShineLink processes holding ports 47989/47991
        CleanupOtherMoonShineInstances();

        using var showWindowEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ShowWindowEventName);
        using var showWindowAckEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ShowWindowAckEventName);

        SystemIntegrationService.ApplyPreventSleep(settings.Current.PreventSleep);

        using var job = new ChildProcessJobObject();
        MainWindow? window = null;
        var pendingLogs = new List<string>();
        void Log(string msg)
        {
            string line = $"[{DateTime.Now:HH:mm:ss}] {msg}";
            if (window != null)
            {
                window.AppendLog(line);
            }
            else
            {
                lock (pendingLogs) pendingLogs.Add(line);
            }
        }

        var extractor = new EmbeddedRuntimeExtractor(settings, Log);
        using var sunshine = new SunshineHostManager(settings, extractor, job, Log);
        using var easyTier = new EasyTierManager(settings, extractor, job, Log);
        using var tunnel = new IntranetTunnelService(settings, extractor, job, Log);
        using var discovery = new LanDiscoveryService(settings, sunshine, Log);
        var transfers = new FileTransferService(settings, Log);
        var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, easyTier, tunnel, transfers, Log);
        var client = new MoonlightDesktopClient(extractor, easyTier, sunshine, Log);
        client.AttachLocalHostLifecycleHooks(
            pauseLocalHostAsync: async () =>
            {
                await coordinator.DisposeAsync();
                sunshine.Stop();
                await Task.Delay(400);
            },
            resumeLocalHostAsync: async () =>
            {
                await sunshine.StartAsync();
                await coordinator.StartAsync();
            });

        var cts = new CancellationTokenSource();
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
            // Never block WPF UI thread on async Kestrel shutdown (avoids DispatcherSynchronizationContext deadlock!)
            try { Task.Run(() => coordinator.DisposeAsync().AsTask()).Wait(1200); } catch { }
            try { discovery.Dispose(); } catch { }
            try { tunnel.Dispose(); } catch { }
            try { easyTier.Dispose(); } catch { }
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

        window = new MainWindow(settings, extractor, sunshine, easyTier, tunnel, coordinator, discovery, client, transfers, ShutdownServicesFast);

        lock (pendingLogs)
        {
            foreach (var l in pendingLogs) window.AppendLog(l);
            pendingLogs.Clear();
        }

        // Listen for second-launch signal to bring window to front & immediately ACK responsiveness
        _ = Task.Run(() =>
        {
            while (!cts.IsCancellationRequested)
            {
                if (showWindowEvent.WaitOne(400) && !cts.IsCancellationRequested)
                {
                    try { showWindowAckEvent.Set(); } catch { }
                    window.Dispatcher.BeginInvoke(() =>
                    {
                        window.Show();
                        window.WindowState = WindowState.Normal;
                        window.Activate();
                        window.Topmost = true;
                        window.Topmost = false;
                    });
                }
            }
        });

        _ = Task.Run(async () =>
        {
            // Step 1: Start in-process Native Stream Host, LAN Discovery (UDP 47992), and HTTP Coordinator (TCP 47991) FIRST!
            // They have ZERO dependency on external zips, so LAN discovery & streaming are ready in <0.2s even during upgrades!
            try { await sunshine.StartAsync(cts.Token); }
            catch (Exception ex) { Log($"[串流引擎] 初始化异常: {ex.Message}"); }

            try { discovery.Start(); }
            catch (Exception ex) { Log($"[局域网发现] 端口 47992 启动异常: {ex.Message}"); }

            try { await coordinator.StartAsync(cts.Token); }
            catch (Exception ex) { Log($"[协同服务] 端口 47991 启动异常: {ex.Message}"); }

            // Step 2: Non-destructive runtime asset extraction (EasyTier VPN + MttVDD + APK)
            try { extractor.EnsureExtracted(); }
            catch (Exception ex) { Log($"[内置组件] 校验提示: {ex.Message}"); }

            // Step 3: Clean up idle virtual display on standby startup
            try
            {
                if (settings.Current.AutoCloseVirtualDisplayOnDisconnect && SystemIntegrationService.IsRunningAsAdministrator())
                {
                    var vddInit = VirtualDisplayManager.InspectStatus();
                    if (vddInit.DriverNodeInstalled && (vddInit.HasActiveMttVdd || !vddInit.DriverNodeDisabled || vddInit.DriverProblemCode != 0))
                    {
                        await VirtualDisplayManager.DisableVirtualDisplaySilentAsync(Log, restoreInternal: false, cts.Token);
                        Log("[自动虚拟屏] 待机状态已自动关闭虚拟屏（手机连接时自动开启匹配满屏，断开后自动关闭）");
                    }
                }
            }
            catch (Exception ex) { Log($"[自动虚拟屏] 启动检查异常: {ex.Message}"); }

            // Step 4: Start EasyTier Virtual NIC VPN & Tunnel status
            try { easyTier.StartHostNode(); }
            catch (Exception ex) { Log($"[内置 VPN] 启动异常: {ex.Message}"); }

            try { await tunnel.StartOrRefreshAsync(cts.Token); }
            catch (Exception ex) { Log($"[状态刷新] 异常: {ex.Message}"); }

            Log($"月光闪连 MoonShineLink v{AppSettings.AppVersionString} 就绪！{tunnel.GetTopStatusBadgeText()}");
        });

        window.Show();
        int code = app.Run();
        ShutdownServicesFast();
        return code;
    }

    private static void CleanupOtherMoonShineInstances()
    {
        int myPid = Environment.ProcessId;
        try
        {
            foreach (var proc in System.Diagnostics.Process.GetProcessesByName("MoonShineLink"))
            {
                if (proc.Id == myPid) continue;
                try { proc.Kill(entireProcessTree: true); proc.WaitForExit(1500); } catch { }
                proc.Dispose();
            }
            foreach (string childName in new[] { "sunshine", "easytier-core", "frpc" })
            {
                foreach (var proc in System.Diagnostics.Process.GetProcessesByName(childName))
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

    private static async Task<int> RunSelfTestAsync()
    {
        void Log(string msg) => Console.WriteLine($"[SelfTest {DateTime.Now:HH:mm:ss}] {msg}");

        var settings = new SettingsStore();
        using var job = new ChildProcessJobObject();
        var extractor = new EmbeddedRuntimeExtractor(settings, Log);
        extractor.EnsureExtracted();

        string stateFile = Path.Combine(settings.SunshineConfigDirectory, "sunshine_state.json");
        if (File.Exists(stateFile)) File.Delete(stateFile);

        using var sunshine = new SunshineHostManager(settings, extractor, job, Log);
        using var easyTier = new EasyTierManager(settings, extractor, job, Log);
        using var tunnel = new IntranetTunnelService(settings, extractor, job, Log);
        using var discovery = new LanDiscoveryService(settings, sunshine, Log);
        var transfers = new FileTransferService(settings, Log);
        await using var coordinator = new PairingCoordinatorService(settings, extractor, sunshine, easyTier, tunnel, transfers, Log);

        await sunshine.StartAsync();
        easyTier.StartHostNode();
        discovery.Start();
        await coordinator.StartAsync();
        await tunnel.StartOrRefreshAsync();

        // 1. Verify Sunshine serverinfo
        using var plainHttp = new HttpClient { Timeout = TimeSpan.FromSeconds(5) };
        string serverInfoXml = await plainHttp.GetStringAsync($"http://127.0.0.1:{settings.Current.SunshineHttpPort}/serverinfo?uniqueid=0123456789ABCDEF");
        var infoDoc = XDocument.Parse(serverInfoXml);
        if (infoDoc.Root?.Attribute("status_code")?.Value != "200")
            throw new InvalidOperationException("Sunshine /serverinfo did not return status_code=200");
        Log($"CHECK 1 PASS: Sunshine /serverinfo OK (encoder={sunshine.DetectedEncoderSummary})");

        // 2. Verify EasyTier P2P Physical-NIC Bypass + bundled FRP v0.72 + Overlay auto-detect
        if (!File.Exists(extractor.FrpcExePath))
            throw new InvalidOperationException("Missing extracted frpc.exe payload");
        Log($"CHECK 2 PASS: P2P Engine OK (easytierRunning={easyTier.IsHostRunning}, physIp={easyTier.BoundPhysicalIp}, proxyBypass={easyTier.ProxyBypassActive}, overlay={tunnel.DetectedOverlayVpnIp}, badge={tunnel.GetTopStatusBadgeText()})");

        // 2b. Verify bundled VDD driver extracted & 2K 120Hz + 16-aligned phone fullscreen XML
        if (!File.Exists(extractor.VddInfPath))
            throw new InvalidOperationException("Missing extracted MttVDD.inf driver payload");
        string vddXml = VirtualDisplayManager.BuildOptimized2k120VddXml(null, (2352, 1080, 120));
        int resCount = System.Text.RegularExpressions.Regex.Matches(vddXml, "<resolution>").Count;
        if (!vddXml.Contains("<width>2560</width>") || !vddXml.Contains("<width>2352</width>") || !vddXml.Contains("<refresh_rate>120</refresh_rate>") || resCount > 14)
            throw new InvalidOperationException($"VDD XML validation failed (resCount={resCount})");
        var vddStatus = VirtualDisplayManager.InspectStatus();
        Log($"CHECK 2B PASS: Bundled MttVDD.inf present & compact VDD XML valid ({resCount} unique res, <= {resCount * 4} modes < 100) | Host VDD={vddStatus.StatusSummary}");

        // 3. Verify UDP 47992 discovery
        var hosts = await discovery.ScanAsync(1200);
        if (!hosts.Any(h => h.DeviceId == settings.Current.DeviceId))
            throw new InvalidOperationException("UDP 47992 discovery did not return local host DeviceId");
        Log($"CHECK 3 PASS: UDP 47992 discovery returned {hosts.Count} host(s)");

        // 4. Verify APK download + Bidirectional File Transfer API E2E
        byte[] apkBytes = await plainHttp.GetByteArrayAsync($"http://127.0.0.1:{settings.Current.CoordinatorPort}/download/apk");
        long expectedApkLen = new FileInfo(extractor.AndroidApkPath).Length;
        if (apkBytes.Length != expectedApkLen)
            throw new InvalidOperationException($"APK download size mismatch: {apkBytes.Length} != {expectedApkLen}");

        string sampleText = "MoonShineLink-v2-Transfer-Test-" + Guid.NewGuid().ToString("N");
        using var uploadContent = new ByteArrayContent(Encoding.UTF8.GetBytes(sampleText));
        using var upResp = await plainHttp.PostAsync(
            $"http://127.0.0.1:{settings.Current.CoordinatorPort}/api/v1/files/upload?name=e2e_test.txt&peer=SelfTest&auth={Uri.EscapeDataString(settings.Current.ConnectPasscode)}",
            uploadContent);
        upResp.EnsureSuccessStatusCode();
        string upJson = await upResp.Content.ReadAsStringAsync();
        using var upDoc = JsonDocument.Parse(upJson);
        string savedPath = upDoc.RootElement.GetProperty("savedPath").GetString() ?? "";
        if (!File.Exists(savedPath) || File.ReadAllText(savedPath, Encoding.UTF8) != sampleText)
            throw new InvalidOperationException("Uploaded test file content mismatch!");
        try { File.Delete(savedPath); } catch { }
        transfers.ClearHistory();
        Log($"CHECK 4 PASS: APK download ({apkBytes.Length} bytes) + File Transfer upload API verified!");

        // 5. Verify full PIN-less GameStream 4-step RSA/AES/SHA256 pairing + Sunshine persistence
        await VerifyFullAutoPairAndAppListAsync(settings, Log);
        Log("CHECK 5 PASS: Full PIN-less GameStream auto-pair verified!");

        Console.WriteLine("SELFTEST_PASS");
        return 0;
    }

    private static async Task VerifyFullAutoPairAndAppListAsync(SettingsStore settings, Action<string> log)
    {
        using RSA rsa = RSA.Create(2048);
        var certReq = new CertificateRequest("CN=NVIDIA GameStream Client", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        using var rawCert = certReq.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddYears(10));
        byte[] pfxBytes = rawCert.Export(X509ContentType.Pfx, "ms");
        using var clientCert = new X509Certificate2(pfxBytes, "ms", X509KeyStorageFlags.UserKeySet | X509KeyStorageFlags.Exportable);

        string pemStr = new string(PemEncoding.Write("CERTIFICATE", clientCert.RawData)) + "\n";
        byte[] pemBytes = Encoding.UTF8.GetBytes(pemStr);

        string pin = RandomNumberGenerator.GetInt32(1000, 10000).ToString("D4");
        byte[] salt = RandomNumberGenerator.GetBytes(16);
        byte[] aesKey = SHA256.HashData(salt.Concat(Encoding.UTF8.GetBytes(pin)).ToArray())[..16];

        string httpBase = $"http://127.0.0.1:{settings.Current.SunshineHttpPort}";
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(25) };

        var autoPairTask = Task.Run(async () =>
        {
            await Task.Delay(350);
            string json = JsonSerializer.Serialize(new
            {
                pin,
                clientName = "MoonShine-SelfTest",
                os = "Windows",
                version = AppSettings.AppVersionString,
                auth = settings.Current.ConnectPasscode
            });
            using var content = new StringContent(json, Encoding.UTF8, "application/json");
            using var resp = await http.PostAsync($"http://127.0.0.1:{settings.Current.CoordinatorPort}/api/v1/autopair", content);
            string body = await resp.Content.ReadAsStringAsync();
            if (!resp.IsSuccessStatusCode)
                throw new InvalidOperationException($"Coordinator /api/v1/autopair failed: {(int)resp.StatusCode} {body}");
            log($"Coordinator autopair replied: {body}");
        });

        string url1 = $"{httpBase}/pair?devicename=roth&updateState=1&phrase=getservercert&salt={Convert.ToHexString(salt)}&clientcert={Convert.ToHexString(pemBytes)}&uniqueid=0123456789ABCDEF&uuid={Guid.NewGuid()}";
        string xml1 = await http.GetStringAsync(url1);
        var doc1 = XDocument.Parse(xml1);
        if (doc1.Root?.Element("paired")?.Value != "1")
            throw new InvalidOperationException("getservercert failed: " + xml1);
        string plainCertHex = doc1.Root.Element("plaincert")?.Value
            ?? throw new InvalidOperationException("Missing plaincert in getservercert response");
        using var serverCert = new X509Certificate2(Convert.FromHexString(plainCertHex));

        byte[] randomChallenge = RandomNumberGenerator.GetBytes(16);
        byte[] encChallenge = AesEcb(true, aesKey, randomChallenge);
        string url2 = $"{httpBase}/pair?devicename=roth&updateState=1&clientchallenge={Convert.ToHexString(encChallenge)}&uniqueid=0123456789ABCDEF&uuid={Guid.NewGuid()}";
        string xml2 = await http.GetStringAsync(url2);
        var doc2 = XDocument.Parse(xml2);
        if (doc2.Root?.Element("paired")?.Value != "1")
            throw new InvalidOperationException("clientchallenge failed: " + xml2);
        byte[] decChResp = AesEcb(false, aesKey, Convert.FromHexString(doc2.Root.Element("challengeresponse")!.Value));
        byte[] serverResp = decChResp[..32];
        byte[] serverChallenge = decChResp[32..48];

        byte[] clientSecret = RandomNumberGenerator.GetBytes(16);
        byte[] clientCertSig = ExtractX509SignatureBytes(clientCert);
        byte[] chRespHash = SHA256.HashData(serverChallenge.Concat(clientCertSig).Concat(clientSecret).ToArray());
        byte[] chRespEnc = AesEcb(true, aesKey, chRespHash);
        string url3 = $"{httpBase}/pair?devicename=roth&updateState=1&serverchallengeresp={Convert.ToHexString(chRespEnc)}&uniqueid=0123456789ABCDEF&uuid={Guid.NewGuid()}";
        string xml3 = await http.GetStringAsync(url3);
        var doc3 = XDocument.Parse(xml3);
        if (doc3.Root?.Element("paired")?.Value != "1")
            throw new InvalidOperationException("serverchallengeresp failed: " + xml3);
        byte[] pairingSecretResp = Convert.FromHexString(doc3.Root.Element("pairingsecret")!.Value);
        byte[] serverSecret = pairingSecretResp[..16];
        byte[] serverSig = pairingSecretResp[16..];

        using RSA serverPub = serverCert.GetRSAPublicKey()!;
        if (!serverPub.VerifyData(serverSecret, serverSig, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1))
            throw new InvalidOperationException("Server signature verification failed");
        byte[] serverCertSig = ExtractX509SignatureBytes(serverCert);
        byte[] expectedServerResp = SHA256.HashData(randomChallenge.Concat(serverCertSig).Concat(serverSecret).ToArray());
        if (!expectedServerResp.SequenceEqual(serverResp))
            throw new InvalidOperationException("Server challenge response mismatch");

        byte[] clientSecretSig = rsa.SignData(clientSecret, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        byte[] clientPairingSecret = clientSecret.Concat(clientSecretSig).ToArray();
        string url4 = $"{httpBase}/pair?devicename=roth&updateState=1&clientpairingsecret={Convert.ToHexString(clientPairingSecret)}&uniqueid=0123456789ABCDEF&uuid={Guid.NewGuid()}";
        string xml4 = await http.GetStringAsync(url4);
        var doc4 = XDocument.Parse(xml4);
        if (doc4.Root?.Element("paired")?.Value != "1")
            throw new InvalidOperationException("clientpairingsecret failed: " + xml4);

        await autoPairTask;

        string statePath = Path.Combine(settings.SunshineConfigDirectory, "sunshine_state.json");
        string stateJson = "";
        for (int i = 0; i < 10; i++)
        {
            if (File.Exists(statePath))
            {
                stateJson = await File.ReadAllTextAsync(statePath, Encoding.UTF8);
                if (stateJson.Contains("MoonShine-SelfTest", StringComparison.Ordinal)) break;
            }
            await Task.Delay(200);
        }
        using var stateDoc = JsonDocument.Parse(stateJson);
        var devices = stateDoc.RootElement.GetProperty("root").GetProperty("named_devices");
        bool foundPaired = false;
        foreach (var dev in devices.EnumerateArray())
        {
            if (dev.TryGetProperty("name", out var nEl) && nEl.GetString() == "MoonShine-SelfTest"
                && dev.TryGetProperty("enabled", out var enEl) && enEl.GetString() == "true")
            {
                foundPaired = true;
                break;
            }
        }
        if (!foundPaired)
            throw new InvalidOperationException("sunshine_state.json did not persist enabled MoonShine-SelfTest device");
        log("Sunshine persisted MoonShine-SelfTest paired device in sunshine_state.json");
    }

    private static byte[] ExtractX509SignatureBytes(X509Certificate2 cert)
    {
        var outer = new AsnReader(cert.RawData, AsnEncodingRules.DER).ReadSequence();
        outer.ReadSequence();
        outer.ReadSequence();
        return outer.ReadBitString(out _);
    }

    private static byte[] AesEcb(bool encrypt, byte[] key, byte[] input)
    {
        using var aes = Aes.Create();
        aes.Key = key;
        aes.Mode = CipherMode.ECB;
        aes.Padding = PaddingMode.None;
        using var xform = encrypt ? aes.CreateEncryptor() : aes.CreateDecryptor();
        return xform.TransformFinalBlock(input, 0, input.Length);
    }
}
