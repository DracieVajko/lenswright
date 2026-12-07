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

    private fun runTask(task: ScheduledTask): RunOutcome {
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
    }
}
