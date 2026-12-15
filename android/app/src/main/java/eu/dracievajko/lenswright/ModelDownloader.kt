package eu.dracievajko.lenswright

import android.content.Context
import android.os.StatFs
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

/**
// ---------- custom models (own URL) ----------
 *
* Why not DownloadManager:
*  - DownloadManager cannot handle multi-file models (LCM DreamShaper has 7 files),
*  - its result cannot be verified when the Activity is dead,
*  - it cannot name the target subdirectory after the model.
 *
* Guarantees:
 *  - resume via HTTP Range (`<file>.part`),
*  - staging `models/.staging/<id>/` → atomic move after completion,
*  - `.READY` manifest with sizes and SHA-256 (when known),
*  - progress available through both API and UI.
 */
enum class InstallState { IDLE, QUEUED, DOWNLOADING, VERIFYING, DONE, FAILED, CANCELLED }

data class InstallProgress(
    val assetId: String,
    var state: InstallState = InstallState.IDLE,
    var bytesDone: Long = 0,
    var bytesTotal: Long = 0,
    var fileIndex: Int = 0,
    var fileCount: Int = 0,
    var error: String = "",
) {
    val percent: Int
        get() = if (bytesTotal <= 0) 0 else ((bytesDone * 100) / bytesTotal).toInt().coerceIn(0, 100)
}

class ModelDownloader(private val ctx: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val states = ConcurrentHashMap<String, InstallProgress>()
    private val prefs = ctx.getSharedPreferences("models", Context.MODE_PRIVATE)

    // ---------- cesty ----------

    fun modelsDir(): File = File(ctx.getExternalFilesDir(null), "models").apply { mkdirs() }

    fun modelDir(assetId: String): File = File(modelsDir(), assetId)

    private fun stagingDir(assetId: String): File =
        File(modelsDir(), ".staging/$assetId").apply { mkdirs() }

    private fun manifest(assetId: String): File = File(modelsDir(), "$assetId.READY")

    // ---------- stav ----------

/** True only if the manifest exists and all files from it are present. */
    fun isReady(assetId: String): Boolean {
        val man = manifest(assetId)
        val dir = modelDir(assetId)
        if (!man.exists()) return false
        return try {
            val json = JSONObject(man.readText())
            val files = json.optJSONArray("files") ?: return false
            for (i in 0 until files.length()) {
                val o = files.getJSONObject(i)
                val f = File(dir, o.getString("path"))
                if (!f.isFile || f.length() <= 0) return false
            }
            true
        } catch (e: Exception) {
// Legacy marker from the DownloadManager era ("OK\nsha256=…"): the dir with
// weights is valid, so migrate it to a JSON manifest.
            Log.w(TAG, "legacy marker for $assetId, migrating")
            migrateLegacy(assetId, dir)
        }
    }

    private fun migrateLegacy(assetId: String, dir: File): Boolean {
        if (!dir.isDirectory) return false
        val files = dir.walkTopDown().filter { it.isFile && it.length() > 0 }.toList()
        if (files.isEmpty()) return false
        val jsonFiles = JSONArray()
        files.forEach { f ->
            jsonFiles.put(
                JSONObject()
                    .put("path", f.relativeTo(dir).path.replace('\\', '/'))
                    .put("size", f.length())
                    .put("sha256", "")
            )
        }
        manifest(assetId).writeText(
            JSONObject()
                .put("id", assetId)
                .put("kind", "")
                .put("engine", "")
                .put("files", jsonFiles)
                .put("migrated", true)
                .toString(2)
        )
        return true
    }

    fun installedSizeMb(assetId: String): Long {
        val dir = modelDir(assetId)
        if (!dir.exists()) return 0
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } / (1024 * 1024)
    }

