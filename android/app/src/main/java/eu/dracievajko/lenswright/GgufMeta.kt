package eu.dracievajko.lenswright

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

/** One tensor declaration from a GGUF header. */
data class GgufTensor(
    val name: String,
    val dims: LongArray,
    val type: Int,
    val offset: Long,
) {
    /** Byte length in the data section, filled from the next tensor offset. */
    var byteSize: Long = 0

    val elementCount: Long
        get() {
            var total = 1L
            for (d in dims) {
                if (d <= 0) return 0
                if (total > Long.MAX_VALUE / d) return 0
                total *= d
            }
            return total
        }
}

/**
 * GGUF header facts used by the local-LLM loader.
 *
 * The parser reads only the header and tensor table; tensor payloads are never
 * touched. Byte spans are derived from adjacent offsets, so no quantization
 * table is needed and an unknown tensor type still gets an exact size.
 */
data class GgufMeta(
    val version: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val dataOffset: Long,
    val fileSize: Long,
    val metadata: Map<String, Any>,
    val tensors: List<GgufTensor>,
    val stringArrayCounts: Map<String, Long>,
) {
    val architecture: String = metadata["general.architecture"] as? String ?: ""
    val name: String = buildString {
        val base = metadata["general.name"] as? String
        val size = metadata["general.size_label"] as? String
        if (!base.isNullOrBlank()) append(base)
        if (!size.isNullOrBlank()) {
            if (isNotEmpty()) append(' ')
            append(size)
        }
    }

    val nLayers: Long = long("$architecture.block_count")
    val nCtxTrain: Long = long("$architecture.context_length")
    val nEmbd: Long = long("$architecture.embedding_length")
    val nHead: Long = long("$architecture.attention.head_count")
    val nHeadKv: Long = long("$architecture.attention.head_count_kv").let {
        if (it > 0) it else longArrayMax("$architecture.attention.head_count_kv")
    }
    val nVocab: Long = long("$architecture.vocab_size")
        .takeIf { it > 0 }
        ?: (stringArrayCounts["tokenizer.ggml.tokens"] ?: 0L)
    val expertCount: Long = long("$architecture.expert_count")
    val expertUsedCount: Long = long("$architecture.expert_used_count")
    val hasChatTemplate: Boolean =
        (metadata["tokenizer.chat_template"] as? String)?.isNotBlank() == true
    val quant: String = quantLabel()

    val weightsBytes: Long = if (fileSize > dataOffset) fileSize - dataOffset else 0L
    val expertBytes: Long = tensors
        .filter { isExpertTensor(it.name) }
        .sumOf { it.byteSize }
    val sharedExpertBytes: Long = tensors
        .filter { isSharedExpertTensor(it.name) }
        .sumOf { it.byteSize }
    val isMoe: Boolean = expertCount > 1 || tensors.any { isExpertTensor(it.name) }
    val activeBytes: Long = if (isMoe) (weightsBytes - expertBytes).coerceAtLeast(0) else weightsBytes
    val nParams: Long = tensors.sumOf { it.elementCount }

    /** KV cache bytes for one token at f16, K and V, all layers. */
    val kvBytesPerToken: Long
        get() {
            if (nLayers <= 0 || nHead <= 0) return 0
            val keyLen = long("$architecture.attention.key_length").takeIf { it > 0 }
                ?: (nEmbd / nHead).coerceAtLeast(1)
            val valueLen = long("$architecture.attention.value_length").takeIf { it > 0 } ?: keyLen
            val heads = if (nHeadKv > 0) nHeadKv else nHead
            return nLayers * heads * (keyLen + valueLen) * 2L
        }

    fun long(key: String): Long = when (val v = metadata[key]) {
        is Long -> v
        is Double -> v.toLong()
        is Boolean -> if (v) 1 else 0
        else -> 0
    }

    fun longArrayMax(key: String): Long =
        (metadata[key] as? LongArray)?.maxOrNull() ?: 0L

    fun chatTemplate(): String? = metadata["tokenizer.chat_template"] as? String

    /**
     * File spans for each transformer layer, as flat (offset, length) pairs in
     * layer order. Offsets are absolute in the GGUF file, so a native reader
     * can prefetch or release one layer's pages.
     */
    fun layerSpans(): LongArray {
        val byLayer = sortedMapOf<Int, LongArray>()
        val pattern = Regex("^blk\\.(\\d+)\\.")
        for (tensor in tensors) {
            val layer = pattern.find(tensor.name)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val start = dataOffset + tensor.offset
            val end = start + tensor.byteSize
            val span = byLayer[layer]
            if (span == null) {
                byLayer[layer] = longArrayOf(start, end)
            } else {
                span[0] = minOf(span[0], start)
                span[1] = maxOf(span[1], end)
            }
        }
        val out = LongArray(byLayer.size * 2)
        var i = 0
        for (span in byLayer.values) {
            out[i++] = span[0]
            out[i++] = span[1] - span[0]
        }
        return out
    }

    private fun quantLabel(): String {
        val fileType = long("general.file_type")
        FILE_TYPES[fileType.toInt()]?.let { return it }
        val counts = tensors.groupingBy { it.type }.eachCount()
        val dominant = counts.maxByOrNull { it.value }?.key ?: return ""
        return TYPE_NAMES[dominant] ?: "type-$dominant"
    }

    private fun isExpertTensor(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("_exps") || n.contains(".experts.")
    }

    private fun isSharedExpertTensor(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("_shexp") || n.contains("shared_expert")
    }

    companion object {
        private val TYPE_NAMES = mapOf(
            0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1", 6 to "Q5_0", 7 to "Q5_1",
            8 to "Q8_0", 9 to "Q8_1", 10 to "Q2_K", 11 to "Q3_K", 12 to "Q4_K",
            13 to "Q5_K", 14 to "Q6_K", 15 to "Q8_K", 16 to "IQ2_XXS", 17 to "IQ2_XS",
            18 to "IQ3_XXS", 19 to "IQ1_S", 20 to "IQ4_NL", 21 to "IQ3_S", 22 to "IQ2_S",
            23 to "IQ4_XS", 24 to "I8", 25 to "I16", 26 to "I32", 27 to "I64",
            28 to "F64", 29 to "IQ1_M", 30 to "BF16", 34 to "TQ1_0", 35 to "TQ2_0",
        )

        private val FILE_TYPES = mapOf(
            0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1", 4 to "Q4_2", 5 to "Q4_3",
            6 to "Q5_0", 7 to "Q5_1", 8 to "Q8_0", 9 to "Q8_1", 10 to "Q2_K",
            11 to "Q3_K_S", 12 to "Q3_K_M", 13 to "Q3_K_L", 14 to "Q4_K_S",
            15 to "Q4_K_M", 16 to "Q5_K_S", 17 to "Q5_K_M", 18 to "Q6_K",
            19 to "IQ2_XXS", 20 to "IQ2_XS", 21 to "Q2_K_S", 22 to "IQ3_XS",
            23 to "IQ3_XXS", 24 to "IQ1_S", 25 to "IQ4_NL", 26 to "IQ3_S",
            27 to "IQ3_M", 28 to "IQ2_S", 29 to "IQ2_M", 30 to "IQ4_XS",
            31 to "IQ1_M", 32 to "BF16",
        )
    }
}

