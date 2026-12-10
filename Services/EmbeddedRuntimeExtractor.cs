using System.IO.Compression;
using System.Reflection;
using System.Security.Cryptography;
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

        bool allPresent = File.Exists(SunshineExePath)
                          && File.Exists(FrpcExePath)
                          && File.Exists(EasyTierExePath)
                          && File.Exists(MoonlightExePath)
                          && File.Exists(VddInfPath)
                          && File.Exists(AndroidApkPath)
                          && File.Exists(stampPath)
                          && string.Equals(File.ReadAllText(stampPath).Trim(), expectedStamp, StringComparison.Ordinal);

        if (allPresent)
        {
            _log("运行时内核缓存命中，跳过重复解压");
            return;
        }

        _log("首次启动/版本升级：正在自释放内置 Sunshine / FRP v0.72 内网穿透 / Moonlight / 虚拟显示器驱动 / APK...");
        ExtractZipPayload("sunshine-win64.zip", SunshineDir);
        ExtractZipPayload("frp-win64.zip", FrpDir);
        ExtractZipPayload("easytier-win64.zip", EasyTierDir);
        ExtractZipPayload("moonlight-win64.zip", MoonlightDir);
        ExtractZipPayload("vdd-win64.zip", VddDir);
        ExtractFilePayload("MoonShineLink-Android.apk", AndroidApkPath);

        File.WriteAllText(stampPath, expectedStamp, new UTF8Encoding(false));
        _log("内置引擎自释放完成");
    }

    private string ComputeRuntimeStamp()
    {
        var asm = Assembly.GetExecutingAssembly();
        string ver = asm.GetName().Version?.ToString() ?? "1.0.1";
        long lenSum = 0;
        foreach (var name in new[] { "sunshine-win64.zip", "frp-win64.zip", "easytier-win64.zip", "moonlight-win64.zip", "vdd-win64.zip", "MoonShineLink-Android.apk" })
        {
            using var s = OpenPayloadStream(name);
            if (s != null) lenSum += s.Length;
        }
        return $"{ver}:{lenSum}";
    }

    private void ExtractZipPayload(string payloadName, string targetDir)
    {
        using var stream = OpenPayloadStream(payloadName)
            ?? throw new FileNotFoundException($"未找到内置资源或旁路包: {payloadName}");

        if (Directory.Exists(targetDir))
        {
            Directory.Delete(targetDir, recursive: true);
        }
        Directory.CreateDirectory(targetDir);

        using var archive = new ZipArchive(stream, ZipArchiveMode.Read, leaveOpen: false);
        foreach (var entry in archive.Entries)
        {
            if (string.IsNullOrEmpty(entry.Name)) continue;
            string destPath = Path.GetFullPath(Path.Combine(targetDir, entry.FullName));
            if (!destPath.StartsWith(Path.GetFullPath(targetDir), StringComparison.OrdinalIgnoreCase))
            {
                throw new InvalidDataException("Invalid zip entry path: " + entry.FullName);
            }
            Directory.CreateDirectory(Path.GetDirectoryName(destPath)!);
            entry.ExtractToFile(destPath, overwrite: true);
        }
    }

    private void ExtractFilePayload(string payloadName, string destPath)
    {
        using var stream = OpenPayloadStream(payloadName)
            ?? throw new FileNotFoundException($"未找到内置资源或旁路包: {payloadName}");
        Directory.CreateDirectory(Path.GetDirectoryName(destPath)!);
        using var fs = new FileStream(destPath, FileMode.Create, FileAccess.Write, FileShare.None);
        stream.CopyTo(fs);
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
