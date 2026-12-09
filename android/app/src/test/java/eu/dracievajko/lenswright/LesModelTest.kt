package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LesModelTest {

    @Test
    fun `MiniCPM LES asset has both required files`() {
        val asset = ModelCatalog.find("minicpm-v47-35b-les")
        requireNotNull(asset)
        assertEquals("les", asset.kind)
        assertEquals("llama.cpp-omni", asset.engine)
        assertEquals(2, asset.files.size)
        assertTrue(asset.files.any { it.path.endsWith(".gguf") && it.path.startsWith("LCO-") })
        assertTrue(asset.files.any { it.path.contains("mmproj") })
        assertTrue(asset.sizeMb > 16_000)
    }

    @Test
    fun `LES kind is listed and labelled`() {
        assertTrue("les" in ModelCatalog.kinds)
        assertEquals("MiniCPM 35B (LES)", ModelCatalog.kindLabel("les"))
    }
}
