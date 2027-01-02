using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text;

namespace MoonShineLink.Services;

/// <summary>
/// Pure-C# zero-dependency MQTT 3.1.1 signaling client bound strictly to the physical NIC via IP_UNICAST_IF
/// so FlClash / Clash TUN & Fake-IP NEVER interfere with rendezvous signaling.
/// All payloads are encrypted end-to-end with AES-256-GCM before publishing.
/// </summary>
public sealed class MqttSignalingClient : IDisposable
{
    private readonly string _brokerHost;
    private readonly int _brokerPort;
    private readonly string _clientId;
    private readonly Action<string, string> _onMessage;
    private readonly Action<MqttSignalingClient>? _onConnected;
    private readonly Action<string>? _log;

    private readonly object _stateLock = new();
    private readonly HashSet<string> _subscriptions = new(StringComparer.Ordinal);
    private readonly SemaphoreSlim _writeLock = new(1, 1);

    private string? _willTopic;
    private byte[]? _willPayload;
    private bool _willRetain;

    private Socket? _socket;
    private NetworkStream? _stream;
    private CancellationTokenSource? _cts;
    private Task? _runTask;
    private volatile bool _connected;
    private volatile bool _disposed;
    private int _nextPacketId = 1;

    public string BrokerDisplay => $"{_brokerHost}:{_brokerPort}";
    public bool IsConnected => _connected && !_disposed;
    public int LastConnectLatencyMs { get; private set; } = -1;

    public MqttSignalingClient(
        string brokerHost,
        int brokerPort,
        string clientId,
        Action<string, string> onMessage,
        Action<string>? log = null,
        Action<MqttSignalingClient>? onConnected = null)
    {
        _brokerHost = brokerHost.Trim();
        _brokerPort = brokerPort > 0 ? brokerPort : 1883;
        _clientId = clientId;
        _onMessage = onMessage;
        _log = log;
        _onConnected = onConnected;
    }

    public void SetLastWill(string topic, string payload, bool retain)
    {
        lock (_stateLock)
        {
            _willTopic = topic;
            _willPayload = Encoding.UTF8.GetBytes(payload ?? "");
            _willRetain = retain;
        }
    }

    public void AddSubscription(string topic)
    {
        if (string.IsNullOrWhiteSpace(topic)) return;
        bool added;
        lock (_stateLock)
        {
            added = _subscriptions.Add(topic);
        }
        if (added && _connected)
        {
            _ = Task.Run(async () =>
            {
                try { await SendSubscribeAsync(topic, CancellationToken.None).ConfigureAwait(false); } catch { }
            });
        }
    }

    public void Start()
    {
        if (_disposed || _runTask != null) return;
        _cts = new CancellationTokenSource();
        _runTask = Task.Run(() => ConnectionLoopAsync(_cts.Token));
    }

    public async Task<bool> PublishAsync(string topic, string payload, bool retain = false, CancellationToken ct = default)
    {
        if (!_connected || _stream == null) return false;
        try
        {
            var body = new List<byte>(topic.Length + payload.Length + 8);
            WriteMqttString(body, topic);
            body.AddRange(Encoding.UTF8.GetBytes(payload));
            byte hdr = (byte)(0x30 | (retain ? 0x01 : 0x00));
            byte[] frame = BuildPacket(hdr, body);
            await WriteRawAsync(frame, ct).ConfigureAwait(false);
            return true;
        }
        catch
        {
            return false;
        }
    }