/** Main model file (whisper .bin, onnx, gguf, safetensors…). */
    fun getModelFile(assetId: String): File? {
        val dir = modelDir(assetId)
        if (!dir.isDirectory) return null
        val exts = setOf("bin", "gguf", "onnx", "param", "safetensors")
        return dir.walkTopDown().firstOrNull { it.isFile && it.extension.lowercase() in exts }
            ?: dir.walkTopDown().firstOrNull { it.isFile }
    }

    fun progress(assetId: String): InstallProgress? = states[assetId]

    fun allProgress(): Map<String, InstallProgress> = states.toMap()

    fun isDownloading(assetId: String): Boolean = jobs.containsKey(assetId)

// ---------- installation ----------

    fun enqueue(asset: ModelAsset) {
        if (asset.files.isEmpty()) throw IOException("model ${asset.id} has no download source")
        if (isDownloading(asset.id)) return
        states[asset.id] = InstallProgress(asset.id, state = InstallState.QUEUED)
        jobs[asset.id] = scope.launch { runDownload(asset) }
    }

    fun cancel(assetId: String) {
        jobs[assetId]?.cancel()
        jobs.remove(assetId)
        states[assetId]?.state = InstallState.CANCELLED
    }

    fun uninstall(assetId: String): Boolean {
        cancel(assetId)
        states[assetId] = InstallProgress(assetId, state = InstallState.IDLE)
        modelDir(assetId).deleteRecursively()
        stagingDir(assetId).deleteRecursively()
        manifest(assetId).delete()
        if (customAssets().any { it.id == assetId }) removeCustom(assetId)
        return !modelDir(assetId).exists() && !manifest(assetId).exists()
    }

// ---------- custom models (own URL) ----------

    fun customAssets(): List<ModelAsset> {
        val raw = prefs.getString(KEY_CUSTOM, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ModelAsset(
                    id = o.getString("id"),
                    kind = o.optString("kind", "custom"),
                    label = o.optString("label", o.getString("id")),
                    engine = o.optString("engine", "custom"),
                    note = o.optString("note", "Custom model"),
                    custom = true,
                    files = listOf(
                        ModelFile(
                            path = o.getString("file"),
                            url = o.getString("url"),
                            sizeMb = o.optLong("sizeMb", 0),
                        ),
                    ),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "bad custom model list: ${e.message}")
            emptyList()
        }
    }

