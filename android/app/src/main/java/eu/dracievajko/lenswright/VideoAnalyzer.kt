package eu.dracievajko.lenswright

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max

/** Thrown when a running video job is cancelled. */
class VideoCancelledException : RuntimeException("cancelled")

data class VideoInfo(
    val duration: Double,
    val fps: Double,
    val width: Int,
    val height: Int,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val videoCodec: String,
    val audioCodec: String,
    val sizeBytes: Long,
)

data class VideoFrame(val file: File, val time: Double)

data class VideoFramesResult(
    val frames: List<VideoFrame>,
    val warnings: List<String>,
    val extracted: Int,
)

/**
 * Android side of the video -> transcript + OCR pipeline.
 *
 * Frame extraction uses the bundled FFmpeg executable when available (one
 * pass with scene detection + max_fps fallback), and falls back to
 * MediaMetadataRetriever periodic sampling otherwise. Dedupe mirrors PC:
 * global dHash plus block-wise edge-map change so localized text edits survive.
 */
object VideoAnalyzer {
    private const val EDGE_W = 160
    private const val EDGE_H = 90
    private const val EDGE_BLOCK_CHANGE = 0.03
    private const val MAX_FRAME_UPLOAD_BYTES = 4L * 1024L * 1024L * 1024L

    val allowedExtensions = setOf(
        "mp4", "mkv", "mov", "avi", "webm", "flv", "wmv", "mpeg", "mpg",
        "m4v", "ts", "3gp", "wav", "mp3", "m4a", "flac", "ogg", "opus", "aac",
    )

    fun maxUploadBytes(): Long = MAX_FRAME_UPLOAD_BYTES

