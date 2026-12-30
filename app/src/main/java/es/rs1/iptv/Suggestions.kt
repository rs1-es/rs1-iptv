package es.rs1.iptv

import android.content.Context
import java.util.Locale

/** Public playlist offered when adding one, or [countries] if there is one for each of them. */
class Suggestion(
    val name: String, val title: Int?, val text: Int, val countries: List<String> = emptyList(), val url: (String) -> String,
)

/** Public directory with over 70,000 stations. Its playlists have 1,000 at most, the most popular ones. */
private const val RADIO_BROWSER = "https://all.api.radio-browser.info/m3u/stations"

/** The app is used anywhere in the world: there must be no playlists of a single country here. */
val SUGGESTIONS = listOf(
    Suggestion("Free-TV", null, R.string.suggestion_free_tv) {
        "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"
    },
    Suggestion("iptv-org", null, R.string.suggestion_iptv_org) { "https://iptv-org.github.io/iptv/index.m3u" },
    Suggestion("iptv-org", R.string.suggestion_tv_country, R.string.suggestion_tv_country_text, countries(
        "AD AE AF AG AL AM AO AR AT AU AW AZ BA BB BD BE BF BG BH BI BJ BN BO BQ BR BS BY BZ CA CD CG CH CI CL CM " +
        "CN CO CR CU CV CW CY CZ DE DJ DK DO DZ EC EE EG EH ER ES ET FI FJ FR GB GE GF GG GH GM GN GP GQ GR GT GU " +
        "GY HK HN HR HT HU ID IE IL IN IQ IR IS IT JM JO JP KE KG KH KM KN KP KR KW KZ LA LB LC LI LK LT LU LV LY " +
        "MA MC MD ME MG MK ML MM MN MO MQ MR MT MU MV MW MX MY MZ NA NC NE NG NI NL NO NP NZ OM PA PE PF PG PH PK " +
        "PL PR PS PT PY QA RE RO RS RU RW SA SD SE SG SI SK SL SM SN SO SR SV SX SY TD TG TH TJ TM TN TR TT TW TZ " +
        "UA UG US UY UZ VA VC VE VG VN WS XK YE ZA ZW"
    )) {
        // It is the only one that does not follow the standard.
        val code = if (it == "GB") "uk" else it.lowercase(Locale.ROOT)
        "https://iptv-org.github.io/iptv/countries/$code.m3u"
    },
    Suggestion("Recommended Radio Streams", null, R.string.suggestion_radio_streams) {
        "https://raw.githubusercontent.com/deroverda/recommended-radio-streams/main/playlists/all-stations.m3u"
    },
    Suggestion("Radio Browser", null, R.string.suggestion_radio_world) { "$RADIO_BROWSER/topclick/1000?hidebroken=true" },
    Suggestion("Radio Browser", R.string.suggestion_radio_country, R.string.suggestion_radio_country_text, countries(
        "AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AZ BA BB BD BE BF BG BH BI BJ BM BN BO BQ BR BS BT BW BY BZ CA " +
        "CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG ER ES ET FI FJ FK FO FR " +
        "GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GT GU GW GY HK HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM " +
        "JO JP KE KG KH KI KM KN KP KR KW KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MG MH MK ML MM MN MO " +
        "MQ MR MS MT MU MV MW MX MY MZ NA NC NE NG NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM PR PS PT PW PY " +
        "QA RE RO RS RU RW SA SC SD SE SG SH SI SK SL SM SN SO SR SS SV SX SY SZ TC TD TF TG TH TJ TM TN TO TR TT " +
        "TV TW TZ UA UG UM US UY UZ VA VC VE VG VI VN VU WF WS XK YE YT ZA ZM ZW"
    )) { "$RADIO_BROWSER/bycountrycodeexact/$it?hidebroken=true&order=clickcount&reverse=true" },
)

private fun countries(codes: String) = codes.split(' ')

fun countryName(context: Context, code: String): String =
    Locale.Builder().setRegion(code).build().getDisplayCountry(context.textLocale())
