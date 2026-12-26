package eu.dracievajko.lenswright

import io.ktor.http.HttpStatusCode
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import io.ktor.serialization.gson.gson
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.websocket.close
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.server.request.receive
import io.ktor.server.request.contentType
import io.ktor.server.request.path
import io.ktor.server.request.uri
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondText
import io.ktor.http.ContentType
import io.ktor.server.routing.delete
import io.ktor.server.routing.route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.content.streamProvider
import io.ktor.utils.io.writer
import io.ktor.utils.io.core.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray as KxJsonArray
import kotlinx.serialization.json.JsonObject as KxJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import android.graphics.BitmapFactory
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

// Gemini Nano via ML Kit GenAI (on-device summarization / cleanup).
// genai-prompt:1.0.0-beta5 exposes com.google.mlkit.genai.prompt.Generation,
// GenerativeModel, GenerationConfig, Content, TextPart, GenerateContentRequest/Response.
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Collections
import java.util.Locale


// ---------------------------------------------------------------------------
// Contract: same paths + same 503 shapes as docs/ODYSSEUS-CONTRACT.md.
// Base: http://<phone>:8101
//
// Rozdiely (mobile V1, research verdikty):
// - quality→steps is capped to 4..8 (LCM mode); more = OOM on Adreno/Mali.
// - backend NCNN + Vulkan (not NNAPI).
// Stav inferencie (mobile V1):
// - audio: REAL (AudioDecoder → WhisperLib JNI → libwhisper.so from the CMake build).
// - image: REAL via ONNX LCM (QDQ UNet); upscale/caption/chat are experimental.
//   See docs/ONDEVICE-PLAN.md for the on-device roadmap.
// ---------------------------------------------------------------------------

const val SERVER_PORT = 8101

// ML Kit GenAI FeatureStatus values (com.google.mlkit.genai.common.FeatureStatus).
// checkStatus() returns one of these; only AVAILABLE may call generateContent().
private const val NANO_UNAVAILABLE = 0
private const val NANO_DOWNLOADABLE = 1
private const val NANO_DOWNLOADING = 2
private const val NANO_AVAILABLE = 3

private class NanoStatusException(val status: Int) :
    Exception("Gemini Nano feature status $status")

private fun nanoStatusName(status: Int): String = when (status) {
    NANO_UNAVAILABLE -> "unavailable"
    NANO_DOWNLOADABLE -> "downloadable"
    NANO_DOWNLOADING -> "downloading"
    NANO_AVAILABLE -> "available"
    else -> "unknown($status)"
}

/** Download progress for the Gemini Nano model, shared across requests. */
private object NanoDownloadState {
    @Volatile var downloading = false
    @Volatile var downloadedBytes = 0L
    @Volatile var totalBytes = 0L
    @Volatile var completed = false
    @Volatile var error: String? = null
}

private val nanoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
const val MOBILE_STEPS_MIN = 4
const val MOBILE_STEPS_MAX = 8
const val MAX_CANVAS_PX = 8192
const val MAX_AUDIO_BYTES = 100L * 1024L * 1024L // 100 MB, same as WhisperApi
const val MAX_REQUEST_BYTES = 512L * 1024L * 1024L // declared and actual body size
private const val MAX_WS_FRAME = 4L * 1024 * 1024
/** Three minutes of 48 kHz mono PCM16. */
private const val MAX_REALTIME_BYTES = 48_000 * 2 * 180
private const val MAX_BATCH_JOBS = 200

/** quality → steps, then clamp to [MOBILE_STEPS_MIN, MOBILE_STEPS_MAX]. */
fun mobileSteps(quality: String?, steps: Int?): Int {
    val base = when (steps) {
        null -> when (quality ?: "medium") {
            "low" -> 4
            "high" -> 30
            "auto" -> 12
        else -> 25 // medium = profile default (mirrors the server)
        }
        else -> steps
    }
    return base.coerceIn(MOBILE_STEPS_MIN, MOBILE_STEPS_MAX)
}

@Serializable
data class GenerationReq(
    val model: String = "",
    val prompt: String = "",
    val negative_prompt: String = "",
    val guidance: Float = 1.0f,
    val n: Int = 1,
    val size: String = "512x512",
    val quality: String = "medium",
    val steps: Int? = null,
    val request_id: String = "",
    val seed: Long? = null,
)

@Serializable
data class InpaintReq(
    val image: String = "",
    val mask: String = "",
    val prompt: String = "",
    val negative_prompt: String = "",
    val guidance: Float = 1.0f,
    val mode: String = "add",
    val color: String = "#0066FF",
    val width: Int = 512,
    val height: Int = 512,
    val steps: Int? = null,
    val strength: Double = 0.8,
    val feather: Int = 16,
    val model: String = "",
    val request_id: String = "",
)

@Serializable
data class HarmonizeReq(
    val image: String = "",
    val prompt: String = "",
    val color_match: Boolean = true,
    val seam_fix: Boolean = true,
    val body_mask: String? = null,
    val seam_mask: String? = null,
    val mask: String? = null,
    val strength: Double = 0.6,
    val max_side: Int = 1024,
    val steps: Int? = null,
    val model: String = "",
    val request_id: String = "",
)

@Serializable
data class UpscaleReq(
    val image: String = "",
    val scale: Int = 2,
    val model: String = "realesrgan-x4plus-ncnn",
    val request_id: String = "",
)

/** Colorize a black-and-white photo (ddcolor-* or deoldify-artistic). */
@Serializable
data class ColorizeReq(
    val image: String = "",
    val model: String = ColorizeEngine.DEFAULT_MODEL,
    val request_id: String = "",
)

/** Expand the canvas and let the inpaint engine paint the new border. */
@Serializable
data class OutpaintReq(
    val image: String = "",
    val prompt: String = "",
    val negative_prompt: String = "",
    val model: String = "",
    val left: Int = 0,
    val right: Int = 0,
    val top: Int = 0,
    val bottom: Int = 0,
    val margin: Double = 0.0,
    val guidance: Float = 1.0f,
    val strength: Double = 0.99,
    val steps: Int? = null,
    val request_id: String = "",
)

@Serializable
data class BatchReq(
    val jobs: List<Map<String, String>> = emptyList(),
    val stop_on_error: Boolean = true,
    val request_id: String = "",
)

data class BatchState(
    val id: String,
    val total: Int,
    val stopOnError: Boolean,
) {
    var state: String = "running"
    var done: Int = 0
    var percent: Int = 0
    var message: String = ""
    var error: String = ""
    @Volatile var cancelled: Boolean = false
    val results: java.util.concurrent.CopyOnWriteArrayList<Map<String, Any>> =
        java.util.concurrent.CopyOnWriteArrayList()
}

@Serializable
data class CaptionReq(
    val image: String = "",
    val prompt: String = "Describe the image in detail.",
    val max_tokens: Int = 256,
    val model: String = "",
    val request_id: String = "",
)

enum class JobState { RUNNING, LOADING, DONE, ERROR, UNKNOWN }
/**
 * In-memory state of one asynchronous video analyze job. Mirrors the PC
 * `/v1/video/analyze` job fields (stage, frames_done/total, asr_done) while
 * also being written to [JobStore] so it appears in `/v1/jobs`.
 */
class VideoJob(
    val id: String,
    val mode: String,
    val order: String,
    val startedAt: Long = System.currentTimeMillis(),
) {
    @Volatile var state: String = "queued"
    @Volatile var stage: String = "queued"
    @Volatile var percent: Int = 0
    @Volatile var message: String = ""
    @Volatile var error: String = ""
    @Volatile var framesDone: Int = 0
    @Volatile var framesTotal: Int = 0
    @Volatile var asrDone: Boolean = false
    @Volatile var cancel: Boolean = false
    @Volatile var finishedAt: Long = 0L
    @Volatile var result: Map<String, Any?>? = null
}


data class JobProgress(
    val id: String,
    var status: JobState = JobState.RUNNING,
    var step: Int = 0,
    var total: Int = MOBILE_STEPS_MAX,
    var percent: Int = 0,
)

/** Safe JSON response: Map<String, Any> cannot be serialized by kotlinx-serialization
*  (Any has no serializer) and Ktor then returns a silent 500.
*  jsonOf() recursively converts Map/List/primitives to Gson JsonElement.
*  NOTE: we use Gson tree types (not just the Gson serializer) because Gson cannot
*  serialize kotlinx JsonElement — via reflection it would produce
*  {"content": "...", "isString": true} instead of the raw JSON shape. */
fun anyToJson(v: Any?): JsonElement = when (v) {
    null -> JsonNull.INSTANCE
    is JsonElement -> v
    is Boolean -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is String -> JsonPrimitive(v)
    is Map<*, *> -> JsonObject().apply {
        v.forEach { (k, vv) -> add(k.toString(), anyToJson(vv)) }
    }
    is Iterable<*> -> JsonArray().apply {
        v.forEach { add(anyToJson(it)) }
    }
    else -> JsonPrimitive(v.toString())
}

fun jsonOf(vararg pairs: Pair<String, Any?>): JsonObject =
    JsonObject().apply {
        pairs.forEach { (k, v) -> add(k, anyToJson(v)) }
    }

/** Map LiveSessionStore exceptions to the shared {error, detail} HTTP shape. */
private fun liveHttpError(e: Exception): Pair<HttpStatusCode, JsonObject> = when (e) {
    is NoSuchElementException -> HttpStatusCode.NotFound to
        jsonOf("error" to "unknown session", "detail" to (e.message ?: "unknown session"))
    is IllegalArgumentException -> HttpStatusCode.BadRequest to
        jsonOf("error" to "bad source", "detail" to (e.message ?: "bad source"))
    is IllegalStateException -> HttpStatusCode.Conflict to
        jsonOf("error" to "session closed", "detail" to (e.message ?: "session closed"))
    else -> throw e
}

/** Request body: kotlinx-serialization (defaults + ignoreUnknownKeys), not Gson.
*  Gson ignores Kotlin defaults via reflection and leaves missing String fields null. */
private val wireJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}

