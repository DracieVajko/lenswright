package eu.dracievajko.lenswright

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegEngineTest {

    @Test
    fun `command keeps each argument as one token`() {
        val cmd = FfmpegEngine.buildCommand(
            File("/data/app/libffmpeg.so"),
            listOf("-i", "file name with spaces.mp4", "-vf", "scale=1280:720"),
        )
        assertEquals(5, cmd.size)
        assertEquals("file name with spaces.mp4", cmd[2])
        assertEquals("scale=1280:720", cmd[4])
    }

    @Test
    fun `executable check rejects missing files`() {
        val tmp = File.createTempFile("ffmpeg", ".bin")
        tmp.deleteOnExit()
        assertTrue(FfmpegEngine.isExecutableFile(tmp))
        assertFalse(FfmpegEngine.isExecutableFile(File(tmp.parentFile, "does-not-exist-bin")))
        assertFalse(FfmpegEngine.isExecutableFile(null))
    }
}
