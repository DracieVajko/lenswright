# Lenswright Rust core (experiment)

This workspace is the start of the Rust engine core, not a replacement for the
working Kotlin/Python paths yet.

- `lw-moe` — lossless disk-streamed MoE expert cache: per-layer slot bank, LRU,
  demand loads and lookahead prefetch. It implements the same policy as
  OpenBMB's LES: predictions only prefetch; computation always uses the real
  router output.
- `lw-doc` — shared text/PDF/DOCX extraction. It mirrors the PC server's
  document core and is exposed to Kotlin through `lw-jni`; the Kotlin
  `DocumentText` remains the fallback and covers the remaining office formats.

## Verify

Linux/WSL:

```bash
cargo test
```

Android cross-check (does not link, so it works without MSVC):

```bash
cargo check --target aarch64-linux-android
```

On Windows, the Android build of `lw-jni` needs the GNU host toolchain,
because `jni`/`pdf-extract` build procedural macros for the host and this
machine has no MSVC linker:

```powershell
rustup target add aarch64-linux-android --toolchain stable-x86_64-pc-windows-gnu
$env:RUSTUP_TOOLCHAIN = 'stable-x86_64-pc-windows-gnu'
powershell -ExecutionPolicy Bypass -File ..\android\tools\build_rust_android.ps1
```

The Android build needs the NDK linker only when producing a `cdylib`; the
probe in `docs/ENGINE-RESEARCH.md` shows that path works.
