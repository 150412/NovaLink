using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using MoonShineLink.Services;
using NAudio.Wave;
using Vortice.MediaFoundation;

namespace MoonShineLink.UI;

/// <summary>
/// Built-in PC-to-PC UltraLink v7 Direct UDP Remote Control Viewer (zero VPN, zero moonlight.exe).
/// Supports full 2K 120Hz (2560x1440 @ 120Hz), 0-RTT XOR-FEC, 1-RTT selective NACK, HEVC/H.264 auto-probe,
/// low-latency stereo IMA-ADPCM audio, and full mouse &amp; keyboard forwarding.
/// </summary>
public partial class RemoteViewerWindow : Window
{
    private readonly UltraLinkClientTransport _transport;
    private readonly string _auth;
    private readonly string _acctAuth;
    private readonly string _displayTitle;
    private readonly uint _connId = (uint)Random.Shared.Next(100000, int.MaxValue);

    private readonly CancellationTokenSource _cts = new();
    private ReliableUdpChannel? _rel;
    private int _videoW, _videoH, _targetFps, _targetBitrateKbps;
    private volatile bool _connected;
    private int _decodedFpsCount;
    private long _lastRttMs;
    private uint _inputSeq;
    private bool _isFullscreen;
    private bool _suppressQualityEvent;

    private WriteableBitmap? _bitmap;
    private WasapiOut? _waveOut;
    private BufferedWaveProvider? _audioBuf;
    private readonly DispatcherTimer _statsTimer;
    private readonly ConcurrentQueue<(byte[] AnnexB, bool IsKey)> _decodeQueue = new();
    private readonly AutoResetEvent _decodeSignal = new(false);
    private readonly TaskCompletionSource<JsonDocument> _welcomeTcs = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly ConcurrentDictionary<uint, TaskCompletionSource<(int Status, byte[] Body)>> _rpcWaiters = new();
    private int _nextRpcId = 1;

    private sealed class FrameAssembly
    {
        public uint FrameId;
        public bool IsKey;
        public int PktTotal;
        public int FecGroup;
        public byte[]?[] Chunks = Array.Empty<byte[]?>();
        public int GotCount;
        public readonly Dictionary<int, (int GroupCount, byte[] Parity)> FecParities = new();
        public long FirstSeenMs;
        public long LastNackMs;
        public int MaxPktIdx = -1;
    }

    public RemoteViewerWindow(
        UltraLinkClientTransport transport,
        string auth,
        string acctAuth,
        string displayTitle,
        int qualityIndex = 0)
    {
        InitializeComponent();
        _transport = transport;
        _auth = auth ?? "";
        _acctAuth = acctAuth ?? "";
        _displayTitle = displayTitle;
        _lastRttMs = Math.Max(1, transport.InitialRttMs);

        ApplyQualityPreset(qualityIndex, sendReconfig: false);
        _suppressQualityEvent = true;
        CmbViewerQuality.SelectedIndex = Math.Clamp(qualityIndex, 0, 4);
        _suppressQualityEvent = false;

        Title = $"NovaLink · {displayTitle}";
        LblViewerTitle.Text = $"{displayTitle} · {transport.RouteTag}";

        _statsTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _statsTimer.Tick += (_, _) =>
        {
            int fps = Interlocked.Exchange(ref _decodedFpsCount, 0);
            string rtt = _lastRttMs > 0 ? $"{_lastRttMs} ms" : "-- ms";
            LblViewerStats.Text = $"{_videoW}×{_videoH} · {fps} FPS · {rtt} · {_transport.RouteTag}";
        };
        _statsTimer.Start();

        Loaded += (_, _) => _ = Task.Run(() => ConnectAndRunAsync(_cts.Token));
        Closed += (_, _) => Cleanup();
    }

    private void ApplyQualityPreset(int idx, bool sendReconfig)
    {
        switch (idx)
        {
            case 0: _videoW = 2560; _videoH = 1440; _targetFps = 120; _targetBitrateKbps = 50000; break;
            case 1: _videoW = 2560; _videoH = 1440; _targetFps = 60;  _targetBitrateKbps = 35000; break;
            case 2: _videoW = 1920; _videoH = 1080; _targetFps = 120; _targetBitrateKbps = 30000; break;
            case 3: _videoW = 1920; _videoH = 1080; _targetFps = 60;  _targetBitrateKbps = 18000; break;
            default: _videoW = 1280; _videoH = 720; _targetFps = 60;  _targetBitrateKbps = 8000; break;
        }
        if (sendReconfig && _connected && _rel != null)
        {
            string json = JsonSerializer.Serialize(new { width = _videoW, height = _videoH, fps = _targetFps, bitrateKbps = _targetBitrateKbps });
            _rel.SendMessage(UltraLinkProtocol.MSG_RECONFIG, Encoding.UTF8.GetBytes(json));
        }
    }

