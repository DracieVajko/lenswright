package eu.dracievajko.lenswright

/** Spinner row that shows a friendly label while carrying the real model id. */
data class SpinnerItem(val id: String, val label: String) {
    override fun toString(): String = label
}

/** Installed-only model choices for local, remote and auto connection modes. */
object ModelPicker {
    data class ModelChoice(
        val id: String,
        val label: String,
        val installed: Boolean,
    )

    data class PickerResult(
        val choices: List<ModelChoice>,
        val selectedId: String?,
        val empty: Boolean,
    )

    fun build(
        local: List<ModelAsset>,
        pc: List<PcModel>,
        mode: String,
        isReady: (String) -> Boolean,
        previous: String?,
    ): PickerResult {
        val choices = LinkedHashMap<String, ModelChoice>()
        val normalized = mode.lowercase()
        if (normalized == "remote" || normalized == "auto") {
            pc.filter { it.installed }.forEach {
                choices[it.id] = ModelChoice(it.id, it.label, true)
            }
        }
        if (normalized != "remote") {
            local.filter { isReady(it.id) }.forEach {
                choices.putIfAbsent(it.id, ModelChoice(it.id, it.title, true))
            }
        }
        val list = choices.values.toList()
        val selected = previous?.takeIf { id -> list.any { it.id == id } }
            ?: list.firstOrNull()?.id
        return PickerResult(list, selected, list.isEmpty())
    }
}