/** Streaming GGUF header reader. Payload bytes are never read. */
object GgufReader {
    private const val MAX_TENSORS = 200_000L
    private const val MAX_KV = 200_000L
    private const val MAX_STRING = 16L * 1024 * 1024
    private const val MAX_SMALL_ARRAY = 4096L

    fun read(file: File): GgufMeta = FileInputStream(file).use { read(it, file.length()) }

    fun read(input: InputStream, fileSize: Long = -1L): GgufMeta {
        val source = if (input is BufferedInputStream && fileSize > 0) {
            input
        } else {
            BufferedInputStream(input, 1 shl 20)
        }
        val stream = CountingInput(source)
        val magic = stream.u32().toInt()
        if (magic != 0x46554747) throw IllegalArgumentException("not a GGUF file")
        val version = stream.u32().toInt()
        if (version < 2 || version > 3) {
            throw IllegalArgumentException("unsupported GGUF version $version")
        }
        val tensorCount = stream.u64()
        val kvCount = stream.u64()
        if (tensorCount > MAX_TENSORS) throw IllegalArgumentException("too many tensors: $tensorCount")
        if (kvCount > MAX_KV) throw IllegalArgumentException("too many metadata entries: $kvCount")

        val metadata = LinkedHashMap<String, Any>(kvCount.toInt().coerceAtMost(512))
        val stringArrays = LinkedHashMap<String, Long>()
        repeat(kvCount.toInt()) {
            val key = stream.string(MAX_STRING)
            val type = stream.u32().toInt()
            when (type) {
                0 -> metadata[key] = stream.u8().toLong()
                1 -> metadata[key] = stream.u8()
                2 -> metadata[key] = stream.u16()
                3 -> metadata[key] = stream.u16().toShort()
                4 -> metadata[key] = stream.u32()
                5 -> metadata[key] = stream.u32().toInt()
                6 -> metadata[key] = Float.fromBits(stream.u32().toInt()).toDouble()
                7 -> metadata[key] = stream.u8() != 0
                8 -> metadata[key] = stream.string(MAX_STRING)
                9 -> readArray(stream, key, metadata, stringArrays)
                10 -> metadata[key] = stream.u64()
                11 -> metadata[key] = stream.u64()
                12 -> metadata[key] = Double.fromBits(stream.u64())
                else -> throw IllegalArgumentException("unknown GGUF metadata type $type")
            }
        }

        val tensors = ArrayList<GgufTensor>(tensorCount.toInt())
        repeat(tensorCount.toInt()) {
            val name = stream.string(MAX_STRING)
            val nDims = stream.u32().toInt()
            if (nDims <= 0 || nDims > 8) throw IllegalArgumentException("bad tensor rank $nDims")
            val dims = LongArray(nDims) { stream.u64() }
            val type = stream.u32().toInt()
            val offset = stream.u64()
            tensors.add(GgufTensor(name, dims, type, offset))
        }

        val alignment = (metadata["general.alignment"] as? Long)?.takeIf { it >= 1 } ?: 32L
        val dataOffset = align(stream.position, alignment)

        // Derive each tensor's payload span from the next offset. GGUF stores
        // only tensors in the data section, so adjacent offsets are exact.
        val sorted = tensors.sortedBy { it.offset }
        val dataBytes = if (fileSize > dataOffset) fileSize - dataOffset else -1L
        for ((index, tensor) in sorted.withIndex()) {
            val end = when {
                index + 1 < sorted.size -> sorted[index + 1].offset
                dataBytes >= 0 -> dataBytes
                else -> -1L
            }
            if (end > tensor.offset) tensor.byteSize = end - tensor.offset
        }

        return GgufMeta(
            version = version,
            tensorCount = tensorCount,
            kvCount = kvCount,
            dataOffset = dataOffset,
            fileSize = if (fileSize >= 0) fileSize else dataOffset,
            metadata = metadata,
            tensors = tensors,
            stringArrayCounts = stringArrays,
        )
    }

