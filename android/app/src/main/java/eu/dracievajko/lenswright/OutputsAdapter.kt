package eu.dracievajko.lenswright

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView

/**
 * Adapter for the Outputs dialog list.
 *
 * Items are grouped by kind with a section header in front of each group, so
 * the adapter's [getCount] is larger than the item count. Selection is keyed
 * by *display* position; [getItem] maps a display position back to its item.
 */
class OutputsAdapter(
    private val context: Context,
    private val items: MutableList<OutputFile>,
    private val onItemClick: (OutputFile) -> Unit,
    private val onDelete: (OutputFile) -> Unit,
    private val selectable: Boolean = true,
) : ArrayAdapter<OutputFile>(context, 0, items) {

    private val inflater: LayoutInflater = LayoutInflater.from(context)

    /** Section header label by display position. Rebuilt by [rebuildSections]. */
    private val headerAt: MutableMap<Int, String> = mutableMapOf()

    /** Selected display positions. */
    val selectedIndices: MutableSet<Int> = mutableSetOf()

    init {
        rebuildSections()
    }

    /** Recompute header positions after the item list changed. */
    fun rebuildSections() {
        headerAt.clear()
        var displayPos = 0
        var currentSection: String? = null
        for (item in items) {
            if (item.kind != currentSection) {
                currentSection = item.kind
                headerAt[displayPos] = item.kind
                displayPos++
            }
            displayPos++
        }
    }

    override fun getCount(): Int = items.size + headerAt.size

    private fun headersBefore(position: Int): Int = headerAt.keys.count { it < position }

    override fun getItem(position: Int): OutputFile? {
        val realIndex = position - headersBefore(position)
        return if (realIndex in items.indices) items[realIndex] else null
    }

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val headerText = headerAt[position]
        if (headerText != null) {
            val tv = TextView(context)
            tv.text = headerText.uppercase()
            tv.setTextColor(0xFF57606A.toInt())
            tv.textSize = 12f
            tv.setTypeface(null, Typeface.BOLD)
            tv.setPadding(16, 24, 16, 8)
            return tv
        }

        val item = getItem(position) ?: return View(context)
        val view = inflater.inflate(R.layout.item_output, parent, false)

        val cb: CheckBox = view.findViewById(R.id.cbOutputItem)
        val ivThumb: ImageView = view.findViewById(R.id.ivOutputThumbnail)
        val tvName: TextView = view.findViewById(R.id.tvOutputName)
        val tvInfo: TextView = view.findViewById(R.id.tvOutputInfo)
        val tvPrompt: TextView = view.findViewById(R.id.tvOutputPrompt)
        val ivDelete: ImageView = view.findViewById(R.id.ivOutputDelete)

        cb.visibility = if (selectable) View.VISIBLE else View.GONE
        cb.isChecked = selectedIndices.contains(position)
        tvName.text = item.name

        val sizeStr = when {
            item.size < 1024 -> "${item.size} B"
            item.size < 1024 * 1024 -> "${item.size / 1024} KB"
            else -> "${item.size / (1024 * 1024)} MB"
        }
        val meta = item.meta
        val infoBits = mutableListOf(item.kind.uppercase(), sizeStr)
        meta["size"]?.takeIf { it.isNotBlank() }?.let { infoBits.add(it.replace("x", "×")) }
        meta["seed"]?.takeIf { it.isNotBlank() }?.let { infoBits.add("seed $it") }
        meta["elapsed"]?.toDoubleOrNull()?.takeIf { it > 0 }?.let { infoBits.add(fmtElapsed(it)) }
        tvInfo.text = infoBits.joinToString(" \u2022 ")

        val prompt = meta["prompt"].orEmpty()
        tvPrompt.text = prompt
        tvPrompt.visibility = if (prompt.isBlank()) View.GONE else View.VISIBLE

        // Thumbnail for images. item.uri is a file:// URI built by OutputStore.list().
        // Thumbnail for images; a tinted kind icon otherwise (same glyphs as
        // the WebUI / native app: music note, video, document, picture, file).
        val bitmap = if (item.kind == "image") decodeThumbnail(item.uri.path) else null
        if (bitmap != null) {
            ivThumb.setPadding(0, 0, 0, 0)
            ivThumb.scaleType = ImageView.ScaleType.CENTER_CROP
            ivThumb.setImageBitmap(bitmap)
        } else {
            val icon = when (item.kind) {
                "image" -> R.drawable.ic_output_image
                "video" -> R.drawable.ic_output_video
                "audio" -> R.drawable.ic_output_audio
                "text" -> R.drawable.ic_output_text
                else -> R.drawable.ic_output_file
            }
            val pad = (14 * context.resources.displayMetrics.density).toInt()
            ivThumb.setPadding(pad, pad, pad, pad)
            ivThumb.scaleType = ImageView.ScaleType.FIT_CENTER
            ivThumb.setImageResource(icon)
        }

        cb.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) selectedIndices.add(position) else selectedIndices.remove(position)
        }

        // Item click: toggle selection (dialog) or just open the file (library).
        view.setOnClickListener {
            if (selectable) cb.isChecked = !cb.isChecked
            onItemClick(item)
        }

        ivDelete.setOnClickListener { onDelete(item) }

        return view
    }

    /** Replace the whole list (sort spinner, delete-all). */
    fun setItems(newItems: List<OutputFile>) {
        items.clear()
        items.addAll(newItems)
        selectedIndices.clear()
        rebuildSections()
        notifyDataSetChanged()
    }

    /** Currently selected items. */
    fun getSelectedItems(): List<OutputFile> =
        selectedIndices.sorted().mapNotNull { getItem(it) }

    fun selectAll() {
        selectedIndices.clear()
        for (p in 0 until count) {
            if (headerAt[p] == null) selectedIndices.add(p)
        }
        notifyDataSetChanged()
    }

    fun clearSelection() {
        selectedIndices.clear()
        notifyDataSetChanged()
    }

    fun deleteSelected() {
        val toDelete = getSelectedItems()
        for (item in toDelete) {
            onDelete(item)
        }
        clearSelection()
        notifyDataSetChanged()
    }

    /**
     * Decode a list thumbnail at roughly 320 px, not at the full size of a
     * 1024 px PNG. The old code decoded every full image while scrolling,
     * which is both slow and a needless allocation spike.
     */
    private fun fmtElapsed(secs: Double): String {
        if (secs < 60) return String.format(java.util.Locale.US, "%.1f s", secs)
        val total = Math.round(secs)
        return "${total / 60}m ${String.format(java.util.Locale.US, "%02d", total % 60)}s"
    }

    private fun decodeThumbnail(path: String?): android.graphics.Bitmap? {
        if (path == null) return null
        return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 320 &&
            bounds.outHeight / (sample * 2) >= 320
        ) {
            sample *= 2
        }
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        })
        } catch (e: Exception) {
            null
        }
    }

    fun removeItem(item: OutputFile) {
        val index = items.indexOf(item)
        if (index >= 0) {
            items.removeAt(index)
            selectedIndices.clear()
            rebuildSections()
            notifyDataSetChanged()
        }
    }
}
