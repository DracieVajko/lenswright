package eu.dracievajko.lenswright

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Baidu PaddleOCR PP-OCRv5 (ONNX) on-device OCR through the bundled onnxruntime.
 *
 * Two-stage pipeline (same as PaddleOCR):
 *  1. DBNet detection: resize the image so the long side <= 960 and both sides
 *     are multiples of 32, normalise BGR with ImageNet mean/std, run det.onnx
 *     → probability map [1,1,H,W]; threshold at 0.3, connected components give
 *     text-line boxes, expanded by the unclip ratio (1.5).
 *  2. CRNN/CTC recognition: crop each box, resize to height 48 keeping aspect,
 *     normalise BGR to [-1,1], run rec.onnx → [1,T,C]; greedy CTC decode using
 *     dict.txt (label 0 = blank).
 *
 * Weights come from real public sources (see ModelCatalog.kt):
 *  - det.onnx  : webnn/PP-OCRv5-ONNX (ch_PP-OCRv5_det.onnx)
 *  - rec.onnx  : PaddlePaddle/{latin,cyrillic}_PP-OCRv5_mobile_rec_onnx
 *  - dict.txt  : qefro/pp-OCRv5-6-ncnn (ppocr_keys_*.txt)
 *
 * Small and fast: ~14 MB of weights, all CPU, low peak RAM (no heavy engine
 * release required; runs comfortably alongside the rest of the app).
 */
object PpOcrOnnxEngine {
    private const val TAG = "PpOcrOnnx"
    private const val DET_LIMIT = 960
    private const val DET_THRESHOLD = 0.3f
    private const val UNCLIP_RATIO = 1.5f
    private const val REC_HEIGHT = 48
    private const val MAX_REC_WIDTH = 2000
    private const val MIN_BOX_SIDE = 4

    private var env: OrtEnvironment? = null
    private var det: OrtSession? = null
    private var rec: OrtSession? = null
    private var labels: List<String> = emptyList()
    @Volatile private var ready = false
    @Volatile var lastError: String = ""
    private val busy = AtomicBoolean(false)

    fun isReady(): Boolean = ready && det != null && rec != null

