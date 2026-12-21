package eu.dracievajko.lenswright

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

data class SdResult(val exitCode: Int, val output: String)

/**
 * Optional stable-diffusion.cpp engine (`sd-cli` built for arm64 and packaged
 * as `libsd.so`). One binary covers SD1.5/SDXL/Flux with GGUF or safetensors
 * weights. Runs as a child process, so a native crash cannot kill the server.
 */
object SdEngine {
    const val BINARY = "libsd.so"
    const val TIMEOUT_SECONDS = 900L

    fun binary(ctx: Context): File? =
        RuntimePackManager.file(ctx, "sd-cpp", BINARY)
            ?: File(ctx.applicationInfo.nativeLibraryDir, BINARY).takeIf { it.isFile }

    fun status(ctx: Context): Map<String, Any?> {
        val bin = binary(ctx)
        return linkedMapOf(
            "available" to (bin != null),
            "path" to (bin?.absolutePath ?: ""),
            "engine" to "stable-diffusion.cpp",
            "license" to "MIT",
            "model_format" to "gguf/safetensors",
            "note" to if (bin == null) {
                "Not bundled. Build it with android/tools/build_sd_cpp.ps1."
            } else "SD1.5/SDXL/Flux CLI; models are downloaded separately.",
        )
    }

    /** Run the CLI; null when the binary is not bundled. */
    fun run(ctx: Context, args: List<String>,
            timeoutSeconds: Long = TIMEOUT_SECONDS): SdResult? {
        val bin = binary(ctx) ?: return null
        val process = try {
            ProcessBuilder(listOf(bin.absolutePath) + args)
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            return SdResult(-1, "could not start sd-cli: ${e.message}")
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            return SdResult(-1, output.takeLast(4000) + "\n(timed out after ${timeoutSeconds}s)")
        }
        return SdResult(process.exitValue(), output.takeLast(4000))
    }
}
