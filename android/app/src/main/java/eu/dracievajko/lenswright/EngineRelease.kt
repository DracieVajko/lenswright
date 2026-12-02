package eu.dracievajko.lenswright

/**
 * Centralized engine lifecycle manager.
 *
 * All native engine release() calls go through here instead of being
 * scattered across MainActivity and ApiServer. This gives a single owner
 * for native residency and prevents double-release or missed-release bugs.
 *
 * GemmaLib uses a handle-based lifecycle (multiple concurrent model
 * instances) and is intentionally excluded — callers release handles
 * directly via GemmaLib.releaseTextModel(handle).
 */
object EngineRelease {

    fun releaseLcm() = LcmOnnxEngine.release()

    fun releaseUpscalers() {
        RealEsrganNcnnEngine.release()
        RealEsrganOnnxEngine.release()
    }

    fun releaseWhisper() = WhisperLib.release()

    fun releaseVlm() = SmolVlmEngine.release()

    fun releaseColorize() = ColorizeEngine.release()

    /** Release every loaded engine. Used by watchdog/idle unload and settings reset. */
    fun releaseAll() {
        releaseLcm()
        releaseUpscalers()
        releaseVlm()
        releaseWhisper()
        releaseColorize()
    }

    /** Release engines for a specific kind, keeping others loaded. */
    fun releaseForKind(kind: String) {
        when (kind) {
            "image" -> { releaseLcm(); releaseUpscalers() }
            "audio" -> releaseWhisper()
            "vlm" -> releaseVlm()
            "colorize" -> releaseColorize()
            else -> { /* no-op */ }
        }
    }
}
