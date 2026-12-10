package eu.dracievajko.lenswright

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GgufMetaTest {

    private class Le {
        val out = ByteArrayOutputStream()
        fun u8(v: Int) { out.write(v and 0xff) }
        fun u16(v: Int) { repeat(2) { u8(v ushr (8 * it)) } }
        fun u32(v: Long) { repeat(4) { u8((v ushr (8 * it)).toInt()) } }
        fun u64(v: Long) { repeat(8) { u8((v ushr (8 * it)).toInt()) } }
        fun str(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            u64(b.size.toLong())
            out.write(b)
        }
    }

    private fun kvString(w: Le, key: String, value: String) {
        w.str(key); w.u32(8); w.str(value)
    }

    private fun kvU32(w: Le, key: String, value: Long) {
        w.str(key); w.u32(4); w.u32(value)
    }

    private fun buildGguf(): ByteArray {
        val w = Le()
        w.u32(0x46554747) // GGUF
        w.u32(3)
        w.u64(3) // tensors
        w.u64(11) // metadata entries
        kvString(w, "general.architecture", "llama")
        kvU32(w, "llama.block_count", 2)
        kvU32(w, "llama.context_length", 4096)
        kvU32(w, "llama.embedding_length", 64)
        kvU32(w, "llama.attention.head_count", 4)
        kvU32(w, "llama.attention.head_count_kv", 2)
        kvU32(w, "llama.expert_count", 4)
        kvU32(w, "llama.expert_used_count", 2)
        kvString(w, "tokenizer.chat_template", "{% for m in messages %}{{ m.content }}{% endfor %}")
        // token array: count only, content still has to be skipped correctly
        w.str("tokenizer.ggml.tokens"); w.u32(9); w.u32(8); w.u64(100)
        repeat(100) { w.str("t$it") }
        kvU32(w, "general.alignment", 32)

        w.str("token_embd.weight"); w.u32(2); w.u64(64); w.u64(100); w.u32(0); w.u64(0)
        w.str("blk.0.ffn_gate_exps.weight"); w.u32(3); w.u64(64); w.u64(64); w.u64(4); w.u32(0); w.u64(25600)
        w.str("blk.0.attn_q.weight"); w.u32(2); w.u64(64); w.u64(64); w.u32(0); w.u64(91136)

        var bytes = w.out.toByteArray()
        val dataOffset = ((bytes.size + 31) / 32) * 32
        val dataLength = 91136 + 16384
        bytes = bytes.copyOf(dataOffset + dataLength)
        return bytes
    }

    @Test
    fun parsesHeaderTensorsAndByteSpans() {
        val bytes = buildGguf()
        val meta = GgufReader.read(ByteArrayInputStream(bytes), bytes.size.toLong())
        assertEquals(3, meta.version)
        assertEquals(3L, meta.tensorCount)
        assertEquals("llama", meta.architecture)
        assertEquals(2L, meta.nLayers)
        assertEquals(4096L, meta.nCtxTrain)
        assertEquals(4L, meta.nHead)
        assertEquals(2L, meta.nHeadKv)
        assertEquals(100L, meta.nVocab)
        assertTrue(meta.hasChatTemplate)
        assertEquals(107520L, meta.weightsBytes)
        assertEquals(65536L, meta.expertBytes)
        assertEquals(41984L, meta.activeBytes)
        assertTrue(meta.isMoe)
        assertEquals(256L, meta.kvBytesPerToken)
        assertEquals(26880L, meta.nParams)
        assertEquals("F32", meta.quant)
        // blk.0 tensors: expert [25600..91136] and attn q [91136..107520],
        // both shifted by the data offset.
        val spans = meta.layerSpans()
        assertEquals(2, spans.size)
        assertEquals(meta.dataOffset + 25600, spans[0])
        assertEquals(91136L - 25600 + 16384, spans[1])
    }

    @Test
    fun readsFromAFileAndRejectsNonGguf() {
        val bytes = buildGguf()
        val file = File.createTempFile("gguf-meta", ".gguf")
        try {
            file.writeBytes(bytes)
            val meta = GgufReader.read(file)
            assertEquals(meta.weightsBytes, 107520L)
        } finally {
            file.delete()
        }
        val bad = ByteArray(16) { 0x41 }
        try {
            GgufReader.read(ByteArrayInputStream(bad), bad.size.toLong())
            throw AssertionError("non-GGUF input must fail")
        } catch (expected: IllegalArgumentException) {
            assertFalse(expected.message.isNullOrBlank())
        }
    }
}
