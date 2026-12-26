package eu.dracievajko.lenswright

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import eu.dracievajko.lenswright.Picked.Companion.picked
import eu.dracievajko.lenswright.Picked.Companion.putPicked
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

object Images {
    fun decode(base64: String): Bitmap? = try {
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) {
        null
    }

    fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    /** Copy to Pictures/Lenswright, where the gallery finds it. */
    fun saveToGallery(app: MainActivity, bitmap: Bitmap): Boolean = try {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "lenswright_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Lenswright")
        }
        val uri = app.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        uri != null && app.contentResolver.openOutputStream(uri)?.use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        } == true
    } catch (e: Exception) {
        ConsoleLogger.log(ConsoleLogger.Level.ERROR, "gallery", "save failed: ${e.message}")
        false
    }
}

/** A "choose a picture" button with its label; the choice survives a restart of the screen. */
private class ImagePick(
    private val app: MainActivity, private val key: String,
    button: View, private val label: TextView,
) {
    var picked: Picked? = null
        private set
    private val launcher = app.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) set(Picked.of(app, uri))
    }

    init { button.setOnClickListener { app.launchPicker(launcher, arrayOf("image/*")) } }

    private fun set(value: Picked?) {
        picked = value ?: return
        label.text = value.name
    }

    fun save(out: Bundle) = out.putPicked(key, picked)
    fun restore(state: Bundle) = set(state.picked(key))

    /** Base64 of the file, or null after telling the user what is missing. */
    suspend fun load(): String? {
        val file = picked ?: return null.also { app.toast(app.getString(R.string.pick_image_first)) }
        val bytes = withContext(Dispatchers.IO) { file.bytes(app) }
        return if (bytes == null || bytes.isEmpty()) null.also { app.toast(app.getString(R.string.error_read_file)) }
        else withContext(Dispatchers.Default) { Images.encode(bytes) }
    }
}

/** A result picture with its "save to gallery" button. */
private class ImageResult(private val app: MainActivity, private val card: View, private val image: ImageView, save: View) {
    private var bitmap: Bitmap? = null

    init {
        save.setOnClickListener {
            val shown = bitmap ?: return@setOnClickListener
            app.toast(app.getString(if (Images.saveToGallery(app, shown)) R.string.saved_to_gallery else R.string.error_save))
        }
    }

    fun show(value: Bitmap) {
        bitmap = value
        image.setImageBitmap(value)
        card.isVisible = true
        card.alpha = 0f
        card.animate().alpha(1f).setDuration(200).start()
    }
}

class UpscaleScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val pick = ImagePick(app, "upscale_image", id(R.id.btnPickImage), id(R.id.imageFileLabel))
    private val status: TextView = id(R.id.visionOut)
    private val result = ImageResult(app, id(R.id.upscaleResultCard), id(R.id.upscaleImage), id(R.id.btnSaveUpscale))

    init {
        id<View>(R.id.btnUpscale).setOnClickListener {
            run(it, "upscale", R.string.working_upscale, R.string.done_upscale) { put("scale", 2) }
        }
        id<View>(R.id.btnColorize).setOnClickListener {
            run(it, "colorize", R.string.working_colorize, R.string.done_colorize) { put("model", "deoldify-artistic") }
        }
    }

    private fun run(button: View, path: String, working: Int, done: Int, extra: JSONObject.() -> Unit) {
        if (pick.picked == null) return toast(R.string.pick_image_first)
        app.job(button, status, working) {
            status.text = ""
            val image = pick.load() ?: return@job
            status.setText(working)
            val reply = withContext(Dispatchers.IO) {
                ApiClient.post("${ApiClient.base()}/v1/images/$path", JSONObject().put("image", image).apply(extra))
            }
            val bitmap = reply.json?.optString("image")?.takeIf { it.isNotEmpty() }?.let { Images.decode(it) }
            if (bitmap == null) { status.text = app.failure(reply); return@job }
            result.show(bitmap)
            status.text = s(done, bitmap.width, bitmap.height)
        }
    }

    override fun save(out: Bundle) = pick.save(out)
    override fun restore(state: Bundle) = pick.restore(state)
}

