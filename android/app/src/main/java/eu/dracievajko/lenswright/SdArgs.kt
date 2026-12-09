package eu.dracievajko.lenswright

import java.io.File

/** Argument construction for stable-diffusion.cpp. Pure and testable. */
object SdArgs {
    fun txt2img(
        model: File,
        prompt: String,
        negative: String,
        out: File,
        width: Int,
        height: Int,
        steps: Int,
        cfgScale: Float,
        seed: Long,
    ): List<String> = buildList {
        add("-m"); add(model.absolutePath)
        add("-p"); add(prompt)
        if (negative.isNotBlank()) {
            add("-n"); add(negative)
        }
        add("-o"); add(out.absolutePath)
        add("-W"); add(width.toString())
        add("-H"); add(height.toString())
        add("--steps"); add(steps.toString())
        add("--cfg-scale"); add(cfgScale.toString())
        add("--seed"); add(seed.toString())
    }
}
