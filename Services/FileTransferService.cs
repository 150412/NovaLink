using System.Net.Http;
using System.Text;
using System.Text.Json;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

public sealed class TransferItemRecord
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N")[..10];
    public string FileName { get; set; } = "";
    public string FullPath { get; set; } = "";
    public long SizeBytes { get; set; }
    public string Direction { get; set; } = "send"; // send (PC shared -> remote) | receive (remote -> PC)
    public string PeerName { get; set; } = "本机共享";
    public string Status { get; set; } = "已完成";
    public DateTime TimestampUtc { get; set; } = DateTime.UtcNow;

    public string FormattedSize
    {
        get
        {
            if (SizeBytes < 1024) return $"{SizeBytes} B";
            if (SizeBytes < 1024 * 1024) return $"{SizeBytes / 1024.0:0.0} KB";
            if (SizeBytes < 1024L * 1024 * 1024) return $"{SizeBytes / (1024.0 * 1024.0):0.00} MB";
            return $"{SizeBytes / (1024.0 * 1024.0 * 1024.0):0.00} GB";
        }
    }
}

public sealed class FileTransferService
{
    private readonly SettingsStore _settings;
    private readonly Action<string> _log;
    private readonly object _lock = new();
    private readonly string _historyPath;
    private List<TransferItemRecord> _records = new();

    public event Action? RecordsChanged;

    public FileTransferService(SettingsStore settings, Action<string> log)
    {
        _settings = settings;
        _log = log;
        _historyPath = Path.Combine(_settings.DataDirectory, "transfer-history.json");
        LoadHistory();
    }

    public List<TransferItemRecord> GetRecordsSnapshot()
    {
        lock (_lock)
        {
            return _records.ToList();
        }
    }

    public List<TransferItemRecord> GetSharedOutgoingFiles()
    {
        lock (_lock)
        {
            return _records
                .Where(r => r.Direction == "send" && !string.IsNullOrEmpty(r.FullPath) && File.Exists(r.FullPath))
                .ToList();
        }
    }

    public TransferItemRecord? FindById(string id)
    {
        lock (_lock)
        {
            return _records.FirstOrDefault(r => string.Equals(r.Id, id, StringComparison.OrdinalIgnoreCase));
        }
    }

    public TransferItemRecord StageOutgoingFile(string filePath)
    {
        if (!File.Exists(filePath))
        {
            throw new FileNotFoundException("文件不存在", filePath);
        }
        var fi = new FileInfo(filePath);
        var rec = new TransferItemRecord
        {
            FileName = fi.Name,
            FullPath = fi.FullName,
            SizeBytes = fi.Length,
            Direction = "send",
            PeerName = "可供手机/远端下载",
            Status = "已共享待取",
            TimestampUtc = DateTime.UtcNow
        };
        lock (_lock)
        {
            _records.Insert(0, rec);
            if (_records.Count > 100) _records = _records.Take(100).ToList();
            SaveHistoryInternal();
        }
        _log($"[文件传输] 已添加共享文件: {fi.Name} ({rec.FormattedSize})");
        RecordsChanged?.Invoke();
        return rec;
    }

