package eu.dracievajko.lenswright

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelTransferTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val content = ByteArray(5000) { (it % 251).toByte() }

    /** Minimal HTTP server; [respond] gets the attempt number and Range start. */
    private class Server(private val respond: (Int, Int?) -> Reply) : AutoCloseable {
        class Reply(val status: Int, val body: ByteArray, val declared: Int = body.size)

        private val socket = ServerSocket(0)
        val ranges = CopyOnWriteArrayList<Int?>()
        val url get() = "http://127.0.0.1:${socket.localPort}/model.bin"

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = try { socket.accept() } catch (_: IOException) { break }
                    client.use {
                        val lines = it.getInputStream().bufferedReader()
                            .let { r -> generateSequence { r.readLine() }.takeWhile { l -> l.isNotEmpty() }.toList() }
                        val range = lines.firstOrNull { l -> l.startsWith("Range:", true) }
                            ?.substringAfter("bytes=")?.substringBefore("-")?.toInt()
                        ranges.add(range)
                        val reply = respond(ranges.size, range)
                        it.getOutputStream().apply {
                            write(("HTTP/1.1 ${reply.status} X\r\nContent-Length: ${reply.declared}\r\n" +
                                "Connection: close\r\n\r\n").toByteArray())
                            write(reply.body)
                            flush()
                        }
                    }
                }
            }
        }

        override fun close() = socket.close()
    }

    private fun fetch(server: Server, part: File, retries: Int = 2) = runBlocking {
        ResumableDownload.fetch(ModelFile("model.bin", server.url, 1), part, backoffMs = List(retries) { 1L })
    }

    @Test
    fun aRetryResumesFromTheBytesOnDisk() {
        val part = folder.newFile("model.bin.part").apply { writeBytes(content.copyOf(1000)) }
        Server { attempt, from ->
            val rest = content.copyOfRange(from ?: 0, content.size)
            // The first connection drops after 1500 of the promised bytes.
            if (attempt == 1) Server.Reply(206, rest.copyOf(1500), rest.size) else Server.Reply(206, rest)
        }.use { server ->
            fetch(server, part)
            assertEquals(listOf(1000, 2500), server.ranges)
        }
        assertArrayEquals(content, part.readBytes())
    }

    @Test
    fun aServerThatIgnoresRangeReplacesThePartialFile() {
        val part = folder.newFile("model.bin.part").apply { writeBytes(ByteArray(700) { 9 }) }
        Server { _, _ -> Server.Reply(200, content) }.use { fetch(it, part) }
        assertArrayEquals(content, part.readBytes())
    }

    @Test
    fun anOversizedPartialFileIsDownloadedAgain() {
        val part = folder.newFile("model.bin.part").apply { writeBytes(ByteArray(9000)) }
        Server { _, from -> if (from != null) Server.Reply(416, ByteArray(0)) else Server.Reply(200, content) }
            .use { fetch(it, part) }
        assertArrayEquals(content, part.readBytes())
    }

    @Test
    fun aMissingFileIsNotRetriedButAServerErrorIs() {
        val part = File(folder.root, "model.bin.part")
        Server { _, _ -> Server.Reply(404, ByteArray(0)) }.use {
            assertThrows(PermanentDownloadException::class.java) { fetch(it, part) }
            assertEquals(1, it.ranges.size)
        }
        Server { _, _ -> Server.Reply(503, ByteArray(0)) }.use {
            assertThrows(IOException::class.java) { fetch(it, part) }
            assertEquals(3, it.ranges.size)
        }
    }

    @Test
    fun theTokenOnlyGoesToHuggingFaceOverTls() {
        assertTrue(ResumableDownload.isHuggingFace("https://huggingface.co/a/b"))
        assertTrue(ResumableDownload.isHuggingFace("https://cdn-lfs.huggingface.co/a"))
        assertFalse(ResumableDownload.isHuggingFace("https://huggingface.co.example.com/a"))
        assertFalse(ResumableDownload.isHuggingFace("https://example.com/huggingface.co"))
        assertFalse(ResumableDownload.isHuggingFace("http://huggingface.co/a"))
    }

    private fun tarBz2(vararg files: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { tar ->
            for ((name, text) in files) {
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = text.length.toLong() })
                tar.write(text.toByteArray())
                tar.closeArchiveEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test
    fun theSingleTopDirectoryOfATarIsStripped() {
        val dir = folder.newFolder("model")
        File(dir, "m.tar.bz2").writeBytes(tarBz2("top/tokens.txt" to "a", "top/data/x.onnx" to "b"))
        ModelArchives.extractAll(dir)
        assertEquals("a", File(dir, "tokens.txt").readText())
        assertEquals("b", File(dir, "data/x.onnx").readText())
        assertEquals(setOf("tokens.txt", "data"), dir.list()!!.toSet())
    }

    @Test
    fun aTruncatedArchiveFailsTheInstallAndLeavesNoPartialFiles() {
        val dir = folder.newFolder("model")
        val whole = tarBz2("top/tokens.txt" to "a", "top/x.onnx" to "b".repeat(4000))
        File(dir, "m.tar.bz2").writeBytes(whole.copyOf(whole.size / 2))
        assertThrows(IOException::class.java) { ModelArchives.extractAll(dir) }
        assertEquals(listOf("m.tar.bz2"), dir.list()!!.toList())
    }

    @Test
    fun entriesOutsideTheModelDirectoryAreRefused() {
        val dir = folder.newFolder("model")
        File(dir, "m.tar.bz2").writeBytes(tarBz2("../../escaped.txt" to "a"))
        assertThrows(IOException::class.java) { ModelArchives.extractAll(dir) }

        val zipDir = folder.newFolder("zip")
        // A sibling whose name starts with the directory name is outside too.
        ZipOutputStream(File(zipDir, "m.zip").outputStream()).use {
            it.putNextEntry(ZipEntry("../zip-evil/x.txt"))
            it.write(1)
        }
        assertThrows(IOException::class.java) { ModelArchives.extractAll(zipDir) }
        assertFalse(File(folder.root, "escaped.txt").exists())
        assertFalse(File(folder.root, "zip-evil").exists())
    }
}
