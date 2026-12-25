package eu.dracievajko.lenswright

import org.json.JSONArray
import org.json.JSONObject

data class VoiceProfile(
    val id: String,
    val name: String,
    val language: String,
    /** cloned | preset | random */
    val source: String,
    val referenceFile: String,
    val consent: Boolean,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun isValid(): Boolean {
        if (!id.matches(Regex("^[A-Za-z0-9._-]{1,64}$"))) return false
        if (name.isBlank() || language.isBlank()) return false
        if (source !in setOf("cloned", "preset", "random")) return false
        if (referenceFile.contains("..") || referenceFile.contains('\\') ||
            referenceFile.contains('/')) return false
        if (source == "cloned" && (!consent || referenceFile.isBlank())) return false
        return true
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("language", language)
        .put("source", source).put("reference_file", referenceFile)
        .put("consent", consent).put("created_at", createdAt)
}

data class EmotionPreset(val id: String, val label: String, val applies: String)

/**
 * Voice profiles and emotion presets. Reference audio is local user data and
 * is never logged or exported. Cloning needs the ZipVoice model; without it
 * the API answers honestly instead of returning fixed-voice audio.
 */
object VoiceProfiles {
    val emotions = listOf(
        EmotionPreset("neutral", "Neutral", "backend"),
        EmotionPreset("warm", "Warm", "speed_pitch"),
        EmotionPreset("cheerful", "Cheerful", "speed_pitch"),
        EmotionPreset("calm", "Calm", "speed_pitch"),
        EmotionPreset("serious", "Serious", "speed_pitch"),
        EmotionPreset("sad", "Sad", "speed_pitch"),
        EmotionPreset("angry", "Angry", "speed_pitch"),
        EmotionPreset("whisper", "Whisper", "unsupported"),
    )

    /** Speech-rate multiplier of an emotion preset; 1 when it has none. */
    fun speedFactor(emotion: String): Float = when (emotion.trim().lowercase()) {
        "warm" -> 0.96f
        "cheerful" -> 1.10f
        "calm" -> 0.90f
        "serious" -> 0.95f
        "sad" -> 0.86f
        "angry" -> 1.12f
        else -> 1.0f
    }

    /** Pitch multiplier of an emotion preset (system voice only). */
    fun pitchFactor(emotion: String): Float = when (emotion.trim().lowercase()) {
        "warm" -> 0.97f
        "cheerful" -> 1.08f
        "calm" -> 0.93f
        "serious" -> 0.93f
        "sad" -> 0.88f
        "angry" -> 1.06f
        else -> 1.0f
    }

    /** Whether the requested emotion changes the speech; false for unknown ones. */
    fun isApplied(emotion: String): Boolean {
        val wanted = emotion.trim().lowercase()
        return emotions.any { it.id == wanted && it.applies != "unsupported" }
    }

    fun valid(name: String, language: String, consent: Boolean): Boolean =
        name.isNotBlank() && language.isNotBlank() && consent

    fun decode(raw: String?): List<VoiceProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { o ->
                    VoiceProfile(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        language = o.optString("language"),
                        source = o.optString("source", "cloned"),
                        referenceFile = o.optString("reference_file"),
                        consent = o.optBoolean("consent", false),
                        createdAt = o.optLong("created_at"),
                    ).takeIf { it.isValid() }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encode(profiles: List<VoiceProfile>): String {
        val arr = JSONArray()
        profiles.filter { it.isValid() }.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun emotion(id: String): EmotionPreset? = emotions.firstOrNull { it.id == id }
}
