package eu.dracievajko.lenswright

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Data class representing an output file on the device. */
data class OutputFile(
    val name: String,
    val kind: String,       // image, video, audio, text
    val size: Long,
    val path: String,       // path within output/ folder
    val uri: android.net.Uri, // content:// URI via FileProvider
    val lastModified: Long,
    val meta: Map<String, String> = emptyMap(),
)

/**
 * Default output folder for every job on the phone.
 *
 * Files live under `Android/data/<pkg>/files/output/<kind>/` so the server can
 * list and serve them, and "Save to Downloads" copies them into the public
 * `Download/Lenswright` folder where any file manager can open them.
 */
object OutputStore {
    private const val TAG = "OutputStore"
    private const val META_DIR = ".meta"
    private val KINDS = listOf("image", "video", "audio", "text")

    fun root(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "output").apply { mkdirs() }

    fun kindDir(ctx: Context, kind: String): File = File(root(ctx), kind).apply { mkdirs() }

    /** Write one artifact; returns the descriptor used in API responses. */
    fun store(
        ctx: Context,
        kind: String,
        ext: String,
        data: ByteArray,
        rid: String = "",
        meta: Map<String, Any?> = emptyMap(),
    ): Map<String, Any> {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val safeRid = rid.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(24).trim('-', '_')
        val base = "$stamp-${safeRid.ifEmpty { System.currentTimeMillis().toString(36) }}"
        return writeOutput(ctx, kind, base, ext, data, meta)
    }

    /**
     * Write one artifact under a caller-chosen, sanitized base name. Used by
     * multi-file jobs (video analyze) so all outputs of one video share a
     * predictable stem instead of random timestamp names.
     */
    fun storeNamed(
        ctx: Context,
        kind: String,
        baseName: String,
        ext: String,
        data: ByteArray,
        meta: Map<String, Any?> = emptyMap(),
    ): Map<String, Any> {
        val safeBase = baseName.filter { it.isLetterOrDigit() || it in "._-" }
            .trim('.', '-', '_').take(96).ifEmpty { "output" }
        return writeOutput(ctx, kind, safeBase, ext, data, meta)
    }

