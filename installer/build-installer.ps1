$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$publishDir = Join-Path $root 'publish-installer'
$issFile = Join-Path $PSScriptRoot 'NovaLinkSetup.iss'
$distDir = Join-Path $root 'dist'
$setupExe = Join-Path $distDir 'NovaLink-2.1.7891c-Setup.exe'

Write-Host '[1/3] Publishing self-contained win-x64 app (uncompressed for optimal LZMA2 setup & fast launch)...'
if (Test-Path $publishDir) { Remove-Item -Recurse -Force $publishDir }
dotnet publish (Join-Path $root 'MoonShineLink.csproj') `
    -c Release -r win-x64 --self-contained true --no-restore `
    -p:PublishSingleFile=false `
    -o $publishDir
if ($LASTEXITCODE -ne 0) { throw "dotnet publish failed with exit code $LASTEXITCODE" }

Write-Host '[2/3] Locating Inno Setup 6 compiler (ISCC.exe)...'
$candidates = @(
    (Join-Path $env:LOCALAPPDATA 'Programs\Inno Setup 6\ISCC.exe'),
    'C:\Program Files (x86)\Inno Setup 6\ISCC.exe',
    'C:\Program Files\Inno Setup 6\ISCC.exe'
)
$iscc = $null
foreach ($c in $candidates) {
    if (Test-Path $c) { $iscc = $c; break }
}
if (-not $iscc) {
    throw 'ISCC.exe not found! Please install Inno Setup 6 first.'
}
Write-Host "Using ISCC: $iscc"

Write-Host '[3/3] Compiling Windows Setup EXE with Inno Setup 6...'
& $iscc $issFile
if ($LASTEXITCODE -ne 0) { throw "ISCC failed with exit code $LASTEXITCODE" }

if (-not (Test-Path $setupExe)) { throw "Expected output installer not found: $setupExe" }
$desktopPath = Join-Path ([Environment]::GetFolderPath('Desktop')) 'NovaLink-2.1.7891c-Setup.exe'
Copy-Item -Path $setupExe -Destination $desktopPath -Force

$item = Get-Item $setupExe
$vi = $item.VersionInfo
Write-Host "INSTALLER_BUILD_SUCCESS: $($item.FullName) ($([math]::Round($item.Length / 1MB, 2)) MB, FileVersion=$($vi.FileVersion))"
Write-Host "DESKTOP_INSTALLER: $desktopPath"
