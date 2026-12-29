package es.rs1.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinksTest {
    @Test fun recognizesPagesOfVideoPlatforms() {
        assertEquals("YouTube", platformOf("https://www.youtube.com/c/channel/live"))
        assertEquals("YouTube", platformOf("https://youtu.be/abc?t=1"))
        assertEquals("YouTube", platformOf("HTTPS://M.YouTube.com/watch?v=abc"))
        assertEquals("Twitch", platformOf("https://www.twitch.tv/channel"))
        assertEquals("Dailymotion", platformOf("https://www.dailymotion.com/video/x123"))
        assertEquals("OK.ru", platformOf("http://ok.ru:80/video/123"))
    }

    @Test fun streamsAreNotPages() {
        assertNull(platformOf("https://www.dailymotion.com/cdn/live/video/x123.m3u8?sec=abc"))
        assertNull(platformOf("https://rumble.com/live-hls/abc/playlist.m3u8"))
        assertNull(platformOf("https://player.vimeo.com/external/1.sd.mp4#t=1"))
        assertFalse(mayBePage("http://server/live/channel.ts"))
        assertFalse(mayBePage("rtmp://server/live"))
        assertTrue(mayBePage("http://server/live/channel"))
    }

    @Test fun similarNamesAreNotConfused() {
        assertNull(platformOf("https://twitch.example.xyz/channel/index"))
        assertNull(platformOf("https://notyoutube.com/live"))
        assertNull(platformOf("https://server/?u=https://www.youtube.com/live"))
        assertNull(platformOf("https://youtube.com.example.org/live"))
        assertNull(platformOf(""))
    }
}
