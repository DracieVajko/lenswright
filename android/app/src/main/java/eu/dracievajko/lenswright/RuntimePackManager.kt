package eu.dracievajko.lenswright

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Optional Android engine packs, downloaded on demand instead of bundling the
 * developer's local `jniLibs` in every APK. The base APK keeps the Kotlin
 * core and platform libraries; executable engines live under
 * `files/runtime-packs/<package>/<file>` after a verified HTTPS + SHA-256
 * download and are resolved before `nativeLibraryDir`.
 */
object RuntimePackManager {
    private const val CATALOG_ASSET = "runtime_catalog.json"
    @Volatile private var appContext: Context? = null

    fun init(ctx: Context) { appContext = ctx.applicationContext }

    /**
     * Engines that run as separate programs. Android 10+ refuses to execute
     * files from app storage, so these work only when the APK contains them;
     * downloading one would report success and then fail on every run.
     */
    val PROGRAMS = setOf("libsd.so", "libffmpeg.so", "libllamomni.so")

    /** Load a JNI pack from the APK, or from app storage when the APK has none. */
    fun loadJni(packId: String, fileName: String, libName: String) {
        val ctx = appContext
        val downloaded = ctx?.let { File(packDir(it, packId), fileName) }?.takeIf { it.isFile }
        val bundled = ctx?.let { File(it.applicationInfo.nativeLibraryDir, fileName) }?.isFile == true
        if (downloaded != null && !bundled) System.load(downloaded.absolutePath)
        else System.loadLibrary(libName)
    }
    private const val MAX_BYTES = 512L * 1024L * 1024L

    data class PackFile(
        val name: String,
        val url: String,
        val sha256: String,
        val sizeBytes: Long,
    )

    data class Pack(
        val id: String,
        val label: String,
        val version: String,
        val license: String,
        val abis: List<String>,
        val accelerators: List<String>,
        val files: List<PackFile>,
    )

    fun catalog(ctx: Context): List<Pack> {
        val text = try {
            ctx.assets.open(CATALOG_ASSET).bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            return emptyList()
        }
        return try {
            val root = JSONObject(text)
            val arr = root.optJSONArray("packages") ?: return emptyList()
            val out = ArrayList<Pack>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val files = ArrayList<PackFile>()
                val farr = o.optJSONArray("files") ?: continue
                for (j in 0 until farr.length()) {
                    val f = farr.optJSONObject(j) ?: continue
                    files.add(PackFile(
                        name = f.optString("name"),
                        url = f.optString("url"),
                        sha256 = f.optString("sha256").lowercase(),
                        sizeBytes = f.optLong("size_bytes", 0L),
                    ))
                }
                out.add(Pack(
                    id = o.optString("id"),
                    label = o.optString("label", o.optString("id")),
                    version = o.optString("version"),
                    license = o.optString("license"),
                    abis = stringList(o, "abis"),
                    accelerators = stringList(o, "accelerators"),
                    files = files,
                ))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun stringList(o: JSONObject, key: String): List<String> {
        val arr = o.optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
    }

    fun packDir(ctx: Context, id: String): File = File(ctx.filesDir, "runtime-packs/$id")

    fun file(ctx: Context, packId: String, name: String): File? {
        val bundled = File(ctx.applicationInfo.nativeLibraryDir, name)
        if (bundled.isFile && bundled.length() > 0) return bundled
        val downloaded = File(packDir(ctx, packId), name)
        return downloaded.takeIf { name !in PROGRAMS && it.isFile && it.length() > 0 }
    }

    fun status(ctx: Context): Map<String, Any?> {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: ""
        val family = SocProfile.classify(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            hardware = Build.HARDWARE.orEmpty(),
            board = Build.BOARD.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MANUFACTURER.orEmpty() else "",
            socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL.orEmpty() else "",
        )
        val packages = catalog(ctx).map { p ->
            val abiOk = p.abis.isEmpty() || abi in p.abis
            val files = p.files.map { f ->
                val local = file(ctx, p.id, f.name)
                linkedMapOf(
                    "name" to f.name,
                    "url" to f.url,
                    "sha256" to f.sha256,
                    "size_bytes" to f.sizeBytes,
                    "installed" to (local != null),
                    "bundled" to (local?.parentFile?.absolutePath == ctx.applicationInfo.nativeLibraryDir),
                )
            }
            val installed = files.all { (it["installed"] as? Boolean) == true }
            linkedMapOf(
                "id" to p.id,
                "label" to p.label,
                "version" to p.version,
                "license" to p.license,
                "abis" to p.abis,
                "accelerators" to p.accelerators,
                "supported" to abiOk,
                "downloadable" to p.files.none { it.name in PROGRAMS },
                "installed" to installed,
                "files" to files,
            )
        }
        return linkedMapOf(
            "schema_version" to "1.0",
            "hardware" to linkedMapOf(
                "platform" to "android",
                "arch" to abi,
                "soc_family" to family.name.lowercase(),
                "preferred_providers" to SocProfile.providerPreference(family, gpuRequested = true),
            ),
            "packages" to packages,
            "count" to packages.size,
        )
    }

    suspend fun install(ctx: Context, id: String): Map<String, Any?> =
        withContext(Dispatchers.IO) {
            val pack = catalog(ctx).firstOrNull { it.id == id }
                ?: throw IllegalArgumentException("unknown runtime package: $id")
            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: ""
            if (pack.abis.isNotEmpty() && abi !in pack.abis) {
                throw IllegalArgumentException("${pack.id} is not built for $abi")
            }
            if (pack.files.any { it.name in PROGRAMS }) {
                throw IllegalArgumentException(
                    "${pack.id} can only be part of the APK: Android does not run downloaded programs")
            }
            val dir = packDir(ctx, id).apply { mkdirs() }
            val verified = ArrayList<Map<String, Any?>>()
            for (f in pack.files) {
                if (!f.url.startsWith("https://")) {
                    throw IllegalArgumentException("runtime files must use HTTPS")
                }
                if (f.sha256.length != 64) throw IllegalArgumentException("missing SHA-256 for ${f.name}")
                val target = File(dir, f.name)
                if (target.isFile && sha256(target) == f.sha256) {
                    verified.add(mapOf("name" to f.name, "sha256" to f.sha256,
                        "size_bytes" to target.length(), "cached" to true))
                    continue
                }
                downloadVerified(f, target)
                // Android 14 loads code only from files that nobody can write.
                target.setReadOnly()
                verified.add(mapOf("name" to f.name, "sha256" to f.sha256,
                    "size_bytes" to target.length(), "cached" to false))
            }
            val record = linkedMapOf<String, Any?>(
                "runtime_id" to pack.id,
                "label" to pack.label,
                "version" to pack.version,
                "files" to verified,
                "installed_at" to System.currentTimeMillis(),
            )
            File(dir, "record.json").writeText(JSONObject(record).toString())
            record
        }

    private fun downloadVerified(f: PackFile, target: File) {
        val tmp = File(target.parentFile, target.name + ".part")
        try {
            val conn = URL(f.url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15_000
            conn.readTimeout = 300_000
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("download failed: HTTP $code")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_BYTES) throw IllegalStateException("runtime file too large")
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
            conn.disconnect()
            if (f.sizeBytes > 0 && total != f.sizeBytes) {
                throw IllegalStateException("size mismatch for ${f.name}: expected ${f.sizeBytes}, got $total")
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != f.sha256) {
                throw IllegalStateException("sha256 mismatch for ${f.name}")
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) throw IllegalStateException("cannot activate ${f.name}")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
