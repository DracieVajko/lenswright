package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmPlannerTest {

    private val mib = 1024L * 1024L
    private val gib = 1024L * mib

    private fun budget(
        total: Long = 12 * gib,
        avail: Long = 8 * gib,
        safe: Long = 6 * gib,
        availBudget: Long = 5 * gib,
        cores: Int = 8,
        lowRam: Boolean = false,
        thermal: Int = 0,
    ) = LlmBudget(total, avail, safe, availBudget, cores, lowRam, 37, "arm64-v8a", 100 * gib, thermal)

    private fun meta(
        weights: Long = 4 * gib,
        expert: Long = 0,
        moe: Boolean = false,
        kvPerToken: Long = 256,
    ): GgufMeta {
        val tensors = mutableListOf<GgufTensor>()
        if (expert > 0) {
            tensors += GgufTensor("blk.0.ffn_gate_exps.weight", longArrayOf(1), 0, 0)
                .apply { byteSize = expert }
        }
        tensors += GgufTensor("blk.0.attn_q.weight", longArrayOf(1), 0, expert)
            .apply { byteSize = weights - expert }
        return GgufMeta(
            version = 3,
            tensorCount = tensors.size.toLong(),
            kvCount = 8,
            dataOffset = 0,
            fileSize = weights,
            metadata = linkedMapOf(
                "general.architecture" to "llama",
                "llama.block_count" to 2L,
                "llama.context_length" to 4096L,
                "llama.embedding_length" to 64L,
                "llama.attention.head_count" to 4L,
                "llama.attention.head_count_kv" to 2L,
                "llama.expert_count" to (if (moe) 8L else 0L),
                "tokenizer.chat_template" to "template",
            ),
            tensors = tensors,
            stringArrayCounts = mapOf("tokenizer.ggml.tokens" to 1000L),
        ).also { assertEquals(kvPerToken, it.kvBytesPerToken) }
    }

    @Test
    fun safeBudgetReservesSystemMemoryAndIsCapped() {
        val b = LlmBudget.safeBudget(12 * gib, false)
        assertTrue(b in 5 * gib..8 * gib)
        assertTrue(b <= (12 * gib * 0.6).toLong())
        assertTrue(LlmBudget.safeBudget(0, false) >= 384 * mib)
        assertTrue(LlmBudget.safeBudget(8 * gib, true) < LlmBudget.safeBudget(8 * gib, false))
    }

    @Test
    fun autoThreadsLeaveHeadroomOnBigCpus() {
        val r8 = LlmPlanner.resolve(budget(), meta(), LlmPrefs())
        assertEquals(6, r8.threads)
        assertEquals(2048, r8.context)
        val r4 = LlmPlanner.resolve(budget(cores = 4), meta(), LlmPrefs())
        assertEquals(3, r4.threads)
    }

    @Test
    fun thermalPressureCapsAutoThreads() {
        assertEquals(4, LlmPlanner.resolve(budget(thermal = 2), meta(), LlmPrefs()).threads)
        assertEquals(2, LlmPlanner.resolve(budget(thermal = 3), meta(), LlmPrefs()).threads)
        // Explicit manual settings are left alone; the user asked for them.
        assertEquals(
            6,
            LlmPlanner.resolve(
                budget(thermal = 3),
                meta(),
                LlmPrefs(auto = false, threads = 6),
            ).threads,
        )
    }

    @Test
    fun lowMemoryClampsContextAndBatch() {
        val resolved = LlmPlanner.resolve(
            budget(),
            meta(),
            LlmPrefs(auto = false, threads = 32, context = 8192, batch = 2048, lowMemory = true),
        )
        assertEquals(8, resolved.threads)
        assertEquals(1024, resolved.context)
        assertEquals(128, resolved.batch)
        assertTrue(resolved.ubatch >= 32)
        assertTrue(resolved.lowMemory)
    }

    @Test
    fun moeModelBiggerThanRamStreamsExperts() {
        val m = meta(weights = 8 * gib, expert = 7 * gib, moe = true)
        assertEquals(LlmLoadMode.MOE_STREAM, LlmPlanner.autoMode(budget(), m, 2048, 512))
        val resolved = LlmPlanner.resolve(budget(), m, LlmPrefs())
        assertEquals(LlmLoadMode.MOE_STREAM, resolved.mode)
        assertTrue(resolved.batch <= 128)
        assertTrue(resolved.context <= 2048)
        assertTrue(resolved.lowMemory)
    }

    @Test
    fun denseModelBiggerThanAvailableRamOffloads() {
        val m = meta(weights = 9 * gib)
        val resolved = LlmPlanner.resolve(budget(), m, LlmPrefs())
        assertEquals(LlmLoadMode.LAYER_OFFLOAD, resolved.mode)
        assertEquals(LlmLoadMode.LAYER_OFFLOAD, LlmPlanner.autoMode(budget(), m, 2048, 512))
    }

    @Test
    fun classifySeparatesFittingFromUnsafe() {
        val b = budget(total = 8 * gib, avail = 4 * gib, safe = 3 * gib, availBudget = 3 * gib)
        val small = meta(weights = 1 * gib)
        assertEquals(
            LlmVerdictStatus.RUNNABLE,
            LlmPlanner.classify(b, small, LlmPlanner.estimate(small, 2048, 512), LlmLoadMode.STANDARD).status,
        )
        val huge = meta(weights = 9 * gib)
        val verdict = LlmPlanner.classify(b, huge, LlmPlanner.estimate(huge, 2048, 512), LlmLoadMode.STANDARD)
        assertEquals(LlmVerdictStatus.UNSAFE, verdict.status)
        assertTrue(verdict.status.loadBlocked)
        assertTrue(verdict.reasons.isNotEmpty())
        assertFalse(
            LlmPlanner.classify(
                b,
                meta(weights = 9 * gib, expert = 8 * gib, moe = true),
                LlmPlanner.estimateMoeStream(b, meta(weights = 9 * gib, expert = 8 * gib, moe = true), 2048, 128),
                LlmLoadMode.MOE_STREAM,
            ).status.loadBlocked,
        )
    }
}
