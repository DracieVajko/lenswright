package eu.dracievajko.lenswright

/**
 * Image-generation parameters that survive tab switches and app restarts.
 *
 * Kept free of Android types so the size/seed math is unit-testable. The
 * on-device LCM engine renders square canvases up to 512 px; the PC server
 * honours the full aspect/size range, so the UI reports the size actually
 * produced instead of pretending the request was honoured locally.
 */
data class GenerateParams(
    val aspect: String = "1:1",
    val width: Int = 512,
    val height: Int = 512,
    val seed: Long = 42L,
    val lockSeed: Boolean = false,
    val steps: Int = 6,
    val negative: String = "blurry, low quality, distorted, watermark",
    val guidance: Float = 1.0f,
    val repeats: Int = 1,
) {
    fun sizeString(): String = "${width}x${height}"

    fun summary(): String {
        val seedText = if (lockSeed) "seed $seed" else "random seed"
        return "${width}×${height} · $steps steps · $seedText"
    }
}

object GenerateMath {
    const val MIN_SIDE = 256
    const val MAX_SIDE = 1024
    const val MIN_STEPS = 1
    const val MAX_STEPS = 100
    const val MIN_SEED = 0L
    const val MAX_SEED = 0x7FFFFFFFL

    /** Aspect presets, aligned to 32 px like the server expects. */
    fun aspectSize(aspect: String): Pair<Int, Int> = when (aspect) {
        "4:3" -> 640 to 480
        "3:4" -> 480 to 640
        "16:9" -> 1024 to 576
        "9:16" -> 576 to 1024
        else -> 512 to 512
    }

    fun aspectLabel(aspect: String): String = when (aspect) {
        "4:3" -> "Landscape (4:3)"
        "3:4" -> "Portrait (3:4)"
        "16:9" -> "Wide (16:9)"
        "9:16" -> "Tall (9:16)"
        "custom" -> "Custom"
        else -> "Square (1:1)"
    }

    fun roundTo32(value: Int): Int = ((value + 16) / 32) * 32

    /**
     * Clamp and align a custom size. A missing/zero side mirrors the other, so
     * entering only one number still gives a square canvas.
     */
    fun normalizeCustomSize(width: Int?, height: Int?, fallback: Int = 512): Pair<Int, Int> {
        val w0 = width?.takeIf { it > 0 } ?: height?.takeIf { it > 0 } ?: fallback
        val h0 = height?.takeIf { it > 0 } ?: w0
        val w = roundTo32(w0).coerceIn(MIN_SIDE, MAX_SIDE)
        val h = roundTo32(h0).coerceIn(MIN_SIDE, MAX_SIDE)
        return w to h
    }

    fun clampSteps(steps: Int): Int = steps.coerceIn(MIN_STEPS, MAX_STEPS)

    fun clampSeed(seed: Long): Long = seed.coerceIn(MIN_SEED, MAX_SEED)

    fun randomSeed(): Long =
        (System.nanoTime() and MAX_SEED).takeIf { it != 0L } ?: 42L

    /** Seeds for n images; a locked base seed increments and wraps per image. */
    fun seeds(base: Long, n: Int): List<Long> =
        (0 until n.coerceAtLeast(1)).map { (base + it) and MAX_SEED }
}
