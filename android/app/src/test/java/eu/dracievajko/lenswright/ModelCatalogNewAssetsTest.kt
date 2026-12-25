package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogNewAssetsTest {

    @Test
    fun newWhisperAssetsHavePinnedHashes() {
        val turbo = ModelCatalog.find("whisper-large-v3-turbo")!!
        assertEquals(1550L, turbo.sizeMb)
        assertEquals(
            "1fc70f774d38eb169993ac391eea357ef47c88757ef72ee5943879b7e8e2bc69",
            turbo.sha256,
        )

        val tiny = ModelCatalog.find("whisper-tiny-q8_0")!!
        assertEquals(43L, tiny.sizeMb)
        assertEquals(
            "c2085835d3f50733e2ff6e4b41ae8a2b8d8110461e18821b09a15c40c42d1cca",
            tiny.sha256,
        )
    }

    @Test
    fun quantizedWhisperVariantsHavePinnedHashes() {
        val ids = listOf(
            "whisper-large-v3-turbo-q8_0", "whisper-medium-q8_0",
            "whisper-small-q8_0", "whisper-base-q8_0", "whisper-tiny-q8_0")
        for (id in ids) {
            val asset = ModelCatalog.find(id)
            assertEquals("$id missing", true, asset != null)
            assertEquals("$id hash", 64, asset!!.sha256.length)
            assertEquals("$id engine", "whisper.cpp", asset.engine)
        }
    }

    @Test
    fun ocrSpeechAndUpscaylFilesCannotChangeUpstreamUnnoticed() {
        val upscaylCommit = Regex("raw\\.githubusercontent\\.com/upscayl/upscayl/[0-9a-f]{40}/")
        val assets = ModelCatalog.assets.filter {
            it.id.startsWith("pp-ocrv5") || it.id.startsWith("upscayl-") || it.kind == "tts"
        }
        assertEquals(12, assets.size)
        for (file in assets.flatMap { it.files }) {
            val pinned = file.sha256.length == 64 || upscaylCommit.containsMatchIn(file.url)
            assertTrue("${file.url} is not pinned", pinned)
        }
    }

    @Test
    fun liquidFusionHasTwoFilesAndNoRuntimeClaim() {
        val asset = ModelCatalog.find("liquid-fusion-vl-2b")!!
        assertEquals(2, asset.files.size)
        assertEquals(1410L, asset.sizeMb)
        assertFalse(asset.runsOnDevice)
        assertTrue("runtime_pending" in asset.note)
        assertTrue("LFM Open License" in asset.note)
    }
}