    fun probe(file: File): VideoInfo {
        val retriever = MediaMetadataRetriever()
        var duration = 0.0
        var width = 0
        var height = 0
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toDoubleOrNull()?.let { duration = it / 1000.0 }
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
        } catch (_: Exception) {
            // MediaExtractor below still reports tracks; a failed retriever is not fatal.
        } finally {
            runCatching { retriever.release() }
        }
        var hasVideo = width > 0 && height > 0
        var hasAudio = false
        var fps = 0.0
        var videoCodec = ""
        var audioCodec = ""
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/")) {
                    hasVideo = true
                    videoCodec = mime
                    if (width <= 0) width = format.getInteger(MediaFormat.KEY_WIDTH)
                    if (height <= 0) height = format.getInteger(MediaFormat.KEY_HEIGHT)
                    if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        fps = format.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble()
                    }
                    if (duration <= 0.0 && format.containsKey(MediaFormat.KEY_DURATION)) {
                        duration = format.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                    audioCodec = mime
                }
            }
        } catch (e: Exception) {
            throw RuntimeException("cannot probe media: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { extractor.release() }
        }
        return VideoInfo(round3(duration), round3(fps), width, height,
            hasVideo, hasAudio, videoCodec, audioCodec, file.length())
    }

    fun extractFrames(
        ctx: Context,
        file: File,
        options: VideoOptions,
        workDir: File,
        cancelled: () -> Boolean = { false },
    ): VideoFramesResult {
        val dir = File(workDir, "frames").apply { mkdirs() }
        val warnings = ArrayList<String>()
        if (cancelled()) throw VideoCancelledException()
        val ffmpeg = FfmpegEngine.binary(ctx)
        if (ffmpeg != null) {
            val period = 1.0 / max(0.001, options.maxFps)
            val expr = String.format(Locale.US,
                "select='eq(n,0)+gt(scene,%.4f)+gte(t-prev_selected_t,%.4f)',scale=-2:720,showinfo",
                options.sceneThreshold, period)
            val args = listOf(
                "-hide_banner", "-nostdin", "-y", "-i", file.absolutePath,
                "-vf", expr, "-fps_mode", "vfr",
                "-frames:v", max(1, options.maxFrames).toString(),
                "-an", File(dir, "%06d.png").absolutePath,
            )
            val res = FfmpegEngine.run(ctx, args, timeoutMs = 30L * 60 * 1000, cancelled = cancelled)
            if (cancelled()) throw VideoCancelledException()
            if (res != null && res.exitCode == 0) {
                val times = parsePtsTimes(res.output)
                val files = dir.listFiles { f -> f.isFile && f.extension.lowercase() == "png" }
                    ?.sortedBy { it.name } ?: emptyList()
                val frames = files.mapIndexed { idx, f ->
                    val t = if (idx < times.size) times[idx] else idx * period
                    VideoFrame(f, round3(max(0.0, t)))
                }
                if (frames.isNotEmpty()) return VideoFramesResult(frames, warnings, frames.size)
                warnings.add("ffmpeg returned no frames; using MediaMetadataRetriever")
            } else {
                warnings.add("ffmpeg extraction failed; using MediaMetadataRetriever")
            }
        } else {
            warnings.add("ffmpeg binary unavailable; using periodic MediaMetadataRetriever sampling")
        }
        // Fallback: periodic frames through MediaMetadataRetriever (no scene cuts).
        val info = probe(file)
        val retriever = MediaMetadataRetriever()
        val frames = ArrayList<VideoFrame>()
        try {
            retriever.setDataSource(file.absolutePath)
            val period = 1.0 / max(0.001, options.maxFps)
            var t = 0.0
            var idx = 0
            while (t <= max(0.0, info.duration) + 0.001 && frames.size < options.maxFrames) {
                if (cancelled()) throw VideoCancelledException()
                val bmp = retriever.getFrameAtTime(
                    (t * 1_000_000).toLong(),
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                )
                if (bmp != null) {
                    val scaled = scaleBitmapToHeight(bmp, 720)
                    val out = File(dir, String.format(Locale.US, "%06d.png", frames.size + 1))
                    FileOutputStream(out).use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                    frames.add(VideoFrame(out, round3(t)))
                }
                idx++
                t = idx * period
                if (idx > 100000) break
            }
        } finally {
            runCatching { retriever.release() }
        }
        return VideoFramesResult(frames, warnings, frames.size)
    }

    fun dedupeFrames(
        frames: List<VideoFrame>,
        threshold: Int,
        localThreshold: Double = EDGE_BLOCK_CHANGE,
        cancelled: () -> Boolean = { false },
    ): List<VideoFrame> {
        val kept = ArrayList<VideoFrame>()
        var previousHash: Long? = null
        var previousEdges: ByteArray? = null
        for (frame in frames) {
            if (cancelled()) throw VideoCancelledException()
            val bmp = BitmapFactory.decodeFile(frame.file.absolutePath)
            if (bmp == null) {
                kept.add(frame)
                continue
            }
            val small = createScaled(bmp, EDGE_W, EDGE_H)
            val pixels = IntArray(EDGE_W * EDGE_H)
            small.getPixels(pixels, 0, EDGE_W, 0, 0, EDGE_W, EDGE_H)
            if (small !== bmp) small.recycle()
            bmp.recycle()
            val hash = VideoAnalysis.dhash64(pixels, EDGE_W, EDGE_H)
            val edges = VideoAnalysis.edgeMap(pixels, EDGE_W, EDGE_H)
            var duplicate = false
            if (previousHash != null && hamming(previousHash, hash) < threshold) {
                val local = previousEdges?.let {
                    VideoAnalysis.localEdgeChange(it, edges, EDGE_W, EDGE_H)
                } ?: 1.0
                duplicate = local < localThreshold
            }
            if (duplicate) {
                runCatching { frame.file.delete() }
                continue
            }
            previousHash = hash
            previousEdges = edges
            kept.add(frame)
        }
        return kept
    }

    fun prepareOcrFrame(frame: VideoFrame, maxSide: Int, target: File): File {
        val bmp = BitmapFactory.decodeFile(frame.file.absolutePath)
            ?: throw RuntimeException("cannot decode frame at ${frame.time}s")
        try {
            val longest = max(bmp.width, bmp.height)
            val out = if (maxSide > 0 && longest > maxSide) {
                val scale = maxSide.toDouble() / longest
                val w = max(1, (bmp.width * scale).toInt())
                val h = max(1, (bmp.height * scale).toInt())
                Bitmap.createScaledBitmap(bmp, w, h, true)
            } else {
                bmp
            }
            try {
                FileOutputStream(target).use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            } finally {
                if (out !== bmp) out.recycle()
            }
        } finally {
            bmp.recycle()
        }
        return target
    }

    fun zipFrames(frames: List<VideoFrame>, zipFile: File) {
        ZipOutputStream(FileOutputStream(zipFile)).use { zip ->
            for (frame in frames) {
                if (!frame.file.isFile) continue
                val entryName = String.format(Locale.US, "%09.2fs_%s", frame.time, frame.file.name)
                zip.putNextEntry(ZipEntry(entryName))
                frame.file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun parsePtsTimes(output: String): List<Double> {
        val regex = Regex("""n:\s*\d+.*?pts_time:\s*(-?[0-9.]+)""")
        val out = ArrayList<Double>()
        for (line in output.lineSequence()) {
            if (!line.contains("showinfo") || !line.contains("pts_time:")) continue
            val m = regex.find(line) ?: continue
            m.groupValues[1].toDoubleOrNull()?.let { out.add(max(0.0, it)) }
        }
        return out
    }

    private fun createScaled(src: Bitmap, w: Int, h: Int): Bitmap =
        if (src.width == w && src.height == h) src
        else Bitmap.createScaledBitmap(src, w, h, true)

    private fun scaleBitmapToHeight(src: Bitmap, maxHeight: Int): Bitmap {
        if (src.height <= maxHeight) return src
        val scale = maxHeight.toDouble() / src.height
        return Bitmap.createScaledBitmap(
            src, max(1, (src.width * scale).toInt()), maxHeight, true)
    }

    private fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
    private fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0
}
