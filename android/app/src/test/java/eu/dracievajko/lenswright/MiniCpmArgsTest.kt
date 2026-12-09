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
    fun `mmap can be enabled explicitly`() {
        val args = MiniCpmArgs.chat(
            File("m.gguf"), File("mmproj.gguf"), "x", useMmap = true)
        assertFalse(args.contains("--no-mmap"))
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
}