class ApiServer(
    private val manager: ModelManager,
    private val downloader: ModelDownloader,
    private val appContext: android.content.Context? = null,
) {
    init { appContext?.let { RuntimePackManager.init(it) } }
    private val progress = ConcurrentHashMap<String, JobProgress>()
private val batchState = ConcurrentHashMap<String, BatchState>()
    private val videoJobs = ConcurrentHashMap<String, VideoJob>()
    private val videoMutex = Mutex()
    private val videoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var engine: CIOApplicationEngine? = null
    private val jobStore: JobStore? by lazy {
        appContext?.let { JobStore(File(it.filesDir, "jobs.jsonl")) }
    }
    private val compatStore: CompatibilityStore? by lazy {
        appContext?.let { CompatibilityStore(File(it.filesDir, "compatibility.jsonl")) }
    }

    /** Local evidence for which engine/model combination worked on this phone. */
    private fun recordCompatibility(
        state: String, engine: String, model: String, reason: String = "", elapsedMs: Long = 0,
    ) {
        val soc = SocProfile.classify(
            android.os.Build.MANUFACTURER.orEmpty(), android.os.Build.HARDWARE.orEmpty(),
            android.os.Build.BOARD.orEmpty(), android.os.Build.BRAND.orEmpty(),
            android.os.Build.MODEL.orEmpty(),
        ).name.lowercase()
        compatStore?.record(
            state = state, engine = engine, modelId = model, reason = reason,
            elapsedMs = elapsedMs, device = android.os.Build.MODEL.orEmpty(),
            soc = soc, sdk = android.os.Build.VERSION.SDK_INT,
        )
    }

    // Heavy inference is serialized: two concurrent ORT runs crashed with
    // SIGSEGV inside libonnxruntime on Android. limitedParallelism(1) queues
    // requests without blocking the Ktor/Netty event loop.
    // Also takes NativeLock per dispatched block, so engine release from
    // onTrimMemory/idle unload waits for the running native call.
    private val heavyDispatcher = LockedDispatcher(Dispatchers.IO.limitedParallelism(1))
    // The LCM engine now stays resident between requests (repeated ORT
    // session init/release churn was crashing the process); it is released
    // after 10 minutes without image work.
    @Volatile private var lastImageUse = 0L
    // Any heavy engine counts here: on a phone that also runs Instagram, Outlook
    // and friends, residency beyond a minute is what got this process killed
    // with reason=LOW_MEMORY (twice) and restarted the launcher with it.
    @Volatile private var lastHeavyUse = 0L

    /**
     * Run a single batch job on the heavy dispatcher. Kept as a member so the
     * private helpers (parseSize, decodeB64Image, switchTo, requireModelReady,
     * mobileSteps, OutputStore) are reachable without qualifying `this`.
     */
    private suspend fun runBatchJob(bid: String, index: Int, job: Map<String, String>,
                                   ctx: android.content.Context) {
        val type = (job["type"] ?: job["kind"] ?: "").lowercase()
        val bs = batchState[bid] ?: return
        try {
            when (type) {
                "generate" -> {
                    val modelId = job.getOrElse("model") { "lcm-sd15-onnx" }
                    if (!downloader.isReady(modelId)) throw ModelWillNotLoadError("model $modelId not downloaded", -1, -1)
                    switchTo("image", modelId)
                    if (!LcmOnnxEngine.isReady()) {
                        manager.setLoading(modelId, true)
                        try {
                            if (!LcmOnnxEngine.init(ctx, downloader.modelDir(modelId))) {
                                throw ModelWillNotLoadError("LCM init failed: " + LcmOnnxEngine.lastError, -1, -1)
                            }
                        } finally { manager.setLoading(modelId, false) }
                    }
                    val (w, h) = parseSize(job.getOrElse("size") { "512x512" }) ?: Pair(512, 512)
                    val side = maxOf(w, h).coerceIn(256, 512)
                    val steps = mobileSteps(job["quality"], job["steps"]?.toIntOrNull())
                    val bmp = LcmOnnxEngine.generate(
                        job.getOrElse("prompt") { "" },
                        job.getOrElse("negative_prompt") { "" },
                        (job.getOrElse("guidance") { "1.0" }).toFloat(),
                        steps, side,
                        seed = System.nanoTime() + index,
                    ) ?: throw ModelWillNotLoadError("generate failed: " + LcmOnnxEngine.lastError, -1, -1)
                    val baos = java.io.ByteArrayOutputStream()
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
                    bmp.recycle()
                    val meta = OutputStore.store(ctx, "image", ".png", baos.toByteArray(), bid)
                    bs.results.add(mapOf("index" to index, "type" to "generate", "ok" to true,
                        "size" to "${side}x${side}", "engine" to "onnx-lcm",
                        "outputs" to listOf(meta)))
                }
                "upscale" -> {
                    val src = decodeB64Image(job.getOrElse("image") { "" })
                        ?: throw ModelWillNotLoadError("bad image base64", -1, -1)
                    val batchModelId = job.getOrElse("model") { "realesrgan-x4plus-ncnn" }
                        .ifBlank { "realesrgan-x4plus-ncnn" }
                    switchTo("upscale", batchModelId)
                    requireModelReady(batchModelId)
                    val scale = (job.getOrElse("scale") { "2" }).toIntOrNull() ?: 2
                    if (src.width * scale > 1536 || src.height * scale > 1536) {
                        src.recycle()
                        throw ModelWillNotLoadError("upscaled side exceeds the mobile cap 1536", -1, -1)
                    }
                    val out = withContext(heavyDispatcher) {
                        val batchWeights = downloader.modelDir(batchModelId)
                        if (!RealEsrganNcnnEngine.isReadyFor(batchWeights)) {
                            manager.setLoading(batchModelId, true)
                            try {
                                if (!RealEsrganNcnnEngine.init(ctx, batchWeights)) {
                                    throw ModelWillNotLoadError("ncnn init failed: " + RealEsrganNcnnEngine.lastError, -1, -1)
                                }
                            } finally { manager.setLoading(batchModelId, false) }
                        }
                        RealEsrganNcnnEngine.upscale(src, scale)
                    }
                    src.recycle()
                    if (out == null) throw ModelWillNotLoadError("upscale failed: " + RealEsrganNcnnEngine.lastError, -1, -1)
                    val baos = java.io.ByteArrayOutputStream()
                    out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
                    val bytes = baos.toByteArray()
                    out.recycle()
                    val meta = OutputStore.store(ctx, "image", ".png", bytes, bid)
                    bs.results.add(mapOf("index" to index, "type" to "upscale", "ok" to true,
                        "size" to "${out.width}x${out.height}", "engine" to "ncnn-upscale",
                        "outputs" to listOf(meta)))
                }
                else -> throw IllegalArgumentException("unknown job type: $type")
            }
            recordCompatibility("ok", type, job.getOrElse("model") { "" })
        } catch (e: Exception) {
            recordCompatibility(
                "error", type, job.getOrElse("model") { "" },
                reason = e.message ?: e.javaClass.simpleName)
            bs.results.add(mapOf("index" to index, "type" to type, "ok" to false,
                "error" to (e.message ?: e.javaClass.simpleName)))
            if (bs.stopOnError) { bs.state = "error"; bs.error = e.message ?: ""; return }
        }
        bs.done = index + 1
        bs.percent = (100 * bs.done) / bs.total
        bs.message = "job ${index + 1}/${bs.total}"
    }

    /** Used when a request names no language. */
    private fun defaultLanguage(): String =
        appContext?.let { Appearance.speechLanguage(it) } ?: Appearance.DEFAULT_LANGUAGE

    private fun progressStart(id: String, total: Int = MOBILE_STEPS_MAX) {
        progress[id] = JobProgress(id, JobState.RUNNING, 0, total, 0)
        jobStore?.start(id, "image", total)
    }

    private fun progressDone(id: String) {
        progress[id]?.let {
            it.status = JobState.DONE
            it.step = it.total
            it.percent = 100
        }
        jobStore?.finish(id, "done")
    }

    private fun progressError(id: String) {
        progress[id]?.let { it.status = JobState.ERROR }
        jobStore?.finish(id, "error")
    }

    fun start(wait: Boolean = false): CIOApplicationEngine {
// Loopback unless a bearer token is configured (ApiBind): an open API on
        // 0.0.0.0 would let any LAN device run inference or code surfaces.
        val interrupted = jobStore?.markInterrupted() ?: 0
        if (interrupted > 0) {
            ConsoleLogger.log(
                ConsoleLogger.Level.WARN, "jobs",
                "$interrupted running job(s) marked interrupted after restart")
        }
        val eng = embeddedServer(CIO, host = ApiBind.hostFor(AppConfig.authToken), port = SERVER_PORT) { module() }
        engine = eng
        eng.start(wait = wait)
        return eng
    }

    fun stop() {
        engine?.stop(1000, 2000)
        engine = null
    }

    private fun Application.module() {
        launch {
            // Idle unload keeps the RAM budget honest without re-initialising
            // the ONNX sessions on every request.
            while (isActive) {
                delay(15_000)
                val idleMs = System.currentTimeMillis() - maxOf(lastImageUse, lastHeavyUse)
                val anyReady = LcmOnnxEngine.isReady() || RealEsrganNcnnEngine.isReady() ||
                    SmolVlmEngine.isReady() || WhisperLib.hasModel()
                if (anyReady && idleMs > 45_000) {
                    withContext(heavyDispatcher) {
                        EngineRelease.releaseAll()
                    }
                    android.util.Log.i("ApiServer", "idle unload: all engines released")
                }
                // Memory watchdog. The system killed the process with
                // reason=LOW_MEMORY after a run that had LCM + whisper + ncnn
                // resident (pid 28143, 2026-10-27 10:41). Native engines are
                // cheap to rebuild and expensive to lose the whole server for.
                try {
                    val am = appContext?.getSystemService(android.content.Context.ACTIVITY_SERVICE)
                            as? android.app.ActivityManager
                    if (am != null) {
                        val mi = android.app.ActivityManager.MemoryInfo()
                        am.getMemoryInfo(mi)
                        val availMb = mi.availMem / 1048576
                        if (availMb < 1536) {
                            withContext(heavyDispatcher) {
                                EngineRelease.releaseAll()
                            }
                            android.util.Log.w("ApiServer",
                                "low memory ($availMb MB free): released all engines")
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("ApiServer", "memory watchdog failed: ${e.message}")
                }
                // Close abandoned live sessions after 30 minutes of idle with
                // no open sockets. Mirrors the PC idle sweep; guarded so a
                // failure cannot stop the unloader loop.
                try {
                    appContext?.let { LiveSessionStore.sweepIdle(it) }
                } catch (e: Exception) {
                    android.util.Log.w("ApiServer", "live idle sweep failed: ${e.message}")
                }
            }
        }
        // Remote fallback: endpoint handlers handle auto-forward via try-catch on ModelWillNotLoadError
// Audio stays local (JNI). Image generation is local too (ONNX).
        install(ContentNegotiation) {
            gson {
                setPrettyPrinting()
                setLenient()
            }
        }
        install(WebSockets) { maxFrameSize = MAX_WS_FRAME }
        install(StatusPages) {
            exception<RequestTooLarge> { call, e ->
                call.respond(HttpStatusCode.PayloadTooLarge,
                    jsonOf("error" to "request body too large", "max_bytes" to e.maxBytes))
            }
            exception<IllegalArgumentException> { call, e ->
                call.respond(HttpStatusCode.BadRequest, jsonOf("error" to (e.message ?: "bad request")))
            }
            // A picture or form sent to a JSON route is not readable as text.
            exception<java.nio.charset.CharacterCodingException> { call, _ ->
                call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "body must be JSON text in UTF-8"))
            }
            exception<Throwable> { call, e ->
                android.util.Log.e("ApiServer", "unhandled: " + e.message, e)
                call.respond(
                    HttpStatusCode.InternalServerError,
                    jsonOf("error" to (e.message ?: e.javaClass.simpleName)),
                )
            }
            exception<ModelLoadingError> { call, e ->
                call.respond(
                    HttpStatusCode.ServiceUnavailable,
                    jsonOf(
                        "error" to "loading model",
                        "loading_model" to e.loadingModel,
                        "retry_after" to e.retryAfterSec,
                    ),
                )
            }
            exception<ModelWillNotLoadError> { call, e ->
                call.respond(
                    HttpStatusCode.ServiceUnavailable,
                    jsonOf(
                        "error" to "will not load",
                        "reason" to e.reason,
                        "needed_mb" to e.neededMb,
                        "free_mb" to e.freeMb,
                    ),
                )
            }
        }


        // Explicit CORS: only configured browser origins get headers. Preflight
        // is answered before auth, because browsers do not send Authorization on it.
        intercept(io.ktor.server.application.ApplicationCallPipeline.Monitoring) {
            val origin = call.request.headers["Origin"]
            // DNS rebinding: a page on a foreign domain that resolves to this phone.
            if (!HostGuard.allowed(call.request.headers["Host"], CorsPolicy.parse(AppConfig.corsOrigins))) {
                call.respond(HttpStatusCode.Forbidden,
                    jsonOf("error" to "unknown host name; use the phone's IP address"))
                finish()
                return@intercept
            }
            val headers = CorsPolicy.decide(
                origin, call.request.httpMethod.value, CorsPolicy.parse(AppConfig.corsOrigins))
            headers.forEach { (key, value) -> call.response.headers.append(key, value) }
            if (call.request.httpMethod == io.ktor.http.HttpMethod.Options && !origin.isNullOrBlank()) {
                call.respond(HttpStatusCode.NoContent)
                finish()
                return@intercept
            }
            // CSRF guard: CORS limits reading responses, not sending them.
            // Browsers attach Origin to cross-site form posts and WebSocket
            // handshakes; native clients send none.
            // A WebSocket handshake is a GET, so it is checked by its Upgrade header.
            val upgrade = !call.request.headers["Upgrade"].isNullOrBlank()
            if ((upgrade || OriginGuard.isUnsafe(call.request.httpMethod.value)) &&
                !OriginGuard.allowed(origin, call.request.headers["Host"],
                    CorsPolicy.parse(AppConfig.corsOrigins))) {
                call.respond(HttpStatusCode.Forbidden,
                    jsonOf("error" to "cross-origin request rejected"))
                finish()
                return@intercept
            }
            proceed()
        }

        // Optional LAN auth: when AppConfig.authToken is set, every request except
        // /health must carry "Authorization: Bearer <token>". Disabled by default.
        intercept(io.ktor.server.application.ApplicationCallPipeline.Monitoring) {
            val token = AppConfig.authToken
            if (token.isNotEmpty()) {
                val path = call.request.path()
                if (path != "/health" && path != "/healthz") {
                    val auth = call.request.headers["Authorization"]
                    val ok = AuthCheck.matches(auth, token)
                    if (!ok) {
                        call.respond(HttpStatusCode.Unauthorized, jsonOf("error" to "unauthorized"))
                        finish()
                        return@intercept
                    }
                }
            }
            proceed()
        }

        // Coarse abuse guard and declared-size cap. The API is LAN-only but
        // unauthenticated by default, so one client must not exhaust the phone.
        val limiter = TokenBucket(ratePerMinute = 600, burst = 120)
        intercept(io.ktor.server.application.ApplicationCallPipeline.Monitoring) {
            val path = call.request.path()
            val declared = call.request.headers["Content-Length"]?.toLongOrNull() ?: 0L
            if (declared > MAX_REQUEST_BYTES) {
                call.respond(
                    HttpStatusCode.PayloadTooLarge,
                    jsonOf("error" to "request body too large", "max_bytes" to MAX_REQUEST_BYTES),
                )
                finish()
                return@intercept
            }
            // Chunked uploads declare no size, so the body itself is counted too.
            call.request.pipeline.intercept(io.ktor.server.request.ApplicationReceivePipeline.Before) { body ->
                if (body is io.ktor.utils.io.ByteReadChannel) {
                    proceedWith(call.application.writer(Dispatchers.IO) {
                        copyLimited(body, channel, MAX_REQUEST_BYTES)
                    }.channel)
                }
            }
            if (path.startsWith("/v1") && !path.startsWith("/v1/live") && !limiter.tryAcquire()) {
                call.response.headers.append("Retry-After", "1")
                call.respond(
                    HttpStatusCode.TooManyRequests,
                    jsonOf("error" to "rate limited", "retry_after" to 1),
                )
                finish()
                return@intercept
            }
            proceed()
        }

        // Track in-flight image/audio requests for /health busy/queue.
        intercept(io.ktor.server.application.ApplicationCallPipeline.Monitoring) {
            val path = call.request.path()
            val track = path.startsWith("/v1/images/") || path.startsWith("/v1/audio/")
            // A POST is work somebody waits for; reading a status is not.
            val work = path.startsWith("/v1/") && call.request.httpMethod == io.ktor.http.HttpMethod.Post
            if (track) manager.beginRequest()
            if (work) KeepAwake.begin()
            try {
                proceed()
            } finally {
                if (work) KeepAwake.end()
                if (track) manager.endRequest()
            }
        }
        // Remote mode: forward all requests to the configured PC server.
        // Live sessions are always local: never forward /v1/live/* to the PC,
        // otherwise a session opened on the phone would receive appends on a
        // PC that has no such session.
        // The mode is read per request, so changing it needs no server restart.
        run {
            intercept(io.ktor.server.application.ApplicationCallPipeline.Call) {
                if (!RemoteProxy.shouldForward(call.request.path())) return@intercept
                val outcome = RemoteProxy.forward(call)
                when (outcome.status) {
                    RemoteProxy.ForwardStatus.FORWARDED -> finish()
                    RemoteProxy.ForwardStatus.FAILED -> {
                        if (RemoteProxy.isRemoteMode()) {
                            // Explicit remote mode must not silently run on
                            // the phone when the PC is unreachable.
                            call.respond(
                                HttpStatusCode.BadGateway,
                                jsonOf(
                                    "error" to "remote server unavailable",
                                    "detail" to (outcome.error ?: AppConfig.activeBaseUrl()),
                                ),
                            )
                            finish()
                        }
                        // Auto mode keeps the local fallback.
                    }
                    RemoteProxy.ForwardStatus.NOT_CONFIGURED -> Unit
                }
            }
        }
        routing {
            webSocket("/v1/realtime") {
                var rate = 24000
                var model = "turbo"
                var language: String? = null
                val buffer = java.io.ByteArrayOutputStream()
                try {
                    for (frame in incoming) {
                        if (frame !is Frame.Text) continue
                        val msg = try {
                            com.google.gson.JsonParser.parseString(frame.readText()).asJsonObject
                        } catch (_: Exception) {
                            continue
                        }
                        when (msg.get("type")?.asString) {
                            "session.update" -> {
                                val session = msg.getAsJsonObject("session") ?: JsonObject()
                                val input = session.getAsJsonObject("audio")
                                    ?.getAsJsonObject("input")
                                input?.getAsJsonObject("format")?.get("rate")?.asInt
                                    ?.let { rate = it }
                                val tr = input?.getAsJsonObject("transcription")
                                tr?.get("model")?.asString?.let { model = it }
                                language = tr?.get("language")?.asString ?: language
                                send(Frame.Text(JsonObject().apply {
                                    addProperty("type", "session.updated")
                                    add("session", session)
                                }.toString()))
                            }
                            "input_audio_buffer.append" -> {
                                val b = android.util.Base64.decode(
                                    msg.get("audio")?.asString ?: "",
                                    android.util.Base64.DEFAULT)
                                if (buffer.size() + b.size > MAX_REALTIME_BYTES) {
                                    close(io.ktor.websocket.CloseReason(
                                        io.ktor.websocket.CloseReason.Codes.TOO_BIG, "audio buffer full"))
                                    break
                                }
                                buffer.write(b)
                            }
                            "input_audio_buffer.clear" -> buffer.reset()
                            "input_audio_buffer.commit" -> {
                                val itemId = "item_" +
                                    java.util.UUID.randomUUID().toString().take(12)
                                send(Frame.Text(JsonObject().apply {
                                    addProperty("type", "input_audio_buffer.committed")
                                    addProperty("item_id", itemId)
                                }.toString()))
                                val raw = buffer.toByteArray()
                                buffer.reset()
                                try {
                                    val text = transcribeRealtime(
                                        resamplePcm16(raw, rate), model, language)
                                    send(Frame.Text(JsonObject().apply {
                                        addProperty("type",
                                            "conversation.item.input_audio_transcription.completed")
                                        addProperty("item_id", itemId)
                                        addProperty("content_index", 0)
                                        addProperty("transcript", text)
                                        add("usage", JsonObject().apply {
                                            addProperty("type", "duration")
                                            addProperty("seconds", raw.size / 2.0 / rate)
                                        })
                                    }.toString()))
                                } catch (e: Exception) {
                                    send(Frame.Text(JsonObject().apply {
                                        addProperty("type",
                                            "conversation.item.input_audio_transcription.failed")
                                        addProperty("item_id", itemId)
                                        add("error", JsonObject().apply {
                                            addProperty("type", "server_error")
                                            addProperty("message", e.message ?: "transcription failed")
                                        })
                                    }.toString()))
                                }
                            }
                            "session.finish", "session.close" -> {
                                send(Frame.Text(JsonObject().apply {
                                    addProperty("type", "session.finished")
                                }.toString()))
                                break
                            }
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("ApiServer", "realtime ASR: ${e.message}")
                }
            }
            get("/healthz") {
                val st = manager.status()
                call.respond(
                    jsonOf(
                        "ok" to true,
                        "status" to "ok",
                        "asr_model" to st.loadedId,
                        "loaded" to (st.loadedId != null),
                        "audio_whisper_models_resident" to if (st.loadedId != null) 1 else 0,
                    ),
                )
            }
            get("/health") {
                val st = manager.status()
                val all = downloader.allAssets()
                call.respond(
                    jsonOf(
                        "status" to "ok",
                        "model" to (st.loadedId ?: ""),
                        "current_model" to (st.loadedId ?: ""),
                        "device" to "vulkan-ncnn",
                        "available_models" to all.filter { downloader.isReady(it.id) }.map { it.id },
                        "catalog_models" to all.map { it.id },
                        "loading" to st.loading,
                        "loading_model" to st.loadingModel,
                        "busy" to st.busy,
                        "queue" to st.queue,
                    ),
                )
            }
            get("/v1/device/profile") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.ServiceUnavailable,
                        jsonOf("error" to "no app context"))
                    return@get
                }
                call.respond(anyToJson(DeviceProfiler.profile(ctx)))
            }
            get("/v1/doctor") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.ServiceUnavailable,
                        jsonOf("error" to "no app context"))
                    return@get
                }
                val profile = DeviceProfiler.profile(ctx)
                val installed = downloader.allAssets()
                    .filter { downloader.isReady(it.id) }
                    .map { it.id }
                val count = runCatching { Catalogue.load(ctx).size }.getOrDefault(0)
                call.respond(anyToJson(Doctor.run(profile, count, installed)))
            }
            get("/v1/catalogue/models") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.ServiceUnavailable,
                        jsonOf("error" to "no app context"))
                    return@get
                }
                val rows = Catalogue.filter(
                    ctx,
                    query = call.request.queryParameters["q"] ?: "",
                    category = call.request.queryParameters["category"] ?: "",
                    tier = call.request.queryParameters["tier"] ?: "",
                ).map { it.toMap() }
                call.respond(jsonOf(
                    "object" to "list",
                    "data" to rows,
                    "count" to rows.size,
                    "snapshot" to "2026-12-02",
                    "note" to "catalogue metadata only; installable=false until a verified model package exists",
                ))
            }
            get("/v1/catalogue/models/{id}") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.ServiceUnavailable,
                        jsonOf("error" to "no app context"))
                    return@get
                }
                val row = Catalogue.find(ctx, call.parameters["id"] ?: "")
                    ?: return@get call.respond(HttpStatusCode.NotFound,
                        jsonOf("error" to "unknown catalogue model"))
                call.respond(anyToJson(row.toMap()))
            }
            get("/v1/catalogue/models/{id}/compatibility") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.ServiceUnavailable,
                        jsonOf("error" to "no app context"))
                    return@get
                }
                val row = Catalogue.find(ctx, call.parameters["id"] ?: "")
                    ?: return@get call.respond(HttpStatusCode.NotFound,
                        jsonOf("error" to "unknown catalogue model"))
                val profile = DeviceProfiler.profile(ctx)
                call.respond(anyToJson(Compatibility.evaluate(row, profile)))
            }
            get("/v1/models") {
                val st = manager.status()
                val all = downloader.allAssets()
                val data = all.map { a ->
                    val p = downloader.progress(a.id)
                    val link = appContext?.let { Catalogue.resolveLocal(it, a.id) }
                    jsonOf(
                        "id" to a.id,
                        "object" to "model",
                        "owned_by" to "odysseus-local",
                        "kind" to a.kind,
                        "label" to a.label,
                        "description" to a.note,
                        "engine" to a.engine,
                        "available" to downloader.isReady(a.id),
                        "has_source" to a.hasSource,
                        "runs_on_device" to a.runsOnDevice,
                        "catalogue_id" to link?.first?.id,
                        "catalogue_relation" to link?.second,
                        "installed_mb" to downloader.installedSizeMb(a.id),
                        // PC-compatible vocabulary so PcModelClient can read
                        // either server without reinterpreting the payload.
                        "installed" to downloader.isReady(a.id),
                        "size_mb" to a.sizeMb,
                        "install_state" to (p?.state?.name?.lowercase()
                            ?: if (downloader.isReady(a.id)) "done" else "idle"),
                        "install_progress" to (p?.percent ?: 0),
                        "downloadable" to a.hasSource,
                    )
                }
                call.respond(
                    jsonOf(
                        "object" to "list",
                        "data" to data,
                        "currently_loaded_model" to (st.loadedId ?: ""),
                        "loading" to st.loading,
                        "loading_model" to st.loadingModel,
// warning only for models that HAVE a source and are not downloaded
                        "missing_models" to all
                            .filter { it.hasSource && !downloader.isReady(it.id) }
                            .map { it.id },
                        "default_audio_model" to "whisper-large-v3-turbo-q5_0",
                        "audio_models" to all.filter { it.kind == "audio" }.map { it.id },
                        "kinds" to ModelCatalog.kinds.map { k ->
                            jsonOf("id" to k, "label" to ModelCatalog.kindLabel(k))
                        },
                    ),
                )
            }
            get("/v1/les/models") {
                val ctx = appContext
                if (ctx == null) {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@get
                }
                call.respond(
                    jsonOf(
                        "engine" to MiniCpmEngine.status(ctx),
                        "data" to MiniCpmEngine.installedModels(ctx),
                    )
                )
            }
            post("/v1/les/generate") {
                val ctx = appContext
                if (ctx == null) {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val body = try {
                    org.json.JSONObject(call.receiveText())
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "bad json: ${e.message}"))
                    return@post
                }
                val prompt = body.optString("prompt").trim()
                if (prompt.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "prompt is required"))
                    return@post
                }
                val installed = MiniCpmEngine.installedModels(ctx)
                val requested = body.optString("model").trim()
                val modelDir = if (requested.isNotBlank()) {
                    downloader.modelDir(requested)
                } else {
                    (installed.firstOrNull()?.get("model") as? String)
                        ?.let { File(it).parentFile }
                }
                if (modelDir == null || !modelDir.isDirectory) {
                    call.respond(
                        HttpStatusCode.ServiceUnavailable,
                        jsonOf(
                            "error" to "no LCO model installed",
                            "detail" to "Put the LCO GGUF + mmproj in models/<id>/ or import it, then retry.",
                        )
                    )
                    return@post
                }
                val result = withContext(heavyDispatcher) {
                    MiniCpmEngine.generate(
                        ctx = ctx,
                        modelDir = modelDir,
                        prompt = prompt,
                        maxTokens = body.optInt("max_tokens", 256),
                        slots = body.optInt("slots", MiniCpmArgs.DEFAULT_SLOTS),
                        context = body.optInt("context", MiniCpmArgs.DEFAULT_CONTEXT),
                        threads = body.optInt("threads", MiniCpmArgs.DEFAULT_THREADS),
                        temperature = body.optDouble("temperature", 0.2).toFloat(),
                        depth = body.optInt("depth", 1),
                    )
                }
                if (!result.ok) {
                    call.respond(
                        HttpStatusCode.ServiceUnavailable,
                        jsonOf(
                            "error" to "LES generation failed",
                            "detail" to result.error,
                            "text" to result.text,
                        )
                    )
                    return@post
                }
                call.respond(
                    jsonOf(
                        "text" to result.text,
                        "elapsed" to result.elapsedMs / 1000.0,
                        "max_tokens" to result.maxTokens,
                        "decode_tps" to result.decodeTps,
                        "model" to modelDir.name,
                        "engine" to "llama.cpp-omni-les",
                    )
                )
            }
            get("/v1/images/progress/{id}") {
                val id = call.parameters["id"] ?: ""
                val j = progress[id]
                if (j == null) {
                    call.respond(jsonOf("id" to id, "status" to "unknown", "step" to 0, "total" to 0, "percent" to 0))
                } else {
                    call.respond(
                        jsonOf(
                            "id" to j.id,
                            "status" to j.status.name.lowercase(),
                            "step" to j.step,
                            "total" to j.total,
                            "percent" to j.percent,
                        ),
                    )
                }
            }
            get("/v1/compatibility") {
                val store = compatStore
                if (store == null) {
                    call.respond(jsonOf("summary" to emptyMap<String, Any>(), "records" to emptyList<Any>()))
                    return@get
                }
                call.respond(
                    jsonOf(
                        "summary" to store.summary(),
                        "records" to store.list(100).map {
                            mapOf(
                                "state" to it.state, "engine" to it.engine,
                                "model_id" to it.modelId, "reason" to it.reason,
                                "elapsed_ms" to it.elapsedMs, "device" to it.device,
                                "soc" to it.soc, "sdk" to it.sdk, "ts" to it.timestamp,
                            )
                        },
                    ),
                )
            }
            get("/v1/jobs") {
                val limit = (call.request.queryParameters["limit"] ?: "100").toIntOrNull() ?: 100
                val jobs = jobStore?.list(limit.coerceIn(1, 500)) ?: emptyList()
                call.respond(
                    jsonOf(
                        "jobs" to jobs.map {
                            mapOf(
                                "id" to it.id, "kind" to it.kind, "state" to it.state,
                                "percent" to it.percent, "message" to it.message,
                                "error" to it.error, "started" to it.startedAt,
                                "finished" to it.finishedAt,
                            )
                        },
                    ),
                )
            }
            get("/v1/jobs/{id}") {
                val id = call.parameters["id"] ?: ""
                val vj = videoJobs[id]
                if (vj != null) {
                    call.respond(jsonOf(*videoSnapshot(vj).toList().toTypedArray()))
                    return@get
                }
                val rec = jobStore?.get(id)
                if (rec == null) {
                    call.respond(HttpStatusCode.NotFound, jsonOf("error" to "unknown job"))
                    return@get
                }
                call.respond(jsonOf(
                    "id" to rec.id, "kind" to rec.kind, "state" to rec.state,
                    "percent" to rec.percent, "message" to rec.message,
                    "error" to rec.error, "started" to rec.startedAt,
                    "finished" to rec.finishedAt,
                ))
            }
            post("/v1/jobs/{id}/cancel") {
                val id = call.parameters["id"] ?: ""
                val vj = videoJobs[id]
                if (vj != null) {
                    if (vj.state !in setOf("queued", "running")) {
                        call.respond(jsonOf("id" to id, "state" to vj.state, "cancelled" to false))
                        return@post
                    }
                    vj.cancel = true
                    vj.state = "cancelling"
                    call.respond(jsonOf("id" to id, "state" to "cancelling", "cancelled" to true))
                    return@post
                }
                call.respond(HttpStatusCode.NotFound, jsonOf("error" to "unknown job"))
            }
            get("/v1/tasks/{id}") {
                val id = call.parameters["id"] ?: ""
                val vj = videoJobs[id]
                if (vj == null) {
                    call.respond(HttpStatusCode.NotFound, jsonOf("error" to "task not found: $id"))
                    return@get
                }
                call.respond(jsonOf(*videoSnapshot(vj).toList().toTypedArray()))
            }
            post("/v1/tasks/{id}/cancel") {
                val id = call.parameters["id"] ?: ""
                val vj = videoJobs[id]
                if (vj == null) {
                    call.respond(HttpStatusCode.NotFound, jsonOf("error" to "video job not found: $id"))
                    return@post
                }
                if (vj.state !in setOf("queued", "running")) {
                    call.respond(jsonOf("id" to id, "state" to vj.state, "cancelled" to false))
                    return@post
                }
                vj.cancel = true
                vj.state = "cancelling"
                call.respond(jsonOf("id" to id, "state" to "cancelling", "cancelled" to true))
            }
            post("/v1/video/analyze") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val workDir = File(ctx.cacheDir, "video_job_${System.nanoTime()}")
                if (!workDir.mkdirs()) {
                    call.respond(HttpStatusCode.InternalServerError,
                        jsonOf("error" to "cannot create work directory"))
                    return@post
                }
                var uploadedVideo: File? = null
                var originalName = "video.mp4"
                var transcriptBytes: ByteArray? = null
                var transcriptName = ""
                val fields = LinkedHashMap<String, String>()
                var tooLarge = false
                var started = false
                try {
                    if (!call.request.contentType().match(ContentType.MultiPart.FormData)) {
                        call.respond(HttpStatusCode.BadRequest,
                            jsonOf("error" to "video analyze expects multipart/form-data"))
                        return@post
                    }
                    call.receiveMultipart().forEachPart { part ->
                        when (part) {
                            is PartData.FileItem -> when (part.name) {
                                "file" -> {
                                    originalName = part.originalFileName ?: "video.mp4"
                                    val ext = safeExtension(originalName.substringAfterLast('.', ""))
                                    if (ext !in VideoAnalyzer.allowedExtensions) {
                                        throw IllegalArgumentException("Unsupported format: .$ext")
                                    }
                                    val target = File(workDir, "input.$ext")
                                    var total = 0L
                                    part.streamProvider().use { input ->
                                        target.outputStream().use { out ->
                                            val buf = ByteArray(256 * 1024)
                                            while (true) {
                                                val n = input.read(buf)
                                                if (n <= 0) break
                                                total += n
                                                if (total > VideoAnalyzer.maxUploadBytes()) {
                                                    tooLarge = true
                                                    break
                                                }
                                                out.write(buf, 0, n)
                                            }
                                        }
                                    }
                                    if (tooLarge) target.delete() else uploadedVideo = target
                                }
                                "transcript_file" -> {
                                    transcriptName = part.originalFileName ?: "transcript.json"
                                    transcriptBytes = part.streamProvider().use { it.readBytes() }
                                }
                                else -> {}
                            }
                            is PartData.FormItem -> {
                                if (part.value.length <= 4096) fields[part.name ?: ""] = part.value
                            }
                            else -> {}
                        }
                        part.dispose()
                    }
                    if (tooLarge) {
                        call.respond(HttpStatusCode.PayloadTooLarge, jsonOf("error" to "File too large"))
                        return@post
                    }
                    val videoFile = uploadedVideo
                    if (videoFile == null || !videoFile.isFile || videoFile.length() == 0L) {
                        call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing file"))
                        return@post
                    }
                    val options = try {
                        VideoOptions.parse(fields)
                    } catch (e: IllegalArgumentException) {
                        call.respond(HttpStatusCode.BadRequest, jsonOf("error" to (e.message ?: "bad options")))
                        return@post
                    }
                    val ocrModel = options.ocrModel.trim().lowercase()
                    if (ocrModel.isNotBlank() && ocrModel != "auto" &&
                        ocrModel != XiaomiOcrEngine.MODEL_ID) {
                        call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                            "error" to "model not available on Android",
                            "detail" to "${options.ocrModel} is PC-only. Android OCR provides " +
                                "${XiaomiOcrEngine.MODEL_ID}.",
                        ))
                        return@post
                    }
                    val transcriptSegments = transcriptBytes?.let { bytes ->
                        try {
                            val text = bytes.toString(Charsets.UTF_8)
                            val parsed = VideoAnalysis.parseTranscript(text, transcriptName)
                            if (parsed.isEmpty()) throw IllegalArgumentException("empty transcript")
                            parsed
                        } catch (e: Exception) {
                            call.respond(HttpStatusCode.BadRequest, jsonOf(
                                "error" to "could not parse transcript_file (JSON or SRT): ${e.message}"))
                            return@post
                        }
                    }
                    val rid = fields["request_id"]?.trim().orEmpty().ifEmpty {
                        "vid-" + UUID.randomUUID().toString().replace("-", "").take(8)
                    }
                    val job = VideoJob(rid, options.mode, options.order)
                    videoJobs[rid] = job
                    jobStore?.start(rid, "video_analyze", 100)
                    started = true
                    videoScope.launch {
                        KeepAwake.during {
                            videoMutex.withLock {
                                runVideoJob(ctx, job, videoFile, workDir, options,
                                    transcriptSegments, originalName)
                            }
                        }
                    }
                    call.respond(HttpStatusCode.Accepted, jsonOf(
                        "task_id" to rid, "id" to rid, "request_id" to rid,
                        "state" to "queued", "mode" to options.mode,
                        "order" to options.order,
                        "status_url" to "/v1/tasks/$rid", "job_url" to "/v1/jobs/$rid",
                    ))
                } catch (e: IllegalArgumentException) {
                    val msg = e.message ?: "unsupported"
                    val status = if (msg.startsWith("Unsupported format")) {
                        HttpStatusCode.UnsupportedMediaType
                    } else HttpStatusCode.BadRequest
                    call.respond(status, jsonOf("error" to msg))
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.InternalServerError,
                        jsonOf("error" to "upload failed: ${e.message}"))
                } finally {
                    if (!started) runCatching { workDir.deleteRecursively() }
                }
            }
            get("/v1/runtime-catalog") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@get
                }
                call.respond(anyToJson(RuntimePackManager.status(ctx)))
            }
            post("/v1/runtime-catalog/{id}/install") {
                val id = call.parameters["id"] ?: ""
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val body = runCatching { JSONObject(call.receiveText().ifBlank { "{}" }) }.getOrDefault(JSONObject())
                if (!body.optBoolean("confirm", false)) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "install requires confirm=true"))
                    return@post
                }
                try {
                    val record = RuntimePackManager.install(ctx, id)
                    call.respond(anyToJson(mapOf(
                        "installed" to record,
                        "catalog" to RuntimePackManager.status(ctx),
                    )))
                } catch (e: IllegalArgumentException) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to (e.message ?: "bad runtime package")))
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadGateway, jsonOf("error" to "runtime download failed: ${e.message}"))
                }
            }
            // Blender runs on the PC: forward when a PC server is set, else 503.
            get("/v1/blender/status") { call.forwardBlender("GET", call.request.uri) }
            get("/v1/blender/scene") { call.forwardBlender("GET", call.request.uri) }
            get("/v1/blender/objects") { call.forwardBlender("GET", call.request.uri) }
            get("/v1/3d/formats") { call.forwardBlender("GET", call.request.uri) }
            post("/v1/blender/execute") {
                call.forwardBlender("POST", "/v1/blender/execute", call.receiveText())
            }
            post("/v1/blender/screenshot") {
                call.forwardBlender("POST", "/v1/blender/screenshot", call.receiveText())
            }
            post("/v1/blender/import") {
                call.forwardBlender("POST", "/v1/blender/import", call.receiveText())
            }
            post("/v1/blender/export") {
                call.forwardBlender("POST", "/v1/blender/export", call.receiveText())
            }
            get("/v1/models/find") {
                val q = call.request.queryParameters["q"] ?: ""
                val limit = (call.request.queryParameters["limit"] ?: "15").toIntOrNull() ?: 15
                if (q.isBlank()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing q"))
                    return@get
                }
                try {
                    val url = java.net.URL(
                        "https://huggingface.co/api/models?search=" +
                            java.net.URLEncoder.encode(q, "UTF-8") + "&limit=" + limit
                    )
                    val conn = url.openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 8000
                    conn.readTimeout = 12000
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    conn.disconnect()
                    val arr = org.json.JSONArray(body)
                    val out = ArrayList<JsonElement>()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        out.add(
                            jsonOf(
                                "id" to o.optString("id"),
                                "downloads" to o.optInt("downloads"),
                                "likes" to o.optInt("likes"),
                                "pipeline_tag" to o.optString("pipeline_tag"),
                                "library" to o.optString("library_name"),
                            )
                        )
                    }
                    call.respond(jsonOf("query" to q, "count" to out.size, "models" to out))
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadGateway, jsonOf("error" to (e.message ?: "hf search failed")))
                }
            }
