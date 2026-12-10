# Android documents and GGUF models (2026-12-10)

Android-only notes. The PC side is unchanged.

## GGUF models added to the catalogue

All four are `kind = les`, `engine = llama.cpp-omni` (the bundled
`libllamomni.so`), and are marked **experimental** (`runtimeAvailable = false`)
until one has actually run on the phone. Every file URL was HEAD-verified
(HTTP 200 + Content-Length) on 2026-12-10.

| Catalogue id | Files (Q4_K_M + mmproj) | Download |
|---|---|---|
| `deepseek-v4-pro-4b-heretic` | DeepSeek-V4-Pro Qwen3.5 4B heretic Q4_K_M 2.78 GB + mmproj Q8_0 0.37 GB | 3.15 GB |
| `deepseek-v4-pro-9b-heretic` | DeepSeek-V4-Pro Qwen3.5 9B heretic Q4_K_M 5.78 GB + mmproj Q8_0 0.62 GB | 6.40 GB |
| `nemotron-3.5-bolt-e4b` | Nemotron 3.5 Bolt E4B UD-Q4_K_XL 5.06 GB + mmproj Q8_0 0.56 GB | 5.62 GB |
| `qwythos-9b-mythos` | Qwythos 9B Mythos Q4_K_M 5.63 GB + mmproj F16 0.92 GB | 6.55 GB |

Sources:
`mradermacher/DeepSeek-V4-Pro-Qwen3.5-4B-UNCENSORED-heretic-GGUF`,
`mradermacher/DeepSeek-V4-Pro-Qwen3.5-9B-UNCENSORED-heretic-GGUF`,
`unsloth/NVIDIA-Nemotron-3.5-Bolt-E4B-GGUF`,
`empero-ai/Qwythos-9B-Claude-Mythos-5-1M-GGUF`.

Important: these are Qwen3.5-VL / Nemotron / Qwythos architectures. The
llama.cpp-omni binary is a llama.cpp fork and may or may not know them. The
first device run decides; the UI says "experimental" until then. The kind label
is now "LLM / VLM (llama.cpp-omni)", not "MiniCPM 35B (LES)".

## Documents

`DocumentText` (pure Kotlin, JVM-tested):

- **Extract**: txt, md, csv, tsv, json, xml, html, yaml, ini, srt, vtt, log,
  docx, pptx, xlsx, odt/ods/odp.
- **Create**: txt, md, csv, json, docx (real OOXML package) and pdf (minimal
  valid multi-page PDF with Helvetica text).

API:

- `POST /v1/documents/extract` - multipart `file` or JSON
  `{file|image|data: base64, filename, password, language}`. Text/office formats
  use `DocumentText`; images and PDF pages go through Xiaomi-OCR-0.
- `POST /v1/documents/create` - JSON
  `{format, title, text, filename?, request_id?}`. The generated file is
  written to the output store and its metadata returned.

The UI has no Documents screen yet; these are API routes. A Tools card is the
next UI step.

## LLM Runner by CPU BYTE

Checked 2026-12-10:

- `cpubyte.com` describes an arm64 Android GGUF runner using storage-backed
  mmap, layer/offload modes and a memory watchdog.
- Its download is a GitHub release
  (`cpubyteofficial/LLM-Runner-Android`). The repository contains only a
  README and releases - **no source and no license**, which means all rights
  reserved.

So we do not reuse or reverse engineer it. The useful ideas are already
present in Lenswright in our own form: llama.cpp mmap for model files, LES
expert streaming for MoE, the 45 s idle unload, and the low-memory watchdog in
`ApiServer`. If we want the remaining ideas (a SAF file-descriptor picker,
layer-by-layer offload), they should be implemented independently from public
documentation, not from the binary.

## Next steps

1. When a device is attached, install one model at a time and try
   `POST /v1/les/generate` with a short prompt; record load time, tok/s and
   peak PSS in this document. Start with the 4B model.
2. Add a Documents card in Tools (extract a picked file, create text/PDF/DOCX).
3. Add PDF text-layer extraction (fast path) before OCR.
4. Consider per-model quants instead of one Q4_K_M entry per model.
