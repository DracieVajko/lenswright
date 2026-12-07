package eu.dracievajko.lenswright

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * One named server the app can talk to in Remote/Auto mode.
 *
 * [tokenRef] is the *name* of an environment variable or keychain entry, never
 * the token itself, so profiles can be exported and logged safely.
 */
data class EndpointProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val baseUrl: String,
    val authMode: String = "none",
    val tokenRef: String = "",
    val timeoutSeconds: Int = 600,
    val headers: Map<String, String> = emptyMap(),
    val isDefault: Boolean = false,
) {
    fun normalizedUrl(): String = baseUrl.trim().trimEnd('/')

    fun isValid(): Boolean {
        val url = normalizedUrl()
        if (name.isBlank() || url.isBlank()) return false
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        if (url.any { it.isWhitespace() }) return false
        if (authMode !in setOf("none", "bearer")) return false
        if (authMode == "bearer" && tokenRef.isBlank()) return false
        if (timeoutSeconds !in 1..3600) return false
        val headerName = Regex("^[A-Za-z0-9-]+$")
        return headers.all { (key, value) ->
            headerName.matches(key) && !value.contains('\r') && !value.contains('\n')
        }
    }

    /** Safe view for the UI and logs: no token value, only its reference. */
    fun publicView(): Map<String, Any?> = mapOf(
        "id" to id,
        "name" to name,
        "base_url" to normalizedUrl(),
        "auth_mode" to authMode,
        "token_ref" to tokenRef,
        "timeout_seconds" to timeoutSeconds,
        "header_names" to headers.keys.sorted(),
        "is_default" to isDefault,
    )

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("base_url", normalizedUrl())
        .put("auth_mode", authMode).put("token_ref", tokenRef)
        .put("timeout_seconds", timeoutSeconds).put("is_default", isDefault)
        .put("headers", JSONObject(headers as Map<*, *>))

    companion object {
        fun fromJson(o: JSONObject): EndpointProfile? {
            val name = o.optString("name")
            val url = o.optString("base_url")
            if (name.isBlank() || url.isBlank()) return null
            val headers = mutableMapOf<String, String>()
            o.optJSONObject("headers")?.let { h ->
                h.keys().forEach { k -> headers[k] = h.optString(k) }
            }
            return EndpointProfile(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = name,
                baseUrl = url,
                authMode = o.optString("auth_mode", "none"),
                tokenRef = o.optString("token_ref"),
                timeoutSeconds = o.optInt("timeout_seconds", 600),
                headers = headers,
                isDefault = o.optBoolean("is_default", false),
            )
        }
    }
}

object EndpointProfiles {
    fun decode(raw: String?): List<EndpointProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { EndpointProfile.fromJson(it) }
            }
        }.getOrDefault(emptyList())
    }

    fun encode(profiles: List<EndpointProfile>): String {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    /** Insert or replace by id, keeping at most one default. */
    fun upsert(profiles: List<EndpointProfile>, profile: EndpointProfile): List<EndpointProfile> {
        val cleaned = if (profile.isDefault) {
            profiles.map { if (it.id == profile.id) it else it.copy(isDefault = false) }
        } else profiles
        val index = cleaned.indexOfFirst { it.id == profile.id }
        val merged = if (index >= 0) {
            cleaned.toMutableList().also { it[index] = profile }
        } else {
            (cleaned + profile).toMutableList()
        }
        if (merged.size == 1) merged[0] = merged[0].copy(isDefault = true)
        if (merged.none { it.isDefault }) {
            merged[0] = merged[0].copy(isDefault = true)
        }
        return merged
    }

    fun remove(profiles: List<EndpointProfile>, id: String): List<EndpointProfile> {
        val removedDefault = profiles.firstOrNull { it.id == id }?.isDefault == true
        val remaining = profiles.filterNot { it.id == id }
        if (remaining.isEmpty()) return remaining
        return if (removedDefault) listOf(remaining.first().copy(isDefault = true)) + remaining.drop(1)
        else remaining
    }

    /** Selected profile, or the default, or the first one. */
    fun active(profiles: List<EndpointProfile>, activeId: String): EndpointProfile? =
        profiles.firstOrNull { it.id == activeId }
            ?: profiles.firstOrNull { it.isDefault }
            ?: profiles.firstOrNull()
}
