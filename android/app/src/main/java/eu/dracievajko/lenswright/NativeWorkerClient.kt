package eu.dracievajko.lenswright

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Server-side client for [NativeWorkerService]. Blocks until the isolated
 * process answers, dies or times out; call it from a background dispatcher.
 */
object NativeWorkerClient {
    data class Reply(val ok: Boolean, val text: String, val error: String)

    fun ocr(
        ctx: Context, pngFile: File, modelDir: File,
        prompt: String, maxTokens: Int, timeoutMs: Long = 15 * 60 * 1000,
    ): Reply = call(ctx, Bundle().apply {
        putString(NativeWorkerService.KEY_OP, NativeWorkerService.OP_OCR)
        putString(NativeWorkerService.KEY_INPUT, pngFile.absolutePath)
        putString(NativeWorkerService.KEY_MODEL_DIR, modelDir.absolutePath)
        putString(NativeWorkerService.KEY_PROMPT, prompt)
        putInt(NativeWorkerService.KEY_MAX_TOKENS, maxTokens)
    }, timeoutMs)

    fun caption(
        ctx: Context, imageFile: File, modelDir: File, prompt: String,
        maxTokens: Int, timeoutMs: Long = 15 * 60 * 1000,
    ): Reply = call(ctx, Bundle().apply {
        putString(NativeWorkerService.KEY_OP, NativeWorkerService.OP_CAPTION)
        putString(NativeWorkerService.KEY_INPUT, imageFile.absolutePath)
        putString(NativeWorkerService.KEY_MODEL_DIR, modelDir.absolutePath)
        putString(NativeWorkerService.KEY_PROMPT, prompt)
        putInt(NativeWorkerService.KEY_MAX_TOKENS, maxTokens)
    }, timeoutMs)

    private fun call(ctx: Context, request: Bundle, timeoutMs: Long): Reply {
        val thread = HandlerThread("native-client")
        thread.start()
        val latch = CountDownLatch(1)
        val reply = AtomicReference<Reply?>(null)
        val failure = AtomicReference<String?>(null)
        val replyMessenger = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                val data = msg.data
                reply.set(Reply(
                    ok = data.getBoolean(NativeWorkerService.KEY_OK),
                    text = data.getString(NativeWorkerService.KEY_TEXT) ?: "",
                    error = data.getString(NativeWorkerService.KEY_ERROR) ?: "",
                ))
                latch.countDown()
            }
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                try {
                    binder?.linkToDeath({
                        failure.set("native worker died")
                        latch.countDown()
                    }, 0)
                    Messenger(binder).send(Message.obtain(null, NativeWorkerService.MSG_REQUEST).apply {
                        data = request
                        replyTo = replyMessenger
                    })
                } catch (e: Exception) {
                    failure.set("native worker send failed: ${e.message}")
                    latch.countDown()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                failure.set("native worker disconnected")
                latch.countDown()
            }
        }
        // The 3-arg overload is the public API; connection callbacks arrive on
        // the main thread while this function blocks a background thread.
        val bound = ctx.bindService(
            Intent(ctx, NativeWorkerService::class.java),
            connection, Context.BIND_AUTO_CREATE)
        if (!bound) {
            thread.quitSafely()
            return Reply(false, "", "could not bind native worker")
        }
        val finished = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        try { ctx.unbindService(connection) } catch (_: Exception) { /* already gone */ }
        thread.quitSafely()
        return reply.get()
            ?: Reply(false, "", when {
                !finished -> "native worker timed out"
                else -> failure.get() ?: "native worker failed"
            })
    }
}
