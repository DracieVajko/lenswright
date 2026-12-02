package eu.dracievajko.lenswright

import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Thin client for the PC server's model management API.
 * Used when the Android app is in Remote/Auto mode and connected to a PC.
 */
object PcModelClient {

    private val client = HttpClient(OkHttp) {
        defaultRequest {
            if (AppConfig.authToken.isNotBlank()) {
                header(HttpHeaders.Authorization, "Bearer ${AppConfig.authToken}")
            }
        }
    }

    private fun baseUrl(): String {
        val host = AppConfig.remoteHost.trim().trimEnd('/')
        return if (host.startsWith("http")) host else "http://$host"
    }

    /** Fetch the PC's installed + catalog models. */
    suspend fun listModels(): List<PcModel> = withContext(Dispatchers.IO) {
        val url = "${baseUrl()}/v1/models"
        val resp = client.get(url)
        val body = resp.bodyAsText()
        val arr = JSONArray(body.substring(body.indexOf('['), body.lastIndexOf(']') + 1))
        val result = mutableListOf<PcModel>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            result.add(PcModel(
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
            ))
        }
        result
    }

    /** Fetch the PC's installable catalog. */
    suspend fun catalog(): Pair<List<PcModel>, List<String>> = withContext(Dispatchers.IO) {
        val url = "${baseUrl()}/v1/models/catalog"
        val resp = client.get(url)
        val body = JSONObject(resp.bodyAsText())
        val models = body.getJSONArray("models")
        val result = mutableListOf<PcModel>()
        for (i in 0 until models.length()) {
            val o = models.getJSONObject(i)
            result.add(PcModel(
                id = o.optString("id"),
                kind = o.optString("kind", "image"),
                label = o.optString("label", o.optString("id")),
                engine = o.optString("engine", ""),
                installed = o.optBoolean("installed", false),
                available = o.optBoolean("available", false),
                sizeMb = o.optInt("size_mb", 0),
                installState = o.optString("install_state", "idle"),
                installProgress = o.optInt("install_progress", 0),
                downloadable = o.optBoolean("downloadable", true),
            ))
        }
        val kinds = mutableListOf<String>()
        if (body.has("kinds")) {
            val k = body.getJSONArray("kinds")
            for (i in 0 until k.length()) {
                kinds.add(k.getJSONObject(i).optString("id"))
            }
        }
        result to kinds
    }

    /** Start installing a model on PC. */
    suspend fun install(modelId: String): String = withContext(Dispatchers.IO) {
        val url = "${baseUrl()}/v1/models/install"
        val resp = client.post(url) {
            contentType(ContentType.Application.Json)
            setBody("""{"id":"$modelId"}""")
        }
        resp.bodyAsText()
    }

    /** Uninstall a model on PC. */
    suspend fun uninstall(modelId: String): String = withContext(Dispatchers.IO) {
        val url = "${baseUrl()}/v1/models/uninstall"
        val resp = client.post(url) {
            contentType(ContentType.Application.Json)
            setBody("""{"id":"$modelId"}""")
        }
        resp.bodyAsText()
    }

    /** Search HuggingFace for models. */
    suspend fun searchHf(query: String, limit: Int = 20, task: String = ""): String = withContext(Dispatchers.IO) {
        val url = "${baseUrl()}/v1/models/find?q=${java.net.URLEncoder.encode(query, "UTF-8")}&limit=$limit&task=$task"
        client.get(url).bodyAsText()
    }

    /** Add a model from URL on PC. */
    suspend fun addModelUrl(url: String, name: String = "", kind: String = "custom"): String = withContext(Dispatchers.IO) {
        val resp = client.post("${baseUrl()}/v1/models/add") {
            contentType(ContentType.Application.Json)
            setBody("""{"url":"$url","name":"$name","kind":"$kind"}""")
        }
        resp.bodyAsText()
    }

    /** Add a model from HuggingFace repo on PC. */
    suspend fun addModelRepo(repoId: String, name: String = ""): String = withContext(Dispatchers.IO) {
        val resp = client.post("${baseUrl()}/v1/models/add") {
            contentType(ContentType.Application.Json)
            setBody("""{"repo_id":"$repoId","name":"$name"}""")
        }
        resp.bodyAsText()
    }

    /** List custom models on PC. */
    suspend fun customModels(): String = withContext(Dispatchers.IO) {
        client.get("${baseUrl()}/v1/models/custom").bodyAsText()
    }

    /** Delete a custom model on PC. */
    suspend fun deleteCustom(name: String): String = withContext(Dispatchers.IO) {
        val resp = client.post("${baseUrl()}/v1/models/delete") {
            contentType(ContentType.Application.Json)
            setBody("""{"name":"$name"}""")
        }
        resp.bodyAsText()
    }

    /** Get add status for a model on PC. */
    suspend fun getAddStatus(name: String): String = withContext(Dispatchers.IO) {
        client.get("${baseUrl()}/v1/models/add/status/$name").bodyAsText()
    }

    /** Get available GPU vendor upscalers on PC. */
    suspend fun upscaleVendors(): String = withContext(Dispatchers.IO) {
        client.get("${baseUrl()}/v1/upscale/vendors").bodyAsText()
    }

    /** Get install progress for a model on PC. */
    suspend fun progress(modelId: String): String = withContext(Dispatchers.IO) {
        val url = "${baseUrl()}/v1/models/progress/$modelId"
        client.get(url).bodyAsText()
    }
}

data class PcModel(
    val id: String,
    val kind: String,
    val label: String,
    val engine: String,
    val installed: Boolean,
    val available: Boolean,
    val sizeMb: Int,
    val installState: String,
    val installProgress: Int,
    val downloadable: Boolean,
)