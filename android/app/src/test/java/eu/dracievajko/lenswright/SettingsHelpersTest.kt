package eu.dracievajko.lenswright

import androidx.appcompat.app.AppCompatDelegate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsHelpersTest {
    @After fun reset() {
        AppConfig.llmProvider = "none"; AppConfig.llmBaseUrl = ""; AppConfig.llmModel = ""
    }

    @Test fun addresses() {
        assertTrue(SettingsScreen.isHttpUrl("http://192.168.1.20:8101"))
        for (bad in listOf("", "192.168.1.20", "ftp://x", "javascript:alert(1)", "http://"))
            assertFalse(bad, SettingsScreen.isHttpUrl(bad))
        assertTrue(SettingsScreen.isOrigin("https://example.com"))
        assertFalse(SettingsScreen.isOrigin("https://example.com/path"))
        assertTrue(SettingsScreen.isHttpUrl(SettingsScreen.normalizePcUrl("192.168.1.20:8101")))
    }

    @Test fun generatedTokensAreAcceptedAndDifferent() {
        val one = AccessToken.generate()
        assertTrue(AccessToken.isAcceptable(one))
        assertNotEquals(one, AccessToken.generate())
        assertFalse(AccessToken.isAcceptable("short"))
        assertFalse(AccessToken.isAcceptable("with a space in it"))
    }

    @Test fun themes() {
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, Appearance.nightMode("light"))
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, Appearance.nightMode("dark"))
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, Appearance.nightMode(null))
    }

    @Test fun providerIsOffUntilItIsComplete() {
        assertNull(LlmClient.endpoint())
        AppConfig.llmProvider = "gemma"
        assertNull(LlmClient.endpoint())
        AppConfig.llmProvider = "custom"
        assertNull(LlmClient.endpoint())
        AppConfig.llmBaseUrl = "http://192.168.1.5:1234/v1/"
        assertEquals("http://192.168.1.5:1234/v1/chat/completions", LlmClient.endpoint())
        assertFalse(LlmClient.isConfigured())
        AppConfig.llmModel = "m"
        assertTrue(LlmClient.isConfigured())
    }

    @Test fun splittingLosesNoWords() {
        val text = (1..400).joinToString(" ") { if (it % 9 == 0) "word$it." else "word$it" }
        val parts = LlmClient.split(text, 500)
        assertTrue(parts.all { it.length <= 500 })
        assertEquals(text, parts.joinToString(" "))
        assertEquals(1200, LlmClient.split("x".repeat(1200), 500).sumOf { it.length })
        assertEquals(emptyList<String>(), LlmClient.split("  ", 500))
    }

    @Test fun uploadNamesCannotBreakTheHeader() {
        val safe = ApiClient.headerSafe("a\"b\r\nX: y\\.mp3")
        assertFalse(safe.any { it == '"' || it == '\r' || it == '\n' || it == '\\' })
    }

    @Test fun modelSources() {
        assertTrue(ResumableDownload.isAllowedSource("https://huggingface.co/x"))
        assertTrue(ResumableDownload.isAllowedSource("http://192.168.1.5/x.gguf"))
        for (bad in listOf("http://example.com/x", "file:///data/x", "content://x", "http://192.168.1.5.evil.example/x", ""))
            assertFalse(bad, ResumableDownload.isAllowedSource(bad))
    }
}
