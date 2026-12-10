# Rust and RAM proposal (2026-12-10)

Scope: this repository as it is now - the Android app (`android/`), the
shared Rust crates (`rust/`), and the existing plans in `docs/`. The PC
edition lives in the separate `lenswright-pc` repository and was not cloned
here, so nothing below claims to have reviewed it.

Sources of the numbers:
- Measured in `OPTIMIZATION-PLAN-2026-12-10.md` (quoted, not re-measured
  here): APK 79.59 MB, dex 23 MB, app code ~0.65 MB, cold launch 365 ms,
  PSS 153 MB after launch, 589 MB after one Real-ESRGAN upscale, 311 MB after
  the 45 s idle unload with ~165 MB of GL/EGL buffers still held.
- Measured now with REA on the shipped JNI bridge (`liblw_native.so`):
  ELF64 arm64, 290,896 bytes, `DT_NEEDED` = `libdl.so`, `libc.so` only,
  no rpath/runpath, no SONAME, stripped, NX + RELRO enabled,
  `aarch64_bti_pac: disabled`, no cargo-auditable `.dep-v0` section.
- Rust port inventory: `RUST-PORT-STATUS.md` (124 PC tests; `lw-moe` and
  `lw-jni` done for Android; Kotlin server/UI replacement not started).

Anything not from those two sources is marked **estimate** or **unmeasured**.

## 1. Where the memory actually goes (Android)

| Consumer | Evidence | Proposal |
|---|---|---|
| GL/EGL buffers after engine unload (~165 MB) | measured PSS breakdown | **Highest value.** Destroy the EGL surface/context and delete textures in the upscaler's close path before releasing the model. Verify with `dumpsys meminfo <pkg>` "GL mtrack" before/after the 45 s idle unload. |
| Native heap during an upscale (332 MB peak) | measured | Release intermediate bitmaps earlier; keep one ORT/NCNN run at a time (already the policy). |
| Dex 23 MB | measured | R8 + resource shrinking with a real keep-rule set (Gson models, ONNX Runtime, LiteRT-LM), then smoke every screen. Also check `kotlin-reflect` (1.5 MB) and jansi DLLs (~0.3 MB). |
| APK libs ~65 MB | measured | Optional engines via Play Feature Delivery / on-demand download - trades offline availability. Decide per engine, do not bundle every runtime. |
| Foreground server battery | unmeasured | Measure before tuning: `dumpsys batterystats`, 30 min idle server vs 30 min with requests. |

## 2. Rust candidates, ranked by RAM/CPU win per effort

1. **Model file mapping through `lw-mmap`** (already exists and is tested in
   `rust/`). If the Kotlin loader reads GGUF/safetensors into the Java/native
   heap, mapping the file instead removes one full copy and lowers the peak
   during load. Effort M; verify: peak PSS during model load, before/after.
2. **GGUF metadata parsing in Rust** instead of Kotlin (`GgufMeta.kt` is the
   current Kotlin parser). `lw-gguf` already parses metadata and tensor
   directories in the PC server. Effort M; verify: the same model reports
   identical quant/context/parameter counts, and parse time + allocations drop
   on a 4 GB GGUF.
3. **Inference thread policy** (CPU governor, not a rewrite): cap ORT/NCNN
   intra-op threads to the number of big cores and set
   `Process.setThreadPriority` for the inference thread. Effort S; verify:
   time per upscale and per token, plus battery drain, on the V2415.
4. **HTTP server in Rust (axum) replacing Ktor** on Android. The PC server
   already has the routes in Rust; the Android row says "not started".
   Effort XL; the RAM win at idle is modest, the CPU-per-request win is real.
   Do it only after 1-3 and after measuring what Ktor actually costs.
5. **Branch protection for the JNI bridge**: REA shows BTI/PAC disabled on
   arm64. Hardening, not RAM; investigate supported rustc/NDK flags before
   changing, then verify with REA again.

## 3. What not to port to Rust

- Compose UI and Android lifecycle code: Rust would add a bridge, not remove work.
- Inference engines (ONNX Runtime, LiteRT-LM, llama.cpp, whisper.cpp): they are
  already native C/C++; rewriting them is years of work for no user-visible win.
- Camera, media recording, SAF file access: platform APIs are the point.
- Download manager: the current HTTP stack is not the bottleneck.

The rule from `RUST-PORT-STATUS.md` stays: a row is Done only when the Rust
code runs with a test or a measured run; the Kotlin/Python implementation stays
until then.

## 4. Concrete next five tasks (acceptance criteria)

1. Free GL/EGL buffers on unload - PSS after idle unload minus GL mtrack
   reported in the same units; target: GL mtrack near zero.
2. R8 keep rules on a branch - release build succeeds, all 148 unit tests pass,
   12-screen smoke + one Real-ESRGAN run, APK dex size recorded.
3. Thread policy - a benchmark table (upscale seconds, tokens/s, battery %/30
   min) before/after, same device, three runs each.
4. `lw-mmap` in the loader - peak PSS during one model load before/after.
5. REA re-check of `liblw_native.so` after enabling any branch protection.

## 5. Open questions

- Is `libsd.so` needed on every device, or can it be an on-demand feature?
- Which engines does the V2415 actually use in a week of real use?
- What is the battery cost of the foreground server? No measurement exists.
