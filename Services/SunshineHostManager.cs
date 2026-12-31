using MoonShineLink.Config;

namespace MoonShineLink.Services;

public sealed class PairedSunshineClient
{
    public string Uuid { get; set; } = "";
    public string Name { get; set; } = "";
    public bool Enabled { get; set; } = true;
}

/// <summary>
/// Stream Host Facade (v6.0):
/// Completely replaces external sunshine.exe with 100% in-process NativeStreamHost
/// (DXGI Desktop Duplication + GPU NV12 + MediaFoundation Hardware HEVC/H.264 + WASAPI Audio + Elevated SendInput).
/// Zero background sunshine.exe process, zero external tray icon!
/// </summary>
public sealed class SunshineHostManager : IDisposable
{
    private readonly SettingsStore _settings;
    private readonly NativeStreamHost _native;
    private readonly Action<string> _log;

    public NativeStreamHost NativeHost => _native;
    public bool IsRunning => _native.IsRunning;
    public bool IsReady => _native.IsReady;
    public bool IsSessionActive => _native.IsSessionActive;
    public bool IsClientStreaming => _native.IsClientStreaming;
    public bool IsBoundToVirtualDisplay => _native.IsBoundToVirtualDisplay;
    public string BoundVirtualDisplayName => _native.BoundVirtualDisplayName;
    public string ActiveDisplayDeviceName => _native.ActiveDisplayDeviceName;
    public void SelectCaptureDisplay(string? deviceName) => _native.SelectCaptureDisplay(deviceName);
    public DateTime? SessionStartedUtc => _native.SessionStartedUtc;
    public string ActiveClientLabel
    {
        get => _native.ActiveClientLabel;
        set => _native.ActiveClientLabel = value;
    }
    public string ActiveClientId => _native.ActiveClientId;
    public string ActiveClientName => _native.ActiveClientName;
    public string LastError => _native.LastError;
    public string DetectedEncoderSummary => _native.DetectedEncoderSummary;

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
        _log = log;
        _native = new NativeStreamHost(settings, log);
        _native.StateChanged += () => StateChanged?.Invoke();
        _native.ClientConnected += () => ClientConnected?.Invoke();
        _native.ClientDisconnected += () => ClientDisconnected?.Invoke();
    }

    public Task StartAsync(CancellationToken ct = default) => _native.StartAsync(ct);

    public Task RestartAsync(CancellationToken ct = default) => _native.RestartAsync(ct);

    public void Stop() => _native.Stop();

    public Task CloseActiveAppAsync(CancellationToken ct = default) => _native.CloseActiveAppAsync(ct);

    public (byte[] JpegBytes, int SrcWidth, int SrcHeight) CaptureScreenPreviewJpeg(int maxWidth = 480, int jpegQuality = 58)
        => _native.CaptureScreenPreviewJpeg(maxWidth, jpegQuality);

    public int DeduplicateStateFile() => 0;

    public Task<bool> CheckServerInfoAsync(CancellationToken ct = default) => Task.FromResult(_native.IsReady);

    public Task<(bool ok, string message)> SubmitPinAsync(string pin, string clientName, string? clientIp, CancellationToken ct = default)
        => SubmitPairingPinAsync(pin, clientName, ct);

    public Task<(bool ok, string message)> SubmitPairingPinAsync(string pin, string clientName, CancellationToken ct = default)
    {
        _log($"[内置串流] 原生一体化引擎免 PIN 直连已就绪（无需传统 Sunshine 配对）: {clientName}");
        return Task.FromResult((true, "内置原生串流引擎已自动放行"));
    }

    public Task<List<PairedSunshineClient>> GetPairedClientsAsync(CancellationToken ct = default)
        => ListPairedClientsAsync(ct);

    public Task<List<PairedSunshineClient>> ListPairedClientsAsync(CancellationToken ct = default)
    {
        var list = _settings.Current.KnownDevices.Select(d => new PairedSunshineClient
        {
            Uuid = d.Id,
            Name = string.IsNullOrWhiteSpace(d.Remark) ? d.Name : d.Remark,
            Enabled = true
        }).ToList();
        return Task.FromResult(list);
    }

    public Task<bool> UnpairClientAsync(string uuid, CancellationToken ct = default)
        => RemovePairedClientAsync(uuid, ct);

    public Task<bool> UnpairAllClientsAsync(CancellationToken ct = default)
    {
        _settings.Current.KnownDevices.Clear();
        _settings.RevokeAllDeviceTokens();
        _settings.Save();
        _log("[安全] 已清空所有历史关联设备记录及设备授权令牌");
        return Task.FromResult(true);
    }

    public Task ForceDisconnectAllAsync(CancellationToken ct = default) => _native.CloseActiveAppAsync(ct);

    public Task<bool> RemovePairedClientAsync(string uuid, CancellationToken ct = default)
    {
        _settings.RemoveKnownDevice(uuid);
        return Task.FromResult(true);
    }

    public void Dispose() => _native.Dispose();
}
