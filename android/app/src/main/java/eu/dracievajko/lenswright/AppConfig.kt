package eu.dracievajko.lenswright

/**
 * Runtime configuration for the app.
 *
 * The app runs locally by default (offline, lightweight models only).
 * Optionally it can connect to a PC server (local or Tailscale) for
 * heavy features (FLUX restoration, large models, etc.).
 */
object AppConfig {
    @Volatile var serverPort: Int = 8101

    /** "auto" | "cpu" | "gpu" — selects ONNX execution providers.
     *  "gpu" uses NNAPI, which is deprecated in Android 15; prefer "auto". */
    @Volatile var acceleration: String = "auto"

    /** Optional bearer token for LAN access. Empty disables auth (default). */
    @Volatile var authToken: String = ""

    /** Connection mode: "local" (offline), "remote" (forward to PC), "auto" (try local, fall back to PC). */
    @Volatile var connectionMode: String = "local"

    /** PC server URL when in remote/auto mode (e.g. "http://your-pc:8101" or "http://100.x.y.z:8101" for Tailscale). */
    @Volatile var remoteHost: String = ""

    /** Device role: "server" (hosts API, others connect), "client" (connects to remote server),
     *  "slave" (follows another device's commands), "acceptor" (accepts incoming connections).
     *  Default "server" means this device runs its own embedded API server. */
    @Volatile var deviceRole: String = "server"

    /** Named endpoint profiles as JSON; see [EndpointProfiles]. */
    @Volatile var endpointProfilesJson: String = ""

    /** Selected endpoint profile id (empty = default/first). */
    @Volatile var activeEndpointId: String = ""

    /** Comma-separated browser origins allowed to call the API. Empty = deny. */
    @Volatile var corsOrigins: String = ""

    /** Selected profile URL, or the legacy remote host when no profile exists. */
    fun activeBaseUrl(): String {
        val profiles = EndpointProfiles.decode(endpointProfilesJson)
        val active = EndpointProfiles.active(profiles, activeEndpointId)
        return active?.normalizedUrl() ?: remoteHost.trim().trimEnd('/')
    }

    /** LLM provider for post-processing: "gemma" (on-device), "gemini" (Gemini Nano),
     *  "openai", "mistral", "custom" (OpenAI-compatible), "pc" (forward to PC server). */
    @Volatile var llmProvider: String = "none"

    /** Base URL for the LLM provider (OpenAI-compatible). Empty = provider default. */
    @Volatile var llmBaseUrl: String = ""

    /** API key for the LLM provider (not needed for Ollama/LM Studio). */
    @Volatile var llmApiKey: String = ""

    /** Model name for the LLM provider. */
    @Volatile var llmModel: String = ""

    /** Maximum context window in tokens for the on-device Gemma model.
     *  Used to size chunks: chunkSize = (maxContextTokens - outputReserve - promptOverhead) * 4 chars. */
    @Volatile var llmMaxContextTokens: Int = 4096

    /** Output token reserve for chunking. */
    @Volatile var llmOutputReserve: Int = 1024

    /** HuggingFace token for gated downloads (e.g. FLUX.1 dev, Cohere Transcribe).
     *  Empty = anonymous downloads only. Stored in SharedPreferences (private). */
    @Volatile var hfToken: String = ""
}
