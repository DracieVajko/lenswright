package eu.dracievajko.lenswright

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blender is a desktop application, so the Android server cannot run it.
 * When a PC server is configured, these calls are proxied there; otherwise
 * the API answers an honest 503.
 */
object BlenderProxy {
    /** Normalised PC base URL, or null when no PC server is configured. */
    fun target(baseUrl: String): String? {
        val base = baseUrl.trim().trimEnd('/')
        return base.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    suspend fun forward(
        baseUrl: String,
        method: String,
        path: String,
        body: String? = null,
        timeoutMs: Int = 120_000,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val base = target(baseUrl) ?: return@withContext 0 to ""
        val conn = URL(base + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 5_000
        conn.readTimeout = timeoutMs
        conn.instanceFollowRedirects = false
        val token = AppConfig.tokenFor(base)
        if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                val out = conn.outputStream
                out.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }
}
