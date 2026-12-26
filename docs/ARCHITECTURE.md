# Lenswright for Android — architecture

This document describes the Android product in this repository. The PC edition
was split out on 2026-12-07 and lives at
[DracieVajko/lenswright-pc](https://github.com/DracieVajko/lenswright-pc).

## Overview

Lenswright is a native Android app and an on-device HTTP server. It runs every
feature locally and offline once models are installed, and exposes the same API
whether the app is open or running in the background.

| Layer | Implementation |
|---|---|
| UI | Native Android views, `MainActivity` with one class per screen, bottom bar |
| Server | Ktor on port 8101; loopback only until an access token is set |
| Background | `DiffusionService` foreground service (`dataSync` type, `START_STICKY`) |
| Storage | App-private files for models, outputs and console; SAF for user folders |
| Models | `ModelCatalog.kt` (assets) → `ModelDownloader` → `ModelManager` → engine |

## Process and screens

`MainActivity` hosts 13 screens, one class and one layout each; see [UI.md](UI.md).
The chat with a local model is a separate activity, `LocalLlmActivity`.

The `DiffusionService` owns the Ktor server and live capture, so the API keeps
running when the activity is backgrounded. A boot receiver restarts it after a
reboot only when the user chose that start mode; the default is off.

## Request path

1. A client calls `http://<phone>:8101/v1/...`.
2. Ktor routes in `ApiServer.kt` validate the request.
3. `ModelManager` enforces one heavy engine at a time; a cold load returns
   `503 loading model` with `retry_after`.
4. The engine runs (ONNX Runtime, whisper.cpp JNI, llama.cpp VLM, NCNN/Vulkan,
   LiteRT-LM, MediaCodec, system TTS).
5. Outputs are written through `OutputStore`; the response reports the engine
   and honest errors.

In Local/Remote/Auto modes, non-live requests may be forwarded to a configured
PC server. `/v1/live/*` and `/v1/realtime` always stay on the phone.

## Models

`ModelCatalog.kt` is the install source of truth: exact file lists, sizes and
SHA-256 pins. `ModelDownloader` provides resumable downloads, staging, `.READY`
manifests, cancellation and install state. Weights are never in the APK.

Each asset declares an `engine`. The current inventory is documented in
[`../android/docs/ENGINES.md`](../android/docs/ENGINES.md). Curated catalogue
metadata in `android/app/src/main/assets/catalogue/` is separate from install
assets and is always `catalogue_only=true`.

## Memory and engine lifecycle

- `ModelManager` allows one heavy model at a time.
- `EngineRelease` is the single owner of native release calls.
- The LCM image engine is released after an idle period.
- OCR builds and releases its engine per request because of its CPU peak.
- `onTrimMemory` releases engines under real memory pressure; `UI_HIDDEN` is
  treated as “app hidden”, not memory pressure.
- Image size and device tier are derived from the JVM heap cap; SoC family comes
  from `SocProfile` and only affects provider hints (`QNN` on Qualcomm,
  `NNAPI` elsewhere, `XNNPACK` CPU fallback).

## API surface

The full contract is in [`../android/contract-compat.md`](../android/contract-compat.md),
[`OPENAI-COMPAT.md`](OPENAI-COMPAT.md) and [`ODYSSEUS-CONTRACT.md`](ODYSSEUS-CONTRACT.md).
Core routes: health, models and install state, image generation/editing, audio
transcription/translation/speech, chat, batch, outputs, media tools, live
sessions and the realtime WebSocket.

## Security

- Without an access token the server binds to `127.0.0.1`; with one, to all
  interfaces, and `/v1/*` requires `Authorization: Bearer <token>`.
- `HostGuard` and the CORS policy refuse calls from web pages.
- Cleartext HTTP is intentional for localhost/LAN.
- Never expose port 8101 to the internet.

## Testing

- JVM unit tests: `android/app/src/test` (catalogue, compatibility, audio
  contracts, model picker, console, engines, PC model JSON).
- Build/lint: `:app:testDebugUnitTest :app:assembleDebug`, `:app:lintDebug`.
- On-device suites under `android/tests/` need an attached phone and installed
  models; no device claim is made without an actual run.