/** All models = built-in catalog + user models. */
    fun allAssets(): List<ModelAsset> = ModelCatalog.assets + customAssets()

    /** Model directories that no current asset or custom entry claims. */
    fun orphanIds(): List<String> {
        val known = allAssets().map { it.id }.toSet()
        return modelsDir().listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") && it.name !in known }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
    }

    fun findAsset(id: String): ModelAsset? = allAssets().firstOrNull { it.id == id }

    /**
     * Installed folders whose catalogue entry was removed. They stay usable
     * (manifest-driven) until the user deletes them from Models.
     */
    fun orphanAssets(): List<ModelAsset> = orphanIds().mapNotNull { id ->
        val man = manifest(id)
        if (!man.isFile) null else OrphanAssets.fromManifest(id, man.readText())
    }

    /**
* Register a custom model from any direct URL (GGUF/ONNX/bin/safetensors)
* and start downloading it into `models/<name>/` immediately.
     */
    fun addCustom(name: String, kind: String, url: String, label: String = ""): ModelAsset {
        val clean = sanitizeName(name)
        require(clean.isNotBlank()) { "invalid model name" }
        require(url.startsWith("http://") || url.startsWith("https://")) { "url must be http(s)" }
        if (findAsset(clean) != null) throw IOException("model '$clean' already exists")

        val fileName = safeFileName(
            url.substringAfterLast('/').substringBefore('?'), "$clean.bin")
        val asset = ModelAsset(
            id = clean,
            kind = kind.ifBlank { "custom" },
            label = label.ifBlank { clean },
            engine = "custom",
            note = "Custom model from $url",
            custom = true,
            files = listOf(ModelFile(path = fileName, url = url, sizeMb = 0)),
        )
        val arr = try { JSONArray(prefs.getString(KEY_CUSTOM, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        arr.put(
            JSONObject()
                .put("id", asset.id)
                .put("kind", asset.kind)
                .put("label", asset.label)
                .put("url", url)
                .put("file", fileName)
                .put("sizeMb", 0)
        )
        prefs.edit().putString(KEY_CUSTOM, arr.toString()).apply()
        enqueue(asset)
        return asset
    }

    /**
     * Import a model file that already exists on the phone. The bytes go into
     * `models/<id>/`, a normal `.READY` manifest is written, and the model is
     * registered as a custom local asset so every picker can use it.
     */
    fun importLocal(
        name: String,
        kind: String,
        engine: String,
        fileName: String,
        bytes: ByteArray,
    ): ModelAsset {
        require(bytes.isNotEmpty()) { "empty file" }
        return importLocalStream(
            name, kind, engine, fileName,
            java.io.ByteArrayInputStream(bytes), bytes.size.toLong(),
        )
    }

    /**
     * Streaming import for multi-GB checkpoints. Reads the SAF stream straight
     * into `models/<id>/` so a 2–7 GB GGUF never becomes a ByteArray.
     */
    fun importLocalStream(
        name: String,
        kind: String,
        engine: String,
        fileName: String,
        input: InputStream,
        declaredBytes: Long = 0L,
    ): ModelAsset {
        val clean = LocalImportPlan.modelId(name, allAssets().map { it.id }.toSet())
        val dir = modelDir(clean)
        if (dir.exists()) throw IOException("model '$clean' already exists")
        val safeName = LocalImportPlan.fileName(fileName)
        try {
            dir.mkdirs()
            val target = File(dir, safeName)
            var written = 0L
            input.use { source ->
                FileOutputStream(target).use { sink ->
                    val buffer = ByteArray(1 shl 20)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                        written += read
                    }
                }
            }
            if (written <= 0L) throw IOException("empty file")
            val sha = sha256(target)
            manifest(clean).writeText(
                LocalImportPlan.manifest(
                    id = clean,
                    kind = kind,
                    engine = engine,
                    files = listOf(LocalImportPlan.LocalFile(safeName, written)),
                    shas = mapOf(safeName to sha),
                ))
            val asset = ModelAsset(
                id = clean,
                kind = kind.ifBlank { "custom" },
                label = name.ifBlank { clean },
                engine = engine.ifBlank { "custom" },
                note = if (declaredBytes > 0L) {
                    "Imported from this phone (${written / 1048576} MB)"
                } else {
                    "Imported from this phone"
                },
                custom = true,
                files = listOf(ModelFile(
                    path = safeName,
                    url = "local://$safeName",
                    sizeMb = written / 1_000_000L,
                    sha256 = sha,
                )),
            )
            val arr = try {
                JSONArray(prefs.getString(KEY_CUSTOM, "[]") ?: "[]")
            } catch (_: Exception) {
                JSONArray()
            }
            arr.put(JSONObject()
                .put("id", asset.id).put("kind", asset.kind).put("label", asset.label)
                .put("url", "local://$safeName").put("file", safeName)
                .put("sizeMb", asset.sizeMb).put("engine", asset.engine))
            prefs.edit().putString(KEY_CUSTOM, arr.toString()).apply()
            Log.i(TAG, "imported ${asset.id} ($written bytes) from local storage")
            return asset
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
    }

    fun removeCustom(assetId: String) {
        val arr = try { JSONArray(prefs.getString(KEY_CUSTOM, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") != assetId) out.put(o)
        }
        prefs.edit().putString(KEY_CUSTOM, out.toString()).apply()
    }

    private fun sanitizeName(name: String): String =
        name.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").replace(Regex("^[._]+"), "").take(64)

    /** A URL's last segment as a plain file name; never `..` or a path. */
    private fun safeFileName(raw: String, fallback: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        return if (base.isEmpty() || base == "." || base == "..") fallback else base
    }

    // ---------- download engine ----------

    private suspend fun runDownload(asset: ModelAsset) {
        val st = states.getOrPut(asset.id) { InstallProgress(asset.id) }
        st.state = InstallState.QUEUED
        st.error = ""
        st.fileCount = asset.files.size
        st.bytesTotal = asset.files.sumOf { it.sizeMb } * 1024L * 1024L
        st.bytesDone = 0

        val staging = stagingDir(asset.id)
        var completed = 0L
        try {
            val available = runCatching {
                modelsDir().mkdirs()
                StatFs(modelsDir().absolutePath).availableBytes
            }.getOrNull()
            if (available != null) {
                spaceRefusal(st.bytesTotal * 2 + 512L * 1024 * 1024, available)
                    ?.let { reason ->
                        st.state = InstallState.FAILED
                        st.error = reason
                        Log.w(TAG, "download ${asset.id} refused: $reason")
                        return
                    }
            }
            asset.files.forEachIndexed { index, file ->
                currentCoroutineContext().ensureActive()
                st.state = InstallState.DOWNLOADING
                st.fileIndex = index
                val target = File(staging, file.path)
                val stagingRoot = staging.canonicalPath + File.separator
                if (!target.canonicalPath.startsWith(stagingRoot)) {
                    throw IOException("unsafe model file path: ${file.path}")
                }
                val base = completed
                downloadFile(
                    file, target,
                    onProgress = { done -> st.bytesDone = base + done },
                    onTotal = { total -> if (file.sizeMb <= 0 && total > 0) st.bytesTotal += total },
                )
                completed += if (file.sizeMb > 0) file.sizeMb * 1024L * 1024L else target.length()
                st.bytesDone = completed
            }

            st.state = InstallState.VERIFYING
            val target = modelDir(asset.id).apply { deleteRecursively(); mkdirs() }
            staging.copyRecursively(target, overwrite = true)
            staging.deleteRecursively()
            writeManifest(asset, target)
            st.bytesDone = st.bytesTotal.coerceAtLeast(completed)
            st.state = InstallState.DONE
            Log.i(TAG, "installed ${asset.id} (${st.bytesDone / 1048576} MB)")
        } catch (e: CancellationException) {
            st.state = InstallState.CANCELLED
            throw e
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) {
                // A cancelled socket read surfaces as IOException, not
                // CancellationException, on some Android versions.
                st.state = InstallState.CANCELLED
                throw CancellationException("cancelled ${asset.id}")
            }
            st.state = InstallState.FAILED
            st.error = e.message ?: e.javaClass.simpleName
            Log.e(TAG, "download ${asset.id} failed: ${e.message}", e)
        } finally {
            jobs.remove(asset.id)
        }
    }

    private suspend fun downloadFile(
        file: ModelFile,
        target: File,
        onProgress: (Long) -> Unit,
        onTotal: (Long) -> Unit,
    ) {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".part")
        val expected = file.sizeMb * 1024L * 1024L
        var existing = if (part.exists()) part.length() else 0L

        if (expected > 0 && existing == expected) {
            replace(target, part)
            verifySha(file, target)
            return
        }

        val conn = (URL(file.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Odysseus/1.0 (Android)")
            // Gated HuggingFace repos need a bearer token; empty = anonymous.
            val hfToken = AppConfig.hfToken.trim()
            if (hfToken.isNotEmpty() && file.url.contains("huggingface.co")) {
                setRequestProperty("Authorization", "Bearer $hfToken")
            }
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }

        try {
            val code = conn.responseCode
            if (code == 401 || code == 403) {
                throw IOException(
                    "HTTP $code: access denied for ${file.path}. Add a HuggingFace " +
                        "token in Settings, accept the model licence, or choose an ungated model.")
            }
            if (code == 404) {
                throw IOException(
                    "HTTP 404: ${file.path} is missing at ${file.url}. " +
                        "The catalogue entry is stale.")
            }
            if (code !in 200..299) throw IOException("HTTP $code for ${file.url}")

            val append = code == 206 && existing > 0
            if (!append) existing = 0L
            val total = conn.contentLengthLong + existing
            if (total > 0) onTotal(total)
            val buffer = ByteArray(256 * 1024)
            var done = existing

            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        onProgress(done)
                    }
                }
            }
            Log.i(TAG, "downloaded ${file.path}: ${done / 1048576} MB / ${if (total > 0) total / 1048576 else '?'} MB")
        } finally {
            conn.disconnect()
        }

        if (part.length() <= 0) throw IOException("empty file ${file.path}")
        replace(target, part)
        verifySha(file, target)
    }

    private fun replace(target: File, part: File) {
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("rename failed: ${part.name}")
    }

    private fun verifySha(file: ModelFile, target: File) {
        val expected = file.sha256
        if (expected.isBlank() || expected.startsWith("TODO")) return
        val actual = sha256(target)
        if (!actual.equals(expected, ignoreCase = true)) {
            target.delete()
            throw IOException("sha256 mismatch for ${file.path}: expected $expected, got $actual")
        }
    }

    /**
     * Compute SHA-256 of a file and store it in the manifest for future verification.
     * Called after a successful download when no SHA-256 was provided in the catalog.
     */
    private fun computeAndStoreSha(file: ModelFile, target: File): String {
        val actual = sha256(target)
        Log.i(TAG, "computed sha256 for ${file.path}: $actual")
        return actual
    }

    /**
     * Verify a file against a stored SHA-256 from the manifest.
     * Returns true if verified or no hash available, false if mismatch.
     */
    fun verifyStoredSha(assetId: String, relativePath: String): Boolean {
        val man = manifest(assetId)
        if (!man.exists()) return true
        return try {
            val json = JSONObject(man.readText())
            val files = json.optJSONArray("files") ?: return true
            for (i in 0 until files.length()) {
                val o = files.getJSONObject(i)
                if (o.optString("path") == relativePath) {
                    val stored = o.optString("sha256", "")
                    if (stored.isBlank()) return true
                    val actual = sha256(File(modelDir(assetId), relativePath))
                    if (!actual.equals(stored, ignoreCase = true)) {
                        Log.w(TAG, "sha256 mismatch for $assetId/$relativePath: stored=$stored actual=$actual")
                        return false
                    }
                    return true
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "verifyStoredSha failed: ${e.message}")
            true
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun writeManifest(asset: ModelAsset, dir: File) {
        // Archives are extracted first: the manifest must describe the files the
        // engine will load. Recording the .zip path (deleted by unzipArchives)
        // made isReady() false forever, so upscale answered 503 "not downloaded"
        // even though the download had finished.
        unzipArchives(dir)
        val shaByName = asset.files.associate { f ->
            val sha = if (f.sha256.isNotBlank() && !f.sha256.startsWith("TODO")) {
                f.sha256
            } else {
                // Compute SHA-256 on first successful download
                try { computeAndStoreSha(f, File(dir, f.path)) } catch (_: Exception) { "" }
            }
            f.path to sha
        }
        val files = JSONArray()
        dir.walkTopDown()
            .filter { it.isFile && it.length() > 0 }
            .sortedBy { it.absolutePath }
            .forEach { f ->
                val rel = f.relativeTo(dir).invariantSeparatorsPath
                files.put(
                    JSONObject()
                        .put("path", rel)
                        .put("size", f.length())
                        .put("sha256", shaByName[rel] ?: "")
                )
            }
        if (files.length() == 0) {
            throw java.io.IOException("install finished with no files in ${dir.name}")
        }
        // Fail the install instead of reporting "downloaded" for a model the
        // engine cannot load. Runs after extraction, before the manifest.
        validateInstall(asset, dir)?.let { problem ->
            throw java.io.IOException("install unusable: $problem")
        }
        val root = JSONObject()
            .put("id", asset.id)
            .put("kind", asset.kind)
            .put("engine", asset.engine)
            .put("files", files)
            .put("finished_at", System.currentTimeMillis())
        manifest(asset.id).writeText(root.toString(2))
        Log.i(TAG, "manifest ${asset.id}: ${files.length()} file(s)")
    }

    /**
     * Post-download build/verification.
     *
     * Some models need more than "the files exist": Real-ESRGAN needs a
     * matching .param/.bin pair, Whisper needs model.bin, ONNX engines need at
     * least one .onnx. Without this check the UI said "installed" and the first
     * request failed with 503.
     *
     * @return null when usable, otherwise a human-readable reason.
     */
    private fun validateInstall(asset: ModelAsset, dir: File): String? {
        val files = dir.walkTopDown().filter { it.isFile && it.length() > 0 }.toList()
        val has = { ext: String -> files.any { it.extension.equals(ext, true) } }

        if (asset.id.startsWith("realesrgan", true) || asset.kind == "upscale") {
            val params = files.filter { it.extension.equals("param", true) }
            if (params.isEmpty()) return "no .param weights (ncnn needs .param + .bin)"
            val preferred = params.firstOrNull {
                it.name.equals("realesrgan-x4plus.param", true)
            } ?: params.firstOrNull {
                it.name.contains("x4plus", true) && !it.name.contains("anime", true)
            } ?: params.first()
            val stem = preferred.nameWithoutExtension
            val bin = files.firstOrNull { it.name == "$stem.bin" }
                ?: files.firstOrNull { it.extension.equals("bin", true) }
            if (bin == null) return "no matching .bin for ${preferred.name}"
            return null
        }

        if (asset.kind == "audio") {
            // whisper.cpp checkpoints are ggml-*.bin; llama.cpp-omni audio
            // models are .gguf. Both are loadable; only an empty/unknown file
            // set is unusable.
            val hasWhisperGgml = files.any {
                it.extension.equals("bin", true) && it.name.startsWith("ggml-")
            }
            if (files.none { it.name == "model.bin" || it.extension.equals("gguf", true) || hasWhisperGgml }) {
                return "no ggml-*.bin / model.bin / .gguf in the audio model"
            }
            return null
        }

        // Require the runtime format the catalog promised. Derived from the
        // declared file list, not from the kind, so a LoRA-only asset is fine.
        val declaredExts = asset.files.map { it.path.substringAfterLast('.', "").lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        if ("onnx" in declaredExts && !has("onnx")) {
            return "no .onnx file in the model"
        }
        if ("gguf" in declaredExts && !has("gguf")) {
            return "no .gguf file in the model"
        }
        return null
    }

    private fun unzipArchives(dir: File) {
        val zips = dir.listFiles { f -> f.isFile && f.extension.equals("zip", true) } ?: return
        for (zipFile in zips) {
            try {
                ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val out = File(dir, entry.name)
                        if (!out.canonicalPath.startsWith(dir.canonicalPath)) {
                            Log.w(TAG, "zip slip skipped: ${entry.name}")
                        } else if (entry.isDirectory) {
                            out.mkdirs()
                        } else {
                            out.parentFile?.mkdirs()
                            FileOutputStream(out).use { zip.copyTo(it) }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
                zipFile.delete()
            } catch (e: Exception) {
                Log.w(TAG, "unzip failed for ${zipFile.name}: ${e.message}")
            }
        }
    }

    companion object {
        private const val TAG = "ModelDownloader"
        private const val KEY_CUSTOM = "custom_models"

        /** Null when the download+staging copy fits; otherwise a human reason. */
        fun spaceRefusal(requiredBytes: Long, availableBytes: Long): String? {
            if (availableBytes >= requiredBytes) return null
            val needMb = requiredBytes / 1048576
            val freeMb = availableBytes / 1048576
            return "insufficient disk: need about ${needMb} MB, free ${freeMb} MB"
        }
    }
}