    private async Task ConnectionLoopAsync(CancellationToken ct)
    {
        int backoffMs = 1500;
        while (!ct.IsCancellationRequested && !_disposed)
        {
            try
            {
                await ConnectOnceAsync(ct).ConfigureAwait(false);
                backoffMs = 1500;
                await ReadLoopAsync(ct).ConfigureAwait(false);
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch
            {
            }
            finally
            {
                _connected = false;
                CloseSocketQuiet();
            }

            if (ct.IsCancellationRequested || _disposed) break;
            try { await Task.Delay(backoffMs, ct).ConfigureAwait(false); } catch { break; }
            backoffMs = Math.Min(backoffMs * 2, 12000);
        }
    }

    private async Task ConnectOnceAsync(CancellationToken ct)
    {
        SystemIntegrationService.DetectPhysicalNetworkInfo(out string physV4, out int if4, out _, out _);
        string ipStr = SystemIntegrationService.ResolveIPv4DirectViaPhysicalNic(_brokerHost, physV4, 2000);
        if (string.IsNullOrWhiteSpace(ipStr))
        {
            // Fallback to OS DNS if direct DNS failed
            var addrs = await Dns.GetHostAddressesAsync(_brokerHost, ct).ConfigureAwait(false);
            ipStr = addrs.FirstOrDefault(a => a.AddressFamily == AddressFamily.InterNetwork)?.ToString() ?? "";
        }
        if (string.IsNullOrWhiteSpace(ipStr))
            throw new IOException($"无法解析信令节点 {_brokerHost}");

        var sock = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp)
        {
            NoDelay = true
        };
        NetworkStream? stream = null;
        bool promoted = false;
        try
        {
            if (if4 > 0)
            {
                SystemIntegrationService.BindSocketToPhysicalInterface(sock, isIpv6: false, if4);
            }
            if (IPAddress.TryParse(physV4, out var bindAddr))
            {
                try { sock.Bind(new IPEndPoint(bindAddr, 0)); } catch { }
            }

            var sw = Stopwatch.StartNew();
            using var connCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            connCts.CancelAfter(4500);
            await sock.ConnectAsync(new IPEndPoint(IPAddress.Parse(ipStr), _brokerPort), connCts.Token).ConfigureAwait(false);
            stream = new NetworkStream(sock, ownsSocket: false);

            // MQTT 3.1.1 CONNECT packet
            var body = new List<byte>(128);
            WriteMqttString(body, "MQTT");
            body.Add(4); // Protocol level 3.1.1

            string? wt;
            byte[]? wp;
            bool wr;
            lock (_stateLock)
            {
                wt = _willTopic;
                wp = _willPayload;
                wr = _willRetain;
            }

            byte flags = 0x02; // CleanSession
            if (!string.IsNullOrWhiteSpace(wt))
            {
                flags |= 0x04; // Will Flag
                if (wr) flags |= 0x20; // Will Retain
            }
            body.Add(flags);
            body.Add(0); body.Add(30); // KeepAlive = 30s (faster LWT offline detection on unexpected power-off/sleep)
            WriteMqttString(body, _clientId);
            if (!string.IsNullOrWhiteSpace(wt))
            {
                WriteMqttString(body, wt);
                byte[] wBytes = wp ?? Array.Empty<byte>();
                body.Add((byte)(wBytes.Length >> 8));
                body.Add((byte)(wBytes.Length & 0xFF));
                body.AddRange(wBytes);
            }

            byte[] connPkt = BuildPacket(0x10, body);
            await stream.WriteAsync(connPkt, connCts.Token).ConfigureAwait(false);

            // Read CONNACK (4 bytes)
            byte[] ack = new byte[4];
            if (!await ReadExactAsync(stream, ack, 4, connCts.Token).ConfigureAwait(false) || ack[0] != 0x20 || ack[3] != 0)
            {
                throw new IOException("MQTT CONNACK rejected");
            }
            sw.Stop();
            LastConnectLatencyMs = (int)Math.Max(1, sw.ElapsedMilliseconds);

            _socket = sock;
            _stream = stream;
            promoted = true;
        }
        finally
        {
            if (!promoted)
            {
                try { stream?.Dispose(); } catch { }
                try { sock.Close(); sock.Dispose(); } catch { }
            }
        }

        // Subscribe all registered topics BEFORE flipping _connected = true so callers waiting on IsAnyConnected
        // cannot PUBLISH a punch request before SUBSCRIBE reaches the broker!
        List<string> subs;
        lock (_stateLock) subs = _subscriptions.ToList();
        foreach (string t in subs)
        {
            await SendSubscribeAsync(t, ct, allowDuringHandshake: true).ConfigureAwait(false);
        }

        _connected = true;

        // Notify listener so retained online presence is published immediately on connect/reconnect
        var onConn = _onConnected;
        if (onConn != null)
        {
            _ = Task.Run(() => { try { onConn(this); } catch { } });
        }
    }

    private async Task SendSubscribeAsync(string topic, CancellationToken ct, bool allowDuringHandshake = false)
    {
        if ((!_connected && !allowDuringHandshake) || _stream == null) return;
        int pid = Interlocked.Increment(ref _nextPacketId) & 0xFFFF;
        if (pid == 0) pid = 1;
        var body = new List<byte>(topic.Length + 6)
        {
            (byte)(pid >> 8),
            (byte)(pid & 0xFF)
        };
        WriteMqttString(body, topic);
        body.Add(0); // QoS 0
        await WriteRawAsync(BuildPacket(0x82, body), ct, allowDuringHandshake).ConfigureAwait(false);
    }

