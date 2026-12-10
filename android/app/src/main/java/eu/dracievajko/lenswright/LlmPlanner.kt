package eu.dracievajko.lenswright

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import kotlin.math.max
import kotlin.math.min

/** How a model is mapped/streamed while it runs. */
enum class LlmLoadMode(val code: Int, val label: String) {
    AUTO(-1, "Auto"),
    STANDARD(0, "Standard"),
    LOW_MEMORY(1, "Low memory"),
    LAYER_OFFLOAD(2, "Layer offload"),
    MOE_STREAM(3, "Flash-MoE"),
    ;

    companion object {
        fun fromCode(code: Int): LlmLoadMode =
            entries.firstOrNull { it.code == code } ?: AUTO
    }
}

/** User overrides; zero/blank means "choose automatically". */
data class LlmPrefs(
    val auto: Boolean = true,
    val threads: Int = 0,
    val context: Int = 0,
    val batch: Int = 0,
    val lowMemory: Boolean = false,
    val loadMode: LlmLoadMode = LlmLoadMode.AUTO,
    /** Experimental per-layer mmap prefetch/release hints. */
    val layerHints: Boolean = false,
)

data class LlmBudget(
    val totalRam: Long,
    val availRam: Long,
    val safeBudget: Long,
    val availBudget: Long,
    val cpuCores: Int,
    val lowRamDevice: Boolean,
    val apiLevel: Int,
    val abi: String,
    val storageFree: Long,
    /** PowerManager thermal status; 0 is none/unknown. */
    val thermalStatus: Int = 0,
) {
    companion object {
        private const val MIB = 1024L * 1024L

        fun probe(context: Context): LlmBudget {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val lowRam = (am?.isLowRamDevice == true) || mi.lowMemory
            val safe = safeBudget(mi.totalMem, lowRam)
            val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                pm?.currentThermalStatus ?: 0
            } else 0
            val storage = runCatching {
                StatFs(context.filesDir.absolutePath).availableBytes
            }.getOrDefault(0L)
            return LlmBudget(
                totalRam = mi.totalMem,
                availRam = max(0L, mi.availMem - mi.threshold),
                safeBudget = safe,
                availBudget = min(safe, max(0L, mi.availMem - mi.threshold - 500L * MIB)),
                cpuCores = cores,
                lowRamDevice = lowRam,
                apiLevel = Build.VERSION.SDK_INT,
                abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
                storageFree = storage,
                thermalStatus = thermal,
            )
        }

        /**
         * RAM that can be handed to native inference without starving the
         * system: reserve max(1.4 GiB, 21%), a 420 MiB process allowance and
         * 8% safety, then cap at 60% of total. 384 MiB is the floor so a small
         * device still gets a chance at a tiny model.
         */
        fun safeBudget(totalRam: Long, lowRamDevice: Boolean): Long {
            if (totalRam <= 0) return 512L * MIB
            val systemReserve = max(1400L * MIB, (totalRam * 0.21).toLong())
            val safety = (totalRam * 0.08).toLong()
            var budget = totalRam - systemReserve - 420L * MIB - safety
            if (lowRamDevice) budget = (budget * 0.75).toLong()
            return max(min(budget, (totalRam * 0.60).toLong()), 384L * MIB)
        }
    }
}

data class LlmEstimate(
    val weights: Long,
    val kv: Long,
    val compute: Long,
    val runtime: Long,
) {
    val total: Long get() = weights + kv + compute + runtime
}

enum class LlmVerdictStatus(val label: String, val loadBlocked: Boolean) {
    RUNNABLE("RUNNABLE", false),
    LOW_MEMORY("LOW MEMORY", false),
    HEAVY("HEAVY", false),
    NOT_RECOMMENDED("NOT RECOMMENDED", false),
    UNSAFE("UNSAFE", true),
    OFFLOAD("OFFLOAD", false),
    MOE_STREAM("MOE STREAM", false),
    UNKNOWN("UNKNOWN", true),
}

data class LlmVerdict(
    val status: LlmVerdictStatus,
    val reasons: List<String>,
)

data class LlmResolved(
    val mode: LlmLoadMode,
    val threads: Int,
    val context: Int,
    val batch: Int,
    val ubatch: Int,
    val lowMemory: Boolean,
)

/**
 * Independent implementation of the memory policy described by on-device
 * runners: measure the device, estimate the resident footprint, refuse what
 * cannot fit, and pick a streaming mode for MoE or oversized models.
 *
 * It never loads a model and is pure Kotlin, so every rule is unit-tested.
 */
object LlmPlanner {
    private const val MIB = 1024L * 1024L
    private const val RUNTIME_BYTES = 260L * MIB

