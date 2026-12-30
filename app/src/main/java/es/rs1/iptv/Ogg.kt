package es.rs1.iptv

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream

/**
 * Radio stations in Ogg (Opus, Vorbis or FLAC) start a new stream with each song, one after the
 * other. The player only understands the first one: at the second it fails, or goes on with the
 * title of the first. This goes through the pages of the stream, takes the title from the headers of each
 * song and says which pages to leave out for the player to see a single stream.
 */
class OggChain(private val onSong: (String) -> Unit) {
    enum class Step { KEEP, DROP, END }

    private enum class Codec { VORBIS, OPUS, FLAC }

    /** Not a stream this class understands: everything is left as it is. */
    private var off = false
    private var codec: Codec? = null
    private var inHeaders = false
    private var first = true

    /** What the decoder was started with, which has to be the same in all the songs. */
    private var setup: List<ByteArray> = emptyList()
    private val headers = ArrayList<ByteArray>()
    private val packet = ByteArrayOutputStream()

    /** [page] is a whole one, with its header. */
    fun step(page: ByteArray): Step {
        if (off) return Step.KEEP
        if (page[5].toInt() and BEGINNING != 0) {
            // Two at once, such as sound and picture. It is not a radio station.
            if (inHeaders) return giveUp()
            first = codec == null
            inHeaders = true
            headers.clear()
            packet.reset()
        }
        if (!inHeaders) return Step.KEEP
        val segments = page[26].toInt() and 0xff
        var position = 27 + segments
        for (i in 0 until segments) {
            val size = page[27 + i].toInt() and 0xff
            packet.write(page, position, size)
            position += size
            if (packet.size() > MAX_HEADER) return giveUp()
            if (size == 255) continue // the packet goes on in the next segment
            headers += packet.toByteArray()
            packet.reset()
            if (headers.size == 1) {
                val found = codecOf(headers[0]) ?: return giveUp()
                if (!first && found != codec) return Step.END
                codec = found
            }
            if (isLast()) {
                inHeaders = false
                return finish()
            }
        }
        return if (first) Step.KEEP else Step.DROP
    }

    private fun giveUp(): Step {
        off = true
        return if (first) Step.KEEP else Step.END
    }

    private fun finish(): Step {
        val current = setup()
        val same = first || current.size == setup.size && current.indices.all { current[it].contentEquals(setup[it]) }
        setup = current
        if (!same) return Step.END
        onSong(song())
        return if (first) Step.KEEP else Step.DROP
    }

    private fun codecOf(header: ByteArray): Codec? = when {
        header.has(0, "\u0001vorbis") -> Codec.VORBIS
        header.has(0, "OpusHead") && header.size > 9 -> Codec.OPUS
        header.has(0, "\u007fFLAC") && header.size > 30 -> Codec.FLAC
        else -> null
    }

    private fun isLast() = when (codec) {
        Codec.VORBIS -> headers.size == 3
        Codec.OPUS -> headers.size == 2
        // The highest bit marks the last block of metadata.
        else -> headers.size > 1 && headers.last().let { it.isNotEmpty() && it[0] < 0 }
    }

    private fun setup(): List<ByteArray> = when (codec) {
        Codec.VORBIS -> listOf(headers[0], headers[2])
        Codec.OPUS -> listOf(byteArrayOf(headers[0][9])) // channels
        // Sample rate, channels and bits. The rest depends on each song.
        else -> listOf(headers[0].copyOfRange(27, 30) + (headers[0][30].toInt() and 0xf0).toByte())
    }

    private fun song(): String {
        val fields = when (codec) {
            Codec.VORBIS -> comments(headers[1], 7)
            Codec.OPUS -> comments(headers[1], 8)
            else -> headers.drop(1).find { it.size > 4 && it[0].toInt() and 0x7f == 4 }?.let { comments(it, 4) }.orEmpty()
        }
        return songName(fields["ARTIST"], fields["TITLE"])
    }

