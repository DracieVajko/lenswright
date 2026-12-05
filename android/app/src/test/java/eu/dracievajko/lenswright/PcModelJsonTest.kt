package eu.dracievajko.lenswright

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PcModelJsonTest {

    @Test
    fun modelIdEscapesQuotesAndBackslashes() {
        val id = "model\"with\\slashes"
        val parsed = JSONObject(PcModelJson.modelId(id))
        assertEquals(id, parsed.getString("id"))
    }

    @Test
    fun addModelEscapesAllFields() {
        val parsed = JSONObject(PcModelJson.addModel("https://x/a?b=\"c\"", "n\\ame", "custom"))
        assertEquals("https://x/a?b=\"c\"", parsed.getString("url"))
        assertEquals("n\\ame", parsed.getString("name"))
    }

    @Test
    fun parseModelsReadsArrayAndObjectData() {
        val item = JSONObject()
            .put("id", "turbo")
            .put("kind", "audio")
            .put("installed", true)
            .put("size_mb", 42)
        val array = JSONArray().put(item)
        assertEquals("turbo", PcModelJson.parseModels(array.toString()).single().id)
        val wrapped = JSONObject().put("data", array)
        assertEquals("turbo", PcModelJson.parseModels(wrapped.toString()).single().id)
    }

    @Test
    fun nonSuccessResponseThrowsWithStatusAndBody() {
        val error = assertThrows(PcHttpException::class.java) {
            PcModelJson.requireSuccess(503, "loading")
        }
        assertEquals(503, error.status)
        assertEquals("loading", error.body)
        assertEquals("ok", PcModelJson.requireSuccess(200, "ok"))
    }
}
