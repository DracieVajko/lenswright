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

        val large = ModelCatalog.find("whisper-large-v3")!!
        assertEquals(2952L, large.sizeMb)
        assertEquals(
            "64d182b440b98d5203c4f9bd541544d84c605196c4f7b845dfa11fb23594d1e2",
            large.sha256,
        )

        val tiny = ModelCatalog.find("whisper-tiny")!!
        assertEquals(74L, tiny.sizeMb)
        assertEquals(
            "be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21",
            tiny.sha256,
        )
    }

    @Test
    fun quantizedWhisperVariantsHavePinnedHashes() {
        val ids = listOf(
            "whisper-large-v3-turbo-q8_0", "whisper-large-v3-q5_0",
            "whisper-medium-q5_0", "whisper-small-q8_0",
            "whisper-base-q8_0", "whisper-tiny-q8_0")
        for (id in ids) {
            val asset = ModelCatalog.find(id)
            assertEquals("$id missing", true, asset != null)
            assertEquals("$id hash", 64, asset!!.sha256.length)
            assertEquals("$id engine", "whisper.cpp", asset.engine)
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
