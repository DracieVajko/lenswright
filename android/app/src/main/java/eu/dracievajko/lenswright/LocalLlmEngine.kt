package eu.dracievajko.lenswright

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** JNI surface for the resident llama.cpp text engine. */
object LocalLlmJni {
    init {
        RuntimePackManager.loadJni("llama-cpp", "liblwllama.so", "lwllama")
    }

    fun interface TokenCallback {
        fun onToken(piece: String)
    }

    external fun nativeLoad(
        modelPath: String,
        contextSize: Int,
        threads: Int,
        batch: Int,
        ubatch: Int,
        layerSpans: LongArray,
        residencyMode: Int,
    ): String

    external fun nativeGenerate(
        messagesJson: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        repeatLastN: Int,
        enableThinking: Boolean,
        callback: TokenCallback,
    ): String

    external fun nativeCancel()

    external fun nativeUnload()

    external fun nativeIsLoaded(): Boolean
}

/** One installed GGUF plus its optional multimodal projector. */
data class LocalModel(
    val id: String,
    val displayName: String,
    val model: File,
    val mmproj: File?,
) {
    val sizeBytes: Long get() = model.length() + (mmproj?.length() ?: 0L)
    val hasVision: Boolean get() = mmproj != null
}

/** A chat turn. Images are OCR'd to text until mtmd is wired. */
data class LlmTurn(
    val role: String,
    val content: String,
    val imageJpegBase64: String? = null,
)

data class LlmSampling(
    val maxTokens: Int = 1024,
    val temperature: Double = 0.7,
    val topP: Double = 0.9,
    val topK: Int = 40,
    val repeatPenalty: Double = 1.1,
    val repeatLastN: Int = 64,
    val thinking: Boolean = true,
    val systemPrompt: String = "You are a helpful offline assistant. Answer clearly and use Markdown when it helps.",
)

data class LlmReply(
    val text: String,
    val thinking: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val tokensPerSecond: Double,
)

/**
 * Resident local GGUF chat.
 *
 * The model is loaded once into a JNI context (mmap weights, one KV cache) and
 * every turn is formatted with the model's own chat template. Tokens stream
 * back through a JNI callback, so the UI never reloads weights per message.
 */
object LocalLlmEngine {
    private const val TAG = "LocalLlmEngine"

    /**
     * Release the weights after this much idle time. Loading a 0.5-9 GB GGUF
     * takes seconds, while keeping it resident costs gigabytes of RAM.
     */
    const val IDLE_UNLOAD_MS = 5 * 60 * 1000L