    private fun readArray(
        stream: CountingInput,
        key: String,
        metadata: MutableMap<String, Any>,
        stringArrays: MutableMap<String, Long>,
    ) {
        val elementType = stream.u32().toInt()
        val count = stream.u64()
        if (count < 0 || count > 50_000_000L) {
            throw IllegalArgumentException("unreasonable array length $count for $key")
        }
        if (elementType == 8) {
            stringArrays[key] = count
            repeat(count.toInt()) { stream.skipString() }
            return
        }
        if (count <= MAX_SMALL_ARRAY) {
            val values = LongArray(count.toInt())
            for (i in values.indices) values[i] = readScalar(stream, elementType)
            metadata[key] = values
        } else {
            repeat(count.toInt()) { readScalar(stream, elementType) }
        }
    }

    private fun readScalar(stream: CountingInput, type: Int): Long = when (type) {
        0, 1, 7 -> stream.u8().toLong()
        2, 3 -> stream.u16()
        4, 5 -> stream.u32()
        6 -> stream.u32()
        10, 11, 12 -> stream.u64()
        else -> throw IllegalArgumentException("unknown GGUF array element type $type")
    }

    private fun align(value: Long, alignment: Long): Long {
        val rem = value % alignment
        return if (rem == 0L) value else value + (alignment - rem)
    }

    /** Little-endian reads with a running file position. */
    private class CountingInput(private val input: InputStream) {
        var position: Long = 0
            private set

        fun u8(): Int {
            val b = input.read()
            if (b < 0) throw EOFException("truncated GGUF header")
            position++
            return b
        }

        fun u16(): Long {
            var v = 0L
            repeat(2) { v = v or (u8().toLong() shl (8 * it)) }
            return v
        }

        fun u32(): Long {
            var v = 0L
            repeat(4) { v = v or (u8().toLong() shl (8 * it)) }
            return v
        }

        fun u64(): Long {
            var v = 0L
            repeat(8) { v = v or (u8().toLong() shl (8 * it)) }
            return v
        }

        fun skipString() {
            val len = u64()
            if (len < 0 || len > MAX_STRING) throw IllegalArgumentException("bad string length $len")
            var left = len
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped <= 0) {
                    if (input.read() < 0) throw EOFException("truncated string")
                    position++
                    left--
                } else {
                    position += skipped
                    left -= skipped
                }
            }
        }

        fun string(max: Long): String {
            val len = u64()
            if (len < 0 || len > max) throw IllegalArgumentException("bad string length $len")
            val bytes = ByteArray(len.toInt())
            var read = 0
            while (read < bytes.size) {
                val n = input.read(bytes, read, bytes.size - read)
                if (n < 0) throw EOFException("truncated string")
                read += n
            }
            position += len
            return String(bytes, StandardCharsets.UTF_8)
        }
    }
}
