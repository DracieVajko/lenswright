package eu.dracievajko.lenswright

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Everything that can be downloaded, grouped by what it is good for, plus the PC's models. */
class ModelsScreen(app: MainActivity, root: View) : Screen(app, root) {
    private class Row(view: View) {
        val name: TextView = view.findViewById(R.id.modelName)
        val meta: TextView = view.findViewById(R.id.modelMeta)
        val action: MaterialButton = view.findViewById(R.id.modelAction)
        val progress: LinearProgressIndicator = view.findViewById(R.id.modelProgress)
    }

    private val inflater: LayoutInflater = app.layoutInflater
    private val list: LinearLayout = id(R.id.modelsContainer)
    private val rows = HashMap<String, Row>()
    private val open = HashSet<String>()
    private var ticker: Job? = null
    private var loading: Job? = null
    private var importName = ""
    private var importKind = "custom"

    private val pick = app.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) import(Picked.of(app, uri))
    }

    init { id<View>(R.id.btnAddModel).setOnClickListener { showAdd() } }

    override fun onShown() {
        render()
        refreshPc()
        ticker?.cancel()
        ticker = app.lifecycleScope.launch {
            while (root.isVisible) {
                updateDownloads()
                delay(1000)
            }
        }
    }

    override fun save(out: Bundle) {
        out.putStringArrayList("models_open", ArrayList(open))
        out.putStringArray("models_import", arrayOf(importName, importKind))
    }

    override fun restore(state: Bundle) {
        open += state.getStringArrayList("models_open").orEmpty()
        state.getStringArray("models_import")?.let { importName = it[0]; importKind = it[1] }
    }

    // --------------------------------------------------------------- list

    fun kindName(kind: String): String = s(when (kind) {
        "audio" -> R.string.kind_audio
        "image" -> R.string.kind_image
        "upscale" -> R.string.kind_upscale
        "vlm" -> R.string.kind_vlm
        "les" -> R.string.kind_les
        "ocr" -> R.string.kind_ocr
        "colorize" -> R.string.kind_colorize
        "tts" -> R.string.kind_tts
        else -> R.string.kind_custom
    })

    private fun catalogueKind(category: String): String? = when (category.lowercase()) {
        "image_generation", "image_generation_editing" -> "image"
        "ocr", "ocr_document_ai" -> "ocr"
        "transcription" -> "audio"
        "vision_language", "vision_language_vision_tasks" -> "vlm"
        "upscaling_restoration", "face_restoration", "colorization" -> "upscale"
        "background_removal", "segmentation" -> "colorize"
        else -> null
    }

    private class Group(val kind: String, val assets: List<ModelAsset>, val links: List<CatalogueModel>, val ready: Int)

    /** Parses the catalogue and looks at the files of every model: never on the main thread. */
    private fun load(): Pair<List<Group>, List<String>> {
        val assets = app.downloader.allAssets()
        val known = assets.map { it.id }.toSet()
        val catalogue = runCatching { Catalogue.loadWithOverlay(app) }.getOrDefault(emptyList())
            .filter { it.id !in known && it.id.replace("-android", "") !in known }
        val groups = ModelCatalog.kinds.map { kind ->
            // Installed models first, so they are easy to find.
            val (ready, others) = assets.filter { it.kind == kind }.partition { app.downloader.isReady(it.id) }
            Group(kind, ready + others, catalogue.filter { catalogueKind(it.category) == kind }, ready.size)
        }
        return groups.filter { it.assets.isNotEmpty() || it.links.isNotEmpty() } to app.downloader.orphanIds().toList()
    }

    private fun render() {
        loading?.cancel()
        loading = app.lifecycleScope.launch {
            val (groups, orphans) = withContext(Dispatchers.IO) { load() }
            show(groups, orphans)
        }
    }

    private fun show(groups: List<Group>, orphans: List<String>) {
        list.removeAllViews()
        rows.clear()
        for (group in groups) {
            val total = group.assets.size + group.links.size
            val count = if (group.ready > 0) s(R.string.models_count_installed, total, group.ready) else "$total"
            section(group.kind, kindName(group.kind), count) { body ->
                group.assets.forEach { asset -> rows[asset.id] = addRow(body).also { bind(asset, it) } }
                group.links.forEach { bindLink(it, addRow(body)) }
            }
        }
        if (orphans.isNotEmpty()) section("orphans", s(R.string.models_obsolete), "${orphans.size}") { body ->
            for (orphan in orphans) addRow(body).apply {
                name.text = ModelCatalog.prettyName(orphan)
                meta.text = s(R.string.model_obsolete, Format.size(app.downloader.installedSizeMb(orphan) * 1_000_000))
                action.setText(R.string.btn_delete)
                action.setOnClickListener { confirmRemove(orphan, name.text.toString()) }
            }
        }
    }

    private fun section(key: String, title: String, count: String, fill: (LinearLayout) -> Unit) {
        val header = inflater.inflate(R.layout.item_model_section, list, false)
        val chevron = header.findViewById<ImageView>(R.id.sectionChevron)
        header.findViewById<TextView>(R.id.sectionTitle).text = title
        header.findViewById<TextView>(R.id.sectionCount).text = count
        val body = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }
        fun show(visible: Boolean, animate: Boolean) {
            // Rows are built on first use: the full list has more than a hundred of them.
            if (visible && body.childCount == 0) fill(body)
            body.isVisible = visible
            ViewCompat.setStateDescription(header, s(if (visible) R.string.expanded else R.string.collapsed))
            val angle = if (visible) 90f else 0f
            if (animate) chevron.animate().rotation(angle).setDuration(150).start() else chevron.rotation = angle
            if (animate && visible) { body.alpha = 0f; body.animate().alpha(1f).setDuration(150).start() }
        }
        header.setOnClickListener {
            val visible = open.add(key) || !open.remove(key)
            show(visible, animate = true)
        }
        list.addView(header)
        list.addView(body)
        show(key in open, animate = false)
    }

    private fun addRow(body: LinearLayout): Row {
        val view = inflater.inflate(R.layout.item_model, body, false)
        body.addView(view)
        return Row(view)
    }

    private fun bind(asset: ModelAsset, row: Row) {
        val state = app.downloader.progress(asset.id)
        val size = if (asset.sizeMb > 0) Format.size(asset.sizeMb * 1_000_000) else s(R.string.size_unknown)
        val active = state != null && state.state in setOf(InstallState.QUEUED, InstallState.DOWNLOADING, InstallState.VERIFYING)
        row.name.text = asset.title
        row.progress.isVisible = active
        row.action.isEnabled = true
        when {
            active -> {
                row.progress.setProgressCompat(state!!.percent, true)
                row.meta.text = when (state.state) {
                    InstallState.VERIFYING -> s(R.string.model_verifying)
                    InstallState.QUEUED -> s(R.string.model_queued)
                    else -> s(R.string.model_downloading, state.percent, Format.size(state.bytesDone), Format.size(state.bytesTotal))
                }
                row.action.setText(R.string.btn_cancel_job)
                row.action.setOnClickListener { app.downloader.cancel(asset.id); bind(asset, row) }
            }
            app.downloader.isReady(asset.id) -> {
                row.meta.text = s(R.string.model_installed, Format.size(app.downloader.installedSizeMb(asset.id) * 1_000_000))
                row.action.setText(R.string.btn_delete)
                row.action.setOnClickListener { confirmRemove(asset.id, asset.title) }
            }
            !asset.hasSource -> {
                row.meta.text = s(R.string.model_no_source, size)
                row.action.setText(R.string.action_download)
                row.action.isEnabled = false
            }
            else -> {
                val notes = mutableListOf(size)
                if (state?.state == InstallState.FAILED) notes += s(R.string.model_failed, state.error.take(160))
                else {
                    if (!asset.runsOnDevice) notes += s(R.string.model_experimental)
                    warning(asset.sizeMb)?.let { notes += it }
                }
                row.meta.text = notes.joinToString("\n")
                row.action.setText(if (state?.state == InstallState.FAILED) R.string.action_retry else R.string.action_download)
                row.action.setOnClickListener { download(asset, row) }
            }
        }
        row.action.contentDescription = "${row.action.text}: ${asset.title}"
    }

    /** A model known to the catalogue that this app cannot install itself. */
    private fun bindLink(model: CatalogueModel, row: Row) {
        row.name.text = model.name
        val licence = model.license.lowercase()
        val restricted = licence.isEmpty() || listOf("non-commercial", "research", "community", "bria",
            "gemma terms", "check", "verify").any { it in licence }
        row.meta.text = listOfNotNull(
            model.downloadGb?.let { String.format(Locale.getDefault(), "%.1f GB", it) } ?: s(R.string.size_unknown),
            s(R.string.model_link_only),
            if (restricted) s(R.string.model_licence_check, model.license.ifBlank { "?" }) else s(R.string.model_licence, model.license),
        ).joinToString("\n")
        val url = model.downloadUrl
        row.action.setText(R.string.model_open_page)
        row.action.contentDescription = "${s(R.string.model_open_page)}: ${model.name}"
        row.action.isEnabled = SettingsScreen.isHttpUrl(url)
        row.action.setOnClickListener { app.start(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    /** Large models may not fit into this phone's memory. The download stays possible. */
    private fun warning(sizeMb: Long): String? {
        val info = ActivityManager.MemoryInfo()
        (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        val ram = info.totalMem / 1_000_000
        return when {
            ram <= 0 || sizeMb * 2 < ram -> null
            sizeMb >= ram -> s(R.string.model_too_big, Format.size(info.totalMem))
            else -> s(R.string.model_big, Format.size(info.totalMem))
        }
    }

    private fun download(asset: ModelAsset, row: Row) {
        try {
            app.downloader.enqueue(asset)
            bind(asset, row)
        } catch (e: Exception) {
            app.toast(s(R.string.error_with_reason, e.message.orEmpty()))
        }
    }

    private fun updateDownloads() {
        var finished = false
        for ((id, row) in rows) {
            val state = app.downloader.progress(id)?.state ?: continue
            if (state !in setOf(InstallState.QUEUED, InstallState.DOWNLOADING, InstallState.VERIFYING) && !row.progress.isVisible) continue
            if (state == InstallState.DONE) finished = true
            app.downloader.findAsset(id)?.let { bind(it, row) }
        }
        if (finished) render()
    }

    private fun confirmRemove(id: String, name: String) {
        val size = Format.size(app.downloader.installedSizeMb(id) * 1_000_000)
        app.confirmDelete(s(R.string.model_delete_title, name), s(R.string.model_delete_message, size)) {
            app.lifecycleScope.launch {
                val removed = withContext(Dispatchers.IO) { app.downloader.uninstall(id) }
                if (!removed) toast(R.string.error_delete)
                app.modelsChanged()
            }
        }
    }

    // ---------------------------------------------------------------- add

    private fun showAdd() {
        val view = inflater.inflate(R.layout.dialog_add_model, null)
        val nameField = view.findViewById<EditText>(R.id.addModelName)
        val urlField = view.findViewById<EditText>(R.id.addModelUrl)
        val urlLayout = view.findViewById<TextInputLayout>(R.id.addModelUrlLayout)
        val kind = view.findViewById<Spinner>(R.id.addModelKind)
        kind.options((ModelCatalog.kinds.filter { it != "les" }).map { SpinnerItem(it, kindName(it)) }, "custom")
        val dialog = app.dialog(s(R.string.btn_add_model)).setView(view)
            .setPositiveButton(R.string.action_download, null)
            .setNeutralButton(R.string.model_from_phone) { _, _ ->
                importName = nameField.text.toString().trim()
                importKind = kind.choice
                app.launchPicker(pick, arrayOf("*/*"))
            }
            .setNegativeButton(R.string.action_cancel, null)
            .create()
        dialog.setOnShowListener {
            // Stay open on a mistake, so nothing typed is lost.
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = urlField.text.toString().trim()
                val name = nameField.text.toString().trim()
                    .ifBlank { url.substringAfterLast('/').substringBefore('?').substringBeforeLast('.') }
                if (!ResumableDownload.isAllowedSource(url)) { urlLayout.error = s(R.string.error_model_url); return@setOnClickListener }
                try {
                    app.downloader.addCustom(name, kind.choice, url)
                    open += kind.choice
                    dialog.dismiss()
                    render()
                } catch (e: Exception) {
                    urlLayout.error = e.message
                }
            }
        }
        dialog.show()
    }

    private fun import(file: Picked) {
        app.lifecycleScope.launch {
            toast(R.string.model_importing)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val input = app.contentResolver.openInputStream(file.uri) ?: throw java.io.IOException(s(R.string.error_read_file))
                    input.use {
                        app.downloader.importLocalStream(
                            name = importName.ifBlank { file.name.substringBeforeLast('.') }, kind = importKind,
                            engine = LocalImportPlan.engineFor(importKind, file.name), fileName = file.name,
                            input = it, declaredBytes = Files.size(app, file.uri))
                    }
                }
            }
            result.onSuccess { open += it.kind; app.toast(s(R.string.model_imported, it.title)) }
                .onFailure { app.toast(s(R.string.error_with_reason, it.message.orEmpty())) }
            app.modelsChanged()
        }
    }

    // ----------------------------------------------------------------- PC

    private fun refreshPc() {
        val card: View = id(R.id.cardPcModels)
        card.isVisible = AppConfig.activeBaseUrl().isNotBlank()
        if (!card.isVisible) return
        id<View>(R.id.btnRefreshPcModels).setOnClickListener { refreshPc() }
        val status: TextView = id(R.id.pcModelsStatus)
        val box: LinearLayout = id(R.id.pcModelsContainer)
        if (box.childCount == 0) status.setText(R.string.pc_models_loading)
        app.lifecycleScope.launch {
            val models = runCatching { PcModelClient.listModels() }.getOrElse {
                box.removeAllViews()
                status.text = if (it is PcHttpException && it.status in setOf(401, 403)) s(R.string.pc_unauthorized) else s(R.string.pc_unreachable)
                return@launch
            }
            status.text = s(R.string.pc_models_count, models.size, models.count { it.installed })
            box.removeAllViews()
            for (model in models.sortedByDescending { it.installed }) addRow(box).apply {
                name.text = model.label
                val loading = model.installState in setOf("downloading", "preparing")
                meta.text = when {
                    loading -> s(R.string.model_percent, model.installProgress)
                    model.installed -> s(R.string.model_installed_plain)
                    model.sizeMb > 0 -> Format.size(model.sizeMb * 1_000_000L)
                    else -> s(R.string.size_unknown)
                }
                progress.isVisible = loading
                progress.progress = model.installProgress
                action.isEnabled = !loading && (model.installed || model.downloadable)
                action.setText(if (model.installed) R.string.btn_delete else R.string.action_download)
                action.setOnClickListener {
                    if (model.installed) app.confirmDelete(s(R.string.model_delete_title, model.label), s(R.string.pc_model_delete)) { pcAction(model) }
                    else pcAction(model)
                }
            }
        }
    }

    private fun pcAction(model: PcModel) {
        app.lifecycleScope.launch {
            try {
                if (model.installed) PcModelClient.uninstall(model.id) else {
                    PcModelClient.install(model.id)
                    var state: String
                    do {
                        delay(2000)
                        val answer = org.json.JSONObject(PcModelClient.progress(model.id))
                        state = answer.optString("state", "idle")
                        id<TextView>(R.id.pcModelsStatus).text = s(R.string.pc_model_progress, model.label, answer.optInt("percent"))
                    } while (state !in setOf("done", "error", "cancelled", "idle"))
                }
                refreshPc()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                id<TextView>(R.id.pcModelsStatus).text = s(R.string.error_with_reason, e.message.orEmpty())
            }
        }
    }
}
