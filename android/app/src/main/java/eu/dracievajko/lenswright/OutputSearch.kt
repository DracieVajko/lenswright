package eu.dracievajko.lenswright

/**
 * Search over output files, including generation metadata.
 *
 * Prompt and seed live in the sidecar written by OutputStore, so the library
 * can answer "find the OPEN LATE image with seed 3318263557" without reading
 * the image again.
 */
object OutputSearch {
    fun matches(name: String, kind: String, meta: Map<String, String>, query: String): Boolean {
        if (query.isBlank()) return true
        val q = query.trim().lowercase()
        if (name.lowercase().contains(q)) return true
        if (kind.lowercase().contains(q)) return true
        return meta.values.any { it.lowercase().contains(q) }
    }

    fun matches(item: OutputFile, query: String): Boolean =
        matches(item.name, item.kind, item.meta, query)

    fun filter(items: List<OutputFile>, query: String): List<OutputFile> =
        if (query.isBlank()) items else items.filter { matches(it, query) }
}
