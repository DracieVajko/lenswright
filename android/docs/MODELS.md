# Android model catalogue

Every installable asset in `ModelCatalog.kt` with its engine and the honest
runtime status. “Works” means the engine path exists and, where marked, was run
on a device; a downloaded model is never a support claim by itself.

Engine details: [`ENGINES.md`](ENGINES.md). Downloads and URL evidence:
[`../../docs/ANDROID-DOWNLOAD-CATALOGUE.md`](../../docs/ANDROID-DOWNLOAD-CATALOGUE.md).

## Transcription (whisper.cpp) — all work

Policy: Q8 variants for the size ladder, plus two full-precision references
(turbo and small). `large-v3` Q8 is not published upstream, so the large Q8 slot
is `whisper-large-v3-turbo-q8_0`.

| Asset | Size | Quant | Notes |
|---|---:|---|---|
| `whisper-large-v3-turbo` | 1.55 GB | FP16 | turbo full-precision reference |
| `whisper-large-v3-turbo-q8_0` | 874 MB | Q8_0 | the large Q8 option |
| `whisper-small` | 465 MB | FP16 | smaller full-precision reference |
| `whisper-medium-q8_0` | 823 MB | Q8_0 | middle option |
| `whisper-small-q8_0` | 264 MB | Q8_0 | near-lossless small |
| `whisper-base-q8_0` | 81 MB | Q8_0 | low memory |
| `whisper-tiny-q8_0` | 43 MB | Q8_0 | smallest usable |

All use the same `whisper.cpp` JNI engine, so “works” is shared; accuracy and
memory differ. The large variants are not load-validated on the V2415 yet.

## Image generation (ONNX Runtime)

| Asset | Size | Engine | Status |
|---|---:|---|---|
| `lcm-sd15-onnx` | 3.9 GB | onnxruntime | **Works** for generation; img2img/inpaint/outpaint need `vae_encoder/model.onnx`, which this package lacks |
| `lcm-dreamshaper-int8-onnx` | 1.6 GB | onnxruntime | **Works after QDQ conversion** (verified on the V2415: inpaint, outpaint and img2img returned 200). The shipped raw INT8 UNet uses `ConvInteger` and fails; convert with `tools/convert_lcm_qdq.py` to `unet/model_qdq_inline.onnx`. NNAPI rejects the QDQ graph, so the engine falls back to CPU/XNNPACK. Has `vae_encoder` |

## Upscaling (NCNN / Vulkan)

| Asset | Size | Status |
|---|---:|---|
| `realesrgan-x4plus-ncnn` | 45 MB | **Works** on device |
| `realesrgan-x4plus-anime-6b` | 45 MB | Same runtime; anime weights from the official NCNN zip |

## Vision-language (llama.cpp)

| Asset | Size | Status |
|---|---:|---|
| `smolvlm2-500m-gguf` + mmproj | 520 MB | **Works**: caption verified on the V2415 (5.6 s, engine `smolvlm-llama`) |
| `smolvlm2-2.2b-gguf` + mmproj | 1.7 GB | Larger VLM for 8 GB+ phones; same runtime, not load-validated |
| `liquid-fusion-vl-2b` + mmproj | 1.41 GB | **Runtime pending** (upstream LFM3-VL support in review) |
| `gemma4-e2b-gguf` | 3.2 GB | Text only; `GemmaLib` native handles are a stub, so post-processing uses HTTP `LlmClient` instead |

## OCR (LiteRT-LM)

| Asset | Size | Status |
|---|---:|---|
| `xiaomi-ocr-0` | 1.25 GB | **Works** on device (arm64 CPU, 3–4 GB free RAM) |

## Colorization (ONNX Runtime)

| Asset | Size | Status |
|---|---:|---|
| `deoldify-artistic` | 243 MB | **Works** on device |
| `ddcolor-full` | 435 MB | Same engine |
| `ddcolor-artistic` | 935 MB | Same engine |

## What “works” does not mean

- No Snapdragon/MediaTek/Exynos/Tensor comparison was measured.
- Thermal throttling, long-run stability and every model/engine pair still need
  per-device runs.
- `caption`/`chat` needs `smolvlm2-500m-gguf` installed.
- A model with `runtime_pending` downloads fine but cannot run yet.
