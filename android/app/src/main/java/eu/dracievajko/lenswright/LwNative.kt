package eu.dracievajko.lenswright

/**
 * The Rust native bridge (`rust/crates/lw-jni`, built as `liblw_native.so`).
 *
 * Every method has a pure Kotlin fallback so a missing or non-matching library
 * degrades instead of crashing: `abiVersion()` returns -1 and the cache math is
 * the same saturating computation as the Rust side.
 */
object LwNative {
    @Volatile private var loaded = false

    private fun ensure(): Boolean {
        if (!loaded) {
            loaded = try {
                RuntimePackManager.loadJni("native-core", "liblw_native.so", "lw_native")
                true
            } catch (_: Throwable) {
                false
            }
        }
        return loaded
    }

    /** True when the Rust library is loaded in this process. */
    fun available(): Boolean = ensure()

    /** 2 from the current Rust bridge, -1 when the library is not loaded. */
    fun abiVersion(): Int = if (ensure()) nativeAbiVersion() else -1

    /** Text extracted by the Rust document core, or null to use the Kotlin path. */
    fun extractDocument(bytes: ByteArray, filename: String): ExtractedDocument? {
        if (!ensure()) return null
        val raw = nativeExtractDocument(bytes, filename) ?: return null
        val parts = raw.split('\n', limit = 3)
        if (parts[0] != "OK") return null
        return ExtractedDocument(
            text = parts.getOrElse(2) { "" },
            method = "rust-" + parts.getOrElse(1) { "doc" },
        )
    }

    /** Resident bytes for a per-layer expert slot bank. */
    fun expertCacheBytes(layers: Int, slots: Int, expertBytes: Long): Long {
        if (ensure()) return nativeExpertCacheBytes(layers, slots, expertBytes)
        if (layers <= 0 || slots <= 0 || expertBytes <= 0) return 0
        val product = layers.toLong()
            .times(slots.toLong())
        return if (expertBytes > 0 && product > Long.MAX_VALUE / expertBytes) Long.MAX_VALUE
        else product * expertBytes
    }

    private external fun nativeAbiVersion(): Int
    private external fun nativeExtractDocument(bytes: ByteArray, filename: String): String?
    private external fun nativeExpertCacheBytes(
        layers: Int, slots: Int, expertBytes: Long): Long
}
