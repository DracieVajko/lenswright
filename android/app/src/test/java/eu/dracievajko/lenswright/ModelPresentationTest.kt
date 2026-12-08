package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPresentationTest {

    @Test
    fun `titles are model-first, never repository URLs`() {
        val titles = ModelCatalog.assets.map { it.title }
        assertTrue(titles.all { it.isNotBlank() })
        assertFalse(titles.any { it.contains("http") || it.contains("/") })
        assertEquals("Whisper Large v3 Turbo", ModelCatalog.find("whisper-large-v3-turbo")!!.title)
        assertEquals("Liquid Fusion VL 2B", ModelCatalog.find("liquid-fusion-vl-2b")!!.title)
    }

    @Test
    fun `quant and format are reported where verified`() {
        val turbo = ModelCatalog.find("whisper-large-v3-turbo")!!
        assertEquals("FP16", turbo.quant)
        assertEquals("gguf", turbo.format)
        val q8 = ModelCatalog.find("whisper-large-v3-turbo-q8_0")!!
        assertEquals("Q8_0", q8.quant)
        val liquid = ModelCatalog.find("liquid-fusion-vl-2b")!!
        assertEquals("Q4_K_M", liquid.quant)
    }

    @Test
    fun `unverified quantization stays unknown`() {
        val esrgan = ModelCatalog.find("realesrgan-x4plus-ncnn")!!
        assertEquals("unknown", esrgan.quant)
        assertFalse(ModelCatalog.assets.any { it.quant == "best" || it.quant == "FP16 " })
    }
}
