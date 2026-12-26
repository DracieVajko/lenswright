package eu.dracievajko.lenswright

/**
 * Bottom navigation model: up to four customizable primary screens plus a
 * fixed "More" entry that opens the All-screens sheet. The first four default
 * slots match the OpenDesign mockup: Home, OCR, Upscale, Generate.
 */
object NavModel {
    const val SCREEN_COUNT = 13
    const val GENERATE = 1
    const val TRANSCRIBE = 2
    const val OUTPUTS = 9
    const val MODELS = 10
    const val SETTINGS = 11
    const val MAX_SLOTS = 4
    const val EXTRA_ID_BASE = 2000
    const val PREF_KEY = "bottom_nav_slots"
    val MORE_ID = R.id.tab_more

    private val DEFAULT_SLOTS = listOf(0, 5, 4, 1) // Home, OCR (Caption), Upscale, Generate
    val slots: MutableList<Int> = DEFAULT_SLOTS.toMutableList()

    /** Load the persisted slot order; invalid entries are ignored. */
    fun load(raw: String?) {
        slots.clear()
        if (raw.isNullOrBlank()) {
            slots.addAll(DEFAULT_SLOTS)
            return
        }
        raw.split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 0 until SCREEN_COUNT }
            .distinct()
            .take(MAX_SLOTS)
            .forEach { slots.add(it) }
        if (slots.isEmpty()) slots.addAll(DEFAULT_SLOTS)
    }

    fun encode(): String = slots.joinToString(",")

    /** Restore the default bar order (Home, OCR, Upscale, Generate). */
    fun reset() {
        slots.clear()
        slots.addAll(DEFAULT_SLOTS)
    }

    fun itemIdFor(screenIndex: Int): Int = EXTRA_ID_BASE + screenIndex

    /** Screen index for a dynamic bottom item, or null for the More entry. */
    fun screenFor(itemId: Int): Int? =
        if (itemId >= EXTRA_ID_BASE && itemId < EXTRA_ID_BASE + SCREEN_COUNT) itemId - EXTRA_ID_BASE
        else null

    /** Menu item id to select for a screen (More when the screen is not pinned). */
    fun bottomItemFor(screenIndex: Int): Int =
        if (screenIndex in slots) itemIdFor(screenIndex) else MORE_ID

    fun isPinned(screenIndex: Int): Boolean = screenIndex in slots

    enum class PinResult { PINNED, UNPINNED, FULL, KEEP_ONE }

    /**
     * Toggle a screen in the bottom bar. Never allows an empty bar and never
     * exceeds [MAX_SLOTS] entries.
     */
    fun togglePin(screenIndex: Int): PinResult {
        if (screenIndex in slots) {
            if (slots.size <= 1) return PinResult.KEEP_ONE
            slots.remove(screenIndex)
            return PinResult.UNPINNED
        }
        if (slots.size >= MAX_SLOTS) return PinResult.FULL
        slots.add(screenIndex)
        return PinResult.PINNED
    }

    /**
     * Rank used to pick the slide direction: screen order follows the bottom
     * bar slots first, then the remaining screens after them. This keeps the
     * animation direction consistent with the bar the user taps.
     */
    fun transitionOrder(screenIndex: Int): Int {
        val pos = slots.indexOf(screenIndex)
        return if (pos >= 0) pos else slots.size + 1 + screenIndex
    }
}
