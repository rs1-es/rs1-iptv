package es.rs1.iptv

import android.content.Context
import java.text.Normalizer
import java.util.Locale

/** Entry read from an M3U file, before it is saved. */
data class M3uEntry(
    val name: String,
    val url: String,
    val group: String = "",
    val logo: String = "",
    val userAgent: String = "",
    val referer: String = "",
    /** Kind of stream when the playlist states it ("mpd", "hls", "ism"), or empty. */
    val type: String = "",
    /** Protection and license, as [Drm] stores them, or empty. */
    val drm: String = "",
)

data class Channel(
    val id: Long,
    val name: String,
    val group: String,
    val logo: String,
    val url: String,
    val userAgent: String,
    val referer: String,
    val fav: Boolean,
    /** Position among the favorites. */
    val favOrder: Int = 0,
    val type: String = "",
    val drm: String = "",
)

/** [url] is null if the playlist was imported from a file. */
data class Playlist(
    val id: Long,
    val name: String,
    val url: String?,
    val count: Int,
    val updatedAt: Long,
)

data class Filter(
    val playlistId: Long? = null,
    val group: String? = null,
    val query: String = "",
    val favOnly: Boolean = false,
)

private val MARKS = Regex("\\p{Mn}+")

/** Lowercase and without accents, so that "accion" finds "Acción". */
fun normalizeForSearch(text: String): String {
    val lower = text.lowercase(Locale.ROOT)
    if (lower.all { it.code < 128 }) return lower
    return MARKS.replace(Normalizer.normalize(lower, Normalizer.Form.NFD), "")
}

/** Category of the channels and how many it has. */
class Category(val name: String, val count: Int)

/** Name to show, since the channels without a category also make up one. */
fun categoryName(context: Context, name: String): String = name.ifEmpty { context.getString(R.string.no_group) }
