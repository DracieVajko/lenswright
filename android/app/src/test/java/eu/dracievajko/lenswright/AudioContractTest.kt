package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioContractTest {

    @Test
    fun bothResolverReturnsTranscriptAndSrt() {
        assertEquals(listOf("txt", "srt"), AudioOutputResolver.resolve("both", "json"))
    }

    @Test
    fun responseFormatIsHonouredWhenOutputIsDefault() {
        assertEquals(listOf("srt"), AudioOutputResolver.resolve("txt", "srt"))
        assertEquals(listOf("vtt"), AudioOutputResolver.resolve("txt", "vtt"))
    }

    @Test
    fun deleteGuardRefusesUnfinishedOrEmpty() {
        assertFalse(DeleteSourceGuard.shouldDelete(true, listOf("txt", "srt"), "error"))
        assertFalse(DeleteSourceGuard.shouldDelete(true, emptyList(), "done"))
        assertTrue(DeleteSourceGuard.shouldDelete(true, listOf("txt", "srt"), "done"))
    }

    @Test
    fun qualityPresetsAreDeterministic() {
        assertEquals(64_000 to 22_050, RecordingQuality.preset("spare"))
        assertEquals(128_000 to 44_100, RecordingQuality.preset("standard"))
        assertEquals(192_000 to 48_000, RecordingQuality.preset("high"))
        assertEquals(128_000 to 44_100, RecordingQuality.preset("unknown"))
    }
}
