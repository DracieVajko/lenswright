package eu.dracievajko.lenswright

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.Random
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * LCM-Dreamshaper v7 ONNX pipeline on Android (onnxruntime-android).
 *
 * Cross-platform: works on MediaTek, Snapdragon, Exynos, and other ARM chipsets.
 * Execution provider selection:
 *  - NNAPI first (works on all Android 8.1+ devices, uses GPU/NPU/CPU as available)
 *  - QNN only on Snapdragon (Qualcomm Hexagon NPU) - optional, configurable
 *  - XNNPACK CPU fallback (works everywhere)
 *
 * Port of `unified/lcm_onnx_numpy.py`. Runs fully on-device.
 *
 * Supports:
 *  - txt2img with optional classifier-free guidance (negative prompt),
 *  - img2img (VAE encoder + strength),
 *  - inpaint (mask blend),
 *  - non-AI color replacement.
 */
object LcmOnnxEngine {
    private const val TAG = "LcmOnnxEngine"

    private const val VAE_SCALE = 0.18215f
    private const val DEFAULT_SIZE = 512
    private const val DEFAULT_STEPS = 4
    private const val ORIGINAL_STEPS = 50
    private const val NUM_TRAIN_TIMESTEPS = 1000
    private const val SIGMA_DATA = 0.5f
    private const val TIMESTEP_SCALING = 10.0f
    private const val BOS = 49406
    private const val EOS = 49407
    private const val MAX_LEN = 77

    private var env: OrtEnvironment? = null
    private var unet: OrtSession? = null
    private var textEncoder: OrtSession? = null
    private var vae: OrtSession? = null
    private var vaeEncoder: OrtSession? = null
    private var vocab: Map<String, Int> = emptyMap()
    private var merges: List<Pair<String, String>> = emptyList()
    private var mergeRank: Map<Pair<String, String>, Int> = emptyMap()
    private var alphasCumprod: FloatArray = FloatArray(0)
    private var finalAlphaCumprod: Float = 1.0f
    private var modelDir: File? = null
    private var isReady = false
    /** VAE decoder output layout: true = NCHW (planar), false = NHWC (interleaved). */
    private var vaeOutputNchw = true
    @Volatile var lastError: String = ""

    /** Chipset family detected at runtime. */
    enum class Chipset { SNAPDRAGON, MEDIATEK, EXYNOS, UNKNOWN }

    private var detectedChipset: Chipset = Chipset.UNKNOWN

    fun init(ctx: Context, dir: File): Boolean {
        lastError = ""
        return try {
            env = OrtEnvironment.getEnvironment()
            modelDir = dir
            if (!dir.exists()) {
                lastError = "model directory missing: ${dir.absolutePath}"
                Log.w(TAG, "model dir missing: ${dir.absolutePath}")
                return false
            }
            detectedChipset = detectChipset()
            Log.i(TAG, "detected chipset: $detectedChipset (ABI=${Build.SUPPORTED_ABIS.joinToString(",")})")

            val threads = HardwareProfile.optimalThreads(ctx)
            fun baseOptions(): OrtSession.SessionOptions =
                OrtSession.SessionOptions().apply {
                    try { setIntraOpNumThreads(threads) } catch (_: Exception) { /* cleanup */ }
                    // One heavy run at a time: inter-op parallelism only adds
                    // scheduling overhead and memory.
                    try { setInterOpNumThreads(PerformancePolicy.interOpThreads()) } catch (_: Exception) { /* cleanup */ }
                    try {
                        setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                    } catch (_: Exception) { /* cleanup */ }
                    try { setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT) } catch (_: Exception) { /* cleanup */ }
                }

            fun acceleratedOptions(): OrtSession.SessionOptions {
                val opts = baseOptions()
                val accel = AppConfig.acceleration.lowercase()
                var providerOk = false
                if (accel == "cpu") {
                    Log.i(TAG, "acceleration=cpu, using default CPU EP")
                    return opts
                }

                // --- NNAPI first: works on ALL devices (MediaTek, Snapdragon, Exynos, etc.) ---
                if (accel == "gpu" || accel == "auto") {
                    try {
                        opts.addNnapi()
                        providerOk = true
                        Log.i(TAG, "NNAPI EP enabled (cross-platform)")
                    } catch (e: Exception) {
                        Log.w(TAG, "NNAPI unavailable: ${e.message}")
                    }
                }

                // --- QNN only on Snapdragon ---
                if (!providerOk && accel == "gpu" && detectedChipset == Chipset.SNAPDRAGON) {
                    try {
                        val qnnOpts = java.util.HashMap<String, String>()
                        qnnOpts["qnn.backend_type"] = "htp"
                        val ctxFile = File(File(dir, "qnn_contexts"), "unet_qnn_context.bin")
                        if (ctxFile.isFile()) {
                            qnnOpts["qnn.context_path"] = ctxFile.absolutePath
                            Log.i(TAG, "QNN context binary found: ${ctxFile.absolutePath}")
                        } else {
                            Log.w(TAG, "QNN context binary missing, will use NNAPI/CPU")
                        }
                        opts.addQnn(qnnOpts)
                        providerOk = true
                        Log.i(TAG, "QNN EP (Hexagon NPU) enabled on Snapdragon")
                    } catch (e: Exception) {
                        Log.w(TAG, "QNN EP unavailable: ${e.message}")
                    }
                }

                if (!providerOk) {
                    try {
                        opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                        Log.i(TAG, "XNNPACK provider enabled (CPU fallback)")
                    } catch (e: Exception) {
                        Log.w(TAG, "XNNPACK unavailable: ${e.message}")
                    }
                }
                Log.i(TAG, "acceleration=$accel chipset=$detectedChipset providerOk=$providerOk")
                return opts
            }

            fun cpuOptions(): OrtSession.SessionOptions {
                val opts = baseOptions()
                try { opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) } catch (_: Exception) { /* plain CPU */ }
                return opts
            }

