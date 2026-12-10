using System.Diagnostics;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace MoonShineLink.Services;

public sealed class MoonlightDesktopClient
{
    private readonly EmbeddedRuntimeExtractor _extractor;
    private readonly EasyTierManager _easyTier;
    private readonly SunshineHostManager _sunshine;
    private readonly Action<string> _log;
    private Func<Task>? _pauseLocalHostAsync;
    private Func<Task>? _resumeLocalHostAsync;

    public MoonlightDesktopClient(
        EmbeddedRuntimeExtractor extractor,
        EasyTierManager easyTier,
        SunshineHostManager sunshine,
        Action<string> log)
    {
        _extractor = extractor;
        _easyTier = easyTier;
        _sunshine = sunshine;
        _log = log;
    }

    public void AttachLocalHostLifecycleHooks(Func<Task> pauseLocalHostAsync, Func<Task> resumeLocalHostAsync)
    {
        _pauseLocalHostAsync = pauseLocalHostAsync;
        _resumeLocalHostAsync = resumeLocalHostAsync;
    }

    public async Task ConnectAndStreamAsync(
        string? lanIp,
        string? remoteDeviceId,
        string? authCode,
        int width,
        int height,
        int fps,
        int bitrateKbps,
        bool fullscreen = false,
        bool preferHevc = true,
        CancellationToken ct = default)
    {
        string targetHost = "";
        int coordPort = 47991;
        bool viaP2p = false;
        bool pausedLocalHost = false;

        if (!string.IsNullOrWhiteSpace(lanIp))
        {
            _log($"正在检测局域网主机 {lanIp} ...");
            if (await PingHostAsync(lanIp.Trim(), coordPort, ct))
            {
                targetHost = lanIp.Trim();
            }
        }

        try
        {
            if (string.IsNullOrEmpty(targetHost) && !string.IsNullOrWhiteSpace(remoteDeviceId))
            {
                string cleanId = new string(remoteDeviceId.Where(char.IsDigit).ToArray());
                if (cleanId.Length == 9)
                {
                    viaP2p = true;
                    // Pause local host services temporarily so 127.0.0.1:47984/47989/47991/48010 can cleanly forward
                    // to the remote PC without colliding with this PC's own Sunshine or RTSP sessionUrl0.
                    if (_pauseLocalHostAsync != null)
                    {
                        _log("发起异地 P2P 远控前，临时挂起本机被控端口以避免 127.0.0.1 端口冲突（断开串流后自动恢复）...");
                        await _pauseLocalHostAsync();
                        pausedLocalHost = true;
                    }
                    targetHost = await _easyTier.StartClientTunnelToRemoteAsync(cleanId, null, ct);
                }
            }

            if (string.IsNullOrEmpty(targetHost))
            {
                if (!string.IsNullOrWhiteSpace(lanIp))
                {
                    targetHost = lanIp.Trim();
                }
                else
                {
                    throw new InvalidOperationException("请提供有效的局域网主机或 9 位异地设备码");
                }
            }

            // Step 1: Auto PIN-less pair using Moonlight.exe pair + coordinator /api/v1/autopair
            string pin = RandomNumberGenerator.GetInt32(1000, 10000).ToString("D4");
            _log($"正在对 {targetHost} 执行免密自动配对 (内部动态PIN={pin})...");

            var pairPsi = new ProcessStartInfo
            {
                FileName = _extractor.MoonlightExePath,
                Arguments = $"pair {targetHost} --pin {pin}",
                WorkingDirectory = _extractor.MoonlightDir,
                UseShellExecute = false,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };
            using var pairProc = Process.Start(pairPsi)
                ?? throw new InvalidOperationException("无法启动 Moonlight.exe pair");

            var autoPairTask = Task.Run(async () =>
            {
                await Task.Delay(500, ct);
                return await CallCoordinatorAutoPairAsync(targetHost, coordPort, pin, authCode ?? "", ct);
            }, ct);

            bool autoPairOk = false;
            string autoPairRes = "";
            try
            {
                autoPairRes = await autoPairTask;
                autoPairOk = true;
                _log($"自动免 PIN 配对确认完成: {autoPairRes}，等待 Moonlight 完成凭据落盘...");
                await Task.Delay(1200, ct);
            }
            catch (Exception ex)
            {
                autoPairRes = ex.Message;
                _log($"[Moonlight Pair] 协调器返回（若主机已历史配对属正常情况）: {autoPairRes}");
            }

            if (!pairProc.HasExited)
            {
                if (autoPairOk)
                {
                    try { pairProc.CloseMainWindow(); } catch { }
                    try
                    {
                        using var closeCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                        closeCts.CancelAfter(800);
                        await pairProc.WaitForExitAsync(closeCts.Token);
                    }
                    catch { }
                }
                else
                {
                    try
                    {
                        using var pairTimeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
                        pairTimeout.CancelAfter(TimeSpan.FromSeconds(5));
                        await pairProc.WaitForExitAsync(pairTimeout.Token);
                    }
                    catch { }
                }

                if (!pairProc.HasExited)
                {
                    try { pairProc.Kill(true); } catch { }
                }
            }

            _log($"配对阶段结束 ({(autoPairOk ? "自动免PIN完成" : "尝试直连桌面")})，正在以 {width}x{height}@{fps}Hz ({bitrateKbps / 1000}Mbps) 开启桌面串流...");

            // Step 2: Launch Moonlight.exe stream
            string codecArg = (preferHevc || width >= 2560 || fps >= 120) ? " --video-codec HEVC" : " --video-codec H.264";
            string dispMode = fullscreen ? "fullscreen" : "windowed";
            string streamArgs = $"stream {targetHost} \"Desktop\" --resolution {width}x{height} --fps {fps} --bitrate {bitrateKbps}{codecArg} --display-mode {dispMode} --absolute-mouse";
            if (viaP2p)
            {
                streamArgs += " --packet-size 1024";
            }
            var streamPsi = new ProcessStartInfo
            {
                FileName = _extractor.MoonlightExePath,
                Arguments = streamArgs,
                WorkingDirectory = _extractor.MoonlightDir,
                UseShellExecute = false
            };
            var streamProc = Process.Start(streamPsi);
            if (streamProc != null && viaP2p)
            {
                bool shouldResume = pausedLocalHost;
                pausedLocalHost = false; // Hand off cleanup ownership to background monitor
                _ = Task.Run(async () =>
                {
                    try
                    {
                        await streamProc.WaitForExitAsync();
                    }
                    finally
                    {
                        _easyTier.StopClientTunnel();
                        _log("异地串流窗口已关闭，P2P 客户端隧道已自动断开");
                        if (shouldResume && _resumeLocalHostAsync != null)
                        {
                            try
                            {
                                await _resumeLocalHostAsync();
                                _log("本机被控串流服务已自动恢复上线");
                            }
                            catch (Exception ex)
                            {
                                _log($"恢复本机被控服务异常: {ex.Message}");
                            }
                        }
                    }
                });
            }
        }
        catch
        {
            if (viaP2p)
            {
                _easyTier.StopClientTunnel();
            }
            if (pausedLocalHost && _resumeLocalHostAsync != null)
            {
                try { await _resumeLocalHostAsync(); } catch { }
            }
            throw;
        }
    }

    private static async Task<bool> PingHostAsync(string host, int port, CancellationToken ct)
    {
        try
        {
            using var http = new HttpClient { Timeout = TimeSpan.FromMilliseconds(1500) };
            using var resp = await http.GetAsync($"http://{host}:{port}/api/v1/ping", ct);
            return resp.IsSuccessStatusCode;
        }
        catch
        {
            return false;
        }
    }

    private static async Task<string> CallCoordinatorAutoPairAsync(string host, int port, string pin, string auth, CancellationToken ct)
    {
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(15) };
        string json = JsonSerializer.Serialize(new
        {
            pin,
            clientName = $"MoonShine-PC-{Environment.MachineName}",
            os = "Windows",
            version = MoonShineLink.Config.AppSettings.AppVersionString,
            auth
        });
        using var content = new StringContent(json, Encoding.UTF8, "application/json");
        using var resp = await http.PostAsync($"http://{host}:{port}/api/v1/autopair", content, ct);
        string body = await resp.Content.ReadAsStringAsync(ct);
        if (!resp.IsSuccessStatusCode)
        {
            throw new InvalidOperationException($"协调器返回 {(int)resp.StatusCode}: {body}");
        }
        return body;
    }
}
