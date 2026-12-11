package eu.dracievajko.lenswright

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** 16 kHz mono PCM16 WAV for engines that take a file path (Qwen3-ASR). */
object PcmWav {
    const val SAMPLE_RATE = 16000

    fun wav16k(samples: FloatArray): ByteArray {
        val dataBytes = samples.size * 2
        val buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray())
        buffer.putInt(36 + dataBytes)
        buffer.put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)                 // PCM chunk size
        buffer.putShort(1)                // PCM
        buffer.putShort(1)                // mono
        buffer.putInt(SAMPLE_RATE)
        buffer.putInt(SAMPLE_RATE * 2)    // byte rate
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
}
