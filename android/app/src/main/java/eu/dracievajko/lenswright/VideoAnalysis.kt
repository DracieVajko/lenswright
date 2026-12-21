package eu.dracievajko.lenswright

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Pure helpers for the video -> transcript + on-screen OCR pipeline.
 *
 * Kept free of Android and native types so JVM unit tests can exercise option
 * parsing, transcript parsing, timeline merging and output rendering. The
 * Android orchestration lives in [VideoAnalyzer].
 */
data class VideoOptions(
    val mode: String = "transcript+ocr",
    val order: String = "asr_first",
    val asrModel: String = "turbo",
    val language: String = "sk",
    val ocrModel: String = "",
    val sceneThreshold: Double = 0.30,
    val maxFps: Double = 0.5,
    val dedupe: Boolean = true,
    val dedupeThreshold: Int = 6,
    val ocrMinChars: Int = 3,
    val ocrMaxSide: Int = 960,
    val ocrMaxTokens: Int = 512,
    val outputs: List<String> = DEFAULT_OUTPUTS,
    val maxFrames: Int = 2000,
) {
    companion object {
        val VALID_MODES = setOf("transcript", "ocr", "transcript+ocr")
        val VALID_ORDERS = setOf("asr_first", "ocr_first", "parallel")
        val DEFAULT_OUTPUTS = listOf(
            "json", "srt", "txt", "md", "ocr_srt", "ocr_md", "ocr_txt", "frames_zip"
        )

        fun parse(raw: Map<String, String>): VideoOptions {
            var mode = raw["mode"]?.trim()?.lowercase().orEmpty().ifEmpty { "transcript+ocr" }
            if (mode == "both") mode = "transcript+ocr"
            require(mode in VALID_MODES) { "mode must be one of ${VALID_MODES.joinToString()}" }
            val order = raw["order"]?.trim()?.lowercase().orEmpty().ifEmpty { "asr_first" }
            require(order in VALID_ORDERS) { "order must be one of ${VALID_ORDERS.joinToString()}" }
            val threshold = raw["scene_threshold"]?.toDoubleOrNull()
                ?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.30
            val maxFps = raw["max_fps"]?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it > 0.0 }?.coerceIn(0.001, 30.0) ?: 0.5
            val minChars = raw["ocr_min_chars"]?.toIntOrNull()?.coerceAtLeast(0) ?: 3
            val maxSide = raw["ocr_max_side"]?.toIntOrNull()?.coerceAtLeast(0) ?: 960
            val maxTokens = raw["ocr_max_tokens"]?.toIntOrNull()?.coerceAtLeast(32) ?: 512
            val dedupeThreshold = raw["dedupe_threshold"]?.toIntOrNull()?.coerceIn(0, 64) ?: 6
            val maxFrames = raw["max_frames"]?.toIntOrNull()?.coerceAtLeast(1) ?: 2000
            val rawOutputs = raw["outputs"] ?: raw["output"]
            val outputs = parseOutputs(rawOutputs)
            return VideoOptions(
                mode = mode,
                order = order,
                asrModel = raw["asr_model"]?.trim().orEmpty().ifEmpty { "turbo" },
                language = raw["language"]?.trim().orEmpty(),
                ocrModel = raw["ocr_model"]?.trim().orEmpty(),
                sceneThreshold = threshold,
                maxFps = maxFps,
                dedupe = parseBool(raw["dedupe"], true),
                dedupeThreshold = dedupeThreshold,
                ocrMinChars = minChars,
                ocrMaxSide = maxSide,
                ocrMaxTokens = maxTokens,
                outputs = outputs,
                maxFrames = maxFrames,
            )
        }

        private fun parseBool(value: String?, default: Boolean): Boolean {
            if (value.isNullOrBlank()) return default
            return value.trim().lowercase() !in setOf("0", "false", "no", "off", "none")
        }

        private fun parseOutputs(value: String?): List<String> {
            if (value.isNullOrBlank()) return DEFAULT_OUTPUTS
            val text = value.trim()
            val parts = if (text.startsWith("[")) {
                runCatching {
                    val arr = JSONArray(text)
                    (0 until arr.length()).map { arr.optString(it) }
                }.getOrElse { text.trim('[', ']').split(',') }
            } else {
                text.split(',', ' ', '\n', '\t')
            }
            val clean = parts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            return clean.ifEmpty { DEFAULT_OUTPUTS }
        }
    }
}

data class VideoSpeechSegment(val start: Double, val end: Double, val text: String)
data class VideoOcrFrame(val time: Double, val text: String, val model: String = "")
data class VideoMergedEntry(
    val start: Double,
    val end: Double,
    val speech: String,
    val onScreen: List<String>,
    val source: String,
)

