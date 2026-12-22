package dev.earshot.engine

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.URLConnection
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Fetches files of many megabytes. What has arrived is kept when the connection breaks, and the next try goes on from
 * there. Every address is looked at before it is opened, also those a server passes us on to.
 *
 * @param vet returns the address if it may be opened
 * @param pauses how long to wait before each new try after a break, in milliseconds. Every good piece that arrives gives all of them again
 */
class Download(private val vet: (String) -> String? = Vetted::download, private val pauses: List<Long> = listOf(1_000, 3_000, 8_000, 20_000)) {
    /** Thrown when a file arrived in full and is not what it should be. Trying again from the start may help. */
    class Damaged : IOException("not the file that was announced")
    /** Thrown when a server has nothing for us, or is none that may be asked. Asking again right away would not help. */
    class Refused(why: String) : IOException(why)

    /** A small text. */
    fun text(address: String, most: Int): String = connect(address, 0, URL::openConnection).run {
        try { inputStream.use { Vetted.read(it, most) }.toString(Charsets.UTF_8) } finally { disconnect() }
    }

    /**
     * Fetches a file of exactly [size] bytes into [target], through a file next to it that ends in `.part`.
     *
     * @param stopped asked all the time. What is there by then is kept for later
     * @param open opens a connection, for when it matters which network is used
     * @param onBytes told how much of it is there
     * @return false if it was stopped
     */
    fun file(
        address: String, target: File, size: Long, sha256: String,
        stopped: () -> Boolean = { false }, open: (URL) -> URLConnection = URL::openConnection, onBytes: (Long) -> Unit = {},
    ): Boolean {
        val part = File(target.path + PART)
        if (part.length() > size) part.delete()
        var tries = 0
        var mark = part.length()
        while (part.length() < size) try {
            if (!fetch(address, part, size, stopped, open, onBytes)) return false
        } catch (e: IOException) {
            // A phone that comes home changes from mobile data to Wi-Fi and loses its connections, but can go on a moment later.
            if (e is Damaged || e is Refused) throw e
            if (part.length() - mark > size / 50) { mark = part.length(); tries = 0 }
            if (tries == pauses.size) throw e
            if (!pause(pauses[tries++], stopped)) return false
        }
        if (sum(part) != sha256) { part.delete(); throw Damaged() }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return true
    }

    /** Waits, unless it is told to stop. */
    private fun pause(ms: Long, stopped: () -> Boolean): Boolean {
        val until = System.nanoTime() + ms * 1_000_000
        while (!stopped()) {
            val left = (until - System.nanoTime()) / 1_000_000
            if (left <= 0) return true
            Thread.sleep(minOf(left, 200))
        }
        return false
    }

    private fun fetch(address: String, part: File, size: Long, stopped: () -> Boolean, open: (URL) -> URLConnection, onBytes: (Long) -> Unit): Boolean {
        var have = part.length()
        val connection = connect(address, have, open)
        try {
            // A server may ignore the wish to go on in the middle, and then sends everything.
            if (have > 0 && !(connection.responseCode == HttpURLConnection.HTTP_PARTIAL && connection.getHeaderField("Content-Range").orEmpty().startsWith("bytes $have-"))) {
                if (connection.responseCode == HttpURLConnection.HTTP_PARTIAL) { part.delete(); throw IOException("another part than asked for") }
                have = 0
            }
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(have)
                out.seek(have)
                onBytes(have)
                connection.inputStream.use { from ->
                    val piece = ByteArray(1 shl 16)
                    while (true) {
                        if (stopped()) return false
                        val n = from.read(piece)
                        if (n < 0) break
                        if (have + n > size) { out.setLength(0); throw Damaged() }
                        out.write(piece, 0, n)
                        have += n
                        onBytes(have)
                    }
                }
            }
            if (have < size) throw IOException("ended after $have of $size bytes")
            return true
        } finally {
            connection.disconnect()
        }
    }

    private fun connect(address: String, from: Long, open: (URL) -> URLConnection): HttpURLConnection {
        var at = address
        repeat(MOST_HOPS) {
            val url = URL(vet(at) ?: throw Refused("an address that is not allowed"))
            val c = open(url) as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = TIMEOUT
            c.readTimeout = TIMEOUT
            // Left alone, Android would tell every server which phone this is.
            c.setRequestProperty("User-Agent", "okhttp/4.12.0")
            c.setRequestProperty("Accept-Encoding", "identity")
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            when (val code = c.responseCode) {
                200, 206 -> return c
                301, 302, 303, 307, 308 -> {
                    val next = c.getHeaderField("Location")
                    c.disconnect()
                    at = try { URI(at).resolve(next ?: "").toString() } catch (_: URISyntaxException) { "" } catch (_: IllegalArgumentException) { "" }
                }
                else -> {
                    c.disconnect()
                    // From 500 on it is the server's own trouble, which may be over in a moment.
                    val why = "the server answered $code"
                    throw if (code >= 500) IOException(why) else Refused(why)
                }
            }
        }
        throw Refused("passed on too often")
    }

    companion object {
        const val PART = ".part"
        private const val MOST_HOPS = 4
        private const val TIMEOUT = 20_000

        fun sum(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { from ->
                val piece = ByteArray(1 shl 16)
                while (true) {
                    val n = from.read(piece)
                    if (n < 0) break
                    digest.update(piece, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
