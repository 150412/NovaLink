using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using MoonShineLink.Services;
using NAudio.Wave;
using Vortice.MediaFoundation;

namespace MoonShineLink.UI;

/// <summary>
/// Built-in PC-to-PC Native Remote Control Viewer inside MoonShineLink.exe (zero external moonlight.exe).
/// Connects over TCP 47995 + UDP 47996, decodes HEVC/H.264 via Windows Media Foundation, plays stereo IMA-ADPCM audio,
/// and forwards full mouse &amp; keyboard input at up to 120Hz.
/// </summary>
public partial class RemoteViewerWindow : Window
{
    private const byte PKT_HELLO = 0x01;
    private const byte PKT_WELCOME = 0x02;
    private const byte PKT_VIDEO_TCP = 0x03;
    private const byte PKT_AUDIO = 0x04;
    private const byte PKT_INPUT = 0x05;
    private const byte PKT_REQ_IDR = 0x06;
    private const byte PKT_PING = 0x08;
    private const byte PKT_PONG = 0x09;

    private readonly string _targetHost;
    private readonly int _targetTcpPort;
    private readonly string _auth;
    private readonly string _acctAuth;
    private readonly string _displayTitle;

    private readonly CancellationTokenSource _cts = new();
    private readonly SemaphoreSlim _tcpWriteLock = new(1, 1);
    private TcpClient? _tcp;
    private NetworkStream? _stream;
    private UdpClient? _udp;
    private IPEndPoint? _udpServerEp;
    private uint _sessionToken;
    private int _videoW = 1920, _videoH = 1080;
    private volatile bool _connected;
    private int _decodedFpsCount;
    private long _lastRttMs = -1;
    private bool _isFullscreen;

    private WriteableBitmap? _bitmap;
    private WasapiOut? _waveOut;
    private BufferedWaveProvider? _audioBuf;
    private readonly DispatcherTimer _statsTimer;
    private readonly ConcurrentQueue<(byte[] AnnexB, bool IsKey)> _decodeQueue = new();
    private readonly AutoResetEvent _decodeSignal = new(false);

    public RemoteViewerWindow(string targetHost, int tcpPort, string auth, string acctAuth, string displayTitle)
    {
        InitializeComponent();
        _targetHost = targetHost;
        _targetTcpPort = tcpPort > 0 ? tcpPort : NativeStreamHost.ControlTcpPort;
        _auth = auth ?? "";
        _acctAuth = acctAuth ?? "";
        _displayTitle = displayTitle;
        Title = $"月光闪连 · {displayTitle}";
        LblViewerTitle.Text = $"{displayTitle} ({targetHost})";

        _statsTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _statsTimer.Tick += (_, _) =>
        {
            int fps = Interlocked.Exchange(ref _decodedFpsCount, 0);
            string rtt = _lastRttMs > 0 ? $"{_lastRttMs} ms" : "-- ms";
            LblViewerStats.Text = $"{_videoW}×{_videoH} · {fps} FPS · {rtt}";
        };
        _statsTimer.Start();

        Loaded += (_, _) => _ = Task.Run(() => ConnectAndRunAsync(_cts.Token));
        Closed += (_, _) => Cleanup();
    }

