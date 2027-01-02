using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.Win32;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

public sealed class UltraLinkPeerEndpoint
{
    public Socket Socket { get; }
    public IPEndPoint RemoteEndPoint { get; }
    public byte[]? RelayRoomHash { get; }
    public bool IsWan { get; }
    public string RouteTag { get; }

    public UltraLinkPeerEndpoint(Socket socket, IPEndPoint remoteEp, byte[]? relayRoomHash, bool isWan, string routeTag)
    {
        Socket = socket;
        RemoteEndPoint = remoteEp;
        RelayRoomHash = relayRoomHash;
        IsWan = isWan;
        RouteTag = routeTag;
    }

    public void Send(ReadOnlySpan<byte> payload)
    {
        try
        {
            if (RelayRoomHash != null)
            {
                byte[] wrapped = UltraLinkProtocol.WrapRelayPacket(RelayRoomHash, payload);
                Socket.SendTo(wrapped, RemoteEndPoint);
            }
            else
            {
                Socket.SendTo(payload, SocketFlags.None, RemoteEndPoint);
            }
        }
        catch { }
    }

    public void Send(byte[] payload) => Send(payload.AsSpan());
}

public sealed class UltraLinkClientTransport : IDisposable
{
    public Socket Socket { get; }
    public IPEndPoint RemoteEndPoint { get; }
    public byte[]? RelayRoomHash { get; }
    public bool IsWan { get; }
    public string RouteTag { get; }
    public int InitialRttMs { get; }
    private readonly List<Socket> _ownedSockets;
    private volatile bool _disposed;

    public UltraLinkClientTransport(
        Socket winningSocket,
        IPEndPoint remoteEp,
        byte[]? relayRoomHash,
        bool isWan,
        string routeTag,
        int initialRttMs,
        List<Socket> ownedSockets)
    {
        Socket = winningSocket;
        RemoteEndPoint = remoteEp;
        RelayRoomHash = relayRoomHash;
        IsWan = isWan;
        RouteTag = routeTag;
        InitialRttMs = initialRttMs;
        _ownedSockets = ownedSockets;
    }

    public void Send(ReadOnlySpan<byte> payload)
    {
        if (_disposed) return;
        try
        {
            if (RelayRoomHash != null)
            {
                byte[] wrapped = UltraLinkProtocol.WrapRelayPacket(RelayRoomHash, payload);
                Socket.SendTo(wrapped, RemoteEndPoint);
            }
            else
            {
                Socket.SendTo(payload, SocketFlags.None, RemoteEndPoint);
            }
        }
        catch { }
    }

    public void Send(byte[] payload) => Send(payload.AsSpan());

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        foreach (var s in _ownedSockets)
        {
            try { s.Close(); s.Dispose(); } catch { }
        }
        _ownedSockets.Clear();
    }
}

/// <summary>
/// MoonShine UltraLink v7 Zero-VPN Direct P2P Cross-Network Engine.
/// Completely replaces EasyTier/Wintun/FRP with:
///   - Per-socket IP_UNICAST_IF / IPV6_UNICAST_IF proxy bypass (100% immune to FlClash/Clash TUN!)
///   - Native Public IPv6 simultaneous UDP hole-punching (10-30ms, full ISP upload, 2K 120Hz!)
///   - Multi-STUN IPv4 ICE UDP hole-punching + Symmetric NAT port-prediction spray
///   - AES-256-GCM encrypted multi-broker MQTT signaling & Account PC auto-discovery
///   - Optional pure-UDP stateless UltraRelay fallback (--relay-server)
/// </summary>
public sealed class WanDirectEngine : IDisposable
{
    private const int SIO_UDP_CONNRESET = -1744830452;

    private readonly SettingsStore _settings;
    private readonly Action<string> _log;
    private readonly int _listenUdpPort;
    private readonly object _lifecycleLock = new();
    private readonly SemaphoreSlim _punchGate = new(4, 4);

    private CancellationTokenSource? _cts;
    private Socket? _wanUdp4;
    private Socket? _wanUdp6;
    private readonly List<(Socket Sock, string Ip)> _extraWanUdp6 = new();
    private List<string> _boundAllV6 = new();
    private Socket? _loopUdp4;
    private MultiBrokerSignaling? _signaling;
    private volatile bool _disposed;

    private string _boundPhysV4 = "";
    private int _boundIf4 = -1;
    private string _boundPhysV6 = "";
    private int _boundIf6 = -1;

    private readonly ConcurrentDictionary<string, TaskCompletionSource<IPEndPoint>> _stunWaiters = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<ulong, long> _pendingPunchNonces = new();

    public int ListenUdpPort => _listenUdpPort;
    public bool IsHostRunning { get; private set; }
    public bool IsSignalingConnected => _signaling?.IsAnyConnected ?? false;
    public string SignalingSummary => _signaling?.StatusSummary ?? "未启动";
    public string BoundPhysicalIpv4 => _boundPhysV4;
    public string PublicIpv6 => _boundPhysV6;
    public IReadOnlyList<string> PublicIpv6List => _boundAllV6;
    public string StunPublicIpv4 { get; private set; } = "";
    public int StunPublicPort { get; private set; }
    public string DetectedNatType { get; private set; } = "检测中...";
    public int StunLatencyMs { get; private set; } = -1;
    public bool ProxyBypassActive { get; private set; }
    public string ProxyAdapterName { get; private set; } = "";

    public string StatusBadgeText
    {
        get
        {
            if (!_settings.Current.EnableWanDirect) return "仅局域网";
            if (!IsHostRunning) return "初始化中...";
            bool hasV6 = !string.IsNullOrWhiteSpace(PublicIpv6);
            bool hasV4 = !string.IsNullOrWhiteSpace(StunPublicIpv4);
            string lat = StunLatencyMs > 0 ? $" {StunLatencyMs}ms" : "";
            if (hasV6 && hasV4) return $"⚡ IPv6+IPv4 直连{lat}";
            if (hasV6) return $"⚡ IPv6 直连{lat}";
            if (hasV4) return $"⚡ {DetectedNatType} 直连{lat}";
            return IsSignalingConnected ? "⚡ 信令在线" : "连接信令中...";
        }
    }

    public event Action? StateChanged;
    public event Action? OnHostSocketsRebound;
    public event Action<UltraLinkPeerEndpoint, byte[]>? OnStreamPacketReceived;

    public WanDirectEngine(SettingsStore settings, Action<string> log, int? overrideUdpPort = null)
    {
        _settings = settings;
        _log = log;
        _listenUdpPort = overrideUdpPort ?? UltraLinkProtocol.DefaultUdpPort;
        try { SystemEvents.PowerModeChanged += OnPowerModeChanged; } catch { }
    }

    public void StartHost()
    {
        lock (_lifecycleLock)
        {
            StopHostCore(publishOffline: false);
            _cts = new CancellationTokenSource();
            var ct = _cts.Token;

            SystemIntegrationService.EnsureP2pFirewallRulesSilent();
            ProxyBypassActive = SystemIntegrationService.IsProxyTunAdapterActive(out string proxyName);
            ProxyAdapterName = proxyName;

            BindHostUdpSockets();
            IsHostRunning = true;

            // Start dedicated Highest-priority UDP receive threads so 100% PC CPU load NEVER starves mouse/keyboard/NACK receipt!
            if (_wanUdp4 != null) StartDedicatedUdpReceiver(_wanUdp4, isIpv6: false, isLoopback: false, "MS7-UdpRx4", ct);
            if (_wanUdp6 != null) StartDedicatedUdpReceiver(_wanUdp6, isIpv6: true, isLoopback: false, "MS7-UdpRx6", ct);
            for (int i = 0; i < _extraWanUdp6.Count; i++)
            {
                StartDedicatedUdpReceiver(_extraWanUdp6[i].Sock, isIpv6: true, isLoopback: false, $"MS7-UdpRx6-{i + 1}", ct);
            }
            if (_loopUdp4 != null) StartDedicatedUdpReceiver(_loopUdp4, isIpv6: false, isLoopback: true, "MS7-UdpRxLo", ct);
            OnHostSocketsRebound?.Invoke();

            if (_settings.Current.EnableWanDirect)
            {
                StartSignaling();
                _ = Task.Run(() => MaintenanceLoopAsync(ct), ct);
            }
            else
            {
                DetectedNatType = "已关闭异地直连";
                _log("[UltraLink v7] 异地直连引擎已按设置关闭（仅保留局域网 UDP 47996 极速直连）");
            }

            string bypassTag = ProxyBypassActive ? $" · 已自动旁路 {ProxyAdapterName}" : "";
            string v6Tag = (_wanUdp6 != null && !string.IsNullOrEmpty(_boundPhysV6)) ? $" · IPv6=[{_boundPhysV6}]:{_listenUdpPort}" : "";
            _log($"[UltraLink v7] 零VPN直连引擎已就绪 · IPv4={_boundPhysV4}:{_listenUdpPort}{v6Tag}{bypassTag}");
        }
        StateChanged?.Invoke();
    }

    public void StopHost(bool publishOffline = true)
    {
        lock (_lifecycleLock)
        {
            StopHostCore(publishOffline);
        }
        StateChanged?.Invoke();
    }

