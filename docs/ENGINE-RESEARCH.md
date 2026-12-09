# Image engine research (Android + PC)

Research log for the "which engine should Lenswright use?" work, split into the
two sides: **Android** and **PC (Windows / Linux / macOS)**. External facts are
cited; anything measured here is marked **measured**; everything else is
**inferred**.

Date: 2026-12-09. Device: vivo V2415, Android 17, arm64-v8a, 11.6 GB RAM.
PC: RTX 3060 Laptop, Ryzen 7 8845HS class.

## TL;DR

- **Android:** ONNX Runtime + LCM (ours) is correct but not the fastest or most
  reliable. The strongest alternatives are **stable-diffusion.cpp** (GGUF,
  CPU/Vulkan/OpenCL, same exec-from-jniLibs pattern as FFmpeg) and the
  **Qualcomm QNN + MNN** pair used by shipping SD apps. LiteRT/ExecuTorch are
  strong for small vision models, not for diffusion today.
- **PC:** PyTorch+Diffusers is still the quality reference; `sd.cpp` is the
  portable small one; vendor stacks (TensorRT, OpenVINO, CoreML, MLX, DirectML,
  ROCm) are per-hardware accelerators.
- **Rust:** realistic for the engine core with `candle` (CUDA/Metal/CPU,
  SD1.5/SDXL/Turbo examples) or `ort` (ONNX Runtime bindings), not for
  reimplementing every kernel. Keep the Kotlin UI/server and the Python PC server.

## 1. Android engines

| Engine | Maintainer | Model format | Backends | Strengths | Limits | Licence |
|---|---|---|---|---|---|---|
| ONNX Runtime | Microsoft | `.onnx` | CPU/XNNPACK, NNAPI, QNN | Broadest coverage, one format for PC+Android | NNAPI deprecated; QDQ rejected on some devices; no Vulkan | MIT |
| NCNN | Tencent | `.param` + `.bin` | ARM CPU, Vulkan | Tiny, fast ARM CPU, Vulkan | Own format, conversion needed | BSD-3 |
| MNN | Alibaba | `.mnn` | CPU, Vulkan, OpenCL, Metal, NNAPI | Strong mobile GPU path, shipping SD apps | Conversion/op coverage varies | Apache-2.0 |
| Qualcomm QNN | Qualcomm | QNN context | Hexagon NPU, Adreno | Fastest on Snapdragon | Snapdragon only, vendor terms | Qualcomm terms |
| LiteRT | Google | `.tflite`, `.litertlm` | CPU, GPU, NNAPI, Hexagon | Most mature Android runtime, best delegate coverage | Not a diffusion runtime today | Apache-2.0 |
| ExecuTorch | Meta | `.pte` | XNNPACK, Vulkan, QNN | PyTorch-native export, Vulkan delegate | Younger, diffusion coverage thin | BSD-style |
| stable-diffusion.cpp | leejet | GGUF, safetensors | CPU, Vulkan, OpenCL (CUDA on PC) | One small binary, SD1.5/SDXL/Flux, quantization, VAE tiling | No official Android binary; NDK build | MIT |
| llama.cpp (mtmd) | ggml-org | GGUF | CPU, Vulkan | VLM caption/chat | Not an image generator | MIT |

