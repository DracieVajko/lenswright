package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleLoggerTest {

    @Test
    fun logsActionAndMirrorsToSink() {
        val seen = mutableListOf<ConsoleLogger.Entry>()
        ConsoleLogger.setSink { seen.add(it) }
        ConsoleLogger.clear()

        val entry = ConsoleLogger.log(ConsoleLogger.Level.BTN, "btn_transcribe", "clicked")

        assertEquals("clicked", entry.message)
        assertEquals(entry, seen.last())
        assertEquals(1, ConsoleLogger.entries().size)
    }

    @Test
    fun redactsBearerTokensAndKeepsHistoryBounded() {
        ConsoleLogger.setSink {}
        ConsoleLogger.clear()
        val entry = ConsoleLogger.log(
            ConsoleLogger.Level.INFO,
            "http",
            "Authorization: Bearer abc123 api_key=secret",
        )
        assertFalse("abc123" in entry.message)
        assertFalse("secret" in entry.message)
        assertTrue("[redacted]" in entry.message)

        repeat(520) { ConsoleLogger.log(ConsoleLogger.Level.INFO, "test", "line $it") }
        assertEquals(500, ConsoleLogger.entries().size)
    }
}
