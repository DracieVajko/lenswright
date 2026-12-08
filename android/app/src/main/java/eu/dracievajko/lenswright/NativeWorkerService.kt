package eu.dracievajko.lenswright

import android.app.Service
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File

/**
 * Hosts the crash-prone native engines (LiteRT OCR, llama.cpp VLM) in a
 * separate `:native` process. A native abort there is reported back as a
 * failed request and the HTTP server keeps running.
 *
 * Protocol: bind, send MSG_REQUEST with a Bundle, receive the same keys in a
 * reply Messenger. Images travel as a file path, not as bytes (binder limit).
 */
class NativeWorkerService : Service() {
    companion object {
        const val MSG_REQUEST = 1
        const val KEY_OP = "op"
        const val KEY_INPUT = "input"
        const val KEY_MODEL_DIR = "model_dir"
        const val KEY_PROMPT = "prompt"
        const val KEY_MAX_TOKENS = "max_tokens"
        const val KEY_OK = "ok"
        const val KEY_TEXT = "text"
        const val KEY_ERROR = "error"
        const val OP_OCR = "ocr"
        const val OP_CAPTION = "caption"
    }

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("native-worker", Process.THREAD_PRIORITY_BACKGROUND)
        thread.start()
        handler = Handler(thread.looper) { msg ->
            if (msg.what != MSG_REQUEST) return@Handler false
            val reply = msg.replyTo
            val data = msg.data
            val result = Bundle()
            try {
                when (data.getString(KEY_OP)) {
                    OP_OCR -> result.putString(KEY_TEXT, runOcr(data))
                    OP_CAPTION -> result.putString(KEY_TEXT, runCaption(data))
                    else -> throw IllegalArgumentException("unknown op")
                }
                result.putBoolean(KEY_OK, true)
            } catch (t: Throwable) {
                result.putBoolean(KEY_OK, false)
                result.putString(KEY_ERROR,
                    "${t.javaClass.simpleName}: ${t.message}".take(300))
            }
            try {
                reply?.send(Message.obtain(null, MSG_REQUEST).apply { this.data = result })
            } catch (_: Exception) {
                // The server side is gone; nothing to report to.
            }
            true
        }
        messenger = Messenger(handler)
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    private fun runOcr(data: Bundle): String {
        val input = File(data.getString(KEY_INPUT) ?: "")
        val modelDir = File(data.getString(KEY_MODEL_DIR) ?: "")
        val png = input.readBytes()
        return XiaomiOcrEngine.run(
            modelFile = File(modelDir, XiaomiOcrEngine.MODEL_FILE),
            png = png,
            prompt = data.getString(KEY_PROMPT) ?: XiaomiOcrEngine.PROMPT_TEXT,
            maxOutputTokens = data.getInt(KEY_MAX_TOKENS, XiaomiOcrEngine.DEFAULT_MAX_OUTPUT_TOKENS),
            cacheDir = File(cacheDir, "litertlm-ocr"),
        )
    }

    private fun runCaption(data: Bundle): String {
        val input = File(data.getString(KEY_INPUT) ?: "")
        val modelDir = File(data.getString(KEY_MODEL_DIR) ?: "")
        val bitmap = BitmapFactory.decodeFile(input.absolutePath)
            ?: throw IllegalArgumentException("cannot decode image")
        try {
            if (!SmolVlmEngine.isReady() && !SmolVlmEngine.init(this, modelDir)) {
                throw IllegalStateException("VLM init failed: ${SmolVlmEngine.lastError}")
            }
            return SmolVlmEngine.caption(
                bitmap,
                data.getString(KEY_PROMPT) ?: "Describe the image in detail.",
                data.getInt(KEY_MAX_TOKENS, 256),
            ) ?: throw IllegalStateException("VLM returned no text: ${SmolVlmEngine.lastError}")
        } finally {
            bitmap.recycle()
        }
    }
}
