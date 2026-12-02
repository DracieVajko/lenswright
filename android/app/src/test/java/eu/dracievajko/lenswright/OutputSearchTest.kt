package eu.dracievajko.lenswright

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputSearchTest {

    private val meta = mapOf(
        "prompt" to "a neon sign reading OPEN LATE in a rain puddle",
        "seed" to "3318263557",
        "size" to "512x512",
    )

    @Test
    fun blankQueryMatchesEverything() {
        assertTrue(OutputSearch.matches("20261202-101500.png", "image", meta, ""))
        assertTrue(OutputSearch.matches("20261202-101500.png", "image", meta, "   "))
    }

    @Test
    fun matchesPromptSeedSizeAndFilename() {
        assertTrue(OutputSearch.matches("20261202-101500.png", "image", meta, "neon"))
        assertTrue(OutputSearch.matches("20261202-101500.png", "image", meta, "OPEN LATE"))
        assertTrue(OutputSearch.matches("20261202-101500.png", "image", meta, "3318263557"))
        assertTrue(OutputSearch.matches("20261202-101500.png", "image", meta, "512x512"))
        assertTrue(OutputSearch.matches("20261202-101500.png", "image", meta, "101500"))
        assertTrue(OutputSearch.matches("20261202-101500.png", "image", meta, "image"))
    }

    @Test
    fun missesUnknownTerms() {
        assertFalse(OutputSearch.matches("20261202-101500.png", "image", meta, "cat"))
        assertFalse(OutputSearch.matches("20261202-101500.png", "image", meta, "seed 42"))
    }
}
