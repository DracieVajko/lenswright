package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorsPolicyTest {

    private val allowed = setOf("http://localhost:5173", "https://app.example.com")

    @Test
    fun `no origin means no cors headers`() {
        assertTrue(CorsPolicy.decide(null, "GET", allowed).isEmpty())
        assertTrue(CorsPolicy.decide("", "GET", allowed).isEmpty())
    }

    @Test
    fun `empty allowlist denies every origin`() {
        assertTrue(CorsPolicy.decide("http://localhost:5173", "GET", emptySet()).isEmpty())
    }

    @Test
    fun `matching origin is allowed`() {
        val h = CorsPolicy.decide("http://localhost:5173", "GET", allowed)
        assertEquals("http://localhost:5173", h["Access-Control-Allow-Origin"])
        assertTrue(h["Access-Control-Allow-Methods"]!!.contains("POST"))
        assertTrue(h["Vary"]!!.contains("Origin"))
    }

    @Test
    fun `other origin is not allowed`() {
        assertTrue(CorsPolicy.decide("https://evil.example", "GET", allowed).isEmpty())
    }

    @Test
    fun `wildcard allows any origin when explicitly configured`() {
        val h = CorsPolicy.decide("https://anything.example", "GET", setOf("*"))
        assertEquals("*", h["Access-Control-Allow-Origin"])
    }

    @Test
    fun `parse trims and ignores blanks`() {
        assertEquals(allowed, CorsPolicy.parse(" http://localhost:5173 , https://app.example.com , "))
        assertEquals(emptySet<String>(), CorsPolicy.parse(""))
    }
}
