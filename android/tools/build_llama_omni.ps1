# Build OpenBMB's llama.cpp-omni (LES / MiniCPM-V 4.7 35B-A3B) for Android
# arm64-v8a and package llama-mtmd-cli as jniLibs/arm64-v8a/libllamomni.so.
#
# Verified 2026-12-09 with NDK 27.3.13750724 and SDK CMake 3.22.1:
#   static, stripped binary 7.01 MB, NEEDED libm/libdl/libc only.
#
# The only source change is a portability guard for F_NOCACHE (macOS-only),
# applied from tools/patches/llama-omni-android-fnocache.patch. Without it the
# Android build fails in llama-moe-slot.cpp.
#
# Usage (from android/):
#   powershell -ExecutionPolicy Bypass -File tools/build_llama_omni.ps1
param(
    [string]$RepoUrl = "https://github.com/OpenBMB/llama.cpp-omni.git",
    [string]$Commit = "a64932ec615e1463158129feaf2f0752d0c07a2e",
    [string]$WorkDir = "$env:TEMP\lenswright-llama-omni",
    [string]$OutDir = "app/src/main/jniLibs/arm64-v8a"
)

$ErrorActionPreference = "Stop"
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$cmakeBin = Get-ChildItem "$sdk\cmake" -Directory | Sort-Object Name -Descending |
    Select-Object -First 1 | ForEach-Object { Join-Path $_.FullName "bin" }
$ndk = Get-ChildItem "$sdk\ndk" -Directory | Sort-Object Name -Descending |
    Select-Object -First 1 | ForEach-Object { $_.FullName }
if (-not $cmakeBin -or -not $ndk) { throw "Android SDK CMake or NDK not found" }

if (-not (Test-Path (Join-Path $WorkDir ".git"))) {
    New-Item -ItemType Directory -Force $WorkDir | Out-Null
    git clone --filter=blob:none --no-checkout $RepoUrl $WorkDir
}
git -C $WorkDir fetch --depth 1 origin $Commit
git -C $WorkDir checkout --force $Commit
$patch = Join-Path $PSScriptRoot "patches\llama-omni-android-fnocache.patch"
git -C $WorkDir apply --reverse --check $patch 2>$null
if ($LASTEXITCODE -ne 0) {
    git -C $WorkDir apply $patch
}

$build = Join-Path $WorkDir "build-android-static"
& "$cmakeBin\cmake.exe" -S $WorkDir -B $build -G Ninja `
    -DCMAKE_MAKE_PROGRAM="$cmakeBin\ninja.exe" `
    -DCMAKE_TOOLCHAIN_FILE="$ndk\build\cmake\android.toolchain.cmake" `
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 `
    -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF `
    -DLLAMA_CURL=OFF -DLLAMA_OPENSSL=OFF -DGGML_OPENMP=OFF `
    -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF `
    -DCMAKE_HAVE_LIBC_PTHREAD=1
& "$cmakeBin\ninja.exe" -C $build llama-mtmd-cli

$strip = Join-Path $ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe"
New-Item -ItemType Directory -Force $OutDir | Out-Null
$target = Join-Path $OutDir "libllamomni.so"
Copy-Item (Join-Path $build "bin\llama-mtmd-cli") $target -Force
& $strip --strip-unneeded $target
Write-Host "wrote $target ($([math]::Round((Get-Item $target).Length / 1MB, 2)) MB)"
