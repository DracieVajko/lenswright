# Third-party notices

## FFmpeg (optional)

- Component: `libffmpeg.so` (an FFmpeg 8.1.1 CLI executable packaged as a native library).
- Build: [hzw1199/Android-FFmpeg-Prebuilt](https://github.com/hzw1199/Android-FFmpeg-Prebuilt),
  LGPL-2.1 configuration (`--disable-gpl --disable-nonfree`; no x264, x265 or
  fdk-aac).
- Fetched by `android/tools/fetch_ffmpeg.ps1` with a pinned SHA-256; not committed.
- FFmpeg source: https://ffmpeg.org/download.html
- Licence: GNU Lesser General Public License 2.1 or later. Keep this notice and
  the licence text with any APK you redistribute, and keep the library
  replaceable (it is a separate file in `jniLibs`).
- Without the binary the app still works: the MediaCodec tools cover the common
  media operations and unsupported ones answer honestly.

## Sculta (optional 3D engine)

- Component: `libsculta.so` (the Sculta CLI, a static aarch64-musl Rust binary).
- Source: [wrong-nebula/sculta](https://github.com/wrong-nebula/sculta) v0.4.6.
- Fetched by `android/tools/fetch_sculta.ps1` with a pinned SHA-256; not committed.
- Licence: **GNU General Public License v3.0 or later**. If you distribute an APK
  containing it, provide the corresponding source (or a valid written offer)
  and keep the GPL notice. Lenswright's own code remains MIT.
- Without the binary, `/v1/3d/eval` answers 503 and the rest of the app works.

## Other engines

| Component | Licence / source |
|---|---|
| whisper.cpp | MIT, https://github.com/ggml-org/whisper.cpp |
| llama.cpp (mtmd) | MIT, https://github.com/ggml-org/llama.cpp |
| ONNX Runtime | MIT, https://github.com/microsoft/onnxruntime |
| ncnn | BSD-3-Clause, https://github.com/Tencent/ncnn |
| LiteRT-LM | Google terms, https://ai.google.dev/edge/litert |
| LAME (optional MP3 JNI) | LGPL, https://lame.sourceforge.io |
| Sculta (optional 3D CLI) | GPL-3.0-or-later, https://github.com/wrong-nebula/sculta |

Model weights keep their own licences; they are never bundled.
