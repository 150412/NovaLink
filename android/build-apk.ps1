$ErrorActionPreference = 'Stop'

$AndroidDir = $PSScriptRoot
$ProjectRoot = Split-Path -Parent $AndroidDir
$SdkDir = @(
    $env:ANDROID_HOME,
    $env:ANDROID_SDK_ROOT,
    (Join-Path $env:LOCALAPPDATA 'Android\Sdk')
) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $SdkDir) { throw "Android SDK not found! Set ANDROID_HOME or install under %LOCALAPPDATA%\Android\Sdk." }
$BuildTools = Join-Path $SdkDir 'build-tools\35.0.0'
$AndroidJar = Join-Path $SdkDir 'platforms\android-35\android.jar'
$JdkBin = @(
    'C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot\bin',
    (Get-ChildItem "$env:LOCALAPPDATA\Android\jdk17*" -Directory -ErrorAction SilentlyContinue | ForEach-Object {
        $direct = Join-Path $_.FullName 'bin'
        if (Test-Path (Join-Path $direct 'javac.exe')) { $direct }
        else { Get-ChildItem $_.FullName -Directory -ErrorAction SilentlyContinue | ForEach-Object { Join-Path $_.FullName 'bin' } }
    }),
    $(if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' })
) | Where-Object { $_ -and (Test-Path (Join-Path $_ 'javac.exe')) } | Select-Object -First 1
if (-not $JdkBin) { throw "JDK 17 javac.exe not found! Install JDK 17 or set JAVA_HOME." }
$env:JAVA_HOME = Split-Path -Parent $JdkBin
$env:PATH = "$JdkBin;$env:PATH"
$Keystore = Join-Path $env:USERPROFILE '.android\debug.keystore'

$Aapt2 = Join-Path $BuildTools 'aapt2.exe'
$D8 = Join-Path $BuildTools 'd8.bat'
$ZipAlign = Join-Path $BuildTools 'zipalign.exe'
$ApkSigner = Join-Path $BuildTools 'apksigner.bat'
$Javac = Join-Path $JdkBin 'javac.exe'
$Keytool = Join-Path $JdkBin 'keytool.exe'

$ZxingJar = Join-Path $AndroidDir 'libs\zxing-core-3.5.3.jar'
$JniLibsDir = Join-Path $AndroidDir 'jniLibs'

foreach ($req in @($AndroidJar, $Aapt2, $D8, $ZipAlign, $ApkSigner, $Javac, $ZxingJar)) {
    if (-not (Test-Path $req)) {
        throw "Required build input missing: $req"
    }
}

if (-not (Test-Path $Keystore)) {
    New-Item -ItemType Directory -Path (Split-Path -Parent $Keystore) -Force | Out-Null
    & $Keytool -genkey -v -keystore $Keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

$BuildDir = Join-Path $AndroidDir 'build'
$GenDir = Join-Path $BuildDir 'gen'
$ClassesDir = Join-Path $BuildDir 'classes'
$DexDir = Join-Path $BuildDir 'dex'
$PayloadDir = Join-Path $ProjectRoot 'payload'
$DistDir = Join-Path $ProjectRoot 'dist'

if (Test-Path $BuildDir) { Remove-Item $BuildDir -Recurse -Force }
New-Item -ItemType Directory -Path $GenDir, $ClassesDir, $DexDir, $PayloadDir, $DistDir -Force | Out-Null

$ResZip = Join-Path $BuildDir 'res.zip'
$UnalignedApk = Join-Path $BuildDir 'unaligned.apk'
$WithPayloadApk = Join-Path $BuildDir 'with-payload.apk'
$AlignedApk = Join-Path $BuildDir 'aligned.apk'
$OutApkPayload = Join-Path $PayloadDir 'MoonShineLink-Android.apk'
$OutApkDist = Join-Path $DistDir 'MoonShineLink-Android.apk'

Write-Output '[1/6] Compiling Android resources with aapt2...'
& $Aapt2 compile --dir (Join-Path $AndroidDir 'res') -o $ResZip
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output '[2/6] Linking manifest (minSdk=26, targetSdk=35) and generating R.java...'
& $Aapt2 link -I $AndroidJar --min-sdk-version 26 --target-sdk-version 35 --manifest (Join-Path $AndroidDir 'AndroidManifest.xml') --java $GenDir -o $UnalignedApk $ResZip
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output '[3/6] Compiling Java sources with javac...'
$JavaFiles = @()
$JavaFiles += Get-ChildItem $GenDir -Filter '*.java' -Recurse | Select-Object -ExpandProperty FullName
$JavaFiles += Get-ChildItem (Join-Path $AndroidDir 'src') -Filter '*.java' -Recurse | Select-Object -ExpandProperty FullName
$SourcesFile = Join-Path $BuildDir 'sources.txt'
$QuotedSources = $JavaFiles | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }
[System.IO.File]::WriteAllLines($SourcesFile, $QuotedSources, [System.Text.UTF8Encoding]::new($false))

& $Javac --release 11 -encoding UTF-8 -cp "$AndroidJar;$ZxingJar" -d $ClassesDir "@$SourcesFile"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output '[4/6] Translating classes + ZXing into DEX with d8...'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$ClassesJar = Join-Path $BuildDir 'app-classes.jar'
if (Test-Path $ClassesJar) { Remove-Item $ClassesJar -Force }
[System.IO.Compression.ZipFile]::CreateFromDirectory($ClassesDir, $ClassesJar, [System.IO.Compression.CompressionLevel]::Fastest, $false)
& $D8 --min-api 26 --lib $AndroidJar --output $DexDir $ClassesJar $ZxingJar
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output '[5/6] Packaging DEX files & native .so libraries, then zipalign...'
Copy-Item $UnalignedApk $WithPayloadApk -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($WithPayloadApk, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    $dexFiles = Get-ChildItem $DexDir -Filter 'classes*.dex'
    foreach ($dex in $dexFiles) {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $zip,
            $dex.FullName,
            $dex.Name,
            [System.IO.Compression.CompressionLevel]::NoCompression) | Out-Null
        Write-Output "  Added $($dex.Name)"
    }

    if (Test-Path $JniLibsDir) {
        $soFiles = Get-ChildItem $JniLibsDir -Filter '*.so' -Recurse
        foreach ($so in $soFiles) {
            $abi = $so.Directory.Name
            $entryName = "lib/$abi/$($so.Name)"
            [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $zip,
                $so.FullName,
                $entryName,
                [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
            Write-Output "  Added $entryName ($($so.Length) bytes)"
        }
    }
} finally {
    $zip.Dispose()
}

& $ZipAlign -f -P 16 4 $WithPayloadApk $AlignedApk
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output '[6/6] Signing and verifying APK...'
& $ApkSigner sign --ks $Keystore --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out $OutApkPayload $AlignedApk
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Copy-Item $OutApkPayload $OutApkDist -Force

& $ApkSigner verify --verbose $OutApkDist
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$sizeMB = [Math]::Round((Get-Item $OutApkDist).Length / 1MB, 2)
Write-Output "APK_BUILD_SUCCESS: $OutApkDist ($sizeMB MB)"
