# Android — the phone as a Lenswright server

The phone is a standalone, offline-first AI server with a native UI. It has no
WebUI and no mandatory PC dependency. The optional Local / Remote / Auto modes
can forward heavy non-live requests to a PC server.

## Features

| Feature | Status | Engine |
|---|---|---|
| Transcribe / translate | implemented | whisper.cpp JNI, 30 s auto-split chunks |
| Transcript + subtitles | implemented | SRT/VTT/JSON, `both` = `.txt` + `.srt` |
| Recording quality | implemented | AAC spare / standard / high, fallback to standard |
| Delete source after success | implemented, opt-in | only after confirmed outputs |
| Generate (txt2img) | implemented | ONNX Runtime, LCM-Dreamshaper QDQ or LCM-SD 1.5 |
| Edits / inpaint | implemented | ONNX Runtime + latent mask blend |
| Harmonize / outpaint | implemented | CPU/ONNX image operations |
| Upscale | implemented with weights | Real-ESRGAN NCNN/ONNX |
| Colorize | implemented with weights | DeOldify/DDColor ONNX |
| Caption / chat | implemented with model + runtime | SmolVLM2 via bundled llama.cpp VLM |
| OCR | implemented with model | LiteRT-LM, Xiaomi-OCR-0 int8, CPU |
| FFmpeg tools | implemented (subset) | MediaCodec / MediaMuxer |
| Folder tasks | implemented | WorkManager + SAF tree |
| Debug console | implemented | app-wide, scrollable, Logcat mirror |

“Implemented” does not mean `VALIDATED` on every phone. Device/runtime evidence
is recorded separately; no on-device performance claim is made here.

A feature whose model or runtime is missing returns `503` with a reason. It never
fakes output.

## UI

Native tab bar: **Server / Generate / Transcribe / Upscale / Caption / Edit &
Inpaint / Tools / Tasks / Outputs / Models / Settings**.

- **Server:** status, START/STOP, PC model browser, settings, activity log.
- **Generate:** prompt, size, steps, preview, save, parameters.
- **Transcribe:** installed-only model picker, language, output format
  (`both/txt/md/srt/vtt/json`), recording quality, VAD/auto-split, delete-source,
  progress and scrollable console.
- **Upscale / Caption:** image picker, action, output; OCR button.
- **Models:** collapsible groups, install/uninstall/cancel, progress, custom URL
  models, obsolete-download cleanup.
- **Tasks:** scheduled folder transcription; source deletion only after output.
- **Console:** bounded 500-entry history, level filters, copy/clear; tokens and
  API keys are redacted.

## Model management

`ModelCatalog.kt` is the install source of truth. Every URL is verified and every
asset has an exact file list; SHA-256 pins fail loudly if the file changes.

| Group | Key assets | Engine |
|---|---|---|
| Transcription | whisper large-v3-turbo (full, default), large-v3, q5_0, medium, small, base, tiny | whisper.cpp |
| Image generation | LCM-Dreamshaper INT8 ONNX, LCM-SD 1.5 ONNX | onnxruntime |
| Upscale | Real-ESRGAN x4plus NCNN/ONNX | vulkan-ncnn / onnxruntime |
| Vision-language | SmolVLM2 500M GGUF + mmproj; Liquid Fusion VL 2B Q4_K_M + mmproj (`runtime_pending`) | llama.cpp |
| OCR | Xiaomi-OCR-0 int8 LiteRT-LM | litertlm |
| Colorization | DeOldify Artistic, DDColor full/artistic | onnxruntime |
| Custom | direct URL (GGUF/ONNX/bin/safetensors) | depends on type |

`ModelDownloader` provides:

- HTTP Range resume (`<file>.part`),
- staging under `models/.staging/<id>/`, moved after completion,
- `.READY` manifest with sizes and SHA-256 when pinned,
- API/UI progress and cancellation,
- legacy `.READY` migration,
- install state used by every model picker.

**Installed-only pickers:** uninstalled models are hidden. A saved selection is
preserved when still installed; otherwise the first installed model is chosen.
With no installed model the action is disabled and the UI points to **Models**.
Remote/Auto pickers use the PC’s `installed` flag; Local uses
`ModelDownloader.isReady()`.

## Curated catalogue

