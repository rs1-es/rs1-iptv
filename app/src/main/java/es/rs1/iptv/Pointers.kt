package es.rs1.iptv

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import java.util.Locale

private val ENTRY = Regex("(?:File\\d+\\s*=\\s*)?([a-z]+://\\S+)", RegexOption.IGNORE_CASE)

/** Many radio stations give the address of a small file (.pls or .m3u) that holds that of the stream. */
fun mayBePointer(url: String): Boolean {
    val address = url.substringAfter("://").substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
    return address.endsWith(".pls") || address.endsWith(".m3u")
}

/** First address in the text of one of those files, or null if there is none or it is an HLS stream. */
fun pointedBy(text: String): String? {
    if ("#EXT-X-" in text) return null
    return text.lineSequence().firstNotNullOfOrNull { ENTRY.matchEntire(it.trim().removePrefix("\uFEFF"))?.groupValues?.get(1) }
}

/** Reads those files when opening them, and goes on with the stream they point to. */
@OptIn(UnstableApi::class)
class PointerResolver(private val sources: DataSource.Factory) : ResolvingDataSource.Resolver {
    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        if (!mayBePointer(dataSpec.uri.toString())) return dataSpec
        val target = pointedBy(read(dataSpec.uri)) ?: return dataSpec
        return dataSpec.withUri(Uri.parse(target))
    }

    private fun read(uri: Uri): String {
        val source = sources.createDataSource()
        val buffer = ByteArray(MAX_BYTES)
        var size = 0
        try {
            source.open(DataSpec(uri))
            while (size < buffer.size) {
                val read = source.read(buffer, size, buffer.size - size)
                if (read == C.RESULT_END_OF_INPUT) break
                size += read
            }
        } finally {
            source.close()
        }
        return String(buffer, 0, size)
    }

    private companion object {
        const val MAX_BYTES = 16 * 1024
    }
}
