package eu.dracievajko.lenswright

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogueOverlayTest {

    @Test
    fun overlayRecordsStayCatalogueOnly() {
        val file = File("src/main/assets/catalogue/additions.json")
        assertTrue("missing ${file.absolutePath}", file.isFile)
        val records = CatalogueParser.parse(
            file.readText(Charsets.UTF_8),
            platform = "android",
            recordPlatformFilter = "android",
        )
        assertTrue(records.none { it.id == "qwen-audio-3-1-cloud" })
        val liquid = records.first { it.id == "liquid-fusion-vl-2b" }
        assertTrue(liquid.catalogueOnly)
        assertFalse(liquid.installable)
        assertTrue("runtime_pending" in liquid.compatibility || "runtime_pending" in liquid.verified)
        assertTrue(liquid.license.contains("LFM Open License"))
    }
}
