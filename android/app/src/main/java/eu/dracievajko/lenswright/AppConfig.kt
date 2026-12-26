package eu.dracievajko.lenswright

import android.content.Context
import android.content.SharedPreferences
import java.net.URI

/**
 * Runtime configuration for the app.
 *
 * The values live in the private `settings` preferences and are loaded once
 * per process by [LenswrightApp], so a server started by a reboot, by
 * WorkManager or by the watchdog uses the same token, mode and origins as one
 * started from the screen.
 */
object AppConfig {
    const val PREFS = "settings"
    private const val KEY_VERSION = "settings_version"
    const val KEY_ACCELERATION = "acceleration"
    const val KEY_AUTH_TOKEN = "auth_token"
    /** Followed by the profile id. */
    const val KEY_PC_TOKEN = "pc_token_"
    const val KEY_CONNECTION_MODE = "connection_mode"
    private const val KEY_REMOTE_HOST = "remote_host"
    const val KEY_PROFILES = "endpoint_profiles"
    const val KEY_ACTIVE_PROFILE = "active_endpoint"
    const val KEY_CORS = "cors_origins"
    const val KEY_LLM_PROVIDER = "llm_provider"
    const val KEY_LLM_BASE_URL = "llm_base_url"
    const val KEY_LLM_API_KEY = "llm_api_key"
    const val KEY_LLM_MODEL = "llm_model"
    const val KEY_LLM_CONTEXT = "llm_max_context"
    const val KEY_LLM_RESERVE = "llm_output_reserve"
    const val KEY_HF_TOKEN = "hf_token"

    /** Shortest access token the settings screen accepts. */
    const val MIN_TOKEN_LENGTH = 12

    /** "auto" | "cpu" | "gpu": selects ONNX execution providers.
     *  "gpu" uses NNAPI, which is deprecated in Android 15; prefer "auto". */
    @Volatile var acceleration: String = "auto"

    /** Bearer token that protects THIS phone's API. Empty keeps the server on loopback. */
    @Volatile var authToken: String = ""

    /** Bearer token sent to the PC server. Never the phone's own token. */
    @Volatile var pcToken: String = ""

    /** "local" (offline), "remote" (forward to PC), "auto" (PC first, then the phone). */
    @Volatile var connectionMode: String = "local"

    /** Named endpoint profiles as JSON; see [EndpointProfiles]. */
    @Volatile var endpointProfilesJson: String = ""

    /** Selected endpoint profile id (empty = default/first). */
    @Volatile var activeEndpointId: String = ""

    /** Comma-separated browser origins allowed to call the API. Empty = deny. */
    @Volatile var corsOrigins: String = ""

    /** Text provider used after a transcription; see [LlmProvider]. */
    @Volatile var llmProvider: String = LlmProvider.NONE.key
    @Volatile var llmBaseUrl: String = ""
    @Volatile var llmApiKey: String = ""
    @Volatile var llmModel: String = ""

    /** Context window of the provider's model, in tokens. Used to size chunks. */
    @Volatile var llmMaxContextTokens: Int = 4096

    /** Tokens kept free for the answer. */
    @Volatile var llmOutputReserve: Int = 1024

    /** Hugging Face token for gated downloads. Sent only to huggingface.co over HTTPS. */
    @Volatile var hfToken: String = ""

    fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context) = load(prefs(ctx))

    fun load(p: SharedPreferences) {
        fun s(key: String, default: String = "") = p.getString(key, default) ?: default
        migrate(p)
        acceleration = s(KEY_ACCELERATION, "auto")
        authToken = s(KEY_AUTH_TOKEN)
        connectionMode = s(KEY_CONNECTION_MODE, "local")
        endpointProfilesJson = s(KEY_PROFILES)
        activeEndpointId = s(KEY_ACTIVE_PROFILE)
        pcToken = readPcToken(p)
        corsOrigins = s(KEY_CORS)
        llmProvider = LlmProvider.fromKey(s(KEY_LLM_PROVIDER)).key
        llmBaseUrl = s(KEY_LLM_BASE_URL)
        llmApiKey = s(KEY_LLM_API_KEY)
        llmModel = s(KEY_LLM_MODEL)
        llmMaxContextTokens = p.getInt(KEY_LLM_CONTEXT, 4096)
        llmOutputReserve = p.getInt(KEY_LLM_RESERVE, 1024)
        hfToken = s(KEY_HF_TOKEN)
    }

    /**
     * Until 0.9.2 there was one plain PC address next to the profiles, and one
     * token protected the phone and was also sent to the PC. The address
     * becomes a profile and existing PC setups keep their token.
     */
    private fun migrate(p: SharedPreferences) {
        if (p.getInt(KEY_VERSION, 0) >= 1) return
        val edit = p.edit().putInt(KEY_VERSION, 1)
        val host = p.getString(KEY_REMOTE_HOST, "").orEmpty().trim()
        var profiles = EndpointProfiles.decode(p.getString(KEY_PROFILES, ""))
        if (profiles.isEmpty() && host.isNotBlank()) {
            val profile = EndpointProfile(name = "PC", baseUrl = host, isDefault = true)
            if (profile.isValid()) {
                profiles = listOf(profile)
                edit.putString(KEY_PROFILES, EndpointProfiles.encode(profiles))
                    .putString(KEY_ACTIVE_PROFILE, profile.id)
            }
        }
        val active = EndpointProfiles.active(profiles, p.getString(KEY_ACTIVE_PROFILE, "").orEmpty())
        val token = p.getString(KEY_AUTH_TOKEN, "").orEmpty()
        val usesPc = p.getString(KEY_CONNECTION_MODE, "local") != "local"
        if (active != null && usesPc && token.isNotBlank()) edit.putString(KEY_PC_TOKEN + active.id, token)
        edit.remove(KEY_REMOTE_HOST).remove("device_role").apply()
    }

    private fun activeProfile(): EndpointProfile? =
        EndpointProfiles.active(EndpointProfiles.decode(endpointProfilesJson), activeEndpointId)

    /** URL of the selected PC, or empty. */
    fun activeBaseUrl(): String = activeProfile()?.normalizedUrl().orEmpty()

    /** Each PC has its own token, so switching PCs never shows one PC the token of another. */
    private fun readPcToken(p: SharedPreferences): String =
        activeProfile()?.let { p.getString(KEY_PC_TOKEN + it.id, "") }.orEmpty()

    fun savePcToken(p: SharedPreferences, token: String) {
        val id = activeProfile()?.id ?: return
        p.edit().putString(KEY_PC_TOKEN + id, token).apply()
        pcToken = token
    }

    fun selectProfile(p: SharedPreferences, id: String) {
        activeEndpointId = id
        p.edit().putString(KEY_ACTIVE_PROFILE, id).apply()
        pcToken = readPcToken(p)
    }

    fun saveProfile(p: SharedPreferences, profile: EndpointProfile) {
        val before = EndpointProfiles.decode(endpointProfilesJson)
        val old = before.firstOrNull { it.id == profile.id }
        // A new address is a different machine as far as the token is concerned.
        if (old != null && origin(old.baseUrl) != origin(profile.baseUrl)) {
            p.edit().remove(KEY_PC_TOKEN + profile.id).apply()
        }
        storeProfiles(p, EndpointProfiles.upsert(before, profile))
        selectProfile(p, profile.id)
    }

    fun removeProfile(p: SharedPreferences, id: String) {
        val rest = EndpointProfiles.remove(EndpointProfiles.decode(endpointProfilesJson), id)
        p.edit().remove(KEY_PC_TOKEN + id).apply()
        storeProfiles(p, rest)
        selectProfile(p, EndpointProfiles.active(rest, "")?.id.orEmpty())
    }

    private fun storeProfiles(p: SharedPreferences, profiles: List<EndpointProfile>) {
        endpointProfilesJson = EndpointProfiles.encode(profiles)
        p.edit().putString(KEY_PROFILES, endpointProfilesJson).apply()
    }

    /**
     * Token for a request to [url]: the phone's own token for loopback, the PC
     * token for the configured PC, nothing for anybody else.
     */
    fun tokenFor(url: String): String {
        val target = origin(url) ?: return ""
        if (target.host in LOOPBACK) return authToken
        return if (target == origin(activeBaseUrl())) pcToken else ""
    }

    private data class Origin(val scheme: String, val host: String, val port: Int)

    private fun origin(url: String): Origin? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
        return Origin(scheme, host, port)
    }

    private val LOOPBACK = setOf("127.0.0.1", "localhost", "[::1]")
}

/** Where transcripts can be sent for clean-up. [NONE] never makes a request. */
enum class LlmProvider(val key: String, val defaultBaseUrl: String) {
    NONE("none", ""),
    OPENAI("openai", "https://api.openai.com/v1"),
    MISTRAL("mistral", "https://api.mistral.ai/v1"),
    CUSTOM("custom", "");

    companion object {
        /** Unknown and retired keys ("gemma", "gemini", "pc") never worked: treat as off. */
        fun fromKey(key: String?): LlmProvider = entries.firstOrNull { it.key == key } ?: NONE
    }
}
