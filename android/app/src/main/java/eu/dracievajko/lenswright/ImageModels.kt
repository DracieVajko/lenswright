package eu.dracievajko.lenswright

/**
 * Decides whether an installed asset can be used by the Generate screen.
 *
 * Catalogue assets declare `kind = "image"`. A model the user added by URL or
 * copied over from the PC often arrives as `kind = "custom"` or as an orphan
 * manifest, even when it is a perfectly usable SD checkpoint. Hiding those
 * from the image tool was the reason downloaded models "disappeared" after a
 * successful install.
 */
object ImageModels {
    private val excludedKinds = setOf(
        "audio", "upscale", "vlm", "les", "ocr", "colorize",
    )

    private val weightExtensions = setOf(
        "gguf", "safetensors", "ckpt", "pt", "pth", "onnx",
    )

    fun isImageCapable(asset: ModelAsset): Boolean {
        if (asset.kind == "image") return true
        if (asset.kind in excludedKinds) return false
        val engine = asset.engine.lowercase().trim()
        if (engine.contains("stable-diffusion") || engine.contains("diffusion") ||
            engine == "sd.cpp" || engine == "sdcpp") {
            return true
        }
        if (engine == "onnxruntime") {
            // ONNX Runtime is also used for upscale/colorize; those kinds are
            // excluded above, so an ONNX asset here is a diffusion UNet or a
            // single-file checkpoint.
            return asset.files.any { weightExtensions.contains(extensionOf(it.path)) }
        }
        return asset.files.any { weightExtensions.contains(extensionOf(it.path)) }
    }

    private fun extensionOf(path: String): String =
        path.substringAfterLast('.', "").lowercase().trim()
}
