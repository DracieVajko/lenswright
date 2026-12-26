package eu.dracievajko.lenswright

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Local chat with a resident GGUF model, document attachments and document
 * export. The loading policy and memory verdict come from [LlmPlanner]; the
 * process and SSE client from [LocalLlmEngine].
 */
class LocalLlmActivity : AppCompatActivity() {

    private data class Attachment(
        val name: String,
        val text: String?,
        val imageBase64: String?,
    )

    private data class Bubble(val content: TextView, val thinking: TextView?)

    private lateinit var settings: LocalLlmSettingsValues
    private var budget: LlmBudget? = null
    private var model: LocalModel? = null
    private var meta: GgufMeta? = null
    private var resolved: LlmResolved? = null
    private var conversationId: String = LlmChatStore.newId()
    private val turns = mutableListOf<ChatTurnRecord>()
    private var attachment: Attachment? = null
    private var generating = false
    private var pickingModel = false
    private val cancelFlag = AtomicBoolean(false)

    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var progress: ProgressBar
    private lateinit var messagesBox: LinearLayout
    private lateinit var messageScroll: ScrollView
    private lateinit var attachmentRow: TextView
    private lateinit var input: EditText
    private lateinit var sendButton: MaterialButton
    private lateinit var unloadButton: MaterialButton
    private lateinit var attachButton: MaterialButton
    private var streaming: Bubble? = null

    private val openDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            // Reset it even when nothing was picked, or the next attachment would be imported as a model.
            val forModel = pickingModel
            pickingModel = false
            if (uri == null) return@registerForActivityResult
            if (forModel) {
                importModel(uri)
            } else {
                loadAttachment(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = LocalLlmSettings.load(this)
        budget = LlmBudget.probe(this)
        buildUi()
        if (LocalLlmEngine.isRunning() && LocalLlmEngine.loadedModel() != null) {
            adoptRunningModel()
        } else {
            refreshStatus()
            promptForModelIfNone()
        }
    }

    override fun onResume() {
        super.onResume()
        // The idle unloader may have released the model while this screen was
        // in the background; show the real state instead of the stale one.
        refreshStatus()
    }

    override fun onDestroy() {
        cancelFlag.set(true)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (generating) {
            cancelFlag.set(true)
            return
        }
        super.onBackPressed()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        val bg = ContextCompat.getColor(this, R.color.lenswright_bg)
        val text = ContextCompat.getColor(this, R.color.lenswright_text)
        val muted = ContextCompat.getColor(this, R.color.lenswright_muted)
        val border = ContextCompat.getColor(this, R.color.lenswright_border)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            fitsSystemWindows = true
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(10), dp(6))
        }
        top.addView(TextView(this).apply {
            this.text = getString(R.string.chat_screen)
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(text)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(smallButton(getString(R.string.chat_new)) { newChat() })
        top.addView(smallButton(getString(R.string.chat_history)) { showHistory() })
        root.addView(top)

        val statusCard = MaterialCardView(this).apply {
            setCardBackgroundColor(ContextCompat.getColor(this@LocalLlmActivity, R.color.lenswright_panel))
            strokeColor = border
            strokeWidth = dp(1)
            radius = dp(18).toFloat()
            cardElevation = 0f
        }
        val statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        statusTitle = TextView(this).apply {
            setText(R.string.chat_no_model)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(text)
        }
        statusDetail = TextView(this).apply {
            textSize = 14f
            setTextColor(muted)
            setPadding(0, dp(3), 0, 0)
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        actions.addView(smallButton(getString(R.string.chat_model)) { showModelPicker() })
        actions.addView(smallButton(getString(R.string.tab_settings)) { showSettings() })
        actions.addView(smallButton(getString(R.string.chat_details)) { showDiagnostics() })
        unloadButton = smallButton(getString(R.string.chat_unload)) {
            LocalLlmEngine.stop()
            model = null
            meta = null
            resolved = null
            refreshStatus()
            toast(getString(R.string.chat_unloaded))
        }
        actions.addView(unloadButton)
        statusBox.addView(statusTitle)
        statusBox.addView(statusDetail)
        statusBox.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        // Scrolls when the labels do not fit, for example with a large font.
        statusBox.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(actions)
        })
        statusCard.addView(statusBox)
        root.addView(statusCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(dp(12), dp(4), dp(12), dp(6)) })

