package eu.dracievajko.lenswright

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JobStoreTest {

    private fun store(max: Int = 100): JobStore {
        val file = File.createTempFile("jobs", ".jsonl")
        file.deleteOnExit()
        return JobStore(file, maxRecords = max)
    }

    @Test
    fun `start update finish keeps one latest record per id`() {
        val s = store()
        s.start("r1", "generate", total = 10)
        s.update("r1", done = 4, message = "step 4")
        s.finish("r1", state = "done")

        val job = s.get("r1")!!
        assertEquals("done", job.state)
        assertEquals(100, job.percent)
        assertEquals(1, s.list().size)
    }

    @Test
    fun `running jobs are marked interrupted after restart`() {
        val file = File.createTempFile("jobs", ".jsonl")
        file.deleteOnExit()
        JobStore(file).start("r1", "generate", total = 10)
        val reopened = JobStore(file)
        assertEquals(1, reopened.markInterrupted())
        assertEquals("interrupted", reopened.get("r1")!!.state)
        assertEquals(0, reopened.markInterrupted())
    }

    @Test
    fun `history is bounded`() {
        val s = store(max = 3)
        repeat(5) { s.start("r$it", "generate", total = 1) }
        assertEquals(3, s.list().size)
        assertTrue(s.list().first().id == "r2")
    }

    @Test
    fun `unknown id returns null`() {
        assertNull(store().get("nope"))
    }
}
