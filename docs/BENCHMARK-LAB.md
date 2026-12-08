# Benchmark lab — measured on-device results

Every number here is a real run on the listed device, not an estimate. A single
run is not a benchmark suite: treat these as evidence for this device and this
build, not as a cross-device ranking.

## Device

| Field | Value |
|---|---|
| Device | vivo V2415 |
| OS | Android 17 (API 37) |
| ABI | arm64-v8a |
| RAM | 11.6 GB total |
| Screen | 1260×2800 @ 480 dpi |
| SoC family | not recorded (ADB was unavailable during capture) |
| Date | 2026-12-07 |

## Image generation (ONNX LCM)

| Field | Value |
|---|---|
| Model | `lcm-sd15-onnx` (FP32 ONNX LCM Dreamshaper) |
| Request | 256×256, 4 steps, seed 42, prompt “a red cube on a white table, studio light” |
| Engine reported | `onnx-lcm` |
| Wall time before tuning (runs) | 36.9 s · 36.7 s · 35.9 s · 35.1 s · 34.3 s |
| Wall time after tuning | 31.0 s (cold) · 16.3 s (warm, model resident) |
| Golden hash | PASS, hamming distance 0 before and after |

Tuning (2026-12-08): all cores up to 8 for intra-op, inter-op threads 1,
sequential execution mode, XNNPACK thread count set. The output hash is
unchanged, so this is a speed change, not a quality change. The warm number is
not comparable to the cold runs: the model stays resident between requests.

A 512×512 request is larger and was not measured in this pass.

Failure evidence, not a benchmark: `lcm-dreamshaper-int8-onnx` fails to
initialize with `ConvInteger(10)` not implemented by ORT Android. The engine now
prefers `unet/model_qdq_inline.onnx` if the model folder has one.

## Speech recognition (whisper.cpp)

| Field | Value |
|---|---|
| Model | `whisper-large-v3-turbo-q5_0` (548 MB) |
| Input | `jfk.wav`, 11.0 s |
| Wall time | 22.8 s |
| Ratio | ~2.1× the audio duration (slower than realtime) |
| Output | correct transcript |

The run includes upload, decode, inference and response; cold/warm state was not
separated.

## How to reproduce

```powershell
adb forward tcp:8199 tcp:8101

# image golden + timing
python android/tests/test_golden_images.py --base http://127.0.0.1:8199

# ASR timing
curl.exe -sS -X POST http://127.0.0.1:8199/v1/audio/transcriptions `
  -F "file=@jfk.wav" -F "language=en" -F "response_format=text" `
  -w "%{time_total}`n"
```

## Limits

- One device, one build; no thermal control, no repeated trials, no confidence
  intervals.
- No GPU/NPU provider comparison was measured.
- No claim is made about Snapdragon, MediaTek, Exynos or Tensor performance.
- Model download throughput was not measured.
