package es.rs1.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PointersTest {
    @Test fun recognizesTheirAddresses() {
        assertTrue(mayBePointer("https://somafm.com/station.pls"))
        assertTrue(mayBePointer("http://server/Radio.M3U?id=1"))
        assertFalse(mayBePointer("http://server/live/index.m3u8"))
        assertFalse(mayBePointer("http://server/stream?file=a.pls"))
    }

    @Test fun findsTheFirstStream() {
        assertEquals(
            "https://ice6.x.com/a-256",
            pointedBy("[playlist]\r\nnumberofentries=2\r\nFile1=https://ice6.x.com/a-256\r\nTitle1=A\r\nFile2=http://b/\r\n")
        )
        assertEquals("http://ice.x.net:80/stream", pointedBy("http://ice.x.net:80/stream\nhttp://b:8200\n"))
        assertEquals("https://x.net/3", pointedBy("\uFEFF#EXTM3U\n#EXTINF:-1,Radio | 24/7\nhttps://x.net/3"))
    }

    @Test fun leavesTheRestAsIs() {
        assertNull(pointedBy("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nhttp://x/1.ts"))
        assertNull(pointedBy("<html><a href=\"http://x\">x</a></html>"))
        assertNull(pointedBy(""))
    }
}
