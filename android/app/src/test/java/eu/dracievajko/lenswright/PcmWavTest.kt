package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcmWavTest {
    @Test
    fun header_describes_16k_mono_pcm16() {
        val samples = floatArrayOf(0f, 0.5f, -0.5f, 2f, -2f)
        val wav = PcmWav.wav16k(samples)
        assertEquals(44 + samples.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals("fmt ", String(wav, 12, 4))
        assertEquals("data", String(wav, 36, 4))
        fun le32(at: Int) = (wav[at].toInt() and 0xff) or
            ((wav[at + 1].toInt() and 0xff) shl 8) or
            ((wav[at + 2].toInt() and 0xff) shl 16) or
            ((wav[at + 3].toInt() and 0xff) shl 24)
        fun le16(at: Int) = (wav[at].toInt() and 0xff) or ((wav[at + 1].toInt() and 0xff) shl 8)
        assertEquals(16000, le32(24))
        assertEquals(1, le16(22))
        assertEquals(16, le16(34))
        assertEquals(samples.size * 2, le32(40))
        // Clipping: 2f and -2f become full-scale, not wrapped.
        assertEquals(32767, le16(44 + 6))
        // -32767 as an unsigned 16-bit value.
        assertEquals(32769, le16(44 + 8))
    }

    @Test
    fun decode_returns_what_encode_wrote() {
        val (samples, rate) = PcmWav.decode(PcmWav.encode(floatArrayOf(0f, 0.5f, -0.5f), 24000))!!
        assertEquals(24000, rate)
        assertEquals(3, samples.size)
        assertEquals(0.5f, samples[1], 0.001f)
        assertEquals(-0.5f, samples[2], 0.001f)
    }

    @Test(timeout = 2000)
    fun decode_refuses_damaged_files() {
        assertNull(PcmWav.decode(ByteArray(10)))
        assertNull(PcmWav.decode(PcmWav.wav16k(FloatArray(0))))
        // A negative chunk size must end the scan, not move it backwards.
        val wav = PcmWav.wav16k(FloatArray(4))
        for (i in 16..19) wav[i] = 0xF8.toByte()
        assertNull(PcmWav.decode(wav))
    }

    @Test
    fun empty_audio_is_a_valid_empty_wav() {
        val wav = PcmWav.wav16k(FloatArray(0))
        assertEquals(44, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
    }
}