            // Prefer the QDQ-converted graph: ORT Android does not implement
            // ConvInteger, which the raw INT8 export contains.
            val qdq = dir.resolve("unet/model_qdq_inline.onnx")
            val unetPath = if (qdq.isFile) qdq else dir.resolve("unet/model.onnx")
            fun openSessions(opts: OrtSession.SessionOptions) {
                unet = env!!.createSession(unetPath.absolutePath, opts)
                try {
                    textEncoder = env!!.createSession(
                        dir.resolve("text_encoder/model.onnx").absolutePath, opts)
                    vae = env!!.createSession(
                        dir.resolve("vae_decoder/model.onnx").absolutePath, opts)
                } catch (e: Exception) {
                    closeSessionsQuietly()
                    throw e
                }
            }

            // A provider can be advertised but reject the graph (NNAPI does
            // this for QDQ models). Fall back to CPU/XNNPACK instead of failing
            // the whole engine.
            var opts = acceleratedOptions()
            try {
                openSessions(opts)
            } catch (e: Exception) {
                Log.w(TAG, "accelerated providers failed (${e.message}); retrying CPU/XNNPACK")
                closeSessionsQuietly()
                opts = cpuOptions()
                openSessions(opts)
            }

            // Detect VAE output layout by running a dummy inference
            vaeOutputNchw = detectVaeLayout(vae!!, env!!, size = DEFAULT_SIZE)
            Log.i(TAG, "VAE output layout: ${if (vaeOutputNchw) "NCHW (planar)" else "NHWC (interleaved)"}")

            val enc = dir.resolve("vae_encoder/model.onnx")
            vaeEncoder = if (enc.isFile) env!!.createSession(enc.absolutePath, opts) else null

            loadTokenizer(dir.resolve("tokenizer"))
            buildSchedulerTables()

