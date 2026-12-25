package eu.dracievajko.lenswright

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Mono PCM16 WAV encoding and decoding, shared by every audio engine. */
object PcmWav {
    const val SAMPLE_RATE = 16000
    private const val HEADER_BYTES = 44

    /** 16 kHz WAV for engines that take a file path (Qwen3-ASR). */
    fun wav16k(samples: FloatArray): ByteArray = encode(samples, SAMPLE_RATE)

    fun encode(samples: FloatArray, sampleRate: Int): ByteArray {
        val dataBytes = samples.size * 2
        val buffer = ByteBuffer.allocate(HEADER_BYTES + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray())
        buffer.putInt(36 + dataBytes)
        buffer.put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)                 // PCM chunk size
        buffer.putShort(1)                // PCM
        buffer.putShort(1)                // mono
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)     // byte rate
        buffer.putShort(2)                // block align
        buffer.putShort(16)               // bits per sample
        buffer.put("data".toByteArray())
        buffer.putInt(dataBytes)
        for (sample in samples) {
            val clamped = sample.coerceIn(-1f, 1f)
            buffer.putShort((clamped * 32767f).roundToInt().toShort())
        }
        return buffer.array()
    }

    /** Samples and sample rate of a mono PCM16 WAV, or null when it is not one. */
    fun decode(bytes: ByteArray): Pair<FloatArray, Int>? {
        if (bytes.size < HEADER_BYTES || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var sampleRate = SAMPLE_RATE
        var pos = 12L
        while (pos + 8 <= bytes.size) {
            val at = pos.toInt()
            val length = buffer.getInt(at + 4)
            if (length < 0) return null
            when (String(bytes, at, 4, Charsets.US_ASCII)) {
                "fmt " -> if (at + 16 <= bytes.size) sampleRate = buffer.getInt(at + 12)
                "data" -> {
                    val count = minOf(length, bytes.size - at - 8) / 2
                    if (count == 0) return null
                    return FloatArray(count) { buffer.getShort(at + 8 + it * 2) / 32768f } to sampleRate
                }
            }
            pos += 8L + length + (length and 1)
        }
        return null
    }
}
