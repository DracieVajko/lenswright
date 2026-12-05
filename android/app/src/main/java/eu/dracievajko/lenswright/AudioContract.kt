package eu.dracievajko.lenswright

/** Pure transcription/recording contract helpers shared by UI and server. */
object AudioOutputResolver {
    fun resolve(outputFormat: String, responseFormat: String): List<String> {
        val out = outputFormat.lowercase().ifBlank { "txt" }
        val response = responseFormat.lowercase().ifBlank { "json" }
        return when (out) {
            "both" -> listOf("txt", "srt")
            "txt" -> when (response) {
                "srt", "vtt", "md" -> listOf(response)
                "json", "verbose_json" -> listOf("json")
                else -> listOf("txt")
            }
            "verbose_json" -> listOf("json")
            else -> listOf(out)
        }
    }
}

object OutputChoices {
    val labels = listOf(
        "Transcript + subtitles" to "both",
        "Transcript (.txt)" to "txt",
        "Transcript (.md)" to "md",
        "Subtitles (.srt)" to "srt",
        "Subtitles (.vtt)" to "vtt",
        "JSON" to "json",
        "JSON + segments" to "verbose_json",
    )

    fun value(label: String): String =
        labels.firstOrNull { it.first == label }?.second ?: label
}

object WhisperModelAlias {
    fun toAsset(requested: String): String = when (requested.trim().lowercase()) {
        "whisper-1", "turbo", "large-v3-turbo" -> "whisper-large-v3-turbo"
        "large", "large-v3" -> "whisper-large-v3"
        "tiny" -> "whisper-tiny"
        "base" -> "whisper-base"
        "small" -> "whisper-small"
        "medium" -> "whisper-medium"
        else -> requested
    }
}

object DeleteSourceGuard {
    fun shouldDelete(requested: Boolean, outputs: List<String>, jobState: String): Boolean =
        requested && jobState == "done" && outputs.isNotEmpty() && outputs.all { it.isNotBlank() }
}

object RecordingQuality {
    val labels = listOf(
        "Spare (64 kbps / 22.05 kHz)" to "spare",
        "Standard (128 kbps / 44.1 kHz)" to "standard",
        "High (192 kbps / 48 kHz)" to "high",
    )

    fun value(label: String): String =
        labels.firstOrNull { it.first == label }?.second ?: "standard"

    fun preset(name: String): Pair<Int, Int> = when (name.lowercase()) {
        "spare" -> 64_000 to 22_050
        "high" -> 192_000 to 48_000
        else -> 128_000 to 44_100
    }
}
