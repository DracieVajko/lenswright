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
    private const val Z_IMAGE_NOTE =
        "runtime_pending: these are the diffusion weights only. Z-Image also needs the Qwen3-4B " +
            "text encoder and the FLUX VAE, so it cannot generate images on the phone yet."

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
     * LCM-Dreamshaper v7 ONNX (full precision — the community INT8 quantisation
     * of the UNet produced garbage images, so it was removed from the catalog).
     * Verified on device: 4 steps generate a correct image.
     */
    private val image: List<ModelAsset> = listOf(
                ModelAsset(
            id = "lcm-sd15-onnx", kind = "image", engine = "onnxruntime",
            label = "LCM Dreamshaper v7 ONNX — 3.9 GB, 4 steps (full precision, verified)",
            files = listOf(
                ModelFile("unet/model.onnx",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/unet/model.onnx", 2, "01c5869bc7cbf3fef1ec4a40415b1798860bb4bff4798bbef3c53e2f681471dd"),
                ModelFile("unet/model.onnx_data",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/unet/model.onnx_data", 3279, "ef99ccc336de0e79f247fcb3d1398b3f3d1a02796916b88a351d7a83f570a31a"),
                ModelFile("text_encoder/model.onnx",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/text_encoder/model.onnx", 470, "767d3fad6f9d5c0067f420f7227cb2b9816b6237216d35dcad006bcad9a1f65c"),
                ModelFile("vae_decoder/model.onnx",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/vae_decoder/model.onnx", 189, "0ea3df9f76ff9de5cea29106f246bf9b71297d418b013404f91dae5a0ddba98e"),
                ModelFile("vae_encoder/model.onnx",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/vae_encoder/model.onnx", 130, "f90150f8c77f4d7087939b1cbb74cc0fbcc2997b02559e750776cec0e210be52"),
                ModelFile("tokenizer/vocab.json",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/tokenizer/vocab.json", 1),
                ModelFile("tokenizer/merges.txt",
                    "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7/resolve/main/tokenizer/merges.txt", 1),
            ),
            note = "LCM distilled SD 1.5, full-precision ONNX (by Tim Luo SimianLuo). Verified: generates a correct image in 4 steps.",
        ),
        // Z-Image Turbo (Tongyi-MAI) GGUF — runtime pending: stable-diffusion.cpp
        // also needs the Qwen3-4B text encoder and the FLUX VAE, which are not wired yet.
        // Real files from unsloth/Z-Image-Turbo-GGUF. Very large: expect long load and high RAM use.
        ModelAsset(
            id = "z-image-turbo-q2-k", kind = "image", engine = "sd.cpp", runtimeAvailable = false,
            label = "Z-Image Turbo Q2_K — 2.3 GB, generative image / refine (sd.cpp)",
            files = listOf(
                ModelFile("z-image-turbo-Q2_K.gguf",
                    "https://huggingface.co/unsloth/Z-Image-Turbo-GGUF/resolve/b40f712c569ecfff42f2307dcc43399ae1d71318/z-image-turbo-Q2_K.gguf", 2205, "84e9fc7512a783b07b86fa7f096ed0a27d33b1649e3da352bf5303775e6571b3"),
            ),
            note = Z_IMAGE_NOTE,
        ),
        ModelAsset(
            id = "z-image-turbo-q4-k-m", kind = "image", engine = "sd.cpp", runtimeAvailable = false,
            label = "Z-Image Turbo Q4_K_M — 3.7 GB, better quality (sd.cpp)",
            files = listOf(
                ModelFile("z-image-turbo-Q4_K_M.gguf",
                    "https://huggingface.co/unsloth/Z-Image-Turbo-GGUF/resolve/b40f712c569ecfff42f2307dcc43399ae1d71318/z-image-turbo-Q4_K_M.gguf", 3672, "4ab6bceb1f0b82c9e725f123848018eac662a6fc1d467c019e13e701afb7b55c"),
            ),
            note = Z_IMAGE_NOTE,
        ),
        ModelAsset(
            id = "z-image-turbo-q8-0", kind = "image", engine = "sd.cpp", runtimeAvailable = false,
            label = "Z-Image Turbo Q8_0 — 6.9 GB, near-lossless (sd.cpp)",
            files = listOf(
                ModelFile("z-image-turbo-Q8_0.gguf",
                    "https://huggingface.co/unsloth/Z-Image-Turbo-GGUF/resolve/b40f712c569ecfff42f2307dcc43399ae1d71318/z-image-turbo-Q8_0.gguf", 6890, "f163d60b0eb427469510b8226243d196574a18139a2e40c017409cfbda95ecfe"),
            ),
            note = Z_IMAGE_NOTE,
        ),
            )

    private val upscale: List<ModelAsset> = listOf(
        ModelAsset(
            id = "realesrgan-x4plus-ncnn", kind = "upscale", engine = "vulkan-ncnn",
            label = "Real-ESRGAN x4plus NCNN — 45 MB, general photos",
            files = listOf(
                ModelFile("realesrgan-x4plus-ncnn.zip",
                    "https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesrgan-ncnn-vulkan-20220424-ubuntu.zip", 45, "e5aa6eb131234b87c0c51f82b89390f5e3e642b7b70f2b9bbe95b6a285a40c96"),
            ),
            note = "Best all-rounder for photos, scans, screenshots. Zip auto-extracted.",
        ),
        ModelAsset(
            id = "realesrgan-x4plus-anime-6b", kind = "upscale", engine = "vulkan-ncnn",
            label = "Real-ESRGAN x4plus Anime (NCNN) — 45 MB, illustration/anime",
            files = listOf(
                ModelFile("realesrgan-x4plus-anime-6b.zip",
                    "https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesrgan-ncnn-vulkan-20220424-ubuntu.zip", 45, "e5aa6eb131234b87c0c51f82b89390f5e3e642b7b70f2b9bbe95b6a285a40c96"),
            ),
            note = "Same official zip; pickWeights prefers the anime .param/.bin pair.",
        ),
        // ---------- Upscayl ncnn models (raw files from the official upscayl repo) ----------
        ModelAsset(
            id = "upscayl-standard-4x", kind = "upscale", engine = "vulkan-ncnn",
            label = "Upscayl Standard 4x — 32 MB, general photos",
            files = listOf(
                ModelFile("upscayl-standard-4x.param",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/upscayl-standard-4x.param", 1, "35330ececcea33b6c397a72548e788d5d53becee4734c50b7fada36e89f10a86"),
                ModelFile("upscayl-standard-4x.bin",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/upscayl-standard-4x.bin", 32),
            ),
            note = "Upscayl's standard 4x Real-ESRGAN model. Good default for photos and screenshots.",
        ),
        ModelAsset(
            id = "upscayl-lite-4x", kind = "upscale", engine = "vulkan-ncnn",
            label = "Upscayl Lite 4x — 3 MB, fastest / low RAM",
            files = listOf(
                ModelFile("upscayl-lite-4x.param",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/upscayl-lite-4x.param", 1, "22174924330297357434ad21ed0af7f4b820008d2a502b492754d130d4142714"),
                ModelFile("upscayl-lite-4x.bin",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/upscayl-lite-4x.bin", 3),
            ),
            note = "Ultra-light Upscayl 4x model: lowest memory and fastest; good for weak phones.",
        ),
        ModelAsset(
            id = "upscayl-high-fidelity-4x", kind = "upscale", engine = "vulkan-ncnn",
            label = "Upscayl High Fidelity 4x — 32 MB, realistic detail",
            files = listOf(
                ModelFile("high-fidelity-4x.param",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/high-fidelity-4x.param", 1, "4576ed5c2fc5fa250d3c3d585ef02248f26abdfc1867088078f501fe71e5d61e"),
                ModelFile("high-fidelity-4x.bin",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/high-fidelity-4x.bin", 32),
            ),
            note = "Upscayl High Fidelity — keeps natural texture, avoids over-sharpening.",
        ),
        ModelAsset(
            id = "upscayl-remacri-4x", kind = "upscale", engine = "vulkan-ncnn",
            label = "Upscayl Remacri 4x — 32 MB, faces / illustrations",
            files = listOf(
                ModelFile("remacri-4x.param",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/remacri-4x.param", 1, "859ecba5b3592ecf3e76c93bed65e9f627b5236dd696aae5a84ecf8c93ab65ce"),
                ModelFile("remacri-4x.bin",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/remacri-4x.bin", 32),
            ),
            note = "Upscayl Remacri — optimized for faces, anime and illustrations.",
        ),
        ModelAsset(
            id = "upscayl-ultramix-balanced-4x", kind = "upscale", engine = "vulkan-ncnn",
            label = "Upscayl Ultramix Balanced 4x — 32 MB, all-rounder",
            files = listOf(
                ModelFile("ultramix-balanced-4x.param",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/ultramix-balanced-4x.param", 1, "859ecba5b3592ecf3e76c93bed65e9f627b5236dd696aae5a84ecf8c93ab65ce"),
                ModelFile("ultramix-balanced-4x.bin",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/ultramix-balanced-4x.bin", 32),
            ),
            note = "Upscayl Ultramix Balanced — good all-rounder for mixed content.",
        ),
        ModelAsset(
            id = "upscayl-ultrasharp-4x", kind = "upscale", engine = "vulkan-ncnn",
            label = "Upscayl Ultrasharp 4x — 32 MB, maximum sharpness",
            files = listOf(
                ModelFile("ultrasharp-4x.param",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/ultrasharp-4x.param", 1, "0136ca83686809a8f17f7111f11b951e8db93610e24b7f4137c9ffe4dbc4a806"),
                ModelFile("ultrasharp-4x.bin",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/ultrasharp-4x.bin", 32),
            ),
            note = "Upscayl Ultrasharp — maximum detail and sharpness; can add slight artifacts on soft images.",
        ),
        ModelAsset(
            id = "upscayl-digital-art-4x", kind = "upscale", engine = "vulkan-ncnn",
            label = "Upscayl Digital Art 4x — 9 MB, drawings / manga",
            files = listOf(
                ModelFile("digital-art-4x.param",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/digital-art-4x.param", 1, "2b8fb6e0ae4d2d85704ca08c119a2f5ea40add4f2ecd512eb7f4cd44b6127ed4"),
                ModelFile("digital-art-4x.bin",
                    "https://raw.githubusercontent.com/upscayl/upscayl/e1aeaf1217b6061b4212b87c9fd421984f73e437/resources/models/digital-art-4x.bin", 9),
            ),
            note = "Upscayl Digital Art — designed for drawings, manga and flat-color illustrations.",
        ),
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
    // ---------- Baidu PaddleOCR PP-OCRv5 (ONNX: det + rec + dictionary) ----------
    // Real files: det from webnn/PP-OCRv5-ONNX, recognition from PaddlePaddle
    // *_PP-OCRv5_mobile_rec_onnx, keys from qefro/pp-OCRv5-6-ncnn. Runs through
    // the bundled onnxruntime (PpOcrOnnxEngine), so no extra native library is needed.
    ModelAsset(
        id = "pp-ocrv5-latin", kind = "ocr", engine = "onnxruntime",
        label = "Baidu PaddleOCR PP-OCRv5 Latin — 14 MB, Slovak/Czech/English",
        files = listOf(
            ModelFile("det.onnx",
                "https://huggingface.co/webnn/PP-OCRv5-ONNX/resolve/006b4419a415072fbb16a1d7d0d8548f789a8fae/ch_PP-OCRv5_det.onnx", 5, "d7fe3ea74652890722c0f4d02458b7261d9f5ae6c92904d05707c9eb155c7924"),
            ModelFile("rec.onnx",
                "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/89d3a50e2c27e2e7cceeab0e944c25c807d5db4f/inference.onnx", 8, "7888113072263cb471b93f66dd5e2ad70548dc526fa1ace760d0d973dd121498"),
            ModelFile("dict.txt",
                "https://huggingface.co/qefro/pp-OCRv5-6-ncnn/resolve/aa770c1e01b22010522bfaebe3f9bc4d239984fc/ppocr_keys_latin.txt", 1, "c7677f6a3e7ed4ba3f7104fd5304421d3c659e3569e732994dc0efadd529278d"),
        ),
        note = "Baidu PaddleOCR PP-OCRv5 detection + Latin recognition (Slovak, Czech, English, German, ...). " +
               "Tiny footprint: runs on any phone with ~1 GB free RAM, fast (~1-3 s per page).",
    ),
    ModelAsset(
        id = "pp-ocrv5-cyrillic", kind = "ocr", engine = "onnxruntime",
        label = "Baidu PaddleOCR PP-OCRv5 Cyrillic — 14 MB, Russian/Ukrainian/Serbian",
        files = listOf(
            ModelFile("det.onnx",
                "https://huggingface.co/webnn/PP-OCRv5-ONNX/resolve/006b4419a415072fbb16a1d7d0d8548f789a8fae/ch_PP-OCRv5_det.onnx", 5, "d7fe3ea74652890722c0f4d02458b7261d9f5ae6c92904d05707c9eb155c7924"),
            ModelFile("rec.onnx",
                "https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx/resolve/2cef88145434beb8afa9dd82d77d799eb1ad7b29/inference.onnx", 8, "5371ee1ddaa7983cc62d0818d99e982b6804638c85e4f960d59a574094e172e5"),
            ModelFile("dict.txt",
                "https://huggingface.co/qefro/pp-OCRv5-6-ncnn/resolve/aa770c1e01b22010522bfaebe3f9bc4d239984fc/ppocr_keys_cyrillic.txt", 1, "b8892b531f290101a815387ec072ac5ddaa4cd355cc55d2d07979934a75dd06e"),
        ),
        note = "Baidu PaddleOCR PP-OCRv5 detection + Cyrillic recognition. Lightweight (~14 MB), CPU-friendly.",
    ),
    ModelAsset(
        id = "pp-ocrv5-ch", kind = "ocr", engine = "onnxruntime",
        label = "Baidu PaddleOCR PP-OCRv5 Chinese — 22 MB, Chinese + Latin/digits",
        files = listOf(
            ModelFile("det.onnx",
                "https://huggingface.co/webnn/PP-OCRv5-ONNX/resolve/006b4419a415072fbb16a1d7d0d8548f789a8fae/ch_PP-OCRv5_det.onnx", 5, "d7fe3ea74652890722c0f4d02458b7261d9f5ae6c92904d05707c9eb155c7924"),
            ModelFile("rec.onnx",
                "https://huggingface.co/webnn/PP-OCRv5-ONNX/resolve/006b4419a415072fbb16a1d7d0d8548f789a8fae/ch_PP-OCRv5_rec.onnx", 16, "bf66820f48fa99f779974c4df78e5274a9d8e0458c4137e8c5357e40e2c3faf2"),
            ModelFile("dict.txt",
                "https://huggingface.co/webnn/PP-OCRv5-ONNX/resolve/006b4419a415072fbb16a1d7d0d8548f789a8fae/ch_PP-OCRv5_dict.txt", 1, "d1979e9f794c464c0d2e0b70a7fe14dd978e9dc644c0e71f14158cdf8342af1b"),
        ),
        note = "Baidu PaddleOCR PP-OCRv5 Chinese recognition (18k characters, includes Latin/digits). ~22 MB.",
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
     * Neural text-to-speech voices and zero-shot voice cloning (sherpa-onnx,
     * bundled AAR). Supertonic 3 speaks 31 languages including Slovak/Czech;
     * ZipVoice clones a voice from a short reference clip (English/Chinese).
     */
    private val tts: List<ModelAsset> = listOf(
        ModelAsset(
            id = "supertonic-3-tts", kind = "tts", engine = "sherpa-onnx-tts",
            label = "Supertonic 3 TTS int8 — 148 MB, 10 voices, 31 languages (incl. Slovak)",
            files = listOf(
                ModelFile("sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
                    "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
                    123, "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427"),
            ),
            note = "Neural multilingual TTS with 10 voices (5 female, 5 male). Speaks Slovak, Czech, " +
                   "English, German and 27 more languages. Runs on CPU in ~1 s per sentence.",
        ),
        ModelAsset(
            id = "zipvoice-clone-en", kind = "tts", engine = "sherpa-onnx-tts",
            label = "ZipVoice Distill int8 — 163 MB, voice cloning (EN/ZH)",
            files = listOf(
                ModelFile("sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2",
                    "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2",
                    105, "77219c8b40f4ee8d73a7f902305ff6c1128ef9b54461c41b4ca6ed890b6c2803"),
                ModelFile("vocos_24khz.onnx",
                    "https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models/vocos_24khz.onnx",
                    52, "bcb3b970e384161c4d634f0bb9e999ff1c471b34c9bc0b1049a5014065ed3cc0"),
                ModelFile("lexicon-en-us.txt",
                    "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/lexicon-en-us.txt",
                    6, "8b67ae549a465eee78f92ecb74644ad90c3c58ce65f19c68baf85878a10ef73a"),
            ),
            note = "Zero-shot voice cloning: record or pick a short reference clip, then synthesize " +
                   "English (or Chinese) speech in that voice. A reference transcript gives the best similarity.",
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
        "lcm-sd15-onnx" to ("FP32" to "onnx"),
        "realesrgan-x4plus-ncnn" to ("unknown" to "ncnn"),
        "realesrgan-x4plus-anime-6b" to ("unknown" to "ncnn"),
        "upscayl-standard-4x" to ("unknown" to "ncnn"),
        "upscayl-lite-4x" to ("unknown" to "ncnn"),
        "upscayl-high-fidelity-4x" to ("unknown" to "ncnn"),
        "upscayl-remacri-4x" to ("unknown" to "ncnn"),
        "upscayl-ultramix-balanced-4x" to ("unknown" to "ncnn"),
        "upscayl-ultrasharp-4x" to ("unknown" to "ncnn"),
        "upscayl-digital-art-4x" to ("unknown" to "ncnn"),
        "z-image-turbo-q2-k" to ("Q2_K" to "gguf"),
        "z-image-turbo-q4-k-m" to ("Q4_K_M" to "gguf"),
        "z-image-turbo-q8-0" to ("Q8_0" to "gguf"),
        "pp-ocrv5-latin" to ("FP32" to "onnx"),
        "pp-ocrv5-cyrillic" to ("FP32" to "onnx"),
        "pp-ocrv5-ch" to ("FP32" to "onnx"),
        "deoldify-artistic" to ("unknown" to "onnx"),
        "ddcolor-full" to ("unknown" to "onnx"),
        "ddcolor-artistic" to ("unknown" to "onnx"),
        "supertonic-3-tts" to ("INT8" to "sherpa"),
        "zipvoice-clone-en" to ("INT8" to "sherpa"),
    )

    val assets: List<ModelAsset> =
        (audio + image + upscale + vlm + les + ocr + colorize + tts).map { asset ->
            presentation[asset.id]?.let { (quant, format) ->
                asset.copy(quant = quant, format = format)
            } ?: asset
        }

    val kinds: List<String> = listOf(
        "audio", "image", "upscale", "vlm", "les", "ocr", "colorize", "tts", "custom",
    )

    fun kindLabel(kind: String): String = when (kind) {
        "audio" -> "Transcription (Whisper + Qwen3-ASR)"
        "image" -> "Image generation"
        "upscale" -> "Upscale"
        "vlm" -> "Vision-language (VLM)"
        "les" -> "LLM / VLM (llama.cpp-omni)"
        "ocr" -> "OCR / Text Recognition"
        "colorize" -> "Colorization"
        "tts" -> "Text-to-speech (neural voices)"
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
