# Lenswright Android 0.9.2

Built 2026-12-09. versionCode 4, versionName 0.9.2. Release-signed with the
Lenswright key (`CN=Lenswright`, certificate SHA-256 `4adbef81…`).

APK: `C:\Users\DracieVajko\Downloads\Lenswright-0.9.2.apk`
Size: 78.5 MB. SHA-256: `BAE0966BDF13DAE83D63DA3D358F998990ED16220E11B818DF521EB8E2CC680B`.

## What changed

- Scheduled tasks now cover transcription, image generation, img2img editing,
  upscale, colorize, OCR, VLM captioning and system TTS. Image tasks accept a
  prompt, style tags, negative prompt, size, steps, CFG and seed; every task
  supports interval or daily scheduling and editable time/model.
- Creating a task no longer demands a Whisper model unless the task actually
  transcribes audio.
- Add a model now has **Import file**: a GGUF/ONNX/safetensors file from the
  phone is streamed into `models/<id>/` and registered, no URL needed.
- Image models installed from the catalogue or imported appear in Generate;
  `sd.cpp` GGUF checkpoints are sent to `sd-cli`, ONNX LCM stays on ONNX
  Runtime.
- The Models tab no longer repeats installed catalogue entries in a second
  catalogue list.
- Settings no longer jumps to the console while logs arrive; the console
  follows only when it is already at the bottom.
- Outputs is a card gallery with 64 dp thumbnails and sampled decoding (no
  full-size PNG decode per row).
- Tools is a working surface: audio → M4A, image → JPG, extract audio from
  video, and media info. The "experimental" notice is gone; the screen reports
  whether FFmpeg is bundled.
- Generating an image restores the prompt focus and keyboard when the result
  lands.
- The TTS synthesis code is shared between `/v1/audio/speech` and scheduled
  speech tasks.
- **LES / MiniCPM-V 4.7**: `llama.cpp-omni` is built as a 7.01 MB
  `libllamomni.so`. Both the 35B-A3B LCO Q3_gud model (16.6 GB) and the 1B
  Q4_K_M fallback (1.8 GB) are in the catalogue. Tools has a **Run LES** box,
  and `/v1/les/models` + `/v1/les/generate` expose the same test surface. See
  `docs/LES-ENGINE.md`.

## Verification performed

- `:app:testDebugUnitTest`: 144 tests, 0 failures.
- On vivo V2415: `android/tests/verify_device.py` on this APK: **24 checks,
  0 failed** (server, sidebar, FFmpeg, voices, MCP, jobs, compatibility, OCR,
  image generation, harmonize, upscale, colorize, inpaint, outpaint, edits).
- `:app:lintDebug`: 0 errors, 362 warnings (pre-existing Kotlin metadata and
  ML Kit warnings, plus hardcoded strings in the new lab screen).
- Rust `lw-moe` under WSL: 6/6 tests passed; `cargo check` for
  `aarch64-linux-android` succeeds.
- `llama.cpp-omni` static arm64: 7.01 MB stripped, NEEDED `libm/libdl/libc`;
  Linux build exposes `--moe-slot-bank`.
- `:app:assembleRelease`: BUILD SUCCESSFUL, APK signature verified.
- Android Rust `cdylib` probe built with NDK 27 for `aarch64-linux-android`:
  0.44 MB, NEEDED only `libdl.so`/`libc.so`.

## Not verified yet (no device attached)

- Installing this APK and running `android/tests/verify_device.py`.
- The new task kinds on-device: img2img, upscale, colorize, OCR, caption, TTS.
- `sd-cli` generation with a real GGUF checkpoint on the phone.
- Importing a multi-GB GGUF through the new SAF flow (streaming code is
  unit-adjacent only; the copy path itself needs a real file).
- `libllamomni.so` on-device: the 16.6 GB LCO model, `/v1/les/generate`, and the
  best `--moe-slot-bank` value for the V2415. **The 1B LES attempt rebooted the
  V2415**, so this is deliberately not retried unattended; see
  `docs/LES-ENGINE.md`.

## Where to start in the morning

1. Connect the phone and install `Lenswright-0.9.2.apk`.
2. Open Models → Add a model → Import file, pick one downloaded GGUF, then open
   Generate and confirm it appears.
3. Create one task of each kind and use **Run now**; check Outputs.
4. If an image task fails, capture `adb logcat -s TaskWorker` and the task's
   last result line on the Tasks card.
