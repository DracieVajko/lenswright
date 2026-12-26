package eu.dracievajko.lenswright

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.zip.ZipInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/** A download error that repeating the request cannot fix. */
class PermanentDownloadException(message: String) : IOException(message)

/** Resumable HTTP download into a `.part` file, retrying transient failures. */
object ResumableDownload {
    private const val BUFFER = 256 * 1024
    private const val HTTP_RANGE_NOT_SATISFIABLE = 416
    private val DEFAULT_BACKOFF_MS = listOf(1000L, 2000L)

    /**
     * Download [file] to [part]. Each attempt resumes from the bytes that are
     * on disk at that moment: resuming from the size seen before the first
     * attempt would append an overlapping range and corrupt the file.
     */
    suspend fun fetch(
        file: ModelFile,
        part: File,
        hfToken: String = "",
        backoffMs: List<Long> = DEFAULT_BACKOFF_MS,
        onProgress: (Long) -> Unit = {},
        onTotal: (Long) -> Unit = {},
    ) {
        for (attempt in 0..backoffMs.size) {
            currentCoroutineContext().ensureActive()
            try {
                attempt(file, part, hfToken, onProgress, onTotal)
                return
            } catch (e: IOException) {
                if (e is PermanentDownloadException || attempt == backoffMs.size) throw e
                delay(backoffMs[attempt])
            }
        }
    }

    private suspend fun attempt(
        file: ModelFile,
        part: File,
        hfToken: String,
        onProgress: (Long) -> Unit,
        onTotal: (Long) -> Unit,
    ) {
        val existing = if (part.exists()) part.length() else 0L
        val conn = (URL(file.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Odysseus/1.0 (Android)")
            // Gated HuggingFace repos need a bearer token; empty = anonymous.
            if (hfToken.isNotEmpty() && isHuggingFace(file.url)) {
                setRequestProperty("Authorization", "Bearer $hfToken")
            }
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            val code = conn.responseCode
            when {
                code == 401 || code == 403 -> throw PermanentDownloadException(
                    "HTTP $code: access denied for ${file.path}. Add a HuggingFace " +
                        "token in Settings, accept the model licence, or choose an ungated model.")
                code == 404 -> throw PermanentDownloadException(
                    "HTTP 404: ${file.path} is missing at ${file.url}. The catalogue entry is stale.")
                code == HTTP_RANGE_NOT_SATISFIABLE && existing > 0 -> {
                    // The partial file does not fit the remote one: start over.
                    part.delete()
                    throw IOException("HTTP $code: restarting ${file.path}")
                }
                code !in 200..299 -> throw IOException("HTTP $code for ${file.url}")
            }
            // A server that ignores Range answers 200 with the whole file.
            val append = code == HttpURLConnection.HTTP_PARTIAL && existing > 0
            var done = if (append) existing else 0L
            val length = conn.contentLengthLong
            val total = if (length > 0) length + done else 0L
            if (total > 0) onTotal(total)
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buffer = ByteArray(BUFFER)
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
            // Not every HTTP stack reports a connection that dropped early.
            if (done < total) throw IOException("connection lost at $done of $total bytes: ${file.path}")
        } finally {
            conn.disconnect()
        }
        if (part.length() <= 0) throw PermanentDownloadException("empty file ${file.path}")
    }

    private val LAN = Regex("^(127|10|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\.\\d{1,3}\\.\\d{1,3}(\\.\\d{1,3})?$")

    /** Custom models have no checksum, so plain HTTP is accepted from the LAN only. */
    fun isAllowedSource(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return when (uri.scheme?.lowercase()) {
            "https" -> true
            "http" -> host == "localhost" || LAN.matches(host)
            else -> false
        }
    }

    /**
     * The token may only go to HuggingFace over TLS. Custom model URLs are
     * user input, so a substring match would also hand it to
     * `huggingface.co.example.com`.
     */
    fun isHuggingFace(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            (host == "huggingface.co" || host.endsWith(".huggingface.co"))
    }
}

/**
 * Unpacks model archives in place. Any failure is thrown: a half-extracted
 * model must fail the install instead of being recorded as ready.
 */
object ModelArchives {
    private const val MIN_FREE_BYTES = 256L shl 20

    fun extractAll(dir: File) {
        val archives = dir.listFiles { f -> f.isFile && (isZip(f) || isTarBz2(f)) } ?: return
        for (archive in archives) {
            try {
                if (isZip(archive)) extractZip(archive, dir) else extractTarBz2(archive, dir)
            } catch (e: IOException) {
                throw IOException("could not extract ${archive.name}: ${e.message}", e)
            }
            archive.delete()
        }
    }

    private fun isZip(f: File) = f.name.endsWith(".zip", ignoreCase = true)

    private fun isTarBz2(f: File) =
        f.name.endsWith(".tar.bz2", ignoreCase = true) || f.name.endsWith(".tbz2", ignoreCase = true)

    private fun extractZip(archive: File, dir: File) {
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) writeInside(dir, entry.name, zip)
            }
        }
    }

    /**
     * sherpa-onnx archives wrap everything in one top-level directory; its
     * content moves up so tokens.txt and *.onnx sit at the model root.
     */
    private fun extractTarBz2(archive: File, dir: File) {
        val unpacked = File(dir, ".unpack-${archive.name}")
        unpacked.deleteRecursively()
        try {
            TarArchiveInputStream(
                BZip2CompressorInputStream(BufferedInputStream(archive.inputStream())),
            ).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    if (entry.isFile && !entry.isSymbolicLink && !entry.isLink) {
                        writeInside(unpacked, entry.name, tar)
                    }
                }
            }
            val top = unpacked.listFiles().orEmpty()
            if (top.isEmpty()) throw IOException("the archive contains no files")
            val root = top.singleOrNull()?.takeIf { it.isDirectory } ?: unpacked
            for (child in root.listFiles().orEmpty()) {
                val target = File(dir, child.name)
                target.deleteRecursively()
                if (!child.renameTo(target)) throw IOException("cannot move ${child.name}")
            }
        } finally {
            unpacked.deleteRecursively()
        }
    }

    private fun writeInside(dir: File, name: String, input: InputStream) {
        val out = File(dir, name.replace('\\', '/').trimStart('/'))
        if (!out.canonicalPath.startsWith(dir.canonicalPath + File.separator)) {
            throw IOException("entry escapes the model directory: $name")
        }
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { sink ->
            val buffer = ByteArray(256 * 1024)
            var sinceCheck = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                sink.write(buffer, 0, n)
                sinceCheck += n
                // A decompression bomb must not fill the phone.
                if (sinceCheck > 32L shl 20) {
                    sinceCheck = 0
                    if (dir.usableSpace in 1 until MIN_FREE_BYTES) {
                        throw IOException("not enough free space to unpack the archive")
                    }
                }
            }
        }
    }
}