    /** `KEY=value` texts preceded by their length, after the name of the encoder. */
    private fun comments(data: ByteArray, from: Int): Map<String, String> {
        var position = from
        fun number(): Int {
            if (position + 4 > data.size) return -1
            var value = 0
            for (i in 3 downTo 0) value = value shl 8 or (data[position + i].toInt() and 0xff)
            position += 4
            return value
        }

        fun text(): String? {
            val size = number()
            if (size < 0 || size > data.size - position) return null
            position += size
            return String(data, position - size, size)
        }

        val found = HashMap<String, String>()
        text() ?: return found
        repeat(number().coerceAtLeast(0)) {
            val comment = text() ?: return found
            found[comment.substringBefore('=').uppercase()] = comment.substringAfter('=', "")
        }
        return found
    }

    private fun ByteArray.has(from: Int, text: String) =
        size >= from + text.length && text.indices.all { this[from + it] == text[it].code.toByte() }

    private companion object {
        const val BEGINNING = 2
        const val MAX_HEADER = 1024 * 1024 // it may have the cover
    }
}

/** Artist and title as they are shown. Some stations send a lone dash when they have neither. */
fun songName(artist: CharSequence?, title: CharSequence?): String =
    listOfNotNull(artist, title).map { it.trim() }.filter { it.isNotEmpty() && it != "-" }.joinToString(" - ")

/** Applies [OggChain] to the live streams that are Ogg; the rest go through as they are. */
@OptIn(UnstableApi::class)
class OggSource(private val source: DataSource, private val onSong: (String) -> Unit) : DataSource by source {
    private var chain: OggChain? = null
    private var ended = false

    /** What has been read and not delivered yet. */
    private var ready = ByteArray(0)
    private var position = 0

    override fun open(dataSpec: DataSpec): Long {
        ready = ByteArray(0)
        position = 0
        ended = false
        chain = null
        val length = source.open(dataSpec)
        // With ICY titles in between, the pages are not in one piece, and the player already reads them.
        val live = length == C.LENGTH_UNSET.toLong() && dataSpec.position == 0L
        if (live && responseHeaders.keys.none { it.equals("icy-metaint", ignoreCase = true) }) chain = OggChain(onSong)
        return length
    }

    // The interface has it with a default body, which is not delegated.
    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (position == ready.size) {
            if (ended) return C.RESULT_END_OF_INPUT
            val chain = chain ?: return source.read(buffer, offset, length)
            nextPage(chain)
        }
        val count = minOf(length, ready.size - position)
        System.arraycopy(ready, position, buffer, offset, count)
        position += count
        return count
    }

    private fun nextPage(chain: OggChain) {
        position = 0
        ready = readUpTo(27)
        if (ready.isEmpty()) {
            ended = true
            return
        }
        val isPage = ready.size == 27 && ready[0] == 'O'.code.toByte() && ready[1] == 'g'.code.toByte() &&
            ready[2] == 'g'.code.toByte() && ready[3] == 'S'.code.toByte()
        if (!isPage) {
            this.chain = null // another format
            return
        }
        val sizes = readUpTo(ready[26].toInt() and 0xff)
        val page = ready + sizes + readUpTo(sizes.sumOf { it.toInt() and 0xff })
        ready = page
        if (page.size < 27 + sizes.size + sizes.sumOf { it.toInt() and 0xff } || sizes.size < page[26].toInt() and 0xff) {
            return // cut short: the next reading will find the end
        }
        when (chain.step(page)) {
            OggChain.Step.KEEP -> Unit
            OggChain.Step.DROP -> ready = ByteArray(0)
            OggChain.Step.END -> { // the decoder has to start again: the player will reconnect
                ready = ByteArray(0)
                ended = true
            }
        }
    }

    private fun readUpTo(size: Int): ByteArray {
        val data = ByteArray(size)
        var done = 0
        while (done < size) {
            val read = source.read(data, done, size - done)
            if (read == C.RESULT_END_OF_INPUT) return data.copyOf(done)
            done += read
        }
        return data
    }
}
