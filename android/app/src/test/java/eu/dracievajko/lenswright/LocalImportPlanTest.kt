package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalImportPlanTest {

    @Test
    fun `image checkpoints choose stable-diffusion cpp`() {
        assertEquals(
            "stable-diffusion.cpp",
            LocalImportPlan.engineFor("image", "sd15-q4_0.gguf"),
        )
        assertEquals(
            "stable-diffusion.cpp",
            LocalImportPlan.engineFor("image", "model.safetensors"),
        )
    }

    @Test
    fun `onnx image stays on onnxruntime`() {
        assertEquals(
            "onnxruntime",
            LocalImportPlan.engineFor("image", "unet/model.onnx"),
        )
    }

    @Test
    fun `other kinds keep their runtime`() {
        assertEquals("whisper.cpp", LocalImportPlan.engineFor("audio", "ggml-base.bin"))
        assertEquals("vulkan-ncnn", LocalImportPlan.engineFor("upscale", "weights.bin"))
        assertEquals("litertlm", LocalImportPlan.engineFor("ocr", "model.litertlm"))
        assertEquals("llama.cpp", LocalImportPlan.engineFor("vlm", "model.gguf"))
        assertEquals("custom", LocalImportPlan.engineFor("custom", "file.bin"))
    }
}
