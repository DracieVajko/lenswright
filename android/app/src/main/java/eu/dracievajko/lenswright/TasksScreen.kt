package eu.dracievajko.lenswright

import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.documentfile.provider.DocumentFile
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.text.DateFormat
import java.util.Date

/** Work that repeats by itself. */
class TasksScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val list: LinearLayout = id(R.id.tasksContainer)
    private var onFolder: ((Uri) -> Unit)? = null

    private val pickFolder = app.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        // Deleting recordings needs write access; reading is enough for everything else.
        runCatching { app.contentResolver.takePersistableUriPermission(uri, read or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            .recoverCatching { app.contentResolver.takePersistableUriPermission(uri, read) }
            .onSuccess { onFolder?.invoke(uri) }
            .onFailure { toast(R.string.task_folder_refused) }
    }

    init { id<View>(R.id.btnAddTask).setOnClickListener { showAdd() } }

    override fun onShown() {
        val tasks = TaskStore.list(app)
        id<View>(R.id.tasksEmpty).isVisible = tasks.isEmpty()
        list.removeAllViews()
        tasks.forEach { list.addView(card(it)) }
    }

    private fun kindName(kind: String) = s(when (kind) {
        TaskKind.TRANSCRIBE -> R.string.task_transcribe
        TaskKind.IMAGE -> R.string.task_image
        TaskKind.EDIT -> R.string.task_edit
        TaskKind.UPSCALE -> R.string.task_upscale
        TaskKind.COLORIZE -> R.string.task_colorize
        TaskKind.OCR -> R.string.task_ocr
        TaskKind.CAPTION -> R.string.task_caption
        else -> R.string.task_speak
    })

    private fun card(task: ScheduledTask): View {
        val view = app.layoutInflater.inflate(R.layout.item_task, list, false)
        view.findViewById<TextView>(R.id.taskName).text = task.name
        val time = if (task.scheduleType == "daily") s(R.string.task_daily, "%02d:%02d".format(task.dailyHour, task.dailyMinute))
        else s(R.string.task_every, task.intervalMinutes)
        val details = mutableListOf("${kindName(task.kind)} · $time")
        if (TaskKind.needsFolder(task.kind)) details += s(R.string.task_folder, task.folderLabel) else details += "„${task.prompt.take(60)}“"
        if (task.deleteSource) details += s(R.string.task_deletes)
        if (task.runCount > 0) details += s(R.string.task_last_run,
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(task.lastRun)), task.lastResult)
        view.findViewById<TextView>(R.id.taskDetails).text = details.joinToString("\n")
        view.findViewById<MaterialSwitch>(R.id.taskEnabled).apply {
            isChecked = task.enabled
            setOnCheckedChangeListener { _, on ->
                // Read it again: a run may have added its result meanwhile.
                val updated = (TaskStore.get(app, task.id) ?: task).copy(enabled = on)
                TaskStore.save(app, updated)
                if (on) TaskScheduler.schedule(app, updated) else TaskScheduler.cancel(app, task.id)
            }
        }
        view.findViewById<View>(R.id.taskRun).setOnClickListener { TaskScheduler.runNow(app, task); toast(R.string.task_started) }
        view.findViewById<View>(R.id.taskDelete).setOnClickListener {
            app.confirmDelete(s(R.string.delete_named, task.name), s(R.string.task_delete_message)) {
                TaskScheduler.cancel(app, task.id)
                TaskStore.delete(app, task.id)
                onShown()
            }
        }
        return view
    }

    private fun showAdd() {
        val view = app.layoutInflater.inflate(R.layout.dialog_add_task, null)
        fun <T : View> v(id: Int): T = view.findViewById(id)
        val kind: Spinner = v(R.id.taskKind)
        val model: Spinner = v(R.id.taskModel)
        val schedule: Spinner = v(R.id.taskSchedule)
        val interval: EditText = v(R.id.taskInterval)
        val timeButton: MaterialButton = v(R.id.taskTime)
        val folderButton: MaterialButton = v(R.id.taskFolder)
        val prompt: EditText = v(R.id.taskPrompt)
        val size: Spinner = v(R.id.taskSize)
        val language: Spinner = v(R.id.taskLanguage)
        var folder: Uri? = null
        var folderName = ""
        var hour = 2
        var minute = 0

        fun showTime() { timeButton.text = s(R.string.task_time, "%02d:%02d".format(hour, minute)) }
        showTime()
        kind.options(TaskKind.all.map { SpinnerItem(it, kindName(it)) })
        schedule.options(listOf(SpinnerItem("interval", s(R.string.task_repeat)), SpinnerItem("daily", s(R.string.task_once_a_day))))
        size.options(listOf("512x512", "512x768", "768x512", "640x480", "480x640").map { SpinnerItem(it, it.replace("x", " × ")) })
        language.options(Format.languages(app, listOf("sk", "cs", "en", "auto", "de", "fr", "es", "it", "pl", "uk", "hu")), Appearance.speechLanguage(app))
        schedule.onChoice {
            v<View>(R.id.taskIntervalLayout).isVisible = it != "daily"
            timeButton.isVisible = it == "daily"
        }
        kind.onChoice { chosen ->
            val creates = chosen in setOf(TaskKind.IMAGE, TaskKind.EDIT)
            folderButton.isVisible = TaskKind.needsFolder(chosen)
            v<View>(R.id.taskDeleteSource).isVisible = TaskKind.needsFolder(chosen)
            v<View>(R.id.taskPromptLayout).isVisible = creates || chosen == TaskKind.SPEAK
            v<View>(R.id.taskImageOptions).isVisible = creates
            v<View>(R.id.taskInstructionLayout).isVisible = chosen in setOf(TaskKind.OCR, TaskKind.CAPTION)
            v<View>(R.id.taskLanguageGroup).isVisible = chosen in setOf(TaskKind.TRANSCRIBE, TaskKind.OCR, TaskKind.SPEAK)
            v<View>(R.id.taskModelGroup).isVisible = TaskKind.needsModel(chosen)
            val installed = app.downloader.allAssets().filter { it.kind == TaskKind.modelKind(chosen) && app.downloader.isReady(it.id) }
            model.options(installed.map { SpinnerItem(it.id, it.title) }.ifEmpty { listOf(SpinnerItem("", s(R.string.label_no_installed_model))) })
        }
        onFolder = { uri ->
            folder = uri
            folderName = DocumentFile.fromTreeUri(app, uri)?.name ?: uri.lastPathSegment.orEmpty()
            folderButton.text = s(R.string.task_folder, folderName)
        }
        folderButton.setOnClickListener { app.launchPicker(pickFolder, null) }
        timeButton.setOnClickListener {
            val picker = MaterialTimePicker.Builder().setTimeFormat(TimeFormat.CLOCK_24H).setHour(hour).setMinute(minute)
                .setTitleText(R.string.task_once_a_day).build()
            picker.addOnPositiveButtonClickListener { hour = picker.hour; minute = picker.minute; showTime() }
            picker.show(app.supportFragmentManager, "task-time")
        }

        val dialog = app.dialog(s(R.string.action_add_task)).setView(view)
            .setPositiveButton(R.string.action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()
        dialog.setOnDismissListener { onFolder = null }
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chosen = kind.choice
                val text = prompt.text.toString().trim()
                val modelId = if (TaskKind.needsModel(chosen)) model.choice else "system-tts"
                when {
                    TaskKind.needsFolder(chosen) && folder == null -> return@setOnClickListener toast(R.string.task_choose_folder)
                    modelId.isEmpty() -> return@setOnClickListener toast(R.string.hint_no_installed_model)
                    v<View>(R.id.taskPromptLayout).isVisible && text.isEmpty() -> return@setOnClickListener toast(R.string.enter_text)
                }
                fun number(id: Int, default: Double) = v<EditText>(id).text.toString().toDoubleOrNull() ?: default
                val (width, height) = size.choice.split('x').map { it.toInt() }
                val onnx = app.downloader.findAsset(modelId)?.engine?.contains("onnxruntime", ignoreCase = true) == true
                val task = ScheduledTask(
                    id = TaskStore.newId(),
                    name = v<EditText>(R.id.taskNameField).text.toString().trim().ifBlank { kindName(chosen) },
                    folderUri = folder?.toString().orEmpty(), folderLabel = folderName,
                    scheduleType = schedule.choice,
                    intervalMinutes = TaskSchedule.clampInterval(interval.text.toString().toIntOrNull() ?: 60),
                    dailyHour = hour, dailyMinute = minute, modelId = modelId, language = language.choice,
                    deleteSource = v<CheckBox>(R.id.taskDeleteSource).isChecked, enabled = true, kind = chosen,
                    prompt = text, negativePrompt = v<EditText>(R.id.taskNegative).text.toString().trim(),
                    styleTags = v<EditText>(R.id.taskStyles).text.toString().trim(),
                    width = width, height = height,
                    steps = number(R.id.taskSteps, 6.0).toInt().coerceIn(1, 50),
                    guidance = if (onnx) 1f else number(R.id.taskGuidance, 1.0).toFloat().coerceIn(1f, 20f),
                    seed = number(R.id.taskSeed, 42.0).toLong().coerceAtLeast(0),
                    instruction = v<EditText>(R.id.taskInstruction).text.toString().trim(),
                )
                TaskStore.save(app, task)
                TaskScheduler.schedule(app, task)
                app.askForNotifications()
                dialog.dismiss()
                onShown()
            }
        }
        dialog.show()
    }
}