The bundled curated catalogue is metadata, not an install manifest:

- `assets/catalogue/android_catalogue.json` — 19 supplied records.
- `assets/catalogue/additions.json` — overlay with Liquid Fusion.
- `assets/catalogue/aliases.json` — local asset → catalogue aliases.

All records are `catalogue_only=true`, `installable=false`. A model appears twice
when it has both roles: a metadata record and a separate install asset. Liquid
Fusion is the current example: downloadable Q4_K_M + mmproj, but
`runtime_pending` because llama.cpp LFM3-VL support is still upstream review.

## API

| Endpoint | Description |
|---|---|
| `GET /health` | status, RAM, loaded model |
| `GET /v1/models` | installable models + kinds |
| `GET /v1/models/catalog` | catalogue, engine, install state |
| `POST /v1/models/install` | `{"id": "..."}` → background download |
| `GET /v1/models/progress/{id}` | state/percent/bytes |
| `POST /v1/models/cancel` | cancel download |
| `POST /v1/models/uninstall` | delete weights + manifest |
| `POST /v1/models/add` | `{"name","kind","url"}` custom model |
| `POST /v1/models/delete` | delete a custom model |
| `POST /v1/audio/transcriptions` | local whisper.cpp, output formats |
| `POST /v1/audio/translations` | local whisper.cpp |
| `WS /v1/realtime` | OpenAI transcription session |
| `POST /v1/images/generations` | local ONNX LCM |
| `POST /v1/images/edits|inpaint|harmonize|outpaint|upscale|colorize` | local engines with weights |
| `POST /v1/images/caption` | SmolVLM2; 503 when model/runtime missing |
| `POST /v1/images/ocr` | Xiaomi-OCR-0 LiteRT-LM |
| `POST /v1/chat/completions` | SmolVLM2 vision chat |
| `POST /v1/videos/upscale` | 503: PC-only |
| `POST /v1/batch` | batch jobs on device |
| `GET /v1/ffmpeg/presets`, `POST /v1/ffmpeg/{op}` | MediaCodec tools |
| `GET /v1/settings` | runtime info |

Transcription accepts `response_format` and `output_format` (`txt`, `md`, `srt`,
`vtt`, `json`, `both`). `both` returns `.txt` + `.srt`; `delete_source` is
advisory to the app, which deletes the selected URI only after a confirmed output
list.

## Single-resident models

Only one heavy engine is loaded at a time:

- image generation releases Whisper before loading LCM,
- audio releases the LCM engine before loading whisper,
- OCR releases resident engines first (its CPU peak is 3.3–4.3 GB),
- `ModelManager` enforces the switch; cold-load requests receive `503 loading`
  with `retry_after`, not corrupt output.

## Hardware adaptation

- Threads: `Runtime.availableProcessors()` clamped to 1–8; `largeHeap` enabled.
- Default image size: 512×512; `HardwareProfile` can reduce it on low-RAM devices.
- Each model declares its engine; unsupported engines return 503.
- `large-v3` and Liquid Fusion are high-memory options and are not validated on a
  physical phone in this repository. Do not treat installability as support.

## Known blockers / limits

- **Liquid Fusion:** runtime pending; llama.cpp LFM3-VL is upstream review.
- **PC-only OCR models:** Android answers 503 with the supported model list.
- **Video upscale:** PC-only.
- **Advanced FFmpeg filters:** not implemented in MediaCodec tools; 503.
- **No device in CI:** thermal, Vulkan, MediaTek grey-stripe, download-completion
  and model-load behaviour require a real device plus attached test run.
- **Lint:** 0 errors, warnings remain; ML Kit/LiteRT Kotlin metadata warnings are
  dependency-version noise.

## OCR

`XiaomiOcrEngine.kt` runs the official Google LiteRT-LM conversion
(`litert-community/Xiaomi-OCR-0`, `Xiaomi-OCR-0_int8.litertlm`, 1.25 GB) through
`litertlm-android` on arm64 CPU.

- Input: EXIF orientation, center on white 4:7 canvas, resize to 768×1344, PNG.
- One engine + conversation per request, closed afterwards (recurrent state must
  not leak between pages).
- ~10–60 s/page depending on device; 3–4 GB free RAM needed.
- Missing model / low RAM / engine failure return 503 with required/free MB.

