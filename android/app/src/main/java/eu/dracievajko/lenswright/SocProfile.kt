package eu.dracievajko.lenswright

/** SoC families the app can adapt to. Detection is a hint, never a support claim. */
enum class SocFamily { QUALCOMM, MEDIATEK, EXYNOS, TENSOR, UNKNOWN }

/**
 * Pure SoC classification from Android Build fields. Uses the explicit
 * SOC_MANUFACTURER/SOC_MODEL values (API 31+) first, then hardware/board names.
 * Branding alone never decides: "Samsung" can ship Snapdragon too.
 */
object SocProfile {
    fun classify(
        manufacturer: String,
        hardware: String,
        board: String,
        brand: String,
        model: String,
        socManufacturer: String = "",
        socModel: String = "",
    ): SocFamily {
        val manu = manufacturer.lowercase()
        val hw = hardware.lowercase()
        val brd = board.lowercase()
        val br = brand.lowercase()
        val mdl = model.lowercase()
        val socM = socManufacturer.lowercase()
        val socName = socModel.lowercase()
        val blob = "$socM $socName $hw $brd $manu $br $mdl"

        // Explicit SoC metadata wins when Android provides it.
        if (socM.contains("google") || socName.contains("tensor")) return SocFamily.TENSOR
        if (socM.contains("qualcomm") || socName.contains("snapdragon")) return SocFamily.QUALCOMM
        if (socM.contains("mediatek") || socName.contains("dimensity") ||
            socName.contains("helio")) return SocFamily.MEDIATEK
        if (socM.contains("samsung") && socName.contains("exynos")) return SocFamily.EXYNOS

        // Pixel/Tensor board names (gs101, zuma, shiba, husky, …).
        if ((br.contains("google") || manu.contains("google") || mdl.contains("pixel")) &&
            (brd.startsWith("gs") || hw.startsWith("gs") || brd in setOf("zuma", "shiba", "husky", "ripcurrent"))) {
            return SocFamily.TENSOR
        }

        if ("qcom" in blob || "msm" in blob || "snapdragon" in blob ||
            brd.startsWith("sm") || brd.contains("kona") || brd.contains("lahaina") ||
            brd.contains("kalama") || brd.contains("pineapple")) {
            return SocFamily.QUALCOMM
        }
        if ("mediatek" in blob || "mtk" in blob || hw.startsWith("mt") ||
            brd.startsWith("mt")) {
            return SocFamily.MEDIATEK
        }
        if ("exynos" in blob || brd.startsWith("exynos") || brd.contains("universal")) {
            return SocFamily.EXYNOS
        }
        return SocFamily.UNKNOWN
    }

    /**
     * Execution providers to try, in order. QNN (Hexagon NPU) only on Qualcomm;
     * everything else uses NNAPI (which reaches GPU/NPU/CPU where the vendor
     * implements it) and falls back to XNNPACK CPU.
     */
    fun providerPreference(family: SocFamily, gpuRequested: Boolean): List<String> {
        if (!gpuRequested) return listOf("xnnpack")
        return if (family == SocFamily.QUALCOMM) {
            listOf("qnn", "nnapi", "xnnpack")
        } else {
            listOf("nnapi", "xnnpack")
        }
    }
}
