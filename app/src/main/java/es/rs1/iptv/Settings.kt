package es.rs1.iptv

import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.core.content.getSystemService
import androidx.core.os.LocaleListCompat
import java.util.Locale

/** App settings. */
object Settings {
    /** Video heights to choose from. Zero: whichever suits the connection best. */
    val QUALITIES = listOf(0, 1080, 720, 480, 360, 240)

    /** To add a language: its `values-xx` folder, this code, `locales_config.xml` and `localeFilters`. */
    val LANGUAGES = listOf("en", "es", "fr")

    const val BACKGROUND_OFF = "off"
    const val BACKGROUND_RADIO = "radio"
    const val BACKGROUND_ALL = "all"
    val BACKGROUNDS = listOf(BACKGROUND_OFF, BACKGROUND_RADIO, BACKGROUND_ALL)

    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    /**
     * Themes to choose from; the first one is the default. Before Android 10, and on TVs, the
     * device has no dark mode to follow, and the app stays dark as it always was.
     */
    lateinit var themes: List<String>
        private set

    var tv = false
        private set

    private lateinit var prefs: SharedPreferences
    private var uiMode: UiModeManager? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        uiMode = context.getSystemService()
        tv = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        themes = if (Build.VERSION.SDK_INT >= 29 && !tv) listOf(THEME_SYSTEM, THEME_LIGHT, THEME_DARK)
        else listOf(THEME_DARK, THEME_LIGHT)
        applyTheme()
    }

    var theme: String
        get() = prefs.getString("theme", null)?.takeIf { it in themes } ?: themes.first()
        set(value) {
            prefs.edit { putString("theme", value) }
            applyTheme()
        }

    private fun applyTheme() {
        val theme = theme
        if (Build.VERSION.SDK_INT >= 31) {
            // Android remembers it, so that the starting window has the right color too.
            uiMode?.setApplicationNightMode(
                when (theme) {
                    THEME_LIGHT -> UiModeManager.MODE_NIGHT_NO
                    THEME_DARK -> UiModeManager.MODE_NIGHT_YES
                    else -> UiModeManager.MODE_NIGHT_AUTO
                }
            )
        } else {
            AppCompatDelegate.setDefaultNightMode(
                when (theme) {
                    THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                    THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
            )
        }
    }

    var quality: Int
        get() = prefs.getInt("quality", 0)
        set(value) = prefs.edit { putInt("quality", value) }

    /** Subtitles are shown in every channel that has them, and not only when chosen. */
    var subtitles: Boolean
        get() = prefs.getBoolean("subtitles", false)
        set(value) = prefs.edit { putBoolean("subtitles", value) }

    /** What goes on playing, without picture, when leaving the player or turning off the screen. */
    var background: String
        get() = prefs.getString("background", null)?.takeIf { it in BACKGROUNDS } ?: BACKGROUND_OFF
        set(value) = prefs.edit { putString("background", value) }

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

/** The dark theme is in use. */
fun Context.isNight(): Boolean =
    resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
