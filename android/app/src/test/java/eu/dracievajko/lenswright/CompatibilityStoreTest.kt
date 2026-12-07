package eu.dracievajko.lenswright

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityStoreTest {

    private fun store(max: Int = 100): CompatibilityStore {
        val file = File.createTempFile("compat", ".jsonl")
        file.deleteOnExit()
        return CompatibilityStore(file, maxRecords = max)
    }

    @Test
    fun `records summarize by engine and state`() {
        val s = store()
        s.record(state = "ok", engine = "whisper.cpp", modelId = "whisper-tiny", elapsedMs = 120)
        s.record(state = "error", engine = "whisper.cpp", modelId = "whisper-tiny", reason = "OOM")
        s.record(state = "ok", engine = "onnxruntime", modelId = "lcm-dreamshaper-int8-onnx")

        val rows = s.list()
        assertEquals(3, rows.size)
        val summary = s.summary()
        assertEquals(2, summary["by_state"]!!["ok"])
        assertEquals(1, summary["by_state"]!!["error"])
        assertEquals(2, summary["by_engine"]!!["whisper.cpp"])
    }

    @Test
    fun `history is bounded`() {
        val s = store(max = 2)
        repeat(4) { s.record(state = "ok", engine = "e$it", modelId = "m") }
        assertEquals(2, s.list().size)
        assertEquals("e3", s.list().last().engine)
    }

    @Test
    fun `reason is truncated and never contains a token`() {
        val s = store()
        s.record(state = "error", engine = "e", modelId = "m",
                 reason = ("x".repeat(500) + " Bearer abc123"))
        val row = s.list().last()
        assertTrue(row.reason.length <= 300)
        assertTrue(!row.reason.contains("abc123"))
    }
}