object VideoAnalysis {
    fun safeName(name: String): String {
        val stem = File(name).nameWithoutExtension.ifBlank { "video" }
        val normalized = java.text.Normalizer.normalize(stem, java.text.Normalizer.Form.NFKD)
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_', '.', '-')
        return normalized.take(80).ifEmpty { "video" }
    }

    fun normalizeSegments(raw: List<VideoSpeechSegment>): List<VideoSpeechSegment> =
        raw.filter { it.text.isNotBlank() }
            .map {
                val start = it.start.coerceAtLeast(0.0)
                VideoSpeechSegment(round3(start), round3(maxOf(start, it.end)), it.text.trim())
            }
            .sortedBy { it.start }

    fun parseTranscript(content: String, filename: String = ""): List<VideoSpeechSegment> {
        val trimmed = content.trimStart()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val parsed = runCatching { parseJsonTranscript(trimmed) }.getOrNull()
            if (!parsed.isNullOrEmpty()) return normalizeSegments(parsed)
        }
        val srt = Regex(
            "(?m)^\\s*(\\d+)\\s*\\n\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{3})\\s*-->\\s*" +
                "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{3})\\s*\\n(.*?)(?=\\n\\s*\\n|\\z)",
            RegexOption.DOT_MATCHES_ALL,
        )
        val out = ArrayList<VideoSpeechSegment>()
        for (m in srt.findAll(content)) {
            val g = m.groupValues
            val start = g[2].toInt() * 3600 + g[3].toInt() * 60 + g[4].toInt() + g[5].toInt() / 1000.0
            val end = g[6].toInt() * 3600 + g[7].toInt() * 60 + g[8].toInt() + g[9].toInt() / 1000.0
            val body = g[10].trim()
            if (body.isNotEmpty()) out.add(VideoSpeechSegment(round3(start), round3(end), body))
        }
        if (out.isNotEmpty()) return out
        if (filename.lowercase().endsWith(".txt") && content.isNotBlank()) {
            return listOf(VideoSpeechSegment(0.0, 0.0, content.trim()))
        }
        return emptyList()
    }

    private fun parseJsonTranscript(text: String): List<VideoSpeechSegment> {
        val segs = ArrayList<VideoSpeechSegment>()
        fun addArray(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val output = o.optJSONObject("output")
                val body = o.optString("text").ifBlank { o.optString("speech") }
                    .ifBlank { output?.optString("text").orEmpty() }
                    .ifBlank { output?.optString("speech").orEmpty() }
                if (body.isBlank()) continue
                val start = o.optDouble("start", 0.0).let { if (it.isFinite()) it else 0.0 }
                val end = o.optDouble("end", start).let { if (it.isFinite()) it else start }
                segs.add(VideoSpeechSegment(round3(start.coerceAtLeast(0.0)),
                    round3(maxOf(start, end)), body.trim()))
            }
        }
        if (text.startsWith("[")) {
            addArray(JSONArray(text))
        } else {
            val root = JSONObject(text)
            val arr = root.optJSONArray("speech_segments")
                ?: root.optJSONArray("segments")
            if (arr != null) {
                addArray(arr)
            } else if (root.optString("text").isNotBlank()) {
                segs.add(VideoSpeechSegment(0.0,
                    root.optDouble("duration", 0.0).let { if (it.isFinite()) it else 0.0 },
                    root.optString("text").trim()))
            }
        }
        return segs
    }

    fun mergeTimeline(
        segments: List<VideoSpeechSegment>,
        ocrFrames: List<VideoOcrFrame>,
        duration: Double,
        gapTolerance: Double = 1.5,
    ): List<VideoMergedEntry> {
        val segs = normalizeSegments(segments)
        val frames = ocrFrames.filter { it.text.isNotBlank() }.sortedBy { it.time }
        val assigned = Array(segs.size) { ArrayList<String>() }
        val standalone = ArrayList<Pair<Double, String>>()
        for (frame in frames) {
            val t = frame.time
            var bestIdx = -1
            var bestDist = Double.POSITIVE_INFINITY
            for ((i, seg) in segs.withIndex()) {
                if (t >= seg.start && t <= seg.end) {
                    bestIdx = i
                    bestDist = 0.0
                    break
                }
                val dist = minOf(kotlin.math.abs(t - seg.start), kotlin.math.abs(t - seg.end))
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = i
                }
            }
            if (bestIdx >= 0 && bestDist <= gapTolerance) {
                val bucket = assigned[bestIdx]
                if (bucket.isEmpty() || bucket.last() != frame.text) bucket.add(frame.text)
            } else {
                standalone.add(t to frame.text)
            }
        }
        val entries = ArrayList<VideoMergedEntry>()
        for ((i, seg) in segs.withIndex()) {
            entries.add(VideoMergedEntry(seg.start, seg.end, seg.text,
                assigned[i].toList(), "asr"))
        }
        for ((i, item) in standalone.withIndex()) {
            val start = item.first
            val end = if (i + 1 < standalone.size) {
                minOf(standalone[i + 1].first, start + 5.0)
            } else {
                if (duration > start) minOf(duration, start + 5.0) else start + 5.0
            }.let { if (it <= start) start + 1.0 else it }
            entries.add(VideoMergedEntry(round3(start), round3(end), "",
                listOf(item.second), "ocr"))
        }
        return entries.sortedWith(compareBy<VideoMergedEntry> { it.start }.thenBy { it.end })
    }

    fun cleanOcrText(text: String): String {
        val repeat = Regex("(.)\\1{11,}", RegexOption.DOT_MATCHES_ALL)
        val out = ArrayList<String>()
        for (raw in text.replace('\u0000', ' ').split('\n')) {
            val line = repeat.replace(raw) { m -> m.groupValues[1].repeat(3) }.trimEnd()
            if (line.isBlank()) {
                if (out.isNotEmpty() && out.last().isNotEmpty()) out.add("")
                continue
            }
            out.add(line)
        }
        while (out.isNotEmpty() && out.last().isEmpty()) out.removeAt(out.size - 1)
        return out.joinToString("\n").trim()
    }

    fun dhash64(pixels: IntArray, width: Int, height: Int): Long {
        if (width <= 0 || height <= 0 || pixels.isEmpty()) return 0L
        val gray = grayPixels(pixels, width, height)
        val sample = Array(8) { IntArray(9) }
        for (sy in 0 until 8) {
            val y0 = sy * height / 8
            val y1 = maxOf(y0 + 1, (sy + 1) * height / 8)
            for (sx in 0 until 9) {
                val x0 = sx * width / 9
                val x1 = maxOf(x0 + 1, (sx + 1) * width / 9)
                var sum = 0L
                var count = 0
                for (y in y0 until minOf(y1, height)) {
                    for (x in x0 until minOf(x1, width)) {
                        sum += gray[y * width + x]
                        count++
                    }
                }
                sample[sy][sx] = if (count > 0) (sum / count).toInt() else 0
            }
        }
        var bits = 0L
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                bits = (bits shl 1) or if (sample[y][x + 1] > sample[y][x]) 1L else 0L
            }
        }
        return bits
    }

    fun edgeMap(pixels: IntArray, width: Int, height: Int): ByteArray {
        val gray = grayPixels(pixels, width, height)
        val edges = ByteArray(width * height)
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val gx = kotlin.math.abs(gray[y * width + x + 1] - gray[y * width + x - 1])
                val gy = kotlin.math.abs(gray[(y + 1) * width + x] - gray[(y - 1) * width + x])
                edges[y * width + x] = (gx + gy).coerceAtMost(255).toByte()
            }
        }
        return edges
    }

    fun localEdgeChange(
        previous: ByteArray,
        current: ByteArray,
        width: Int,
        height: Int,
        gridW: Int = 8,
        gridH: Int = 4,
        pixelThreshold: Int = 35,
    ): Double {
        if (previous.size != current.size || width <= 0 || height <= 0) return 1.0
        val grid = Array(gridH) { IntArray(gridW) }
        val totals = Array(gridH) { IntArray(gridW) }
        for (y in 0 until height) {
            val gy = (y * gridH / height).coerceIn(0, gridH - 1)
            for (x in 0 until width) {
                val gx = (x * gridW / width).coerceIn(0, gridW - 1)
                totals[gy][gx]++
                val a = previous[y * width + x].toInt() and 0xFF
                val b = current[y * width + x].toInt() and 0xFF
                if (kotlin.math.abs(a - b) > pixelThreshold) grid[gy][gx]++
            }
        }
        var maxFraction = 0.0
        for (gy in 0 until gridH) for (gx in 0 until gridW) {
            val total = totals[gy][gx]
            if (total > 0) maxFraction = maxOf(maxFraction, grid[gy][gx].toDouble() / total)
        }
        return maxFraction
    }

    private fun grayPixels(pixels: IntArray, width: Int, height: Int): IntArray {
        val gray = IntArray(width * height)
        for (i in gray.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            gray[i] = (r * 299 + g * 587 + b * 114) / 1000
        }
        return gray
    }

    fun srtTime(seconds: Double): String {
        val ms = Math.round(seconds.coerceAtLeast(0.0) * 1000.0)
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1000
        val r = ms % 1000
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, r)
    }

    fun clock(seconds: Double): String {
        val ms = Math.round(seconds.coerceAtLeast(0.0) * 1000.0)
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1000
        val r = ms % 1000
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", h, m, s, r)
    }

    fun makeSrt(entries: List<Triple<Double, Double, String>>): String {
        val sb = StringBuilder()
        var index = 1
        for ((start, end0, text) in entries) {
            if (text.isBlank()) continue
            val end = if (end0 < start) start else end0
            sb.append(index++).append('\n')
            sb.append(srtTime(start)).append(" --> ").append(srtTime(end)).append('\n')
            sb.append(text.trim()).append("\n\n")
        }
        return sb.toString()
    }

    fun renderTranscriptMd(name: String, duration: Double, language: String,
                           asrModel: String, reused: Boolean,
                           segments: List<VideoSpeechSegment>): String {
        val sb = StringBuilder()
        sb.append("# Transcript — ").append(name).append("\n\n")
        sb.append("- Duration: ").append(String.format(Locale.US, "%.1f", duration)).append("s\n")
        sb.append("- Language: ").append(language.ifBlank { "auto" }).append('\n')
        sb.append("- ASR model: ").append(asrModel)
        if (reused) sb.append(" (reused transcript)")
        sb.append('\n')
        sb.append("- Speech segments: ").append(segments.size).append("\n\n")
        for (seg in segments) {
            sb.append("## [").append(clock(seg.start)).append(" – ").append(clock(seg.end)).append("]\n\n")
            sb.append(seg.text).append("\n\n")
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun renderScreenMd(name: String, duration: Double, ocrModel: String,
                       frames: List<VideoOcrFrame>): String {
        val sb = StringBuilder()
        sb.append("# On-screen text — ").append(name).append("\n\n")
        sb.append("- Duration: ").append(String.format(Locale.US, "%.1f", duration)).append("s\n")
        sb.append("- OCR model: ").append(ocrModel.ifBlank { "(none)" }).append('\n')
        sb.append("- OCR frames: ").append(frames.size).append("\n\n")
        for (frame in frames) {
            sb.append("## [").append(clock(frame.time)).append("]\n\n")
            sb.append(frame.text).append("\n\n")
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun renderMergedMd(
        name: String, duration: Double, mode: String, order: String,
        asrModel: String, reused: Boolean, ocrModel: String,
        speechCount: Int, ocrCount: Int, keptFrames: Int,
        warnings: List<String>, entries: List<VideoMergedEntry>,
    ): String {
        val sb = StringBuilder()
        sb.append("# ").append(name).append("\n\n")
        sb.append("- Duration: ").append(String.format(Locale.US, "%.1f", duration)).append("s\n")
        sb.append("- Mode: ").append(mode).append('\n')
        sb.append("- Order: ").append(order).append('\n')
        sb.append("- ASR model: ").append(asrModel)
        if (reused) sb.append(" (reused transcript)")
        sb.append('\n')
        sb.append("- OCR model: ").append(ocrModel.ifBlank { "(none)" }).append('\n')
        sb.append("- Speech segments: ").append(speechCount).append('\n')
        sb.append("- OCR frames: ").append(ocrCount).append('\n')
        sb.append("- Unique frames kept: ").append(keptFrames).append('\n')
        if (warnings.isNotEmpty()) sb.append("- Warnings: ").append(warnings.joinToString("; ")).append('\n')
        sb.append('\n')
        for (entry in entries) {
            sb.append("## ").append(clock(entry.start)).append(" – ").append(clock(entry.end)).append("\n")
            if (entry.speech.isNotBlank()) {
                sb.append("\n**Speech:** ").append(entry.speech).append('\n')
            }
            if (entry.onScreen.isNotEmpty()) {
                sb.append("\n**On screen:**\n")
                for (line in entry.onScreen) {
                    val block = line.trim().split('\n')
                    if (block.size == 1) {
                        sb.append("- ").append(block[0]).append('\n')
                    } else {
                        sb.append("-\n")
                        block.forEach { sb.append("  ").append(it).append('\n') }
                    }
                }
            }
            sb.append('\n')
        }
        return sb.toString().trimEnd() + "\n"
    }

    private fun round3(value: Double): Double = Math.round(value * 1000.0) / 1000.0
}
