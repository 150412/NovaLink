$ErrorActionPreference = 'Stop'

[System.Net.ServicePointManager]::DefaultConnectionLimit = 64
[System.Net.ServicePointManager]::SecurityProtocol = [System.Net.SecurityProtocolType]::Tls12

Add-Type -ReferencedAssemblies System.Net.Http -TypeDefinition @"
using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Threading;
using System.Threading.Tasks;

public static class FastRangeDownloader
{
    public static void Download(string url, string destPath, int concurrency = 24)
    {
        var handler = new HttpClientHandler
        {
            AllowAutoRedirect = true,
            AutomaticDecompression = DecompressionMethods.None,
            UseProxy = false
        };
        using (var client = new HttpClient(handler))
        {
            client.Timeout = TimeSpan.FromSeconds(120);
            client.DefaultRequestHeaders.UserAgent.ParseAdd("MoonShineLink-Fetcher/1.0");

            // Resolve final URL and content length via HEAD (fallback GET range 0-0)
            Uri finalUri = new Uri(url);
            long totalLen = -1;
            bool acceptRanges = false;

            using (var headReq = new HttpRequestMessage(HttpMethod.Head, url))
            using (var headResp = client.SendAsync(headReq, HttpCompletionOption.ResponseHeadersRead).GetAwaiter().GetResult())
            {
                headResp.EnsureSuccessStatusCode();
                finalUri = headResp.RequestMessage.RequestUri;
                if (headResp.Content.Headers.ContentLength.HasValue)
                    totalLen = headResp.Content.Headers.ContentLength.Value;
                acceptRanges = headResp.Headers.AcceptRanges.Contains("bytes");
            }

            if (totalLen <= 0 || !acceptRanges || totalLen < 1024 * 1024)
            {
                using (var resp = client.GetAsync(finalUri, HttpCompletionOption.ResponseHeadersRead).GetAwaiter().GetResult())
                {
                    resp.EnsureSuccessStatusCode();
                    using (var fs = new FileStream(destPath, FileMode.Create, FileAccess.Write, FileShare.None))
                    {
                        resp.Content.CopyToAsync(fs).GetAwaiter().GetResult();
                    }
                }
                return;
            }

            const long chunkSize = 512 * 1024; // 512 KB chunks for fast load-balancing
            var chunks = new List<Tuple<long, long>>();
            for (long start = 0; start < totalLen; start += chunkSize)
            {
                long end = Math.Min(totalLen - 1, start + chunkSize - 1);
                chunks.Add(Tuple.Create(start, end));
            }

            using (var fs = new FileStream(destPath, FileMode.Create, FileAccess.Write, FileShare.ReadWrite))
            {
                fs.SetLength(totalLen);
            }

            int nextIdx = -1;
            long completedBytes = 0;
            var errors = new List<Exception>();
            var writeLock = new object();

            var tasks = new List<Task>();
            int workerCount = Math.Min(concurrency, chunks.Count);
            for (int w = 0; w < workerCount; w++)
            {
                tasks.Add(Task.Run(async () =>
                {
                    while (true)
                    {
                        int idx = Interlocked.Increment(ref nextIdx);
                        if (idx >= chunks.Count) break;
                        var range = chunks[idx];
                        Exception lastErr = null;
                        bool ok = false;
                        for (int attempt = 1; attempt <= 5 && !ok; attempt++)
                        {
                            try
                            {
                                using (var req = new HttpRequestMessage(HttpMethod.Get, finalUri))
                                {
                                    req.Headers.Range = new RangeHeaderValue(range.Item1, range.Item2);
                                    using (var cts = new CancellationTokenSource(TimeSpan.FromSeconds(35)))
                                    using (var resp = await client.SendAsync(req, HttpCompletionOption.ResponseContentRead, cts.Token).ConfigureAwait(false))
                                    {
                                        resp.EnsureSuccessStatusCode();
                                        byte[] data = await resp.Content.ReadAsByteArrayAsync().ConfigureAwait(false);
                                        long expected = range.Item2 - range.Item1 + 1;
                                        if (data.Length != expected)
                                            throw new IOException("Chunk size mismatch: got " + data.Length + " expected " + expected);

                                        lock (writeLock)
                                        {
                                            using (var fs = new FileStream(destPath, FileMode.Open, FileAccess.Write, FileShare.ReadWrite))
                                            {
                                                fs.Seek(range.Item1, SeekOrigin.Begin);
                                                fs.Write(data, 0, data.Length);
                                            }
                                        }
                                        Interlocked.Add(ref completedBytes, data.Length);
                                        ok = true;
                                    }
                                }
                            }
                            catch (Exception ex)
                            {
                                lastErr = ex;
                            }
                            if (!ok)
                            {
                                await Task.Delay(300 * attempt).ConfigureAwait(false);
                            }
                        }
                        if (!ok)
                        {
                            lock (errors) { errors.Add(lastErr); }
                            break;
                        }
                    }
                }));
            }

            Task.WaitAll(tasks.ToArray());
            if (errors.Count > 0)
            {
                throw new AggregateException("Range download failed", errors);
            }
            if (completedBytes != totalLen)
            {
                throw new IOException("Incomplete file: " + completedBytes + " / " + totalLen);
            }
        }
    }
}
"@