    private async Task ConnectAndRunAsync(CancellationToken ct)
    {
        try
        {
            SetOverlay($"正在连接 {_displayTitle} ({_targetHost}:{_targetTcpPort})...");
            _tcp = new TcpClient();
            _tcp.NoDelay = true;
            _tcp.ReceiveBufferSize = 2 * 1024 * 1024;
            using var connCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            connCts.CancelAfter(6000);
            await _tcp.ConnectAsync(_targetHost, _targetTcpPort, connCts.Token).ConfigureAwait(false);
            _stream = _tcp.GetStream();

            string hello = JsonSerializer.Serialize(new
            {
                auth = _auth,
                acctAuth = _acctAuth,
                clientName = Environment.MachineName,
                width = 1920,
                height = 1080,
                fps = 120,
                bitrateKbps = 24000,
                codec = "h264", // Universal fast MF H.264 decode on any Windows PC (even without HEVC Store extension)
                audio = true
            });
            await WriteTcpPacketAsync(PKT_HELLO, Encoding.UTF8.GetBytes(hello), ct).ConfigureAwait(false);

            var (type, payload) = await ReadTcpPacketAsync(_stream, ct).ConfigureAwait(false);
            if (type != PKT_WELCOME || payload == null)
                throw new InvalidOperationException("远端主机未返回有效握手响应");

            using var doc = JsonDocument.Parse(payload);
            var root = doc.RootElement;
            if (!root.TryGetProperty("ok", out var okEl) || !okEl.GetBoolean())
            {
                string err = root.TryGetProperty("error", out var eEl) ? (eEl.GetString() ?? "拒绝连接") : "拒绝连接";
                throw new InvalidOperationException(err);
            }

            _sessionToken = root.TryGetProperty("sessionToken", out var tEl) ? tEl.GetUInt32() : 0;
            _videoW = root.TryGetProperty("width", out var wEl) ? wEl.GetInt32() : 1920;
            _videoH = root.TryGetProperty("height", out var hEl) ? hEl.GetInt32() : 1080;
            int udpPort = root.TryGetProperty("udpPort", out var uEl) ? uEl.GetInt32() : NativeStreamHost.VideoUdpPort;
            string codec = root.TryGetProperty("codec", out var cEl) ? (cEl.GetString() ?? "h264") : "h264";
            _connected = true;

            InitAudioPlayback();
            StartUdpReceiver(udpPort, ct);
            _ = Task.Run(() => DecodeWorkerLoop(codec, ct), ct);
            _ = Task.Run(() => PingLoopAsync(ct), ct);

            Dispatcher.Invoke(() => OverlayStatusBox.Visibility = Visibility.Collapsed);

            while (!ct.IsCancellationRequested)
            {
                var (pt, data) = await ReadTcpPacketAsync(_stream, ct).ConfigureAwait(false);
                if (pt == 0 || data == null) break;
                switch (pt)
                {
                    case PKT_VIDEO_TCP when data.Length > 13:
                    {
                        bool isKey = (data[0] & 1) != 0;
                        byte[] annexB = new byte[data.Length - 13];
                        Buffer.BlockCopy(data, 13, annexB, 0, annexB.Length);
                        EnqueueVideoFrame(annexB, isKey);
                        break;
                    }
                    case PKT_AUDIO when data.Length > 8:
                        PlayAdpcmAudio(data.AsSpan(8));
                        break;
                    case PKT_PONG when data.Length >= 8:
                    {
                        long sentMs = BinaryPrimitives.ReadInt64BigEndian(data.AsSpan(0, 8));
                        _lastRttMs = Math.Max(1, Environment.TickCount64 - sentMs);
                        break;
                    }
                }
            }
        }
        catch (Exception ex)
        {
            if (!ct.IsCancellationRequested)
            {
                SetOverlay($"连接中断: {ex.Message}");
            }
        }
    }

