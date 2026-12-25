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

## Other engines

| Component | Licence / source |
|---|---|
| whisper.cpp | MIT, https://github.com/ggml-org/whisper.cpp |
| llama.cpp (mtmd) | MIT, https://github.com/ggml-org/llama.cpp |
| ONNX Runtime | MIT, https://github.com/microsoft/onnxruntime |
| ncnn | BSD-3-Clause, https://github.com/Tencent/ncnn |
| sherpa-onnx (neural TTS, voice cloning) | Apache-2.0, https://github.com/k2-fsa/sherpa-onnx |
| Apache Commons Compress | Apache-2.0, https://commons.apache.org/proper/commons-compress/ |
| LiteRT-LM | Google terms, https://ai.google.dev/edge/litert |
| LAME (optional MP3 JNI) | LGPL, https://lame.sourceforge.io |

Model weights keep their own licences; they are never bundled.
