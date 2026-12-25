# Lenswright for Android

Local-first AI on your phone: image generation and editing, transcription with
subtitles, OCR, upscaling, colorization, live capture and media tools, with a
native Android UI and an OpenAI-compatible API on port 8101. Version **0.9.2**.

The app runs fully on the device (offline after models are downloaded), never
bundles model weights, and answers unsupported features with an honest `503`
and a reason instead of fake output.

**Repository:** `DracieVajko/lenswright-android` · **PC edition:**
[DracieVajko/lenswright-pc](https://github.com/DracieVajko/lenswright-pc).

> This repository is the Android app only. The PC server, native desktop app
> and WebUI live in the separate `lenswright-pc` repository.

[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

## Navigation and theme

The app uses a five-item bottom bar: **Home, Create, Media, Tools, More**.
More opens a sheet with all 13 workspaces (Overview, Generate, Transcribe,
Video, Upscale, Caption, Edit + Inpaint, Tools + 3D, Voice, Outputs, Models,
Settings, Tasks). The old 13-item drawer and horizontal tab strip are retired
(kept hidden for state compatibility). The palette is dark-first: ink surfaces,
amber accent, cyan and green status colors.

## Shared protocol and parity

`shared/` carries the API/IPC contract, the parity allowlist and the check
tool shared with the PC repo
([DracieVajko/lenswright-pc](https://github.com/DracieVajko/lenswright-pc)).
The allowlist is the single source of truth; Gradle copies it into assets at
build time. Verify with:

```bash
python shared/tools/parity_check.py --pc <lenswright-pc> --android .
```

Declared PC-only routes answer an honest `503` with the shared reason (see
`shared/protocol/API-CONTRACT.md`); undeclared drift fails the check.

## Blender / 3D on Android

Blender is a desktop application, so the Android server cannot run it. When a
PC server is configured, `/v1/blender/*` and `/v1/3d/formats` are forwarded to
it; otherwise they answer an honest `503` with that reason. The shared
`skills/3d-cad` skill documents the CAD/3D workflow and supported formats.

## Install footprint

Release builds are bare: no model weights and (with `-PlwCleanBase=true`) no
locally built optional engine libraries. `dist/Lenswright-<ver>-android.apk`
contains the Kotlin core and platform libraries; engines and models are
downloaded on demand from the runtime catalog / model catalogue. See
`android/README.md` for the runtime-pack API.

## Features

- **Image generation and editing:** LCM-Dreamshaper QDQ / LCM-SD 1.5 ONNX,
  text-to-image, edits, inpaint, harmonize, outpaint, colorize.
- **Upscaling:** Real-ESRGAN through NCNN/Vulkan or ONNX when weights are
  installed.
- **Transcription:** whisper.cpp JNI with 30 s auto-split chunks, transcript /
  Markdown / SRT / VTT / JSON output, “transcript + subtitles”, optional
  delete-source-after-success.
- **Recording:** AAC quality presets (spare / standard / high) with a safe
  fallback.
- **OCR:** Xiaomi-OCR-0 (LiteRT-LM), Baidu PP-OCRv5 Latin, Cyrillic and Chinese (ONNX Runtime) - pick the size that fits the phone.
- **Caption / chat:** SmolVLM2 through the bundled llama.cpp VLM runtime when the
  model is installed.
- **Realtime and live capture:** OpenAI transcription WebSocket, microphone and
  device-audio capture with separate transcript files.
- **Models:** lazy, resumable, SHA-256-checked where pinned, `.READY` manifests,
  installed-only pickers, catalogue browser, obsolete-download cleanup.
- **Tasks:** scheduled SAF-folder transcription through WorkManager.
- **3D / CAD (PC):** a Tools card sends a prompt to the PC server's
  `/v1/3d/generate` and shows the returned GLB/STL/STEP/OBJ artifact.
- **Device roles:** Server / Client / Slave / Acceptor in Settings, plus a
  PC server URL and optional bearer token.
- **Modes:** Local / Remote (PC server) / Auto. `/v1/live/*` and `/v1/realtime`
  always stay local.
- **Debug console:** app-wide, scrollable, bounded, persisted, mirrored to
  Logcat, with bearer-token/API-key redaction.

## Requirements

- Android 10 (API 29) or newer, `arm64-v8a`.
- JDK 17 and Android SDK 34 for building.
- NDK r27 + CMake 3.22.1 only if you want the native whisper.cpp /
  Real-ESRGAN engines; without them the app builds and reports an honest 503
  for those engines.

## Installation

### Prebuilt APK (recommended)

Download the latest signed APK from
[GitHub Releases](https://github.com/DracieVajko/lenswright-android/releases):

```text
Lenswright-0.9.2-android.apk
```

```powershell
adb install -r Lenswright-0.9.2-android.apk
```

Or copy the APK to the phone and open it (allow "install unknown apps" for the
file manager). The APK is signed with the Lenswright release key; updating over
an older build with a different signature requires uninstalling first (that
clears app data).

Model weights are **not** bundled: the app downloads them on first use.

### From source

## Build

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Lint:

```powershell
.\gradlew.bat :app:lintDebug --no-daemon
```

Native sources, when missing:

```powershell
powershell -ExecutionPolicy Bypass -File tools/fetch_third_party.ps1
powershell -ExecutionPolicy Bypass -File tools/fetch_ncnn.ps1
powershell -ExecutionPolicy Bypass -File tools/fetch_sherpa_onnx.ps1
```

## First run

1. Open **Server** and press **START**.
2. Open **Models** and install what you need.
3. Use **Transcribe**, **Generate**, **Upscale**, **Caption** or **Edit & Inpaint**.

Weights are downloaded into app storage and never placed in the APK.

## API

Base: `http://<phone>:8101`.

```text
GET  /health , /healthz
GET  /v1/models , /v1/models/catalog
POST /v1/models/install | uninstall | cancel | add | delete
GET  /v1/models/progress/{id}
POST /v1/images/generations | edits | inpaint | outpaint | upscale | caption | ocr | colorize | harmonize | restore
POST /v1/audio/transcriptions | translations | speech
POST /v1/chat/completions
POST /v1/batch
GET  /v1/ffmpeg/presets , POST /v1/ffmpeg/{op}
WS   /v1/realtime
```

The app binds `0.0.0.0:8101` for LAN clients. Authentication is off by default;
set a token in Settings to require `Authorization: Bearer <token>` on `/v1/*`
(`/health` stays open). Use a trusted LAN or tailnet and never expose the port to
the internet.

## Model catalogue

Install assets live in `ModelCatalog.kt`. Curated metadata lives in
`android/app/src/main/assets/catalogue/`:

- `android_catalogue.json` – 19 supplied records, kept byte-identical;
- `additions.json` – overlay (Liquid Fusion VL 2B);
- `aliases.json` – local asset → catalogue links.

Catalogue records are metadata only (`catalogue_only=true`,
`installable=false`). A download is not a support claim: Liquid Fusion VL 2B is
installable but `runtime_pending` until llama.cpp LFM3-VL support is bundled.

## Documentation

| Document | Purpose |
|---|---|
| [`android/README.md`](android/README.md) | Android build, models, UI and API |
| [`android/docs/ANDROID.md`](android/docs/ANDROID.md) | app structure, API and limits |
| [`android/docs/ENGINES.md`](android/docs/ENGINES.md) | every inference engine and its status |
| [`android/docs/MODELS.md`](android/docs/MODELS.md) | every installable model and whether it works |
| [`android/contract-compat.md`](android/contract-compat.md) | API compatibility checklist |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | architecture (PC sections moved to the PC repo) |
| [`docs/ANDROID-DOWNLOAD-CATALOGUE.md`](docs/ANDROID-DOWNLOAD-CATALOGUE.md) | download URL verification |
| [`docs/RUNTIME-CATALOGUE-CHECKLIST.md`](docs/RUNTIME-CATALOGUE-CHECKLIST.md) | runtime/catalogue status |
| [`docs/ONDEVICE-PLAN.md`](docs/ONDEVICE-PLAN.md) | on-device roadmap |
| [`docs/REPOSITORY-AUDIT.md`](docs/REPOSITORY-AUDIT.md) | quality/security audit |

## Tests

```powershell
# Android JVM tests + debug build
cd android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon

# Espresso smoke test (needs a connected phone or emulator)
.\gradlew.bat :app:assembleDebugAndroidTest
.\gradlew.bat :app:connectedDebugAndroidTest

# Signed release APK (release key from keystore.properties)
.\gradlew.bat :app:assembleRelease
```

On-device suites under `android/tests/` need an attached phone and installed
models. No device claim is made without an actual run.

## Contributing

- English only for code, comments, commit messages, UI strings and logs; Android
  translations stay in `res/values-sk`, `values-cs`, `values-de`.
- Never bundle weights in the APK or repository.
- A feature that cannot run on the phone must stay honest (`503` + reason) and
  be marked experimental.
- Update the relevant doc under `docs/` or `android/docs/` after meaningful changes.

## Licence

MIT. Model weights and third-party runtimes keep their own licences.

## Showcase

![Lenswright Android showcase](docs/showcase/showcase-android.gif)

The phone frames are the OpenDesign preview of the Android UI; a live device
screenshot was not possible while the connected phone was `unauthorized`.
Every surface is documented in [docs/UI.md](docs/UI.md).
