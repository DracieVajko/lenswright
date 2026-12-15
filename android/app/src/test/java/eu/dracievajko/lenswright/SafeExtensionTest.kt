package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeExtensionTest {
    @Test
    fun keepsNormalExtensions() {
        assertEquals("mp4", safeExtension("mp4"))
        assertEquals("mp4", safeExtension(".MP4"))
        assertEquals("wav", safeExtension(" wav "))
    }

    @Test
    fun removesPathSeparatorsAndDots() {
        for (raw in listOf("../../evil", "mp4/../../evil", "..\\..\\evil",
                "a.b.c", "mp4\"; rm -rf /")) {
            val ext = safeExtension(raw)
            assertTrue("unsafe chars in '$ext'", ext.all { it.isLetterOrDigit() })
        }
    }

    @Test
    fun emptyOrGarbageFallsBack() {
        assertEquals("bin", safeExtension(""))
        assertEquals("bin", safeExtension("!!!"))
        assertEquals("bin", safeExtension(".."))
    }
}