## Security

The app binds `0.0.0.0:8101` for LAN clients. Authentication is off by default;
set a token in Settings to require `Authorization: Bearer <token>` on `/v1/*`
(`/health` stays open). Use a trusted LAN or tailnet; do not expose port 8101 to
the internet. Cleartext HTTP is intentional for localhost/LAN and should be
reviewed before any public deployment.

## Background operation and scheduled tasks

The local server runs in a foreground service (`DiffusionService`):

- `startForeground()` with the `dataSync` type (plus microphone/media projection only while those features are used).
- `START_STICKY`, so Android recreates the service after it is killed.
- The notification is low-importance and ongoing; without notification permission it may be hidden, but the service still runs.

Additional reliability controls:

- **Boot receiver:** `RECEIVE_BOOT_COMPLETED` + `BootReceiver` restarts the server after a reboot when **Start server after reboot** is enabled (default on). WorkManager's own receiver also reschedules periodic tasks after boot.
- **Battery exemption:** Settings → **Battery: allow background** opens the system exemption dialog (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`). On vivo/iQOO the system routes to its own power-saving screen; the status line below the button reports whether the app is actually exempt.
- **Scheduled tasks:** the Tasks tab uses WorkManager periodic work (minimum 15 minutes; daily work is 24 h with an initial delay). It requires storage not low and survives reboots through WorkManager.
- **Lazy loading:** model weights are loaded on first request, one heavy engine at a time, and released after the idle timeout. The server starts with no weights loaded.

Limits that are not hidden:

- OEM battery managers (vivo, Xiaomi, Samsung, …) can still restrict background work beyond Android's own doze rules; the exemption dialog is the supported request, not a guarantee.
- Android 15+ imposes a time limit on `dataSync` foreground services for apps targeting API 35+. This app targets API 34, so the limit does not apply yet; revisit before raising `targetSdk`.
- WorkManager's 15-minute floor cannot be bypassed for recurring folder tasks.

## Hardware adaptation (any SoC)

`SocProfile` classifies Qualcomm Snapdragon, MediaTek, Exynos, Google Tensor and unknown SoCs from Android Build fields, with branding used only as a hint. `/v1/device/profile` reports `soc.family` and `accelerators.preferred_providers`.

- **Qualcomm:** QNN (Hexagon NPU) when available and a context binary exists, otherwise NNAPI, then XNNPACK CPU.
- **MediaTek / Exynos / Tensor / unknown:** NNAPI (vendor GPU/NPU as implemented), then XNNPACK CPU.
- ONNX Runtime threads are clamped from the CPU core count; image size and device tier come from the JVM heap cap; thermal status is read from PowerManager; storage checks use StatFs before downloads.

No backend is claimed as validated on a device merely because it is detected. GPU/NPU execution, thermal behaviour and Vulkan drivers are device-specific.

## FFmpeg (optional)

The APK ships no ffmpeg binary. `FfmpegEngine` uses one if the user provides it at `nativeLibraryDir/libffmpeg.so`, `filesDir/ffmpeg` or `settings[ffmpeg_path]`. `POST /v1/ffmpeg/run` accepts repeated `arg` form fields with `{input}`/`{output}` placeholders. Without a binary the MediaCodec tools remain the default and unsupported operations answer honestly.

### Server lifecycle modes

Settings → **Server lifecycle** persists one of four modes:

| Mode | Boot | Behavior |
|---|---|---|
| Manual | no start | User starts/stops from the Server screen. |
| Always on | starts | Keeps running; Android restarts the sticky service. |
| Scheduled only | no start | A scheduled task tries to start the server, and it is stopped again after the task when the task started it. Background foreground-service limits can refuse the start; the task itself still runs through WorkManager. |
| Keep running once started | starts only if it was running at shutdown | Once started, it stays until the user stops it. |

The last running state is stored with the mode, so a reboot can restore the intended behavior. The battery-exemption button remains the supported way to ask Android not to pause the server in the background; OEM power managers may still restrict it.

Removed catalogue entries are not lost: if their folder and `.READY` manifest still exist, `OrphanAssets` rebuilds a local-only asset (`<id> (obsolete)`) so the model pickers can keep using it until the user deletes it in Models.
