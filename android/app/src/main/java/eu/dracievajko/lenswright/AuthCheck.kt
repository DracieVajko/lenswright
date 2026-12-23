package eu.dracievajko.lenswright

import java.security.MessageDigest

/** Constant-time bearer check so a LAN client cannot learn the token by timing. */
object AuthCheck {
    fun matches(header: String?, token: String): Boolean {
        if (token.isEmpty()) return true
        val expected = "Bearer $token".toByteArray(Charsets.UTF_8)
        val actual = (header ?: "").toByteArray(Charsets.UTF_8)
        // MessageDigest.isEqual does not exit on the first differing byte.
        return MessageDigest.isEqual(actual, expected)
    }
}