- A shipping comparison reports `local-dream` at ~5–10 s (QNN NPU) and
  ~15–30 s (MNN/OpenCL GPU) for 512×512, while `sd-server` (sd.cpp CPU) is
  minutes ([expo-ondevice-diffusion](https://github.com/gauthamvr/expo-ondevice-diffusion)).
- That project runs both engines as **standalone ARM64 executables** spawned by
  the app, so a native crash kills the child, not the app.
- `sdcpp-on-android` documents the NDK build and renaming `sd-cli` to
  `libsd.so` in `jniLibs/arm64-v8a` ([repo](https://github.com/akleine/sdcpp-on-android)).
- LiteRT leads on maturity, ExecuTorch on PyTorch-native export
  ([comparison](https://faun.dev/toolbox/executorch-vs-litert)).
- NCNN reaches near-desktop CPU parity on-device for Real-ESRGAN
  ([realesrgan-mobile](https://github.com/IbrahimGhadre/realesrgan-mobile)).

### Measured in this repository

- ONNX LCM SD1.5 FP32, 256×256, 4 steps: **31.0 s cold / 16.3 s warm** after
  thread tuning, golden hash unchanged.
- INT8 DreamShaper failed with `ConvInteger`; after QDQ conversion NNAPI
  rejected the graph and the CPU/XNNPACK retry worked.
- OCR or VLM after diffusion in one process caused a native `Scudo`
  heap-corruption abort; now they run in a `:native` worker process.
- **stable-diffusion.cpp `sd-cli` was built for arm64 here** (NDK 27.3.13750724):
  49.1 MB stripped, NEEDED only `libm/libdl/libc`, packaged as `libsd.so`
  (gitignored; `android/tools/build_sd_cpp.ps1`). On-device generation is the
  next experiment.
- A 3D modeling CLI experiment proved the exec-from-jniLibs pattern generalizes
  (later removed from the app).

### Android verdict

1. Keep ONNX Runtime for compatibility and the existing catalogue.
2. Add `sd.cpp` as a second image backend once the on-device run is verified.
3. Treat QNN as an optional Snapdragon accelerator, not the default.
4. Do not move the server or UI to another language.

## 2. PC engines (Windows / Linux / macOS)

| Engine | Platforms | Backends | Strengths | Limits | Licence |
|---|---|---|---|---|---|
| PyTorch + Diffusers | all | CUDA, ROCm, MPS, CPU, DirectML | Reference quality, new models first | 2–10 GB install, slow cold start | Apache-2.0 |
| ONNX Runtime | all | CUDA, TensorRT, DirectML, CoreML, OpenVINO, ROCm, CPU | One format across PC and Android | Provider op gaps | MIT |
| stable-diffusion.cpp | all | CPU, CUDA, Vulkan, Metal, OpenCL, SYCL | Tiny, GGUF, low VRAM | Fewer model families | MIT |
| ComfyUI | all | via nodes | Huge ecosystem | Heavy, GPL, not embeddable | GPL-3.0 |
| TensorRT | Win/Linux NVIDIA | NVIDIA | Fastest RTX | Engine per GPU/driver | NVIDIA terms |
| OpenVINO | Win/Linux Intel | Intel CPU/iGPU/NPU | Best Intel path | Intel only | Apache-2.0 |
| DirectML | Windows | DX12 GPUs | AMD/Intel/NVIDIA | Sustained-engineering mode | MIT |
| Core ML | macOS | ANE/GPU/CPU | Apple-optimized | macOS only | Apple terms |
| MLX | macOS | Apple GPU | Fast on M-series | macOS only | MIT |

### Rust option on PC

| Crate | What it gives | Backends | Fit |
|---|---|---|---|
| `candle` | Minimal tensor framework with SD1.5/2.1/SDXL/Turbo examples | CUDA, Metal, CPU | Best fit for a portable diffusion core |
| `burn` | General DL framework | CUDA, ROCm, Metal, Vulkan, WebGPU, CPU | One backend abstraction |
| `ort` | ONNX Runtime bindings | Whatever ORT supports | Reuse of our ONNX models |
| `tch-rs` | libtorch bindings | CUDA/CPU | Heavy, defeats the purpose |

**Probe result (measured 2026-12-09):** rustc/cargo 1.99.1 are installed and the
`aarch64-linux-android` target is already present, but a `cargo build` of a
minimal `ort` project failed on the host: no MSVC linker / Visual C++ build
tools (`link.exe`) on this PC. `ort` is also still at `2.0.0-rc.15`, not a final
release. Rust for Android is therefore feasible (the NDK supplies the target
linker) but the PC needs VS Build Tools or the GNU toolchain first.

Sources: [candle SD example](https://github.com/huggingface/candle/tree/main/candle-examples/examples/stable-diffusion),
[candle docs](https://docs.rs/candle-transformers/latest/candle_transformers/models/stable_diffusion/),
[burn](https://github.com/tracel-ai/burn), [ort](https://github.com/pykeio/ort).

### PC verdict

- Keep Python Diffusers as the compatibility path.
- Use `sd.cpp` for low-VRAM machines and the Rust core long-term.
- A Rust engine can be a sidecar with a stable HTTP contract (like FFmpeg).

## 3. Why outputs sometimes look wrong

First-hand findings:

1. **INT8 vs QDQ:** ORT Android cannot run `ConvInteger`; convert to QDQ.
2. **VAE layout:** NCHW vs NHWC decoders; the engine probes a dummy inference,
   a wrong guess shows as channel garbage.
3. **Grey stripes:** historically a bad VAE/stride path on some MediaTek GPUs;
   the pipeline now rejects grey-stripe-like frames.
4. **Quantization artefacts:** q5_0 and INT8 are visibly worse than FP16.
5. **Cross-engine corruption:** ORT + LiteRT + llama.cpp in one process aborted
   with `Scudo ERROR`; worker-process isolation is the fix.
6. **Provider mismatch:** NNAPI can claim support and then reject the graph;
   always keep the CPU/XNNPACK retry.

## 4. Proposed Rust architecture

```
lenswright-core/            Rust library (no UI)
  src/lib.rs                C ABI: lw_generate(params) -> result
  src/backend/              ort.rs | candle.rs | ncnn.rs | mnn.rs
  src/model/                onnx / gguf loaders, quantization metadata
  src/image/                VAE layout probe, tiling, validation
android/app/.../jni        Kotlin JNI wrapper
pc/                         Python server calls the Rust sidecar
```

- **Android:** Rust `cdylib` built with the NDK; `ort` for the ONNX models,
  NCNN/MNN adapters where they win.
- **PC:** Rust binary or PyO3 extension; `candle` with CUDA/Metal.
- **Why Rust:** one engine core, memory safety at the native boundary, static
  binaries, no Python on the hot path.
- **Risks:** JNI+NDK build complexity, `ort`/bundled ORT version matching,
  Vulkan differences per phone.
- **Migration:** (1) port the ONNX LCM pipeline to `ort` on PC, (2) compare
  golden hashes with Kotlin, (3) add candle, (4) build the Android `cdylib`
  behind the existing HTTP API.

## 5. Next experiments

- [x] Build `sd-cli` for Android arm64.
- [ ] Run `sd-cli` on the phone with `gpustack/stable-diffusion-v1-5-GGUF`
      Q4_0 (1.75 GB, SHA-256 pinned) and record time/quality vs ONNX LCM.
- [ ] Build the NCNN Stable Diffusion example for Android, same test.
- [ ] Try the MNN diffusion demo on Adreno, same test.
- [ ] Install VS Build Tools (or the Rust GNU toolchain), then port the ONNX
      LCM pipeline to Rust `ort` and compare golden hashes.
- [ ] Add `sd.cpp` as a second PC backend and compare on the RTX 3060.
- [ ] Keep a per-engine artifact gallery as regression data.

## 6. Open questions

- Two model formats (ONNX + GGUF), or standardize on GGUF?
- Is the Rust port worth it before the engine comparison finishes?
- Licence policy: LGPL FFmpeg is in; GPL components are opt-in only.

## 7. Sources

- https://github.com/leejet/stable-diffusion.cpp
- https://github.com/gauthamvr/expo-ondevice-diffusion
- https://github.com/akleine/sdcpp-on-android
- https://github.com/Tencent/ncnn
- https://github.com/alibaba/MNN
- https://github.com/google-ai-edge/LiteRT
- https://github.com/pytorch/executorch
- https://github.com/huggingface/candle
- https://github.com/tracel-ai/burn
- https://github.com/pykeio/ort
- https://faun.dev/toolbox/executorch-vs-litert
- https://github.com/IbrahimGhadre/realesrgan-mobile
