package eu.dracievajko.lenswright

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginGuardTest {
    private val host = "192.168.1.20:8101"

    @Test
    fun nativeClientsWithoutOriginAreAllowed() {
        assertTrue(OriginGuard.allowed(null, host))
        assertTrue(OriginGuard.allowed("", host))
    }

    @Test
    fun sameOriginIsAllowed() {
        assertTrue(OriginGuard.allowed("http://192.168.1.20:8101", host))
        assertTrue(OriginGuard.allowed("http://192.168.1.20:8101/", host))
    }

    @Test
    fun foreignOriginIsRejected() {
        assertFalse(OriginGuard.allowed("https://evil.example", host))
        assertFalse(OriginGuard.allowed("http://192.168.1.20:9999", host))
    }

    @Test
    fun nullAndNonHttpOriginsAreRejected() {
        assertFalse(OriginGuard.allowed("null", host))
        assertFalse(OriginGuard.allowed("file://x", host))
        assertFalse(OriginGuard.allowed("not a url", host))
    }

    @Test
    fun explicitlyAllowedCorsOriginIsAccepted() {
        assertTrue(OriginGuard.allowed("http://laptop.local:3000", host,
            setOf("http://laptop.local:3000")))
    }

    @Test
    fun onlyUnsafeMethodsAreGuarded() {
        assertTrue(OriginGuard.isUnsafe("POST"))
        assertTrue(OriginGuard.isUnsafe("delete"))
        assertFalse(OriginGuard.isUnsafe("GET"))
        assertFalse(OriginGuard.isUnsafe("OPTIONS"))
    }
}
