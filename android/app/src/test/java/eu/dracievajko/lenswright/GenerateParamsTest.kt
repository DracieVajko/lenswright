package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerateParamsTest {

    @Test
    fun aspectPresetsAre32Aligned() {
        assertEquals(512 to 512, GenerateMath.aspectSize("1:1"))
        assertEquals(640 to 480, GenerateMath.aspectSize("4:3"))
        assertEquals(480 to 640, GenerateMath.aspectSize("3:4"))
        assertEquals(1024 to 576, GenerateMath.aspectSize("16:9"))
        assertEquals(576 to 1024, GenerateMath.aspectSize("9:16"))
        assertEquals(512 to 512, GenerateMath.aspectSize("custom"))
        for (aspect in listOf("1:1", "4:3", "3:4", "16:9", "9:16")) {
            val (w, h) = GenerateMath.aspectSize(aspect)
            // Diffusion sizes must be multiples of 8; custom sizes are
            // additionally rounded to 32 by normalizeCustomSize().
            assertEquals(0, w % 8)
            assertEquals(0, h % 8)
        }
    }

    @Test
    fun customSizeRoundsAndMirrors() {
        assertEquals(512 to 512, GenerateMath.normalizeCustomSize(500, 500))
        assertEquals(608 to 608, GenerateMath.normalizeCustomSize(600, null))
        assertEquals(608 to 608, GenerateMath.normalizeCustomSize(null, 600))
        assertEquals(640 to 480, GenerateMath.normalizeCustomSize(640, 480))
    }

    @Test
    fun customSizeClampsToSafeCanvas() {
        assertEquals(256 to 256, GenerateMath.normalizeCustomSize(100, 100))
        assertEquals(1024 to 1024, GenerateMath.normalizeCustomSize(4096, 4096))
        assertEquals(512 to 512, GenerateMath.normalizeCustomSize(0, 0))
    }

    @Test
    fun stepsAreClamped() {
        assertEquals(1, GenerateMath.clampSteps(0))
        assertEquals(6, GenerateMath.clampSteps(6))
        assertEquals(100, GenerateMath.clampSteps(500))
    }

    @Test
    fun seedsIncrementPerImageAndStayInRange() {
        assertEquals(listOf(42L, 43L, 44L), GenerateMath.seeds(42L, 3))
        val nearMax = GenerateMath.MAX_SEED - 1
        assertEquals(listOf(nearMax, GenerateMath.MAX_SEED), GenerateMath.seeds(nearMax, 2))
        assertEquals(listOf(GenerateMath.MAX_SEED, 0L), GenerateMath.seeds(GenerateMath.MAX_SEED, 2))
        assertTrue(GenerateMath.randomSeed() in 0..GenerateMath.MAX_SEED)
    }

    @Test
    fun summaryShowsLockedAndRandomSeed() {
        val locked = GenerateParams(width = 640, height = 480, seed = 7, lockSeed = true, steps = 4)
        assertEquals("640×480 · 4 steps · seed 7", locked.summary())
        val random = locked.copy(lockSeed = false)
        assertEquals("640×480 · 4 steps · random seed", random.summary())
    }
}
