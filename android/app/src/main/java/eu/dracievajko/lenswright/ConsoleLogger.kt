package eu.dracievajko.lenswright

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

/**
 * App-wide debug console. Every entry is kept in a bounded in-memory history,
 * mirrored to Logcat when available, and optionally forwarded to a UI sink.
 */
object ConsoleLogger {
    enum class Level { BTN, INFO, SUCCESS, WARN, ERROR }

    data class Entry(
        val ts: String,
        val level: Level,
        val action: String,
        val message: String,
    )

    private const val MAX_ENTRIES = 500
    private const val TAG = "Lenswright"
    private val history = ArrayDeque<Entry>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private var sink: (Entry) -> Unit = {}
    private var store: FileConsoleStore? = null

    private val bearer = Regex("(?i)bearer\\s+[^\\s,;]+")
    private val secret = Regex("(?i)(api[_-]?key|token)\\s*[=:]\\s*[^\\s,;]+")

    fun setSink(next: (Entry) -> Unit) {
        sink = next
    }

    /** Attach the on-disk store; existing entries are kept. */
    fun setStore(next: FileConsoleStore?) {
        store = next
    }

    fun recent(limit: Int = 300): List<String> = store?.read(limit) ?: emptyList()

    fun log(level: Level, action: String, message: String): Entry {
        val safe = redact(message)
        val entry = Entry(
            ts = timeFormat.format(Date()),
            level = level,
            action = action.ifBlank { "app" },
            message = safe,
        )
        synchronized(history) {
            history.addLast(entry)
            while (history.size > MAX_ENTRIES) history.removeFirst()
        }
        try {
            when (level) {
                Level.ERROR -> Log.e(TAG, "[${entry.action}] ${entry.message}")
                Level.WARN -> Log.w(TAG, "[${entry.action}] ${entry.message}")
                else -> Log.i(TAG, "[${entry.level}] [${entry.action}] ${entry.message}")
            }
        } catch (_: Throwable) {
            // Local JVM tests do not provide android.util.Log.
        }
        try {
            sink(entry)
        } catch (_: Throwable) {
            // A broken UI sink must never break the operation being logged.
        }
        try {
            store?.append(entry)
        } catch (_: Throwable) {
            // A full or unwritable disk must never break the operation.
        }
        return entry
    }

    fun entries(): List<Entry> = synchronized(history) { history.toList() }

    fun clear() {
        synchronized(history) { history.clear() }
        try {
            store?.clear()
        } catch (_: Throwable) {
            // Clearing the UI must still work if the file cannot be written.
        }
    }

    private fun redact(value: String): String =
        value.replace(bearer, "Bearer [redacted]")
            .replace(secret) { "${it.groupValues[1]}=[redacted]" }
}

/**
 * Bounded JSON-lines console history on disk, so a reload or reconnect keeps
 * what happened. Trims only when the file grows past a size threshold.
 */
class FileConsoleStore(
    private val file: File,
    private val maxLines: Int = 5000,
    private val trimAtBytes: Long = 2L * 1024 * 1024,
) {
    private var lines: Int =
        if (file.isFile) file.readLines(Charsets.UTF_8).count { it.isNotBlank() } else 0

    @Synchronized
    fun append(entry: ConsoleLogger.Entry) {
        file.parentFile?.mkdirs()
        val row = JSONObject()
            .put("ts", entry.ts)
            .put("level", entry.level.name)
            .put("action", entry.action)
            .put("message", entry.message)
        file.appendText(row.toString() + "\n", Charsets.UTF_8)
        lines += 1
        if (lines > maxLines || file.length() > trimAtBytes) trim()
    }

    fun read(limit: Int = 500): List<String> {
        if (!file.isFile) return emptyList()
        val lines = file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        return lines.takeLast(limit.coerceAtLeast(1)).mapNotNull { raw ->
            runCatching {
                val o = JSONObject(raw)
                "${o.optString("ts")} ${o.optString("level")} " +
                    "${o.optString("action")}: ${o.optString("message")}"
            }.getOrNull()
        }
    }

    @Synchronized
    fun clear() {
        file.parentFile?.mkdirs()
        file.writeText("", Charsets.UTF_8)
        lines = 0
    }

    private fun trim() {
        val kept = file.readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }
            .takeLast(maxLines)
        file.writeText(kept.joinToString("\n") + if (kept.isEmpty()) "" else "\n", Charsets.UTF_8)
        lines = kept.size
    }
}
