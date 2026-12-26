package eu.dracievajko.lenswright

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** One published version, already checked for the expected names and addresses. */
data class AppRelease(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val sizeBytes: Long,
    val sha256: String,
    val pageUrl: String,
)

/**
 * App updates from this project's own GitHub releases.
 *
 * Trust chain: HTTPS to GitHub, then the SHA-256 GitHub publishes for the
 * file, then the signing certificate, which must be the one of the installed
 * app. The checksum comes from the same place as the file, so it only proves
 * an intact download; the certificate proves the origin. Android repeats the
 * certificate check itself when it installs. Nothing is installed silently.
 */
object AppUpdate {
    const val REPOSITORY = "DracieVajko/lenswright-android"
    const val KEY_AUTO_CHECK = "update_auto_check"
    const val KEY_NOTIFIED = "update_notified_version"
    private const val API = "https://api.github.com/repos/$REPOSITORY/releases/latest"
    private const val DOWNLOADS = "https://github.com/$REPOSITORY/releases/download/"
    private const val MAX_APK_BYTES = 400L shl 20
    private const val MAX_JSON_BYTES = 1 shl 20
    private val TAG = Regex("^android-v(\\d+\\.\\d+\\.\\d+)$")
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun apkName(version: String) = "Lenswright-$version-android.apk"

    /** Hosts GitHub serves release files from. */
    fun isTrustedUrl(url: String): Boolean {
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        val host = u.host.lowercase()
        return u.protocol == "https" && u.userInfo == null && (u.port == -1 || u.port == 443) &&
            (host == "github.com" || host == "api.github.com" || host.endsWith(".githubusercontent.com"))
    }

    /** Null when the release is not a complete Android release of this app. */
    fun parse(json: String): AppRelease? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (root.optBoolean("draft") || root.optBoolean("prerelease")) return null
        val version = TAG.matchEntire(root.optString("tag_name"))?.groupValues?.get(1) ?: return null
        val assets = root.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("name") != apkName(version)) continue
            val url = a.optString("browser_download_url")
            val sha = a.optString("digest").removePrefix("sha256:").lowercase()
            val size = a.optLong("size")
            if (!url.startsWith(DOWNLOADS) || !SHA256.matches(sha) || size !in 1..MAX_APK_BYTES) return null
            val page = root.optString("html_url").takeIf { it.startsWith("https://github.com/$REPOSITORY/") }
                ?: "https://github.com/$REPOSITORY/releases"
            return AppRelease(version, root.optString("body").trim().take(8000), url, size, sha, page)
        }
        return null
    }

    fun isNewer(candidate: String, installed: String): Boolean {
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(candidate)
        val b = parts(installed)
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (d != 0) return d > 0
        }
        return false
    }

    /** Latest release, or null when nothing usable is published. Blocking. */
    fun fetchLatest(): AppRelease? {
        val conn = open(API, 15_000)
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (conn.responseCode == 404) return null
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_JSON_BYTES) throw IOException("release information is too large")
                }
            }
            return parse(out.toString("UTF-8"))
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, timeout: Int): HttpURLConnection {
        require(isTrustedUrl(url)) { "untrusted download address" }
        return (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = timeout
            setRequestProperty("User-Agent", "Lenswright-Android")
        }
    }

    /** Follow redirects by hand so that every hop stays on GitHub. */
    private fun openDownload(start: String): HttpURLConnection {
        var url = start
        repeat(5) {
            val conn = open(url, 60_000)
            val code = conn.responseCode
            if (code == 200) return conn
            val next = conn.getHeaderField("Location")
            conn.disconnect()
            if (code !in setOf(301, 302, 303, 307, 308) || next == null) throw IOException("HTTP $code")
            url = URL(URL(url), next).toString()
        }
        throw IOException("too many redirects")
    }

    fun updateDir(ctx: Context): File = File(ctx.cacheDir, "updates")

    /** Download and check the size and SHA-256. The file is deleted on any failure. Blocking. */
    fun download(
        ctx: Context,
        release: AppRelease,
        cancelled: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
    ): File {
        val dir = updateDir(ctx)
        dir.deleteRecursively()
        if (!dir.mkdirs()) throw IOException("cannot create ${dir.name}")
        if (dir.usableSpace < release.sizeBytes * 2) throw IOException("not enough free space")
        val target = File(dir, apkName(release.version))
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            val conn = openDownload(release.apkUrl)
            try {
                conn.inputStream.use { input ->
                    target.outputStream().use { out ->
                        val buffer = ByteArray(128 * 1024)
                        var shown = -1
                        while (true) {
                            if (cancelled()) throw IOException("cancelled")
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > release.sizeBytes) throw IOException("the file is larger than announced")
                            digest.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                            val percent = (100 * total / release.sizeBytes).toInt()
                            if (percent != shown) { shown = percent; onProgress(percent) }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            if (total != release.sizeBytes) throw IOException("the download is incomplete")
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != release.sha256) throw SecurityException("SHA-256 does not match")
            return target
        } catch (e: Exception) {
            target.delete()
            throw e
        }
    }

    enum class ApkProblem { UNREADABLE, OTHER_APP, NOT_NEWER, OTHER_SIGNER }

    /** Null when [apk] is a newer version of this very app, signed with the same key. */
    fun checkApk(ctx: Context, apk: File): ApkProblem? {
        val pm = ctx.packageManager
        val candidate = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return ApkProblem.UNREADABLE
        val installed = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return compare(
            ctx.packageName, PackageInfoCompat.getLongVersionCode(installed), signers(installed),
            candidate.packageName, PackageInfoCompat.getLongVersionCode(candidate), signers(candidate),
        )
    }

    internal fun compare(
        ownPackage: String, ownCode: Long, ownSigners: Set<String>,
        otherPackage: String?, otherCode: Long, otherSigners: Set<String>,
    ): ApkProblem? = when {
        otherPackage != ownPackage -> ApkProblem.OTHER_APP
        ownSigners.isEmpty() || otherSigners != ownSigners -> ApkProblem.OTHER_SIGNER
        otherCode <= ownCode -> ApkProblem.NOT_NEWER
        else -> null
    }

    private fun signers(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()

    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    /** Android's own page where the user allows this app to open the installer. */
    fun permissionIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))

    /** Android's installer; the user confirms there. */
    fun installIntent(ctx: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
