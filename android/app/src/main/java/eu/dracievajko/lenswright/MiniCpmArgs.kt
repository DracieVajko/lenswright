package eu.dracievajko.lenswright

import java.io.File

/**
 * Arguments for OpenBMB's `llama-mtmd-cli` (llama.cpp-omni), the only runtime
 * that understands the `LCO-` GGUF layout used by MiniCPM-V 4.7 35B-A3B.
 *
 * The CLI is packaged as `libllamomni.so`; see `tools/build_llama_omni.ps1`.
 * Pure and unit-testable, like [SdArgs].
 */
object MiniCpmArgs {
    const val DEFAULT_SLOTS = 16
    const val DEFAULT_CONTEXT = 4096
    const val DEFAULT_THREADS = 4

    fun chat(
        model: File,
        mmproj: File,
        prompt: String,
        maxTokens: Int = 256,
        slots: Int = DEFAULT_SLOTS,
        context: Int = DEFAULT_CONTEXT,
        threads: Int = DEFAULT_THREADS,
        temperature: Float = 0.2f,
        logFile: File? = null,
        useMmap: Boolean = false,
        image: File? = null,
        audio: File? = null,
    ): List<String> = buildList {
        add("-m"); add(model.absolutePath)
        add("--mmproj"); add(mmproj.absolutePath)
        if (image != null) {
            add("--image"); add(image.absolutePath)
        }
        if (audio != null) {
            add("--audio"); add(audio.absolutePath)
        }
        add("-p"); add(prompt)
        add("-n"); add(maxTokens.coerceIn(1, 4096).toString())
        add("-c"); add(context.coerceIn(512, 32768).toString())
        add("-t"); add(threads.coerceIn(1, 8).toString())
        add("--temp"); add(temperature.coerceIn(0.0f, 2.0f).toString())
        // Dense models reject this flag ("MoE experts path and slot bank size
        // must be set together"); 0 means "not a MoE model, omit it".
        if (slots > 0) {
            add("--moe-slot-bank"); add(slots.coerceIn(8, 128).toString())
        }
        // MoE expert streaming reads into host-visible slots, so mmap of a
        // 14 GB expert file would defeat the memory budget. Dense models are
        // small and safer with the default mmap; repacking also helps them.
        if (slots > 0) {
            if (!useMmap) add("--no-mmap")
            add("--no-repack")
        }
        add("--no-warmup")
        if (logFile != null) {
            add("--log-file"); add(logFile.absolutePath)
        }
    }

    /** Environment that arms Lookahead Expert Scheduling. */
    fun environment(depth: Int = 1): Map<String, String> = mapOf(
        "LLAMA_MOE_LOOKAHEAD_PREFETCH" to "1",
        "LLAMA_MOE_LOOKAHEAD_PREFETCH_DEPTH" to depth.coerceIn(1, 8).toString(),
    )
}
