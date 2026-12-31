param(
    [string]$Version = '',
    [string]$NumericVersion = '',
    [switch]$SkipDesktopCopy
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$csproj = Join-Path $root 'MoonShineLink.csproj'
$publishDir = Join-Path $root 'publish-installer'
$issFile = Join-Path $PSScriptRoot 'NovaLinkSetup.iss'
$distDir = Join-Path $root 'dist'

[xml]$projXml = Get-Content -Raw -Encoding UTF8 $csproj
if ([string]::IsNullOrWhiteSpace($Version)) {
    $Version = ($projXml.Project.PropertyGroup.InformationalVersion | Where-Object { $_ } | Select-Object -First 1)
    if ([string]::IsNullOrWhiteSpace($Version)) { $Version = '2.2481.0111' }
}
$Version = $Version.Trim().TrimStart('v', 'V')

if ([string]::IsNullOrWhiteSpace($NumericVersion)) {
    $parts = @()
    foreach ($m in [regex]::Matches($Version, '\d+')) {
        $n = [int]$m.Value
        if ($n -gt 65535) { $n = 65535 }
        $parts += $n
        if ($parts.Count -eq 4) { break }
    }
    while ($parts.Count -lt 4) { $parts += 0 }
    $NumericVersion = ($parts -join '.')
}

$versionPrefix = (($NumericVersion -split '\.')[0..2]) -join '.'
$setupExe = Join-Path $distDir "NovaLink-$Version-Setup.exe"

Write-Host "[1/3] Publishing self-contained win-x64 app v$Version (numeric $NumericVersion)..."
if (Test-Path $publishDir) { Remove-Item -Recurse -Force $publishDir }
dotnet publish $csproj `
    -c Release -r win-x64 --self-contained true `
    -p:PublishSingleFile=false `
    -p:IncludeSourceRevisionInInformationalVersion=false `
    -p:InformationalVersion="$Version" `
    -p:VersionPrefix="$versionPrefix" `
    -p:AssemblyVersion="$NumericVersion" `
    -p:FileVersion="$NumericVersion" `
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
    if ($c -and (Test-Path $c)) { $iscc = $c; break }
}
if (-not $iscc) {
    $cmd = Get-Command ISCC.exe -ErrorAction SilentlyContinue
    if ($cmd) { $iscc = $cmd.Source }
}
if (-not $iscc) {
    throw 'ISCC.exe not found! Please install Inno Setup 6 first.'
}
Write-Host "Using ISCC: $iscc"

Write-Host '[3/3] Compiling Windows Setup EXE with Inno Setup 6...'
& $iscc "/DMyAppVersion=$Version" "/DMyAppVersionNumeric=$NumericVersion" $issFile
if ($LASTEXITCODE -ne 0) { throw "ISCC failed with exit code $LASTEXITCODE" }

if (-not (Test-Path $setupExe)) { throw "Expected output installer not found: $setupExe" }

$item = Get-Item $setupExe
$vi = $item.VersionInfo
Write-Host "INSTALLER_BUILD_SUCCESS: $($item.FullName) ($([math]::Round($item.Length / 1MB, 2)) MB, FileVersion=$($vi.FileVersion))"

if (-not $SkipDesktopCopy -and -not $env:CI) {
    $desktopDir = [Environment]::GetFolderPath('Desktop')
    if ($desktopDir -and (Test-Path $desktopDir)) {
        $desktopPath = Join-Path $desktopDir "NovaLink-$Version-Setup.exe"
        Copy-Item -Path $setupExe -Destination $desktopPath -Force
        Write-Host "DESKTOP_INSTALLER: $desktopPath"
    }
}
