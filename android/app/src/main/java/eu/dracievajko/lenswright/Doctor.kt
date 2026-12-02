package eu.dracievajko.lenswright

/**
 * Read-only Android diagnostics. Nothing is repaired, downloaded or loaded.
 * A missing measurement is WARNING or NOT_CHECKED, never PASS.
 */
object Doctor {
    const val PASS = "PASS"
    const val WARNING = "WARNING"
    const val FAIL = "FAIL"
    const val NOT_CHECKED = "NOT_CHECKED"
    const val NOT_APPLICABLE = "NOT_APPLICABLE"
    val STATUSES = listOf(PASS, WARNING, FAIL, NOT_CHECKED, NOT_APPLICABLE)

    fun run(
        profile: Map<String, Any?>,
        catalogueCount: Int,
        installedModels: List<String>,
        runtimes: List<Map<String, Any?>> = runtimeRows(profile),
    ): Map<String, Any?> {
        val checks = ArrayList<Map<String, Any?>>()
        checks.add(check("device_profile", "Device profile", profileStatus(profile),
            profileEvidence(profile)))
        checks.add(memoryCheck(profile))
        checks.add(storageCheck(profile))
        checks.add(thermalCheck(profile))
        checks.add(runtimeCheck(runtimes))
        checks.add(if (catalogueCount > 0) {
            check("catalogue", "Curated catalogue", PASS,
                listOf("$catalogueCount Android catalogue records"))
        } else {
            check("catalogue", "Curated catalogue", FAIL,
                listOf("catalogue asset is empty or unreadable"))
        })
        checks.add(if (installedModels.isEmpty()) {
            check("models", "Installed models", NOT_APPLICABLE,
                listOf("no model is installed; models are optional"))
        } else {
            check("models", "Installed models", PASS,
                listOf("${installedModels.size} model(s) installed"),
                details = mapOf("models" to installedModels))
        })
        checks.add(check("image_pipeline", "Image pipeline", NOT_CHECKED,
            listOf("requires a real model run on this device")))

        val counts = STATUSES.associateWith { status ->
            checks.count { it["status"] == status }
        }
        val overall = when {
            counts[FAIL]!! > 0 -> FAIL
            counts[WARNING]!! > 0 -> WARNING
            else -> PASS
        }
        return linkedMapOf(
            "overall" to overall,
            "counts" to counts,
            "checks" to checks,
            "note" to "read-only; no model was loaded",
        )
    }

    private fun profileStatus(profile: Map<String, Any?>): String {
        val ram = nestedDouble(profile, "memory", "total_gb")
        val abi = (nested(profile, "cpu")?.get("architecture") as? String)
        return if (ram == null || abi.isNullOrBlank()) WARNING else PASS
    }

    private fun profileEvidence(profile: Map<String, Any?>): List<String> {
        val evidence = ArrayList<String>()
        val ram = nestedDouble(profile, "memory", "total_gb")
        val abi = (nested(profile, "cpu")?.get("architecture") as? String)
        evidence.add(if (ram == null) "total RAM is unknown" else "total RAM $ram GB")
        evidence.add(if (abi.isNullOrBlank()) "ABI is unknown" else "ABI $abi")
        return evidence
    }

    private fun memoryCheck(profile: Map<String, Any?>): Map<String, Any?> {
        val available = nestedDouble(profile, "memory", "available_gb")
        return when {
            available == null -> check("memory", "Available memory", WARNING,
                listOf("available RAM could not be measured"))
            available < 0.5 -> check("memory", "Available memory", FAIL,
                listOf("$available GB available; the app cannot load a model"))
            available < 1.5 -> check("memory", "Available memory", WARNING,
                listOf("$available GB available; close other apps"))
            else -> check("memory", "Available memory", PASS,
                listOf("$available GB available"))
        }
    }

    private fun storageCheck(profile: Map<String, Any?>): Map<String, Any?> {
        val free = nestedDouble(profile, "storage", "free_gb")
        return when {
            free == null -> check("storage", "Free storage", WARNING,
                listOf("free storage could not be measured"))
            free < 0.5 -> check("storage", "Free storage", FAIL,
                listOf("$free GB free; downloads cannot fit"))
            free < 2.0 -> check("storage", "Free storage", WARNING,
                listOf("$free GB free; large model downloads may not fit"))
            else -> check("storage", "Free storage", PASS, listOf("$free GB free"))
        }
    }

    private fun thermalCheck(profile: Map<String, Any?>): Map<String, Any?> {
        val status = (nested(profile, "thermal")?.get("status") as? Number)?.toInt()
        return when {
            status == null -> check("thermal", "Thermal state", NOT_APPLICABLE,
                listOf("thermal status is not exposed on this Android version"))
            status >= 3 -> check("thermal", "Thermal state", WARNING,
                listOf("thermal status $status blocks heavy sustained inference"))
            else -> check("thermal", "Thermal state", PASS,
                listOf("thermal status $status"))
        }
    }

    private fun runtimeCheck(runtimes: List<Map<String, Any?>>): Map<String, Any?> {
        val installed = runtimes.filter { it["installed"] == true }
            .mapNotNull { it["runtime_id"] as? String }
        return if (installed.isEmpty()) {
            check("runtimes", "Runtime inventory", WARNING,
                listOf("no optional runtime is installed"))
        } else {
            check("runtimes", "Runtime inventory", PASS,
                listOf("installed: ${installed.joinToString(", ")}"),
                details = mapOf("installed" to installed))
        }
    }

    private fun check(
        id: String,
        label: String,
        status: String,
        evidence: List<String>,
        details: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> {
        require(status in STATUSES) { "unknown doctor status: $status" }
        return linkedMapOf<String, Any?>(
            "id" to id,
            "label" to label,
            "status" to status,
            "evidence" to evidence,
        ).apply { putAll(details) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun runtimeRows(profile: Map<String, Any?>): List<Map<String, Any?>> =
        (profile["runtimes"] as? List<Map<String, Any?>>) ?: emptyList()

    @Suppress("UNCHECKED_CAST")
    private fun nested(profile: Map<String, Any?>, key: String): Map<String, Any?>? =
        profile[key] as? Map<String, Any?>

    private fun nestedDouble(profile: Map<String, Any?>, key: String, field: String): Double? =
        (nested(profile, key)?.get(field) as? Number)?.toDouble()
}
