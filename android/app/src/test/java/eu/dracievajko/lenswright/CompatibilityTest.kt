package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CompatibilityTest {

    private fun model(
        id: String = "demo",
        runtime: String = "whisper.cpp Android sample; quantized GGML",
        freeRam: Double? = 2.0,
        ramClass: String = "4–6 GB",
        downloadGb: Double? = 0.5,
    ) = CatalogueModel(
        id = id,
        name = "Demo",
        category = "transcription",
        tier = "A",
        role = "test",
        params = "demo",
        downloadGb = downloadGb,
        downloadNote = "",
        totalRamClass = ramClass,
        freeRamTargetGb = freeRam,
        runtime = runtime,
        compatibility = "",
        recommendation = "",
        license = "MIT",
        downloadUrl = "",
        runtimeUrl = "",
        source = "",
        verified = "false",
        verifiedDate = "",
    )

    private fun profile(
        available: Double? = 8.0,
        total: Double? = 8.0,
        freeDisk: Double? = 20.0,
        thermal: Int? = 0,
        runtimes: List<Map<String, Any?>> = listOf(
            linkedMapOf("runtime_id" to "whisper.cpp", "installed" to true),
        ),
    ): Map<String, Any?> = linkedMapOf(
        "memory" to linkedMapOf("total_gb" to total, "available_gb" to available),
        "storage" to linkedMapOf("free_gb" to freeDisk),
        "thermal" to linkedMapOf("status" to thermal),
        "runtimes" to runtimes,
    )

    @Test
    fun safeWhenMemoryRuntimeAndDiskFit() {
        val result = Compatibility.evaluate(model(), profile())
        assertEquals(Compatibility.SAFE, result["status"])
        assertEquals("whisper.cpp", result["runtime_id"])
        assertFalse(result["validated"] as Boolean)
    }

    @Test
    fun unknownFreeRamTargetIsNotSafe() {
        val result = Compatibility.evaluate(model(freeRam = null), profile())
        assertEquals(Compatibility.UNKNOWN_REQUIREMENTS, result["status"])
    }

    @Test
    fun missingRuntimeIsUnsupported() {
        val result = Compatibility.evaluate(
            model(), profile(runtimes = emptyList()),
        )
        assertEquals(Compatibility.UNSUPPORTED_BACKEND, result["status"])
    }

    @Test
    fun proseRuntimeWithoutMappingIsUnknown() {
        val result = Compatibility.evaluate(
            model(runtime = "PaddleOCR mobile/export path"), profile(),
        )
        assertEquals(Compatibility.UNKNOWN_REQUIREMENTS, result["status"])
        assertNull(result["runtime_id"])
    }

    @Test
    fun lowMemoryIsUnsafe() {
        val result = Compatibility.evaluate(model(), profile(available = 1.0))
        assertEquals(Compatibility.UNSAFE_MEMORY, result["status"])
    }

    @Test
    fun thermalThrottleBlocksHeavyRun() {
        val result = Compatibility.evaluate(
            model(), profile(thermal = 3),
        )
        assertEquals(Compatibility.TEMPORARILY_BLOCKED, result["status"])
    }

    @Test
    fun ramClassFloorParsesEnDashAndPlus() {
        assertEquals(8.0, Compatibility.totalRamFloorGb("8–16 GB")!!, 0.001)
        assertEquals(4.0, Compatibility.totalRamFloorGb("4 GB+")!!, 0.001)
        assertNull(Compatibility.totalRamFloorGb("unknown"))
    }
}
