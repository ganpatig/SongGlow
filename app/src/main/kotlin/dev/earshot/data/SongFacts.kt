package dev.earshot.data

import dev.earshot.engine.Vetted
import dev.earshot.engine.looseKey
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * Fills in what recognition alone does not say from Apple's public catalogue: the cover, the album and how long a song
 * lasts. Knowing the length is what lets the phone sleep until the song is over.
 */
class SongFacts(private val history: History, private val country: () -> String) {

    /** Completes a song of the history as far as possible and returns it, or null when the catalogue cannot be reached. */
    fun complete(song: Song): Song? {
        val fuller = try { lookUp(song) ?: song } catch (_: IOException) { return null }
        val saved = if (fuller == song) song else history.save(fuller)
        if (saved.artUrl == null) history.hasNoCover(saved.id)
        return saved
    }

    private fun lookUp(song: Song): Song? {
        val result = song.appleId?.let { first("lookup?id=${enc(it)}&country=${country()}") }
            ?: first("search?term=${enc(song.title + " " + song.artist)}&media=music&entity=song&limit=8&country=${country()}", song)
            ?: return null
        fun text(name: String) = if (result.isNull(name)) null else Vetted.text(result.getString(name))
        return song.copy(
            album = song.album ?: text("collectionName"),
            year = song.year ?: text("releaseDate")?.take(4),
            genre = song.genre ?: text("primaryGenreName"),
            artUrl = song.artUrl ?: Vetted.cover(text("artworkUrl100")?.replace("100x100", "400x400")),
            appleId = song.appleId ?: Vetted.id(text("trackId")),
            previewUrl = song.previewUrl ?: Vetted.preview(text("previewUrl")),
            durationMs = song.durationMs ?: result.optLong("trackTimeMillis", 0).takeIf { it in 1..LONGEST_SONG },
        )
    }

    private fun first(query: String, like: Song? = null): JSONObject? {
        val text = fetch("https://itunes.apple.com/$query")
        return try {
            val results = JSONObject(text).getJSONArray("results")
            (0 until results.length()).map { results.getJSONObject(it) }.firstOrNull { r ->
                r.optString("kind") == "song" && (like == null || looseKey(r.optString("trackName"), r.optString("artistName")) == looseKey(like.title, like.artist))
            }
        } catch (_: JSONException) { null }
    }

    companion object {
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        @Throws(IOException::class)
        private fun fetch(address: String): String {
            val connection = URL(address).openConnection() as HttpsURLConnection
            connection.connectTimeout = TIMEOUT
            connection.readTimeout = TIMEOUT
            // Left alone, Android would tell every server which phone this is.
            connection.setRequestProperty("User-Agent", "okhttp/4.12.0")
            if (connection.responseCode != 200) throw IOException("answer ${connection.responseCode}")
            return connection.inputStream.use { Vetted.read(it, LARGEST) }.toString(Charsets.UTF_8)
        }

        private const val LONGEST_SONG = 3 * 3600_000L
        private const val LARGEST = 1 shl 20
        private const val TIMEOUT = 5000
    }
}
