package eu.dracievajko.lenswright

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.View
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import eu.dracievajko.lenswright.Picked.Companion.picked
import eu.dracievajko.lenswright.Picked.Companion.putPicked
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Recordings and live speech to text. */
class TranscribeScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val fileLabel: TextView = id(R.id.audioFileLabel)
    private val record: MaterialButton = id(R.id.btnRecordAudio)
    private val quality: Spinner = id(R.id.spinnerQuality)
    private val model: Spinner = id(R.id.spinnerModel)
    private val language: Spinner = id(R.id.spinnerLang)
    private val format: Spinner = id(R.id.spinnerOutput)
    private val deleteSource: MaterialSwitch = id(R.id.switchDeleteSource)
    private val postprocess: MaterialSwitch = id(R.id.switchGemma)
    private val postprocessMode: Spinner = id(R.id.spinnerGemmaMode)
    private val status: TextView = id(R.id.transcribeStatus)
    private val out: EditText = id(R.id.transcribeOut)
    private var audio: Picked? = null
    private var title = ""
    private var recorder: MediaRecorder? = null
    private var recording: File? = null

    private val liveMic: MaterialSwitch = id(R.id.switchLiveMic)
    private val liveDevice: MaterialSwitch = id(R.id.switchLiveDevice)
    private val liveModel: Spinner = id(R.id.spinnerLiveModel)
    private val liveLanguage: Spinner = id(R.id.spinnerLiveLang)
    private val liveStatus: TextView = id(R.id.liveStatus)
    private val liveStart: MaterialButton = id(R.id.btnLiveStart)
    private val liveStop: MaterialButton = id(R.id.btnLiveStop)
    private var livePoll: Job? = null

    private val pick = app.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) setAudio(Picked.of(app, uri))
    }
    private var afterMicrophone: () -> Unit = {}
    private val microphone = app.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) afterMicrophone() else toast(R.string.microphone_denied)
    }
    private val screenAudio = app.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) startLive(result.data)
        else toast(R.string.capture_denied)
    }

    init {
        val codes = listOf("sk", "cs", "en", "de", "fr", "es", "it", "pl", "ru", "uk", "hu", "auto")
        language.options(Format.languages(app, codes), Appearance.speechLanguage(app))
        liveLanguage.options(Format.languages(app, codes), Appearance.speechLanguage(app))
        quality.options(listOf(SpinnerItem("spare", s(R.string.quality_low)),
            SpinnerItem("standard", s(R.string.quality_standard)), SpinnerItem("high", s(R.string.quality_high))), "standard")
        format.options(listOf(
            SpinnerItem("both", s(R.string.format_both)), SpinnerItem("txt", s(R.string.format_txt)),
            SpinnerItem("md", s(R.string.format_md)), SpinnerItem("srt", s(R.string.format_srt)),
            SpinnerItem("vtt", s(R.string.format_vtt)), SpinnerItem("json", s(R.string.format_json)),
            SpinnerItem("verbose_json", s(R.string.format_verbose_json))))
        postprocessMode.options(listOf(
            SpinnerItem("cleanup", s(R.string.edit_cleanup)), SpinnerItem("translate", s(R.string.edit_translate)),
            SpinnerItem("summarize", s(R.string.edit_summarize)), SpinnerItem("rewrite", s(R.string.edit_rewrite))))
        postprocess.setOnCheckedChangeListener { _, on -> postprocessMode.isVisible = on }

        id<View>(R.id.btnPickAudio).setOnClickListener { app.launchPicker(pick, arrayOf("audio/*", "video/*")) }
        record.setOnClickListener { if (recorder == null) withMicrophone { startRecording() } else stopRecording() }
        id<View>(R.id.btnTranscribe).setOnClickListener { transcribe(it) }
        id<View>(R.id.btnClearTranscript).setOnClickListener { out.setText(""); title = ""; status.text = "" }
        id<View>(R.id.btnCopyTranscript).setOnClickListener {
            if (out.text.isBlank()) toast(R.string.nothing_to_copy)
            else { app.copyText("Lenswright", out.text.toString()); toast(R.string.copied) }
        }
        id<View>(R.id.btnSaveTranscript).setOnClickListener {
            toast(if (saveText(out.text.toString())) R.string.saved_to_downloads else R.string.error_save)
        }
        // The text is editable, so the buttons follow what is really in the field.
        out.doAfterTextChanged { id<View>(R.id.btnSaveTranscript).isVisible = !it.isNullOrBlank() }

        liveStart.setOnClickListener { askLive() }
        liveStop.setOnClickListener { stopLive() }
        id<View>(R.id.btnLiveOutputs).setOnClickListener { app.openOutputs() }
        renderLive()
    }

    override fun onShown() {
        val online = LlmClient.isConfigured()
        postprocess.isEnabled = online
        if (!online) postprocess.isChecked = false
        id<TextView>(R.id.postprocessHint).setText(if (online) R.string.postprocess_ready else R.string.postprocess_off)
        renderLive()
        app.lifecycleScope.launch {
            val local = (app.downloader.allAssets() + app.downloader.orphanAssets()).filter { it.kind == "audio" }
            val mode = AppConfig.connectionMode
            val pc = if (mode == "local" || AppConfig.activeBaseUrl().isBlank()) emptyList()
            else runCatching { PcModelClient.listModels().filter { it.kind == "audio" } }.getOrDefault(emptyList())
            val found = ModelPicker.build(local, pc, mode, { app.downloader.isReady(it) }, model.choice)
            val none = listOf(SpinnerItem("", s(R.string.label_no_installed_model)))
            model.options(found.choices.map { SpinnerItem(it.id, it.label) }.ifEmpty { none })
            // Live capture always runs in the phone; Qwen3-ASR cannot work on a stream.
            liveModel.options(local.filter { app.downloader.isReady(it.id) && !it.id.startsWith("qwen3-asr") }
                .map { SpinnerItem(it.id, it.title) }.ifEmpty { none })
        }
    }

    private fun setAudio(value: Picked?) {
        audio = value ?: return
        fileLabel.text = value.name
    }

    override fun save(out: Bundle) { out.putPicked("audio", audio); out.putString("transcript_title", title) }
    override fun restore(state: Bundle) { setAudio(state.picked("audio")); title = state.getString("transcript_title").orEmpty() }

    // ---------------------------------------------------------- recording

    private fun withMicrophone(then: () -> Unit) {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return then()
        afterMicrophone = then
        microphone.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startRecording() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        // In Files, so a recording is not lost when its transcript fails.
        val file = File(OutputStore.kindDir(app, "audio"), "recording-$stamp.m4a")
        // A phone that refuses the chosen quality still records in the standard one.
        for (preset in listOf(quality.choice, "standard").distinct()) {
            val (bits, rate) = RecordingQuality.preset(preset)
            @Suppress("DEPRECATION")
            val next = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(app) else MediaRecorder()
            try {
                next.setAudioSource(MediaRecorder.AudioSource.MIC)
                next.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                next.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                next.setAudioEncodingBitRate(bits)
                next.setAudioSamplingRate(rate)
                next.setOutputFile(file.absolutePath)
                next.prepare()
                next.start()
                recorder = next
                recording = file
                record.setText(R.string.btn_record_stop)
                fileLabel.setText(R.string.recording_now)
                return
            } catch (e: Exception) {
                next.release()
                ConsoleLogger.log(ConsoleLogger.Level.WARN, "recording", "$preset failed: ${e.message}")
            }
        }
        file.delete()
        toast(R.string.error_recording)
    }

    private fun stopRecording() {
        val active = recorder ?: return
        val file = recording
        recorder = null
        recording = null
        // stop() throws when nothing was captured; the recorder must be released anyway.
        val captured = runCatching { active.stop() }.isSuccess
        active.release()
        record.setText(R.string.btn_record)
        if (captured && file != null && file.length() > 0) setAudio(Picked(Uri.fromFile(file), file.name))
        else {
            file?.delete()
            fileLabel.setText(R.string.recording_empty)
        }
    }

    /** Android mutes the microphone of an app in the background: keep what was recorded so far. */
    override fun onStop() = stopRecording()

    // --------------------------------------------------------- transcript

    private fun transcribe(button: View) {
        stopRecording()
        val source = audio ?: return toast(R.string.pick_audio_first)
        val chosen = model.choice.ifEmpty { return toast(R.string.hint_no_installed_model) }
        val wanted = format.choice
        app.job(button, status, R.string.working_transcribe) {
            val fields = mapOf(
                "model" to chosen, "language" to language.choice, "output_format" to wanted,
                "response_format" to if (wanted == "both") "json" else wanted,
                "delete_source" to deleteSource.isChecked.toString())
            val reply = withContext(Dispatchers.IO) {
                ApiClient.upload("${ApiClient.base()}/v1/audio/transcriptions", fields, source.name, "application/octet-stream") {
                    app.contentResolver.openInputStream(source.uri)
                }
            }
            val plain = wanted in setOf("txt", "md", "srt", "vtt")
            val text = if (!reply.ok) "" else if (plain) reply.text else reply.json?.optString("text").orEmpty()
            if (text.isBlank()) {
                status.text = if (reply.ok) s(R.string.transcript_empty) else app.failure(reply)
                return@job
            }
            out.setText(text)
            title = ""
            val notes = mutableListOf(s(R.string.done_transcribe))
            if (postprocess.isChecked) notes += improve(text)
            if (deleteSource.isChecked) notes += s(if (removeSource(source, reply, plain)) R.string.source_deleted else R.string.source_kept)
            status.text = notes.joinToString("\n")
        }
    }

    /** Send the text to the configured provider in parts; a part that fails keeps its original text. */
    private suspend fun improve(text: String): String {
        status.setText(R.string.working_postprocess)
        val task = when (postprocessMode.choice) {
            "translate" -> "Translate the following text to ${Locale(language.choice).getDisplayLanguage(Locale.ENGLISH)}. Return only the translation:"
            "summarize" -> "Summarize the following text in a few sentences. Return only the summary:"
            "rewrite" -> "Rewrite the following text to be clearer and more readable. Return only the rewritten text:"
            else -> "Fix spelling, grammar, and punctuation in this transcription. Keep the original language. Return only the corrected text:"
        }
        val parts = LlmClient.split(text)
        val done = withContext(Dispatchers.IO) { parts.map { LlmClient.complete("$task\n\n$it") } }
        val failed = done.count { it == null }
        if (failed == parts.size) return s(R.string.postprocess_failed)
        val result = parts.indices.joinToString("\n\n") { done[it] ?: parts[it] }
        out.setText(result)
        title = withContext(Dispatchers.IO) {
            LlmClient.complete("Generate a short (max 6 words) title for this text. Return only the title, no quotes:\n\n${result.take(2000)}", maxTokens = 32)
        }.orEmpty().trim().trim('"').take(60)
        return if (failed == 0) s(R.string.postprocess_done) else s(R.string.postprocess_partial, failed, parts.size)
    }

    /** Delete the recording only when the server confirmed that the transcript is stored. */
    private fun removeSource(source: Picked, reply: Reply, plain: Boolean): Boolean {
        if (plain) return false
        val stored = reply.json?.optJSONArray("outputs")
        val paths = (0 until (stored?.length() ?: 0)).map { stored?.optJSONObject(it)?.optString("path").orEmpty() }
        if (!DeleteSourceGuard.shouldDelete(true, paths, "done")) return false
        val removed = runCatching {
            when {
                source.uri.scheme == "file" -> OutputStore.delete(File(source.uri.path.orEmpty()))
                DocumentsContract.isDocumentUri(app, source.uri) -> DocumentsContract.deleteDocument(app.contentResolver, source.uri)
                else -> app.contentResolver.delete(source.uri, null, null) > 0
            }
        }.getOrDefault(false)
        if (removed) {
            audio = null
            fileLabel.text = ""  // shows the hint again
        }
        return removed
    }

    private fun saveText(text: String): Boolean = try {
        val base = title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().replace(' ', '_')
            .ifEmpty { "lenswright_${System.currentTimeMillis()}" }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$base.md")
            put(MediaStore.Downloads.MIME_TYPE, "text/markdown")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Lenswright")
        }
        val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        uri != null && app.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null
    } catch (e: Exception) {
        ConsoleLogger.log(ConsoleLogger.Level.ERROR, "transcribe", "save failed: ${e.message}")
        false
    }

    // --------------------------------------------------------------- live

    private fun askLive() {
        if (!liveMic.isChecked && !liveDevice.isChecked) return toast(R.string.live_choose_source)
        if (liveModel.choice.isEmpty()) return toast(R.string.hint_no_installed_model)
        // Android requires the microphone permission for captured playback too.
        withMicrophone {
            if (liveDevice.isChecked) {
                val manager = app.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                app.launchPicker(screenAudio, manager.createScreenCaptureIntent())
            } else startLive(null)
        }
    }

    private fun startLive(projection: Intent?) {
        app.job(liveStart, liveStatus, R.string.working_live, phone = true) {
            val chosen = liveModel.choice
            val spoken = liveLanguage.choice.ifEmpty { "auto" }
            val sources = listOfNotNull("mic".takeIf { liveMic.isChecked }, "device".takeIf { projection != null })
            if (!DiffusionService.promoteForLive("mic" in sources, projection != null)) {
                liveStatus.setText(R.string.live_refused)
                return@job
            }
            val error = withContext(Dispatchers.IO) {
                LiveCapture.attach(app)
                val reply = ApiClient.post("${ApiClient.PHONE}/v1/live/sessions",
                    JSONObject().put("language", spoken).put("model", chosen), 15_000)
                val session = reply.json?.optString("id").orEmpty()
                if (session.isBlank()) app.failure(reply)
                else { LiveCapture.start(app, session, sources, chosen, spoken, projection); null }
            }
            if (error != null) liveStatus.text = error
        }.invokeOnCompletion { app.runOnUiThread { renderLive() } }
    }

    private fun stopLive() {
        liveStop.isEnabled = false
        app.lifecycleScope.launch {
            withContext(Dispatchers.IO) { LiveCapture.stop() }
            renderLive()
        }
    }

    private fun renderLive() {
        val state = LiveCapture.status()
        val running = state["running"] == true
        liveStart.isEnabled = !running
        liveStop.isEnabled = running
        if (running) {
            val skipped = (state["source_reasons"] as? Map<*, *>).orEmpty().entries.joinToString("; ") { "${it.key}: ${it.value}" }
            liveStatus.text = if (skipped.isEmpty()) s(R.string.live_running) else s(R.string.live_running_skipped, skipped)
        } else if (livePoll != null) liveStatus.setText(R.string.live_stopped)
        if (!running) { livePoll?.cancel(); livePoll = null; return }
        if (livePoll?.isActive == true) return
        livePoll = app.lifecycleScope.launch {
            while (LiveCapture.status()["running"] == true) {
                val session = LiveCapture.status()["session_id"]?.toString().orEmpty()
                val (mic, device) = withContext(Dispatchers.IO) {
                    val sources = ApiClient.get("${ApiClient.PHONE}/v1/live/sessions/$session", quiet = true).json?.optJSONObject("descriptors")
                    lastLine(sources?.optJSONObject("mic")?.optString("url")) to lastLine(sources?.optJSONObject("device")?.optString("url"))
                }
                id<TextView>(R.id.liveTailMic).text = mic
                id<TextView>(R.id.liveTailDevice).text = device
                delay(1000)
            }
            renderLive()
        }
    }

    private fun lastLine(path: String?): String =
        if (path.isNullOrBlank()) "" else ApiClient.get(ApiClient.PHONE + path, quiet = true)
            .takeIf { it.ok }?.text?.lines()?.lastOrNull { it.isNotBlank() }.orEmpty()

    override fun onDestroy() = stopRecording()
}
