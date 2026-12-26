# Lenswright for Android

A fully native, local-first AI app and on-device server. It does **not** require
the PC product and does not ship a WebUI. Models are downloaded on demand and the
app works offline afterwards. Optional Local / Remote / Auto modes can forward
heavy non-live requests to a PC server.

- Runtime: Kotlin, Ktor, ONNX Runtime, whisper.cpp, LiteRT-LM, llama.cpp
- Package name: `eu.odysseus.diffusion` (kept for upgrade compatibility)
- Kotlin namespace: `eu.dracievajko.lenswright`
- Minimum Android: 10 (API 29)
- ABI: `arm64-v8a`
- Current release: see `VERSION` in the repository root

## Features

| Area | Current implementation |
|---|---|
| Image generation | ONNX Runtime LCM-Dreamshaper / LCM-SD 1.5 |
| Edits / inpaint / harmonize / outpaint | ONNX Runtime + latent/CPU image operations |
| Upscale | Real-ESRGAN NCNN or ONNX when weights are installed |
| Colorize | DeOldify / DDColor ONNX |
| Transcription | whisper.cpp JNI, 30 s auto-split chunks |
| Subtitles | SRT/VTT, transcript + subtitles, JSON/verbose segments |
| Recording | AAC quality presets: spare / standard / high |
| Source deletion | Optional, only after confirmed output |
| OCR | Xiaomi-OCR-0 (LiteRT-LM), Baidu PP-OCRv5 Latin, Cyrillic and Chinese (ONNX Runtime) |
| Caption / chat | SmolVLM2 via bundled llama.cpp VLM runtime when model is installed |
| Realtime | OpenAI transcription WebSocket `/v1/realtime` |
| Live capture | Microphone + device playback capture, separate transcript files |
| Media tools | MediaCodec/MediaMuxer convert, trim, compress, extract; bundled FFmpeg executable for video frame extraction |
| Video analysis | `POST /v1/video/analyze`: background job; standalone whisper transcript or on-screen OCR (Xiaomi-OCR-0), scene + `max_fps` frame selection, dHash + local edge dedupe, separate `transcript.*` and `screen_text.*` outputs |
| Models | Lazy, resumable, SHA-256 checked where pinned, `.READY` manifests |
| Catalogue | Curated Android records + verified install assets |
| Tasks | WorkManager SAF-folder transcription, optional source deletion |
| Remote | Local / Remote / Auto with PC `/v1` forwarding |
| 3D / CAD | Tools card forwards a prompt to the PC `/v1/3d/generate` |

## Build

Requirements: JDK 17, Android SDK 34, Gradle wrapper 8.10.2. NDK r27 and CMake
3.22.1 are needed for whisper.cpp/Real-ESRGAN native builds; without them the app
still builds and the native engines return an honest 503.

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Lint:

```powershell
.\gradlew.bat :app:lintDebug --no-daemon
```

CI runs the unit tests, lint, a debug build and an emulator start on every push.

If the native sources are missing:

```powershell
powershell -ExecutionPolicy Bypass -File tools/fetch_third_party.ps1
powershell -ExecutionPolicy Bypass -File tools/fetch_ncnn.ps1
powershell -ExecutionPolicy Bypass -File tools/fetch_sherpa_onnx.ps1
```

## First run

1. Open **Server** and press **START**.
2. Open **Models** and install the model families you need.
3. Open **Transcribe**, choose a file or record audio, choose output and quality,
   then run.
4. Everything works offline after the model download.

Model weights are never in the APK. A missing model or runtime returns `503` with
a reason rather than falling back silently.

## Model catalogue

The install source of truth is `ModelCatalog.kt`. Every entry has an exact file
list, size and (where available) SHA-256. The curated catalogue in
`assets/catalogue/android_catalogue.json` is metadata-only; additions live in
`assets/catalogue/additions.json`.

Key audio assets:

| Asset | Size | Notes |
|---|---:|---|
| `whisper-large-v3-turbo` | 1.55 GB | default full turbo |
| `whisper-large-v3` | 2.95 GB | highest accuracy, high RAM |
| `whisper-large-v3-turbo-q5_0` | 547 MB | fast fallback |
| `whisper-medium` | 1.5 GB | balanced |
| `whisper-small` | 465 MB | lower memory |
| `whisper-base` | 141 MB | fastest useful baseline |
| `whisper-tiny` | 74 MB | minimum footprint |

**Liquid Fusion VL 2B** (`Q4_K_M + mmproj`) is downloadable and hash-pinned but
marked `runtime_pending`: llama.cpp LFM3-VL support is still in upstream review.
Its benchmark figures are self-reported, not measured here.

Whisper aliases map PC names (`turbo`, `large`) to Android assets
(`whisper-large-v3-turbo`, `whisper-large-v3`) and back at the request boundary.
The response keeps `requested_model` separate from the resolved `model`.

