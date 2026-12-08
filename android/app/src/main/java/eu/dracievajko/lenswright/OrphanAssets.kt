package eu.dracievajko.lenswright

import org.json.JSONObject

/**
 * A model folder whose catalogue entry was removed is still usable until the
 * user deletes it. Rebuild a local-only asset from its `.READY` manifest so the
 * model pickers do not silently lose an installed model.
 */
object OrphanAssets {
    fun fromManifest(id: String, manifestJson: String): ModelAsset? {
        if (id.isBlank()) return null
        val o = runCatching { JSONObject(manifestJson) }.getOrNull() ?: return null
        val files = o.optJSONArray("files") ?: return null
        if (files.length() == 0) return null
        val kind = o.optString("kind").ifBlank { "custom" }
        val engine = o.optString("engine").ifBlank { "custom" }
        return ModelAsset(
            id = id,
            kind = kind,
            label = "$id (obsolete)",
            files = emptyList(),
            engine = engine,
            note = "Obsolete catalogue entry, still installed. Usable until deleted in Models.",
            custom = true,
        )
    }
}
