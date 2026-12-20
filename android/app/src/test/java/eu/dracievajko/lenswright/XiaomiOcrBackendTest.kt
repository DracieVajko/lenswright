package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * NPU backend selection for the LiteRT-LM OCR engine. The rule is: NPU only
 * when acceleration is requested, the SoC is known, and the dispatch libraries
 * are actually present - otherwise the CPU (never a fake claim).
 */
class XiaomiOcrBackendTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun cpuWhenAccelerationIsOff() {
        val dir = tmp.newFolder("libs").absolutePath
        java.io.File(dir, "libLiteRtDispatch_Qualcomm.so").createNewFile()
        assertEquals("cpu", XiaomiOcrEngine.backendChoice("cpu", SocFamily.QUALCOMM, dir))
    }

    @Test
    fun cpuWhenSocIsUnknown() {
        val dir = tmp.newFolder("libs").absolutePath
        java.io.File(dir, "libLiteRtDispatch_Qualcomm.so").createNewFile()
        assertEquals("cpu", XiaomiOcrEngine.backendChoice("auto", SocFamily.UNKNOWN, dir))
    }

    @Test
    fun cpuWhenNoDispatchLibraryIsShipped() {
        val dir = tmp.newFolder("libs").absolutePath
        java.io.File(dir, "liblw_native.so").createNewFile()
        assertEquals("cpu", XiaomiOcrEngine.backendChoice("gpu", SocFamily.QUALCOMM, dir))
    }

    @Test
    fun npuWhenRequestedAndDispatchLibraryPresent() {
        val dir = tmp.newFolder("libs").absolutePath
        java.io.File(dir, "libLiteRtDispatch_Qualcomm.so").createNewFile()
        assertEquals("npu", XiaomiOcrEngine.backendChoice("gpu", SocFamily.QUALCOMM, dir))
        assertEquals("npu", XiaomiOcrEngine.backendChoice("npu", SocFamily.MEDIATEK, dir))
    }

    @Test
    fun missingDirectoryIsSafe() {
        assertEquals("cpu", XiaomiOcrEngine.backendChoice("auto", SocFamily.TENSOR, "/does/not/exist"))
    }
}
