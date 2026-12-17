$ErrorActionPreference = 'Stop'

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$AndroidBuild = Join-Path $ProjectRoot 'android\build-apk.ps1'
$InstallerBuild = Join-Path $ProjectRoot 'installer\build-installer.ps1'
$DistDir = Join-Path $ProjectRoot 'dist'

New-Item -ItemType Directory -Path $DistDir -Force | Out-Null

Write-Output '=== [1/2] Building MoonShineLink Android APK ==='
& powershell -NoProfile -ExecutionPolicy Bypass -File $AndroidBuild
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output '=== [2/2] Building Windows Installer (Inno Setup 6) ==='
& powershell -NoProfile -ExecutionPolicy Bypass -File $InstallerBuild
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$apkMb = [math]::Round((Get-Item (Join-Path $DistDir 'MoonShineLink-Android.apk')).Length / 1MB, 2)
Write-Output "BUILD_ALL_SUCCESS: Windows Installer + Android APK ($apkMb MB)"
