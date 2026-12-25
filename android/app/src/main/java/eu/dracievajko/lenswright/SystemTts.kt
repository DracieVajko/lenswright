package eu.dracievajko.lenswright

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Android's system TextToSpeech, wrapped as a blocking call for the HTTP
 * server and scheduled tasks. It is a device voice, not a cloned/neural one;
 * unsupported languages return null instead of a silent file.
 */
object SystemTts {
    @Volatile var lastError: String = ""
        private set

    fun synthesize(
        ctx: Context,
        text: String,
        localeCode: String = "sk",
        speed: Float = 1.0f,
        pitch: Float = 1.0f,
        timeoutSeconds: Long = 120L,
    ): ByteArray? {
        lastError = ""
        if (text.isBlank()) {
            lastError = "empty text"
            return null
        }
        val initLatch = CountDownLatch(1)
        var initStatus = -1
        val tts = TextToSpeech(ctx) { status ->
            initStatus = status
            initLatch.countDown()
        }
        try {
            if (!initLatch.await(10, TimeUnit.SECONDS) ||
                initStatus != TextToSpeech.SUCCESS
            ) {
                lastError = "engine did not initialise"
                return null
            }
            val locale = Locale.forLanguageTag(localeCode.ifBlank { "sk" })
            val available = tts.isLanguageAvailable(locale)
            if (available < TextToSpeech.LANG_AVAILABLE) {
                lastError = "language $localeCode is not available"
                return null
            }
            tts.language = locale
            tts.setSpeechRate(speed.coerceIn(0.5f, 2.0f))
            try { tts.setPitch(pitch.coerceIn(0.5f, 2.0f)) } catch (_: Exception) { /* cleanup */ }
            val outFile = File(ctx.cacheDir, "lenswright_tts_${System.nanoTime()}.wav")
            val synthLatch = CountDownLatch(1)
            var synthOk = false
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    synthOk = true
                    synthLatch.countDown()
                }

                @Deprecated("deprecated")
                override fun onError(utteranceId: String?) {
                    synthLatch.countDown()
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    synthLatch.countDown()
                }
            })
            val result = tts.synthesizeToFile(text, android.os.Bundle(), outFile, "lenswright-tts")
            if (result != TextToSpeech.SUCCESS) {
                lastError = "synthesizeToFile returned $result"
                outFile.delete()
                return null
            }
            if (!synthLatch.await(timeoutSeconds, TimeUnit.SECONDS) || !synthOk) {
                lastError = "synthesis timed out or failed"
                outFile.delete()
                return null
            }
            if (!outFile.isFile || outFile.length() <= 0L) {
                lastError = "engine produced an empty file"
                outFile.delete()
                return null
            }
            return outFile.readBytes().also { outFile.delete() }
        } catch (e: Exception) {
            lastError = e.message ?: e.javaClass.simpleName
            return null
        } finally {
            try {
                tts.shutdown()
            } catch (_: Exception) {
                // already gone
            }
        }
    }
}
