package eu.dracievajko.lenswright

/**
 * GemmaLib wraps the native LLM text generation functions.
 *
 * Handle-based lifecycle (loadTextModel -> handle, generateText(handle, ...),
 * releaseTextModel(handle)) is intentional and cannot follow the shared singleton
 * engine contract (init/isReady/release/generate): the native side supports
 * multiple concurrent model instances, and the handle is the only way to
 * distinguish them. Callers (see MainActivity.kt ~L1790) always release the
 * handle in a finally-equivalent sequence.
 */
object GemmaLib {
    private const val TAG = "GemmaLib"
    @Volatile var lastError: String = "native GemmaLib methods are not implemented in libsmolvlm_jni.so"

    init {
        try { System.loadLibrary("smolvlm_jni") } catch (e: Exception) { android.util.Log.e(TAG, "load failed: ${e.message}") }
    }

    /** Returns 0 (failure) since the native handle API is not implemented. */
    fun loadTextModel(modelPath: String): Long {
        lastError = "GemmaLib native methods not implemented; use LlmClient (HTTP) instead"
        android.util.Log.w(TAG, lastError)
        return 0L
    }

    /** Returns null since the native handle API is not implemented. */
    fun generateText(handle: Long, prompt: String, maxTokens: Int): String? {
        lastError = "GemmaLib native methods not implemented; use LlmClient (HTTP) instead"
        return null
    }

    /** No-op since the native handle API is not implemented. */
    fun releaseTextModel(handle: Long) {
        // no-op
    }
}