/** OCR and picture descriptions. */
class ReadImageScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val pick = ImagePick(app, "caption_image", id(R.id.btnPickImageCaption), id(R.id.captionImageLabel))
    private val caption: TextView = id(R.id.captionOut)
    private val ocr: TextView = id(R.id.ocrOut)

    init {
        id<View>(R.id.btnCaption).setOnClickListener { describe(it) }
        id<View>(R.id.btnOcr).setOnClickListener { chooseModel(it) }
    }

    private fun describe(button: View) {
        if (pick.picked == null) return toast(R.string.pick_image_first)
        app.job(button, caption, R.string.working_caption) {
            val image = pick.load() ?: run { caption.text = ""; return@job }
            val reply = withContext(Dispatchers.IO) {
                ApiClient.post("${ApiClient.base()}/v1/images/caption", JSONObject().put("image", image))
            }
            val text = reply.json?.let { it.optString("caption").ifEmpty { it.optString("text") } }.orEmpty()
            caption.text = if (reply.ok && text.isNotEmpty()) text else app.failure(reply)
        }
    }

    private fun chooseModel(button: View) {
        if (pick.picked == null) return toast(R.string.pick_image_first)
        val installed = app.downloader.allAssets().filter { it.kind == "ocr" && app.downloader.isReady(it.id) }
        when (installed.size) {
            // A connected PC has models of its own and picks its default.
            0 -> if (AppConfig.connectionMode != "local" && AppConfig.activeBaseUrl().isNotBlank()) read(button, null)
            else app.dialog(s(R.string.ocr_no_model_title)).setMessage(R.string.ocr_no_model)
                .setPositiveButton(R.string.home_choose_model) { _, _ -> app.openModels() }
                .setNegativeButton(R.string.action_cancel, null).show()
            1 -> read(button, installed[0].id)
            else -> app.dialog(s(R.string.ocr_choose_model))
                .setItems(installed.map { it.title }.toTypedArray()) { _, which -> read(button, installed[which].id) }
                .setNegativeButton(R.string.action_cancel, null).show()
        }
    }

    private fun read(button: View, model: String?) {
        app.job(button, ocr, R.string.working_ocr) {
            val image = pick.load() ?: run { ocr.text = ""; return@job }
            val body = JSONObject().put("image", image).put("language", "auto").putOpt("model", model)
            val reply = withContext(Dispatchers.IO) { ApiClient.post("${ApiClient.base()}/v1/images/ocr", body) }
            val text = reply.json?.optString("text").orEmpty()
            ocr.text = when {
                !reply.ok -> app.failure(reply)
                text.isBlank() -> s(R.string.ocr_nothing)
                text.length > 4000 -> text.take(4000) + "\n\n" + s(R.string.text_shortened)
                else -> text
            }
        }
    }

    override fun save(out: Bundle) = pick.save(out)
    override fun restore(state: Bundle) = pick.restore(state)
}

/** Repaint, recolour or extend a picture. */
class EditImageScreen(app: MainActivity, root: View) : Screen(app, root) {
    private val image = ImagePick(app, "edit_image", id(R.id.btnPickInpaint), id(R.id.inpaintFileLabel))
    private val mask = ImagePick(app, "edit_mask", id(R.id.btnPickMask), id(R.id.maskFileLabel))
    private val mode: Spinner = id(R.id.spinnerPaintMode)
    private val prompt: EditText = id(R.id.paintPrompt)
    private val color: EditText = id(R.id.paintColor)
    private val strength: SeekBar = id(R.id.paintStrength)
    private val status: TextView = id(R.id.paintStatus)
    private val result = ImageResult(app, id(R.id.paintResultCard), id(R.id.paintImage), id(R.id.btnSaveInpaint))

    init {
        mode.options(listOf(
            SpinnerItem("add", s(R.string.paint_add)), SpinnerItem("remove", s(R.string.paint_remove)),
            SpinnerItem("color", s(R.string.paint_recolor)), SpinnerItem("outpaint", s(R.string.paint_extend))))
        mode.onChoice { chosen ->
            // Show only what the chosen edit uses.
            id<View>(R.id.paintColorLayout).isVisible = chosen == "color"
            val needsMask = chosen != "outpaint"
            listOf(R.id.btnPickMask, R.id.maskFileLabel, R.id.paintStrength, R.id.paintStrengthLabel)
                .forEach { id<View>(it).isVisible = needsMask }
        }
        id<View>(R.id.btnInpaint).setOnClickListener { run(it) }
    }

    private fun run(button: View) {
        val chosen = mode.choice
        val extend = chosen == "outpaint"
        val text = prompt.text.toString().trim()
        val hex = color.text.toString().trim()
        when {
            image.picked == null -> return toast(R.string.pick_image_first)
            !extend && mask.picked == null -> return toast(R.string.pick_mask_first)
            chosen == "color" && !hex.matches(Regex("#[0-9A-Fa-f]{6}")) -> return toast(R.string.error_color)
            chosen in setOf("add", "outpaint") && text.isEmpty() -> return toast(R.string.enter_description)
        }
        app.job(button, status, R.string.working_edit) {
            val body = JSONObject()
                .put("image", image.load() ?: run { status.text = ""; return@job })
                .put("prompt", text)
                .put("negative_prompt", id<EditText>(R.id.paintNegative).text.toString().trim())
                .put("guidance", (id<EditText>(R.id.paintGuidance).text.toString().toDoubleOrNull() ?: 1.0).coerceIn(1.0, 20.0))
            if (extend) body.put("margin", 0.25).put("steps", 6)
            else body.put("mask", mask.load() ?: run { status.text = ""; return@job })
                .put("strength", strength.progress / 100.0).put("mode", chosen).put("color", hex)
                .put("width", 512).put("height", 512)
            val reply = withContext(Dispatchers.IO) {
                ApiClient.post("${ApiClient.base()}/v1/images/${if (extend) "outpaint" else "inpaint"}", body)
            }
            val bitmap = reply.json?.optString("image")?.takeIf { it.isNotEmpty() }?.let { Images.decode(it) }
            if (bitmap == null) { status.text = app.failure(reply); return@job }
            result.show(bitmap)
            status.text = s(R.string.done_edit, bitmap.width, bitmap.height)
        }
    }

    override fun save(out: Bundle) { image.save(out); mask.save(out) }
    override fun restore(state: Bundle) { image.restore(state); mask.restore(state) }
}
