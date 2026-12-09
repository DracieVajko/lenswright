# Lenswright Rust core (experiment)

This workspace is the start of the Rust engine core, not a replacement for the
working Kotlin/Python paths yet.

- `lw-moe` — lossless disk-streamed MoE expert cache: per-layer slot bank, LRU,
  demand loads and lookahead prefetch. It implements the same policy as
  OpenBMB's LES: predictions only prefetch; computation always uses the real
  router output.

## Verify

Linux/WSL:

```bash
cargo test
```

Android cross-check (does not link, so it works without MSVC):

```bash
cargo check --target aarch64-linux-android
```

The Android build needs the NDK linker only when producing a `cdylib`; the
probe in `docs/ENGINE-RESEARCH.md` shows that path works.
