package eu.dracievajko.lenswright

import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Answer of the phone's or the PC's API. Code 0 means nothing answered. */
class Reply(val code: Int, val bytes: ByteArray = ByteArray(0)) {
    val ok get() = code in 200..299
    val text: String by lazy { String(bytes) }
    val json: JSONObject? by lazy { runCatching { JSONObject(text) }.getOrNull() }

    /** What the server says went wrong, or "" when it said nothing. */
    fun problem(): String {
        val body = json ?: return if (ok) "" else "HTTP $code"
        return listOf("error", "reason", "detail", "message")
            .map { body.optString(it) }.filter { it.isNotBlank() }.distinct()
            .joinToString(" · ").take(400).ifEmpty { if (ok) "" else "HTTP $code" }
    }
}

/** The screens' HTTP client. Blocking: call it from Dispatchers.IO. */
object ApiClient {
    const val PHONE = "http://127.0.0.1:8101"
    private const val LONG_MS = 1_200_000

    /** Where jobs go. In auto mode the phone's server tries the PC first and falls back itself. */
    fun base(): String =
        AppConfig.activeBaseUrl().takeIf { AppConfig.connectionMode == "remote" && it.isNotBlank() } ?: PHONE

    fun get(url: String, timeoutMs: Int = 5000, quiet: Boolean = false): Reply =
        call("GET", url, timeoutMs, quiet) {}

    fun post(url: String, body: JSONObject, timeoutMs: Int = LONG_MS): Reply = call("POST", url, timeoutMs, false) {
        it.setRequestProperty("Content-Type", "application/json")
        it.doOutput = true
        it.outputStream.use { out -> out.write(body.toString().toByteArray()) }
    }

    /** Multipart upload that streams the file, so its size is not limited by memory. */
    fun upload(url: String, fields: Map<String, String>, fileName: String, mime: String, open: () -> InputStream?): Reply =
        call("POST", url, LONG_MS, false) { conn ->
            val boundary = "----Lenswright" + java.util.UUID.randomUUID()
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setChunkedStreamingMode(64 * 1024)
            conn.doOutput = true
            conn.outputStream.buffered().use { out ->
                fun line(value: String) = out.write("$value\r\n".toByteArray())
                for ((name, value) in fields) {
                    line("--$boundary")
                    line("Content-Disposition: form-data; name=\"$name\"")
                    line("")
                    line(value)
                }
                line("--$boundary")
                line("Content-Disposition: form-data; name=\"file\"; filename=\"${headerSafe(fileName)}\"")
                line("Content-Type: $mime")
                line("")
                (open() ?: throw java.io.IOException("cannot open the file")).use { it.copyTo(out) }
                line("")
                line("--$boundary--")
            }
        }

    /** A file name comes from another app; quotes and line breaks would end the header early. */
    fun headerSafe(name: String): String = name.map { if (it < ' ' || it == '"' || it == '\\') '_' else it }.joinToString("")

    private fun call(method: String, url: String, readMs: Int, quiet: Boolean, send: (HttpURLConnection) -> Unit): Reply {
        val path = url.substringAfter("://").substringAfter('/', "")
        val started = System.currentTimeMillis()
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = minOf(readMs, 10_000)
                conn.readTimeout = readMs
                conn.instanceFollowRedirects = false
                AppConfig.tokenFor(url).takeIf { it.isNotBlank() }
                    ?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
                send(conn)
                val code = conn.responseCode
                val bytes = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() }
                val reply = Reply(code, bytes ?: ByteArray(0))
                if (!quiet || !reply.ok) log(if (reply.ok) ConsoleLogger.Level.INFO else ConsoleLogger.Level.ERROR,
                    "$method /$path → $code in ${System.currentTimeMillis() - started} ms" +
                        (if (reply.ok) "" else ": ${reply.problem()}"))
                reply
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            if (!quiet) log(ConsoleLogger.Level.ERROR, "$method /$path failed: ${e.message}")
            Reply(0)
        }
    }

    private fun log(level: ConsoleLogger.Level, message: String) { ConsoleLogger.log(level, "http", message) }
}
