package es.rs1.iptv

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Backup: a compressed JSON with the playlists, their channels, the favorites and the settings.
 * It includes the channels so that it can be restored offline and with playlists added from a file.
 * It is read and written as a stream, without holding it whole in memory.
 */
object Backup {
    private const val APP = "rs1-iptv"
    private const val VERSION = 1
    private const val BUFFER = 64 * 1024

    class Preferences(
        val quality: Int,
        val subtitles: Boolean,
        val background: String,
        val language: String,
        val startInFavorites: Boolean,
        val theme: String,
    )

    /** The file is not a backup of this app, or it comes from a later version. */
    class InvalidException : IOException()

    fun write(out: OutputStream, db: Db, preferences: Preferences) {
        JsonWriter(GZIPOutputStream(out, BUFFER).writer().buffered(BUFFER)).use { json ->
            json.beginObject()
            json.name("app").value(APP)
            json.name("version").value(VERSION)
            json.name("settings").beginObject()
            json.name("quality").value(preferences.quality)
            json.name("subtitles").value(preferences.subtitles)
            json.name("background").value(preferences.background)
            json.name("language").value(preferences.language)
            json.name("startInFavorites").value(preferences.startInFavorites)
            json.name("theme").value(preferences.theme)
            json.endObject()
            json.name("playlists").beginArray()
            for (playlist in db.playlists()) {
                json.beginObject()
                json.name("name").value(playlist.name)
                playlist.url?.let { json.name("url").value(it) }
                json.name("updated").value(playlist.updatedAt)
                json.name("channels").beginArray()
                db.eachChannel(playlist.id) { json.channel(it) }
                json.endArray()
                json.endObject()
            }
            json.endArray()
            json.endObject()
        }
    }

    private fun JsonWriter.channel(channel: Channel) {
        fun text(name: String, value: String) {
            if (value.isNotEmpty()) name(name).value(value)
        }
        beginObject()
        text("name", channel.name)
        text("url", channel.url)
        text("group", channel.group)
        text("logo", channel.logo)
        text("userAgent", channel.userAgent)
        text("referer", channel.referer)
        text("type", channel.type)
        text("drm", channel.drm)
        if (channel.fav) name("favorite").value(channel.favOrder)
        endObject()
    }

    /** Replaces all the content with that of the backup. If anything fails, the database stays as it was. */
    fun read(file: File, db: Db): Preferences {
        try {
            return JsonReader(GZIPInputStream(file.inputStream(), BUFFER).reader().buffered(BUFFER)).use { json ->
                db.replaceAll { restore -> read(json, restore) }
            }
        } catch (e: IllegalStateException) { // the structure is not the expected one
            throw InvalidException().apply { initCause(e) }
        } catch (e: NumberFormatException) {
            throw InvalidException().apply { initCause(e) }
        }
    }

    private fun read(json: JsonReader, restore: Db.Restore): Preferences {
        var app = ""
        var version = 0
        var quality = 0
        var language = ""
        // These are missing in backups made before the settings existed.
        var subtitles = false
        var background = ""
        var startInFavorites = false
        var theme = ""
        var complete = false
        json.fields { field ->
            when (field) {
                "app" -> app = nextString()
                "version" -> version = nextInt()
                "settings" -> fields {
                    when (it) {
                        "quality" -> quality = nextInt()
                        "subtitles" -> subtitles = nextBoolean()
                        "background" -> background = nextString()
                        "language" -> language = nextString()
                        "startInFavorites" -> startInFavorites = nextBoolean()
                        "theme" -> theme = nextString()
                        else -> skipValue()
                    }
                }
                "playlists" -> {
                    if (app != APP || version !in 1..VERSION) throw InvalidException()
                    items { playlist(restore) }
                    complete = true
                }
                else -> skipValue()
            }
        }
        if (!complete) throw InvalidException()
        return Preferences(
            quality.takeIf { it in Settings.QUALITIES } ?: 0,
            subtitles,
            background,
            language.takeIf { it in Settings.LANGUAGES }.orEmpty(),
            startInFavorites,
            theme,
        )
    }

    private fun JsonReader.playlist(restore: Db.Restore) {
        var name = ""
        var url: String? = null
        var updated = 0L
        fields { field ->
            when (field) {
                "name" -> name = nextString()
                "url" -> url = nextString()
                "updated" -> updated = nextLong()
                "channels" -> { // always comes after the playlist details
                    restore.playlist(name, url, updated)
                    items { channel(restore) }
                }
                else -> skipValue()
            }
        }
    }

    private fun JsonReader.channel(restore: Db.Restore) {
        val values = HashMap<String, String>()
        var favorite: Int? = null
        fields { field ->
            when {
                field == "favorite" -> favorite = nextInt()
                peek() == JsonToken.STRING -> values[field] = nextString()
                else -> skipValue()
            }
        }
        fun text(name: String) = values[name].orEmpty()
        if (text("url").isEmpty()) throw InvalidException()
        restore.channel(
            M3uEntry(
                text("name"), text("url"), text("group"), text("logo"),
                text("userAgent"), text("referer"), text("type"), text("drm")
            ),
            favorite
        )
    }

    private inline fun JsonReader.fields(read: JsonReader.(String) -> Unit) {
        beginObject()
        while (hasNext()) read(nextName())
        endObject()
    }

    private inline fun JsonReader.items(read: JsonReader.() -> Unit) {
        beginArray()
        while (hasNext()) read()
        endArray()
    }
}
