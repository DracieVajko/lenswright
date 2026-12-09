package eu.dracievajko.lenswright

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure decisions for importing a model file from local storage: safe ids,
 * safe file names and the `.READY` manifest shape the downloader already
 * understands.
 */
object LocalImportPlan {
    data class LocalFile(val relativePath: String, val size: Long)

    fun modelId(name: String, existing: Set<String>): String {
        val base = name.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("^[._]+"), "")
            .take(64)
            .ifBlank { "model" }
        if (base !in existing) return base
        var n = 2
        while ("${base}_$n" in existing) n++
        return "${base}_$n"
    }

    fun fileName(raw: String): String {
        val last = raw.replace('\\', '/').substringAfterLast('/')
        val clean = last.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("^[._]+"), "")
            .take(128)
        return clean.ifBlank { "model.bin" }
    }

    /** Pick the runtime from the declared kind and the file extension. */
    fun engineFor(kind: String, fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (kind.trim().lowercase()) {
            "image", "image_generation", "diffusion" -> when (ext) {
                "gguf", "safetensors", "ckpt", "pt" -> "stable-diffusion.cpp"
                "onnx" -> "onnxruntime"
                else -> "stable-diffusion.cpp"
            }
            "upscale", "upscaling_restoration" -> "vulkan-ncnn"
            "audio", "transcription" -> "whisper.cpp"
            "ocr" -> "litertlm"
            "vlm", "vision_language" -> "llama.cpp"
            "colorize", "colorization" -> "onnxruntime"
            else -> "custom"
        }
    }

    fun manifest(
        id: String,
        kind: String,
        engine: String,
        files: List<LocalFile>,
        shas: Map<String, String>,
    ): String {
        val arr = JSONArray()
        files.forEach { f ->
            arr.put(JSONObject()
                .put("path", f.relativePath)
                .put("size", f.size)
                .put("sha256", shas[f.relativePath] ?: ""))
        }
        return JSONObject()
            .put("id", id)
            .put("kind", kind)
            .put("engine", engine)
            .put("files", arr)
            .put("imported_at", System.currentTimeMillis())
            .toString(2)
    }
}
