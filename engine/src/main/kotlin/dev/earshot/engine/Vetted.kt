package dev.earshot.engine

import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException

/**
 * Nothing that comes in from outside is taken at its word. Addresses have to be encrypted ones that belong to a
 * service this app knows, ids have to look like ids, and texts and downloads have a sensible size. A lookup service that
 * was broken into, or an odd music app, then can't send the phone anywhere or fill it up.
 */
object Vetted {
    /** Apple's, which Shazam uses as well, and those of the music apps whose songs can be added to the history. */
    private val COVERS = arrayOf("mzstatic.com", "shazam.com", "scdn.co", "dzcdn.net", "tidal.com", "qobuz.com", "sndcdn.com", "media-amazon.com", "ytimg.com", "googleusercontent.com")
    private val PREVIEWS = arrayOf("itunes.apple.com", "mzstatic.com")
    private val PAGES = arrayOf("shazam.com", "apple.com")
    /** Song packs come from GitHub, which hands over large files from a second address of its own. */
    private val DOWNLOADS = arrayOf("github.com", "githubusercontent.com")

    fun cover(address: String?): String? = address(address, COVERS)
    fun preview(address: String?): String? = address(address, PREVIEWS)
    fun page(address: String?): String? = address(address, PAGES)
    fun download(address: String?): String? = address(address, DOWNLOADS, longest = 4000)

    /** Apple's ids are plain numbers. */
    fun id(text: String?): String? = text?.takeIf { it.length in 1..20 && it.all { c -> c in '0'..'9' } }

    fun text(text: String?): String? = text?.trim()?.take(LONGEST_TEXT)?.ifBlank { null }

    private fun address(address: String?, hosts: Array<String>, longest: Int = LONGEST_ADDRESS): String? {
        if (address == null || address.length > longest) return null
        val uri = try { URI(address) } catch (_: URISyntaxException) { return null }
        val host = uri.host?.lowercase() ?: return null
        val known = hosts.any { host == it || host.endsWith(".$it") }
        return address.takeIf { known && uri.scheme == "https" && uri.userInfo == null && uri.port == -1 }
    }

    /** Reads everything, but gives up on anything longer than [most] bytes. */
    fun read(from: InputStream, most: Int): ByteArray {
        val bytes = from.readNBytes(most + 1)
        if (bytes.size > most) throw IOException("more than $most bytes")
        return bytes
    }

    private const val LONGEST_TEXT = 300
    private const val LONGEST_ADDRESS = 1000
}
