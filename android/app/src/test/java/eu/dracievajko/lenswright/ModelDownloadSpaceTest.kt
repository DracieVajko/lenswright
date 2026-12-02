package eu.dracievajko.lenswright

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDownloadSpaceTest {

    @Test
    fun refusalWhenDiskIsTooSmall() {
        val reason = ModelDownloader.spaceRefusal(
            requiredBytes = 2L * 1024 * 1024 * 1024,
            availableBytes = 100L * 1024 * 1024,
        )
        assertTrue(reason != null && reason.startsWith("insufficient disk"))
    }

    @Test
    fun noRefusalWhenItFits() {
        assertNull(ModelDownloader.spaceRefusal(
            requiredBytes = 100L * 1024 * 1024,
            availableBytes = 2L * 1024 * 1024 * 1024,
        ))
    }
}
