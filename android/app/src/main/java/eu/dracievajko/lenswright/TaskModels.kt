package eu.dracievajko.lenswright

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/**
 * The operations a scheduled task can run. Every operation is local; a task
 * never silently forwards a file to a remote provider.
 */
object TaskKind {
    const val TRANSCRIBE = "transcribe"
    const val IMAGE = "image"
    const val UPSCALE = "upscale"
    const val COLORIZE = "colorize"
    const val OCR = "ocr"
    const val CAPTION = "caption"
    const val EDIT = "edit"
    const val SPEAK = "speak"

    /** Kinds that read a folder instead of generating from a prompt. */
    val folderKinds = setOf(TRANSCRIBE, UPSCALE, COLORIZE, OCR, CAPTION, EDIT)

    val all = listOf(TRANSCRIBE, IMAGE, EDIT, UPSCALE, COLORIZE, OCR, CAPTION, SPEAK)

    fun label(kind: String): String = when (kind) {
        TRANSCRIBE -> "Transcribe audio"
        IMAGE -> "Generate image"
        EDIT -> "Edit images (img2img)"
        UPSCALE -> "Upscale images"
        COLORIZE -> "Colorize photos"
        OCR -> "Read text (OCR)"
        CAPTION -> "Describe images (VLM)"
        SPEAK -> "Speak text (TTS)"
        else -> kind
    }

    /** Model kind in [ModelCatalog] that the task needs. */
    fun modelKind(kind: String): String = when (kind) {
        OCR -> "ocr"
        CAPTION -> "vlm"
        COLORIZE -> "colorize"
        UPSCALE -> "upscale"
        IMAGE, EDIT -> "image"
        else -> "audio"
    }

    fun needsFolder(kind: String): Boolean = kind in folderKinds

    /** System TTS runs without an installed model. */
    fun needsModel(kind: String): Boolean = kind != SPEAK
}

/**
 * A recurring on-device workflow. It can transcribe a folder, generate an
 * image from a prompt, or apply an image operation to every file in a folder.
 *
 * Optional fields were added after the first transcription-only release; the
 * defaults in [fromJson] keep those older tasks working unchanged.
 */
data class ScheduledTask(
    val id: String,
    val name: String,
    /** SAF tree URI with a persisted read grant; empty for prompt generation. */
    val folderUri: String,
    /** Human-readable folder name for the UI (the URI itself is unreadable). */
    val folderLabel: String,
    /** "interval" or "daily". */
    val scheduleType: String,
    val intervalMinutes: Int,
    val dailyHour: Int,
    val dailyMinute: Int,
    val modelId: String,
    val language: String,
    val deleteSource: Boolean,
    val enabled: Boolean,
    /** See [TaskKind]. Older tasks had no field and are transcriptions. */
    val kind: String = TaskKind.TRANSCRIBE,
    val prompt: String = "",
    val negativePrompt: String = "",
    /** Comma-separated style tags appended to [prompt]. */
    val styleTags: String = "",
    val width: Int = 512,
    val height: Int = 512,
    val steps: Int = 6,
    val guidance: Float = 1.0f,
    val seed: Long = 42L,
    /** VLM/OCR instruction, when the task kind supports one. */
    val instruction: String = "",
    val lastRun: Long = 0L,
    val lastResult: String = "",
    val runCount: Int = 0,
    /** Fingerprints (name|size|mtime) of files already processed. */
    val processed: List<String> = emptyList(),
) {
    /** Prompt plus style tags, as the image engines expect it. */
    fun effectivePrompt(): String = buildString {
        append(prompt.trim())
        val styles = styleTags.trim()
        if (styles.isNotEmpty()) {
            if (isNotEmpty()) append(", ")
            append(styles)
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("folderUri", folderUri)
        .put("folderLabel", folderLabel)
        .put("scheduleType", scheduleType)
        .put("intervalMinutes", intervalMinutes)
        .put("dailyHour", dailyHour)
        .put("dailyMinute", dailyMinute)
        .put("modelId", modelId)
        .put("language", language)
        .put("deleteSource", deleteSource)
        .put("enabled", enabled)
        .put("kind", kind)
        .put("prompt", prompt)
        .put("negativePrompt", negativePrompt)
        .put("styleTags", styleTags)
        .put("width", width)
        .put("height", height)
        .put("steps", steps)
        .put("guidance", guidance)
        .put("seed", seed)
        .put("instruction", instruction)
        .put("lastRun", lastRun)
        .put("lastResult", lastResult)
        .put("runCount", runCount)
        .put("processed", JSONArray(processed))

    companion object {
        fun fromJson(o: JSONObject): ScheduledTask = ScheduledTask(
            id = o.optString("id"),
            name = o.optString("name", "Task"),
            folderUri = o.optString("folderUri"),
            folderLabel = o.optString("folderLabel"),
            scheduleType = o.optString("scheduleType", "interval"),
            intervalMinutes = o.optInt("intervalMinutes", 60),
            dailyHour = o.optInt("dailyHour", 2),
            dailyMinute = o.optInt("dailyMinute", 0),
            modelId = o.optString("modelId"),
            language = o.optString("language", "sk"),
            deleteSource = o.optBoolean("deleteSource", false),
            enabled = o.optBoolean("enabled", true),
            kind = o.optString("kind", TaskKind.TRANSCRIBE)
                .takeIf { it in TaskKind.all } ?: TaskKind.TRANSCRIBE,
            prompt = o.optString("prompt"),
            negativePrompt = o.optString("negativePrompt"),
            styleTags = o.optString("styleTags"),
            width = o.optInt("width", 512),
            height = o.optInt("height", 512),
            steps = o.optInt("steps", 6),
            guidance = o.optDouble("guidance", 1.0).toFloat(),
            seed = o.optLong("seed", 42L),
            instruction = o.optString("instruction"),
            lastRun = o.optLong("lastRun", 0L),
            lastResult = o.optString("lastResult"),
            runCount = o.optInt("runCount", 0),
            processed = o.optJSONArray("processed")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            } ?: emptyList(),
        )
    }
}

/** Pure schedule math, kept free of Android types so it is unit-testable. */
object TaskSchedule {
    /** WorkManager refuses periodic work shorter than 15 minutes. */
    const val MIN_INTERVAL_MINUTES = 15
    const val MAX_INTERVAL_MINUTES = 7 * 24 * 60

    fun clampInterval(minutes: Int): Int =
        minutes.coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)

    /**
     * Milliseconds until the next local [hour]:[minute].
     *
     * A time that has already passed (or is exactly now) schedules tomorrow,
     * so a daily task never fires twice in the same minute.
     */
    fun delayUntil(hour: Int, minute: Int, now: Calendar = Calendar.getInstance()): Long {
        val next = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now.timeInMillis) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        return next.timeInMillis - now.timeInMillis
    }

    fun describe(task: ScheduledTask): String {
        val whenText = when (task.scheduleType) {
            "daily" -> "Daily at %02d:%02d".format(task.dailyHour, task.dailyMinute)
            else -> "Every ${task.intervalMinutes} min"
        }
        val what = TaskKind.label(task.kind)
        return "$whenText · $what"
    }

    /** `recording.mp3` + `20261202-143000` -> `recording-20261202-143000.txt`. */
    fun outputName(sourceName: String, stamp: String): String =
        outputName(sourceName, stamp, "txt")

    fun outputName(sourceName: String, stamp: String, extension: String): String {
        val ext = extension.trimStart('.').ifBlank { "bin" }
        val base = sourceName
            .substringBeforeLast('.', sourceName)
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_', '.', '-')
            .take(60)
            .ifBlank { if (ext == "txt") "transcript" else "output" }
        return "$base-$stamp.$ext"
    }

    /** A generated image has no source file, so use the task name. */
    fun generatedName(taskName: String, stamp: String, extension: String = "png"): String =
        outputName(taskName.ifBlank { "task" }, stamp, extension)

    /**
     * Identity of a source file for "already transcribed" tracking.
     * SAF document URIs are not guaranteed to survive a folder re-pick, so
     * name + size + mtime is used instead. Replacing a recording with a new
     * one of the same name changes the size or the timestamp.
     */
    fun fingerprint(name: String, size: Long, modified: Long): String =
        "$name|$size|$modified"
}

