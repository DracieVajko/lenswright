# Android improvement checklist

Working record for the 2026-12-07 improvement session. Items are done in order;
each one is only checked after its tests/build ran. Details go to the linked
documents as they are written.

Legend: `[ ]` planned · `[~]` in progress · `[x]` done and verified ·
`[!]` blocked (needs device or external decision)

## 1. Background / server reliability

- [x] Server lifecycle modes (manual / always / scheduled / sticky) with tests
      (`ServerMode.kt`, `ServerModeTest.kt`)
- [x] Watchdog that restarts a crashed server loop
- [x] Notification actions: Stop / Restart / Open
- [x] Optional Wi-Fi lock while the server runs (`wifi_lock` setting)
- [ ] Scheduled windows / thermal-aware policy
- [ ] Document Android background limits honestly (`android/docs/ANDROID.md`)

## 2. Model management

- [x] Durable console history (`FileConsoleStore`, `ConsolePersistenceTest`)
- [x] Durable job store (`JobStore`, `JobStoreTest`: survives restart, marks running jobs interrupted, bounded)
- [~] Import local models: verified `POST /v1/models/import` (file upload -> manifest -> picker); scanning LM Studio/Ollama/HF stores pending
- [ ] Model variants + LoRA metadata
- [ ] Obsolete-download cleanup (exists; verify)

## 3. Engines / performance

- [x] Resource budget before loading a model (`ResourceBudget`, used by the memory gate)
- [ ] Thermal throttling state surfaced in UI
- [ ] Provider diagnostics (why NNAPI/QNN was not used)
- [~] stable-diffusion.cpp image backend: arm64 `sd-cli` built (49.1 MB stripped) and packaged as `libsd.so`; on-device generation pending
- [x] Optional FFmpeg binary: pinned fetch script; verified on device (ffmpeg 9.1, WAV → MP3)
- [ ] More MediaCodec operations
- [!] Real per-SoC benchmarks (needs device)

## 4. UI

- [x] Sidebar navigation (`NavigationView` drawer)
- [x] Model-first names + muted `quant · size` metadata (`ModelPresentationTest`)
- [ ] Console larger/standalone; Outputs below the active tool
- [x] Accessibility pass (content descriptions added; 48 dp header targets; 0 lint ContentDescription warnings)
- [ ] Sidebar selected state + running badges
- [ ] First-run empty states / wizard
- [x] Localization: 10 locales (en, sk, cs, de + draft pl, hu, uk, es, fr, it), prompt arrays non-translatable; see `docs/LOCALIZATION.md`

## 5. API / integrations

- [x] Configurable endpoint profiles (name, URL, auth ref, timeout, headers validation; Add/Delete UI)
- [x] Rate limiting (600/min, burst 120) + 512 MB declared request cap
- [x] CORS settings (explicit origin allowlist, `*` opt-in, preflight before auth)
- [~] Chat SSE compatibility (single final chunk); true token streaming blocked by engines
- [~] MCP server registry + validation API verified; MCP client/tool execution not bundled
- [ ] Settings/model export-import

## 6. Voice

- [~] Voice copy + emotion presets: profile/emotion model, `/v1/audio/voices`, consent checks and honest 503 verified on device; cloning runtime still missing
- [ ] Local TTS option beside system TTS
- [ ] Share-intent dictation

## 7. Quality

- [x] Golden image test (`android/tests/test_golden_images.py`, `testdata/golden/lcm-sd15.json`, verified PASS on device)
- [x] Compatibility database (`CompatibilityStore`, `GET /v1/compatibility`, local only)
- [x] Benchmark lab report (`docs/BENCHMARK-LAB.md`, measured LCM + ASR runs on the V2415)

## Evidence log

| Date | Command / check | Result |
|---|---|---|
| 2026-12-07 | `:app:testDebugUnitTest :app:assembleDebug` | BUILD SUCCESSFUL |
| 2026-12-07 | `:app:lintDebug` | BUILD SUCCESSFUL, 0 errors, 322 warnings |
| 2026-12-07 | `ServerModeTest`, `JobStoreTest`, `ModelPresentationTest` | PASS |
| 2026-12-08 | `android/tests/verify_device.py` on vivo V2415 | 15/15 PASS: install, health, 12-item sidebar, ffmpeg -version, WAV→MP3, voices/clone/speech, MCP registry, jobs, compatibility, transcription |
| 2026-12-08 | VLM caption on vivo V2415 | PASS: SmolVLM2 500M, engine `smolvlm-llama`, 5.6 s |
| 2026-12-08 | QDQ-converted Dreamshaper | PASS: inpaint, outpaint and img2img 200 on device |
| 2026-12-08 | Orphan whisper fallback | PASS: transcription with the removed q5_0 asset |
| 2026-12-08 | Image/upscale/colorize/OCR/harmonize on vivo V2415 | PASS |
