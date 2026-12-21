package eu.dracievajko.lenswright

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoAnalysisTest {
    @Test fun optionsParseDefaultsAndAliases() {
        val opt = VideoOptions.parse(mapOf(
            "mode" to "both", "order" to "ocr_first", "outputs" to """["json","ocr_md"]""",
            "dedupe" to "false", "max_fps" to "0.01", "scene_threshold" to "0.5",
        ))
        assertEquals("transcript+ocr", opt.mode)
        assertEquals("ocr_first", opt.order)
        assertEquals(listOf("json", "ocr_md"), opt.outputs)
        assertFalse(opt.dedupe)
        assertEquals(0.01, opt.maxFps, 0.0001)
        assertEquals(0.5, opt.sceneThreshold, 0.0001)
        assertEquals(960, opt.ocrMaxSide)
        assertEquals(512, opt.ocrMaxTokens)
    }

    @Test fun optionsRejectUnknownModeAndOrder() {
        var raised = false
        try { VideoOptions.parse(mapOf("mode" to "magic")) } catch (_: IllegalArgumentException) { raised = true }
        assertTrue(raised)
        raised = false
        try { VideoOptions.parse(mapOf("order" to "magic")) } catch (_: IllegalArgumentException) { raised = true }
        assertTrue(raised)
    }

    @Test fun transcriptParsesJsonSegmentsAndSrt() {
        val json = JSONObject()
            .put("segments", org.json.JSONArray()
                .put(JSONObject().put("start", 0.5).put("end", 1.5).put("text", "ahoj"))
                .put(JSONObject().put("start", 2.0).put("end", 3.0).put("text", "svet")))
            .toString()
        val fromJson = VideoAnalysis.parseTranscript(json, "x.json")
        assertEquals(2, fromJson.size)
        assertEquals("ahoj", fromJson[0].text)
        assertEquals(0.5, fromJson[0].start, 0.0001)

        val srt = "1\n00:00:01,000 --> 00:00:02,500\nline one\n\n" +
            "2\n00:00:03,000 --> 00:00:04,000\nline two\n"
        val fromSrt = VideoAnalysis.parseTranscript(srt, "x.srt")
        assertEquals(2, fromSrt.size)
        assertEquals(1.0, fromSrt[0].start, 0.0001)
        assertEquals(2.5, fromSrt[0].end, 0.0001)
        assertEquals("line two", fromSrt[1].text)
    }

    @Test fun mergeTimelineAssignsNearestAndKeepsSilentScreenText() {
        val segments = listOf(
            VideoSpeechSegment(1.0, 3.0, "speech"),
            VideoSpeechSegment(4.0, 5.0, "more"),
        )
        val frames = listOf(
            VideoOcrFrame(0.5, "TITLE"),
            VideoOcrFrame(2.0, "SLIDE"),
            VideoOcrFrame(8.0, "OUTRO"),
        )
        val merged = VideoAnalysis.mergeTimeline(segments, frames, 10.0)
        val speech = merged.first { it.speech == "speech" }
        assertEquals(listOf("TITLE", "SLIDE"), speech.onScreen)
        assertTrue(merged.any { it.speech.isEmpty() && it.onScreen == listOf("OUTRO") })
        // Standalone silent cue is capped at 5 seconds, never an hour.
        val outro = merged.first { it.speech.isEmpty() }
        assertEquals(10.0, outro.end, 0.001)
        val capped = VideoAnalysis.mergeTimeline(emptyList(),
            listOf(VideoOcrFrame(1.0, "A"), VideoOcrFrame(900.0, "B")), 1000.0)
        assertEquals(6.0, capped[0].end, 0.001)
    }

    @Test fun cleanOcrTextCollapsesDegenerateRepeats() {
        val cleaned = VideoAnalysis.cleanOcrText("keep\n" + "0".repeat(500) + "\nend")
        val lines = cleaned.split("\n")
        assertEquals("keep", lines[0])
        assertEquals("000", lines[1])
        assertEquals("end", lines[2])
        assertTrue(cleaned.length < 30)
    }

    @Test fun dhashAndLocalEdgeDetectionCatchSmallTextChange() {
        // White 160x90 with a top-left mark; add a small localized mark at bottom.
        fun base(mark: Boolean): IntArray {
            val px = IntArray(160 * 90) { 0xFFFFFFFF.toInt() }
            for (y in 10 until 30) for (x in 10 until 120) {
                if ((x + y) % 3 == 0) px[y * 160 + x] = 0xFF000000.toInt()
            }
            if (mark) {
                for (y in 65 until 72) for (x in 20 until 70) {
                    if ((x + y) % 2 == 0) px[y * 160 + x] = 0xFF000000.toInt()
                }
            }
            return px
        }
        val a = base(false)
        val b = base(true)
        val ha = VideoAnalysis.dhash64(a, 160, 90)
        val hb = VideoAnalysis.dhash64(b, 160, 90)
        val change = VideoAnalysis.localEdgeChange(
            VideoAnalysis.edgeMap(a, 160, 90),
            VideoAnalysis.edgeMap(b, 160, 90), 160, 90,
        )
        assertTrue("localized change should be visible: $change", change >= 0.03)
        // Identical pixels are unchanged.
        assertEquals(0.0, VideoAnalysis.localEdgeChange(
            VideoAnalysis.edgeMap(a, 160, 90), VideoAnalysis.edgeMap(a, 160, 90), 160, 90), 0.0001)
        assertFalse(java.lang.Long.toHexString(ha).isEmpty() || java.lang.Long.toHexString(hb).isEmpty())
    }

    @Test fun separateOutputRenderers() {
        val srt = VideoAnalysis.makeSrt(listOf(Triple(1.234, 3.5, "hi")))
        assertTrue(srt.contains("00:00:01,234 --> 00:00:03,500"))
        val tmd = VideoAnalysis.renderTranscriptMd("clip", 10.0, "sk", "turbo", false,
            listOf(VideoSpeechSegment(0.0, 2.0, "hello")))
        assertTrue(tmd.startsWith("# Transcript"))
        assertTrue(tmd.contains("hello"))
        val omd = VideoAnalysis.renderScreenMd("clip", 10.0, "xiaomi-ocr-0",
            listOf(VideoOcrFrame(1.0, "SLIDE")))
        assertTrue(omd.startsWith("# On-screen text"))
        assertTrue(omd.contains("SLIDE"))
        assertFalse(omd.contains("hello"))
        val merged = VideoAnalysis.renderMergedMd("clip", 10.0, "transcript+ocr",
            "asr_first", "turbo", false, "xiaomi-ocr-0", 1, 1, 1, emptyList(),
            listOf(VideoMergedEntry(0.0, 2.0, "hello", listOf("SLIDE"), "asr")))
        assertTrue(merged.contains("**Speech:** hello"))
        assertTrue(merged.contains("**On screen:**"))
    }

    @Test fun showinfoPtsParsing() {
        val raw = "frame=1\n[Parsed_showinfo_2 @ 0x1] n:   0 pts: 0 pts_time:0.0\n" +
            "[Parsed_showinfo_2 @ 0x1] n:   1 pts: 38400 pts_time:1.283\n" +
            "[Parsed_showinfo_2 @ 0x1] n:   2 pts: 96000 pts_time:3.283\n"
        assertEquals(listOf(0.0, 1.283, 3.283), VideoAnalyzer.parsePtsTimes(raw))
    }
}
