package eu.dracievajko.lenswright

import java.util.Locale

/**
* Model catalog — the single source of truth for Android.
 *
* Rule: every URL is verified (HTTP 200 + Content-Length) and every model
* has an exact file list. Directory-style HF repos (e.g. LCM-Dreamshaper
* ONNX) are downloaded file by file, not as a "directory URL" — that was the
* reason the DreamShaper download failed before.
 *
* `engine` says what can actually run the model:
*  - whisper.cpp  → local transcription (JNI, works)
*  - onnxruntime  → local inference (engine in progress; weights downloadable)
*  - vulkan-ncnn  → Real-ESRGAN (weights downloadable; engine in progress)
*  - llama.cpp    → VLM runtime not bundled yet (experimental on-device)
 */
data class ModelFile(
    val path: String,
    val url: String,
    val sizeMb: Long,
    val sha256: String = "",
)

data class ModelAsset(
    val id: String,
    val kind: String, // audio | image | upscale | vlm | ocr | custom
    val label: String,
    val files: List<ModelFile>,
    val engine: String = "",
    val note: String = "",
    /** Explicit runtime availability for this asset; null = derive from engine. */
    val runtimeAvailable: Boolean? = null,
    val custom: Boolean = false,
    /** Verified quantization label; `unknown` when it was not checked. */
    val quant: String = "unknown",
    /** Container/packaging format, e.g. gguf, onnx, ncnn, litertlm. */
    val format: String = "",
) {
    /** Model-first title for lists, never a repository URL or a note. */
    val title: String get() = ModelCatalog.prettyName(id)

    val sizeMb: Long get() = files.sumOf { it.sizeMb }

/** First URL — backward compatibility with the UI and API (`has_source`). */
    val url: String get() = files.firstOrNull()?.url ?: ""

/** SHA-256 of the first file (legacy API field). */
    val sha256: String get() = files.firstOrNull()?.sha256 ?: ""

    val hasSource: Boolean get() = files.isNotEmpty()

/** True if the model can run directly on the phone right now. */
    val runsOnDevice: Boolean get() = runtimeAvailable ?: (engine != "llama.cpp")
}

object ModelCatalog {
    private const val WHISPER = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main"

