package eu.dracievajko.lenswright

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Curated Android model catalogue metadata.
 *
 * These records are not install manifests. A catalogue entry can be browsed
 * and compared, but it is not installed and it is not claimed compatible with
 * this device until the compatibility engine has evaluated it.
 */
data class CatalogueModel(
    val id: String,
    val name: String,
    val category: String,
    val tier: String,
    val role: String,
    val params: String,
    val downloadGb: Double?,
    val downloadNote: String,
    val totalRamClass: String,
    val freeRamTargetGb: Double?,
    val runtime: String,
    val compatibility: String,
    val recommendation: String,
    val license: String,
    val downloadUrl: String,
    val runtimeUrl: String,
    val source: String,
    val verified: String,
    val verifiedDate: String,
    val platform: String = "android",
) {
    val catalogueOnly: Boolean get() = true
    val installable: Boolean get() = false

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "id" to id,
        "model_id" to id,
        "name" to name,
        "category" to category,
        "tier" to tier,
        "role" to role,
        "params" to params,
        "download_gb" to downloadGb,
        "download_note" to downloadNote,
        "total_ram_class" to totalRamClass,
        "free_ram_target_gb" to freeRamTargetGb,
        "runtime" to runtime,
        "compatibility" to compatibility,
        "recommendation" to recommendation,
        "license" to license,
        "download_url" to downloadUrl,
        "runtime_url" to runtimeUrl,
        "source" to source,
        "verified" to verified,
        "verified_date" to verifiedDate,
        "platform" to platform,
        "catalogue_only" to catalogueOnly,
        "installable" to installable,
        "installed" to false,
        "local_model_id" to null,
    )
}

object CatalogueParser {
    fun parse(json: String, platform: String = "android"): List<CatalogueModel> {
        val root = JSONObject(json)
        val records = root.optJSONArray("records") ?: JSONArray()
        val out = ArrayList<CatalogueModel>(records.length())
        val seen = HashSet<String>()
        for (i in 0 until records.length()) {
            val o = records.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            if (id.isEmpty() || !seen.add(id)) continue
            out.add(CatalogueModel(
                id = id,
                name = o.optString("name", id),
                category = o.optString("category", "other"),
                tier = o.optString("tier", "C").uppercase(),
                role = o.optString("role", ""),
                params = o.optString("params", ""),
                downloadGb = optDouble(o, "download_gb"),
                downloadNote = o.optString("download_note", ""),
                totalRamClass = o.optString("total_ram_class", ""),
                freeRamTargetGb = optDouble(o, "free_ram_target_gb"),
                runtime = o.optString("runtime", ""),
                compatibility = o.optString("compatibility", ""),
                recommendation = o.optString("recommendation", ""),
                license = o.optString("license", ""),
                downloadUrl = o.optString("download_url", ""),
                runtimeUrl = o.optString("runtime_url", ""),
                source = o.optString("source", ""),
                verified = o.optString("verified", ""),
                verifiedDate = o.optString("verified_date", ""),
                platform = platform,
            ))
        }
        return out
    }

    private fun optDouble(o: JSONObject, key: String): Double? {
        if (!o.has(key) || o.isNull(key)) return null
        val value = o.optDouble(key, Double.NaN)
        return if (value.isFinite()) value else null
    }
}

object Catalogue {
    private const val ASSET = "catalogue/android_catalogue.json"
    @Volatile private var cache: List<CatalogueModel>? = null

    fun load(ctx: Context): List<CatalogueModel> {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            val text = ctx.assets.open(ASSET).bufferedReader().use { it.readText() }
            val parsed = CatalogueParser.parse(text)
            cache = parsed
            return parsed
        }
    }

    fun find(ctx: Context, id: String): CatalogueModel? =
        load(ctx).firstOrNull { it.id == id }

    fun filter(
        ctx: Context,
        query: String = "",
        category: String = "",
        tier: String = "",
    ): List<CatalogueModel> {
        val q = query.trim().lowercase()
        val cat = category.trim().lowercase()
        val wantedTier = tier.trim().uppercase()
        return load(ctx).filter { m ->
            (cat.isEmpty() || m.category.lowercase() == cat) &&
                (wantedTier.isEmpty() || m.tier == wantedTier) &&
                (q.isEmpty() || listOf(
                    m.name, m.role, m.category, m.runtime, m.recommendation,
                    m.compatibility, m.license,
                ).any { it.lowercase().contains(q) })
        }.sortedWith(compareBy<CatalogueModel>({ it.tier }, { it.name.lowercase() }))
    }
}
