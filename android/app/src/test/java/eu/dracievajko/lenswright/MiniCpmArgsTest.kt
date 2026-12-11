package eu.dracievajko.lenswright

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniCpmArgsTest {

    @Test
    fun `chat wires the LES model, mmproj and slot bank`() {
        val args = MiniCpmArgs.chat(
            model = File("LCO-model.gguf"),
            mmproj = File("mmproj-f16.gguf"),
            prompt = "hello",
            maxTokens = 64,
            slots = 12,
            context = 4096,
            threads = 4,
            logFile = File("les.log"),
        )
        assertEquals(File("LCO-model.gguf").absolutePath, args[args.indexOf("-m") + 1])
        assertEquals(File("mmproj-f16.gguf").absolutePath, args[args.indexOf("--mmproj") + 1])
        assertEquals("hello", args[args.indexOf("-p") + 1])
        assertEquals("12", args[args.indexOf("--moe-slot-bank") + 1])
        assertEquals("4096", args[args.indexOf("-c") + 1])
        assertTrue(args.contains("--no-mmap"))
        assertTrue(args.contains("--no-repack"))
        assertTrue(args.contains("--log-file"))
    }

    @Test
    fun `image is forwarded for single-turn multimodal prompts`() {
        val args = MiniCpmArgs.chat(
            File("m.gguf"), File("mmproj.gguf"), "read this",
            image = File("page.png"))
        assertEquals(File("page.png").absolutePath, args[args.indexOf("--image") + 1])
    }

    @Test
    fun `audio is forwarded for speech models`() {
        val args = MiniCpmArgs.chat(
            File("m.gguf"), File("mmproj.gguf"), "Transcribe the audio.",
            slots = 0, audio = File("speech.wav"))
        assertEquals(File("speech.wav").absolutePath, args[args.indexOf("--audio") + 1])
        assertFalse(args.contains("--image"))
    }

    @Test
    fun `dense models keep mmap and repack`() {
        val args = MiniCpmArgs.chat(
            File("m.gguf"), File("mmproj.gguf"), "x", slots = 0)
        assertFalse(args.contains("--no-mmap"))
        assertFalse(args.contains("--no-repack"))
        assertFalse(args.contains("--moe-slot-bank"))
    }

    @Test
    fun `MoE streaming disables mmap and repack by default`() {
        val args = MiniCpmArgs.chat(
            File("m.gguf"), File("mmproj.gguf"), "x", slots = 16)
        assertTrue(args.contains("--no-mmap"))
        assertTrue(args.contains("--no-repack"))
    }

    @Test
    fun `LES environment is armed`() {
        val env = MiniCpmArgs.environment(depth = 3)
        assertEquals("1", env["LLAMA_MOE_LOOKAHEAD_PREFETCH"])
        assertEquals("3", env["LLAMA_MOE_LOOKAHEAD_PREFETCH_DEPTH"])
    }

    @Test
    fun `cleanOutput strips ansi and the echoed prompt`() {
        assertEquals(
            "a red cube",
            MiniCpmEngine.cleanOutput("\u001B[32mhello\u001B[0m a red cube", "hello"),
        )
        assertEquals("answer", MiniCpmEngine.cleanOutput("answer", ""))
    }

    @Test
    fun `decode tps comes from the last llama cpp rate line`() {
        val log = """
            prompt eval time = 22.55 ms / 15 tokens ( 1.50 ms per token, 665.13 tokens per second)
            eval time = 82.19 ms / 14 runs ( 5.87 ms per token, 170.33 tokens per second)
        """.trimIndent()
        assertEquals(170.33, MiniCpmEngine.parseDecodeTps(log) ?: -1.0, 0.001)
        assertEquals(null, MiniCpmEngine.parseDecodeTps("no timings"))
    }

    @Test
    fun `cleanOutput hides the MiniCPM think block`() {
        val raw = "<think>\nI need to read the image.\n</think>\n\nLENSWRIGHT 2026\nTEST IMAGE"
        assertEquals(
            "LENSWRIGHT 2026\nTEST IMAGE",
            MiniCpmEngine.cleanOutput(raw, "Read the text."),
        )
    }

    @Test
    fun `cleanOutput does not eat an answer that starts with the prompt`() {
        assertEquals(
            "Hello from chat.",
            MiniCpmEngine.cleanOutput("assistant\nHello from chat.\n", "Hello"),
        )
    }

    @Test
    fun `cleanOutput keeps only the assistant answer from conversation mode`() {
        val raw = "user\nSay hello in one sentence.\nassistant\n" +
            "Hello from a tiny model.\n\n> EOF by user\n"
        assertEquals(
            "Hello from a tiny model.",
            MiniCpmEngine.cleanOutput(raw, "Say hello in one sentence."),
        )
    }
}