// Custom model: the user provides a direct URL (GGUF/ONNX/bin/safetensors)
// and the model is stored in models/<name>/ and downloaded immediately.
            post("/v1/models/add") {
                val body = call.receiveText()
                fun field(k: String): String? =
                    Regex("\"$k\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
                val url = field("url")
                if (url.isNullOrBlank()) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        jsonOf("error" to "missing url (direct file URL, e.g. HF resolve/main/...)"),
                    )
                    return@post
                }
                val name = field("name")
                    ?: url.substringAfterLast('/').substringBefore('?').substringBeforeLast('.')
                val kind = field("kind") ?: "custom"
                try {
                    val asset = downloader.addCustom(name, kind, url, field("label") ?: "")
                    call.respond(
                        jsonOf(
                            "id" to asset.id,
                            "name" to asset.id,
                            "kind" to asset.kind,
                            "state" to "downloading",
                            "path" to File(downloader.modelsDir(), asset.id).absolutePath,
                        ),
                    )
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to (e.message ?: "add failed")))
                }
            }
            post("/v1/models/import") {
                val ctx = appContext
                if (ctx == null) {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                var temp: File? = null
                var fileName = "model.bin"
                var name = ""
                var kind = "custom"
                var engine = "custom"
                call.receiveMultipart().forEachPart { part ->
                    when (part) {
                        is PartData.FileItem -> if (part.name == "file") {
                            fileName = part.originalFileName ?: "model.bin"
                            val target = File(ctx.cacheDir, "model-upload-${UUID.randomUUID()}.bin")
                            temp = target
                            withContext(Dispatchers.IO) {
                                part.streamProvider().use { input ->
                                    target.outputStream().use { output ->
                                        val buffer = ByteArray(1 shl 20)
                                        var total = 0L
                                        while (true) {
                                            val read = input.read(buffer)
                                            if (read < 0) break
                                            total += read
                                            if (total > MAX_REQUEST_BYTES) {
                                                throw IllegalArgumentException(
                                                    "model upload exceeds ${MAX_REQUEST_BYTES / (1024 * 1024)} MB")
                                            }
                                            output.write(buffer, 0, read)
                                        }
                                    }
                                }
                            }
                        }
                        is PartData.FormItem -> when (part.name) {
                            "name" -> name = part.value
                            "kind" -> kind = part.value
                            "engine" -> engine = part.value
                            else -> {}
                        }
                        else -> {}
                    }
                    part.dispose()
                }
                val upload = temp
                if (upload == null || upload.length() == 0L) {
                    upload?.delete()
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "empty file"))
                    return@post
                }
                try {
                    val asset = downloader.importLocalStream(
                        name = name.ifBlank { fileName.substringBeforeLast('.') },
                        kind = kind, engine = engine, fileName = fileName,
                        input = upload.inputStream(), declaredBytes = upload.length(),
                    )
                    call.respond(jsonOf(
                        "id" to asset.id, "name" to asset.id, "kind" to asset.kind,
                        "engine" to asset.engine, "size_mb" to asset.sizeMb,
                        "installed" to downloader.isReady(asset.id),
                        "path" to File(downloader.modelsDir(), asset.id).absolutePath,
                    ))
                } catch (e: Exception) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        jsonOf("error" to (e.message ?: "import failed")))
                } finally {
                    upload.delete()
                }
            }
            get("/v1/models/custom") {
                val root = downloader.modelsDir()
                val rows = downloader.customAssets().map { a ->
                    jsonOf(
                        "id" to a.id,
                        "name" to a.id,
                        "kind" to a.kind,
                        "url" to a.url,
                        "size_mb" to downloader.installedSizeMb(a.id),
                        "installed" to downloader.isReady(a.id),
                        "state" to (downloader.progress(a.id)?.state?.name?.lowercase() ?: "idle"),
                        "path" to File(root, a.id).absolutePath,
                    )
                }
                call.respond(jsonOf("models" to rows, "models_dir" to root.absolutePath))
            }
            post("/v1/models/delete") {
                val body = call.receiveText()
                val name = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                    ?: Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                if (name.isNullOrBlank() || name.contains("/") || name.contains("\\") || name == "..") {
                    return@post call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "invalid model name"))
                }
                if (ModelCatalog.find(name) != null) {
                    return@post call.respond(
                        HttpStatusCode.BadRequest,
                        jsonOf("error" to "catalog model: use uninstall instead"),
                    )
                }
                if (downloader.findAsset(name) == null) {
                    return@post call.respond(HttpStatusCode.NotFound, jsonOf("error" to "model not found: $name"))
                }
                val ok = downloader.uninstall(name)
                call.respond(jsonOf("name" to name, "removed" to ok))
            }
            get("/v1/models/catalog") {
                val rows = downloader.allAssets().map { a ->
                    val p = downloader.progress(a.id)
                    jsonOf(
                        "id" to a.id,
                        "kind" to a.kind,
                        "kind_label" to ModelCatalog.kindLabel(a.kind),
                        "label" to a.label,
                        "description" to a.note,
                        "engine" to a.engine,
                        "note" to a.note,
                        "custom" to a.custom,
                        "runs_on_device" to a.runsOnDevice,
                        "size_mb" to a.sizeMb,
                        "size_gb" to (a.sizeMb / 1024.0),
                        "files" to a.files.map { it.path },
                        "installed" to downloader.isReady(a.id),
                        "installed_gb" to (downloader.installedSizeMb(a.id) / 1024.0),
                        "install_state" to (p?.state?.name?.lowercase() ?: if (downloader.isReady(a.id)) "done" else "idle"),
                        "install_progress" to (p?.percent ?: 0),
                        "install_error" to (p?.error ?: ""),
                        "url" to a.url,
                        "has_source" to a.hasSource,
                        "downloadable" to a.hasSource,
                    )
                }
                call.respond(
                    jsonOf(
                        "models" to rows,
                        "kinds" to ModelCatalog.kinds.map { k ->
                            jsonOf("id" to k, "label" to ModelCatalog.kindLabel(k))
                        },
                    ),
                )
            }
            get("/v1/models/progress/{id}") {
                val id = call.parameters["id"] ?: ""
                val p = downloader.progress(id)
                    ?: return@get call.respond(
                        jsonOf("id" to id, "state" to "idle", "percent" to 0, "bytes_done" to 0, "bytes_total" to 0),
                    )
                call.respond(
                    jsonOf(
                        "id" to id,
                        "state" to p.state.name.lowercase(),
                        "percent" to p.percent,
                        "bytes_done" to p.bytesDone,
                        "bytes_total" to p.bytesTotal,
                        "file_index" to p.fileIndex,
                        "file_count" to p.fileCount,
                        "error" to p.error,
                    ),
                )
            }
            get("/v1/models/status/{id}") {
                val id = call.parameters["id"] ?: ""
                val asset = downloader.findAsset(id)
                    ?: return@get call.respond(HttpStatusCode.NotFound,
                        jsonOf("error" to "unknown model id: $id"))
                call.respond(
                    jsonOf(
                        "id" to asset.id,
                        "kind" to asset.kind,
                        "kind_label" to ModelCatalog.kindLabel(asset.kind),
                        "engine" to asset.engine,
                        "label" to asset.label,
                        "installed" to downloader.isReady(id),
                        "installed_mb" to downloader.installedSizeMb(id),
                        "path" to downloader.modelDir(id).absolutePath,
                        "state" to (downloader.progress(id)?.state?.name?.lowercase() ?: "idle"),
                        "error" to (downloader.progress(id)?.error ?: ""),
                    ),
                )
            }
            post("/v1/models/verify/{id}") {
                val id = call.parameters["id"] ?: ""
                val asset = downloader.findAsset(id)
                    ?: return@post call.respond(HttpStatusCode.NotFound,
                        jsonOf("error" to "unknown model id: $id"))
                call.respond(
                    jsonOf(
                        "id" to asset.id,
                        "verified" to downloader.isReady(id),
                        "method" to "READY manifest: every listed file exists and is non-empty",
                        "installed_mb" to downloader.installedSizeMb(id),
                    ),
                )
            }
            post("/v1/models/cancel") {                val body = call.receiveText()
                val id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                    ?: return@post call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing id"))
                downloader.cancel(id)
                call.respond(jsonOf("id" to id, "state" to "cancelled"))
            }
            post("/v1/models/install") {
                val body = call.receiveText()
                val id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                    ?: return@post call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing id"))
                val asset = downloader.findAsset(id)
                    ?: return@post call.respond(HttpStatusCode.NotFound, jsonOf("error" to "unknown model id: $id"))
                if (!asset.hasSource) {
                    return@post call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "no verified source for $id"))
                }
                try {
                    downloader.enqueue(asset)
                    call.respond(jsonOf("id" to id, "state" to "downloading", "size_mb" to asset.sizeMb))
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to (e.message ?: "enqueue failed")))
                }
            }
            post("/v1/models/uninstall") {
                val body = call.receiveText()
                val id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                    ?: return@post call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing id"))
                if (downloader.findAsset(id) == null) {
                    return@post call.respond(HttpStatusCode.NotFound, jsonOf("error" to "unknown model id: $id"))
                }
                val ok = downloader.uninstall(id)
                call.respond(jsonOf("id" to id, "removed" to ok))
            }
            post("/v1/batch") {
                val body = call.receiveText()
                val req = try { wireJson.decodeFromString<BatchReq>(body) } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "body must be JSON"))
                    return@post
                }
                if (req.jobs.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "no jobs"))
                    return@post
                }
                if (req.jobs.size > MAX_BATCH_JOBS) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "too many jobs", "max" to MAX_BATCH_JOBS))
                    return@post
                }
                val bid = req.request_id.ifEmpty { UUID.randomUUID().toString() }
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val bs = BatchState(bid, req.jobs.size, req.stop_on_error)
                batchState[bid] = bs
                launch(heavyDispatcher) {
                    for ((i, job) in req.jobs.withIndex()) {
                        if (bs.cancelled) { bs.state = "cancelled"; break }
                        runBatchJob(bid, i, job, ctx)
                        if (bs.state == "error" && bs.stopOnError) break
                    }
                    if (bs.state == "running") bs.state = "done"
                    bs.percent = 100
                }
                call.respond(jsonOf("id" to bid, "state" to "running", "total" to req.jobs.size,
                    "request_id" to bid))
            }
            get("/v1/batch/{id}") {
                val id = call.parameters["id"] ?: ""
                val bs = batchState[id] ?: return@get call.respond(
                    HttpStatusCode.NotFound, jsonOf("error" to "unknown batch"))
                call.respond(jsonOf(
                    "id" to bs.id, "state" to bs.state, "total" to bs.total, "done" to bs.done,
                    "percent" to bs.percent, "message" to bs.message, "error" to bs.error,
                    "results" to bs.results,
                ))
            }
            post("/v1/batch/{id}/cancel") {
                val id = call.parameters["id"] ?: ""
                val bs = batchState[id] ?: return@post call.respond(
                    HttpStatusCode.NotFound, jsonOf("error" to "unknown batch"))
                bs.cancelled = true
                call.respond(jsonOf("id" to id, "state" to "cancelling", "cancelled" to true))
            }
            get("/v1/settings") {
                val rt = Runtime.getRuntime()
                call.respond(
                    jsonOf(
                        "version" to "android-${BuildConfig.VERSION_NAME}",
                        "port" to SERVER_PORT,
                        "whisper_url" to "local (JNI libwhisper_jni.so)",
                        "models_dir" to downloader.modelsDir().absolutePath,
                        "default_image_model" to "lcm-sd15-onnx",
                        "audio_models" to downloader.allAssets().filter { it.kind == "audio" }.map { it.id },
                        "device_tier" to (appContext?.let { HardwareProfile.deviceTier(it) } ?: "unknown"),
                        "thermal_status" to (appContext?.let { HardwareProfile.thermalStatus(it) } ?: 0),
                        "auth_enabled" to AppConfig.authToken.isNotEmpty(),
                        "engines" to jsonOf(
                            "torch" to false,
                            "cuda" to false,
                            "onnxruntime" to true,
                            "whisper_native" to WhisperLib.isAvailable(),
                            "ffmpeg" to (appContext?.let { FfmpegEngine.status(it) }
                                ?: mapOf("available" to false)),
                            "sd" to (appContext?.let { SdEngine.status(it) }
                                ?: mapOf("available" to false)),
                            "les" to (appContext?.let { MiniCpmEngine.status(it) }
                                ?: mapOf("available" to false)),
                            "rust_bridge" to mapOf(
                                "available" to LwNative.available(),
                                "abi" to LwNative.abiVersion(),
                            ),
                            "java_heap_free_mb" to (rt.freeMemory() / 1048576),
                            "java_heap_max_mb" to (rt.maxMemory() / 1048576),
                        ),
                    ),
                )
            }
            // --------------------------------------------------------------- live sessions
            // Live transcripts are always local: the forwarding interceptor above
            // bypasses /v1/live/* so these handlers run on the phone, never on a
            // remote PC that would have no matching session.
            post("/v1/live/sessions") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError,
                        jsonOf("error" to "no app context", "detail" to "no app context"))
                    return@post
                }
                val body = try {
                    JSONObject(call.receiveText().ifBlank { "{}" })
                } catch (_: Exception) {
                    JSONObject()
                }
                try {
                    val result = LiveSessionStore.create(
                        ctx,
                        language = body.optString("language", ""),
                        model = body.optString("model", "turbo"),
                        label = body.optString("label", ""),
                    )
                    call.respond(anyToJson(result))
                } catch (e: Exception) {
                    val (code, err) = liveHttpError(e)
                    call.respond(code, err)
                }
            }
            post("/v1/live/sessions/{sid}/append") {
                val sid = call.parameters["sid"] ?: ""
                val body = try {
                    JSONObject(call.receiveText().ifBlank { "{}" })
                } catch (_: Exception) {
                    JSONObject()
                }
                try {
                    val result = LiveSessionStore.append(
                        sid,
                        source = body.optString("source", ""),
                        text = body.optString("text", ""),
                        itemId = body.optString("item_id", ""),
                        elapsedMs = body.optLong("elapsed_ms", 0L),
                    )
                    call.respond(anyToJson(result))
                } catch (e: Exception) {
                    val (code, err) = liveHttpError(e)
                    call.respond(code, err)
                }
            }
            post("/v1/live/sessions/{sid}/close") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError,
                        jsonOf("error" to "no app context", "detail" to "no app context"))
                    return@post
                }
                val sid = call.parameters["sid"] ?: ""
                try {
                    call.respond(anyToJson(LiveSessionStore.close(ctx, sid)))
                } catch (e: Exception) {
                    val (code, err) = liveHttpError(e)
                    call.respond(code, err)
                }
            }
            get("/v1/live/sessions/{sid}") {
                val sid = call.parameters["sid"] ?: ""
                try {
                    call.respond(anyToJson(LiveSessionStore.status(sid)))
                } catch (e: Exception) {
                    val (code, err) = liveHttpError(e)
                    call.respond(code, err)
                }
            }
