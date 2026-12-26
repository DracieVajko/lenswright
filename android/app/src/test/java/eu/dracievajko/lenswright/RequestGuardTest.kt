package eu.dracievajko.lenswright

import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestGuardTest {
    @Test fun hostGuardAcceptsAddressesAndLocalNames() {
        for (host in listOf(null, "", "127.0.0.1:8101", "localhost", "192.168.1.20:8101", "[::1]:8101", "phone.local", "phone.tail1.ts.net"))
            assertTrue("$host", HostGuard.allowed(host))
    }

    @Test fun hostGuardRefusesRebindingDomains() {
        for (host in listOf("evil.example", "evil.example:8101", "127.0.0.1.evil.example", "999.1.1.1", "localhost.evil.example", "[::1"))
            assertFalse(host, HostGuard.allowed(host))
        assertTrue(HostGuard.allowed("app.example:443", setOf("https://app.example")))
    }

    @Test fun copyStopsAtTheLimit() = runBlocking {
        val exact = ByteChannel(true)
        copyLimited(ByteReadChannel(ByteArray(100)), exact, 100)
        assertThrows(RequestTooLarge::class.java) {
            runBlocking { copyLimited(ByteReadChannel(ByteArray(101)), ByteChannel(true), 100) }
        }
        Unit
    }

    @Test fun ffmpegAllowsPlainConversions() {
        for (args in listOf(
            listOf("-i", "{input}", "-c:a", "aac", "-b:a", "192k", "{output}"),
            listOf("-ss", "00:00:10", "-i", "{input}", "-vf", "scale=1280:-2,fps=30", "-c:v", "libx264", "{output}"),
        )) assertNull(FfmpegArgs.problem(args))
    }

    @Test fun ffmpegRefusesFilesAndNetwork() {
        for (args in listOf(
            listOf("-i", "/data/data/app/shared_prefs/settings.xml", "{output}"),
            listOf("-i", "http://10.0.0.1/x", "{output}"),
            listOf("-i", "{input}", "/sdcard/x.mp4"),
            listOf("-i", "{input}", "out.mp4"),
            listOf("-i", "{input}", "-vf", "movie=secret.png", "{output}"),
            listOf("-i", "{input}", "-vf", "drawtext=textfile=settings.xml", "{output}"),
            listOf("-i", "{input}", "-filter_script:v", "x", "{output}"),
            listOf("-i", "{input}", "-f", "tee", "file:../x", "{output}"),
            listOf("-i"), emptyList(),
        )) assertNotNull("$args", FfmpegArgs.problem(args))
    }

    @Test fun ffmpegCommandPinsTheProtocol() {
        assertEquals(listOf("-nostdin", "-y", "-protocol_whitelist", "file", "-i", "/in", "/out"),
            FfmpegArgs.command(listOf("-i", "{input}", "{output}"), "/in", "/out"))
    }

    @Test fun idsArePlainNames() {
        assertTrue(SafeId.isValid("whisper-turbo_v3.1"))
        for (id in listOf("", "..", "a/../b", "a\\b", "/etc", ".hidden", "a..b", "x\u0000", "a".repeat(200)))
            assertFalse(id, SafeId.isValid(id))
    }
}