**Qwen-Audio-3.1** is a cloud/API-only product with no open weights; it is not a
local Android model.

See [`docs/ANDROID-DOWNLOAD-CATALOGUE.md`](../docs/ANDROID-DOWNLOAD-CATALOGUE.md)
and [`docs/RUNTIME-CATALOGUE-CHECKLIST.md`](../docs/RUNTIME-CATALOGUE-CHECKLIST.md).

## UI

See [docs/UI.md](../docs/UI.md) for the screens and design rules.

## API

Base: `http://<phone>:8101`. Without an access token the server answers only to the phone itself. When a
token is set in Settings it also accepts other devices, which must send
`Authorization: Bearer <token>` on `/v1/*`; `/health` stays open.

Core routes:

```text
GET  /health
GET  /v1/models
GET  /v1/models/catalog
POST /v1/models/install | uninstall | cancel | add | delete
GET  /v1/models/progress/{id}

POST /v1/images/generations | edits | inpaint | outpaint | upscale | caption | ocr | colorize
POST /v1/audio/transcriptions | translations
POST /v1/video/analyze
GET  /v1/runtime-catalog | POST /v1/runtime-catalog/{id}/install
GET  /v1/jobs/{id} | POST /v1/jobs/{id}/cancel
GET  /v1/tasks/{id} | POST /v1/tasks/{id}/cancel (video analyze job status/cancel)
POST /v1/chat/completions
POST /v1/batch
GET  /v1/ffmpeg/presets
POST /v1/ffmpeg/{op}
WS   /v1/realtime
```

Transcription uses `response_format` and `output_format` (`txt`, `md`, `srt`,
`vtt`, `json`, `both`). `delete_source` is advisory to the app; the Android server
returns artifacts, and the UI deletes the picked/recorded URI only after a
confirmed JSON output list.

Features that cannot run on the phone return `503` with a reason, including
PC-only OCR models, video upscale and optional ASR engines other than whisper.cpp.

### Engines in the APK

The release APK contains all engines (about 60 MB of native code for
`arm64-v8a`). Five of them (`libsd.so`, `libffmpeg.so`, `libllamomni.so`,
`liblwllama.so`, `liblw_native.so`) are built by hand and pinned by SHA-256 in
`assets/runtime_catalog.json`. A build from source without them still works;
those engines then answer `503` with the reason.

`-PlwCleanBase=true` builds an APK without them. It is not used for releases:
the `runtime-v1` download the catalogue points to is not published yet.
Model weights are always separate downloads.

Video analyze (`POST /v1/video/analyze`) accepts the same multipart fields as
PC (`mode`, `order`, `asr_model`, `language`, `ocr_model`, `scene_threshold`,
`max_fps`, `dedupe`, `dedupe_threshold`, `ocr_min_chars`, `ocr_max_side`,
`ocr_max_tokens`, `output`/`outputs`, `transcript_file`, `request_id`) and
returns `202 {task_id, state:"queued", ...}`. Poll `/v1/tasks/{id}` or
`/v1/jobs/{id}`; cancel with `/v1/tasks/{id}/cancel` or `/v1/jobs/{id}/cancel`.
Outputs are stored as separate `*-transcript.{json,srt,txt,md}`,
`*-screen_text.{srt,md,txt}`, `*-merged.md` and `*-frames.zip` artifacts under
the output store. OCR is local `xiaomi-ocr-0`; PC-only OCR model ids return an
honest `503`.

## Local / Remote / Auto

- **Local:** all work stays on the phone (default).
- **Remote:** non-live requests forward to the configured PC server; an
  unreachable PC returns 502 instead of silently running locally.
- **Auto:** tries the PC first and falls back to local only when the PC is
  unreachable.

`/v1/live/*` and `/v1/realtime` always stay local. Remote mode model pickers use
the PC’s installed flags; local mode uses `ModelDownloader.isReady()`.

## Tests

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest --no-daemon

# Espresso smoke test (needs a connected phone or emulator)
.\gradlew.bat :app:assembleDebugAndroidTest
.\gradlew.bat :app:connectedDebugAndroidTest

# PC-as-client suite against a running phone endpoint
python tests\test_pc_client.py --base http://<phone-ip>:8101
```

JVM tests cover catalogue parsing, compatibility, output contracts, model-picker
fallback, console redaction, PC model JSON/status handling and asset pins.
On-device suites under `tests/` require an attached phone and installed models.

## Documentation

- [`docs/ANDROID.md`](docs/ANDROID.md) — app structure, models, API and limits
- [`docs/ENGINES.md`](docs/ENGINES.md) — every inference engine and its status
- [`contract-compat.md`](contract-compat.md) — compatibility checklist
- [`../docs/ARCHITECTURE.md`](../docs/ARCHITECTURE.md) — shared architecture
- [`../docs/ONDEVICE-PLAN.md`](../docs/ONDEVICE-PLAN.md) — on-device roadmap
