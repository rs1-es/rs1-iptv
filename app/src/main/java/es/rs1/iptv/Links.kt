package es.rs1.iptv

import java.util.Locale

/** Sites whose links lead to a web page and not to a stream, so the player cannot open them. */
private val PLATFORMS = mapOf(
    "youtube.com" to "YouTube",
    "youtu.be" to "YouTube",
    "youtube-nocookie.com" to "YouTube",
    "twitch.tv" to "Twitch",
    "dailymotion.com" to "Dailymotion",
    "dai.ly" to "Dailymotion",
    "vimeo.com" to "Vimeo",
    "kick.com" to "Kick",
    "rumble.com" to "Rumble",
    "facebook.com" to "Facebook",
    "fb.watch" to "Facebook",
    "tiktok.com" to "TikTok",
    "ok.ru" to "OK.ru",
    "vk.com" to "VK",
    "vkvideo.ru" to "VK",
)

private val STREAM = Regex("\\.(m3u8?|mpd|ism|ts|mp4|m4v|mkv|webm|flv|aac|mp3)(/|$)")

private fun isWeb(url: String) =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

/** Some platforms also serve streams (.m3u8 and others) that the player does open. */
private fun isStream(url: String): Boolean {
    val address = url.substringAfter("://").substringBefore('?').substringBefore('#')
    return STREAM.containsMatchIn(address.substringAfter('/', "").lowercase(Locale.ROOT))
}

/** Whether the address may be a web page, which a browser can open. */
fun mayBePage(url: String): Boolean = isWeb(url) && !isStream(url)

/** Name of the video platform the address links to, or null if it is not a page of one. */
fun platformOf(url: String): String? {
    if (!mayBePage(url)) return null
    val host = url.substringAfter("://").takeWhile { it !in "/?#" }
        .substringAfterLast('@').substringBefore(':').lowercase(Locale.ROOT)
    return PLATFORMS.entries.find { (site, _) -> host == site || host.endsWith(".$site") }?.value
}
