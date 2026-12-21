# Project instructions (Lenswright)

Language: **English only.** All responses, code comments, documentation, commit
messages, UI strings, log messages and error messages must be in English. No
Slovak (or any other language) in the codebase or user-facing output.

Exception: Android UI translations live in `res/values-sk`, `values-cs`,
`values-de` (the base `values/strings.xml` stays English).


## Feature parity rule (mandatory)

PC and Android are two clients of the same Lenswright contract; they must ship
the same features, endpoints, request/response shapes and model/settings
semantics in the **same change**. Whenever a feature is implemented or changed
on one platform, implement the matching change on the other immediately,
without waiting for the user to ask again. If a platform cannot run part of it
locally (for example a PC-only model or desktop-only WebUI/file-manager action),
still expose the same route with an honest `503`/`400` reason and document the
platform limitation in `docs/` and `README.md`. Keep the shared contract docs
and tests in sync on both sides.

## Repository hygiene (enforced by .githooks/pre-commit)

This repository is **Android only** (the PC edition lives in
`DracieVajko/lenswright-pc`). Never commit:

- model weights (`*.gguf`, `*.onnx`, `*.litertlm`, `*.safetensors`, `*.tflite`,
  `*.pt`, `*.ckpt`, `models/`) - the user downloads them in the app;
- downloaded executables/installers (`*.exe`, `*.msi`, `*.dmg`, `*.AppImage`)
  or built APKs (`dist/` is ignored - APKs go to GitHub Releases);
- outputs (`outputs/`), logs, crash dumps (`hs_err_pid*`, `*.hprof`) or temp
  files.

The `models/`-style folders stay on disk for local work but are gitignored.

Before every commit:

1. Run `scripts/release.sh` when the change affects the shipped app, so
   `dist/Lenswright-<ver>-android.apk` is rebuilt (upload with
   `scripts/release.sh --upload` when publishing).
2. Keep `README.md` current: description, Installation section and the
   version in `VERSION` must match.
3. Run the tests: `cd android && ./gradlew :app:testDebugUnitTest`.

Enable the hook once per clone: `git config core.hooksPath .githooks`.

## Architecture (locked)

Lenswright is the **Android app** in `android/`: a fully native, local-first AI
app and on-device server. It has no WebUI. By default every feature runs on the
phone, locally and offline: generate, edits, inpaint, harmonize, outpaint,
upscale, caption, chat, transcribe, translate, OCR, colorize and media tools.
Optional Local / Remote / Auto modes can forward heavy non-live requests to a
PC server via LAN or Tailscale. Offline (Local) mode works without any network.

The PC edition was split out on 2026-12-07 and is maintained separately at
[DracieVajko/lenswright-pc](https://github.com/DracieVajko/lenswright-pc). Do
not add PC-only product code to this repository.

### Repository layout

| Path | Contents |
|---|---|
| `android/` | Android product: Gradle app, native engines, tests, tools, docs |
| `docs/` | shared project docs (architecture, on-device plan, runtime notes) |
| `skills/` | local skill sources and third-party links |

If a feature cannot run on Android yet, mark it **experimental**, keep the
endpoint honest (503 with a clear reason), and document the plan in
`docs/ONDEVICE-PLAN.md`. Never fake success.

## Endpoints (contract)

`GET /health`, `GET /v1/models`, `GET|POST /v1/models/*`,
`POST /v1/images/generations|edits|inpaint|harmonize|outpaint|upscale|caption|colorize|ocr`,
`POST /v1/chat/completions`, `POST /v1/audio/transcriptions|translations|speech`,
`GET /v1/ffmpeg/presets`, `POST /v1/ffmpeg/{op}`, `GET /v1/settings`,
`WS /v1/realtime`, `/v1/live/*`, `/v1/outputs`, `/v1/batch`.

## Conventions

- Models are downloaded lazily via `ModelDownloader` (resume, staging,
  `.READY` manifest, SHA-256 where pinned). Never bundle weights in the APK.
- Catalog entries must have verified (HTTP 200) URLs.
- Android keeps the LCM engine resident and releases it after 10 minutes
  without image work (one ORT run at a time).
- All UI text in English in the base resources; translations stay in the
  `values-*` folders.
- The LCM UNet must be **QDQ** format (ORT Android has no `ConvInteger`).
- Every inference engine's status is documented in `android/docs/ENGINES.md`.

## Instructions

- **Architecture:** `docs/ARCHITECTURE.md`
- **Android details:** `android/docs/ANDROID.md`
- **Engines:** `android/docs/ENGINES.md`
- **On-device plan:** `docs/ONDEVICE-PLAN.md`
- **Runtime/catalogue status:** `docs/RUNTIME-CATALOGUE-CHECKLIST.md`
- **UI audit:** `docs/lenswright-ui-audit.md`

## Build

```
cd android
.\gradlew.bat :app:assembleDebug
```

## Test

```
cd android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:lintDebug
```

## Shared protocol and parity (mandatory)

`shared/` is the single source of truth for the API/IPC contract and the
platform-difference allowlist. When a route or its semantics changes:

1. Edit the shared files in the dev workspace, not the per-repo copies.
2. Run `python shared/tools/parity_check.py --write` (green = no undeclared drift).
3. Run `python shared/tools/sync_shared.py` and commit the updated `shared/`
   copy in BOTH repositories.
4. A route that cannot exist on one platform must be declared in
   `shared/parity/allowlist.json` with `"action": "503"` and a real reason; the
   other platform answers an honest 503 instead of a bare 404.

Never hand-edit `pc/shared` or `android/shared`; `sync_shared.py --check`
detects drift.