// Media Tools: implemented on-device via MediaCodec / MediaMuxer / LAME
// (see MediaTools.kt). No external ffmpeg binary is shipped; the
// /v1/ffmpeg/{op} endpoints cover info, convert-image, convert-audio,
// convert-video (remux), extract-audio, trim and compress.
            get("/v1/outputs") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError,
                        jsonOf("error" to "no app context"))
                    return@get
                }
                val limit = (call.request.queryParameters["limit"] ?: "200").toIntOrNull() ?: 200
                val files = OutputStore.list(ctx, null, limit.coerceIn(1, 1000))
                val rows = files.map { f ->
                    jsonOf(
                        "name" to f.name,
                        "kind" to f.kind,
                        "size" to f.size,
                        "mtime" to f.lastModified / 1000,
                        "modified" to f.lastModified / 1000,
                        "path" to f.path,
                        "url" to "/v1/outputs/${f.path}",
                        "prompt" to f.meta["prompt"],
                        "seed" to f.meta["seed"]?.toLongOrNull(),
                        "steps" to f.meta["steps"]?.toIntOrNull(),
                        "elapsed" to f.meta["elapsed"]?.toDoubleOrNull(),
                        "dims" to f.meta["size"],
                        "model" to f.meta["model"],
                    )
                }
                call.respond(
                    jsonOf(
                        "dir" to OutputStore.root(ctx).absolutePath,
                        "count" to rows.size,
                        "engine" to "android-outputs",
                        "outputs" to rows,
                        "files" to rows,
                    ),
                )
            }
            get("/v1/outputs/{rel...}") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError,
                        jsonOf("error" to "no app context"))
                    return@get
                }
                val rel = call.parameters.getAll("rel")?.joinToString("/") ?: ""
                val rootDir = OutputStore.root(ctx).canonicalFile
                val target = File(rootDir, rel).canonicalFile
                if (!target.path.startsWith(rootDir.path + File.separator) || !target.isFile) {
                    call.respond(HttpStatusCode.NotFound, jsonOf("error" to "not found"))
                    return@get
                }
                call.respondFile(target)
            }
            delete("/v1/outputs/{rel...}") {
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError,
                        jsonOf("error" to "no app context"))
                    return@delete
                }
                val rel = call.parameters.getAll("rel")?.joinToString("/") ?: ""
                val rootDir = OutputStore.root(ctx).canonicalFile
                val target = File(rootDir, rel).canonicalFile
                if (!target.path.startsWith(rootDir.path + File.separator) || !target.isFile) {
                    call.respond(HttpStatusCode.NotFound, jsonOf("error" to "not found"))
                    return@delete
                }
                val ok = OutputStore.delete(target)
                call.respond(jsonOf("removed" to rel, "ok" to ok))
            }
            get("/v1/ffmpeg/presets") {
                call.respond(MediaTools.presetsJson())
            }
            post("/v1/ffmpeg/{op}") {
                val op = call.parameters["op"] ?: ""
                var bytes = ByteArray(0)
                var filename = "input"
                var preset = ""
                var startS = ""
                var endS = ""
                var quality = "0"
                var requestId = ""
                val ffArgs = mutableListOf<String>()
                var outputExt = ""
                call.receiveMultipart().forEachPart { part ->
                    when (part) {
                        is PartData.FileItem -> if (part.name == "file") {
                            filename = part.originalFileName ?: "input"
                            bytes = part.provider().readBytes()
                        }
                        is PartData.FormItem -> when (part.name) {
                            "preset" -> preset = part.value
                            "start" -> startS = part.value
                            "end" -> endS = part.value
                            "quality" -> quality = part.value
                            "request_id" -> requestId = part.value
                            "arg" -> ffArgs.add(part.value)
                            "output_ext" -> outputExt = part.value
                            else -> {}
                        }
                        else -> {}
                    }
                    part.dispose()
                }
                if (bytes.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "Empty file"))
                    return@post
                }
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val suffix = "." + safeExtension(filename.substringAfterLast('.', "bin"))
                val tmp = File(ctx.cacheDir, "ffmpeg_in_${System.currentTimeMillis()}$suffix")
                val httpRid = requestId.ifEmpty { UUID.randomUUID().toString() }
                try {
                    tmp.writeBytes(bytes)
                    lastHeavyUse = System.currentTimeMillis()
                    if (op == "run") {
                        FfmpegArgs.problem(ffArgs)?.let { reason ->
                            call.respond(HttpStatusCode.BadRequest, jsonOf(
                                "error" to "ffmpeg arguments refused", "detail" to reason))
                            return@post
                        }
                        val ext = safeExtension(outputExt)
                        val out = File(ctx.cacheDir, "ffmpeg_out_${System.currentTimeMillis()}.$ext")
                        val resolved = FfmpegArgs.command(ffArgs, tmp.absolutePath, out.absolutePath)
                        val res = withContext(heavyDispatcher) { FfmpegEngine.run(ctx, resolved) }
                        if (res == null) {
                            call.respond(HttpStatusCode.BadRequest, jsonOf(
                                "error" to "ffmpeg binary not available",
                                "detail" to "Install an ffmpeg executable or use the MediaCodec operations."))
                            return@post
                        }
                        if (res.exitCode != 0) {
                            call.respond(HttpStatusCode.BadRequest, jsonOf(
                                "error" to "ffmpeg failed (exit ${res.exitCode})",
                                "detail" to res.output.takeLast(1200)))
                            return@post
                        }
                        if (!out.isFile) {
                            // Commands like `-version` or `-i file` succeed without
                            // writing an output; return their text instead.
                            call.respond(jsonOf(
                                "request_id" to httpRid,
                                "engine" to "ffmpeg",
                                "info" to res.output.takeLast(4000),
                                "outputs" to emptyList<Any>(),
                            ))
                            return@post
                        }
                        val bytesOut = out.readBytes()
                        out.delete()
                        val kind = when (ext) {
                            "mp4", "mkv", "webm", "mov" -> "video"
                            "mp3", "wav", "m4a", "ogg", "opus", "flac", "aac" -> "audio"
                            "jpg", "jpeg", "png", "webp" -> "image"
                            else -> "file"
                        }
                        val meta = runCatching {
                            OutputStore.store(ctx, kind, ".$ext", bytesOut, httpRid)
                        }.getOrNull()
                        call.respond(jsonOf(
                            "file" to android.util.Base64.encodeToString(bytesOut, android.util.Base64.NO_WRAP),
                            "filename" to "ffmpeg-output.$ext",
                            "request_id" to httpRid,
                            "engine" to "ffmpeg",
                            "outputs" to outputList(meta),
                            "info" to mapOf("size" to bytesOut.size),
                        ))
                        return@post
                    }
                    val result = withContext(heavyDispatcher) {
                        when (op) {
                            "info" -> null to MediaTools.info(tmp)
                            "convert-image" -> MediaTools.convertImage(
                                tmp, preset.ifEmpty { "jpg-95" }, quality.toIntOrNull() ?: 0) to null
                            "convert-audio" -> MediaTools.convertAudio(
                                tmp, preset.ifEmpty { "aac-192" }) to null
                            "convert-video" -> MediaTools.remux(
                                tmp, preset.ifEmpty { "mp4-h264" }) to null
                            "extract-audio" -> MediaTools.extractAudio(
                                tmp, preset.ifEmpty { "aac-192" }) to null
                            "trim" -> MediaTools.trim(
                                tmp,
                                startS.toDoubleOrNull() ?: 0.0,
                                endS.toDoubleOrNull() ?: 0.0) to null
                            "compress" -> MediaTools.compress(tmp, preset.ifEmpty { "web-720p" }) to null
                            else -> throw MediaTools.Unsupported("unknown operation: $op")
                        }
                    }
                    val (fileOut, infoOut) = result
                    if (fileOut == null) {
                        call.respond(jsonOf("info" to infoOut, "request_id" to httpRid))
                        return@post
                    }
                    val info = mapOf(
                        "duration" to null,
                        "size" to fileOut.bytes.size,
                        "format" to fileOut.mime,
                    )
                    val outKind = when {
                        fileOut.mime.startsWith("audio/") -> "audio"
                        fileOut.mime.startsWith("video/") -> "video"
                        else -> "image"
                    }
                    call.respond(
                        jsonOf(
                            "file" to android.util.Base64.encodeToString(fileOut.bytes, android.util.Base64.NO_WRAP),
                            "filename" to fileOut.name,
                            "elapsed" to 0,
                            "request_id" to httpRid,
                            "engine" to "android-mediacodec",
                            "outputs" to outputList(
                                runCatching {
                                    OutputStore.store(ctx, outKind, "." + fileOut.name.substringAfterLast('.'),
                                                      fileOut.bytes, httpRid)
                                }.getOrNull()),
                            "info" to info,
                        ),
                    )
                } catch (e: MediaTools.Unsupported) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "unsupported operation",
                        "detail" to (e.message ?: "unsupported operation")))
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf(
                        "error" to "ffmpeg operation failed: ${e.message}"))
                } finally {
                    try { tmp.delete() } catch (_: Exception) { /* cleanup */ }
                }
            }
            post("/v1/images/generations") {
                val req = wireJson.decodeFromString<GenerationReq>(call.receiveText())
                if (req.n !in 1..4) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "n must be 1..4"))
                    return@post
                }
                val (w, h) = parseSize(req.size) ?: run {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "bad size, expected WxH"))
                    return@post
                }
                if (maxOf(w, h) > MAX_CANVAS_PX) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "canvas too large"))
                    return@post
                }
                val rid = req.request_id.ifEmpty { UUID.randomUUID().toString() }
                val steps = mobileSteps(req.quality, req.steps).coerceIn(1, 8)
                val modelId = req.model.ifEmpty { "lcm-sd15-onnx" }
                if (!downloader.isReady(modelId)) {
                    throw ModelWillNotLoadError("model $modelId not downloaded (see ModelDownloader)", -1, -1)
                }
                if (downloader.findAsset(modelId)?.runsOnDevice == false) {
                    throw ModelWillNotLoadError(
                        "$modelId cannot run on this phone yet; choose lcm-sd15-onnx", -1, -1)
                }
                val ctx = appContext
                if (ctx == null) {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val modelDir = downloader.modelDir(modelId)
                lastImageUse = System.currentTimeMillis()
                lastHeavyUse = lastImageUse
                val startedAt = System.currentTimeMillis()
                val baseSeed = ((req.seed ?: (System.nanoTime() and GenerateMath.MAX_SEED)) and GenerateMath.MAX_SEED)
                val seeds = GenerateMath.seeds(baseSeed, req.n)
                // A GGUF/safetensors checkpoint is a stable-diffusion.cpp model,
                // not an ONNX LCM bundle. It used to be listed but unusable.
                val asset = downloader.findAsset(modelId)
                val sdWeights = modelDir.walkTopDown().firstOrNull { file ->
                    file.isFile && listOf(".gguf", ".safetensors", ".ckpt", ".pt")
                        .any { file.name.endsWith(it, ignoreCase = true) }
                }
                val sdEngineAsset = asset?.engine?.let { engine ->
                    engine.contains("stable-diffusion", ignoreCase = true) ||
                        engine.equals("sd.cpp", ignoreCase = true)
                } == true
                val useSd = sdWeights != null && sdEngineAsset && SdEngine.binary(ctx) != null
                // Serialize the heavy path: init + UNet steps.
                progressStart(rid, req.n)
                val generated = try {
                    withContext(heavyDispatcher) {
                    if (useSd) {
                        val out = java.io.File(ctx.cacheDir, "sd-$rid.png")
                        val images = ArrayList<String>(req.n)
                        val sdSteps = (req.steps ?: 20).coerceIn(1, 50)
                        val cfg = req.guidance.coerceIn(1.0f, 20.0f)
                        for (i in 0 until req.n) {
                            val result = SdEngine.run(
                                ctx,
                                SdArgs.txt2img(
                                    model = sdWeights!!,
                                    prompt = req.prompt,
                                    negative = req.negative_prompt,
                                    out = out,
                                    width = w.coerceIn(256, 1024),
                                    height = h.coerceIn(256, 1024),
                                    steps = sdSteps,
                                    cfgScale = cfg,
                                    seed = seeds[i],
                                ),
                            )
                            if (result == null || result.exitCode != 0 || !out.isFile) {
                                throw ModelWillNotLoadError(
                                    "sd.cpp failed: " + (result?.output?.takeLast(300) ?: "no binary"),
                                    -1, -1)
                            }
                            images.add(android.util.Base64.encodeToString(
                                out.readBytes(), android.util.Base64.NO_WRAP))
                            out.delete()
                        }
                        Triple("${w}x${h}", images, "sd.cpp")
                    } else {
                    switchTo("image", modelId)
                    if (!LcmOnnxEngine.isReady()) {
                        requireMemory(1400, "the LCM image engine")
                        requireThermal(ctx)
                        manager.setLoading(modelId, true)
                        try {
                            if (!LcmOnnxEngine.init(ctx, modelDir)) {
                                throw ModelWillNotLoadError("LCM engine init failed: " + LcmOnnxEngine.lastError, -1, -1)
                            }
                        } finally {
                            manager.setLoading(modelId, false)
                        }
                    }
                    // The ONNX engine is square; use the larger side and report the
                    // actual size (the requested WxH may be non-square or > 512).
                    val side = lcmSize(maxOf(w, h))
                    val images = ArrayList<String>(req.n)
                    for (i in 0 until req.n) {
                        val bmp = LcmOnnxEngine.generate(
                            req.prompt, req.negative_prompt, req.guidance, steps, side,
                            seed = seeds[i],
                        )
                        if (bmp == null) {
                            EngineRelease.releaseLcm()
                            throw ModelWillNotLoadError("LCM generation failed: " + LcmOnnxEngine.lastError, -1, -1)
                        }
                        val baos = java.io.ByteArrayOutputStream()
                        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
                        images.add(android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP))
                        bmp.recycle()
                    }
                    // Keep the engine resident; the idle unloader releases it.
                    Triple("${side}x${side}", images, "onnx-lcm")
                    }
                    }
                } catch (e: Exception) {
                    progressError(rid)
                    throw e
                }
                progressDone(rid)
                val (actualSize, images, engineName) = generated
                val elapsed = (System.currentTimeMillis() - startedAt) / 1000.0
                val perImage = elapsed / req.n
                val actualSteps = if (useSd) (req.steps ?: 20).coerceIn(1, 50) else steps
                call.respond(
                    jsonOf(
                        "created" to System.currentTimeMillis() / 1000,
                        "data" to images.map { jsonOf("b64_json" to it) },
                        "request_id" to rid,
                        "steps" to actualSteps,
                        "seed" to seeds.first(),
                        "seeds" to seeds,
                        "elapsed" to elapsed,
                        "size" to actualSize,
                        "requested_size" to "${w}x${h}",
                        "engine" to engineName,
                        "outputs" to images.mapIndexedNotNull { i, b64 ->
                            storeB64(
                                "image", ".png", b64, rid,
                                mapOf(
                                    "prompt" to req.prompt,
                                    "negative_prompt" to req.negative_prompt,
                                    "seed" to seeds[i],
                                    "steps" to actualSteps,
                                    "size" to actualSize,
                                    "elapsed" to perImage,
                                    "model" to modelId,
                                    "engine" to engineName,
                                    "created" to (System.currentTimeMillis() / 1000),
                                ),
                            )
                        },
                    ),
                )
            }
            post("/v1/images/edits") {
// Multipart: image (binary) + prompt, n, size, quality, strength, model, request_id.
// An empty model uses the first installed, usable image model.
                var prompt = ""
                var n = 1
                var size = "512x512"
                var quality = "medium"
                var requestId = ""
                var model = ""
                var hasImage = false
                var imageBytes = ByteArray(0)
                call.receiveMultipart().forEachPart { part ->
                    when (part) {
                        is PartData.FormItem -> when (part.name) {
                            "prompt" -> prompt = part.value
                            "n" -> n = part.value.toIntOrNull() ?: 1
                            "size" -> size = part.value
                            "quality" -> quality = part.value
                            "request_id" -> requestId = part.value
                            "model" -> model = part.value
                        }
                        is PartData.FileItem -> if (part.name == "image") {
                            hasImage = true
                            imageBytes = part.provider().readBytes()
                        }
                        else -> {}
                    }
                    part.dispose()
                }
                if (!hasImage) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing image part"))
                    return@post
                }
                if (n !in 1..4) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "n must be 1..4"))
                    return@post
                }
                if (n != 1) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "edits supports n=1; use /v1/images/generations for variations"))
                    return@post
                }
                val rid = requestId.ifEmpty { UUID.randomUUID().toString() }
                val steps = mobileSteps(quality, null)
                val startedAt = System.currentTimeMillis()
                val seed = System.currentTimeMillis()
                val modelId = model.ifEmpty { defaultImageModel() }
                if (!downloader.isReady(modelId)) {
                    throw ModelWillNotLoadError("model $modelId not downloaded", -1, -1)
                }
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val src = android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
                    ?: run {
                        call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "cannot decode image"))
                        return@post
                    }
                val (w, h) = parseSize(size) ?: (512 to 512)
                lastImageUse = System.currentTimeMillis()
                lastHeavyUse = lastImageUse
                val out = withContext(heavyDispatcher) {
                    switchTo("image", modelId)
                    if (!LcmOnnxEngine.isReady()) {
                        requireMemory(1400, "the LCM image engine")
                        manager.setLoading(modelId, true)
                        try { LcmOnnxEngine.init(ctx, downloader.modelDir(modelId)) }
                        finally { manager.setLoading(modelId, false) }
                    }
                    LcmOnnxEngine.img2img(
                        src, prompt, steps = steps, size = maxOf(w, h).coerceAtMost(512),
                        seed = seed,
                    )
                }
                if (out == null) {
                    throw ModelWillNotLoadError("img2img failed: " + LcmOnnxEngine.lastError, -1, -1)
                }
                val b64 = bitmapToB64(out)
                out.recycle()
                val elapsed = (System.currentTimeMillis() - startedAt) / 1000.0
                val side = maxOf(w, h).coerceAtMost(512)
                call.respond(
                    jsonOf(
                        "created" to System.currentTimeMillis() / 1000,
                        "data" to listOf(jsonOf("b64_json" to b64)),
                        "request_id" to rid,
                        "steps" to steps,
                        "seed" to seed,
                        "seeds" to listOf(seed),
                        "elapsed" to elapsed,
                        "size" to "${side}x${side}",
                        "requested_size" to "${w}x${h}",
                        "engine" to "onnx-lcm",
                        "outputs" to outputList(storeB64("image", ".png", b64, rid,
                            mapOf("elapsed" to elapsed, "size" to "${side}x${side}", "engine" to "onnx-lcm"))),
                    ),
                )
            }
            post("/v1/images/inpaint") {
                val req = wireJson.decodeFromString<InpaintReq>(call.receiveText())
                if (req.image.isEmpty() || req.mask.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "image and mask required (base64)"))
                    return@post
                }
                if (maxOf(req.width, req.height) > MAX_CANVAS_PX) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "canvas too large",
                        "detail" to "canvas ${req.width}×${req.height} exceeds $MAX_CANVAS_PX"))
                    return@post
                }
                val rid = req.request_id.ifEmpty { UUID.randomUUID().toString() }
                val modelId = req.model.ifEmpty { defaultImageModel() }
                if (!downloader.isReady(modelId)) {
                    throw ModelWillNotLoadError("model $modelId not downloaded", -1, -1)
                }
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val src = decodeB64Image(req.image)
                val mask = decodeB64Image(req.mask)
                if (src == null || mask == null) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "cannot decode image/mask"))
                    return@post
                }
                val steps = (req.steps ?: 6).coerceIn(1, 8)
                val side = lcmSize(maxOf(req.width, req.height))
                val colorInt = parseHexColor(req.color)
                val t0 = System.currentTimeMillis()
                lastImageUse = t0
                lastHeavyUse = t0
                val out = withContext(heavyDispatcher) {
                    switchTo("image", modelId)
                    if (!LcmOnnxEngine.isReady()) {
                        requireMemory(1400, "the LCM image engine")
                        manager.setLoading(modelId, true)
                        try { LcmOnnxEngine.init(ctx, downloader.modelDir(modelId)) }
                        finally { manager.setLoading(modelId, false) }
                    }
                    LcmOnnxEngine.inpaint(
                        src, mask, req.prompt,
                        negativePrompt = req.negative_prompt,
                        guidance = req.guidance,
                        strength = req.strength.toFloat(),
                        steps = steps,
                        size = side,
                        mode = req.mode,
                        color = colorInt,
                    )
                }
                if (out == null) {
                    throw ModelWillNotLoadError("inpaint failed: " + LcmOnnxEngine.lastError, -1, -1)
                }
                val elapsed = (System.currentTimeMillis() - t0) / 1000.0
                val b64 = bitmapToB64(out)
                out.recycle()
                call.respond(jsonOf("image" to b64, "elapsed" to elapsed, "request_id" to rid,
                    "engine" to "onnx",
                    "outputs" to outputList(storeB64("image", ".png", b64, rid,
                        mapOf("elapsed" to elapsed, "engine" to "onnx")))))
            }
            post("/v1/images/outpaint") {
                val req = wireJson.decodeFromString<OutpaintReq>(call.receiveText())
                if (req.image.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "image required (base64)"))
                    return@post
                }
                val src = decodeB64Image(req.image)
                if (src == null) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "cannot decode image"))
                    return@post
                }
                val short = minOf(src.width, src.height)
                var l = req.left.coerceAtLeast(0)
                var r = req.right.coerceAtLeast(0)
                var t = req.top.coerceAtLeast(0)
                var b = req.bottom.coerceAtLeast(0)
                if (req.margin > 0.0) {
                    val m = (short * req.margin).toInt()
                    if (l == 0) l = m
                    if (r == 0) r = m
                    if (t == 0) t = m
                    if (b == 0) b = m
                }
                if (l + r + t + b == 0) {
                    call.respond(HttpStatusCode.BadRequest,
                        jsonOf("error" to "nothing to expand: pass left/right/top/bottom pixels or margin"))
                    return@post
                }
                val newW = src.width + l + r
                val newH = src.height + t + b
                if (maxOf(newW, newH) > 2048 || newW * newH > 4_000_000) {
                    call.respond(HttpStatusCode.BadRequest,
                        jsonOf("error" to "result too large: ${newW}x${newH} (max side 2048, 4 MP)"))
                    return@post
                }
                val modelId = req.model.ifEmpty { defaultImageModel() }
                if (!downloader.isReady(modelId)) {
                    throw ModelWillNotLoadError("model $modelId not downloaded", -1, -1)
                }
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val steps = (req.steps ?: 6).coerceIn(1, 8)
                val side = lcmSize(maxOf(newW, newH))
                val rid = req.request_id.ifEmpty { UUID.randomUUID().toString() }
                val inW = src.width
                val inH = src.height
                val t0 = System.currentTimeMillis()
                lastImageUse = t0
                lastHeavyUse = t0
                val out = withContext(heavyDispatcher) {
                    switchTo("image", modelId)
                    if (!LcmOnnxEngine.isReady()) {
                        requireMemory(1400, "the LCM image engine")
                        manager.setLoading(modelId, true)
                        try { LcmOnnxEngine.init(ctx, downloader.modelDir(modelId)) }
                        finally { manager.setLoading(modelId, false) }
                    }
                    val padded = padEdge(src, l, r, t, b)
                    val mask = borderMask(newW, newH, l, r, t, b)
                    try {
                        LcmOnnxEngine.inpaint(
                            padded, mask, req.prompt,
                            negativePrompt = req.negative_prompt,
                            guidance = req.guidance,
                            strength = req.strength.toFloat(),
                            steps = steps,
                            size = side,
                            mode = "add",
                        )
                    } finally {
                        padded.recycle()
                        mask.recycle()
                        src.recycle()
                    }
                }
                if (out == null) {
                    throw ModelWillNotLoadError("outpaint failed: " + LcmOnnxEngine.lastError, -1, -1)
                }
                val b64 = bitmapToB64(out)
                out.recycle()
                val elapsed = (System.currentTimeMillis() - t0) / 1000.0
                call.respond(
                    jsonOf(
                        "image" to b64,
                        "elapsed" to elapsed,
                        "request_id" to rid,
                        "engine" to "onnx-outpaint",
                        "outputs" to outputList(storeB64("image", ".png", b64, rid,
                            mapOf("elapsed" to elapsed, "engine" to "onnx-outpaint"))),
                        "input_size" to listOf(inW, inH),
                        "output_size" to listOf(newW, newH),
                        "margins" to mapOf("left" to l, "right" to r, "top" to t, "bottom" to b),
                    ),
                )
            }
            post("/v1/images/harmonize") {
                val req = wireJson.decodeFromString<HarmonizeReq>(call.receiveText())
                if (req.image.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "image required (base64)"))
                    return@post
                }
                if (req.max_side > MAX_CANVAS_PX) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "canvas too large",
                        "detail" to "max_side ${req.max_side} exceeds $MAX_CANVAS_PX"))
                    return@post
                }
                val rid = req.request_id.ifEmpty { UUID.randomUUID().toString() }
                val src = decodeB64Image(req.image)
                if (src == null) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "cannot decode image"))
                    return@post
                }
                val maskB64 = req.mask ?: req.body_mask ?: req.seam_mask
                val mask = maskB64?.let { decodeB64Image(it) }
                val t0 = System.currentTimeMillis()
                val out = ImageOps.harmonize(
                    src, mask,
                    colorMatch = req.color_match,
                    seamFix = req.seam_fix,
                    strength = req.strength.toFloat(),
                )
                val elapsed = (System.currentTimeMillis() - t0) / 1000.0
                val b64 = bitmapToB64(out)
                out.recycle()
                call.respond(
                    jsonOf(
                        "image" to b64,
                        "elapsed" to elapsed,
                        "request_id" to rid,
                        "engine" to "cpu-harmonize",
                    ),
                )
            }
            post("/v1/images/upscale") {
                val req = wireJson.decodeFromString<UpscaleReq>(call.receiveText())
                if (req.image.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "image required (base64)"))
                    return@post
                }
                if (req.scale !in 2..4) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "scale must be 2..4"))
                    return@post
                }
                val modelId = req.model.ifBlank { "realesrgan-x4plus-ncnn" }
                switchTo("upscale", modelId)
                lastHeavyUse = System.currentTimeMillis()
                this@ApiServer.requireModelReady(modelId)
                val rid = req.request_id.ifEmpty { UUID.randomUUID().toString() }
                val src = decodeB64Image(req.image)
                if (src == null) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "invalid image base64"))
                    return@post
                }
                // 512 -> 2048 on CPU kept a phone busy for >6 minutes and the
                // system started thrashing swap. 384 -> 1536 is the mobile cap.
                val outSide = maxOf(src.width, src.height) * req.scale
                if (outSide > 1536) {
                    src.recycle()
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "upscaled side $outSide exceeds the mobile cap 1536 " +
                            "(use scale 2 for large photos)"))
                    return@post
                }
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val t0 = System.currentTimeMillis()
                val weightsDir = downloader.modelDir(modelId)
                val out = withContext(heavyDispatcher) {
                    if (!RealEsrganNcnnEngine.isReadyFor(weightsDir)) {
                        requireMemory(400, "the Real-ESRGAN engine")
                        manager.setLoading(modelId, true)
                        try {
                            if (!RealEsrganNcnnEngine.init(ctx, weightsDir)) {
                                throw ModelWillNotLoadError("Real-ESRGAN NCNN init failed: " + RealEsrganNcnnEngine.lastError, -1, -1)
                            }
                        } finally {
                            manager.setLoading(modelId, false)
                        }
                    }
                    RealEsrganNcnnEngine.upscale(src, req.scale)
                }
                src.recycle()
                if (out == null) {
                    throw ModelWillNotLoadError("Real-ESRGAN upscale failed: " + RealEsrganNcnnEngine.lastError, -1, -1)
                }
                val elapsed = (System.currentTimeMillis() - t0) / 1000.0
                val b64 = bitmapToB64(out)
                out.recycle()
                call.respond(jsonOf(
                    "image" to b64,
                    "elapsed" to elapsed,
                    "request_id" to rid,
                    "engine" to if (modelId.startsWith("upscayl")) "upscayl-ncnn" else "realesrgan-ncnn",
                    "outputs" to outputList(storeB64("image", ".png", b64, rid,
                        mapOf("elapsed" to elapsed, "model" to modelId))),
                ))
            }
            post("/v1/videos/upscale") {
                call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                    "error" to "will not load",
                    "detail" to "video frame upscale is PC-only (ffmpeg + Real-ESRGAN/SwinIR/Z-Image); use the PC server",
                ))
            }
            // Restoration needs an SD/FLUX-class model; the phone ships none.
            // Colourisation above is the on-device equivalent for old photos.
            post("/v1/images/restore") {
                call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                    "error" to "will not load",
                    "detail" to "photo restoration runs on the PC server (Z-Image Turbo / Juggernaut); " +
                        "on the phone use /v1/images/colorize",
                ))
            }
            post("/v1/images/colorize") {
                val req = wireJson.decodeFromString<ColorizeReq>(call.receiveText())
                if (req.image.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "image required (base64)"))
                    return@post
                }
                val modelId = if (req.model.isEmpty()) ColorizeEngine.DEFAULT_MODEL else req.model
                this@ApiServer.requireModelReady(modelId)
                switchTo("colorize", modelId)
                lastHeavyUse = System.currentTimeMillis()
                val rid = req.request_id.ifEmpty { UUID.randomUUID().toString() }
                val src = decodeB64Image(req.image)
                if (src == null) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "invalid image base64"))
                    return@post
                }
                val ctx = appContext ?: run {
                    src.recycle()
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val t0 = System.currentTimeMillis()
                val out = withContext(heavyDispatcher) {
                    requireMemory(300, "the colorizer")
                    ColorizeEngine.colorize(ctx, src, modelId)
                }
                src.recycle()
                if (out == null) {
                    throw ModelWillNotLoadError(
                        "colorize failed: " + ColorizeEngine.lastError, -1, -1)
                }
                val elapsed = (System.currentTimeMillis() - t0) / 1000.0
                val b64 = bitmapToB64(out)
                out.recycle()
                call.respond(jsonOf(
                    "image" to b64,
                    "elapsed" to elapsed,
                    "request_id" to rid,
                    "engine" to modelId,
                    "outputs" to outputList(storeB64("image", ".png", b64, rid,
                        mapOf("elapsed" to elapsed, "model" to modelId))),
                ))
            }
            post("/v1/images/caption") {
                val req = wireJson.decodeFromString<CaptionReq>(call.receiveText())
                if (req.image.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "image required (base64)"))
                    return@post
                }
                switchTo("vlm", req.model)
                lastHeavyUse = System.currentTimeMillis()
                val modelId = "smolvlm2-500m-gguf"
                requireModelReady(modelId)
                val rid = req.request_id.ifEmpty { UUID.randomUUID().toString() }
                val src = decodeB64Image(req.image)
                if (src == null) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "invalid image base64"))
                    return@post
                }
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val t0 = System.currentTimeMillis()
                // The VLM runs in :native so its native aborts cannot kill this
                // server process. Images travel as a file, not binder bytes.
                val imageFile = File(ctx.cacheDir, "vlm_${System.nanoTime()}.png")
                java.io.FileOutputStream(imageFile).use {
                    src.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                src.recycle()
                val caption = try {
                    withContext(heavyDispatcher) {
                        val reply = NativeWorkerClient.caption(
                            ctx, imageFile, downloader.modelDir(modelId),
                            req.prompt, req.max_tokens)
                        if (!reply.ok) {
                            throw ModelWillNotLoadError("VLM worker failed: ${reply.error}", -1, -1)
                        }
                        reply.text
                    }
                } finally {
                    imageFile.delete()
                }
                val elapsed = (System.currentTimeMillis() - t0) / 1000.0
                call.respond(jsonOf(
                    "caption" to caption,
                    "outputs" to outputList(storeText(caption, rid, ".txt",
                        mapOf("elapsed" to elapsed, "engine" to "smolvlm-llama"))),
                    "elapsed" to elapsed,
                    "request_id" to rid,
                    "engine" to "smolvlm-llama",
                ))
            }
            post("/v1/images/ocr") {
                // PC contract: multipart form-data (file, language, model).
                // The app UI may also send application/json {"image": <b64>}
                // for parity with /v1/images/caption.
                var bytes = ByteArray(0)
                var language = "auto"
                var modelParam = "xiaomi-ocr-0"
                var task = "ocr"
                var requestId = ""
                val ct = call.request.contentType()
                if (ct.match(ContentType.MultiPart.FormData)) {
                    call.receiveMultipart().forEachPart { part ->
                        when (part) {
                            is PartData.FileItem -> bytes = part.provider().readBytes()
                            is PartData.FormItem -> when (part.name) {
                                "language" -> language = part.value.ifBlank { "auto" }
                                "model" -> if (part.value.isNotBlank()) modelParam = part.value
                                "task" -> task = part.value.ifBlank { "ocr" }
                                "request_id" -> requestId = part.value
                                else -> {}
                            }
                            else -> {}
                        }
                        part.dispose()
                    }
                } else {
                    val body = call.receiveText()
                    if (body.isNotBlank()) {
                        val root = try {
                            Json.parseToJsonElement(body).jsonObject
                        } catch (e: Exception) {
                            call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "body must be JSON or multipart form-data"))
                            return@post
                        }
                        val imgB64 = root["image"]?.jsonPrimitive?.contentOrNull ?: ""
                        if (imgB64.isNotEmpty()) {
                            try {
                                bytes = android.util.Base64.decode(imgB64, android.util.Base64.DEFAULT)
                            } catch (e: Exception) {
                                call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "invalid image base64"))
                                return@post
                            }
                        }
                        language = root["language"]?.jsonPrimitive?.contentOrNull ?: "auto"
                        task = root["task"]?.jsonPrimitive?.contentOrNull ?: task
                        requestId = root["request_id"]?.jsonPrimitive?.contentOrNull ?: requestId
                        root["model"]?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotBlank() }?.let { modelParam = it }
                    }
                }
                if (bytes.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing file"))
                    return@post
                }
                if (task.lowercase() == "describe") {
                    call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                        "error" to "task=describe is not an OCR task",
                        "detail" to "use POST /v1/images/caption or /v1/chat/completions " +
                            "with smolvlm2-500m-gguf for on-device image description",
                    ))
                    return@post
                }
                val rid = requestId.ifEmpty { UUID.randomUUID().toString() }

                /** Which engine family handles this model. */
                fun engineFor(model: String): String = when {
                    model == XiaomiOcrEngine.MODEL_ID -> "litertlm"
                    model.startsWith("pp-ocrv") -> "paddleocr-onnx"
                    else -> "unknown"
                }

                val engine = engineFor(modelParam)
                if (engine == "unknown") {
                    call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                        "error" to "model not available on Android",
                        "detail" to "$modelParam is not wired into the Android OCR engine list. " +
                            "Available: ${XiaomiOcrEngine.MODEL_ID}, pp-ocrv5-latin, " +
                            "pp-ocrv5-cyrillic, pp-ocrv5-ch.",
                    ))
                    return@post
                }

                // Require the model files to be downloaded before we try to run.
                requireModelReady(modelParam)

                // Release other heavy engines so this OCR run has RAM.
                releaseResidentForOcr()

                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val t0 = System.currentTimeMillis()
                val text: String? = try {
                    withContext(heavyDispatcher) {
                        requireThermal(ctx)
                        when (engine) {
                            "litertlm" -> {
                                // Xiaomi-OCR-0 via LiteRT-LM (1.25 GB, 3–4 GB peak RAM).
                                val png = XiaomiOcrEngine.prep(bytes)
                                if (png == null) null
                                else {
                                    val pngFile = File(ctx.cacheDir, "ocr_${System.nanoTime()}.png")
                                    pngFile.writeBytes(png)
                                    try {
                                        val reply = NativeWorkerClient.ocr(
                                            ctx, pngFile, downloader.modelDir(XiaomiOcrEngine.MODEL_ID),
                                            XiaomiOcrEngine.prompt(language),
                                            XiaomiOcrEngine.DEFAULT_MAX_OUTPUT_TOKENS,
                                        )
                                        if (!reply.ok) throw ModelWillNotLoadError(
                                            "OCR worker failed: ${reply.error}", -1, -1)
                                        reply.text
                                    } finally {
                                        pngFile.delete()
                                    }
                                }
                            }
                            "paddleocr-onnx" -> {
                                // Baidu PaddleOCR PP-OCRv5 via ONNX Runtime (det + rec + dict, ~14 MB).
                                // Load, read and release inside the serialized heavy section: a
                                // second request must neither reuse this model's session nor
                                // have its own closed underneath it.
                                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                if (bmp == null) null
                                else {
                                    try {
                                        if (!PpOcrOnnxEngine.init(ctx, downloader.modelDir(modelParam))) {
                                            throw ModelWillNotLoadError(
                                                "PP-OCR ONNX init failed: ${PpOcrOnnxEngine.lastError}", -1, -1)
                                        }
                                        PpOcrOnnxEngine.ocr(bmp) ?: throw ModelWillNotLoadError(
                                            "PP-OCR failed: ${PpOcrOnnxEngine.lastError}", -1, -1)
                                    } finally {
                                        PpOcrOnnxEngine.release()
                                        bmp.recycle()
                                    }
                                }
                            }
                            else -> {
                                throw ModelWillNotLoadError(
                                    "$modelParam engine ($engine) is not bundled on Android yet. " +
                                        "Install ${XiaomiOcrEngine.MODEL_ID} or a pp-ocrv5-* model instead.", -1, -1)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    if (t is ModelWillNotLoadError) throw t
                    throw ModelWillNotLoadError("OCR engine failed: ${t.javaClass.simpleName}: ${t.message}", -1, -1)
                }
                if (text == null) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "invalid image (not decodable)"))
                    return@post
                }
                val elapsed = (System.currentTimeMillis() - t0) / 1000.0
                call.respond(jsonOf(
                    "text" to text,
                    "model" to modelParam,
                    "language" to language,
                    "outputs" to outputList(storeText(text, rid, ".md",
                        mapOf("elapsed" to elapsed, "engine" to engine))),
                    "elapsed" to elapsed,
                    "request_id" to rid,
                    "engine" to engine,
                ))
            }
            post("/v1/documents/extract") {
                handleDocumentExtract(call)
            }
            post("/v1/documents/create") {
                handleDocumentCreate(call)
            }
            post("/v1/text/summarize") {
                // On-device text summarization / cleanup via Gemini Nano (ML Kit GenAI).
                // Returns 503 on devices without NPU support for Gemini Nano.
                val body = call.receiveText()
                val root: KxJsonObject = try {
                    Json.parseToJsonElement(body).jsonObject
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "body must be JSON"))
                    return@post
                }
                val text = root["text"]?.jsonPrimitive?.contentOrNull ?: ""
                val maxTokens = root["max_tokens"]?.jsonPrimitive?.intOrNull ?: 256
                val mode = root["mode"]?.jsonPrimitive?.contentOrNull ?: "summarize" // summarize | cleanup
                val requestId = root["request_id"]?.jsonPrimitive?.contentOrNull ?: ""

                if (text.isBlank()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing text"))
                    return@post
                }

                // On-device text generation via ML Kit GenAI (Gemini Nano through AICore).
                // Generation.getClient() hands back a GenerativeModel backed by the
                // device's AICore service; availability varies by device/OEM.
                val prompt = when (mode) {
                    "cleanup" -> "Clean up the following text: fix typos, normalize whitespace, keep meaning. Return only the cleaned text:\n\n$text"
                    "grammar" -> "Fix grammar and punctuation in the following text. Return only the corrected text:\n\n$text"
                    "list" -> "Extract a concise bullet list of the key points from the following text:\n\n$text"
                    "summary" -> "Summarize the following text in a few sentences. Return only the summary:\n\n$text"
                    else -> "Summarize the following text in a few sentences. Return only the summary:\n\n$text"
                }
                // checkStatus()/generateContent() are suspend ML Kit calls. On a
                // device without AICore, generateContent() blocks indefinitely
                // waiting for a model that will never appear, so gate on the
                // status first and bound the call so the route can never hang.
                val result: String? = try {
                    withTimeout(75_000L) {
                        val model = Generation.getClient()
                        try {
                            val status = model.checkStatus()
                            if (status != NANO_AVAILABLE) throw NanoStatusException(status)
                            val request: GenerateContentRequest =
                                GenerateContentRequest.Builder(TextPart(prompt)).apply {
                                    maxOutputTokens = maxTokens.coerceIn(32, 1024)
                                }.build()
                            model.generateContent(request).candidates.firstOrNull()?.text
                        } finally {
                            // getClient() allocates a worker executor per call.
                            runCatching { model.close() }
                        }
                    }
                } catch (e: NanoStatusException) {
                    android.util.Log.i("ApiServer",
                        "genai not available: ${nanoStatusName(e.status)}")
                    val body = jsonOf(
                        "error" to "summarization/cleanup not available on this device (Gemini Nano required)",
                        "feature_status" to e.status,
                        "feature_status_name" to nanoStatusName(e.status),
                        "engine" to "gemini-nano"
                    )
                    if (e.status == NANO_DOWNLOADABLE || e.status == NANO_DOWNLOADING) {
                        body.addProperty("download", "POST /v1/text/summarize/download")
                        body.addProperty("status_url", "/v1/text/summarize/status")
                    }
                    call.respond(HttpStatusCode.ServiceUnavailable, body)
                    return@post
                } catch (e: TimeoutCancellationException) {
                    android.util.Log.w("ApiServer", "genai timed out after 75s", e)
                    call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                        "error" to "Gemini Nano did not answer in time",
                        "engine" to "gemini-nano"
                    ))
                    return@post
                } catch (e: Exception) {
                    android.util.Log.w("ApiServer", "genai generate failed: ${e.message}", e)
                    null
                }

                if (result.isNullOrBlank()) {
                    call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                        "error" to "summarization/cleanup not available on this device (Gemini Nano required)",
                        "engine" to "gemini-nano"
                    ))
                    return@post
                }

                call.respond(jsonOf(
                    "result" to result,
                    "mode" to mode,
                    "engine" to "gemini-nano",
                    "request_id" to requestId.ifEmpty { UUID.randomUUID().toString() }
                ))
            }
            post("/v1/text/summarize/download") {
                // Explicit one-time install of the Gemini Nano model. Returns as
                // soon as the download is queued; poll /v1/text/summarize/status.
                if (NanoDownloadState.downloading) {
                    call.respond(HttpStatusCode.Accepted, jsonOf(
                        "state" to "downloading",
                        "downloaded_bytes" to NanoDownloadState.downloadedBytes,
                        "total_bytes" to NanoDownloadState.totalBytes))
                    return@post
                }
                NanoDownloadState.downloading = true
                NanoDownloadState.completed = false
                NanoDownloadState.error = null
                NanoDownloadState.downloadedBytes = 0L
                NanoDownloadState.totalBytes = 0L
                nanoScope.launch {
                    val model = try {
                        Generation.getClient()
                    } catch (e: Exception) {
                        NanoDownloadState.error = e.message ?: e.javaClass.simpleName
                        NanoDownloadState.downloading = false
                        return@launch
                    }
                    try {
                        model.download().collect { status ->
                            when (status) {
                                is DownloadStatus.DownloadStarted ->
                                    NanoDownloadState.totalBytes = status.bytesToDownload
                                is DownloadStatus.DownloadProgress ->
                                    NanoDownloadState.downloadedBytes = status.totalBytesDownloaded
                                is DownloadStatus.DownloadCompleted -> {
                                    NanoDownloadState.completed = true
                                    NanoDownloadState.downloadedBytes =
                                        maxOf(NanoDownloadState.downloadedBytes,
                                              NanoDownloadState.totalBytes)
                                }
                                is DownloadStatus.DownloadFailed ->
                                    NanoDownloadState.error = status.e.message
                                else -> {}
                            }
                        }
                    } catch (e: Exception) {
                        NanoDownloadState.error = e.message ?: e.javaClass.simpleName
                        android.util.Log.w("ApiServer", "nano download failed: ${e.message}", e)
                    } finally {
                        NanoDownloadState.downloading = false
                        runCatching { model.close() }
                    }
                }
                call.respond(HttpStatusCode.Accepted, jsonOf(
                    "state" to "downloading",
                    "downloaded_bytes" to 0L,
                    "total_bytes" to 0L))
            }
            get("/v1/text/summarize/status") {
                var status = -1
                try {
                    status = withTimeout(10_000L) {
                        val model = Generation.getClient()
                        try { model.checkStatus() } finally { runCatching { model.close() } }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("ApiServer", "genai status failed: ${e.message}", e)
                }
                call.respond(jsonOf(
                    "available" to (status == NANO_AVAILABLE),
                    "feature_status" to status,
                    "feature_status_name" to nanoStatusName(status),
                    "downloading" to NanoDownloadState.downloading,
                    "completed" to NanoDownloadState.completed,
                    "downloaded_bytes" to NanoDownloadState.downloadedBytes,
                    "total_bytes" to NanoDownloadState.totalBytes,
                    "error" to NanoDownloadState.error,
                    "engine" to "gemini-nano"))
            }
            post("/v1/chat/completions") {
                // Vision chat on device: the same SmolVLM engine that captions,
                // fed with the conversation text + the first image in the thread.
                val raw = call.receiveText()
                val root: KxJsonObject = try {
                    Json.parseToJsonElement(raw).jsonObject
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "body must be JSON"))
                    return@post
                }
                val model = root["model"]?.jsonPrimitive?.contentOrNull ?: ""
                val stream = root["stream"]?.jsonPrimitive?.booleanOrNull ?: false
                val maxTokens = root["max_tokens"]?.jsonPrimitive?.intOrNull ?: 256
                val messages: KxJsonArray = root["messages"]?.jsonArray ?: KxJsonArray(emptyList())

                var prompt = ""
                var imageB64 = ""
                for (m in messages) {
                    val msg = m.jsonObject
                    val role = msg["role"]?.jsonPrimitive?.contentOrNull ?: "user"
                    val content = msg["content"] ?: continue
                    if (content is kotlinx.serialization.json.JsonPrimitive) {
                        if (role != "assistant") prompt = content.contentOrNull ?: prompt
                    } else if (content is KxJsonArray) {
                        for (part in content) {
                            val obj = part as? KxJsonObject ?: continue
                            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: ""
                            if (type == "text") {
                                prompt = obj["text"]?.jsonPrimitive?.contentOrNull ?: prompt
                            } else if (type == "image_url") {
                                val iu = obj["image_url"] ?: continue
                                val url = (iu as? KxJsonObject)?.get("url")?.jsonPrimitive?.contentOrNull
                                    ?: iu.jsonPrimitive.contentOrNull
                                    ?: ""
                                if (url.startsWith("data:") && imageB64.isEmpty()) {
                                    imageB64 = url.substringAfter(",", "")
                                }
                            }
                        }
                    }
                }
                if (imageB64.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "missing image: on-device chat needs an image_url data: URL (SmolVLM is a VLM)"))
                    return@post
                }
                val src = decodeB64Image(imageB64)
                if (src == null) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "invalid image base64"))
                    return@post
                }
                switchTo("vlm", model)
                lastHeavyUse = System.currentTimeMillis()
                if (!SmolVlmEngine.nativeAvailable) {
                    call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                        "error" to "will not load",
                        "detail" to "VLM runtime (libsmolvlm_jni.so / llama.cpp mtmd) is not bundled in this build"))
                    return@post
                }
                requireModelReady("smolvlm2-500m-gguf")
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val t0 = System.currentTimeMillis()
                val imageFile = File(ctx.cacheDir, "vlm_${System.nanoTime()}.png")
                java.io.FileOutputStream(imageFile).use {
                    src.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                src.recycle()
                val answer = try {
                    withContext(heavyDispatcher) {
                        val reply = NativeWorkerClient.caption(
                            ctx, imageFile, downloader.modelDir("smolvlm2-500m-gguf"),
                            prompt.ifEmpty { "Describe the image in detail." }, maxTokens)
                        if (!reply.ok) {
                            throw ModelWillNotLoadError("VLM worker failed: ${reply.error}", -1, -1)
                        }
                        reply.text
                    }
                } finally {
                    imageFile.delete()
                }
                val chatId = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(12)
                val created = System.currentTimeMillis() / 1000
                if (stream) {
                    // The VLM engine returns the whole answer at once, so this is
                    // an honest single-chunk SSE stream, not token streaming.
                    val gson = com.google.gson.Gson()
                    val first = mapOf(
                        "id" to chatId, "object" to "chat.completion.chunk",
                        "created" to created, "model" to "smolvlm2-500m-gguf",
                        "choices" to listOf(mapOf(
                            "index" to 0,
                            "delta" to mapOf("role" to "assistant", "content" to answer),
                            "finish_reason" to null)),
                    )
                    val last = mapOf(
                        "id" to chatId, "object" to "chat.completion.chunk",
                        "created" to created, "model" to "smolvlm2-500m-gguf",
                        "choices" to listOf(mapOf(
                            "index" to 0, "delta" to emptyMap<String, Any>(),
                            "finish_reason" to "stop")),
                    )
                    val body = "data: " + gson.toJson(first) + "\n\n" +
                        "data: " + gson.toJson(last) + "\n\n" + "data: [DONE]\n\n"
                    call.respondText(body, ContentType.parse("text/event-stream"))
                    return@post
                }
                call.respond(
                    jsonOf(
                        "id" to chatId,
                        "object" to "chat.completion",
                        "created" to created,
                        "model" to "smolvlm2-500m-gguf",
                        "choices" to listOf(
                            mapOf(
                                "index" to 0,
                                "message" to mapOf("role" to "assistant", "content" to answer),
                                "finish_reason" to "stop",
                            )
                        ),
                        "engine" to "smolvlm-gguf",
                        "outputs" to outputList(storeText(answer, "", ".txt",
                            mapOf("elapsed" to (System.currentTimeMillis() - t0) / 1000.0, "engine" to "smolvlm-gguf"))),
                        "elapsed" to (System.currentTimeMillis() - t0) / 1000.0,
                    ),
                )
            }
            post("/v1/audio/transcriptions") {
                handleAudio(call, translation = false)
            }
            post("/v1/audio/translations") {
                handleAudio(call, translation = true)
            }
            post("/v1/audio/speech") {
                handleSpeech(call)
            }
            get("/v1/mcp/servers") {
                call.respond(jsonOf(
                    "servers" to loadMcpServers().map {
                        mapOf("id" to it.id, "name" to it.name,
                            "transport" to it.transport, "url" to it.url,
                            "command" to it.command, "args" to it.args,
                            "enabled" to it.enabled)
                    },
                    "client_available" to false,
                ))
            }
            post("/v1/mcp/servers") {
                val body = try { JSONObject(call.receiveText()) } catch (_: Exception) { JSONObject() }
                val server = McpServerConfig(
                    name = body.optString("name"),
                    transport = body.optString("transport", "http"),
                    url = body.optString("url"),
                    command = body.optString("command"),
                    args = body.optJSONArray("args")?.let { a ->
                        (0 until a.length()).map { a.optString(it) }
                    } ?: emptyList(),
                    enabled = body.optBoolean("enabled", false),
                )
                if (!server.isValid()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "invalid server: http needs url, stdio needs command, name is required"))
                    return@post
                }
                val servers = McpServers.upsert(loadMcpServers(), server)
                saveMcpServers(servers)
                call.respond(jsonOf("id" to server.id, "saved" to true,
                    "client_available" to false))
            }
            delete("/v1/mcp/servers/{id}") {
                val id = call.parameters["id"] ?: ""
                val before = loadMcpServers()
                val after = McpServers.remove(before, id)
                saveMcpServers(after)
                call.respond(jsonOf("id" to id, "removed" to (after.size != before.size)))
            }
            post("/v1/mcp/servers/{id}/test") {
                val id = call.parameters["id"] ?: ""
                val server = loadMcpServers().firstOrNull { it.id == id }
                if (server == null) {
                    call.respond(HttpStatusCode.NotFound, jsonOf("error" to "unknown server: $id"))
                    return@post
                }
                call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                    "error" to "mcp_client_not_bundled",
                    "reason" to "MCP tool execution is not implemented in this build; " +
                        "the configuration is stored but cannot be tested.",
                    "server" to server.name))
            }
            get("/v1/audio/voices") {
                val neural = neuralTtsVoices()
                val cloned = loadVoices().map {
                    mapOf("id" to it.id, "name" to it.name,
                        "language" to it.language, "source" to it.source)
                }
                val ttsInstalled = installedTtsModels().map { it.first.id }
                val zipReady = findTtsModel("zipvoice-clone-en") != null
                call.respond(jsonOf(
                    "voices" to (neural + cloned),
                    "emotions" to VoiceProfiles.emotions.map {
                        mapOf("id" to it.id, "label" to it.label, "applies" to it.applies)
                    },
                    "engine" to if (neural.isNotEmpty()) "sherpa-onnx + android-system-tts" else "android-system-tts",
                    "system_tts" to true,
                    "neural_tts_installed" to ttsInstalled,
                    "installed" to true,
                    "supports_clone" to zipReady,
                    "clone_model" to if (zipReady) "zipvoice-clone-en" else "",
                ))
            }
            post("/v1/audio/voices/clone") {
                var name = ""
                var language = ""
                var consent = false
                var refText = ""
                var fileBytes: ByteArray? = null
                call.receiveMultipart().forEachPart { part ->
                    when (part) {
                        is PartData.FormItem -> when (part.name) {
                            "name" -> name = part.value
                            "language" -> language = part.value
                            "consent" -> consent = part.value.lowercase() in setOf("true", "1", "yes", "on")
                            "reference_text", "transcript", "text" -> refText = part.value
                            else -> {}
                        }
                        is PartData.FileItem -> {
                            if (part.name == "file" || part.name == "audio" || part.name == "reference") {
                                fileBytes = part.provider().readBytes()
                            }
                        }
                        else -> {}
                    }
                    part.dispose()
                }
                if (!VoiceProfiles.valid(name, language, consent)) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        jsonOf("error" to "name, language and consent are required"))
                    return@post
                }
                val zip = findTtsModel("zipvoice-clone-en")
                if (zip == null) {
                    call.respond(
                        HttpStatusCode.ServiceUnavailable,
                        jsonOf(
                            "error" to "voice_cloning_requires_runtime",
                            "reason" to "Install the ZipVoice clone model (Models → Text-to-speech) " +
                                "to clone a voice on this phone. The system voice still works.",
                            "supports_clone" to false,
                            "model" to "zipvoice-clone-en",
                        ))
                    return@post
                }
                val ctx = appContext ?: run {
                    call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                    return@post
                }
                val audio = fileBytes
                if (audio == null || audio.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing reference audio file (form field: file)"))
                    return@post
                }
                val samples = withContext(Dispatchers.IO) {
                    runCatching { AudioDecoder.decodeToPcmFloats(audio, ctx.cacheDir) }.getOrNull()
                }
                if (samples == null || samples.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "cannot decode the reference audio"))
                    return@post
                }
                if (samples.size < 16000) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "reference audio too short (need at least ~1 s)",
                        "duration_s" to samples.size / 16000.0))
                    return@post
                }
                var transcript = refText.trim()
                var transcriptSource = if (transcript.isNotEmpty()) "provided" else ""
                if (transcript.isEmpty()) {
                    // Auto-transcribe with an installed Whisper model (same runtime as /v1/audio/transcriptions).
                    val asrAsset = ModelCatalog.forKind("audio")
                        .firstOrNull { downloader.isReady(it.id) && it.id.startsWith("whisper") }
                    val asrFile = asrAsset?.let { downloader.getModelFile(it.id) }
                    if (asrFile != null) {
                        val t = withContext(Dispatchers.Default) {
                            WhisperLib.transcribe(asrFile, samples, "auto")
                        }
                        if (t.isNotBlank() && !t.startsWith("[error]") && !t.startsWith("[stub]")) {
                            transcript = t.trim()
                            transcriptSource = "whisper:${asrAsset.id}"
                        }
                    }
                }
                if (transcript.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "reference_text is required when no Whisper model is installed",
                        "detail" to "Pass the form field reference_text with the clip transcript, " +
                            "or install a Whisper transcription model for automatic transcription.",
                    ))
                    return@post
                }
                val id = "voice-" + java.lang.Long.toString(System.currentTimeMillis(), 36) +
                    "-" + java.util.UUID.randomUUID().toString().take(4)
                val dir = voicesDir()
                val wavName = "$id.wav"
                File(dir, wavName).writeBytes(PcmWav.wav16k(samples))
                File(dir, "$id.txt").writeText(transcript)
                val profile = VoiceProfile(
                    id = id, name = name.trim(), language = language.trim().lowercase().take(2),
                    source = "cloned", referenceFile = wavName, consent = true,
                )
                val voices = loadVoices().filterNot { it.id == id } + profile
                saveVoices(voices)
                call.respond(HttpStatusCode.OK, jsonOf(
                    "id" to id,
                    "name" to profile.name,
                    "language" to profile.language,
                    "source" to "cloned",
                    "supports_clone" to true,
                    "model" to "zipvoice-clone-en",
                    "reference_text" to transcript,
                    "reference_text_source" to transcriptSource,
                    "duration_s" to samples.size / 16000.0,
                ))
            }
            delete("/v1/audio/voices/{id}") {
                val id = call.parameters["id"] ?: ""
                val profiles = loadVoices()
                val removed = profiles.firstOrNull { it.id == id }
                val kept = profiles.filterNot { it.id == id }
                saveVoices(kept)
                if (removed != null && removed.source == "cloned" && appContext != null) {
                    runCatching { cloneAudioFile(removed)?.delete() }
                    runCatching { cloneTextFile(removed)?.delete() }
                }
                call.respond(jsonOf("id" to id, "removed" to (kept.size != profiles.size)))
            }

            // Declared platform differences: a PC-only route answers 503 with
            // the shared reason, anything else is a real 404.
            route("{...}") {
                handle {
                    val path = call.request.path()
                    val reason = ParityFallback.reasonFor(appContext, path)
                    if (reason != null) {
                        call.respond(HttpStatusCode.ServiceUnavailable,
                            jsonOf("error" to reason, "platform" to "android"))
                    } else {
                        call.respond(HttpStatusCode.NotFound, jsonOf("error" to "not found: $path"))
                    }
                }
            }
        }
    }

    private suspend fun io.ktor.server.application.ApplicationCall.forwardBlender(
        method: String,
        path: String,
        body: String? = null,
        timeoutMs: Int = 120_000,
    ) {
        val base = AppConfig.activeBaseUrl()
        val pc = BlenderProxy.target(base)
        if (pc == null) {
            respond(
                HttpStatusCode.ServiceUnavailable,
                jsonOf(
                    "error" to "Blender runs on the PC",
                    "detail" to "This Android server cannot run Blender. Configure a PC server in Settings, or use the PC Lenswright server.",
                ))
            return
        }
        val (code, text) = BlenderProxy.forward(pc, method, path, body, timeoutMs)
        if (code == 0) {
            respond(HttpStatusCode.BadGateway, jsonOf("error" to "PC server unreachable"))
            return
        }
        respondText(text, status = HttpStatusCode.fromValue(code), contentType = ContentType.Application.Json)
    }

    private fun voicesFile() = File(appContext!!.filesDir, "voices.json")

    private fun loadVoices(): List<VoiceProfile> =
        appContext?.let {
            val f = voicesFile()
            if (f.isFile) VoiceProfiles.decode(f.readText()) else emptyList()
        } ?: emptyList()

    private fun saveVoices(profiles: List<VoiceProfile>) {
        appContext?.let { voicesFile().writeText(VoiceProfiles.encode(profiles)) }
    }

    private fun mcpFile() = File(appContext!!.filesDir, "mcp-servers.json")

    private fun loadMcpServers(): List<McpServerConfig> = appContext?.let {
        val f = mcpFile()
        if (f.isFile) McpServers.decode(f.readText()) else emptyList()
    } ?: emptyList()

    private fun saveMcpServers(servers: List<McpServerConfig>) {
        appContext?.let { mcpFile().writeText(McpServers.encode(servers)) }
    }

    // ---------- neural TTS (sherpa-onnx: Supertonic 3 / ZipVoice clone) ----------

    private fun installedTtsModels(): List<Pair<ModelAsset, File>> =
        ModelCatalog.forKind("tts")
            .filter { downloader.isReady(it.id) }
            .map { it to downloader.modelDir(it.id) }

    private fun findTtsModel(id: String): Pair<ModelAsset, File>? =
        ModelCatalog.forKind("tts").firstOrNull { it.id == id }
            ?.takeIf { downloader.isReady(it.id) }
            ?.let { it to downloader.modelDir(it.id) }

    private fun neuralTtsVoices(): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        for ((asset, dir) in installedTtsModels()) {
            if (SherpaTtsEngine.modelKind(dir) == "supertonic") {
                SherpaTtsEngine.SUPERTONIC_VOICE_NAMES.forEachIndexed { sid, name ->
                    out.add(mapOf(
                        "id" to "${asset.id}:$sid",
                        "name" to "Supertonic · $name",
                        "language" to "multi",
                        "source" to "neural",
                        "model" to asset.id,
                        "sid" to sid,
                    ))
                }
            }
        }
        return out
    }

    private fun voicesDir(): File = File(appContext!!.filesDir, "voices").apply { mkdirs() }

    private fun cloneAudioFile(profile: VoiceProfile): File? {
        val safe = profile.referenceFile.substringAfterLast('/')
        if (safe.isBlank() || safe.contains("..")) return null
        return File(voicesDir(), safe).takeIf { it.isFile }
    }

    private fun cloneTextFile(profile: VoiceProfile): File? {
        val base = profile.referenceFile.substringAfterLast('/').substringBeforeLast('.')
        if (base.isBlank()) return null
        return File(voicesDir(), "$base.txt").takeIf { it.isFile }
    }

    private suspend fun handleSpeech(call: io.ktor.server.application.ApplicationCall) {
        val raw = call.receiveText()
        val json = try { com.google.gson.JsonParser.parseString(raw).asJsonObject } catch (_: Exception) { com.google.gson.JsonObject() }
        val input = (json.get("input")?.asString ?: json.get("text")?.asString ?: "").trim()
        if (input.isEmpty()) {
            call.respond(io.ktor.http.HttpStatusCode.BadRequest, jsonOf("error" to "missing input"))
            return
        }
        val voice = json.get("voice")?.asString ?: ""
        val lang = json.get("language")?.asString
        val speedIn = json.get("speed")?.asFloat ?: 1.0f
        val voiceId = json.get("voice_id")?.asString ?: ""
        val emotion = json.get("emotion")?.asString ?: ""
        val modelParam = json.get("model")?.asString ?: ""
        val sidParam = runCatching {
            json.get("sid")?.asString?.toIntOrNull() ?: json.get("speaker")?.asString?.toIntOrNull()
        }.getOrNull()

        val ctx = appContext
        if (ctx == null) {
            call.respond(io.ktor.http.HttpStatusCode.ServiceUnavailable, jsonOf("error" to "no application context"))
            return
        }

        val profiles = loadVoices()
        val profile = profiles.firstOrNull { it.id.isNotBlank() && it.id == voiceId }
            ?: profiles.firstOrNull { it.id.isNotBlank() && it.id == voice.trim() }
        val explicitSystem = modelParam.equals("system", true) ||
            modelParam.equals("android-system-tts", true) ||
            voice.trim().equals("system", true)

        var neuralId = ""
        var sid = sidParam ?: 0
        var language = (lang?.takeIf { it.isNotBlank() } ?: defaultLanguage()).trim().lowercase().take(2)
        var clonedProfile: VoiceProfile? = null
        if (!explicitSystem) {
            if (modelParam.isNotBlank()) {
                val m = modelParam.trim()
                val head = m.substringBefore(":")
                if (m.contains(":") && ModelCatalog.forKind("tts").any { it.id == head }) {
                    neuralId = head
                    sid = m.substringAfter(":").toIntOrNull() ?: sid
                } else {
                    neuralId = m
                }
                if (voice.trim().toIntOrNull() != null) sid = voice.trim().toInt()
            } else {
                val v = voice.trim()
                val head = v.substringBefore(":")
                if (v.contains(":") && ModelCatalog.forKind("tts").any { it.id == head }) {
                    neuralId = head
                    sid = v.substringAfter(":").toIntOrNull() ?: 0
                } else if (profile != null && profile.source == "cloned") {
                    clonedProfile = profile
                    neuralId = "zipvoice-clone-en"
                    language = profile.language.ifBlank { "en" }.take(2)
                } else if (profile != null) {
                    language = profile.language.ifBlank { language }.take(2)
                } else if (v.matches(Regex("[a-zA-Z]{2}(-[A-Za-z]{2})?"))) {
                    language = v.take(2).lowercase()
                }
            }
            // Automatic neural default: Supertonic 3 when installed and the language is supported.
            if (neuralId.isEmpty() && profile == null) {
                if (findTtsModel("supertonic-3-tts") != null && language in SherpaTtsEngine.SUPERTONIC_LANGS) {
                    neuralId = "supertonic-3-tts"
                }
            }
        }

        if (neuralId.isNotBlank()) {
            val found = findTtsModel(neuralId)
            if (found == null) {
                call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                    "error" to "tts model not downloaded",
                    "detail" to "$neuralId is not installed. Open Models → Text-to-speech and download it.",
                    "model" to neuralId,
                ))
                return
            }
            val (asset, dir) = found
            val kind = SherpaTtsEngine.modelKind(dir)
            var refAudio: FloatArray? = null
            var refRate = 0
            var refText: String? = null
            if (kind == "zipvoice") {
                val cp = clonedProfile
                    ?: profiles.firstOrNull { it.id.isNotBlank() && it.source == "cloned" && (it.id == voiceId || it.id == voice.trim()) }
                if (cp == null) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf(
                        "error" to "ZipVoice needs a cloned voice",
                        "detail" to "Create a voice with POST /v1/audio/voices/clone and pass voice_id.",
                    ))
                    return
                }
                val audioFile = cloneAudioFile(cp)
                val ready = audioFile?.let { runCatching { PcmWav.decode(it.readBytes()) }.getOrNull() }
                if (ready == null) {
                    call.respond(HttpStatusCode.Conflict, jsonOf(
                        "error" to "cloned voice reference audio is missing", "voice_id" to cp.id))
                    return
                }
                refAudio = ready.first
                refRate = ready.second
                refText = cloneTextFile(cp)?.readText(Charsets.UTF_8)?.trim().orEmpty()
                if (refText.isBlank()) {
                    call.respond(HttpStatusCode.Conflict, jsonOf(
                        "error" to "cloned voice has no reference transcript", "voice_id" to cp.id))
                    return
                }
                language = cp.language.ifBlank { "en" }.take(2)
            }
            if (emotion.isNotBlank()) {
                call.response.headers.append("X-Emotion-Requested", emotion)
                call.response.headers.append(
                    "X-Emotion-Applied", VoiceProfiles.isApplied(emotion).toString())
            }
            val effSpeed = (speedIn * VoiceProfiles.speedFactor(emotion)).coerceIn(0.5f, 2.0f)
            val bytes = withContext(Dispatchers.IO) {
                if (!SherpaTtsEngine.isReadyFor(asset.id, dir)) {
                    SherpaTtsEngine.init(ctx, asset.id, dir)
                }
                if (!SherpaTtsEngine.isReadyFor(asset.id, dir)) null
                else SherpaTtsEngine.synthesize(
                    modelId = asset.id, dir = dir, text = input,
                    sid = sid, speed = effSpeed, language = language,
                    referenceAudio = refAudio, referenceSampleRate = refRate, referenceText = refText,
                )
            }
            if (bytes == null) {
                call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                    "error" to "neural TTS failed",
                    "model" to asset.id,
                    "detail" to SherpaTtsEngine.lastError,
                ))
                return
            }
            call.response.headers.append("X-TTS-Engine", asset.id)
            call.response.headers.append("X-TTS-Kind", kind)
            if (sid != 0) call.response.headers.append("X-TTS-Voice", sid.toString())
            call.respond(io.ktor.http.content.ByteArrayContent(bytes, io.ktor.http.ContentType.parse("audio/wav")))
            return
        }

        // ---- system TTS path (device TextToSpeech) ----
        if (emotion.isNotBlank()) {
            call.response.headers.append("X-Emotion-Requested", emotion)
            call.response.headers.append(
                "X-Emotion-Applied", VoiceProfiles.isApplied(emotion).toString())
        }
        // An explicit voice code wins; otherwise honour language, then the language of the app.
        val localeCode = if (voice.matches(Regex("[a-zA-Z]{2}(-[A-Za-z]{2})?"))) voice
        else (profile?.language?.takeIf { it.isNotBlank() } ?: (lang?.takeIf { it.isNotBlank() } ?: voice.ifBlank { defaultLanguage() }))
        val speed = (speedIn * VoiceProfiles.speedFactor(emotion)).coerceIn(0.5f, 2.0f)
        val pitch = VoiceProfiles.pitchFactor(emotion)
        val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            SystemTts.synthesize(ctx, input, localeCode, speed, pitch)
        }

        if (bytes == null) {
            call.respond(io.ktor.http.HttpStatusCode.ServiceUnavailable,
                jsonOf(
                    "error" to "TTS not available for language $localeCode on this device",
                    "detail" to SystemTts.lastError,
                ))
            return
        }
        call.respond(io.ktor.http.content.ByteArrayContent(bytes, io.ktor.http.ContentType.parse("audio/wav")))
    }

    /**
     * JSON `{format, title, text, filename?, request_id?}` -> a generated
     * document written to the output store. Formats: txt, md, csv, json,
     * docx, pdf (see [DocumentText]).
     */
    private suspend fun handleDocumentCreate(call: io.ktor.server.application.ApplicationCall) {
        val root = try {
            org.json.JSONObject(call.receiveText())
        } catch (e: Exception) {
            call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "body must be JSON"))
            return
        }
        val format = root.optString("format", "txt").trim().lowercase().ifEmpty { "txt" }
        val title = root.optString("title", "")
        val text = root.optString("text", "")
        val filename = root.optString("filename", "")
        val requestId = root.optString("request_id", "")
        if (text.isEmpty() && title.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "text or title is required"))
            return
        }
        if (text.length > DocumentText.MAX_TEXT_CHARS) {
            call.respond(HttpStatusCode.PayloadTooLarge, jsonOf(
                "error" to "text too large",
                "limit" to DocumentText.MAX_TEXT_CHARS,
            ))
            return
        }
        val created = try {
            DocumentText.create(format, title, text, filename)
        } catch (e: IllegalArgumentException) {
            call.respond(HttpStatusCode.BadRequest, jsonOf("error" to (e.message ?: "unsupported format")))
            return
        }
        val ctx = appContext ?: run {
            call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
            return
        }
        val rid = requestId.ifEmpty { UUID.randomUUID().toString() }
        val ext = created.filename.substringAfterLast('.', "bin")
        val meta = try {
            OutputStore.store(
                ctx, "text", ".$ext", created.bytes, rid,
                mapOf("mime" to created.mime, "title" to title, "created_by" to "documents/create"),
            )
        } catch (e: Exception) {
            call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "cannot store: ${e.message}"))
            return
        }
        call.respond(jsonOf(
            "filename" to created.filename,
            "mime" to created.mime,
            "size" to created.bytes.size,
            "output" to meta,
            "request_id" to rid,
            "engine" to "document-text",
        ))
    }

    private suspend fun handleDocumentExtract(call: io.ktor.server.application.ApplicationCall) {
        var bytes = ByteArray(0)
        var filename = "document"
        var password = ""
        var language = "auto"
        val ct = call.request.contentType()
        if (ct.match(io.ktor.http.ContentType.MultiPart.FormData)) {
            call.receiveMultipart().forEachPart { part ->
                when (part) {
                    is PartData.FileItem -> {
                        filename = part.originalFileName ?: filename
                        bytes = part.provider().readBytes()
                    }
                    is PartData.FormItem -> when (part.name) {
                        "password" -> password = part.value
                        "language" -> language = part.value.ifBlank { "auto" }
                        "file" -> {} // ignore
                        else -> {}
                    }
                    else -> {}
                }
                part.dispose()
            }
        } else {
            val body = call.receiveText()
            if (body.isNotBlank()) {
                val root = try { Json.parseToJsonElement(body).jsonObject } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "body must be JSON or multipart"))
                    return
                }
                val b64 = root["file"]?.jsonPrimitive?.contentOrNull
                    ?: root["image"]?.jsonPrimitive?.contentOrNull
                    ?: root["data"]?.jsonPrimitive?.contentOrNull
                    ?: ""
                if (b64.isNotEmpty()) {
                    try { bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT) } catch (e: Exception) {
                        call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "invalid base64"))
                        return
                    }
                }
                filename = root["filename"]?.jsonPrimitive?.contentOrNull ?: filename
                password = root["password"]?.jsonPrimitive?.contentOrNull ?: password
                language = root["language"]?.jsonPrimitive?.contentOrNull ?: language
            }
        }
        if (bytes.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "missing file"))
            return
        }
        val ext = filename.substringAfterLast('.', "").lowercase()
        val ctx = appContext
        if (ctx == null) {
            call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
            return
        }

        // Text and office formats that need no Android runtime (txt, md,
        // csv, json, xml, docx, pptx, xlsx, odt, ...). The Rust core handles
        // text, DOCX and PDF when its library is loaded; Kotlin is the
        // fallback and covers the remaining office formats.
        val simple = LwNative.extractDocument(bytes, filename)
            ?: DocumentText.extract(bytes, ext)
        if (simple != null) {
            call.respond(jsonOf(
                "text" to simple.text,
                "method" to simple.method,
                "pages" to 0,
                "filename" to filename,
            ))
            return
        }

        // Images: OCR
        if (ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "tif", "tiff")) {
            requireModelReady(XiaomiOcrEngine.MODEL_ID)
            releaseResidentForOcr()
            val text: String? = try {
                withContext(heavyDispatcher) {
                    requireThermal(ctx)
                    val avail = availableMb()
                    val needed = XiaomiOcrEngine.effectiveNeededMb(avail)
                    requireMemory(needed, "the Xiaomi-OCR-0 engine")
                    val png = XiaomiOcrEngine.prep(bytes)
                    if (png == null) null
                    else XiaomiOcrEngine.run(
                        java.io.File(downloader.modelDir(XiaomiOcrEngine.MODEL_ID), XiaomiOcrEngine.MODEL_FILE),
                        png,
                        XiaomiOcrEngine.prompt(language),
                        cacheDir = java.io.File(ctx.cacheDir, "litertlm-ocr"),
                    )
                }
            } catch (t: Throwable) {
                if (t is ModelWillNotLoadError) throw t
                throw ModelWillNotLoadError("OCR engine failed: ${t.javaClass.simpleName}: ${t.message}", -1, -1)
            }
            if (text == null) {
                call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "invalid image"))
                return
            }
            call.respond(jsonOf("text" to text, "method" to "ocr", "pages" to 1, "filename" to filename, "engine" to "litertlm-xiaomi-ocr-0"))
            return
        }

        // PDF: render pages and OCR each
        if (ext == "pdf") {
            requireModelReady(XiaomiOcrEngine.MODEL_ID)
            releaseResidentForOcr()
            val tmpPdf = java.io.File(ctx.cacheDir, "doc_${System.nanoTime()}.pdf")
            tmpPdf.writeBytes(bytes)
            val parts = mutableListOf<String>()
            var pages = 0
            try {
                val pfd = android.os.ParcelFileDescriptor.open(tmpPdf, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = android.graphics.pdf.PdfRenderer(pfd)
                pages = renderer.pageCount
                val cap = 20
                for (i in 0 until minOf(pages, cap)) {
                    val page = renderer.openPage(i)
                    val scale = 2
                    val bmp = android.graphics.Bitmap.createBitmap(page.width * scale, page.height * scale, android.graphics.Bitmap.Config.ARGB_8888)
                    page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    page.close()
                    val baos = java.io.ByteArrayOutputStream()
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
                    bmp.recycle()
                    val pngBytes = baos.toByteArray()
                    val pageText = try {
                        withContext(heavyDispatcher) {
                            requireThermal(ctx)
                            val avail = availableMb()
                            val needed = XiaomiOcrEngine.effectiveNeededMb(avail)
                            requireMemory(needed, "the Xiaomi-OCR-0 engine")
                            val png = XiaomiOcrEngine.prep(pngBytes)
                            if (png == null) null
                            else XiaomiOcrEngine.run(
                                java.io.File(downloader.modelDir(XiaomiOcrEngine.MODEL_ID), XiaomiOcrEngine.MODEL_FILE),
                                png,
                                XiaomiOcrEngine.prompt(language),
                                cacheDir = java.io.File(ctx.cacheDir, "litertlm-ocr"),
                            )
                        }
                    } catch (t: Throwable) {
                        null
                    }
                    if (!pageText.isNullOrBlank()) {
                        parts.add("--- Page ${i + 1} ---\\n${pageText.trim()}")
                    }
                }
                renderer.close()
                pfd.close()
            } finally {
                tmpPdf.delete()
            }
            val text = parts.joinToString("\\n\\n")
            call.respond(jsonOf("text" to text, "method" to "pdf-ocr", "pages" to pages, "filename" to filename, "engine" to "litertlm-xiaomi-ocr-0"))
            return
        }

        call.respond(HttpStatusCode.UnsupportedMediaType, jsonOf("error" to "unsupported file type .$ext"))
    }

    /** PCM16 mono at [rate] -> float32 mono at 16 kHz (linear interpolation). */
    private fun resamplePcm16(raw: ByteArray, rate: Int): FloatArray {
        val n = raw.size / 2
        if (n <= 0) return FloatArray(0)
        val src = FloatArray(n) { i ->
            val lo = raw[2 * i].toInt() and 0xFF
            val hi = raw[2 * i + 1].toInt()
            (((hi shl 8) or lo).toShort()).toFloat() / 32768f
        }
        if (rate == 16000 || n == 1) return src
        val outN = maxOf(1, Math.round(n * 16000.0 / rate).toInt())
        return FloatArray(outN) { i ->
            val pos = i * (n - 1).toDouble() / maxOf(1, outN - 1)
            val idx = pos.toInt().coerceIn(0, n - 1)
            if (idx >= n - 1) src[n - 1] else {
                val frac = (pos - idx).toFloat()
                src[idx] * (1f - frac) + src[idx + 1] * frac
            }
        }
    }

    // ---------- video analyze (transcript + on-screen OCR) ----------

    private fun videoSnapshot(job: VideoJob): Map<String, Any?> {
        val elapsed = if (job.startedAt > 0) {
            ((if (job.finishedAt > 0) job.finishedAt else System.currentTimeMillis()) - job.startedAt) / 1000.0
        } else 0.0
        return linkedMapOf(
            "id" to job.id, "kind" to "video_analyze", "state" to job.state,
            "stage" to job.stage, "percent" to job.percent,
            "message" to job.message, "error" to job.error,
            "mode" to job.mode, "order" to job.order,
            "frames_done" to job.framesDone, "frames_total" to job.framesTotal,
            "asr_done" to job.asrDone,
            "started" to job.startedAt / 1000.0,
            "finished" to if (job.finishedAt > 0) job.finishedAt / 1000.0 else null,
            "elapsed" to elapsed,
            "result" to job.result,
            "outputs" to (job.result?.get("outputs") ?: emptyList<Any>()),
        )
    }

    private fun videoUpdate(
        job: VideoJob,
        state: String? = null,
        stage: String? = null,
        percent: Int? = null,
        message: String? = null,
        framesDone: Int? = null,
        framesTotal: Int? = null,
        asrDone: Boolean? = null,
        error: String? = null,
    ) {
        if (state != null) job.state = state
        if (stage != null) job.stage = stage
        if (percent != null) job.percent = percent.coerceIn(0, 100)
        if (message != null) job.message = message
        if (framesDone != null) job.framesDone = framesDone
        if (framesTotal != null) job.framesTotal = framesTotal
        if (asrDone != null) job.asrDone = asrDone
        if (error != null) job.error = error
        jobStore?.update(job.id, done = job.percent.toLong(), total = 100, message = job.message)
    }

    private suspend fun ocrBytesForVideo(
        ctx: android.content.Context,
        bytes: ByteArray,
        language: String,
        maxTokens: Int,
    ): String {
        val png = XiaomiOcrEngine.prep(bytes)
            ?: throw RuntimeException("invalid frame image")
        val pngFile = File(ctx.cacheDir, "vocr_${System.nanoTime()}.png")
        try {
            pngFile.writeBytes(png)
            return withContext(heavyDispatcher) {
                requireThermal(ctx)
                val reply = NativeWorkerClient.ocr(
                    ctx, pngFile, downloader.modelDir(XiaomiOcrEngine.MODEL_ID),
                    XiaomiOcrEngine.prompt(language), maxTokens,
                )
                if (!reply.ok) throw RuntimeException("OCR worker failed: ${reply.error}")
                reply.text
            }
        } finally {
            runCatching { pngFile.delete() }
        }
    }

    private suspend fun transcribeVideoFile(
        ctx: android.content.Context,
        videoFile: File,
        options: VideoOptions,
        job: VideoJob,
        onProgress: (Double) -> Unit,
    ): List<VideoSpeechSegment> {
        val requested = options.asrModel.ifBlank { "turbo" }
        val modelAsset = WhisperModelAlias.toAsset(requested)
        if (!modelAsset.lowercase().startsWith("whisper")) {
            throw RuntimeException("$requested is not supported by the video pipeline on Android; use a whisper model")
        }
        val installedAudio = (downloader.allAssets() + downloader.orphanAssets())
            .filter { it.kind == "audio" && downloader.isReady(it.id) }
        val effectiveModel = when {
            downloader.isReady(modelAsset) -> modelAsset
            installedAudio.isNotEmpty() -> installedAudio.first().id
            else -> modelAsset
        }
        switchTo("audio", effectiveModel)
        requireModelReady(effectiveModel)
        val modelFile = downloader.getModelFile(effectiveModel)
            ?: throw ModelWillNotLoadError("$effectiveModel model file missing", -1, -1)
        val pcm = withContext(heavyDispatcher) {
            AudioDecoder.decodeFileToPcmFloats(videoFile)
        }
        if (pcm.isEmpty()) throw RuntimeException("could not decode audio from video")
        val chunkSize = 30 * 16000
        val totalSeconds = maxOf(1.0, pcm.size / 16000.0)
        val out = ArrayList<VideoSpeechSegment>()
        var offset = 0
        while (offset < pcm.size) {
            if (job.cancel) throw VideoCancelledException()
            val end = minOf(offset + chunkSize, pcm.size)
            val chunk = pcm.copyOfRange(offset, end)
            val offsetSec = offset / 16000.0
            val raw = withContext(heavyDispatcher) {
                WhisperLib.transcribeSegments(
                    modelFile = modelFile,
                    samples = chunk,
                    language = options.language.ifBlank { defaultLanguage() },
                    translate = false,
                    offsetSeconds = offsetSec,
                )
            }
            if (raw.startsWith("[error]") || raw.startsWith("[stub]")) {
                throw RuntimeException("transcription failed: ${raw.take(200)}")
            }
            for (line in raw.lineSequence()) {
                val parts = line.split('\t')
                if (parts.size < 3) continue
                val a = parts[0].toDoubleOrNull() ?: continue
                val b = parts[1].toDoubleOrNull() ?: continue
                val text = parts.drop(2).joinToString("\t").trim()
                if (text.isNotEmpty()) out.add(VideoSpeechSegment(a, b, text))
            }
            offset = end
            onProgress(((offset / 16000.0) / totalSeconds).coerceIn(0.0, 1.0))
        }
        return VideoAnalysis.normalizeSegments(out)
    }

    private suspend fun runVideoJob(
        ctx: android.content.Context,
        job: VideoJob,
        videoFile: File,
        workDir: File,
        options: VideoOptions,
        transcriptSegments: List<VideoSpeechSegment>?,
        originalName: String,
    ) {
        videoUpdate(job, state = "running", stage = "probe", message = "probing media", percent = 0)
        try {
            if (job.cancel) throw VideoCancelledException()
            val info = withContext(Dispatchers.IO) { VideoAnalyzer.probe(videoFile) }
            val warnings = Collections.synchronizedList(ArrayList<String>())
            var effectiveMode = options.mode
            if (effectiveMode in setOf("transcript", "transcript+ocr") && !info.hasAudio) {
                if (effectiveMode == "transcript+ocr") {
                    effectiveMode = "ocr"
                    warnings.add("no audio stream: narrowed mode to ocr")
                } else {
                    throw RuntimeException("video has no audio stream")
                }
            }
            if (effectiveMode in setOf("ocr", "transcript+ocr") && !info.hasVideo) {
                if (effectiveMode == "transcript+ocr") {
                    effectiveMode = "transcript"
                    warnings.add("no video stream: narrowed mode to transcript")
                } else {
                    throw RuntimeException("file has no video stream")
                }
            }
            val useAsr = effectiveMode in setOf("transcript", "transcript+ocr")
            val useOcr = effectiveMode in setOf("ocr", "transcript+ocr")
            val reused = useAsr && transcriptSegments != null
            if (useOcr) requireModelReady(XiaomiOcrEngine.MODEL_ID)
            videoUpdate(job, stage = "probe", percent = 5,
                message = String.format(Locale.US, "%.1fs · %s", info.duration, effectiveMode))

            val speech = Collections.synchronizedList(ArrayList<VideoSpeechSegment>())
            val ocrFrames = Collections.synchronizedList(ArrayList<VideoOcrFrame>())
            var languageUsed = options.language
            var framesExtracted = 0
            var framesKept = 0
            var ocrDuplicates = 0
            var ocrModelUsed = ""
            var keptForZip: List<VideoFrame> = emptyList()

            suspend fun runAsrStage() {
                if (job.cancel) throw VideoCancelledException()
                if (reused) {
                    speech.addAll(VideoAnalysis.normalizeSegments(transcriptSegments!!))
                    videoUpdate(job, stage = "asr", asrDone = true, percent = 45,
                        message = "reused transcript (${speech.size} segments)")
                    return
                }
                videoUpdate(job, stage = "asr", asrDone = false, percent = 10,
                    message = "ASR ${options.asrModel}")
                val segs = transcribeVideoFile(ctx, videoFile, options, job) { frac ->
                    videoUpdate(job, stage = "asr", asrDone = false,
                        percent = 10 + (frac * 35).toInt(),
                        message = "ASR ${(frac * 100).toInt()}%")
                }
                speech.addAll(segs)
                languageUsed = options.language
                videoUpdate(job, stage = "asr", asrDone = true, percent = 45,
                    message = "ASR done (${segs.size} segments)")
                withContext(heavyDispatcher) { EngineRelease.releaseWhisper() }
            }

            suspend fun runOcrStage() {
                if (job.cancel) throw VideoCancelledException()
                videoUpdate(job, stage = "frames", percent = 20, message = "extracting frames")
                val frameRes = withContext(Dispatchers.IO) {
                    VideoAnalyzer.extractFrames(ctx, videoFile, options, workDir,
                        cancelled = { job.cancel })
                }
                synchronized(warnings) { warnings.addAll(frameRes.warnings) }
                framesExtracted = frameRes.extracted
                videoUpdate(job, stage = "dedupe", framesTotal = framesExtracted,
                    percent = 25, message = "deduping ${frameRes.extracted} frames")
                val kept = if (options.dedupe) {
                    withContext(Dispatchers.IO) {
                        VideoAnalyzer.dedupeFrames(frameRes.frames, options.dedupeThreshold,
                            cancelled = { job.cancel })
                    }
                } else frameRes.frames
                keptForZip = kept
                framesKept = kept.size
                videoUpdate(job, stage = "ocr", framesTotal = kept.size, framesDone = 0,
                    percent = 30, message = "OCR ${kept.size} unique frames")
                withContext(heavyDispatcher) {
                    releaseResidentForOcr()
                    requireThermal(ctx)
                }
                var lastNorm = ""
                for ((idx, frame) in kept.withIndex()) {
                    if (job.cancel) throw VideoCancelledException()
                    val outFile = File(workDir, "ocr_${idx}.jpg")
                    try {
                        withContext(Dispatchers.IO) {
                            VideoAnalyzer.prepareOcrFrame(frame, options.ocrMaxSide, outFile)
                        }
                        val text = ocrBytesForVideo(ctx, outFile.readBytes(),
                            options.language.ifBlank { "auto" }, options.ocrMaxTokens)
                        ocrModelUsed = XiaomiOcrEngine.MODEL_ID
                        val clean = VideoAnalysis.cleanOcrText(text)
                        if (clean.length >= options.ocrMinChars) {
                            val norm = clean.replace(Regex("\\s+"), " ").trim().lowercase()
                            if (norm.isNotEmpty() && norm == lastNorm) {
                                ocrDuplicates++
                            } else {
                                lastNorm = norm
                                ocrFrames.add(VideoOcrFrame(frame.time, clean, XiaomiOcrEngine.MODEL_ID))
                            }
                        }
                    } catch (e: VideoCancelledException) {
                        throw e
                    } catch (e: Exception) {
                        warnings.add(String.format(Locale.US,
                            "OCR failed at %.1fs: %s", frame.time,
                            (e.message ?: e.javaClass.simpleName).take(200)))
                    } finally {
                        runCatching { outFile.delete() }
                    }
                    val pct = 30 + (((idx + 1) * 65) / maxOf(1, kept.size))
                    videoUpdate(job, stage = "ocr", framesDone = idx + 1, percent = pct,
                        message = "OCR frame ${idx + 1}/${kept.size}")
                }
            }

            if (useAsr && useOcr) {
                when (options.order) {
                    "parallel" -> coroutineScope {
                        val a = async { runAsrStage() }
                        val b = async { runOcrStage() }
                        a.await()
                        b.await()
                    }
                    "ocr_first" -> {
                        runOcrStage()
                        runAsrStage()
                    }
                    else -> {
                        runAsrStage()
                        runOcrStage()
                    }
                }
            } else if (useAsr) {
                runAsrStage()
            } else {
                runOcrStage()
            }
            if (job.cancel) throw VideoCancelledException()
            videoUpdate(job, stage = "merge", percent = 96, message = "merging transcript and screen text")

            val speechList = speech.toList()
            val ocrList = ocrFrames.toList()
            val duration = maxOf(
                info.duration,
                speechList.maxOfOrNull { it.end } ?: 0.0,
                ocrList.maxOfOrNull { it.time } ?: 0.0,
            )
            val merged = VideoAnalysis.mergeTimeline(speechList, ocrList, duration)
            val screenCues = ArrayList<Triple<Double, Double, String>>()
            for ((i, frame) in ocrList.withIndex()) {
                val start = frame.time
                var end = if (i + 1 < ocrList.size) ocrList[i + 1].time else duration
                if (end <= start) end = start + 1.0
                screenCues.add(Triple(start, end, frame.text))
            }
            val speechCues = speechList.map { Triple(it.start, it.end, it.text) }
            val outputSet = options.outputs.toSet()
            val outputs = ArrayList<Map<String, Any?>>()
            val prefix = VideoAnalysis.safeName(originalName)

            fun storeArtifact(suffix: String, ext: String, data: ByteArray, key: String) {
                val meta = OutputStore.storeNamed(
                    ctx, "video", "$prefix-$suffix", ext, data,
                    mapOf("engine" to "video-analyze", "output" to key),
                )
                val row = LinkedHashMap<String, Any?>()
                row.putAll(meta)
                row["output"] = key
                outputs.add(row)
            }

            val elapsed = ((System.currentTimeMillis() - job.startedAt) / 1000.0)
            val stats = linkedMapOf<String, Any?>(
                "speech_segments" to speechList.size,
                "ocr_frames" to ocrList.size,
                "ocr_duplicates_skipped" to ocrDuplicates,
                "frames_extracted" to framesExtracted,
                "frames_kept" to framesKept,
                "elapsed" to elapsed,
            )
            val segmentsJson = merged.map { e ->
                val out = linkedMapOf<String, Any?>(
                    "start" to e.start, "end" to e.end,
                    "speech" to e.speech, "on_screen" to e.onScreen,
                )
                linkedMapOf<String, Any?>(
                    "start" to e.start, "end" to e.end,
                    "speech" to e.speech, "on_screen" to e.onScreen,
                    "output" to out, "source" to e.source,
                )
            }
            val payload = linkedMapOf<String, Any?>(
                "video" to linkedMapOf<String, Any?>(
                    "name" to File(originalName).name,
                    "duration" to duration,
                    "fps" to info.fps, "width" to info.width, "height" to info.height,
                    "has_video" to info.hasVideo, "has_audio" to info.hasAudio,
                    "video_codec" to info.videoCodec, "audio_codec" to info.audioCodec,
                    "size_bytes" to info.sizeBytes,
                ),
                "mode" to effectiveMode,
                "requested_mode" to options.mode,
                "order" to options.order,
                "language" to languageUsed.ifBlank { options.language },
                "asr_model" to options.asrModel,
                "asr_reused" to reused,
                "ocr_model" to ocrModelUsed.ifBlank { XiaomiOcrEngine.MODEL_ID },
                "scene_threshold" to options.sceneThreshold,
                "max_fps" to options.maxFps,
                "dedupe" to options.dedupe,
                "dedupe_threshold" to options.dedupeThreshold,
                "ocr_min_chars" to options.ocrMinChars,
                "ocr_max_side" to options.ocrMaxSide,
                "ocr_max_tokens" to options.ocrMaxTokens,
                "stats" to stats,
                "warnings" to synchronized(warnings) { warnings.toList() },
                "speech_segments" to speechCues.map {
                    linkedMapOf<String, Any?>("start" to it.first, "end" to it.second, "text" to it.third)
                },
                "ocr_frames" to ocrList.map {
                    linkedMapOf<String, Any?>(
                        "time" to it.time, "text" to it.text,
                        "chars" to it.text.length, "confidence" to null,
                        "model" to it.model.ifBlank { XiaomiOcrEngine.MODEL_ID },
                    )
                },
                "segments" to segmentsJson,
            )
            val gson = com.google.gson.GsonBuilder().setPrettyPrinting().create()
            if ("json" in outputSet) {
                storeArtifact("transcript", ".json", gson.toJson(payload).toByteArray(Charsets.UTF_8), "json")
            }
            if ("srt" in outputSet) {
                storeArtifact("transcript", ".srt",
                    VideoAnalysis.makeSrt(speechCues).toByteArray(Charsets.UTF_8), "srt")
            }
            if ("txt" in outputSet) {
                storeArtifact("transcript", ".txt",
                    speechCues.joinToString("\n") { it.third }.toByteArray(Charsets.UTF_8), "txt")
            }
            if ("md" in outputSet) {
                storeArtifact("transcript", ".md", VideoAnalysis.renderTranscriptMd(
                    File(originalName).nameWithoutExtension, duration, languageUsed, options.asrModel,
                    reused, speechList).toByteArray(Charsets.UTF_8), "md")
            }
            if ("ocr_srt" in outputSet) {
                storeArtifact("screen_text", ".srt",
                    VideoAnalysis.makeSrt(screenCues).toByteArray(Charsets.UTF_8), "ocr_srt")
            }
            if ("ocr_md" in outputSet) {
                storeArtifact("screen_text", ".md", VideoAnalysis.renderScreenMd(
                    File(originalName).nameWithoutExtension, duration, ocrModelUsed, ocrList)
                    .toByteArray(Charsets.UTF_8), "ocr_md")
            }
            if ("ocr_txt" in outputSet) {
                storeArtifact("screen_text", ".txt",
                    ocrList.joinToString("\n\n") { it.text }.toByteArray(Charsets.UTF_8), "ocr_txt")
            }
            val mergedMd = VideoAnalysis.renderMergedMd(
                File(originalName).nameWithoutExtension, duration, effectiveMode, options.order,
                options.asrModel, reused, ocrModelUsed, speechList.size, ocrList.size,
                framesKept, synchronized(warnings) { warnings.toList() }, merged,
            )
            storeArtifact("merged", ".md", mergedMd.toByteArray(Charsets.UTF_8), "merged_md")
            if ("frames_zip" in outputSet) {
                val zipFile = File(workDir, "frames.zip")
                withContext(Dispatchers.IO) { VideoAnalyzer.zipFrames(keptForZip, zipFile) }
                storeArtifact("frames", ".zip", zipFile.readBytes(), "frames_zip")
            }

            val result = LinkedHashMap<String, Any?>()
            result.putAll(payload)
            result["stats"] = stats
            result["outputs"] = outputs
            result["elapsed"] = elapsed
            job.result = result
            job.state = "done"
            job.stage = "done"
            job.message = "done"
            job.percent = 100
            job.finishedAt = System.currentTimeMillis()
            jobStore?.finish(job.id, "done")
            android.util.Log.i("ApiServer",
                "video job ${job.id} done: frames=$framesKept ocr=${ocrList.size} elapsed=${elapsed}s")
        } catch (e: VideoCancelledException) {
            job.state = "cancelled"
            job.error = "cancelled"
            job.message = "cancelled"
            job.finishedAt = System.currentTimeMillis()
            jobStore?.finish(job.id, "cancelled", "cancelled")
        } catch (e: kotlinx.coroutines.CancellationException) {
            job.state = "cancelled"
            job.error = "cancelled"
            job.finishedAt = System.currentTimeMillis()
            jobStore?.finish(job.id, "cancelled", "cancelled")
            throw e
        } catch (e: Throwable) {
            val msg = (e.message ?: e.javaClass.simpleName).take(300)
            job.state = "error"
            job.error = msg
            job.message = msg
            job.finishedAt = System.currentTimeMillis()
            jobStore?.finish(job.id, "error", msg)
            android.util.Log.e("ApiServer", "video job ${job.id} failed: $msg", e)
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private suspend fun transcribeRealtime(
        samples: FloatArray,
        requested: String,
        language: String?,
    ): String {
        if (samples.isEmpty()) return ""
        val installed = downloader.allAssets()
            .filter { it.kind == "audio" && downloader.isReady(it.id) }
        val needle = requested.lowercase()
        val picked = when {
            downloader.isReady(requested) -> requested
            needle.contains("turbo") -> installed.firstOrNull { it.id.contains("turbo", true) }?.id
            needle.contains("large") -> installed.firstOrNull { it.id.contains("large", true) }?.id
            needle.contains("small") -> installed.firstOrNull { it.id.contains("small", true) }?.id
            else -> null
        } ?: installed.firstOrNull()?.id ?: requested
        switchTo("audio", picked)
        requireModelReady(picked)
        val file = downloader.getModelFile(picked)
            ?: throw ModelWillNotLoadError("$picked model file missing", -1, -1)
        val text = withContext(Dispatchers.Default) {
            WhisperLib.transcribe(file, samples, language ?: "auto")
        }
        // WhisperLib reports native failure in-band. The HTTP handlers check
        // these prefixes; the realtime path must too, or an [error] string is
        // streamed as a completed transcript.
        if (text.startsWith("[error]") || text.startsWith("[stub]")) {
            throw IllegalStateException(
                text.removePrefix("[error]").removePrefix("[stub]").trim()
                    .ifEmpty { "transcription failed" })
        }
        return text
    }

    private suspend fun handleAudio(call: io.ktor.server.application.ApplicationCall, translation: Boolean) {
        var filename = ""
        var bytes = ByteArray(0)
        var model = "whisper-large-v3-turbo"
        var engine = ""
        var language = defaultLanguage()
        var autoSplit = true
        var responseFormat = "json"
        var outputFormat = ""
        var deleteSource = false
        call.receiveMultipart().forEachPart { part ->
            when (part) {
                is PartData.FileItem -> if (part.name == "audio" || part.name == "file") {
                    filename = part.originalFileName ?: "audio"
                    bytes = part.provider().readBytes()
                }
                is PartData.FormItem -> when (part.name) {
                    "model" -> model = part.value
                    "engine" -> engine = part.value
                    "language" -> language = part.value
                    "auto_split" -> autoSplit = part.value.lowercase() in setOf("true", "1", "yes", "on")
                    "response_format" -> responseFormat = part.value.lowercase()
                    "output_format" -> outputFormat = part.value.lowercase()
                    "delete_source" -> deleteSource = part.value.lowercase() in setOf("true", "1", "yes", "on")
                }
                else -> {}
            }
            part.dispose()
        }
        if (bytes.isEmpty()) {
// Empty / bad file → 400/415, never 500 (contract).
            call.respond(HttpStatusCode.BadRequest, jsonOf("error" to "empty audio file"))
            return
        }
// No hard size limit: long files are split into chunks (auto-split).
        val ext = filename.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty() && ext !in ALLOWED_AUDIO_EXT) {
            call.respond(HttpStatusCode.UnsupportedMediaType, jsonOf("error" to "unsupported extension .$ext"))
            return
        }
        val requestedModel = model
        val qwenRequested = engine.equals("qwen3-asr", true) ||
            engine.equals("qwen", true) ||
            model.lowercase().startsWith("qwen3-asr")
        val modelAsset = if (qwenRequested) model else WhisperModelAlias.toAsset(model)
// NVIDIA Nemotron 3.5 ASR has no on-device runtime in this build, so answer
// honestly instead of silently falling back to whisper (that would return a
// different engine's transcript under the requested model name).
        if (!qwenRequested && modelAsset.lowercase().startsWith("nemotron")) {
            call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                "error" to "$requestedModel is not available on device",
                "reason" to "the FastConformer-RNNT runtime is not built into the app yet; " +
                    "use whisper-* on Android, or the PC server for Nemotron",
                "needed_mb" to -1, "free_mb" to -1))
            return
        }

