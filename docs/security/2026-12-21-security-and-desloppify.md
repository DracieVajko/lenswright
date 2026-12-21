# Android security scan + desloppify (2026-12-21)

Scope: Android product (`android/app/src/main/java`, 82 Kotlin files; Gradle
manifest/dependencies; local ignored files) on branch `feat/runtime-catalogue`.

## Security

| Check | Result |
|---|---|
| Semgrep `p/security-audit` on `android/app/src/main/java` | **0 findings** (82 files tracked by git, 5 rules run, ~100% parsed) |
| Gitleaks `detect --no-git` on repo | 8 findings: 7 are third-party/test fixtures under `third_party/` or `.github` workflows; **1 real local-only file**: `android/keystore.properties` (git-ignored, not committed — contains local signing passwords; do not commit, rotate if it was ever shared) |
| Trivy `fs` vuln/secret/misconfig (excluding `.opencode`, third-party, build dirs) | **0 product findings**; `rust/Cargo.lock` clean |
| Trivy on `.opencode/package-lock.json` | 8 dev-tooling advisories (cross-spawn command injection, effect/toml DoS/prototype pollution). `.opencode/` is git-ignored developer tooling, not shipped in the APK; update/remove local tool env separately |
| OSV-Scanner | Could not parse Gradle `build.gradle.kts`/no lockfile; no package sources found. Not a clean result — recorded as a tooling gap |

Manual notes:
- No secrets printed here. `android/keystore.properties` is ignored by
  `android/.gitignore` (`android/keystore.properties`), so it is a local
  environment secret, not a repository leak; keep it out of commits and rotate
  if ever exposed.
- Android server binds `0.0.0.0:8101` by design (LAN clients), optional bearer
  token in `AppConfig.authToken`. Keep the phone on trusted networks or set the
  token.
- New video analyze endpoint validates uploaded containers with the same
  extension allow-list as transcription, streams uploads to cache instead of
  loading whole videos into RAM, caps upload at 4 GB, rejects PC-only OCR model
  ids with honest 503, and deletes work files after each job.

## Desloppify

Command: `desloppify --lang kotlin scan --path . --skip-slow --rescan`
(from `android/` root).

- Mechanical score: **82.3/100** (strict 20.6 because the old state file was
  missing and 20 subjective dimensions are currently unassessed; run
  `desloppify review --prepare` to score subjective dimensions).
- 81 new mechanical findings across Kotlin: 13 structural/god-class/flat-dir,
  18 unused imports, 11 coupling/cycle/orphaned, 35 test coverage; security
  detector **clean (82 files)**.
- `ktlint` unavailable in the environment, so ktlint-based findings are
  under-reported (recorded by desloppify as tooling gap).
- Queue after scan: subjective review items only; no mechanical auto-fix queue
  in this run.

## Verification

- `./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon`:
  **BUILD SUCCESSFUL** (includes new `VideoAnalysisTest`, 9 tests).
- `./gradlew :app:lintDebug --no-daemon`: **BUILD SUCCESSFUL**
  (HTML report `android/app/build/reports/lint-results-debug.html`).
