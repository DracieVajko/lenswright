package eu.dracievajko.lenswright

import android.content.Context

/** Persisted choices for the local chat engine. */
data class LocalLlmSettingsValues(
    val planner: LlmPrefs = LlmPrefs(),
    val sampling: LlmSampling = LlmSampling(),
)

object LocalLlmSettings {
    private const val FILE = "local_llm_settings"

    fun load(ctx: Context): LocalLlmSettingsValues {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return LocalLlmSettingsValues(
            planner = LlmPrefs(
                auto = p.getBoolean("auto", true),
                threads = p.getInt("threads", 0),
                context = p.getInt("context", 0),
                batch = p.getInt("batch", 0),
                lowMemory = p.getBoolean("low_memory", false),
                loadMode = LlmLoadMode.fromCode(p.getInt("load_mode", -1)),
                layerHints = p.getBoolean("layer_hints", false),
            ),
            sampling = LlmSampling(
                maxTokens = p.getInt("max_tokens", 1024).coerceIn(16, 8192),
                temperature = p.getFloat("temperature", 0.7f).toDouble().coerceIn(0.0, 2.0),
                topP = p.getFloat("top_p", 0.9f).toDouble().coerceIn(0.05, 1.0),
                topK = p.getInt("top_k", 40).coerceIn(0, 200),
                repeatPenalty = p.getFloat("repeat_penalty", 1.1f).toDouble().coerceIn(1.0, 2.0),
                repeatLastN = p.getInt("repeat_last_n", 64).coerceIn(0, 1024),
                thinking = p.getBoolean("thinking", true),
                systemPrompt = p.getString("system_prompt", LlmSampling().systemPrompt)
                    ?: LlmSampling().systemPrompt,
            ),
        )
    }

    fun save(ctx: Context, values: LocalLlmSettingsValues) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean("auto", values.planner.auto)
            .putInt("threads", values.planner.threads)
            .putInt("context", values.planner.context)
            .putInt("batch", values.planner.batch)
            .putBoolean("low_memory", values.planner.lowMemory)
            .putInt("load_mode", values.planner.loadMode.code)
            .putBoolean("layer_hints", values.planner.layerHints)
            .putInt("max_tokens", values.sampling.maxTokens)
            .putFloat("temperature", values.sampling.temperature.toFloat())
            .putFloat("top_p", values.sampling.topP.toFloat())
            .putInt("top_k", values.sampling.topK)
            .putFloat("repeat_penalty", values.sampling.repeatPenalty.toFloat())
            .putInt("repeat_last_n", values.sampling.repeatLastN)
            .putBoolean("thinking", values.sampling.thinking)
            .putString("system_prompt", values.sampling.systemPrompt)
            .apply()
    }
}
