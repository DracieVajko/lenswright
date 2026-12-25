package eu.dracievajko.lenswright

/**
 * Centralized engine lifecycle manager.
 *
 * All native engine release() calls go through here instead of being
 * scattered across MainActivity and ApiServer. This gives a single owner
 * for native residency and prevents double-release or missed-release bugs.
 *
 * Every release runs under [NativeLock], the same gate native inference runs
 * under, so a trim-memory callback can never free a session mid-run.
 *
 * GemmaLib uses a handle-based lifecycle (multiple concurrent model
 * instances) and is intentionally excluded — callers release handles
 * directly via GemmaLib.releaseTextModel(handle).
 */
object EngineRelease {

    fun releaseLcm() = NativeLock.withLock { LcmOnnxEngine.release() }

    fun releaseUpscalers() = NativeLock.withLock {
        RealEsrganNcnnEngine.release()
        RealEsrganOnnxEngine.release()
    }

    fun releaseWhisper() = NativeLock.withLock { WhisperLib.release() }

    fun releaseVlm() = NativeLock.withLock { SmolVlmEngine.release() }

    fun releaseColorize() = NativeLock.withLock { ColorizeEngine.release() }

    fun releaseTts() = NativeLock.withLock { SherpaTtsEngine.release() }

    /** Release every loaded engine. Used by watchdog/idle unload and settings reset. */
    fun releaseAll() {
        releaseLcm()
        releaseUpscalers()
        releaseVlm()
        releaseWhisper()
        releaseColorize()
        releaseTts()
    }

    /** Release engines for a specific kind, keeping others loaded. */
    fun releaseForKind(kind: String) {
        when (kind) {
            "image" -> { releaseLcm(); releaseUpscalers() }
            "audio" -> releaseWhisper()
            "vlm" -> releaseVlm()
            "colorize" -> releaseColorize()
            "tts" -> releaseTts()
            else -> { /* no-op */ }
        }
    }
}