    fun estimate(meta: GgufMeta, contextSize: Int, batchSize: Int): LlmEstimate {
        val weights = if (meta.weightsBytes > 0) meta.weightsBytes else meta.fileSize
        val kv = max(1, contextSize) * meta.kvBytesPerToken
        val embd = max(1L, meta.nEmbd)
        val vocab = max(1L, meta.nVocab)
        val compute = max(96L * MIB, batchSize.toLong() * embd * 16 + 12 * vocab + 64L * MIB)
        return LlmEstimate(weights, kv, compute, RUNTIME_BYTES)
    }

    fun estimateMoeStream(budget: LlmBudget, meta: GgufMeta, contextSize: Int, batchSize: Int): LlmEstimate {
        val base = estimate(meta, contextSize, batchSize)
        val active = if (meta.activeBytes > 0) meta.activeBytes else base.weights
        val expertCache = min(meta.expertBytes, max(512L * MIB, (budget.safeBudget * 0.25).toLong()))
        return base.copy(weights = active + expertCache)
    }

    fun classify(
        budget: LlmBudget,
        meta: GgufMeta,
        estimate: LlmEstimate,
        mode: LlmLoadMode,
    ): LlmVerdict {
        val reasons = mutableListOf<String>()
        if (meta.weightsBytes <= 0) {
            return LlmVerdict(LlmVerdictStatus.UNKNOWN, listOf("The GGUF header has no readable tensor data."))
        }
        if (meta.architecture.isBlank()) {
            return LlmVerdict(LlmVerdictStatus.UNKNOWN, listOf("The model declares no architecture."))
        }
        if (!meta.hasChatTemplate) {
            reasons += "No chat template is embedded; a generic chat format will be used."
        }
        if (meta.kvBytesPerToken <= 0 || meta.nLayers <= 0) {
            reasons += "Attention metadata is incomplete, so the memory estimate is coarse."
        }
        if (mode == LlmLoadMode.MOE_STREAM && meta.isMoe) {
            reasons += "Only the experts active per token are read from storage; the full expert warehouse stays on disk."
            reasons += "Resident estimate ${human(estimate.total)} = working set ${human(estimate.weights)}, KV ${human(estimate.kv)}, compute ${human(estimate.compute)}."
            val anon = estimate.kv + estimate.compute + estimate.runtime
            if (anon > budget.safeBudget) {
                reasons += "KV cache plus compute buffers (${human(anon)}) exceed the safe budget; reduce the context."
            }
            return LlmVerdict(LlmVerdictStatus.MOE_STREAM, reasons)
        }
        if (mode == LlmLoadMode.LAYER_OFFLOAD) {
            val anon = estimate.kv + estimate.compute + estimate.runtime
            val residentWeights = min(estimate.weights, max(512L * MIB, budget.safeBudget - anon))
            reasons += "Weights stream from storage layer by layer and do not need to fit in RAM."
            reasons += "Resident working set ${human(residentWeights + anon)}; generation will be storage-bound."
            if (anon > budget.safeBudget) {
                reasons += "KV cache plus compute buffers (${human(anon)}) exceed the safe budget; reduce the context."
            }
            return LlmVerdict(LlmVerdictStatus.OFFLOAD, reasons)
        }
        when {
            estimate.total <= budget.safeBudget -> {
                reasons += "Estimated footprint ${human(estimate.total)} fits the safe budget of ${human(budget.safeBudget)}."
                return LlmVerdict(LlmVerdictStatus.RUNNABLE, reasons)
            }
            estimate.total <= budget.availBudget -> {
                reasons += "Estimated footprint ${human(estimate.total)} exceeds the safe budget but fits available RAM."
                reasons += "Low-memory mode is recommended: smaller context and demand-paged weights."
                return LlmVerdict(LlmVerdictStatus.LOW_MEMORY, reasons)
            }
            estimate.total <= (budget.totalRam * 0.85).toLong() -> {
                reasons += "The model is larger than free RAM and depends on kernel paging."
                reasons += "Expect constant storage I/O; use a streaming mode."
                return LlmVerdict(LlmVerdictStatus.HEAVY, reasons)
            }
            estimate.total <= (budget.totalRam * 0.95).toLong() -> {
                reasons += "The estimate approaches total device RAM; system-wide lag is likely."
                return LlmVerdict(LlmVerdictStatus.NOT_RECOMMENDED, reasons)
            }
            else -> {
                reasons += "The estimate exceeds physical RAM; loading is refused."
                return LlmVerdict(LlmVerdictStatus.UNSAFE, reasons)
            }
        }
    }

    fun autoMode(budget: LlmBudget, meta: GgufMeta, context: Int, batch: Int): LlmLoadMode {
        val fp = estimate(meta, context, batch)
        return when {
            meta.isMoe && fp.total > budget.safeBudget -> LlmLoadMode.MOE_STREAM
            fp.total > budget.availBudget -> LlmLoadMode.LAYER_OFFLOAD
            fp.total <= budget.safeBudget -> LlmLoadMode.STANDARD
            else -> LlmLoadMode.LOW_MEMORY
        }
    }

