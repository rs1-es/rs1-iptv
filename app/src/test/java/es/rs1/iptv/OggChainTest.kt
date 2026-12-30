package es.rs1.iptv

import es.rs1.iptv.OggChain.Step.DROP
import es.rs1.iptv.OggChain.Step.END
import es.rs1.iptv.OggChain.Step.KEEP
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class OggChainTest {
    private val songs = ArrayList<String>()
    private val chain = OggChain { songs += it }

    /** The packets have to be shorter than a page. */
    private fun page(type: Int, vararg packets: ByteArray): ByteArray {
        val sizes = ByteArrayOutputStream()
        for (packet in packets) {
            repeat(packet.size / 255) { sizes.write(255) }
            sizes.write(packet.size % 255)
        }
        val header = "OggS".toByteArray() + ByteArray(23)
        header[5] = type.toByte()
        header[26] = sizes.size().toByte()
        return packets.fold(header + sizes.toByteArray()) { all, packet -> all + packet }
    }

    private fun number(value: Int) = ByteArray(4) { (value shr 8 * it).toByte() }

    private fun comments(vararg texts: String) =
        texts.fold(number(3) + "enc".toByteArray() + number(texts.size)) { all, text ->
            all + number(text.toByteArray().size) + text.toByteArray()
        }

    private fun opus(channels: Int) = "OpusHead".toByteArray() + byteArrayOf(1, channels.toByte()) + ByteArray(9)
    private fun tags(vararg texts: String) = "OpusTags".toByteArray() + comments(*texts)
    private val sound = page(0, ByteArray(300) { 0x7f })

    @Test fun joinsSongsAndTellsTheirTitles() {
        assertEquals(KEEP, chain.step(page(2, opus(2))))
        assertEquals(KEEP, chain.step(page(0, tags("ARTIST=Ana", "title=Sol"))))
        assertEquals(KEEP, chain.step(sound))
        assertEquals(DROP, chain.step(page(2, opus(2))))
        assertEquals(DROP, chain.step(page(0, tags("title=" + "Ñandú ".repeat(60)))))
        assertEquals(KEEP, chain.step(sound))
        assertEquals(listOf("Ana - Sol", "Ñandú ".repeat(60).trim()), songs)
    }

    @Test fun startsAgainIfTheSoundIsDifferent() {
        chain.step(page(2, opus(2)))
        chain.step(page(0, tags()))
        assertEquals(DROP, chain.step(page(2, opus(1))))
        assertEquals(END, chain.step(page(0, tags("TITLE=Mono"))))
        assertEquals(listOf(""), songs)
    }

    @Test fun readsVorbisAndFlac() {
        val id = "\u0001vorbis".toByteArray() + ByteArray(23)
        val setup = "\u0005vorbis".toByteArray() + ByteArray(400)
        assertEquals(KEEP, chain.step(page(2, id)))
        assertEquals(KEEP, chain.step(page(0, "\u0003vorbis".toByteArray() + comments("TITLE=One"), setup)))
        assertEquals(DROP, chain.step(page(2, id)))
        assertEquals(DROP, chain.step(page(0, "\u0003vorbis".toByteArray() + comments("TITLE=Two"), setup)))
        assertEquals(KEEP, chain.step(sound))

        val flac = OggChain { songs += it }
        val info = "\u007fFLAC".toByteArray() + ByteArray(46) { 1 }
        assertEquals(KEEP, flac.step(page(2, info)))
        assertEquals(KEEP, flac.step(page(0, byteArrayOf(4, 0, 0, 0) + comments("TITLE=Three"))))
        assertEquals(KEEP, flac.step(page(0, byteArrayOf(0x81.toByte(), 0, 0, 0))))
        assertEquals(KEEP, flac.step(sound))
        assertEquals(listOf("One", "Two", "Three"), songs)
    }

    @Test fun leavesOtherStreamsAsTheyAre() {
        assertEquals(KEEP, chain.step(page(2, "\u0080theora".toByteArray())))
        assertEquals(KEEP, chain.step(page(2, opus(2))))
        assertEquals(KEEP, chain.step(sound))
        assertEquals(emptyList<String>(), songs)
    }
}
