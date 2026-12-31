using System.IO.Compression;
using System.Reflection;
using System.Text;
using MoonShineLink.Config;

namespace MoonShineLink.Services;

public sealed class EmbeddedRuntimeExtractor
{
    private readonly SettingsStore _settings;
    private readonly Action<string> _log;
    private readonly bool _isServiceHost;

    public string VddDir { get; }
    public string AndroidApkPath { get; }
    public string VddInfPath => Path.Combine(VddDir, "MttVDD.inf");

    public EmbeddedRuntimeExtractor(SettingsStore settings, Action<string> log, bool isServiceHost = false)
    {
        _settings = settings;
        _log = log;
        _isServiceHost = isServiceHost;

        string baseRuntime = isServiceHost
            ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "NovaLink", "runtime")
            : _settings.RuntimeDirectory;
        VddDir = Path.Combine(baseRuntime, "vdd");
        AndroidApkPath = Path.Combine(baseRuntime, "MoonShineLink-Android.apk");
    }

    public void EnsureExtracted()
    {
        string targetRuntimeDir = Path.GetDirectoryName(VddDir) ?? _settings.RuntimeDirectory;
        string stampPath = Path.Combine(targetRuntimeDir, "runtime.stamp");
        string expectedStamp = ComputeRuntimeStamp();

        bool allPresent = File.Exists(VddInfPath)
                          && File.Exists(AndroidApkPath)
                          && File.Exists(stampPath)
                          && string.Equals(File.ReadAllText(stampPath).Trim(), expectedStamp, StringComparison.Ordinal);

        if (allPresent)
        {
            _log("运行时组件缓存命中（UltraLink v7 单进程原生引擎，零外部 VPN/Sunshine 依赖）");
            return;
        }

        _log("首次启动/版本升级：正在安全释放 2K 120Hz 虚拟显示器驱动与安卓 APK...");
        ExtractZipPayloadSafe("vdd-win64.zip", VddDir);
        ExtractFilePayloadSafe("MoonShineLink-Android.apk", AndroidApkPath);

        try { File.WriteAllText(stampPath, expectedStamp, new UTF8Encoding(false)); } catch { }
        _log("内置组件释放完成");
    }

    private string ComputeRuntimeStamp()
    {
        var asm = Assembly.GetExecutingAssembly();
        string ver = asm.GetName().Version?.ToString() ?? "7.0.0.0";
        long lenSum = 0;
        foreach (var name in new[] { "vdd-win64.zip", "MoonShineLink-Android.apk" })
        {
            using var s = OpenPayloadStream(name);
            if (s != null) lenSum += s.Length;
        }
        return $"{ver}:{lenSum}";
    }

    private void ExtractZipPayloadSafe(string payloadName, string targetDir)
    {
        using var stream = OpenPayloadStream(payloadName);
        if (stream == null)
        {
            _log($"[自释放提示] 未找到内置资源包: {payloadName}");
            return;
        }

        Directory.CreateDirectory(targetDir);
        string fullTargetPrefix = Path.GetFullPath(targetDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar) + Path.DirectorySeparatorChar;
        using var archive = new ZipArchive(stream, ZipArchiveMode.Read, leaveOpen: false);
        foreach (var entry in archive.Entries)
        {
            if (string.IsNullOrEmpty(entry.Name)) continue;
            string destPath = Path.GetFullPath(Path.Combine(targetDir, entry.FullName));
            if (!destPath.StartsWith(fullTargetPrefix, StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }
            Directory.CreateDirectory(Path.GetDirectoryName(destPath)!);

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

        if (_isServiceHost) return null;
        string[] diskCandidates =
        {
            Path.Combine(AppContext.BaseDirectory, "payload", fileName),
            Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "..", "..", "..", "payload", fileName))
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
