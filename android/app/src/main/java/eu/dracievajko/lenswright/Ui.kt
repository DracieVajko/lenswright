package eu.dracievajko.lenswright

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import androidx.annotation.StringRes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/** One destination of the app. Its views stay alive while other screens are shown. */
abstract class Screen(protected val app: MainActivity, val root: View) {
    /** Called every time the screen becomes visible, and again after a connection change. */
    open fun onShown() {}
    open fun save(out: Bundle) {}
    open fun restore(state: Bundle) {}
    open fun onStop() {}
    open fun onDestroy() {}

    protected fun <T : View> id(id: Int): T = root.findViewById(id)
    protected fun s(@StringRes id: Int, vararg args: Any): String = app.getString(id, *args)
    protected fun toast(@StringRes id: Int, vararg args: Any) = app.toast(s(id, *args))
}

/** A file the user picked. The label is kept because a provider can forget it. */
data class Picked(val uri: Uri, val name: String) {
    fun bytes(ctx: Context): ByteArray? = try {
        ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    } catch (_: Exception) {
        null
    }

    companion object {
        fun of(ctx: Context, uri: Uri): Picked = Picked(uri, Files.displayName(ctx, uri))

        fun Bundle.putPicked(key: String, value: Picked?) {
            if (value != null) putStringArray(key, arrayOf(value.uri.toString(), value.name))
        }

        fun Bundle.picked(key: String): Picked? =
            getStringArray(key)?.let { Picked(Uri.parse(it[0]), it[1]) }
    }
}

object Files {
    fun displayName(ctx: Context, uri: Uri): String = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) {
        null
    } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

    fun size(ctx: Context, uri: Uri): Long = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
    } catch (_: Exception) {
        0L
    }
}

object Format {
    fun size(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9)
        bytes >= 1_000_000 -> String.format(Locale.getDefault(), "%.0f MB", bytes / 1e6)
        else -> String.format(Locale.getDefault(), "%.0f kB", bytes / 1e3)
    }

    /** "slovenčina", "Slovak": the language named in the language of the app. */
    fun language(ctx: Context, code: String): String {
        if (code == "auto") return ctx.getString(R.string.language_auto)
        val shown = ctx.resources.configuration.locales[0]
        return Locale(code).getDisplayLanguage(shown).replaceFirstChar { it.titlecase(shown) }
    }

    fun languages(ctx: Context, codes: List<String>): List<SpinnerItem> =
        codes.map { SpinnerItem(it, language(ctx, it)) }
}

/** Fill a spinner, keeping the current choice when it is still offered. */
fun Spinner.options(items: List<SpinnerItem>, preferred: String? = null) {
    val wanted = choice.ifEmpty { null } ?: preferred
    adapter = ArrayAdapter(context, R.layout.item_spinner, items).apply {
        setDropDownViewResource(R.layout.item_spinner_row)
    }
    val index = items.indexOfFirst { it.id == wanted }
    if (index >= 0) setSelection(index)
}

/** Id of the selected row, or "" when nothing is selected. */
val Spinner.choice: String get() = (selectedItem as? SpinnerItem)?.id.orEmpty()

fun Spinner.choose(id: String) {
    for (i in 0 until count) if ((getItemAtPosition(i) as? SpinnerItem)?.id == id) setSelection(i)
}

fun Spinner.onChoice(block: (String) -> Unit) {
    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = block(choice)
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }
}

fun Context.copyText(label: String, text: String) {
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .setPrimaryClip(ClipData.newPlainText(label, text))
}

fun Context.dialog(title: CharSequence): MaterialAlertDialogBuilder =
    MaterialAlertDialogBuilder(this).setTitle(title)

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
