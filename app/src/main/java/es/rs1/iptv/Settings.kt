package es.rs1.iptv

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.core.os.LocaleListCompat
import java.util.Locale

/** App settings. */
object Settings {
    /** Video heights to choose from. Zero: whichever suits the connection best. */
    val QUALITIES = listOf(0, 1080, 720, 480, 360, 240)

    /** To add a language: its `values-xx` folder, this code, `locales_config.xml` and `localeFilters`. */
    val LANGUAGES = listOf("en", "es", "fr")

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    var quality: Int
        get() = prefs.getInt("quality", 0)
        set(value) = prefs.edit { putInt("quality", value) }

    /** The app opens on the favorites instead of on all the channels. */
    var startInFavorites: Boolean
        get() = prefs.getBoolean("start_favorites", false)
        set(value) = prefs.edit { putBoolean("start_favorites", value) }

    /** Code of the chosen language, or empty to follow the device. AppCompat stores it. */
    var language: String
        get() = AppCompatDelegate.getApplicationLocales()[0]?.language.orEmpty()
        set(value) = AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(value))
}

/** Language in which the texts are shown, which may not be that of the device. */
fun Context.textLocale(): Locale = Locale.forLanguageTag(getString(R.string.locale))