    private val idleExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "local-llm-idle").apply { isDaemon = true }
    }

    @Volatile
    private var idleUnload: ScheduledFuture<*>? = null

    @Volatile
    private var loaded: LocalModel? = null
    @Volatile
    private var ready: Boolean = false
    @Volatile
    private var starting: Boolean = false
    @Volatile
    private var lastError: String = ""

    fun available(ctx: Context): Boolean = runCatching {
        LocalLlmJni.nativeIsLoaded()
        true
    }.getOrElse { false }

    fun isRunning(): Boolean = ready && runCatching { LocalLlmJni.nativeIsLoaded() }.getOrDefault(false)

    fun isStarting(): Boolean = starting

    fun loadedModel(): LocalModel? = loaded

    fun error(): String = lastError

    fun cancel() {
        runCatching { LocalLlmJni.nativeCancel() }
    }

    /** Keep the model resident and restart the idle countdown. */
    fun touch() {
        if (!ready) return
        idleUnload?.cancel(false)
        idleUnload = idleExecutor.schedule({
            if (ready && !starting) {
                Log.i(TAG, "idle unload after ${IDLE_UNLOAD_MS / 1000}s")
                stop()
            }
        }, IDLE_UNLOAD_MS, TimeUnit.MILLISECONDS)
    }

    /** Installed GGUF chat models, excluding projectors and tiny helpers. */
    fun installed(ctx: Context): List<LocalModel> {
        val root = ModelDownloader(ctx).modelsDir()
        val files = runCatching {
            root.walkTopDown().filter { it.isFile && it.length() > 16L * 1024 * 1024 }.toList()
        }.getOrElse { emptyList() }
        return files
            .filter { it.name.endsWith(".gguf", ignoreCase = true) }
            .filterNot { isProjector(it.name) }
            .mapNotNull { model ->
                val dir = model.parentFile ?: return@mapNotNull null
                val projector = dir.listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && isProjector(it.name) }
                    ?.maxByOrNull { it.length() }
                LocalModel(
                    id = model.relativeTo(root).path,
                    displayName = model.name,
                    model = model,
                    mmproj = projector,
                )
            }
            .sortedByDescending { it.sizeBytes }
    }

    private fun isProjector(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n.contains("mmproj") || n.contains("projector")
    }

    /**
     * Copy a SAF document into the app's model folder once. The native loader
     * needs a stable filesystem path that survives the picker's permission.
     */
    fun importToModels(
        ctx: Context,
        uri: Uri,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): LocalModel {
        val resolver = ctx.contentResolver
        var name = "imported.gguf"
        var declared = -1L
        resolver.query(uri, null, null, null, null)?.use { c ->
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst()) {
                if (nameIdx >= 0) c.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) declared = c.getLong(sizeIdx)
            }
        }
        if (!name.endsWith(".gguf", ignoreCase = true)) name += ".gguf"
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dir = File(ModelDownloader(ctx).modelsDir(), "imported").apply { mkdirs() }
        val target = File(dir, safe)
        if (target.isFile && target.length() > 0) {
            return LocalModel("imported/$safe", safe, target, null)
        }
        val temp = File(dir, "$safe.part")
        resolver.openInputStream(uri)?.use { input ->
            temp.outputStream().use { output ->
                val buf = ByteArray(1 shl 20)
                var total = 0L
                var lastReport = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    total += n
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 250) {
                        onProgress(total, if (declared > 0) declared else -1L)
                        lastReport = now
                    }
                }
                output.fd.sync()
                onProgress(total, if (declared > 0) declared else total)
            }
        } ?: throw IOException("the document provider refused to open $uri")
        if (!temp.renameTo(target)) {
            temp.delete()
            throw IOException("could not finalize the imported model")
        }
        return LocalModel("imported/$safe", safe, target, null)
    }

    fun deleteImported(model: LocalModel): Boolean =
        model.id.startsWith("imported/") && model.model.delete()

    @Synchronized
    fun start(
        ctx: Context,
        model: LocalModel,
        resolved: LlmResolved,
        layerSpans: LongArray = LongArray(0),
        residencyMode: Int = 0,
        onStage: (String) -> Unit = {},
    ): String? {
        lastError = ""
        starting = true
        ready = false
        runCatching { LocalLlmJni.nativeCancel() }
        onStage("Loading weights…")
        return try {
            val result = org.json.JSONObject(
                LocalLlmJni.nativeLoad(
                    model.model.absolutePath,
                    resolved.context,
                    resolved.threads,
                    resolved.batch,
                    resolved.ubatch,
                    layerSpans,
                    residencyMode,
                ),
            )
            if (!result.optBoolean("ok", false)) {
                val err = result.optString("error", "native load failed")
                lastError = err
                ready = false
                loaded = null
                return err
            }
            loaded = model
            ready = true
            touch()
            onStage("Ready")
            null
        } catch (t: Throwable) {
            val err = "could not load the engine: ${t.message ?: t.javaClass.simpleName}"
            Log.e(TAG, err, t)
            lastError = err
            ready = false
            loaded = null
            err
        } finally {
            starting = false
        }
    }

    @Synchronized
    fun stop() {
        idleUnload?.cancel(false)
        idleUnload = null
        runCatching { LocalLlmJni.nativeCancel() }
        runCatching { LocalLlmJni.nativeUnload() }
        ready = false
        loaded = null
    }

    /**
     * Send one conversation and stream the answer. Blocks until generation
     * ends; call it from a worker thread. Returns null when cancelled.
     */
    fun chat(
        turns: List<LlmTurn>,
        sampling: LlmSampling,
        onToken: (String) -> Unit,
        onThinking: (String) -> Unit = {},
        cancelled: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
    ): LlmReply? {
        if (!isRunning()) throw IOException("no model is loaded")
        // Never let the idle unload race a generation; restart it afterwards.
        idleUnload?.cancel(false)
        return try {
            KeepAwake.during { chatOnce(turns, sampling, onToken, onThinking, cancelled) }
        } finally {
            touch()
        }
    }

    private fun chatOnce(
        turns: List<LlmTurn>,
        sampling: LlmSampling,
        onToken: (String) -> Unit,
        onThinking: (String) -> Unit,
        cancelled: java.util.concurrent.atomic.AtomicBoolean,
    ): LlmReply? {
        val messages = org.json.JSONArray()
        for (turn in turns) {
            messages.put(
                org.json.JSONObject()
                    .put("role", turn.role)
                    .put("content", turn.content),
            )
        }
        val result = org.json.JSONObject(
            LocalLlmJni.nativeGenerate(
                messages.toString(),
                sampling.maxTokens,
                sampling.temperature.toFloat(),
                sampling.topP.toFloat(),
                sampling.topK,
                sampling.repeatPenalty.toFloat(),
                sampling.repeatLastN,
                sampling.thinking,
                LocalLlmJni.TokenCallback { piece -> onToken(piece) },
            ),
        )
        if (cancelled.get() || !result.optBoolean("ok", false)) {
            if (!cancelled.get()) {
                throw IOException(result.optString("error", "generation failed"))
            }
            return null
        }
        val raw = result.optString("text", "")
        val (thinking, answer) = splitThinking(raw)
        if (thinking.isNotBlank()) onThinking(thinking)
        return LlmReply(
            text = answer,
            thinking = thinking,
            promptTokens = result.optInt("prompt_tokens", 0),
            completionTokens = result.optInt("completion_tokens", 0),
            tokensPerSecond = result.optDouble("tokens_per_second", 0.0),
        )
    }

    /**
     * Reasoning models wrap their scratchpad in <think>…</think>. Keep it out
     * of the answer but make it available to the caller.
     */
    internal fun splitThinking(raw: String): Pair<String, String> {
        val closed = Regex("(?s)<think>(.*?)</think>").find(raw)
        if (closed != null) {
            return closed.groupValues[1].trim() to raw.removeRange(closed.range).trim()
        }
        // Many templates put the opening tag in the generation prompt, so the
        // stream starts with reasoning and only contains the closing tag.
        val end = raw.indexOf("</think>")
        if (end >= 0) {
            return raw.substring(0, end).trim() to raw.substring(end + "</think>".length).trim()
        }
        return "" to raw.trim()
    }
}
