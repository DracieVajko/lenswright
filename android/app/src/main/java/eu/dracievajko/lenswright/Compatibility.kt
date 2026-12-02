package eu.dracievajko.lenswright

/**
 * Conservative model/device compatibility for Android.
 *
 * The curated catalogue is metadata, not an install manifest. Unknown memory
 * or an unmapped runtime never becomes SAFE. `validated` stays false until a
 * real inference run on this device is recorded.
 */
object Compatibility {
    const val SAFE = "SAFE"
    const val SAFE_REDUCED = "SAFE_REDUCED"
    const val TOO_SMALL_OR_INEFFICIENT = "TOO_SMALL_OR_INEFFICIENT"
    const val UNSUPPORTED_BACKEND = "UNSUPPORTED_BACKEND"
    const val UNSUPPORTED_OPERATORS = "UNSUPPORTED_OPERATORS"
    const val UNKNOWN_REQUIREMENTS = "UNKNOWN_REQUIREMENTS"
    const val UNSAFE_MEMORY = "UNSAFE_MEMORY"
    const val INSUFFICIENT_DISK = "INSUFFICIENT_DISK"
    const val TEMPORARILY_BLOCKED = "TEMPORARILY_BLOCKED"
    const val UNSTABLE = "UNSTABLE"

    private val RANK = listOf(
        SAFE, SAFE_REDUCED, TOO_SMALL_OR_INEFFICIENT, UNKNOWN_REQUIREMENTS,
        UNSUPPORTED_OPERATORS, UNSUPPORTED_BACKEND, INSUFFICIENT_DISK,
        UNSAFE_MEMORY, TEMPORARILY_BLOCKED, UNSTABLE,
    )

    /** Prose runtime strings in the catalogue map to runtime inventory ids. */
    fun runtimeIdFor(runtime: String): String? {
        val text = runtime.lowercase()
        return when {
            text.contains("whisper.cpp") -> "whisper.cpp"
            text.contains("ncnn") -> "ncnn"
            text.contains("litert") -> "litert"
            text.contains("ml kit") -> "mlkit"
            text.contains("onnx") -> "onnxruntime"
            text.contains("llama.cpp") -> "llama.cpp"
            text.contains("stable-diffusion.cpp") -> "stable-diffusion.cpp"
            text.contains("pytorch") || text.contains("transformers") -> null
            else -> null
        }
    }

    fun evaluate(
        model: CatalogueModel,
        profile: Map<String, Any?>,
        runtimes: List<Map<String, Any?>> = runtimeRows(profile),
    ): Map<String, Any?> {
        var status = SAFE
        val evidence = ArrayList<String>()
        val warnings = ArrayList<String>()

        fun worse(candidate: String) {
            if (RANK.indexOf(candidate) > RANK.indexOf(status)) status = candidate
        }

        val available = nestedDouble(profile, "memory", "available_gb")
        val total = nestedDouble(profile, "memory", "total_gb")
        val required = model.freeRamTargetGb
        val reserve = if (available != null && available >= 8.0) 2.0 else 1.0

        if (required == null) {
            worse(UNKNOWN_REQUIREMENTS)
            warnings.add("free-RAM target is unknown")
        } else if (available == null) {
            worse(UNKNOWN_REQUIREMENTS)
            warnings.add("available RAM could not be measured")
        } else if (available < required + reserve) {
            worse(UNSAFE_MEMORY)
            evidence.add(
                "available RAM ${fmt(available)} GB < required ${fmt(required)} GB + " +
                    "${fmt(reserve)} GB reserve",
            )
        } else {
            evidence.add("RAM headroom ${fmt(available - required - reserve)} GB")
        }

        val classFloor = totalRamFloorGb(model.totalRamClass)
        if (classFloor != null && total != null && total < classFloor) {
            worse(TOO_SMALL_OR_INEFFICIENT)
            warnings.add("device RAM is below the catalogue's ${model.totalRamClass} class")
        }

        val runtimeId = runtimeIdFor(model.runtime)
        if (runtimeId == null) {
            worse(UNKNOWN_REQUIREMENTS)
            warnings.add("runtime mapping is not available for: ${model.runtime}")
        } else {
            val row = runtimes.firstOrNull { it["runtime_id"] == runtimeId }
            if (row == null || row["installed"] != true) {
                worse(UNSUPPORTED_BACKEND)
                evidence.add("runtime $runtimeId is not installed")
            } else {
                evidence.add("runtime $runtimeId installed")
            }
        }

        val freeDisk = nestedDouble(profile, "storage", "free_gb")
        val download = model.downloadGb
        if (download != null && freeDisk != null) {
            if (download + 0.5 > freeDisk) {
                worse(INSUFFICIENT_DISK)
                evidence.add("download ${fmt(download)} GB > ${fmt(freeDisk)} GB free")
            }
        } else if (download != null) {
            warnings.add("free disk space could not be measured")
        }

        val thermal = nestedInt(profile, "thermal", "status")
        if (thermal != null && thermal >= 3) {
            worse(TEMPORARILY_BLOCKED)
            evidence.add("thermal status $thermal blocks a heavy run")
        }

        return linkedMapOf(
            "model_id" to model.id,
            "name" to model.name,
            "platform" to model.platform,
            "status" to status,
            "runtime_id" to runtimeId,
            "runtime" to model.runtime,
            "backend" to null,
            "evidence" to evidence,
            "warnings" to warnings,
            "requirements" to linkedMapOf(
                "free_ram_target_gb" to required,
                "total_ram_class" to model.totalRamClass,
                "download_gb" to download,
            ),
            "measured" to linkedMapOf(
                "available_ram_gb" to available,
                "total_ram_gb" to total,
                "free_disk_gb" to freeDisk,
                "thermal_status" to thermal,
            ),
            "validated" to false,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun runtimeRows(profile: Map<String, Any?>): List<Map<String, Any?>> =
        (profile["runtimes"] as? List<Map<String, Any?>>) ?: emptyList()

    @Suppress("UNCHECKED_CAST")
    private fun nested(profile: Map<String, Any?>, key: String): Map<String, Any?>? =
        profile[key] as? Map<String, Any?>

    private fun nestedDouble(profile: Map<String, Any?>, key: String, field: String): Double? =
        (nested(profile, key)?.get(field) as? Number)?.toDouble()

    private fun nestedInt(profile: Map<String, Any?>, key: String, field: String): Int? =
        (nested(profile, key)?.get(field) as? Number)?.toInt()

    /** "8–16 GB" -> 8.0; "4 GB+" -> 4.0; "12-16 GB" -> 12.0. */
    fun totalRamFloorGb(ramClass: String): Double? {
        val match = Regex("(\\d+(?:\\.\\d+)?)").find(ramClass) ?: return null
        return match.groupValues[1].toDoubleOrNull()
    }

    private fun fmt(value: Double): String =
        String.format(java.util.Locale.US, "%.1f", value)
}
