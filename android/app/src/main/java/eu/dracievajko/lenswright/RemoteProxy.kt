package eu.dracievajko.lenswright

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.headers
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.readBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.uri
import io.ktor.server.response.respondBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.util.Log
import java.io.ByteArrayOutputStream

/**
 * Forwards requests to a remote PC server when the app is in remote mode.
 * Used when AppConfig.connectionMode is "remote" or "auto" (fallback).
 */
object RemoteProxy {
    enum class ForwardStatus { NOT_CONFIGURED, FORWARDED, FAILED }

    data class ForwardOutcome(val status: ForwardStatus, val error: String? = null)

    private const val TAG = "RemoteProxy"

    /** The body is buffered in memory before it is sent on. */
    private const val MAX_BODY_BYTES = 128L * 1024 * 1024

    /** Hop-by-hop headers, plus credentials that belong to the phone, not to the PC. */
    private val DROPPED_HEADERS = listOf(
        HttpHeaders.Host, HttpHeaders.ContentLength, HttpHeaders.Connection, HttpHeaders.TransferEncoding,
        HttpHeaders.Authorization, HttpHeaders.Cookie, HttpHeaders.Origin, "Referer",
    )

    private val client = HttpClient(OkHttp) {
        engine {
            config {
                followRedirects(false)
            }
        }
    }

    fun isRemoteMode(): Boolean =
        AppConfig.connectionMode == "remote" && AppConfig.activeBaseUrl().isNotBlank()

    fun isAutoMode(): Boolean =
        AppConfig.connectionMode == "auto" && AppConfig.activeBaseUrl().isNotBlank()

    /**
     * Status, settings and live sessions always describe this phone. In
     * particular the watchdog asks /healthz: forwarding it restarted the phone
     * server every two minutes whenever the PC was off.
     */
    private val LOCAL_ONLY = setOf("/", "/health", "/healthz", "/v1/settings", "/v1/doctor", "/v1/device/profile")

    fun isLocalOnly(path: String): Boolean =
        path in LOCAL_ONLY || path.startsWith("/v1/live/") || path.startsWith("/v1/realtime")

    fun shouldForward(path: String): Boolean = !isLocalOnly(path) && (isRemoteMode() || isAutoMode())

    @Volatile private var probedUrl = ""
    @Volatile private var probedAt = 0L
    @Volatile private var probedOk = false

    /**
     * Auto mode asks first whether the PC answers. The request body can be read
     * only once, so finding out half-way through would leave nothing for the
     * fallback on the phone.
     */
    private suspend fun pcReachable(base: String): Boolean {
        val now = System.currentTimeMillis()
        if (probedUrl == base && now - probedAt < 10_000) return probedOk
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val conn = java.net.URL("$base/healthz").openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 1500
                conn.readTimeout = 1500
                conn.instanceFollowRedirects = false
                try { conn.responseCode in 200..299 } finally { conn.disconnect() }
            }.getOrDefault(false)
        }
        probedUrl = base; probedAt = now; probedOk = ok
        return ok
    }

    /** Read all bytes from a ByteReadChannel. */
    private suspend fun readAllBytes(channel: io.ktor.utils.io.ByteReadChannel): ByteArray {
        val buffer = ByteArrayOutputStream()
        val buf = java.nio.ByteBuffer.allocate(8192)
        while (true) {
            val read = channel.readAvailable(buf)
            if (read == -1) break
            if (buffer.size() > MAX_BODY_BYTES) throw RequestTooLarge(MAX_BODY_BYTES)
            if (read > 0) {
                buf.flip()
                val bytes = ByteArray(read)
                buf.get(bytes)
                buffer.write(bytes)
                buf.clear()
            }
        }
        return buffer.toByteArray()
    }

    /** Forward a request to the remote PC server. */
    suspend fun forward(call: ApplicationCall): ForwardOutcome {
        val host = AppConfig.activeBaseUrl()
        if (host.isBlank()) return ForwardOutcome(ForwardStatus.NOT_CONFIGURED)
        if (!host.startsWith("http://") && !host.startsWith("https://")) {
            return ForwardOutcome(
                ForwardStatus.FAILED,
                "remote host must start with http:// or https://",
            )
        }
        if (isAutoMode() && !pcReachable(host)) {
            return ForwardOutcome(ForwardStatus.FAILED, "PC is not reachable")
        }
        val url = host + call.request.uri
        return try {
            val method = call.request.httpMethod
            val reqHeaders = call.request.headers
            val body = if (method == HttpMethod.Get || method == HttpMethod.Delete) {
                null
            } else {
                readAllBytes(call.request.receiveChannel())
            }

            val resp: HttpResponse = withContext(Dispatchers.IO) {
                client.request(url) {
                    this.method = method
                    headers {
                        reqHeaders.forEach { key, values ->
                            if (DROPPED_HEADERS.any { it.equals(key, ignoreCase = true) }) return@forEach
                            values.forEach { v -> append(key, v) }
                        }
                        val pcToken = AppConfig.tokenFor(host)
                        if (pcToken.isNotBlank()) append(HttpHeaders.Authorization, "Bearer $pcToken")
                    }
                    if (body != null && body.isNotEmpty()) {
                        setBody(body)
                    }
                }
            }

            val respBytes = resp.readBytes()
            val contentType = resp.headers[HttpHeaders.ContentType]
            call.respondBytes(respBytes, contentType = contentType?.let {
                ContentType.parse(it)
            }, status = resp.status)
            ForwardOutcome(ForwardStatus.FORWARDED)
        } catch (e: RequestTooLarge) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "forward failed: ${e.message}", e)
            ForwardOutcome(
                ForwardStatus.FAILED,
                e.message ?: e.javaClass.simpleName,
            )
        }
    }
}
