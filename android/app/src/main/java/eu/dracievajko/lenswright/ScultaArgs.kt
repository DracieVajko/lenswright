package eu.dracievajko.lenswright

import java.io.File

/** Argument construction for the optional Sculta 3D engine. Pure and testable. */
object ScultaArgs {
    const val MAX_SCRIPT_CHARS = 64 * 1024

    fun validScript(script: String): Boolean =
        script.isNotBlank() && script.length <= MAX_SCRIPT_CHARS

    fun eval(
        script: File,
        outGlb: File,
        outPng: File?,
        outSvg: File?,
    ): List<String> = buildList {
        add("eval")
        add("--strict")
        add("--out")
        add(outGlb.absolutePath)
        if (outPng != null) {
            add("--render")
            add(outPng.absolutePath)
        }
        if (outSvg != null) {
            add("--draw")
            add(outSvg.absolutePath)
        }
        add(script.absolutePath)
    }
}