/** SharedPreferences-backed task list. One JSON array under a single key. */
object TaskStore {
    private const val PREFS = "scheduled_tasks"
    private const val KEY = "tasks"
    private val lock = Any()

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(ctx: Context): List<ScheduledTask> = synchronized(lock) {
        val raw = prefs(ctx).getString(KEY, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val task = ScheduledTask.fromJson(o)
                    if (task.id.isNotBlank()) add(task)
                }
            }
        } catch (_: Exception) {
            // A corrupt store must not crash the app or the worker.
            emptyList()
        }
    }

    fun get(ctx: Context, id: String): ScheduledTask? =
        list(ctx).firstOrNull { it.id == id }

    fun save(ctx: Context, task: ScheduledTask) = synchronized(lock) {
        val tasks = list(ctx).toMutableList()
        val index = tasks.indexOfFirst { it.id == task.id }
        if (index >= 0) tasks[index] = task else tasks.add(task)
        write(ctx, tasks)
    }

    fun delete(ctx: Context, id: String) = synchronized(lock) {
        write(ctx, list(ctx).filterNot { it.id == id })
    }

    fun recordRun(
        ctx: Context,
        id: String,
        result: String,
        processedNow: List<String> = emptyList(),
        present: List<String>? = null,
    ) = synchronized(lock) {
        val tasks = list(ctx).toMutableList()
        val index = tasks.indexOfFirst { it.id == id }
        if (index < 0) return
        val previous = tasks[index].processed
        // Drop history for files that no longer exist, then add this run's
        // successes. A null `present` means the folder was not listed (for
        // example, permission lost) and history must be preserved.
        val kept = if (present == null) previous else previous.filter { it in present }
        val merged = (kept + processedNow).distinct().takeLast(MAX_TRACKED)
        tasks[index] = tasks[index].copy(
            lastRun = System.currentTimeMillis(),
            lastResult = result.take(300),
            runCount = tasks[index].runCount + 1,
            processed = merged,
        )
        write(ctx, tasks)
    }

    fun newId(): String = "task-" + UUID.randomUUID().toString().take(8)

    private const val MAX_TRACKED = 2000

    private fun write(ctx: Context, tasks: List<ScheduledTask>) {
        val arr = JSONArray()
        tasks.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString(KEY, arr.toString()).apply()
    }
}
