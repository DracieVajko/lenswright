package eu.dracievajko.lenswright

import android.view.View
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Files the jobs produced: search, open, save, delete. */
class OutputsScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val search: EditText = id(R.id.outputsSearch)
    private val count: TextView = id(R.id.outputsCount)
    private val adapter = OutputsAdapter(app, selectable = false, onOpen = ::open, onDelete = ::delete)
    private var all: List<OutputFile> = emptyList()
    private var kind = ""

    init {
        val list: ListView = id(R.id.outputsList)
        list.adapter = adapter
        list.emptyView = id(R.id.outputsEmpty)
        search.doAfterTextChanged { filter() }
        val chips: ChipGroup = id(R.id.outputsFilters)
        for ((value, label) in listOf("" to R.string.filter_all, "image" to R.string.filter_images,
            "audio" to R.string.filter_audio, "text" to R.string.filter_text, "video" to R.string.filter_video)) {
            val chip = app.layoutInflater.inflate(R.layout.item_chip, chips, false) as Chip
            chip.id = View.generateViewId()
            chip.setText(label)
            chip.isChecked = value.isEmpty()
            chip.setOnCheckedChangeListener { _, on -> if (on) { kind = value; filter() } }
            chips.addView(chip)
        }
        id<View>(R.id.btnSaveAllOutputs).setOnClickListener { button ->
            button.isEnabled = false
            app.lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) { OutputStore.saveAllToDownloads(app) }
                button.isEnabled = true
                app.toast(s(R.string.saved_count, saved))
            }
        }
        id<View>(R.id.btnManageOutputs).setOnClickListener { manage() }
    }

    override fun onShown() {
        app.lifecycleScope.launch {
            all = withContext(Dispatchers.IO) { OutputStore.list(app, limit = 1000) }
            filter()
        }
    }

    private fun filter() {
        val shown = OutputSearch.filter(all.filter { kind.isEmpty() || it.kind == kind }, search.text.toString())
        adapter.setItems(shown)
        count.text = s(R.string.files_and_size, shown.size, Format.size(shown.sumOf { it.size }))
        id<TextView>(R.id.outputsEmpty).setText(if (all.isEmpty()) R.string.outputs_empty else R.string.outputs_no_match)
        listOf(R.id.btnSaveAllOutputs, R.id.btnManageOutputs).forEach { id<View>(it).isVisible = all.isNotEmpty() }
    }

    private fun open(item: OutputFile) {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(item.name.substringAfterLast('.').lowercase())
        app.openFile(File(OutputStore.root(app), item.path), mime ?: "text/plain")
    }

    private fun delete(item: OutputFile) = app.confirmDelete(
        s(R.string.delete_named, item.name), s(R.string.delete_keeps_copy)) {
        if (!OutputStore.deleteByPath(app, item.path)) toast(R.string.error_delete)
        onShown()
    }

    private fun manage() {
        val view = app.layoutInflater.inflate(R.layout.dialog_outputs, null)
        val list: ListView = view.findViewById(R.id.listOutputs)
        val query: EditText = view.findViewById(R.id.editSearchOutputs)
        val sort: Spinner = view.findViewById(R.id.spinnerSortOutputs)
        val choices = OutputsAdapter(app, selectable = true)
        list.adapter = choices
        list.emptyView = view.findViewById(R.id.textOutputsEmpty)
        fun show() {
            val sorted = when (sort.choice) {
                "name" -> all.sortedBy { it.name.lowercase() }
                "size" -> all.sortedByDescending { it.size }
                else -> all.sortedByDescending { it.lastModified }
            }
            choices.setItems(OutputSearch.filter(sorted, query.text.toString()))
        }
        sort.options(listOf(SpinnerItem("date", s(R.string.sort_date)), SpinnerItem("name", s(R.string.sort_name)),
            SpinnerItem("size", s(R.string.sort_size))))
        sort.onChoice { show() }
        query.doAfterTextChanged { show() }
        val dialog = app.dialog(s(R.string.outputs_manage)).setView(view)
            .setNegativeButton(R.string.action_close, null).create()
        view.findViewById<View>(R.id.btnSelectAllOutputs).setOnClickListener { choices.toggleAll() }
        view.findViewById<View>(R.id.btnDeleteSelectedOutputs).setOnClickListener {
            val chosen = choices.selection()
            if (chosen.isEmpty()) return@setOnClickListener toast(R.string.nothing_selected)
            app.confirmDelete(s(R.string.delete_selected),
                s(R.string.delete_outputs_message, chosen.size, Format.size(chosen.sumOf { it.size }))) {
                val failed = chosen.count { !OutputStore.deleteByPath(app, it.path) }
                if (failed > 0) toast(R.string.error_delete)
                all = OutputStore.list(app, limit = 1000)
                show()
                filter()
                if (all.isEmpty()) dialog.dismiss()
            }
        }
        dialog.setOnDismissListener { choices.close() }
        dialog.show()
    }

    override fun onDestroy() = adapter.close()
}