    public async Task<TransferItemRecord> SaveIncomingStreamAsync(string rawFileName, Stream contentStream, string peerName, CancellationToken ct = default)
    {
        string folder = _settings.Current.EffectiveReceiveFolder;
        Directory.CreateDirectory(folder);

        string safeName = Path.GetFileName(rawFileName ?? "received_file.bin");
        foreach (char invalid in Path.GetInvalidFileNameChars())
        {
            safeName = safeName.Replace(invalid, '_');
        }
        if (string.IsNullOrWhiteSpace(safeName)) safeName = $"file_{DateTime.Now:yyyyMMdd_HHmmss}.bin";

        string destPath = Path.Combine(folder, safeName);
        if (File.Exists(destPath))
        {
            string stem = Path.GetFileNameWithoutExtension(safeName);
            string ext = Path.GetExtension(safeName);
            destPath = Path.Combine(folder, $"{stem}_{DateTime.Now:HHmmss}{ext}");
        }

        long totalBytes = 0;
        await using (var fs = new FileStream(destPath, FileMode.Create, FileAccess.Write, FileShare.None, 81920, useAsync: true))
        {
            byte[] buf = new byte[81920];
            int n;
            while ((n = await contentStream.ReadAsync(buf, ct)) > 0)
            {
                await fs.WriteAsync(buf.AsMemory(0, n), ct);
                totalBytes += n;
            }
        }

        var rec = new TransferItemRecord
        {
            FileName = Path.GetFileName(destPath),
            FullPath = destPath,
            SizeBytes = totalBytes,
            Direction = "receive",
            PeerName = string.IsNullOrWhiteSpace(peerName) ? "远程设备" : peerName,
            Status = "接收完成",
            TimestampUtc = DateTime.UtcNow
        };
        lock (_lock)
        {
            _records.Insert(0, rec);
            if (_records.Count > 100) _records = _records.Take(100).ToList();
            SaveHistoryInternal();
        }
        _log($"[文件传输] 已接收来自 {rec.PeerName} 的文件: {rec.FileName} ({rec.FormattedSize}) -> {destPath}");
        RecordsChanged?.Invoke();
        return rec;
    }

    public async Task<TransferItemRecord> SendFileToRemoteHostAsync(string host, int coordPort, string auth, string filePath, CancellationToken ct = default)
    {
        if (!File.Exists(filePath)) throw new FileNotFoundException("文件不存在", filePath);
        var fi = new FileInfo(filePath);
        using var http = new HttpClient { Timeout = TimeSpan.FromMinutes(10) };
        string url = $"http://{host}:{coordPort}/api/v1/files/upload?name={Uri.EscapeDataString(fi.Name)}&peer={Uri.EscapeDataString(_settings.Current.EffectiveDeviceName)}&auth={Uri.EscapeDataString(auth ?? "")}";
        await using var fs = File.OpenRead(filePath);
        using var content = new StreamContent(fs);
        content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("application/octet-stream");
        using var resp = await http.PostAsync(url, content, ct);
        string body = await resp.Content.ReadAsStringAsync(ct);
        if (!resp.IsSuccessStatusCode)
        {
            throw new IOException($"远端拒收文件 ({(int)resp.StatusCode}): {body}");
        }

        var rec = new TransferItemRecord
        {
            FileName = fi.Name,
            FullPath = fi.FullName,
            SizeBytes = fi.Length,
            Direction = "send",
            PeerName = host,
            Status = "发送成功",
            TimestampUtc = DateTime.UtcNow
        };
        lock (_lock)
        {
            _records.Insert(0, rec);
            SaveHistoryInternal();
        }
        _log($"[文件传输] 已发送 {fi.Name} ({rec.FormattedSize}) 到 {host}");
        RecordsChanged?.Invoke();
        return rec;
    }

    public bool RemoveRecord(string id)
    {
        if (string.IsNullOrWhiteSpace(id)) return false;
        bool removed = false;
        lock (_lock)
        {
            int count = _records.RemoveAll(r => string.Equals(r.Id, id.Trim(), StringComparison.OrdinalIgnoreCase));
            if (count > 0)
            {
                removed = true;
                SaveHistoryInternal();
            }
        }
        if (removed)
        {
            _log($"[文件传输] 已移除传输记录: {id}");
            RecordsChanged?.Invoke();
        }
        return removed;
    }

    public void ClearHistory()
    {
        lock (_lock)
        {
            _records.Clear();
            SaveHistoryInternal();
        }
        RecordsChanged?.Invoke();
    }

    private void LoadHistory()
    {
        lock (_lock)
        {
            try
            {
                if (File.Exists(_historyPath))
                {
                    var list = JsonSerializer.Deserialize<List<TransferItemRecord>>(File.ReadAllText(_historyPath, Encoding.UTF8));
                    if (list != null) _records = list;
                }
            }
            catch { }
        }
    }

    private void SaveHistoryInternal()
    {
        try
        {
            File.WriteAllText(_historyPath, JsonSerializer.Serialize(_records, new JsonSerializerOptions { WriteIndented = true }), new UTF8Encoding(false));
        }
        catch { }
    }
}