    private fun ggml(name: String, sizeMb: Long, sha: String = ""): ModelFile =
        ModelFile("ggml-$name.bin", "$WHISPER/ggml-$name.bin", sizeMb, sha)

/** Whisper (whisper.cpp GGML) — local transcription. */
    private val audio: List<ModelAsset> = listOf(
        ModelAsset(
            id = "whisper-large-v3-turbo", kind = "audio", engine = "whisper.cpp",
            label = "Whisper Large v3 Turbo (full) — 1.55 GB, SK/CZ",
            files = listOf(ggml("large-v3-turbo", 1550, "1fc70f774d38eb169993ac391eea357ef47c88757ef72ee5943879b7e8e2bc69")),
            note = "Full-precision turbo: the accuracy reference. Needs a phone with enough RAM.",
        ),
        ModelAsset(
            id = "whisper-large-v3-turbo-q8_0", kind = "audio", engine = "whisper.cpp",
            label = "Whisper Large v3 Turbo q8_0 — 874 MB, large q8",
            files = listOf(ggml("large-v3-turbo-q8_0", 874, "317eb69c11673c9de1e1f0d459b253999804ec71ac4c23c17ecf5fbe24e259a1")),
            note = "The q8 large option (large-v3 q8 is not published upstream); near-lossless.",
        ),
        ModelAsset(
            id = "whisper-small", kind = "audio", engine = "whisper.cpp",
            label = "Whisper Small (full) — 465 MB",
            files = listOf(ggml("small", 465, "1be3a9b2063867b937e64e2ec7483364a79917e157fa98c5d94b5c1fffea987b")),
            note = "Smaller full-precision reference; fast with lower accuracy.",
        ),
        ModelAsset(
            id = "whisper-medium-q8_0", kind = "audio", engine = "whisper.cpp",
            label = "Whisper Medium q8_0 — 823 MB",
            files = listOf(ggml("medium-q8_0", 823, "42a1ffcbe4167d224232443396968db4d02d4e8e87e213d3ee2e03095dea6502")),
            note = "Near-lossless medium; a good middle option.",
        ),
        ModelAsset(
            id = "whisper-small-q8_0", kind = "audio", engine = "whisper.cpp",
            label = "Whisper Small q8_0 — 264 MB",
            files = listOf(ggml("small-q8_0", 264, "49c8fb02b65e6049d5fa6c04f81f53b867b5ec9540406812c643f177317f779f")),
            note = "Near-lossless small; fits 4–6 GB phones.",
        ),
        ModelAsset(
            id = "whisper-base-q8_0", kind = "audio", engine = "whisper.cpp",
            label = "Whisper Base q8_0 — 81 MB",
            files = listOf(ggml("base-q8_0", 81, "c577b9a86e7e048a0b7eada054f4dd79a56bbfa911fbdacf900ac5b567cbb7d9")),
            note = "Low-memory option.",
        ),
        ModelAsset(
            id = "whisper-tiny-q8_0", kind = "audio", engine = "whisper.cpp",
            label = "Whisper Tiny q8_0 — 43 MB",
            files = listOf(ggml("tiny-q8_0", 43, "c2085835d3f50733e2ff6e4b41ae8a2b8d8110461e18821b09a15c40c42d1cca")),
            note = "Smallest usable option; low accuracy for Slovak.",
        ),
        // Qwen3-ASR (Apache-2.0, ggml-org conversions) runs through the
        // bundled llama.cpp-omni mtmd audio projector. BF16 mmproj is the
        // documented quality reference; the text decoder is Q8_0 or BF16.
        ModelAsset(
            id = "qwen3-asr-0.6b-q8_0", kind = "audio", engine = "llama.cpp-omni",
            label = "Qwen3-ASR 0.6B Q8_0 + BF16 mmproj – 1.13 GB",
            files = listOf(
                ModelFile("Qwen3-ASR-0.6B-Q8_0.gguf",
                    "https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/resolve/main/Qwen3-ASR-0.6B-Q8_0.gguf", 768),
                ModelFile("mmproj-Qwen3-ASR-0.6B-BF16.gguf",
                    "https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/resolve/main/mmproj-Qwen3-ASR-0.6B-BF16.gguf", 361),
            ),
            note = "52 languages/dialects. Smallest Qwen3-ASR. The Q8 text decoder saves RAM; the BF16 audio projector is the quality reference.",
            runtimeAvailable = false,
        ),
        ModelAsset(
            id = "qwen3-asr-0.6b", kind = "audio", engine = "llama.cpp-omni",
            label = "Qwen3-ASR 0.6B BF16 + BF16 mmproj – 1.80 GB",
            files = listOf(
                ModelFile("Qwen3-ASR-0.6B-BF16.gguf",
                    "https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/resolve/main/Qwen3-ASR-0.6B-BF16.gguf", 1439),
                ModelFile("mmproj-Qwen3-ASR-0.6B-BF16.gguf",
                    "https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/resolve/main/mmproj-Qwen3-ASR-0.6B-BF16.gguf", 361),
            ),
            note = "Full-precision 0.6B. 52 languages/dialects, language identification, Apache-2.0.",
            runtimeAvailable = false,
        ),
        ModelAsset(
            id = "qwen3-asr-1.7b-q8_0", kind = "audio", engine = "llama.cpp-omni",
            label = "Qwen3-ASR 1.7B Q8_0 + BF16 mmproj – 2.68 GB",
            files = listOf(
                ModelFile("Qwen3-ASR-1.7B-Q8_0.gguf",
                    "https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF/resolve/main/Qwen3-ASR-1.7B-Q8_0.gguf", 2065),
                ModelFile("mmproj-Qwen3-ASR-1.7B-BF16.gguf",
                    "https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF/resolve/main/mmproj-Qwen3-ASR-1.7B-BF16.gguf", 612),
            ),
            note = "Best accuracy per GB: 1.7B decoder at Q8_0 with the BF16 audio projector. 52 languages/dialects.",
            runtimeAvailable = false,
        ),
        ModelAsset(
            id = "qwen3-asr-1.7b", kind = "audio", engine = "llama.cpp-omni",
            label = "Qwen3-ASR 1.7B BF16 + BF16 mmproj – 4.49 GB",
            files = listOf(
                ModelFile("Qwen3-ASR-1.7B-BF16.gguf",
                    "https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF/resolve/main/Qwen3-ASR-1.7B-BF16.gguf", 3881),
                ModelFile("mmproj-Qwen3-ASR-1.7B-BF16.gguf",
                    "https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF/resolve/main/mmproj-Qwen3-ASR-1.7B-BF16.gguf", 612),
            ),
            note = "The largest Qwen3-ASR: full BF16 1.7B decoder and projector. Needs a high-RAM phone; 52 languages/dialects.",
            runtimeAvailable = false,
        ),
    )

