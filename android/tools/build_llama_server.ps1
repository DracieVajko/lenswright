# Build OpenBMB's llama.cpp-omni server for Android arm64-v8a and package it
# as jniLibs/arm64-v8a/libllamaserver.so.
#
# The server keeps one model resident and exposes an OpenAI-compatible HTTP API
# on localhost, which is what the Lenswright chat screen talks to. The CLI
# binary (libllamomni.so) reloads the model for every call and is kept only for
# the existing /v1/les/generate route.
#
# Usage (from android/):
#   powershell -ExecutionPolicy Bypass -File tools/build_llama_server.ps1
param(
    [string]$RepoUrl = "https://github.com/OpenBMB/llama.cpp-omni.git",
    [string]$Commit = "a64932ec615e1463158129feaf2f0752d0c07a2e",
    [string]$WorkDir = "$env:TEMP\lenswright-llama-server",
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

# F_NOCACHE is macOS-only. The fork guards it with _WIN32 only, so wrap the
# two uses in defined(F_NOCACHE) rather than relying on a context patch (the
# source comments are Chinese and defeat the old patch's byte context).
$moe = Join-Path $WorkDir "src/llama-moe-slot.cpp"
$text = [IO.File]::ReadAllText($moe)
$text = $text -replace '#ifndef _WIN32(\s+)std::lock_guard<std::mutex> lock\(fd_mutex\);', '#if !defined(_WIN32) && defined(F_NOCACHE)$1std::lock_guard<std::mutex> lock(fd_mutex);'
$text = $text -replace 'if \(experts_nocache_desired\(\) && fcntl\(fd, F_NOCACHE, 1\) != 0\) \{', 'if (false) { // F_NOCACHE is macOS-only'
[IO.File]::WriteAllText($moe, $text)

$build = Join-Path $WorkDir "build-android-server"
New-Item -ItemType Directory -Force $build | Out-Null

$serverCmake = Join-Path $WorkDir "tools/server/CMakeLists.txt"
$cmakeText = [IO.File]::ReadAllText($serverCmake)
if (-not $cmakeText.Contains("lenswright-lwllama")) {
    $jniSource = (Resolve-Path (Join-Path $PSScriptRoot "..\app\src\main\cpp\lw_llama_jni.cpp")).Path.Replace('\', '/')
    $cmakeText += @"

# lenswright-lwllama: resident text chat over the llama.cpp C API.
add_library(lwllama SHARED "$jniSource")
set_target_properties(lwllama PROPERTIES PREFIX "lib" OUTPUT_NAME "lwllama"
    LIBRARY_OUTPUT_DIRECTORY "`${CMAKE_BINARY_DIR}/bin")
target_link_libraries(lwllama PRIVATE llama llama-common cpp-httplib `${CMAKE_THREAD_LIBS_INIT} android log)
target_include_directories(lwllama PRIVATE
    `${CMAKE_SOURCE_DIR}/include
    `${CMAKE_SOURCE_DIR}/common
    `${CMAKE_SOURCE_DIR}/vendor
    `${CMAKE_SOURCE_DIR}/ggml/include)
target_compile_features(lwllama PRIVATE cxx_std_17)
"@
    [IO.File]::WriteAllText($serverCmake, $cmakeText)
}

& "$cmakeBin\cmake.exe" -S $WorkDir -B $build -G Ninja `
    -DCMAKE_MAKE_PROGRAM="$cmakeBin\ninja.exe" `
    -DCMAKE_TOOLCHAIN_FILE="$ndk\build\cmake\android.toolchain.cmake" `
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 `
    -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF `
    -DLLAMA_CURL=OFF -DLLAMA_OPENSSL=OFF -DGGML_OPENMP=OFF `
    -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF `
    -DLLAMA_BUILD_SERVER=ON `
    -DCMAKE_HAVE_LIBC_PTHREAD=1
& "$cmakeBin\ninja.exe" -C $build lwllama

$strip = Join-Path $ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe"
New-Item -ItemType Directory -Force $OutDir | Out-Null
$target = Join-Path $OutDir "liblwllama.so"
Copy-Item (Join-Path $build "bin\liblwllama.so") $target -Force
& $strip --strip-unneeded $target
Write-Host "wrote $target ($([math]::Round((Get-Item $target).Length / 1MB, 2)) MB)"
