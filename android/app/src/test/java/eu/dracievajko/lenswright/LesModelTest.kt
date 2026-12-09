package eu.dracievajko.lenswright

import java.nio.file.Files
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
    fun `MiniCPM 1B is the small LES fallback`() {
        val asset = ModelCatalog.find("minicpm-v47-1b")
        requireNotNull(asset)
        assertEquals("les", asset.kind)
        assertEquals("llama.cpp-omni", asset.engine)
        assertEquals(2, asset.files.size)
        assertTrue(asset.files.any { it.path.contains("Q4_K_M") })
        assertTrue(asset.files.any { it.path == "mmproj-model-f16.gguf" })
        assertTrue(asset.sizeMb in 1_700..1_900)
    }

    @Test
    fun `model finder prefers the chat mmproj over the OCR 4x one`() {
        val dir = Files.createTempDirectory("les-model").toFile()
        try {
            dir.resolve("LCO-model.gguf").writeBytes(ByteArray(8))
            dir.resolve("mmproj-model-f16-4x.gguf").writeBytes(ByteArray(4))
            dir.resolve("mmproj-model-f16.gguf").writeBytes(ByteArray(6))
            val pair = MiniCpmEngine.findModelFiles(dir)
            requireNotNull(pair)
            assertEquals("LCO-model.gguf", pair.first.name)
            assertEquals("mmproj-model-f16.gguf", pair.second.name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `LES kind is listed and labelled`() {
        assertTrue("les" in ModelCatalog.kinds)
        assertEquals("MiniCPM 35B (LES)", ModelCatalog.kindLabel("les"))
    }
}
