package eu.dracievajko.lenswright

/**
 * Minimal, explicit CORS policy for the LAN API. Cross-origin access is denied
 * unless the user lists an origin; `*` allows any origin and is opt-in.
 */
object CorsPolicy {
    private const val METHODS = "GET, POST, PUT, DELETE, OPTIONS"
    private const val HEADERS = "Authorization, Content-Type, Range, X-Request-Id"
    private const val MAX_AGE = "600"

    fun parse(raw: String?): Set<String> =
        (raw ?: "").split(',').map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }.toSet()

    /** Response headers for [origin], or an empty map when it is not allowed. */
    fun decide(origin: String?, method: String, allowed: Set<String>): Map<String, String> {
        if (origin.isNullOrBlank() || allowed.isEmpty()) return emptyMap()
        val normalized = origin.trim().trimEnd('/')
        val wildcard = "*" in allowed
        if (!wildcard && normalized !in allowed) return emptyMap()
        return linkedMapOf(
            "Access-Control-Allow-Origin" to if (wildcard) "*" else normalized,
            "Access-Control-Allow-Methods" to METHODS,
            "Access-Control-Allow-Headers" to HEADERS,
            "Access-Control-Max-Age" to MAX_AGE,
            "Vary" to "Origin",
        )
    }
}
