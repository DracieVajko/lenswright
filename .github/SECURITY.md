# Security Policy

## Supported versions

Lenswright is developed against the latest `main` branch. Older releases are not actively patched; please upgrade to the latest release.

## Security model

**LAN-only by default; optional bearer-token auth.**

- The Android app binds `0.0.0.0:8101` on your local network.
- By default there is **no auth**. Any device on the same LAN can call any endpoint.
- An optional bearer token can be enabled in the Android app's Settings dialog. When a token is set, all `/v1/*` routes (including the `/v1/realtime` WebSocket) require `Authorization: Bearer <token>`.
- The unauthenticated posture applies only when no token is configured.
- **Do not expose port 8101 to the internet.** Use Tailscale, WireGuard or your LAN firewall to restrict access.
- Models are downloaded lazily and never bundled; no model weights are shipped with the software.
- No telemetry, no phone-home, no cloud calls after model download.

## Reporting a vulnerability

Please email the maintainer (DracieVajko via GitHub) or open a private issue. Include:

- Lenswright version (`VERSION` file / `GET /v1/settings`)
- Android version + device
- Steps to reproduce
- Expected vs. actual behavior

We do not offer bounties, but we will acknowledge and fix valid reports as quickly as possible.

## What is out of scope

- Exposing Lenswright ports directly to the public internet (against the documented security model)
- Modifications you make to the source (custom forks, third-party models)
- Physical access to the device running Lenswright
