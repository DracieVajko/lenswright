package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelEngineContractTest {

    private val known = setOf(
        "whisper.cpp", "onnxruntime", "vulkan-ncnn", "llama.cpp", "litertlm",
        "llama.cpp-omni", "sd.cpp", "sherpa-onnx-tts")

    @Test
    fun everyAssetHasAKnownEngine() {
        for (asset in ModelCatalog.assets) {
            assertTrue("${asset.id} has engine '${asset.engine}'", asset.engine in known)
        }
    }

    @Test
    fun audioAssetsUseWhisperOrTheQwenMtmdEngine() {
        val audio = ModelCatalog.assets.filter { it.kind == "audio" }
        assertTrue(audio.isNotEmpty())
        assertEquals(
            setOf("whisper.cpp", "llama.cpp-omni"),
            audio.map { it.engine }.toSet(),
        )
        val qwen = audio.filter { it.engine == "llama.cpp-omni" }
        assertEquals(4, qwen.size)
        assertTrue(qwen.all { it.files.size == 2 })
        assertTrue(qwen.all { it.files.any { f -> f.path.contains("mmproj") } })
    }

    @Test
    fun llamaRuntimeAvailabilityIsPerAssetNotPerEngine() {
        assertTrue(ModelCatalog.find("smolvlm2-500m-gguf")!!.runsOnDevice)
        assertFalse(ModelCatalog.find("liquid-fusion-vl-2b")!!.runsOnDevice)
        assertFalse(ModelCatalog.find("gemma4-e2b-gguf")!!.runsOnDevice)
        assertFalse(ModelCatalog.find("z-image-turbo-q2-k")!!.runsOnDevice)
    }

    @Test
    fun everyAssetHasAFileListOrIsExplicitlySourceless() {
        for (asset in ModelCatalog.assets) {
            assertTrue("${asset.id} needs files or hasSource=false",
                asset.files.isNotEmpty() || !asset.hasSource)
        }
    }
}