$RootDir = Split-Path -Parent $PSScriptRoot
$CacheDir = Join-Path $RootDir '.cache'
$PayloadDir = Join-Path $RootDir 'payload'
$JniLibsDir = Join-Path $RootDir 'android\jniLibs'
$AndroidLibsDir = Join-Path $RootDir 'android\libs'

New-Item -ItemType Directory -Path $CacheDir, $PayloadDir, $JniLibsDir, $AndroidLibsDir -Force | Out-Null

function Download-Cached {
    param(
        [string]$Url,
        [string]$FileName
    )
    $dest = Join-Path $CacheDir $FileName
    if ((Test-Path $dest) -and ((Get-Item $dest).Length -gt 1024)) {
        Write-Host "[CACHE HIT] $FileName ($((Get-Item $dest).Length) bytes)"
        return $dest
    }
    Write-Host "[DOWNLOAD] $Url -> $FileName"
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $tmp = "$dest.part"
    if (Test-Path $tmp) { Remove-Item $tmp -Force }
    [FastRangeDownloader]::Download($Url, $tmp, 24)
    $sw.Stop()
    if (-not (Test-Path $tmp) -or ((Get-Item $tmp).Length -le 1024)) {
        throw "Downloaded file too small or missing: $tmp"
    }
    Move-Item $tmp $dest -Force
    $size = (Get-Item $dest).Length
    $mbps = [math]::Round(($size / 1MB) / [math]::Max(0.1, $sw.Elapsed.TotalSeconds), 2)
    Write-Host "[DOWNLOADED] $FileName ($size bytes in $([math]::Round($sw.Elapsed.TotalSeconds, 1))s, $mbps MB/s)"
    return $dest
}

$sunshineZip = Download-Cached `
    -Url 'https://github.com/LizardByte/Sunshine/releases/download/v2026.1209.32134/Sunshine-Windows-AMD64-lite.zip' `
    -FileName 'Sunshine-v2026.1209.32134-Windows-AMD64-lite.zip'

$easytierZip = Download-Cached `
    -Url 'https://github.com/EasyTier/EasyTier/releases/download/v2.6.4/easytier-windows-x86_64-v2.6.4.zip' `
    -FileName 'easytier-windows-x86_64-v2.6.4.zip'

$moonlightWinZip = Download-Cached `
    -Url 'https://github.com/moonlight-stream/moonlight-qt/releases/download/v6.2.0/MoonlightPortable-x64-6.2.0.zip' `
    -FileName 'MoonlightPortable-x64-6.2.0.zip'

$moonlightApk = Download-Cached `
    -Url 'https://github.com/moonlight-stream/moonlight-android/releases/download/v12.2/app-nonRoot-release.apk' `
    -FileName 'moonlight-android-v12.2.apk'

$easytierApk = Download-Cached `
    -Url 'https://github.com/xihale/easytier-android/releases/download/v0.2.5/EasyTierAndroid-0.2.5-arm64-v8a.apk' `
    -FileName 'EasyTierAndroid-0.2.5-arm64-v8a.apk'

$zxingJar = Download-Cached `
    -Url 'https://repo1.maven.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar' `
    -FileName 'zxing-core-3.5.3.jar'

$vddZip = Download-Cached `
    -Url 'https://github.com/VirtualDrivers/Virtual-Display-Driver/releases/download/26.12.3/VirtualDisplayDriver-x64.Driver.Only.zip' `
    -FileName 'VirtualDisplayDriver-26.12.3-x64.zip'

