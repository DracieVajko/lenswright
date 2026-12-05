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
    fun pcWhisperAliasesMapToAndroidAssets() {
        assertEquals("whisper-large-v3-turbo", WhisperModelAlias.toAsset("turbo"))
        assertEquals("whisper-large-v3", WhisperModelAlias.toAsset("large"))
        assertEquals("whisper-tiny", WhisperModelAlias.toAsset("tiny"))
        assertEquals("whisper-large-v3-turbo", WhisperModelAlias.toAsset("whisper-1"))
        assertEquals("custom", WhisperModelAlias.toAsset("custom"))
    }

    @Test
    fun outputLabelsMapToWireValues() {
        assertEquals("both", OutputChoices.value("Transcript + subtitles"))
        assertEquals("verbose_json", OutputChoices.value("JSON + segments"))
        assertEquals("custom", OutputChoices.value("custom"))
    }

    @Test
    fun qualityLabelsMapToPresets() {
        assertEquals("spare", RecordingQuality.value("Spare (64 kbps / 22.05 kHz)"))
        assertEquals("high", RecordingQuality.value("High (192 kbps / 48 kHz)"))
        assertEquals("standard", RecordingQuality.value("custom"))
    }

    @Test
    fun qualityPresetsAreDeterministic() {
        assertEquals(64_000 to 22_050, RecordingQuality.preset("spare"))
        assertEquals(128_000 to 44_100, RecordingQuality.preset("standard"))
        assertEquals(192_000 to 48_000, RecordingQuality.preset("high"))
        assertEquals(128_000 to 44_100, RecordingQuality.preset("unknown"))
    }
}
