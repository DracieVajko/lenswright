# Android model checklist

What is installed on the test device, what works, and what still needs a
decision. Update this file when a model is downloaded, removed, or its status
changes. Engine details: [`../android/docs/ENGINES.md`](../android/docs/ENGINES.md).

Last inventory: 2026-11-11; audio defaults updated 2026-12-04; PC section removed
2026-12-07 with the PC edition split.

Audio defaults: the full `whisper-large-v3-turbo` asset is the default when
installed; `large-v3`, `q5_0`, `medium`, `small`, `base` and `tiny` are optional.
The large variants are not load-validated on this device.

## Test device (`10AEBU1ZU8001GK`, vivo V2415, Android 17, 11.6 GB RAM)

| Model | On disk | Used by | Status | Decision |
|-------|---------|---------|--------|----------|
| `whisper-large-v3-turbo-q5_0` | 548 MB | `/v1/audio/transcriptions` | Working (on-device JFK run 2026-12-07) | keep |
| `lcm-dreamshaper-int8-onnx` | 2.3 GB | `/v1/images/generations` | Working | keep |
| `realesrgan-x4plus-ncnn` | 56 MB | `/v1/images/upscale` | Working | keep |
| `smolvlm2-500m-gguf` | 521 MB | `/v1/images/caption`, `/v1/chat/completions` | Runtime bundled | keep |
| `xiaomi-ocr-0` | 1.2 GB | `/v1/images/ocr` | Working, slow | keep |
| `gemma4-e2b-gguf` | not downloaded | Post-processing switch | Catalog option; native handles are a stub | **TODO: keep or remove** |
| Gemini Nano (AICore) | system-managed | `/v1/text/summarize` | Working | keep |

Notes:

- Gemma 4 E2B is optional (3.2 GB). Without it the post-processing switch is
  inert and the transcript is unchanged; `LlmClient` over HTTP is the working
  path.
- Gemini Nano is a separate on-device path.
- `liquid-fusion-vl-2b` is downloadable but `runtime_pending` (upstream
  llama.cpp LFM3-VL support is still in review).
- Full `whisper-large-v3-turbo` and `large-v3` are offered but not validated on
  this phone; expect memory pressure.

## Decision queue

- [ ] **Gemma 4 E2B GGUF (3.2 GB)** — keep the optional entry and document the
      stub, or remove it so the UI does not offer a dead feature.
- [ ] **Whisper large variants** — measure load time and memory on the V2415
      before recommending full turbo over q5_0.
- [ ] **Liquid Fusion VL 2B** — bundle a llama.cpp build with LFM3-VL support,
      then run a real load/inference test.