    @Synchronized
    fun init(ctx: Context, dir: File): Boolean {
        lastError = ""
        try {
            val detFile = File(dir, "det.onnx")
            val recFile = File(dir, "rec.onnx")
            val dictFile = File(dir, "dict.txt")
            if (!detFile.isFile || !recFile.isFile) {
                lastError = "missing det.onnx / rec.onnx in ${dir.absolutePath}"
                return false
            }
            release()
            val e = OrtEnvironment.getEnvironment()
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val opts = OrtSession.SessionOptions().apply {
                try { setIntraOpNumThreads(threads) } catch (_: Exception) { /* cleanup */ }
                try { setInterOpNumThreads(1) } catch (_: Exception) { /* cleanup */ }
                try { setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT) } catch (_: Exception) { /* cleanup */ }
            }
            env = e
            det = e.createSession(detFile.absolutePath, opts)
            rec = e.createSession(recFile.absolutePath, opts)
            val lines = if (dictFile.isFile) {
                dictFile.readLines(Charsets.UTF_8).map { it.trimEnd('\r') }
            } else emptyList()
            // PaddleOCR dictionaries:
            //  - qefro keys start with an empty blank line (index 0 = blank)
            //  - the Chinese dict has no leading blank: labels = blank + chars + space
            labels = when {
                lines.isEmpty() -> emptyList()
                lines.first().isEmpty() -> lines
                else -> listOf("") + lines + listOf(" ")
            }
            ready = true
            Log.i(TAG, "PP-OCR ONNX ready: labels=${labels.size}, threads=$threads")
            return true
        } catch (t: Throwable) {
            lastError = "init: ${t.message}"
            Log.e(TAG, lastError, t)
            ready = false
            return false
        }
    }

    @Synchronized
    fun release() {
        try { det?.close() } catch (_: Exception) { /* cleanup */ }
        try { rec?.close() } catch (_: Exception) { /* cleanup */ }
        det = null
        rec = null
        env = null
        ready = false
    }

    /** OCR a bitmap. Returns newline-joined text lines, or null on failure. */
    fun ocr(src: Bitmap): String? {
        if (!busy.compareAndSet(false, true)) {
            lastError = "another OCR read is running"
            return null
        }
        try {
            val e = env
            val d = det
            val r = rec
            if (e == null || d == null || r == null) {
                lastError = "engine not ready"
                return null
            }
            if (labels.isEmpty()) {
                lastError = "dictionary (dict.txt) missing or empty"
                return null
            }
            val t0 = System.currentTimeMillis()
            val boxes = detect(e, d, src)
            if (boxes.isEmpty()) {
                Log.i(TAG, "OCR ok: 0 text regions (${System.currentTimeMillis() - t0} ms)")
                return ""
            }
            val lines = ArrayList<String>()
            for (b in boxes) {
                val text = recognize(e, r, src, b[0], b[1], b[2], b[3])
                if (text.isNotBlank()) lines.add(text)
            }
            Log.i(TAG, "OCR ok: ${lines.size} lines, ${lines.sumOf { it.length }} chars, ${System.currentTimeMillis() - t0} ms")
            return lines.joinToString("\n")
        } catch (t: Throwable) {
            lastError = "ocr: ${t.message ?: t.javaClass.simpleName}"
            Log.e(TAG, lastError, t)
            return null
        } finally {
            busy.set(false)
        }
    }

    // ---------- detection ----------

    private fun detect(env: OrtEnvironment, session: OrtSession, src: Bitmap): List<IntArray> {
        val scale = min(1.0, DET_LIMIT.toDouble() / max(src.width, src.height))
        var nw = ((src.width * scale) / 32.0).roundToInt() * 32
        var nh = ((src.height * scale) / 32.0).roundToInt() * 32
        nw = max(32, nw)
        nh = max(32, nh)
        val resized = Bitmap.createScaledBitmap(src, nw, nh, true)
        val input = rgbToNchwBgr(
            resized,
            mean = floatArrayOf(0.485f, 0.456f, 0.406f),
            std = floatArrayOf(0.229f, 0.224f, 0.225f),
        )
        if (resized !== src) resized.recycle()

        val tensor = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(input), longArrayOf(1, 3, nh.toLong(), nw.toLong()),
        )
        val prob = try {
            val out = session.run(mapOf(session.inputNames.first() to tensor))
            try {
                val t = out[0] as OnnxTensor
                val buf = t.floatBuffer
                val arr = FloatArray(buf.remaining())
                buf.get(arr)
                arr
            } finally {
                out.close()
            }
        } finally {
            tensor.close()
        }

        val n = nw * nh
        if (prob.size < n) return emptyList()
        val bin = BooleanArray(n) { prob[it] > DET_THRESHOLD }
        val visited = BooleanArray(n)
        val boxes = ArrayList<IntArray>()
        val queue = IntArray(n)
        val sx = src.width.toFloat() / nw
        val sy = src.height.toFloat() / nh
        for (start in 0 until n) {
            if (!bin[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var minX = nw; var maxX = 0; var minY = nh; var maxY = 0; var area = 0
            while (head < tail) {
                val idx = queue[head++]
                val y = idx / nw
                val x = idx % nw
                area++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (x > 0) { val ni = idx - 1; if (bin[ni] && !visited[ni]) { visited[ni] = true; queue[tail++] = ni } }
                if (x < nw - 1) { val ni = idx + 1; if (bin[ni] && !visited[ni]) { visited[ni] = true; queue[tail++] = ni } }
                if (y > 0) { val ni = idx - nw; if (bin[ni] && !visited[ni]) { visited[ni] = true; queue[tail++] = ni } }
                if (y < nh - 1) { val ni = idx + nw; if (bin[ni] && !visited[ni]) { visited[ni] = true; queue[tail++] = ni } }
            }
            if (area < 3) continue
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            // unclip: expand by area * ratio / perimeter (PaddleOCR DB postprocess)
            val dist = (bw * bh) * UNCLIP_RATIO / (2f * (bw + bh))
            val x0 = ((minX - dist) * sx).toInt().coerceIn(0, src.width - 1)
            val y0 = ((minY - dist) * sy).toInt().coerceIn(0, src.height - 1)
            val x1 = ((maxX + 1 + dist) * sx).toInt().coerceIn(1, src.width)
            val y1 = ((maxY + 1 + dist) * sy).toInt().coerceIn(1, src.height)
            if (x1 - x0 < MIN_BOX_SIDE || y1 - y0 < MIN_BOX_SIDE) continue
            boxes.add(intArrayOf(x0, y0, x1, y1))
        }
        // reading order: top-to-bottom (line buckets), then left-to-right
        return boxes.sortedWith(compareBy<IntArray> { it[1] / 20 }.thenBy { it[0] })
    }

    // ---------- recognition ----------

    private fun recognize(
        env: OrtEnvironment, session: OrtSession, src: Bitmap,
        x0: Int, y0: Int, x1: Int, y1: Int,
    ): String {
        val cw = x1 - x0
        val ch = y1 - y0
        if (cw <= 0 || ch <= 0) return ""
        val crop = Bitmap.createBitmap(src, x0, y0, cw, ch)
        try {
            val rw = (REC_HEIGHT.toDouble() * cw / ch).roundToInt().coerceIn(8, MAX_REC_WIDTH)
            val resized = Bitmap.createScaledBitmap(crop, rw, REC_HEIGHT, true)
            val input = try {
                rgbToNchwBgr(resized, mean = floatArrayOf(0.5f, 0.5f, 0.5f), std = floatArrayOf(0.5f, 0.5f, 0.5f), scaleTo01 = true)
            } finally {
                if (resized !== crop) resized.recycle()
            }
            val tensor = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(input),
                longArrayOf(1, 3, REC_HEIGHT.toLong(), rw.toLong()),
            )
            val flat: FloatArray
            val steps: Int
            val classes: Int
            try {
                val out = session.run(mapOf(session.inputNames.first() to tensor))
                try {
                    val t = out[0] as OnnxTensor
                    val shape = t.info.shape
                    steps = shape[1].toInt()
                    classes = shape[2].toInt()
                    val buf = t.floatBuffer
                    flat = FloatArray(buf.remaining())
                    buf.get(flat)
                } finally {
                    out.close()
                }
            } finally {
                tensor.close()
            }
            if (steps <= 0 || classes <= 0 || flat.size < steps * classes) return ""
            val sb = StringBuilder()
            var prev = -1
            for (t in 0 until steps) {
                val base = t * classes
                var best = 0
                var bestVal = flat[base]
                for (c in 1 until classes) {
                    val v = flat[base + c]
                    if (v > bestVal) { bestVal = v; best = c }
                }
                if (best != 0 && best != prev && best < labels.size) sb.append(labels[best])
                prev = best
            }
            return sb.toString().trim()
        } finally {
            // createBitmap returns the source itself when the box covers it all.
            if (crop !== src) crop.recycle()
        }
    }

    // ---------- helpers ----------

    /**
     * Bitmap → NCHW float32 in BGR channel order (PaddleOCR convention).
     * [scaleTo01] false: v = pixel/255; true: (pixel/255 - 0.5)/0.5.
     * Then (v - mean) / std per channel.
     */
    private fun rgbToNchwBgr(bmp: Bitmap, mean: FloatArray, std: FloatArray, scaleTo01: Boolean = false): FloatArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = FloatArray(3 * w * h)
        val plane = w * h
        for (i in px.indices) {
            val c = px[i]
            val r = Color.red(c) / 255f
            val g = Color.green(c) / 255f
            val b = Color.blue(c) / 255f
            if (scaleTo01) {
                // PaddleOCR rec: (pixel/255 - 0.5) / 0.5 per channel → [-1, 1]
                out[i] = (b - 0.5f) / 0.5f
                out[plane + i] = (g - 0.5f) / 0.5f
                out[2 * plane + i] = (r - 0.5f) / 0.5f
            } else {
                // PaddleOCR det: RGB → BGR, pixel/255 then (x - mean) / std per BGR channel
                out[i] = (b - mean[0]) / std[0]
                out[plane + i] = (g - mean[1]) / std[1]
                out[2 * plane + i] = (r - mean[2]) / std[2]
            }
        }
        return out
    }
}
