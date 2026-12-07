package eu.dracievajko.lenswright

import java.io.File
import org.json.JSONObject

data class CompatibilityRecord(
    val state: String,
    val engine: String,
    val modelId: String,
    val reason: String,
    val elapsedMs: Long,
    val device: String,
    val soc: String,
    val sdk: Int,
    val timestamp: Long,
)

/**
 * Local evidence of which model/engine combination actually worked on this
 * device. Stays on the phone (never uploaded) and is bounded like the other
 * JSONL stores.
 */
class CompatibilityStore(
    private val file: File,
    private val maxRecords: Int = 1000,
) {
    @Synchronized
    fun record(
        state: String,
        engine: String,
        modelId: String,
        reason: String = "",
        elapsedMs: Long = 0,
        device: String = "",
        soc: String = "",
        sdk: Int = 0,
    ): CompatibilityRecord {
        val safeReason = reason
            .replace(Regex("(?i)bearer\\s+[^\\s,;]+"), "Bearer [redacted]")
            .take(300)
        val row = CompatibilityRecord(
            state = state, engine = engine, modelId = modelId, reason = safeReason,
            elapsedMs = elapsedMs, device = device, soc = soc, sdk = sdk,
            timestamp = System.currentTimeMillis(),
        )
        file.parentFile?.mkdirs()
        file.appendText(toJson(row).toString() + "\n", Charsets.UTF_8)
        if (count() > maxRecords) compact()
        return row
    }

    @Synchronized
    fun list(limit: Int = 200): List<CompatibilityRecord> {
        if (!file.isFile) return emptyList()
        return file.readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }
            .mapNotNull { raw ->
                runCatching {
                    val o = JSONObject(raw)
                    CompatibilityRecord(
                        state = o.optString("state"),
                        engine = o.optString("engine"),
                        modelId = o.optString("model_id"),
                        reason = o.optString("reason"),
                        elapsedMs = o.optLong("elapsed_ms"),
                        device = o.optString("device"),
                        soc = o.optString("soc"),
                        sdk = o.optInt("sdk"),
                        timestamp = o.optLong("ts"),
                    )
                }.getOrNull()
            }
            .takeLast(limit.coerceAtLeast(1))
    }

    fun summary(): Map<String, Map<String, Int>> {
        val rows = list(limit = Int.MAX_VALUE)
        fun group(selector: (CompatibilityRecord) -> String) =
            rows.groupingBy(selector).eachCount().toSortedMap()
        return mapOf(
            "by_state" to group { it.state },
            "by_engine" to group { it.engine },
            "by_soc" to group { it.soc },
        )
    }

    private fun count(): Int =
        if (!file.isFile) 0
        else file.readLines(Charsets.UTF_8).count { it.isNotBlank() }

    private fun compact() {
        val kept = list(limit = maxRecords)
        file.writeText(
            kept.joinToString("") { toJson(it).toString() + "\n" }, Charsets.UTF_8)
    }

    private fun toJson(row: CompatibilityRecord): JSONObject = JSONObject()
        .put("state", row.state).put("engine", row.engine).put("model_id", row.modelId)
        .put("reason", row.reason).put("elapsed_ms", row.elapsedMs)
        .put("device", row.device).put("soc", row.soc).put("sdk", row.sdk)
        .put("ts", row.timestamp)
}
