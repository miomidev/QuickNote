$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$extDir = Join-Path $repoRoot "chrome-extension"
$distDir = Join-Path $repoRoot "dist"
New-Item -ItemType Directory -Force -Path $distDir | Out-Null

$manifest = Get-Content (Join-Path $extDir "manifest.json") -Raw | ConvertFrom-Json
$ver = $manifest.version
$zipName = "QuickNote-Chrome-MV3-v$ver.zip"
$zipPath = Join-Path $distDir $zipName

if (Test-Path $zipPath) {
    Remove-Item $zipPath -Force
}

Compress-Archive -Path "$extDir\*" -DestinationPath $zipPath -CompressionLevel Optimal
Write-Host "Packaged MV3 extension:" $zipPath
Get-Item $zipPath | Select-Object Name, Length | Format-Table -AutoSize
