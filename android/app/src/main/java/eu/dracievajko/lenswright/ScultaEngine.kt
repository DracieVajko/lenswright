package eu.dracievajko.lenswright

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

data class ScultaResult(
    val ok: Boolean,
    val stdout: String,
    val glb: ByteArray?,
    val png: ByteArray?,
    val svg: ByteArray?,
)

/**
 * Optional pure-Rust 3D polyhedral engine (Sculta). The aarch64 binary is
 * packaged as `libsculta.so` so Android extracts it to nativeLibraryDir and
 * allows execution. It runs as a child process: a crash cannot kill the server.
 *
 * Licence: GPL-3.0-or-later. See android/THIRD-PARTY-NOTICES.md.
 */
object ScultaEngine {
    const val BINARY = "libsculta.so"
    const val TIMEOUT_SECONDS = 120L

    fun binary(ctx: Context): File? =
        File(ctx.applicationInfo.nativeLibraryDir, BINARY).takeIf { it.isFile }

    fun status(ctx: Context): Map<String, Any?> {
        val bin = binary(ctx)
        return linkedMapOf(
            "available" to (bin != null),
            "path" to (bin?.absolutePath ?: ""),
            "license" to "GPL-3.0-or-later",
            "note" to if (bin == null) {
                "Sculta is not bundled in this build (android/tools/fetch_sculta.ps1)."
            } else "Runs as a child process; 3D output stays in the app's Outputs.",
        )
    }

    fun eval(ctx: Context, script: String): ScultaResult? {
        val bin = binary(ctx) ?: return null
        val work = File(ctx.cacheDir, "sculta_${System.nanoTime()}").apply { mkdirs() }
        try {
            val scriptFile = File(work, "model.sculta").apply { writeText(script) }
            val glb = File(work, "model.glb")
            val png = File(work, "model.png")
            val svg = File(work, "model.svg")
            val process = ProcessBuilder(
                listOf(bin.absolutePath) + ScultaArgs.eval(scriptFile, glb, png, svg))
                .directory(work)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return ScultaResult(false, "timed out after ${TIMEOUT_SECONDS}s", null, null, null)
            }
            return ScultaResult(
                ok = process.exitValue() == 0,
                stdout = output.takeLast(4000),
                glb = glb.takeIf { it.isFile }?.readBytes(),
                png = png.takeIf { it.isFile }?.readBytes(),
                svg = svg.takeIf { it.isFile }?.readBytes(),
            )
        } catch (e: Exception) {
            return ScultaResult(false, "sculta failed: ${e.message}", null, null, null)
        } finally {
            work.deleteRecursively()
        }
    }
}
