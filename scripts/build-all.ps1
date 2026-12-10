$ErrorActionPreference = 'Stop'

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$AndroidBuild = Join-Path $ProjectRoot 'android\build-apk.ps1'
$Csproj = Join-Path $ProjectRoot 'MoonShineLink.csproj'
$PublishDir = Join-Path $ProjectRoot 'publish'
$DistDir = Join-Path $ProjectRoot 'dist'

New-Item -ItemType Directory -Path $DistDir -Force | Out-Null

Write-Output '=== [1/3] Building MoonShineLink Android APK ==='
& powershell -NoProfile -ExecutionPolicy Bypass -File $AndroidBuild
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output '=== [2/3] Publishing Single-File Windows MoonShineLink.exe ==='
if (Test-Path $PublishDir) { Remove-Item $PublishDir -Recurse -Force }
& dotnet publish $Csproj -c Release -r win-x64 -p:PublishSingleFile=true --self-contained false -o $PublishDir
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output '=== [3/3] Staging artifacts into dist/ ==='
$exeSrc = Join-Path $PublishDir 'MoonShineLink.exe'
$exeDest = Join-Path $DistDir 'MoonShineLink.exe'
try {
    Copy-Item $exeSrc $exeDest -Force
} catch {
    $oldBackup = Join-Path $DistDir ('MoonShineLink.prev_' + [DateTime]::Now.ToString('HHmmss') + '.old')
    Move-Item $exeDest $oldBackup -Force
    Copy-Item $exeSrc $exeDest -Force
    Write-Output "  [INFO] Active running binary moved aside to $oldBackup"
}

Write-Output "Published directory contents:"
Get-ChildItem $PublishDir | Select-Object Name, Length | Format-Table -AutoSize | Out-String | Write-Output

$exeMb = [math]::Round((Get-Item $exeDest).Length / 1MB, 2)
$apkMb = [math]::Round((Get-Item (Join-Path $DistDir 'MoonShineLink-Android.apk')).Length / 1MB, 2)
Write-Output "BUILD_ALL_SUCCESS: $exeDest ($exeMb MB) | Android APK ($apkMb MB)"