    private void StartUdpReceiver(int udpPort, CancellationToken ct)
    {
        try
        {
            _udp = new UdpClient(0);
            _udp.Client.ReceiveBufferSize = 4 * 1024 * 1024;
            _udpServerEp = new IPEndPoint(IPAddress.Parse(_targetHost), udpPort);

            // Punch UDP hello immediately and every 2s
            _ = Task.Run(async () =>
            {
                byte[] punch = new byte[8];
                punch[0] = (byte)'M'; punch[1] = (byte)'S'; punch[2] = (byte)'U'; punch[3] = (byte)'1';
                BinaryPrimitives.WriteUInt32BigEndian(punch.AsSpan(4, 4), _sessionToken);
                while (!ct.IsCancellationRequested && _udp != null)
                {
                    try { await _udp.SendAsync(punch, punch.Length, _udpServerEp).ConfigureAwait(false); } catch { }
                    try { await Task.Delay(2000, ct).ConfigureAwait(false); } catch { break; }
                }
            }, ct);

            // Reassemble UDP video frames ("MSV1")
            _ = Task.Run(async () =>
            {
                uint curFrameId = 0;
                int curTotal = 0;
                int curGot = 0;
                bool curKey = false;
                byte[][]? chunks = null;
                while (!ct.IsCancellationRequested && _udp != null)
                {
                    try
                    {
                        var res = await _udp.ReceiveAsync(ct).ConfigureAwait(false);
                        byte[] b = res.Buffer;
                        if (b.Length <= 24 || b[0] != (byte)'M' || b[1] != (byte)'S' || b[2] != (byte)'V' || b[3] != (byte)'1') continue;
                        ushort flags = BinaryPrimitives.ReadUInt16BigEndian(b.AsSpan(4, 2));
                        ushort pktIdx = BinaryPrimitives.ReadUInt16BigEndian(b.AsSpan(6, 2));
                        ushort pktTotal = BinaryPrimitives.ReadUInt16BigEndian(b.AsSpan(8, 2));
                        uint fid = BinaryPrimitives.ReadUInt32BigEndian(b.AsSpan(12, 4));
                        if (pktTotal == 0 || pktIdx >= pktTotal || pktTotal > 600) continue;

                        if (fid > curFrameId)
                        {
                            curFrameId = fid;
                            curTotal = pktTotal;
                            curGot = 0;
                            curKey = (flags & 1) != 0;
                            chunks = new byte[pktTotal][];
                        }
                        else if (fid < curFrameId) continue;

                        if (chunks != null && pktIdx < chunks.Length && chunks[pktIdx] == null)
                        {
                            byte[] slice = new byte[b.Length - 24];
                            Buffer.BlockCopy(b, 24, slice, 0, slice.Length);
                            chunks[pktIdx] = slice;
                            curGot++;
                            if (curGot == curTotal)
                            {
                                int totalBytes = 0;
                                for (int i = 0; i < curTotal; i++) totalBytes += chunks[i].Length;
                                byte[] full = new byte[totalBytes];
                                int pos = 0;
                                for (int i = 0; i < curTotal; i++)
                                {
                                    Buffer.BlockCopy(chunks[i], 0, full, pos, chunks[i].Length);
                                    pos += chunks[i].Length;
                                }
                                EnqueueVideoFrame(full, curKey);
                                chunks = null;
                            }
                        }
                    }
                    catch (OperationCanceledException) { break; }
                    catch (ObjectDisposedException) { break; }
                    catch { }
                }
            }, ct);
        }
        catch { }
    }

