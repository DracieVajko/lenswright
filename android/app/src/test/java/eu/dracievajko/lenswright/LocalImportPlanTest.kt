package eu.dracievajko.lenswright

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalImportPlanTest {

    @Test
    fun `ids are sanitized and made unique`() {
        assertEquals("my_model", LocalImportPlan.modelId("my model", emptySet()))
        assertEquals("my_model_2", LocalImportPlan.modelId("my model", setOf("my_model")))
        assertEquals("model", LocalImportPlan.modelId("///", emptySet()))
    }

    @Test
    fun `file names cannot escape the model directory`() {
        assertEquals("weights.gguf", LocalImportPlan.fileName("../../weights.gguf"))
        assertEquals("weights.gguf", LocalImportPlan.fileName("C:\\x\\weights.gguf"))
        assertEquals("weights.gguf", LocalImportPlan.fileName("weights.gguf"))
        assertEquals("model.bin", LocalImportPlan.fileName(""))
    }

    @Test
    fun `manifest records every file with size and sha`() {
        val raw = LocalImportPlan.manifest(
            id = "id", kind = "audio", engine = "whisper.cpp",
            files = listOf(LocalImportPlan.LocalFile("w.bin", 10)),
            shas = mapOf("w.bin" to "abc"),
        )
        val files = JSONObject(raw).getJSONArray("files")
        assertEquals(1, files.length())
        assertEquals("w.bin", files.getJSONObject(0).getString("path"))
        assertEquals(10L, files.getJSONObject(0).getLong("size"))
        assertEquals("abc", files.getJSONObject(0).getString("sha256"))
    }
}
