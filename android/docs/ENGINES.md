# Android engine inventory

Status of every inference engine wired into the Android app, from the code in
`android/app/src/main`. "Implemented" means the Kotlin/JNI path exists and the
project builds; it does **not** mean every model was loaded or validated on a
phone. Only a real on-device run is `EXECUTED`/`VALIDATED`.

| Engine | Used for | Runtime | Status | Evidence / limits |
|---|---|---|---|---|
| **whisper.cpp** | ASR and translation | `libwhisper_jni.so` (JNI) | Implemented | `WhisperLib.kt` + `whisper_jni.cpp`; 7 audio assets in `ModelCatalog.kt`. Errors are returned in-band as `[error]`/`[stub]` and checked by callers. Long audio is split into 30 s chunks. |
| **ONNX Runtime** | Image generation, edits, inpaint, harmonize, outpaint, ONNX upscale, colorize | `onnxruntime-android` | Implemented | `LcmOnnxEngine.kt`, `RealEsrganOnnxEngine.kt`, `ColorizeEngine.kt`; 5 assets. Single ORT run at a time; the LCM engine is released after idle. If NNAPI rejects a graph (QDQ models), the engine retries with CPU/XNNPACK instead of failing. |
| **NCNN / Vulkan** | Real-ESRGAN upscale | `librealesrgan_jni.so` + Vulkan | Implemented with weights | `RealEsrganNcnnEngine.kt`; 2 assets. Depends on the device's Vulkan driver; no universal support claim. |
| **llama.cpp (mtmd)** | VLM caption/chat | `libsmolvlm_jni.so` | Implemented for SmolVLM2; caption verified on device; Liquid Fusion pending | `SmolVlmEngine.kt`; 4 VLM assets. Caption ran on the V2415 in 5.6 s (`smolvlm-llama`). Liquid Fusion VL 2B downloads but its LFM3-VL support is still upstream review (`runtime_pending`). |
| **LiteRT-LM** | OCR | `litertlm-android` | Implemented | `XiaomiOcrEngine.kt`; Xiaomi-OCR-0 int8, arm64 CPU, 1.25 GB. 3–4 GB free RAM required; honest 503 otherwise. |
| **Android TextToSpeech** | Speech output | System TTS | Implemented | `ApiServer.handleSpeech`; depends on the device's installed TTS voices. |
| **MediaCodec / MediaMuxer / MediaExtractor** | Tools: convert, trim, compress, extract, remux | Platform | Implemented subset | `MediaTools.kt`. VP9 encoding is explicitly unsupported; advanced ffmpeg filters return 503. |
| **FFmpeg** | Full media filter graph | Optional external binary | **Optional** | No ffmpeg binary is committed (15 MB, own licence). Fetch the pinned arm64 CLI with `powershell -File tools/fetch_ffmpeg.ps1`; it is packaged as `jniLibs/arm64-v8a/libffmpeg.so` and executed from `nativeLibraryDir`. `POST /v1/ffmpeg/run` takes repeated `arg` fields with `{input}`/`{output}` placeholders. Without it, MediaCodec tools cover the common operations and the rest answer 400/503. The pinned build is LGPL-2.1 (no GPL/non-free components); see `android/THIRD-PARTY-NOTICES.md`. |

## System-on-chip adaptation

`SocProfile` classifies the device from Android Build fields (explicit
`SOC_MANUFACTURER`/`SOC_MODEL` on API 31+, then hardware/board names):

| SoC family | Example devices | Provider order | Notes |
|---|---|---|---|
| Qualcomm Snapdragon | many vivo/Xiaomi/OnePlus/Samsung | QNN → NNAPI → XNNPACK | QNN HTP only when a context binary exists; NNAPI remains the cross-device default |
| MediaTek | Dimensity/Helio phones | NNAPI → XNNPACK | NNAPI reaches NeuroPilot where the vendor implements it; no QNN |
| Exynos | Samsung | NNAPI → XNNPACK | no QNN |
| Google Tensor | Pixel | NNAPI → XNNPACK | Tensor is detected before the generic ARM heuristic |
| Unknown | everything else | NNAPI → XNNPACK | NNAPI is tried first; CPU fallback always exists |

Branding never decides alone: a Samsung phone with a Snapdragon SoC is
classified as Qualcomm. Detection is a hint, not a support claim. `/v1/device/profile`
reports the family and the preferred provider list.
| **LAME (JNI)** | MP3 encoding | `libmp3_jni.so` | Optional | `Mp3Encoder.kt`/`mp3_jni.cpp`. If the library is not bundled the tool reports `Unsupported`, never fake output. |
| **Sculta** | Headless 3D polyhedral modeling, render and CAD export | Optional child process (`libsculta.so`) | **Optional** | Pure-Rust static aarch64 binary, fetched by `tools/fetch_sculta.ps1` (SHA-256 pinned, GPL-3.0-or-later). `POST /v1/3d/eval` returns GLB/PNG/SVG into Outputs. Verified on the V2415 in `/data/local/tmp` (eval 6.3 ms). |
| **Gemini Nano / ML Kit GenAI** | Text summarize | System-provided | Optional | `ApiServer` summarize routes; availability and download state are checked, and unsupported devices get an honest error. |
| **Sherpa-ONNX** | Alternative ASR | Not bundled | **Stub** | `SherpaOnnxLib.kt` returns "not implemented in this build" with TODO notes. Do not list it as working. |
| **GemmaLib text handles** | In-app LLM post-processing | `libsmolvlm_jni.so` | **Stub** | `GemmaLib.kt` reports the native handle API is not implemented; `LlmClient` (HTTP provider) is the working path. |

## Residency and release

- `ModelManager` enforces one heavy engine at a time.
- `EngineRelease` owns native release calls: Whisper, LCM, upscalers, VLM.
- Switching kinds unloads the previous engine; concurrent requests during a load
  receive `503 loading` with `retry_after`, not corrupt output.
- The LCM engine is released after an idle period; OCR builds and releases its
  engine per request because of its large CPU peak.

## Model asset engines

Counted from `ModelCatalog.kt` on 2026-12-07:

```text
whisper.cpp   7   (tiny, base, small, medium, large-v3, full turbo, turbo q5_0)
onnxruntime   5   (LCM DreamShaper INT8, LCM SD1.5, DeOldify, DDColor full, DDColor artistic)
llama.cpp     3   (Gemma 4 E2B, SmolVLM2 500M, Liquid Fusion VL 2B)
vulkan-ncnn   2   (Real-ESRGAN x4plus, Real-ESRGAN anime)
litertlm      1   (Xiaomi-OCR-0)
```

A model listed here is installable, not automatically validated. See
`docs/RUNTIME-CATALOGUE-CHECKLIST.md` and `docs/ANDROID-DOWNLOAD-CATALOGUE.md`
for verified URLs and known limits.

## Golden image regression

`android/tests/test_golden_images.py` re-runs a fixed LCM request and compares an
8x8 average hash against `testdata/golden/*.json` (hamming tolerance). The first
reference (`lcm-sd15.json`, 256x256, 4 steps, seed 42) was captured on the vivo
V2415 and passes with hamming 0.

Note from that run: the `lcm-dreamshaper-int8-onnx` asset contains the raw INT8
UNet graph with `ConvInteger(10)`, which ORT Android does not implement. The
engine now prefers `unet/model_qdq_inline.onnx` when present; otherwise that
asset fails to init with an honest error. Use a QDQ-converted model or the FP32
`lcm-sd15-onnx` asset.