    private void EnqueueVideoFrame(byte[] annexB, bool isKey)
    {
        // Keep queue ultra-shallow (<= 3 frames) for zero latency buildup
        while (_decodeQueue.Count >= 3 && _decodeQueue.TryDequeue(out _)) { }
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

            // Pick NV12 output type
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
                    _decodeSignal.WaitOne(20);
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

                // Drain decoded NV12 frames
                for (int drain = 0; drain < 4; drain++)
                {
                    var outInfo = dec.GetOutputStreamInfo(0);
                    using var outSample = MediaFactory.MFCreateSample();
                    using var outBuf = MediaFactory.MFCreateMemoryBuffer(Math.Max(outInfo.Size, _videoW * _videoH * 3 / 2));
                    outSample.AddBuffer(outBuf);
                    var odb = new OutputDataBuffer { StreamID = 0, Sample = outSample };
                    var hr = dec.ProcessOutput(ProcessOutputFlags.None, 1, ref odb, out _);
                    if (hr.Code == unchecked((int)0xC00D6D72)) // MF_E_TRANSFORM_STREAM_CHANGE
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
                BufferDuration = TimeSpan.FromMilliseconds(250),
                DiscardOnBufferOverflow = true
            };
            _waveOut = new WasapiOut(NAudio.CoreAudioApi.AudioClientShareMode.Shared, 35);
            _waveOut.Init(_audioBuf);
            _waveOut.Play();
        }
        catch { }
    }

    private void PlayAdpcmAudio(ReadOnlySpan<byte> adpcm)
    {
        if (_audioBuf == null) return;
        try
        {
            short[] pcm = ImaAdpcmCodec.DecodeStereoBlock(adpcm);
            if (pcm.Length == 0) return;
            byte[] raw = new byte[pcm.Length * 2];
            Buffer.BlockCopy(pcm, 0, raw, 0, raw.Length);
            _audioBuf.AddSamples(raw, 0, raw.Length);
        }
        catch { }
    }

    private async Task PingLoopAsync(CancellationToken ct)
    {
        byte[] ts = new byte[8];
        while (!ct.IsCancellationRequested && _connected)
        {
            try
            {
                BinaryPrimitives.WriteInt64BigEndian(ts, Environment.TickCount64);
                await WriteTcpPacketAsync(PKT_PING, ts, ct).ConfigureAwait(false);
                await Task.Delay(1500, ct).ConfigureAwait(false);
            }
            catch { break; }
        }
    }

    // ==================== INPUT FORWARDING ====================

    private void SendInputPacket(byte[] payload, bool preferUdp = false)
    {
        if (!_connected) return;
        if (preferUdp && _udp != null && _udpServerEp != null)
        {
            try
            {
                byte[] pkt = new byte[8 + payload.Length];
                pkt[0] = (byte)'M'; pkt[1] = (byte)'S'; pkt[2] = (byte)'I'; pkt[3] = (byte)'1';
                BinaryPrimitives.WriteUInt32BigEndian(pkt.AsSpan(4, 4), _sessionToken);
                Buffer.BlockCopy(payload, 0, pkt, 8, payload.Length);
                _udp.Send(pkt, pkt.Length, _udpServerEp);
                return;
            }
            catch { }
        }
        _ = Task.Run(() => WriteTcpPacketAsync(PKT_INPUT, payload, _cts.Token));
    }

    private void Video_MouseMove(object sender, System.Windows.Input.MouseEventArgs e)
    {
        if (!_connected || ImgVideo.ActualWidth <= 0 || ImgVideo.ActualHeight <= 0) return;
        var pos = e.GetPosition(ImgVideo);
        short mx = (short)Math.Clamp(Math.Round(pos.X / ImgVideo.ActualWidth * _videoW), 0, _videoW - 1);
        short my = (short)Math.Clamp(Math.Round(pos.Y / ImgVideo.ActualHeight * _videoH), 0, _videoH - 1);
        byte[] p = new byte[9];
        p[0] = 1; // IN_ABS_MOUSE
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), mx);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), my);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(5, 2), (short)_videoW);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(7, 2), (short)_videoH);
        SendInputPacket(p, preferUdp: true);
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
        SendInputPacket(new byte[] { 3, b, (byte)(down ? 1 : 0) });
    }

    private void Video_MouseWheel(object sender, MouseWheelEventArgs e)
    {
        byte[] p = new byte[5];
        p[0] = 4;
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(1, 2), (short)e.Delta);
        BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(3, 2), 0);
        SendInputPacket(p, preferUdp: true);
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
        SendInputPacket(p);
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
        SendInputPacket(p);
        e.Handled = true;
    }

    private void BtnReqIdr_Click(object sender, RoutedEventArgs e)
    {
        _ = Task.Run(() => WriteTcpPacketAsync(PKT_REQ_IDR, Array.Empty<byte>(), _cts.Token));
    }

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

    private async Task WriteTcpPacketAsync(byte type, byte[] payload, CancellationToken ct)
    {
        if (_stream == null) return;
        await _tcpWriteLock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            byte[] hdr = new byte[5];
            hdr[0] = type;
            BinaryPrimitives.WriteInt32BigEndian(hdr.AsSpan(1, 4), payload.Length);
            await _stream.WriteAsync(hdr, ct).ConfigureAwait(false);
            if (payload.Length > 0) await _stream.WriteAsync(payload, ct).ConfigureAwait(false);
        }
        catch { }
        finally { _tcpWriteLock.Release(); }
    }

    private static async Task<(byte Type, byte[]? Payload)> ReadTcpPacketAsync(NetworkStream stream, CancellationToken ct)
    {
        byte[] hdr = new byte[5];
        int got = 0;
        while (got < 5)
        {
            int r = await stream.ReadAsync(hdr.AsMemory(got, 5 - got), ct).ConfigureAwait(false);
            if (r <= 0) return (0, null);
            got += r;
        }
        byte type = hdr[0];
        int len = BinaryPrimitives.ReadInt32BigEndian(hdr.AsSpan(1, 4));
        if (len < 0 || len > 16 * 1024 * 1024) return (0, null);
        if (len == 0) return (type, Array.Empty<byte>());
        byte[] data = new byte[len];
        got = 0;
        while (got < len)
        {
            int r = await stream.ReadAsync(data.AsMemory(got, len - got), ct).ConfigureAwait(false);
            if (r <= 0) return (0, null);
            got += r;
        }
        return (type, data);
    }

    private void Cleanup()
    {
        _connected = false;
        _statsTimer.Stop();
        try { _cts.Cancel(); } catch { }
        try { _decodeSignal.Set(); } catch { }
        try { _waveOut?.Stop(); _waveOut?.Dispose(); } catch { }
        try { _tcp?.Close(); _tcp?.Dispose(); } catch { }
        try { _udp?.Close(); _udp?.Dispose(); } catch { }
    }
}
