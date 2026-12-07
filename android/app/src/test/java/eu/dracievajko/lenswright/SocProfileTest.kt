package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Test

class SocProfileTest {

    private fun family(
        manufacturer: String = "",
        hardware: String = "",
        board: String = "",
        brand: String = "",
        model: String = "",
        socManufacturer: String = "",
        socModel: String = "",
    ) = SocProfile.classify(
        manufacturer, hardware, board, brand, model, socManufacturer, socModel)

    @Test
    fun `qualcomm boards are detected`() {
        assertEquals(SocFamily.QUALCOMM, family(
            manufacturer = "Qualcomm", hardware = "qcom", board = "kalama",
            socManufacturer = "Qualcomm", socModel = "SM8550"))
        assertEquals(SocFamily.QUALCOMM, family(
            manufacturer = "vivo", hardware = "qcom", board = "lahaina"))
    }

    @Test
    fun `mediatek boards are detected`() {
        assertEquals(SocFamily.MEDIATEK, family(
            manufacturer = "MediaTek", hardware = "mt6989", board = "mt6989",
            socManufacturer = "MediaTek", socModel = "Dimensity 9300"))
        assertEquals(SocFamily.MEDIATEK, family(
            manufacturer = "vivo", hardware = "mt6893", board = "mt6893"))
    }

    @Test
    fun `exynos boards are detected`() {
        assertEquals(SocFamily.EXYNOS, family(
            manufacturer = "Samsung", hardware = "exynos2200", board = "exynos2200",
            brand = "samsung", socManufacturer = "Samsung", socModel = "Exynos 2200"))
    }

    @Test
    fun `pixel tensor is detected before the generic arm heuristic`() {
        assertEquals(SocFamily.TENSOR, family(
            manufacturer = "Google", hardware = "zuma", board = "zuma",
            brand = "google", model = "Pixel 7"))
        assertEquals(SocFamily.TENSOR, family(
            manufacturer = "Google", hardware = "gs101", board = "gs101",
            brand = "google", model = "Pixel 6"))
    }

    @Test
    fun `unknown stays unknown`() {
        assertEquals(SocFamily.UNKNOWN, family(
            manufacturer = "Acme", hardware = "acme1", board = "acme1"))
    }

    @Test
    fun `provider preference is vendor aware and always has a cpu fallback`() {
        assertEquals(listOf("qnn", "nnapi", "xnnpack"), SocProfile.providerPreference(SocFamily.QUALCOMM, gpuRequested = true))
        assertEquals(listOf("nnapi", "xnnpack"), SocProfile.providerPreference(SocFamily.MEDIATEK, gpuRequested = true))
        assertEquals(listOf("nnapi", "xnnpack"), SocProfile.providerPreference(SocFamily.EXYNOS, gpuRequested = true))
        assertEquals(listOf("nnapi", "xnnpack"), SocProfile.providerPreference(SocFamily.TENSOR, gpuRequested = true))
        assertEquals(listOf("nnapi", "xnnpack"), SocProfile.providerPreference(SocFamily.UNKNOWN, gpuRequested = true))
        assertEquals(listOf("xnnpack"), SocProfile.providerPreference(SocFamily.QUALCOMM, gpuRequested = false))
    }
}