$frpZip = Download-Cached `
    -Url 'https://github.com/fatedier/frp/releases/download/v0.72.0/frp_0.72.0_windows_amd64.zip' `
    -FileName 'frp_0.72.0_windows_amd64.zip'

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$WorkTemp = Join-Path $CacheDir 'inspect'
if (Test-Path $WorkTemp) { Remove-Item $WorkTemp -Recurse -Force }
New-Item -ItemType Directory -Path $WorkTemp -Force | Out-Null

# 1. Inspect & repackage Sunshine
Write-Output '=== Inspecting Sunshine ==='
$sunExtract = Join-Path $WorkTemp 'sunshine'
[System.IO.Compression.ZipFile]::ExtractToDirectory($sunshineZip, $sunExtract)
$sunExe = Get-ChildItem $sunExtract -Filter 'sunshine.exe' -Recurse | Select-Object -First 1
if (-not $sunExe) { throw 'sunshine.exe not found inside archive' }
$sunRoot = $sunExe.Directory.FullName
Write-Output "Sunshine root: $sunRoot"
Get-ChildItem $sunRoot | Select-Object Name, Mode, Length | Format-Table -AutoSize | Out-String | Write-Output
Write-Output '--- sunshine.exe --help ---'
$sunHelp = & $sunExe.FullName --help 2>&1 | Out-String
Write-Output $sunHelp

$payloadSunshine = Join-Path $PayloadDir 'sunshine-win64.zip'
if (Test-Path $payloadSunshine) { Remove-Item $payloadSunshine -Force }
[System.IO.Compression.ZipFile]::CreateFromDirectory($sunRoot, $payloadSunshine, [System.IO.Compression.CompressionLevel]::Optimal, $false)
Write-Output "Created $payloadSunshine ($([math]::Round((Get-Item $payloadSunshine).Length / 1MB, 2)) MB)"

# 2. Inspect & repackage EasyTier Windows
Write-Output '=== Inspecting EasyTier Windows ==='
$etExtract = Join-Path $WorkTemp 'easytier'
[System.IO.Compression.ZipFile]::ExtractToDirectory($easytierZip, $etExtract)
$etExe = Get-ChildItem $etExtract -Filter 'easytier-core.exe' -Recurse | Select-Object -First 1
if (-not $etExe) { throw 'easytier-core.exe not found inside archive' }
$etRoot = $etExe.Directory.FullName
Get-ChildItem $etRoot | Select-Object Name, Length | Format-Table -AutoSize | Out-String | Write-Output
Write-Output '--- easytier-core.exe --version ---'
& $etExe.FullName --version 2>&1 | Out-String | Write-Output

$payloadEasytier = Join-Path $PayloadDir 'easytier-win64.zip'
if (Test-Path $payloadEasytier) { Remove-Item $payloadEasytier -Force }
[System.IO.Compression.ZipFile]::CreateFromDirectory($etRoot, $payloadEasytier, [System.IO.Compression.CompressionLevel]::Optimal, $false)
Write-Output "Created $payloadEasytier ($([math]::Round((Get-Item $payloadEasytier).Length / 1MB, 2)) MB)"

# 3. Inspect & repackage Moonlight Portable Windows
Write-Output '=== Inspecting Moonlight Portable Windows ==='
$mlExtract = Join-Path $WorkTemp 'moonlight'
[System.IO.Compression.ZipFile]::ExtractToDirectory($moonlightWinZip, $mlExtract)
$mlExe = Get-ChildItem $mlExtract -Filter 'Moonlight.exe' -Recurse | Select-Object -First 1
if (-not $mlExe) { throw 'Moonlight.exe not found inside archive' }
$mlRoot = $mlExe.Directory.FullName
Write-Output "Moonlight root: $mlRoot"
Get-ChildItem $mlRoot | Select-Object Name, Mode, Length | Format-Table -AutoSize | Out-String | Write-Output

$payloadMoonlight = Join-Path $PayloadDir 'moonlight-win64.zip'
if (Test-Path $payloadMoonlight) { Remove-Item $payloadMoonlight -Force }
[System.IO.Compression.ZipFile]::CreateFromDirectory($mlRoot, $payloadMoonlight, [System.IO.Compression.CompressionLevel]::Optimal, $false)
Write-Output "Created $payloadMoonlight ($([math]::Round((Get-Item $payloadMoonlight).Length / 1MB, 2)) MB)"