// If the requested whisper size is not installed, use the smallest installed
// audio model (fast) — otherwise every default request would hit 503.
        val installedAudio = (downloader.allAssets() + downloader.orphanAssets())
            .filter { it.kind == "audio" && downloader.isReady(it.id) }
        val effectiveModel = when {
            qwenRequested -> model
            downloader.isReady(modelAsset) -> modelAsset
            installedAudio.isNotEmpty() -> installedAudio.first().id
            else -> modelAsset
        }
        if (effectiveModel != modelAsset) {
            android.util.Log.i("ApiServer", "audio: $requestedModel not installed, using $effectiveModel")
        }

switchTo("audio", effectiveModel) // 503 loading while switching image→audio
        requireModelReady(effectiveModel)

        val tempDir = downloader.modelsDir()
        val pcmFloats = AudioDecoder.decodeToPcmFloats(bytes, tempDir)
        val modelFile = downloader.getModelFile(effectiveModel)
            ?: throw ModelWillNotLoadError("$effectiveModel model file missing", -1, -1)

// Auto-split long recordings (e.g. 45 min): whisper.cpp on mobile
// handles short segments; 30 s chunks are safe for RAM and time.
        val chunkSize = 30 * 16000
        val chunks = if (autoSplit || pcmFloats.size > chunkSize) {
            (0 until pcmFloats.size step chunkSize).map { i ->
                pcmFloats.copyOfRange(i, (i + chunkSize).coerceAtMost(pcmFloats.size))
            }.filter { it.isNotEmpty() }
        } else {
            listOf(pcmFloats)
        }

        val effectiveFormat = when (val raw = outputFormat.ifBlank { responseFormat }) {
            "txt", "md", "srt", "vtt", "json", "both" -> raw
            "verbose_json" -> "json"
            else -> "json"
        }
        val wantSubs = effectiveFormat in setOf("srt", "vtt", "both") || responseFormat == "verbose_json"

        // Qwen3-ASR runs through the bundled llama.cpp-omni mtmd audio
        // projector instead of whisper.cpp.
        if (effectiveModel.lowercase().startsWith("qwen3-asr")) {
            val ctx = appContext
            if (ctx == null) {
                call.respond(HttpStatusCode.InternalServerError, jsonOf("error" to "no app context"))
                return
            }
            val seconds = pcmFloats.size / 16000.0
            if (seconds > 900.0) {
                call.respond(HttpStatusCode.BadRequest, jsonOf(
                    "error" to "qwen3-asr handles up to 15 minutes per request",
                    "duration" to seconds,
                    "detail" to "split the recording or use a whisper model for longer audio"))
                return
            }
            val dir = File(downloader.modelsDir(), effectiveModel)
            val wav = File(ctx.cacheDir, "qwen-asr-${System.nanoTime()}.wav")
            try {
                wav.writeBytes(PcmWav.wav16k(pcmFloats))
                val context = when {
                    seconds <= 300 -> 8192
                    seconds <= 600 -> 16384
                    else -> 32768
                }
                val result = withContext(Dispatchers.Default) {
                    MiniCpmEngine.generate(
                        ctx, dir,
                        prompt = "Transcribe the audio.",
                        maxTokens = 1024,
                        slots = 0,
                        context = context,
                        threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6),
                        temperature = 0f,
                        audio = wav,
                    )
                }
                if (!result.ok) {
                    call.respond(HttpStatusCode.ServiceUnavailable, jsonOf(
                        "error" to "qwen3-asr failed",
                        "detail" to result.error.takeLast(1500),
                        "model" to effectiveModel))
                    return
                }
                val text = result.text.trim()
                val cue = Triple(0.0, seconds, text)
                when (effectiveFormat) {
                    "both" -> {
                        val txtMeta = storeText(text, "", ".txt")
                        val srtMeta = storeText(buildSrt(listOf(cue)), "", ".srt")
                        call.respond(jsonOf(
                            "text" to text,
                            "outputs" to listOfNotNull(txtMeta, srtMeta),
                            "language" to language,
                            "model" to effectiveModel,
                            "requested_model" to requestedModel,
                            "engine" to "qwen3-asr",
                            "duration" to seconds,
                            "auto_split" to false,
                            "chunks" to 1,
                            "segments" to listOf(mapOf("start" to 0.0, "end" to seconds, "text" to text)),
                            "warnings" to emptyList<String>(),
                        ))
                    }
                    "txt", "md" -> call.respondText(
                        text, contentType = ContentType.parse("text/plain; charset=utf-8"))
                    "srt" -> call.respondText(
                        buildSrt(listOf(cue)), contentType = ContentType.parse("text/plain; charset=utf-8"))
                    "vtt" -> call.respondText(
                        buildVtt(listOf(cue)), contentType = ContentType.parse("text/plain; charset=utf-8"))
                    else -> call.respond(jsonOf(
                        "text" to text,
                        "outputs" to outputList(storeText(text, "")),
                        "language" to language,
                        "model" to effectiveModel,
                        "requested_model" to requestedModel,
                        "engine" to "qwen3-asr",
                        "duration" to seconds,
                        "auto_split" to false,
                        "chunks" to 1,
                        "segments" to emptyList<Map<String, Any>>(),
                        "deleted_source" to false,
                        "delete_requested" to deleteSource,
                        "warnings" to emptyList<String>(),
                    ))
                }
            } finally {
                wav.delete()
            }
            return
        }

        val texts = mutableListOf<String>()
        val cues = mutableListOf<Triple<Double, Double, String>>()
        var chunkOffset = 0.0
        for ((idx, chunk) in chunks.withIndex()) {
            android.util.Log.i("ApiServer", "transcribing chunk ${idx + 1}/${chunks.size} (${chunk.size / 16000}s)")
            if (wantSubs) {
                val raw = WhisperLib.transcribeSegments(
                    modelFile = modelFile,
                    samples = chunk,
                    language = language.ifEmpty { defaultLanguage() },
                    translate = translation,
                    offsetSeconds = chunkOffset,
                )
                if (raw.startsWith("[error]") || raw.startsWith("[stub]")) {
                    throw ModelWillNotLoadError(
                        "segment transcription failed: ${raw.take(200)}", -1, -1)
                }
                for (line in raw.lineSequence()) {
                    val parts = line.split('\t')
                    if (parts.size >= 3) {
                        val a = parts[0].toDoubleOrNull() ?: continue
                        val b = parts[1].toDoubleOrNull() ?: continue
                        val t = parts.drop(2).joinToString("\t").trim()
                        if (t.isNotEmpty()) cues.add(Triple(a, b, t))
                    }
                }
                texts.add(cues.filter { it.first >= chunkOffset }
                    .joinToString(" ") { it.third })
            } else {
                val t = WhisperLib.transcribe(
                    modelFile = modelFile,
                    samples = chunk,
                    language = language.ifEmpty { defaultLanguage() },
                    translate = translation,
                )
                if (t.startsWith("[error]") || t.startsWith("[stub]")) {
                    throw ModelWillNotLoadError(
                        "transcription failed: ${t.take(200)}", -1, -1)
                }
                texts.add(t)
            }
            chunkOffset += chunk.size / 16000.0
        }
        val text = texts.joinToString(" ").trim().replace(Regex(" +"), " ")

        if (effectiveFormat == "both") {
            val srt = buildSrt(cues)
            val txtMeta = storeText(text, "", ".txt")
            val srtMeta = storeText(srt, "", ".srt")
            call.respond(
                jsonOf(
                    "text" to text,
                    "outputs" to listOfNotNull(txtMeta, srtMeta),
                    "language" to language,
                    "model" to effectiveModel,
                    "requested_model" to requestedModel,
                    "duration" to (pcmFloats.size / 16000.0),
                    "auto_split" to (chunks.size > 1),
                    "chunks" to chunks.size,
                    "segments" to cues.map {
                        mapOf("start" to it.first, "end" to it.second, "text" to it.third)
                    },
                    "deleted_source" to false,
                    "delete_requested" to deleteSource,
                    "warnings" to emptyList<String>(),
                )
            )
            return
        }
        if (effectiveFormat in setOf("txt", "md", "srt", "vtt")) {
            val body = when (effectiveFormat) {
                "srt" -> buildSrt(cues)
                "vtt" -> buildVtt(cues)
                else -> text
            }
            val ext = ".$effectiveFormat"
            val meta = storeText(body, "", ext)
            meta?.get("path")?.let { call.response.headers.append("X-Output-Path", it.toString()) }
            call.response.headers.append("X-Deleted-Source", "false")
            call.response.headers.append("X-Delete-Requested", deleteSource.toString())
            call.respondText(
                body,
                contentType = ContentType.parse("text/plain; charset=utf-8"),
                status = HttpStatusCode.OK,
            )
            return
        }

        call.respond(
            jsonOf(
                "text" to text,
                "outputs" to outputList(storeText(text, "")),
                "language" to language,
                "model" to effectiveModel,
                "requested_model" to requestedModel,
                "duration" to (pcmFloats.size / 16000.0),
                "auto_split" to (chunks.size > 1),
                "chunks" to chunks.size,
                "segments" to if (responseFormat == "verbose_json") cues.map {
                    mapOf("start" to it.first, "end" to it.second, "text" to it.third)
                } else emptyList<Map<String, Any>>(),
                "deleted_source" to false,
                "delete_requested" to deleteSource,
                "warnings" to emptyList<String>(),
            )
        )
    }

