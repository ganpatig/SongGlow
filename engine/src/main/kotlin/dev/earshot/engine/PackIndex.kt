package dev.earshot.engine

import org.json.JSONException
import org.json.JSONObject

/** A song pack that can be downloaded: what people in a country listen to, besides the songs that come with the app. */
data class PackOffer(val region: String, val songs: Int, val file: String, val size: Long, val sha256: String)

/** The list of song packs, and which of them suits which country. */
object PackIndex {
    private val REGION = Regex("[A-Z]{2}")
    private val FILE = Regex("[A-Z]{2}-[0-9]{8}\\.pack")
    private val SUM = Regex("[0-9a-f]{64}")
    private const val LARGEST = 400L shl 20

    /**
     * Entries that look odd are left out: what is written here decides which files are written on the phone. A list of
     * packs this app is too old for is as good as none.
     */
    fun parse(text: String): List<PackOffer> {
        val list = try { JSONObject(text).takeIf { it.optInt("version") == SongPack.VERSION }?.getJSONArray("packs") } catch (_: JSONException) { null } ?: return emptyList()
        return (0 until minOf(list.length(), 300)).mapNotNull { list.optJSONObject(it) }.map {
            PackOffer(it.optString("region"), it.optInt("songs"), it.optString("file"), it.optLong("size"), it.optString("sha256"))
        }.filter {
            REGION.matches(it.region) && FILE.matches(it.file) && it.file.startsWith(it.region) && SUM.matches(it.sha256) &&
                it.songs in 1..SongPack.MOST_SONGS && it.size in SongPack.HEAD..LARGEST
        }.distinctBy { it.region }
    }

    /** Whether [name] is a pack's file name, and if so for which region. */
    fun regionOf(name: String): String? = if (FILE.matches(name)) name.take(2) else null

    /** The pack for [country]: its own, or else that of a country whose charts are much the same. */
    fun nearest(country: String, offered: Collection<String>): String? =
        listOfNotNull(country, NEAR[country], if (country in EUROPE) "GB" else "US").firstOrNull { it in offered }

    private val NEAR = buildMap {
        fun near(region: String, vararg countries: String) { for (c in countries) put(c, region) }
        near("DE", "AT", "LU"); near("CH", "LI"); near("NL", "BE", "SR"); near("FR", "MC"); near("IT", "SM", "VA", "MT"); near("ES", "AD")
        near("AU", "NZ"); near("BR", "PT", "AO", "MZ", "CV"); near("AR", "UY", "PY"); near("RU", "BY", "KZ", "KG", "TJ", "TM", "UZ")
        near("MX", "BO", "CL", "CO", "CR", "CU", "DO", "EC", "GT", "HN", "NI", "PA", "PE", "SV", "VE")
        near("IN", "BD", "BT", "LK", "NP", "PK"); near("KR", "KP")
    }
    private val EUROPE = setOf(
        "AL", "BA", "BG", "CY", "CZ", "DK", "EE", "FI", "FO", "GG", "GI", "GR", "HR", "HU", "IM", "IS", "JE", "LT", "LV", "MD", "ME", "MK", "NO", "PL", "RO", "RS", "SE", "SI", "SK", "TR", "UA", "XK",
    )
}
