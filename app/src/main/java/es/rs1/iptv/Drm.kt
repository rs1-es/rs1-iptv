package es.rs1.iptv

import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback

/**
 * Protected channels, whose license is given in the playlist with the Kodi properties.
 * It is stored as `system|license`, where the license is a list of keys (`id:key,id:key`) or
 * the address of a server, which may be followed by its headers (`address|Name=value&…`).
 */
object Drm {
    private const val CLEARKEY = "clearkey"
    private const val WIDEVINE = "widevine"
    private const val PLAYREADY = "playready"

    private const val HEX = "[0-9a-fA-F]"
    private val KEYS = Regex("($HEX{8}-?$HEX{4}-?$HEX{4}-?$HEX{4}-?$HEX{12})[\"\\s]*:[\"\\s]*($HEX{32})")

    /** Returns an empty text if the channel is not protected. */
    fun fromKodi(properties: Map<String, String>): String {
        // Short form: system|license|headers
        val short = properties["drm_legacy"]
        val type = short?.substringBefore('|') ?: properties["license_type"].orEmpty()
        val license = (if (short != null) short.substringAfter('|', "") else properties["license_key"].orEmpty()).trim()
        val system = when (type.trim().lowercase()) {
            "clearkey", "org.w3.clearkey" -> CLEARKEY
            "widevine", "com.widevine.alpha" -> WIDEVINE
            "playready", "com.microsoft.playready" -> PLAYREADY
            "" -> if (keys(license).isEmpty()) return "" else CLEARKEY
            else -> type.trim()
        }
        return "$system|$license"
    }

    /** Pairs of key id and key, in hexadecimal. */
    fun keys(license: String): List<Pair<String, String>> =
        if (isAddress(license)) emptyList()
        else KEYS.findAll(license).map { it.groupValues[1].replace("-", "") to it.groupValues[2] }.toList()

    /** Address of the license server and the headers it needs. */
    fun server(license: String): Pair<String, Map<String, String>> {
        val parts = license.split('|')
        val headers = parts.getOrElse(1) { "" }.split('&').filter { '=' in it }
            .associate { it.substringBefore('=').trim() to M3uParser.decode(it.substringAfter('=')) }
        return parts[0].trim() to headers
    }

    private fun isAddress(license: String) =
        license.startsWith("http://", ignoreCase = true) || license.startsWith("https://", ignoreCase = true)

    @OptIn(UnstableApi::class)
    fun sessionManager(drm: String, http: DataSource.Factory): DrmSessionManager {
        val license = drm.substringAfter('|', "")
        val uuid = when (drm.substringBefore('|')) {
            CLEARKEY -> C.CLEARKEY_UUID
            WIDEVINE -> C.WIDEVINE_UUID
            PLAYREADY -> C.PLAYREADY_UUID
            else -> return DrmSessionManager.DRM_UNSUPPORTED
        }
        val callback = when {
            isAddress(license) -> {
                val (address, headers) = server(license)
                HttpMediaDrmCallback(address, http).apply {
                    headers.forEach { (name, value) -> setKeyRequestProperty(name, value) }
                }
            }
            uuid == C.CLEARKEY_UUID -> LocalMediaDrmCallback(keySet(license).toByteArray())
            else -> HttpMediaDrmCallback(null, http) // the stream itself may carry the address
        }
        return DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(uuid, FrameworkMediaDrm.DEFAULT_PROVIDER)
            .setMultiSession(true) // video and audio may have different keys
            .build(callback)
    }

    /** The keys in the format Android expects, which some playlists already use. */
    private fun keySet(license: String): String {
        if ("\"keys\"" in license) return license
        return keys(license).joinToString(",", "{\"keys\":[", "],\"type\":\"temporary\"}") { (id, key) ->
            "{\"kty\":\"oct\",\"kid\":\"${base64(id)}\",\"k\":\"${base64(key)}\"}"
        }
    }

    private fun base64(hex: String): String = Base64.encodeToString(
        hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
        Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
    )
}
