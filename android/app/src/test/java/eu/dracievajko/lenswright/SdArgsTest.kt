package eu.dracievajko.lenswright

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SdArgsTest {

    @Test
    fun `txt2img keeps the prompt as one token`() {
        val args = SdArgs.txt2img(
            model = File("m.gguf"), prompt = "a red cube, studio light",
            negative = "blurry", out = File("o.png"),
            width = 512, height = 384, steps = 6, cfgScale = 7.0f, seed = 42)
        assertEquals(File("m.gguf").absolutePath, args[args.indexOf("-m") + 1])
        assertEquals("a red cube, studio light", args[args.indexOf("-p") + 1])
        assertEquals(File("o.png").absolutePath, args[args.indexOf("-o") + 1])
        assertEquals("512", args[args.indexOf("-W") + 1])
        assertEquals("384", args[args.indexOf("-H") + 1])
        assertEquals("blurry", args[args.indexOf("-n") + 1])
        assertTrue(args.containsAll(listOf("--steps", "--cfg-scale", "--seed")))
    }

    @Test
    fun `negative prompt is omitted when blank`() {
        val args = SdArgs.txt2img(
            File("m.gguf"), "cat", "  ", File("o.png"), 256, 256, 4, 1.0f, 1)
        assertFalse(args.contains("-n"))
    }
}
