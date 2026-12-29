package es.rs1.iptv

/** Public playlist offered when adding one. */
class Suggestion(val name: String, val url: String, val text: Int)

val SUGGESTIONS = listOf(
    Suggestion("Free-TV", "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8", R.string.suggestion_free_tv),
    Suggestion("iptv-org", "https://iptv-org.github.io/iptv/index.m3u", R.string.suggestion_iptv_org),
)