    private async Task ReadLoopAsync(CancellationToken ct)
    {
        var stream = _stream;
        if (stream == null) return;

        long lastRxTickMs = Environment.TickCount64;
        using var pingCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        var pingTask = Task.Run(async () =>
        {
            byte[] pingReq = { 0xC0, 0x00 };
            while (!pingCts.Token.IsCancellationRequested && _connected)
            {
                try
                {
                    await Task.Delay(18000, pingCts.Token).ConfigureAwait(false);
                    if (Environment.TickCount64 - Volatile.Read(ref lastRxTickMs) > 42000)
                    {
                        CloseSocketQuiet();
                        break;
                    }
                    await WriteRawAsync(pingReq, pingCts.Token).ConfigureAwait(false);
                }
                catch { break; }
            }
        }, pingCts.Token);

        try
        {
            byte[] hdr = new byte[1];
            while (!ct.IsCancellationRequested && _connected)
            {
                if (!await ReadExactAsync(stream, hdr, 1, ct).ConfigureAwait(false)) break;
                Volatile.Write(ref lastRxTickMs, Environment.TickCount64);
                byte pktType = (byte)(hdr[0] >> 4);
                int qos = (hdr[0] >> 1) & 0x03;

                int remLen = await ReadRemainingLengthAsync(stream, ct).ConfigureAwait(false);
                if (remLen < 0 || remLen > 512 * 1024) break;

                byte[] body = remLen > 0 ? new byte[remLen] : Array.Empty<byte>();
                if (remLen > 0 && !await ReadExactAsync(stream, body, remLen, ct).ConfigureAwait(false)) break;

                if (pktType == 3 && body.Length >= 2) // PUBLISH
                {
                    int tLen = (body[0] << 8) | body[1];
                    int pos = 2 + tLen;
                    if (pos > body.Length) continue;
                    string topic = Encoding.UTF8.GetString(body, 2, tLen);
                    if (qos > 0) pos += 2; // Skip Packet Identifier
                    if (pos > body.Length) continue;
                    string payload = Encoding.UTF8.GetString(body, pos, body.Length - pos);
                    try { _onMessage(topic, payload); } catch { }
                }
            }
        }
        finally
        {
            try { pingCts.Cancel(); } catch { }
            try { await pingTask.WaitAsync(TimeSpan.FromMilliseconds(300)).ConfigureAwait(false); } catch { }
        }
    }

    private async Task WriteRawAsync(byte[] data, CancellationToken ct, bool allowDuringHandshake = false)
    {
        if (_disposed || (!_connected && !allowDuringHandshake) || _stream == null) return;
        try
        {
            await _writeLock.WaitAsync(ct).ConfigureAwait(false);
        }
        catch (ObjectDisposedException)
        {
            return;
        }
        try
        {
            var stream = _stream;
            if (!_disposed && stream != null && (_connected || allowDuringHandshake))
            {
                await stream.WriteAsync(data, ct).ConfigureAwait(false);
            }
        }
        finally
        {
            try { _writeLock.Release(); } catch { }
        }
    }

    private static async Task<bool> ReadExactAsync(Stream s, byte[] buf, int count, CancellationToken ct)
    {
        int got = 0;
        while (got < count)
        {
            int r = await s.ReadAsync(buf.AsMemory(got, count - got), ct).ConfigureAwait(false);
            if (r <= 0) return false;
            got += r;
        }
        return true;
    }

    private static async Task<int> ReadRemainingLengthAsync(Stream s, CancellationToken ct)
    {
        int mult = 1, val = 0;
        byte[] b = new byte[1];
        for (int i = 0; i < 4; i++)
        {
            if (!await ReadExactAsync(s, b, 1, ct).ConfigureAwait(false)) return -1;
            val += (b[0] & 0x7F) * mult;
            if ((b[0] & 0x80) == 0) return val;
            mult *= 128;
        }
        return -1;
    }

    private static void WriteMqttString(List<byte> buf, string s)
    {
        byte[] utf8 = Encoding.UTF8.GetBytes(s);
        buf.Add((byte)(utf8.Length >> 8));
        buf.Add((byte)(utf8.Length & 0xFF));
        buf.AddRange(utf8);
    }

    private static byte[] BuildPacket(byte header, List<byte> body)
    {
        var pkt = new List<byte>(body.Count + 5) { header };
        int len = body.Count;
        do
        {
            byte enc = (byte)(len % 128);
            len /= 128;
            if (len > 0) enc |= 128;
            pkt.Add(enc);
        } while (len > 0);
        pkt.AddRange(body);
        return pkt.ToArray();
    }

