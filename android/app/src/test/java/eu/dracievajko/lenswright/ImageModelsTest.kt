package eu.dracievajko.lenswright

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageModelsTest {

    private fun asset(
        id: String,
        kind: String,
        engine: String,
        path: String,
    ) = ModelAsset(
        id = id,
        kind = kind,
        label = id,
        engine = engine,
        files = listOf(ModelFile(path, "https://example.invalid/$path", 100)),
    )

    @Test
    fun `declared image model is accepted`() {
        assertTrue(ImageModels.isImageCapable(
            asset("lcm", "image", "onnxruntime", "unet/model.onnx")))
    }

    @Test
    fun `custom gguf checkpoint is accepted`() {
        assertTrue(ImageModels.isImageCapable(
            asset("sd15", "custom", "custom", "sd15-q4_0.gguf")))
    }

    @Test
    fun `stable diffusion engine is accepted without a known extension`() {
        assertTrue(ImageModels.isImageCapable(
            asset("sd", "custom", "stable-diffusion.cpp", "weights.bin")))
    }

    @Test
    fun `whisper and upscale models stay out of the image tool`() {
        assertFalse(ImageModels.isImageCapable(
            asset("whisper", "audio", "whisper.cpp", "ggml-base.bin")))
        assertFalse(ImageModels.isImageCapable(
            asset("esrgan", "upscale", "vulkan-ncnn", "weights.bin")))
        assertFalse(ImageModels.isImageCapable(
            asset("minicpm", "les", "llama.cpp-omni", "LCO-model.gguf")))
    }

    @Test
    fun `ordinary custom binary is not silently treated as diffusion`() {
        assertFalse(ImageModels.isImageCapable(
            asset("other", "custom", "custom", "something.bin")))
    }
}
