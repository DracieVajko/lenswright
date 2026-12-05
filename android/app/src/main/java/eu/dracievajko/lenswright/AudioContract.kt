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

object DeleteSourceGuard {
    fun shouldDelete(requested: Boolean, outputs: List<String>, jobState: String): Boolean =
        requested && jobState == "done" && outputs.isNotEmpty() && outputs.all { it.isNotBlank() }
}

object RecordingQuality {
    fun preset(name: String): Pair<Int, Int> = when (name.lowercase()) {
        "spare" -> 64_000 to 22_050
        "high" -> 192_000 to 48_000
        else -> 128_000 to 44_100
    }
}