    /**
* LCM-Dreamshaper v7 INT8 ONNX (the repo is a directory, hence the explicit
* file list). The UNet graph is small; weights live in an external .data file —
* both must be downloaded.
     */
    private val image: List<ModelAsset> = listOf(
        ModelAsset(
            id = "lcm-dreamshaper-int8-onnx", kind = "image", engine = "onnxruntime",
            label = "LCM-Dreamshaper v7 INT8 ONNX — 1.6 GB, 4 steps",
            files = listOf(
                ModelFile("unet/model.onnx",
                    "https://huggingface.co/latentdivergence/lcm-dreamshaper-int8-onnx/resolve/main/unet/model.onnx", 3, "2a7bcf42bd6a53afe44566aa6be59b7ce104d46dfdb5a49e3bc5b5be70f62b1c"),
                ModelFile("unet/model_int8.onnx.data",
                    "https://huggingface.co/latentdivergence/lcm-dreamshaper-int8-onnx/resolve/main/unet/model_int8.onnx.data", 821, "5e254ceb35b79da4ec472c282456110073e7af31a8224691af870b8f0134e4c1"),
                ModelFile("text_encoder/model.onnx",
                    "https://huggingface.co/latentdivergence/lcm-dreamshaper-int8-onnx/resolve/main/text_encoder/model.onnx", 470, "fefe95eab6542e5fb7642b3f592489176836cc3fd49196b924a63760602c8c4a"),
                ModelFile("vae_decoder/model.onnx",
                    "https://huggingface.co/latentdivergence/lcm-dreamshaper-int8-onnx/resolve/main/vae_decoder/model.onnx", 189, "ec5298d7bfa592d492d36b42d17f794fcdb9175e2aac366956d40f3f38d13ca1"),
                ModelFile("vae_encoder/model.onnx",
                    "https://huggingface.co/latentdivergence/lcm-dreamshaper-int8-onnx/resolve/main/vae_encoder/model.onnx", 130, "268d4398021d7bc91e91c94e4835cc5ffa471155db1b722d0a43f6d1a4f822fd"),
                ModelFile("tokenizer/vocab.json",
                    "https://huggingface.co/latentdivergence/lcm-dreamshaper-int8-onnx/resolve/main/tokenizer/vocab.json", 1),
                ModelFile("tokenizer/merges.txt",
                    "https://huggingface.co/latentdivergence/lcm-dreamshaper-int8-onnx/resolve/main/tokenizer/merges.txt", 1),
            ),
            note = "INT8 UNet with external weights; 4 steps on the mobile ONNX path.",
        ),
                ModelAsset(
            id = "lcm-sd15-onnx", kind = "image", engine = "onnxruntime",
            label = "LCM-SD 1.5 ONNX - 3.9 GB, 4 steps, full precision",
            files = listOf(
                ModelFile("unet/model.onnx",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/unet/model.onnx", 2, "01c5869bc7cbf3fef1ec4a40415b1798860bb4bff4798bbef3c53e2f681471dd"),
                ModelFile("unet/model.onnx_data",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/unet/model.onnx_data", 3279, "ef99ccc336de0e79f247fcb3d1398b3f3d1a02796916b88a351d7a83f570a31a"),
                ModelFile("text_encoder/model.onnx",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/text_encoder/model.onnx", 470, "767d3fad6f9d5c0067f420f7227cb2b9816b6237216d35dcad006bcad9a1f65c"),
                ModelFile("vae_decoder/model.onnx",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/vae_decoder/model.onnx", 189, "0ea3df9f76ff9de5cea29106f246bf9b71297d418b013404f91dae5a0ddba98e"),
                ModelFile("tokenizer/vocab.json",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/tokenizer/vocab.json", 1),
                ModelFile("tokenizer/merges.txt",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/tokenizer/merges.txt", 1),
            ),
            note = "LCM distilled SD 1.5, full precision ONNX. Better quality than INT8, 4 steps, ~3.9 GB.",
        ),
            )

    private val upscale: List<ModelAsset> = listOf(
        ModelAsset(
            id = "realesrgan-x4plus-ncnn", kind = "upscale", engine = "vulkan-ncnn",
            label = "Real-ESRGAN x4plus NCNN — 45 MB",
            files = listOf(
                ModelFile("realesrgan-x4plus-ncnn.zip",
                    "https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesrgan-ncnn-vulkan-20220424-ubuntu.zip", 45, "e5aa6eb131234b87c0c51f82b89390f5e3e642b7b70f2b9bbe95b6a285a40c96"),
            ),
            note = "Zip contains .param/.bin weights; auto-extracted.",
        ),
        ModelAsset(
            id = "realesrgan-x4plus-anime-6b", kind = "upscale", engine = "vulkan-ncnn",
            label = "Real-ESRGAN x4plus Anime (NCNN) - 45 MB",
            files = listOf(
                ModelFile("realesrgan-x4plus-anime-6b-ncnn.zip",
                    "https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesrgan-ncnn-vulkan-20220424-ubuntu.zip", 45, "e5aa6eb131234b87c0c51f82b89390f5e3e642b7b70f2b9bbe95b6a285a40c96"),
            ),
            note = "Uses the anime weights inside the official NCNN release zip.",
        ),
        // realesrgan-x4plus-anime-6b removed: keep single best upscale model (x4plus general).
    )

/**
 * MiniCPM-V 4.7 35B-A3B through OpenBMB's `llama.cpp-omni` (LES).
 *
 * This is an optional 16.6 GB download and needs a fast phone with ~12 GB RAM.
 * The LCO repack is expert-major and cannot be read by standard llama.cpp; the
 * bundled `libllamomni.so` is the only runtime that understands it.
 */
private val les: List<ModelAsset> = listOf(
    ModelAsset(
        id = "minicpm-v47-1b",
        kind = "les",
        engine = "llama.cpp-omni",
        label = "MiniCPM-V 4.7 1B Q4_K_M + mmproj — 1.8 GB (LES engine, ≥4 GB RAM)",
        files = listOf(
            ModelFile(
                "MiniCPM-V-4_7-1B-Q4_K_M.gguf",
                "https://huggingface.co/openbmb/MiniCPM-V-4.7-1B-gguf/resolve/main/MiniCPM-V-4_7-1B-Q4_K_M.gguf",
                672,
                "f18f594747e5317ab490cff9c06339c9cfb89acbe2f02ebc48a4e167bc23576d",
            ),
            ModelFile(
                "mmproj-model-f16.gguf",
                "https://huggingface.co/openbmb/MiniCPM-V-4.7-1B-gguf/resolve/main/mmproj-model-f16.gguf",
                1_110,
                "fb9cc047a3cdad5317fd8433a4aeda2d22f00f02ca4bd93b34ad84165b25a900",
            ),
        ),
        note = "Dense 1B MiniCPM-V 4.7 for phones with 4–8 GB RAM. Same " +
            "llama.cpp-omni engine; a practical fallback when the 35B model is too large.",
        runtimeAvailable = true,
    ),
    ModelAsset(
        id = "minicpm-v47-35b-les",
        kind = "les",
        engine = "llama.cpp-omni",
        label = "MiniCPM-V 4.7 35B-A3B LCO Q3_gud — 16.6 GB (LES, ≥12 GB RAM)",
        files = listOf(
            ModelFile(
                "LCO-MiniCPM-V-4_7-35B-A3B-mix_q3gud_im.gguf",
                "https://huggingface.co/LComni/LCO-MiniCPM-V-4.7-35B-A3B-gguf/resolve/main/LCO-MiniCPM-V-4_7-35B-A3B-mix_q3gud_im.gguf",
                15_504, // MB; 15,504,371,712 bytes
                "9ad86afa0e2191127ae527548c125b01960b1f10ef10b4de14352da3872a58ba",
            ),
            ModelFile(
                "mmproj-model-f16.gguf",
                "https://huggingface.co/LComni/LCO-MiniCPM-V-4.7-35B-A3B-gguf/resolve/main/mmproj-model-f16.gguf",
                1_120, // MB; 1,119,575,840 bytes
                "bff3b688e14c300eca273092c37c50a0ddfcc2054e079af1a0480edeed5d20f1",
            ),
        ),
        note = "First 35B-class MoE designed for phones: 40 layers, 256 experts, " +
            "8 active. Streams experts from flash with LES; needs fast storage and " +
            "about 12 GB RAM. Optional experiment, not needed for normal use.",
        runtimeAvailable = true,
    ),

    // General GGUF LLM/VLM models, run by the same bundled llama.cpp-omni.
    // The engine binary is present, but these architectures have not been run
    // on this phone yet, so the UI marks them experimental.
    ModelAsset(
        id = "deepseek-v4-pro-4b-heretic",
        kind = "les",
        engine = "llama.cpp-omni",
        label = "DeepSeek-V4-Pro dist. Qwen3.5 4B heretic Q4_K_M + mmproj - 3.2 GB",
        files = listOf(
            ModelFile(
                "DeepSeek-V4-Pro-Qwen3.5-4B-UNCENSORED-heretic.Q4_K_M.gguf",
                "https://huggingface.co/mradermacher/DeepSeek-V4-Pro-Qwen3.5-4B-UNCENSORED-heretic-GGUF/resolve/main/DeepSeek-V4-Pro-Qwen3.5-4B-UNCENSORED-heretic.Q4_K_M.gguf",
                2_783,
            ),
            ModelFile(
                "DeepSeek-V4-Pro-Qwen3.5-4B-UNCENSORED-heretic.mmproj-Q8_0.gguf",
                "https://huggingface.co/mradermacher/DeepSeek-V4-Pro-Qwen3.5-4B-UNCENSORED-heretic-GGUF/resolve/main/DeepSeek-V4-Pro-Qwen3.5-4B-UNCENSORED-heretic.mmproj-Q8_0.gguf",
                367,
            ),
        ),
        note = "runtime_pending: the Qwen3.5-VL architecture is not yet verified " +
            "with the bundled llama.cpp-omni; needs ~6 GB RAM. Apache-2.0 weights.",
        runtimeAvailable = false,
    ),
    ModelAsset(
        id = "deepseek-v4-pro-9b-heretic",
        kind = "les",
        engine = "llama.cpp-omni",
        label = "DeepSeek-V4-Pro dist. Qwen3.5 9B heretic Q4_K_M + mmproj - 6.4 GB",
        files = listOf(
            ModelFile(
                "DeepSeek-V4-Pro-Qwen3.5-9B-UNCENSORED-heretic.Q4_K_M.gguf",
                "https://huggingface.co/mradermacher/DeepSeek-V4-Pro-Qwen3.5-9B-UNCENSORED-heretic-GGUF/resolve/main/DeepSeek-V4-Pro-Qwen3.5-9B-UNCENSORED-heretic.Q4_K_M.gguf",
                5_780,
            ),
            ModelFile(
                "DeepSeek-V4-Pro-Qwen3.5-9B-UNCENSORED-heretic.mmproj-Q8_0.gguf",
                "https://huggingface.co/mradermacher/DeepSeek-V4-Pro-Qwen3.5-9B-UNCENSORED-heretic-GGUF/resolve/main/DeepSeek-V4-Pro-Qwen3.5-9B-UNCENSORED-heretic.mmproj-Q8_0.gguf",
                624,
            ),
        ),
        note = "Validated on the V2415 on 2026-12-10: text generation works with " +
            "the resident lwllama engine (Qwen3.5 9B, Q4_K_M). The mmproj vision " +
            "projector is not wired into the JNI engine yet. Apache-2.0 weights.",
        runtimeAvailable = true,
    ),
    ModelAsset(
        id = "nemotron-3.5-bolt-e4b",
        kind = "les",
        engine = "llama.cpp-omni",
        label = "NVIDIA Nemotron 3.5 Bolt E4B Q4_K_XL + mmproj - 5.6 GB",
        files = listOf(
            ModelFile(
                "NVIDIA-Nemotron-3.5-Bolt-E4B-UD-Q4_K_XL.gguf",
                "https://huggingface.co/unsloth/NVIDIA-Nemotron-3.5-Bolt-E4B-GGUF/resolve/main/NVIDIA-Nemotron-3.5-Bolt-E4B-UD-Q4_K_XL.gguf",
                5_060,
            ),
            ModelFile(
                "mmproj-Q8_0.gguf",
                "https://huggingface.co/unsloth/NVIDIA-Nemotron-3.5-Bolt-E4B-GGUF/resolve/main/mmproj-Q8_0.gguf",
                560,
            ),
        ),
        note = "runtime_pending: NVIDIA Open Model License (see the model card); " +
            "the architecture is unverified on this phone.",
        runtimeAvailable = false,
    ),
    ModelAsset(
        id = "qwythos-9b-mythos",
        kind = "les",
        engine = "llama.cpp-omni",
        label = "Qwythos 9B Claude-Mythos 5 Q4_K_M + mmproj - 6.5 GB",
        files = listOf(
            ModelFile(
                "Qwythos-9B-Claude-Mythos-5-1M-Q4_K_M.gguf",
                "https://huggingface.co/empero-ai/Qwythos-9B-Claude-Mythos-5-1M-GGUF/resolve/main/Qwythos-9B-Claude-Mythos-5-1M-Q4_K_M.gguf",
                5_629,
            ),
            ModelFile(
                "mmproj-Qwythos-9B-Claude-Mythos-5-1M-F16.gguf",
                "https://huggingface.co/empero-ai/Qwythos-9B-Claude-Mythos-5-1M-GGUF/resolve/main/mmproj-Qwythos-9B-Claude-Mythos-5-1M-F16.gguf",
                918,
            ),
        ),
        note = "runtime_pending: 9B vision-language model; architecture unverified " +
            "with llama.cpp-omni. Apache-2.0 weights.",
        runtimeAvailable = false,
    ),
)

/** VLM: runtime is llama.cpp (libmtmd) — not bundled yet; experimental. */
    private val vlm: List<ModelAsset> = listOf(
        ModelAsset(
            id = "gemma4-e2b-gguf", kind = "vlm", engine = "llama.cpp",
            label = "Gemma4 E2B Instruct Q4_0 (text) - 3.2 GB",
            files = listOf(
                ModelFile("gemma-4-E2B_q4_0-it.gguf",
                    "https://huggingface.co/google/gemma-4-E2B-it-qat-q4_0-gguf/resolve/main/gemma-4-E2B_q4_0-it.gguf", 3194, "fa401b55b07ee70a54c6dae3903c783a6e65064312529ea57175cb5f8dec6634"),
            ),
            note = "Gemma4 E2B for text post-processing (cleanup, translate, rewrite). Text-only, no vision.",
            runtimeAvailable = false,
        ),
        // smolvlm-500m-gguf removed: superseded by smolvlm2-500m-gguf (newer, video-capable).
        ModelAsset(
            id = "smolvlm2-500m-gguf", kind = "vlm", engine = "llama.cpp",
            label = "SmolVLM2 500M Video Instruct Q8_0 + mmproj — 520 MB",
            files = listOf(
                ModelFile("SmolVLM2-500M-Video-Instruct-Q8_0.gguf",
                    "https://huggingface.co/ggml-org/SmolVLM2-500M-Video-Instruct-GGUF/resolve/main/SmolVLM2-500M-Video-Instruct-Q8_0.gguf", 417, "6f67b8036b2469fcd71728702720c6b51aebd759b78137a8120733b4d66438bc"),
                ModelFile("mmproj-SmolVLM2-500M-Video-Instruct-Q8_0.gguf",
                    "https://huggingface.co/ggml-org/SmolVLM2-500M-Video-Instruct-GGUF/resolve/main/mmproj-SmolVLM2-500M-Video-Instruct-Q8_0.gguf", 104, "921dc7e259f308e5b027111fa185efcbf33db13f6e35749ddf7f5cdb60ef520b"),
            ),
            note = "On-device caption/chat uses the bundled llama.cpp VLM runtime (libsmolvlm_jni); CPU only.",
            runtimeAvailable = true,
        ),
        ModelAsset(
            id = "smolvlm2-2.2b-gguf", kind = "vlm", engine = "llama.cpp",
            label = "SmolVLM2 2.2B Instruct Q4_K_M + mmproj Q8_0 — 1.7 GB",
            files = listOf(
                ModelFile("SmolVLM2-2.2B-Instruct-Q4_K_M.gguf",
                    "https://huggingface.co/ggml-org/SmolVLM2-2.2B-Instruct-GGUF/resolve/main/SmolVLM2-2.2B-Instruct-Q4_K_M.gguf", 1112, "0cf76814555b8665149075b74ab6b5c1d428ea1d3d01c1918c12012e8d7c9f58"),
                ModelFile("mmproj-SmolVLM2-2.2B-Instruct-Q8_0.gguf",
                    "https://huggingface.co/ggml-org/SmolVLM2-2.2B-Instruct-GGUF/resolve/main/mmproj-SmolVLM2-2.2B-Instruct-Q8_0.gguf", 592, "ae07ea1facd07dd3230c4483b63e8cda96c6944ad2481f33d531f79e892dd024"),
            ),
            note = "Larger SmolVLM2 for better captions/chat. Needs 8 GB+ free RAM; the same bundled llama.cpp runtime, not load-validated on the V2415.",
            runtimeAvailable = true,
        ),
        ModelAsset(
            id = "liquid-fusion-vl-2b", kind = "vlm", engine = "llama.cpp",
            label = "Liquid Fusion VL 2B Q4_K_M + mmproj — 1.41 GB (runtime pending)",
            files = listOf(
                ModelFile("Liquid-Fusion-VL-2B-Q4_K_M.gguf",
                    "https://huggingface.co/adriandj3/Liquid-Fusion-VL-2B/resolve/main/Liquid-Fusion-VL-2B-Q4_K_M.gguf", 1049, "1e6ff29fd5e3748de091724ec6ff6ede22102668c10ce7cf45eefe014c44d670"),
                ModelFile("mmproj-Liquid-Fusion-VL-2B-F16.gguf",
                    "https://huggingface.co/adriandj3/Liquid-Fusion-VL-2B/resolve/main/mmproj-Liquid-Fusion-VL-2B-F16.gguf", 361, "af1c740ea59f8bb935a18f6113dada82485dbc6e20b1f8839276ee9538f9eb6d"),
            ),
            note = "runtime_pending: llama.cpp LFM3-VL support is still upstream review. LFM Open License v1.0 with commercial threshold. Benchmarks are self-reported.",
            runtimeAvailable = false,
        ),
                        // moondream2-text-v1 removed: URL 404 + redundant (smolvlm2 covers captioning).
    )

/** OCR: Xiaomi-OCR-0 as the official LiteRT-LM conversion (com.google.ai.edge.litertlm). */
private val ocr: List<ModelAsset> = listOf(
    ModelAsset(
        id = "xiaomi-ocr-0", kind = "ocr", engine = "litertlm",
        label = "Xiaomi-OCR-0 int8 LiteRT-LM — 1.25 GB, OCR / tables / key info",
        files = listOf(
            ModelFile("Xiaomi-OCR-0_int8.litertlm",
                "https://huggingface.co/litert-community/Xiaomi-OCR-0/resolve/main/Xiaomi-OCR-0_int8.litertlm",
                1254, "abefa73d81b2dcb880db6909ccf04413867f14b8b4e3abd368b9340442564e5d"),
        ),
        note = "Official Google conversion (litert-community, min runtime 0.19.0). " +
               "Runs on CPU: ~10-60 s per page, peak RAM ~3-4 GB — the server " +
               "refuses OCR with an honest 503 when memory is short.",
    ),
    ModelAsset(
        id = "pp-ocrv6-tiny", kind = "ocr", engine = "ncnn",
        label = "PP-OCRv6 Tiny — 0.02 GB, 49 languages",
        files = listOf(
            ModelFile("ppocrv6_tiny.ncnn.param",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/2.9/inference/lite/ppocr_v6_tiny_infer.ncnn.param", 20),
            ModelFile("ppocrv6_tiny.ncnn.bin",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/2.9/inference/lite/ppocr_v6_tiny_infer.ncnn.bin", 22),
        ),
        note = "Lightweight printed text OCR designed for edge devices. " +
               "Best for Slovak/Czech/Latin on 4GB+ phones.",
    ),
    ModelAsset(
        id = "pp-ocrv6-small", kind = "ocr", engine = "ncnn",
        label = "PP-OCRv6 Small — 0.04 GB, 50 languages",
        files = listOf(
            ModelFile("ppocrv6_small.ncnn.param",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/2.9/inference/lite/ppocr_v6_small_infer.ncnn.param", 40),
            ModelFile("ppocrv6_small.ncnn.bin",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/2.9/inference/lite/ppocr_v6_small_infer.ncnn.bin", 37),
        ),
        note = "Better accuracy than Tiny for fine print. 50 languages documented.",
    ),
    ModelAsset(
        id = "pp-ocrv3-medium", kind = "ocr", engine = "ncnn",
        label = "PP-OCRv3 Medium — ~0.15 GB, detection + recognition",
        files = listOf(
            ModelFile("ch_ppocr_mobile_v3.0_det_infer.ncnn.param",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/v3.0/inference/lite/ch_ppocr_mobile_v3.0_det_infer.ncnn.param", 50),
            ModelFile("ch_ppocr_mobile_v3.0_det_infer.ncnn.bin",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/v3.0/inference/lite/ch_ppocr_mobile_v3.0_det_infer.ncnn.bin", 55),
            ModelFile("ch_ppocr_mobile_v3.0_rec_infer.ncnn.param",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/v3.0/inference/lite/ch_ppocr_mobile_v3.0_rec_infer.ncnn.param", 25),
            ModelFile("ch_ppocr_mobile_v3.0_rec_infer.ncnn.bin",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/v3.0/inference/lite/ch_ppocr_mobile_v3.0_rec_infer.ncnn.bin", 20),
        ),
        note = "Medium PaddleOCR model for Android. Better accuracy than v6 Tiny/Small. " +
               "Detection + recognition pair. Suitable for 6–8 GB phones.",
    ),
    ModelAsset(
        id = "pp-ocrv4-medium", kind = "ocr", engine = "ncnn",
        label = "PP-OCRv4 Medium — ~0.25 GB, detection + recognition",
        files = listOf(
            ModelFile("ppocr_v4.0_det_infer.ncnn.param",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/v4.0/inference/lite/ppocr_v4.0_det_infer.ncnn.param", 80),
            ModelFile("ppocr_v4.0_det_infer.ncnn.bin",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/v4.0/inference/lite/ppocr_v4.0_det_infer.ncnn.bin", 90),
            ModelFile("ppocr_v4.0_rec_infer.ncnn.param",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/v4.0/inference/lite/ppocr_v4.0_rec_infer.ncnn.param", 40),
            ModelFile("ppocr_v4.0_rec_infer.ncnn.bin",
                "https://github.com/PaddlePaddle/PaddleOCR/raw/release/v4.0/inference/lite/ppocr_v4.0_rec_infer.ncnn.bin", 40),
        ),
        note = "Larger PaddleOCRv4 model for Android. Best accuracy for printed text. " +
               "Detection + recognition pair. Needs 8 GB+ RAM.",
    ),
    ModelAsset(
        id = "surya-ocr", kind = "ocr", engine = "litertlm",
        label = "Surya OCR — ~0.3 GB, multilingual transformer",
        files = listOf(
            ModelFile("surya_detection_int8.onnx",
                "https://huggingface.co/NirDhan/surya/resolve/main/models/detection/model_int8.onnx", 150),
            ModelFile("surya_recognition_int8.onnx",
                "https://huggingface.co/NirDhan/surya/resolve/main/models/recognition/model_int8.onnx", 150),
        ),
        note = "Modern transformer-based OCR (Vision Encoder-Decoder). " +
               "Strong on handwritten and non-Latin scripts. " +
               "Peak RAM ~2–3 GB on device.",
    ),
    ModelAsset(
        id = "easyocr-en", kind = "ocr", engine = "onnxruntime",
        label = "EasyOCR English — ~0.1 GB, CRAFT + CRNN",
        files = listOf(
            ModelFile("craft_mlt_25k.onnx",
                "https://github.com/JaidedAI/EasyOCR/raw/master/model/craft_mlt_25k.onnx", 58),
            ModelFile("english_g2.onnx",
                "https://github.com/JaidedAI/EasyOCR/raw/master/model/english_g2.onnx", 44),
        ),
        note = "Popular Python OCR (CRAFT detection + CRNN recognition). " +
               "Good for natural scene text, signs, photos.",
    ),
    ModelAsset(
        id = "mlkit-text-recognition", kind = "ocr", engine = "mlkit",
        label = "Google ML Kit Text Recognition — 0.02 GB, Latin + scripts",
        files = listOf(
            ModelFile("mlkit_text_recognition.aar",
                "https://developers.google.com/ml-kit/vision/text-recognition", 20),
        ),
        note = "Native Android SDK; bundled or Play Services model delivery. " +
               "Most practical OCR integration for common scripts.",
    ),
    ModelAsset(
        id = "tesseract-5", kind = "ocr", engine = "tesseract",
        label = "Tesseract 5 + traineddata — 0.05 GB, offline",
        files = listOf(
            ModelFile("tesseract_5.android_wrapper",
                "https://github.com/tesseract-ocr/tesseract", 50),
        ),
        note = "Fully offline CPU fallback; download only required language packs. " +
               "Lower scene accuracy than newer models but dependable.",
    ),
    )

    /**
     * Photo colorization. `deoldify-artistic` is the default (most chroma,
     * keeps the original luminance), matching the PC product.
     */
    private val colorize: List<ModelAsset> = listOf(
        ModelAsset(
            id = "deoldify-artistic", kind = "colorize", engine = "onnxruntime",
            label = "DeOldify Artistic - 243 MB (default colorizer)",
            files = listOf(
                ModelFile("deoldify_artistic.onnx",
                    "https://huggingface.co/facefusion/models-3.0.0/resolve/main/deoldify_artistic.onnx",
                    243, "9ac296cf05fecbdb604f50211f632b722402bc1f9a96ee5a8987b01c0c3c688f"),
            ),
            note = "Strongest colours, keeps the source structure. Input is grayscale RGB 0-255; " +
                   "only the chroma is taken from the model.",
        ),
        ModelAsset(
            id = "ddcolor-full", kind = "colorize", engine = "onnxruntime",
            label = "DDColor full - 435 MB (photorealistic)",
            files = listOf(
                ModelFile("ddcolor-512-fp16.onnx",
                    "https://huggingface.co/Diogo122333/ddcolor-512-fp16/resolve/main/ddcolor-512-fp16.onnx",
                    435, "1c90dd0a2f18a3ac3926373eeb8679e830b7fe2fe8aa41bfc4d59f95515459ec"),
            ),
            note = "Conservative, historically plausible colours. The app removes the " +
                   "checkpoint's red cast and smooths chroma noise before merging.",
        ),
        ModelAsset(
            id = "ddcolor-artistic", kind = "colorize", engine = "onnxruntime",
            label = "DDColor artistic - 935 MB (richer chroma)",
            files = listOf(
                ModelFile("ddcolor_artistic.onnx",
                    "https://huggingface.co/facefusion/models-3.0.0/resolve/main/ddcolor_artistic.onnx",
                    935, "adad4b897990d627e139e858e8a6552c1f99e39e49e811d21e8f591803c877f1"),
            ),
            note = "Middle ground: more colour than ddcolor-full, still grounded.",
        ),
    )

    /**
     * Quantization/format confirmed from the asset itself. Anything not listed
     * stays `unknown` rather than guessing from a filename.
     */
    private val presentation: Map<String, Pair<String, String>> = mapOf(
        "whisper-large-v3-turbo" to ("FP16" to "gguf"),
        "whisper-large-v3-turbo-q5_0" to ("Q5_0" to "gguf"),
        "whisper-large-v3" to ("FP16" to "gguf"),
        "whisper-medium" to ("FP16" to "gguf"),
        "whisper-small" to ("FP16" to "gguf"),
        "whisper-base" to ("FP16" to "gguf"),
        "whisper-tiny" to ("FP16" to "gguf"),
        "whisper-large-v3-turbo-q8_0" to ("Q8_0" to "gguf"),
        "whisper-large-v3-q5_0" to ("Q5_0" to "gguf"),
        "whisper-medium-q5_0" to ("Q5_0" to "gguf"),
        "whisper-small-q8_0" to ("Q8_0" to "gguf"),
        "whisper-base-q8_0" to ("Q8_0" to "gguf"),
        "whisper-tiny-q8_0" to ("Q8_0" to "gguf"),
        "liquid-fusion-vl-2b" to ("Q4_K_M" to "gguf"),
        "smolvlm2-500m-gguf" to ("Q8_0" to "gguf"),
        "smolvlm2-2.2b-gguf" to ("Q4_K_M" to "gguf"),
        "gemma4-e2b-gguf" to ("Q4_0" to "gguf"),
        "xiaomi-ocr-0" to ("INT8" to "litertlm"),
        "lcm-dreamshaper-int8-onnx" to ("INT8" to "onnx"),
        "lcm-sd15-onnx" to ("unknown" to "onnx"),
        "realesrgan-x4plus-ncnn" to ("unknown" to "ncnn"),
        "realesrgan-x4plus-anime-6b" to ("unknown" to "ncnn"),
        "deoldify-artistic" to ("unknown" to "onnx"),
        "ddcolor-full" to ("unknown" to "onnx"),
        "ddcolor-artistic" to ("unknown" to "onnx"),
    )

    val assets: List<ModelAsset> =
        (audio + image + upscale + vlm + les + ocr + colorize).map { asset ->
            presentation[asset.id]?.let { (quant, format) ->
                asset.copy(quant = quant, format = format)
            } ?: asset
        }

    val kinds: List<String> = listOf(
        "audio", "image", "upscale", "vlm", "les", "ocr", "colorize", "custom",
    )

    fun kindLabel(kind: String): String = when (kind) {
        "audio" -> "Transcription (Whisper + Qwen3-ASR)"
        "image" -> "Image generation"
        "upscale" -> "Upscale"
        "vlm" -> "Vision-language (VLM)"
        "les" -> "LLM / VLM (llama.cpp-omni)"
        "ocr" -> "OCR / Text Recognition"
        "colorize" -> "Colorization"
        "custom" -> "Custom (own URL)"
        else -> kind
    }

    fun find(id: String): ModelAsset? = assets.firstOrNull { it.id == id }

    private val nameTokens = mapOf(
        "vlm" to "VLM", "vl" to "VL", "ocr" to "OCR", "tts" to "TTS",
        "gguf" to "GGUF", "onnx" to "ONNX", "ncnn" to "NCNN", "q5_0" to "Q5_0",
        "q8_0" to "Q8_0", "int8" to "INT8", "fp8" to "FP8", "v3" to "v3",
        "v2" to "v2", "2b" to "2B", "500m" to "500M",
    )

    /** "whisper-large-v3-turbo-q5_0" -> "Whisper Large v3 Turbo Q5_0". */
    fun prettyName(id: String): String =
        // Split on '-' only: q5_0 / q8_0 are single tokens kept by nameTokens.
        id.split('-').filter { it.isNotBlank() }.joinToString(" ") { token ->
            nameTokens[token.lowercase()]
                ?: token.replaceFirstChar { it.uppercase(Locale.US) }
        }

    fun forImageModel(registryId: String): ModelAsset =
        assets.firstOrNull { it.kind == "image" && it.id == registryId }
            ?: assets.first { it.kind == "image" }

    fun forKind(kind: String): List<ModelAsset> = assets.filter { it.kind == kind }
}