            isReady = true
            Log.i(TAG, "LCM ONNX ready (threads=${HardwareProfile.optimalThreads(ctx)}, chipset=$detectedChipset, vaeEncoder=${vaeEncoder != null}, vaeLayout=${if (vaeOutputNchw) "NCHW" else "NHWC"})")
            true
        } catch (e: Exception) {
            lastError = "init: " + (e.message ?: e.javaClass.simpleName)
            Log.e(TAG, "init failed: ${e.message}", e)
            isReady = false
            false
        }
    }

    /** Detect chipset family from Android Build fields (pure classification). */
    private fun detectChipset(): Chipset {
        val socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MANUFACTURER.orEmpty()
        } else ""
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.orEmpty()
        } else ""
        return when (SocProfile.classify(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            hardware = Build.HARDWARE.orEmpty(),
            board = Build.BOARD.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            socManufacturer = socManufacturer,
            socModel = socModel,
        )) {
            SocFamily.QUALCOMM -> Chipset.SNAPDRAGON
            SocFamily.MEDIATEK -> Chipset.MEDIATEK
            SocFamily.EXYNOS -> Chipset.EXYNOS
            // Tensor reaches accelerators through NNAPI like other non-Qualcomm SoCs.
            SocFamily.TENSOR, SocFamily.UNKNOWN -> Chipset.UNKNOWN
        }
    }

    /**
     * Detect VAE decoder output layout by running a dummy inference.
     * ONNX models may output NCHW [1,3,H,W] (planar) or NHWC [1,H,W,3] (interleaved).
     */
    private fun detectVaeLayout(vae: OrtSession, env: OrtEnvironment, size: Int): Boolean {
        val h = size / 8
        val w = size / 8
        val dummy = FloatArray(4 * h * w) { 0f }
        val shape = longArrayOf(1, 4, h.toLong(), w.toLong())
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(dummy), shape)
        val names = vae.inputNames.toList()
        val name = names.firstOrNull { it.contains("latent") } ?: names[0]
        try {
            val out = vae.run(mapOf(name to tensor))
            val result = out[0] as OnnxTensor
            val dims = result.getInfo().shape
            result.close()
            tensor.close()
            out.close()

            // dims = [1, 3, H, W] -> NCHW (planar)
            // dims = [1, H, W, 3] -> NHWC (interleaved)
            if (dims.size == 4) {
                if (dims[1] == 3L && dims[3] != 3L) {
                    return true // NCHW: channel dim is index 1
                } else if (dims[3] == 3L && dims[1] != 3L) {
                    return false // NHWC: channel dim is last
                }
            }
            // Default to NCHW if unsure
            Log.w(TAG, "VAE output shape ambiguous: ${dims.joinToString(",")}, defaulting to NCHW")
            return true
        } catch (e: Exception) {
            Log.w(TAG, "VAE layout detection failed: ${e.message}, defaulting to NCHW")
            return true
        }
    }

    fun isReady(): Boolean = isReady && unet != null && textEncoder != null && vae != null

    fun release() {
        closeSessionsQuietly()
        env = null
        isReady = false
    }

    /** Close ONNX sessions but keep the environment for a provider retry. */
    private fun closeSessionsQuietly() {
        try { unet?.close() } catch (_: Exception) { /* cleanup */ }
        try { textEncoder?.close() } catch (_: Exception) { /* cleanup */ }
        try { vae?.close() } catch (_: Exception) { /* cleanup */ }
        try { vaeEncoder?.close() } catch (_: Exception) { /* cleanup */ }
        unet = null; textEncoder = null; vae = null; vaeEncoder = null
    }

    // ---------- public API ----------

    /**
     * Validate the shared ONNX sessions and set a specific lastError when a
     * guard fails, so the HTTP 503 body never carries an empty or stale reason.
     */
    private fun ensureReady(): Boolean {
        if (!isReady()) {
            lastError = "engine not ready"
            return false
        }
        if (env == null || textEncoder == null || vae == null || unet == null) {
            lastError = "engine sessions are not initialized"
            return false
        }
        return true
    }

    fun generate(
        prompt: String,
        negativePrompt: String = "",
        guidance: Float = 1.0f,
        steps: Int = DEFAULT_STEPS,
        size: Int = DEFAULT_SIZE,
        seed: Long = 0L,
    ): Bitmap? {
        lastError = ""
        if (!ensureReady()) return null
        val env = this.env!!
        val te = this.textEncoder!!
        val vae = this.vae!!
        return try {
            val t0 = System.currentTimeMillis()
            val pos = encodePrompt(prompt, te, env)
            val neg = if (negativePrompt.isNotBlank() && guidance > 1.0f)
                encodePrompt(negativePrompt, te, env) else null
            val h = size / 8
            val w = size / 8
            val rng = Random(seed)
            var latents = FloatArray(4 * h * w) { rng.nextGaussian().toFloat() }
            latents = denoise(latents, pos, neg, guidance, steps, size, 0)
            val bmp = decodeLatents(latents, vae, env, size)
            Log.i(TAG, "generate total ${System.currentTimeMillis() - t0}ms (g=$guidance, chipset=$detectedChipset)")
            bmp
        } catch (e: Exception) {
            lastError = "generate: " + (e.message ?: e.javaClass.simpleName)
            Log.e(TAG, "generate failed: ${e.message}", e)
            null
        }
    }

    fun img2img(
        source: Bitmap,
        prompt: String,
        negativePrompt: String = "",
        guidance: Float = 1.0f,
        strength: Float = 0.75f,
        steps: Int = DEFAULT_STEPS,
        size: Int = DEFAULT_SIZE,
        seed: Long = 0L,
    ): Bitmap? {
        if (!isReady()) return null
        val env = this.env ?: return null
        val te = this.textEncoder ?: return null
        val vae = this.vae ?: return null
        val enc = this.vaeEncoder ?: run {
            lastError = "vae_encoder/model.onnx is missing"
            return null
        }
        return try {
            val t0 = System.currentTimeMillis()
            val pos = encodePrompt(prompt, te, env)
            val neg = if (negativePrompt.isNotBlank() && guidance > 1.0f)
                encodePrompt(negativePrompt, te, env) else null
            var latents = encodeLatents(source, enc, env, size)
            val ts = computeTimesteps(steps)
            val start = ((1.0f - strength.coerceIn(0.05f, 1.0f)) * steps).toInt().coerceIn(0, steps - 1)
            val a0 = alphasCumprod[ts[start]]
            val rng = Random(seed)
            val noise = FloatArray(latents.size) { rng.nextGaussian().toFloat() }
            for (i in latents.indices) {
                latents[i] = sqrt(a0) * latents[i] + sqrt(1f - a0) * noise[i]
            }
            latents = denoise(latents, pos, neg, guidance, steps, size, start)
            val bmp = decodeLatents(latents, vae, env, size)
            Log.i(TAG, "img2img total ${System.currentTimeMillis() - t0}ms (strength=$strength)")
            bmp
        } catch (e: Exception) {
            lastError = "img2img: " + (e.message ?: e.javaClass.simpleName)
            Log.e(TAG, "img2img failed: ${e.message}", e)
            null
        }
    }

    data class InpaintRequest(
        val source: Bitmap,
        val mask: Bitmap,
        val prompt: String,
        val negativePrompt: String = "",
        val guidance: Float = 1.0f,
        val strength: Float = 0.8f,
        val steps: Int = DEFAULT_STEPS,
        val size: Int = DEFAULT_SIZE,
        val seed: Long = 0L,
        val mode: String = "add",
        val color: Int = 0xFF0066FF.toInt(),
    )

    fun inpaint(req: InpaintRequest): Bitmap? = inpaint(
        req.source, req.mask, req.prompt, req.negativePrompt, req.guidance,
        req.strength, req.steps, req.size, req.seed, req.mode, req.color)

    fun inpaint(
        source: Bitmap,
        mask: Bitmap,
        prompt: String,
        negativePrompt: String = "",
        guidance: Float = 1.0f,
        strength: Float = 0.8f,
        steps: Int = DEFAULT_STEPS,
        size: Int = DEFAULT_SIZE,
        seed: Long = 0L,
        mode: String = "add",
        color: Int = 0xFF0066FF.toInt(),
    ): Bitmap? {
        if (!isReady()) return null
        if (mode == "color") return colorize(source, mask, color)

        val env = this.env ?: return null
        val te = this.textEncoder ?: return null
        val vae = this.vae ?: return null
        val enc = this.vaeEncoder ?: run {
            lastError = "vae_encoder/model.onnx is missing"
            return null
        }
        return try {
            val t0 = System.currentTimeMillis()
            val pos = encodePrompt(prompt, te, env)
            val neg = if (negativePrompt.isNotBlank() && guidance > 1.0f)
                encodePrompt(negativePrompt, te, env) else null
            var latents = encodeLatents(source, enc, env, size)
            val maskLat = maskToLatent(mask, size)
            val ts = computeTimesteps(steps)
            val start = ((1.0f - strength.coerceIn(0.05f, 1.0f)) * steps).toInt().coerceIn(0, steps - 1)
            val a0 = alphasCumprod[ts[start]]
            val rng = Random(seed)
            val noise = FloatArray(latents.size) { rng.nextGaussian().toFloat() }
            for (i in latents.indices) {
                latents[i] = sqrt(a0) * latents[i] + sqrt(1f - a0) * noise[i]
            }
            val original = latents.copyOf()
            latents = denoise(latents, pos, neg, guidance, steps, size, start, maskLat, original)
            val out = decodeLatents(latents, vae, env, size)
                ?: return null
            val scaled = Bitmap.createScaledBitmap(out, source.width, source.height, true)
            val maskScaled = Bitmap.createScaledBitmap(mask, source.width, source.height, true)
            val composited = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
            val srcPx = IntArray(source.width * source.height)
            val outPx = IntArray(source.width * source.height)
            val maskPx = IntArray(source.width * source.height)
            source.getPixels(srcPx, 0, source.width, 0, 0, source.width, source.height)
            scaled.getPixels(outPx, 0, source.width, 0, 0, source.width, source.height)
            maskScaled.getPixels(maskPx, 0, source.width, 0, 0, source.width, source.height)
            val res = IntArray(srcPx.size) { i ->
                val c = maskPx[i]
                val a = (Color.alpha(c) / 255f) *
                    ((Color.red(c) * 0.299f + Color.green(c) * 0.587f + Color.blue(c) * 0.114f) / 255f)
                blend(srcPx[i], outPx[i], a.coerceIn(0f, 1f))
            }
            composited.setPixels(res, 0, source.width, 0, 0, source.width, source.height)
            Log.i(TAG, "inpaint total ${System.currentTimeMillis() - t0}ms")
            composited
        } catch (e: Exception) {
            lastError = "inpaint: " + (e.message ?: e.javaClass.simpleName)
            Log.e(TAG, "inpaint failed: ${e.message}", e)
            null
        }
    }

    fun colorDepth(): Int = if (vaeEncoder != null) 1 else 0

    // ---------- denoise / CFG ----------

    private fun denoise(
        initial: FloatArray,
        posEmb: FloatArray,
        negEmb: FloatArray?,
        guidance: Float,
        steps: Int,
        size: Int,
        startStep: Int,
        mask: FloatArray? = null,
        original: FloatArray? = null,
    ): FloatArray {
        val unet = this.unet ?: return initial
        val env = this.env ?: return initial
        val ts = computeTimesteps(steps)
        val latents = initial.copyOf()
        for (i in startStep until steps) {
            val t = ts[i]
            val pos = runUnet(latents, t, posEmb, guidance, unet, env, size)
            val noise = if (guidance > 1.0f && negEmb != null) {
                val neg = runUnet(latents, t, negEmb, guidance, unet, env, size)
                FloatArray(latents.size) { j -> neg[j] + guidance * (pos[j] - neg[j]) }
            } else pos
            stepScheduler(latents, noise, t, i, ts, steps)
            if (mask != null && original != null) {
                for (j in latents.indices) {
                    latents[j] = mask[j] * latents[j] + (1f - mask[j]) * original[j]
                }
            }
        }
        return latents
    }

    // ---------- tokenizer ----------

    private fun loadTokenizer(tokDir: File) {
        val vocabFile = tokDir.resolve("vocab.json")
        val mergesFile = tokDir.resolve("merges.txt")
        vocab = if (vocabFile.exists()) {
            val json = JSONObject(vocabFile.readText())
            val m = mutableMapOf<String, Int>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                m[k] = json.getInt(k)
            }
            m
        } else emptyMap()

        merges = if (mergesFile.exists()) {
            mergesFile.readLines()
                .drop(1)
                .mapNotNull { line ->
                    val parts = line.trim().split(" ")
                    if (parts.size == 2) parts[0] to parts[1] else null
                }
        } else emptyList()
        mergeRank = merges.mapIndexed { idx, p -> p to idx }.toMap()
    }

    private fun encodePrompt(prompt: String, te: OrtSession, env: OrtEnvironment): FloatArray {
        val ids = tokenize(prompt)
        val inputIds = IntArray(MAX_LEN) { i -> if (i < ids.size) ids[i] else EOS }
        if (inputIds.isNotEmpty()) inputIds[0] = BOS

        val shape = longArrayOf(1, MAX_LEN.toLong())
        val tensor = OnnxTensor.createTensor(env, IntBuffer.wrap(inputIds), shape)
        val names = te.inputNames.toList()
        val feed = mutableMapOf<String, OnnxTensor>()
        feed[names.first { it.contains("input") || it == "input_ids" }] = tensor
        val maskName = names.firstOrNull { it.contains("attention") }
        if (maskName != null) {
            val mask = IntArray(MAX_LEN) { i -> if (i < ids.size) 1 else 0 }
            feed[maskName] = OnnxTensor.createTensor(env, IntBuffer.wrap(mask), shape)
        }
        val out = te.run(feed)
        val result = out[0] as OnnxTensor
        val buf = result.floatBuffer
        val arr = FloatArray(buf.remaining())
        buf.get(arr)
        result.close()
        tensor.close()
        feed.values.forEach { try { it.close() } catch (_: Exception) { /* cleanup */ } }
        out.close()
        return arr
    }

    private fun tokenize(text: String): List<Int> {
        if (vocab.isEmpty()) return listOf(BOS, EOS)
        val cleaned = text.lowercase().trim()
        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        val tokens = mutableListOf<String>()
        tokens.add("<|startoftext|>")
        for (word in words) tokens.addAll(bpeEncode(word))
        tokens.add("<|endoftext|>")
        val ids = tokens.map { vocab[it] ?: vocab["<|endoftext|>"] ?: EOS }
        val out = ids.take(MAX_LEN).toMutableList()
        while (out.size < MAX_LEN) out.add(EOS)
        return out
    }

    private fun bpeEncode(word: String): List<String> {
        var symbols = word.map { it.toString() }.toMutableList()
        if (symbols.isEmpty()) return emptyList()
        symbols[symbols.lastIndex] = symbols.last() + "</w>"
        var changed = true
        while (changed && symbols.size > 1) {
            changed = false
            var bestRank = Int.MAX_VALUE
            var bestIdx = -1
            for (i in 0 until symbols.size - 1) {
                val pair = symbols[i] to symbols[i + 1]
                val r = mergeRank[pair]
                if (r != null && r < bestRank) {
                    bestRank = r
                    bestIdx = i
                }
            }
            if (bestIdx >= 0) {
                val merged = symbols[bestIdx] + symbols[bestIdx + 1]
                symbols[bestIdx] = merged
                symbols.removeAt(bestIdx + 1)
                changed = true
            }
        }
        return symbols
    }

    // ---------- scheduler ----------

    private fun buildSchedulerTables() {
        val betas = FloatArray(NUM_TRAIN_TIMESTEPS)
        val start = sqrt(0.00085f)
        val end = sqrt(0.012f)
        for (i in 0 until NUM_TRAIN_TIMESTEPS) {
            val v = start + (end - start) * i / (NUM_TRAIN_TIMESTEPS - 1)
            betas[i] = v * v
        }
        val alphas = FloatArray(NUM_TRAIN_TIMESTEPS) { 1f - betas[it] }
        alphasCumprod = FloatArray(NUM_TRAIN_TIMESTEPS)
        var acc = 1f
        for (i in 0 until NUM_TRAIN_TIMESTEPS) {
            acc *= alphas[i]
            alphasCumprod[i] = acc
        }
        finalAlphaCumprod = alphasCumprod[0]
    }

    private fun computeTimesteps(steps: Int): IntArray {
        val k = NUM_TRAIN_TIMESTEPS / ORIGINAL_STEPS
        val origin = IntArray(ORIGINAL_STEPS) { i -> (i + 1) * k - 1 }
        val reversed = origin.reversed().toIntArray()
        val numInf = steps.coerceIn(1, ORIGINAL_STEPS)
        val indices = FloatArray(numInf) { i -> i * ORIGINAL_STEPS.toFloat() / numInf }
        val infIndices = indices.map { kotlin.math.floor(it).toInt() }
        return infIndices.map { reversed[it.coerceIn(0, reversed.lastIndex)] }.toIntArray()
    }

    // ---------- UNet ----------

    private fun runUnet(
        sample: FloatArray, t: Int, embeds: FloatArray, guidance: Float,
        unet: OrtSession, env: OrtEnvironment, size: Int,
    ): FloatArray {
        val h = size / 8
        val w = size / 8
        val sampleShape = longArrayOf(1, 4, h.toLong(), w.toLong())
        val sampleBuf = java.nio.ByteBuffer.allocateDirect(4 * h * w * 4)
            .order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer()
        sampleBuf.put(sample)
        sampleBuf.rewind()
        val sampleTensor = OnnxTensor.createTensor(env, sampleBuf, sampleShape)

        val tShape = longArrayOf(1)
        val tLong = if (t < 0) 0L else t.toLong()
        val tTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(tLong)), tShape)

        val embedShape = longArrayOf(1, MAX_LEN.toLong(), 768)
        val embedTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(embeds), embedShape)

        val names = unet.inputNames.toList()
        val feed = mutableMapOf<String, OnnxTensor>()
        val sName = names.firstOrNull { it.contains("sample") } ?: names[0]
        feed[sName] = sampleTensor
        val tName = names.firstOrNull { it.contains("timestep") } ?: names[1]
        feed[tName] = tTensor
        val eName = names.firstOrNull { it.contains("encoder") || it.contains("hidden") } ?: names[2]
        feed[eName] = embedTensor
        val tcName = names.firstOrNull { it.contains("timestep_cond") || it.contains("cond") }
        if (tcName != null) {
            val tc = guidanceEmbedding((guidance - 1.0f).coerceAtLeast(0f), 256)
            val tcShape = longArrayOf(1, 256)
            feed[tcName] = OnnxTensor.createTensor(env, FloatBuffer.wrap(tc), tcShape)
        }

        val out = unet.run(feed)
        val result = out[0] as OnnxTensor
        val buf = result.floatBuffer
        val arr = FloatArray(buf.remaining())
        buf.get(arr)
        result.close()
        sampleTensor.close(); tTensor.close(); embedTensor.close()
        feed.values.forEach { try { it.close() } catch (_: Exception) { /* cleanup */ } }
        out.close()
        return arr
    }

    private fun guidanceEmbedding(w: Float, dim: Int): FloatArray {
        val wv = w * 1000.0f
        val half = dim / 2
        val emb = FloatArray(half)
        val log10000 = kotlin.math.ln(10000.0f)
        for (i in 0 until half) {
            emb[i] = exp(i.toFloat() * (-log10000 / (half - 1)))
        }
        val sinCos = FloatArray(dim)
        for (i in 0 until half) {
            val v = wv * emb[i]
            sinCos[i] = kotlin.math.sin(v)
            sinCos[half + i] = kotlin.math.cos(v)
        }
        return sinCos
    }

    // ---------- scheduler step ----------

    private fun stepScheduler(
        latents: FloatArray, noise: FloatArray, t: Int, stepIdx: Int,
        timesteps: IntArray, totalSteps: Int,
    ) {
        val alphaProdT = alphasCumprod[t.coerceIn(0, alphasCumprod.lastIndex)]
        val prevT = if (stepIdx + 1 < timesteps.size) timesteps[stepIdx + 1] else t
        val alphaProdTPrev = if (prevT >= 0 && prevT < alphasCumprod.size) alphasCumprod[prevT] else finalAlphaCumprod
        val betaProdT = 1f - alphaProdT
        val betaProdTPrev = 1f - alphaProdTPrev

        val scaledT = t * TIMESTEP_SCALING
        val cSkip = SIGMA_DATA * SIGMA_DATA / (scaledT * scaledT + SIGMA_DATA * SIGMA_DATA)
        val cOut = scaledT / sqrt(scaledT * scaledT + SIGMA_DATA * SIGMA_DATA)

        val size = latents.size
        val isLast = stepIdx == totalSteps - 1
        val rng = Random(t.toLong() * 7919L + stepIdx)
        for (i in 0 until size) {
            val predX0 = (latents[i] - sqrt(betaProdT) * noise[i]) / sqrt(alphaProdT)
            val denoised = cOut * predX0 + cSkip * latents[i]
            latents[i] = if (isLast) denoised
            else sqrt(alphaProdTPrev) * denoised + sqrt(betaProdTPrev) * rng.nextGaussian().toFloat()
        }
    }

    // ---------- image helpers ----------

    private fun encodeLatents(bmp: Bitmap, enc: OrtSession, env: OrtEnvironment, size: Int): FloatArray {
        val scaled = Bitmap.createScaledBitmap(bmp, size, size, true)
        val px = IntArray(size * size)
        scaled.getPixels(px, 0, size, 0, 0, size, size)
        val byteBuf = java.nio.ByteBuffer.allocateDirect(3 * size * size * 4)
            .order(java.nio.ByteOrder.nativeOrder())
        val floatBuf = byteBuf.asFloatBuffer()
        for (i in px.indices) {
            val c = px[i]
            floatBuf.put(Color.red(c) / 127.5f - 1f)
            floatBuf.put(Color.green(c) / 127.5f - 1f)
            floatBuf.put(Color.blue(c) / 127.5f - 1f)
        }
        floatBuf.rewind()
        val shape = longArrayOf(1, 3, size.toLong(), size.toLong())
        val tensor = OnnxTensor.createTensor(env, floatBuf, shape)
        val names = enc.inputNames.toList()
        val feed = mapOf((names.firstOrNull { it.contains("sample") } ?: names[0]) to tensor)
        val out = enc.run(feed)
        val result = out[0] as OnnxTensor
        val buf = result.floatBuffer
        val arr = FloatArray(buf.remaining())
        buf.get(arr)
        for (i in arr.indices) arr[i] *= VAE_SCALE
        result.close(); tensor.close(); out.close()
        byteBuf.clear()
        return arr
    }

    private fun maskToLatent(mask: Bitmap, size: Int): FloatArray {
        val h = size / 8
        val w = size / 8
        val scaled = Bitmap.createScaledBitmap(mask, w, h, true)
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        val m = FloatArray(w * h) { i ->
            val c = px[i]
            val a = Color.alpha(c) / 255f
            val lum = (Color.red(c) * 0.299f + Color.green(c) * 0.587f + Color.blue(c) * 0.114f) / 255f
            (a * lum).coerceIn(0f, 1f)
        }
        val out = FloatArray(m.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f; var n = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val yy = y + dy; val xx = x + dx
                    if (yy in 0 until h && xx in 0 until w) { sum += m[yy * w + xx]; n++ }
                }
                out[y * w + x] = sum / n
            }
        }
        return FloatArray(out.size * 4) { i -> out[i % out.size] }
    }

    private fun decodeLatents(latents: FloatArray, vae: OrtSession, env: OrtEnvironment, size: Int): Bitmap? {
        val h = size / 8
        val w = size / 8
        val input = FloatArray(latents.size) { latents[it] / VAE_SCALE }
        val shape = longArrayOf(1, 4, h.toLong(), w.toLong())
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape)
        val names = vae.inputNames.toList()
        val name = names.firstOrNull { it.contains("latent") } ?: names[0]
        val out = vae.run(mapOf(name to tensor))
        val result = out[0] as OnnxTensor
        val buf = result.floatBuffer
        val arr = FloatArray(buf.remaining())
        buf.get(arr)
        result.close(); tensor.close(); out.close()

        val outH = size
        val outW = size
        val pixels = IntArray(outH * outW)

        if (vaeOutputNchw) {
            // NCHW: arr[channel * H * W + y * W + x]
            for (y in 0 until outH) {
                for (x in 0 until outW) {
                    val idx = y * outW + x
                    val r = ((arr[idx] / 2f + 0.5f).coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
                    val g = ((arr[outH * outW + idx] / 2f + 0.5f).coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
                    val b = ((arr[2 * outH * outW + idx] / 2f + 0.5f).coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
                    pixels[y * outW + x] = Color.rgb(r, g, b)
                }
            }
        } else {
            // NHWC: arr[(y * W + x) * 3 + channel]
            for (y in 0 until outH) {
                for (x in 0 until outW) {
                    val base = (y * outW + x) * 3
                    val r = ((arr[base] / 2f + 0.5f).coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
                    val g = ((arr[base + 1] / 2f + 0.5f).coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
                    val b = ((arr[base + 2] / 2f + 0.5f).coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
                    pixels[y * outW + x] = Color.rgb(r, g, b)
                }
            }
        }

        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private fun colorize(source: Bitmap, mask: Bitmap, color: Int): Bitmap? {
        val w = source.width
        val h = source.height
        val src = IntArray(w * h)
        val m = IntArray(w * h)
        source.getPixels(src, 0, w, 0, 0, w, h)
        Bitmap.createScaledBitmap(mask, w, h, true).getPixels(m, 0, w, 0, 0, w, h)
        val targetHsv = FloatArray(3)
        Color.colorToHSV(color, targetHsv)
        val hsv = FloatArray(3)
        val out = IntArray(src.size)
        for (i in src.indices) {
            val c = src[i]
            Color.colorToHSV(c, hsv)
            hsv[0] = targetHsv[0]
            hsv[1] = targetHsv[1].coerceIn(0.35f, 1f)
            val recolored = Color.HSVToColor(Color.alpha(c), hsv)
            val a = (Color.alpha(m[i]) / 255f) *
                ((Color.red(m[i]) * 0.299f + Color.green(m[i]) * 0.587f + Color.blue(m[i]) * 0.114f) / 255f)
            out[i] = blend(c, recolored, a.coerceIn(0f, 1f))
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun blend(base: Int, over: Int, alpha: Float): Int {
        val a = alpha.coerceIn(0f, 1f)
        val r = (Color.red(base) * (1 - a) + Color.red(over) * a).toInt().coerceIn(0, 255)
        val g = (Color.green(base) * (1 - a) + Color.green(over) * a).toInt().coerceIn(0, 255)
        val b = (Color.blue(base) * (1 - a) + Color.blue(over) * a).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}


/**
 * Hardware capability detection for adaptive configuration.
 */
object HardwareProfile {
    fun optimalThreads(ctx: Context): Int =
        PerformancePolicy.threads(Runtime.getRuntime().availableProcessors())

    fun maxImageSize(ctx: Context): Int {
        val ramMb = (Runtime.getRuntime().maxMemory() / 1024 / 1024).toInt()
        return when {
            ramMb >= 4096 -> 512
            ramMb >= 2048 -> 384
            else -> 256
        }
    }

    /** Coarse device tier from the JVM heap cap (a proxy for RAM). */
    fun deviceTier(ctx: Context): String {
        val ramMb = (Runtime.getRuntime().maxMemory() / 1024 / 1024).toInt()
        return when {
            ramMb >= 4096 -> "high"
            ramMb >= 2048 -> "mid"
            else -> "low"
        }
    }

    /** Android thermal status (0 = none �?� 4 = critical). Returns 0 on API < 29. */
    fun thermalStatus(ctx: Context): Int {
        return try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            pm?.currentThermalStatus ?: 0
        } catch (_: Exception) {
            0
        }
    }

    fun canRunModel(modelId: String): Boolean = true
}