        messageScroll = ScrollView(this).apply { isFillViewport = true }
        messagesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        messageScroll.addView(messagesBox)
        root.addView(messageScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
        ))

        attachmentRow = TextView(this).apply {
            textSize = 14f
            setTextColor(muted)
            visibility = View.GONE
            setPadding(dp(16), dp(2), dp(16), dp(2))
        }
        root.addView(attachmentRow)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(10), dp(4), dp(10), dp(10))
        }
        attachButton = smallButton(getString(R.string.chat_attach)) { pickAttachment() }
        input = layoutInflater.inflate(R.layout.item_chat_input, inputRow, false) as EditText
        sendButton = MaterialButton(this).apply {
            setText(R.string.chat_send)
            textSize = 14f
            setOnClickListener { sendOrStop() }
        }
        inputRow.addView(attachButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { rightMargin = dp(6) })
        inputRow.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { rightMargin = dp(6) })
        inputRow.addView(sendButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        root.addView(inputRow)

        setContentView(root)
        renderMessages()
    }

    private fun smallButton(label: String, onClick: () -> Unit): MaterialButton =
        (layoutInflater.inflate(R.layout.item_small_button, null) as MaterialButton).apply {
            text = label
            minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(8) }
            minWidth = dp(48)
            setPadding(dp(10), 0, dp(10), 0)
            insetTop = 0
            insetBottom = 0
            setOnClickListener { onClick() }
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun refreshStatus() {
        val running = LocalLlmEngine.isRunning()
        val m = if (running) (model ?: LocalLlmEngine.loadedModel()) else null
        statusTitle.text = when {
            running && m != null -> m.displayName
            LocalLlmEngine.isStarting() -> getString(R.string.chat_loading)
            else -> getString(R.string.chat_no_model)
        }
        val b = budget ?: LlmBudget.probe(this)
        val detail = StringBuilder()
        detail.append(getString(R.string.chat_memory, LlmPlanner.human(b.totalRam), LlmPlanner.human(b.safeBudget)))
        if (m != null) {
            detail.append("\n").append(LlmPlanner.human(m.sizeBytes))
            if (m.hasVision) detail.append(" · ").append(getString(R.string.chat_vision))
        }
        if (!running && !LocalLlmEngine.isStarting() && LocalLlmEngine.error().isNotBlank()) {
            detail.append("\n").append(LocalLlmEngine.error().lineSequence().firstOrNull().orEmpty())
        }
        statusDetail.text = detail
        progress.visibility = if (LocalLlmEngine.isStarting()) View.VISIBLE else View.GONE
        sendButton.text = getString(if (generating) R.string.btn_stop else R.string.chat_send)
        sendButton.isEnabled = generating || running
        unloadButton.visibility = if (running) View.VISIBLE else View.GONE
    }

    private fun renderMessages() {
        messagesBox.removeAllViews()
        streaming = null
        if (turns.isEmpty()) {
            messagesBox.addView(TextView(this).apply {
                text = getString(R.string.chat_empty)
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@LocalLlmActivity, R.color.lenswright_muted))
                setPadding(dp(4), dp(16), dp(4), dp(16))
            })
            return
        }
        for ((index, turn) in turns.withIndex()) {
            val bubble = addBubble(turn)
            if (!turn.done && index == turns.lastIndex && turn.role == "assistant") {
                streaming = bubble
            }
        }
        scrollDown()
    }

    private fun addBubble(turn: ChatTurnRecord): Bubble {
        val user = turn.role == "user"
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (user) Gravity.END else Gravity.START
            setPadding(0, dp(3), 0, dp(3))
        }
        val card = MaterialCardView(this).apply {
            setCardBackgroundColor(
                ContextCompat.getColor(
                    this@LocalLlmActivity,
                    if (user) R.color.lenswright_panel2 else R.color.lenswright_panel,
                ),
            )
            strokeColor = ContextCompat.getColor(this@LocalLlmActivity, R.color.lenswright_border)
            strokeWidth = dp(1)
            radius = dp(18).toFloat()
            cardElevation = 0f
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        box.addView(TextView(this).apply {
            text = getString(if (user) R.string.chat_you else R.string.chat_assistant)
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@LocalLlmActivity, R.color.lenswright_muted))
        })
        var thinkingView: TextView? = null
        if (turn.thinking.isNotBlank()) {
            thinkingView = TextView(this).apply {
                text = turn.thinking.take(4000)
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@LocalLlmActivity, R.color.lenswright_muted))
                setPadding(0, dp(4), 0, dp(4))
                setTypeface(typeface, Typeface.ITALIC)
            }
            box.addView(thinkingView)
        }
        val content = TextView(this).apply {
            text = displayText(turn.content)
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@LocalLlmActivity, R.color.lenswright_text))
            setTextIsSelectable(true)
            setPadding(0, dp(3), 0, 0)
        }
        box.addView(content)
        if (!user && turn.done && turn.content.isNotBlank()) {
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(smallButton(getString(R.string.action_copy)) {
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("answer", turn.content))
                toast(getString(R.string.copied))
            })
            actions.addView(smallButton(getString(R.string.chat_save_as)) { saveAnswer(turn.content) })
            box.addView(actions)
        }
        card.addView(box)
        row.addView(card, LinearLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.86f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        messagesBox.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        return Bubble(content, thinkingView)
    }

    private fun displayText(value: String): String {
        if (value.length <= 2400) return value
        return value.take(2400) + "\n\n… " + getString(R.string.chat_more_text, value.length - 2400)
    }

    private fun scrollDown() {
        messageScroll.post { messageScroll.fullScroll(View.FOCUS_DOWN) }
    }

    // ------------------------------------------------------------ model flow

    private fun promptForModelIfNone() {
        if (LocalLlmEngine.available(this) && LocalLlmEngine.installed(this).isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.chat_no_file))
                .setMessage(
                    getString(R.string.chat_no_file_text),
                )
                .setPositiveButton(R.string.chat_import) {
                    _, _ ->
                    pickingModel = true
                    openDocument.launch(arrayOf("application/octet-stream", "application/x-gguf", "*/*"))
                }
                .setNegativeButton(R.string.action_later, null)
                .show()
        }
    }

    private fun showModelPicker() {
        val models = LocalLlmEngine.installed(this)
        val labels = ArrayList<String>()
        models.forEach { labels.add("${it.displayName}\n${LlmPlanner.human(it.sizeBytes)}${if (it.hasVision) " · " + getString(R.string.chat_vision) else ""}") }
        labels.add(getString(R.string.chat_import))
        if (LocalLlmEngine.isRunning()) labels.add(getString(R.string.chat_unload))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.tab_models)
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which < models.size -> analyzeModel(models[which])
                    which == models.size -> {
                        pickingModel = true
                        openDocument.launch(arrayOf("application/octet-stream", "application/x-gguf", "*/*"))
                    }
                    else -> {
                        LocalLlmEngine.stop()
                        model = null
                        meta = null
                        resolved = null
                        refreshStatus()
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun importModel(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            // provider may not grant persistable access
        }
        statusDetail.text = getString(R.string.model_importing)
        progress.visibility = View.VISIBLE
        Thread {
            try {
                val imported = LocalLlmEngine.importToModels(this, uri) { done, total ->
                    runOnUiThread {
                        statusDetail.text = if (total > 0) {
                            getString(R.string.chat_copied_of, LlmPlanner.human(done), LlmPlanner.human(total))
                        } else {
                            getString(R.string.chat_copied, LlmPlanner.human(done))
                        }
                    }
                }
                runOnUiThread {
                    progress.visibility = View.GONE
                    analyzeModel(imported)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progress.visibility = View.GONE
                    refreshStatus()
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.chat_import_failed)
                        .setMessage(e.message ?: e.javaClass.simpleName)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }.start()
    }

    /**
     * Read the header, build a footprint verdict and only then offer Load.
     */
    private fun analyzeModel(candidate: LocalModel) {
        if (!LocalLlmEngine.available(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.chat_engine_missing)
                .setMessage(
                    getString(R.string.chat_engine_missing_text),
                )
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        statusDetail.text = getString(R.string.chat_checking)
        progress.visibility = View.VISIBLE
        Thread {
            val parsed = runCatching { GgufReader.read(candidate.model) }
            runOnUiThread {
                progress.visibility = View.GONE
                val m = parsed.getOrNull()
                val b = budget ?: LlmBudget.probe(this).also { budget = it }
                val cfg = LlmPlanner.resolve(b, m, settings.planner)
                val estimate = if (cfg.mode == LlmLoadMode.MOE_STREAM && m != null) {
                    LlmPlanner.estimateMoeStream(b, m, cfg.context, cfg.batch)
                } else if (m != null) {
                    LlmPlanner.estimate(m, cfg.context, cfg.batch)
                } else null
                val verdict = if (m != null && estimate != null) {
                    LlmPlanner.classify(b, m, estimate, cfg.mode)
                } else null
                val text = buildString {
                    append(candidate.displayName).append(" · ").append(LlmPlanner.human(candidate.sizeBytes)).append("\n\n")
                    append(getString(verdictText(verdict?.status))).append("\n\n")
                    append(getString(R.string.chat_technical)).append('\n')
                    if (m != null) {
                        append("Architecture: ").append(m.architecture.ifBlank { "unknown" }).append('\n')
                        append("Quantization: ").append(m.quant.ifBlank { "unknown" }).append('\n')
                        append("Parameters: ").append(params(m.nParams)).append('\n')
                        append("Layers: ").append(m.nLayers).append(" · ctx train ").append(m.nCtxTrain)
                            .append(" · embd ").append(m.nEmbd).append(" · vocab ").append(m.nVocab).append('\n')
                        if (m.isMoe) {
                            append("MoE: ").append(m.expertUsedCount.takeIf { it > 0 } ?: "?").append(" of ")
                                .append(m.expertCount).append(" experts/token · expert bytes ")
                                .append(LlmPlanner.human(m.expertBytes)).append('\n')
                        }
                        append("Chat template: ").append(if (m.hasChatTemplate) "embedded" else "fallback").append('\n')
                    } else {
                        append("GGUF header could not be read: ").append(parsed.exceptionOrNull()?.message).append('\n')
                    }
                    append("\nDevice: ").append(LlmPlanner.human(b.totalRam)).append(" RAM · safe budget ")
                        .append(LlmPlanner.human(b.safeBudget)).append(" · ").append(b.cpuCores).append(" CPUs\n")
                    if (estimate != null) {
                        append("Estimate: weights ").append(LlmPlanner.human(estimate.weights))
                            .append(" · KV ").append(LlmPlanner.human(estimate.kv))
                            .append(" · compute ").append(LlmPlanner.human(estimate.compute))
                            .append(" · total ").append(LlmPlanner.human(estimate.total)).append('\n')
                    }
                    append("Config: ").append(cfg.mode.label).append(" · threads ").append(cfg.threads)
                        .append(" · ctx ").append(cfg.context).append(" · batch ").append(cfg.batch)
                        .append('/').append(cfg.ubatch).append('\n')
                    if (verdict != null) {
                        append("\nVerdict: ").append(verdict.status.label).append('\n')
                        verdict.reasons.forEach { append("• ").append(it).append('\n') }
                    }
                }
                val dialog = MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.chat_load_title)
                    .setMessage(text)
                    .setPositiveButton(R.string.chat_load, null)
                    .setNegativeButton(R.string.action_cancel, null)
                    .create()
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled =
                        verdict == null || !verdict.status.loadBlocked || cfg.mode == LlmLoadMode.LAYER_OFFLOAD || cfg.mode == LlmLoadMode.MOE_STREAM
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        dialog.dismiss()
                        startEngine(candidate, m, cfg)
                    }
                }
                dialog.show()
            }
        }.start()
    }

    private fun startEngine(candidate: LocalModel, parsed: GgufMeta?, cfg: LlmResolved) {
        val spans = parsed?.layerSpans() ?: LongArray(0)
        val residency = when {
            !settings.planner.layerHints -> 0
            cfg.mode == LlmLoadMode.LOW_MEMORY -> 2
            else -> 1
        }
        progress.visibility = View.VISIBLE
        statusDetail.text = getString(R.string.chat_loading)
        Thread {
            val error = LocalLlmEngine.start(
                this, candidate, cfg, spans, residency,
            ) { stage ->
                ConsoleLogger.log(ConsoleLogger.Level.INFO, "chat", stage)
            }
            runOnUiThread {
                progress.visibility = View.GONE
                if (error == null) {
                    model = candidate
                    meta = parsed
                    resolved = cfg
                    turns.clear()
                    conversationId = LlmChatStore.newId()
                    attachment = null
                    attachmentRow.visibility = View.GONE
                    renderMessages()
                    refreshStatus()
                    toast(getString(R.string.chat_ready))
                } else {
                    refreshStatus()
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.chat_load_failed)
                        .setMessage(error)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }.start()
    }

    private fun adoptRunningModel() {
        val loaded = LocalLlmEngine.loadedModel() ?: return
        model = loaded
        Thread {
            val parsed = runCatching { GgufReader.read(loaded.model) }.getOrNull()
            runOnUiThread {
                meta = parsed
                val b = budget ?: LlmBudget.probe(this).also { budget = it }
                resolved = LlmPlanner.resolve(b, parsed, settings.planner)
                refreshStatus()
            }
        }.start()
    }

    // -------------------------------------------------------------- chatting

    private fun pickAttachment() {
        openDocument.launch(arrayOf("*/*"))
    }

    private fun loadAttachment(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
        statusDetail.text = getString(R.string.chat_reading)
        progress.visibility = View.VISIBLE
        Thread {
            try {
                val name = queryName(uri) ?: uri.lastPathSegment ?: "attachment"
                val ext = name.substringAfterLast('.', "").lowercase()
                val bytes = contentResolver.openInputStream(uri)?.use {
                    readLimited(it, 32L * 1024 * 1024)
                } ?: throw IllegalArgumentException(getString(R.string.error_read_file))
                val loaded = when {
                    ext in setOf("jpg", "jpeg", "png", "webp", "bmp") ->
                        decodeAndOcr(name, bytes)
                    ext == "pdf" -> {
                        if (bytes.size > 32 * 1024 * 1024) throw IllegalArgumentException(getString(R.string.chat_too_large, 32))
                        val text = PdfText.extract(this, bytes)
                        if (text.isBlank()) throw IllegalArgumentException(
                            getString(R.string.chat_scan),
                        )
                        Attachment(name, text.take(120_000), null)
                    }
                    else -> {
                        val doc = DocumentText.extract(bytes, ext)
                            ?: throw IllegalArgumentException(getString(R.string.chat_unsupported, ext))
                        Attachment(name, doc.text.take(120_000), null)
                    }
                }
                runOnUiThread {
                    progress.visibility = View.GONE
                    attachment = loaded
                    attachmentRow.visibility = View.VISIBLE
                    attachmentRow.text = getString(R.string.chat_attached, loaded.name)
                    attachmentRow.setOnClickListener {
                        attachment = null
                        attachmentRow.visibility = View.GONE
                    }
                    refreshStatus()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progress.visibility = View.GONE
                    refreshStatus()
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.chat_attach_failed)
                        .setMessage(e.message ?: e.javaClass.simpleName)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }.start()
    }

    private fun queryName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
        }
    }.getOrNull()

    private fun readLimited(input: java.io.InputStream, max: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1 shl 20)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > max) throw IllegalArgumentException(getString(R.string.chat_too_large, (max / (1024 * 1024)).toInt()))
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun decodeAndOcr(name: String, bytes: ByteArray): Attachment {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 2000) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: throw IllegalArgumentException(getString(R.string.error_read_file))
        return try {
            val text = ImageText.recognize(this, bitmap).trim()
            if (text.isBlank()) {
                throw IllegalArgumentException(
                    getString(R.string.chat_no_text),
                )
            }
            Attachment(name, text.take(120_000), null)
        } finally {
            bitmap.recycle()
        }
    }

    private fun sendOrStop() {
        if (generating) {
            cancelFlag.set(true)
            LocalLlmEngine.cancel()
            sendButton.text = getString(R.string.video_stopping)
            return
        }
        if (!LocalLlmEngine.isRunning()) {
            toast(getString(R.string.chat_load_first))
            showModelPicker()
            return
        }
        val typed = input.text.toString().trim()
        val a = attachment
        if (typed.isEmpty() && a == null) return

        var content = typed
        if (a?.text != null) {
            content = "Attached document: ${a.name}\n\n${a.text}\n\n---\n\n$typed"
        }
        if (content.isBlank() && a != null) content = "[Image attached: ${a.name}]"
        val userTurn = ChatTurnRecord("user", content, true, imageBase64 = a?.imageBase64)
        turns.add(userTurn)
        val assistantIndex = turns.size
        turns.add(ChatTurnRecord("assistant", "", done = false))
        input.setText("")
        attachment = null
        attachmentRow.visibility = View.GONE
        generating = true
        cancelFlag.set(false)
        refreshStatus()
        renderMessages()
        scrollDown()

        val started = System.currentTimeMillis()
        Thread {
            try {
                val request = buildRequestTurns()
                val reply = LocalLlmEngine.chat(
                    request,
                    settings.sampling,
                    onToken = { piece ->
                        runOnUiThread {
                            val current = turns.getOrNull(assistantIndex) ?: return@runOnUiThread
                            turns[assistantIndex] = current.copy(content = current.content + piece)
                            streaming?.content?.append(piece)
                            scrollDown()
                        }
                    },
                    onThinking = { piece ->
                        runOnUiThread {
                            val current = turns.getOrNull(assistantIndex) ?: return@runOnUiThread
                            turns[assistantIndex] = current.copy(thinking = current.thinking + piece)
                            streaming?.thinking?.text = current.thinking.take(4000)
                        }
                    },
                    cancelled = cancelFlag,
                )
                runOnUiThread {
                    generating = false
                    val current = turns.getOrNull(assistantIndex)
                    if (reply == null) {
                        if (current != null) {
                            turns[assistantIndex] = current.copy(done = true)
                        }
                    } else {
                        if (current != null) {
                            turns[assistantIndex] = current.copy(
                                content = reply.text,
                                thinking = reply.thinking,
                                done = true,
                            )
                        }
                    }
                    persist()
                    refreshStatus()
                    renderMessages()
                    val secs = (System.currentTimeMillis() - started) / 1000.0
                    if (reply != null && reply.completionTokens > 0 && secs > 0) {
                        toast("${"%.1f".format(reply.completionTokens / secs)} tok/s")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    generating = false
                    val current = turns.getOrNull(assistantIndex)
                    if (current != null) {
                        turns[assistantIndex] = current.copy(
                            content = current.content.ifBlank { "⚠ ${e.message}" },
                            done = true,
                        )
                    }
                    persist()
                    refreshStatus()
                    renderMessages()
                }
            }
        }.start()
    }

    private fun buildRequestTurns(): List<LlmTurn> {
        val ctx = resolved?.context ?: 2048
        val reserve = settings.sampling.maxTokens.coerceAtMost(ctx / 2)
        val maxChars = max(2000, (ctx - reserve) * 3)
        var used = 0
        val selected = ArrayDeque<ChatTurnRecord>()
        for (turn in turns.asReversed()) {
            if (!turn.done) continue
            if (turn.role == "assistant" && turn.content.isBlank()) continue
            val size = turn.content.length
            if (used + size > maxChars && selected.isNotEmpty()) break
            selected.addFirst(turn)
            used += size
        }
        val out = ArrayList<LlmTurn>(selected.size + 1)
        val system = settings.sampling.systemPrompt.trim()
        if (system.isNotEmpty()) out.add(LlmTurn("system", system))
        for (turn in selected) {
            out.add(LlmTurn(turn.role, turn.content, turn.imageBase64))
        }
        return out
    }

    private fun persist() {
        if (turns.isEmpty()) return
        val conversation = ChatConversation(
            id = conversationId,
            title = LlmChatStore.titleOf(turns),
            updatedAt = System.currentTimeMillis(),
            messages = turns.map { it.copy(imageBase64 = null) },
        )
        runCatching { LlmChatStore.save(this, conversation) }
    }

    // ------------------------------------------------------------- documents

    private fun saveAnswer(text: String) {
        val hasSvg = SvgSanitizer.extract(text) != null
        val formats = if (hasSvg) {
            arrayOf("TXT (.txt)", "Markdown (.md)", "Word (.docx)", "PDF (.pdf)", "SVG (.svg)")
        } else {
            arrayOf("TXT (.txt)", "Markdown (.md)", "Word (.docx)", "PDF (.pdf)")
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.chat_save_as)
            .setItems(formats) { _, which ->
                val format = when (which) {
                    0 -> "txt"
                    1 -> "md"
                    2 -> "docx"
                    3 -> "pdf"
                    else -> "svg"
                }
                Thread {
                    try {
                        if (format == "svg") {
                            val raw = SvgSanitizer.extract(text)
                                ?: throw IllegalArgumentException(getString(R.string.chat_no_svg))
                            val clean = SvgSanitizer.sanitize(raw)
                            val stored = OutputStore.store(
                                this, "image", "svg", clean.toByteArray(),
                                rid = "chat",
                                meta = mapOf("source" to "local-llm", "format" to "svg", "sanitized" to true),
                            )
                            runOnUiThread {
                                toast(getString(R.string.saved_to_downloads))
                            }
                        } else {
                            val title = LlmChatStore.titleOf(turns)
                            val doc = DocumentText.create(format, title, text)
                            val stored = OutputStore.store(
                                this, "text", DocumentText.extensionOf(doc.filename), doc.bytes,
                                rid = "chat",
                                meta = mapOf("source" to "local-llm", "format" to format),
                            )
                            runOnUiThread {
                                toast(getString(R.string.saved_to_downloads))
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread { toast(getString(R.string.error_with_reason, e.message.orEmpty())) }
                    }
                }.start()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // -------------------------------------------------------------- settings

    private fun showSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(6), dp(18), dp(6))
        }
        val auto = MaterialSwitch(this).apply {
            text = getString(R.string.chat_auto)
            isChecked = settings.planner.auto
        }
        box.addView(auto)
        val threads = field(box, getString(R.string.chat_threads), settings.planner.threads.toString(), numeric = true)
        val context = field(box, getString(R.string.chat_context), settings.planner.context.toString(), numeric = true)
        val batch = field(box, getString(R.string.chat_batch), settings.planner.batch.toString(), numeric = true)
        val lowMem = MaterialSwitch(this).apply {
            text = getString(R.string.chat_low_memory)
            isChecked = settings.planner.lowMemory
        }
        val modeLabel = TextView(this).apply {
            text = getString(R.string.chat_mode)
            textSize = 14f
            setPadding(0, dp(10), 0, dp(2))
        }
        val modeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@LocalLlmActivity,
                R.layout.item_spinner_row,
                LlmLoadMode.entries.map { getString(modeText(it)) },
            )
            setSelection(settings.planner.loadMode.ordinal.coerceIn(0, LlmLoadMode.entries.size - 1))
        }
        val thinking = MaterialSwitch(this).apply {
            text = getString(R.string.chat_reasoning)
            isChecked = settings.sampling.thinking
        }
        val layerHints = MaterialSwitch(this).apply {
            text = getString(R.string.chat_hints)
            isChecked = settings.planner.layerHints
        }
        box.addView(lowMem)
        box.addView(modeLabel)
        box.addView(modeSpinner)
        box.addView(layerHints)
        box.addView(thinking)
        val temp = field(box, getString(R.string.chat_temperature), settings.sampling.temperature.toString(), decimal = true)
        val topP = field(box, getString(R.string.chat_top_p), settings.sampling.topP.toString(), decimal = true)
        val topK = field(box, getString(R.string.chat_top_k), settings.sampling.topK.toString(), numeric = true)
        val repeat = field(box, getString(R.string.chat_repeat), settings.sampling.repeatPenalty.toString(), decimal = true)
        val repeatLast = field(box, getString(R.string.chat_repeat_window), settings.sampling.repeatLastN.toString(), numeric = true)
        val maxTokens = field(box, getString(R.string.chat_max_tokens), settings.sampling.maxTokens.toString(), numeric = true)
        val system = field(box, getString(R.string.chat_system), settings.sampling.systemPrompt, multiline = true)

        val scroll = ScrollView(this).apply { addView(box) }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.tab_settings)
            .setView(scroll)
            .setPositiveButton(R.string.action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                settings = LocalLlmSettingsValues(
                    planner = LlmPrefs(
                        auto = auto.isChecked,
                        threads = threads.text.toString().trim().toIntOrNull() ?: 0,
                        context = context.text.toString().trim().toIntOrNull() ?: 0,
                        batch = batch.text.toString().trim().toIntOrNull() ?: 0,
                        lowMemory = lowMem.isChecked,
                        loadMode = LlmLoadMode.entries[modeSpinner.selectedItemPosition],
                        layerHints = layerHints.isChecked,
                    ),
                    sampling = settings.sampling.copy(
                        maxTokens = (maxTokens.text.toString().trim().toIntOrNull() ?: 1024).coerceIn(16, 8192),
                        temperature = (temp.text.toString().trim().toDoubleOrNull() ?: 0.7).coerceIn(0.0, 2.0),
                        topP = (topP.text.toString().trim().toDoubleOrNull() ?: 0.9).coerceIn(0.05, 1.0),
                        topK = (topK.text.toString().trim().toIntOrNull() ?: 40).coerceIn(0, 200),
                        repeatPenalty = (repeat.text.toString().trim().toDoubleOrNull() ?: 1.1).coerceIn(1.0, 2.0),
                        repeatLastN = (repeatLast.text.toString().trim().toIntOrNull() ?: 64).coerceIn(0, 1024),
                        thinking = thinking.isChecked,
                        systemPrompt = system.text.toString(),
                    ),
                )
                LocalLlmSettings.save(this, settings)
                if (LocalLlmEngine.isRunning()) {
                    toast(getString(R.string.chat_reload))
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun field(
        parent: LinearLayout,
        label: String,
        value: String,
        numeric: Boolean = false,
        decimal: Boolean = false,
        multiline: Boolean = false,
    ): TextInputEditText {
        val wrap = TextInputLayout(this).apply {
            hint = label
            setPadding(0, dp(4), 0, 0)
        }
        val edit = TextInputEditText(this).apply {
            setText(value)
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
            if (decimal) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (multiline) {
                minLines = 2
                maxLines = 5
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                gravity = Gravity.TOP
            }
        }
        wrap.addView(edit)
        parent.addView(wrap)
        return edit
    }

    // ------------------------------------------------------------ diagnostics

    private fun showDiagnostics() {
        val b = budget ?: LlmBudget.probe(this)
        val m = meta
        val cfg = resolved
        val text = buildString {
            append("DEVICE\n")
            append("RAM: ").append(LlmPlanner.human(b.totalRam))
                .append(" · available ").append(LlmPlanner.human(b.availRam)).append('\n')
            append("Safe budget: ").append(LlmPlanner.human(b.safeBudget))
                .append(" · available budget ").append(LlmPlanner.human(b.availBudget)).append('\n')
            append("CPU: ").append(b.cpuCores).append(" × ").append(b.abi)
                .append(" · Android ").append(b.apiLevel).append('\n')
            append("Storage free: ").append(LlmPlanner.human(b.storageFree)).append('\n')
            append("\nENGINE\n")
            append("Binary: ").append(if (LocalLlmEngine.available(this@LocalLlmActivity)) "bundled" else "missing").append('\n')
            append("Running: ").append(LocalLlmEngine.isRunning())
                .append(" · resident JNI engine\n")
            if (LocalLlmEngine.error().isNotBlank()) {
                append("Last error: ").append(LocalLlmEngine.error()).append('\n')
            }
            m?.let {
                append("\nMODEL\n")
                append("Architecture: ").append(it.architecture).append(" · ").append(it.quant).append('\n')
                append("Layers: ").append(it.nLayers).append(" · ctx train ").append(it.nCtxTrain)
                    .append(" · embd ").append(it.nEmbd).append(" · vocab ").append(it.nVocab).append('\n')
                append("Weights: ").append(LlmPlanner.human(it.weightsBytes))
                    .append(" · experts ").append(LlmPlanner.human(it.expertBytes))
                    .append(" · active ").append(LlmPlanner.human(it.activeBytes)).append('\n')
                append("KV/token: ").append(it.kvBytesPerToken).append(" bytes\n")
            }
            cfg?.let {
                val est = if (m != null && it.mode == LlmLoadMode.MOE_STREAM) {
                    LlmPlanner.estimateMoeStream(b, m, it.context, it.batch)
                } else if (m != null) {
                    LlmPlanner.estimate(m, it.context, it.batch)
                } else null
                append("\nCONFIG\n")
                append("Mode: ").append(it.mode.label).append(" · threads ").append(it.threads)
                    .append(" · ctx ").append(it.context).append(" · batch ").append(it.batch)
                    .append('/').append(it.ubatch).append(" · low memory ").append(it.lowMemory).append('\n')
                if (est != null && m != null) {
                    append("Weights ").append(LlmPlanner.human(est.weights))
                        .append(" · KV ").append(LlmPlanner.human(est.kv))
                        .append(" · compute ").append(LlmPlanner.human(est.compute))
                        .append(" · total ").append(LlmPlanner.human(est.total)).append('\n')
                    val verdict = LlmPlanner.classify(b, m, est, it.mode)
                    append("Verdict: ").append(verdict.status.label).append('\n')
                }
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.chat_details)
            .setMessage(text)
            .setPositiveButton(R.string.action_close, null)
            .setNeutralButton(R.string.action_refresh) { _, _ -> showDiagnostics() }
            .show()
    }

    // --------------------------------------------------------------- history

    private fun showHistory() {
        val chats = LlmChatStore.list(this)
        if (chats.isEmpty()) {
            toast(getString(R.string.chat_no_history))
            return
        }
        val labels = chats.map {
            "${it.title}\n${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(it.updatedAt))}"
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.chat_history)
            .setItems(labels) { _, which ->
                val chat = chats[which]
                conversationId = chat.id
                turns.clear()
                turns.addAll(chat.messages)
                renderMessages()
            }
            .setNeutralButton(R.string.chat_delete) { _, _ ->
                LlmChatStore.delete(this, conversationId)
                newChat()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun newChat() {
        if (generating) cancelFlag.set(true)
        turns.clear()
        conversationId = LlmChatStore.newId()
        attachment = null
        attachmentRow.visibility = View.GONE
        renderMessages()
    }

    /** What the memory estimate means for the user. */
    private fun verdictText(status: LlmVerdictStatus?): Int = when (status) {
        LlmVerdictStatus.RUNNABLE -> R.string.verdict_good
        LlmVerdictStatus.LOW_MEMORY -> R.string.verdict_tight
        LlmVerdictStatus.HEAVY, LlmVerdictStatus.NOT_RECOMMENDED -> R.string.verdict_heavy
        LlmVerdictStatus.UNSAFE -> R.string.verdict_too_big
        LlmVerdictStatus.OFFLOAD, LlmVerdictStatus.MOE_STREAM -> R.string.verdict_stream
        LlmVerdictStatus.UNKNOWN, null -> R.string.verdict_unknown
    }

    private fun modeText(mode: LlmLoadMode): Int = when (mode) {
        LlmLoadMode.AUTO -> R.string.accel_auto
        LlmLoadMode.STANDARD -> R.string.quality_standard
        LlmLoadMode.LOW_MEMORY -> R.string.chat_low_memory
        LlmLoadMode.LAYER_OFFLOAD -> R.string.mode_layers
        LlmLoadMode.MOE_STREAM -> R.string.mode_moe
    }

    private fun params(value: Long): String =
        if (value <= 0) "unknown"
        else if (value >= 1_000_000_000L) "%.2fB".format(value / 1_000_000_000.0)
        else if (value >= 1_000_000L) "%.1fM".format(value / 1_000_000.0)
        else value.toString()
}
