package es.rs1.iptv

import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import es.rs1.iptv.databinding.ItemSettingBinding
import java.util.Locale

/** Content of the settings tab, built inside [box]. */
class SettingsScreen(
    private val activity: AppCompatActivity,
    private val box: ViewGroup,
    private val onExport: () -> Unit,
    private val onImport: () -> Unit,
    private val onNoApp: () -> Unit,
) {
    private val refreshers = ArrayList<() -> Unit>()

    init {
        header(R.string.settings_playback)
        choice(
            R.string.settings_quality, Settings.QUALITIES, { Settings.quality }, { Settings.quality = it },
            { if (it == 0) activity.getString(R.string.quality_auto) else "${it}p" }, R.string.settings_quality_text
        )
        choice(
            R.string.subtitles, listOf(false, true), { Settings.subtitles }, { Settings.subtitles = it },
            { activity.getString(if (it) R.string.subtitles_always else R.string.subtitles_chosen) },
            R.string.settings_subtitles_text
        )
        choice(
            R.string.settings_background, Settings.BACKGROUNDS, { Settings.background }, { Settings.background = it },
            {
                activity.getString(
                    when (it) {
                        Settings.BACKGROUND_RADIO -> R.string.background_radio
                        Settings.BACKGROUND_ALL -> R.string.background_all
                        else -> R.string.background_off
                    }
                )
            },
            R.string.settings_background_text
        )
        header(R.string.settings_general)
        choice(
            R.string.settings_start, listOf(false, true),
            { Settings.startInFavorites }, { Settings.startInFavorites = it },
            { activity.getString(if (it) R.string.tab_favorites else R.string.tab_channels) }
        )
        choice(
            R.string.settings_theme, Settings.themes, { Settings.theme },
            {
                Settings.theme = it
                FavoritesWidget.updateAll(activity)
                Repo.refreshWidget()
            },
            {
                activity.getString(
                    when (it) {
                        Settings.THEME_LIGHT -> R.string.theme_light
                        Settings.THEME_DARK -> R.string.theme_dark
                        else -> R.string.language_system
                    }
                )
            }
        )
        choice(
            R.string.settings_language, listOf("") + Settings.LANGUAGES,
            { Settings.language }, { Settings.language = it }, ::languageName
        )
        // From Android 8 the app can offer it; before, it is only added from the home screen.
        val widgets: AppWidgetManager? = AppWidgetManager.getInstance(activity)
        if (Build.VERSION.SDK_INT >= 26 && widgets?.isRequestPinAppWidgetSupported == true) {
            row(R.string.widget_add, activity.getString(R.string.widget_text)) {
                widgets.requestPinAppWidget(ComponentName(activity, FavoritesWidget::class.java), null, null)
            }
        }
        header(R.string.settings_backup)
        row(R.string.backup_export, activity.getString(R.string.backup_export_text), onExport)
        row(R.string.backup_import, activity.getString(R.string.backup_import_text), onImport)
        header(R.string.settings_donate)
        row(R.string.donate, activity.getString(R.string.donate_text)) { open(Intent.ACTION_VIEW, DONATE) }
        header(R.string.settings_about)
        row(R.string.about_author, AUTHOR, null)
        row(R.string.about_source, REPOSITORY) { open(Intent.ACTION_VIEW, "https://$REPOSITORY") }
        row(R.string.about_contact, EMAIL) {
            val subject = Uri.encode("${activity.getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}")
            open(Intent.ACTION_SENDTO, "mailto:$EMAIL?subject=$subject")
        }
        row(R.string.about_version, BuildConfig.VERSION_NAME, null)
    }

    /** Each language is named in itself, so that it can be found without understanding the current one. */
    private fun languageName(code: String): String {
        if (code.isEmpty()) return activity.getString(R.string.language_system)
        val locale = Locale.forLanguageTag(code)
        return locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
    }

    private fun header(title: Int) {
        val view = LayoutInflater.from(activity).inflate(R.layout.item_setting_header, box, false) as TextView
        view.setText(title)
        box.addView(view)
    }

    private fun row(title: Int, detail: String, onClick: (() -> Unit)?): ItemSettingBinding {
        val row = ItemSettingBinding.inflate(LayoutInflater.from(activity), box, true)
        row.title.setText(title)
        row.detail.text = detail
        if (onClick == null) row.root.isFocusable = false else row.root.setOnClickListener { onClick() }
        return row
    }

    /** Row that shows the current value and, when tapped, the options. */
    private fun <T> choice(
        title: Int, options: List<T>, get: () -> T, set: (T) -> Unit, label: (T) -> String, help: Int? = null,
    ) {
        fun detail() = listOfNotNull(label(get()), help?.let(activity::getString)).joinToString("\n")
        lateinit var row: ItemSettingBinding
        row = row(title, detail()) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setSingleChoiceItems(options.map(label).toTypedArray(), options.indexOf(get())) { dialog, which ->
                    dialog.dismiss()
                    set(options[which])
                    row.detail.text = detail()
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
        refreshers += { row.detail.text = detail() }
    }

    private fun open(action: String, address: String) {
        try {
            activity.startActivity(Intent(action, Uri.parse(address)))
        } catch (_: ActivityNotFoundException) {
            onNoApp()
        }
    }

    /** Reads the values again, since restoring a backup can change them. */
    fun refresh() = refreshers.forEach { it() }

    private companion object {
        const val AUTHOR = "Ricardo (RS1)"
        const val DONATE = "https://rs1.es/donate/"
        const val REPOSITORY = "github.com/rs1-es/rs1-iptv"
        const val EMAIL = "admin@rs1.es"
    }
}
