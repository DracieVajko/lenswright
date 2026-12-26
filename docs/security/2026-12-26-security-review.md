# Security review, version 0.9.3 (2026-12-26)

Scope: the Android app, its embedded server, updates, downloads, build and
release workflows. Method: code review, unit tests and scanners. Not covered:
the native engines' own code and a run on a real phone.

## Fixed in this version

| Severity | Finding | Now |
|---|---|---|
| High | The phone's access code was sent to the configured PC | Separate codes, each bound to its own server (`AppConfigTest`) |
| High | The release workflow could fall back to a debug key and publish a debug APK | A missing key stops it; certificate, version and libraries are checked (`scripts/check_release_apk.py`) |
| Medium | Web pages could reach the server by DNS rebinding | `Host` check on every request (`RequestGuardTest`) |
| Medium | Uploads sent without a declared size had no limit | Counted while reading |
| Medium | Settings with access codes could move to another device by transfer | Backup and transfer excluded (`data_extraction_rules.xml`) |
| Medium | "Clean up" deleted all files and models without asking | Two separate actions with confirmation |
| Medium | `commons-lang3` 3.16.0, CVE-2025-48924 | 3.18.0 |
| Low | Native sources in CI were fetched without a checksum | Commit and SHA-256 pinned |

New: the in-app updater accepts only HTTPS files of this repository's releases and
checks SHA-256, package name, version and signing certificate (`AppUpdateTest`).

## Accepted

- Any app in the phone can call the server while no access code is set.
- HTTP without encryption on the local network; the user is warned in the docs.
- Access codes in private preferences without extra encryption.
- The updater trusts GitHub for the checksum; the certificate check does not
  depend on GitHub.
- Lint reports an empty trust manager inside the BouncyCastle library. The app
  does not use that class.
- `System.load` opens engines from the app's private folder after a SHA-256 check.

## Scanners

| Tool | Result |
|---|---|
| gitleaks, whole history | 1 match, a file hash in `shared/.shared-manifest.json`, not a secret |
| semgrep (kotlin, security-audit, secrets, github-actions) | 0 findings |
| osv-scanner and trivy, 164 release dependencies | 1 medium, fixed above |
| Android lint | 0 errors |

The local `android/keystore.properties` is ignored by git and was never committed.
