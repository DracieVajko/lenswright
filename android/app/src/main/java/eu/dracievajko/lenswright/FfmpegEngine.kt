package eu.dracievajko.lenswright

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

data class FfmpegResult(val exitCode: Int, val output: String)

/**
 * Optional FFmpeg engine. The APK ships no ffmpeg binary; when the user
 * supplies one (a `libffmpeg.so` in the native library directory or an
 * executable at the configured path), the full filter graph is used.
 * Otherwise the MediaCodec tools remain the default and unsupported
 * operations answer honestly.
 */
object FfmpegEngine {
    private const val PREFS = "settings"
    private const val KEY_PATH = "ffmpeg_path"
    private const val TIMEOUT_MS = 30L * 60 * 1000

    fun buildCommand(binary: File, args: List<String>): List<String> =
        listOf(binary.absolutePath) + args

    fun isExecutableFile(file: File?): Boolean =
        file != null && file.isFile && file.canExecute()

    fun candidatePaths(ctx: Context): List<File> {
        val out = mutableListOf<File>()
        val configured = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PATH, "").orEmpty()
        if (configured.isNotBlank()) out.add(File(configured))
        out.add(File(ctx.applicationInfo.nativeLibraryDir, "libffmpeg.so"))
        out.add(File(ctx.filesDir, "ffmpeg"))
        RuntimePackManager.file(ctx, "ffmpeg", "libffmpeg.so")?.let { out.add(it) }
        return out.distinct()
    }

    fun binary(ctx: Context): File? =
        candidatePaths(ctx).firstOrNull { isExecutableFile(it) }

    fun status(ctx: Context): Map<String, Any?> {
        val bin = binary(ctx)
        return linkedMapOf(
            "available" to (bin != null),
            "path" to (bin?.absolutePath ?: ""),
            "reason" to if (bin == null) {
                "No ffmpeg binary. MediaCodec tools cover the common operations; " +
                    "drop an executable at files/ffmpeg or set settings[ffmpeg_path]."
            } else "",
        )
    }

    /** Run ffmpeg or return null when no binary is available. */
    fun run(
        ctx: Context,
        args: List<String>,
        timeoutMs: Long = TIMEOUT_MS,
        cancelled: () -> Boolean = { false },
    ): FfmpegResult? {
        val bin = binary(ctx) ?: return null
        val process = try {
            ProcessBuilder(buildCommand(bin, args))
                .redirectErrorStream(true)
                .apply {
                    // ffmpeg links against libc++_shared.so, which lives in the
                    // app's native library directory next to the executable.
                    environment()["LD_LIBRARY_PATH"] =
                        ctx.applicationInfo.nativeLibraryDir
                }
                .start()
        } catch (e: Exception) {
            return FfmpegResult(-1, "could not start ffmpeg: ${e.message}")
        }
        val output = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { output.appendLine(it) }
            }
        }
        reader.start()
        val deadline = System.currentTimeMillis() + timeoutMs
        var cancelledFlag = false
        while (process.isAlive && System.currentTimeMillis() < deadline) {
            if (cancelled()) {
                cancelledFlag = true
                process.destroyForcibly()
                break
            }
            try {
                process.waitFor(150, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                process.destroyForcibly()
                break
            }
        }
        val finished = if (cancelledFlag) false else process.waitFor(2, TimeUnit.SECONDS)
        if (!finished && process.isAlive) process.destroyForcibly()
        reader.join(2000)
        return FfmpegResult(
            if (finished && !cancelledFlag) process.exitValue() else -1,
            output.toString() + when {
                cancelledFlag -> "\nffmpeg cancelled"
                !finished -> "\nffmpeg timed out after ${timeoutMs / 1000}s"
                else -> ""
            },
        )
    }
}
