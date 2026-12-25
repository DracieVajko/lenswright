# Fetch the sherpa-onnx Android library (neural TTS and voice cloning).
# The build with onnxruntime linked statically is used on purpose: it does not
# clash with the onnxruntime-android libonnxruntime.so this app also ships.
# The .aar is never committed; keep version and hash in sync with the CI steps.
#
# Usage (from android/): powershell -ExecutionPolicy Bypass -File tools/fetch_sherpa_onnx.ps1
$ErrorActionPreference = "Stop"
$ver = "2.0.4"
$sha = "0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"
$root = Split-Path -Parent $PSScriptRoot
$aar = Join-Path $root "app\libs\sherpa-onnx-$ver.aar"
$url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$ver/sherpa-onnx-static-link-onnxruntime-$ver.aar"

function Test-Aar { (Test-Path $aar) -and ((Get-FileHash $aar -Algorithm SHA256).Hash -eq $sha) }

if (!(Test-Aar)) {
    New-Item -ItemType Directory -Force -Path (Split-Path $aar) | Out-Null
    $part = "$aar.part"
    & curl.exe -fsSL --retry 3 -o $part $url
    if ($LASTEXITCODE -ne 0) { throw "download failed: $url" }
    if ((Get-FileHash $part -Algorithm SHA256).Hash -ne $sha) {
        Remove-Item $part
        throw "SHA-256 mismatch for $url"
    }
    Move-Item -Force $part $aar
}
Write-Host "sherpa-onnx ready: $aar"