/** Switch the resident model; release engines when leaving their kind. */
    private fun switchTo(kind: String, id: String): String {
        val prev = manager.status().loadedKind
        if (prev == "audio" && kind != "audio") EngineRelease.releaseWhisper()
        if (prev == "upscale" && kind != "upscale") {
            EngineRelease.releaseUpscalers()
        }
        if (prev == "vlm" && kind != "vlm") {
            EngineRelease.releaseVlm()
            }
        // Image stays resident for the common generate -> inpaint flow and is
        // freed as soon as another heavy engine needs the RAM. Audio was missing
        // here: LCM (~2-3 GB) plus whisper made the system kill the process with
        // LOW_MEMORY during a transcription run (pid 21358, 2026-10-27 10:33).
        if (prev == "image" && kind != "image") {
            EngineRelease.releaseLcm()
        }
        // The colorizer holds its own ORT session; free it as soon as another
        // kind needs the RAM (it is cheap to reload).
        if (prev == "colorize" && kind != "colorize") {
            EngineRelease.releaseColorize()
        }
        if (kind == "audio" && RealEsrganNcnnEngine.isReady()) {
            EngineRelease.releaseUpscalers()
        }
        return manager.ensure(kind, id)
    }

    /**
     * OCR needs ~3-4 GB of free RAM (measured CPU peaks: 3.3-4.3 GB on Pixel
     * 11 Pro / Galaxy S26), so nothing else may stay resident during a read.
     * Every heavy engine is released and the residency slot cleared; the OCR
     * engine itself is per-request and never stays in the slot.
     */
    private fun releaseResidentForOcr() {
        val prev = manager.status().loadedKind
        if (prev == "audio") EngineRelease.releaseWhisper()
        if (prev == "upscale") {
            EngineRelease.releaseUpscalers()
        }
        if (prev == "vlm" && SmolVlmEngine.isReady()) EngineRelease.releaseVlm()
        if (prev == "image") EngineRelease.releaseLcm()
        EngineRelease.releaseColorize()
        manager.unload("ocr")
        // The OCR runtime aborts natively when memory is tight (SIGABRT, not
        // catchable). Release every remaining native session and collect
        // before it starts, and let the caller's requireMemory() refuse
        // honestly if the device is still short.
        EngineRelease.releaseAll()
        Runtime.getRuntime().gc()
    }


    /**
     * LCM UNet works on size/8 latents and halves them three times, so the
     * pixel size must be a multiple of 64. 288 used to slip through and ORT
     * failed inside /up_blocks.1/Concat.
     */
    private fun lcmSize(requested: Int): Int {
        val clamped = requested.coerceIn(256, 512)
        val rounded = (clamped + 32) / 64 * 64
        return rounded.coerceIn(256, 512)
    }

    /** Free RAM in MB as Android reports it (available, not free). */
    private fun availableMb(): Long {
        return try {
            val am = appContext?.getSystemService(android.content.Context.ACTIVITY_SERVICE)
                    as? android.app.ActivityManager ?: return Long.MAX_VALUE
            val mi = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            mi.availMem / 1048576
        } catch (e: Exception) {
            Long.MAX_VALUE
        }
    }

    /**
     * Refuse to load a native engine when the system is already starved.
     * LMKD killed this process twice with reason=LOW_MEMORY while the suite had
     * two engines resident plus other user apps; an honest 503 keeps the server
     * (and the phone) alive.
     */
    private fun requireMemory(neededMb: Long, what: String) {
        val avail = availableMb()
        val decision = ResourceBudget.decide(neededMb = neededMb, freeMb = avail)
        if (!decision.ok) {
            throw ModelWillNotLoadError("$what: ${decision.reason}", -1, -1)
        }
    }

    /** Refuse heavy work when the device is thermally throttled. */
    private fun requireThermal(ctx: android.content.Context) {
        val status = HardwareProfile.thermalStatus(ctx)
        if (status >= 3) { // SEVERE or higher
            throw ModelWillNotLoadError(
                "thermal: device status $status (>=3). Let it cool or reduce load.", -1, -1)
        }
    }

    private fun tsSrt(t: Double): String {
        val ms = Math.round(t * 1000)
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1000
        val r = ms % 1000
        return String.format("%02d:%02d:%02d,%03d", h, m, s, r)
    }

    private fun tsVtt(t: Double): String = tsSrt(t).replace(',', '.')

    private fun buildSrt(cues: List<Triple<Double, Double, String>>): String {
        if (cues.isEmpty()) return ""
        val sb = StringBuilder()
        cues.forEachIndexed { i, c ->
            sb.append(i + 1).append('\n')
            sb.append(tsSrt(c.first)).append(" --> ").append(tsSrt(c.second)).append('\n')
            sb.append(c.third).append("\n\n")
        }
        return sb.toString()
    }

    private fun buildVtt(cues: List<Triple<Double, Double, String>>): String {
        if (cues.isEmpty()) return "WEBVTT\n"
        val sb = StringBuilder("WEBVTT\n\n")
        cues.forEach { c ->
            sb.append(tsVtt(c.first)).append(" --> ").append(tsVtt(c.second)).append('\n')
            sb.append(c.third).append("\n\n")
        }
        return sb.toString()
    }

    /**
     * First installed image model. The broken community INT8 DreamShaper entry
     * was removed from the catalog; lcm-sd15-onnx (full precision) is verified.
     */
    private fun defaultImageModel(): String {
        val installed = ModelCatalog.forKind("image")
            .filter { it.runsOnDevice && downloader.isReady(it.id) }
        return (installed.firstOrNull { it.id == "lcm-sd15-onnx" } ?: installed.firstOrNull())?.id
            ?: "lcm-sd15-onnx"
    }

    private fun requireModelReady(assetId: String) {
        if (!downloader.isReady(assetId)) {
            throw ModelWillNotLoadError("model $assetId not downloaded (see ModelDownloader)", -1, -1)
        }
    }


    // ---------- output store (shared with the UI) ----------
    private fun storeB64(
        kind: String,
        ext: String,
        b64: String,
        rid: String,
        meta: Map<String, Any?> = emptyMap(),
    ): Map<String, Any>? =
        runCatching {
            val ctx = appContext ?: return null
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            OutputStore.store(ctx, kind, ext, bytes, rid, meta)
        }.getOrNull()

    private fun storeText(
        text: String,
        rid: String,
        ext: String = ".txt",
        meta: Map<String, Any?> = emptyMap(),
    ): Map<String, Any>? =
        runCatching {
            val ctx = appContext ?: return null
            OutputStore.store(ctx, "text", ext, text.toByteArray(), rid, meta)
        }.getOrNull()

    private fun outputList(v: Map<String, Any>?): List<Map<String, Any>> =
        if (v == null) emptyList() else listOf(v)

    private fun decodeB64Image(b64: String): android.graphics.Bitmap? {
        return try {
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    private fun bitmapToB64(bmp: android.graphics.Bitmap): String {
        val baos = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
        return android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
    }

    /** Replicate the edge pixels outward so the inpaint model has real context. */
    private fun padEdge(src: android.graphics.Bitmap, l: Int, r: Int, t: Int, b: Int): android.graphics.Bitmap {
        val w = src.width
        val h = src.height
        val out = android.graphics.Bitmap.createBitmap(w + l + r, h + t + b, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        val full = android.graphics.Rect(0, 0, w, h)
        canvas.drawBitmap(src, full, android.graphics.Rect(l, t, l + w, t + h), paint)
        if (l > 0) {
            canvas.drawBitmap(src, android.graphics.Rect(0, 0, 1, h), android.graphics.Rect(0, t, l, t + h), paint)
            canvas.drawBitmap(src, android.graphics.Rect(0, 0, 1, 1), android.graphics.Rect(0, 0, l, t), paint)
            canvas.drawBitmap(src, android.graphics.Rect(0, h - 1, 1, h), android.graphics.Rect(0, t + h, l, t + h + b), paint)
        }
        if (r > 0) {
            canvas.drawBitmap(src, android.graphics.Rect(w - 1, 0, w, h), android.graphics.Rect(l + w, t, l + w + r, t + h), paint)
            canvas.drawBitmap(src, android.graphics.Rect(w - 1, 0, w, 1), android.graphics.Rect(l + w, 0, l + w + r, t), paint)
            canvas.drawBitmap(src, android.graphics.Rect(w - 1, h - 1, w, h), android.graphics.Rect(l + w, t + h, l + w + r, t + h + b), paint)
        }
        if (t > 0) {
            canvas.drawBitmap(src, android.graphics.Rect(0, 0, w, 1), android.graphics.Rect(l, 0, l + w, t), paint)
        }
        if (b > 0) {
            canvas.drawBitmap(src, android.graphics.Rect(0, h - 1, w, h), android.graphics.Rect(l, t + h, l + w, t + h + b), paint)
        }
        return out
    }

    /** White border (repaint area) on a black canvas. */
    private fun borderMask(w: Int, h: Int, l: Int, r: Int, t: Int, b: Int): android.graphics.Bitmap {
        val mask = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(mask)
        canvas.drawColor(android.graphics.Color.BLACK)
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.WHITE }
        if (l > 0) canvas.drawRect(0f, 0f, l.toFloat(), h.toFloat(), paint)
        if (r > 0) canvas.drawRect((w - r).toFloat(), 0f, w.toFloat(), h.toFloat(), paint)
        if (t > 0) canvas.drawRect(0f, 0f, w.toFloat(), t.toFloat(), paint)
        if (b > 0) canvas.drawRect(0f, (h - b).toFloat(), w.toFloat(), h.toFloat(), paint)
        return mask
    }

    private fun parseHexColor(hex: String): Int {
        return try {
            val h = hex.trim().removePrefix("#")
            when (h.length) {
                6 -> (0xFF000000.toInt()) or h.toLong(16).toInt()
                3 -> {
                    val r = h[0].toString() + h[0]
                    val g = h[1].toString() + h[1]
                    val b = h[2].toString() + h[2]
                    (0xFF000000.toInt()) or (r + g + b).toLong(16).toInt()
                }
                else -> 0xFF0066FF.toInt()
            }
        } catch (_: Exception) {
            0xFF0066FF.toInt()
        }
    }

    companion object {
        val ALLOWED_AUDIO_EXT = setOf(
            "wav", "mp3", "m4a", "ogg", "flac", "webm", "mp4", "mov", "avi", "mkv",
        )

        fun parseSize(size: String): Pair<Int, Int>? {
            val m = Regex("""^(\d+)x(\d+)$""").matchEntire(size.trim()) ?: return null
            val w = m.groupValues[1].toInt()
            val h = m.groupValues[2].toInt()
            if (w < 64 || h < 64) return null
            return w to h
        }
    }
}
