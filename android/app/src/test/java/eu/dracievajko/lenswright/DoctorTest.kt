package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DoctorTest {

    private fun profile(
        totalRam: Double? = 8.0,
        availableRam: Double? = 4.0,
        freeDisk: Double? = 20.0,
        thermal: Int? = 0,
        runtimes: List<Map<String, Any?>> = listOf(
            linkedMapOf("runtime_id" to "onnxruntime", "installed" to true),
        ),
    ): Map<String, Any?> = linkedMapOf(
        "memory" to linkedMapOf("total_gb" to totalRam, "available_gb" to availableRam),
        "cpu" to linkedMapOf("architecture" to "arm64-v8a"),
        "storage" to linkedMapOf("free_gb" to freeDisk),
        "thermal" to linkedMapOf("status" to thermal),
        "runtimes" to runtimes,
    )

    @Test
    fun healthyProfilePassesKnownChecksButPipelineIsNotChecked() {
        val result = Doctor.run(profile(), 19, listOf("whisper-small"))
        assertEquals(Doctor.PASS, result["overall"])
        val checks = result["checks"] as List<*>
        val pipeline = checks.first { (it as Map<*, *>)["id"] == "image_pipeline" }
        assertEquals(Doctor.NOT_CHECKED, (pipeline as Map<*, *>)["status"])
        assertTrue(result["note"].toString().contains("read-only"))
    }

    @Test
    fun unknownRamIsWarningNotPass() {
        val result = Doctor.run(profile(totalRam = null), 19, emptyList())
        assertEquals(Doctor.WARNING, result["overall"])
        val checks = result["checks"] as List<*>
        val profileRow = checks.first { (it as Map<*, *>)["id"] == "device_profile" }
        assertEquals(Doctor.WARNING, (profileRow as Map<*, *>)["status"])
    }

    @Test
    fun lowDiskFails() {
        val result = Doctor.run(profile(freeDisk = 0.2), 19, emptyList())
        assertEquals(Doctor.FAIL, result["overall"])
    }

    @Test
    fun thermalThrottleBlocksSustainedInference() {
        val result = Doctor.run(profile(thermal = 3), 19, emptyList())
        val checks = result["checks"] as List<*>
        val thermal = checks.first { (it as Map<*, *>)["id"] == "thermal" }
        assertEquals(Doctor.WARNING, (thermal as Map<*, *>)["status"])
    }

    @Test
    fun emptyCatalogueFails() {
        val result = Doctor.run(profile(), 0, emptyList())
        val checks = result["checks"] as List<*>
        val catalogue = checks.first { (it as Map<*, *>)["id"] == "catalogue" }
        assertEquals(Doctor.FAIL, (catalogue as Map<*, *>)["status"])
    }
}
