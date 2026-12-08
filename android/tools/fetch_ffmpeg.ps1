# Fetch the optional FFmpeg CLI for Android (arm64-v8a).
#
# The binary is NOT committed: it is 15 MB and carries its own licence. It is
# packaged as libffmpeg.so so Android extracts it into nativeLibraryDir, where
# an app is allowed to execute it.
#
# Source: https://github.com/hzw1199/Android-FFmpeg-Prebuilt
#   ffmpeg-8.1.1/bin/ffmpeg, an LGPL-2.1 build (--disable-gpl --disable-nonfree,
#   no libx264/x265/fdk-aac). It links only against Android system libraries.
#   FFmpeg source: https://ffmpeg.org/download.html
#   See android/THIRD-PARTY-NOTICES.md before redistributing the APK.
#
# Usage (from android/):
#   powershell -ExecutionPolicy Bypass -File tools/fetch_ffmpeg.ps1
param(
    [string]$Url = "https://raw.githubusercontent.com/hzw1199/Android-FFmpeg-Prebuilt/main/ffmpeg-8.1.1/bin/ffmpeg",
    [string]$Sha256 = "480defd776199b5434008565974de5bf99822371c3cd9c1f130fda2c57de6439",
    [string]$OutDir = "app/src/main/jniLibs/arm64-v8a"
)

$ErrorActionPreference = "Stop"
$tmp = Join-Path $env:TEMP "lenswright-ffmpeg-android-arm64"

Write-Host "downloading $Url"
curl.exe -sSL --max-time 600 -o $tmp $Url
if ($LASTEXITCODE -ne 0) { throw "download failed" }

$hash = (Get-FileHash -LiteralPath $tmp -Algorithm SHA256).Hash.ToLowerInvariant()
if ($hash -ne $Sha256.ToLowerInvariant()) {
    Remove-Item -LiteralPath $tmp -Force
    throw "SHA-256 mismatch: got $hash expected $Sha256"
}
Write-Host "SHA-256 ok: $hash"

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$target = Join-Path $OutDir "libffmpeg.so"
Move-Item -LiteralPath $tmp -Destination $target -Force
Write-Host "wrote $target ($([math]::Round((Get-Item $target).Length / 1MB, 1)) MB)"
Write-Host "note: LGPL-2.1 FFmpeg build - keep the licence notice with the APK"
