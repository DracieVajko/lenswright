package eu.dracievajko.lenswright

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Runs one scheduled task: scan the SAF folder, transcribe audio files that
 * have not been transcribed yet, write the text into the app's output store
 * (auto-published to Downloads), and delete the source only after a
 * successful transcript.
 *
 * Failures are recorded on the task and reported as `Result.success()`:
 * periodic work that keeps retrying a missing model or a revoked folder
 * permission would drain the battery without ever succeeding. The next run
 * (or a manual "Run now") picks up the fixed state.
 */
class TaskWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val task = TaskStore.get(applicationContext, taskId) ?: return Result.success()
        val forced = inputData.getBoolean(KEY_FORCE, false)
        if (!task.enabled && !forced) return Result.success()

        try {
            setForeground(foregroundInfo(task))
        } catch (e: Exception) {
            // Some OEMs refuse foreground promotion; the work still runs.
            Log.w(TAG, "foreground promotion failed: ${e.message}")
        }

        val prefs = applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val mode = ServerMode.fromKey(prefs.getString(ServerMode.KEY, ServerMode.MANUAL.key))
        if (mode.shouldStartForTask(DiffusionService.isRunning)) {
            try {
                androidx.core.content.ContextCompat.startForegroundService(
                    applicationContext,
                    android.content.Intent(applicationContext, DiffusionService::class.java))
                prefs.edit().putBoolean(ServerMode.STARTED_BY_TASK, true).apply()
                ConsoleLogger.log(
                    ConsoleLogger.Level.INFO, "server",
                    "started for scheduled task (mode=scheduled)")
            } catch (e: Exception) {
                // Background FGS limits can refuse this; the task itself does
                // not need the HTTP server to run.
                Log.w(TAG, "could not start server for task: ${e.message}")
                ConsoleLogger.log(
                    ConsoleLogger.Level.WARN, "server",
                    "scheduled start refused: ${e.message}")
            }
        }

        val outcome = try {
            runTask(task)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "task '${task.name}' failed", e)
            RunOutcome("error: ${e.message ?: e::class.java.simpleName}")
        } finally {
            if (mode.shouldStopAfterTask(prefs.getBoolean(ServerMode.STARTED_BY_TASK, false))) {
                applicationContext.stopService(
                    android.content.Intent(applicationContext, DiffusionService::class.java))
                prefs.edit().putBoolean(ServerMode.STARTED_BY_TASK, false)
                    .putBoolean(ServerMode.LAST_RUNNING, false).apply()
                ConsoleLogger.log(
                    ConsoleLogger.Level.INFO, "server",
                    "stopped after scheduled task (mode=scheduled)")
            }
        }
        TaskStore.recordRun(
            applicationContext,
            taskId,
            outcome.message,
            outcome.processed,
            outcome.present,
        )
        Log.i(TAG, "task '${task.name}': ${outcome.message}")
        return Result.success()
    }

    private fun runTask(task: ScheduledTask): RunOutcome = when (task.kind) {
        TaskKind.IMAGE -> runImageTask(task)
        TaskKind.TRANSCRIBE -> runTranscribeTask(task)
        TaskKind.SPEAK -> runSpeakTask(task)
        TaskKind.UPSCALE, TaskKind.COLORIZE, TaskKind.OCR, TaskKind.CAPTION,
        TaskKind.EDIT -> runImageFolderTask(task)
        else -> RunOutcome("error: unsupported task kind '${task.kind}'")
    }

    /** Read a text prompt aloud with the device's system TTS. */
    private fun runSpeakTask(task: ScheduledTask): RunOutcome {
        if (task.prompt.isBlank()) return RunOutcome("error: text is empty")
        val bytes = SystemTts.synthesize(
            applicationContext, task.prompt, task.language, 1.0f,
        ) ?: return RunOutcome("error: TTS failed: ${SystemTts.lastError}")
        OutputStore.store(
            applicationContext, "audio", ".wav", bytes, task.id,
            mapOf("task" to task.name, "kind" to TaskKind.SPEAK, "text" to task.prompt),
        )
        return RunOutcome("spoke ${task.prompt.length} characters")
    }

    /** Generate one image from a prompt; no input folder is required. */
    private fun runImageTask(task: ScheduledTask): RunOutcome {
        val ctx = applicationContext
        if (task.effectivePrompt().isBlank()) return RunOutcome("error: prompt is empty")
        val downloader = ModelDownloader(ctx)
        if (!downloader.isReady(task.modelId)) {
            return RunOutcome("error: model '${task.modelId}' is not installed")
        }
        val asset = downloader.findAsset(task.modelId)
        if (asset?.runsOnDevice == false) {
            return RunOutcome("error: model '${task.modelId}' cannot run on this phone yet")
        }
        val dir = downloader.modelDir(task.modelId)
        val weights = dir.walkTopDown().firstOrNull { f ->
            f.isFile && SD_WEIGHT_EXTENSIONS.any { f.name.endsWith(it, ignoreCase = true) }
        }
        val useSd = (asset?.engine?.contains("stable-diffusion", ignoreCase = true) == true ||
            asset?.engine?.equals("sd.cpp", ignoreCase = true) == true) &&
            weights != null && SdEngine.binary(ctx) != null

        val bmp: android.graphics.Bitmap? = if (useSd) {
            generateWithSd(task, weights!!)
        } else {
            val ok = NativeLock.withLock {
                // The engine may be resident with another image model from an
                // interactive request; a scheduled task must use its own.
                EngineRelease.releaseLcm()
                if (!LcmOnnxEngine.init(ctx, dir)) {
                    throw IllegalStateException(
                        "LCM init failed: ${LcmOnnxEngine.lastError}")
                }
                LcmOnnxEngine.generate(
                    prompt = task.effectivePrompt(),
                    negativePrompt = task.negativePrompt,
                    guidance = task.guidance,
                    steps = task.steps,
                    size = maxOf(task.width, task.height).coerceIn(256, 512),
                    seed = task.seed,
                )
            }
            ok ?: throw IllegalStateException(LcmOnnxEngine.lastError)
        }

        if (bmp == null) return RunOutcome("error: image generation returned nothing")
        val baos = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()
        val meta = linkedMapOf<String, Any?>(
            "prompt" to task.effectivePrompt(),
            "negative" to task.negativePrompt,
            "steps" to task.steps,
            "seed" to task.seed,
            "task" to task.name,
        )
        OutputStore.store(ctx, "image", ".png", baos.toByteArray(), task.id, meta)
        return RunOutcome("generated 1 image")
    }

    private fun generateWithSd(
        task: ScheduledTask,
        weights: File,
    ): android.graphics.Bitmap? {
        val ctx = applicationContext
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(ctx.cacheDir, TaskSchedule.generatedName(task.name, stamp))
        val args = SdArgs.txt2img(
            model = weights,
            prompt = task.effectivePrompt(),
            negative = task.negativePrompt,
            out = out,
            width = task.width.coerceIn(256, 1024),
            height = task.height.coerceIn(256, 1024),
            steps = task.steps.coerceIn(1, 50),
            cfgScale = task.guidance.coerceIn(1.0f, 20.0f),
            seed = task.seed,
        )
        val result = SdEngine.run(ctx, args) ?: return null
        if (result.exitCode != 0 || !out.isFile) {
            Log.w(TAG, "sd-cli failed (${result.exitCode}): ${result.output.takeLast(400)}")
            return null
        }
        return android.graphics.BitmapFactory.decodeFile(out.absolutePath)
            ?.also { out.delete() }
    }

    /** Apply one image operation to every image in the task folder. */
    private fun runImageFolderTask(task: ScheduledTask): RunOutcome {
        val ctx = applicationContext
        val treeUri = Uri.parse(task.folderUri)
        if (!hasPersistedRead(ctx, treeUri)) {
            return RunOutcome("error: folder permission lost - re-select the folder")
        }
        val tree = DocumentFile.fromTreeUri(ctx, treeUri)
            ?: return RunOutcome("error: folder is not accessible")
        val images = tree.listFiles().filter { doc ->
            doc.isFile && doc.name?.let { name ->
                IMAGE_EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }
            } == true
        }
        val present = images.mapNotNull { fingerprint(it) }
        if (images.isEmpty()) return RunOutcome("no image files", present = emptyList())

        val downloader = ModelDownloader(ctx)
        if (!downloader.isReady(task.modelId)) {
            return RunOutcome("error: model '${task.modelId}' is not installed")
        }
        val modelDir = downloader.modelDir(task.modelId)
        var done = 0
        var skipped = 0
        var failed = 0
        var deleteFailed = 0
        val processedNow = mutableListOf<String>()
        for (doc in images) {
            val name = doc.name ?: "image"
            val fp = fingerprint(doc)
            if (fp != null && fp in task.processed) {
                skipped++
                continue
            }
            val bitmap = try {
                ctx.contentResolver.openInputStream(doc.uri)?.use {
                    android.graphics.BitmapFactory.decodeStream(it)
                }
            } catch (e: Exception) {
                Log.w(TAG, "cannot read $name: ${e.message}")
                null
            }
            if (bitmap == null) {
                failed++
                continue
            }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val saved = try {
                when (task.kind) {
                    TaskKind.UPSCALE -> {
                        if (bitmap.width * 2 > 1536 || bitmap.height * 2 > 1536) {
                            throw IllegalStateException(
                                "upscaled side would exceed the mobile cap 1536")
                        }
                        val ok = NativeLock.withLock {
                            EngineRelease.releaseUpscalers()
                            if (!RealEsrganNcnnEngine.init(ctx, modelDir)) {
                                throw IllegalStateException(
                                    "NCNN init failed: ${RealEsrganNcnnEngine.lastError}")
                            }
                            RealEsrganNcnnEngine.upscale(bitmap, 2)
                        }
                        ok?.let {
                            saveBitmap(task, it, TaskSchedule.outputName(name, stamp, "png"))
                        } ?: false
                    }
                    TaskKind.EDIT -> {
                        val out = NativeLock.withLock {
                            EngineRelease.releaseLcm()
                            if (!LcmOnnxEngine.init(ctx, modelDir)) {
                                throw IllegalStateException(
                                    "LCM init failed: ${LcmOnnxEngine.lastError}")
                            }
                            LcmOnnxEngine.img2img(
                                source = bitmap,
                                prompt = task.effectivePrompt(),
                                negativePrompt = task.negativePrompt,
                                guidance = task.guidance,
                                steps = task.steps,
                                size = maxOf(task.width, task.height).coerceIn(256, 512),
                                seed = task.seed,
                            )
                        }
                        out?.let {
                            saveBitmap(task, it, TaskSchedule.outputName(name, stamp, "png"))
                        } ?: false
                    }
                    TaskKind.COLORIZE -> {
                        val out = ColorizeEngine.colorize(ctx, bitmap, task.modelId)
                        out?.let { saveBitmap(task, it, TaskSchedule.outputName(name, stamp, "png")) }
                            ?: false
                    }
                    TaskKind.OCR -> runOcr(task, bitmap, modelDir, TaskSchedule.outputName(name, stamp, "txt"))
                    TaskKind.CAPTION -> runCaption(task, bitmap, modelDir, TaskSchedule.outputName(name, stamp, "txt"))
                    else -> false
                }
            } catch (e: Exception) {
                Log.w(TAG, "task '${task.name}' failed on $name: ${e.message}")
                false
            } finally {
                bitmap.recycle()
            }
            if (!saved) {
                failed++
                continue
            }
            if (task.deleteSource) {
                if (!doc.delete()) {
                    if (fp != null) processedNow.add(fp)
                    deleteFailed++
                }
            } else if (fp != null) {
                processedNow.add(fp)
            }
            done++
        }
        val message = when {
            done == 0 && failed > 0 -> "error: $failed file(s) failed"
            done == 0 && skipped > 0 -> "no new images ($skipped already processed)"
            done == 0 -> "no image files"
            else -> buildString {
                append("processed $done")
                if (skipped > 0) append(", skipped $skipped")
                if (failed > 0) append(", failed $failed")
                if (deleteFailed > 0) append(", delete failed $deleteFailed")
            }
        }
        return RunOutcome(message, processedNow, present)
    }

    private fun saveBitmap(task: ScheduledTask, bitmap: android.graphics.Bitmap, name: String): Boolean {
        val baos = java.io.ByteArrayOutputStream()
        if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)) return false
        val meta = linkedMapOf<String, Any?>(
            "task" to task.name,
            "kind" to task.kind,
            "prompt" to task.prompt,
        )
        val rid = name.substringBeforeLast('.').take(24).ifBlank { task.id }
        OutputStore.store(applicationContext, "image", ".png", baos.toByteArray(), rid, meta)
        return true
    }

    private fun runOcr(
        task: ScheduledTask,
        bitmap: android.graphics.Bitmap,
        modelDir: File,
        name: String,
    ): Boolean {
        val png = cachePng(bitmap, "ocr") ?: return false
        val reply = try {
            NativeWorkerClient.ocr(
                applicationContext, png, modelDir,
                task.instruction.ifBlank { XiaomiOcrEngine.prompt(task.language) },
                2048,
            )
        } finally {
            png.delete()
        }
        if (!reply.ok || reply.text.isBlank()) {
            Log.w(TAG, "OCR failed: ${reply.error}")
            return false
        }
        return saveText(task, reply.text, name)
    }

    private fun runCaption(
        task: ScheduledTask,
        bitmap: android.graphics.Bitmap,
        modelDir: File,
        name: String,
    ): Boolean {
        val png = cachePng(bitmap, "caption") ?: return false
        val reply = try {
            NativeWorkerClient.caption(
                applicationContext, png, modelDir,
                task.instruction.ifBlank { "Describe the image in detail." },
                512,
            )
        } finally {
            png.delete()
        }
        if (!reply.ok || reply.text.isBlank()) {
            Log.w(TAG, "caption failed: ${reply.error}")
            return false
        }
        return saveText(task, reply.text, name)
    }

    private fun cachePng(bitmap: android.graphics.Bitmap, prefix: String): File? = try {
        val file = File(applicationContext.cacheDir, "$prefix-${System.nanoTime()}.png")
        file.outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        file
    } catch (e: Exception) {
        Log.w(TAG, "cannot encode $prefix image: ${e.message}")
        null
    }

    private fun saveText(task: ScheduledTask, text: String, name: String): Boolean {
        val out = File(OutputStore.kindDir(applicationContext, "text"), name)
        return try {
            out.writeText(text)
            OutputStore.publish(applicationContext, out)
            OutputStore.writeMeta(
                applicationContext, "text", out.name,
                mapOf("task" to task.name, "kind" to task.kind),
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "cannot save $name: ${e.message}")
            false
        }
    }

    private fun runTranscribeTask(task: ScheduledTask): RunOutcome {
        val ctx = applicationContext
        val treeUri = Uri.parse(task.folderUri)
        if (!hasPersistedRead(ctx, treeUri)) {
            return RunOutcome("error: folder permission lost - re-select the folder")
        }
        val tree = DocumentFile.fromTreeUri(ctx, treeUri)
            ?: return RunOutcome("error: folder is not accessible")

        val audio = tree.listFiles().filter { doc ->
            doc.isFile && doc.name?.let { name ->
                AUDIO_EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }
            } == true
        }
        val present = audio.mapNotNull { fingerprint(it) }
        if (audio.isEmpty()) return RunOutcome("no audio files", present = emptyList())

        val downloader = ModelDownloader(ctx)
        if (!downloader.isReady(task.modelId)) {
            return RunOutcome("error: model '${task.modelId}' is not installed")
        }
        val model = downloader.getModelFile(task.modelId)
            ?: return RunOutcome("error: model '${task.modelId}' has no weights file")

        var done = 0
        var skipped = 0
        var failed = 0
        var deleteFailed = 0
        val processedNow = mutableListOf<String>()
        for (doc in audio) {
            val name = doc.name ?: "audio"
            val fp = fingerprint(doc)
            if (fp != null && fp in task.processed) {
                skipped++
                continue
            }

            val bytes = try {
                ctx.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() }
            } catch (e: Exception) {
                Log.w(TAG, "cannot read $name: ${e.message}")
                null
            }
            if (bytes == null || bytes.isEmpty()) {
                failed++
                continue
            }

            val pcm = AudioDecoder.decodeToPcmFloats(bytes, ctx.cacheDir)
            if (pcm.isEmpty()) {
                Log.w(TAG, "decode failed for $name: ${AudioDecoder.lastError}")
                failed++
                continue
            }

            val text = WhisperLib.transcribe(model, pcm, task.language)
            if (text.isBlank() || text.startsWith("[error]") || text.startsWith("[stub]")) {
                Log.w(TAG, "transcription failed for $name: ${text.take(160)}")
                failed++
                continue
            }

            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val out = File(OutputStore.kindDir(ctx, "text"), TaskSchedule.outputName(name, stamp))
            try {
                out.writeText(text)
                OutputStore.publish(ctx, out)
            } catch (e: Exception) {
                Log.w(TAG, "cannot save transcript for $name: ${e.message}")
                failed++
                continue
            }

            if (task.deleteSource) {
                // Delete only after the transcript is safely written.
                if (!doc.delete()) {
                    Log.w(TAG, "transcript saved but source could not be deleted: $name")
                    // Keep the fingerprint so the next run does not produce
                    // a duplicate transcript for a file we cannot remove.
                    if (fp != null) processedNow.add(fp)
                    deleteFailed++
                }
            } else if (fp != null) {
                processedNow.add(fp)
            }
            done++
        }

        val message = when {
            done == 0 && failed > 0 -> "error: $failed file(s) failed"
            done == 0 && skipped > 0 -> "no new audio ($skipped already transcribed)"
            done == 0 -> "no audio files"
            else -> buildString {
                append("transcribed $done")
                if (skipped > 0) append(", skipped $skipped")
                if (failed > 0) append(", failed $failed")
                if (deleteFailed > 0) append(", delete failed $deleteFailed")
            }
        }
        return RunOutcome(message, processedNow, present)
    }

    private fun fingerprint(doc: DocumentFile): String? =
        doc.name?.let { TaskSchedule.fingerprint(it, doc.length(), doc.lastModified()) }

    private fun hasPersistedRead(ctx: Context, uri: Uri): Boolean =
        ctx.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }

    private fun foregroundInfo(task: ScheduledTask): ForegroundInfo {
        val ctx = applicationContext
        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Scheduled tasks",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Folder transcription jobs"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setContentTitle("Lenswright: ${task.name}")
            .setContentText("Transcribing recordings…")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId(task.id), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId(task.id), notification)
        }
    }

    private fun notificationId(taskId: String): Int = taskId.hashCode() and 0x0FFFFFFF

    private data class RunOutcome(
        val message: String,
        val processed: List<String> = emptyList(),
        /** Fingerprints currently in the folder, or null when it was not listed. */
        val present: List<String>? = null,
    )

    companion object {
        const val KEY_TASK_ID = "task_id"
        const val KEY_FORCE = "force"
        private const val TAG = "TaskWorker"
        private const val CHANNEL_ID = "lenswright_tasks"
        private val AUDIO_EXTENSIONS = listOf(
            ".mp3", ".wav", ".m4a", ".aac", ".ogg", ".opus", ".flac", ".mp4",
        )
        private val IMAGE_EXTENSIONS = listOf(
            ".png", ".jpg", ".jpeg", ".webp", ".bmp", ".heic", ".heif",
        )
        private val SD_WEIGHT_EXTENSIONS = listOf(
            ".gguf", ".safetensors", ".ckpt", ".pt",
        )
    }
}
