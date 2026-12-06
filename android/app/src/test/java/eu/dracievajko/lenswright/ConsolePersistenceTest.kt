package eu.dracievajko.lenswright

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsolePersistenceTest {

    private fun entry(n: Int, level: ConsoleLogger.Level = ConsoleLogger.Level.INFO) =
        ConsoleLogger.Entry("12:00:0$n", level, "test", "line $n")

    @Test
    fun appendsReadsAndClears() {
        val file = File.createTempFile("console", ".jsonl")
        file.deleteOnExit()
        val store = FileConsoleStore(file, maxLines = 100)
        store.append(entry(1))
        store.append(entry(2, ConsoleLogger.Level.ERROR))

        val lines = store.read(limit = 10)
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("line 1"))
        assertTrue(lines[1].contains("ERROR"))

        store.clear()
        assertEquals(0, store.read(limit = 10).size)
    }

    @Test
    fun historyIsBounded() {
        val file = File.createTempFile("console", ".jsonl")
        file.deleteOnExit()
        val store = FileConsoleStore(file, maxLines = 3)
        repeat(5) { store.append(entry(it)) }

        val lines = store.read(limit = 100)
        assertEquals(3, lines.size)
        assertTrue(lines.last().contains("line 4"))
    }

    @Test
    fun readLimitKeepsNewest() {
        val file = File.createTempFile("console", ".jsonl")
        file.deleteOnExit()
        val store = FileConsoleStore(file, maxLines = 100)
        repeat(5) { store.append(entry(it)) }

        val lines = store.read(limit = 2)
        assertEquals(2, lines.size)
        assertTrue(lines.last().contains("line 4"))
    }
}