    private fun writeOutput(
        ctx: Context,
        kind: String,
        base: String,
        ext: String,
        data: ByteArray,
        meta: Map<String, Any?>,
    ): Map<String, Any> {
        val safeKind = if (kind in KINDS) kind else "text"
        val safeExt = ext.trimStart('.')
            .filter { it.isLetterOrDigit() || it == '.' }
            .take(12).ifEmpty { "bin" }.let { ".$it" }
        var target = File(kindDir(ctx, safeKind), "$base$safeExt")
        var n = 1
        while (target.exists()) {
            target = File(kindDir(ctx, safeKind), "$base-$n$safeExt")
            n++
        }
        target.writeBytes(data)
        if (meta.isNotEmpty()) writeMeta(ctx, safeKind, target.name, meta)
        var savedToDownloads = false
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, target.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(target))
                put(MediaStore.MediaColumns.RELATIVE_PATH,
                    "${android.os.Environment.DIRECTORY_DOWNLOADS}/Lenswright")
            }
            val uri: Uri? = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    target.inputStream().use { it.copyTo(out) }
                }
                savedToDownloads = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "auto-save to Downloads failed for ${target.name}: ${e.message}")
        }
        return mapOf(
            "name" to target.name,
            "kind" to safeKind,
            "size" to data.size,
            "path" to "$safeKind/${target.name}",
            "url" to "/v1/outputs/$safeKind/${target.name}",
            "saved_to_downloads" to savedToDownloads,
        )
    }

    private fun metaPath(ctx: Context, kind: String, name: String): File =
        File(File(root(ctx), META_DIR), "$kind/$name.json")

    /** Sidecar JSON path for one output file; creates its parent on write. */
    fun metaFile(ctx: Context, kind: String, name: String): File =
        metaPath(ctx, kind, name).apply { parentFile?.mkdirs() }

    /**
     * Persist generation metadata next to the output. The sidecar lives under
     * `.meta/` so `list()` never mistakes it for a user-visible output.
     */
    fun writeMeta(ctx: Context, kind: String, name: String, meta: Map<String, Any?>) {
        runCatching {
            val obj = org.json.JSONObject()
            for ((key, value) in meta) obj.put(key, value ?: org.json.JSONObject.NULL)
            metaFile(ctx, kind, name).writeText(obj.toString())
        }.onFailure { Log.w(TAG, "write metadata failed for $name: ${it.message}") }
    }

    fun readMeta(ctx: Context, kind: String, name: String): Map<String, String> {
        val file = metaPath(ctx, kind, name)
        if (!file.isFile) return emptyMap()
        return runCatching {
            val obj = org.json.JSONObject(file.readText())
            val out = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                out[key] = obj.optString(key, "")
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun deleteMetaFor(file: File) {
        val kindDir = file.parentFile ?: return
        val rootDir = kindDir.parentFile ?: return
        runCatching { File(File(rootDir, META_DIR), "${kindDir.name}/${file.name}.json").delete() }
    }

    /**
     * Reserve a live-transcript file path under `output/text/`.
     *
     * The name is `YYYYmmdd-HHmmss-<safe session id>-<source>.txt`. The session
     * id is sanitised with the same rule as [store] and the existing `-n`
     * collision suffix is reused so two sessions never share one file. The
     * parent `text/` directory is created but the file itself is not opened;
     * the caller appends the header and transcript lines. Only text is written.
     */
    fun liveFile(ctx: Context, sessionId: String, source: String): File {
        val stamp = run {
            // Prefer the stamp embedded in the session id (live_YYYYMMDD-HHmmss_...)
            // so the filename matches the session; fall back to now() otherwise.
            val embedded = sessionId.removePrefix("live_").substringBefore("_", "")
            if (embedded.matches(Regex("\\d{8}-\\d{6}"))) embedded
            else SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        }
        val safeSid = sessionId
            .filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .take(24).trim('-', '_')
            .ifEmpty { System.currentTimeMillis().toString(36) }
        val base = "$stamp-$safeSid-$source"
        val dir = kindDir(ctx, "text")
        var target = File(dir, "$base.txt")
        var n = 1
        while (target.exists()) {
            target = File(dir, "$base-$n.txt")
            n++
        }
        return target
    }

    /**
     * Mirror one already-written output file into the public
     * `Download/Lenswright` folder via MediaStore. Reuses the same publish
     * block as [store]; failures are logged, never fatal. Called once when a
     * live session closes, so the final transcript is available to file
     * managers without rewriting on every append.
     */
    fun publish(ctx: Context, file: File) {
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(file))
                put(MediaStore.MediaColumns.RELATIVE_PATH,
                    "${android.os.Environment.DIRECTORY_DOWNLOADS}/Lenswright")
            }
            val uri: Uri? = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "auto-save to Downloads failed for ${file.name}: ${e.message}")
        }
    }

    /**
     * List output files, optionally filtered by kind and sorted by the given criterion.
     *
     * @param ctx Context
     * @param kind Optional filter: "image", "video", "audio", "text", or null for all
     * @param limit Max number of files to return
     * @param sortBy One of: "date", "name", "size"
     * @return List of OutputFile objects sorted accordingly
     */
    fun list(ctx: Context, kind: String? = null, limit: Int = 200, sortBy: String = "date"): List<OutputFile> {
        val kinds = if (kind != null && kind in KINDS) listOf(kind) else KINDS
        val all = ArrayList<OutputFile>()

        for (k in kinds) {
            val dir = kindDir(ctx, k)
            dir.listFiles()?.forEach { f ->
                if (f.isFile) {
                    val mime = mimeOf(f)
                    val uri = android.net.Uri.fromFile(f)
                    all.add(OutputFile(
                        name = f.name,
                        kind = k,
                        size = f.length(),
                        path = "$k/${f.name}",
                        uri = uri,
                        lastModified = f.lastModified(),
                        meta = readMeta(ctx, k, f.name),
                    ))
                }
            }
        }

        return when (sortBy) {
            "name" -> all.sortedBy { it.name.lowercase() }
            "size" -> all.sortedBy { it.size }
            else -> all.sortedByDescending { it.lastModified } // date
        }.take(limit)
    }

    /** Total count and total bytes across all kinds (or a specific kind). */
    fun total(ctx: Context, kind: String? = null): Pair<Int, Long> {
        val files = list(ctx, kind, Int.MAX_VALUE, "date")
        return files.size to files.sumOf { it.size }
    }

    /** Copy every output (or only those of a given kind) into the public Download/Lenswright folder via MediaStore. */
    fun saveAllToDownloads(ctx: Context, kind: String? = null): Int {
        var saved = 0
        for (f in list(ctx, kind, 1000, "date")) {
            val outFile = File(kindDir(ctx, f.kind), f.name)
            if (!outFile.exists()) continue
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(outFile))
                    put(MediaStore.MediaColumns.RELATIVE_PATH,
                        "${android.os.Environment.DIRECTORY_DOWNLOADS}/Lenswright")
                }
                val uri: Uri? = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        outFile.inputStream().use { it.copyTo(out) }
                    }
                    saved++
                }
            } catch (e: Exception) {
                Log.w(TAG, "save ${f.name} failed: ${e.message}")
            }
        }
        return saved
    }

    /** Delete a single output file and its metadata sidecar. */
    fun delete(file: File): Boolean {
        val ok = runCatching { file.delete() }.getOrDefault(false)
        deleteMetaFor(file)
        return ok
    }

    /** Delete all output files (optionally filtered by kind). */
    fun deleteAll(ctx: Context, kind: String? = null): Int {
        var deleted = 0
        val kinds = if (kind != null && kind in KINDS) listOf(kind) else KINDS
        for (k in kinds) {
            kindDir(ctx, k).listFiles()?.forEach { f ->
                if (f.isFile && delete(f)) deleted++
            }
        }
        return deleted
    }

    /** Delete a single file by its path within output/ (e.g. "image/foo.png"). */
    fun deleteByPath(ctx: Context, relPath: String): Boolean {
        val root = root(ctx).canonicalFile
        val target = File(root, relPath).canonicalFile
        // Same-prefix siblings (output-evil/) must not pass a bare startsWith.
        if (!target.path.startsWith(root.path + File.separator) || !target.isFile) return false
        return delete(target)
    }

    private fun mimeOf(f: File): String = when (f.extension.lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "svg" -> "image/svg+xml"
        "txt" -> "text/plain"
        "srt" -> "application/x-subrip"
        "md" -> "text/markdown"
        "json" -> "application/json"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }
}