    private void StopHostCore(bool publishOffline)
    {
        IsHostRunning = false;
        if (publishOffline && _signaling != null && _signaling.IsAnyConnected)
        {
            try
            {
                Task.Run(async () =>
                {
                    using var offCts = new CancellationTokenSource(450);
                    await PublishPresenceOfflineAsync(offCts.Token).ConfigureAwait(false);
                    await _signaling.DisconnectAllGracefulAsync(220).ConfigureAwait(false);
                }).Wait(700);
            }
            catch { }
        }
        try { _cts?.Cancel(); } catch { }
        try { _signaling?.Dispose(); } catch { }
        _signaling = null;
        CloseHostSockets();
        try { _cts?.Dispose(); } catch { }
        _cts = null;
    }

    private static void BindWithRetry(Socket sock, IPEndPoint ep, int maxAttempts = 12, int delayMs = 150)
    {
        for (int attempt = 0; attempt < maxAttempts; attempt++)
        {
            try
            {
                sock.Bind(ep);
                return;
            }
            catch (SocketException ex) when ((ex.SocketErrorCode == SocketError.AddressAlreadyInUse || ex.SocketErrorCode == SocketError.AccessDenied) && attempt < maxAttempts - 1)
            {
                Thread.Sleep(delayMs);
            }
        }
    }

    private void BindHostUdpSockets()
    {
        CloseHostSockets();
        SystemIntegrationService.DetectPhysicalNetworkInfo(out _boundPhysV4, out _boundIf4, out _boundPhysV6, out _boundIf6);
        var boundV6List = new List<string>();

        // 1. Physical IPv4 UDP socket with IP_UNICAST_IF (bypasses FlClash TUN!) & ExclusiveAddressUse (prevents silent port shadowing!)
        try
        {
            var s4 = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            DisableConnReset(s4);
            s4.ExclusiveAddressUse = true;
            s4.SendBufferSize = 8 * 1024 * 1024;
            s4.ReceiveBufferSize = 4 * 1024 * 1024;
            try { s4.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.TypeOfService, 0x88); } catch { } // DSCP AF41 WMM Video
            if (_boundIf4 > 0) SystemIntegrationService.BindSocketToPhysicalInterface(s4, isIpv6: false, _boundIf4);
            IPAddress bind4 = IPAddress.TryParse(_boundPhysV4, out var p4) ? p4 : IPAddress.Any;
            BindWithRetry(s4, new IPEndPoint(bind4, _listenUdpPort));
            _wanUdp4 = s4;
        }
        catch (Exception ex)
        {
            _log($"[UltraLink v7.2] 绑定 IPv4 UDP:{_listenUdpPort} 异常: {ex.Message}");
        }

        // 2. Physical Global IPv6 UDP sockets with IPV6_UNICAST_IF (bypasses FlClash ::/1 TUN!)
        if (_settings.Current.EnableWanDirect && _settings.Current.EnableIpv6P2p)
        {
            var allV6 = SystemIntegrationService.DetectAllPhysicalGlobalIPv6(4);
            if (!string.IsNullOrWhiteSpace(_boundPhysV6) && !allV6.Contains(_boundPhysV6, StringComparer.OrdinalIgnoreCase))
            {
                allV6.Insert(0, _boundPhysV6);
            }

            foreach (string ip6Str in allV6)
            {
                if (!IPAddress.TryParse(ip6Str, out var p6)) continue;
                bool isPrimary = _wanUdp6 == null;
                if (!isPrimary && _extraWanUdp6.Count >= 2) break;
                try
                {
                    var s6 = new Socket(AddressFamily.InterNetworkV6, SocketType.Dgram, ProtocolType.Udp);
                    DisableConnReset(s6);
                    s6.ExclusiveAddressUse = true;
                    s6.SendBufferSize = 8 * 1024 * 1024;
                    s6.ReceiveBufferSize = 4 * 1024 * 1024;
                    try { s6.SetSocketOption(SocketOptionLevel.IPv6, (SocketOptionName)39, 0x88); } catch { } // IPV6_TCLASS AF41 WMM Video
                    if (_boundIf6 > 0) SystemIntegrationService.BindSocketToPhysicalInterface(s6, isIpv6: true, _boundIf6);
                    BindWithRetry(s6, new IPEndPoint(p6, _listenUdpPort));
                    if (isPrimary)
                    {
                        _wanUdp6 = s6;
                        _boundPhysV6 = ip6Str;
                    }
                    else
                    {
                        _extraWanUdp6.Add((s6, ip6Str));
                    }
                    boundV6List.Add(ip6Str);
                }
                catch (Exception ex)
                {
                    _log($"[UltraLink v7.2] 绑定 IPv6 [{ip6Str}]:{_listenUdpPort} 提示: {ex.Message}");
                }
            }
        }
        _boundAllV6 = boundV6List;

