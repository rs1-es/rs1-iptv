// What replaces the deprecated functions requires Android 12.
@file:Suppress("DEPRECATION")

package es.rs1.iptv

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.content.ContextCompat

/** Home screen widget with the list of favorites: tapping one plays it. */
class FavoritesWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        update(ContextCompat.getContextForLanguage(context), manager, ids)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_LOCALE_CHANGED) updateAll(ContextCompat.getContextForLanguage(context))
        else super.onReceive(context, intent)
    }

    /** Colors for a specific theme. */
    class Look(val background: Int, val text: Int, val dim: Int, val accent: Int)

    companion object {
        private val LIGHT = Look(R.drawable.bg_widget_light, R.color.light_text, R.color.light_text_dim, R.color.light_accent)
        private val DARK = Look(R.drawable.bg_widget_dark, R.color.dark_text, R.color.dark_text_dim, R.color.dark_accent)

        /** Null if the app follows the device: the home screen already picks its colors by itself. */
        fun look(): Look? = when (Settings.theme) {
            Settings.THEME_LIGHT -> LIGHT
            Settings.THEME_DARK -> DARK
            else -> null
        }

        private fun ids(context: Context, manager: AppWidgetManager): IntArray =
            manager.getAppWidgetIds(ComponentName(context, FavoritesWidget::class.java))

        /** Builds the widgets again, with the texts in the language of [context]. */
        fun updateAll(context: Context) {
            // It is null on devices without widgets, such as some TVs.
            val manager: AppWidgetManager = AppWidgetManager.getInstance(context) ?: return
            val ids = ids(context, manager)
            if (ids.isNotEmpty()) update(context, manager, ids)
        }

        /** Only reads the list again. */
        fun refresh(context: Context) {
            val manager: AppWidgetManager = AppWidgetManager.getInstance(context) ?: return
            val ids = ids(context, manager)
            if (ids.isNotEmpty()) manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
        }

        private fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val views = RemoteViews(context.packageName, R.layout.widget_favorites)
            views.setTextViewText(R.id.widget_title, context.getString(R.string.tab_favorites))
            views.setTextViewText(R.id.widget_empty, context.getString(R.string.empty_fav_text))
            views.setRemoteAdapter(R.id.widget_list, Intent(context, FavoritesWidgetService::class.java))
            views.setEmptyView(R.id.widget_list, R.id.widget_empty)
            look()?.let {
                views.setInt(android.R.id.background, "setBackgroundResource", it.background)
                views.setInt(R.id.widget_icon, "setColorFilter", ContextCompat.getColor(context, it.accent))
                views.setTextColor(R.id.widget_title, ContextCompat.getColor(context, it.text))
                views.setTextColor(R.id.widget_empty, ContextCompat.getColor(context, it.dim))
            }

            val app = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_FAVORITES, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
            )
            views.setOnClickPendingIntent(R.id.widget_header, app)
            views.setOnClickPendingIntent(R.id.widget_empty, app)

            // Each row completes it with its channel, so it has to be mutable.
            // CLEAR_TOP: with the list above the player, Android would only show it, without the new channel.
            // Android keeps the flags of an intent it already has, even after updating the app: changing
            // them requires another request code (1 is that of the notification).
            val player = PendingIntent.getActivity(
                context, 2,
                Intent(context, PlayerActivity::class.java)
                    .putExtra(PlayerActivity.EXTRA_FAVORITES, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            )
            views.setPendingIntentTemplate(R.id.widget_list, player)
            manager.updateAppWidget(ids, views)
        }
    }
}

class FavoritesWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Rows(applicationContext)

    /** Like the lists of the app, it only holds the ids. Android calls it outside the main thread. */
    private class Rows(private val context: Context) : RemoteViewsFactory {
        @Volatile private var ids = LongArray(0)

        override fun onCreate() = Unit
        override fun onDestroy() = Unit

        override fun onDataSetChanged() {
            ids = Repo.db.channelIds(Filter(favOnly = true))
        }

        override fun getCount() = ids.size
        override fun getItemId(position: Int) = ids.getOrElse(position) { 0 }
        override fun hasStableIds() = true
        override fun getViewTypeCount() = 1
        override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_row)

        override fun getViewAt(position: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_row)
            // The list may have changed since Android asked for its size.
            val channel = ids.getOrNull(position)?.let(Repo.db::channel) ?: return views
            val logo = Repo.logos.cached(channel.logo) { Repo.refreshWidget(1_000) }
            views.setTextViewText(R.id.widget_name, channel.name)
            FavoritesWidget.look()?.let { views.setTextColor(R.id.widget_name, ContextCompat.getColor(context, it.text)) }
            views.setTextViewText(R.id.widget_initials, initials(channel.name))
            views.setViewVisibility(R.id.widget_initials, if (logo == null) View.VISIBLE else View.INVISIBLE)
            views.setImageViewBitmap(R.id.widget_logo, logo?.let(::shrink))
            views.setOnClickFillInIntent(R.id.widget_row, Intent().putExtra(PlayerActivity.EXTRA_ID, channel.id))
            return views
        }

        /** The rows travel to another process, which limits how much they can take up. */
        private fun shrink(logo: Bitmap): Bitmap {
            val density = context.resources.displayMetrics.density.coerceAtMost(3f)
            val scale = minOf(LOGO_WIDTH * density / logo.width, LOGO_HEIGHT * density / logo.height)
            if (scale >= 1) return logo
            return Bitmap.createScaledBitmap(
                logo, (logo.width * scale).toInt().coerceAtLeast(1), (logo.height * scale).toInt().coerceAtLeast(1), true
            )
        }
    }

    private companion object {
        const val LOGO_WIDTH = 44
        const val LOGO_HEIGHT = 32
    }
}