    public async Task DisconnectGracefulAsync(CancellationToken ct = default)
    {
        if (!_connected || _stream == null) return;
        try
        {
            byte[] disc = { 0xE0, 0x00 }; // MQTT DISCONNECT
            await WriteRawAsync(disc, ct).ConfigureAwait(false);
        }
        catch { }
    }

    private void CloseSocketQuiet()
    {
        try { _stream?.Dispose(); } catch { }
        try { _socket?.Close(); _socket?.Dispose(); } catch { }
        _stream = null;
        _socket = null;
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _connected = false;
        try { _cts?.Cancel(); } catch { }
        CloseSocketQuiet();
        try { _cts?.Dispose(); } catch { }
        try { _writeLock.Dispose(); } catch { }
    }
}

/// <summary>
/// Multi-broker redundant signaling manager: connects to broker.emqx.io + test.mosquitto.org concurrently,
/// deduplicates messages, and publishes to all connected brokers for zero single-point-of-failure.
/// </summary>
public sealed class MultiBrokerSignaling : IDisposable
{
    private readonly List<MqttSignalingClient> _clients = new();
    private readonly ConcurrentQueue<string> _seenOrder = new();
    private readonly ConcurrentDictionary<string, byte> _seenSet = new(StringComparer.Ordinal);
    private readonly Action<string, string> _onMessage;

    public int ConnectedCount => _clients.Count(c => c.IsConnected);
    public bool IsAnyConnected => _clients.Any(c => c.IsConnected);
    public string StatusSummary =>
        ConnectedCount > 0
            ? string.Join(", ", _clients.Where(c => c.IsConnected).Select(c => $"{c.BrokerDisplay} ({c.LastConnectLatencyMs}ms)"))
            : "正在连接信令节点...";

    public MultiBrokerSignaling(
        IEnumerable<string> brokers,
        string clientIdPrefix,
        Action<string, string> onMessage,
        Action<string>? log = null,
        Action<MqttSignalingClient>? onConnected = null)
    {
        _onMessage = onMessage;
        int idx = 0;
        foreach (string raw in brokers)
        {
            string s = raw.Trim();
            if (string.IsNullOrEmpty(s)) continue;
            string host = s;
            int port = 1883;
            int colon = s.LastIndexOf(':');
            if (colon > 0 && int.TryParse(s[(colon + 1)..], out int p))
            {
                host = s[..colon];
                port = p;
            }
            string cid = $"{clientIdPrefix}-{idx++}-{Random.Shared.Next(1000, 9999)}";
            _clients.Add(new MqttSignalingClient(host, port, cid, HandleBrokerMessage, log, onConnected));
        }
    }

    private void HandleBrokerMessage(string topic, string payload)
    {
        // Deduplicate identical messages across brokers using topic + payload prefix hash
        string dedupKey = $"{topic}|{payload.Length}|{(payload.Length > 32 ? payload[..32] : payload)}";
        if (!_seenSet.TryAdd(dedupKey, 1)) return;
        _seenOrder.Enqueue(dedupKey);
        while (_seenOrder.Count > 256 && _seenOrder.TryDequeue(out string? old))
        {
            _seenSet.TryRemove(old, out _);
        }
        _onMessage(topic, payload);
    }

    public void SetLastWill(string topic, string payload, bool retain)
    {
        foreach (var c in _clients) c.SetLastWill(topic, payload, retain);
    }

    public void AddSubscription(string topic)
    {
        foreach (var c in _clients) c.AddSubscription(topic);
    }

    public void Start()
    {
        foreach (var c in _clients) c.Start();
    }

    public async Task<bool> PublishAsync(string topic, string payload, bool retain = false, CancellationToken ct = default)
    {
        bool anyOk = false;
        var tasks = _clients.Select(c => c.PublishAsync(topic, payload, retain, ct)).ToArray();
        var results = await Task.WhenAll(tasks).ConfigureAwait(false);
        foreach (bool ok in results) if (ok) anyOk = true;
        return anyOk;
    }

    public async Task DisconnectAllGracefulAsync(int timeoutMs = 300)
    {
        try
        {
            using var cts = new CancellationTokenSource(timeoutMs);
            var tasks = _clients.Select(c => c.DisconnectGracefulAsync(cts.Token)).ToArray();
            await Task.WhenAll(tasks).ConfigureAwait(false);
        }
        catch { }
    }

    public void Dispose()
    {
        foreach (var c in _clients) c.Dispose();
    }
}
