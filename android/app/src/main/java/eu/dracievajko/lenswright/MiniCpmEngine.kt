package eu.dracievajko.lenswright

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

data class MiniCpmResult(
    val ok: Boolean,
    val text: String,
    val error: String,
    val elapsedMs: Long,
    val maxTokens: Int = 0,
    /** llama.cpp's own decode number, parsed from the log when present. */
    val decodeTps: Double? = null,
)

/**
 * OpenBMB MiniCPM-V 4.7 35B-A3B through `llama.cpp-omni` (LES).
 *
 * This is deliberately a separate engine from [SmolVlmEngine]: the LCO GGUF
 * layout (expert-major routed experts + `les.moe.descriptor`) cannot be read by
 * standard llama.cpp, and the 35B model is an optional 16.6 GB download.
 */
object MiniCpmEngine {
    const val BINARY = "libllamomni.so"
    const val TIMEOUT_SECONDS = 30L * 60

    fun binary(ctx: Context): File? =
        File(ctx.applicationInfo.nativeLibraryDir, BINARY).takeIf { it.isFile }

    fun status(ctx: Context): Map<String, Any?> {
        val bin = binary(ctx)
        val models = runCatching { installedModels(ctx) }.getOrElse { emptyList() }
        return linkedMapOf(
            "available" to (bin != null),
            "path" to (bin?.absolutePath ?: ""),
            "engine" to "llama.cpp-omni (LES)",
            "model_format" to "LCO GGUF (expert-major) + mmproj",
            "models" to models,
            "note" to if (bin == null) {
                "Build with android/tools/build_llama_omni.ps1"
            } else {
                "MiniCPM-V 4.7 35B-A3B; needs the LCO Q3_gud GGUF and mmproj."
            },
        )
    }

    /** Model folders that contain both the LCO GGUF and an mmproj. */
    fun installedModels(ctx: Context): List<Map<String, Any?>> {
        val root = ModelDownloader(ctx).modelsDir()
        return root.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir ->
                val pair = findModelFiles(dir) ?: return@mapNotNull null
                linkedMapOf(
                    "id" to dir.name,
                    "model" to pair.first.absolutePath,
                    "mmproj" to pair.second.absolutePath,
                    "model_mb" to pair.first.length() / (1024 * 1024),
                    "mmproj_mb" to pair.second.length() / (1024 * 1024),
                )
            }
            ?.sortedBy { it["id"] as String }
            ?: emptyList()
    }

    fun findModelFiles(dir: File): Pair<File, File>? {
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        val model = files.firstOrNull {
            it.name.endsWith(".gguf", ignoreCase = true) &&
                (it.name.startsWith("LCO-", ignoreCase = true) ||
                    it.name.contains("q3gud", ignoreCase = true) ||
                    it.name.contains("les", ignoreCase = true))
        } ?: files.filter {
            it.name.endsWith(".gguf", ignoreCase = true) &&
                !it.name.contains("mmproj", ignoreCase = true)
        }.maxByOrNull { it.length() }
        val mmproj = files.firstOrNull {
            it.name.contains("mmproj", ignoreCase = true) &&
                it.name.endsWith(".gguf", ignoreCase = true)
        }
        return if (model != null && mmproj != null) model to mmproj else null
    }

    @Synchronized
    fun generate(
        ctx: Context,
        modelDir: File,
        prompt: String,
        maxTokens: Int = 128,
        slots: Int = MiniCpmArgs.DEFAULT_SLOTS,
        context: Int = MiniCpmArgs.DEFAULT_CONTEXT,
        threads: Int = MiniCpmArgs.DEFAULT_THREADS,
        temperature: Float = 0.2f,
        depth: Int = 1,
    ): MiniCpmResult {
        val started = System.currentTimeMillis()
        val bin = binary(ctx)
            ?: return MiniCpmResult(false, "", "libllamomni.so is not bundled", 0)
        val pair = findModelFiles(modelDir)
            ?: return MiniCpmResult(
                false, "",
                "missing LCO GGUF or mmproj in ${modelDir.absolutePath}",
                System.currentTimeMillis() - started,
            )
        val log = File(ctx.cacheDir, "les-${System.nanoTime()}.log")
        val args = MiniCpmArgs.chat(
            model = pair.first,
            mmproj = pair.second,
            prompt = prompt,
            maxTokens = maxTokens,
            slots = slots,
            context = context,
            threads = threads,
            temperature = temperature,
            logFile = log,
        )
        val process = try {
            ProcessBuilder(listOf(bin.absolutePath) + args)
                .redirectErrorStream(true)
                .apply { environment().putAll(MiniCpmArgs.environment(depth)) }
                .start()
        } catch (e: Exception) {
            return MiniCpmResult(
                false, "", "could not start llama.cpp-omni: ${e.message}",
                System.currentTimeMillis() - started,
            )
        }
        val output = StringBuilder()
        val reader = Thread {
            try {
                process.inputStream.bufferedReader().use { output.append(it.readText()) }
            } catch (_: Exception) {
                // process was killed
            }
        }.apply { isDaemon = true; start() }
        val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        val elapsed = System.currentTimeMillis() - started
        if (!finished) {
            process.destroyForcibly()
            reader.join(2000)
            return MiniCpmResult(false, "", "timed out after ${TIMEOUT_SECONDS}s", elapsed)
        }
        reader.join(3000)
        val cleaned = cleanOutput(output.toString(), prompt)
        val logText = if (log.isFile) log.readText() else ""
        val logTail = logText.takeLast(1200)
        val decodeTps = Regex("([0-9]+(?:\\.[0-9]+)?) tokens per second")
            .findAll(logText)
            .lastOrNull()
            ?.groupValues?.getOrNull(1)
            ?.toDoubleOrNull()
        log.delete()
        return if (process.exitValue() == 0 && cleaned.isNotBlank()) {
            MiniCpmResult(true, cleaned, "", elapsed, maxTokens, decodeTps)
        } else {
            MiniCpmResult(
                false, cleaned,
                "llama.cpp-omni exit ${process.exitValue()}: ${logTail.takeLast(500)}",
                elapsed,
            )
        }
    }

    /** llama.cpp writes logs to the log file; keep stdout clean anyway. */
    internal fun cleanOutput(raw: String, prompt: String): String {
        var text = raw.replace(Regex("\u001B\\[[;\\d]*m"), "")
        if (prompt.isNotBlank() && text.startsWith(prompt)) {
            text = text.removePrefix(prompt)
        }
        return text.trim()
    }
}
