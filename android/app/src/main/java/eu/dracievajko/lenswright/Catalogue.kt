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
    fun parse(
        json: String,
        platform: String = "android",
        recordPlatformFilter: String? = null,
    ): List<CatalogueModel> {
        val root = JSONObject(json)
        val records = root.optJSONArray("records") ?: JSONArray()
        val out = ArrayList<CatalogueModel>(records.length())
        val seen = HashSet<String>()
        for (i in 0 until records.length()) {
            val o = records.optJSONObject(i) ?: continue
            val declaredPlatform = o.optString("platform", "").lowercase()
            if (recordPlatformFilter != null && declaredPlatform.isNotEmpty() &&
                declaredPlatform != "both" && declaredPlatform != recordPlatformFilter
            ) {
                continue
            }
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

data class AliasEntry(
    val localId: String,
    val catalogueId: String,
    val platform: String,
    val relation: String,
)

object AliasParser {
    fun parse(json: String): List<AliasEntry> {
        val root = JSONObject(json)
        val rows = root.optJSONArray("aliases") ?: JSONArray()
        val out = ArrayList<AliasEntry>(rows.length())
        val seen = HashSet<String>()
        for (i in 0 until rows.length()) {
            val o = rows.optJSONObject(i) ?: continue
            val local = o.optString("local_id", "").trim()
            val catalog = o.optString("catalogue_id", "").trim()
            val platform = o.optString("platform", "").trim()
            if (local.isEmpty() || catalog.isEmpty() || platform.isEmpty()) continue
            val key = "$platform/$local"
            if (!seen.add(key)) continue
            out.add(AliasEntry(local, catalog, platform,
                o.optString("relation", "unknown")))
        }
        return out
    }
}

object Catalogue {
    private const val ASSET = "catalogue/android_catalogue.json"
    private const val OVERLAY_ASSET = "catalogue/additions.json"
    private const val ALIAS_ASSET = "catalogue/aliases.json"
    @Volatile private var cache: List<CatalogueModel>? = null
    @Volatile private var overlayCache: List<CatalogueModel>? = null
    @Volatile private var aliasCache: List<AliasEntry>? = null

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

    /** Snapshot records plus the separate additions overlay, deduplicated by id. */
    fun loadWithOverlay(ctx: Context): List<CatalogueModel> {
        overlayCache?.let { return it }
        synchronized(this) {
            overlayCache?.let { return it }
            val base = load(ctx)
            val overlay = runCatching {
                val text = ctx.assets.open(OVERLAY_ASSET).bufferedReader().use { it.readText() }
                CatalogueParser.parse(
                    text,
                    platform = "android",
                    recordPlatformFilter = "android",
                )
            }.getOrElse { emptyList() }
            val seen = base.map { it.id }.toHashSet()
            val merged = base + overlay.filter { seen.add(it.id) }
            overlayCache = merged
            return merged
        }
    }

    fun find(ctx: Context, id: String): CatalogueModel? =
        load(ctx).firstOrNull { it.id == id }

    fun loadAliases(ctx: Context): List<AliasEntry> {
        aliasCache?.let { return it }
        synchronized(this) {
            aliasCache?.let { return it }
            val text = ctx.assets.open(ALIAS_ASSET).bufferedReader().use { it.readText() }
            val parsed = AliasParser.parse(text)
            aliasCache = parsed
            return parsed
        }
    }

    /** Product packaging id -> catalogue record and the reason for the link. */
    fun resolveLocal(ctx: Context, localId: String): Pair<CatalogueModel, String>? {
        val alias = loadAliases(ctx).firstOrNull {
            it.platform == "android" && it.localId == localId
        } ?: return null
        val model = find(ctx, alias.catalogueId) ?: return null
        return model to alias.relation
    }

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
