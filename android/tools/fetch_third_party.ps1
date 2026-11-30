<# fetch_third_party.ps1 — clones the C++ sources outside git (requires the .gitignore exception).
Run once (from the repo root or android/):
  powershell -ExecutionPolicy Bypass -File android/tools/fetch_third_party.ps1
#>
$ErrorActionPreference = "Stop"
$androidRoot = Split-Path -Parent $PSScriptRoot
$cpp = Join-Path $androidRoot "app\src\main\cpp\third_party"
New-Item -ItemType Directory -Force -Path $cpp | Out-Null
if (!(Test-Path (Join-Path $cpp "whisper.cpp\include\whisper.h"))) {
  git clone --depth 1 --branch v1.9.5 `
    https://github.com/ggerganov/whisper.cpp `
    (Join-Path $cpp "whisper.cpp")
} else {
  Write-Host "whisper.cpp already present, skipping."
}
# llama.cpp + libmtmd power caption/chat (:smolvlm module).
# Pinned to the commit used by CI (fae9ac561f7c20b320d89103be67372381485653).
$llamaCommit = "fae9ac561f7c20b320d89103be67372381485653"
$llama = Join-Path (Split-Path -Parent $PSScriptRoot) "third_party\llama.cpp"
if (!(Test-Path (Join-Path $llama "include\llama.h"))) {
  New-Item -ItemType Directory -Force -Path (Split-Path -Parent $llama) | Out-Null
  git clone https://github.com/ggml-org/llama.cpp $llama
  Push-Location $llama
  git checkout $llamaCommit
  Pop-Location
} else {
  Push-Location $llama
  $current = (git rev-parse HEAD).Trim()
  Pop-Location
  if ($current -ne $llamaCommit) {
    Write-Host "llama.cpp commit mismatch ($current != $llamaCommit), re-cloning."
    Remove-Item $llama -Recurse -Force
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $llama) | Out-Null
    git clone https://github.com/ggml-org/llama.cpp $llama
    Push-Location $llama
    git checkout $llamaCommit
    Pop-Location
  } else {
    Write-Host "llama.cpp already present at pinned commit, skipping."
  }
}
# libmp3lame (LGPL) powers the MP3 presets: Android has no MP3 encoder.
$lame = Join-Path (Split-Path -Parent $PSScriptRoot) "third_party\lame"
if (!(Test-Path (Join-Path $lame "libmp3lame\lame.c"))) {
  $tgz = Join-Path $env:TEMP "lame-3.100.tar.gz"
  New-Item -ItemType Directory -Force -Path (Split-Path -Parent $lame) | Out-Null
  curl.exe -sS -L --max-time 900 -o $tgz "https://downloads.sourceforge.net/project/lame/lame/3.100/lame-3.100.tar.gz"
  $tmp = Join-Path $env:TEMP "lame-extract"
  New-Item -ItemType Directory -Force -Path $tmp | Out-Null
  tar.exe -xzf $tgz -C $tmp
  Move-Item (Join-Path $tmp "lame-3.100") $lame -Force
  Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
} else {
  Write-Host "libmp3lame already present, skipping."
}
