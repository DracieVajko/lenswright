package eu.dracievajko.lenswright

import java.net.URI

/**
 * CSRF guard for the LAN API.
 *
 * CORS stops a web page from *reading* responses, not from sending a form POST
 * or opening a WebSocket to the phone. Browsers attach `Origin` to those
 * requests; native clients (curl, the PC, the app itself) send none. Unsafe
 * methods are therefore rejected when a browser Origin is present and does not
 * match the request Host.
 */
object OriginGuard {
    private val UNSAFE = setOf("POST", "PUT", "PATCH", "DELETE")

    fun isUnsafe(method: String): Boolean = method.uppercase() in UNSAFE

    /**
     * Whether [origin] may act on this server. An empty Origin is a native
     * client and is allowed; the literal `null` origin (sandboxed iframe,
     * file:// page) never is. [extra] holds explicitly allowed CORS origins.
     */
    fun allowed(origin: String?, host: String?, extra: Set<String> = emptySet()): Boolean {
        if (origin.isNullOrBlank()) return true
        val normalized = origin.trim().trimEnd('/')
        if (normalized.equals("null", ignoreCase = true)) return false
        if (normalized in extra) return true
        val uri = try {
            URI(normalized)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val authority = uri.rawAuthority ?: return false
        return !host.isNullOrBlank() && authority.equals(host.trim(), ignoreCase = true)
    }
}