        // 3. Loopback UDP socket (127.0.0.1) for local self-tests & loopback viewer
        try
        {
            if (!string.IsNullOrEmpty(_boundPhysV4) && _boundPhysV4 != "127.0.0.1")
            {
                var sl = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
                DisableConnReset(sl);
                sl.ExclusiveAddressUse = true;
                sl.SendBufferSize = 8 * 1024 * 1024;
                sl.ReceiveBufferSize = 4 * 1024 * 1024;
                BindWithRetry(sl, new IPEndPoint(IPAddress.Loopback, _listenUdpPort));
                _loopUdp4 = sl;
            }
        }
        catch { }
    }

    private void CloseHostSockets()
    {
        try { _wanUdp4?.Close(); _wanUdp4?.Dispose(); } catch { }
        try { _wanUdp6?.Close(); _wanUdp6?.Dispose(); } catch { }
        foreach (var extra in _extraWanUdp6)
        {
            try { extra.Sock.Close(); extra.Sock.Dispose(); } catch { }
        }
        _extraWanUdp6.Clear();
        _boundAllV6 = new List<string>();
        try { _loopUdp4?.Close(); _loopUdp4?.Dispose(); } catch { }
        _wanUdp4 = null;
        _wanUdp6 = null;
        _loopUdp4 = null;
    }

    private void StartSignaling()
    {
        try { _signaling?.Dispose(); } catch { }
        var brokers = _settings.Current.GetSignalingBrokerList();
        string cid = $"ms7h-{RandomNumberGenerator.GetHexString(8).ToLowerInvariant()}";
        _signaling = new MultiBrokerSignaling(
            brokers,
            cid,
            HandleSignalingMessage,
            _log,
            onConnected: broker => _ = Task.Run(() => PublishPresenceOnlineAsync(broker)));

        string devId = _settings.Current.DeviceId;
        string devTopic = SignalingCrypto.DeriveDeviceTopic(devId);
        byte[] devKey = SignalingCrypto.DeriveDeviceKey(devId);

        // Register MQTT Last Will & Testament (LWT) so unexpected power-off / crash / sleep marks PC offline automatically
        string lwtEnc = SignalingCrypto.EncryptBase64(devKey, BuildOfflinePresenceJson(devId));
        _signaling.SetLastWill($"{devTopic}/presence", lwtEnc, retain: true);

        _signaling.AddSubscription($"{devTopic}/req");
        _signaling.AddSubscription($"{devTopic}/ping");
        _signaling.Start();
    }

    private string BuildOnlinePresenceJson(long echoPingTs = 0)
    {
        bool locked = false;
        try { locked = DesktopSwitcher.IsInputDesktopSecure(); } catch { }
        return JsonSerializer.Serialize(new
        {
            st = "online",
            deviceId = _settings.Current.DeviceId,
            hostName = _settings.Current.EffectiveDeviceName,
            @locked = locked,
            lanIp = _boundPhysV4,
            ipv6 = _boundPhysV6,
            ipv6List = _boundAllV6,
            udpPort = _listenUdpPort,
            nat = DetectedNatType,
            ver = AppSettings.AppVersionString,
            pingTs = echoPingTs,
            ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        });
    }

    private static string BuildOfflinePresenceJson(string deviceId)
    {
        return JsonSerializer.Serialize(new
        {
            st = "offline",
            deviceId,
            ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        });
    }

    private async Task PublishPresenceOnlineAsync(MqttSignalingClient? singleBroker = null, CancellationToken ct = default)
    {
        if (_disposed || !IsHostRunning || !_settings.Current.EnableWanDirect) return;
        var sig = _signaling;
        if (sig == null) return;
        try
        {
            string devId = _settings.Current.DeviceId;
            if (string.IsNullOrWhiteSpace(devId)) return;
            string devTopic = SignalingCrypto.DeriveDeviceTopic(devId);
            byte[] devKey = SignalingCrypto.DeriveDeviceKey(devId);
            string enc = SignalingCrypto.EncryptBase64(devKey, BuildOnlinePresenceJson());
            if (singleBroker != null)
            {
                await singleBroker.PublishAsync($"{devTopic}/presence", enc, retain: true, ct).ConfigureAwait(false);
            }
            else
            {
                await sig.PublishAsync($"{devTopic}/presence", enc, retain: true, ct).ConfigureAwait(false);
            }
        }
        catch { }
    }

    private async Task PublishPresenceOfflineAsync(CancellationToken ct = default)
    {
        var sig = _signaling;
        if (sig == null) return;
        try
        {
            string devId = _settings.Current.DeviceId;
            if (string.IsNullOrWhiteSpace(devId)) return;
            string devTopic = SignalingCrypto.DeriveDeviceTopic(devId);
            byte[] devKey = SignalingCrypto.DeriveDeviceKey(devId);
            string enc = SignalingCrypto.EncryptBase64(devKey, BuildOfflinePresenceJson(devId));
            await sig.PublishAsync($"{devTopic}/presence", enc, retain: true, ct).ConfigureAwait(false);
        }
        catch { }
    }

    private void OnPowerModeChanged(object? sender, PowerModeChangedEventArgs e)
    {
        if (_disposed || !IsHostRunning || !_settings.Current.EnableWanDirect) return;
        if (e.Mode == PowerModes.Suspend)
        {
            // Mark PC offline immediately before Windows suspends the NIC
            try
            {
                using var cts = new CancellationTokenSource(350);
                PublishPresenceOfflineAsync(cts.Token).GetAwaiter().GetResult();
            }
            catch { }
        }
        else if (e.Mode == PowerModes.Resume)
        {
            _ = Task.Run(async () =>
            {
                try
                {
                    await Task.Delay(2500).ConfigureAwait(false);
                    if (!_disposed && IsHostRunning) await PublishPresenceOnlineAsync().ConfigureAwait(false);
                }
                catch { }
            });
        }
    }

    private async Task MaintenanceLoopAsync(CancellationToken ct)
    {
        // Immediate STUN probe on startup + publish fresh retained online presence
        await ProbeHostStunAsync(ct).ConfigureAwait(false);
        await PublishPresenceOnlineAsync(null, ct).ConfigureAwait(false);
        StateChanged?.Invoke();

        while (!ct.IsCancellationRequested)
        {
            try
            {
                await Task.Delay(20000, ct).ConfigureAwait(false);

                // Detect physical NIC or proxy status changes
                ProxyBypassActive = SystemIntegrationService.IsProxyTunAdapterActive(out string proxyNow);
                ProxyAdapterName = proxyNow;
                SystemIntegrationService.DetectPhysicalNetworkInfo(out string curV4, out int curIf4, out string curV6, out int curIf6);
                if (!string.Equals(curV4, _boundPhysV4, StringComparison.Ordinal)
                    || curIf4 != _boundIf4
                    || (!string.IsNullOrEmpty(curV6) && !_boundAllV6.Contains(curV6, StringComparer.OrdinalIgnoreCase) && _settings.Current.EnableIpv6P2p))
                {
                    _log($"[UltraLink v7.2] 检测到物理网络变更 ({curV4} / {curV6})，正在平滑重绑直连套接字...");
                    _ = Task.Run(() => StartHost());
                    return;
                }

                // Keep NAT pinhole warm via STUN & refresh retained WAN online presence (timestamp + lock state)
                await ProbeHostStunAsync(ct).ConfigureAwait(false);
                await PublishPresenceOnlineAsync(null, ct).ConfigureAwait(false);
                StateChanged?.Invoke();
            }
            catch (OperationCanceledException) { break; }
            catch { }
        }
    }

    public async Task ProbeHostStunAsync(CancellationToken ct = default)
    {
        var sock = _wanUdp4;
        if (sock == null) return;

        var results = new List<(IPEndPoint Ep, int RttMs)>();
        foreach (var (host, port) in StunHelper.DomesticStunServers)
        {
            if (ct.IsCancellationRequested) break;
            var res = await QueryStunOnSocketAsync(sock, host, port, _boundPhysV4, 1500, ct).ConfigureAwait(false);
            if (res.Ep != null)
            {
                results.Add((res.Ep, res.RttMs));
                if (results.Count >= 2) break;
            }
        }

        if (results.Count > 0)
        {
            string prevEp = $"{StunPublicIpv4}:{StunPublicPort}";
            StunPublicIpv4 = results[0].Ep.Address.ToString();
            StunPublicPort = results[0].Ep.Port;
            StunLatencyMs = results.Min(r => r.RttMs);

            if (results.Count >= 2)
            {
                bool sameIp = results[0].Ep.Address.Equals(results[1].Ep.Address);
                int portDiff = Math.Abs(results[0].Ep.Port - results[1].Ep.Port);
                if (sameIp && portDiff == 0) DetectedNatType = "Cone";
                else if (sameIp && portDiff <= 16) DetectedNatType = "SymmetricSeq";
                else DetectedNatType = "Symmetric";
            }
            else
            {
                DetectedNatType = "Cone";
            }
            string curEp = $"{StunPublicIpv4}:{StunPublicPort}";
            if (!string.Equals(prevEp, curEp, StringComparison.Ordinal))
            {
                _log($"[UltraLink v7] STUN 探测就绪 · IPv4={curEp} ({DetectedNatType}, {StunLatencyMs}ms)");
            }
        }
    }

    private async Task<(IPEndPoint? Ep, int RttMs)> QueryStunOnSocketAsync(
        Socket sock, string stunHost, int stunPort, string physV4, int timeoutMs, CancellationToken ct)
    {
        try
        {
            string ipStr = SystemIntegrationService.ResolveIPv4DirectViaPhysicalNic(stunHost, physV4, 1200);
            if (string.IsNullOrWhiteSpace(ipStr) || !IPAddress.TryParse(ipStr, out var stunIp)) return (null, -1);

            byte[] req = StunHelper.BuildBindingRequest(out byte[] txId);
            string txKey = Convert.ToHexString(txId);
            var tcs = new TaskCompletionSource<IPEndPoint>(TaskCreationOptions.RunContinuationsAsynchronously);
            _stunWaiters[txKey] = tcs;
            try
            {
                var sw = Stopwatch.StartNew();
                sock.SendTo(req, new IPEndPoint(stunIp, stunPort));
                using var waitCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                waitCts.CancelAfter(timeoutMs);
                var ep = await tcs.Task.WaitAsync(waitCts.Token).ConfigureAwait(false);
                sw.Stop();
                return (ep, Math.Max(1, (int)sw.ElapsedMilliseconds));
            }
            finally
            {
                _stunWaiters.TryRemove(txKey, out _);
            }
        }
        catch
        {
            return (null, -1);
        }
    }

    private void HandleSignalingMessage(string topic, string payload)
    {
        if (string.IsNullOrWhiteSpace(payload)) return;

        string devId = _settings.Current.DeviceId;
        string devTopic = SignalingCrypto.DeriveDeviceTopic(devId);
        if (string.Equals(topic, $"{devTopic}/req", StringComparison.Ordinal))
        {
            byte[] devKey = SignalingCrypto.DeriveDeviceKey(devId);
            string? plain = SignalingCrypto.DecryptBase64(devKey, payload);
            if (string.IsNullOrWhiteSpace(plain)) return;
            _ = Task.Run(() => HandlePunchRequestAsync(devTopic, devKey, plain));
        }
        else if (string.Equals(topic, $"{devTopic}/ping", StringComparison.Ordinal))
        {
            // Ultra-lightweight WAN presence probe (zero capture / zero encoder wakeup!)
            byte[] devKey = SignalingCrypto.DeriveDeviceKey(devId);
            string? plain = SignalingCrypto.DecryptBase64(devKey, payload);
            if (string.IsNullOrWhiteSpace(plain)) return;
            _ = Task.Run(() => HandlePresencePingAsync(devTopic, devKey, plain));
        }
    }

    private async Task HandlePresencePingAsync(string devTopic, byte[] devKey, string pingJson)
    {
        try
        {
            if (_disposed || !IsHostRunning || _signaling == null) return;
            using var doc = JsonDocument.Parse(pingJson);
            var r = doc.RootElement;
            string clientId = r.TryGetProperty("clientId", out var cEl) ? (cEl.GetString() ?? "") : "";
            long pingTs = r.TryGetProperty("ts", out var tEl) ? tEl.GetInt64() : 0;
            if (string.IsNullOrWhiteSpace(clientId) || clientId.Length > 48) return;

            string encPong = SignalingCrypto.EncryptBase64(devKey, BuildOnlinePresenceJson(echoPingTs: pingTs));
            await _signaling.PublishAsync($"{devTopic}/pong/{clientId}", encPong, retain: false).ConfigureAwait(false);
        }
        catch { }
    }

    public UltraLinkPeerEndpoint? CreateFreshPeerEndpoint(UltraLinkPeerEndpoint oldPeer)
    {
        Socket? sock = null;
        if (oldPeer.RemoteEndPoint.AddressFamily == AddressFamily.InterNetworkV6)
        {
            try
            {
                if (oldPeer.Socket.LocalEndPoint is IPEndPoint oldLep)
                {
                    string oldIp = oldLep.Address.ToString();
                    lock (_lifecycleLock)
                    {
                        foreach (var extra in _extraWanUdp6)
                        {
                            if (string.Equals(extra.Ip, oldIp, StringComparison.OrdinalIgnoreCase))
                            {
                                sock = extra.Sock;
                                break;
                            }
                        }
                    }
                }
            }
            catch { }
            sock ??= _wanUdp6;
        }
        else if (IPAddress.IsLoopback(oldPeer.RemoteEndPoint.Address) && _loopUdp4 != null)
            sock = _loopUdp4;
        else
            sock = _wanUdp4 ?? _loopUdp4;
        if (sock == null) return null;
        return new UltraLinkPeerEndpoint(sock, oldPeer.RemoteEndPoint, oldPeer.RelayRoomHash, oldPeer.IsWan, oldPeer.RouteTag);
    }

    private bool VerifyPunchAuthProof(string clientId, string nonceHex, long ts, string authProof)
    {
        string devId = _settings.Current.DeviceId;
        if (SignalingCrypto.VerifyAuthProofHex(authProof, _settings.Current.QrAuthToken, "punch", clientId, nonceHex, ts))
            return true;
        if (!string.IsNullOrWhiteSpace(_settings.Current.FixedPassword)
            && SignalingCrypto.VerifyAuthProofHex(authProof, _settings.Current.FixedPassword, "punch", clientId, nonceHex, ts))
            return true;
        if (!string.IsNullOrWhiteSpace(_settings.Current.ConnectPasscode)
            && !_settings.Current.IsTempPasscodeExpired()
            && SignalingCrypto.VerifyAuthProofHex(authProof, _settings.Current.ConnectPasscode, "punch", clientId, nonceHex, ts))
            return true;
        foreach (string dt in _settings.GetActiveDeviceTokenValuesSnapshot())
        {
            if (SignalingCrypto.VerifyAuthProofHex(authProof, dt, "punch", clientId, nonceHex, ts))
                return true;
        }
        // Also support device-id-only proof? No — require real secret so unauthenticated attackers cannot trigger punch spray!
        _ = devId;
        return false;
    }

    private async Task HandlePunchRequestAsync(string devTopic, byte[] devKey, string reqJson)
    {
        if (!_punchGate.Wait(0)) return;
        try
        {
            using var doc = JsonDocument.Parse(reqJson);
            var r = doc.RootElement;
            long ts = r.TryGetProperty("ts", out var tEl) ? tEl.GetInt64() : 0;
            if (Math.Abs(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - ts) > 90_000) return;

            string clientId = r.TryGetProperty("clientId", out var cEl) ? (cEl.GetString() ?? "") : "";
            string nonceHex = r.TryGetProperty("nonce", out var nEl) ? (nEl.GetString() ?? "") : "";
            string authProof = r.TryGetProperty("authProof", out var apEl) ? (apEl.GetString() ?? "") : "";
            if (string.IsNullOrWhiteSpace(clientId) || !ulong.TryParse(nonceHex, System.Globalization.NumberStyles.HexNumber, null, out ulong nonce))
                return;

            bool proofValid = !string.IsNullOrWhiteSpace(authProof) && VerifyPunchAuthProof(clientId, nonceHex, ts, authProof);
            if (!proofValid)
            {
                _log($"[UltraLink v7.2] 已拒绝未通过密码校验的打洞请求 ({clientId})");
                if (_signaling != null)
                {
                    try
                    {
                        string failAck = JsonSerializer.Serialize(new
                        {
                            ok = false,
                            error = "auth_failed",
                            message = "连接密码错误或未填写，请核对电脑端 6 位访问密码",
                            ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
                        });
                        string encFail = SignalingCrypto.EncryptBase64(devKey, failAck);
                        await _signaling.PublishAsync($"{devTopic}/ack/{clientId}", encFail, retain: false).ConfigureAwait(false);
                    }
                    catch { }
                }
                return;
            }

            string clientIpv6 = r.TryGetProperty("ipv6", out var v6El) ? (v6El.GetString() ?? "") : "";
            int clientIpv6Port = r.TryGetProperty("ipv6Port", out var v6pEl) ? v6pEl.GetInt32() : 0;
            var extraV6Eps = new List<IPEndPoint>();
            if (clientIpv6Port is > 0 and <= 65535 && r.TryGetProperty("ipv6List", out var v6ListEl) && v6ListEl.ValueKind == JsonValueKind.Array)
            {
                foreach (var item in v6ListEl.EnumerateArray())
                {
                    if (extraV6Eps.Count >= 4) break;
                    string s = item.GetString() ?? "";
                    if (!string.IsNullOrWhiteSpace(s) && !string.Equals(s, clientIpv6, StringComparison.OrdinalIgnoreCase)
                        && IPAddress.TryParse(s, out var xAddr)
                        && !IPAddress.IsLoopback(xAddr)
                        && !xAddr.IsIPv6Multicast)
                    {
                        extraV6Eps.Add(new IPEndPoint(xAddr, clientIpv6Port));
                    }
                }
            }
            string clientLanIp = r.TryGetProperty("lanIp", out var clEl) ? (clEl.GetString() ?? "") : "";
            int clientLanPort = r.TryGetProperty("lanPort", out var clpEl) ? clpEl.GetInt32() : 0;
            IPEndPoint? peerLanEp = null;
            if (clientLanPort is > 0 and <= 65535
                && IPAddress.TryParse(clientLanIp, out var lanAddr)
                && lanAddr.AddressFamily == AddressFamily.InterNetwork
                && IsPrivateLanAddress(lanAddr)
                && !IPAddress.IsLoopback(lanAddr))
            {
                peerLanEp = new IPEndPoint(lanAddr, clientLanPort);
            }
            string clientStunV4 = r.TryGetProperty("stunIpv4", out var v4El) ? (v4El.GetString() ?? "") : "";
            string clientStunV4Alt = r.TryGetProperty("stunIpv4Alt", out var v4AltEl) ? (v4AltEl.GetString() ?? "") : "";
            string clientNat = r.TryGetProperty("natType", out var ntEl) ? (ntEl.GetString() ?? "") : "";
            string clientRelay = r.TryGetProperty("relayAddr", out var rlEl) ? (rlEl.GetString() ?? "") : "";

            _pendingPunchNonces[nonce] = Environment.TickCount64;

            // Ensure fresh STUN mapping if we haven't probed yet
            if (string.IsNullOrEmpty(StunPublicIpv4))
            {
                await ProbeHostStunAsync().ConfigureAwait(false);
            }

            string effectiveRelay = _settings.Current.UseCustomUdpRelay && !string.IsNullOrWhiteSpace(_settings.Current.CustomUdpRelayAddr)
                ? _settings.Current.CustomUdpRelayAddr.Trim()
                : clientRelay;

            string effectiveHostRelayToken = (proofValid && _settings.Current.UseCustomUdpRelay)
                ? (_settings.Current.CustomUdpRelayToken ?? "")
                : "";
            string ackJson = JsonSerializer.Serialize(new
            {
                deviceId = _settings.Current.DeviceId,
                hostName = _settings.Current.EffectiveDeviceName,
                nonce = nonceHex,
                lanIp = _boundPhysV4,
                ipv6 = _boundPhysV6,
                ipv6List = _boundAllV6,
                udpPort = _listenUdpPort,
                stunIpv4 = !string.IsNullOrEmpty(StunPublicIpv4) ? $"{StunPublicIpv4}:{StunPublicPort}" : "",
                natType = DetectedNatType,
                relayAddr = effectiveRelay,
                relayToken = effectiveHostRelayToken,
                secProto = 3,
                ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
            });
            string encAck = SignalingCrypto.EncryptBase64(devKey, ackJson);
            if (_signaling != null)
            {
                bool ackSent = await _signaling.PublishAsync($"{devTopic}/ack/{clientId}", encAck, retain: false).ConfigureAwait(false);
                if (!ackSent)
                {
                    _log($"[UltraLink v7.2] 警告：信令节点未连接，打洞应答未能发出 ({clientId})");
                }
            }

            string lanTag = peerLanEp != null ? $" · LAN={clientLanIp}:{clientLanPort}" : "";
            _log($"[UltraLink v7.2] 收到异地直连打洞请求 ({clientId}) · 对端 IPv6={clientIpv6}:{clientIpv6Port} · IPv4={clientStunV4} ({clientNat}){lanTag}");

            // Launch bilateral UDP hole-punching burst to ALL peer candidates in parallel!
            byte[] punchV6 = UltraLinkProtocol.BuildPunchPacket(isAck: false, nonce, Environment.TickCount64, 0x00000006u);
            byte[] punchV4 = UltraLinkProtocol.BuildPunchPacket(isAck: false, nonce, Environment.TickCount64, 0x00000004u);

            IPEndPoint? peerV6Ep = (!string.IsNullOrWhiteSpace(clientIpv6) && clientIpv6Port > 0 && IPAddress.TryParse(clientIpv6, out var v6Addr))
                ? new IPEndPoint(v6Addr, clientIpv6Port) : null;
            IPEndPoint? peerV4Ep = TryParseHostPort(clientStunV4, out var v4Addr, out int v4Port)
                ? new IPEndPoint(v4Addr!, v4Port) : null;
            IPEndPoint? peerV4AltEp = (!string.IsNullOrWhiteSpace(clientStunV4Alt) && !string.Equals(clientStunV4Alt, clientStunV4, StringComparison.Ordinal)
                && TryParseHostPort(clientStunV4Alt, out var v4AltAddr, out int v4AltPort))
                ? new IPEndPoint(v4AltAddr!, v4AltPort) : null;
            IPEndPoint? relayEp = (!string.IsNullOrWhiteSpace(effectiveRelay) && TryResolveHostPort(effectiveRelay, _boundPhysV4, out var rAddr, out int rPort))
                ? new IPEndPoint(rAddr!, rPort) : null;
            byte[]? relayRoom = relayEp != null ? UltraLinkProtocol.ComputeRelayRoomHash(nonce, effectiveHostRelayToken) : null;

            bool sprayPorts = clientNat.Contains("Symmetric", StringComparison.OrdinalIgnoreCase);

            // Punch for ~6.3 seconds (115 x 55ms) so PC fully overlaps Android's punch window even after 600ms+ MQTT RTT!
            for (int round = 0; round < 115; round++)
            {
                if (_disposed || !IsHostRunning) break;
                if (!_pendingPunchNonces.ContainsKey(nonce)) break; // Punch succeeded and cleared!

                // Re-publish ACK with fresh AES-GCM IV at ~0.77s & ~2.0s if peer hasn't punched back yet
                // (protects against single-broker hiccups or late second-broker SUBACK on mobile networks)
                if ((round == 14 || round == 36) && _signaling != null)
                {
                    try
                    {
                        string freshEncAck = SignalingCrypto.EncryptBase64(devKey, ackJson);
                        _ = _signaling.PublishAsync($"{devTopic}/ack/{clientId}", freshEncAck, retain: false);
                    }
                    catch { }
                }

                if (_wanUdp6 != null)
                {
                    if (peerV6Ep != null)
                    {
                        try { _wanUdp6.SendTo(punchV6, peerV6Ep); } catch { }
                    }
                    foreach (var xv6 in extraV6Eps)
                    {
                        try { _wanUdp6.SendTo(punchV6, xv6); } catch { }
                    }
                }
                if (peerV6Ep != null && (round % 4 == 0))
                {
                    List<(Socket Sock, string Ip)> extraSnapshot;
                    lock (_lifecycleLock) extraSnapshot = _extraWanUdp6.ToList();
                    foreach (var extra in extraSnapshot)
                    {
                        try { extra.Sock.SendTo(punchV6, peerV6Ep); } catch { }
                    }
                }
                if (_wanUdp4 != null)
                {
                    if (peerLanEp != null)
                    {
                        try { _wanUdp4.SendTo(punchV4, peerLanEp); } catch { }
                    }
                    if (peerV4Ep != null)
                    {
                        try { _wanUdp4.SendTo(punchV4, peerV4Ep); } catch { }
                        if (sprayPorts)
                        {
                            // Continuous wide port-prediction burst (±1..±48) across full punch window for carrier Symmetric NAT
                            int d1 = ((round * 2) % 48) + 1;
                            int d2 = ((round * 2 + 1) % 48) + 1;
                            foreach (int delta in new[] { d1, d2 })
                            {
                                if (peerV4Ep.Port + delta <= 65535)
                                    try { _wanUdp4.SendTo(punchV4, new IPEndPoint(peerV4Ep.Address, peerV4Ep.Port + delta)); } catch { }
                                if (peerV4Ep.Port - delta >= 1024)
                                    try { _wanUdp4.SendTo(punchV4, new IPEndPoint(peerV4Ep.Address, peerV4Ep.Port - delta)); } catch { }
                            }
                        }
                    }
                    if (peerV4AltEp != null)
                    {
                        try { _wanUdp4.SendTo(punchV4, peerV4AltEp); } catch { }
                        if (sprayPorts)
                        {
                            int delta = (round % 48) + 1;
                            if (peerV4AltEp.Port + delta <= 65535)
                                try { _wanUdp4.SendTo(punchV4, new IPEndPoint(peerV4AltEp.Address, peerV4AltEp.Port + delta)); } catch { }
                            if (peerV4AltEp.Port - delta >= 1024)
                                try { _wanUdp4.SendTo(punchV4, new IPEndPoint(peerV4AltEp.Address, peerV4AltEp.Port - delta)); } catch { }
                        }
                    }
                }
                if (relayEp != null && relayRoom != null && _wanUdp4 != null && round >= 6 && (round % 3 == 0))
                {
                    try
                    {
                        byte[] wrapped = UltraLinkProtocol.WrapRelayPacket(relayRoom, punchV4);
                        _wanUdp4.SendTo(wrapped, relayEp);
                    }
                    catch { }
                }
                await Task.Delay(55).ConfigureAwait(false);
            }
            if (_pendingPunchNonces.TryRemove(nonce, out _))
            {
                _log($"[UltraLink v7.2] 打洞窗口结束未收到对端回包 ({clientId}) · IPv6={clientIpv6}:{clientIpv6Port} · IPv4={clientStunV4} · LAN={clientLanIp}:{clientLanPort}");
            }
        }
        catch { }
        finally
        {
            _punchGate.Release();
        }
    }

    private void StartDedicatedUdpReceiver(Socket sock, bool isIpv6, bool isLoopback, string name, CancellationToken ct)
    {
        var t = new Thread(() => ReceiveLoopSync(sock, isIpv6, isLoopback, ct))
        {
            IsBackground = true,
            Priority = ThreadPriority.Highest,
            Name = name
        };
        t.Start();
    }

    private void ReceiveLoopSync(Socket sock, bool isIpv6, bool isLoopback, CancellationToken ct)
    {
        byte[] buf = new byte[65536];
        EndPoint remoteEp = isIpv6 ? new IPEndPoint(IPAddress.IPv6Any, 0) : new IPEndPoint(IPAddress.Any, 0);

        while (!ct.IsCancellationRequested && !_disposed)
        {
            try
            {
                EndPoint ep = remoteEp;
                int len = sock.ReceiveFrom(buf, SocketFlags.None, ref ep);
                if (len < 4) continue;

                // 1. STUN Binding Response?
                if (!isLoopback && StunHelper.IsStunResponse(buf.AsSpan(0, len)))
                {
                    if (StunHelper.TryParseBindingResponse(buf.AsSpan(0, len), out var mapped, out byte[] txId) && mapped != null)
                    {
                        string key = Convert.ToHexString(txId);
                        if (_stunWaiters.TryRemove(key, out var tcs)) tcs.TrySetResult(mapped);
                    }
                    continue;
                }

                HandleReceivedHostDatagram(sock, isIpv6, isLoopback, (IPEndPoint)ep, buf, len);
            }
            catch (ObjectDisposedException) { break; }
            catch (SocketException)
            {
                if (ct.IsCancellationRequested || _disposed) break;
            }
            catch { }
        }
    }

    private void HandleReceivedHostDatagram(Socket sock, bool isIpv6, bool isLoopback, IPEndPoint remoteEp, byte[] buf, int len)
    {
        ReadOnlySpan<byte> pktSpan = buf.AsSpan(0, len);
        byte[]? relayRoom = null;
        uint magic = UltraLinkProtocol.ReadMagic(pktSpan);

        if (magic == UltraLinkProtocol.MAGIC_RELAY && len >= 24)
        {
            relayRoom = pktSpan.Slice(4, 16).ToArray();
            pktSpan = pktSpan.Slice(20);
            magic = UltraLinkProtocol.ReadMagic(pktSpan);
        }

        if (magic == UltraLinkProtocol.MAGIC_PUNCH && pktSpan.Length >= 24)
        {
            ulong nonce = BinaryPrimitives.ReadUInt64BigEndian(pktSpan.Slice(4, 8));
            long clientTs = BinaryPrimitives.ReadInt64BigEndian(pktSpan.Slice(12, 8));
            uint tag = BinaryPrimitives.ReadUInt32BigEndian(pktSpan.Slice(20, 4));
            byte[] ack = UltraLinkProtocol.BuildPunchPacket(isAck: true, nonce, clientTs, tag);
            if (relayRoom != null)
            {
                byte[] wrapped = UltraLinkProtocol.WrapRelayPacket(relayRoom, ack);
                try { sock.SendTo(wrapped, remoteEp); } catch { }
            }
            else
            {
                try { sock.SendTo(ack, remoteEp); } catch { }
            }
            if (_pendingPunchNonces.TryRemove(nonce, out _) && !isLoopback)
            {
                if (!IsPrivateLanAddress(remoteEp.Address))
                {
                    string rTag = relayRoom != null ? "UDP 中继" : (isIpv6 ? "IPv6 P2P" : "IPv4 P2P");
                    _log($"[UltraLink v7.2] 异地打洞成功！已连通对端 {remoteEp} ({rTag})");
                }
                else
                {
                    _log($"[UltraLink v7.2] 异地信令打洞转局域网直连成功！已连通对端 {remoteEp} (LAN UDP)");
                }
            }
            return;
        }

        if (magic == UltraLinkProtocol.MAGIC_PUNCH_ACK && pktSpan.Length >= 24)
        {
            ulong nonce = BinaryPrimitives.ReadUInt64BigEndian(pktSpan.Slice(4, 8));
            if (_pendingPunchNonces.TryRemove(nonce, out _) && !isLoopback)
            {
                if (!IsPrivateLanAddress(remoteEp.Address))
                {
                    string rTag = relayRoom != null ? "UDP 中继" : (isIpv6 ? "IPv6 P2P" : "IPv4 P2P");
                    _log($"[UltraLink v7.2] 异地打洞确认成功！已连通对端 {remoteEp} ({rTag})");
                }
                else
                {
                    _log($"[UltraLink v7.2] 异地信令打洞转局域网直连成功！已连通对端 {remoteEp} (LAN UDP)");
                }
            }
            return;
        }

        bool isWan = !isLoopback && !IsPrivateLanAddress(remoteEp.Address);
        if (isWan && !_settings.Current.EnableWanDirect) return;
        string routeTag = relayRoom != null ? "UDP Relay" : (isIpv6 ? "IPv6 P2P" : (isWan ? "IPv4 P2P" : "LAN UDP"));
        byte[] copy = pktSpan.ToArray();
        var peer = new UltraLinkPeerEndpoint(sock, remoteEp, relayRoom, isWan, routeTag);
        OnStreamPacketReceived?.Invoke(peer, copy);
    }

    // ==================== CLIENT-SIDE DIRECT PUNCHING (PC-to-PC & Self-Test) ====================

    public async Task<UltraLinkClientTransport> PunchToRemoteDeviceAsync(
        string? remoteDeviceId,
        string? knownLanIp,
        string? knownIpv6,
        int targetUdpPort = UltraLinkProtocol.DefaultUdpPort,
        string? customRelay = null,
        string? authSecret = null,
        CancellationToken ct = default)
    {
        var ownedSockets = new List<Socket>();
        SystemIntegrationService.DetectPhysicalNetworkInfo(out string physV4, out int if4, out string physV6, out int if6);

        var udp4 = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
        DisableConnReset(udp4);
        udp4.SendBufferSize = 4 * 1024 * 1024;
        udp4.ReceiveBufferSize = 8 * 1024 * 1024;
        bool isLoopTarget = string.Equals(knownLanIp?.Trim(), "127.0.0.1", StringComparison.Ordinal);
        if (!isLoopTarget && if4 > 0) SystemIntegrationService.BindSocketToPhysicalInterface(udp4, isIpv6: false, if4);
        udp4.Bind(new IPEndPoint(isLoopTarget ? IPAddress.Loopback : (IPAddress.TryParse(physV4, out var b4) ? b4 : IPAddress.Any), 0));
        ownedSockets.Add(udp4);

        Socket? udp6 = null;
        if (!isLoopTarget && IPAddress.TryParse(physV6, out var b6))
        {
            try
            {
                udp6 = new Socket(AddressFamily.InterNetworkV6, SocketType.Dgram, ProtocolType.Udp);
                DisableConnReset(udp6);
                udp6.SendBufferSize = 4 * 1024 * 1024;
                udp6.ReceiveBufferSize = 8 * 1024 * 1024;
                if (if6 > 0) SystemIntegrationService.BindSocketToPhysicalInterface(udp6, isIpv6: true, if6);
                udp6.Bind(new IPEndPoint(b6, 0));
                ownedSockets.Add(udp6);
            }
            catch { udp6 = null; }
        }

        byte[] nonceBytes = RandomNumberGenerator.GetBytes(8);
        ulong nonce = BinaryPrimitives.ReadUInt64BigEndian(nonceBytes) | 1UL;
        string nonceHex = nonce.ToString("x16");

        try
        {
            // Fast Path 1: Direct LAN / Loopback UDP probe (280ms)
            if (!string.IsNullOrWhiteSpace(knownLanIp) && IPAddress.TryParse(knownLanIp.Trim(), out var lanAddr))
            {
                var lanEp = new IPEndPoint(lanAddr, targetUdpPort);
                var lanRes = await TryDirectUdpPunchAsync(udp4, lanEp, nonce, null, 350, ct).ConfigureAwait(false);
                if (lanRes.Ok)
                {
                    return new UltraLinkClientTransport(udp4, lanEp, null, isWan: false, "LAN UDP", lanRes.RttMs, ownedSockets);
                }
            }

            // Fast Path 2: Known Direct IPv6 probe (350ms)
            if (udp6 != null && !string.IsNullOrWhiteSpace(knownIpv6) && IPAddress.TryParse(knownIpv6.Trim('[', ']'), out var v6Addr))
            {
                var v6Ep = new IPEndPoint(v6Addr, targetUdpPort);
                var v6Res = await TryDirectUdpPunchAsync(udp6, v6Ep, nonce, null, 400, ct).ConfigureAwait(false);
                if (v6Res.Ok)
                {
                    return new UltraLinkClientTransport(udp6, v6Ep, null, isWan: true, "IPv6 P2P", v6Res.RttMs, ownedSockets);
                }
            }

            string cleanId = new string((remoteDeviceId ?? "").Where(char.IsDigit).ToArray());
            if (cleanId.Length != 9)
                throw new InvalidOperationException("局域网主机不可达，且未提供有效的 9 位设备码进行异地直连");

            // Step 3: Probe own STUN on udp4 + bilateral encrypted MQTT signaling punch!
            var stunRes = await ProbeStandaloneStunAsync(udp4, physV4, ct).ConfigureAwait(false);
            string myStun = stunRes.Ep != null ? $"{stunRes.Ep.Address}:{stunRes.Ep.Port}" : "";
            int myV6Port = udp6?.LocalEndPoint is IPEndPoint lep6 ? lep6.Port : 0;

            string devTopic = SignalingCrypto.DeriveDeviceTopic(cleanId);
            byte[] devKey = SignalingCrypto.DeriveDeviceKey(cleanId);
            string clientId = $"pc-{Random.Shared.Next(100000, 999999)}";
            var ackTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);

            using var sig = new MultiBrokerSignaling(
                _settings.Current.GetSignalingBrokerList(),
                $"ms7c-{clientId}",
                (topic, payload) =>
                {
                    if (string.Equals(topic, $"{devTopic}/ack/{clientId}", StringComparison.Ordinal))
                    {
                        string? dec = SignalingCrypto.DecryptBase64(devKey, payload);
                        if (!string.IsNullOrWhiteSpace(dec)) ackTcs.TrySetResult(dec);
                    }
                });
            sig.AddSubscription($"{devTopic}/ack/{clientId}");
            sig.Start();

            // Wait up to 4s for any signaling broker to connect
            long sigWaitStart = Environment.TickCount64;
            while (!sig.IsAnyConnected && Environment.TickCount64 - sigWaitStart < 4000 && !ct.IsCancellationRequested)
            {
                await Task.Delay(80, ct).ConfigureAwait(false);
            }
            if (!sig.IsAnyConnected)
                throw new TimeoutException("无法连接到异地直连信令节点，请检查网络连接");

            string effectiveRelay = !string.IsNullOrWhiteSpace(customRelay)
                ? customRelay.Trim()
                : (_settings.Current.UseCustomUdpRelay ? _settings.Current.CustomUdpRelayAddr.Trim() : "");

            long reqTs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            string cleanAuth = (authSecret ?? "").Trim();
            string punchProof = !string.IsNullOrEmpty(cleanAuth)
                ? SignalingCrypto.ComputeAuthProofHex(cleanAuth, "punch", clientId, nonceHex, reqTs)
                : "";
            string reqJson = JsonSerializer.Serialize(new
            {
                clientId,
                nonce = nonceHex,
                ipv6 = physV6,
                ipv6Port = myV6Port,
                stunIpv4 = myStun,
                natType = stunRes.NatType,
                relayAddr = effectiveRelay,
                authProof = punchProof,
                ts = reqTs
            });
            string encReq = SignalingCrypto.EncryptBase64(devKey, reqJson);
            await sig.PublishAsync($"{devTopic}/req", encReq, retain: false, ct).ConfigureAwait(false);

            string ackJson;
            try
            {
                using var ackCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                ackCts.CancelAfter(6000);
                ackJson = await ackTcs.Task.WaitAsync(ackCts.Token).ConfigureAwait(false);
            }
            catch
            {
                throw new TimeoutException($"未收到电脑 {cleanId} 的在线响应（请确认对方已运行NovaLink v7.0 且开启异地直连）");
            }

            using var doc = JsonDocument.Parse(ackJson);
            var r = doc.RootElement;
            if (r.TryGetProperty("ok", out var okEl) && okEl.ValueKind == JsonValueKind.False)
            {
                string errMsg = r.TryGetProperty("message", out var msgEl) ? (msgEl.GetString() ?? "") : "";
                if (string.IsNullOrWhiteSpace(errMsg)) errMsg = "访问密码错误或对方已拒绝远程连接";
                throw new UnauthorizedAccessException(errMsg);
            }
            string hostLan = r.TryGetProperty("lanIp", out var hl) ? (hl.GetString() ?? "") : "";
            string hostV6 = r.TryGetProperty("ipv6", out var hv6) ? (hv6.GetString() ?? "") : "";
            int hostUdpPort = r.TryGetProperty("udpPort", out var hup) ? hup.GetInt32() : targetUdpPort;
            string hostStun = r.TryGetProperty("stunIpv4", out var hst) ? (hst.GetString() ?? "") : "";
            string hostRelay = r.TryGetProperty("relayAddr", out var hrl) ? (hrl.GetString() ?? "") : effectiveRelay;
            string ackRelayToken = r.TryGetProperty("relayToken", out var hrt) ? (hrt.GetString() ?? "") : "";
            string effRelayToken = !string.IsNullOrEmpty(ackRelayToken)
                ? ackRelayToken
                : (_settings.Current.UseCustomUdpRelay ? (_settings.Current.CustomUdpRelayToken ?? "") : "");

            // Step 4: Race all candidates in parallel with ONE receiver per socket (zero ReceiveFromAsync contention!)
            var winnerTcs = new TaskCompletionSource<UltraLinkClientTransport>(TaskCreationOptions.RunContinuationsAsynchronously);
            using var raceCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            raceCts.CancelAfter(5500);

            IPEndPoint? relayEp = null;
            byte[]? relayRoom = null;
            if (!string.IsNullOrWhiteSpace(hostRelay) && TryResolveHostPort(hostRelay, physV4, out var rlAddr, out int rlPort))
            {
                relayEp = new IPEndPoint(rlAddr!, rlPort);
                relayRoom = UltraLinkProtocol.ComputeRelayRoomHash(nonce, effRelayToken);
            }

            Task RunSocketRaceReceiverAsync(Socket s, bool isV6) => Task.Run(async () =>
            {
                byte[] buf = new byte[2048];
                EndPoint any = isV6 ? new IPEndPoint(IPAddress.IPv6Any, 0) : new IPEndPoint(IPAddress.Any, 0);
                while (!raceCts.Token.IsCancellationRequested)
                {
                    try
                    {
                        var res = await s.ReceiveFromAsync(buf, SocketFlags.None, any, raceCts.Token).ConfigureAwait(false);
                        int off = 0, len = res.ReceivedBytes;
                        bool isRelayed = false;
                        if (len >= 24 && BinaryPrimitives.ReadUInt32BigEndian(buf) == UltraLinkProtocol.MAGIC_RELAY)
                        {
                            off = 20; len -= 20;
                            isRelayed = true;
                        }
                        if (len < 24) continue;
                        uint magic = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(off, 4));
                        if (magic == UltraLinkProtocol.MAGIC_PUNCH_ACK || magic == UltraLinkProtocol.MAGIC_PUNCH)
                        {
                            ulong rxNonce = BinaryPrimitives.ReadUInt64BigEndian(buf.AsSpan(off + 4, 8));
                            if (rxNonce == nonce)
                            {
                                long sentTs = BinaryPrimitives.ReadInt64BigEndian(buf.AsSpan(off + 12, 8));
                                int rtt = magic == UltraLinkProtocol.MAGIC_PUNCH_ACK
                                    ? Math.Clamp((int)(Environment.TickCount64 - sentTs), 1, 999)
                                    : 15;
                                var from = (IPEndPoint)res.RemoteEndPoint;
                                byte[]? winRelay = isRelayed ? relayRoom : null;
                                if (magic == UltraLinkProtocol.MAGIC_PUNCH)
                                {
                                    byte[] ack = UltraLinkProtocol.BuildPunchPacket(true, nonce, sentTs, 0);
                                    byte[] wire = winRelay != null ? UltraLinkProtocol.WrapRelayPacket(winRelay, ack) : ack;
                                    try { s.SendTo(wire, from); } catch { }
                                }
                                bool isLan = !isV6 && !isRelayed && !string.IsNullOrEmpty(hostLan)
                                    && string.Equals(from.Address.ToString(), hostLan, StringComparison.OrdinalIgnoreCase);
                                bool wan = !isLan;
                                string tag = isV6 ? "IPv6 P2P" : (isRelayed ? "UDP Relay" : (isLan ? "LAN UDP" : "IPv4 P2P"));
                                var peerEp = (isRelayed && relayEp != null) ? relayEp : from;
                                // IMPORTANT: Do NOT cancel raceCts synchronously here! WaitAsync(raceCts.Token) would
                                // fire its synchronous cancellation callback before RunContinuationsAsynchronously
                                // delivers winnerTcs's result. The awaiter below cancels raceCts immediately upon waking.
                                winnerTcs.TrySetResult(new UltraLinkClientTransport(s, peerEp, winRelay, wan, tag, rtt, new List<Socket> { s }));
                                return;
                            }
                        }
                    }
                    catch { break; }
                }
            }, CancellationToken.None);

            void LaunchSender(Socket s, IPEndPoint ep, byte[]? rHash, int delayMs = 0)
            {
                _ = Task.Run(async () =>
                {
                    if (delayMs > 0)
                    {
                        try { await Task.Delay(delayMs, raceCts.Token).ConfigureAwait(false); } catch { return; }
                    }
                    for (int i = 0; i < 40 && !raceCts.Token.IsCancellationRequested; i++)
                    {
                        byte[] pkt = UltraLinkProtocol.BuildPunchPacket(false, nonce, Environment.TickCount64, 0);
                        byte[] wire = rHash != null ? UltraLinkProtocol.WrapRelayPacket(rHash, pkt) : pkt;
                        try { s.SendTo(wire, ep); } catch { }
                        try { await Task.Delay(55, raceCts.Token).ConfigureAwait(false); } catch { break; }
                    }
                }, CancellationToken.None);
            }

            var rxTasks = new List<Task> { RunSocketRaceReceiverAsync(udp4, isV6: false) };
            if (udp6 != null) rxTasks.Add(RunSocketRaceReceiverAsync(udp6, isV6: true));

            if (IPAddress.TryParse(hostLan, out var hlAddr))
                LaunchSender(udp4, new IPEndPoint(hlAddr, hostUdpPort), null);
            if (udp6 != null && IPAddress.TryParse(hostV6, out var hv6Addr))
                LaunchSender(udp6, new IPEndPoint(hv6Addr, hostUdpPort), null);
            if (TryParseHostPort(hostStun, out var hsAddr, out int hsPort))
                LaunchSender(udp4, new IPEndPoint(hsAddr!, hsPort), null);
            if (relayEp != null && relayRoom != null)
                LaunchSender(udp4, relayEp, relayRoom, delayMs: 2200);

            try
            {
                UltraLinkClientTransport winner;
                try
                {
                    winner = await winnerTcs.Task.WaitAsync(raceCts.Token).ConfigureAwait(false);
                }
                catch when (winnerTcs.Task.IsCompletedSuccessfully)
                {
                    winner = winnerTcs.Task.Result;
                }
                try { raceCts.Cancel(); } catch { }
                try { await Task.WhenAll(rxTasks).WaitAsync(TimeSpan.FromMilliseconds(200)).ConfigureAwait(false); } catch { }
                foreach (var s in ownedSockets)
                {
                    if (!ReferenceEquals(s, winner.Socket)) { try { s.Close(); s.Dispose(); } catch { } }
                }
                return winner;
            }
            catch
            {
                try { raceCts.Cancel(); } catch { }
                throw new TimeoutException("双端直连打洞超时（双方可能均为严格对称型 NAT 且未开启 IPv6，可在设置中填写自建极速 UDP 中继）");
            }
        }
        catch
        {
            foreach (var s in ownedSockets) { try { s.Close(); s.Dispose(); } catch { } }
            throw;
        }
    }

    private static async Task<(bool Ok, int RttMs)> TryDirectUdpPunchAsync(
        Socket sock, IPEndPoint targetEp, ulong nonce, byte[]? relayRoom, int timeoutMs, CancellationToken ct)
    {
        using var localCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        localCts.CancelAfter(timeoutMs);

        var recvTask = Task.Run(async () =>
        {
            byte[] buf = new byte[2048];
            EndPoint any = sock.AddressFamily == AddressFamily.InterNetworkV6
                ? new IPEndPoint(IPAddress.IPv6Any, 0) : new IPEndPoint(IPAddress.Any, 0);
            while (!localCts.Token.IsCancellationRequested)
            {
                try
                {
                    var res = await sock.ReceiveFromAsync(buf, SocketFlags.None, any, localCts.Token).ConfigureAwait(false);
                    int off = 0, len = res.ReceivedBytes;
                    if (len >= 24 && BinaryPrimitives.ReadUInt32BigEndian(buf) == UltraLinkProtocol.MAGIC_RELAY)
                    {
                        off = 20; len -= 20;
                    }
                    if (len >= 24)
                    {
                        uint magic = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(off, 4));
                        if (magic == UltraLinkProtocol.MAGIC_PUNCH_ACK || magic == UltraLinkProtocol.MAGIC_PUNCH)
                        {
                            ulong rxNonce = BinaryPrimitives.ReadUInt64BigEndian(buf.AsSpan(off + 4, 8));
                            if (rxNonce == nonce)
                            {
                                long sentTs = BinaryPrimitives.ReadInt64BigEndian(buf.AsSpan(off + 12, 8));
                                int rtt = magic == UltraLinkProtocol.MAGIC_PUNCH_ACK
                                    ? Math.Clamp((int)(Environment.TickCount64 - sentTs), 1, 999)
                                    : 15;
                                if (magic == UltraLinkProtocol.MAGIC_PUNCH)
                                {
                                    byte[] ack = UltraLinkProtocol.BuildPunchPacket(true, nonce, sentTs, 0);
                                    byte[] wire = relayRoom != null ? UltraLinkProtocol.WrapRelayPacket(relayRoom, ack) : ack;
                                    try { sock.SendTo(wire, targetEp); } catch { }
                                }
                                return (true, rtt);
                            }
                        }
                    }
                }
                catch { break; }
            }
            return (false, -1);
        }, localCts.Token);

        for (int i = 0; i < 40 && !localCts.Token.IsCancellationRequested && !recvTask.IsCompleted; i++)
        {
            byte[] pkt = UltraLinkProtocol.BuildPunchPacket(false, nonce, Environment.TickCount64, 0);
            byte[] wire = relayRoom != null ? UltraLinkProtocol.WrapRelayPacket(relayRoom, pkt) : pkt;
            try { sock.SendTo(wire, targetEp); } catch { }
            try { await Task.Delay(55, localCts.Token).ConfigureAwait(false); } catch { break; }
        }

        return await recvTask.ConfigureAwait(false);
    }

    private static async Task<(IPEndPoint? Ep, string NatType)> ProbeStandaloneStunAsync(Socket udp4, string physV4, CancellationToken ct)
    {
        var results = new List<IPEndPoint>();
        byte[] buf = new byte[512];
        EndPoint any = new IPEndPoint(IPAddress.Any, 0);
        foreach (var (host, port) in StunHelper.DomesticStunServers)
        {
            if (ct.IsCancellationRequested) break;
            try
            {
                string ipStr = SystemIntegrationService.ResolveIPv4DirectViaPhysicalNic(host, physV4, 1000);
                if (!IPAddress.TryParse(ipStr, out var ip)) continue;
                byte[] req = StunHelper.BuildBindingRequest(out byte[] txId);
                udp4.SendTo(req, new IPEndPoint(ip, port));
                using var c = CancellationTokenSource.CreateLinkedTokenSource(ct);
                c.CancelAfter(1200);
                while (!c.Token.IsCancellationRequested)
                {
                    var r = await udp4.ReceiveFromAsync(buf, SocketFlags.None, any, c.Token).ConfigureAwait(false);
                    if (StunHelper.TryParseBindingResponse(buf.AsSpan(0, r.ReceivedBytes), out var ep, out byte[] rxTx)
                        && ep != null
                        && rxTx.AsSpan().SequenceEqual(txId))
                    {
                        results.Add(ep);
                        break;
                    }
                }
                if (results.Count >= 2) break;
            }
            catch { }
        }
        if (results.Count == 0) return (null, "Unknown");
        if (results.Count >= 2)
        {
            int diff = Math.Abs(results[0].Port - results[1].Port);
            string nat = diff == 0 ? "Cone" : (diff <= 16 ? "SymmetricSeq" : "Symmetric");
            return (results[0], nat);
        }
        return (results[0], "Cone");
    }

    // ==================== BUILT-IN STATELESS PURE-UDP RELAY SERVER (--relay-server) ====================

    public static async Task RunRelayServerAsync(int port = UltraLinkProtocol.DefaultRelayPort, CancellationToken ct = default)
    {
        using var sock = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
        DisableConnReset(sock);
        sock.SendBufferSize = 8 * 1024 * 1024;
        sock.ReceiveBufferSize = 8 * 1024 * 1024;
        sock.Bind(new IPEndPoint(IPAddress.Any, port));

        Console.WriteLine($"[MoonShine UltraRelay v7] Stateless Pure-UDP Relay listening on 0.0.0.0:{port}");
        var rooms = new ConcurrentDictionary<string, (IPEndPoint? A, IPEndPoint? B, long LastMs)>(StringComparer.Ordinal);
        byte[] buf = new byte[65536];
        EndPoint any = new IPEndPoint(IPAddress.Any, 0);
        long lastSweepMs = Environment.TickCount64;

        while (!ct.IsCancellationRequested)
        {
            try
            {
                var res = await sock.ReceiveFromAsync(buf, SocketFlags.None, any, ct).ConfigureAwait(false);
                int len = res.ReceivedBytes;
                if (len < 24 || UltraLinkProtocol.ReadMagic(buf.AsSpan(0, len)) != UltraLinkProtocol.MAGIC_RELAY) continue;

                var sender = (IPEndPoint)res.RemoteEndPoint;
                string roomKey = Convert.ToHexString(buf, 4, 16);
                long now = Environment.TickCount64;
                if (now - lastSweepMs > 30000)
                {
                    lastSweepMs = now;
                    foreach (var kv in rooms)
                    {
                        if (now - kv.Value.LastMs > 60000) rooms.TryRemove(kv.Key, out _);
                    }
                }
                // Cap room table to prevent OOM DoS from spoofed M7RL room keys
                if (!rooms.ContainsKey(roomKey) && rooms.Count >= 4096) continue;

                IPEndPoint? target = null;
                rooms.AddOrUpdate(roomKey,
                    _ => (sender, null, now),
                    (_, cur) =>
                    {
                        if (now - cur.LastMs > 60000) return (sender, null, now);
                        if (cur.A != null && cur.A.Equals(sender))
                        {
                            target = cur.B;
                            return (cur.A, cur.B, now);
                        }
                        if (cur.B != null && cur.B.Equals(sender))
                        {
                            target = cur.A;
                            return (cur.A, cur.B, now);
                        }
                        // Refuse hijacking an active 2-peer room while both endpoints are live
                        if (cur.A != null && cur.B != null && (now - cur.LastMs) < 15000)
                        {
                            target = null;
                            return cur;
                        }
                        target = cur.A;
                        return (cur.A, sender, now);
                    });

                if (target != null)
                {
                    try { sock.SendTo(buf.AsSpan(0, len), SocketFlags.None, target); } catch { }
                }
            }
            catch (OperationCanceledException) { break; }
            catch { }
        }
    }

    public static string BuildOneClickRelayScript(int port = UltraLinkProtocol.DefaultRelayPort)
    {
        return
            $"# 仅当双端均无 IPv6 且均为严格对称型 NAT 时才需自建（95% 场景直连打洞，完全免费 0 中继）：\n" +
            $"# Windows 电脑/服务器直接运行：MoonShineLink.exe --relay-server --port {port}\n" +
            $"# Linux 轻量云服务器 (Python3 零依赖 30 秒部署，放行 UDP {port} 即可)：\n" +
            $"cat > ~/ms7_relay.py << 'EOF'\n" +
            $"import socket, time\n" +
            $"s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)\n" +
            $"s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 8*1024*1024)\n" +
            $"s.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 8*1024*1024)\n" +
            $"s.bind(('0.0.0.0', {port}))\n" +
            $"rooms = {{}}\n" +
            $"print('MoonShine UltraRelay v7 UDP :{port} ready')\n" +
            $"while True:\n" +
            $"    data, addr = s.recvfrom(65535)\n" +
            $"    if len(data) < 24 or data[:4] != b'M7RL': continue\n" +
            $"    k, now = data[4:20], time.time()\n" +
            $"    a, b, ts = rooms.get(k, (None, None, 0))\n" +
            $"    if now - ts > 60: a, b = addr, None\n" +
            $"    elif a == addr: pass\n" +
            $"    elif b == addr: pass\n" +
            $"    elif a is None: a = addr\n" +
            $"    else: b = addr\n" +
            $"    rooms[k] = (a, b, now)\n" +
            $"    dst = b if addr == a else a\n" +
            $"    if dst: s.sendto(data, dst)\n" +
            $"EOF\n" +
            $"nohup python3 ~/ms7_relay.py > ~/ms7_relay.log 2>&1 &\n";
    }

    public async Task<string> RunNetworkDiagnosticAsync(CancellationToken ct = default)
    {
        var sb = new StringBuilder();
        SystemIntegrationService.DetectPhysicalNetworkInfo(out string physV4, out int if4, out string physV6, out int if6);
        bool proxy = SystemIntegrationService.IsProxyTunAdapterActive(out string pName);
        sb.AppendLine($"物理网卡 IPv4: {(string.IsNullOrEmpty(physV4) ? "未检测到" : $"{physV4} (IfIndex={if4})")}");
        sb.AppendLine($"代理旁路模式: {(proxy ? $"已自动绕过 {pName} (IP_UNICAST_IF)" : "未检测到代理 TUN")}");
        sb.AppendLine($"公网直连 IPv6: {(string.IsNullOrEmpty(physV6) ? "未分配 (将使用 IPv4 打洞)" : $"[{physV6}]:{_listenUdpPort} (可用 ✅)")}");

        await ProbeHostStunAsync(ct).ConfigureAwait(false);
        sb.AppendLine($"STUN 公网 IPv4: {(string.IsNullOrEmpty(StunPublicIpv4) ? "探测失败" : $"{StunPublicIpv4}:{StunPublicPort} · NAT={DetectedNatType} · {StunLatencyMs}ms")}");

        foreach (string broker in _settings.Current.GetSignalingBrokerList())
        {
            string h = broker;
            int p = 1883;
            int c = broker.LastIndexOf(':');
            if (c > 0 && int.TryParse(broker[(c + 1)..], out int pv)) { h = broker[..c]; p = pv; }
            int ms = await SystemIntegrationService.MeasureTcpLatencyMsAsync(h, p, 2500, ct).ConfigureAwait(false);
            sb.AppendLine($"信令节点 {broker}: {(ms > 0 ? $"✅ {ms}ms" : "超时")}");
        }
        return sb.ToString().TrimEnd();
    }

    private static bool IsPrivateLanAddress(IPAddress ip)
    {
        if (ip.IsIPv4MappedToIPv6) ip = ip.MapToIPv4();
        if (IPAddress.IsLoopback(ip)) return true;
        if (ip.AddressFamily == AddressFamily.InterNetwork)
        {
            byte[] b = ip.GetAddressBytes();
            return b[0] == 10 || (b[0] == 192 && b[1] == 168) || (b[0] == 172 && b[1] >= 16 && b[1] <= 31);
        }
        return ip.IsIPv6LinkLocal || ip.IsIPv6SiteLocal;
    }

    private static bool TryParseHostPort(string raw, out IPAddress? ip, out int port)
    {
        ip = null; port = 0;
        if (string.IsNullOrWhiteSpace(raw)) return false;
        int colon = raw.LastIndexOf(':');
        if (colon <= 0) return false;
        string host = raw[..colon].Trim('[', ']');
        if (!int.TryParse(raw[(colon + 1)..], out port) || port <= 0 || port > 65535) return false;
        return IPAddress.TryParse(host, out ip);
    }

    private static bool TryResolveHostPort(string raw, string physV4, out IPAddress? ip, out int port)
    {
        ip = null; port = UltraLinkProtocol.DefaultRelayPort;
        if (string.IsNullOrWhiteSpace(raw)) return false;
        string s = raw.Trim();
        if (s.Contains("://")) s = s[(s.IndexOf("://", StringComparison.Ordinal) + 3)..];
        int colon = s.LastIndexOf(':');
        string host = colon > 0 ? s[..colon].Trim('[', ']') : s;
        if (colon > 0 && int.TryParse(s[(colon + 1)..], out int p) && p > 0 && p <= 65535) port = p;
        string ipStr = SystemIntegrationService.ResolveIPv4DirectViaPhysicalNic(host, physV4, 1500);
        if (string.IsNullOrWhiteSpace(ipStr)) ipStr = host;
        return IPAddress.TryParse(ipStr, out ip);
    }

    private static void DisableConnReset(Socket sock)
    {
        try { sock.IOControl((IOControlCode)SIO_UDP_CONNRESET, new byte[] { 0, 0, 0, 0 }, null); } catch { }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        try { SystemEvents.PowerModeChanged -= OnPowerModeChanged; } catch { }
        StopHost(publishOffline: true);
        try { _punchGate.Dispose(); } catch { }
    }
}
