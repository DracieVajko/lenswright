# Fetch the optional Sculta 3D engine for Android (arm64-v8a).
#
# The binary is NOT committed. It is packaged as libsculta.so so Android
# extracts it into nativeLibraryDir, where an app may execute it.
#
# Source: https://github.com/wrong-nebula/sculta (release v0.4.6,
# aarch64-musl static build, SHA-256 pinned below).
# Licence: GPL-3.0-or-later. See android/THIRD-PARTY-NOTICES.md.
#
# Usage (from android/):
#   powershell -ExecutionPolicy Bypass -File tools/fetch_sculta.ps1
param(
    [string]$Url = "https://github.com/wrong-nebula/sculta/releases/download/v0.4.6/forma-linux-aarch64-musl.tar.gz",
    [string]$Sha256 = "834b47f404d839d8c5e87c5c0948fba8868d5cf6e2d9c7588976b7ae2a8a8e51",
    [string]$OutDir = "app/src/main/jniLibs/arm64-v8a"
)

$ErrorActionPreference = "Stop"
$work = Join-Path $env:TEMP "lenswright-sculta"
New-Item -ItemType Directory -Force $work | Out-Null
$archive = Join-Path $work "sculta.tar.gz"

Write-Host "downloading $Url"
curl.exe -sSL --max-time 600 -o $archive $Url
if ($LASTEXITCODE -ne 0) { throw "download failed" }

$hash = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()
if ($hash -ne $Sha256.ToLowerInvariant()) {
    Remove-Item -LiteralPath $archive -Force
    throw "SHA-256 mismatch: got $hash expected $Sha256"
}
Write-Host "SHA-256 ok: $hash"

tar -xzf $archive -C $work
$binary = Get-ChildItem $work -File | Where-Object { $_.Name -in @("forma", "sculta") } |
    Select-Object -First 1
if (-not $binary) { throw "no sculta/forma binary in the archive" }

New-Item -ItemType Directory -Force $OutDir | Out-Null
$target = Join-Path $OutDir "libsculta.so"
Move-Item -LiteralPath $binary.FullName -Destination $target -Force
Remove-Item -LiteralPath $archive -Force -ErrorAction SilentlyContinue
Write-Host "wrote $target ($([math]::Round((Get-Item $target).Length / 1MB, 1)) MB)"
Write-Host "note: GPL-3.0-or-later engine - keep the licence notice with the APK"
