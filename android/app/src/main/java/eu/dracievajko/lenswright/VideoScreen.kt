package eu.dracievajko.lenswright

import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.progressindicator.LinearProgressIndicator
import eu.dracievajko.lenswright.Picked.Companion.picked
import eu.dracievajko.lenswright.Picked.Companion.putPicked
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Speech and on-screen text out of a video. The work is a server job that this screen follows. */
class VideoScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val label: TextView = id(R.id.videoFileLabel)
    private val speech: CheckBox = id(R.id.checkVideoAsr)
    private val screenText: CheckBox = id(R.id.checkVideoOcr)
    private val order: RadioGroup = id(R.id.videoOrderGroup)
    private val language: Spinner = id(R.id.spinnerVideoLang)
    private val start: View = id(R.id.btnAnalyzeVideo)
    private val cancel: View = id(R.id.btnCancelVideo)
    private val progress: LinearProgressIndicator = id(R.id.videoProgress)
    private val status: TextView = id(R.id.videoStatus)
    private val out: TextView = id(R.id.videoOut)
    private var video: Picked? = null
    private var jobId = ""
    private var follower: Job? = null

    private val pick = app.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) set(Picked.of(app, uri))
    }

    init {
        language.options(Format.languages(app, listOf("sk", "cs", "en", "de", "fr", "es", "it", "pl", "uk", "hu", "auto")), Appearance.speechLanguage(app))
        id<View>(R.id.btnPickVideo).setOnClickListener { app.launchPicker(pick, arrayOf("video/*")) }
        start.setOnClickListener { analyze() }
        cancel.setOnClickListener {
            cancel.isEnabled = false
            status.setText(R.string.video_stopping)
            val id = jobId
            app.lifecycleScope.launch(Dispatchers.IO) { ApiClient.post("${ApiClient.base()}/v1/tasks/$id/cancel", JSONObject(), 15_000) }
        }
        showRunning(false)
    }

    private fun set(value: Picked?) {
        video = value ?: return
        label.text = value.name
    }

    private fun showRunning(running: Boolean) {
        start.isEnabled = !running
        cancel.isVisible = running
        cancel.isEnabled = running
        progress.isVisible = running
    }

    private fun analyze() {
        val source = video ?: return toast(R.string.pick_video_first)
        if (!speech.isChecked && !screenText.isChecked) return toast(R.string.video_choose_output)
        out.text = ""
        app.job(start, status, R.string.working_video_upload) {
            val spoken = language.choice
            val fields = mapOf(
                "mode" to if (speech.isChecked && screenText.isChecked) "transcript+ocr" else if (speech.isChecked) "transcript" else "ocr",
                "order" to when (order.checkedRadioButtonId) {
                    R.id.radioVideoOcrFirst -> "ocr_first"
                    R.id.radioVideoParallel -> "parallel"
                    else -> "asr_first"
                },
                "asr_model" to "turbo", "language" to if (spoken == "auto") "" else spoken,
                "ocr_model" to "xiaomi-ocr-0", "scene_threshold" to "0.30", "max_fps" to "0.5",
                "dedupe" to "true", "dedupe_threshold" to "6", "ocr_min_chars" to "3",
                "ocr_max_side" to "960", "ocr_max_tokens" to "512")
            val reply = withContext(Dispatchers.IO) {
                ApiClient.upload("${ApiClient.base()}/v1/video/analyze", fields, source.name, "video/*") {
                    app.contentResolver.openInputStream(source.uri)
                }
            }
            val id = reply.json?.let { it.optString("task_id").ifBlank { it.optString("id") } }.orEmpty()
            if (!reply.ok || id.isBlank()) status.text = app.failure(reply) else follow(id)
        }.invokeOnCompletion { app.runOnUiThread { if (jobId.isNotEmpty()) start.isEnabled = false } }
    }

    private fun follow(id: String) {
        jobId = id
        follower?.cancel()
        progress.progress = 0
        showRunning(true)
        follower = app.lifecycleScope.launch {
            var silent = 0
            while (true) {
                val reply = withContext(Dispatchers.IO) { ApiClient.get("${ApiClient.base()}/v1/tasks/$id", 30_000, quiet = true) }
                val job = reply.takeIf { it.ok }?.json
                if (job == null) {
                    // The server may be busy for a moment, but a restarted one no longer knows the job.
                    if (reply.code == 404 || ++silent >= 15) { status.text = app.failure(reply); break }
                } else {
                    silent = 0
                    val state = job.optString("state", "running")
                    val percent = job.optInt("percent").coerceIn(0, 100)
                    if (state in setOf("done", "error", "cancelled")) { finish(state, job); break }
                    progress.setProgressCompat(percent, true)
                    val frames = job.optInt("frames_total")
                    val text = if (frames > 0) s(R.string.video_progress_frames, percent, job.optInt("frames_done"), frames)
                    else s(R.string.video_progress, percent)
                    if (status.text.toString() != text) status.text = text
                }
                delay(2000)
            }
            jobId = ""
            showRunning(false)
        }
    }

    private fun finish(state: String, job: JSONObject) {
        status.text = when (state) {
            "done" -> s(R.string.done_video)
            "cancelled" -> s(R.string.video_stopped)
            else -> s(R.string.error_with_reason, job.optString("error"))
        }
        val files = job.optJSONObject("result")?.optJSONArray("outputs") ?: job.optJSONArray("outputs")
        out.text = (0 until (files?.length() ?: 0)).mapNotNull { files?.optJSONObject(it) }
            .joinToString("\n") { "• " + it.optString("path").ifBlank { it.optString("name") } }
    }

    override fun save(out: Bundle) { out.putPicked("video", video); out.putString("video_job", jobId) }
    override fun restore(state: Bundle) {
        set(state.picked("video"))
        state.getString("video_job")?.takeIf { it.isNotEmpty() }?.let { follow(it) }
    }
}
