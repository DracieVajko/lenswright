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

    /** Release every loaded engine. Used by watchdog/idle unload and settings reset. */
    fun releaseAll() {
        LcmOnnxEngine.release()
        RealEsrganNcnnEngine.release()
        RealEsrganOnnxEngine.release()
        SmolVlmEngine.release()
        WhisperLib.release()
        ColorizeEngine.release()
    }

    /** Release engines for a specific kind, keeping others loaded. */
    fun releaseForKind(kind: String) {
        when (kind) {
            "image" -> { LcmOnnxEngine.release(); RealEsrganNcnnEngine.release(); RealEsrganOnnxEngine.release() }
            "audio" -> WhisperLib.release()
            "vlm" -> { SmolVlmEngine.release() }
            "colorize" -> ColorizeEngine.release()
            else -> { /* no-op */ }
        }
    }
}
