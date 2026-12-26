package eu.dracievajko.lenswright

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

/** Loads the configuration for every process entry point, not only the screen. */
class LenswrightApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppConfig.load(this)
        KeepAwake.attach(this)
        AppCompatDelegate.setDefaultNightMode(
            Appearance.nightMode(AppConfig.prefs(this).getString(Appearance.KEY_THEME, null)))
    }
}

object Appearance {
    const val KEY_THEME = "theme"
    val themes = listOf("system", "light", "dark")

    fun nightMode(theme: String?): Int = when (theme) {
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }

    /** Languages with complete translations. "" follows the phone. */
    val languages = listOf("", "en", "sk")
}