# 4. Extract Moonlight Android native .so
Write-Output '=== Extracting Moonlight Android .so ==='
$mlApkZip = [System.IO.Compression.ZipFile]::OpenRead($moonlightApk)
try {
    foreach ($abi in @('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86')) {
        $abiDir = Join-Path $JniLibsDir $abi
        New-Item -ItemType Directory -Path $abiDir -Force | Out-Null
        $prefix = "lib/$abi/"
        $entries = $mlApkZip.Entries | Where-Object { $_.FullName.StartsWith($prefix) -and $_.FullName.EndsWith('.so') }
        foreach ($entry in $entries) {
            $outSo = Join-Path $abiDir ([System.IO.Path]::GetFileName($entry.FullName))
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $outSo, $true)
            Write-Output "  Extracted $abi/$([System.IO.Path]::GetFileName($entry.FullName)) ($($entry.Length) bytes)"
        }
    }
} finally {
    $mlApkZip.Dispose()
}

# 5. Extract & verify EasyTier Android JNI .so
Write-Output '=== Extracting & Verifying EasyTier Android JNI .so ==='
$etApkZip = [System.IO.Compression.ZipFile]::OpenRead($easytierApk)
try {
    $etEntries = $etApkZip.Entries | Where-Object { $_.FullName -like 'lib/*/*.so' }
    foreach ($entry in $etEntries) {
        Write-Output "  APK lib entry: $($entry.FullName) ($($entry.Length) bytes)"
        if ($entry.FullName -like 'lib/arm64-v8a/*.so') {
            $tempSo = Join-Path $WorkTemp ([System.IO.Path]::GetFileName($entry.FullName))
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $tempSo, $true)
            $bytes = [System.IO.File]::ReadAllBytes($tempSo)
            $ascii = [System.Text.Encoding]::ASCII.GetString($bytes)
            if ($ascii.Contains('Java_com_easytier_jni_EasyTierJNI_runNetworkInstance')) {
                $targetArm64 = Join-Path $JniLibsDir 'arm64-v8a'
                $destSo = Join-Path $targetArm64 ([System.IO.Path]::GetFileName($entry.FullName))
                Copy-Item $tempSo $destSo -Force
                Write-Output "  [VERIFIED JNI SYMBOL] $($entry.FullName) -> $destSo"
            }
        }
    }
} finally {
    $etApkZip.Dispose()
}

# 6. Copy ZXing jar
Copy-Item $zxingJar (Join-Path $AndroidLibsDir 'zxing-core-3.5.3.jar') -Force
Write-Output "Copied ZXing jar to $(Join-Path $AndroidLibsDir 'zxing-core-3.5.3.jar')"

# 7. Stage Virtual Display Driver (26.12.3) payload
$payloadVdd = Join-Path $PayloadDir 'vdd-win64.zip'
Copy-Item $vddZip $payloadVdd -Force
Write-Output "Staged Virtual Display Driver payload to $payloadVdd ($([math]::Round((Get-Item $payloadVdd).Length / 1KB, 1)) KB)"

# 8. Extract & repackage FRP v0.72.0 (frpc.exe) payload
$frpExtract = Join-Path $WorkTemp 'frp'
[System.IO.Compression.ZipFile]::ExtractToDirectory($frpZip, $frpExtract)
$frpcExe = Get-ChildItem $frpExtract -Filter 'frpc.exe' -Recurse | Select-Object -First 1
if (-not $frpcExe) { throw 'frpc.exe not found inside FRP archive' }
$frpStage = Join-Path $WorkTemp 'frp_stage'
New-Item -ItemType Directory -Path $frpStage -Force | Out-Null
Copy-Item $frpcExe.FullName (Join-Path $frpStage 'frpc.exe') -Force
$payloadFrp = Join-Path $PayloadDir 'frp-win64.zip'
if (Test-Path $payloadFrp) { Remove-Item $payloadFrp -Force }
[System.IO.Compression.ZipFile]::CreateFromDirectory($frpStage, $payloadFrp, [System.IO.Compression.CompressionLevel]::Optimal, $false)
Write-Output "Created $payloadFrp ($([math]::Round((Get-Item $payloadFrp).Length / 1MB, 2)) MB)"

Write-Output 'FETCH_DEPS_COMPLETE'
