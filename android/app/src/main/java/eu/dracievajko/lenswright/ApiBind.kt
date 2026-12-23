package eu.dracievajko.lenswright

/**
 * The embedded API listens on all interfaces only when a bearer token is
 * configured. Without a token it stays on loopback, so a phone on the same
 * Wi-Fi cannot silently use the server, read outputs or run code surfaces.
 */
object ApiBind {
    fun hostFor(authToken: String): String =
        if (authToken.isBlank()) "127.0.0.1" else "0.0.0.0"
}
