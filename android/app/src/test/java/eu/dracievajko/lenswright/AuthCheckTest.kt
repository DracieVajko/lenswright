package eu.dracievajko.lenswright

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthCheckTest {
    @Test
    fun acceptsTheExactBearerHeader() {
        assertTrue(AuthCheck.matches("Bearer abc123", "abc123"))
    }

    @Test
    fun rejectsWrongOrMissingHeaders() {
        assertFalse(AuthCheck.matches("Bearer abc124", "abc123"))
        assertFalse(AuthCheck.matches("abc123", "abc123"))
        assertFalse(AuthCheck.matches(null, "abc123"))
        assertFalse(AuthCheck.matches("Bearer ", "abc123"))
    }

    @Test
    fun anEmptyTokenDisablesAuth() {
        assertTrue(AuthCheck.matches(null, ""))
    }
}
