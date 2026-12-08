package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Test

class PerformancePolicyTest {

    @Test
    fun `threads use the cores but stay bounded`() {
        assertEquals(1, PerformancePolicy.threads(1))
        assertEquals(2, PerformancePolicy.threads(2))
        assertEquals(8, PerformancePolicy.threads(8))
        assertEquals(8, PerformancePolicy.threads(16))
    }

    @Test
    fun `single heavy run keeps inter-op sequential`() {
        assertEquals(1, PerformancePolicy.interOpThreads())
    }

    @Test
    fun `image side shrinks with low heap or heat`() {
        assertEquals(512, PerformancePolicy.imageSide(heapMb = 4096, thermalStatus = 0))
        assertEquals(384, PerformancePolicy.imageSide(heapMb = 2048, thermalStatus = 0))
        assertEquals(256, PerformancePolicy.imageSide(heapMb = 1024, thermalStatus = 0))
        assertEquals(384, PerformancePolicy.imageSide(heapMb = 4096, thermalStatus = 2))
        assertEquals(256, PerformancePolicy.imageSide(heapMb = 4096, thermalStatus = 3))
    }

    @Test
    fun `steps are capped when the device heats up`() {
        assertEquals(6, PerformancePolicy.steps(6, thermalStatus = 0))
        assertEquals(4, PerformancePolicy.steps(6, thermalStatus = 2))
        assertEquals(3, PerformancePolicy.steps(6, thermalStatus = 3))
        assertEquals(1, PerformancePolicy.steps(0, thermalStatus = 0))
    }
}
