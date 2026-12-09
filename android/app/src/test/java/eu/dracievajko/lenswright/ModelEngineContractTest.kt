package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelEngineContractTest {

    private val known = setOf(
        "whisper.cpp", "onnxruntime", "vulkan-ncnn", "llama.cpp", "litertlm",
        "llama.cpp-omni")

    @Test
    fun everyAssetHasAKnownEngine() {
        for (asset in ModelCatalog.assets) {
            assertTrue("${asset.id} has engine '${asset.engine}'", asset.engine in known)
        }
    }

    @Test
    fun audioAssetsAllUseWhisper() {
        val audio = ModelCatalog.assets.filter { it.kind == "audio" }
        assertTrue(audio.isNotEmpty())
        assertEquals(setOf("whisper.cpp"), audio.map { it.engine }.toSet())
    }

    @Test
    fun llamaRuntimeAvailabilityIsPerAssetNotPerEngine() {
        assertTrue(ModelCatalog.find("smolvlm2-500m-gguf")!!.runsOnDevice)
        assertFalse(ModelCatalog.find("liquid-fusion-vl-2b")!!.runsOnDevice)
        assertFalse(ModelCatalog.find("gemma4-e2b-gguf")!!.runsOnDevice)
    }

    @Test
    fun everyAssetHasAFileListOrIsExplicitlySourceless() {
        for (asset in ModelCatalog.assets) {
            assertTrue("${asset.id} needs files or hasSource=false",
                asset.files.isNotEmpty() || !asset.hasSource)
        }
    }
}
