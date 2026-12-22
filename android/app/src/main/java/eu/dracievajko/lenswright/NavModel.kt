package eu.dracievajko.lenswright

/**
 * Maps the 13 workspaces to the five primary bottom-navigation destinations.
 * Everything that is not a primary destination lives under More.
 */
object NavModel {
    fun bottomItemFor(screenIndex: Int): Int = when (screenIndex) {
        0 -> R.id.tab_home
        1 -> R.id.tab_create
        2, 3, 8 -> R.id.tab_media
        7 -> R.id.tab_tools
        else -> R.id.tab_more
    }

    /** The screen a bottom item opens, or null for More (it opens the sheet). */
    fun screenFor(itemId: Int): Int? = when (itemId) {
        R.id.tab_home -> 0
        R.id.tab_create -> 1
        R.id.tab_media -> 3
        R.id.tab_tools -> 7
        else -> null
    }
}