    private void CmbViewerQuality_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressQualityEvent || !IsLoaded) return;
        ApplyQualityPreset(CmbViewerQuality.SelectedIndex, sendReconfig: true);
    }

    private static bool HasMediaFoundationDecoder(Guid subtype)
    {
        try
        {
            MediaFactory.MFStartup(true);
            var inInfo = new RegisterTypeInfo { GuidMajorType = MediaTypeGuids.Video, GuidSubtype = subtype };
            MediaFactory.MFTEnumEx(
                TransformCategoryGuids.VideoDecoder,
                (uint)(EnumFlag.EnumFlagSyncmft | EnumFlag.EnumFlagLocalmft | EnumFlag.EnumFlagSortandfilter),
                inInfo, null, out IntPtr ptrArr, out uint count);
            if (ptrArr != IntPtr.Zero)
            {
                for (int i = 0; i < count; i++) try { new IMFActivate(Marshal.ReadIntPtr(ptrArr, i * IntPtr.Size)).Dispose(); } catch { }
                Marshal.FreeCoTaskMem(ptrArr);
            }
            return count > 0;
        }
        catch { return false; }
    }

    private async Task ConnectAndRunAsync(CancellationToken ct)
    {
        try
        {
            SetOverlay($"已建立 {_transport.RouteTag} ({_lastRttMs}ms)，正在协商 {_videoW}×{_videoH} @{_targetFps}Hz...");
            _rel = new ReliableUdpChannel(_connId, raw => _transport.Send(raw), OnReliableMessage);

            // Start UDP receive + retransmit pump + keepalive loops
            _ = Task.Run(() => UdpReceiveLoopAsync(ct), ct);
            _ = Task.Run(() => RetransmitAndKeepaliveLoopAsync(ct), ct);

            // Prepare remote 2K 120Hz virtual display over M7RC RPC (best-effort)
            try
            {
                await CallRpcAsync("/api/v1/prepare-display", JsonSerializer.Serialize(new
                {
                    width = _videoW,
                    height = _videoH,
                    fps = _targetFps,
                    phoneW = _videoW,
                    phoneH = _videoH,
                    clientName = $"PC-{Environment.MachineName}"
                }), 5000, ct).ConfigureAwait(false);
            }
            catch { }

            bool canHevc = HasMediaFoundationDecoder(VideoFormatGuids.Hevc);
            string hello = JsonSerializer.Serialize(new
            {
                auth = _auth,
                acctAuth = _acctAuth,
                clientName = $"PC-{Environment.MachineName}",
                width = _videoW,
                height = _videoH,
                fps = _targetFps,
                bitrateKbps = _targetBitrateKbps,
                codec = canHevc ? "hevc" : "h264",
                isWan = _transport.IsWan,
                audio = true
            });
            _rel.SendMessage(UltraLinkProtocol.MSG_HELLO, Encoding.UTF8.GetBytes(hello));

            using var waitCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            waitCts.CancelAfter(6000);
            using var welcomeDoc = await _welcomeTcs.Task.WaitAsync(waitCts.Token).ConfigureAwait(false);
            var root = welcomeDoc.RootElement;
            if (!root.TryGetProperty("ok", out var okEl) || !okEl.GetBoolean())
            {
                string err = root.TryGetProperty("error", out var eEl) ? (eEl.GetString() ?? "拒绝连接") : "拒绝连接";
                throw new InvalidOperationException(err);
            }

            _videoW = root.TryGetProperty("width", out var wEl) ? wEl.GetInt32() : _videoW;
            _videoH = root.TryGetProperty("height", out var hEl) ? hEl.GetInt32() : _videoH;
            string codec = root.TryGetProperty("codec", out var cEl) ? (cEl.GetString() ?? "h264") : "h264";
            _connected = true;

            InitAudioPlayback();
            _ = Task.Run(() => DecodeWorkerLoop(codec, ct), ct);
            Dispatcher.Invoke(() => OverlayStatusBox.Visibility = Visibility.Collapsed);
        }
        catch (Exception ex)
        {
            if (!ct.IsCancellationRequested)
            {
                SetOverlay($"连接失败: {ex.Message}");
            }
        }
    }

    private void OnReliableMessage(byte msgType, byte[] data)
    {
        if (msgType == UltraLinkProtocol.MSG_WELCOME)
        {
            try { _welcomeTcs.TrySetResult(JsonDocument.Parse(data)); } catch { }
        }
        else if (msgType == UltraLinkProtocol.MSG_RPC_RESP && data.Length >= 7)
        {
            uint reqId = BinaryPrimitives.ReadUInt32BigEndian(data.AsSpan(0, 4));
            int status = BinaryPrimitives.ReadUInt16BigEndian(data.AsSpan(4, 2));
            byte[] body = data.Length > 7 ? data[7..] : Array.Empty<byte>();
            if (_rpcWaiters.TryRemove(reqId, out var tcs))
            {
                tcs.TrySetResult((status, body));
            }
        }
    }

    private async Task<(int Status, byte[] Body)> CallRpcAsync(string path, string bodyJson, int timeoutMs, CancellationToken ct)
    {
        if (_rel == null) return (0, Array.Empty<byte>());
        uint id = (uint)Interlocked.Increment(ref _nextRpcId);
        var tcs = new TaskCompletionSource<(int, byte[])>(TaskCreationOptions.RunContinuationsAsynchronously);
        _rpcWaiters[id] = tcs;
        try
        {
            string reqJson = JsonSerializer.Serialize(new { path, auth = _auth, acctAuth = _acctAuth, body = bodyJson });
            byte[] utf8 = Encoding.UTF8.GetBytes(reqJson);
            byte[] wire = new byte[4 + utf8.Length];
            BinaryPrimitives.WriteUInt32BigEndian(wire.AsSpan(0, 4), id);
            Buffer.BlockCopy(utf8, 0, wire, 4, utf8.Length);
            _rel.SendMessage(UltraLinkProtocol.MSG_RPC_REQ, wire);

            using var c = CancellationTokenSource.CreateLinkedTokenSource(ct);
            c.CancelAfter(timeoutMs);
            return await tcs.Task.WaitAsync(c.Token).ConfigureAwait(false);
        }
        finally
        {
            _rpcWaiters.TryRemove(id, out _);
        }
    }

    private async Task RetransmitAndKeepaliveLoopAsync(CancellationToken ct)
    {
        long lastKa = 0;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                await Task.Delay(15, ct).ConfigureAwait(false);
                _rel?.PumpRetransmits();
                long now = Environment.TickCount64;
                if (now - lastKa >= 500)
                {
                    lastKa = now;
                    byte[] ka = new byte[20];
                    BinaryPrimitives.WriteUInt32BigEndian(ka.AsSpan(0, 4), UltraLinkProtocol.MAGIC_KEEPALIVE);
                    BinaryPrimitives.WriteUInt32BigEndian(ka.AsSpan(4, 4), _connId);
                    BinaryPrimitives.WriteInt64BigEndian(ka.AsSpan(8, 8), now);
                    BinaryPrimitives.WriteInt32BigEndian(ka.AsSpan(16, 4), (int)Math.Clamp(_lastRttMs, 1, 4999));
                    _transport.Send(ka);
                }
            }
            catch (OperationCanceledException) { break; }
            catch { }
        }
    }

    private async Task UdpReceiveLoopAsync(CancellationToken ct)
    {
        byte[] buf = new byte[65536];
        EndPoint any = _transport.Socket.AddressFamily == AddressFamily.InterNetworkV6
            ? new IPEndPoint(IPAddress.IPv6Any, 0) : new IPEndPoint(IPAddress.Any, 0);

        var pending = new SortedDictionary<uint, FrameAssembly>();
        long lastDeliveredFid = -1;
        bool awaitingKey = false;
        long lastIdrReqMs = 0;

        void DeliverFrame(FrameAssembly fa)
        {
            int total = 0;
            for (int i = 0; i < fa.PktTotal; i++) total += fa.Chunks[i]!.Length;
            byte[] full = new byte[total];
            int pos = 0;
            for (int i = 0; i < fa.PktTotal; i++)
            {
                Buffer.BlockCopy(fa.Chunks[i]!, 0, full, pos, fa.Chunks[i]!.Length);
                pos += fa.Chunks[i]!.Length;
            }
            lastDeliveredFid = fa.FrameId;
            awaitingKey = false;
            EnqueueVideoFrame(full, fa.IsKey);
        }

        void TryFecRecover(FrameAssembly fa)
        {
            if (fa.FecParities.Count == 0) return;
            foreach (var kv in fa.FecParities)
            {
                int gStart = kv.Key;
                int gCount = kv.Value.GroupCount;
                if (gStart + gCount > fa.PktTotal) continue;
                int missing = -1, missingCount = 0;
                for (int k = 0; k < gCount; k++)
                {
                    if (fa.Chunks[gStart + k] == null) { missing = gStart + k; missingCount++; }
                }
                if (missingCount == 1 && missing >= 0)
                {
                    var groupSlice = new byte[]?[gCount];
                    for (int k = 0; k < gCount; k++) groupSlice[k] = fa.Chunks[gStart + k];
                    byte[]? recovered = XorFecCodec.RecoverMissing(groupSlice, kv.Value.Parity);
                    if (recovered != null)
                    {
                        fa.Chunks[missing] = recovered;
                        fa.GotCount++;
                    }
                }
            }
        }

        void DrainPending(long nowMs)
        {
            // 1. Keyframe fast-jump: if a newer complete IDR is ready, jump straight to it!
            uint bestKeyFid = 0;
            FrameAssembly? bestKey = null;
            foreach (var kv in pending)
            {
                if (kv.Value.IsKey && kv.Value.GotCount == kv.Value.PktTotal)
                {
                    bestKeyFid = kv.Key;
                    bestKey = kv.Value;
                }
            }
            if (bestKey != null)
            {
                var toRemove = new List<uint>();
                foreach (var k in pending.Keys) if (k <= bestKeyFid) toRemove.Add(k);
                foreach (var k in toRemove) pending.Remove(k);
                DeliverFrame(bestKey);
            }

            // 2. Deliver consecutive completed frames strictly in order
            if (!awaitingKey)
            {
                while (pending.Count > 0)
                {
                    uint firstKey = 0;
                    FrameAssembly? firstVal = null;
                    foreach (var kv in pending) { firstKey = kv.Key; firstVal = kv.Value; break; }
                    if (firstVal == null) break;
                    if (lastDeliveredFid >= 0 && firstKey != (uint)(lastDeliveredFid + 1)) break;
                    if (firstVal.GotCount != firstVal.PktTotal) break;
                    pending.Remove(firstKey);
                    DeliverFrame(firstVal);
                }
            }

            // 3. Bounded jitter budget: give 1-RTT NACK full time to complete at 120Hz before requesting IDR
            long maxWaitMs = Math.Clamp(_lastRttMs + 28, 32, 80);
            if (pending.Count > 0)
            {
                uint oldestKey = 0;
                FrameAssembly? oldest = null;
                foreach (var kv in pending) { oldestKey = kv.Key; oldest = kv.Value; break; }
                if (oldest != null && (nowMs - oldest.FirstSeenMs > maxWaitMs || pending.Count > 10))
                {
                    pending.Clear();
                    awaitingKey = true;
                    if (nowMs - lastIdrReqMs > 350)
                    {
                        lastIdrReqMs = nowMs;
                        SendFastIdr();
                    }
                }
            }
        }

        while (!ct.IsCancellationRequested)
        {
            try
            {
                var res = await _transport.Socket.ReceiveFromAsync(buf, SocketFlags.None, any, ct).ConfigureAwait(false);
                int off = 0, len = res.ReceivedBytes;
                if (len >= 24 && BinaryPrimitives.ReadUInt32BigEndian(buf) == UltraLinkProtocol.MAGIC_RELAY)
                {
                    off = 20; len -= 20;
                }
                if (len < 8) continue;

                uint magic = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(off, 4));
                uint cid = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(off + 4, 4));
                if (cid != _connId && magic != UltraLinkProtocol.MAGIC_PUNCH_ACK) continue;

                switch (magic)
                {
                    case UltraLinkProtocol.MAGIC_REL_CTRL:
                        _rel?.HandleIncomingCtrl(buf.AsSpan(off, len));
                        break;
                    case UltraLinkProtocol.MAGIC_REL_ACK:
                        _rel?.HandleIncomingAck(buf.AsSpan(off, len));
                        break;
                    case UltraLinkProtocol.MAGIC_KA_ACK when len >= 16:
                    {
                        long sent = BinaryPrimitives.ReadInt64BigEndian(buf.AsSpan(off + 8, 8));
                        long rtt = Math.Max(1, Environment.TickCount64 - sent);
                        _lastRttMs = rtt;
                        _rel?.UpdateRtt((int)rtt);
                        break;
                    }
                    case UltraLinkProtocol.MAGIC_AUDIO when len > 20:
                        PlayAdpcmAudio(buf.AsSpan(off + 20, len - 20));
                        break;
                    case UltraLinkProtocol.MAGIC_VIDEO when len >= 29:
                    {
                        uint fid = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(off + 8, 4));
                        byte flags = buf[off + 20];
                        ushort pktIdx = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(off + 21, 2));
                        ushort pktTotal = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(off + 23, 2));
                        ushort fecGroup = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(off + 25, 2));
                        ushort pLen = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(off + 27, 2));
                        if (pktTotal == 0 || pktIdx >= pktTotal || pktTotal > 1200 || 29 + pLen > len) break;
                        if (lastDeliveredFid >= 0 && fid <= (uint)lastDeliveredFid) break;

                        long nowMs = Environment.TickCount64;
                        if (!pending.TryGetValue(fid, out var fa))
                        {
                            // Wait 6ms grace before first NACK so trailing 0-RTT XOR-FEC parity heals single drops with zero false NACKs
                            foreach (var older in pending.Values)
                            {
                                if (older.FrameId < fid && older.GotCount < older.PktTotal
                                    && (nowMs - older.FirstSeenMs) >= 6
                                    && (nowMs - older.LastNackMs) >= Math.Max(14, _lastRttMs / 2))
                                {
                                    older.LastNackMs = nowMs;
                                    SendNackForMissing(older);
                                }
                            }
                            fa = new FrameAssembly
                            {
                                FrameId = fid,
                                IsKey = (flags & 1) != 0,
                                PktTotal = pktTotal,
                                FecGroup = fecGroup,
                                Chunks = new byte[pktTotal][],
                                FirstSeenMs = nowMs
                            };
                            pending[fid] = fa;
                        }

                        if (fa.Chunks[pktIdx] == null)
                        {
                            byte[] slice = new byte[pLen];
                            Buffer.BlockCopy(buf, off + 29, slice, 0, pLen);
                            fa.Chunks[pktIdx] = slice;
                            fa.GotCount++;
                            if (pktIdx > fa.MaxPktIdx) fa.MaxPktIdx = pktIdx;
                            if (fa.FecParities.Count > 0) TryFecRecover(fa);

                            if (fa.GotCount < fa.PktTotal && (nowMs - fa.FirstSeenMs) >= 6)
                            {
                                bool gapDetected = (fa.MaxPktIdx + 1 - fa.GotCount) >= 2;
                                bool atEnd = pktIdx == fa.PktTotal - 1;
                                if ((atEnd || gapDetected) && (nowMs - fa.LastNackMs) >= Math.Max(14, _lastRttMs / 2))
                                {
                                    fa.LastNackMs = nowMs;
                                    SendNackForMissing(fa);
                                }
                            }
                        }
                        DrainPending(nowMs);
                        break;
                    }
                    case UltraLinkProtocol.MAGIC_FEC when len >= 22:
                    {
                        uint fid = BinaryPrimitives.ReadUInt32BigEndian(buf.AsSpan(off + 8, 4));
                        ushort gStart = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(off + 12, 2));
                        ushort gCount = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(off + 14, 2));
                        ushort pLen = BinaryPrimitives.ReadUInt16BigEndian(buf.AsSpan(off + 20, 2));
                        if (!pending.TryGetValue(fid, out var fa) || 22 + pLen > len) break;
                        byte[] parity = new byte[pLen];
                        Buffer.BlockCopy(buf, off + 22, parity, 0, pLen);
                        fa.FecParities[gStart] = (gCount, parity);
                        TryFecRecover(fa);
                        DrainPending(Environment.TickCount64);
                        break;
                    }
                }
            }
            catch (OperationCanceledException) { break; }
            catch (ObjectDisposedException) { break; }
            catch { }
        }
    }

    private void SendNackForMissing(FrameAssembly fa)
    {
        var missing = new List<ushort>();
        for (ushort i = 0; i < fa.PktTotal && missing.Count < 24; i++)
        {
            if (fa.Chunks[i] == null) missing.Add(i);
        }
        if (missing.Count == 0) return;
        byte[] pkt = new byte[14 + missing.Count * 2];
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), UltraLinkProtocol.MAGIC_NACK);
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(4, 4), _connId);
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(8, 4), fa.FrameId);
        BinaryPrimitives.WriteUInt16BigEndian(pkt.AsSpan(12, 2), (ushort)missing.Count);
        for (int i = 0; i < missing.Count; i++)
            BinaryPrimitives.WriteUInt16BigEndian(pkt.AsSpan(14 + i * 2, 2), missing[i]);
        _transport.Send(pkt);
    }

    private void SendFastIdr()
    {
        byte[] pkt = new byte[8];
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), UltraLinkProtocol.MAGIC_IDR);
        BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(4, 4), _connId);
        _transport.Send(pkt);
    }

    private void EnqueueVideoFrame(byte[] annexB, bool isKey)
    {
        while (_decodeQueue.Count >= 2 && _decodeQueue.TryDequeue(out _)) { }
        _decodeQueue.Enqueue((annexB, isKey));
        _decodeSignal.Set();
    }

    private void DecodeWorkerLoop(string codecName, CancellationToken ct)
    {
        try
        {
            MediaFactory.MFStartup(true);
            Guid inSub = string.Equals(codecName, "hevc", StringComparison.OrdinalIgnoreCase)
                ? VideoFormatGuids.Hevc : VideoFormatGuids.H264;
            var inInfo = new RegisterTypeInfo { GuidMajorType = MediaTypeGuids.Video, GuidSubtype = inSub };
            MediaFactory.MFTEnumEx(
                TransformCategoryGuids.VideoDecoder,
                (uint)(EnumFlag.EnumFlagSyncmft | EnumFlag.EnumFlagLocalmft | EnumFlag.EnumFlagSortandfilter),
                inInfo, null, out IntPtr ptrArr, out uint count);
            if (count == 0 || ptrArr == IntPtr.Zero) return;

            using var act = new IMFActivate(Marshal.ReadIntPtr(ptrArr, 0));
            for (int i = 1; i < count; i++) try { new IMFActivate(Marshal.ReadIntPtr(ptrArr, i * IntPtr.Size)).Dispose(); } catch { }
            Marshal.FreeCoTaskMem(ptrArr);

            using var dec = act.ActivateObject<IMFTransform>();
            ulong Pack(uint hi, uint lo) => ((ulong)hi << 32) | lo;

            using var inMt = MediaFactory.MFCreateMediaType();
            inMt.Set(MediaTypeAttributeKeys.MajorType, MediaTypeGuids.Video);
            inMt.Set(MediaTypeAttributeKeys.Subtype, inSub);
            inMt.Set(MediaTypeAttributeKeys.FrameSize, Pack((uint)_videoW, (uint)_videoH));
            dec.SetInputType(0, inMt, 0);

            void ConfigureNv12Output()
            {
                for (int i = 0; i < 16; i++)
                {
                    try
                    {
                        using var avail = dec.GetOutputAvailableType(0, i);
                        if (avail.GetGUID(MediaTypeAttributeKeys.Subtype) == VideoFormatGuids.NV12)
                        {
                            dec.SetOutputType(0, avail, 0);
                            ulong fs = avail.GetUInt64(MediaTypeAttributeKeys.FrameSize);
                            _videoW = (int)(fs >> 32);
                            _videoH = (int)(fs & 0xFFFFFFFF);
                            return;
                        }
                    }
                    catch { break; }
                }
            }
            ConfigureNv12Output();
            dec.ProcessMessage(TMessageType.MessageNotifyBeginStreaming, UIntPtr.Zero);
            dec.ProcessMessage(TMessageType.MessageNotifyStartOfStream, UIntPtr.Zero);

            bool gotKey = false;
            byte[]? bgraScratch = null;
            while (!ct.IsCancellationRequested)
            {
                if (!_decodeQueue.TryDequeue(out var item))
                {
                    _decodeSignal.WaitOne(15);
                    continue;
                }
                if (!gotKey && !item.IsKey) continue;
                gotKey = true;

                using var inSample = MediaFactory.MFCreateSample();
                using var inBuf = MediaFactory.MFCreateMemoryBuffer(item.AnnexB.Length);
                inBuf.Lock(out IntPtr pIn, out _, out _);
                Marshal.Copy(item.AnnexB, 0, pIn, item.AnnexB.Length);
                inBuf.Unlock();
                inBuf.CurrentLength = item.AnnexB.Length;
                inSample.AddBuffer(inBuf);
                try { dec.ProcessInput(0, inSample, 0); } catch { continue; }

                for (int drain = 0; drain < 4; drain++)
                {
                    var outInfo = dec.GetOutputStreamInfo(0);
                    using var outSample = MediaFactory.MFCreateSample();
                    using var outBuf = MediaFactory.MFCreateMemoryBuffer(Math.Max(outInfo.Size, _videoW * _videoH * 3 / 2));
                    outSample.AddBuffer(outBuf);
                    var odb = new OutputDataBuffer { StreamID = 0, Sample = outSample };
                    var hr = dec.ProcessOutput(ProcessOutputFlags.None, 1, ref odb, out _);
                    if (hr.Code == unchecked((int)0xC00D6D61))
                    {
                        ConfigureNv12Output();
                        continue;
                    }
                    if (!hr.Success) break;

                    using var contig = odb.Sample.ConvertToContiguousBuffer();
                    contig.Lock(out IntPtr pNv12, out _, out int len);
                    try
                    {
                        int w = _videoW, h = _videoH;
                        if (len >= w * h * 3 / 2)
                        {
                            if (bgraScratch == null || bgraScratch.Length != w * h * 4) bgraScratch = new byte[w * h * 4];
                            ConvertNv12ToBgra(pNv12, w, h, bgraScratch);
                            RenderBgraFrame(bgraScratch, w, h);
                            Interlocked.Increment(ref _decodedFpsCount);
                        }
                    }
                    finally { contig.Unlock(); }
                }
            }
        }
        catch { }
    }

    private static unsafe void ConvertNv12ToBgra(IntPtr nv12Ptr, int w, int h, byte[] dstBgra)
    {
        byte* srcY = (byte*)nv12Ptr;
        byte* srcUV = srcY + w * h;
        fixed (byte* dstBase = dstBgra)
        {
            byte* dstPtr = dstBase;
            Parallel.For(0, h, y =>
            {
                byte* yRow = srcY + y * w;
                byte* uvRow = srcUV + (y >> 1) * w;
                byte* outRow = dstPtr + y * w * 4;
                for (int x = 0; x < w; x++)
                {
                    int Y = yRow[x] - 16;
                    int uvOff = x & ~1;
                    int U = uvRow[uvOff] - 128;
                    int V = uvRow[uvOff + 1] - 128;
                    int c = 298 * (Y < 0 ? 0 : Y);
                    int r = (c + 409 * V + 128) >> 8;
                    int g = (c - 100 * U - 208 * V + 128) >> 8;
                    int b = (c + 516 * U + 128) >> 8;
                    outRow[x * 4]     = (byte)(b < 0 ? 0 : (b > 255 ? 255 : b));
                    outRow[x * 4 + 1] = (byte)(g < 0 ? 0 : (g > 255 ? 255 : g));
                    outRow[x * 4 + 2] = (byte)(r < 0 ? 0 : (r > 255 ? 255 : r));
                    outRow[x * 4 + 3] = 255;
                }
            });
        }
    }

    private void RenderBgraFrame(byte[] bgra, int w, int h)
    {
        Dispatcher.BeginInvoke(DispatcherPriority.Render, () =>
        {
            if (_bitmap == null || _bitmap.PixelWidth != w || _bitmap.PixelHeight != h)
            {
                _bitmap = new WriteableBitmap(w, h, 96, 96, PixelFormats.Bgra32, null);
                ImgVideo.Source = _bitmap;
            }
            _bitmap.WritePixels(new Int32Rect(0, 0, w, h), bgra, w * 4, 0);
        });
    }

    private void InitAudioPlayback()
    {
        try
        {
            _audioBuf = new BufferedWaveProvider(new WaveFormat(48000, 16, 2))
            {
                BufferDuration = TimeSpan.FromMilliseconds(200),
                DiscardOnBufferOverflow = true
            };
            _waveOut = new WasapiOut(NAudio.CoreAudioApi.AudioClientShareMode.Shared, 25);
            _waveOut.Init(_audioBuf);
            _waveOut.Play();
        }
        catch { }
    }

    private void PlayAdpcmAudio(ReadOnlySpan<byte> payload)
    {
        if (_audioBuf == null || payload.Length < 2) return;
        try
        {
            if (payload[0] == 0x01 && payload.Length >= 5)
            {
                // Hi-Fi 48kHz 16-bit LE stereo lossless PCM
                byte[] raw = payload.Slice(1).ToArray();
                _audioBuf.AddSamples(raw, 0, raw.Length);
                return;
            }
            short[] pcm = ImaAdpcmCodec.DecodeStereoBlock(payload);
            if (pcm.Length == 0) return;
            byte[] legacyRaw = new byte[pcm.Length * 2];
            Buffer.BlockCopy(pcm, 0, legacyRaw, 0, legacyRaw.Length);
            _audioBuf.AddSamples(legacyRaw, 0, legacyRaw.Length);
        }
        catch { }
    }

    // ==================== SPLIT INPUT FORWARDING (M7IN UNRELIABLE MOVE + M7RC RELIABLE CLICK/KEY) ====================

    private void SendInputPacket(byte[] payload, bool reliable)
    {
        if (!_connected) return;
        if (reliable)
        {
            _rel?.SendMessage(UltraLinkProtocol.MSG_INPUT_REL, payload);
        }
        else
        {
            byte[] pkt = new byte[12 + payload.Length];
            BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(0, 4), UltraLinkProtocol.MAGIC_INPUT);
            BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(4, 4), _connId);
            BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(8, 4), Interlocked.Increment(ref _inputSeq));
            Buffer.BlockCopy(payload, 0, pkt, 12, payload.Length);
            _transport.Send(pkt);
        }
    }

    private void Video_MouseMove(object sender, System.Windows.Input.MouseEventArgs e)
    {
        if (!_connected || ImgVideo.ActualWidth <= 0 || ImgVideo.ActualHeight <= 0) return;
        var pos = e.GetPosition(ImgVideo);
        short mx = (short)Math.Clamp(Math.Round(pos.X / ImgVideo.ActualWidth * _videoW), 0, _videoW - 1);
        short my = (short)Math.Clamp(Math.Round(pos.Y / ImgVideo.ActualHeight * _videoH), 0, _videoH - 1);
        byte[] p = new byte[9];
        p[0] = 1;
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), mx);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), my);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(5, 2), (short)_videoW);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(7, 2), (short)_videoH);
        SendInputPacket(p, reliable: false);
    }

    private void Video_MouseDown(object sender, MouseButtonEventArgs e) => SendMouseBtn(e.ChangedButton, true);
    private void Video_MouseUp(object sender, MouseButtonEventArgs e) => SendMouseBtn(e.ChangedButton, false);

    private void SendMouseBtn(MouseButton btn, bool down)
    {
        byte b = btn switch
        {
            MouseButton.Left => 1,
            MouseButton.Middle => 2,
            MouseButton.Right => 3,
            MouseButton.XButton1 => 4,
            MouseButton.XButton2 => 5,
            _ => 0
        };
        if (b == 0) return;
        SendInputPacket(new byte[] { 3, b, (byte)(down ? 1 : 0) }, reliable: true);
    }

    private void Video_MouseWheel(object sender, MouseWheelEventArgs e)
    {
        byte[] p = new byte[5];
        p[0] = 4;
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), (short)e.Delta);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), 0);
        SendInputPacket(p, reliable: false);
    }

    private void Window_KeyDown(object sender, System.Windows.Input.KeyEventArgs e)
    {
        if (e.Key == Key.F11) { ToggleFullscreen(); e.Handled = true; return; }
        int vk = KeyInterop.VirtualKeyFromKey(e.Key == Key.System ? e.SystemKey : e.Key);
        if (vk <= 0) return;
        byte[] p = new byte[4];
        p[0] = 5;
        BinaryPrimitives.WriteUInt16BigEndian(p.AsSpan(1, 2), (ushort)vk);
        p[3] = 1;
        SendInputPacket(p, reliable: true);
        e.Handled = true;
    }

    private void Window_KeyUp(object sender, System.Windows.Input.KeyEventArgs e)
    {
        int vk = KeyInterop.VirtualKeyFromKey(e.Key == Key.System ? e.SystemKey : e.Key);
        if (vk <= 0) return;
        byte[] p = new byte[4];
        p[0] = 5;
        BinaryPrimitives.WriteUInt16BigEndian(p.AsSpan(1, 2), (ushort)vk);
        p[3] = 0;
        SendInputPacket(p, reliable: true);
        e.Handled = true;
    }

    private void BtnReqIdr_Click(object sender, RoutedEventArgs e) => SendFastIdr();

    private void BtnFullscreen_Click(object sender, RoutedEventArgs e) => ToggleFullscreen();

    private void ToggleFullscreen()
    {
        _isFullscreen = !_isFullscreen;
        if (_isFullscreen)
        {
            WindowStyle = WindowStyle.None;
            WindowState = WindowState.Maximized;
            BtnFullscreen.Content = "退出全屏";
        }
        else
        {
            WindowStyle = WindowStyle.SingleBorderWindow;
            WindowState = WindowState.Normal;
            BtnFullscreen.Content = "全屏 (F11)";
        }
    }

    private void BtnClose_Click(object sender, RoutedEventArgs e) => Close();

    private void SetOverlay(string text)
    {
        Dispatcher.BeginInvoke(() =>
        {
            OverlayStatusBox.Visibility = Visibility.Visible;
            LblOverlayStatus.Text = text;
        });
    }

    private void Cleanup()
    {
        _connected = false;
        _statsTimer.Stop();
        try { _rel?.SendMessage(UltraLinkProtocol.MSG_CLOSE, Array.Empty<byte>()); } catch { }
        try { _cts.Cancel(); } catch { }
        try { _decodeSignal.Set(); } catch { }
        try { _waveOut?.Stop(); _waveOut?.Dispose(); } catch { }
        try { _transport.Dispose(); } catch { }
    }
}
