package eu.dracievajko.lenswright

import android.media.MediaPlayer
import android.view.View
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** Text to speech and voice cloning. */
class VoiceScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val text: EditText = id(R.id.voiceText)
    private val voice: Spinner = id(R.id.spinnerVoice)
    private val language: Spinner = id(R.id.spinnerVoiceLang)
    private val tone: Spinner = id(R.id.spinnerEmotion)
    private val status: TextView = id(R.id.voiceStatus)
    private val cloneStatus: TextView = id(R.id.cloneStatus)
    private var player: MediaPlayer? = null
    private var kinds: Map<String, String> = emptyMap()

    private val pick = app.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) askConsent(Picked.of(app, uri))
    }

    init {
        voice.options(listOf(SpinnerItem(SYSTEM, s(R.string.voice_system))))
        language.options(Format.languages(app, listOf("sk", "en", "cs", "de", "pl", "hu", "uk", "es", "fr", "it")), Appearance.speechLanguage(app))
        // Only tones that change the speech are offered.
        tone.options(VoiceProfiles.emotions.filter { it.applies != "unsupported" }.map { SpinnerItem(it.id, toneName(it.id)) })
        id<View>(R.id.btnVoiceGenerate).setOnClickListener { speak(it) }
        id<View>(R.id.btnCloneVoice).setOnClickListener { app.launchPicker(pick, arrayOf("audio/*")) }
    }

    private fun toneName(id: String) = s(when (id) {
        "warm" -> R.string.tone_warm
        "cheerful" -> R.string.tone_cheerful
        "calm" -> R.string.tone_calm
        "serious" -> R.string.tone_serious
        "sad" -> R.string.tone_sad
        "angry" -> R.string.tone_angry
        else -> R.string.tone_neutral
    })

    override fun onShown() {
        app.lifecycleScope.launch {
            val reply = withContext(Dispatchers.IO) { ApiClient.get("${ApiClient.base()}/v1/audio/voices", quiet = true) }
            // Without an answer the list keeps what it had; the system voice is always there.
            val list = reply.takeIf { it.ok }?.json?.optJSONArray("voices") ?: return@launch
            val items = mutableListOf(SpinnerItem(SYSTEM, s(R.string.voice_system)))
            val sources = HashMap<String, String>()
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank()) continue
                sources[id] = o.optString("source")
                val name = o.optString("name", id)
                items.add(SpinnerItem(id, if (sources[id] == "cloned") s(R.string.voice_cloned, name) else name))
            }
            kinds = sources
            voice.options(items)
        }
    }

    private fun speak(button: View) {
        val words = text.text.toString().trim()
        if (words.isEmpty()) return toast(R.string.enter_text)
        app.job(button, status, R.string.working_voice) {
            val body = JSONObject().put("input", words).put("emotion", tone.choice).put("language", language.choice)
            val chosen = voice.choice
            when {
                chosen == SYSTEM || chosen.isEmpty() -> body.put("model", "system")
                kinds[chosen] == "neural" -> body.put("voice", chosen)
                kinds[chosen] == "cloned" -> body.put("voice_id", chosen)
            }
            val reply = withContext(Dispatchers.IO) { ApiClient.post("${ApiClient.base()}/v1/audio/speech", body) }
            if (!reply.ok || reply.bytes.isEmpty()) { status.text = app.failure(reply); return@job }
            val file = withContext(Dispatchers.IO) {
                OutputStore.store(app, "audio", ".wav", reply.bytes, "voice", mapOf("prompt" to words.take(200)))
                File(app.cacheDir, "tts.wav").apply { writeBytes(reply.bytes) }
            }
            status.setText(if (play(file)) R.string.done_voice else R.string.done_voice_no_playback)
        }
    }

    private fun play(file: File): Boolean {
        release()
        val next = MediaPlayer()
        return try {
            next.setDataSource(file.absolutePath)
            next.setOnCompletionListener { release() }
            next.prepare()
            next.start()
            player = next
            true
        } catch (e: Exception) {
            next.release()
            ConsoleLogger.log(ConsoleLogger.Level.ERROR, "voice", "playback failed: ${e.message}")
            false
        }
    }

    private fun release() {
        player?.release()
        player = null
    }

    private fun askConsent(file: Picked) {
        app.dialog(s(R.string.clone_consent_title)).setMessage(R.string.clone_consent)
            .setPositiveButton(R.string.clone_consent_yes) { _, _ -> clone(file) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun clone(file: Picked) {
        app.job(id(R.id.btnCloneVoice), cloneStatus, R.string.working_clone) {
            val fields = mapOf("name" to file.name.substringBeforeLast('.').take(40).ifBlank { "Voice" },
                "language" to "en", "consent" to "true")
            val reply = withContext(Dispatchers.IO) {
                ApiClient.upload("${ApiClient.base()}/v1/audio/voices/clone", fields, file.name, "audio/*") {
                    app.contentResolver.openInputStream(file.uri)
                }
            }
            if (reply.ok && reply.json?.optString("source") == "cloned") {
                cloneStatus.text = s(R.string.done_clone, reply.json?.optString("name").orEmpty())
                onShown()
            } else {
                cloneStatus.text = app.failure(reply)
            }
        }
    }

    override fun onStop() = release()
    override fun onDestroy() = release()

    private companion object { const val SYSTEM = "system" }
}
