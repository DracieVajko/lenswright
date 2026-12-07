# Fetch the optional FFmpeg CLI for Android (arm64-v8a).
#
# The binary is NOT committed: it is 48 MB and carries its own licence. It is
# packaged as libffmpeg.so so Android extracts it into nativeLibraryDir, where
# an app is allowed to execute it.
#
# Source: https://github.com/Tyrrrz/FFmpegBin (release 9.1, asset
# ffmpeg-android-arm64.zip, SHA-256 pinned below).
# Licence: the upstream vcpkg build enables GPL and non-free components
# (x264/x265/nonfree). FFmpeg source: https://ffmpeg.org/download.html
# Review the licence before redistributing the APK.
#
# Usage (from android/):
#   powershell -ExecutionPolicy Bypass -File tools/fetch_ffmpeg.ps1
param(
    [string]$Url = "https://github.com/Tyrrrz/FFmpegBin/releases/download/9.1/ffmpeg-android-arm64.zip",
    [string]$Sha256 = "f8f1e5aa4f0e1367ebcafa7e9f9d44956c4e55407b0366aa74edd4087ac9c83c",
    [string]$OutDir = "app/src/main/jniLibs/arm64-v8a"
)

$ErrorActionPreference = "Stop"
$tmp = Join-Path $env:TEMP "lenswright-ffmpeg-android-arm64.zip"

Write-Host "downloading $Url"
curl.exe -sSL --max-time 600 -o $tmp $Url
if ($LASTEXITCODE -ne 0) { throw "download failed" }

$hash = (Get-FileHash -LiteralPath $tmp -Algorithm SHA256).Hash.ToLowerInvariant()
if ($hash -ne $Sha256.ToLowerInvariant()) {
    Remove-Item -LiteralPath $tmp -Force
    throw "SHA-256 mismatch: got $hash expected $Sha256"
}
Write-Host "SHA-256 ok: $hash"

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($tmp)
try {
    $entry = $zip.Entries | Where-Object { $_.Name -eq "ffmpeg" } | Select-Object -First 1
    if (-not $entry) { throw "ffmpeg entry not found in archive" }
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    $target = Join-Path $OutDir "libffmpeg.so"
    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $target, $true)
    Write-Host "wrote $target ($([math]::Round((Get-Item $target).Length / 1MB, 1)) MB)"
} finally {
    $zip.Dispose()
    Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
}
Write-Host "note: GPL/non-free FFmpeg build - review the licence before redistribution"
