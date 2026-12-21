package eu.dracievajko.lenswright

import android.content.Context
import org.json.JSONObject

/**
 * Declared PC/Android API differences. Routes that exist only on the PC
 * server are answered with an honest 503 and the documented reason instead of
 * a bare 404, so a client can tell "not on this platform" from "typo".
 * The allowlist is the shared copy generated from `shared/parity/allowlist.json`.
 */
object ParityFallback {
    private const val ASSET = "parity_allowlist.json"

    @Volatile private var entries: List<Pair<String, String>>? = null

    fun reasonFor(ctx: Context?, path: String): String? {
        val list = entries ?: load(ctx)?.also { entries = it } ?: return null
        return list.firstOrNull { (pattern, _) -> matches(pattern, path) }?.second
    }

    private fun load(ctx: Context?): List<Pair<String, String>>? {
        val text = try {
            ctx?.assets?.open(ASSET)?.bufferedReader()?.use { it.readText() }
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            val pcOnly = JSONObject(text).optJSONObject("pc_only") ?: return emptyList()
            pcOnly.keys().asSequence().mapNotNull { key ->
                val entry = pcOnly.optJSONObject(key) ?: return@mapNotNull null
                if (entry.optString("action") != "503") return@mapNotNull null
                val reason = entry.optString("reason").ifBlank { "not supported on Android" }
                key to reason
            }.toList()
        } catch (_: Exception) {
            null
        }
    }

    private fun segments(path: String): List<String> =
        path.trim('/').split('/').filter { it.isNotEmpty() }

    /** Segment-wise match supporting `{}` (one segment) and `{...}` (tail). */
    fun matches(pattern: String, path: String): Boolean {
        val pat = segments(pattern)
        val parts = segments(path)
        for (i in pat.indices) {
            val seg = pat[i]
            if (seg == "{...}") return parts.size > i
            if (i >= parts.size) return false
            val wildcard = seg.startsWith("{") && seg.endsWith("}")
            if (!wildcard && seg != parts[i]) return false
        }
        return pat.size == parts.size
    }
}
