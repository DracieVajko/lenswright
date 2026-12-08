package eu.dracievajko.lenswright

/**
 * Device-agnostic performance decisions. Pure so every phone's numbers can be
 * reasoned about and tested; callers supply the measured inputs.
 */
object PerformancePolicy {
    private const val MAX_THREADS = 8

    /** ONNX Runtime intra-op threads: one per core, bounded for phones. */
    fun threads(cores: Int): Int = cores.coerceIn(1, MAX_THREADS)

    /**
     * Heavy inference is serialized, so inter-op parallelism would only add
     * scheduling overhead and memory.
     */
    fun interOpThreads(): Int = 1

    /** Diffusion side length for the heap and thermal state. */
    fun imageSide(heapMb: Int, thermalStatus: Int): Int = when {
        thermalStatus >= 3 -> 256
        thermalStatus >= 2 -> 384
        heapMb >= 4096 -> 512
        heapMb >= 2048 -> 384
        else -> 256
    }

    /** Reduce steps rather than refuse outright while the device is warm. */
    fun steps(requested: Int, thermalStatus: Int): Int {
        val base = requested.coerceIn(1, 8)
        return when {
            thermalStatus >= 3 -> base.coerceAtMost(3)
            thermalStatus >= 2 -> base.coerceAtMost(4)
            else -> base
        }
    }
}
