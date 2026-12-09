package eu.dracievajko.lenswright

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskModelsTest {

    @Test
    fun `old transcription task JSON keeps working`() {
        val old = JSONObject()
            .put("id", "task-old")
            .put("name", "Daily transcription")
            .put("folderUri", "content://tree/recordings")
            .put("folderLabel", "Recordings")
            .put("scheduleType", "daily")
            .put("dailyHour", 2)
            .put("modelId", "whisper-small")
            .put("language", "sk")
        val task = ScheduledTask.fromJson(old)
        assertEquals(TaskKind.TRANSCRIBE, task.kind)
        assertEquals("", task.prompt)
        assertTrue(TaskKind.needsFolder(task.kind))
    }

    @Test
    fun `new image task round-trips its prompt and parameters`() {
        val task = ScheduledTask(
            id = "task-image",
            name = "Morning poster",
            folderUri = "",
            folderLabel = "",
            scheduleType = "daily",
            intervalMinutes = 60,
            dailyHour = 7,
            dailyMinute = 30,
            modelId = "lcm-dreamshaper-int8-onnx",
            language = "en",
            deleteSource = false,
            enabled = true,
            kind = TaskKind.IMAGE,
            prompt = "a quiet harbour at sunrise",
            negativePrompt = "blurry",
            styleTags = "cinematic, golden hour",
            width = 512,
            height = 768,
            steps = 8,
            guidance = 1.0f,
            seed = 1234,
        )
        val copy = ScheduledTask.fromJson(task.toJson())
        assertEquals(task, copy)
        assertEquals("a quiet harbour at sunrise, cinematic, golden hour", copy.effectivePrompt())
    }

    @Test
    fun `unknown persisted kind falls back to transcription`() {
        val task = ScheduledTask.fromJson(JSONObject()
            .put("id", "t")
            .put("kind", "future-kind"))
        assertEquals(TaskKind.TRANSCRIBE, task.kind)
    }

    @Test
    fun `folder kinds match the workers`() {
        assertTrue(TaskKind.needsFolder(TaskKind.TRANSCRIBE))
        assertTrue(TaskKind.needsFolder(TaskKind.UPSCALE))
        assertTrue(TaskKind.needsFolder(TaskKind.COLORIZE))
        assertTrue(TaskKind.needsFolder(TaskKind.OCR))
        assertTrue(TaskKind.needsFolder(TaskKind.CAPTION))
        assertTrue(TaskKind.needsFolder(TaskKind.EDIT))
        assertTrue(!TaskKind.needsFolder(TaskKind.IMAGE))
        assertTrue(!TaskKind.needsModel(TaskKind.SPEAK))
        assertTrue(TaskKind.needsModel(TaskKind.IMAGE))
    }
}
