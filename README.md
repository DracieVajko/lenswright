# Lenswright

On-device AI server for image generation, transcription, OCR and upscaling — with a PC WebUI and a fully native Android app. Both run locally and offline, expose the same OpenAI-compatible API on port 8101, and never bundle model weights.

[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)
[![Version: 0.8.0](https://img.shields.io/badge/version-0.8.0-blue.svg)](CHANGELOG.md)
[![Sponsor on GitHub](https://img.shields.io/badge/Sponsor-GitHub-ea4aaa?logo=github)](https://github.com/sponsors/DracieVajko)
[![PC CI](https://img.shields.io/github/actions/workflow/status/DracieVajko/lenswright/ci.yml?label=PC%20CI)](.github/workflows/ci.yml)

## What Lenswright is

Lenswright is **two independent products in one repository**, sharing a single API contract. You only need the folder for the product you want to run — they do not depend on each other.

| Product | Folder | Runtime | UI | Dependencies |
|---|---|---|---|---|
| **PC server + WebUI** | `pc/` | Python 3 + FastAPI + Uvicorn | Single-file WebUI (`/webui`) | torch/diffusers (optional), onnxruntime, faster-whisper, ffmpeg |
| **Android app** | `android/` | Kotlin + Ktor + ONNX Runtime + whisper.cpp | Native tabs (no WebUI) | none at runtime; models downloaded lazily |

Both expose an **OpenAI-compatible HTTP API on port 8101**, so external clients (OpenAI SDK, custom scripts, other AI tools) can attach over LAN:

```python
import os
from openai import OpenAI
client = OpenAI(
    base_url="http://<host>:8101/v1",
    api_key=os.environ.get("LENSWRIGHT_API_TOKEN", ""),
)
client.images.generate(model="lcm-dreamshaper-int8-onnx", prompt="a red cube", size="512x512")
```

```bash
curl -F "file=@audio.wav" -F "language=en" http://<host>:8101/v1/audio/transcriptions
```

## Problem being solved

Running local AI should not require cloud accounts, subscriptions, or sending private data to third parties. Lenswright lets you run image generation, transcription, OCR and upscaling entirely on your own hardware — PC or phone — with models downloaded on demand and removed when idle. Features that cannot run on the current machine answer `503` with an honest reason instead of faking output.

## Main features

### PC server (`pc/`)

- **Image:** text-to-image, image-to-image (edits), inpaint with mask, harmonize, outpaint (edge-replicated padding), colorize (DDColor/DeOldify), upscale (Real-ESRGAN, SwinIR, Z-Image Turbo refine), face restore
- **Vision:** caption and chat via Qwen3-VL-2B; OCR and image description via Xiaomi-OCR-0, Granite-Docling, Qwen3-VL-2B, OvisOCR2, GLM-OCR, PaddleOCR-VL, LightOnOCR 2, FireRed-OCR and Qianfan-OCR
- **Audio:** transcription/translation via faster-whisper (tiny…large/turbo) and optional Cohere Transcribe, Granite Speech, Parakeet, NB-Whisper and ivrit.ai Hebrew; transcript, Markdown, SRT/VTT, JSON or “transcript + subtitles” output; optional LLM post-processing
- **Transcription workflow:** single-file jobs, browser upload batches, server-side scheduled folder tasks from a configurable path, per-job progress, cancel, output store, and guarded “delete source after success”
- **Realtime and live:** OpenAI transcription WebSocket at `/v1/realtime`; `/v1/live/*` sessions with separate microphone/device transcript files
- **Batch/video:** `/v1/batch` for multiple images or jobs; `/v1/videos/upscale` extracts frames, upscales, and remuxes audio
- **Media:** FFmpeg presets (convert video/audio/image, extract audio, trim, compress, run, info)
- **Models and runtimes:** lazy download from Hugging Face/direct URLs, resume, cancellation, verified `.READY` manifests, optional runtime package records, catalogue browser, and compatibility metadata
- **Operations:** device profile, runtime inventory, doctor, benchmark records, diagnostics preview, Creative Studio recommendations
- **WebUI:** single-file HTML/CSS/JS at `/webui`, dark/light theme, model catalog, outputs gallery, job queue, folder-batch panel and a scrollable action console
- **Service:** auto-start at boot/login via systemd (Linux), launchd (macOS), NSSM (Windows)

### Android app (`android/`)

- Fully native, **no WebUI, no PC dependency** — offline by default, models downloaded once
- **Image:** text-to-image, edits, inpaint, harmonize, outpaint and colorize via ONNX Runtime LCM; Real-ESRGAN NCNN/ONNX upscaling
- **Audio:** transcription and translation via whisper.cpp JNI (30 s chunks, auto-split); full turbo as the default asset, with large-v3, q5_0, medium, small, base and tiny optional
- **Transcription UI:** transcript/SRT/VTT output, “transcript + subtitles”, recording-quality presets, optional delete-source-after-success, per-job progress and an app-wide scrollable debug console
- **OCR:** Xiaomi-OCR-0 via LiteRT-LM; PC-only OCR models return an honest 503 with the model list
- **Caption/chat:** SmolVLM2 routes (`/v1/images/caption`, `/v1/chat/completions`) when the bundled llama.cpp VLM runtime and model are available, otherwise 503 with a reason
- **Realtime:** OpenAI transcription WebSocket at `/v1/realtime` (whisper.cpp on commit)
- **Models:** installed-only dropdowns, resumable downloads, SHA-256 verification, `.READY` manifests, catalogue browser and obsolete-download cleanup; weights are never in the APK
- **Catalogue:** curated Android records plus verified install assets; Liquid Fusion VL 2B is downloadable but marked `runtime_pending`
- **Server:** foreground Ktor service, keeps running when backgrounded
- **Modes:** Local / Remote (PC server) / Auto (try local, then PC). Non-live requests may be forwarded to a configured PC server; `/v1/live/*` and `/v1/realtime` intentionally bypass forwarding.
- **Folder tasks:** scheduled SAF-folder transcription with optional source deletion after saved output

### Shared principles

- **Local and offline:** after model download, no network is needed
- **Single resident model:** at most one heavy engine loaded at a time (VRAM/RAM budget)
- **Honest errors:** unavailable features return `503 will-not-load` with a reason, never faked
- **Lazy models:** weights are never bundled; downloaded on demand
- **LAN-only, optional bearer token:** set `LENSWRIGHT_API_TOKEN` to require `Authorization: Bearer <token>` on `/v1/*`; without it the server is unauthenticated, so do not expose ports to the internet; use Tailscale or your LAN firewall

## Models and catalogue

Lenswright separates three things:

1. **Installable model assets** — `pc/download_models.py`, `pc/unified/model_catalog.py` and Android `ModelCatalog.kt`.
2. **Curated catalogue metadata** — `data/catalogue/` (30 PC + 19 Android snapshot records, plus a separate additions overlay).
3. **Verified evidence** — SHA-256 pins and file sizes. A catalogue record is not an install claim.

Current snapshot:

- **PC catalogue:** 32 records (30 supplied + Liquid Fusion and the Qwen-Audio-3.1 cloud note).
- **Android catalogue:** 20 records (19 supplied + Liquid Fusion).
- **PC installable catalog:** 41 entries.
- **Android static installable assets:** 18 entries.

Full model tables:

- **OCR / document / image understanding:** [`pc/docs/OCR-MODELS.md`](pc/docs/OCR-MODELS.md)
- **Speech recognition:** [`pc/docs/ASR-MODELS.md`](pc/docs/ASR-MODELS.md)
- **Android downloads and URL verification:** [`docs/ANDROID-DOWNLOAD-CATALOGUE.md`](docs/ANDROID-DOWNLOAD-CATALOGUE.md)
- **Runtime/catalogue migration status:** [`docs/RUNTIME-CATALOGUE-CHECKLIST.md`](docs/RUNTIME-CATALOGUE-CHECKLIST.md)

PC OCR includes Xiaomi-OCR-0, Granite-Docling-258M, Qwen3-VL-2B,
OvisOCR2, GLM-OCR, PaddleOCR-VL, LightOnOCR 2, FireRed-OCR and Qianfan-OCR.
PC ASR includes Whisper, Cohere, Granite Speech, Parakeet, NB-Whisper and
ivrit.ai Hebrew. Android OCR is Xiaomi-OCR-0 (LiteRT-LM); Android VLM is
SmolVLM2.

**Liquid Fusion VL 2B** (`adriandj3/Liquid-Fusion-VL-2B`) is listed on both
platforms with pinned `Q4_K_M` and `mmproj` files. It is downloadable, but
**runtime execution is not validated**: llama.cpp LFM3-VL support is still in
upstream review. Its model-card benchmarks are self-reported.

**Qwen-Audio-3.1** is recorded as a **cloud/API-only** product. No official open
weights exist; the local open ASR line is Qwen3-ASR 0.6B/1.7B.

Every installable model is listed in `GET /v1/models/catalog` with `description`,
`license`, size and install state. Curated records are exposed under
`GET /v1/catalogue/models` and are always `catalogue_only=true`,
`installable=false`.

**Whisper ID aliases:** the PC uses faster-whisper IDs (`turbo`, `large`,
`medium`, …); Android uses asset IDs (`whisper-large-v3-turbo`,
`whisper-large-v3`, …). Both directions are mapped at the request boundary, so
the same model name works in Local and Remote modes and the response keeps
`requested_model` separate from the resolved `model`.

## API endpoints

OpenAI-compatible, same shape on PC and Android:

| Method | Path | Purpose |
|---|---|---|
| GET | `/health`, `/healthz` | liveness, loaded model, RAM/engine state |
| GET | `/v1/models`, `/v1/models/catalog` | installable model list and catalogue install state |
| POST | `/v1/models/install`, `/uninstall`, `/cancel` | model lifecycle |
| GET | `/v1/models/progress/{id}`, `/status/{id}` | download/install state |
| GET | `/v1/catalogue/models`, `/categories` | curated metadata, filters and aliases |
| GET | `/v1/runtimes`, `/v1/runtime-packages` | runtime inventory and optional packages |
| GET | `/v1/device/profile`, `/v1/doctor` | device profile and read-only diagnostics |
| GET | `/v1/benchmarks`, `/v1/studios` | benchmark records and Creative Studio bundles |
| POST | `/v1/images/generations`, `/edits`, `/inpaint`, `/outpaint`, `/upscale`, `/caption`, `/ocr`, `/colorize`, `/restore`, `/face-restore` | image and vision operations |
| POST | `/v1/audio/transcriptions`, `/translations`, `/speech`, `/transcribe-batch` | ASR, TTS and batch transcription |
| POST | `/v1/chat/completions` | VLM chat |
| POST | `/v1/models/warm` | preload a heavy OCR/VLM model (`202` + poll) |
| GET | `/v1/models/warm`, `/v1/models/warm/{id}` | warm-up state |
| POST | `/v1/batch`, `/v1/videos/upscale` | generic batch jobs and PC video upscale |
| GET | `/v1/jobs/{id}`, `/v1/outputs` | job progress, stored outputs |
| POST/GET | `/v1/live/sessions/*` | live transcript sessions and files |
| WS | `/v1/realtime` | OpenAI transcription session |
| GET | `/v1/tasks`, `/v1/settings`, `/v1/ffmpeg/presets` | scheduled tasks, runtime settings, media presets |
| POST | `/v1/documents/extract`, `/v1/text/process` | document extraction and LLM text processing |
| GET/PUT | `/v1/settings/secrets` | masked HF/LLM secret settings |
| GET/POST | `/v1/update/check`, `/v1/update/apply` | update check/apply |
| GET | `/webui` | PC WebUI |

Android exposes the same core paths; features that cannot run on the phone
return `503` with a reason (PC-only OCR models, video upscale, most optional ASR
engines) instead of faking output. The full PC route inventory is in
`pc/docs/UNIFIED-CONTRACT.md` and `GET /openapi.json`.

Heavy models (OCR, VLM, ASR, Z-Image/restoration) load lazily, and a cold load
can take minutes. Call `POST /v1/models/warm` first and poll
`GET /v1/models/warm/{id}` instead of blocking on the first real request. Before
loading, the server checks free RAM (`/health` → `ram_free_gb`): a checkpoint
needs roughly 1.5–2x its size in RAM, and a load that cannot fit is refused with
the numbers (`503`, or `fallback` for the upscale refine) rather than being
attempted — an oversized load can fault inside `torch_cpu.dll` and kill the
server. Loaded OCR/VLM weights and Whisper models are dropped again after
`UNIFIED_IDLE_UNLOAD_SECONDS` (default 900 s); `/health` reports what is
resident and idle in `ocr_loaded`, `ocr_idle_seconds`, `audio_idle_seconds`.

## Supported platforms

| Platform | PC server | Android app |
|---|---|---|
| Windows | ✅ (Python 3.12, NSSM service) | ✅ (APK, arm64-v8a, Android 10+) |
| Linux | ✅ (systemd user unit) | ❌ |
| macOS | ✅ (launchd agent) | ❌ |
| GPU | CUDA / DirectML via ONNX Runtime; torch CUDA if installed | NNAPI (GPU/NPU) via ONNX Runtime |
| CPU | ✅ (ONNX CPU, fp32/int8) | ✅ (XNNPACK CPU) |

## Quick start

### PC

```powershell
# Windows, Python 3.12
cd pc
python -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt

# Optional: inspect and download models; the server starts without weights
python download_models.py --list
python download_models.py --preset odysseus-default

python -m uvicorn unified_server:app --host 127.0.0.1 --port 8101
```

Open `http://127.0.0.1:8101/webui`.

**Easiest on Windows:** double-click `Start-Lenswright.bat` (repository root). It finds a Python with dependencies, starts the server and opens the WebUI; if port 8101 is occupied it falls back to 8102. Stop with `Stop-Lenswright.bat`.

Linux/macOS:

```bash
cd pc
./scripts/start-lenswright.sh          # venv at pc/.venv or repo root .venv
./scripts/stop-lenswright.sh
```

Step-by-step PC setup, GPU notes and service installation:
[`pc/docs/INSTALL.md`](pc/docs/INSTALL.md).

### Android

Install the APK from GitHub Releases (push a tag → CI builds and attaches `lenswright-vX.Y.Z-release.apk`), or build locally:

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Requirements: JDK 17 and Android SDK 34. Native whisper.cpp/Real-ESRGAN builds
need NDK r27 and CMake 3.22.1; without them the app still builds, but the native
engine reports an honest 503.

Open the app, go to **Server**, press **START**, then install models from the
Models tab. Downloads resume and are hash-checked where a SHA-256 is pinned.
The app is fully offline afterwards. Details:
[`android/README.md`](android/README.md) and
[`android/docs/ANDROID.md`](android/docs/ANDROID.md).

## GPU (optional, PC)

```powershell
pip install onnxruntime-gpu nvidia-cudnn-cu13       # NVIDIA CUDA
pip install torch --index-url https://download.pytorch.org/whl/cu130
pip install transformers                              # Qwen3-VL caption/chat

# AMD: separate environment with a non-QDQ model
pip install onnxruntime-directml
```

Relevant env vars:
- `LENSWRIGHT_ONNX_PROVIDER=auto|cuda|dml|cpu` (default `auto`)
- `LENSWRIGHT_UPSCALE_ENGINE=auto|torch|onnx|pillow`
- `WHISPER_DEVICE=cuda` (default `cpu`; CUDA 12 DLLs required)
- `LENSWRIGHT_LLM_MODEL=gemma4:12b` (external LLM provider for post-processing)
- `LENSWRIGHT_LLM_MAX_CONCURRENT=1` (local model slot gate)

## Configuration

### PC
- `pc/models.json` — local model configuration (copy from `pc/models.json.example`)
- `pc/models/` — downloaded weights (never committed)
- Env vars are read at runtime; see `pc/docs/UNIFIED-OPS.md` for the full list

### Android
- Settings in the app: theme (System/Light/Dark), language (en/sk/cs/de), acceleration (Auto/CPU/GPU)
- Models are managed in the in-app model catalog; downloads use HTTP Range resume with `.READY` manifests

## Usage examples

Generate an image:

```bash
curl -X POST http://127.0.0.1:8101/v1/images/generations \
  -H "Content-Type: application/json" \
  -d '{"prompt":"a cozy mountain cabin at sunset","n":1,"size":"512x512","quality":"low","request_id":"t1"}'
```

Transcribe audio:

```bash
curl -X POST http://127.0.0.1:8101/v1/audio/transcriptions \
  -F "file=@recording.wav" -F "language=en"
```

List models:

```bash
curl http://127.0.0.1:8101/v1/models
```

## Development setup

```bash
# PC suite (last verified: 393 passed, 3 skipped)
python -m pytest pc/tests -q

# Android unit tests, lint and debug APK
cd android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon
.\gradlew.bat :app:lintDebug --no-daemon
```

The Android unit suite covers catalogue parsing, compatibility, model-picker
fallback, console redaction, output contracts and model assets. Device/runtime
validation is separate: no on-device claim is made without an attached phone and
an actual model load.

Documentation map:

| Document | Purpose |
|---|---|
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | end-to-end PC/Android architecture |
| [`pc/docs/INSTALL.md`](pc/docs/INSTALL.md) | PC installation and service setup |
| [`pc/docs/UNIFIED-CONTRACT.md`](pc/docs/UNIFIED-CONTRACT.md) | API contract |
| [`android/README.md`](android/README.md) | Android build and runtime |
| [`android/docs/ANDROID.md`](android/docs/ANDROID.md) | Android engines, models and limits |
| [`docs/RUNTIME-CATALOGUE-CHECKLIST.md`](docs/RUNTIME-CATALOGUE-CHECKLIST.md) | runtime/catalogue status |
| [`docs/REPOSITORY-AUDIT.md`](docs/REPOSITORY-AUDIT.md) | quality/security audit |
| [`docs/CHECKLIST.md`](docs/CHECKLIST.md) | project task history |

## Roadmap

- Android: OCR/VLM polish, batch queue, richer library filters
- PC: QNN / Hexagon NPU EP for the LCM UNet on Android, text-embedding LRU cache
- Voice Studio: consent-gated reference-voice cloning, emotion presets and
  default/random voices; cloning runtime is planned and not yet installed
  (`docs/superpowers/plans/2026-12-05-lenswright-voice-copy-tts.md`)
- Research-only: MobileDiffusion / SnapGen (sub-second mobile), Sherpa-ONNX as Whisper backend, Moondream2 as caption alternative

See `docs/ONDEVICE-PLAN.md` and `docs/RESEARCH-IMPROVEMENTS.md` for the full plan.

## Known limitations

- Android VLM (caption/chat): SmolVLM2 is optional; without the GGUF/mmproj it returns `503`
- Android upscale: Real-ESRGAN NCNN/ONNX when weights are installed; otherwise `503`
- Android FFmpeg: MediaCodec/MediaMuxer tools cover convert/trim/compress; advanced filters return `503`
- Android `large-v3` and Liquid Fusion are not validated on a real phone in this repository; expect memory pressure on smaller devices
- Liquid Fusion execution is `runtime_pending` until llama.cpp LFM3-VL support is bundled
- Android folder batches use the existing Tasks/WorkManager flow; there is no separate one-tap folder button on the Transcribe tab
- PC without torch: SDXL / AbsoluteReality / Animagine / Juggernaut cannot run; only LCM ONNX is available
- PC CPU-only onnxruntime: image generation is CPU-bound; install `onnxruntime-gpu` or `onnxruntime-directml` for GPU
- MP3 192/320 on a 16 kHz mono source are capped by libmp3lame (~160 kbps)
- Android lint passes with warnings; ML Kit/LiteRT Kotlin metadata warnings remain dependency-version noise

## Contribution guidelines

- All code, docs, commit messages, UI strings and log messages must be **English only** (see `AGENTS.md`).
- Android UI translations live in `res/values-sk`, `values-cs`, `values-de` (base `values/strings.xml` stays English).
- If a feature cannot run on Android yet, mark it **experimental**, keep the endpoint honest (`503` with a clear reason), and document the plan in `docs/ONDEVICE-PLAN.md`. Never fake success.
- Models are downloaded lazily; never bundle weights in the APK or repo.
- Update `docs/CHECKLIST.md` after every meaningful change.
- Create a branch, do not push directly to `main` without review.

## Security

LAN-only, optional bearer token. The server defaults to binding `127.0.0.1` (localhost only). To allow LAN access, pass `--host 0.0.0.0` (or `-Remote` in the PowerShell launchers, or `LENSWRIGHT_HOST=0.0.0.0`). Set `LENSWRIGHT_API_TOKEN` to require `Authorization: Bearer <token>` on every `/v1/*` route (`/health` stays open for probes). Without a token the API is unauthenticated: **do not expose ports 8101 / 8102 to the internet**. Use Tailscale or your LAN firewall to restrict access. The NSFW safety checker is disabled in the launchers.

## License

MIT — see `LICENSE`. Copyright (c) 2026 DracieVajko.

---

## Support this work

Lenswright is developed and maintained by one person. Sponsoring helps keep the project local-first, offline-capable and free of cloud dependencies.

Your support goes toward:

- **Feature development** — new on-device capabilities (Edits, Inpaint, Caption, FFmpeg tools on Android; QNN NPU, Silero VAD on PC)
- **Platform compatibility** — keeping the PC server and Android app working across Windows, Linux, macOS and arm64-v8a phones
- **Maintenance** — dependency updates, honest-error contract, single-resident model discipline
- **Bug fixes** — triaging issues, fixing crashes and 503 edge cases
- **Testing** — PC unit suite (39 tests), Android live suite (27 checks), CI on every push
- **Documentation** — architecture, operations, contract and on-device plan docs

[![Sponsor on GitHub](https://img.shields.io/badge/Sponsor-GitHub-ea4aaa?logo=github)](https://github.com/sponsors/DracieVajko)

### Sponsorship tiers

| Tier | Suggested | What it supports |
|---|---|---|
| **User** | $5/month | General maintenance and dependency updates |
| **Contributor** | $15/month | Bug fixes and CI reliability (PC + Android test suites) |
| **Sponsor** | $50/month | New feature development (roadmap items above) |
| **Partner** | $150/month | Priority platform compatibility work and direct contact for integration questions |

Tiers are **suggested amounts only** — sponsorship does not grant exclusive features, guaranteed implementation dates, or priority support. All development remains public in this repository.
