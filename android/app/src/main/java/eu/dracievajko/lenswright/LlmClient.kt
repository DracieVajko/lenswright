package eu.dracievajko.lenswright

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Minimal OpenAI-compatible client for cleaning up transcripts with the
 * provider the user configured. Blocking: never call it on the main thread.
 */
object LlmClient {
    private const val TAG = "LlmClient"
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    /** Whether a provider is selected and has everything it needs. */
    fun isConfigured(): Boolean = endpoint() != null && AppConfig.llmModel.isNotBlank()

    /** Chat-completions URL of the selected provider, or null when it is off or incomplete. */
    fun endpoint(): String? {
        val provider = LlmProvider.fromKey(AppConfig.llmProvider)
        if (provider == LlmProvider.NONE) return null
        val base = AppConfig.llmBaseUrl.trim().ifBlank { provider.defaultBaseUrl }.trimEnd('/')
        if (!base.startsWith("https://") && !base.startsWith("http://")) return null
        return if (base.endsWith("/v1")) "$base/chat/completions" else "$base/v1/chat/completions"
    }

    /** Characters of input that fit next to the reserved answer (about 3 per token). */
    fun maxInputChars(): Int =
        ((AppConfig.llmMaxContextTokens - AppConfig.llmOutputReserve) * 3).coerceAtLeast(500)

    /** Generate a completion. Returns null when no provider is set or the call failed. */
    fun complete(prompt: String, systemPrompt: String = "", maxTokens: Int = AppConfig.llmOutputReserve): String? {
        val url = endpoint() ?: return null
        val model = AppConfig.llmModel.trim()
        if (model.isBlank()) return null
        val apiKey = AppConfig.llmApiKey.trim()

        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        messages.put(JSONObject().put("role", "user").put("content", prompt))

        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("max_tokens", maxTokens.coerceAtLeast(16))
            .put("temperature", 0.3)
            .toString()

        val reqBuilder = Request.Builder().url(url)
            .post(body.toRequestBody("application/json".toMediaType()))
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    // The provider's error body may repeat the prompt: log the code only.
                    Log.w(TAG, "HTTP ${resp.code}")
                    return null
                }
                JSONObject(resp.body!!.string())
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                    .trim()
                    .takeIf { it.isNotBlank() && !it.contains('\uFFFD') }
            }
        } catch (e: Exception) {
            Log.w(TAG, "complete failed: ${e.message}")
            null
        }
    }

    /** Split at sentence ends, then at spaces, so no chunk exceeds [limit] characters. */
    fun split(text: String, limit: Int = maxInputChars()): List<String> {
        val chunks = mutableListOf<String>()
        var remaining = text.trim()
        while (remaining.length > limit) {
            var cut = remaining.lastIndexOf(". ", limit - 1)
            if (cut < limit / 2) cut = remaining.lastIndexOf(" ", limit - 1)
            if (cut < limit / 2) cut = limit - 1
            chunks.add(remaining.substring(0, cut + 1).trim())
            remaining = remaining.substring(cut + 1).trim()
        }
        if (remaining.isNotEmpty()) chunks.add(remaining)
        return chunks
    }
}
