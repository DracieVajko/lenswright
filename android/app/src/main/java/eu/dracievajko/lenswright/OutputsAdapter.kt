package eu.dracievajko.lenswright

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/**
 * Finished files. With [selectable] a tap ticks the row; otherwise it opens the
 * file. The selection is kept by path, so sorting and searching do not move it.
 */
class OutputsAdapter(
    private val app: MainActivity,
    private val selectable: Boolean,
    private val onOpen: (OutputFile) -> Unit = {},
    private val onDelete: (OutputFile) -> Unit = {},
) : BaseAdapter() {
    private var items: List<OutputFile> = emptyList()
    private val selected = LinkedHashSet<String>()
    private val inflater = LayoutInflater.from(app)
    private val thumbs = LruCache<String, Bitmap>(60)
    private val loader = Executors.newSingleThreadExecutor()

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()

    fun setItems(next: List<OutputFile>) {
        items = next
        selected.retainAll(next.map { it.path }.toSet())
        notifyDataSetChanged()
    }

    fun selection(): List<OutputFile> = items.filter { it.path in selected }

    fun toggleAll() {
        if (selected.size == items.size) selected.clear() else selected.addAll(items.map { it.path })
        notifyDataSetChanged()
    }

    fun close() { loader.shutdownNow() }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: inflater.inflate(R.layout.item_output, parent, false)
        val item = items[position]
        val check = view.findViewById<CheckBox>(R.id.cbOutputItem)
        check.isVisible = selectable
        check.isChecked = item.path in selected
        // The row is the control in the selection list.
        check.isClickable = false
        check.isFocusable = false
        view.findViewById<TextView>(R.id.tvOutputName).text = item.name
        view.findViewById<TextView>(R.id.tvOutputInfo).text = listOfNotNull(
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.lastModified)),
            Format.size(item.size),
            item.meta["size"]?.takeIf { it.isNotBlank() }?.replace("x", " × "),
            item.meta["seed"]?.takeIf { it.isNotBlank() }?.let { app.getString(R.string.meta_seed_text, it) },
        ).joinToString(" · ")
        view.findViewById<TextView>(R.id.tvOutputPrompt).apply {
            text = item.meta["prompt"].orEmpty()
            isVisible = text.isNotBlank()
        }
        showThumb(view.findViewById(R.id.ivOutputThumbnail), item)
        view.findViewById<View>(R.id.ivOutputDelete).apply {
            isVisible = !selectable
            contentDescription = app.getString(R.string.delete_named, item.name)
            setOnClickListener { onDelete(item) }
        }
        view.setOnClickListener {
            if (selectable) {
                if (!selected.add(item.path)) selected.remove(item.path)
                check.isChecked = item.path in selected
            } else onOpen(item)
        }
        return view
    }

    private fun showThumb(view: ImageView, item: OutputFile) {
        view.tag = item.path
        val cached = thumbs.get(item.path)
        if (cached != null) return picture(view, cached)
        val pad = app.dp(18)
        view.setPadding(pad, pad, pad, pad)
        view.scaleType = ImageView.ScaleType.FIT_CENTER
        view.setImageResource(when (item.kind) {
            "image" -> R.drawable.ic_output_image
            "video" -> R.drawable.ic_output_video
            "audio" -> R.drawable.ic_output_audio
            "text" -> R.drawable.ic_output_text
            else -> R.drawable.ic_output_file
        })
        val path = item.uri.path
        if (item.kind != "image" || path == null || loader.isShutdown) return
        loader.execute {
            val bitmap = decode(path) ?: return@execute
            thumbs.put(item.path, bitmap)
            view.post { if (view.tag == item.path) picture(view, bitmap) }
        }
    }

    private fun picture(view: ImageView, bitmap: Bitmap) {
        view.setPadding(0, 0, 0, 0)
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        view.setImageBitmap(bitmap)
    }

    /** About 160 px on the shorter side; decoding full pictures would fill the memory. */
    private fun decode(path: String): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 160) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: Exception) {
        null
    }
}
