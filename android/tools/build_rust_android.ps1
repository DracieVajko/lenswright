# Build the Rust JNI bridge (`rust/crates/lw-jni`) for Android arm64-v8a and
# package it as jniLibs/arm64-v8a/liblw_native.so (gitignored).
#
# Verified 2026-12-09: Rust 1.99, target aarch64-linux-android, NDK 27 linker.
# Requires: rustup target add aarch64-linux-android
# Usage (from android/):
#   powershell -ExecutionPolicy Bypass -File tools/build_rust_android.ps1
param(
    [string]$OutDir = "app/src/main/jniLibs/arm64-v8a",
    [string]$Crate = "..\rust"
)

$ErrorActionPreference = "Stop"
# Resolve before Push-Location: a relative OutDir would land inside the crate.
$OutDir = Join-Path (Get-Location) $OutDir
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$ndk = Get-ChildItem "$sdk\ndk" -Directory | Sort-Object Name -Descending |
    Select-Object -First 1 | ForEach-Object { $_.FullName }
if (-not $ndk) { throw "Android NDK not found" }
$toolchain = "$ndk\toolchains\llvm\prebuilt\windows-x86_64\bin"
$linker = Join-Path $toolchain "aarch64-linux-android28-clang.cmd"
if (-not (Test-Path $linker)) { throw "NDK linker not found: $linker" }

$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $linker
$env:CC_aarch64_linux_android = $linker
$env:AR_aarch64_linux_android = Join-Path $toolchain "llvm-ar.exe"

Push-Location $Crate
try {
    cargo build --release --target aarch64-linux-android -p lw-jni
    $built = "target\aarch64-linux-android\release\liblw_native.so"
    if (-not (Test-Path $built)) { throw "Rust build produced no liblw_native.so" }
    New-Item -ItemType Directory -Force $OutDir | Out-Null
    $target = Join-Path $OutDir "liblw_native.so"
    Copy-Item $built $target -Force
    $strip = Join-Path $toolchain "llvm-strip.exe"
    & $strip --strip-unneeded $target
    Write-Host "wrote $target ($([math]::Round((Get-Item $target).Length / 1MB, 2)) MB)"
} finally {
    Pop-Location
}
