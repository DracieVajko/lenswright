package eu.dracievajko.lenswright

import org.json.JSONArray
import org.json.JSONObject

class PcHttpException(
    val status: Int,
    val body: String,
) : Exception("HTTP $status: $body")

/** Small, testable boundary for the PC model API's JSON and status codes. */
object PcModelJson {
    fun requireSuccess(status: Int, body: String): String {
        if (status !in 200..299) throw PcHttpException(status, body.take(300))
        return body
    }

    fun modelId(id: String): String = JSONObject().put("id", id).toString()

    fun addModel(url: String, name: String, kind: String): String =
        JSONObject().put("url", url).put("name", name).put("kind", kind).toString()

    fun parseModels(body: String): List<PcModel> {
        val array = runCatching { JSONArray(body) }.getOrElse {
            JSONObject(body).optJSONArray("data") ?: JSONArray()
        }
        val result = mutableListOf<PcModel>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            result.add(
                PcModel(
                    id = o.optString("id"),
                    kind = o.optString("kind", "image"),
                    label = o.optString("label", o.optString("id")),
                    engine = o.optString("engine", ""),
                    installed = o.optBoolean("installed", false),
                    available = o.optBoolean("available", false),
                    sizeMb = o.optInt("size_mb", 0),
                    installState = o.optString("install_state", "idle"),
                    installProgress = o.optInt("install_progress", 0),
                    downloadable = o.optBoolean("downloadable", false),
                )
            )
        }
        return result
    }
}
