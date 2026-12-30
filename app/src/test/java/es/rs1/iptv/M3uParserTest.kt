package es.rs1.iptv

import java.io.File
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class M3uParserTest {
    private fun parse(text: String): List<M3uEntry> {
        val out = ArrayList<M3uEntry>()
        M3uParser.parse(text.lineSequence()) { out += it }
        return out
    }

    private fun parse(bytes: ByteArray): List<M3uEntry> {
        val file = File.createTempFile("test", ".m3u")
        try {
            file.writeBytes(bytes)
            val out = ArrayList<M3uEntry>()
            M3uParser.parse(file) { out += it }
            return out
        } finally {
            file.delete()
        }
    }

    @Test fun readsAttributesAndNamesWithCommas() {
        val list = parse(
            "\uFEFF#EXTM3U\n" +
                "#EXTINF:-1 tvg-id=\"a\" tvg-logo=\"http://x/l.png\" group-title=\"Movies, series\",Channel 1, HD\n" +
                "http://x/1.m3u8\n"
        )
        assertEquals(listOf(M3uEntry("Channel 1, HD", "http://x/1.m3u8", "Movies, series", "http://x/l.png")), list)
    }

    @Test fun acceptsWindowsLineEndingsAndBlankLines() {
        val list = parse("#EXTM3U\r\n\r\n#EXTINF:-1,One\r\n\r\nhttp://x/1\r\n#EXTINF:0,Two\r\nrtsp://x/2\r\n")
        assertEquals(listOf("One", "Two"), list.map { it.name })
        assertEquals("rtsp://x/2", list[1].url)
    }

    @Test fun readsGroupAndVlcHeaders() {
        val e = parse(
            "#EXTINF:-1,One\n#EXTGRP:News\n#EXTVLCOPT:http-user-agent=My UA/1.0 (x=y)\n" +
                "#EXTVLCOPT:http-referrer=http://r/\nhttp://x/1\n#EXTINF:-1,Two\nhttp://x/2"
        )
        assertEquals(M3uEntry("One", "http://x/1", "News", "", "My UA/1.0 (x=y)", "http://r/"), e[0])
        assertEquals(M3uEntry("Two", "http://x/2"), e[1])
    }

    @Test fun readsHeadersInTheAddress() {
        val e = parse("#EXTINF:-1,One\nhttp://x/1.ts?a=b|User-Agent=A%20B+C&Referer=http://r/?q=1").single()
        assertEquals("http://x/1.ts?a=b", e.url)
        assertEquals("A B+C", e.userAgent)
        assertEquals("http://r/?q=1", e.referer)
    }

    @Test fun readsTypeLicenseAndHeadersFromKodiProperties() {
        val id = "0123456789abcdef0123456789abcdef"
        val key = "fedcba9876543210fedcba9876543210"
        val e = parse(
            "#EXTINF:-1,One\n#KODIPROP:inputstream.adaptive.manifest_type=mpd\n" +
                "#KODIPROP:inputstream.adaptive.license_type=clearkey\n" +
                "#KODIPROP:inputstream.adaptive.license_key=$id:$key\n" +
                "#KODIPROP:inputstream.adaptive.stream_headers=User-Agent=A%20B&Referer=http://r/\nhttp://x/1\n" +
                "#EXTINF:-1,Two\n#KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha\n" +
                "#KODIPROP:inputstream.adaptive.license_key=https://l/?a=b|X-Token=c%3D|R{SSM}|\nhttp://x/2\n" +
                "#EXTINF:-1,Three\n#KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|$id:$key\nhttp://x/3\n" +
                "#EXTINF:-1,Four\nhttp://x/4"
        )
        assertEquals(M3uEntry("One", "http://x/1", "", "", "A B", "http://r/", "mpd", "clearkey|$id:$key"), e[0])
        assertEquals("widevine|https://l/?a=b|X-Token=c%3D|R{SSM}|", e[1].drm)
        assertEquals("https://l/?a=b" to mapOf("X-Token" to "c="), Drm.server(e[1].drm.substringAfter('|')))
        assertEquals("clearkey|$id:$key", e[2].drm)
        assertEquals(M3uEntry("Four", "http://x/4"), e[3])
    }

    @Test fun readsLicenseKeysInSeveralFormats() {
        val id = "0123456789abcdef0123456789abcdef"
        val key = "fedcba9876543210fedcba9876543210"
        val pair = id to key
        assertEquals(listOf(pair, pair), Drm.keys("$id:$key,$id:$key"))
        assertEquals(listOf(pair), Drm.keys("{ \"$id\" : \"$key\" }"))
        assertEquals(listOf(pair), Drm.keys("01234567-89ab-cdef-0123-456789abcdef:$key"))
        assertEquals(emptyList<Pair<String, String>>(), Drm.keys("https://server/$id:$key"))
    }

    @Test fun toleratesUnclosedQuotesAndEmptyNames() {
        val list = parse(
            "#EXTINF:-1 group-title=\"Broken,One\nhttp://x/1\n" +
                "#EXTINF:-1 tvg-name=\"Alternative\",\nhttp://x/2\nhttp://x/live/three.ts?k=1\n"
        )
        assertEquals(listOf("One", "Alternative", "three.ts"), list.map { it.name })
    }

    @Test fun removesTheDashOfAnEmptyArtist() {
        val list = parse("#EXTINF:0, - Radio One\nhttp://x/1\n#EXTINF:0,A - B\nhttp://x/2\n#EXTINF:0,-5 live\nhttp://x/3")
        assertEquals(listOf("Radio One", "A - B", "-5 live"), list.map { it.name })
    }

    @Test fun ignoresWebPagesAndLooseText() {
        assertEquals(emptyList<M3uEntry>(), parse("<html>\n<a href=\"http://x/\">x</a>\nhello\n</html>"))
    }

    @Test fun detectsAnHlsStream() {
        assertThrows(M3uParser.SingleStreamException::class.java) {
            parse("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow.m3u8")
        }
    }

    @Test fun detectsEncodingAndGzip() {
        val text = "#EXTM3U\n#EXTINF:-1,Televisión Española ñ\nhttp://x/1\n"
        assertEquals("Televisión Española ñ", parse(text.toByteArray()).single().name)
        assertEquals("Televisión Española ñ", parse(text.toByteArray(charset("windows-1252"))).single().name)
        val zipped = java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray()) } }
        assertEquals("Televisión Española ñ", parse(zipped.toByteArray()).single().name)
    }

    @Test fun readsLargePlaylistsWithCharactersAtTheBufferEdge() {
        val text = buildString {
            append("#EXTM3U\n")
            repeat(20_000) { append("#EXTINF:-1 group-title=\"Ñ$it\",Canal ñandú $it\nhttp://x/$it\n") }
        }
        val list = parse(text.toByteArray())
        assertEquals(20_000, list.size)
        assertEquals("Canal ñandú 19999", list.last().name)
    }

    @Test fun normalizesAccentsAndCase() {
        assertEquals("accion espana", normalizeForSearch("ACCIÓN España"))
        assertEquals("tve 1", normalizeForSearch("TVE 1"))
    }
}
