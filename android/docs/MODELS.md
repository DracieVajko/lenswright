# Android model catalogue

Every installable asset in `ModelCatalog.kt` with its engine and the honest
runtime status. “Works” means the engine path exists and, where marked, was run
on a device; a downloaded model is never a support claim by itself.

Engine details: [`ENGINES.md`](ENGINES.md). Downloads and URL evidence:
[`../../docs/ANDROID-DOWNLOAD-CATALOGUE.md`](../../docs/ANDROID-DOWNLOAD-CATALOGUE.md).

## Transcription (whisper.cpp) — all work

| Asset | Size | Quant | Notes |
|---|---:|---|---|
| `whisper-large-v3-turbo` | 1.55 GB | FP16 | default when installed |
| `whisper-large-v3-turbo-q8_0` | 874 MB | Q8_0 | near-lossless, 8 GB+ phones |
| `whisper-large-v3-turbo-q5_0` | 547 MB | Q5_0 | fast fallback; verified on device |
| `whisper-large-v3` | 2.95 GB | FP16 | highest accuracy, high RAM |
| `whisper-large-v3-q5_0` | 1.08 GB | Q5_0 | smaller large-v3 |
| `whisper-medium` | 1.5 GB | FP16 | balanced |
| `whisper-medium-q5_0` | 539 MB | Q5_0 | medium accuracy, small |
| `whisper-small` | 465 MB | FP16 | lower memory |
| `whisper-small-q8_0` | 264 MB | Q8_0 | near-lossless small |
| `whisper-base` | 141 MB | FP16 | fastest useful baseline |
| `whisper-base-q8_0` | 81 MB | Q8_0 | small and more accurate than f16 base |
| `whisper-tiny` | 74 MB | FP16 | minimum footprint |
| `whisper-tiny-q8_0` | 43 MB | Q8_0 | smallest usable |

All use the same `whisper.cpp` JNI engine, so “works” is shared; accuracy and
memory differ. The large variants are not load-validated on the V2415 yet.

## Image generation (ONNX Runtime)

| Asset | Size | Engine | Status |
|---|---:|---|---|
| `lcm-sd15-onnx` | 3.9 GB | onnxruntime | **Works** for generation; img2img/inpaint/outpaint need `vae_encoder/model.onnx`, which this package lacks |
| `lcm-dreamshaper-int8-onnx` | 1.6 GB | onnxruntime | **Fails on Android as shipped**: raw INT8 UNet uses `ConvInteger`. Works after converting with `tools/convert_lcm_qdq.py` to `unet/model_qdq_inline.onnx`; has `vae_encoder` |

## Upscaling (NCNN / Vulkan)

| Asset | Size | Status |
|---|---:|---|
| `realesrgan-x4plus-ncnn` | 45 MB | **Works** on device |
| `realesrgan-x4plus-anime-6b` | 45 MB | Same runtime; anime weights from the official NCNN zip |

## Vision-language (llama.cpp)

| Asset | Size | Status |
|---|---:|---|
| `smolvlm2-500m-gguf` + mmproj | 520 MB | Runtime bundled (`libsmolvlm_jni`); not installed on the test device, so caption/chat is unverified there |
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
