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

    @Test fun toleratesUnclosedQuotesAndEmptyNames() {
        val list = parse(
            "#EXTINF:-1 group-title=\"Broken,One\nhttp://x/1\n" +
                "#EXTINF:-1 tvg-name=\"Alternative\",\nhttp://x/2\nhttp://x/live/three.ts?k=1\n"
        )
        assertEquals(listOf("One", "Alternative", "three.ts"), list.map { it.name })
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
