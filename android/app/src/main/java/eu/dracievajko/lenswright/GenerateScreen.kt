package eu.dracievajko.lenswright

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Text to picture. */
class GenerateScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val prefs = app.getSharedPreferences("generate", Context.MODE_PRIVATE)
    private val model: Spinner = id(R.id.genModel)
    private val prompt: EditText = id(R.id.genPrompt)
    private val status: TextView = id(R.id.genStatus)
    private val summary: TextView = id(R.id.genParamsSummary)
    private val image: ImageView = id(R.id.genImage)
    private val seedText: TextView = id(R.id.genMetaSeed)
    private var params = load()
    private var shown: Bitmap? = null
    private var refresh: Job? = null

    init {
        id<View>(R.id.btnSamplePrompts).setOnClickListener { showExamples() }
        id<View>(R.id.btnAddStyles).setOnClickListener { showStyles() }
        id<View>(R.id.btnParameters).setOnClickListener { showParameters() }
        id<View>(R.id.btnGenerate).setOnClickListener { generate(it) }
        id<View>(R.id.btnOpenLibrary).setOnClickListener { app.openOutputs() }
        id<View>(R.id.btnSaveImage).setOnClickListener {
            val bitmap = shown ?: return@setOnClickListener
            toast(if (Images.saveToGallery(app, bitmap)) R.string.saved_to_gallery else R.string.error_save)
        }
        renderSummary()
    }

    /** Models can be installed or removed on another screen. */
    override fun onShown() {
        refresh?.cancel()
        refresh = app.lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { models() }
            model.options(items.ifEmpty { listOf(SpinnerItem("", s(R.string.label_no_installed_model))) })
        }
    }

    private fun models(): List<SpinnerItem> {
        val found = LinkedHashMap<String, String>()
        if (AppConfig.connectionMode != "local" && AppConfig.activeBaseUrl().isNotBlank()) {
            val list = ApiClient.get("${AppConfig.activeBaseUrl()}/v1/models").takeIf { it.ok }?.let { reply ->
                runCatching { PcModelJson.parseModels(reply.text) }.getOrNull()
            }
            list?.filter { it.kind == "image" && it.installed }?.forEach { found[it.id] = "${it.label} (PC)" }
        }
        if (AppConfig.connectionMode != "remote") {
            (app.downloader.allAssets().filter { app.downloader.isReady(it.id) } + app.downloader.orphanAssets())
                .filter { ImageModels.isImageCapable(it) }
                .forEach { found.putIfAbsent(it.id, it.title) }
        }
        return found.map { SpinnerItem(it.key, it.value) }
    }

    private fun generate(button: View) {
        val text = prompt.text.toString().trim()
        val chosen = model.choice
        when {
            text.isEmpty() -> return toast(R.string.enter_description)
            chosen.isEmpty() -> return toast(R.string.hint_no_installed_model)
        }
        val p = params
        app.job(button, status, R.string.working_generate) {
            val body = JSONObject()
                .put("prompt", text).put("negative_prompt", p.negative)
                .put("guidance", p.guidance.toDouble()).put("quality", "medium")
                .put("size", p.sizeString()).put("n", p.repeats)
                .put("model", chosen).put("steps", p.steps)
            if (p.lockSeed) body.put("seed", p.seed)
            val reply = withContext(Dispatchers.IO) { ApiClient.post("${ApiClient.base()}/v1/images/generations", body) }
            val json = reply.json
            val data = json?.optJSONArray("data")
            val bitmaps = withContext(Dispatchers.Default) {
                (0 until (data?.length() ?: 0)).mapNotNull { i ->
                    data?.optJSONObject(i)?.optString("b64_json")?.takeIf { it.isNotEmpty() }?.let { Images.decode(it) }
                }
            }
            if (json == null || bitmaps.isEmpty()) { status.text = app.failure(reply); return@job }
            remember(text)
            show(text, bitmaps, json, p)
            // Say what was really made: the phone's engine may lower the size and the steps.
            status.text = s(R.string.done_generate, json.optString("size", p.sizeString()).replace("x", " × "),
                json.optInt("steps", p.steps))
        }
    }

    private fun show(text: String, bitmaps: List<Bitmap>, json: JSONObject, p: GenerateParams) {
        val firstSeed = if (json.has("seed")) json.optLong("seed") else p.seed
        val seeds = json.optJSONArray("seeds")
        fun select(index: Int) {
            shown = bitmaps[index]
            image.setImageBitmap(bitmaps[index])
            seedText.text = s(R.string.meta_seed, seeds?.optLong(index, firstSeed) ?: firstSeed)
        }
        val first = bitmaps.first()
        id<TextView>(R.id.genMetaSize).text = "${first.width} × ${first.height}"
        val seconds = json.optDouble("elapsed", 0.0)
        id<TextView>(R.id.genMetaTime).text =
            if (seconds > 0) s(R.string.meta_seconds, String.format(Locale.getDefault(), "%.1f", seconds)) else ""
        id<TextView>(R.id.genPromptCaption).apply { this.text = text; isVisible = true }
        listOf(R.id.genResultCard, R.id.genMetaRow, R.id.btnSaveImage).forEach { id<View>(it).isVisible = true }
        val thumbs: LinearLayout = id(R.id.genThumbs)
        thumbs.removeAllViews()
        id<View>(R.id.genThumbsScroll).isVisible = bitmaps.size > 1
        bitmaps.forEachIndexed { index, bitmap ->
            thumbs.addView(ImageView(app).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = s(R.string.desc_result_n, index + 1)
                setOnClickListener { select(index) }
            }, LinearLayout.LayoutParams(app.dp(72), app.dp(72)).apply { marginEnd = app.dp(8) })
        }
        select(0)
        image.alpha = 0f
        image.animate().alpha(1f).setDuration(200).start()
        if (!p.lockSeed && json.has("seed")) {
            params = params.copy(seed = firstSeed)
            store()
        }
    }

    // --------------------------------------------------------- parameters

    private fun load() = GenerateParams(
        aspect = prefs.getString("aspect", null) ?: "1:1",
        width = prefs.getInt("width", 512),
        height = prefs.getInt("height", 512),
        seed = prefs.getLong("seed", 42L),
        lockSeed = prefs.getBoolean("lock_seed", false),
        steps = prefs.getInt("steps", 6),
        negative = prefs.getString("negative", null) ?: "blurry, low quality, distorted, watermark",
        guidance = prefs.getFloat("guidance", 1.0f),
        repeats = prefs.getInt("repeats", 1),
    )

    private fun store() {
        prefs.edit().putString("aspect", params.aspect)
            .putInt("width", params.width).putInt("height", params.height)
            .putLong("seed", params.seed).putBoolean("lock_seed", params.lockSeed)
            .putInt("steps", params.steps).putString("negative", params.negative)
            .putFloat("guidance", params.guidance).putInt("repeats", params.repeats)
            .apply()
    }

    private fun renderSummary() {
        summary.text = s(R.string.params_summary, params.width, params.height, params.steps, params.repeats)
    }

    private fun showParameters() {
        val view = app.layoutInflater.inflate(R.layout.dialog_generate_params, null)
        fun <T : View> v(id: Int): T = view.findViewById(id)
        val aspect: Spinner = v(R.id.paramAspect)
        val size: Spinner = v(R.id.paramSize)
        val width: EditText = v(R.id.paramWidth)
        val height: EditText = v(R.id.paramHeight)
        val hint: TextView = v(R.id.paramSizeHint)
        val seed: EditText = v(R.id.paramSeed)
        val lock: MaterialSwitch = v(R.id.paramLockSeed)
        val steps: EditText = v(R.id.paramSteps)
        aspect.options(listOf(
            SpinnerItem("1:1", s(R.string.aspect_square)), SpinnerItem("4:3", s(R.string.aspect_landscape)),
            SpinnerItem("3:4", s(R.string.aspect_portrait)), SpinnerItem("16:9", s(R.string.aspect_wide)),
            SpinnerItem("9:16", s(R.string.aspect_tall)), SpinnerItem("custom", s(R.string.aspect_custom))))
        size.options(listOf(256, 512, 768, 1024).map { SpinnerItem("$it", "$it × $it") } +
            SpinnerItem("custom", s(R.string.aspect_custom)))

        fun current() = GenerateMath.normalizeCustomSize(
            width.text.toString().toIntOrNull(), height.text.toString().toIntOrNull())
        /** The two lists follow the numbers, which are what is saved. */
        fun follow() {
            val (w, h) = current()
            hint.text = s(R.string.param_size_used, w, h)
            aspect.choose(listOf("1:1", "4:3", "3:4", "16:9", "9:16")
                .firstOrNull { if (it == "1:1") w == h else GenerateMath.aspectSize(it) == w to h } ?: "custom")
            size.choose(if (w == h && w in listOf(256, 512, 768, 1024)) "$w" else "custom")
        }
        fun fill(w: Int, h: Int) {
            width.setText(w.toString())
            height.setText(h.toString())
        }
        fill(params.width, params.height)
        follow()
        aspect.onChoice { if (it != "custom" && it.isNotEmpty()) {
            val (w, h) = current()
            if (!(it == "1:1" && w == h)) GenerateMath.aspectSize(it).let { (a, b) -> if (a to b != w to h) fill(a, b) }
        } }
        size.onChoice { it.toIntOrNull()?.let { side -> if (current() != side to side) fill(side, side) } }
        width.doAfterTextChanged { follow() }
        height.doAfterTextChanged { follow() }

        seed.setText(params.seed.toString())
        lock.isChecked = params.lockSeed
        seed.isEnabled = params.lockSeed
        lock.setOnCheckedChangeListener { _, on -> seed.isEnabled = on }
        v<View>(R.id.paramSeedRandom).setOnClickListener {
            seed.setText(GenerateMath.randomSeed().toString())
            lock.isChecked = true
        }
        fun stepCount() = GenerateMath.clampSteps(steps.text.toString().toIntOrNull() ?: 6)
        steps.setText(params.steps.toString())
        v<View>(R.id.paramStepsMinus).setOnClickListener { steps.setText(GenerateMath.clampSteps(stepCount() - 1).toString()) }
        v<View>(R.id.paramStepsPlus).setOnClickListener { steps.setText(GenerateMath.clampSteps(stepCount() + 1).toString()) }
        val negative: EditText = v(R.id.paramNegative)
        val guidance: EditText = v(R.id.paramGuidance)
        val repeats: EditText = v(R.id.paramRepeats)
        negative.setText(params.negative)
        guidance.setText(params.guidance.toString())
        repeats.setText(params.repeats.toString())

        app.dialog(s(R.string.parameters)).setView(view)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val (w, h) = current()
                params = GenerateParams(
                    aspect = aspect.choice, width = w, height = h,
                    seed = GenerateMath.clampSeed(seed.text.toString().toLongOrNull() ?: GenerateMath.randomSeed()),
                    lockSeed = lock.isChecked, steps = stepCount(),
                    negative = negative.text.toString().trim(),
                    guidance = (guidance.text.toString().toFloatOrNull() ?: 1f).coerceIn(1f, 20f),
                    repeats = (repeats.text.toString().toIntOrNull() ?: 1).coerceIn(1, 4),
                )
                store()
                renderSummary()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ------------------------------------------------------------ prompts

    private fun recent(): List<String> = runCatching {
        val list = JSONArray(prefs.getString("prompt_history", null) ?: "[]")
        (0 until list.length()).map { list.optString(it) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    private fun remember(text: String) {
        val list = (listOf(text) + recent()).distinct().take(10)
        prefs.edit().putString("prompt_history", JSONArray(list).toString()).apply()
    }

    private fun showExamples() {
        val view = app.layoutInflater.inflate(R.layout.dialog_sample_prompts, null)
        val list = view.findViewById<LinearLayout>(R.id.sampleList)
        val dialog = app.dialog(s(R.string.sample_prompts)).setView(view)
            .setNegativeButton(R.string.action_close, null).create()
        fun section(title: Int, prompts: List<String>) {
            if (prompts.isEmpty()) return
            app.layoutInflater.inflate(R.layout.item_setting_header, list, false).also {
                (it as TextView).setText(title)
                list.addView(it)
            }
            for (text in prompts) {
                val row = app.layoutInflater.inflate(R.layout.item_text_row, list, false) as TextView
                row.text = text
                row.setOnClickListener { prompt.setText(text); dialog.dismiss() }
                list.addView(row)
            }
        }
        section(R.string.samples_recent, recent())
        section(R.string.sample_prompts, app.resources.getStringArray(R.array.sample_prompts).toList())
        dialog.show()
    }

    private fun showStyles() {
        val view = app.layoutInflater.inflate(R.layout.dialog_styles, null)
        val box = view.findViewById<LinearLayout>(R.id.stylesContainer)
        val chosen = linkedSetOf<String>()
        val shownTags = view.findViewById<TextView>(R.id.stylesSelected)
        fun update() { shownTags.text = if (chosen.isEmpty()) s(R.string.styles_none) else chosen.joinToString(", ") }
        update()
        val groups = listOf(R.string.styles_colors to R.array.style_colors,
            R.string.styles_styles to R.array.style_styles, R.string.styles_mood to R.array.style_adjectives)
        for ((title, array) in groups) {
            val header = app.layoutInflater.inflate(R.layout.item_setting_header, box, false) as TextView
            header.setText(title)
            box.addView(header)
            val chips = ChipGroup(app)
            for (tag in app.resources.getStringArray(array)) {
                val chip = app.layoutInflater.inflate(R.layout.item_chip, chips, false) as Chip
                chip.text = tag
                chip.setOnCheckedChangeListener { _, on -> if (on) chosen.add(tag) else chosen.remove(tag); update() }
                chips.addView(chip)
            }
            box.addView(chips)
        }
        app.dialog(s(R.string.add_styles)).setView(view)
            .setPositiveButton(R.string.btn_add) { _, _ ->
                val now = prompt.text.toString().trim()
                val missing = chosen.filter { !now.contains(it, ignoreCase = true) }
                if (missing.isNotEmpty()) prompt.setText((listOf(now).filter { it.isNotEmpty() } + missing).joinToString(", "))
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }
}
