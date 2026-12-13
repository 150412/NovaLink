using System.IO.Compression;
using System.Reflection;
using System.Text;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

public sealed class EmbeddedRuntimeExtractor
{
    private readonly SettingsStore _settings;
    private readonly Action<string> _log;

    public string SunshineDir { get; }
    public string FrpDir { get; }
    public string EasyTierDir { get; }
    public string MoonlightDir { get; }
    public string VddDir { get; }
    public string AndroidApkPath { get; }

    public string SunshineExePath => Path.Combine(SunshineDir, "sunshine.exe");
    public string FrpcExePath => Path.Combine(FrpDir, "frpc.exe");
    public string EasyTierExePath => Path.Combine(EasyTierDir, "easytier-core.exe");
    public string EasyTierCliPath => Path.Combine(EasyTierDir, "easytier-cli.exe");
    public string MoonlightExePath => Path.Combine(MoonlightDir, "Moonlight.exe");
    public string VddInfPath => Path.Combine(VddDir, "MttVDD.inf");

    public EmbeddedRuntimeExtractor(SettingsStore settings, Action<string> log)
    {
        _settings = settings;
        _log = log;

        SunshineDir = Path.Combine(_settings.RuntimeDirectory, "sunshine");
        FrpDir = Path.Combine(_settings.RuntimeDirectory, "frp");
        EasyTierDir = Path.Combine(_settings.RuntimeDirectory, "easytier");
        MoonlightDir = Path.Combine(_settings.RuntimeDirectory, "moonlight");
        VddDir = Path.Combine(_settings.RuntimeDirectory, "vdd");
        AndroidApkPath = Path.Combine(_settings.RuntimeDirectory, "MoonShineLink-Android.apk");
    }

    public void EnsureExtracted()
    {
        string stampPath = Path.Combine(_settings.RuntimeDirectory, "runtime.stamp");
        string expectedStamp = ComputeRuntimeStamp();

        bool allPresent = File.Exists(EasyTierExePath)
                          && File.Exists(Path.Combine(EasyTierDir, "wintun.dll"))
                          && File.Exists(VddInfPath)
                          && File.Exists(AndroidApkPath)
                          && File.Exists(stampPath)
                          && string.Equals(File.ReadAllText(stampPath).Trim(), expectedStamp, StringComparison.Ordinal);

        if (allPresent)
        {
            _log("运行时内核缓存命中，跳过重复解压（单进程内置串流模式，无需外部 Sunshine）");
            return;
        }

        _log("首次启动/版本升级：正在安全校验并释放内置 EasyTier VPN / 虚拟显示器驱动 / 安卓 APK...");
        ExtractZipPayloadSafe("easytier-win64.zip", EasyTierDir);
        ExtractZipPayloadSafe("vdd-win64.zip", VddDir);
        ExtractFilePayloadSafe("MoonShineLink-Android.apk", AndroidApkPath);

        try { File.WriteAllText(stampPath, expectedStamp, new UTF8Encoding(false)); } catch { }
        _log("内置引擎自释放完成");
    }

    private string ComputeRuntimeStamp()
    {
        var asm = Assembly.GetExecutingAssembly();
        string ver = asm.GetName().Version?.ToString() ?? "6.0.2";
        long lenSum = 0;
        foreach (var name in new[] { "easytier-win64.zip", "vdd-win64.zip", "MoonShineLink-Android.apk" })
        {
            using var s = OpenPayloadStream(name);
            if (s != null) lenSum += s.Length;
        }
        return $"{ver}:{lenSum}";
    }

    /// <summary>
    /// Extracts zip payload non-destructively: skips files that already exist with exact matching byte size
    /// (prevents Windows kernel locks on WinDivert64.sys / wintun.dll during upgrades from aborting startup!).
    /// </summary>
    private void ExtractZipPayloadSafe(string payloadName, string targetDir)
    {
        using var stream = OpenPayloadStream(payloadName);
        if (stream == null)
        {
            _log($"[自释放提示] 未找到内置资源包: {payloadName}");
            return;
        }

        Directory.CreateDirectory(targetDir);
        using var archive = new ZipArchive(stream, ZipArchiveMode.Read, leaveOpen: false);
        foreach (var entry in archive.Entries)
        {
            if (string.IsNullOrEmpty(entry.Name)) continue;
            string destPath = Path.GetFullPath(Path.Combine(targetDir, entry.FullName));
            if (!destPath.StartsWith(Path.GetFullPath(targetDir), StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }
            Directory.CreateDirectory(Path.GetDirectoryName(destPath)!);

            // If file already exists with identical byte length, skip touching it (avoids WinDivert/wintun file lock crashes!)
            if (File.Exists(destPath))
            {
                try
                {
                    if (new FileInfo(destPath).Length == entry.Length)
                    {
                        continue;
                    }
                }
                catch { }
            }

            Exception? lastEx = null;
            for (int attempt = 0; attempt < 3; attempt++)
            {
                try
                {
                    entry.ExtractToFile(destPath, overwrite: true);
                    lastEx = null;
                    break;
                }
                catch (IOException ex)
                {
                    lastEx = ex;
                    Thread.Sleep(250);
                }
            }
            if (lastEx != null)
            {
                _log($"[自释放跳过占用文件] {entry.Name}: {lastEx.Message}");
            }
        }
    }

    private void ExtractFilePayloadSafe(string payloadName, string destPath)
    {
        using var stream = OpenPayloadStream(payloadName);
        if (stream == null) return;
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(destPath)!);
            if (File.Exists(destPath) && new FileInfo(destPath).Length == stream.Length)
            {
                return;
            }
            using var fs = new FileStream(destPath, FileMode.Create, FileAccess.Write, FileShare.Read);
            stream.CopyTo(fs);
        }
        catch (Exception ex)
        {
            _log($"[自释放提示] 写入 {payloadName} 跳过: {ex.Message}");
        }
    }

    private Stream? OpenPayloadStream(string fileName)
    {
        var asm = Assembly.GetExecutingAssembly();
        string? resName = asm.GetManifestResourceNames()
            .FirstOrDefault(n => n.EndsWith("." + fileName, StringComparison.OrdinalIgnoreCase)
                              || n.EndsWith(fileName, StringComparison.OrdinalIgnoreCase));
        if (resName != null)
        {
            return asm.GetManifestResourceStream(resName);
        }

        string[] diskCandidates =
        {
            Path.Combine(AppContext.BaseDirectory, "payload", fileName),
            Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "..", "..", "..", "payload", fileName)),
            Path.Combine(Directory.GetCurrentDirectory(), "payload", fileName)
        };
        foreach (string path in diskCandidates)
        {
            if (File.Exists(path))
            {
                return File.OpenRead(path);
            }
        }
        return null;
    }
}
