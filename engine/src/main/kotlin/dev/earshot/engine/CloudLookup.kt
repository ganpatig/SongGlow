package dev.earshot.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.UUID
import kotlin.math.abs

/** A song the lookup service recognised. */
data class CloudSong(
    /** The service's own id for the recording. */
    val key: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val year: String? = null,
    val genre: String? = null,
    val label: String? = null,
    val isrc: String? = null,
    val artworkUrl: String? = null,
    val appleId: String? = null,
    val previewUrl: String? = null,
    val shareUrl: String? = null,
    /** Accent colour of the artwork as 0xRRGGBB, when the service knows it. */
    val artworkColor: Int? = null,
    /** How far into the song the audio sample started, in seconds. */
    val offsetSeconds: Double = 0.0,
)

sealed interface LookupResult {
    /**
     * @property certain false if the service had to bend pitch or speed to make the song fit. Sped-up music needs that,
     * but so do the songs it finds in the hum of a fan.
     */
    data class Found(val song: CloudSong, val certain: Boolean = true) : LookupResult
    data object NoMatch : LookupResult
    /** The service asked us to slow down. */
    data class Busy(val retryAfterSeconds: Long?) : LookupResult
    data class Failed(val reason: String, val offline: Boolean) : LookupResult
}

/** Someone to ask about songs that the phone does not know. Not every edition of the app has one. */
fun interface SongLookup {
    fun find(print: Fingerprint): LookupResult
}

/**
 * Asks Shazam's lookup service which song a fingerprint belongs to. This is the same unofficial,
 * key-free endpoint that open-source recognisers such as SongRec and Audile use.
 *
 * What leaves the phone: the fingerprint, its length and the time. No audio, no account, no location
 * and nothing that stays the same from one request to the next.
 */
class CloudLookup(
    private val country: () -> String = { "US" },
    private val language: () -> String = { "en" },
) : SongLookup {
    override fun find(print: Fingerprint): LookupResult {
        if (print.peakCount < MIN_PEAKS) return LookupResult.NoMatch
        val body = requestBody(print, System.currentTimeMillis())
        val url = URL(
            "https://amp.shazam.com/discovery/v5/${language()}/${country()}/android/-/tag/" +
                "${UUID.randomUUID().toString().uppercase()}/${UUID.randomUUID()}" +
                "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3"
        )
        val connection = try {
            url.openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return LookupResult.Failed(e.javaClass.simpleName, offline = true)
        }
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Language", "en_US")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            when (val code = connection.responseCode) {
                in 200..299 -> {
                    val text = connection.inputStream.use { Vetted.read(it, LONGEST_REPLY).toString(Charsets.UTF_8) }
                    parse(text)
                }
                429 -> LookupResult.Busy(connection.getHeaderField("Retry-After")?.toLongOrNull())
                else -> LookupResult.Failed("HTTP $code", offline = false)
            }
        } catch (e: IOException) {
            LookupResult.Failed(e.javaClass.simpleName, offline = true)
        } catch (e: org.json.JSONException) {
            LookupResult.Failed("unreadable reply", offline = false)
        } finally {
            // Closing the streams above already returned the connection to the pool.
        }
    }

    companion object {
        /** Fewer peaks than this is near-silence, and never matches. */
        const val MIN_PEAKS = 20
        /** Real replies are about 10 KB. */
        private const val LONGEST_REPLY = 1 shl 20
        /** No song is longer than three hours. */
        private const val LONGEST_SONG = 3 * 3600.0
        private const val USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 14; SM-S928U Build/UP1A.231005.007)"

        fun requestBody(print: Fingerprint, nowMs: Long): ByteArray {
            val uri = "data:audio/vnd.shazam.sig;base64," +
                Base64.getEncoder().encodeToString(SignatureCodec.encode(print))
            return JSONObject()
                // The service insists on the field. Zeroes: the real location is never sent.
                .put("geolocation", JSONObject().put("altitude", 0).put("latitude", 0).put("longitude", 0))
                .put(
                    "signature",
                    JSONObject()
                        .put("samplems", print.durationMs)
                        .put("timestamp", nowMs)
                        .put("uri", uri)
                )
                .put("timestamp", nowMs)
                .put("timezone", "Etc/UTC")
                .toString()
                .toByteArray(Charsets.UTF_8)
        }

        fun parse(text: String): LookupResult {
            val root = JSONObject(text)
            val track = root.optJSONObject("track") ?: return LookupResult.NoMatch
            val title = Vetted.text(track.optString("title")) ?: return LookupResult.NoMatch
            val images = track.optJSONObject("images")
            val hub = track.optJSONObject("hub")
            val facts = songFacts(track.optJSONArray("sections"))
            val match = root.optJSONArray("matches")?.optJSONObject(0)
            val offset = match?.optDouble("offset", 0.0) ?: 0.0
            // Real songs in a noisy room stay within 0.3 % in pitch and 0.7 % in speed. Hums come out at 1.5 to 4 %.
            val certain = match == null ||
                abs(match.optDouble("frequencyskew", 0.0)) <= 0.005 && abs(match.optDouble("timeskew", 0.0)) <= 0.01

            var appleId: String? = null
            var preview: String? = null
            hub?.optJSONArray("actions")?.objects()?.forEach { action ->
                when (action.optString("type")) {
                    "applemusicplay" -> appleId = Vetted.id(action.optString("id"))
                    "uri" -> preview = Vetted.preview(action.optString("uri"))
                }
            }

            return LookupResult.Found(
                CloudSong(
                    key = track.optString("key"),
                    title = title,
                    artist = Vetted.text(track.optString("subtitle")).orEmpty(),
                    album = facts["album"],
                    year = facts["released"],
                    label = facts["label"],
                    genre = Vetted.text(track.optJSONObject("genres")?.optString("primary")),
                    isrc = Vetted.text(track.optString("isrc")),
                    artworkUrl = Vetted.cover(images?.optString("coverarthq")) ?: Vetted.cover(images?.optString("coverart")),
                    artworkColor = images?.optString("joecolor")?.let(::accentOf),
                    appleId = appleId,
                    previewUrl = preview,
                    shareUrl = Vetted.page(track.optJSONObject("share")?.optString("href")) ?: Vetted.page(track.optString("url")),
                    offsetSeconds = if (offset.isNaN()) 0.0 else offset.coerceIn(0.0, LONGEST_SONG),
                ),
                certain,
            )
        }

        /** The "Album", "Label" and "Released" rows, keyed in lower case. */
        private fun songFacts(sections: JSONArray?): Map<String, String> {
            val out = HashMap<String, String>()
            sections?.objects()?.forEach { section ->
                if (section.optString("type") != "SONG") return@forEach
                section.optJSONArray("metadata")?.objects()?.forEach { row ->
                    val name = row.optString("title").lowercase()
                    val value = Vetted.text(row.optString("text"))
                    if (name.isNotEmpty() && value != null) out[name] = value
                }
            }
            return out
        }

        /** Artwork colours arrive as "b:1a2b3cp:ffffffs:…": background, then four text colours. */
        private fun accentOf(packed: String): Int? =
            Regex("p:([0-9a-fA-F]{6})").find(packed)?.groupValues?.get(1)?.toInt(16)

        private fun JSONArray.objects(): List<JSONObject> =
            (0 until length()).mapNotNull { optJSONObject(it) }
    }
}