    /**
     * Resolve the final loading configuration. Explicit user overrides win,
     * then the per-model mode, then the measured auto choice. A final guard
     * prevents a mode that cannot fit from being attempted.
     */
    fun resolve(
        budget: LlmBudget,
        meta: GgufMeta?,
        prefs: LlmPrefs,
        modeOverride: LlmLoadMode = LlmLoadMode.AUTO,
    ): LlmResolved {
        val auto = prefs.auto
        val cores = max(1, budget.cpuCores)
        var threads = if (auto) {
            if (cores > 6) min(6, cores - 2) else max(2, cores - 1)
        } else {
            prefs.threads.coerceIn(1, 16)
        }
        if (!auto) threads = min(threads, max(1, cores))
        if (auto) {
            // Let the phone cool down instead of fighting the thermal governor.
            if (budget.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
                threads = min(threads, 2)
            } else if (budget.thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) {
                threads = min(threads, 4)
            }
        }

        var lowMemory = if (auto) {
            budget.lowRamDevice || budget.safeBudget < 2L * 1024L * MIB
        } else {
            prefs.lowMemory
        }

        var context: Int
        if (auto) {
            val ladder = intArrayOf(2048, 1024, 512)
            var chosen = if (budget.safeBudget > 3L * 1024L * MIB) 2048 else 1024
            if (meta != null && meta.weightsBytes > 0) {
                for (candidate in ladder) {
                    if (estimate(meta, candidate, 256).total <= budget.safeBudget) {
                        chosen = candidate
                        break
                    }
                    chosen = candidate
                }
            }
            context = chosen
            if (meta != null && meta.nCtxTrain > 0) {
                context = min(context, meta.nCtxTrain.toInt())
            }
        } else {
            context = prefs.context.coerceIn(256, 32768)
            if (meta != null && meta.nCtxTrain > 0) {
                context = min(context, meta.nCtxTrain.toInt())
            }
        }
        if (lowMemory) context = min(context, 1024)

        var batch = if (auto) 512 else prefs.batch.coerceIn(16, 2048)
        if (lowMemory) batch = min(batch, 128)
        if (context <= 1024) batch = min(batch, 256)
        var ubatch = if (lowMemory) max(32, batch / 2) else batch

        var mode = when {
            modeOverride != LlmLoadMode.AUTO -> modeOverride
            prefs.loadMode != LlmLoadMode.AUTO -> prefs.loadMode
            meta == null -> LlmLoadMode.STANDARD
            else -> autoMode(budget, meta, context, batch)
        }
        if (meta != null && meta.weightsBytes > 0 &&
            mode != LlmLoadMode.LAYER_OFFLOAD && mode != LlmLoadMode.MOE_STREAM
        ) {
            val fp = estimate(meta, context, batch)
            if (fp.total > budget.availBudget) {
                mode = if (meta.isMoe) LlmLoadMode.MOE_STREAM else LlmLoadMode.LAYER_OFFLOAD
            } else if (mode == LlmLoadMode.STANDARD && meta.isMoe && fp.total > budget.safeBudget) {
                mode = LlmLoadMode.MOE_STREAM
            }
        }

        if (mode == LlmLoadMode.LAYER_OFFLOAD || mode == LlmLoadMode.MOE_STREAM) {
            batch = min(batch, 128)
            ubatch = min(ubatch, max(32, batch / 2))
            if (meta != null && meta.kvBytesPerToken > 0) {
                val anonCeiling = max(192L * MIB, (budget.safeBudget * 0.6).toLong())
                val desired = min(if (auto) 2048 else max(256, context), 2048)
                var chosen = 256
                for (candidate in intArrayOf(2048, 1024, 512, 256)) {
                    if (candidate > desired) continue
                    chosen = candidate
                    val fp = estimate(meta, chosen, batch)
                    if (fp.kv + fp.compute <= anonCeiling) break
                }
                context = chosen
            } else {
                context = max(256, min(context, 1024))
            }
        }

        return LlmResolved(
            mode = mode,
            threads = threads,
            context = max(256, context),
            batch = batch,
            ubatch = ubatch,
            lowMemory = lowMemory || mode != LlmLoadMode.STANDARD,
        )
    }

    fun human(bytes: Long): String {
        if (bytes < 0) return "unknown"
        val gb = 1024.0 * 1024.0 * 1024.0
        val mb = 1024.0 * 1024.0
        return when {
            bytes >= gb -> String.format(java.util.Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(java.util.Locale.US, "%.1f MB", bytes / mb)
            else -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        }
    }
}
