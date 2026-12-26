package eu.dracievajko.lenswright

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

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

    const val DEFAULT_LANGUAGE = "en"
    private const val KEY_LANGUAGE_READY = "language_ready"

    /** Complete translations, each named in its own language. "" follows the phone. */
    val languageNames = linkedMapOf(
        "en" to "English", "" to "", "cs" to "Čeština", "de" to "Deutsch", "es" to "Español",
        "fr" to "Français", "it" to "Italiano", "hu" to "Magyar", "pl" to "Polski",
        "sk" to "Slovenčina", "uk" to "Українська",
    )
    val languages = languageNames.keys.toList()

    /** The app starts in English until another language is chosen. Call it once an activity exists. */
    fun applyDefaultLanguage(ctx: Context) {
        val prefs = AppConfig.prefs(ctx)
        if (prefs.getBoolean(KEY_LANGUAGE_READY, false)) return
        prefs.edit().putBoolean(KEY_LANGUAGE_READY, true).apply()
        if (AppCompatDelegate.getApplicationLocales().isEmpty)
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(DEFAULT_LANGUAGE))
    }

    /** Language offered first for recordings and voices: the one the app is shown in. */
    fun speechLanguage(ctx: Context): String = ctx.getString(R.string.app_language)
}
