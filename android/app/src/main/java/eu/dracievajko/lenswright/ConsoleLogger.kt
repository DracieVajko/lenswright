package eu.dracievajko.lenswright

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    private val bearer = Regex("(?i)bearer\\s+[^\\s,;]+")
    private val secret = Regex("(?i)(api[_-]?key|token)\\s*[=:]\\s*[^\\s,;]+")

    fun setSink(next: (Entry) -> Unit) {
        sink = next
    }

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
        return entry
    }

    fun entries(): List<Entry> = synchronized(history) { history.toList() }

    fun clear() {
        synchronized(history) { history.clear() }
    }

    private fun redact(value: String): String =
        value.replace(bearer, "Bearer [redacted]")
            .replace(secret) { "${it.groupValues[1]}=[redacted]" }
}
