package eu.dracievajko.lenswright

import java.io.File
import org.json.JSONObject

data class JobRecord(
    val id: String,
    val kind: String,
    val state: String,
    val percent: Int,
    val message: String,
    val error: String,
    val startedAt: Long,
    val finishedAt: Long,
)

/**
 * Bounded, append-only job history in JSON lines. An app restart keeps the
 * history and turns jobs that were `running` into `interrupted`, so the UI can
 * never show a dead job as still running.
 */
class JobStore(
    private val file: File,
    private val maxRecords: Int = 500,
) {
    @Synchronized
    fun start(id: String, kind: String, total: Int = 0) {
        write(JSONObject()
            .put("id", id).put("kind", kind).put("state", "running")
            .put("percent", 0).put("message", "").put("error", "")
            .put("started", System.currentTimeMillis()).put("finished", 0)
            .put("total", total).put("done", 0))
    }

    @Synchronized
    fun update(id: String, done: Long? = null, total: Int? = null, message: String? = null) {
        val current = get(id) ?: return
        val percent = if (total != null && total > 0 && done != null) {
            ((done * 100) / total).toInt().coerceIn(0, 100)
        } else current.percent
        write(JSONObject()
            .put("id", id).put("kind", current.kind).put("state", current.state)
            .put("percent", percent).put("message", message ?: current.message)
            .put("error", current.error).put("started", current.startedAt)
            .put("finished", current.finishedAt))
    }

    @Synchronized
    fun finish(id: String, state: String = "done", error: String = "") {
        val current = get(id) ?: return
        write(JSONObject()
            .put("id", id).put("kind", current.kind).put("state", state)
            .put("percent", if (state == "done") 100 else current.percent)
            .put("message", current.message).put("error", error.take(300))
            .put("started", current.startedAt).put("finished", System.currentTimeMillis()))
    }

    /** Flip every still-running job to interrupted; returns how many changed. */
    @Synchronized
    fun markInterrupted(): Int {
        val running = list().filter { it.state == "running" }
        running.forEach { finish(it.id, state = "interrupted", error = "process restarted") }
        return running.size
    }

    @Synchronized
    fun list(limit: Int = 100): List<JobRecord> {
        if (!file.isFile) return emptyList()
        val latest = LinkedHashMap<String, JobRecord>()
        file.forEachLine { raw ->
            if (raw.isBlank()) return@forEachLine
            runCatching { JSONObject(raw) }.getOrNull()?.let { o ->
                val id = o.optString("id")
                if (id.isNotBlank()) latest[id] = JobRecord(
                    id = id,
                    kind = o.optString("kind"),
                    state = o.optString("state", "unknown"),
                    percent = o.optInt("percent"),
                    message = o.optString("message"),
                    error = o.optString("error"),
                    startedAt = o.optLong("started"),
                    finishedAt = o.optLong("finished"),
                )
            }
        }
        return latest.values.sortedBy { it.startedAt }.takeLast(limit.coerceAtLeast(1))
    }

    @Synchronized
    fun get(id: String): JobRecord? = list(limit = Int.MAX_VALUE).firstOrNull { it.id == id }

    private fun write(row: JSONObject) {
        file.parentFile?.mkdirs()
        file.appendText(row.toString() + "\n", Charsets.UTF_8)
        if (list(limit = Int.MAX_VALUE).size > maxRecords) compact()
    }

    private fun compact() {
        val kept = list(limit = maxRecords)
        file.writeText(
            kept.joinToString("") { record ->
                JSONObject()
                    .put("id", record.id).put("kind", record.kind).put("state", record.state)
                    .put("percent", record.percent).put("message", record.message)
                    .put("error", record.error).put("started", record.startedAt)
                    .put("finished", record.finishedAt)
                    .toString() + "\n"
            },
            Charsets.UTF_8,
        )
    }
}
