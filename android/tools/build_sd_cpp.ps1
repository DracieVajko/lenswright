# Build stable-diffusion.cpp's sd-cli for Android arm64-v8a and package it as
# jniLibs/arm64-v8a/libsd.so (gitignored).
#
# Verified on 2026-12-09 with NDK 27.3.13750724 and the SDK CMake 3.22.1:
#   stripped binary 49.1 MB, NEEDED only libm/libdl/libc.
#
# Requires: git, Android NDK, Android SDK CMake (contains ninja).
# Usage (from android/):
#   powershell -ExecutionPolicy Bypass -File tools/build_sd_cpp.ps1
param(
    [string]$RepoUrl = "https://github.com/leejet/stable-diffusion.cpp.git",
    [string]$Commit = "baf0da07f2366407f088f8af3b4bd1538d7c5393",
    [string]$WorkDir = "$env:TEMP\lenswright-sd-cpp",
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
git -C $WorkDir submodule update --init --recursive --depth 1

$build = Join-Path $WorkDir "build-android"
& "$cmakeBin\cmake.exe" -S $WorkDir -B $build -G Ninja `
    -DCMAKE_MAKE_PROGRAM="$cmakeBin\ninja.exe" `
    -DCMAKE_TOOLCHAIN_FILE="$ndk\build\cmake\android.toolchain.cmake" `
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 `
    -DCMAKE_BUILD_TYPE=Release -DSD_OPENCL=OFF -DGGML_OPENMP=OFF `
    -DCMAKE_HAVE_LIBC_PTHREAD=1
& "$cmakeBin\ninja.exe" -C $build sd-cli

$strip = Join-Path $ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe"
New-Item -ItemType Directory -Force $OutDir | Out-Null
$target = Join-Path $OutDir "libsd.so"
Copy-Item (Join-Path $build "bin\sd-cli") $target -Force
& $strip --strip-unneeded $target
Write-Host "wrote $target ($([math]::Round((Get-Item $target).Length / 1MB, 1)) MB)"
