package es.rs1.iptv

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.GZIPInputStream

/**
 * M3U playlist reader. It works line by line so as not to load playlists with
 * tens of thousands of channels in memory.
 */
object M3uParser {

    /** The file is not a list of channels, but the HLS stream of a single one. */
    class SingleStreamException : Exception()

    fun parse(file: File, onEntry: (M3uEntry) -> Unit) {
        val charset = if (isUtf8(file)) Charsets.UTF_8 else Charset.forName("windows-1252")
        open(file).bufferedReader(charset).useLines { parse(it, onEntry) }
    }

    fun parse(lines: Sequence<String>, onEntry: (M3uEntry) -> Unit) {
        var info: Info? = null
        var group = ""
        var userAgent = ""
        var referer = ""
        var properties = HashMap<String, String>()

        fun headers(text: String) {
            for (pair in text.split('&')) {
                val value = decode(pair.substringAfter('=', ""))
                when (pair.substringBefore('=').trim().lowercase()) {
                    "user-agent" -> userAgent = value
                    "referer", "referrer" -> referer = value
                }
            }
        }

        for (raw in lines) {
            val line = raw.trim().removePrefix("\uFEFF").trim()
            when {
                line.isEmpty() -> Unit

                line.startsWith("#EXTINF:", ignoreCase = true) -> info = parseInfo(line.substring(8))

                line.startsWith("#EXTGRP:", ignoreCase = true) -> group = line.substring(8).trim()

                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    val option = line.substring(11).trim()
                    val value = option.substringAfter('=', "").trim()
                    when (option.substringBefore('=').trim().lowercase()) {
                        "http-user-agent" -> userAgent = value
                        "http-referrer", "http-referer" -> referer = value
                    }
                }

                // Kodi properties: #KODIPROP:inputstream.adaptive.license_type=clearkey
                line.startsWith("#KODIPROP:", ignoreCase = true) -> {
                    val property = line.substring(10).trim()
                    val key = property.substringBefore('=').trim().lowercase().removePrefix("inputstream.adaptive.")
                    properties[key] = property.substringAfter('=', "").trim()
                }

                line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) ||
                    line.startsWith("#EXT-X-TARGETDURATION", ignoreCase = true) ->
                    throw SingleStreamException()

                line.startsWith("#") -> Unit

                else -> {
                    // Some playlists add headers after the address: url|User-Agent=x&Referer=y
                    val url = line.substringBefore('|').trim()
                    for (key in arrayOf("manifest_headers", "stream_headers")) properties[key]?.let(::headers)
                    if (line.contains('|')) headers(line.substringAfter('|'))
                    if (isStreamUrl(url)) {
                        val name = info?.name.orEmpty().ifEmpty {
                            url.substringBefore('?').trimEnd('/').substringAfterLast('/')
                        }
                        onEntry(
                            M3uEntry(
                                name = name,
                                url = url,
                                group = info?.group.orEmpty().ifEmpty { group },
                                logo = info?.logo.orEmpty(),
                                userAgent = userAgent,
                                referer = referer,
                                type = streamType(properties),
                                drm = Drm.fromKodi(properties),
                            )
                        )
                    }
                    info = null
                    group = ""
                    userAgent = ""
                    referer = ""
                    if (properties.isNotEmpty()) properties = HashMap()
                }
            }
        }
    }

    private class Info(val name: String, val group: String, val logo: String)

    /** Parses `-1 tvg-logo="…" group-title="…",Name`. */
    private fun parseInfo(text: String): Info {
        // The comma that precedes the name is the first one outside quotes.
        var quoted = false
        var comma = -1
        for (i in text.indices) {
            val c = text[i]
            if (c == '"') {
                quoted = !quoted
            } else if (c == ',' && !quoted) {
                comma = i
                break
            }
        }
        if (comma < 0) comma = text.lastIndexOf(',') // unclosed quotes

        val attributes = if (comma >= 0) text.substring(0, comma) else text
        // The original format is "artist - title": radio playlists often leave the artist empty.
        val title = if (comma >= 0) text.substring(comma + 1).trim().removePrefix("- ").trim() else ""
        return Info(
            name = title.ifEmpty { attribute(attributes, "tvg-name") },
            group = attribute(attributes, "group-title"),
            logo = attribute(attributes, "tvg-logo"),
        )
    }

    private fun streamType(properties: Map<String, String>): String {
        val type = properties["manifest_type"] ?: properties["mimetype"] ?: return ""
        return when (type.lowercase()) {
            "mpd", "application/dash+xml" -> "mpd"
            "hls", "application/x-mpegurl", "application/vnd.apple.mpegurl" -> "hls"
            "ism", "application/vnd.ms-sstr+xml" -> "ism"
            else -> ""
        }
    }

    private fun attribute(text: String, key: String): String {
        val start = text.indexOf("$key=\"", ignoreCase = true)
        if (start < 0) return ""
        val from = start + key.length + 2
        val end = text.indexOf('"', from)
        return if (end < 0) "" else text.substring(from, end).trim()
    }

    private fun isStreamUrl(url: String): Boolean {
        val scheme = url.substringBefore("://", "")
        return scheme.isNotEmpty() && scheme.all { it.isLetterOrDigit() }
    }

    internal fun decode(value: String): String =
        try {
            // "+" is literal in these headers, not a space.
            URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        } catch (_: IllegalArgumentException) {
            value
        }

    private fun open(file: File): InputStream {
        val input = BufferedInputStream(file.inputStream())
        input.mark(2)
        val gzip = input.read() == 0x1f && input.read() == 0x8b
        input.reset()
        return if (gzip) GZIPInputStream(input) else input
    }

    private fun isUtf8(file: File): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val bytes = ByteBuffer.allocate(16 * 1024)
        val chars = CharBuffer.allocate(16 * 1024)
        open(file).use { input ->
            while (true) {
                val read = input.read(bytes.array(), bytes.position(), bytes.remaining())
                if (read > 0) bytes.position(bytes.position() + read)
                bytes.flip()
                if (decoder.decode(bytes, chars, read < 0).isError) return false
                if (read < 0) return true
                bytes.compact()
                chars.clear()
            }
        }
    }
}
